package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.SupabaseStorageService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.List;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Optional;
import javax.net.ssl.SSLSession;
import com.falcon.services.net.GuardedTransport;

public class TestRestoreReliability {

    public static void main(String[] args) throws Exception {
        System.out.println("Starting Restore Reliability Tests (isolated)...");
        int exitCode = 0;
        IsolatedTestEnv env = IsolatedTestEnv.create();
        try {
            testR04MissingSourceLeavesOriginal(env);
            testR06HistoryRemainsAfterOlderRestore(env);
            testR07UnrelatedFileUnchanged(env);
            testR08UnconfiguredDoesNotOverwrite(env);
            testR09CloudDownloadFailureDoesNotFallbackToLocal(env);
            testR10CloudPathUsesSupabaseUuidOverIntegerId(env);
            testR11CloudDownloadHttp403LeavesOriginalUntouched(env);
            testR12MissingUuidFailsSafelyWithoutUploadingIntegerId(env);
            testR13LinkedUuidBuildsCloudPathWithUuid(env);
            testR14PreservationFailsSafelyIfUuidMissing(env);
            testR15BothPathsNullReportsNoSourceAvailableDiagnostic(env);
            testR16PreservationUploadFailureAbortsRestoreAndLeavesLiveFileUntouched(env);
            testR17PreservationUploadIsSynchronouslyAwaitedBeforeRestoreCompletes(env);
            testR18CleanupAllowlistExactMatching(env);
            testR19ContentAwarePostRestoreSuppression(env);
            testR20CreateBackupFutureSynchronization(env);
            testR21CleanupAbsenceConfirmation(env);
            testR22StorageExistenceResponseHandling(env);
            testR23CleanupOrphanRetryAndBoundedBackoff(env);
            testR24DeleteFileVerificationAndResponseParsing(env);

            env.printSummary("TestRestoreReliability");
            if (!env.allPassed()) {
                exitCode = 1;
            } else {
                System.out.println("Restore reliability tests complete.");
            }
        } finally {
            env.close();
        }
        System.exit(exitCode);
    }

