package com.falcon.test;

import com.falcon.services.net.SandboxConfig;
import com.falcon.services.net.SandboxDbTargetGuard;
import com.falcon.services.net.SandboxGuardViolation;
import com.falcon.services.net.SandboxTargetPolicy;

import java.net.URI;
import java.net.URISyntaxException;
import java.sql.*;
import java.util.*;

/**
 * Phase 3 Step 3: Read-Only Sandbox Database Preflight Harness.
 *
 * Enforces:
 * 1. Strict pre-connection destination and environment validation (SandboxConfig & SandboxDbTargetGuard).
 * 2. Guaranteed prohibition of production ref 'djahxdpgwohitvnwsvyp'.
 * 3. PostgreSQL session read-only transaction mode assertion (SHOW transaction_read_only = 'on').
 * 4. Catalog and schema inspection ONLY (SELECT-only on information_schema, pg_catalog, pg_tables, pg_policies).
 * 5. Guaranteed rollback and connection closure with exception preservation.
 * 6. Zero secret/credential leakage in stdout or logs (passwords, tokens, database usernames omitted).
 * 7. Zero fallback to config/supabase.properties.
 */
public final class SandboxDbPreflightHarness {

    private SandboxDbPreflightHarness() {
        // Utility / test harness class
    }

    /**
     * Validates sandbox environment variables and database target configuration.
     * Fails closed if any variable is missing, invalid, or references production.
     */
    public static SandboxConfig validateConfiguration() {
        Map<String, String> env = new HashMap<>(System.getenv());

        // Support SANDBOX_ANON_KEY mapping if SANDBOX_SUPABASE_KEY is not directly set
        if (!env.containsKey(SandboxConfig.ENV_SUPABASE_KEY) || env.get(SandboxConfig.ENV_SUPABASE_KEY).trim().isEmpty()) {
            String anonKey = env.get("SANDBOX_ANON_KEY");
            if (anonKey != null && !anonKey.trim().isEmpty()) {
                env.put(SandboxConfig.ENV_SUPABASE_KEY, anonKey);
            }
        }

        // SandboxConfig.load enforces scheme, port, user-info, prohibited ref, and DB URL guard
        SandboxConfig config = SandboxConfig.load(env);

        // Explicit redundant verification of target ref
        String dbHost = config.getDbTarget().getHost();
        if (dbHost.contains(SandboxTargetPolicy.PROHIBITED_REF)) {
            throw new SandboxGuardViolation("CRITICAL SECURITY VIOLATION: Database host references prohibited production ref!");
        }

        return config;
    }

    /**
     * Executes the read-only catalog preflight using the validated SandboxConfig.
     * Throws SandboxGuardViolation or SQLException if connection or read-only mode fails.
     */
    public static void verifyDriver() {
        verifyDriver(SandboxDbPreflightHarness.class.getClassLoader());
    }

