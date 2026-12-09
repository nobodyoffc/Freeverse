package fudp.congestion;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Random-loss tolerance in {@link CongestionControl}: a loss is ignored only
 * outside slow start, with no queue in the RTT and a low recent loss rate;
 * every other loss cuts the window as before.
 */
public class CongestionControlRandomLossTest {

    /** A controller past slow start, with ~1 MB resolved and no losses. */
    private static CongestionControl inAvoidance() {
        CongestionControl cc = new CongestionControl();
        assertTrue(cc.onLoss(400, 300)); // leaves slow start (full cut)
        for (int i = 0; i < 800; i++) {
            cc.onSend(1300);
            cc.onAck(1300);
        }
        assertNotEquals(CongestionControl.State.SLOW_START, cc.getState());
        return cc;
    }

    @Test
    public void lossWithoutQueueAndLowLossRateLeavesTheWindowAlone() {
        CongestionControl cc = inAvoidance();
        long before = cc.getCongestionWindow();
        cc.onLossDetected(1300);
        assertFalse(cc.onLoss(305, 300), "no queue, ~0.1% loss: random, no cut");
        assertEquals(before, cc.getCongestionWindow());
        assertEquals(1, cc.getRandomLosses());
    }

    @Test
    public void lossWithAQueueInTheRttCutsTheWindow() {
        CongestionControl cc = inAvoidance();
        long before = cc.getCongestionWindow();
        cc.onLossDetected(1300);
        assertTrue(cc.onLoss(400, 300), "100ms of queue on a 300ms path: congestion");
        assertEquals((long) (before * 0.7), cc.getCongestionWindow());
    }

    @Test
    public void highLossRateCutsTheWindowEvenWithoutAQueue() {
        CongestionControl cc = inAvoidance();
        cc.onLossDetected(100_000); // ~9% of the bytes resolved recently
        long before = cc.getCongestionWindow();
        assertTrue(cc.onLoss(300, 300), "a policer: no queue but a high loss rate");
        assertTrue(cc.getCongestionWindow() < before);
    }

    @Test
    public void slowStartAlwaysEndsOnItsFirstLoss() {
        CongestionControl cc = new CongestionControl();
        for (int i = 0; i < 100; i++) {
            cc.onSend(1300);
            cc.onAck(1300);
        }
        long before = cc.getCongestionWindow();
        assertTrue(cc.onLoss(300, 300));
        assertTrue(cc.getCongestionWindow() < before);
        assertNotEquals(CongestionControl.State.SLOW_START, cc.getState());
    }

    @Test
    public void unknownLossRateCountsAsCongestion() {
        CongestionControl cc = new CongestionControl();
        assertTrue(cc.onLoss(400, 300)); // out of slow start, nothing resolved since
        long before = cc.getCongestionWindow();
        assertTrue(cc.onLoss(300, 300), "too few bytes to know the loss rate");
        assertTrue(cc.getCongestionWindow() < before);
    }

    @Test
    public void aLossLaterAckedComesOffTheLossRate() {
        CongestionControl cc = inAvoidance();
        cc.onLossDetected(100_000);
        assertTrue(cc.getRecentLossRate() > 0.05);
        cc.onSpuriousLoss(100_000);
        assertEquals(0.0, cc.getRecentLossRate(), 1e-9);
        cc.onSpuriousLoss(5_000); // never below zero
        assertEquals(0.0, cc.getRecentLossRate(), 1e-9);
    }

    @Test
    public void windowGrowsAtMostOneAndAHalfTimesPerRoundTrip() {
        long[] now = {1_000_000};
        CongestionControl cc = new CongestionControl(() -> now[0]);
        assertTrue(cc.onLoss(400, 300)); // leave slow start; the CUBIC epoch starts now
        // 20 s with no further cut (random losses do not cut): the CUBIC
        // target runs far ahead of the window.
        now[0] += 20_000;
        long before = cc.getCongestionWindow();
        int acked = 0;
        while (acked < before) { // one window's worth of ACKs ~ one round trip
            cc.onSend(1300);
            cc.onAck(1300);
            acked += 1300;
        }
        assertTrue(cc.getCongestionWindow() <= before + before / 2 + 1300,
                "grew from " + before + " to " + cc.getCongestionWindow() + " in one window");
    }

    @Test
    public void resetClearsTheCounters() {
        CongestionControl cc = inAvoidance();
        cc.onLoss(305, 300);
        assertTrue(cc.getRandomLosses() + cc.getCongestionCuts() > 0);
        cc.reset();
        assertEquals(0, cc.getRandomLosses());
        assertEquals(0, cc.getCongestionCuts());
        assertEquals(-1, cc.getRecentLossRate(), 1e-9);
    }

    @Test
    public void queueThresholdIsTheLargerOfTenMsAndAQuarterOfMinRtt() {
        assertTrue(CongestionControl.isRandomLoss(374, 300));   // 74 < 75
        assertFalse(CongestionControl.isRandomLoss(375, 300));  // 75
        assertTrue(CongestionControl.isRandomLoss(29, 20));     // 9 < max(10, 5)
        assertFalse(CongestionControl.isRandomLoss(30, 20));
        assertFalse(CongestionControl.isRandomLoss(300, 0));    // unknown minRtt
    }
}
