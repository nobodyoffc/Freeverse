package server;

import core.crypto.Decryptor;
import core.crypto.EncryptType;
import core.crypto.KeyTools;
import data.apipData.Fcdsl;
import data.apipData.RequestBody;
import config.Settings;
import com.google.gson.Gson;
import constants.CodeMessage;
import core.crypto.CryptoDataByte;
import data.fcData.ReplyBody;
import data.fcData.Signature;
import data.feipData.Service;
import managers.*;
import managers.Manager;
import org.jetbrains.annotations.Nullable;
import utils.Hex;
import utils.http.AuthType;
import utils.http.HttpUtils;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import data.feipData.ServiceType;
import data.fchData.Cash;

import static constants.Strings.*;
import static constants.Values.TRUE;
import static core.crypto.KeyTools.pubkeyToFchAddr;
import static utils.http.AuthType.*;
import static utils.http.HttpUtils.getApiNameFromUrl;
import static utils.http.HttpUtils.illegalUrl;

public class HttpRequestChecker {
    private String apiName;
    private RequestBody requestBody;
    private String fid;
    private String pubkey;
    private String via;
    private Boolean isFreeRequest;
    private ReplyBody replyBody;
    private Integer nonce;
    private AuthType authType;
    private final Settings settings;
    private final Service service;
    private final AccountManager accountHandler;
    private final NonceManager nonceHandler;
    private final long windowTime;

    /*
        1. is signed?
        2. is body stream?
        3. is free?

        1. native free: getService
        2. set free: get
        3. none free: post
         */
    public HttpRequestChecker(Settings settings) {
        this(settings,null);
    }
    public HttpRequestChecker(Settings settings, ReplyBody replyBody) {
        this.settings = settings;
        if(replyBody ==null)
            this.replyBody =new ReplyBody(settings);
        else this.replyBody = replyBody;

        this.accountHandler = (AccountManager) settings.getManager(Manager.ManagerType.ACCOUNT);
        this.nonceHandler = (NonceManager)settings.getManager(Manager.ManagerType.NONCE);
        this.service = settings.getService();
        Object windowTimeRaw = settings.getSettingMap().get(Settings.WINDOW_TIME);
        this.windowTime = ((Number) windowTimeRaw).longValue();

        this.replyBody.setRequestChecker(this);
    }


    public boolean checkRequestHttp(HttpServletRequest request, HttpServletResponse response, AuthType authType) {
        String sid = settings.getSid();
        this.authType = authType;

        String url = HttpUtils.getEntireUrl(request);
        if (illegalUrl(url)) {
            replyBody.replyHttp(CodeMessage.Code1016IllegalUrl, response);
            return false;
        }

        String apiNameFromUrl = getApiNameFromUrl(url);
        setApiName(apiNameFromUrl);

        boolean isForbidFreeApi = checkForbidFree();

        if (authType.equals(FREE)) {
            return checkFreeRequest(request, replyBody, url, response);
        }

        if(authType.equals(FC_SIGN_URL)|| authType.equals(FC_SIGN_BODY))
            return checkOpenRequest(request, response, authType, url, isForbidFreeApi);

        return checkEncryptedRequest(request, response, url, isForbidFreeApi);
    }

    /**
     * FC_SIGN_URL and FC_SIGN_BODY APIs: open to anyone, unless the server sets forbidFreeApi, when
     * only encrypted requests are answered. (They used to take a session-key signature; no server
     * creates sessions any more.) FC_SIGN_URL takes its query from the URL and leaves the body
     * alone, so an upload streams through untouched; FC_SIGN_BODY reads a plain JSON body.
     */
    private boolean checkOpenRequest(HttpServletRequest request, HttpServletResponse response, AuthType authType, String url, boolean isForbidFreeApi) {
        if (isForbidFreeApi) {
            replyBody.replyHttp(CodeMessage.Code1034EncryptedRequestRequired, response);
            return false;
        }
        setFreeRequest(true);
        RequestBody body = null;
        if (authType.equals(FC_SIGN_URL)) {
            body = new RequestBody();
            try {
                body.setFcdsl(Fcdsl.urlParamsToFcdsl(url));
            } catch (Exception e) {
                replyBody.replyOtherErrorHttp(e.getMessage(), response);
                return false;
            }
        } else {
            try {
                byte[] bytes = request.getInputStream().readAllBytes();
                if (bytes.length > 0)
                    body = new Gson().fromJson(new String(bytes, java.nio.charset.StandardCharsets.UTF_8), RequestBody.class);
            } catch (Exception ignore) {
            }
        }
        if (body == null) body = new RequestBody();
        if (body.getFcdsl() == null) body.setFcdsl(new Fcdsl());
        setRequestBody(body);
        if (body.getNonce() != null) {
            replyBody.setNonce(body.getNonce());
            this.nonce = body.getNonce();
        }
        if (body.getVia() != null) setVia(body.getVia());
        cleanupFcdslAfter();
        return true;
    }

