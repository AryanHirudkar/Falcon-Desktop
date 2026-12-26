package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.User;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.SessionManager;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseAuthService.AuthResult;
import com.falcon.services.SupabaseStorageService;
import com.falcon.services.UserService;
import com.falcon.services.net.GuardedTransport;
import com.falcon.services.net.SandboxGuardViolation;
import com.falcon.services.net.SandboxTargetPolicy;

import java.io.Console;
import java.net.URI;
import java.net.http.HttpRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Controlled live cloud-backup and restore verification runner against sandbox project zchiurrodjewnqmulbkb.
 *
 * Requirements:
 *  - Sandbox project zchiurrodjewnqmulbkb ONLY.
 *  - Production project djahxdpgwohitvnwsvyp is actively blocked pre-socket.
 *  - Zero secret, token, or password logging.
 *  - Interactive-only masked password input via Console.
 *  - Throwaway isolated SQLite database and session file via IsolatedTestEnv.
 *  - Validates authenticated Supabase UUID prefix on all remote paths.
 *  - Synchronous preservation before restore to avoid queue races.
 *  - Strict in-memory allowlist: tracks every created object by exact path for complete cleanup.
 */
public class LiveRestoreRunner {

    private static int passedCount = 0;
    private static int failedCount = 0;

    public static void pass(String step, String details) {
        passedCount++;
        System.out.println("  [PASS] " + step + " | " + sanitize(details));
    }

    public static void fail(String step, String details) {
        failedCount++;
        System.err.println("  [FAIL] " + step + " | " + sanitize(details));
    }

    public static String sanitize(String input) {
        if (input == null) return "null";
        String s = input.replaceAll("ey[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]+", "[REDACTED_JWT]");
        s = s.replaceAll("(?i)bearer\\s+[A-Za-z0-9._~+/-]+", "Bearer [REDACTED]");
        s = s.replaceAll("sb_publishable_[A-Za-z0-9_-]+", "[REDACTED_KEY]");
        s = s.replaceAll("(?i)(\"?password\"?\\s*[:=]\\s*\")[^\"]+(\")", "$1[REDACTED]$2");
        return s;
    }

    public static char[] sanitizePasswordChars(char[] raw) {
        if (raw == null) return null;
        int start = 0;
        while (start < raw.length && Character.isWhitespace(raw[start])) start++;
        int end = raw.length;
        while (end > start && Character.isWhitespace(raw[end - 1])) end--;
        if (start >= end) {
            Arrays.fill(raw, '\0');
            return new char[0];
        }
        if (start == 0 && end == raw.length) return raw;
        char[] sanitized = Arrays.copyOfRange(raw, start, end);
        Arrays.fill(raw, '\0');
        return sanitized;
    }

    public static char[] readInteractivePassword(Console console) {
        if (console != null) {
            char[] raw = console.readPassword("Enter sandbox test password: ");
            return sanitizePasswordChars(raw);
        }
        return null;
    }

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("FALCON LIVE CLOUD-BACKUP & RESTORE VERIFICATION RUNNER");
        System.out.println("Target: Sandbox project 'zchiurrodjewnqmulbkb' ONLY");
        System.out.println("================================================================================");

        IsolatedTestEnv testEnv = null;
        BackupService backupService = null;
        SupabaseStorageService storageService = null;
        String activeCloudUid = null;
        String nonce = String.valueOf(System.currentTimeMillis());
        final Set<String> allowlistExactCreatedPaths = Collections.synchronizedSet(new LinkedHashSet<>());
        char[] testPasswordChars = null;
        int exitCode = 0;

