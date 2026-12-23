package fudp;

import fudp.DatagramTestSupport.NodeBundle;
import fudp.connection.ConnectionManager;
import fudp.connection.PeerConnection;
import fudp.crypto.CryptoManager;
import fudp.packet.Packet;
import fudp.packet.frames.AckFrame;
import fudp.packet.frames.ConnectionCloseFrame;
import fudp.packet.Frame;
import fudp.security.ReplayProtection;
import fudp.security.ReplayProtection.CheckResult;
import fudp.util.ByteUtils;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * An authentic packet can be captured and sent again by anyone, from any address,
 * at any time: it must pass the replay check before it changes anything.
 */
class ReplayedPacketTest {

    private static final int SERVER = 24101;
    private static final int CLIENT = 24102;
    private static final long OLD = 5 * 60_000L;

    private final byte[] clientKey = ByteUtils.randomBytes(32);
    private final CryptoManager clientCrypto = new CryptoManager(clientKey);
    private NodeBundle server;
    private NodeBundle client;

    @BeforeEach
    void setUp() throws Exception {
        server = DatagramTestSupport.createNode(SERVER);
        client = DatagramTestSupport.createNode(CLIENT, new fudp.node.NodeConfig(), clientKey);
        server.node().setEventListener(DatagramTestSupport.respondingListener(server.node(), null));
        server.node().start();
        client.node().start();
        DatagramTestSupport.introduce(client, server, SERVER);
        ask();
    }

    @AfterEach
    void tearDown() {
        client.node().stop();
        server.node().stop();
    }

    private void ask() throws Exception {
        assertTrue(client.node().request(server.fid(), "x", new byte[8]).get(10, TimeUnit.SECONDS).isSuccess());
    }

    private ConnectionManager serverConnections() {
        return server.node().getProtocol().getConnectionManager();
    }

    private PeerConnection serverSide() {
        return serverConnections().getAnyConnection(client.fid());
    }

    /** A packet only the client could have made. {@code timestamp} null: none in the packet. */
    private byte[] fromClient(long connId, long packetNumber, Long timestamp, Frame frame) throws Exception {
        Packet packet = new Packet(connId, packetNumber);
        packet.getHeader().setHasTimestamp(timestamp != null);
        packet.getHeader().setHasEpoch(false);
        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        if (timestamp != null) plain.write(ByteUtils.longToBytes(timestamp));
        plain.write(frame.toBytes());
        packet.setEncryptedPayload(clientCrypto.encryptAsyTwoWay(
                plain.toByteArray(), server.pubKey(), packet.getHeader().toBytes()).toBundle());
        return packet.toBytes();
    }

    private void sendFrom(DatagramSocket socket, byte[] data) throws Exception {
        socket.send(new DatagramPacket(data, data.length,
                new InetSocketAddress(InetAddress.getLoopbackAddress(), SERVER)));
        Thread.sleep(200);
    }

    private static AckFrame ack() {
        return new AckFrame(0, 0, new java.util.ArrayList<>(java.util.List.of(new AckFrame.AckRange(0, 0))));
    }

    @Test
    void oldCloseDoesNotCloseTheConnection() throws Exception {
        PeerConnection live = serverSide();
        long connId = live.getRemoteConnectionId();
        try (DatagramSocket attacker = new DatagramSocket()) {
            sendFrom(attacker, fromClient(connId, 1000, System.currentTimeMillis() - OLD,
                    new ConnectionCloseFrame(0, "")));
            assertSame(live, serverSide());

            sendFrom(attacker, fromClient(connId, 1001, null, new ConnectionCloseFrame(0, "")));
            assertSame(live, serverSide(), "a close without a timestamp has no known age");

            // The same frame, fresh: the test packets are ones the server does accept
            sendFrom(attacker, fromClient(connId, 1002, System.currentTimeMillis(),
                    new ConnectionCloseFrame(0, "")));
            assertNull(serverSide());
        }
    }

