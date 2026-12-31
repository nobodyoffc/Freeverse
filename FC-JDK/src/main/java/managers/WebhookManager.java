package managers;

import data.apipData.Fcdsl;
import data.apipData.WebhookPushBody;
import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOrder;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import constants.CodeMessage;
import constants.Constants;
import constants.FieldNames;
import constants.IndicesNames;
import constants.Strings;

import core.crypto.Hash;
import data.feipData.ServiceType;
import db.LocalDB;
import data.fcData.FcEntity;
import data.fchData.Block;
import data.fchData.Cash;
import data.fchData.OpReturn;
import clients.NaSaClient.NaSaRpcClient;
import redis.clients.jedis.Jedis;
import redis.clients.jedis.JedisPool;
import utils.EsUtils;
import utils.FchUtils;
import utils.ObjectUtils;
import utils.http.AuthType;
import utils.http.HttpUtils;
import utils.http.RequestMethod;
import config.Settings;
import clients.ApipClient;

import org.apache.http.client.methods.CloseableHttpResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static constants.ApipApiNames.HOOK_NEW_CASH_BY_FIDS;
import static constants.ApipApiNames.HOOK_NEW_OP_RETURN_BY_FIDS;

public class WebhookManager extends Manager<WebhookManager.WebhookRequestBody> {
    private static final Logger log = LoggerFactory.getLogger(WebhookManager.class);
    /** Not the older "lastPushHeight": it moved on although nothing was pushed. */
    private static final String PUSHED_HEIGHT = "pushedHeight";
    /** The subscriptions that are behind it, with their own heights. */
    private static final String BEHIND_HEIGHTS = "behindHeights";
    private final String sid;
    private final String listenPath;
    private final ElasticsearchClient esClient;
    private final NaSaRpcClient nasaClient;
    private final ApipClient apipClient;
    private final JedisPool jedisPool;
    private AtomicBoolean running;
    private Map<String, Map<String, WebhookRequestBody>> methodFidEndpointInfoMapMap;
    private long bestHeight;

    public WebhookManager(Settings settings) {
        super(settings, ManagerType.WEBHOOK, LocalDB.SortType.UPDATE_ORDER, WebhookRequestBody.class,
               true, false);
        this.sid = settings.getSid();
        this.listenPath = (String) settings.getSettingMap().get(Settings.LISTEN_PATH);
        this.esClient = (ElasticsearchClient) settings.getClient(ServiceType.ES);
        this.nasaClient = (NaSaRpcClient) settings.getClient(ServiceType.NASA_RPC);
        this.apipClient = (ApipClient) settings.getClient(ServiceType.APIP);
        this.jedisPool = (JedisPool)settings.getClient(ServiceType.REDIS);
        this.running = new AtomicBoolean(false);
        this.methodFidEndpointInfoMapMap = new HashMap<>();
    }

    public void putWebhookRequestBody(String id, WebhookRequestBody item) {
        localDB.put(id, item);
    }

    public WebhookRequestBody getWebhookRequestBody(String id) {
        return localDB.get(id);
    }

    public void startPusherThread() {
        Thread pusherThread = new Thread(() -> {
            running = new AtomicBoolean(true);
            while (running.get()) {
                readMethodFidWebhookInfoMapMapFromDB();
                FchUtils.waitForChangeInDirectory(listenPath, running);
                try {
                    TimeUnit.SECONDS.sleep(3);
                    pushWebhookData();
                } catch (InterruptedException e) {
                    log.error("Pusher thread interrupted", e);
                }
            }
        });
        pusherThread.setDaemon(true);
        pusherThread.start();
    }

    /**
     * Push what is new since the last time. Nothing is pushed to anybody while the best height is unknown.
     * A subscription whose data could not be read keeps its own height, and gets the rest the next time.
     */
    public synchronized void pushWebhookData() {
        Long height = readBestHeight();
        if (height == null) {
            log.warn("No best height from APIP, ES or the node. Webhooks wait.");
            return;
        }
        bestHeight = height;
        checkSubscriptions();

        Object pushed = localDB.getMeta(PUSHED_HEIGHT);
        // The first time there is no history to send, and to charge for.
        long lastPushHeight = pushed == null ? bestHeight : Long.parseLong(pushed.toString());
        Map<String, Long> behind = readBehind();
        if (pushed != null && lastPushHeight >= bestHeight && behind.isEmpty()) return;

        localDB.putMeta(BEHIND_HEIGHTS, new Gson().toJson(pushWebhooks(lastPushHeight, behind)));
        // The best block can be lower after a rollback. What was pushed is not pushed again.
        localDB.putMeta(PUSHED_HEIGHT, String.valueOf(Math.max(lastPushHeight, bestHeight)));
    }

