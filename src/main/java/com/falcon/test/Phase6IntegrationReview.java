package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Share;
import com.falcon.models.User;
import com.falcon.services.*;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;

public class Phase6IntegrationReview {

    public static void main(String[] args) throws Exception {
        System.out.println("Starting Phase 6 Integration Review...");

        DatabaseManager.initialize();

        UserService userService = new UserService();
        OtpService otpService = new OtpService();
        EmailService emailService = new EmailService();
        SupabaseStorageService supabaseStorageService = new SupabaseStorageService();
        BackupService backupService = new BackupService(supabaseStorageService);
        FolderService folderService = new FolderService();
        FolderMonitorService folderMonitorService = new FolderMonitorService(backupService);
        ShareService shareService = new ShareService(supabaseStorageService);

        // AUTHENTICATION
        System.out.println("\n--- AUTHENTICATION ---");
        String username = "integration_test_user";
        String email = "integration@example.com";
        String password = "TestPassword123!";

        // Clean up previous test
        try (Connection conn = DatabaseManager.getConnection(); Statement stmt = conn.createStatement()) {
            stmt.executeUpdate("DELETE FROM users WHERE username = '" + username + "'");
            stmt.executeUpdate("DELETE FROM users WHERE username = 'integration_test_user_b'");
        }

        System.out.println("Registering user: " + username);
        if (userService.userExists(username, email)) {
            System.out.println("User already exists.");
        } else {
            String otp = otpService.generateOtp(email);
            System.out.println("OTP generated: " + otp);
            boolean otpVerified = otpService.verifyOtp(email, otp);
            System.out.println("OTP verified: " + otpVerified);

            User newUser = new User(0, username, email, password, LocalDateTime.now().toString());
            userService.createUser(newUser);
            System.out.println("User created.");
        }

        User loggedInUser = userService.authenticateUser(username, password);
        System.out.println("Login success: " + (loggedInUser != null));
        if (loggedInUser == null) return;

        // FOLDER + MONITORING
        System.out.println("\n--- FOLDER + MONITORING ---");
        Path testDir = Paths.get("data", "integration_test_dir").toAbsolutePath();
        if (!Files.exists(testDir)) {
            Files.createDirectories(testDir);
        }

        Folder testFolder = new Folder(loggedInUser.getId(), "IntegrationFolder", testDir.toString(), LocalDateTime.now().toString());
        folderService.addFolder(testFolder);
        List<Folder> folders = folderService.getFoldersForUser(loggedInUser.getId());
        Folder activeFolder = folders.get(folders.size() - 1);
        System.out.println("Added test folder: " + activeFolder.getFolderName());

        folderMonitorService.startMonitoring(activeFolder);
        System.out.println("Monitoring started.");

        Thread.sleep(1000);

        Path testFile = testDir.resolve("integration_file.txt");
        System.out.println("Creating test file...");
        Files.writeString(testFile, "Version 1", StandardOpenOption.CREATE);
        Thread.sleep(3000);

        System.out.println("Modifying test file...");
        Files.writeString(testFile, "Version 2", StandardOpenOption.TRUNCATE_EXISTING);
        Thread.sleep(3000);

        System.out.println("Deleting test file...");
        Files.delete(testFile);
        Thread.sleep(2000);

        // CLOUD BACKUP & TIMELINE
        System.out.println("\n--- CLOUD BACKUP & TIMELINE ---");
        System.out.println("Supabase Configured: " + supabaseStorageService.isConfigured());

        List<Backup> backups = backupService.getBackupsForUser(loggedInUser.getId());
        System.out.println("Timeline entries found: " + backups.size());
        for (Backup b : backups) {
            System.out.println(" - " + b.getFileName() + " v" + b.getVersion() + " [" + b.getEventType() + "] Upload: " + b.getUploadStatus());
        }

        Backup v2Backup = backups.stream().filter(b -> b.getVersion() == 2 && "MODIFIED".equals(b.getEventType())).findFirst().orElse(null);
        if (v2Backup != null) {
            System.out.println("\n--- RESTORE ---");
            boolean restored = backupService.restoreBackup(v2Backup);
            System.out.println("Restore V2 result: " + restored);
            if (restored) {
                String content = Files.readString(testFile);
                System.out.println("Restored content matches: " + content.equals("Version 2") + " (Actual: " + content + ")");
            }
        }

        System.out.println("\n--- SHARING ---");
        String usernameB = "integration_test_user_b";
        User userB = new User(0, usernameB, "userb@example.com", "Password123!", LocalDateTime.now().toString());
        userService.createUser(userB);
        User loggedInB = userService.authenticateUser(usernameB, "Password123!");
        System.out.println("Created and logged in User B.");

        if (v2Backup != null) {
            try {
                Share share = shareService.createShare(loggedInUser.getId(), v2Backup.getId(), "PRIVATE", usernameB);
                if (share != null) {
                    System.out.println("Share created! ID: " + share.getId());

                    Path downloadDest = Paths.get("data", "download_test.txt");
                    boolean downloaded = shareService.downloadSharedBackup(loggedInB.getId(), share.getId(), downloadDest);
                    System.out.println("Downloaded shared file: " + downloaded);
                    
                    System.out.println("Revoking share...");
                    shareService.revokeShare(loggedInUser.getId(), share.getId());
                } else {
                    System.out.println("Share request failed. (Likely due to upload failure)");
                }
            } catch (Exception e) {
                System.out.println("Share service exception: " + e.getMessage());
            }
        }

        System.out.println("\n--- LIFECYCLE ---");
        folderMonitorService.stopAll();
        backupService.shutdown();
        System.out.println("Logout & Shutdown clean.");
        System.exit(0);
    }
}

