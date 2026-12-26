package com.falcon.test;

import com.falcon.services.SessionManager;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseAuthService.AuthResult;
import com.falcon.services.SupabaseStorageService;
import com.falcon.services.UserService;
import com.falcon.services.net.GuardedTransport;
import com.falcon.services.net.SandboxGuardViolation;
import com.falcon.services.net.SandboxTargetPolicy;

import java.io.Console;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Dedicated probe and cleanup runner for orphaned test objects in sandbox storage.
 * 
 * Safety invariants:
 *  1. Sandbox project zchiurrodjewnqmulbkb ONLY.
 *  2. Production project djahxdpgwohitvnwsvyp is actively blocked pre-socket.
 *  3. Targets only exact object paths belonging to target nonce.
 *  4. Never deletes broad prefixes or folders.
 *  5. Never touches unrelated user files or backups.
 *  6. Defaults to PROBE ONLY mode (read-only verification without deletion).
 *  7. Deletion is ONLY attempted when -Dtest.delete=true is explicitly set.
 *  8. Zero credential or token logging; masked interactive password input.
 */
public class CleanupOrphanedTestRunner {

    public static final String TARGET_NONCE = System.getProperty("test.nonce", "1792742825398");
    public static final String TARGET_FOLDER = System.getProperty("test.folder", "1");
    public static final String TARGET_VERSIONS = System.getProperty("test.versions", "2,3,4");
    public static final String EXPECTED_UID = "4a23f74f-8191-4406-bfbf-06f915137075";
    public static final String EXPECTED_HOST = "pcvarwvjtiwxrjeupxgn.supabase.co";

    // Strict path regex: must strictly match UUID, folder ID, test filename with target nonce, and version number
    public static final Pattern STRICT_TARGET_PATTERN = Pattern.compile(
        "^" + Pattern.quote(EXPECTED_UID) + "/\\d+/test_live_backup_" + Pattern.quote(TARGET_NONCE) + "\\.txt/version_\\d+$"
    );