    /**
     * Opens an encrypted upload ({@link core.crypto.EncryptedUpload}) and runs the checks of any
     * encrypted request on its request JSON: balance, nonce, time. The reply is encrypted back to
     * the uploader. The file is in the returned {@code data} stream, which throws at its end if the
     * body was changed on the way, so store from it in a way that discards the file on an exception.
     *
     * @return the opened upload, or null when a reply has already been sent.
     */
    public core.crypto.EncryptedUpload.Opened checkEncryptedUpload(HttpServletRequest request, HttpServletResponse response) {
        this.authType = FREE; // plain replies until the sender is known
        String url = HttpUtils.getEntireUrl(request);
        if (url != null) setApiName(getApiNameFromUrl(url));
        byte[] dealerPrikey = settings.decryptPrikey();
        if (dealerPrikey == null) {
            replyBody.replyHttp(CodeMessage.Code1020OtherError, "Failed to get dealer's private key.", response);
            return null;
        }

        core.crypto.EncryptedUpload.Opened opened;
        try {
            opened = core.crypto.EncryptedUpload.open(request.getInputStream(), dealerPrikey);
        } catch (core.crypto.EncryptedUpload.BadUploadException e) {
            replyBody.replyHttp(CodeMessage.Code1029FailedToDecrypt, e.getMessage(), response);
            return null;
        } catch (IOException e) {
            replyBody.replyHttp(CodeMessage.Code1020OtherError, "Failed to read the upload: " + e.getMessage(), response);
            return null;
        }

        // From here on the sender is known: replies are encrypted to it.
        this.authType = ENCRYPTED;
        setPubkey(Hex.toHex(opened.senderPubkey));
        setFid(KeyTools.pubkeyToFchAddr(opened.senderPubkey));

        RequestBody body;
        try {
            body = new Gson().fromJson(new String(opened.requestJson, java.nio.charset.StandardCharsets.UTF_8), RequestBody.class);
        } catch (Exception e) {
            body = null;
        }
        if (body == null) {
            replyBody.replyHttp(CodeMessage.Code1013BadRequest, "The request JSON of the upload is not valid.", response);
            return null;
        }
        setRequestBody(body);
        if (body.getNonce() != null) {
            replyBody.setNonce(body.getNonce());
            this.nonce = body.getNonce();
        }

        if (!validateBalanceAndNonce(fid, settings.getSid(), body.getNonce(), response)) return null;
        if (!validateUrlAndTime(request, body.getUrl(), null, body.getTime(), response, false)) return null;
        if (body.getVia() != null) setVia(body.getVia());
        if (!useNonce(body.getNonce(), response)) return null;
        return opened;
    }

    /** Whether this server refuses requests that don't say who sent them. */
    public boolean isForbidFreeApi() {
        Object v = settings.getSettingMap().get(Settings.FORBID_FREE_API);
        return v != null && String.valueOf(v).equalsIgnoreCase(TRUE);
    }

    private boolean useNonce(Integer nonce, HttpServletResponse response) {
        if (nonce == null) {
            replyBody.replyHttp(CodeMessage.Code1018NonceMissed, response);
            return false;
        }
        if (nonceHandler != null && !nonceHandler.useNonce(nonce)) {
            replyBody.replyHttp(CodeMessage.Code1007UsedNonce, response);
            return false;
        }
        return true;
    }

