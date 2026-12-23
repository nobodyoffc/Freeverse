package fudp.security;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Replay attack protection using sliding window.
 * <p>
 * Windows are keyed by the sender and the connection ID the sender stamps: each
 * of a peer's connections has its own packet number sequence starting from 0.
 * They outlive our connection object, so closing a connection does not make its
 * recent packets acceptable again.
 * <p>
 * This implementation includes peer restart detection via Session Epoch:
 * Each node generates a random Session Epoch at startup.
 * When we detect that a connection's Session Epoch has changed, we know
 * the peer has restarted and we reset that connection's sliding window.
 */
public class ReplayProtection {
    private static final Logger log = LoggerFactory.getLogger(ReplayProtection.class);

    // Window must be large enough to handle out-of-order packet processing
    // in the multi-threaded executor.  With 14000+ packets for a 17MB file
    // and 4 executor threads, a window of 1024 caused 85%+ of packets to be
    // falsely marked as "too old" and dropped.
    // 65536 covers even very large transfers with ample margin (~85MB at 1350-byte MTU).
    private static final long WINDOW_SIZE = 65536;

    /** Default timestamp tolerance: ±60 seconds. Generous for NTP-synced
     *  hosts and mobile devices, tight enough that an attacker cannot replay
     *  a captured packet 8+ minutes later (the previous 500 s window). */
    public static final long DEFAULT_TIMESTAMP_TOLERANCE_MS = 60_000L;

    /** Minimum allowed tolerance (1 second) — tighter than this is too tight
     *  to handle even brief clock jitter between peers. */
    public static final long MIN_TIMESTAMP_TOLERANCE_MS = 1_000L;

    /** Maximum allowed tolerance (1 hour) — beyond this, timestamp-based
     *  replay protection becomes meaningless. */
    public static final long MAX_TIMESTAMP_TOLERANCE_MS = 3_600_000L;

    /** Default global cap on the number of replay-protection windows.
     *  Each window allocates a 65 536-bit bitmap (8 KB) so 4 096 windows ≈ 32 MB.
     *  Past this cap, the least recently touched window is evicted. */
    public static final int DEFAULT_MAX_WINDOWS = 4096;

    /** A window unused for this long is dropped (never sooner than twice the
     *  timestamp tolerance: until then it is what stops a replay). */
    static final long WINDOW_IDLE_MS = 10 * 60_000L;

    /**
     * What identifies a packet-number space: the sender, and the connection ID
     * the sender stamps in its headers. Keyed by OUR connection instead, the
     * window died with it: once a connection closed or was rebuilt, every packet
     * captured in the last minute was accepted, and executed, again.
     */
    private record WindowKey(String peerId, long remoteConnId) {}

    // Per-connection packet windows, bounded LRU.
    // We use access-ordered LinkedHashMap under a lock rather than
    // ConcurrentHashMap so eviction order is well-defined. The receive path
    // is single-threaded (Protocol.receiveLoop), so contention is minimal.
    private final LinkedHashMap<WindowKey, PacketWindow> windows;
    private final int maxWindows;
    private final long timestampToleranceMs;
    private final AtomicLong evictionCount = new AtomicLong();

    public ReplayProtection() {
        this(DEFAULT_MAX_WINDOWS, DEFAULT_TIMESTAMP_TOLERANCE_MS);
    }

    public ReplayProtection(int maxWindows) {
        this(maxWindows, DEFAULT_TIMESTAMP_TOLERANCE_MS);
    }

    public ReplayProtection(int maxWindows, long timestampToleranceMs) {
        if (maxWindows <= 0) {
            throw new IllegalArgumentException("maxWindows must be positive");
        }
        if (timestampToleranceMs < MIN_TIMESTAMP_TOLERANCE_MS
                || timestampToleranceMs > MAX_TIMESTAMP_TOLERANCE_MS) {
            throw new IllegalArgumentException(
                    "timestampToleranceMs must be between "
                    + MIN_TIMESTAMP_TOLERANCE_MS + " and " + MAX_TIMESTAMP_TOLERANCE_MS
                    + " (got " + timestampToleranceMs + ")");
        }
        this.maxWindows = maxWindows;
        this.timestampToleranceMs = timestampToleranceMs;
        // accessOrder=true → get() promotes entries; eldest is the LRU window.
        this.windows = new LinkedHashMap<>(16, 0.75f, true);
    }

