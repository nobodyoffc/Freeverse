package fudp.node;

import java.util.ArrayList;
import java.util.List;

/**
 * Configuration for FudpNode.
 */
public class NodeConfig {

    public static final String FUDP_DATA = "fudp_data";
    public static final String FUDP_PORT = "fudpPort";
    public static final String FUDP_DATA_DIR = "fudpDataDir";
    public static final String BALANCE_VERIFICATION = "balanceVerification";
    // Network
    private int port = 9000;
    private String bindAddress = "0.0.0.0";
    private int maxPacketSize = 1350; // Default safe for internet; increase for LAN/localhost

    // File Transfer
    private int chunkSize = 32768;           // 32KB
    private String downloadDir = "~/Downloads/fudp";
    private boolean autoAcceptFiles = false;
    private long maxFileSize = 1073741824;   // 1GB

    // Receive-side memory management.
    // A received message is reassembled before delivery. Messages up to
    // maxInMemoryMessageBytes are buffered in RAM (fast path); larger ones spill
    // to a temp file so a multi-MB upload/download never materialises fully on the
    // heap. maxAssembledMessageBytes is the hard ceiling on a single assembled
    // message (RAM + spill combined); it is decoupled from maxFileSize precisely so
    // a large maxFileSize does not size the heap.
    private long maxInMemoryMessageBytes = 16L * 1024 * 1024;  // 16MB stays in RAM
    private long maxAssembledMessageBytes = 1073741824L + 1024 * 1024; // 1GB + slack (spilled to disk)
    // Ceiling on a payload that must be handed to the application as a single byte[]
    // because the delivery API offers no stream. Reassembly can spill a message far
    // larger than this to disk safely, but materialising one costs that much heap in
    // one allocation, so a payload past this limit is refused rather than delivered.
    // Streamed paths (a file-backed RESPONSE read through openData()) are not subject
    // to it and remain bounded only by maxAssembledMessageBytes.
    private long maxMaterializedMessageBytes = 64L * 1024 * 1024; // 64MB

    // DATAGRAM send budget applied to a connection when datagrams are enabled
    // on it (FUDP7). A relay may raise it for its own sending side.
    private long datagramRateBps = fudp.transport.DatagramBudget.DEFAULT_RATE_BPS; // 256 kbps

    // Timeouts
    private long requestTimeoutMs = 30000;   // 30 seconds
    private long transferTimeoutMs = 300000; // 5 minutes
    private long connectionTimeoutMs = 10000; // 10 seconds

    // Storage
    private String dataDir = "~/.fudp";

    // Logging
    private String logLevel = "INFO";
    private String logDir = "~/.fudp/logs";
    private int maxLogFiles = 7;
    private long maxLogSizeBytes = 10485760;  // 10MB per file

    // NAT Traversal
    private boolean behindNat = false;
    private List<String> relayIds = new ArrayList<>();
    private long natKeepaliveMs = 25000;
    private boolean attemptDirectConnect = true;

    // Address cache
    private long addressCacheTtlMs = 300000;  // 5 minutes

    // Pong info advertisement
    private PongDataProvider pongDataProvider;
    private int maxPongDataBytes = 1024;           // Max bytes to include in pong data
    private long pongInfoMinIntervalMs = 2000;     // Per-peer min interval for info pong

    // Balance Management
    private String balanceDbName = "{fid}_balances_leveldb";
    private int balanceBatchSize = 100;
    private long balanceBatchTimeoutMs = 50;
    private long defaultCreditLimit = 0;      // Default credit limit (satoshi); 0 means "compute from pricePerKb"
    private long creditLimitMinSats = 10000;          // Minimum credit limit floor
    private long creditLimitPriceMultiplier = 1000;   // Credit limit = pricePerKb * multiplier (e.g., ~1MB)

    // Balance Sync
    private long balanceSyncIntervalSeconds = 60;  // Balance query interval (seconds)
    private long balanceQueryTimeoutSeconds = 5;   // Balance query timeout (seconds)
    private long balanceQueryMinIntervalMs = 5000;  // Minimum balance query interval (ms, prevent query storm)
    private long requestIdCleanupIntervalMs = 3600000; // RequestId cleanup interval (ms)
    private int maxRequestIdsPerPeer = 10000;      // Maximum requestId count per peer

