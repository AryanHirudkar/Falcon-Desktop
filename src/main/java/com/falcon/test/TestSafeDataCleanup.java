package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Folder;
import com.falcon.models.User;
import com.falcon.services.*;
import com.falcon.services.SafeDataCleanupService.DryRunReport;
import com.falcon.services.SafeDataCleanupService.CleanupResult;
import com.falcon.services.net.GuardedTransport;
import com.falcon.services.net.SandboxGuardViolation;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Comprehensive offline regression test suite for SafeDataCleanupService.
 * 
 * Verifies:
 * 1. Mandatory Account Preservation (users table rows, passwords, UUIDs, tokens 100% preserved).
 * 2. Deletion Dependency Order & Foreign Key Integrity (zero constraint violations).
 * 3. Atomic Transaction Rollback on Failure / Interruption (zero partial deletions).
 * 4. Safety Abort on Ambiguous Cloud Storage Ownership.
 * 5. Isolation Between Users (scoping cleanup to User A leaves User B untouched).
 * 6. Background Watcher Suspension & Debounce Cancellation.
 * 7. Cloud Storage Retry & Confirmed Absence.
 * 8. End-to-End Post-Cleanup Application Functionality (Auth, Folder, Debounce, Backup, Share).
 */
public class TestSafeDataCleanup {

    private static int totalPassed = 0;
    private static int totalFailed = 0;

    private static void pass(String msg) {
        System.out.println("  [PASS] " + msg);
        totalPassed++;
    }

    private static void fail(String msg) {
        System.err.println("  [FAIL] " + msg);
        totalFailed++;
    }

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("OFFLINE TEST SUITE: TestSafeDataCleanup");
        System.out.println("================================================================================");

        try {
            testPart1_AccountPreservation();
            testPart2_DeletionDependencyOrderAndForeignKeys();
            testPart3_TransactionRollbackOnFailure();
            testPart4_SafetyAbortOnAmbiguousOwnership();
            testPart5_UserIsolation();
            testPart6_WatcherSuspensionAndDebounceCancellation();
            testPart7_CloudStorageRetryAndConfirmedAbsence();
            testPart8_PostCleanupApplicationFunctionality();
            testPart9_InterruptedOperationsAndStateTransitions();
            testPart10_CorruptedLedgerEntriesAndTruncationRecovery();
            testPart11_DuplicateRecords();
            testPart12_ExcludedHistoricalAndMockPaths();
            testPart13_Exact13AccountInvariantAndBackupVerification();
        } catch (Throwable t) {
            System.err.println("FATAL TEST HARNESS ERROR: " + t.getMessage());
            t.printStackTrace();
            totalFailed++;
        }

        System.out.println("================================================================================");
        System.out.println("TestSafeDataCleanup Summary: Passed=" + totalPassed + ", Failed=" + totalFailed);
        System.out.println("================================================================================");

