package com.falcon.test;

import com.falcon.services.BackupService;
import com.falcon.services.ShareService;
import com.falcon.services.SupabaseStorageService;
import com.falcon.models.Backup;
import com.falcon.database.DatabaseManager;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

public class TestDiag4 {
    public static void main(String[] args) throws Exception {
        DatabaseManager.initialize();
        String sql = "SELECT * FROM backups WHERE upload_status = 'UPLOADED' AND event_type != 'DELETED'";
        try (Connection conn = DatabaseManager.getConnection(); PreparedStatement pstmt = conn.prepareStatement(sql)) {
            ResultSet rs = pstmt.executeQuery();
            int count = 0;
            while (rs.next()) {
                System.out.println("Valid Backup: id=" + rs.getInt("id") + " path=" + rs.getString("original_path"));
                count++;
            }
            System.out.println("Total UPLOADED non-DELETED backups: " + count);
        }
    }
}
