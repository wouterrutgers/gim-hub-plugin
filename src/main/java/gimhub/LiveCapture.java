package gimhub;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import gimhub.items.containers.InventoryItems;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import lombok.EqualsAndHashCode;
import lombok.RequiredArgsConstructor;
import lombok.Value;
import net.runelite.api.Actor;
import net.runelite.api.ActorSpotAnim;
import net.runelite.api.Animation;
import net.runelite.api.Client;
import net.runelite.api.ColorTextureOverride;
import net.runelite.api.GameState;
import net.runelite.api.GraphicsObject;
import net.runelite.api.Hitsplat;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPC;
import net.runelite.api.NPCComposition;
import net.runelite.api.NpcOverrides;
import net.runelite.api.Perspective;
import net.runelite.api.Player;
import net.runelite.api.PlayerComposition;
import net.runelite.api.Projectile;
import net.runelite.api.Skill;
import net.runelite.api.WorldEntity;
import net.runelite.api.WorldView;
import net.runelite.api.clan.ClanID;
import net.runelite.api.clan.ClanSettings;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.gameval.InventoryID;

/** Client thread only. A capture belongs to a single active viewing session. */
final class LiveCapture {
    private static final double JAU14 = 2 * Math.PI / 16384;
    private static final int RANGE = 12 * Perspective.LOCAL_TILE_SIZE;

    private final Client client;
    private final LiveTerrain terrain;
    private final Map<String, Integer> members = new HashMap<>();
    private final Map<Actor, List<Hitsplat>> hits = new IdentityHashMap<>();
    private final long started = System.nanoTime();
    private final Map<Object, State> actors = new IdentityHashMap<>();
    private long lastSent;
    private int sample;
    private int sequence;
    private int visible;
    private Player local;
    private JsonArray lastCamera;
    private int serial;
    private WorldView scene;
    private WorldEntity boat;
    private int boatHeight;
    private int baseX;
    private int baseY;
    private int plane;
    private JsonObject lastHud;

    LiveCapture(Client client, Map<String, Integer> members) {
        this.client = client;
        terrain = new LiveTerrain(client);
        setMembers(members);
    }

    void setMembers(Map<String, Integer> members) {
        this.members.clear();
        members.forEach((name, id) -> this.members.put(normalize(name), id));
    }

    void onHitsplatApplied(HitsplatApplied event) {
        Actor actor = event.getActor();
        if (actor instanceof Player || actor instanceof NPC) {
            hits.computeIfAbsent(actor, key -> new ArrayList<>()).add(event.getHitsplat());
        }
    }

    JsonObject frame(boolean snapshot) {
        Player player = client.getLocalPlayer();
        WorldView view = client.getTopLevelWorldView();
        if (client.getGameState() != GameState.LOGGED_IN
                || player == null
                || view == null
                || client.getViewportWidth() <= 0
                || client.getViewportHeight() <= 0
                || client.getScale() <= 0) {
            scene = null;
            return null;
        }
        WorldView playerView = player.getWorldView();
        LocalPoint center = player.getLocalLocation();
        WorldEntity currentBoat = null;
        if (playerView != view) {
            currentBoat = view.worldEntities().byIndex(playerView.getId());
            if (currentBoat == null) {
                scene = null;
                return null;
            }
            center = currentBoat.transformToMainWorld(center);
            LocalPoint origin = currentBoat.getLocalLocation();
            boatHeight = view.getTileHeight(origin.getX(), origin.getY(), view.getPlane());
        }
        if (scene != view
                || boat != currentBoat
                || local != player
                || baseX != view.getBaseX()
                || baseY != view.getBaseY()
                || plane != view.getPlane()) {
            snapshot = true;
            local = player;
            boat = currentBoat;
            scene = view;
            baseX = view.getBaseX();
            baseY = view.getBaseY();
            plane = view.getPlane();
            actors.clear();
            hits.clear();
        }
        JsonObject frame = new JsonObject();
        sample++;
        if (snapshot) {
            frame.addProperty("reset", true);
            frame.addProperty("revision", client.getRevision());
            frame.addProperty("brightness", client.getTextureProvider().getBrightness());
            for (State state : actors.values()) state.pose = null;
            lastCamera = null;
            lastHud = null;
        }
        JsonArray camera = camera();
        if (!camera.equals(lastCamera)) {
            int end = camera.size();
            while (lastCamera != null && end > 0 && camera.get(end - 1).equals(lastCamera.get(end - 1))) end--;
            JsonArray prefix = new JsonArray(end);
            for (int i = 0; i < end; i++) prefix.add(camera.get(i));
            frame.add("camera", prefix);
            lastCamera = camera;
        }
        JsonObject hud = hud();
        if (!hud.equals(lastHud)) {
            JsonObject delta = new JsonObject();
            for (String key : hud.keySet()) {
                if (lastHud == null || !hud.get(key).equals(lastHud.get(key))) delta.add(key, hud.get(key));
            }
            frame.add("hud", delta);
            lastHud = hud;
        }
        JsonArray ground = terrain.update(snapshot, center, boat == null ? null : playerView);
        if (ground != null) frame.add("terrain", ground);
        JsonArray changed = actors(player, center);
        if (changed.size() > 0) frame.add("actors", changed);
        JsonArray removed = new JsonArray();
        actors.values().removeIf(state -> {
            if (state.seen == sample) return false;
            removed.add(state.id);
            return true;
        });
        if (!snapshot && removed.size() > 0) frame.add("removed", removed);

        long time = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        if (frame.size() == 0 && time - lastSent < 3000) return null;
        lastSent = time;
        frame.addProperty("version", 3);
        frame.addProperty("seq", ++sequence);
        frame.addProperty("t", time);
        return frame;
    }