    // Balance Verification
    private boolean enableBalanceVerification = false;  // Enable balance verification (disabled by default; economics handled at upper layers)
    private int maxAnomalyCount = 10;                  // Maximum anomaly count threshold
    private long maxAnomalyAmount = 10000;             // Maximum anomaly amount threshold (satoshi)
    private long anomalyTimeWindowMs = 3600000;         // Anomaly time window (1 hour)
    private long priceCacheTtlMs = 3600000;            // pricePerKb cache time (1 hour)
    private boolean rejectOnAnomaly = false;           // Reject response on anomaly (default: warning only)

    // Credit Limit Violation and Blacklist
    private int maxViolationsPerTimeWindow = 10;       // Maximum violations per time window
    private long violationTimeWindowMs = 3600000;      // Violation time window (1 hour)
    private long blacklistDurationMs = 86400000;       // Blacklist duration (24 hours)

    // Balance Audit Log
    private int auditLogMaxEntries = 10000;            // Maximum log entries (memory)
    private boolean auditLogEnablePersistence = false; // Enable persistence (default: disabled)
    private long auditLogRetentionDays = 30;           // Persisted log retention days (if enabled)

    // Multi-Connection per FID
    private int maxConnectionsPerFid = 5;            // Max simultaneous connections per FID
    private long idleConnectionTimeoutMs = 300000;   // 5 minutes idle timeout per connection
    private long idleConnectionCleanupIntervalMs = 60000; // Cleanup check interval (60 seconds)

    // Loss Detection: a packet unacknowledged for max(this, 2*RTT + RTTvar) is
    // declared lost and retransmitted. Was 2000ms as a defence against false
    // losses caused by fire-once ACK frames (a lost ACK orphaned its packets);
    // ACK frames now re-advertise received ranges for several seconds, so a
    // 500ms floor is safe and recovers real loss 4x faster.
    private long lossDetectionMinThresholdMs = 500;
    // A lost packet is retransmitted this many times before it is abandoned; its
    // stream is then given up (FUDP3 Max Retransmit Count, FUDP2 Stream Retirement).
    private int maxRetransmitsBeforeAbandon = 60;

    // Pacing
    private int pacingBurstOverride = -1;      // -1 = auto-calculate; >0 = override burst size
    private long pacingIntervalNanos = 1_000_000; // 1ms default; use 200_000 (200us) for LAN

    // Socket Buffers
    private int socketBufferSize = 2 * 1024 * 1024; // 2MB default; increase for large MTU

    // DDoS Defense
    private fudp.security.DDoSConfig ddosConfig = new fudp.security.DDoSConfig();

    // Getters and Setters

    public int getPort() {
        return port;
    }

    public NodeConfig setPort(int port) {
        this.port = port;
        return this;
    }

    public String getBindAddress() {
        return bindAddress;
    }

    public NodeConfig setBindAddress(String bindAddress) {
        this.bindAddress = bindAddress;
        return this;
    }

    public int getMaxPacketSize() {
        return maxPacketSize;
    }

    /**
     * Set the maximum UDP packet size.
     * Default is 1350 bytes (safe for internet/MTU). For localhost or LAN transfers,
     * set to a larger value (e.g., 60000) to reduce per-packet encryption overhead
     * and dramatically improve file transfer throughput.
     */
    public NodeConfig setMaxPacketSize(int maxPacketSize) {
        this.maxPacketSize = maxPacketSize;
        return this;
    }

    public int getChunkSize() {
        return chunkSize;
    }

    public NodeConfig setChunkSize(int chunkSize) {
        this.chunkSize = chunkSize;
        return this;
    }

    public String getDownloadDir() {
        return downloadDir;
    }

    public NodeConfig setDownloadDir(String downloadDir) {
        this.downloadDir = downloadDir;
        return this;
    }

    public boolean isAutoAcceptFiles() {
        return autoAcceptFiles;
    }

    public NodeConfig setAutoAcceptFiles(boolean autoAcceptFiles) {
        this.autoAcceptFiles = autoAcceptFiles;
        return this;
    }

    public long getMaxFileSize() {
        return maxFileSize;
    }

    public NodeConfig setMaxFileSize(long maxFileSize) {
        this.maxFileSize = maxFileSize;
        return this;
    }

