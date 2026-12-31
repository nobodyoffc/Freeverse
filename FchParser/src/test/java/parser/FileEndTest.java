package parser;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.json.jackson.JacksonJsonpMapper;
import co.elastic.clients.transport.rest_client.RestClientTransport;
import com.sun.net.httpserver.HttpServer;
import core.crypto.Hash;
import data.fchData.BlockMask;
import org.apache.http.HttpHost;
import org.elasticsearch.client.RestClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import utils.BytesUtils;

import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/**
 * How the parse loop behaves at the end of the last blk file, padded with zeros (C++ fullnode)
 * or not (freecashrust).
 * <p>
 * The blocks are the first five of mainnet. They are already in the chain state, so the loop
 * walks over them as repeats and needs Elasticsearch only for a resync; a stub answers that.
 */
class FileEndTest {

	/** The first five records (magic, size, block) of mainnet's blk00000.dat. */
	private static final byte[] FILE = HexFormat.of().parseHex(
			"f9beb4d9160100000100000000000000000000000000000000000000000000000000000000000000000000005af689e76d32" +
			"cdb856891526783c2d2ad4c6284b6abd1e2d87c6d425c478a52f02e10b5effff001d2081580d010100000001000000000000" +
			"0000000000000000000000000000000000000000000000000000ffffffff4e04ffff001d0104465361746f736869204e616b" +
			"616d6f746f206f70656e65642074686520646f6f7220666f722066726565646f6d2e205765206861766520746f2066696e64" +
			"20746865207761792effffffff0200f90295000000001976a914f1704a9663c1e530f82ca1bc7ff52f0f65abc1ca88ac00f9" +
			"0295000000001976a914f1704a9663c1e530f82ca1bc7ff52f0f65abc1ca88ac00000000f9beb4d9d300000000000020a8ee" +
			"52e6a02bdbc03a07d29de9769e41d8a793b882ded6b16143e0cb00000000b91e8df5d43d9d1fe47c0adab042013dd96f9a40" +
			"9fe7b27a17178d52435efdbb52e30b5effff001dc048b3160102000000010000000000000000000000000000000000000000" +
			"000000000000000000000000ffffffff0b510101072f4542312e302fffffffff0200f90295000000001976a914076e87dedc" +
			"d3ef20d2f0355261b022253ca615ad88ac00f90295000000001976a914f1704a9663c1e530f82ca1bc7ff52f0f65abc1ca88" +
			"ac00000000f9beb4d9d30000000000002017647c2fa57244489340d021e3b3b74b05fe51b43397c1210dad8986000000003a" +
			"1312363028be0f96822adc2821ac4526435fbef648917539a018eabdb8a6a80de50b5effff001d0842873c01020000000100" +
			"00000000000000000000000000000000000000000000000000000000000000ffffffff0b520102072f4542312e302fffffff" +
			"ff0200f90295000000001976a914076e87dedcd3ef20d2f0355261b022253ca615ad88ac00f90295000000001976a914f170" +
			"4a9663c1e530f82ca1bc7ff52f0f65abc1ca88ac00000000f9beb4d9d300000000000020e8e601faf283c0c1d45e3ca22b42" +
			"1303680c13abde64fb0c857abf5300000000cb0f2dec55c83db9025ba40f313350b83af6d6d03280c7bb004c1c909baafe06" +
			"1ae80b5effff001d7e09035a0102000000010000000000000000000000000000000000000000000000000000000000000000" +
			"ffffffff0b530101072f4542312e302fffffffff0200f90295000000001976a914cd0af8fff0e6f4b1ca41692488e7fb7c89" +
			"500a0088ac00f90295000000001976a914f1704a9663c1e530f82ca1bc7ff52f0f65abc1ca88ac00000000f9beb4d9d30000" +
			"0000000020acafbd6cff9220c08ca5b7bd9b2a0072893e0252636a85056893133900000000e72f895cfb50128b86bddfe238" +
			"c814bf56f08639de1700bfcd2428b33a5f22cdf9e90b5effff001d71e6940c01020000000100000000000000000000000000" +
			"00000000000000000000000000000000000000ffffffff0b540101072f4542312e302fffffffff0200f90295000000001976" +
			"a9140800a9f3e3959fa6897c479f95be7609e6f5e71288ac00f90295000000001976a914f1704a9663c1e530f82ca1bc7ff5" +
			"2f0f65abc1ca88ac00000000");
	/** Where each record starts, and the end of the last. */
	private static final int[] AT = {0, 286, 505, 724, 943, 1162};