    private JsonArray camera() {
        boolean gpu = client.isGpu()
                && Float.isFinite(client.getCameraFpX())
                && Float.isFinite(client.getCameraFpY())
                && Float.isFinite(client.getCameraFpZ())
                && Float.isFinite(client.getCameraFpYaw())
                && Float.isFinite(client.getCameraFpPitch());
        JsonArray camera = new JsonArray();
        camera.add(gpu ? client.getCameraFpX() : client.getCameraX());
        camera.add(gpu ? client.getCameraFpY() : client.getCameraY());
        camera.add(gpu ? client.getCameraFpZ() : client.getCameraZ());
        camera.add(gpu ? client.getCameraFpYaw() : client.getCameraYaw() * JAU14);
        camera.add(gpu ? client.getCameraFpPitch() : client.getCameraPitch() * JAU14);
        camera.add(client.getScale());
        camera.add(client.getViewportWidth());
        camera.add(client.getViewportHeight());
        return camera;
    }

    private JsonObject hud() {
        JsonObject hud = new JsonObject();
        hud.add("health", levels(Skill.HITPOINTS));
        hud.add("prayer", levels(Skill.PRAYER));
        JsonArray inventory = new JsonArray();
        ItemContainer container = client.getItemContainer(InventoryID.INV);
        for (int i = 0; i < InventoryItems.SIZE; i++) {
            Item item = container == null ? null : container.getItem(i);
            inventory.add(item == null ? -1 : item.getId());
            inventory.add(item == null || item.getId() < 0 ? 0 : item.getQuantity());
        }
        hud.add("inventory", inventory);
        return hud;
    }

    private JsonArray levels(Skill skill) {
        JsonArray levels = new JsonArray();
        levels.add(client.getBoostedSkillLevel(skill));
        levels.add(client.getRealSkillLevel(skill));
        return levels;
    }

