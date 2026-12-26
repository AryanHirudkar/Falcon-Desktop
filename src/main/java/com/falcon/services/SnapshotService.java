package com.falcon.services;

import com.falcon.app.FailureLog;

import java.nio.file.InvalidPathException;
import com.falcon.app.AppPaths;
import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Snapshot;
import com.falcon.models.SnapshotItem;
import com.falcon.models.User;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Independent Checkpoint & Snapshot Service.
 * Provides manual, immutable milestones separate from automatic file version history.
 */
public class SnapshotService {

public static final String CHECKPOINT_ROOT = AppPaths.getCheckpointDir();
    private static final DateTimeFormatter TIMESTAMP_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ActivityService activityService = new ActivityService();
    private final SupabaseStorageService supabaseStorageService;
    private final UserService userService;
    private final ExecutorService uploadExecutor;

    public enum RestoreMode {
        EXACT,       // Default: Restores captured files & structure, removes uncaptured items created later in scope
        SAVED_ONLY   // Restores captured files & structure, leaves uncaptured later items untouched
    }

    public static class RestorePlan {
        private final Snapshot snapshot;
        private final RestoreMode mode;
        private final Path scopeRoot;
        private final List<SnapshotItem> toReplace = new ArrayList<>();
        private final List<SnapshotItem> toAdd = new ArrayList<>();
        private final List<SnapshotItem> unchanged = new ArrayList<>();
        private final List<Path> toDelete = new ArrayList<>();
        private final List<SnapshotItem> directoriesToCreate = new ArrayList<>();
        private final List<String> warnings = new ArrayList<>();

        public RestorePlan(Snapshot snapshot, RestoreMode mode, Path scopeRoot) {
            this.snapshot = snapshot;
            this.mode = mode;
            this.scopeRoot = scopeRoot;
        }

        public Snapshot getSnapshot() { return snapshot; }
        public RestoreMode getMode() { return mode; }
        public Path getScopeRoot() { return scopeRoot; }
        public List<SnapshotItem> getToReplace() { return toReplace; }
        public List<SnapshotItem> getToAdd() { return toAdd; }
        public List<SnapshotItem> getUnchanged() { return unchanged; }
        public List<Path> getToDelete() { return toDelete; }
        public List<SnapshotItem> getDirectoriesToCreate() { return directoriesToCreate; }
        public List<String> getWarnings() { return warnings; }

        public int getTotalModifications() {
            return toReplace.size() + toAdd.size() + toDelete.size();
        }

        public boolean hasDestructiveChanges() {
            return !toDelete.isEmpty();
        }
    }

    public static class RestoreResult {
        private final boolean success;
        private final String message;
        private final int replacedCount;
        private final int addedCount;
        private final int deletedCount;
        private final List<String> failedPaths;

        public RestoreResult(boolean success, String message, int replacedCount, int addedCount, int deletedCount, List<String> failedPaths) {
            this.success = success;
            this.message = message;
            this.replacedCount = replacedCount;
            this.addedCount = addedCount;
            this.deletedCount = deletedCount;
            this.failedPaths = (failedPaths != null) ? failedPaths : Collections.emptyList();
        }

        public static RestoreResult success(String message, int replaced, int added, int deleted) {
            return new RestoreResult(true, message, replaced, added, deleted, Collections.emptyList());
        }

        public static RestoreResult failure(String message, List<String> failedPaths) {
            return new RestoreResult(false, message, 0, 0, 0, failedPaths);
        }

        public boolean isSuccess() { return success; }
        public String getMessage() { return message; }
        public int getReplacedCount() { return replacedCount; }
        public int getAddedCount() { return addedCount; }
        public int getDeletedCount() { return deletedCount; }
        public List<String> getFailedPaths() { return failedPaths; }
    }

    public SnapshotService() {
        this(new SupabaseStorageService(), new UserService());
    }

    public SnapshotService(SupabaseStorageService supabaseStorageService) {
        this(supabaseStorageService, new UserService());
    }

