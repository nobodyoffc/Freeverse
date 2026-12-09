package fudp;

import fudp.message.MessageType;
import fudp.message.ResponseMessage;
import fudp.node.FudpNode;
import fudp.node.MessageFrameAssembler;
import fudp.node.NodeConfig;
import fudp.node.NodeEventListener;
import fudp.util.ByteUtils;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static fudp.DatagramTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * When the transport gives up on a packet (maximum retransmissions), the sender
 * stops sending that stream and the requester learns at once:
 * <ul>
 *   <li>an abandoned RESPONSE makes the responder stop and send an ERROR keyed to the
 *       request, which fails the request and frees the partial response at the client;</li>
 *   <li>an abandoned REQUEST upload fails at the requester itself.</li>
 * </ul>
 * The connection keeps working afterwards in both cases.
 */
public class SendAbandonTest {

    private static final int BIG = 1000;   // data packets are ~1400 B; ACKs and ERRORs are small
    private static final int PAYLOAD = 2 * 1024 * 1024;

    /** Forwards everything, except: once armed, full-size packets in one direction after the first N are dropped. */
    static final class BlackholeProxy implements Runnable {
        final DatagramSocket socket;
        final InetSocketAddress serverAddr;
        volatile SocketAddress clientAddr;
        final boolean dropToClient;
        final int passFirst;
        volatile boolean armed = true;
        final AtomicInteger bigSeen = new AtomicInteger();
        final AtomicInteger bigDropped = new AtomicInteger();
        /** Drop this many more full-size packets in the dropping direction, even when disarmed. */
        final AtomicInteger dropNextBig = new AtomicInteger();
        private volatile boolean running = true;

        BlackholeProxy(int listenPort, int serverPort, boolean dropToClient, int passFirst) throws Exception {
            socket = new DatagramSocket(listenPort);
            socket.setReceiveBufferSize(4 * 1024 * 1024);
            socket.setSendBufferSize(4 * 1024 * 1024);
            serverAddr = new InetSocketAddress("127.0.0.1", serverPort);
            this.dropToClient = dropToClient;
            this.passFirst = passFirst;
        }

        void start() {
            Thread t = new Thread(this, "blackhole-proxy");
            t.setDaemon(true);
            t.start();
        }

