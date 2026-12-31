package managers;

import clients.NaSaClient.NaSaRpcClient;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import config.Configure;
import config.Settings;
import constants.ApipApiNames;
import core.crypto.CryptoDataByte;
import core.crypto.Decryptor;
import core.crypto.KeyTools;
import data.fcData.CidInfo;
import data.feipData.ServiceType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

/** What subscribers get, with only a node to ask. */
public class WebhookManagerTest {
    private static final byte[] SERVER_KEY = new byte[32];
    static { Arrays.fill(SERVER_KEY, (byte) 7); }
    private static final byte[] USER_KEY = new byte[32];
    static { Arrays.fill(USER_KEY, (byte) 8); }
    private static final String SID = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @TempDir
    Path dir;
    private HttpServer server;
    private String url;
    private Settings settings;
    private WebhookManager manager;
    private final AccountManager account = mock(AccountManager.class);

    private volatile long best = 100;
    /** Address to the birth heights of its cashes. */
    private final Map<String, List<Long>> chain = new HashMap<>();
    private final Set<String> broken = new HashSet<>();
    private volatile boolean nodeDown;
    /** Subscriber to the birth heights that were pushed. */
    private final Map<String, List<Long>> received = new HashMap<>();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/node", exchange -> {
            JsonObject request = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            JsonArray params = request.get("params") instanceof JsonArray a ? a : new JsonArray();
            Object result = null;
            if (!nodeDown) switch (request.get("method").getAsString()) {
                case "getblockchaininfo" -> result = Map.of("blocks", best, "bestblockhash", "b" + best);
                case "listcashes" -> {
                    String fid = params.get(0).getAsString();
                    if (!broken.contains(fid)) result = Map.of("cashes", cashes(fid), "bestHeight", best, "bestBlockId", "b" + best);
                }
                default -> { }
            }
            Map<String, Object> reply = result != null ? Map.of("result", result) : Map.of("error", Map.of("code", -28, "message", "Loading"));
            byte[] body = new Gson().toJson(reply).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(result != null ? 200 : 500, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/hook/", exchange -> {
            JsonObject push = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            CryptoDataByte plain = new Decryptor().decryptJsonByAsyTwoWay(push.get("encryptedData").getAsString(), USER_KEY, KeyTools.prikeyToPubkey(SERVER_KEY));
            List<Long> heights = received.computeIfAbsent(exchange.getRequestURI().getPath().substring(6), k -> new ArrayList<>());
            JsonParser.parseString(new String(plain.getData(), StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonArray("data")
                    .forEach(c -> heights.add(c.getAsJsonObject().get("birthHeight").getAsLong()));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();

        settings = mock(Settings.class);
        Configure config = mock(Configure.class);
        when(settings.getSid()).thenReturn(SID);
        when(settings.getMainFid()).thenReturn("F");
        when(settings.getConfig()).thenReturn(config);
        when(config.getMainCidInfoMap()).thenReturn(Map.of("F", new CidInfo()));
        when(settings.getDbDir()).thenReturn(dir.toString());
        when(settings.getSettingMap()).thenReturn(new HashMap<>());
        when(settings.getClient(ServiceType.NASA_RPC)).thenReturn(new NaSaRpcClient(url + "/node", "u", "p"));
        doReturn(account).when(settings).getManager(Manager.ManagerType.ACCOUNT);
        when(settings.decryptPrikey()).thenReturn(SERVER_KEY);
        when(account.userSpend(any(), any(), anyLong(), any())).thenReturn(1_000_000L);
        manager = new WebhookManager(settings);
    }

    @AfterEach
    void stop() {
        manager.close();
        server.stop(0);
    }

    private List<Map<String, Object>> cashes(String fid) {
        return chain.getOrDefault(fid, List.of()).stream().map(h -> {
            Map<String, Object> c = new HashMap<>(Map.of("id", fid + h, "owner", fid, "value", 1, "lockScript", "76a9", "birthTxId", "t" + h, "birthIndex", 0));
            c.putAll(Map.of("birthHeight", h, "birthTime", 1, "confirmations", best - h + 1, "mature", true));
            return c;
        }).toList();
    }

    /** As the API stores it. */
    private String subscribe(String user, String... fids) {
        WebhookManager.WebhookRequestBody body = new WebhookManager.WebhookRequestBody();
        body.setUserId(user);
        body.setMethod(ApipApiNames.HOOK_NEW_CASH_BY_FIDS);
        body.setEndpoint(url + "/hook/" + user);
        body.setPubkey(KeyTools.prikeyToPubkey(USER_KEY) == null ? null : utils.Hex.toHex(KeyTools.prikeyToPubkey(USER_KEY)));
        body.setData(Map.of("ids", List.of(fids)));
        String id = body.makeHookUserId(SID);
        manager.putWebhookRequestBody(id, body);
        return id;
    }

    private void block(String... paid) {
        best++;
        for (String fid : paid) chain.computeIfAbsent(fid, k -> new ArrayList<>()).add(best);
    }

    @Test
    void aNewBlockIsNoticedAndPushedOnce() {
        chain.put("A", new ArrayList<>(List.of(50L)));
        subscribe("u1", "A");
        manager.pushWebhookData();
        assertTrue(received.isEmpty(), "no history the first time");
        block("A");
        manager.pushWebhookData();
        manager.pushWebhookData();
        assertEquals(List.of(101L), received.get("u1"));
        block();
        block("A");
        manager.pushWebhookData();
        assertEquals(List.of(101L, 103L), received.get("u1"));
        verify(account, times(2)).userSpend(any(), any(), anyLong(), any());
    }

    @Test
    void aFailedQueryIsMadeUpForWithoutRepeatingTheOthers() {
        subscribe("u1", "A");
        subscribe("u2", "B");
        manager.pushWebhookData();
        block("A", "B");
        broken.add("B");
        manager.pushWebhookData();
        assertEquals(Map.of("u1", List.of(101L)), received);
        // Still at the same block: only B is asked for again.
        broken.clear();
        manager.pushWebhookData();
        assertEquals(Map.of("u1", List.of(101L), "u2", List.of(101L)), received);
        broken.add("B");
        block("A", "B");
        manager.pushWebhookData();
        block("A", "B");
        manager.pushWebhookData();
        broken.clear();
        manager.pushWebhookData();
        assertEquals(List.of(101L, 102L, 103L), received.get("u1"));
        assertEquals(List.of(101L, 102L, 103L), received.get("u2"));
    }

    @Test
    void theHeightsSurviveARestart() {
        subscribe("u1", "A");
        subscribe("u2", "B");
        manager.pushWebhookData();
        broken.add("B");
        block("A", "B");
        manager.pushWebhookData();
        manager.close();
        broken.clear();
        block("A", "B");
        manager = new WebhookManager(settings);
        manager.pushWebhookData();
        assertEquals(Map.of("u1", List.of(101L, 102L), "u2", List.of(101L, 102L)), received);
    }

    @Test
    void nothingIsLostWhileTheNodeIsDown() {
        subscribe("u1", "A");
        manager.pushWebhookData();
        nodeDown = true;
        block("A");
        manager.pushWebhookData();
        assertTrue(received.isEmpty());
        nodeDown = false;
        manager.pushWebhookData();
        assertEquals(List.of(101L), received.get("u1"));
    }

    @Test
    void anUnsubscribedOneGetsNothingMore() {
        String id = subscribe("u1", "A");
        manager.pushWebhookData();
        block("A");
        broken.add("A");
        manager.pushWebhookData();
        manager.remove(id);
        broken.clear();
        block("A");
        manager.pushWebhookData();
        assertTrue(received.isEmpty());
        // Back again: only what comes from now on, not from the height it was behind at.
        subscribe("u1", "A");
        block("A");
        manager.pushWebhookData();
        assertEquals(List.of(103L), received.get("u1"));
    }
}
