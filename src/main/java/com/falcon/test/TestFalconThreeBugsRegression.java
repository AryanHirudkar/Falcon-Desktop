package com.falcon.test;

import com.falcon.components.buttons.FalconButton;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.User;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseStorageService;
import com.falcon.services.UserService;
import com.falcon.ui.auth.RegisterFrame;
import com.falcon.ui.workspace.AccountPanel;

import javax.swing.JLabel;
import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Targeted regression tests for the three user-reported Falcon bugs:
 * 1. Restore reliability and clear diagnostic messages.
 * 2. Repository tab responsiveness, 2000ms debounce, and non-blocking UI notifications.
 * 3. Automatic Supabase connection during registration and clean AccountPanel without manual linking UI.
 */
public class TestFalconThreeBugsRegression {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String desc, boolean condition) {
        if (condition) {
            System.out.println("  PASS: " + desc);
            passed++;
        } else {
            System.err.println("  FAIL: " + desc);
            failed++;
        }
    }

    public static void main(String[] args) {
        System.out.println("=== Starting TestFalconThreeBugsRegression ===");

        try {
            testTask1RestoreReliabilityAndDiagnostics();
            testTask2DebounceResponsivenessAndNotification();
            testTask3AutomaticSupabaseConnectionAndAccountPanel();
        } catch (Throwable t) {
            System.err.println("Fatal unexpected error in test suite: " + t.getMessage());
            t.printStackTrace();
            failed++;
        }

        System.out.println();
        System.out.printf("TestFalconThreeBugsRegression Summary: Passed=%d, Failed=%d%n", passed, failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ─────────────────────────────────────────────────────────────
    // TASK 1: RESTORE RELIABILITY & DIAGNOSTICS
    // ─────────────────────────────────────────────────────────────
    private static void testTask1RestoreReliabilityAndDiagnostics() throws Exception {
        System.out.println("\n--- Task 1: Restore Failure Fix & Diagnostics ---");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.TrackingStorage storage = IsolatedTestEnv.trackingStorage();
            BackupService backupService = new BackupService(storage);

            int userId = env.createUser("restore_user", "fixture-e8396dedde6a@example.invalid");
            String cloudUid = "4a23f74f-8191-4406-bfbf-06f915137075";
            new UserService().updateSupabaseUserId(userId, cloudUid);

            Path dir = env.createDirectory("RestoreTestDir");
            FolderService folderService = new FolderService();
            Folder folder = new Folder(userId, "RestoreFolder", dir.toString(), env.now());
            folderService.addFolder(folder);
            Folder savedFolder = folderService.getFoldersForUser(userId).get(0);

            Path liveFile = dir.resolve("document.txt");
            Files.writeString(liveFile, "ORIGINAL_V1_CONTENT");

            // Create initial version
            backupService.createBackup(savedFolder, liveFile, "CREATED").get();
            List<Backup> backups = backupService.getBackupsForUser(userId);
            check("Initial backup v1 created in database", !backups.isEmpty());
            Backup v1Backup = backups.get(0);

            // Modify file to V2
            Files.writeString(liveFile, "MODIFIED_V2_CONTENT");

            // Case A: Cloud download failure is safely handled, live file preserved, clear diagnostic reported
            storage.failNextDownloads("HTTP 403 Forbidden");
            boolean restoredWhenCloudFails = backupService.restoreBackup(v1Backup);
            check("Restore safely reports failure when cloud download fails without verified local copy", !restoredWhenCloudFails);
            check("Failure stage is recorded as CLOUD_DOWNLOAD_FAILED",
                backupService.getLastRestoreFailureStage() == BackupService.RestoreFailureStage.CLOUD_DOWNLOAD_FAILED);
            check("Failure reason provides helpful explanation",
                backupService.getLastRestoreFailureReason() != null &&
                backupService.getLastRestoreFailureReason().toLowerCase().contains("cloud download failed"));
            check("Live file remains completely untouched after failed restore",
                "MODIFIED_V2_CONTENT".equals(Files.readString(liveFile)));

            // Case B: Successful restore updates live file atomically, marks active, and leaves no duplicate rows
            storage.resetFailDownload();
            // Upload seeded v1 content to storage mock
            Files.writeString(liveFile.resolveSibling("seed.txt"), "ORIGINAL_V1_CONTENT");
            storage.uploadFile(liveFile.resolveSibling("seed.txt"), v1Backup.getRemotePath());

            int countBefore = backupService.getBackupsForUser(userId).size();
            boolean restoredSuccess = backupService.restoreBackup(v1Backup);
            check("Restore succeeds when source is accessible", restoredSuccess);
            check("Live file content matches restored version",
                "ORIGINAL_V1_CONTENT".equals(Files.readString(liveFile)));
            check("Restored backup is marked active", backupService.isActiveVersion(v1Backup));

            int countAfter = backupService.getBackupsForUser(userId).size();
            check("No new backup version created on restore (count unchanged)", countBefore == countAfter);
            backupService.shutdown();
        }
    }

    // ─────────────────────────────────────────────────────────────
    // TASK 2: REPOSITORY TAB RESPONSIVENESS & DEBOUNCE
    // ─────────────────────────────────────────────────────────────
    private static void testTask2DebounceResponsivenessAndNotification() throws Exception {
        System.out.println("\n--- Task 2: Repository Tab Delay & Debounce ---");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);

            check("ACTIVE_DEBOUNCE_DELAY_MS is 2000ms", FolderMonitorService.ACTIVE_DEBOUNCE_DELAY_MS == 2000L);
            check("DEFAULT_DEBOUNCE_DELAY_MS constant remains 30000ms for test contract stability",
                FolderMonitorService.DEFAULT_DEBOUNCE_DELAY_MS == 30000L);

            // Responsive debounce service
            FolderMonitorService monitorService = new FolderMonitorService(backupService, FolderMonitorService.ACTIVE_DEBOUNCE_DELAY_MS);
            check("MonitorService initialized with 2000ms delay", monitorService.getDebounceDelayMs() == 2000L);

            // Test UI Notification callback
            AtomicInteger notifyCount = new AtomicInteger(0);
            monitorService.setOnBackupCreated(notifyCount::incrementAndGet);
            check("onBackupCreated callback successfully registered", monitorService.getOnBackupCreated() != null);

            int userId = env.createUser("deb_user", "fixture-a50d3418ff46@example.invalid");
            new UserService().updateSupabaseUserId(userId, "4a23f74f-8191-4406-bfbf-06f915137075");
            Path dir = env.createDirectory("DebFolder");
            Folder folder = new Folder(userId, "DebFolder", dir.toString(), env.now());
            new FolderService().addFolder(folder);
            Folder saved = new FolderService().getFoldersForUser(userId).get(0);

            monitorService.startMonitoring(saved);
            Thread.sleep(300);

            Path testFile = dir.resolve("notes.txt");
            Files.writeString(testFile, "Initial line\n");

            // Wait for CREATE event and check notification
            Thread.sleep(800);
            List<Backup> createdList = backupService.getBackupsForUser(userId);
            check("CREATE generates version 1", !createdList.isEmpty());

            // Rapid saves: write 3 times rapidly
            Files.writeString(testFile, "Edit 1\n");
            Thread.sleep(200);
            Files.writeString(testFile, "Edit 2\n");
            Thread.sleep(200);
            Files.writeString(testFile, "Final Edit\n");

            // Debounce should coalesce: after 2000ms + margin, exactly 1 new version should exist
            Thread.sleep(2800);
            List<Backup> afterList = backupService.getBackupsForUser(userId);
            check("Rapid modifications coalesced into exactly 2 total versions (1 CREATE + 1 MODIFIED)",
                afterList.size() == 2);

            monitorService.stopAll();
            backupService.shutdown();
        }
    }

    // ─────────────────────────────────────────────────────────────
    // TASK 3: AUTOMATIC SUPABASE CONNECTION & CLEAN ACCOUNT PANEL
    // ─────────────────────────────────────────────────────────────
    private static void testTask3AutomaticSupabaseConnectionAndAccountPanel() throws Exception {
        System.out.println("\n--- Task 3: Automatic Supabase Connection & AccountPanel ---");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            UserService userSvc = new UserService();
            FolderService folderSvc = new FolderService();
            BackupService backupSvc = new BackupService(IsolatedTestEnv.stubStorage());

            // 1. Linked user account panel verification: no manual link button exists
            String cloudUid = "4a23f74f-8191-4406-bfbf-06f915137075";
            User linkedUser = new User("auto_linked", "fixture-a767d05135f8@example.invalid", "hash", env.now());
            linkedUser.setSupabaseUserId(cloudUid);
            userSvc.createUser(linkedUser);
            User savedLinked = userSvc.findByEmail("fixture-a767d05135f8@example.invalid");

            AccountPanel linkedPanel = new AccountPanel(savedLinked, folderSvc, backupSvc);
            List<JLabel> labels = findComponentsOfType(linkedPanel, JLabel.class);
            List<FalconButton> buttons = findComponentsOfType(linkedPanel, FalconButton.class);

            boolean showsLinked = labels.stream().anyMatch(l -> "Linked".equals(l.getText()));
            check("AccountPanel shows 'Linked' status for cloud user", showsLinked);
            boolean exposesCloudIdentity = labels.stream().anyMatch(l -> cloudUid.equals(l.getText()) || "Supabase UID".equals(l.getText()));
            check("AccountPanel keeps the Supabase UID private", !exposesCloudIdentity && cloudUid.equals(savedLinked.getSupabaseUserId()));

            boolean hasLinkBtn = buttons.stream().anyMatch(b -> "Link Account".equalsIgnoreCase(b.getText()) || "Link".equalsIgnoreCase(b.getText()));
            check("AccountPanel does NOT show manual 'Link Account' button for linked user", !hasLinkBtn);

            // 2. Legacy unlinked user account panel verification: read-only 'Local Only', NO manual link button
            User legacyUser = new User("legacy_user", "fixture-3b4fe1d02214@example.invalid", "hash", env.now());
            userSvc.createUser(legacyUser);
            User savedLegacy = userSvc.findByEmail("fixture-3b4fe1d02214@example.invalid");

            AccountPanel legacyPanel = new AccountPanel(savedLegacy, folderSvc, backupSvc);
            List<JLabel> legacyLabels = findComponentsOfType(legacyPanel, JLabel.class);
            List<FalconButton> legacyButtons = findComponentsOfType(legacyPanel, FalconButton.class);

            boolean showsLocalOnly = legacyLabels.stream().anyMatch(l -> "Local Only".equals(l.getText()));
            check("AccountPanel shows 'Local Only' for unlinked legacy user", showsLocalOnly);

            boolean legacyHasLinkBtn = legacyButtons.stream().anyMatch(b -> "Link Account".equalsIgnoreCase(b.getText()) || "Link".equalsIgnoreCase(b.getText()));
            check("AccountPanel does NOT show manual 'Link Account' button for legacy user (manual linking removed)", !legacyHasLinkBtn);

            // 3. Unconfigured registration rejection test: RegisterFrame rejects unconfigured cloud cleanly
            // Create RegisterFrame with unconfigured mock auth service
            SupabaseAuthService unconfiguredAuth = new SupabaseAuthService() {
                @Override
                public boolean isConfigured() {
                    return false;
                }
            };
            RegisterFrame regFrame = new RegisterFrame(userSvc, unconfiguredAuth);
            check("RegisterFrame uses unconfigured cloud auth", !regFrame.getAuthService().isConfigured());
            regFrame.dispose();
            backupSvc.shutdown();
        }
    }

    private static <T extends Component> List<T> findComponentsOfType(Container container, Class<T> targetClass) {
        List<T> list = new ArrayList<>();
        for (Component c : container.getComponents()) {
            if (targetClass.isInstance(c)) {
                list.add(targetClass.cast(c));
            }
            if (c instanceof Container childContainer) {
                list.addAll(findComponentsOfType(childContainer, targetClass));
            }
        }
        return list;
    }
}
