package fudp;

import fudp.DatagramTestSupport.NodeBundle;
import fudp.connection.PeerConnection;
import fudp.message.AppMessage;
import fudp.message.NotifyAckMessage;
import fudp.message.RequestMessage;
import fudp.message.ResponseMessage;
import fudp.node.FudpNode;
import fudp.node.NodeEventListener;
import fudp.packet.frames.StreamFrame;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/** One peer must not be able to answer, read, block or stall what belongs to another. */
class PeerIsolationTest {

    private final List<NodeBundle> nodes = new ArrayList<>();

    private NodeBundle start(int port, NodeEventListener listener) throws Exception {
        NodeBundle n = DatagramTestSupport.createNode(port);
        n.node().setEventListener(listener);
        n.node().start();
        nodes.add(n);
        return n;
    }

    @AfterEach
    void tearDown() {
        nodes.forEach(n -> n.node().stop());
    }

    /** Remembers requests and answers none. */
    private static NodeEventListener silent(Map<String, Long> requests) {
        return new NodeEventListener() {
            @Override
            public void onRequestReceived(String peerId, long connectionId, long requestId, String sid, byte[] data) {
                requests.put(peerId, requestId);
            }
        };
    }

    private static void until(Callable<Boolean> condition) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (!condition.call()) {
            assertTrue(System.currentTimeMillis() < deadline, "timed out");
            Thread.sleep(10);
        }
    }

    /** Send any message, with any ID, over the existing or a new connection. */
    private static void inject(NodeBundle from, NodeBundle to, AppMessage message) throws Exception {
        var send = FudpNode.class.getDeclaredMethod("sendMessageToPeer", String.class, AppMessage.class);
        send.setAccessible(true);
        send.invoke(from.node(), to.fid(), message);
    }

    @Test
    void onlyThePeerAskedCanAnswer() throws Exception {
        Map<String, Long> atB = new ConcurrentHashMap<>();
        NodeBundle a = start(24111, new NodeEventListener() {});
        NodeBundle b = start(24112, silent(atB));
        NodeBundle m = start(24113, new NodeEventListener() {});
        DatagramTestSupport.introduce(a, b, 24112);
        DatagramTestSupport.introduce(m, a, 24111);

        var answer = a.node().request(b.fid(), "x", new byte[1]);
        until(() -> atB.containsKey(a.fid()));
        long id = atB.get(a.fid());

        ResponseMessage forged = new ResponseMessage(id, 0, "forged".getBytes());
        inject(m, a, forged);
        Thread.sleep(500);
        assertFalse(answer.isDone());

        b.node().respond(a.fid(), id, 0, "real".getBytes());
        assertEquals("real", new String(answer.get(5, TimeUnit.SECONDS).getData()));
    }

    @Test
    void responseGoesToThePeerNamedWhenRequestIdsCollide() throws Exception {
        Map<String, Long> atS = new ConcurrentHashMap<>();
        NodeBundle s = start(24121, silent(atS));
        NodeBundle a = start(24122, new NodeEventListener() {});
        NodeBundle m = start(24123, new NodeEventListener() {});
        DatagramTestSupport.introduce(a, s, 24121);
        DatagramTestSupport.introduce(m, s, 24121);

        var answer = a.node().request(s.fid(), "x", new byte[1]);
        until(() -> atS.containsKey(a.fid()));
        long id = atS.get(a.fid());
        RequestMessage same = new RequestMessage();
        same.setSid("x");
        same.setData(new byte[1]);
        same.setMessageId(id);
        inject(m, s, same);
        until(() -> atS.containsKey(m.fid()));

        s.node().respond(a.fid(), id, 0, "for A".getBytes());
        assertEquals("for A", new String(answer.get(5, TimeUnit.SECONDS).getData()));
    }

    @Test
    void anotherNodesKeyIsNotAcceptedForAFid() throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        NodeBundle attacker = start(24131, new NodeEventListener() {
            @Override
            public void onRequestReceived(String peerId, long connectionId, long requestId, String sid, byte[] data) {
                seen.add(new String(data));
            }
        });
        NodeBundle a = start(24132, new NodeEventListener() {});
        NodeBundle victim = DatagramTestSupport.createNode(24133); // never started

        a.node().addPeer(victim.fid(), null, "127.0.0.1", 24131);
        assertThrows(Exception.class,
                () -> a.node().request(victim.fid(), "x", "secret".getBytes()).get(5, TimeUnit.SECONDS));
        // ... nor if an earlier version already saved it
        a.node().addPeer(victim.fid(), attacker.pubKey(), "127.0.0.1", 24131);
        assertThrows(Exception.class,
                () -> a.node().request(victim.fid(), "x", "secret".getBytes()).get(5, TimeUnit.SECONDS));
        assertTrue(seen.isEmpty());

        // The right FID is still discovered at that address
        a.node().addPeer(attacker.fid(), null, "127.0.0.1", 24131);
        a.node().request(attacker.fid(), "x", "hello".getBytes());
        until(() -> seen.contains("hello"));
    }

    @Test
    void junkFromAnAddressDoesNotBlockAKnownPeerThere() throws Exception {
        NodeBundle s = DatagramTestSupport.createNode(24141);
        s.node().setEventListener(DatagramTestSupport.respondingListener(s.node(), null));
        s.node().start();
        nodes.add(s);
        NodeBundle c = start(24142, new NodeEventListener() {});
        DatagramTestSupport.introduce(c, s, 24141);
        c.node().request(s.fid(), "x", new byte[8]).get(10, TimeUnit.SECONDS);

        // Well formed, from a valid key nobody knows, but it does not authenticate
        var stranger = new fudp.crypto.CryptoManager(fudp.util.ByteUtils.randomBytes(32));
        fudp.packet.Packet packet = new fudp.packet.Packet(77, 1);
        packet.setEncryptedPayload(stranger.encryptAsyTwoWay(new byte[20], s.pubKey(), new byte[21]).toBundle());
        byte[] junk = packet.toBytes();
        ScheduledExecutorService flood = Executors.newSingleThreadScheduledExecutor();
        try (DatagramSocket socket = new DatagramSocket()) {
            flood.scheduleAtFixedRate(() -> {
                try {
                    socket.send(new DatagramPacket(junk, junk.length,
                            new InetSocketAddress(InetAddress.getLoopbackAddress(), 24141)));
                } catch (IOException ignored) {
                    // closing
                }
            }, 0, 5, TimeUnit.MILLISECONDS);
            Thread.sleep(300);
            long start = System.nanoTime();
            for (int i = 0; i < 20; i++) {
                assertTrue(c.node().request(s.fid(), "x", new byte[8]).get(5, TimeUnit.SECONDS).isSuccess());
            }
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertTrue(ms < 3000, "20 requests took " + ms + " ms");
            assertTrue(s.node().getProtocol().getDecryptDropCount() > 0, "the junk itself is still limited");
        } finally {
            flood.shutdownNow();
        }
    }

    @Test
    void closeByThePeerFailsWhatWaitsForIt() throws Exception {
        Map<String, Long> atS = new ConcurrentHashMap<>();
        NodeBundle s = start(24151, silent(atS));
        CountDownLatch disconnected = new CountDownLatch(1);
        NodeBundle c = start(24152, new NodeEventListener() {
            @Override
            public void onPeerDisconnected(String peerId, long connectionId) {
                disconnected.countDown();
            }
        });
        DatagramTestSupport.introduce(c, s, 24151);
        var answer = c.node().request(s.fid(), "x", new byte[1]);
        until(() -> atS.containsKey(c.fid()));

        PeerConnection conn = s.node().getProtocol().getConnectionManager().getAnyConnection(c.fid());
        s.node().getProtocol().close(conn.getConnectionId(), 0, "bye");
        ExecutionException e = assertThrows(ExecutionException.class, () -> answer.get(3, TimeUnit.SECONDS));
        assertTrue(e.getCause().getMessage().contains("closed by peer"), e.toString());
        assertTrue(disconnected.await(1, TimeUnit.SECONDS));
    }

    @Test
    void inputShorterThanAnnouncedFailsBothEnds() throws Exception {
        AtomicReference<Throwable> atServer = new AtomicReference<>();
        AtomicReference<FudpNode> server = new AtomicReference<>();
        NodeBundle s = start(24161, new NodeEventListener() {
            @Override
            public void onRequestReceived(String peerId, long connectionId, long requestId, String sid, byte[] data) {
                CompletableFuture.runAsync(() -> {
                    try {
                        server.get().respondWithStream(peerId, connectionId, requestId, 0, new byte[4],
                                new ByteArrayInputStream(new byte[5000]), 50_000);
                    } catch (IOException e) {
                        atServer.set(e);
                    }
                });
            }
        });
        server.set(s.node());
        NodeBundle c = start(24162, new NodeEventListener() {});
        DatagramTestSupport.introduce(c, s, 24161);

        assertThrows(ExecutionException.class,
                () -> c.node().request(s.fid(), "x", new byte[1]).get(5, TimeUnit.SECONDS));
        until(() -> atServer.get() != null);
        assertInstanceOf(EOFException.class, atServer.get());

        assertThrows(EOFException.class, () -> c.node().requestWithStream(s.fid(), "x", new byte[4],
                new ByteArrayInputStream(new byte[5000]), 50_000));
    }

    @Test
    void notifyAckFromAnotherPeerDoesNotCount() throws Exception {
        NodeBundle a = start(24171, new NodeEventListener() {});
        NodeBundle m = start(24173, new NodeEventListener() {});
        NodeBundle b = DatagramTestSupport.createNode(24172); // never started: no real ACK
        DatagramTestSupport.introduce(a, b, 24172);
        DatagramTestSupport.introduce(m, a, 24171);
        long id = a.node().sendNotifyWithAck(b.fid(), new byte[1]);
        var pending = FudpNode.class.getDeclaredField("pendingNotifies");
        pending.setAccessible(true);
        Map<?, ?> map = (Map<?, ?>) pending.get(a.node());
        assertTrue(map.containsKey(id));
        inject(m, a, new NotifyAckMessage(id));
        Thread.sleep(500);
        assertTrue(map.containsKey(id));
    }

    @Test
    void restartResetReleasesTheCongestionWindow() {
        PeerConnection conn = new PeerConnection("F", new InetSocketAddress("127.0.0.1", 1), 1L);
        for (int i = 0; i < 20; i++) {
            conn.recordSentPacket(i, List.of(new StreamFrame(0, 0, new byte[10], false)), 1350, true);
            conn.getCongestionControl().onSend(1350);
        }
        assertTrue(conn.getCongestionControl().getBytesInFlight() > 0);
        conn.resetForPeerRestart();
        assertEquals(0, conn.getCongestionControl().getBytesInFlight());
    }

    @Test
    void removingAConnectionKeepsAnAddressItNoLongerOwns() {
        var manager = new fudp.connection.ConnectionManager();
        var address = new InetSocketAddress("127.0.0.1", 9);
        PeerConnection old = manager.getOrCreate("A", address);
        PeerConnection current = manager.getOrCreate("B", address);
        manager.removeConnection(old.getConnectionId());
        assertSame(current, manager.getByAddress(address));
    }
}
