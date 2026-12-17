package fapi.components;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.TotalHitsRelation;
import config.Settings;
import data.apipData.Fcdsl;
import data.fchData.Cash;
import data.feipData.ServiceType;
import fapi.FapiCode;
import fapi.message.FapiRequest;
import fapi.message.FapiResponse;
import fapi.service.FapiServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BaseSearchOutcomeTest {
    private final BaseComponent component = new BaseComponent();
    private final ElasticsearchClient es = mock(ElasticsearchClient.class);

    @BeforeEach void init() {
        FapiServer server = mock(FapiServer.class);
        Settings settings = mock(Settings.class);
        when(server.getSettings()).thenReturn(settings);
        when(settings.getClient(ServiceType.ES)).thenReturn(es);
        component.initialize(server);
    }

    private FapiResponse query(String api) {
        Fcdsl query = new Fcdsl();
        query.setEntity("cash");
        FapiRequest request = new FapiRequest();
        request.setId("query-check");
        request.setApi(api);
        request.setFcdsl(query);
        return component.handleRequest(request,"test");
    }

    private static SearchResponse<Cash> empty(boolean timeout, int failed, boolean terminated) {
        return SearchResponse.of(s -> s.took(1).timedOut(timeout).terminatedEarly(terminated)
                .shards(sh -> sh.total(2).failed(failed).successful(2-failed))
                .hits(h -> h.total(t -> t.value(0).relation(TotalHitsRelation.Eq)).hits(List.of())));
    }

    @Test void completedEmptyPageHasExplicitCounts() throws Exception {
        when(es.search(any(SearchRequest.class),eq(Cash.class))).thenReturn(empty(false,0,false));
        for (String api : List.of("base.search","base.cashValid")) {
            FapiResponse r = query(api);
            assertEquals(FapiCode.NOT_FOUND,r.getCode());
            assertEquals(0L,r.getGot());
            assertEquals(0L,r.getTotal());
            assertEquals("query-check",r.getRequestId());
        }
    }

    @Test void outagesNeverLookLikeEmptyHistory() throws Exception {
        when(es.search(any(SearchRequest.class),eq(Cash.class))).thenThrow(new IOException("internal detail"));
        for (String api : List.of("base.search","base.cashValid")) {
            FapiResponse r = query(api);
            assertEquals(FapiCode.INTERNAL_ERROR,r.getCode());
            assertFalse(r.getMessage().contains("internal detail"));
            assertNull(r.getGot());
        }
    }

    @Test void rejectPartialTimeoutEarlyTerminationAndMissingResult() throws Exception {
        when(es.search(any(SearchRequest.class),eq(Cash.class)))
                .thenReturn(empty(false,1,false)).thenReturn(empty(true,0,false))
                .thenReturn(empty(false,0,true)).thenReturn(null);
        for (int i=0;i<4;i++) assertEquals(FapiCode.INTERNAL_ERROR,query("base.search").getCode());
    }

    @Test void populatedPageKeepsCountAndCursor() throws Exception {
        SearchResponse<Cash> one = SearchResponse.of(s -> s.took(1).timedOut(false)
                .shards(sh -> sh.total(1).failed(0).successful(1))
                .hits(h -> h.total(t -> t.value(2).relation(TotalHitsRelation.Eq))
                        .hits(hh -> hh.index("cash").id("coin").source(new Cash()).sort(co.elastic.clients.elasticsearch._types.FieldValue.of("coin")))));
        when(es.search(any(SearchRequest.class),eq(Cash.class))).thenReturn(one);
        FapiResponse r = query("base.search");
        assertEquals(FapiCode.SUCCESS,r.getCode());
        assertEquals(1L,r.getGot());
        assertEquals(2L,r.getTotal());
        assertEquals(List.of("coin"),r.getLast());
        verify(es).search(argThat((SearchRequest req) -> Boolean.FALSE.equals(req.allowPartialSearchResults())),eq(Cash.class));
    }
}
