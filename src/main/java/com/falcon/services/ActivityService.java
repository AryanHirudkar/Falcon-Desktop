package com.falcon.services;

import com.falcon.database.DatabaseManager;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

public class ActivityService {
    static final String BACKUP_RETRY = "Couldn't back up the file. Check your connection and try again.";
    static final String BACKUP_DISK = "Couldn't prepare the backup. Check disk space and file permissions.";
    static final String BACKUP_FOLDER = "Couldn't save the backup. Check local disk space and try again.";
    static final String BACKUP_RETENTION = "Couldn't remove an older backup. Your saved versions are still available.";
    private static final String UPLOAD_SIZE = "This file is too large to back up.";
    private static final String STORAGE_CAPACITY = "Cloud storage is full. Free up space and try again.";
    private static final String SIGN_IN_AGAIN = "Sign in again to continue backing up.";

    static String uploadError(int status) {
        return switch (status) {
            case 401 -> SIGN_IN_AGAIN;
            case 413 -> UPLOAD_SIZE;
            case 507 -> STORAGE_CAPACITY;
            default -> BACKUP_RETRY;
        };
    }

    static String safeBackupDetails(String details) {
        return switch (details) {
            case BACKUP_DISK, BACKUP_FOLDER, BACKUP_RETENTION, UPLOAD_SIZE, STORAGE_CAPACITY, SIGN_IN_AGAIN -> details;
            case null, default -> BACKUP_RETRY;
        };
    }

    private static final DateTimeFormatter TIMESTAMP_FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final NotificationService notificationService = new NotificationService();

    /**
     * Records a new activity for the given user.
     * Records the outcome of a completed operation.
     */
    public void recordActivity(int userId, String activityType, String title, String details) {
        if ("UPLOAD_FAILED".equals(activityType)) details = safeBackupDetails(details);
        String sql = """
            INSERT INTO activity_log (user_id, activity_type, title, details, created_at)
            VALUES (?, ?, ?, ?, ?)
            """;

        String createdAt = LocalDateTime.now().format(TIMESTAMP_FORMAT);

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, userId);
            pstmt.setString(2, activityType);
            pstmt.setString(3, title);
            pstmt.setString(4, details);
            pstmt.setString(5, createdAt);

            pstmt.executeUpdate();
            recordNotificationForActivity(userId, activityType, title, details);
        } catch (SQLException e) {
            System.err.println("[ACTIVITY] Failed to record activity: " + e.getMessage());
            e.printStackTrace();
        }
    }

    private void recordNotificationForActivity(int userId, String activityType, String title, String details) {
        if (userId <= 0 || activityType == null) return;
        String detailText = (details != null && !details.isBlank()) ? details : title;
        switch (activityType) {
            case "UPLOAD_FAILED" -> notificationService.createNotification(
                userId, title, detailText, "BACKUP", null);
            case "FOLDER_ADDED" -> notificationService.createNotification(
                userId, "Repository Added", "Now monitoring " + detailText + ".", "REPOSITORY", null);
            case "FOLDER_REMOVED" -> notificationService.createNotification(
                userId, "Repository Removed", "Stopped monitoring " + detailText + ".", "REPOSITORY", null);
            case "SNAPSHOT_CREATED" -> notificationService.createNotification(
                userId, "Checkpoint Created", "Checkpoint \"" + detailText + "\" is ready.", "CHECKPOINT", null);
            case "SNAPSHOT_DELETED" -> notificationService.createNotification(
                userId, "Checkpoint Deleted", "Deleted checkpoint \"" + detailText + "\".", "CHECKPOINT", null);
            case "FILE_RESTORED" -> notificationService.createNotification(
                userId, "File Restored", "Restored " + detailText + ".", "RESTORE", null);
            case "PUBLIC_SHARE_CREATED" -> notificationService.createNotification(
                userId, "Public Share Created", "Published " + detailText + ".", "SHARE", null);
            case "PRIVATE_SHARE_CREATED" -> notificationService.createNotification(
                userId, "Private Share Created", "Shared " + detailText + ".", "SHARE", null);
            case "SHARE_REVOKED" -> notificationService.createNotification(
                userId, "Share Revoked", "Revoked access to " + detailText + ".", "SHARE", null);
            default -> {
                // High-frequency file watcher events (VERSION_CREATED, FILE_RENAMED) remain in Activity Log only
            }
        }
    }

    private final com.falcon.services.UserService userService = new com.falcon.services.UserService();

    /**
     * Retrieves all activities for a user, newest first. Enforces plan limits.
     */
    public List<Activity> getActivitiesForUser(int userId) {
        List<Activity> activities = new ArrayList<>();
        int limit = 10;
        try {
            com.falcon.models.User user = userService.findById(userId);
            limit = com.falcon.models.PlanLimits.getMaxActivities(user != null && user.isPremium());
        } catch (SQLException e) {
            e.printStackTrace();
        }
        
        String sql = """
            SELECT id, user_id, activity_type, title, details, created_at
            FROM activity_log
            WHERE user_id = ?
            ORDER BY created_at DESC, id DESC
            LIMIT ?
            """;

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, userId);
            pstmt.setInt(2, limit);

            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    String type = rs.getString("activity_type");
                    String details = rs.getString("details");
                    activities.add(new Activity(
                        rs.getInt("id"),
                        rs.getInt("user_id"),
                        type,
                        rs.getString("title"),
                        "UPLOAD_FAILED".equals(type) ? safeBackupDetails(details) : details,
                        rs.getString("created_at")
                    ));
                }
            }
        } catch (SQLException e) {
            System.err.println("[ACTIVITY] Failed to load activities: " + e.getMessage());
            e.printStackTrace();
        }

        return activities;
    }

    /**
     * Returns the count of activities for a user.
     */
    public int countActivitiesForUser(int userId) {
        String sql = "SELECT COUNT(*) FROM activity_log WHERE user_id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        } catch (SQLException e) {
            return 0;
        }
    }

    /**
     * Simple record class for an activity log entry.
     */
    public static class Activity {
        private final int id;
        private final int userId;
        private final String activityType;
        private final String title;
        private final String details;
        private final String createdAt;

        public Activity(int id, int userId, String activityType, String title,
                        String details, String createdAt) {
            this.id = id;
            this.userId = userId;
            this.activityType = activityType;
            this.title = title;
            this.details = details;
            this.createdAt = createdAt;
        }

        public int getId() { return id; }
        public int getUserId() { return userId; }
        public String getActivityType() { return activityType; }
        public String getTitle() { return title; }
        public String getDetails() { return details; }
        public String getCreatedAt() { return createdAt; }
    }
}
