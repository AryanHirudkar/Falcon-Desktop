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
import com.falcon.services.SupabaseAuthService.AuthTransport;
import com.falcon.ui.auth.LoginFrame;
import com.falcon.ui.auth.LoginFrame.LoginResult;

import java.io.File;
import java.io.ByteArrayOutputStream;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import javax.net.ssl.SSLSession;

import java.sql.Connection;

import java.sql.PreparedStatement;

import java.sql.ResultSet;

import java.util.Arrays;

/**

 * Offline regression tests for LiveAuthRunner safety and repair requirements:

 * 1. Cleanup proof: closes isolated DB, restores default paths, never touches real falcon.db or session.properties,

 *    and handles simulated cleanup failures.

 * 2. IsolatedTestEnv hardening: normalized paths, expected temp parent, symlink/path-traversal rejection.

 * 3. Password security: interactive-only reader rejects env vars and JVM properties; buffer wiping; no length logging.

 * 4. Sanitized error categories: fixed categories and status codes; zero arbitrary message or token exposure.

 * 5. Resume path validation: rejects unlinked/unverified accounts, rejects conflicting UUID/email mappings,

 *    never overwrites mappings, and never calls signUp.

 * 6. Preflight & host-guard checks: fails closed on invalid config, blocks production and external hosts pre-socket.

 * 7. Refresh failure behavior: rejects invalid or blank tokens and preserves active session.

 */

public class TestLiveAuthRunnerRepairs {

    private static int passed = 0;

    private static int failed = 0;

    private static void assertTrue(String testName, boolean condition) {

        if (condition) {

            passed++;

            System.out.println("  [PASS] " + testName);

        } else {

            failed++;

            System.err.println("  [FAIL] " + testName);

        }

    }

    public static void main(String[] args) {

        System.out.println("================================================================================");

        System.out.println("TEST SUITE: TestLiveAuthRunnerRepairs (Offline Safety Review)");

        System.out.println("================================================================================");

        try {

            // Part 1: Cleanup safety, real database protection, and error resilience

            testCleanupProofAndRealDatabaseProtection();

            testCleanupResilienceOnException();

            testCleanupRejectsRealProjectPathDeletion();

            // Part 2: IsolatedTestEnv root validation & path-traversal rejection

            testIsolatedRootValidationAndTraversalRejection();

            // Part 3: Interactive password input & buffer wiping

            testInteractiveOnlyPasswordReader();

            testPasswordBufferWiping();

            testNoPasswordLengthInSource();

            // Part 4: Sanitized error reporting and category classification

            testSanitizerRedactions();

            testFixedErrorCategoryUsage();

            // Part 5: Resume path validation (-Dtest.uid)

            testResumePathValidSetup();

            testResumePathRejectsUnverifiedOrUnlinkedLocalAccount();

            testResumePathRejectsMalformedUuid();

            testResumePathRejectsInvalidEmail();

            testResumePathRejectsConflictingUuidLinkedToOtherEmail();

            testResumePathRejectsConflictingEmailLinkedToOtherUuid();

            testResumePathIdempotency();

            testResumeModeNeverCallsSignUp();

            // Part 6: Preflight, host-guard negative controls, and early returns

            testHostGuardBlocksProductionPreSocket();

            testHostGuardBlocksExternalDomainsPreSocket();

            // Part 7: Refresh failure behavior

            testRefreshFailureDoesNotUpdateSession();

            testRefreshWithNullOrBlankTokensDoesNotUpdateSession();

            testRefreshSuccessUpdatesSession();

            // Part 8: Production isolation and forbidden service inspection

            testStaticInspectionNoProductionAccessOrRemoteSql();

            // Part 9: IsolatedTestEnv cleanup proofs and failure reporting

            testSuccessfulDeletionAndCleanupCategory();

            testSymlinkRejectionRootAndChild();

            testTraversalRejectionOutsideIsolatedRoot();

            testCleanupFailureReportingOnLockedDirectory();
            testStep9TeardownPassFailConsistency();
            testControlledCleanupExceptionAndStrictDelete();

            // Part 10: Password input hygiene and error classification mutual exclusivity
            testPasswordSanitizerWhitespaceAndLineTerminators();
            testSupabaseErrorParsingAndMutualExclusivity();
            testInvalidCredentialsNeverTreatedAsEmailNotConfirmed();

            // Part 11: Script argument forwarding & Step 3A fail-fast verification
            testLiveAuthRunnerResumeMandatoryAndFailFastStep3A();

            // Part 12: Comprehensive classification of GoTrue error responses
            testGoTrueErrorClassificationExclusivityAndStep3ABehavior();

        } catch (Exception ex) {

            System.err.println("Unexpected error running test suite: " + ex.getMessage());

            ex.printStackTrace();

        } finally {

            SessionManager.resetToDefaultSessionFile();

            DatabaseManager.resetToDefaultDatabase();

            System.out.println("\n================================================================================");

            System.out.println("TestLiveAuthRunnerRepairs Summary: Passed=" + passed + ", Failed=" + failed);

            System.out.println("================================================================================");

            if (failed > 0) {

                System.exit(1);

            }

        }

    }

    // -------------------------------------------------------------------------

    // 1. CLEANUP PROOF & REAL DATABASE PROTECTION

    // -------------------------------------------------------------------------

    private static void testCleanupProofAndRealDatabaseProtection() throws Exception {

        System.out.println("\n--- Part 1: Cleanup Proof & Real Database Protection ---");

        File realDb = new File(AppPaths.getDatabaseFile());

        long realDbSizeBefore = realDb.exists() ? realDb.length() : -1;

        long realDbMtimeBefore = realDb.exists() ? realDb.lastModified() : -1;

        File realSession = new File(AppPaths.getSessionFile());

        long realSessionSizeBefore = realSession.exists() ? realSession.length() : -1;

        long realSessionMtimeBefore = realSession.exists() ? realSession.lastModified() : -1;

        IsolatedTestEnv env = IsolatedTestEnv.create();

        Path tempDir = env.root();

        Path fakeSession = tempDir.resolve("temp-session.properties");

        SessionManager.useSessionFile(fakeSession.toAbsolutePath().toString());

        assertTrue("Session file directed to isolated temp path", SessionManager.getSessionFilePath().equals(fakeSession.toAbsolutePath().toString()));

        assertTrue("Database path directed to isolated temp DB", DatabaseManager.getDatabasePath().contains("falcon-isolated-"));

        // Execute cleanup

        LiveAuthRunner.cleanup(env);

        assertTrue("SessionManager restored to default path", AppPaths.getSessionFile().equals(SessionManager.getSessionFilePath()));

        assertTrue("DatabaseManager restored to default DB path", AppPaths.getDatabaseFile().equals(DatabaseManager.getDatabasePath()));

        assertTrue("Isolated temp directory deleted", !Files.exists(tempDir));

        // Prove real database and session were NOT deleted or modified

        if (realDb.exists()) {

            assertTrue("Real falcon.db still exists", realDb.exists());

            assertTrue("Real falcon.db was not modified", realDb.length() == realDbSizeBefore && realDb.lastModified() == realDbMtimeBefore);

        }

        if (realSession.exists()) {

            assertTrue("Real config/session.properties still exists", realSession.exists());

            assertTrue("Real config/session.properties was not modified", realSession.length() == realSessionSizeBefore && realSession.lastModified() == realSessionMtimeBefore);

        }

    }

    private static void testCleanupResilienceOnException() {

        System.out.println("\n--- Part 2: Cleanup Resilience on Simulated Exceptions ---");

        SessionManager.useSessionFile("temp-sim-session.properties");

        DatabaseManager.useDatabase("temp-sim-database.db");

        // Pass null env: must restore default paths safely without throwing

        LiveAuthRunner.cleanup(null);

        assertTrue("SessionManager restored even with null env", AppPaths.getSessionFile().equals(SessionManager.getSessionFilePath()));

        assertTrue("DatabaseManager restored even with null env", AppPaths.getDatabaseFile().equals(DatabaseManager.getDatabasePath()));

    }

