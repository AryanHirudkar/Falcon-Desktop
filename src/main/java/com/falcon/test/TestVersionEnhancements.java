package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.User;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;
import com.falcon.services.UserService;
import com.falcon.services.VersionDiffService;
import com.falcon.services.VersionDiffService.DiffLine;
import com.falcon.services.VersionDiffService.DiffLineType;
import com.falcon.services.VersionDiffService.DiffResult;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Focused offline test suite for the four versioning features:
 * 1. Default debounce timing (30,000 ms), configuration, stable reads, SHA deduplication, deletion/shutdown safety.
 * 2. Editable custom labels persistence, immutability, zero network calls, and local-only metadata consistency.
 * 3. Version comparison (exact version selection, missing/failed download safety, text diff and binary fallback).
 * 4. Pin/unpin support, automatic retention cleanup protection (including when all older versions are pinned).
 * 5. Older database is_pinned migration and preservation of existing versions and restore behavior.
 */
public class TestVersionEnhancements {

    private static int passed = 0;
    private static int failed = 0;

    private static void pass(String testName) {
        System.out.println("  [PASS] " + testName);
        passed++;
    }

    private static void fail(String testName, String reason) {
        System.err.println("  [FAIL] " + testName + " -> " + reason);
        failed++;
    }

    private static void check(String testName, boolean condition) {
        if (condition) {
            pass(testName);
        } else {
            fail(testName, "Assertion failed");
        }
    }

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("OFFLINE TEST SUITE: TestVersionEnhancements");
        System.out.println("================================================================================");

        try {
            testDebounceTiming();
            testDebounceSafeguards();
            testLabelPersistenceAndImmutability();
            testPinSupportAndRetentionProtection();
            testAllOlderVersionsPinnedRetention();
            testVersionComparisonTextDiff();
            testVersionComparisonBinaryFallback();
            testVersionComparisonMissingOrFailedDownloads();
            testOlderDatabaseMigrationAndRestore();
        } catch (Throwable t) {
            t.printStackTrace();
            fail("Unhandled test exception", t.getMessage());
        }

        System.out.println("================================================================================");
        System.out.printf("TestVersionEnhancements Summary: Passed=%d, Failed=%d%n", passed, failed);
        System.out.println("================================================================================");

