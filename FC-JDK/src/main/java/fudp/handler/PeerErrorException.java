package fudp.handler;

/**
 * A request failed because the peer answered it with an ERROR message. A
 * {@link RuntimeException} with the message "Error &lt;code&gt;: &lt;text&gt;", as before;
 * the type only lets the node tell the peer's own answer from giving a request up.
 */
public class PeerErrorException extends RuntimeException {
    private final int errorCode;

    public PeerErrorException(int errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public int getErrorCode() {
        return errorCode;
    }
}
