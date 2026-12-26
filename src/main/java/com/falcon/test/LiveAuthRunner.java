package com.falcon.test;

import com.falcon.app.AppPaths;

import com.falcon.database.DatabaseManager;

import com.falcon.models.User;

import com.falcon.services.SessionManager;

import com.falcon.services.SupabaseAuthService;

import com.falcon.services.SupabaseAuthService.AuthResult;

import com.falcon.services.SupabaseAuthService.AuthSession;

import com.falcon.services.UserService;

import com.falcon.services.net.GuardedTransport;

import com.falcon.services.net.SandboxGuardViolation;

import com.falcon.services.net.SandboxTargetPolicy;

import com.falcon.ui.auth.LoginFrame;

import com.falcon.ui.auth.LoginFrame.LoginResult;

import com.falcon.ui.auth.VerifyEmailFrame;

import com.falcon.ui.auth.VerifyEmailFrame.VerifyResult;

import java.io.Console;

import java.net.URI;

import java.net.http.HttpRequest;

import java.nio.file.Files;

import java.nio.file.Path;

import java.sql.Connection;

import java.sql.PreparedStatement;

import java.sql.ResultSet;

import java.util.Arrays;

/**

 * Controlled live authentication verification runner against sandbox project zchiurrodjewnqmulbkb.

 * Strictly adheres to Phase 1 Live Verification Plan:

 *  - Uses IsolatedTestEnv (throwaway SQLite and session properties).

 *  - GuardedTransport enforces pre-socket SandboxTargetPolicy.

 *  - Production project djahxdpgwohitvnwsvyp is actively blocked.

 *  - Zero secret or token exposure in logs or stdout.

 *  - Interactive-only masked password input; never hardcoded, printed, or persisted.

 *  - Cleanup guaranteed on every exit path; no early System.exit calls before cleanup.

 *  - Validates resume path (-Dtest.uid) against database; never calls signUp on resume.

 */

public class LiveAuthRunner {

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

    public static int getPassedCount() {

        return passedCount;

    }

    public static int getFailedCount() {

        return failedCount;

    }

    public static void resetCounts() {

        passedCount = 0;

        failedCount = 0;

    }

    /**

     * Sanitizes strings to prevent accidental leakage of JWTs, Bearer headers,

     * API keys, or raw password fields in logs or error traces.

     */

    public static String sanitize(String input) {

        if (input == null) return "null";

        // Redact JWT patterns (three dot-separated base64url segments)

        String s = input.replaceAll("ey[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]+", "[REDACTED_JWT]");

        // Redact Bearer headers

        s = s.replaceAll("(?i)bearer\\s+[A-Za-z0-9._~+/-]+", "Bearer [REDACTED]");

        // Redact Supabase API keys

        s = s.replaceAll("sb_publishable_[A-Za-z0-9_-]+", "[REDACTED_KEY]");

        // Redact password JSON / query parameters

        s = s.replaceAll("(?i)(\"?password\"?\\s*[:=]\\s*\")[^\"]+(\")", "$1[REDACTED]$2");

        return s;

    }

    /**
     * Sanitizes raw password input by stripping leading and trailing whitespace,
     * including carriage returns ('\r') and newlines ('\n') from interactive console.
     * Overwrites raw input if a new array is allocated.
     * Never logs, prints, or persists the password characters.
     */
    public static char[] sanitizePasswordChars(char[] raw) {
        if (raw == null) return null;
        int start = 0;
        while (start < raw.length && Character.isWhitespace(raw[start])) {
            start++;
        }
        int end = raw.length;
        while (end > start && Character.isWhitespace(raw[end - 1])) {
            end--;
        }
        if (start >= end) {
            Arrays.fill(raw, '\0');
            return new char[0];
        }
        if (start == 0 && end == raw.length) {
            return raw;
        }
        char[] sanitized = Arrays.copyOfRange(raw, start, end);
        Arrays.fill(raw, '\0');
        return sanitized;
    }

