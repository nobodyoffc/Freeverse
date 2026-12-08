package fudp.stream;

import java.io.IOException;

/**
 * Sending a stream was given up: one of its packets went unacknowledged through the
 * maximum retransmissions, so the peer can never complete it. The node has already
 * told the peer (an ERROR for an abandoned RESPONSE) or failed the local request (an
 * abandoned REQUEST); callers should not send a second reply of their own.
 */
public class StreamAbandonedException extends IOException {
    private final long streamId;

    public StreamAbandonedException(long streamId) {
        super("Send abandoned: the peer did not acknowledge a packet of stream "
                + streamId + " after repeated retransmissions");
        this.streamId = streamId;
    }

    public long getStreamId() {
        return streamId;
    }
}
