package gimhub;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import gimhub.DataManager.PlayerState;
import gimhub.HttpRequestService.HttpResponse;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import javax.inject.Inject;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.TileObject;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayPosition;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

@Slf4j
@Singleton
final class LiveStream extends Overlay {
    private static final long CHECK_INTERVAL = TimeUnit.SECONDS.toNanos(5);
    private static final long VIEWER_TIMEOUT = TimeUnit.SECONDS.toNanos(9);
    private static final long FRAME_INTERVAL = TimeUnit.MILLISECONDS.toNanos(50);
    private final Client client;
    private final Gson gson;
    private final HttpRequestService http;
    private final ApiUrlBuilder urls;
    private final OkHttpClient sockets;

    private PlayerState owner;
    private String session;
    private Request stopRequest;
    private long checkedAt;
    private WebSocket socket;
    private ExecutorService encoder;
    private LiveFrameBuffer buffer;
    private long lastHeartbeat;
    private volatile int viewers;
    private LiveCapture capture;
    private Map<String, Integer> members;
    private boolean snapshot;
    private boolean encoding;
    private long lastFrame;

    @Inject
    LiveStream(Client client, Gson gson, HttpRequestService http, ApiUrlBuilder urls, OkHttpClient okHttp) {
        this.client = client;
        this.gson = gson;
        this.http = http;
        this.urls = urls;
        this.sockets = okHttp.newBuilder().followRedirects(false).build();
        setPosition(OverlayPosition.TOP_LEFT);
    }

    synchronized void enable(PlayerState player, String token) {
        if (owner == player) return;
        stop();
        HttpUrl url = urls.getGroupUrl("live/check");
        if (url == null) return;
        owner = player;
        session = UUID.randomUUID().toString().replace("-", "");
        stopRequest = http.stopLiveRequest(url, token, player.ownedPlayer, session);
        checkedAt = System.nanoTime() - CHECK_INTERVAL;
    }

    synchronized void stop() {
        disconnect();
        if (stopRequest != null) http.stopLive(stopRequest);
        stopRequest = null;
        owner = null;
        session = null;
    }

    private void disconnect() {
        if (socket != null) socket.cancel();
        socket = null;
        if (encoder != null) encoder.shutdownNow();
        encoder = null;
        buffer = null;
        viewers = 0;
        members = null;
        capture = null;
        encoding = false;
    }

    void check(PlayerState player, String token) {
        String url;
        synchronized (this) {
            if (owner == null || owner != player || System.nanoTime() - checkedAt < CHECK_INTERVAL) return;
            url = stopRequest.url().toString();
        }
        upload(player, url, token, Map.of("name", player.ownedPlayer));
    }

    HttpResponse upload(PlayerState player, String url, String token, Map<String, Object> fields) {
        String id;
        boolean connected;
        synchronized (this) {
            id = owner == player ? session : null;
            connected = viewers > 0;
            checkedAt = System.nanoTime();
        }
        HttpResponse result = http.post(url, token, fields, id, connected);
        if (id != null && result.isSuccessful()) {
            try {
                demand(id, gson.fromJson(result.getBody(), JsonObject.class));
            } catch (RuntimeException e) {
                log.debug("Invalid live response");
            }
        }
        return result;
    }

    private synchronized void demand(String id, JsonObject result) {
        if (!id.equals(session) || result == null || !result.has("live_requested")) return;
        if (!result.get("live_requested").getAsBoolean()) {
            disconnect();
            return;
        }

        Map<String, Integer> roster = new HashMap<>();
        result.getAsJsonArray("members").forEach(element -> {
            JsonObject member = element.getAsJsonObject();
            roster.put(member.get("name").getAsString(), member.get("id").getAsInt());
        });
        if (!roster.equals(members)) {
            members = roster;
            snapshot = true;
        }
        if (socket != null || !result.has("ticket")) return;

        String url = result.get("url").getAsString();
        HttpUrl base = stopRequest.url();
        if (!url.startsWith(base.isHttps() ? "wss://" : "ws://")) return;
        Request request = new Request.Builder().url(url).build();
        if (!base.newBuilder().encodedPath("/live").build().equals(request.url())) return;
        String auth = gson.toJson(Map.of("ticket", result.get("ticket").getAsString()));
        lastHeartbeat = System.nanoTime();
        // RuneLite's shared scheduler can be blocked by a pending HTTP upload.
        buffer = new LiveFrameBuffer();
        encoder = Executors.newSingleThreadExecutor(task -> new Thread(task, "GIM Hub live encoder"));
        socket = sockets.newWebSocket(request, new WebSocketListener() {
            @Override
            public void onOpen(WebSocket ws, Response response) {
                ws.send(auth);
            }

            @Override
            public void onMessage(WebSocket ws, String text) {
                updateViewers(ws, text);
            }

            @Override
            public void onFailure(WebSocket ws, Throwable cause, Response response) {
                disconnectIfCurrent(ws);
            }

            @Override
            public void onClosing(WebSocket ws, int code, String reason) {
                disconnectIfCurrent(ws);
            }
        });
    }