    private Map<String, Long> readBehind() {
        Object json = localDB.getMeta(BEHIND_HEIGHTS);
        if (json == null) return new HashMap<>();
        return new Gson().fromJson(json.toString(), new TypeToken<Map<String, Long>>() {}.getType());
    }

    // Subscription Management Methods
    public void subscribe(WebhookRequestBody webhookRequestBody) {
        try {
            String key = makeSubscriptionKey(webhookRequestBody.getMethod(), webhookRequestBody.getUserId());
            localDB.put(key, webhookRequestBody);
            
            // Save to ES
            esClient.index(i -> i
                .index(Settings.addSidBriefToName(sid, IndicesNames.WEBHOOK))
                .id(webhookRequestBody.getHookUserId())
                .document(webhookRequestBody)
            );
        } catch (Exception e) {
            log.error("Failed to save subscription", e);
        }
    }

    public void unsubscribe(WebhookRequestBody webhookInfo) {
        try {
            String key = makeSubscriptionKey(webhookInfo.getMethod(), webhookInfo.getUserId());
            localDB.remove(key);
            
            // Delete from ES
            esClient.delete(d -> d
                .index(IndicesNames.WEBHOOK)
                .id(webhookInfo.getHookUserId())
            );
        } catch (Exception e) {
            log.error("Failed to delete subscription", e);
        }
    }

    public WebhookRequestBody checkSubscription(String userId, String method) {
        String key = makeSubscriptionKey(method, userId);
        return localDB.get(key);
    }

    private String makeSubscriptionKey(String method, String userId) {
        return Settings.addSidBriefToName(sid, method) + ":" + userId;
    }

    private void checkSubscriptions() {
        readMethodFidWebhookInfoMapMapFromDB();
    }

    private void readMethodFidWebhookInfoMapMapFromDB() {
        Map<String, Map<String, WebhookRequestBody>> newMap = new HashMap<>();
        
        // Get all items from LevelDB
        Map<String, WebhookRequestBody> allItems = localDB.getItemMap();
        
        // Group them by method. The API stores a subscription under its hookUserId, which does not tell the method.
        for (Map.Entry<String, WebhookRequestBody> entry : allItems.entrySet()) {
            WebhookRequestBody webhookInfo = entry.getValue();
            if (webhookInfo.getMethod() == null) continue;
            newMap.computeIfAbsent(webhookInfo.getMethod(), k -> new HashMap<>())
                 .put(entry.getKey(), webhookInfo);
        }
        
        methodFidEndpointInfoMapMap = newMap;
    }

    /** Push to every subscription. Returns those that could not be read, with the height they are at. */
    private Map<String, Long> pushWebhooks(long lastPushHeight, Map<String, Long> behind) {
        Map<String, Long> failed = new HashMap<>();
        for (Map.Entry<String, Map<String, WebhookRequestBody>> entry : methodFidEndpointInfoMapMap.entrySet()) {
            String method = entry.getKey();
            for (Map.Entry<String, WebhookRequestBody> subscription : entry.getValue().entrySet()) {
                WebhookRequestBody webhookInfo = subscription.getValue();
                long sinceHeight = behind.getOrDefault(subscription.getKey(), lastPushHeight);
                if (sinceHeight >= bestHeight) continue;
                List<?> newData;
                try {
                    List<String> ids = getIds(webhookInfo);
                    if (ids == null || ids.isEmpty()) continue;
                    switch (method) {
                        case HOOK_NEW_CASH_BY_FIDS -> newData = getNewCashList(ids, sinceHeight);
                        case HOOK_NEW_OP_RETURN_BY_FIDS -> newData = getNewOpReturnList(ids, sinceHeight, null);
                        default -> {
                            log.warn("Unknown webhook method: {}", method);
                            continue;
                        }
                    }
                } catch (Exception e) {
                    log.error("Error reading new data for {}: {}", webhookInfo.getUserId(), e.getMessage());
                    newData = null;
                }
                if (newData == null) {
                    log.warn("No answer for the webhook of {}. Trying again from height {}.", webhookInfo.getUserId(), sinceHeight);
                    failed.put(subscription.getKey(), sinceHeight);
                    continue;
                }
                try {
                    pushDataList(webhookInfo, method, newData);
                } catch (Exception e) {
                    // Not again: the subscriber may be charged already.
                    log.error("Error pushing to {}: {}", webhookInfo.getUserId(), e.getMessage());
                }
            }
        }
        return failed;
    }