    public long getMaxInMemoryMessageBytes() {
        return maxInMemoryMessageBytes;
    }

    /**
     * Cap on how much of a single received message is buffered in RAM. Messages
     * whose declared length exceeds this spill to a temp file during reassembly.
     */
    public NodeConfig setMaxInMemoryMessageBytes(long maxInMemoryMessageBytes) {
        this.maxInMemoryMessageBytes = maxInMemoryMessageBytes;
        return this;
    }

    public long getMaxAssembledMessageBytes() {
        return maxAssembledMessageBytes;
    }

    /**
     * Hard ceiling on a single assembled message (RAM + spilled-to-disk combined).
     * Independent of {@link #maxFileSize} so a large max file size never sizes the heap.
     */
    public NodeConfig setMaxAssembledMessageBytes(long maxAssembledMessageBytes) {
        this.maxAssembledMessageBytes = maxAssembledMessageBytes;
        return this;
    }

    public long getMaxMaterializedMessageBytes() {
        return maxMaterializedMessageBytes;
    }

    /**
     * Ceiling on a payload delivered as a single {@code byte[]} (currently NOTIFY,
     * whose listener API takes no stream). A larger payload is refused with an ERROR
     * to the sender instead of being materialised. Does not limit streamed delivery.
     */
    public NodeConfig setMaxMaterializedMessageBytes(long maxMaterializedMessageBytes) {
        this.maxMaterializedMessageBytes = maxMaterializedMessageBytes;
        return this;
    }

    public long getDatagramRateBps() {
        return datagramRateBps;
    }

    /**
     * Per-connection DATAGRAM send budget, in bits per second of datagram
     * payload, applied by {@link FudpNode#enableDatagrams}. Over-budget
     * datagrams are dropped at the sender. Default 256 kbps.
     */
    public NodeConfig setDatagramRateBps(long datagramRateBps) {
        if (datagramRateBps <= 0) {
            throw new IllegalArgumentException("datagramRateBps must be positive");
        }
        this.datagramRateBps = datagramRateBps;
        return this;
    }

    public long getRequestTimeoutMs() {
        return requestTimeoutMs;
    }

    public NodeConfig setRequestTimeoutMs(long requestTimeoutMs) {
        this.requestTimeoutMs = requestTimeoutMs;
        return this;
    }

    public long getTransferTimeoutMs() {
        return transferTimeoutMs;
    }

    public NodeConfig setTransferTimeoutMs(long transferTimeoutMs) {
        this.transferTimeoutMs = transferTimeoutMs;
        return this;
    }

    public long getConnectionTimeoutMs() {
        return connectionTimeoutMs;
    }

    public NodeConfig setConnectionTimeoutMs(long connectionTimeoutMs) {
        this.connectionTimeoutMs = connectionTimeoutMs;
        return this;
    }

    public String getDataDir() {
        return dataDir;
    }

    public NodeConfig setDataDir(String dataDir) {
        this.dataDir = dataDir;
        return this;
    }

    public String getLogLevel() {
        return logLevel;
    }

    public NodeConfig setLogLevel(String logLevel) {
        this.logLevel = logLevel;
        return this;
    }

    public String getLogDir() {
        return logDir;
    }

    public NodeConfig setLogDir(String logDir) {
        this.logDir = logDir;
        return this;
    }

    public int getMaxLogFiles() {
        return maxLogFiles;
    }

    public NodeConfig setMaxLogFiles(int maxLogFiles) {
        this.maxLogFiles = maxLogFiles;
        return this;
    }

    public long getMaxLogSizeBytes() {
        return maxLogSizeBytes;
    }

    public NodeConfig setMaxLogSizeBytes(long maxLogSizeBytes) {
        this.maxLogSizeBytes = maxLogSizeBytes;
        return this;
    }

    public boolean isBehindNat() {
        return behindNat;
    }

    public NodeConfig setBehindNat(boolean behindNat) {
        this.behindNat = behindNat;
        return this;
    }

    public List<String> getRelayIds() {
        return relayIds;
    }

    public NodeConfig setRelayIds(List<String> relayIds) {
        this.relayIds = relayIds;
        return this;
    }

    public long getNatKeepaliveMs() {
        return natKeepaliveMs;
    }

