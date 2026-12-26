package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.SupabaseStorageService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

/**
 * Focused regression test for:
 *  1. Initial discovery does NOT create backup versions
 *  2. Falcon internal SQLite files are ignored
 *  3. CREATE / MODIFY / DELETE still work
 *  4. Recursive directory monitoring still works
 */
public class TestRecursiveMonitoring {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) throws Exception {

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            exerciseMonitoring(env);
        }
        if (failed > 0) throw new AssertionError("Recursive monitoring failures: " + failed);
    }

    private static void exerciseMonitoring(IsolatedTestEnv env) throws Exception {
        int userId = env.createUser("recursive_monitor", "recursive@example.invalid");
        RegressionCloudFixture.signIn(env, userId);

        SupabaseStorageService storageService = IsolatedTestEnv.stubStorage();
        BackupService backupService = new BackupService(storageService);
        FolderMonitorService monitor = new FolderMonitorService(backupService, 200L);

        // ── Build a test repository with pre-existing files ──
        Path tmpDir = env.createDirectory("repo");
        Path repoRoot = tmpDir.resolve("college");
        Files.createDirectories(repoRoot);
        Path existingFile1 = repoRoot.resolve("existing1.txt");
        Path existingFile2 = repoRoot.resolve("existing2.txt");
        Files.writeString(existingFile1, "I was here before monitoring");
        Files.writeString(existingFile2, "Me too");
        Path existingSub = repoRoot.resolve("sub");
        Files.createDirectories(existingSub);
        Path existingFile3 = existingSub.resolve("deep_existing.txt");
        Files.writeString(existingFile3, "Deep existing");

        // Place falcon.db and journal files inside the repo to test name-based exclusion
        // (edge case: user's repo happens to contain files with these names)
        Files.writeString(repoRoot.resolve("falcon.db"), "fake db in repo");
        Files.writeString(repoRoot.resolve("falcon.db-journal"), "fake journal");

        var folders = new com.falcon.services.FolderService();
        folders.addFolder(new Folder(userId, "college", repoRoot.toString(), env.now()));
        Folder folder = folders.getFoldersForUser(userId).getFirst();

        // ═════════════════════════════════════════════
        //  TEST A: Initial discovery does NOT create versions
        // ═════════════════════════════════════════════
        System.out.println("\n═══ TEST A: Initial discovery — no versions for existing files ═══");
        monitor.startMonitoring(folder);
        Thread.sleep(2000); // Give WatchService time to settle

        int versionCount = countBackups();
        check("A: No versions created on initial discovery", versionCount == 0,
              "Expected 0 backups, got " + versionCount);

        // ═════════════════════════════════════════════
        //  TEST B: CREATE a new file → exactly one version
        // ═════════════════════════════════════════════
        System.out.println("\n═══ TEST B: Create a new file ═══");
        Path newFile = repoRoot.resolve("Hi This is first.txt");
        Files.writeString(newFile, "Hello World");
        Thread.sleep(2000);

        int afterCreate = countBackups();
        check("B: Exactly one version after creating one file", afterCreate == 1,
              "Expected 1 backup, got " + afterCreate);

        // ═════════════════════════════════════════════
        //  TEST C: MODIFY that file → one new version (debounce)
        // ═════════════════════════════════════════════
        System.out.println("\n═══ TEST C: Modify the file ═══");
        int beforeModify = countBackups();
        Files.writeString(newFile, "Modified content");
        Thread.sleep(2000);

        int afterModify = countBackups();
        check("C: New version after modify", afterModify > beforeModify,
              "Expected more backups than " + beforeModify + ", got " + afterModify);

        // ═════════════════════════════════════════════
        //  TEST D: CREATE nested directory → no file version, but monitored
        // ═════════════════════════════════════════════
        System.out.println("\n═══ TEST D: Create nested directory ═══");
        int beforeDir = countBackups();
        Path nestedDir = repoRoot.resolve("NewFolder");
        Files.createDirectories(nestedDir);
        Thread.sleep(1500);

        int afterDir = countBackups();
        check("D: No version for directory creation", afterDir == beforeDir,
              "Expected " + beforeDir + " backups, got " + afterDir);

        // ═════════════════════════════════════════════
        //  TEST E: CREATE a file inside nested dir → one version
        // ═════════════════════════════════════════════
        System.out.println("\n═══ TEST E: Create file inside nested directory ═══");
        int beforeNested = countBackups();
        Path nestedFile = nestedDir.resolve("nested.txt");
        Files.writeString(nestedFile, "Inside nested");
        Thread.sleep(2000);

        int afterNested = countBackups();
        check("E: Version for file inside nested dir", afterNested > beforeNested,
              "Expected more than " + beforeNested + ", got " + afterNested);

        // ═════════════════════════════════════════════
        //  TEST F: MODIFY nested file → one new version
        // ═════════════════════════════════════════════
        System.out.println("\n═══ TEST F: Modify nested file ═══");
        int beforeNestedMod = countBackups();
        Files.writeString(nestedFile, "Modified nested");
        Thread.sleep(2000);

        int afterNestedMod = countBackups();
        check("F: Version for nested file modify", afterNestedMod > beforeNestedMod,
              "Expected more than " + beforeNestedMod + ", got " + afterNestedMod);

        // ═════════════════════════════════════════════
        //  TEST G: DELETE nested file → existing delete behavior
        // ═════════════════════════════════════════════
        System.out.println("\n═══ TEST G: Delete nested file ═══");
        int beforeDel = countBackups();
        Files.delete(nestedFile);
        Thread.sleep(1500);

        int afterDel = countBackups();
        check("G: Deletion recorded", afterDel > beforeDel,
              "Expected more than " + beforeDel + ", got " + afterDel);

        // ═════════════════════════════════════════════
        //  TEST I: falcon.db, falcon.db-journal are NEVER backed up
        // ═════════════════════════════════════════════
        System.out.println("\n═══ TEST I: Falcon internal files are never backed up ═══");
        // Modify the fake falcon.db files inside the repo
        Files.writeString(repoRoot.resolve("falcon.db"), "modified fake db");
        Files.writeString(repoRoot.resolve("falcon.db-journal"), "modified fake journal");
        Thread.sleep(2000);

        boolean hasFalconDb = hasBackupForFile("falcon.db");
        boolean hasFalconJournal = hasBackupForFile("falcon.db-journal");
        check("I-a: falcon.db never backed up", !hasFalconDb,
              "falcon.db was backed up!");
        check("I-b: falcon.db-journal never backed up", !hasFalconJournal,
              "falcon.db-journal was backed up!");

        // ═════════════════════════════════════════════
        //  TEST H: Restart simulation — no mass version creation
        // ═════════════════════════════════════════════
        System.out.println("\n═══ TEST H: Restart simulation — no mass version creation ═══");
        monitor.stopAll();
        Thread.sleep(500);

        int beforeRestart = countBackups();

        // Re-create monitor (simulates restart)
        FolderMonitorService monitor2 = new FolderMonitorService(backupService, 200L);
        monitor2.startMonitoring(folder);
        Thread.sleep(2000);

        int afterRestart = countBackups();
        check("H: No new versions on restart", afterRestart == beforeRestart,
              "Expected " + beforeRestart + " backups, got " + afterRestart);

        // ═════════════════════════════════════════════
        //  TEST I-continued: After restart, create new file to prove monitoring works
        // ═════════════════════════════════════════════
        System.out.println("\n═══ TEST I-c: After restart, new file still detected ═══");
        int beforePost = countBackups();
        Path postRestart = repoRoot.resolve("after_restart.txt");
        Files.writeString(postRestart, "Created after restart");
        Thread.sleep(2000);

        int afterPost = countBackups();
        check("I-c: New file after restart is versioned", afterPost > beforePost,
              "Expected more than " + beforePost + ", got " + afterPost);

        // ═════════════════════════════════════════════
        //  TEST J: RENAME detection
        // ═════════════════════════════════════════════
        System.out.println("\n═══ TEST J: Rename file ═══");
        Path oldName = repoRoot.resolve("old_name.txt");
        Files.writeString(oldName, "To be renamed");
        Thread.sleep(2000); // Wait for CREATE to process
        
        int beforeRename = countBackups();
        Path newName = repoRoot.resolve("new_name.txt");
        
        // Perform rename (simulate what Windows does or use Files.move)
        Files.move(oldName, newName);
        Thread.sleep(2000); // Wait for WatchService and 100ms correlation window
        
        int afterRename = countBackups();
        check("J-a: Rename triggers a backup", afterRename > beforeRename,
              "Expected more than " + beforeRename + ", got " + afterRename);
              
        boolean hasRenamedEvent = false;
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM backups WHERE event_type = 'RENAMED'")) {
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    hasRenamedEvent = rs.getInt(1) > 0;
                }
            }
        }
        check("J-b: Backup event_type is RENAMED", hasRenamedEvent,
              "Could not find a RENAMED backup event");

        // ═════════════════════════════════════════════
        //  Clean up
        // ═════════════════════════════════════════════
        monitor2.stopAll();
        backupService.shutdown();

        System.out.println("\n═══════════════════════════════════════");
        System.out.println("  PASSED: " + passed);
        System.out.println("  FAILED: " + failed);
        System.out.println("═══════════════════════════════════════");

    }

    private static void check(String label, boolean condition, String failMsg) {
        if (condition) {
            System.out.println("  ✓ PASS: " + label);
            passed++;
        } else {
            System.out.println("  ✗ FAIL: " + label + " — " + failMsg);
            failed++;
        }
    }

    private static int countBackups() throws Exception {
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM backups");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static boolean hasBackupForFile(String fileName) throws Exception {
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(
                 "SELECT COUNT(*) FROM backups WHERE file_name = ?")) {
            ps.setString(1, fileName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) > 0;
            }
        }
    }
}
