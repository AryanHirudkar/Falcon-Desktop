package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;
import com.falcon.services.SupabaseStorageService;

import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

public class TestRestore {
    
    public static void main(String[] args) throws Exception {
        System.out.println("Starting Restore Functionality Test...");
        
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            exerciseRestore(env);
        }
    }

    private static void exerciseRestore(IsolatedTestEnv env) throws Exception {
        int userId = env.createUser("restoretest", "restore@example.invalid");
        RegressionCloudFixture.signIn(env, userId);
        SupabaseStorageService supabase = new IsolatedTestEnv.InMemoryStorage();
        BackupService backupService = new BackupService(supabase);
        FolderMonitorService monitorService = new FolderMonitorService(backupService, 200L);
        FolderService folderService = new FolderService();
        
        Path testDir = env.createDirectory("RestoreTestDir");
        Files.createDirectories(testDir);
        
        String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        Folder testFolder = new Folder(userId, "RestoreTestDir", testDir.toString(), now);
        
        for (Folder existing : folderService.getFoldersForUser(userId)) {
            folderService.removeFolder(existing.getId(), userId);
        }
        
        if (!folderService.folderExists(userId, testDir.toString())) {
            folderService.addFolder(testFolder);
        }
        
        Folder activeFolder = folderService.getFoldersForUser(userId).stream()
                .filter(f -> f.getFolderPath().equals(testDir.toString())).findFirst().get();
                
        try {
            monitorService.startMonitoring(activeFolder);
            Thread.sleep(1000);

            // Setup Unrelated File (Edge Case D)
            Path unrelatedFile = testDir.resolve("unrelated.txt");
            writeToFile(unrelatedFile, "Unrelated Content");
            Thread.sleep(1000);

            System.out.println("\n--- Step 2-5: Version 1 & 2 Creation ---");
            Path testFile = testDir.resolve("test.txt");
            writeToFile(testFile, "Version 1");
            Thread.sleep(2000); // Allow monitor

            writeToFile(testFile, "Version 2");
            Thread.sleep(2000);

            System.out.println("\n--- Step 6-7: Verify Historical Versions ---");
            List<Backup> restorable = backupService.getRestorableBackups(userId);
            List<Backup> testFileBackups = restorable.stream()
                    .filter(b -> b.getFileName().equals("test.txt") && b.getFolderId() == activeFolder.getId()).toList();

            System.out.println("Restorable versions found: " + testFileBackups.size());
            if (testFileBackups.size() < 2) {
                throw new RuntimeException("Missing historical versions!");
            }

            Backup v1Backup = testFileBackups.stream().filter(b -> b.getVersion() == 1).findFirst().get();
            Backup v2Backup = testFileBackups.stream().filter(b -> b.getVersion() == 2).findFirst().get();

            System.out.println("\n--- Step 8-12: Restore Version 1 ---");
            boolean success = backupService.restoreBackup(v1Backup);
            System.out.println("Restore V1 Success: " + success);

            String currentContent = new String(Files.readAllBytes(testFile)).trim();
            System.out.println("File Content After Restore: " + currentContent);
            require(success && currentContent.equals("Version 1"), "Restored version 1 matches its original contents");

            // Wait briefly for monitor to potentially detect the restore
            Thread.sleep(2000); 

            List<Backup> versionsAfterRestore = backupService.getBackupsForFile(activeFolder.getId(), testFile.toString());
            require(versionsAfterRestore.size() == 2, "Restore did not create a new version");
            require(versionsAfterRestore.stream().anyMatch(b -> b.getVersion() == 1 && b.isActive()),
                    "Restoring version 1 marked it active");

            String unrelatedContent = new String(Files.readAllBytes(unrelatedFile)).trim();
            require(unrelatedContent.equals("Unrelated Content"), "Restore left unrelated files untouched");

            System.out.println("\n--- Edge Case A: Restore when deleted locally ---");
            Files.delete(testFile);
            Thread.sleep(2000);
            boolean successDeleted = backupService.restoreBackup(v2Backup);
            System.out.println("Restore V2 after deletion Success: " + successDeleted);
            System.out.println("File exists: " + Files.exists(testFile));
            require(successDeleted && Files.readString(testFile).equals("Version 2"), "Restored deleted file to version 2");

            System.out.println("\n--- Edge Case C: Restore failure handling (Missing source) ---");
            Backup mockCorrupted = new Backup(userId, activeFolder.getId(), "test.txt", testFile.toString(), 
                    "data/nonexistent.backup", null, "CREATED", 99, "PENDING", now);
            boolean corruptedSuccess = backupService.restoreBackup(mockCorrupted);
            require(!corruptedSuccess && Files.readString(testFile).equals("Version 2"),
                    "A missing source did not overwrite the restored file");

        } finally {
            monitorService.stopAll();
            backupService.shutdown();
        }
        System.out.println("Test Complete.");
    }
    
    private static void writeToFile(Path p, String content) throws IOException {
        try (FileWriter fw = new FileWriter(p.toFile())) {
            fw.write(content);
        }
    }
    
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
        System.out.println("PASS: " + message);
    }
}