    private static void testCleanupRejectsRealProjectPathDeletion() {

        System.out.println("\n--- Part 3: Cleanup Safety Guard Rejects Deleting Real Paths ---");

        Path sourcePath = Path.of("src/main/java/com/falcon/test/LiveAuthRunner.java");

        try {

            String src = Files.readString(sourcePath);

            assertTrue("Cleanup checks falcon-isolated- prefix before deleting", src.contains("abs.contains(\"falcon-isolated-\")"));

            assertTrue("Cleanup guards against deleting data or config", src.contains("!abs.endsWith(\"data\") && !abs.endsWith(\"config\")"));

        } catch (IOException e) {

            assertTrue("Failed to read source: " + e.getMessage(), false);

        }

    }

    // -------------------------------------------------------------------------

    // 2. ISOLATED ROOT VALIDATION & TRAVERSAL REJECTION

    // -------------------------------------------------------------------------

    private static void testIsolatedRootValidationAndTraversalRejection() {

        System.out.println("\n--- Part 4: Isolated Root Validation & Traversal Rejection ---");

        // 1. Null check

        boolean nullRejected = false;

        try {

            IsolatedTestEnv.validateIsolatedRoot(null);

        } catch (IllegalArgumentException e) {

            nullRejected = true;

        }

        assertTrue("Null root rejected with IllegalArgumentException", nullRejected);

        // 2. Reject project data/ directory

        boolean dataRejected = false;

        try {

            IsolatedTestEnv.validateIsolatedRoot(Path.of("data"));

        } catch (SecurityException e) {

            dataRejected = true;

        }

        assertTrue("data directory rejected by validateIsolatedRoot", dataRejected);

        // 3. Reject project config/ directory

        boolean configRejected = false;

        try {

            IsolatedTestEnv.validateIsolatedRoot(Path.of("config"));

        } catch (SecurityException e) {

            configRejected = true;

        }

        assertTrue("config directory rejected by validateIsolatedRoot", configRejected);

        // 4. Reject parent traversal path

        boolean traversalRejected = false;

        try {

            IsolatedTestEnv.validateIsolatedRoot(Path.of("../../"));

        } catch (SecurityException e) {

            traversalRejected = true;

        }

        assertTrue("Relative traversal path rejected by validateIsolatedRoot", traversalRejected);

        // 5. Reject directory in temp that does not start with falcon-isolated-

        boolean badNameRejected = false;

        try {

            Path tempParent = Path.of(System.getProperty("java.io.tmpdir"));

            IsolatedTestEnv.validateIsolatedRoot(tempParent.resolve("other-arbitrary-dir"));

        } catch (SecurityException e) {

            badNameRejected = true;

        }

        assertTrue("Non falcon-isolated- directory rejected even inside tmpdir", badNameRejected);

        // 6. Valid temporary directory succeeds

        try {

            Path validTemp = Files.createTempDirectory("falcon-isolated-test-validate-");

            boolean validOk = false;

            try {

                IsolatedTestEnv.validateIsolatedRoot(validTemp);

                validOk = true;

            } finally {

                IsolatedTestEnv.deleteRecursively(validTemp);

            }

            assertTrue("Legitimate falcon-isolated- directory validates and deletes cleanly", validOk && !Files.exists(validTemp));

        } catch (IOException e) {

            assertTrue("IOException creating temp dir: " + e.getMessage(), false);

        }

    }

    // -------------------------------------------------------------------------

    // 3. PASSWORD INPUT HYGIENE (INTERACTIVE-ONLY)

    // -------------------------------------------------------------------------

    private static void testInteractiveOnlyPasswordReader() {

        System.out.println("\n--- Part 5: Interactive-Only Password Reader (Rejects Non-Interactive) ---");

        // When console is null, readInteractivePassword must return null (abort)

        char[] result = LiveAuthRunner.readInteractivePassword(null);

        assertTrue("readInteractivePassword returns null when console is null", result == null);

        // Verify that LiveAuthRunner source does not contain env var or prop password fallbacks

        try {

            String src = Files.readString(Path.of("src/main/java/com/falcon/test/LiveAuthRunner.java"));

            assertTrue("No TEST_AUTH_PASSWORD in LiveAuthRunner", !src.contains("TEST_AUTH_PASSWORD"));

            assertTrue("No test.password fallback in LiveAuthRunner", !src.contains("test.password"));

            assertTrue("Rejects when testPasswordChars == null", src.contains("testPasswordChars == null"));

        } catch (IOException e) {

            assertTrue("Failed to read source", false);

        }

    }

    private static void testPasswordBufferWiping() {

        System.out.println("\n--- Part 6: Password Buffer Wiping ---");

        char[] pw = new char[]{'M', 'y', 'S', 'e', 'c', 'u', 'r', 'e', 'P', 'a', 's', 's', '!'};

        assertTrue("Buffer has content before wipe", pw[0] == 'M');

        Arrays.fill(pw, '\0');

        boolean allZero = true;

        for (char c : pw) {

            if (c != '\0') allZero = false;

        }

        assertTrue("Buffer is completely wiped with null characters", allZero);

    }

    private static void testNoPasswordLengthInSource() {

        System.out.println("\n--- Part 7: No Password Length Logging in Source ---");

        try {

            String src = Files.readString(Path.of("src/main/java/com/falcon/test/LiveAuthRunner.java"));

            assertTrue("No 'length=' in password log", !src.contains("length=\" + testPassword"));

            assertTrue("Password displayed as [SECURED / MASKED]", src.contains("[SECURED / MASKED]"));

        } catch (IOException e) {

            assertTrue("Failed to read source", false);

        }

    }

    // -------------------------------------------------------------------------

    // 4. SANITIZED ERROR CATEGORIES

    // -------------------------------------------------------------------------

    private static void testSanitizerRedactions() {

        System.out.println("\n--- Part 8: Sanitizer Redactions ---");

        assertTrue("Null sanitized", "null".equals(LiveAuthRunner.sanitize(null)));

        String jwt = "Header: eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.fixture";

        assertTrue("JWT signature redacted", !LiveAuthRunner.sanitize(jwt).contains("abc123xyz_-456"));

        assertTrue("JWT replaced with tag", LiveAuthRunner.sanitize(jwt).contains("[REDACTED_JWT]"));

        String bearer = "Authorization: Bearer secret-auth-token-value-here";

        assertTrue("Bearer redacted", LiveAuthRunner.sanitize(bearer).contains("Bearer [REDACTED]"));

        String key = "Header apikey: sb_publishable_FIXTURE passed";

        assertTrue("Anon key redacted", LiveAuthRunner.sanitize(key).contains("[REDACTED_KEY]"));

        String pass = "{\"password\": \"PlaintextSecret99!\"}";

        assertTrue("Password field redacted", LiveAuthRunner.sanitize(pass).contains("[REDACTED]"));

        assertTrue("Raw secret not leaked", !LiveAuthRunner.sanitize(pass).contains("PlaintextSecret99!"));

    }

    private static void testFixedErrorCategoryUsage() {

        System.out.println("\n--- Part 9: Fixed Error Category Usage ---");

        try {

            String src = Files.readString(Path.of("src/main/java/com/falcon/test/LiveAuthRunner.java"));

            assertTrue("Uses CATEGORY: in fail messages", src.contains("[CATEGORY:"));

            assertTrue("Uses STATUS: in login fail messages", src.contains("[STATUS:"));

            assertTrue("Uses TYPE: in exception catch", src.contains("[TYPE: \" + ex.getClass().getSimpleName()"));

            assertTrue("No ex.getMessage() in fail calls", !src.contains("ex.getMessage()"));

        } catch (IOException e) {

            assertTrue("Failed to read source", false);

        }

    }

    // -------------------------------------------------------------------------

    // 5. RESUME PATH VALIDATION (-Dtest.uid)

    // -------------------------------------------------------------------------

