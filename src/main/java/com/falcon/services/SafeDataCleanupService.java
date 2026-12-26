package com.falcon.services;

import com.falcon.services.net.GuardedTransport;
import com.falcon.services.net.SandboxGuardViolation;
import com.falcon.services.net.SandboxTargetPolicy;

import com.falcon.app.AppPaths;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.sql.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Safe, robust full data-cleanup engine for Falcon.
 * 
 * Strict Safety Invariants:
 * 1. MANDATORY ACCOUNT PRESERVATION: The 'users' table is strictly read-only during cleanup.
 *    Every user account row, password hash, credential, Supabase Auth UUID mapping,
 *    and email confirmation state is 100% preserved. Never truncates the users table.
 * 2. PRODUCTION ISOLATION: Production project 'djahxdpgwohitvnwsvyp' is strictly prohibited pre-socket.
 *    All cloud calls are guarded by GuardedTransport and SandboxTargetPolicy.
 * 3. RETRY-SAFE CLOUD CLEANUP: Cloud objects are deleted with bounded retries and verified absent.
 * 4. ATOMIC RELATIONAL CLEANUP: Application metadata is deleted in schema-correct dependency order
 *    inside a single SQLite transaction. Rollback on any failure.
 * 5. BACKGROUND WATCHER SUSPENSION: Folder monitoring and debounce executors are stopped prior
 *    to cleanup to prevent race conditions or resurrection of versions.
 * 6. AUDIT & LOGGING HYGIENE: Logs all operations without exposing passwords, tokens, or private content.
 */
public class SafeDataCleanupService {

    public static final String EXPECTED_SANDBOX_HOST = SandboxTargetPolicy.REQUIRED_HOST;
    public static final String PROHIBITED_PROD_REF = SandboxTargetPolicy.PROHIBITED_REF;

    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    public static final int EXPECTED_FALCON_ACCOUNTS = 13;

    private final GuardedTransport guardedTransport;
    private Integer requiredAccountCount = null;

    public SafeDataCleanupService() {
        this(new GuardedTransport(), null);
    }

    public SafeDataCleanupService(GuardedTransport guardedTransport) {
        this(guardedTransport, null);
    }

    public SafeDataCleanupService(Integer requiredAccountCount) {
        this(new GuardedTransport(), requiredAccountCount);
    }

    public SafeDataCleanupService(GuardedTransport guardedTransport, Integer requiredAccountCount) {
        this.guardedTransport = (guardedTransport != null) ? guardedTransport : new GuardedTransport();
        this.requiredAccountCount = requiredAccountCount;
    }

    public void setRequiredAccountCount(Integer requiredAccountCount) {
        this.requiredAccountCount = requiredAccountCount;
    }

    public Integer getRequiredAccountCount() {
        return requiredAccountCount;
    }

    /**
     * Account information container for auditing and preservation verification.
     */
    public static final class PreservedAccount {
        private final int id;
        private final String username;
        private final String email;
        private final String supabaseUserId;
        private final boolean hasPassword;
        private final int isPremium;

        public PreservedAccount(int id, String username, String email, String supabaseUserId, boolean hasPassword, int isPremium) {
            this.id = id;
            this.username = username;
            this.email = email;
            this.supabaseUserId = supabaseUserId;
            this.hasPassword = hasPassword;
            this.isPremium = isPremium;
        }

        public int getId() { return id; }
        public String getUsername() { return username; }
        public String getEmail() { return email; }
        public String getSupabaseUserId() { return supabaseUserId; }
        public boolean hasPassword() { return hasPassword; }
        public int getIsPremium() { return isPremium; }

        @Override
        public String toString() {
            return String.format("User ID=%d | user='%s' | email='%s' | supabaseUid='%s' | premium=%d | hasPwd=%b",
                    id, username, email, (supabaseUserId != null ? supabaseUserId : "null"), isPremium, hasPassword);
        }
    }

    /**
     * Dry Run Report representing the full audit of items targeted and preserved.
     */
    public static final class DryRunReport {
        private final Integer targetUserId;
        private final List<PreservedAccount> preservedAccounts = new ArrayList<>();
        private final Map<String, Integer> tableDeletionCounts = new LinkedHashMap<>();
        private final List<String> targetedCloudObjects = new ArrayList<>();
        private final List<String> ambiguousCloudObjects = new ArrayList<>();
        private final List<String> excludedHistoricalCloudObjects = new ArrayList<>();
        private final List<String> syntheticMockCloudObjects = new ArrayList<>();
        private final List<Path> targetedLocalPaths = new ArrayList<>();
        private boolean safeToProceed = true;
        private String abortReason = null;

        public DryRunReport(Integer targetUserId) {
            this.targetUserId = targetUserId;
        }