    public NodeConfig setNatKeepaliveMs(long natKeepaliveMs) {
        this.natKeepaliveMs = natKeepaliveMs;
        return this;
    }

    public boolean isAttemptDirectConnect() {
        return attemptDirectConnect;
    }

    public NodeConfig setAttemptDirectConnect(boolean attemptDirectConnect) {
        this.attemptDirectConnect = attemptDirectConnect;
        return this;
    }

    public long getAddressCacheTtlMs() {
        return addressCacheTtlMs;
    }

    public NodeConfig setAddressCacheTtlMs(long addressCacheTtlMs) {
        this.addressCacheTtlMs = addressCacheTtlMs;
        return this;
    }

    public PongDataProvider getPongDataProvider() {
        return pongDataProvider;
    }

    public NodeConfig setPongDataProvider(PongDataProvider pongDataProvider) {
        this.pongDataProvider = pongDataProvider;
        return this;
    }

    public int getMaxPongDataBytes() {
        return maxPongDataBytes;
    }

    public NodeConfig setMaxPongDataBytes(int maxPongDataBytes) {
        this.maxPongDataBytes = maxPongDataBytes;
        return this;
    }

    public long getPongInfoMinIntervalMs() {
        return pongInfoMinIntervalMs;
    }

    public NodeConfig setPongInfoMinIntervalMs(long pongInfoMinIntervalMs) {
        this.pongInfoMinIntervalMs = pongInfoMinIntervalMs;
        return this;
    }

    /**
     * Resolve path with ~ expansion.
     */
    public String resolvePath(String path) {
        if (path.startsWith("~")) {
            return System.getProperty("user.home") + path.substring(1);
        }
        return path;
    }

    /**
     * Get resolved data directory path.
     */
    public String getResolvedDataDir() {
        return resolvePath(dataDir);
    }

    /**
     * Get resolved download directory path.
     */
    public String getResolvedDownloadDir() {
        return resolvePath(downloadDir);
    }

    /**
     * Get resolved log directory path.
     */
    public String getResolvedLogDir() {
        return resolvePath(logDir);
    }

    // Balance Management Getters and Setters

    public String getBalanceDbName() {
        return balanceDbName;
    }

    public NodeConfig setBalanceDbName(String balanceDbName) {
        this.balanceDbName = balanceDbName;
        return this;
    }

    public int getBalanceBatchSize() {
        return balanceBatchSize;
    }

    public NodeConfig setBalanceBatchSize(int balanceBatchSize) {
        this.balanceBatchSize = balanceBatchSize;
        return this;
    }

    public long getBalanceBatchTimeoutMs() {
        return balanceBatchTimeoutMs;
    }

    public NodeConfig setBalanceBatchTimeoutMs(long balanceBatchTimeoutMs) {
        this.balanceBatchTimeoutMs = balanceBatchTimeoutMs;
        return this;
    }

    public long getDefaultCreditLimit() {
        return defaultCreditLimit;
    }

    public NodeConfig setDefaultCreditLimit(long defaultCreditLimit) {
        this.defaultCreditLimit = defaultCreditLimit;
        return this;
    }

    public long getCreditLimitMinSats() {
        return creditLimitMinSats;
    }

    public NodeConfig setCreditLimitMinSats(long creditLimitMinSats) {
        this.creditLimitMinSats = creditLimitMinSats;
        return this;
    }

    public long getCreditLimitPriceMultiplier() {
        return creditLimitPriceMultiplier;
    }

    public NodeConfig setCreditLimitPriceMultiplier(long creditLimitPriceMultiplier) {
        this.creditLimitPriceMultiplier = creditLimitPriceMultiplier;
        return this;
    }

    public long getBalanceSyncIntervalSeconds() {
        return balanceSyncIntervalSeconds;
    }

    public NodeConfig setBalanceSyncIntervalSeconds(long balanceSyncIntervalSeconds) {
        this.balanceSyncIntervalSeconds = balanceSyncIntervalSeconds;
        return this;
    }

    public long getBalanceQueryTimeoutSeconds() {
        return balanceQueryTimeoutSeconds;
    }