    private JsonArray actors(Player player, LocalPoint center) {
        int cycle = client.getGameCycle();
        hits.values().removeIf(list -> {
            list.removeIf(hit -> hit.getDisappearsOnGameCycle() <= cycle);
            return list.isEmpty();
        });
        JsonArray result = new JsonArray();
        visible = 0;
        actor(result, player, "self", member(player, true));
        if (boat != null) nearbyActors(result, boat.getWorldView(), player.getLocalLocation());
        nearbyActors(result, scene, center);
        for (Projectile projectile : client.getProjectiles()) {
            if (visible >= 2048) break;
            if (projectile.getStartCycle() > cycle
                    || projectile.getEndCycle() < cycle
                    || projectile.getSourceLevel() != plane
                    || Math.abs(projectile.getX() - center.getX()) > RANGE
                    || Math.abs(projectile.getY() - center.getY()) > RANGE) continue;
            Pose pose =
                    new Pose("effects", projectile.getId(), projectile.getAnimation(), projectile.getAnimationFrame());
            pose.projectile = true;
            Transform transform = new Transform(
                    (int) projectile.getX(),
                    (int) projectile.getY(),
                    (int) projectile.getZ(),
                    projectile.getOrientation(),
                    null,
                    null);
            draw(result, projectile, "r", transform, pose);
        }
        for (GraphicsObject effect : scene.getGraphicsObjects()) {
            if (visible >= 2048) break;
            if (effect.getLevel() != plane || effect.finished() || effect.getStartCycle() > cycle) continue;
            LocalPoint point = effect.getLocation();
            if (point.distanceTo(center) > RANGE) continue;
            Pose pose = new Pose("effects", effect.getId(), effect.getAnimation(), effect.getAnimationFrame());
            Transform transform = new Transform(point.getX(), point.getY(), effect.getZ(), 0, null, null);
            draw(result, effect, "g", transform, pose);
        }
        for (LiveTerrain.MovingScenery scenery : terrain.moving) {
            if (visible >= 2048) break;
            Pose pose = new Pose(
                    "objects",
                    scenery.id,
                    scenery.animation == null ? null : scenery.animation.getAnimation(),
                    scenery.animation == null ? 0 : scenery.animation.getAnimFrame());
            pose.part = scenery.part;
            pose.type = scenery.type;
            pose.rotation = scenery.rotation;
            pose.region = scenery.region;
            Transform transform = scenery.onBoat
                    ? onDeck(
                            new LocalPoint(scenery.x, scenery.y, boat.getWorldView()),
                            scenery.z,
                            scenery.orientation,
                            null,
                            null)
                    : new Transform(scenery.x, scenery.y, scenery.z, scenery.orientation, null, null);
            draw(result, scenery.key, "scenery:", transform, pose);
        }
        return result;
    }

    private static String normalize(String name) {
        return name.replace('\u00a0', ' ').replace('_', ' ').toLowerCase(Locale.ROOT);
    }

    private Integer member(Player player, boolean self) {
        String name = player.getName();
        if (name == null) return null;
        // The browser resolves labels from its own roster. Never put a player name on the wire.
        Integer id = members.get(normalize(name));
        if (self || id == null) return id;
        ClanSettings roster = client.getClanSettings(ClanID.GROUP_IRONMAN);
        return roster != null && roster.findMember(name) != null ? id : null;
    }

    private void nearbyActors(JsonArray result, WorldView view, LocalPoint center) {
        for (NPC npc : view.npcs()) {
            if (visible >= 2048) break;
            if (npc.getLocalLocation().distanceTo(center) <= RANGE) actor(result, npc, "n", null);
        }
        for (Player other : view.players()) {
            if (visible >= 2048) break;
            if (other != local && other.getLocalLocation().distanceTo(center) <= RANGE) {
                actor(result, other, "p", member(other, false));
            }
        }
    }

    private Transform onDeck(LocalPoint point, int z, int yaw, Integer member, JsonArray amounts) {
        LocalPoint world = boat.transformToMainWorld(point);
        return new Transform(
                world.getX(), world.getY(), z + boatHeight, (yaw + boat.getOrientation()) & 2047, member, amounts);
    }

