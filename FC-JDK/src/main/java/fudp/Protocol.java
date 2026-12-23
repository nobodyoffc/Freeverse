package fudp;

import core.crypto.KeyTools;
import fudp.congestion.CongestionControl;
import fudp.connection.*;
import fudp.crypto.*;
import fudp.packet.*;
import fudp.packet.frames.*;
import fudp.security.*;
import fudp.stream.Stream;
import fudp.transport.AckManager;
import fudp.transport.DatagramResult;
import fudp.transport.SentPacket;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.net.*;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Main entry point for FUDP protocol.
 * 
 * Simplified version using only AsyTwoWay (ECDH) encryption.
 * No symmetric key negotiation required.
 */
public class Protocol {
    private static final Logger log = LoggerFactory.getLogger(Protocol.class);

    private final CryptoManager cryptoManager;
    private final ConnectionManager connectionManager;
    private final PacketCrypto packetCrypto;
    private final ReplayProtection replayProtection;
    private final DecryptRateLimiter decryptRateLimiter;
    private final java.util.concurrent.atomic.AtomicLong invalidTimestampCount =
            new java.util.concurrent.atomic.AtomicLong();

    private final DatagramChannel channel;
    private Thread receiveThread;
    private volatile Selector receiveSelector;
    /** FUDP over TCP (FUDP8), beside the UDP channel: see {@link TcpBridge}. */
    private final TcpBridge tcp;
    /** Packets that came over TCP, for the one receive thread to handle in turn. */
    // Bounded: when it is full the TCP reader threads wait, the sockets fill up and
    // TCP itself slows the peer down. Unbounded, one fast peer could take all the heap.
    private static final int TCP_INBOX_PACKETS = 1024;
    private final java.util.concurrent.BlockingQueue<Object[]> tcpInbox =
            new java.util.concurrent.ArrayBlockingQueue<>(TCP_INBOX_PACKETS, true);
    // Packets handled from one transport before the other gets its turn.
    private static final int RECEIVE_BATCH = 64;
    private volatile boolean stopped = false;
    private final ScheduledExecutorService scheduler;
    private ScheduledFuture<?> ackTask;
    private ScheduledFuture<?> retransmitTask;
    private final ConcurrentHashMap<String, CopyOnWriteArrayList<CompletableFuture<byte[]>>> pendingPublicKeyRequests;

    private volatile boolean running = false;

    // Protocol settings
    private static final int DEFAULT_MAX_PACKET_SIZE = 1350;

    // Every byte a packet spends outside its frames. maxPacketSize is a hard
    // limit on the UDP payload: a packet over the path MTU is split into IP
    // fragments, and losing either fragment loses the packet.
    //
    // Size of the AsyTwoWay crypto bundle around the plaintext: 6-byte
    // algorithm prefix + type (1) + sender pubkey (33) + IV (12) + GCM tag (16).
    // (This was budgeted as 52, 16 bytes short.)
    static final int PACKET_CRYPTO_OVERHEAD = 68;
    // Plaintext before the first frame, worst case: timestamp (8) + session epoch (8).
    static final int PACKET_PREFIX = 16;
    // Worst-case STREAM frame header: type (1) + stream ID (8) + offset (8) + length (4).
    private static final int STREAM_FRAME_MAX_HEADER = 21;

    // Instance-level packet size (configurable for LAN/localhost with larger datagrams)
    private final int maxPacketSize;
    // Bytes of frames that fit in one packet of maxPacketSize.
    private final int maxFrameBytes;

    // Pacing configuration
    private final int pacingBurstOverride;     // -1 = auto-calculate
    private final long pacingIntervalNanos;    // pause duration between bursts
    private static final int MAX_BURST_BYTES = 512 * 1024; // 512KB max per burst to prevent receiver overflow

    // Plaintext control message types
    private static final byte CONTROL_HELLO = 0x01;
    private static final byte CONTROL_PUBLIC_KEY = 0x02;
    private static final byte CONTROL_CHALLENGE = 0x03;
    private static final byte CONTROL_CHALLENGE_RESPONSE = 0x04;
    private static final int CONTROL_PAYLOAD_MAX = 256;

    // Public key response rate limit (per remote socket address)
    private static final long PUBKEY_WINDOW_MS = 2000;
    private static final int PUBKEY_MAX_PER_WINDOW = 3;
    private static final int PUBKEY_MAX_BUCKETS = 10_000;
    private final ConcurrentHashMap<String, PublicKeyResponseBucket> publicKeyResponseBuckets = new ConcurrentHashMap<>();

    /** Idle threshold for session-epoch eviction: connections idle longer than this
     *  with a different epoch than the incoming packet are considered stale (30 seconds). */
    private static final long STALE_IDLE_THRESHOLD_MS = 30_000;

    // Event listeners
    private final List<PacketListener> packetListeners;

    // DDoS defense
    private DDoSConfig ddosConfig;
    private IpVerifier ipVerifier;
    private ChallengeHandler challengeHandler;
    private ScheduledFuture<?> ddosCleanupTask;

    public Protocol(byte[] privateKey, int port, String dataDir) throws IOException {
        this(privateKey, port, dataDir, DEFAULT_MAX_PACKET_SIZE);
    }

    public Protocol(byte[] privateKey, int port, String dataDir, int maxPacketSize) throws IOException {
        this(privateKey, port, dataDir, maxPacketSize, -1, 1_000_000, 2 * 1024 * 1024);
    }