    private  boolean checkFreeRequest(HttpServletRequest request, ReplyBody replier, String url, HttpServletResponse response) {
        byte[] requestBodyBytes;
        setFreeRequest(true);

        try{
            Fcdsl fcdsl = Fcdsl.urlParamsToFcdsl(url);
            if (fcdsl != null) {
                RequestBody requestBody = new RequestBody();
                requestBody.setFcdsl(fcdsl);
                setRequestBody(requestBody);
            }else if(request.getInputStream()!=null){
                requestBodyBytes = request.getInputStream().readAllBytes();
                if (requestBodyBytes != null && requestBodyBytes.length>0) {
                    RequestBody requestBody = getRequestBody(requestBodyBytes, replier, response);
                    setRequestBody(requestBody);
                }
            }
        }catch (Exception ignore){}

        if(requestBody==null)
            setRequestBody(new RequestBody());

        if(requestBody.getFcdsl()==null)
            requestBody.setFcdsl(new Fcdsl());
        return true;
    }

    private boolean checkEncryptedRequest(HttpServletRequest request, HttpServletResponse response, String url, boolean isForbidFreeApi) {
        byte[] requestBodyBytes;
        try {
            requestBodyBytes = request.getInputStream().readAllBytes();
        } catch (IOException e) {
            replyBody.replyHttp(CodeMessage.Code1020OtherError, "Failed to read request body.", response);
            return false;
        }

        if (requestBodyBytes == null || requestBodyBytes.length == 0) {
            replyBody.replyHttp(CodeMessage.Code1003BodyMissed, response);
            return false;
        }

        // Parse request body as JSON string to CryptoDataByte
        String requestBodyJson = new String(requestBodyBytes);
        CryptoDataByte cryptoDataByte;
        try {
            cryptoDataByte = CryptoDataByte.fromJson(requestBodyJson);
        } catch (Exception e) {
            replyBody.replyHttp(CodeMessage.Code1013BadRequest, "Failed to parse request body as CryptoDataByte.", response);
            return false;
        }

        if (cryptoDataByte.getCipher()==null) {
            replyBody.replyHttp(CodeMessage.Code1013BadRequest, "Invalid CryptoDataByte format.", response);
            return false;
        }

        // Get the appropriate decryption key based on type
        byte[] decryptionKey = getDecryptionKey(cryptoDataByte, isForbidFreeApi, response);
        if (decryptionKey == null) return false; // getDecryptionKey has replied

        // Decrypt the CryptoDataByte to get RequestBody
        Decryptor decryptor = new Decryptor();
        cryptoDataByte.setPrikeyB(decryptionKey);
        decryptor.decrypt(cryptoDataByte);

        if (cryptoDataByte.getCode() != CodeMessage.Code0Success) {
            replyBody.replyHttp(CodeMessage.Code1029FailedToDecrypt, cryptoDataByte.getMessage(), response);
            return false;
        }
        switch (cryptoDataByte.getType()){
            case AsyTwoWay -> this.authType = AuthType.ENCRYPTED;
            case Symkey -> this.authType = ENCRYPTED;
        }


        // Parse decrypted data to RequestBody
        RequestBody requestBody = parseDecryptedRequestBody(cryptoDataByte, response);
        if (requestBody == null) return false;

        setRequestBody(requestBody);

        if (requestBody.getFcdsl() == null) {
            requestBody.setFcdsl(new Fcdsl());
        }

        // Set nonce for reply
        if (requestBody.getNonce() != null) {
            replyBody.setNonce(requestBody.getNonce());
            this.nonce = requestBody.getNonce();
        }

        // Perform additional checks
        String sid = settings.getSid();
        if(!validateBalanceAndNonce(fid, sid, requestBody.getNonce(), response)) return false;

        if(!validateUrlAndTime(request, requestBody.getUrl(), url, requestBody.getTime(), response, false)) return false;

        if (requestBody.getVia() != null) {
            setVia(requestBody.getVia());
        }

        if (!useNonce(requestBody.getNonce(), response)) return false;

        return true;
    }
    /**
     * Clean up empty 'after' field in FCDSL
     */
    private void cleanupFcdslAfter() {
        if(requestBody != null && requestBody.getFcdsl() != null && requestBody.getFcdsl().getAfter() != null) {
            if(requestBody.getFcdsl().getAfter().isEmpty())
                requestBody.getFcdsl().setAfter(null);
        }
    }

