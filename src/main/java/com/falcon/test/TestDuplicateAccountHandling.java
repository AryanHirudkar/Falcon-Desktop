package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.User;
import com.falcon.services.SessionManager;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseAuthService.AuthResult;
import com.falcon.services.SupabaseAuthService.AuthTransport;
import com.falcon.services.UserService;
import com.falcon.ui.auth.LoginFrame;
import com.falcon.ui.auth.LoginFrame.LoginResult;
import com.falcon.ui.auth.VerifyEmailFrame;
import com.falcon.ui.auth.VerifyEmailFrame.VerifyResult;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import javax.net.ssl.SSLSession;

/**
 * Offline regression tests for the Supabase "hidden existing account" sign-up response
 * (HTTP 2xx with an empty identities array) and for legacy-account linking safety.
 *
 * Exercises the real VerifyEmailFrame.performCloudRegistration and LoginFrame.performLogin
 * code paths against an isolated SQLite database and an isolated session file.
 * No live network: every request goes through a mock transport, and SupabaseAuthService still
 * validates each request URI against SandboxTargetPolicy before the mock is invoked.
 */
public class TestDuplicateAccountHandling {

    private static final String SANDBOX_URL = "https://pcvarwvjtiwxrjeupxgn.supabase.co";
    private static final String SANDBOX_KEY = "mock-sandbox-anon-key";
    private static final String FAKE_UID = "ffffffff-0000-4000-8000-00000000dead";

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String desc, boolean condition) {
        if (condition) {
            System.out.println("  [PASS] " + desc);
            passed++;
        } else {
            System.err.println("  [FAIL] " + desc);
            failed++;
        }
    }

    // ------------------------------------------------------------------ mock plumbing

    private static HttpResponse<String> resp(int code, String body) {
        return new HttpResponse<>() {
            @Override public int statusCode() { return code; }
            @Override public String body() { return body; }
            @Override public HttpRequest request() { return null; }
            @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
            @Override public URI uri() { return URI.create(SANDBOX_URL); }
            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
            @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        };
    }

    private static String jwt(long exp) {
        String h = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"HS256\"}".getBytes());
        String p = Base64.getUrlEncoder().withoutPadding().encodeToString(("{\"exp\":" + exp + "}").getBytes());
        return h + "." + p + ".sig";
    }

    private static long inOneHour() { return System.currentTimeMillis() / 1000 + 3600; }

    /** Obfuscated user returned by Supabase for a duplicate sign-up while confirmation is ON. */
    private static String obfuscatedDuplicateBody(String email) {
        return "{\"id\":\"" + FAKE_UID + "\",\"aud\":\"authenticated\",\"role\":\"\",\"email\":\"" + email + "\","
            + "\"phone\":\"\",\"confirmation_sent_at\":\"2026-10-21T08:00:00Z\","
            + "\"app_metadata\":{\"provider\":\"email\",\"providers\":[\"email\"]},"
            + "\"user_metadata\":{},\"identities\":[],"
            + "\"created_at\":\"2026-10-21T08:00:00Z\",\"updated_at\":\"2026-10-21T08:00:00Z\",\"is_anonymous\":false}";
    }

    /** Genuine new user while confirmation is ON (no session tokens, non-empty identities). */
    private static String genuineConfirmPendingBody(String uid, String email) {
        return "{\"id\":\"" + uid + "\",\"aud\":\"authenticated\",\"email\":\"" + email + "\","
            + "\"confirmation_sent_at\":\"2026-10-21T08:00:00Z\","
            + "\"identities\":[{\"identity_id\":\"11111111-1111-4111-8111-111111111111\",\"id\":\"" + uid + "\","
            + "\"user_id\":\"" + uid + "\",\"identity_data\":{\"email\":\"" + email + "\",\"sub\":\"" + uid + "\"},"
            + "\"provider\":\"email\"}]}";
    }

    /** Genuine new user while confirmation is OFF (session issued, user nested). */
    private static String genuineAutoConfirmBody(String uid, String email) {
        return "{\"access_token\":\"" + jwt(inOneHour()) + "\",\"token_type\":\"bearer\",\"expires_in\":3600,"
            + "\"refresh_token\":\"mock-refresh-" + uid.substring(0, 8) + "\","
            + "\"user\":{\"id\":\"" + uid + "\",\"email\":\"" + email + "\","
            + "\"identities\":[{\"id\":\"" + uid + "\",\"user_id\":\"" + uid + "\",\"provider\":\"email\"}]}}";
    }

    private static String signInOkBody(String uid, String email) {
        return "{\"access_token\":\"" + jwt(inOneHour()) + "\",\"token_type\":\"bearer\",\"expires_in\":3600,"
            + "\"refresh_token\":\"mock-refresh-signin\","
            + "\"user\":{\"id\":\"" + uid + "\",\"email\":\"" + email + "\"}}";
    }

    private static final String INVALID_GRANT =
        "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid login credentials\"}";
    private static final String DUPLICATE_422 =
        "{\"code\":422,\"error_code\":\"user_already_exists\",\"msg\":\"User already registered\"}";

    /** Mock transport that routes by endpoint and counts calls per endpoint. */
    private static final class Router implements AuthTransport {
        final AtomicInteger signupCalls = new AtomicInteger();
        final AtomicInteger tokenCalls = new AtomicInteger();
        final Function<HttpRequest, HttpResponse<String>> signup;
        final Function<HttpRequest, HttpResponse<String>> token;

        Router(Function<HttpRequest, HttpResponse<String>> signup,
               Function<HttpRequest, HttpResponse<String>> token) {
            this.signup = signup;
            this.token = token;
        }

        @Override
        public HttpResponse<String> send(HttpRequest req) throws IOException {
            String path = req.uri().getPath();
            if (path.endsWith("/auth/v1/signup")) {
                signupCalls.incrementAndGet();
                if (signup == null) throw new IOException("unexpected signup call");
                HttpResponse<String> r = signup.apply(req);
                if (r == null) throw new IOException("simulated network failure");
                return r;
            }
            if (path.endsWith("/auth/v1/token")) {
                tokenCalls.incrementAndGet();
                if (token == null) throw new IOException("unexpected token call");
                HttpResponse<String> r = token.apply(req);
                if (r == null) throw new IOException("simulated network failure");
                return r;
            }
            return resp(404, "{}");
        }
    }

    private static SupabaseAuthService auth(Router r, UserService us) {
        return new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, r, us);
    }

    // ------------------------------------------------------------------ DB helpers

    private static int count(String sql, Object... params) throws Exception {
        try (Connection c = DatabaseManager.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) ps.setObject(i + 1, params[i]);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : -1; }
        }
    }

    private static String supabaseIdOf(int userId) throws Exception {
        try (Connection c = DatabaseManager.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT supabase_user_id FROM users WHERE id = ?")) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : "<missing>"; }
        }
    }

    private static int cloudSyncedOf(int userId) throws Exception {
        try (Connection c = DatabaseManager.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT cloud_synced FROM users WHERE id = ?")) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : -1; }
        }
    }

    private static void addFolder(int userId, String path) throws Exception {
        try (Connection c = DatabaseManager.getConnection();
             PreparedStatement ps = c.prepareStatement(
                 "INSERT INTO folders (user_id, folder_name, folder_path, created_at) VALUES (?, ?, ?, ?)")) {
            ps.setInt(1, userId);
            ps.setString(2, "docs");
            ps.setString(3, path);
            ps.setString(4, "2026-10-21 08:00:00");
            ps.executeUpdate();
        }
    }

    private static boolean noCloudTokensInSession() {
        return SessionManager.getAccessToken() == null && SessionManager.getRefreshToken() == null;
    }

    // ------------------------------------------------------------------ tests

    public static void main(String[] args) {
        System.out.println("=== Starting TestDuplicateAccountHandling ===");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("dup-session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService us = new UserService();

            // ------------------------------------------------------------------ Part 1
            System.out.println("\n--- Part 1: hasEmptyIdentities() detection ---");
            check("Detects \"identities\":[]", SupabaseAuthService.hasEmptyIdentities("{\"identities\":[]}"));
            check("Detects whitespace variant \"identities\" : [ ]",
                SupabaseAuthService.hasEmptyIdentities("{\"identities\" : [ \n ]}"));
            check("Non-empty identities is NOT treated as empty",
                !SupabaseAuthService.hasEmptyIdentities(genuineConfirmPendingBody("a1", "fixture-2f0cadd212d8@example.invalid")));
            check("Missing identities key is NOT treated as empty",
                !SupabaseAuthService.hasEmptyIdentities("{\"id\":\"abc\",\"email\":\"fixture-2f0cadd212d8@example.invalid\"}"));
            check("Null body is NOT treated as empty", !SupabaseAuthService.hasEmptyIdentities(null));
            check("Nested non-empty identities inside autoconfirm user is NOT empty",
                !SupabaseAuthService.hasEmptyIdentities(genuineAutoConfirmBody("b2b2b2b2-0000-4000-8000-000000000002", "fixture-6b7f1a71f837@example.invalid")));

            // ------------------------------------------------------------------ Part 2
            System.out.println("\n--- Part 2: signUp() response classification ---");
            {
                Router r = new Router(req -> resp(200, obfuscatedDuplicateBody("fixture-20f589960f0a@example.invalid")), null);
                AuthResult res = auth(r, us).signUp("fixture-20f589960f0a@example.invalid", "Secret123", "dup");
                check("HTTP 200 + empty identities -> NOT success", !res.isSuccess());
                check("HTTP 200 + empty identities -> classified as existing account", SupabaseAuthService.isUserAlreadyExists(res));
                check("HTTP 200 + empty identities -> no session/UUID exposed to callers", res.getSession() == null);
                check("Error code is user_already_exists", SupabaseAuthService.USER_ALREADY_EXISTS_CODE.equals(res.getErrorCode()));
            }
            {
                Router r = new Router(req -> resp(422, DUPLICATE_422), null);
                AuthResult res = auth(r, us).signUp("fixture-20f589960f0a@example.invalid", "Secret123", "dup");
                check("HTTP 422 user_already_exists (confirmation OFF) -> existing account", SupabaseAuthService.isUserAlreadyExists(res));
            }
            {
                String uid = "c3c3c3c3-0000-4000-8000-000000000003";
                Router r = new Router(req -> resp(200, genuineConfirmPendingBody(uid, "fixture-f619e87c6fc3@example.invalid")), null);
                AuthResult res = auth(r, us).signUp("fixture-f619e87c6fc3@example.invalid", "Secret123", "newbie");
                check("Genuine new user (confirmation ON) -> success", res.isSuccess());
                check("Genuine new user (confirmation ON) -> real UUID returned",
                    res.getSession() != null && uid.equals(res.getSession().getUser().getId()));
                check("Genuine new user (confirmation ON) -> no access token yet",
                    res.getSession() != null && res.getSession().getAccessToken() == null);
            }
            {
                String uid = "d4d4d4d4-0000-4000-8000-000000000004";
                Router r = new Router(req -> resp(200, genuineAutoConfirmBody(uid, "fixture-488de901207a@example.invalid")), null);
                AuthResult res = auth(r, us).signUp("fixture-488de901207a@example.invalid", "Secret123", "auto");
                check("Genuine new user (confirmation OFF) -> success with tokens",
                    res.isSuccess() && res.getSession().getAccessToken() != null && uid.equals(res.getSession().getUser().getId()));
            }

            // ------------------------------------------------------------------ Part 3
            System.out.println("\n--- Part 3: Registration (VerifyEmailFrame.performCloudRegistration) ---");
            {
                int before = count("SELECT COUNT(*) FROM users");
                Router r = new Router(req -> resp(200, obfuscatedDuplicateBody("fixture-0b1a00ff8158@example.invalid")), null);
                VerifyResult vr = VerifyEmailFrame.performCloudRegistration("takenuser", "fixture-0b1a00ff8158@example.invalid", "Secret123", auth(r, us), us);
                check("Duplicate registration (200 + empty identities) is rejected", !vr.success);
                check("Rejection message tells the user to sign in instead",
                    com.falcon.ui.UserErrors.ACCOUNT_EXISTS.equals(vr.errorMessage));
                check("No local user row created for the duplicate email", count("SELECT COUNT(*) FROM users WHERE LOWER(email)=LOWER(?)", "fixture-0b1a00ff8158@example.invalid") == 0);
                check("Fake Supabase UUID was NOT persisted anywhere", count("SELECT COUNT(*) FROM users WHERE supabase_user_id = ?", FAKE_UID) == 0);
                check("Total user count unchanged", count("SELECT COUNT(*) FROM users") == before);
                check("No cloud tokens written to session", noCloudTokensInSession());
            }
            {
                int before = count("SELECT COUNT(*) FROM users");
                Router r = new Router(req -> resp(422, DUPLICATE_422), null);
                VerifyResult vr = VerifyEmailFrame.performCloudRegistration("taken422", "fixture-37ce8f71a0e3@example.invalid", "Secret123", auth(r, us), us);
                check("Duplicate registration (HTTP 422) is rejected with no local row",
                    !vr.success && count("SELECT COUNT(*) FROM users") == before);
            }
            {
                String uid = "e5e5e5e5-0000-4000-8000-000000000005";
                Router r = new Router(req -> resp(200, genuineConfirmPendingBody(uid, "fixture-7f6d2d9aafb6@example.invalid")), null);
                VerifyResult vr = VerifyEmailFrame.performCloudRegistration("freshuser", "fixture-7f6d2d9aafb6@example.invalid", "Secret123", auth(r, us), us);
                User created = us.findByEmail("fixture-7f6d2d9aafb6@example.invalid");
                check("Genuine registration succeeds and flags confirmation required", vr.success && vr.emailConfirmationRequired);
                check("Genuine registration stores the real UUID with an integer id",
                    created != null && created.getId() > 0 && uid.equals(created.getSupabaseUserId()));
                check("Genuine registration leaves cloud_synced = 0", created != null && cloudSyncedOf(created.getId()) == 0);
                check("Confirmation-pending registration writes no cloud tokens", noCloudTokensInSession());

                // Same real UUID returned again for a different email -> must not attach to a second local row
                int before = count("SELECT COUNT(*) FROM users");
                Router r2 = new Router(req -> resp(200, genuineConfirmPendingBody(uid, "fixture-18ae18f264c2@example.invalid")), null);
                VerifyResult vr2 = VerifyEmailFrame.performCloudRegistration("otheruser", "fixture-18ae18f264c2@example.invalid", "Secret123", auth(r2, us), us);
                check("UUID already owned by a local user is never attached to a new local row",
                    !vr2.success && count("SELECT COUNT(*) FROM users") == before
                        && count("SELECT COUNT(*) FROM users WHERE supabase_user_id = ?", uid) == 1);
            }
            {
                int before = count("SELECT COUNT(*) FROM users");
                Router r = new Router(req -> null, null); // network failure
                VerifyResult vr = VerifyEmailFrame.performCloudRegistration("netuser", "fixture-633b01303900@example.invalid", "Secret123", auth(r, us), us);
                check("Network failure during registration creates no local row",
                    !vr.success && count("SELECT COUNT(*) FROM users") == before);
            }

            // ------------------------------------------------------------------ Part 4
            System.out.println("\n--- Part 4: Safe legacy account login (LoginFrame.performLogin) ---");
            // Legacy local users created exactly like pre-Phase-1 users (password 'test-password', no UUID)
            int legacyA = env.createUser("legacya", "fixture-5bb51463ab77@example.invalid");
            addFolder(legacyA, env.root().resolve("legacyA-docs").toString());
            int foldersA = count("SELECT COUNT(*) FROM folders WHERE user_id = ?", legacyA);

            {
                // A matching local password cannot bypass Supabase's rejection.
                Router r = new Router(null, req -> resp(400, INVALID_GRANT));
                LoginResult lr = LoginFrame.performLogin("legacya", "test-password", auth(r, us), us);
                check("Legacy user with valid local password is rejected by cloud-only login", lr.status == LoginResult.Status.INVALID_CREDENTIALS);
                check("Legacy user remains unlinked (supabase_user_id still NULL)", supabaseIdOf(legacyA) == null);
                check("Fake UUID was NOT linked to the legacy user", count("SELECT COUNT(*) FROM users WHERE supabase_user_id = ?", FAKE_UID) == 0);
                check("Legacy user's local integer id unchanged", us.findById(legacyA) != null && us.findById(legacyA).getId() == legacyA);
                check("Legacy user's folder foreign keys untouched", count("SELECT COUNT(*) FROM folders WHERE user_id = ?", legacyA) == foldersA);
                check("No cloud tokens written to session for unlinked local login", noCloudTokensInSession());
                check("LoginFrame NEVER calls signUp() during normal login", r.signupCalls.get() == 0);
            }
            {
                // Wrong local password -> INVALID_CREDENTIALS, never calls signUp()
                Router r = new Router(null, req -> resp(400, INVALID_GRANT));
                LoginResult lr = LoginFrame.performLogin("legacya", "WrongPass1", auth(r, us), us);
                check("Legacy + wrong local password -> INVALID_CREDENTIALS", lr.status == LoginResult.Status.INVALID_CREDENTIALS);
                check("Wrong local password never triggers cloud sign-up", r.signupCalls.get() == 0);
                check("Wrong local password leaves user unlinked", supabaseIdOf(legacyA) == null);
            }
            {
                // Explicit account linking: linking requires explicit credentials via linkAccount()
                String uid = "f6f6f6f6-0000-4000-8000-000000000006";
                Router r = new Router(null, req -> resp(200, signInOkBody(uid, "fixture-5bb51463ab77@example.invalid")));
                SupabaseAuthService.LinkResult linkRes = auth(r, us).linkAccount(legacyA, "fixture-5bb51463ab77@example.invalid", "test-password");
                check("Explicit link succeeds via linkAccount()", linkRes.isSuccess());
                check("Legacy user now linked to the real UUID", uid.equals(supabaseIdOf(legacyA)));
                check("Linked legacy user keeps the same integer id", us.findById(legacyA) != null && us.findById(legacyA).getId() == legacyA);
                check("Linked legacy user's folders still reference the same id",
                    count("SELECT COUNT(*) FROM folders WHERE user_id = ?", legacyA) == foldersA);
                check("Explicit linking sets cloud_synced", cloudSyncedOf(legacyA) == 1);
                check("Session stores the linked user's local id and UUID",
                    uid.equals(SessionManager.getSupabaseUserId()) && SessionManager.getAccessToken() != null);
            }

            // ------------------------------------------------------------------ Part 5
            System.out.println("\n--- Part 5: Repeat sign-in creates no duplicate identities ---");
            {
                String uid = supabaseIdOf(legacyA);
                int usersBefore = count("SELECT COUNT(*) FROM users");
                Router r = new Router(null, req -> resp(200, signInOkBody(uid, "fixture-5bb51463ab77@example.invalid")));
                LoginResult first = LoginFrame.performLogin("legacya", "test-password", auth(r, us), us);
                LoginResult second = LoginFrame.performLogin("legacya", "test-password", auth(r, us), us);
                check("Linked user signs in successfully twice",
                    first.status == LoginResult.Status.SUCCESS && second.status == LoginResult.Status.SUCCESS);
                check("Both sign-ins resolve to the same local id",
                    first.user.getId() == legacyA && second.user.getId() == legacyA);
                check("Linked sign-in never calls sign-up", r.signupCalls.get() == 0);
                check("No new local rows created", count("SELECT COUNT(*) FROM users") == usersBefore);
                check("UUID owned by exactly one local row", count("SELECT COUNT(*) FROM users WHERE supabase_user_id = ?", uid) == 1);
            }
            {
                // Email-based sign-in where the cloud UUID is already cached locally -> reuse row
                String uid = supabaseIdOf(legacyA);
                int usersBefore = count("SELECT COUNT(*) FROM users");
                Router r = new Router(null, req -> resp(200, signInOkBody(uid, "fixture-5bb51463ab77@example.invalid")));
                LoginResult lr = LoginFrame.performLogin("fixture-5bb51463ab77@example.invalid", "test-password", auth(r, us), us);
                check("Email sign-in reuses the existing local row (no duplicate)",
                    lr.status == LoginResult.Status.SUCCESS && lr.user.getId() == legacyA
                        && count("SELECT COUNT(*) FROM users") == usersBefore);
            }
            {
                // Linked user, cloud returns a different UUID -> conflict, link unchanged
                String uid = supabaseIdOf(legacyA);
                Router r = new Router(null, req -> resp(200, signInOkBody("99999999-0000-4000-8000-000000000099", "fixture-5bb51463ab77@example.invalid")));
                LoginResult lr = LoginFrame.performLogin("legacya", "test-password", auth(r, us), us);
                check("Mismatched cloud UUID for a linked user -> CONFLICT and link unchanged",
                    lr.status == LoginResult.Status.CONFLICT && uid.equals(supabaseIdOf(legacyA)));
            }

            // ------------------------------------------------------------------ Part 6
            System.out.println("\n--- Part 6: Sandbox guard still applies to mocked transports ---");
            {
                boolean blocked = false;
                try {
                    new SupabaseAuthService("https://djahxdpgwohitvnwsvyp.supabase.co", SANDBOX_KEY,
                        new Router(req -> resp(200, "{}"), null), us);
                } catch (SecurityException e) {
                    blocked = true;
                }
                check("Constructing auth service with the production URL is refused", blocked);
            }

            SessionManager.resetToDefaultSessionFile();
        } catch (Exception e) {
            e.printStackTrace();
            failed++;
        }

        System.out.println("\n=== TestDuplicateAccountHandling Summary ===");
        System.out.println("Passed: " + passed + " | Failed: " + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