	/** Where Elasticsearch has the mark of each block. Negative: it has none. */
	private volatile int[] marksAt = AT;

	@TempDir
	Path dir;
	private final AtomicInteger repeats = new AtomicInteger();
	private final ChainState state = new ChainState() {
		@Override
		public boolean mainContainsId(String id) {
			boolean found = super.mainContainsId(id);
			if (found) repeats.incrementAndGet();
			return found;
		}
	};
	/** The bodies of all bulk requests. */
	private final StringBuffer updates = new StringBuffer();
	private final AtomicInteger searches = new AtomicInteger();
	private HttpServer server;
	private RestClient rest;
	private ElasticsearchClient es;
	private Thread parser;
	private volatile Object ended;

	@BeforeEach
	void setUp() throws Exception {
		server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		server.createContext("/", exchange -> {
			String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
			if (exchange.getRequestMethod().equals("HEAD")) {
				exchange.getResponseHeaders().add("X-Elastic-Product", "Elasticsearch");
				exchange.sendResponseHeaders(404, -1);
				exchange.close();
				return;
			}
			String reply;
			if (exchange.getRequestURI().getPath().endsWith("/_bulk")) {
				updates.append(request);
				reply = "{\"took\":1,\"errors\":false,\"items\":[]}";
			} else if (exchange.getRequestURI().getPath().endsWith("/_refresh")) {
				reply = "{\"_shards\":{\"total\":1,\"successful\":1,\"failed\":0}}";
			} else if (exchange.getRequestURI().getPath().contains("/_doc/")) {
				reply = "{\"_index\":\"block_mark\",\"_id\":\"x\",\"_version\":1,\"result\":\"created\",\"_seq_no\":0,"
						+ "\"_primary_term\":1,\"_shards\":{\"total\":1,\"successful\":1,\"failed\":0}}";
			} else {
				searches.incrementAndGet();
				// All marks in the first page, none after it.
				reply = "{\"took\":1,\"timed_out\":false,\"_shards\":{\"total\":1,\"successful\":1,\"failed\":0},"
						+ "\"hits\":{\"hits\":[" + (request.contains("search_after") ? "" : marks()) + "]}}";
			}
			byte[] body = reply.getBytes(StandardCharsets.UTF_8);
			exchange.getResponseHeaders().add("Content-Type", "application/json");
			exchange.getResponseHeaders().add("X-Elastic-Product", "Elasticsearch");
			exchange.sendResponseHeaders(200, body.length);
			exchange.getResponseBody().write(body);
			exchange.close();
		});
		server.start();
		rest = RestClient.builder(new HttpHost(server.getAddress().getAddress(), server.getAddress().getPort(), "http")).build();
		es = new ElasticsearchClient(new RestClientTransport(rest, new JacksonJsonpMapper()));
		state.setPath(dir.toString());
		state.setCurrentFile("blk00000.dat");
	}

	@AfterEach
	void tearDown() throws Exception {
		if (parser != null) {
			parser.interrupt();
			parser.join(10_000);
		}
		rest.close();
		server.stop(0);
	}

	@Test
	void unpaddedFileIsFollowed() throws Exception {
		chain(2);
		write(0, records(0, 3));
		start();
		await(() -> state.getPointer() == AT[3]);
		append(0, records(3, 5));
		await(() -> state.getPointer() == AT[5]);
		assertRunning();
		assertEquals(0, searches.get(), "an intact file is not resynced");
	}

