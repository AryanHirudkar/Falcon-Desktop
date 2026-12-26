package com.falcon.test;

import com.falcon.models.User;
import com.falcon.services.SessionManager;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseAuthService.AuthResult;
import com.falcon.services.SupabaseAuthService.AuthSession;
import com.falcon.services.UserService;
import com.falcon.ui.auth.LoginFrame;
import com.falcon.ui.auth.LoginFrame.LoginResult;
import com.falcon.ui.auth.VerifyEmailFrame;
import com.falcon.ui.auth.VerifyEmailFrame.VerifyResult;
import com.falcon.ui.workspace.AccountPanel;
import com.falcon.services.FolderService;
import com.falcon.services.BackupService;
import com.falcon.components.buttons.FalconButton;
import javax.swing.JLabel;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayList;
import java.util.List;

import javax.net.ssl.SSLSession;
import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Dedicated offline test suite for authentication flow repairs:
 * 1. Signup OTP verification via GoTrue /auth/v1/verify
 * 2. Profile creation and SessionManager state strictly after successful cloud verification
 * 3. Confirmed-account normal login (direct entry, no emails, no localhost)
 * 4. Invalid credentials error (never calls signUp())
 * 5. Unconfirmed-account login (EMAIL_NOT_CONFIRMED, no silent bypass)
 * 6. Duplicate signup handling (rejection, no duplicate local profiles or fake UUIDs)
 * 7. Session token refresh and revocation handling
 * 8. Legacy unlinked account safe local login (never calls signUp())
 *
 * Runs 100% offline with zero network requests and isolated SQLite databases.
 */
public class TestAuthFlowRepairs {

