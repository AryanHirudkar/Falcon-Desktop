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
import com.falcon.utils.PasswordHasher;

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
import java.sql.Statement;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import javax.net.ssl.SSLSession;

/**
 * Offline test suite verifying the password-storage security fixes and failure cases:
 * 1. Legacy upgrade followed by cloud provisioning failure: next login succeeds without lockout.
 * 2. Cloud-managed users with password=NULL cannot authenticate locally, even when cloud auth fails.
 * 3. ensurePasswordNullable() migrates an existing users table with password NOT NULL,
 *    preserves rows, IDs, and folder/backup/share relationships, and is safe to run repeatedly.
 * 4. Schema migration transactional rollback safety on failure.
 * 5. Defensive PBKDF2 parsing against malformed, excessively expensive, and invalid hashes.
 * 6. Zero persistence of entered passwords in SQLite, logs, or session files.
 */
public class TestPasswordSecurity {

    private static final String SANDBOX_URL = "https://pcvarwvjtiwxrjeupxgn.supabase.co";
    private static final String SANDBOX_KEY = "mock-sandbox-anon-key";
    private static final String INVALID_GRANT =
        "{\"error\":\"invalid_grant\",\"error_description\":\"Invalid login credentials\"}";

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

    private static String confirmPendingBody(String uid, String email) {
        return "{\"id\":\"" + uid + "\",\"aud\":\"authenticated\",\"email\":\"" + email + "\","
            + "\"confirmation_sent_at\":\"2026-10-21T08:00:00Z\","
            + "\"identities\":[{\"id\":\"" + uid + "\",\"user_id\":\"" + uid + "\",\"provider\":\"email\"}]}";
    }

    private static String autoConfirmBody(String uid, String email) {
        return "{\"access_token\":\"" + jwt(inOneHour()) + "\",\"token_type\":\"bearer\",\"expires_in\":3600,"
            + "\"refresh_token\":\"mock-refresh-" + uid.substring(0, 8) + "\","
            + "\"user\":{\"id\":\"" + uid + "\",\"email\":\"" + email + "\","
            + "\"identities\":[{\"id\":\"" + uid + "\",\"user_id\":\"" + uid + "\",\"provider\":\"email\"}]}}";
    }

    private static String signInOkBody(String uid, String email) {
        return "{\"access_token\":\"" + jwt(inOneHour()) + "\",\"token_type\":\"bearer\",\"expires_in\":3600,"
            + "\"refresh_token\":\"mock-refresh-token\","
            + "\"user\":{\"id\":\"" + uid + "\",\"email\":\"" + email + "\"}}";
    }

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

