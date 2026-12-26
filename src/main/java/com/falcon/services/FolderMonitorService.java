package com.falcon.services;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Folder;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public class FolderMonitorService {

    public static final long DEFAULT_DEBOUNCE_DELAY_MS = 30000L; // 30 seconds default debounce
    public static final long ACTIVE_DEBOUNCE_DELAY_MS = 2000L; // 2 seconds responsive delay for desktop app
    private volatile Runnable onBackupCreated;
    private volatile long debounceDelayMs = resolveDefaultDebounceDelay();

    public void setOnBackupCreated(Runnable onBackupCreated) {
        this.onBackupCreated = onBackupCreated;
    }

    public Runnable getOnBackupCreated() {
        return this.onBackupCreated;
    }

    private void triggerBackupCreated(java.util.concurrent.Future<Boolean> future) {
        if (onBackupCreated == null) return;
        if (future instanceof java.util.concurrent.CompletableFuture<Boolean> cf) {
            cf.thenAccept(success -> {
                if (Boolean.TRUE.equals(success)) {
                    javax.swing.SwingUtilities.invokeLater(onBackupCreated);
                }
            });
        } else if (future != null) {
            Thread t = new Thread(() -> {
                try {
                    if (Boolean.TRUE.equals(future.get(10, TimeUnit.SECONDS))) {
                        javax.swing.SwingUtilities.invokeLater(onBackupCreated);
                    }
                } catch (Exception ignored) {}
            }, "backup-ui-refresh");
            t.setDaemon(true);
            t.start();
        }
    }

    private static long resolveDefaultDebounceDelay() {
        String prop = System.getProperty("falcon.debounce.delay.ms");
        if (prop != null && !prop.isBlank()) {
            try {
                long val = Long.parseLong(prop.trim());
                if (val >= 0) return val;
            } catch (NumberFormatException ignored) {}
        }
        return DEFAULT_DEBOUNCE_DELAY_MS;
    }

    /**
     * File-name patterns that Falcon must never monitor or back up.
     * Covers SQLite database, journal, WAL, SHM, and temp files.
     */
    private static final Set<String> IGNORED_FILE_NAMES = Set.of(
        "falcon.db",
        "falcon.db-journal",
        "falcon.db-wal",
        "falcon.db-shm"
    );

    private static final Set<String> IGNORED_FILE_PREFIXES = Set.of(
        "falcon_backup_"   // staging temp files created by BackupService
    );

    private static final Set<String> IGNORED_FILE_SUFFIXES = Set.of(
        ".db-journal", ".db-wal", ".db-shm"   // SQLite companion files for any .db
    );

    /** Resolved absolute path to Falcon's data directory (contains falcon.db). */
    private final Path falconDataDir;

    private final BackupService backupService;
    private WatchService watchService;
    private ExecutorService executor;
    private ScheduledExecutorService debounceExecutor;
    private final Map<Path, WatchKey> monitoredFolders = new ConcurrentHashMap<>();
    private final Map<WatchKey, Path> watchKeys = new ConcurrentHashMap<>();
    private final Map<Path, Folder> folderInfo = new ConcurrentHashMap<>();
    private final Map<Path, ScheduledFuture<?>> pendingDebounces = new ConcurrentHashMap<>();
    private final Map<Path, ScheduledFuture<?>> pendingDeletes = new ConcurrentHashMap<>();
    private final Map<Path, String> lastKnownContentHashes = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);

    public FolderMonitorService(BackupService backupService) {
        this(backupService, resolveDefaultDebounceDelay());
    }

    public FolderMonitorService(BackupService backupService, long debounceDelayMs) {
        this.backupService = backupService;
        if (this.backupService != null) {
            this.backupService.setFolderMonitorService(this);
        }
        this.debounceDelayMs = debounceDelayMs >= 0 ? debounceDelayMs : DEFAULT_DEBOUNCE_DELAY_MS;

        // Resolve Falcon's own data directory so we can exclude it from monitoring.
        Path dbPath = Paths.get(DatabaseManager.getDatabasePath()).toAbsolutePath().normalize();
        this.falconDataDir = dbPath.getParent();
    }

    public void setDebounceDelayMs(long delayMs) {
        if (delayMs < 0) {
            throw new IllegalArgumentException("Debounce delay cannot be negative");
        }
        this.debounceDelayMs = delayMs;
    }

    public long getDebounceDelayMs() {
        return this.debounceDelayMs;
    }

    public boolean hasPendingDebounce(Path file) {
        ScheduledFuture<?> f = pendingDebounces.get(file);
        return f != null && !f.isDone() && !f.isCancelled();
    }

    public void cancelPendingDebounce(Path file) {
        if (file == null) return;
        Path norm = file.toAbsolutePath().normalize();
        ScheduledFuture<?> f = pendingDebounces.remove(norm);
        if (f != null) {
            f.cancel(false);
        }
    }

    public void setLastKnownContentHash(Path file, String hash) {
        if (file != null && hash != null) {
            lastKnownContentHashes.put(file.toAbsolutePath().normalize(), hash);
        }
    }

    public void removeLastKnownContentHash(Path file) {
        if (file != null) {
            lastKnownContentHashes.remove(file.toAbsolutePath().normalize());
        }
    }

    // ────────────────────────────────────────────────
    //  Exclusion helpers
    // ────────────────────────────────────────────────

    /**
     * Returns true if the given directory is (or is inside) Falcon's internal
     * data directory and should NOT be registered with the WatchService.
     */
    private boolean isExcludedDirectory(Path dir) {
        Path normalized = dir.toAbsolutePath().normalize();
        return normalized.equals(falconDataDir) || normalized.startsWith(falconDataDir);
    }

    /**
     * Returns true if the given file name or path represents a Microsoft Office / LibreOffice
     * temporary, lock, or atomic-save working file (or Falcon internal staging file) that must
     * never be monitored, versioned, or uploaded.
     */
    public static boolean isTemporaryOrIgnoredFile(Path path) {
        if (path == null || path.getFileName() == null) {
            return true;
        }
        return isTemporaryOrIgnoredFileName(path.getFileName().toString());
    }

    /**
     * Checks whether a filename matches known Office temporary/lock patterns or internal
     * ignored file rules, without broadly ignoring legitimate user documents (.docx, .doc,
     * .xlsx, .pptx, or general user .tmp files).
     */
    public static boolean isTemporaryOrIgnoredFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return true;
        }
        String name = fileName.trim();
        String lower = name.toLowerCase(java.util.Locale.ROOT);

        // 1. Exact internal database names
        if (IGNORED_FILE_NAMES.contains(lower) || IGNORED_FILE_NAMES.contains(name)) {
            return true;
        }

        // 2. Internal staging prefixes (e.g. falcon_backup_*, falcon_restore_*, falcon_view_*)
        for (String prefix : IGNORED_FILE_PREFIXES) {
            if (lower.startsWith(prefix)) {
                return true;
            }
        }
        if (lower.startsWith("falcon_restore_") || lower.startsWith("falcon_view_")) {
            return true;
        }

        // 3. SQLite companion suffixes (.db-journal, .db-wal, .db-shm)
        for (String suffix : IGNORED_FILE_SUFFIXES) {
            if (lower.endsWith(suffix)) {
                return true;
            }
        }

        // 4. Microsoft Office owner/lock files and temporary files beginning with "~$"
        //    Examples: ~$it 1 questions.docx, ~$WRD0000.tmp, ~$WRL0001.tmp, ~$Book1.xlsx, ~$Presentation.pptx
        if (name.startsWith("~$")) {
            return true;
        }

        // 5. Microsoft Word / Office temporary working/autosave/atomic-save files:
        //    ~WRDxxxx.tmp, ~WRLxxxx.tmp, ~WRAxxxx.tmp, ~WRFxxxx.tmp, ~WRSxxxx.tmp, ~DFTxxxx.tmp, or ~*.tmp
        if (name.startsWith("~") && lower.endsWith(".tmp")) {
            return true;
        }

        // 6. LibreOffice / OpenOffice lock files: .~lock.Filename.docx#
        if (name.startsWith(".~lock.") && name.endsWith("#")) {
            return true;
        }

        // 7. Microsoft Excel / PowerPoint atomic-save 8-hex-digit .tmp files (e.g. AE3F102B.tmp -> [0-9A-F]{8}.tmp)
        if (name.length() == 12 && lower.endsWith(".tmp")) {
            boolean allUpperHex = true;
            for (int i = 0; i < 8; i++) {
                char c = name.charAt(i);
                if (!((c >= '0' && c <= '9') || (c >= 'A' && c <= 'F'))) {
                    allUpperHex = false;
                    break;
                }
            }
            if (allUpperHex) {
                return true;
            }
        }

        return false;
    }

    /**
     * Returns true if the given file path is a Falcon internal / SQLite / Office temporary file
     * that must never be backed up or versioned.
     */
    public boolean isExcludedFile(Path fullPath) {
        if (fullPath == null || fullPath.getFileName() == null) {
            return true;
        }

        if (isTemporaryOrIgnoredFileName(fullPath.getFileName().toString())) {
            return true;
        }

        // File resides inside Falcon's data directory
        Path normalized = fullPath.toAbsolutePath().normalize();
        if (falconDataDir != null && normalized.startsWith(falconDataDir)) {
            return true;
        }

        return false;
    }

    // ────────────────────────────────────────────────
    //  Start / stop monitoring
    // ────────────────────────────────────────────────

    public synchronized void startMonitoring(Folder folder) {
        Path rootPath = resolvePath(folder.getFolderPath());
        if (rootPath == null || !Files.isDirectory(rootPath)) {
            System.err.println("[MONITOR] Folder does not exist or is not accessible: " + folder.getFolderPath());
            return;
        }

        try {
            ensureStarted();
            registerRecursively(rootPath, folder);
            System.out.println("[MONITOR] Started monitoring recursively: " + rootPath);
        } catch (IOException e) {
            System.err.println("[MONITOR] Failed to start monitoring " + rootPath + ": " + e.getMessage());
        }
    }

    private void registerRecursively(Path rootPath, Folder folder) throws IOException {
        try {
            Files.walk(rootPath)
                .filter(Files::isDirectory)
                .filter(dir -> !isExcludedDirectory(dir))
                .forEach(dir -> {
                    try {
                        registerDirectory(dir, folder);
                    } catch (IOException e) {
                        System.err.println("[MONITOR] Failed to register directory: " + dir);
                    }
                });
        } catch (IOException e) {
            System.err.println("[MONITOR] Failed to walk directory tree: " + rootPath);
            if (!isExcludedDirectory(rootPath)) {
                registerDirectory(rootPath, folder);
            }
        }
    }

    private void registerDirectory(Path dir, Folder folder) throws IOException {
        if (monitoredFolders.containsKey(dir)) {
            folderInfo.put(dir, folder);
            return;
        }

        WatchKey key = dir.register(
            watchService,
            StandardWatchEventKinds.ENTRY_CREATE,
            StandardWatchEventKinds.ENTRY_MODIFY,
            StandardWatchEventKinds.ENTRY_DELETE
        );
        monitoredFolders.put(dir, key);
        watchKeys.put(key, dir);
        folderInfo.put(dir, folder);
    }

    public synchronized void stopMonitoring(String folderPath) {
        Path targetRoot = resolvePath(folderPath);
        if (targetRoot == null) {
            return;
        }

        Folder targetFolder = folderInfo.get(targetRoot);
        if (targetFolder == null) {
            return;
        }

        java.util.Iterator<Map.Entry<Path, WatchKey>> it = monitoredFolders.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Path, WatchKey> entry = it.next();
            Path p = entry.getKey();
            Folder f = folderInfo.get(p);
            if (f != null && f.getId() == targetFolder.getId()) {
                WatchKey k = entry.getValue();
                k.cancel();
                watchKeys.remove(k);
                folderInfo.remove(p);
                cancelDebouncesForFolder(p);
                it.remove();
            }
        }
        System.out.println("[MONITOR] Stopped monitoring: " + targetRoot + " and subdirectories");
    }

    public void startMonitoringAll(List<Folder> folders) {
        for (Folder folder : folders) {
            startMonitoring(folder);
        }
    }

    public synchronized void stopAll() {
        running.set(false);

        for (WatchKey key : monitoredFolders.values()) {
            key.cancel();
        }
        monitoredFolders.clear();
        watchKeys.clear();
        folderInfo.clear();
        
        for (ScheduledFuture<?> future : pendingDebounces.values()) {
            future.cancel(false);
        }
        pendingDebounces.clear();
        
        for (ScheduledFuture<?> future : pendingDeletes.values()) {
            future.cancel(false);
        }
        pendingDeletes.clear();
        lastKnownContentHashes.clear();

        if (watchService != null) {
            try {
                watchService.close();
            } catch (IOException e) {
                System.err.println("[MONITOR] Error closing WatchService: " + e.getMessage());
            }
            watchService = null;
        }

        if (executor != null) {
            executor.shutdownNow();
            try {
                executor.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            executor = null;
        }

        if (debounceExecutor != null) {
            debounceExecutor.shutdownNow();
            try {
                debounceExecutor.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            debounceExecutor = null;
        }

        System.out.println("[MONITOR] All monitoring stopped.");
    }

    // ────────────────────────────────────────────────
    //  WatchService infrastructure
    // ────────────────────────────────────────────────

    private void ensureStarted() throws IOException {
        if (watchService != null) {
            return;
        }

        watchService = FileSystems.getDefault().newWatchService();
        running.set(true);
        
        executor = Executors.newSingleThreadExecutor(r -> {
            Thread thread = new Thread(r, "folder-monitor");
            thread.setDaemon(true);
            return thread;
        });
        
        debounceExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "folder-monitor-debounce");
            thread.setDaemon(true);
            return thread;
        });

        executor.submit(this::watchLoop);
    }

    // ────────────────────────────────────────────────
    //  Event loop
    // ────────────────────────────────────────────────

    private void watchLoop() {
        while (running.get()) {
            WatchKey key;
            try {
                key = watchService.take();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (ClosedWatchServiceException e) {
                break;
            }

            Path dir = watchKeys.get(key);
            if (dir == null || !monitoredFolders.containsKey(dir)) {
                key.pollEvents();
                continue;
            }

            if (!key.isValid()) {
                handleInvalidKey(dir, key);
                continue;
            }

            for (WatchEvent<?> event : key.pollEvents()) {
                WatchEvent.Kind<?> kind = event.kind();
                if (kind == StandardWatchEventKinds.OVERFLOW) {
                    continue;
                }

                @SuppressWarnings("unchecked")
                WatchEvent<Path> pathEvent = (WatchEvent<Path>) event;
                Path fileName = pathEvent.context();
                Path fullPath = dir.resolve(fileName).normalize();
                String eventType = mapEventType(kind);

                // ── Exclusion gate ──
                if (isExcludedFile(fullPath)) {
                    continue;
                }

                logEvent(kind, fullPath.toString());

                if (eventType != null && monitoredFolders.containsKey(dir)) {
                    // Directory created → register recursively, do NOT backup
                    if (kind == StandardWatchEventKinds.ENTRY_CREATE && Files.isDirectory(fullPath)) {
                        if (!isExcludedDirectory(fullPath)) {
                            Folder folder = folderInfo.get(dir);
                            if (folder != null) {
                                try {
                                    registerRecursively(fullPath, folder);
                                } catch (IOException e) {
                                    System.err.println("[MONITOR] Failed to recursively register new directory: " + fullPath);
                                }
                            }
                        }
                        continue;
                    }
                    
                    // Directory deleted → unregister, do NOT backup
                    if (kind == StandardWatchEventKinds.ENTRY_DELETE) {
                        boolean wasMonitoredDir = cleanupDeletedDirectoryTree(fullPath);
                        if (wasMonitoredDir) {
                            continue;
                        }
                    }
                    
                    // Directory modified → skip (no file to backup)
                    if (kind == StandardWatchEventKinds.ENTRY_MODIFY && Files.isDirectory(fullPath)) {
                        continue;
                    }

                    processEvent(dir, fullPath, eventType);
                }
            }

            key.reset();
        }
    }
    
    private boolean cleanupDeletedDirectoryTree(Path deletedPath) {
        boolean wasDir = false;
        java.util.Iterator<Map.Entry<Path, WatchKey>> it = monitoredFolders.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Path, WatchKey> entry = it.next();
            Path p = entry.getKey();
            if (p.equals(deletedPath) || p.startsWith(deletedPath)) {
                if (p.equals(deletedPath)) wasDir = true;
                WatchKey k = entry.getValue();
                k.cancel();
                watchKeys.remove(k);
                folderInfo.remove(p);
                it.remove();
            }
        }
        if (wasDir) {
            cancelDebouncesForFolder(deletedPath);
        }
        return wasDir;
    }

    /**
     * Reads the file and computes its SHA-256 hash if the file exists, is readable,
     * and its content is stable (size does not change between start and end of read).
     * Avoids capturing partially written or locked files.
     *
     * @return SHA-256 hex string if stable and readable, or null if unreadable/unstable/deleted
     */
    public static String computeStableFileHash(Path file) {
        if (file == null || !Files.exists(file) || !Files.isRegularFile(file) || !Files.isReadable(file)) {
            return null;
        }
        try {
            long size1 = Files.size(file);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            try (InputStream is = Files.newInputStream(file)) {
                byte[] buffer = new byte[8192];
                int read;
                long totalRead = 0;
                while ((read = is.read(buffer)) != -1) {
                    md.update(buffer, 0, read);
                    totalRead += read;
                }
                if (totalRead != size1) {
                    return null; // File grew or shrank during read -> not stable
                }
            }
            long size2 = Files.size(file);
            if (size1 != size2) {
                return null; // Size changed between start and end of read
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            // IOException (e.g. file lock on Windows, permission denied, concurrent write)
            return null;
        }
    }

    // ────────────────────────────────────────────────
    //  Event processing (with debounce for MODIFY)
    // ────────────────────────────────────────────────
    
    private void processEvent(Path dir, Path fullPath, String eventType) {
        Folder folder = folderInfo.get(dir);
        if (folder == null) return;
        
        if ("MODIFIED".equals(eventType)) {
            // Cancel existing debounce if any (resets timer on every subsequent modification)
            ScheduledFuture<?> existing = pendingDebounces.get(fullPath);
            if (existing != null) {
                existing.cancel(false);
            }
            
            // Schedule new debounce task after configured delay (default 3 seconds)
            ScheduledFuture<?> future = debounceExecutor.schedule(() -> {
                pendingDebounces.remove(fullPath);
                
                // 1. Re-check that the folder is still monitored
                if (!monitoredFolders.containsKey(dir)) {
                    return;
                }

                // 2. Ensure file is readable and content is stable (avoid partially written files)
                String currentHash = null;
                for (int attempt = 0; attempt < 3; attempt++) {
                    currentHash = computeStableFileHash(fullPath);
                    if (currentHash != null) {
                        break;
                    }
                    if (attempt < 2) {
                        try {
                            Thread.sleep(50);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            return;
                        }
                    }
                }

                if (currentHash == null) {
                    System.err.println("[MONITOR] Skipping backup: file is unreadable, unstable, or deleted: " + fullPath);
                    return;
                }

                // 3. Content comparison / deduplication (avoid duplicate versions on unchanged content)
                String previousHash = lastKnownContentHashes.get(fullPath);
                if (previousHash != null && previousHash.equals(currentHash)) {
                    System.out.println("[MONITOR] Skipping duplicate version: content unchanged for " + fullPath);
                    return;
                }

                // 4. Update known hash and create backup
                lastKnownContentHashes.put(fullPath, currentHash);
                triggerBackupCreated(backupService.createBackup(folder, fullPath, eventType));
            }, debounceDelayMs, TimeUnit.MILLISECONDS);
            
            pendingDebounces.put(fullPath, future);
        } else if ("DELETED".equals(eventType)) {
            ScheduledFuture<?> existing = pendingDebounces.remove(fullPath);
            if (existing != null) {
                existing.cancel(false);
            }
            lastKnownContentHashes.remove(fullPath);
            
            // Delay deletion processing to allow correlation with CREATE (Rename detection)
            ScheduledFuture<?> future = debounceExecutor.schedule(() -> {
                pendingDeletes.remove(fullPath);
                if (monitoredFolders.containsKey(dir)) {
                    triggerBackupCreated(backupService.createBackup(folder, fullPath, eventType));
                }
            }, 100, TimeUnit.MILLISECONDS);
            
            pendingDeletes.put(fullPath, future);
        } else if ("CREATED".equals(eventType)) {
            // Check for pending delete in the SAME directory to correlate as a RENAME
            Path renamedFrom = null;
            for (Map.Entry<Path, ScheduledFuture<?>> entry : pendingDeletes.entrySet()) {
                Path deletedPath = entry.getKey();
                if (deletedPath.getParent().equals(dir)) {
                    renamedFrom = deletedPath;
                    entry.getValue().cancel(false);
                    pendingDeletes.remove(deletedPath);
                    break;
                }
            }
            
            if (renamedFrom != null) {
                // Detected a rename! Pass the old name in the event type so BackupService can log it
                lastKnownContentHashes.remove(renamedFrom);
                String renameEvent = "RENAMED|" + renamedFrom.getFileName().toString();
                String currentHash = computeStableFileHash(fullPath);
                if (currentHash != null) {
                    lastKnownContentHashes.put(fullPath, currentHash);
                }
                triggerBackupCreated(backupService.createBackup(folder, fullPath, renameEvent));
            } else {
                // Normal create
                String currentHash = computeStableFileHash(fullPath);
                if (currentHash != null) {
                    lastKnownContentHashes.put(fullPath, currentHash);
                }
                triggerBackupCreated(backupService.createBackup(folder, fullPath, eventType));
            }
        }
    }

    private void cancelDebouncesForFolder(Path folderPath) {
        pendingDebounces.entrySet().removeIf(entry -> {
            Path filePath = entry.getKey();
            if (filePath.startsWith(folderPath)) {
                entry.getValue().cancel(false);
                return true;
            }
            return false;
        });
        pendingDeletes.entrySet().removeIf(entry -> {
            Path filePath = entry.getKey();
            if (filePath.startsWith(folderPath)) {
                entry.getValue().cancel(false);
                return true;
            }
            return false;
        });
        lastKnownContentHashes.keySet().removeIf(p -> p.startsWith(folderPath));
    }

    private void handleInvalidKey(Path dir, WatchKey key) {
        System.out.println("[MONITOR] Folder no longer accessible, stopping monitoring: " + dir);
        key.cancel();
        watchKeys.remove(key);
        monitoredFolders.remove(dir);
        folderInfo.remove(dir);
        cancelDebouncesForFolder(dir);
    }

    private String mapEventType(WatchEvent.Kind<?> kind) {
        if (kind == StandardWatchEventKinds.ENTRY_CREATE) {
            return "CREATED";
        }
        if (kind == StandardWatchEventKinds.ENTRY_MODIFY) {
            return "MODIFIED";
        }
        if (kind == StandardWatchEventKinds.ENTRY_DELETE) {
            return "DELETED";
        }
        return null;
    }

    private void logEvent(WatchEvent.Kind<?> kind, String fullPath) {
        if (kind == StandardWatchEventKinds.ENTRY_CREATE) {
            System.out.println("[MONITOR] CREATED: " + fullPath);
        } else if (kind == StandardWatchEventKinds.ENTRY_MODIFY) {
            System.out.println("[MONITOR] MODIFIED: " + fullPath);
        } else if (kind == StandardWatchEventKinds.ENTRY_DELETE) {
            System.out.println("[MONITOR] DELETED: " + fullPath);
        }
    }

    private Path resolvePath(String folderPath) {
        try {
            return Paths.get(folderPath).toAbsolutePath().normalize();
        } catch (Exception e) {
            System.err.println("[MONITOR] Invalid folder path: " + folderPath);
            return null;
        }
    }
}
