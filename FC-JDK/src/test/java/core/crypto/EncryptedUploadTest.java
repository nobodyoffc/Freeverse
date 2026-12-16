package core.crypto;

import com.google.gson.Gson;
import org.junit.jupiter.api.Test;
import utils.Hex;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class EncryptedUploadTest {
    private static final SecureRandom RANDOM = new SecureRandom();

    private static byte[] key() {
        byte[] k = new byte[32];
        RANDOM.nextBytes(k);
        return k;
    }

    private static byte[] pub(byte[] prikey) {
        return KeyTools.prikeyToPubkey(prikey);
    }

    private static byte[] encode(byte[] sender, byte[] dealerPub, byte[] request, byte[] file) throws IOException {
        EncryptedUpload.Body body = EncryptedUpload.prepare(sender, dealerPub, request, file.length);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        body.writeTo(new ByteArrayInputStream(file), out);
        assertEquals(body.length(), out.size(), "stated length must match what is written");
        return out.toByteArray();
    }

    @Test
    void roundTripsLargeAndOddSizes() throws IOException {
        byte[] sender = key(), dealer = key();
        byte[] request = "{\"url\":\"https://x/APIP/disk/put/v1\",\"time\":1,\"nonce\":7}".getBytes(StandardCharsets.UTF_8);
        for (int size : new int[]{1, 15, 16, 17, 65_535, 65_536, 65_537, 3_000_001}) {
            byte[] file = new byte[size];
            RANDOM.nextBytes(file);
            byte[] body = encode(sender, pub(dealer), request, file);

            EncryptedUpload.Opened opened = EncryptedUpload.open(new ByteArrayInputStream(body), dealer);
            assertArrayEquals(pub(sender), opened.senderPubkey);
            assertArrayEquals(request, opened.requestJson);
            assertArrayEquals(file, opened.data.readAllBytes(), "size " + size);
        }
    }

    @Test
    void changedByteFailsAtTheEnd() throws IOException {
        byte[] sender = key(), dealer = key();
        byte[] file = new byte[200_000];
        RANDOM.nextBytes(file);
        byte[] body = encode(sender, pub(dealer), "{\"nonce\":1}".getBytes(), file);
        body[body.length - 50_000] ^= 1; // inside the file part

        EncryptedUpload.Opened opened = EncryptedUpload.open(new ByteArrayInputStream(body), dealer);
        IOException e = assertThrows(IOException.class, () -> opened.data.readAllBytes());
        assertTrue(e.getMessage().contains("tag"), e.getMessage());
    }

    @Test
    void truncatedBodyFails() throws IOException {
        byte[] sender = key(), dealer = key();
        byte[] body = encode(sender, pub(dealer), "{\"nonce\":1}".getBytes(), new byte[1000]);
        byte[] cut = Arrays.copyOf(body, body.length - 1);
        EncryptedUpload.Opened opened = EncryptedUpload.open(new ByteArrayInputStream(cut), dealer);
        assertThrows(IOException.class, () -> opened.data.readAllBytes());
    }

    @Test
    void uploadForAnotherDealerIsRefused() throws IOException {
        byte[] sender = key(), dealer = key(), other = key();
        byte[] body = encode(sender, pub(dealer), "{\"nonce\":1}".getBytes(), new byte[10]);
        assertThrows(EncryptedUpload.BadUploadException.class,
                () -> EncryptedUpload.open(new ByteArrayInputStream(body), other));
    }

    @Test
    void garbageIsRefused() {
        byte[] dealer = key();
        assertThrows(EncryptedUpload.BadUploadException.class,
                () -> EncryptedUpload.open(new ByteArrayInputStream("hello world, not a cipher".getBytes()), dealer));
    }

    /** The cipher is plain FTSP11 AsyTwoWay: the ordinary Decryptor reads it, so any FTSP11 client can make one. */
    @Test
    void isStandardFtsp11() throws IOException {
        byte[] sender = key(), dealer = key();
        byte[] request = "{\"nonce\":5}".getBytes(StandardCharsets.UTF_8);
        byte[] file = "the file".getBytes(StandardCharsets.UTF_8);
        byte[] body = encode(sender, pub(dealer), request, file);

        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        byte[] headerJson = new byte[in.readInt()];
        in.readFully(headerJson);
        byte[] cipher = in.readAllBytes();
        Map<?, ?> header = new Gson().fromJson(new String(headerJson, StandardCharsets.UTF_8), Map.class);

        CryptoDataByte c = new CryptoDataByte();
        c.setType(EncryptType.AsyTwoWay);
        c.setAlg(EncryptedUpload.ALG);
        c.setPubkeyA(Hex.fromHex((String) header.get("pubkeyA")));
        c.setPubkeyB(Hex.fromHex((String) header.get("pubkeyB")));
        c.setIv(Hex.fromHex((String) header.get("iv")));
        c.setCipher(cipher);
        c.setPrikeyB(dealer);
        new Decryptor().decrypt(c);
        assertEquals(0, c.getCode(), c.getMessage());

        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        new DataOutputStream(expected).writeInt(request.length);
        expected.write(request);
        expected.write(file);
        assertArrayEquals(expected.toByteArray(), c.getData());
    }
}
