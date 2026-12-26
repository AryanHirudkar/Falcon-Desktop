package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Share;
import com.falcon.services.ActivityService;
import com.falcon.services.ActivityService.Activity;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.ShareService;
import com.falcon.services.SnapshotService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class TestActivityFeed {
    public static void main(String[] args) {
        System.out.println("Starting TestActivityFeed...");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            ActivityService activityService = new ActivityService();
            FolderService folderService = new FolderService();
            IsolatedTestEnv.InMemoryStorage storage = RegressionCloudFixture.objectStore();
            BackupService backupService = new BackupService(storage);
            SnapshotService snapshotService = new SnapshotService();
            ShareService shareService = RegressionCloudFixture.shares(storage);

            int user1 = env.createUser("actfeed_user1", "fixture-23542f59c3e4@example.invalid");
            int user2 = env.createUser("actfeed_user2", "fixture-3ffb210c8851@example.invalid");
            RegressionCloudFixture.signIn(env, user1);
            RegressionCloudFixture.link(user2);

            List<Activity> acts = activityService.getActivitiesForUser(user1);
            env.assertTrue("No initial activities", acts.isEmpty());

            Path folderPath = env.createDirectory("TestProject");
            Folder folder = new Folder(user1, "TestProject", folderPath.toString(), env.now());
            folderService.addFolder(folder);
            folder = folderService.getFoldersForUser(user1).get(0);
            env.assertTrue("Folder added", folder != null);

            acts = activityService.getActivitiesForUser(user1);
            env.assertTrue("FOLDER_ADDED activity created",
                acts.stream().anyMatch(a -> "FOLDER_ADDED".equals(a.getActivityType())));

            Path file1 = folderPath.resolve("Main.java");
            Files.writeString(file1, "content1");
            if (!backupService.createBackup(folder, file1, "CREATED").get(10, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new AssertionError("Fixture backup failed");
            }

            acts = activityService.getActivitiesForUser(user1);
            env.assertTrue("VERSION_CREATED activity created",
                acts.stream().anyMatch(a -> "VERSION_CREATED".equals(a.getActivityType())));

            Files.writeString(file1, "content2");
            if (!backupService.createBackup(folder, file1, "MODIFIED").get(10, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new AssertionError("Fixture backup failed");
            }

            List<Backup> backups = backupService.getBackupsForUser(user1);
            env.assertTrue("Backups created", backups.size() == 2);
            Backup bToRestore = backups.get(0);

            backupService.restoreBackup(bToRestore);
            acts = activityService.getActivitiesForUser(user1);
            env.assertTrue("FILE_RESTORED activity created",
                acts.stream().anyMatch(a -> "FILE_RESTORED".equals(a.getActivityType())));

            snapshotService.createSnapshot(user1, folder.getId(), "Pre-release", "Ready for launch");
            acts = activityService.getActivitiesForUser(user1);
            env.assertTrue("SNAPSHOT_CREATED activity created",
                acts.stream().anyMatch(a -> "SNAPSHOT_CREATED".equals(a.getActivityType())));

            int snapId = -1;
            try (java.sql.Connection conn = DatabaseManager.getConnection();
                 java.sql.PreparedStatement ps = conn.prepareStatement("SELECT id FROM snapshots WHERE user_id=?")) {
                ps.setInt(1, user1);
                java.sql.ResultSet rs = ps.executeQuery();
                if (rs.next()) snapId = rs.getInt(1);
            }
            env.assertTrue("Snapshot id found", snapId != -1);
            
            snapshotService.deleteSnapshot(snapId, user1);
            acts = activityService.getActivitiesForUser(user1);
            env.assertTrue("SNAPSHOT_DELETED activity created",
                acts.stream().anyMatch(a -> "SNAPSHOT_DELETED".equals(a.getActivityType())));

            Path folder2Path = env.createDirectory("RemoveMe");
            Folder folder2 = new Folder(user1, "RemoveMe", folder2Path.toString(), env.now());
            folderService.addFolder(folder2);
            folder2 = folderService.getFoldersForUser(user1).stream()
                .filter(f -> "RemoveMe".equals(f.getFolderName())).findFirst().orElse(null);

            boolean folderRemoved = folderService.removeFolder(folder2.getId(), user1);
            env.assertTrue("Folder removed", folderRemoved);

            acts = activityService.getActivitiesForUser(user1);
            env.assertTrue("FOLDER_REMOVED activity created",
                acts.stream().anyMatch(a -> "FOLDER_REMOVED".equals(a.getActivityType())));

            backups = backupService.getBackupsForUser(user1);
            Backup shareable = null;
            for (Backup b : backups) {
                if ("UPLOADED".equals(b.getUploadStatus()) && b.getRemotePath() != null
                        && !b.getRemotePath().isBlank() && !"DELETED".equals(b.getEventType())) {
                    shareable = b;
                    break;
                }
            }
            env.assertTrue("Shareable backup exists", shareable != null);

            Share privShare = shareService.createShare(user1, shareable.getId(), "PRIVATE", "actfeed_user2");
            env.assertTrue("Private share created", privShare != null);

            acts = activityService.getActivitiesForUser(user1);
            env.assertTrue("PRIVATE_SHARE_CREATED activity created",
                acts.stream().anyMatch(a -> "PRIVATE_SHARE_CREATED".equals(a.getActivityType())));

            boolean revoked = shareService.revokeShare(user1, privShare.getId());
            env.assertTrue("Share access revoked", revoked);

            acts = activityService.getActivitiesForUser(user1);
            env.assertTrue("SHARE_REVOKED activity created",
                acts.stream().anyMatch(a -> "SHARE_REVOKED".equals(a.getActivityType())));

            Share pubShare = shareService.createShare(user1, shareable.getId(), "PUBLIC", null);
            env.assertTrue("Public share created", pubShare != null);
            
            acts = activityService.getActivitiesForUser(user1);
            env.assertTrue("PUBLIC_SHARE_CREATED activity created",
                acts.stream().anyMatch(a -> "PUBLIC_SHARE_CREATED".equals(a.getActivityType())));

            acts = activityService.getActivitiesForUser(user1);
            env.assertTrue("Activities are non-empty", !acts.isEmpty());
            boolean newestFirst = true;
            for (int i = 1; i < acts.size(); i++) {
                if (acts.get(i).getCreatedAt().compareTo(acts.get(i - 1).getCreatedAt()) > 0) {
                    newestFirst = false;
                    break;
                }
            }
            env.assertTrue("Activities are newest-first", newestFirst);

            List<Activity> user2Acts = activityService.getActivitiesForUser(user2);
            boolean allUser2 = user2Acts.stream().allMatch(a -> a.getUserId() == user2);
            env.assertTrue("User2 only sees own activities", allUser2);
            env.assertTrue("User2 does not see user1-only activities",
                user2Acts.stream().noneMatch(a -> "FOLDER_ADDED".equals(a.getActivityType())));

            int countBefore = activityService.countActivitiesForUser(user1);
            folderService.removeFolder(folder.getId(), user2);
            backupService.restoreBackup(null);
            snapshotService.createSnapshot(user1, folder.getId(), "", null);
            snapshotService.deleteSnapshot(999, user1);
            try { shareService.createShare(user1, shareable.getId(), "PRIVATE", "nonexistent_user_xyz"); } catch (IllegalArgumentException e) {}
            shareService.revokeShare(user2, 999);

            int countAfter = activityService.countActivitiesForUser(user1);
            env.assertTrue("Failed operations created no activities for user1", countAfter == countBefore);

                        long folderAddedCount = 0;
            try (java.sql.Connection conn = com.falcon.database.DatabaseManager.getConnection();
                 java.sql.PreparedStatement pstmt = conn.prepareStatement("SELECT COUNT(*) FROM activity_log WHERE user_id = ? AND activity_type = 'FOLDER_ADDED' AND details = 'TestProject'")) {
                pstmt.setInt(1, user1);
                try (java.sql.ResultSet rs = pstmt.executeQuery()) {
                    if (rs.next()) {
                        folderAddedCount = rs.getLong(1);
                    }
                }
            }
             env.assertTrue("No duplicate FOLDER_ADDED for TestProject", folderAddedCount == 1);

            env.printSummary("TestActivityFeed");
            if (!env.allPassed()) {
                System.exit(1);
            }
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}

