package com.falcon.test;

import com.falcon.services.ShareService;
import com.falcon.services.SupabaseStorageService;
import com.falcon.services.BackupService;
import com.falcon.models.Backup;
import com.falcon.database.DatabaseManager;
import java.util.List;
import java.sql.*;

public class TestDiag {
    public static void main(String[] args) throws Exception {
        DatabaseManager.initialize();
        SupabaseStorageService sup = new SupabaseStorageService();
        ShareService ss = new ShareService(sup);

        String sql = "SELECT b.*, f.folder_name FROM backups b JOIN folders f ON b.folder_id = f.id WHERE b.user_id = 6 AND b.upload_status = 'UPLOADED' AND b.remote_path IS NOT NULL AND TRIM(b.remote_path) != '' AND b.event_type != 'DELETED' ORDER BY b.file_name, b.version";
        try (Connection conn = DatabaseManager.getConnection();
             Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery(sql)) {
            while (rs.next()) {
                System.out.println("Returned: " + rs.getInt("id") + ", " + rs.getString("folder_name"));
            }
        }
    }
}
