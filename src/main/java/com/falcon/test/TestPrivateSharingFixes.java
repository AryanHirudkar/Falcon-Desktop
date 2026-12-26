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
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseStorageService;
import com.falcon.services.UserService;
import com.falcon.services.net.GuardedTransport;
import com.falcon.services.net.SandboxTargetPolicy;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import javax.net.ssl.SSLSession;

/**
 * Targeted verification suite for Falcon's Private Sharing and Session fixes:
 * 1. Session preservation across local login for the same user.
 * 2. User switching strictly clears/isolates cloud credentials.
 * 3. Token refresh and expired JWT detection.
 * 4. Missing/revoked token handling clears cloud tokens.
 * 5. Rejection of un-uploaded backups for private cloud sharing.
 * 6. Requiring active cloud session for private cloud sharing.
 * 7. Preventing false local success on remote PostgREST failure.
 * 8. Full end-to-end cloud share creation, ownership registration, and resolution.
 * 9. Post-revocation download denial.
 * 10. Local-only sharing preservation for unlinked users.
 */
public class TestPrivateSharingFixes {

    private static int totalPassed = 0;
    private static int totalFailed = 0;

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("Starting Falcon Private Sharing Fixes Verification");
        System.out.println("=================================================");

        try {
            testSessionPreservationOnSameUserRelogin();
            testUserSwitchingClearsCloudCredentials();
            testUnlinkedUserLoginClearsCloudTokens();
            testJwtExpirationDetectionAndAutoRefresh();
            testExpiredRefreshTokenClearsCloudSession();
            testNonUploadedBackupRejectedForSharing();
            testPrivateCloudSharingRequiresActiveSession();
            testRemotePublishFailureDoesNotCreateLocalRow();
            testSuccessfulPrivateCloudShareCreation();
            testPostRevocationDownloadDenial();
            testLocalOnlySharingForUnlinkedUsers();
            testNotNullShareTokenConstraintRegression();

            System.out.println("\n=================================================");
            System.out.println("Private Sharing Fixes Summary: " + totalPassed + " PASSED, " + totalFailed + " FAILED");
            System.out.println("=================================================");

            if (totalFailed > 0) {
                System.err.println("Test suite FAILED with " + totalFailed + " errors.");
                System.exit(1);
            }
        } catch (Exception e) {
            System.err.println("Unexpected exception during test execution: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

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

    // --- Fake HTTP Response & Mock Transport ---
    private static class FakeHttpResponse implements HttpResponse<String> {
        private final int code;
        private final String body;
        private final HttpRequest request;

        public FakeHttpResponse(int code, String body, HttpRequest request) {
            this.code = code;
            this.body = body;
            this.request = request;
        }

        @Override public int statusCode() { return code; }
        @Override public String body() { return body; }
        @Override public HttpRequest request() { return request; }
        @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
        @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public URI uri() { return request != null ? request.uri() : URI.create("https://pcvarwvjtiwxrjeupxgn.supabase.co"); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
    }

    @FunctionalInterface
    private interface RequestHandler {
        HttpResponse<String> handle(HttpRequest request) throws IOException;
    }

    private static GuardedTransport createMockTransport(RequestHandler handler) {
        return new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler)
                    throws IOException, InterruptedException {
                SandboxTargetPolicy.validateUri(request.uri());
                HttpResponse<String> strResp = request.uri().getPath().startsWith("/storage/v1/object/info/authenticated/")
                        ? new FakeHttpResponse(200, "{}", request) : handler.handle(request);
                return (HttpResponse<T>) strResp;
            }
        });
    }

