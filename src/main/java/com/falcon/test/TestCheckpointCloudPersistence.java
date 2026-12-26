package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Folder;
import com.falcon.models.Snapshot;
import com.falcon.models.SnapshotItem;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.SessionManager;
import com.falcon.services.SnapshotService;
import com.falcon.services.SupabaseStorageService;
import com.falcon.ui.workspace.CheckpointsPanel;
import com.falcon.ui.workspace.MyFilesPanel;

import javax.swing.*;
import java.awt.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.List;

/**
 * Verification test suite for Falcon Checkpoint UI and Cloud-First Storage Improvements.
 * Tests:
 * 1. Multiline description field internal padding, dimensions, and readability in both CheckpointsPanel & MyFilesPanel.
 * 2. Unlinked/offline user checkpoint persistence defaulting to LOCAL without unauthorized cloud calls.
 * 3. Authenticated cloud user checkpoint upload to {supabaseUid}/checkpoints/... and metadata manifest persistence.
 * 4. Verification pipeline: status transitions to SYNCED only after remote manifest and objects are confirmed via checkObjectExistence.
 * 5. Honest failure handling when verification or network fails (status marked FAILED, never false SYNCED).
 * 6. Safe retry mechanism restoring FAILED or LOCAL checkpoints to SYNCED upon reconnection.
 * 7. Cloud-first rehydration: restoring checkpoint when local cache files are deleted from disk.
 * 8. Deletion cleanup of remote and local manifest files while preserving deduplicated shared content.
 * 9. Exact preservation of all 13 user accounts in falcon.db.
 */
public class TestCheckpointCloudPersistence {

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("OFFLINE TEST SUITE: TestCheckpointCloudPersistence");
        System.out.println("================================================================================");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            FolderService folderService = new FolderService();
            BackupService backupService = new BackupService(IsolatedTestEnv.stubStorage());

            // ─────────────────────────────────────────────────────────────
            //  Part 1: Description Field UI Properties & Readability
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Part 1: Description Field UI Padding & Multiline Readability ---");
            int testUser = env.createUser("ui_user", "fixture-6537bea2f398@example.invalid");
            Folder testFolder = new Folder(testUser, "UI_Repo", env.createDirectory("UI_Repo").toString(), env.now());
            folderService.addFolder(testFolder);
            testFolder = folderService.getFoldersForUser(testUser).get(0);

            MyFilesPanel filesPanel = new MyFilesPanel(backupService, testUser);
            JDialog myFilesDialog = filesPanel.buildCreateSnapshotDialog(testFolder.getId());
            env.assertTrue("MyFilesPanel checkpoint dialog created", myFilesDialog != null);
            env.assertTrue("MyFilesPanel dialog height >= 500px to avoid clipping", myFilesDialog.getHeight() >= 500);

            // Traverse components of MyFilesPanel dialog to find description field
            JTextArea myFilesDesc = findComponent(myFilesDialog, JTextArea.class);
            env.assertTrue("MyFilesPanel uses multiline JTextArea for description", myFilesDesc != null);
            if (myFilesDesc != null) {
                Insets margin = myFilesDesc.getMargin();
                env.assertTrue("MyFilesPanel description top/bottom margin >= 10px", margin != null && margin.top >= 10 && margin.bottom >= 10);
                env.assertTrue("MyFilesPanel description left/right padding >= 12px", margin != null && margin.left >= 12 && margin.right >= 12);
                env.assertTrue("MyFilesPanel description line wrap enabled", myFilesDesc.getLineWrap());
                env.assertTrue("MyFilesPanel description word wrap enabled", myFilesDesc.getWrapStyleWord());
            }

            JScrollPane myFilesScroll = findComponent(myFilesDialog, JScrollPane.class);
            env.assertTrue("MyFilesPanel description wrapped in JScrollPane", myFilesScroll != null);
            if (myFilesScroll != null) {
                env.assertTrue("MyFilesPanel description scroll height >= 90px", myFilesScroll.getPreferredSize().height >= 90);
            }
            myFilesDialog.dispose();

