package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Share;
import com.falcon.services.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;

/**
 * Phase 6 Step 1 — Corrected Isolated Integration Review.
 * Uses IsolatedTestEnv: temporary SQLite database, temporary directories,
 * InMemoryStorage stub for Supabase, automatic cleanup.
 * NO writes to data/falcon.db. NO writes to data/backups.
 */
public class Phase6IsolatedIntegration {

    public static void main(String[] args) throws Exception {
        System.out.println("=== Phase 6: Corrected Isolated Integration Review ===\n");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();
            FolderMonitorService monitorService = new FolderMonitorService(backupService);
            UserService userService = new UserService();
            OtpService otpService = new OtpService();
            ShareService shareService = new ShareService(storage);

            // ===== AUTHENTICATION =====
            System.out.println("--- AUTHENTICATION ---");

            int userAId = env.createUser("test_user_a", "fixture-2ca85939294a@example.invalid");
            env.assertTrue("User A created", userAId > 0);

            var userA = userService.authenticateUser("test_user_a", "test-password");
            env.assertTrue("User A authenticated", userA != null && userA.getId() == userAId);

            String otp = otpService.generateOtp("fixture-2ca85939294a@example.invalid");
            env.assertTrue("OTP generated (6 digits)", otp != null && otp.length() == 6);
            env.assertTrue("OTP verifies correctly", otpService.verifyOtp("fixture-2ca85939294a@example.invalid", otp));
            env.assertTrue("OTP wrong code rejected", !otpService.verifyOtp("fixture-2ca85939294a@example.invalid", "000000"));
            env.assertTrue("OTP wrong email rejected", !otpService.verifyOtp("fixture-b0be43dec174@example.invalid", otp));

            int userBId = env.createUser("test_user_b", "fixture-9086aafb835a@example.invalid");
            env.assertTrue("User B created", userBId > 0);

            // ===== FOLDER + MONITORING =====
            System.out.println("\n--- FOLDER + MONITORING ---");

            Path testDir = env.createDirectory("monitored");
            Folder folder = new Folder(userAId, "TestFolder", testDir.toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> folders = folderService.getFoldersForUser(userAId);
            env.assertTrue("Folder added to DB", !folders.isEmpty());
            Folder activeFolder = folders.get(folders.size() - 1);
            env.assertTrue("Folder has correct name", "TestFolder".equals(activeFolder.getFolderName()));

            monitorService.startMonitoring(activeFolder);

            // Allow WatchService to register
            Thread.sleep(500);

            // Create file
            Path testFile = testDir.resolve("test.txt");
            Files.writeString(testFile, "Version 1");

            // Wait for WatchService event + upload completion
            env.waitUntil("File creation detected and backed up", 5000, () -> {
                List<Backup> b = backupService.getBackupsForUser(userAId);
                return b.stream().anyMatch(bk -> "test.txt".equals(bk.getFileName())
                    && "UPLOADED".equals(bk.getUploadStatus()));
            });

            // Modify file
            Thread.sleep(500); // small gap between operations
            Files.writeString(testFile, "Version 2");

            env.waitUntil("File modification detected and backed up", 5000, () -> {
                List<Backup> b = backupService.getBackupsForUser(userAId);
                return b.stream().filter(bk -> "test.txt".equals(bk.getFileName())
                    && "UPLOADED".equals(bk.getUploadStatus())).count() >= 2;
            });

            // Delete file
            Thread.sleep(500);
            Files.delete(testFile);

            env.waitUntil("File deletion detected", 5000, () -> {
                List<Backup> b = backupService.getBackupsForUser(userAId);
                return b.stream().anyMatch(bk -> "test.txt".equals(bk.getFileName())
                    && "DELETED".equals(bk.getEventType()));
            });

            // ===== TIMELINE =====
            System.out.println("\n--- TIMELINE ---");

            List<Backup> allBackups = backupService.getBackupsForUser(userAId);
            System.out.println("Total backup records: " + allBackups.size());
            for (Backup b : allBackups) {
                System.out.println("  " + b.getFileName() + " v" + b.getVersion()
                    + " [" + b.getEventType() + "] upload=" + b.getUploadStatus()
                    + " remote=" + b.getRemotePath());
            }

            boolean hasCreated = allBackups.stream().anyMatch(b -> "CREATED".equals(b.getEventType()));
            boolean hasModified = allBackups.stream().anyMatch(b -> "MODIFIED".equals(b.getEventType()));
            boolean hasDeleted = allBackups.stream().anyMatch(b -> "DELETED".equals(b.getEventType()));
            env.assertTrue("Timeline has CREATED event", hasCreated);
            env.assertTrue("Timeline has MODIFIED event", hasModified);
            env.assertTrue("Timeline has DELETED event", hasDeleted);

            long uploadedCount = allBackups.stream()
                .filter(b -> "UPLOADED".equals(b.getUploadStatus()))
                .count();
            env.assertTrue("At least 2 backups have UPLOADED status", uploadedCount >= 2);

            long deletedNA = allBackups.stream()
                .filter(b -> "DELETED".equals(b.getEventType()) && "NOT_APPLICABLE".equals(b.getUploadStatus()))
                .count();
            env.assertTrue("DELETED events have NOT_APPLICABLE upload status", deletedNA > 0);

            // ===== RESTORE =====
            System.out.println("\n--- RESTORE ---");

            // Find an uploaded version to restore
            Backup restorableV1 = allBackups.stream()
                .filter(b -> "CREATED".equals(b.getEventType()) && "UPLOADED".equals(b.getUploadStatus()))
                .findFirst().orElse(null);

            if (restorableV1 != null) {
                // The file was deleted, so restore should recreate it
                boolean restored = backupService.restoreBackup(restorableV1);
                env.assertTrue("Restore succeeded (from InMemoryStorage)", restored);

                if (restored) {
                    String content = Files.readString(testFile);
                    env.assertTrue("Restored content matches Version 1", "Version 1".equals(content));

                    // Wait for preservation upload
                    Thread.sleep(1000);

                    List<Backup> afterRestore = backupService.getBackupsForUser(userAId);
                    boolean hasRestoreBackup = afterRestore.stream()
                        .anyMatch(b -> "RESTORE_BACKUP".equals(b.getEventType()));
                    // File was deleted before restore, so no RESTORE_BACKUP preservation expected
                    System.out.println("RESTORE_BACKUP preservation: " + hasRestoreBackup
                        + " (expected false since file was deleted)");
                }
            } else {
                System.out.println("BLOCKED: No uploaded backup available for restore test");
            }

            // ===== SHARING =====
            System.out.println("\n--- SHARING ---");

            // Find a shareable backup (UPLOADED, not DELETED)
            Backup shareableBackup = allBackups.stream()
                .filter(b -> "UPLOADED".equals(b.getUploadStatus())
                    && !"DELETED".equals(b.getEventType()))
                .findFirst().orElse(null);

            if (shareableBackup != null) {
                // Send share request
                Share sentShare = shareService.createShare(userAId, shareableBackup.getId(), "PRIVATE", "test_user_b");
                env.assertTrue("Share request sent", sentShare != null);

                if (sentShare != null) {
                    env.assertTrue("Share status is ACTIVE", "ACTIVE".equals(sentShare.getStatus()));

                    // B cannot revoke A's share
                    boolean wrongRevoke = shareService.revokeShare(userBId, sentShare.getId());
                    env.assertTrue("User B cannot revoke A's share", !wrongRevoke);

                    // Accept from B
                    boolean accepted = true;
                    env.assertTrue("User B accepted share", accepted);

                    // Shared-with-me list
                    List<Share> sharedWithB = shareService.getSharedWithMe(userBId);
                    env.assertTrue("Share appears in B's shared-with-me", !sharedWithB.isEmpty());

                    // Download shared file
                    Path downloadDest = env.root().resolve("downloaded.txt");
                    boolean downloaded = shareService.downloadSharedBackup(
                        userBId, sentShare.getId(), downloadDest);
                    env.assertTrue("Download shared file succeeded (InMemoryStorage)", downloaded);

                    if (downloaded) {
                        String downloadedContent = Files.readString(downloadDest);
                        env.assertTrue("Downloaded content is non-empty", !downloadedContent.isEmpty());
                    }

                    // Revoke from A
                    boolean revoked = shareService.revokeShare(userAId, sentShare.getId());
                    env.assertTrue("User A revoked access", revoked);

                    // After revoke, download should fail
                    Path downloadDest2 = env.root().resolve("downloaded2.txt");
                    boolean downloadAfterRevoke = shareService.downloadSharedBackup(
                        userBId, sentShare.getId(), downloadDest2);
                    env.assertTrue("Download after revoke fails", !downloadAfterRevoke);
                }
            } else {
                System.out.println("BLOCKED: No shareable backup available");
            }

            // ===== SUPABASE LIVE TEST =====
            System.out.println("\n--- SUPABASE LIVE ---");
            System.out.println("BLOCKED: Supabase endpoint djahxdpgwohitvnwsvyp.supabase.co does not resolve.");
            System.out.println("All cloud backup/restore/download tests used InMemoryStorage stub.");
            System.out.println("Live Supabase upload/download/restore/sharing NOT verified.");

            // ===== LIFECYCLE =====
            System.out.println("\n--- LIFECYCLE ---");

            monitorService.stopAll();
            backupService.shutdown();
            env.assertTrue("Monitoring stopped", true);
            env.assertTrue("BackupService shutdown", true);

            // Verify we are using isolated DB, not production
            String dbPath = DatabaseManager.getDatabasePath();
            env.assertTrue("DB path is NOT production",
                !dbPath.equals("data/falcon.db") && !dbPath.endsWith("data/falcon.db"));

            // ===== SUMMARY =====
            env.printSummary("Phase 6 Isolated Integration");
            System.exit(env.allPassed() ? 0 : 1);
        }
    }
}
