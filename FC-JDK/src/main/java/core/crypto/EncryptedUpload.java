package core.crypto;

import com.google.gson.Gson;
import core.crypto.Algorithm.Ecc256K1AesGcm256;
import data.fcData.AlgorithmId;
import org.bouncycastle.crypto.engines.AESEngine;
import org.bouncycastle.crypto.modes.GCMBlockCipher;
import org.bouncycastle.crypto.modes.GCMModeCipher;
import org.bouncycastle.crypto.params.AEADParameters;
import org.bouncycastle.crypto.params.KeyParameter;
import utils.Hex;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * An HTTP upload encrypted to the service, streamed so a large file is never held in memory.
 *
 * <pre>
 * body      = len(4, big-endian) | header JSON | GCM ciphertext | GCM tag (16)
 * header    = {"type":"AsyTwoWay","alg":"EccK1AesGcm256@No1_NrC7","pubkeyA":hex,"pubkeyB":hex,"iv":hex(12)}
 * plaintext = len(4, big-endian) | request JSON (url, time, nonce, via) | file bytes
 * </pre>
 *
 * The key is the FTSP11 one: ECDH(sender's private key, dealer's public key), then HKDF with the
 * iv as salt. The request JSON is inside the cipher, so its nonce and time can't be changed on the
 * way. The sender's identity is pubkeyA, proven by the fact that only its holder can make the key.
 * The body is sent with Content-Type {@link #CONTENT_TYPE}.
 */
public final class EncryptedUpload {
    public static final String CONTENT_TYPE = "application/x-fc-cipher";
    public static final AlgorithmId ALG = AlgorithmId.FC_EccK1AesGcm256_No1_NrC7;
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final int TAG_LENGTH = TAG_BITS / 8;
    private static final int MAX_HEADER = 4096;
    private static final int MAX_REQUEST = 64 * 1024;

    private EncryptedUpload() {}

    // ---------- sending ----------

    /** A body ready to send: its exact length and a way to write it. */
    public static final class Body {
        private final byte[] head;
        private final GCMModeCipher cipher;
        private final byte[] requestFrame;
        private final long fileLength;

        private Body(byte[] head, GCMModeCipher cipher, byte[] requestFrame, long fileLength) {
            this.head = head;
            this.cipher = cipher;
            this.requestFrame = requestFrame;
            this.fileLength = fileLength;
        }

        public long length() {
            return head.length + requestFrame.length + fileLength + TAG_LENGTH;
        }

        /** Writes the body, encrypting the file as it is read. Call once. */
        public void writeTo(InputStream file, OutputStream out) throws IOException {
            out.write(head);
            byte[] buf = new byte[64 * 1024];
            byte[] outBuf = new byte[buf.length + TAG_LENGTH * 2];
            int n = cipher.processBytes(requestFrame, 0, requestFrame.length, outBuf, 0);
            out.write(outBuf, 0, n);
            long left = fileLength;
            int r;
            while (left > 0 && (r = file.read(buf, 0, (int) Math.min(buf.length, left))) != -1) {
                n = cipher.processBytes(buf, 0, r, outBuf, 0);
                out.write(outBuf, 0, n);
                left -= r;
            }
            if (left != 0) throw new IOException("The file is shorter than its stated length.");
            try {
                n = cipher.doFinal(outBuf, 0);
            } catch (Exception e) {
                throw new IOException("Failed to finish the encryption: " + e.getMessage(), e);
            }
            out.write(outBuf, 0, n);
        }
    }

    /** Prepares an upload of {@code fileLength} bytes with this request JSON (url, time, nonce, via). */
    public static Body prepare(byte[] senderPrikey, byte[] dealerPubkey, byte[] requestJson, long fileLength) throws IOException {
        byte[] iv = new byte[IV_LENGTH];
        new SecureRandom().nextBytes(iv);
        byte[] senderPubkey = Hex.fromHex(KeyTools.prikeyToPubkey(Hex.toHex(senderPrikey)));

        Map<String, String> header = new LinkedHashMap<>();
        header.put("type", EncryptType.AsyTwoWay.name());
        header.put("alg", ALG.getDisplayName());
        header.put("pubkeyA", Hex.toHex(senderPubkey));
        header.put("pubkeyB", Hex.toHex(dealerPubkey));
        header.put("iv", Hex.toHex(iv));
        byte[] headerJson = new Gson().toJson(header).getBytes(StandardCharsets.UTF_8);

        return new Body(frame(headerJson), cipher(true, senderPrikey, dealerPubkey, iv), frame(requestJson), fileLength);
    }

    // ---------- receiving ----------

    /** An opened upload: who sent it, its request JSON, and the file, decrypted as it is read. */
    public static final class Opened {
        public final byte[] senderPubkey;
        public final byte[] requestJson;
        /** Throws IOException at its end if the GCM tag doesn't match: the body was changed. */
        public final InputStream data;

        private Opened(byte[] senderPubkey, byte[] requestJson, InputStream data) {
            this.senderPubkey = senderPubkey;
            this.requestJson = requestJson;
            this.data = data;
        }
    }

    /** Thrown when the body isn't a well-formed upload for this dealer, or can't be decrypted. */
    public static final class BadUploadException extends IOException {
        public BadUploadException(String message) { super(message); }
    }

    /** Reads the header and the request JSON; the file stays in {@link Opened#data}. */
    public static Opened open(InputStream body, byte[] dealerPrikey) throws IOException {
        DataInputStream in = new DataInputStream(body);
        byte[] headerJson = readFrame(in, MAX_HEADER, "header");
        Map<?, ?> header;
        try {
            header = new Gson().fromJson(new String(headerJson, StandardCharsets.UTF_8), Map.class);
        } catch (Exception e) {
            throw new BadUploadException("The header is not valid JSON.");
        }
        if (header == null) throw new BadUploadException("The header is missing.");
        if (!EncryptType.AsyTwoWay.name().equals(header.get("type")))
            throw new BadUploadException("The type must be AsyTwoWay.");
        if (!ALG.getDisplayName().equals(header.get("alg")))
            throw new BadUploadException("The alg must be " + ALG.getDisplayName() + ".");
        byte[] pubkeyA = hexField(header, "pubkeyA", 33);
        byte[] pubkeyB = hexField(header, "pubkeyB", 33);
        byte[] iv = hexField(header, "iv", IV_LENGTH);
        byte[] dealerPubkey = Hex.fromHex(KeyTools.prikeyToPubkey(Hex.toHex(dealerPrikey)));
        if (!java.util.Arrays.equals(pubkeyB, dealerPubkey))
            throw new BadUploadException("The upload is encrypted to another key, not this service's dealer.");

        InputStream plain = new GcmDecryptingStream(in, cipher(false, dealerPrikey, pubkeyA, iv));
        byte[] requestJson = readFrame(new DataInputStream(plain), MAX_REQUEST, "request");
        return new Opened(pubkeyA, requestJson, plain);
    }

    // ---------- shared ----------

    private static GCMModeCipher cipher(boolean encrypt, byte[] prikey, byte[] pubkey, byte[] iv) throws IOException {
        byte[] symkey;
        try {
            symkey = Ecc256K1AesGcm256.getInstance().asyKeyToSymkey(prikey, pubkey, iv);
        } catch (Exception e) {
            throw new BadUploadException("Failed to make the key: " + e.getMessage());
        }
        GCMModeCipher c = GCMBlockCipher.newInstance(AESEngine.newInstance());
        c.init(encrypt, new AEADParameters(new KeyParameter(symkey), TAG_BITS, iv));
        return c;
    }

    private static byte[] frame(byte[] json) {
        byte[] out = new byte[4 + json.length];
        out[0] = (byte) (json.length >>> 24);
        out[1] = (byte) (json.length >>> 16);
        out[2] = (byte) (json.length >>> 8);
        out[3] = (byte) json.length;
        System.arraycopy(json, 0, out, 4, json.length);
        return out;
    }

    private static byte[] readFrame(DataInputStream in, int max, String what) throws IOException {
        int len;
        try {
            len = in.readInt();
        } catch (EOFException e) {
            throw new BadUploadException("The body ends before the " + what + ".");
        }
        if (len <= 0 || len > max) throw new BadUploadException("Bad " + what + " length: " + len + ".");
        byte[] b = new byte[len];
        try {
            in.readFully(b);
        } catch (EOFException e) {
            throw new BadUploadException("The body ends inside the " + what + ".");
        }
        return b;
    }

    private static byte[] hexField(Map<?, ?> header, String name, int length) throws BadUploadException {
        Object v = header.get(name);
        byte[] b;
        try {
            b = v instanceof String s ? Hex.fromHex(s) : null;
        } catch (Exception e) {
            b = null;
        }
        if (b == null || b.length != length) throw new BadUploadException("Bad " + name + ".");
        return b;
    }

    /** Decrypts as it is read; checks the tag at the end and throws if it doesn't match. */
    private static final class GcmDecryptingStream extends InputStream {
        private final InputStream in;
        private final GCMModeCipher cipher;
        private final byte[] inBuf = new byte[64 * 1024];
        private byte[] outBuf = new byte[inBuf.length + TAG_LENGTH * 2];
        private int pos, limit;
        private boolean done;

        GcmDecryptingStream(InputStream in, GCMModeCipher cipher) {
            this.in = in;
            this.cipher = cipher;
        }

        private boolean fill() throws IOException {
            while (pos >= limit) {
                if (done) return false;
                int r = in.read(inBuf);
                pos = 0;
                if (r == -1) {
                    done = true;
                    try {
                        limit = cipher.doFinal(outBuf, 0);
                    } catch (Exception e) {
                        limit = 0;
                        throw new BadUploadException("The upload was changed on the way (GCM tag mismatch).");
                    }
                } else {
                    limit = cipher.processBytes(inBuf, 0, r, outBuf, 0);
                }
            }
            return true;
        }

        @Override
        public int read() throws IOException {
            if (!fill()) return -1;
            return outBuf[pos++] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (!fill()) return -1;
            int n = Math.min(len, limit - pos);
            System.arraycopy(outBuf, pos, b, off, n);
            pos += n;
            return n;
        }

        @Override
        public void close() throws IOException {
            in.close();
        }
    }
}
