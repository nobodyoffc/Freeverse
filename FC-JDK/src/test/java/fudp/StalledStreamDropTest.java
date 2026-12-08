package fudp;

import fudp.connection.PeerConnection;
import fudp.message.MessageType;
import fudp.message.ResponseMessage;
import fudp.node.FudpNode;
import fudp.node.MessageFrameAssembler;
import fudp.node.NodeEventListener;
import fudp.util.Varint;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static fudp.DatagramTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A response stream stuck behind a lost packet (no in-order progress) is dropped by
 * the stall sweep: its assembler and buffers are freed, the stream is retired, and
 * the request it answers fails at once — while fresh streams, non-response streams
 * and the connection itself are left alone.
 */
public class StalledStreamDropTest {

    /** The first bytes of a message as they would sit in an assembler: header + a bit of payload. */
    private static byte[] header(MessageType type, long messageId) {
        byte[] len = Varint.encode(2L * 1024 * 1024); // a 2 MB payload, mostly still to come
        return ByteBuffer.allocate(1 + 8 + 1 + len.length + 16)
                .put((byte) type.getCode())
                .putLong(messageId)
                .put((byte) 0)
                .put(len)
                .array();
    }

    @SuppressWarnings("unchecked")
    private static <T> T field(Object o, String name) throws Exception {
        Field f = FudpNode.class.getDeclaredField(name);
        f.setAccessible(true);
        return (T) f.get(o);
    }

    /** Pretend the stream has been stuck for 10 minutes while its connection was alive. */
    private static void stallFor10Minutes(MessageFrameAssembler a) throws Exception {
        a.setLastInOrderMs(0);
        Field f = MessageFrameAssembler.class.getDeclaredField("stalledAliveMs");
        f.setAccessible(true);
        f.setLong(a, 600_000L);
    }

    private static void sweep(FudpNode node) throws Exception {
        Method m = FudpNode.class.getDeclaredMethod("sweepStalledStreams");
        m.setAccessible(true);
        m.invoke(node);
    }

    @Test
    public void stalledResponseStreamIsDroppedAndFailsItsRequestOnly() throws Exception {
        int serverPort = 19731, clientPort = 19732;
        NodeBundle server = createNode(serverPort);
        NodeBundle client = createNode(clientPort);
        // "silent" requests get no response, so they stay pending; others are answered.
        NodeEventListener answering = respondingListener(server.node(), null);
        server.node().setEventListener(new NodeEventListener() {
            @Override
            public void onRequestReceived(String peerId, long connectionId, long requestId,
                                          String serviceName, byte[] data) {
                if (!"silent".equals(serviceName)) {
                    answering.onRequestReceived(peerId, connectionId, requestId, serviceName, data);
                }
            }
        });
        try {
            server.node().start();
            client.node().start();
            introduce(client, server, serverPort);

            CompletableFuture<ResponseMessage> stalled = client.node().request(server.fid(), "silent", new byte[8]);
            CompletableFuture<ResponseMessage> waiting = client.node().request(server.fid(), "silent", new byte[8]);
            Map<Long, ?> pending = field(client.node(), "pendingRequestWatch");
            long[] ids = pending.keySet().stream().mapToLong(Long::longValue).sorted().toArray();
            assertEquals(2, ids.length);
            long stalledId = ids[0], waitingId = ids[1];

            PeerConnection conn = client.node().getProtocol().getConnectionManager().getAnyConnection(server.fid());
            long connId = conn.getConnectionId();
            Map<Long, Map<Long, MessageFrameAssembler>> assemblers = field(client.node(), "streamAssemblers");
            Map<Long, MessageFrameAssembler> connAssemblers =
                    assemblers.computeIfAbsent(connId, k -> new java.util.concurrent.ConcurrentHashMap<>());

            long stalledStream = (1L << 20) + 1, freshStream = (1L << 20) + 5, requestStream = (1L << 20) + 9;
            // 1. A response to `stalled`, no in-order data for far longer than the stall limit.
            MessageFrameAssembler a = new MessageFrameAssembler();
            a.addData(header(MessageType.RESPONSE, stalledId));
            stallFor10Minutes(a);
            connAssemblers.put(stalledStream, a);
            // 2. A response to `waiting` that is still making progress.
            MessageFrameAssembler b = new MessageFrameAssembler();
            b.addData(header(MessageType.RESPONSE, waitingId));
            connAssemblers.put(freshStream, b);
            // 3. A stalled REQUEST that happens to carry `waiting`'s id: dropped, but must not fail it.
            MessageFrameAssembler c = new MessageFrameAssembler();
            c.addData(header(MessageType.REQUEST, waitingId));
            stallFor10Minutes(c);
            connAssemblers.put(requestStream, c);

            assertEquals(MessageType.RESPONSE.getCode(), a.getHeaderType());
            assertEquals(stalledId, a.getHeaderMessageId());

            sweep(client.node());

            ExecutionException ex = assertThrows(ExecutionException.class, () -> stalled.get(2, TimeUnit.SECONDS),
                    "the stalled request fails at once, not after the idle timeout");
            assertInstanceOf(TimeoutException.class, ex.getCause());
            assertTrue(ex.getCause().getMessage().contains("stalled"), ex.getCause().getMessage());

            assertTrue(a.isDropped());
            assertEquals(0, a.getBufferedBytes(), "the dropped assembler's data is released");
            assertFalse(connAssemblers.containsKey(stalledStream));
            assertTrue(conn.getStreamManager().isRetired(stalledStream));

            assertFalse(b.isDropped(), "a stream still making progress is kept");
            assertTrue(connAssemblers.containsKey(freshStream));
            assertTrue(c.isDropped(), "a stalled non-response stream is dropped too");
            assertFalse(waiting.isDone(), "but it fails no request");

            // The connection carries on: a new request still completes.
            ResponseMessage ok = client.node().request(server.fid(), "hello", new byte[8]).get(15, TimeUnit.SECONDS);
            assertTrue(ok.isSuccess());
            assertSame(conn, client.node().getProtocol().getConnectionManager().getAnyConnection(server.fid()));
        } finally {
            client.node().stop();
            server.node().stop();
        }
    }

