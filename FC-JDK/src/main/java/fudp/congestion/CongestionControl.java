package fudp.congestion;

import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * CUBIC-based congestion control.
 *
 * The CUBIC growth function operates on the window measured in PACKETS
 * (MSS units), per RFC 8312 — running it on a byte-denominated window makes
 * K = cbrt(wMax*(1-beta)/C) come out in the tens of seconds (e.g. 47s for a
 * 137KB window), freezing all growth between loss events while each loss
 * still multiplies the window down by beta. That asymmetry pinned real-WAN
 * uploads at the minimum window (~35KB/s on a 1MB/s path).
 *
 * Thread safety: onSend() is called from the sender thread, onAck() from the
 * ACK-processing thread, and canSend() from the sender thread.  All methods
 * that mutate shared state are synchronized to prevent lost updates on
 * compound read-modify-write sequences (e.g. bytesInFlight += n).
 */
public class CongestionControl {

    // Initial window: generous to avoid slow ramp-up (especially localhost)
    private static final long INITIAL_WINDOW = 120000;
    // Minimum window: must allow at least several MTU-sized packets in flight.
    // Too small (e.g. 2400 = less than 2 packets for 1350-byte MTU) causes
    // the sender to stall after a congestion collapse with almost no recovery.
    private static final long MIN_WINDOW = 14400; // ~10 packets for 1350-byte MTU
    private static final long MAX_WINDOW = 100_000_000; // 100 MB

    // Segment size used to convert the byte window into CUBIC's packet units.
    // An estimate of the typical full packet is sufficient (RFC 8312 only
    // needs a consistent unit); internet MTU config sends ~1350-byte packets.
    private static final double MSS = 1350.0;

    // CUBIC parameters
    private static final double BETA = 0.7;
    private static final double C = 0.4;

    // Random-loss tolerance. On radio and cross-border paths packets are
    // lost at a steady rate that has nothing to do with our sending rate;
    // cutting the window by 30% on each such loss drives it to a trickle
    // (field 2026-12-09: China mobile to a Singapore server, ~2% loss, a
    // 22MB download slid from ~700KB/s to ~90KB/s). A loss is taken for
    // random only when BOTH congestion signals are absent:
    //  - no queue in the RTT (after TCP Veno): srtt - minRtt below
    //    max(RANDOM_LOSS_MIN_QUEUE_MS, minRtt/4) — a real bottleneck queue
    //    raises the RTT before it overflows;
    //  - a low loss rate (after BBRv2's loss threshold): at most
    //    LOSS_TOLERANCE of the bytes resolved in the last 1-2 s were lost,
    //    over at least LOSS_RATE_MIN_BYTES — a policer or a queue-less
    //    bottleneck drops a fast-growing share once the rate exceeds it.
    // A random loss leaves the window and the CUBIC epoch untouched (it is
    // only counted): even a mild cut restarts the epoch at the flat start of
    // the cubic curve, and one such restart per second froze the window.
    // Any other loss gets the full BETA cut as before. Without a cut the
    // window grows until a queue raises the RTT or the loss rate passes
    // LOSS_TOLERANCE — then the next loss is a congestion cut.
    private static final long RANDOM_LOSS_MIN_QUEUE_MS = 10;
    private static final double LOSS_TOLERANCE = 0.05;
    private static final long LOSS_RATE_MIN_BYTES = 30_000;
    private static final long LOSS_RATE_BUCKET_MS = 1000;

    private long congestionWindow;
    private long ssthresh;
    private final AtomicLong bytesInFlight = new AtomicLong(0);

    // CUBIC state
    private long wMax;
    private long epochStart;
    private long randomLosses;
    private long congestionCuts;

    // Loss rate over two 1 s buckets (current + previous).
    private long bucketStartMs;
    private long ackedCur, lostCur, ackedPrev, lostPrev;
    private State state;

    public enum State {
        SLOW_START,
        CONGESTION_AVOIDANCE,
        RECOVERY
    }

    // Time source; tests substitute a manual clock.
    private final LongSupplier clock;

    public CongestionControl() {
        this(System::currentTimeMillis);
    }

    /** For tests: a controller driven by the given millisecond clock. */
    CongestionControl(LongSupplier clock) {
        this.clock = clock;
        this.congestionWindow = INITIAL_WINDOW;
        this.ssthresh = Long.MAX_VALUE;
        this.state = State.SLOW_START;
        this.epochStart = clock.getAsLong();
    }

