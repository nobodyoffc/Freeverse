package fapi.client;

import core.crypto.Hash;
import data.fcData.DiskItem;
import utils.Hex;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongConsumer;
import java.util.function.LongSupplier;

/**
 * Downloads a DISK file in pieces (ranged {@code disk.get}), appending each piece to a
 * {@code .part} file, so a download that breaks off resumes where it stopped instead
 * of starting again from byte 0.
 *
 * <p>A file's DID is the sha256x2 of its content, so pieces may come from any server
 * holding that DID, and the finished file is checked against it before it is used: a
 * mismatch discards the {@code .part} file.
 *
 * <p>A server that predates ranged {@code disk.get} ignores the range and sends the
 * whole file. That is detected without ambiguity: past byte 0 a correct piece is always
 * smaller than the file, so a reply exactly the file's size is the whole file.
 *
 * <p>Piece size adapts to the link: each piece is sized to take about
 * {@link #TARGET_PIECE_MS} at the speed of the one before, at most doubling per piece,
 * between {@link #PIECE_BYTES} and {@link #MAX_PIECE_BYTES}. Each piece costs a round
 * trip of idle time, which on a fast link was about half of every 1 MiB piece; on a slow
 * link pieces stay at 1 MiB, so a broken-off piece loses little.
 */
public final class DiskRangeDownloader {

    private static final Logger log = LoggerFactory.getLogger(DiskRangeDownloader.class);

    /** Bytes requested for the first piece, and the least ever requested per piece. */
    public static final long PIECE_BYTES = 1024L * 1024;
    /** The most requested per piece (messages up to 16 MB are held in memory by FUDP). */
    public static final long MAX_PIECE_BYTES = 8L * 1024 * 1024;
    /** How long a piece should take: the next piece is sized from the last one's speed. */
    static final long TARGET_PIECE_MS = 4000;
    /** Tries per piece for timeouts and network errors before giving up (the .part is kept). */
    public static final int PIECE_ATTEMPTS = 3;
    /**
     * The piece could not be sent at all: this device has no usable network. Not
     * retried — a request fired into no network only waits to be delivered later,
     * when nobody wants its answer. The part file is kept for the next attempt.
     */
    public static final int NETWORK_DOWN = 599;
    /** Response codes worth retrying: timeouts, overload, transport failures. */
    private static final Set<Integer> RETRYABLE = Set.of(408, 429, 500, 502, 503, 504);

    /**
     * One download of a given DID at a time in this process: they would share its .part
     * file. An entry lives only while some download of its DID runs or waits.
     */
    private static final ConcurrentHashMap<String, DidLock> LOCKS = new ConcurrentHashMap<>();

    private static final class DidLock {
        int users; // guarded by LOCKS.compute on its key
    }

    /** Number of DIDs with a download running or waiting (for tests). */
    static int activeLocks() {
        return LOCKS.size();
    }

    /** The result of fetching one range. */
    public static final class Piece {
        final int code;          // 0 = success; otherwise a FAPI/HTTP-like code
        final String message;
        final DiskItem meta;     // the server's metadata (its size is the whole file's)
        final File data;         // the bytes received (may be the whole file, from an old server)
        final Long charged;

        public Piece(int code, String message, DiskItem meta, File data, Long charged) {
            this.code = code;
            this.message = message;
            this.meta = meta;
            this.data = data;
            this.charged = charged;
        }
    }

    /** Fetches {@code length} bytes at {@code offset} into a temporary file. */
    public interface PieceFetcher {
        Piece fetch(long offset, long length, LongConsumer progress) throws Exception;
    }

    /** Why the last {@link #download} failed, or null. */
    private String lastError;
    private DiskItem meta;
    private long charged;
    private final long pieceBytes;
    private final long maxPieceBytes;
    private final long retryDelayMs;
    private final LongSupplier clockMs;

    public DiskRangeDownloader() {
        this(PIECE_BYTES, MAX_PIECE_BYTES, 2000, () -> System.nanoTime() / 1_000_000);
    }

    /** Fixed piece size (for tests). */
    DiskRangeDownloader(long pieceBytes, long retryDelayMs) {
        this(pieceBytes, pieceBytes, retryDelayMs, () -> System.nanoTime() / 1_000_000);
    }