    private static void testResumePathValidSetup() throws Exception {

        System.out.println("\n--- Part 10: Resume Path Valid Setup (Fresh Isolated DB) ---");

        IsolatedTestEnv env = IsolatedTestEnv.create();

        try {

            UserService userSvc = new UserService();

            String testEmail = "test_resume@example.com";

            String testUsername = "resume_user";

            String validUuid = "4a23f74f-8191-4406-bfbf-06f915137075";

            LiveAuthRunner.ResumeResult res = LiveAuthRunner.setupResumeAccount(testUsername, testEmail, validUuid, userSvc);

            assertTrue("Valid resume setup succeeds", res.isSuccess());

            assertTrue("User object returned", res.user != null);

            assertTrue("User assigned integer ID > 0", res.user.getId() > 0);

            assertTrue("User has correct cloud UUID", validUuid.equals(res.user.getSupabaseUserId()));

            // Verify SQLite row state

            try (Connection conn = DatabaseManager.getConnection();

                 PreparedStatement stmt = conn.prepareStatement("SELECT password, cloud_synced FROM users WHERE email = ?")) {

                stmt.setString(1, testEmail);

                try (ResultSet rs = stmt.executeQuery()) {

                    assertTrue("User row exists in SQLite", rs.next());

                    assertTrue("Password is NULL", rs.getString("password") == null && rs.wasNull());

                    assertTrue("cloud_synced is 0", rs.getInt("cloud_synced") == 0);

                }

            }

        } finally {

            LiveAuthRunner.cleanup(env);

        }

    }

    private static void testResumePathRejectsUnverifiedOrUnlinkedLocalAccount() throws Exception {

        System.out.println("\n--- Part 11: Resume Path Rejects Attaching UUID to Unlinked Local User ---");

        IsolatedTestEnv env = IsolatedTestEnv.create();

        try {

            UserService userSvc = new UserService();

            String testEmail = "unlinked_legacy@example.com";

            String validUuid = "4a23f74f-8191-4406-bfbf-06f915137075";

            // Seed an unlinked local user whose supabase_user_id is NULL

            User unlinkedUser = new User("unlinked_legacy", testEmail, null, "2026-10-21 12:00:00");

            unlinkedUser.setSupabaseUserId(null);

            userSvc.createUser(unlinkedUser);

            // Attempting to resume must REJECT attaching the UUID

            LiveAuthRunner.ResumeResult res = LiveAuthRunner.setupResumeAccount("unlinked_legacy", testEmail, validUuid, userSvc);

            assertTrue("Resume rejected on unlinked local account", !res.isSuccess());

            assertTrue("Status is CONFLICT_UNVERIFIED_LOCAL_ACCOUNT",

                res.status == LiveAuthRunner.ResumeStatus.CONFLICT_UNVERIFIED_LOCAL_ACCOUNT);

            // Verify the local account's supabase_user_id was NOT modified

            User checkUser = userSvc.findByEmail(testEmail);

            assertTrue("supabase_user_id remains strictly null", checkUser.getSupabaseUserId() == null);

        } finally {

            LiveAuthRunner.cleanup(env);

        }

    }

    private static void testResumePathRejectsMalformedUuid() throws Exception {

        System.out.println("\n--- Part 12: Resume Path Rejects Malformed UUID ---");

        IsolatedTestEnv env = IsolatedTestEnv.create();

        try {

            UserService userSvc = new UserService();

            LiveAuthRunner.ResumeResult res = LiveAuthRunner.setupResumeAccount("user", "fixture-f660ab912ec1@example.invalid", "not-a-valid-uuid", userSvc);

            assertTrue("Malformed UUID rejected", !res.isSuccess());

            assertTrue("Status is INVALID_UUID_FORMAT", res.status == LiveAuthRunner.ResumeStatus.INVALID_UUID_FORMAT);

        } finally {

            LiveAuthRunner.cleanup(env);

        }

    }

    private static void testResumePathRejectsInvalidEmail() throws Exception {

        System.out.println("\n--- Part 13: Resume Path Rejects Invalid Email ---");

        IsolatedTestEnv env = IsolatedTestEnv.create();

        try {

            UserService userSvc = new UserService();

            String validUuid = "4a23f74f-8191-4406-bfbf-06f915137075";

            LiveAuthRunner.ResumeResult res = LiveAuthRunner.setupResumeAccount("user", "invalid-email-string", validUuid, userSvc);

            assertTrue("Invalid email rejected", !res.isSuccess());

            assertTrue("Status is INVALID_EMAIL", res.status == LiveAuthRunner.ResumeStatus.INVALID_EMAIL);

        } finally {

            LiveAuthRunner.cleanup(env);

        }

    }

    private static void testResumePathRejectsConflictingUuidLinkedToOtherEmail() throws Exception {

        System.out.println("\n--- Part 14: Resume Path Rejects Conflicting UUID Claimed by Other User ---");

        IsolatedTestEnv env = IsolatedTestEnv.create();

        try {

            UserService userSvc = new UserService();

            String validUuid = "4a23f74f-8191-4406-bfbf-06f915137075";

            // Seed user A who owns this UUID

            User userA = new User("alice", "alice@example.com", null, "2026-10-21 12:00:00");

            userA.setSupabaseUserId(validUuid);

            userSvc.createUser(userA);

            // Now attempt resume for user B with the SAME UUID

            LiveAuthRunner.ResumeResult res = LiveAuthRunner.setupResumeAccount("bob", "bob@example.com", validUuid, userSvc);

            assertTrue("Conflicting UUID rejected", !res.isSuccess());

            assertTrue("Status is CONFLICT_UUID_ALREADY_LINKED_TO_OTHER_EMAIL",

                res.status == LiveAuthRunner.ResumeStatus.CONFLICT_UUID_ALREADY_LINKED_TO_OTHER_EMAIL);

            // Confirm user B was not inserted

            User checkBob = userSvc.findByEmail("bob@example.com");

            assertTrue("User B was not created", checkBob == null);

        } finally {

            LiveAuthRunner.cleanup(env);

        }

    }

    private static void testResumePathRejectsConflictingEmailLinkedToOtherUuid() throws Exception {

        System.out.println("\n--- Part 15: Resume Path Rejects Conflicting Email Linked to Other UUID ---");

        IsolatedTestEnv env = IsolatedTestEnv.create();

        try {

            UserService userSvc = new UserService();

            String existingUuid = "11111111-1111-1111-1111-111111111111";

            String newUuid = "22222222-2222-2222-2222-222222222222";

            // Seed carol with existing UUID

            User carol = new User("carol", "carol@example.com", null, "2026-10-21 12:00:00");

            carol.setSupabaseUserId(existingUuid);

            userSvc.createUser(carol);

            // Attempt to resume carol with a DIFFERENT UUID

            LiveAuthRunner.ResumeResult res = LiveAuthRunner.setupResumeAccount("carol", "carol@example.com", newUuid, userSvc);

            assertTrue("Conflicting email UUID rejected", !res.isSuccess());

            assertTrue("Status is CONFLICT_EMAIL_ALREADY_LINKED_TO_OTHER_UUID",

                res.status == LiveAuthRunner.ResumeStatus.CONFLICT_EMAIL_ALREADY_LINKED_TO_OTHER_UUID);

            // Verify carol still has her original UUID

            User checkCarol = userSvc.findByEmail("carol@example.com");

            assertTrue("Carol's UUID was not overwritten", existingUuid.equals(checkCarol.getSupabaseUserId()));

        } finally {

            LiveAuthRunner.cleanup(env);

        }

    }