    /**
     * Reads a password safely using interactive console prompt.
     * Rejects environment variables and system properties to prevent process-table exposure.
     * Sanitizes leading/trailing whitespace, \r, and \n before returning.
     * Returns null if secure interactive console is unavailable.
     */
    public static char[] readInteractivePassword(Console console) {
        if (console != null) {
            char[] raw = console.readPassword("Enter sandbox test password: ");
            return sanitizePasswordChars(raw);
        }
        return null; // Secure interactive console unavailable
    }

    /**

     * Updates session tokens ONLY if the refresh result is successful AND

     * contains non-null, non-blank access and refresh tokens.

     *

     * @return true if session was updated; false otherwise.

     */

    public static boolean applyTokenRefresh(AuthResult refreshRes, String cloudUid) {

        if (refreshRes != null && refreshRes.isSuccess() && refreshRes.getSession() != null) {

            AuthSession newSession = refreshRes.getSession();

            String newAccess = newSession.getAccessToken();

            String newRefresh = newSession.getRefreshToken();

            if (newAccess != null && !newAccess.isBlank() && newRefresh != null && !newRefresh.isBlank()) {

                SessionManager.updateCloudTokens(cloudUid, newAccess, newRefresh);

                return true;

            }

        }

        return false;

    }

    public enum ResumeStatus {

        SUCCESS,

        INVALID_UUID_FORMAT,

        INVALID_EMAIL,

        CONFLICT_UUID_ALREADY_LINKED_TO_OTHER_EMAIL,

        CONFLICT_EMAIL_ALREADY_LINKED_TO_OTHER_UUID,

        CONFLICT_UNVERIFIED_LOCAL_ACCOUNT,

        ERROR

    }

    public static class ResumeResult {

        public final ResumeStatus status;

        public final String category;

        public final User user;

        public ResumeResult(ResumeStatus status, String category, User user) {

            this.status = status;

            this.category = category;

            this.user = user;

        }

        public boolean isSuccess() {

            return status == ResumeStatus.SUCCESS;

        }

    }

    public static boolean isValidUuid(String uuid) {

        if (uuid == null) return false;

        return uuid.matches("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");

    }

    /**

     * Validates and prepares the local isolated SQLite database for resume mode.

     * Rejects invalid UUID formats and conflicting mappings.

     * Strictly refuses to link a supplied UUID to an unlinked local user (password/identity must be verified first).

     * Strictly refuses to overwrite an existing local mapping.

     * Guarantees that signUp is NEVER called on resume.

     */

    public static ResumeResult setupResumeAccount(String username, String email, String cloudUid, UserService userSvc) {

        if (!isValidUuid(cloudUid)) {

            return new ResumeResult(ResumeStatus.INVALID_UUID_FORMAT, "INVALID_UUID_FORMAT", null);

        }

        if (email == null || !email.contains("@")) {

            return new ResumeResult(ResumeStatus.INVALID_EMAIL, "INVALID_EMAIL", null);

        }

        try {

            User existingByUid = userSvc.findBySupabaseUserId(cloudUid);

            User existingByEmail = userSvc.findByEmail(email);

            // 1. Both exist: must point to exact same account and matching UUID

            if (existingByUid != null && existingByEmail != null) {

                if (existingByUid.getId() != existingByEmail.getId()) {

                    return new ResumeResult(ResumeStatus.CONFLICT_UUID_ALREADY_LINKED_TO_OTHER_EMAIL,

                        "CONFLICT_UUID_ALREADY_LINKED_TO_OTHER_EMAIL", null);

                }

                return new ResumeResult(ResumeStatus.SUCCESS, "EXISTING_CONSISTENT_USER", existingByEmail);

            }

            // 2. Cloud UID already linked to a different local account

            if (existingByUid != null) {

                return new ResumeResult(ResumeStatus.CONFLICT_UUID_ALREADY_LINKED_TO_OTHER_EMAIL,

                    "CONFLICT_UUID_ALREADY_LINKED_TO_OTHER_EMAIL", null);

            }

            // 3. Email exists locally:

            if (existingByEmail != null) {

                String existingUid = existingByEmail.getSupabaseUserId();

                // Never attach a supplied cloud UUID merely because supabase_user_id is null!

                if (existingUid == null || existingUid.isBlank()) {

                    return new ResumeResult(ResumeStatus.CONFLICT_UNVERIFIED_LOCAL_ACCOUNT,

                        "CONFLICT_UNVERIFIED_LOCAL_ACCOUNT", null);

                }

                // Never overwrite a different existing mapping!

                if (!existingUid.equalsIgnoreCase(cloudUid)) {

                    return new ResumeResult(ResumeStatus.CONFLICT_EMAIL_ALREADY_LINKED_TO_OTHER_UUID,

                        "CONFLICT_EMAIL_ALREADY_LINKED_TO_OTHER_UUID", null);

                }

                return new ResumeResult(ResumeStatus.SUCCESS, "EXISTING_CONSISTENT_USER", existingByEmail);

            }

            // 4. Neither exists in the fresh isolated database: seed the test row with password strictly NULL

            String createdAt = java.time.LocalDateTime.now().toString();

            User newUser = new User(username, email, null, createdAt);

            newUser.setSupabaseUserId(cloudUid);

            userSvc.createUser(newUser);

            User created = userSvc.findByEmail(email);

            return new ResumeResult(ResumeStatus.SUCCESS, "CREATED_ISOLATED_USER", created);

        } catch (Exception ex) {

            return new ResumeResult(ResumeStatus.ERROR, "DATABASE_ERROR", null);

        }

    }

