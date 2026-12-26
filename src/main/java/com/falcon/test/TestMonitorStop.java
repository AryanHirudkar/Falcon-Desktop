package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

public class TestMonitorStop {

    public static void main(String[] args) throws Exception {
        System.out.println("Starting Monitor Stop Tests (isolated)...");
        int exitCode = 0;
        IsolatedTestEnv env = IsolatedTestEnv.create();
        BackupService backupService = null;
        FolderMonitorService monitorService = null;
        try {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            backupService = new BackupService(storage);
            monitorService = new FolderMonitorService(backupService);
            FolderService folderService = new FolderService();

            int userId = env.createUser("monitor_stop", "fixture-b4f1575a81a6@example.invalid");
            Path dir = env.createDirectory("StopWatchFolder");
            Folder folder = new Folder(userId, "StopWatchFolder", dir.toString(), env.now());
            env.assertTrue("Folder added", folderService.addFolder(folder));
            Folder stored = folderService.getFoldersForUser(userId).get(0);

            monitorService.startMonitoring(stored);
            Path beforeStop = dir.resolve("before-stop.txt");
            Files.writeString(beforeStop, "created-while-monitored");
            env.waitUntil("Backup created while monitored", 8000,
                () -> countFile(stored.getId(), "before-stop.txt") >= 1);

            monitorService.stopMonitoring(stored.getFolderPath());

            Path afterStop = dir.resolve("after-stop.txt");
            Files.writeString(afterStop, "created-after-stop");

            boolean leaked = false;
            long deadline = System.currentTimeMillis() + 1500;
            while (System.currentTimeMillis() < deadline) {
                if (countFile(stored.getId(), "after-stop.txt") > 0) {
                    leaked = true;
                    break;
                }
                Thread.sleep(100);
            }
            env.assertTrue("New file created after stopMonitoring was not backed up", !leaked);
            env.assertTrue("Backups from before stop remain",
                countFile(stored.getId(), "before-stop.txt") >= 1);

            env.printSummary("TestMonitorStop");
            if (!env.allPassed()) {
                exitCode = 1;
            } else {
                System.out.println("Monitor stop tests complete.");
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

    private static int countFile(int folderId, String fileName) {
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement stmt = conn.prepareStatement(
                 "SELECT COUNT(*) FROM backups WHERE folder_id = ? AND file_name = ?")) {
            stmt.setInt(1, folderId);
            stmt.setString(2, fileName);
            try (ResultSet rs = stmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            return 0;
        }
    }
}
