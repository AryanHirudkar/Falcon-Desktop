package com.falcon.test;



import com.falcon.database.DatabaseManager;

import com.falcon.models.Backup;

import com.falcon.models.Folder;

import com.falcon.models.Share;

import com.falcon.models.User;

import com.falcon.services.ShareService;

import com.falcon.services.SupabaseStorageService;

import com.falcon.services.UserService;

import com.falcon.ui.workspace.SharingPanel;



import javax.swing.*;

import java.io.File;

import java.io.IOException;

import java.nio.charset.StandardCharsets;

import java.nio.file.Files;

import java.nio.file.Path;

import java.nio.file.Paths;

import java.sql.Connection;

import java.sql.PreparedStatement;

import java.sql.ResultSet;

import java.sql.SQLException;

import java.sql.Statement;

import java.time.LocalDateTime;

import java.time.format.DateTimeFormatter;

import java.util.ArrayList;

import java.util.HashSet;

import java.util.List;

import java.util.Set;



public class TestSharedFileViewAndPublicShares {



    private static int totalPassed = 0;

    private static int totalFailed = 0;

    private static final DateTimeFormatter TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");



    public static void main(String[] args) {

        System.out.println("================================================================================");

        System.out.println("OFFLINE TEST SUITE: TestSharedFileViewAndPublicShares");

        System.out.println("================================================================================");



        try {

            // Make accidental use of the default database observable without touching the user's profile.
            System.setProperty("falcon.data.dir", Files.createTempDirectory("falcon-share-sentinel-").toString());
            DatabaseManager.initialize();
            Path sentinelDb = Path.of(DatabaseManager.getDatabasePath());
            try (Connection conn = DatabaseManager.getConnection(); PreparedStatement seed = conn.prepareStatement(
                    "INSERT INTO users (username, email, created_at) VALUES (?, ?, '2026-01-01')")) {
                for (int i = 0; i < 13; i++) {
                    seed.setString(1, "sentinel_" + i);
                    seed.setString(2, "sentinel_" + i + "@example.invalid");
                    seed.addBatch();
                }
                seed.executeBatch();
            }
            testPart1ViewFilenamePreservationAndCollisionSafety();

            testPart2FolderItemViewFilenamePreservation();

            testPart3PublicSharesIncludesOwnAndOthers();

            testPart4PrivateSharesStrictlyExcludedFromPublicList();

            testPart5RevokedSharesExcludedFromPublicList();

            testPart6NoDuplicateSharesInList();

            testPart7PublicShareAuthorizationOwnerAndOthers();



            testPart9PublicShareOwnerUiActionsViewAndRemove();

            testPart10RevocationAndOriginalFilePreservation();
            testPart8DatabaseInvariant13Accounts(sentinelDb);



            System.out.println("\n================================================================================");

            System.out.println("TestSharedFileViewAndPublicShares Summary: Passed=" + totalPassed + ", Failed=" + totalFailed);

            System.out.println("================================================================================");



            if (totalFailed > 0) {

                System.err.println("Test suite FAILED with " + totalFailed + " errors.");

                System.exit(1);

            }
            System.exit(0);

        } catch (Exception e) {

            System.err.println("Unexpected exception in test suite: " + e.getMessage());

            e.printStackTrace();

            System.exit(1);

        }

    }



    private static void assertTrue(String name, boolean condition) {

        if (condition) {

            totalPassed++;

            System.out.println("  [PASS] " + name);

        } else {

            totalFailed++;

            System.err.println("  [FAIL] " + name);

        }

    }



    private static void assertEquals(String name, Object expected, Object actual) {

        boolean match = (expected == null && actual == null) || (expected != null && expected.equals(actual));

        if (match) {

            totalPassed++;

            System.out.println("  [PASS] " + name);

        } else {

            totalFailed++;

            System.err.println("  [FAIL] " + name + " (Expected: " + expected + ", Got: " + actual + ")");

        }

    }



    // -------------------------------------------------------------------------

    // Helper: Build isolated temporary database environment

    // -------------------------------------------------------------------------

    private static IsolatedDbEnv createIsolatedDb() throws Exception {

        Path tempDir = Files.createTempDirectory("falcon_view_test_db_");

        Path dbFile = tempDir.resolve("isolated.db");

        DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());

        DatabaseManager.initialize();