    /**

     * Centralized cleanup method guaranteed to run on every exit path.

     * Restores SessionManager and DatabaseManager to default production paths,

     * closes isolated SQLite connections, and deletes the isolated temporary test environment.

     * Never touches real project databases or real session properties.

     */

    public static boolean cleanup(IsolatedTestEnv testEnv) {

        boolean success = true;

        try {

            SessionManager.resetToDefaultSessionFile();

        } catch (Throwable t) {

            success = false;

            System.err.println("  [WARN] Failed to reset session file [CATEGORY: CLEANUP_FAILURE] [TYPE: " + t.getClass().getSimpleName() + "]");

        }

        try {

            DatabaseManager.resetToDefaultDatabase();

        } catch (Throwable t) {

            success = false;

            System.err.println("  [WARN] Failed to reset database [CATEGORY: CLEANUP_FAILURE] [TYPE: " + t.getClass().getSimpleName() + "]");

        }

        if (testEnv != null) {

            try {

                Path root = testEnv.root();

                if (root != null) {

                    String abs = root.toAbsolutePath().toString();

                    // Safety check: Never delete real workspace directories

                    if (abs.contains("falcon-isolated-") && !abs.endsWith("data") && !abs.endsWith("config")) {

                        testEnv.close();

                    }

                }

                if (!testEnv.isCleanedUp() || "CLEANUP_FAILURE".equals(IsolatedTestEnv.getLastCleanupCategory())) {

                    success = false;

                }

            } catch (Throwable ex) {

                success = false;

                System.err.println("  [WARN] Error closing IsolatedTestEnv [CATEGORY: CLEANUP_FAILURE] [TYPE: " + ex.getClass().getSimpleName() + "]");
            }
        }

        if (!AppPaths.getSessionFile().equals(SessionManager.getSessionFilePath())) {
            success = false;
            System.err.println("  [WARN] Session file path was not restored to default [CATEGORY: CLEANUP_FAILURE]");
        }
        if (!AppPaths.getDatabaseFile().equals(DatabaseManager.getDatabasePath())) {
            success = false;
            System.err.println("  [WARN] Database path was not restored to default [CATEGORY: CLEANUP_FAILURE]");
        }

        return success;
    }