    public Protocol(byte[] privateKey, int port, String dataDir, int maxPacketSize,
                    int pacingBurstOverride, long pacingIntervalNanos, int socketBufferSize) throws IOException {
        this.maxPacketSize = maxPacketSize;
        this.maxFrameBytes = maxPacketSize - PacketHeader.HEADER_SIZE - PACKET_CRYPTO_OVERHEAD - PACKET_PREFIX;
        this.pacingBurstOverride = pacingBurstOverride;
        this.pacingIntervalNanos = pacingIntervalNanos;
        this.cryptoManager = new CryptoManager(privateKey);
        this.connectionManager = new ConnectionManager();
        this.packetCrypto = new PacketCrypto(cryptoManager);
        this.replayProtection = new ReplayProtection();
        this.decryptRateLimiter = new DecryptRateLimiter();

        this.channel = DatagramChannel.open();
        this.channel.bind(new InetSocketAddress(port));
        this.channel.configureBlocking(false);
        this.tcp = new TcpBridge((data, from) -> {
            Object[] item = {data, from};
            try {
                while (!tcpInbox.offer(item, 200, TimeUnit.MILLISECONDS)) {
                    if (stopped) return;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            Selector sel = receiveSelector;
            if (sel != null) sel.wakeup();
        }, msg -> log.info("[Protocol] {}", msg));

        // Set UDP socket buffers. Larger buffers prevent packet loss at high throughput.
        try {
            this.channel.setOption(java.net.StandardSocketOptions.SO_SNDBUF, socketBufferSize);
            this.channel.setOption(java.net.StandardSocketOptions.SO_RCVBUF, socketBufferSize);
        } catch (Exception e) {
            // Best effort; some OSes cap the max value
            log.warn("[Protocol] Could not increase socket buffer sizes: {}", e.getMessage());
        }

        this.scheduler = Executors.newScheduledThreadPool(2);
        this.pendingPublicKeyRequests = new ConcurrentHashMap<>();

        this.packetListeners = new CopyOnWriteArrayList<>();

        // Initialize DDoS defense with default config (can be overridden)
        initDDoSDefense(new DDoSConfig());
    }

    /**
     * Initialize or reconfigure DDoS defense.
     * 
     * Components are always created regardless of the current enabled state,
     * so that toggling {@link DDoSConfig#setEnabled(boolean)} at runtime
     * takes effect immediately without restarting the node.
     * {@link IpVerifier#checkIncoming} already returns {@code DISABLED} when
     * the config flag is off, so there is no overhead when defence is disabled.
     * 
     * @param config the DDoS configuration
     */
    public void initDDoSDefense(DDoSConfig config) {
        this.ddosConfig = config;
        
        // Shutdown previous challenge handler if re-configuring
        if (this.challengeHandler != null) {
            this.challengeHandler.shutdown();
        }
        
        // Always create components so runtime enable/disable works immediately
        this.ipVerifier = new IpVerifier(config, this::sendChallengePacket);
        this.challengeHandler = new ChallengeHandler(config, this::sendChallengeResponsePacket);
    }

    /**
     * Send a CHALLENGE control packet to an address.
     */
    private void sendChallengePacket(SocketAddress to, byte[] payload) {
        try {
            Packet packet = new Packet(0, 0);
            packet.getHeader().setPacketType(PacketHeader.PACKET_TYPE_CONTROL);
            packet.setEncryptedPayload(payload);

            byte[] data = packet.toBytes();
            ByteBuffer buffer = ByteBuffer.wrap(data);
            sendRaw(buffer, to);
        } catch (Exception e) {
            // Ignore send errors for challenges
        }
    }

    /**
     * Send a CHALLENGE_RESPONSE control packet to an address.
     * 
     * After sending the response, we re-send any pending HELLO request to this address,
     * because the original HELLO was dropped by the peer's IpVerifier before we were verified.
     */
    private void sendChallengeResponsePacket(SocketAddress to, byte[] payload) {
        try {
            // Send the challenge response
            Packet packet = new Packet(0, 0);
            packet.getHeader().setPacketType(PacketHeader.PACKET_TYPE_CONTROL);
            packet.setEncryptedPayload(payload);

            byte[] data = packet.toBytes();
            ByteBuffer buffer = ByteBuffer.wrap(data);
            sendRaw(buffer, to);
            
            // After sending challenge response, re-send HELLO if we have a pending public key request.
            // This is necessary because the original HELLO was dropped by the peer's IpVerifier.
            // 
            // Note: We need to find the matching pending request by IP:port since the key format
            // may differ (hostname vs IP). The challenge comes from IP address, but the original
            // request may have been made with hostname.
            String matchedKey = findPendingRequestKey(to);
            if (matchedKey != null) {
                // Schedule HELLO re-send after a short delay to ensure challenge response arrives first
                log.debug("[Protocol] Scheduling HELLO re-send to {} (matched key: {})", to, matchedKey);
                scheduler.schedule(() -> resendHelloIfPending(to, matchedKey), 50, TimeUnit.MILLISECONDS);
            } else {
                log.debug("[Protocol] No pending public key request found for {}", to);
            }
        } catch (Exception e) {
            // Ignore send errors for challenge responses
        }
    }
    
    /**
     * Find a pending public key request that matches the given address.
     * The challenge response comes from an IP address, but the original request
     * may have been made with a hostname (e.g., "apip.cash:8500" vs "194.233.79.6:8500").
     * 
     * @param addr the address to match (from received challenge)
     * @return the matching key in pendingPublicKeyRequests, or null if not found
     */
    private String findPendingRequestKey(SocketAddress addr) {
        if (!(addr instanceof InetSocketAddress inet)) {
            return null;
        }
        
        // First, try exact match (no name resolution needed)
        String exactKey = addr.toString();
        if (pendingPublicKeyRequests.containsKey(exactKey)) {
            return exactKey;
        }

        String ip = InetSocketAddressUtil.resolveHostAddress(inet);
        if (ip == null) {
            return null;
        }
        int port = inet.getPort();
        
        // Search for matching IP:port in all pending requests
        for (String key : pendingPublicKeyRequests.keySet()) {
            // Key format is "hostname/ip:port" or "/ip:port", "[ip]:port" for IPv6.
            // Compare the whole address: 10.0.0.1 is also a part of 10.0.0.12.
            String address = key.substring(key.lastIndexOf('/') + 1);
            if (address.equals(ip + ":" + port) || address.equals("[" + ip + "]:" + port)) {
                return key;
            }
        }
        
        return null;
    }
    
    /**
     * Re-send HELLO packet if there's still a pending public key request for this address.
     */
    private void resendHelloIfPending(SocketAddress to, String key) {
        try {
            if (pendingPublicKeyRequests.containsKey(key)) {
                log.debug("[Protocol] Re-sending HELLO to {} after challenge completed", to);
                Packet helloPacket = new Packet(0, 0);
                helloPacket.getHeader().setPacketType(PacketHeader.PACKET_TYPE_CONTROL);
                helloPacket.setEncryptedPayload(new byte[]{CONTROL_HELLO});
                
                byte[] helloData = helloPacket.toBytes();
                ByteBuffer helloBuffer = ByteBuffer.wrap(helloData);
                sendRaw(helloBuffer, to);
            } else {
                log.debug("[Protocol] Pending request for {} already completed, skip HELLO re-send", key);
            }
        } catch (Exception e) {
            log.warn("[Protocol] Failed to re-send HELLO to {}: {}", to, e.getMessage());
        }
    }

    /**
     * Start the protocol.
     */
    public void start() {
        if (running) return;
        running = true;

        // Start receive loop on a dedicated thread
        receiveThread = new Thread(this::receiveLoop, "fudp-recv-" + localPort());
        receiveThread.setDaemon(true);
        receiveThread.start();

        // Start ACK timer (reduced from 25ms to 5ms for lower latency)
        ackTask = scheduler.scheduleAtFixedRate(this::ackTimerTask, 5, 5, TimeUnit.MILLISECONDS);

        // Start retransmission check (reduced from 100ms to 50ms for faster recovery)
        retransmitTask = scheduler.scheduleAtFixedRate(this::retransmitTask, 50, 50, TimeUnit.MILLISECONDS);

        // Start DDoS defense cleanup task (always scheduled; harmless when disabled)
        if (ddosConfig != null) {
            long cleanupInterval = ddosConfig.getCleanupIntervalMs();
            ddosCleanupTask = scheduler.scheduleAtFixedRate(this::ddosCleanupTask, 
                    cleanupInterval, cleanupInterval, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * DDoS defense cleanup task.
     */
    private void ddosCleanupTask() {
        try {
            cleanUpDdosState();
        } catch (RuntimeException e) {
            log.warn("[Protocol] DDoS state cleanup failed", e);
        }
    }

    private void cleanUpDdosState() {
        if (ipVerifier != null) {
            ipVerifier.cleanup();
        }
        if (challengeHandler != null) {
            challengeHandler.cleanup();
        }
        // Clean stale public key response buckets
        long bucketCutoff = System.currentTimeMillis() - 60_000;
        publicKeyResponseBuckets.entrySet().removeIf(e -> e.getValue().windowStart < bucketCutoff);
    }

    /**
     * Stop the protocol.
     */
    public void stop() {
        running = false;
        stopped = true;
        if (ackTask != null) {
            ackTask.cancel(true);
        }
        if (retransmitTask != null) {
            retransmitTask.cancel(true);
        }
        if (ddosCleanupTask != null) {
            ddosCleanupTask.cancel(true);
        }
        
        // Shutdown DDoS defense components
        if (challengeHandler != null) {
            challengeHandler.shutdown();
        }

        // Capture port before closing channel (localPort() returns -1 after close)
        int port = localPort();

        // Wake the receive loop if it is waiting, then close the channel
        Selector selector = receiveSelector;
        if (selector != null) {
            selector.wakeup();
        }
        try {
            tcp.close();
            channel.close();
        } catch (IOException e) {
            // Ignore
        }
        
        // Wait for receive thread to finish
        if (receiveThread != null) {
            try {
                receiveThread.join(5000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        
        // Log stats on shutdown (after receive thread has stopped, so counters are final)
        System.err.println("[PROTOCOL-STOP] port=" + port + 
                " received=" + receivedPacketCount.get() + 
                " sent=" + sendTotalCount.get() + 
                " processed=" + packetsFullyProcessed.get() +
                " streamFrames=" + totalStreamFramesDelivered.get() +
                " decryptFails=" + decryptFailCount.get() +
                " replayDups=" + replayDuplicateCount.get());
        
        // Dump stream state for debugging
        for (PeerConnection conn : connectionManager.getAllConnections()) {
            for (fudp.stream.Stream s : conn.getStreamManager().getAllStreams()) {
                System.err.println("[STREAM-STOP] stream=" + s.getStreamId() +
                        " recvOffset=" + s.getRecvOffset() + " sendOffset=" + s.getSendOffset());
            }
        }
        
        scheduler.shutdown();
        try {
            if (!scheduler.awaitTermination(3, TimeUnit.SECONDS)) {
                scheduler.shutdownNow();
            }
        } catch (InterruptedException e) {
            scheduler.shutdownNow();
            Thread.currentThread().interrupt();
        }
        connectionManager.closeAll();
    }

    /**
     * Connect to a peer (create or retrieve the connection).
     * Does NOT pre-open a stream; callers open streams as needed.
     */
    public void connect(byte[] peerPublicKey, SocketAddress address) throws IOException {
        String peerId = KeyTools.pubkeyToFchAddr(peerPublicKey);
        PeerConnection conn = connectionManager.getOrCreate(peerId, address);
        conn.setPeerPublicKey(peerPublicKey);
        // Disjoint stream-ID spaces per endpoint (see handleIncomingPacket).
        conn.getStreamManager().initLocalStreamParity(
                getLocalFid().compareTo(peerId) < 0 ? 0 : 1);
    }

    /**
     * Largest STREAM chunk that fits in one packet with the worst-case frame
     * header. A pending ACK that does not fit beside it goes in its own packet.
     */
    private int maxStreamChunk() {
        return Math.max(100, maxFrameBytes - STREAM_FRAME_MAX_HEADER);
    }

    /**
     * Calculate how many frames to send in a burst before pausing.
     * With small packets (1350 bytes), each frame becomes an individually encrypted UDP
     * datagram. Sending too many in a tight loop overwhelms the receiver's ability to
     * decrypt, process, and ACK them, causing UDP buffer overflow and packet loss.
     *
     * The burst is also capped by MAX_BURST_BYTES to prevent receiver buffer overflow
     * with large packets.
     */
    private static final int MIN_BURST_BYTES = 16384; // 16KB target per burst

    private int calculatePacingBurst() {
        // If user explicitly set a burst override, use it
        if (pacingBurstOverride > 0) {
            return pacingBurstOverride;
        }

        // Auto-calculate: target MIN_BURST_BYTES (16KB) per burst.
        // This compensates for OS timer imprecision (parkNanos(1ms) often sleeps
        // 5-15ms on macOS), ensuring reasonable throughput regardless of MTU.
        //
        // With 1350-byte MTU: max(2, 16384/1277) = 12 → 12*1277=15KB/burst → ~1-3 MB/s
        // With 8000-byte MTU: max(2, 16384/7927) =  2 →  2*7927=16KB/burst → ~1-3 MB/s
        // With 60000-byte MTU: max(2, 16384/59927) = 2 → 2*60KB=120KB/burst (capped below)
        int burst = Math.max(2, MIN_BURST_BYTES / Math.max(1, maxFrameBytes));

        // Cap burst so total bytes per burst doesn't exceed MAX_BURST_BYTES.
        // This prevents receiver buffer overflow with large MTU.
        int maxBurstByBytes = Math.max(1, MAX_BURST_BYTES / maxPacketSize);
        return Math.min(burst, maxBurstByBytes);
    }

    /**
     * Time-based pacing: pauses after every `pacingBurst` frames.
     * Uses LockSupport.parkNanos for sub-millisecond precision when configured.
     *
     * Default (1ms nominal interval, actual ~5-15ms on macOS):
     * - 1350-byte packets (burst=12): ~16KB/burst → ~1-3 MB/s
     * - 8000-byte packets (burst=2):  ~16KB/burst → ~1-3 MB/s
     * - 60000-byte packets (burst=2): ~120KB/burst → ~8-24 MB/s
     *
     * With 200us interval (LAN mode):
     * - 1350-byte packets (burst=12): ~60 frames/ms → ~75 MB/s
     */
    private void paceSending(PeerConnection conn, int framesSent, int pacingBurst) {
        if (framesSent > 0 && framesSent % pacingBurst == 0) {
            // Use LockSupport.parkNanos for sub-millisecond precision.
            // Thread.sleep(1) actually sleeps 1-2ms on most OS;
            // parkNanos(200_000) gives ~200us precision on modern hardware.
            java.util.concurrent.locks.LockSupport.parkNanos(pacingIntervalNanos);
        }
    }

    /**
     * Rate-based pacing for bulk send loops: sleep so this packet leaves at
     * ~PACING_GAIN * cwnd/sRTT instead of in line-rate bursts. Fixed-burst
     * pacing (paceSending) emitted 16KB back-to-back at NIC speed — shallow
     * bottleneck buffers and VPS ingress policers clip such bursts even when
     * the average rate is far below path capacity, feeding a constant drip of
     * loss events that ratchets the congestion window down. On fast paths
     * (localhost/LAN) cwnd/sRTT is huge, the delay rounds to ~zero and this
     * is effectively a no-op.
     */
    private void paceByRate(PeerConnection conn, int bytes) {
        long delayNanos = conn.reservePacingDelayNanos(bytes);
        if (delayNanos > 0) {
            java.util.concurrent.locks.LockSupport.parkNanos(delayNanos);
        }
    }

    // Estimated per-packet overhead (header + crypto + frame framing) added on
    // top of the stream chunk when reserving congestion-window space.
    private static final int CWND_PACKET_OVERHEAD = 128;

    /**
     * Congestion gate for application bulk-send loops: block until the CUBIC
     * window has room for one more packet, or the stall budget elapses.
     * <p>
     * The window only opens as ACKs come back, so waiting here paces the sender
     * to the rate the network actually delivers. Without it the sender blasts at
     * local I/O speed; on a WAN bottleneck most packets are dropped in transit
     * and the receiver sees only a trickle of rate-limited retransmissions —
     * the transfer effectively never completes.
     *
     * @return true when window space is available; false if the window stayed
     *         closed for the whole budget (no ACK progress — link is dead).
     */
    private static boolean awaitCongestionWindow(PeerConnection conn, int bytes, long stallBudgetMs) throws IOException {
        var cc = conn.getCongestionControl();
        if (cc.canSend(bytes)) return true;
        long deadline = System.currentTimeMillis() + stallBudgetMs;
        while (System.currentTimeMillis() < deadline) {
            if (conn.getState() == ConnectionState.CLOSED) {
                throw new IOException("Connection closed"); // no ACK will ever open the window
            }
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000L); // ~1ms
            if (cc.canSend(bytes)) return true;
        }
        return false;
    }

    /**
     * Send data on a stream.
     * For large data, automatically splits into multiple MTU-safe StreamFrames
     * to avoid relying on IP fragmentation for UDP datagrams.
     */
    public void send(Stream stream, byte[] data) throws IOException {
        PeerConnection conn = getConnectionForStream(stream);
        if (conn == null) {
            throw new IOException("No connection for stream");
        }

        // Check flow control
        if (!stream.canSend(data.length)) {
            throw new IOException("Flow control limit reached");
        }

        int maxChunkSize = maxStreamChunk();

        if (data.length <= maxChunkSize) {
            // Small data: send in one frame (existing fast path)
            long offset = stream.consumeSendOffset(data.length);
            StreamFrame frame = new StreamFrame(stream.getStreamId(), offset, data, false);
            sendFrame(conn, frame);
        } else {
            // Large data: split into multiple MTU-safe frames, rate-paced
            int pos = 0;
            while (pos < data.length) {
                int chunkSize = Math.min(maxChunkSize, data.length - pos);
                boolean windowOpen = awaitCongestionWindow(conn, chunkSize + CWND_PACKET_OVERHEAD, APP_SEND_STALL_ABORT_MS);
                if (conn.isSendAbandoned(stream.getStreamId())) {
                    throw new fudp.stream.StreamAbandonedException(stream.getStreamId());
                }
                if (!windowOpen) {
                    throw new IOException("Send stalled: congestion window closed for "
                            + APP_SEND_STALL_ABORT_MS + "ms (no ACKs from peer)");
                }
                paceByRate(conn, chunkSize + CWND_PACKET_OVERHEAD);
                byte[] chunk = Arrays.copyOfRange(data, pos, pos + chunkSize);
                long offset = stream.consumeSendOffset(chunkSize);
                StreamFrame frame = new StreamFrame(stream.getStreamId(), offset, chunk, false);
                sendFrame(conn, frame);
                pos += chunkSize;
            }
        }
    }

    /**
     * Send data and close the stream.
     * For large data, automatically splits into multiple MTU-safe StreamFrames,
     * with the FIN flag set only on the last frame.
     */
    public void sendAndClose(Stream stream, byte[] data) throws IOException {
        sendAndClose(stream, data, null);
    }

    /**
     * Send data and close the stream, with optional progress callback.
     * @param stream   the stream to send on
     * @param data     the data to send
     * @param progress callback receiving (bytesSent, totalBytes) — may be null
     */
    public void sendAndClose(Stream stream, byte[] data, java.util.function.BiConsumer<Long, Long> progress) throws IOException {
        PeerConnection conn = getConnectionForStream(stream);
        if (conn == null) {
            throw new IOException("No connection for stream");
        }

        int maxChunkSize = maxStreamChunk();

        if (data.length <= maxChunkSize) {
            // Small data: send in one frame with FIN (existing fast path)
            long offset = stream.consumeSendOffset(data.length);
            StreamFrame frame = new StreamFrame(stream.getStreamId(), offset, data, true);
            sendFrame(conn, frame);
            if (progress != null) progress.accept((long) data.length, (long) data.length);
        } else {
            // Large data: split into multiple frames, FIN on last. Sending is
            // gated on the congestion window (only what ACKs confirm the path
            // carries) and rate-paced (no line-rate bursts that shallow
            // bottleneck buffers or ingress policers would clip).
            int pos = 0;
            while (pos < data.length) {
                int chunkSize = Math.min(maxChunkSize, data.length - pos);
                boolean windowOpen = awaitCongestionWindow(conn, chunkSize + CWND_PACKET_OVERHEAD, APP_SEND_STALL_ABORT_MS);
                if (conn.isSendAbandoned(stream.getStreamId())) {
                    throw new fudp.stream.StreamAbandonedException(stream.getStreamId());
                }
                if (!windowOpen) {
                    throw new IOException("Send stalled: congestion window closed for "
                            + APP_SEND_STALL_ABORT_MS + "ms (no ACKs from peer)");
                }
                boolean isLast = (pos + chunkSize >= data.length);
                if (!isLast) {
                    paceByRate(conn, chunkSize + CWND_PACKET_OVERHEAD);
                }
                byte[] chunk = Arrays.copyOfRange(data, pos, pos + chunkSize);
                long offset = stream.consumeSendOffset(chunkSize);
                StreamFrame frame = new StreamFrame(stream.getStreamId(), offset, chunk, isLast);
                sendFrame(conn, frame);
                pos += chunkSize;
                if (progress != null) progress.accept((long) pos, (long) data.length);
            }
        }
        stream.closeSend();
        // Every message has a stream of its own, and a reply comes on a new one, so
        // once the last frame is out this stream carries nothing more; the frames,
        // not the stream, are what a retransmission resends. Left in the manager,
        // every sent NOTIFY, PING and ACK would count against the peer's limit of
        // concurrent streams (100) until the node refused all new streams from the
        // peer, requests and responses included: seen on a CALL relay after a
        // minute of a meeting's attestations and notices.
        if (conn.getStreamManager() != null) conn.getStreamManager().removeStream(stream.getStreamId());
    }

    /**
     * Send data from an InputStream and close the stream.
     * Reads data in MTU-safe chunks from the InputStream, sending each as a StreamFrame.
     * The FIN flag is set on the last frame. This avoids loading the entire payload into memory.
     *
     * @param stream      The FUDP stream to send on
     * @param input       InputStream providing the data
     * @param totalLength Total number of bytes to read and send
     * @throws IOException if sending fails or the stream is broken
     */
    public void sendAndCloseFromInputStream(Stream stream, java.io.InputStream input, long totalLength) throws IOException {
        PeerConnection conn = getConnectionForStream(stream);
        if (conn == null) {
            throw new IOException("No connection for stream");
        }

        int maxChunkSize = maxStreamChunk();

        byte[] buffer = new byte[maxChunkSize];
        long remaining = totalLength;
        long lastSendProgressMs = System.currentTimeMillis();
        long lastProgressLogMs = lastSendProgressMs;

        while (remaining > 0) {
            int toRead = (int) Math.min(maxChunkSize, remaining);
            int bytesRead = readFully(input, buffer, toRead);
            if (bytesRead < toRead) {
                throw inputEnded(conn, stream, totalLength, remaining - bytesRead);
            }
            remaining -= bytesRead;
            boolean isLast = (remaining <= 0);

            // Congestion gate: only push what the ACK clock confirms the path
            // carries — the true pacing for slow WAN links. The OS-buffer
            // backpressure below only protects against local buffer overrun.
            boolean windowOpen = awaitCongestionWindow(conn, bytesRead + CWND_PACKET_OVERHEAD, APP_SEND_STALL_ABORT_MS);
            if (conn.isSendAbandoned(stream.getStreamId())) {
                throw new fudp.stream.StreamAbandonedException(stream.getStreamId());
            }
            if (!windowOpen) {
                throw new IOException("Upload stalled: congestion window closed for "
                        + APP_SEND_STALL_ABORT_MS + "ms (no ACKs from peer)");
            }
            // Rate pacing: spread packets at ~cwnd/sRTT, no line-rate bursts.
            if (!isLast) {
                paceByRate(conn, bytesRead + CWND_PACKET_OVERHEAD);
            }

            byte[] chunk = (bytesRead == buffer.length) ? buffer.clone() : Arrays.copyOf(buffer, bytesRead);
            long offset = stream.consumeSendOffset(bytesRead);
            StreamFrame frame = new StreamFrame(stream.getStreamId(), offset, chunk, isLast);
            // Backpressure: waits for the OS send buffer to drain when it is full,
            // pacing this loop to the real uplink rate instead of overrunning the
            // buffer and dropping packets locally (which triggers a retransmit storm).
            boolean sent = sendFrameBackpressured(conn, frame);
            if (sent) {
                lastSendProgressMs = System.currentTimeMillis();
            } else if (System.currentTimeMillis() - lastSendProgressMs > APP_SEND_STALL_ABORT_MS) {
                throw new IOException("Upload stalled: OS send buffer full for "
                        + APP_SEND_STALL_ABORT_MS + "ms (link may be down)");
            }

            long now = System.currentTimeMillis();
            if (totalLength >= 1024 * 1024 && now - lastProgressLogMs >= 5000) {
                lastProgressLogMs = now;
                var cc = conn.getCongestionControl();
                var rtt = conn.getRttEstimator();
                log.info("[Protocol] Sending stream {} to {}: {}/{} bytes handed to network, cwnd={}, inFlight={}, ccState={}, retrans={}, spuriousLoss={}, reorderThreshold={}, srtt={}ms, minRtt={}ms, lossRate={}, randomLosses={}, congestionCuts={}",
                        stream.getStreamId(), conn.getPeerId(), totalLength - remaining, totalLength,
                                cc.getCongestionWindow(), cc.getBytesInFlight(), cc.getState(),
                                conn.getRetransmitCount(), conn.getAckedAfterSuspectedLost(), conn.getPacketReorderThreshold(),
                                rtt.getSmoothedRtt(), rtt.getMinRtt(), String.format("%.3f", cc.getRecentLossRate()), cc.getRandomLosses(), cc.getCongestionCuts());
            }
        }
        stream.closeSend();
        if (conn.getStreamManager() != null) conn.getStreamManager().removeStream(stream.getStreamId());
    }

    /**
     * Send data from an InputStream without closing the stream.
     * Reads data in MTU-safe chunks from the InputStream, sending each as a StreamFrame.
     *
     * @param stream      The FUDP stream to send on
     * @param input       InputStream providing the data
     * @param totalLength Total number of bytes to read and send
     * @throws IOException if sending fails or the stream is broken
     */
    public void sendFromInputStream(Stream stream, java.io.InputStream input, long totalLength) throws IOException {
        PeerConnection conn = getConnectionForStream(stream);
        if (conn == null) {
            throw new IOException("No connection for stream");
        }

        int maxChunkSize = maxStreamChunk();

        byte[] buffer = new byte[maxChunkSize];
        long remaining = totalLength;
        long lastSendProgressMs = System.currentTimeMillis();
        long lastProgressLogMs = lastSendProgressMs;

        while (remaining > 0) {
            int toRead = (int) Math.min(maxChunkSize, remaining);
            int bytesRead = readFully(input, buffer, toRead);
            if (bytesRead < toRead) {
                throw inputEnded(conn, stream, totalLength, remaining - bytesRead);
            }
            remaining -= bytesRead;

            // Congestion gate (see sendAndCloseFromInputStream).
            boolean windowOpen = awaitCongestionWindow(conn, bytesRead + CWND_PACKET_OVERHEAD, APP_SEND_STALL_ABORT_MS);
            if (conn.isSendAbandoned(stream.getStreamId())) {
                throw new fudp.stream.StreamAbandonedException(stream.getStreamId());
            }
            if (!windowOpen) {
                throw new IOException("Stream send stalled: congestion window closed for "
                        + APP_SEND_STALL_ABORT_MS + "ms (no ACKs from peer)");
            }
            // Rate pacing: spread packets at ~cwnd/sRTT, no line-rate bursts.
            paceByRate(conn, bytesRead + CWND_PACKET_OVERHEAD);

            byte[] chunk = (bytesRead == buffer.length) ? buffer.clone() : Arrays.copyOf(buffer, bytesRead);
            long offset = stream.consumeSendOffset(bytesRead);
            StreamFrame frame = new StreamFrame(stream.getStreamId(), offset, chunk, false);
            // Backpressure (see sendAndCloseFromInputStream): pace to the uplink.
            boolean sent = sendFrameBackpressured(conn, frame);
            if (sent) {
                lastSendProgressMs = System.currentTimeMillis();
            } else if (System.currentTimeMillis() - lastSendProgressMs > APP_SEND_STALL_ABORT_MS) {
                throw new IOException("Stream send stalled: OS send buffer full for "
                        + APP_SEND_STALL_ABORT_MS + "ms (link may be down)");
            }

            long now = System.currentTimeMillis();
            if (totalLength >= 1024 * 1024 && now - lastProgressLogMs >= 5000) {
                lastProgressLogMs = now;
                var cc = conn.getCongestionControl();
                var rtt = conn.getRttEstimator();
                log.info("[Protocol] Sending stream {} to {}: {}/{} bytes handed to network, cwnd={}, inFlight={}, ccState={}, retrans={}, spuriousLoss={}, reorderThreshold={}, srtt={}ms, minRtt={}ms, lossRate={}, randomLosses={}, congestionCuts={}",
                        stream.getStreamId(), conn.getPeerId(), totalLength - remaining, totalLength,
                                cc.getCongestionWindow(), cc.getBytesInFlight(), cc.getState(),
                                conn.getRetransmitCount(), conn.getAckedAfterSuspectedLost(), conn.getPacketReorderThreshold(),
                                rtt.getSmoothedRtt(), rtt.getMinRtt(), String.format("%.3f", cc.getRecentLossRate()), cc.getRandomLosses(), cc.getCongestionCuts());
            }
        }
    }

    /**
     * The input held fewer bytes than announced, so the message can never be
     * completed: give the stream up instead of leaving the peer to wait for the rest.
     */
    private static java.io.EOFException inputEnded(PeerConnection conn, Stream stream, long total, long missing) {
        conn.markSendAbandoned(stream.getStreamId());
        conn.abandonPacketsForStream(stream.getStreamId());
        return new java.io.EOFException("Input ended " + missing + " bytes short of the announced " + total);
    }

    /**
     * Read exactly {@code len} bytes from input, or until EOF.
     * @return actual bytes read, or 0 if EOF immediately
     */
    private static int readFully(java.io.InputStream in, byte[] buf, int len) throws IOException {
        int totalRead = 0;
        while (totalRead < len) {
            int n = in.read(buf, totalRead, len - totalRead);
            if (n < 0) break;
            totalRead += n;
        }
        return totalRead;
    }

    // ===== DATAGRAM frames (FUDP7) =====

    private final AtomicLong datagramsSent = new AtomicLong();
    private final AtomicLong datagramsReceived = new AtomicLong();
    private final AtomicLong[] datagramDrops = new AtomicLong[DatagramResult.values().length];
    {
        for (int i = 0; i < datagramDrops.length; i++) datagramDrops[i] = new AtomicLong();
    }

    /**
     * Largest DATAGRAM payload that fits in one packet. Larger ones are
     * refused ({@link DatagramResult#TOO_LARGE}); datagrams are never fragmented.
     * PACKET_PREFIX budgets for the session epoch even once it is confirmed,
     * so the limit stays the same for the life of a connection.
     */
    public int getMaxDatagramSize() {
        return maxDatagramSize(maxPacketSize);
    }

    /**
     * {@link #getMaxDatagramSize()} for a given packet size: 1242 at the
     * default 1350, 1292 at 1400 (checked against {@code fudpVectors.json}).
     */
    public static int maxDatagramSize(int maxPacketSize) {
        int room = maxPacketSize - PacketHeader.HEADER_SIZE - PACKET_CRYPTO_OVERHEAD - PACKET_PREFIX;
        int size = room - 2; // type and a 1-byte length; shrink as the length varint grows
        while (size > 0 && DatagramFrame.encodedSize(size) > room) size--;
        return Math.max(0, size);
    }

    /**
     * Send one DATAGRAM frame: unreliable, unordered, never retransmitted.
     * It never waits — congestion window, pacing and a full socket buffer all
     * mean it is dropped, not delayed.
     */
    public DatagramResult sendDatagram(PeerConnection conn, byte[] data) {
        return sendDatagrams(conn, List.of(data))[0];
    }

    /**
     * Send several DATAGRAM frames, packed into as few packets as they fit.
     * Each is budgeted and may be dropped on its own.
     *
     * @return the outcome for each datagram, in order
     */
    public DatagramResult[] sendDatagrams(PeerConnection conn, List<byte[]> datagrams) {
        DatagramResult[] results = new DatagramResult[datagrams.size()];
        if (conn == null || !running || !channel.isOpen()
                || conn.getState() == ConnectionState.CLOSED || conn.getState() == ConnectionState.CLOSING) {
            return fill(results, 0, DatagramResult.NO_CONNECTION);
        }
        if (!conn.isDatagramsEnabled()) {
            return fill(results, 0, DatagramResult.NOT_ENABLED);
        }

        int room = maxFrameBytes;
        int maxSize = getMaxDatagramSize();
        List<Frame> frames = new ArrayList<>();
        List<Integer> packed = new ArrayList<>();
        int used = 0;
        for (int i = 0; i < results.length; i++) {
            byte[] data = datagrams.get(i);
            if (data.length > maxSize) {
                results[i] = drop(DatagramResult.TOO_LARGE);
                continue;
            }
            if (!conn.getDatagramBudget().tryConsume(data.length)) {
                results[i] = drop(DatagramResult.OVER_BUDGET);
                continue;
            }
            int size = DatagramFrame.encodedSize(data.length);
            if (used + size > room) {
                flushDatagramPacket(conn, frames, packed, results);
                used = 0;
            }
            frames.add(new DatagramFrame(data));
            packed.add(i);
            used += size;
        }
        flushDatagramPacket(conn, frames, packed, results);
        return results;
    }

    private void flushDatagramPacket(PeerConnection conn, List<Frame> frames, List<Integer> packed,
                                     DatagramResult[] results) {
        if (frames.isEmpty()) return;
        DatagramResult outcome;
        try {
            // bufferWaitMs = 0: send or drop, never wait for the socket.
            outcome = sendPacket(conn, withPendingAck(conn, frames), 0, 0)
                    ? DatagramResult.SENT : DatagramResult.BUFFER_FULL;
        } catch (IOException e) {
            outcome = DatagramResult.BUFFER_FULL;
        }
        for (int i : packed) {
            results[i] = outcome == DatagramResult.SENT ? DatagramResult.SENT : drop(outcome);
        }
        if (outcome == DatagramResult.SENT) datagramsSent.addAndGet(packed.size());
        frames.clear();
        packed.clear();
    }

    private DatagramResult drop(DatagramResult reason) {
        datagramDrops[reason.ordinal()].incrementAndGet();
        return reason;
    }

    private DatagramResult[] fill(DatagramResult[] results, int from, DatagramResult reason) {
        for (int i = from; i < results.length; i++) results[i] = drop(reason);
        return results;
    }

    /** DATAGRAM frames handed to the socket. */
    public long getDatagramsSent() {
        return datagramsSent.get();
    }

    /** DATAGRAM frames received and parsed. */
    public long getDatagramsReceived() {
        return datagramsReceived.get();
    }

    /** DATAGRAM frames dropped at this sender for the given reason. */
    public long getDatagramsDropped(DatagramResult reason) {
        return datagramDrops[reason.ordinal()].get();
    }

    /** Packets sent larger than maxPacketSize; nonzero means a size-budget bug. */
    public long getOversizePacketCount() {
        return oversizePacketCount.get();
    }

    /** Packets that authenticated but whose frames could not be parsed. */
    public long getFrameParseFailCount() {
        return frameParseFailCount.get();
    }

    /**
     * Test hook: send arbitrary frames in one packet, bypassing every check.
     * Used to put frames an older peer cannot parse on the wire.
     */
    boolean sendFramesForTest(PeerConnection conn, List<Frame> frames) throws IOException {
        return sendPacket(conn, frames, 0, DEFAULT_SEND_BUFFER_WAIT_MS);
    }

    /**
     * Close a specific connection by connectionId.
     */
    public void close(long connectionId, int errorCode, String reason) throws IOException {
        PeerConnection conn = connectionManager.getByConnectionId(connectionId);
        if (conn == null) return;

        ConnectionCloseFrame frame = new ConnectionCloseFrame(errorCode, reason);
        sendFrame(conn, frame);
        conn.setState(ConnectionState.CLOSING);
    }

    /**
     * Close all connections for a peer.
     */
    public void closeAll(String peerId, int errorCode, String reason) throws IOException {
        for (PeerConnection conn : connectionManager.getConnectionsByPeerId(peerId)) {
            ConnectionCloseFrame frame = new ConnectionCloseFrame(errorCode, reason);
            sendFrame(conn, frame);
            conn.setState(ConnectionState.CLOSING);
        }
    }

    /**
     * Send a single frame.
     */
    private void sendFrame(PeerConnection conn, Frame frame) throws IOException {
        sendPacket(conn, withPendingAck(conn, List.of(frame)));
    }

    /**
     * The frames for one packet: {@code frames}, plus the pending ACK if it
     * fits beside them within maxPacketSize. An ACK that does not fit is sent
     * in a packet of its own first — never truncated to fit, since every ACK
     * frame's full ranges are what protect against earlier ACKs being lost
     * (FUDP3 §2.1).
     */
    private List<Frame> withPendingAck(PeerConnection conn, List<Frame> frames) throws IOException {
        AckManager acks = conn.getAckManager();
        if (!acks.hasPendingAcks()) return frames;
        AckFrame ack = acks.generateAckFrame(maxFrameBytes);
        if (ack == null) return frames;
        int used = 0;
        for (Frame f : frames) used += f.getSize();
        if (used + ack.getSize() <= maxFrameBytes) {
            List<Frame> out = new ArrayList<>(frames.size() + 1);
            out.add(ack);
            out.addAll(frames);
            return out;
        }
        sendPacket(conn, List.of(ack));
        return frames;
    }

    // Backpressure budget for application bulk-send loops: how long a single
    // datagram may wait for the OS send buffer to drain before it is dropped.
    // On a live-but-slow uplink a slot frees within a few ms, so this is almost
    // never approached; it bounds the wait if the buffer is momentarily full.
    private static final long APP_SEND_BUFFER_WAIT_MS = 1_000;

    // If an application send loop makes NO forward progress (every datagram
    // dropped because the buffer never drains) for this long, the link is
    // effectively down — abort the transfer instead of hanging. Matches the
    // request idle-timeout budget in spirit.
    private static final long APP_SEND_STALL_ABORT_MS = 30_000;

    /**
     * Send a single frame on the application bulk-send path, applying send-buffer
     * backpressure so the sender paces itself to the real uplink rate.
     *
     * @return true if the datagram was sent, false if it was dropped (buffer full).
     */
    private boolean sendFrameBackpressured(PeerConnection conn, Frame frame) throws IOException {
        return sendPacket(conn, withPendingAck(conn, List.of(frame)), 0, APP_SEND_BUFFER_WAIT_MS);
    }

    /**
     * Send a packet with frames.
     */
    private void sendPacket(PeerConnection conn, List<Frame> frames) throws IOException {
        sendPacket(conn, frames, 0);
    }

    /**
     * Send a packet with frames, optionally inheriting a retransmit count from a previous attempt.
     */
    private void sendPacket(PeerConnection conn, List<Frame> frames, int retransmitCount) throws IOException {
        sendPacket(conn, frames, retransmitCount, DEFAULT_SEND_BUFFER_WAIT_MS);
    }

    // Default budget for waiting on a full OS send buffer before dropping a
    // datagram (loss recovery will retransmit it). Best-effort senders
    // (retransmit task, control packets) use this small value so they never
    // block the shared scheduler thread for long. Application bulk-send loops
    // pass a larger budget to get real backpressure (see APP_SEND_BUFFER_WAIT_MS).
    private static final long DEFAULT_SEND_BUFFER_WAIT_MS = 10;

    /**
     * Send a packet with frames.
     *
     * @param bufferWaitMs how long to wait for the OS send buffer to drain if it
     *        is full, before giving up and dropping the datagram. A live-but-slow
     *        uplink frees a slot within milliseconds, so a large budget here acts
     *        as backpressure that paces the sender to the real link rate instead
     *        of overrunning the buffer and dropping packets locally.
     * @return true if the datagram was handed to the OS, false if the send buffer
     *         stayed full for the whole budget (datagram dropped; it remains in
     *         sentPackets and loss recovery will retransmit it).
     */
    private boolean sendPacket(PeerConnection conn, List<Frame> frames, int retransmitCount, long bufferWaitMs) throws IOException {
        // Check if channel is still open
        if (!running || !channel.isOpen()) {
            return false;
        }

        // Allocate packet number
        long packetNumber = conn.allocatePacketNumber();

        // Create packet
        Packet packet = new Packet(conn.getConnectionId(), packetNumber);
        for (Frame frame : frames) {
            packet.addFrame(frame);
        }

        // Every packet is stamped, bare ACKs included: without a timestamp the
        // receiver cannot tell an old captured packet from a new one.
        boolean includeTimestamp = true;
        // E2: Skip epoch once peer has confirmed receipt (saves 8 bytes)
        boolean includeEpoch = !conn.isEpochConfirmed();

        // Encrypt using AsyTwoWay
        packetCrypto.encryptPacket(packet, conn.getPeerId(), conn.getPeerPublicKey(),
                includeTimestamp, includeEpoch);

        // IMPORTANT: Record in sentPackets BEFORE sending the UDP datagram.
        // On localhost (near-zero latency), the ACK can arrive before recordSentPacket
        // is called.  If the ACK handler calls sentPackets.remove(pn) and finds nothing,
        // onAck() is never called, bytesInFlight is never decremented, and the packet
        // sits in sentPackets until the retransmit task falsely marks it as lost.
        byte[] data = packet.toBytes();
        if (data.length > maxPacketSize) {
            // Every sender budgets to maxFrameBytes, so this is a bug in the
            // budget, not a condition to handle: count it loudly and send anyway.
            long n = oversizePacketCount.incrementAndGet();
            if (n <= 5 || n % 1000 == 0) {
                log.error("[Protocol] Sent a {}-byte packet over maxPacketSize {} (frames={}, count={})",
                        data.length, maxPacketSize, frames, n);
            }
        }
        boolean ackEliciting = packet.isAckEliciting();
        conn.recordSentPacket(packetNumber, frames, data.length, ackEliciting, retransmitCount);
        // Only ack-eliciting packets count toward bytesInFlight (QUIC RFC 9002):
        // ACK-only packets are never acknowledged nor tracked in sentPackets, so
        // counting them would leak bytesInFlight upward until the congestion
        // window jams shut for senders gated on it.
        if (ackEliciting) {
            conn.getCongestionControl().onSend(data.length);
        }

        return writeDatagram(conn, data, bufferWaitMs);
    }

    /**
     * Write an already-serialized datagram to the socket, waiting up to
     * {@code bufferWaitMs} for the OS send buffer to drain if it is full.
     *
     * @return true if sent, false if the buffer stayed full for the whole budget.
     */
    private boolean writeDatagram(PeerConnection conn, byte[] data, long bufferWaitMs) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(data);
        try {
            int sent = sendRaw(buffer, conn.getPeerAddress());
            if (sent == 0) {
                sendDropCount.incrementAndGet();
                // OS send buffer full: the uplink is draining slower than we are
                // sending. Wait for a slot to free up (backpressure) with escalating
                // backoff, up to bufferWaitMs, instead of immediately dropping.
                long deadline = System.currentTimeMillis() + bufferWaitMs;
                long backoffNanos = 200_000L; // 200us, doubles up to ~4ms
                while (sent == 0 && System.currentTimeMillis() < deadline) {
                    java.util.concurrent.locks.LockSupport.parkNanos(backoffNanos);
                    if (backoffNanos < 4_000_000L) backoffNanos *= 2;
                    buffer.rewind();
                    sent = sendRaw(buffer, conn.getPeerAddress());
                }
                if (sent == 0 && bufferWaitMs == 0) {
                    // Send-or-drop caller (DATAGRAM): the drop is the contract.
                    sendTotalCount.incrementAndGet();
                    return false;
                }
                if (sent == 0) {
                    long fails = sendFailCount.incrementAndGet();
                    if (fails <= 5 || fails % 100 == 0) {
                        System.err.println("[SEND-FAIL] Dropped packet after " + bufferWaitMs + "ms buffer wait! drops="
                                + sendDropCount.get() + " fails=" + fails + " total=" + sendTotalCount.get());
                    }
                    sendTotalCount.incrementAndGet();
                    return false;
                }
            }
            sendTotalCount.incrementAndGet();
            return true;
        } catch (java.nio.channels.ClosedChannelException e) {
            // Channel closed during shutdown, ignore
            return false;
        }
    }

    /**
     * Receive loop - processes packets inline in a single dedicated thread.
     * Single-threaded processing ensures in-order delivery and avoids
     * replay-protection and stream-reassembly races.
     */
    // Monitoring counters
    private final AtomicLong receivedPacketCount = new AtomicLong();
    private final AtomicLong decryptFailCount = new AtomicLong();
    private final AtomicLong sendDropCount = new AtomicLong();
    private final AtomicLong sendFailCount = new AtomicLong();
    private final AtomicLong sendTotalCount = new AtomicLong();

    private final AtomicLong replayDuplicateCount = new AtomicLong();
    private final AtomicLong packetsFullyProcessed = new AtomicLong();
    private final AtomicLong decryptDropCount = new AtomicLong();
    private final AtomicLong unsupportedVersionCount = new AtomicLong();
    private final AtomicLong frameParseFailCount = new AtomicLong();
    private final AtomicLong oversizePacketCount = new AtomicLong();

    /**
     * Versions we accept on the data path. Currently only the single
     * released wire format; future protocol upgrades will use the CAPS
     * frame negotiation path to widen this set during a rollout window.
     */
    private static boolean isSupportedDataVersion(int v) {
        return v == PacketHeader.CURRENT_VERSION;
    }

    /** Where FUDP over TCP connects and listens (FUDP8). */
    public TcpBridge tcp() {
        return tcp;
    }

    /**
     * Every packet leaves here: over TCP to a peer the bridge carries, over
     * UDP to anyone else. @return bytes handed on; 0 if TCP's queue is full.
     */
    private int sendRaw(ByteBuffer buffer, SocketAddress to) throws IOException {
        if (tcp.owns(to)) {
            byte[] packet = new byte[buffer.remaining()];
            buffer.get(packet);
            return tcp.send(to, packet) ? packet.length : 0;
        }
        return channel.send(buffer, to);
    }

    private void receiveLoop() {
        ByteBuffer buffer = ByteBuffer.allocate(65536);

        // An empty socket is waited on with a selector, which wakes the moment
        // a packet lands. This used to Thread.sleep(1), which on macOS sleeps
        // 1-10 ms: every packet arriving on a quiet connection sat in the
        // kernel for up to one sleep, per hop — fatal for DATAGRAM audio.
        Selector selector = null;
        try {
            selector = Selector.open();
            channel.register(selector, SelectionKey.OP_READ);
        } catch (IOException e) {
            log.warn("[Protocol] Selector unavailable, falling back to polling: {}", e.getMessage());
            selector = null;
        }
        receiveSelector = selector;

        while (running) {
            try {
                boolean idle = true;
                Object[] fromTcp;
                for (int i = 0; i < RECEIVE_BATCH && (fromTcp = tcpInbox.poll()) != null; i++) {
                    idle = false;
                    receivedPacketCount.incrementAndGet();
                    handleIncomingPacket((byte[]) fromTcp[0], (SocketAddress) fromTcp[1]);
                }
                for (int i = 0; i < RECEIVE_BATCH; i++) {
                    buffer.clear();
                    SocketAddress sender = channel.receive(buffer);
                    if (sender == null) break;
                    idle = false;
                    buffer.flip();
                    byte[] data = new byte[buffer.remaining()];
                    buffer.get(data);
                    receivedPacketCount.incrementAndGet();
                    handleIncomingPacket(data, sender);
                }
                if (!idle) continue;
                if (selector != null) {
                    // Timeout is only a backstop for noticing !running.
                    selector.select(100);
                    selector.selectedKeys().clear();
                } else {
                    Thread.sleep(1);
                }
            } catch (Exception e) {
                if (running) {
                    log.warn("[Protocol] Error in receive loop: {}", e.getMessage(), e);
                }
            }
        }
        if (selector != null) {
            try {
                selector.close();
            } catch (IOException ignored) {
                // Best effort
            }
        }
    }

    private void handleIncomingPacket(byte[] data, SocketAddress from) {
        try {
            // IP verification (DDoS defense) - before any expensive crypto
            if (ipVerifier != null) {
                IpVerifier.Decision decision = ipVerifier.checkIncoming(from, data);
                switch (decision) {
                    case VERIFIED_ALLOW:
                    case DISABLED:
                    case CHALLENGE_VERIFIED:
                        break; // Continue processing
                    default:
                        return; // Drop packet (rate limited, challenge pending, etc.)
                }
            }

            // Parse packet header
            Packet packet = Packet.fromBytes(data);

            // Plaintext control handling (HELLO / PUBLIC_KEY / CHALLENGE / CHALLENGE_RESPONSE)
            if (packet.getHeader().isControlPacket()) {
                handlePlaintextControl(packet, from);
                return;
            }

            // Ignore plaintext error packets
            if (packet.getHeader().isErrorPacket()) {
                return;
            }

            // F1c: data-path version gate. Reject any data/ack packet whose
            // header version is not currently supported BEFORE we burn ECDH
            // on it. Senders that pre-date header-AAD enforcement omitted
            // AAD entirely — silently accepting them here would recreate
            // the F1 vulnerability. Control packets are plaintext and
            // version-agnostic, so the check is scoped to data/ack.
            int wireVersion = packet.getHeader().getVersion();
            if (!isSupportedDataVersion(wireVersion)) {
                long n = unsupportedVersionCount.incrementAndGet();
                if (n <= 5 || n % 1000 == 0) {
                    log.warn("[Protocol] Rejecting data packet from {} with unsupported version {} (count={})",
                            from, wireVersion, n);
                }
                return;
            }

            // Source-rate guard before the expensive ECDH/decrypt step (N1).
            // Independent of DDoS defense being enabled — protects against
            // an attacker flooding fresh per-packet pubkeys to force ECDH
            // misses, even on nodes that opt out of IpVerifier.
            // Only packets from keys we share no secret with yet: those cost an ECDH.
            // A peer we already know is never dropped for junk that someone else
            // sends from its address (spoofed, or behind the same NAT).
            boolean knownSender = packetCrypto.isKnownSender(packet);
            if (!knownSender && decryptRateLimiter.shouldDrop(from)) {
                long n = decryptDropCount.incrementAndGet();
                if (n <= 5 || n % 1000 == 0) {
                    log.warn("[Protocol] Dropping packet from {} due to recent decrypt-failure flood (drops={})",
                            from, n);
                }
                return;
            }

            // Decrypt and identify sender
            String senderId;
            try {
                senderId = packetCrypto.decryptPacket(packet);
            } catch (FrameParseException e) {
                // Authentic packet, unreadable frames (e.g. a frame type newer
                // than ours). Lose this packet only: its sender is genuine, so
                // it must not feed the decrypt-failure limiter, which after a
                // few in a row would drop EVERY packet from that address.
                long n = frameParseFailCount.incrementAndGet();
                if (n <= 5 || n % 1000 == 0) {
                    log.warn("[Protocol] Dropping packet {} from {} ({}): {} (count={})",
                            packet.getPacketNumber(), e.getSenderId(), from,
                            e.getCause() != null ? e.getCause().getMessage() : e.getMessage(), n);
                }
                if (!knownSender) decryptRateLimiter.recordSuccess(from);
                return;
            } catch (Exception e) {
                long dfCount = decryptFailCount.incrementAndGet();
                if (dfCount <= 5 || dfCount % 100 == 0) {
                    log.warn("[Protocol] Decrypt failure (count={}, pktNum={}, from={})",
                            dfCount, packet.getPacketNumber(), from);
                }
                // Track failure for per-source rate limiting (N1).
                if (!knownSender) decryptRateLimiter.recordFailure(from);
                // Do NOT reply with PUBLIC_KEY on decrypt failure (N2). It
                // turns this socket into a reflection amplifier for spoofed
                // source IPs. Peers that need our pubkey must send an
                // explicit CONTROL_HELLO; that path is rate-limited via
                // allowPublicKeyResponse(). Drop silently.
                return;
            }
            // Successful decrypt: clear any failure history for this source
            // so a transient burst of bad packets doesn't penalise a
            // legitimate peer once they recover.
            if (!knownSender) decryptRateLimiter.recordSuccess(from);

            // Replay check FIRST, before the packet changes anything. It is authentic,
            // but anyone who captured it can send it again, from any address, at any
            // time. Acting on it before this check let one captured packet close the
            // connection, move it to another address, or reset it and run old requests
            // again.
            long remoteConnId = packet.getConnectionId();
            boolean stamped = packet.getHeader().hasTimestamp();
            if (!stamped && !packet.isAckOnly()) {
                // Every sender stamps anything but a bare ACK.
                invalidTimestampCount.incrementAndGet();
                return;
            }
            ReplayProtection.Verdict verdict = replayProtection.check(senderId, remoteConnId,
                    packet.getPacketNumber(), stamped ? packet.getTimestamp() : null, packet.getSessionEpoch());
            ReplayProtection.CheckResult result = verdict.result();

            if (result == ReplayProtection.CheckResult.INVALID_TIMESTAMP) {
                // Drop the packet; do NOT close the connection. The packet is real, so
                // closing here handed anyone who captured one a connection reset to
                // replay at will: it fails this check by arithmetic alone once the
                // tolerance has elapsed.
                long n = invalidTimestampCount.incrementAndGet();
                if (n <= 5 || n % 1000 == 0) {
                    log.warn("[Protocol] Dropping packet with out-of-tolerance timestamp from {} (count={})",
                            senderId, n);
                }
                return;
            }
            if (result == ReplayProtection.CheckResult.DUPLICATE) {
                // Drop it silently, with no ACK (FUDP4V1). sendPacket() allocates a
                // fresh packet number on every send, retransmissions included, so a
                // repeated number is never a retry: it is a duplicated datagram or a
                // replay. ACKing one also refreshed that number's receive time in
                // AckManager, which stalled its retention pruning for as long as the
                // replay went on.
                replayDuplicateCount.incrementAndGet();
                return;
            }

            // A close needs no connection of its own: creating one just to tear it
            // down caused rapid create/remove churn when we had closed already.
            if (isCloseOnlyPacket(packet)) {
                PeerConnection closing = findConnection(senderId, remoteConnId, from);
                if (closing != null) {
                    closedByPeer(closing);
                } else {
                    log.debug("Ignoring CONNECTION_CLOSE from {} for peer {} — no active connection to close",
                            from, senderId);
                }
                return;
            }

            PeerConnection conn;
            if (result == ReplayProtection.CheckResult.UNVERIFIED) {
                // A bare ACK of unknown age, the first we see of this connection ID
                // (senders before 2026-12-23 do not stamp ACKs). Take it as an ACK on
                // the connection we have at that address; learn nothing from it.
                conn = findConnection(senderId, remoteConnId, from);
                if (conn == null || !from.equals(conn.getPeerAddress())) return;
            } else {
                conn = resolveConnection(senderId, remoteConnId, from, packet, verdict.newest());
                if (conn == null) return;
            }
            // Keep the two endpoints' stream allocators in disjoint ID spaces
            // (lower FID even, higher FID odd) so they can never collide.
            conn.getStreamManager().initLocalStreamParity(
                    getLocalFid().compareTo(senderId) < 0 ? 0 : 1);
            if (packet.getPeerPublicKey() != null) {
                conn.setPeerPublicKey(packet.getPeerPublicKey());
            }

            // E2: If epoch was not included in packet, use the connection's known epoch
            long incomingEpoch = result == ReplayProtection.CheckResult.UNVERIFIED ? 0 : packet.getSessionEpoch();
            if (incomingEpoch == 0) {
                incomingEpoch = conn.getSessionEpoch();
            }
            // Store session epoch on the connection (first packet sets it).
            if (incomingEpoch != 0 && conn.getSessionEpoch() == 0) {
                conn.setSessionEpoch(incomingEpoch);
            }

            // Session epoch based stale connection eviction.
            // Only evict connections from the SAME address with a different epoch (peer restart).
            // Connections from different addresses are different physical devices and must be kept.
            if (incomingEpoch != 0) {
                long now = System.currentTimeMillis();
                for (PeerConnection other : connectionManager.getConnectionsByPeerId(senderId)) {
                    if (other.getConnectionId() == conn.getConnectionId()) continue;
                    long otherEpoch = other.getSessionEpoch();
                    if (otherEpoch != 0 && otherEpoch != incomingEpoch
                            && other.getPeerAddress().equals(conn.getPeerAddress())) {
                        long idle = now - other.getLastActivity().toEpochMilli();
                        if (idle > STALE_IDLE_THRESHOLD_MS) {
                            log.info("[Protocol] Evicting stale connection {} for peer {} " +
                                            "(idle={}ms, epoch={}, new epoch={} from {})",
                                    other.getConnectionId(), senderId, idle, otherEpoch, incomingEpoch, from);
                            other.setState(ConnectionState.CLOSED);
                            connectionManager.removeConnection(other.getConnectionId());
                        }
                    }
                }
            }

            // Handle peer restart
            if (result == ReplayProtection.CheckResult.PEER_RESTART) {
                if (conn.tryMarkPeerRestartHandled()) {
                    log.info("[Protocol] Peer restart detected for {}", senderId);
                    resetConnection(conn);
                    // The restarted peer may run different software; datagram
                    // capability must be re-established by the application.
                    conn.setDatagramsEnabled(false);
                }
            }

            // Track the epoch the peer stamps, not just the first one this
            // connection ever saw. Packets that omit it (the peer stops sending
            // it once we confirm) are checked against conn.getSessionEpoch()
            // above. When a reconnecting peer reuses an old connection object
            // (same address, new remote connId), a stale stored epoch made every
            // epoch-less packet look like another restart: the reset sent the
            // stream allocator back to 0, and the next reply reused a stream ID
            // the peer had already retired, so the peer dropped it and the
            // request timed out.
            if (packet.getHeader().hasEpoch() && incomingEpoch != 0) {
                conn.setSessionEpoch(incomingEpoch);
            }

            boolean ackEliciting = packet.isAckEliciting();
            conn.onPacketReceived(data.length);

            if (ackEliciting) {
                conn.getAckManager().onPacketReceived(packet.getPacketNumber());
            } else {
                // ACK-only / DATAGRAM-only: listed in later ACKs so the ranges
                // have holes only where packets were lost; elicits none.
                conn.getAckManager().onNonElicitingPacketReceived(packet.getPacketNumber());
            }

            // Process frames
            for (Frame frame : packet.getFrames()) {
                handleFrame(conn, frame);
            }
            packetsFullyProcessed.incrementAndGet();

            // Send immediate ACK if needed
            if (ackEliciting && conn.getAckManager().shouldSendAckImmediately()) {
                sendAck(conn);
            }

            // Notify listeners
            for (PacketListener listener : packetListeners) {
                listener.onPacketReceived(conn, packet);
            }

        } catch (Exception e) {
            if (running) {
                // Goes through the logger (not System.err) so it lands in the log
                // file — an exception here silently kills processing of the packet.
                log.error("[Protocol] Error handling packet from {}: {}", from, e.getMessage(), e);
            }
        }
    }

    /**
     * The connection a verified packet belongs to, changing nothing: the one bound
     * to the connection ID the peer stamps, else the one at that address whose
     * remote ID we have not learned yet. Null if there is none.
     */
    private PeerConnection findConnection(String senderId, long remoteConnId, SocketAddress from) {
        PeerConnection conn = connectionManager.getByRemoteConnId(senderId, remoteConnId);
        if (conn != null) return conn;
        conn = connectionManager.getByAddress(from);
        return conn != null && conn.getPeerId().equals(senderId) && conn.getRemoteConnectionId() == 0
                ? conn : null;
    }

    /**
     * Resolve, migrate, rebuild or create the connection for a packet that passed
     * the replay check. PRIMARY key: the remote connectionId the peer stamps in
     * every packet header — it identifies the peer's connection state (packet-number
     * space, streams, tombstones) and survives source-address changes. Address is
     * only the current path.
     *
     * @param newest the packet has the highest number seen on its connection
     * @return null if the packet must be dropped
     */
    private PeerConnection resolveConnection(String senderId, long remoteConnId, SocketAddress from,
                                             Packet packet, boolean newest) {
        boolean stamped = packet.getHeader().hasTimestamp();
        PeerConnection conn = connectionManager.getByRemoteConnId(senderId, remoteConnId);
        if (conn != null) {
            // NAT rebind / path change for an existing connection. Without migration
            // this would create a phantom "new" connection: its fresh packet numbers
            // would look like replays to the old one, ACKs and responses would go to a
            // dead address, and a restarted stream allocator would collide with retired
            // stream IDs (field failure 2026-07-14). Only the newest packet says where
            // the peer is: a delayed one from the old path must not move it back.
            if (newest && !from.equals(conn.getPeerAddress())) {
                log.info("[Protocol] Peer {} connection {} migrated address {} -> {}",
                        senderId, conn.getConnectionId(), conn.getPeerAddress(), from);
                connectionManager.migrateAddress(conn, from);
            }
        } else {
            // An ACK acknowledges packets of a connection we no longer have.
            if (!stamped) return null;
            PeerConnection atAddress = connectionManager.getByAddress(from);
            if (atAddress != null && atAddress.getPeerId().equals(senderId)
                    && (atAddress.getState() == ConnectionState.CLOSING
                    || atAddress.getState() == ConnectionState.CLOSED)) {
                // We told the peer this one is over; it has started a new one.
                connectionManager.removeConnection(atAddress.getConnectionId());
            }
            conn = connectionManager.getOrCreate(senderId, from);
            long knownRemoteId = conn.getRemoteConnectionId();
            if (knownRemoteId == 0) {
                connectionManager.bindRemoteConnId(remoteConnId, conn);
            } else {
                // Same peer+address but a NEW remote connectionId: the peer rebuilt its
                // connection object (fresh packet numbers and streams). Reset our
                // receive state so the fresh state isn't judged as duplicates against
                // the old one. A packet sent before what we already have from the
                // current connection is a delayed one from the previous: resetting for
                // it would wipe the live connection.
                if (packet.getTimestamp() < conn.getLastPeerTimestamp()) return null;
                log.info("[Protocol] Peer {} rebuilt its connection (remote connId {} -> {}), resetting state on {}",
                        senderId, knownRemoteId, remoteConnId, conn.getConnectionId());
                connectionManager.unbindRemoteConnId(knownRemoteId, conn);
                resetConnection(conn);
                connectionManager.bindRemoteConnId(remoteConnId, conn);
            }
        }
        if (stamped) conn.onPeerTimestamp(packet.getTimestamp());
        return conn;
    }

    /** The peer started over on this connection: forget its streams, ours and the listeners'. */
    private void resetConnection(PeerConnection conn) {
        conn.resetForPeerRestart();
        for (PacketListener listener : packetListeners) {
            try {
                listener.onConnectionReset(conn);
            } catch (RuntimeException e) {
                log.warn("[Protocol] onConnectionReset failed for connection {}", conn.getConnectionId(), e);
            }
        }
    }

    /** The peer closed the connection: remove it and tell the listeners. */
    private void closedByPeer(PeerConnection conn) {
        conn.setState(ConnectionState.CLOSED);
        connectionManager.removeConnection(conn.getConnectionId());
        log.debug("Peer {} closed connection {}", conn.getPeerId(), conn.getConnectionId());
        for (PacketListener listener : packetListeners) {
            try {
                listener.onConnectionClosed(conn);
            } catch (RuntimeException e) {
                log.warn("[Protocol] onConnectionClosed failed for connection {}", conn.getConnectionId(), e);
            }
        }
    }

    /**
     * Check if a packet contains only CONNECTION_CLOSE frame(s) and no data frames.
     */
    private boolean isCloseOnlyPacket(Packet packet) {
        List<Frame> frames = packet.getFrames();
        if (frames == null || frames.isEmpty()) return false;
        for (Frame frame : frames) {
            if (frame.getType() != FrameType.CONNECTION_CLOSE && frame.getType() != FrameType.ACK) {
                return false;
            }
        }
        // Must have at least one CONNECTION_CLOSE frame
        for (Frame frame : frames) {
            if (frame.getType() == FrameType.CONNECTION_CLOSE) {
                return true;
            }
        }
        return false;
    }

    private int localPort() {
        try { return ((InetSocketAddress) channel.getLocalAddress()).getPort(); } catch (Exception e) { return -1; }
    }

    /**
     * Handle plaintext control packets (HELLO / PUBLIC_KEY / CHALLENGE / CHALLENGE_RESPONSE).
     */
    private void handlePlaintextControl(Packet packet, SocketAddress from) {
        byte[] payload = packet.getEncryptedPayload();
        if (payload == null || payload.length == 0 || payload.length > CONTROL_PAYLOAD_MAX) {
            return; // Drop malformed/oversized control payloads
        }

        byte controlType = payload[0];
        switch (controlType) {
            case CONTROL_HELLO -> sendPublicKeyResponse(from);
            case CONTROL_PUBLIC_KEY -> {
                // A compressed secp256k1 key, nothing else. Anything malformed must not
                // use up the pending request the real answer is coming for.
                if (payload.length != 34 || (payload[1] != 0x02 && payload[1] != 0x03)) {
                    return;
                }
                byte[] pubkey = Arrays.copyOfRange(payload, 1, payload.length);
                
                // Find matching pending request by IP:port (key format may differ due to hostname)
                String matchedKey = findPendingRequestKey(from);
                if (matchedKey != null) {
                    log.debug("[Protocol] Received PUBLIC_KEY from {}, matched key: {}", from, matchedKey);
                    CopyOnWriteArrayList<CompletableFuture<byte[]>> waiters = pendingPublicKeyRequests.remove(matchedKey);
                    if (waiters != null) {
                        for (CompletableFuture<byte[]> waiter : waiters) {
                            waiter.complete(pubkey);
                        }
                    }
                } else {
                    log.debug("[Protocol] Received PUBLIC_KEY from {} but no pending request found", from);
                }
            }
            case CONTROL_CHALLENGE -> {
                // We received a challenge from a peer we're trying to connect to
                // This is the initiator side - solve the PoW and send response
                if (challengeHandler != null) {
                    challengeHandler.handleChallenge(from, payload);
                }
            }
            case CONTROL_CHALLENGE_RESPONSE -> {
                // Challenge responses are handled in IpVerifier.checkIncoming()
                // This case is here for completeness if the packet gets through
            }
            default -> {
                // Unknown control type, ignore
            }
        }
    }

    /**
     * Send our public key as plaintext CONTROL packet with basic rate limiting.
     */
    private void sendPublicKeyResponse(SocketAddress to) {
        if (!allowPublicKeyResponse(to)) {
            return;
        }

        try {
            Packet packet = new Packet(0, 0);
            packet.getHeader().setPacketType(PacketHeader.PACKET_TYPE_CONTROL);

            byte[] pubkey = cryptoManager.getLocalPublicKey();
            byte[] payload = new byte[1 + pubkey.length];
            payload[0] = CONTROL_PUBLIC_KEY;
            System.arraycopy(pubkey, 0, payload, 1, pubkey.length);

            packet.setEncryptedPayload(payload); // plaintext payload in control packet

            byte[] data = packet.toBytes();
            ByteBuffer buffer = ByteBuffer.wrap(data);
            sendRaw(buffer, to);
        } catch (Exception e) {
            log.warn("[Protocol] Failed to send PUBLIC_KEY to {}: {}", to, e.getMessage());
        }
    }

    /**
     * Sliding window limiter to prevent PUBLIC_KEY spam per remote address.
     */
    private boolean allowPublicKeyResponse(SocketAddress to) {
        String key = to.toString();
        long now = System.currentTimeMillis();
        if (publicKeyResponseBuckets.size() >= PUBKEY_MAX_BUCKETS) {
            // A flood of spoofed sources: don't wait for the periodic cleanup.
            publicKeyResponseBuckets.values().removeIf(b -> now - b.windowStart > PUBKEY_WINDOW_MS);
            if (publicKeyResponseBuckets.size() >= PUBKEY_MAX_BUCKETS) publicKeyResponseBuckets.clear();
        }
        PublicKeyResponseBucket bucket = publicKeyResponseBuckets.computeIfAbsent(
                key, k -> new PublicKeyResponseBucket(now, 0));

        synchronized (bucket) {
            if (now - bucket.windowStart > PUBKEY_WINDOW_MS) {
                bucket.windowStart = now;
                bucket.count = 0;
            }

            if (bucket.count >= PUBKEY_MAX_PER_WINDOW) {
                return false;
            }

            bucket.count++;
            return true;
        }
    }

    private static class PublicKeyResponseBucket {
        long windowStart;
        int count;

        PublicKeyResponseBucket(long windowStart, int count) {
            this.windowStart = windowStart;
            this.count = count;
        }
    }

    /**
     * Handle a single frame.
     */
    // Debug: track total stream frames delivered
    private final AtomicLong totalStreamFramesDelivered = new AtomicLong();
    
    private void handleFrame(PeerConnection conn, Frame frame) throws IOException {
        switch (frame.getType()) {
            case STREAM -> {
                StreamFrame streamFrame = (StreamFrame) frame;
                if (conn.getStreamManager().isRetired(streamFrame.getStreamId())) {
                    // Late/retransmitted frame for a stream whose message was already
                    // delivered. Drop it — re-creating the stream would reassemble and
                    // process the whole message again (duplicate request execution).
                    // The packet itself was ACKed at packet level, so the sender's
                    // retransmission of it stops.
                    log.debug("[Protocol] Dropping frame for retired stream {} offset={} fin={} peer={}",
                            streamFrame.getStreamId(), streamFrame.getOffset(), streamFrame.isFin(), conn.getPeerId());
                    // If we dropped the stream unfinished, the sender is still sending
                    // it: ask it again to stop (rate-limited; the frame is not reliable).
                    if (conn.isRecvStopped(streamFrame.getStreamId())) {
                        sendStopSending(conn, streamFrame.getStreamId());
                    }
                    return;
                }
                Stream stream = conn.getStreamManager().getOrCreateStream(streamFrame.getStreamId());
                if (stream == null) {
                    log.warn("Stream limit exceeded, dropping frame for stream {}", streamFrame.getStreamId());
                    return;
                }
                try {
                    stream.onDataReceived(streamFrame.getOffset(), streamFrame.getData(), streamFrame.isFin());
                } catch (fudp.stream.FlowControlViolationException e) {
                    // Too much data buffered behind a gap: this stream's message can't
                    // complete. Drop only this stream (freeing its buffer; later frames
                    // for it are dropped on arrival) and keep the connection, which
                    // carries every other request and service to this peer.
                    log.warn("[Protocol] Dropping stream {} on connection {} from peer {}: {}",
                            streamFrame.getStreamId(), conn.getConnectionId(), conn.getPeerId(), e.getMessage());
                    stopReceiving(conn, streamFrame.getStreamId(), StopSendingFrame.ERROR_TOO_LARGE);
                }
            }

            case ACK -> {
                AckFrame ackFrame = (AckFrame) frame;
                conn.onAckReceived(ackFrame.getLargestAcknowledged(), ackFrame.getAckDelay(),
                        ackFrame.getAcknowledgedIntervals());
                if (conn.getState() == ConnectionState.ESTABLISHING) {
                    conn.setState(ConnectionState.ESTABLISHED);
                }
            }

            case CONNECTION_CLOSE -> {
                ConnectionCloseFrame closeFrame = (ConnectionCloseFrame) frame;
                log.info("Received CONNECTION_CLOSE from peer {} on connection {} (error={}, reason={})",
                        conn.getPeerId(), conn.getConnectionId(), closeFrame.getErrorCode(), closeFrame.getReasonPhrase());
                closedByPeer(conn);
            }

            case MAX_DATA -> {
                MaxDataFrame maxData = (MaxDataFrame) frame;
                conn.getStreamManager().updateMaxData(maxData.getMaxData());
            }

            case MAX_STREAM_DATA -> {
                MaxStreamDataFrame maxStreamData = (MaxStreamDataFrame) frame;
                Stream stream = conn.getStream(maxStreamData.getStreamId());
                if (stream != null) {
                    stream.updateMaxSendData(maxStreamData.getMaxStreamData());
                }
            }

            case MAX_STREAMS -> {
                MaxStreamsFrame maxStreams = (MaxStreamsFrame) frame;
                conn.getStreamManager().setMaxLocalStreams(maxStreams.getMaxStreams());
            }

            case DATAGRAM -> {
                // Delivered to the application by the packet listener
                // (FudpNode.onPacketReceived); no transport state to update.
                datagramsReceived.incrementAndGet();
            }

            case STOP_SENDING -> onStopSending(conn, (StopSendingFrame) frame);

            default -> {
                // Ignore unknown frames
            }
        }
    }

    // ===== STOP_SENDING (FUDP2) =====

    /** At most one STOP_SENDING packet per connection per this interval. */
    static final long STOP_SENDING_MIN_INTERVAL_MS = 1_000;
    /** STOP_SENDING frames per packet (each is at most 17 bytes). */
    private static final int MAX_STOP_SENDING_PER_PACKET = 32;

    private final AtomicLong stopSendingSent = new AtomicLong();
    private final AtomicLong stopSendingReceived = new AtomicLong();

    /**
     * Drop an incoming stream that cannot complete here (stalled, or too much to
     * hold): retire it, so its buffers are freed and later frames for it are
     * dropped, and ask the sender to stop sending it. Only for streams dropped
     * UNFINISHED — never for one that completed.
     */
    public void stopReceiving(PeerConnection conn, long streamId, long errorCode) {
        if (conn == null) return;
        conn.getStreamManager().retireStream(streamId);
        conn.markRecvStopped(streamId, errorCode);
        sendStopSending(conn, streamId);
    }

    /**
     * Send STOP_SENDING for a stream this node dropped unfinished, unless one went to
     * this connection less than {@link #STOP_SENDING_MIN_INTERVAL_MS} ago (the stream
     * stays queued; the next late packet for any stopped stream sends it).
     *
     * <p>The frames go alone in their own packet, with no ACK: a peer too old to know
     * the frame type drops the whole packet, and then loses nothing else. The rate
     * limit also keeps such a peer far from its decrypt-failure threshold (FUDP4 §7),
     * which counts unreadable packets only when several arrive in a row.
     */
    void sendStopSending(PeerConnection conn, long streamId) {
        if (!running || conn.getState() == ConnectionState.CLOSED || conn.getState() == ConnectionState.CLOSING) {
            return;
        }
        List<Long> ids = conn.queueStopSending(streamId, System.currentTimeMillis(),
                STOP_SENDING_MIN_INTERVAL_MS, MAX_STOP_SENDING_PER_PACKET);
        if (ids.isEmpty()) return;
        List<Frame> frames = new ArrayList<>(ids.size());
        for (long id : ids) {
            frames.add(new StopSendingFrame(id, conn.recvStoppedErrorCode(id)));
        }
        try {
            // bufferWaitMs = 0: never block the receive thread; a dropped one is
            // replaced when the next late packet arrives.
            if (sendPacket(conn, frames, 0, 0)) {
                stopSendingSent.addAndGet(frames.size());
                log.info("[Protocol] Sent STOP_SENDING for stream(s) {} to {} (conn={})",
                        ids, conn.getPeerId(), conn.getConnectionId());
            }
        } catch (IOException | RuntimeException e) {
            log.warn("[Protocol] STOP_SENDING to {} failed: {}", conn.getPeerId(), e.getMessage());
        }
    }

    /**
     * The peer dropped one of our outbound streams unfinished: stop sending it, as if
     * we had given up on it ourselves (send loops check isSendAbandoned), and drop its
     * in-flight packets so they are not retransmitted.
     */
    private void onStopSending(PeerConnection conn, StopSendingFrame frame) {
        stopSendingReceived.incrementAndGet();
        long streamId = frame.getStreamId();
        // Only streams we opened carry our data; anything else is stale or bogus.
        if (!conn.getStreamManager().isLocallyInitiated(streamId)) return;
        if (!conn.markSendAbandoned(streamId)) return; // already stopped
        int dropped = conn.abandonPacketsForStream(streamId);
        log.warn("[Protocol] Peer {} stopped reading stream {} (error {}): stopped sending it, dropped {} in-flight packet(s)",
                conn.getPeerId(), streamId, frame.getErrorCode(), dropped);
        for (PacketListener listener : packetListeners) {
            try {
                listener.onStreamStopSendingReceived(conn, streamId, frame.getErrorCode());
            } catch (RuntimeException e) {
                log.warn("[Protocol] onStreamStopSendingReceived failed for stream {}: {}", streamId, e.getMessage());
            }
        }
    }

    /** STOP_SENDING frames handed to the socket. */
    public long getStopSendingSent() {
        return stopSendingSent.get();
    }

    /** STOP_SENDING frames received. */
    public long getStopSendingReceived() {
        return stopSendingReceived.get();
    }

    /**
     * Send ACK for a connection.
     */
    private void sendAck(PeerConnection conn) throws IOException {
        AckFrame ackFrame = conn.getAckManager().generateAckFrame(maxFrameBytes);
        if (ackFrame != null) {
            sendPacket(conn, List.of(ackFrame));
        }
    }

    /**
     * ACK timer task.
     */
    private void ackTimerTask() {
        for (PeerConnection conn : connectionManager.getAllConnections()) {
            if (conn.getAckManager().hasPendingAcks()) {
                try {
                    sendAck(conn);
                } catch (IOException | RuntimeException e) {
                    log.warn("[Protocol] Failed to send ACK on connection {}: {}",
                            conn.getConnectionId(), e.getMessage());
                }
            }
        }
    }

    /** True if the packet carries a STREAM frame of a stream whose sending was abandoned. */
    private static boolean carriesAbandonedStream(PeerConnection conn, SentPacket packet) {
        for (Frame f : packet.frames) {
            if (f instanceof StreamFrame s && conn.isSendAbandoned(s.getStreamId())) return true;
        }
        return false;
    }

    /**
     * Retransmission task.
     */
    private void retransmitTask() {
        for (PeerConnection conn : connectionManager.getAllConnections()) {
            try {
                retransmitLost(conn);
            } catch (RuntimeException e) {
                // Thrown out of a scheduled task, it would end the task for good, and
                // with it loss recovery for every connection of the node.
                log.error("[Protocol] Retransmission failed on connection {}", conn.getConnectionId(), e);
            }
        }
    }

    private void retransmitLost(PeerConnection conn) {
        PeerConnection.LossDetection detection = conn.detectLostPackets();
        List<SentPacket> lost = detection.packets();
        if (lost.isEmpty()) return;

        // Rate-limit retransmission to avoid overwhelming the receiver.
        // Also budget retransmitted BYTES to the pacer rate for this cycle:
        // 50 back-to-back retransmits (~70KB) is exactly the kind of
        // line-rate burst that shallow bottleneck buffers clip, turning one
        // loss into a self-sustaining loss storm.
        int maxRetransmitPerCycle = 50;
        // A stream rate cap (set during a call) is honoured exactly; the 8KB
        // floor would otherwise let retransmits alone exceed a low cap.
        long byteBudget = conn.getStreamRateCapBps() > 0
                ? Math.max(1, conn.pacingBudgetBytes(50))
                : Math.max(8 * 1024, conn.pacingBudgetBytes(50));
        long retransmittedBytes = 0;
        int retransmitted = 0;
        int abandoned = 0;
        StreamFrame abandonedSample = null;
        List<Long> newlyAbandonedStreams = new ArrayList<>();

        for (SentPacket packet : lost) {
            if (packet.getRetransmitCount() >= maxRetransmitsBeforeAbandon) {
                // Abandon the undeliverable packet but keep the connection alive.
                // Its stream can now never complete at the peer: mark the stream
                // BEFORE removing the packet, so nobody sees it with no packets
                // in flight and not yet marked (see FudpNode outgoing cleanup).
                for (Frame f : packet.frames) {
                    if (f instanceof StreamFrame s && conn.markSendAbandoned(s.getStreamId())) {
                        newlyAbandonedStreams.add(s.getStreamId());
                    }
                }
                conn.removeSentPacket(packet.packetNumber);
                abandoned++;
                if (abandonedSample == null) {
                    for (Frame f : packet.frames) {
                        if (f instanceof StreamFrame s) {
                            abandonedSample = s;
                            break;
                        }
                    }
                }
                continue;
            }

            // A packet of a stream already given up on (earlier in this pass, or
            // sent just before its send loop saw the mark) is dropped, not resent.
            if (carriesAbandonedStream(conn, packet)) {
                conn.removeSentPacket(packet.packetNumber);
                continue;
            }

            // Rate limit: leave remaining packets for the next cycle
            if (retransmitted >= maxRetransmitPerCycle || retransmittedBytes >= byteBudget) {
                break;
            }

            // Retransmit frames
            List<Frame> framesToRetransmit = new ArrayList<>();
            for (Frame frame : packet.frames) {
                if (frame.shouldRetransmit()) {
                    framesToRetransmit.add(frame);
                }
            }

            if (!framesToRetransmit.isEmpty()) {
                // Remove old entry to free bytesInFlight (prevents deadlock where
                // unACK'd packets inflate bytesInFlight permanently).
                SentPacket removed = conn.removeSentPacket(packet.packetNumber);
                if (removed == null) {
                    // Already ACK'd — no need to retransmit
                    continue;
                }

                // Retransmits ALWAYS proceed regardless of congestion window.
                // Per QUIC RFC 9002: retransmissions are loss recovery, not new data,
                // and must not be blocked by congestion control. The rate limiter
                // (maxRetransmitPerCycle) already prevents flooding.
                int inheritedRetransmitCount = removed.getRetransmitCount() + 1;
                try {
                    sendPacket(conn, framesToRetransmit, inheritedRetransmitCount);
                    conn.recordRetransmit();
                    retransmitted++;
                    retransmittedBytes += removed.size;
                } catch (IOException e) {
                    log.warn("[Protocol] Failed to retransmit packet {} on connection {}: {}",
                            packet.packetNumber, conn.getConnectionId(), e.getMessage());
                }
            }
        }

        if (abandoned > 0) {
            // An abandoned STREAM frame leaves the receiver with a permanent gap:
            // its stream can never complete and the peer's request/response on it
            // is silently lost. Loud so a stalled transfer is diagnosable.
            if (abandonedSample != null) {
                log.warn("[Protocol] Abandoned {} packet(s) after {} failed retransmits (conn={}, peer={}; "
                        + "e.g. stream {} offset {} len {} fin={}) — receiver has a permanent gap, "
                        + "that stream's transfer cannot complete",
                        abandoned, maxRetransmitsBeforeAbandon, conn.getConnectionId(), conn.getPeerId(),
                        abandonedSample.getStreamId(), abandonedSample.getOffset(),
                        abandonedSample.getData().length, abandonedSample.isFin());
            } else {
                log.warn("[Protocol] Abandoned {} non-stream packet(s) after {} failed retransmits (conn={}, peer={})",
                        abandoned, maxRetransmitsBeforeAbandon, conn.getConnectionId(), conn.getPeerId());
            }
        }

        // The rest of an abandoned stream is useless to the peer: stop sending it
        // (send loops check isSendAbandoned), drop its other in-flight packets so
        // they are not retransmitted, and let the node tell the requester.
        for (long streamId : newlyAbandonedStreams) {
            int dropped = conn.abandonPacketsForStream(streamId);
            log.warn("[Protocol] Stream {} to {} abandoned: stopped sending it, dropped {} in-flight packet(s)", streamId, conn.getPeerId(), dropped);
            for (PacketListener listener : packetListeners) {
                try {
                    listener.onStreamSendAbandoned(conn, streamId);
                } catch (RuntimeException e) {
                    log.warn("[Protocol] onStreamSendAbandoned failed for stream {}: {}", streamId, e.getMessage());
                }
            }
        }

        // Congestion signal ONLY for gap-detected loss (a later packet was
        // ACKed past a missing one — real drop evidence). Timeout-detected
        // loss retransmits WITHOUT shrinking the window, per QUIC RFC 9002
        // PTO semantics: on jittery paths an RTT spike expires the whole
        // flight spuriously, and shrinking on those pinned the window at
        // its floor (~35KB/s) while the path could carry 1MB/s.
        if (retransmitted > 0 && detection.gapLoss()) {
            conn.trySignalLoss();
        }
    }

    // How many times a lost packet is retransmitted before it is abandoned
    // (removed from the retransmit queue, leaving the receiver's stream with
    // a permanent, unrecoverable gap). With per-packet exponential backoff on
    // the timeout threshold, 60 attempts span minutes — abandonment is a last
    // resort for genuinely dead flows; application-level idle timers give up
    // long before it.
    private static final int DEFAULT_MAX_RETRANSMITS_BEFORE_ABANDON = 60;
    private volatile int maxRetransmitsBeforeAbandon = DEFAULT_MAX_RETRANSMITS_BEFORE_ABANDON;

    /** Retransmissions of a lost packet before it is abandoned (default 60). */
    public void setMaxRetransmitsBeforeAbandon(int max) {
        this.maxRetransmitsBeforeAbandon = Math.max(1, max);
    }

    /**
     * Get connection for a stream.
     */
    private PeerConnection getConnectionForStream(Stream stream) {
        return stream.getConnection();
    }

    /**
     * Add packet listener.
     */
    public void addPacketListener(PacketListener listener) {
        packetListeners.add(listener);
    }

    /**
     * Remove packet listener.
     */
    public void removePacketListener(PacketListener listener) {
        packetListeners.remove(listener);
    }

    // Getters
    public String getLocalFid() {
        return cryptoManager.getLocalFid();
    }

    public byte[] getLocalPublicKey() {
        return cryptoManager.getLocalPublicKey();
    }

    public ConnectionManager getConnectionManager() {
        return connectionManager;
    }

    public ReplayProtection getReplayProtection() {
        return replayProtection;
    }

    /** Per-source decrypt-failure rate limiter (for monitoring/tests). */
    public DecryptRateLimiter getDecryptRateLimiter() {
        return decryptRateLimiter;
    }

    /** Number of packets dropped at the rate-limit guard (for monitoring/tests). */
    public long getDecryptDropCount() {
        return decryptDropCount.get();
    }

    /** Number of decrypt failures (for monitoring/tests). */
    public long getDecryptFailCount() {
        return decryptFailCount.get();
    }

    /** Number of packets rejected for unsupported wire version (for monitoring/tests). */
    public long getUnsupportedVersionCount() {
        return unsupportedVersionCount.get();
    }

    /**
     * Packet listener interface.
     */
    public interface PacketListener {
        void onPacketReceived(PeerConnection connection, Packet packet);

        /**
         * A packet of this outbound stream went unacknowledged through the maximum
         * retransmissions, so the peer can never complete the stream; sending it has
         * stopped. Called on the retransmit thread: do not block.
         */
        default void onStreamSendAbandoned(PeerConnection connection, long streamId) {}

        /**
         * The peer dropped this outbound stream before receiving all of it and asked
         * us to stop (STOP_SENDING); sending it has stopped. Called on the receive
         * thread: do not block.
         */
        default void onStreamStopSendingReceived(PeerConnection connection, long streamId, long errorCode) {}

        /**
         * The peer closed the connection; it is already removed. Called on the
         * receive thread: do not block.
         */
        default void onConnectionClosed(PeerConnection connection) {}

        /**
         * The peer started over on this connection (restart, or a rebuilt connection):
         * its stream IDs begin again, so anything kept per stream is void. Called on
         * the receive thread: do not block.
         */
        default void onConnectionReset(PeerConnection connection) {}
    }

    /**
     * Get the DDoS configuration.
     */
    public DDoSConfig getDdosConfig() {
        return ddosConfig;
    }

    /**
     * Get the IP verifier (for monitoring/stats).
     */
    public IpVerifier getIpVerifier() {
        return ipVerifier;
    }

    /**
     * Get the challenge handler (for monitoring/stats).
     */
    public ChallengeHandler getChallengeHandler() {
        return challengeHandler;
    }

    /**
     * Check if DDoS defense is enabled.
     */
    public boolean isDDoSDefenseEnabled() {
        return ddosConfig != null && ddosConfig.isEnabled();
    }

    /**
     * Manually add an IP to the verified whitelist.
     * Useful for trusted peers or local connections.
     */
    public void addVerifiedIp(String ip) {
        if (ipVerifier != null) {
            ipVerifier.addVerified(ip);
        }
    }

    /**
     * Check if an IP is verified.
     */
    public boolean isIpVerified(String ip) {
        return ipVerifier == null || ipVerifier.isVerified(ip);
    }

    /**
     * Send HELLO control packet to ask peer for its public key.
     * 
     * When we actively initiate a connection, we pre-whitelist the target IP
     * so that any response (including PUBLIC_KEY) from the peer will be allowed through
     * our IpVerifier without being challenged.
     */
    public CompletableFuture<byte[]> sendHelloForPublicKey(SocketAddress to, long timeoutMs) throws IOException {
        Objects.requireNonNull(to, "target address");
        
        // Pre-whitelist the target IP since we're actively initiating this connection.
        // This ensures the peer's responses (e.g., PUBLIC_KEY) won't be challenged.
        if (to instanceof InetSocketAddress inet) {
            String targetIp = InetSocketAddressUtil.resolveHostAddress(inet);
            if (targetIp == null) {
                throw new UnknownHostException("Cannot resolve FUDP target "
                        + inet.getHostString() + ":" + inet.getPort());
            }
            addVerifiedIp(targetIp);
        }
        
        CompletableFuture<byte[]> future = new CompletableFuture<>();
        String key = to.toString();
        pendingPublicKeyRequests.computeIfAbsent(key, k -> new CopyOnWriteArrayList<>()).add(future);

        Packet packet = new Packet(0, 0);
        packet.getHeader().setPacketType(PacketHeader.PACKET_TYPE_CONTROL);
        packet.setEncryptedPayload(new byte[]{CONTROL_HELLO});

        byte[] data = packet.toBytes();
        ByteBuffer buffer = ByteBuffer.wrap(data);
        sendRaw(buffer, to);

        scheduler.schedule(() -> {
            CopyOnWriteArrayList<CompletableFuture<byte[]>> list = pendingPublicKeyRequests.get(key);
            if (list != null) {
                list.remove(future);
                if (list.isEmpty()) {
                    pendingPublicKeyRequests.remove(key);
                }
            }
            if (!future.isDone()) {
                future.completeExceptionally(new TimeoutException("Timeout waiting PUBLIC_KEY from " + key));
            }
        }, timeoutMs, TimeUnit.MILLISECONDS);

        return future;
    }
}
