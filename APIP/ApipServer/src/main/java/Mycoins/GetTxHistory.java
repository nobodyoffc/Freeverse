package Mycoins;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import constants.ApipApiNames;
import constants.FieldNames;
import constants.IndicesNames;
import data.fchData.Block;
import data.fchData.Cash;
import data.fchData.Tx;
import data.feipData.ServiceType;
import managers.Manager.ManagerType;
import managers.MempoolManager;
import utils.EsUtils;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.*;

/**
 * Transaction history of an address, newest first, both received and sent payments.
 *
 * <p>Built from every cash the address has owned, spent or not: a cash credits the tx it was
 * born in and, once spent, debits the tx that spent it. Per tx, {@code net = credit - debit}.
 * A tx that spent any of the address's cashes is "out", with {@code value} = what went to
 * others (debit - credit - fee) and {@code fee}; otherwise it is "in" with {@code value} =
 * credit. Mempool txs are included with no time and 0 confirmations.</p>
 *
 * <p>Cashes are read by lastHeight descending (the birth height, or the spend height once
 * spent), capped at {@link #MAX_CASHES}. Every cash a tx at height h touches has lastHeight
 * >= h, so when the cap is hit, the txs above the last cash's lastHeight are complete and
 * the ones at or below it are dropped rather than shown with wrong amounts.</p>
 */
@WebServlet(name = ApipApiNames.GET_TX_HISTORY + ApipApiNames.MYCOINS, value = ApipApiNames.MycoinsPath + ApipApiNames.GET_TX_HISTORY)
public class GetTxHistory extends HttpServlet {

    private final CommonApiBase apiBase = new CommonApiBase() {
        @Override
        protected Object doApiRequest(Map<String, String> params) throws Exception {
            System.out.println("[GetTxHistory] doApiRequest called, params=" + params);
            String coin = params.getOrDefault("coin", "FCH");
            String address = params.get("address");
            if (address == null || address.isEmpty()) {
                throw new Exception("Missing 'address' parameter");
            }

            if ("FCH".equalsIgnoreCase(coin)) {
                return getTxHistoryFch(address);
            } else if (EtherscanHistory.supports(coin)) {
                // ETH/USDT/USDC: relayed from Etherscan with the server's own key,
                // for clients whose network can't reach Etherscan.
                return EtherscanHistory.fetch(settings, coin, address, params.get("page"));
            } else {
                throw new Exception("Coin '" + coin + "' is not supported by this server.");
            }
        }
    };

    static final int MAX_CASHES = 5000;
    static final int PAGE_SIZE = 1000;

    /** Running totals of one tx, as seen from the address. */
    private static class TxAcc {
        final String txid;
        long credit;     // address's cashes born in this tx
        long debit;      // address's cashes spent in this tx
        Long time;       // block time, null while unconfirmed
        Long height;     // block height, null while unconfirmed
        Long fee;
        final Set<String> credited = new HashSet<>();
        final Set<String> debited = new HashSet<>();

        TxAcc(String txid) { this.txid = txid; }

        void credit(Cash c, Long time, Long height) {
            if (!credited.add(c.getId())) return;
            credit += c.getValue() == null ? 0 : c.getValue();
            if (time != null) this.time = time;
            if (height != null) this.height = height;
        }

        void debit(Cash c, Long time, Long height) {
            if (!debited.add(c.getId())) return;
            debit += c.getValue() == null ? 0 : c.getValue();
            if (time != null) this.time = time;
            if (height != null) this.height = height;
        }
    }

