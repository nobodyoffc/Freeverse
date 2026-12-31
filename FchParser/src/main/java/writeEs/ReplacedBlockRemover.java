package writeEs;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.aggregations.HistogramBucket;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.json.JsonData;
import constants.IndicesNames;
import data.fchData.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import parser.Preparer;
import utils.EsUtils;

import java.io.IOException;
import java.util.*;

/**
 * Removes blocks that a reorganization replaced but a rollback left in the indices, because it
 * searched for the best block before Elasticsearch could find it.
 * <p>
 * Such a block shares its height with the block of the main chain. Its transactions were mined
 * again and overwritten by the winning blocks, apart from the coinbase, whose cashes are still
 * there as valid. The addresses of the repeated transactions had them added twice, to income and to
 * expend, which {@link FreerRepairer} cannot see: their balance still is income - expend.
 */
public class ReplacedBlockRemover {
	private static final Logger log = LoggerFactory.getLogger(ReplacedBlockRemover.class);
	/** Heights per request. */
	private static final int STEP = 5000;
	private static final int PAGE = 1000;

	/** One block to remove, with what it left behind. */
	record Leftover(Block block, List<String> txIds, List<Cash> cashes) {}

	/** What is wrong and can be repaired, and why the rest cannot. */
	public record Plan(List<Leftover> leftovers, Set<String> addresses, List<String> problems) {
		public boolean isEmpty() {
			return leftovers.isEmpty() && addresses.isEmpty();
		}

		public String describe() {
			StringBuilder text = new StringBuilder();
			for (Leftover l : leftovers) {
				long value = 0;
				for (Cash cash : l.cashes) if (Boolean.TRUE.equals(cash.isValid()) && cash.getValue() != null) value += cash.getValue();
				text.append(String.format("Replaced block %s at height %d: %d of its %d transactions were not mined again; %d cashes, %s FCH still valid%n",
						l.block.getId(), l.block.getHeight(), l.txIds.size(), l.block.getTxCount(), l.cashes.size(),
						java.math.BigDecimal.valueOf(value, 8).toPlainString()));
			}
			for (String problem : problems) text.append("NOT REPAIRED HERE: ").append(problem).append(System.lineSeparator());
			return text.append(leftovers.size()).append(" replaced blocks to remove, ").append(addresses.size())
					.append(" addresses to recompute, ").append(problems.size()).append(" other problems.").toString();
		}
	}

	/** Only reads. */
	public Plan plan(ElasticsearchClient esClient) throws IOException {
		esClient.indices().refresh(r -> r.index(IndicesNames.BLOCK, IndicesNames.TX, IndicesNames.CASH,
				IndicesNames.OPRETURN, IndicesNames.FREER, IndicesNames.BLOCK_MARK));
		Plan plan = new Plan(new ArrayList<>(), new TreeSet<>(RollBacker.loadPendingAddresses()), new ArrayList<>());
		Block best = EsUtils.getBestBlock(esClient);
		if (best == null) return plan;
		List<Long> heights = new ArrayList<>();
		for (long from = 0; from <= best.getHeight(); from += STEP)
			findWrongHeights(esClient, from, Math.min(best.getHeight(), from + STEP - 1), heights);
		for (long height : heights) planHeight(esClient, height, plan);
		return plan;
	}

	/** Counts every height by itself: in a total, an extra and a missing block hide each other. */
	private void findWrongHeights(ElasticsearchClient esClient, long from, long to, List<Long> heights) throws IOException {
		SearchResponse<Void> response = esClient.search(s -> s.index(IndicesNames.BLOCK).size(0)
				.query(q -> q.range(r -> r.field("height").gte(JsonData.of(from)).lte(JsonData.of(to))))
				.aggregations("heights", a -> a.histogram(h -> h.field("height").interval(1.0).minDocCount(1))), Void.class);
		Map<Long, Long> counts = new HashMap<>();
		for (HistogramBucket bucket : response.aggregations().get("heights").histogram().buckets().array())
			counts.put((long) bucket.key(), bucket.docCount());
		for (long height = from; height <= to; height++) if (counts.getOrDefault(height, 0L) != 1) heights.add(height);
	}

	private void planHeight(ElasticsearchClient esClient, long height, Plan plan) throws IOException {
		List<Block> blocks = all(esClient, IndicesNames.BLOCK, term("height", FieldValue.of(height)), Block.class);
		if (blocks.isEmpty()) {
			plan.problems.add("Height " + height + " has no block. \"Manually start from a height\" below it.");
			return;
		}
		List<Block> extra = new ArrayList<>();
		for (Block block : blocks) {
			List<BlockMask> marks = all(esClient, IndicesNames.BLOCK_MARK, term("id", FieldValue.of(block.getId())), BlockMask.class);
			if (marks.isEmpty() || !Preparer.MAIN.equals(marks.get(0).getStatus())) extra.add(block);
		}
		if (blocks.size() - extra.size() != 1) {
			plan.problems.add("Height " + height + " has " + (blocks.size() - extra.size()) + " blocks marked as main.");
			return;
		}
		for (Block block : extra) planBlock(esClient, block, plan);
	}