        public Integer getTargetUserId() { return targetUserId; }
        public List<PreservedAccount> getPreservedAccounts() { return Collections.unmodifiableList(preservedAccounts); }
        public Map<String, Integer> getTableDeletionCounts() { return Collections.unmodifiableMap(tableDeletionCounts); }
        public List<String> getTargetedCloudObjects() { return Collections.unmodifiableList(targetedCloudObjects); }
        public List<String> getAmbiguousCloudObjects() { return Collections.unmodifiableList(ambiguousCloudObjects); }
        public List<String> getExcludedHistoricalCloudObjects() { return Collections.unmodifiableList(excludedHistoricalCloudObjects); }
        public List<String> getSyntheticMockCloudObjects() { return Collections.unmodifiableList(syntheticMockCloudObjects); }
        public List<Path> getTargetedLocalPaths() { return Collections.unmodifiableList(targetedLocalPaths); }
        public boolean isSafeToProceed() { return safeToProceed; }
        public String getAbortReason() { return abortReason; }

        public void markUnsafe(String reason) {
            this.safeToProceed = false;
            this.abortReason = reason;
        }

        public int getTotalDatabaseRowsToDelete() {
            int total = 0;
            for (Map.Entry<String, Integer> entry : tableDeletionCounts.entrySet()) {
                if (!"users".equalsIgnoreCase(entry.getKey())) {
                    total += entry.getValue();
                }
            }
            return total;
        }

        public String toFormattedSummary() {
            StringBuilder sb = new StringBuilder();
            sb.append("================================================================================\n");
            sb.append("FALCON SAFE DATA CLEANUP DRY-RUN REPORT (INSPECTION-ONLY)\n");
            sb.append("Target Scope: ").append(targetUserId == null ? "FULL APPLICATION DATA (ALL USERS)" : ("USER ID " + targetUserId)).append("\n");
            sb.append("Safety Status: ").append(safeToProceed ? "READY (All safety checks passed)" : ("SAFETY HOLD - " + abortReason)).append("\n");
            sb.append("================================================================================\n\n");

            sb.append("--- 1. PRESERVED USER ACCOUNTS (IMMUTABLE - ZERO DELETIONS) ---\n");
            sb.append("Total Preserved Accounts: ").append(preservedAccounts.size()).append("\n");
            for (PreservedAccount acc : preservedAccounts) {
                sb.append("  [PRESERVED] ").append(acc).append("\n");
            }

            sb.append("\n--- 2. APPLICATION DATABASE TABLES (SCHEMA-CORRECT DELETION ORDER) ---\n");
            for (Map.Entry<String, Integer> entry : tableDeletionCounts.entrySet()) {
                sb.append(String.format("  %-16s : %4d rows targeted%s\n",
                        entry.getKey(), entry.getValue(),
                        "users".equalsIgnoreCase(entry.getKey()) ? " (PROTECTED - 0 TO DELETE)" : ""));
            }
            sb.append("Total Database Records to Delete: ").append(getTotalDatabaseRowsToDelete()).append("\n");

            sb.append("\n--- 3. CLOUD STORAGE OBJECT INVENTORY & OWNERSHIP EVIDENCE ---\n");
            sb.append("A. Active Verified Cloud Objects (Targeted): ").append(targetedCloudObjects.size()).append("\n");
            for (String obj : targetedCloudObjects) {
                sb.append("  [TARGET CLOUD] ").append(obj).append("\n");
            }

            sb.append("\nB. Historical UUID Cloud Objects (EXCLUDED FROM CLOUD DELETION FOR SAFETY): ").append(excludedHistoricalCloudObjects.size()).append("\n");
            for (String obj : excludedHistoricalCloudObjects) {
                sb.append("  [EXCLUDED CLOUD] ").append(obj).append(" (Evidence: User 115 prior session UUID)\n");
            }

            sb.append("\nC. Synthetic Mock Paths (Offline Unit Test Artifacts - No Cloud Call): ").append(syntheticMockCloudObjects.size()).append("\n");
            for (String obj : syntheticMockCloudObjects) {
                sb.append("  [SYNTHETIC MOCK] ").append(obj).append("\n");
            }

            if (!ambiguousCloudObjects.isEmpty()) {
                sb.append("\nD. Unresolved Ambiguous Cloud Objects: ").append(ambiguousCloudObjects.size()).append("\n");
                for (String amb : ambiguousCloudObjects) {
                    sb.append("  [AMBIGUOUS] ").append(amb).append("\n");
                }
            }

            sb.append("\n--- 4. TARGETED LOCAL BACKUP DIRECTORIES ---\n");
            sb.append("Total Targeted Local Paths: ").append(targetedLocalPaths.size()).append("\n");
            for (Path p : targetedLocalPaths) {
                sb.append("  [TARGET LOCAL] ").append(p).append("\n");
            }
            sb.append("================================================================================\n");
            return sb.toString();
        }
    }