    private List<Map<String, Object>> getTxHistoryFch(String address) {
        System.out.println("[GetTxHistory] getTxHistoryFch called for " + address);
        try {
            ElasticsearchClient esClient = (ElasticsearchClient) apiBase.settings.getClient(ServiceType.ES);
            MempoolManager mempool = (MempoolManager) apiBase.settings.getManager(ManagerType.MEMPOOL);

            Map<String, TxAcc> txs = new HashMap<>();
            TxAcc acc;

            // Confirmed: every cash of the address, most recent activity first.
            List<Cash> cashes = new ArrayList<>();
            List<FieldValue> after = null;
            boolean truncated = false;
            while (true) {
                int size = Math.min(PAGE_SIZE, MAX_CASHES - cashes.size());
                final List<FieldValue> searchAfter = after;
                SearchResponse<Cash> r = esClient.search(s -> {
                    s.index(IndicesNames.CASH).size(size)
                            .query(q -> q.term(t -> t.field(FieldNames.OWNER).value(address)))
                            .sort(so -> so.field(f -> f.field(FieldNames.LAST_HEIGHT).order(SortOrder.Desc)))
                            .sort(so -> so.field(f -> f.field(FieldNames.ID).order(SortOrder.Asc)));
                    if (searchAfter != null) s.searchAfter(searchAfter);
                    return s;
                }, Cash.class);
                List<Hit<Cash>> hits = r.hits().hits();
                for (Hit<Cash> h : hits) if (h.source() != null) cashes.add(h.source());
                if (hits.size() < size) break;
                if (cashes.size() >= MAX_CASHES) { truncated = true; break; }
                after = hits.get(hits.size() - 1).sort();
            }
            Long cutoff = truncated && !cashes.isEmpty() ? cashes.get(cashes.size() - 1).getLastHeight() : null;

            for (Cash c : cashes) {
                if (c.getBirthTxId() != null) {
                    acc = txs.computeIfAbsent(c.getBirthTxId(), TxAcc::new);
                    acc.credit(c, c.getBirthTime(), c.getBirthHeight());
                }
                if (c.getSpendTxId() != null) {
                    acc = txs.computeIfAbsent(c.getSpendTxId(), TxAcc::new);
                    acc.debit(c, c.getSpendTime(), c.getSpendHeight());
                }
            }

            // Unconfirmed: outputs to the address and its cashes spent by mempool txs.
            Map<String, Long> mempoolFees = new HashMap<>();
            if (mempool != null) {
                mempool.checkUnconfirmedCash(address); // refreshes the mempool lists
                for (Cash c : mempool.getOutCashList()) {
                    if (address.equals(c.getOwner()) && c.getBirthTxId() != null)
                        txs.computeIfAbsent(c.getBirthTxId(), TxAcc::new).credit(c, null, null);
                }
                for (Cash c : mempool.getInCashList()) {
                    if (address.equals(c.getOwner()) && c.getSpendTxId() != null)
                        txs.computeIfAbsent(c.getSpendTxId(), TxAcc::new).debit(c, null, null);
                }
                for (Tx tx : mempool.getTxList()) if (tx.getId() != null) mempoolFees.put(tx.getId(), tx.getFee());
            }

            if (cutoff != null) {
                txs.values().removeIf(t -> t.height != null && t.height <= cutoff);
            }

            // Fees of the txs that spent the address's cashes.
            List<String> feeIds = new ArrayList<>();
            for (TxAcc t : txs.values()) {
                if (t.debit == 0) continue;
                if (mempoolFees.containsKey(t.txid)) t.fee = mempoolFees.get(t.txid);
                else if (t.height != null) feeIds.add(t.txid);
            }
            if (!feeIds.isEmpty()) {
                EsUtils.MgetResult<Tx> got = EsUtils.getMultiByIdList(esClient, IndicesNames.TX, feeIds, Tx.class);
                if (got != null && got.getResultList() != null) {
                    for (Tx tx : got.getResultList()) {
                        if (tx == null) continue;
                        TxAcc t = txs.get(tx.getId());
                        if (t != null) t.fee = tx.getFee();
                    }
                }
            }

            Long bestHeight = null;
            try {
                Block best = EsUtils.getBestBlock(esClient);
                if (best != null) bestHeight = best.getHeight();
            } catch (Exception ignore) {
            }

            List<Map<String, Object>> result = new ArrayList<>();
            for (TxAcc t : txs.values()) {
                Map<String, Object> m = new HashMap<>();
                m.put("txid", t.txid);
                boolean out = t.debit > 0;
                long fee = t.fee == null ? 0 : t.fee;
                // Sent: what left to others. Without a known fee it includes the fee.
                long value = out ? Math.max(0, t.debit - t.credit - fee) : t.credit;
                m.put("direction", out ? "out" : "in");
                m.put("value", value);
                m.put("fee", out ? fee : 0L);
                m.put("time", t.time);
                m.put("height", t.height);
                long conf = 0;
                if (t.height != null) conf = bestHeight != null ? Math.max(1, bestHeight - t.height + 1) : 1;
                m.put("confirmations", conf);
                result.add(m);
            }
            // Newest first; unconfirmed (no time) on top.
            result.sort(Comparator.comparing(
                    (Map<String, Object> m) -> (Long) m.get("time"),
                    Comparator.nullsFirst(Comparator.reverseOrder())));
            System.out.println("[GetTxHistory] Found " + result.size() + " transactions from "
                    + cashes.size() + " cashes" + (truncated ? " (truncated)" : ""));
            return result;
        } catch (Exception e) {
            System.out.println("[GetTxHistory] ERROR: " + e.getMessage());
            e.printStackTrace();
            throw new RuntimeException(e);
        }
    }

    @Override
    protected void doPost(HttpServletRequest request, HttpServletResponse response) {
        System.out.println("[GetTxHistory] doPost called");
        try {
            apiBase.handleEncryptedPost(request, response, ApipApiNames.GET_TX_HISTORY);
        } catch (Exception e) {
            System.out.println("[GetTxHistory] ERROR in doPost: " + e.getMessage());
            e.printStackTrace();
        }
    }
}
