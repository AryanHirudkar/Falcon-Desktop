package com.falcon.test;

import com.falcon.components.buttons.FalconButton;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Snapshot;
import com.falcon.models.SnapshotItem;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;
import com.falcon.services.SnapshotService;
import com.falcon.services.UserService;
import com.falcon.ui.theme.Theme;
import com.falcon.ui.workspace.MyFilesPanel;
import com.falcon.ui.workspace.VersionCompareDialog;
import com.falcon.ui.workspace.ViewVersionDialog;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Offline regression test suite for:
 * 1. Office temporary & lock file filtering (~$*, ~WR*.tmp, ~*.tmp, .~lock.*#, 8-hex-digit .tmp)
 *    before monitored-file record creation, staging, cloud upload, or version generation.
 * 2. Simulated Microsoft Word save pipeline (Unit 1 questions.docx + ~$it 1 questions.docx +
 *    ~WRD0000.tmp + ~WRL0001.tmp) verifying only the real document is versioned.
 * 3. SnapshotService exclusion of Office temporary/lock files during checkpoint creation.
 * 4. Version History UI presentation, layout hierarchy, badge/note display, zero button text truncation,
 *    and Light/Dark theme rendering.
 */
public class TestOfficeTempFilterAndVersionHistoryUI {

    public static void main(String[] args) throws Exception {
        System.out.println("================================================================================");
        System.out.println("OFFLINE TEST SUITE: TestOfficeTempFilterAndVersionHistoryUI");
        System.out.println("================================================================================");

        int exitCode = 0;
        IsolatedTestEnv env = IsolatedTestEnv.create();
        try {
            test01FilterRuleMatchesOfficeLockAndTempFilesAndPreservesValidFiles(env);
            test02BackupServiceRejectsOfficeTempFilesBeforeDatabaseAndCloudUpload(env);
            test03SimulatedMicrosoftWordSaveWorkflowVersionsOnlyRealDocument(env);
            test04SnapshotCheckpointIgnoresOfficeLockAndTempFiles(env);
            test05VersionHistoryUILayoutHierarchyAndThemeRendering(env);
            test06VersionCompareDialogTextBinaryAndErrorStatesInBothThemes(env);

            env.printSummary("TestOfficeTempFilterAndVersionHistoryUI");
            if (!env.allPassed()) {
                exitCode = 1;
            } else {
                System.out.println("All Office Temp Filter and Version History UI tests passed successfully.");
            }
        } finally {
            env.close();
        }
        System.exit(exitCode);
    }

    private static Folder addFolder(IsolatedTestEnv env, int userId, String name, Path dir) {
        FolderService folderService = new FolderService();
        folderService.addFolder(new Folder(userId, name, dir.toString(), env.now()));
        return folderService.getFoldersForUser(userId).stream()
            .filter(f -> name.equals(f.getFolderName()))
            .findFirst()
            .orElseThrow();
    }

    /**
     * Test 1: Direct unit tests for FolderMonitorService.isTemporaryOrIgnoredFileName / isExcludedFile.
     */
    private static void test01FilterRuleMatchesOfficeLockAndTempFilesAndPreservesValidFiles(IsolatedTestEnv env) throws Exception {
        System.out.println("\n--- Test 1: Office Lock/Temp Filter Rule Accuracy ---");

        // Exact filenames observed in user's bug report (both ~$ and ~ variants)
        String[] ignoredNames = {
            "~$WRD0000.tmp",
            "~$WRL0001.tmp",
            "~WRD0000.tmp",
            "~WRL0001.tmp",
            "~WRL2948.tmp",
            "~WRA0001.tmp",
            "~DFT0000.tmp",
            "~$it 1 questions.docx",
            "~$Unit 1 questions.docx",
            "~$इt 1 questions.docx",
            "~$Report.doc",
            "~$Financials.xlsx",
            "~$Presentation.pptx",
            ".~lock.Unit 1 questions.docx#",
            "AE3F102B.tmp",
            "0019ABCD.TMP",
            "falcon_backup_12345.tmp",
            "falcon_restore_12345.tmp",
            "falcon_view_12345.tmp",
            "falcon.db",
            "falcon.db-wal",
            "falcon.db-shm",
            "falcon.db-journal"
        };

        Path sampleDir = env.createDirectory("FilterRuleCheck");
        for (String name : ignoredNames) {
            env.assertTrue("isTemporaryOrIgnoredFileName rejects '" + name + "'",
                FolderMonitorService.isTemporaryOrIgnoredFileName(name));
            Path p = sampleDir.resolve(name);
            env.assertTrue("isTemporaryOrIgnoredFile rejects path '" + name + "'",
                FolderMonitorService.isTemporaryOrIgnoredFile(p));
        }

        // Legitimate Office documents, code files, and non-Office user .tmp files must NOT be ignored
        String[] allowedNames = {
            "Unit 1 questions.docx",
            "Legacy_Notes.doc",
            "Budget_2026.xlsx",
            "Capstone_Deck.pptx",
            "README.md",
            "Main.java",
            "application.properties",
            "user_notes.tmp",
            "scratch_data.tmp",
            "1234.tmp",
            "my~document.docx"
        };

        for (String name : allowedNames) {
            env.assertTrue("isTemporaryOrIgnoredFileName allows legitimate file '" + name + "'",
                !FolderMonitorService.isTemporaryOrIgnoredFileName(name));
            Path p = sampleDir.resolve(name);
            env.assertTrue("isTemporaryOrIgnoredFile allows legitimate path '" + name + "'",
                !FolderMonitorService.isTemporaryOrIgnoredFile(p));
        }
    }

    /**
     * Test 2: BackupService.createBackup rejects Office temp/lock files before DB insertion or cloud upload.
     */
    private static void test02BackupServiceRejectsOfficeTempFilesBeforeDatabaseAndCloudUpload(IsolatedTestEnv env) throws Exception {
        System.out.println("\n--- Test 2: Pre-DB & Pre-Upload Guard in BackupService ---");

        IsolatedTestEnv.TrackingStorage storage = IsolatedTestEnv.trackingStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("office_guard_user", "fixture-3d406f22b72d@example.invalid");
            new UserService().updateSupabaseUserId(userId, "00000000-0000-0000-0000-000000000501");

            Path repoDir = env.createDirectory("NetworkSecurityGuard");
            Folder folder = addFolder(env, userId, "NetworkSecurityGuard", repoDir);

            String[] officeTempFiles = {
                "~$it 1 questions.docx",
                "~$WRD0000.tmp",
                "~$WRL0001.tmp",
                "~WRD0000.tmp",
                "~WRL0001.tmp",
                ".~lock.Unit 1 questions.docx#",
                "9F02BC11.tmp"
            };

            String[] events = {"CREATED", "MODIFIED", "RENAMED", "DELETED"};
            for (String tempName : officeTempFiles) {
                Path tempFile = repoDir.resolve(tempName);
                Files.writeString(tempFile, "temporary lock content", StandardCharsets.UTF_8);
                for (String ev : events) {
                    boolean created = backupService.createBackup(folder, tempFile, ev).get(5, TimeUnit.SECONDS);
                    env.assertTrue("BackupService.createBackup returns false for " + tempName + " (" + ev + ")", !created);
                }
            }

            List<Backup> backups = backupService.getBackupsForUser(userId);
            env.assertTrue("Zero database rows created for Office temp/lock files", backups.isEmpty());
            env.assertTrue("Zero cloud uploads executed for Office temp/lock files", storage.lastStagingFile() == null);
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Test 3: End-to-end simulation of saving a Word document (Unit 1 questions.docx) monitored by FolderMonitorService.
     * Verifies that Unit 1 questions.docx is versioned while ~$it 1 questions.docx, ~WRD0000.tmp, ~$WRD0000.tmp,
     * and ~WRL0001.tmp are completely ignored.
     */
    private static void test03SimulatedMicrosoftWordSaveWorkflowVersionsOnlyRealDocument(IsolatedTestEnv env) throws Exception {
        System.out.println("\n--- Test 3: Simulated Microsoft Word Atomic Save Pipeline ---");

        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        FolderMonitorService monitorService = new FolderMonitorService(backupService, 250L);
        try {
            int userId = env.createUser("word_save_user", "fixture-b5a8f29bbc36@example.invalid");
            new UserService().updateSupabaseUserId(userId, "00000000-0000-0000-0000-000000000502");

            Path repoDir = env.createDirectory("Network Security");
            Folder folder = addFolder(env, userId, "Network Security", repoDir);

            Path realDoc = repoDir.resolve("Unit 1 questions.docx");
            Path ownerLock = repoDir.resolve("~$it 1 questions.docx");
            Path wrdTemp1 = repoDir.resolve("~WRD0000.tmp");
            Path wrdTemp2 = repoDir.resolve("~$WRD0000.tmp");
            Path wrlTemp1 = repoDir.resolve("~WRL0001.tmp");
            Path wrlTemp2 = repoDir.resolve("~$WRL0001.tmp");

            // Step 1: Initial document exists and is backed up (v1)
            Files.writeString(realDoc, "DOCX_BINARY_PAYLOAD_VERSION_1_ORIGINAL_QUESTIONS", StandardCharsets.UTF_8);
            boolean v1Created = backupService.createBackup(folder, realDoc, "CREATED").get(5, TimeUnit.SECONDS);
            env.assertTrue("Initial Unit 1 questions.docx v1 created", v1Created);

            // Start active repository monitoring
            monitorService.startMonitoring(folder);
            Thread.sleep(150);

            // Step 2: Word opens Unit 1 questions.docx and creates ~$it 1 questions.docx (162-byte owner lock file)
            Files.writeString(ownerLock, "Aryan Owner Lock ~$it 1 questions.docx", StandardCharsets.UTF_8);
            Thread.sleep(100);

            // Step 3: Word writes new content to ~WRD0000.tmp (and ~$WRD0000.tmp) and modifies it several times
            Files.writeString(wrdTemp1, "PARTIAL_WRITE_1", StandardCharsets.UTF_8);
            Files.writeString(wrdTemp2, "LOCK_WRD_1", StandardCharsets.UTF_8);
            Thread.sleep(80);
            Files.writeString(wrdTemp1, "DOCX_BINARY_PAYLOAD_VERSION_2_UPDATED_QUESTIONS_FINAL", StandardCharsets.UTF_8);
            Thread.sleep(80);

            // Verify no pending debounce was scheduled for any temporary file
            env.assertTrue("No pending debounce for ~$it 1 questions.docx", !monitorService.hasPendingDebounce(ownerLock));
            env.assertTrue("No pending debounce for ~WRD0000.tmp", !monitorService.hasPendingDebounce(wrdTemp1));
            env.assertTrue("No pending debounce for ~$WRD0000.tmp", !monitorService.hasPendingDebounce(wrdTemp2));

            // Step 4: Word atomic save:
            //   a) Rename Unit 1 questions.docx -> ~WRL0001.tmp
            //   b) Rename ~WRD0000.tmp -> Unit 1 questions.docx
            //   c) Delete ~WRL0001.tmp
            Files.move(realDoc, wrlTemp1, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(wrlTemp2, "LOCK_WRL_1", StandardCharsets.UTF_8);
            Files.move(wrdTemp1, realDoc, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Thread.sleep(100);
            Files.deleteIfExists(wrlTemp1);
            Files.deleteIfExists(wrlTemp2);
            Files.deleteIfExists(wrdTemp2);

            // Wait for debounce window (250ms) + async backup execution to complete
            long deadline = System.currentTimeMillis() + 5000L;
            while (System.currentTimeMillis() < deadline) {
                List<Backup> current = backupService.getBackupsForUser(userId);
                long realDocCount = current.stream().filter(b -> "Unit 1 questions.docx".equals(b.getFileName())).count();
                if (realDocCount >= 2) {
                    break;
                }
                Thread.sleep(100);
            }

            // Step 5: Word closes and deletes owner lock file ~$it 1 questions.docx
            Files.deleteIfExists(ownerLock);
            Thread.sleep(350);

            List<Backup> allBackups = backupService.getBackupsForUser(userId);
            env.assertTrue("Total backup records for user is 2 (v1 and v2 of Unit 1 questions.docx)",
                allBackups.size() == 2);

            boolean onlyRealDocTracked = allBackups.stream()
                .allMatch(b -> "Unit 1 questions.docx".equals(b.getFileName()));
            env.assertTrue("Only 'Unit 1 questions.docx' appears in monitored backups", onlyRealDocTracked);

            boolean anyTempTracked = allBackups.stream()
                .anyMatch(b -> b.getFileName().startsWith("~") || b.getFileName().endsWith(".tmp"));
            env.assertTrue("Zero ~ or .tmp Office files tracked in database", !anyTempTracked);

            boolean bothVersionsUploaded = allBackups.stream()
                .allMatch(b -> b.getRemotePath() != null && storage.fileExists(b.getRemotePath(), null));
            env.assertTrue("Cloud storage contains uploaded objects for v1 and v2 of Unit 1 questions.docx",
                bothVersionsUploaded);
        } finally {
            monitorService.stopAll();
            backupService.shutdown();
        }
    }

    /**
     * Test 4: SnapshotService ignores Office lock/temp files when creating a repository checkpoint.
     */
    private static void test04SnapshotCheckpointIgnoresOfficeLockAndTempFiles(IsolatedTestEnv env) throws Exception {
        System.out.println("\n--- Test 4: SnapshotService Excludes Office Lock/Temp Files ---");

        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        SnapshotService snapshotService = new SnapshotService(storage);
        try {
            int userId = env.createUser("snap_office_user", "fixture-55a43008a4c4@example.invalid");
            new UserService().updateSupabaseUserId(userId, "00000000-0000-0000-0000-000000000503");

            Path repoDir = env.createDirectory("CheckpointRepo");
            Folder folder = addFolder(env, userId, "CheckpointRepo", repoDir);

            Path realDoc = repoDir.resolve("Unit 1 questions.docx");
            Path lockDoc = repoDir.resolve("~$it 1 questions.docx");
            Path wrdTmp = repoDir.resolve("~WRD0000.tmp");

            Files.writeString(realDoc, "Real document content", StandardCharsets.UTF_8);
            Files.writeString(lockDoc, "Office lock content", StandardCharsets.UTF_8);
            Files.writeString(wrdTmp, "Office temp content", StandardCharsets.UTF_8);

            backupService.createBackup(folder, realDoc, "CREATED").get(5, TimeUnit.SECONDS);

            Snapshot cp = snapshotService.createSnapshot(userId, folder.getId(), "Clean Checkpoint", "Created while Word had document open");
            env.assertTrue("Checkpoint created successfully", cp != null);

            List<SnapshotItem> items = snapshotService.getSnapshotItems(cp.getId(), userId);
            env.assertTrue("Checkpoint captured exactly 1 item (Unit 1 questions.docx)", items.size() == 1);
            env.assertTrue("Captured item is Unit 1 questions.docx",
                "Unit 1 questions.docx".equals(items.get(0).getRelativePath()));
        } finally {
            backupService.shutdown();
        }
    }

    /**
     * Test 5: Version History UI layout, hierarchy, zero button truncation, and Light/Dark theme rendering.
     */
    private static void test05VersionHistoryUILayoutHierarchyAndThemeRendering(IsolatedTestEnv env) throws Exception {
        System.out.println("\n--- Test 5: Version History UI Hierarchy, Button Sizing & Light/Dark Rendering ---");

        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("ui_hist_user", "fixture-d1799536bed5@example.invalid");
            new UserService().updateSupabaseUserId(userId, "00000000-0000-0000-0000-000000000504");

            Path repoDir = env.createDirectory("Network Security");
            Folder folder = addFolder(env, userId, "Network Security", repoDir);
            Path docPath = repoDir.resolve("Unit 1 questions.docx");

            Files.writeString(docPath, "Initial draft of Unit 1 questions covering OSI and TCP/IP models.", StandardCharsets.UTF_8);
            backupService.createBackup(folder, docPath, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(docPath, "Added cryptography questions, symmetric vs asymmetric encryption examples, and TLS handshake diagrams.", StandardCharsets.UTF_8);
            backupService.createBackup(folder, docPath, "MODIFIED").get(5, TimeUnit.SECONDS);

            Files.writeString(docPath, "Finalized Unit 1 questions with answer key rubric, grading weights, and reference citations for exam review.", StandardCharsets.UTF_8);
            backupService.createBackup(folder, docPath, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> backups = backupService.getBackupsForUser(userId);
            env.assertTrue("3 versions created for UI test", backups.size() == 3);

            for (Backup b : backups) {
                if (b.getVersion() == 2) {
                    backupService.setBackupPinned(b.getId(), userId, true);
                    backupService.updateVersionMetadata(b.getId(), userId, "Reviewed Draft", "Approved by faculty advisor before adding grading rubric.");
                    b.setPinned(true);
                    b.setLabel("Reviewed Draft");
                    b.setNote("Approved by faculty advisor before adding grading rubric.");
                } else if (b.getVersion() == 3) {
                    backupService.updateVersionMetadata(b.getId(), userId, "Exam Ready", "Finalized question bank with complete answer rubric.");
                    b.setLabel("Exam Ready");
                    b.setNote("Finalized question bank with complete answer rubric.");
                    b.setActive(true);
                } else {
                    b.setActive(false);
                }
            }

            File outDir = new File("target/regression-screenshots/TestOfficeTempFilterAndVersionHistoryUI");
            if (!outDir.exists()) {
                outDir.mkdirs();
            }

            SwingUtilities.invokeAndWait(() -> {
                try {
                    verifyAndRenderTheme(env, backupService, userId, backups, false,
                        new File(outDir, "version_history_polished_dark.png"));
                    verifyAndRenderTheme(env, backupService, userId, backups, true,
                        new File(outDir, "version_history_polished_light.png"));
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            });
        } finally {
            Theme.setDarkMode(true);
            backupService.shutdown();
        }
    }

    private static void verifyAndRenderTheme(IsolatedTestEnv env, BackupService backupService, int userId,
                                             List<Backup> backups, boolean isLight, File outputPng) throws Exception {
        Theme.setDarkMode(!isLight);
        String mode = isLight ? "LIGHT" : "DARK";

        MyFilesPanel panel = new MyFilesPanel(backupService, userId);
        panel.setSize(1120, 720);
        panel.setPreferredSize(new Dimension(1120, 720));

        panel.showVersions("Unit 1 questions.docx", backups, backups.size(), "Network Security / Unit 1");
        layoutRecursively(panel);

        JPanel versionContent = panel.getVersionContent();
        env.assertTrue("[" + mode + "] versionContent has 3 version rows",
            versionContent.getComponentCount() == 3);

        // Check all labels in header and versionContent
        List<JLabel> allLabels = new ArrayList<>();
        collectComponents(panel, JLabel.class, allLabels);

        boolean foundFullFileName = allLabels.stream().anyMatch(l -> "Unit 1 questions.docx".equals(l.getText()) && l.getWidth() > 150);
        boolean foundRepoContext = allLabels.stream().anyMatch(l -> l.getText() != null && l.getText().contains("Repository: Network Security / Unit 1") && l.getWidth() > 150);
        boolean foundVersionCount = allLabels.stream().anyMatch(l -> "3 versions".equals(l.getText()));
        boolean foundCustomLabel = allLabels.stream().anyMatch(l -> l.getText() != null && l.getText().contains("Exam Ready"));
        boolean foundNoteText = allLabels.stream().anyMatch(l -> l.getText() != null && l.getText().contains("Finalized question bank"));
        boolean foundActiveBadge = allLabels.stream().anyMatch(l -> "Active".equals(l.getText()));
        boolean foundLatestBadge = allLabels.stream().anyMatch(l -> "Latest".equals(l.getText()));
        boolean foundPinnedBadge = allLabels.stream().anyMatch(l -> "Pinned".equals(l.getText()));

        env.assertTrue("[" + mode + "] Full filename 'Unit 1 questions.docx' displayed clearly with sufficient width", foundFullFileName);
        env.assertTrue("[" + mode + "] Repository context 'Repository: Network Security / Unit 1' displayed clearly", foundRepoContext);
        env.assertTrue("[" + mode + "] Version count metadata '3 versions' displayed", foundVersionCount);
        env.assertTrue("[" + mode + "] Custom label 'Exam Ready' displayed in primary row", foundCustomLabel);
        env.assertTrue("[" + mode + "] Version note/description displayed in row", foundNoteText);
        env.assertTrue("[" + mode + "] 'Active', 'Latest', and 'Pinned' compact status badges displayed",
            foundActiveBadge && foundLatestBadge && foundPinnedBadge);

        // Verify every FalconButton in versionContent has sufficient width for its text (no '...' ellipsis)
        List<FalconButton> rowButtons = new ArrayList<>();
        collectComponents(versionContent, FalconButton.class, rowButtons);
        env.assertTrue("[" + mode + "] 15 action buttons across 3 rows", rowButtons.size() == 15);

        // Verify no duplicate "Active" button label exists (active row uses disabled "Restore" button)
        boolean anyActiveButtonLabel = rowButtons.stream().anyMatch(b -> "Active".equals(b.getText()));
        env.assertTrue("[" + mode + "] No duplicate 'Active' button label alongside 'Active' badge", !anyActiveButtonLabel);

        for (FalconButton btn : rowButtons) {
            FontMetrics fm = btn.getFontMetrics(btn.getFont());
            int textW = fm.stringWidth(btn.getText());
            Insets ins = btn.getInsets();
            int availW = btn.getPreferredSize().width - ins.left - ins.right;
            env.assertTrue("[" + mode + "] Button '" + btn.getText() + "' fits without truncation (avail=" + availW + "px, text=" + textW + "px)",
                availW >= textW);
        }

        // Render offscreen image for visual inspection
        BufferedImage img = new BufferedImage(1120, 720, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
        panel.printAll(g2);
        g2.dispose();

        ImageIO.write(img, "png", outputPng);
        env.assertTrue("[" + mode + "] Snapshot written to " + outputPng.getName(), outputPng.exists() && outputPng.length() > 1000);
    }

    /**
     * Test 6: VersionCompareDialog & ViewVersionDialog for Binary (.docx), Text (.md), and Error states in Light and Dark themes.
     */
    private static void test06VersionCompareDialogTextBinaryAndErrorStatesInBothThemes(IsolatedTestEnv env) throws Exception {
        System.out.println("\n--- Test 6: VersionCompareDialog (Binary, Text, Error) & ViewVersionDialog Rendering ---");

        IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storage);
        try {
            int userId = env.createUser("cmp_ui_user", "fixture-5eb2793857ff@example.invalid");
            new UserService().updateSupabaseUserId(userId, "00000000-0000-0000-0000-000000000505");

            Path repoDir = env.createDirectory("CompareRepo");
            Folder folder = addFolder(env, userId, "CompareRepo", repoDir);

            // 1. Binary Office file (.docx) with 2 versions
            Path docxPath = repoDir.resolve("Unit 1 questions.docx");
            Files.writeString(docxPath, "DOCX_BINARY_ARCHIVE_V1_47_BYTES_INITIAL_CONTENT", StandardCharsets.UTF_8);
            backupService.createBackup(folder, docxPath, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(docxPath, "DOCX_BINARY_ARCHIVE_V2_69_BYTES_UPDATED_WITH_NEW_EXAM_QUESTIONS_ADDED", StandardCharsets.UTF_8);
            backupService.createBackup(folder, docxPath, "MODIFIED").get(5, TimeUnit.SECONDS);

            // 2. Text file (.md) with 2 versions
            Path mdPath = repoDir.resolve("Architecture_Notes.md");
            Files.writeString(mdPath, "# Network Security Architecture\n- Layer 1: Physical\n- Layer 2: Data Link\n- Old Firewall Rule: ALLOW ALL\n", StandardCharsets.UTF_8);
            backupService.createBackup(folder, mdPath, "CREATED").get(5, TimeUnit.SECONDS);

            Files.writeString(mdPath, "# Network Security Architecture\n- Layer 1: Physical\n- Layer 2: Data Link\n- Zero Trust Policy: mTLS Required\n- Audit Logging: Enabled\n", StandardCharsets.UTF_8);
            backupService.createBackup(folder, mdPath, "MODIFIED").get(5, TimeUnit.SECONDS);

            List<Backup> all = backupService.getBackupsForUser(userId);
            Backup docxV1 = all.stream().filter(b -> "Unit 1 questions.docx".equals(b.getFileName()) && b.getVersion() == 1).findFirst().orElseThrow();
            Backup docxV2 = all.stream().filter(b -> "Unit 1 questions.docx".equals(b.getFileName()) && b.getVersion() == 2).findFirst().orElseThrow();
            docxV2.setLabel("Reviewed Draft");
            docxV2.setPinned(true);

            Backup mdV1 = all.stream().filter(b -> "Architecture_Notes.md".equals(b.getFileName()) && b.getVersion() == 1).findFirst().orElseThrow();
            Backup mdV2 = all.stream().filter(b -> "Architecture_Notes.md".equals(b.getFileName()) && b.getVersion() == 2).findFirst().orElseThrow();
            mdV2.setLabel("Zero Trust Update");

            // Missing archive backup for "Unable to compare" error state
            Backup missingBackup = new Backup(userId, folder.getId(), "Unit 1 questions.docx",
                "Unit 1 questions.docx", repoDir.resolve("missing_original_file.docx").toString(),
                repoDir.resolve("nonexistent_archive.zip").toString(), null, 99, "MODIFIED", env.now());

            File outDir = new File("target/regression-screenshots/TestOfficeTempFilterAndVersionHistoryUI");
            if (!outDir.exists()) outDir.mkdirs();

            for (boolean isLight : new boolean[]{false, true}) {
                String suffix = isLight ? "light" : "dark";
                String mode = isLight ? "LIGHT" : "DARK";
                Theme.setDarkMode(!isLight);

                // A. Binary Compare Dialog
                VersionCompareDialog binDlg = createAndWaitDialog(() -> new VersionCompareDialog(null, docxV1, docxV2, backupService));
                renderDialogToPng(binDlg, new File(outDir, "compare_binary_" + suffix + ".png"));
                List<JLabel> binLabels = new ArrayList<>();
                collectComponents(binDlg.getContentPane(), JLabel.class, binLabels);
                env.assertTrue("[" + mode + "] Binary compare shows 'Modified' status",
                    binLabels.stream().anyMatch(l -> "Modified".equals(l.getText())));
                env.assertTrue("[" + mode + "] Binary compare shows short notice",
                    binLabels.stream().anyMatch(l -> l.getText() != null && l.getText().contains("Binary file comparison checks stored content, not document text")));
                List<FalconButton> binButtons = new ArrayList<>();
                collectComponents(binDlg.getContentPane(), FalconButton.class, binButtons);
                env.assertTrue("[" + mode + "] Binary compare hides checksums by default with 'Show Checksums' toggle",
                    binButtons.stream().anyMatch(b -> "Show Checksums".equals(b.getText())));
                SwingUtilities.invokeAndWait(binDlg::dispose);

                // B. Text Compare Dialog
                VersionCompareDialog txtDlg = createAndWaitDialog(() -> new VersionCompareDialog(null, mdV1, mdV2, backupService));
                renderDialogToPng(txtDlg, new File(outDir, "compare_text_" + suffix + ".png"));
                List<JLabel> txtLabels = new ArrayList<>();
                collectComponents(txtDlg.getContentPane(), JLabel.class, txtLabels);
                env.assertTrue("[" + mode + "] Text compare shows 'Modified' badge",
                    txtLabels.stream().anyMatch(l -> "Modified".equals(l.getText())));
                env.assertTrue("[" + mode + "] Text compare shows additions count",
                    txtLabels.stream().anyMatch(l -> l.getText() != null && l.getText().contains("additions")));
                SwingUtilities.invokeAndWait(txtDlg::dispose);

                // C. Error Compare Dialog ("Unable to compare")
                VersionCompareDialog errDlg = createAndWaitDialog(() -> new VersionCompareDialog(null, docxV1, missingBackup, backupService));
                renderDialogToPng(errDlg, new File(outDir, "compare_error_" + suffix + ".png"));
                List<JLabel> errLabels = new ArrayList<>();
                collectComponents(errDlg.getContentPane(), JLabel.class, errLabels);
                env.assertTrue("[" + mode + "] Error compare shows 'Unable to compare' badge",
                    errLabels.stream().anyMatch(l -> "Unable to compare".equals(l.getText())));
                SwingUtilities.invokeAndWait(errDlg::dispose);

                // D. ViewVersionDialog
                ViewVersionDialog viewDlg = createAndWaitViewDialog(() -> new ViewVersionDialog(null, mdV2, true, backupService, () -> {}));
                renderDialogToPng(viewDlg, new File(outDir, "view_version_" + suffix + ".png"));
                SwingUtilities.invokeAndWait(viewDlg::dispose);
            }
        } finally {
            Theme.setDarkMode(true);
            backupService.shutdown();
        }
    }

    private interface DialogSupplier<T extends JDialog> {
        T get();
    }

    private static VersionCompareDialog createAndWaitDialog(DialogSupplier<VersionCompareDialog> supplier) throws Exception {
        final VersionCompareDialog[] holder = new VersionCompareDialog[1];
        SwingUtilities.invokeAndWait(() -> holder[0] = supplier.get());
        Thread.sleep(250); // Allow background SwingWorker to complete
        SwingUtilities.invokeAndWait(() -> layoutRecursively(holder[0].getContentPane()));
        return holder[0];
    }

    private static ViewVersionDialog createAndWaitViewDialog(DialogSupplier<ViewVersionDialog> supplier) throws Exception {
        final ViewVersionDialog[] holder = new ViewVersionDialog[1];
        SwingUtilities.invokeAndWait(() -> holder[0] = supplier.get());
        Thread.sleep(250);
        SwingUtilities.invokeAndWait(() -> layoutRecursively(holder[0].getContentPane()));
        return holder[0];
    }

    private static void renderDialogToPng(JDialog dlg, File outFile) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try {
                Container cp = dlg.getContentPane();
                int w = dlg.getWidth() > 0 ? dlg.getWidth() : 860;
                int h = dlg.getHeight() > 0 ? dlg.getHeight() : 640;
                cp.setSize(w, h);
                layoutRecursively(cp);
                BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g2 = img.createGraphics();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_LCD_HRGB);
                cp.printAll(g2);
                g2.dispose();
                ImageIO.write(img, "png", outFile);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
    }

    private static void layoutRecursively(Component comp) {
        comp.doLayout();
        if (comp instanceof Container cont) {
            for (Component child : cont.getComponents()) {
                if (child.getWidth() == 0 || child.getHeight() == 0) {
                    Dimension pref = child.getPreferredSize();
                    child.setSize(pref);
                }
                layoutRecursively(child);
            }
            cont.doLayout();
        }
    }

    private static <T extends Component> void collectComponents(Container root, Class<T> type, List<T> out) {
        for (Component c : root.getComponents()) {
            if (type.isInstance(c)) {
                out.add(type.cast(c));
            }
            if (c instanceof Container child) {
                collectComponents(child, type, out);
            }
        }
    }
}
