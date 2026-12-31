package clients.NaSaClient;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import core.crypto.KeyTools;
import core.fch.Wallet;
import data.fcData.ReplyBody;
import data.fchData.Cash;
import fapi.rpc.RpcOperationService;
import managers.CashManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import utils.Hex;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/** Spendable cashes and the fee rate, from a node with `listcashes` and from one without it. */
public class ListCashesTest {
    private static final byte[] KEY = new byte[32];
    static { Arrays.fill(KEY, (byte) 7); }
    private static final byte[] OTHER_KEY = new byte[32];
    static { Arrays.fill(OTHER_KEY, (byte) 8); }
    private static final String FID = KeyTools.prikeyToFid(KEY);

    private final Map<String, Function<JsonArray, Object>> methods = new HashMap<>();
    private final List<String> calls = Collections.synchronizedList(new ArrayList<>());
    private HttpServer server;
    private NaSaRpcClient node;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            JsonObject request = JsonParser.parseString(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            String method = request.get("method").getAsString();
            JsonArray params = request.get("params") instanceof JsonArray a ? a : new JsonArray();
            calls.add(method + params);
            Function<JsonArray, Object> f = methods.get(method);
            Object result = f == null ? new RpcError(-32601, "Method not found") : f.apply(params);
            Map<String, Object> reply = new HashMap<>();
            reply.put(result instanceof RpcError ? "error" : "result", result);
            byte[] body = new Gson().toJson(reply).getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(result instanceof RpcError ? 500 : 200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        node = new NaSaRpcClient("http://127.0.0.1:" + server.getAddress().getPort(), "u", "p");
        methods.put("getblockchaininfo", p -> Map.of("blocks", 101, "bestblockhash", "aa"));
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private record RpcError(int code, String message) {}

    private static String id(int n) {
        return String.format("%064x", n);
    }

    private static Map<String, Object> cash(int n, long value, Object... changes) {
        Map<String, Object> c = new HashMap<>(Map.of("id", id(n), "owner", FID, "value", value, "lockScript", "76a9", "coinbase", false,
                "birthTxId", id(1000 + n), "birthIndex", 0, "birthHeight", 50, "cd", 3));
        c.putAll(Map.of("birthBlockId", "bb", "birthTime", 1_600_000_000, "confirmations", 52, "mature", true));
        for (int i = 0; i < changes.length; i += 2) c.put((String) changes[i], changes[i + 1]);
        return c;
    }

    private static Map<String, Object> page(String block, String next, List<Map<String, Object>> cashes) {
        Map<String, Object> p = new HashMap<>(Map.of("cashes", cashes, "bestBlockId", block, "bestHeight", 101));
        p.put("next", next);
        return p;
    }

    /** A transaction with one input, signed by the owner of `key`. */
    private static Object txSignedBy(byte[] key) {
        byte[] sig = new byte[65];
        String script = "41" + Hex.toHex(sig) + "21" + Hex.toHex(KeyTools.prikeyToPubkey(key));
        return Map.of("vin", List.of(Map.of("scriptSig", Map.of("hex", script))));
    }

    private static List<String> ids(List<Cash> cashes) {
        return cashes.stream().map(Cash::getId).toList();
    }

    @Test
    void everyFieldArrives() throws Exception {
        methods.put("listcashes", p -> page("b", null, List.of(cash(1, 2_525_303_131_270L, "coinbase", true))));
        Cash c = node.listCashes(FID, 1).get(0);
        assertEquals(id(1), c.getId());
        assertEquals(FID, c.getOwner());
        assertEquals(2_525_303_131_270L, c.getValue());
        assertEquals("76a9", c.getLockScript());
        assertEquals(id(1001), c.getBirthTxId());
        assertEquals(0, c.getBirthIndex());
        assertEquals(50L, c.getBirthHeight());
        assertEquals(1_600_000_000L, c.getBirthTime());
        assertEquals(3L, c.getCd());
        assertTrue(c.isValid());
    }

    @Test
    void readsAllPages() throws Exception {
        methods.put("listcashes", p -> p.get(2) instanceof JsonNull
                ? page("b", id(2), List.of(cash(1, 10), cash(2, 20)))
                : page("b", null, List.of(cash(3, 30))));
        assertEquals(List.of(id(1), id(2), id(3)), ids(node.listCashes(FID, 1)));
        assertEquals("listcashes[\"" + FID + "\",1000,\"" + id(2) + "\",false]", calls.get(1));
    }

    @Test
    void startsAgainWhenABlockCameBetweenPages() throws Exception {
        methods.put("listcashes", p -> {
            if (calls.size() == 1) return page("old", id(1), List.of(cash(1, 10)));
            // Cash 1 was spent by the new block.
            return p.get(2) instanceof JsonNull ? page("new", id(2), List.of(cash(2, 20))) : page("new", null, List.of(cash(3, 30)));
        });
        assertEquals(List.of(id(2), id(3)), ids(node.listCashes(FID, 1)));
    }

    @Test
    void leavesOutWhatCannotBeSpentSafely() throws Exception {
        methods.put("listcashes", p -> page("b", null, List.of(cash(1, 10), cash(2, 20, "mature", false), cash(3, 30, "mempoolSpendTxId", id(9)),
                cash(4, 40, "confirmations", 0, "birthHeight", null), cash(5, 50, "confirmations", 0, "birthHeight", null))));
        methods.put("getrawtransaction", p -> txSignedBy(p.get(0).getAsString().equals(id(1004)) ? KEY : OTHER_KEY));
        List<Cash> cashes = node.listCashes(FID, 0);
        assertEquals(List.of(id(1), id(4)), ids(cashes), "4 is our own change, 5 was sent by somebody else");
        assertNull(cashes.get(1).getBirthHeight());
    }

    @Test
    void countsConfirmations() throws Exception {
        methods.put("listcashes", p -> page("b", null, List.of(cash(1, 10, "confirmations", 5), cash(2, 20, "confirmations", 6))));
        assertEquals(List.of(id(2)), ids(node.listCashes(FID, 6)));
    }

    @Test
    void anotherErrorIsNotAMissingMethod() {
        methods.put("listcashes", p -> new RpcError(-1, "The node has no index of owners. Start it with -cashindex"));
        assertTrue(assertThrows(IOException.class, () -> node.listCashes(FID, 1)).getMessage().contains("-cashindex"));
        ReplyBody reply = CashManager.getCashListFromNasaNode(FID, null, true, node);
        assertNotEquals(0, reply.getCode());
        assertTrue(calls.stream().noneMatch(c -> c.startsWith("listunspent")));
    }

    @Test
    void aNodeWithoutListcashesIsAskedForTheAddressOnly() {
        methods.put("listunspent", p -> List.of(Map.of("txid", id(1), "vout", 0, "address", FID, "scriptPubKey", "76a9", "amount", 1.5, "confirmations", 2)));
        ReplyBody reply = CashManager.getCashListFromNasaNode(FID, null, true, node);
        assertEquals(0, reply.getCode());
        assertEquals(150_000_000L, ((List<Cash>) reply.getData()).get(0).getValue());
        String call = calls.stream().filter(c -> c.startsWith("listunspent")).findFirst().orElseThrow();
        assertTrue(call.startsWith("listunspent[1,999999999,[\"" + FID + "\"],true"), call);
    }

    @Test
    void feeRate() {
        assertNull(node.feeRate());
        methods.put("getmempoolinfo", p -> Map.of("mempoolminfee", 0.00002));
        assertEquals(0.00002, node.feeRate());
        methods.put("estimatefee", p -> p.isEmpty() ? (Object) 0.00003 : new RpcError(-32, "estimatefee with the nblocks argument is no longer supported"));
        assertEquals(0.00003, node.feeRate());
        methods.put("estimatefee", p -> -1);
        assertEquals(0.00002, node.feeRate());
        methods.put("getmempoolinfo", p -> Map.of("mempoolminfee", 0.000001));
        assertEquals(0.00001, node.feeRate(), "not below the minimum of the network");
    }

    @Test
    void aWalletCanSpendItsUnconfirmedChange() {
        String lock = "76a914" + Hex.toHex(KeyTools.addrToHash160(FID)) + "88ac";
        methods.put("listcashes", p -> page("b", null, List.of(cash(4, 300_000_000L, "confirmations", 0, "birthHeight", null, "lockScript", lock))));
        methods.put("getrawtransaction", p -> txSignedBy(KEY));
        String tx = Wallet.makeTx(KEY, null, new ArrayList<>(List.of(new Cash(KeyTools.prikeyToFid(OTHER_KEY), 1.0))), null, 0, 100, null, null, node);
        assertNotNull(tx);
        // The input is named by its transaction, with the bytes in reverse.
        assertTrue(tx.contains(Hex.toHex(reverse(Hex.fromHex(id(1004))))), tx);
    }

    @Test
    void theHeightIsTheOneOfTheList() throws Exception {
        // A block came right after the list.
        methods.put("getblockchaininfo", p -> Map.of("blocks", 102, "bestblockhash", "cc"));
        methods.put("listcashes", p -> page("b", null, List.of(cash(1, 10))));
        assertEquals(0, CashManager.getCashListFromNasaNode(FID, null, true, node).getCode());
        assertEquals(101, node.getBestHeight());
        assertEquals("b", node.getBestBlockId());
        node.freshBestBlock();
        assertEquals(102, node.getBestHeight());
    }

    @Test
    void anOutputInTheBestBlockHasItsHeight() {
        methods.put("listunspent", p -> List.of(Map.of("txid", id(1), "vout", 0, "address", FID, "scriptPubKey", "76a9", "amount", 1.5, "confirmations", 1)));
        ReplyBody reply = CashManager.getCashListFromNasaNode(FID, null, true, node);
        assertEquals(101L, ((List<Cash>) reply.getData()).get(0).getBirthHeight());
    }

    @Test
    void feeRatesAsStrings() {
        methods.put("estimatefee", p -> "0.00003");
        assertEquals(0.00003, node.feeRate());
        methods.put("estimatefee", p -> "NaN");
        methods.put("getmempoolinfo", p -> Map.of("mempoolminfee", "0.00002"));
        assertEquals(0.00002, node.feeRate());
    }

    @Test
    void aSmartEstimateIsNotBelowTheMinimum() {
        RpcOperationService service = new RpcOperationService(node, null);
        methods.put("estimatesmartfee", p -> Map.of("feerate", 0.000001, "blocks", 3));
        assertEquals(0.00001, service.estimateFee(3).getData());
        methods.put("estimatesmartfee", p -> Map.of("feerate", 0.00004, "blocks", 3));
        assertEquals(0.00004, service.estimateFee(3).getData());
        methods.remove("estimatesmartfee");
        methods.put("estimatefee", p -> 0.00003);
        assertEquals(0.00003, service.estimateFee(3).getData());
    }

    @Test
    void anAddressGivenTwiceIsAskedOnce() {
        methods.put("listcashes", p -> page("aa", null, List.of(cash(1, 10))));
        assertEquals(List.of(id(1)), ids(byFids(null, FID, FID)));
    }

    private List<Cash> byFids(Long sinceHeight, String... fids) {
        return CashManager.getAllCashListByFids(List.of(fids), true, sinceHeight, 100, null, null, null, node, null);
    }

    @Test
    void severalAddressesAreListedAtTheSameBlock() {
        // The block "new" spends cash 1 of A and pays cash 2 to B. It comes after A was listed.
        String[] best = {"old"};
        methods.put("getblockchaininfo", p -> Map.of("blocks", best[0].equals("old") ? 101 : 102, "bestblockhash", best[0]));
        methods.put("listcashes", p -> {
            boolean a = p.get(0).getAsString().equals("A");
            Object result = page(best[0], null, best[0].equals("old") ? (a ? List.of(cash(1, 10)) : List.of())
                    : (a ? List.of() : List.of(cash(2, 10))));
            if (a) best[0] = "new";
            return result;
        });
        assertEquals(List.of(id(2)), ids(byFids(null, "A", "B")));
        assertEquals("new", node.getBestBlockId());
    }

    @Test
    void severalAddressesFromAWalletAreListedAtTheSameBlock() {
        String[] best = {"old"};
        methods.put("getblockchaininfo", p -> Map.of("blocks", 101, "bestblockhash", best[0]));
        methods.put("listunspent", p -> {
            boolean a = p.get(2).getAsJsonArray().get(0).getAsString().equals("A");
            boolean old = best[0].equals("old");
            if (!a) best[0] = "new";
            return a == old ? List.of(Map.of("txid", id(a ? 1 : 2), "vout", 0, "address", "x", "amount", 1, "confirmations", 1)) : List.of();
        });
        // B is asked while the block arrives, so the first answers do not fit together.
        List<Cash> cashes = byFids(null, "A", "B");
        assertEquals(List.of(id(2)), cashes.stream().map(Cash::getBirthTxId).toList());
    }

    @Test
    void oneFailedAddressFailsAll() {
        methods.put("listcashes", p -> p.get(0).getAsString().equals("A") ? page("aa", null, List.of(cash(1, 10))) : new RpcError(-5, "Invalid address"));
        assertNull(byFids(null, "A", "B"));
        methods.remove("getblockchaininfo");
        assertNull(byFids(null, "A"));
    }

    @Test
    void onlyCashesSinceAHeight() {
        methods.put("listcashes", p -> page("aa", null, List.of(cash(1, 10), cash(2, 20, "birthHeight", 51))));
        assertEquals(List.of(id(2)), ids(byFids(50L, FID)));
    }

    @Test
    void theNodeDecidesWhatIsMature() {
        String lock = "76a914" + Hex.toHex(KeyTools.addrToHash160(FID)) + "88ac";
        methods.put("listcashes", p -> page("b", null, List.of(cash(1, 300_000_000L, "coinbase", true, "lockScript", lock))));
        assertNotNull(Wallet.makeTx(KEY, null, new ArrayList<>(List.of(new Cash(KeyTools.prikeyToFid(OTHER_KEY), 1.0))), null, 0, 100, null, null, node));
    }

    private static byte[] reverse(byte[] b) {
        byte[] r = new byte[b.length];
        for (int i = 0; i < b.length; i++) r[i] = b[b.length - 1 - i];
        return r;
    }
}