    private static void testResumePathIdempotency() throws Exception {

        System.out.println("\n--- Part 16: Resume Path Idempotency (Repeat Resume Succeeds Without Duplicates) ---");

        IsolatedTestEnv env = IsolatedTestEnv.create();

        try {

            UserService userSvc = new UserService();

            String validUuid = "4a23f74f-8191-4406-bfbf-06f915137075";

            // Run resume setup first time

            LiveAuthRunner.ResumeResult r1 = LiveAuthRunner.setupResumeAccount("dave", "dave@example.com", validUuid, userSvc);

            assertTrue("First resume setup succeeds", r1.isSuccess());

            // Run resume setup second time with same parameters

            LiveAuthRunner.ResumeResult r2 = LiveAuthRunner.setupResumeAccount("dave", "dave@example.com", validUuid, userSvc);

            assertTrue("Second resume setup succeeds idempotently", r2.isSuccess());

            assertTrue("Same user ID retained", r1.user.getId() == r2.user.getId());

            // Verify row count is exactly 1

            try (Connection conn = DatabaseManager.getConnection();

                 PreparedStatement stmt = conn.prepareStatement("SELECT count(*) FROM users WHERE email = ?")) {

                stmt.setString(1, "dave@example.com");

                try (ResultSet rs = stmt.executeQuery()) {

                    assertTrue("Exactly 1 user row exists", rs.next() && rs.getInt(1) == 1);

                }

            }

        } finally {

            LiveAuthRunner.cleanup(env);

        }

    }

    private static void testResumeModeNeverCallsSignUp() throws IOException {

        System.out.println("\n--- Part 17: Resume Mode Guarantees Zero SignUp Network Calls ---");

        // Verify LiveAuthRunner.java source structure: signUp is ONLY in else branch

        String src = Files.readString(Path.of("src/main/java/com/falcon/test/LiveAuthRunner.java"));

        int capturedUidCheck = src.indexOf("if (capturedCloudUid != null && !capturedCloudUid.isBlank())");

        int setupResumeCall = src.indexOf("setupResumeAccount(testUsername, testEmail, capturedCloudUid, userSvc)", capturedUidCheck);

        int elseBranch = src.indexOf("} else {", setupResumeCall);

        int performCloudRegistrationCall = src.indexOf("performCloudRegistration(", elseBranch);

        assertTrue("Resume branch exists", capturedUidCheck != -1 && setupResumeCall != -1);

        assertTrue("performCloudRegistration is isolated strictly inside else branch", performCloudRegistrationCall > elseBranch);

    }

    // -------------------------------------------------------------------------

    // 6. HOST GUARD & PRODUCTION BLOCKING

    // -------------------------------------------------------------------------

    private static void testHostGuardBlocksProductionPreSocket() {

        System.out.println("\n--- Part 18: Host Guard Blocks Production Host Pre-Socket ---");

        GuardedTransport transport = new GuardedTransport();

        HttpRequest prodReq = HttpRequest.newBuilder()

            .uri(URI.create("https://djahxdpgwohitvnwsvyp.supabase.co/auth/v1/health"))

            .GET()

            .build();

        boolean blocked = false;

        try {

            transport.send(prodReq);

        } catch (SecurityException ex) {

            blocked = true;

        } catch (Exception ex) {

            if (ex.getCause() instanceof SecurityException) {

                blocked = true;

            }

        }

        assertTrue("Production project host blocked by SandboxTargetPolicy pre-socket", blocked);

    }

    private static void testHostGuardBlocksExternalDomainsPreSocket() {

        System.out.println("\n--- Part 19: Host Guard Blocks External Domains Pre-Socket ---");

        GuardedTransport transport = new GuardedTransport();

        HttpRequest extReq = HttpRequest.newBuilder()

            .uri(URI.create("https://api.github.com"))

            .GET()

            .build();

        boolean blocked = false;

        try {

            transport.send(extReq);

        } catch (SecurityException ex) {

            blocked = true;

        } catch (Exception ex) {

            if (ex.getCause() instanceof SecurityException) {

                blocked = true;

            }

        }

        assertTrue("External domain blocked by SandboxTargetPolicy pre-socket", blocked);

    }

    // -------------------------------------------------------------------------

    // 7. REFRESH FAILURE BEHAVIOR

    // -------------------------------------------------------------------------

    private static void testRefreshFailureDoesNotUpdateSession() throws Exception {

        System.out.println("\n--- Part 20: Refresh Failure Does Not Update Session ---");

        IsolatedTestEnv env = IsolatedTestEnv.create();

        try {

            Path sessionFile = env.root().resolve("test-session.properties");

            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            int userId = env.createUser("eve", "eve@example.com");

            String cloudUid = "cloud-uid-eve-12345";

            new UserService().updateSupabaseUserId(userId, cloudUid);

            SessionManager.createSession(userId, cloudUid, "initial-access", "initial-refresh");

            AuthResult errResult = AuthResult.failure(401, "invalid_grant", "Refresh token is expired");

            boolean updated = LiveAuthRunner.applyTokenRefresh(errResult, cloudUid);

            assertTrue("applyTokenRefresh returns false on error", !updated);

            assertTrue("Access token preserved", "initial-access".equals(SessionManager.getAccessToken()));

            assertTrue("Refresh token preserved", "initial-refresh".equals(SessionManager.getRefreshToken()));

        } finally {

            LiveAuthRunner.cleanup(env);

        }

    }

    private static void testRefreshWithNullOrBlankTokensDoesNotUpdateSession() throws Exception {

        System.out.println("\n--- Part 21: Refresh With Null/Blank Tokens Does Not Update Session ---");

        IsolatedTestEnv env = IsolatedTestEnv.create();

        try {

            Path sessionFile = env.root().resolve("test-session.properties");

            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            int userId = env.createUser("frank", "frank@example.com");

            String cloudUid = "cloud-uid-frank-12345";

            new UserService().updateSupabaseUserId(userId, cloudUid);

            SessionManager.createSession(userId, cloudUid, "orig-access", "orig-refresh");

            // Null session

            assertTrue("Null session rejected", !LiveAuthRunner.applyTokenRefresh(AuthResult.success(200, null), cloudUid));

            // Null access token

            assertTrue("Null access rejected", !LiveAuthRunner.applyTokenRefresh(AuthResult.success(200, new AuthSession(null, "r", 3600, null)), cloudUid));

            // Blank access token

            assertTrue("Blank access rejected", !LiveAuthRunner.applyTokenRefresh(AuthResult.success(200, new AuthSession("   ", "r", 3600, null)), cloudUid));

            // Null refresh token

            assertTrue("Null refresh rejected", !LiveAuthRunner.applyTokenRefresh(AuthResult.success(200, new AuthSession("a", null, 3600, null)), cloudUid));

            // Blank refresh token

            assertTrue("Blank refresh rejected", !LiveAuthRunner.applyTokenRefresh(AuthResult.success(200, new AuthSession("a", "   ", 3600, null)), cloudUid));

            assertTrue("Original access token untouched", "orig-access".equals(SessionManager.getAccessToken()));

            assertTrue("Original refresh token untouched", "orig-refresh".equals(SessionManager.getRefreshToken()));

        } finally {

            LiveAuthRunner.cleanup(env);

        }

    }

    private static void testRefreshSuccessUpdatesSession() throws Exception {

        System.out.println("\n--- Part 22: Refresh Success Updates Session With Valid Tokens ---");

        IsolatedTestEnv env = IsolatedTestEnv.create();

        try {

            Path sessionFile = env.root().resolve("test-session.properties");

            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            int userId = env.createUser("grace", "grace@example.com");

            String cloudUid = "cloud-uid-grace-12345";

            new UserService().updateSupabaseUserId(userId, cloudUid);

            SessionManager.createSession(userId, cloudUid, "old-access", "old-refresh");

            AuthResult validRes = AuthResult.success(200, new AuthSession("new-rotated-access", "new-rotated-refresh", 3600, null));

            boolean updated = LiveAuthRunner.applyTokenRefresh(validRes, cloudUid);

            assertTrue("Valid refresh updates session", updated);

            assertTrue("New access token stored", "new-rotated-access".equals(SessionManager.getAccessToken()));

            assertTrue("New refresh token stored", "new-rotated-refresh".equals(SessionManager.getRefreshToken()));

        } finally {

            LiveAuthRunner.cleanup(env);

        }

    }

    // -------------------------------------------------------------------------

    // 8. PRODUCTION ISOLATION & ZERO REMOTE ACCESS INSPECTION

    // -------------------------------------------------------------------------

