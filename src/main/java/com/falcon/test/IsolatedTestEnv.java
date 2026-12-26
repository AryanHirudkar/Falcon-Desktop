package com.falcon.test;

import com.falcon.database.DatabaseManager;

import com.falcon.services.SupabaseStorageService;

import java.io.IOException;

import java.nio.file.Files;

import java.nio.file.Path;

import java.sql.Connection;

import java.sql.PreparedStatement;

import java.sql.ResultSet;

import java.sql.SQLException;

import java.sql.Statement;

import java.time.LocalDateTime;

import java.time.format.DateTimeFormatter;

import java.util.Comparator;

import java.util.Map;

import java.util.concurrent.ConcurrentHashMap;

import java.util.concurrent.atomic.AtomicBoolean;

import java.util.concurrent.atomic.AtomicInteger;

import java.util.function.BooleanSupplier;

import java.util.stream.Stream;

/**

 * Throwaway SQLite database + filesystem root for isolated automated tests.

 * Production DatabaseManager behavior is unchanged until {@link DatabaseManager#useDatabase(String)} is called.

 */

public final class IsolatedTestEnv implements AutoCloseable {

    private static final DateTimeFormatter TIMESTAMP_FORMAT =

        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final Path root;

    private final Path dbFile;

    private int passed;

    private int failed;

    private IsolatedTestEnv(Path root, Path dbFile) {

        this.root = root;

        this.dbFile = dbFile;

    }

    public static IsolatedTestEnv create() throws IOException {

        Path root = Files.createTempDirectory("falcon-isolated-");

        Path dataDir = root.resolve("data");

        Files.createDirectories(dataDir);

        Path dbFile = dataDir.resolve("falcon-test.db");

        DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());

        DatabaseManager.initialize();