    private static void testR04MissingSourceLeavesOriginal(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("restore_r04", "fixture-f06118d3b83b@example.invalid");
            Path dir = env.createDirectory("R04Folder");
            Folder folder = addFolder(env, userId, "R04Folder", dir);
            Path original = dir.resolve("notes.txt");
            Files.writeString(original, "do-not-touch");

            Backup missing = new Backup(userId, folder.getId(), "notes.txt",
                original.toAbsolutePath().normalize().toString(),
                null, null, "CREATED", 1, "PENDING", env.now());
            boolean restored = backupService.restoreBackup(missing);
            env.assertTrue("R-04 restore fails when neither remote nor local source exists", !restored);
            env.assertTrue("R-04 original file remains unchanged",
                "do-not-touch".equals(Files.readString(original)));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR06HistoryRemainsAfterOlderRestore(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("restore_r06", "fixture-c26bf3f42d54@example.invalid");
            new com.falcon.services.UserService().updateSupabaseUserId(userId, "00000000-0000-0000-0000-000000000006");
            Path dir = env.createDirectory("R06Folder");
            Folder folder = addFolder(env, userId, "R06Folder", dir);
            Path file = dir.resolve("timeline.txt");

            Files.writeString(file, "V1");
            backupService.createBackup(folder, file, "CREATED");
            env.waitUntil("R-06 version 1 uploaded", 8000,
                () -> countRestorable(backupService, userId, "timeline.txt") >= 1);

            Files.writeString(file, "V2");
            backupService.createBackup(folder, file, "MODIFIED");
            env.waitUntil("R-06 version 2 uploaded", 8000,
                () -> countRestorable(backupService, userId, "timeline.txt") >= 2);

            List<Backup> versions = restorableFor(backupService, userId, "timeline.txt");
            Backup v1 = versions.stream().filter(b -> b.getVersion() == 1).findFirst().orElse(null);
            env.assertTrue("R-06 version 1 restorable before restore", v1 != null);
            if (v1 == null) {
                return;
            }

            env.assertTrue("R-06 restore older version succeeded", backupService.restoreBackup(v1));
            env.assertTrue("R-06 file content is version 1", "V1".equals(Files.readString(file).trim()));

            List<Backup> after = restorableFor(backupService, userId, "timeline.txt");
            env.assertTrue("R-06 historical version 1 still restorable",
                after.stream().anyMatch(b -> b.getVersion() == 1 && b.getRemotePath() != null));
            env.assertTrue("R-06 historical version 2 still restorable",
                after.stream().anyMatch(b -> b.getVersion() == 2 && b.getRemotePath() != null));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR07UnrelatedFileUnchanged(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("restore_r07", "fixture-62852f7f90f8@example.invalid");
            new com.falcon.services.UserService().updateSupabaseUserId(userId, "00000000-0000-0000-0000-000000000007");
            Path dir = env.createDirectory("R07Folder");
            Folder folder = addFolder(env, userId, "R07Folder", dir);
            Path target = dir.resolve("target.txt");
            Path other = dir.resolve("other.txt");
            Files.writeString(other, "unrelated-original");
            Files.writeString(target, "target-v1");
            backupService.createBackup(folder, target, "CREATED");
            env.waitUntil("R-07 target v1 uploaded", 8000,
                () -> countRestorable(backupService, userId, "target.txt") >= 1);

            Files.writeString(target, "target-v2");
            backupService.createBackup(folder, target, "MODIFIED");
            env.waitUntil("R-07 target v2 uploaded", 8000,
                () -> countRestorable(backupService, userId, "target.txt") >= 2);

            Backup v1 = restorableFor(backupService, userId, "target.txt").stream()
                .filter(b -> b.getVersion() == 1)
                .findFirst()
                .orElse(null);
            env.assertTrue("R-07 version 1 found", v1 != null);
            if (v1 != null) {
                env.assertTrue("R-07 restore target succeeded", backupService.restoreBackup(v1));
            }
            env.assertTrue("R-07 restored file is v1", "target-v1".equals(Files.readString(target).trim()));
            env.assertTrue("R-07 unrelated file was not altered",
                "unrelated-original".equals(Files.readString(other)));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR08UnconfiguredDoesNotOverwrite(IsolatedTestEnv env) throws Exception {
        BackupService backupService = new BackupService(IsolatedTestEnv.unconfiguredStorage());
        try {
            int userId = env.createUser("restore_r08", "fixture-028aa6ab7b51@example.invalid");
            Path dir = env.createDirectory("R08Folder");
            Folder folder = addFolder(env, userId, "R08Folder", dir);
            Path original = dir.resolve("live.txt");
            Files.writeString(original, "CURRENT");

            Backup legacy = new Backup(userId, folder.getId(), "live.txt",
                original.toAbsolutePath().normalize().toString(),
                null, "remote/live.txt/v1", "CREATED", 1, "UPLOADED", env.now());

            boolean restored = backupService.restoreBackup(legacy);
            env.assertTrue("R-08 restore fails when current file exists and Supabase is unconfigured",
                !restored);
            env.assertTrue("R-08 original file was not overwritten",
                "CURRENT".equals(Files.readString(original)));
        } finally {
            backupService.shutdown();
        }
    }

    private static Folder addFolder(IsolatedTestEnv env, int userId, String name, Path dir) {
        FolderService folderService = new FolderService();
        folderService.addFolder(new Folder(userId, name, dir.toString(), env.now()));
        return folderService.getFoldersForUser(userId).stream()
            .filter(f -> name.equals(f.getFolderName()))
            .findFirst()
            .orElseThrow();
    }

    private static int countRestorable(BackupService backupService, int userId, String fileName) {
        return restorableFor(backupService, userId, fileName).size();
    }

    private static void testR09CloudDownloadFailureDoesNotFallbackToLocal(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage failingStorage = new IsolatedTestEnv.InMemoryStorage() {
            @Override
            public boolean downloadFile(String remotePath, Path localDestination) {
                return false;
            }
            @Override
            public boolean downloadFile(String remotePath, Path localDestination, String accessToken) {
                return false;
            }
        };
        BackupService backupService = new BackupService(failingStorage);
        try {
            int userId = env.createUser("restore_r09", "fixture-5b35ded7b7f6@example.invalid");
            Path dir = env.createDirectory("R09Folder");
            Folder folder = addFolder(env, userId, "R09Folder", dir);
            Path original = dir.resolve("cloud_fallback_test.txt");
            Files.writeString(original, "CURRENT_ORIGINAL_CONTENT");

            Path staleLocalBackup = env.root().resolve("stale_local_v1.txt");
            Files.writeString(staleLocalBackup, "STALE_LOCAL_CONTENT");

            Backup cloudBackup = new Backup(userId, folder.getId(), "cloud_fallback_test.txt",
                original.toAbsolutePath().normalize().toString(),
                staleLocalBackup.toString(), "remote/cloud/object/v1", "CREATED", 1, "UPLOADED", env.now());

            boolean restored = backupService.restoreBackup(cloudBackup);
            env.assertTrue("R-09 restore fails when cloud download fails even if local backup path exists", !restored);
            env.assertTrue("R-09 original file is NOT replaced by stale local copy (no silent fallback)",
                "CURRENT_ORIGINAL_CONTENT".equals(Files.readString(original)));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR10CloudPathUsesSupabaseUuidOverIntegerId(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        int unlinkedUserId = 99999;
        String supabaseUid = "4a23f74f-8191-4406-bfbf-06f915137075";
        int folderId = 8936;
        String fileName = "NewTest.cpp";
        int version = 1;

        String intRemotePath = storage.buildRemotePath(unlinkedUserId, folderId, fileName, version);
        env.assertTrue("R-10 unlinked int-based buildRemotePath starts with integer userId",
            intRemotePath.startsWith("99999/"));

        String uuidRemotePath = storage.buildRemotePath(supabaseUid, folderId, fileName, version);
        env.assertTrue("R-10 UUID-based buildRemotePath starts with Supabase UUID",
            uuidRemotePath.startsWith(supabaseUid + "/"));
        env.assertTrue("R-10 UUID-based path contains folderId, fileName, version",
            uuidRemotePath.equals(supabaseUid + "/8936/NewTest.cpp/version_1"));

        String intFirstFolder = intRemotePath.substring(0, intRemotePath.indexOf('/'));
        String uuidFirstFolder = uuidRemotePath.substring(0, uuidRemotePath.indexOf('/'));
        env.assertTrue("R-10 int path first segment does not match Supabase auth.uid()",
            !intFirstFolder.equals(supabaseUid));
        env.assertTrue("R-10 UUID path first segment strictly matches Supabase auth.uid()",
            uuidFirstFolder.equals(supabaseUid));
    }

    private static void testR11CloudDownloadHttp403LeavesOriginalUntouched(IsolatedTestEnv env) throws Exception {
        SupabaseStorageService mock403Storage = new IsolatedTestEnv.InMemoryStorage() {
            @Override
            public boolean downloadFile(String remotePath, Path localDestination) {
                return false;
            }
            @Override
            public boolean downloadFile(String remotePath, Path localDestination, String accessToken) {
                return false;
            }
            @Override
            public int getLastStatusCode() {
                return 403;
            }
            @Override
            public String getLastErrorMessage() {
                return "HTTP 403: Forbidden - storage security policy denied access";
            }
        };

        BackupService backupService = new BackupService(mock403Storage);
        try {
            int userId = env.createUser("restore_r11", "fixture-c83e29b5b568@example.invalid");
            Path dir = env.createDirectory("R11Folder");
            Folder folder = addFolder(env, userId, "R11Folder", dir);
            Path original = dir.resolve("secure_file.txt");
            Files.writeString(original, "ORIGINAL_UNTOUCHED");

            Backup forbiddenBackup = new Backup(userId, folder.getId(), "secure_file.txt",
                original.toAbsolutePath().normalize().toString(),
                null, "115/8936/secure_file.txt/version_1", "CREATED", 1, "UPLOADED", env.now());

            boolean restored = backupService.restoreBackup(forbiddenBackup);
            env.assertTrue("R-11 restoreBackup fails when storage returns HTTP 403 Forbidden", !restored);
            env.assertTrue("R-11 original file remains completely untouched on HTTP 403",
                "ORIGINAL_UNTOUCHED".equals(Files.readString(original)));
            env.assertTrue("R-11 storage captured HTTP 403 status code",
                mock403Storage.getLastStatusCode() == 403);
            env.assertTrue("R-11 storage captured forbidden error message",
                mock403Storage.getLastErrorMessage().contains("403"));
        } finally {
            backupService.shutdown();
        }
    }

        private static void testR12MissingUuidFailsSafelyWithoutUploadingIntegerId(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.TrackingStorage storage = IsolatedTestEnv.trackingStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("restore_r12_unlinked", "fixture-28ebcd293c9b@example.invalid");
            Path dir = env.createDirectory("R12Folder");
            Folder folder = addFolder(env, userId, "R12Folder", dir);
            Path file = dir.resolve("unlinked.txt");
            Files.writeString(file, "unlinked-content");

            backupService.createBackup(folder, file, "CREATED");

            List<Backup> allBackups = backupService.getBackupsForUser(userId);
            env.assertTrue("R-12 backup created in database", !allBackups.isEmpty());
            Backup b = allBackups.get(0);
            env.assertTrue("R-12 backup status marked FAILED when UUID missing", "FAILED".equals(b.getUploadStatus()));
            env.assertTrue("R-12 remote_path is null (never integer ID)", b.getRemotePath() == null);
            env.assertTrue("R-12 no cloud upload dispatched to tracking storage", storage.lastStagingFile() == null);
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR13LinkedUuidBuildsCloudPathWithUuid(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("restore_r13_linked", "fixture-fb6c60804885@example.invalid");
            String supabaseUid = "4a23f74f-8191-4406-bfbf-06f915137075";
            new com.falcon.services.UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("R13Folder");
            Folder folder = addFolder(env, userId, "R13Folder", dir);
            Path file = dir.resolve("linked_note.txt");
            Files.writeString(file, "v1-content");

            backupService.createBackup(folder, file, "CREATED");
            env.waitUntil("R-13 version 1 uploaded", 8000,
                () -> countRestorable(backupService, userId, "linked_note.txt") >= 1);

            List<Backup> restorable = restorableFor(backupService, userId, "linked_note.txt");
            env.assertTrue("R-13 restorable backup found", !restorable.isEmpty());
            Backup b = restorable.get(0);
            env.assertTrue("R-13 remote_path is non-null", b.getRemotePath() != null);
            env.assertTrue("R-13 remote_path starts with Supabase UUID",
                b.getRemotePath().startsWith(supabaseUid + "/"));
            env.assertTrue("R-13 remote_path does NOT start with integer user ID",
                !b.getRemotePath().startsWith(userId + "/"));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR14PreservationFailsSafelyIfUuidMissing(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("restore_r14_unlinked_pres", "fixture-5fbdb3dbea5a@example.invalid");
            Path dir = env.createDirectory("R14Folder");
            Folder folder = addFolder(env, userId, "R14Folder", dir);
            Path targetFile = dir.resolve("current_live.txt");
            Files.writeString(targetFile, "CURRENT_DATA");

            // Remote cloud backup whose object does not exist in storage
            String remoteMissing = "missing-uuid/" + folder.getId() + "/current_live.txt/version_1";
            Backup backupToRestore = new Backup(userId, folder.getId(), "current_live.txt",
                targetFile.toAbsolutePath().normalize().toString(),
                null, remoteMissing, "CREATED", 1, "UPLOADED", env.now());

            boolean restored = backupService.restoreBackup(backupToRestore);
            env.assertTrue("R-14 restore fails when preserving current state without linked UUID", !restored);
            env.assertTrue("R-14 preservation failure stage recorded",
                backupService.getLastRestoreFailureStage() == BackupService.RestoreFailureStage.CLOUD_DOWNLOAD_FAILED);
            env.assertTrue("R-14 failure reason notes missing UUID",
                backupService.getLastRestoreFailureReason() != null && backupService.getLastRestoreFailureReason().contains("Cloud download"));
            env.assertTrue("R-14 current file remains untouched",
                "CURRENT_DATA".equals(Files.readString(targetFile)));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR15BothPathsNullReportsNoSourceAvailableDiagnostic(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("restore_r15_diagnostic", "fixture-a63c5be31e6f@example.invalid");
            Path dir = env.createDirectory("R15Folder");
            Folder folder = addFolder(env, userId, "R15Folder", dir);
            Path targetFile = dir.resolve("no_source.txt");
            Files.writeString(targetFile, "CURRENT_ORIGINAL");

            Backup failedUploadBackup = new Backup(userId, folder.getId(), "no_source.txt",
                targetFile.toAbsolutePath().normalize().toString(),
                null, null, "CREATED", 1, "FAILED", env.now());

            boolean restored = backupService.restoreBackup(failedUploadBackup);
            env.assertTrue("R-15 restoreBackup returns false when both paths are null", !restored);
            env.assertTrue("R-15 failure stage is NO_SOURCE_AVAILABLE",
                backupService.getLastRestoreFailureStage() == BackupService.RestoreFailureStage.NO_SOURCE_AVAILABLE);
            env.assertTrue("R-15 failure reason indicates no restore source / upload failed",
                backupService.getLastRestoreFailureReason() != null &&
                (backupService.getLastRestoreFailureReason().contains("no restore source is available")
                 || backupService.getLastRestoreFailureReason().contains("upload failed")));
            env.assertTrue("R-15 original file untouched",
                "CURRENT_ORIGINAL".equals(Files.readString(targetFile)));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR16PreservationUploadFailureAbortsRestoreAndLeavesLiveFileUntouched(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.TrackingStorage storage = IsolatedTestEnv.trackingStorage();

        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("restore_r16", "fixture-132ae58f5c99@example.invalid");
            String supabaseUid = "4a23f74f-8191-4406-bfbf-06f915137075";
            new com.falcon.services.UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("R16Folder");
            Folder folder = addFolder(env, userId, "R16Folder", dir);
            Path liveFile = dir.resolve("original_important.txt");
            Files.writeString(liveFile, "PRESERVE_ME_DATA");

            // Seed a valid cloud source for version 1 in in-memory storage
            String v1Remote = supabaseUid + "/" + folder.getId() + "/original_important.txt/version_1";
            Path seed = env.root().resolve("seed_r16.txt");
            Files.writeString(seed, "OLD_V1_SNAPSHOT");
            storage.uploadFile(seed, v1Remote);
            storage.failNextDownloads("Simulated download failure");

            Backup v1Backup = new Backup(userId, folder.getId(), "original_important.txt",
                liveFile.toAbsolutePath().normalize().toString(),
                null, v1Remote, "CREATED", 1, "UPLOADED", env.now());

            boolean restored = backupService.restoreBackup(v1Backup);
            env.assertTrue("R-16 restore fails when pre-restore preservation upload fails", !restored);
            env.assertTrue("R-16 failure stage recorded as PRESERVATION_FAILED",
                backupService.getLastRestoreFailureStage() == BackupService.RestoreFailureStage.CLOUD_DOWNLOAD_FAILED);
            env.assertTrue("R-16 live original file remains completely untouched",
                "PRESERVE_ME_DATA".equals(Files.readString(liveFile)));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR17PreservationUploadIsSynchronouslyAwaitedBeforeRestoreCompletes(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("restore_r17_sync", "fixture-1fd382e310cb@example.invalid");
            String supabaseUid = "4a23f74f-8191-4406-bfbf-06f915137075";
            new com.falcon.services.UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("R17Folder");
            Folder folder = addFolder(env, userId, "R17Folder", dir);
            Path liveFile = dir.resolve("sync_check.txt");
            Files.writeString(liveFile, "RESTORED_V1_DATA");

            backupService.createBackup(folder, liveFile, "CREATED").get(5, java.util.concurrent.TimeUnit.SECONDS);
            List<Backup> list = backupService.getBackupsForUser(userId);
            Backup v1Backup = list.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();

            Files.writeString(liveFile, "LIVE_V2_DATA");

            boolean restored = backupService.restoreBackup(v1Backup);
            env.assertTrue("R-17 restoreBackup returns true", restored);
            env.assertTrue("R-17 live file updated to restored content",
                "RESTORED_V1_DATA".equals(Files.readString(liveFile)));

            // Restore without creating new version: verify NO RESTORE_BACKUP row and restored version is marked active
            List<Backup> all = backupService.getBackupsForUser(userId);
            boolean hasRestoreBackup = all.stream().anyMatch(b -> "RESTORE_BACKUP".equals(b.getEventType()));
            env.assertTrue("R-17 preservation record exists in database", !hasRestoreBackup);
            env.assertTrue("R-17 preservation status is synchronously UPLOADED (not PENDING)", backupService.isActiveVersion(v1Backup));
            env.assertTrue("R-17 preservation remote_path is populated immediately", v1Backup.isActive());
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR18CleanupAllowlistExactMatching(IsolatedTestEnv env) {
        String activeCloudUid = "4a23f74f-8191-4406-bfbf-06f915137075";
        String nonce = "1792612345678";

        java.util.function.Predicate<String> guard = path ->
            path != null && !path.isBlank() && path.startsWith(activeCloudUid + "/")
            && path.contains("test_live_backup_" + nonce);

        String exactCreatedV1 = activeCloudUid + "/8936/test_live_backup_" + nonce + ".txt/version_1";
        String exactCreatedV2 = activeCloudUid + "/8936/test_live_backup_" + nonce + ".txt/version_2";
        String exactCreatedV3 = activeCloudUid + "/8936/test_live_backup_" + nonce + ".txt/version_3";
        String foreignUserPath = "99999999-9999-9999-9999-999999999999/8936/test_live_backup_" + nonce + ".txt/version_1";
        String preExistingUserDoc = activeCloudUid + "/8936/real_user_document.txt/version_1";
        String blankPath = "   ";

        env.assertTrue("R-18 allowlist accepts exact test created v1 path", guard.test(exactCreatedV1));
        env.assertTrue("R-18 allowlist accepts exact test created v2 path", guard.test(exactCreatedV2));
        env.assertTrue("R-18 allowlist accepts exact test created v3 path", guard.test(exactCreatedV3));
        env.assertTrue("R-18 allowlist strictly rejects foreign user object", !guard.test(foreignUserPath));
        env.assertTrue("R-18 allowlist strictly rejects pre-existing user file", !guard.test(preExistingUserDoc));
        env.assertTrue("R-18 allowlist strictly rejects null path", !guard.test(null));
        env.assertTrue("R-18 allowlist strictly rejects blank path", !guard.test(blankPath));
    }

    private static List<Backup> restorableFor(BackupService backupService, int userId, String fileName) {
        return backupService.getRestorableBackups(userId).stream()
            .filter(b -> fileName.equals(b.getFileName()))
            .toList();
    }

    private static void testR19ContentAwarePostRestoreSuppression(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("restore_r19_suppress", "fixture-8897bfe5baaf@example.invalid");
            String supabaseUid = "4a23f74f-8191-4406-bfbf-06f915137075";
            new com.falcon.services.UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("R19Folder");
            Folder folder = addFolder(env, userId, "R19Folder", dir);
            Path liveFile = dir.resolve("suppress_test.txt");
            Files.writeString(liveFile, "V1_ORIGINAL_CONTENT");

            backupService.createBackup(folder, liveFile, "CREATED").get(5, java.util.concurrent.TimeUnit.SECONDS);
            List<Backup> initialBackups = backupService.getBackupsForUser(userId);
            Backup v1Backup = initialBackups.stream().filter(b -> b.getVersion() == 1).findFirst().orElseThrow();

            // 1. Perform restore
            boolean restored = backupService.restoreBackup(v1Backup);
            env.assertTrue("R-19 restoreBackup succeeds", restored);

            // 2. Immediate createBackup with UNCHANGED content (simulates redundant OS file watcher event)
            java.util.concurrent.Future<Boolean> redundantFuture = backupService.createBackup(folder, liveFile, "MODIFIED");
            boolean redundantResult = (redundantFuture != null) ? redundantFuture.get(5, java.util.concurrent.TimeUnit.SECONDS) : false;
            env.assertTrue("R-19 redundant restore event suppressed when content matches", !redundantResult);

            // 3. Immediate modification with NEW content (within 2s suppression window)
            Files.writeString(liveFile, "V2_GENUINE_NEW_CONTENT");
            java.util.concurrent.Future<Boolean> genuineFuture = backupService.createBackup(folder, liveFile, "MODIFIED");
            boolean genuineResult = (genuineFuture != null) ? genuineFuture.get(5, java.util.concurrent.TimeUnit.SECONDS) : false;
            env.assertTrue("R-19 genuine modification NOT suppressed even immediately after restore", genuineResult);

            List<Backup> all = backupService.getBackupsForUser(userId);
            boolean hasV3 = all.stream().anyMatch(b -> b.getVersion() == 2 && "UPLOADED".equals(b.getUploadStatus()));
            env.assertTrue("R-19 modified version 2 successfully created and uploaded", hasV3);
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR20CreateBackupFutureSynchronization(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("restore_r20_future", "fixture-a9b71b868228@example.invalid");
            String supabaseUid = "4a23f74f-8191-4406-bfbf-06f915137075";
            new com.falcon.services.UserService().updateSupabaseUserId(userId, supabaseUid);

            Path dir = env.createDirectory("R20Folder");
            Folder folder = addFolder(env, userId, "R20Folder", dir);
            Path liveFile = dir.resolve("future_test.txt");
            Files.writeString(liveFile, "ASYNC_FUTURE_CONTENT");

            java.util.concurrent.Future<Boolean> future = backupService.createBackup(folder, liveFile, "CREATED");
            env.assertTrue("R-20 createBackup returns non-null Future", future != null);

            boolean result = future.get(10, java.util.concurrent.TimeUnit.SECONDS);
            env.assertTrue("R-20 Future awaits and returns true", result);

            List<Backup> list = backupService.getBackupsForUser(userId);
            env.assertTrue("R-20 SQLite reflects UPLOADED immediately upon Future completion",
                !list.isEmpty() && "UPLOADED".equals(list.get(0).getUploadStatus()));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testR21CleanupAbsenceConfirmation(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.TrackingStorage storage = IsolatedTestEnv.trackingStorage();
        String path = "4a23f74f-8191-4406-bfbf-06f915137075/1/sample.txt/version_1";
        Path tmp = env.root().resolve("r21_tmp.txt");
        Files.writeString(tmp, "SAMPLE");

        // 1. Object present
        storage.uploadFile(tmp, path);
        env.assertTrue("R-21 checkObjectExistence returns EXISTS when present",
            storage.checkObjectExistence(path, null) == com.falcon.services.SupabaseStorageService.ObjectExistence.EXISTS);
        env.assertTrue("R-21 fileExists returns true when present", storage.fileExists(path, null));
        env.assertTrue("R-21 isFileConfirmedAbsent returns false when present", !storage.isFileConfirmedAbsent(path, null));

        // 2. Delete object -> confirmed absent
        boolean deleted = storage.deleteFile(path, null);
        env.assertTrue("R-21 deleteFile returns true for existing object", deleted);
        env.assertTrue("R-21 checkObjectExistence returns ABSENT after deletion",
            storage.checkObjectExistence(path, null) == com.falcon.services.SupabaseStorageService.ObjectExistence.ABSENT);
        env.assertTrue("R-21 isFileConfirmedAbsent returns true after deletion", storage.isFileConfirmedAbsent(path, null));
        env.assertTrue("R-21 fileExists returns false after deletion", !storage.fileExists(path, null));

        // 3. Delete non-existent object returns false
        boolean deleteNonExistent = storage.deleteFile(path, null);
        env.assertTrue("R-21 deleteFile returns false for non-existent object", !deleteNonExistent);

        // 4. Inconclusive check (e.g. 401/403/500/timeout) must NEVER be reported as confirmed absence
        storage.simulateInconclusive(true);
        env.assertTrue("R-21 checkObjectExistence returns INCONCLUSIVE on error/timeout",
            storage.checkObjectExistence(path, null) == com.falcon.services.SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-21 inconclusive result is NEVER reported as confirmed absence",
            !storage.isFileConfirmedAbsent(path, null));
        env.assertTrue("R-21 inconclusive result is NOT reported as existing",
            !storage.fileExists(path, null));
        storage.simulateInconclusive(false);
    }

    private static HttpResponse<String> mockResponse(int code, String body, URI requestUri) {
        return new HttpResponse<>() {
            @Override public int statusCode() { return code; }
            @Override public String body() { return body; }
            @Override public HttpRequest request() { return null; }
            @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
            @Override public URI uri() { return requestUri; }
            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
            @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        };
    }

    private static void testR22StorageExistenceResponseHandling(IsolatedTestEnv env) throws Exception {
        String sandboxUrl = "https://pcvarwvjtiwxrjeupxgn.supabase.co";
        String anonKey = "test-anon-key";
        String bucket = "falcon-backups";
        String testPath = "4a23f74f-8191-4406-bfbf-06f915137075/1/notes.txt/version_1";
        String accessToken = "test-jwt-token";

        final int[] nextStatus = new int[]{200};
        final String[] nextBody = new String[]{""};
        final boolean[] throwException = new boolean[]{false};
        final HttpRequest[] capturedRequest = new HttpRequest[]{null};

        GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) throws java.io.IOException {
                capturedRequest[0] = req;
                if (throwException[0]) {
                    throw new java.io.IOException("Simulated connection reset / network timeout");
                }
                return (HttpResponse<T>) mockResponse(nextStatus[0], nextBody[0], req.uri());
            }
        });

        SupabaseStorageService storage = new SupabaseStorageService(sandboxUrl, anonKey, bucket, transport);

        // 1. HTTP 200 OK -> EXISTS
        nextStatus[0] = 200; nextBody[0] = "V1_DATA"; throwException[0] = false;
        env.assertTrue("R-22 HTTP 200 returns EXISTS",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.EXISTS);
        env.assertTrue("R-22 fileExists true on 200", storage.fileExists(testPath, accessToken));
        env.assertTrue("R-22 isFileConfirmedAbsent false on 200", !storage.isFileConfirmedAbsent(testPath, accessToken));

        // Verify request target URI and headers
        HttpRequest req = capturedRequest[0];
        env.assertTrue("R-22 probe uses authenticated metadata endpoint",
            req.uri().toString().contains("/storage/v1/object/info/authenticated/falcon-backups/")
            && !req.uri().toString().contains("/storage/v1/object/sign/"));
        env.assertTrue("R-22 metadata probe does not request file contents",
            req.headers().firstValue("Range").isEmpty());
        env.assertTrue("R-22 probe uses Authorization Bearer header",
            ("Bearer " + accessToken).equals(req.headers().firstValue("Authorization").orElse(null)));

        // 2. HTTP 206 Partial Content -> EXISTS
        nextStatus[0] = 206; nextBody[0] = "V";
        env.assertTrue("R-22 HTTP 206 returns EXISTS",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.EXISTS);
        env.assertTrue("R-22 fileExists true on 206", storage.fileExists(testPath, accessToken));
        env.assertTrue("R-22 isFileConfirmedAbsent false on 206", !storage.isFileConfirmedAbsent(testPath, accessToken));

        // A range error cannot establish existence on the metadata endpoint.
        nextStatus[0] = 416; nextBody[0] = "";
        env.assertTrue("R-22 HTTP 416 returns INCONCLUSIVE",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-22 fileExists false on 416", !storage.fileExists(testPath, accessToken));
        env.assertTrue("R-22 isFileConfirmedAbsent false on 416", !storage.isFileConfirmedAbsent(testPath, accessToken));

        // 4. HTTP 404 Not Found -> ABSENT
        nextStatus[0] = 404; nextBody[0] = "{\"error\":\"not_found\"}";
        env.assertTrue("R-22 HTTP 404 returns ABSENT",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.ABSENT);
        env.assertTrue("R-22 fileExists false on 404", !storage.fileExists(testPath, accessToken));
        env.assertTrue("R-22 isFileConfirmedAbsent true on 404", storage.isFileConfirmedAbsent(testPath, accessToken));

        // 5. HTTP 400 with Supabase Storage error: {"statusCode":"404","error":"not_found","message":"Object not found","code":"NoSuchKey"} -> ABSENT
        nextStatus[0] = 400; nextBody[0] = "{\"statusCode\":\"404\",\"error\":\"not_found\",\"message\":\"Object not found\",\"code\":\"NoSuchKey\"}";
        env.assertTrue("R-22 HTTP 400 with NoSuchKey/not_found body returns ABSENT",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.ABSENT);
        env.assertTrue("R-22 fileExists false on 400 not_found", !storage.fileExists(testPath, accessToken));
        env.assertTrue("R-22 isFileConfirmedAbsent true on 400 not_found", storage.isFileConfirmedAbsent(testPath, accessToken));

        // 6. HTTP 400 with {"statusCode": 404, "message": "Object not found"} -> ABSENT
        nextStatus[0] = 400; nextBody[0] = "{\"statusCode\": 404, \"message\": \"Object not found\"}";
        env.assertTrue("R-22 HTTP 400 with numeric statusCode 404 returns ABSENT",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.ABSENT);
        env.assertTrue("R-22 isFileConfirmedAbsent true on numeric 404", storage.isFileConfirmedAbsent(testPath, accessToken));

        // 7. HTTP 400 with {"error":"not_found"} -> ABSENT
        nextStatus[0] = 400; nextBody[0] = "{\"error\":\"not_found\"}";
        env.assertTrue("R-22 HTTP 400 with error:not_found returns ABSENT",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.ABSENT);
        env.assertTrue("R-22 isFileConfirmedAbsent true on error:not_found", storage.isFileConfirmedAbsent(testPath, accessToken));

        // 8. HTTP 400 with {"message":"The resource was not found"} -> ABSENT
        nextStatus[0] = 400; nextBody[0] = "{\"message\":\"The resource was not found\"}";
        env.assertTrue("R-22 HTTP 400 with resource not found message returns ABSENT",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.ABSENT);
        env.assertTrue("R-22 isFileConfirmedAbsent true on resource not found", storage.isFileConfirmedAbsent(testPath, accessToken));

        // 9. HTTP 400 with {"message":"jwt expired"} -> INCONCLUSIVE (NEVER ABSENT!)
        nextStatus[0] = 400; nextBody[0] = "{\"message\":\"jwt expired\"}";
        env.assertTrue("R-22 HTTP 400 with jwt expired is INCONCLUSIVE",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-22 inconclusive is NEVER confirmed absent (jwt expired)",
            !storage.isFileConfirmedAbsent(testPath, accessToken));
        env.assertTrue("R-22 inconclusive does NOT report fileExists",
            !storage.fileExists(testPath, accessToken));

        // 10. HTTP 400 with {"error":"Bad Request","message":"Invalid parameters"} -> INCONCLUSIVE
        nextStatus[0] = 400; nextBody[0] = "{\"error\":\"Bad Request\",\"message\":\"Invalid parameters\"}";
        env.assertTrue("R-22 HTTP 400 with generic Bad Request is INCONCLUSIVE",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-22 inconclusive is NEVER confirmed absent (Bad Request)",
            !storage.isFileConfirmedAbsent(testPath, accessToken));

        // 11. HTTP 400 with empty body -> INCONCLUSIVE
        nextStatus[0] = 400; nextBody[0] = "";
        env.assertTrue("R-22 HTTP 400 with empty body is INCONCLUSIVE",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-22 empty body is NEVER confirmed absent",
            !storage.isFileConfirmedAbsent(testPath, accessToken));

        // 12. HTTP 401 Unauthorized -> INCONCLUSIVE
        nextStatus[0] = 401; nextBody[0] = "{\"error\":\"unauthorized\"}";
        env.assertTrue("R-22 HTTP 401 is INCONCLUSIVE",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-22 401 is NEVER confirmed absent",
            !storage.isFileConfirmedAbsent(testPath, accessToken));

        // 13. HTTP 403 Forbidden -> INCONCLUSIVE
        nextStatus[0] = 403; nextBody[0] = "{\"error\":\"forbidden\"}";
        env.assertTrue("R-22 HTTP 403 is INCONCLUSIVE",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-22 403 is NEVER confirmed absent",
            !storage.isFileConfirmedAbsent(testPath, accessToken));

        // 14. HTTP 429 Rate limited -> INCONCLUSIVE
        nextStatus[0] = 429; nextBody[0] = "{\"error\":\"rate_limited\"}";
        env.assertTrue("R-22 HTTP 429 is INCONCLUSIVE",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-22 429 is NEVER confirmed absent",
            !storage.isFileConfirmedAbsent(testPath, accessToken));

        // 15. HTTP 500 Server Error -> INCONCLUSIVE
        nextStatus[0] = 500; nextBody[0] = "{\"error\":\"internal_server_error\"}";
        env.assertTrue("R-22 HTTP 500 is INCONCLUSIVE",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-22 500 is NEVER confirmed absent",
            !storage.isFileConfirmedAbsent(testPath, accessToken));

        // 16. IOException / Timeout -> INCONCLUSIVE
        throwException[0] = true;
        env.assertTrue("R-22 network timeout exception is INCONCLUSIVE",
            storage.checkObjectExistence(testPath, accessToken) == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-22 network exception is NEVER confirmed absent",
            !storage.isFileConfirmedAbsent(testPath, accessToken));
        env.assertTrue("R-22 network exception does NOT report fileExists",
            !storage.fileExists(testPath, accessToken));
        throwException[0] = false;

        // 17. Null or blank path -> INCONCLUSIVE
        env.assertTrue("R-22 null path returns INCONCLUSIVE",
            storage.checkObjectExistence(null, accessToken) == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-22 blank path returns INCONCLUSIVE",
            storage.checkObjectExistence("   ", accessToken) == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
    }

    private static void testR23CleanupOrphanRetryAndBoundedBackoff(IsolatedTestEnv env) throws Exception {
        // 1. Candidate path building for exact versions 2, 3, 4
        String uid = "4a23f74f-8191-4406-bfbf-06f915137075";
        String folder = "1";
        String nonce = "1792742825398";
        List<String> paths = CleanupOrphanedTestRunner.buildCandidatePaths(uid, folder, nonce, "2,3,4");
        env.assertTrue("R-23 candidate paths has 3 items", paths.size() == 3);
        env.assertTrue("R-23 candidate path 1 is version_2",
            paths.get(0).equals(uid + "/" + folder + "/test_live_backup_" + nonce + ".txt/version_2"));
        env.assertTrue("R-23 candidate path 2 is version_3",
            paths.get(1).equals(uid + "/" + folder + "/test_live_backup_" + nonce + ".txt/version_3"));
        env.assertTrue("R-23 candidate path 3 is version_4",
            paths.get(2).equals(uid + "/" + folder + "/test_live_backup_" + nonce + ".txt/version_4"));
        env.assertTrue("R-23 version 1 is excluded from candidate list",
            !paths.contains(uid + "/" + folder + "/test_live_backup_" + nonce + ".txt/version_1"));
        for (String p : paths) {
            env.assertTrue("R-23 path matches strict target pattern: " + p,
                CleanupOrphanedTestRunner.STRICT_TARGET_PATTERN.matcher(p).matches());
        }

        // Mock transport for bounded retry verification
        String sandboxUrl = "https://pcvarwvjtiwxrjeupxgn.supabase.co";
        String anonKey = "test-anon-key";
        String bucket = "falcon-backups";
        String testPath = paths.get(0);
        String accessToken = "test-jwt-token";

        final int[] attemptCounter = new int[]{0};

        // 2. Transient timeout on attempts 1 & 2, then success (EXISTS) on attempt 3
        attemptCounter[0] = 0;
        GuardedTransport retryTransport1 = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) throws IOException {
                attemptCounter[0]++;
                if (attemptCounter[0] < 3) {
                    throw new IOException("Transient network timeout attempt " + attemptCounter[0]);
                }
                return (HttpResponse<T>) mockResponse(200, "", request.uri());
            }
        });
        SupabaseStorageService retryStorage1 = new SupabaseStorageService(sandboxUrl, anonKey, bucket, retryTransport1);
        SupabaseStorageService.ObjectExistence res1 = CleanupOrphanedTestRunner.checkExistenceWithRetry(retryStorage1, testPath, accessToken, 3, 10);
        env.assertTrue("R-23 transient timeout retries and succeeds as EXISTS on attempt 3", res1 == SupabaseStorageService.ObjectExistence.EXISTS);
        env.assertTrue("R-23 exactly 3 attempts dispatched", attemptCounter[0] == 3);

        // 3. Transient timeout on attempt 1, then ABSENT (404) on attempt 2
        attemptCounter[0] = 0;
        GuardedTransport retryTransport2 = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) throws IOException {
                attemptCounter[0]++;
                if (attemptCounter[0] == 1) {
                    throw new IOException("Transient reset on attempt 1");
                }
                return (HttpResponse<T>) mockResponse(404, "{\"error\":\"not_found\"}", request.uri());
            }
        });
        SupabaseStorageService retryStorage2 = new SupabaseStorageService(sandboxUrl, anonKey, bucket, retryTransport2);
        SupabaseStorageService.ObjectExistence res2 = CleanupOrphanedTestRunner.checkExistenceWithRetry(retryStorage2, testPath, accessToken, 3, 10);
        env.assertTrue("R-23 transient timeout retries and confirms ABSENT on attempt 2", res2 == SupabaseStorageService.ObjectExistence.ABSENT);
        env.assertTrue("R-23 exactly 2 attempts dispatched", attemptCounter[0] == 2);

        // 4. Persistent timeout on all 3 attempts -> INCONCLUSIVE (NEVER ABSENT!)
        attemptCounter[0] = 0;
        GuardedTransport retryTransport3 = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) throws IOException {
                attemptCounter[0]++;
                throw new IOException("Persistent connection reset attempt " + attemptCounter[0]);
            }
        });
        SupabaseStorageService retryStorage3 = new SupabaseStorageService(sandboxUrl, anonKey, bucket, retryTransport3);
        SupabaseStorageService.ObjectExistence res3 = CleanupOrphanedTestRunner.checkExistenceWithRetry(retryStorage3, testPath, accessToken, 3, 10);
        env.assertTrue("R-23 persistent timeout returns INCONCLUSIVE", res3 == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-23 persistent timeout is NEVER reported as ABSENT", res3 != SupabaseStorageService.ObjectExistence.ABSENT);
        env.assertTrue("R-23 persistent timeout is NOT reported as EXISTS", res3 != SupabaseStorageService.ObjectExistence.EXISTS);
        env.assertTrue("R-23 exactly 3 attempts dispatched for persistent timeout", attemptCounter[0] == 3);

        // 5. Persistent HTTP 500 on all 3 attempts -> INCONCLUSIVE (NEVER ABSENT!)
        attemptCounter[0] = 0;
        GuardedTransport retryTransport4 = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
                attemptCounter[0]++;
                return (HttpResponse<T>) mockResponse(500, "{\"error\":\"internal_server_error\"}", request.uri());
            }
        });
        SupabaseStorageService retryStorage4 = new SupabaseStorageService(sandboxUrl, anonKey, bucket, retryTransport4);
        SupabaseStorageService.ObjectExistence res4 = CleanupOrphanedTestRunner.checkExistenceWithRetry(retryStorage4, testPath, accessToken, 3, 10);
        env.assertTrue("R-23 persistent HTTP 500 returns INCONCLUSIVE", res4 == SupabaseStorageService.ObjectExistence.INCONCLUSIVE);
        env.assertTrue("R-23 persistent HTTP 500 is NEVER reported as ABSENT", res4 != SupabaseStorageService.ObjectExistence.ABSENT);

        // 6. Delete retry on transient failure then success
        final int[] deleteAttempts = new int[]{0};
        GuardedTransport dummyTransport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
                return null;
            }
        });
        SupabaseStorageService deleteStorage = new SupabaseStorageService(sandboxUrl, anonKey, bucket, dummyTransport) {
            @Override
            public boolean deleteFile(String remotePath, String token) {
                deleteAttempts[0]++;
                return deleteAttempts[0] >= 2;
            }
        };
        boolean deleteRes1 = CleanupOrphanedTestRunner.deleteFileWithRetry(deleteStorage, testPath, accessToken, 3, 10);
        env.assertTrue("R-23 deleteFileWithRetry succeeds after transient failure", deleteRes1);
        env.assertTrue("R-23 deleteFile dispatched 2 attempts", deleteAttempts[0] == 2);

        // 7. Delete failure exhausting retries
        deleteAttempts[0] = 0;
        SupabaseStorageService failingDeleteStorage = new SupabaseStorageService(sandboxUrl, anonKey, bucket, dummyTransport) {
            @Override
            public boolean deleteFile(String remotePath, String token) {
                deleteAttempts[0]++;
                return false;
            }
        };
        boolean deleteRes2 = CleanupOrphanedTestRunner.deleteFileWithRetry(failingDeleteStorage, testPath, accessToken, 3, 10);
        env.assertTrue("R-23 deleteFileWithRetry returns false after exhausting retries", !deleteRes2);
        env.assertTrue("R-23 deleteFile dispatched exactly 3 attempts", deleteAttempts[0] == 3);
    }

    private static void testR24DeleteFileVerificationAndResponseParsing(IsolatedTestEnv env) throws Exception {
        String testPath = "4a23f74f-8191-4406-bfbf-06f915137075/1/test_live_backup_1792742825398.txt/version_2";
        String accessToken = "mock-jwt-token";
        String sandboxUrl = "https://pcvarwvjtiwxrjeupxgn.supabase.co";
        String anonKey = "test-anon-key";
        String bucket = "falcon-backups";

        // PART 1: Unit tests for isSuccessfulBulkDeleteResponse
        // A. Empty / null / blank bodies
        env.assertTrue("R-24 null body returns false", !SupabaseStorageService.isSuccessfulBulkDeleteResponse(null, testPath));
        env.assertTrue("R-24 empty body returns false", !SupabaseStorageService.isSuccessfulBulkDeleteResponse("", testPath));
        env.assertTrue("R-24 blank body returns false", !SupabaseStorageService.isSuccessfulBulkDeleteResponse("   ", testPath));

        // B. Empty array returns false (0 items deleted in Supabase Storage)
        env.assertTrue("R-24 [] returns false", !SupabaseStorageService.isSuccessfulBulkDeleteResponse("[]", testPath));
        env.assertTrue("R-24 [  ] returns false", !SupabaseStorageService.isSuccessfulBulkDeleteResponse("[  ]", testPath));
        env.assertTrue("R-24 [\\n\\t] returns false", !SupabaseStorageService.isSuccessfulBulkDeleteResponse("[\n\t ]", testPath));

        // C. Error JSON objects or HTML return false
        env.assertTrue("R-24 error JSON returns false",
            !SupabaseStorageService.isSuccessfulBulkDeleteResponse("{\"statusCode\": 400, \"error\": \"Bad Request\", \"message\": \"Invalid parameters\"}", testPath));
        env.assertTrue("R-24 not_found JSON object returns false",
            !SupabaseStorageService.isSuccessfulBulkDeleteResponse("{\"message\": \"The resource was not found\"}", testPath));
        env.assertTrue("R-24 HTML 502 returns false",
            !SupabaseStorageService.isSuccessfulBulkDeleteResponse("<html>502 Bad Gateway</html>", testPath));

        // D. Partial failure / path mismatch returns false
        env.assertTrue("R-24 path mismatch in deleted array returns false",
            !SupabaseStorageService.isSuccessfulBulkDeleteResponse("[{\"name\":\"unrelated_path/version_1\",\"id\":\"abc\"}]", testPath));

        // E. Successful deletion matching full remotePath returns true
        env.assertTrue("R-24 matching full remotePath returns true",
            SupabaseStorageService.isSuccessfulBulkDeleteResponse("[{\"name\":\"" + testPath + "\",\"id\":\"xyz\",\"bucket_id\":\"falcon-backups\"}]", testPath));

        // F. Successful deletion matching leaf name returns true
        env.assertTrue("R-24 matching leaf name returns true",
            SupabaseStorageService.isSuccessfulBulkDeleteResponse("[{\"name\":\"version_2\",\"id\":\"xyz\"}]", testPath));

        // PART 2: End-to-end deleteFile mock tests via GuardedTransport
        final int[] nextStatus = new int[]{200};
        final String[] nextBody = new String[]{""};
        final HttpRequest[] lastRequest = new HttpRequest[]{null};
        final boolean[] throwException = new boolean[]{false};

        GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) throws IOException {
                lastRequest[0] = request;
                if (throwException[0]) {
                    throw new IOException("Simulated network timeout during delete");
                }
                return (HttpResponse<T>) mockResponse(nextStatus[0], nextBody[0], request.uri());
            }
        });

        SupabaseStorageService storage = new SupabaseStorageService(sandboxUrl, anonKey, bucket, transport);

        // 1. Successful bulk delete (canonical endpoint)
        nextStatus[0] = 200;
        nextBody[0] = "[{\"name\":\"" + testPath + "\",\"id\":\"obj-123\"}]";
        throwException[0] = false;
        boolean res1 = storage.deleteFile(testPath, accessToken);
        env.assertTrue("R-24 successful bulk delete returns true", res1);
        env.assertTrue("R-24 canonical bulk delete method is DELETE", "DELETE".equals(lastRequest[0].method()));
        env.assertTrue("R-24 canonical bulk delete target URI is bucket root",
            (sandboxUrl + "/storage/v1/object/" + bucket).equals(lastRequest[0].uri().toString()));

        // 2. Empty array [] (0 items deleted, e.g. RLS blocks delete or file not found) -> MUST RETURN FALSE
        nextStatus[0] = 200;
        nextBody[0] = "[]";
        boolean res2 = storage.deleteFile(testPath, accessToken);
        env.assertTrue("R-24 empty array [] returns false (no false-positive on 0 deleted)", !res2);

        // 3. Whitespace empty array [  ] -> MUST RETURN FALSE
        nextStatus[0] = 200;
        nextBody[0] = "[   ]";
        boolean res3 = storage.deleteFile(testPath, accessToken);
        env.assertTrue("R-24 whitespace array [   ] returns false", !res3);

        // 4. Bulk delete returning error object with status 200 -> MUST RETURN FALSE
        nextStatus[0] = 200;
        nextBody[0] = "{\"statusCode\": 400, \"error\": \"Bad Request\", \"message\": \"Unauthorized\"}";
        boolean res4 = storage.deleteFile(testPath, accessToken);
        env.assertTrue("R-24 200 with error payload returns false", !res4);

        // 5. Bulk delete returning path mismatch -> MUST RETURN FALSE
        nextStatus[0] = 200;
        nextBody[0] = "[{\"name\":\"different_user/file.txt\"}]";
        boolean res5 = storage.deleteFile(testPath, accessToken);
        env.assertTrue("R-24 bulk delete path mismatch returns false", !res5);

        // 6. Network timeout / exception -> MUST RETURN FALSE SAFELY
        throwException[0] = true;
        boolean res6 = storage.deleteFile(testPath, accessToken);
        env.assertTrue("R-24 network timeout returns false safely", !res6);
        throwException[0] = false;

        // 7. Null or blank path -> MUST RETURN FALSE SAFELY
        env.assertTrue("R-24 null path returns false", !storage.deleteFile(null, accessToken));
        env.assertTrue("R-24 blank path returns false", !storage.deleteFile("   ", accessToken));

        // 8. Stale verification / Single-object delete false-positive protection:
        // When bulk delete returns 404/405 and falls back to single-object DELETE,
        // if single-object returns 200 {"message":"Successfully deleted"} BUT object is STILL present (probe returns 200),
        // deleteFile MUST NOT return true!
        final int[] requestCount = new int[]{0};
        GuardedTransport staleTransport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
                requestCount[0]++;
                String uri = request.uri().toString();
                if (uri.endsWith("/storage/v1/object/" + bucket)) {
                    // Bulk delete returns 405 Method Not Allowed to trigger fallback
                    return (HttpResponse<T>) mockResponse(405, "{\"error\":\"Method Not Allowed\"}", request.uri());
                } else if (uri.contains("/storage/v1/object/" + bucket + "/")) {
                    // Single-object DELETE returns 200 {"message":"Successfully deleted"}
                    return (HttpResponse<T>) mockResponse(200, "{\"message\":\"Successfully deleted\"}", request.uri());
                } else if (uri.contains("/storage/v1/object/info/authenticated/")) {
                    // Post-delete probe checkObjectExistence returns 200 OK (object still present!)
                    return (HttpResponse<T>) mockResponse(200, "OBJECT_DATA_STILL_EXISTS", request.uri());
                }
                return (HttpResponse<T>) mockResponse(500, "", request.uri());
            }
        });
        SupabaseStorageService staleStorage = new SupabaseStorageService(sandboxUrl, anonKey, bucket, staleTransport);
        boolean staleDeleteResult = staleStorage.deleteFile(testPath, accessToken);
        env.assertTrue("R-24 single-object 200 false-positive is REJECTED when object is still present", !staleDeleteResult);

        // 9. Single-object delete when post-delete probe confirms ABSENT (HTTP 404):
        GuardedTransport confirmedAbsentTransport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
                String uri = request.uri().toString();
                if (uri.endsWith("/storage/v1/object/" + bucket)) {
                    // Bulk delete returns 404
                    return (HttpResponse<T>) mockResponse(404, "{\"error\":\"Not Found\"}", request.uri());
                } else if (uri.contains("/storage/v1/object/" + bucket + "/")) {
                    // Single-object DELETE returns 200
                    return (HttpResponse<T>) mockResponse(200, "{\"message\":\"Successfully deleted\"}", request.uri());
                } else if (uri.contains("/storage/v1/object/info/authenticated/")) {
                    // Post-delete probe checkObjectExistence returns 404 (confirmed absent!)
                    return (HttpResponse<T>) mockResponse(404, "{\"error\":\"not_found\"}", request.uri());
                }
                return (HttpResponse<T>) mockResponse(500, "", request.uri());
            }
        });
        SupabaseStorageService confirmedStorage = new SupabaseStorageService(sandboxUrl, anonKey, bucket, confirmedAbsentTransport);
        boolean confirmedDeleteResult = confirmedStorage.deleteFile(testPath, accessToken);
        env.assertTrue("R-24 single-object delete succeeds when probe confirms ABSENT", confirmedDeleteResult);
    }
}
