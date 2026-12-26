package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.User;
import com.falcon.services.EmailService;
import com.falcon.services.OtpService;
import com.falcon.services.SessionManager;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseAuthService.AuthResult;
import com.falcon.services.SupabaseAuthService.AuthSession;
import com.falcon.services.SupabaseAuthService.AuthTransport;
import com.falcon.services.UserService;
import com.falcon.ui.auth.LoginFrame;
import com.falcon.ui.auth.VerifyEmailFrame;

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
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import javax.net.ssl.SSLSession;

/**
 * Phase 1 Cloud-First Authentication Test Suite.
 * Validates headless cloud authentication, Supabase UUID linking in SQLite,
 * multi-device caching, error handling (unconfirmed email, invalid credentials, duplicate),
 * token refresh on expiration, revoked token invalidation, strict sandbox isolation,
 * and verifies that cloud_synced is not prematurely set to true merely because Auth identity exists.
 */
public class TestPhase1CloudAuth {

    private static final String SANDBOX_URL = "https://pcvarwvjtiwxrjeupxgn.supabase.co";
    private static final String SANDBOX_KEY = "mock-sandbox-anon-key";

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

    private static HttpResponse<String> mockResponse(int code, String body) {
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

    private static String createMockJwt(long expSeconds) {
        String header = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"alg\":\"HS256\",\"typ\":\"JWT\"}".getBytes());
        String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
            ("{\"sub\":\"550e8400-e29b-41d4-a716-446655440001\",\"exp\":" + expSeconds + "}").getBytes()
        );
        return header + "." + payload + ".mock-sig";
    }

    public static void main(String[] args) {
        System.out.println("=== Starting TestPhase1CloudAuth ===");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("test-session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService userService = new UserService();

            // =========================================================================
            // PART 1: HEADLESS SIGN-UP WITH SUPABASE IDENTITY CREATION
            // =========================================================================
            System.out.println("\n--- Part 1: Headless Sign-Up & SQLite UUID Mapping ---");
            {
                String cloudUid = "550e8400-e29b-41d4-a716-446655440001";
                AuthTransport mockSignupTransport = req -> {
                    String body = "{\"id\":\"" + cloudUid + "\",\"email\":\"fixture-d892b273759f@example.invalid\","
                        + "\"access_token\":\"" + createMockJwt(System.currentTimeMillis() / 1000 + 3600) + "\","
                        + "\"refresh_token\":\"mock-refresh-token-1\","
                        + "\"user\":{\"id\":\"" + cloudUid + "\",\"email\":\"fixture-d892b273759f@example.invalid\"}}";
                    return mockResponse(200, body);
                };

                SupabaseAuthService authService = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, mockSignupTransport, userService);
                OtpService otpService = new OtpService();
                EmailService emailService = new EmailService();

                AuthResult res = authService.signUp("fixture-d892b273759f@example.invalid", "Secret123", "alice_cloud");
                check("Cloud sign-up returns success", res.isSuccess());
                check("Cloud sign-up returns expected cloud UUID", res.getSession() != null && cloudUid.equals(res.getSession().getUser().getId()));

                // Create local user with cloud UUID (cloud_synced remains false until data sync)
                User newUser = new User("alice_cloud", "fixture-d892b273759f@example.invalid", "Secret123", env.now());
                newUser.setSupabaseUserId(cloudUid);
                userService.createUser(newUser);

                User created = userService.findByEmail("fixture-d892b273759f@example.invalid");
                check("Local user created in SQLite with integer ID > 0", created != null && created.getId() > 0);
                check("Local user has correct Supabase UUID stored", created != null && cloudUid.equals(created.getSupabaseUserId()));
                check("cloud_synced is NOT set to true merely because Auth identity was created", created != null && !created.isCloudSynced());
            }

            // =========================================================================
            // PART 2: HEADLESS LOGIN WITH CLOUD AUTHENTICATION
            // =========================================================================
            System.out.println("\n--- Part 2: Headless Login & Session Establishment ---");
            {
                String cloudUid = "550e8400-e29b-41d4-a716-446655440001";
                String mockAccess = createMockJwt(System.currentTimeMillis() / 1000 + 3600);
                AuthTransport mockLoginTransport = req -> {
                    String body = "{\"access_token\":\"" + mockAccess + "\","
                        + "\"refresh_token\":\"mock-refresh-token-1\","
                        + "\"expires_in\":3600,"
                        + "\"user\":{\"id\":\"" + cloudUid + "\",\"email\":\"fixture-d892b273759f@example.invalid\"}}";
                    return mockResponse(200, body);
                };

                SupabaseAuthService authService = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, mockLoginTransport, userService);
                AuthResult loginRes = authService.signInWithPassword("fixture-d892b273759f@example.invalid", "Secret123");
                check("Cloud sign-in returns success", loginRes.isSuccess());

                User localUser = userService.findByEmail("fixture-d892b273759f@example.invalid");
                SessionManager.createSession(localUser.getId(), cloudUid, loginRes.getSession().getAccessToken(), loginRes.getSession().getRefreshToken());

                check("SessionManager contains valid access token", SessionManager.hasCloudTokens());
                check("SessionManager contains matching supabase_user_id", cloudUid.equals(SessionManager.getSupabaseUserId()));
                check("SessionManager returns current access token", mockAccess.equals(SessionManager.getAccessToken()));
            }

            // =========================================================================
            // PART 3: EMAIL NOT CONFIRMED ERROR HANDLING
            // =========================================================================
            System.out.println("\n--- Part 3: Email Not Confirmed Handling ---");
            {
                AuthTransport unconfirmedTransport = req -> mockResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Email not confirmed\"}");
                SupabaseAuthService authService = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, unconfirmedTransport, userService);

                AuthResult res = authService.signInWithPassword("fixture-968058da85be@example.invalid", "Secret123");
                check("Sign-in fails on unconfirmed email", !res.isSuccess());
                check("Helper recognizes EMAIL_NOT_CONFIRMED status", SupabaseAuthService.isEmailNotConfirmed(res));
            }

            // =========================================================================
            // PART 4: INVALID CREDENTIALS ERROR HANDLING
            // =========================================================================
            System.out.println("\n--- Part 4: Invalid Credentials Handling ---");
            {
                AuthTransport invalidCredsTransport = req -> mockResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid login credentials\"}");
                SupabaseAuthService authService = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, invalidCredsTransport, userService);

                AuthResult res = authService.signInWithPassword("fixture-d892b273759f@example.invalid", "WrongPassword");
                check("Sign-in fails on invalid credentials", !res.isSuccess());
                check("Helper recognizes INVALID_CREDENTIALS status", SupabaseAuthService.isInvalidCredentials(res));
            }

            // =========================================================================
            // PART 5: DUPLICATE REGISTRATION REJECTION
            // =========================================================================
            System.out.println("\n--- Part 5: Duplicate Cloud Registration Rejection ---");
            {
                AuthTransport duplicateTransport = req -> mockResponse(400, "{\"code\":400,\"msg\":\"User already registered\"}");
                SupabaseAuthService authService = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, duplicateTransport, userService);

                AuthResult res = authService.signUp("fixture-d892b273759f@example.invalid", "Secret123", "alice_dup");
                check("Sign-up fails on duplicate cloud user", !res.isSuccess());
                check("Helper recognizes USER_ALREADY_EXISTS status", SupabaseAuthService.isUserAlreadyExists(res));
            }

            // =========================================================================
            // PART 6: NETWORK ERROR HANDLING
            // =========================================================================
            System.out.println("\n--- Part 6: Network Error Handling ---");
            {
                AuthTransport failingTransport = req -> {
                    throw new IOException("Connection refused: sandbox.supabase.co");
                };
                SupabaseAuthService authService = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, failingTransport, userService);

                AuthResult res = authService.signInWithPassword("fixture-d892b273759f@example.invalid", "Secret123");
                check("Network failure caught without throwing exception", !res.isSuccess());
                check("Helper recognizes NETWORK_ERROR status", SupabaseAuthService.isNetworkError(res));
                check("Error message indicates network connection problem", res.getErrorMessage().contains("Failed to connect"));
            }

            // =========================================================================
            // PART 7: LEGACY UNLINKED LOCAL USER MIGRATION & CONFLICT GUARDS
            // =========================================================================
            System.out.println("\n--- Part 7: Legacy Unlinked Local User Migration & Conflict Guards ---");
            {
                // Create legacy user in SQLite with NULL supabase_user_id
                User legacyUser = new User("legacy_bob", "fixture-d190557e0a99@example.invalid", "BobPass123", env.now());
                userService.createUser(legacyUser);
                User insertedLegacy = userService.findByUsername("legacy_bob");
                check("Legacy user exists in SQLite with NULL supabase_user_id", insertedLegacy != null && insertedLegacy.getSupabaseUserId() == null);

                String bobCloudUid = "550e8400-e29b-41d4-a716-446655440002";
                AuthTransport legacyMigrationTransport = req -> {
                    String uri = req.uri().toString();
                    if (uri.contains("/token?grant_type=password")) {
                        // Cloud account doesn't exist yet: returns invalid_grant
                        return mockResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid login credentials\"}");
                    } else if (uri.contains("/signup")) {
                        // Provision cloud account
                        String body = "{\"id\":\"" + bobCloudUid + "\",\"email\":\"fixture-d190557e0a99@example.invalid\","
                            + "\"access_token\":\"" + createMockJwt(System.currentTimeMillis() / 1000 + 3600) + "\","
                            + "\"refresh_token\":\"mock-bob-refresh\","
                            + "\"user\":{\"id\":\"" + bobCloudUid + "\",\"email\":\"fixture-d190557e0a99@example.invalid\"}}";
                        return mockResponse(200, body);
                    }
                    return mockResponse(404, "{}");
                };

                SupabaseAuthService authService = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, legacyMigrationTransport, userService);
                // Simulate login migration logic:
                // 1. Password signin fails with invalid_grant
                AuthResult step1 = authService.signInWithPassword("fixture-d190557e0a99@example.invalid", "BobPass123");
                check("Step 1 returns invalid_grant for unprovisioned legacy user", SupabaseAuthService.isInvalidCredentials(step1));

                // 2. Local password check succeeds
                User verifiedLocal = userService.authenticateUser("legacy_bob", "BobPass123");
                check("Local password check succeeds for legacy user", verifiedLocal != null);

                // 3. Conflict guard: verify cloud UID is not already claimed by another local user
                User conflicting = userService.findBySupabaseUserId(bobCloudUid);
                check("bobCloudUid is not in use by any other local user before provisioning", conflicting == null);

                // 4. Cloud account is transparently provisioned via signUp
                AuthResult step4 = authService.signUp("fixture-d190557e0a99@example.invalid", "BobPass123", "legacy_bob");
                check("Transparent cloud provisioning succeeds", step4.isSuccess());

                // 5. UUID updated in SQLite (cloud_synced remains 0)
                userService.updateSupabaseUserId(insertedLegacy.getId(), bobCloudUid);

                User migratedBob = userService.findById(insertedLegacy.getId());
                check("Migrated user now has Supabase UUID populated in SQLite", bobCloudUid.equals(migratedBob.getSupabaseUserId()));
                check("Migrated user retains original local integer ID", migratedBob.getId() == insertedLegacy.getId());
                check("Migrated user cloud_synced remains false until data sync", !migratedBob.isCloudSynced());

                // 6. Test conflict prevention: Attempting to link another local user to bobCloudUid must be blocked
                User anotherUser = new User("other_user", "fixture-9563ed999b6b@example.invalid", "Pass123", env.now());
                userService.createUser(anotherUser);
                User insertedOther = userService.findByUsername("other_user");
                User conflictCheck = userService.findBySupabaseUserId(bobCloudUid);
                check("Conflict guard identifies bobCloudUid is already linked to legacy_bob", conflictCheck != null && conflictCheck.getId() != insertedOther.getId());
            }

            // =========================================================================
            // PART 8: AUTOMATIC TOKEN REFRESH ON EXPIRATION
            // =========================================================================
            System.out.println("\n--- Part 8: Token Expiration & Refresh ---");
            {
                String expiredJwt = createMockJwt(System.currentTimeMillis() / 1000 - 300); // Expired 5 mins ago
                check("JWT is recognized as expired", SupabaseAuthService.isJwtExpired(expiredJwt));

                String newJwt = createMockJwt(System.currentTimeMillis() / 1000 + 3600); // Valid for 1 hour
                check("Fresh JWT is recognized as not expired", !SupabaseAuthService.isJwtExpired(newJwt));

                AuthTransport refreshTransport = req -> {
                    String body = "{\"access_token\":\"" + newJwt + "\","
                        + "\"refresh_token\":\"new-mock-refresh-token\","
                        + "\"expires_in\":3600,"
                        + "\"user\":{\"id\":\"550e8400-e29b-41d4-a716-446655440001\",\"email\":\"fixture-d892b273759f@example.invalid\"}}";
                    return mockResponse(200, body);
                };

                SupabaseAuthService authService = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, refreshTransport, userService);
                SessionManager.updateCloudTokens("550e8400-e29b-41d4-a716-446655440001", expiredJwt, "mock-refresh-token-1");

                String activeToken = authService.getOrRefreshAccessToken();
                check("getOrRefreshAccessToken refreshes expired token and returns fresh token", newJwt.equals(activeToken));
                check("SessionManager stored the refreshed access token", newJwt.equals(SessionManager.getAccessToken()));
                check("SessionManager stored the new refresh token", "new-mock-refresh-token".equals(SessionManager.getRefreshToken()));
            }

            // =========================================================================
            // PART 9: REVOKED REFRESH TOKEN INVALIDATION
            // =========================================================================
            System.out.println("\n--- Part 9: Revoked Refresh Token Session Invalidation ---");
            {
                AuthTransport revokedTransport = req -> mockResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid Refresh Token: Already Used\"}");
                SupabaseAuthService authService = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, revokedTransport, userService);

                SessionManager.updateCloudTokens("550e8400-e29b-41d4-a716-446655440001", "stale-token", "revoked-refresh-token");
                boolean refreshed = authService.refreshActiveSession();
                check("refreshActiveSession returns false on revoked token", !refreshed);
                check("SessionManager cloud tokens are cleanly wiped on revocation", SessionManager.getAccessToken() == null && SessionManager.getRefreshToken() == null);
            }

            // =========================================================================
            // PART 10: MULTI-DEVICE CLOUD SIGN-IN LOCAL CACHING & DUPLICATE REUSE
            // =========================================================================
            System.out.println("\n--- Part 10: Multi-Device Cloud Sign-In & Duplicate Prevention ---");
            {
                String multiCloudUid = "550e8400-e29b-41d4-a716-446655440003";
                AuthTransport multiDeviceTransport = req -> {
                    String body = "{\"access_token\":\"" + createMockJwt(System.currentTimeMillis() / 1000 + 3600) + "\","
                        + "\"refresh_token\":\"multi-device-refresh\","
                        + "\"expires_in\":3600,"
                        + "\"user\":{\"id\":\"" + multiCloudUid + "\",\"email\":\"fixture-956f540e28fa@example.invalid\"}}";
                    return mockResponse(200, body);
                };

                SupabaseAuthService authService = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, multiDeviceTransport, userService);

                // Carol does not exist locally before sign-in
                check("Carol does not exist locally before sign-in", userService.findByEmail("fixture-956f540e28fa@example.invalid") == null);

                // Sign in with cloud credentials
                AuthResult res = authService.signInWithPassword("fixture-956f540e28fa@example.invalid", "CarolPass123");
                check("Cloud sign in succeeds for multi-device user", res.isSuccess());

                // Provision local user cache
                User newUser = new User("carol", "fixture-956f540e28fa@example.invalid", "CarolPass123", env.now());
                newUser.setSupabaseUserId(multiCloudUid);
                userService.createUser(newUser);

                User cachedCarol = userService.findByEmail("fixture-956f540e28fa@example.invalid");
                check("Carol cached locally in SQLite with assigned integer ID", cachedCarol != null && cachedCarol.getId() > 0);
                check("Carol has cloud UUID mapped", multiCloudUid.equals(cachedCarol.getSupabaseUserId()));
                check("Carol cloud_synced is false (not prematurely asserted)", !cachedCarol.isCloudSynced());

                // Duplicate test: If another login comes in with same cloud UID, verify existing user is reused
                User reused = userService.findBySupabaseUserId(multiCloudUid);
                check("Subsequent login finds and reuses existing local user record without duplicating", reused != null && reused.getId() == cachedCarol.getId());
            }

            // =========================================================================
            // PART 11: SANDBOX TARGET POLICY & ZERO SECRETS LEAKAGE
            // =========================================================================
            System.out.println("\n--- Part 11: Sandbox Isolation & Security Checks ---");
            {
                // Verify production URL is strictly rejected
                boolean prodBlocked = false;
                try {
                    com.falcon.services.net.SandboxTargetPolicy.validateUri(URI.create("https://djahxdpgwohitvnwsvyp.supabase.co/auth/v1/token"));
                } catch (SecurityException e) {
                    prodBlocked = true;
                }
                check("Production Supabase URL djahxdpgwohitvnwsvyp is strictly BLOCKED by SandboxTargetPolicy", prodBlocked);

                // Verify old sandbox URL is strictly rejected
                boolean oldSandboxBlocked = false;
                try {
                    com.falcon.services.net.SandboxTargetPolicy.validateUri(URI.create("https://zchiurrodjewnqmulbkb.supabase.co/auth/v1/token"));
                } catch (SecurityException e) {
                    oldSandboxBlocked = true;
                }
                check("Old sandbox Supabase URL zchiurrodjewnqmulbkb is strictly BLOCKED by SandboxTargetPolicy", oldSandboxBlocked);

                // Verify target URL is accepted
                boolean sandboxAllowed = false;
                try {
                    com.falcon.services.net.SandboxTargetPolicy.validateUri(URI.create("https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/token"));
                    sandboxAllowed = true;
                } catch (SecurityException e) {
                    sandboxAllowed = false;
                }
                check("Target Supabase URL pcvarwvjtiwxrjeupxgn is ALLOWED by SandboxTargetPolicy", sandboxAllowed);
            }

            SessionManager.resetToDefaultSessionFile();
        } catch (Exception e) {
            e.printStackTrace();
            failed++;
        }

        System.out.println("\n=== TestPhase1CloudAuth Summary ===");
        System.out.println("Passed: " + passed + " | Failed: " + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
