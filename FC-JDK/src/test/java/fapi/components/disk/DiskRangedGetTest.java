package fapi.components.disk;

import config.Settings;
import core.crypto.KeyTools;
import data.fcData.DiskItem;
import data.feipData.ServiceType;
import fapi.client.FapiClient;
import fapi.components.DiskComponent;
import fapi.message.FapiRequest;
import fapi.message.UnifiedCodec.UnifiedResponse;
import fapi.service.FapiServer;
import fudp.node.FudpNode;
import fudp.node.NodeConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Ranged disk.get against a real FAPI server over FUDP on localhost: the server sends
 * only the requested range and always reports the file's size; the client downloads in
 * pieces and resumes from a partial file.
 */
class DiskRangedGetTest {

    static final SecureRandom RNG = new SecureRandom();

    @TempDir
    Path dir;
    final List<FudpNode> nodes = new ArrayList<>();
    final List<AutoCloseable> closers = new ArrayList<>();

    byte[] content;
    String did;
    FapiClient client;

    @AfterEach
    void tearDown() {
        for (AutoCloseable c : closers) {
            try { c.close(); } catch (Exception ignored) { }
        }
        for (FudpNode n : nodes) {
            try { n.stop(); } catch (Exception ignored) { }
        }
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

    @BeforeEach
    void setUp() throws Exception {
        int port = 31000 + RNG.nextInt(2000);
        byte[] srcPriv = key();
        byte[] srcPub = KeyTools.prikeyToPubkey(srcPriv);
        String srcFid = KeyTools.pubkeyToFchAddr(srcPub);
        FudpNode srcNode = node(srcPriv, port, "src-node");
        Settings settings = mock(Settings.class);
        when(settings.getMainFid()).thenReturn(srcFid);
        when(settings.getSid()).thenReturn("srcsid");
        when(settings.getDbDir()).thenReturn(dir.resolve("src-db").toString());
        when(settings.getClient(any(ServiceType.class))).thenReturn(null);
        FapiServer server = new FapiServer(settings);
        server.setFudpNode(srcNode);
        server.initialize();
        DiskComponent disk = new DiskComponent();
        server.registerComponent(disk);
        closers.add(() -> disk.close(1000));
        srcNode.setEventListener(server);
        srcNode.start();

        content = new byte[3 * 1024 * 1024 + 12345]; // three full pieces and a short one
        RNG.nextBytes(content);
        did = disk.getDiskHandler().storeFromBytes(content, true, 30).getId();

        FudpNode clientNode = node(key(), port + 1, "client-node");
        clientNode.start();
        clientNode.addPeer(srcFid, srcPub, "127.0.0.1", port);
        client = new FapiClient(clientNode, srcFid, "srcsid");
    }

    private UnifiedResponse rangedGet(Long offset, Long length) {
        Map<String, Object> params = new HashMap<>();
        params.put("id", did);
        if (offset != null) params.put("offset", offset);
        if (length != null) params.put("length", length);
        return client.requestWithBinaryData(FapiRequest.operation("disk.get", params), null, 30);
    }

    @Test
    void theServerSendsOnlyTheRangeAndReportsTheFileSize() throws Exception {
        UnifiedResponse r = rangedGet(1000L, 5000L);
        assertEquals(0, r.response().getCode());
        assertArrayEquals(Arrays.copyOfRange(content, 1000, 6000), r.binaryData());
        DiskItem meta = utils.ObjectUtils.objectToClass(r.response().getData(), DiskItem.class);
        assertEquals(content.length, meta.getSize());

        // clipped at the end
        UnifiedResponse tail = rangedGet((long) content.length - 10, 1_000_000L);
        assertArrayEquals(Arrays.copyOfRange(content, content.length - 10, content.length), tail.binaryData());

        // no range: the whole file, as before
        UnifiedResponse whole = rangedGet(null, null);
        assertArrayEquals(content, whole.binaryData());

        // offset at or past the end, or a non-positive length: refused
        assertEquals(400, rangedGet((long) content.length, 10L).response().getCode());
        assertEquals(400, rangedGet(-1L, 10L).response().getCode());
        assertEquals(400, rangedGet(0L, 0L).response().getCode());
    }

    @Test
    void downloadsInPiecesAndResumesFromAPartialFile() throws Exception {
        File out = dir.resolve("out.bin").toFile();
        File part = dir.resolve("parts").resolve(did + ".part").toFile();

        assertNotNull(client.diskGet(did, out, null, part), String.valueOf(client.getLastError()));
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
        assertFalse(part.exists());

        // An earlier attempt broke off after 1.5 MB.
        Files.delete(out.toPath());
        part.getParentFile().mkdirs();
        Files.write(part.toPath(), Arrays.copyOf(content, 1_500_000));
        List<Long> progress = new ArrayList<>();
        assertNotNull(client.diskGet(did, out, progress::add, part), String.valueOf(client.getLastError()));
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
        assertTrue(progress.get(0) > 1_500_000, "progress starts from what was already held: " + progress.get(0));

        // A wrong partial file is caught by the hash check and thrown away.
        Files.delete(out.toPath());
        byte[] wrong = Arrays.copyOf(content, 1_000_000);
        wrong[10] ^= 1;
        Files.write(part.toPath(), wrong);
        assertNull(client.diskGet(did, out, null, part));
        assertFalse(part.exists());
        assertFalse(out.exists());
        assertNotNull(client.diskGet(did, out, null, part));
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
    }
}