    // =========================================================================
    // Test 1: Session preservation across local login for the same user
    // =========================================================================
    private static void testSessionPreservationOnSameUserRelogin() throws Exception {
        System.out.println("\n--- Test 1: Session Preservation On Same User Relogin ---");
        Path tempDir = Files.createTempDirectory("falcon-sess-pres-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User user = new User("alice_linked", "fixture-a82ccbc3fa32@example.invalid", "pass123", "2026-10-15 10:00:00");
            us.createUser(user);
            User created = us.findByUsername("alice_linked");
            String cloudUid = "supabase-alice-" + UUID.randomUUID();
            us.updateSupabaseUserId(created.getId(), cloudUid);

            // Simulate explicit account linking placing tokens in session
            SessionManager.createSession(created.getId(), cloudUid, "access-token-abc", "refresh-token-xyz");

            assertEquals("Initial session has access token", "access-token-abc", SessionManager.getAccessToken());
            assertEquals("Initial session has refresh token", "refresh-token-xyz", SessionManager.getRefreshToken());
            assertEquals("Initial session has cloud UID", cloudUid, SessionManager.getSupabaseUserId());

            // Now simulate local re-login via LoginFrame: SessionManager.createSession(userId)
            SessionManager.createSession(created.getId());

            assertEquals("Preserved access token after re-login", "access-token-abc", SessionManager.getAccessToken());
            assertEquals("Preserved refresh token after re-login", "refresh-token-xyz", SessionManager.getRefreshToken());
            assertEquals("Preserved cloud UID after re-login", cloudUid, SessionManager.getSupabaseUserId());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // =========================================================================
    // Test 2: User switching strictly isolates cloud credentials
    // =========================================================================
    private static void testUserSwitchingClearsCloudCredentials() throws Exception {
        System.out.println("\n--- Test 2: User Switching Strictly Isolates Cloud Credentials ---");
        Path tempDir = Files.createTempDirectory("falcon-user-switch-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User user1 = new User("user_one", "fixture-2f04b4087afa@example.invalid", "pass1", "2026-10-15 10:00:00");
            User user2 = new User("user_two", "fixture-f33c9a6d1f1a@example.invalid", "pass2", "2026-10-15 10:00:00");
            us.createUser(user1);
            us.createUser(user2);
            User u1 = us.findByUsername("user_one");
            User u2 = us.findByUsername("user_two");

            us.updateSupabaseUserId(u1.getId(), "uid-user-1");
            SessionManager.createSession(u1.getId(), "uid-user-1", "token-u1", "refresh-u1");

            assertEquals("User 1 has access token", "token-u1", SessionManager.getAccessToken());

            // User 2 logs in on the same machine
            SessionManager.createSession(u2.getId());

            assertEquals("User 2 session has user_id 2", u2.getId(), SessionManager.restoreSession().getId());
            assertEquals("User 2 access token is null (no leak from User 1)", null, SessionManager.getAccessToken());
            assertEquals("User 2 refresh token is null (no leak from User 1)", null, SessionManager.getRefreshToken());
            assertEquals("User 2 cloud UID is null", null, SessionManager.getSupabaseUserId());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // =========================================================================
    // Test 3: Unlinked user login clears any stale tokens
    // =========================================================================
    private static void testUnlinkedUserLoginClearsCloudTokens() throws Exception {
        System.out.println("\n--- Test 3: Unlinked User Login Clears Cloud Tokens ---");
        Path tempDir = Files.createTempDirectory("falcon-unlinked-clean-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User user = new User("unlinked_user", "fixture-c7d92ded16f5@example.invalid", "pass1", "2026-10-15 10:00:00");
            us.createUser(user);
            User u = us.findByUsername("unlinked_user");

            // Write session with stale cloud tokens
            SessionManager.createSession(u.getId(), "stale-uid", "stale-access", "stale-refresh");
            assertEquals("Precondition: stale access exists", "stale-access", SessionManager.getAccessToken());

            // User is unlinked in DB (supabase_user_id is null).
            // Calling createSession(userId) must clear the stale tokens:
            SessionManager.createSession(u.getId());

            assertEquals("Stale access token cleared", null, SessionManager.getAccessToken());
            assertEquals("Stale refresh token cleared", null, SessionManager.getRefreshToken());
            assertEquals("Stale cloud UID cleared", null, SessionManager.getSupabaseUserId());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // =========================================================================
    // Test 4: Token refresh and expired JWT detection
    // =========================================================================
    private static void testJwtExpirationDetectionAndAutoRefresh() throws Exception {
        System.out.println("\n--- Test 4: JWT Expiration Detection and Auto-Refresh ---");
        Path tempDir = Files.createTempDirectory("falcon-jwt-exp-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User u = new User("user_one", "fixture-2f04b4087afa@example.invalid", "pass1", "2026-10-15 10:00:00");
            us.createUser(u);
            u = us.findByUsername("user_one");

            // Expired JWT: exp = 1600000000 (year 2020)
            String expiredPayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":1600000000,\"sub\":\"user-1\"}".getBytes());
            String expiredJwt = "eyJhbGciOiJIUzI1NiJ9." + expiredPayload + ".signature";

            // Valid future JWT: exp = 2100000000 (year 2036)
            String futurePayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":2100000000,\"sub\":\"user-1\"}".getBytes());
            String validJwt = "eyJhbGciOiJIUzI1NiJ9." + futurePayload + ".signature";

            assertTrue("Expired JWT is recognized as expired", SupabaseAuthService.isJwtExpired(expiredJwt));
            assertTrue("Future JWT is recognized as NOT expired", !SupabaseAuthService.isJwtExpired(validJwt));
            assertTrue("Null JWT is recognized as expired", SupabaseAuthService.isJwtExpired(null));

            // Set up SessionManager with expired JWT and valid refresh token
            SessionManager.createSession(u.getId(), "user-uid-1", expiredJwt, "valid-refresh-token");

            // Mock transport that provides a refreshed token
            String refreshedPayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":2100000000,\"sub\":\"user-1\"}".getBytes());
            String freshJwt = "eyJhbGciOiJIUzI1NiJ9." + refreshedPayload + ".fresh_sig";

            SupabaseAuthService authService = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co",
                "mock-key",
                req -> {
                    if (req.uri().toString().contains("/auth/v1/token?grant_type=refresh_token")) {
                        String body = "{\"access_token\":\"" + freshJwt + "\",\"refresh_token\":\"new-refresh-token\",\"expires_in\":3600,\"user\":{\"id\":\"user-uid-1\",\"email\":\"fixture-f303cf025f54@example.invalid\"}}";
                        return new FakeHttpResponse(200, body, req);
                    }
                    return new FakeHttpResponse(404, "{}", req);
                },
                us
            );

            // getOrRefreshAccessToken should detect the expired JWT, call refreshActiveSession, and return the fresh token
            String effectiveToken = authService.getOrRefreshAccessToken();
            assertEquals("Returned token is the fresh token", freshJwt, effectiveToken);
            assertEquals("SessionManager access token was persisted", freshJwt, SessionManager.getAccessToken());
            assertEquals("SessionManager refresh token was persisted", "new-refresh-token", SessionManager.getRefreshToken());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // =========================================================================
    // Test 5: Missing/revoked token handling clears cloud tokens explicitly
    // =========================================================================
    private static void testExpiredRefreshTokenClearsCloudSession() throws Exception {
        System.out.println("\n--- Test 5: Expired Refresh Token Clears Cloud Session Explicitly ---");
        Path tempDir = Files.createTempDirectory("falcon-revoked-token-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User u = new User("user_five", "fixture-c301fa81095f@example.invalid", "pass5", "2026-10-15 10:00:00");
            us.createUser(u);
            u = us.findByUsername("user_five");

            String expiredPayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":1600000000}".getBytes());
            String expiredJwt = "eyJhbGciOiJIUzI1NiJ9." + expiredPayload + ".sig";

            SessionManager.createSession(u.getId(), "uid-user-5", expiredJwt, "revoked-refresh-token");

            // Server returns 400 invalid_grant when refresh token has been revoked
            SupabaseAuthService authService = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co",
                "mock-key",
                req -> new FakeHttpResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid Refresh Token: Already Used\"}", req),
                us
            );

            String token = authService.getOrRefreshAccessToken();
            assertEquals("getOrRefreshAccessToken returns null on revoked refresh", null, token);
            assertEquals("SessionManager cleared access token", null, SessionManager.getAccessToken());
            assertEquals("SessionManager cleared refresh token", null, SessionManager.getRefreshToken());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // =========================================================================
    // Test 6: Rejection of un-uploaded backups for private sharing
    // =========================================================================
    private static void testNonUploadedBackupRejectedForSharing() throws Exception {
        System.out.println("\n--- Test 6: Non-Uploaded Backup Rejected For Sharing ---");
        Path tempDir = Files.createTempDirectory("falcon-unuploaded-");
        Path dbFile = tempDir.resolve("test.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            User owner = new User("owner_u6", "fixture-c11f2fa53d60@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(owner);
            owner = us.findByUsername("owner_u6");
            us.updateSupabaseUserId(owner.getId(), "owner-cloud-uid");

            // Insert backup with status = 'LOCAL' (not uploaded)
            int backupId;
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                     "INSERT INTO backups (user_id, folder_id, file_name, original_path, backup_path, remote_path, event_type, version, upload_status, created_at) " +
                     "VALUES (?, 1, 'test.txt', '/path/test.txt', '/local/test.txt', NULL, 'CREATED', 1, 'LOCAL', '2026-10-15 10:00:00')",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
                ps.setInt(1, owner.getId());
                ps.executeUpdate();
                ResultSet rs = ps.getGeneratedKeys();
                rs.next();
                backupId = rs.getInt(1);
            }

            ShareService shareService = new ShareService();

            boolean threwExpected = false;
            try {
                shareService.createShare(owner.getId(), backupId, "PRIVATE", "recipient_any");
            } catch (IllegalStateException e) {
                if (e.getMessage().contains("missing or damaged")) {
                    threwExpected = true;
                }
            }
            assertTrue("Non-uploaded backup rejected with IllegalStateException", threwExpected);

            // Verify no row was inserted into SQLite
            int rowCount = countShareRows();
            assertEquals("Zero rows inserted in SQLite shares table", 0, rowCount);

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteDir(tempDir);
        }
    }

    // =========================================================================
    // Test 7: Private cloud sharing requires active cloud session
    // =========================================================================
    private static void testPrivateCloudSharingRequiresActiveSession() throws Exception {
        System.out.println("\n--- Test 7: Private Cloud Sharing Requires Active Session ---");
        Path tempDir = Files.createTempDirectory("falcon-no-session-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User owner = new User("owner_u7", "fixture-b5ef2d3f00ce@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(owner);
            owner = us.findByUsername("owner_u7");
            us.updateSupabaseUserId(owner.getId(), "owner-cloud-uid");

            // Session has NO cloud tokens
            SessionManager.createSession(owner.getId(), null, null, null);

            // Insert uploaded backup
            int backupId = insertUploadedBackup(owner.getId(), "cloud/path/file.bin");

            ShareService shareService = new ShareService();

            boolean threwExpected = false;
            try {
                shareService.createShare(owner.getId(), backupId, "PRIVATE", "recipient_any");
            } catch (IllegalStateException e) {
                if (e.getMessage().contains("Sign in to share this backup.")) {
                    threwExpected = true;
                }
            }
            assertTrue("Missing cloud session rejected with IllegalStateException", threwExpected);
            assertEquals("Zero rows in SQLite shares", 0, countShareRows());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // =========================================================================
    // Test 8: Remote publish failure does NOT create a local row (no false success)
    // =========================================================================
    private static void testRemotePublishFailureDoesNotCreateLocalRow() throws Exception {
        System.out.println("\n--- Test 8: Remote Publish Failure Does Not Create Local Row ---");
        Path tempDir = Files.createTempDirectory("falcon-remote-fail-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User owner = new User("owner_u8", "fixture-1376b4409285@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(owner);
            owner = us.findByUsername("owner_u8");
            us.updateSupabaseUserId(owner.getId(), "owner-u8-uuid");

            String futurePayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":2100000000}".getBytes());
            String validJwt = "eyJhbGciOiJIUzI1NiJ9." + futurePayload + ".sig";
            SessionManager.createSession(owner.getId(), "owner-u8-uuid", validJwt, "refresh-u8");

            int backupId = insertUploadedBackup(owner.getId(), "backups/file8.bin");

            // Mock transport where:
            // - recipient lookup succeeds
            // - register ownership succeeds
            // - BUT PostgREST insert share returns HTTP 400 (e.g. RLS trigger rejection)
            GuardedTransport mockTransport = createMockTransport(req -> {
                String uri = req.uri().toString();
                if (uri.contains("/rest/v1/rpc/find_recipient_identity")) {
                    return new FakeHttpResponse(200, "{\"recipient_id\":\"recip-uuid\",\"recipient_username\":\"recip_user\"}", req);
                } else if (uri.contains("/rest/v1/rpc/register_backup_object")) {
                    return new FakeHttpResponse(200, "{\"success\":true}", req);
                } else if (uri.contains("/rest/v1/shares") && "POST".equalsIgnoreCase(req.method())) {
                    return new FakeHttpResponse(400, "{\"message\":\"new row violates row-level security policy for table shares\"}", req);
                }
                return new FakeHttpResponse(404, "{}", req);
            });

            SupabaseStorageService mockStorage = new SupabaseStorageService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", mockTransport
            );
            SupabaseAuthService mockAuth = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", req -> new FakeHttpResponse(200, "{}", req), us
            );
            ShareService shareService = new ShareService(mockStorage, mockTransport, mockAuth);

            boolean threwExpected = false;
            try {
                shareService.createShare(owner.getId(), backupId, "PRIVATE", "recip_user");
            } catch (IllegalStateException e) {
                if (e.getMessage().contains("Failed to publish share to cloud")) {
                    threwExpected = true;
                }
            }
            assertTrue("Remote failure threw IllegalStateException", threwExpected);
            assertEquals("Zero rows inserted in SQLite (no false local success)", 0, countShareRows());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // =========================================================================
    // Test 9: Successful private cloud share creation, ownership & resolution
    // =========================================================================
    private static void testSuccessfulPrivateCloudShareCreation() throws Exception {
        System.out.println("\n--- Test 9: Successful Private Cloud Share Creation ---");
        Path tempDir = Files.createTempDirectory("falcon-cloud-share-ok-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User owner = new User("owner_u9", "fixture-bda52a7953e0@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(owner);
            owner = us.findByUsername("owner_u9");
            us.updateSupabaseUserId(owner.getId(), "owner-u9-uuid");

            String futurePayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":2100000000}".getBytes());
            String validJwt = "eyJhbGciOiJIUzI1NiJ9." + futurePayload + ".sig";
            SessionManager.createSession(owner.getId(), "owner-u9-uuid", validJwt, "refresh-u9");

            int backupId = insertUploadedBackup(owner.getId(), "backups/file9.bin");

            // Mock transport where all 3 steps succeed:
            // 1. find_recipient_identity -> returns recipient UUID
            // 2. register_backup_object -> 200 OK
            // 3. POST /rest/v1/shares -> returns representation with id = 777
            GuardedTransport mockTransport = createMockTransport(req -> {
                String uri = req.uri().toString();
                if (uri.contains("/rest/v1/rpc/find_recipient_identity")) {
                    return new FakeHttpResponse(200, "{\"recipient_id\":\"recip-u9-uuid\",\"recipient_username\":\"bob_cloud\"}", req);
                } else if (uri.contains("/rest/v1/rpc/register_backup_object")) {
                    return new FakeHttpResponse(200, "{\"success\":true}", req);
                } else if (uri.contains("/rest/v1/shares") && "POST".equalsIgnoreCase(req.method())) {
                    return new FakeHttpResponse(201, "{\"id\":777,\"owner_supabase_id\":\"owner-u9-uuid\",\"status\":\"ACTIVE\"}", req);
                }
                return new FakeHttpResponse(404, "{}", req);
            });

            SupabaseStorageService mockStorage = new SupabaseStorageService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", mockTransport
            );
            SupabaseAuthService mockAuth = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", req -> new FakeHttpResponse(200, "{}", req), us
            );
            ShareService shareService = new ShareService(mockStorage, mockTransport, mockAuth);

            Share created = shareService.createShare(owner.getId(), backupId, "PRIVATE", "bob_cloud");
            assertTrue("Share object returned", created != null);
            if (created != null) {
                assertEquals("Cloud share ID is 777", Integer.valueOf(777), created.getCloudShareId());
                assertEquals("Share type is CROSS_DEVICE", "CROSS_DEVICE", created.getShareType());
                assertEquals("Recipient Supabase UID matches", "recip-u9-uuid", created.getRecipientSupabaseId());
                assertEquals("Recipient username matches", "bob_cloud", created.getRecipientUsername());
                assertTrue("Created share has non-null share_token", created.getShareToken() != null && !created.getShareToken().isBlank());

                // Verify SQLite persistence
                assertEquals("Exactly 1 share row in SQLite", 1, countShareRows());
                Share loaded = shareService.getShareById(created.getId());
                assertTrue("Share retrieved from SQLite by ID", loaded != null);
                assertEquals("Loaded share has cloud ID 777", Integer.valueOf(777), loaded.getCloudShareId());
                assertEquals("Loaded share has non-null share_token matching created", created.getShareToken(), loaded.getShareToken());
            }

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // =========================================================================
    // Test 10: Post-revocation download denial
    // =========================================================================
    private static void testPostRevocationDownloadDenial() throws Exception {
        System.out.println("\n--- Test 10: Post-Revocation Download Denial ---");
        Path tempDir = Files.createTempDirectory("falcon-revoke-deny-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User owner = new User("owner_u10", "fixture-e90e73333dc7@example.invalid", "p", "2026-10-15 10:00:00");
            User recip = new User("recip_u10", "fixture-c506e92ad5f4@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(owner);
            us.createUser(recip);
            owner = us.findByUsername("owner_u10");
            recip = us.findByUsername("recip_u10");

            us.updateSupabaseUserId(owner.getId(), "owner-u10-uuid");
            us.updateSupabaseUserId(recip.getId(), "recip-u10-uuid");

            int backupId = insertUploadedBackup(owner.getId(), "backups/file10.bin");

            // Mock transport for sharing + revocation
            GuardedTransport mockTransport = createMockTransport(req -> {
                String uri = req.uri().toString();
                if (uri.contains("/rest/v1/rpc/find_recipient_identity")) {
                    return new FakeHttpResponse(200, "{\"recipient_id\":\"recip-u10-uuid\",\"recipient_username\":\"recip_u10\"}", req);
                } else if (uri.contains("/rest/v1/rpc/register_backup_object")) {
                    return new FakeHttpResponse(200, "{\"success\":true}", req);
                } else if (uri.contains("/rest/v1/shares") && "POST".equalsIgnoreCase(req.method())) {
                    return new FakeHttpResponse(201, "{\"id\":888}", req);
                } else if (uri.contains("/rest/v1/shares") && "PATCH".equalsIgnoreCase(req.method())) {
                    return new FakeHttpResponse(200, "{}", req);
                }
                return new FakeHttpResponse(404, "{}", req);
            });

            String futurePayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":2100000000}".getBytes());
            String validJwt = "eyJhbGciOiJIUzI1NiJ9." + futurePayload + ".sig";
            SessionManager.createSession(owner.getId(), "owner-u10-uuid", validJwt, "refresh-u10");

            SupabaseStorageService mockStorage = new SupabaseStorageService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", mockTransport
            );
            SupabaseAuthService mockAuth = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", req -> new FakeHttpResponse(200, "{}", req), us
            );
            ShareService shareService = new ShareService(mockStorage, mockTransport, mockAuth);

            Share share = shareService.createShare(owner.getId(), backupId, "PRIVATE", "recip_u10");
            assertTrue("Share created", share != null);

            // Revoke the share
            boolean revoked = shareService.revokeShare(owner.getId(), share.getId());
            assertTrue("Share revoked successfully", revoked);

            Share reloaded = shareService.getShareById(share.getId());
            assertEquals("Share status in SQLite is REVOKED", "REVOKED", reloaded.getStatus());

            // Recipient attempts download
            Path dest = tempDir.resolve("downloaded.bin");
            boolean downloaded = shareService.downloadSharedBackup(recip.getId(), share.getId(), dest);
            assertTrue("Post-revocation download denied", !downloaded);

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // =========================================================================
    // Test 11: Local-only sharing preservation for unlinked users
    // =========================================================================
    private static void testLocalOnlySharingForUnlinkedUsers() throws Exception {
        System.out.println("\n--- Test 11: Local-Only Sharing for Unlinked Users ---");
        Path tempDir = Files.createTempDirectory("falcon-local-only-");
        Path dbFile = tempDir.resolve("test.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            User owner = new User("local_owner", "fixture-6dbe7bb6f30f@example.invalid", "p", "2026-10-15 10:00:00");
            User recip = new User("local_recip", "fixture-f67f457716b5@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(owner);
            us.createUser(recip);
            owner = us.findByUsername("local_owner");
            recip = us.findByUsername("local_recip");

            // Neither owner nor recipient is linked to Supabase Cloud
            int backupId = insertUploadedBackup(owner.getId(), "backups/local_file.bin");

            ShareService shareService = new ShareService();
            Share share = shareService.createShare(owner.getId(), backupId, "PRIVATE", "local_recip");

            assertTrue("Local share created", share != null);
            if (share != null) {
                assertEquals("Share type is LOCAL", "LOCAL", share.getShareType());
                assertEquals("Cloud share ID is null", null, share.getCloudShareId());
                assertEquals("Recipient ID matches local user", Integer.valueOf(recip.getId()), share.getRecipientId());
                assertTrue("Local share has non-null share_token", share.getShareToken() != null && !share.getShareToken().isBlank());
            }

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteDir(tempDir);
        }
    }

    // =========================================================================
    // Test 12: Rigorous verification of NOT NULL constraint on shares.share_token
    // =========================================================================
    private static void testNotNullShareTokenConstraintRegression() throws Exception {
        System.out.println("\n--- Test 12: shares.share_token NOT NULL Constraint Regression ---");
        Path tempDir = Files.createTempDirectory("falcon-notnull-regress-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            // 1. Verify PRAGMA table_info has notnull == 1 for share_token
            boolean hasNotNull = false;
            try (Connection conn = DatabaseManager.getConnection();
                 var stmt = conn.createStatement();
                 var rs = stmt.executeQuery("PRAGMA table_info(shares)")) {
                while (rs.next()) {
                    if ("share_token".equalsIgnoreCase(rs.getString("name"))) {
                        hasNotNull = rs.getInt("notnull") == 1;
                        break;
                    }
                }
            }
            assertTrue("Schema has NOT NULL constraint on shares.share_token", hasNotNull);

            UserService us = new UserService();
            User owner = new User("owner12", "fixture-9a1327f95458@example.invalid", "p", "2026-10-15 10:00:00");
            User recipLocal = new User("recip12", "fixture-6105b3b74104@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(owner);
            us.createUser(recipLocal);
            owner = us.findByUsername("owner12");
            recipLocal = us.findByUsername("recip12");

            int bLocal = insertUploadedBackup(owner.getId(), "backups/local12.bin");
            int bCloud = insertUploadedBackup(owner.getId(), "backups/cloud12.bin");

            // Part A: Local private share creation succeeds without NOT NULL constraint failure
            ShareService localShareService = new ShareService();
            Share localShare = localShareService.createShare(owner.getId(), bLocal, "PRIVATE", recipLocal.getUsername());
            assertTrue("Local private share created successfully on NOT NULL schema", localShare != null);
            assertTrue("Local private share has non-null share_token", localShare != null && localShare.getShareToken() != null && !localShare.getShareToken().isBlank());
            if (localShare != null) {
                // Verify UUID format
                UUID.fromString(localShare.getShareToken());
                // Verify directly in SQLite
                try (Connection conn = DatabaseManager.getConnection();
                     PreparedStatement ps = conn.prepareStatement("SELECT share_token FROM shares WHERE id = ?")) {
                    ps.setInt(1, localShare.getId());
                    ResultSet rs = ps.executeQuery();
                    assertTrue("SQLite row exists", rs.next());
                    assertEquals("SQLite share_token matches memory share_token", localShare.getShareToken(), rs.getString("share_token"));
                }
            }

            // Part B: Cross-device private share creation succeeds without NOT NULL constraint failure
            us.updateSupabaseUserId(owner.getId(), "owner12-uuid");
            String futurePayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":2100000000}".getBytes());
            String validJwt = "eyJhbGciOiJIUzI1NiJ9." + futurePayload + ".sig";
            SessionManager.createSession(owner.getId(), "owner12-uuid", validJwt, "refresh12");

            GuardedTransport mockTransport = createMockTransport(req -> {
                String uri = req.uri().toString();
                if (uri.contains("/rest/v1/rpc/find_recipient_identity")) {
                    return new FakeHttpResponse(200, "{\"recipient_id\":\"remote12-uuid\",\"recipient_username\":\"remote_bob\"}", req);
                } else if (uri.contains("/rest/v1/rpc/register_backup_object")) {
                    return new FakeHttpResponse(200, "{\"success\":true}", req);
                } else if (uri.contains("/rest/v1/shares") && "POST".equalsIgnoreCase(req.method())) {
                    return new FakeHttpResponse(201, "{\"id\":999,\"owner_supabase_id\":\"owner12-uuid\",\"status\":\"ACTIVE\"}", req);
                } else if (uri.contains("/rest/v1/shares") && "GET".equalsIgnoreCase(req.method())) {
                    // For syncIncomingCloudShares test
                    String json = "[{\"id\":1001,\"backup_remote_path\":\"backups/remote_in.bin\",\"owner_supabase_id\":\"sender-uuid\",\"recipient_supabase_id\":\"owner12-uuid\",\"status\":\"ACTIVE\",\"file_name\":\"shared.bin\",\"version\":1,\"created_at\":\"2026-10-15 11:00:00\"}]";
                    return new FakeHttpResponse(200, json, req);
                }
                return new FakeHttpResponse(404, "{}", req);
            });

            SupabaseStorageService mockStorage = new SupabaseStorageService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", mockTransport
            );
            SupabaseAuthService mockAuth = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", req -> new FakeHttpResponse(200, "{}", req), us
            );
            ShareService cloudShareService = new ShareService(mockStorage, mockTransport, mockAuth);

            Share cloudShare = cloudShareService.createShare(owner.getId(), bCloud, "PRIVATE", "remote_bob");
            assertTrue("Cloud private share created successfully on NOT NULL schema", cloudShare != null);
            assertTrue("Cloud private share has non-null share_token", cloudShare != null && cloudShare.getShareToken() != null && !cloudShare.getShareToken().isBlank());
            if (cloudShare != null) {
                UUID.fromString(cloudShare.getShareToken());
                try (Connection conn = DatabaseManager.getConnection();
                     PreparedStatement ps = conn.prepareStatement("SELECT share_token FROM shares WHERE id = ?")) {
                    ps.setInt(1, cloudShare.getId());
                    ResultSet rs = ps.executeQuery();
                    assertTrue("SQLite cloud row exists", rs.next());
                    assertEquals("SQLite share_token matches memory share_token", cloudShare.getShareToken(), rs.getString("share_token"));
                }
            }

            // Part C: Incoming cloud share sync inserts with non-null token
            cloudShareService.syncIncomingCloudShares(owner.getId());
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement ps = conn.prepareStatement("SELECT share_token, status FROM shares WHERE cloud_share_id = 1001")) {
                ResultSet rs = ps.executeQuery();
                assertTrue("Synced incoming cloud share exists in SQLite", rs.next());
                String incomingToken = rs.getString("share_token");
                assertTrue("Synced incoming cloud share has non-null share_token", incomingToken != null && !incomingToken.isBlank());
                UUID.fromString(incomingToken);
            }

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // --- Helpers ---

    private static int insertUploadedBackup(int userId, String remotePath) throws SQLException {
        String uniqueName = "file_" + UUID.randomUUID().toString().replace("-", "") + ".bin";
        String sql = "INSERT INTO backups (user_id, folder_id, file_name, original_path, backup_path, remote_path, event_type, version, upload_status, created_at) " +
                     "VALUES (?, 1, ?, ?, ?, ?, 'CREATED', 1, 'UPLOADED', '2026-10-15 10:00:00')";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, userId);
            ps.setString(2, uniqueName);
            ps.setString(3, "/local/" + uniqueName);
            ps.setString(4, "/backup/" + uniqueName);
            ps.setString(5, remotePath);
            ps.executeUpdate();
            ResultSet rs = ps.getGeneratedKeys();
            rs.next();
            return rs.getInt(1);
        }
    }

    private static int countShareRows() throws SQLException {
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM shares")) {
            ResultSet rs = ps.executeQuery();
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static void deleteDir(Path path) {
        try {
            if (Files.exists(path)) {
                try (var s = Files.walk(path)) {
                    s.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (Exception ignored) {}
                    });
                }
            }
        } catch (Exception ignored) {}
    }
}
