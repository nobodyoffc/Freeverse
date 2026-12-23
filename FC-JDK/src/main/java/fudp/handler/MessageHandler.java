package fudp.handler;

import fudp.message.*;
import fudp.node.NodeEventListener;
import fudp.node.RequestPayload;
import fudp.metrics.MeterDirection;
import fudp.metrics.MeterRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;


import java.io.IOException;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;


/**
 * Routes incoming messages to appropriate handlers.
 */
public class MessageHandler {
    private static final Logger log = LoggerFactory.getLogger(MessageHandler.class);

    /**
     * Interface for sending messages (to avoid circular dependency with FudpNode)
     */
    public interface MessageSender {
        void sendMessage(String peerId, AppMessage message) throws IOException;
    }

    private volatile NodeEventListener eventListener;
    /**
     * Something of ours a peer has to answer. The answer counts only if it comes
     * from that peer: message IDs are visible to every peer we talk to and easy to
     * predict, so another peer could otherwise answer in its place.
     */
    private record Pending<T>(String peerId, long connectionId, CompletableFuture<T> future) {}

    private final Map<Long, Pending<ResponseMessage>> pendingRequests;
    private final Map<Long, Pending<PongMessage>> pendingPongs;
    private final Consumer<MeterRecord> meterSink;
    private MessageSender messageSender;

    public MessageHandler(NodeEventListener eventListener, MessageSender messageSender, Consumer<MeterRecord> meterSink) {
        this.eventListener = eventListener;
        this.pendingRequests = new ConcurrentHashMap<>();
        this.pendingPongs = new ConcurrentHashMap<>();
        this.messageSender = messageSender;
        this.meterSink = meterSink;
    }

    /** Remove and return the future {@code peerId} is to complete; null if there is none. */
    private static <T> CompletableFuture<T> take(Map<Long, Pending<T>> map, long messageId, String peerId) {
        Pending<T> pending = map.get(messageId);
        if (pending == null) return null;
        if (!pending.peerId().equals(peerId)) {
            log.warn("[MessageHandler] {} answered message {}, which was sent to {}; ignored",
                    peerId, messageId, pending.peerId());
            return null;
        }
        return map.remove(messageId, pending) ? pending.future() : null;
    }

    /**
     * Set message sender (called by FudpNode after initialization)
     */
    public void setMessageSender(MessageSender messageSender) {
        this.messageSender = messageSender;
    }

    /**
     * Update the event listener without losing pending requests or pongs.
     */
    public void setEventListener(NodeEventListener listener) {
        this.eventListener = listener;
    }

    /**
     * Handle incoming data from a peer.
     *
     * @param peerId       the sender's FID
     * @param connectionId the connection ID the data arrived on
     * @param data         the raw message bytes
     */
    public void handleIncomingData(String peerId, long connectionId, byte[] data) {
        try {
            AppMessage message = MessageCodec.decode(data);
            emitMeter(peerId, message.getType(), data.length, MeterDirection.INBOUND);
            routeMessage(peerId, connectionId, message);
        } catch (IllegalArgumentException e) {
            if (eventListener != null) {
                eventListener.onError(peerId, 2002, "Invalid message: " + e.getMessage());
            }
        } catch (Exception e) {
            if (eventListener != null) {
                eventListener.onError(peerId, 1, "Error handling message: " + e.getMessage());
            }
        }
    }

    /**
     * Handle incoming data (convenience overload without connectionId, uses 0 as default).
     */
    public void handleIncomingData(String peerId, byte[] data) {
        handleIncomingData(peerId, 0L, data);
    }

    /**
     * Route an already-decoded message. Used for large, file-backed messages that were
     * spilled to disk during reassembly and cannot be re-decoded from a byte[].
     *
     * @param meterBytes total wire size of the message, for metering
     */
    public void handleDecodedMessage(String peerId, long connectionId, AppMessage message, int meterBytes) {
        try {
            emitMeter(peerId, message.getType(), meterBytes, MeterDirection.INBOUND);
            routeMessage(peerId, connectionId, message);
        } catch (Exception e) {
            if (eventListener != null) {
                eventListener.onError(peerId, 1, "Error handling message: " + e.getMessage());
            }
        }
    }

    private void emitMeter(String peerId, MessageType type, int payloadBytes, MeterDirection direction) {
        if (meterSink == null) return;
        try {
            meterSink.accept(MeterRecord.builder()
                    .peerId(peerId)
                    .messageType(type)
                    .direction(direction)
                    .payloadBytes(payloadBytes)
                    .receiveTimestampMillis(System.currentTimeMillis())
                    .sendTimestampMillis(0)
                    .retransmitCount(0)
                    .build());
        } catch (Exception ignored) {
            // keep transport path resilient
        }
    }

    /**
     * Route message to appropriate handler.
     */
    private void routeMessage(String peerId, long connectionId, AppMessage message) {
        switch (message.getType()) {
            case REQUEST -> handleRequest(peerId, connectionId, (RequestMessage) message);
            case RESPONSE -> handleResponse(peerId, (ResponseMessage) message);
            case ERROR -> handleError(peerId, (ErrorMessage) message);
            case PING -> handlePing(peerId, (PingMessage) message);
            case PONG -> handlePong(peerId, (PongMessage) message);
            // NOTIFY and NOTIFY_ACK are handled directly by FudpNode
            default -> {
                if (eventListener != null) {
                    eventListener.onError(peerId, 2001, "Unhandled message type: " + message.getType());
                }
            }
        }
    }