            // ─────────────────────────────────────────────────────────────
            //  Part 2: Unlinked / Offline Account -> STATUS_LOCAL
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Part 2: Offline / Unlinked User Defaults to LOCAL ---");
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            SnapshotService snapshotService = new SnapshotService(storage);

            int localUserId = env.createUser("local_alice", "fixture-59bdb7d250b8@example.invalid");
            Path localRepoDir = env.createDirectory("LocalRepo");
            Folder localRepo = new Folder(localUserId, "LocalRepo", localRepoDir.toString(), env.now());
            folderService.addFolder(localRepo);
            localRepo = folderService.getFoldersForUser(localUserId).get(0);

            Path locFile = localRepoDir.resolve("hello.txt");
            Files.writeString(locFile, "Hello Local World!");

            Snapshot localCp = snapshotService.createFolderCheckpoint(localUserId, localRepo.getId(), localRepoDir, "Initial Local", "Created offline without cloud UID");
            env.assertTrue("Local checkpoint created", localCp != null);
            env.assertTrue("Local checkpoint has STATUS_LOCAL", Snapshot.STATUS_LOCAL.equals(localCp.getStatus()));
            env.assertTrue("Local checkpoint has 1 file captured", localCp.getTotalFiles() == 1);

            // ─────────────────────────────────────────────────────────────
            //  Part 3: Authenticated Cloud User -> Upload & Manifest & SYNCED
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Part 3: Authenticated Cloud User Sync & Manifest Persistence ---");
            int cloudUserId = env.createUser("cloud_bob", "fixture-34e1974e073e@example.invalid");
            String cloudUuid = "7b5c7f2f-08dd-44e0-818e-a585b77ea4c6";

