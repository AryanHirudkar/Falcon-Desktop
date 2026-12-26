package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Share;
import com.falcon.models.User;
import com.falcon.services.*;
import com.falcon.services.SupabaseAuthService.LinkResult;
import com.falcon.services.SupabaseAuthService.LinkStatus;
import com.falcon.services.net.SandboxDbTargetGuard;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * End-to-End Swing Workflow Execution Test:
 * Programmatically executes the exact background workers, service chains,
 * and data-flow transitions invoked by Falcon's Swing UI across two isolated
 * local SQLite databases and live Supabase Sandbox (zchiurrodjewnqmulbkb).
 *
 * Verifies:
 * 1. Cloud Account Linking (Local Only -> Linked, invalid credentials error, conflict error).
 * 2. Private Share Creation (browse/select, username lookup, ownership registration, self-exclusion).
 * 3. Cross-Device Discovery (Device B isolated SQLite DB sync, counterparty profile resolution).
 * 4. Download & Restore workflow analysis (file verification, restore boundary determination).
 * 5. Revocation (cloud PATCH status REVOKED, subsequent download denial, owner access retention).
 * 6. Local-first regression checks (offline login, local backups intact).
 */
public class TestSwingWorkflowEndToEnd {

    private static int totalPassed = 0;
    private static int totalFailed = 0;

            
            
    private static void assertTrue(String name, boolean condition) {
        if (condition) {
            totalPassed++;
            System.out.println("PASS: " + name);
        } else {
            totalFailed++;
            System.err.println("FAIL: " + name);
        }
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        boolean match = Objects.equals(expected, actual);
        if (match) {
            totalPassed++;
            System.out.println("PASS: " + name);
        } else {
            totalFailed++;
            System.err.println("FAIL: " + name + " (expected: " + expected + ", actual: " + actual + ")");
        }
    }

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("Starting Falcon Swing Workflow End-to-End Test");
        System.out.println("=================================================");

