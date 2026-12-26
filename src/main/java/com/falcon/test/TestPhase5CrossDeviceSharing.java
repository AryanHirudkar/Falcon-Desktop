package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Share;
import com.falcon.models.User;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.SessionManager;
import com.falcon.services.ShareService;
import com.falcon.services.ShareService.RecipientIdentity;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseAuthService.AuthResult;
import com.falcon.services.SupabaseAuthService.AuthSession;
import com.falcon.services.SupabaseStorageService;
import com.falcon.services.UserService;
import com.falcon.services.net.SandboxDbTargetGuard;
import com.falcon.services.net.SandboxGuardViolation;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

/**
 * Phase 5 Automated Verification Test Suite:
 * End-to-end integration and security authorization verification of Falcon's
 * cross-device backup sharing architecture on authorized sandbox (zchiurrodjewnqmulbkb).
 *
 * Verifies:
 * 1. Two distinct accounts authenticate against Supabase Sandbox GoTrue Auth.
 * 2. Account A discovers Account B via find_recipient_identity() RPC (username & email), with self-exclusion.
 * 3. Account A uploads backup, registers backup ownership, and creates a private share for Account B.
 * 4. Account B discovers the share across isolated devices/databases with counterparty profile resolution.
 * 5. Account B downloads the file via Supabase Storage authorized by Migration 007 RLS.
 * 6. Account C (unauthorized third party) is denied download access.
 * 7. Account A revokes the share.
 * 8. Account B is denied download access after revocation.
 * 9. Account A (owner) retains access and downloads after revocation.
 * 10. Expired shares deny recipient download while preserving owner access.
 */
public class TestPhase5CrossDeviceSharing {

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
        System.out.println("Starting Falcon Phase 5 Cross-Device Verification");
        System.out.println("=================================================");

        Path tempDir = null;
        int result = 1;
        try {
            tempDir = Files.createTempDirectory("falcon_phase5_");

            // Guard: Strict Sandbox Target Validation
            validateEnvironmentGuard();

            // Run Phase 5 Test Stages
            testPart1_Authentication();
            testPart2_RecipientDiscoveryRpc();
            testPart3_Part4_Part5_Part6_Part7_Part8_Part9_EndToEndSharingFlow(tempDir);
            testPart10_ShareExpirationEnforcement(tempDir);

            System.out.println("\n=================================================");
            System.out.println("Phase 5 Verification Summary: " + totalPassed + " PASSED, " + totalFailed + " FAILED");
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

    private static void validateEnvironmentGuard() {
        HostedStagingRegression.requireClientTarget(System.getenv(), true);
        System.out.println("Hosted staging verified with client-only access.");
    }

    private static AuthSession sessionA;
    private static AuthSession sessionB;
    private static AuthSession sessionC;

    /**
     * Test 1: Verify two distinct accounts (plus a third control account) authenticate against the sandbox.
     */
    private static void testPart1_Authentication() {
        System.out.println("\n--- Part 1: Authentication of Distinct Accounts ---");
        SupabaseAuthService authService = new SupabaseAuthService();
        assertTrue("AuthService configured", authService.isConfigured());
        assertEquals("Auth target ref is sandbox", SandboxDbTargetGuard.SANDBOX_PROJECT_REF, authService.getProjectRef());

        // Account A
        AuthResult resA = authService.signInWithPassword(HostedStagingRegression.fixture("FALCON_QA_OWNER_EMAIL"), HostedStagingRegression.fixture("FALCON_QA_OWNER_PASSWORD"));
        assertTrue("Account A (Alice) authenticated successfully", resA.isSuccess());
        sessionA = resA.getSession();
        assertTrue("Account A session has access token", sessionA.getAccessToken() != null && !sessionA.getAccessToken().isBlank());
        assertTrue("Account A session has UUID", sessionA.getUser() != null && sessionA.getUser().getId() != null);

        // Account B
        AuthResult resB = authService.signInWithPassword(HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_EMAIL"), HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_PASSWORD"));
        assertTrue("Account B (Bob) authenticated successfully", resB.isSuccess());
        sessionB = resB.getSession();
        assertTrue("Account B session has access token", sessionB.getAccessToken() != null && !sessionB.getAccessToken().isBlank());
        assertTrue("Account B session has UUID", sessionB.getUser() != null && sessionB.getUser().getId() != null);

        // Account C
        AuthResult resC = authService.signInWithPassword(HostedStagingRegression.fixture("FALCON_QA_OUTSIDER_EMAIL"), HostedStagingRegression.fixture("FALCON_QA_OUTSIDER_PASSWORD"));
        assertTrue("Account C (Charlie) authenticated successfully", resC.isSuccess());
        sessionC = resC.getSession();

        // Invariant: All three identities are mutually distinct
        assertTrue("Account A and B have distinct UUIDs", !sessionA.getUser().getId().equalsIgnoreCase(sessionB.getUser().getId()));
        assertTrue("Account B and C have distinct UUIDs", !sessionB.getUser().getId().equalsIgnoreCase(sessionC.getUser().getId()));
        assertTrue("Account A and C have distinct UUIDs", !sessionA.getUser().getId().equalsIgnoreCase(sessionC.getUser().getId()));
    }

