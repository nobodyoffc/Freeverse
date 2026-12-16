package clients;

import core.crypto.CryptoDataByte;
import core.crypto.Encryptor;
import data.fcData.AlgorithmId;
import data.fcData.FcSession;
import data.fcData.ReplyBody;
import data.fcData.Signature;
import data.apipData.Fcdsl;
import data.apipData.RequestBody;
import data.apipData.SignInMode;
import core.fch.FchMainNetwork;
import com.google.common.hash.HashFunction;
import com.google.common.hash.Hasher;
import com.google.common.hash.Hashing;
import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import constants.Constants;
import constants.CodeMessage;
import constants.UpStrings;
import core.crypto.Hash;
import utils.Hex;
import utils.IdNameUtils;
import utils.JsonUtils;
import utils.StringUtils;
import utils.http.AuthType;
import org.apache.http.Header;
import org.apache.http.HttpEntity;
import org.apache.http.HttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.conn.HttpHostConnectException;
import org.apache.http.entity.ByteArrayEntity;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.InputStreamEntity;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;

import org.bitcoinj.core.ECKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.annotation.Nullable;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.HashMap;
import java.util.Map;

import static constants.FieldNames.MODE;
import static data.fcData.Signature.isGoodSha256Sign;
import static clients.ApipClientEvent.RequestBodyType.*;
import static constants.UpStrings.*;
import static utils.http.HttpUtils.CONTENT_TYPE;

public class ApipClientEvent {

    protected static final Logger log = LoggerFactory.getLogger(ApipClientEvent.class);
    protected ApiUrl apiUrl;
    protected Fcdsl fcdsl;
    protected Map<String, String> requestHeaderMap;
    protected Signature signatureOfRequest;
    protected Map<String,String>requestParamMap;
    protected RequestBody requestBody;
    protected RequestBodyType requestBodyType;
    protected String requestBodyStr;
    protected byte[] requestBodyBytes;
    protected Map<String, String> responseHeaderMap;
    protected ReplyBody responseBody;
    protected String responseBodyStr;
    protected String requestFileName;
    protected ResponseBodyType responseBodyType;
    protected String responseFileName;
    protected String responseFilePath;
    protected byte[] responseBodyBytes;
    protected Signature signatureOfResponse;
    protected HttpResponse httpResponse;
    protected AuthType authType;
    protected String via;
    protected Integer code;
    protected String message;
    protected byte[] sessionKey;
    protected byte[] myPrikey;
    protected String itsPubkey;

    public enum RequestBodyType {
        NONE,STRING,BYTES,FILE,FCDSL
    }
    public enum ResponseBodyType {
        FC_REPLY,BYTES,FILE,STRING
    }

    // Files at or above this size get a console progress indicator while uploading.
    private static final long UPLOAD_PROGRESS_THRESHOLD = 5 * 1024 * 1024;

    // Reports console progress as HttpClient drains the wrapped file stream into the request body.
    // Progress reflects bytes handed to the socket buffer, so it may reach 100% slightly before
    // the server acknowledges the request.
    private static class ProgressInputStream extends FilterInputStream {
        private final long totalBytes;
        private final String fileName;
        private long readBytes = 0;
        private int lastPercent = -1;