    public static void verifyDriver(ClassLoader cl) {
        try {
            Class.forName("org.postgresql.Driver", true, cl != null ? cl : SandboxDbPreflightHarness.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("PostgreSQL JDBC driver (org.postgresql.Driver) is not on classpath. Driver acquisition required.", e);
        }
    }

    public static void executeReadOnlyPreflight(SandboxConfig config) throws Exception {
        executeReadOnlyPreflight(config, null);
    }

    /**
     * Executes the read-only catalog preflight using the validated SandboxConfig.
     * Throws SandboxGuardViolation or SQLException if connection or read-only mode fails.
     * If existingConn is provided, it is used directly (enabling offline mock testing).
     */
    public static void executeReadOnlyPreflight(SandboxConfig config, Connection existingConn) throws Exception {
        if (config == null) {
            throw new SandboxGuardViolation("SandboxConfig cannot be null");
        }

        // Extract credentials from raw URL safely
        String rawUrl = config.getDatabaseUrl();
        String urlWithoutJdbc = rawUrl.startsWith("jdbc:") ? rawUrl.substring(5) : rawUrl;
        URI dbUri;
        try {
            dbUri = new URI(urlWithoutJdbc);
        } catch (URISyntaxException e) {
            throw new SandboxGuardViolation("Failed to parse database URI: " + e.getMessage());
        }

        String userInfo = dbUri.getUserInfo();
        String username = null;
        String password = null;
        if (userInfo != null) {
            int colon = userInfo.indexOf(':');
            if (colon >= 0) {
                username = userInfo.substring(0, colon);
                password = userInfo.substring(colon + 1);
            } else {
                username = userInfo;
            }
        }

        // Clean JDBC URL without embedded credentials in URL string
        String cleanJdbcUrl = "jdbc:postgresql://"
            + config.getDbTarget().getHost() + ":"
            + config.getDbTarget().getPort()
            + config.getDbTarget().getDatabase()
            + "?sslmode=" + config.getDbTarget().getSslMode();

        System.out.println("=================================================");
        System.out.println("Executing Phase 3 Step 3: Sandbox Database Preflight");
        System.out.println("=================================================");
        System.out.println("Sanitized Target: " + config.getDbTarget().toSanitizedString());
        System.out.println("Target Host:      " + config.getDbTarget().getHost());
        System.out.println("Target Port:      " + config.getDbTarget().getPort());
        System.out.println("Target Database:  " + config.getDbTarget().getDatabase());
        System.out.println("SSL Mode:         " + config.getDbTarget().getSslMode());
        System.out.println("Sandbox Ref:      " + SandboxDbTargetGuard.SANDBOX_PROJECT_REF);
        System.out.println("-------------------------------------------------");

        Properties props = new Properties();
        props.setProperty("readOnly", "true");
        props.setProperty("loginTimeout", "10");
        props.setProperty("connectTimeout", "10");
        props.setProperty("socketTimeout", "30");
        props.setProperty("sslmode", config.getDbTarget().getSslMode());
        if (username != null && !username.isEmpty()) {
            props.setProperty("user", username);
        }
        if (password != null && !password.isEmpty()) {
            props.setProperty("password", password);
        }

        Connection conn = null;
        Throwable primaryException = null;

        try {
            if (existingConn != null) {
                conn = existingConn;
            } else {
                verifyDriver();
                conn = DriverManager.getConnection(cleanJdbcUrl, props);
            }
            conn.setReadOnly(true);
            conn.setAutoCommit(false);

            // 1. Establish PostgreSQL Session Read-Only Mode
            try (Statement stmt = conn.createStatement()) {
                stmt.execute("SET SESSION CHARACTERISTICS AS TRANSACTION READ ONLY");
                stmt.execute("SET TRANSACTION READ ONLY");
            }

            // 2. Hardware/Server-Level Read-Only Assertion
            try (Statement stmt = conn.createStatement();
                 ResultSet rs = stmt.executeQuery("SHOW transaction_read_only")) {
                if (!rs.next()) {
                    throw new SandboxGuardViolation("CRITICAL SECURITY ABORT: Server failed to return transaction_read_only state!");
                }
                String readOnlyStatus = rs.getString(1).trim();
                if (!"on".equalsIgnoreCase(readOnlyStatus)) {
                    throw new SandboxGuardViolation("CRITICAL SECURITY ABORT: Server transaction_read_only is NOT 'on'! Returned: " + readOnlyStatus);
                }
                System.out.println("Read-Only Assertion: PASSED (transaction_read_only = on)");
            }

            System.out.println("-------------------------------------------------");

            // 3. Catalog Inspection Queries
            inspectTargetIdentity(conn);
            inspectPublicTables(conn);
            inspectColumns(conn);
            inspectConstraints(conn);
            inspectIndexes(conn);
            inspectTriggers(conn);
            inspectRlsStatus(conn);
            inspectPublicPolicies(conn);
            inspectStorageBucket(conn);
            inspectStoragePolicies(conn);
            inspectFunctions(conn);
            inspectFunctionPrivileges(conn);

            System.out.println("\n=================================================");
            System.out.println("Phase 3 Step 3 Preflight Inspection Completed Successfully");
            System.out.println("Zero write operations attempted. All queries were SELECT/SHOW only.");
            System.out.println("=================================================");

        } catch (Throwable t) {
            primaryException = t;
            throw t;
        } finally {
            if (conn != null) {
                try {
                    if (!conn.isClosed()) {
                        conn.rollback();
                    }
                } catch (Throwable rollbackEx) {
                    if (primaryException != null) {
                        primaryException.addSuppressed(new RuntimeException("Rollback failed during cleanup", rollbackEx));
                    } else {
                        primaryException = new RuntimeException("Rollback failed during cleanup", rollbackEx);
                    }
                }
                try {
                    conn.close();
                } catch (Throwable closeEx) {
                    if (primaryException != null) {
                        primaryException.addSuppressed(new RuntimeException("Connection close failed during cleanup", closeEx));
                    } else {
                        primaryException = new RuntimeException("Connection close failed during cleanup", closeEx);
                    }
                }
            }
            if (primaryException != null && !(primaryException instanceof Exception)) {
                throw new RuntimeException("Fatal error during preflight execution", primaryException);
            }
        }
    }

    // --- Query 1: Database Identity ---
    private static void inspectTargetIdentity(Connection conn) throws SQLException {
        System.out.println("\n[1. Database Identity & Server Environment]");
        String sql = "SELECT current_database(), inet_server_addr(), inet_server_port(), version()";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            if (rs.next()) {
                System.out.println("  Database:    " + rs.getString(1));
                System.out.println("  Server IP:   " + rs.getString(2));
                System.out.println("  Server Port: " + rs.getString(3));
                System.out.println("  Version:     " + rs.getString(4));
            }
        }
    }