    /**
     * Handle incoming request (as provider).
     */
    private void handleRequest(String peerId, long connectionId, RequestMessage request) {
        NodeEventListener listener = eventListener;
        if (listener == null) {
            request.deleteBackingFile();
            return;
        }
        if (request.isFileBacked() && listener.handlesRequestStream()) {
            // The listener owns the spill file from here and releases it when done.
            listener.onRequestStream(peerId, connectionId, request.getMessageId(), request.getSid(),
                    RequestPayload.of(request));
            return;
        }
        byte[] data;
        try {
            data = request.getData();
        } finally {
            // Once in memory the spill file has served its purpose: delete it now
            // rather than leave it for the sweeper.
            request.deleteBackingFile();
        }
        listener.onRequestReceived(peerId, connectionId, request.getMessageId(), request.getSid(), data);
    }

    /**
     * Handle incoming response (as consumer).
     */
    private void handleResponse(String peerId, ResponseMessage response) {
        long responseId = response.getMessageId();
        CompletableFuture<ResponseMessage> future = take(pendingRequests, responseId, peerId);
        if (future != null) {
            log.debug("[MessageHandler] Response matched pending request (peer={}, messageId={}, status={}, dataLen={})",
                    peerId, responseId, response.getStatusCode(),
                    response.getData() != null ? response.getData().length : 0);
            future.complete(response);
        } else {
            log.warn("[FudpNode] RESP_NO_MATCH peer={} msgId={} pendingKeys={}",
                    peerId, responseId, pendingRequests.keySet());
            // No waiter (already timed out / cancelled). If this response spilled to a
            // temp file during reassembly, nothing downstream will consume it — delete
            // the backing file now so it does not leak.
            if (response.isFileBacked()) {
                response.deleteBackingFile();
            }
        }
    }

    /**
     * Handle error message.
     */
    private void handleError(String peerId, ErrorMessage error) {
        int errorCode = error.getErrorCode();
        String errorMessage = error.getErrorMessage();

        log.error("Error received from peer {}: code={}, message={}",
            peerId, errorCode, errorMessage);

        CompletableFuture<ResponseMessage> future = take(pendingRequests, error.getMessageId(), peerId);
        if (future != null) {
            RuntimeException exception = new PeerErrorException(errorCode,
                String.format("Error %d: %s", errorCode, errorMessage)
            );
            future.completeExceptionally(exception);
        }

        if (eventListener != null) {
            eventListener.onError(peerId, errorCode, errorMessage);
        }
    }

    /**
     * Handle ping message.
     */
    private void handlePing(String peerId, PingMessage ping) {
        // Pong is sent by FudpNode
    }

    /**
     * Handle pong message.
     */
    private void handlePong(String peerId, PongMessage pong) {
        long rtt = pong.calculateRtt();
        if (eventListener != null) {
            eventListener.onPingComplete(peerId, rtt);
            byte[] data = pong.getData();
            if (data != null && data.length > 0) {
                eventListener.onPongInfo(peerId, data);
            }
        }

        CompletableFuture<PongMessage> future = take(pendingPongs, pong.getMessageId(), peerId);
        if (future != null && !future.isDone()) {
            future.complete(pong);
        }
    }

    /**
     * Register a pending request.
     *
     * @param peerId       FID of the peer asked; only its answer counts
     * @param connectionId the connection it is sent on
     */
    public void registerPendingRequest(long messageId, String peerId, long connectionId,
                                       CompletableFuture<ResponseMessage> future) {
        pendingRequests.put(messageId, new Pending<>(peerId, connectionId, future));
        log.debug("[MessageHandler] Registered pending request (messageId={}, totalPending={})",
                messageId, pendingRequests.size());
    }

    /** @return true if a request with this message ID is still waiting for this peer's response */
    public boolean hasPendingRequest(long messageId, String peerId) {
        Pending<ResponseMessage> pending = pendingRequests.get(messageId);
        return pending != null && pending.peerId().equals(peerId);
    }

    /** The connection is gone: fail the requests and pings sent on it, which nobody will answer. */
    public void failPending(long connectionId, Exception cause) {
        failPending(pendingRequests, connectionId, cause);
        failPending(pendingPongs, connectionId, cause);
    }

    private static <T> void failPending(Map<Long, Pending<T>> map, long connectionId, Exception cause) {
        map.forEach((messageId, pending) -> {
            if (pending.connectionId() == connectionId && map.remove(messageId, pending)) {
                pending.future().completeExceptionally(cause);
            }
        });
    }

    /**
     * Cancel a pending request.
     */
    public void cancelPendingRequest(long messageId) {
        pendingRequests.remove(messageId);
        // Don't call future.cancel(true) - let caller complete it exceptionally
        // Otherwise CancellationException will be thrown instead of TimeoutException
    }

    /**
     * Get pending request count.
     */
    public int getPendingRequestCount() {
        return pendingRequests.size();
    }

    /**
     * Await this peer's pong matching the given messageId.
     */
    public CompletableFuture<PongMessage> awaitPong(long messageId, String peerId, long connectionId) {
        CompletableFuture<PongMessage> future = new CompletableFuture<>();
        pendingPongs.put(messageId, new Pending<>(peerId, connectionId, future));
        return future;
    }

    /**
     * Cancel waiting for a pong.
     */
    public void cancelPong(long messageId) {
        Pending<PongMessage> pending = pendingPongs.remove(messageId);
        if (pending != null) {
            pending.future().cancel(true);
        }
    }

    /**
     * Send response (as provider).
     */
    public void sendResponse(String peerId, long requestId, int statusCode, byte[] data) throws IOException {
        if (messageSender == null) {
            throw new IllegalStateException("MessageSender not set");
        }

        ResponseMessage response = new ResponseMessage(requestId, statusCode, data);
        messageSender.sendMessage(peerId, response);
    }
}