    private synchronized void updateViewers(WebSocket ws, String text) {
        if (socket != ws) return;
        try {
            JsonObject data = gson.fromJson(text, JsonObject.class);
            if ("viewers".equals(data.get("type").getAsString())) {
                int count = data.get("count").getAsInt();
                if (count > 0) {
                    lastHeartbeat = System.nanoTime();
                    snapshot |= viewers == 0
                            || data.has("snapshot") && data.get("snapshot").getAsBoolean();
                    viewers = count;
                    return;
                }
            }
        } catch (RuntimeException e) {
            log.debug("Invalid viewer notification");
        }
        disconnect();
    }

    private synchronized void disconnectIfCurrent(WebSocket ws) {
        if (socket == ws) disconnect();
    }

    synchronized void sceneryChanged(TileObject object) {
        if (capture != null) capture.terrain.sceneryChanged(object);
    }

    synchronized void onHitsplatApplied(HitsplatApplied event) {
        if (capture != null) capture.onHitsplatApplied(event);
    }

    synchronized void tick() {
        if (socket == null) return;
        long now = System.nanoTime();
        if (now - lastHeartbeat >= VIEWER_TIMEOUT) {
            disconnect();
            return;
        }
        if (viewers == 0) return;
        if (client.getGameState() != GameState.LOGGED_IN || client.getLocalPlayer() == null) return;
        if (client.getAccountHash() != owner.accountHash
                || !owner.ownedPlayer.equals(client.getLocalPlayer().getName())) {
            stop();
            return;
        }
        if (socket.queueSize() == 0) {
            ByteString ready = buffer.poll(now);
            if (ready != null && !socket.send(ready)) {
                disconnect();
                return;
            }
        }
        if (encoding || now - lastFrame < FRAME_INTERVAL) return;
        lastFrame = now;
        try {
            if (capture == null) capture = new LiveCapture(client, members);
            else if (snapshot) capture.setMembers(members);
            JsonObject frame = capture.frame(snapshot);
            if (frame == null) return;
            WebSocket target = socket;
            encoding = true;
            snapshot = false;
            encoder.execute(() -> encode(target, frame));
        } catch (RuntimeException e) {
            log.debug("Live capture stopped", e);
            disconnect();
        }
    }

    private void encode(WebSocket target, JsonObject frame) {
        try {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            output.write(frame.has("reset") ? 1 : 0);
            try (OutputStreamWriter writer =
                    new OutputStreamWriter(new GZIPOutputStream(output), StandardCharsets.UTF_8)) {
                gson.toJson(frame, writer);
            }
            ByteString bytes = ByteString.of(output.toByteArray());
            synchronized (this) {
                if (socket != target) return;
                encoding = false;
                // Dropping a delta would invalidate all following frames.
                if (!buffer.offer(bytes, System.nanoTime())) {
                    log.debug("Live frame buffer full");
                    disconnect();
                }
            }
        } catch (IOException | RuntimeException e) {
            disconnectIfCurrent(target);
            log.debug("Live encoding stopped", e);
        }
    }

    @Override
    public Dimension render(Graphics2D graphics) {
        int count = viewers;
        if (count == 0) return null;
        String label = "GIM Hub live: " + count + (count == 1 ? " viewer" : " viewers");
        int width = graphics.getFontMetrics().stringWidth(label) + 12;
        graphics.setColor(new Color(120, 10, 10, 220));
        graphics.fillRect(0, 0, width, 22);
        graphics.setColor(Color.WHITE);
        graphics.drawString(label, 6, 16);
        return new Dimension(width, 22);
    }
}
