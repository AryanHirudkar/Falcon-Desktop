package com.falcon.test;

import com.falcon.services.*;
import com.falcon.models.*;
import com.falcon.database.DatabaseManager;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.ArrayList;

public class TestShareDialogFlow {
    public static void main(String[] args) throws Exception {
        DatabaseManager.initialize();
        SupabaseStorageService sup = new SupabaseStorageService() {
            @Override
            public boolean uploadFile(Path localPath, String remotePath) { return true; }
        };
        UserService us = new UserService();
        FolderService fs = new FolderService();
        BackupService bs = new BackupService(sup);
        ShareService ss = new ShareService(sup);

        // create user
        String email = "shareuiflow" + System.currentTimeMillis() + "@test.com";
        String username = "shareuiflow" + System.currentTimeMillis();
        User newUser = new User(username, email, "password123", "2026-01-01");
        us.createUser(newUser);
        User u = us.authenticateUser(username, "password123");

        // create folder
        Folder f = new Folder(u.getId(), "testfolder", "C:\\testdir", "2026-01-01");
        fs.addFolder(f);
        int folderId = 0;
        for (Folder folder : fs.getFoldersForUser(u.getId())) {
            if (folder.getFolderName().equals("testfolder")) { folderId = folder.getId(); break; }
        }

        // simulate backup creation using SQL
        String sql = "INSERT INTO backups (user_id, folder_id, file_name, original_path, remote_path, event_type, version, upload_status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try(java.sql.Connection conn = DatabaseManager.getConnection(); java.sql.PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, u.getId());
            pstmt.setInt(2, folderId);
            pstmt.setString(3, "doc.txt");
            pstmt.setString(4, "C:\\testdir\\doc.txt");
            pstmt.setString(5, "remote/doc1");
            pstmt.setString(6, "CREATED");
            pstmt.setInt(7, 1);
            pstmt.setString(8, "UPLOADED");
            pstmt.setString(9, "2026-01-01 10:00:00");
            pstmt.executeUpdate();
            
            pstmt.setInt(7, 2);
            pstmt.setString(6, "MODIFIED");
            pstmt.setString(9, "2026-01-01 10:05:00");
            pstmt.executeUpdate();
            
            pstmt.setString(4, "C:\\testdir2\\doc.txt");
            pstmt.setString(5, "remote/doc3");
            pstmt.setInt(7, 1);
            pstmt.setString(6, "CREATED");
            pstmt.setString(9, "2026-01-01 10:10:00");
            pstmt.executeUpdate();
        }

        List<Backup> all = ss.getShareableBackups(u.getId());
        
        // Simulating the UI logic step 1: List Actual Files
        Map<String, List<Backup>> grouped = new LinkedHashMap<>();
        for (Backup b : all) {
            grouped.computeIfAbsent(b.getOriginalPath(), k -> new ArrayList<>()).add(b);
        }

        System.out.println("Step 4: Confirm file-selection step lists actual files:");
        for (String originalPath : grouped.keySet()) {
            System.out.println(" - " + originalPath);
        }
        
        if (!grouped.containsKey("C:\\testdir\\doc.txt") || !grouped.containsKey("C:\\testdir2\\doc.txt")) {
            System.err.println("FAILED: Missing expected files in selection.");
            System.exit(1);
        }

        System.out.println("\nStep 5 & 6: Select exact file from history and confirm version-selection shows ONLY that file's versions");
        List<Backup> file1Backups = grouped.get("C:\\testdir\\doc.txt");
        boolean foundOtherFile = false;
        boolean hasV1 = false;
        boolean hasV2 = false;
        for (Backup b : file1Backups) {
            System.out.println(" Version option: " + b.getFileName() + " v" + b.getVersion());
            if (b.getOriginalPath().equals("C:\\testdir2\\doc.txt")) {
                foundOtherFile = true;
            }
            if (b.getVersion() == 1) hasV1 = true;
            if (b.getVersion() == 2) hasV2 = true;
        }
        
        if (file1Backups.size() == 2 && !foundOtherFile && hasV1 && hasV2) {
            System.out.println("PASS: Only correct versions shown (Version 1 and Version 2), no bleed-over from the duplicate file.");
        } else {
            System.err.println("FAILED: Version list contained wrong files or missed expected versions.");
            System.exit(1);
        }
        
        System.out.println("\nStep 7 & 8: Select one version and verify backup_id is exact");
        Backup selectedBackup = file1Backups.get(1); // select v2
        System.out.println(" User selected: " + selectedBackup.getFileName() + " \u00B7 v" + selectedBackup.getVersion());
        System.out.println(" Selected backup_id: " + selectedBackup.getId());
        
        // Check that creating share uses the correct ID
        Share sentShare = ss.createShare(u.getId(), selectedBackup.getId(), "PUBLIC", null);
        if (sentShare != null && sentShare.getFileName().equals("doc.txt") && sentShare.getVersion() == 2) {
            System.out.println("PASS: Share created with exact backup_id and correct metadata.");
        } else {
            System.err.println("FAILED: Share created with wrong backup_id or metadata.");
            System.exit(1);
        }
        
        System.out.println("\nAll TestShareDialogFlow verifications passed!");
        System.exit(0);
    }
}