    @Test
    public void headerIsKnownWhileSpillingAndClearedOnceTheMessageCompletes() throws Exception {
        java.io.File dir = java.nio.file.Files.createTempDirectory("fudp-hdr").toFile();
        // Spill anything over 1 KB so the 2 MB message below goes to disk.
        MessageFrameAssembler asm = new MessageFrameAssembler(64L * 1024 * 1024, 1024, dir);
        long id = 0x8123456789ABCDEFL; // high bit set: a "negative" id must still match
        byte[] len = Varint.encode(4096);
        byte[] head = ByteBuffer.allocate(1 + 8 + 1 + len.length)
                .put((byte) MessageType.RESPONSE.getCode()).putLong(id).put((byte) 0).put(len).array();
        asm.addData(java.util.Arrays.copyOf(head, 5)); // header split across chunks
        assertEquals(-1, asm.getHeaderType());
        asm.addData(java.util.Arrays.copyOfRange(head, 5, head.length));
        asm.addData(new byte[2000]);
        assertEquals(MessageType.RESPONSE.getCode(), asm.getHeaderType());
        assertEquals(id, asm.getHeaderMessageId());
        assertTrue(asm.extractMessages().isEmpty());
        asm.addData(new byte[4096 - 2000]);
        var done = asm.extractMessages();
        assertEquals(1, done.size());
        assertTrue(done.get(0).isFileBacked(), "sanity: the message was spilled");
        assertEquals(-1, asm.getHeaderType(), "no message in progress any more");
        done.get(0).deleteBackingFile();
    }

    @Test
    public void stallCountsOnlyWhileTheConnectionReceivesPackets() {
        MessageFrameAssembler a = new MessageFrameAssembler();
        long t = 1_000_000L, step = 30_000L;
        a.setLastInOrderMs(t);
        // Packets keep arriving (count changes each sweep): 15 s per sweep accrues.
        assertEquals(15_000L, a.accrueStall(t + 15_000, 10, step));
        assertEquals(30_000L, a.accrueStall(t + 30_000, 20, step));
        // No packets since the last sweep (Doze / suspended peer): nothing accrues.
        assertEquals(30_000L, a.accrueStall(t + 45_000, 20, step));
        // Waking after a 10-minute sleep counts as one capped step, not 10 minutes.
        assertEquals(60_000L, a.accrueStall(t + 645_000, 25, step));
        // In-order progress resets it.
        a.setLastInOrderMs(t + 650_000);
        assertEquals(10_000L, a.accrueStall(t + 660_000, 30, step));
    }
}