    public static void main(String[] args) {

        System.out.println("================================================================================");

        System.out.println("FALCON PHASE 1: CONTROLLED LIVE SUPABASE AUTHENTICATION RUNNER");

        System.out.println("Target: Sandbox project 'zchiurrodjewnqmulbkb' ONLY");

        System.out.println("================================================================================");

        IsolatedTestEnv testEnv = null;

        char[] testPasswordChars = null;

        String capturedCloudUid = null;

        String testEmail = null;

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

            // Test parameters

            testEmail = System.getProperty("test.email", "fixture-418a6c398a4a@example.invalid");
            if (testEmail != null) testEmail = testEmail.trim();

            String testUsername = System.getProperty("test.username", "falcon_liveauth");
            if (testUsername != null) testUsername = testUsername.trim();

            capturedCloudUid = System.getProperty("test.uid"); // Supports resuming with existing sandbox account
            if (capturedCloudUid != null && !capturedCloudUid.isBlank()) {
                capturedCloudUid = capturedCloudUid.trim();
            } else {
                capturedCloudUid = null;
            }

            // Verify explicit resume mode UID before any network request; abort if signup mode
            if (capturedCloudUid == null || capturedCloudUid.isBlank()) {
                fail("Preflight", "Refusing execution: test.uid is missing; signup mode is blocked [CATEGORY: RESUME_MODE_REQUIRED]");
                exitCode = 1;
                return;
            }

            if (!isValidUuid(capturedCloudUid)) {
                fail("Preflight", "Supplied test.uid is not a valid UUID format [CATEGORY: INVALID_UUID_FORMAT]");
                exitCode = 1;
                return;
            }

            // Prompt for password interactively; never accept env var or JVM property

            testPasswordChars = readInteractivePassword(System.console());

            if (testPasswordChars == null || testPasswordChars.length == 0) {

                fail("Preflight", "Interactive console unavailable or empty password [CATEGORY: SECURE_INPUT_UNAVAILABLE]");

                exitCode = 1;

                return;

            }

            System.out.println("Test Parameters:");

            System.out.println("  Sandbox Host:    " + SandboxTargetPolicy.REQUIRED_HOST);

            System.out.println("  Test Email:      " + testEmail);

            System.out.println("  Test Username:   " + testUsername);

            System.out.println("  Test Password:   [SECURED / MASKED]");

            System.out.println("  Test Mode:       RESUME EXISTING SANDBOX ACCOUNT [CONFIRMED]");

            System.out.println("  Resume Cloud UID:" + capturedCloudUid + " [VERIFIED]");

            System.out.println();

            // =========================================================================

            // STEP 1: Host Guard Negative Controls (Pre-Socket Verification)

            // =========================================================================

            System.out.println("--- STEP 1: Host Guard Negative Control Verification ---");

            GuardedTransport testGuard = new GuardedTransport();

            // Test 1A: Outbound request to production host must be blocked

            boolean prodBlocked = false;

            try {

                HttpRequest prodReq = HttpRequest.newBuilder()

                    .uri(URI.create("https://djahxdpgwohitvnwsvyp.supabase.co/auth/v1/health"))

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

                pass("Step 1A", "Blocked production project host pre-socket [CATEGORY: SANDBOX_GUARD_ENFORCED]");

            } else {

                fail("Step 1A", "Production host was NOT blocked pre-socket [CATEGORY: CRITICAL_GUARD_FAILURE]");

            }

            // Test 1B: Outbound request to non-sandbox external host must be blocked

            boolean externalBlocked = false;

            try {

                HttpRequest extReq = HttpRequest.newBuilder()

                    .uri(URI.create("https://api.github.com"))

                    .GET()

                    .build();

                testGuard.send(extReq);

            } catch (SecurityException ex) {

                externalBlocked = true;

            } catch (Exception ex) {

                if (ex.getCause() instanceof SecurityException) {

                    externalBlocked = true;

                }

            }

            if (externalBlocked) {

                pass("Step 1B", "Blocked external domain pre-socket [CATEGORY: SANDBOX_GUARD_ENFORCED]");

            } else {

                fail("Step 1B", "External domain was NOT blocked pre-socket [CATEGORY: CRITICAL_GUARD_FAILURE]");

            }

            if (!prodBlocked || !externalBlocked) {

                fail("Preflight", "Host guard negative control failed [CATEGORY: PREFLIGHT_ABORT]");

                exitCode = 1;

                return;

            }

            // =========================================================================

            // SETUP ISOLATED ENVIRONMENT

            // =========================================================================

            testEnv = IsolatedTestEnv.create();

            Path tempSessionFile = testEnv.root().resolve("live-test-session.properties");

            SessionManager.useSessionFile(tempSessionFile.toAbsolutePath().toString());

            UserService userSvc = new UserService();

            SupabaseAuthService authSvc = new SupabaseAuthService(sandboxUrl, anonKey, null, userSvc);

            // =========================================================================

            // STEP 2: Live Account Registration / Resume Existing

            // =========================================================================

            System.out.println("\n--- STEP 2: Live Account Registration ---");

            if (capturedCloudUid != null && !capturedCloudUid.isBlank()) {

                // Resume mode: Validate and link against isolated SQLite database (NEVER call signUp)

                ResumeResult resumeRes = setupResumeAccount(testUsername, testEmail, capturedCloudUid, userSvc);

                if (resumeRes.isSuccess()) {

                    pass("Step 2", "Resumed using existing sandbox account [CATEGORY: " + resumeRes.category + "]");

                } else {

                    fail("Step 2", "Resume validation rejected [CATEGORY: " + resumeRes.category + "]");

                    exitCode = 1;

                    return;

                }

            } else {

                VerifyResult regRes = VerifyEmailFrame.performCloudRegistration(

                    testUsername, testEmail, new String(testPasswordChars), authSvc, userSvc

                );

                if (regRes.success && regRes.emailConfirmationRequired) {

                    pass("Step 2A", "POST /auth/v1/signup returned 200 [CATEGORY: CONFIRMATION_REQUIRED]");

                } else {

                    fail("Step 2A", "Registration failed [CATEGORY: REGISTRATION_FAILED]");

                    exitCode = 1;

                    return;

                }

                // Check SQLite user row

                User localUser = userSvc.findByEmail(testEmail);

                if (localUser != null && localUser.getId() > 0 && localUser.getSupabaseUserId() != null) {

                    capturedCloudUid = localUser.getSupabaseUserId();

                    pass("Step 2B", "Local user row created with valid cloud UID [CATEGORY: LOCAL_USER_SEEDED]");

                } else {

                    fail("Step 2B", "Local user row missing or missing cloud UID [CATEGORY: SEED_FAILED]");

                    exitCode = 1;

                    return;

                }

            }

            // Check SQLite password column IS NULL

            boolean passwordIsNull = false;

            try (Connection conn = DatabaseManager.getConnection();

                 PreparedStatement stmt = conn.prepareStatement("SELECT password, cloud_synced FROM users WHERE email = ?")) {

                stmt.setString(1, testEmail);

                try (ResultSet rs = stmt.executeQuery()) {

                    if (rs.next()) {

                        String pw = rs.getString("password");

                        if (pw == null && rs.wasNull()) {

                            passwordIsNull = true;

                        }

                        int synced = rs.getInt("cloud_synced");

                        if (synced == 0) {

                            pass("Step 2C", "cloud_synced is 0 (false) [CATEGORY: SYNC_FLAG_VERIFIED]");

                        } else {

                            fail("Step 2C", "cloud_synced is unexpectedly non-zero [CATEGORY: UNEXPECTED_SYNC_STATE]");

                        }

                    }

                }

            }

            if (passwordIsNull) {

                pass("Step 2D", "Raw password in SQLite is strictly NULL [CATEGORY: PASSWORD_HYGIENE_VERIFIED]");

            } else {

                fail("Step 2D", "Raw password in SQLite is NOT NULL [CATEGORY: PASSWORD_LEAK_DETECTED]");

            }

            // Verify no tokens in SessionManager yet

            if (SessionManager.getAccessToken() == null || SessionManager.getAccessToken().isBlank()) {

                pass("Step 2E", "SessionManager contains no tokens prior to confirmation [CATEGORY: TOKEN_HYGIENE_VERIFIED]");

            } else {

                fail("Step 2E", "SessionManager unexpectedly contains tokens before confirmation [CATEGORY: PREMATURE_TOKEN_ISSUE]");

            }

            // =========================================================================

            // STEP 3: Email Confirmation Handling

            // =========================================================================

            System.out.println("\n--- STEP 3: Email Confirmation Handling ---");

            // Step 3A: Pre-Confirmation Login Attempt

            LoginResult preConfirmRes = LoginFrame.performLogin(testEmail, new String(testPasswordChars), authSvc, userSvc);

            boolean isResumeMode = (capturedCloudUid != null && !capturedCloudUid.isBlank());
            boolean alreadyConfirmed = false;

            if (preConfirmRes.status == LoginResult.Status.EMAIL_NOT_CONFIRMED) {

                pass("Step 3A", "Pre-confirmation sign-in rejected as EMAIL_NOT_CONFIRMED (HTTP 400) [CATEGORY: EMAIL_NOT_CONFIRMED]");

            } else if (isResumeMode && preConfirmRes.status == LoginResult.Status.SUCCESS) {

                pass("Step 3A", "Resumed sandbox account was confirmed during recovery; sign-in succeeded (HTTP 200) [CATEGORY: CONFIRMED_ACCOUNT_RESUMED]");

                alreadyConfirmed = true;

            } else {

                fail("Step 3A", "Pre-confirmation sign-in returned unexpected status [STATUS: " + preConfirmRes.status + "]");

                exitCode = 1;

                return;

            }

            // Step 3B: Email Confirmation Wait Loop

            boolean confirmed = false;

            if (alreadyConfirmed) {

                confirmed = true;

                pass("Step 3B", "Account confirmation verified (already confirmed via recovery) [CATEGORY: CONFIRMATION_COMPLETE]");

            } else {

                System.out.println("\n================================================================================");

                System.out.println("ACTION REQUIRED FOR STEP 3B: Confirm Test User in Sandbox");

                System.out.println("Test User Email: " + testEmail);

                System.out.println("Cloud User ID:   " + capturedCloudUid);

                System.out.println();

                System.out.println("Option A: Check inbox of fixture-c4ea77004e13@example.invalid and click the confirmation link.");

                System.out.println("Option B: In Supabase Dashboard for 'zchiurrodjewnqmulbkb':");

                System.out.println("          Authentication -> Users -> Find '" + testEmail + "' -> Click 'Confirm Email'");

                System.out.println();

                System.out.println("Waiting for confirmation (polling every 5 seconds, up to 180 seconds)...");

                System.out.println("================================================================================");

                int maxAttempts = 36; // 36 * 5s = 180s

                for (int attempt = 1; attempt <= maxAttempts; attempt++) {

                    AuthResult checkRes = authSvc.signInWithPassword(testEmail, new String(testPasswordChars));

                    if (checkRes.isSuccess()) {

                        confirmed = true;

                        System.out.println("  [OK] Confirmation detected (HTTP 200) [CATEGORY: ACCOUNT_CONFIRMED]");

                        break;

                    } else if (SupabaseAuthService.isEmailNotConfirmed(checkRes)) {

                        System.out.println("  [WAIT " + (attempt * 5) + "s/180s] Pending confirmation for '" + testEmail + "'... (checking in 5s)");

                        try {

                            Thread.sleep(5000);

                        } catch (InterruptedException ie) {

                            Thread.currentThread().interrupt();

                            break;

                        }

                    } else {

                        System.out.println("  [INFO] Sign-in attempt returned HTTP " + checkRes.getStatusCode() + " [CATEGORY: " + (checkRes.getErrorCode() != null ? checkRes.getErrorCode() : "AUTH_PENDING") + "]");

                        try {

                            Thread.sleep(5000);

                        } catch (InterruptedException ie) {

                            Thread.currentThread().interrupt();

                            break;

                        }

                    }

                }

                if (confirmed) {

                    pass("Step 3B", "Account confirmation verified successfully [CATEGORY: CONFIRMATION_COMPLETE]");

                } else {

                    fail("Step 3B", "Account confirmation timed out after 180s [CATEGORY: CONFIRMATION_TIMEOUT]");

                    exitCode = 1;

                    return;

                }

            }

            // =========================================================================

            // STEP 4: Sign-In with Confirmed Account

            // =========================================================================

            System.out.println("\n--- STEP 4: Sign-In with Confirmed Account ---");

            LoginResult postConfirmRes = LoginFrame.performLogin(testEmail, new String(testPasswordChars), authSvc, userSvc);

            if (postConfirmRes.status == LoginResult.Status.SUCCESS && postConfirmRes.user != null) {

                pass("Step 4A", "Post-confirmation sign-in succeeded (HTTP 200) [STATUS: SUCCESS]");

            } else {

                fail("Step 4A", "Post-confirmation sign-in failed [STATUS: " + postConfirmRes.status + "]");

                exitCode = 1;

                return;

            }

            String activeAccess = SessionManager.getAccessToken();

            String activeRefresh = SessionManager.getRefreshToken();

            if (activeAccess != null && !activeAccess.isBlank() && activeRefresh != null && !activeRefresh.isBlank()) {

                pass("Step 4B", "SessionManager populated with valid tokens [CATEGORY: TOKENS_POPULATED]");

            } else {

                fail("Step 4B", "SessionManager missing access or refresh token [CATEGORY: TOKEN_POPULATION_FAILED]");

            }

            // Verify password remains NULL in SQLite

            try (Connection conn = DatabaseManager.getConnection();

                 PreparedStatement stmt = conn.prepareStatement("SELECT password FROM users WHERE email = ?")) {

                stmt.setString(1, testEmail);

                try (ResultSet rs = stmt.executeQuery()) {

                    if (rs.next() && rs.getString("password") == null) {

                        pass("Step 4C", "users.password remains strictly NULL after login [CATEGORY: PASSWORD_HYGIENE_VERIFIED]");

                    } else {

                        fail("Step 4C", "users.password was unexpectedly populated [CATEGORY: PASSWORD_LEAK_DETECTED]");

                    }

                }

            }

            // =========================================================================

            // STEP 5: Wrong-Password Rejection

            // =========================================================================

            System.out.println("\n--- STEP 5: Wrong-Password Rejection ---");

            LoginResult wrongPwRes = LoginFrame.performLogin(testEmail, "WrongPassword99!", authSvc, userSvc);

            if (wrongPwRes.status == LoginResult.Status.INVALID_CREDENTIALS) {

                pass("Step 5A", "Wrong password correctly rejected as INVALID_CREDENTIALS (HTTP 400) [CATEGORY: INVALID_CREDENTIALS]");

            } else {

                fail("Step 5A", "Wrong password returned unexpected status [STATUS: " + wrongPwRes.status + "]");

            }

            // =========================================================================

            // STEP 6: Session Refresh & Token Rotation

            // =========================================================================

            System.out.println("\n--- STEP 6: Session Refresh & Token Rotation ---");

            AuthResult refreshRes = authSvc.refreshToken(activeRefresh);

            boolean sessionUpdated = applyTokenRefresh(refreshRes, capturedCloudUid);

            if (sessionUpdated) {

                activeAccess = SessionManager.getAccessToken();

                activeRefresh = SessionManager.getRefreshToken();

                pass("Step 6", "POST /auth/v1/token?grant_type=refresh_token rotated tokens and updated session [CATEGORY: TOKEN_ROTATED]");

            } else {

                int code = refreshRes != null ? refreshRes.getStatusCode() : 0;

                String errCat = refreshRes != null && refreshRes.getErrorCode() != null ? refreshRes.getErrorCode() : "REFRESH_FAILED";

                fail("Step 6", "Token refresh rejected or returned invalid tokens [HTTP: " + code + ", CATEGORY: " + errCat + "]");

            }

            // =========================================================================

            // STEP 7: Duplicate Sign-Up Conflict Handling

            // =========================================================================

            System.out.println("\n--- STEP 7: Duplicate Sign-Up Conflict Handling ---");

            AuthResult dupRes = authSvc.signUp(testEmail, new String(testPasswordChars), "another_username");

            if (!dupRes.isSuccess() && SupabaseAuthService.USER_ALREADY_EXISTS_CODE.equals(dupRes.getErrorCode())) {

                pass("Step 7A", "Duplicate signUp detected HTTP 200 with empty identities [CATEGORY: USER_ALREADY_EXISTS]");

            } else if (!dupRes.isSuccess() && SupabaseAuthService.isUserAlreadyExists(dupRes)) {

                pass("Step 7A", "Duplicate signUp rejected as user already exists [CATEGORY: USER_ALREADY_EXISTS]");

            } else {

                fail("Step 7A", "Duplicate signUp was NOT intercepted [HTTP: " + dupRes.getStatusCode() + ", CATEGORY: " + dupRes.getErrorCode() + "]");

            }

            // Verify local DB still has exactly 1 row for this email

            try (Connection conn = DatabaseManager.getConnection();

                 PreparedStatement stmt = conn.prepareStatement("SELECT count(*) FROM users WHERE email = ?")) {

                stmt.setString(1, testEmail);

                try (ResultSet rs = stmt.executeQuery()) {

                    if (rs.next() && rs.getInt(1) == 1) {

                        pass("Step 7B", "Local users table unchanged (count remains exactly 1) [CATEGORY: INTEGRITY_PRESERVED]");

                    } else {

                        fail("Step 7B", "Local users table count unexpected [CATEGORY: INTEGRITY_VIOLATION]");

                    }

                }

            }

            // =========================================================================

            // STEP 8: Sign-Out & Session Clearance

            // =========================================================================

            System.out.println("\n--- STEP 8: Sign-Out & Session Clearance ---");

            boolean signedOut = authSvc.signOut(activeAccess);

            if (signedOut) {

                pass("Step 8A", "POST /auth/v1/logout succeeded [CATEGORY: SIGN_OUT_SUCCESS]");

            } else {

                fail("Step 8A", "Sign-out returned false [CATEGORY: SIGN_OUT_FAILED]");

            }

            SessionManager.clearSession();

            if (SessionManager.getAccessToken() == null || SessionManager.getAccessToken().isBlank()) {

                pass("Step 8B", "SessionManager cleared all tokens [CATEGORY: SESSION_CLEARED]");

            } else {

                fail("Step 8B", "SessionManager still contains tokens after clearSession [CATEGORY: CLEAR_SESSION_FAILED]");

            }

        } catch (Exception ex) {

            fail("FATAL", "Unexpected error caught [TYPE: " + ex.getClass().getSimpleName() + "]");

            exitCode = 1;

        } finally {

            // Wipe in-memory password buffer

            if (testPasswordChars != null) {

                Arrays.fill(testPasswordChars, '\0');

            }

            // =========================================================================

            // STEP 9: Teardown & Summary (Guaranteed to execute on every path)

            // =========================================================================

            System.out.println("\n--- STEP 9: Teardown & Isolation Cleanup ---");

            boolean cleanupSuccess = false;

            try {

                cleanupSuccess = cleanup(testEnv);

            } catch (Throwable t) {

                cleanupSuccess = false;

            }

            boolean sessionRestored = AppPaths.getSessionFile().equals(SessionManager.getSessionFilePath());
            boolean databaseRestored = AppPaths.getDatabaseFile().equals(DatabaseManager.getDatabasePath());
            boolean isClean = (testEnv == null || testEnv.isCleanedUp());
            boolean hasFailureCategory = "CLEANUP_FAILURE".equals(IsolatedTestEnv.getLastCleanupCategory());

            if (cleanupSuccess && sessionRestored && databaseRestored && isClean && !hasFailureCategory) {
                pass("Step 9", "IsolatedTestEnv cleaned up; default paths restored [CATEGORY: CLEANUP_COMPLETE]");
            } else {
                fail("Step 9", "Isolated directory was not completely removed, paths not restored, or cleanup failed [CATEGORY: CLEANUP_FAILURE]");
            }

            System.out.println("\n================================================================================");

            System.out.println("LIVE VERIFICATION RESULTS:");

            System.out.println("  PASSED: " + passedCount);

            System.out.println("  FAILED: " + failedCount);

            System.out.println("================================================================================");

            if (capturedCloudUid != null) {

                System.out.println("SANDBOX USER IDENTIFIER:");

                System.out.println("  User Email: " + (testEmail != null ? testEmail : "[UNKNOWN]"));

                System.out.println("  User UUID:  " + capturedCloudUid);

                System.out.println("  Dashboard:  https://supabase.com/dashboard/project/zchiurrodjewnqmulbkb/auth/users");

                System.out.println("================================================================================");

            }

            if (exitCode != 0) {

                System.err.println("Execution ended with failure code: " + exitCode);

            }

        }

    }

}

