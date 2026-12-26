package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

public class TestVersionLabels {

    public static void main(String[] args) throws Exception {
        System.out.println("Starting Version Labels Tests (isolated)...");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            BackupService backupService = new BackupService(IsolatedTestEnv.stubStorage());
            FolderService folderService = new FolderService();

            int userId1 = env.createUser("user1", "fixture-a8cc79d8407a@example.invalid");
            Path folderPath = env.createDirectory("LabelFolder");
            Folder f1 = new Folder(userId1, "Project1", folderPath.toString(), env.now());
            folderService.addFolder(f1);
            f1 = folderService.getFoldersForUser(userId1).get(0);

            Path file = folderPath.resolve("data.txt");
            Files.writeString(file, "v1");
            backupService.createBackup(f1, file, "CREATED");
            
            List<Backup> backups = backupService.getBackupsForUser(userId1);
            env.assertTrue("Backup created", backups.size() == 1);
            Backup b1 = backups.get(0);
            
            env.assertTrue("Label defaults to null", b1.getLabel() == null);
            env.assertTrue("Note defaults to null", b1.getNote() == null);

            // 1. Add label and note
            boolean updated = backupService.updateVersionMetadata(b1.getId(), userId1, "Initial Commit", "This is the first version.");
            env.assertTrue("updateVersionMetadata succeeded", updated);
            
            backups = backupService.getBackupsForUser(userId1);
            b1 = backups.get(0);
            env.assertTrue("Label saved", "Initial Commit".equals(b1.getLabel()));
            env.assertTrue("Note saved", "This is the first version.".equals(b1.getNote()));

            // 2. Clear label and note
            boolean cleared = backupService.updateVersionMetadata(b1.getId(), userId1, null, "");
            env.assertTrue("updateVersionMetadata clear succeeded", cleared);
            
            backups = backupService.getBackupsForUser(userId1);
            b1 = backups.get(0);
            env.assertTrue("Label cleared", b1.getLabel() == null);
            env.assertTrue("Note cleared (empty string is null)", b1.getNote() == null || b1.getNote().isEmpty());

            // 3. Authorization / Ownership
            int userId2 = env.createUser("user2", "fixture-706150f3ef81@example.invalid");
            boolean hacked = backupService.updateVersionMetadata(b1.getId(), userId2, "Hacked", "Hacked Note");
            env.assertTrue("Cannot edit another user's backup metadata", !hacked);

            backups = backupService.getBackupsForUser(userId1);
            b1 = backups.get(0);
            env.assertTrue("Metadata was not altered by unauthorized user", b1.getLabel() == null);

            env.printSummary("TestVersionLabels");
            if (!env.allPassed()) {
                System.exit(1);
            }
        }
    }
}
