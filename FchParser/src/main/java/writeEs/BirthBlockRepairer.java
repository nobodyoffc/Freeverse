package writeEs;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import co.elastic.clients.elasticsearch.core.search.Hit;
import co.elastic.clients.json.JsonData;
import constants.IndicesNames;
import data.fchData.Block;
import data.fchData.Cash;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static constants.FieldNames.*;

/**
 * Repairs the birthBlockId of cash spent before the fix to BlockParser and BlockMaker.
 *
 * A spent coin's record was rebuilt from its spending input, which carried the spending block as
 * its birthBlockId, and setInFromOut did not copy the stored one back. So every coin spent in a
 * later block names its spending block as its birth block. Such a coin has birthBlockId equal to
 * spendBlockId while birthHeight differs from spendHeight; a coin spent in its own block is right.
 *
 * Works through birth heights in windows: reads the window's block hashes from the block index,
 * then rewrites the hurt coins' birthBlockId to the hash of the block at their birthHeight. Only
 * that field changes. It can be stopped and run again.
 */
public class BirthBlockRepairer {
    private static final Logger log = LoggerFactory.getLogger(BirthBlockRepairer.class);
    private static final int WINDOW = 1000;
    private static final int PAGE = 1000;
    static final String BIRTH_BLOCK_ID = "birthBlockId";
    static final String SPEND_BLOCK_ID = "spendBlockId";

    static final String HURT_SCRIPT =
            "if (doc['birthBlockId'].size()==0 || doc['spendBlockId'].size()==0"
            + " || doc['birthHeight'].size()==0 || doc['spendHeight'].size()==0) return false;"
            + " return doc['birthBlockId'].value == doc['spendBlockId'].value"
            + " && doc['birthHeight'].value != doc['spendHeight'].value;";

    /** Repairs every hurt coin from birth height {@code from}; returns how many were rewritten. */
    public long repair(ElasticsearchClient esClient, long from) throws IOException {
        long top = topHeight(esClient);
        long fixed = 0;
        for (long start = Math.max(0, from); start <= top; start += WINDOW) {
            long end = Math.min(top, start + WINDOW - 1);
            Map<Long, String> blocks = null;
            List<FieldValue> after = null;
            while (true) {
                final long s0 = start, e0 = end;
                final List<FieldValue> cursor = after;
                SearchResponse<Cash> result = esClient.search(s -> {
                    s.index(IndicesNames.CASH)
                            .size(PAGE)
                            .query(q -> q.bool(b -> b
                                    .filter(f -> f.range(r -> r.field(BIRTH_HEIGHT).gte(JsonData.of(s0)).lte(JsonData.of(e0))))
                                    .filter(f -> f.script(sc -> sc.script(scr -> scr.inline(i -> i.source(HURT_SCRIPT)))))))
                            .sort(so -> so.field(f -> f.field(ID).order(SortOrder.Asc)));
                    if (cursor != null) s.searchAfter(cursor);
                    return s;
                }, Cash.class);
                List<Hit<Cash>> hits = result.hits().hits();
                if (hits.isEmpty()) break;
                if (blocks == null) blocks = blockIds(esClient, start, end);
                fixed += rewrite(esClient, hits, blocks);
                if (hits.size() < PAGE) break;
                after = hits.get(hits.size() - 1).sort();
            }
            if ((start / WINDOW) % 100 == 0 || end == top)
                System.out.println("Birth heights through " + end + " of " + top + " checked; " + fixed + " coins repaired so far.");
        }
        System.out.println("Done. " + fixed + " spent coins' birth blocks repaired.");
        log.info("Birth block repair: {} coins.", fixed);
        return fixed;
    }

    private long rewrite(ElasticsearchClient esClient, List<Hit<Cash>> hits, Map<Long, String> blocks) throws IOException {
        BulkRequest.Builder br = new BulkRequest.Builder();
        int n = 0;
        for (Hit<Cash> hit : hits) {
            Cash cash = hit.source();
            if (cash == null || cash.getId() == null || cash.getBirthHeight() == null) continue;
            String block = blocks.get(cash.getBirthHeight());
            if (block == null) throw new IOException("No block at height " + cash.getBirthHeight() + " for cash " + cash.getId());
            log.info("Cash {}: birthBlockId {} -> {}", cash.getId(), cash.getBirthBlockId(), block);
            Map<String, Object> update = new HashMap<>();
            update.put(BIRTH_BLOCK_ID, block);
            br.operations(o -> o.update(u -> u
                    .index(IndicesNames.CASH)
                    .id(cash.getId())
                    .retryOnConflict(5)
                    .action(a -> a.doc(update))));
            n++;
        }
        if (n == 0) return 0;
        BulkResponse response = esClient.bulk(br.build());
        if (response.errors()) {
            for (BulkResponseItem item : response.items())
                if (item.error() != null) log.error("Cash {} not repaired: {}", item.id(), item.error().reason());
            throw new IOException("Some coins were not repaired; see the log and run again.");
        }
        return n;
    }

    /** The main chain's block hash at each height of the window; every height must be present once. */
    private Map<Long, String> blockIds(ElasticsearchClient esClient, long start, long end) throws IOException {
        SearchResponse<Block> result = esClient.search(s -> s
                .index(IndicesNames.BLOCK)
                .size((int) (end - start + 2))
                .query(q -> q.range(r -> r.field(HEIGHT).gte(JsonData.of(start)).lte(JsonData.of(end)))), Block.class);
        Map<Long, String> ids = new HashMap<>();
        for (Hit<Block> hit : result.hits().hits()) {
            Block b = hit.source();
            if (b == null || b.getHeight() == null || b.getId() == null) continue;
            if (ids.put(b.getHeight(), b.getId()) != null) throw new IOException("Two blocks at height " + b.getHeight());
        }
        if (ids.size() != end - start + 1) throw new IOException("Blocks " + start + " to " + end + " are incomplete in the block index");
        return ids;
    }

    private long topHeight(ElasticsearchClient esClient) throws IOException {
        SearchResponse<Block> result = esClient.search(s -> s
                .index(IndicesNames.BLOCK)
                .size(1)
                .sort(so -> so.field(f -> f.field(HEIGHT).order(SortOrder.Desc))), Block.class);
        if (result.hits().hits().isEmpty() || result.hits().hits().get(0).source() == null)
            throw new IOException("The block index is empty");
        return result.hits().hits().get(0).source().getHeight();
    }
}
