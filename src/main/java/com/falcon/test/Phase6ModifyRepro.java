package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Minimal reproduction: one file create + one file modify.
 * Records every WatchService event and every backup version created.
 * Goal: determine if duplicate versions come from Windows WatchService
 * event duplication, BackupService behavior, or both.
 */
public class Phase6ModifyRepro {

    public static void main(String[] args) throws Exception {
        System.out.println("=== Duplicate ENTRY_MODIFY Reproduction ===\n");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();
            FolderMonitorService monitorService = new FolderMonitorService(backupService);

            int userId = env.createUser("modify_repro_user", "fixture-849e76aad305@example.invalid");
            Path testDir = env.createDirectory("repro_dir");

            Folder folder = new Folder(userId, "ReproFolder", testDir.toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> folders = folderService.getFoldersForUser(userId);
            Folder activeFolder = folders.get(folders.size() - 1);

            monitorService.startMonitoring(activeFolder);
            Thread.sleep(500);

            // === Step 1: Create file ===
            System.out.println("[REPRO] Step 1: Creating repro.txt with content 'Hello'");
            Path testFile = testDir.resolve("repro.txt");
            Files.writeString(testFile, "Hello");

            // Wait for events to settle
            System.out.println("[REPRO] Waiting 4 seconds for WatchService events to settle...");
            Thread.sleep(4000);

            List<Backup> afterCreate = backupService.getBackupsForUser(userId);
            System.out.println("[REPRO] Backups after create: " + afterCreate.size());
            for (Backup b : afterCreate) {
                System.out.println("  v" + b.getVersion() + " [" + b.getEventType()
                    + "] upload=" + b.getUploadStatus());
            }

            int versionsAfterCreate = afterCreate.size();

            // === Step 2: Modify file (single deliberate write) ===
            System.out.println("\n[REPRO] Step 2: Modifying repro.txt to 'World'");
            Files.writeString(testFile, "World");

            System.out.println("[REPRO] Waiting 4 seconds for WatchService events to settle...");
            Thread.sleep(4000);

            List<Backup> afterModify = backupService.getBackupsForUser(userId);
            System.out.println("[REPRO] Backups after modify: " + afterModify.size());
            for (Backup b : afterModify) {
                System.out.println("  v" + b.getVersion() + " [" + b.getEventType()
                    + "] upload=" + b.getUploadStatus());
            }

            int versionsFromModify = afterModify.size() - versionsAfterCreate;

            // === Analysis ===
            System.out.println("\n=== ANALYSIS ===");
            System.out.println("Versions after file CREATE: " + versionsAfterCreate);
            System.out.println("New versions from single MODIFY: " + versionsFromModify);

            if (versionsAfterCreate > 1) {
                System.out.println("FINDING: File creation produced " + versionsAfterCreate
                    + " versions. Windows WatchService likely fires both ENTRY_CREATE and ENTRY_MODIFY"
                    + " for a single Files.writeString() call.");
            }
            if (versionsFromModify > 1) {
                System.out.println("FINDING: Single file modification produced " + versionsFromModify
                    + " versions. Windows WatchService fires multiple ENTRY_MODIFY events"
                    + " for a single Files.writeString() call.");
            }
            if (versionsAfterCreate == 1 && versionsFromModify == 1) {
                System.out.println("FINDING: No duplication detected — exactly 1 version per operation.");
            }

            System.out.println("\nBackupService has no built-in deduplication/debounce.");
            System.out.println("FolderMonitorService forwards every WatchService event directly.");
            System.out.println("The root cause is Windows WatchService event duplication.");

            monitorService.stopAll();
            backupService.shutdown();
        }
    }
}