	@Test
	void paddedFileIsFollowed() throws Exception {
		chain(2);
		write(0, Arrays.copyOf(records(0, 3), 4096));
		start();
		await(() -> state.getPointer() == AT[3]);
		Thread.sleep(1000);
		// The C++ fullnode overwrites the padding in place; the size stays the same.
		overwrite(0, AT[3], records(3, 5));
		// Any new file in the directory wakes the watcher, as the fullnode's rev files do.
		BooleanSupplier done = () -> {
			try { Files.write(dir.resolve("rev" + System.nanoTime()), new byte[1]); }
			catch (Exception e) { throw new IllegalStateException(e); }
			return state.getPointer() == AT[5];
		};
		await(done);
		assertRunning();
		assertEquals(0, searches.get(), "an intact file is not resynced");
	}

	@Test
	void nextFileIsPickedUp() throws Exception {
		chain(2);
		write(0, records(0, 3));
		start();
		await(() -> state.getPointer() == AT[3]);
		write(1, records(3, 5));
		await(() -> state.getCurrentFile().equals("blk00001.dat") && state.getPointer() == AT[5] - AT[3]);
		assertRunning();
	}

	@Test
	void shorterRewriteIsResynced() throws Exception {
		chain(4);
		// Block 1 was dropped, so all after it moved down and the pointer is past the end.
		write(0, concat(records(0, 1), records(2, 5)));
		state.setPointer(AT[5]);
		start();
		int end = AT[5] - (AT[2] - AT[1]);
		await(() -> state.getPointer() == end);
		assertRunning();
		Thread.sleep(3000);
		assertEquals(2, searches.get(), "one resync: a page of marks and an empty one");
	}

	@Test
	void missingBestBlockIsWaitedFor() throws Exception {
		chain(4);
		// A crash lost the last two blocks, the best one among them.
		write(0, records(0, 3));
		state.setPointer(AT[5]);
		start();
		Thread.sleep(5000);
		assertRunning();
		assertEquals(AT[5], state.getPointer());
		// They come back, but elsewhere: without block 1, the file is still shorter than before.
		write(0, concat(records(0, 1), records(2, 5)));
		int end = AT[5] - (AT[2] - AT[1]);
		await(() -> state.getPointer() == end);
		assertRunning();
	}

	/**
	 * Block 2 is the best one, and block 4 was read right after it, as a fork: its parent, block
	 * 3, is known but is not the best block. Then a crash loses block 4.
	 */
	private void readFork() throws Exception {
		chain(2);
		state.removeFromMain(List.of(state.getMainById(id(4))));
		marksAt = new int[]{AT[0], AT[1], AT[2], -1, AT[3]};
		write(0, concat(records(0, 3), records(4, 5)));
		start();
		await(() -> state.getPointer() == AT[4]);
		assertTrue(state.forkContainsId(id(4)));
	}

	@Test
	void blocksAfterTruncatedForkAreRead() throws Exception {
		readFork();
		write(0, records(0, 3));
		await(() -> !state.forkContainsId(id(4)) && state.getPointer() == AT[3]);
		append(0, records(3, 5));
		await(() -> state.getPointer() == AT[5]);
		assertTrue(state.forkContainsId(id(4)));
		assertRunning();
	}

	/** Block 3 takes the place of block 4 and has the same size: the file does not get shorter. */
	@Test
	void blockWrittenOverForkIsRead() throws Exception {
		readFork();
		int before = repeats.get();
		overwrite(0, AT[3], records(3, 4));
		await(() -> !state.forkContainsId(id(4)) && state.getPointer() == AT[4]);
		assertEquals(before + 1, repeats.get(), "block 3 was read");
		append(0, records(4, 5));
		await(() -> state.getPointer() == AT[5]);
		assertRunning();
	}

	/** Block 3 is written over block 4, and block 4 after it, before the parser looks again. */
	@Test
	void twoBlocksWrittenOverForkAreRead() throws Exception {
		readFork();
		int before = repeats.get();
		overwrite(0, AT[3], records(3, 5));
		await(() -> state.getPointer() == AT[5]);
		assertEquals(before + 1, repeats.get(), "block 3 was read");
		assertRunning();
	}

