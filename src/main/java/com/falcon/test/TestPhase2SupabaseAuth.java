package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.User;
import com.falcon.services.SessionManager;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseAuthService.*;
import com.falcon.services.UserService;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import javax.net.ssl.SSLSession;

/**
 * Phase 2 isolated unit test suite:
 * Tests SupabaseAuthService using a mock/fake HTTP transport.
 * Zero remote network calls, zero credentials required.
 */
public class TestPhase2SupabaseAuth {

    private static int totalPassed = 0;
    private static int totalFailed = 0;

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("Starting Falcon Phase 2 Auth Client Verification");
        System.out.println("=================================================");

        try {
            testSignInSuccess();
            testSignInInvalidCredentials();
            testSignUpSuccess();
            testTokenRefreshSuccess();
            testTokenRefreshResilience();
            testExplicitAccountLinkingSuccess();
            testAccountLinkingInvalidCredentialsDoesNotAlterLocal();
            testAccountLinkingConflictCloudAccountInUse();
            testAccountLinkingConflictLocalAccountAlreadyLinked();
            testAccountUnlink();
            testLocalLoginIsolation();

            System.out.println("\n=================================================");
            System.out.println("Phase 2 Verification Summary: " + totalPassed + " PASSED, " + totalFailed + " FAILED");
            System.out.println("=================================================");

            if (totalFailed > 0) {
                System.err.println("Phase 2 test suite FAILED with " + totalFailed + " errors.");
                System.exit(1);
            }
        } catch (Exception e) {
            System.err.println("Unexpected exception during Phase 2 tests: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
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

    // --- Fake HTTP Response ---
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

    // --- Mock Transport for Unit Tests ---
    private static class MockAuthTransport implements AuthTransport {
        private int responseCode = 200;
        private String responseBody = "{}";
        private IOException throwIoException = null;
        private HttpRequest lastRequest = null;

        public void setResponse(int code, String body) {
            this.responseCode = code;
            this.responseBody = body;
            this.throwIoException = null;
        }

        public void setNetworkFailure(IOException ex) {
            this.throwIoException = ex;
        }

        public HttpRequest getLastRequest() {
            return lastRequest;
        }

        @Override
        public HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException {
            this.lastRequest = request;
            if (throwIoException != null) {
                throw throwIoException;
            }
            return new FakeHttpResponse(responseCode, responseBody, request);
        }
    }

    /**
     * Test 1: Sign-in success with valid tokens & user extraction
     */
    private static void testSignInSuccess() {
        System.out.println("\n--- Test 1: Sign-in Success ---");
        MockAuthTransport transport = new MockAuthTransport();
        String json = """
            {
              "access_token": "mock_access_jwt_12345",
              "token_type": "bearer",
              "expires_in": 3600,
              "refresh_token": "mock_refresh_token_67890",
              "user": {
                "id": "11111111-2222-3333-4444-555555555555",
                "email": "fixture-d0b3b2c1e936@example.invalid"
              }
            }
            """;
        transport.setResponse(200, json);

        SupabaseAuthService authService = new SupabaseAuthService(
            "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-anon-key", transport, new UserService()
        );

        AuthResult result = authService.signInWithPassword("fixture-d0b3b2c1e936@example.invalid", "secret123");
        assertTrue("Sign-in isSuccess", result.isSuccess());
        assertEquals("Sign-in status code 200", 200, result.getStatusCode());
        assertTrue("Sign-in session not null", result.getSession() != null);
        if (result.getSession() != null) {
            assertEquals("Access token parsed", "mock_access_jwt_12345", result.getSession().getAccessToken());
            assertEquals("Refresh token parsed", "mock_refresh_token_67890", result.getSession().getRefreshToken());
            assertEquals("Expires in parsed", 3600, result.getSession().getExpiresIn());
            assertTrue("User object parsed", result.getSession().getUser() != null);
            if (result.getSession().getUser() != null) {
                assertEquals("User UUID parsed", "11111111-2222-3333-4444-555555555555", result.getSession().getUser().getId());
                assertEquals("User email parsed", "fixture-d0b3b2c1e936@example.invalid", result.getSession().getUser().getEmail());
            }
        }
        assertTrue("Request used POST", "POST".equals(transport.getLastRequest().method()));
        assertTrue("Request targeted token endpoint", transport.getLastRequest().uri().toString().contains("/auth/v1/token?grant_type=password"));
    }

    /**
     * Test 2: Sign-in invalid credentials
     */
    private static void testSignInInvalidCredentials() {
        System.out.println("\n--- Test 2: Sign-in Invalid Credentials ---");
        MockAuthTransport transport = new MockAuthTransport();
        String json = """
            {
              "error": "invalid_grant",
              "error_description": "Invalid login credentials"
            }
            """;
        transport.setResponse(400, json);

        SupabaseAuthService authService = new SupabaseAuthService(
            "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-anon-key", transport, new UserService()
        );

        AuthResult result = authService.signInWithPassword("fixture-a08660d68a8f@example.invalid", "wrong_pass");
        assertTrue("Sign-in failure reported", !result.isSuccess());
        assertEquals("Status code 400", 400, result.getStatusCode());
        assertEquals("Error code invalid_grant", "invalid_grant", result.getErrorCode());
        assertEquals("Error description parsed", "Invalid login credentials", result.getErrorMessage());
    }

    /**
     * Test 3: Sign-up success
     */
    private static void testSignUpSuccess() {
        System.out.println("\n--- Test 3: Sign-up Success ---");
        MockAuthTransport transport = new MockAuthTransport();
        String json = """
            {
              "access_token": "mock_signup_access_token",
              "refresh_token": "mock_signup_refresh_token",
              "expires_in": 3600,
              "user": {
                "id": "77777777-8888-9999-0000-111111111111",
                "email": "fixture-86165aa26e89@example.invalid"
              }
            }
            """;
        transport.setResponse(200, json);

        SupabaseAuthService authService = new SupabaseAuthService(
            "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-anon-key", transport, new UserService()
        );

        AuthResult result = authService.signUp("fixture-86165aa26e89@example.invalid", "secret123", "newuser");
        assertTrue("Sign-up isSuccess", result.isSuccess());
        assertEquals("Sign-up status code 200", 200, result.getStatusCode());
        assertTrue("Request targeted signup endpoint", transport.getLastRequest().uri().toString().contains("/auth/v1/signup"));
    }

    /**
     * Test 4: Token refresh success
     */
    private static void testTokenRefreshSuccess() {
        System.out.println("\n--- Test 4: Token Refresh Success ---");
        MockAuthTransport transport = new MockAuthTransport();
        String json = """
            {
              "access_token": "refreshed_access_token",
              "refresh_token": "refreshed_refresh_token",
              "expires_in": 3600,
              "user": {
                "id": "11111111-2222-3333-4444-555555555555",
                "email": "fixture-d0b3b2c1e936@example.invalid"
              }
            }
            """;
        transport.setResponse(200, json);

        SupabaseAuthService authService = new SupabaseAuthService(
            "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-anon-key", transport, new UserService()
        );

        AuthResult result = authService.refreshToken("old_refresh_token");
        assertTrue("Refresh isSuccess", result.isSuccess());
        assertEquals("New access token parsed", "refreshed_access_token", result.getSession().getAccessToken());
        assertEquals("New refresh token parsed", "refreshed_refresh_token", result.getSession().getRefreshToken());
    }

    /**
     * Test 5: Token refresh resilience under network failures and invalid token errors
     */
    private static void testTokenRefreshResilience() throws Exception {
        System.out.println("\n--- Test 5: Token Refresh Resilience ---");
        Path tempDir = Files.createTempDirectory("phase2-resilience-");
        Path sessionFile = tempDir.resolve("resilience_session.properties");
        Path dbFile = tempDir.resolve("resilience.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            // Initialize a local session with cloud tokens
            SessionManager.createSession(999, "uid-resilience", "initial-jwt", "initial-refresh");
            assertEquals("Initial JWT set", "initial-jwt", SessionManager.getAccessToken());

            MockAuthTransport transport = new MockAuthTransport();
            SupabaseAuthService authService = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-anon-key", transport, new UserService()
            );

            // Subcase A: Network failure occurs during refresh
            transport.setNetworkFailure(new IOException("Simulated network timeout"));
            boolean refreshedOnNetworkFail = authService.refreshActiveSession();
            assertTrue("Network failure returns false", !refreshedOnNetworkFail);
            // Invariant: local session tokens MUST NOT be wiped on transient network failure
            assertEquals("Session token preserved on network error", "initial-jwt", SessionManager.getAccessToken());
            assertEquals("Refresh token preserved on network error", "initial-refresh", SessionManager.getRefreshToken());

            // Subcase B: Server explicitly rejects refresh token with HTTP 400 (token revoked)
            transport.setResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Token revoked\"}");
            boolean refreshedOnInvalidGrant = authService.refreshActiveSession();
            assertTrue("Invalid grant returns false", !refreshedOnInvalidGrant);
            // Invariant: Cloud tokens cleared, but local session persists
            assertEquals("Cloud access token cleared on revoked token", null, SessionManager.getAccessToken());
            assertEquals("Cloud refresh token cleared on revoked token", null, SessionManager.getRefreshToken());
            assertTrue("Local session file still exists", Files.exists(sessionFile));

            // Subcase C: Successful refresh updates SessionManager
            SessionManager.updateCloudTokens("uid-resilience", "stale-jwt", "stale-refresh");
            transport.setResponse(200, """
                {
                  "access_token": "brand_new_jwt",
                  "refresh_token": "brand_new_refresh",
                  "expires_in": 3600,
                  "user": {"id": "uid-resilience", "email": "fixture-f4350a17ecad@example.invalid"}
                }
                """);
            boolean success = authService.refreshActiveSession();
            assertTrue("Active refresh succeeded", success);
            assertEquals("SessionManager has new access token", "brand_new_jwt", SessionManager.getAccessToken());
            assertEquals("SessionManager has new refresh token", "brand_new_refresh", SessionManager.getRefreshToken());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    /**
     * Test 6: Explicit account linking success
     */
    private static void testExplicitAccountLinkingSuccess() throws Exception {
        System.out.println("\n--- Test 6: Explicit Account Linking Success ---");
        Path tempDir = Files.createTempDirectory("phase2-link-");
        Path dbFile = tempDir.resolve("link.db");
        Path sessionFile = tempDir.resolve("link_session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User localUser = new User("local_bob", "fixture-0f7124d50914@example.invalid", "bob_local_pwd", "2026-10-13 18:00:00");
            us.createUser(localUser);
            User bob = us.authenticateUser("local_bob", "bob_local_pwd");
            assertTrue("Bob created locally", bob != null);
            SessionManager.createSession(bob.getId());
            assertEquals("Bob initially unlinked", null, bob.getSupabaseUserId());
            assertEquals("Bob initially not cloud synced", false, bob.isCloudSynced());

            MockAuthTransport transport = new MockAuthTransport();
            String cloudUid = "bbbbbbbb-1111-2222-3333-444444444444";
            transport.setResponse(200, String.format("""
                {
                  "access_token": "bob_cloud_jwt",
                  "refresh_token": "bob_cloud_refresh",
                  "expires_in": 3600,
                  "user": {"id": "%s", "email": "fixture-57f58033a891@example.invalid"}
                }
                """, cloudUid));

            SupabaseAuthService authService = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-anon-key", transport, us
            );

            LinkResult result = authService.linkAccount(bob.getId(), "fixture-57f58033a891@example.invalid", "bob_cloud_password");
            assertTrue("LinkResult is success", result.isSuccess());
            assertEquals("LinkStatus is SUCCESS", LinkStatus.SUCCESS, result.getStatus());
            assertEquals("Linked UID returned", cloudUid, result.getSupabaseUserId());

            // Verify SQLite update
            User updatedBob = us.findById(bob.getId());
            assertEquals("SQLite supabase_user_id updated", cloudUid, updatedBob.getSupabaseUserId());
            assertEquals("SQLite cloud_synced is true", true, updatedBob.isCloudSynced());

            // Verify SessionManager received tokens
            assertEquals("SessionManager has cloud UID", cloudUid, SessionManager.getSupabaseUserId());
            assertEquals("SessionManager has access token", "bob_cloud_jwt", SessionManager.getAccessToken());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    /**
     * Test 7: Explicit account linking with invalid cloud credentials does NOT alter local account
     */
    private static void testAccountLinkingInvalidCredentialsDoesNotAlterLocal() throws Exception {
        System.out.println("\n--- Test 7: Account Linking Invalid Credentials Does Not Alter Local ---");
        Path tempDir = Files.createTempDirectory("phase2-link-invalid-");
        Path dbFile = tempDir.resolve("link_invalid.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            User localUser = new User("local_carol", "fixture-27f41b152113@example.invalid", "carol_pwd", "2026-10-13 18:00:00");
            us.createUser(localUser);
            User carol = us.authenticateUser("local_carol", "carol_pwd");

            MockAuthTransport transport = new MockAuthTransport();
            transport.setResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid credentials\"}");

            SupabaseAuthService authService = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-anon-key", transport, us
            );

            LinkResult result = authService.linkAccount(carol.getId(), "fixture-956f540e28fa@example.invalid", "wrong_password");
            assertTrue("LinkResult is failure", !result.isSuccess());
            assertEquals("Status is INVALID_CLOUD_CREDENTIALS", LinkStatus.INVALID_CLOUD_CREDENTIALS, result.getStatus());

            // Invariant: Local account remains untouched
            User afterAttempt = us.findById(carol.getId());
            assertEquals("Carol still unlinked", null, afterAttempt.getSupabaseUserId());
            assertEquals("Carol still cloud_synced=false", false, afterAttempt.isCloudSynced());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteDir(tempDir);
        }
    }

    /**
     * Test 8: Conflict Handling - Cloud account already in use by another local user
     */
    private static void testAccountLinkingConflictCloudAccountInUse() throws Exception {
        System.out.println("\n--- Test 8: Conflict Handling - Cloud Account In Use ---");
        Path tempDir = Files.createTempDirectory("phase2-conflict-cloud-");
        Path dbFile = tempDir.resolve("conflict_cloud.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            // Local User 1 (already linked)
            String sharedCloudUid = "99999999-0000-1111-2222-333333333333";
            User user1 = new User("user_one", "fixture-031e5166e236@example.invalid", "pwd1", "2026-10-13 18:00:00");
            us.createUser(user1);
            User one = us.authenticateUser("user_one", "pwd1");
            us.updateSupabaseUserId(one.getId(), sharedCloudUid);

            // Local User 2 (unlinked)
            User user2 = new User("user_two", "fixture-c1eb86956645@example.invalid", "pwd2", "2026-10-13 18:00:00");
            us.createUser(user2);
            User two = us.authenticateUser("user_two", "pwd2");

            MockAuthTransport transport = new MockAuthTransport();
            transport.setResponse(200, String.format("""
                {
                  "access_token": "token",
                  "refresh_token": "refresh",
                  "expires_in": 3600,
                  "user": {"id": "%s", "email": "fixture-0c6ed9c45ef8@example.invalid"}
                }
                """, sharedCloudUid));

            SupabaseAuthService authService = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-anon-key", transport, us
            );

            // User 2 attempts to link to the same cloud account
            LinkResult result = authService.linkAccount(two.getId(), "fixture-0c6ed9c45ef8@example.invalid", "valid_pwd");
            assertTrue("Linking rejected with conflict", !result.isSuccess());
            assertEquals("Status is CONFLICT_CLOUD_ACCOUNT_IN_USE", LinkStatus.CONFLICT_CLOUD_ACCOUNT_IN_USE, result.getStatus());

            // Invariant: User 2 was not modified
            User twoCheck = us.findById(two.getId());
            assertEquals("User 2 remains unlinked", null, twoCheck.getSupabaseUserId());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteDir(tempDir);
        }
    }