    public NodeConfig setBalanceQueryTimeoutSeconds(long balanceQueryTimeoutSeconds) {
        this.balanceQueryTimeoutSeconds = balanceQueryTimeoutSeconds;
        return this;
    }

    public long getBalanceQueryMinIntervalMs() {
        return balanceQueryMinIntervalMs;
    }

    public NodeConfig setBalanceQueryMinIntervalMs(long balanceQueryMinIntervalMs) {
        this.balanceQueryMinIntervalMs = balanceQueryMinIntervalMs;
        return this;
    }

    public long getRequestIdCleanupIntervalMs() {
        return requestIdCleanupIntervalMs;
    }

    public NodeConfig setRequestIdCleanupIntervalMs(long requestIdCleanupIntervalMs) {
        this.requestIdCleanupIntervalMs = requestIdCleanupIntervalMs;
        return this;
    }

    public int getMaxRequestIdsPerPeer() {
        return maxRequestIdsPerPeer;
    }

    public NodeConfig setMaxRequestIdsPerPeer(int maxRequestIdsPerPeer) {
        this.maxRequestIdsPerPeer = maxRequestIdsPerPeer;
        return this;
    }

    public boolean isEnableBalanceVerification() {
        return enableBalanceVerification;
    }

    public NodeConfig setEnableBalanceVerification(boolean enableBalanceVerification) {
        this.enableBalanceVerification = enableBalanceVerification;
        return this;
    }

    public int getMaxAnomalyCount() {
        return maxAnomalyCount;
    }

    public NodeConfig setMaxAnomalyCount(int maxAnomalyCount) {
        this.maxAnomalyCount = maxAnomalyCount;
        return this;
    }

    public long getMaxAnomalyAmount() {
        return maxAnomalyAmount;
    }

    public NodeConfig setMaxAnomalyAmount(long maxAnomalyAmount) {
        this.maxAnomalyAmount = maxAnomalyAmount;
        return this;
    }

    public long getAnomalyTimeWindowMs() {
        return anomalyTimeWindowMs;
    }

    public NodeConfig setAnomalyTimeWindowMs(long anomalyTimeWindowMs) {
        this.anomalyTimeWindowMs = anomalyTimeWindowMs;
        return this;
    }

    public long getPriceCacheTtlMs() {
        return priceCacheTtlMs;
    }

    public NodeConfig setPriceCacheTtlMs(long priceCacheTtlMs) {
        this.priceCacheTtlMs = priceCacheTtlMs;
        return this;
    }

    public boolean isRejectOnAnomaly() {
        return rejectOnAnomaly;
    }

    public NodeConfig setRejectOnAnomaly(boolean rejectOnAnomaly) {
        this.rejectOnAnomaly = rejectOnAnomaly;
        return this;
    }

    public int getMaxViolationsPerTimeWindow() {
        return maxViolationsPerTimeWindow;
    }

    public NodeConfig setMaxViolationsPerTimeWindow(int maxViolationsPerTimeWindow) {
        this.maxViolationsPerTimeWindow = maxViolationsPerTimeWindow;
        return this;
    }

    public long getViolationTimeWindowMs() {
        return violationTimeWindowMs;
    }

    public NodeConfig setViolationTimeWindowMs(long violationTimeWindowMs) {
        this.violationTimeWindowMs = violationTimeWindowMs;
        return this;
    }

    public long getBlacklistDurationMs() {
        return blacklistDurationMs;
    }

    public NodeConfig setBlacklistDurationMs(long blacklistDurationMs) {
        this.blacklistDurationMs = blacklistDurationMs;
        return this;
    }

    public int getAuditLogMaxEntries() {
        return auditLogMaxEntries;
    }

    public NodeConfig setAuditLogMaxEntries(int auditLogMaxEntries) {
        this.auditLogMaxEntries = auditLogMaxEntries;
        return this;
    }

    public boolean isAuditLogEnablePersistence() {
        return auditLogEnablePersistence;
    }

    public NodeConfig setAuditLogEnablePersistence(boolean auditLogEnablePersistence) {
        this.auditLogEnablePersistence = auditLogEnablePersistence;
        return this;
    }

    public long getAuditLogRetentionDays() {
        return auditLogRetentionDays;
    }

    public NodeConfig setAuditLogRetentionDays(long auditLogRetentionDays) {
        this.auditLogRetentionDays = auditLogRetentionDays;
        return this;
    }

