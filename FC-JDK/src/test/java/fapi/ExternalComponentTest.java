package fapi;

import config.Settings;
import core.crypto.KeyTools;
import data.feipData.Service;
import data.feipData.ServiceType;
import fapi.client.FapiClient;
import fapi.message.FapiRequest;
import fapi.message.FapiResponse;
import fapi.service.FapiServer;
import fudp.node.FudpNode;
import fudp.node.NodeConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A component registered from outside FC-JDK: made by its factory, run by a light server, free calls. */
class ExternalComponentTest {

    static final SecureRandom RNG = new SecureRandom();
    static final String TYPE = "SWAPX@No1_NrC7";

    /** Answers swapx.health for free and swapx.data at the server's price. */
    static final class Swap implements FapiComponent {
        final String label;
        Swap(String label) { this.label = label; }
        @Override public String getName() { return "SWAPX"; }
        @Override public List<String> getApiList() { return List.of("swapx.health", "swapx.data"); }
        @Override public void initialize(FapiServer server) {}
        @Override public FapiResponse handleRequest(FapiRequest request, String peerId) {
            return FapiResponse.success(request.getId(), Map.of("api", request.getApi(), "label", label));
        }
        @Override public boolean isFree(String api, String peerId) { return "swapx.health".equals(api); }
    }

    @TempDir Path dir;
    final List<FudpNode> nodes = new ArrayList<>();
    final List<AutoCloseable> closers = new ArrayList<>();

    @AfterEach void tearDown() {
        for (AutoCloseable c : closers) try { c.close(); } catch (Exception ignored) { }
        for (FudpNode n : nodes) try { n.stop(); } catch (Exception ignored) { }
    }

    @Test void anExternalComponentIsMadeByItsFactoryAndRunsOnALightServer() {
        ComponentRegistry.registerComponent(TYPE, () -> new Swap("from the factory"));
        assertTrue(ComponentRegistry.isExternal("swapx@no1_nrc7"));
        assertTrue(ComponentRegistry.hasImplementation(TYPE));
        assertFalse(ComponentRegistry.isExternal("DOCK@No1_NrC7"));

        List<FapiComponent> loaded = new ComponentRegistry().loadComponents(new String[]{TYPE});
        assertEquals(1, loaded.size());
        assertEquals("from the factory", ((Swap) loaded.get(0)).label);

        // A light server runs it alone; a full one merges it as before.
        assertArrayEquals(new String[]{"SWAPX@NO1_NRC7"},
                ServiceBootstrap.resolveComponentTypes(new String[0], List.of(TYPE, "BASE@No1_NrC7"), true));
        // Publishing a light Service keeps it, under its registered name, and does not warn.
        List<String> notes = new ArrayList<>();
        assertEquals(List.of("SWAPX@NO1_NRC7"), LightService.components(List.of("swapx"), notes));
        assertTrue(notes.stream().noneMatch(n -> n.contains("won't start")), notes.toString());
    }

    @Test void builtInsAndMalformedTypesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> ComponentRegistry.registerComponent("DOCK@No1_NrC7", () -> new Swap("x")));
        assertThrows(IllegalArgumentException.class, () -> ComponentRegistry.registerComponent("SWAPX", () -> new Swap("x")));
        assertThrows(IllegalArgumentException.class,
                () -> ComponentRegistry.registerComponent("SWAPX@No1_NrC7", (java.util.function.Supplier<FapiComponent>) null));
    }

    @Test void aFreeCallNeedsNoBalanceWhileAPricedOneStillDoes() throws Exception {
        int port = 34000 + RNG.nextInt(2000);
        byte[] serverPriv = key();
        byte[] serverPub = KeyTools.prikeyToPubkey(serverPriv);
        String serverFid = KeyTools.pubkeyToFchAddr(serverPub);

        Service service = new Service();
        service.setId("swap-sid");
        service.setDealer(serverFid);
        service.setComponents(List.of(TYPE));
        service.setPricePerKB("0.001");
        Settings settings = mock(Settings.class);
        when(settings.getDbDir()).thenReturn(dir.resolve("db").toString());
        when(settings.getMainFid()).thenReturn(serverFid);
        when(settings.getSid()).thenReturn("swap-sid");
        when(settings.getService()).thenReturn(service);
        when(settings.getSettingMap()).thenReturn(new HashMap<>());
        when(settings.getClient(any(ServiceType.class))).thenReturn(null);

        FudpNode serverNode = node(serverPriv, port, "server");
        FapiServer server = new FapiServer(service, null, null, settings);
        server.setFudpNode(serverNode);
        server.initialize();
        closers.add(server::closeBalanceManager);
        assertNotNull(server.getBalanceManager(), "the server charges for requests");
        server.registerComponent(new Swap("live"));
        serverNode.setEventListener(server);
        serverNode.start();

        FudpNode clientNode = node(key(), port + 1, "client");
        clientNode.start();
        clientNode.addPeer(serverFid, serverPub, "127.0.0.1", port);
        FapiClient client = new FapiClient(clientNode, serverFid, "swap-sid");

        FapiResponse free = client.simple("swapx.health");
        assertNotNull(free);
        assertEquals(FapiCode.SUCCESS, free.getCode(), String.valueOf(free.getMessage()));
        assertTrue(free.getCharged() == null || free.getCharged() == 0L);

        FapiResponse priced = client.simple("swapx.data");
        assertNotNull(priced);
        assertEquals(FapiCode.PAYMENT_REQUIRED, priced.getCode(), "a caller with no balance pays for priced calls");
    }

    FudpNode node(byte[] priv, int port, String name) throws Exception {
        NodeConfig c = new NodeConfig();
        c.setPort(port);
        c.setMaxPacketSize(1400);
        c.setDataDir(dir.resolve(name).toString());
        FudpNode n = new FudpNode(priv, c);
        nodes.add(n);
        return n;
    }

    static byte[] key() {
        byte[] k = new byte[32];
        RNG.nextBytes(k);
        return k;
    }
}
