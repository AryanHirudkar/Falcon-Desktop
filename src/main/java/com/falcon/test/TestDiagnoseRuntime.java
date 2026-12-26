package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Share;
import com.falcon.models.User;
import com.falcon.services.*;
import com.falcon.services.net.SandboxConfig;
import com.falcon.services.net.SandboxDbTargetGuard;
import com.falcon.services.net.SandboxTargetPolicy;
import com.falcon.services.net.SupabaseEndpointConfig;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * Diagnostic test harness for Falcon's runtime private sharing and account linking.
 * Strictly adheres to sandbox-only rules (zchiurrodjewnqmulbkb).
 */
public class TestDiagnoseRuntime {

    private static final String TEST_EMAIL_ALICE = "fixture-6b13e11112a1@example.invalid";
    private static final String TEST_PASS_ALICE = "REDACTED_FIXTURE_PASSWORD";
    private static final String TEST_USERNAME_ALICE = "alice_suite_b";

    private static final String TEST_EMAIL_BOB = "fixture-aba9ef020708@example.invalid";
    private static final String TEST_PASS_BOB = "REDACTED_FIXTURE_PASSWORD";
    private static final String TEST_USERNAME_BOB = "bob_suite_b";

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("Starting Falcon Private Sharing Diagnostic");
        System.out.println("=================================================");

        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory("falcon_diag_");

            // 1. Verify runtime environment configuration
            System.out.println("\n--- 1. Runtime Configuration Verification ---");
            Map<String, String> env = System.getenv();
            System.out.println("SANDBOX_SUPABASE_URL set: " + (env.get("SANDBOX_SUPABASE_URL") != null));
            System.out.println("SANDBOX_ANON_KEY set: " + (env.get("SANDBOX_ANON_KEY") != null));
            System.out.println("SANDBOX_SUPABASE_KEY set: " + (env.get("SANDBOX_SUPABASE_KEY") != null));

            SupabaseEndpointConfig config = SupabaseEndpointConfig.resolve();
            System.out.println("SupabaseEndpointConfig.resolve() result: " + config.toString());
            System.out.println("Is configured: " + config.isConfigured());
            System.out.println("Project ref: " + config.getProjectRef());

            if (!SandboxDbTargetGuard.SANDBOX_PROJECT_REF.equals(config.getProjectRef())) {
                System.err.println("DIAGNOSTIC FAILURE: Active project ref is NOT sandbox: " + config.getProjectRef());
                System.exit(1);
            }

            // 2. Test AccountPanel and AuthService Linking Flow
            System.out.println("\n--- 2. Account-Linking Flow Diagnosis ---");
            Path dbA = tempDir.resolve("diag_alice.db");
            Path sessA = tempDir.resolve("diag_session_alice.properties");
            DatabaseManager.useDatabase(dbA.toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessA.toString());

            UserService userService = new UserService();
            User userAlice = new User("local_alice", "fixture-eda10ac3fa86@example.invalid", "LocalPass123", LocalDateTime.now().toString());
            userService.createUser(userAlice);
            userAlice = userService.findByUsername("local_alice");

            System.out.println("Local user created: id=" + userAlice.getId() + ", username=" + userAlice.getUsername());
            System.out.println("Pre-linking: supabase_user_id=" + userAlice.getSupabaseUserId() + ", cloud_synced=" + userAlice.isCloudSynced());

            SupabaseAuthService authService = new SupabaseAuthService();
            System.out.println("SupabaseAuthService created. IsConfigured: " + authService.isConfigured() + ", target ref: " + authService.getProjectRef());

            SupabaseAuthService.LinkResult linkResult = authService.linkAccount(userAlice.getId(), TEST_EMAIL_ALICE, TEST_PASS_ALICE);
            System.out.println("LinkResult status: " + linkResult.getStatus() + ", isSuccess=" + linkResult.isSuccess() + ", message=" + linkResult.getMessage());
            System.out.println("LinkResult Supabase UID: " + (linkResult.getSupabaseUserId() != null ? "PRESENT" : "NULL"));

            userAlice = userService.findById(userAlice.getId());
            System.out.println("Post-linking DB user: supabase_user_id=" + userAlice.getSupabaseUserId() + ", cloud_synced=" + userAlice.isCloudSynced());
            System.out.println("SessionManager hasCloudTokens: " + SessionManager.hasCloudTokens());
            System.out.println("SessionManager accessToken present: " + (SessionManager.getAccessToken() != null && !SessionManager.getAccessToken().isBlank()));

            // 3. Test Sharing Creation Flow Diagnosis
            System.out.println("\n--- 3. Private Sharing Creation Flow Diagnosis ---");
            SupabaseStorageService storageService = new SupabaseStorageService();
            System.out.println("SupabaseStorageService isConfigured: " + storageService.isConfigured() + ", url=" + storageService.getSupabaseUrl());

            ShareService shareService = new ShareService(storageService);

            // Test Case 3A: What if file backup is NOT in UPLOADED status?
            System.out.println("\n--- Test Case 3A: Backup status not UPLOADED ---");
            FolderService folderService = new FolderService();
            folderService.addFolder(new Folder(userAlice.getId(), "TestRepo", tempDir.toString(), LocalDateTime.now().toString()));
            Folder folder = folderService.getFoldersForUser(userAlice.getId()).get(0);

            Path localDoc = tempDir.resolve("doc_local.txt");
            Files.writeString(localDoc, "DIAGNOSTIC_CONTENT_123");

            String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            Backup localOnlyBackup = new Backup(userAlice.getId(), folder.getId(), "doc_local.txt",
                localDoc.toString(), localDoc.toString(), null, "CREATED", 1, "PENDING", now);
            int localBackupId = insertBackupRecord(localOnlyBackup);

