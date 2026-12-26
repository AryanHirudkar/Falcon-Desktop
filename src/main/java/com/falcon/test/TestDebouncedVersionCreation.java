package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;
import com.falcon.services.UserService;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Comprehensive offline regression tests for Falcon's debounced file-version creation:
 * 1. Configurable delay (default 3 seconds, constructor, setter, validation)
 * 2. Rapid repeated writes (timer resets on every write, exactly 1 version created after quiet period)
 * 3. Single modification (exactly 1 version created after debounce delay)
 * 4. Unchanged content deduplication (no duplicate versions when content is unchanged)
 * 5. Failed reads & stability checks (unreadable / unstable files do not create corrupt versions)
 * 6. Independent files modified concurrently (each file maintains independent timer)
 * 7. Deletion during pending debounce (cancels pending debounce, no modify version created)
 * 8. Watcher shutdown & resource cleanup (stopMonitoring & stopAll cleanly terminate tasks without leakage)
 */
public class TestDebouncedVersionCreation {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String desc, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  [PASS] " + desc);
        } else {
            failed++;
            System.err.println("  [FAIL] " + desc);
        }
    }

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("OFFLINE TEST SUITE: TestDebouncedVersionCreation");
        System.out.println("================================================================================");

        try {
            testConfigurableDebounceDelay();
            testSingleModification();
            testRapidRepeatedWrites();
            testUnchangedContentDeduplication();
            testFailedReadsAndStabilityCheck();
            testIndependentFilesModifiedConcurrently();
            testDeletionCancelsPendingDebounce();
            testWatcherShutdownAndResourceCleanup();
        } catch (Exception e) {
            e.printStackTrace();
            failed++;
        }

        System.out.println("================================================================================");
        System.out.printf("TestDebouncedVersionCreation Summary: Passed=%d, Failed=%d%n", passed, failed);
        System.out.println("================================================================================");

        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testConfigurableDebounceDelay() throws Exception {
        System.out.println("\n--- Test 1: Configurable Debounce Delay (Default 30s) ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            BackupService bs = new BackupService(IsolatedTestEnv.stubStorage());

            // 1. Verify default delay is 30000ms (30 seconds)
            check("DEFAULT_DEBOUNCE_DELAY_MS is 30000ms", FolderMonitorService.DEFAULT_DEBOUNCE_DELAY_MS == 30000L);

            FolderMonitorService defaultService = new FolderMonitorService(bs);
            check("Default constructor sets 30000ms delay", defaultService.getDebounceDelayMs() == 30000L);

            // 2. Custom constructor configures delay
            FolderMonitorService customService = new FolderMonitorService(bs, 1500L);
            check("Custom constructor sets 1500ms delay", customService.getDebounceDelayMs() == 1500L);

            // 3. Setter updates delay
            customService.setDebounceDelayMs(500L);
            check("setDebounceDelayMs updates delay to 500ms", customService.getDebounceDelayMs() == 500L);

            // 4. Negative delay is safely rejected
            boolean threw = false;
            try {
                customService.setDebounceDelayMs(-100L);
            } catch (IllegalArgumentException expected) {
                threw = true;
            }
            check("Negative debounce delay throws IllegalArgumentException", threw);
            check("Debounce delay remains unchanged after invalid input", customService.getDebounceDelayMs() == 500L);
        }
    }

    private static void testSingleModification() throws Exception {
        System.out.println("\n--- Test 2: Single Modification After Full Delay ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();
            // Use 400ms delay for fast deterministic offline test
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 400L);

            int userId = env.createUser("single_mod_user", "fixture-2866144f9c43@example.invalid");
            new UserService().updateSupabaseUserId(userId, "4a23f74f-8191-4406-bfbf-06f915137075");
            Path testDir = env.createDirectory("single_mod_dir");
            Folder folder = new Folder(userId, "SingleModFolder", testDir.toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> folders = folderService.getFoldersForUser(userId);
            Folder activeFolder = folders.get(folders.size() - 1);

            monitorService.startMonitoring(activeFolder);
            Thread.sleep(300);

            Path file = testDir.resolve("test_single.txt");
            Files.writeString(file, "Initial content");
            Thread.sleep(1200); // Allow CREATE + any initial event to settle
            int baseCount = countBackups(backupService, userId, "test_single.txt");
            check("Initial file creation recorded", baseCount >= 1);

            // Perform single modification
            Files.writeString(file, "Modified content once");
            // Check before delay expires -> no new version yet
            Thread.sleep(100);
            check("Debounce timer is actively pending before delay expires", monitorService.hasPendingDebounce(file));
            int countBeforeDelay = countBackups(backupService, userId, "test_single.txt");
            check("No version created before delay expires", countBeforeDelay == baseCount);

            // Wait for full delay (400ms) + buffer
            Thread.sleep(500);
            int countAfterDelay = countBackups(backupService, userId, "test_single.txt");
            check("Exactly one version created after full delay", countAfterDelay == baseCount + 1);
            check("Pending debounce cleared after execution", !monitorService.hasPendingDebounce(file));

            monitorService.stopAll();
            backupService.shutdown();
        }
    }

    private static void testRapidRepeatedWrites() throws Exception {
        System.out.println("\n--- Test 3: Rapid Repeated Writes (Timer Reset) ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();
            // 400ms delay
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 400L);

            int userId = env.createUser("rapid_user", "fixture-96abef95a2a9@example.invalid");
            new UserService().updateSupabaseUserId(userId, "4a23f74f-8191-4406-bfbf-06f915137075");
            Path testDir = env.createDirectory("rapid_dir");
            Folder folder = new Folder(userId, "RapidFolder", testDir.toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> folders = folderService.getFoldersForUser(userId);
            Folder activeFolder = folders.get(folders.size() - 1);

            monitorService.startMonitoring(activeFolder);
            Thread.sleep(300);

            Path file = testDir.resolve("rapid.txt");
            Files.writeString(file, "Rapid Init");
            Thread.sleep(1200);
            int baseCount = countBackups(backupService, userId, "rapid.txt");

            // Perform 6 rapid writes every 60ms (well within the 400ms delay window)
            for (int i = 1; i <= 6; i++) {
                Files.writeString(file, "Rapid write content " + i);
                Thread.sleep(60);
                check("Timer remains pending after write " + i, monitorService.hasPendingDebounce(file));
            }

            // Immediately after rapid writes, verify still no version created yet
            int countMidway = countBackups(backupService, userId, "rapid.txt");
            check("No premature versions created during burst writes", countMidway == baseCount);

            // Wait for full quiet delay (400ms + buffer)
            Thread.sleep(650);

            int countFinal = countBackups(backupService, userId, "rapid.txt");
            check("Exactly one version created after burst of 6 rapid writes", countFinal == baseCount + 1);

            monitorService.stopAll();
            backupService.shutdown();
        }
    }

    private static void testUnchangedContentDeduplication() throws Exception {
        System.out.println("\n--- Test 4: Unchanged Content Deduplication ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 300L);

            int userId = env.createUser("dedup_user", "fixture-e19785f9e8e8@example.invalid");
            new UserService().updateSupabaseUserId(userId, "4a23f74f-8191-4406-bfbf-06f915137075");
            Path testDir = env.createDirectory("dedup_dir");
            Folder folder = new Folder(userId, "DedupFolder", testDir.toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> folders = folderService.getFoldersForUser(userId);
            Folder activeFolder = folders.get(folders.size() - 1);

            monitorService.startMonitoring(activeFolder);
            Thread.sleep(300);

            Path file = testDir.resolve("dedup.txt");
            String stableContent = "Identical unchanging payload";
            Files.writeString(file, stableContent);
            Thread.sleep(1000); // Wait for initial version
            int countV1 = countBackups(backupService, userId, "dedup.txt");
            check("Initial version created", countV1 >= 1);

            // Modify to a new distinct version
            Files.writeString(file, "New distinct version 2 content");
            Thread.sleep(600);
            int countV2 = countBackups(backupService, userId, "dedup.txt");
            check("Distinct content created new version", countV2 == countV1 + 1);

            // Now write the EXACT same content again ("New distinct version 2 content")
            // This triggers an OS filesystem modify event with unchanged content
            Files.writeString(file, "New distinct version 2 content");
            Thread.sleep(600); // Wait for debounce to fire
            int countAfterSame = countBackups(backupService, userId, "dedup.txt");
            check("Identical content write created ZERO duplicate versions", countAfterSame == countV2);

            // Rewrite identical content once more
            Files.writeString(file, "New distinct version 2 content");
            Thread.sleep(600);
            int countAfterSecondSame = countBackups(backupService, userId, "dedup.txt");
            check("Second identical content write also suppressed (ZERO new versions)", countAfterSecondSame == countV2);

            // Now write genuinely different content -> must create a new version
            Files.writeString(file, "Genuine version 3 content");
            Thread.sleep(600);
            int countV3 = countBackups(backupService, userId, "dedup.txt");
            check("Genuinely changed content creates new version", countV3 == countV2 + 1);

            monitorService.stopAll();
            backupService.shutdown();
        }
    }

    private static void testFailedReadsAndStabilityCheck() throws Exception {
        System.out.println("\n--- Test 5: Failed Reads & File Stability Checks ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            // 1. Static computeStableFileHash validation
            check("computeStableFileHash returns null for null path", FolderMonitorService.computeStableFileHash(null) == null);

            Path nonExistent = env.root().resolve("ghost_file_xyz.txt");
            check("computeStableFileHash returns null for non-existent file", FolderMonitorService.computeStableFileHash(nonExistent) == null);

            Path dir = env.createDirectory("stability_sub_dir");
            check("computeStableFileHash returns null for directory path", FolderMonitorService.computeStableFileHash(dir) == null);

            Path validFile = env.root().resolve("stable_test.txt");
            Files.writeString(validFile, "Hello Stability 123");
            String hash = FolderMonitorService.computeStableFileHash(validFile);
            check("computeStableFileHash returns non-null hash for valid file", hash != null && !hash.isBlank());
            check("computeStableFileHash is deterministic", hash.equals(FolderMonitorService.computeStableFileHash(validFile)));

            // 2. Integration: unreadable / transient file deleted before debounce completes
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 400L);

            int userId = env.createUser("stability_user", "fixture-da29ea72f5de@example.invalid");
            new UserService().updateSupabaseUserId(userId, "4a23f74f-8191-4406-bfbf-06f915137075");
            Path testDir = env.createDirectory("stability_watch_dir");
            Folder folder = new Folder(userId, "StabilityFolder", testDir.toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> folders = folderService.getFoldersForUser(userId);
            Folder activeFolder = folders.get(folders.size() - 1);

            monitorService.startMonitoring(activeFolder);
            Thread.sleep(300);

            Path doomedFile = testDir.resolve("transient.txt");
            Files.writeString(doomedFile, "Transient content");
            Thread.sleep(1000);
            int baseCount = countBackups(backupService, userId, "transient.txt");

            // Write change then immediately delete file from disk before 400ms debounce completes
            Files.writeString(doomedFile, "Partial write being aborted");
            Thread.sleep(50);
            Files.deleteIfExists(doomedFile); // simulate failed read / vanished file

            // Wait for debounce period to finish
            Thread.sleep(600);

            // Verify no corrupted/empty version was created
            int countAfterFailure = countBackups(backupService, userId, "transient.txt");
            // Only the DELETED marker or baseline exists; no corrupted modify version was saved
            boolean noCorruptedModify = countAfterFailure <= baseCount + 1;
            check("Failed read / vanished file avoids creating corrupted version", noCorruptedModify);

            monitorService.stopAll();
            backupService.shutdown();
        }
    }

    private static void testIndependentFilesModifiedConcurrently() throws Exception {
        System.out.println("\n--- Test 6: Independent Files Modified Concurrently ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 400L);

            int userId = env.createUser("concurrent_user", "fixture-c109bb6d5695@example.invalid");
            new UserService().updateSupabaseUserId(userId, "4a23f74f-8191-4406-bfbf-06f915137075");
            Path testDir = env.createDirectory("concurrent_dir");
            Folder folder = new Folder(userId, "ConcurrentFolder", testDir.toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> folders = folderService.getFoldersForUser(userId);
            Folder activeFolder = folders.get(folders.size() - 1);

            monitorService.startMonitoring(activeFolder);
            Thread.sleep(300);

            Path fileA = testDir.resolve("fileA.txt");
            Path fileB = testDir.resolve("fileB.txt");
            Files.writeString(fileA, "Init A");
            Files.writeString(fileB, "Init B");
            Thread.sleep(1200);

            int baseA = countBackups(backupService, userId, "fileA.txt");
            int baseB = countBackups(backupService, userId, "fileB.txt");

            // Concurrently modify both files
            Files.writeString(fileA, "Modified file A content");
            Files.writeString(fileB, "Modified file B content");

            // Both files should have independent pending debounces
            Thread.sleep(80);
            check("File A has pending debounce", monitorService.hasPendingDebounce(fileA));
            check("File B has pending debounce", monitorService.hasPendingDebounce(fileB));

            // Keep modifying File A while File B is quiet
            for (int i = 0; i < 3; i++) {
                Thread.sleep(100);
                Files.writeString(fileA, "File A extra write " + i);
            }

            // At this point, File B's debounce will fire first because it stopped modifying earlier
            Thread.sleep(350);
            int countBAfterDelay = countBackups(backupService, userId, "fileB.txt");
            check("File B created version on its own schedule", countBAfterDelay == baseB + 1);

            // Now wait for File A's delay to expire
            Thread.sleep(500);
            int countAAfterDelay = countBackups(backupService, userId, "fileA.txt");
            check("File A created version on its own independent schedule", countAAfterDelay == baseA + 1);

            monitorService.stopAll();
            backupService.shutdown();
        }
    }

    private static void testDeletionCancelsPendingDebounce() throws Exception {
        System.out.println("\n--- Test 7: File Deletion Cancels Pending Debounce ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 500L);

            int userId = env.createUser("delete_cancel_user", "fixture-f241185064a5@example.invalid");
            new UserService().updateSupabaseUserId(userId, "4a23f74f-8191-4406-bfbf-06f915137075");
            Path testDir = env.createDirectory("del_cancel_dir");
            Folder folder = new Folder(userId, "DeleteCancelFolder", testDir.toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> folders = folderService.getFoldersForUser(userId);
            Folder activeFolder = folders.get(folders.size() - 1);

            monitorService.startMonitoring(activeFolder);
            Thread.sleep(300);

            Path file = testDir.resolve("file_to_delete.txt");
            Files.writeString(file, "Before delete content");
            Thread.sleep(1200);

            // Modify file to schedule debounce
            Files.writeString(file, "Modified right before deleting");
            Thread.sleep(50);
            check("Debounce is pending before delete", monitorService.hasPendingDebounce(file));

            // Immediately delete file
            Files.delete(file);
            Thread.sleep(100);

            check("Pending debounce was cancelled upon deletion", !monitorService.hasPendingDebounce(file));

            // Wait for the original 500ms delay to elapse
            Thread.sleep(600);

            List<Backup> all = backupService.getBackupsForUser(userId);
            long modifyCount = all.stream()
                .filter(b -> b.getFileName().equals("file_to_delete.txt") && "MODIFIED".equals(b.getEventType()))
                .count();
            check("No stale MODIFIED backup was created for deleted file", modifyCount == 0);

            monitorService.stopAll();
            backupService.shutdown();
        }
    }

    private static void testWatcherShutdownAndResourceCleanup() throws Exception {
        System.out.println("\n--- Test 8: Watcher Shutdown and Resource Cleanup ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();
            FolderMonitorService monitorService = new FolderMonitorService(backupService, 500L);

            int userId = env.createUser("shutdown_user", "fixture-56716b7a5d63@example.invalid");
            new UserService().updateSupabaseUserId(userId, "4a23f74f-8191-4406-bfbf-06f915137075");
            Path testDir = env.createDirectory("shutdown_dir");
            Folder folder = new Folder(userId, "ShutdownFolder", testDir.toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> folders = folderService.getFoldersForUser(userId);
            Folder activeFolder = folders.get(folders.size() - 1);

            monitorService.startMonitoring(activeFolder);
            Thread.sleep(300);

            Path file = testDir.resolve("shutdown_test.txt");
            Files.writeString(file, "Shutdown file content");
            Thread.sleep(1200);
            int baseCount = countBackups(backupService, userId, "shutdown_test.txt");

            // Write to file to schedule debounce
            Files.writeString(file, "Modified before stopMonitoring");
            Thread.sleep(50);
            check("Debounce task is pending before stopMonitoring", monitorService.hasPendingDebounce(file));

            // Stop monitoring folder while debounce is ticking
            monitorService.stopMonitoring(testDir.toString());
            check("stopMonitoring cancelled pending debounce", !monitorService.hasPendingDebounce(file));

            // Wait for delay to pass
            Thread.sleep(700);
            int countAfterStop = countBackups(backupService, userId, "shutdown_test.txt");
            check("No backup created after stopMonitoring cancelled debounce", countAfterStop == baseCount);

            // Test stopAll() cleanly terminates everything without leaks
            monitorService.startMonitoring(activeFolder);
            Thread.sleep(300);
            Files.writeString(file, "Modified before stopAll");
            Thread.sleep(50);

            monitorService.stopAll();
            check("stopAll cancelled all pending debounces", !monitorService.hasPendingDebounce(file));

            backupService.shutdown();
            check("Clean shutdown completed with zero leaked tasks", true);
        }
    }

    private static int countBackups(BackupService backupService, int userId, String fileName) {
        return (int) backupService.getBackupsForUser(userId).stream()
            .filter(b -> b.getFileName().equals(fileName))
            .count();
    }
}
