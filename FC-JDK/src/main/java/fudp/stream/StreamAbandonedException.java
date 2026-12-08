package fudp.stream;

import java.io.IOException;

/**
 * Sending a stream was given up: one of its packets went unacknowledged through the
 * maximum retransmissions, or the peer dropped the stream and asked us to stop
 * (STOP_SENDING), so the peer can never complete it. The node has already told the
 * peer (an ERROR for an abandoned RESPONSE; nothing is needed after STOP_SENDING) or
 * failed the local request; callers should not send a second reply of their own.
 */
public class StreamAbandonedException extends IOException {
    private final long streamId;

    public StreamAbandonedException(long streamId) {
        super("Send abandoned: stream " + streamId + " can no longer be delivered (a packet of it went"
                + " unacknowledged after repeated retransmissions, or the peer dropped it and sent STOP_SENDING)");
        this.streamId = streamId;
    }

    public long getStreamId() {
        return streamId;
    }
}