    // Multi-Connection per FID getters/setters

    public int getMaxConnectionsPerFid() {
        return maxConnectionsPerFid;
    }

    public NodeConfig setMaxConnectionsPerFid(int maxConnectionsPerFid) {
        this.maxConnectionsPerFid = maxConnectionsPerFid;
        return this;
    }

    public long getIdleConnectionTimeoutMs() {
        return idleConnectionTimeoutMs;
    }

    public NodeConfig setIdleConnectionTimeoutMs(long idleConnectionTimeoutMs) {
        this.idleConnectionTimeoutMs = idleConnectionTimeoutMs;
        return this;
    }

    public long getIdleConnectionCleanupIntervalMs() {
        return idleConnectionCleanupIntervalMs;
    }

    public NodeConfig setIdleConnectionCleanupIntervalMs(long idleConnectionCleanupIntervalMs) {
        this.idleConnectionCleanupIntervalMs = idleConnectionCleanupIntervalMs;
        return this;
    }

    // Loss Detection getters/setters

    /** Retransmissions of a lost packet before it (and its stream) is abandoned. */
    public int getMaxRetransmitsBeforeAbandon() {
        return maxRetransmitsBeforeAbandon;
    }

    public NodeConfig setMaxRetransmitsBeforeAbandon(int maxRetransmitsBeforeAbandon) {
        this.maxRetransmitsBeforeAbandon = maxRetransmitsBeforeAbandon;
        return this;
    }

    public long getLossDetectionMinThresholdMs() {
        return lossDetectionMinThresholdMs;
    }

    public NodeConfig setLossDetectionMinThresholdMs(long lossDetectionMinThresholdMs) {
        this.lossDetectionMinThresholdMs = lossDetectionMinThresholdMs;
        return this;
    }

    // Pacing getters/setters

    /**
     * Get the pacing burst override. -1 means auto-calculate.
     */
    public int getPacingBurstOverride() {
        return pacingBurstOverride;
    }

    /**
     * Override the pacing burst size (frames sent before each pause).
     * Default -1 = auto-calculate based on MTU.
     * For LAN/localhost, set to 10-20 for small MTU to improve throughput.
     * For internet, leave at -1 (auto).
     */
    public NodeConfig setPacingBurstOverride(int pacingBurstOverride) {
        this.pacingBurstOverride = pacingBurstOverride;
        return this;
    }

    /**
     * Get the pacing interval in nanoseconds.
     */
    public long getPacingIntervalNanos() {
        return pacingIntervalNanos;
    }

    /**
     * Set the pacing interval (pause duration between bursts).
     * Default: 1,000,000 ns (1ms). For LAN, use 200,000 ns (200us) for 5x faster pacing.
     * Thread.sleep(1) actually sleeps ~1-2ms on most OS; LockSupport.parkNanos is more precise.
     */
    public NodeConfig setPacingIntervalNanos(long pacingIntervalNanos) {
        this.pacingIntervalNanos = pacingIntervalNanos;
        return this;
    }

    /**
     * Get the socket buffer size.
     */
    public int getSocketBufferSize() {
        return socketBufferSize;
    }

    /**
     * Set the UDP socket send/receive buffer size.
     * Default: 2MB. For large MTU (>8000), increase to 8-16MB to prevent packet loss.
     */
    public NodeConfig setSocketBufferSize(int socketBufferSize) {
        this.socketBufferSize = socketBufferSize;
        return this;
    }

    // DDoS Defense getters/setters

    /**
     * Get the DDoS defense configuration.
     */
    public fudp.security.DDoSConfig getDdosConfig() {
        return ddosConfig;
    }

    /**
     * Set the DDoS defense configuration.
     */
    public NodeConfig setDdosConfig(fudp.security.DDoSConfig ddosConfig) {
        this.ddosConfig = ddosConfig;
        return this;
    }

    /**
     * Provider for optional pong data.
     */
    @FunctionalInterface
    public interface PongDataProvider {
        /**
         * Build data to include in pong when peer asks for info.
         * @param peerId peer requesting info
         * @return serialized bytes (will be truncated if exceeding maxPongDataBytes)
         */
        byte[] buildPongData(String peerId);
    }
}
