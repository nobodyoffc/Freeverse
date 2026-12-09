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
import java.util.concurrent.atomic.AtomicLong;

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
        /** Simulated link: each piece advances {@link #clock} by rttMs + its bytes at this speed (0 = no time). */
        final AtomicLong clock = new AtomicLong();
        long bytesPerSecond;
        long rttMs;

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
            if (bytesPerSecond > 0) clock.addAndGet(rttMs + body.length * 1000L / bytesPerSecond);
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
            Files.deleteIfExists(out.toPath()); // not the file from the round before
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
    void aPieceOfTheWrongSizeKeepsThePiecesBeforeIt() throws Exception {
        FakeServer server = new FakeServer(content) {
            @Override
            public DiskRangeDownloader.Piece fetch(long offset, long length, java.util.function.LongConsumer p)
                    throws Exception {
                return super.fetch(offset, offset == 1000 ? length - 10 : length, p);
            }
        };
        DiskRangeDownloader d = downloader();
        assertNull(d.download(did, out, part, null, server));
        assertTrue(d.getLastError().contains("expected"), d.getLastError());
        assertEquals(1000, part.length(), "only the bad piece is dropped");

        FakeServer good = new FakeServer(content);
        assertNotNull(downloader().download(did, out, part, null, good));
        assertEquals(1000, good.calls.get(0)[0], "resumed after the good piece");
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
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
    void aPartThatAlreadyHoldsTheWholeFileIsFinished() throws Exception {
        // The last attempt stopped after its last piece but before the check and move.
        part.getParentFile().mkdirs();
        Files.write(part.toPath(), content);
        FakeServer server = new FakeServer(content);
        // offset 4500 == file size: the server rejects the range; the part is whole.
        DiskItem meta = downloader().download(did, out, part, null, server);
        assertNotNull(meta, "a whole part must not be thrown away");
        assertEquals(1, server.calls.size(), "nothing downloaded again");
        assertEquals(4500L, meta.getSize());
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
        assertFalse(part.exists());
    }

    @Test
    void aFullLengthPartWithWrongBytesIsDiscarded() throws Exception {
        part.getParentFile().mkdirs();
        byte[] wrong = content.clone();
        wrong[10] ^= 1;
        Files.write(part.toPath(), wrong);
        FakeServer server = new FakeServer(content);
        assertNull(downloader().download(did, out, part, null, server));
        assertFalse(part.exists());
        assertFalse(out.exists());
        assertNotNull(downloader().download(did, out, part, null, server));
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
    }

    @Test
    void aRangedServerThatReportsNoSizeIsNotTakenForTheWholeFile() throws Exception {
        FakeServer server = new FakeServer(content);
        server.reportSize = false; // honours the range but leaves the size out
        DiskRangeDownloader d = downloader();
        assertNull(d.download(did, out, part, null, server));
        assertFalse(out.exists());
        assertTrue(d.getLastError().contains("no file size"), d.getLastError());
        assertEquals(1, server.calls.size(), "stops instead of looping");
    }

    @Test
    void anOldServerWithAFileOfExactlyOnePiece() throws Exception {
        byte[] one = Arrays.copyOf(content, (int) PIECE);
        File f = dir.resolve("one").toFile();
        Files.write(f.toPath(), one);
        String oneDid = Hex.toHex(Hash.sha256x2Bytes(f));
        File onePart = dir.resolve("parts").resolve(oneDid + ".part").toFile();
        FakeServer old = new FakeServer(one);
        old.ranged = false;
        old.reportSize = false;
        assertNotNull(downloader().download(oneDid, out, onePart, null, old));
        assertArrayEquals(one, Files.readAllBytes(out.toPath()));
    }

    @Test
    void anInterruptStopsTheDownloadAndStaysSet() throws Exception {
        FakeServer server = new FakeServer(content) {
            @Override
            public DiskRangeDownloader.Piece fetch(long offset, long length, java.util.function.LongConsumer p)
                    throws Exception {
                if (offset == 1000) {
                    Thread.currentThread().interrupt(); // the caller cancels during the retry pause
                    return new DiskRangeDownloader.Piece(408, "timeout", null, null, null);
                }
                return super.fetch(offset, length, p);
            }
        };
        DiskRangeDownloader d = new DiskRangeDownloader(PIECE, 50);
        try {
            assertNull(d.download(did, out, part, null, server));
            assertTrue(Thread.currentThread().isInterrupted(), "the interrupt must not be swallowed");
        } finally {
            Thread.interrupted();
        }
        assertEquals(1000, part.length(), "the part is kept");
    }

    @Test
    void locksAreReleasedAfterEachDownload() throws Exception {
        // A DID no other test uses, so a leaked lock would show in the count.
        byte[] own = new byte[3000];
        new Random(System.nanoTime()).nextBytes(own);
        File f = dir.resolve("own").toFile();
        Files.write(f.toPath(), own);
        String ownDid = Hex.toHex(Hash.sha256x2Bytes(f));
        File ownPart = dir.resolve("parts").resolve(ownDid + ".part").toFile();
        int before = DiskRangeDownloader.activeLocks();
        assertNotNull(downloader().download(ownDid, out, ownPart, null, new FakeServer(own)));
        assertEquals(before, DiskRangeDownloader.activeLocks(), "after a success");
        Files.delete(out.toPath()); // not already downloaded, so the failing server is asked
        FakeServer failing = new FakeServer(own);
        failing.failures.add(new int[]{0, 402});
        assertNull(downloader().download(ownDid, out, ownPart, null, failing));
        assertEquals(before, DiskRangeDownloader.activeLocks(), "after a failure");
    }

    @Test
    void noNetworkIsNotRetried() throws Exception {
        FakeServer server = new FakeServer(content);
        server.failures.add(new int[]{1, DiskRangeDownloader.NETWORK_DOWN});
        DiskRangeDownloader d = downloader();
        assertNull(d.download(did, out, part, null, server));
        assertEquals(2, server.calls.size(), "a request into no network only waits to be delivered later");
        assertEquals(1000, part.length(), "the part file is kept for the next attempt");
    }

    // ---- adaptive piece size ----

    private static final long MAX = 8 * PIECE;

    private DiskRangeDownloader adaptive(FakeServer server) {
        return new DiskRangeDownloader(PIECE, MAX, 1, server.clock::get);
    }

    private byte[] bigContent(int size) throws Exception {
        byte[] data = new byte[size];
        new Random(11).nextBytes(data);
        File f = dir.resolve("big").toFile();
        Files.write(f.toPath(), data);
        did = Hex.toHex(Hash.sha256x2Bytes(f));
        part = dir.resolve("parts").resolve(did + ".part").toFile();
        return data;
    }

    private static List<Long> lengths(FakeServer server) {
        List<Long> l = new ArrayList<>();
        for (long[] c : server.calls) l.add(c[1]);
        return l;
    }

    @Test
    void piecesGrowOnAFastLinkUpToTheCap() throws Exception {
        byte[] data = bigContent(60_000);
        FakeServer server = new FakeServer(data);
        server.bytesPerSecond = 100_000; // a piece of 8000 takes 80 ms + rtt: far under the target
        server.rttMs = 50;
        assertNotNull(adaptive(server).download(did, out, part, null, server));
        assertArrayEquals(data, Files.readAllBytes(out.toPath()));
        assertEquals(List.of(1000L, 2000L, 4000L, 8000L, 8000L), lengths(server).subList(0, 5),
                "doubling per piece, capped");
        assertTrue(lengths(server).stream().allMatch(l -> l <= MAX));
    }

    @Test
    void piecesSettleNearTheTargetTime() throws Exception {
        byte[] data = bigContent(60_000);
        FakeServer server = new FakeServer(data);
        server.bytesPerSecond = 1000; // 1000 bytes take 1.2 s with the round trip
        server.rttMs = 200;
        assertNotNull(adaptive(server).download(did, out, part, null, server));
        List<Long> l = lengths(server);
        assertEquals(2000L, l.get(1), "1.2 s for a piece: grows, but at most doubles");
        long settled = l.get(6);
        assertTrue(settled >= 3500 && settled <= 4000,
                "about what the link moves in 4 s, not the cap: " + l);
    }

    @Test
    void piecesStayAtTheSmallestOnASlowLink() throws Exception {
        byte[] data = bigContent(10_000);
        FakeServer server = new FakeServer(data);
        server.bytesPerSecond = 200; // 1000 bytes take 5 s
        assertNotNull(adaptive(server).download(did, out, part, null, server));
        assertTrue(lengths(server).stream().allMatch(l -> l == PIECE), lengths(server).toString());
    }

    @Test
    void piecesShrinkWhenTheLinkSlowsDown() throws Exception {
        byte[] data = bigContent(60_000);
        FakeServer server = new FakeServer(data) {
            @Override
            public DiskRangeDownloader.Piece fetch(long offset, long length,
                                                   java.util.function.LongConsumer progress) throws Exception {
                if (n.get() == 4) bytesPerSecond = 500; // the 5th piece (8000 bytes) takes 16 s
                return super.fetch(offset, length, progress);
            }
        };
        server.bytesPerSecond = 100_000;
        assertNotNull(adaptive(server).download(did, out, part, null, server));
        List<Long> l = lengths(server);
        assertEquals(8000L, l.get(4));
        assertEquals(2000L, l.get(5), "8000 bytes in 16 s: the next piece is what 4 s carries");
    }

    @Test
    void aFailedPieceIsRetriedAtTheSmallestSize() throws Exception {
        byte[] data = bigContent(30_000);
        FakeServer server = new FakeServer(data);
        server.bytesPerSecond = 100_000;
        server.failures.add(new int[]{3, 408}); // the 4th request (8000 bytes) times out
        assertNotNull(adaptive(server).download(did, out, part, null, server));
        List<Long> l = lengths(server);
        assertEquals(8000L, l.get(3));
        assertEquals(PIECE, l.get(4), "the retry asks for a small piece");
        assertEquals(7000L, server.calls.get(4)[0], "at the same offset");
        assertArrayEquals(data, Files.readAllBytes(out.toPath()));
    }

    @Test
    void resumesFromAPartFileOfMixedPieceSizes() throws Exception {
        byte[] data = bigContent(30_000);
        FakeServer first = new FakeServer(data);
        first.bytesPerSecond = 100_000;
        first.failures.add(new int[]{4, 408});
        first.failures.add(new int[]{5, 408});
        first.failures.add(new int[]{6, 408});
        assertNull(adaptive(first).download(did, out, part, null, first));
        assertEquals(1000 + 2000 + 4000 + 8000, part.length(), "pieces of 1, 2, 4 and 8 thousand kept");

        FakeServer second = new FakeServer(data);
        second.bytesPerSecond = 100_000;
        assertNotNull(adaptive(second).download(did, out, part, null, second));
        assertEquals(15_000L, second.calls.get(0)[0], "resumes at the end of the part file");
        assertEquals(PIECE, second.calls.get(0)[1], "starting again from a small piece");
        assertArrayEquals(data, Files.readAllBytes(out.toPath()));
    }

    @Test
    void nextPieceSizeBounds() {
        DiskRangeDownloader d = new DiskRangeDownloader(PIECE, MAX, 1, () -> 0);
        assertEquals(2000, d.nextPieceBytes(1000, 1000, 0), "no time measured: doubles");
        assertEquals(8000, d.nextPieceBytes(8000, 8000, 1), "never past the cap");
        assertEquals(1000, d.nextPieceBytes(8000, 8000, 1_000_000), "never under the floor");
        assertEquals(3000, d.nextPieceBytes(4000, 3000, 4000), "what the last speed carries in 4 s");
    }

    // ---- a file already downloaded ----

    @Test
    void anAlreadyDownloadedFileIsNotDownloadedAgain() throws Exception {
        Files.write(out.toPath(), content);
        FakeServer server = new FakeServer(content);
        DiskItem item = downloader().download(did, out, part, null, server);
        assertNotNull(item);
        assertEquals(4500L, item.getSize());
        assertTrue(server.calls.isEmpty(), "nothing fetched");
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
    }

    @Test
    void anotherFileAtTheOutputPathIsReplaced() throws Exception {
        Files.write(out.toPath(), new byte[]{1, 2, 3});
        FakeServer server = new FakeServer(content);
        assertNotNull(downloader().download(did, out, part, null, server));
        assertEquals(5, server.calls.size());
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
    }

    @Test
    void aSecondRequestWaitingAtTheLockFindsTheFinishedFile() throws Exception {
        java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        FakeServer server = new FakeServer(content) {
            @Override
            public DiskRangeDownloader.Piece fetch(long offset, long length,
                                                   java.util.function.LongConsumer progress) throws Exception {
                if (n.get() == 0) { // hold the first piece until the second request waits
                    entered.countDown();
                    assertTrue(release.await(10, java.util.concurrent.TimeUnit.SECONDS));
                }
                return super.fetch(offset, length, progress);
            }
        };
        DiskItem[] results = new DiskItem[2];
        Thread first = new Thread(() -> results[0] = downloader().download(did, out, part, null, server));
        Thread second = new Thread(() -> results[1] = downloader().download(did, out, part, null, server));
        first.start();
        assertTrue(entered.await(10, java.util.concurrent.TimeUnit.SECONDS));
        second.start();
        long deadline = System.currentTimeMillis() + 5000;
        while (second.getState() != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) Thread.sleep(5);
        assertEquals(Thread.State.BLOCKED, second.getState(), "the second request waits at the lock");
        release.countDown();
        first.join(10_000);
        second.join(10_000);
        assertNotNull(results[0]);
        assertNotNull(results[1]);
        assertEquals(5, server.calls.size(), "the file was downloaded once, not twice");
        assertArrayEquals(content, Files.readAllBytes(out.toPath()));
    }
}