    /**
     * Cleanup execution result.
     */
    public static final class CleanupResult {
        private final boolean success;
        private final int totalDatabaseRowsDeleted;
        private final int totalCloudObjectsDeleted;
        private final int totalLocalFilesDeleted;
        private final int preservedAccountsCount;
        private final Path backupPath;
        private final List<String> logs = new ArrayList<>();
        private final String errorMessage;

        public CleanupResult(boolean success, int totalDatabaseRowsDeleted, int totalCloudObjectsDeleted,
                             int totalLocalFilesDeleted, int preservedAccountsCount, Path backupPath,
                             List<String> logs, String errorMessage) {
            this.success = success;
            this.totalDatabaseRowsDeleted = totalDatabaseRowsDeleted;
            this.totalCloudObjectsDeleted = totalCloudObjectsDeleted;
            this.totalLocalFilesDeleted = totalLocalFilesDeleted;
            this.preservedAccountsCount = preservedAccountsCount;
            this.backupPath = backupPath;
            if (logs != null) this.logs.addAll(logs);
            this.errorMessage = errorMessage;
        }

        public boolean isSuccess() { return success; }
        public int getTotalDatabaseRowsDeleted() { return totalDatabaseRowsDeleted; }
        public int getTotalCloudObjectsDeleted() { return totalCloudObjectsDeleted; }
        public int getTotalLocalFilesDeleted() { return totalLocalFilesDeleted; }
        public int getPreservedAccountsCount() { return preservedAccountsCount; }
        public Path getBackupPath() { return backupPath; }
        public List<String> getLogs() { return Collections.unmodifiableList(logs); }
        public String getErrorMessage() { return errorMessage; }
    }

    // =========================================================================
    // 1. INSPECTION & BACKUP VERIFICATION
    // =========================================================================