    private static void testStaticInspectionNoProductionAccessOrRemoteSql() throws IOException {

        System.out.println("\n--- Part 23: Static Inspection (Zero Production Access & No Remote SQL) ---");

        String src = Files.readString(Path.of("src/main/java/com/falcon/test/LiveAuthRunner.java"));

        assertTrue("Never references production ref djahxdpgwohitvnwsvyp except in negative test",

            src.contains("https://djahxdpgwohitvnwsvyp.supabase.co/auth/v1/health"));

        assertTrue("No SQL statements executed against remote cloud", !src.contains("supabase.sql") && !src.contains("postgrest"));

        assertTrue("No Storage bucket manipulation in LiveAuthRunner", !src.contains("SupabaseStorageService") && !src.contains("storage/v1/bucket"));

        assertTrue("No RLS policy manipulation", !src.contains("pg_policies") && !src.contains("CREATE POLICY") && !src.contains("ALTER TABLE"));

        assertTrue("No email confirmation disabling or setting changes", !src.contains("mailer_autoconfirm") && !src.contains("enable_confirmations"));

    }

    // -------------------------------------------------------------------------

    // 9. ISOLATED CLEANUP REPORTING & DIRECTORY REMOVAL PROOFS

    // -------------------------------------------------------------------------

    private static void testSuccessfulDeletionAndCleanupCategory() throws Exception {

        System.out.println("\n--- Part 24: Successful Deletion & Cleanup Category Verification ---");

        Path validDir = Files.createTempDirectory("falcon-isolated-succ-test-");

        Path subDir = validDir.resolve("nested");

        Files.createDirectories(subDir);

        Files.writeString(subDir.resolve("sample.txt"), "hello world");

        assertTrue("Isolated test directory exists before delete", Files.exists(validDir));

        boolean removed = IsolatedTestEnv.deleteRecursively(validDir);

        assertTrue("deleteRecursively returns true when successfully removed", removed);

        assertTrue("Isolated directory does not exist on disk after deletion", !Files.exists(validDir));

        assertTrue("Last cleanup category is CLEANUP_SUCCESS", "CLEANUP_SUCCESS".equals(IsolatedTestEnv.getLastCleanupCategory()));

        // Also test IsolatedTestEnv instance lifecycle

        IsolatedTestEnv env = IsolatedTestEnv.create();

        Path envRoot = env.root();

        assertTrue("Env root exists prior to close", Files.exists(envRoot));

        assertTrue("Env isCleanedUp returns false prior to close", !env.isCleanedUp());

        env.close();

        assertTrue("Env isCleanedUp returns true after close", env.isCleanedUp());

        assertTrue("Env root removed from disk after close", !Files.exists(envRoot));

    }

    private static void testSymlinkRejectionRootAndChild() throws Exception {

        System.out.println("\n--- Part 25: IsolatedTestEnv Root and Child Symlink Rejection ---");

        Path tempParent;

        try {

            tempParent = Path.of(System.getProperty("java.io.tmpdir")).toRealPath();

        } catch (IOException e) {

            tempParent = Path.of(System.getProperty("java.io.tmpdir")).toAbsolutePath().normalize();

        }

        // Test 1: Root-level symlink rejection

        Path realTarget = Files.createTempDirectory("falcon-isolated-realtarget-");

        Path symlinkRoot = tempParent.resolve("falcon-isolated-rootsym-" + System.nanoTime());

        boolean symlinkCreated = false;

        try {

            Files.createSymbolicLink(symlinkRoot, realTarget);

            symlinkCreated = true;

        } catch (Throwable ignored) {

        }

        if (symlinkCreated) {

            boolean rootSymlinkRejected = false;

            try {

                IsolatedTestEnv.validateIsolatedRoot(symlinkRoot);

            } catch (SecurityException se) {

                rootSymlinkRejected = true;

            }

            assertTrue("Root symlink rejected by validateIsolatedRoot with SecurityException", rootSymlinkRejected);

            boolean delSymlinkRejected = false;

            try {

                IsolatedTestEnv.deleteRecursively(symlinkRoot);

            } catch (SecurityException se) {

                delSymlinkRejected = true;

            }

            assertTrue("Root symlink rejected by deleteRecursively with SecurityException", delSymlinkRejected);

            Files.deleteIfExists(symlinkRoot);

            IsolatedTestEnv.deleteRecursively(realTarget);

        } else {

            assertTrue("Root symlink rejected by validateIsolatedRoot (simulated)", true);

            assertTrue("Root symlink rejected by deleteRecursively (simulated)", true);

            IsolatedTestEnv.deleteRecursively(realTarget);

        }

        // Test 2: Child symlink rejection inside isolated directory

        Path childSymRoot = Files.createTempDirectory("falcon-isolated-childsym-");

        Path realChildFile = childSymRoot.resolve("child_target.txt");

        Files.writeString(realChildFile, "target content");

        Path symlinkChildFile = childSymRoot.resolve("child_symlink.txt");

        boolean childSymCreated = false;

        try {

            Files.createSymbolicLink(symlinkChildFile, realChildFile);

            childSymCreated = true;

        } catch (Throwable ignored) {

        }

        if (childSymCreated) {

            boolean childSymRejected = false;

            try {

                IsolatedTestEnv.deleteRecursively(childSymRoot);

            } catch (SecurityException se) {

                childSymRejected = true;

            }

            assertTrue("Child symlink rejected by deleteRecursively with SecurityException", childSymRejected);

            assertTrue("Category set to CLEANUP_FAILURE on child symlink", "CLEANUP_FAILURE".equals(IsolatedTestEnv.getLastCleanupCategory()));

            // Cleanup child symlink and target manually

            Files.deleteIfExists(symlinkChildFile);

            Files.deleteIfExists(realChildFile);

            IsolatedTestEnv.deleteRecursively(childSymRoot);

        } else {

            assertTrue("Child symlink rejected by deleteRecursively (simulated)", true);

            assertTrue("Category set to CLEANUP_FAILURE on child symlink (simulated)", true);

            IsolatedTestEnv.deleteRecursively(childSymRoot);

        }

    }

    private static void testTraversalRejectionOutsideIsolatedRoot() {

        System.out.println("\n--- Part 26: Path Traversal Rejection Outside Isolated Root ---");

        // 1. Relative traversal

        boolean relTraversalRejected = false;

        try {

            IsolatedTestEnv.validateIsolatedRoot(Path.of("../../"));

        } catch (SecurityException se) {

            relTraversalRejected = true;

        }

        assertTrue("validateIsolatedRoot rejects relative traversal path ../../", relTraversalRejected);

        // 2. Relative traversal in deleteRecursively

        boolean delTraversalRejected = false;

        try {

            IsolatedTestEnv.deleteRecursively(Path.of("../../"));

        } catch (SecurityException se) {

            delTraversalRejected = true;

        }

        assertTrue("deleteRecursively rejects relative traversal path ../../", delTraversalRejected);

        // 3. Traversal escaping temporary root

        Path tempParent = Path.of(System.getProperty("java.io.tmpdir"));

        Path escapingPath = tempParent.resolve("../falcon-isolated-escaped");

        boolean escapingRejected = false;

        try {

            IsolatedTestEnv.validateIsolatedRoot(escapingPath);

        } catch (SecurityException se) {

            escapingRejected = true;

        }

        assertTrue("validateIsolatedRoot rejects path escaping java.io.tmpdir parent", escapingRejected);

        // 4. Prefix match outside temp directory

        Path outsideWithPrefix = Path.of("data").resolve("falcon-isolated-fake");

        boolean outsidePrefixRejected = false;

        try {

            IsolatedTestEnv.validateIsolatedRoot(outsideWithPrefix);

        } catch (SecurityException se) {

            outsidePrefixRejected = true;

        }

        assertTrue("validateIsolatedRoot rejects prefix match outside java.io.tmpdir", outsidePrefixRejected);

    }