	/** The next file is there from before the crash: the best block still comes back in this one. */
	@Test
	void missingBestBlockIsWaitedForBeforeTheNextFile() throws Exception {
		chain(4);
		write(0, records(0, 3));
		write(1, records(0, 1));
		state.setPointer(AT[5]);
		start();
		Thread.sleep(5000);
		assertRunning();
		assertEquals("blk00000.dat", state.getCurrentFile());
		append(0, records(3, 5));
		await(() -> state.getCurrentFile().equals("blk00001.dat") && state.getPointer() == AT[1]);
		assertRunning();
	}

	@Test
	void bestBlockMovedToTheNextFileIsFollowed() throws Exception {
		chain(4);
		write(0, records(0, 3));
		write(1, records(3, 5));
		state.setPointer(AT[5]);
		start();
		await(() -> state.getCurrentFile().equals("blk00001.dat") && state.getPointer() == AT[5] - AT[3]);
		assertRunning();
		// A restart resumes from these.
		for (int i = 3; i < 5; i++) {
			BlockMask mark = state.getMainById(id(i));
			assertEquals(1, mark.get_fileOrder());
			assertEquals(AT[i] - AT[3], mark.get_pointer());
			String update = updates.substring(updates.indexOf(id(i))).lines().skip(1).findFirst().orElseThrow();
			assertTrue(update.contains("\"_fileOrder\":1") && update.contains("\"_pointer\":" + (AT[i] - AT[3])), update);
		}
	}

	/** An unknown block took the place of the best one, which went to the next file. */
	@Test
	void blockBeforeBestInTheNextFileIsRead() throws Exception {
		chain(2);
		state.removeFromMain(List.of(state.getMainById(id(4))));
		marksAt = new int[]{AT[0], AT[1], AT[2], -1, -1};
		write(0, concat(records(0, 2), records(4, 5)));
		write(1, records(2, 3));
		state.setPointer(AT[3]);
		start();
		await(() -> state.getCurrentFile().equals("blk00001.dat") && state.getPointer() == AT[3] - AT[2]);
		assertTrue(state.forkContainsId(id(4)));
		assertRunning();
	}

	/** The best block comes back at the pointer, in two parts. */
	@Test
	void halfWrittenBestBlockIsWaitedFor() throws Exception {
		chain(4);
		write(0, records(0, 3));
		state.setPointer(AT[5]);
		start();
		Thread.sleep(1000);
		byte[] best = records(4, 5);
		append(0, concat(records(1, 3), Arrays.copyOf(best, 100)));
		Thread.sleep(4000);
		assertRunning();
		append(0, Arrays.copyOfRange(best, 100, best.length));
		await(() -> state.getPointer() == AT[5] + best.length);
		assertRunning();
	}

	/** The file grows past the pointer, which is then inside a block, before the best block is back. */
	@Test
	void missingBestBlockIsWaitedForInsideAnotherBlock() throws Exception {
		chain(4);
		write(0, records(0, 3));
		state.setPointer(AT[5]);
		start();
		Thread.sleep(1000);
		append(0, records(0, 2));
		Thread.sleep(4000);
		assertRunning();
		append(0, records(4, 5));
		await(() -> state.getPointer() == AT[3] + AT[2] + AT[5] - AT[4]);
		assertRunning();
	}

	/** Other blocks reach the pointer before the best block is back: they wait for it. */
	@Test
	void blockAtThePointerWaitsForMissingBestBlock() throws Exception {
		chain(4);
		write(0, concat(records(0, 3), concat(records(1, 3), records(1, 2))));
		state.setPointer(AT[5]);
		start();
		Thread.sleep(5000);
		assertRunning();
		assertEquals(AT[5], state.getPointer());
		overwrite(0, AT[3], records(3, 5));
		await(() -> state.getPointer() == AT[5] + AT[2] - AT[1]);
		assertRunning();
	}

