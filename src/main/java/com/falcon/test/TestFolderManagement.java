package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

public class TestFolderManagement {

    public static void main(String[] args) throws Exception {
        System.out.println("Starting Folder Management Tests (isolated)...");
        int exitCode = 0;
        IsolatedTestEnv env = IsolatedTestEnv.create();
        BackupService backupService = null;
        FolderMonitorService monitorService = null;
        try {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            backupService = new BackupService(storage);
            monitorService = new FolderMonitorService(backupService);
            FolderService folderService = new FolderService();

            testF02DuplicateRejected(env, folderService);
            testF03MissingNotMonitored(env, folderService, monitorService);
            testF07RemovalKeepsBackupRows(env, folderService, backupService);
            testF08CannotRemoveOtherUsersFolder(env, folderService);

            env.printSummary("TestFolderManagement");
            if (!env.allPassed()) {
                exitCode = 1;
            } else {
                System.out.println("Folder management tests complete.");
            }
        } finally {
            if (monitorService != null) {
                monitorService.stopAll();
            }
            if (backupService != null) {
                backupService.shutdown();
            }
            env.close();
        }
        System.exit(exitCode);
    }

    private static void testF02DuplicateRejected(IsolatedTestEnv env, FolderService folderService)
            throws Exception {
        int userId = env.createUser("folder_f02", "fixture-4f458d36d843@example.invalid");
        Path dir = env.createDirectory("F02Folder");
        Folder first = new Folder(userId, "F02Folder", dir.toString(), env.now());
        env.assertTrue("F-02 first add succeeds", folderService.addFolder(first));

        Folder duplicate = new Folder(userId, "F02Folder-dup-name", dir.toString(), env.now());
        env.assertTrue("F-02 duplicate path for same user is rejected", !folderService.addFolder(duplicate));

        List<Folder> folders = folderService.getFoldersForUser(userId);
        env.assertTrue("F-02 exactly one folder remains", folders.size() == 1);
        env.assertTrue("F-02 original folder name intact",
            folders.size() == 1 && "F02Folder".equals(folders.get(0).getFolderName()));
        env.assertTrue("F-02 original folder path intact",
            folders.size() == 1 && dir.toString().equals(folders.get(0).getFolderPath()));
        env.assertTrue("F-02 folder still exists on disk", Files.isDirectory(dir));
    }

    private static void testF03MissingNotMonitored(IsolatedTestEnv env, FolderService folderService,
                                                   FolderMonitorService monitorService) throws Exception {
        int userId = env.createUser("folder_f03", "fixture-568c22aa0b0e@example.invalid");
        Path missing = env.root().resolve("does-not-exist-" + System.nanoTime());
        Folder missingFolder = new Folder(userId, "MissingFolder", missing.toString(), env.now());
        env.assertTrue("F-03 missing path can be stored", folderService.addFolder(missingFolder));
        Folder stored = folderService.getFoldersForUser(userId).stream()
            .filter(f -> "MissingFolder".equals(f.getFolderName()))
            .findFirst()
            .orElse(null);
        env.assertTrue("F-03 missing folder loaded", stored != null);
        if (stored == null) {
            return;
        }

        boolean crashed = false;
        try {
            monitorService.startMonitoring(stored);
        } catch (Exception e) {
            crashed = true;
        }
        env.assertTrue("F-03 startMonitoring missing path does not crash", !crashed);
        env.assertTrue("F-03 missing path is not in monitored set",
            !isPathMonitored(monitorService, missing));

        Path notADirectory = env.root().resolve("f03-file.txt");
        Files.writeString(notADirectory, "not a folder");
        Folder fileAsFolder = new Folder(userId, "FileAsFolder", notADirectory.toString(), env.now());
        crashed = false;
        try {
            monitorService.startMonitoring(fileAsFolder);
        } catch (Exception e) {
            crashed = true;
        }
        env.assertTrue("F-03 startMonitoring file path does not crash", !crashed);
        env.assertTrue("F-03 file path is not monitored as a folder",
            !isPathMonitored(monitorService, notADirectory));
    }

    private static void testF07RemovalKeepsBackupRows(IsolatedTestEnv env, FolderService folderService,
                                                      BackupService backupService) throws Exception {
        int userId = env.createUser("folder_f07", "fixture-9853a2c03dd9@example.invalid");
        Path dir = env.createDirectory("F07Folder");
        Path file = dir.resolve("keep-history.txt");
        Files.writeString(file, "history-v1");

        Folder folder = new Folder(userId, "F07Folder", dir.toString(), env.now());
        env.assertTrue("F-07 folder added", folderService.addFolder(folder));
        Folder stored = folderService.getFoldersForUser(userId).get(0);

        backupService.createBackup(stored, file, "CREATED");
        env.waitUntil("F-07 backup row created", 8000,
            () -> countBackupsForFolder(stored.getId()) >= 1);

        int backupCountBefore = countBackupsForFolder(stored.getId());
        env.assertTrue("F-07 backup exists before removal", backupCountBefore >= 1);

        env.assertTrue("F-07 remove folder succeeds", folderService.removeFolder(stored.getId(), userId));
        env.assertTrue("F-07 folder gone from user list",
            folderService.getFoldersForUser(userId).isEmpty());

        int backupCountAfter = countBackupsForFolder(stored.getId());
        env.assertTrue("F-07 backup rows remain after folder removal",
            backupCountAfter == backupCountBefore && backupCountAfter >= 1);

        List<com.falcon.models.Backup> remaining = backupService.getBackupsForUser(userId);
        env.assertTrue("F-07 removed folder backups remain queryable by user",
            remaining.stream().anyMatch(b -> b.getFolderId() == stored.getId()));
    }

    private static void testF08CannotRemoveOtherUsersFolder(IsolatedTestEnv env, FolderService folderService)
            throws Exception {
        int userA = env.createUser("folder_f08_a", "fixture-8097a48e10ca@example.invalid");
        int userB = env.createUser("folder_f08_b", "fixture-021a9038dddf@example.invalid");
        Path dir = env.createDirectory("F08OwnerFolder");
        Folder owned = new Folder(userA, "F08OwnerFolder", dir.toString(), env.now());
        env.assertTrue("F-08 owner folder added", folderService.addFolder(owned));
        Folder stored = folderService.getFoldersForUser(userA).get(0);

        env.assertTrue("F-08 user B cannot remove user A's folder",
            !folderService.removeFolder(stored.getId(), userB));
        env.assertTrue("F-08 owner folder still present",
            folderService.getFoldersForUser(userA).stream()
                .anyMatch(f -> f.getId() == stored.getId()));
        env.assertTrue("F-08 owner folder still exists on disk", Files.isDirectory(dir));
    }

    @SuppressWarnings("unchecked")
    private static boolean isPathMonitored(FolderMonitorService monitorService, Path path) throws Exception {
        Field field = FolderMonitorService.class.getDeclaredField("monitoredFolders");
        field.setAccessible(true);
        Map<Path, ?> monitored = (Map<Path, ?>) field.get(monitorService);
        Path normalized = path.toAbsolutePath().normalize();
        return monitored.containsKey(normalized) || monitored.containsKey(path);
    }

    private static int countBackupsForFolder(int folderId) {
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement stmt = conn.prepareStatement(
                 "SELECT COUNT(*) FROM backups WHERE folder_id = ?")) {
            stmt.setInt(1, folderId);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            return 0;
        }
    }
}