        ProgressInputStream(InputStream in, long totalBytes, String fileName) {
            super(in);
            this.totalBytes = totalBytes;
            this.fileName = fileName;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b != -1) count(1);
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) count(n);
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long skipped = super.skip(n);
            if (skipped > 0) count(skipped);
            return skipped;
        }

        private void count(long n) {
            readBytes += n;
            int percent = (int) (readBytes * 100 / totalBytes);
            if (percent != lastPercent) {
                lastPercent = percent;
                System.out.print("\rUploading " + fileName + ": " + percent + "% (" + readBytes + "/" + totalBytes + " bytes)");
                if (readBytes >= totalBytes) System.out.println();
                System.out.flush();
            }
        }
    }

    public ApipClientEvent() {
    }

    public ApipClientEvent(String urlHead, String urlTail, @Nullable Fcdsl fcdsl, String via){
        initiate(urlHead,
                urlTail,
                ApipClientEvent.RequestBodyType.FCDSL,
                fcdsl, null,null,null,null,
                ApipClientEvent.ResponseBodyType.STRING, null,null,
                AuthType.ENCRYPTED, null,
                via);
    }

    public ApipClientEvent(String urlHead, String urlTail,
                           RequestBodyType requestBodyType,
                           @Nullable Fcdsl fcdsl,
                           @Nullable String requestBodyStr,
                           @Nullable byte[] requestBodyBytes,
                           @Nullable Map<String,String>paramMap,
                           @Nullable String requestFileName,
                           ResponseBodyType responseBodyType,
                           @Nullable String responseFileName,
                           @Nullable String responseFilePath,
                           AuthType authType,
                           @Nullable byte[] authKey,
                           @Nullable String via) {
        initiate(urlHead, urlTail, requestBodyType, fcdsl, requestBodyStr, requestBodyBytes, paramMap,requestFileName,responseBodyType,responseFileName,responseFilePath, authType, authKey, via);
    }

    private void initiate(String urlHead, String urlTail, RequestBodyType requestBodyType, @Nullable Fcdsl fcdsl, @Nullable String requestBodyStr, @Nullable byte[] requestBodyBytes, @Nullable Map<String, String> paramMap, String requestFileName,
                          @Nullable ResponseBodyType responseBodyType, @Nullable String responseFileName, @Nullable String responseFilePath,
                          AuthType authType, @Nullable byte [] authKey, @Nullable String via) {
        boolean signUrl= AuthType.FC_SIGN_URL.equals(authType);
        apiUrl=new ApiUrl(urlHead, urlTail, paramMap,signUrl, via);
        this.requestBodyType = requestBodyType;
        this.responseBodyType = responseBodyType;
        this.requestFileName = requestFileName;
        this.responseFileName = responseFileName;
        this.responseFilePath = responseFilePath;
        this.authType = authType;
        this.via = via;
        if(this.requestHeaderMap==null)requestHeaderMap = new HashMap<>();
        switch (requestBodyType){
            case FCDSL -> {
                this.fcdsl = fcdsl;
                makeFcdslRequest(urlHead,apiUrl.getUrlTail(), via, fcdsl);
            }
            case STRING -> {
                this.requestBodyStr = requestBodyStr;
                if(requestBodyStr !=null)
                    this.requestBodyBytes = requestBodyStr.getBytes();
                else if (paramMap != null) {
                    requestBody = new RequestBody(apiUrl.getUrl(), via);
                    requestBody.setData(paramMap);
                    if(requestBody!=null)
                        this.requestBodyBytes = JsonUtils.toJson(requestBody).getBytes();
                    requestHeaderMap.put(CONTENT_TYPE, utils.http.ContentType.APPLICATION_JSON.getType());
                }
                requestHeaderMap.put("Content-Type", utils.http.ContentType.TEXT_PLAIN.toString());
            }
            case BYTES -> {
                this.requestBodyBytes = requestBodyBytes;
                requestHeaderMap.put("Content-Type", utils.http.ContentType.APPLICATION_OCTET_STREAM.toString());
            }
            case FILE -> {
                this.requestFileName = requestFileName;
                requestHeaderMap.put("Content-Type", utils.http.ContentType.APPLICATION_OCTET_STREAM.toString());
            }
            default -> {}
        }
    }

    public int checkResponse() {
        if (responseBody == null) {
            code = CodeMessage.Code3001ResponseIsNull;
            message = CodeMessage.Msg3001ResponseIsNull;
            return code;
        }

        if (responseBody.getCode() != 0) {
            code = responseBody.getCode();
            message = responseBody.getMessage();
            return code;
        }

        if (responseBody.getData() == null) {
            code = CodeMessage.Code3005ResponseDataIsNull;
            message = CodeMessage.Msg3005ResponseDataIsNull;
            return code;
        }
        return 0;
    }

    public void signInPost(String ver, @Nullable String via, byte[] priKey, @Nullable SignInMode mode){
        makeSignInRequest(via, mode);
        makeHeaderAsySign(priKey);
        post();
        if(responseBody!=null){
            code = responseBody.getCode();
            message = responseBody.getMessage();
        }else{
            code = 1020;
            message = "Failed to sign in.";
        }
    }

    public boolean get() {
        return get(null);
    }

    public boolean get(@Nullable byte[] authKey){
        this.sessionKey = authKey;

        if(responseBodyType==null)responseBodyType=ResponseBodyType.FC_REPLY;

        // GET requests are always FREE now; no session key is required.

        if (apiUrl.getUrl() == null) {
            code = CodeMessage.Code3004RequestUrlIsAbsent;
            message = CodeMessage.Msg3004RequestUrlIsAbsent;
            System.out.println(message);
            return false;
        }

        try(CloseableHttpClient httpClient = HttpClients.createDefault()) {
            HttpGet request = new HttpGet(apiUrl.getUrl());

            // add request headers
            if(requestHeaderMap!=null) {
                for (String head : requestHeaderMap.keySet()) {
                    request.addHeader(head, requestHeaderMap.get(head));
                }
            }
            //TODO
            System.out.println("Request Url GET: "+apiUrl.getUrl());
            try {
                httpResponse = httpClient.execute(request);
            }catch (HttpHostConnectException e){
                log.debug("Failed to connect "+apiUrl.getUrl()+". Check the URL.");
                code = CodeMessage.Code3001ResponseIsNull;
                message = CodeMessage.Msg3001ResponseIsNull;
                return false;
            }



            if(httpResponse==null){
                code= CodeMessage.Code3002GetRequestFailed;
                message = CodeMessage.Msg3002GetRequestFailed;
                return false;
            }

            parseResponseHeader();

            return makeReply(authKey);
        } catch (IOException e) {
//            log.error("Error when requesting post.", e);
            code = CodeMessage.Code3007ErrorWhenRequestingPost;
            message = CodeMessage.Msg3007ErrorWhenRequestingPost+":"+e.getMessage();
            return false;
        }
    }

    private boolean makeReply(byte[] sessionKey) throws IOException {
        switch (responseBodyType){
            case STRING ->{
                return makeStringReply(sessionKey);
            }
            case FC_REPLY ->{
                return makeFcReply(sessionKey);
            }
            case BYTES -> {
                return makeBytesReply(sessionKey);
            }
            case FILE -> {
                return makeFileReply(sessionKey);
            }
            default -> {
                return makeDefaultReply();
            }
        }
    }

    private boolean makeDefaultReply() {
        code = CodeMessage.Code1020OtherError;
        message = "ResponseBodyType is "+responseBodyType+".";
        return false;
    }

    private boolean decryptResponseIfNeeded() {
        // Check if decryption is needed
        if (authType == null ||
            !(authType.equals(AuthType.ENCRYPTED) ||
              authType.equals(AuthType.ENCRYPTED) ||
              authType.equals(AuthType.ENCRYPTED))) {
            return true; // No decryption needed
        }

        // Parse response as CryptoDataByte
        String responseJson = new String(responseBodyBytes);
        CryptoDataByte cryptoDataByte;
        try {
            cryptoDataByte = CryptoDataByte.fromJson(responseJson);
        } catch (Exception e) {
            code = CodeMessage.Code1020OtherError;
            message = "Failed to parse encrypted response as CryptoDataByte: " + e.getMessage();
            return false;
        }

        if (cryptoDataByte.getCipher() == null) {
            code = CodeMessage.Code1020OtherError;
            message = "Invalid encrypted response format.";
            return false;
        }

        // Determine decryption key based on authType
        core.crypto.Decryptor decryptor = new core.crypto.Decryptor();
        // Decrypt the response
        CryptoDataByte decryptedData = null;
        switch (authType) {

            case ENCRYPTED:
                if (this.myPrikey == null) {
                    code = CodeMessage.Code1033MissPrikey;
                    message = CodeMessage.Msg1033MissPrikey;
                    return false;
                }

                if (this.itsPubkey == null) {
                    code = CodeMessage.Code1001PubkeyMissed;
                    message = CodeMessage.Msg1001PubkeyMissed;
                    return false;
                }
                decryptedData = decryptor.decryptJsonByAsyTwoWay(responseJson,myPrikey,Hex.fromHex(itsPubkey));

                break;

            default:
                return true; // Should not reach here
        }

        if (decryptedData.getCode() != CodeMessage.Code0Success) {
            code = CodeMessage.Code1029FailedToDecrypt;
            message = "Failed to decrypt response: " + decryptedData.getMessage();
            return false;
        }

        // Replace responseBodyBytes with decrypted data
        byte[] decryptedBytes = decryptedData.getData();
        if (decryptedBytes == null) {
            code = CodeMessage.Code1020OtherError;
            message = "Decrypted response data is null.";
            return false;
        }

        responseBodyBytes = decryptedBytes;
        return true;
    }

    private boolean makeStringReply(byte[] sessionKey) throws IOException {
        responseBodyBytes = httpResponse.getEntity().getContent().readAllBytes();

        // Decrypt if needed
        if (!decryptResponseIfNeeded()) {
            return false;
        }

        responseBodyStr = new String(responseBodyBytes);
        code=0;
        return checkReplySign(sessionKey);
    }

    private boolean checkReplySign(byte[] sessionKey) {
        if(authType!= AuthType.FC_SIGN_BODY && authType!=AuthType.FC_SIGN_URL)
            return true;
        if (responseHeaderMap != null && responseHeaderMap.get(SIGN) != null) {
            if (sessionKey ==null || !checkResponseSign(sessionKey)) {
                code = CodeMessage.Code1008BadSign;
                message = CodeMessage.Msg1008BadSign;
                return false;
            }
        }
        return true;
    }

    private boolean makeBytesReply(byte[] sessionKey) throws IOException {
        responseBodyBytes = httpResponse.getEntity().getContent().readAllBytes();

        // Decrypt if needed
        if (!decryptResponseIfNeeded()) {
            return false;
        }

        if(responseBodyBytes==null){
            code= CodeMessage.Code1020OtherError;
            message = "The response body is null.";
            return false;
        }
        code= CodeMessage.Code0Success;
        message= CodeMessage.Msg0Success;
        return checkReplySign(sessionKey);
    }

    private boolean makeFileReply(byte[] sessionKey) throws IOException {
        // Response headers carry the status ("Code") for file downloads. They are only parsed
        // eagerly for FC_SIGN_* auth, so ensure they are read here for other auth types (e.g. ENCRYPTED).
        if (responseHeaderMap == null)
            parseResponseHeader();
        String code = responseHeaderMap.get(CODE);
        if(!"0".equals(code)) {
            return makeFcReply(sessionKey);
        }
        String fileName;
        if(responseFileName==null)fileName= StringUtils.getTempName();
        else fileName=responseFileName;
        String gotDid = downloadFileFromHttpResponse(fileName, responseFilePath);
        if(gotDid==null){
            this.code = CodeMessage.Code1020OtherError;
            message = "Failed to download file from HttpResponse.";
            return false;
        }
        if(responseFileName==null)
            Files.move(Paths.get(fileName),Paths.get(gotDid), StandardCopyOption.REPLACE_EXISTING);

        if(responseBody==null)responseBody=new ReplyBody();
        responseBody.setCode(CodeMessage.Code0Success);
        responseBody.setMessage(CodeMessage.Msg0Success);
        responseBody.setData(gotDid);

        return checkReplySign(sessionKey);
    }

    private boolean makeFcReply(byte[] sessionKey) throws IOException {
        responseBodyBytes = httpResponse.getEntity().getContent().readAllBytes();

        // Decrypt if needed
        if (!decryptResponseIfNeeded()) {
            return false;
        }

        responseBodyStr = new String(responseBodyBytes);
        parseFcResponse(httpResponse);
        try {
            this.responseBody = new Gson().fromJson(responseBodyStr, ReplyBody.class);
        } catch (JsonSyntaxException ignore) {
            log.debug("Failed to parse responseBody json.");
            code= CodeMessage.Code1020OtherError;
            message = "Failed to parse responseBody from HttpResponse.";
            return false;
        }
        if(!checkReplySign(sessionKey))return false;
        return checkResponseCode();
    }

    private boolean checkResponseCode() {
        if(responseBodyType.equals(ResponseBodyType.FC_REPLY) && responseBody!=null){
            if(responseBody.getMessage()!=null)
                message = responseBody.getMessage();
            if(responseBody.getCode()!=null) {
                code = responseBody.getCode();
            }
        }
        return code != null && code == 0;
    }


    public String downloadFileFromHttpResponse(String did, String responseFilePath) {
        if(responseFilePath==null)responseFilePath=System.getProperty(Constants.UserDir);
        if(httpResponse==null)
            return null;
        String finalFileName=did;
        InputStream inputStream = null;
        try {
            inputStream = httpResponse.getEntity().getContent();
        } catch (IOException e) {
            code= CodeMessage.Code1020OtherError;
            message="Failed to get inputStream from http response.";
            return null;
        }

        while(true) {
            File file = new File(responseFilePath,finalFileName);
            if (!file.exists()) {
                try {
                    boolean done = file.createNewFile();
                    if (!done) {
                        code = CodeMessage.Code1020OtherError;
                        message = "Failed to create file " + finalFileName;
                        return null;
                    }
                    break;
                } catch (IOException e) {
                    code = CodeMessage.Code1020OtherError;
                    message = "Failed to create file " + finalFileName;
                    return null;
                }
            }else{
                if(finalFileName.contains("_")){
                    try {
                        int order = Integer.parseInt(finalFileName.substring(finalFileName.indexOf("_")+1));
                        order++;
                        finalFileName = did.substring(0,6)+"_"+order;

                    }catch (Exception ignore){};
                }else{
                    finalFileName = did.substring(0,6)+"_"+1;
                }
            }
        }

        HashFunction hashFunction = Hashing.sha256();
        Hasher hasher = hashFunction.newHasher();

        if(!responseFilePath.endsWith("/"))responseFilePath=responseFilePath+"/";
        try(FileOutputStream outputStream = new FileOutputStream(responseFilePath+finalFileName)){
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = inputStream.read(buffer)) != -1) {
                outputStream.write(buffer, 0, bytesRead);
                hasher.putBytes(buffer, 0, bytesRead);
            }
            inputStream.close();
        } catch (IOException e) {
            code= CodeMessage.Code1020OtherError;
            message="Failed to read buffer.";
            return null;
        }

        String didFromResponse = Hex.toHex(Hash.sha256(hasher.hash().asBytes()));

        if(!did.equals(didFromResponse)){
            code= CodeMessage.Code1020OtherError;
            message="The DID of the file from response is not equal to the requested DID.";
            return null;
        }

        if(!finalFileName.equals(did)){
            try {
                Files.move(Paths.get(responseFilePath,finalFileName), Paths.get(responseFilePath,did), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                code= CodeMessage.Code1020OtherError;
                message="Failed to replace the old file.";
                return null;
            }
        }

        return didFromResponse;
    }
    public boolean post() {
        return post(null, null, null);
    }

    public boolean post(@Nullable byte[] sessionKey, byte[] myPrikey, String itsPubkey) {
        // Store encryption keys for response decryption
        this.sessionKey = sessionKey;
        this.myPrikey = myPrikey;
        this.itsPubkey = itsPubkey;

        if(this.requestBodyType==null)
            requestBodyType= STRING;
        if(responseBodyType==null)
            responseBodyType=ResponseBodyType.FC_REPLY;

        if (apiUrl.getUrl() == null) {
            code = CodeMessage.Code3004RequestUrlIsAbsent;
            message = CodeMessage.Msg3004RequestUrlIsAbsent;
            System.out.println(message);
            return false;
        }

        //TODO for test
        if(fcdsl!=null) {
            String params = Fcdsl.fcdslToUrlParams(fcdsl);
            if(params!=null && !params.isBlank())
                System.out.println("The FCDSL can be converted to GET URL:\n"+apiUrl.getUrl()+"?"+ params);
            else
                System.out.println("The FCDSL can be converted to GET URL:\n"+apiUrl.getUrl());
        }
        CryptoDataByte result = null;

        switch (authType){

            case ENCRYPTED -> {
                // AES-GCM, like the reply: it detects a tampered request, which CBC does not.
                Encryptor encryptor = new Encryptor(AlgorithmId.FC_EccK1AesGcm256_No1_NrC7);

                if(myPrikey == null){
                    code = CodeMessage.Code1033MissPrikey;
                    message = CodeMessage.Msg1033MissPrikey;
                    System.out.println(message);
                    return false;
                }
                result = encryptor.encryptByAsyTwoWay(this.requestBodyBytes, myPrikey,Hex.fromHex(itsPubkey));
            }
            // FREE sends the body as-is (no encryption, no session-key signing).
            case FREE -> {}
            default -> {
                code = CodeMessage.Code1020OtherError;
                message = "Unsupported authType:"+authType;
                System.out.println(message);
                return false;
            }
        }

        if(result!=null && result.getCode() != 0){
            code = CodeMessage.Code1020OtherError;
            message = result.getMessage();
            System.out.println(message);
            return false;
        }else if(result!=null) {
            this.requestBodyStr = result.toJson();
            this.requestBodyBytes = result.toJson().getBytes();
        }
        try (CloseableHttpClient httpClient = HttpClients.createDefault()) {

            HttpPost httpPost = new HttpPost(apiUrl.getUrl());
            if (requestHeaderMap != null) {
                for (String key : requestHeaderMap.keySet()) {
                    httpPost.setHeader(key, requestHeaderMap.get(key));
                }
            }

            switch (requestBodyType){
                case STRING,FCDSL ->{
                    StringEntity entity = new StringEntity(requestBodyStr);
                    httpPost.setEntity(entity);
                }
                case BYTES -> {
                    ByteArrayEntity entity = new ByteArrayEntity(requestBodyBytes);
                    httpPost.setEntity(entity);
                }
                case FILE -> {
                    File file = new File(requestFileName);
                    if(!file.exists()){
                        this.code = CodeMessage.Code1020OtherError;
                        message = "File "+requestFileName+" doesn't exist.";
                        return false;
                    }
                    InputStream fileInputStream = new FileInputStream(file);
                    if (file.length() >= UPLOAD_PROGRESS_THRESHOLD)
                        fileInputStream = new ProgressInputStream(fileInputStream, file.length(), file.getName());
                    HttpEntity entity = new InputStreamEntity(
                            fileInputStream,
                            file.length(),
                            ContentType.APPLICATION_OCTET_STREAM
                    );
                    httpPost.setEntity(entity);
                }
                default -> {
                    return false;
                }
            }

            try {
                httpResponse = httpClient.execute(httpPost);
            }catch (HttpHostConnectException e){
                log.debug("Failed to connect "+apiUrl.getUrl()+". Check the URL.");
                code = CodeMessage.Code3001ResponseIsNull;
                message = CodeMessage.Msg3001ResponseIsNull;
                return false;
            }

            if (httpResponse == null) {
                log.debug("httpResponse == null.");
                code = CodeMessage.Code3001ResponseIsNull;
                message = CodeMessage.Msg3001ResponseIsNull;
                return false;
            }

            if (httpResponse.getStatusLine().getStatusCode() != 200) {
                log.debug("Post response status: {}.{}", httpResponse.getStatusLine().getStatusCode(), httpResponse.getStatusLine().getReasonPhrase());
                log.debug("Post response error: {}", httpResponse.getEntity().getContent().toString());
                code = CodeMessage.Code3006ResponseStatusWrong;
                message = CodeMessage.Msg3006ResponseStatusWrong + ": " + httpResponse.getStatusLine().getStatusCode()+"."+httpResponse.getStatusLine().getReasonPhrase();
                log.debug("Code:{}. Message:{}",code,message);
                return false;
            }

            if(authType.equals(AuthType.FC_SIGN_BODY)||authType.equals(AuthType.FC_SIGN_URL))
                parseResponseHeader();
            return makeReply(sessionKey);
        } catch (Exception e) {
            log.error("Error when requesting post.", e);
            code = CodeMessage.Code3007ErrorWhenRequestingPost;
            message = CodeMessage.Msg3007ErrorWhenRequestingPost+":"+e.getMessage();
            log.debug("Code:{}. Message:{}",code,message);
            return false;
        }
    }

    public byte[] postBytes(byte[] requestBodyBytes) {

        if(this.requestBodyType==null)
            requestBodyType= STRING;
        if(responseBodyType==null)
            responseBodyType=ResponseBodyType.FC_REPLY;

        if (apiUrl.getUrl() == null) {
            code = CodeMessage.Code3004RequestUrlIsAbsent;
            message = CodeMessage.Msg3004RequestUrlIsAbsent;
            System.out.println(message);
            return null;
        }

        this.requestBodyBytes = requestBodyBytes;

        try (CloseableHttpClient httpClient = HttpClients.createDefault()) {

            HttpPost httpPost = new HttpPost(apiUrl.getUrl());
            if (requestHeaderMap != null) {
                for (String key : requestHeaderMap.keySet()) {
                    httpPost.setHeader(key, requestHeaderMap.get(key));
                }
            }

            ByteArrayEntity entity = new ByteArrayEntity(requestBodyBytes);
            httpPost.setEntity(entity);

            try {
                httpResponse = httpClient.execute(httpPost);
            }catch (HttpHostConnectException e){
                log.debug("Failed to connect "+apiUrl.getUrl()+". Check the URL.");
                code = CodeMessage.Code3001ResponseIsNull;
                message = CodeMessage.Msg3001ResponseIsNull;
                return null;
            }

            if (httpResponse == null) {
                log.debug("httpResponse == null.");
                code = CodeMessage.Code3001ResponseIsNull;
                message = CodeMessage.Msg3001ResponseIsNull;
                return null;
            }

            if (httpResponse.getStatusLine().getStatusCode() != 200) {
                log.debug("Post response status: {}.{}", httpResponse.getStatusLine().getStatusCode(), httpResponse.getStatusLine().getReasonPhrase());
                log.debug("Post response error: {}", httpResponse.getEntity().getContent().toString());
                if(httpResponse.getHeaders(UpStrings.CODE)!=null&&httpResponse.getHeaders(UpStrings.CODE).length>0){
                    if(httpResponse.getHeaders(UpStrings.CODE)[0]!=null) {
                        code = Integer.valueOf(httpResponse.getHeaders(UpStrings.CODE)[0].getValue());
                        message = CodeMessage.getMsg(code);
                        log.debug("Code:{}. Message:{}",code,message);
                    }
                }else {
                    code = CodeMessage.Code3006ResponseStatusWrong;
                    message = CodeMessage.Msg3006ResponseStatusWrong + ": " + httpResponse.getStatusLine().getStatusCode();
                    log.debug("Code:{}. Message:{}",code,message);
                }
                return null;
            }

            responseBodyBytes = httpResponse.getEntity().getContent().readAllBytes();

            if(responseBodyBytes==null){
                code= CodeMessage.Code1020OtherError;
                message = "The response body is null.";
                return null;
            }
            code= CodeMessage.Code0Success;
            message= CodeMessage.Msg0Success;

        } catch (Exception e) {
            log.error("Error when requesting post.", e);
            code = CodeMessage.Code3007ErrorWhenRequestingPost;
            message = CodeMessage.Msg3007ErrorWhenRequestingPost+":"+e.getMessage();
            log.debug("Code:{}. Message:{}",code,message);
            return null;
        }

        return responseBodyBytes;
    }

    private void parseResponseHeader() {
        this.responseHeaderMap = getHeaders(httpResponse);
        String sign = this.responseHeaderMap.get(SIGN);
        String sessionName = this.responseHeaderMap.get(SESSION_NAME);
        this.signatureOfResponse = new Signature(sign, sessionName);
    }

    protected void makeFcdslRequest(String urlHead, String urlTail, @Nullable String via, Fcdsl fcdsl) {
        if(apiUrl==null){
            apiUrl=new ApiUrl(urlHead,urlTail);
        }
        String url = apiUrl.getUrl();
        requestBody = new RequestBody(url, via);
        requestBody.setFcdsl(fcdsl);

        Gson gson = new Gson();
        requestBodyStr = gson.toJson(requestBody);
        requestBodyBytes = requestBodyStr.getBytes(StandardCharsets.UTF_8);

        requestHeaderMap = new HashMap<>();
        requestHeaderMap.put(CONTENT_TYPE, utils.http.ContentType.APPLICATION_JSON.getType());
    }

    protected void makeHeaderAsySign(byte[] priKey) {
        if (priKey == null) return;

        ECKey ecKey = ECKey.fromPrivate(priKey);

        requestBodyStr = new String(requestBodyBytes, StandardCharsets.UTF_8);
        String sign = ecKey.signMessage(requestBodyStr);
        String fid = ecKey.toAddress(FchMainNetwork.MAINNETWORK).toBase58();

        signatureOfRequest = new Signature(fid, requestBodyStr, sign, AlgorithmId.BTC_EcdsaSignMsg_No1_NrC7, null);
        requestHeaderMap.put(UpStrings.FID, fid);
        requestHeaderMap.put(SIGN, signatureOfRequest.getSign());
    }

    public void makeRequestBodyBytes() {
        this.requestBodyStr = JsonUtils.toJson(requestBody);
        requestBodyBytes = this.requestBodyStr.getBytes(StandardCharsets.UTF_8);
    }

    
    protected void makeSignInRequest(@Nullable String via, @Nullable SignInMode mode) {
        requestBody = new RequestBody(apiUrl.getUrl(), via);
        
        // Add mode and algorithm to fcdsl.other if specified
        if (mode != null) {
            Fcdsl fcdsl = new Fcdsl();
            Map<String, String> otherMap = new HashMap<>();

            otherMap.put(MODE, mode.name());

            fcdsl.setOther(otherMap);
            requestBody.setFcdsl(fcdsl);
        }
        
        makeRequestBodyBytes();
        requestHeaderMap = new HashMap<>();
        requestHeaderMap.put("Content-Type", "application/json");
    }

    public void makeHeaderSession(byte[] sessionKey,byte[] dataBytes) {
        String sign = FcSession.sign(sessionKey, dataBytes);
        signatureOfRequest = new Signature(sign, IdNameUtils.makeKeyName(sessionKey));
        if(requestHeaderMap==null)requestHeaderMap=new HashMap<>();
        requestHeaderMap.put(UpStrings.SESSION_NAME, signatureOfRequest.getKeyName());
        requestHeaderMap.put(SIGN, signatureOfRequest.getSign());
    }

    protected boolean parseFcResponse(HttpResponse response) {
        if (response == null) return false;
        Gson gson = new Gson();
        String sign;
        try {
            this.responseBody = gson.fromJson(responseBodyStr, ReplyBody.class);
        } catch (JsonSyntaxException ignore) {
            return false;
        }

        if (response.getHeaders(SIGN) != null && response.getHeaders(SIGN).length > 0) {
            sign = response.getHeaders(SIGN)[0].getValue();
            this.responseHeaderMap.put(SIGN, sign);
            String symKeyName = null;
            if (response.getHeaders(UpStrings.SESSION_NAME) != null && response.getHeaders(UpStrings.SESSION_NAME).length > 0) {
                symKeyName = response.getHeaders(UpStrings.SESSION_NAME)[0].getValue();
                this.responseHeaderMap.put(UpStrings.SESSION_NAME, symKeyName);
            }
            this.signatureOfResponse = new Signature(sign, symKeyName);
        }
        return true;
    }

    public static Map<String, String> getHeaders(HttpResponse response) {
        Map<String, String> headersMap = new HashMap<>();
        Header[] headers = response.getAllHeaders();

        for (Header header : headers) {
            headersMap.put(header.getName(), header.getValue());
        }

        return headersMap;
    }

    public boolean checkResponseSign(byte[] symKey) {
        return isGoodSha256Sign(responseBodyBytes, signatureOfResponse.getSign(), symKey);
    }

    public boolean checkRequestSign(byte[] symKey) {
        return isGoodSha256Sign(requestBodyBytes, signatureOfRequest.getSign(), symKey);
    }

    public String getType() {
        return Constants.APIP;
    }

    public Map<String, String> getRequestHeaderMap() {
        return requestHeaderMap;
    }

    public void setRequestHeaderMap(Map<String, String> requestHeaderMap) {
        this.requestHeaderMap = requestHeaderMap;
    }

    public Signature getSignatureOfRequest() {
        return signatureOfRequest;
    }

    public void setSignatureOfRequest(Signature signatureOfRequest) {
        this.signatureOfRequest = signatureOfRequest;
    }

    public RequestBody getRequestBody() {
        return requestBody;
    }

    public void setRequestBody(RequestBody requestBody) {
        this.requestBody = requestBody;
    }

    public String getRequestBodyStr() {
        return requestBodyStr;
    }

    public void setRequestBodyStr(String requestBodyStr) {
        this.requestBodyStr = requestBodyStr;
    }

    public byte[] getRequestBodyBytes() {
        return requestBodyBytes;
    }

    public void setRequestBodyBytes(byte[] requestBodyBytes) {
        this.requestBodyBytes = requestBodyBytes;
    }

    public Map<String, String> getResponseHeaderMap() {
        return responseHeaderMap;
    }

    public void setResponseHeaderMap(Map<String, String> responseHeaderMap) {
        this.responseHeaderMap = responseHeaderMap;
    }

    public ReplyBody getResponseBody() {
        return responseBody;
    }

    public void setResponseBody(ReplyBody responseBody) {
        this.responseBody = responseBody;
    }

    public String getResponseBodyStr() {
        return responseBodyStr;
    }

    public void setResponseBodyStr(String responseBodyStr) {
        this.responseBodyStr = responseBodyStr;
    }

    public byte[] getResponseBodyBytes() {
        return responseBodyBytes;
    }

    public void setResponseBodyBytes(byte[] responseBodyBytes) {
        this.responseBodyBytes = responseBodyBytes;
    }

    public Signature getSignatureOfResponse() {
        return signatureOfResponse;
    }

    public void setSignatureOfResponse(Signature signatureOfResponse) {
        this.signatureOfResponse = signatureOfResponse;
    }

    public Integer getCode() {
        return code;
    }

    public void setCode(int code) {
        this.code = code;
    }

    public String getMessage() {
        return message;
    }

    public void setMessage(String message) {
        this.message = message;
    }

    public Fcdsl getFcdsl() {
        return fcdsl;
    }

    public void setFcdsl(Fcdsl fcdsl) {
        this.fcdsl = fcdsl;
    }

    public HttpResponse getHttpResponse() {
        return httpResponse;
    }

    public void setHttpResponse(HttpResponse httpResponse) {
        this.httpResponse = httpResponse;
    }

    public ApiUrl getApiUrl() {
        return apiUrl;
    }

    public void setApiUrl(ApiUrl apiUrl) {
        this.apiUrl = apiUrl;
    }

    public AuthType getAuthType() {
        return authType;
    }

    public void setAuthType(AuthType authType) {
        this.authType = authType;
    }

    public String getVia() {
        return via;
    }

    public void setVia(String via) {
        this.via = via;
    }

    public void setCode(Integer code) {
        this.code = code;
    }

    public Map<String, String> getRequestParamMap() {
        return requestParamMap;
    }

    public void setRequestParamMap(Map<String, String> requestParamMap) {
        this.requestParamMap = requestParamMap;
    }

    public String getRequestFileName() {
        return requestFileName;
    }

    public void setRequestFileName(String requestFileName) {
        this.requestFileName = requestFileName;
    }

    public String getResponseFileName() {
        return responseFileName;
    }

    public void setResponseFileName(String responseFileName) {
        this.responseFileName = responseFileName;
    }

    public String getResponseFilePath() {
        return responseFilePath;
    }

    public void setResponseFilePath(String responseFilePath) {
        this.responseFilePath = responseFilePath;
    }

    public ResponseBodyType getResponseBodyType() {
        return responseBodyType;
    }

    public void setResponseBodyType(ResponseBodyType responseBodyType) {
        this.responseBodyType = responseBodyType;
    }

    public RequestBodyType getRequestBodyType() {
        return requestBodyType;
    }

    public void setRequestBodyType(RequestBodyType requestBodyType) {
        this.requestBodyType = requestBodyType;
    }
}
