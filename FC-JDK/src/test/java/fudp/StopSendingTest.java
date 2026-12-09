package fudp;

import fudp.connection.PeerConnection;
import fudp.message.ResponseMessage;
import fudp.node.NodeConfig;
import fudp.node.NodeEventListener;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static fudp.DatagramTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * STOP_SENDING (FUDP2): when a receiver drops a stream before it is complete, it asks
 * the sender to stop, and the sender stops at once instead of sending the rest and
 * retransmitting it until it gives up by itself.
 *
 * <p>The receiver here drops the stream because the message is larger than it accepts
 * (a deterministic trigger); a stalled stream takes the same path. The sender's stream
 * rate is capped so the drop happens while it is still sending.
 */
public class StopSendingTest {

    private static final int BIG = 1000;               // data packets are ~1400 B; ACKs and control are small
    private static final int PAYLOAD = 4 * 1024 * 1024;
    private static final long RATE_CAP_BPS = 8_000_000; // 4 MB takes ~4 s
    private static final int FULL_PAYLOAD_PACKETS = PAYLOAD / 1400;

    /** Forwards everything, counting full-size packets each way; drop rules can be set at any time. */
    static final class Proxy implements Runnable {
        interface DropRule {
            boolean drop(boolean fromServer, int length);
        }

        final DatagramSocket socket;
        final InetSocketAddress serverAddr;
        volatile SocketAddress clientAddr;
        volatile DropRule rule = (fromServer, length) -> false;
        final AtomicInteger bigFromServer = new AtomicInteger();
        final AtomicInteger bigFromClient = new AtomicInteger();
        private volatile boolean running = true;

        Proxy(int listenPort, int serverPort) throws Exception {
            socket = new DatagramSocket(listenPort);
            socket.setReceiveBufferSize(4 * 1024 * 1024);
            socket.setSendBufferSize(4 * 1024 * 1024);
            serverAddr = new InetSocketAddress("127.0.0.1", serverPort);
        }