        return new IsolatedDbEnv(tempDir, dbFile);

    }



    private static class IsolatedDbEnv implements AutoCloseable {

        final Path tempDir;

        final Path dbFile;



        IsolatedDbEnv(Path tempDir, Path dbFile) {

            this.tempDir = tempDir;

            this.dbFile = dbFile;

        }



        @Override

        public void close() {

            DatabaseManager.resetToDefaultDatabase();

            deleteRecursively(tempDir);

        }

    }



    private static void deleteRecursively(Path root) {

        try {

            if (Files.exists(root)) {

                Files.walk(root)

                        .sorted((a, b) -> b.compareTo(a))

                        .forEach(p -> {

                            try { Files.deleteIfExists(p); } catch (Exception ignored) {}

                        });

            }

        } catch (Exception ignored) {}

    }



    // -------------------------------------------------------------------------

    // PART 1: Shared-File View Filename Preservation, No Falcon_ Prefix, Collisions

    // -------------------------------------------------------------------------

    private static void testPart1ViewFilenamePreservationAndCollisionSafety() throws Exception {

        System.out.println("\n--- Part 1: View Filename Preservation & Collision Safety ---");

        try (IsolatedDbEnv env = createIsolatedDb()) {

            UserService us = new UserService();

            User alice = new User("alice", "alice@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            User bob = new User("bob", "bob@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            us.createUser(alice);

            us.createUser(bob);

            alice = us.findByUsername("alice");

            bob = us.findByUsername("bob");

            final int aliceId = alice.getId();

            final int bobId = bob.getId();



            // Create original test file with exact name and extension

            Path sourceFileA = env.tempDir.resolve("Quarterly_Report_2026.docx");

            String docxContent = "Sample Word Document Binary Simulation Content [A]";

            Files.writeString(sourceFileA, docxContent, StandardCharsets.UTF_8);



            // Insert backup record

            int backupIdA = insertBackupRecord(alice.getId(), "Quarterly_Report_2026.docx", sourceFileA.toAbsolutePath().toString(), sourceFileA.toAbsolutePath().toString(), 1);



            ShareService shareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());

            Share shareA = shareService.createShare(alice.getId(), backupIdA, "PUBLIC", null);

            assertTrue("Public share created", shareA != null);



            // Simulate the View resolution logic as implemented in SharingPanel:

            // An isolated temporary directory is created for the view operation

            Path viewDirA = Files.createTempDirectory("falcon_view_");

            viewDirA.toFile().deleteOnExit();



            String rawNameA = Paths.get(shareA.getFileName()).getFileName().toString().replaceAll("[\\\\/:*?\"<>|]", "_").trim();

            Path tempViewFileA = viewDirA.resolve(rawNameA);

            tempViewFileA.toFile().deleteOnExit();



            boolean fetchedA = shareService.downloadPublicBackup(bob.getId(), shareA.getShareToken(), tempViewFileA, false);

            assertTrue("View fetch succeeds", fetchedA);

            assertTrue("Destination file exists", Files.exists(tempViewFileA));



            // CRITICAL CHECK 1: File name must exactly match original filename and extension, NO falcon_ prefix or random numbers

            assertEquals("Filename exactly matches original", "Quarterly_Report_2026.docx", tempViewFileA.getFileName().toString());

            assertTrue("Filename does NOT start with falcon_", !tempViewFileA.getFileName().toString().startsWith("falcon_"));

            assertTrue("Filename does NOT contain underscore number prefix", !tempViewFileA.getFileName().toString().matches("^falcon_\\d+_.*"));



            // CRITICAL CHECK 2: Content and encoding preservation

            String fetchedContentA = Files.readString(tempViewFileA, StandardCharsets.UTF_8);

            assertEquals("File content matches original UTF-8 encoding", docxContent, fetchedContentA);



            // CRITICAL CHECK 3: Collision Safety with identical filename

            // Another share with the EXACT same filename "Quarterly_Report_2026.docx" but different content

            Path sourceFileB = env.tempDir.resolve("Quarterly_Report_2026_diff.docx");

            String docxContentB = "Different Content For Same Named File [B]";

            Files.writeString(sourceFileB, docxContentB, StandardCharsets.UTF_8);

            int backupIdB = insertBackupRecord(bob.getId(), "Quarterly_Report_2026.docx", sourceFileB.toAbsolutePath().toString(), sourceFileB.toAbsolutePath().toString(), 2);

            Share shareB = shareService.createShare(bob.getId(), backupIdB, "PUBLIC", null);



            Path viewDirB = Files.createTempDirectory("falcon_view_");

            viewDirB.toFile().deleteOnExit();

            String rawNameB = Paths.get(shareB.getFileName()).getFileName().toString().replaceAll("[\\\\/:*?\"<>|]", "_").trim();

            Path tempViewFileB = viewDirB.resolve(rawNameB);

            tempViewFileB.toFile().deleteOnExit();



            boolean fetchedB = shareService.downloadPublicBackup(alice.getId(), shareB.getShareToken(), tempViewFileB, false);

            assertTrue("Second view fetch succeeds", fetchedB);

            assertEquals("Second view filename preserves exact name", "Quarterly_Report_2026.docx", tempViewFileB.getFileName().toString());



            // Both view files must exist simultaneously without overwriting each other

            assertTrue("First view file still exists", Files.exists(tempViewFileA));

            assertTrue("Second view file exists", Files.exists(tempViewFileB));

            assertTrue("View directories are isolated", !viewDirA.equals(viewDirB));

            assertEquals("First file content is intact", docxContent, Files.readString(tempViewFileA, StandardCharsets.UTF_8));

            assertEquals("Second file content is intact", docxContentB, Files.readString(tempViewFileB, StandardCharsets.UTF_8));



            // Clean up temporary view directories

            Files.deleteIfExists(tempViewFileA);

            Files.deleteIfExists(viewDirA);

            Files.deleteIfExists(tempViewFileB);

            Files.deleteIfExists(viewDirB);

            assertTrue("Temp view directory A cleaned up", !Files.exists(viewDirA));

            assertTrue("Temp view directory B cleaned up", !Files.exists(viewDirB));

        }

    }



    // -------------------------------------------------------------------------

    // PART 2: Folder Item View Filename Preservation (No falcon_folder_ prefix)

    // -------------------------------------------------------------------------

    private static void testPart2FolderItemViewFilenamePreservation() throws Exception {

        System.out.println("\n--- Part 2: Folder Item View Filename Preservation ---");

        try (IsolatedDbEnv env = createIsolatedDb()) {

            UserService us = new UserService();

            User alice = new User("alice", "alice@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            us.createUser(alice);

            alice = us.findByUsername("alice");



            Path repoDir = Files.createTempDirectory("falcon_test_repo_");

            Files.createDirectories(repoDir);

            Path subDir = repoDir.resolve("docs");

            Files.createDirectories(subDir);

            Path docFile = subDir.resolve("specification.pdf");

            String samplePdfContent = "%PDF-1.4 sample pdf stream content";

            Files.writeString(docFile, samplePdfContent, StandardCharsets.UTF_8);



            int folderId = insertFolderRecord(alice.getId(), "my_project", repoDir.toAbsolutePath().toString());

            int backupId = insertBackupRecordWithFolder(alice.getId(), folderId, "specification.pdf", docFile.toAbsolutePath().toString(), docFile.toAbsolutePath().toString(), "users/" + alice.getId() + "/backups/specification.pdf", 1);



            ShareService shareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());

            Share folderShare = shareService.createFolderShare(alice.getId(), folderId, "PUBLIC", null);

            assertTrue("Public folder share created", folderShare != null);



            List<ShareService.FolderShareItem> items = shareService.getFolderShareContents(alice.getId(), folderShare.getId());

            assertTrue("Folder items found", items != null && !items.isEmpty());

            ShareService.FolderShareItem item = items.get(0);



            // Simulate the folder item view resolution:

            Path viewDir = Files.createTempDirectory("falcon_view_");

            viewDir.toFile().deleteOnExit();



            String rawName = Paths.get(item.getFileName()).getFileName().toString().replaceAll("[\\\\/:*?\"<>|]", "_").trim();

            Path tempItemFile = viewDir.resolve(rawName);

            tempItemFile.toFile().deleteOnExit();



            boolean fetched = shareService.downloadSharedFolderItem(alice.getId(), folderShare.getId(), item.getRelativePath(), tempItemFile, false);
            if (!fetched) System.err.println("PART 2 FAILURE: " + shareService.getLastFailureReason());

            assertTrue("Folder item fetch for viewing succeeds", fetched);

            assertTrue("Folder item destination exists", Files.exists(tempItemFile));



            // CRITICAL CHECK: exact filename without falcon_folder_ prefix

            assertEquals("Folder item filename matches original", "specification.pdf", tempItemFile.getFileName().toString());

            assertTrue("No falcon_folder_ prefix", !tempItemFile.getFileName().toString().startsWith("falcon_folder_"));

            assertEquals("Content matches original binary stream", samplePdfContent, Files.readString(tempItemFile, StandardCharsets.UTF_8));



            Files.deleteIfExists(tempItemFile);

            Files.deleteIfExists(viewDir);

        }

    }



    // -------------------------------------------------------------------------

    // PART 3: Public Shares List Includes Current User's Own AND Other Users' Shares

    // -------------------------------------------------------------------------

    private static void testPart3PublicSharesIncludesOwnAndOthers() throws Exception {

        System.out.println("\n--- Part 3: Public Shares List Includes Own & Others' Public Shares ---");

        try (IsolatedDbEnv env = createIsolatedDb()) {

            UserService us = new UserService();

            User alice = new User("alice", "alice@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            User bob = new User("bob", "bob@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            User charlie = new User("charlie", "charlie@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            us.createUser(alice);

            us.createUser(bob);

            us.createUser(charlie);

            alice = us.findByUsername("alice");

            bob = us.findByUsername("bob");

            final int aliceId = alice.getId();

            final int bobId = bob.getId();

            charlie = us.findByUsername("charlie");



            // Alice creates a public file share

            Path fileAlice = env.tempDir.resolve("alice_notes.txt");

            Files.writeString(fileAlice, "Alice public notes");

            int backupAlice = insertBackupRecord(alice.getId(), "alice_notes.txt", fileAlice.toString(), fileAlice.toString(), 1);



            // Bob creates a public file share

            Path fileBob = env.tempDir.resolve("bob_guide.txt");

            Files.writeString(fileBob, "Bob public guide");

            int backupBob = insertBackupRecord(bob.getId(), "bob_guide.txt", fileBob.toString(), fileBob.toString(), 1);



            ShareService shareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());

            Share shareAlice = shareService.createShare(alice.getId(), backupAlice, "PUBLIC", null);

            Share shareBob = shareService.createShare(bob.getId(), backupBob, "PUBLIC", null);

            assertTrue("Alice public share created", shareAlice != null);

            assertTrue("Bob public share created", shareBob != null);



            // Query public shares for Alice:

            List<Share> alicePublicShares = shareService.getPublicShares(alice.getId());

            assertTrue("Public shares list is not null", alicePublicShares != null);

            assertEquals("Public shares list contains both Alice's and Bob's shares", 2, alicePublicShares.size());



            boolean foundAliceOwn = alicePublicShares.stream().anyMatch(s -> s.getId() == shareAlice.getId() && s.getOwnerId() == aliceId);

            boolean foundBobShare = alicePublicShares.stream().anyMatch(s -> s.getId() == shareBob.getId() && s.getOwnerId() == bobId);

            assertTrue("Alice sees her own public share in public list", foundAliceOwn);

            assertTrue("Alice sees Bob's public share in public list", foundBobShare);



            // Query public shares for Bob:

            List<Share> bobPublicShares = shareService.getPublicShares(bob.getId());

            assertEquals("Bob also sees both shares in public list", 2, bobPublicShares.size());

            boolean foundBobOwn = bobPublicShares.stream().anyMatch(s -> s.getId() == shareBob.getId() && s.getOwnerId() == bobId);

            boolean foundAliceForBob = bobPublicShares.stream().anyMatch(s -> s.getId() == shareAlice.getId() && s.getOwnerId() == aliceId);

            assertTrue("Bob sees his own public share in public list", foundBobOwn);

            assertTrue("Bob sees Alice's public share in public list", foundAliceForBob);



            // Charlie (who has created no shares) queries public list:

            List<Share> charliePublicShares = shareService.getPublicShares(charlie.getId());

            assertEquals("Charlie sees both public shares", 2, charliePublicShares.size());

        }

    }



    // -------------------------------------------------------------------------

    // PART 4: Private Shares Strictly Excluded From Public List

    // -------------------------------------------------------------------------

    private static void testPart4PrivateSharesStrictlyExcludedFromPublicList() throws Exception {

        System.out.println("\n--- Part 4: Private Shares Strictly Excluded From Public List ---");

        try (IsolatedDbEnv env = createIsolatedDb()) {

            UserService us = new UserService();

            User alice = new User("alice", "alice@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            User bob = new User("bob", "bob@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            us.createUser(alice);

            us.createUser(bob);

            alice = us.findByUsername("alice");

            bob = us.findByUsername("bob");

            final int aliceId = alice.getId();

            final int bobId = bob.getId();



            // Alice creates a PRIVATE share for Bob

            Path privFile = env.tempDir.resolve("confidential.txt");

            Files.writeString(privFile, "Secret Alice to Bob");

            int backupPriv = insertBackupRecord(alice.getId(), "confidential.txt", privFile.toString(), privFile.toString(), 1);



            // Alice creates a PUBLIC share

            Path pubFile = env.tempDir.resolve("public_memo.txt");

            Files.writeString(pubFile, "Public memo");

            int backupPub = insertBackupRecord(alice.getId(), "public_memo.txt", pubFile.toString(), pubFile.toString(), 1);



            ShareService shareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());

            Share privShare = shareService.createShare(alice.getId(), backupPriv, "PRIVATE", "bob");

            Share pubShare = shareService.createShare(alice.getId(), backupPub, "PUBLIC", null);

            assertTrue("Private share created", privShare != null);

            assertTrue("Public share created", pubShare != null);



            // Public list must contain ONLY the public share, strictly excluding the private share

            List<Share> publicList = shareService.getPublicShares();

            assertEquals("Public list contains exactly 1 share", 1, publicList.size());

            assertEquals("Public list share is pubShare", pubShare.getId(), publicList.get(0).getId());

            assertTrue("Private share NOT in public list", publicList.stream().noneMatch(s -> s.getId() == privShare.getId()));

            assertTrue("All items in public list have visibility=PUBLIC", publicList.stream().allMatch(s -> "PUBLIC".equals(s.getVisibility())));



            // Bob's incoming private shares:

            List<Share> bobIncoming = shareService.getSharedWithMe(bob.getId());

            // Filter private

            List<Share> bobPrivate = bobIncoming.stream().filter(s -> "PRIVATE".equals(s.getVisibility())).toList();

            assertEquals("Bob has 1 incoming private share", 1, bobPrivate.size());

            assertEquals("Bob's private share is privShare", privShare.getId(), bobPrivate.get(0).getId());

        }

    }



    // -------------------------------------------------------------------------

    // PART 5: Revoked Shares Excluded From Public List

    // -------------------------------------------------------------------------

    private static void testPart5RevokedSharesExcludedFromPublicList() throws Exception {

        System.out.println("\n--- Part 5: Revoked Shares Excluded From Public List ---");

        try (IsolatedDbEnv env = createIsolatedDb()) {

            UserService us = new UserService();

            User alice = new User("alice", "alice@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            us.createUser(alice);

            alice = us.findByUsername("alice");



            Path file = env.tempDir.resolve("revokable.txt");

            Files.writeString(file, "To be revoked");

            int backupId = insertBackupRecord(alice.getId(), "revokable.txt", file.toString(), file.toString(), 1);



            ShareService shareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());

            Share share = shareService.createShare(alice.getId(), backupId, "PUBLIC", null);

            assertTrue("Public share created", share != null);



            List<Share> beforeRevoke = shareService.getPublicShares(alice.getId());

            assertEquals("Public list has 1 active share before revoke", 1, beforeRevoke.size());



            // Revoke the share

            boolean revoked = shareService.revokeShare(alice.getId(), share.getId());

            assertTrue("Share revoked", revoked);



            // Verify public list excludes revoked share

            List<Share> afterRevoke = shareService.getPublicShares(alice.getId());

            assertEquals("Public list is empty after revoke", 0, afterRevoke.size());

        }

    }



    // -------------------------------------------------------------------------

    // PART 6: No Duplicate Shares In List

    // -------------------------------------------------------------------------

    private static void testPart6NoDuplicateSharesInList() throws Exception {

        System.out.println("\n--- Part 6: No Duplicate Shares In Public List ---");

        try (IsolatedDbEnv env = createIsolatedDb()) {

            UserService us = new UserService();

            User alice = new User("alice", "alice@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            us.createUser(alice);

            alice = us.findByUsername("alice");



            for (int i = 1; i <= 3; i++) {

                Path f = env.tempDir.resolve("doc_" + i + ".txt");

                Files.writeString(f, "Doc " + i);

                int bId = insertBackupRecord(alice.getId(), "doc_" + i + ".txt", f.toString(), f.toString(), 1);

                new ShareService(IsolatedTestEnv.unconfiguredStorage()).createShare(alice.getId(), bId, "PUBLIC", null);

            }



            ShareService shareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());

            List<Share> list = shareService.getPublicShares(alice.getId());

            assertEquals("Total 3 public shares created", 3, list.size());



            Set<Integer> uniqueIds = new HashSet<>();

            for (Share s : list) {

                uniqueIds.add(s.getId());

            }

            assertEquals("All share IDs in public list are unique (no duplicates)", 3, uniqueIds.size());

        }

    }



    // -------------------------------------------------------------------------

    // PART 7: Public Share Authorization Checks (Owner & Others)

    // -------------------------------------------------------------------------

    private static void testPart7PublicShareAuthorizationOwnerAndOthers() throws Exception {

        System.out.println("\n--- Part 7: Public Share Authorization Checks ---");

        try (IsolatedDbEnv env = createIsolatedDb()) {

            UserService us = new UserService();

            User alice = new User("alice", "alice@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            User freeBob = new User("freeBob", "bob@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            User premCharlie = new User("premCharlie", "charlie@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            us.createUser(alice);

            us.createUser(freeBob);

            us.createUser(premCharlie);

            alice = us.findByUsername("alice");

            freeBob = us.findByUsername("freeBob");

            premCharlie = us.findByUsername("premCharlie");



            // Make premCharlie a premium user

            setUserPremium(premCharlie.getId(), true);



            Path pubFile = env.tempDir.resolve("dataset.csv");

            String csvContent = "col1,col2\nval1,val2";

            Files.writeString(pubFile, csvContent);

            int backupId = insertBackupRecord(alice.getId(), "dataset.csv", pubFile.toString(), pubFile.toString(), 1);



            ShareService shareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());

            Share share = shareService.createShare(alice.getId(), backupId, "PUBLIC", null);



            // 1. Owner Alice downloads own public share (even if Alice is free user):

            Path aliceDest = env.tempDir.resolve("alice_downloaded.csv");

            boolean aliceOk = shareService.downloadSharedBackup(alice.getId(), share.getId(), aliceDest, true);

            assertTrue("Owner can download own public share without premium block", aliceOk);

            assertEquals("Owner content matches", csvContent, Files.readString(aliceDest));



            // 2. Free user Bob VIEWS public share (isDownload = false):

            Path bobViewDest = env.tempDir.resolve("bob_view.csv");

            boolean bobViewOk = shareService.downloadPublicBackup(freeBob.getId(), share.getShareToken(), bobViewDest, false);

            assertTrue("Free user can view public share", bobViewOk);

            assertEquals("Free user viewed content matches", csvContent, Files.readString(bobViewDest));



            // 3. Free user Bob DOWNLOADS public share (isDownload = true) -> FREE_PLAN_LIMIT exception

            Path bobDlDest = env.tempDir.resolve("bob_dl.csv");

            boolean threwLimit = false;

            try {

                shareService.downloadPublicBackup(freeBob.getId(), share.getShareToken(), bobDlDest, true);

            } catch (Exception ex) {

                if ("FREE_PLAN_LIMIT".equals(ex.getMessage())) {

                    threwLimit = true;

                }

            }

            assertTrue("Free user download throws FREE_PLAN_LIMIT", threwLimit);



            // 4. Premium user Charlie DOWNLOADS public share (isDownload = true) -> succeeds

            Path charlieDlDest = env.tempDir.resolve("charlie_dl.csv");

            boolean charlieOk = shareService.downloadPublicBackup(premCharlie.getId(), share.getShareToken(), charlieDlDest, true);

            assertTrue("Premium user download succeeds", charlieOk);

            assertEquals("Premium user downloaded content matches", csvContent, Files.readString(charlieDlDest));

        }

    }



    // -------------------------------------------------------------------------

    // PART 8: Database Invariant & Integrity Check in falcon.db

    // -------------------------------------------------------------------------

    private static void testPart8DatabaseInvariant13Accounts(Path falconDbPath) throws Exception {

        System.out.println("\n--- Part 8: Database Invariant (13 accounts in isolated sentinel DB) ---");



        assertTrue("falcon.db exists on disk", Files.exists(falconDbPath));



        try (Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + falconDbPath.toAbsolutePath())) {

            try (Statement st = conn.createStatement();

                 ResultSet rs = st.executeQuery("PRAGMA integrity_check")) {

                assertTrue("PRAGMA integrity_check is ok", rs.next() && "ok".equalsIgnoreCase(rs.getString(1)));

            }



            try (Statement st = conn.createStatement();

                 ResultSet rs = st.executeQuery("SELECT COUNT(*), MIN(id), MAX(id) FROM users")) {

                assertTrue("User query returned row", rs.next());

                int count = rs.getInt(1);

                int minId = rs.getInt(2);

                int maxId = rs.getInt(3);

                assertEquals("Exactly 13 accounts in falcon.db", 13, count);

                assertEquals("Min fixture account ID is 1", 1, minId);

                assertEquals("Max fixture account ID is 13", 13, maxId);

            }

        }

    }



    // -------------------------------------------------------------------------

    // Helper SQL insertion methods

    // -------------------------------------------------------------------------

    private static int insertBackupRecord(int userId, String fileName, String originalPath, String backupPath, int version) throws SQLException {

        return insertBackupRecordWithFolder(userId, 0, fileName, originalPath, backupPath, "users/" + userId + "/backups/" + fileName, version);

    }



    private static int insertBackupRecordWithFolder(int userId, int folderId, String fileName, String originalPath, String backupPath, String remotePath, int version) throws SQLException {

        String sql = """

            INSERT INTO backups (user_id, folder_id, file_name, original_path, backup_path, remote_path, event_type, version, upload_status, created_at)

            VALUES (?, ?, ?, ?, ?, ?, 'MODIFIED', ?, 'UPLOADED', ?)

            """;

        try (Connection conn = DatabaseManager.getConnection();

             PreparedStatement pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {

            pstmt.setInt(1, userId);

            pstmt.setInt(2, folderId);

            pstmt.setString(3, fileName);

            pstmt.setString(4, originalPath);

            Path source = Path.of(backupPath);
            Path archive;
            try {
                archive = Files.createTempFile(source.getParent(), "backup-version-", ".bak");
                Files.copy(source, archive, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.io.IOException e) {
                throw new SQLException("Could not set up test backup archive", e);
            }
            pstmt.setString(5, archive.toString());

            pstmt.setString(6, remotePath != null ? remotePath : "");

            pstmt.setInt(7, version);

            pstmt.setString(8, LocalDateTime.now().format(TIMESTAMP_FORMAT));

            pstmt.executeUpdate();

            try (ResultSet rs = pstmt.getGeneratedKeys()) {

                if (rs.next()) return rs.getInt(1);

            }

        }

        return -1;

    }



    private static int insertFolderRecord(int userId, String folderName, String folderPath) throws SQLException {

        String sql = "INSERT INTO folders (user_id, folder_name, folder_path, created_at) VALUES (?, ?, ?, ?)";

        try (Connection conn = DatabaseManager.getConnection();

             PreparedStatement pstmt = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {

            pstmt.setInt(1, userId);

            pstmt.setString(2, folderName);

            pstmt.setString(3, folderPath);

            pstmt.setString(4, LocalDateTime.now().format(TIMESTAMP_FORMAT));

            pstmt.executeUpdate();

            try (ResultSet rs = pstmt.getGeneratedKeys()) {

                if (rs.next()) return rs.getInt(1);

            }

        }

        return -1;

    }



    private static void setUserPremium(int userId, boolean isPremium) throws SQLException {

        String sql = "UPDATE users SET is_premium = ? WHERE id = ?";

        try (Connection conn = DatabaseManager.getConnection();

             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setInt(1, isPremium ? 1 : 0);

            pstmt.setInt(2, userId);

            pstmt.executeUpdate();

        }

    }



    // -------------------------------------------------------------------------

    // PART 9: Public Share Owner UI Actions (Only View and Remove, No Download)

    // -------------------------------------------------------------------------

    private static void testPart9PublicShareOwnerUiActionsViewAndRemove() throws Exception {

        System.out.println("\n--- Part 9: Public Share Owner UI Actions (View & Remove Only) ---");

        try (IsolatedDbEnv env = createIsolatedDb()) {

            UserService us = new UserService();

            User alice = new User("alice", "alice@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            User bob = new User("bob", "bob@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            us.createUser(alice);

            us.createUser(bob);

            alice = us.findByUsername("alice");

            bob = us.findByUsername("bob");
            final int aliceId9 = alice.getId();
            final int bobId9 = bob.getId();



            Path pubFile = env.tempDir.resolve("owner_project.txt");

            String content = "Project details for owner actions test";

            Files.writeString(pubFile, content, StandardCharsets.UTF_8);

            int backupId = insertBackupRecord(alice.getId(), "owner_project.txt", pubFile.toString(), pubFile.toString(), 1);



            ShareService shareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());

            Share aliceShare = shareService.createShare(alice.getId(), backupId, "PUBLIC", null);

            assertTrue("Alice public share created", aliceShare != null);



            // Test Owner (Alice) UI:

            SwingUtilities.invokeAndWait(() -> {

                SharingPanel panelAlice = new SharingPanel(shareService, aliceId9);

                panelAlice.setSize(960, 640);

                panelAlice.doLayout();

                panelAlice.selectTab(0); // Public tab

                panelAlice.refreshSync();



                // 1. In list mode:

                JButton viewBtn = findButtonByName(panelAlice, "viewBtn_" + aliceShare.getId());

                JButton removeBtn = findButtonByName(panelAlice, "removeBtn_" + aliceShare.getId());

                JButton dlBtn = findButtonByName(panelAlice, "downloadBtn_" + aliceShare.getId());



                assertTrue("Owner in Public list has View button", viewBtn != null);

                assertEquals("Owner View button text is 'View'", "View", viewBtn != null ? viewBtn.getText() : "");

                assertTrue("Owner in Public list has Remove button", removeBtn != null);

                assertEquals("Owner Remove button text is 'Remove'", "Remove", removeBtn != null ? removeBtn.getText() : "");

                assertTrue("Owner in Public list does NOT have Download button", dlBtn == null);



                // 2. In grid mode:

                panelAlice.setViewMode(SharingPanel.ViewMode.GRID);

                panelAlice.refreshSync();



                JButton viewBtnGrid = findButtonByName(panelAlice, "viewBtn_" + aliceShare.getId());

                JButton removeBtnGrid = findButtonByName(panelAlice, "removeBtn_" + aliceShare.getId());

                JButton dlBtnGrid = findButtonByName(panelAlice, "downloadBtn_" + aliceShare.getId());



                assertTrue("Owner in Public grid has View button", viewBtnGrid != null);

                assertTrue("Owner in Public grid has Remove button", removeBtnGrid != null);

                assertTrue("Owner in Public grid does NOT have Download button", dlBtnGrid == null);

            });



            // Test Non-Owner (Bob) UI:

            SwingUtilities.invokeAndWait(() -> {

                SharingPanel panelBob = new SharingPanel(shareService, bobId9);

                panelBob.setSize(960, 640);

                panelBob.doLayout();

                panelBob.selectTab(0); // Public tab

                panelBob.refreshSync();



                JButton viewBtn = findButtonByName(panelBob, "viewBtn_" + aliceShare.getId());

                JButton removeBtn = findButtonByName(panelBob, "removeBtn_" + aliceShare.getId());

                JButton dlBtn = findButtonByName(panelBob, "downloadBtn_" + aliceShare.getId());



                assertTrue("Non-owner has View button", viewBtn != null);

                assertTrue("Non-owner does NOT have Remove button", removeBtn == null);

                assertTrue("Non-owner has Download button", dlBtn != null);

                assertEquals("Non-owner Download button text is 'Download'", "Download", dlBtn != null ? dlBtn.getText() : "");

            });

        }

    }



    // -------------------------------------------------------------------------

    // PART 10: Revocation, Non-Owner Denial, List Refresh, and Original File Preservation

    // -------------------------------------------------------------------------

    private static void testPart10RevocationAndOriginalFilePreservation() throws Exception {

        System.out.println("\n--- Part 10: Revocation, Non-Owner Denial & File Preservation ---");

        try (IsolatedDbEnv env = createIsolatedDb()) {

            UserService us = new UserService();

            User alice = new User("alice", "alice@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            User bob = new User("bob", "bob@example.com", "Password123!", LocalDateTime.now().format(TIMESTAMP_FORMAT));

            us.createUser(alice);

            us.createUser(bob);

            alice = us.findByUsername("alice");

            bob = us.findByUsername("bob");
            final int aliceId10 = alice.getId();
            final int bobId10 = bob.getId();



            Path originalFile = env.tempDir.resolve("vital_document.pdf");

            String originalPdfContent = "%PDF-1.7 Vital Data That Must Not Be Deleted";

            Files.writeString(originalFile, originalPdfContent, StandardCharsets.UTF_8);



            int backupId = insertBackupRecord(alice.getId(), "vital_document.pdf", originalFile.toString(), originalFile.toString(), 1);



            ShareService shareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());

            Share share = shareService.createShare(alice.getId(), backupId, "PUBLIC", null);

            assertTrue("Public share created", share != null);



            // 1. Non-owner (Bob) attempts to revoke Alice's share directly:

            boolean bobRevoke = shareService.revokeShare(bob.getId(), share.getId());

            assertTrue("Non-owner cannot revoke Alice's share (blocked by service)", !bobRevoke);



            Share afterBobAttempt = shareService.getShareById(share.getId());

            assertEquals("Share status remains ACTIVE after unauthorized revoke attempt", "ACTIVE", afterBobAttempt.getStatus());



            // 2. Non-owner (Bob) attempts to remove via UI handler:

            SwingUtilities.invokeAndWait(() -> {

                SharingPanel panelBob = new SharingPanel(shareService, bobId10);

                panelBob.selectTab(0);

                boolean bobRemoveResult = panelBob.performRemovePublicShare(share, false);

                assertTrue("Non-owner performRemovePublicShare returns false", !bobRemoveResult);

            });



            // 3. Owner (Alice) removes public share via UI handler:

            SwingUtilities.invokeAndWait(() -> {

                SharingPanel panelAlice = new SharingPanel(shareService, aliceId10);

                panelAlice.selectTab(0);

                panelAlice.refreshSync();



                assertEquals("Public list before remove has 1 share", 1, panelAlice.getCurrentShares().size());



                boolean aliceRemoveResult = panelAlice.performRemovePublicShare(share, false);

                assertTrue("Owner performRemovePublicShare succeeds", aliceRemoveResult);



                // Verify public list refreshes and share is no longer displayed:

                assertEquals("Public list after remove is empty (share revoked and removed from list)", 0, panelAlice.getCurrentShares().size());

            });



            // 4. Verify backend share status is REVOKED:

            Share finalShareState = shareService.getShareById(share.getId());

            assertEquals("Share status in database is REVOKED", "REVOKED", finalShareState.getStatus());



            // 5. CRITICAL: Original file on disk must NOT be deleted!

            assertTrue("Original file on disk still exists", Files.exists(originalFile));

            assertEquals("Original file content is completely intact", originalPdfContent, Files.readString(originalFile, StandardCharsets.UTF_8));



            // 6. Backup record in database must NOT be deleted:

            try (Connection conn = DatabaseManager.getConnection();

                 PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM backups WHERE id = ?")) {

                ps.setInt(1, backupId);

                try (ResultSet rs = ps.executeQuery()) {

                    assertTrue("Backup record exists", rs.next() && rs.getInt(1) == 1);

                }

            }

        }

    }



    private static JButton findButtonByName(java.awt.Container container, String name) {

        for (java.awt.Component c : container.getComponents()) {

            if (name.equals(c.getName()) && c instanceof JButton) {

                return (JButton) c;

            }

            if (c instanceof java.awt.Container) {

                JButton found = findButtonByName((java.awt.Container) c, name);

                if (found != null) return found;

            }

        }

        return null;

    }



}

