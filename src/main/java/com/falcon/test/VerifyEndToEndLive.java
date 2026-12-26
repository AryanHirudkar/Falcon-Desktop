package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.SupabaseStorageService;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;

public class VerifyEndToEndLive {

    public static void main(String[] args) {
        System.out.println("=== FALCON LIVE CLOUD BACKUP & RESTORE VERIFICATION ===");
        int exitCode = 0;
        Path tempDir = null;

        try {
            tempDir = Files.createTempDirectory("falcon_live_verify_");
            SupabaseStorageService storage = new SupabaseStorageService();

            if (!storage.isConfigured()) {
                System.err.println("FAIL: SupabaseStorageService is not configured!");
                System.exit(1);
            }

            int userId = 108; // Active demo user
            int folderId = 8885; // Active demo folder
            long timestamp = System.currentTimeMillis();
            String fileName = "live_verify_" + timestamp + ".txt";
            int version = 1;

            // 1. Prepare disposable file with known content
            Path localOriginal = tempDir.resolve(fileName);
            String originalContent = "Falcon Capstone Cloud Verification Payload [Timestamp: " + timestamp + "]";
            Files.writeString(localOriginal, originalContent);
            System.out.println("1. Prepared local file: " + localOriginal);

            // 2. Build remote path
            String remotePath = storage.buildRemotePath(userId, folderId, fileName, version);
            System.out.println("2. Remote path: " + remotePath);

            // 3. Upload to Supabase Storage
            System.out.println("3. Uploading to Supabase Storage...");
            boolean uploadOk = storage.uploadFile(localOriginal, remotePath);
            if (!uploadOk) {
                System.err.println("FAIL: Upload failed!");
                System.exit(1);
            }
            System.out.println("   PASS: Upload succeeded (HTTP 200)");

            // 4. Download from Supabase Storage
            Path localDownloaded = tempDir.resolve("downloaded_" + fileName);
            System.out.println("4. Downloading from Supabase Storage...");
            boolean downloadOk = storage.downloadFile(remotePath, localDownloaded);
            if (!downloadOk) {
                System.err.println("FAIL: Download failed!");
                System.exit(1);
            }
            System.out.println("   PASS: Download succeeded");

            // 5. Compare downloaded contents
            String downloadedContent = Files.readString(localDownloaded);
            if (!originalContent.equals(downloadedContent)) {
                System.err.println("FAIL: Downloaded content does not match original!");
                System.err.println("   Expected: " + originalContent);
                System.err.println("   Actual:   " + downloadedContent);
                System.exit(1);
            }
            System.out.println("   PASS: Content comparison matched perfectly (100% byte integrity)");

            // 6. Test full restore via BackupService
            System.out.println("5. Testing Restore via BackupService...");
            BackupService backupService = new BackupService(storage);

            // Corrupt or remove the local original file to prove restore restores it
            Files.writeString(localOriginal, "CORRUPTED DATA BEFORE RESTORE");
            System.out.println("   Altered original file to corrupted content");

            String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            Backup backupRecord = new Backup(userId, folderId, fileName,
                localOriginal.toAbsolutePath().normalize().toString(),
                null, // no local backup path - must restore from cloud!
                remotePath,
                "CREATED", version, "UPLOADED", now);

            boolean restoreOk = backupService.restoreBackup(backupRecord);
            if (!restoreOk) {
                System.err.println("FAIL: BackupService.restoreBackup returned false!");
                System.exit(1);
            }
            System.out.println("   PASS: restoreBackup reported success");

            // 7. Verify restored file on disk
            String restoredContent = Files.readString(localOriginal);
            if (!originalContent.equals(restoredContent)) {
                System.err.println("FAIL: Restored file content does not match original payload!");
                System.err.println("   Expected: " + originalContent);
                System.err.println("   Actual:   " + restoredContent);
                System.exit(1);
            }
            System.out.println("   PASS: Restored file content verified on disk!");

            System.out.println("\n=== ALL LIVE VERIFICATION CHECKS PASSED SUCCESSFULLY ===");

        } catch (Exception e) {
            System.err.println("\nVERIFICATION FAILED WITH EXCEPTION:");
            e.printStackTrace();
            exitCode = 1;
        } finally {
            if (tempDir != null) {
                try {
                    for (File f : tempDir.toFile().listFiles()) {
                        f.delete();
                    }
                    Files.deleteIfExists(tempDir);
                } catch (Exception ignore) {}
            }
        }

        System.exit(exitCode);
    }
}