	private void planBlock(ElasticsearchClient esClient, Block block, Plan plan) throws IOException {
		String name = "Block " + block.getId() + " at height " + block.getHeight();
		// The transactions that no block of the main chain has overwritten.
		List<String> txIds = new ArrayList<>();
		for (Tx tx : all(esClient, IndicesNames.TX, term("blockId", FieldValue.of(block.getId())), Tx.class)) txIds.add(tx.getId());
		// Not by birthBlockId, which spent cashes can lack.
		List<Cash> cashes = all(esClient, IndicesNames.CASH, terms("birthTxId", txIds), Cash.class);
		for (Cash cash : cashes) {
			if (cash.getSpendTxId() != null && !cash.getSpendTxId().isEmpty()) {
				plan.problems.add(name + ": its cash " + cash.getId() + " is spent.");
				return;
			}
		}
		if (!all(esClient, IndicesNames.CASH, term("spendBlockId", FieldValue.of(block.getId())), Cash.class).isEmpty()) {
			plan.problems.add(name + ": cashes are still marked as spent in it.");
			return;
		}
		if (block.getTxList() == null || block.getTxCount() == null || block.getTxList().size() != block.getTxCount()) {
			plan.problems.add(name + ": its list of transactions is not complete.");
			return;
		}
		List<String> allTxIds = new ArrayList<>();
		for (TxMask tx : block.getTxList()) allTxIds.add(tx.getId());
		List<Cash> touched = new ArrayList<>(all(esClient, IndicesNames.CASH, terms("birthTxId", allTxIds), Cash.class));
		touched.addAll(all(esClient, IndicesNames.CASH, terms("spendTxId", allTxIds), Cash.class));
		for (Cash cash : touched) if (RollBacker.isAddressOwner(cash.getOwner())) plan.addresses.add(cash.getOwner());
		plan.leftovers.add(new Leftover(block, txIds, cashes));
	}

	/**
	 * Carries out a plan. The addresses are saved first, where the next plan or rollback finds them,
	 * and the block documents go last, so that a run that fails can be repeated.
	 */
	public void repair(ElasticsearchClient esClient, Plan plan) throws Exception {
		if (plan.addresses.isEmpty() && plan.leftovers.isEmpty()) return;
		List<String> addresses = new ArrayList<>(plan.addresses);
		RollBacker.savePendingAddresses(addresses);

		Map<String, List<String>> gone = new LinkedHashMap<>();
		for (String index : List.of(IndicesNames.CASH, IndicesNames.OPRETURN, IndicesNames.TX, IndicesNames.BLOCK))
			gone.put(index, new ArrayList<>());
		for (Leftover leftover : plan.leftovers) {
			for (Cash cash : leftover.cashes) gone.get(IndicesNames.CASH).add(cash.getId());
			// An OpReturn has the ID of its transaction.
			gone.get(IndicesNames.OPRETURN).addAll(leftover.txIds);
			gone.get(IndicesNames.TX).addAll(leftover.txIds);
			gone.get(IndicesNames.BLOCK).add(leftover.block.getId());
		}
		for (Map.Entry<String, List<String>> e : gone.entrySet()) delete(esClient, e.getKey(), e.getValue());

		for (int i = 0; i < addresses.size(); i += PAGE) {
			List<String> ids = addresses.subList(i, Math.min(addresses.size(), i + PAGE));
			List<Freer> freers = EsUtils.getMultiByIdList(esClient, IndicesNames.FREER, ids, Freer.class).getResultList();
			if (freers != null && !freers.isEmpty()) new FreerRepairer().repairPage(esClient, freers);
		}
		esClient.indices().refresh(r -> r.index(IndicesNames.FREER));
		RollBacker.clearPendingAddresses();
		log.info("Removed {} replaced blocks and recomputed {} addresses.", plan.leftovers.size(), addresses.size());
	}

	private void delete(ElasticsearchClient esClient, String index, List<String> ids) throws IOException {
		for (int i = 0; i < ids.size(); i += PAGE) {
			BulkRequest.Builder br = new BulkRequest.Builder();
			for (String id : ids.subList(i, Math.min(ids.size(), i + PAGE))) {
				log.info("Removing {} {}", index, id);
				br.operations(o -> o.delete(d -> d.index(index).id(id)));
			}
			BulkResponse response = esClient.bulk(br.build());
			for (BulkResponseItem item : response.items())
				if (item.error() != null) throw new IOException("Not removed: " + index + " " + item.id() + ": " + item.error().reason());
		}
		esClient.indices().refresh(r -> r.index(index));
	}

	private static Query term(String field, FieldValue value) {
		return Query.of(q -> q.term(t -> t.field(field).value(value)));
	}

	private static Query terms(String field, List<String> values) {
		return Query.of(q -> q.terms(t -> t.field(field).terms(v -> v.value(values.stream().map(FieldValue::of).toList()))));
	}

	private static <T> List<T> all(ElasticsearchClient esClient, String index, Query query, Class<T> type) throws IOException {
		List<T> found = new ArrayList<>();
		List<FieldValue> after = null;
		while (true) {
			List<FieldValue> searchAfter = after;
			SearchResponse<T> response = esClient.search(s -> {
				s.index(index).size(PAGE).query(query).sort(o -> o.field(f -> f.field("id")));
				if (searchAfter != null) s.searchAfter(searchAfter);
				return s;
			}, type);
			List<Hit<T>> hits = response.hits().hits();
			for (Hit<T> hit : hits) if (hit.source() != null) found.add(hit.source());
			if (hits.size() < PAGE) return found;
			after = hits.get(hits.size() - 1).sort();
		}
	}
}
