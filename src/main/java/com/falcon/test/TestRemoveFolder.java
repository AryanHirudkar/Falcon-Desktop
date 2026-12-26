package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;
import com.falcon.services.SupabaseStorageService;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

public class TestRemoveFolder {
    
    public static void main(String[] args) throws Exception {
        System.out.println("Starting Remove Folder Test...");
        
        // 1. Initialize DB and Services
        DatabaseManager.initialize();
        int userId = getOrCreateTestUser();
        
        SupabaseStorageService supabase = new IsolatedTestEnv.InMemoryStorage();
        BackupService backupService = new BackupService(supabase);
        FolderMonitorService monitorService = new FolderMonitorService(backupService);
        FolderService folderService = new FolderService();
        
        // 2. Setup Test Folders on Disk (use temp dirs outside data/ to avoid monitor exclusion)
        Path tempRoot = Files.createTempDirectory("falcon_removefolder_test_");
        Path pathA = tempRoot.resolve("TestFolderA").toAbsolutePath().normalize();
        Path pathB = tempRoot.resolve("TestFolderB").toAbsolutePath().normalize();
        Files.createDirectories(pathA);
        Files.createDirectories(pathB);
        System.out.println("Created test folders on disk.");
        
        // 3. Add folders to Falcon (DB + Monitor)
        String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        Folder fA = new Folder(userId, "TestFolderA", pathA.toString(), now);
        Folder fB = new Folder(userId, "TestFolderB", pathB.toString(), now);
        
        if (!folderService.folderExists(userId, pathA.toString())) folderService.addFolder(fA);
        if (!folderService.folderExists(userId, pathB.toString())) folderService.addFolder(fB);
        
        List<Folder> folders = folderService.getFoldersForUser(userId);
        Folder activeA = folders.stream().filter(f -> f.getFolderName().equals("TestFolderA")).findFirst().get();
        Folder activeB = folders.stream().filter(f -> f.getFolderName().equals("TestFolderB")).findFirst().get();
        
        monitorService.startMonitoring(activeA);
        monitorService.startMonitoring(activeB);
        System.out.println("Started monitoring TestFolderA and TestFolderB.");
        
        // Give monitor time to register
        Thread.sleep(1000); 
        
        // 4. Create initial files to trigger backups
        createFile(pathA.resolve("fileA1.txt"));
        createFile(pathB.resolve("fileB1.txt"));
        System.out.println("Created initial files. Waiting for backups...");
        Thread.sleep(3000); // wait for watch events
        
        int backupsA_before = getBackupCount(activeA.getId());
        System.out.println("Backups for TestFolderA before removal: " + backupsA_before);
        
        // 5. Remove TestFolderA
        System.out.println("Removing TestFolderA...");
        monitorService.stopMonitoring(activeA.getFolderPath());
        boolean removed = folderService.removeFolder(activeA.getId(), userId);
        System.out.println("Remove from DB success: " + removed);
        
        // 6. Verify Post-Removal State
        boolean dirExists = Files.exists(pathA);
        System.out.println("TestFolderA still exists on disk: " + dirExists);
        
        List<Folder> foldersAfter = folderService.getFoldersForUser(userId);
        boolean inDb = foldersAfter.stream().anyMatch(f -> f.getFolderName().equals("TestFolderA"));
        System.out.println("TestFolderA exists in DB: " + inDb);
        
        // 7. Test Monitoring After Removal
        System.out.println("Modifying files after removal...");
        createFile(pathA.resolve("fileA2.txt"));
        createFile(pathB.resolve("fileB2.txt"));
        Thread.sleep(3000); // wait for watch events
        
        int backupsA_after = getBackupCount(activeA.getId());
        int backupsB_after = getBackupCount(activeB.getId());
        
        System.out.println("Backups for TestFolderA after removal & modification: " + backupsA_after);
        System.out.println("Backups for TestFolderB after modification: " + backupsB_after);
        
        if (backupsA_after > backupsA_before) {
            System.err.println("TEST FAILED: TestFolderA was backed up after removal!");
        } else {
            System.out.println("SUCCESS: TestFolderA was NOT backed up.");
        }
        
        if (backupsB_after == 0) {
            System.err.println("TEST FAILED: TestFolderB was NOT backed up!");
        } else {
            System.out.println("SUCCESS: TestFolderB WAS backed up.");
        }
        
        // Cleanup
        monitorService.stopAll();
        backupService.shutdown();
        System.exit(0);
    }
    
    private static void createFile(Path p) throws IOException {
        try (FileWriter fw = new FileWriter(p.toFile())) {
            fw.write("test data " + System.currentTimeMillis());
        }
    }
    
    private static int getBackupCount(int folderId) throws SQLException {
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement("SELECT COUNT(*) FROM backups WHERE folder_id = ?")) {
            pstmt.setInt(1, folderId);
            ResultSet rs = pstmt.executeQuery();
            return rs.next() ? rs.getInt(1) : 0;
        }
    }
    
    private static int getOrCreateTestUser() throws SQLException {
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement("SELECT id FROM users WHERE username = 'removefoldertestuser'")) {
            ResultSet rs = pstmt.executeQuery();
            if (rs.next()) {
                int uid = rs.getInt(1);
                // Clean up old test folders to avoid hitting the 7-repo premium limit
                try (PreparedStatement del = conn.prepareStatement(
                         "DELETE FROM folders WHERE user_id = ? AND folder_name IN ('TestFolderA', 'TestFolderB')")) {
                    del.setInt(1, uid);
                    del.executeUpdate();
                }
                return uid;
            }
        }
        
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(
                 "INSERT INTO users (username, email, password, created_at, is_premium) VALUES ('removefoldertestuser', 'fixture-cb104d4f2336@example.invalid', 'pass', '2026-01-01 00:00:00', 1)")) {
            pstmt.executeUpdate();
        }
        return getOrCreateTestUser();
    }
}
