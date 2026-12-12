package Mycoins;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import config.Settings;

import java.math.BigInteger;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Ethereum transaction history (ETH, and the USDT/USDC ERC-20 tokens) fetched from Etherscan v2
 * on the client's behalf, for MyCoins users whose network cannot reach Etherscan directly.
 *
 * <p>The server uses its own Etherscan API key: setting {@value #KEY_ETHERSCAN_API_KEY} in the
 * server's settingMap, or else the {@value #ENV_ETHERSCAN_API_KEY} environment variable.
 * Clients never send theirs.</p>
 *
 * <p>Each item has the same fields as the FCH history ({@code txid, direction, value, fee, time,
 * height, confirmations}) plus {@code from} and {@code to}. {@code value} and {@code fee} are
 * decimal strings in the coin's smallest unit (wei, or the token's base unit): they can exceed
 * a long.</p>
 */
final class EtherscanHistory {

    static final String KEY_ETHERSCAN_API_KEY = "etherscanApiKey";
    static final String ENV_ETHERSCAN_API_KEY = "ETHERSCAN_API_KEY";

    private static final String ETHERSCAN_URL = "https://api.etherscan.io/v2/api";
    private static final String CHAIN_ID_MAINNET = "1";
    static final int PAGE_SIZE = 20;
    private static final int MAX_PAGE = 500; // Etherscan caps page * offset at 10,000

    private static final Map<String, String> TOKEN_CONTRACTS = Map.of(
            "USDT", "0xdac17f958d2ee523a2206206994597c13d831ec7",
            "USDC", "0xa0b86991c6218b36c1d19d4a2e9eb0ce3606eb48");

    private static final Pattern ETH_ADDRESS = Pattern.compile("^0x[0-9a-fA-F]{40}$");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private EtherscanHistory() {}

    /** Whether this class serves {@code coin}. */
    static boolean supports(String coin) {
        if (coin == null) return false;
        String c = coin.toUpperCase(Locale.ROOT);
        return c.equals("ETH") || TOKEN_CONTRACTS.containsKey(c);
    }

    /**
     * One page of history, newest first.
     *
     * @param page 1-based page number; null or blank means 1
     */
    static List<Map<String, Object>> fetch(Settings settings, String coin, String address, String page)
            throws Exception {
        String apiKey = apiKey(settings);
        if (apiKey == null) {
            throw new CommonApiBase.ApiException(1020,
                    "ETH history is not configured on this server.");
        }
        if (address == null || !ETH_ADDRESS.matcher(address).matches()) {
            throw new CommonApiBase.ApiException(1013, "Invalid Ethereum address: " + address);
        }
        int pageNum = parsePage(page);

        String c = coin.toUpperCase(Locale.ROOT);
        String contract = TOKEN_CONTRACTS.get(c);

        Map<String, String> q = new HashMap<>();
        q.put("chainid", CHAIN_ID_MAINNET);
        q.put("module", "account");
        q.put("action", contract == null ? "txlist" : "tokentx");
        q.put("address", address);
        if (contract != null) q.put("contractaddress", contract);
        q.put("sort", "desc");
        q.put("page", String.valueOf(pageNum));
        q.put("offset", String.valueOf(PAGE_SIZE));
        q.put("apikey", apiKey);

        JsonObject json = get(q);
        String status = str(json, "status");
        JsonElement result = json.get("result");

        if (!"1".equals(status) || result == null || !result.isJsonArray()) {
            String msg = result != null && result.isJsonPrimitive() ? result.getAsString() : str(json, "message");
            if (msg != null && msg.toLowerCase(Locale.ROOT).contains("no transactions found")) {
                return new ArrayList<>();
            }
            // Never echo the server's key back to the client.
            String safe = msg == null ? "unknown error" : msg.replace(apiKey, "***");
            System.out.println("[EtherscanHistory] Etherscan error for " + c + ": " + safe);
            throw new CommonApiBase.ApiException(1020, "Etherscan: " + safe);
        }

        String self = address.toLowerCase(Locale.ROOT);
        List<Map<String, Object>> out = new ArrayList<>();
        for (JsonElement el : (JsonArray) result) {
            if (!el.isJsonObject()) continue;
            JsonObject tx = el.getAsJsonObject();
            String from = lower(str(tx, "from"));
            String to = lower(str(tx, "to"));

            Map<String, Object> m = new HashMap<>();
            m.put("txid", str(tx, "hash"));
            m.put("from", from);
            m.put("to", to);
            m.put("direction", self.equals(to) ? "in" : "out");
            m.put("value", nonNegInt(str(tx, "value")).toString());
            BigInteger fee = nonNegInt(str(tx, "gasUsed")).multiply(nonNegInt(str(tx, "gasPrice")));
            m.put("fee", fee.toString());
            m.put("time", parseLong(str(tx, "timeStamp")));
            m.put("height", parseLong(str(tx, "blockNumber")));
            Long conf = parseLong(str(tx, "confirmations"));
            m.put("confirmations", conf == null ? 0L : conf);
            out.add(m);
        }
        return out;
    }