    /**
     * Test 9: Conflict Handling - Local user already linked to a different cloud account
     */
    private static void testAccountLinkingConflictLocalAccountAlreadyLinked() throws Exception {
        System.out.println("\n--- Test 9: Conflict Handling - Local Account Already Linked ---");
        Path tempDir = Files.createTempDirectory("phase2-conflict-local-");
        Path dbFile = tempDir.resolve("conflict_local.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            String originalCloudUid = "11111111-aaaa-bbbb-cccc-dddddddddddd";
            User user = new User("dan", "fixture-29f678634e6e@example.invalid", "pwd", "2026-10-13 18:00:00");
            us.createUser(user);
            User dan = us.authenticateUser("dan", "pwd");
            us.updateSupabaseUserId(dan.getId(), originalCloudUid);

            MockAuthTransport transport = new MockAuthTransport();
            String differentCloudUid = "22222222-xxxx-yyyy-zzzz-wwwwwwwwwwww";
            transport.setResponse(200, String.format("""
                {
                  "access_token": "tok2",
                  "refresh_token": "ref2",
                  "expires_in": 3600,
                  "user": {"id": "%s", "email": "fixture-b498e26a1134@example.invalid"}
                }
                """, differentCloudUid));

            SupabaseAuthService authService = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-anon-key", transport, us
            );

            // Dan attempts to link to a different cloud identity without unlinking first
            LinkResult result = authService.linkAccount(dan.getId(), "fixture-b498e26a1134@example.invalid", "pwd");
            assertTrue("Linking rejected", !result.isSuccess());
            assertEquals("Status is CONFLICT_LOCAL_ACCOUNT_ALREADY_LINKED", LinkStatus.CONFLICT_LOCAL_ACCOUNT_ALREADY_LINKED, result.getStatus());

            // Invariant: Dan's original link preserved
            User danCheck = us.findById(dan.getId());
            assertEquals("Dan still has original cloud UID", originalCloudUid, danCheck.getSupabaseUserId());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteDir(tempDir);
        }
    }

    /**
     * Test 10: Explicit Account Unlinking
     */
    private static void testAccountUnlink() throws Exception {
        System.out.println("\n--- Test 10: Explicit Account Unlink ---");
        Path tempDir = Files.createTempDirectory("phase2-unlink-");
        Path dbFile = tempDir.resolve("unlink.db");
        Path sessionFile = tempDir.resolve("unlink_session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            String uid = "33333333-4444-5555-6666-777777777777";
            User user = new User("eva", "fixture-796448e4b15e@example.invalid", "pwd", "2026-10-13 18:00:00");
            us.createUser(user);
            User eva = us.authenticateUser("eva", "pwd");
            us.updateSupabaseUserId(eva.getId(), uid);
            us.updateCloudSynced(eva.getId(), true);
            SessionManager.createSession(eva.getId(), uid, "eva-jwt", "eva-refresh");

            MockAuthTransport transport = new MockAuthTransport();
            SupabaseAuthService authService = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-anon-key", transport, us
            );

            boolean unlinked = authService.unlinkAccount(eva.getId());
            assertTrue("Unlink succeeded", unlinked);

            User afterUnlink = us.findById(eva.getId());
            assertEquals("Database supabase_user_id is null", null, afterUnlink.getSupabaseUserId());
            assertEquals("Database cloud_synced is false", false, afterUnlink.isCloudSynced());
            assertEquals("Session access token cleared", null, SessionManager.getAccessToken());
            assertEquals("Session refresh token cleared", null, SessionManager.getRefreshToken());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    /**
     * Test 11: Local Login Isolation - Ordinary local login remains completely offline & unlinked
     */
    private static void testLocalLoginIsolation() throws Exception {
        System.out.println("\n--- Test 11: Local Login Isolation ---");
        Path tempDir = Files.createTempDirectory("phase2-local-login-");
        Path dbFile = tempDir.resolve("local_login.db");
        Path sessionFile = tempDir.resolve("local_session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User user = new User("pure_local", "fixture-f2276335131e@example.invalid", "local_password_only", "2026-10-13 18:00:00");
            us.createUser(user);

            // Ordinary local login
            User authenticated = us.authenticateUser("pure_local", "local_password_only");
            assertTrue("Local authentication succeeds offline", authenticated != null);
            if (authenticated != null) {
                assertEquals("Local user has no cloud UID", null, authenticated.getSupabaseUserId());
                assertEquals("Local user is not cloud synced", false, authenticated.isCloudSynced());

                // Create local session
                SessionManager.createSession(authenticated.getId());
                User restored = SessionManager.restoreSession();
                assertTrue("Session restored", restored != null);
                assertEquals("Session manager has no access token", null, SessionManager.getAccessToken());
                assertEquals("Session manager has no cloud UID", null, SessionManager.getSupabaseUserId());
            }

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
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
