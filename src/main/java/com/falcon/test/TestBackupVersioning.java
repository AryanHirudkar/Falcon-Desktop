package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

public class TestBackupVersioning {

    public static void main(String[] args) throws Exception {
        System.out.println("Starting Backup Versioning / Supabase-local Tests (isolated)...");
        int exitCode = 0;
        IsolatedTestEnv env = IsolatedTestEnv.create();
        try {
            testVersionSequence(env);
            testDeletionKeepsHistory(env);
            testUploadFailureAndStaging(env);
            testBackupPathNullAndNoPermanentCopy(env);
            testUnconfiguredCreatesNoRow(env);

            env.printSummary("TestBackupVersioning");
            if (!env.allPassed()) {
                exitCode = 1;
            } else {
                System.out.println("Backup versioning tests complete.");
            }
        } finally {
            env.close();
        }
        System.exit(exitCode);
    }

        private static void testVersionSequence(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("backup_v01", "fixture-dbf3474ed88a@example.invalid");
            new com.falcon.services.UserService().upgradeToPremium(userId);
            Path dir = env.createDirectory("VersionFolder");
            Folder folder = addFolder(env, userId, "VersionFolder", dir);

            Path alpha = dir.resolve("alpha.txt");
            Files.writeString(alpha, "alpha-1");
            backupService.createBackup(folder, alpha, "CREATED");
            env.assertTrue("V-01 first backup version is 1",
                versionOf(userId, alpha) == 1);

            Files.writeString(alpha, "alpha-2");
            backupService.createBackup(folder, alpha, "MODIFIED");
            env.assertTrue("V-02 second backup version is 2",
                versionOf(userId, alpha) == 2);

            insertBackupVersion(userId, folder.getId(), alpha, "alpha.txt", 10);
            Files.writeString(alpha, "alpha-after-gap");
            backupService.createBackup(folder, alpha, "MODIFIED");
            env.assertTrue("V-03 next version is MAX(version)+1",
                versionOf(userId, alpha) == 11);

            Path beta = dir.resolve("beta.txt");
            Files.writeString(beta, "beta-1");
            backupService.createBackup(folder, beta, "CREATED");
            env.assertTrue("V-04 different file starts at version 1",
                versionOf(userId, beta) == 1);
            env.assertTrue("V-04 alpha sequence remains independent",
                versionOf(userId, alpha) == 11);
        } finally {
            backupService.shutdown();
        }
    }

    private static void testDeletionKeepsHistory(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("backup_del", "fixture-9c2f78d2dd9c@example.invalid");
            Path dir = env.createDirectory("DeleteFolder");
            Folder folder = addFolder(env, userId, "DeleteFolder", dir);
            Path file = dir.resolve("doomed.txt");
            Files.writeString(file, "keep-me");
            backupService.createBackup(folder, file, "CREATED");
            Files.writeString(file, "keep-me-2");
            backupService.createBackup(folder, file, "MODIFIED");

            List<Backup> beforeDelete = backupsForPath(backupService, userId, file);
            env.assertTrue("V-05 two historical versions exist before DELETE",
                beforeDelete.size() == 2);

            backupService.createBackup(folder, file, "DELETED");
            List<Backup> afterDelete = backupsForPath(backupService, userId, file);
            env.assertTrue("V-05 DELETED metadata row created",
                afterDelete.stream().anyMatch(b -> "DELETED".equals(b.getEventType())));
            env.assertTrue("V-05 previous versions remain intact",
                afterDelete.stream().filter(b -> !"DELETED".equals(b.getEventType())).count() == 2);
            env.assertTrue("V-05 DELETE version is MAX+1",
                afterDelete.stream().filter(b -> "DELETED".equals(b.getEventType()))
                    .anyMatch(b -> b.getVersion() == 3));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testUploadFailureAndStaging(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.TrackingStorage storage = IsolatedTestEnv.trackingStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("backup_s02", "fixture-3a379dcde1e4@example.invalid");
            new com.falcon.services.UserService().updateSupabaseUserId(userId, "4a23f74f-8191-4406-bfbf-06f915137075");
            Path dir = env.createDirectory("StagingFolder");
            Folder folder = addFolder(env, userId, "StagingFolder", dir);

            Path successFile = dir.resolve("ok.txt");
            Files.writeString(successFile, "upload-ok");
            backupService.createBackup(folder, successFile, "CREATED");
            env.waitUntil("S-03 successful upload finishes", 8000,
                () -> "UPLOADED".equals(statusOf(userId, successFile)));
            Path successStaging = storage.lastStagingFile();
            env.assertTrue("S-03 staging file deleted after successful upload",
                successStaging != null && Files.notExists(successStaging));

            storage.failNextUploads();
            Path failFile = dir.resolve("fail.txt");
            Files.writeString(failFile, "upload-fail");
            backupService.createBackup(folder, failFile, "CREATED");
            env.waitUntil("S-02 FAILED status recorded", 8000,
                () -> "FAILED".equals(statusOf(userId, failFile)));

            Backup failed = latestBackup(backupService, userId, failFile);
            env.assertTrue("S-02 backup metadata row exists after upload failure", failed != null);
            env.assertTrue("S-02 upload_status is FAILED",
                failed != null && "FAILED".equals(failed.getUploadStatus()));
            env.assertTrue("S-02 backup_path is not a permanent local path",
                failed != null && (failed.getBackupPath() == null || failed.getBackupPath().isBlank()));
            env.assertTrue("S-02 remote_path is null after failure",
                failed != null && (failed.getRemotePath() == null || failed.getRemotePath().isBlank()));
            Path failStaging = storage.lastStagingFile();
            env.assertTrue("S-03 staging file deleted after failed upload",
                failStaging != null && Files.notExists(failStaging));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testBackupPathNullAndNoPermanentCopy(IsolatedTestEnv env) throws Exception {
        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        Path productionBackupRoot = Paths.get("data", "backups");
        java.util.Set<String> backupsBefore = listRelativeFiles(productionBackupRoot);
        try {
            int userId = env.createUser("backup_s04", "fixture-a4d6e8f476a1@example.invalid");
            new com.falcon.services.UserService().updateSupabaseUserId(userId, "4a23f74f-8191-4406-bfbf-06f915137075");
            Path dir = env.createDirectory("NullPathFolder");
            Folder folder = addFolder(env, userId, "NullPathFolder", dir);
            Path file = dir.resolve("s04-cloud-only.txt");
            Files.writeString(file, "supabase-only");
            backupService.createBackup(folder, file, "CREATED");
            env.waitUntil("S-04 upload completes", 8000,
                () -> "UPLOADED".equals(statusOf(userId, file)));

            Backup saved = latestBackup(backupService, userId, file);
            env.assertTrue("S-04 backup_path remains null",
                saved != null && saved.getBackupPath() == null);
            java.util.Set<String> backupsAfter = listRelativeFiles(productionBackupRoot);
            env.assertTrue("S-04 no new files under data/backups", backupsBefore.equals(backupsAfter));
        } finally {
            backupService.shutdown();
        }
    }

    private static void testUnconfiguredCreatesNoRow(IsolatedTestEnv env) throws Exception {
        BackupService backupService = new BackupService(IsolatedTestEnv.unconfiguredStorage());
        try {
            int userId = env.createUser("backup_s05", "fixture-c1d0466061bd@example.invalid");
            Path dir = env.createDirectory("UnconfiguredFolder");
            Folder folder = addFolder(env, userId, "UnconfiguredFolder", dir);
            Path file = dir.resolve("ignored.txt");
            Files.writeString(file, "should-not-backup");
            backupService.createBackup(folder, file, "CREATED");
            Thread.sleep(200);
            env.assertTrue("S-05 unconfigured createBackup inserts no backup row",
                backupsForPath(backupService, userId, file).isEmpty());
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

    private static int versionOf(int userId, Path file) {
        String original = file.toAbsolutePath().normalize().toString();
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement stmt = conn.prepareStatement(
                 "SELECT MAX(version) FROM backups WHERE user_id = ? AND original_path = ?")) {
            stmt.setInt(1, userId);
            stmt.setString(2, original);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : -1;
            }
        } catch (SQLException e) {
            return -1;
        }
    }

    private static String statusOf(int userId, Path file) {
        String original = file.toAbsolutePath().normalize().toString();
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement stmt = conn.prepareStatement(
                 """
                 SELECT upload_status FROM backups
                 WHERE user_id = ? AND original_path = ?
                 ORDER BY version DESC LIMIT 1
                 """)) {
            stmt.setInt(1, userId);
            stmt.setString(2, original);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (SQLException e) {
            return null;
        }
    }

    private static List<Backup> backupsForPath(BackupService backupService, int userId, Path file) {
        String original = file.toAbsolutePath().normalize().toString();
        return backupService.getBackupsForUser(userId).stream()
            .filter(b -> original.equals(b.getOriginalPath()))
            .toList();
    }

    private static Backup latestBackup(BackupService backupService, int userId, Path file) {
        return backupsForPath(backupService, userId, file).stream()
            .max((a, b) -> Integer.compare(a.getVersion(), b.getVersion()))
            .orElse(null);
    }

    private static void insertBackupVersion(int userId, int folderId, Path file, String fileName, int version)
            throws SQLException {
        String original = file.toAbsolutePath().normalize().toString();
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement insert = conn.prepareStatement(
                 """
                 INSERT INTO backups (
                    user_id, folder_id, file_name, original_path, backup_path,
                    remote_path, event_type, version, upload_status, created_at
                 ) VALUES (?, ?, ?, ?, NULL, NULL, 'CREATED', ?, 'UPLOADED', datetime('now'))
                 """,
                 Statement.RETURN_GENERATED_KEYS)) {
            insert.setInt(1, userId);
            insert.setInt(2, folderId);
            insert.setString(3, fileName);
            insert.setString(4, original);
            insert.setInt(5, version);
            insert.executeUpdate();
        }
    }

    private static java.util.Set<String> listRelativeFiles(Path root) {
        java.util.Set<String> files = new java.util.HashSet<>();
        if (root == null || Files.notExists(root)) {
            return files;
        }
        try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
            walk.filter(Files::isRegularFile).forEach(path -> files.add(root.relativize(path).toString()));
        } catch (java.io.IOException ignored) {
        }
        return files;
    }
}


