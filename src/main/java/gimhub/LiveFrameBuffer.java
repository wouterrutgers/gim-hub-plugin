package gimhub;

import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;
import okio.ByteString;

final class LiveFrameBuffer {
    private static final long DELAY = TimeUnit.SECONDS.toNanos(15);
    private static final int MAX_BYTES = 64 * 1024 * 1024;

    private final ArrayDeque<Frame> frames = new ArrayDeque<>();
    private int size;

    boolean offer(ByteString data, long now) {
        if (data.size() > MAX_BYTES - size) return false;
        frames.add(new Frame(data, now));
        size += data.size();
        return true;
    }

    ByteString poll(long now) {
        Frame frame = frames.peek();
        if (frame == null || now - frame.encodedAt < DELAY) return null;
        frames.remove();
        size -= frame.data.size();
        return frame.data;
    }

    private static final class Frame {
        final ByteString data;
        final long encodedAt;

        Frame(ByteString data, long encodedAt) {
            this.data = data;
            this.encodedAt = encodedAt;
        }
    }
}