    /**
     * Validate balance and nonce. If balance is insufficient, search for valid cashes
     * to cover the minPayment and set them into replyBody.data.
     * @return true if validation passes, false otherwise
     */
    private boolean validateBalanceAndNonce(String fid, String sid, Integer nonce, HttpServletResponse response) {
        if (fid != null && accountHandler != null && accountHandler.isBadBalance(fid)) {
            String minPayment = service.getMinPayment();
            long amount = utils.FchUtils.coinToSatoshi(Double.parseDouble(minPayment));

            ElasticsearchClient esClient = (ElasticsearchClient) settings.getClient(ServiceType.ES);
            MempoolManager mempoolHandler = (MempoolManager) settings.getManager(Manager.ManagerType.MEMPOOL);

            CashManager.SearchResult<Cash> searchResult = CashManager.getValidCashes(
                    fid, amount, null, null, 1, 0, null, esClient, mempoolHandler);

            if (!searchResult.hasError() && searchResult.getData() != null && !searchResult.getData().isEmpty()) {
                List<Cash> cashList = searchResult.getData();
                Map<String, Object> data = new HashMap<>();
                data.put("msg", "Send at least " + minPayment + " F to " + service.getDealer() + " to buy the service #" + sid + ".");
                data.put("cashList", cashList);
                replyBody.replyHttp(CodeMessage.Code1004InsufficientBalance, data, response);
            } else {
                String data = "Send at least " + minPayment + " F to " + service.getDealer() + " to buy the service #" + sid
                        + ". No valid cashes found for " + fid + " to make the payment.";
                replyBody.replyHttp(CodeMessage.Code1004InsufficientBalance, data, response);
            }
            return false;
        }

        if (nonce != null && nonceHandler.isBadNonce(nonce)) {
            replyBody.replyHttp(CodeMessage.Code1007UsedNonce, response);
            return false;
        }

        return true;
    }

    /**
     * Validate URL and time
     * @return true if validation passes, false otherwise
     */
    private boolean validateUrlAndTime(HttpServletRequest request, String signedUrl, String requestUrl, Long time, HttpServletResponse response, boolean checkUrl) {
        if (checkUrl && signedUrl != null && isBadUrl(signedUrl, requestUrl)) {
            Map<String, String> dataMap = new HashMap<>();
            dataMap.put("requestedURL", request.getRequestURL().toString());
            dataMap.put("signedURL", signedUrl);
            replyBody.replyHttp(CodeMessage.Code1005UrlUnequal, dataMap, response);
            return false;
        }

        if (time != null && NonceManager.isBadTime(time, windowTime)) {
            Map<String, String> dataMap = new HashMap<>();
            dataMap.put(WINDOW_TIME, String.valueOf(windowTime));
            replyBody.replyHttp(CodeMessage.Code1006RequestTimeExpired, dataMap, response);
            return false;
        }

        return true;
    }

    /**
     * Get decryption key based on encryption type
     * @return decryption key bytes, or null if failed
     */
    private byte[] getDecryptionKey(CryptoDataByte cryptoDataByte, boolean isForbidFreeApi, HttpServletResponse response) {
        core.crypto.EncryptType encryptType = cryptoDataByte.getType();

        if (encryptType == null) {
            replyBody.replyHttp(CodeMessage.Code1020OtherError, "Encryption type is missing.", response);
            return null;
        }

        if (encryptType == core.crypto.EncryptType.Symkey) {
            // Symkey requests were encrypted with a session key; no server creates sessions any more.
            replyBody.replyHttp(CodeMessage.Code1029FailedToDecrypt, "Session-key (Symkey) requests are no longer supported. Encrypt to the dealer with AsyTwoWay.", response);
            return null;
        } else if (encryptType == core.crypto.EncryptType.AsyOneWay || encryptType == core.crypto.EncryptType.AsyTwoWay) {
            String dealerFid = service.getDealer();
            if (dealerFid == null) {
                replyBody.replyHttp(CodeMessage.Code1020OtherError, "Dealer FID is not configured.", response);
                return null;
            }

            if (settings == null) {
                replyBody.replyHttp(CodeMessage.Code1020OtherError, "Settings is not available.", response);
                return null;
            }

            byte[] decryptionKey = settings.decryptPrikey();
            if (decryptionKey == null) {
                replyBody.replyHttp(CodeMessage.Code1020OtherError, "Failed to get dealer's private key.", response);
                return null;
            }

            if(encryptType.equals(EncryptType.AsyTwoWay)) {
                byte[] pubkeyA = cryptoDataByte.getPubkeyA();
                if(pubkeyA != null) {
                    setPubkey(Hex.toHex(pubkeyA));
                    setFid(KeyTools.pubkeyToFchAddr(pubkeyA));
                } else {
                    replyBody.replyHttp(CodeMessage.Code1020OtherError, "Missing requester pubkey in the cipher.", response);
                    return null;
                }
            }
            return decryptionKey;
        } else {
            replyBody.replyHttp(CodeMessage.Code1020OtherError, "Unsupported encryption type: " + encryptType, response);
            return null;
        }
    }

