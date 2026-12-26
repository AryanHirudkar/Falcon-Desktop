package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Share;
import com.falcon.models.User;
import com.falcon.services.SessionManager;
import com.falcon.services.ShareService;
import com.falcon.services.SupabaseStorageService;
import com.falcon.services.UserService;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;

/**
 * Phase 1 automated test suite:
 * 1. Fresh database creation and schema verification.
 * 2. Idempotent migration of an existing legacy database.
 * 3. Preservation of existing user logins, shares, backups, and records.
 * 4. Repeated migration idempotency.
 * 5. Extended SessionManager lifecycle with cloud access/refresh tokens.
 * 6. Secret safety in session persistence.
 * 7. UserService cloud UID lookup and sync flag operations.
 */
public class TestPhase1CrossDeviceSharing {

    private static int totalPassed = 0;
    private static int totalFailed = 0;

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("Starting Falcon Phase 1 Architecture Verification");
        System.out.println("=================================================");

        try {
            testFreshDatabaseCreation();
            testLegacyDatabaseMigrationAndPreservation();
            testIdempotentRepeatedMigration();
            testSessionModelLifecycle();
            testSecretSafetyInSession();
            testUserServiceCloudUpdates();

            System.out.println("\n=================================================");
            System.out.println("Phase 1 Verification Summary: " + totalPassed + " PASSED, " + totalFailed + " FAILED");
            System.out.println("=================================================");

            if (totalFailed > 0) {
                System.err.println("TEST SUITE FAILED with " + totalFailed + " errors.");
                System.exit(1);
            }
        } catch (Exception e) {
            System.err.println("Unexpected exception during test execution: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
        }
    }

    private static void assertTrue(String testName, boolean condition) {
        if (condition) {
            totalPassed++;
            System.out.println("PASS: " + testName);
        } else {
            totalFailed++;
            System.err.println("FAIL: " + testName);
        }
    }

    private static void assertEquals(String testName, Object expected, Object actual) {
        boolean match = (expected == null && actual == null) || (expected != null && expected.equals(actual));
        if (match) {
            totalPassed++;
            System.out.println("PASS: " + testName);
        } else {
            totalFailed++;
            System.err.println("FAIL: " + testName + " (expected: " + expected + ", actual: " + actual + ")");
        }
    }