    /** Active timestamp tolerance in ms (for monitoring/tests). */
    public long getTimestampToleranceMs() {
        return timestampToleranceMs;
    }

    /** Number of windows evicted under memory pressure (for monitoring). */
    public long getEvictionCount() {
        return evictionCount.get();
    }

    /** Current number of tracked windows (for monitoring). */
    public synchronized int getWindowCount() {
        return windows.size();
    }

    public enum CheckResult {
        OK,
        DUPLICATE,
        INVALID_TIMESTAMP,
        PEER_RESTART,  // Indicates peer restart detected via session epoch change
        /** No timestamp and no window to check it against: could be a replay of any age. */
        UNVERIFIED
    }

    /**
     * @param newest the packet has the highest number seen on its connection. Only
     *        such a packet says where the peer is now (path migration); a delayed
     *        one must not move the connection back.
     */
    public record Verdict(CheckResult result, boolean newest) {}

    /**
     * Judge an authenticated packet BEFORE it changes any state, and record it.
     *
     * @param peerId       the authenticated sender
     * @param remoteConnId the connection ID in the packet's header
     * @param timestamp    the packet's timestamp, or null if it carries none (only
     *                     ACK-only packets of older senders). Without one its age is
     *                     unknown, so it is judged only against an existing window
     *                     and never opens one.
     * @param sessionEpoch the epoch in the packet, 0 if omitted
     */
    public synchronized Verdict check(String peerId, long remoteConnId, long packetNumber,
                                      Long timestamp, long sessionEpoch) {
        long now = System.currentTimeMillis();
        WindowKey key = new WindowKey(peerId, remoteConnId);
        if (timestamp == null) {
            PacketWindow known = windows.get(key);
            if (known == null) return new Verdict(CheckResult.UNVERIFIED, false);
        } else if (outOfTolerance(timestamp, now)) {
            return new Verdict(CheckResult.INVALID_TIMESTAMP, false);
        }
        PacketWindow window = getOrCreateWindow(key, now);
        long before = window.getHighestPacketNumber();
        CheckResult result = record(key, window, packetNumber, sessionEpoch);
        return new Verdict(result, result == CheckResult.PEER_RESTART
                || (result == CheckResult.OK && packetNumber > before));
    }

    /** The subtraction may overflow, so compare against the bounds instead. */
    private boolean outOfTolerance(long timestamp, long now) {
        return timestamp < now - timestampToleranceMs || timestamp > now + timestampToleranceMs;
    }

    /**
     * Check if a packet is valid (not a replay) and record it.
     * Detects peer restart when session epoch changes.
     *
     * @param connectionId The connection ID (unique per connection, not per peer)
     * @param packetNumber The packet number
     * @param timestamp    The timestamp from the packet
     * @param sessionEpoch The sender's session epoch (changes on restart)
     * @return Result of the check
     */
    public CheckResult checkAndRecord(long connectionId, long packetNumber, long timestamp, long sessionEpoch) {
        return check("", connectionId, packetNumber, timestamp, sessionEpoch).result();
    }

    private CheckResult record(WindowKey key, PacketWindow window, long packetNumber, long sessionEpoch) {
        // Check for peer restart via session epoch change
        if (window.detectAndHandleSessionEpochChange(sessionEpoch)) {
            log.info("[ReplayProtection] Detected peer restart for connection {} via session epoch change. " +
                            "Old epoch={}, new epoch={}",
                    key, window.getPreviousSessionEpoch(), sessionEpoch);
            // Window already reset atomically inside detectAndHandleSessionEpochChange()
            window.checkAndRecord(packetNumber);
            return CheckResult.PEER_RESTART;
        }

        return window.checkAndRecord(packetNumber) ? CheckResult.OK : CheckResult.DUPLICATE;
    }

    /**
     * Clear all windows
     */
    public synchronized void clear() {
        windows.clear();
    }