        void start() {
            Thread t = new Thread(this, "stop-sending-proxy");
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
                    if (p.getLength() > BIG) (fromServer ? bigFromServer : bigFromClient).incrementAndGet();
                    if (rule.drop(fromServer, p.getLength())) continue;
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

    /** Accepts no message larger than about 1.3 MB. */
    private static NodeConfig smallMessagesOnly() {
        return new NodeConfig().setMaxFileSize(256 * 1024).setMaxAssembledMessageBytes(512 * 1024);
    }

    /** Responds to "big" with {@link #PAYLOAD} bytes (reporting the outcome), to anything else like respondingListener. */
    private static NodeEventListener bigResponder(NodeBundle server, AtomicReference<Throwable> failure,
                                                  CompletableFuture<Void> done) {
        NodeEventListener small = respondingListener(server.node(), null);
        return new NodeEventListener() {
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
                        failure.set(t);
                    } finally {
                        done.complete(null);
                    }
                }, "big-responder").start();
            }
        };
    }

    private static PeerConnection connectionTo(NodeBundle from, NodeBundle to) {
        return from.node().getProtocol().getConnectionManager().getAnyConnection(to.fid());
    }

    private static void assertStillWorks(NodeBundle client, NodeBundle server) throws Exception {
        ResponseMessage ok = client.node().request(server.fid(), "hello", new byte[8]).get(15, TimeUnit.SECONDS);
        assertTrue(ok.isSuccess(), "the connection still works");
    }

    @Test
    public void responseDroppedByTheRequesterStopsTheResponder() throws Exception {
        int serverPort = 19761, clientPort = 19762, proxyPort = 19763;
        NodeBundle server = createNode(serverPort);
        NodeBundle client = createNode(clientPort, smallMessagesOnly());
        Proxy proxy = new Proxy(proxyPort, serverPort);
        AtomicReference<Throwable> respondFailure = new AtomicReference<>();
        CompletableFuture<Void> respondDone = new CompletableFuture<>();
        server.node().setEventListener(bigResponder(server, respondFailure, respondDone));
        try {
            server.node().start();
            client.node().start();
            proxy.start();
            introduce(client, server, proxyPort);
            assertStillWorks(client, server);
            server.node().setStreamRateCap(connectionTo(server, client).getConnectionId(), RATE_CAP_BPS);

            long t0 = System.currentTimeMillis();
            client.node().request(server.fid(), "big", new byte[8]);

            // The responder's send loop ends with "abandoned" well before the ~4 s the
            // whole payload takes at the capped rate.
            respondDone.get(10, TimeUnit.SECONDS);
            long elapsed = System.currentTimeMillis() - t0;
            Throwable rf = respondFailure.get();
            assertNotNull(rf, "the responder sent the whole payload: it was never told to stop");
            assertInstanceOf(IOException.class, rf);
            assertTrue(rf.getMessage().contains("abandoned"), rf.getMessage());
            assertTrue(client.node().getProtocol().getStopSendingSent() >= 1, "the requester sent STOP_SENDING");
            assertTrue(server.node().getProtocol().getStopSendingReceived() >= 1, "the responder received it");
            System.out.printf("[StopSendingTest] response stopped after %d ms, %d of ~%d packets sent%n",
                    elapsed, proxy.bigFromServer.get(), FULL_PAYLOAD_PACKETS);

            // Nothing more of that stream goes out: no new data, no retransmissions.
            Thread.sleep(500);
            int before = proxy.bigFromServer.get();
            Thread.sleep(2000);
            assertTrue(proxy.bigFromServer.get() - before <= 2,
                    "responder still sending: " + (proxy.bigFromServer.get() - before) + " big packets in 2 s");
            assertTrue(proxy.bigFromServer.get() < FULL_PAYLOAD_PACKETS / 2,
                    "stopped well before the whole payload: " + proxy.bigFromServer.get() + " big packets");

            assertStillWorks(client, server);
        } finally {
            proxy.stop();
            client.node().stop();
            server.node().stop();
        }
    }

    @Test
    public void requestDroppedByTheResponderFailsAtTheRequester() throws Exception {
        int serverPort = 19764, clientPort = 19765, proxyPort = 19766;
        NodeBundle server = createNode(serverPort, smallMessagesOnly());
        NodeBundle client = createNode(clientPort);
        Proxy proxy = new Proxy(proxyPort, serverPort);
        server.node().setEventListener(respondingListener(server.node(), null));
        try {
            server.node().start();
            client.node().start();
            proxy.start();
            introduce(client, server, proxyPort);
            assertStillWorks(client, server);
            client.node().setStreamRateCap(connectionTo(client, server).getConnectionId(), RATE_CAP_BPS);

            long t0 = System.currentTimeMillis();
            CompletableFuture<Object> upload = CompletableFuture.supplyAsync(() -> {
                try {
                    return client.node().request(server.fid(), "upload", new byte[PAYLOAD]);
                } catch (IOException e) {
                    return e;
                }
            });
            Object result = upload.get(10, TimeUnit.SECONDS);
            Throwable failure;
            if (result instanceof IOException e) {
                failure = e; // the send loop saw the stop
            } else {
                @SuppressWarnings("unchecked")
                CompletableFuture<ResponseMessage> f = (CompletableFuture<ResponseMessage>) result;
                failure = assertThrows(ExecutionException.class, () -> f.get(5, TimeUnit.SECONDS),
                        "the request must fail at once, not wait for a timeout").getCause();
            }
            long elapsed = System.currentTimeMillis() - t0;
            System.out.printf("[StopSendingTest] request stopped -> failed after %d ms, %d of ~%d packets sent: %s%n",
                    elapsed, proxy.bigFromClient.get(), FULL_PAYLOAD_PACKETS, failure);
            String msg = String.valueOf(failure.getMessage());
            assertTrue(msg.contains("STOP_SENDING"), msg);
            assertTrue(client.node().getProtocol().getStopSendingReceived() >= 1);

            Thread.sleep(500);
            int before = proxy.bigFromClient.get();
            Thread.sleep(2000);
            assertTrue(proxy.bigFromClient.get() - before <= 2, "requester still sending the dropped upload");
            assertTrue(proxy.bigFromClient.get() < FULL_PAYLOAD_PACKETS / 2,
                    "stopped well before the whole payload: " + proxy.bigFromClient.get() + " big packets");

            assertStillWorks(client, server);
        } finally {
            proxy.stop();
            client.node().stop();
            server.node().stop();
        }
    }

    /**
     * STOP_SENDING is not retransmitted. If it is lost, the next data that arrives for
     * the dropped stream makes the receiver send it again (at most once a second).
     */
    @Test
    public void aLostStopSendingIsSentAgainWhenMoreDataArrives() throws Exception {
        int serverPort = 19767, clientPort = 19768, proxyPort = 19769;
        NodeBundle server = createNode(serverPort);
        NodeBundle client = createNode(clientPort, smallMessagesOnly());
        Proxy proxy = new Proxy(proxyPort, serverPort);
        AtomicReference<Throwable> respondFailure = new AtomicReference<>();
        CompletableFuture<Void> respondDone = new CompletableFuture<>();
        server.node().setEventListener(bigResponder(server, respondFailure, respondDone));
        try {
            server.node().start();
            client.node().start();
            proxy.start();
            introduce(client, server, proxyPort);
            assertStillWorks(client, server);
            server.node().setStreamRateCap(connectionTo(server, client).getConnectionId(), RATE_CAP_BPS);

            // Lose every small packet from the client (ACKs and the first STOP_SENDING)
            // for 1.5 s from the first data packet of the response.
            long[] lossUntil = {0};
            proxy.rule = (fromServer, length) -> {
                if (fromServer) {
                    if (length > BIG && lossUntil[0] == 0) lossUntil[0] = System.currentTimeMillis() + 1500;
                    return false;
                }
                return length <= BIG && lossUntil[0] != 0 && System.currentTimeMillis() < lossUntil[0];
            };

            client.node().request(server.fid(), "big", new byte[8]);
            respondDone.get(15, TimeUnit.SECONDS);
            Throwable rf = respondFailure.get();
            assertNotNull(rf, "the responder sent the whole payload: it was never told to stop");
            assertTrue(rf.getMessage().contains("abandoned"), rf.getMessage());
            long sent = client.node().getProtocol().getStopSendingSent();
            System.out.printf("[StopSendingTest] STOP_SENDING sent %d time(s); responder stopped after %d of ~%d packets%n",
                    sent, proxy.bigFromServer.get(), FULL_PAYLOAD_PACKETS);
            assertTrue(sent >= 2, "the lost STOP_SENDING was sent again: sent " + sent);
            assertTrue(server.node().getProtocol().getStopSendingReceived() >= 1);
            assertTrue(proxy.bigFromServer.get() < FULL_PAYLOAD_PACKETS * 3 / 4,
                    "stopped before the whole payload: " + proxy.bigFromServer.get() + " big packets");

            proxy.rule = (fromServer, length) -> false;
            assertStillWorks(client, server);
        } finally {
            proxy.stop();
            client.node().stop();
            server.node().stop();
        }
    }

    /**
     * Streams that COMPLETED are retired too, and on a lossy path their sender still
     * retransmits packets whose ACK was lost. Those duplicates must never be answered
     * with STOP_SENDING: the sender would fail a request that arrived in full.
     */
    @Test
    public void lossyTrafficNeverTriggersStopSending() throws Exception {
        int serverPort = 19770, clientPort = 19771, proxyPort = 19772;
        NodeBundle server = createNode(serverPort);
        NodeBundle client = createNode(clientPort);
        Proxy proxy = new Proxy(proxyPort, serverPort);
        server.node().setEventListener(new NodeEventListener() {
            @Override
            public void onRequestReceived(String peerId, long connectionId, long requestId,
                                          String serviceName, byte[] data) {
                new Thread(() -> {
                    try {
                        server.node().respond(peerId, connectionId, requestId,
                                ResponseMessage.STATUS_SUCCESS, new byte[data.length]);
                    } catch (Exception e) {
                        e.printStackTrace();
                    }
                }, "echo-responder").start();
            }
        });
        Random random = new Random(42);
        try {
            server.node().start();
            client.node().start();
            proxy.start();
            introduce(client, server, proxyPort);
            assertStillWorks(client, server);
            proxy.rule = (fromServer, length) -> {
                synchronized (random) {
                    return random.nextInt(100) < 10;
                }
            };

            List<CompletableFuture<ResponseMessage>> calls = new ArrayList<>();
            for (int i = 0; i < 30; i++) {
                calls.add(client.node().request(server.fid(), "echo", new byte[20_000 + i * 1000]));
                Thread.sleep(50);
            }
            for (int i = 0; i < calls.size(); i++) {
                ResponseMessage r = calls.get(i).get(60, TimeUnit.SECONDS);
                assertTrue(r.isSuccess(), "request " + i);
                assertEquals(20_000 + i * 1000, r.getData().length, "request " + i);
            }
            Thread.sleep(2000); // let late retransmissions arrive
            System.out.printf("[StopSendingTest] lossy run: client sent %d, server sent %d STOP_SENDING%n",
                    client.node().getProtocol().getStopSendingSent(), server.node().getProtocol().getStopSendingSent());
            assertEquals(0, client.node().getProtocol().getStopSendingSent());
            assertEquals(0, server.node().getProtocol().getStopSendingSent());
        } finally {
            proxy.stop();
            client.node().stop();
            server.node().stop();
        }
    }

    /**
     * Field trace 2026-12-08: requests sent while the network was down stayed queued in
     * FUDP after the app gave up on them, were all delivered when it came back, and the
     * server answered each over the same weak link. A given-up request must not be
     * delivered later.
     */
    @Test
    public void aGivenUpRequestIsNotDeliveredWhenTheNetworkReturns() throws Exception {
        int serverPort = 19773, clientPort = 19774, proxyPort = 19775;
        NodeBundle server = createNode(serverPort);
        NodeBundle client = createNode(clientPort);
        Proxy proxy = new Proxy(proxyPort, serverPort);
        AtomicInteger served = new AtomicInteger();
        NodeEventListener small = respondingListener(server.node(), null);
        server.node().setEventListener(new NodeEventListener() {
            @Override
            public void onRequestReceived(String peerId, long connectionId, long requestId,
                                          String serviceName, byte[] data) {
                if ("count".equals(serviceName)) served.incrementAndGet();
                small.onRequestReceived(peerId, connectionId, requestId, serviceName, data);
            }
        });
        try {
            server.node().start();
            client.node().start();
            proxy.start();
            introduce(client, server, proxyPort);
            assertStillWorks(client, server);

            proxy.rule = (fromServer, length) -> !fromServer; // the client's network is down
            List<CompletableFuture<ResponseMessage>> calls = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                calls.add(client.node().request(server.fid(), "count", new byte[3000]));
            }
            Thread.sleep(1000);
            for (CompletableFuture<ResponseMessage> c : calls) c.cancel(false); // the app gives up
            Thread.sleep(200);
            proxy.rule = (fromServer, length) -> false; // the network is back
            Thread.sleep(4000);
            assertEquals(0, served.get(), "given-up requests were delivered after all");
            assertStillWorks(client, server);
        } finally {
            proxy.stop();
            client.node().stop();
            server.node().stop();
        }
    }

    /** Giving a request up while its response arrives stops the responder. */
    @Test
    public void givingUpARequestStopsItsResponse() throws Exception {
        int serverPort = 19776, clientPort = 19777, proxyPort = 19778;
        NodeBundle server = createNode(serverPort);
        NodeBundle client = createNode(clientPort);
        Proxy proxy = new Proxy(proxyPort, serverPort);
        AtomicReference<Throwable> respondFailure = new AtomicReference<>();
        CompletableFuture<Void> respondDone = new CompletableFuture<>();
        server.node().setEventListener(bigResponder(server, respondFailure, respondDone));
        try {
            server.node().start();
            client.node().start();
            proxy.start();
            introduce(client, server, proxyPort);
            assertStillWorks(client, server);
            server.node().setStreamRateCap(connectionTo(server, client).getConnectionId(), RATE_CAP_BPS);

            CompletableFuture<ResponseMessage> big = client.node().request(server.fid(), "big", new byte[8]);
            long t0 = System.currentTimeMillis();
            while (proxy.bigFromServer.get() < 50 && System.currentTimeMillis() - t0 < 5000) Thread.sleep(20);
            big.cancel(false);
            respondDone.get(10, TimeUnit.SECONDS);
            Throwable rf = respondFailure.get();
            assertNotNull(rf, "the responder sent the whole payload: it was never told to stop");
            assertTrue(rf.getMessage().contains("abandoned"), rf.getMessage());
            System.out.printf("[StopSendingTest] cancelled request: responder stopped after %d of ~%d packets%n",
                    proxy.bigFromServer.get(), FULL_PAYLOAD_PACKETS);
            assertTrue(proxy.bigFromServer.get() < FULL_PAYLOAD_PACKETS / 2);
            assertStillWorks(client, server);
        } finally {
            proxy.stop();
            client.node().stop();
            server.node().stop();
        }
    }

    /**
     * A response that starts arriving only after its request was given up is refused as
     * soon as its header identifies it, instead of being received in full for nobody.
     */
    @Test
    public void aResponseNobodyWaitsForIsStoppedAtItsHeader() throws Exception {
        int serverPort = 19779, clientPort = 19780, proxyPort = 19781;
        NodeBundle server = createNode(serverPort);
        NodeBundle client = createNode(clientPort);
        Proxy proxy = new Proxy(proxyPort, serverPort);
        AtomicReference<Throwable> respondFailure = new AtomicReference<>();
        CompletableFuture<Void> respondDone = new CompletableFuture<>();
        NodeEventListener big = bigResponder(server, respondFailure, respondDone);
        server.node().setEventListener(new NodeEventListener() {
            @Override
            public void onRequestReceived(String peerId, long connectionId, long requestId,
                                          String serviceName, byte[] data) {
                if (!"big".equals(serviceName)) {
                    big.onRequestReceived(peerId, connectionId, requestId, serviceName, data);
                    return;
                }
                new Thread(() -> {
                    try {
                        Thread.sleep(1500); // a slow server: the client gives up first
                    } catch (InterruptedException ignored) {
                    }
                    big.onRequestReceived(peerId, connectionId, requestId, serviceName, data);
                }).start();
            }
        });
        try {
            server.node().start();
            client.node().start();
            proxy.start();
            introduce(client, server, proxyPort);
            assertStillWorks(client, server);
            server.node().setStreamRateCap(connectionTo(server, client).getConnectionId(), RATE_CAP_BPS);

            CompletableFuture<ResponseMessage> call = client.node().request(server.fid(), "big", new byte[8]);
            Thread.sleep(500);
            call.cancel(false);
            respondDone.get(15, TimeUnit.SECONDS);
            Throwable rf = respondFailure.get();
            assertNotNull(rf, "the response was sent in full to nobody");
            assertTrue(rf.getMessage().contains("abandoned"), rf.getMessage());
            System.out.printf("[StopSendingTest] unwanted response stopped after %d of ~%d packets%n",
                    proxy.bigFromServer.get(), FULL_PAYLOAD_PACKETS);
            assertTrue(proxy.bigFromServer.get() < FULL_PAYLOAD_PACKETS / 2);
            assertStillWorks(client, server);
        } finally {
            proxy.stop();
            client.node().stop();
            server.node().stop();
        }
    }
}
