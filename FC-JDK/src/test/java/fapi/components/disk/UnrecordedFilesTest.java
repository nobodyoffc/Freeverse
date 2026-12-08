package fapi.components.disk;

import core.crypto.Hash;
import data.fcData.DiskItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import utils.Hex;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Files placed at their DID path without metadata (e.g. hard-linked from a download folder):
 * the scan records them, and a later PUT of the same bytes keeps the file (and its link).
 */
class UnrecordedFilesTest {

    @TempDir
    Path dir;

    private DiskMetaStore store;
    private FapiDiskHandler handler;
    private Path root;

    @BeforeEach
    void open() throws Exception {
        root = dir.resolve("disk");
        store = DiskMetaStore.open(dir.resolve("meta"), 100_000);
        handler = new FapiDiskHandler(root, store);
    }

    @AfterEach
    void close() throws Exception {
        store.close();
    }

    private static String did(byte[] data) {
        return Hex.toHex(Hash.sha256x2(data));
    }

    private Path pathOf(String did) {
        return root.resolve(did.substring(0, 2)).resolve(did.substring(2, 4))
                .resolve(did.substring(4, 6)).resolve(did.substring(6, 8)).resolve(did);
    }

    /** Put a file at its DID path as a hard link to {@code source}, as mirror.sh does. */
    private String link(Path source) throws Exception {
        String did = did(Files.readAllBytes(source));
        Path target = pathOf(did);
        Files.createDirectories(target.getParent());
        Files.createLink(target, source);
        return did;
    }

    private Path download(String name, String content) throws Exception {
        Path f = dir.resolve("download").resolve(name);
        Files.createDirectories(f.getParent());
        Files.write(f, content.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    @Test
    void scanRecordsUnrecordedFilesOnly() throws Exception {
        String linked = link(download("a.apk", "release a"));
        DiskItem put = handler.storeFromBytes("uploaded".getBytes(StandardCharsets.UTF_8), false, 30);

        // A file at a DID path whose bytes are something else
        String fake = did("real".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(pathOf(fake).getParent());
        Files.write(pathOf(fake), "other".getBytes(StandardCharsets.UTF_8));

        // Junk: not a DID name, a DID name in the wrong folder, a temp upload
        Files.write(root.resolve("notes.txt"), new byte[]{1});
        String loose = did("loose".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve(loose), "loose".getBytes(StandardCharsets.UTF_8));
        Files.createDirectories(root.resolve("temp"));
        Files.write(root.resolve("temp").resolve("upload-1.tmp"), new byte[]{2});

        FapiDiskHandler.ScanResult dry = handler.recordUnrecordedFiles(true, null);
        assertEquals(1, dry.added());
        assertNull(store.get(linked), "a dry run records nothing");

        List<String> lines = new ArrayList<>();
        FapiDiskHandler.ScanResult r = handler.recordUnrecordedFiles(false, lines::add);
        assertEquals(5, r.files());
        assertEquals(1, r.alreadyRecorded());
        assertEquals(1, r.added());
        assertEquals("release a".length(), r.addedBytes());
        assertEquals(1, r.mismatched());
        assertEquals(2, r.skipped());
        assertEquals(2, lines.size());

        DiskItem item = store.get(linked);
        assertNotNull(item);
        assertNull(item.getExpire(), "recorded as permanent");
        assertEquals("release a".length(), item.getSize());
        assertNotNull(item.getSince());
        assertNull(store.get(fake), "bytes that do not hash to the name are not recorded");
        assertNotNull(store.get(put.getId()));

        assertEquals(0, handler.recordUnrecordedFiles(false, null).added(), "a second scan adds nothing");
    }

    @Test
    void streamingPutKeepsALinkedFile() throws Exception {
        Path source = download("b.mp4", "video b");
        String did = link(source);
        Object inode = Files.getAttribute(source, "unix:ino");

        byte[] data = "video b".getBytes(StandardCharsets.UTF_8);
        DiskItem item = handler.storeFromStream(new ByteArrayInputStream(data), data.length, true, 30);

        assertEquals(did, item.getId());
        assertNull(item.getExpire());
        assertNotNull(store.get(did));
        assertEquals(inode, Files.getAttribute(pathOf(did), "unix:ino"), "the hard link is kept");
        assertEquals(2, Files.getAttribute(source, "unix:nlink"));
        assertFalse(Files.list(root.resolve("temp")).findAny().isPresent(), "no temp file left");
    }

    @Test
    void bytePutKeepsALinkedFile() throws Exception {
        Path source = download("c.zip", "zip c");
        String did = link(source);
        Object inode = Files.getAttribute(source, "unix:ino");

        DiskItem item = handler.store("zip c".getBytes(StandardCharsets.UTF_8), false, 30);

        assertEquals(did, item.getId());
        assertNotNull(item.getExpire());
        assertEquals(inode, Files.getAttribute(pathOf(did), "unix:ino"), "the hard link is kept");
    }

    @Test
    void putReplacesACorruptUnrecordedFile() throws Exception {
        byte[] data = "good".getBytes(StandardCharsets.UTF_8);
        String did = did(data);
        Files.createDirectories(pathOf(did).getParent());
        Files.write(pathOf(did), "bad!".getBytes(StandardCharsets.UTF_8));

        handler.storeFromStream(new ByteArrayInputStream(data), data.length, false, 30);

        assertArrayEquals(data, Files.readAllBytes(pathOf(did)));
        assertNotNull(store.get(did));
    }
}
