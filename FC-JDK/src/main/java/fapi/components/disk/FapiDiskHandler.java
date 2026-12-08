package fapi.components.disk;

import core.crypto.Hash;
import data.fcData.DiskItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import utils.DateUtils;
import utils.Hex;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Clean disk storage handler for FAPI.
 * Handles file storage with content-addressable naming (SHA256x2 hash as DID).
 * 
 * Features:
 * - Content-addressable: File name = SHA256x2(content)
 * - Hierarchical storage: {root}/{d[0:2]}/{d[2:4]}/{d[4:6]}/{d[6:8]}/{did}
 * - Atomic writes: Write to temp file, then rename
 * - Metadata in a {@link DiskMetaStore}
 * 
 * Note: This is a clean implementation, not reusing managers/DiskManager.
 */
public class FapiDiskHandler {
    
    private static final Logger log = LoggerFactory.getLogger(FapiDiskHandler.class);
    
    // DID format: 64 hex characters (SHA256x2)
    private static final Pattern DID_PATTERN = Pattern.compile("^[a-fA-F0-9]{64}$");
    
    private final Path storageRoot;
    private final DiskMetaStore metaStore;
    
    /**
     * Create a new FapiDiskHandler.
     * 
     * @param storageRoot Root directory for file storage
     * @param metaStore where file metadata is kept; null keeps none (files only)
     */
    public FapiDiskHandler(Path storageRoot, DiskMetaStore metaStore) {
        this.storageRoot = storageRoot;
        this.metaStore = metaStore;
        
        // Ensure storage root exists
        try {
            Files.createDirectories(storageRoot);
            log.info("FapiDiskHandler initialized: storageRoot={}, metadata={}", storageRoot,
                    metaStore != null ? metaStore.count() + " items" : "none");
        } catch (IOException e) {
            throw new RuntimeException("Failed to create storage root: " + storageRoot, e);
        }
    }
    
    /**
     * Store data and return metadata.
     * 
     * @param data File content
     * @param permanent If true, no expiration (carve); otherwise use dataLifeDays
     * @param dataLifeDays Expiration in days (only used if permanent=false)
     * @return DiskItem with did, size, since, expire
     * @throws IOException if storage fails
     */
    public DiskItem store(byte[] data, boolean permanent, long dataLifeDays) throws IOException {
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("Data cannot be null or empty");
        }
        
        // Compute DID (SHA256x2 of content)
        String did = computeDid(data);
        
        // Build storage path
        Path filePath = buildPath(did);
        
        // Check if file already exists — skip re-write, just extend expire
        if (Files.exists(filePath)) {
            log.debug("File already exists: did={}", did);
            DiskItem existing = getMetadata(did);
            if (existing != null) {
                return extendExpire(existing, permanent, dataLifeDays);
            }
            // A file with no metadata (placed or linked by hand): keep it when it holds
            // these bytes, so a hard link to it survives, and only record its metadata.
            if (java.util.Arrays.equals(Files.readAllBytes(filePath), data)) {
                return recordNew(did, permanent, dataLifeDays, data.length);
            }
            log.warn("Stored bytes at {} differ from their DID; rewriting", did);
        }

        // Create parent directories
        Files.createDirectories(filePath.getParent());
        