    public static List<String> buildCandidatePaths(String uid, String folder, String nonce, String versionsSpec) {
        List<String> paths = new java.util.ArrayList<>();
        if (versionsSpec == null || versionsSpec.isBlank()) {
            return Collections.emptyList();
        }
        for (String part : versionsSpec.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                paths.add(uid + "/" + folder + "/test_live_backup_" + nonce + ".txt/version_" + trimmed);
            }
        }
        return Collections.unmodifiableList(paths);
    }

    // Exact candidate paths for target nonce, folder, and version list
    public static final List<String> EXACT_CANDIDATE_PATHS = buildCandidatePaths(EXPECTED_UID, TARGET_FOLDER, TARGET_NONCE, TARGET_VERSIONS);

    /**
     * Probes object existence with bounded exponential backoff on INCONCLUSIVE results.
     * Never interprets timeouts, connection resets, or other inconclusive responses as absence.
     */
    public static SupabaseStorageService.ObjectExistence checkExistenceWithRetry(
            SupabaseStorageService storageService,
            String remotePath,
            String accessToken,
            int maxAttempts,
            long initialDelayMs) {
        SupabaseStorageService.ObjectExistence result = SupabaseStorageService.ObjectExistence.INCONCLUSIVE;
        long delayMs = initialDelayMs;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            result = storageService.checkObjectExistence(remotePath, accessToken);
            if (result == SupabaseStorageService.ObjectExistence.EXISTS || result == SupabaseStorageService.ObjectExistence.ABSENT) {
                return result;
            }
            if (attempt < maxAttempts) {
                System.out.println("    [RETRY " + attempt + "/" + maxAttempts + "] Check inconclusive; backing off " + delayMs + "ms...");
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                delayMs = Math.min(delayMs * 2, 5000);
            }
        }
        return result;
    }

    /**
     * Deletes a file with bounded retry on failure/exception.
     */
    public static boolean deleteFileWithRetry(
            SupabaseStorageService storageService,
            String remotePath,
            String accessToken,
            int maxAttempts,
            long initialDelayMs) {
        long delayMs = initialDelayMs;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            boolean ok = storageService.deleteFile(remotePath, accessToken);
            if (ok) {
                return true;
            }
            if (attempt < maxAttempts) {
                System.out.println("    [RETRY " + attempt + "/" + maxAttempts + "] Deletion call returned false; backing off " + delayMs + "ms...");
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                delayMs = Math.min(delayMs * 2, 5000);
            }
        }
        return false;
    }

    public static String sanitize(String input) {
        if (input == null) return "null";
        String s = input.replaceAll("ey[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]{10,}\\.[A-Za-z0-9_-]+", "[REDACTED_JWT]");
        s = s.replaceAll("(?i)bearer\\s+[A-Za-z0-9._~+/-]+", "Bearer [REDACTED]");
        s = s.replaceAll("sb_publishable_[A-Za-z0-9_-]+", "[REDACTED_KEY]");
        s = s.replaceAll("(?i)(\"?password\"?\\s*[:=]\\s*\")[^\"]+(\")", "$1[REDACTED]$2");
        return s;
    }

    public static char[] sanitizePasswordChars(char[] raw) {
        if (raw == null) return null;
        int start = 0;
        while (start < raw.length && Character.isWhitespace(raw[start])) start++;
        int end = raw.length;
        while (end > start && Character.isWhitespace(raw[end - 1])) end--;
        if (start >= end) {
            Arrays.fill(raw, '\0');
            return new char[0];
        }
        if (start == 0 && end == raw.length) return raw;
        char[] sanitized = Arrays.copyOfRange(raw, start, end);
        Arrays.fill(raw, '\0');
        return sanitized;
    }

    public static char[] readInteractivePassword(Console console) {
        if (console != null) {
            char[] raw = console.readPassword("Enter sandbox test password for orphan runner: ");
            return sanitizePasswordChars(raw);
        }
        return null;
    }

    public static void main(String[] args) {
        boolean deleteMode = Boolean.parseBoolean(System.getProperty("test.delete", "false"));
        boolean probeOnly = !deleteMode;

        System.out.println("================================================================================");
        System.out.println("FALCON ORPHAN TEST OBJECT RUNNER");
        System.out.println("Target: Sandbox project '" + EXPECTED_HOST + "' ONLY");
        System.out.println("Target Nonce:  " + TARGET_NONCE);
        System.out.println("Target Folder: " + TARGET_FOLDER);
        System.out.println("Execution Mode: " + (probeOnly 
            ? "PROBE ONLY (Read-only existence verification; NO deletions will be made)" 
            : "DELETE MODE (Found objects will be deleted and confirmed absent)"));
        System.out.println("================================================================================");

        IsolatedTestEnv testEnv = null;
        char[] testPasswordChars = null;
        int exitCode = 0;

        try {
            // 1. Verify Environment Variables
            String sandboxUrl = System.getenv("SANDBOX_SUPABASE_URL");
            String anonKey = System.getenv("SANDBOX_ANON_KEY");
            if (sandboxUrl == null || sandboxUrl.isBlank() || anonKey == null || anonKey.isBlank()) {
                System.err.println("[ABORT] SANDBOX_SUPABASE_URL or SANDBOX_ANON_KEY missing.");
                System.exit(1);
                return;
            }

            SandboxTargetPolicy.validateUri(URI.create(sandboxUrl));
            if (!sandboxUrl.equalsIgnoreCase("https://" + EXPECTED_HOST)) {
                System.err.println("[ABORT] Target URL does not match authorized sandbox: " + sandboxUrl);
                System.exit(1);
                return;
            }

            String testEmail = System.getProperty("test.email", "fixture-418a6c398a4a@example.invalid").trim();
            String testUid = System.getProperty("test.uid", EXPECTED_UID).trim();

            if (!EXPECTED_UID.equalsIgnoreCase(testUid)) {
                System.err.println("[ABORT] Provided UID does not match expected sandbox account: " + testUid);
                System.exit(1);
                return;
            }

            // 2. Pre-Socket Guard Verification
            System.out.println("\n--- Pre-Socket Production Guard Verification ---");
            GuardedTransport guard = new GuardedTransport();
            boolean prodBlocked = false;
            try {
                HttpRequest prodReq = HttpRequest.newBuilder()
                    .uri(URI.create("https://djahxdpgwohitvnwsvyp.supabase.co/storage/v1/bucket"))
                    .GET()
                    .build();
                guard.send(prodReq);
            } catch (SecurityException ex) {
                prodBlocked = true;
            } catch (Exception ex) {
                if (ex.getCause() instanceof SecurityException) {
                    prodBlocked = true;
                }
            }

            if (!prodBlocked) {
                System.err.println("[ABORT] CRITICAL: Production destination was NOT blocked pre-socket.");
                System.exit(1);
                return;
            }
            System.out.println("  [OK] Production host djahxdpgwohitvnwsvyp is actively blocked pre-socket.");

            // 3. Secure password input
            testPasswordChars = readInteractivePassword(System.console());
            if (testPasswordChars == null || testPasswordChars.length == 0) {
                System.err.println("[ABORT] Interactive console unavailable or password empty.");
                System.exit(1);
                return;
            }

            // 4. Isolated session & authentication
            testEnv = IsolatedTestEnv.create();
            Path tempSessionFile = testEnv.root().resolve("cleanup-session.properties");
            SessionManager.useSessionFile(tempSessionFile.toAbsolutePath().toString());

            UserService userSvc = new UserService();
            SupabaseAuthService authSvc = new SupabaseAuthService(sandboxUrl, anonKey, null, userSvc);
            SupabaseStorageService storageService = new SupabaseStorageService(sandboxUrl, anonKey, "falcon-backups", guard);

            int localUserId = testEnv.createUser("cleanup_user", testEmail);
            userSvc.updateSupabaseUserId(localUserId, testUid);

            AuthResult authRes = authSvc.signInWithPassword(testEmail, new String(testPasswordChars));
            Arrays.fill(testPasswordChars, '\0');

            if (!authRes.isSuccess() || authRes.getSession() == null) {
                System.err.println("[ABORT] Sign in failed: " + sanitize(authRes.getErrorMessage()));
                System.exit(1);
                return;
            }

            String activeUid = authRes.getSession().getUser().getId();
            if (!EXPECTED_UID.equalsIgnoreCase(activeUid)) {
                System.err.println("[ABORT] Authenticated UID does not match expected UID: " + activeUid);
                System.exit(1);
                return;
            }
            String accessToken = authRes.getSession().getAccessToken();
            System.out.println("  [OK] Authenticated as " + testEmail + " (UID: " + activeUid + ")");

            // 5. Inspect and Clean Up Candidate Paths
            System.out.println("\n--- Target Candidate Objects (Nonce " + TARGET_NONCE + ", Folder " + TARGET_FOLDER + ") ---");
            int foundCount = 0;
            int deletedCount = 0;
            int notFoundCount = 0;
            int inconclusiveCount = 0;
            int failedCount = 0;

            for (String exactPath : EXACT_CANDIDATE_PATHS) {
                // Strict validation invariant check
                if (!STRICT_TARGET_PATTERN.matcher(exactPath).matches()) {
                    System.err.println("  [SAFETY GUARD] Path failed strict pattern check: " + exactPath);
                    failedCount++;
                    continue;
                }

                System.out.print("Checking: " + exactPath + " ... ");

                SupabaseStorageService.ObjectExistence existence = checkExistenceWithRetry(storageService, exactPath, accessToken, 3, 1000);

                if (existence == SupabaseStorageService.ObjectExistence.ABSENT) {
                    System.out.println("[NOT_FOUND] (Object confirmed absent - HTTP 404)");
                    notFoundCount++;
                } else if (existence == SupabaseStorageService.ObjectExistence.EXISTS) {
                    foundCount++;
                    if (probeOnly) {
                        System.out.println("[FOUND] (Object confirmed present in sandbox storage - HTTP 200/206)");
                    } else {
                        System.out.print("[FOUND] -> Deleting ... ");
                        boolean deleted = deleteFileWithRetry(storageService, exactPath, accessToken, 3, 1000);
                        SupabaseStorageService.ObjectExistence postDelete = checkExistenceWithRetry(storageService, exactPath, accessToken, 3, 1000);
                        if (postDelete == SupabaseStorageService.ObjectExistence.ABSENT) {
                            System.out.println("[DELETED] Successfully removed and confirmed absent (HTTP 404).");
                            deletedCount++;
                        } else if (postDelete == SupabaseStorageService.ObjectExistence.EXISTS) {
                            System.out.println("[FAILED] Object still present after delete attempt (delete returned " + deleted + ").");
                            failedCount++;
                        } else {
                            System.out.println("[INCONCLUSIVE] Post-delete check failed with inconclusive error after retries.");
                            inconclusiveCount++;
                        }
                    }
                } else {
                    System.out.println("[INCONCLUSIVE] Pre-check failed with inconclusive error after 3 attempts (timeout/connection error).");
                    inconclusiveCount++;
                }
            }

            System.out.println("\n================================================================================");
            if (probeOnly) {
                System.out.println("ORPHAN EXISTENCE PROBE REPORT SUMMARY:");
                System.out.println("  Candidate paths checked:     " + EXACT_CANDIDATE_PATHS.size());
                System.out.println("  Objects confirmed present:   " + foundCount);
                System.out.println("  Objects confirmed absent:    " + notFoundCount);
                System.out.println("  Inconclusive checks:         " + inconclusiveCount);
                System.out.println("  Safety guard failures:       " + failedCount);
                System.out.println("  Remote objects deleted:      0 (PROBE ONLY)");
            } else {
                System.out.println("CLEANUP REPORT SUMMARY:");
                System.out.println("  Candidate paths evaluated:  " + EXACT_CANDIDATE_PATHS.size());
                System.out.println("  Objects found & deleted:    " + deletedCount);
                System.out.println("  Objects confirmed absent:   " + notFoundCount);
                System.out.println("  Inconclusive checks:        " + inconclusiveCount);
                System.out.println("  Operations failed:          " + failedCount);
            }
            System.out.println("================================================================================");

            if (failedCount > 0 || inconclusiveCount > 0) {
                exitCode = 1;
            }

        } catch (Exception ex) {
            System.err.println("[ERROR] Unexpected orphan runner exception: " + sanitize(ex.getMessage()));
            ex.printStackTrace();
            exitCode = 1;
        } finally {
            SessionManager.clearSession();
            SessionManager.resetToDefaultSessionFile();
            if (testEnv != null) {
                try {
                    testEnv.close();
                } catch (Exception ignored) {}
            }
            if (testPasswordChars != null) {
                Arrays.fill(testPasswordChars, '\0');
            }
        }

        System.exit(exitCode);
    }
}