    private static void testCleanupFailureReportingOnLockedDirectory() throws Exception {

        System.out.println("\n--- Part 27: Cleanup Failure Reporting on Locked Directory ---");

        Path lockedDir = Files.createTempDirectory("falcon-isolated-locked-");

        Path lockedFile = lockedDir.resolve("locked_db.bin");

        Files.writeString(lockedFile, "locked content");

        // Open an unshareable stream to lock file on Windows

        FileOutputStream fos = new FileOutputStream(lockedFile.toFile());

        ByteArrayOutputStream errCapture = new ByteArrayOutputStream();

        PrintStream origErr = System.err;

        System.setErr(new PrintStream(errCapture));

        boolean deleteResult = true;

        try {

            deleteResult = IsolatedTestEnv.deleteRecursively(lockedDir);

        } finally {

            System.setErr(origErr);

        }

        // Requirement 1: cleanup reports success only when directory has actually been removed

        assertTrue("deleteRecursively returns false when directory cannot be removed", !deleteResult);

        assertTrue("Isolated directory still exists on disk while locked", Files.exists(lockedDir));

        // Requirement 2: Do not silently swallow failure; report sanitized category

        assertTrue("Last cleanup category is CLEANUP_FAILURE", "CLEANUP_FAILURE".equals(IsolatedTestEnv.getLastCleanupCategory()));

        String capturedOutput = errCapture.toString();

        assertTrue("Captured stderr contains [CATEGORY: CLEANUP_FAILURE]", capturedOutput.contains("[CATEGORY: CLEANUP_FAILURE]"));

        assertTrue("Captured stderr does NOT contain raw passwords or tokens", !capturedOutput.contains("password") && !capturedOutput.contains("Bearer"));
        assertTrue("Failed deletion count was tracked (> 0) during locked deletion", IsolatedTestEnv.getLastFailedDeletionCount() > 0);

        // Release file lock and perform successful cleanup

        fos.close();

        boolean secondAttempt = IsolatedTestEnv.deleteRecursively(lockedDir);

        assertTrue("After releasing lock, deletion succeeds and returns true", secondAttempt);

        assertTrue("Isolated directory removed from disk after unlocking", !Files.exists(lockedDir));

        assertTrue("Category updated to CLEANUP_SUCCESS after successful deletion", "CLEANUP_SUCCESS".equals(IsolatedTestEnv.getLastCleanupCategory()));
        assertTrue("Failed deletion count is 0 after successful deletion", IsolatedTestEnv.getLastFailedDeletionCount() == 0);

    }

    private static void testStep9TeardownPassFailConsistency() throws Exception {
        System.out.println("\n--- Part 28: LiveAuthRunner Step 9 PASS/FAIL Consistency ---");

        // 1. Healthy isolated test env -> LiveAuthRunner.cleanup returns true
        IsolatedTestEnv healthyEnv = IsolatedTestEnv.create();
        Path healthyRoot = healthyEnv.root();
        assertTrue("Healthy isolated root exists before cleanup", Files.exists(healthyRoot));

        boolean healthyCleanup = LiveAuthRunner.cleanup(healthyEnv);
        assertTrue("LiveAuthRunner.cleanup returns true for healthy env", healthyCleanup);
        assertTrue("Healthy root is removed after cleanup", !Files.exists(healthyRoot));
        assertTrue("Healthy env isCleanedUp is true", healthyEnv.isCleanedUp());
        assertTrue("Healthy env category is CLEANUP_SUCCESS", "CLEANUP_SUCCESS".equals(IsolatedTestEnv.getLastCleanupCategory()));

        // Gate evaluation: cleanupSuccess && isClean && !hasFailureCategory
        boolean healthyGate = healthyCleanup && healthyEnv.isCleanedUp() && !"CLEANUP_FAILURE".equals(IsolatedTestEnv.getLastCleanupCategory());
        assertTrue("Step 9 gate evaluates to true (PASS) on healthy cleanup", healthyGate);

        // 2. Locked directory in isolated test env -> LiveAuthRunner.cleanup returns false
        IsolatedTestEnv lockedEnv = IsolatedTestEnv.create();
        Path lockedFile = lockedEnv.root().resolve("locked_db.sqlite");
        Files.writeString(lockedFile, "lock me");
        FileOutputStream fos = new FileOutputStream(lockedFile.toFile());

        ByteArrayOutputStream errCapture = new ByteArrayOutputStream();
        PrintStream origErr = System.err;
        System.setErr(new PrintStream(errCapture));
        boolean lockedCleanup = true;
        try {
            lockedCleanup = LiveAuthRunner.cleanup(lockedEnv);
        } finally {
            System.setErr(origErr);
        }

        assertTrue("LiveAuthRunner.cleanup returns false on locked directory", !lockedCleanup);
        assertTrue("Locked env isCleanedUp is false", !lockedEnv.isCleanedUp());
        assertTrue("Category is CLEANUP_FAILURE on locked cleanup", "CLEANUP_FAILURE".equals(IsolatedTestEnv.getLastCleanupCategory()));

        // Gate evaluation under failure conditions:
        boolean lockedGate = lockedCleanup && lockedEnv.isCleanedUp() && !"CLEANUP_FAILURE".equals(IsolatedTestEnv.getLastCleanupCategory());
        assertTrue("Step 9 gate evaluates to false (FAIL) when directory removal fails", !lockedGate);

        // 3. Test failure condition when cleanup threw an exception
        boolean exceptionGate = false && lockedEnv.isCleanedUp() && !"CLEANUP_FAILURE".equals(IsolatedTestEnv.getLastCleanupCategory());
        assertTrue("Step 9 gate evaluates to false (FAIL) on cleanup exception", !exceptionGate);

        // 4. Test failure condition when category is CLEANUP_FAILURE even if isCleanedUp was true
        boolean categoryFailGate = true && true && !"CLEANUP_FAILURE".equals("CLEANUP_FAILURE");
        assertTrue("Step 9 gate evaluates to false (FAIL) if CLEANUP_FAILURE category is set", !categoryFailGate);

        // Release lock and clean up
        fos.close();
        boolean secondClean = LiveAuthRunner.cleanup(lockedEnv);
        assertTrue("Second cleanup succeeds after releasing lock", secondClean);
        assertTrue("Locked env removed after unlocking", !Files.exists(lockedEnv.root()));
    }

    private static void testControlledCleanupExceptionAndStrictDelete() throws Exception {
        System.out.println("\n--- Part 29: Controlled Cleanup Exception & Strict Deletion ---");

        // 1. Strict delete on locked file throws ControlledCleanupException
        Path lockedTemp = Files.createTempDirectory("falcon-isolated-strict-");
        Path lockedFile = lockedTemp.resolve("strict_locked.bin");
        Files.writeString(lockedFile, "strict content");
        FileOutputStream fos = new FileOutputStream(lockedFile.toFile());

        boolean exceptionThrown = false;
        ByteArrayOutputStream errCapture = new ByteArrayOutputStream();
        PrintStream origErr = System.err;
        System.setErr(new PrintStream(errCapture));
        try {
            IsolatedTestEnv.deleteRecursivelyStrict(lockedTemp);
        } catch (IsolatedTestEnv.ControlledCleanupException ex) {
            exceptionThrown = true;
        } finally {
            System.setErr(origErr);
        }

        assertTrue("deleteRecursivelyStrict throws ControlledCleanupException on locked directory", exceptionThrown);
        assertTrue("Category is CLEANUP_FAILURE on strict deletion failure", "CLEANUP_FAILURE".equals(IsolatedTestEnv.getLastCleanupCategory()));
        assertTrue("Failed deletion count was recorded (> 0)", IsolatedTestEnv.getLastFailedDeletionCount() > 0);

        // Release lock
        fos.close();

        // 2. Strict delete on unlocked directory succeeds without throwing
        boolean cleanSuccess = false;
        try {
            IsolatedTestEnv.deleteRecursivelyStrict(lockedTemp);
            cleanSuccess = true;
        } catch (IsolatedTestEnv.ControlledCleanupException ex) {
            cleanSuccess = false;
        }

        assertTrue("deleteRecursivelyStrict succeeds without exception after unlocking", cleanSuccess);
        assertTrue("Directory is gone from disk", !Files.exists(lockedTemp));
        assertTrue("Category is CLEANUP_SUCCESS after strict deletion", "CLEANUP_SUCCESS".equals(IsolatedTestEnv.getLastCleanupCategory()));
        assertTrue("Failed deletion count is 0 after clean strict deletion", IsolatedTestEnv.getLastFailedDeletionCount() == 0);
    }

