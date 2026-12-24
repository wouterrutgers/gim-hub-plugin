package gimhub;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.concurrent.TimeUnit;
import okio.ByteString;
import org.junit.Test;

public class LiveFrameBufferTest {
    @Test
    public void eachFrameWaitsFifteenSecondsBeforeRelease() {
        LiveFrameBuffer buffer = new LiveFrameBuffer();
        ByteString snapshot = ByteString.encodeUtf8("snapshot");
        ByteString delta = ByteString.encodeUtf8("delta");
        long delay = TimeUnit.SECONDS.toNanos(15);
        long interval = TimeUnit.MILLISECONDS.toNanos(50);
        buffer.offer(snapshot, 0);
        buffer.offer(delta, interval);

        assertNull(buffer.poll(delay - 1));
        assertEquals(snapshot, buffer.poll(delay));
        assertNull(buffer.poll(delay));
        assertEquals(delta, buffer.poll(delay + interval));
    }
}