    private void actor(JsonArray result, Actor actor, String prefix, Integer member) {
        LocalPoint point = actor.getLocalLocation();
        if (!point.isInScene()) return;
        WorldView deck = boat == null ? null : boat.getWorldView();
        boolean onBoat = deck != null && actor.getWorldView() == deck;
        int z = onBoat
                ? deck.getTileHeight(point.getX(), point.getY(), deck.getPlane())
                : Perspective.getFootprintTileHeight(client, point, plane, actor.getFootprintSize());
        z -= actor.getAnimationHeightOffset();
        Pose pose = actor instanceof NPC
                ? new Pose("npcs", ((NPC) actor).getId(), actor.getAnimation(), actor.getAnimationFrame())
                : new Pose("player", -1, actor.getAnimation(), actor.getAnimationFrame());
        pose.movement = actor.getPoseAnimation();
        pose.movementFrame = actor.getPoseAnimationFrame();
        for (ActorSpotAnim anim : actor.getSpotAnims()) {
            if (anim.getFrame() < 0 || anim.getStartCycle() > client.getGameCycle()) continue;
            if (pose.spots == null) pose.spots = new ArrayList<>();
            pose.spots.add(new Spot(anim.getId(), anim.getFrame(), anim.getHeight(), anim.getStartCycle()));
        }
        if (actor instanceof Player) {
            applyPlayerAppearance(pose, ((Player) actor).getPlayerComposition());
        } else if (actor instanceof NPC) {
            applyNpcAppearance(pose, (NPC) actor);
        }
        JsonArray amounts = null;
        if (hits.containsKey(actor)) {
            amounts = new JsonArray();
            for (Hitsplat hit : hits.get(actor)) amounts.add(hit.getAmount());
        }
        Transform transform = onBoat
                ? onDeck(point, z, actor.getCurrentOrientation(), member, amounts)
                : new Transform(point.getX(), point.getY(), z, actor.getCurrentOrientation(), member, amounts);
        draw(result, actor, prefix, transform, pose);
    }

    private static void applyPlayerAppearance(Pose pose, PlayerComposition appearance) {
        if (appearance == null) return;
        pose.npc = appearance.getTransformedNpcId();
        pose.gender = appearance.getGender();
        int[] equipment = appearance.getEquipmentIds();
        int[] colors = appearance.getColors();
        if (equipment != null) pose.equipment = equipment.clone();
        if (colors != null) pose.colors = colors.clone();
        ColorTextureOverride[] overrides = appearance.getColorTextureOverrides();
        if (overrides == null) return;
        for (int slot = 0; slot < overrides.length; slot++) {
            ColorTextureOverride override = overrides[slot];
            if (override == null) continue;
            if (pose.overrides == null) pose.overrides = new JsonObject();
            pose.overrides.add(
                    Integer.toString(slot),
                    replacements(override.getColorToReplaceWith(), override.getTextureToReplaceWith()));
        }
    }

    private static void applyNpcAppearance(Pose pose, NPC npc) {
        NpcOverrides overrides = npc.getModelOverrides();
        NPCComposition composition = npc.getTransformedComposition();
        if (composition != null) pose.models = composition.getModels();
        if (overrides != null) {
            pose.overrides = replacements(overrides.getColorToReplaceWith(), overrides.getTextureToReplaceWith());
            if (overrides.useLocalPlayer()) pose.overrides.addProperty("useLocalPlayer", true);
            if (overrides.getModelIds() != null) pose.models = overrides.getModelIds();
        }
    }

    private static JsonObject replacements(short[] colors, short[] textures) {
        JsonObject result = new JsonObject();
        if (colors != null) result.add("colors", unsigned(colors));
        if (textures != null) result.add("textures", unsigned(textures));
        return result;
    }

    private static JsonArray unsigned(short[] values) {
        JsonArray result = new JsonArray();
        for (short value : values) result.add(Short.toUnsignedInt(value));
        return result;
    }

    private static JsonArray numbers(int[] values) {
        JsonArray result = new JsonArray();
        if (values != null) {
            for (int value : values) result.add(value);
        }
        return result;
    }

    private void draw(JsonArray result, Object renderable, String prefix, Transform transform, Pose pose) {
        State state = actors.get(renderable);
        if (state == null) {
            state = new State(renderable == local ? "self" : prefix + ++serial);
            actors.put(renderable, state);
        }
        Pose previous = state.pose;
        if (pose.projectile && state.transform != null) {
            // RuneLite does not expose projectile pitch.
            Transform last = state.transform;
            double distance = Math.hypot(transform.x - last.x, transform.y - last.y);
            int dz = transform.z - last.z;
            if (distance != 0 || dz != 0) {
                pose.pitch = (int) Math.round(Math.atan2(dz, distance) * 1024 / Math.PI);
            } else if (previous != null) {
                pose.pitch = previous.pitch;
            }
        }
        boolean restarted =
                renderable instanceof Actor && previous != null && pose.animation >= 0 && pose.frame < previous.frame;
        boolean changed = restarted || !pose.equals(previous);
        if (changed || !transform.equals(state.transform)) {
            if (!changed
                    && Objects.equals(transform.member, state.transform.member)
                    && Objects.equals(transform.hits, state.transform.hits)) {
                JsonArray move = new JsonArray(5);
                move.add(state.id);
                move.add(transform.x);
                move.add(transform.y);
                move.add(transform.z);
                move.add(transform.yaw);
                result.add(move);
            } else {
                JsonObject entry = transform.json(state.id);
                if (changed) entry.add("source", pose.source(previous, restarted));
                result.add(entry);
            }
            state.transform = transform;
        }
        // Remember the latest frame even if the browser advanced it independently.
        state.pose = pose;
        state.seen = sample;
        visible++;
    }