    /**
     * Parse decrypted data to RequestBody
     * @return RequestBody or null if parsing failed
     */
    private RequestBody parseDecryptedRequestBody(CryptoDataByte decryptedData, HttpServletResponse response) {
        byte[] decryptedBytes = decryptedData.getData();
        if (decryptedBytes == null) {
            replyBody.replyHttp(CodeMessage.Code1020OtherError, "Decrypted data is null.", response);
            return null;
        }

        String decryptedJson = new String(decryptedBytes);
        RequestBody requestBody;
        try {
            requestBody = new Gson().fromJson(decryptedJson, RequestBody.class);
        } catch (Exception e) {
            replyBody.replyHttp(CodeMessage.Code1013BadRequest, "Failed to parse decrypted data as RequestBody.", response);
            return null;
        }

        if (requestBody == null) {
            replyBody.replyHttp(CodeMessage.Code1013BadRequest, "Invalid RequestBody format.", response);
            return null;
        }

        return requestBody;
    }

    private  Boolean checkForbidFree()   {
        try {
            boolean isForbidFreeApi = (boolean) settings.getSettingMap().get(Settings.FORBID_FREE_API);
            setFreeRequest(isForbidFreeApi);
            return isForbidFreeApi;
        }catch (Exception ignore){
            return false;
        }
    }

    @Nullable
    public  Map<String, String> checkOtherRequestHttp(HttpServletRequest request, HttpServletResponse response, AuthType authType) {
        boolean isOk = checkRequestHttp(request, response, authType);
        if (!isOk) {
            return null;
        }
        this.authType = authType;
        if (requestBody == null) {
            replyBody.replyHttp(CodeMessage.Code1003BodyMissed, response);
            return null;
        }
        Fcdsl fcdsl = requestBody.getFcdsl();
        if (fcdsl == null) {
            replyBody.replyOtherErrorHttp("The FCDSL is missed.", response);
            return null;
        }
        replyBody.setNonce(requestBody.getNonce());
        //Check API
        Map<String, String> other = requestBody.getFcdsl().getOther();
        if (other == null) {
            replyBody.replyOtherErrorHttp("The other parameter is missed. Check it.", response);
            return null;
        }
        return other;
    }

    private RequestBody getRequestBody(byte[] requestBodyBytes, ReplyBody replier, HttpServletResponse response) {
        String requestDataJson = new String(requestBodyBytes);
        RequestBody connectRequestBody;
        try {
            connectRequestBody = new Gson().fromJson(requestDataJson, RequestBody.class);
        }catch(Exception e){
            replier.replyHttp(CodeMessage.Code1013BadRequest, "Parsing request body wrong.",response);
            return null;
        }
        return connectRequestBody;
    }

    public boolean isBadUrl(String signedUrl, String requestUrl){
        return !requestUrl.equals(signedUrl);
    }

    public RequestBody getRequestBody() {
        return requestBody;
    }

    public void setRequestBody(RequestBody requestBody) {
        this.requestBody = requestBody;
    }

    public String getFid() {
        return fid;
    }

    public void setFid(String fid) {
        this.fid = fid;
    }

    public String getPubkey() {
        return pubkey;
    }

    public void setPubkey(String pubkey) {
        this.pubkey = pubkey;
    }

    public String getVia() {
        return via;
    }

    public void setVia(String via) {
        this.via = via;
    }

    public Boolean getFreeRequest() {
        return isFreeRequest;
    }

    public void setFreeRequest(Boolean freeRequest) {
        isFreeRequest = freeRequest;
    }

    public String getApiName() {
        return apiName;
    }

    public void setApiName(String apiName) {
        this.apiName = apiName;
    }

    public ReplyBody getReplyBody() {
        return replyBody;
    }

    public void setReplyBody(ReplyBody replyBody) {
        this.replyBody = replyBody;
    }

    public Integer getNonce() {
        return nonce;
    }

    public void setNonce(Integer nonce) {
        this.nonce = nonce;
    }

    public AuthType getAuthType() {
        return authType;
    }

    public void setAuthType(AuthType authType) {
        this.authType = authType;
    }
}