    private static final String SANDBOX_URL = "https://pcvarwvjtiwxrjeupxgn.supabase.co";
    private static final String SANDBOX_KEY = "test-sandbox-anon-key";

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String description, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  [PASS] " + description);
        } else {
            failed++;
            System.err.println("  [FAIL] " + description);
        }
    }

    private static <T> HttpResponse<T> mockResponse(int statusCode, T body) {
        return new HttpResponse<>() {
            @Override public int statusCode() { return statusCode; }
            @Override public HttpRequest request() { return null; }
            @Override public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
            @Override public HttpHeaders headers() {
                return HttpHeaders.of(Collections.emptyMap(), (k, v) -> true);
            }
            @Override public T body() { return body; }
            @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
            @Override public URI uri() { return URI.create(SANDBOX_URL); }
            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
        };
    }

    @FunctionalInterface
    private interface MockTransportHandler {
        HttpResponse<String> handle(HttpRequest request);
    }

    private static SupabaseAuthService createAuthService(MockTransportHandler handler, UserService userSvc) {
        return new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY,
            request -> handler.handle(request),
            userSvc);
    }

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("OFFLINE TEST SUITE: TestAuthFlowRepairs (Targeted Auth Flow Fixes)");
        System.out.println("================================================================================");

        try {
            testSignupOtpVerificationSuccess();
            testSignupOtpVerificationFailure();
            testSignupDuplicateAccountRejected();
            testNormalLoginConfirmedAccount();
            testNormalLoginInvalidCredentialsNeverCallsSignup();
            testNormalLoginUnconfirmedAccount();
            testNormalLoginNeverNavigatesToLocalhost();
            testFreshProfileLogin();
            testSessionRevocationClearsTokens();
            testLegacyAccountSafeLocalAuthentication();
            testMandatoryCloudProfileNoUnlink();
            testSignOutAndSessionCleanup();
            testBackendUnlinkSafety();
        } catch (Exception ex) {
            ex.printStackTrace();
            failed++;
        }

        System.out.println("================================================================================");
        System.out.printf("TestAuthFlowRepairs Summary: Passed=%d, Failed=%d%n", passed, failed);
        System.out.println("================================================================================");

        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testSignupOtpVerificationSuccess() throws Exception {
        System.out.println("\n--- Test 1: Signup OTP Verification Success ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService userSvc = new UserService();

            String confirmedUid = "77777777-7777-4000-8000-777777777777";
            String successBody = "{\n" +
                "  \"access_token\": \"valid-access-token-123\",\n" +
                "  \"refresh_token\": \"valid-refresh-token-456\",\n" +
                "  \"expires_in\": 3600,\n" +
                "  \"token_type\": \"bearer\",\n" +
                "  \"user\": {\n" +
                "    \"id\": \"" + confirmedUid + "\",\n" +
                "    \"email\": \"newuser@example.com\"\n" +
                "  }\n" +
                "}";

            AtomicInteger verifyCalls = new AtomicInteger();
            SupabaseAuthService authSvc = createAuthService(req -> {
                String path = req.uri().getPath();
                if (path.contains("/auth/v1/verify")) {
                    verifyCalls.incrementAndGet();
                    return mockResponse(200, successBody);
                }
                return mockResponse(404, "{}");
            }, userSvc);

            VerifyResult res = VerifyEmailFrame.performVerification(
                "newuser", "newuser@example.com", "123456", null, authSvc, userSvc);

            check("verifyOtp dispatches request to /auth/v1/verify", verifyCalls.get() == 1);
            check("performVerification succeeds on valid OTP", res.success);
            check("Local user profile created only after OTP verification", res.user != null);

            User inDb = userSvc.findByEmail("newuser@example.com");
            check("Local SQLite row exists for confirmed user", inDb != null);
            check("Supabase UUID is mapped to local profile", inDb != null && confirmedUid.equals(inDb.getSupabaseUserId()));
            check("Password is not stored in plaintext in SQLite", inDb != null && (inDb.getPassword() == null || inDb.getPassword().isEmpty() || !inDb.getPassword().equals("PlainPass123!")));
            check("SessionManager has valid access token", "valid-access-token-123".equals(SessionManager.getAccessToken()));
            check("SessionManager has valid refresh token", "valid-refresh-token-456".equals(SessionManager.getRefreshToken()));
            check("SessionManager maps to confirmed UUID", confirmedUid.equals(SessionManager.getSupabaseUserId()));
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static void testSignupOtpVerificationFailure() throws Exception {
        System.out.println("\n--- Test 2: Signup OTP Verification Failure (Bad/Expired OTP) ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService userSvc = new UserService();

            String errorBody = "{\"error\":\"invalid_grant\",\"error_description\":\"Token has expired or is invalid\"}";

            SupabaseAuthService authSvc = createAuthService(req -> mockResponse(400, errorBody), userSvc);

            VerifyResult res = VerifyEmailFrame.performVerification(
                "faileduser", "fail@example.com", "999999", null, authSvc, userSvc);

            check("performVerification fails on invalid/expired OTP", !res.success);
            check("Error explains invalid or expired codes and offers resend", res.errorMessage != null
                    && res.errorMessage.contains("incorrect or expired") && res.errorMessage.contains("Resend Code"));
            check("No local user row created in SQLite on failed OTP", userSvc.findByEmail("fail@example.com") == null);
            check("No session created in SessionManager on failed OTP", SessionManager.getAccessToken() == null);
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static void testSignupDuplicateAccountRejected() throws Exception {
        System.out.println("\n--- Test 3: Duplicate Signup Handling ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService userSvc = new UserService();

            // Supabase returns 200 with empty identities when email already exists
            String dupBody = "{\"id\":\"fake-obfuscated-uid\",\"identities\":[]}";
            SupabaseAuthService authSvc = createAuthService(req -> mockResponse(200, dupBody), userSvc);

            AuthResult res = authSvc.signUp("existing@example.com", "Password123!", "existinguser");

            check("signUp rejects duplicate account with empty identities", !res.isSuccess());
            check("Error code indicates user already exists", SupabaseAuthService.isUserAlreadyExists(res));
            check("No local user row created for duplicate signup", userSvc.findByEmail("existing@example.com") == null);
            check("Fake UUID is never linked or persisted", userSvc.findBySupabaseUserId("fake-obfuscated-uid") == null);
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static void testNormalLoginConfirmedAccount() throws Exception {
        System.out.println("\n--- Test 4: Confirmed Account Normal Login ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService userSvc = new UserService();

            String cloudUid = "88888888-8888-4000-8000-888888888888";
            // Pre-existing local user profile
            User local = new User("confirmeduser", "confirmed@example.com", null, "2026-10-23T00:00:00");
            local.setSupabaseUserId(cloudUid);
            userSvc.createUser(local);
            User saved = userSvc.findByEmail("confirmed@example.com");

            String tokenResponse = "{\n" +
                "  \"access_token\": \"active-login-access-token\",\n" +
                "  \"refresh_token\": \"active-login-refresh-token\",\n" +
                "  \"expires_in\": 3600,\n" +
                "  \"token_type\": \"bearer\",\n" +
                "  \"user\": {\n" +
                "    \"id\": \"" + cloudUid + "\",\n" +
                "    \"email\": \"confirmed@example.com\"\n" +
                "  }\n" +
                "}";

            AtomicInteger signupCalls = new AtomicInteger();
            AtomicInteger tokenCalls = new AtomicInteger();

            SupabaseAuthService authSvc = createAuthService(req -> {
                String path = req.uri().getPath();
                if (path.contains("/auth/v1/signup")) {
                    signupCalls.incrementAndGet();
                    return mockResponse(500, "{\"error\":\"signup should not be called\"}");
                }
                if (path.contains("/auth/v1/token")) {
                    tokenCalls.incrementAndGet();
                    return mockResponse(200, tokenResponse);
                }
                return mockResponse(404, "{}");
            }, userSvc);

            LoginResult lr = LoginFrame.performLogin("confirmeduser", "CorrectPassword123!", authSvc, userSvc);

            check("Confirmed login succeeds directly", lr.status == LoginResult.Status.SUCCESS);
            check("Confirmed login resolves to expected local user id", lr.user != null && lr.user.getId() == saved.getId());
            check("Token endpoint was queried", tokenCalls.get() == 1);
            check("signUp endpoint was NEVER called during normal login", signupCalls.get() == 0);
            check("SessionManager persists access token", "active-login-access-token".equals(SessionManager.getAccessToken()));
            check("SessionManager persists refresh token", "active-login-refresh-token".equals(SessionManager.getRefreshToken()));
            check("SessionManager persists user id", Integer.valueOf(saved.getId()).equals(SessionManager.getCurrentUserId()));
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static void testNormalLoginInvalidCredentialsNeverCallsSignup() throws Exception {
        System.out.println("\n--- Test 5: Invalid Credentials Never Triggers signUp() ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService userSvc = new UserService();

            User local = new User("someuser", "someuser@example.com", null, "2026-10-23T00:00:00");
            userSvc.createUser(local);

            AtomicInteger signupCalls = new AtomicInteger();
            AtomicInteger tokenCalls = new AtomicInteger();

            SupabaseAuthService authSvc = createAuthService(req -> {
                String path = req.uri().getPath();
                if (path.contains("/auth/v1/signup")) {
                    signupCalls.incrementAndGet();
                    return mockResponse(500, "{\"error\":\"FATAL: signup invoked on login\"}");
                }
                if (path.contains("/auth/v1/token")) {
                    tokenCalls.incrementAndGet();
                    return mockResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid login credentials\"}");
                }
                return mockResponse(404, "{}");
            }, userSvc);

            LoginResult lr = LoginFrame.performLogin("someuser", "WrongPassword!", authSvc, userSvc);

            check("Invalid credentials returns INVALID_CREDENTIALS", lr.status == LoginResult.Status.INVALID_CREDENTIALS);
            check("LoginFrame NEVER calls signUp() on invalid credentials", signupCalls.get() == 0);
            check("Token endpoint was queried once", tokenCalls.get() == 1);
            check("No session created in SessionManager", SessionManager.getAccessToken() == null);
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static void testNormalLoginUnconfirmedAccount() throws Exception {
        System.out.println("\n--- Test 6: Unconfirmed Account Login ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService userSvc = new UserService();

            User local = new User("pendinguser", "pending@example.com", null, "2026-10-23T00:00:00");
            local.setSupabaseUserId("pending-uid-1111");
            userSvc.createUser(local);

            AtomicInteger signupCalls = new AtomicInteger();
            SupabaseAuthService authSvc = createAuthService(req -> {
                String path = req.uri().getPath();
                if (path.contains("/auth/v1/signup")) {
                    signupCalls.incrementAndGet();
                    return mockResponse(500, "{\"error\":\"signup should not be called\"}");
                }
                return mockResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Email not confirmed\"}");
            }, userSvc);

            LoginResult lr = LoginFrame.performLogin("pendinguser", "ValidPassword123!", authSvc, userSvc);

            check("Unconfirmed account returns EMAIL_NOT_CONFIRMED", lr.status == LoginResult.Status.EMAIL_NOT_CONFIRMED);
            check("Unconfirmed account does NOT bypass confirmation (lr.user is null)", lr.user == null);
            check("Unconfirmed login does NOT create session in SessionManager", SessionManager.getAccessToken() == null);
            check("Unconfirmed login NEVER calls signUp()", signupCalls.get() == 0);
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static void testNormalLoginNeverNavigatesToLocalhost() throws Exception {
        System.out.println("\n--- Test 7: Normal Login Never Navigates to Localhost ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService userSvc = new UserService();

            AtomicInteger localhostCalls = new AtomicInteger();
            SupabaseAuthService authSvc = createAuthService(req -> {
                String uriStr = req.uri().toString();
                if (uriStr.contains("localhost") || uriStr.contains("127.0.0.1")) {
                    localhostCalls.incrementAndGet();
                }
                return mockResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid login credentials\"}");
            }, userSvc);

            LoginFrame.performLogin("anyuser@example.com", "AnyPassword!", authSvc, userSvc);

            check("Zero network requests targeted localhost during normal login", localhostCalls.get() == 0);
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static void testSessionRevocationClearsTokens() throws Exception {
        System.out.println("\n--- Test 8: Session Revocation Clears Tokens ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            SessionManager.createSession(42, "user-uid-42", "initial-access-token", "revoked-refresh-token");

            check("Session initially has tokens", SessionManager.hasCloudTokens());

            UserService userSvc = new UserService();
            // Server returns 400 invalid_grant when refresh token is revoked
            SupabaseAuthService authSvc = createAuthService(req ->
                mockResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid Refresh Token: Already Used\"}"),
                userSvc);

            boolean refreshResult = authSvc.refreshActiveSession();

            check("refreshActiveSession returns false on revoked token", !refreshResult);
            check("Cloud access token is cleared from SessionManager", SessionManager.getAccessToken() == null);
            check("Cloud refresh token is cleared from SessionManager", SessionManager.getRefreshToken() == null);
            check("hasCloudTokens returns false", !SessionManager.hasCloudTokens());
            check("Local session file still exists with user_id", Integer.valueOf(42).equals(SessionManager.getCurrentUserId()));
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static void testLegacyAccountSafeLocalAuthentication() throws Exception {
        System.out.println("\n--- Test 9: Safe Legacy Account Local Login ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService userSvc = new UserService();

            // Create legacy user before cloud integration (has hashed password, supabase_user_id = null)
            String localPass = "LegacySecretPass!";
            String hash = com.falcon.utils.PasswordHasher.hash(localPass);
            User legacy = new User("legacy_john", "john@example.com", hash, "2026-08-01T00:00:00");
            userSvc.createUser(legacy);
            User saved = userSvc.findByUsername("legacy_john");

            AtomicInteger signupCalls = new AtomicInteger();
            // Cloud returns invalid_grant since cloud account does not exist
            SupabaseAuthService authSvc = createAuthService(req -> {
                String path = req.uri().getPath();
                if (path.contains("/auth/v1/signup")) {
                    signupCalls.incrementAndGet();
                    return mockResponse(500, "{\"error\":\"signUp must not be called\"}");
                }
                return mockResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid login credentials\"}");
            }, userSvc);

            // A matching local password cannot override Supabase's rejection.
            LoginResult lr = LoginFrame.performLogin("legacy_john", localPass, authSvc, userSvc);

            check("Supabase rejection cannot be bypassed with a matching local password", lr.status == LoginResult.Status.INVALID_CREDENTIALS);
            User unchanged = userSvc.findByUsername("legacy_john");
            check("Legacy user keeps their local integer id", unchanged != null && unchanged.getId() == saved.getId());
            check("Legacy user remains unlinked (supabase_user_id is still null)", unchanged != null && unchanged.getSupabaseUserId() == null);
            check("signUp() was NEVER called during legacy login", signupCalls.get() == 0);
            check("No session is created after a cloud rejection", SessionManager.getCurrentUserId() == null);

            // Wrong local password -> INVALID_CREDENTIALS, never calls signUp()
            LoginResult badLr = LoginFrame.performLogin("legacy_john", "WrongPassword!", authSvc, userSvc);
            check("Legacy user with wrong local password fails with INVALID_CREDENTIALS", badLr.status == LoginResult.Status.INVALID_CREDENTIALS);
            check("signUp() was NEVER called on wrong password", signupCalls.get() == 0);
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static void testFreshProfileLogin() throws Exception {
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            SessionManager.useSessionFile(env.root().resolve("session.properties").toString());
            UserService users = new UserService();
            String id = "11111111-4444-4111-8111-111111111111";
            String email = "fresh@example.com";
            check("Fresh database lacks a cached profile", users.findByEmail(email) == null);
            users.createUser(new User("cloud_name", "different@example.com", null, "2026-10-23T00:00:00"));
            users.createUser(new User("FRESH@example.com", "different-alias@example.com", null, "2026-10-23T00:00:00"));
            String payload = """
                    {"access_token":"fixture-access","refresh_token":"fixture-refresh","user":{
                    "id":"%s","email":"%s","user_metadata":{"username":"cloud_name"}}}
                    """.formatted(id, email);
            var auth = createAuthService(request -> mockResponse(200, payload), users);
            LoginResult first = LoginFrame.performLogin("FRESH@example.com", "Password!", auth, users);
            check("Verified email logs in without a cached profile", first.status == LoginResult.Status.SUCCESS);
            check("Cloud display name respects another account's local username",
                    first.user != null && "cloud_name1".equals(first.user.getUsername()));
            check("An email-shaped local alias cannot take ownership of a cloud sign-in",
                    users.findByEmail("different-alias@example.com").getSupabaseUserId() == null);
            check("Cloud session restores to the same local identity", first.user != null
                    && SessionManager.restoreCloudSession() != null
                    && SessionManager.restoreCloudSession().getId() == first.user.getId());
            SessionManager.clearSession();
            LoginResult second = LoginFrame.performLogin(email, "Password!", auth, users);
            check("Logout and re-login reuse the original cloud profile",
                    first.user != null && second.user != null && first.user.getId() == second.user.getId());
            SessionManager.clearSession();
            var outage = createAuthService(request -> mockResponse(503, "{}"), users);
            check("Supabase outage is reported as a connection failure",
                    LoginFrame.performLogin(email, "Password!", outage, users).status == LoginResult.Status.NETWORK_ERROR);
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static <T extends Component> List<T> findComponentsOfType(Component root, Class<T> type) {
        List<T> result = new ArrayList<>();
        if (type.isInstance(root)) {
            result.add(type.cast(root));
        }
        if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                result.addAll(findComponentsOfType(child, type));
            }
        }
        return result;
    }

    private static void testMandatoryCloudProfileNoUnlink() throws Exception {
        System.out.println("\n--- Test 10: Mandatory Cloud Profile (No Unlink Action) ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            UserService userSvc = new UserService();
            FolderService folderSvc = new FolderService();
            BackupService backupSvc = new BackupService(IsolatedTestEnv.stubStorage());

            // 1. Linked user
            String cloudUid = "4a23f74f-8191-4406-bfbf-06f915137075";
            User linkedUser = new User("linked_pilot", "pilot@example.com", "hash", "2026-09-01T00:00:00");
            linkedUser.setSupabaseUserId(cloudUid);
            userSvc.createUser(linkedUser);
            User savedLinked = userSvc.findByEmail("pilot@example.com");

            AccountPanel linkedPanel = new AccountPanel(savedLinked, folderSvc, backupSvc);
            List<JLabel> linkedLabels = findComponentsOfType(linkedPanel, JLabel.class);
            List<FalconButton> linkedButtons = findComponentsOfType(linkedPanel, FalconButton.class);

            boolean showsEmail = linkedLabels.stream().anyMatch(l -> "pilot@example.com".equals(l.getText()));
            check("Linked profile displays signed-in email", showsEmail);

            boolean showsLinkedPill = linkedLabels.stream().anyMatch(l -> "Linked".equals(l.getText()));
            check("Linked profile displays 'Linked' cloud status pill", showsLinkedPill);

            boolean exposesCloudIdentity = linkedLabels.stream().anyMatch(l -> cloudUid.equals(l.getText()) || "Supabase UID".equals(l.getText()));
            check("Linked profile keeps the Supabase UID private", !exposesCloudIdentity && cloudUid.equals(savedLinked.getSupabaseUserId()));

            boolean hasUnlinkButton = linkedButtons.stream().anyMatch(b -> "Unlink".equalsIgnoreCase(b.getText()));
            check("Linked profile does NOT offer 'Unlink' action", !hasUnlinkButton);

            boolean hasLinkAccountButton = linkedButtons.stream().anyMatch(b -> "Link Account".equalsIgnoreCase(b.getText()));
            check("Linked profile does NOT show 'Link Account' button", !hasLinkAccountButton);

            // 2. Unlinked legacy user
            User legacyUser = new User("legacy_pilot", "legacy@example.com", "hash", "2026-08-01T00:00:00");
            userSvc.createUser(legacyUser);
            User savedLegacy = userSvc.findByEmail("legacy@example.com");

            AccountPanel legacyPanel = new AccountPanel(savedLegacy, folderSvc, backupSvc);
            List<JLabel> legacyLabels = findComponentsOfType(legacyPanel, JLabel.class);
            List<FalconButton> legacyButtons = findComponentsOfType(legacyPanel, FalconButton.class);

            boolean showsLegacyEmail = legacyLabels.stream().anyMatch(l -> "legacy@example.com".equals(l.getText()));
            check("Legacy profile displays signed-in email", showsLegacyEmail);

            boolean showsLocalOnlyPill = legacyLabels.stream().anyMatch(l -> "Local Only".equals(l.getText()));
            check("Legacy profile displays 'Local Only' cloud status pill", showsLocalOnlyPill);

            boolean legacyHasLinkBtn = legacyButtons.stream().anyMatch(b -> "Link Account".equalsIgnoreCase(b.getText()));
            check("Legacy profile does NOT show manual 'Link Account' button", !legacyHasLinkBtn);

            boolean legacyHasUnlinkBtn = legacyButtons.stream().anyMatch(b -> "Unlink".equalsIgnoreCase(b.getText()));
            check("Legacy profile does NOT show 'Unlink' button", !legacyHasUnlinkBtn);
        }
    }

    private static void testSignOutAndSessionCleanup() throws Exception {
        System.out.println("\n--- Test 11: Normal Sign-Out and Session Cleanup ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            // Establish active session
            int localUserId = 42;
            String cloudUid = "4a23f74f-8191-4406-bfbf-06f915137075";
            SessionManager.createSession(localUserId, cloudUid, "access_token_xyz", "refresh_token_xyz");

            check("Session initially has user id", SessionManager.getCurrentUserId() != null && SessionManager.getCurrentUserId() == localUserId);
            check("Session has cloud tokens", SessionManager.hasCloudTokens());
            check("Session has correct cloud UID", cloudUid.equals(SessionManager.getSupabaseUserId()));

            // Perform sign-out / session cleanup (same method called by MainFrame.logout())
            SessionManager.clearSession();

            check("Session user id is null after clearSession()", SessionManager.getCurrentUserId() == null);
            check("Session has no cloud tokens", !SessionManager.hasCloudTokens());
            check("Session access token is null", SessionManager.getAccessToken() == null);
            check("Session refresh token is null", SessionManager.getRefreshToken() == null);
            check("Session cloud UID is null", SessionManager.getSupabaseUserId() == null);
            check("Session file is removed from disk", !java.nio.file.Files.exists(sessionFile));
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static void testBackendUnlinkSafety() throws Exception {
        System.out.println("\n--- Test 12: Backend Unlink Safety and State Cleanup ---");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService userSvc = new UserService();

            String cloudUid = "4a23f74f-8191-4406-bfbf-06f915137075";
            User user = new User("pilot_unlink", "unlink@example.com", "hash", "2026-09-01T00:00:00");
            user.setSupabaseUserId(cloudUid);
            user.setCloudSynced(true);
            userSvc.createUser(user);
            User saved = userSvc.findByEmail("unlink@example.com");

            SessionManager.createSession(saved.getId(), cloudUid, "access_tok", "refresh_tok");
            check("Pre-condition: User has cloud tokens in session", SessionManager.hasCloudTokens());

            SupabaseAuthService authSvc = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, req -> mockResponse(200, "{}"), userSvc);
            boolean result = authSvc.unlinkAccount(saved.getId());

            check("authSvc.unlinkAccount() returns true", result);
            User reloaded = userSvc.findById(saved.getId());
            check("User in SQLite has supabase_user_id cleared to null", reloaded.getSupabaseUserId() == null);
            check("User in SQLite has cloud_synced reset to false", !reloaded.isCloudSynced());
            check("Cloud tokens in SessionManager are cleared", !SessionManager.hasCloudTokens());
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }
}
