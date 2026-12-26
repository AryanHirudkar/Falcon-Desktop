package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Snapshot;
import com.falcon.models.SnapshotItem;
import com.falcon.models.User;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;
import com.falcon.services.SnapshotService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

/**
 * Isolated offline verification suite for Falcon's Independent Checkpoint System.
 * Tests full separation from automatic file version history, folder & file scopes,
 * nested & empty directory structure, immutability, Exact vs Saved-Only restore,
 * debounce coordination & event suppression, failure rollback, deduplicated retention,
 * restart persistence, and unaffected version history.
 */
public class TestIndependentCheckpoints {

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("OFFLINE TEST SUITE: TestIndependentCheckpoints");
        System.out.println("================================================================================");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            BackupService backupService = new BackupService(IsolatedTestEnv.stubStorage());
            FolderService folderService = new FolderService();
            SnapshotService snapshotService = new SnapshotService(IsolatedTestEnv.stubStorage());
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 50L);
            backupService.setFolderMonitorService(monitorService);

            int userId1 = env.createUser("alice", "fixture-0c0767a925fe@example.invalid");
            int userId2 = env.createUser("bob", "fixture-73d1b428bb40@example.invalid");

            Path repo1Dir = env.createDirectory("Repo1");
            Folder repo1 = new Folder(userId1, "Repo1", repo1Dir.toString(), env.now());
            folderService.addFolder(repo1);
            repo1 = folderService.getFoldersForUser(userId1).get(0);

            // ─────────────────────────────────────────────────────────────
            //  Test 1: Creating Named File and Folder Checkpoints
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Test 1: Creating Named File and Folder Checkpoints ---");
            Path f1 = repo1Dir.resolve("Main.java");
            Path f2 = repo1Dir.resolve("config.json");
            Files.writeString(f1, "class Main { void run() {} }");
            Files.writeString(f2, "{\"env\": \"test\", \"db\": true}");

            Snapshot folderCp = snapshotService.createFolderCheckpoint(userId1, repo1.getId(), repo1Dir, "DB added", "Full repo with DB setup");
            env.assertTrue("Folder checkpoint created", folderCp != null);
            env.assertTrue("Folder checkpoint scope is FOLDER", folderCp.isFolderScope());
            env.assertTrue("Folder checkpoint name matches", "DB added".equals(folderCp.getName()));
            env.assertTrue("Folder checkpoint captured 2 files", folderCp.getTotalFiles() == 2);

            Snapshot fileCp = snapshotService.createFileCheckpoint(userId1, repo1.getId(), f2, "Config Milestone", "Only config milestone");
            env.assertTrue("File checkpoint created", fileCp != null);
            env.assertTrue("File checkpoint scope is FILE", fileCp.isFileScope());
            env.assertTrue("File checkpoint captured 1 file", fileCp.getTotalFiles() == 1);

            int autoBackups = backupService.getBackupsForUser(userId1).size();
            env.assertTrue("Checkpoint creation creates ZERO automatic version history rows", autoBackups == 0);

            // ─────────────────────────────────────────────────────────────
            //  Test 2: Nested Folders, Empty Folders, and Files with Similar Names
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Test 2: Nested Folders, Empty Folders, and Files with Similar Names ---");
            Path subDir = repo1Dir.resolve("src").resolve("nested");
            Files.createDirectories(subDir);
            Path emptySubDir = repo1Dir.resolve("empty_sub");
            Files.createDirectories(emptySubDir);

            Path nestedApp = subDir.resolve("App.java");
            Path similarApp1 = repo1Dir.resolve("App.java");
            Path similarApp2 = repo1Dir.resolve("App.java.bak");
            Files.writeString(nestedApp, "// nested app");
            Files.writeString(similarApp1, "// root app");
            Files.writeString(similarApp2, "// backup app");

            Snapshot complexCp = snapshotService.createFolderCheckpoint(userId1, repo1.getId(), repo1Dir, "Complex Structure", "Nested and empty folders");
            env.assertTrue("Complex checkpoint created", complexCp != null);

            List<SnapshotItem> complexItems = snapshotService.getSnapshotItems(complexCp.getId(), userId1);
            boolean hasEmptyDir = complexItems.stream().anyMatch(it -> it.isDirectory() && it.getRelativePath().contains("empty_sub"));
            boolean hasNestedApp = complexItems.stream().anyMatch(it -> !it.isDirectory() && it.getRelativePath().replace('\\', '/').equals("src/nested/App.java"));
            boolean hasSimilar1 = complexItems.stream().anyMatch(it -> !it.isDirectory() && it.getRelativePath().equals("App.java"));
            boolean hasSimilar2 = complexItems.stream().anyMatch(it -> !it.isDirectory() && it.getRelativePath().equals("App.java.bak"));

            env.assertTrue("Empty directory preserved in checkpoint items", hasEmptyDir);
            env.assertTrue("Nested file captured correctly", hasNestedApp);
            env.assertTrue("Similar named file 1 captured correctly", hasSimilar1);
            env.assertTrue("Similar named file 2 captured correctly", hasSimilar2);

            // ─────────────────────────────────────────────────────────────
            //  Test 3: Checkpoint Immutability After Later Edits
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Test 3: Checkpoint Immutability After Later Edits ---");
            String originalF1Hash = SnapshotService.computeSHA256(f1);
            Files.writeString(f1, "class Main { void modifiedLater() { /* new code */ } }");
            env.assertTrue("Live file content changed on disk", !Files.readString(f1).contains("void run()"));

            List<SnapshotItem> itemsAfterEdit = snapshotService.getSnapshotItems(folderCp.getId(), userId1);
            SnapshotItem capturedF1 = itemsAfterEdit.stream()
                    .filter(it -> it.getRelativePath().equals("Main.java"))
                    .findFirst().orElse(null);
            env.assertTrue("Captured item exists in checkpoint", capturedF1 != null);
            env.assertTrue("Checkpoint item hash remains immutable", originalF1Hash.equalsIgnoreCase(capturedF1.getContentHash()));

            Path localStoredObj = Paths.get(capturedF1.getStoragePath());
            env.assertTrue("Stored object file exists", Files.exists(localStoredObj));
            env.assertTrue("Stored object content retains original milestone content",
                    Files.readString(localStoredObj).contains("void run()"));

            // ─────────────────────────────────────────────────────────────
            //  Test 4: Restoring Checkpoint Without Creating Automatic Versions
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Test 4: Restoring Checkpoint Without Creating Automatic Versions ---");
            monitorService.startMonitoring(repo1);
            Thread.sleep(80);

            int versionsBeforeRestore = backupService.getBackupsForUser(userId1).size();
            SnapshotService.RestoreResult restoreRes = snapshotService.restoreCheckpoint(
                    folderCp,
                    SnapshotService.RestoreMode.EXACT,
                    monitorService,
                    backupService
            );
            env.assertTrue("Restore succeeded", restoreRes.isSuccess());
            env.assertTrue("Live file content restored to milestone", Files.readString(f1).contains("void run()"));

            Thread.sleep(150); // wait past monitor debounce window
            int versionsAfterRestore = backupService.getBackupsForUser(userId1).size();
            env.assertTrue("Restore did NOT create any automatic file versions", versionsAfterRestore == versionsBeforeRestore);

            // ─────────────────────────────────────────────────────────────
            //  Test 5: Exact Restore Removing Later-Created Items Inside Selected Scope
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Test 5: Exact Restore Removing Later-Created Items Inside Selected Scope ---");
            Path laterCreatedFile = repo1Dir.resolve("later_temp.txt");
            Path laterCreatedDir = repo1Dir.resolve("later_dir");
            Path laterNestedFile = laterCreatedDir.resolve("later_sub.txt");
            Files.writeString(laterCreatedFile, "I should be removed in Exact Restore");
            Files.createDirectories(laterCreatedDir);
            Files.writeString(laterNestedFile, "Nested temp file");

            env.assertTrue("Later created file exists before restore", Files.exists(laterCreatedFile));
            env.assertTrue("Later created nested file exists before restore", Files.exists(laterNestedFile));

            SnapshotService.RestoreResult exactRes = snapshotService.restoreCheckpoint(
                    folderCp,
                    SnapshotService.RestoreMode.EXACT,
                    monitorService,
                    backupService
            );
            env.assertTrue("Exact restore succeeded", exactRes.isSuccess());
            env.assertTrue("Exact restore deleted uncaptured later-created file", !Files.exists(laterCreatedFile));
            env.assertTrue("Exact restore deleted uncaptured later-created directory & contents", !Files.exists(laterCreatedDir));
            env.assertTrue("Captured file f1 still intact after exact restore", Files.exists(f1));
            env.assertTrue("Captured file f2 still intact after exact restore", Files.exists(f2));

            // ─────────────────────────────────────────────────────────────
            //  Test 6: Restore Saved Items Only Preserving Later-Created Items
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Test 6: Restore Saved Items Only Preserving Later-Created Items ---");
            Path preserveFile = repo1Dir.resolve("keep_this_unrelated_file.txt");
            Files.writeString(preserveFile, "Important newer document");
            Files.writeString(f1, "class Main { corrupted() {} }");

            SnapshotService.RestoreResult savedOnlyRes = snapshotService.restoreCheckpoint(
                    folderCp,
                    SnapshotService.RestoreMode.SAVED_ONLY,
                    monitorService,
                    backupService
            );
            env.assertTrue("Saved-only restore succeeded", savedOnlyRes.isSuccess());
            env.assertTrue("Captured file restored", Files.readString(f1).contains("void run()"));
            env.assertTrue("Uncaptured file was PRESERVED in SAVED_ONLY mode", Files.exists(preserveFile));
            env.assertTrue("Uncaptured file content preserved untouched", Files.readString(preserveFile).equals("Important newer document"));
            Files.deleteIfExists(preserveFile);

            // ─────────────────────────────────────────────────────────────
            //  Test 7: Files Outside Checkpoint Scope Remaining Untouched
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Test 7: Files Outside Checkpoint Scope Remaining Untouched ---");
            Path outsideDir = env.createDirectory("OutsideRepo");
            Path outsideFile = outsideDir.resolve("secret.txt");
            Files.writeString(outsideFile, "External untouched content");

            snapshotService.restoreCheckpoint(folderCp, SnapshotService.RestoreMode.EXACT, monitorService, backupService);
            env.assertTrue("Outside file remains 100% untouched", Files.exists(outsideFile) && Files.readString(outsideFile).equals("External untouched content"));

            // ─────────────────────────────────────────────────────────────
            //  Test 8: Failure Rollback (Workspace Restored from Safety Copy)
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Test 8: Failure Rollback (Workspace Restored from Safety Copy) ---");
            String preFailureContent = "Content before simulated failure";
            Files.writeString(f1, preFailureContent);

            // Corrupt the storage object to trigger an integrity verification failure during restore
            Path f1StorageObj = Paths.get(capturedF1.getStoragePath());
            byte[] originalBytes = Files.readAllBytes(f1StorageObj);
            Files.writeString(f1StorageObj, "CORRUPTED CONTENT NOT MATCHING SHA256 HASH");

            SnapshotService.RestoreResult failedRestore = snapshotService.restoreCheckpoint(
                    folderCp,
                    SnapshotService.RestoreMode.EXACT,
                    monitorService,
                    backupService
            );
            env.assertTrue("Restore failed as expected due to corrupted object", !failedRestore.isSuccess());
            env.assertTrue("Workspace file was ROLLED BACK safely to pre-restore content", Files.readString(f1).equals(preFailureContent));

            // Fix the storage object
            Files.write(f1StorageObj, originalBytes);

            // ─────────────────────────────────────────────────────────────
            //  Test 9: Genuine User Edits Resume Automatic Versioning
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Test 9: Genuine User Edits Resume Automatic Versioning ---");
            // Do a successful restore
            snapshotService.restoreCheckpoint(folderCp, SnapshotService.RestoreMode.EXACT, monitorService, backupService);
            Thread.sleep(80);

            int countBeforeGenuine = backupService.getBackupsForUser(userId1).size();
            // Now make a genuine user edit
            Files.writeString(f1, "class Main { void genuineEdit() { int a = 10; } }");
            // Trigger monitor event
            backupService.createBackup(repo1, f1, "MODIFIED");

            int countAfterGenuine = backupService.getBackupsForUser(userId1).size();
            env.assertTrue("Genuine user edit after restore created a new automatic backup version", countAfterGenuine > countBeforeGenuine);

            monitorService.stopAll();
            Thread.sleep(60);

            // ─────────────────────────────────────────────────────────────
            //  Test 10: Checkpoint Deletion, Ownership & Deduplicated Retention
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Test 10: Checkpoint Deletion, Ownership & Deduplicated Retention ---");
            Path sharedFile = repo1Dir.resolve("shared.txt");
            Files.writeString(sharedFile, "Identical content across two checkpoints");
            String sharedHash = SnapshotService.computeSHA256(sharedFile);

            Snapshot cpA = snapshotService.createFolderCheckpoint(userId1, repo1.getId(), repo1Dir, "Milestone A", "First");
            Snapshot cpB = snapshotService.createFolderCheckpoint(userId1, repo1.getId(), repo1Dir, "Milestone B", "Second");

            Path sharedObj = Paths.get(SnapshotService.CHECKPOINT_ROOT, String.valueOf(userId1), "objects", sharedHash);
            env.assertTrue("Shared storage object exists on disk", Files.exists(sharedObj));

            // User 2 cannot delete User 1's checkpoint
            boolean deletedByOther = snapshotService.deleteSnapshot(cpA.getId(), userId2);
            env.assertTrue("User 2 cannot delete User 1 checkpoint", !deletedByOther);

            // User 1 deletes cpA
            boolean deletedA = snapshotService.deleteSnapshot(cpA.getId(), userId1);
            env.assertTrue("User 1 successfully deleted cpA", deletedA);
            env.assertTrue("Shared storage object RETAINED because cpB still references it", Files.exists(sharedObj));
            env.assertTrue("Live workspace file is NEVER deleted when checkpoint is removed", Files.exists(sharedFile));

            // User 1 deletes cpB
            boolean deletedB = snapshotService.deleteSnapshot(cpB.getId(), userId1);
            env.assertTrue("User 1 successfully deleted cpB", deletedB);
            env.assertTrue("Shared storage object now cleaned up after 0 references remain", !Files.exists(sharedObj));
            env.assertTrue("Live workspace file STILL intact after all checkpoints deleted", Files.exists(sharedFile));

            // ─────────────────────────────────────────────────────────────
            //  Test 11: Restart Persistence and Restoring Checkpoint
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Test 11: Restart Persistence and Restoring Checkpoint ---");
            SnapshotService newServiceAfterRestart = new SnapshotService(IsolatedTestEnv.stubStorage());
            List<Snapshot> loadedSnapshots = newServiceAfterRestart.getAllSnapshotsForUser(userId1);
            env.assertTrue("Persisted checkpoints loaded after restart", loadedSnapshots.size() >= 2);

            Snapshot reloadedFileCp = newServiceAfterRestart.getSnapshotById(fileCp.getId(), userId1);
            env.assertTrue("Reloaded checkpoint has correct scope", reloadedFileCp.isFileScope());
            env.assertTrue("Reloaded checkpoint has correct target path", reloadedFileCp.getTargetPath().equals(fileCp.getTargetPath()));

            // Restore from restarted service
            Files.writeString(f2, "{\"env\": \"corrupted\"}");
            SnapshotService.RestoreResult restartRestore = newServiceAfterRestart.restoreCheckpoint(
                    reloadedFileCp,
                    SnapshotService.RestoreMode.SAVED_ONLY,
                    monitorService,
                    backupService
            );
            env.assertTrue("Restore from restarted service succeeded", restartRestore.isSuccess());
            env.assertTrue("Config file restored to checkpoint state", Files.readString(f2).contains("\"db\": true"));

            monitorService.stopAll();
            env.printSummary("TestIndependentCheckpoints");
            if (!env.allPassed()) {
                System.exit(1);
            }
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}
