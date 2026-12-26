package com.falcon.test;

import com.falcon.services.*;
import com.falcon.models.*;
import com.falcon.database.DatabaseManager;
import java.nio.file.Path;
import java.util.List;

public class TestDiag5 {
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

        // Create user
        User newUser = new User("testshareuser", "fixture-25b9e018e4e5@example.invalid", "password", "2026-01-01");
        us.createUser(newUser);
        User u = us.authenticateUser("testshareuser", "password");

        // Create folder
        Folder f = new Folder(u.getId(), "testsharefolder", "C:\\testshare", "2026-01-01");
        fs.addFolder(f);
        int folderId = 0;
        for (Folder folder : fs.getFoldersForUser(u.getId())) {
            if (folder.getFolderName().equals("testsharefolder")) { folderId = folder.getId(); break; }
        }

        // Create backup using SQL
        String sql = "INSERT INTO backups (user_id, folder_id, file_name, original_path, remote_path, event_type, version, upload_status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)";
        try(java.sql.Connection conn = DatabaseManager.getConnection(); java.sql.PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, u.getId());
            pstmt.setInt(2, folderId);
            pstmt.setString(3, "testdoc.txt");
            pstmt.setString(4, "C:\\testshare\\testdoc.txt");
            pstmt.setString(5, "remote/path.txt");
            pstmt.setString(6, "CREATED");
            pstmt.setInt(7, 1);
            pstmt.setString(8, "UPLOADED");
            pstmt.setString(9, "2026-01-01");
            pstmt.executeUpdate();
        }

        List<Backup> all = bs.getBackupsForUser(u.getId());
        List<Backup> shareable = ss.getShareableBackups(u.getId());

        System.out.println("History visible: " + all.size());
        System.out.println("Shareable: " + shareable.size());
        if (shareable.isEmpty()) {
            System.out.println("BUG CONFIRMED: Shareable is empty!");
        } else {
            System.out.println("NO BUG: It returned " + shareable.size() + " items.");
        }
    }
}