    /**
     * Called when bytes are acknowledged.
     */
    public synchronized void onAck(int ackedBytes) {
        rollBuckets(clock.getAsLong());
        ackedCur += ackedBytes;
        bytesInFlight.addAndGet(-ackedBytes);
        if (bytesInFlight.get() < 0) bytesInFlight.set(0);

        switch (state) {
            case SLOW_START -> {
                congestionWindow += ackedBytes;
                if (congestionWindow >= ssthresh) {
                    state = State.CONGESTION_AVOIDANCE;
                    epochStart = clock.getAsLong();
                    wMax = congestionWindow;
                }
            }
            case CONGESTION_AVOIDANCE, RECOVERY -> {
                // CUBIC growth function in packet (MSS) units per RFC 8312:
                //   K = cbrt(W_max * (1-beta) / C), W in packets, K in seconds
                //   W_cubic(t) = C * (t-K)^3 + W_max
                // At t=0 this equals beta*W_max (the post-loss window), rises
                // back to W_max by t=K (a few seconds), then probes beyond it.
                double t = (clock.getAsLong() - epochStart) / 1000.0;
                double wMaxPkts = wMax / MSS;
                double k = Math.cbrt(wMaxPkts * (1 - BETA) / C);
                double targetPkts = C * Math.pow(t - k, 3) + wMaxPkts;
                long target = (long) (targetPkts * MSS);

                // Reno-style AIMD floor (~1 MSS per window of ACKed data), so
                // growth never stalls in the flat region of the cubic curve.
                long renoIncrement = Math.max(1,
                        (long) (MSS * ackedBytes / Math.max(1, congestionWindow)));

                // Growth per ACK is capped at HALF the ACKed byte count, so the
                // window grows at most 1.5x per round trip (RFC 9438 §4.2
                // clamps the CUBIC target to 1.5 * cwnd). Without it, a target
                // that ran far ahead of the window -- after an idle or
                // app-limited period, or a long epoch with no congestion cut
                // (random losses do not cut, see onLoss) -- grew the window at
                // the slow-start rate, doubling every round trip.
                long growth = Math.max(renoIncrement, target - congestionWindow);
                growth = Math.min(growth, Math.max(1, ackedBytes / 2));
                if (growth > 0) {
                    congestionWindow += growth;
                }

                if (state == State.RECOVERY) {
                    state = State.CONGESTION_AVOIDANCE;
                }
            }
        }

        // Cap the window
        congestionWindow = Math.min(congestionWindow, MAX_WINDOW);
    }

    /**
     * Called when packet loss is detected. A loss while the RTT shows no
     * queue and the recent loss rate is tolerable is taken for random and
     * leaves the window alone; otherwise — and always in slow start — the
     * full BETA cut applies.
     *
     * @param smoothedRttMs current smoothed RTT
     * @param minRttMs lowest RTT seen on the path (&lt;= 0 = unknown, e.g.
     *                 no RTT sample yet: the loss counts as congestion)
     * @return true if the window was cut, false if the loss was taken for
     *         random and the window left alone
     */
    public synchronized boolean onLoss(long smoothedRttMs, long minRttMs) {
        rollBuckets(clock.getAsLong());
        // Slow start ends on its first loss exactly as before: the RTT and
        // loss-rate signals lag a window that doubles every round trip, so
        // tolerating loss there overshoots the bottleneck queue.
        if (state != State.SLOW_START
                && isRandomLoss(smoothedRttMs, minRttMs) && lossRateTolerable()) {
            randomLosses++;
            return false;
        }
        cut(BETA);
        congestionCuts++;
        return true;
    }

    /** No queue in the RTT: srtt - minRtt below max(10ms, minRtt/4). */
    static boolean isRandomLoss(long smoothedRttMs, long minRttMs) {
        if (minRttMs <= 0 || smoothedRttMs <= 0) return false;
        long queueMs = smoothedRttMs - minRttMs;
        return queueMs < Math.max(RANDOM_LOSS_MIN_QUEUE_MS, minRttMs / 4);
    }

    /** Loss rate is known (enough bytes resolved) and at most LOSS_TOLERANCE. */
    private boolean lossRateTolerable() {
        long lost = lostCur + lostPrev;
        long total = lost + ackedCur + ackedPrev;
        if (total < LOSS_RATE_MIN_BYTES) return false;
        return lost <= LOSS_TOLERANCE * total;
    }