        return new IsolatedTestEnv(root, dbFile);

    }

    public Path root() {

        return root;

    }

    public Path dbFile() {

        return dbFile;

    }

    public Path createDirectory(String name) throws IOException {

        Path dir = root.resolve(name);

        Files.createDirectories(dir);

        return dir;

    }

    public String now() {

        return LocalDateTime.now().format(TIMESTAMP_FORMAT);

    }

    public static UnconfiguredStorage unconfiguredStorage() {

        return new UnconfiguredStorage();

    }

    public static TrackingStorage trackingStorage() {

        return new TrackingStorage();

    }

    public int createUser(String username, String email) throws SQLException {

        String now = LocalDateTime.now().format(TIMESTAMP_FORMAT);

        try (Connection conn = DatabaseManager.getConnection();

             PreparedStatement insert = conn.prepareStatement(

                 "INSERT INTO users (username, email, password, created_at) VALUES (?, ?, ?, ?)",

                 Statement.RETURN_GENERATED_KEYS)) {

            insert.setString(1, username);

            insert.setString(2, email);

            insert.setString(3, "test-password");

            insert.setString(4, now);

            insert.executeUpdate();

            try (ResultSet keys = insert.getGeneratedKeys()) {

                if (!keys.next()) {

                    throw new SQLException("Failed to create test user: " + username);

                }

                return keys.getInt(1);

            }

        }

    }

    public void assertTrue(String name, boolean condition) {

        if (condition) {

            passed++;

            System.out.println("PASS: " + name);

        } else {

            failed++;

            System.err.println("FAIL: " + name);

        }

    }

    public void waitUntil(String description, long timeoutMs, BooleanSupplier condition)

            throws InterruptedException {

        long deadline = System.currentTimeMillis() + timeoutMs;

        while (System.currentTimeMillis() < deadline) {

            if (condition.getAsBoolean()) {

                assertTrue(description, true);

                return;

            }

            Thread.sleep(100);

        }

        assertTrue(description, false);

    }

    public int passed() {

        return passed;

    }

    public int failed() {

        return failed;

    }

    public void printSummary(String suiteName) {

        System.out.println();

        System.out.println(suiteName + " totals: Passed=" + passed + " Failed=" + failed);

    }

    public boolean allPassed() {

        return failed == 0;

    }

        private static volatile String lastCleanupCategory = null;

    private static volatile int lastFailedDeletionCount = 0;

    public static class ControlledCleanupException extends RuntimeException {

        public ControlledCleanupException(String message) {

            super(message);

        }

    }

    public static String getLastCleanupCategory() {

        return lastCleanupCategory;

    }

    public static void setLastCleanupCategory(String category) {

        lastCleanupCategory = category;

    }

    public static int getLastFailedDeletionCount() {

        return lastFailedDeletionCount;

    }

    public boolean isCleanedUp() {

        return root == null || !Files.exists(root);

    }

    public static void deleteRecursivelyStrict(Path root) throws ControlledCleanupException {

        if (!deleteRecursively(root)) {

            throw new ControlledCleanupException("Cleanup failed to remove isolated directory: " + getLastCleanupCategory());

        }

    }

    @Override

    public void close() {
        DatabaseManager.resetToDefaultDatabase();
        boolean removed = false;
        try {
            removed = deleteRecursively(root);
        } catch (Throwable t) {
            lastCleanupCategory = "CLEANUP_FAILURE";
            System.err.println("  [WARN] Exception during isolated directory deletion [CATEGORY: CLEANUP_FAILURE] [TYPE: " + t.getClass().getSimpleName() + "]");
            throw t;
        }
        if (!removed) {
            lastCleanupCategory = "CLEANUP_FAILURE";
            System.err.println("  [WARN] Isolated test directory was not completely removed [CATEGORY: CLEANUP_FAILURE]");
        }
    }

    public static InMemoryStorage stubStorage() {

        return new InMemoryStorage();

    }

    /**

     * Validates that the provided path strictly conforms to an isolated temporary test directory:

     * 1. Must not be null.

     * 2. Must not be a symbolic link.

     * 3. Must normalize and resolve strictly within java.io.tmpdir.

     * 4. Directory name must begin with 'falcon-isolated-'.

     * 5. Must not overlap with the current working directory or user project files.

     */

    public static void validateIsolatedRoot(Path root) {

        if (root == null) {

            throw new IllegalArgumentException("Isolated root cannot be null");

        }

        Path normalized;

        try {

            normalized = root.toAbsolutePath().normalize();

        } catch (Exception e) {

            throw new SecurityException("Failed to normalize isolated root: " + e.getMessage());

        }

        // 1. Symlink rejection

        if (Files.isSymbolicLink(root) || Files.isSymbolicLink(normalized)) {

            throw new SecurityException("Isolated root cannot be a symbolic link: " + normalized);

        }

        // 2. Expected temporary parent check

        Path expectedTempParent;

        try {

            expectedTempParent = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();

        } catch (IOException e) {

            expectedTempParent = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();

        }

        Path realRoot;

        try {

            realRoot = normalized.toRealPath();

        } catch (IOException e) {

            realRoot = normalized;

        }

        // 3. Must be strictly located under expected temporary parent

        if (!realRoot.startsWith(expectedTempParent)) {

            throw new SecurityException("Isolated root must be inside temporary directory (" + expectedTempParent + "), got: " + realRoot);

        }

        // 4. Must match expected naming prefix

        String dirName = realRoot.getFileName().toString();

        if (!dirName.startsWith("falcon-isolated-")) {

            throw new SecurityException("Isolated root directory name must begin with 'falcon-isolated-', got: " + dirName);

        }

        // 5. Explicit protection of project working directory

        Path cwd = Path.of("").toAbsolutePath().normalize();

        if (realRoot.startsWith(cwd) || cwd.startsWith(realRoot)) {

            throw new SecurityException("Isolated root cannot overlap with working directory: " + realRoot);

        }

    }

    public static boolean deleteRecursively(Path root) {

        lastFailedDeletionCount = 0;

        if (root == null) {
            lastCleanupCategory = "CLEANUP_SUCCESS";
            return true;
        }
        try {
            validateIsolatedRoot(root);
        } catch (Throwable t) {
            lastCleanupCategory = "CLEANUP_FAILURE";
            lastFailedDeletionCount = 1;
            throw t;
        }

        Path resolved;

        try {

            resolved = root.toRealPath();

        } catch (IOException e) {

            resolved = root.toAbsolutePath().normalize();

        }

        final Path finalRealRoot = resolved;

        if (!Files.exists(finalRealRoot)) {

            lastCleanupCategory = "CLEANUP_SUCCESS";

            lastFailedDeletionCount = 0;

            return true;

        }

        AtomicInteger attemptFailures = new AtomicInteger(0);

        AtomicBoolean traversalOrSymlinkDetected = new AtomicBoolean(false);

        for (int attempt = 0; attempt < 5; attempt++) {

            if (!Files.exists(finalRealRoot)) {

                if (!traversalOrSymlinkDetected.get() && attemptFailures.get() == 0) {

                    lastCleanupCategory = "CLEANUP_SUCCESS";

                    lastFailedDeletionCount = 0;

                    return true;

                }

            }

            attemptFailures.set(0);

            try (Stream<Path> walk = Files.walk(finalRealRoot)) {

                walk.sorted(Comparator.reverseOrder()).forEach(path -> {

                    try {

                        Path realChild;

                        try {

                            realChild = path.toRealPath();

                        } catch (IOException e) {

                            realChild = path.toAbsolutePath().normalize();

                        }

                        // Path-traversal rejection: ensure child is inside finalRealRoot

                        if (!realChild.startsWith(finalRealRoot)) {

                            traversalOrSymlinkDetected.set(true);

                            attemptFailures.incrementAndGet();

                            lastCleanupCategory = "CLEANUP_FAILURE";

                            System.err.println("  [WARN] Path traversal detected outside isolated root [CATEGORY: CLEANUP_FAILURE]");

                            throw new SecurityException("Path traversal detected outside isolated root: " + realChild);

                        }

                        // Symlink rejection

                        if (Files.isSymbolicLink(path)) {

                            traversalOrSymlinkDetected.set(true);

                            attemptFailures.incrementAndGet();

                            lastCleanupCategory = "CLEANUP_FAILURE";

                            System.err.println("  [WARN] Symlink detected in isolated root [CATEGORY: CLEANUP_FAILURE]");

                            throw new SecurityException("Symlink detected in isolated root: " + path);

                        }

                        Files.deleteIfExists(path);

                    } catch (SecurityException se) {

                        throw se;

                    } catch (Throwable t) {

                        attemptFailures.incrementAndGet();

                    }

                });

            } catch (SecurityException se) {

                lastCleanupCategory = "CLEANUP_FAILURE";

                lastFailedDeletionCount = attemptFailures.get() > 0 ? attemptFailures.get() : 1;

                throw se;

            } catch (Throwable t) {

                traversalOrSymlinkDetected.set(true);

                attemptFailures.incrementAndGet();

                lastCleanupCategory = "CLEANUP_FAILURE";

                System.err.println("  [WARN] Error traversing isolated directory [CATEGORY: CLEANUP_FAILURE] [TYPE: " + t.getClass().getSimpleName() + "]");

            }

            if (!Files.exists(finalRealRoot) && !traversalOrSymlinkDetected.get() && attemptFailures.get() == 0) {

                lastCleanupCategory = "CLEANUP_SUCCESS";

                lastFailedDeletionCount = 0;

                return true;

            }

            try {

                Thread.sleep(50);

            } catch (InterruptedException e) {

                Thread.currentThread().interrupt();

                break;

            }

        }

        lastFailedDeletionCount = attemptFailures.get();

        if (Files.exists(finalRealRoot) || traversalOrSymlinkDetected.get() || lastFailedDeletionCount > 0) {

            if (Files.exists(finalRealRoot)) {

                finalRealRoot.toFile().deleteOnExit();

            }

            lastCleanupCategory = "CLEANUP_FAILURE";

            System.err.println("  [WARN] Failed to delete isolated directory [CATEGORY: CLEANUP_FAILURE] [FAILED_DELETIONS: " + lastFailedDeletionCount + "]");

            return false;

        }

        lastCleanupCategory = "CLEANUP_SUCCESS";

        lastFailedDeletionCount = 0;

        return true;

    }

    public static class UnconfiguredStorage extends SupabaseStorageService {

        @Override

        public boolean isConfigured() {

            return false;

        }

        @Override

        public boolean uploadFile(Path localFile, String remotePath) {

            return false;

        }

        @Override

        public boolean uploadFile(Path localFile, String remotePath, String accessToken) {

            return false;

        }

        @Override

        public boolean downloadFile(String remotePath, Path localDestination) throws IOException {

            return false;

        }

    }

    public static class TrackingStorage extends InMemoryStorage {

        private volatile Path lastStagingFile;

        private volatile boolean failUpload;

        private volatile String failureReason = "Upload failed in test";

        private volatile boolean failDownload = false;

        private volatile String downloadFailureReason = "Download failed in test";

        private volatile boolean simulateInconclusive = false;

        public void failNextDownloads() {
            this.failDownload = true;
        }

        public void failNextDownloads(String reason) {
            this.failDownload = true;
            this.downloadFailureReason = reason;
        }

        public void resetFailDownload() {
            this.failDownload = false;
            this.downloadFailureReason = "Download failed in test";
        }

        private volatile boolean failDelete = false;
        private volatile String deleteFailureReason = "Delete failed in test";

        public void failNextDeletions() {
            this.failDelete = true;
        }

        public void failNextDeletions(String reason) {
            this.failDelete = true;
            this.deleteFailureReason = reason;
        }

        public void simulateInconclusive(boolean val) {
            this.simulateInconclusive = val;
        }

        @Override
        public boolean uploadBackupObject(Path source, String key, String accessToken) {
            lastStagingFile = source;
            return !failUpload && super.uploadBackupObject(source, key, accessToken);
        }

        @Override
        public ObjectExistence checkObjectExistence(String remotePath, String accessToken) {
            if (simulateInconclusive) {
                return ObjectExistence.INCONCLUSIVE;
            }
            return super.checkObjectExistence(remotePath, accessToken);
        }

        @Override
        public boolean fileExists(String remotePath, String accessToken) {
            if (simulateInconclusive) {
                return false;
            }
            return super.fileExists(remotePath, accessToken);
        }

        @Override
        public boolean isFileConfirmedAbsent(String remotePath, String accessToken) {
            if (simulateInconclusive) {
                return false;
            }
            return super.isFileConfirmedAbsent(remotePath, accessToken);
        }

        public Path lastStagingFile() {

            return lastStagingFile;

        }

        public void failNextUploads() {

            failUpload = true;

        }

        public void failNextUploads(String reason) {

            this.failUpload = true;

            this.failureReason = reason;

        }

        @Override

        public String getLastErrorMessage() {

            if (failDelete) return deleteFailureReason;

            if (failDownload) return downloadFailureReason;

            if (failUpload) return failureReason;

            return super.getLastErrorMessage();

        }

        @Override

        public boolean uploadFile(Path localFile, String remotePath) {

            return uploadFile(localFile, remotePath, null);

        }

        @Override

        public boolean uploadFile(Path localFile, String remotePath, String accessToken) {

            lastStagingFile = localFile;

            if (failUpload) {

                return false;

            }

            return super.uploadFile(localFile, remotePath, accessToken);

        }

        @Override
        public boolean downloadFile(String remotePath, Path localDestination) throws IOException {
            if (failDownload) {
                return false;
            }
            return super.downloadFile(remotePath, localDestination);
        }

        @Override
        public boolean downloadFile(String remotePath, Path localDestination, String accessToken) throws IOException {
            if (failDownload) {
                return false;
            }
            return super.downloadFile(remotePath, localDestination, accessToken);
        }

        @Override
        public boolean deleteFile(String remotePath, String accessToken) {
            if (failDelete) {
                return false;
            }
            return super.deleteFile(remotePath, accessToken);
        }

    }

    public static class InMemoryStorage extends SupabaseStorageService {

        private final Map<String, byte[]> files = new ConcurrentHashMap<>();

        @Override
        public boolean uploadBackupObject(Path source, String key, String accessToken) {
            try {
                return files.putIfAbsent(key, Files.readAllBytes(source)) == null;
            } catch (IOException e) {
                return false;
            }
        }

        @Override
        public StorageDownloadResult downloadFileDirectAuthenticated(String key, Path target, String accessToken)
                throws IOException {
            if (!downloadFile(key, target, accessToken)) {
                return new StorageDownloadResult(404, null, 0, false, "Fixture object missing");
            }
            long size = Files.size(target);
            return new StorageDownloadResult(200, size, size, true, null);
        }

        @Override

        public boolean isConfigured() {

            return true;

        }

        @Override

        public boolean uploadFile(Path localFile, String remotePath) {

            return uploadFile(localFile, remotePath, null);

        }

        @Override

        public boolean uploadFile(Path localFile, String remotePath, String accessToken) {

            try {

                files.put(remotePath, Files.readAllBytes(localFile));

                return true;

            } catch (IOException e) {

                return false;

            }

        }

        @Override

        public boolean downloadFile(String remotePath, Path localDestination) throws IOException {

            byte[] data = files.get(remotePath);

            if (data == null) {

                return false;

            }

            try {

                Files.createDirectories(localDestination.toAbsolutePath().getParent());

                Files.write(localDestination, data);

                return true;

            } catch (IOException e) {

                return false;

            }

        }

        @Override
        public boolean downloadFile(String remotePath, Path localDestination, String accessToken) throws IOException {
            return downloadFile(remotePath, localDestination);
        }


        @Override
        public boolean deleteFile(String remotePath, String accessToken) {
            return files.remove(remotePath) != null;
        }

        @Override
        public ObjectExistence checkObjectExistence(String remotePath, String accessToken) {
            return files.containsKey(remotePath) ? ObjectExistence.EXISTS : ObjectExistence.ABSENT;
        }

        @Override
        public boolean fileExists(String remotePath, String accessToken) {
            return files.containsKey(remotePath);
        }

        @Override
        public boolean isFileConfirmedAbsent(String remotePath, String accessToken) {
            return !files.containsKey(remotePath);
        }
    }
}
