package writeEs;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import com.sun.net.httpserver.HttpServer;
import constants.IndicesNames;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class RollBackerTest {

	/**
	 * A search does not find what was written in the last second. When that was the best block, the
	 * block before it looked like the best one, and a rollback to that deleted nothing.
	 */
	@Test
	void refreshesBeforeItSearchesForTheBestBlock() throws Exception {
		List<String> paths = new CopyOnWriteArrayList<>();
		HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", exchange -> {
			exchange.getRequestBody().readAllBytes();
			paths.add(exchange.getRequestURI().getPath());
			// The best block is at the height to roll back to, so nothing follows the search.
			byte[] body = ("{\"took\":1,\"timed_out\":false,\"_shards\":{\"total\":1,\"successful\":1,\"failed\":0},"
					+ "\"hits\":{\"hits\":[{\"_index\":\"block\",\"_id\":\"x\",\"_source\":{\"id\":\"x\",\"height\":7}}]}}")
					.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.getResponseHeaders().add("X-Elastic-Product", "Elasticsearch");
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		try (RestClient rest = RestClient.builder(new HttpHost(server.getAddress().getAddress(),
				server.getAddress().getPort(), "http")).build()) {
			new RollBacker().rollback(new ElasticsearchClient(new RestClientTransport(rest, new JacksonJsonpMapper())), 7);
		} finally {
			server.stop(0);
		}
		String[] first = paths.get(0).split("/");
		assertEquals("_refresh", first[2], paths.toString());
		List<String> refreshed = Arrays.asList(first[1].split(","));
		for (String index : List.of(IndicesNames.BLOCK, IndicesNames.TX, IndicesNames.CASH, IndicesNames.BLOCK_MARK))
			assertTrue(refreshed.contains(index), index);
		assertEquals("/block/_search", paths.get(1));
	}
}
