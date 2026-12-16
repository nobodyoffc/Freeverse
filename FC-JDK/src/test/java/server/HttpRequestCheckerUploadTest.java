package server;

import config.Settings;
import core.crypto.CryptoDataByte;
import core.crypto.Decryptor;
import core.crypto.EncryptedUpload;
import core.crypto.KeyTools;
import data.apipData.RequestBody;
import data.feipData.Service;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import managers.Manager;
import managers.NonceManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import utils.JsonUtils;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

/** The server side of an encrypted upload: identity, nonce, time, and encrypted error replies. */
class HttpRequestCheckerUploadTest {
    private final SecureRandom random = new SecureRandom();
    private byte[] dealer, sender;
    private Settings settings;
    private final Set<Integer> usedNonces = new HashSet<>();

    @BeforeEach
    void setUp() {
        dealer = new byte[32];
        sender = new byte[32];
        random.nextBytes(dealer);
        random.nextBytes(sender);

        settings = mock(Settings.class);
        Map<String, Object> settingMap = new HashMap<>();
        settingMap.put(Settings.WINDOW_TIME, 300_000L);
        settingMap.put(Settings.FORBID_FREE_API, false);
        when(settings.getSettingMap()).thenReturn(settingMap);
        when(settings.getSid()).thenReturn("testsid");
        when(settings.decryptPrikey()).thenAnswer(i -> dealer.clone());
        when(settings.getService()).thenReturn(mock(Service.class));
        data.fchData.Block best = new data.fchData.Block();
        best.setHeight(100L);
        best.setId("00");
        when(settings.getBestBlock()).thenReturn(best);

        NonceManager nonces = mock(NonceManager.class);
        when(nonces.isBadNonce(any())).thenAnswer(i -> usedNonces.contains((Integer) i.getArgument(0)));
        when(nonces.useNonce(any())).thenAnswer(i -> usedNonces.add((Integer) i.getArgument(0)));
        doReturn(nonces).when(settings).getManager(Manager.ManagerType.NONCE);
        managers.AccountManager accounts = mock(managers.AccountManager.class);
        when(accounts.getMainFid()).thenReturn("FdealerMainFid");
        when(accounts.userSpend(any(), any(), any(), any())).thenReturn(0L);
        doReturn(accounts).when(settings).getManager(Manager.ManagerType.ACCOUNT);
    }

    private byte[] upload(long time, int nonce, byte[] file) throws IOException {
        RequestBody rb = new RequestBody("https://x/APIP/disk/put/v1", null);
        rb.setTime(time);
        rb.setNonce(nonce);
        byte[] json = JsonUtils.toJson(rb).getBytes(StandardCharsets.UTF_8);
        EncryptedUpload.Body body = EncryptedUpload.prepare(sender, KeyTools.prikeyToPubkey(dealer), json, file.length);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        body.writeTo(new ByteArrayInputStream(file), out);
        return out.toByteArray();
    }

    private record Result(EncryptedUpload.Opened opened, HttpRequestChecker checker, String reply) {}

    private Result check(byte[] body) throws IOException {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURL()).thenReturn(new StringBuffer("https://x/APIP/disk/put/v1"));
        ByteArrayInputStream in = new ByteArrayInputStream(body);
        when(request.getInputStream()).thenReturn(new ServletInputStream() {
            @Override public boolean isFinished() { return in.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener(ReadListener l) {}
            @Override public int read() { return in.read(); }
            @Override public int read(byte[] b, int off, int len) { return in.read(b, off, len); }
        });
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter written = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(written));

        HttpRequestChecker checker = new HttpRequestChecker(settings);
        EncryptedUpload.Opened opened = checker.checkEncryptedUpload(request, response);
        return new Result(opened, checker, written.toString());
    }

    /** Decrypts an encrypted reply with the sender's key and returns its code. */
    private int replyCode(String reply) {
        CryptoDataByte c = CryptoDataByte.fromJson(reply);
        c.setPrikeyA(sender);
        c.setPubkeyB(KeyTools.prikeyToPubkey(dealer));
        new Decryptor().decrypt(c);
        assertEquals(0, c.getCode(), "reply must decrypt: " + c.getMessage());
        Map<?, ?> m = JsonUtils.fromJson(new String(c.getData(), StandardCharsets.UTF_8), Map.class);
        return ((Number) m.get("code")).intValue();
    }

    @Test
    void goodUploadNamesTheSenderAndYieldsTheFile() throws IOException {
        byte[] file = new byte[100_000];
        random.nextBytes(file);
        Result r = check(upload(System.currentTimeMillis(), 42, file));

        assertNotNull(r.opened(), r.reply());
        assertEquals(KeyTools.pubkeyToFchAddr(KeyTools.prikeyToPubkey(sender)), r.checker().getFid());
        assertArrayEquals(file, r.opened().data.readAllBytes());
        assertTrue(usedNonces.contains(42));
    }

    @Test
    void reusedNonceIsRefusedWithAnEncryptedReply() throws IOException {
        assertNotNull(check(upload(System.currentTimeMillis(), 7, new byte[10])).opened());
        Result again = check(upload(System.currentTimeMillis(), 7, new byte[10]));
        assertNull(again.opened());
        assertEquals(1007, replyCode(again.reply()));
    }

    @Test
    void oldTimeIsRefused() throws IOException {
        Result r = check(upload(System.currentTimeMillis() - 3_600_000, 8, new byte[10]));
        assertNull(r.opened());
        assertEquals(1006, replyCode(r.reply()));
    }

    @Test
    void garbageGetsAPlain1029() throws IOException {
        Result r = check("not an upload at all".getBytes());
        assertNull(r.opened());
        Map<?, ?> m = JsonUtils.fromJson(r.reply(), Map.class);
        assertEquals(1029, ((Number) m.get("code")).intValue());
    }

    private HttpServletRequest plainRequest(byte[] body) throws IOException {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRequestURL()).thenReturn(new StringBuffer("https://x/APIP/disk/put/v1"));
        ByteArrayInputStream in = new ByteArrayInputStream(body);
        when(request.getInputStream()).thenReturn(new ServletInputStream() {
            @Override public boolean isFinished() { return in.available() == 0; }
            @Override public boolean isReady() { return true; }
            @Override public void setReadListener(ReadListener l) {}
            @Override public int read() { return in.read(); }
        });
        return request;
    }

    @Test
    void plainUploadIsOpenAndLeavesTheBodyUnread() throws IOException {
        HttpServletRequest request = plainRequest("the file".getBytes());
        HttpServletResponse response = mock(HttpServletResponse.class);
        assertTrue(new HttpRequestChecker(settings).checkRequestHttp(request, response, utils.http.AuthType.FC_SIGN_URL));
        assertEquals("the file", new String(request.getInputStream().readAllBytes()));
    }

    @Test
    void plainUploadGets1034WhenFreeApisAreForbidden() throws IOException {
        settings.getSettingMap().put(Settings.FORBID_FREE_API, true);
        HttpServletResponse response = mock(HttpServletResponse.class);
        StringWriter written = new StringWriter();
        when(response.getWriter()).thenReturn(new PrintWriter(written));
        assertFalse(new HttpRequestChecker(settings).checkRequestHttp(plainRequest("x".getBytes()), response, utils.http.AuthType.FC_SIGN_URL));
        Map<?, ?> m = JsonUtils.fromJson(written.toString(), Map.class);
        assertEquals(1034, ((Number) m.get("code")).intValue());
    }
}
