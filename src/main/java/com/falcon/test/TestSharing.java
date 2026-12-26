package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Share;
import com.falcon.services.ShareService;
import com.falcon.services.FolderService;
import com.falcon.services.BackupService;
import java.sql.Connection;
import java.sql.PreparedStatement;

import java.nio.file.Files;
import java.nio.file.Path;

public class TestSharing {
    public static void main(String[] args) {
        System.out.println("Starting Sharing V2 Tests...");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            int userA = env.createUser("owner_v2", "fixture-b1bed4772e26@example.invalid");
            int userB = env.createUser("recipient_v2", "fixture-327a2a99e746@example.invalid");
            int userC = env.createUser("random_v2", "fixture-614efcb6bc22@example.invalid");
            
            FolderService folderService = new FolderService();
            var storage = RegressionCloudFixture.objectStore();
            BackupService backupService = new BackupService(storage);
            RegressionCloudFixture.signIn(env, userA);
            RegressionCloudFixture.link(userB);
            RegressionCloudFixture.link(userC);
            Path download = env.root().resolve("download.txt");
            
            Path folderPath = env.createDirectory("ShareTestFolder");
            Folder folder = new Folder(userA, "ShareTestFolder", folderPath.toString(), env.now());
            folderService.addFolder(folder);
            folder = folderService.getFoldersForUser(userA).get(0);
            
            Path file1 = folderPath.resolve("doc.txt");
            Files.writeString(file1, "v1");
            assertTrue("Backup upload completes", backupService.createBackup(folder, file1, "CREATED").get(10, java.util.concurrent.TimeUnit.SECONDS));
            
            Backup backup1 = null;
            for (Backup b : backupService.getBackupsForUser(userA)) {
                if ("doc.txt".equals(b.getFileName())) {
                    backup1 = b;
                }
            }

            ShareService shareService = RegressionCloudFixture.shares(storage);

            // 1. PUBLIC SHARE & PREMIUM ENFORCEMENT
            System.out.println("Testing Public Share & Premium Enforcement...");
            Share pub = shareService.createShare(userA, backup1.getId(), "PUBLIC", null);
            assertNotNull("Public share created", pub);
            assertNotNull("Token generated", pub.getShareToken());

            RegressionCloudFixture.signIn(env, userB);

            // Test FREE user download attempt (userB is free)
            boolean threwLimit = false;
            try {
                shareService.downloadPublicBackup(userB, pub.getShareToken(), download, true);
            } catch (Exception e) {
                if ("FREE_PLAN_LIMIT".equals(e.getMessage())) threwLimit = true;
            }
            assertTrue("Free user blocked from downloading public", threwLimit);

            // Test FREE user VIEW attempt (isDownload = false)
            assertTrue("Free user can VIEW public file", shareService.downloadPublicBackup(userB, pub.getShareToken(), download, false));

            // Upgrade userB to PREMIUM
            try (Connection conn = DatabaseManager.getConnection(); PreparedStatement pstmt = conn.prepareStatement("UPDATE users SET is_premium = 1 WHERE id = ?")) {
                pstmt.setInt(1, userB);
                pstmt.executeUpdate();
            }

            // Test PREMIUM user download attempt
            assertTrue("Premium user can download public", shareService.downloadPublicBackup(userB, pub.getShareToken(), download, true));

            assertTrue("Public download matches uploaded file", Files.mismatch(file1, download) == -1);
            RegressionCloudFixture.signIn(env, userA);

            // Revoke public
            assertTrue("Owner can revoke", shareService.revokeShare(userA, pub.getId()));
            assertTrue("Cannot view after revoke", !shareService.downloadPublicBackup(userB, pub.getShareToken(), download, false));

            // 2. PRIVATE SHARE
            System.out.println("Testing Private Share...");
            Share priv = shareService.createShare(userA, backup1.getId(), "PRIVATE", "recipient_v2");
            assertNotNull("Private share created", priv);
            RegressionCloudFixture.signIn(env, userB);
            assertTrue("Recipient can access", shareService.downloadSharedBackup(userB, priv.getId(), download));
            assertTrue("Private download matches uploaded file", Files.mismatch(file1, download) == -1);
            RegressionCloudFixture.signIn(env, userA);
            assertTrue("Owner can access", shareService.downloadSharedBackup(userA, priv.getId(), download));
            RegressionCloudFixture.signIn(env, userC);
            assertTrue("Unrelated user blocked", !shareService.downloadSharedBackup(userC, priv.getId(), download));
            
            RegressionCloudFixture.signIn(env, userA);
            assertTrue("Revocation succeeds", shareService.revokeShare(userA, priv.getId()));
            RegressionCloudFixture.signIn(env, userB);
            assertTrue("Recipient blocked after revoke", !shareService.downloadSharedBackup(userB, priv.getId(), download));

            RegressionCloudFixture.signIn(env, userA);

            // 3. VERSION ISOLATION
            System.out.println("Testing Version Isolation...");
            Share v1Share = shareService.createShare(userA, backup1.getId(), "PRIVATE", "recipient_v2");
            assertTrue("Share references V1", v1Share.getBackupId() == backup1.getId());
            
            // 4. INVALID STATES
                        System.out.println("Testing Invalid States...");
            try { shareService.createShare(userA, backup1.getId(), "PRIVATE", "ghost"); assertTrue("Should throw", false); } catch (IllegalArgumentException e) { assertTrue("Cannot share with non-existent user", true); }
            try { shareService.createShare(userA, backup1.getId(), "PRIVATE", "owner_v2"); assertTrue("Should throw", false); } catch (IllegalArgumentException e) { assertTrue("Cannot share with self", true); }
            backupService.shutdown();
            System.out.println("All Sharing V2 Tests Passed!");
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
    
    private static void assertTrue(String msg, boolean condition) {
        if (!condition) throw new RuntimeException("FAILED: " + msg);
        System.out.println("PASS: " + msg);
    }
    
    private static void assertNotNull(String msg, Object obj) {
        assertTrue(msg, obj != null);
    }
}
