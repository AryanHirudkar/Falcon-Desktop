package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;
import com.falcon.services.SessionManager;
import com.falcon.services.UserService;

import java.nio.file.Files;
import java.nio.file.Path;
import com.falcon.components.buttons.FalconButton;
import com.falcon.ui.workspace.MyFilesPanel;

import javax.swing.*;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public class TestRestoreAndRemoveImprovements {

    public static void main(String[] args) throws Exception {
        System.out.println("Starting TestRestoreAndRemoveImprovements (offline)...");
        int exitCode = 0;
        IsolatedTestEnv env = IsolatedTestEnv.create();
        try {
            test01RestoreV1FromV3KeepsExactlyThreeVersionsAndMarksV1Active(env);
            test02RestoringExistingVersionCreatesNoNewContentVersion(env);
            test03VersionMetadataRemainsStrictlyUnchangedAfterRestore(env);
            test04FailedRestorePreservesWorkingFileAndActiveState(env);
            test05RemovingV2LeavesV1AndV3Intact(env);
            test06PinnedVersionRemovalRequiresConfirmation(env);
            test07LastRecoverableVersionCannotBeRemoved(env);
            test08CloudDeletionFailureRetainsMetadataAndReportsError(env);
            test09ActiveVersionCannotBeRemoved(env);
            test10UnauthorizedUserCannotRemoveVersion(env);
            test11PendingDebounceDoesNotDuplicateAndSubsequentEditsDebounce(env);
            test12PinnedVersionsSortAboveUnpinnedRegardlessOfCreationDate(env);
            test13ActiveAndLatestIndicatorsPreservedWithinGroups(env);
            test14PinningOrUnpinningUpdatesOrderDynamically(env);
            test15RemoveActionAvailabilityAndUIExplanation(env);
            test16RefreshAfterRemovalAndPinning(env);
            testAutomaticRetentionKeepsCloudAndMetadataInSync(env);

            env.printSummary("TestRestoreAndRemoveImprovements");
            if (!env.allPassed()) {
                exitCode = 1;
            } else {
                System.out.println("All Restore and Remove Improvement tests passed successfully.");
            }
        } finally {
            SessionManager.resetToDefaultSessionFile();
            env.close();
        }
        System.exit(exitCode);
    }

    private static Folder addFolder(IsolatedTestEnv env, int userId, String name, Path dir) throws java.sql.SQLException {
        String owner = new UserService().findById(userId).getSupabaseUserId();
        if (owner != null) {
            SessionManager.useSessionFile(env.root().resolve("remove-test.session").toString());
            SessionManager.createSession(userId, owner, "in-memory-storage-token", "fixture-refresh-token");
        }
        FolderService folderService = new FolderService();
        folderService.addFolder(new Folder(userId, name, dir.toString(), env.now()));
        return folderService.getFoldersForUser(userId).stream()
            .filter(f -> name.equals(f.getFolderName()))
            .findFirst()
            .orElseThrow();
    }

    private static void testAutomaticRetentionKeepsCloudAndMetadataInSync(IsolatedTestEnv env) throws Exception {
        class RetentionStorage extends IsolatedTestEnv.InMemoryStorage {
            boolean rejectUpload;
            boolean rejectDelete;
            boolean acknowledgeWithoutDeleting;
            int deletions;

            @Override public boolean uploadBackupObject(Path localFile, String remotePath, String accessToken) {
                return !rejectUpload && super.uploadBackupObject(localFile, remotePath, accessToken);
            }

            @Override public boolean deleteFile(String remotePath, String token) {
                deletions++;
                if (acknowledgeWithoutDeleting) return true;
                return !rejectDelete && super.deleteFile(remotePath, token);
            }
        }
        var storage = new RetentionStorage();
        var service = new BackupService(storage);
        try {
            int owner = env.createUser("retention_owner", "fixture-e2bb5db47300@example.invalid");
            String cloudId = "55555555-1111-4111-8111-111111111111";
            new UserService().updateSupabaseUserId(owner, cloudId);
            Folder folder = addFolder(env, owner, "Retention fixture", env.createDirectory("retention-fixture"));
            Path file = Path.of(folder.getFolderPath()).resolve("versioned.txt");
            int limit = com.falcon.models.PlanLimits.FREE_MAX_VERSIONS;
            for (int version = 1; version <= limit; version++) {
                Files.writeString(file, "version " + version);
                env.assertTrue("Retention fixture upload succeeds",
                        service.createBackup(folder, file, "MODIFIED").get(5, TimeUnit.SECONDS));
            }
            List<Backup> atLimit = service.getBackupsForFile(folder.getId(), file.toString());
            Backup pinned = atLimit.getLast();
            Backup oldestUnpinned = atLimit.get(atLimit.size() - 2);
            env.assertTrue("Oldest version can be pinned", service.setBackupPinned(pinned.getId(), owner, true));

            storage.rejectUpload = true;
            Files.writeString(file, "failed upload at the limit");
            env.assertTrue("A failed upload at the limit does not prune previous cloud versions",
                    !service.createBackup(folder, file, "MODIFIED").get(5, TimeUnit.SECONDS)
                    && storage.deletions == 0 && storage.fileExists(oldestUnpinned.getRemotePath(), null));

            storage.rejectDelete = true;
            env.assertTrue("Automatic deletion failure retains the oldest eligible object and SQLite row",
                    service.pruneOldVersions(folder.getId(), file.toString(), limit) == 0
                    && storage.fileExists(oldestUnpinned.getRemotePath(), null)
                    && service.getBackupsForFile(folder.getId(), file.toString()).stream()
                        .anyMatch(b -> b.getId() == oldestUnpinned.getId()));
            storage.rejectDelete = false;
            storage.acknowledgeWithoutDeleting = true;
            env.assertTrue("A delete acknowledgement does not discard metadata while the object still exists",
                    service.pruneOldVersions(folder.getId(), file.toString(), limit) == 0
                    && service.getBackupsForFile(folder.getId(), file.toString()).stream()
                        .anyMatch(b -> b.getId() == oldestUnpinned.getId()));
            storage.acknowledgeWithoutDeleting = false;

            int attempts = storage.deletions;
            SessionManager.createSession(owner, "55555555-2222-4222-8222-222222222222", "fixture-token", "fixture-refresh");
            env.assertTrue("A mismatched cloud session cannot prune the owner's versions",
                    service.pruneOldVersions(folder.getId(), file.toString(), limit) == 0 && storage.deletions == attempts);

            SessionManager.createSession(owner, cloudId, "fixture-token", "fixture-refresh");
            storage.rejectUpload = false;
            Files.writeString(file, "successful upload after recovery");
            env.assertTrue("Upload recovery finishes retention and saves the new version",
                    service.createBackup(folder, file, "MODIFIED").get(5, TimeUnit.SECONDS));
            List<Backup> retained = service.getBackupsForFile(folder.getId(), file.toString());
            env.assertTrue("Successful pruning removes the old cloud object and SQLite row",
                    !storage.fileExists(oldestUnpinned.getRemotePath(), null) && retained.size() == limit
                    && retained.stream().noneMatch(b -> b.getId() == oldestUnpinned.getId()));
            env.assertTrue("Automatic retention preserves pinned cloud versions",
                    storage.fileExists(pinned.getRemotePath(), null)
                    && retained.stream().anyMatch(b -> b.getId() == pinned.getId() && b.isPinned()));
        } finally {
            service.shutdown();
        }
    }

    /**
     * Requirement 1 & 2: Restoring V1 from V3 keeps exactly three versions and marks V1 active;
     * creating no V4 or RESTORE_BACKUP row.
     */
    private static void test01RestoreV1FromV3KeepsExactlyThreeVersionsAndMarksV1Active(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_test01", "fixture-f86523da731f@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000101";
            new UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("RR01Folder");
            Folder folder = addFolder(env, userId, "RR01Folder", dir);
            Path liveFile = dir.resolve("document.txt");

            // Version 1
            Files.writeString(liveFile, "V1_ALPHA_DATA");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            // Version 2
            Files.writeString(liveFile, "V2_BETA_DATA");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            // Version 3
            Files.writeString(liveFile, "V3_GAMMA_DATA");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> before = backupService.getBackupsForUser(userId);
            env.assertTrue("Test01 initial version count is exactly 3", before.size() == 3);

            Backup v1 = before.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();
            Backup v3 = before.stream().filter(b -> b.getVersion() == 3).findFirst().orElseThrow();
            env.assertTrue("Test01 V3 is initial active version", backupService.isActiveVersion(v3));

            // Restore V1
            boolean restored = backupService.restoreBackup(v1);
            env.assertTrue("Test01 restoreBackup(v1) returns true", restored);

            // Verify live working file content is V1
            String liveContent = Files.readString(liveFile);
            env.assertTrue("Test01 live file content restored to V1", "V1_ALPHA_DATA".equals(liveContent));

            // Query SQLite after restore
            List<Backup> after = backupService.getBackupsForUser(userId);
            env.assertTrue("Test01 version count remains strictly 3 after restore (no V4 created)", after.size() == 3);
            env.assertTrue("Test01 no RESTORE_BACKUP event created",
                after.stream().noneMatch(b -> "RESTORE_BACKUP".equals(b.getEventType())));

            Backup v1After = after.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();
            Backup v2After = after.stream().filter(b -> b.getVersion() == 2).findFirst().orElseThrow();
            Backup v3After = after.stream().filter(b -> b.getVersion() == 3).findFirst().orElseThrow();

            env.assertTrue("Test01 V1 is marked active in database", v1After.isActive());
            env.assertTrue("Test01 isActiveVersion(v1) is true", backupService.isActiveVersion(v1After));
            env.assertTrue("Test01 V2 is NOT marked active", !v2After.isActive());
            env.assertTrue("Test01 V3 is NOT marked active", !v3After.isActive());
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Requirement 2: Restoring an existing version creates no new content version or duplicate upload.
     */
    private static void test02RestoringExistingVersionCreatesNoNewContentVersion(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.TrackingStorage storage = IsolatedTestEnv.trackingStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_test02", "fixture-08302c5bbc61@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000102";
            new UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("RR02Folder");
            Folder folder = addFolder(env, userId, "RR02Folder", dir);
            Path liveFile = dir.resolve("report.txt");

            Files.writeString(liveFile, "V1_CONTENT");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V2_CONTENT");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> initial = backupService.getBackupsForUser(userId);
            env.assertTrue("Test02 initial count is 2", initial.size() == 2);

            Backup v1 = initial.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();

            // Clear any staged files in tracking storage
            boolean restored = backupService.restoreBackup(v1);
            env.assertTrue("Test02 restore succeeded", restored);

            List<Backup> after = backupService.getBackupsForUser(userId);
            env.assertTrue("Test02 exactly 2 versions remain", after.size() == 2);
            env.assertTrue("Test02 no version 3 created", after.stream().noneMatch(b -> b.getVersion() == 3));
            env.assertTrue("Test02 no version has RESTORE_BACKUP event type",
                after.stream().noneMatch(b -> "RESTORE_BACKUP".equals(b.getEventType())));
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Requirement 3: Version IDs, timestamps, hashes, and storage paths remain strictly unchanged.
     */
    private static void test03VersionMetadataRemainsStrictlyUnchangedAfterRestore(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_test03", "fixture-0e4169997f82@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000103";
            new UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("RR03Folder");
            Folder folder = addFolder(env, userId, "RR03Folder", dir);
            Path liveFile = dir.resolve("metadata_check.txt");

            Files.writeString(liveFile, "INITIAL_V1");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "INITIAL_V2");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> before = backupService.getBackupsForUser(userId);
            Backup v1Before = before.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();
            Backup v2Before = before.stream().filter(b -> b.getVersion() == 2).findFirst().orElseThrow();

            int v1Id = v1Before.getId();
            String v1CreatedAt = v1Before.getCreatedAt();
            String v1RemotePath = v1Before.getRemotePath();
            String v1BackupPath = v1Before.getBackupPath();

            int v2Id = v2Before.getId();
            String v2CreatedAt = v2Before.getCreatedAt();
            String v2RemotePath = v2Before.getRemotePath();
            String v2BackupPath = v2Before.getBackupPath();

            // Perform restore of V1
            backupService.restoreBackup(v1Before);

            List<Backup> after = backupService.getBackupsForUser(userId);
            Backup v1After = after.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();
            Backup v2After = after.stream().filter(b -> b.getVersion() == 2).findFirst().orElseThrow();

            env.assertTrue("Test03 V1 ID unchanged", v1After.getId() == v1Id);
            env.assertTrue("Test03 V1 createdAt unchanged", v1CreatedAt != null && v1CreatedAt.equals(v1After.getCreatedAt()));
            env.assertTrue("Test03 V1 remotePath unchanged", v1RemotePath != null && v1RemotePath.equals(v1After.getRemotePath()));
            env.assertTrue("Test03 V1 backupPath unchanged", (v1BackupPath == null && v1After.getBackupPath() == null) ||
                (v1BackupPath != null && v1BackupPath.equals(v1After.getBackupPath())));

            env.assertTrue("Test03 V2 ID unchanged", v2After.getId() == v2Id);
            env.assertTrue("Test03 V2 createdAt unchanged", v2CreatedAt != null && v2CreatedAt.equals(v2After.getCreatedAt()));
            env.assertTrue("Test03 V2 remotePath unchanged", v2RemotePath != null && v2RemotePath.equals(v2After.getRemotePath()));
            env.assertTrue("Test03 V2 backupPath unchanged", (v2BackupPath == null && v2After.getBackupPath() == null) ||
                (v2BackupPath != null && v2BackupPath.equals(v2After.getBackupPath())));
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Requirement 4: Failed restore preserves previous working file and active-version state.
     */
    private static void test04FailedRestorePreservesWorkingFileAndActiveState(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.TrackingStorage storage = IsolatedTestEnv.trackingStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_test04", "fixture-4d03d57b4312@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000104";
            new UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("RR04Folder");
            Folder folder = addFolder(env, userId, "RR04Folder", dir);
            Path liveFile = dir.resolve("working.txt");

            Files.writeString(liveFile, "V1_SOURCE");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V2_WORKING_CURRENT");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> list = backupService.getBackupsForUser(userId);
            Backup v1 = list.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();
            Backup v2 = list.stream().filter(b -> b.getVersion() == 2).findFirst().orElseThrow();

            env.assertTrue("Test04 initial active is V2", backupService.isActiveVersion(v2));

            // Force storage download failure
            storage.failNextDownloads("Simulated network timeout during restore download");

            boolean restored = backupService.restoreBackup(v1);
            env.assertTrue("Test04 restore fails when download fails", !restored);
            env.assertTrue("Test04 failure stage recorded",
                backupService.getLastRestoreFailureStage() == BackupService.RestoreFailureStage.CLOUD_DOWNLOAD_FAILED);

            // Verify live working file remains untouched
            String liveContent = Files.readString(liveFile);
            env.assertTrue("Test04 working file preserved exactly as V2", "V2_WORKING_CURRENT".equals(liveContent));

            // Verify active version is STILL V2, not corrupted or changed to V1
            List<Backup> after = backupService.getBackupsForUser(userId);
            Backup v1After = after.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();
            Backup v2After = after.stream().filter(b -> b.getVersion() == 2).findFirst().orElseThrow();
            env.assertTrue("Test04 V2 remains active version", v2After.isActive() && backupService.isActiveVersion(v2After));
            env.assertTrue("Test04 V1 is NOT active version", !v1After.isActive());
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Requirement 5: Removing V2 leaves V1 and V3 intact.
     */
    private static void test05RemovingV2LeavesV1AndV3Intact(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_test05", "fixture-6fcd1ad5ea11@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000105";
            new UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("RR05Folder");
            Folder folder = addFolder(env, userId, "RR05Folder", dir);
            Path liveFile = dir.resolve("delete_mid.txt");

            Files.writeString(liveFile, "V1_DATA");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V2_DATA_TO_REMOVE");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V3_DATA");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> before = backupService.getBackupsForUser(userId);
            env.assertTrue("Test05 initial 3 versions present", before.size() == 3);

            Backup v2 = before.stream().filter(b -> b.getVersion() == 2).findFirst().orElseThrow();
            String v2Remote = v2.getRemotePath();
            env.assertTrue("Test05 V2 remote path exists in storage before removal", storage.fileExists(v2Remote, null));

            // Remove V2 (V3 is active, so removing non-active V2 is allowed)
            boolean removed = backupService.removeVersion(v2, userId, false);
            env.assertTrue("Test05 removeVersion(v2) returns true", removed);

            // Verify V2 cloud object deleted
            env.assertTrue("Test05 V2 remote object deleted from storage", !storage.fileExists(v2Remote, null));

            // Query database
            List<Backup> after = backupService.getBackupsForUser(userId);
            env.assertTrue("Test05 exactly 2 versions remain in database", after.size() == 2);
            env.assertTrue("Test05 V2 is no longer in database", after.stream().noneMatch(b -> b.getVersion() == 2));

            Backup v1After = after.stream().filter(b -> b.getVersion() == 1).findFirst().orElse(null);
            Backup v3After = after.stream().filter(b -> b.getVersion() == 3).findFirst().orElse(null);

            env.assertTrue("Test05 V1 remains in database", v1After != null);
            env.assertTrue("Test05 V3 remains in database", v3After != null);
            env.assertTrue("Test05 V1 cloud object remains in storage", storage.fileExists(v1After.getRemotePath(), null));
            env.assertTrue("Test05 V3 cloud object remains in storage", storage.fileExists(v3After.getRemotePath(), null));
            env.assertTrue("Test05 V3 is still active version", backupService.isActiveVersion(v3After));
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Requirement 6: Pinned-version removal follows confirmation rule (cannot delete without forceUnpin).
     */
    private static void test06PinnedVersionRemovalRequiresConfirmation(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_test06", "fixture-22779474bb97@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000106";
            new UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("RR06Folder");
            Folder folder = addFolder(env, userId, "RR06Folder", dir);
            Path liveFile = dir.resolve("pin_test.txt");

            Files.writeString(liveFile, "V1_DATA");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V2_PINNED_DATA");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V3_ACTIVE_DATA");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> before = backupService.getBackupsForUser(userId);
            Backup v2 = before.stream().filter(b -> b.getVersion() == 2).findFirst().orElseThrow();

            // Pin V2
            boolean pinned = backupService.setBackupPinned(v2.getId(), userId, true);
            env.assertTrue("Test06 V2 successfully pinned", pinned);
            v2.setPinned(true);

            // Attempt 1: Remove without forceUnpin (simulates unconfirmed action) -> MUST FAIL
            boolean removedNoForce = backupService.removeVersion(v2, userId, false);
            env.assertTrue("Test06 remove without forceUnpin fails", !removedNoForce);
            env.assertTrue("Test06 failure stage is PINNED_VERSION",
                backupService.getLastRemoveFailureStage() == BackupService.RemoveFailureStage.PINNED_VERSION);
            env.assertTrue("Test06 failure reason mentions pinned",
                backupService.getLastRemoveFailureReason() != null && backupService.getLastRemoveFailureReason().contains("pinned"));

            // Verify V2 is still present in database and storage
            List<Backup> mid = backupService.getBackupsForUser(userId);
            env.assertTrue("Test06 V2 still present in database after blocked attempt",
                mid.stream().anyMatch(b -> b.getVersion() == 2));
            env.assertTrue("Test06 V2 cloud object still intact in storage",
                storage.fileExists(v2.getRemotePath(), null));

            // Attempt 2: Remove with forceUnpin=true (simulates explicit confirmation) -> MUST SUCCEED
            boolean removedConfirmed = backupService.removeVersion(v2, userId, true);
            env.assertTrue("Test06 remove with forceUnpin succeeds", removedConfirmed);

            List<Backup> after = backupService.getBackupsForUser(userId);
            env.assertTrue("Test06 V2 removed after explicit confirmation",
                after.stream().noneMatch(b -> b.getVersion() == 2));
            env.assertTrue("Test06 V2 cloud object deleted from storage",
                !storage.fileExists(v2.getRemotePath(), null));
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Requirement 7: Last recoverable version cannot be accidentally removed.
     */
    private static void test07LastRecoverableVersionCannotBeRemoved(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_test07", "fixture-5c2b5ab890c9@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000107";
            new UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("RR07Folder");
            Folder folder = addFolder(env, userId, "RR07Folder", dir);
            Path liveFile = dir.resolve("sole_file.txt");

            Files.writeString(liveFile, "V1_SOLE_DATA");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            List<Backup> list = backupService.getBackupsForUser(userId);
            env.assertTrue("Test07 only 1 backup created", list.size() == 1);
            Backup soleBackup = list.get(0);

            // Attempt removal: blocked because it's both active AND the last recoverable version
            boolean removed = backupService.removeVersion(soleBackup, userId, true);
            env.assertTrue("Test07 sole version removal strictly blocked", !removed);
            env.assertTrue("Test07 failure stage is ACTIVE_VERSION or LAST_RECOVERABLE_VERSION",
                backupService.getLastRemoveFailureStage() == BackupService.RemoveFailureStage.ACTIVE_VERSION ||
                backupService.getLastRemoveFailureStage() == BackupService.RemoveFailureStage.LAST_RECOVERABLE_VERSION);

            // Verify version is still in database and storage
            List<Backup> after = backupService.getBackupsForUser(userId);
            env.assertTrue("Test07 sole version remains intact in database", after.size() == 1);
            env.assertTrue("Test07 sole cloud object remains intact in storage",
                storage.fileExists(soleBackup.getRemotePath(), null));
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Requirement 8: Cloud deletion failures do not falsely report success or discard metadata.
     */
    private static void test08CloudDeletionFailureRetainsMetadataAndReportsError(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.TrackingStorage storage = IsolatedTestEnv.trackingStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_test08", "fixture-924da80aeee4@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000108";
            new UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("RR08Folder");
            Folder folder = addFolder(env, userId, "RR08Folder", dir);
            Path liveFile = dir.resolve("cloud_fail.txt");

            Files.writeString(liveFile, "V1_DATA");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V2_DATA");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V3_ACTIVE");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> before = backupService.getBackupsForUser(userId);
            Backup v2 = before.stream().filter(b -> b.getVersion() == 2).findFirst().orElseThrow();

            // Simulate cloud deletion failure
            storage.failNextDeletions("Simulated 500 internal server error during object deletion");

            boolean removed = backupService.removeVersion(v2, userId, false);
            env.assertTrue("Test08 removeVersion returns false when cloud delete fails", !removed);
            env.assertTrue("Test08 failure stage is CLOUD_DELETE_FAILED",
                backupService.getLastRemoveFailureStage() == BackupService.RemoveFailureStage.CLOUD_DELETE_FAILED);
            env.assertTrue("Test08 failure reason captures storage error",
                backupService.getLastRemoveFailureReason() != null && backupService.getLastRemoveFailureReason().contains("Cloud deletion failed"));

            // Crucial safety check: SQLite row MUST NOT have been deleted
            List<Backup> after = backupService.getBackupsForUser(userId);
            env.assertTrue("Test08 exactly 3 versions still present in database", after.size() == 3);
            Backup v2After = after.stream().filter(b -> b.getVersion() == 2).findFirst().orElse(null);
            env.assertTrue("Test08 V2 metadata preserved in database", v2After != null);
            env.assertTrue("Test08 V2 remote path preserved in database",
                v2After != null && v2.getRemotePath().equals(v2After.getRemotePath()));
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Requirement: Active version protection (cannot remove currently active version).
     */
    private static void test09ActiveVersionCannotBeRemoved(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_test09", "fixture-f82003d307c6@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000109";
            new UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("RR09Folder");
            Folder folder = addFolder(env, userId, "RR09Folder", dir);
            Path liveFile = dir.resolve("active_protect.txt");

            Files.writeString(liveFile, "V1_DATA");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V2_DATA");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> list = backupService.getBackupsForUser(userId);
            Backup v2 = list.stream().filter(b -> b.getVersion() == 2).findFirst().orElseThrow();
            env.assertTrue("Test09 V2 is active", backupService.isActiveVersion(v2));

            // Attempt to remove active version V2
            boolean removed = backupService.removeVersion(v2, userId, true);
            env.assertTrue("Test09 active version removal returns false", !removed);
            env.assertTrue("Test09 failure stage is ACTIVE_VERSION",
                backupService.getLastRemoveFailureStage() == BackupService.RemoveFailureStage.ACTIVE_VERSION);
            env.assertTrue("Test09 failure reason explains active protection",
                backupService.getLastRemoveFailureReason() != null && backupService.getLastRemoveFailureReason().contains("active version"));

            List<Backup> after = backupService.getBackupsForUser(userId);
            env.assertTrue("Test09 V2 still present in database", after.stream().anyMatch(b -> b.getVersion() == 2));
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Requirement: Ownership / Authorization check on version removal.
     */
    private static void test10UnauthorizedUserCannotRemoveVersion(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int ownerId = env.createUser("rr_owner", "fixture-b1bed4772e26@example.invalid");
            int attackerId = env.createUser("rr_attacker", "fixture-8b5db0b925a3@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000110";
            new UserService().updateSupabaseUserId(ownerId, supabaseUid);

            Path dir = env.createDirectory("RR10Folder");
            Folder folder = addFolder(env, ownerId, "RR10Folder", dir);
            Path liveFile = dir.resolve("auth_test.txt");

            Files.writeString(liveFile, "V1_DATA");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V2_DATA");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> list = backupService.getBackupsForUser(ownerId);
            Backup v1 = list.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();

            // Attacker attempts to delete owner's V1
            boolean removed = backupService.removeVersion(v1, attackerId, true);
            env.assertTrue("Test10 unauthorized removal strictly returns false", !removed);
            env.assertTrue("Test10 failure stage is UNAUTHORIZED",
                backupService.getLastRemoveFailureStage() == BackupService.RemoveFailureStage.UNAUTHORIZED);

            List<Backup> after = backupService.getBackupsForUser(ownerId);
            env.assertTrue("Test10 owner's version preserved untouched", after.stream().anyMatch(b -> b.getVersion() == 1));
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Requirement 9: Pending debounce jobs do not create duplicate versions after restore;
     * Subsequent genuine file edits follow 30s debounce & deduplication.
     */
    private static void test11PendingDebounceDoesNotDuplicateAndSubsequentEditsDebounce(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_test11", "fixture-0dbad88509c2@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000111";
            new UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("RR11Folder");
            Folder folder = addFolder(env, userId, "RR11Folder", dir);
            Path liveFile = dir.resolve("debounce_test.txt");

            Files.writeString(liveFile, "V1_INITIAL");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V2_MODIFIED");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> list = backupService.getBackupsForUser(userId);
            Backup v1 = list.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();

            // Perform restore to V1
            boolean restored = backupService.restoreBackup(v1);
            env.assertTrue("Test11 restore returns true", restored);

            // Simulate immediate OS watcher event with restored content (redundant event)
            Future<Boolean> redundantFuture = backupService.createBackup(folder, liveFile, "MODIFIED");
            boolean redundantResult = (redundantFuture != null) ? redundantFuture.get(5, TimeUnit.SECONDS) : false;
            env.assertTrue("Test11 redundant watcher event suppressed after restore", !redundantResult);

            List<Backup> mid = backupService.getBackupsForUser(userId);
            env.assertTrue("Test11 no duplicate version created from post-restore watcher event", mid.size() == 2);

            // Now perform a genuine new modification
            Files.writeString(liveFile, "V3_GENUINE_NEW_EDIT");
            Future<Boolean> genuineFuture = backupService.createBackup(folder, liveFile, "MODIFIED");
            boolean genuineResult = (genuineFuture != null) ? genuineFuture.get(5, TimeUnit.SECONDS) : false;
            env.assertTrue("Test11 genuine post-restore modification succeeds", genuineResult);

            List<Backup> after = backupService.getBackupsForUser(userId);
            env.assertTrue("Test11 exactly 3 versions present after genuine edit", after.size() == 3);
            Backup v3 = after.stream().filter(b -> b.getVersion() == 3).findFirst().orElse(null);
            env.assertTrue("Test11 new version 3 created for genuine edit", v3 != null);
            env.assertTrue("Test11 version 3 is now active", v3 != null && backupService.isActiveVersion(v3));

            // Immediate duplicate edit with identical content is suppressed by deduplication
            Future<Boolean> dupFuture = backupService.createBackup(folder, liveFile, "MODIFIED");
            boolean dupResult = (dupFuture != null) ? dupFuture.get(5, TimeUnit.SECONDS) : false;
            env.assertTrue("Test11 identical content modification deduplicated and suppressed", !dupResult);
            List<Backup> finalBackups = backupService.getBackupsForUser(userId);
            env.assertTrue("Test11 count still exactly 3 after deduplicated edit", finalBackups.size() == 3);
        } finally {
            backupService.shutdown();
        }
    }

    private static <T extends Component> List<T> findComponents(Container container, Class<T> clazz) {
        List<T> result = new ArrayList<>();
        for (Component c : container.getComponents()) {
            if (clazz.isInstance(c)) {
                result.add(clazz.cast(c));
            }
            if (c instanceof Container) {
                result.addAll(findComponents((Container) c, clazz));
            }
        }
        return result;
    }

    /**
     * Requirement 2: Pinned versions must always appear above unpinned versions, regardless of creation date.
     */
    private static void test12PinnedVersionsSortAboveUnpinnedRegardlessOfCreationDate(IsolatedTestEnv env) {
        // Create backups with mixed timestamps and pin statuses:
        // V1: 2026-10-20 10:00:00, unpinned
        // V2: 2026-10-21 11:00:00, pinned
        // V3: 2026-10-22 12:00:00, unpinned, active
        // V4: 2026-10-23 13:00:00, pinned
        Backup v1 = new Backup(1, 10, "doc.txt", "path", null, null, "CREATED", 1, "LOCAL", "2026-10-20 10:00:00");
        v1.setPinned(false);
        v1.setActive(false);

        Backup v2 = new Backup(1, 10, "doc.txt", "path", null, null, "MODIFIED", 2, "LOCAL", "2026-10-21 11:00:00");
        v2.setPinned(true);
        v2.setActive(false);

        Backup v3 = new Backup(1, 10, "doc.txt", "path", null, null, "MODIFIED", 3, "LOCAL", "2026-10-22 12:00:00");
        v3.setPinned(false);
        v3.setActive(true);

        Backup v4 = new Backup(1, 10, "doc.txt", "path", null, null, "MODIFIED", 4, "LOCAL", "2026-10-23 13:00:00");
        v4.setPinned(true);
        v4.setActive(false);

        List<Backup> list = List.of(v1, v2, v3, v4);
        List<Backup> sorted = MyFilesPanel.sortBackupsNewestFirst(list);

        env.assertTrue("Test12 sorted size is 4", sorted.size() == 4);
        // Pinned versions: V4 (newer date) then V2 (older date)
        env.assertTrue("Test12 index 0 is pinned V4", sorted.get(0).getVersion() == 4 && sorted.get(0).isPinned());
        env.assertTrue("Test12 index 1 is pinned V2", sorted.get(1).getVersion() == 2 && sorted.get(1).isPinned());
        // Unpinned versions: V3 (active) then V1 (older date)
        env.assertTrue("Test12 index 2 is active V3", sorted.get(2).getVersion() == 3 && sorted.get(2).isActive());
        env.assertTrue("Test12 index 3 is unpinned V1", sorted.get(3).getVersion() == 1 && !sorted.get(3).isPinned());

        // Verify all pinned versions precede all unpinned versions
        boolean seenUnpinned = false;
        boolean violation = false;
        for (Backup b : sorted) {
            if (!b.isPinned()) {
                seenUnpinned = true;
            } else if (seenUnpinned) {
                violation = true;
                break;
            }
        }
        env.assertTrue("Test12 all pinned versions strictly precede unpinned versions", !violation);
    }

    /**
     * Requirement 2: Within each group, keep existing active/latest-created indicators and sort by newest first.
     */
    private static void test13ActiveAndLatestIndicatorsPreservedWithinGroups(IsolatedTestEnv env) {
        // Case: Pinned group contains an active restored version V2, alongside unpinned latest created V4
        Backup v1 = new Backup(1, 10, "doc.txt", "path", null, null, "CREATED", 1, "LOCAL", "2026-10-20 10:00:00");
        v1.setPinned(false);
        v1.setActive(false);

        Backup v2 = new Backup(1, 10, "doc.txt", "path", null, null, "MODIFIED", 2, "LOCAL", "2026-10-21 11:00:00");
        v2.setPinned(true);
        v2.setActive(true); // Restored active version is inside pinned group!

        Backup v3 = new Backup(1, 10, "doc.txt", "path", null, null, "MODIFIED", 3, "LOCAL", "2026-10-22 12:00:00");
        v3.setPinned(true);
        v3.setActive(false);

        Backup v4 = new Backup(1, 10, "doc.txt", "path", null, null, "MODIFIED", 4, "LOCAL", "2026-10-23 13:00:00");
        v4.setPinned(false);
        v4.setActive(false); // Unpinned latest created

        List<Backup> sorted = MyFilesPanel.sortBackupsNewestFirst(List.of(v1, v2, v3, v4));

        // Pinned group: V2 (active) comes first, then V3 (newer timestamp)
        env.assertTrue("Test13 index 0 is active pinned V2", sorted.get(0).getVersion() == 2 && sorted.get(0).isActive());
        env.assertTrue("Test13 index 1 is pinned V3", sorted.get(1).getVersion() == 3 && sorted.get(1).isPinned());

        // Unpinned group: V4 (newer timestamp / latest created) then V1
        env.assertTrue("Test13 index 2 is unpinned V4 (latest created)", sorted.get(2).getVersion() == 4);
        env.assertTrue("Test13 index 3 is unpinned V1", sorted.get(3).getVersion() == 1);
    }

    /**
     * Requirement 2: Pinning or unpinning immediately updates sort order dynamically without restart.
     */
    private static void test14PinningOrUnpinningUpdatesOrderDynamically(IsolatedTestEnv env) {
        Backup v1 = new Backup(1, 10, "doc.txt", "path", null, null, "CREATED", 1, "LOCAL", "2026-10-20 10:00:00");
        Backup v2 = new Backup(1, 10, "doc.txt", "path", null, null, "MODIFIED", 2, "LOCAL", "2026-10-21 11:00:00");
        Backup v3 = new Backup(1, 10, "doc.txt", "path", null, null, "MODIFIED", 3, "LOCAL", "2026-10-22 12:00:00");
        v3.setActive(true);

        List<Backup> list = new ArrayList<>(List.of(v1, v2, v3));

        // Initial: all unpinned. Order: [V3 (active), V2, V1]
        List<Backup> s1 = MyFilesPanel.sortBackupsNewestFirst(list);
        env.assertTrue("Test14 initial 1st is V3", s1.get(0).getVersion() == 3);
        env.assertTrue("Test14 initial 2nd is V2", s1.get(1).getVersion() == 2);
        env.assertTrue("Test14 initial 3rd is V1", s1.get(2).getVersion() == 1);

        // Pin V1: V1 must immediately move to top index 0!
        v1.setPinned(true);
        List<Backup> s2 = MyFilesPanel.sortBackupsNewestFirst(list);
        env.assertTrue("Test14 after pinning V1, 1st is V1 (pinned)", s2.get(0).getVersion() == 1 && s2.get(0).isPinned());
        env.assertTrue("Test14 after pinning V1, 2nd is V3 (active)", s2.get(1).getVersion() == 3);
        env.assertTrue("Test14 after pinning V1, 3rd is V2", s2.get(2).getVersion() == 2);

        // Also Pin V2: Pinned group has V2 (newer) then V1 (older)
        v2.setPinned(true);
        List<Backup> s3 = MyFilesPanel.sortBackupsNewestFirst(list);
        env.assertTrue("Test14 after pinning V2, 1st is V2", s3.get(0).getVersion() == 2 && s3.get(0).isPinned());
        env.assertTrue("Test14 after pinning V2, 2nd is V1", s3.get(1).getVersion() == 1 && s3.get(1).isPinned());
        env.assertTrue("Test14 after pinning V2, 3rd is V3", s3.get(2).getVersion() == 3 && !s3.get(2).isPinned());

        // Unpin V1: Order: V2 (pinned), V3 (active unpinned), V1 (unpinned)
        v1.setPinned(false);
        List<Backup> s4 = MyFilesPanel.sortBackupsNewestFirst(list);
        env.assertTrue("Test14 after unpinning V1, 1st is V2 (pinned)", s4.get(0).getVersion() == 2);
        env.assertTrue("Test14 after unpinning V1, 2nd is V3 (active)", s4.get(1).getVersion() == 3);
        env.assertTrue("Test14 after unpinning V1, 3rd is V1", s4.get(2).getVersion() == 1);

        // Unpin V2: Back to initial [V3 (active), V2, V1]
        v2.setPinned(false);
        List<Backup> s5 = MyFilesPanel.sortBackupsNewestFirst(list);
        env.assertTrue("Test14 all unpinned, 1st is V3", s5.get(0).getVersion() == 3);
        env.assertTrue("Test14 all unpinned, 2nd is V2", s5.get(1).getVersion() == 2);
        env.assertTrue("Test14 all unpinned, 3rd is V1", s5.get(2).getVersion() == 1);
    }

    /**
     * Requirement 1: Remove Version action visibility, enabled/disabled states, layout width, and UI explanation.
     */
    private static void test15RemoveActionAvailabilityAndUIExplanation(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_ui_test", "fixture-e8284bd47415@example.invalid");
            MyFilesPanel panel = new MyFilesPanel(backupService, userId);

            Backup activeBackup = new Backup(userId, 10, "code.java", "orig", null, null, "MODIFIED", 3, "LOCAL", "2026-10-24 12:00:00");
            activeBackup.setActive(true);

            Backup eligibleBackup = new Backup(userId, 10, "code.java", "orig", null, null, "MODIFIED", 2, "LOCAL", "2026-10-23 11:00:00");
            eligibleBackup.setActive(false);

            Backup soleBackup = new Backup(userId, 10, "single.txt", "orig2", null, null, "CREATED", 1, "LOCAL", "2026-10-22 10:00:00");
            soleBackup.setActive(true);

            // 1. Check Active Version Row
            JPanel activeRow = panel.createVersionRow(activeBackup, true, false, false);
            List<FalconButton> activeButtons = findComponents(activeRow, FalconButton.class);
            FalconButton activeRemove = activeButtons.stream().filter(b -> "Remove".equals(b.getText())).findFirst().orElse(null);

            env.assertTrue("Test15 active row has Remove button", activeRemove != null);
            env.assertTrue("Test15 active Remove button is disabled", activeRemove != null && !activeRemove.isEnabled());
            env.assertTrue("Test15 active Remove button tooltip explains why",
                activeRemove != null && activeRemove.getToolTipText() != null && activeRemove.getToolTipText().toLowerCase().contains("active version"));

            JPopupMenu activeMenu = activeRow.getComponentPopupMenu();
            env.assertTrue("Test15 active row has context menu", activeMenu != null);
            boolean activeHasDisabledRemove = false;
            for (int i = 0; i < activeMenu.getComponentCount(); i++) {
                if (activeMenu.getComponent(i) instanceof JMenuItem item) {
                    if (item.getText().contains("Cannot Remove") || item.getText().contains("Active Version")) {
                        activeHasDisabledRemove = !item.isEnabled();
                    }
                }
            }
            env.assertTrue("Test15 active context menu explains disabled state", activeHasDisabledRemove);

            // 2. Check Sole Version Row (isFirst=true, isLast=true)
            soleBackup.setActive(false);
            JPanel soleRow = panel.createVersionRow(soleBackup, true, true, true);
            List<FalconButton> soleButtons = findComponents(soleRow, FalconButton.class);
            FalconButton soleRemove = soleButtons.stream().filter(b -> "Remove".equals(b.getText())).findFirst().orElse(null);

            env.assertTrue("Test15 sole row has Remove button", soleRemove != null);
            env.assertTrue("Test15 sole Remove button is disabled", soleRemove != null && !soleRemove.isEnabled());
            env.assertTrue("Test15 sole Remove button tooltip explains why",
                soleRemove != null && soleRemove.getToolTipText() != null && soleRemove.getToolTipText().toLowerCase().contains("remaining"));

            // 3. Check Eligible Version Row (isFirst=false, isLast=false, non-active)
            JPanel eligibleRow = panel.createVersionRow(eligibleBackup, false, false, false);
            List<FalconButton> eligibleButtons = findComponents(eligibleRow, FalconButton.class);
            FalconButton eligibleRemove = eligibleButtons.stream().filter(b -> "Remove".equals(b.getText())).findFirst().orElse(null);

            env.assertTrue("Test15 eligible row has Remove button", eligibleRemove != null);
            env.assertTrue("Test15 eligible Remove button is ENABLED", eligibleRemove != null && eligibleRemove.isEnabled());
            env.assertTrue("Test15 eligible Remove button has action listeners attached",
                eligibleRemove != null && eligibleRemove.getActionListeners().length > 0);

            // 4. Verify Layout Width: All 5 action buttons fit on single line without vertical wrapping
            // Find rightP panel (the container of the 5 buttons)
            Container rightP = eligibleRemove.getParent();
            env.assertTrue("Test15 rightP container found", rightP != null);
            env.assertTrue("Test15 rightP contains exactly 5 action buttons", rightP.getComponentCount() == 5);
            // Verify rightP preferred width >= 378
            int prefWidth = rightP.getPreferredSize().width;
            env.assertTrue("Test15 rightP preferred width (" + prefWidth + ") >= 378 fits all 5 buttons on line 1", prefWidth >= 378);

            JPopupMenu eligibleMenu = eligibleRow.getComponentPopupMenu();
            env.assertTrue("Test15 eligible row has context menu", eligibleMenu != null);
            boolean eligibleHasRemoveAction = false;
            for (int i = 0; i < eligibleMenu.getComponentCount(); i++) {
                if (eligibleMenu.getComponent(i) instanceof JMenuItem item) {
                    if (item.getText().startsWith("Remove Version")) {
                        eligibleHasRemoveAction = item.isEnabled() && item.getActionListeners().length > 0;
                    }
                }
            }
            env.assertTrue("Test15 eligible context menu has enabled Remove Version action", eligibleHasRemoveAction);
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Requirement 3: Removal and pinning work after refreshing the version history.
     */
    private static void test16RefreshAfterRemovalAndPinning(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("rr_refresh_test", "fixture-cec0decbc68d@example.invalid");
            String supabaseUid = "00000000-0000-0000-0000-000000000116";
            new UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("RR16Folder");
            Folder folder = addFolder(env, userId, "RR16Folder", dir);
            Path liveFile = dir.resolve("refresh_target.txt");

            Files.writeString(liveFile, "V1_DATA");
            backupService.createBackup(folder, liveFile, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V2_DATA");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            Files.writeString(liveFile, "V3_DATA");
            backupService.createBackup(folder, liveFile, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> backups = backupService.getBackupsForUser(userId);
            env.assertTrue("Test16 initial backups size is 3", backups.size() == 3);

            MyFilesPanel panel = new MyFilesPanel(backupService, userId);

            // 1. Render versions view
            panel.showVersions("refresh_target.txt", backups, backups.size(), "RR16Folder");
            JPanel content = panel.getVersionContent();
            env.assertTrue("Test16 versionContent has 3 rendered rows", content.getComponentCount() == 3);

            // 2. Pin V1 and refresh view
            Backup v1 = backups.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();
            backupService.setBackupPinned(v1.getId(), userId, true);
            v1.setPinned(true);

            panel.showVersions("refresh_target.txt", backups, backups.size(), "RR16Folder");
            List<Backup> currentAfterPin = panel.getCurrentFileBackups();
            env.assertTrue("Test16 after pin refresh, top version is pinned V1",
                currentAfterPin.get(0).getVersion() == 1 && currentAfterPin.get(0).isPinned());

            // 3. Remove V2 (eligible) and refresh view
            Backup v2 = backups.stream().filter(b -> b.getVersion() == 2).findFirst().orElseThrow();
            boolean removed = backupService.removeVersion(v2, userId, false);
            env.assertTrue("Test16 removeVersion(v2) succeeded", removed);

            List<Backup> fresh = backupService.getBackupsForUser(userId);
            env.assertTrue("Test16 database has 2 versions remaining after removal", fresh.size() == 2);

            panel.showVersions("refresh_target.txt", fresh, fresh.size(), "RR16Folder");
            env.assertTrue("Test16 versionContent re-rendered with 2 rows", panel.getVersionContent().getComponentCount() == 2);
            env.assertTrue("Test16 removed version 2 is gone from UI",
                panel.getCurrentFileBackups().stream().noneMatch(b -> b.getVersion() == 2));
        } finally {
            backupService.shutdown();
        }
    }
}
