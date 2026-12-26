package com.falcon.services;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Download;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;

public class DownloadService {

    private boolean isUserPremium(int userId) {
        String sql = "SELECT is_premium FROM users WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) return rs.getBoolean("is_premium");
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return false;
    }

    private final NotificationService notificationService = new NotificationService();

    public void recordDownload(int userId, String filename, String sourcePath, int version, String ownerUsername, String localPath) {
        String sql = "INSERT INTO downloads (user_id, filename, source_path, version, owner_username, local_path, downloaded_at) VALUES (?, ?, ?, ?, ?, ?, datetime('now'))";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setInt(1, userId);
            pstmt.setString(2, filename);
            pstmt.setString(3, sourcePath);
            pstmt.setInt(4, version);
            pstmt.setString(5, ownerUsername);
            pstmt.setString(6, localPath);
            if (pstmt.executeUpdate() > 0) {
                Integer downloadId = null;
                try (ResultSet keys = pstmt.getGeneratedKeys()) {
                    if (keys.next()) {
                        downloadId = keys.getInt(1);
                    }
                }
                String fromInfo = (ownerUsername != null && !ownerUsername.isBlank()) ? " from " + ownerUsername : "";
                notificationService.createNotification(
                    userId,
                    "File Downloaded",
                    "Downloaded " + (filename != null ? filename : "file") + " \u00B7 v" + version + fromInfo + ".",
                    "DOWNLOAD",
                    downloadId
                );
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public List<Download> getDownloads(int userId) throws Exception {
        if (!isUserPremium(userId)) throw new Exception("FREE_PLAN_LIMIT");
        
        List<Download> downloads = new ArrayList<>();
        String sql = "SELECT * FROM downloads WHERE user_id = ? ORDER BY downloaded_at DESC";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    downloads.add(new Download(
                            rs.getInt("id"),
                            rs.getInt("user_id"),
                            rs.getString("filename"),
                            rs.getString("source_path"),
                            rs.getInt("version"),
                            rs.getString("owner_username"),
                            rs.getString("local_path"),
                            rs.getString("downloaded_at")
                    ));
                }
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return downloads;
    }
}