        try {
            // 1. Verify Environment Variables
            String sandboxUrl = System.getenv("SANDBOX_SUPABASE_URL");
            String anonKey = System.getenv("SANDBOX_ANON_KEY");
            if (sandboxUrl == null || sandboxUrl.isBlank() || anonKey == null || anonKey.isBlank()) {
                fail("Preflight", "SANDBOX_SUPABASE_URL or SANDBOX_ANON_KEY missing [CATEGORY: CONFIG_MISSING]");
                exitCode = 1;
                return;
            }

            if (!sandboxUrl.equalsIgnoreCase("https://pcvarwvjtiwxrjeupxgn.supabase.co")) {
                fail("Preflight", "SANDBOX_SUPABASE_URL does not match authorized sandbox [CATEGORY: INVALID_TARGET_HOST]");
                exitCode = 1;
                return;
            }

            String testEmail = System.getProperty("test.email", "fixture-418a6c398a4a@example.invalid").trim();
            String expectedUid = System.getProperty("test.uid", "4a23f74f-8191-4406-bfbf-06f915137075").trim();

            testPasswordChars = readInteractivePassword(System.console());
            if (testPasswordChars == null || testPasswordChars.length == 0) {
                fail("Preflight", "Interactive console unavailable or empty password [CATEGORY: SECURE_INPUT_UNAVAILABLE]");
                exitCode = 1;
                return;
            }

            System.out.println("Test Parameters:");
            System.out.println("  Sandbox Host:    " + SandboxTargetPolicy.REQUIRED_HOST);
            System.out.println("  Test Email:      " + testEmail);
            System.out.println("  Expected UID:    " + expectedUid);
            System.out.println("  Run Nonce:       " + nonce);
            System.out.println("  Password:        [SECURED / MASKED]");
            System.out.println();

            // STEP 1: Host Guard Negative Control (Pre-Socket Verification)
            System.out.println("--- STEP 1: Pre-Socket Production Guard Verification ---");
            GuardedTransport testGuard = new GuardedTransport();
            boolean prodBlocked = false;
            try {
                HttpRequest prodReq = HttpRequest.newBuilder()
                    .uri(URI.create("https://djahxdpgwohitvnwsvyp.supabase.co/storage/v1/bucket"))
                    .GET()
                    .build();
                testGuard.send(prodReq);
            } catch (SecurityException ex) {
                prodBlocked = true;
            } catch (Exception ex) {
                if (ex.getCause() instanceof SecurityException) {
                    prodBlocked = true;
                }
            }

            if (prodBlocked) {
                pass("Step 1", "Blocked prohibited production host pre-socket [CATEGORY: PRODUCTION_GUARD_ENFORCED]");
            } else {
                fail("Step 1", "Production host was NOT blocked pre-socket [CATEGORY: CRITICAL_GUARD_FAILURE]");
                exitCode = 1;
                return;
            }

            // STEP 2: Setup Isolated Environment
            System.out.println("\n--- STEP 2: Setting up Isolated Environment ---");
            testEnv = IsolatedTestEnv.create();
            Path tempSessionFile = testEnv.root().resolve("live-restore-session.properties");
            SessionManager.useSessionFile(tempSessionFile.toAbsolutePath().toString());

            UserService userSvc = new UserService();
            SupabaseAuthService authSvc = new SupabaseAuthService(sandboxUrl, anonKey, null, userSvc);
            storageService = new SupabaseStorageService(sandboxUrl, anonKey, "falcon-backups", new GuardedTransport());
            backupService = new BackupService(storageService, userSvc);

            pass("Step 2", "Isolated test environment initialized with dedicated temporary SQLite database");

            // STEP 3: Authenticate with Sandbox Account
            System.out.println("\n--- STEP 3: Sign in with Sandbox Account ---");
            int localUserId = testEnv.createUser("live_restore_user", testEmail);
            userSvc.updateSupabaseUserId(localUserId, expectedUid);

            AuthResult authRes = authSvc.signInWithPassword(testEmail, new String(testPasswordChars));
            Arrays.fill(testPasswordChars, '\0');

            if (!authRes.isSuccess() || authRes.getSession() == null) {
                fail("Step 3", "Sign in failed: " + authRes.getErrorMessage() + " [CATEGORY: SIGN_IN_FAILED]");
                exitCode = 1;
                return;
            }

            activeCloudUid = authRes.getSession().getUser().getId();
            if (!expectedUid.equalsIgnoreCase(activeCloudUid)) {
                fail("Step 3", "Cloud UID mismatch: expected " + expectedUid + " but got " + activeCloudUid + " [CATEGORY: UID_MISMATCH]");
                exitCode = 1;
                return;
            }

            SessionManager.createSession(localUserId, activeCloudUid,
                authRes.getSession().getAccessToken(), authRes.getSession().getRefreshToken());
            pass("Step 3", "Signed in successfully; session established with UID: " + activeCloudUid);

            // STEP 4: Create Test Folder and Initial File
            System.out.println("\n--- STEP 4: Create Monitored Test Folder and File ---");
            Path testDir = testEnv.createDirectory("LiveRestoreFolder");
            FolderService folderSvc = new FolderService();
            Folder folderInput = new Folder(localUserId, "LiveRestoreFolder", testDir.toAbsolutePath().normalize().toString(), testEnv.now());
            folderSvc.addFolder(folderInput);

            List<Folder> userFolders = folderSvc.getFoldersForUser(localUserId);
            if (userFolders.isEmpty()) {
                fail("Step 4A", "Database folder record not found after addFolder [CATEGORY: FOLDER_CREATION_FAILED]");
                exitCode = 1;
                return;
            }
            Folder folder = userFolders.get(0);
            if (folder.getId() <= 0) {
                fail("Step 4A", "Folder ID was not properly generated by database: " + folder.getId() + " [CATEGORY: INVALID_FOLDER_ID]");
                exitCode = 1;
                return;
            }
            pass("Step 4A", "Created monitored folder record with database-generated id=" + folder.getId());

            String testFileName = "test_live_backup_" + nonce + ".txt";
            Path targetFile = testDir.resolve(testFileName);
            String v1Content = "V1: Live Cloud Restore Test Payload [" + nonce + "]";
            Files.writeString(targetFile, v1Content);

            // STEP 5: Create Cloud Backup v1 & Verify Supabase UUID Remote Path
            System.out.println("\n--- STEP 5: Create Cloud Backup v1 ---");
            String v1ExpectedRemotePath = storageService.buildRemotePath(activeCloudUid, folder.getId(), testFileName, 1);
            allowlistExactCreatedPaths.add(v1ExpectedRemotePath);

            java.util.concurrent.Future<Boolean> v1Future = backupService.createBackup(folder, targetFile, "CREATED");
            if (v1Future != null) {
                try {
                    Boolean res = v1Future.get(30, java.util.concurrent.TimeUnit.SECONDS);
                    if (res == null || !res) {
                        fail("Step 5A", "BackupService.createBackup future returned false [CATEGORY: UPLOAD_FAILED]");
                        exitCode = 1;
                        return;
                    }
                } catch (Exception ex) {
                    fail("Step 5A", "Exception awaiting version 1 upload future: " + ex.getMessage() + " [CATEGORY: UPLOAD_FUTURE_ERROR]");
                    exitCode = 1;
                    return;
                }
            }

            // Wait up to 30s for background upload to complete in SQLite
            long timeout = System.currentTimeMillis() + 30000;
            Backup v1Backup = null;
            while (System.currentTimeMillis() < timeout) {
                List<Backup> backups = backupService.getBackupsForUser(localUserId);
                if (!backups.isEmpty() && "UPLOADED".equals(backups.get(0).getUploadStatus())) {
                    v1Backup = backups.get(0);
                    break;
                }
                Thread.sleep(500);
            }

            if (v1Backup == null || !"UPLOADED".equals(v1Backup.getUploadStatus())) {
                fail("Step 5", "Backup upload timed out or failed to reach UPLOADED status [CATEGORY: UPLOAD_TIMEOUT]");
                exitCode = 1;
                return;
            }

            String v1RemotePath = v1Backup.getRemotePath();
            pass("Step 5A", "Cloud backup v1 uploaded and recorded in SQLite");

            if (v1RemotePath.startsWith(activeCloudUid + "/")) {
                pass("Step 5B", "Remote path strictly starts with authenticated Supabase UUID (" + activeCloudUid + ")");
            } else {
                fail("Step 5B", "Remote path does NOT start with Supabase UUID: " + v1RemotePath + " [CATEGORY: INVALID_REMOTE_PATH]");
                exitCode = 1;
                return;
            }

            if (v1RemotePath.startsWith(localUserId + "/")) {
                fail("Step 5C", "Remote path starts with local integer user ID! [CATEGORY: SECURITY_VIOLATION]");
                exitCode = 1;
                return;
            } else {
                pass("Step 5C", "Remote path verified NOT starting with local integer ID");
            }

            // Requirement 5: Await uploads and confirm the expected object exists before testing restore.
            String accessToken = authRes.getSession().getAccessToken();
            SupabaseStorageService.ObjectExistence v1CloudCheck = storageService.checkObjectExistence(v1ExpectedRemotePath, accessToken);
            if (v1CloudCheck == SupabaseStorageService.ObjectExistence.EXISTS) {
                pass("Step 5D", "Confirmed version 1 object exists in sandbox storage before restore: " + v1ExpectedRemotePath);
            } else {
                fail("Step 5D", "Version 1 cloud existence check failed before restore: " + v1CloudCheck + " [CATEGORY: OBJECT_NOT_FOUND]");
                exitCode = 1;
                return;
            }

            // STEP 6: Restore v1 and Verify Content & Synchronous Preservation
            System.out.println("\n--- STEP 6: Restore v1 from Cloud Storage ---");
            String v2PreservationExpectedPath = storageService.buildRemotePath(activeCloudUid, folder.getId(), testFileName, 2);
            allowlistExactCreatedPaths.add(v2PreservationExpectedPath);

            Files.writeString(targetFile, "DIRTY_LOCAL_CONTENT_TO_BE_OVERWRITTEN");

            boolean restoreV1Ok = backupService.restoreBackup(v1Backup);
            if (!restoreV1Ok) {
                fail("Step 6", "restoreBackup(v1) returned false: " + backupService.getLastRestoreFailureReason()
                    + " [CATEGORY: RESTORE_FAILED]");
                exitCode = 1;
                return;
            }

            String restoredContent = Files.readString(targetFile);
            if (v1Content.equals(restoredContent)) {
                pass("Step 6A", "File content perfectly restored from cloud backup v1");
            } else {
                fail("Step 6A", "Restored content mismatch: got '" + restoredContent + "' [CATEGORY: CONTENT_MISMATCH]");
                exitCode = 1;
                return;
            }

            // Verify preservation checkpoint was synchronously uploaded and recorded in SQLite
            List<Backup> allBackups = backupService.getBackupsForUser(localUserId);
            Backup preservation = allBackups.stream()
                .filter(b -> "RESTORE_BACKUP".equals(b.getEventType()) && b.getVersion() == 2)
                .findFirst()
                .orElse(null);

            if (preservation != null) {
                pass("Step 6B", "Pre-restore preservation backup recorded (version " + preservation.getVersion() + ")");
                if ("UPLOADED".equals(preservation.getUploadStatus()) && preservation.getRemotePath() != null) {
                    if (preservation.getRemotePath().startsWith(activeCloudUid + "/")) {
                        pass("Step 6C", "Preservation upload synchronously completed under UUID path: " + preservation.getRemotePath());
                    } else {
                        fail("Step 6C", "Preservation remote path does NOT start with Supabase UUID: " + preservation.getRemotePath());
                        exitCode = 1;
                        return;
                    }
                } else {
                    fail("Step 6C", "Preservation upload status is not UPLOADED: " + preservation.getUploadStatus());
                    exitCode = 1;
                    return;
                }
            } else {
                fail("Step 6B", "Preservation backup not found [CATEGORY: PRESERVATION_MISSING]");
                exitCode = 1;
                return;
            }

            // Confirm preservation version 2 exists in cloud storage
            SupabaseStorageService.ObjectExistence v2CloudCheck = storageService.checkObjectExistence(v2PreservationExpectedPath, accessToken);
            if (v2CloudCheck == SupabaseStorageService.ObjectExistence.EXISTS) {
                pass("Step 6D", "Confirmed preservation version 2 exists in sandbox storage: " + v2PreservationExpectedPath);
            } else {
                fail("Step 6D", "Preservation version 2 cloud existence check failed: " + v2CloudCheck + " [CATEGORY: OBJECT_NOT_FOUND]");
                exitCode = 1;
                return;
            }

            // STEP 7: Create Version 3 (Modified Content) & Restore Older Version
            System.out.println("\n--- STEP 7: Create Version 3 & Restore Older Version ---");
            String v3ExpectedRemotePath = storageService.buildRemotePath(activeCloudUid, folder.getId(), testFileName, 3);
            allowlistExactCreatedPaths.add(v3ExpectedRemotePath);

            String v2Content = "V2: Second modified live content [" + nonce + "]";
            Files.writeString(targetFile, v2Content);
            java.util.concurrent.Future<Boolean> v3Future = backupService.createBackup(folder, targetFile, "MODIFIED");
            if (v3Future != null) {
                try {
                    Boolean res = v3Future.get(30, java.util.concurrent.TimeUnit.SECONDS);
                    if (res == null || !res) {
                        fail("Step 7A", "v3 upload future returned false [CATEGORY: V3_FUTURE_FAILED]");
                        exitCode = 1;
                        return;
                    }
                } catch (Exception ex) {
                    fail("Step 7A", "Exception awaiting version 3 upload future: " + ex.getMessage() + " [CATEGORY: V3_FUTURE_ERROR]");
                    exitCode = 1;
                    return;
                }
            }

            timeout = System.currentTimeMillis() + 30000;
            Backup v3Backup = null;
            while (System.currentTimeMillis() < timeout) {
                List<Backup> current = backupService.getBackupsForUser(localUserId);
                v3Backup = current.stream()
                    .filter(b -> b.getVersion() == 3 && "UPLOADED".equals(b.getUploadStatus()))
                    .findFirst()
                    .orElse(null);
                if (v3Backup != null) break;
                Thread.sleep(500);
            }

            if (v3Backup != null) {
                pass("Step 7A", "Version 3 (modified content) recorded as UPLOADED in SQLite: " + v3Backup.getRemotePath());
            } else {
                fail("Step 7A", "Version 3 upload timed out [CATEGORY: V3_TIMEOUT]");
                exitCode = 1;
                return;
            }

            if (v3Backup.getRemotePath().startsWith(activeCloudUid + "/")) {
                pass("Step 7B", "Version 3 remote path strictly starts with Supabase UUID (" + activeCloudUid + ")");
            } else {
                fail("Step 7B", "Version 3 remote path does NOT start with Supabase UUID: " + v3Backup.getRemotePath());
                exitCode = 1;
                return;
            }

            // Requirement 5: Confirm version 3 exists in cloud storage before restoring older version over it
            SupabaseStorageService.ObjectExistence v3CloudCheck = storageService.checkObjectExistence(v3ExpectedRemotePath, accessToken);
            if (v3CloudCheck == SupabaseStorageService.ObjectExistence.EXISTS) {
                pass("Step 7C", "Confirmed version 3 object exists in sandbox storage before restore: " + v3ExpectedRemotePath);
            } else {
                fail("Step 7C", "Version 3 cloud existence check failed before restore: " + v3CloudCheck + " [CATEGORY: OBJECT_NOT_FOUND]");
                exitCode = 1;
                return;
            }

            // Step 7D: Restore version 1 again over newer content (creates preservation version 4)
            String v4PreservationExpectedPath = storageService.buildRemotePath(activeCloudUid, folder.getId(), testFileName, 4);
            allowlistExactCreatedPaths.add(v4PreservationExpectedPath);

            boolean restoreOlderOk = backupService.restoreBackup(v1Backup);
            if (restoreOlderOk && v1Content.equals(Files.readString(targetFile))) {
                pass("Step 7D", "Older version 1 restored cleanly over newer version 3");
            } else {
                fail("Step 7D", "Restore of older version failed [CATEGORY: OLDER_RESTORE_FAILED]");
                exitCode = 1;
                return;
            }

            // Verify preservation version 4 was recorded and uploaded
            List<Backup> currentBackups = backupService.getBackupsForUser(localUserId);
            Backup v4Preservation = currentBackups.stream()
                .filter(b -> "RESTORE_BACKUP".equals(b.getEventType()) && b.getVersion() == 4)
                .findFirst()
                .orElse(null);

            if (v4Preservation != null && "UPLOADED".equals(v4Preservation.getUploadStatus())) {
                pass("Step 7E", "Preservation version 4 recorded and uploaded: " + v4Preservation.getRemotePath());
                if (v4Preservation.getRemotePath().startsWith(activeCloudUid + "/")) {
                    pass("Step 7F", "Preservation version 4 strictly starts with Supabase UUID");
                } else {
                    fail("Step 7F", "Preservation version 4 does not start with Supabase UUID: " + v4Preservation.getRemotePath());
                    exitCode = 1;
                    return;
                }
            } else {
                fail("Step 7E", "Preservation version 4 missing or not UPLOADED [CATEGORY: V4_PRESERVATION_MISSING]");
                exitCode = 1;
                return;
            }

            // Confirm preservation version 4 exists in cloud storage
            SupabaseStorageService.ObjectExistence v4CloudCheck = storageService.checkObjectExistence(v4PreservationExpectedPath, accessToken);
            if (v4CloudCheck == SupabaseStorageService.ObjectExistence.EXISTS) {
                pass("Step 7G", "Confirmed preservation version 4 exists in sandbox storage: " + v4PreservationExpectedPath);
            } else {
                fail("Step 7G", "Preservation version 4 cloud existence check failed: " + v4CloudCheck + " [CATEGORY: OBJECT_NOT_FOUND]");
                exitCode = 1;
                return;
            }

            // STEP 8: Simulate Cloud Download Failure (No Silent Fallback Verification)
            System.out.println("\n--- STEP 8: Simulate Cloud Download Failure (No Silent Fallback) ---");
            Path staleLocalCopy = testEnv.root().resolve("stale_local_v1.txt");
            Files.writeString(staleLocalCopy, "STALE_LOCAL_DATA_NEVER_RESTORE");

            Backup failingBackup = new Backup(
                localUserId, folder.getId(), testFileName,
                targetFile.toAbsolutePath().normalize().toString(),
                staleLocalCopy.toString(),
                activeCloudUid + "/" + folder.getId() + "/non_existent_file_" + nonce + ".txt/version_99",
                "MODIFIED", 99, "UPLOADED", "2026-10-22 12:00:00"
            );

            boolean downloadFailHandled = backupService.restoreBackup(failingBackup);
            if (!downloadFailHandled) {
                pass("Step 8A", "restoreBackup returned false on missing cloud object");
            } else {
                fail("Step 8A", "restoreBackup returned true despite cloud download failure! [CATEGORY: UNEXPECTED_SUCCESS]");
                exitCode = 1;
            }

            if (backupService.getLastRestoreFailureStage() == BackupService.RestoreFailureStage.CLOUD_DOWNLOAD_FAILED) {
                pass("Step 8B", "Failure stage accurately recorded as CLOUD_DOWNLOAD_FAILED");
            } else {
                fail("Step 8B", "Expected CLOUD_DOWNLOAD_FAILED stage, got: " + backupService.getLastRestoreFailureStage());
            }

            String currentContent = Files.readString(targetFile);
            if (v1Content.equals(currentContent)) {
                pass("Step 8C", "Original live file remained strictly UNCHANGED (no silent fallback to stale copy)");
            } else {
                fail("Step 8C", "Original file was overwritten by stale copy! [CATEGORY: SILENT_FALLBACK_VIOLATION]");
                exitCode = 1;
            }

            // STEP 9: Missing Source Diagnostic Verification
            System.out.println("\n--- STEP 9: Missing Source Diagnostic Verification ---");
            Backup nullSourceBackup = new Backup(
                localUserId, folder.getId(), testFileName,
                targetFile.toAbsolutePath().normalize().toString(),
                null, null, "MODIFIED", 100, "FAILED", "2026-10-22 12:00:00"
            );

            boolean nullRestoreRes = backupService.restoreBackup(nullSourceBackup);
            if (!nullRestoreRes && backupService.getLastRestoreFailureStage() == BackupService.RestoreFailureStage.NO_SOURCE_AVAILABLE) {
                pass("Step 9", "Missing source correctly identified: stage=" + backupService.getLastRestoreFailureStage()
                    + ", reason=" + backupService.getLastRestoreFailureReason());
            } else {
                fail("Step 9", "Missing source failed to record NO_SOURCE_AVAILABLE stage [CATEGORY: DIAGNOSTIC_MISMATCH]");
            }

        } catch (Exception ex) {
            fail("Exception", "Unexpected error: " + ex.getClass().getName() + " - " + ex.getMessage());
            ex.printStackTrace();
            exitCode = 1;
        } finally {
            // STEP 10: Guaranteed Allowlist-Only Cleanup
            System.out.println("\n--- STEP 10: Cleaning Up Test Artifacts ---");
            if (backupService != null) {
                backupService.shutdown();
            }

            String accessToken = SessionManager.getAccessToken();
            if (storageService != null && accessToken != null && !accessToken.isBlank() && activeCloudUid != null) {
                final java.util.regex.Pattern STRICT_TARGET_PATTERN = java.util.regex.Pattern.compile(
                    "^" + java.util.regex.Pattern.quote(activeCloudUid) + "/\\d+/test_live_backup_" + java.util.regex.Pattern.quote(nonce) + "\\.txt/version_\\d+$"
                );

                int confirmedAbsentCount = 0;
                int inconclusiveCount = 0;
                int stillPresentCount = 0;

                for (String path : allowlistExactCreatedPaths) {
                    if (path == null || path.isBlank()) continue;
                    // Strict allowlist security guard: must match exact nonce and version leaf under authenticated UID
                    if (!STRICT_TARGET_PATTERN.matcher(path).matches()) {
                        System.err.println("  [CLEANUP GUARD] Refusing to delete non-allowlisted path: " + path);
                        continue;
                    }
                    try {
                        SupabaseStorageService.ObjectExistence existence = storageService.checkObjectExistence(path, accessToken);
                        if (existence == SupabaseStorageService.ObjectExistence.ABSENT) {
                            System.out.println("  [CLEANUP] Object confirmed absent (HTTP 404): " + path);
                            confirmedAbsentCount++;
                        } else if (existence == SupabaseStorageService.ObjectExistence.EXISTS) {
                            boolean deleted = storageService.deleteFile(path, accessToken);
                            SupabaseStorageService.ObjectExistence postDelete = storageService.checkObjectExistence(path, accessToken);
                            if (postDelete == SupabaseStorageService.ObjectExistence.ABSENT) {
                                System.out.println("  [CLEANUP] Successfully deleted and confirmed absent (HTTP 404): " + path);
                                confirmedAbsentCount++;
                            } else if (postDelete == SupabaseStorageService.ObjectExistence.EXISTS) {
                                System.err.println("  [CLEANUP WARNING] Object delete called (returned " + deleted + ") but object is still present: " + path);
                                stillPresentCount++;
                            } else {
                                System.err.println("  [CLEANUP INCONCLUSIVE] Post-deletion verification inconclusive for: " + path);
                                inconclusiveCount++;
                            }
                        } else {
                            System.err.println("  [CLEANUP INCONCLUSIVE] Pre-deletion existence check inconclusive for: " + path);
                            inconclusiveCount++;
                        }
                    } catch (Exception ex) {
                        System.err.println("  Warning: could not process remote test object " + path + ": " + ex.getMessage());
                        inconclusiveCount++;
                    }
                }
                if (inconclusiveCount == 0 && stillPresentCount == 0 && confirmedAbsentCount == allowlistExactCreatedPaths.size()) {
                    pass("Step 10", "All " + confirmedAbsentCount + " test objects confirmed absent in sandbox storage.");
                } else {
                    fail("Step 10", "Cleanup unverified: Absent=" + confirmedAbsentCount + ", Inconclusive=" + inconclusiveCount + ", Still Present=" + stillPresentCount);
                    exitCode = 1;
                }
            } else if (!allowlistExactCreatedPaths.isEmpty()) {
                System.out.println("  [CLEANUP NOTE] Remote deletion skipped. Allowlisted objects for manual cleanup:");
                for (String path : allowlistExactCreatedPaths) {
                    System.out.println("    - " + path);
                }
            }

            SessionManager.clearSession();
            SessionManager.resetToDefaultSessionFile();

            if (testEnv != null) {
                try {
                    testEnv.close();
                    System.out.println("  Isolated test environment and SQLite database closed.");
                } catch (Exception ignored) {}
            }

            if (testPasswordChars != null) {
                Arrays.fill(testPasswordChars, '\0');
            }

            System.out.println("================================================================================");
            System.out.println("LiveRestoreRunner Summary: Passed=" + passedCount + ", Failed=" + failedCount);
            System.out.println("================================================================================");
        }

        System.exit(exitCode);
    }
}