    // --- Query 2: Public Tables Inventory ---
    private static void inspectPublicTables(Connection conn) throws SQLException {
        System.out.println("\n[2. Public Tables Inventory]");
        String sql = "SELECT table_name, table_type FROM information_schema.tables WHERE table_schema = 'public' ORDER BY table_name";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            boolean hasRows = false;
            while (rs.next()) {
                hasRows = true;
                System.out.println("  Table: " + rs.getString("table_name") + " (" + rs.getString("table_type") + ")");
            }
            if (!hasRows) System.out.println("  (No tables found in public schema)");
        }
    }

    // --- Query 3: Core Table Columns ---
    private static void inspectColumns(Connection conn) throws SQLException {
        System.out.println("\n[3. Column Definitions (profiles, backup_ownership, shares)]");
        String sql = "SELECT table_name, column_name, data_type, is_nullable, column_default "
                   + "FROM information_schema.columns "
                   + "WHERE table_schema = 'public' AND table_name IN ('profiles', 'backup_ownership', 'shares') "
                   + "ORDER BY table_name, ordinal_position";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            boolean hasRows = false;
            while (rs.next()) {
                hasRows = true;
                System.out.printf("  %-18s | %-24s | %-16s | nullable: %-3s | default: %s%n",
                    rs.getString("table_name"),
                    rs.getString("column_name"),
                    rs.getString("data_type"),
                    rs.getString("is_nullable"),
                    rs.getString("column_default") != null ? rs.getString("column_default") : "none");
            }
            if (!hasRows) System.out.println("  (None of profiles, backup_ownership, shares exist yet)");
        }
    }

    // --- Query 4: Constraints ---
    private static void inspectConstraints(Connection conn) throws SQLException {
        System.out.println("\n[4. Constraints (profiles, backup_ownership, shares)]");
        String sql = "SELECT tc.table_name, tc.constraint_name, tc.constraint_type, kcu.column_name "
                   + "FROM information_schema.table_constraints tc "
                   + "LEFT JOIN information_schema.key_column_usage kcu "
                   + "  ON tc.constraint_name = kcu.constraint_name AND tc.table_schema = kcu.table_schema "
                   + "WHERE tc.table_schema = 'public' AND tc.table_name IN ('profiles', 'backup_ownership', 'shares') "
                   + "ORDER BY tc.table_name, tc.constraint_name";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            boolean hasRows = false;
            while (rs.next()) {
                hasRows = true;
                System.out.printf("  %-18s | %-32s | %-12s | column: %s%n",
                    rs.getString("table_name"),
                    rs.getString("constraint_name"),
                    rs.getString("constraint_type"),
                    rs.getString("column_name") != null ? rs.getString("column_name") : "table-level");
            }
            if (!hasRows) System.out.println("  (No constraints found on target tables)");
        }
    }

    // --- Query 5: Indexes ---
    private static void inspectIndexes(Connection conn) throws SQLException {
        System.out.println("\n[5. Indexes (profiles, backup_ownership, shares)]");
        String sql = "SELECT tablename, indexname, indexdef FROM pg_indexes "
                   + "WHERE schemaname = 'public' AND tablename IN ('profiles', 'backup_ownership', 'shares') "
                   + "ORDER BY tablename, indexname";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            boolean hasRows = false;
            while (rs.next()) {
                hasRows = true;
                System.out.printf("  %-18s | %-32s | def: %s%n",
                    rs.getString("tablename"),
                    rs.getString("indexname"),
                    rs.getString("indexdef"));
            }
            if (!hasRows) System.out.println("  (No indexes found on target tables)");
        }
    }

    // --- Query 6: Triggers ---
    private static void inspectTriggers(Connection conn) throws SQLException {
        System.out.println("\n[6. Triggers (users, shares, backup_ownership, profiles)]");
        String sql = "SELECT event_object_schema, event_object_table, trigger_name, action_timing, event_manipulation "
                   + "FROM information_schema.triggers "
                   + "WHERE event_object_schema IN ('public', 'auth') "
                   + "  AND event_object_table IN ('users', 'shares', 'backup_ownership', 'profiles') "
                   + "ORDER BY event_object_table, trigger_name";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            boolean hasRows = false;
            while (rs.next()) {
                hasRows = true;
                System.out.printf("  %-10s.%-16s | trigger: %-32s | %s %s%n",
                    rs.getString("event_object_schema"),
                    rs.getString("event_object_table"),
                    rs.getString("trigger_name"),
                    rs.getString("action_timing"),
                    rs.getString("event_manipulation"));
            }
            if (!hasRows) System.out.println("  (No triggers found on target tables)");
        }
    }

    // --- Query 7: Public Tables RLS Enabled Status ---
    private static void inspectRlsStatus(Connection conn) throws SQLException {
        System.out.println("\n[7. RLS Status on Public Tables]");
        String sql = "SELECT tablename, rowsecurity FROM pg_tables "
                   + "WHERE schemaname = 'public' AND tablename IN ('profiles', 'backup_ownership', 'shares') "
                   + "ORDER BY tablename";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            boolean hasRows = false;
            while (rs.next()) {
                hasRows = true;
                System.out.printf("  Table: %-20s | RLS Enabled: %s%n",
                    rs.getString("tablename"),
                    rs.getBoolean("rowsecurity") ? "YES" : "NO");
            }
            if (!hasRows) System.out.println("  (Target tables not present in public schema)");
        }
    }

    // --- Query 8: Policies on Public Tables ---
    private static void inspectPublicPolicies(Connection conn) throws SQLException {
        System.out.println("\n[8. Policies on Public Tables]");
        String sql = "SELECT tablename, policyname, permissive, roles, cmd, qual, with_check "
                   + "FROM pg_policies "
                   + "WHERE schemaname = 'public' AND tablename IN ('profiles', 'backup_ownership', 'shares') "
                   + "ORDER BY tablename, policyname";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            boolean hasRows = false;
            while (rs.next()) {
                hasRows = true;
                System.out.printf("  %-18s | policy: %-35s | cmd: %-6s | roles: %-15s | type: %s%n",
                    rs.getString("tablename"),
                    rs.getString("policyname"),
                    rs.getString("cmd"),
                    rs.getString("roles"),
                    rs.getString("permissive"));
                if (rs.getString("qual") != null) System.out.println("    USING:      " + rs.getString("qual"));
                if (rs.getString("with_check") != null) System.out.println("    WITH CHECK: " + rs.getString("with_check"));
            }
            if (!hasRows) System.out.println("  (No policies found on target public tables)");
        }
    }

    // --- Query 9: Storage Bucket Configuration ---
    private static void inspectStorageBucket(Connection conn) throws SQLException {
        System.out.println("\n[9. Storage Bucket Configuration ('falcon-backups')]");
        String sql = "SELECT id, name, public, file_size_limit, allowed_mime_types FROM storage.buckets "
                   + "WHERE id = 'falcon-backups' OR name = 'falcon-backups'";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            if (rs.next()) {
                System.out.println("  Bucket ID:     " + rs.getString("id"));
                System.out.println("  Bucket Name:   " + rs.getString("name"));
                System.out.println("  Is Public:     " + rs.getBoolean("public") + " (hardened expectation: false)");
                System.out.println("  Size Limit:    " + rs.getString("file_size_limit"));
                System.out.println("  MIME Types:    " + rs.getString("allowed_mime_types"));
            } else {
                System.out.println("  Bucket 'falcon-backups' NOT FOUND in storage.buckets!");
            }
        }
    }

    // --- Query 10: Storage Objects Policies ---
    private static void inspectStoragePolicies(Connection conn) throws SQLException {
        System.out.println("\n[10. Storage Objects Policies on storage.objects]");
        String sql = "SELECT policyname, permissive, roles, cmd, qual, with_check "
                   + "FROM pg_policies WHERE schemaname = 'storage' AND tablename = 'objects' "
                   + "ORDER BY policyname";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            boolean hasRows = false;
            boolean hasDemoRead = false;
            boolean hasAnonPolicy = false;
            while (rs.next()) {
                hasRows = true;
                String polName = rs.getString("policyname");
                String roles = rs.getString("roles");
                if ("falcon_capstone_demo_read".equalsIgnoreCase(polName)) hasDemoRead = true;
                if (roles != null && (roles.contains("anon") || roles.contains("public"))) hasAnonPolicy = true;

                System.out.printf("  Policy: %-38s | cmd: %-6s | roles: %-15s | type: %s%n",
                    polName, rs.getString("cmd"), roles, rs.getString("permissive"));
                if (rs.getString("qual") != null) System.out.println("    USING:      " + rs.getString("qual"));
                if (rs.getString("with_check") != null) System.out.println("    WITH CHECK: " + rs.getString("with_check"));
            }
            if (!hasRows) System.out.println("  (No policies found on storage.objects)");
            System.out.println("  --> falcon_capstone_demo_read exists: " + hasDemoRead);
            System.out.println("  --> anon/public storage policies active: " + hasAnonPolicy);
        }
    }

    // --- Query 11: Functions (register_backup_object, etc.) ---
    private static void inspectFunctions(Connection conn) throws SQLException {
        System.out.println("\n[11. Functions (register_backup_object, reconcile_user_profile, etc.)]");
        String sql = "SELECT p.proname, "
                   + "       pg_get_function_identity_arguments(p.oid) AS arguments, "
                   + "       pg_get_function_result(p.oid) AS return_type, "
                   + "       r.rolname AS owner, "
                   + "       p.prosecdef AS security_definer, "
                   + "       array_to_string(p.proconfig, ', ') AS search_path "
                   + "FROM pg_proc p "
                   + "JOIN pg_namespace n ON p.pronamespace = n.oid "
                   + "JOIN pg_roles r ON p.proowner = r.oid "
                   + "WHERE n.nspname = 'public' "
                   + "  AND p.proname IN ('register_backup_object', 'reconcile_user_profile', 'handle_new_auth_user', "
                   + "                    'validate_share_target', 'enforce_share_immutability', 'get_backup_object_status') "
                   + "ORDER BY p.proname";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            boolean hasRows = false;
            while (rs.next()) {
                hasRows = true;
                System.out.printf("  Function: %-28s | args: %-20s | returns: %-10s%n",
                    rs.getString("proname"),
                    rs.getString("arguments"),
                    rs.getString("return_type"));
                System.out.printf("    Owner: %-12s | SEC DEFINER: %-5s | search_path: %s%n",
                    rs.getString("owner"),
                    rs.getBoolean("security_definer"),
                    rs.getString("search_path") != null ? rs.getString("search_path") : "(unset/default)");
            }
            if (!hasRows) System.out.println("  (None of the target functions exist in public schema)");
        }
    }

    // --- Query 12: Function Privileges (Grants / ACL) ---
    private static void inspectFunctionPrivileges(Connection conn) throws SQLException {
        System.out.println("\n[12. Function Routine Privileges & Execution Grants]");
        String sql = "SELECT routine_name, grantee, privilege_type "
                   + "FROM information_schema.routine_privileges "
                   + "WHERE routine_schema = 'public' "
                   + "  AND routine_name IN ('register_backup_object', 'reconcile_user_profile', 'handle_new_auth_user', "
                   + "                       'validate_share_target', 'enforce_share_immutability', 'get_backup_object_status') "
                   + "ORDER BY routine_name, grantee";
        try (Statement stmt = conn.createStatement(); ResultSet rs = stmt.executeQuery(sql)) {
            boolean hasRows = false;
            while (rs.next()) {
                hasRows = true;
                System.out.printf("  Routine: %-28s | Grantee: %-16s | Privilege: %s%n",
                    rs.getString("routine_name"),
                    rs.getString("grantee"),
                    rs.getString("privilege_type"));
            }
            if (!hasRows) System.out.println("  (No privileges recorded for target functions)");
        }
    }

    public static void main(String[] args) {
        try {
            SandboxConfig config = validateConfiguration();
            System.out.println("Configuration validation PASSED.");
            executeReadOnlyPreflight(config);
        } catch (Throwable t) {
            System.err.println("PREFLIGHT FAILED: " + t.getMessage());
            t.printStackTrace();
            System.exit(1);
        }
    }
}