    @Test
    void replayedOrDelayedPacketDoesNotMoveTheConnection() throws Exception {
        PeerConnection live = serverSide();
        long connId = live.getRemoteConnectionId();
        var home = live.getPeerAddress();
        try (DatagramSocket elsewhere = new DatagramSocket()) {
            sendFrom(elsewhere, fromClient(connId, 1000, System.currentTimeMillis() - OLD, ack()));
            assertEquals(home, live.getPeerAddress(), "too old");

            byte[] fresh = fromClient(connId, 1000, System.currentTimeMillis(), ack());
            sendFrom(elsewhere, fresh);
            assertNotEquals(home, live.getPeerAddress(), "a new packet from a new address does move it");
            var moved = live.getPeerAddress();

            try (DatagramSocket third = new DatagramSocket()) {
                sendFrom(third, fresh);
                assertEquals(moved, live.getPeerAddress(), "seen before");
                sendFrom(third, fromClient(connId, 900, System.currentTimeMillis(), ack()));
                assertEquals(moved, live.getPeerAddress(), "older than the newest");
            }
        }
    }

    @Test
    void packetsStayUsedAfterTheirConnectionIsGone() throws Exception {
        long connId = serverSide().getRemoteConnectionId();
        byte[] captured = fromClient(connId, 1000, System.currentTimeMillis(), new fudp.packet.frames.StreamFrame(
                8000, 0, new byte[]{1}, false));
        try (DatagramSocket attacker = new DatagramSocket()) {
            sendFrom(attacker, captured);
            sendFrom(attacker, fromClient(connId, 1001, System.currentTimeMillis(), new ConnectionCloseFrame(0, "")));
            assertNull(serverSide());
            sendFrom(attacker, captured);
            assertNull(serverSide(), "a replay must not open a connection");
        }
    }

    @Test
    void bareAckWithoutTimestampChangesNothing() throws Exception {
        PeerConnection live = serverSide();
        try (DatagramSocket elsewhere = new DatagramSocket()) {
            sendFrom(elsewhere, fromClient(987654321L, 5, null, ack()));
        }
        assertEquals(1, serverConnections().getConnectionCount());
        assertSame(live, serverSide());
        ask();
    }

    /** Senders before 2026-12-23 do not stamp bare ACKs. */
    @Test
    void windowJudgesUnstampedPacketsOnlyOnceItExists() {
        ReplayProtection rp = new ReplayProtection();
        assertEquals(CheckResult.UNVERIFIED, rp.check("A", 1, 0, null, 0).result());
        assertEquals(CheckResult.OK, rp.check("A", 1, 1, System.currentTimeMillis(), 7).result());
        assertEquals(CheckResult.OK, rp.check("A", 1, 2, null, 0).result());
        assertEquals(CheckResult.DUPLICATE, rp.check("A", 1, 2, null, 0).result());
        assertEquals(CheckResult.UNVERIFIED, rp.check("B", 1, 2, null, 0).result(), "another peer, same ID");
        assertEquals(CheckResult.INVALID_TIMESTAMP, rp.check("A", 1, 3, Long.MIN_VALUE, 7).result(), "overflow");
    }

    /** The circular bitmap must agree with a plain set of the numbers seen. */
    @Test
    void windowMatchesAReferenceModel() {
        ReplayProtection rp = new ReplayProtection();
        long window = 65536;
        long now = System.currentTimeMillis();
        Random random = new Random(42);
        Set<Long> seen = new HashSet<>();
        long highest = 1_000_000;
        assertEquals(CheckResult.OK, rp.checkAndRecord(1, highest, now, 7));
        seen.add(highest);
        for (int i = 0; i < 200_000; i++) {
            long pn = switch (random.nextInt(20)) {
                case 0 -> highest + random.nextInt(70_000);
                case 1, 2, 3, 4, 5, 6 -> highest - random.nextInt(66_000);
                default -> highest + random.nextInt(4);
            };
            boolean fresh = pn > highest || (highest - pn < window && !seen.contains(pn));
            assertEquals(fresh ? CheckResult.OK : CheckResult.DUPLICATE, rp.checkAndRecord(1, pn, now, 7),
                    "step " + i + " pn=" + pn + " highest=" + highest);
            seen.add(pn);
            highest = Math.max(highest, pn);
        }
    }
}
