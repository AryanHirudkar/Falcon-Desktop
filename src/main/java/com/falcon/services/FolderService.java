package com.falcon.services;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Folder;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

public class FolderService {

    private final ActivityService activityService = new ActivityService();

    private final UserService userService = new UserService();

    public boolean addFolder(Folder folder) throws com.falcon.exceptions.LimitExceededException {
        // Enforce repository limits
        try {
            com.falcon.models.User user = userService.findById(folder.getUserId());
            if (user != null) {
                int maxRepos = com.falcon.models.PlanLimits.getMaxRepositories(user.isPremium());
                int currentRepos = getFoldersForUser(folder.getUserId()).size();
                if (currentRepos >= maxRepos) {
                    throw new com.falcon.exceptions.LimitExceededException(
                        "Repository limit reached. " + (user.isPremium() ? "Premium" : "Free") + " users can track a maximum of " + maxRepos + " repositories."
                    );
                }
            }
        } catch (java.sql.SQLException e) {
            e.printStackTrace();
            return false;
        }

        String sql = "INSERT INTO folders (user_id, folder_name, folder_path, created_at) VALUES (?, ?, ?, ?)";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setInt(1, folder.getUserId());
            pstmt.setString(2, folder.getFolderName());
            pstmt.setString(3, folder.getFolderPath());
            pstmt.setString(4, folder.getCreatedAt());
            
            boolean success = pstmt.executeUpdate() > 0;
            if (success) {
                activityService.recordActivity(folder.getUserId(), "FOLDER_ADDED",
                    "Folder added", folder.getFolderName());
            }
            return success;
            
        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    public boolean folderExists(int userId, String folderPath) {
        String sql = "SELECT 1 FROM folders WHERE user_id = ? AND folder_path = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setInt(1, userId);
            pstmt.setString(2, folderPath);
            
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next();
            }
            
        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }

    public List<Folder> getFoldersForUser(int userId) {
        List<Folder> folders = new ArrayList<>();
        String sql = "SELECT id, user_id, folder_name, folder_path, created_at FROM folders WHERE user_id = ?";
        
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setInt(1, userId);
            
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    Folder f = new Folder(
                        rs.getInt("id"),
                        rs.getInt("user_id"),
                        rs.getString("folder_name"),
                        rs.getString("folder_path"),
                        rs.getString("created_at")
                    );
                    folders.add(f);
                }
            }
            
        } catch (SQLException e) {
            e.printStackTrace();
        }
        
        return folders;
    }

    public boolean removeFolder(int folderId, int userId) {
        // Look up folder name before deleting
        String folderName = null;
        String lookupSql = "SELECT folder_name FROM folders WHERE id = ? AND user_id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(lookupSql)) {
            pstmt.setInt(1, folderId);
            pstmt.setInt(2, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    folderName = rs.getString("folder_name");
                }
            }
        } catch (SQLException e) {
            // proceed with delete even if name lookup fails
        }

        String sql = "DELETE FROM folders WHERE id = ? AND user_id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            
            pstmt.setInt(1, folderId);
            pstmt.setInt(2, userId);
            
            boolean success = pstmt.executeUpdate() > 0;
            if (success) {
                activityService.recordActivity(userId, "FOLDER_REMOVED",
                    "Folder removed", folderName != null ? folderName : "Folder #" + folderId);
            }
            return success;
            
        } catch (SQLException e) {
            e.printStackTrace();
            return false;
        }
    }
}
