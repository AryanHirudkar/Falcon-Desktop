package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;

public class TestModifyDebounce {

    public static void main(String[] args) throws Exception {
        System.out.println("=== TestModifyDebounce ===");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 500);

            int userId = env.createUser("debounce_user", "fixture-5feedf4dfc54@example.invalid");
            new com.falcon.services.UserService().updateSupabaseUserId(userId, "4a23f74f-8191-4406-bfbf-06f915137075");
            Path testDir = env.createDirectory("debounce_dir");
            Folder folder = new Folder(userId, "DebounceFolder", testDir.toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> folders = folderService.getFoldersForUser(userId);
            Folder activeFolder = folders.get(folders.size() - 1);

            monitorService.startMonitoring(activeFolder);
            Thread.sleep(500);

            // G. Existing CREATE remains unchanged (also sets up baseline for modifications)
            Path file1 = testDir.resolve("file1.txt");
            Files.writeString(file1, "Init");
            Thread.sleep(2000); // Wait for CREATE + initial spurious MODIFY events to clear
            int baseBackups1 = countBackups(backupService, userId, "file1.txt");
            env.assertTrue("G. Initial CREATE works", baseBackups1 >= 1);

            // A. One MODIFY event -> exactly one backup
            Files.writeString(file1, "Modify A");
            Thread.sleep(1000); // Wait for debounce (500ms) + execution
            int backupsA = countBackups(backupService, userId, "file1.txt") - baseBackups1;
            env.assertTrue("A. Single logical modify generates 1 backup version", backupsA == 1);

            // B. Multiple MODIFY events for the same file within 500ms -> exactly one backup version
            int baseB = countBackups(backupService, userId, "file1.txt");
            for (int i = 0; i < 5; i++) {
                Files.writeString(file1, "Modify B" + i);
                Thread.sleep(50); // fast consecutive modifies
            }
            Thread.sleep(1000);
            int backupsB = countBackups(backupService, userId, "file1.txt") - baseB;
            env.assertTrue("B. Multiple rapid modifies generate exactly 1 backup version", backupsB == 1);

            // C. MODIFY events for two different files within 500ms -> each gets its own backup
            Path file2 = testDir.resolve("file2.txt");
            Files.writeString(file2, "Init 2");
            Thread.sleep(2000);
            int base1C = countBackups(backupService, userId, "file1.txt");
            int base2C = countBackups(backupService, userId, "file2.txt");

            Files.writeString(file1, "Modify 1C");
            Files.writeString(file2, "Modify 2C");
            Thread.sleep(1000);

            int backups1C = countBackups(backupService, userId, "file1.txt") - base1C;
            int backups2C = countBackups(backupService, userId, "file2.txt") - base2C;
            env.assertTrue("C. Concurrent modifies on different files both backed up", backups1C == 1 && backups2C == 1);

            // D. MODIFY events separated by more than 500ms -> separate versions
            int baseD = countBackups(backupService, userId, "file1.txt");
            Files.writeString(file1, "Modify D1");
            Thread.sleep(700);
            Files.writeString(file1, "Modify D2");
            Thread.sleep(1000);
            int backupsD = countBackups(backupService, userId, "file1.txt") - baseD;
            env.assertTrue("D. Modifies separated by >500ms generate separate versions", backupsD == 2);

            // E. Stop monitoring while a MODIFY debounce is pending -> no backup is created
            Path file3 = testDir.resolve("file3.txt");
            Files.writeString(file3, "Init 3");
            Thread.sleep(2000);
            int base3E = countBackups(backupService, userId, "file3.txt");
            
            Files.writeString(file3, "Modify E");
            monitorService.stopMonitoring(testDir.toString()); // Stop immediately
            Thread.sleep(1000);
            int backups3E = countBackups(backupService, userId, "file3.txt") - base3E;
            env.assertTrue("E. Pending debounce cancelled on stopMonitoring", backups3E == 0);

            // F. Restore suppression still prevents restore-generated MODIFY/CREATE events from creating unwanted versions.
            // Restart monitoring first
            monitorService.startMonitoring(activeFolder);
            Thread.sleep(500);
            
            List<Backup> allForF = backupService.getBackupsForUser(userId);
            Backup toRestore = allForF.stream().filter(b -> b.getFileName().equals("file1.txt") && b.getUploadStatus().equals("UPLOADED")).findFirst().orElse(null);
            if (toRestore != null) {
                int base1F = countBackups(backupService, userId, "file1.txt");
                boolean restored = backupService.restoreBackup(toRestore);
                env.assertTrue("Restore completed", restored);
                Thread.sleep(2000); // Wait to see if watch service generates backups
                
                // We expect only 1 new backup (the RESTORE_BACKUP preservation), but no standard MODIFY/CREATE backups
                List<Backup> afterF = backupService.getBackupsForUser(userId);
                long restorePreservations = afterF.stream().filter(b -> b.getFileName().equals("file1.txt") && b.getEventType().equals("RESTORE_BACKUP") && b.getId() > toRestore.getId()).count();
                int totalNewBackups = countBackups(backupService, userId, "file1.txt") - base1F;
                
                env.assertTrue("F. Restore suppression works (only RESTORE_BACKUP created)", totalNewBackups == 0);
            } else {
                env.assertTrue("F. Skipped (No uploaded backup)", false);
            }
            
            // G (continued). DELETE behavior remains unchanged
            int base1G = countBackups(backupService, userId, "file1.txt");
            Files.delete(file1);
            Thread.sleep(1000);
            List<Backup> afterG = backupService.getBackupsForUser(userId);
            boolean hasDelete = afterG.stream().anyMatch(b -> b.getFileName().equals("file1.txt") && b.getEventType().equals("DELETED") && b.getId() > base1G);
            env.assertTrue("G. DELETE behavior unchanged", hasDelete);

            monitorService.stopAll();
            backupService.shutdown();
            env.printSummary("TestModifyDebounce");
            System.exit(env.allPassed() ? 0 : 1);
        }
    }
    
    private static int countBackups(BackupService backupService, int userId, String fileName) {
        return (int) backupService.getBackupsForUser(userId).stream()
                .filter(b -> b.getFileName().equals(fileName))
                .count();
    }
}
