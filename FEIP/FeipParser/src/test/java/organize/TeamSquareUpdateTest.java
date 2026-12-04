package organize;

import data.fchData.OpReturn;
import data.feipData.*;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * FEIP18 Team and FEIP19 Square updates replace the whole editable record: a field the op leaves
 * out is removed, not kept. A team also carries an optional {@code logo}, the record id of a FEIP24
 * Image; anything else is dropped.
 */
public class TeamSquareUpdateTest {

    private static final String IMAGE_ID = "ab".repeat(32);
    private static final String OWNER = "FQ8KKsMFYXkmNPDVauEMWFBnd7yfhiqqN8";
    private final OrganizationParser parser = new OrganizationParser();

    private static OpReturn opre(String txid) {
        OpReturn opre = new OpReturn();
        opre.setId(txid);
        opre.setHeight(1L);
        opre.setTxIndex(1);
        opre.setTime(1_700_000_000L);
        opre.setSigner(OWNER);
        opre.setCdd(1L);
        return opre;
    }

    private static Feip feip(Map<String, Object> data) {
        Feip feip = new Feip();
        feip.setType("FEIP");
        feip.setData(data);
        return feip;
    }

    private static Map<String, Object> teamOp(String op, String logo) {
        Map<String, Object> data = new HashMap<>();
        data.put("op", op);
        if ("update".equals(op)) data.put("tid", "01".repeat(32));
        data.put("stdName", "Team");
        data.put("consensusId", "cc".repeat(32));
        if (logo != null) data.put("logo", logo);
        return data;
    }

    private static Team fullTeam() {
        Team t = new Team();
        t.setOwner(OWNER);
        t.setMembers(new String[]{OWNER, "F-member"});
        t.setStdName("Old");
        t.setLocalNames(Map.of("zh", "旧"));
        t.setWaiters(new String[]{"F-waiter"});
        t.setAccounts(new String[]{"F-account"});
        t.setDesc("old desc");
        t.setHome(Map.of("web", "https://old.example"));
        t.setLogo(IMAGE_ID);
        t.setConsensusId("cc".repeat(32));
        return t;
    }

    @Test
    void aLogoReachesTheHistoryOnCreateAndUpdate() {
        for (String op : List.of("create", "update")) {
            assertEquals(IMAGE_ID, parser.makeTeam(opre("02".repeat(32)), feip(teamOp(op, IMAGE_ID.toUpperCase()))).getLogo(), op);
            assertNull(parser.makeTeam(opre("03".repeat(32)), feip(teamOp(op, null))).getLogo(), op);
            TeamHistory bad = parser.makeTeam(opre("04".repeat(32)), feip(teamOp(op, "https://example.org/logo.png")));
            assertNotNull(bad, op + " itself stands");
            assertNull(bad.getLogo(), op);
        }
    }

    @Test
    void aTeamUpdateRemovesWhatItLeavesOut() {
        Team t = fullTeam();
        TeamHistory h = new TeamHistory();
        h.setStdName("New");
        h.setConsensusId("cc".repeat(32));
        OrganizationParser.applyUpdate(t, h);

        assertEquals("New", t.getStdName());
        assertNull(t.getLocalNames());
        assertNull(t.getWaiters());
        assertNull(t.getAccounts());
        assertNull(t.getDesc());
        assertNull(t.getHome());
        assertNull(t.getLogo());
        assertEquals("cc".repeat(32), t.getConsensusId());
        assertNull(t.getNotAgreeMembers(), "same consensus: nobody has to agree again");
    }

    @Test
    void aTeamUpdateSetsWhatItCarries() {
        Team t = fullTeam();
        t.setLogo(null);
        TeamHistory h = new TeamHistory();
        h.setStdName("New");
        h.setDesc("new desc");
        h.setLogo(IMAGE_ID);
        h.setConsensusId("dd".repeat(32));
        OrganizationParser.applyUpdate(t, h);

        assertEquals("new desc", t.getDesc());
        assertEquals(IMAGE_ID, t.getLogo());
        assertEquals("dd".repeat(32), t.getConsensusId());
        assertArrayEquals(new String[]{"F-member"}, t.getNotAgreeMembers());
    }

    @Test
    void aSquareUpdateNeedsANameAndRemovesWhatItLeavesOut() {
        Map<String, Object> data = new HashMap<>();
        data.put("op", "update");
        data.put("squareId", "05".repeat(32));
        data.put("home", Map.of("web", "https://new.example"));
        assertNull(parser.makeSquare(opre("06".repeat(32)), feip(data)), "an update without a name is invalid");

        Square s = new Square();
        s.setName("Old");
        s.setDesc("old desc");
        s.setHome(Map.of("web", "https://old.example"));
        SquareHistory h = new SquareHistory();
        h.setName("New");
        OrganizationParser.applyUpdate(s, h);
        assertEquals("New", s.getName());
        assertNull(s.getDesc());
        assertNull(s.getHome());
    }

    @Test
    void theOpFieldsAndMappingsNameTheLogo() throws Exception {
        assertEquals(IMAGE_ID, TeamOpData.makeCreate("n", "c", null, null, null, null, null, IMAGE_ID).getLogo());
        assertEquals(IMAGE_ID, TeamOpData.makeUpdate("t", "n", "c", null, null, null, null, null, IMAGE_ID).getLogo());
        for (String index : List.of("team", "team_history")) {
            try (InputStream in = getClass().getResourceAsStream("/mappings/" + index + ".json")) {
                assertNotNull(in, index);
                assertTrue(new String(in.readAllBytes(), StandardCharsets.UTF_8).contains("\"logo\":{\"type\":\"keyword\"}"), index);
            }
        }
    }
}