    /** Recent loss rate (0..1), or -1 if too few bytes were resolved. */
    public synchronized double getRecentLossRate() {
        rollBuckets(clock.getAsLong());
        long lost = lostCur + lostPrev;
        long total = lost + ackedCur + ackedPrev;
        return total < LOSS_RATE_MIN_BYTES ? -1 : (double) lost / total;
    }

    private void rollBuckets(long now) {
        if (now - bucketStartMs < LOSS_RATE_BUCKET_MS) return;
        if (now - bucketStartMs < 2 * LOSS_RATE_BUCKET_MS) {
            ackedPrev = ackedCur;
            lostPrev = lostCur;
        } else {
            ackedPrev = 0;
            lostPrev = 0;
        }
        ackedCur = 0;
        lostCur = 0;
        bucketStartMs = now;
    }

    private void cut(double beta) {
        wMax = congestionWindow;
        congestionWindow = (long) (congestionWindow * beta);
        congestionWindow = Math.max(congestionWindow, MIN_WINDOW);
        ssthresh = congestionWindow;
        state = State.RECOVERY;
        epochStart = clock.getAsLong();
    }

    public synchronized long getRandomLosses() {
        return randomLosses;
    }

    public synchronized long getCongestionCuts() {
        return congestionCuts;
    }

    /**
     * Called when bytes are sent.  Uses AtomicLong so it never races with
     * onAck's decrement.
     */
    public void onSend(int sentBytes) {
        bytesInFlight.addAndGet(sentBytes);
    }

    /**
     * Called when a packet is removed for retransmission (not a successful ACK).
     * Only decrements bytesInFlight without any congestion window growth.
     * This prevents bytesInFlight leaks when packets are retransmitted:
     * the old packet's bytes are subtracted, and the new retransmitted packet
     * will add its bytes via onSend().
     */
    public void onRetransmitRemove(int removedBytes) {
        bytesInFlight.addAndGet(-removedBytes);
        if (bytesInFlight.get() < 0) bytesInFlight.set(0);
    }

    /**
     * Called once per packet when its loss is first detected by an ACK gap:
     * its bytes count toward the recent loss rate. Timeout-only losses are
     * not counted -- on jittery paths a single RTT spike expires the whole
     * flight, and counting that would push the rate past LOSS_TOLERANCE.
     * Does not touch bytesInFlight or the window.
     */
    public synchronized void onLossDetected(int lostBytes) {
        rollBuckets(clock.getAsLong());
        lostCur += lostBytes;
    }

    /**
     * Called when a packet counted by {@link #onLossDetected} is ACKed after
     * all (reordering, not loss): its bytes come off the recent loss count.
     */
    public synchronized void onSpuriousLoss(int bytes) {
        rollBuckets(clock.getAsLong());
        long fromCur = Math.min(bytes, lostCur);
        lostCur -= fromCur;
        lostPrev -= Math.min(bytes - fromCur, lostPrev);
    }

    /**
     * Atomically check if we can send and reserve the bytes.
     * Combines canSend() + onSend() into a single synchronized operation.
     * @return true if the bytes were reserved, false if congestion window is full
     */
    public synchronized boolean trySend(int bytes) {
        if (bytesInFlight.get() + bytes <= congestionWindow) {
            bytesInFlight.addAndGet(bytes);
            return true;
        }
        return false;
    }

    /**
     * Check if we can send more data.
     */
    public synchronized boolean canSend(int bytes) {
        return bytesInFlight.get() + bytes <= congestionWindow;
    }

    /**
     * Get available window.
     */
    public synchronized long getAvailableWindow() {
        return Math.max(0, congestionWindow - bytesInFlight.get());
    }

    public synchronized long getCongestionWindow() {
        return congestionWindow;
    }

    public long getBytesInFlight() {
        return bytesInFlight.get();
    }

    public synchronized State getState() {
        return state;
    }

    /**
     * Reset to initial state.
     */
    public synchronized void reset() {
        this.congestionWindow = INITIAL_WINDOW;
        this.ssthresh = Long.MAX_VALUE;
        this.bytesInFlight.set(0);
        this.state = State.SLOW_START;
        this.epochStart = clock.getAsLong();
        this.bucketStartMs = 0;
        this.ackedCur = this.lostCur = this.ackedPrev = this.lostPrev = 0;
        this.randomLosses = 0;
        this.congestionCuts = 0;
    }

    @Override
    public String toString() {
        return String.format("CC[cwnd=%d, ssthresh=%d, inFlight=%d, state=%s, randomLosses=%d, congestionCuts=%d]",
                congestionWindow, ssthresh, bytesInFlight.get(), state, randomLosses, congestionCuts);
    }
}
