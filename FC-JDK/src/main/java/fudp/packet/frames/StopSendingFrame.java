package fudp.packet.frames;

import fudp.packet.Frame;
import fudp.packet.FrameType;
import fudp.util.Varint;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * STOP_SENDING frame (FUDP2): the receiver dropped this stream before it was
 * complete, so the sender should stop sending it and stop retransmitting it.
 *
 * <p>Wire format: type (varint 0x11), Stream ID (varint), Error Code (varint).
 *
 * <p>Not ACK-eliciting and never retransmitted: the receiver sends it again when
 * more data for the dropped stream arrives. It is always sent alone in its
 * packet, so a peer that does not know the frame type loses nothing else.
 */
public class StopSendingFrame extends Frame {

    /** The receiver stopped making progress on the stream (stalled behind a lost packet). */
    public static final long ERROR_STALLED = 1;
    /** The receiver could not hold the stream's data (buffer or message size limit). */
    public static final long ERROR_TOO_LARGE = 2;
    /** Nobody waits for the stream any more (its request was given up: timed out or cancelled). */
    public static final long ERROR_CANCELLED = 3;

    private long streamId;
    private long errorCode;

    public StopSendingFrame() {
        super(FrameType.STOP_SENDING);
    }

    public StopSendingFrame(long streamId, long errorCode) {
        super(FrameType.STOP_SENDING);
        this.streamId = streamId;
        this.errorCode = errorCode;
    }

    @Override
    public byte[] toBytes() {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(Varint.encode(FrameType.STOP_SENDING.getValue()));
            out.write(Varint.encode(streamId));
            out.write(Varint.encode(errorCode));
            return out.toByteArray();
        } catch (Exception e) {
            throw new RuntimeException("Failed to serialize StopSendingFrame", e);
        }
    }

    @Override
    public int getSize() {
        return Varint.encodedLength(FrameType.STOP_SENDING.getValue())
                + Varint.encodedLength(streamId)
                + Varint.encodedLength(errorCode);
    }

    public static StopSendingFrame parse(ByteBuffer buffer) {
        StopSendingFrame frame = new StopSendingFrame();
        frame.streamId = Varint.decode(buffer);
        frame.errorCode = Varint.decode(buffer);
        return frame;
    }

    public long getStreamId() {
        return streamId;
    }

    public long getErrorCode() {
        return errorCode;
    }

    @Override
    public String toString() {
        return String.format("StopSendingFrame[streamId=%d, error=%d]", streamId, errorCode);
    }
}