    private <T> void pushDataList(WebhookRequestBody webhookInfo, String method, List<T> dataList) {
        if (dataList == null || dataList.isEmpty() || webhookInfo.getEndpoint() == null) {
            return;
        }

        String subscriberPubkey = webhookInfo.getPubkey();
        if (subscriberPubkey == null) {
            log.error("No pubkey found for webhook subscriber {}. Skipping push.", webhookInfo.getUserId());
            return;
        }

        Gson gson = new Gson();
        String bestHeightStr = String.valueOf(bestHeight);

        // Build data payload and calculate cost
        Map<String, Object> dataMap = new HashMap<>();
        dataMap.put(FieldNames.BALANCE, null);
        dataMap.put(Strings.BEST_HEIGHT, bestHeightStr);
        dataMap.put(Strings.DATA, dataList);
        String dataStr = gson.toJson(dataMap);
        long length = dataStr.length();

        // Deduct balance via AccountManager
        AccountManager accountManager = (AccountManager) settings.getManager(ManagerType.ACCOUNT);
        Long newBalance = accountManager.userSpend(webhookInfo.getUserId(), method, length, null);

        if (newBalance != null && newBalance < -accountManager.getMinCredit()) {
            // Insufficient balance: send 1004 error and unsubscribe
            log.warn("Insufficient balance for webhook subscriber {}. Sending 1004 and unsubscribing.", webhookInfo.getUserId());
            pushInsufficientBalanceError(webhookInfo, method, bestHeightStr, accountManager);
            remove(webhookInfo.getHookUserId());
            return;
        }

        // Update balance in data
        dataMap.put(FieldNames.BALANCE, newBalance);
        dataStr = gson.toJson(dataMap);

        // Encrypt data with AsyTwoWay
        byte[] serverPrikey = settings.decryptPrikey();
        byte[] subscriberPubkeyBytes = utils.Hex.fromHex(subscriberPubkey);
        core.crypto.Encryptor encryptor = new core.crypto.Encryptor(data.fcData.AlgorithmId.FC_EccK1AesGcm256_No1_NrC7);
        core.crypto.CryptoDataByte encrypted = encryptor.encryptByAsyTwoWay(dataStr.getBytes(java.nio.charset.StandardCharsets.UTF_8), serverPrikey, subscriberPubkeyBytes);
        if (encrypted == null) {
            log.error("Failed to encrypt webhook push data for {}.", webhookInfo.getUserId());
            return;
        }

        WebhookPushBody pushBody = new WebhookPushBody();
        pushBody.setHookUserId(webhookInfo.getHookUserId());
        pushBody.setMethod(method);
        pushBody.setBestHeight(bestHeight);
        pushBody.setCode(CodeMessage.Code0Success);
        pushBody.setEncryptedData(encrypted.toJson());

        try {
            String jsonBody = gson.toJson(pushBody);
            Map<String, String> headers = new HashMap<>();
            headers.put("Content-Type", "application/json");
            try (CloseableHttpResponse response = HttpUtils.post(webhookInfo.getEndpoint(), headers, HttpUtils.BodyType.STRING, jsonBody.getBytes())) {
                if (response == null || response.getStatusLine().getStatusCode() != 200) {
                    log.error("Failed to push webhook data to {}: {}",
                            webhookInfo.getEndpoint(),
                            response == null ? "" : response.getStatusLine().getStatusCode());
                } else {
                    log.info("Pushed webhook data for {}", webhookInfo.getHookUserId());
                }
            }
        } catch (Exception e) {
            log.error("Error pushing webhook data: {}", e.getMessage());
        }
    }