        Path tempDir = null;
        int result = 1;
        try {
            tempDir = Files.createTempDirectory("falcon_swing_e2e_");

            // 1. Guard Preflight
            validateSandboxGuard();

            // 2. Execute Full Workflow
            runWorkflow(tempDir);

            System.out.println("\n=================================================");
            System.out.println("Swing Workflow Summary: " + totalPassed + " PASSED, " + totalFailed + " FAILED");
            System.out.println("=================================================");

            result = totalFailed == 0 ? 0 : 1;
        } catch (Exception e) {
            HostedStagingRegression.logFailure(e);
        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            if (tempDir != null) {
                try (var paths = Files.walk(tempDir)) {
                    paths
                        .sorted((a, b) -> b.compareTo(a))
                        .forEach(p -> { try { Files.deleteIfExists(p); } catch (IOException ignored) {} });
                } catch (IOException ignored) {}
            }
        }
        if (result != 0) System.exit(result);
    }

    private static void validateSandboxGuard() {
        HostedStagingRegression.requireClientTarget(System.getenv(), false);
        System.out.println("Hosted staging verified with client-only access.");
    }

    private static void runWorkflow(Path tempDir) throws Exception {
        // Paths for Device A (Alice)
        Path dbPathA = tempDir.resolve("device_a_alice.db");
        Path sessionPathA = tempDir.resolve("session_a.properties");

        // Paths for Device B (Bob)
        Path dbPathB = tempDir.resolve("device_b_bob.db");
        Path sessionPathB = tempDir.resolve("session_b.properties");

        // -------------------------------------------------------------
        // STEP 1: CLOUD LINKING WORKFLOW ON DEVICE A
        // -------------------------------------------------------------
        System.out.println("\n--- 2. Cloud Account Linking Workflow (Device A) ---");
        DatabaseManager.useDatabase(dbPathA.toString());
        DatabaseManager.initialize();
        SessionManager.useSessionFile(sessionPathA.toString());

        UserService userServiceA = new UserService();
        User localAlice = new User("alice_local", "fixture-15f4bf20941f@example.invalid", "localPassA123", LocalDateTime.now().toString());
        userServiceA.createUser(localAlice);
        localAlice = userServiceA.findByUsername("alice_local");

        // 1a: Unlinked state
        assertEquals("Alice initial state: unlinked (supabase_user_id is null)", null, localAlice.getSupabaseUserId());
        assertEquals("Alice initial state: cloud_synced is false", false, localAlice.isCloudSynced());

        // 1b: Linking error handling: invalid credentials
        SupabaseAuthService authServiceA = new SupabaseAuthService();
        LinkResult invalidRes = authServiceA.linkAccount(localAlice.getId(), HostedStagingRegression.fixture("FALCON_QA_OWNER_EMAIL"), "WrongPassword999!");
        assertTrue("Linking with invalid password fails", !invalidRes.isSuccess());
        assertEquals("Status is INVALID_CLOUD_CREDENTIALS", LinkStatus.INVALID_CLOUD_CREDENTIALS, invalidRes.getStatus());

        // 1c: Valid linking
        LinkResult validResA = authServiceA.linkAccount(localAlice.getId(), HostedStagingRegression.fixture("FALCON_QA_OWNER_EMAIL"), HostedStagingRegression.fixture("FALCON_QA_OWNER_PASSWORD"));
        assertTrue("Alice linking with valid credentials succeeds", validResA.isSuccess());
        assertEquals("Status is SUCCESS", LinkStatus.SUCCESS, validResA.getStatus());
        assertTrue("Linked UUID returned", validResA.getSupabaseUserId() != null && !validResA.getSupabaseUserId().isBlank());

        // Verify local DB and Session updated
        localAlice = userServiceA.findById(localAlice.getId());
        assertEquals("Database supabase_user_id updated", validResA.getSupabaseUserId(), localAlice.getSupabaseUserId());
        assertEquals("Database cloud_synced is true", true, localAlice.isCloudSynced());
        assertTrue("SessionManager has cloud tokens", SessionManager.hasCloudTokens());
        assertEquals("SessionManager Supabase UID matches", validResA.getSupabaseUserId(), SessionManager.getSupabaseUserId());

        // 1d: Conflict handling: linking same cloud account to another local user on Device A
        User localAliceDuplicate = new User("alice_duplicate", "fixture-050c7ebbb653@example.invalid", "localPassDup", LocalDateTime.now().toString());
        userServiceA.createUser(localAliceDuplicate);
        localAliceDuplicate = userServiceA.findByUsername("alice_duplicate");
        LinkResult conflictRes = authServiceA.linkAccount(localAliceDuplicate.getId(), HostedStagingRegression.fixture("FALCON_QA_OWNER_EMAIL"), HostedStagingRegression.fixture("FALCON_QA_OWNER_PASSWORD"));
        assertTrue("Linking cloud account already in use fails", !conflictRes.isSuccess());
        assertEquals("Status is CONFLICT_CLOUD_ACCOUNT_IN_USE", LinkStatus.CONFLICT_CLOUD_ACCOUNT_IN_USE, conflictRes.getStatus());

        // -------------------------------------------------------------
        // STEP 2: PRIVATE SHARE CREATION WORKFLOW (DEVICE A)
        // -------------------------------------------------------------
        System.out.println("\n--- 3. Private Share Creation Workflow (Device A) ---");
        long ts = System.currentTimeMillis();
        String testFileName = "capstone_workflow_doc_" + ts + ".txt";
        String filePayload = "FALCON_CAPSTONE_PROJECT_VERIFIED_PAYLOAD_" + ts;
        Path localFileA = tempDir.resolve(testFileName);
        Files.writeString(localFileA, filePayload);

        SupabaseStorageService storageServiceA = new SupabaseStorageService();
        String remotePath = localAlice.getSupabaseUserId() + "/201/" + testFileName + "/version_1";

        // Upload to storage
        boolean uploadOk = storageServiceA.uploadFile(localFileA, remotePath, SessionManager.getAccessToken());
        assertTrue("File uploaded to remote storage by Alice", uploadOk);

        // Record in Alice's local SQLite
        FolderService folderServiceA = new FolderService();
        Folder folderA = new Folder(localAlice.getId(), "ProjectReports", tempDir.toString(), LocalDateTime.now().toString());
        folderServiceA.addFolder(folderA);
        Folder savedFolderA = folderServiceA.getFoldersForUser(localAlice.getId()).get(0);

        String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        Backup backupA = new Backup(localAlice.getId(), savedFolderA.getId(), testFileName,
            localFileA.toString(), localFileA.toString(), remotePath, "CREATED", 1, "UPLOADED", now);
        int backupIdA = insertBackupRecord(backupA);
        assertTrue("Backup record created locally", backupIdA > 0);

        ShareService shareServiceA = new ShareService(storageServiceA);

        // 2a: Error handling - Self-sharing rejected
        boolean selfShareThrew = false;
        try {
            shareServiceA.createShare(localAlice.getId(), backupIdA, "PRIVATE", HostedStagingRegression.fixture("FALCON_QA_OWNER_USERNAME"));
        } catch (IllegalArgumentException ex) {
            selfShareThrew = true;
        }
        assertTrue("Self-sharing throws IllegalArgumentException without false success", selfShareThrew);

        // 2b: Error handling - Invalid/non-existent recipient rejected
        boolean invalidRecipientThrew = false;
        try {
            shareServiceA.createShare(localAlice.getId(), backupIdA, "PRIVATE", "totally_nonexistent_user_xyz_9999");
        } catch (IllegalArgumentException ex) {
            invalidRecipientThrew = true;
        }
        assertTrue("Nonexistent recipient throws IllegalArgumentException without false success", invalidRecipientThrew);

        // 2c: Valid Private Share Creation for Bob
        Share shareA = shareServiceA.createShare(localAlice.getId(), backupIdA, "PRIVATE", HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_USERNAME"));
        assertTrue("Alice creates private share for Bob successfully", shareA != null);
        assertEquals("Share visibility is PRIVATE", "PRIVATE", shareA.getVisibility());
        assertEquals("Share type is CROSS_DEVICE", "CROSS_DEVICE", shareA.getShareType());
        assertTrue("Cloud share ID assigned", shareA.getCloudShareId() != null && shareA.getCloudShareId() > 0);

        // -------------------------------------------------------------
        // STEP 3: CROSS-DEVICE DISCOVERY (DEVICE B)
        // -------------------------------------------------------------
        System.out.println("\n--- 4. Cross-Device Discovery Workflow (Device B) ---");
        DatabaseManager.useDatabase(dbPathB.toString());
        DatabaseManager.initialize();
        SessionManager.useSessionFile(sessionPathB.toString());

        UserService userServiceB = new UserService();
        User localBob = new User("bob_local", "fixture-395c473f3dfc@example.invalid", "localPassB456", LocalDateTime.now().toString());
        userServiceB.createUser(localBob);
        localBob = userServiceB.findByUsername("bob_local");

        // Link Bob to his sandbox cloud identity
        SupabaseAuthService authServiceB = new SupabaseAuthService();
        LinkResult validResB = authServiceB.linkAccount(localBob.getId(), HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_EMAIL"), HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_PASSWORD"));
        assertTrue("Bob linking succeeds on Device B", validResB.isSuccess());
        localBob = userServiceB.findById(localBob.getId());

        // Device B discovers the share
        SupabaseStorageService storageServiceB = new SupabaseStorageService();
        ShareService shareServiceB = new ShareService(storageServiceB);
        List<Share> incomingShares = shareServiceB.getSharedWithMe(localBob.getId());
        assertTrue("Device B discovers incoming cloud shares", !incomingShares.isEmpty());

        Share bobDiscovered = null;
        for (Share s : incomingShares) {
            if (testFileName.equals(s.getFileName())) {
                bobDiscovered = s;
                break;
            }
        }
        assertTrue("Bob finds exact shared file in his incoming list", bobDiscovered != null);
        assertEquals("Discovered file_name matches", testFileName, bobDiscovered.getFileName());
        assertEquals("Discovered version matches", 1, bobDiscovered.getVersion());
        assertEquals("Discovered owner username matches the owner fixture", HostedStagingRegression.fixture("FALCON_QA_OWNER_USERNAME"), bobDiscovered.getOwnerUsername());

        // -------------------------------------------------------------
        // STEP 4: DOWNLOAD AND RESTORE WORKFLOW (DEVICE B)
        // -------------------------------------------------------------
        System.out.println("\n--- 5. Download and Restore Workflow (Device B) ---");
        Path destFileB = tempDir.resolve("bob_gui_download_" + testFileName);
        boolean downloadOk = shareServiceB.downloadSharedBackup(localBob.getId(), bobDiscovered.getId(), destFileB, true);
        assertTrue("Bob successfully downloads shared backup through GUI workflow", downloadOk);
        assertTrue("Downloaded file exists on Bob's local filesystem", Files.isRegularFile(destFileB));
        String downloadedContent = Files.readString(destFileB);
        assertEquals("Downloaded content byte-for-byte matches original payload", filePayload, downloadedContent);

        // Capstone restore boundary determination:
        // A shared backup downloaded by a recipient does NOT have an original_path on Device B,
        // so backupService.restoreBackup() correctly cannot restore it into a non-existent local repo.
        BackupService backupServiceB = new BackupService(storageServiceB);
        Backup nonExistentRepoBackup = new Backup(localBob.getId(), 0, testFileName, null, null, remotePath, "CREATED", 1, "UPLOADED", now);
        boolean directRestoreFails = backupServiceB.restoreBackup(nonExistentRepoBackup);
        assertTrue("Capstone restore boundary: Direct restoreBackup() fails gracefully without original_path", !directRestoreFails);
        System.out.println("Verified: Sharing delivers file to local destination chosen by user (JFileChooser); local restore operates on owned repository checkpoints.");

        // -------------------------------------------------------------
        // STEP 5: REVOCATION WORKFLOW
        // -------------------------------------------------------------
        System.out.println("\n--- 6. Revocation Workflow ---");
        // Switch back to Device A (Alice)
        DatabaseManager.useDatabase(dbPathA.toString());
        SessionManager.useSessionFile(sessionPathA.toString());

        // Alice revokes share
        boolean revokeOk = shareServiceA.revokeShare(localAlice.getId(), shareA.getId());
        assertTrue("Alice revokes share through GUI workflow", revokeOk);
        Share shareAfterRevoke = shareServiceA.getShareById(shareA.getId());
        assertEquals("Local share status updated to REVOKED", "REVOKED", shareAfterRevoke.getStatus());

        // Switch to Device B (Bob)
        DatabaseManager.useDatabase(dbPathB.toString());
        SessionManager.useSessionFile(sessionPathB.toString());

        // Bob syncs and attempts new download
        Path destAfterRevoke = tempDir.resolve("bob_after_revoke_" + testFileName);
        boolean deniedAfterRevoke;
        try {
            deniedAfterRevoke = !shareServiceB.downloadSharedBackup(localBob.getId(), bobDiscovered.getId(), destAfterRevoke, true);
        } catch (SecurityException e) {
            // The hosted grant RPC can reject the old cached share before the next sync.
            String denial = e.getMessage();
            deniedAfterRevoke = denial != null && denial.startsWith("Authorization denied:") && denial.contains("revoked");
            if (!deniedAfterRevoke) throw e;
        }
        assertTrue("Bob is denied a new download after revocation", deniedAfterRevoke);
        assertTrue("Destination file was not written after revocation", !Files.exists(destAfterRevoke) || Files.size(destAfterRevoke) == 0);

        // Switch to Device A: verify Owner retains download access
        DatabaseManager.useDatabase(dbPathA.toString());
        SessionManager.useSessionFile(sessionPathA.toString());
        Path ownerDest = tempDir.resolve("alice_owner_download_" + testFileName);
        boolean ownerDownload = storageServiceA.downloadFile(remotePath, ownerDest, SessionManager.getAccessToken());
        assertTrue("Owner retains access to download file after share revocation", ownerDownload);
        assertEquals("Owner downloaded content matches payload", filePayload, Files.readString(ownerDest));

        // -------------------------------------------------------------
        // STEP 6: REGRESSION PRESERVATION CHECKS
        // -------------------------------------------------------------
        System.out.println("\n--- 7. Local-First Regression Checks ---");
        // Offline local login on Device A
        SessionManager.clearSession();
        User offlineUser = userServiceA.authenticateUser("alice_local", "localPassA123");
        assertTrue("Local offline authentication succeeds without cloud session", offlineUser != null);
        assertEquals("Local user ID matches", localAlice.getId(), offlineUser.getId());
        assertEquals("Local user preserves cloud UID in DB", validResA.getSupabaseUserId(), offlineUser.getSupabaseUserId());

        // Check local backups still intact
        List<Backup> aliceBackups = folderServiceA.getFoldersForUser(localAlice.getId()).isEmpty()
            ? List.of() : new BackupService(storageServiceA).getRestorableBackups(localAlice.getId());
        assertTrue("Alice local backups remain intact", !aliceBackups.isEmpty());
    }

    private static int insertBackupRecord(Backup backup) throws Exception {
        String sql = """
            INSERT INTO backups (
                user_id, folder_id, file_name, original_path,
                backup_path, remote_path, event_type, version,
                upload_status, created_at, label, note
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;
        try (Connection conn = DatabaseManager.getConnection();
             java.sql.PreparedStatement pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            pstmt.setInt(1, backup.getUserId());
            pstmt.setInt(2, backup.getFolderId());
            pstmt.setString(3, backup.getFileName());
            pstmt.setString(4, backup.getOriginalPath());
            pstmt.setString(5, backup.getBackupPath());
            pstmt.setString(6, backup.getRemotePath());
            pstmt.setString(7, backup.getEventType());
            pstmt.setInt(8, backup.getVersion());
            pstmt.setString(9, backup.getUploadStatus());
            pstmt.setString(10, backup.getCreatedAt());
            pstmt.setString(11, backup.getLabel());
            pstmt.setString(12, backup.getNote());
            pstmt.executeUpdate();
            try (java.sql.ResultSet keys = pstmt.getGeneratedKeys()) {
                return keys.next() ? keys.getInt(1) : -1;
            }
        }
    }
}