    DiskRangeDownloader(long pieceBytes, long maxPieceBytes, long retryDelayMs, LongSupplier clockMs) {
        this.pieceBytes = pieceBytes;
        this.maxPieceBytes = Math.max(pieceBytes, maxPieceBytes);
        this.retryDelayMs = retryDelayMs;
        this.clockMs = clockMs;
    }

    /**
     * The next piece's size: what the last piece's speed delivers in {@link #TARGET_PIECE_MS},
     * at most twice the last request, within [{@code pieceBytes}, {@code maxPieceBytes}].
     */
    long nextPieceBytes(long requested, long received, long elapsedMs) {
        long target = elapsedMs <= 0 ? Long.MAX_VALUE : received * TARGET_PIECE_MS / elapsedMs;
        long next = Math.min(target, requested * 2);
        return Math.max(pieceBytes, Math.min(maxPieceBytes, next));
    }

    public String getLastError() {
        return lastError;
    }

    /** Total charged by the server over all pieces of the last download. */
    public long getCharged() {
        return charged;
    }

    /**
     * Download {@code did} into {@code outputFile}, resuming from {@code partFile}.
     *
     * @param progress receives the bytes held so far (including any resumed part); may be null
     * @return the server's metadata on success; null on failure, with the .part kept
     *         for the next attempt unless it was found to be wrong
     */
    public DiskItem download(String did, File outputFile, File partFile, LongConsumer progress,
                             PieceFetcher fetcher) {
        lastError = null;
        meta = null;
        charged = 0;
        String key = did.toLowerCase();
        DidLock lock = LOCKS.compute(key, (k, l) -> {
            if (l == null) l = new DidLock();
            l.users++;
            return l;
        });
        try {
            synchronized (lock) {
                try {
                    return downloadLocked(did, outputFile, partFile, progress, fetcher);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt(); // the caller is cancelling: let it see that
                    lastError = "Download interrupted";
                    log.warn("{}: {}; the next download resumes from the part file", did, lastError);
                    return null;
                } catch (Exception e) {
                    lastError = "Download failed: " + e.getMessage();
                    log.warn("{}: {}", did, lastError);
                    return null;
                }
            }
        } finally {
            LOCKS.compute(key, (k, l) -> l == null || --l.users <= 0 ? null : l);
        }
    }