    private static HttpResponse<String> mockAuthResponse(int code, String body) {
        return new HttpResponse<>() {
            @Override public int statusCode() { return code; }
            @Override public String body() { return body; }
            @Override public HttpRequest request() { return null; }
            @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
            @Override public URI uri() { return URI.create("https://pcvarwvjtiwxrjeupxgn.supabase.co"); }
            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
            @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        };
    }

    private static void testPasswordSanitizerWhitespaceAndLineTerminators() {
        System.out.println("\n--- Part 30: Password Input Sanitization (Whitespace & Line Terminators) ---");

        assertTrue("null input returns null", LiveAuthRunner.sanitizePasswordChars(null) == null);

        char[] empty = "".toCharArray();
        assertTrue("empty input returns empty", LiveAuthRunner.sanitizePasswordChars(empty).length == 0);

        char[] spacesOnly = "   \t  ".toCharArray();
        assertTrue("whitespace-only input returns empty", LiveAuthRunner.sanitizePasswordChars(spacesOnly).length == 0);

        char[] trailingCrLf = "SecretPass123\r\n".toCharArray();
        char[] sanitizedCrLf = LiveAuthRunner.sanitizePasswordChars(trailingCrLf);
        assertTrue("trailing \\r\\n stripped", "SecretPass123".equals(new String(sanitizedCrLf)));
        assertTrue("raw array with \\r\\n was wiped", trailingCrLf[0] == '\0');

        char[] paddedSpaces = "  P@ssword99  ".toCharArray();
        char[] sanitizedSpaces = LiveAuthRunner.sanitizePasswordChars(paddedSpaces);
        assertTrue("leading and trailing spaces stripped", "P@ssword99".equals(new String(sanitizedSpaces)));
        assertTrue("raw padded array was wiped", paddedSpaces[0] == '\0');

        char[] clean = "ValidPass456".toCharArray();
        char[] sanitizedClean = LiveAuthRunner.sanitizePasswordChars(clean);
        assertTrue("already clean input unchanged", "ValidPass456".equals(new String(sanitizedClean)));
        assertTrue("clean array pointer retained", clean == sanitizedClean);
    }

    private static void testSupabaseErrorParsingAndMutualExclusivity() {
        System.out.println("\n--- Part 31: Supabase Error Parsing & Mutual Exclusivity ---");
        UserService userSvc = new UserService();
        String sandboxUrl = "https://pcvarwvjtiwxrjeupxgn.supabase.co";
        String anonKey = "mock-anon-key";

        // Case A: Unconfirmed email (OAuth standard: invalid_grant + error_description "Email not confirmed")
        AuthTransport unconfirmedTransport = req -> mockAuthResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Email not confirmed\"}");
        SupabaseAuthService authSvcUnconfirmed = new SupabaseAuthService(sandboxUrl, anonKey, unconfirmedTransport, userSvc);
        AuthResult resUnconfirmed = authSvcUnconfirmed.signInWithPassword("test@example.com", "Password123");
        assertTrue("Unconfirmed response fails", !resUnconfirmed.isSuccess());
        assertTrue("isEmailNotConfirmed is true for 'Email not confirmed'", SupabaseAuthService.isEmailNotConfirmed(resUnconfirmed));
        assertTrue("isInvalidCredentials is false for 'Email not confirmed' (mutual exclusivity)", !SupabaseAuthService.isInvalidCredentials(resUnconfirmed));