        // Atomic write: write to temp file, then rename
        Path tempFile = filePath.resolveSibling(did + ".tmp." + UUID.randomUUID().toString().substring(0, 8));
        try {
            Files.write(tempFile, data, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            Files.move(tempFile, filePath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // Clean up temp file on failure
            try {
                Files.deleteIfExists(tempFile);
            } catch (IOException ignored) {
            }
            throw e;
        }
        
        // Create metadata
        long now = System.currentTimeMillis();
        Long expire = permanent ? null : now + DateUtils.dayToLong(dataLifeDays);
        DiskItem diskItem = new DiskItem(did, now, expire, data.length);
        
        // Index to Elasticsearch
        indexMetadata(diskItem);
        
        log.info("Stored file: did={}, size={}, permanent={}", did, data.length, permanent);
        return diskItem;
    }
    
    /**
     * Retrieve file content by DID.
     * 
     * @param did SHA256x2 hash (64 hex chars)
     * @return File content bytes, or null if not found
     */
    public byte[] retrieve(String did) {
        if (!isValidDid(did)) {
            log.warn("Invalid DID format: {}", did);
            return null;
        }
        
        Path filePath = buildPath(did);
        
        if (!Files.exists(filePath)) {
            log.debug("File not found: did={}", did);
            return null;
        }
        
        try {
            byte[] content = Files.readAllBytes(filePath);
            
            // Verify content hash matches DID
            String computedDid = computeDid(content);
            if (!did.equalsIgnoreCase(computedDid)) {
                log.error("Content hash mismatch: expected={}, computed={}", did, computedDid);
                return null;
            }
            
            return content;
        } catch (IOException e) {
            log.error("Failed to read file: did={}, error={}", did, e.getMessage());
            return null;
        }
    }
    
    /**
     * Return the file's metadata.
     * 
     * @param did SHA256x2 hash
     * @return the DiskItem, or null if none is kept
     */
    public DiskItem getMetadata(String did) {
        if (!isValidDid(did)) {
            return null;
        }
        
        return metaStore == null ? null : metaStore.get(did);
    }
    
    /**
     * Check if file exists on disk.
     * 
     * @param did SHA256x2 hash
     * @return true if file exists
     */
    public boolean exists(String did) {
        if (!isValidDid(did)) {
            return false;
        }
        
        Path filePath = buildPath(did);
        return Files.exists(filePath);
    }
    
    /**
     * Check if file exists and return combined info (file + metadata).
     * 
     * @param did SHA256x2 hash
     * @return DiskCheckResult with exists flag and metadata
     */
    public DiskCheckResult check(String did) {
        if (!isValidDid(did)) {
            return new DiskCheckResult(false, null);
        }
        
        boolean fileExists = exists(did);
        DiskItem metadata = getMetadata(did);
        
        return new DiskCheckResult(fileExists, metadata);
    }
    
    /**
     * Delete file by DID.
     * 
     * @param did SHA256x2 hash
     * @return true if deletion successful
     */
    public boolean delete(String did) {
        if (!isValidDid(did)) {
            return false;
        }
        
        Path filePath = buildPath(did);
        
        try {
            boolean deleted = Files.deleteIfExists(filePath);
            if (deleted) {
                log.info("Deleted file: did={}", did);
            }
            return deleted;
        } catch (IOException e) {
            log.error("Failed to delete file: did={}, error={}", did, e.getMessage());
            return false;
        }
    }
    
    /**
     * Store data from an InputStream (streaming, avoids loading entire file into memory).
     * Writes to a temp file while computing SHA256x2 hash incrementally,
     * then renames to the content-addressed path.
     *
     * @param input       InputStream providing file content
     * @param size        Expected size of the data (used for metadata; -1 if unknown)
     * @param permanent   If true, no expiration (carve); otherwise use dataLifeDays
     * @param dataLifeDays Expiration in days (only used if permanent=false)
     * @return DiskItem with did, size, since, expire
     * @throws IOException if storage fails
     */
    public DiskItem storeFromStream(InputStream input, long size, boolean permanent, long dataLifeDays) throws IOException {
        if (input == null) {
            throw new IllegalArgumentException("InputStream cannot be null");
        }

        // Create temp directory and temp file
        Path tempDir = storageRoot.resolve("temp");
        Files.createDirectories(tempDir);
        Path tempFile = Files.createTempFile(tempDir, "upload-", ".tmp");

        long actualSize;
        byte[] didBytes;

        try {
            // Write to temp file while computing hash in a single pass
            try (OutputStream out = Files.newOutputStream(tempFile, StandardOpenOption.TRUNCATE_EXISTING)) {
                didBytes = Hash.sha256x2CopyStream(input, out);
            }
            if (didBytes == null) {
                throw new IOException("Failed to compute hash during streaming store");
            }
            actualSize = Files.size(tempFile);
        } catch (IOException e) {
            Files.deleteIfExists(tempFile);
            throw e;
        }

        String did = Hex.toHex(didBytes);

        // Build final storage path
        Path filePath = buildPath(did);

        // Check if file already exists — skip re-write, just extend expire
        if (Files.exists(filePath)) {
            log.debug("File already exists (streaming): did={}", did);
            DiskItem existing = getMetadata(did);
            if (existing != null) {
                Files.deleteIfExists(tempFile);
                return extendExpire(existing, permanent, dataLifeDays);
            }
            // A file with no metadata (placed or linked by hand): keep it when it holds
            // these bytes, so a hard link to it survives, and only record its metadata.
            if (Files.mismatch(tempFile, filePath) == -1) {
                Files.deleteIfExists(tempFile);
                return recordNew(did, permanent, dataLifeDays, actualSize);
            }
            log.warn("Stored bytes at {} differ from their DID; replacing them (streaming)", did);
        }

        // Create parent directories and atomically move
        Files.createDirectories(filePath.getParent());
        try {
            Files.move(tempFile, filePath, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            Files.deleteIfExists(tempFile);
            throw e;
        }

        // Create and index metadata
        long now = System.currentTimeMillis();
        Long expire = permanent ? null : now + DateUtils.dayToLong(dataLifeDays);
        DiskItem diskItem = new DiskItem(did, now, expire, actualSize);
        indexMetadata(diskItem);

        log.info("Stored file (streaming): did={}, size={}, permanent={}", did, actualSize, permanent);
        return diskItem;
    }

    /**
     * Store data from a byte array using the streaming path internally.
     * This wraps the byte[] in a ByteArrayInputStream and delegates to storeFromStream.
     *
     * @param data         File content
     * @param permanent    If true, no expiration (carve); otherwise use dataLifeDays
     * @param dataLifeDays Expiration in days (only used if permanent=false)
     * @return DiskItem with did, size, since, expire
     * @throws IOException if storage fails
     */
    public DiskItem storeFromBytes(byte[] data, boolean permanent, long dataLifeDays) throws IOException {
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("Data cannot be null or empty");
        }
        return storeFromStream(new ByteArrayInputStream(data), data.length, permanent, dataLifeDays);
    }

    /**
     * Get the file size for a given DID without loading into memory.
     *
     * @param did SHA256x2 hash (64 hex chars)
     * @return File size in bytes, or -1 if not found
     */
    public long getFileSize(String did) {
        if (!isValidDid(did)) {
            return -1;
        }
        Path filePath = buildPath(did);
        if (!Files.exists(filePath)) {
            return -1;
        }
        try {
            return Files.size(filePath);
        } catch (IOException e) {
            log.error("Failed to get file size: did={}, error={}", did, e.getMessage());
            return -1;
        }
    }

    // ==================== Expire Extension ====================
    
    /**
     * Extend the expire time of an existing DiskItem.
     * <p>
     * Rules:
     * <ul>
     *   <li>If existing is already permanent (expire == null): keep unchanged</li>
     *   <li>If new request is permanent (carve): upgrade to permanent (expire = null)</li>
     *   <li>If new request is non-permanent (put): extend to max(existing.expire, now + dataLifeDays)</li>
     * </ul>
     *
     * @param existing     The existing DiskItem metadata
     * @param permanent    Whether the new request is permanent (carve)
     * @param dataLifeDays Expiration in days for non-permanent requests
     * @return The updated DiskItem (same object if unchanged, or updated with new expire)
     */
    public DiskItem extendExpire(DiskItem existing, boolean permanent, long dataLifeDays) {
        Long oldExpire = existing.getExpire();
        
        // Already permanent — nothing to do
        if (oldExpire == null) {
            log.debug("DID {} is already permanent, no expire change needed", existing.getId());
            return existing;
        }
        
        // New request is carve (permanent) — upgrade to permanent
        if (permanent) {
            existing.setExpire(null);
            indexMetadata(existing);
            log.info("DID {} upgraded to permanent (was expire={})", existing.getId(), oldExpire);
            return existing;
        }
        
        // Non-permanent: extend to max(existing.expire, now + dataLifeDays)
        long now = System.currentTimeMillis();
        long newExpire = now + DateUtils.dayToLong(dataLifeDays);
        if (newExpire > oldExpire) {
            existing.setExpire(newExpire);
            indexMetadata(existing);
            log.info("DID {} expire extended: {} -> {}", existing.getId(), oldExpire, newExpire);
        } else {
            log.debug("DID {} expire not extended: existing {} >= new {}", existing.getId(), oldExpire, newExpire);
        }
        
        return existing;
    }
    
    // ==================== Unrecorded files ====================

    /** What {@link #recordUnrecordedFiles} found in the storage folder. */
    public record ScanResult(int files, int alreadyRecorded, int added, long addedBytes,
                             int mismatched, int skipped) {
        @Override
        public String toString() {
            return files + " files: " + alreadyRecorded + " already recorded, " + added + " added ("
                    + addedBytes + " bytes), " + mismatched + " whose bytes differ from their DID, "
                    + skipped + " not at a DID path";
        }
    }

    /**
     * Record metadata for every file stored at its DID path without any, such as files put
     * into the DISK folder by hand or hard-linked there from a download folder. Without
     * metadata a file can be fetched by DID but is missing from {@code disk.list}, so DISK
     * sync never copies it to other servers.
     * <p>
     * Each such file is hashed first and recorded only if its bytes hash to its name. It is
     * recorded as permanent with {@code since} = now, so servers that sync from this one
     * (paging by since) pick it up next. Files that already have metadata are not hashed.
     *
     * @param dryRun   only count what would be added
     * @param progress receives one line per added or rejected file; may be null
     */
    public ScanResult recordUnrecordedFiles(boolean dryRun, java.util.function.Consumer<String> progress)
            throws IOException {
        if (metaStore == null) throw new IllegalStateException("This DISK keeps no metadata");
        Path tempDir = storageRoot.resolve("temp");
        int files = 0, alreadyRecorded = 0, added = 0, mismatched = 0, skipped = 0;
        long addedBytes = 0;
        java.util.List<Path> paths;
        try (java.util.stream.Stream<Path> walk = Files.walk(storageRoot)) {
            paths = walk.filter(p -> !p.startsWith(tempDir) && Files.isRegularFile(p)).toList();
        }
        for (Path file : paths) {
            files++;
            String name = file.getFileName().toString();
            if (!isValidDid(name) || !buildPath(name).equals(file)) {
                skipped++;
                continue;
            }
            String did = name.toLowerCase();
            if (metaStore.get(did) != null) {
                alreadyRecorded++;
                continue;
            }
            String actual;
            try {
                actual = Hash.sha256x2(file.toFile());
            } catch (IOException e) {
                log.warn("Cannot read {}: {}", file, e.getMessage());
                skipped++;
                continue;
            }
            if (!did.equalsIgnoreCase(actual)) {
                mismatched++;
                log.warn("Unrecorded file {} hashes to {}; left unrecorded", did, actual);
                if (progress != null) progress.accept("MISMATCH " + did + " hashes to " + actual);
                continue;
            }
            long size = Files.size(file);
            if (!dryRun) recordNew(did, true, 0, size);
            added++;
            addedBytes += size;
            if (progress != null) progress.accept((dryRun ? "would add " : "added ") + did + " (" + size + " bytes)");
        }
        ScanResult result = new ScanResult(files, alreadyRecorded, added, addedBytes, mismatched, skipped);
        log.info("Unrecorded-file scan{} of {}: {}", dryRun ? " (dry run)" : "", storageRoot, result);
        return result;
    }

    // ==================== Internal Helpers ====================

    /** Record metadata for a file that is already at its DID path. */
    private DiskItem recordNew(String did, boolean permanent, long dataLifeDays, long size) {
        long now = System.currentTimeMillis();
        Long expire = permanent ? null : now + DateUtils.dayToLong(dataLifeDays);
        DiskItem item = new DiskItem(did, now, expire, size);
        indexMetadata(item);
        return item;
    }

    /**
     * Compute DID from content: SHA256x2(data) as hex string.
     */
    private String computeDid(byte[] data) {
        byte[] hash = Hash.sha256x2(data);
        return Hex.toHex(hash);
    }
    
    /**
     * Build storage path: storageRoot/ab/cd/ef/gh/did
     * Uses first 8 characters of DID as 4-level subdirectory structure.
     */
    private Path buildPath(String did) {
        String normalizedDid = did.toLowerCase();
        return storageRoot
                .resolve(normalizedDid.substring(0, 2))
                .resolve(normalizedDid.substring(2, 4))
                .resolve(normalizedDid.substring(4, 6))
                .resolve(normalizedDid.substring(6, 8))
                .resolve(normalizedDid);
    }
    
    /**
     * Validate DID format: 64 hex characters.
     */
    private boolean isValidDid(String did) {
        return did != null && DID_PATTERN.matcher(did).matches();
    }
    
    /**
     * Record DiskItem metadata.
     */
    private void indexMetadata(DiskItem diskItem) {
        if (metaStore == null) return;
        metaStore.put(diskItem);
        log.debug("Recorded metadata: did={}", diskItem.getId());
    }
    
    // ==================== Getters ====================
    
    public Path getStorageRoot() {
        return storageRoot;
    }
    
    public DiskMetaStore getMetaStore() {
        return metaStore;
    }

    /**
     * Get the local file path for a given DID.
     * This allows callers to read the file directly (e.g., for streaming)
     * without loading the entire content into memory.
     *
     * @param did SHA256x2 hash (64 hex chars)
     * @return The file path, or null if the DID is invalid or the file doesn't exist
     */
    public Path getFilePath(String did) {
        if (!isValidDid(did)) {
            log.warn("Invalid DID format: {}", did);
            return null;
        }

        Path filePath = buildPath(did);
        if (!Files.exists(filePath)) {
            log.debug("File not found: did={}", did);
            return null;
        }

        return filePath;
    }
    
    // ==================== Aggregation ====================

    /**
     * The total size (in bytes) of all stored DiskItems.
     *
     * @return total bytes stored, or 0 if no metadata is kept
     */
    public long getTotalStorageSize() {
        return metaStore == null ? 0 : metaStore.totalSize();
    }

    // ==================== Result Classes ====================
    
    /**
     * Result of check operation.
     */
    public record DiskCheckResult(boolean exists, DiskItem metadata) {
    }
}