    private DiskItem downloadLocked(String did, File outputFile, File partFile, LongConsumer progress,
                                    PieceFetcher fetcher) throws Exception {
        // Two requests for the same file (two taps, or a thumbnail and the viewer) meet at
        // the lock: the second waits, then finds the first one's finished file. Only a file
        // already here is hashed, so a normal download costs nothing extra.
        if (outputFile.exists() && outputFile.length() > 0 && matchesDid(outputFile, did)) {
            long have = outputFile.length();
            log.info("{}: already downloaded ({} bytes), by a download that held the lock before this one", did, have);
            return new DiskItem(did, null, null, have);
        }
        File dir = partFile.getParentFile();
        if (dir != null) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        long total = -1;
        int failures = 0;
        long next = pieceBytes; // this piece's size; adapts to the link once the file's size is known
        long resumedFrom = partFile.exists() ? partFile.length() : 0;
        if (resumedFrom > 0) {
            log.info("{}: resuming at {} bytes", did, resumedFrom);
        }
        while (true) {
            long offset = partFile.exists() ? partFile.length() : 0;
            if (total >= 0) {
                if (offset == total) break;
                if (offset > total) { // longer than the file: not this file's bytes
                    discard(partFile, did, "part file is longer than the file");
                    return null;
                }
            }
            // Until the size is known, always exactly pieceBytes: the no-size check below
            // relies on it.
            long want = total >= 0 ? Math.min(next, total - offset) : pieceBytes;
            final long base = offset;
            long started = clockMs.getAsLong();
            Piece piece = fetcher.fetch(offset, want,
                    progress == null ? null : bytes -> progress.accept(base + bytes));
            long elapsedMs = clockMs.getAsLong() - started;
            if (piece == null || piece.code != 0) {
                int code = piece == null ? 500 : piece.code;
                String msg = piece == null ? "no response" : piece.message;
                deleteQuietly(piece != null ? piece.data : null);
                if (code == 400 && offset > 0) {
                    // The server rejects the range itself: the offset is at or past the
                    // end of its file. If the part already holds the whole file (the last
                    // attempt stopped after its last piece but before the check), finish
                    // it. Otherwise our part file cannot be right: start over next time.
                    if (matchesDid(partFile, did)) {
                        log.info("{}: the part file already holds the whole file", did);
                        if (meta == null) meta = new DiskItem(did, null, null, offset);
                        return finish(did, partFile, outputFile, offset, resumedFrom);
                    }
                    discard(partFile, did, "server rejected range at " + offset + ": " + msg);
                    return null;
                }
                next = pieceBytes; // a failed piece: back to small pieces
                if (RETRYABLE.contains(code) && ++failures < PIECE_ATTEMPTS) {
                    log.warn("{}: piece at {} failed ({} {}), retry {} of {}",
                            did, offset, code, msg, failures, PIECE_ATTEMPTS - 1);
                    Thread.sleep(retryDelayMs * failures);
                    continue;
                }
                lastError = "code " + code + ": " + msg;
                log.warn("{}: stopped at {} bytes ({}); the next download resumes there",
                        did, offset, lastError);
                return null;
            }
            failures = 0;
            if (piece.charged != null) charged += piece.charged;
            if (piece.meta != null) meta = piece.meta;
            long received = piece.data != null && piece.data.exists() ? piece.data.length() : 0;
            Long size = piece.meta != null ? piece.meta.getSize() : null;

            if (size == null) {
                // A server that reports no size predates ranges and sent the whole file,
                // which replaces whatever the part file held. Before the size is known we
                // always ask for a whole piece, and a ranged server sends exactly that: a
                // reply of another length can only be the whole file. One of exactly a
                // piece's length is the whole file only if it hashes to the DID.
                if (received == want && !matchesDid(piece.data, did)) {
                    deleteQuietly(piece.data);
                    lastError = "the server reported no file size for piece at " + offset;
                    log.warn("{}: {}; stopped, keeping {} bytes", did, lastError, offset);
                    return null;
                }
                move(piece.data, partFile);
                total = received;
                continue;
            }
            // A reply as long as the file is the whole file: an old server that ignored
            // the range, or a file that fits in one piece. (A ranged reply past byte 0 is
            // always shorter.) It replaces whatever the part file held.
            if (received == size) {
                move(piece.data, partFile);
                total = received;
                continue;
            }
            long expected = Math.min(want, size - offset);
            if (received != expected) {
                // Drop only this piece: the bytes already held are checked against the
                // DID at the end anyway.
                deleteQuietly(piece.data);
                lastError = "piece at " + offset + " is " + received + " bytes, expected " + expected;
                log.warn("{}: {}; stopped, keeping {} bytes", did, lastError, offset);
                return null;
            }
            append(piece.data, partFile);
            deleteQuietly(piece.data);
            total = size;
            long resized = nextPieceBytes(want, received, elapsedMs);
            if (resized != next) {
                log.info("{}: {} bytes took {} ms; next pieces {} KB", did, received, elapsedMs, resized / 1024);
            }
            next = resized;
        }

        return finish(did, partFile, outputFile, total, resumedFrom);
    }

    /** Check the whole part file against the DID and make it the output. */
    private DiskItem finish(String did, File partFile, File outputFile, long total, long resumedFrom)
            throws IOException {
        String got = Hex.toHex(Hash.sha256x2Bytes(partFile));
        if (!did.equalsIgnoreCase(got)) {
            discard(partFile, did, "content hash " + got + " does not match");
            return null;
        }
        move(partFile, outputFile);
        log.info("{}: complete, {} bytes ({} resumed)", did, total, resumedFrom);
        return meta;
    }

    private static boolean matchesDid(File f, String did) throws IOException {
        return f != null && f.exists() && did.equalsIgnoreCase(Hex.toHex(Hash.sha256x2Bytes(f)));
    }

    private void discard(File partFile, String did, String why) {
        lastError = why;
        log.warn("{}: {}; discarding the partial download", did, why);
        deleteQuietly(partFile);
    }

    private static void append(File piece, File partFile) throws IOException {
        try (InputStream in = new FileInputStream(piece);
             OutputStream out = new FileOutputStream(partFile, true)) {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
        }
    }

    private static void move(File from, File to) throws IOException {
        File dir = to.getParentFile();
        if (dir != null) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // Different file systems: copy, then delete.
            Files.copy(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
            deleteQuietly(from);
        }
    }

    private static void deleteQuietly(File f) {
        if (f != null && f.exists()) //noinspection ResultOfMethodCallIgnored
            f.delete();
    }
}
