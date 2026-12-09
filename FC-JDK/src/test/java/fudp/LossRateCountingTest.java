package fudp;

import fudp.connection.PeerConnection;
import fudp.packet.frames.AckFrame;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * How {@link PeerConnection} feeds the congestion controller's recent loss
 * rate: only gap-detected losses count, each once, and a loss that is ACKed
 * after all comes off again.
 */
public class LossRateCountingTest {

    private static final int SIZE = 1300;

    private static PeerConnection connection() {
        // 50 ms floor for the timeout-based threshold, so tests run fast.
        return new PeerConnection("peer", new InetSocketAddress("127.0.0.1", 1), 1, 50);
    }

    private static void send(PeerConnection c, long from, long to) {
        for (long pn = from; pn <= to; pn++) c.recordSentPacket(pn, List.of(), SIZE, true);
    }

    private static void ack(PeerConnection c, long low, long high) {
        c.onAckReceived(high, 0, List.of(new AckFrame.AckInterval(low, high)));
    }

    @Test
    public void gapLossCountsOnceAndALateAckTakesItOff() throws Exception {
        PeerConnection c = connection();
        send(c, 0, 49);
        Thread.sleep(30);
        ack(c, 10, 49);                 // 0..9 missing behind 40 ACKed packets
        Thread.sleep(80);               // older than the gap minimum age (~1 RTT)
        assertTrue(c.detectLostPackets().gapLoss());
        c.detectLostPackets();          // detected again: still counted once
        double rate = c.getCongestionControl().getRecentLossRate();
        assertEquals(10.0 / 50, rate, 0.001, "10 of 50 packets lost");

        ack(c, 0, 49);                  // they arrived after all (reordering)
        assertEquals(0.0, c.getCongestionControl().getRecentLossRate(), 1e-9);
    }

    @Test
    public void lateAckAfterRetransmissionAlsoTakesTheLossOff() throws Exception {
        PeerConnection c = connection();
        send(c, 0, 49);
        Thread.sleep(30);
        ack(c, 10, 49);
        Thread.sleep(80);
        for (var p : c.detectLostPackets().packets()) {
            c.removeSentPacket(p.packetNumber);   // what the retransmit task does
        }
        assertTrue(c.getCongestionControl().getRecentLossRate() > 0.1);
        ack(c, 0, 9);                   // the originals were only late
        assertEquals(0.0, c.getCongestionControl().getRecentLossRate(), 1e-9);
    }

    @Test
    public void timeoutOnlyLossIsNotCounted() throws Exception {
        PeerConnection c = connection();
        send(c, 0, 29);
        ack(c, 0, 29);                  // 39 KB resolved, no loss
        send(c, 30, 49);                // then a stall: nothing ACKed past these
        Thread.sleep(300);              // well past the timeout threshold
        var detection = c.detectLostPackets();
        assertEquals(20, detection.packets().size(), "all 20 expired by timeout");
        assertFalse(detection.gapLoss());
        assertEquals(0.0, c.getCongestionControl().getRecentLossRate(), 1e-9,
                "a timeout (e.g. an RTT spike) must not raise the loss rate");
    }

    /** Out of slow start with ~1 MB resolved and no loss, via the controller only. */
    private static void warmController(PeerConnection c) {
        var cc = c.getCongestionControl();
        assertTrue(cc.onLoss(400, 300)); // leave slow start
        for (int i = 0; i < 800; i++) {
            cc.onSend(SIZE);
            cc.onAck(SIZE);
        }
    }

    @Test
    public void aRandomLossDoesNotHoldBackTheNextCongestionCut() throws Exception {
        PeerConnection c = connection();
        send(c, 0, 9);
        ack(c, 0, 9);                    // RTT sample: srtt ~ minRtt, no queue
        warmController(c);
        assertFalse(c.trySignalLoss(), "no queue, low loss: random, no cut");
        c.getCongestionControl().onLossDetected(200_000); // now a high loss rate
        assertTrue(c.trySignalLoss(),
                "the random loss a moment ago must not have started the once-per-second throttle");
        assertFalse(c.trySignalLoss(), "a real cut does start it");
    }

    @Test
    public void withoutAnRttSampleALossIsCongestion() {
        PeerConnection c = connection();  // no packet ever ACKed: no RTT sample
        warmController(c);
        long before = c.getCongestionControl().getCongestionWindow();
        assertTrue(c.trySignalLoss(), "unknown RTT: the loss counts as congestion");
        assertTrue(c.getCongestionControl().getCongestionWindow() < before);
    }
}
