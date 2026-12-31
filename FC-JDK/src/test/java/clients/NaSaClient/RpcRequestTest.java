package clients.NaSaClient;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

/** What the RPC client reports when the node, or something in front of it, does not answer with a result. */
public class RpcRequestTest {
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) server.stop(0);
    }

    private String serve(int code, String body) throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        server.createContext("/", exchange -> {
            exchange.getRequestBody().readAllBytes();
            // 0 would mean a chunked body here; the node sends Content-Length: 0.
            exchange.sendResponseHeaders(code, bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0) exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static Object request(String url) {
        return RpcRequest.requestRpc(url, "u", "p", "getblockcount", new RpcRequest("getblockcount", null));
    }

    @Test
    void anEmpty403NamesTheStatusAndRpcallowip() throws Exception {
        String error = (String) request(serve(403, ""));
        assertTrue(error.contains("HTTP 403"), error);
        assertTrue(error.contains("rpcallowip"), error);
    }

    @Test
    void anEmpty401BlamesTheCredentials() throws Exception {
        String error = (String) request(serve(401, ""));
        assertTrue(error.contains("HTTP 401"), error);
        assertTrue(error.contains("password"), error);
    }

    @Test
    void anHtmlErrorPageNamesTheStatus() throws Exception {
        String error = (String) request(serve(502, "<html><body>Bad Gateway</body></html>"));
        assertTrue(error.contains("HTTP 502"), error);
    }

    @Test
    void anRpcErrorKeepsItsCodeAndMessage() throws Exception {
        String url = serve(500, "{\"result\":null,\"error\":{\"code\":-28,\"message\":\"Loading block index...\"},\"id\":\"1\"}");
        assertEquals("-28:Loading block index...", request(url));
    }

    @Test
    void aResultIsReturned() throws Exception {
        assertEquals(7.0, request(serve(200, "{\"result\":7,\"error\":null,\"id\":\"1\"}")));
    }

    /** ApiAccount.connectNaSaRPC tells the user the connection failed when this is null. */
    @Test
    void blockchainInfoIsNullWhenTheNodeRefuses() throws Exception {
        assertNull(new NaSaRpcClient(serve(403, ""), "u", "p".getBytes()).getBlockchainInfo());
    }

    @Test
    void blockchainInfoIsNullWhileTheNodeLoads() throws Exception {
        String url = serve(500, "{\"result\":null,\"error\":{\"code\":-28,\"message\":\"Loading block index...\"},\"id\":\"1\"}");
        assertNull(new NaSaRpcClient(url, "u", "p".getBytes()).getBlockchainInfo());
    }
}
