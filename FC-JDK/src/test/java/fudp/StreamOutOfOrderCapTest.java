package fudp;

import fudp.stream.FlowControlViolationException;
import fudp.stream.Stream;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A stream stuck behind a lost packet must not buffer the rest of a large
 * message in RAM: out-of-order data is capped well below the 100 MB stream
 * window, while the gap-filling in-order frame is always accepted.
 */
public class StreamOutOfOrderCapTest {

    private static final int CHUNK = 64 * 1024;
    private static final long CAP = 64L * 1024 * 1024;

    @Test
    public void outOfOrderDataIsCappedBehindAGap() {
        Stream stream = new Stream(1);
        // Offset 0 is "lost": everything from CHUNK on is out of order.
        long offset = CHUNK;
        int accepted = 0;
        FlowControlViolationException hit = null;
        try {
            while (offset < 200L * 1024 * 1024) {
                stream.onDataReceived(offset, new byte[CHUNK], false);
                offset += CHUNK;
                accepted++;
            }
        } catch (FlowControlViolationException e) {
            hit = e;
        }
        assertNotNull(hit, "buffering behind a gap must stop");
        assertEquals(CAP / CHUNK, accepted, "stops at the 64 MB out-of-order cap");
        assertTrue(stream.getBufferedBytes() <= CAP);
    }

    @Test
    public void gapFillingFrameIsAcceptedAtTheCapAndDrainsTheBuffer() {
        Stream stream = new Stream(1);
        long offset = CHUNK;
        while (stream.getBufferedBytes() + CHUNK <= CAP) {
            stream.onDataReceived(offset, new byte[CHUNK], false);
            offset += CHUNK;
        }
        byte[] drained = stream.onDataReceived(0, new byte[CHUNK], false);
        assertNotNull(drained);
        assertEquals(offset, drained.length, "the whole contiguous run is delivered");
        assertEquals(0, stream.getBufferedBytes());
    }
}