    private void pushInsufficientBalanceError(WebhookRequestBody webhookInfo, String method, String bestHeightStr, AccountManager accountManager) {
        Gson gson = new Gson();
        String subscriberPubkey = webhookInfo.getPubkey();

        // Build error data and encrypt it
        Map<String, Object> errorData = new HashMap<>();
        errorData.put(FieldNames.BALANCE, accountManager.getUserBalance(webhookInfo.getUserId()));
        errorData.put(Strings.BEST_HEIGHT, bestHeightStr);
        String errorDataStr = gson.toJson(errorData);

        byte[] serverPrikey = settings.decryptPrikey();
        byte[] subscriberPubkeyBytes = utils.Hex.fromHex(subscriberPubkey);
        core.crypto.Encryptor encryptor = new core.crypto.Encryptor(data.fcData.AlgorithmId.FC_EccK1AesGcm256_No1_NrC7);
        core.crypto.CryptoDataByte encrypted = encryptor.encryptByAsyTwoWay(errorDataStr.getBytes(java.nio.charset.StandardCharsets.UTF_8), serverPrikey, subscriberPubkeyBytes);

        WebhookPushBody pushBody = new WebhookPushBody();
        pushBody.setHookUserId(webhookInfo.getHookUserId());
        pushBody.setMethod(method);
        pushBody.setBestHeight(bestHeight);
        pushBody.setCode(CodeMessage.Code1004InsufficientBalance);
        pushBody.setMessage(CodeMessage.Msg1004InsufficientBalance);
        if (encrypted != null) {
            pushBody.setEncryptedData(encrypted.toJson());
        }

        try {
            Map<String, String> headers = new HashMap<>();
            headers.put("Content-Type", "application/json");
            try (CloseableHttpResponse response = HttpUtils.post(webhookInfo.getEndpoint(), headers, HttpUtils.BodyType.STRING, gson.toJson(pushBody).getBytes())) {
                // Just log, don't fail
            }
        } catch (Exception e) {
            log.warn("Failed to send 1004 error to webhook endpoint: {}", e.getMessage());
        }
    }

    // Helper methods for getting new data. They return null if the data could not be read.
    private static List<String> getIds(WebhookRequestBody webhookInfo) {
        Map<String,Object> dataMap = ObjectUtils.objectToMap(webhookInfo.getData(),String.class, Object.class);
        if(dataMap==null)return null;
        return ObjectUtils.objectToList(dataMap.get(FieldNames.IDS),String.class);
    }

    private List<Cash> getNewCashList(List<String> idList, long sinceHeight) {
        List<Cash> cashList = CashManager.getAllCashListByFids(idList, true, sinceHeight, Constants.DEFAULT_DISPLAY_LIST_SIZE, null, null, apipClient, nasaClient, esClient);
        // A block that came after the best height was read belongs to the next push.
        if (cashList != null) {
            cashList = new ArrayList<>(cashList);
            cashList.removeIf(cash -> cash.getBirthHeight() != null && cash.getBirthHeight() > bestHeight);
        }
        return cashList;
    }