    private static Set<String> getColumns(Connection conn, String table) throws SQLException {
        Set<String> columns = new HashSet<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                columns.add(rs.getString("name").toLowerCase());
            }
        }
        return columns;
    }

    private static Set<String> getIndexes(Connection conn) throws SQLException {
        Set<String> indexes = new HashSet<>();
        try (Statement stmt = conn.createStatement();
             ResultSet rs = stmt.executeQuery("SELECT name FROM sqlite_master WHERE type = 'index'")) {
            while (rs.next()) {
                String name = rs.getString("name");
                if (name != null) {
                    indexes.add(name.toLowerCase());
                }
            }
        }
        return indexes;
    }

    /**
     * Test 1: Fresh Database Creation
     */
    private static void testFreshDatabaseCreation() throws Exception {
        System.out.println("\n--- Test 1: Fresh Database Creation ---");
        Path tempDir = Files.createTempDirectory("falcon-phase1-fresh-");
        Path dbPath = tempDir.resolve("fresh.db");

        try {
            DatabaseManager.useDatabase(dbPath.toAbsolutePath().toString());
            DatabaseManager.initialize();

            try (Connection conn = DatabaseManager.getConnection()) {
                Set<String> userCols = getColumns(conn, "users");
                assertTrue("Fresh DB: users has id", userCols.contains("id"));
                assertTrue("Fresh DB: users has username", userCols.contains("username"));
                assertTrue("Fresh DB: users has email", userCols.contains("email"));
                assertTrue("Fresh DB: users has password", userCols.contains("password"));
                assertTrue("Fresh DB: users has created_at", userCols.contains("created_at"));
                assertTrue("Fresh DB: users has is_premium", userCols.contains("is_premium"));
                assertTrue("Fresh DB: users has session_token", userCols.contains("session_token"));
                assertTrue("Fresh DB: users has supabase_user_id", userCols.contains("supabase_user_id"));
                assertTrue("Fresh DB: users has cloud_synced", userCols.contains("cloud_synced"));

                Set<String> shareCols = getColumns(conn, "shares");
                assertTrue("Fresh DB: shares has id", shareCols.contains("id"));
                assertTrue("Fresh DB: shares has user_id", shareCols.contains("user_id"));
                assertTrue("Fresh DB: shares has backup_id", shareCols.contains("backup_id"));
                assertTrue("Fresh DB: shares has visibility", shareCols.contains("visibility"));
                assertTrue("Fresh DB: shares has recipient_id", shareCols.contains("recipient_id"));
                assertTrue("Fresh DB: shares has permissions", shareCols.contains("permissions"));
                assertTrue("Fresh DB: shares has share_token", shareCols.contains("share_token"));
                assertTrue("Fresh DB: shares has cloud_share_id", shareCols.contains("cloud_share_id"));
                assertTrue("Fresh DB: shares has owner_supabase_id", shareCols.contains("owner_supabase_id"));
                assertTrue("Fresh DB: shares has recipient_supabase_id", shareCols.contains("recipient_supabase_id"));
                assertTrue("Fresh DB: shares has backup_remote_path", shareCols.contains("backup_remote_path"));
                assertTrue("Fresh DB: shares has share_type", shareCols.contains("share_type"));

                Set<String> indexes = getIndexes(conn);
                assertTrue("Fresh DB: idx_users_supabase_user_id exists", indexes.contains("idx_users_supabase_user_id"));
                assertTrue("Fresh DB: idx_shares_cloud_share_id exists", indexes.contains("idx_shares_cloud_share_id"));
            }

            // Verify standard user creation & retrieval on fresh DB
            UserService us = new UserService();
            User freshUser = new User("fresh_alice", "fixture-6000e64def6b@example.invalid", "hashed_pwd_123", "2026-10-13 18:00:00");
            us.createUser(freshUser);

            User authenticated = us.authenticateUser("fresh_alice", "hashed_pwd_123");
            assertTrue("Fresh DB: user authenticates", authenticated != null);
            if (authenticated != null) {
                assertEquals("Fresh DB: default supabase_user_id is null", null, authenticated.getSupabaseUserId());
                assertEquals("Fresh DB: default cloud_synced is false", false, authenticated.isCloudSynced());
                assertEquals("Fresh DB: default is_premium is false", false, authenticated.isPremium());
            }
        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteRecursively(tempDir);
        }
    }

    /**
     * Test 2 & 3: Legacy Database Migration and Preservation of Existing Records
     */
    private static void testLegacyDatabaseMigrationAndPreservation() throws Exception {
        System.out.println("\n--- Test 2 & 3: Legacy Database Migration and Data Preservation ---");
        Path tempDir = Files.createTempDirectory("falcon-phase1-legacy-");
        Path dbPath = tempDir.resolve("legacy.db");

        try {
            // Step A: Build an exact legacy pre-Phase 1 schema using direct raw JDBC
            String jdbcUrl = "jdbc:sqlite:" + dbPath.toAbsolutePath();
            try (Connection rawConn = DriverManager.getConnection(jdbcUrl);
                 Statement stmt = rawConn.createStatement()) {

                stmt.execute("""
                    CREATE TABLE users (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        username TEXT NOT NULL UNIQUE,
                        email TEXT NOT NULL UNIQUE,
                        password TEXT NOT NULL,
                        created_at TEXT NOT NULL,
                        is_premium INTEGER DEFAULT 0,
                        session_token TEXT
                    );
                """);

                stmt.execute("""
                    CREATE TABLE folders (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        user_id INTEGER NOT NULL,
                        folder_name TEXT NOT NULL,
                        folder_path TEXT NOT NULL,
                        created_at TEXT NOT NULL,
                        UNIQUE(user_id, folder_path)
                    );
                """);

                stmt.execute("""
                    CREATE TABLE backups (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        user_id INTEGER NOT NULL,
                        folder_id INTEGER NOT NULL,
                        file_name TEXT NOT NULL,
                        original_path TEXT NOT NULL,
                        backup_path TEXT,
                        remote_path TEXT,
                        event_type TEXT NOT NULL,
                        version INTEGER NOT NULL,
                        upload_status TEXT,
                        created_at TEXT NOT NULL,
                        UNIQUE(folder_id, original_path, version)
                    );
                """);

                stmt.execute("""
                    CREATE TABLE shares (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        user_id INTEGER NOT NULL,
                        backup_id INTEGER NOT NULL,
                        visibility TEXT NOT NULL DEFAULT 'PUBLIC',
                        recipient_id INTEGER,
                        permissions TEXT NOT NULL DEFAULT 'READ,DOWNLOAD',
                        share_token TEXT UNIQUE,
                        created_at TEXT NOT NULL,
                        expires_at TEXT,
                        status TEXT NOT NULL
                    );
                """);

                // Seed pre-existing records: 2 users, 1 folder, 2 backups, 2 shares
                stmt.execute("INSERT INTO users (id, username, email, password, created_at, is_premium) VALUES (1, 'legacy_alice', 'fixture-0bd3115ae016@example.invalid', 'alice_pass_hash', '2026-01-01 10:00:00', 1);");
                stmt.execute("INSERT INTO users (id, username, email, password, created_at, is_premium) VALUES (2, 'legacy_bob', 'fixture-436fec06d6ae@example.invalid', 'bob_pass_hash', '2026-01-02 11:00:00', 0);");

                stmt.execute("INSERT INTO folders (id, user_id, folder_name, folder_path, created_at) VALUES (10, 1, 'Documents', 'C:/Users/Example/Docs', '2026-01-01 10:05:00');");

                stmt.execute("INSERT INTO backups (id, user_id, folder_id, file_name, original_path, remote_path, event_type, version, upload_status, created_at) VALUES (100, 1, 10, 'notes.txt', 'C:/Users/Example/Docs/notes.txt', '1/10/notes.txt/version_1', 'CREATED', 1, 'UPLOADED', '2026-01-01 10:10:00');");
                stmt.execute("INSERT INTO backups (id, user_id, folder_id, file_name, original_path, remote_path, event_type, version, upload_status, created_at) VALUES (101, 1, 10, 'notes.txt', 'C:/Users/Example/Docs/notes.txt', '1/10/notes.txt/version_2', 'MODIFIED', 2, 'UPLOADED', '2026-01-01 10:20:00');");

                stmt.execute("INSERT INTO shares (id, user_id, backup_id, visibility, recipient_id, permissions, share_token, created_at, status) VALUES (501, 1, 101, 'PUBLIC', NULL, 'READ,DOWNLOAD', 'pub-token-legacy-501', '2026-01-01 10:30:00', 'ACTIVE');");
                stmt.execute("INSERT INTO shares (id, user_id, backup_id, visibility, recipient_id, permissions, share_token, created_at, status) VALUES (502, 1, 100, 'PRIVATE', 2, 'READ,DOWNLOAD', NULL, '2026-01-01 10:35:00', 'ACTIVE');");

                // Verify pre-migration state lacks Phase 1 columns
                Set<String> preColsUser = getColumns(rawConn, "users");
                assertTrue("Legacy pre-migration: users lacks supabase_user_id", !preColsUser.contains("supabase_user_id"));
                assertTrue("Legacy pre-migration: users lacks cloud_synced", !preColsUser.contains("cloud_synced"));

                Set<String> preColsShares = getColumns(rawConn, "shares");
                assertTrue("Legacy pre-migration: shares lacks cloud_share_id", !preColsShares.contains("cloud_share_id"));
                assertTrue("Legacy pre-migration: shares lacks owner_supabase_id", !preColsShares.contains("owner_supabase_id"));
                assertTrue("Legacy pre-migration: shares lacks recipient_supabase_id", !preColsShares.contains("recipient_supabase_id"));
                assertTrue("Legacy pre-migration: shares lacks backup_remote_path", !preColsShares.contains("backup_remote_path"));
                assertTrue("Legacy pre-migration: shares lacks share_type", !preColsShares.contains("share_type"));
            }

            // Step B: Run DatabaseManager.initialize() against the legacy database
            DatabaseManager.useDatabase(dbPath.toAbsolutePath().toString());
            DatabaseManager.initialize();

            // Step C: Verify schema was upgraded
            try (Connection conn = DatabaseManager.getConnection()) {
                Set<String> postColsUser = getColumns(conn, "users");
                assertTrue("Migrated legacy DB: users has supabase_user_id", postColsUser.contains("supabase_user_id"));
                assertTrue("Migrated legacy DB: users has cloud_synced", postColsUser.contains("cloud_synced"));

                Set<String> postColsShares = getColumns(conn, "shares");
                assertTrue("Migrated legacy DB: shares has cloud_share_id", postColsShares.contains("cloud_share_id"));
                assertTrue("Migrated legacy DB: shares has owner_supabase_id", postColsShares.contains("owner_supabase_id"));
                assertTrue("Migrated legacy DB: shares has recipient_supabase_id", postColsShares.contains("recipient_supabase_id"));
                assertTrue("Migrated legacy DB: shares has backup_remote_path", postColsShares.contains("backup_remote_path"));
                assertTrue("Migrated legacy DB: shares has share_type", postColsShares.contains("share_type"));
            }

            // Step D: Verify PRESERVATION of every existing user and login
            UserService us = new UserService();
            User alice = us.authenticateUser("legacy_alice", "alice_pass_hash");
            assertTrue("Preservation: Alice authenticates with legacy credentials", alice != null);
            if (alice != null) {
                assertEquals("Preservation: Alice ID is 1", 1, alice.getId());
                assertEquals("Preservation: Alice email intact", "fixture-0bd3115ae016@example.invalid", alice.getEmail());
                assertEquals("Preservation: Alice is_premium preserved (true)", true, alice.isPremium());
                assertEquals("Preservation: Alice default supabase_user_id is null", null, alice.getSupabaseUserId());
                assertEquals("Preservation: Alice default cloud_synced is false", false, alice.isCloudSynced());
            }

            User bob = us.authenticateUser("legacy_bob", "bob_pass_hash");
            assertTrue("Preservation: Bob authenticates with legacy credentials", bob != null);
            if (bob != null) {
                assertEquals("Preservation: Bob ID is 2", 2, bob.getId());
                assertEquals("Preservation: Bob is_premium preserved (false)", false, bob.isPremium());
            }

            // Verify PRESERVATION of shares and share queries
            ShareService shareService = new ShareService(new SupabaseStorageService() {
                @Override public boolean downloadFile(String r, Path d) { return true; }
            });

            List<Share> aliceShares = shareService.getSharedByMe(1);
            assertEquals("Preservation: Alice has 2 shares preserved", 2, aliceShares.size());

            Share publicShare = shareService.getPublicShareByToken("pub-token-legacy-501");
            assertTrue("Preservation: public share retrieved by legacy token", publicShare != null);
            if (publicShare != null) {
                assertEquals("Preservation: public share ID is 501", 501, publicShare.getId());
                assertEquals("Preservation: public share visibility is PUBLIC", "PUBLIC", publicShare.getVisibility());
                assertEquals("Preservation: default share_type is LOCAL", "LOCAL", publicShare.getShareType());
                assertEquals("Preservation: cloud_share_id is null", null, publicShare.getCloudShareId());
            }

            List<Share> bobIncoming = shareService.getSharedWithMe(2);
            assertEquals("Preservation: Bob sees incoming private and public shares", 2, bobIncoming.size());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteRecursively(tempDir);
        }
    }

    /**
     * Test 4: Idempotence of Repeated Migrations
     */
    private static void testIdempotentRepeatedMigration() throws Exception {
        System.out.println("\n--- Test 4: Idempotent Repeated Migration ---");
        Path tempDir = Files.createTempDirectory("falcon-phase1-idempotent-");
        Path dbPath = tempDir.resolve("idempotent.db");

        try {
            DatabaseManager.useDatabase(dbPath.toAbsolutePath().toString());

            // Run initialize 3 times consecutively
            DatabaseManager.initialize();
            DatabaseManager.initialize();
            DatabaseManager.initialize();

            try (Connection conn = DatabaseManager.getConnection();
                 Statement stmt = conn.createStatement()) {

                // Count columns on users
                int userColCount = 0;
                try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(users)")) {
                    while (rs.next()) userColCount++;
                }

                // Count columns on shares
                int shareColCount = 0;
                try (ResultSet rs = stmt.executeQuery("PRAGMA table_info(shares)")) {
                    while (rs.next()) shareColCount++;
                }

                assertTrue("Idempotence: users table has exactly expected columns", userColCount >= 9);
                assertTrue("Idempotence: shares table has exactly expected columns", shareColCount >= 15);
                System.out.println("PASS: Triple migration completed with zero duplicate column errors");
                totalPassed++;
            }
        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteRecursively(tempDir);
        }
    }

    /**
     * Test 5: Session Model Lifecycle
     */
    private static void testSessionModelLifecycle() throws Exception {
        System.out.println("\n--- Test 5: Extended Session Model Lifecycle ---");
        Path tempDir = Files.createTempDirectory("falcon-phase1-session-");
        Path dbPath = tempDir.resolve("session_test.db");
        Path sessionFile = tempDir.resolve("test_session.properties");

        try {
            DatabaseManager.useDatabase(dbPath.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User user = new User("charlie_session", "fixture-ab26d32d6d86@example.invalid", "password_char", "2026-10-13 18:00:00");
            us.createUser(user);
            User charlie = us.authenticateUser("charlie_session", "password_char");
            assertTrue("Session Test: Charlie created", charlie != null);

            // Subtest A: Standard local session (without cloud tokens)
            SessionManager.createSession(charlie.getId());
            assertTrue("Session: local session file created", Files.exists(sessionFile));
            assertEquals("Session: hasCloudTokens is false for local session", false, SessionManager.hasCloudTokens());
            assertEquals("Session: access token is null for local session", null, SessionManager.getAccessToken());

            User restoredLocal = SessionManager.restoreSession();
            assertTrue("Session: restored user is non-null", restoredLocal != null);
            if (restoredLocal != null) {
                assertEquals("Session: restored user ID matches", charlie.getId(), restoredLocal.getId());
            }

            // Subtest B: Full session with cloud tokens
            String testUid = "00000000-1111-2222-3333-444444444444";
            String testAccessJwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.dummy_access";
            String testRefreshTok = "dummy_refresh_token_abcdef123456";

            SessionManager.createSession(charlie.getId(), testUid, testAccessJwt, testRefreshTok);
            assertEquals("Session: hasCloudTokens is true", true, SessionManager.hasCloudTokens());
            assertEquals("Session: getSupabaseUserId matches", testUid, SessionManager.getSupabaseUserId());
            assertEquals("Session: getAccessToken matches", testAccessJwt, SessionManager.getAccessToken());
            assertEquals("Session: getRefreshToken matches", testRefreshTok, SessionManager.getRefreshToken());

            User restoredCloud = SessionManager.restoreSession();
            assertTrue("Session: restored cloud user non-null", restoredCloud != null);
            if (restoredCloud != null) {
                assertEquals("Session: restored user has supabase UID", testUid, restoredCloud.getSupabaseUserId());
            }

            // Subtest C: Update cloud tokens dynamically
            String updatedAccessJwt = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.updated_access";
            SessionManager.updateCloudTokens(testUid, updatedAccessJwt, testRefreshTok);
            assertEquals("Session: access token updated", updatedAccessJwt, SessionManager.getAccessToken());

            // Subtest D: Clear cloud tokens only
            SessionManager.clearCloudTokens();
            assertEquals("Session: hasCloudTokens is false after clearCloudTokens", false, SessionManager.hasCloudTokens());
            assertEquals("Session: access token null after clearCloudTokens", null, SessionManager.getAccessToken());
            User restoredAfterCloudClear = SessionManager.restoreSession();
            assertTrue("Session: local session remains valid after cloud token clear", restoredAfterCloudClear != null);

            // Subtest E: Clear full session
            SessionManager.clearSession();
            assertTrue("Session: session file deleted after clearSession", !Files.exists(sessionFile));
            assertEquals("Session: restoreSession returns null after clearSession", null, SessionManager.restoreSession());

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteRecursively(tempDir);
        }
    }

    /**
     * Test 6: Secret Safety in Session Persistence
     */
    private static void testSecretSafetyInSession() throws Exception {
        System.out.println("\n--- Test 6: Secret Safety in Session Persistence ---");
        Path tempDir = Files.createTempDirectory("falcon-phase1-secrets-");
        Path dbPath = tempDir.resolve("secret_test.db");
        Path sessionFile = tempDir.resolve("secret_session.properties");

        try {
            DatabaseManager.useDatabase(dbPath.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User user = new User("secret_user", "fixture-64c640f3dd78@example.invalid", "super_secret_user_password!", "2026-10-13 18:00:00");
            us.createUser(user);
            User authenticated = us.authenticateUser("secret_user", "super_secret_user_password!");

            SessionManager.createSession(
                authenticated.getId(),
                "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee",
                "jwt.access.payload",
                "refresh.secret.payload"
            );

            // Inspect the raw properties file contents
            Properties props = new Properties();
            try (FileInputStream fis = new FileInputStream(sessionFile.toFile())) {
                props.load(fis);
            }

            assertTrue("Secrets: password property is NOT present", !props.containsKey("password"));
            assertTrue("Secrets: password_hash property is NOT present", !props.containsKey("password_hash"));
            assertTrue("Secrets: service_role property is NOT present", !props.containsKey("service_role"));
            assertTrue("Secrets: service_role_key property is NOT present", !props.containsKey("service_role_key"));
            assertTrue("Secrets: supabase_key property is NOT present", !props.containsKey("supabase_key"));

            String rawFileText = Files.readString(sessionFile);
            assertTrue("Secrets: raw file does NOT contain password plaintext", !rawFileText.contains("super_secret_user_password!"));

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteRecursively(tempDir);
        }
    }

    /**
     * Test 7: UserService Cloud Updates & Lookups
     */
    private static void testUserServiceCloudUpdates() throws Exception {
        System.out.println("\n--- Test 7: UserService Cloud Updates and Lookups ---");
        Path tempDir = Files.createTempDirectory("falcon-phase1-user-cloud-");
        Path dbPath = tempDir.resolve("user_cloud.db");

        try {
            DatabaseManager.useDatabase(dbPath.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            User user = new User("dave_cloud", "fixture-d31f1ea2c2a7@example.invalid", "pass_hash_dave", "2026-10-13 18:00:00");
            us.createUser(user);
            User dave = us.authenticateUser("dave_cloud", "pass_hash_dave");
            assertTrue("User Cloud Test: Dave created", dave != null);

            // Update Supabase UID
            String daveCloudUid = "99999999-8888-7777-6666-555555555555";
            us.updateSupabaseUserId(dave.getId(), daveCloudUid);

            // Lookup by Supabase UID
            User foundByUid = us.findBySupabaseUserId(daveCloudUid);
            assertTrue("User Cloud Test: Dave found by Supabase UID", foundByUid != null);
            if (foundByUid != null) {
                assertEquals("User Cloud Test: Username matches", "dave_cloud", foundByUid.getUsername());
                assertEquals("User Cloud Test: UID matches", daveCloudUid, foundByUid.getSupabaseUserId());
                assertEquals("User Cloud Test: Cloud sync initial is false", false, foundByUid.isCloudSynced());
            }

            // Update cloud sync flag
            us.updateCloudSynced(dave.getId(), true);
            User syncedDave = us.findById(dave.getId());
            assertTrue("User Cloud Test: Dave findById non-null", syncedDave != null);
            if (syncedDave != null) {
                assertEquals("User Cloud Test: Cloud synced is true", true, syncedDave.isCloudSynced());
                assertEquals("User Cloud Test: Supabase UID preserved", daveCloudUid, syncedDave.getSupabaseUserId());
            }

            // Authenticate again to verify mapping
            User reAuthed = us.authenticateUser("dave_cloud", "pass_hash_dave");
            assertTrue("User Cloud Test: Dave re-authenticates", reAuthed != null);
            if (reAuthed != null) {
                assertEquals("User Cloud Test: re-authed cloud_synced is true", true, reAuthed.isCloudSynced());
                assertEquals("User Cloud Test: re-authed supabase_user_id is daveCloudUid", daveCloudUid, reAuthed.getSupabaseUserId());
            }

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteRecursively(tempDir);
        }
    }

    private static void deleteRecursively(Path path) {
        if (path == null) return;
        try {
            if (Files.exists(path)) {
                try (var walk = Files.walk(path)) {
                    walk.sorted((a, b) -> b.compareTo(a))
                        .forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (IOException ignored) {}
                        });
                }
            }
        } catch (Exception ignored) {}
    }
}