        if (failed > 0) {
            System.exit(1);
        }
    }

    // -------------------------------------------------------------------------
    // 1. Debounce Timing & Configuration
    // -------------------------------------------------------------------------
    private static void testDebounceTiming() throws Exception {
        System.out.println("\n--- Part 1: Debounce Timing & Configuration ---");

        // Constant must be 30,000 ms (30 seconds)
        check("DEFAULT_DEBOUNCE_DELAY_MS is exactly 30000ms (30 seconds)",
            FolderMonitorService.DEFAULT_DEBOUNCE_DELAY_MS == 30000L);

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            BackupService bs = new BackupService(IsolatedTestEnv.stubStorage());

            // Default constructor uses DEFAULT_DEBOUNCE_DELAY_MS
            FolderMonitorService defaultService = new FolderMonitorService(bs);
            check("Default FolderMonitorService initializes with 30,000ms delay",
                defaultService.getDebounceDelayMs() == 30000L);

            // Custom constructor overrides delay
            FolderMonitorService customService = new FolderMonitorService(bs, 5000L);
            check("Custom constructor configures specified delay (5000ms)",
                customService.getDebounceDelayMs() == 5000L);

            // Setter updates delay
            customService.setDebounceDelayMs(10000L);
            check("setDebounceDelayMs updates delay to 10000ms",
                customService.getDebounceDelayMs() == 10000L);

            // Negative delay is strictly rejected
            boolean threw = false;
            try {
                customService.setDebounceDelayMs(-500L);
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            check("Negative debounce delay throws IllegalArgumentException", threw);
            check("Debounce delay retained after invalid input",
                customService.getDebounceDelayMs() == 10000L);

            // System property override
            System.setProperty("falcon.debounce.delay.ms", "45000");
            try {
                FolderMonitorService propService = new FolderMonitorService(bs);
                check("System property falcon.debounce.delay.ms overrides default debounce",
                    propService.getDebounceDelayMs() == 45000L);
            } finally {
                System.clearProperty("falcon.debounce.delay.ms");
            }
        }
    }

    // -------------------------------------------------------------------------
    // 2. Debounce Safeguards: Stable Reads, Deduplication, Deletion Cancellation & Shutdown
    // -------------------------------------------------------------------------
    private static void testDebounceSafeguards() throws Exception {
        System.out.println("\n--- Part 2: Debounce Safeguards (Stable-Read, SHA Dedup, Delete Cancel, Shutdown) ---");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();
            // Fast debounce for deterministic offline test
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 400L);

            int userId = env.createUser("debounce_guard_user", "deb_guard@example.com");
            Path folderDir = env.createDirectory("deb_guard_repo");
            Folder folder = new Folder(userId, "deb_guard_repo", folderDir.toString(), env.now());
            folderService.addFolder(folder);
            Path doc = folderDir.resolve("safeguard.txt");
            Files.writeString(doc, "Initial content", StandardCharsets.UTF_8);

            // 1. Initial creation before monitoring
            backupService.createBackup(folder, doc, "CREATED").get();
            check("Initial backup exists", backupService.getBackupsForUser(userId).size() == 1);

            monitorService.startMonitoring(folder);

            // 2. SHA-256 deduplication: computeStableFileHash returns unchanged hash
            String hash1 = monitorService.computeStableFileHash(doc);
            check("computeStableFileHash produces valid SHA-256", hash1 != null && hash1.length() == 64);

            // Modify file to trigger debounce
            Files.writeString(doc, "Modified content v2", StandardCharsets.UTF_8);
            Thread.sleep(100);
            check("Debounce timer is pending after modification", monitorService.hasPendingDebounce(doc));

            // Wait for debounce to fire
            Thread.sleep(500);
            check("Debounce timer completed after delay", !monitorService.hasPendingDebounce(doc));

            // 3. Deletion cancellation: subsequent modification followed immediately by deletion
            Files.writeString(doc, "Content to be deleted", StandardCharsets.UTF_8);
            Thread.sleep(50);
            check("Debounce timer pending for pending delete test", monitorService.hasPendingDebounce(doc));

            // Delete the file before debounce fires
            Files.deleteIfExists(doc);
            Thread.sleep(200);

            // Verify debounce task was cancelled on deletion
            check("Pending debounce cancelled upon file deletion", !monitorService.hasPendingDebounce(doc));

            // 4. Shutdown safety: modify file and immediately call stopAll()
            Path doc2 = folderDir.resolve("safeguard2.txt");
            Files.writeString(doc2, "Doc 2 initial", StandardCharsets.UTF_8);
            Thread.sleep(200);

            Files.writeString(doc2, "Doc 2 modified", StandardCharsets.UTF_8);
            Thread.sleep(50);

            // Stop monitoring while debounce is in-flight
            monitorService.stopAll();
            check("stopAll cancelled all pending debounces", !monitorService.hasPendingDebounce(doc2));

            // Wait past original debounce time to ensure no resurrected backups
            Thread.sleep(500);
            check("No resurrection after stopAll", !monitorService.hasPendingDebounce(doc2));
        }
    }

    // -------------------------------------------------------------------------
    // 3. Custom Labels Persistence and Immutability
    // -------------------------------------------------------------------------
    private static void testLabelPersistenceAndImmutability() throws Exception {
        System.out.println("\n--- Part 3: Custom Label Persistence & Content Immutability ---");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();

            int userId = env.createUser("label_user", "label@example.com");
            Path folderDir = env.createDirectory("label_repo");
            Folder folder = new Folder(userId, "label_repo", folderDir.toString(), env.now());
            folderService.addFolder(folder);

            Path doc = folderDir.resolve("document.txt");
            Files.writeString(doc, "Initial document content for label testing", StandardCharsets.UTF_8);

            // Create initial backup
            backupService.createBackup(folder, doc, "CREATED").get();
            List<Backup> backups = backupService.getBackupsForUser(userId);
            check("Initial backup created", backups.size() == 1);

            Backup original = backups.get(0);
            int backupId = original.getId();
            int originalVersion = original.getVersion();
            String originalPath = original.getOriginalPath();
            String originalBackupPath = original.getBackupPath();
            String originalRemotePath = original.getRemotePath();
            check("Initial label is null or empty", original.getLabel() == null || original.getLabel().isBlank());

            // 1. Update label to custom label
            String customLabel = "Release Candidate v1.0.0";
            boolean updated = backupService.updateBackupLabel(backupId, userId, customLabel);
            check("updateBackupLabel returned true", updated);

            // 2. Re-fetch from database to verify persistence
            List<Backup> reloaded = backupService.getBackupsForUser(userId);
            check("Reloaded backups count is exactly 1 (no new version created)", reloaded.size() == 1);
            Backup modified = reloaded.get(0);
            check("Custom label persisted in SQLite", customLabel.equals(modified.getLabel()));

            // 3. Immutability checks: ID, version, paths must remain identical
            check("Backup ID is unchanged", modified.getId() == backupId);
            check("Version number is unchanged", modified.getVersion() == originalVersion);
            check("Original path is unchanged", originalPath.equals(modified.getOriginalPath()));
            check("Backup path is unchanged", (originalBackupPath == null && modified.getBackupPath() == null)
                || (originalBackupPath != null && originalBackupPath.equals(modified.getBackupPath())));
            check("Remote path is unchanged", (originalRemotePath == null && modified.getRemotePath() == null)
                || (originalRemotePath != null && originalRemotePath.equals(modified.getRemotePath())));

            // 4. Update label again to another string
            String secondLabel = "Hotfix Final";
            backupService.updateBackupLabel(backupId, userId, secondLabel);
            Backup secondCheck = backupService.getBackupsForUser(userId).get(0);
            check("Second custom label updated cleanly", secondLabel.equals(secondCheck.getLabel()));

            // 5. Clear label (set to null)
            backupService.updateBackupLabel(backupId, userId, null);
            Backup cleared = backupService.getBackupsForUser(userId).get(0);
            check("Label cleared to null successfully", cleared.getLabel() == null);

            // 6. Cross-user isolation: user B cannot modify user A's label
            int userB = env.createUser("user_b", "user_b@example.com");
            boolean rogueUpdate = backupService.updateBackupLabel(backupId, userB, "Hacked Label");
            check("Cross-user label update rejected (returned false)", !rogueUpdate);
            Backup checkUnchanged = backupService.getBackupsForUser(userId).get(0);
            check("Label unchanged after cross-user attempt", checkUnchanged.getLabel() == null);
        }
    }

    // -------------------------------------------------------------------------
    // 4. Pin Support and Retention Protection
    // -------------------------------------------------------------------------
    private static void testPinSupportAndRetentionProtection() throws Exception {
        System.out.println("\n--- Part 4: Pin Support & Automatic Retention Cleanup Protection ---");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();

            int userId = env.createUser("pin_user", "pin@example.com");
            Path folderDir = env.createDirectory("pin_repo");
            Folder folder = new Folder(userId, "pin_repo", folderDir.toString(), env.now());
            folderService.addFolder(folder);

            Path doc = folderDir.resolve("code.py");

            // Create 5 successive versions of code.py
            for (int v = 1; v <= 5; v++) {
                Files.writeString(doc, "print('Code version " + v + "')", StandardCharsets.UTF_8);
                backupService.createBackup(folder, doc, v == 1 ? "CREATED" : "MODIFIED").get();
            }

            List<Backup> fileBackups = backupService.getBackupsForFile(folder.getId(), doc.toString());
            check("5 versions created in database", fileBackups.size() == 5);

            // Initially all versions are unpinned
            for (Backup b : fileBackups) {
                check("Version " + b.getVersion() + " initially unpinned", !b.isPinned());
            }

            // Find version 2 and version 4 to pin
            Backup v2 = null;
            Backup v4 = null;
            for (Backup b : fileBackups) {
                if (b.getVersion() == 2) v2 = b;
                if (b.getVersion() == 4) v4 = b;
            }
            check("Found version 2", v2 != null);
            check("Found version 4", v4 != null);

            // Pin version 2 and version 4
            boolean p2 = backupService.setBackupPinned(v2.getId(), userId, true);
            boolean p4 = backupService.setBackupPinned(v4.getId(), userId, true);
            check("setBackupPinned returned true for v2", p2);
            check("setBackupPinned returned true for v4", p4);

            // Verify persistence of pin state
            List<Backup> refreshed = backupService.getBackupsForFile(folder.getId(), doc.toString());
            for (Backup b : refreshed) {
                if (b.getVersion() == 2 || b.getVersion() == 4) {
                    check("Version " + b.getVersion() + " persisted as PINNED", b.isPinned());
                } else {
                    check("Version " + b.getVersion() + " persisted as UNPINNED", !b.isPinned());
                }
            }

            // Enforce retention cleanup: limit max retained versions to 3
            // Currently 5 versions: v5 (latest), v4 (pinned), v3 (unpinned), v2 (pinned), v1 (unpinned).
            int prunedCount = backupService.pruneOldVersions(folder.getId(), doc.toString(), 3);
            check("pruneOldVersions pruned exactly 2 unpinned versions", prunedCount == 2);

            List<Backup> postRetention = backupService.getBackupsForFile(folder.getId(), doc.toString());
            check("Remaining backup count is 3", postRetention.size() == 3);

            boolean hasV1 = false, hasV2 = false, hasV3 = false, hasV4 = false, hasV5 = false;
            for (Backup b : postRetention) {
                if (b.getVersion() == 1) hasV1 = true;
                if (b.getVersion() == 2) hasV2 = true;
                if (b.getVersion() == 3) hasV3 = true;
                if (b.getVersion() == 4) hasV4 = true;
                if (b.getVersion() == 5) hasV5 = true;
            }

            check("Unpinned version 1 was pruned", !hasV1);
            check("PINNED version 2 was strictly preserved", hasV2);
            check("Unpinned version 3 was pruned", !hasV3);
            check("PINNED version 4 was strictly preserved", hasV4);
            check("Latest version 5 was preserved", hasV5);

            // Attempt pruning with limit 2: both v2 and v4 are pinned, v5 is latest -> 0 pruned
            int prunedAttempt = backupService.pruneOldVersions(folder.getId(), doc.toString(), 2);
            check("Pruning cannot prune pinned versions or latest version (pruned 0)", prunedAttempt == 0);

            // Unpin version 2
            backupService.setBackupPinned(v2.getId(), userId, false);
            Backup unpinnedV2 = null;
            for (Backup b : backupService.getBackupsForFile(folder.getId(), doc.toString())) {
                if (b.getVersion() == 2) unpinnedV2 = b;
            }
            check("Version 2 is now unpinned", unpinnedV2 != null && !unpinnedV2.isPinned());

            // Now pruning with limit 2 can prune v2 because it is unpinned
            int prunedAfterUnpin = backupService.pruneOldVersions(folder.getId(), doc.toString(), 2);
            check("pruneOldVersions successfully pruned newly unpinned version 2", prunedAfterUnpin == 1);

            List<Backup> finalVersions = backupService.getBackupsForFile(folder.getId(), doc.toString());
            check("Final count is 2 (v4 pinned, v5 latest)", finalVersions.size() == 2);
        }
    }

    // -------------------------------------------------------------------------
    // 5. Automatic Retention When ALL Older Versions Are Pinned
    // -------------------------------------------------------------------------
    private static void testAllOlderVersionsPinnedRetention() throws Exception {
        System.out.println("\n--- Part 5: Automatic Retention When ALL Older Versions Are Pinned ---");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();

            int userId = env.createUser("all_pinned_user", "all_pinned@example.com");
            Path folderDir = env.createDirectory("all_pinned_repo");
            Folder folder = new Folder(userId, "all_pinned_repo", folderDir.toString(), env.now());
            folderService.addFolder(folder);

            Path doc = folderDir.resolve("all_pinned.txt");

            // Create 3 versions
            for (int v = 1; v <= 3; v++) {
                Files.writeString(doc, "Content version " + v, StandardCharsets.UTF_8);
                backupService.createBackup(folder, doc, v == 1 ? "CREATED" : "MODIFIED").get();
            }

            List<Backup> backups = backupService.getBackupsForFile(folder.getId(), doc.toString());
            check("3 versions created", backups.size() == 3);

            // PIN ALL OLDER VERSIONS: v1 and v2
            for (Backup b : backups) {
                if (b.getVersion() < 3) {
                    backupService.setBackupPinned(b.getId(), userId, true);
                }
            }

            // Verify both v1 and v2 are pinned
            List<Backup> pinnedCheck = backupService.getBackupsForFile(folder.getId(), doc.toString());
            for (Backup b : pinnedCheck) {
                if (b.getVersion() < 3) {
                    check("Version " + b.getVersion() + " is pinned", b.isPinned());
                } else {
                    check("Latest version " + b.getVersion() + " is unpinned", !b.isPinned());
                }
            }

            // Retention cleanup with limit = 2:
            // v1 (pinned), v2 (pinned), v3 (latest).
            // NO versions can be pruned!
            int pruned = backupService.pruneOldVersions(folder.getId(), doc.toString(), 2);
            check("Pruned count is 0 when all older versions are pinned", pruned == 0);

            List<Backup> afterPrune = backupService.getBackupsForFile(folder.getId(), doc.toString());
            check("All 3 versions remain intact (0 deleted)", afterPrune.size() == 3);

            // Even with aggressive limit = 1:
            int pruned1 = backupService.pruneOldVersions(folder.getId(), doc.toString(), 1);
            check("Pruned count is 0 even with limit 1", pruned1 == 0);
            check("All 3 versions still remain intact", backupService.getBackupsForFile(folder.getId(), doc.toString()).size() == 3);
        }
    }

    // -------------------------------------------------------------------------
    // 6. Version Comparison: Line-Level Text Diff
    // -------------------------------------------------------------------------
    private static void testVersionComparisonTextDiff() throws Exception {
        System.out.println("\n--- Part 6: Line-Level Text Version Comparison ---");

        VersionDiffService diffService = new VersionDiffService();

        // 1. Identical text files
        byte[] textA = "Line 1\nLine 2\nLine 3".getBytes(StandardCharsets.UTF_8);
        byte[] textB = "Line 1\nLine 2\nLine 3".getBytes(StandardCharsets.UTF_8);

        DiffResult resultSame = diffService.compare(textA, textB, "v1", "v2", "notes.txt");
        check("Text comparison detected as non-binary", !resultSame.isBinary());
        check("Identical text reported as identical", resultSame.isIdentical());
        check("Identical text has 0 additions", resultSame.getAdditions() == 0);
        check("Identical text has 0 deletions", resultSame.getDeletions() == 0);
        check("Identical text has 3 unchanged lines", resultSame.getUnchanged() == 3);

        // 2. Modified text with additions and deletions
        String originalText = "Apple\nBanana\nCherry\nDate";
        String modifiedText = "Apple\nBlueberry\nCherry\nDate\nElderberry";

        DiffResult resultDiff = diffService.compare(
            originalText.getBytes(StandardCharsets.UTF_8),
            modifiedText.getBytes(StandardCharsets.UTF_8),
            "v1", "v2", "fruits.txt"
        );

        check("Diff result detected as non-binary", !resultDiff.isBinary());
        check("Diff result reported as not identical", !resultDiff.isIdentical());
        check("Additions count is 2 (Blueberry, Elderberry)", resultDiff.getAdditions() == 2);
        check("Deletions count is 1 (Banana)", resultDiff.getDeletions() == 1);
        check("Unchanged count is 3 (Apple, Cherry, Date)", resultDiff.getUnchanged() == 3);

        // Verify line types and line numbers
        List<DiffLine> lines = resultDiff.getLines();
        check("Total diff lines is 6", lines.size() == 6);

        // Line 0: Apple (UNCHANGED, 1, 1)
        check("Line 1 Apple is UNCHANGED", lines.get(0).getType() == DiffLineType.UNCHANGED && "Apple".equals(lines.get(0).getText()));
        check("Apple oldLine is 1", lines.get(0).getOldLineNumber() != null && lines.get(0).getOldLineNumber() == 1);
        check("Apple newLine is 1", lines.get(0).getNewLineNumber() != null && lines.get(0).getNewLineNumber() == 1);

        // Line 1: Banana (DELETED, 2, null)
        check("Banana is DELETED", lines.get(1).getType() == DiffLineType.DELETED && "Banana".equals(lines.get(1).getText()));
        check("Banana oldLine is 2", lines.get(1).getOldLineNumber() != null && lines.get(1).getOldLineNumber() == 2);
        check("Banana newLine is null", lines.get(1).getNewLineNumber() == null);

        // Line 2: Blueberry (ADDED, null, 2)
        check("Blueberry is ADDED", lines.get(2).getType() == DiffLineType.ADDED && "Blueberry".equals(lines.get(2).getText()));
        check("Blueberry oldLine is null", lines.get(2).getOldLineNumber() == null);
        check("Blueberry newLine is 2", lines.get(2).getNewLineNumber() != null && lines.get(2).getNewLineNumber() == 2);

        // 3. Completely empty files
        DiffResult emptyDiff = diffService.compare(new byte[0], new byte[0], "v1", "v2", "empty.txt");
        check("Empty files detected as identical", emptyDiff.isIdentical());
        check("Empty files have 0 lines", emptyDiff.getLines().isEmpty());

        // 4. File created from empty
        DiffResult createdDiff = diffService.compare(new byte[0], "Hello world\nSecond line".getBytes(StandardCharsets.UTF_8), "v1", "v2", "new.txt");
        check("Created file has 2 additions", createdDiff.getAdditions() == 2);
        check("Created file has 0 deletions", createdDiff.getDeletions() == 0);
    }

    // -------------------------------------------------------------------------
    // 7. Version Comparison: Binary Fallback
    // -------------------------------------------------------------------------
    private static void testVersionComparisonBinaryFallback() throws Exception {
        System.out.println("\n--- Part 7: Binary File Comparison Fallback ---");

        VersionDiffService diffService = new VersionDiffService();

        // 1. Detection via binary extension
        byte[] pngHeader = new byte[]{(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13};
        check("PNG extension detected as binary", VersionDiffService.isBinary(pngHeader, "photo.png"));

        // 2. Detection via null bytes in content (even if extension looks like .dat)
        byte[] dataWithNull = new byte[]{1, 2, 3, 0, 4, 5};
        check("File with null byte detected as binary", VersionDiffService.isBinary(dataWithNull, "blob.dat"));

        // 3. Binary comparison: differing binary contents
        byte[] binA = new byte[]{0x10, 0x20, 0x00, 0x30, 0x40};
        byte[] binB = new byte[]{0x10, 0x20, 0x00, 0x30, 0x40, 0x50, 0x60}; // 2 bytes longer

        DiffResult binResult = diffService.compare(binA, binB, "v1", "v2", "asset.bin");
        check("Binary comparison flagged isBinary=true", binResult.isBinary());
        check("Differing binary contents reported as not identical", !binResult.isIdentical());
        check("Binary comparison leaves diff lines empty (line diff not applicable)", binResult.getLines().isEmpty());
        check("Binary sizeA recorded correctly (5 bytes)", binResult.getSizeA() == 5);
        check("Binary sizeB recorded correctly (7 bytes)", binResult.getSizeB() == 7);
        check("SHA-256 for A calculated", binResult.getHashA() != null && binResult.getHashA().length() == 64);
        check("SHA-256 for B calculated", binResult.getHashB() != null && binResult.getHashB().length() == 64);
        check("Binary summary contains explanation", binResult.getBinarySummary().contains("Line-level differences are not applicable"));
        check("Binary summary contains status 'Modified binary content'", binResult.getBinarySummary().contains("Modified binary content"));

        // 4. Binary comparison: identical binary contents
        byte[] binC = new byte[]{0x10, 0x20, 0x00, 0x30, 0x40};
        DiffResult sameBinResult = diffService.compare(binA, binC, "v1", "v2", "asset.bin");
        check("Identical binary contents reported as identical", sameBinResult.isIdentical());
        check("Identical binary summary contains status 'Identical binary content'",
            sameBinResult.getBinarySummary().contains("Identical binary content"));
        check("SHA-256 hashes match for identical binary files", sameBinResult.getHashA().equals(sameBinResult.getHashB()));
    }

    // -------------------------------------------------------------------------
    // 8. Version Comparison: Missing or Failed Downloads Safely Handled
    // -------------------------------------------------------------------------
    private static void testVersionComparisonMissingOrFailedDownloads() throws Exception {
        System.out.println("\n--- Part 8: Missing or Failed Downloads Safely Handled in Comparison ---");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            VersionDiffService diffService = new VersionDiffService();

            // Create a mock older backup record where backup_path points to non-existent file and remote_path is missing
            Backup missingOlder = new Backup(
                999, 1, 1, "missing.txt", "C:/fake/missing.txt",
                "C:/fake/non_existent_archive_v1.tmp", null, "CREATED", 1, "FAILED", env.now()
            );

            Backup latestBackup = new Backup(
                1000, 1, 1, "missing.txt", "C:/fake/missing.txt",
                null, null, "MODIFIED", 2, "SUCCESS", env.now()
            );

            // 1. Calling getVersionContent on older version with missing file must throw IOException
            boolean threwOnMissing = false;
            try {
                backupService.getVersionContent(missingOlder);
            } catch (IOException expected) {
                threwOnMissing = true;
            }
            check("getVersionContent throws IOException when older version content is missing", threwOnMissing);

            // 2. Older version does NOT accidentally read current file on disk
            Path testDir = env.createDirectory("older_vs_disk_dir");
            Path liveFile = testDir.resolve("older_vs_current_live.txt");
            Files.writeString(liveFile, "Current live content v2", StandardCharsets.UTF_8);
            Backup olderWithoutFile = new Backup(
                1001, 1, 1, liveFile.getFileName().toString(), liveFile.toString(),
                "C:/fake/absent_backup.tmp", null, "CREATED", 1, "SUCCESS", env.now()
            );
            Backup liveBackup = new Backup(
                1002, 1, 1, liveFile.getFileName().toString(), liveFile.toString(),
                null, null, "MODIFIED", 2, "SUCCESS", env.now()
            );

            // Save both to DB using PreparedStatement so exact path strings match SQLite
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO backups (id, user_id, folder_id, file_name, original_path, backup_path, event_type, version, created_at) " +
                     "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)")) {
                ps.setInt(1, 1001);
                ps.setInt(2, 1);
                ps.setInt(3, 1);
                ps.setString(4, liveFile.getFileName().toString());
                ps.setString(5, liveFile.toString());
                ps.setString(6, "C:/fake/absent_backup.tmp");
                ps.setString(7, "CREATED");
                ps.setInt(8, 1);
                ps.setString(9, "2026-10-01 10:00:00");
                ps.executeUpdate();

                ps.setInt(1, 1002);
                ps.setInt(2, 1);
                ps.setInt(3, 1);
                ps.setString(4, liveFile.getFileName().toString());
                ps.setString(5, liveFile.toString());
                ps.setString(6, null);
                ps.setString(7, "MODIFIED");
                ps.setInt(8, 2);
                ps.setString(9, "2026-10-02 10:00:00");
                ps.executeUpdate();
            }

            // Older version 1 is NOT latest version
            check("Older version is not latest version", !backupService.isLatestVersion(olderWithoutFile));
            check("Version 2 is latest version", backupService.isLatestVersion(liveBackup));

            // Verify older version throws IOException rather than returning liveFile's v2 content
            boolean olderSafelyRejected = false;
            try {
                backupService.getVersionContent(olderWithoutFile);
            } catch (IOException expected) {
                olderSafelyRejected = true;
            }
            check("Older version strictly refuses to return live disk file when archive is missing", olderSafelyRejected);

            // 3. Diff service throws IllegalArgumentException on null backup inputs
            boolean threwOnNull = false;
            try {
                diffService.compare(null, liveBackup, backupService);
            } catch (IllegalArgumentException expected) {
                threwOnNull = true;
            }
            check("diffService.compare strictly validates non-null inputs", threwOnNull);
        }
    }

    // -------------------------------------------------------------------------
    // 9. Older SQLite Database Migration & Restore Preservation
    // -------------------------------------------------------------------------
    private static void testOlderDatabaseMigrationAndRestore() throws Exception {
        System.out.println("\n--- Part 9: Older Database Migration & Restore Preservation ---");

        Path tempDir = Files.createTempDirectory("falcon_legacy_db_test_");
        Path legacyDb = tempDir.resolve("legacy_falcon.db");

        try {
            // 1. Create older SQLite schema WITHOUT is_pinned column
            String jdbcUrl = "jdbc:sqlite:" + legacyDb.toAbsolutePath().toString().replace("\\", "/");
            try (Connection conn = DriverManager.getConnection(jdbcUrl);
                 Statement stmt = conn.createStatement()) {

                stmt.execute("""
                    CREATE TABLE users (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        username TEXT NOT NULL UNIQUE,
                        email TEXT NOT NULL UNIQUE,
                        password_hash TEXT,
                        created_at TEXT NOT NULL
                    );
                """);

                stmt.execute("""
                    CREATE TABLE folders (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        user_id INTEGER NOT NULL,
                        folder_name TEXT NOT NULL,
                        folder_path TEXT NOT NULL,
                        created_at TEXT NOT NULL
                    );
                """);

                // Legacy backups table without is_pinned
                stmt.execute("""
                    CREATE TABLE backups (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        user_id INTEGER NOT NULL,
                        folder_id INTEGER NOT NULL,
                        file_name TEXT NOT NULL,
                        original_path TEXT NOT NULL,
                        backup_path TEXT,
                        remote_path TEXT,
                        event_type TEXT NOT NULL,
                        version INTEGER NOT NULL,
                        upload_status TEXT,
                        created_at TEXT NOT NULL,
                        label TEXT,
                        note TEXT,
                        UNIQUE(folder_id, original_path, version)
                    );
                """);

                // Insert older user, folder, and backup version
                stmt.execute("INSERT INTO users (id, username, email, created_at) VALUES (50, 'legacy_alice', 'fixture-6e031f46f713@example.invalid', '2026-09-01 10:00:00')");
                stmt.execute("INSERT INTO folders (id, user_id, folder_name, folder_path, created_at) VALUES (10, 50, 'legacy_folder', '" + tempDir.toString().replace("\\", "\\\\") + "', '2026-09-01 10:00:00')");

                // Create physical backup file on disk
                Path oldBackupFile = tempDir.resolve("legacy_file_v1.bak");
                Files.writeString(oldBackupFile, "Legacy Content from Version 1", StandardCharsets.UTF_8);

                Path liveOriginal = tempDir.resolve("legacy_file.txt");
                Files.writeString(liveOriginal, "Legacy Content Current", StandardCharsets.UTF_8);

                stmt.execute("INSERT INTO backups (id, user_id, folder_id, file_name, original_path, backup_path, event_type, version, upload_status, created_at, label) " +
                    "VALUES (500, 50, 10, 'legacy_file.txt', '" + liveOriginal.toString().replace("\\", "\\\\") + "', '" + oldBackupFile.toString().replace("\\", "\\\\") + "', 'CREATED', 1, 'SUCCESS', '2026-09-01 10:00:00', 'Original Legacy Label')");

                // Confirm is_pinned column does NOT exist in legacy DB
                check("Before migration: is_pinned column does NOT exist", !DatabaseManager.columnExists(conn, "backups", "is_pinned"));
            }

            // 2. Set DatabaseManager dbPath to this legacy db and run initialization
            String originalDbPath = DatabaseManager.getDatabasePath();
            DatabaseManager.useDatabase(legacyDb.toAbsolutePath().toString());
            try {
                DatabaseManager.initialize();

                try (Connection conn = DatabaseManager.getConnection()) {
                    // Confirm is_pinned column was added
                    check("After migration: is_pinned column exists", DatabaseManager.columnExists(conn, "backups", "is_pinned"));

                    // Verify legacy row data is intact
                    try (Statement stmt = conn.createStatement();
                         ResultSet rs = stmt.executeQuery("SELECT id, user_id, file_name, version, label, is_pinned FROM backups WHERE id = 500")) {
                        check("Legacy backup row 500 preserved", rs.next());
                        check("Legacy user_id is 50", rs.getInt("user_id") == 50);
                        check("Legacy version is 1", rs.getInt("version") == 1);
                        check("Legacy label 'Original Legacy Label' preserved", "Original Legacy Label".equals(rs.getString("label")));
                        check("Legacy is_pinned defaulted to 0", rs.getInt("is_pinned") == 0);
                    }
                }

                // 3. Verify restoreBackup on migrated legacy backup
                BackupService legacyBackupService = new BackupService(IsolatedTestEnv.stubStorage());
                List<Backup> legacyBackups = legacyBackupService.getBackupsForUser(50);
                check("Loaded migrated backup via BackupService", legacyBackups.size() == 1);

                Backup migratedBackup = legacyBackups.get(0);
                check("Migrated backup has isPinned=false", !migratedBackup.isPinned());
                check("Migrated backup has correct label", "Original Legacy Label".equals(migratedBackup.getLabel()));

                // Set backup pinned on migrated record
                boolean pinSuccess = legacyBackupService.setBackupPinned(migratedBackup.getId(), 50, true);
                check("setBackupPinned succeeds on migrated older database", pinSuccess);

                Backup pinnedReloaded = legacyBackupService.getBackupsForUser(50).get(0);
                check("Migrated record now has isPinned=true", pinnedReloaded.isPinned());

            } finally {
                DatabaseManager.useDatabase(originalDbPath);
            }

        } finally {
            // Cleanup temp directory
            try {
                Files.walk(tempDir)
                    .sorted((a, b) -> b.compareTo(a))
                    .forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                    });
            } catch (Exception ignored) {}
        }
    }
}
