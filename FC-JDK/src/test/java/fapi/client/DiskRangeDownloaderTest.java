package fapi.client;

import core.crypto.Hash;
import data.fcData.DiskItem;
import utils.Hex;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The piece loop of resumable DISK downloads, against a fake server: resuming, retries,
 * old servers that ignore the range, and wrong bytes.
 */
public class DiskRangeDownloaderTest {

    private static final long PIECE = 1000;

    @TempDir
    Path dir;

    private byte[] content;
    private String did;
    private File out;
    private File part;

    @BeforeEach
    void setUp() throws Exception {
        content = new byte[4500]; // 4 full pieces and a short one
        new Random(7).nextBytes(content);
        File f = dir.resolve("content").toFile();
        Files.write(f.toPath(), content);
        did = Hex.toHex(Hash.sha256x2Bytes(f));
        out = dir.resolve("out").toFile();
        part = dir.resolve("parts").resolve(did + ".part").toFile();
    }

    /** A fake DISK server holding {@code data}; {@code ranged=false} acts like a server from before ranges. */
    private class FakeServer implements DiskRangeDownloader.PieceFetcher {
        final byte[] data;
        boolean ranged = true;
        boolean reportSize = true;
        /** Fail these calls (0-based) with the given code. */
        final List<int[]> failures = new ArrayList<>();
        final List<long[]> calls = new ArrayList<>();
        final AtomicInteger n = new AtomicInteger();

        FakeServer(byte[] data) {
            this.data = data;
        }

        @Override
        public DiskRangeDownloader.Piece fetch(long offset, long length, java.util.function.LongConsumer progress)
                throws Exception {
            int call = n.getAndIncrement();
            calls.add(new long[]{offset, length});
            for (int[] f : failures) {
                if (f[0] == call) return new DiskRangeDownloader.Piece(f[1], "fail " + f[1], null, null, null);
            }
            byte[] body;
            if (!ranged) {
                body = data;
            } else {
                if (offset >= data.length) return new DiskRangeDownloader.Piece(400, "bad range", null, null, null);
                body = Arrays.copyOfRange(data, (int) offset, (int) Math.min(data.length, offset + length));
            }
            File piece = Files.createTempFile(dir, "piece", ".tmp").toFile();
            Files.write(piece.toPath(), body);
            if (progress != null) progress.accept(body.length);
            DiskItem meta = new DiskItem();
            if (reportSize) meta.setSize((long) data.length);
            return new DiskRangeDownloader.Piece(0, null, meta, piece, 1L);
        }
    }

    private DiskRangeDownloader downloader() {
        return new DiskRangeDownloader(PIECE, 1);
    }

    @Test
    void downloadsInPiecesAndChecksTheHash() throws Exception {
        FakeServer server = new FakeServer(content);
        List<Long> progress = new ArrayList<>();
        DiskRangeDownloader d = downloader();
        assertNotNull(d.download(did, out, part, progress::add, server));
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
        assertFalse(part.exists(), "the part file became the output");
        assertEquals(5, server.calls.size());
        assertArrayEquals(new long[]{4000, 500}, server.calls.get(4), "the last piece asks for only what is left");
        assertEquals(5, d.getCharged(), "charges add up over the pieces");
        assertEquals(4500L, progress.get(progress.size() - 1), "progress counts the whole file");
    }

    @Test
    void resumesWhereTheLastAttemptStopped() throws Exception {
        FakeServer server = new FakeServer(content);
        // pieces 0 and 1 arrive; piece 2 times out three times in a row
        server.failures.add(new int[]{2, 408});
        server.failures.add(new int[]{3, 408});
        server.failures.add(new int[]{4, 408});
        DiskRangeDownloader d = downloader();
        assertNull(d.download(did, out, part, null, server));
        assertEquals(2000, part.length(), "the part file is kept");
        assertFalse(out.exists());

        FakeServer next = new FakeServer(content); // e.g. another server holding the same DID
        List<Long> progress = new ArrayList<>();
        assertNotNull(downloader().download(did, out, part, progress::add, next));
        assertEquals(2000, next.calls.get(0)[0], "resumed at the part file's end");
        assertEquals(3, next.calls.size());
        assertTrue(progress.get(0) > 2000, "progress starts from what was already held");
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
    }

