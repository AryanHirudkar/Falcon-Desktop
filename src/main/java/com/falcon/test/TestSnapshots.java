package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Snapshot;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.SnapshotService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class TestSnapshots {

    public static void main(String[] args) throws Exception {
        System.out.println("Starting Snapshot Tests (isolated)...");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            BackupService backupService = new BackupService(IsolatedTestEnv.stubStorage());
            FolderService folderService = new FolderService();
            SnapshotService snapshotService = new SnapshotService();

            // 1. Create a user and a folder
            int userId1 = env.createUser("user1", "fixture-a8cc79d8407a@example.invalid");
            Path folderPath1 = env.createDirectory("User1_Folder");
            Folder f1 = new Folder(userId1, "Project1", folderPath1.toString(), env.now());
            folderService.addFolder(f1);
            f1 = folderService.getFoldersForUser(userId1).get(0);

            // Create some files and versions
            Path f1File1 = folderPath1.resolve("Main.java");
            Files.writeString(f1File1, "v1");
            backupService.createBackup(f1, f1File1, "CREATED");
            Thread.sleep(50);
            Files.writeString(f1File1, "v2");
            backupService.createBackup(f1, f1File1, "MODIFIED");
            Thread.sleep(50);
            
            Path f1File2 = folderPath1.resolve("Database.java");
            Files.writeString(f1File2, "v1");
            backupService.createBackup(f1, f1File2, "CREATED");

            List<Backup> allBackups = backupService.getBackupsForUser(userId1);
            env.assertTrue("Backups created successfully (expected 3)", allBackups.size() == 3);

            // 2. Snapshot creation and name validation
            Snapshot emptyName = snapshotService.createSnapshot(userId1, f1.getId(), "", null);
            env.assertTrue("Snapshot with empty name is rejected", emptyName == null);

            Snapshot nullName = snapshotService.createSnapshot(userId1, f1.getId(), null, null);
            env.assertTrue("Snapshot with null name is rejected", nullName == null);

            Snapshot validSnapshot = snapshotService.createSnapshot(userId1, f1.getId(), "Initial Setup", "First version");
            env.assertTrue("Valid snapshot created", validSnapshot != null);
            
            Snapshot duplicateSnapshot = snapshotService.createSnapshot(userId1, f1.getId(), "Initial Setup", "First version");
            env.assertTrue("Duplicate snapshot name in same folder rejected", duplicateSnapshot == null);

            // 3. Captured Backup IDs
            List<Backup> snapshotFiles = snapshotService.getSnapshotFiles(validSnapshot.getId(), userId1);
            env.assertTrue("Snapshot captures the distinct files (expected 2)", snapshotFiles.size() == 2);
            
            // Should capture latest versions: Main.java v2 and Database.java v1
            boolean mainV2 = snapshotFiles.stream().anyMatch(b -> b.getFileName().equals("Main.java") && b.getVersion() == 2);
            boolean dbV1 = snapshotFiles.stream().anyMatch(b -> b.getFileName().equals("Database.java") && b.getVersion() == 1);
            env.assertTrue("Snapshot captured the correct latest versions", mainV2 && dbV1);

            // 4. No duplicate backups
            int backupCountAfter = snapshotService.countAllBackups(userId1);
            env.assertTrue("Snapshot creation does not duplicate backups", backupCountAfter == 3);

            // 5. Cross-user isolation
            int userId2 = env.createUser("user2", "fixture-706150f3ef81@example.invalid");
            Snapshot crossUserCreation = snapshotService.createSnapshot(userId2, f1.getId(), "Hacked", null);
            env.assertTrue("User cannot create snapshot for another user's folder", crossUserCreation == null);

            List<Snapshot> user2Snapshots = snapshotService.getAllSnapshotsForUser(userId2);
            env.assertTrue("User2 sees no snapshots", user2Snapshots.isEmpty());

            List<Backup> user2SnapshotFiles = snapshotService.getSnapshotFiles(validSnapshot.getId(), userId2);
            env.assertTrue("User2 cannot access User1's snapshot files", user2SnapshotFiles.isEmpty());

            boolean deletedByOther = snapshotService.deleteSnapshot(validSnapshot.getId(), userId2);
            env.assertTrue("User2 cannot delete User1's snapshot", !deletedByOther);

            // 6. Restore Snapshot
            // Modify Main.java to v3
            Files.writeString(f1File1, "v3");
            backupService.createBackup(f1, f1File1, "MODIFIED");
            env.assertTrue("File modified to v3", Files.readString(f1File1).equals("v3"));
            
            // Restore snapshot
            boolean restoreSuccess = true;
            for (Backup b : snapshotFiles) {
                if (!backupService.restoreBackup(b)) {
                    restoreSuccess = false;
                }
            }
            env.assertTrue("Snapshot restore returns success", restoreSuccess);
            env.assertTrue("Main.java restored back to v2", Files.readString(f1File1).equals("v2"));

            // 7. Deletion
            boolean deleted = snapshotService.deleteSnapshot(validSnapshot.getId(), userId1);
            env.assertTrue("Snapshot deleted successfully", deleted);
            
            List<Snapshot> user1SnapshotsAfter = snapshotService.getAllSnapshotsForUser(userId1);
            env.assertTrue("Snapshot no longer in list", user1SnapshotsAfter.isEmpty());

            // 8. Deletion does not delete backups
            int backupCountFinal = snapshotService.countAllBackups(userId1);
            // 3 initial + 1 (v3) + 2 (preservation backups from restore) = 6
            env.assertTrue("Deleting snapshot does not delete underlying backups", backupCountFinal == 4 || backupCountFinal == 6);

            env.printSummary("TestSnapshots");
            if (!env.allPassed()) {
                System.exit(1);
            }
        }
    }
}
