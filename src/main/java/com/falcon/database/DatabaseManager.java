package com.falcon.database;

import com.falcon.app.AppPaths;
import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

public class DatabaseManager {

    private static final String DATA_DIR = AppPaths.getDataDir();
private static final String DEFAULT_DB_PATH = AppPaths.getDatabaseFile();
private static volatile String dbPath = DEFAULT_DB_PATH;

    /**
     * Point subsequent initialize()/getConnection() calls at a different SQLite file.
     * Intended for isolated tests; production should keep the default path.
     */
    public static void useDatabase(String path) {
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("Database path is required");
        }
        dbPath = path;
    }

    public static void resetToDefaultDatabase() {
        dbPath = DEFAULT_DB_PATH;
    }

    public static String getDatabasePath() {
        return dbPath;
    }

    public static void initialize() {
        File dbFile = new File(dbPath);
        File parent = dbFile.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }

        if (DEFAULT_DB_PATH.equals(dbPath)) {
            File backupDir = new File(AppPaths.getBackupDir());
            if (!backupDir.exists()) {
                backupDir.mkdirs();
            }
        }

        // Initialize table
        String createUsersTable = """
            CREATE TABLE IF NOT EXISTS users (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                username TEXT NOT NULL UNIQUE,
                email TEXT NOT NULL UNIQUE,
                password TEXT,
                created_at TEXT NOT NULL,
                is_premium INTEGER DEFAULT 0,
                session_token TEXT,
                supabase_user_id TEXT,
                cloud_synced INTEGER DEFAULT 0
            );
        """;

        String createFoldersTable = """
            CREATE TABLE IF NOT EXISTS folders (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL,
                folder_name TEXT NOT NULL,
                folder_path TEXT NOT NULL,
                created_at TEXT NOT NULL,
                UNIQUE(user_id, folder_path)
            );
        """;

        String createBackupsTable = """
            CREATE TABLE IF NOT EXISTS backups (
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
                label TEXT,
                note TEXT,
                is_pinned INTEGER DEFAULT 0,
                is_active INTEGER DEFAULT 0,
                UNIQUE(folder_id, original_path, version)
            );
        """;

        String createBackupsIndex = """
            CREATE INDEX IF NOT EXISTS idx_backups_folder_file
            ON backups(folder_id, original_path);
        """;

        String createSharesTable = """
            CREATE TABLE IF NOT EXISTS shares (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL,
                backup_id INTEGER NOT NULL,
                visibility TEXT NOT NULL DEFAULT 'PUBLIC',
                recipient_id INTEGER,
                permissions TEXT NOT NULL DEFAULT 'READ,DOWNLOAD',
                share_token TEXT NOT NULL UNIQUE,
                created_at TEXT NOT NULL,
                expires_at TEXT,
                status TEXT NOT NULL,
                cloud_share_id INTEGER,
                owner_supabase_id TEXT,
                recipient_supabase_id TEXT,
                backup_remote_path TEXT,
                share_type TEXT DEFAULT 'LOCAL',
                file_name TEXT,
                version INTEGER,
                owner_username TEXT,
                recipient_username TEXT,
                target_type TEXT DEFAULT 'FILE',
                folder_id INTEGER,
                shared_folder_path TEXT,
                folder_manifest_json TEXT
            );
        """;

        String createSharesIndex = """
            CREATE INDEX IF NOT EXISTS idx_shares_user_status
            ON shares(user_id, status);
        """;

        String createShareRequestsTable = """
            CREATE TABLE IF NOT EXISTS share_requests (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                sender_id INTEGER NOT NULL,
                recipient_id INTEGER NOT NULL,
                backup_id INTEGER NOT NULL,
                status TEXT NOT NULL,
                created_at TEXT NOT NULL,
                responded_at TEXT
            );
        """;

        String createShareRequestsRecipientIndex = """
            CREATE INDEX IF NOT EXISTS idx_share_requests_recipient_status
            ON share_requests(recipient_id, status);
        """;

        String createShareRequestsSenderIndex = """
            CREATE INDEX IF NOT EXISTS idx_share_requests_sender_status
            ON share_requests(sender_id, status);
        """;

        String createSnapshotsTable = """
            CREATE TABLE IF NOT EXISTS snapshots (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL,
                folder_id INTEGER NOT NULL,
                name TEXT NOT NULL,
                created_at TEXT NOT NULL,
                UNIQUE(user_id, folder_id, name)
            );
        """;

        String createSnapshotsIndex = """
            CREATE INDEX IF NOT EXISTS idx_snapshots_user_folder
            ON snapshots(user_id, folder_id);
        """;

        String createSnapshotFilesTable = """
            CREATE TABLE IF NOT EXISTS snapshot_files (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                snapshot_id INTEGER NOT NULL,
                backup_id INTEGER NOT NULL,
                FOREIGN KEY (snapshot_id) REFERENCES snapshots(id),
                FOREIGN KEY (backup_id) REFERENCES backups(id)
            );
        """;

        String createSnapshotFilesIndex = """
            CREATE INDEX IF NOT EXISTS idx_snapshot_files_snapshot
            ON snapshot_files(snapshot_id);
        """;

        String createDownloadsTable = """
            CREATE TABLE IF NOT EXISTS downloads (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL,
                filename TEXT NOT NULL,
                source_path TEXT NOT NULL,
                version INTEGER NOT NULL,
                owner_username TEXT NOT NULL,
                local_path TEXT NOT NULL,
                downloaded_at TEXT NOT NULL,
                FOREIGN KEY (user_id) REFERENCES users(id)
            );
        """;

        String createActivityLogTable = """
            CREATE TABLE IF NOT EXISTS activity_log (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL,
                activity_type TEXT NOT NULL,
                title TEXT NOT NULL,
                details TEXT,
                created_at TEXT NOT NULL
            );
        """;

        String createActivityLogIndex = """
            CREATE INDEX IF NOT EXISTS idx_activity_log_user_created
            ON activity_log(user_id, created_at);
        """;

        try (Connection conn = getConnection();
             Statement stmt = conn.createStatement()) {
            
            stmt.execute(createUsersTable);
            stmt.execute(createFoldersTable);
            stmt.execute(createBackupsTable);
            stmt.execute(createBackupsIndex);
            stmt.execute(createSharesTable);
            stmt.execute(createSharesIndex);
            stmt.execute(createShareRequestsTable);
            stmt.execute(createShareRequestsRecipientIndex);
            stmt.execute(createShareRequestsSenderIndex);
            stmt.execute(createSnapshotsTable);
            stmt.execute(createSnapshotsIndex);
            stmt.execute(createSnapshotFilesTable);
            stmt.execute(createSnapshotFilesIndex);
            stmt.execute("CREATE TABLE IF NOT EXISTS notifications (id INTEGER PRIMARY KEY AUTOINCREMENT, user_id INTEGER, title TEXT, message TEXT, type TEXT, reference_id INTEGER, is_read INTEGER DEFAULT 0, created_at TEXT, FOREIGN KEY(user_id) REFERENCES users(id))");
            stmt.execute(createActivityLogTable);
            stmt.execute(createDownloadsTable);
            stmt.execute(createActivityLogIndex);
            migrateBackupsTable(conn);
            addColumnIfMissing(conn, "users", "session_token", "TEXT");
            addColumnIfMissing(conn, "shares", "visibility", "TEXT");
            addColumnIfMissing(conn, "shares", "recipient_id", "INTEGER");
            addColumnIfMissing(conn, "shares", "permissions", "TEXT");
            addColumnIfMissing(conn, "snapshots", "description", "TEXT");
            addColumnIfMissing(conn, "snapshots", "scope", "TEXT NOT NULL DEFAULT 'FOLDER'");
            addColumnIfMissing(conn, "snapshots", "target_path", "TEXT");
            addColumnIfMissing(conn, "snapshots", "status", "TEXT DEFAULT 'LOCAL'");
            addColumnIfMissing(conn, "snapshots", "total_files", "INTEGER DEFAULT 0");
            addColumnIfMissing(conn, "snapshots", "total_bytes", "INTEGER DEFAULT 0");

            stmt.execute("""
                CREATE TABLE IF NOT EXISTS snapshot_items (
                    id INTEGER PRIMARY KEY AUTOINCREMENT,
                    snapshot_id INTEGER NOT NULL,
                    relative_path TEXT NOT NULL,
                    original_path TEXT NOT NULL,
                    file_size INTEGER NOT NULL DEFAULT 0,
                    content_hash TEXT NOT NULL,
                    storage_path TEXT,
                    remote_path TEXT,
                    is_directory INTEGER NOT NULL DEFAULT 0,
                    created_at TEXT NOT NULL,
                    FOREIGN KEY (snapshot_id) REFERENCES snapshots(id) ON DELETE CASCADE
                )
            """);
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_snapshot_items_snapshot ON snapshot_items(snapshot_id)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_snapshot_items_hash ON snapshot_items(content_hash)");

            migratePhase1CrossDeviceSharing(conn);
            ensurePasswordNullable(conn);

            stmt.execute("CREATE INDEX IF NOT EXISTS idx_users_supabase_user_id ON users(supabase_user_id)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_shares_cloud_share_id ON shares(cloud_share_id)");
            stmt.execute("CREATE INDEX IF NOT EXISTS idx_shares_folder_id ON shares(folder_id)");
            
            System.out.println("Database initialized successfully.");
            
        } catch (SQLException e) {
            System.err.println("Database initialization failed: " + e.getMessage());
            e.printStackTrace();
        }
    }

    public static Connection getConnection() throws SQLException {
        Connection conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("PRAGMA busy_timeout = 5000;");
            stmt.execute("PRAGMA journal_mode = WAL;");
        } catch (SQLException ignored) {}
        return conn;
    }

    private static void migrateBackupsTable(Connection conn) {
        addColumnIfMissing(conn, "backups", "remote_path", "TEXT");
        addColumnIfMissing(conn, "backups", "upload_status", "TEXT");
        addColumnIfMissing(conn, "backups", "label", "TEXT");
        addColumnIfMissing(conn, "backups", "note", "TEXT");
        addColumnIfMissing(conn, "backups", "is_pinned", "INTEGER DEFAULT 0");
        addColumnIfMissing(conn, "backups", "is_active", "INTEGER DEFAULT 0");
        addColumnIfMissing(conn, "users", "is_premium", "INTEGER DEFAULT 0");

        // Backfill is_active = 1 for the latest created version of each file if no version is marked active
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("""
                UPDATE backups
                SET is_active = 1
                WHERE id IN (
                    SELECT b1.id
                    FROM backups b1
                    JOIN (
                        SELECT folder_id, original_path, MAX(version) AS max_v
                        FROM backups
                        GROUP BY folder_id, original_path
                    ) m ON b1.folder_id = m.folder_id AND b1.original_path = m.original_path AND b1.version = m.max_v
                    WHERE NOT EXISTS (
                        SELECT 1 FROM backups b2
                        WHERE b2.folder_id = b1.folder_id
                          AND b2.original_path = b1.original_path
                          AND b2.is_active = 1
                    )
                )
            """);
        } catch (SQLException ignored) {}
    }

    private static void migratePhase1CrossDeviceSharing(Connection conn) {
        // Users table: cloud identity UUID and synchronization status flag
        addColumnIfMissing(conn, "users", "supabase_user_id", "TEXT");
        addColumnIfMissing(conn, "users", "cloud_synced", "INTEGER DEFAULT 0");

        // Shares table: cloud cross-device sharing metadata
        addColumnIfMissing(conn, "shares", "cloud_share_id", "INTEGER");
        addColumnIfMissing(conn, "shares", "owner_supabase_id", "TEXT");
        addColumnIfMissing(conn, "shares", "recipient_supabase_id", "TEXT");
        addColumnIfMissing(conn, "shares", "backup_remote_path", "TEXT");
        addColumnIfMissing(conn, "shares", "share_type", "TEXT DEFAULT 'LOCAL'");
        addColumnIfMissing(conn, "shares", "file_name", "TEXT");
        addColumnIfMissing(conn, "shares", "version", "INTEGER");
        addColumnIfMissing(conn, "shares", "owner_username", "TEXT");
        addColumnIfMissing(conn, "shares", "recipient_username", "TEXT");
        addColumnIfMissing(conn, "shares", "target_type", "TEXT DEFAULT 'FILE'");
        addColumnIfMissing(conn, "shares", "folder_id", "INTEGER");
        addColumnIfMissing(conn, "shares", "shared_folder_path", "TEXT");
        addColumnIfMissing(conn, "shares", "folder_manifest_json", "TEXT");
    }

    public static boolean columnExists(Connection conn, String table, String column) {
        try (Statement stmt = conn.createStatement();
             java.sql.ResultSet rs = stmt.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (rs.next()) {
                if (column.equalsIgnoreCase(rs.getString("name"))) {
                    return true;
                }
            }
        } catch (SQLException e) {
            return false;
        }
        return false;
    }

    public static void addColumnIfMissing(Connection conn, String table, String column, String type) {
        if (columnExists(conn, table, column)) {
            return;
        }
        try (Statement stmt = conn.createStatement()) {
            stmt.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
        } catch (SQLException e) {
            if (!e.getMessage().contains("duplicate column name")) {
                System.err.println("Migration warning for " + table + "." + column + ": " + e.getMessage());
            }
        }
    }

    public static void ensurePasswordNullable(Connection conn) {
        try {
            boolean isNotNull = false;
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA table_info(users)")) {
                while (rs.next()) {
                    if ("password".equalsIgnoreCase(rs.getString("name"))) {
                        if (rs.getInt("notnull") == 1) {
                            isNotNull = true;
                        }
                        break;
                    }
                }
            }
            if (isNotNull) {
                boolean fksWereOn = false;
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("PRAGMA foreign_keys;")) {
                    if (rs.next()) {
                        fksWereOn = (rs.getInt(1) == 1);
                    }
                }

                Integer oldSeq = null;
                try (Statement st = conn.createStatement();
                     ResultSet rs = st.executeQuery("SELECT seq FROM sqlite_sequence WHERE name='users'")) {
                    if (rs.next()) {
                        oldSeq = rs.getInt(1);
                    }
                }

                try (Statement stmt = conn.createStatement()) {
                    if (fksWereOn) {
                        stmt.execute("PRAGMA foreign_keys = OFF;");
                    }
                    stmt.execute("BEGIN TRANSACTION;");
                    try {
                        stmt.execute("""
                            CREATE TABLE users_nullable_pwd (
                                id INTEGER PRIMARY KEY AUTOINCREMENT,
                                username TEXT NOT NULL UNIQUE,
                                email TEXT NOT NULL UNIQUE,
                                password TEXT,
                                created_at TEXT NOT NULL,
                                is_premium INTEGER DEFAULT 0,
                                session_token TEXT,
                                supabase_user_id TEXT,
                                cloud_synced INTEGER DEFAULT 0
                            );
                        """);
                        stmt.execute("INSERT INTO users_nullable_pwd SELECT id, username, email, password, created_at, is_premium, session_token, supabase_user_id, cloud_synced FROM users;");
                        stmt.execute("DROP TABLE users;");
                        stmt.execute("ALTER TABLE users_nullable_pwd RENAME TO users;");
                        stmt.execute("CREATE INDEX IF NOT EXISTS idx_users_supabase_user_id ON users(supabase_user_id);");
                        if (oldSeq != null) {
                            stmt.execute("UPDATE sqlite_sequence SET seq = " + oldSeq + " WHERE name = 'users';");
                        }

                        // Verify foreign keys before committing
                        try (ResultSet rs = stmt.executeQuery("PRAGMA foreign_key_check;")) {
                            if (rs.next()) {
                                throw new SQLException("PRAGMA foreign_key_check failed during users table migration");
                            }
                        }

                        stmt.execute("COMMIT;");
                    } catch (SQLException ex) {
                        try {
                            stmt.execute("ROLLBACK;");
                        } catch (SQLException rollbackEx) {
                            // ignore rollback error
                        }
                        throw ex;
                    } finally {
                        if (fksWereOn) {
                            try {
                                stmt.execute("PRAGMA foreign_keys = ON;");
                            } catch (SQLException ignored) {}
                        }
                    }
                }
            }
        } catch (SQLException e) {
            System.err.println("Notice: Could not relax password NOT NULL constraint: " + e.getMessage());
        }
    }
}

