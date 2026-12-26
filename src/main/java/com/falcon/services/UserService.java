package com.falcon.services;

import com.falcon.database.DatabaseManager;
import com.falcon.models.User;
import com.falcon.utils.PasswordHasher;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;

public class UserService {

    public static final class CloudProfileConflict extends SQLException {
        public CloudProfileConflict() {
            super("The local profile is linked to a different cloud account.");
        }
    }

    /** Called only with an identity from a successful Supabase authentication. */
    public User resolveAuthenticatedProfile(String cloudId, String email, String preferredName) throws SQLException {
        User byId = findBySupabaseUserId(cloudId);
        User byEmail = findByEmail(email);
        if (byEmail != null && ((byId != null && byEmail.getId() != byId.getId())
                || (byEmail.getSupabaseUserId() != null && !byEmail.getSupabaseUserId().isBlank()
                    && !cloudId.equalsIgnoreCase(byEmail.getSupabaseUserId())))) {
            throw new CloudProfileConflict();
        }
        if (byId != null) {
            if (!email.equalsIgnoreCase(byId.getEmail())) {
                try (Connection conn = DatabaseManager.getConnection();
                     PreparedStatement update = conn.prepareStatement("UPDATE users SET email=? WHERE id=? AND supabase_user_id=?")) {
                    update.setString(1, email);
                    update.setInt(2, byId.getId());
                    update.setString(3, cloudId);
                    update.executeUpdate();
                }
            }
            return findBySupabaseUserId(cloudId);
        }
        if (byEmail != null) {
            // Auth verified this email. Keep its local data and refresh entitlement from the cloud.
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement update = conn.prepareStatement("""
                        UPDATE users SET supabase_user_id=?, is_premium=0
                        WHERE id=? AND lower(email)=lower(?) AND (supabase_user_id IS NULL OR supabase_user_id='')
                        """)) {
                update.setString(1, cloudId);
                update.setInt(2, byEmail.getId());
                update.setString(3, email);
                if (update.executeUpdate() != 1) throw new CloudProfileConflict();
            }
        } else {
            String base = preferredName == null || !preferredName.matches("[A-Za-z0-9_.-]{1,64}")
                    ? email.substring(0, email.indexOf('@')) : preferredName;
            String unique = base;
            for (int suffix = 1; findByUsername(unique) != null; suffix++) unique = base + suffix;
            User user = new User(unique, email, null, java.time.LocalDateTime.now().toString());
            user.setSupabaseUserId(cloudId);
            createUser(user);
        }
        return findBySupabaseUserId(cloudId);
    }

    /**
     * Inserts a new user into the database.
     * If the password is null or blank (cloud-managed account), it is stored as NULL in SQLite.
     * If the password is raw plaintext, it is hashed with PBKDF2 before storage.
     * Throws an SQLException if the insertion fails (e.g., due to unique constraint violations).
     */
    public void createUser(User user) throws SQLException {
        String sql = "INSERT INTO users (username, email, password, created_at, supabase_user_id, cloud_synced) VALUES (?, ?, ?, ?, ?, ?)";

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, user.getUsername());
            pstmt.setString(2, user.getEmail());
            
            String pwd = user.getPassword();
            if (pwd == null || pwd.isBlank()) {
                pstmt.setNull(3, Types.VARCHAR);
            } else if (PasswordHasher.isHashed(pwd)) {
                pstmt.setString(3, pwd);
            } else {
                pstmt.setString(3, PasswordHasher.hash(pwd));
            }

            pstmt.setString(4, user.getCreatedAt());
            pstmt.setString(5, user.getSupabaseUserId());
            pstmt.setInt(6, user.isCloudSynced() ? 1 : 0);

            pstmt.executeUpdate();
        }
    }

    /**
     * Checks whether a user with the given username or email already exists.
     * Comparison is case-insensitive.
     */
    public boolean userExists(String username, String email) throws SQLException {
        String sql = "SELECT COUNT(*) FROM users WHERE LOWER(username) = LOWER(?) OR LOWER(email) = LOWER(?)";

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, username);
            pstmt.setString(2, email);

            try (java.sql.ResultSet rs = pstmt.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        }
    }

    /**
     * Updates the username for an existing user.
     * Returns true if successful.
     */
    public boolean updateUsername(int userId, String newUsername) throws SQLException {
        String sql = "UPDATE users SET username = ? WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
             
            pstmt.setString(1, newUsername);
            pstmt.setInt(2, userId);
            return pstmt.executeUpdate() > 0;
        }
    }

    /**
     * Authenticates a user by username and password.
     * Username comparison is case-insensitive.
     * Stored passwords may be PBKDF2 hashes or legacy plaintext passwords.
     * Legacy plaintext passwords are automatically migrated to salted PBKDF2 hashes upon successful authentication.
     * Cloud-managed users without local passwords (password is NULL) return null.
     */
    public User authenticateUser(String username, String password) throws SQLException {
        if (username == null || password == null) {
            return null;
        }

        String sql = "SELECT * FROM users WHERE LOWER(username) = LOWER(?)";
        User matchedUser = null;
        boolean needsUpgrade = false;
        int matchedUserId = -1;

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, username.trim());

            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    String stored = rs.getString("password");
                    if (stored == null) {
                        continue; // Cloud-managed user has no local password; cannot authenticate locally
                    }

                    boolean matches = false;
                    if (PasswordHasher.isHashed(stored)) {
                        matches = PasswordHasher.verify(password, stored);
                    } else {
                        // Legacy plaintext comparison using constant-time comparison
                        matches = PasswordHasher.verifyLegacyPlaintext(password, stored);
                        if (matches) {
                            needsUpgrade = true;
                        }
                    }

                    if (matches) {
                        matchedUserId = rs.getInt("id");
                        matchedUser = new User(
                            matchedUserId,
                            rs.getString("username"),
                            rs.getString("email"),
                            null, // Never retain password in User model
                            rs.getString("created_at")
                        );
                        matchedUser.setPremium(rs.getInt("is_premium") == 1);
                        try {
                            matchedUser.setSupabaseUserId(rs.getString("supabase_user_id"));
                            matchedUser.setCloudSynced(rs.getInt("cloud_synced") == 1);
                        } catch (SQLException ignored) {}
                        break;
                    }
                }
            }
        }

        if (matchedUser != null && needsUpgrade && matchedUserId > 0) {
            try {
                updatePasswordHash(matchedUserId, PasswordHasher.hash(password));
            } catch (SQLException e) {
                System.err.println("Warning: failed to upgrade legacy password hash: " + e.getMessage());
            }
        }

        return matchedUser;
    }

    /**
     * Updates the password hash for a user.
     */
    public void updatePasswordHash(int userId, String passwordHash) throws SQLException {
        String sql = "UPDATE users SET password = ? WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            if (passwordHash == null) {
                pstmt.setNull(1, Types.VARCHAR);
            } else {
                pstmt.setString(1, passwordHash);
            }
            pstmt.setInt(2, userId);
            pstmt.executeUpdate();
        }
    }

    public void setSessionToken(int userId, String token) throws SQLException {
        String sql = "UPDATE users SET session_token = ? WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, token);
            pstmt.setInt(2, userId);
            pstmt.executeUpdate();
        }
    }

    public User validateSession(int userId, String token) throws SQLException {
        String sql = "SELECT * FROM users WHERE id = ? AND session_token = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            pstmt.setString(2, token);
            try (java.sql.ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    User user = new User(
                        rs.getInt("id"),
                        rs.getString("username"),
                        rs.getString("email"),
                        null,
                        rs.getString("created_at")
                    );
                    user.setPremium(rs.getInt("is_premium") == 1);
                    try {
                        user.setSupabaseUserId(rs.getString("supabase_user_id"));
                        user.setCloudSynced(rs.getInt("cloud_synced") == 1);
                    } catch (SQLException ignored) {}
                    return user;
                }
            }
        }
        return null;
    }

    public void clearSessionToken(int userId) {
        String sql = "UPDATE users SET session_token = NULL WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            pstmt.executeUpdate();
        } catch (SQLException e) {
            e.printStackTrace();
        }
    }

    /**
     * Finds a user by exact username (case-insensitive).
     * Password is not loaded.
     */
    public User findByUsername(String username) throws SQLException {
        if (username == null || username.isBlank()) {
            return null;
        }

        String sql = "SELECT * FROM users WHERE LOWER(username) = LOWER(?)";

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, username.trim());

            try (java.sql.ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    User user = new User(
                        rs.getInt("id"),
                        rs.getString("username"),
                        rs.getString("email") != null ? rs.getString("email") : "",
                        "",
                        rs.getString("created_at") != null ? rs.getString("created_at") : ""
                    );
                    user.setPremium(rs.getInt("is_premium") == 1);
                    try {
                        user.setSupabaseUserId(rs.getString("supabase_user_id"));
                        user.setCloudSynced(rs.getInt("cloud_synced") == 1);
                    } catch (SQLException ignored) {}
                    return user;
                }
                return null;
            }
        }
    }

    /**
     * Finds a user by email (case-insensitive).
     * Password is not loaded.
     */
    public User findByEmail(String email) throws SQLException {
        if (email == null || email.isBlank()) {
            return null;
        }

        String sql = "SELECT * FROM users WHERE LOWER(email) = LOWER(?)";

        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, email.trim());

            try (java.sql.ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    User user = new User(
                        rs.getInt("id"),
                        rs.getString("username"),
                        rs.getString("email") != null ? rs.getString("email") : "",
                        "",
                        rs.getString("created_at") != null ? rs.getString("created_at") : ""
                    );
                    user.setPremium(rs.getInt("is_premium") == 1);
                    try {
                        user.setSupabaseUserId(rs.getString("supabase_user_id"));
                        user.setCloudSynced(rs.getInt("cloud_synced") == 1);
                    } catch (SQLException ignored) {}
                    return user;
                }
                return null;
            }
        }
    }

    public void upgradeToPremium(int userId) throws SQLException {
        String sql = "UPDATE users SET is_premium = 1 WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            pstmt.executeUpdate();
        }
    }

    public void cancelPremium(int userId) throws SQLException {
        String sql = "UPDATE users SET is_premium = 0 WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            pstmt.executeUpdate();
        }
    }

    public User findById(int id) throws SQLException {
        String sql = "SELECT * FROM users WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, id);
            try (java.sql.ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    User user = new User(
                        rs.getInt("id"),
                        rs.getString("username"),
                        rs.getString("email") != null ? rs.getString("email") : "",
                        "",
                        rs.getString("created_at") != null ? rs.getString("created_at") : ""
                    );
                    user.setPremium(rs.getInt("is_premium") == 1);
                    try {
                        user.setSupabaseUserId(rs.getString("supabase_user_id"));
                        user.setCloudSynced(rs.getInt("cloud_synced") == 1);
                    } catch (SQLException ignored) {}
                    return user;
                }
                return null;
            }
        }
    }

    public void updateSupabaseUserId(int userId, String supabaseUserId) throws SQLException {
        String sql = "UPDATE users SET supabase_user_id = ? WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, supabaseUserId);
            pstmt.setInt(2, userId);
            pstmt.executeUpdate();
        }
    }

    public void updateCloudSynced(int userId, boolean synced) throws SQLException {
        String sql = "UPDATE users SET cloud_synced = ? WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, synced ? 1 : 0);
            pstmt.setInt(2, userId);
            pstmt.executeUpdate();
        }
    }

    public User findBySupabaseUserId(String supabaseUserId) throws SQLException {
        if (supabaseUserId == null || supabaseUserId.isBlank()) {
            return null;
        }
        String sql = "SELECT * FROM users WHERE supabase_user_id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, supabaseUserId.trim());
            try (java.sql.ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    User user = new User(
                        rs.getInt("id"),
                        rs.getString("username"),
                        rs.getString("email"),
                        null,
                        rs.getString("created_at")
                    );
                    user.setPremium(rs.getInt("is_premium") == 1);
                    try {
                        user.setSupabaseUserId(rs.getString("supabase_user_id"));
                        user.setCloudSynced(rs.getInt("cloud_synced") == 1);
                    } catch (SQLException ignored) {}
                    return user;
                }
                return null;
            }
        }
    }
}