    public SnapshotService(SupabaseStorageService supabaseStorageService, UserService userService) {
        this.supabaseStorageService = (supabaseStorageService != null) ? supabaseStorageService : new SupabaseStorageService();
        this.userService = (userService != null) ? userService : new UserService();
        this.uploadExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "checkpoint-upload");
            t.setDaemon(true);
            return t;
        });
    }

    // ─────────────────────────────────────────────────────────────
    //  Creation Workflows
    // ─────────────────────────────────────────────────────────────

    /**
     * Creates an independent Folder/Project Checkpoint.
     * Captures the full directory structure and file contents within folderPath.
     */
    public Snapshot createFolderCheckpoint(int userId, int folderId, Path folderPath,
                                           String name, String description) throws com.falcon.exceptions.LimitExceededException {
        return createCheckpointInternal(userId, folderId, folderPath, Snapshot.SCOPE_FOLDER, name, description);
    }

    /**
     * Creates an independent File Checkpoint.
     * Captures the content and state of a single selected file.
     */
    public Snapshot createFileCheckpoint(int userId, int folderId, Path filePath,
                                         String name, String description) throws com.falcon.exceptions.LimitExceededException {
        return createCheckpointInternal(userId, folderId, filePath, Snapshot.SCOPE_FILE, name, description);
    }

    /**
     * Legacy / General entry point: creates a snapshot for folderId.
     * If folder exists on disk, creates a full independent folder checkpoint.
     * If folder is not on disk (e.g. mock DB in isolated tests), falls back to capturing existing backups.
     */
    public Snapshot createSnapshot(int userId, int folderId, String name, String description) throws com.falcon.exceptions.LimitExceededException {
        if (name == null || name.trim().isEmpty()) {
            return null;
        }
        name = name.trim();

        // Check if folder exists on disk
        Folder folder = getFolderById(folderId, userId);
        if (folder != null && folder.getFolderPath() != null) {
            Path path = Paths.get(folder.getFolderPath());
            if (Files.exists(path) && Files.isDirectory(path)) {
                return createFolderCheckpoint(userId, folderId, path, name, description);
            }
        }

        // Fallback for isolated test envs or legacy folder without disk dir
        return createLegacySnapshot(userId, folderId, name, description);
    }

    private Snapshot createCheckpointInternal(int userId, int folderId, Path targetPath,
                                              String scope, String name, String description) throws com.falcon.exceptions.LimitExceededException {
        if (name == null || name.trim().isEmpty()) {
            return null;
        }
        name = name.trim();

        if (targetPath == null || !Files.exists(targetPath)) {
            System.err.println("[CHECKPOINT] Cannot create checkpoint: target path does not exist: " + targetPath);
            return null;
        }

        // Enforce user plan limits
        enforceCheckpointLimit(userId, folderId);

        String createdAt = LocalDateTime.now().format(TIMESTAMP_FORMAT);
        String normTargetPath = targetPath.toAbsolutePath().normalize().toString();

        try (Connection conn = DatabaseManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                if (folderId > 0 && !verifyFolderOwnership(conn, folderId, userId)) {
                    conn.rollback();
                    return null;
                }

                if (snapshotNameExists(conn, userId, folderId, name)) {
                    conn.rollback();
                    return null;
                }

                // Collect items to capture
                List<SnapshotItem> capturedItems = new ArrayList<>();
                long totalBytes = 0L;
                int fileCount = 0;

                String cloudUid = resolveCloudUserId(userId);

                if (Snapshot.SCOPE_FILE.equalsIgnoreCase(scope)) {
                    if (Files.isDirectory(targetPath)) {
                        conn.rollback();
                        throw new IllegalArgumentException("File checkpoint target cannot be a directory");
                    }
                    String hash = computeSHA256(targetPath);
                    if (hash == null) {
                        conn.rollback();
                        return null;
                    }
                    long size = Files.size(targetPath);
                    Path storageObj = storeContentLocally(userId, targetPath, hash);
                    String remotePath = (cloudUid != null) ? cloudUid + "/checkpoints/" + hash : null;

                    SnapshotItem item = new SnapshotItem(0, targetPath.getFileName().toString(),
                            normTargetPath, size, hash, storageObj.toString(), remotePath, false, createdAt);
                    capturedItems.add(item);
                    totalBytes = size;
                    fileCount = 1;
                } else {
                    // Folder scope: scan directory tree
                    try (Stream<Path> stream = Files.walk(targetPath)) {
                        List<Path> allPaths = stream.collect(Collectors.toList());
                        for (Path p : allPaths) {
                            if (p.equals(targetPath)) continue;

                            String rel = targetPath.relativize(p).toString().replace('\\', '/');
                            if (rel.startsWith(".git/") || rel.equals(".git") || rel.startsWith(".falcon/")
                                    || rel.contains("data/checkpoints") || rel.contains("data/backups")) {
                                continue;
                            }

                            if (Files.isDirectory(p)) {
                                SnapshotItem dirItem = new SnapshotItem(0, rel, p.toAbsolutePath().normalize().toString(),
                                        0L, "DIR", null, null, true, createdAt);
                                capturedItems.add(dirItem);
                            } else if (Files.isRegularFile(p)) {
                                if (FolderMonitorService.isTemporaryOrIgnoredFile(p)) {
                                    continue;
                                }
                                long size = Files.size(p);
                                String hash = computeSHA256(p);
                                if (hash == null) continue;

                                Path storageObj = storeContentLocally(userId, p, hash);
                                String remotePath = (cloudUid != null) ? cloudUid + "/checkpoints/" + hash : null;

                                SnapshotItem fileItem = new SnapshotItem(0, rel, p.toAbsolutePath().normalize().toString(),
                                        size, hash, storageObj.toString(), remotePath, false, createdAt);
                                capturedItems.add(fileItem);
                                totalBytes += size;
                                fileCount++;
                            }
                        }
                    }
                }

                // Determine initial cloud sync status
                String status = (cloudUid != null && supabaseStorageService != null && supabaseStorageService.isConfigured())
                        ? Snapshot.STATUS_PENDING : Snapshot.STATUS_LOCAL;

                // Insert into snapshots table
                int snapshotId;
                String insertSnapshot = """
                    INSERT INTO snapshots (user_id, folder_id, name, description, created_at, scope, target_path, status, total_files, total_bytes)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
                try (PreparedStatement pstmt = conn.prepareStatement(insertSnapshot, Statement.RETURN_GENERATED_KEYS)) {
                    pstmt.setInt(1, userId);
                    pstmt.setInt(2, folderId);
                    pstmt.setString(3, name);
                    pstmt.setString(4, description);
                    pstmt.setString(5, createdAt);
                    pstmt.setString(6, scope);
                    pstmt.setString(7, normTargetPath);
                    pstmt.setString(8, status);
                    pstmt.setInt(9, fileCount);
                    pstmt.setLong(10, totalBytes);
                    pstmt.executeUpdate();
                    try (ResultSet keys = pstmt.getGeneratedKeys()) {
                        if (!keys.next()) {
                            conn.rollback();
                            return null;
                        }
                        snapshotId = keys.getInt(1);
                    }
                }

                // Insert into snapshot_items table
                String insertItem = """
                    INSERT INTO snapshot_items (snapshot_id, relative_path, original_path, file_size, content_hash, storage_path, remote_path, is_directory, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
                try (PreparedStatement pstmt = conn.prepareStatement(insertItem)) {
                    for (SnapshotItem it : capturedItems) {
                        pstmt.setInt(1, snapshotId);
                        pstmt.setString(2, it.getRelativePath());
                        pstmt.setString(3, it.getOriginalPath());
                        pstmt.setLong(4, it.getFileSize());
                        pstmt.setString(5, it.getContentHash());
                        pstmt.setString(6, it.getStoragePath());
                        pstmt.setString(7, it.getRemotePath());
                        pstmt.setInt(8, it.isDirectory() ? 1 : 0);
                        pstmt.setString(9, it.getCreatedAt());
                        pstmt.addBatch();
                    }
                    pstmt.executeBatch();
                }

                // Also populate legacy snapshot_files if backups exist (for backward compatibility)
                populateLegacySnapshotFilesIfPresent(conn, snapshotId, userId, folderId);

                conn.commit();

                // Trigger background cloud sync if configured
                if (Snapshot.STATUS_PENDING.equals(status)) {
                    scheduleCloudSync(snapshotId, userId);
                }

                Snapshot created = new Snapshot(snapshotId, userId, folderId, name, description, createdAt,
                        scope, normTargetPath, status, fileCount, totalBytes);
                created.setItems(capturedItems);

                activityService.recordActivity(userId, "SNAPSHOT_CREATED",
                        "Checkpoint created (" + (Snapshot.SCOPE_FILE.equalsIgnoreCase(scope) ? "File" : "Folder") + ")", name);

                return created;

            } catch (SQLException | IOException e) {
                conn.rollback();
                FailureLog.exception("Failed to create checkpoint", e);
                return null;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            FailureLog.exception("Database error in createCheckpoint", e);
            return null;
        }
    }

    private Snapshot createLegacySnapshot(int userId, int folderId, String name, String description) throws com.falcon.exceptions.LimitExceededException {
        enforceCheckpointLimit(userId, folderId);
        String createdAt = LocalDateTime.now().format(TIMESTAMP_FORMAT);

        try (Connection conn = DatabaseManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                if (folderId > 0 && !verifyFolderOwnership(conn, folderId, userId)) {
                    conn.rollback();
                    return null;
                }
                if (snapshotNameExists(conn, userId, folderId, name)) {
                    conn.rollback();
                    return null;
                }

                // Find latest backup per file
                String latestBackups = """
                    SELECT b.id, b.file_name, b.original_path, b.backup_path, b.remote_path
                    FROM backups b
                    INNER JOIN (
                        SELECT original_path, MAX(version) AS max_ver
                        FROM backups
                        WHERE user_id = ? AND folder_id = ?
                        GROUP BY original_path
                    ) latest ON b.original_path = latest.original_path
                               AND b.version = latest.max_ver
                    WHERE b.user_id = ? AND b.folder_id = ?
                    """;
                List<Integer> backupIds = new ArrayList<>();
                List<SnapshotItem> syntheticItems = new ArrayList<>();
                try (PreparedStatement pstmt = conn.prepareStatement(latestBackups)) {
                    pstmt.setInt(1, userId);
                    pstmt.setInt(2, folderId);
                    pstmt.setInt(3, userId);
                    pstmt.setInt(4, folderId);
                    try (ResultSet rs = pstmt.executeQuery()) {
                        while (rs.next()) {
                            int bId = rs.getInt("id");
                            backupIds.add(bId);
                            String orig = rs.getString("original_path");
                            String fn = rs.getString("file_name");
                            String bPath = rs.getString("backup_path");
                            String rPath = rs.getString("remote_path");
                            long sz = 0L;
                            String hash = "LEGACY";
                            if (bPath != null && Files.exists(Paths.get(bPath))) {
                                try {
                                    sz = Files.size(Paths.get(bPath));
                                    String h = computeSHA256(Paths.get(bPath));
                                    if (h != null) hash = h;
                                } catch (Exception ignored) {}
                            }
                            syntheticItems.add(new SnapshotItem(0, fn, orig, sz, hash, bPath, rPath, false, createdAt));
                        }
                    }
                }

                String cloudUid = resolveCloudUserId(userId);
                String status = (cloudUid != null && supabaseStorageService != null && supabaseStorageService.isConfigured())
                        ? Snapshot.STATUS_PENDING : Snapshot.STATUS_LOCAL;

                int snapshotId;
                String insertSnapshot = """
                    INSERT INTO snapshots (user_id, folder_id, name, description, created_at, scope, target_path, status, total_files, total_bytes)
                    VALUES (?, ?, ?, ?, ?, 'FOLDER', NULL, ?, ?, 0)
                    """;
                try (PreparedStatement pstmt = conn.prepareStatement(insertSnapshot, Statement.RETURN_GENERATED_KEYS)) {
                    pstmt.setInt(1, userId);
                    pstmt.setInt(2, folderId);
                    pstmt.setString(3, name);
                    pstmt.setString(4, description);
                    pstmt.setString(5, createdAt);
                    pstmt.setString(6, status);
                    pstmt.setInt(7, backupIds.size());
                    pstmt.executeUpdate();
                    try (ResultSet keys = pstmt.getGeneratedKeys()) {
                        if (!keys.next()) {
                            conn.rollback();
                            return null;
                        }
                        snapshotId = keys.getInt(1);
                    }
                }

                // Insert snapshot_files
                String insertFile = "INSERT INTO snapshot_files (snapshot_id, backup_id) VALUES (?, ?)";
                try (PreparedStatement pstmt = conn.prepareStatement(insertFile)) {
                    for (int backupId : backupIds) {
                        pstmt.setInt(1, snapshotId);
                        pstmt.setInt(2, backupId);
                        pstmt.addBatch();
                    }
                    pstmt.executeBatch();
                }

                // Insert synthetic items into snapshot_items
                String insertItem = """
                    INSERT INTO snapshot_items (snapshot_id, relative_path, original_path, file_size, content_hash, storage_path, remote_path, is_directory, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
                try (PreparedStatement pstmt = conn.prepareStatement(insertItem)) {
                    for (SnapshotItem it : syntheticItems) {
                        pstmt.setInt(1, snapshotId);
                        pstmt.setString(2, it.getRelativePath());
                        pstmt.setString(3, it.getOriginalPath());
                        pstmt.setLong(4, it.getFileSize());
                        pstmt.setString(5, it.getContentHash());
                        pstmt.setString(6, it.getStoragePath());
                        pstmt.setString(7, it.getRemotePath());
                        pstmt.setInt(8, 0);
                        pstmt.setString(9, it.getCreatedAt());
                        pstmt.addBatch();
                    }
                    pstmt.executeBatch();
                }

                conn.commit();

                if (Snapshot.STATUS_PENDING.equals(status)) {
                    scheduleCloudSync(snapshotId, userId);
                }

                Snapshot snapshot = new Snapshot(snapshotId, userId, folderId, name, description, createdAt,
                        Snapshot.SCOPE_FOLDER, null, status, backupIds.size(), 0L);
                snapshot.setFiles(getSnapshotFiles(snapshotId, userId));
                snapshot.setItems(syntheticItems);

                activityService.recordActivity(userId, "SNAPSHOT_CREATED", "Snapshot created", name);
                return snapshot;

            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            FailureLog.exception("Failed to create legacy snapshot", e);
            return null;
        }
    }

    private void populateLegacySnapshotFilesIfPresent(Connection conn, int snapshotId, int userId, int folderId) {
        try {
            String sql = """
                SELECT b.id FROM backups b
                INNER JOIN (
                    SELECT original_path, MAX(version) AS max_ver
                    FROM backups
                    WHERE user_id = ? AND folder_id = ?
                    GROUP BY original_path
                ) latest ON b.original_path = latest.original_path AND b.version = latest.max_ver
                WHERE b.user_id = ? AND b.folder_id = ?
                """;
            List<Integer> bIds = new ArrayList<>();
            try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
                pstmt.setInt(1, userId);
                pstmt.setInt(2, folderId);
                pstmt.setInt(3, userId);
                pstmt.setInt(4, folderId);
                try (ResultSet rs = pstmt.executeQuery()) {
                    while (rs.next()) {
                        bIds.add(rs.getInt(1));
                    }
                }
            }
            if (!bIds.isEmpty()) {
                String ins = "INSERT INTO snapshot_files (snapshot_id, backup_id) VALUES (?, ?)";
                try (PreparedStatement pstmt = conn.prepareStatement(ins)) {
                    for (int id : bIds) {
                        pstmt.setInt(1, snapshotId);
                        pstmt.setInt(2, id);
                        pstmt.addBatch();
                    }
                    pstmt.executeBatch();
                }
            }
        } catch (SQLException ignored) {}
    }

    private Path storeContentLocally(int userId, Path sourceFile, String hash) throws IOException {
        Path storageDir = Paths.get(CHECKPOINT_ROOT, String.valueOf(userId), "objects");
        Files.createDirectories(storageDir);
        Path storageObj = storageDir.resolve(hash);
        if (!Files.exists(storageObj)) {
            Files.copy(sourceFile, storageObj, StandardCopyOption.REPLACE_EXISTING);
        }
        return storageObj;
    }

    private void scheduleCloudSync(int snapshotId, int userId) {
        uploadExecutor.submit(() -> {
            performCloudSyncAndVerify(snapshotId, userId);
        });
    }

    public boolean retryCloudSync(int snapshotId, int userId) {
        return performCloudSyncAndVerify(snapshotId, userId);
    }

    public void retryCloudSyncAsync(int snapshotId, int userId, Runnable onComplete) {
        uploadExecutor.submit(() -> {
            try {
                performCloudSyncAndVerify(snapshotId, userId);
            } finally {
                if (onComplete != null) {
                    onComplete.run();
                }
            }
        });
    }

    public boolean performCloudSyncAndVerify(int snapshotId, int userId) {
        if (supabaseStorageService == null || !supabaseStorageService.isConfigured()) {
            System.out.println("[CHECKPOINT] Cloud storage is not configured. Checkpoint #" + snapshotId + " remains LOCAL.");
            updateSnapshotStatus(snapshotId, Snapshot.STATUS_LOCAL);
            return false;
        }

        String cloudUid = resolveCloudUserId(userId);
        if (cloudUid == null || cloudUid.isBlank()) {
            System.out.println("[CHECKPOINT] No authenticated Supabase UUID for user " + userId + ". Checkpoint #" + snapshotId + " remains LOCAL.");
            updateSnapshotStatus(snapshotId, Snapshot.STATUS_LOCAL);
            return false;
        }

        Snapshot snapshot = getSnapshotById(snapshotId, userId);
        if (snapshot == null) {
            System.err.println("[CHECKPOINT] Checkpoint #" + snapshotId + " not found for user " + userId);
            return false;
        }

        // Set status to PENDING while upload and verification are in flight
        updateSnapshotStatus(snapshotId, Snapshot.STATUS_PENDING);

        List<SnapshotItem> items = getSnapshotItems(snapshotId, userId);
        boolean uploadSuccess = true;

        // 1. Upload content objects
        for (SnapshotItem item : items) {
            if (item.isDirectory()) continue;

            String hash = item.getContentHash();
            if (hash == null || "DIR".equals(hash) || "LEGACY".equals(hash)) continue;

            String remotePath = item.getRemotePath();
            if (remotePath == null || remotePath.isBlank()) {
                remotePath = cloudUid + "/checkpoints/" + hash;
                item.setRemotePath(remotePath);
                updateItemRemotePath(item.getId(), remotePath);
            }

            // Check if object already exists in cloud storage (deduplication)
            if (supabaseStorageService.fileExists(remotePath)) {
                continue;
            }

            Path local = resolveLocalContentPath(item);
            if (local == null || !Files.exists(local)) {
                if (item.getOriginalPath() != null) {
                    Path orig = Paths.get(item.getOriginalPath());
                    if (Files.exists(orig) && hash.equalsIgnoreCase(computeSHA256(orig))) {
                        try {
                            local = storeContentLocally(userId, orig, hash);
                        } catch (IOException e) {
                            uploadSuccess = false;
                            continue;
                        }
                    } else {
                        uploadSuccess = false;
                        continue;
                    }
                } else {
                    uploadSuccess = false;
                    continue;
                }
            }

            boolean ok = supabaseStorageService.uploadFile(local, remotePath);
            if (!ok) {
                System.err.println("[CHECKPOINT] Failed to upload object: " + remotePath);
                uploadSuccess = false;
            }
        }

        // 2. Generate and upload metadata manifest
        String manifestJson = generateManifestJson(snapshot, items, cloudUid);
        String manifestRemotePath = cloudUid + "/checkpoints/" + snapshotId + "/manifest.json";
        try {
            Path manifestDir = Paths.get(CHECKPOINT_ROOT, String.valueOf(userId), "manifests");
            Files.createDirectories(manifestDir);
            Path localManifest = manifestDir.resolve("checkpoint_" + snapshotId + ".json");
            Files.writeString(localManifest, manifestJson, java.nio.charset.StandardCharsets.UTF_8);

            boolean manifestUploaded = supabaseStorageService.uploadFile(localManifest, manifestRemotePath);
            if (!manifestUploaded) {
                System.err.println("[CHECKPOINT] Failed to upload manifest: " + manifestRemotePath);
                uploadSuccess = false;
            }
        } catch (IOException e) {
            FailureLog.exception("Failed to write local manifest", e);
            uploadSuccess = false;
        }

        if (!uploadSuccess) {
            updateSnapshotStatus(snapshotId, Snapshot.STATUS_FAILED);
            return false;
        }

        // 3. Strict Verification Step: Confirm cloud existence of manifest & content objects
        boolean allVerified = true;

        SupabaseStorageService.ObjectExistence manifestExistence =
                supabaseStorageService.checkObjectExistence(manifestRemotePath);
        if (manifestExistence != SupabaseStorageService.ObjectExistence.EXISTS) {
            System.err.println("[CHECKPOINT] Manifest existence verification failed: " + manifestRemotePath);
            allVerified = false;
        }

        for (SnapshotItem item : items) {
            if (item.isDirectory()) continue;
            String remotePath = item.getRemotePath();
            if (remotePath == null) continue;

            SupabaseStorageService.ObjectExistence objExistence =
                    supabaseStorageService.checkObjectExistence(remotePath);
            if (objExistence != SupabaseStorageService.ObjectExistence.EXISTS) {
                System.err.println("[CHECKPOINT] Object existence verification failed: " + remotePath);
                allVerified = false;
                break;
            }
        }

        if (allVerified) {
            updateSnapshotStatus(snapshotId, Snapshot.STATUS_SYNCED);
            System.out.println("[CHECKPOINT] Checkpoint #" + snapshotId + " verified and marked SYNCED in cloud storage.");
            return true;
        } else {
            updateSnapshotStatus(snapshotId, Snapshot.STATUS_FAILED);
            System.err.println("[CHECKPOINT] Checkpoint #" + snapshotId + " cloud verification failed. Marked FAILED.");
            return false;
        }
    }

    private void updateItemRemotePath(int itemId, String remotePath) {
        String sql = "UPDATE snapshot_items SET remote_path = ? WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, remotePath);
            pstmt.setInt(2, itemId);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            FailureLog.exception("Failed to update item remote path", e);
        }
    }

    public String generateManifestJson(Snapshot snapshot, List<SnapshotItem> items, String cloudUid) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n");
        sb.append("  \"version\": 1,\n");
        sb.append("  \"checkpointId\": ").append(snapshot.getId()).append(",\n");
        sb.append("  \"userId\": ").append(snapshot.getUserId()).append(",\n");
        sb.append("  \"cloudUserId\": ").append(escapeJson(cloudUid)).append(",\n");
        sb.append("  \"folderId\": ").append(snapshot.getFolderId()).append(",\n");
        sb.append("  \"name\": ").append(escapeJson(snapshot.getName())).append(",\n");
        sb.append("  \"description\": ").append(escapeJson(snapshot.getDescription())).append(",\n");
        sb.append("  \"createdAt\": ").append(escapeJson(snapshot.getCreatedAt())).append(",\n");
        sb.append("  \"scope\": ").append(escapeJson(snapshot.getScope())).append(",\n");
        sb.append("  \"targetPath\": ").append(escapeJson(snapshot.getTargetPath())).append(",\n");
        sb.append("  \"totalFiles\": ").append(snapshot.getTotalFiles()).append(",\n");
        sb.append("  \"totalBytes\": ").append(snapshot.getTotalBytes()).append(",\n");
        sb.append("  \"items\": [\n");

        if (items != null) {
            for (int i = 0; i < items.size(); i++) {
                SnapshotItem it = items.get(i);
                sb.append("    {\n");
                sb.append("      \"id\": ").append(it.getId()).append(",\n");
                sb.append("      \"relativePath\": ").append(escapeJson(it.getRelativePath())).append(",\n");
                sb.append("      \"originalPath\": ").append(escapeJson(it.getOriginalPath())).append(",\n");
                sb.append("      \"fileSize\": ").append(it.getFileSize()).append(",\n");
                sb.append("      \"contentHash\": ").append(escapeJson(it.getContentHash())).append(",\n");
                sb.append("      \"remotePath\": ").append(escapeJson(it.getRemotePath())).append(",\n");
                sb.append("      \"isDirectory\": ").append(it.isDirectory()).append(",\n");
                sb.append("      \"createdAt\": ").append(escapeJson(it.getCreatedAt())).append("\n");
                sb.append("    }").append(i < items.size() - 1 ? "," : "").append("\n");
            }
        }

        sb.append("  ]\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String escapeJson(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < ' ') {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        sb.append("\"");
        return sb.toString();
    }

    private void updateSnapshotStatus(int snapshotId, String status) {
        String sql = "UPDATE snapshots SET status = ? WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, status);
            pstmt.setInt(2, snapshotId);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            FailureLog.exception("Failed to update status", e);
        }
    }

    // ─────────────────────────────────────────────────────────────
    //  Restore Workflow
    // ─────────────────────────────────────────────────────────────

    /**
     * Previews a restore operation before modifying any live files.
     * Computes files to replace, add, remove (for EXACT mode), and unchanged items.
     */
    public RestorePlan previewRestore(Snapshot snapshot, RestoreMode mode) {
        if (snapshot == null) {
            throw new IllegalArgumentException("Snapshot cannot be null");
        }
        if (mode == null) {
            mode = RestoreMode.EXACT;
        }

        List<SnapshotItem> items = getSnapshotItems(snapshot.getId(), snapshot.getUserId());
        Path scopeRoot = resolveSnapshotRoot(snapshot);
        RestorePlan plan = new RestorePlan(snapshot, mode, scopeRoot);

        if (scopeRoot == null) {
            plan.getWarnings().add("Target root directory or file path could not be resolved.");
            return plan;
        }

        if (snapshot.isFileScope()) {
            // File Checkpoint Preview
            if (items.isEmpty()) {
                plan.getWarnings().add("No file item captured in this checkpoint.");
                return plan;
            }
            SnapshotItem fileItem = items.get(0);
            Path targetFile = Paths.get(fileItem.getOriginalPath()).toAbsolutePath().normalize();
            if (Files.exists(targetFile)) {
                String curHash = computeSHA256(targetFile);
                if (fileItem.getContentHash().equalsIgnoreCase(curHash)) {
                    plan.getUnchanged().add(fileItem);
                } else {
                    plan.getToReplace().add(fileItem);
                }
            } else {
                plan.getToAdd().add(fileItem);
            }
            return plan;
        }

        // Folder Checkpoint Preview
        if (!Files.exists(scopeRoot) || !Files.isDirectory(scopeRoot)) {
            plan.getWarnings().add("Repository folder does not exist on disk: " + scopeRoot);
            // Even if folder missing, all items in checkpoint will be added
            for (SnapshotItem it : items) {
                if (it.isDirectory()) {
                    plan.getDirectoriesToCreate().add(it);
                } else {
                    plan.getToAdd().add(it);
                }
            }
            return plan;
        }

        Set<String> checkpointRelativePaths = new HashSet<>();
        for (SnapshotItem it : items) {
            checkpointRelativePaths.add(it.getRelativePath().replace('\\', '/'));

            Path target = scopeRoot.resolve(it.getRelativePath()).toAbsolutePath().normalize();
            // Traversal protection
            if (!target.startsWith(scopeRoot)) {
                plan.getWarnings().add("Path traversal detected and skipped: " + it.getRelativePath());
                continue;
            }

            if (it.isDirectory()) {
                if (!Files.exists(target)) {
                    plan.getDirectoriesToCreate().add(it);
                }
            } else {
                if (Files.exists(target)) {
                    String curHash = computeSHA256(target);
                    if (it.getContentHash().equalsIgnoreCase(curHash)) {
                        plan.getUnchanged().add(it);
                    } else {
                        plan.getToReplace().add(it);
                    }
                } else {
                    plan.getToAdd().add(it);
                }
            }
        }

        // For EXACT restore: detect uncaptured files created later inside scope
        if (mode == RestoreMode.EXACT) {
            try (Stream<Path> stream = Files.walk(scopeRoot)) {
                List<Path> existingPaths = stream.collect(Collectors.toList());
                for (Path p : existingPaths) {
                    if (p.equals(scopeRoot)) continue;
                    String rel = scopeRoot.relativize(p).toString().replace('\\', '/');
                    if (rel.startsWith(".git/") || rel.equals(".git") || rel.startsWith(".falcon/")
                            || rel.contains("data/checkpoints") || rel.contains("data/backups")) {
                        continue;
                    }
                    if (Files.isRegularFile(p) && FolderMonitorService.isTemporaryOrIgnoredFile(p)) {
                        continue;
                    }
                    if (!checkpointRelativePaths.contains(rel)) {
                        plan.getToDelete().add(p);
                    }
                }
            } catch (IOException e) {
                plan.getWarnings().add("Failed to scan current directory state: " + e.getMessage());
            }
        }

        return plan;
    }

    /**
     * Executes the restore operation safely with transactional rollback handling.
     * Preserves a temporary recovery copy before modifying disk.
     * Cancels debounce tasks and synchronizes monitor hashes so no automatic file versions are created.
     */
    public RestoreResult restoreCheckpoint(Snapshot snapshot, RestoreMode mode,
                                           FolderMonitorService monitorService,
                                           BackupService backupService) {
        RestorePlan plan = previewRestore(snapshot, mode);
        if (!plan.getWarnings().isEmpty()) {
            for (String w : plan.getWarnings()) {
                if (w.contains("Path traversal")) {
                    return RestoreResult.failure("Restore blocked: " + w, Collections.singletonList(w));
                }
            }
        }

        Path scopeRoot = plan.getScopeRoot();
        if (scopeRoot == null) {
            return RestoreResult.failure("Cannot restore checkpoint: target path could not be resolved.", null);
        }

        // Pre-flight check: verify all content objects are available (locally or downloaded)
        for (SnapshotItem it : plan.getToReplace()) {
            if (!ensureContentAvailable(it)) {
                return RestoreResult.failure("Restore aborted: checkpoint content object missing or corrupted for: " + it.getRelativePath(), null);
            }
        }
        for (SnapshotItem it : plan.getToAdd()) {
            if (!ensureContentAvailable(it)) {
                return RestoreResult.failure("Restore aborted: checkpoint content object missing or corrupted for: " + it.getRelativePath(), null);
            }
        }

        // 1. Preserve temporary recovery copy before touching anything on disk
        Path recoveryDir = null;
        try {
            recoveryDir = Files.createTempDirectory("falcon_checkpoint_recovery_" + snapshot.getId() + "_");
            for (SnapshotItem it : plan.getToReplace()) {
                Path livePath = Paths.get(it.getOriginalPath());
                if (Files.exists(livePath)) {
                    Path backupTarget = recoveryDir.resolve("replace_" + it.getId() + "_" + livePath.getFileName());
                    Files.copy(livePath, backupTarget, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            for (Path delPath : plan.getToDelete()) {
                if (Files.isRegularFile(delPath)) {
                    String safeRel = scopeRoot.relativize(delPath).toString().replace('/', '_').replace('\\', '_');
                    Path backupTarget = recoveryDir.resolve("delete_" + safeRel);
                    Files.copy(delPath, backupTarget, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        } catch (IOException e) {
            cleanupTempDirectory(recoveryDir);
            return RestoreResult.failure("Restore aborted: failed to create safety recovery copy: " + e.getMessage(), null);
        }

        List<Path> writtenPaths = new ArrayList<>();
        List<Path> deletedPaths = new ArrayList<>();
        List<String> failedItems = new ArrayList<>();

        try {
            // Cancel pending debounce tasks on all affected paths
            for (SnapshotItem it : plan.getToReplace()) {
                Path p = Paths.get(it.getOriginalPath());
                if (monitorService != null) monitorService.cancelPendingDebounce(p);
                if (backupService != null) backupService.clearSuppression(p);
            }
            for (SnapshotItem it : plan.getToAdd()) {
                Path p = snapshot.isFileScope() ? Paths.get(it.getOriginalPath()) : scopeRoot.resolve(it.getRelativePath());
                if (monitorService != null) monitorService.cancelPendingDebounce(p);
                if (backupService != null) backupService.clearSuppression(p);
            }
            for (Path del : plan.getToDelete()) {
                if (monitorService != null) monitorService.cancelPendingDebounce(del);
                if (backupService != null) backupService.clearSuppression(del);
            }

            // Create directories captured in checkpoint
            for (SnapshotItem dirItem : plan.getDirectoriesToCreate()) {
                Path d = scopeRoot.resolve(dirItem.getRelativePath());
                Files.createDirectories(d);
            }

            // Write restored file contents (both replacement and additions)
            List<SnapshotItem> writeQueue = new ArrayList<>();
            writeQueue.addAll(plan.getToReplace());
            writeQueue.addAll(plan.getToAdd());

            for (SnapshotItem it : writeQueue) {
                Path target = snapshot.isFileScope()
                        ? Paths.get(it.getOriginalPath()).toAbsolutePath().normalize()
                        : scopeRoot.resolve(it.getRelativePath()).toAbsolutePath().normalize();

                if (!target.startsWith(scopeRoot) && !snapshot.isFileScope()) {
                    throw new IOException("Security violation: path traversal to " + target);
                }

                if (target.getParent() != null) {
                    Files.createDirectories(target.getParent());
                }

                Path sourceObj = resolveLocalContentPath(it);
                if (sourceObj == null || !Files.exists(sourceObj)) {
                    throw new IOException("Storage content missing for: " + it.getRelativePath());
                }

                // Copy from immutable checkpoint object storage to workspace
                Files.copy(sourceObj, target, StandardCopyOption.REPLACE_EXISTING);
                writtenPaths.add(target);

                // Verify integrity
                String writtenHash = computeSHA256(target);
                if (!it.getContentHash().equalsIgnoreCase(writtenHash)) {
                    throw new IOException("Integrity check failed after restore for: " + it.getRelativePath());
                }

                // Synchronize file monitor hashes & suppress restore events
                if (monitorService != null) {
                    monitorService.setLastKnownContentHash(target, writtenHash);
                }
                if (backupService != null) {
                    backupService.suppressRestoreEvent(target, writtenHash);
                }
            }

            // In EXACT mode: delete uncaptured files & folders created later
            if (mode == RestoreMode.EXACT && !plan.getToDelete().isEmpty()) {
                // Delete files first
                List<Path> filesToDelete = plan.getToDelete().stream()
                        .filter(Files::isRegularFile)
                        .collect(Collectors.toList());
                for (Path f : filesToDelete) {
                    Files.deleteIfExists(f);
                    deletedPaths.add(f);
                    if (monitorService != null) {
                        monitorService.cancelPendingDebounce(f);
                        monitorService.removeLastKnownContentHash(f);
                    }
                    if (backupService != null) {
                        backupService.clearSuppression(f);
                    }
                }

                // Delete directories deepest first
                List<Path> dirsToDelete = plan.getToDelete().stream()
                        .filter(Files::isDirectory)
                        .sorted(Comparator.comparingInt(p -> -p.getNameCount()))
                        .collect(Collectors.toList());
                for (Path d : dirsToDelete) {
                    try {
                        Files.deleteIfExists(d);
                    } catch (IOException ignored) {}
                }
            }

            // Restore complete and verified!
            cleanupTempDirectory(recoveryDir);

            activityService.recordActivity(snapshot.getUserId(), "SNAPSHOT_RESTORED",
                    "Checkpoint restored (" + mode.name() + ")", snapshot.getName());

            return RestoreResult.success("Checkpoint \"" + snapshot.getName() + "\" restored successfully.",
                    plan.getToReplace().size(), plan.getToAdd().size(), deletedPaths.size());

        } catch (Exception e) {
            FailureLog.exception("Restore failed, initiating staged rollback", e);
            failedItems.add(e.getMessage());

            // ── ROLLBACK ──
            // 1. Delete newly added files
            for (SnapshotItem it : plan.getToAdd()) {
                Path p = snapshot.isFileScope() ? Paths.get(it.getOriginalPath()) : scopeRoot.resolve(it.getRelativePath());
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {}
            }

            // 2. Restore modified files from recovery copy
            for (SnapshotItem it : plan.getToReplace()) {
                Path livePath = Paths.get(it.getOriginalPath());
                Path backupSource = recoveryDir.resolve("replace_" + it.getId() + "_" + livePath.getFileName());
                if (Files.exists(backupSource)) {
                    try {
                        Files.copy(backupSource, livePath, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException ignored) {}
                }
            }

            // 3. Restore deleted files from recovery copy
            for (Path delPath : plan.getToDelete()) {
                if (deletedPaths.contains(delPath)) {
                    String safeRel = scopeRoot.relativize(delPath).toString().replace('/', '_').replace('\\', '_');
                    Path backupSource = recoveryDir.resolve("delete_" + safeRel);
                    if (Files.exists(backupSource)) {
                        try {
                            if (delPath.getParent() != null) Files.createDirectories(delPath.getParent());
                            Files.copy(backupSource, delPath, StandardCopyOption.REPLACE_EXISTING);
                        } catch (IOException ignored) {}
                    }
                }
            }

            cleanupTempDirectory(recoveryDir);
            return RestoreResult.failure("Checkpoint restore failed and workspace was safely rolled back: " + e.getMessage(), failedItems);
        }
    }

    private boolean ensureContentAvailable(SnapshotItem item) {
        if (item.isDirectory()) return true;

        Path local = resolveLocalContentPath(item);
        if (local != null && Files.exists(local)) {
            String h = computeSHA256(local);
            if (item.getContentHash().equalsIgnoreCase(h)) {
                return true;
            }
        }
        return false;
    }


private Path resolveStoredObjectPath(String storagePath) {

    if (storagePath == null || storagePath.isBlank()) {
        return null;
    }

    try {
        Path stored = Paths.get(storagePath);

        // Absolute paths retain their original meaning.
        if (stored.isAbsolute()) {
            return stored.normalize();
        }

        // Check the original relative path first.
        Path original = stored.toAbsolutePath().normalize();

        if (Files.exists(original)) {
            return original;
        }

        // Translate legacy paths:
        // data/checkpoints/{userId}/objects/{hash}
        String normalized = storagePath.replace('\\', '/');

        String legacyPrefix = "data/checkpoints/";

        if (normalized.startsWith(legacyPrefix)) {

            String relative = normalized.substring(
                    legacyPrefix.length()
            );

            Path checkpointRoot = Paths.get(CHECKPOINT_ROOT)
                    .toAbsolutePath()
                    .normalize();

            Path migrated = checkpointRoot.resolve(relative)
                    .normalize();

            if (migrated.startsWith(checkpointRoot)) {
                return migrated;
            }
        }

        return null;

    } catch (InvalidPathException e) {
        return null;
    }
}    



    private boolean isValidStoredObject(Path path, String expectedHash) {
        if (path == null || !Files.isRegularFile(path)) {
            return false;
        }

        if (expectedHash == null || expectedHash.isBlank()
                || "LEGACY".equalsIgnoreCase(expectedHash)) {
            return true;
        }

        String actualHash = computeSHA256(path);

        return actualHash != null
                && actualHash.equalsIgnoreCase(expectedHash);
    }

    private Path resolveLocalContentPath(SnapshotItem item) {

    if (item.getStoragePath() != null
            && !item.getStoragePath().isBlank()) {

        Path stored = resolveStoredObjectPath(item.getStoragePath());

        if (isValidStoredObject(stored, item.getContentHash())) {
            return stored;
        }
    }

    // Fallback standard locations.
    Path standard = Paths.get(
            CHECKPOINT_ROOT,
            "objects",
            item.getContentHash()
    );

    if (isValidStoredObject(standard, item.getContentHash())) {
        return standard;
    }

    Path targetCache = Paths.get(
            CHECKPOINT_ROOT,
            "downloads",
            item.getContentHash()
    );

    if (Files.isRegularFile(targetCache)) {
        String hash = computeSHA256(targetCache);

        if (hash != null
                && hash.equalsIgnoreCase(item.getContentHash())) {
            return targetCache;
        }
    }

    // Cloud-first re-hydration.
    if (item.getRemotePath() != null
            && !item.getRemotePath().isBlank()
            && supabaseStorageService != null
            && supabaseStorageService.isConfigured()) {

        try {
            Files.createDirectories(targetCache.getParent());

            boolean downloaded =
                    supabaseStorageService.downloadFile(
                            item.getRemotePath(),
                            targetCache
                    );

            if (downloaded && Files.isRegularFile(targetCache)) {

                String hash = computeSHA256(targetCache);

                if (hash != null
                        && hash.equalsIgnoreCase(item.getContentHash())) {

                    System.out.println(
                            "[CHECKPOINT] Re-hydrated object from cloud: "
                            + item.getRemotePath()
                    );

                    return targetCache;

                } else {
                    System.err.println(
                            "[CHECKPOINT] Integrity mismatch after downloading: "
                            + item.getRemotePath()
                    );

                    Files.deleteIfExists(targetCache);
                }
            }

        } catch (Exception e) {
            System.err.println(
                    "[CHECKPOINT] Failed to download object from cloud: "
                    + e.getMessage()
            );
        }
    }

    return null;
}

    private Path resolveSnapshotRoot(Snapshot snapshot) {
        if (snapshot.isFileScope() && snapshot.getTargetPath() != null) {
            return Paths.get(snapshot.getTargetPath()).toAbsolutePath().normalize();
        }

        if (snapshot.getFolderId() > 0) {
            Folder folder = getFolderById(snapshot.getFolderId(), snapshot.getUserId());
            if (folder != null && folder.getFolderPath() != null) {
                return Paths.get(folder.getFolderPath()).toAbsolutePath().normalize();
            }
        }

        if (snapshot.getTargetPath() != null && !snapshot.getTargetPath().isBlank()) {
            return Paths.get(snapshot.getTargetPath()).toAbsolutePath().normalize();
        }

        return null;
    }

    private static void cleanupTempDirectory(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.sorted(Comparator.reverseOrder())
                  .forEach(p -> {
                      try { Files.deleteIfExists(p); } catch (IOException ignored) {}
                  });
        } catch (IOException ignored) {}
    }

    // ─────────────────────────────────────────────────────────────
    //  Checkpoint Management & Safe Deletion
    // ─────────────────────────────────────────────────────────────

    /**
     * Safely deletes a checkpoint without affecting live workspace files.
     * Preserves deduplicated content objects if referenced by any other checkpoint.
     */
    public boolean deleteSnapshot(int snapshotId, int userId) {
        try (Connection conn = DatabaseManager.getConnection()) {
            conn.setAutoCommit(false);
            try {
                // Verify ownership & get snapshot details
                String snapshotName = null;
                String verifySql = "SELECT name FROM snapshots WHERE id = ? AND user_id = ?";
                try (PreparedStatement pstmt = conn.prepareStatement(verifySql)) {
                    pstmt.setInt(1, snapshotId);
                    pstmt.setInt(2, userId);
                    try (ResultSet rs = pstmt.executeQuery()) {
                        if (!rs.next()) {
                            conn.rollback();
                            return false;
                        }
                        snapshotName = rs.getString("name");
                    }
                }

                // Get items in this snapshot to evaluate content preservation
                List<SnapshotItem> items = getSnapshotItems(snapshotId, userId);

                // Delete snapshot_items
                String delItems = "DELETE FROM snapshot_items WHERE snapshot_id = ?";
                try (PreparedStatement pstmt = conn.prepareStatement(delItems)) {
                    pstmt.setInt(1, snapshotId);
                    pstmt.executeUpdate();
                }

                // Delete legacy snapshot_files
                String delFiles = "DELETE FROM snapshot_files WHERE snapshot_id = ?";
                try (PreparedStatement pstmt = conn.prepareStatement(delFiles)) {
                    pstmt.setInt(1, snapshotId);
                    pstmt.executeUpdate();
                }

                // Delete snapshot row
                String delSnap = "DELETE FROM snapshots WHERE id = ? AND user_id = ?";
                try (PreparedStatement pstmt = conn.prepareStatement(delSnap)) {
                    pstmt.setInt(1, snapshotId);
                    pstmt.setInt(2, userId);
                    pstmt.executeUpdate();
                }

                conn.commit();

                // Delete local manifest if present
                try {
                    Path localManifest = Paths.get(CHECKPOINT_ROOT, String.valueOf(userId), "manifests", "checkpoint_" + snapshotId + ".json");
                    Files.deleteIfExists(localManifest);
                } catch (Exception ignored) {}

                // Delete cloud manifest if present
                String cloudUid = resolveCloudUserId(userId);
                if (cloudUid != null && supabaseStorageService != null && supabaseStorageService.isConfigured()) {
                    try {
                        String manifestRemotePath = cloudUid + "/checkpoints/" + snapshotId + "/manifest.json";
                        supabaseStorageService.deleteFile(manifestRemotePath, null);
                    } catch (Exception ignored) {}
                }

                // Post-commit: cleanup unreferenced content objects (deduplication check)
                for (SnapshotItem it : items) {
                    if (it.isDirectory()) continue;
                    String hash = it.getContentHash();
                    if (hash == null || "DIR".equals(hash) || "LEGACY".equals(hash)) continue;

                    int remainingReferences = countHashReferences(hash);
                    if (remainingReferences == 0) {
                        // Safe to delete local object
                        if (it.getStoragePath() != null) {
    try {
        Path stored = resolveStoredObjectPath(
                it.getStoragePath()
        );

        if (stored != null) {

            Path checkpointRoot = Paths.get(CHECKPOINT_ROOT)
                    .toAbsolutePath()
                    .normalize();

            Path normalizedStored = stored.toAbsolutePath()
                    .normalize();

            // Delete only files inside Falcon's checkpoint directory.
            if (normalizedStored.startsWith(checkpointRoot)
                    && Files.isRegularFile(normalizedStored)) {
                Files.deleteIfExists(normalizedStored);
            }
        }

    } catch (Exception e) {
        System.err.println(
                "[CHECKPOINT] Could not safely delete stored object: "
                + e.getMessage()
        );
    }
}
                        // Delete cloud object if present
                        if (it.getRemotePath() != null && supabaseStorageService != null && supabaseStorageService.isConfigured()) {
                            try {
                                supabaseStorageService.deleteFile(it.getRemotePath(), null);
                            } catch (Exception ignored) {}
                        }
                    }
                }

                activityService.recordActivity(userId, "SNAPSHOT_DELETED",
                        "Snapshot deleted", snapshotName != null ? snapshotName : "Checkpoint #" + snapshotId);

                return true;

            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            FailureLog.exception("Failed to delete snapshot", e);
            return false;
        }
    }

    private int countHashReferences(String contentHash) {
        String sql = "SELECT COUNT(*) FROM snapshot_items WHERE content_hash = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, contentHash);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            return 1; // conservative on error
        }
    }

    // ─────────────────────────────────────────────────────────────
    //  Query / Read Methods
    // ─────────────────────────────────────────────────────────────

    public List<Snapshot> getAllSnapshotsForUser(int userId) {
        List<Snapshot> snapshots = new ArrayList<>();
        String sql = """
            SELECT s.id, s.user_id, s.folder_id, s.name, s.description, s.created_at,
                   s.scope, s.target_path, s.status, s.total_files, s.total_bytes,
                   (SELECT COUNT(*) FROM snapshot_items si WHERE si.snapshot_id = s.id AND si.is_directory = 0) AS item_count,
                   (SELECT COUNT(*) FROM snapshot_files sf WHERE sf.snapshot_id = s.id) AS legacy_count
            FROM snapshots s
            WHERE s.user_id = ?
            ORDER BY s.created_at DESC
            """;
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    int id = rs.getInt("id");
                    int fId = rs.getInt("folder_id");
                    String name = rs.getString("name");
                    String desc = rs.getString("description");
                    String created = rs.getString("created_at");
                    String scope = rs.getString("scope");
                    String target = rs.getString("target_path");
                    String status = rs.getString("status");
                    int totalFiles = rs.getInt("total_files");
                    long totalBytes = rs.getLong("total_bytes");
                    int itemCount = rs.getInt("item_count");
                    int legacyCount = rs.getInt("legacy_count");

                    int effectiveCount = itemCount > 0 ? itemCount : (totalFiles > 0 ? totalFiles : legacyCount);

                    Snapshot s = new Snapshot(id, userId, fId, name, desc, created, scope, target, status, effectiveCount, totalBytes);
                    snapshots.add(s);
                }
            }
        } catch (SQLException e) {
            FailureLog.exception("Failed to load snapshots", e);
        }
        return snapshots;
    }

    public List<Snapshot> getSnapshotsForFolder(int userId, int folderId) {
        List<Snapshot> all = getAllSnapshotsForUser(userId);
        return all.stream()
                .filter(s -> s.getFolderId() == folderId)
                .collect(Collectors.toList());
    }

    public Snapshot getSnapshotById(int snapshotId, int userId) {
        String sql = """
            SELECT id, user_id, folder_id, name, description, created_at,
                   scope, target_path, status, total_files, total_bytes
            FROM snapshots
            WHERE id = ? AND user_id = ?
            """;
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, snapshotId);
            pstmt.setInt(2, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    Snapshot s = new Snapshot(
                        rs.getInt("id"),
                        rs.getInt("user_id"),
                        rs.getInt("folder_id"),
                        rs.getString("name"),
                        rs.getString("description"),
                        rs.getString("created_at"),
                        rs.getString("scope"),
                        rs.getString("target_path"),
                        rs.getString("status"),
                        rs.getInt("total_files"),
                        rs.getLong("total_bytes")
                    );
                    s.setItems(getSnapshotItems(snapshotId, userId));
                    return s;
                }
            }
        } catch (SQLException e) {
            System.err.println("[CHECKPOINT] Error loading snapshot " + snapshotId + ": " + e.getMessage());
        }
        return null;
    }

    public List<SnapshotItem> getSnapshotItems(int snapshotId, int userId) {
        List<SnapshotItem> items = new ArrayList<>();
        String sql = """
            SELECT si.id, si.snapshot_id, si.relative_path, si.original_path,
                   si.file_size, si.content_hash, si.storage_path, si.remote_path,
                   si.is_directory, si.created_at
            FROM snapshot_items si
            INNER JOIN snapshots s ON s.id = si.snapshot_id
            WHERE si.snapshot_id = ? AND s.user_id = ?
            ORDER BY si.is_directory DESC, si.relative_path ASC
            """;
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, snapshotId);
            pstmt.setInt(2, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    items.add(new SnapshotItem(
                        rs.getInt("id"),
                        rs.getInt("snapshot_id"),
                        rs.getString("relative_path"),
                        rs.getString("original_path"),
                        rs.getLong("file_size"),
                        rs.getString("content_hash"),
                        rs.getString("storage_path"),
                        rs.getString("remote_path"),
                        rs.getInt("is_directory") == 1,
                        rs.getString("created_at")
                    ));
                }
            }
        } catch (SQLException e) {
            FailureLog.exception("Error loading snapshot items", e);
        }
        return items;
    }

    public List<Backup> getSnapshotFiles(int snapshotId, int userId) {
        List<Backup> files = new ArrayList<>();
        // 1. Try legacy snapshot_files join backups
        String sql = """
            SELECT b.id, b.user_id, b.folder_id, b.file_name, b.original_path,
                   b.backup_path, b.remote_path, b.event_type, b.version,
                   b.upload_status, b.created_at, b.label, b.note
            FROM snapshot_files sf
            INNER JOIN backups b ON b.id = sf.backup_id
            INNER JOIN snapshots s ON s.id = sf.snapshot_id
            WHERE sf.snapshot_id = ? AND s.user_id = ?
            ORDER BY b.file_name, b.version
            """;
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, snapshotId);
            pstmt.setInt(2, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    Backup backup = new Backup(
                        rs.getInt("id"),
                        rs.getInt("user_id"),
                        rs.getInt("folder_id"),
                        rs.getString("file_name"),
                        rs.getString("original_path"),
                        rs.getString("backup_path"),
                        rs.getString("remote_path"),
                        rs.getString("event_type"),
                        rs.getInt("version"),
                        rs.getString("upload_status"),
                        rs.getString("created_at")
                    );
                    backup.setLabel(rs.getString("label"));
                    backup.setNote(rs.getString("note"));
                    files.add(backup);
                }
            }
        } catch (SQLException ignored) {}

        // If any legacy backup lacks a valid local file copy on disk, backfill from snapshot_items
        if (!files.isEmpty()) {
            List<SnapshotItem> items = getSnapshotItems(snapshotId, userId);
            Map<String, String> itemStorageByPath = new LinkedHashMap<>();
            for (SnapshotItem it : items) {
                if (it.getOriginalPath() != null && it.getStoragePath() != null) {
                    itemStorageByPath.put(it.getOriginalPath().replace('\\', '/'), it.getStoragePath());
                }
            }
            for (Backup b : files) {
                String bp = b.getBackupPath();
                boolean exists = false;
                if (bp != null && !bp.isBlank()) {
                    try {
                        exists = Files.exists(Paths.get(bp));
                    } catch (InvalidPathException ignored) {}
                }
                if (!exists) {
                    String norm = b.getOriginalPath() != null ? b.getOriginalPath().replace('\\', '/') : null;
                    if (norm != null && itemStorageByPath.containsKey(norm)) {
                        String rawStorage = itemStorageByPath.get(norm);
                        Path resolved = resolveStoredObjectPath(rawStorage);
                        b.setBackupPath(resolved != null ? resolved.toString() : rawStorage);
                    }
                }
            }
            return files;
        }

        // 3. Fallback: synthesize Backup views from snapshot_items
        List<SnapshotItem> items = getSnapshotItems(snapshotId, userId);
        for (SnapshotItem it : items) {
            if (it.isDirectory()) continue;
            Path resolved = resolveStoredObjectPath(it.getStoragePath());
            String storagePath = resolved != null ? resolved.toString() : it.getStoragePath();
            Backup b = new Backup(
                it.getId(),
                userId,
                0,
                it.getFileName(),
                it.getOriginalPath(),
                storagePath,
                it.getRemotePath(),
                "CHECKPOINT",
                1,
                "LOCAL",
                it.getCreatedAt()
            );
            files.add(b);
        }
        return files;
    }

    public int getSnapshotFileCount(int snapshotId) {
        String sql = """
            SELECT (
                SELECT COUNT(*) FROM snapshot_items WHERE snapshot_id = ? AND is_directory = 0
            ) + (
                SELECT COUNT(*) FROM snapshot_files WHERE snapshot_id = ?
            )
            """;
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, snapshotId);
            pstmt.setInt(2, snapshotId);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            return 0;
        }
    }

    public int countAllBackups(int userId) {
        String sql = "SELECT COUNT(*) FROM backups WHERE user_id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            return 0;
        }
    }

    // ─────────────────────────────────────────────────────────────
    //  Internal Helpers
    // ─────────────────────────────────────────────────────────────

    public static String computeSHA256(Path file) {
        if (file == null || !Files.exists(file) || Files.isDirectory(file)) {
            return null;
        }
        try (InputStream is = Files.newInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) != -1) {
                digest.update(buf, 0, n);
            }
            byte[] hash = digest.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private void enforceCheckpointLimit(int userId, int folderId) throws com.falcon.exceptions.LimitExceededException {
        try {
            User user = userService.findById(userId);
            if (user != null) {
                int maxCheckpoints = com.falcon.models.PlanLimits.getMaxCheckpoints(user.isPremium());
                int currentCheckpoints = (int) getAllSnapshotsForUser(userId).stream()
                        .filter(s -> s.getFolderId() == folderId)
                        .count();
                if (currentCheckpoints >= maxCheckpoints) {
                    throw new com.falcon.exceptions.LimitExceededException(
                        "Checkpoint limit reached. " + (user.isPremium() ? "Premium" : "Free") +
                        " users can create a maximum of " + maxCheckpoints + " checkpoints per repository."
                    );
                }
            }
        } catch (SQLException e) {
            FailureLog.exception("Error checking limit", e);
        }
    }

    private boolean verifyFolderOwnership(Connection conn, int folderId, int userId) throws SQLException {
        String sql = "SELECT 1 FROM folders WHERE id = ? AND user_id = ?";
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, folderId);
            pstmt.setInt(2, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private boolean snapshotNameExists(Connection conn, int userId, int folderId, String name) throws SQLException {
        String sql = "SELECT 1 FROM snapshots WHERE user_id = ? AND folder_id = ? AND name = ?";
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            pstmt.setInt(2, folderId);
            pstmt.setString(3, name);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private Folder getFolderById(int folderId, int userId) {
        String sql = "SELECT id, user_id, folder_name, folder_path, created_at FROM folders WHERE id = ? AND user_id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, folderId);
            pstmt.setInt(2, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return new Folder(
                        rs.getInt("id"),
                        rs.getInt("user_id"),
                        rs.getString("folder_name"),
                        rs.getString("folder_path"),
                        rs.getString("created_at")
                    );
                }
            }
        } catch (SQLException ignored) {}
        return null;
    }

    private String resolveCloudUserId(int userId) {
        try {
            Integer sessionUserId = SessionManager.getCurrentUserId();
            if (sessionUserId != null && sessionUserId == userId) {
                String uid = SessionManager.getSupabaseUserId();
                if (uid != null && !uid.isBlank()) return uid.trim();
            }
            User dbUser = userService.findById(userId);
            if (dbUser != null && dbUser.getSupabaseUserId() != null && !dbUser.getSupabaseUserId().isBlank()) {
                return dbUser.getSupabaseUserId().trim();
            }
            String activeUid = SessionManager.getSupabaseUserId();
            if (activeUid != null && !activeUid.isBlank() && (sessionUserId == null || sessionUserId == userId)) {
                return activeUid.trim();
            }
        } catch (Exception ignored) {}
        return null;
    }
}