        @Override
        public void run() {
            byte[] buf = new byte[65535];
            while (running) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    socket.receive(p);
                    boolean fromServer = p.getSocketAddress().equals(serverAddr);
                    SocketAddress to;
                    if (fromServer) {
                        to = clientAddr;
                        if (to == null) continue;
                    } else {
                        clientAddr = p.getSocketAddress();
                        to = serverAddr;
                    }
                    if (fromServer == dropToClient && p.getLength() > BIG) {
                        int n = bigSeen.incrementAndGet();
                        if ((armed && n > passFirst) || dropNextBig.getAndUpdate(k -> Math.max(0, k - 1)) > 0) {
                            bigDropped.incrementAndGet();
                            continue;
                        }
                    }
                    socket.send(new DatagramPacket(p.getData(), p.getLength(), to));
                } catch (Exception e) {
                    if (running) e.printStackTrace();
                }
            }
        }

        void stop() {
            running = false;
            socket.close();
        }
    }

    private static NodeConfig giveUpFast() {
        return new NodeConfig().setMaxRetransmitsBeforeAbandon(3);
    }

    @SuppressWarnings("unchecked")
    private static Map<Long, Map<Long, MessageFrameAssembler>> assemblers(FudpNode node) throws Exception {
        Field f = FudpNode.class.getDeclaredField("streamAssemblers");
        f.setAccessible(true);
        return (Map<Long, Map<Long, MessageFrameAssembler>>) f.get(node);
    }

    @Test
    public void abandonedResponseStopsTheResponderAndFailsTheRequestAtOnce() throws Exception {
        int serverPort = 19741, clientPort = 19742, proxyPort = 19743;
        NodeBundle server = createNode(serverPort, giveUpFast());
        NodeBundle client = createNode(clientPort);
        BlackholeProxy proxy = new BlackholeProxy(proxyPort, serverPort, true, 20);

        AtomicReference<Throwable> respondFailure = new AtomicReference<>();
        CompletableFuture<Void> respondDone = new CompletableFuture<>();
        NodeEventListener small = respondingListener(server.node(), null);
        server.node().setEventListener(new NodeEventListener() {
            @Override
            public void onRequestReceived(String peerId, long connectionId, long requestId,
                                          String serviceName, byte[] data) {
                if (!"big".equals(serviceName)) {
                    small.onRequestReceived(peerId, connectionId, requestId, serviceName, data);
                    return;
                }
                new Thread(() -> {
                    try {
                        server.node().respond(peerId, connectionId, requestId,
                                ResponseMessage.STATUS_SUCCESS, new byte[PAYLOAD]);
                    } catch (Throwable t) {
                        respondFailure.set(t);
                    } finally {
                        respondDone.complete(null);
                    }
                }, "big-responder").start();
            }
        });
        try {
            server.node().start();
            client.node().start();
            proxy.start();
            introduce(client, server, proxyPort);

            long t0 = System.currentTimeMillis();
            CompletableFuture<ResponseMessage> big = client.node().request(server.fid(), "big", new byte[8]);
            ExecutionException ex = assertThrows(ExecutionException.class, () -> big.get(25, TimeUnit.SECONDS),
                    "the request must fail, not hang");
            long elapsed = System.currentTimeMillis() - t0;
            String msg = String.valueOf(ex.getCause().getMessage());
            assertTrue(msg.contains(String.valueOf(FudpNode.ERROR_CODE_RESPONSE_ABANDONED)),
                    "failed by the responder's ERROR, not by a timeout: " + ex.getCause());
            System.out.printf("[SendAbandonTest] response abandoned -> request failed after %d ms: %s%n", elapsed, msg);

            // The responder stopped sending: its send loop ended with "abandoned"
            // (or had already handed everything to the network) ...
            respondDone.get(10, TimeUnit.SECONDS);
            Throwable rf = respondFailure.get();
            if (rf != null) {
                assertInstanceOf(IOException.class, rf);
                assertTrue(rf.getMessage().contains("abandoned"), rf.getMessage());
            }
            // ... and nothing more of that stream goes out (no new data, no retransmissions).
            Thread.sleep(1000);
            int before = proxy.bigSeen.get();
            Thread.sleep(3000);
            int after = proxy.bigSeen.get();
            assertTrue(after - before <= 2, "responder still sending: " + (after - before) + " big packets in 3 s");
            assertTrue(proxy.bigSeen.get() < PAYLOAD / 1400,
                    "the responder stopped well before the whole payload: " + proxy.bigSeen.get() + " big packets");

            // The client freed the partial response it had buffered.
            for (Map<Long, MessageFrameAssembler> conn : assemblers(client.node()).values()) {
                for (MessageFrameAssembler a : conn.values()) {
                    assertNotEquals(MessageType.RESPONSE.getCode(), a.getHeaderType(),
                            "a partial RESPONSE is still held at the client");
                }
            }
            // ... without STOP_SENDING: the responder has stopped already, and said so.
            assertEquals(0, client.node().getProtocol().getStopSendingSent(),
                    "STOP_SENDING sent for a response the responder had abandoned itself");

            // The connection still works.
            proxy.armed = false;
            ResponseMessage ok = client.node().request(server.fid(), "hello", new byte[8]).get(15, TimeUnit.SECONDS);
            assertTrue(ok.isSuccess());
        } finally {
            proxy.stop();
            client.node().stop();
            server.node().stop();
        }
    }

    @Test
    public void abandonedRequestUploadFailsAtTheRequester() throws Exception {
        int serverPort = 19744, clientPort = 19745, proxyPort = 19746;
        NodeBundle server = createNode(serverPort);
        NodeBundle client = createNode(clientPort, giveUpFast());
        BlackholeProxy proxy = new BlackholeProxy(proxyPort, serverPort, false, 20);
        server.node().setEventListener(respondingListener(server.node(), null));
        try {
            server.node().start();
            client.node().start();
            proxy.start();
            introduce(client, server, proxyPort);

            long t0 = System.currentTimeMillis();
            CompletableFuture<Object> upload = CompletableFuture.supplyAsync(() -> {
                try {
                    return client.node().request(server.fid(), "upload", new byte[PAYLOAD]);
                } catch (IOException e) {
                    return e;
                }
            });
            Object result = upload.get(25, TimeUnit.SECONDS);
            Throwable failure;
            if (result instanceof IOException e) {
                failure = e; // the send loop saw the abandonment
            } else {
                @SuppressWarnings("unchecked")
                CompletableFuture<ResponseMessage> f = (CompletableFuture<ResponseMessage>) result;
                failure = assertThrows(ExecutionException.class, () -> f.get(10, TimeUnit.SECONDS)).getCause();
            }
            System.out.printf("[SendAbandonTest] request abandoned -> failed after %d ms: %s%n",
                    System.currentTimeMillis() - t0, failure);
            assertTrue(String.valueOf(failure.getMessage()).contains("abandoned"), String.valueOf(failure));

            Thread.sleep(1000);
            int before = proxy.bigSeen.get();
            Thread.sleep(3000);
            assertTrue(proxy.bigSeen.get() - before <= 2, "requester still sending the abandoned upload");

            proxy.armed = false;
            ResponseMessage ok = client.node().request(server.fid(), "hello", new byte[8]).get(15, TimeUnit.SECONDS);
            assertTrue(ok.isSuccess());
            assertEquals(8, ByteBuffer.wrap(ok.getData()).getInt());
        } finally {
            proxy.stop();
            client.node().stop();
            server.node().stop();
        }
    }

    /**
     * Field failure 2026-12-08: the server remembered the streams it had abandoned for
     * a phone, and kept that memory when the phone restarted and reconnected from the
     * same address. Stream numbering starts over on a peer restart, so the new
     * session's first replies reused the marked IDs and were silently dropped: the
     * first request after every app restart timed out.
     */
    @Test
    public void abandonedStreamsDoNotCarryOverToARestartedPeer() throws Exception {
        int serverPort = 19747, clientPort = 19748, proxyPort = 19749;
        NodeBundle server = createNode(serverPort, giveUpFast());
        byte[] clientKey = ByteUtils.randomBytes(32);
        NodeBundle first = createNode(clientPort, new NodeConfig(), clientKey);
        BlackholeProxy proxy = new BlackholeProxy(proxyPort, serverPort, true, 20);
        NodeEventListener small = respondingListener(server.node(), null);
        server.node().setEventListener(new NodeEventListener() {
            @Override
            public void onRequestReceived(String peerId, long connectionId, long requestId,
                                          String serviceName, byte[] data) {
                if (!"big".equals(serviceName) && !"mid".equals(serviceName)) {
                    small.onRequestReceived(peerId, connectionId, requestId, serviceName, data);
                    return;
                }
                int size = "big".equals(serviceName) ? PAYLOAD : 3000; // "mid": two full packets
                new Thread(() -> {
                    try {
                        server.node().respond(peerId, connectionId, requestId,
                                ResponseMessage.STATUS_SUCCESS, new byte[size]);
                    } catch (Throwable ignored) {
                        // abandoned: expected
                    }
                }, "big-responder").start();
            }
        });
        NodeBundle second = null;
        try {
            server.node().start();
            first.node().start();
            proxy.start();
            introduce(first, server, proxyPort);

            // The server gives up on its reply to the client's first request.
            CompletableFuture<ResponseMessage> big = first.node().request(server.fid(), "big", new byte[8]);
            assertThrows(ExecutionException.class, () -> big.get(25, TimeUnit.SECONDS));

            // The client restarts: same key, same address, fresh state.
            first.node().stop();
            proxy.armed = false;
            second = createNode(clientPort, new NodeConfig(), clientKey);
            second.node().start();
            introduce(second, server, proxyPort);

            // Its first reply reuses the abandoned stream's ID. Lose one packet of it: the
            // resend must still go out (a stale mark made the server drop it for good).
            proxy.dropNextBig.set(1);
            ResponseMessage mid = second.node().request(server.fid(), "mid", new byte[8])
                    .get(15, TimeUnit.SECONDS);
            assertTrue(mid.isSuccess());
            assertEquals(3000, mid.getData().length);
            assertEquals(0, proxy.dropNextBig.get(), "sanity: a packet of the reply was lost");
            for (int i = 0; i < 6; i++) {
                ResponseMessage r = second.node().request(server.fid(), "hello", new byte[8])
                        .get(5, TimeUnit.SECONDS);
                assertTrue(r.isSuccess(), "request " + i + " after the restart");
                Thread.sleep(100);
            }
        } finally {
            proxy.stop();
            if (second != null) second.node().stop();
            first.node().stop();
            server.node().stop();
        }
    }
}