    private List<OpReturn> getNewOpReturnList(List<String> idList, Long sinceHeight,List<String> last) {
        List<OpReturn> opReturnList = new ArrayList<>();
        if(apipClient!=null){
            Fcdsl fcdsl = new Fcdsl();
            fcdsl.addSize(Constants.DEFAULT_DISPLAY_LIST_SIZE);
            fcdsl.addNewQuery().addNewTerms().addNewFields(FieldNames.SIGNER).addNewValues(idList.toArray(new String[0]));
            if(sinceHeight!=null){
                fcdsl.getQuery().addNewRange().addNewFields(FieldNames.HEIGHT).addGt(String.valueOf(sinceHeight));
            }
            if(last!=null){
                fcdsl.setAfter(last);
            }
            opReturnList = apipClient.opReturnSearch(fcdsl, RequestMethod.POST, AuthType.ENCRYPTED);
        }else if(esClient!=null){
            try {
                // Convert List<String> to List<FieldValue> for ES 8.8+ API
                List<FieldValue> lastFieldValues = null;
                if (last != null) {
                    lastFieldValues = new ArrayList<>();
                    for (String s : last) {
                        lastFieldValues.add(FieldValue.of(s));
                    }
                }
                opReturnList = EsUtils.getListByTermsSinceHeight(esClient, Settings.addSidBriefToName(sid, IndicesNames.OPRETURN), FieldNames.SIGNER, idList, sinceHeight, FieldNames.HEIGHT, SortOrder.Desc, OpReturn.class, lastFieldValues);
            } catch (IOException e) {
                log.error("Error getting op return list from es: {}", e.getMessage());
                return null;
            }
        }
        if (opReturnList != null) {
            opReturnList = new ArrayList<>(opReturnList);
            opReturnList.removeIf(opReturn -> opReturn.getHeight() != null && opReturn.getHeight() > bestHeight);
        }
        return opReturnList;
    }

    public void shutdown() {
        running.set(false);
    }

    /**
     * The best height of the source that also gives the data: APIP, then ES, then the node. ES is behind the node
     * until the parser has read a new block. Null if none of them answers.
     */
    private Long readBestHeight() {
        if (apipClient != null) {
            Long height = apipClient.bestHeight();
            if (height != null) return height;
        }
        if (esClient != null) {
            try {
                Block block = EsUtils.getBestBlock(esClient);
                if (block != null) return block.getHeight();
            } catch (Exception e) {
                log.error("Error getting the best block from es: {}", e.getMessage());
            }
        }
        // Ask the node: the height in the client is the one of the last time somebody asked.
        if (nasaClient != null && nasaClient.freshBestBlock()) return nasaClient.getBestHeight();
        return null;
    }

    public void checkForUpdates() {
        Long height = readBestHeight();
        if (height == null) return;
        bestHeight = height;
        
        Map<String, WebhookRequestBody> allItems = localDB.getItemMap();
        for (Map.Entry<String, WebhookRequestBody> entry : allItems.entrySet()) {
            String key = entry.getKey();
            if (!key.contains(":")) continue;
            
            String[] parts = key.split(":");
            if (parts.length != 2) continue;
            
            String method = parts[0];
            String userId = parts[1];
            WebhookRequestBody webhookInfo = entry.getValue();

            if (method.equals("NEW_CASH_BY_FIDS")) {
                List<Cash> newCashes = CashManager.getCashListFromApip(
                    userId, true, 50, null, null, bestHeight, apipClient);
                
                if (newCashes != null && !newCashes.isEmpty()) {
                    // Process new cashes here
                    // Update last processed height
                    localDB.put(key, webhookInfo);
                }
            }
            // Add other method handlers as needed
        }
    }

    public static class WebhookRequestBody extends FcEntity {
        private String hookUserId;
        private String userId;
        private String method;
        private String endpoint;
        private Object data;
        private String op;
        private String pubkey;

        public static String makeHookUserId(String sid, String newCashByFidsAPI, String userId) {
            return Hash.sha256x2(sid+newCashByFidsAPI+userId);
        }

        public String makeHookUserId(String sid) {
            this.hookUserId = Hash.sha256x2(sid+method+userId);
            return this.hookUserId;
        }

        public String getOp() {
            return op;
        }

        public void setOp(String op) {
            this.op = op;
        }

        public String getHookUserId() {
            return hookUserId;
        }

        public void setHookUserId(String hookUserId) {
            this.hookUserId = hookUserId;
        }

        public String getUserId() {
            return userId;
        }

        public void setUserId(String userId) {
            this.userId = userId;
        }

        public String getEndpoint() {
            return endpoint;
        }

        public void setEndpoint(String endpoint) {
            this.endpoint = endpoint;
        }

        public Object getData() {
            return data;
        }

        public void setData(Object data) {
            this.data = data;
        }

        public String getMethod() {
            return method;
        }

        public void setMethod(String method) {
            this.method = method;
        }

        public String getPubkey() {
            return pubkey;
        }

        public void setPubkey(String pubkey) {
            this.pubkey = pubkey;
        }
    }
}