    /**
     * Test 2: Verify Account A can discover Account B via find_recipient_identity() RPC, with self-exclusion.
     */
    private static void testPart2_RecipientDiscoveryRpc() {
        System.out.println("\n--- Part 2: Recipient Discovery via RPC ---");
        ShareService shareService = new ShareService(new SupabaseStorageService());

        // 2a: Lookup Bob by exact username
        RecipientIdentity recipByUsername = shareService.findRecipientIdentity(HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_USERNAME"), sessionA.getAccessToken());
        assertTrue("Lookup by username returned identity", recipByUsername != null);
        if (recipByUsername != null) {
            assertEquals("Recipient UUID matches Bob's UUID", sessionB.getUser().getId(), recipByUsername.getRecipientId());
            assertEquals("Recipient username matches Bob's username", HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_USERNAME"), recipByUsername.getRecipientUsername());
        }

        // 2b: Lookup Bob by email
        RecipientIdentity recipByEmail = shareService.findRecipientIdentity(HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_EMAIL"), sessionA.getAccessToken());
        assertTrue("Lookup by email returned identity", recipByEmail != null);
        if (recipByEmail != null) {
            assertEquals("Recipient UUID matches Bob's UUID", sessionB.getUser().getId(), recipByEmail.getRecipientId());
        }

        // 2c: Self-lookup exclusion (Alice looks up herself by username)
        RecipientIdentity selfByUsername = shareService.findRecipientIdentity(HostedStagingRegression.fixture("FALCON_QA_OWNER_USERNAME"), sessionA.getAccessToken());
        assertTrue("Self-lookup by username excluded (returns null)", selfByUsername == null);

        // 2d: Self-lookup exclusion (Alice looks up herself by email)
        RecipientIdentity selfByEmail = shareService.findRecipientIdentity(HostedStagingRegression.fixture("FALCON_QA_OWNER_EMAIL"), sessionA.getAccessToken());
        assertTrue("Self-lookup by email excluded (returns null)", selfByEmail == null);

        // 2e: Nonexistent user lookup
        RecipientIdentity nonexistent = shareService.findRecipientIdentity("nonexistent_user_999999", sessionA.getAccessToken());
        assertTrue("Nonexistent user returns null", nonexistent == null);
    }

    private static int insertBackup(Backup backup) throws Exception {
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
            try (ResultSet keys = pstmt.getGeneratedKeys()) {
                return keys.next() ? keys.getInt(1) : -1;
            }
        }
    }

    /**
     * Tests 3 through 9:
     * Full cross-device lifecycle:
     * 3. Alice uploads file and creates private share for Bob.
     * 4. Bob (on Device B isolated SQLite DB) discovers the share.
     * 5. Bob downloads the file and validates contents.
     * 6. Charlie (Account C) is denied download access.
     * 7. Alice revokes the share.
     * 8. Bob is denied download access after revocation.
     * 9. Alice (owner) retains access and downloads after revocation.
     */
    private static void testPart3_Part4_Part5_Part6_Part7_Part8_Part9_EndToEndSharingFlow(Path tempDir) throws Exception {
        System.out.println("\n--- Parts 3-9: End-to-End Cross-Device Sharing Lifecycle ---");

        // Paths for Device A (Alice)
        Path dbPathA = tempDir.resolve("device_a_alice.db");
        Path sessionPathA = tempDir.resolve("session_a.properties");

        // Paths for Device B (Bob)
        Path dbPathB = tempDir.resolve("device_b_bob.db");
        Path sessionPathB = tempDir.resolve("session_b.properties");

        long ts = System.currentTimeMillis();
        String testFileName = "cross_device_test_" + ts + ".txt";
        String secretPayload = "TOP_SECRET_CROSS_DEVICE_DATA_PAYLOAD_" + ts + "_VERIFIED";

        Path localTestFileA = tempDir.resolve(testFileName);
        Files.writeString(localTestFileA, secretPayload);

        // Setup Device A (Alice)
        DatabaseManager.useDatabase(dbPathA.toString());
        DatabaseManager.initialize();
        SessionManager.useSessionFile(sessionPathA.toString());

        UserService userServiceA = new UserService();
        User localAlice = new User(HostedStagingRegression.fixture("FALCON_QA_OWNER_USERNAME"), HostedStagingRegression.fixture("FALCON_QA_OWNER_EMAIL"), "localpass123", LocalDateTime.now().toString());
        userServiceA.createUser(localAlice);
        localAlice = userServiceA.findByUsername(HostedStagingRegression.fixture("FALCON_QA_OWNER_USERNAME"));
        userServiceA.updateSupabaseUserId(localAlice.getId(), sessionA.getUser().getId());
        userServiceA.updateCloudSynced(localAlice.getId(), true);
        SessionManager.createSession(localAlice.getId(), sessionA.getUser().getId(), sessionA.getAccessToken(), sessionA.getRefreshToken());

        SupabaseStorageService storageService = new SupabaseStorageService();
        String remotePath = sessionA.getUser().getId() + "/101/" + testFileName + "/version_1";

        // Step 3a: Upload file to Supabase Storage with Alice's access token
        System.out.println("Uploading test file to remote storage: " + remotePath);
        boolean uploadOk = storageService.uploadFile(localTestFileA, remotePath, sessionA.getAccessToken());
        assertTrue("Part 3a: Alice uploaded file to Supabase Storage", uploadOk);

        // Record in Alice's local SQLite backups
        FolderService folderServiceA = new FolderService();
        Folder folderA = new Folder(localAlice.getId(), "SharedDocs", tempDir.toString(), LocalDateTime.now().toString());
        folderServiceA.addFolder(folderA);
        Folder savedFolderA = folderServiceA.getFoldersForUser(localAlice.getId()).get(0);

        String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        Backup backupA = new Backup(localAlice.getId(), savedFolderA.getId(), testFileName,
            localTestFileA.toString(), localTestFileA.toString(), remotePath, "CREATED", 1, "UPLOADED", now);
        int backupIdA = insertBackup(backupA);
        assertTrue("Part 3b: Alice backup record saved locally", backupIdA > 0);

        // Step 3c: Alice creates private share for Bob
        ShareService shareServiceA = new ShareService(storageService);
        Share shareA = shareServiceA.createShare(localAlice.getId(), backupIdA, "PRIVATE", HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_USERNAME"));
        assertTrue("Part 3c: Alice created private share for Bob", shareA != null);
        if (shareA != null) {
            assertEquals("Share visibility is PRIVATE", "PRIVATE", shareA.getVisibility());
            assertEquals("Share type is CROSS_DEVICE", "CROSS_DEVICE", shareA.getShareType());
            assertEquals("Recipient UUID is Bob's UUID", sessionB.getUser().getId(), shareA.getRecipientSupabaseId());
            assertTrue("Cloud share ID is assigned", shareA.getCloudShareId() != null && shareA.getCloudShareId() > 0);
        }

        // -------------------------------------------------------------
        // SWITCH TO DEVICE B (BOB) - Completely isolated local SQLite DB
        // -------------------------------------------------------------
        System.out.println("\n--- Switching to Device B (Bob's Environment) ---");
        DatabaseManager.useDatabase(dbPathB.toString());
        DatabaseManager.initialize();
        SessionManager.useSessionFile(sessionPathB.toString());

        UserService userServiceB = new UserService();
        User localBob = new User(HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_USERNAME"), HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_EMAIL"), "localpass456", LocalDateTime.now().toString());
        userServiceB.createUser(localBob);
        localBob = userServiceB.findByUsername(HostedStagingRegression.fixture("FALCON_QA_RECIPIENT_USERNAME"));
        userServiceB.updateSupabaseUserId(localBob.getId(), sessionB.getUser().getId());
        userServiceB.updateCloudSynced(localBob.getId(), true);
        SessionManager.createSession(localBob.getId(), sessionB.getUser().getId(), sessionB.getAccessToken(), sessionB.getRefreshToken());

        // Step 4: Bob discovers the share via cloud synchronization
        ShareService shareServiceB = new ShareService(storageService);
        List<Share> incomingShares = shareServiceB.getSharedWithMe(localBob.getId());
        assertTrue("Part 4a: Bob discovered incoming cloud share", !incomingShares.isEmpty());

        Share discoveredShare = null;
        for (Share s : incomingShares) {
            if (testFileName.equals(s.getFileName())) {
                discoveredShare = s;
                break;
            }
        }
        assertTrue("Part 4b: Bob found the exact shared file in his incoming list", discoveredShare != null);
        if (discoveredShare != null) {
            assertEquals("Discovered share fileName matches", testFileName, discoveredShare.getFileName());
            assertEquals("Discovered share version matches", 1, discoveredShare.getVersion());
            assertEquals("Discovered share owner username matches the owner fixture", HostedStagingRegression.fixture("FALCON_QA_OWNER_USERNAME"), discoveredShare.getOwnerUsername());
            assertEquals("Discovered share remote path matches", remotePath, discoveredShare.getBackupRemotePath());
        }

        // Step 5: Bob downloads the file
        Path destFileB = tempDir.resolve("bob_downloaded_" + testFileName);
        boolean bobDownloadOk = shareServiceB.downloadSharedBackup(localBob.getId(), discoveredShare.getId(), destFileB);
        assertTrue("Part 5a: Bob successfully downloaded the shared backup", bobDownloadOk);
        assertTrue("Part 5b: Downloaded file exists on Bob's filesystem", Files.isRegularFile(destFileB));
        String bobDownloadedContent = Files.readString(destFileB);
        assertEquals("Part 5c: Downloaded content byte-for-byte matches secret payload", secretPayload, bobDownloadedContent);

        // Step 6: Unauthorized third account (Charlie) attempts download
        System.out.println("\n--- Testing Unauthorized Account C (Charlie) Access Denial ---");
        Path destFileC = tempDir.resolve("charlie_unauthorized_" + testFileName);
        boolean charlieDownloadOk = storageService.downloadFile(remotePath, destFileC, sessionC.getAccessToken());
        assertTrue("Part 6: Unauthorized user Charlie is DENIED download (Migration 007 RLS)", !charlieDownloadOk);
        assertTrue("Part 6b: Charlie local destination was not written", !Files.exists(destFileC) || Files.size(destFileC) == 0);

        // -------------------------------------------------------------
        // SWITCH BACK TO DEVICE A (ALICE) - Revoke the share
        // -------------------------------------------------------------
        System.out.println("\n--- Switching back to Device A (Alice) for Revocation ---");
        DatabaseManager.useDatabase(dbPathA.toString());
        SessionManager.useSessionFile(sessionPathA.toString());

        // Step 7: Alice revokes the share
        boolean revokeOk = shareServiceA.revokeShare(localAlice.getId(), shareA.getId());
        assertTrue("Part 7a: Alice successfully revoked the share", revokeOk);
        Share revokedShareLocal = shareServiceA.getShareById(shareA.getId());
        assertEquals("Part 7b: Local share status is REVOKED", "REVOKED", revokedShareLocal.getStatus());

        // -------------------------------------------------------------
        // SWITCH TO DEVICE B (BOB) - Verify download is now blocked
        // -------------------------------------------------------------
        System.out.println("\n--- Switching to Device B (Bob) to verify Revocation Enforcement ---");
        DatabaseManager.useDatabase(dbPathB.toString());
        SessionManager.useSessionFile(sessionPathB.toString());

        Path destFileBAfterRevoke = tempDir.resolve("bob_after_revoke_" + testFileName);
        boolean downloadAfterRevoke = storageService.downloadFile(remotePath, destFileBAfterRevoke, sessionB.getAccessToken());
        assertTrue("Part 8: Bob is DENIED download after share revocation", !downloadAfterRevoke);
        assertTrue("Part 8b: Bob destination file not written after revocation", !Files.exists(destFileBAfterRevoke) || Files.size(destFileBAfterRevoke) == 0);

        // Step 9: Verify Alice (owner) retains access and can still download
        System.out.println("\n--- Verifying Owner (Alice) Access Retention ---");
        Path destFileAOwner = tempDir.resolve("alice_owner_download_" + testFileName);
        boolean ownerDownloadOk = storageService.downloadFile(remotePath, destFileAOwner, sessionA.getAccessToken());
        assertTrue("Part 9a: Owner Alice retains download access after share revocation", ownerDownloadOk);
        String ownerDownloadedContent = Files.readString(destFileAOwner);
        assertEquals("Part 9b: Owner download matches original payload", secretPayload, ownerDownloadedContent);
    }

    /**
     * Test 10: Verify expired shares deny recipient download while preserving owner access.
     */
    private static void testPart10_ShareExpirationEnforcement(Path tempDir) throws Exception {
        System.out.println("\n--- Part 10: Share Expiration Enforcement ---");

        long ts = System.currentTimeMillis();
        String testFileName = "expired_test_" + ts + ".txt";
        String payload = "EXPIRED_TEST_PAYLOAD_" + ts;
        Path localFile = tempDir.resolve(testFileName);
        Files.writeString(localFile, payload);

        SupabaseStorageService storageService = new SupabaseStorageService();
        String remotePath = sessionA.getUser().getId() + "/101/" + testFileName + "/version_1";

        // Upload and register ownership
        boolean uploadOk = storageService.uploadFile(localFile, remotePath, sessionA.getAccessToken());
        assertTrue("Part 10a: File uploaded to storage", uploadOk);

        ShareService shareService = new ShareService(storageService);
        shareService.registerBackupOwnership(remotePath, sessionA.getAccessToken());

        // Post a share with expires_at in the past (2 hours ago in true UTC)
        String pastTimestamp = java.time.Instant.now().minus(Duration.ofHours(2)).toString();
        String url = storageService.getSupabaseUrl() + "/rest/v1/shares";
        String postBody = String.format(
            "{\"owner_supabase_id\":\"%s\",\"recipient_supabase_id\":\"%s\",\"backup_remote_path\":\"%s\",\"file_name\":\"%s\",\"version\":1,\"visibility\":\"PRIVATE\",\"permissions\":\"READ,DOWNLOAD\",\"status\":\"ACTIVE\",\"expires_at\":\"%s\"}",
            sessionA.getUser().getId(),
            sessionB.getUser().getId(),
            remotePath,
            testFileName,
            pastTimestamp
        );

        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(15))
            .header("apikey", storageService.getSupabaseKey())
            .header("Authorization", "Bearer " + sessionA.getAccessToken())
            .header("Content-Type", "application/json")
            .header("Prefer", "return=representation")
            .POST(HttpRequest.BodyPublishers.ofString(postBody))
            .build();

        HttpResponse<String> res = new com.falcon.services.net.GuardedTransport().send(req, HttpResponse.BodyHandlers.ofString());
        assertTrue("Part 10b: Share with past expiry created on Supabase", res.statusCode() >= 200 && res.statusCode() < 300);

        // Bob attempts to download the expired share
        Path destBobExpired = tempDir.resolve("bob_expired_" + testFileName);
        boolean bobDownloadExpired = storageService.downloadFile(remotePath, destBobExpired, sessionB.getAccessToken());
        assertTrue("Part 10c: Bob is DENIED download of expired share (Migration 007 RLS)", !bobDownloadExpired);
        assertTrue("Part 10d: Expired destination file not written", !Files.exists(destBobExpired) || Files.size(destBobExpired) == 0);

        // Alice (owner) downloads her file
        Path destAliceOwner = tempDir.resolve("alice_expired_owner_" + testFileName);
        boolean aliceDownloadOwner = storageService.downloadFile(remotePath, destAliceOwner, sessionA.getAccessToken());
        assertTrue("Part 10e: Owner Alice retains download access despite expired share", aliceDownloadOwner);
        assertEquals("Part 10f: Owner downloaded payload matches", payload, Files.readString(destAliceOwner));
    }
}