    /**
     * Get an existing window (promoting it in LRU order) or create a new one,
     * evicting the eldest entry if the cap is exceeded.
     */
    private PacketWindow getOrCreateWindow(WindowKey key, long now) {
        PacketWindow w = windows.get(key); // promotes in access order
        if (w != null) {
            w.lastUsedMs = now;
            return w;
        }
        // Windows outlive their connections, so let idle ones go. Eldest first,
        // so this stops at the first one still in use.
        long cutoff = now - Math.max(WINDOW_IDLE_MS, 2 * timestampToleranceMs);
        for (Iterator<PacketWindow> it = windows.values().iterator(); it.hasNext(); ) {
            if (it.next().lastUsedMs >= cutoff) break;
            it.remove();
        }
        if (windows.size() >= maxWindows) {
            // Evict eldest (LRU)
            Iterator<Map.Entry<WindowKey, PacketWindow>> it = windows.entrySet().iterator();
            if (it.hasNext()) {
                Map.Entry<WindowKey, PacketWindow> eldest = it.next();
                it.remove();
                long n = evictionCount.incrementAndGet();
                if (n <= 5 || n % 1000 == 0) {
                    log.warn("[ReplayProtection] Evicted LRU window for {} (count={}, cap={})",
                            eldest.getKey(), n, maxWindows);
                }
            }
        }
        w = new PacketWindow();
        w.lastUsedMs = now;
        windows.put(key, w);
        return w;
    }

    /**
     * Sliding window for packet number tracking with session epoch support.
     */
    private static class PacketWindow {
        private long highestPacketNumber = -1;
        private long sessionEpoch = 0;           // Current known session epoch
        private long previousSessionEpoch = 0;   // For logging
        private long lastUsedMs;
        // One bit per packet number, at (number mod WINDOW_SIZE). Moving the window
        // forward clears only the numbers it takes in; shifting the whole bitmap
        // instead cost ~70 us per packet on the one receive thread.
        private final long[] received = new long[(int) (WINDOW_SIZE / 64)];

        private boolean isMarked(long packetNumber) {
            int bit = (int) (packetNumber % WINDOW_SIZE);
            return (received[bit >>> 6] & (1L << bit)) != 0;
        }

        private void mark(long packetNumber) {
            int bit = (int) (packetNumber % WINDOW_SIZE);
            received[bit >>> 6] |= 1L << bit;
        }

        private void unmark(long packetNumber) {
            int bit = (int) (packetNumber % WINDOW_SIZE);
            received[bit >>> 6] &= ~(1L << bit);
        }

        /**
         * Detect if the peer has restarted based on session epoch change.
         * If restart is detected, atomically updates the session epoch to prevent
         * duplicate detections in multi-threaded scenarios.
         *
         * @param newSessionEpoch The session epoch from the received packet
         * @return true if peer restart was detected (session epoch changed)
         */
        public synchronized boolean detectAndHandleSessionEpochChange(long newSessionEpoch) {
            // Omitted (the peer stops sending it once we have confirmed it): not a change
            if (newSessionEpoch == 0) return false;
            // First packet on this connection
            if (sessionEpoch == 0) {
                sessionEpoch = newSessionEpoch;
                return false;
            }

            // Session epoch changed - peer has restarted
            // Reset bitmap atomically with epoch update to prevent race
            if (newSessionEpoch != sessionEpoch) {
                previousSessionEpoch = sessionEpoch;
                sessionEpoch = newSessionEpoch;
                reset();
                return true;
            }

            return false;
        }

        public long getPreviousSessionEpoch() {
            return previousSessionEpoch;
        }

        public synchronized void reset() {
            highestPacketNumber = -1;
            Arrays.fill(received, 0L);
        }

        public synchronized boolean checkAndRecord(long packetNumber) {
            if (packetNumber < 0) {
                return false;
            }

            // First packet
            if (highestPacketNumber < 0) {
                highestPacketNumber = packetNumber;
                mark(packetNumber);
                return true;
            }

            // Packet too old (before window)
            if (packetNumber <= highestPacketNumber - WINDOW_SIZE) {
                return false;
            }

            // Packet within current window
            if (packetNumber <= highestPacketNumber) {
                if (isMarked(packetNumber)) {
                    return false; // Already received (replay)
                }
                mark(packetNumber);
                return true;
            }

            // New highest packet - move the window forward
            if (packetNumber - highestPacketNumber >= WINDOW_SIZE) {
                Arrays.fill(received, 0L);
            } else {
                for (long pn = highestPacketNumber + 1; pn < packetNumber; pn++) {
                    unmark(pn);
                }
            }

            highestPacketNumber = packetNumber;
            mark(packetNumber);
            return true;
        }

        public long getHighestPacketNumber() {
            return highestPacketNumber;
        }
    }
}