            System.out.println("Created local-only backup (status=PENDING, remote_path=null), id=" + localBackupId);
            Share resultLocalOnly = shareService.createShare(userAlice.getId(), localBackupId, "PRIVATE", TEST_USERNAME_BOB);
            System.out.println("shareService.createShare on PENDING backup returned: " + resultLocalOnly);
            if (resultLocalOnly == null) {
                System.out.println("CONFIRMED: createShare returned NULL without throwing an exception on non-UPLOADED backup!");
            }

            // Test Case 3B: What happens if SessionManager has NO access token?
            System.out.println("\n--- Test Case 3B: Session has NO access token (e.g. fresh local login without cloud tokens in session) ---");
            SessionManager.clearCloudTokens();
            System.out.println("Cleared cloud tokens from session. hasCloudTokens=" + SessionManager.hasCloudTokens());

            // Create an UPLOADED backup
            String remotePath = userAlice.getSupabaseUserId() + "/" + folder.getId() + "/doc_uploaded.txt/version_2";
            Backup uploadedBackup = new Backup(userAlice.getId(), folder.getId(), "doc_uploaded.txt",
                localDoc.toString(), localDoc.toString(), remotePath, "CREATED", 2, "UPLOADED", now);
            int uploadedBackupId = insertBackupRecord(uploadedBackup);

            System.out.println("Attempting private share with BOB when SessionManager has NO accessToken...");
            try {
                Share resNoToken = shareService.createShare(userAlice.getId(), uploadedBackupId, "PRIVATE", TEST_USERNAME_BOB);
                System.out.println("Result without token: " + resNoToken);
            } catch (Exception ex) {
                System.out.println("Threw exception without token: " + ex.getClass().getName() + ": " + ex.getMessage());
            }

            // Test Case 3C: Now restore tokens and test full private share with Bob
            System.out.println("\n--- Test Case 3C: Session WITH access token (normal linked state) ---");
            authService.linkAccount(userAlice.getId(), TEST_EMAIL_ALICE, TEST_PASS_ALICE);
            System.out.println("Relinked. hasCloudTokens=" + SessionManager.hasCloudTokens());

            // First upload file to Supabase Storage so Storage object exists
            boolean uploadOk = storageService.uploadFile(localDoc, remotePath, SessionManager.getAccessToken());
            System.out.println("Storage uploadOk: " + uploadOk);

            // Test findRecipientIdentity directly
            System.out.println("Testing findRecipientIdentity for Bob: " + TEST_USERNAME_BOB);
            ShareService.RecipientIdentity recip = shareService.findRecipientIdentity(TEST_USERNAME_BOB, SessionManager.getAccessToken());
            System.out.println("Recipient lookup result: " + (recip != null ? (recip.getRecipientUsername() + " -> " + recip.getRecipientId()) : "NULL"));

            // Test createShare for Bob
            Share shareBob = shareService.createShare(userAlice.getId(), uploadedBackupId, "PRIVATE", TEST_USERNAME_BOB);
            System.out.println("createShare for Bob returned: " + (shareBob != null ? ("id=" + shareBob.getId() + ", cloud_share_id=" + shareBob.getCloudShareId() + ", type=" + shareBob.getShareType() + ", status=" + shareBob.getStatus()) : "NULL"));

            // 4. Test Recipient (Bob) Discovery and Download
            System.out.println("\n--- 4. Cross-Device Discovery Diagnosis (Bob) ---");
            Path dbB = tempDir.resolve("diag_bob.db");
            Path sessB = tempDir.resolve("diag_session_bob.properties");
            DatabaseManager.useDatabase(dbB.toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessB.toString());

            UserService userServiceB = new UserService();
            User userBob = new User("local_bob", "fixture-480b605fce67@example.invalid", "LocalPassBob", LocalDateTime.now().toString());
            userServiceB.createUser(userBob);
            userBob = userServiceB.findByUsername("local_bob");

            SupabaseAuthService authServiceB = new SupabaseAuthService();
            authServiceB.linkAccount(userBob.getId(), TEST_EMAIL_BOB, TEST_PASS_BOB);
            System.out.println("Bob linked on Device B. hasCloudTokens=" + SessionManager.hasCloudTokens());

            ShareService shareServiceB = new ShareService(new SupabaseStorageService());
            List<Share> bobIncoming = shareServiceB.getSharedWithMe(userBob.getId());
            System.out.println("Bob incoming shares count: " + bobIncoming.size());
            for (Share s : bobIncoming) {
                System.out.println("  -> Share: id=" + s.getId() + ", file=" + s.getFileName() + ", owner=" + s.getOwnerUsername() + ", cloud_id=" + s.getCloudShareId());
            }

            if (!bobIncoming.isEmpty()) {
                Share incoming = bobIncoming.get(0);
                Path downloadDest = tempDir.resolve("bob_diag_download.txt");
                boolean dlOk = shareServiceB.downloadSharedBackup(userBob.getId(), incoming.getId(), downloadDest, true);
                System.out.println("Download result: " + dlOk + ", exists: " + Files.exists(downloadDest));
                if (Files.exists(downloadDest)) {
                    System.out.println("Content matches: " + "DIAGNOSTIC_CONTENT_123".equals(Files.readString(downloadDest)));
                }
            }

            System.out.println("\n=================================================");
            System.out.println("Diagnostic Completed Successfully");
            System.out.println("=================================================");

        } catch (Exception e) {
            System.err.println("Diagnostic encountered unexpected exception: " + e.getMessage());
            e.printStackTrace();
        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            if (tempDir != null) {
                try {
                    Files.walk(tempDir)
                        .sorted((a, b) -> b.compareTo(a))
                        .forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) {} });
                } catch (Exception ignored) {}
            }
        }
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