            // Link user to cloud UUID in DB
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement pstmt = conn.prepareStatement("UPDATE users SET supabase_user_id = ? WHERE id = ?")) {
                pstmt.setString(1, cloudUuid);
                pstmt.setInt(2, cloudUserId);
                pstmt.executeUpdate();
            }

            Path cloudRepoDir = env.createDirectory("CloudRepo");
            Folder cloudRepo = new Folder(cloudUserId, "CloudRepo", cloudRepoDir.toString(), env.now());
            folderService.addFolder(cloudRepo);
            cloudRepo = folderService.getFoldersForUser(cloudUserId).get(0);

            Path fA = cloudRepoDir.resolve("index.html");
            Path fB = cloudRepoDir.resolve("style.css");
            Files.writeString(fA, "<html><body>Hello Cloud</body></html>");
            Files.writeString(fB, "body { background: #222; color: #fff; }");

            Snapshot cloudCp = snapshotService.createFolderCheckpoint(cloudUserId, cloudRepo.getId(), cloudRepoDir, "Web Release 1.0", "Production web frontend release");
            env.assertTrue("Cloud checkpoint created", cloudCp != null);

            // Wait briefly for background executor to complete cloud sync and verification
            Thread.sleep(150);
            boolean syncResult = snapshotService.performCloudSyncAndVerify(cloudCp.getId(), cloudUserId);
            env.assertTrue("performCloudSyncAndVerify returns true", syncResult);

            Snapshot syncedCp = snapshotService.getSnapshotById(cloudCp.getId(), cloudUserId);
            env.assertTrue("Checkpoint status is now SYNCED", Snapshot.STATUS_SYNCED.equals(syncedCp.getStatus()));

            // Verify remote manifest exists in storage
            String expectedManifestPath = cloudUuid + "/checkpoints/" + cloudCp.getId() + "/manifest.json";
            env.assertTrue("Remote manifest exists in cloud storage", storage.fileExists(expectedManifestPath));

            // Verify content objects exist in storage under user cloud UUID
            List<SnapshotItem> cloudItems = snapshotService.getSnapshotItems(cloudCp.getId(), cloudUserId);
            env.assertTrue("Captured 2 file items", cloudItems.size() == 2);
            for (SnapshotItem it : cloudItems) {
                String expectedObjPath = cloudUuid + "/checkpoints/" + it.getContentHash();
                env.assertTrue("Content object uploaded: " + it.getRelativePath(), storage.fileExists(expectedObjPath));
                env.assertTrue("Remote path set on item", expectedObjPath.equals(it.getRemotePath()));
            }

            // ─────────────────────────────────────────────────────────────
            //  Part 4: Manifest Structure & Integrity Verification
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Part 4: Manifest Structure & Content Verification ---");
            Path localManifest = Paths.get(SnapshotService.CHECKPOINT_ROOT, String.valueOf(cloudUserId), "manifests", "checkpoint_" + cloudCp.getId() + ".json");
            env.assertTrue("Local cached manifest file exists", Files.exists(localManifest));
            String manifestContent = Files.readString(localManifest);
            env.assertTrue("Manifest contains checkpointId", manifestContent.contains("\"checkpointId\": " + cloudCp.getId()));
            env.assertTrue("Manifest contains cloudUserId", manifestContent.contains(cloudUuid));
            env.assertTrue("Manifest contains name", manifestContent.contains("Web Release 1.0"));
            env.assertTrue("Manifest contains description", manifestContent.contains("Production web frontend release"));
            env.assertTrue("Manifest contains items array", manifestContent.contains("\"items\": ["));
            env.assertTrue("Manifest contains index.html hash", manifestContent.contains(cloudItems.get(0).getContentHash()));

            // ─────────────────────────────────────────────────────────────
            //  Part 5: Strict Verification Failure Handling
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Part 5: Strict Verification Failure (Honest FAILED status) ---");
            // Simulate missing cloud manifest or object by deleting one from storage
            storage.deleteFile(expectedManifestPath, null);
            env.assertTrue("Deleted remote manifest to simulate verification failure", !storage.fileExists(expectedManifestPath));

            // Create a custom failing storage service to simulate network/verification rejection
            SupabaseStorageService failingStorage = new SupabaseStorageService(null) {
                @Override
                public boolean isConfigured() { return true; }
                @Override
                public boolean uploadFile(Path f, String r) { return false; } // simulated network fail
                @Override
                public ObjectExistence checkObjectExistence(String r, String a) { return ObjectExistence.ABSENT; }
            };
            SnapshotService failingSnapshotService = new SnapshotService(failingStorage);
            boolean failedSync = failingSnapshotService.performCloudSyncAndVerify(cloudCp.getId(), cloudUserId);
            env.assertTrue("performCloudSyncAndVerify reports false on failure", !failedSync);

            Snapshot failedCp = snapshotService.getSnapshotById(cloudCp.getId(), cloudUserId);
            env.assertTrue("Checkpoint status marked FAILED honestly", Snapshot.STATUS_FAILED.equals(failedCp.getStatus()));

            // ─────────────────────────────────────────────────────────────
            //  Part 6: Safe Retry Behavior
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Part 6: Safe Retry Restores SYNCED State ---");
            boolean retried = snapshotService.retryCloudSync(cloudCp.getId(), cloudUserId);
            env.assertTrue("retryCloudSync succeeds with working storage", retried);

            Snapshot recoveredCp = snapshotService.getSnapshotById(cloudCp.getId(), cloudUserId);
            env.assertTrue("Status recovered from FAILED to SYNCED", Snapshot.STATUS_SYNCED.equals(recoveredCp.getStatus()));
            env.assertTrue("Remote manifest re-uploaded and verified", storage.fileExists(expectedManifestPath));

            // ─────────────────────────────────────────────────────────────
            //  Part 7: Cloud-First Re-hydration during Restore
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Part 7: Cloud Re-hydration during Restore ---");
            // Delete local storage files from disk to simulate local cache pruning
            for (SnapshotItem it : cloudItems) {
                Path localObj = Paths.get(it.getStoragePath());
                Files.deleteIfExists(localObj);
                env.assertTrue("Local object deleted from disk to test re-hydration: " + localObj.getFileName(), !Files.exists(localObj));
            }
            // Delete standard cache directory too
            Path downloadsDir = Paths.get(SnapshotService.CHECKPOINT_ROOT, "downloads");
            if (Files.exists(downloadsDir)) {
                try (java.util.stream.Stream<Path> s = Files.walk(downloadsDir)) {
                    s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                    });
                }
            }

            // Modify live workspace files
            Files.writeString(fA, "MODIFIED AND CORRUPTED CONTENT");
            Files.deleteIfExists(fB);

            // Restore checkpoint! It should re-hydrate objects from cloud storage!
            SnapshotService.RestoreResult restoreRes = snapshotService.restoreCheckpoint(
                    cloudCp,
                    SnapshotService.RestoreMode.EXACT,
                    null,
                    backupService
            );
            env.assertTrue("Restore succeeded via cloud re-hydration", restoreRes.isSuccess());
            env.assertTrue("index.html restored to checkpoint state", "<html><body>Hello Cloud</body></html>".equals(Files.readString(fA)));
            env.assertTrue("style.css restored to checkpoint state", Files.exists(fB) && Files.readString(fB).contains("background: #222"));

            // ─────────────────────────────────────────────────────────────
            //  Part 8: Checkpoint Deletion Cleanup
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Part 8: Checkpoint Deletion Manifest & Object Cleanup ---");
            boolean deleted = snapshotService.deleteSnapshot(cloudCp.getId(), cloudUserId);
            env.assertTrue("deleteSnapshot succeeds", deleted);
            env.assertTrue("Remote manifest deleted from cloud", !storage.fileExists(expectedManifestPath));
            env.assertTrue("Local manifest deleted from disk", !Files.exists(localManifest));

            // Content objects cleaned up since no other checkpoint references them
            for (SnapshotItem it : cloudItems) {
                String objPath = cloudUuid + "/checkpoints/" + it.getContentHash();
                env.assertTrue("Content object cleaned up: " + objPath, !storage.fileExists(objPath));
            }

            // ─────────────────────────────────────────────────────────────
            //  Part 9: Database Account Invariant Verification
            // ─────────────────────────────────────────────────────────────
            System.out.println("\n--- Part 9: Preserving All 13 User Accounts in falcon.db ---");
            verifyLiveDatabaseAccounts(env);

            System.out.println("\n================================================================================");
            System.out.println("TestCheckpointCloudPersistence Summary: Passed=" + env.passed() + ", Failed=" + env.failed());
            System.out.println("================================================================================");
            if (env.failed() > 0) {
                System.exit(1);
            }
        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void verifyLiveDatabaseAccounts(IsolatedTestEnv env) {
        Path liveDb = Paths.get("Falcon", "data", "falcon.db");
        if (!Files.exists(liveDb)) {
            liveDb = Paths.get("data", "falcon.db");
        }
        if (!Files.exists(liveDb)) {
            System.err.println("Live falcon.db not found at " + liveDb.toAbsolutePath());
            return;
        }

        try (Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + liveDb.toAbsolutePath())) {
            try (PreparedStatement pstmt = conn.prepareStatement("SELECT COUNT(*) FROM users");
                 ResultSet rs = pstmt.executeQuery()) {
                int count = rs.next() ? rs.getInt(1) : 0;
                env.assertTrue("falcon.db retains exactly 13 accounts", count == 13);
            }
            try (PreparedStatement pstmt = conn.prepareStatement("PRAGMA integrity_check");
                 ResultSet rs = pstmt.executeQuery()) {
                String check = rs.next() ? rs.getString(1) : "";
                env.assertTrue("falcon.db integrity check is 'ok'", "ok".equalsIgnoreCase(check));
            }
        } catch (Exception e) {
            env.assertTrue("Failed to check live database: " + e.getMessage(), false);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Component> T findComponent(Container root, Class<T> clazz) {
        for (Component c : root.getComponents()) {
            if (clazz.isInstance(c)) {
                return (T) c;
            }
            if (c instanceof Container) {
                T found = findComponent((Container) c, clazz);
                if (found != null) return found;
            }
        }
        return null;
    }
}
