package com.falcon.test;

import com.falcon.services.*;
import com.falcon.models.*;
import com.falcon.database.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;

public class TestShareProductRules {
    public static void main(String[] args) {
        try {
            System.out.println("Running TestShareProductRules...");
            DatabaseManager.initialize();
            ShareService shareService = new ShareService(null);
            
            int testUserId = 9992;
            int activeFolderId = 8882;
            int deletedFolderId = 8883;

            // Cleanup first
            try (Connection conn = DatabaseManager.getConnection();
                 Statement stmt = conn.createStatement()) {
                stmt.execute("DELETE FROM backups WHERE user_id = " + testUserId);
                stmt.execute("DELETE FROM folders WHERE user_id = " + testUserId);
            }

            // Create active folder
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement pstmt = conn.prepareStatement("INSERT INTO folders (id, user_id, folder_name, folder_path, created_at) VALUES (?, ?, ?, ?, '2026-01-01')")) {
                pstmt.setInt(1, activeFolderId);
                pstmt.setInt(2, testUserId);
                pstmt.setString(3, "ActiveFolder");
                pstmt.setString(4, "C:\\test\\active");
                pstmt.executeUpdate();
            }

            String insertBackup = "INSERT INTO backups (user_id, folder_id, file_name, original_path, remote_path, event_type, version, upload_status, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, '2026-01-01')";
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement pstmt = conn.prepareStatement(insertBackup)) {
                
                // 1. Valid remotely backed-up version (active folder)
                pstmt.setInt(1, testUserId);
                pstmt.setInt(2, activeFolderId);
                pstmt.setString(3, "remote_valid.txt");
                pstmt.setString(4, "C:\\test\\active\\remote_valid.txt");
                pstmt.setString(5, "supabase/path/1");
                pstmt.setString(6, "CREATED");
                pstmt.setInt(7, 1);
                pstmt.setString(8, "UPLOADED");
                pstmt.addBatch();

                // 2. Version without a valid remote backup (local only / FAILED)
                pstmt.setInt(1, testUserId);
                pstmt.setInt(2, activeFolderId);
                pstmt.setString(3, "local_only.txt");
                pstmt.setString(4, "C:\\test\\active\\local_only.txt");
                pstmt.setString(5, null);
                pstmt.setString(6, "CREATED");
                pstmt.setInt(7, 1);
                pstmt.setString(8, "FAILED");
                pstmt.addBatch();

                // 3. Valid remotely backed-up version (deleted folder -> previously monitored)
                // Note: folder is not in the folders table, simulating deletion
                pstmt.setInt(1, testUserId);
                pstmt.setInt(2, deletedFolderId);
                pstmt.setString(3, "prev_monitored.txt");
                pstmt.setString(4, "C:\\test\\deleted\\prev_monitored.txt");
                pstmt.setString(5, "supabase/path/2");
                pstmt.setString(6, "CREATED");
                pstmt.setInt(7, 1);
                pstmt.setString(8, "UPLOADED");
                pstmt.addBatch();

                pstmt.executeBatch();
            }

            List<Backup> shareable = shareService.getShareableBackups(testUserId);
            
            System.out.println("Returned shareable backups: " + shareable.size());
            
            boolean foundValid = false;
            boolean foundPrevMonitored = false;
            boolean foundLocalOnly = false;

            for (Backup b : shareable) {
                if ("remote_valid.txt".equals(b.getFileName())) foundValid = true;
                if ("prev_monitored.txt".equals(b.getFileName())) foundPrevMonitored = true;
                if ("local_only.txt".equals(b.getFileName())) foundLocalOnly = true;
            }

            if (!foundValid) throw new RuntimeException("Missing valid remote backup");
            if (!foundPrevMonitored) throw new RuntimeException("Missing previously monitored backup");
            if (foundLocalOnly) throw new RuntimeException("Incorrectly returned local-only backup");
            
            if (shareable.size() != 2) {
                throw new RuntimeException("Expected exactly 2 shareable backups, got " + shareable.size());
            }

            System.out.println("PASS: Only files with valid remote Supabase Storage paths are shareable.");
            System.out.println("PASS: Previously Monitored versions remain shareable.");
            System.out.println("PASS: Arbitrary local files (or FAILED uploads) do not appear.");

        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }
}