    @Test
    void retriesATimedOutPieceQuietly() throws Exception {
        FakeServer server = new FakeServer(content);
        server.failures.add(new int[]{1, 408});
        server.failures.add(new int[]{2, 503});
        assertNotNull(downloader().download(did, out, part, null, server));
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
        assertEquals(1000, server.calls.get(1)[0]);
        assertEquals(1000, server.calls.get(3)[0], "the same piece again after two failures");
    }

    @Test
    void doesNotRetryAServerRefusal() throws Exception {
        FakeServer server = new FakeServer(content);
        server.failures.add(new int[]{1, 402});
        DiskRangeDownloader d = downloader();
        assertNull(d.download(did, out, part, null, server));
        assertEquals(2, server.calls.size(), "payment required is not retried");
        assertEquals(1000, part.length());
        assertTrue(d.getLastError().contains("402"), d.getLastError());
    }

    @Test
    void anOldServerSendsTheWholeFileFromTheStart() throws Exception {
        FakeServer old = new FakeServer(content);
        old.ranged = false;
        old.reportSize = false;
        assertNotNull(downloader().download(did, out, part, null, old));
        assertEquals(1, old.calls.size());
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
    }

    @Test
    void anOldServerIgnoringTheRangeOnResumeStillGivesTheFile() throws Exception {
        FakeServer server = new FakeServer(content);
        server.failures.add(new int[]{2, 404});
        assertNull(downloader().download(did, out, part, null, server));
        assertEquals(2000, part.length());

        for (boolean reportSize : new boolean[]{true, false}) {
            Files.write(part.toPath(), Arrays.copyOf(content, 2000));
            FakeServer old = new FakeServer(content);
            old.ranged = false;
            old.reportSize = reportSize;
            assertNotNull(downloader().download(did, out, part, null, old), "reportSize=" + reportSize);
            assertEquals(1, old.calls.size(), "one whole-file reply, not appended to the part");
            assertArrayEquals(content, Files.readAllBytes(out.toPath()));
        }
    }

    @Test
    void wrongBytesAreDiscardedNotKept() throws Exception {
        byte[] other = content.clone();
        other[3000] ^= 1; // a server with corrupted bytes in piece 3
        FakeServer bad = new FakeServer(other);
        DiskRangeDownloader d = downloader();
        assertNull(d.download(did, out, part, null, bad));
        assertFalse(part.exists(), "a part that fails the hash check is thrown away");
        assertFalse(out.exists());
        assertTrue(d.getLastError().contains("hash"), d.getLastError());

        assertNotNull(downloader().download(did, out, part, null, new FakeServer(content)));
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
    }

    @Test
    void aPieceOfTheWrongSizeDiscardsThePart() throws Exception {
        FakeServer server = new FakeServer(content) {
            @Override
            public DiskRangeDownloader.Piece fetch(long offset, long length, java.util.function.LongConsumer p)
                    throws Exception {
                return super.fetch(offset, offset == 1000 ? length - 10 : length, p);
            }
        };
        DiskRangeDownloader d = downloader();
        assertNull(d.download(did, out, part, null, server));
        assertFalse(part.exists());
        assertTrue(d.getLastError().contains("expected"), d.getLastError());
    }

    @Test
    void aRejectedRangeOnResumeStartsOver() throws Exception {
        // A part file longer than the server's copy: the server answers 400.
        part.getParentFile().mkdirs();
        Files.write(part.toPath(), new byte[5000]);
        FakeServer server = new FakeServer(content);
        assertNull(downloader().download(did, out, part, null, server));
        assertFalse(part.exists());
        assertNotNull(downloader().download(did, out, part, null, server));
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
    }

    @Test
    void aStalePartThatIsAlreadyCompleteIsChecked() throws Exception {
        part.getParentFile().mkdirs();
        Files.write(part.toPath(), content);
        FakeServer server = new FakeServer(content);
        // offset 4500 == file size: the server rejects the range, the part is discarded,
        // and the next attempt downloads it afresh. Nothing wrong is ever used.
        DiskItem first = downloader().download(did, out, part, null, server);
        if (first == null) {
            assertNotNull(downloader().download(did, out, part, null, server));
        }
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
    }
}