    private static String apiKey(Settings settings) {
        Object v = settings == null || settings.getSettingMap() == null
                ? null : settings.getSettingMap().get(KEY_ETHERSCAN_API_KEY);
        String key = v == null ? null : v.toString().trim();
        if (key == null || key.isEmpty()) {
            key = System.getenv(ENV_ETHERSCAN_API_KEY);
            key = key == null ? null : key.trim();
        }
        return key == null || key.isEmpty() ? null : key;
    }

    private static int parsePage(String page) throws CommonApiBase.ApiException {
        if (page == null || page.isBlank()) return 1;
        try {
            int p = Integer.parseInt(page.trim());
            if (p >= 1 && p <= MAX_PAGE) return p;
        } catch (NumberFormatException ignore) {
        }
        throw new CommonApiBase.ApiException(1013, "Invalid page: " + page);
    }

    private static JsonObject get(Map<String, String> query) throws Exception {
        StringBuilder url = new StringBuilder(ETHERSCAN_URL).append('?');
        boolean first = true;
        for (Map.Entry<String, String> e : query.entrySet()) {
            if (!first) url.append('&');
            first = false;
            url.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)).append('=')
                    .append(URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8));
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(url.toString()))
                // Below the MyCoins client's 15 s request timeout, so the client gets
                // this server's error instead of a bare timeout of its own.
                .timeout(Duration.ofSeconds(10))
                .header("Accept", "application/json")
                .GET()
                .build();
        HttpResponse<String> resp;
        try {
            resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        } catch (java.net.http.HttpTimeoutException e) {
            throw new CommonApiBase.ApiException(1020, "Etherscan did not respond in time.");
        } catch (java.io.IOException e) {
            throw new CommonApiBase.ApiException(1020, "Cannot reach Etherscan: " + e.getMessage());
        }
        if (resp.statusCode() != 200) {
            throw new CommonApiBase.ApiException(1020, "Etherscan HTTP " + resp.statusCode());
        }
        JsonElement parsed = JsonParser.parseString(resp.body());
        if (!parsed.isJsonObject()) throw new CommonApiBase.ApiException(1020, "Etherscan: unexpected reply");
        return parsed.getAsJsonObject();
    }

    private static String str(JsonObject o, String field) {
        JsonElement e = o.get(field);
        return e == null || e.isJsonNull() ? null : e.getAsString();
    }

    private static String lower(String s) {
        return s == null ? null : s.toLowerCase(Locale.ROOT);
    }

    private static BigInteger nonNegInt(String s) {
        if (s == null || s.isEmpty()) return BigInteger.ZERO;
        try {
            BigInteger v = new BigInteger(s.trim());
            return v.signum() < 0 ? BigInteger.ZERO : v;
        } catch (NumberFormatException e) {
            return BigInteger.ZERO;
        }
    }

    private static Long parseLong(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