	/** The same where the best block is in the file before. */
	@Test
	void blockWrittenOverForkInNextFileIsRead() throws Exception {
		chain(2);
		state.removeFromMain(List.of(state.getMainById(id(4))));
		marksAt = new int[]{-1, -1, -1, -1, 0};
		write(0, records(0, 3));
		write(1, records(4, 5));
		start();
		await(() -> state.forkContainsId(id(4)) && state.getPointer() == AT[5] - AT[4]);
		int before = repeats.get();
		overwrite(1, 0, records(3, 4));
		await(() -> !state.forkContainsId(id(4)) && state.getPointer() == AT[4] - AT[3]);
		assertEquals(before + 1, repeats.get(), "block 3 was read");
		assertRunning();
	}

	/** The marks as Elasticsearch holds them, highest offset first. */
	private String marks() {
		StringBuilder hits = new StringBuilder();
		for (int i = 4; i >= 0; i--) {
			if (marksAt[i] < 0) continue;
			if (!hits.isEmpty()) hits.append(',');
			hits.append(String.format("{\"_index\":\"block_mark\",\"_id\":\"%s\",\"sort\":[%d],\"_source\":"
							+ "{\"id\":\"%s\",\"height\":%d,\"size\":%d,\"status\":\"%s\",\"_fileOrder\":0,\"_pointer\":%d}}",
					id(i), marksAt[i], id(i), i, AT[i + 1] - AT[i] - 8,
					i == 4 && marksAt != AT ? Preparer.FORK : Preparer.MAIN, marksAt[i]));
		}
		return hits.toString();
	}

	private static String id(int i) {
		return BytesUtils.bytesToHexStringLE(Hash.sha256x2(Arrays.copyOfRange(FILE, AT[i] + 8, AT[i] + 88)));
	}

	/** Puts all five blocks in the main chain, with {@code best} as its tip. */
	private void chain(int best) {
		for (int i = 0; i < 5; i++) {
			BlockMask mark = new BlockMask();
			mark.setId(id(i));
			mark.setHeight((long) i);
			mark.setSize((long) (AT[i + 1] - AT[i] - 8));
			mark.setStatus(Preparer.MAIN);
			mark.set_fileOrder(0);
			mark.set_pointer((long) AT[i]);
			state.addToMain(mark);
			if (i == best) {
				state.setBestHash(mark.getId());
				state.setBestHeight(i);
			}
		}
	}

	private void start() {
		parser = new Thread(() -> {
			try { ended = new ChainParser(state).startParse(es); }
			catch (Throwable t) { ended = t; }
		});
		parser.start();
	}

	private void assertRunning() {
		assertNull(ended, "the parse stopped");
	}

	/** Well under the 30 seconds the parser used to sleep. */
	private void await(BooleanSupplier done) throws Exception {
		long limit = System.nanoTime() + 15_000_000_000L;
		while (!done.getAsBoolean()) {
			assertRunning();
			assertTrue(System.nanoTime() < limit, "timed out at pointer " + state.getPointer());
			Thread.sleep(50);
		}
	}

	private static byte[] records(int from, int to) {
		return Arrays.copyOfRange(FILE, AT[from], AT[to]);
	}

	private static byte[] concat(byte[] a, byte[] b) {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		out.writeBytes(a);
		out.writeBytes(b);
		return out.toByteArray();
	}

	private void write(int file, byte[] bytes) throws Exception {
		Files.write(dir.resolve("blk0000" + file + ".dat"), bytes);
	}

	private void overwrite(int file, int at, byte[] bytes) throws Exception {
		try (RandomAccessFile f = new RandomAccessFile(dir.resolve("blk0000" + file + ".dat").toFile(), "rw")) {
			f.seek(at);
			f.write(bytes);
		}
	}

	private void append(int file, byte[] bytes) throws Exception {
		Files.write(dir.resolve("blk0000" + file + ".dat"), bytes, StandardOpenOption.APPEND);
	}
}
