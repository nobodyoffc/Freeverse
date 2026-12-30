package clients.NaSaClient;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import utils.BytesUtils;
import utils.http.ApacheHttp;
import constants.NetNames;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

public class RpcRequest {
    private static final Logger log = LoggerFactory.getLogger(RpcRequest.class);

    private String jsonrpc = "2.0";


    private String id;


    private String method;


    private Object[] params;

    // Constructor


    public RpcRequest(
            String method,
            Object[] params) {
        this.method = method;
        this.params = params;
        byte[] rd = BytesUtils.getRandomBytes(4);
        this.id = String.valueOf(BytesUtils.byte4ArrayToUnsignedInt(rd));
    }

    public static Object requestRpc(String url, String username, String password, String method, RpcRequest jsonRPC2Request) {

        Map<String, String> headerMap = new HashMap<>();
        headerMap.put(NetNames.HeaderKey_Accept, NetNames.HeaderValue_Application_Json);
        headerMap.put(NetNames.HeaderKey_Content_type, NetNames.HeaderValue_Application_Json);
        if (username != null) {
            String cred = Base64.getEncoder().encodeToString((username + ":" + password).getBytes());
            headerMap.put(NetNames.HeaderKey_Authorization, "Basic " + cred);
        }
        ApacheHttp.Request request = new ApacheHttp.Request(url, NetNames.POST, jsonRPC2Request.toJson(), headerMap);
        ApacheHttp.Response response = ApacheHttp.request(request);

        if (response == null) return "No response from NasaRPC (transport failure).";

        boolean badResponse = response.isBadResponse();

        RpcResponse rpcResponse = null;
        try {
            // Null when the body is empty, as in the node's 401 and 403 replies.
            rpcResponse = new Gson().fromJson(response.getBody(), RpcResponse.class);
        } catch (JsonParseException e) {
            // Not an RPC reply, e.g. an HTML error page: report the HTTP status below.
        }

        if (rpcResponse == null) {
            String error = describeHttpFailure(response);
            log.warn("{} failed on {}: {}", method, url, error);
            return error;
        }

        if (rpcResponse.isBadResult(method))
            return rpcResponse.getError().getCode() + ":" + rpcResponse.getError().getMessage();
        return badResponse ? describeHttpFailure(response) : rpcResponse.getResult();
    }

    /** For a reply that carries no RPC result or error: the HTTP status, and what usually causes it. */
    private static String describeHttpFailure(ApacheHttp.Response response) {
        String error = "HTTP " + response.getCode() + " " + response.getMessage() + " from NasaRPC.";
        return switch (response.getCode()) {
            case "401" -> error + " The RPC username or password is wrong.";
            case "403" -> error + " The node refuses this client's address. Check rpcallowip in freecash.conf"
                    + " (a node in Docker with a published port sees Docker's address, not 127.0.0.1).";
            default -> error;
        };
    }

    public String toJson() {
        return new Gson().toJson(this);
    }

    public String getJsonrpc() {
        return jsonrpc;
    }

    public void setJsonrpc(String jsonrpc) {
        this.jsonrpc = jsonrpc;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getMethod() {
        return method;
    }

    public void setMethod(String method) {
        this.method = method;
    }

    public Object[] getParams() {
        return params;
    }

    public void setParams(Object[] params) {
        this.params = params;
    }
}