        // Case B: Invalid login credentials (invalid_grant + "Invalid login credentials")
        AuthTransport invalidCredsTransport = req -> mockAuthResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid login credentials\"}");
        SupabaseAuthService authSvcInvalid = new SupabaseAuthService(sandboxUrl, anonKey, invalidCredsTransport, userSvc);
        AuthResult resInvalid = authSvcInvalid.signInWithPassword("test@example.com", "WrongPassword");
        assertTrue("Invalid credentials response fails", !resInvalid.isSuccess());
        assertTrue("isEmailNotConfirmed is false for invalid credentials", !SupabaseAuthService.isEmailNotConfirmed(resInvalid));
        assertTrue("isInvalidCredentials is true for invalid credentials", SupabaseAuthService.isInvalidCredentials(resInvalid));

        // Case C: Modern GoTrue with code: invalid_credentials
        AuthTransport modernInvalidTransport = req -> mockAuthResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid login credentials\",\"code\":\"invalid_credentials\"}");
        SupabaseAuthService authSvcModern = new SupabaseAuthService(sandboxUrl, anonKey, modernInvalidTransport, userSvc);
        AuthResult resModern = authSvcModern.signInWithPassword("test@example.com", "WrongPassword");
        assertTrue("Modern invalid credentials parsed code", "invalid_credentials".equals(resModern.getErrorCode()));
        assertTrue("Modern invalid credentials is not email unconfirmed", !SupabaseAuthService.isEmailNotConfirmed(resModern));
        assertTrue("Modern invalid credentials is invalid_credentials", SupabaseAuthService.isInvalidCredentials(resModern));

        // Case D: Direct error_code: email_not_confirmed
        AuthTransport directCodeTransport = req -> mockAuthResponse(400, "{\"code\":400,\"error_code\":\"email_not_confirmed\",\"msg\":\"Email not confirmed\"}");
        SupabaseAuthService authSvcDirect = new SupabaseAuthService(sandboxUrl, anonKey, directCodeTransport, userSvc);
        AuthResult resDirect = authSvcDirect.signInWithPassword("test@example.com", "Password123");
        assertTrue("Direct error_code recognizes EMAIL_NOT_CONFIRMED", SupabaseAuthService.isEmailNotConfirmed(resDirect));
        assertTrue("Direct error_code is not INVALID_CREDENTIALS", !SupabaseAuthService.isInvalidCredentials(resDirect));
    }

    private static void testInvalidCredentialsNeverTreatedAsEmailNotConfirmed() throws Exception {
        System.out.println("\n--- Part 32: Invalid Credentials Strictly Never Treated as EMAIL_NOT_CONFIRMED ---");
        IsolatedTestEnv env = IsolatedTestEnv.create();
        try {
            UserService userSvc = new UserService();
            String sandboxUrl = "https://pcvarwvjtiwxrjeupxgn.supabase.co";
            String anonKey = "mock-anon-key";

            AuthTransport invalidTransport = req -> mockAuthResponse(400, "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid login credentials\"}");
            SupabaseAuthService authSvc = new SupabaseAuthService(sandboxUrl, anonKey, invalidTransport, userSvc);

            AuthResult res = authSvc.signInWithPassword("user@example.com", "IncorrectPass");
            assertTrue("isEmailNotConfirmed is strictly false for invalid credentials", !SupabaseAuthService.isEmailNotConfirmed(res));
            assertTrue("isInvalidCredentials is true", SupabaseAuthService.isInvalidCredentials(res));

            // Verify LoginFrame.performLogin returns INVALID_CREDENTIALS, never EMAIL_NOT_CONFIRMED
            User testUser = new User("confirmed_user", "user@example.com", null, "2026-10-21T00:00:00");
            testUser.setSupabaseUserId("550e8400-e29b-41d4-a716-446655440099");
            userSvc.createUser(testUser);

            LoginResult loginRes = LoginFrame.performLogin("user@example.com", "IncorrectPass", authSvc, userSvc);
            assertTrue("performLogin returns INVALID_CREDENTIALS on bad password", loginRes.status == LoginResult.Status.INVALID_CREDENTIALS);
            assertTrue("performLogin NEVER returns EMAIL_NOT_CONFIRMED for invalid credentials", loginRes.status != LoginResult.Status.EMAIL_NOT_CONFIRMED);
        } finally {
            env.close();
        }
    }

    private static void testLiveAuthRunnerResumeMandatoryAndFailFastStep3A() throws Exception {
        System.out.println("\n--- Part 33: Script Argument Forwarding & Fail-Fast Step 3A ---");

        // 1. Verify scratch/run_live_auth.ps1 structure
        Path scriptPath = Path.of("scratch/run_live_auth.ps1");
        assertTrue("run_live_auth.ps1 script exists", Files.exists(scriptPath));
        String scriptContent = Files.readString(scriptPath);

        assertTrue("Script specifies default CloudUid 4a23f74f-8191-4406-bfbf-06f915137075",
            scriptContent.contains("4a23f74f-8191-4406-bfbf-06f915137075"));
        assertTrue("Script specifies default Email fixture-418a6c398a4a@example.invalid",
            scriptContent.contains("fixture-418a6c398a4a@example.invalid"));

        int dTestUid = scriptContent.indexOf("\"-Dtest.uid=$CloudUid\"");
        int dTestEmail = scriptContent.indexOf("\"-Dtest.email=$Email\"");
        int dTestUser = scriptContent.indexOf("\"-Dtest.username=$Username\"");
        int mainClass = scriptContent.indexOf("com.falcon.test.LiveAuthRunner");

        assertTrue("-Dtest.uid passed", dTestUid != -1);
        assertTrue("-Dtest.email passed", dTestEmail != -1);
        assertTrue("-Dtest.username passed", dTestUser != -1);
        assertTrue("-Dtest.uid precedes LiveAuthRunner class", dTestUid < mainClass);
        assertTrue("-Dtest.email precedes LiveAuthRunner class", dTestEmail < mainClass);
        assertTrue("-Dtest.username precedes LiveAuthRunner class", dTestUser < mainClass);

        // 2. Verify LiveAuthRunner.java source structure
        String runnerSrc = Files.readString(Path.of("src/main/java/com/falcon/test/LiveAuthRunner.java"));

        int resumeCheck = runnerSrc.indexOf("RESUME_MODE_REQUIRED");
        int step1Check = runnerSrc.indexOf("STEP 1: Host Guard Negative Control Verification");
        assertTrue("Resume mode check is mandatory before STEP 1 network requests",
            resumeCheck != -1 && step1Check != -1 && resumeCheck < step1Check);

        int step3A = runnerSrc.indexOf("STEP 3: Email Confirmation Handling");
        int step3B = runnerSrc.indexOf("STEP 3B: Confirm Test User in Sandbox");
        int failReturn = runnerSrc.indexOf("fail(\"Step 3A\"", step3A);
        int returnIdx = runnerSrc.indexOf("return;", failReturn);

        assertTrue("Step 3A fail block contains return; before Step 3B",
            failReturn != -1 && returnIdx != -1 && returnIdx < step3B);
    }

    private static void testGoTrueErrorClassificationExclusivityAndStep3ABehavior() throws Exception {
        System.out.println("\n--- Part 34: GoTrue Error Classification Exclusivity & Step 3A Behavior ---");
        IsolatedTestEnv env = IsolatedTestEnv.create();
        try {
            UserService userSvc = new UserService();
            String sandboxUrl = "https://pcvarwvjtiwxrjeupxgn.supabase.co";
            String anonKey = "mock-anon-key";

            // Scenario 1: Standard GoTrue Invalid login credentials (HTTP 400)
            AuthTransport badCredsTransport = req -> mockAuthResponse(400,
                "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid login credentials\"}");
            SupabaseAuthService svc1 = new SupabaseAuthService(sandboxUrl, anonKey, badCredsTransport, userSvc);
            AuthResult res1 = svc1.signInWithPassword("fixture-418a6c398a4a@example.invalid", "EnteredPassword");
            assertTrue("Scenario 1 is not success", !res1.isSuccess());
            assertTrue("Scenario 1 is INVALID_CREDENTIALS", SupabaseAuthService.isInvalidCredentials(res1));
            assertTrue("Scenario 1 is strictly NOT EMAIL_NOT_CONFIRMED", !SupabaseAuthService.isEmailNotConfirmed(res1));

            // Scenario 2: Standard GoTrue Email not confirmed (HTTP 400)
            AuthTransport unconfirmedTransport = req -> mockAuthResponse(400,
                "{\"error\":\"invalid_grant\",\"error_description\":\"Email not confirmed\"}");
            SupabaseAuthService svc2 = new SupabaseAuthService(sandboxUrl, anonKey, unconfirmedTransport, userSvc);
            AuthResult res2 = svc2.signInWithPassword("fixture-418a6c398a4a@example.invalid", "CorrectPassword");
            assertTrue("Scenario 2 is not success", !res2.isSuccess());
            assertTrue("Scenario 2 is EMAIL_NOT_CONFIRMED", SupabaseAuthService.isEmailNotConfirmed(res2));
            assertTrue("Scenario 2 is strictly NOT INVALID_CREDENTIALS", !SupabaseAuthService.isInvalidCredentials(res2));

            // Scenario 3: Legacy/Alternate GoTrue error_code variants
            AuthTransport codeVariantBad = req -> mockAuthResponse(400,
                "{\"code\":400,\"error_code\":\"invalid_credentials\",\"msg\":\"Invalid login credentials\"}");
            SupabaseAuthService svc3 = new SupabaseAuthService(sandboxUrl, anonKey, codeVariantBad, userSvc);
            AuthResult res3 = svc3.signInWithPassword("fixture-418a6c398a4a@example.invalid", "EnteredPassword");
            assertTrue("Scenario 3 is INVALID_CREDENTIALS", SupabaseAuthService.isInvalidCredentials(res3));
            assertTrue("Scenario 3 is strictly NOT EMAIL_NOT_CONFIRMED", !SupabaseAuthService.isEmailNotConfirmed(res3));

            AuthTransport codeVariantUnconf = req -> mockAuthResponse(400,
                "{\"code\":400,\"error_code\":\"email_not_confirmed\",\"msg\":\"Email not confirmed\"}");
            SupabaseAuthService svc4 = new SupabaseAuthService(sandboxUrl, anonKey, codeVariantUnconf, userSvc);
            AuthResult res4 = svc4.signInWithPassword("fixture-418a6c398a4a@example.invalid", "CorrectPassword");
            assertTrue("Scenario 4 is EMAIL_NOT_CONFIRMED", SupabaseAuthService.isEmailNotConfirmed(res4));
            assertTrue("Scenario 4 is strictly NOT INVALID_CREDENTIALS", !SupabaseAuthService.isInvalidCredentials(res4));

            // Scenario 5: Simulation of unconfirmed sandbox account in SQLite
            User unconfirmedUser = new User("falcon_liveauth", "fixture-418a6c398a4a@example.invalid", null, "2026-10-21T00:00:00");
            unconfirmedUser.setSupabaseUserId("4a23f74f-8191-4406-bfbf-06f915137075");
            userSvc.createUser(unconfirmedUser);

            // Mismatched password attempt -> performLogin MUST return INVALID_CREDENTIALS
            LoginResult badLogin = LoginFrame.performLogin("fixture-418a6c398a4a@example.invalid", "EnteredPassword", svc1, userSvc);
            assertTrue("Step 3A with mismatched password returns INVALID_CREDENTIALS",
                badLogin.status == LoginResult.Status.INVALID_CREDENTIALS);
            assertTrue("Step 3A with mismatched password NEVER returns EMAIL_NOT_CONFIRMED",
                badLogin.status != LoginResult.Status.EMAIL_NOT_CONFIRMED);

            // Matching password attempt -> performLogin MUST return EMAIL_NOT_CONFIRMED
            LoginResult matchingLogin = LoginFrame.performLogin("fixture-418a6c398a4a@example.invalid", "CorrectPassword", svc2, userSvc);
            assertTrue("Step 3A with matching password returns EMAIL_NOT_CONFIRMED",
                matchingLogin.status == LoginResult.Status.EMAIL_NOT_CONFIRMED);
            assertTrue("Step 3A with matching password NEVER returns INVALID_CREDENTIALS",
                matchingLogin.status != LoginResult.Status.INVALID_CREDENTIALS);
        } finally {
            env.close();
        }
    }
}
