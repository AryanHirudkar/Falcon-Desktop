package com.falcon.services;

import com.falcon.app.FailureLog;

import com.falcon.app.AppPaths;
import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.User;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public class BackupService {

    private static final String BACKUP_ROOT = AppPaths.getBackupDir();
    private static final DateTimeFormatter TIMESTAMP_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final SupabaseStorageService supabaseStorageService;
    private final ExecutorService uploadExecutor;
    private final Map<String, Long> ignorePathsUntil = new ConcurrentHashMap<>();
    private final Map<String, String> restoredPathHashes = new ConcurrentHashMap<>();
    private final Map<String, String> lastKnownHashes = new ConcurrentHashMap<>();
    private final ActivityService activityService = new ActivityService();
    private BackupCatalogService cloudCatalog;
    private volatile FolderMonitorService folderMonitorService;

    public enum RemoveFailureStage {
        ACTIVE_VERSION,
        LAST_RECOVERABLE_VERSION,
        PINNED_VERSION,
        UNAUTHORIZED,
        CLOUD_DELETE_FAILED,
        LOCAL_FILE_MISSING,
        DATABASE_ERROR
    }

    private volatile RemoveFailureStage lastRemoveFailureStage = null;
    private volatile String lastRemoveFailureReason = null;

    public enum RestoreFailureStage {
        NO_SOURCE_AVAILABLE,
        INVALID_ORIGINAL_PATH,
        CLOUD_DOWNLOAD_FAILED,
        LOCAL_FILE_MISSING,
        PRESERVATION_FAILED,
        FILE_WRITE_FAILED,
        INTEGRITY_CHECK_FAILED
    }

    /** Where the content of the most recent successful restore came from. */
    public enum RestoreSource {
        CLOUD,
        LOCAL_COPY,
        LEGACY_LOCAL
    }

    private final UserService userService;
    private volatile RestoreFailureStage lastRestoreFailureStage = null;
    private volatile String lastRestoreFailureReason = null;
    private volatile RestoreSource lastRestoreSource = null;

    public BackupService(SupabaseStorageService supabaseStorageService) {
        this(supabaseStorageService, new UserService());
    }

    public BackupService(SupabaseStorageService supabaseStorageService, UserService userService) {
        this.supabaseStorageService = supabaseStorageService;
        this.userService = (userService != null) ? userService : new UserService();
        this.uploadExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "backup-upload");
            thread.setDaemon(true);
            return thread;
        });
    }

    public RestoreFailureStage getLastRestoreFailureStage() {
        return lastRestoreFailureStage;
    }

    public void setFolderMonitorService(FolderMonitorService folderMonitorService) {
        this.folderMonitorService = folderMonitorService;
    }

    public FolderMonitorService getFolderMonitorService() {
        return folderMonitorService;
    }

    public void useCloudCatalog(BackupCatalogService catalog) {
        cloudCatalog = catalog;
    }

    public BackupCatalogService getCloudCatalog() {
        return cloudCatalog;
    }

    public RemoveFailureStage getLastRemoveFailureStage() {
        return lastRemoveFailureStage;
    }

    public String getLastRemoveFailureReason() {
        return lastRemoveFailureReason;
    }

    public String getLastRestoreFailureReason() {
        return lastRestoreFailureReason;
    }

    public RestoreSource getLastRestoreSource() {
        return lastRestoreSource;
    }

    public String resolveCloudUserId(int userId) {
        try {
            Integer sessionUserId = SessionManager.getCurrentUserId();
            if (sessionUserId != null && sessionUserId == userId) {
                String sessionUid = SessionManager.getSupabaseUserId();
                if (sessionUid != null && !sessionUid.isBlank()) {
                    return sessionUid.trim();
                }
            }
            User sessionUser = SessionManager.restoreSession();
            if (sessionUser != null && sessionUser.getId() == userId) {
                String uid = sessionUser.getSupabaseUserId();
                if (uid != null && !uid.isBlank()) {
                    return uid.trim();
                }
            }
        } catch (Exception ignored) {}

        try {
            User dbUser = userService.findById(userId);
            if (dbUser != null && dbUser.getSupabaseUserId() != null && !dbUser.getSupabaseUserId().isBlank()) {
                return dbUser.getSupabaseUserId().trim();
            }
        } catch (Exception e) {
            System.err.println("[BACKUP] Error resolving cloud UUID for user " + userId + ": " + e.getMessage());
        }

        return null;
    }






    private Backup mapResultSetToBackup(ResultSet rs) throws SQLException {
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
        try {
            backup.setPinned(rs.getInt("is_pinned") == 1);
        } catch (SQLException ignored) {}
        try {
            backup.setActive(rs.getInt("is_active") == 1);
        } catch (SQLException ignored) {}
        return backup;
    }

    public List<Backup> getBackupsForUser(int userId) {
        List<Backup> backups = new ArrayList<>();

        String sql = """
        SELECT id, user_id, folder_id, file_name, original_path,
               backup_path, remote_path, event_type, version,
               upload_status, created_at, label, note, is_pinned, is_active
        FROM backups
        WHERE user_id = ?
        ORDER BY created_at DESC
        """;

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, userId);

            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    backups.add(mapResultSetToBackup(rs));
                }
            }

        } catch (SQLException e) {
            FailureLog.exception("Failed to load backups", e);
        }

        return backups;
    }

    public List<Backup> getRestorableBackups(int userId) {
        List<Backup> backups = new ArrayList<>();

        String sql = """
            SELECT id, user_id, folder_id, file_name, original_path,
                   backup_path, remote_path, event_type, version,
                   upload_status, created_at, label, note, is_pinned, is_active
            FROM backups
            WHERE user_id = ? AND (backup_path IS NOT NULL OR remote_path IS NOT NULL)
            ORDER BY file_name, version
            """;

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, userId);

            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    backups.add(mapResultSetToBackup(rs));
                }
            }
        } catch (SQLException e) {
            FailureLog.exception("Failed to load restorable backups", e);
        }

        return backups;
    }

    public boolean restoreBackup(Backup backup) {
        this.lastRestoreFailureStage = null;
        this.lastRestoreFailureReason = null;
        this.lastRestoreSource = null;

        if (backup == null) {
            this.lastRestoreFailureStage = RestoreFailureStage.NO_SOURCE_AVAILABLE;
            this.lastRestoreFailureReason = "Backup record is null.";
            System.err.println("[RESTORE] Failed: backup is null");
            return false;
        }

        String backupPathValue = backup.getBackupPath();
        String remotePathValue = backup.getRemotePath();
        String originalPathValue = backup.getOriginalPath();

        if (originalPathValue == null || originalPathValue.isBlank()) {
            this.lastRestoreFailureStage = RestoreFailureStage.INVALID_ORIGINAL_PATH;
            this.lastRestoreFailureReason = "Original file path is invalid or missing.";
            System.err.println("[RESTORE] Failed: original path is invalid");
            return false;
        }

        Path sourcePath = null;
        boolean isTempDownload = false;
        Path recoveryCopy = null;
        Path stagedWrite = null;
        Path originalPath = null;
        boolean suppressionArmed = false;

        try {
            // 1. Retrieve and verify the selected version's content before touching the live file.
            //    Order: cloud object first (authoritative), then a *verified* local copy.
            boolean hasRemote = remotePathValue != null && !remotePathValue.isBlank();
            String cloudFailure = null;

            if (hasRemote) {
                if (supabaseStorageService == null || !supabaseStorageService.isConfigured()) {
                    cloudFailure = "Remote storage is not configured for cloud download.";
                } else {
                    Path tempDownload = Files.createTempFile("falcon_restore_", ".tmp");
                    boolean downloaded = false;
                    try {
                        if (cloudCatalog != null && remotePathValue.matches("[0-9a-f-]{36}/catalog/[0-9a-f-]{36}")) {
                            cloudCatalog.download(backup.getUserId(), remotePathValue, tempDownload, this);
                            downloaded = true;
                        } else {
                            downloaded = supabaseStorageService.downloadFile(remotePathValue, tempDownload);
                        }
                    } catch (IOException | RuntimeException downloadEx) {
                        cloudFailure = "Cloud download failed: " + describeCloudFailure(downloadEx.getMessage());
                    }
                    if (downloaded && Files.isRegularFile(tempDownload)) {
                        sourcePath = tempDownload;
                        isTempDownload = true;
                        this.lastRestoreSource = RestoreSource.CLOUD;
                    } else {
                        Files.deleteIfExists(tempDownload);
                        if (cloudFailure == null) {
                            cloudFailure = "Cloud download failed: "
                                + describeCloudFailure(supabaseStorageService.getLastErrorMessage());
                        }
                    }
                }
            }

            if (sourcePath == null) {
                Path verified = findVerifiedLocalCopy(backup);
                if (verified != null) {
                    sourcePath = verified;
                    this.lastRestoreSource = RestoreSource.LOCAL_COPY;
                    if (cloudFailure != null) {
                        System.err.println("[RESTORE] " + cloudFailure + " Using verified local copy instead.");
                    }
                } else if (hasRemote) {
                    this.lastRestoreFailureStage = RestoreFailureStage.CLOUD_DOWNLOAD_FAILED;
                    this.lastRestoreFailureReason = cloudFailure + " No verified local copy of this version is available.";
                    System.err.println("[RESTORE] Failed: " + this.lastRestoreFailureReason);
                    return false;
                } else if (backupPathValue != null && !backupPathValue.isBlank()) {
                    // Legacy record without a cloud object: use the recorded local path as before.
                    sourcePath = Paths.get(backupPathValue);
                    if (!Files.isRegularFile(sourcePath)) {
                        Path standard = localCopyFile(backup.getUserId(), backup.getFolderId(),
                            backup.getFileName(), backup.getVersion());
                        if (Files.isRegularFile(standard)) {
                            sourcePath = standard;
                        } else {
                            this.lastRestoreFailureStage = RestoreFailureStage.LOCAL_FILE_MISSING;
                            this.lastRestoreFailureReason = "Local backup file not found at " + sourcePath;
                            System.err.println("[RESTORE] Failed: local backup file not found at " + sourcePath);
                            return false;
                        }
                    }
                    this.lastRestoreSource = RestoreSource.LEGACY_LOCAL;
                } else {
                    Path standard = localCopyFile(backup.getUserId(), backup.getFolderId(),
                        backup.getFileName(), backup.getVersion());
                    if (Files.isRegularFile(standard)) {
                        sourcePath = standard;
                        this.lastRestoreSource = RestoreSource.LEGACY_LOCAL;
                    } else {
                        this.lastRestoreFailureStage = RestoreFailureStage.NO_SOURCE_AVAILABLE;
                        this.lastRestoreFailureReason = "Backup upload failed or no restore source is available.";
                        System.err.println("[RESTORE] Failed: No valid backup source (neither remote nor local)");
                        return false;
                    }
                }
            }

            if (sourcePath == null || !Files.isRegularFile(sourcePath)) {
                this.lastRestoreFailureStage = RestoreFailureStage.NO_SOURCE_AVAILABLE;
                this.lastRestoreFailureReason = "Restore source is not accessible or valid.";
                return false;
            }

            String sourceHash = computeFileHash(sourcePath);
            if (sourceHash == null) {
                this.lastRestoreFailureStage = RestoreFailureStage.INTEGRITY_CHECK_FAILED;
                this.lastRestoreFailureReason = "The stored version could not be read, so nothing was restored.";
                return false;
            }

            originalPath = Paths.get(originalPathValue).toAbsolutePath().normalize();

            // 2. Preserve current working content in a temporary recovery copy before replacing it
            if (Files.isRegularFile(originalPath)) {
                try {
                    recoveryCopy = Files.createTempFile("falcon_restore_recovery_", ".tmp");
                    Files.copy(originalPath, recoveryCopy, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException e) {
                    this.lastRestoreFailureStage = RestoreFailureStage.PRESERVATION_FAILED;
                    this.lastRestoreFailureReason = "Failed to preserve current working content before restore: " + e.getMessage();
                    return false;
                }
            }

            // 3. Tell the watcher to ignore the events our own write is about to generate, then replace
            //    the working file atomically (write to a sibling staging file, verify, move into place).
            suppressRestoreEvent(originalPath, sourceHash);
            suppressionArmed = true;
            try {
                if (originalPath.getParent() != null) {
                    Files.createDirectories(originalPath.getParent());
                }
                stagedWrite = originalPath.resolveSibling("falcon_restore_" + System.nanoTime() + ".tmp");
                Files.copy(sourcePath, stagedWrite, StandardCopyOption.REPLACE_EXISTING);
                if (!sourceHash.equals(computeFileHash(stagedWrite))) {
                    throw new IOException("Restored content did not match the stored version.");
                }
                try {
                    Files.move(stagedWrite, originalPath,
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException notAtomic) {
                    Files.move(stagedWrite, originalPath, StandardCopyOption.REPLACE_EXISTING);
                }
                stagedWrite = null;
            } catch (IOException writeEx) {
                // The live file is only replaced by the final move; if anything is off, put the preserved copy back.
                if (recoveryCopy != null && Files.isRegularFile(recoveryCopy)) {
                    try {
                        String liveHash = computeFileHash(originalPath);
                        if (liveHash != null && !liveHash.equals(computeFileHash(recoveryCopy))) {
                            Files.copy(recoveryCopy, originalPath, StandardCopyOption.REPLACE_EXISTING);
                        }
                    } catch (IOException ignored) {}
                }
                clearSuppression(originalPath);
                suppressionArmed = false;
                this.lastRestoreFailureStage = RestoreFailureStage.FILE_WRITE_FAILED;
                this.lastRestoreFailureReason = "Failed to write restored file: " + writeEx.getMessage();
                FailureLog.exception("Failed to write file", writeEx);
                return false;
            }

            // 3b. Validate the final on-disk content before reporting success
            String restoredHash = computeFileHash(originalPath);
            if (!sourceHash.equals(restoredHash)) {
                if (recoveryCopy != null && Files.isRegularFile(recoveryCopy)) {
                    try {
                        Files.copy(recoveryCopy, originalPath, StandardCopyOption.REPLACE_EXISTING);
                    } catch (IOException ignored) {}
                }
                clearSuppression(originalPath);
                suppressionArmed = false;
                this.lastRestoreFailureStage = RestoreFailureStage.INTEGRITY_CHECK_FAILED;
                this.lastRestoreFailureReason = "The restored file did not match the stored version, so the previous content was kept.";
                System.err.println("[RESTORE] Failed: restored content hash mismatch for " + originalPath);
                return false;
            }

            // 4. Cancel/coordinate pending debounce jobs so automatic backup does not immediately create duplicate
            if (folderMonitorService != null) {
                folderMonitorService.cancelPendingDebounce(originalPath);
            }
            restoredPathHashes.put(originalPath.toString(), restoredHash);
            lastKnownHashes.put(originalPath.toString(), restoredHash);
            if (folderMonitorService != null) {
                folderMonitorService.setLastKnownContentHash(originalPath, restoredHash);
            }

            // 5. Mark restored version as active in SQLite (without creating any new version)
            setActiveVersion(backup.getFolderId(), backup.getOriginalPath(), backup.getId());
            backup.setActive(true);

            System.out.println("[RESTORE] Restored version " + backup.getVersion()
                + " from " + this.lastRestoreSource + " (marked active): " + originalPath);

            activityService.recordActivity(backup.getUserId(), "FILE_RESTORED",
                "File restored", backup.getFileName() + " \u00B7 v" + backup.getVersion());

            return true;
        } catch (IOException e) {
            if (recoveryCopy != null && Files.isRegularFile(recoveryCopy) && originalPath != null) {
                try {
                    Files.copy(recoveryCopy, originalPath, StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignored) {}
            }
            if (suppressionArmed && originalPath != null) {
                clearSuppression(originalPath);
            }
            this.lastRestoreFailureStage = RestoreFailureStage.FILE_WRITE_FAILED;
            this.lastRestoreFailureReason = "Restore failed: " + e.getMessage();
            FailureLog.exception("Restore backup", e);
            return false;
        } finally {
            if (isTempDownload && sourcePath != null) {
                try {
                    Files.deleteIfExists(sourcePath);
                } catch (IOException ignored) {}
            }
            if (stagedWrite != null) {
                try {
                    Files.deleteIfExists(stagedWrite);
                } catch (IOException ignored) {}
            }
            if (recoveryCopy != null) {
                try {
                    Files.deleteIfExists(recoveryCopy);
                } catch (IOException ignored) {}
            }
        }
    }

    /**
     * Turns a low-level storage error into a short, user-presentable explanation without exposing
     * URLs, tokens or response bodies.
     */
    private String describeCloudFailure(String rawMessage) {
        int status = (supabaseStorageService != null) ? supabaseStorageService.getLastStatusCode() : 0;
        if (status == 401 || status == 403) {
            return "your cloud session is missing or has expired. Sign out and sign in again, then retry.";
        }
        if (status == 404) {
            return "the stored copy of this version was not found in cloud storage.";
        }
        if (status >= 500) {
            return "cloud storage is temporarily unavailable. Please retry in a moment.";
        }
        String lower = rawMessage == null ? "" : rawMessage.toLowerCase(java.util.Locale.ROOT);
        if (status == 0 && (lower.contains("network") || lower.contains("timed out") || lower.contains("connect")
                || lower.contains("unknownhost") || lower.contains("timeout"))) {
            return "Falcon could not reach cloud storage. Check your internet connection and retry.";
        }
        if (rawMessage != null && !rawMessage.isBlank()) {
            return "cloud storage request failed.";
        }
        return "cloud storage did not return the file.";
    }

    // ────────────────────────────────────────────────
    //  Local safety copies (kept only until the cloud upload is confirmed)
    // ────────────────────────────────────────────────

    /**
     * Location for a version's local safety copy. Lives next to Falcon's active database
     * (data/backups/... in production) so isolated tests never write into real user data.
     */
    static Path localCopyFile(int userId, int folderId, String fileName, int version) {
        Path dbParent = Paths.get(DatabaseManager.getDatabasePath()).toAbsolutePath().normalize().getParent();
        Path root = (dbParent != null ? dbParent : Paths.get("data").toAbsolutePath()).resolve("backups");
        return root.resolve(String.valueOf(userId))
            .resolve(String.valueOf(folderId))
            .resolve(fileName)
            .resolve("version_" + version);
    }

    private static Path hashSidecarOf(Path localCopy) {
        return localCopy.resolveSibling(localCopy.getFileName().toString() + ".sha256");
    }

    /** Copies the staged snapshot into the local safety location and records its SHA-256 beside it. */
    private Path persistLocalCopy(Folder folder, String fileName, int version, Path stagedFile) {
        try {
            Path target = localCopyFile(folder.getUserId(), folder.getId(), fileName, version);
            Files.createDirectories(target.getParent());
            Files.copy(stagedFile, target, StandardCopyOption.REPLACE_EXISTING);
            String hash = computeFileHash(target);
            if (hash == null) {
                Files.deleteIfExists(target);
                return null;
            }
            Files.writeString(hashSidecarOf(target), hash);
            return target;
        } catch (IOException e) {
            FailureLog.exception("Could not keep a local safety copy", e);
            return null;
        }
    }

    private void deleteLocalCopy(Path localCopy) {
        if (localCopy == null) return;
        try {
            Files.deleteIfExists(localCopy);
            Files.deleteIfExists(hashSidecarOf(localCopy));
        } catch (IOException ignored) {}
    }

    /** A local copy is only trusted when its recorded SHA-256 matches its current content. */
    private boolean isVerifiedLocalCopy(Path candidate) {
        try {
            if (candidate == null || !Files.isRegularFile(candidate)) return false;
            Path sidecar = hashSidecarOf(candidate);
            if (!Files.isRegularFile(sidecar)) return false;
            String expected = Files.readString(sidecar).trim();
            String actual = computeFileHash(candidate);
            return !expected.isEmpty() && expected.equalsIgnoreCase(actual);
        } catch (Exception e) {
            return false;
        }
    }

    private Path findVerifiedLocalCopy(Backup backup) {
        if (backup.getBackupPath() != null && !backup.getBackupPath().isBlank()) {
            try {
                Path recorded = Paths.get(backup.getBackupPath());
                if (isVerifiedLocalCopy(recorded)) return recorded;
            } catch (Exception ignored) {}
        }
        Path standard = localCopyFile(backup.getUserId(), backup.getFolderId(),
            backup.getFileName(), backup.getVersion());
        return isVerifiedLocalCopy(standard) ? standard : null;
    }

    public void suppressRestoreEvent(Path path, String expectedHash) {
        if (path == null) return;
        String norm = path.toAbsolutePath().normalize().toString();
        ignorePathsUntil.put(norm, System.currentTimeMillis() + 5000);
        if (expectedHash != null) {
            restoredPathHashes.put(norm, expectedHash);
            lastKnownHashes.put(norm, expectedHash);
            if (folderMonitorService != null) {
                folderMonitorService.setLastKnownContentHash(path, expectedHash);
            }
        }
    }

    public void clearSuppression(Path path) {
        if (path == null) return;
        String norm = path.toAbsolutePath().normalize().toString();
        ignorePathsUntil.remove(norm);
        restoredPathHashes.remove(norm);
        lastKnownHashes.remove(norm);
        if (folderMonitorService != null) {
            folderMonitorService.cancelPendingDebounce(path);
        }
    }

    public Future<Boolean> createBackup(Folder folder, Path changedPath, String eventType) {
        Path stagingFile = null;
        try {
            if (changedPath == null || changedPath.getFileName() == null) {
                return CompletableFuture.completedFuture(false);
            }
            String originalPath = changedPath.toAbsolutePath().normalize().toString();
            String fileName = changedPath.getFileName().toString();

            // Never version, record, or upload Office temporary/lock files or internal ignored files
            if (FolderMonitorService.isTemporaryOrIgnoredFileName(fileName)) {
                System.out.println("[BACKUP] Ignoring temporary/lock file: " + originalPath);
                return CompletableFuture.completedFuture(false);
            }

            Long ignoreUntil = ignorePathsUntil.get(originalPath);
            if (ignoreUntil != null) {
                if (System.currentTimeMillis() < ignoreUntil) {
                    String restoredHash = restoredPathHashes.get(originalPath);
                    if (restoredHash != null) {
                        String currentHash = computeFileHash(changedPath);
                        if (restoredHash.equals(currentHash)) {
                            // Suppress redundant file-watcher event when content matches restored version
                            return CompletableFuture.completedFuture(false);
                        }
                    } else {
                        return CompletableFuture.completedFuture(false);
                    }
                    // File content differs from restored version -> genuine modification!
                    ignorePathsUntil.remove(originalPath);
                    restoredPathHashes.remove(originalPath);
                } else {
                    ignorePathsUntil.remove(originalPath);
                    restoredPathHashes.remove(originalPath);
                }
            }

            if ("DELETED".equals(eventType)) {
                lastKnownHashes.remove(originalPath);
                handleDeletion(folder, originalPath, fileName);
                return CompletableFuture.completedFuture(true);
            }

            if (!Files.isRegularFile(changedPath)) {
                return CompletableFuture.completedFuture(false);
            }

            // Deduplication on identical content for MODIFIED events
            String currentHash = computeFileHash(changedPath);
            if ("MODIFIED".equals(eventType) && currentHash != null) {
                String previousHash = lastKnownHashes.get(originalPath);
                if (previousHash != null && previousHash.equals(currentHash)) {
                    System.out.println("[BACKUP] Suppressing duplicate backup for unchanged content: " + originalPath);
                    return CompletableFuture.completedFuture(false);
                }
            }

            if (!supabaseStorageService.isConfigured()) {
                System.err.println("[BACKUP] Failed: Supabase not configured for monitoring");
                return CompletableFuture.completedFuture(false);
            }

            User owner = userService.findById(folder.getUserId());
            int maxVersions = com.falcon.models.PlanLimits.getMaxVersions(owner != null && owner.isPremium());
            int currentCount = getBackupCount(folder.getId(), originalPath);
            if (currentCount > maxVersions) {
                // A prior upload succeeded but retention could not finish. Retry that cleanup first.
                pruneOldVersions(folder.getId(), originalPath, maxVersions);
                currentCount = getBackupCount(folder.getId(), originalPath);
                if (currentCount > maxVersions) {
                    activityService.recordActivity(folder.getUserId(), "UPLOAD_FAILED", "Backup retention pending",
                            ActivityService.BACKUP_RETENTION);
                    return CompletableFuture.completedFuture(false);
                }
            }
            if (currentCount >= maxVersions && getBackupsForFile(folder.getId(), originalPath).stream()
                    .skip(1).noneMatch(BackupService::canPrune)) {
                if (!java.awt.GraphicsEnvironment.isHeadless()) {
                    javax.swing.SwingUtilities.invokeLater(() -> javax.swing.JOptionPane.showMessageDialog(null,
                            "Version limit reached for " + fileName + ". Older versions are protected or still uploading.",
                            "Version Limit", javax.swing.JOptionPane.WARNING_MESSAGE));
                }
                return CompletableFuture.completedFuture(false);
            }
            int version = getNextVersion(folder.getId(), originalPath);

            String cloudUid = resolveCloudUserId(folder.getUserId());
            if (cloudUid == null || cloudUid.isBlank()) {
                System.err.println("[BACKUP] Cloud backup failed: no authenticated Supabase UUID linked for user " + folder.getUserId());
                String createdAt = LocalDateTime.now().format(TIMESTAMP_FORMAT);
                Backup unlinkedBackup = new Backup(
                    folder.getUserId(),
                    folder.getId(),
                    fileName,
                    originalPath,
                    null,
                    null,
                    eventType != null && eventType.startsWith("RENAMED|") ? "RENAMED" : eventType,
                    version,
                    "FAILED",
                    createdAt
                );
                saveBackup(unlinkedBackup);
                return CompletableFuture.completedFuture(false);
            }

            stagingFile = Files.createTempFile("falcon_backup_", ".tmp");
            Files.copy(changedPath, stagingFile, StandardCopyOption.REPLACE_EXISTING);
            // Hash the bytes we actually captured (the live file may keep changing after this point).
            String stagedHash = computeFileHash(stagingFile);
            if (stagedHash != null) {
                currentHash = stagedHash;
            }

            String createdAt = LocalDateTime.now().format(TIMESTAMP_FORMAT);
            String actualEventType = eventType;
            String oldName = null;
            if (eventType != null && eventType.startsWith("RENAMED|")) {
                actualEventType = "RENAMED";
                oldName = eventType.substring("RENAMED|".length());
            }

            Backup backup = new Backup(
                folder.getUserId(),
                folder.getId(),
                fileName,
                originalPath,
                null,
                null,
                actualEventType,
                version,
                "PENDING",
                createdAt
            );

            int backupId = saveBackup(backup);
            if (backupId <= 0) {
                throw new SQLException("Could not save backup metadata for " + originalPath);
            }

            if (currentHash != null) {
                lastKnownHashes.put(originalPath, currentHash);
            }

            System.out.println("[BACKUP] Snapshot version " + version + ": " + originalPath);

            if (oldName != null) {
                activityService.recordActivity(folder.getUserId(), "FILE_RENAMED",
                    "File renamed", oldName + " \u2192 " + fileName);
            } else {
                activityService.recordActivity(folder.getUserId(), "VERSION_CREATED",
                    "Version created", fileName + " \u00B7 v" + version + " \u00B7 " + folder.getFolderName());
            }

            String remotePath = supabaseStorageService.buildRemotePath(
                cloudUid,
                folder.getId(),
                fileName,
                version
            );
            Future<Boolean> upload = scheduleUpload(folder, backupId, stagingFile, remotePath, originalPath, stagedHash, version, maxVersions);
            stagingFile = null; // The upload worker now owns this file.
            return upload;
        } catch (IOException | SQLException e) {
            String reason = e instanceof SQLException ? ActivityService.BACKUP_FOLDER : ActivityService.BACKUP_DISK;
            activityService.recordActivity(folder.getUserId(), "UPLOAD_FAILED", "Backup failed", reason);
            FailureLog.exception("Prepare backup", e);
            return CompletableFuture.completedFuture(false);
        } finally {
            if (stagingFile != null) {
                try {
                    Files.deleteIfExists(stagingFile);
                } catch (IOException e) {
                    FailureLog.exception("Could not remove temporary backup", e);
                }
            }
        }
    }

    public String computeFileHash(Path file) {
        return sha256(file);
    }

    static String sha256(Path file) {
        if (file == null || !Files.isRegularFile(file)) return null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream is = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = is.read(buffer)) != -1) {
                    md.update(buffer, 0, read);
                }
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    public void shutdown() {
        uploadExecutor.shutdown();
        try {
            if (!uploadExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                uploadExecutor.shutdownNow();
            }
        } catch (InterruptedException e) {
            uploadExecutor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private void handleDeletion(Folder folder, String originalPath, String fileName)
            throws SQLException {
        if (getBackupCount(folder.getId(), originalPath) == 0) {
            return;
        }

        int version = getNextVersion(folder.getId(), originalPath);
        String createdAt = LocalDateTime.now().format(TIMESTAMP_FORMAT);
        Backup backup = new Backup(
            folder.getUserId(),
            folder.getId(),
            fileName,
            originalPath,
            null,
            null,
            "DELETED",
            version,
            "NOT_APPLICABLE",
            createdAt
        );

        if (saveBackup(backup) > 0) {
            System.out.println("[BACKUP] Recorded deletion: " + originalPath);
        } else {
            System.err.println("[BACKUP] Failed: could not record deletion for " + originalPath);
        }
    }

    private Future<Boolean> scheduleUpload(Folder folder, int backupId, Path stagingFile,
                                           String legacyPath, String originalPath, String sha256, int version, int maxVersions) {
        return uploadExecutor.submit(() -> {
            int userId = folder.getUserId();
            try {
                String remotePath = legacyPath;
                boolean uploaded;
                BackupCatalogService.Reservation reservation = null;
                String owner = resolveCloudUserId(userId);
                if (cloudCatalog != null && owner != null) {
                    try {
                        String repository = cloudCatalog.repositoryKey(folder, owner, getBackupsForUser(userId));
                        reservation = cloudCatalog.reserve(folder, originalPath, stagingFile, sha256, repository, version);
                    } catch (BackupCatalogService.CatalogUnavailable absent) {
                        // Preserve uploads until the server migration is deployed.
                    }
                }
                if (reservation != null) {
                    remotePath = reservation.objectKey();
                    uploaded = cloudCatalog.upload(userId, stagingFile, reservation);
                } else {
                    uploaded = supabaseStorageService.uploadBackupObject(stagingFile, remotePath);
                }
                try {
                    if (uploaded) {
                        updateUploadSuccess(backupId, remotePath);
                        pruneOldVersions(folder.getId(), originalPath, maxVersions);
                        if (getBackupCount(folder.getId(), originalPath) > maxVersions) {
                            activityService.recordActivity(userId, "UPLOAD_FAILED", "Backup retention pending",
                                    ActivityService.BACKUP_RETENTION);
                        }
                    } else {
                        updateUploadInfo(backupId, null, "FAILED");
                        activityService.recordActivity(userId, "UPLOAD_FAILED", "Backup upload failed",
                                ActivityService.uploadError(supabaseStorageService.getLastStatusCode()));
                    }
                } catch (SQLException e) {
                    FailureLog.exception("Upload status update failed", e);
                }
                return uploaded;
            } catch (IOException e) {
                try {
                    updateUploadInfo(backupId, null, "FAILED");
                } catch (SQLException sqlError) {
                    System.err.println("[CATALOG] Could not save failed upload status.");
                }
                activityService.recordActivity(userId, "UPLOAD_FAILED", "Backup upload failed",
                        ActivityService.BACKUP_RETRY);
                return false;
            } finally {
                try {
                    Files.deleteIfExists(stagingFile);
                } catch (IOException ignored) {}
            }
        });
    }

    private Path buildBackupPath(Folder folder, String fileName, int version) {
        return Paths.get(
            BACKUP_ROOT,
            String.valueOf(folder.getUserId()),
            String.valueOf(folder.getId()),
            fileName,
            "version_" + version
        );
    }

    private int getNextVersion(int folderId, String originalPath) throws SQLException {
        String sql = """
            SELECT COALESCE(MAX(version), 0) + 1
            FROM backups
            WHERE folder_id = ? AND original_path = ?
            """;

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, folderId);
            pstmt.setString(2, originalPath);

            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 1;
            }
        }
    }

    private int getBackupCount(int folderId, String originalPath) throws SQLException {
        String sql = "SELECT COUNT(*) FROM backups WHERE folder_id = ? AND original_path = ?";

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, folderId);
            pstmt.setString(2, originalPath);

            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }

    
    public boolean updateVersionMetadata(int backupId, int userId, String label, String note) {
        if (!syncCatalogEdit(backupId, userId, label, note, null)) return false;
        String sql = "UPDATE backups SET label = ?, note = ? WHERE id = ? AND user_id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, label);
            pstmt.setString(2, note);
            pstmt.setInt(3, backupId);
            pstmt.setInt(4, userId);
            return pstmt.executeUpdate() > 0;
        } catch (SQLException e) {
            FailureLog.exception("Backup operation", e);
            return false;
        }
    }

    private int saveBackup(Backup backup) throws SQLException {
        boolean shouldBeActive = !"DELETED".equals(backup.getEventType());
        if (shouldBeActive) {
            String clearSql = "UPDATE backups SET is_active = 0 WHERE folder_id = ? AND original_path = ?";
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement clearStmt = conn.prepareStatement(clearSql)) {
                clearStmt.setInt(1, backup.getFolderId());
                clearStmt.setString(2, backup.getOriginalPath());
                clearStmt.executeUpdate();
            } catch (SQLException ignored) {}
        }

        String sql = """
            INSERT INTO backups (
                user_id, folder_id, file_name, original_path,
                backup_path, remote_path, event_type, version,
                upload_status, created_at, label, note, is_pinned, is_active
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {

            pstmt.setInt(1, backup.getUserId());
            pstmt.setInt(2, backup.getFolderId());
            pstmt.setString(3, backup.getFileName());
            pstmt.setString(4, backup.getOriginalPath());
            pstmt.setString(5, backup.getBackupPath());
            pstmt.setString(6, backup.getRemotePath());
            pstmt.setString(7, backup.getEventType());
            pstmt.setInt(8, backup.getVersion());
            pstmt.setString(9, backup.getUploadStatus());
            pstmt.setString(10, backup.getCreatedAt());
            pstmt.setString(11, backup.getLabel());
            pstmt.setString(12, backup.getNote());
            pstmt.setInt(13, backup.isPinned() ? 1 : 0);
            pstmt.setInt(14, shouldBeActive ? 1 : (backup.isActive() ? 1 : 0));
            backup.setActive(shouldBeActive);

            if (pstmt.executeUpdate() <= 0) {
                return -1;
            }

            try (ResultSet keys = pstmt.getGeneratedKeys()) {
                return keys.next() ? keys.getInt(1) : -1;
            }
        }
    }

    private void updateUploadInfo(int backupId, String remotePath, String uploadStatus)
            throws SQLException {
        String sql = """
            UPDATE backups
            SET remote_path = ?, upload_status = ?
            WHERE id = ?
            """;

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, remotePath);
            pstmt.setString(2, uploadStatus);
            pstmt.setInt(3, backupId);
            pstmt.executeUpdate();
        }
    }

    private void updateUploadSuccess(int backupId, String remotePath) throws SQLException {
        String sql = "UPDATE backups SET remote_path = ?, upload_status = 'UPLOADED', backup_path = NULL WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, remotePath);
            pstmt.setInt(2, backupId);
            pstmt.executeUpdate();
        }
    }

    public boolean updateBackupLabel(int backupId, int userId, String label) {
        String sql = "UPDATE backups SET label = ? WHERE id = ? AND user_id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, label);
            pstmt.setInt(2, backupId);
            pstmt.setInt(3, userId);
            return pstmt.executeUpdate() > 0;
        } catch (SQLException e) {
            FailureLog.exception("Backup operation", e);
            return false;
        }
    }

    public synchronized boolean setBackupPinned(int backupId, int userId, boolean pinned) {
        if (!syncCatalogEdit(backupId, userId, null, null, pinned)) return false;
        String sql = "UPDATE backups SET is_pinned = ? WHERE id = ? AND user_id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, pinned ? 1 : 0);
            pstmt.setInt(2, backupId);
            pstmt.setInt(3, userId);
            return pstmt.executeUpdate() > 0;
        } catch (SQLException e) {
            FailureLog.exception("Backup operation", e);
            return false;
        }
    }

    private boolean syncCatalogEdit(int backupId, int userId, String label, String note, Boolean pinned) {
        if (cloudCatalog == null) return true;
        String key;
        try (Connection connection = DatabaseManager.getConnection();
             PreparedStatement lookup = connection.prepareStatement("SELECT remote_path FROM backups WHERE id=? AND user_id=?")) {
            lookup.setInt(1, backupId);
            lookup.setInt(2, userId);
            try (ResultSet result = lookup.executeQuery()) {
                if (!result.next()) return false;
                key = result.getString(1);
            }
        } catch (SQLException e) {
            return false;
        }
        if (key == null || key.isBlank()) return true;
        try {
            boolean updated = cloudCatalog.edit(userId, key, label, note, pinned);
            // Legacy metadata is imported by the Repositories refresh when the originating database is available.
            return updated || !key.contains("/catalog/");
        } catch (BackupCatalogService.CatalogUnavailable e) {
            return !key.contains("/catalog/");
        } catch (IOException e) {
            return false;
        }
    }

    public List<Backup> getBackupsForFile(int folderId, String originalPath) {
        List<Backup> backups = new ArrayList<>();
        String sql = """
            SELECT id, user_id, folder_id, file_name, original_path,
                   backup_path, remote_path, event_type, version,
                   upload_status, created_at, label, note, is_pinned, is_active
            FROM backups
            WHERE folder_id = ? AND original_path = ?
            ORDER BY version DESC
            """;
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, folderId);
            pstmt.setString(2, originalPath);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    backups.add(mapResultSetToBackup(rs));
                }
            }
        } catch (SQLException e) {
            FailureLog.exception("Backup operation", e);
        }
        return backups;
    }

    public int pruneOldVersions(int folderId, String originalPath, int maxRetainedVersions) {
        if (maxRetainedVersions <= 0) return 0;
        List<Backup> allBackups = getBackupsForFile(folderId, originalPath);
        if (allBackups.size() <= maxRetainedVersions) {
            return 0;
        }

        int pruneCount = 0;
        int excess = allBackups.size() - maxRetainedVersions;

        // Scan from oldest (end of list) towards newer, skipping the latest version (index 0)
        for (int i = allBackups.size() - 1; i > 0 && excess > 0; i--) {
            Backup candidate = allBackups.get(i);
            if (!canPrune(candidate)) {
                continue;
            }

            if (deleteBackupRecordAndFiles(candidate)) {
                pruneCount++;
                excess--;
            } else {
                // Keep newer versions when the oldest eligible version could not be removed.
                break;
            }
        }
        return pruneCount;
    }

    private static boolean canPrune(Backup backup) {
        return !backup.isPinned() && !backup.isActive() && !"PENDING".equals(backup.getUploadStatus());
    }

    public synchronized boolean deleteBackupRecordAndFiles(Backup backup) {
        if (backup == null) return false;
        try {
            Backup stored = readBackupForOwner(backup.getId(), backup.getUserId());
            if (stored == null || !canPrune(stored) || isLatestVersion(stored)
                    || !removeCloudVersion(stored)) return false;
            return removeLocalVersion(stored);
        } catch (SQLException e) {
            FailureLog.exception("Could not remove the local backup record", e);
            return false;
        }
    }

    private Backup readBackupForOwner(int id, int userId) throws SQLException {
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement query = conn.prepareStatement("SELECT * FROM backups WHERE id=? AND user_id=?")) {
            query.setInt(1, id);
            query.setInt(2, userId);
            try (ResultSet row = query.executeQuery()) {
                return row.next() ? mapResultSetToBackup(row) : null;
            }
        }
    }

    private boolean removeCloudVersion(Backup backup) throws SQLException {
        String path = backup.getRemotePath();
        if (path == null || path.isBlank()) return true;
        if (supabaseStorageService == null || !supabaseStorageService.isConfigured()
                || !java.util.Objects.equals(SessionManager.getCurrentUserId(), backup.getUserId())) return false;
        String owner = SessionManager.getSupabaseUserId();
        User storedOwner = userService.findById(backup.getUserId());
        if (owner == null || owner.isBlank() || storedOwner == null
                || !owner.equalsIgnoreCase(storedOwner.getSupabaseUserId())
                || !(path.startsWith(owner + "/") || path.startsWith(backup.getUserId() + "/"))
                || path.contains("*") || path.contains("..") || !path.equals(path.strip())) return false;
        String token = supabaseStorageService.resolveAccessToken();
        if (token == null || token.isBlank()
                || !java.util.Objects.equals(SessionManager.getCurrentUserId(), backup.getUserId())
                || !owner.equals(SessionManager.getSupabaseUserId())) return false;
        if (supabaseStorageService.checkObjectExistence(path, token) == SupabaseStorageService.ObjectExistence.ABSENT) {
            return true;
        }
        supabaseStorageService.deleteFile(path, token);
        return supabaseStorageService.checkObjectExistence(path, token) == SupabaseStorageService.ObjectExistence.ABSENT;
    }

    private boolean removeLocalVersion(Backup backup) throws SQLException {
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement delete = conn.prepareStatement("DELETE FROM backups WHERE id=? AND user_id=?")) {
            delete.setInt(1, backup.getId());
            delete.setInt(2, backup.getUserId());
            if (delete.executeUpdate() != 1) return false;
        }
        try {
            if (backup.getBackupPath() != null && !backup.getBackupPath().isBlank()) {
                Files.deleteIfExists(Paths.get(backup.getBackupPath()));
            }
            Path standard = localCopyFile(backup.getUserId(), backup.getFolderId(),
                    backup.getFileName(), backup.getVersion());
            Files.deleteIfExists(standard);
            Files.deleteIfExists(hashSidecarOf(standard));
        } catch (IOException | java.nio.file.InvalidPathException e) {
            FailureLog.exception("Could not remove the local backup copy", e);
        }
        return true;
    }

    public byte[] getVersionContent(Backup backup) throws IOException {
        if (backup == null) {
            throw new IOException("Backup record is null");
        }
        if (backup.getBackupPath() != null && !backup.getBackupPath().isBlank()) {
            Path p = Paths.get(backup.getBackupPath());
            if (Files.isRegularFile(p)) {
                return Files.readAllBytes(p);
            }
        }
        try {
            Path standard = localCopyFile(backup.getUserId(), backup.getFolderId(),
                backup.getFileName(), backup.getVersion());
            if (Files.isRegularFile(standard)) {
                return Files.readAllBytes(standard);
            }
        } catch (Exception ignored) {}

        if (backup.getRemotePath() != null && !backup.getRemotePath().isBlank()
                && supabaseStorageService != null && supabaseStorageService.isConfigured()) {
            Path temp = Files.createTempFile("falcon_diff_", ".tmp");
            try {
                if (supabaseStorageService.downloadFile(backup.getRemotePath(), temp)) {
                    return Files.readAllBytes(temp);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        }

        // Only fall back to originalPath on disk if this backup is the latest version
        if (isLatestVersion(backup)) {
            if (backup.getOriginalPath() != null && !backup.getOriginalPath().isBlank()) {
                Path orig = Paths.get(backup.getOriginalPath());
                if (Files.isRegularFile(orig)) {
                    return Files.readAllBytes(orig);
                }
            }
        }

        throw new IOException("Content not available for version " + backup.getVersion() + " of " + backup.getFileName());
    }

    public boolean isLatestVersion(Backup backup) {
        if (backup == null || backup.getOriginalPath() == null) return false;
        String sql = "SELECT MAX(version) FROM backups WHERE folder_id = ? AND original_path = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, backup.getFolderId());
            pstmt.setString(2, backup.getOriginalPath());
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1) == backup.getVersion();
                }
            }
        } catch (SQLException ignored) {}
        return false;
    }

    public boolean isActiveVersion(Backup backup) {
        if (backup == null || backup.getOriginalPath() == null) return false;
        String sql = """
            SELECT id, is_active FROM backups
            WHERE folder_id = ? AND original_path = ?
            ORDER BY is_active DESC, version DESC
            LIMIT 1
            """;
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, backup.getFolderId());
            pstmt.setString(2, backup.getOriginalPath());
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt("id") == backup.getId();
                }
            }
        } catch (SQLException ignored) {}
        return false;
    }

    public boolean setActiveVersion(int folderId, String originalPath, int backupId) {
        String clearSql = "UPDATE backups SET is_active = 0 WHERE folder_id = ? AND original_path = ?";
        String setSql = "UPDATE backups SET is_active = 1 WHERE id = ? AND folder_id = ? AND original_path = ?";
        try (Connection conn = DatabaseManager.getConnection()) {
            conn.setAutoCommit(false);
            try (PreparedStatement clearStmt = conn.prepareStatement(clearSql);
                 PreparedStatement setStmt = conn.prepareStatement(setSql)) {
                clearStmt.setInt(1, folderId);
                clearStmt.setString(2, originalPath);
                clearStmt.executeUpdate();

                setStmt.setInt(1, backupId);
                setStmt.setInt(2, folderId);
                setStmt.setString(3, originalPath);
                int updated = setStmt.executeUpdate();
                conn.commit();
                return updated > 0;
            } catch (SQLException e) {
                conn.rollback();
                throw e;
            } finally {
                conn.setAutoCommit(true);
            }
        } catch (SQLException e) {
            FailureLog.exception("Error setting active version", e);
            return false;
        }
    }

    public int countRecoverableVersions(int folderId, String originalPath) {
        if (originalPath == null) return 0;
        String sql = "SELECT COUNT(*) FROM backups WHERE folder_id = ? AND original_path = ? AND event_type != 'DELETED'";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, folderId);
            pstmt.setString(2, originalPath);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getInt(1);
                }
            }
        } catch (SQLException ignored) {}
        return 0;
    }

    public synchronized boolean removeVersion(Backup backup, int requestingUserId, boolean forceUnpin) {
        this.lastRemoveFailureStage = null;
        this.lastRemoveFailureReason = null;

        if (backup == null) {
            this.lastRemoveFailureStage = RemoveFailureStage.DATABASE_ERROR;
            this.lastRemoveFailureReason = "Backup record is null.";
            return false;
        }

        // 1. Authorization check
        if (backup.getUserId() != requestingUserId) {
            this.lastRemoveFailureStage = RemoveFailureStage.UNAUTHORIZED;
            this.lastRemoveFailureReason = "Unauthorized: this version does not belong to user " + requestingUserId + ".";
            return false;
        }

        try {
            backup = readBackupForOwner(backup.getId(), requestingUserId);
            if (backup == null) {
                this.lastRemoveFailureStage = RemoveFailureStage.UNAUTHORIZED;
                this.lastRemoveFailureReason = "This version does not belong to the requesting user.";
                return false;
            }
        } catch (SQLException e) {
            this.lastRemoveFailureStage = RemoveFailureStage.DATABASE_ERROR;
            this.lastRemoveFailureReason = "Could not verify the saved backup version.";
            return false;
        }
        if ("PENDING".equals(backup.getUploadStatus())) {
            this.lastRemoveFailureStage = RemoveFailureStage.CLOUD_DELETE_FAILED;
            this.lastRemoveFailureReason = "This version is still uploading. Wait for it to finish before removing it.";
            return false;
        }

        // 2. Active version protection: cannot remove the active version
        if (isActiveVersion(backup)) {
            this.lastRemoveFailureStage = RemoveFailureStage.ACTIVE_VERSION;
            this.lastRemoveFailureReason = "Cannot remove Version " + backup.getVersion() + ": it is currently the active version. Switch to another version before deleting this one.";
            return false;
        }

        // 3. Last recoverable version protection: cannot delete if it's the only one left
        int recoverable = countRecoverableVersions(backup.getFolderId(), backup.getOriginalPath());
        if (recoverable <= 1) {
            this.lastRemoveFailureStage = RemoveFailureStage.LAST_RECOVERABLE_VERSION;
            this.lastRemoveFailureReason = "Cannot remove Version " + backup.getVersion() + ": it is the only remaining version for this file.";
            return false;
        }

        // 4. Pinning protection: require explicit confirmation (forceUnpin)
        if (backup.isPinned() && !forceUnpin) {
            this.lastRemoveFailureStage = RemoveFailureStage.PINNED_VERSION;
            this.lastRemoveFailureReason = "Cannot remove a pinned version without explicit unpin confirmation.";
            return false;
        }

        try {
            if (!removeCloudVersion(backup)) {
                this.lastRemoveFailureStage = RemoveFailureStage.CLOUD_DELETE_FAILED;
                this.lastRemoveFailureReason = "Cloud deletion failed or could not be confirmed for this account. Version metadata has been retained.";
                return false;
            }
            if (!removeLocalVersion(backup)) {
                this.lastRemoveFailureStage = RemoveFailureStage.DATABASE_ERROR;
                this.lastRemoveFailureReason = "Database record could not be deleted.";
                return false;
            }
        } catch (SQLException e) {
            this.lastRemoveFailureStage = RemoveFailureStage.DATABASE_ERROR;
            this.lastRemoveFailureReason = "Database error while removing version: " + e.getMessage();
            return false;
        }

        // 8. Record activity
        activityService.recordActivity(requestingUserId, "VERSION_REMOVED",
            "Version removed", backup.getFileName() + " \u00B7 v" + backup.getVersion());

        return true;
    }

}