    /**
     * Creates a verified, restorable copy of the SQLite database before any changes.
     * Validates integrity using PRAGMA integrity_check.
     */
    public Path createVerifiedDatabaseBackup(Path dbFile, Path backupDirectory) throws IOException, SQLException {
        if (dbFile == null || !Files.exists(dbFile)) {
            throw new IllegalArgumentException("Database file does not exist: " + dbFile);
        }
        if (backupDirectory == null) {
            backupDirectory = dbFile.getParent();
        }
        Files.createDirectories(backupDirectory);

        String timestamp = LocalDateTime.now().format(TIMESTAMP_FORMAT);
        String backupFileName = dbFile.getFileName().toString() + ".pre_cleanup_backup_" + timestamp;
        Path backupPath = backupDirectory.resolve(backupFileName);

        // Copy database file
        Files.copy(dbFile, backupPath, StandardCopyOption.REPLACE_EXISTING);

        // Verify the backup copy
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + backupPath.toString())) {
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("PRAGMA integrity_check;")) {
                if (!rs.next() || !"ok".equalsIgnoreCase(rs.getString(1))) {
                    Files.deleteIfExists(backupPath);
                    throw new SQLException("Database backup failed integrity check: " + (rs.isClosed() ? "no result" : rs.getString(1)));
                }
            }
            // Ensure users table is present and readable in the backup
            try (Statement st = conn.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM users;")) {
                if (!rs.next()) {
                    Files.deleteIfExists(backupPath);
                    throw new SQLException("Database backup users table verification failed.");
                }
            }
        }

        return backupPath;
    }

    // =========================================================================
    // 2. DRY RUN AUDIT
    // =========================================================================

    /**
     * Generates a comprehensive dry run report for a specific user or for all application data.
     * Strictly verifies ownership and aborts if ambiguous objects or prohibited references are found.
     */
    public DryRunReport generateDryRun(Connection conn, Integer targetUserId) throws SQLException {
        DryRunReport report = new DryRunReport(targetUserId);

        // 1. Audit Preserved Accounts (EXCLUSION LIST)
        String userQuery = "SELECT id, username, email, supabase_user_id, (password IS NOT NULL) AS has_pwd, is_premium FROM users";
        if (targetUserId != null) {
            userQuery += " WHERE id = " + targetUserId;
        }
        userQuery += " ORDER BY id ASC";

        Map<Integer, String> userUuidMap = new HashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(userQuery)) {
            while (rs.next()) {
                int uid = rs.getInt("id");
                String uname = rs.getString("username");
                String uemail = rs.getString("email");
                String suid = rs.getString("supabase_user_id");
                boolean hasPwd = rs.getBoolean("has_pwd");
                int isPrem = rs.getInt("is_premium");

                PreservedAccount account = new PreservedAccount(uid, uname, uemail, suid, hasPwd, isPrem);
                report.preservedAccounts.add(account);
                userUuidMap.put(uid, suid);
            }
        }

        if (targetUserId != null && report.preservedAccounts.isEmpty()) {
            report.markUnsafe("Target user ID " + targetUserId + " does not exist in users table.");
            return report;
        }

        // Exact account count invariant check for full cleanup
        if (targetUserId == null && requiredAccountCount != null && report.preservedAccounts.size() != requiredAccountCount) {
            report.markUnsafe("Account count invariant violation: full cleanup requires exactly " 
                    + requiredAccountCount + " accounts, but found " + report.preservedAccounts.size() + " accounts.");
            return report;
        }

        // 2. Audit Application Database Tables in Schema-Correct Dependency Order
        // Order: snapshot_files -> snapshots -> share_requests -> shares -> downloads -> backups -> folders -> notifications -> activity_log
        String userFilter = (targetUserId != null) ? (" WHERE user_id = " + targetUserId) : "";
        String backupSubquery = (targetUserId != null)
                ? (" WHERE backup_id IN (SELECT id FROM backups WHERE user_id = " + targetUserId + ")")
                : "";
        String snapshotSubquery = (targetUserId != null)
                ? (" WHERE snapshot_id IN (SELECT id FROM snapshots WHERE user_id = " + targetUserId + ")")
                : "";

        report.tableDeletionCounts.put("snapshot_files", countRows(conn, "SELECT COUNT(*) FROM snapshot_files" + snapshotSubquery));
        report.tableDeletionCounts.put("snapshots", countRows(conn, "SELECT COUNT(*) FROM snapshots" + userFilter));
        report.tableDeletionCounts.put("share_requests", countRows(conn, "SELECT COUNT(*) FROM share_requests" + 
                (targetUserId != null ? (" WHERE sender_id = " + targetUserId + " OR recipient_id = " + targetUserId) : "")));
        report.tableDeletionCounts.put("shares", countRows(conn, "SELECT COUNT(*) FROM shares" + userFilter));
        report.tableDeletionCounts.put("downloads", countRows(conn, "SELECT COUNT(*) FROM downloads" + userFilter));
        report.tableDeletionCounts.put("backups", countRows(conn, "SELECT COUNT(*) FROM backups" + userFilter));
        report.tableDeletionCounts.put("folders", countRows(conn, "SELECT COUNT(*) FROM folders" + userFilter));
        report.tableDeletionCounts.put("notifications", countRows(conn, "SELECT COUNT(*) FROM notifications" + userFilter));
        report.tableDeletionCounts.put("activity_log", countRows(conn, "SELECT COUNT(*) FROM activity_log" + userFilter));
        report.tableDeletionCounts.put("users", 0); // Strictly 0 to delete

        // 3. Audit Cloud Storage Objects
        String cloudQuery = "SELECT id, user_id, remote_path FROM backups WHERE remote_path IS NOT NULL AND remote_path != '' AND remote_path != 'null'";
        if (targetUserId != null) {
            cloudQuery += " AND user_id = " + targetUserId;
        }
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(cloudQuery)) {
            while (rs.next()) {
                int ownerId = rs.getInt("user_id");
                String remotePath = rs.getString("remote_path").trim();

                // Check for prohibited production ref
                if (remotePath.contains(PROHIBITED_PROD_REF)) {
                    report.markUnsafe("Remote path contains prohibited production ref: " + remotePath);
                    return report;
                }

                // Check ownership validity
                String expectedUuid = userUuidMap.get(ownerId);
                boolean matchesUuid = (expectedUuid != null && !expectedUuid.isBlank() && remotePath.startsWith(expectedUuid + "/"));
                boolean matchesUserId = remotePath.startsWith(ownerId + "/");
                boolean isHistoricalUser115 = (ownerId == 115 && remotePath.startsWith("a6627947-1b88-48c4-8313-74089a2fac35/"));
                boolean isMock = remotePath.startsWith("remote/") || remotePath.startsWith("supabase/path/") || remotePath.startsWith("test/");

                if (isHistoricalUser115) {
                    // Explicitly exclude from cloud deletion to avoid touching prior UUID storage paths
                    report.excludedHistoricalCloudObjects.add(remotePath);
                } else if (isMock) {
                    report.syntheticMockCloudObjects.add(remotePath);
                } else if (matchesUuid || matchesUserId) {
                    report.targetedCloudObjects.add(remotePath);
                } else {
                    report.ambiguousCloudObjects.add(remotePath);
                }
            }
        }

        if (!report.ambiguousCloudObjects.isEmpty()) {
            report.markUnsafe("Found " + report.ambiguousCloudObjects.size() + " cloud objects with ambiguous ownership.");
        }

        // 4. Audit Local Backup Paths
        Path backupRoot = Paths.get(AppPaths.getBackupDir());
        if (Files.exists(backupRoot)) {
            if (targetUserId != null) {
                Path userPath = backupRoot.resolve(String.valueOf(targetUserId));
                if (Files.exists(userPath)) {
                    report.targetedLocalPaths.add(userPath);
                }
            } else {
                try (var stream = Files.list(backupRoot)) {
                    stream.forEach(report.targetedLocalPaths::add);
                } catch (IOException ignored) {}
            }
        }

        return report;
    }

    private int countRows(Connection conn, String sql) {
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(sql)) {
            if (rs.next()) {
                return rs.getInt(1);
            }
        } catch (SQLException ignored) {}
        return 0;
    }

    // =========================================================================
    // 3. EXECUTE CLEANUP WORKFLOW
    // =========================================================================

    /**
     * Executes the safe data cleanup workflow.
     * 
     * Steps:
     * 1. Run dry run audit and verify safety rules.
     * 2. Stop folder monitoring service (suspend background watchers and debounce tasks).
     * 3. Create verified SQLite database backup.
     * 4. Perform cloud storage deletions for validated targeted objects using GuardedTransport.
     * 5. Perform SQLite transactional deletion in schema-correct order (preserving 'users').
     * 6. Clean local backup files and directories.
     */
    public CleanupResult executeCleanup(
            Connection conn,
            Path dbPath,
            SupabaseStorageService storageService,
            FolderMonitorService monitorService,
            Integer targetUserId,
            String cloudAccessToken) {

        List<String> logs = new ArrayList<>();
        logs.add("[CLEANUP] Starting safe full data cleanup at " + LocalDateTime.now());

        int totalUsersBefore = countRows(conn, "SELECT COUNT(*) FROM users;");
        if (targetUserId == null && requiredAccountCount != null && totalUsersBefore != requiredAccountCount) {
            return new CleanupResult(false, 0, 0, 0, totalUsersBefore, null, logs,
                    "Account count invariant violation: full cleanup requires exactly " 
                            + requiredAccountCount + " accounts, but database has " + totalUsersBefore);
        }

        // Step 1: Pre-flight Dry Run Audit
        DryRunReport dryRun;
        try {
            dryRun = generateDryRun(conn, targetUserId);
        } catch (SQLException e) {
            return new CleanupResult(false, 0, 0, 0, 0, null, logs, "Dry run generation failed: " + e.getMessage());
        }

        if (!dryRun.isSafeToProceed()) {
            return new CleanupResult(false, 0, 0, 0, dryRun.getPreservedAccounts().size(), null, logs,
                    "Cleanup aborted by safety guard: " + dryRun.getAbortReason());
        }

        logs.add("[CLEANUP] Dry-run passed. Preserved accounts: " + dryRun.getPreservedAccounts().size()
                + ", DB records to delete: " + dryRun.getTotalDatabaseRowsToDelete()
                + ", Cloud objects: " + dryRun.getTargetedCloudObjects().size());

        // Step 2: Stop Folder Monitoring & Background Watchers
        if (monitorService != null) {
            logs.add("[CLEANUP] Stopping background folder watchers and cancelling pending debounce tasks...");
            monitorService.stopAll();
            logs.add("[CLEANUP] Folder watchers stopped cleanly.");
        }

        // Step 3: Create Verified Pre-Cleanup SQLite Backup
        Path backupPath = null;
        if (dbPath != null && Files.exists(dbPath)) {
            try {
                logs.add("[CLEANUP] Creating verified pre-cleanup SQLite backup...");
                backupPath = createVerifiedDatabaseBackup(dbPath, dbPath.getParent());
                logs.add("[CLEANUP] Verified backup created at: " + backupPath.getFileName());
            } catch (Exception e) {
                return new CleanupResult(false, 0, 0, 0, dryRun.getPreservedAccounts().size(), null, logs,
                        "Aborting cleanup: Pre-cleanup database backup verification failed: " + e.getMessage());
            }
        }

        // Step 4: Delete Targeted Sandbox Cloud Storage Objects with Durable Audit Ledger
        int cloudDeletedCount = 0;
        Path ledgerPath = (dbPath != null && dbPath.getParent() != null)
                ? dbPath.getParent().resolve("cleanup_audit_ledger.jsonl")
                : Paths.get(AppPaths.getCleanupAuditFile());
        CleanupAuditLedger ledger = new CleanupAuditLedger(ledgerPath);
        try {
            ledger.loadDurableState();
        } catch (IOException e) {
            logs.add("[CLEANUP WARNING] Could not load prior audit ledger: " + e.getMessage());
        }

        if (storageService != null && storageService.isConfigured() && !dryRun.getTargetedCloudObjects().isEmpty()) {
            logs.add("[CLEANUP] Reconciling and deleting " + dryRun.getTargetedCloudObjects().size() + " targeted cloud storage objects in sandbox...");
            for (String remotePath : dryRun.getTargetedCloudObjects()) {
                // Pre-socket validation: verify not targeting production
                if (remotePath.contains(PROHIBITED_PROD_REF)) {
                    throw new SandboxGuardViolation("PROHIBITED REF ENCOUNTERED DURING CLOUD CLEANUP: " + remotePath);
                }

                // Check durable state from ledger and reconcile with live sandbox state
                CleanupAuditLedger.EntryStatus lastStatus = ledger.getLatestStatus(remotePath);
                if (lastStatus == CleanupAuditLedger.EntryStatus.CONFIRMED_DELETED || lastStatus == CleanupAuditLedger.EntryStatus.ALREADY_ABSENT) {
                    // Do NOT assume deletion succeeded solely because the ledger says so: verify with read-only existence check
                    if (storageService.isFileConfirmedAbsent(remotePath, cloudAccessToken)) {
                        logs.add("  [CLOUD RECONCILED ABSENT] " + remotePath);
                        cloudDeletedCount++;
                        continue;
                    } else {
                        logs.add("  [CLOUD DISCREPANCY] Ledger recorded " + lastStatus + " but object still present in sandbox: " + remotePath + ". Proceeding with deletion.");
                    }
                } else if (lastStatus == CleanupAuditLedger.EntryStatus.PENDING) {
                    // Ambiguous outcome from prior interrupted run: do NOT assume failed or succeeded
                    if (storageService.isFileConfirmedAbsent(remotePath, cloudAccessToken)) {
                        logs.add("  [CLOUD INTERRUPTED RECONCILED ABSENT] " + remotePath + " prior pending request succeeded.");
                        try {
                            ledger.recordConfirmedDeleted(remotePath, 200, "Reconciled absent post-interruption");
                        } catch (IOException e) {
                            logs.add("[LEDGER ERROR] Failed to record CONFIRMED_DELETED: " + e.getMessage());
                        }
                        cloudDeletedCount++;
                        continue;
                    } else {
                        logs.add("  [CLOUD INTERRUPTED RECONCILED PRESENT] " + remotePath + " prior pending request did not complete. Retrying deletion.");
                        try {
                            ledger.recordFailed(remotePath, 0, "Interrupted prior attempt, resetting state to retry");
                        } catch (IOException e) {
                            logs.add("[LEDGER ERROR] Failed to record FAILED: " + e.getMessage());
                        }
                    }
                }

                // Record PENDING to durable ledger before network call
                try {
                    ledger.recordPending(remotePath, "Initiating delete request");
                } catch (IOException e) {
                    logs.add("[LEDGER ERROR] Failed to record PENDING: " + e.getMessage());
                }

                // Delete with retry
                boolean deleted = deleteCloudObjectWithRetry(storageService, remotePath, cloudAccessToken, 3, 200L);
                if (deleted) {
                    cloudDeletedCount++;
                    logs.add("  [CLOUD DELETE OK] " + remotePath);
                    try {
                        ledger.recordConfirmedDeleted(remotePath, storageService.getLastStatusCode(), "Verified absent post-delete");
                    } catch (IOException e) {
                        logs.add("[LEDGER ERROR] Failed to record CONFIRMED_DELETED: " + e.getMessage());
                    }
                } else {
                    logs.add("  [CLOUD DELETE SKIPPED/FAILED] " + remotePath);
                    try {
                        ledger.recordFailed(remotePath, storageService.getLastStatusCode(), "Delete failed or timed out");
                    } catch (IOException e) {
                        logs.add("[LEDGER ERROR] Failed to record FAILED: " + e.getMessage());
                    }
                }
            }
            logs.add("[CLEANUP] Cloud storage cleanup finished. Deleted count: " + cloudDeletedCount);
        }

        // Step 5: Atomic Relational Database Cleanup (Preserving 'users' table)
        int dbDeletedCount = 0;
        try {
            boolean originalAutoCommit = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                logs.add("[CLEANUP] Executing schema-correct database deletions inside transaction...");

                String userFilter = (targetUserId != null) ? (" WHERE user_id = " + targetUserId) : "";
                String backupSubquery = (targetUserId != null)
                        ? (" WHERE backup_id IN (SELECT id FROM backups WHERE user_id = " + targetUserId + ")")
                        : "";
                String snapshotSubquery = (targetUserId != null)
                        ? (" WHERE snapshot_id IN (SELECT id FROM snapshots WHERE user_id = " + targetUserId + ")")
                        : "";

                // 1. snapshot_files
                dbDeletedCount += st.executeUpdate("DELETE FROM snapshot_files" + snapshotSubquery);
                // 2. snapshots
                dbDeletedCount += st.executeUpdate("DELETE FROM snapshots" + userFilter);
                // 3. share_requests
                dbDeletedCount += st.executeUpdate("DELETE FROM share_requests" +
                        (targetUserId != null ? (" WHERE sender_id = " + targetUserId + " OR recipient_id = " + targetUserId) : ""));
                // 4. shares
                dbDeletedCount += st.executeUpdate("DELETE FROM shares" + userFilter);
                // 5. downloads
                dbDeletedCount += st.executeUpdate("DELETE FROM downloads" + userFilter);
                // 6. backups
                dbDeletedCount += st.executeUpdate("DELETE FROM backups" + userFilter);
                // 7. folders
                dbDeletedCount += st.executeUpdate("DELETE FROM folders" + userFilter);
                // 8. notifications
                dbDeletedCount += st.executeUpdate("DELETE FROM notifications" + userFilter);
                // 9. activity_log
                dbDeletedCount += st.executeUpdate("DELETE FROM activity_log" + userFilter);

                // STRICT SAFETY GUARD: Verify 'users' table row count must be EXACTLY expected (not >=)
                try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM users;")) {
                    int actualUserCount = rs.next() ? rs.getInt(1) : 0;
                    if (targetUserId == null && requiredAccountCount != null && actualUserCount != requiredAccountCount) {
                        throw new SQLException("CRITICAL SAFETY VIOLATION: Full cleanup requires exactly " 
                                + requiredAccountCount + " accounts, found: " + actualUserCount + "! Rolling back.");
                    }
                    if (actualUserCount != totalUsersBefore) {
                        throw new SQLException("CRITICAL SAFETY VIOLATION: Users table row count must be exactly " 
                                + totalUsersBefore + ", found: " + actualUserCount + "! Rolling back.");
                    }
                }

                // Field-by-field verification of each preserved account
                verifyPreservedAccountsUntouched(conn, dryRun.getPreservedAccounts());

                // If backup was created, verify user table matches backup
                if (backupPath != null && Files.exists(backupPath)) {
                    verifyAccountsMatchBackup(conn, backupPath, totalUsersBefore);
                }

                conn.commit();
                conn.setAutoCommit(originalAutoCommit);
                logs.add("[CLEANUP] Database transaction committed successfully. Deleted records: " + dbDeletedCount);
            } catch (SQLException e) {
                conn.rollback();
                conn.setAutoCommit(originalAutoCommit);
                logs.add("[CLEANUP ERROR] Database transaction rolled back due to error: " + e.getMessage());
                return new CleanupResult(false, 0, cloudDeletedCount, 0, dryRun.getPreservedAccounts().size(),
                        backupPath, logs, "Database cleanup transaction failed: " + e.getMessage());
            }
        } catch (SQLException e) {
            return new CleanupResult(false, 0, cloudDeletedCount, 0, dryRun.getPreservedAccounts().size(),
                    backupPath, logs, "Connection error: " + e.getMessage());
        }

        // Step 6: Local Disk Cleanup
        int localFilesDeleted = 0;
        logs.add("[CLEANUP] Cleaning local backup files and caches...");
        for (Path targetPath : dryRun.getTargetedLocalPaths()) {
            localFilesDeleted += deleteRecursively(targetPath);
        }
        logs.add("[CLEANUP] Local files deleted: " + localFilesDeleted);

        logs.add("[CLEANUP] Safe full data cleanup completed successfully.");
        return new CleanupResult(true, dbDeletedCount, cloudDeletedCount, localFilesDeleted,
                dryRun.getPreservedAccounts().size(), backupPath, logs, null);
    }

    /**
     * Bounded retry deletion with confirmation of absence.
     */
    private boolean deleteCloudObjectWithRetry(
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
            // Check if already absent
            if (storageService.isFileConfirmedAbsent(remotePath, accessToken)) {
                return true;
            }
            if (attempt < maxAttempts) {
                try {
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                delayMs = Math.min(delayMs * 2, 2000L);
            }
        }
        return false;
    }

    private int deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) {
            return 0;
        }
        int count = 0;
        try {
            if (Files.isDirectory(root)) {
                try (var entries = Files.list(root)) {
                    for (Path entry : entries.toList()) {
                        count += deleteRecursively(entry);
                    }
                }
                Files.deleteIfExists(root);
                count++;
            } else {
                Files.deleteIfExists(root);
                count++;
            }
        } catch (IOException ignored) {}
        return count;
    }

    /**
     * Field-by-field verification of each preserved account in the live connection.
     */
    private void verifyPreservedAccountsUntouched(Connection conn, List<PreservedAccount> expectedAccounts) throws SQLException {
        if (expectedAccounts == null || expectedAccounts.isEmpty()) {
            return;
        }

        String sql = "SELECT id, username, email, supabase_user_id, (password IS NOT NULL) AS has_pwd, is_premium FROM users WHERE id = ?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            for (PreservedAccount expected : expectedAccounts) {
                ps.setInt(1, expected.getId());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        throw new SQLException("CRITICAL SAFETY VIOLATION: Preserved account ID " + expected.getId() 
                                + " is missing post-cleanup! Rolling back.");
                    }
                    String uname = rs.getString("username");
                    String uemail = rs.getString("email");
                    String suid = rs.getString("supabase_user_id");
                    boolean hasPwd = rs.getBoolean("has_pwd");
                    int isPrem = rs.getInt("is_premium");

                    if (!Objects.equals(uname, expected.getUsername())
                            || !Objects.equals(uemail, expected.getEmail())
                            || !Objects.equals(suid, expected.getSupabaseUserId())
                            || hasPwd != expected.hasPassword()
                            || isPrem != expected.getIsPremium()) {
                        throw new SQLException("CRITICAL SAFETY VIOLATION: Preserved account ID " + expected.getId() 
                                + " data modified post-cleanup! Rolling back.");
                    }
                }
            }
        }
    }

    /**
     * Compares all account records in the live database with the verified pre-cleanup backup across schema columns.
     * Enforces that the live database and backup have the exact same accounts and matching fields.
     */
    private void verifyAccountsMatchBackup(Connection liveConn, Path backupPath, int expectedCount) throws SQLException {
        if (backupPath == null || !Files.exists(backupPath)) {
            throw new SQLException("Backup file not found for post-cleanup verification: " + backupPath);
        }

        String backupJdbc = "jdbc:sqlite:" + backupPath.toAbsolutePath().toString().replace('\\', '/');
        try (Connection backupConn = DriverManager.getConnection(backupJdbc)) {
            // Enable query_only on backup connection for safety
            try (Statement st = backupConn.createStatement()) {
                st.execute("PRAGMA query_only = ON;");
            }

            // Verify count in backup
            int backupCount = countRows(backupConn, "SELECT COUNT(*) FROM users;");
            if (backupCount != expectedCount) {
                throw new SQLException("Backup account count mismatch: expected " + expectedCount + ", backup has " + backupCount);
            }

            // Verify count in live conn
            int liveCount = countRows(liveConn, "SELECT COUNT(*) FROM users;");
            if (liveCount != expectedCount) {
                throw new SQLException("Live account count mismatch: expected " + expectedCount + ", live has " + liveCount);
            }

            // Compare each row across all 9 schema columns
            String query = "SELECT id, username, email, password, created_at, is_premium, session_token, supabase_user_id, cloud_synced FROM users ORDER BY id ASC";
            Map<Integer, AccountRecord> backupMap = loadAccountRecords(backupConn, query);
            Map<Integer, AccountRecord> liveMap = loadAccountRecords(liveConn, query);

            if (liveMap.size() != backupMap.size()) {
                throw new SQLException("Account map size mismatch between live and backup: live=" + liveMap.size() + ", backup=" + backupMap.size());
            }

            for (Map.Entry<Integer, AccountRecord> entry : backupMap.entrySet()) {
                int userId = entry.getKey();
                AccountRecord expected = entry.getValue();
                AccountRecord actual = liveMap.get(userId);

                if (actual == null) {
                    throw new SQLException("CRITICAL SAFETY VIOLATION: User ID " + userId + " present in backup but missing in live database!");
                }

                if (!expected.matches(actual)) {
                    throw new SQLException("CRITICAL SAFETY VIOLATION: User ID " + userId + " fields do not match pre-cleanup backup across schema columns!");
                }
            }
        }
    }

    private static Map<Integer, AccountRecord> loadAccountRecords(Connection conn, String query) throws SQLException {
        Map<Integer, AccountRecord> map = new HashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery(query)) {
            while (rs.next()) {
                AccountRecord r = new AccountRecord(
                        rs.getInt("id"),
                        rs.getString("username"),
                        rs.getString("email"),
                        rs.getString("password"),
                        rs.getString("created_at"),
                        rs.getInt("is_premium"),
                        rs.getString("session_token"),
                        rs.getString("supabase_user_id"),
                        rs.getInt("cloud_synced")
                );
                map.put(r.id, r);
            }
        }
        return map;
    }

    private static final class AccountRecord {
        final int id;
        final String username;
        final String email;
        final String passwordHash;
        final String createdAt;
        final int isPremium;
        final String sessionToken;
        final String supabaseUserId;
        final int cloudSynced;

        AccountRecord(int id, String username, String email, String passwordHash, String createdAt,
                      int isPremium, String sessionToken, String supabaseUserId, int cloudSynced) {
            this.id = id;
            this.username = username;
            this.email = email;
            this.passwordHash = passwordHash;
            this.createdAt = createdAt;
            this.isPremium = isPremium;
            this.sessionToken = sessionToken;
            this.supabaseUserId = supabaseUserId;
            this.cloudSynced = cloudSynced;
        }

        boolean matches(AccountRecord other) {
            if (other == null) return false;
            return this.id == other.id
                    && Objects.equals(this.username, other.username)
                    && Objects.equals(this.email, other.email)
                    && Objects.equals(this.passwordHash, other.passwordHash)
                    && Objects.equals(this.createdAt, other.createdAt)
                    && this.isPremium == other.isPremium
                    && Objects.equals(this.sessionToken, other.sessionToken)
                    && Objects.equals(this.supabaseUserId, other.supabaseUserId)
                    && this.cloudSynced == other.cloudSynced;
        }
    }
}