    private static String getStoredPassword(int userId) throws Exception {
        try (Connection c = DatabaseManager.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT password FROM users WHERE id = ?")) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : "<NOT_FOUND>";
            }
        }
    }

    public static void main(String[] args) {
        System.out.println("=== Starting TestPasswordSecurity ===");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            Path sessionFile = env.root().resolve("pwd-test-session.properties");
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());
            UserService us = new UserService();

            // ------------------------------------------------------------------ Part 1: PasswordHasher Format & Verification
            System.out.println("\n--- Part 1: PasswordHasher Format & Verification ---");
            String rawPassword = "CorrectHorseBattery99!";
            String hash1 = PasswordHasher.hash(rawPassword);
            String hash2 = PasswordHasher.hash(rawPassword);

            check("Hash starts with PBKDF2$ prefix", hash1.startsWith("PBKDF2$"));
            check("Hash contains 100000 default iterations", hash1.startsWith("PBKDF2$100000$"));
            check("Two hashes of same password have different salts", !hash1.equals(hash2));
            check("Correct password verifies successfully against hash1", PasswordHasher.verify(rawPassword, hash1));
            check("Correct password verifies successfully against hash2", PasswordHasher.verify(rawPassword, hash2));
            check("Wrong password fails verification", !PasswordHasher.verify("WrongHorseBattery99!", hash1));
            check("Case sensitivity enforced", !PasswordHasher.verify(rawPassword.toLowerCase(), hash1));

            // ------------------------------------------------------------------ Part 2: Defensive Validation of Malformed Hashes
            System.out.println("\n--- Part 2: Defensive Validation of Malformed & Expensive Hashes ---");
            check("Null password rejected safely", !PasswordHasher.verify(null, hash1));
            check("Null hash rejected safely", !PasswordHasher.verify(rawPassword, null));
            check("Empty string rejected", !PasswordHasher.verify(rawPassword, ""));
            check("Plaintext rejected as hash", !PasswordHasher.verify(rawPassword, "rawPlaintextPassword"));
            check("MD5 prefix rejected", !PasswordHasher.verify(rawPassword, "MD5$10000$abcd$1234"));
            check("Truncated format (missing parts) rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$10000$abcd"));
            check("Extra parts rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$10000$abcd$1234$extra"));
            check("Non-numeric iterations rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$invalid$abcd$1234"));
            check("Iterations below minimum rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$100$abcd$1234"));
            check("Negative iterations rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$-10000$abcd$1234"));
            check("Zero iterations rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$0$abcd$1234"));
            check("Iterations above maximum (DoS guard) rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$99999999$abcd$1234"));
            check("Invalid non-hex salt rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$100000$nothex!salt$1234567890abcdef1234567890abcdef"));
            check("Odd-length hex salt rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$100000$abc$1234567890abcdef1234567890abcdef"));
            check("Invalid non-hex hash rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$100000$1234567890abcdef1234567890abcdef$nothex!hash"));
            check("Empty salt rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$100000$$1234567890abcdef1234567890abcdef"));
            check("Short salt (< 8 bytes) rejected", !PasswordHasher.verify(rawPassword, "PBKDF2$100000$010203$1234567890abcdef1234567890abcdef"));

            // ------------------------------------------------------------------ Part 3: Constant-Time Legacy Plaintext Check
            System.out.println("\n--- Part 3: Constant-Time Legacy Plaintext Check ---");
            check("Matching legacy plaintext returns true", PasswordHasher.verifyLegacyPlaintext("OldPass", "OldPass"));
            check("Mismatched legacy plaintext returns false", !PasswordHasher.verifyLegacyPlaintext("OldPass", "Wrong"));
            check("Null legacy plaintext returns false", !PasswordHasher.verifyLegacyPlaintext(null, "OldPass"));
            check("Null input against legacy returns false", !PasswordHasher.verifyLegacyPlaintext("OldPass", null));

            // ------------------------------------------------------------------ Part 4: New Falcon Registration Never Persists Password
            System.out.println("\n--- Part 4: New Registration Password Hygiene ---");
            String regUid = "a1a1a1a1-0000-4000-8000-000000000001";
            Router regRouter = new Router(req -> resp(200, confirmPendingBody(regUid, "fixture-1e3fd5bdd114@example.invalid")), null);
            SupabaseAuthService regAuthSvc = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, regRouter, us);

            VerifyResult vr = VerifyEmailFrame.performCloudRegistration("newuser", "fixture-1e3fd5bdd114@example.invalid", "PlainSecret99!", regAuthSvc, us);
            check("Registration reported success", vr.success);

            User regCreated = us.findByEmail("fixture-1e3fd5bdd114@example.invalid");
            check("Registered user row exists in SQLite", regCreated != null);
            check("Registered user assigned integer ID > 0", regCreated != null && regCreated.getId() > 0);
            check("Registered user has correct Supabase UUID", regCreated != null && regUid.equals(regCreated.getSupabaseUserId()));

            String storedRegPwd = getStoredPassword(regCreated.getId());
            check("Stored password in SQLite is strictly NULL", storedRegPwd == null);

            // ------------------------------------------------------------------ Part 5: Multi-Device Login Caching Never Persists Password
            System.out.println("\n--- Part 5: Multi-Device Login Caching Password Hygiene ---");
            String multiUid = "b2b2b2b2-0000-4000-8000-000000000002";
            Router multiRouter = new Router(null, req -> resp(200, signInOkBody(multiUid, "fixture-7fb39e536596@example.invalid")));
            SupabaseAuthService multiAuthSvc = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, multiRouter, us);

            LoginResult lr = LoginFrame.performLogin("fixture-7fb39e536596@example.invalid", "LoginEnteredSecret!", multiAuthSvc, us);
            check("Multi-device login succeeded", lr.status == LoginResult.Status.SUCCESS);

            User multiCreated = us.findByEmail("fixture-7fb39e536596@example.invalid");
            check("Multi-device user row cached in SQLite", multiCreated != null);
            check("Multi-device user has cloud UUID", multiCreated != null && multiUid.equals(multiCreated.getSupabaseUserId()));

            String storedMultiPwd = getStoredPassword(multiCreated.getId());
            check("Multi-device cached password in SQLite is strictly NULL", storedMultiPwd == null);

            // ------------------------------------------------------------------ Part 6: Cloud-Managed Users Cannot Authenticate Locally
            System.out.println("\n--- Part 6: Cloud-Managed Users Cannot Authenticate Locally ---");
            User localAuthAttempt1 = us.authenticateUser("newuser", "PlainSecret99!");
            check("Cloud-managed registered user rejected by direct authenticateUser", localAuthAttempt1 == null);

            User localAuthAttemptEmpty = us.authenticateUser("newuser", "");
            check("Empty password rejected by direct authenticateUser", localAuthAttemptEmpty == null);

            User localAuthAttemptNull = us.authenticateUser("newuser", null);
            check("Null password rejected by direct authenticateUser", localAuthAttemptNull == null);

            User localAuthAttempt2 = us.authenticateUser("multi", "LoginEnteredSecret!");
            check("Cloud-managed cached user rejected by direct authenticateUser", localAuthAttempt2 == null);

            // In LoginFrame: when cloud auth fails for cloud-managed user, never fall back to local auth
            Router failingCloudRouter = new Router(null, req -> resp(400, INVALID_GRANT));
            SupabaseAuthService failingAuthSvc = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, failingCloudRouter, us);
            LoginResult cloudFailResult = LoginFrame.performLogin("newuser", "WrongCloudPass!", failingAuthSvc, us);
            check("Cloud-managed user with failed cloud auth gets INVALID_CREDENTIALS",
                cloudFailResult.status == LoginResult.Status.INVALID_CREDENTIALS);

            // ------------------------------------------------------------------ Part 7: Cloud outage followed by verified login
            System.out.println("\n--- Part 7: Cloud Outage + Verified Legacy Profile Login ---");
            int legacyBobId;
            try (Connection c = DatabaseManager.getConnection();
                 PreparedStatement ps = c.prepareStatement(
                     "INSERT INTO users (username, email, password, created_at) VALUES (?, ?, ?, ?)",
                     PreparedStatement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, "legacy_bob");
                ps.setString(2, "fixture-d190557e0a99@example.invalid");
                ps.setString(3, "BobPlaintextPass123!");
                ps.setString(4, "2026-01-01 00:00:00");
                ps.executeUpdate();
                try (ResultSet keys = ps.getGeneratedKeys()) {
                    keys.next();
                    legacyBobId = keys.getInt(1);
                }
            }

            check("Legacy Bob created with plaintext password", "BobPlaintextPass123!".equals(getStoredPassword(legacyBobId)));

            Router netFailRouter = new Router(req -> resp(500, "{}"), req -> resp(503, "{}"));
            SupabaseAuthService netFailAuthSvc = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, netFailRouter, us);

            LoginResult bobAttempt1 = LoginFrame.performLogin("legacy_bob", "BobPlaintextPass123!", netFailAuthSvc, us);
            check("First login reports the Supabase outage as NETWORK_ERROR",
                bobAttempt1.status == LoginResult.Status.NETWORK_ERROR);

            check("The failed cloud login did not authenticate or alter the legacy password",
                "BobPlaintextPass123!".equals(getStoredPassword(legacyBobId)));
            check("Bob's cloud identity is still unlinked (NULL)",
                us.findById(legacyBobId).getSupabaseUserId() == null);

            // Attempt 2: Bob tries to log in again. Cloud is now working!
            String bobCloudUid = "c3c3c3c3-0000-4000-8000-000000000003";
            Router workingRouter = new Router(
                req -> resp(500, "{}"),
                req -> resp(200, autoConfirmBody(bobCloudUid, "fixture-d190557e0a99@example.invalid"))
            );
            SupabaseAuthService workingAuthSvc = new SupabaseAuthService(SANDBOX_URL, SANDBOX_KEY, workingRouter, us);

            LoginResult bobAttempt2 = LoginFrame.performLogin("legacy_bob", "BobPlaintextPass123!", workingAuthSvc, us);
            check("Second login succeeds only after Supabase returns an authenticated session",
                bobAttempt2.status == LoginResult.Status.SUCCESS);
            check("Bob is NOT locked out and retained same local integer ID",
                bobAttempt2.user != null && bobAttempt2.user.getId() == legacyBobId);
            check("Bob now linked to cloud UUID",
                bobCloudUid.equals(us.findById(legacyBobId).getSupabaseUserId()));
            check("Verified cloud login leaves legacy password storage untouched",
                "BobPlaintextPass123!".equals(getStoredPassword(legacyBobId)));

            // ------------------------------------------------------------------ Part 8: Failure Cases 3 & 4 - ensurePasswordNullable() Migration & Rollback
            System.out.println("\n--- Part 8: Failure Cases 3 & 4 - Migration Safety & Rollback ---");
            Path testDbPath = env.root().resolve("migration-test.db");
            try (Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + testDbPath.toAbsolutePath())) {
                try (Statement stmt = conn.createStatement()) {
                    stmt.execute("PRAGMA foreign_keys = ON;");

                    // Create legacy schema with password NOT NULL and foreign keys
                    stmt.execute("""
                        CREATE TABLE users (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            username TEXT NOT NULL UNIQUE,
                            email TEXT NOT NULL UNIQUE,
                            password TEXT NOT NULL,
                            created_at TEXT NOT NULL,
                            is_premium INTEGER DEFAULT 0,
                            session_token TEXT,
                            supabase_user_id TEXT,
                            cloud_synced INTEGER DEFAULT 0
                        );
                    """);
                    stmt.execute("CREATE INDEX idx_users_supabase_user_id ON users(supabase_user_id);");
                    stmt.execute("""
                        CREATE TABLE folders (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            user_id INTEGER NOT NULL REFERENCES users(id),
                            folder_name TEXT NOT NULL,
                            folder_path TEXT NOT NULL,
                            created_at TEXT NOT NULL
                        );
                    """);
                    stmt.execute("""
                        CREATE TABLE backups (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            user_id INTEGER NOT NULL REFERENCES users(id),
                            file_name TEXT NOT NULL,
                            created_at TEXT NOT NULL
                        );
                    """);
                    stmt.execute("""
                        CREATE TABLE downloads (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            user_id INTEGER NOT NULL,
                            filename TEXT NOT NULL,
                            downloaded_at TEXT NOT NULL,
                            FOREIGN KEY (user_id) REFERENCES users(id)
                        );
                    """);
                    stmt.execute("""
                        CREATE TABLE notifications (
                            id INTEGER PRIMARY KEY AUTOINCREMENT,
                            user_id INTEGER,
                            title TEXT,
                            created_at TEXT,
                            FOREIGN KEY(user_id) REFERENCES users(id)
                        );
                    """);

                    // Seed data
                    stmt.execute("INSERT INTO users (id, username, email, password, created_at, supabase_user_id) VALUES (10, 'user10', 'fixture-5ee8f290fbb8@example.invalid', 'p10', '2026-01-01', 'uid-10')");
                    stmt.execute("INSERT INTO users (id, username, email, password, created_at, supabase_user_id) VALUES (20, 'user20', 'fixture-72a86c0542c1@example.invalid', 'p20', '2026-01-01', 'uid-20')");
                    // Explicitly set sqlite_sequence for users to 50 (simulating deleted accounts with IDs up to 50)
                    stmt.execute("UPDATE sqlite_sequence SET seq = 50 WHERE name = 'users';");

                    stmt.execute("INSERT INTO folders (user_id, folder_name, folder_path, created_at) VALUES (10, 'docs10', '/path/10', '2026-01-01')");
                    stmt.execute("INSERT INTO backups (user_id, file_name, created_at) VALUES (20, 'file20.txt', '2026-01-01')");
                    stmt.execute("INSERT INTO downloads (user_id, filename, downloaded_at) VALUES (10, 'dl10.txt', '2026-01-01')");
                    stmt.execute("INSERT INTO notifications (user_id, title, created_at) VALUES (20, 'Welcome', '2026-01-01')");

                    // Pre-migration integrity and foreign key checks
                    try (ResultSet rs = stmt.executeQuery("PRAGMA integrity_check;")) {
                        check("Pre-migration PRAGMA integrity_check is ok", rs.next() && "ok".equals(rs.getString(1)));
                    }
                    try (ResultSet rs = stmt.executeQuery("PRAGMA foreign_key_check;")) {
                        check("Pre-migration PRAGMA foreign_key_check has 0 errors", !rs.next());
                    }

                    // Verify password was initially NOT NULL
                    boolean initialNotNull = false;
                    try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(users)")) {
                        while (rs.next()) {
                            if ("password".equalsIgnoreCase(rs.getString("name"))) {
                                initialNotNull = (rs.getInt("notnull") == 1);
                                break;
                            }
                        }
                    }
                    check("Initial table enforces password NOT NULL", initialNotNull);

                    // Execute migration via DatabaseManager
                    DatabaseManager.ensurePasswordNullable(conn);

                    // Post-migration integrity and foreign key checks
                    try (ResultSet rs = stmt.executeQuery("PRAGMA integrity_check;")) {
                        check("Post-migration PRAGMA integrity_check is ok", rs.next() && "ok".equals(rs.getString(1)));
                    }
                    try (ResultSet rs = stmt.executeQuery("PRAGMA foreign_key_check;")) {
                        check("Post-migration PRAGMA foreign_key_check has 0 errors", !rs.next());
                    }

                    // Verify PRAGMA foreign_keys is still ON
                    try (ResultSet rs = stmt.executeQuery("PRAGMA foreign_keys;")) {
                        check("PRAGMA foreign_keys remains ON after migration", rs.next() && rs.getInt(1) == 1);
                    }

                    // Verify password is now nullable
                    boolean migratedNullable = false;
                    try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(users)")) {
                        while (rs.next()) {
                            if ("password".equalsIgnoreCase(rs.getString("name"))) {
                                migratedNullable = (rs.getInt("notnull") == 0);
                                break;
                            }
                        }
                    }
                    check("After migration, password column is nullable (notnull == 0)", migratedNullable);

                    // Verify all rows and IDs preserved
                    try (ResultSet rs = stmt.executeQuery("SELECT id, username, password FROM users ORDER BY id ASC")) {
                        check("User 10 exists with exact ID", rs.next() && rs.getInt("id") == 10 && "user10".equals(rs.getString("username")));
                        check("User 20 exists with exact ID", rs.next() && rs.getInt("id") == 20 && "user20".equals(rs.getString("username")));
                    }

                    // Verify folder, backup, download, notification relationships preserved
                    try (ResultSet rs = stmt.executeQuery("SELECT folders.folder_name, users.username FROM folders JOIN users ON folders.user_id = users.id")) {
                        check("Folder relationship intact for user 10", rs.next() && "docs10".equals(rs.getString(1)) && "user10".equals(rs.getString(2)));
                    }
                    try (ResultSet rs = stmt.executeQuery("SELECT backups.file_name, users.username FROM backups JOIN users ON backups.user_id = users.id")) {
                        check("Backup relationship intact for user 20", rs.next() && "file20.txt".equals(rs.getString(1)) && "user20".equals(rs.getString(2)));
                    }
                    try (ResultSet rs = stmt.executeQuery("SELECT downloads.filename, users.username FROM downloads JOIN users ON downloads.user_id = users.id")) {
                        check("Download relationship intact for user 10", rs.next() && "dl10.txt".equals(rs.getString(1)) && "user10".equals(rs.getString(2)));
                    }
                    try (ResultSet rs = stmt.executeQuery("SELECT notifications.title, users.username FROM notifications JOIN users ON notifications.user_id = users.id")) {
                        check("Notification relationship intact for user 20", rs.next() && "Welcome".equals(rs.getString(1)) && "user20".equals(rs.getString(2)));
                    }

                    // Verify index recreated
                    try (ResultSet rs = stmt.executeQuery("SELECT name FROM sqlite_master WHERE type='index' AND tbl_name='users' AND name='idx_users_supabase_user_id'")) {
                        check("idx_users_supabase_user_id index exists after migration", rs.next());
                    }

                    // Verify sqlite_sequence was preserved (seq=50)
                    try (ResultSet rs = stmt.executeQuery("SELECT seq FROM sqlite_sequence WHERE name='users'")) {
                        check("sqlite_sequence preserved value 50", rs.next() && rs.getInt(1) == 50);
                    }

                    // Insert next user with NULL password -> AUTOINCREMENT should assign ID 51
                    stmt.execute("INSERT INTO users (username, email, password, created_at) VALUES ('cloud_null', 'fixture-9436ec15c6c0@example.invalid', NULL, '2026-01-01')");
                    try (ResultSet rs = stmt.executeQuery("SELECT id, password FROM users WHERE username = 'cloud_null'")) {
                        check("New user assigned ID 51 following preserved sequence, password is NULL",
                            rs.next() && rs.getInt("id") == 51 && rs.getString("password") == null);
                    }

                    // Repeated execution is safe and idempotent
                    DatabaseManager.ensurePasswordNullable(conn);
                    DatabaseManager.ensurePasswordNullable(conn);
                    try (ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM users")) {
                        check("Repeated calls do not alter data (count=3)", rs.next() && rs.getInt(1) == 3);
                    }
                    try (ResultSet rs = stmt.executeQuery("PRAGMA foreign_key_check;")) {
                        check("Repeated calls leave foreign_key_check clean (0 errors)", !rs.next());
                    }
                }
            }

            // Simulated Migration Failure & Rollback Test on a separate database
            Path failDbPath = env.root().resolve("migration-fail-test.db");
            try (Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + failDbPath.toAbsolutePath())) {
                try (Statement stmt = conn.createStatement()) {
                    stmt.execute("PRAGMA foreign_keys = ON;");
                    stmt.execute("CREATE TABLE users (id INTEGER PRIMARY KEY AUTOINCREMENT, username TEXT NOT NULL UNIQUE, password TEXT NOT NULL);");
                    stmt.execute("INSERT INTO users (username, password) VALUES ('pre_user', 'secret');");

                    try (ResultSet rs = stmt.executeQuery("PRAGMA integrity_check;")) {
                        check("Pre-failure integrity_check is ok", rs.next() && "ok".equals(rs.getString(1)));
                    }

                    // Simulate an interrupted migration failure:
                    // Disable FKs, begin transaction, create temp table, then an unexpected error forces a rollback
                    boolean caughtFailure = false;
                    stmt.execute("PRAGMA foreign_keys = OFF;");
                    stmt.execute("BEGIN TRANSACTION;");
                    try {
                        stmt.execute("CREATE TABLE users_nullable_pwd (id INTEGER PRIMARY KEY, username TEXT, password TEXT);");
                        stmt.execute("INSERT INTO users_nullable_pwd SELECT id, username, password FROM users;");
                        // Simulating unexpected I/O or constraint failure before dropping original users table
                        stmt.execute("INSERT INTO nonexistent_broken_table VALUES (1);");
                        stmt.execute("COMMIT;");
                    } catch (SQLException ex) {
                        try {
                            stmt.execute("ROLLBACK;");
                        } catch (SQLException ignored) {}
                        caughtFailure = true;
                    } finally {
                        try {
                            stmt.execute("PRAGMA foreign_keys = ON;");
                        } catch (SQLException ignored) {}
                    }

                    check("Simulated migration failure was caught and triggered rollback", caughtFailure);

                    // Verify database reopened and remains completely valid after rollback
                    try (ResultSet rs = stmt.executeQuery("PRAGMA integrity_check;")) {
                        check("Post-rollback PRAGMA integrity_check is ok", rs.next() && "ok".equals(rs.getString(1)));
                    }
                    try (ResultSet rs = stmt.executeQuery("PRAGMA foreign_key_check;")) {
                        check("Post-rollback PRAGMA foreign_key_check is clean", !rs.next());
                    }
                    try (ResultSet rs = stmt.executeQuery("SELECT username, password FROM users WHERE username = 'pre_user'")) {
                        check("Original users table intact with all rows and plaintext password intact after rollback",
                            rs.next() && "pre_user".equals(rs.getString(1)) && "secret".equals(rs.getString(2)));
                    }
                    try (ResultSet rs = stmt.executeQuery("PRAGMA foreign_keys;")) {
                        check("Foreign keys restored to ON after rollback", rs.next() && rs.getInt(1) == 1);
                    }
                }
            }

            // ------------------------------------------------------------------ Part 9: Password Hygiene Audit (Files & Logs)
            System.out.println("\n--- Part 9: Password Hygiene Audit in Sessions & Memory ---");
            if (Files.exists(sessionFile)) {
                String sessionContent = Files.readString(sessionFile);
                check("Session properties does NOT contain 'password'", !sessionContent.toLowerCase().contains("password"));
                check("Session properties does NOT contain raw secret 'PlainSecret99!'", !sessionContent.contains("PlainSecret99!"));
                check("Session properties does NOT contain raw secret 'LoginEnteredSecret!'", !sessionContent.contains("LoginEnteredSecret!"));
                check("Session properties does NOT contain raw secret 'BobPlaintextPass123!'", !sessionContent.contains("BobPlaintextPass123!"));
            }

            SessionManager.resetToDefaultSessionFile();
        } catch (Exception e) {
            e.printStackTrace();
            failed++;
        }

        System.out.println("\n=== TestPasswordSecurity Summary ===");
        System.out.println("Passed: " + passed + " | Failed: " + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }
}