        if (totalFailed > 0) {
            System.exit(1);
        }
    }

    // =========================================================================
    // Part 1: Mandatory Account Preservation Invariant
    // =========================================================================
    private static void testPart1_AccountPreservation() throws Exception {
        System.out.println("\n--- Part 1: Strict Account Preservation Invariant ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            SafeDataCleanupService cleanupService = new SafeDataCleanupService();

            // Populate multiple user accounts with diverse states
            int u1, u2, u3;
            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {

                st.execute("INSERT INTO users (username, email, password, created_at, is_premium, supabase_user_id, cloud_synced) " +
                        "VALUES ('user1', 'fixture-a8cc79d8407a@example.invalid', 'hash_pass1', '2026-01-01', 1, 'uuid-user-1', 1)");
                st.execute("INSERT INTO users (username, email, password, created_at, is_premium, supabase_user_id, cloud_synced) " +
                        "VALUES ('user2', 'fixture-706150f3ef81@example.invalid', 'hash_pass2', '2026-01-02', 0, 'uuid-user-2', 0)");
                st.execute("INSERT INTO users (username, email, password, created_at, is_premium, supabase_user_id, cloud_synced) " +
                        "VALUES ('user3', 'fixture-83b15800f38e@example.invalid', null, '2026-01-03', 0, null, 0)");

                // Add folders and backups for users
                st.execute("INSERT INTO folders (user_id, folder_name, folder_path, created_at) VALUES (1, 'F1', 'C:/f1', '2026-01-01')");
                st.execute("INSERT INTO folders (user_id, folder_name, folder_path, created_at) VALUES (2, 'F2', 'C:/f2', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, created_at) " +
                        "VALUES (1, 1, 'file.txt', 'C:/f1/file.txt', 'MODIFIED', 1, '2026-01-01')");
            }

            // Run full cleanup
            try (Connection conn = DatabaseManager.getConnection()) {
                CleanupResult result = cleanupService.executeCleanup(conn, env.dbFile(), null, null, null, null);

                if (result.isSuccess()) {
                    pass("Cleanup succeeded");
                } else {
                    fail("Cleanup failed: " + result.getErrorMessage());
                }

                if (result.getPreservedAccountsCount() == 3) {
                    pass("Reported 3 preserved accounts");
                } else {
                    fail("Expected 3 preserved accounts, got: " + result.getPreservedAccountsCount());
                }

                // Verify users table untouched
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT id, username, email, password, supabase_user_id, cloud_synced, is_premium FROM users ORDER BY id ASC")) {

                    if (rs.next()) {
                        boolean ok1 = "user1".equals(rs.getString("username"))
                                && "fixture-a8cc79d8407a@example.invalid".equals(rs.getString("email"))
                                && "hash_pass1".equals(rs.getString("password"))
                                && "uuid-user-1".equals(rs.getString("supabase_user_id"))
                                && rs.getInt("is_premium") == 1
                                && rs.getInt("cloud_synced") == 1;
                        if (ok1) pass("User 1 credentials, cloud UID, and flags perfectly preserved");
                        else fail("User 1 corrupted after cleanup");
                    } else fail("User 1 missing");

                    if (rs.next()) {
                        boolean ok2 = "user2".equals(rs.getString("username"))
                                && "hash_pass2".equals(rs.getString("password"))
                                && "uuid-user-2".equals(rs.getString("supabase_user_id"));
                        if (ok2) pass("User 2 credentials and cloud UID preserved");
                        else fail("User 2 corrupted");
                    } else fail("User 2 missing");

                    if (rs.next()) {
                        boolean ok3 = "user3".equals(rs.getString("username")) && rs.getString("password") == null;
                        if (ok3) pass("User 3 preserved without password regression");
                        else fail("User 3 corrupted");
                    } else fail("User 3 missing");

                    if (!rs.next()) {
                        pass("Exact expected user count in table (no rogue or deleted accounts)");
                    } else fail("Unexpected extra user rows");
                }

                // Verify application tables were emptied
                try (Statement st = conn.createStatement()) {
                    ResultSet r1 = st.executeQuery("SELECT COUNT(*) FROM folders");
                    if (r1.next() && r1.getInt(1) == 0) pass("Folders table successfully cleared");
                    else fail("Folders table not cleared");

                    ResultSet r2 = st.executeQuery("SELECT COUNT(*) FROM backups");
                    if (r2.next() && r2.getInt(1) == 0) pass("Backups table successfully cleared");
                    else fail("Backups table not cleared");
                }
            }
        }
    }

    // =========================================================================
    // Part 2: Deletion Dependency Order & Foreign Key Integrity
    // =========================================================================
    private static void testPart2_DeletionDependencyOrderAndForeignKeys() throws Exception {
        System.out.println("\n--- Part 2: Deletion Dependency Order & Foreign Key Integrity ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            SafeDataCleanupService cleanupService = new SafeDataCleanupService();

            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {

                st.execute("PRAGMA foreign_keys = ON;");

                // Populate full relational hierarchy
                st.execute("INSERT INTO users (username, email, created_at) VALUES ('fk_user', 'fixture-c7edc5282ee0@example.invalid', '2026-01-01')");
                st.execute("INSERT INTO folders (user_id, folder_name, folder_path, created_at) VALUES (1, 'FolderA', 'C:/a', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, created_at) " +
                        "VALUES (1, 1, 'fileA.txt', 'C:/a/fileA.txt', 'CREATED', 1, '2026-01-01')");
                st.execute("INSERT INTO snapshots (user_id, folder_id, name, created_at) VALUES (1, 1, 'Snap1', '2026-01-01')");
                st.execute("INSERT INTO snapshot_files (snapshot_id, backup_id) VALUES (1, 1)");
                st.execute("INSERT INTO shares (user_id, backup_id, share_token, created_at, status) VALUES (1, 1, 'token-123', '2026-01-01', 'ACTIVE')");
                st.execute("INSERT INTO share_requests (sender_id, recipient_id, backup_id, status, created_at) VALUES (1, 1, 1, 'PENDING', '2026-01-01')");
                st.execute("INSERT INTO downloads (user_id, filename, source_path, version, owner_username, local_path, downloaded_at) " +
                        "VALUES (1, 'fileA.txt', 'C:/a/fileA.txt', 1, 'fk_user', 'C:/dl/fileA.txt', '2026-01-01')");
                st.execute("INSERT INTO notifications (user_id, title, message, type, created_at) VALUES (1, 'Title', 'Msg', 'INFO', '2026-01-01')");
                st.execute("INSERT INTO activity_log (user_id, activity_type, title, created_at) VALUES (1, 'BACKUP', 'ActTitle', '2026-01-01')");
            }

            // Execute cleanup with foreign keys active
            try (Connection conn = DatabaseManager.getConnection()) {
                CleanupResult result = cleanupService.executeCleanup(conn, env.dbFile(), null, null, null, null);

                if (result.isSuccess()) {
                    pass("Cleanup succeeded without foreign key violations");
                } else {
                    fail("Cleanup threw foreign key violation: " + result.getErrorMessage());
                }

                // Verify PRAGMA foreign_key_check is completely clean
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("PRAGMA foreign_key_check;")) {
                    if (!rs.next()) {
                        pass("PRAGMA foreign_key_check verified 0 foreign key violations");
                    } else {
                        fail("Foreign key violation detected: " + rs.getString(1));
                    }
                }

                // Verify users table preserved
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM users;")) {
                    if (rs.next() && rs.getInt(1) == 1) {
                        pass("Users table still has 1 row (account preserved)");
                    } else fail("Users table row missing");
                }
            }
        }
    }

    // =========================================================================
    // Part 3: Transaction Rollback on Failure
    // =========================================================================
    private static void testPart3_TransactionRollbackOnFailure() throws Exception {
        System.out.println("\n--- Part 3: Atomic Transaction Rollback on Failure ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            SafeDataCleanupService cleanupService = new SafeDataCleanupService();

            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {

                st.execute("INSERT INTO users (username, email, created_at) VALUES ('rb_user', 'fixture-d3c34888a567@example.invalid', '2026-01-01')");
                st.execute("INSERT INTO folders (user_id, folder_name, folder_path, created_at) VALUES (1, 'FolderRB', 'C:/rb', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, created_at) " +
                        "VALUES (1, 1, 'rb.txt', 'C:/rb/rb.txt', 'MODIFIED', 1, '2026-01-01')");

                // Create a trigger that prevents deleting from folders to simulate a failure midway
                st.execute("CREATE TRIGGER abort_folder_del BEFORE DELETE ON folders BEGIN SELECT RAISE(ABORT, 'Simulated folder deletion error'); END;");
            }

            try (Connection conn = DatabaseManager.getConnection()) {
                CleanupResult result = cleanupService.executeCleanup(conn, env.dbFile(), null, null, null, null);

                if (!result.isSuccess()) {
                    pass("Cleanup cleanly reported failure on trigger abort");
                } else {
                    fail("Cleanup should have failed due to trigger");
                }

                // Verify that backups and folders were NOT partially deleted (rollback succeeded)
                try (Statement st = conn.createStatement()) {
                    ResultSet r1 = st.executeQuery("SELECT COUNT(*) FROM folders");
                    if (r1.next() && r1.getInt(1) == 1) {
                        pass("Folders rolled back to 1 row");
                    } else fail("Folders not rolled back");

                    ResultSet r2 = st.executeQuery("SELECT COUNT(*) FROM backups");
                    if (r2.next() && r2.getInt(1) == 1) {
                        pass("Backups rolled back to 1 row (no partial deletion)");
                    } else fail("Backups not rolled back");

                    ResultSet r3 = st.executeQuery("SELECT COUNT(*) FROM users");
                    if (r3.next() && r3.getInt(1) == 1) {
                        pass("Users table still has 1 row");
                    } else fail("Users table corrupted");
                }
            }
        }
    }

    // =========================================================================
    // Part 4: Safety Abort on Ambiguous Cloud Storage Ownership
    // =========================================================================
    private static void testPart4_SafetyAbortOnAmbiguousOwnership() throws Exception {
        System.out.println("\n--- Part 4: Safety Abort on Ambiguous Cloud Ownership ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            SafeDataCleanupService cleanupService = new SafeDataCleanupService();

            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {

                st.execute("INSERT INTO users (id, username, email, created_at, supabase_user_id) " +
                        "VALUES (1, 'owner_user', 'fixture-b1bed4772e26@example.invalid', '2026-01-01', 'legit-uuid-1111')");
                st.execute("INSERT INTO folders (id, user_id, folder_name, folder_path, created_at) " +
                        "VALUES (1, 1, 'f', 'C:/f', '2026-01-01')");

                // Legit backup matching user's UUID
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (1, 1, 'file1.txt', 'C:/f/file1.txt', 'MODIFIED', 1, 'legit-uuid-1111/1/file1.txt/version_1', '2026-01-01')");

                // Ambiguous backup pointing to an UNKNOWN / UNRELATED UUID!
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (1, 1, 'file2.txt', 'C:/f/file2.txt', 'MODIFIED', 1, 'stranger-uuid-9999/1/file2.txt/version_1', '2026-01-01')");
            }

            try (Connection conn = DatabaseManager.getConnection()) {
                DryRunReport report = cleanupService.generateDryRun(conn, null);

                if (!report.isSafeToProceed()) {
                    pass("Dry-run correctly flagged unsafe due to ambiguous cloud object");
                } else {
                    fail("Dry-run should have rejected stranger UUID");
                }

                if (report.getAmbiguousCloudObjects().size() == 1
                        && report.getAmbiguousCloudObjects().get(0).contains("stranger-uuid-9999")) {
                    pass("Ambiguous object identified: stranger-uuid-9999/1/file2.txt/version_1");
                } else {
                    fail("Did not isolate ambiguous cloud object correctly");
                }

                // Ensure execution aborts
                CleanupResult result = cleanupService.executeCleanup(conn, env.dbFile(), null, null, null, null);
                if (!result.isSuccess() && result.getErrorMessage().contains("ambiguous")) {
                    pass("executeCleanup safely aborted without executing destructive changes");
                } else {
                    fail("executeCleanup should have aborted");
                }
            }
        }
    }

    // =========================================================================
    // Part 5: User Isolation (Scoped Cleanup)
    // =========================================================================
    private static void testPart5_UserIsolation() throws Exception {
        System.out.println("\n--- Part 5: User Isolation (Scoped Cleanup) ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            SafeDataCleanupService cleanupService = new SafeDataCleanupService();

            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {

                st.execute("INSERT INTO users (id, username, email, created_at) VALUES (1, 'Alice', 'fixture-c1351061c118@example.invalid', '2026-01-01')");
                st.execute("INSERT INTO users (id, username, email, created_at) VALUES (2, 'Bob', 'fixture-b6ee9fe74f09@example.invalid', '2026-01-01')");

                // Alice's data
                st.execute("INSERT INTO folders (id, user_id, folder_name, folder_path, created_at) VALUES (1, 1, 'AliceF', 'C:/alice', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, created_at) " +
                        "VALUES (1, 1, 'alice.txt', 'C:/alice/a.txt', 'MODIFIED', 1, '2026-01-01')");

                // Bob's data
                st.execute("INSERT INTO folders (id, user_id, folder_name, folder_path, created_at) VALUES (2, 2, 'BobF', 'C:/bob', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, created_at) " +
                        "VALUES (2, 2, 'bob.txt', 'C:/bob/b.txt', 'MODIFIED', 1, '2026-01-01')");
            }

            try (Connection conn = DatabaseManager.getConnection()) {
                // Scope cleanup strictly to Alice (user_id = 1)
                CleanupResult result = cleanupService.executeCleanup(conn, env.dbFile(), null, null, 1, null);

                if (result.isSuccess()) {
                    pass("Scoped cleanup for Alice succeeded");
                } else {
                    fail("Scoped cleanup failed: " + result.getErrorMessage());
                }

                // Verify Alice's folders deleted, Bob's folders preserved
                try (Statement st = conn.createStatement()) {
                    ResultSet rFolders = st.executeQuery("SELECT user_id, folder_name FROM folders");
                    if (rFolders.next() && rFolders.getInt("user_id") == 2 && "BobF".equals(rFolders.getString("folder_name"))) {
                        if (!rFolders.next()) {
                            pass("Bob's folder 100% preserved, Alice's folder deleted");
                        } else fail("Extra folder records found");
                    } else fail("Bob's folder missing or Alice's folder remains");

                    ResultSet rBackups = st.executeQuery("SELECT user_id, file_name FROM backups");
                    if (rBackups.next() && rBackups.getInt("user_id") == 2 && "bob.txt".equals(rBackups.getString("file_name"))) {
                        if (!rBackups.next()) {
                            pass("Bob's backup 100% preserved, Alice's backup deleted");
                        } else fail("Extra backup records found");
                    } else fail("Bob's backup missing or Alice's backup remains");

                    ResultSet rUsers = st.executeQuery("SELECT COUNT(*) FROM users");
                    if (rUsers.next() && rUsers.getInt(1) == 2) {
                        pass("Both Alice and Bob user accounts remain 100% preserved");
                    } else fail("User accounts altered");
                }
            }
        }
    }

    // =========================================================================
    // Part 6: Watcher Suspension & Debounce Cancellation
    // =========================================================================
    private static void testPart6_WatcherSuspensionAndDebounceCancellation() throws Exception {
        System.out.println("\n--- Part 6: Watcher Suspension & Debounce Cancellation ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            SafeDataCleanupService cleanupService = new SafeDataCleanupService();

            Path monDir = env.createDirectory("monitored_cleanup_dir");
            Path testFile = monDir.resolve("test_debounce.txt");
            Files.writeString(testFile, "initial content");

            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {
                st.execute("INSERT INTO users (id, username, email, created_at) VALUES (1, 'wuser', 'fixture-b49f4eded63d@example.invalid', '2026-01-01')");
                st.execute("INSERT INTO folders (id, user_id, folder_name, folder_path, created_at) VALUES (1, 1, 'mon', '" + monDir.toString().replace("\\", "\\\\") + "', '2026-01-01')");
            }

            Folder folder = new Folder(1, "mon", monDir.toString(), env.now());
            BackupService backupService = new BackupService(IsolatedTestEnv.unconfiguredStorage());
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 2000L); // 2 second delay
            monitorService.startMonitoring(folder);

            // Trigger modify event to place a task into pendingDebounces
            Files.writeString(testFile, "modified content 1");
            // Wait briefly for native watcher to receive file modification
            Thread.sleep(300);

            if (monitorService.hasPendingDebounce(testFile)) {
                pass("Debounce timer actively pending before cleanup");
            } else {
                fail("Expected pending debounce timer");
            }

            try (Connection conn = DatabaseManager.getConnection()) {
                CleanupResult result = cleanupService.executeCleanup(conn, env.dbFile(), null, monitorService, null, null);

                if (result.isSuccess()) {
                    pass("Cleanup executed successfully while watcher was active");
                } else {
                    fail("Cleanup failed: " + result.getErrorMessage());
                }

                if (!monitorService.hasPendingDebounce(testFile)) {
                    pass("Watcher stopAll successfully cancelled pending debounce timer");
                } else {
                    fail("Pending debounce timer was NOT cancelled");
                }

                // Sleep to ensure no late version is resurrected
                Thread.sleep(400);

                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM backups")) {
                    if (rs.next() && rs.getInt(1) == 0) {
                        pass("Zero backups resurrected post-cleanup");
                    } else fail("Unexpected backups created after cleanup");
                }
            } finally {
                monitorService.stopAll();
            }
        }
    }

    // =========================================================================
    // Part 7: Cloud Storage Retry & Confirmed Absence
    // =========================================================================
    private static void testPart7_CloudStorageRetryAndConfirmedAbsence() throws Exception {
        System.out.println("\n--- Part 7: Cloud Storage Retry & Confirmed Absence ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            AtomicInteger callCount = new AtomicInteger(0);

            // Mock transport that fails on attempt 1 with HTTP 500, then succeeds on attempt 2
            GuardedTransport.TransportDelegate mockDelegate = new GuardedTransport.TransportDelegate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
                    int c = callCount.incrementAndGet();
                    URI uri = request.uri();
                    String method = request.method();

                    if (method.equals("DELETE")) {
                        if (c == 1) {
                            return (HttpResponse<T>) new MockHttpResponse(500, "{\"error\":\"temporary_server_error\"}");
                        } else {
                            return (HttpResponse<T>) new MockHttpResponse(200, "[{\"name\":\"version_1\"}]");
                        }
                    } else if (method.equals("GET")) {
                        // Existence check returns 404 (absent)
                        return (HttpResponse<T>) new MockHttpResponse(404, "{\"error\":\"not_found\"}");
                    }
                    return (HttpResponse<T>) new MockHttpResponse(200, "{}");
                }
            };

            GuardedTransport transport = new GuardedTransport(mockDelegate);
            SupabaseStorageService storageService = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "anon-key-123", "falcon-backups", transport);
            SafeDataCleanupService cleanupService = new SafeDataCleanupService(transport);

            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {
                st.execute("INSERT INTO users (id, username, email, created_at, supabase_user_id) VALUES (1, 'clouduser', 'fixture-8c53d70555ed@example.invalid', '2026-01-01', 'uid-123')");
                st.execute("INSERT INTO folders (id, user_id, folder_name, folder_path, created_at) VALUES (1, 1, 'cf', 'C:/cf', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (1, 1, 'file.txt', 'C:/cf/file.txt', 'MODIFIED', 1, 'uid-123/1/file.txt/version_1', '2026-01-01')");
            }

            try (Connection conn = DatabaseManager.getConnection()) {
                CleanupResult result = cleanupService.executeCleanup(conn, env.dbFile(), storageService, null, null, "test-token");

                if (result.isSuccess()) {
                    pass("Cleanup succeeded with cloud deletion retry");
                } else {
                    fail("Cleanup failed: " + result.getErrorMessage());
                }

                if (result.getTotalCloudObjectsDeleted() == 1) {
                    pass("Exactly 1 cloud object reported deleted");
                } else {
                    fail("Expected 1 cloud object deleted, got: " + result.getTotalCloudObjectsDeleted());
                }

                if (callCount.get() >= 2) {
                    pass("Retry mechanism made " + callCount.get() + " network calls before confirming deletion");
                } else {
                    fail("Expected retry, but only " + callCount.get() + " calls were made");
                }
            }
        }
    }

    // =========================================================================
    // Part 8: Post-Cleanup Application Functionality Verification
    // =========================================================================
    private static void testPart8_PostCleanupApplicationFunctionality() throws Exception {
        System.out.println("\n--- Part 8: Post-Cleanup Application Functionality ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            SafeDataCleanupService cleanupService = new SafeDataCleanupService();

            int userId;
            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {
                st.execute("INSERT INTO users (username, email, password, created_at) VALUES ('active_user', 'fixture-10144de14a63@example.invalid', 'active_pass', '2026-01-01')");
                try (ResultSet rs = st.executeQuery("SELECT id FROM users WHERE username='active_user'")) {
                    rs.next();
                    userId = rs.getInt(1);
                }
            }

            // 1. Run cleanup
            try (Connection conn = DatabaseManager.getConnection()) {
                CleanupResult result = cleanupService.executeCleanup(conn, env.dbFile(), null, null, null, null);
                if (result.isSuccess()) pass("Database cleanup completed cleanly");
                else fail("Cleanup failed: " + result.getErrorMessage());
            }

            // 2. Authentication still works
            UserService userService = new UserService();
            User authenticated = userService.authenticateUser("active_user", "active_pass");
            if (authenticated != null && authenticated.getId() == userId) {
                pass("Post-cleanup authentication succeeded for preserved user");
            } else {
                fail("Post-cleanup authentication failed");
            }

            userService.updateSupabaseUserId(userId, "post-cleanup-uuid-7777");

            // 3. Folder creation works
            FolderService folderService = new FolderService();
            Path newFolderPath = env.createDirectory("post_cleanup_work");
            Folder newFolder = new Folder(userId, "Work", newFolderPath.toString(), env.now());
            boolean folderAdded = folderService.addFolder(newFolder);
            java.util.List<Folder> folders = folderService.getFoldersForUser(userId);
            Folder activeFolder = (!folders.isEmpty()) ? folders.get(folders.size() - 1) : null;
            if (folderAdded && activeFolder != null && activeFolder.getId() > 0) {
                pass("Post-cleanup folder creation succeeded (Folder ID=" + activeFolder.getId() + ")");
            } else {
                fail("Post-cleanup folder creation failed");
            }

            // 4. Debounced version creation works
            Path doc = newFolderPath.resolve("post_cleanup_doc.txt");
            Files.writeString(doc, "v1 content");

            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 300L); // 300ms
            monitorService.startMonitoring(activeFolder);
            Thread.sleep(200);

            // Initial backup
            backupService.createBackup(activeFolder, doc, "CREATED");

            // Debounced update
            Files.writeString(doc, "v2 content");
            Thread.sleep(600); // wait for native watcher & debounce delay

            int createdBackupId = -1;
            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT id, version FROM backups WHERE folder_id = " + activeFolder.getId())) {
                int versions = 0;
                while (rs.next()) {
                    versions++;
                    createdBackupId = rs.getInt(1);
                }
                if (versions >= 1) {
                    pass("Post-cleanup debounced version creation succeeded (" + versions + " versions created)");
                } else {
                    fail("Expected >= 1 versions after debounce, got: " + versions);
                }
            } finally {
                monitorService.stopAll();
            }

            // 5. Sharing works
            ShareService shareService = new ShareService();
            var share = shareService.createShare(userId, createdBackupId, "PUBLIC", null);
            if (share != null && share.getShareToken() != null) {
                pass("Post-cleanup share creation succeeded (Token=" + share.getShareToken() + ")");
            } else {
                fail("Post-cleanup share creation failed: " + shareService.getLastFailureReason());
            }
        }
    }

    // =========================================================================
    // Part 9: Interrupted Operations & Validated Ledger State Transitions
    // =========================================================================
    private static void testPart9_InterruptedOperationsAndStateTransitions() throws Exception {
        System.out.println("\n--- Part 9: Interrupted Operations & State Transitions ---");

        // 1. Validated state transitions
        if (CleanupAuditLedger.isValidTransition(null, CleanupAuditLedger.EntryStatus.PENDING)) {
            pass("Transition null -> PENDING allowed");
        } else fail("Transition null -> PENDING rejected");

        if (CleanupAuditLedger.isValidTransition(CleanupAuditLedger.EntryStatus.PENDING, CleanupAuditLedger.EntryStatus.CONFIRMED_DELETED)) {
            pass("Transition PENDING -> CONFIRMED_DELETED allowed");
        } else fail("Transition PENDING -> CONFIRMED_DELETED rejected");

        if (CleanupAuditLedger.isValidTransition(CleanupAuditLedger.EntryStatus.PENDING, CleanupAuditLedger.EntryStatus.FAILED)) {
            pass("Transition PENDING -> FAILED allowed");
        } else fail("Transition PENDING -> FAILED rejected");

        if (CleanupAuditLedger.isValidTransition(CleanupAuditLedger.EntryStatus.FAILED, CleanupAuditLedger.EntryStatus.PENDING)) {
            pass("Transition FAILED -> PENDING (retry) allowed");
        } else fail("Transition FAILED -> PENDING rejected");

        if (!CleanupAuditLedger.isValidTransition(CleanupAuditLedger.EntryStatus.PENDING, CleanupAuditLedger.EntryStatus.PENDING)) {
            pass("Transition PENDING -> PENDING strictly rejected");
        } else fail("Transition PENDING -> PENDING should be rejected");

        if (!CleanupAuditLedger.isValidTransition(CleanupAuditLedger.EntryStatus.FAILED, CleanupAuditLedger.EntryStatus.CONFIRMED_DELETED)) {
            pass("Illegal jump FAILED -> CONFIRMED_DELETED strictly rejected");
        } else fail("Illegal jump FAILED -> CONFIRMED_DELETED should be rejected");

        // 2. Interrupted operation reconciliation
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path ledgerFile = env.root().resolve("interrupted_ledger.jsonl");
            CleanupAuditLedger ledger = new CleanupAuditLedger(ledgerFile);
            ledger.recordPending("user-uuid/file_already_deleted.txt", "In-flight before crash");
            ledger.recordPending("user-uuid/file_still_exists.txt", "In-flight before crash");

            AtomicInteger deleteCalls = new AtomicInteger(0);
            AtomicInteger probeCalls = new AtomicInteger(0);

            GuardedTransport.TransportDelegate delegate = new GuardedTransport.TransportDelegate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
                    String uri = request.uri().toString();
                    String method = request.method();

                    if ("GET".equals(method)) {
                        probeCalls.incrementAndGet();
                        if (uri.contains("file_already_deleted.txt")) {
                            return (HttpResponse<T>) new MockHttpResponse(404, "{\"error\":\"not_found\"}");
                        } else {
                            return (HttpResponse<T>) new MockHttpResponse(200, "[{\"name\":\"version_1\"}]");
                        }
                    } else if ("DELETE".equals(method)) {
                        deleteCalls.incrementAndGet();
                        return (HttpResponse<T>) new MockHttpResponse(200, "[{\"name\":\"file_still_exists.txt\"}]");
                    }
                    return (HttpResponse<T>) new MockHttpResponse(200, "{}");
                }
            };

            GuardedTransport transport = new GuardedTransport(delegate);
            SupabaseStorageService storageService = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "key", "falcon-backups", transport);

            SafeDataCleanupService cleanupService = new SafeDataCleanupService(transport);

            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {
                st.execute("INSERT INTO users (id, username, email, created_at, supabase_user_id) VALUES (1, 'u', 'fixture-0afd892a4858@example.invalid', '2026-01-01', 'user-uuid')");
                st.execute("INSERT INTO folders (id, user_id, folder_name, folder_path, created_at) VALUES (1, 1, 'f', 'C:/f', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (1, 1, 'file1.txt', 'C:/f/file1.txt', 'MODIFIED', 1, 'user-uuid/file_already_deleted.txt', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (1, 1, 'file2.txt', 'C:/f/file2.txt', 'MODIFIED', 1, 'user-uuid/file_still_exists.txt', '2026-01-01')");
            }

            // Copy ledger to db parent folder so cleanup finds it
            Files.copy(ledgerFile, env.dbFile().getParent().resolve("cleanup_audit_ledger.jsonl"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);

            try (Connection conn = DatabaseManager.getConnection()) {
                CleanupResult res = cleanupService.executeCleanup(conn, env.dbFile(), storageService, null, null, "tok");

                if (res.isSuccess()) {
                    pass("Interrupted cleanup recovered successfully");
                } else {
                    fail("Interrupted cleanup failed: " + res.getErrorMessage());
                }

                // Exactly 1 DELETE request should have been dispatched (for file_still_exists.txt)
                // file_already_deleted.txt was reconciled absent without redundant DELETE
                if (deleteCalls.get() == 1) {
                    pass("Exactly 1 DELETE dispatched; absent object reconciled without redundant DELETE");
                } else {
                    fail("Expected 1 DELETE call, got: " + deleteCalls.get());
                }

                if (res.getTotalCloudObjectsDeleted() == 2) {
                    pass("Both objects counted as deleted/absent");
                } else {
                    fail("Expected 2 cloud objects deleted, got: " + res.getTotalCloudObjectsDeleted());
                }
            }
        }
    }

    // =========================================================================
    // Part 10: Corrupted Ledger Entries & Power-Loss Truncation Recovery
    // =========================================================================
    private static void testPart10_CorruptedLedgerEntriesAndTruncationRecovery() throws Exception {
        System.out.println("\n--- Part 10: Corrupted Ledger Entries & Truncation Recovery ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path ledgerFile = env.root().resolve("corrupted_ledger.jsonl");

            // 1. Test mid-file corruption skip
            List<String> lines = List.of(
                    "{\"timestamp\":\"2026-10-23T22:00:00\",\"target\":\"file1\",\"status\":\"CONFIRMED_DELETED\",\"httpStatus\":200,\"note\":\"valid\"}",
                    "THIS IS MALFORMED CORRUPTED GARBAGE LINE !@#$%^&*()",
                    "{\"timestamp\":\"2026-10-23T22:00:02\",\"target\":\"file2\",\"status\":\"CONFIRMED_DELETED\",\"httpStatus\":200,\"note\":\"valid2\"}"
            );
            Files.write(ledgerFile, lines);

            CleanupAuditLedger ledger = new CleanupAuditLedger(ledgerFile);
            var state = ledger.loadDurableState();

            if (state.size() == 2 && state.containsKey("file1") && state.containsKey("file2")) {
                pass("Mid-file corrupt line skipped; valid entries loaded cleanly");
            } else {
                fail("Failed to recover from mid-file corruption. Loaded size: " + state.size());
            }

            // 2. Test power-loss truncated trailing line
            List<String> truncatedLines = List.of(
                    "{\"timestamp\":\"2026-10-23T22:00:00\",\"target\":\"file1\",\"status\":\"CONFIRMED_DELETED\",\"httpStatus\":200,\"note\":\"ok\"}",
                    "{\"timestamp\":\"2026-10-23T22:00:05\",\"target\":\"file_truncated\",\"status\":\"PENDING\",\"httpStatus\":0,\"note\":\"pow" // cut off mid-write
            );
            Files.write(ledgerFile, truncatedLines);

            state = ledger.loadDurableState();
            if (state.size() == 1 && state.containsKey("file1")) {
                pass("Trailing truncated line from abrupt power loss safely discarded; state retained");
            } else {
                fail("Failed to recover from truncated trailing line. Loaded size: " + state.size());
            }

            // 3. JSON special character serialization & round-trip
            String complexPath = "user/folder/file with \"quotes\" & \\backslashes\\ and \n newlines.txt";
            String note = "Special note: \t tab and \"escaped quotes\" and \\\\ double backslash";
            String json = CleanupAuditLedger.serializeEntry("2026-10-23T22:00:00", complexPath, CleanupAuditLedger.EntryStatus.CONFIRMED_DELETED, 200, note);
            CleanupAuditLedger.LedgerEntry parsed = CleanupAuditLedger.parseEntry(json);

            if (parsed != null && complexPath.equals(parsed.getTarget()) && note.equals(parsed.getNote())) {
                pass("JSON serialization safely escaped and round-tripped special characters");
            } else {
                fail("JSON serialization corrupted special characters");
            }
        }
    }

    // =========================================================================
    // Part 11: Duplicate Records
    // =========================================================================
    private static void testPart11_DuplicateRecords() throws Exception {
        System.out.println("\n--- Part 11: Duplicate Records Handling ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path ledgerFile = env.root().resolve("duplicate_ledger.jsonl");

            // Sequence of states for the same target over time
            CleanupAuditLedger ledger = new CleanupAuditLedger(ledgerFile);
            ledger.recordPending("target/file.txt", "first attempt");
            ledger.recordFailed("target/file.txt", 500, "server error");
            ledger.recordPending("target/file.txt", "second attempt");
            ledger.recordConfirmedDeleted("target/file.txt", 200, "succeeded");

            // Reload durable state
            CleanupAuditLedger reloadLedger = new CleanupAuditLedger(ledgerFile);
            var state = reloadLedger.loadDurableState();

            if (state.size() == 1 && reloadLedger.getLatestStatus("target/file.txt") == CleanupAuditLedger.EntryStatus.CONFIRMED_DELETED) {
                pass("Duplicate updates for same target resolved to final CONFIRMED_DELETED state");
            } else {
                fail("Duplicate ledger resolution failed");
            }

            // Multiple database backups pointing to same remote path
            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {
                st.execute("INSERT INTO users (id, username, email, created_at, supabase_user_id) VALUES (1, 'u', 'fixture-0afd892a4858@example.invalid', '2026-01-01', 'uid-dup')");
                st.execute("INSERT INTO folders (id, user_id, folder_name, folder_path, created_at) VALUES (1, 1, 'f', 'C:/f', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (1, 1, 'f.txt', 'C:/f/f.txt', 'MODIFIED', 1, 'uid-dup/1/f.txt/v1', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (1, 1, 'f.txt', 'C:/f/f.txt', 'MODIFIED', 2, 'uid-dup/1/f.txt/v1', '2026-01-02')"); // identical remote path
            }

            SafeDataCleanupService cleanupService = new SafeDataCleanupService();
            try (Connection conn = DatabaseManager.getConnection()) {
                DryRunReport report = cleanupService.generateDryRun(conn, null);
                if (report.getTargetedCloudObjects().size() == 2) {
                    pass("Duplicate database backup remote paths audited without crash");
                } else {
                    fail("Expected 2 cloud object references, got: " + report.getTargetedCloudObjects().size());
                }
            }
        }
    }

    // =========================================================================
    // Part 12: Excluded Historical Paths & Synthetic Mock Paths
    // =========================================================================
    private static void testPart12_ExcludedHistoricalAndMockPaths() throws Exception {
        System.out.println("\n--- Part 12: Excluded Historical Paths & Synthetic Mock Paths ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            AtomicInteger cloudCalls = new AtomicInteger(0);

            GuardedTransport.TransportDelegate delegate = new GuardedTransport.TransportDelegate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
                    cloudCalls.incrementAndGet();
                    return (HttpResponse<T>) new MockHttpResponse(200, "[{\"name\":\"current-uuid-115/1/target.txt/v1\"}]");
                }
            };
            GuardedTransport transport = new GuardedTransport(delegate);
            SupabaseStorageService storageService = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "key", "falcon-backups", transport);
            SafeDataCleanupService cleanupService = new SafeDataCleanupService(transport);

            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {
                // User 115 (historical account)
                st.execute("INSERT INTO users (id, username, email, created_at, supabase_user_id) " +
                        "VALUES (115, 'hist_user', 'fixture-4c9ceb0052fb@example.invalid', '2026-01-01', 'current-uuid-115')");
                st.execute("INSERT INTO folders (id, user_id, folder_name, folder_path, created_at) VALUES (1, 115, 'hf', 'C:/hf', '2026-01-01')");

                // 2 Historical UUID paths for user 115
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (115, 1, 'h1.txt', 'C:/hf/h1.txt', 'MODIFIED', 1, 'a6627947-1b88-48c4-8313-74089a2fac35/1/h1.txt/v1', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (115, 1, 'h2.txt', 'C:/hf/h2.txt', 'MODIFIED', 1, 'a6627947-1b88-48c4-8313-74089a2fac35/1/h2.txt/v1', '2026-01-01')");

                // 3 Synthetic mock paths
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (115, 1, 'm1.txt', 'C:/hf/m1.txt', 'MODIFIED', 1, 'remote/doc1', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (115, 1, 'm2.txt', 'C:/hf/m2.txt', 'MODIFIED', 1, 'supabase/path/file2', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (115, 1, 'm3.txt', 'C:/hf/m3.txt', 'MODIFIED', 1, 'test/artifact3', '2026-01-01')");

                // 1 Valid targeted cloud object matching current UUID
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, remote_path, created_at) " +
                        "VALUES (115, 1, 'target.txt', 'C:/hf/target.txt', 'MODIFIED', 1, 'current-uuid-115/1/target.txt/v1', '2026-01-01')");
            }

            try (Connection conn = DatabaseManager.getConnection()) {
                DryRunReport report = cleanupService.generateDryRun(conn, null);

                if (report.getExcludedHistoricalCloudObjects().size() == 2) {
                    pass("Exactly 2 historical UUID objects placed in excluded list");
                } else {
                    fail("Expected 2 excluded historical objects, got: " + report.getExcludedHistoricalCloudObjects().size());
                }

                if (report.getSyntheticMockCloudObjects().size() == 3) {
                    pass("Exactly 3 synthetic mock objects categorized in mock list");
                } else {
                    fail("Expected 3 synthetic mock objects, got: " + report.getSyntheticMockCloudObjects().size());
                }

                if (report.getTargetedCloudObjects().size() == 1
                        && report.getTargetedCloudObjects().get(0).equals("current-uuid-115/1/target.txt/v1")) {
                    pass("Only the valid current-UUID object is targeted for deletion");
                } else {
                    fail("Targeted cloud objects mismatch: " + report.getTargetedCloudObjects());
                }

                if (report.isSafeToProceed()) {
                    pass("Dry-run safeToProceed is true (exclusions and mocks do not block execution)");
                } else {
                    fail("Dry-run marked unsafe: " + report.getAbortReason());
                }

                // Run executeCleanup and ensure 0 network calls are made for excluded or mock objects
                CleanupResult res = cleanupService.executeCleanup(conn, env.dbFile(), storageService, null, null, "tok");
                if (res.isSuccess()) {
                    pass("Cleanup executed successfully");
                } else {
                    fail("Cleanup failed: " + res.getErrorMessage());
                }

                // Exactly 1 delete attempt for the single targeted object
                if (cloudCalls.get() == 1) {
                    pass("Exactly 1 cloud request dispatched; 0 requests dispatched for excluded or mock paths");
                } else {
                    fail("Expected 1 cloud request, dispatched: " + cloudCalls.get());
                }
            }
        }
    }

    // =========================================================================
    // Part 13: Exact 13-Account Invariant & Pre-Cleanup Backup Verification
    // =========================================================================
    private static void testPart13_Exact13AccountInvariantAndBackupVerification() throws Exception {
        System.out.println("\n--- Part 13: Exact 13-Account Invariant & Backup Verification ---");

        // Subtest A: Account count invariant mismatch rejection (< 13 or > 13)
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            SafeDataCleanupService cleanupService = new SafeDataCleanupService(13); // Require exactly 13

            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {
                // Populate only 12 accounts
                for (int i = 1; i <= 12; i++) {
                    st.execute("INSERT INTO users (id, username, email, created_at) VALUES (" + i + ", 'user" + i + "', 'u" + i + "@test.com', '2026-01-01')");
                }
            }

            try (Connection conn = DatabaseManager.getConnection()) {
                DryRunReport report = cleanupService.generateDryRun(conn, null);
                if (!report.isSafeToProceed() && report.getAbortReason().contains("Account count invariant violation")) {
                    pass("Dry run rejected 12 accounts (invariant requires exactly 13 accounts)");
                } else {
                    fail("Dry run should have failed invariant for 12 accounts");
                }

                CleanupResult res = cleanupService.executeCleanup(conn, env.dbFile(), null, null, null, null);
                if (!res.isSuccess() && res.getErrorMessage().contains("Account count invariant violation")) {
                    pass("executeCleanup aborted before transaction when account count != 13");
                } else {
                    fail("executeCleanup should have aborted for 12 accounts");
                }
            }
        }

        // Subtest B: Populate exactly 13 accounts (IDs 115-127), verify backup & field-by-field verification
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            SafeDataCleanupService cleanupService = new SafeDataCleanupService(13);

            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {
                for (int id = 115; id <= 127; id++) {
                    st.execute(String.format("INSERT INTO users (id, username, email, password, created_at, is_premium, session_token, supabase_user_id, cloud_synced) " +
                            "VALUES (%d, 'user_%d', 'fixture-7f0b3fff6eb1@example.invalid', 'hash_%d', '2026-01-01', 0, 'token_%d', 'uuid_%d', 1)",
                            id, id, id, id, id, id));
                }
                // Add some application rows to delete
                st.execute("INSERT INTO folders (user_id, folder_name, folder_path, created_at) VALUES (115, 'F1', 'C:/f1', '2026-01-01')");
                st.execute("INSERT INTO backups (user_id, folder_id, file_name, original_path, event_type, version, created_at) " +
                        "VALUES (115, 1, 'b1.txt', 'C:/f1/b1.txt', 'MODIFIED', 1, '2026-01-01')");
            }

            try (Connection conn = DatabaseManager.getConnection()) {
                DryRunReport report = cleanupService.generateDryRun(conn, null);
                if (report.isSafeToProceed() && report.getPreservedAccounts().size() == 13) {
                    pass("Dry-run passed with exactly 13 preserved accounts");
                } else {
                    fail("Dry run failed with 13 accounts: " + report.getAbortReason());
                }

                CleanupResult res = cleanupService.executeCleanup(conn, env.dbFile(), null, null, null, null);
                if (res.isSuccess()) {
                    pass("Cleanup succeeded with exactly 13 accounts verified against pre-cleanup backup");
                } else {
                    fail("Cleanup failed: " + res.getErrorMessage());
                }

                if (res.getPreservedAccountsCount() == 13) {
                    pass("Reported exactly 13 preserved accounts");
                } else {
                    fail("Expected 13 preserved accounts, got: " + res.getPreservedAccountsCount());
                }

                // Verify application rows deleted
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM backups")) {
                    if (rs.next() && rs.getInt(1) == 0) {
                        pass("Application data deleted; users table preserved");
                    } else fail("Application data not deleted");
                }
            }

            // Subtest C: Tampered account field detection & rollback
            // Create backup, then modify a user's password or email before commit
            // Verify that verifyAccountsMatchBackup aborts and rolls back
            try (Connection conn = DatabaseManager.getConnection();
                 Statement st = conn.createStatement()) {
                st.execute("INSERT INTO folders (user_id, folder_name, folder_path, created_at) VALUES (115, 'F2', 'C:/f2', '2026-01-01')");

                // Trigger that alters a user password during cleanup to simulate tampering/corruption
                st.execute("CREATE TRIGGER tamper_user_on_folder_del AFTER DELETE ON folders BEGIN " +
                        "UPDATE users SET password = 'tampered_password_hash' WHERE id = 115; END;");
            }

            try (Connection conn = DatabaseManager.getConnection()) {
                CleanupResult res = cleanupService.executeCleanup(conn, env.dbFile(), null, null, null, null);

                if (!res.isSuccess() && res.getErrorMessage().contains("CRITICAL SAFETY VIOLATION")) {
                    pass("Tampered account credential immediately caught by pre-cleanup backup verification");
                } else {
                    fail("Should have caught tampered account credential");
                }

                // Verify rollback preserved folder F2
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM folders")) {
                    if (rs.next() && rs.getInt(1) == 1) {
                        pass("Transaction rolled back completely upon account field mismatch detection");
                    } else fail("Rollback failed, folder was deleted");
                }
            }
        }
    }

    // =========================================================================
    // Mock HTTP Response
    // =========================================================================
    private static final class MockHttpResponse implements HttpResponse<String> {
        private final int statusCode;
        private final String body;

        public MockHttpResponse(int statusCode, String body) {
            this.statusCode = statusCode;
            this.body = body;
        }

        @Override public int statusCode() { return statusCode; }
        @Override public String body() { return body; }
        @Override public HttpRequest request() { return null; }
        @Override public java.util.Optional<HttpResponse<String>> previousResponse() { return java.util.Optional.empty(); }
        @Override public java.net.http.HttpHeaders headers() { return java.net.http.HttpHeaders.of(java.util.Collections.emptyMap(), (k, v) -> true); }
        @Override public java.net.URI uri() { return java.net.URI.create("https://pcvarwvjtiwxrjeupxgn.supabase.co"); }
        @Override public java.net.http.HttpClient.Version version() { return java.net.http.HttpClient.Version.HTTP_2; }
        @Override public java.util.Optional<javax.net.ssl.SSLSession> sslSession() { return java.util.Optional.empty(); }
    }
}