    @RequiredArgsConstructor
    private static final class State {
        final String id;
        int seen;
        Transform transform;
        Pose pose;
    }

    @Value
    private static class Spot {
        int id;

        @EqualsAndHashCode.Exclude
        int frame;

        int height;
        int start;
    }

    @Value
    private static class Transform {
        int x;
        int y;
        int z;
        int yaw;
        Integer member;
        JsonArray hits;

        JsonObject json(String id) {
            JsonObject entry = new JsonObject();
            entry.addProperty("id", id);
            entry.addProperty("x", x);
            entry.addProperty("y", y);
            entry.addProperty("z", z);
            entry.addProperty("yaw", yaw);
            if (member != null) entry.addProperty("member", member);
            if (hits != null) entry.add("hits", hits);
            return entry;
        }
    }

    @EqualsAndHashCode
    @RequiredArgsConstructor
    private static final class Pose {
        final String kind;
        final int id;
        final int animation;

        @EqualsAndHashCode.Exclude
        final int frame;

        int movement;

        @EqualsAndHashCode.Exclude
        int movementFrame;

        int[] models;
        int[] equipment;
        int[] colors;
        int gender;
        JsonObject overrides;
        int npc = -1;
        List<Spot> spots;
        boolean projectile;
        int pitch;
        int part;
        int type;
        int rotation;
        int region;

        Pose(String kind, int id, Animation animation, int frame) {
            this(kind, id, animation == null ? -1 : animation.getId(), frame);
        }

        JsonObject source(Pose previous, boolean restarted) {
            JsonObject source = new JsonObject();
            boolean first = previous == null;
            if (first) source.addProperty("kind", kind);
            if (!"player".equals(kind) && (first || id != previous.id)) source.addProperty("id", id);
            if (first || animation != previous.animation || restarted) source.addProperty("animation", animation);
            source.addProperty("frame", frame);
            if ("player".equals(kind) || "npcs".equals(kind)) {
                if (first || movement != previous.movement) source.addProperty("movement", movement);
                source.addProperty("movementFrame", movementFrame);
            }
            if ("player".equals(kind)) {
                if (first || !Arrays.equals(equipment, previous.equipment)) source.add("equipment", numbers(equipment));
                if (first || !Arrays.equals(colors, previous.colors)) source.add("colors", numbers(colors));
                if (first || gender != previous.gender) source.addProperty("gender", gender);
                if (first ? npc >= 0 : npc != previous.npc) source.addProperty("npc", npc);
            }
            if (!Objects.equals(overrides, first ? null : previous.overrides)
                    || !Arrays.equals(models, first ? null : previous.models)) {
                JsonObject changes = overrides == null ? new JsonObject() : overrides.deepCopy();
                if (models != null) changes.add("models", numbers(models));
                source.add("overrides", changes);
            }
            if (spots != null || !first && previous.spots != null) {
                JsonArray effects = new JsonArray();
                if (spots != null) {
                    for (Spot spot : spots) effects.add(numbers(new int[] {spot.id, spot.frame, spot.height}));
                }
                source.add("spots", effects);
            }
            if (projectile) {
                if (first) source.addProperty("projectile", true);
                source.addProperty("pitch", pitch);
            }
            if ("objects".equals(kind)) {
                source.addProperty("part", part);
                source.addProperty("type", type);
                source.addProperty("rotation", rotation);
                source.addProperty("region", region);
            }
            return source;
        }
    }
}
