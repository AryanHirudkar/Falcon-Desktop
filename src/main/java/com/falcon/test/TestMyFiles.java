package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.Component;
import java.util.concurrent.CountDownLatch;
import com.falcon.ui.workspace.MyFilesPanel;
import javax.swing.SwingUtilities;

public class TestMyFiles {

    public static void main(String[] args) throws Exception {
        System.out.println("=== TestMyFiles ===");
        int exitCode = 0;
        IsolatedTestEnv env = IsolatedTestEnv.create();
        
        try {
            BackupService backupService = new BackupService(IsolatedTestEnv.stubStorage());
            BackupService finalBackupService = backupService;
            FolderService folderService = new FolderService();

            int user1 = env.createUser("myfiles_u1", "fixture-48484a4bf2a1@example.invalid");
            int user2 = env.createUser("myfiles_u2", "fixture-6e0df3471a05@example.invalid");

            // Test 1: Empty
            List<Backup> b1 = backupService.getBackupsForUser(user1);
            env.assertTrue("User with no backups -> empty result", b1.isEmpty());

            // Create folder and file
            Path dir1 = env.createDirectory("FolderA");
            Folder f1 = new Folder(user1, "Folder A", dir1.toString(), env.now());
            folderService.addFolder(f1);
            f1 = folderService.getFoldersForUser(user1).get(0);

            Path file1 = dir1.resolve("file1.txt");
            Files.writeString(file1, "v1");
            backupService.createBackup(f1, file1, "CREATED");
            
            // Wait for DB async thread in backupService
            env.waitUntil("file1 CREATED backup recorded", 5000, () -> !finalBackupService.getBackupsForUser(user1).isEmpty());

            // Test 2: One file, one version
            List<Backup> b2 = backupService.getBackupsForUser(user1);
            Map<String, List<Backup>> grouped2 = groupFiles(b2);
            env.assertTrue("One file -> one file entry", grouped2.size() == 1);
            env.assertTrue("One version in entry", grouped2.values().iterator().next().size() == 1);

            // Test 3: Multiple versions
            Files.writeString(file1, "v2");
            backupService.createBackup(f1, file1, "MODIFIED");
            Files.writeString(file1, "v3");
            backupService.createBackup(f1, file1, "MODIFIED");
            
            env.waitUntil("file1 MODIFIED backups recorded", 5000, () -> finalBackupService.getBackupsForUser(user1).size() == 3);

            List<Backup> b3 = backupService.getBackupsForUser(user1);
            Map<String, List<Backup>> grouped3 = groupFiles(b3);
            env.assertTrue("Multiple versions -> still 1 file entry", grouped3.size() == 1);
            env.assertTrue("Multiple versions -> 3 versions", grouped3.values().iterator().next().size() == 3);

            // Test 4: Multiple files
            Path file2 = dir1.resolve("file2.txt");
            Files.writeString(file2, "hello");
            backupService.createBackup(f1, file2, "CREATED");
            
            env.waitUntil("file2 CREATED backup recorded", 5000, () -> groupFiles(finalBackupService.getBackupsForUser(user1)).size() == 2);

            List<Backup> b4 = backupService.getBackupsForUser(user1);
            Map<String, List<Backup>> grouped4 = groupFiles(b4);
            env.assertTrue("Multiple files -> 2 file entries", grouped4.size() == 2);

            // Test 5: Same filename in different folders
            Path dir2 = env.createDirectory("FolderB");
            Folder f2 = new Folder(user1, "Folder B", dir2.toString(), env.now());
            folderService.addFolder(f2);
            f2 = folderService.getFoldersForUser(user1).get(1);

            Path file1_b = dir2.resolve("file1.txt");
            Files.writeString(file1_b, "v1");
            backupService.createBackup(f2, file1_b, "CREATED");
            
            env.waitUntil("file1_b CREATED backup recorded", 5000, () -> groupFiles(finalBackupService.getBackupsForUser(user1)).size() == 3);

            List<Backup> b5 = backupService.getBackupsForUser(user1);
            Map<String, List<Backup>> grouped5 = groupFiles(b5);
            env.assertTrue("Same filename in diff folders -> separate entries", grouped5.size() == 3);

            // Test 6: Different users
            Path dir3 = env.createDirectory("FolderC");
            Folder f3 = new Folder(user2, "Folder C", dir3.toString(), env.now());
            folderService.addFolder(f3);
            f3 = folderService.getFoldersForUser(user2).get(0);

            Path file3 = dir3.resolve("file3.txt");
            Files.writeString(file3, "secret");
            backupService.createBackup(f3, file3, "CREATED");
            
            env.waitUntil("user2 backup recorded", 5000, () -> !finalBackupService.getBackupsForUser(user2).isEmpty());

            env.assertTrue("User 1 only sees their backups", groupFiles(backupService.getBackupsForUser(user1)).size() == 3);
            env.assertTrue("User 2 only sees their backups", groupFiles(backupService.getBackupsForUser(user2)).size() == 1);

            // Test 7: Latest backup logic
            Backup latest = backupService.getBackupsForUser(user2).get(0);
            env.assertTrue("Latest backup matches expected", latest.getOriginalPath().equals(file3.toAbsolutePath().normalize().toString()));

            // Test 8: Deleted backup follows semantics
            Files.delete(file2);
            backupService.createBackup(f1, file2, "DELETED");
            
            env.waitUntil("file2 DELETED backup recorded", 5000, () -> finalBackupService.getBackupsForUser(user1).size() == 6);

            List<Backup> b8 = backupService.getBackupsForUser(user1);
            Map<String, List<Backup>> grouped8 = groupFiles(b8);
            env.assertTrue("Deleted file still appears in history", grouped8.size() == 3);
            List<Backup> file2_history = grouped8.get(file2.toAbsolutePath().normalize().toString());
            env.assertTrue("Deleted file has correct version count", file2_history.size() == 2);

            // Test 9: Previously Protected Folder UI logic
            // Remove Folder B to make it a missing folder
            folderService.removeFolder(f2.getId(), user1);
            
            CountDownLatch latch = new CountDownLatch(1);
            final boolean[] foundPreviouslyProtected = {false};
            final boolean[] foundUnknown = {false};
            
            SwingUtilities.invokeLater(() -> {
                MyFilesPanel panel = new MyFilesPanel(finalBackupService, user1);
                // Wait for SwingWorker
                new Thread(() -> {
                    try {
                        Thread.sleep(1000); // Wait for async load
                        SwingUtilities.invokeLater(() -> {
                            checkLabels(panel, foundPreviouslyProtected, foundUnknown);
                            latch.countDown();
                        });
                    } catch (Exception e) {}
                }).start();
            });
            latch.await();
            
            env.assertTrue("Removed folder does not cause Unknown Folder", !foundUnknown[0]);
            env.assertTrue("Removed folder backups remain under Previously Protected Folder", foundPreviouslyProtected[0]);

            env.printSummary("TestMyFiles");
            if (!env.allPassed()) {
                exitCode = 1;
            } else {
                System.out.println("My Files tests complete.");
            }

        } finally {
            
            env.close();
        }
        System.exit(exitCode);
    }

    private static void checkLabels(java.awt.Container container, boolean[] foundPreviouslyProtected, boolean[] foundUnknown) {
        for (Component c : container.getComponents()) {
            if (c instanceof JLabel) {
                String text = ((JLabel) c).getText();
                if ("Previously monitored".equals(text) || "Previously Protected Folder".equals(text)) foundPreviouslyProtected[0] = true;
                if ("Unknown Folder".equals(text)) foundUnknown[0] = true;
            } else if (c instanceof java.awt.Container) {
                checkLabels((java.awt.Container) c, foundPreviouslyProtected, foundUnknown);
            }
        }
    }

    private static Map<String, List<Backup>> groupFiles(List<Backup> backups) {
        Map<String, List<Backup>> grouped = new LinkedHashMap<>();
        for (Backup b : backups) {
            grouped.computeIfAbsent(b.getOriginalPath(), k -> new ArrayList<>()).add(b);
        }
        return grouped;
    }
}
