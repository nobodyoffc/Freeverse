package finance;

import data.fchData.OpReturn;
import data.feipData.Feip;
import data.feipData.TokenHistory;
import data.feipData.TokenOpData;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A FEIP20 deploy carries an optional {@code logo} (named {@code cover} before 2026-12-04, still
 * read on old deploys): the record id of the FEIP24 Image shown as the token's logo. It must reach the history record, which is all a rollback rebuilds from, and
 * anything that is not a record id is dropped rather than indexed.
 */
public class TokenLogoTest {

    private static final String IMAGE_ID = "ab".repeat(32);
    private final FinanceParser parser = new FinanceParser();

    private static OpReturn opre(String txid) {
        OpReturn opre = new OpReturn();
        opre.setId(txid);
        opre.setHeight(3_500_000L);
        opre.setTxIndex(1);
        opre.setTime(1_700_000_000L);
        opre.setSigner("FQ8KKsMFYXkmNPDVauEMWFBnd7yfhiqqN8");
        opre.setCdd(1L);
        return opre;
    }

    private static Feip deploy(String logo) {
        return deploy("logo", logo);
    }

    private static Feip deploy(String key, String logo) {
        Map<String, Object> data = new HashMap<>();
        data.put("op", "deploy");
        data.put("name", "Example Coin");
        if (logo != null) data.put(key, logo);
        Feip feip = new Feip();
        feip.setType("FEIP");
        feip.setData(data);
        return feip;
    }

    @Test
    void aLogoReachesTheHistory() {
        assertEquals(IMAGE_ID, parser.makeToken(opre("01".repeat(32)), deploy(IMAGE_ID)).getLogo());
        assertEquals(IMAGE_ID, parser.makeToken(opre("02".repeat(32)), deploy(IMAGE_ID.toUpperCase())).getLogo(),
                "stored lowercase");
        assertNull(parser.makeToken(opre("03".repeat(32)), deploy(null)).getLogo());
    }

    @Test
    void anOldDeployNamingItCoverStillCounts() {
        assertEquals(IMAGE_ID, parser.makeToken(opre("05".repeat(32)), deploy("cover", IMAGE_ID)).getLogo());
    }

    @Test
    void aLogoThatIsNotARecordIdIsDropped() {
        TokenHistory hist = parser.makeToken(opre("04".repeat(32)), deploy("https://example.org/logo.png"));
        assertNotNull(hist, "the deploy itself stands");
        assertNull(hist.getLogo());
    }

    @Test
    void theOpFieldsAndMappingsNameIt() throws Exception {
        assertTrue(List.of(TokenOpData.OP_FIELDS.get("deploy")).contains("logo"));
        assertEquals(IMAGE_ID, TokenOpData.makeDeploy("n", null, null, null, null, null, null, null,
                null, null, null, IMAGE_ID).getLogo());
        for (String index : List.of("token", "token_history")) {
            try (InputStream in = getClass().getResourceAsStream("/mappings/" + index + ".json")) {
                assertNotNull(in, index);
                assertTrue(new String(in.readAllBytes(), StandardCharsets.UTF_8).contains("\"logo\":{\"type\":\"keyword\"}"), index);
            }
        }
    }
}
