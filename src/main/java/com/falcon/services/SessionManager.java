package com.falcon.services;

import com.falcon.app.AppPaths;
import com.falcon.models.User;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Properties;
import java.util.UUID;

public class SessionManager {
    private static final String DEFAULT_SESSION_FILE = AppPaths.getSessionFile();
private static volatile String sessionFile = DEFAULT_SESSION_FILE;

    /**
     * Point session manager to an alternate properties file for isolated tests.
     */
    public static void useSessionFile(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("Session file path is required");
        }
        sessionFile = path;
    }

    public static void resetToDefaultSessionFile() {
        sessionFile = DEFAULT_SESSION_FILE;
    }

    public static String getSessionFilePath() {
        return sessionFile;
    }

    public static void createSession(int userId) {
        String existingUid = null;
        String existingAccess = null;
        String existingRefresh = null;

        File f = new File(sessionFile);
        if (f.exists()) {
            try (FileInputStream fis = new FileInputStream(f)) {
                Properties existingProps = new Properties();
                existingProps.load(fis);
                String oldUserId = existingProps.getProperty("user_id");
                // ONLY preserve cloud credentials if logging in as the EXACT SAME local user
                if (String.valueOf(userId).equals(oldUserId)) {
                    existingUid = existingProps.getProperty("supabase_user_id");
                    existingAccess = existingProps.getProperty("supabase_access_token");
                    existingRefresh = existingProps.getProperty("supabase_refresh_token");
                }
            } catch (Exception ignored) {}
        }

        // Database is the authority on user identity
        UserService us = new UserService();
        User user = null;
        try {
            user = us.findById(userId);
        } catch (Exception ignored) {}
        if (user == null || user.getSupabaseUserId() == null || user.getSupabaseUserId().isBlank()) {
            // User is unlinked in DB: clear any existing cloud tokens
            existingUid = null;
            existingAccess = null;
            existingRefresh = null;
        } else if (existingUid != null && !existingUid.equalsIgnoreCase(user.getSupabaseUserId())) {
            // Mismatch between stored cloud identity and DB: invalidate tokens
            existingUid = user.getSupabaseUserId();
            existingAccess = null;
            existingRefresh = null;
        } else if (existingUid == null && user.getSupabaseUserId() != null) {
            existingUid = user.getSupabaseUserId();
        }

        createSession(userId, existingUid, existingAccess, existingRefresh);
    }

    public static boolean createSession(int userId, String supabaseUserId, String accessToken, String refreshToken) {
        try {
            String token = UUID.randomUUID().toString();
            UserService us = new UserService();
            us.setSessionToken(userId, token);

            File f = new File(sessionFile);
            File dir = f.getParentFile();
            if (dir != null && !dir.exists()) {
                dir.mkdirs();
            }

            Properties props = new Properties();
            props.setProperty("user_id", String.valueOf(userId));
            props.setProperty("token", token);

            if (supabaseUserId != null && !supabaseUserId.isBlank()) {
                props.setProperty("supabase_user_id", supabaseUserId.trim());
            }
            if (accessToken != null && !accessToken.isBlank()) {
                props.setProperty("supabase_access_token", accessToken.trim());
            }
            if (refreshToken != null && !refreshToken.isBlank()) {
                props.setProperty("supabase_refresh_token", refreshToken.trim());
            }

            try (FileOutputStream fos = new FileOutputStream(f)) {
                props.store(fos, "Falcon Session");
            }
            return true;
        } catch (Exception e) {
            System.err.println("Failed to persist Falcon session: " + e.getClass().getSimpleName());
            return false;
        }
    }

    public static void setSession(String accessToken, String supabaseUserId, String username, String email) {
        File f = new File(sessionFile);
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }
        try {
            Properties props = new Properties();
            if (f.exists()) {
                try (FileInputStream fis = new FileInputStream(f)) {
                    props.load(fis);
                }
            }
            props.setProperty("user_id", "1");
            props.setProperty("token", UUID.randomUUID().toString());
            if (supabaseUserId != null && !supabaseUserId.isBlank()) {
                props.setProperty("supabase_user_id", supabaseUserId.trim());
            }
            if (accessToken != null && !accessToken.isBlank()) {
                props.setProperty("supabase_access_token", accessToken.trim());
            }
            if (username != null && !username.isBlank()) {
                props.setProperty("username", username.trim());
            }
            if (email != null && !email.isBlank()) {
                props.setProperty("email", email.trim());
            }
            try (FileOutputStream fos = new FileOutputStream(f)) {
                props.store(fos, "Falcon Session");
            }
        } catch (Exception e) {
            System.err.println("Failed to set session: " + e.getMessage());
        }
    }

    public static void updateCloudTokens(String supabaseUserId, String accessToken, String refreshToken) {
        File f = new File(sessionFile);
        File dir = f.getParentFile();
        if (dir != null && !dir.exists()) {
            dir.mkdirs();
        }

        try {
            Properties props = new Properties();
            if (f.exists()) {
                try (FileInputStream fis = new FileInputStream(f)) {
                    props.load(fis);
                }
            }

            if (supabaseUserId != null && !supabaseUserId.isBlank()) {
                props.setProperty("supabase_user_id", supabaseUserId.trim());
            } else {
                props.remove("supabase_user_id");
            }

            if (accessToken != null && !accessToken.isBlank()) {
                props.setProperty("supabase_access_token", accessToken.trim());
            } else {
                props.remove("supabase_access_token");
            }

            if (refreshToken != null && !refreshToken.isBlank()) {
                props.setProperty("supabase_refresh_token", refreshToken.trim());
            } else {
                props.remove("supabase_refresh_token");
            }

            try (FileOutputStream fos = new FileOutputStream(f)) {
                props.store(fos, "Falcon Session");
            }
        } catch (Exception e) {
            System.err.println("Failed to update cloud tokens: " + e.getMessage());
        }
    }

    public static Integer getCurrentUserId() {
        String idStr = getProperty("user_id");
        if (idStr == null || idStr.isBlank()) return null;
        try {
            return Integer.parseInt(idStr.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static String getSupabaseUserId() {
        return getProperty("supabase_user_id");
    }

    public static String getAccessToken() {
        return getProperty("supabase_access_token");
    }

    public static String getRefreshToken() {
        return getProperty("supabase_refresh_token");
    }

    public static boolean hasCloudTokens() {
        String token = getAccessToken();
        return token != null && !token.isBlank();
    }

    public static void clearCloudTokens() {
        updateCloudTokens(null, null, null);
    }

    private static String getProperty(String key) {
        File f = new File(sessionFile);
        if (!f.exists()) return null;
        try (FileInputStream fis = new FileInputStream(f)) {
            Properties props = new Properties();
            props.load(fis);
            return props.getProperty(key);
        } catch (Exception e) {
            return null;
        }
    }

    public static User restoreSession() {
        return restoreSession(false);
    }

    public static User restoreCloudSession() {
        return restoreSession(true);
    }

    private static User restoreSession(boolean requireCloud) {
        File f = new File(sessionFile);
        if (!f.exists()) return null;

        try (FileInputStream fis = new FileInputStream(f)) {
            Properties props = new Properties();
            props.load(fis);

            String idStr = props.getProperty("user_id");
            String token = props.getProperty("token");

            if (idStr == null || token == null) return null;

            int userId = Integer.parseInt(idStr);
            UserService us = new UserService();
            User user = us.validateSession(userId, token);
            if (user == null) {
                clearSession();
                return null;
            }

            String supabaseUserId = props.getProperty("supabase_user_id");
            String accessToken = props.getProperty("supabase_access_token");
            String refreshToken = props.getProperty("supabase_refresh_token");
            if (requireCloud && (supabaseUserId == null || supabaseUserId.isBlank()
                    || !supabaseUserId.equalsIgnoreCase(user.getSupabaseUserId())
                    || refreshToken == null || refreshToken.isBlank())) {
                return null;
            }
            if (supabaseUserId != null && !supabaseUserId.isBlank() && user.getSupabaseUserId() == null) {
                user.setSupabaseUserId(supabaseUserId);
            }

            // Verify and refresh cloud session if needed, keeping network off EDT
            if (refreshToken != null && !refreshToken.isBlank()) {
                if (accessToken == null || SupabaseAuthService.isJwtExpired(accessToken)) {
                    if (javax.swing.SwingUtilities.isEventDispatchThread()) {
                        Thread refreshThread = new Thread(() -> {
                            new SupabaseAuthService().refreshActiveSession();
                        }, "Falcon-CloudSession-Refresh");
                        refreshThread.setDaemon(true);
                        refreshThread.start();
                    } else {
                        new SupabaseAuthService().refreshActiveSession();
                    }
                }
            }

            if (requireCloud && SupabaseAuthService.isJwtExpired(getAccessToken())) return null;
            return user;
        } catch (Exception e) {
            clearSession();
            System.err.println("Session restoration error: " + e.getMessage());
        }
        return null;
    }

    public static void clearSession() {
        File f = new File(sessionFile);
        if (f.exists()) {
            try (FileInputStream fis = new FileInputStream(f)) {
                Properties props = new Properties();
                props.load(fis);
                String idStr = props.getProperty("user_id");
                if (idStr != null) {
                    new UserService().clearSessionToken(Integer.parseInt(idStr));
                }
            } catch (Exception ignored) {}
            f.delete();
        }
    }
}
