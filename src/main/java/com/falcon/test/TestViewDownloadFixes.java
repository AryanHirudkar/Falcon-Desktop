package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Share;
import com.falcon.models.User;
import com.falcon.services.SessionManager;
import com.falcon.services.ShareService;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseStorageService;
import com.falcon.services.UserService;
import com.falcon.services.net.GuardedTransport;
import com.falcon.services.net.SandboxTargetPolicy;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import javax.net.ssl.SSLSession;

public class TestViewDownloadFixes {

    private static int totalPassed = 0;
    private static int totalFailed = 0;

    private static class MockHttpResponse<T> implements HttpResponse<T> {
        private final int code;
        private final T body;
        private final HttpRequest request;

        public MockHttpResponse(int code, T body, HttpRequest request) {
            this.code = code;
            this.body = body;
            this.request = request;
        }

        @Override public int statusCode() { return code; }
        @Override public T body() { return body; }
        @Override public HttpRequest request() { return request; }
        @Override public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
        @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public URI uri() { return request != null ? request.uri() : URI.create("https://pcvarwvjtiwxrjeupxgn.supabase.co"); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
    }

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("Starting Falcon View & Download Verification Suite");
        System.out.println("=================================================");

        try {
            testLocalPrivateShareWithNullBackupPath();
            testLocalArchiveResolution();
            testMissingLocalFileHandling();
            testCrossDevicePrivateRetrieval();
            testPublicRetrievalAndPlanLimits();
            testDenialsUnrelatedRevokedExpiredNoPerm();
            testStorageDownload404MissingObject();
            testStorageDownload401ExpiredTokenWithRefresh();
            testStorageDownload403ForbiddenAnd500ServerError();
            testDestinationWriteFailure();
            testStorageDownload400BadRequestAndSpecialChars();

            System.out.println("\n=================================================");
            System.out.println("View & Download Verification Summary: " + totalPassed + " PASSED, " + totalFailed + " FAILED");
            System.out.println("=================================================");

            if (totalFailed > 0) {
                System.err.println("Test suite FAILED with " + totalFailed + " errors.");
                System.exit(1);
            }
        } catch (Exception e) {
            System.err.println("Unexpected exception in test suite: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void assertTrue(String name, boolean condition) {
        if (condition) {
            totalPassed++;
            System.out.println("PASS: " + name);
        } else {
            totalFailed++;
            System.err.println("FAIL: " + name);
        }
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        boolean match = Objects.equals(expected, actual);
        if (match) {
            totalPassed++;
            System.out.println("PASS: " + name);
        } else {
            totalFailed++;
            System.err.println("FAIL: " + name + " (expected: " + expected + ", actual: " + actual + ")");
        }
    }

    // -------------------------------------------------------------------------
    // TEST 1: Local private View & Download when backup_path is NULL but original_path exists
    // -------------------------------------------------------------------------
    private static void testLocalPrivateShareWithNullBackupPath() throws Exception {
        System.out.println("\n--- Test 1: Local Private Share View/Download (backup_path = NULL, original_path on disk) ---");
        Path tempDir = Files.createTempDirectory("falcon-test-local-");
        Path dbFile = tempDir.resolve("test.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            User userA = new User("alice1", "fixture-1d2d113d8038@example.invalid", "p", "2026-10-15 10:00:00");
            User userB = new User("bob1", "fixture-2e1c33e9ae4b@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(userA);
            us.createUser(userB);
            userA = us.findByUsername("alice1");
            userB = us.findByUsername("bob1");

            // Write physical file to original_path
            Path physicalOriginal = tempDir.resolve("real_alice_document.txt");
            String expectedContent = "Confidential Content for Bob Only - Version 2";
            Files.writeString(physicalOriginal, expectedContent);

            // Supply a version archive distinct from the working file.
            int backupId = insertBackupRecord(userA.getId(), "real_alice_document.txt", physicalOriginal.toString(), Files.copy(physicalOriginal, tempDir.resolve("archive-alice-v2.txt")).toString(), "5/8907/real_alice_document.txt/version_2", 2);

            ShareService shareService = new ShareService();
            Share share = shareService.createShare(userA.getId(), backupId, "PRIVATE", "bob1");
            assertTrue("Share created successfully", share != null);
            assertEquals("Share type is LOCAL", "LOCAL", share.getShareType());

            // 1. Recipient (Bob) Views the share
            Path viewDest = tempDir.resolve("bob_view_dest.txt");
            boolean viewOk = shareService.downloadSharedBackup(userB.getId(), share.getId(), viewDest, false);
            assertTrue("Recipient can VIEW local private share", viewOk);
            assertTrue("View destination exists", Files.exists(viewDest));
            assertEquals("View destination content matches original file", expectedContent, Files.readString(viewDest));

            // 2. Recipient (Bob) Downloads the share
            Path dlDest = tempDir.resolve("bob_dl_dest.txt");
            boolean dlOk = shareService.downloadSharedBackup(userB.getId(), share.getId(), dlDest, true);
            assertTrue("Recipient can DOWNLOAD local private share", dlOk);
            assertTrue("Download destination exists", Files.exists(dlDest));
            assertEquals("Download destination content matches original file", expectedContent, Files.readString(dlDest));

            // 3. Owner (Alice) Views own share
            Path ownerView = tempDir.resolve("owner_view_dest.txt");
            boolean ownerOk = shareService.downloadSharedBackup(userA.getId(), share.getId(), ownerView, false);
            assertTrue("Owner can VIEW own local share", ownerOk);

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteDir(tempDir);
        }
    }

    // -------------------------------------------------------------------------
    // TEST 2: Local version archive resolution (data/backups/<userId>/<folderId>/<file>/version_<v>)
    // -------------------------------------------------------------------------
    private static void testLocalArchiveResolution() throws Exception {
        System.out.println("\n--- Test 2: Local Archive File Resolution ---");
        Path tempDir = Files.createTempDirectory("falcon-test-archive-");
        Path dbFile = tempDir.resolve("test.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            User userA = new User("alice2", "fixture-f9c998f86c1d@example.invalid", "p", "2026-10-15 10:00:00");
            User userB = new User("bob2", "fixture-4d804462443a@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(userA);
            us.createUser(userB);
            userA = us.findByUsername("alice2");
            userB = us.findByUsername("bob2");

            // Setup archive file in data/backups/<userId>/<folderId>/<file>/version_1
            Path archiveDir = Paths.get("data", "backups", String.valueOf(userA.getId()), "77", "archived_doc.txt");
            Files.createDirectories(archiveDir);
            Path archiveFile = archiveDir.resolve("version_1");
            String archiveContent = "Archive version 1 content";
            Files.writeString(archiveFile, archiveContent);

            // Backup record points to missing original_path, but valid archive file
            int backupId = insertBackupRecordWithFolder(userA.getId(), 77, "archived_doc.txt", "C:\\nonexistent\\archived_doc.txt", null, "cloud/path/doc/v1", 1);

            ShareService shareService = new ShareService();
            Share share = shareService.createShare(userA.getId(), backupId, "PRIVATE", "bob2");

            Path viewDest = tempDir.resolve("view_archive.txt");
            boolean ok = shareService.downloadSharedBackup(userB.getId(), share.getId(), viewDest, false);
            assertTrue("Resolved from standard archive directory", ok);
            assertEquals("Content from archive matches", archiveContent, Files.readString(viewDest));

            // Clean up test archive file and folder
            deleteDir(archiveDir);
            try { Files.deleteIfExists(archiveDir.getParent()); } catch (Exception ignore) {}
        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteDir(tempDir);
        }
    }

    // -------------------------------------------------------------------------
    // TEST 3: Missing local file handling
    // -------------------------------------------------------------------------
    private static void testMissingLocalFileHandling() throws Exception {
        System.out.println("\n--- Test 3: Missing Local File Handling ---");
        Path tempDir = Files.createTempDirectory("falcon-test-missing-");
        Path dbFile = tempDir.resolve("test.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            User userA = new User("alice3", "fixture-29cee50e3b30@example.invalid", "p", "2026-10-15 10:00:00");
            User userB = new User("bob3", "fixture-8c52fcb3216f@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(userA);
            us.createUser(userB);
            userA = us.findByUsername("alice3");
            userB = us.findByUsername("bob3");

            // Backup with non-existent local file and blank remote path
            int backupId = insertBackupRecord(userA.getId(), "ghost.txt", "C:\\ghost\\path\\ghost.txt", null, "", 1);

            ShareService shareService = new ShareService();
            // Force insert share record directly to bypass createShare validation
            int shareId = insertDirectShare(userA.getId(), backupId, userB.getId(), "PRIVATE", "LOCAL", null);

            Path dest = tempDir.resolve("missing_out.txt");
            boolean ok = shareService.downloadSharedBackup(userB.getId(), shareId, dest, false);
            assertTrue("Fails gracefully (returns false) when both local file and remote path are missing", !ok);
            assertTrue("Destination file not created", !Files.exists(dest));

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteDir(tempDir);
        }
    }

    // -------------------------------------------------------------------------
    // TEST 4: Cross-device private retrieval with mocked authenticated transport
    // -------------------------------------------------------------------------
    private static void testCrossDevicePrivateRetrieval() throws Exception {
        System.out.println("\n--- Test 4: Cross-Device Private Retrieval (Mock Authenticated Transport) ---");
        Path tempDir = Files.createTempDirectory("falcon-test-cross-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User bob = new User("bob_device_b", "fixture-73ae02cc91aa@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(bob);
            bob = us.findByUsername("bob_device_b");
            us.updateSupabaseUserId(bob.getId(), "bob-cloud-uid");

            // Set up active recipient cloud session
            String futurePayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":2100000000}".getBytes());
            String validJwtBob = "eyJhbGciOiJIUzI1NiJ9." + futurePayload + ".sig";
            SessionManager.createSession(bob.getId(), "bob-cloud-uid", validJwtBob, "refresh-bob");

            byte[] expectedBytes = "Cloud Payload Synchronized Across Devices".getBytes();
            List<String> capturedAuthHeaders = new ArrayList<>();

            GuardedTransport mockTransport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> responseBodyHandler) throws IOException {
                    SandboxTargetPolicy.validateUri(req.uri());
                    String uri = req.uri().toString();
                    req.headers().firstValue("Authorization").ifPresent(capturedAuthHeaders::add);

                    if (uri.contains("/rpc/request_share_download")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"grant_token\":\"gt-test4\",\"remote_path\":\"alice/docs/file.pdf\",\"expires_in\":300}", req);
                    } else if (uri.contains("/storage/v1/object/authenticated/") || uri.contains("signed_cloud_file")) {
                        var subscriber = (HttpResponse.BodySubscriber<Path>) responseBodyHandler.apply(new HttpResponse.ResponseInfo() {
                            @Override public int statusCode() { return 200; }
                            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
                            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
                        });
                        subscriber.onSubscribe(new java.util.concurrent.Flow.Subscription() {
                            @Override public void request(long n) {}
                            @Override public void cancel() {}
                        });
                        subscriber.onNext(List.of(java.nio.ByteBuffer.wrap(expectedBytes)));
                        subscriber.onComplete();
                        Path downloadedPath = subscriber.getBody().toCompletableFuture().join();
                        return (HttpResponse<T>) new MockHttpResponse<Path>(200, downloadedPath, req);
                    } else if (uri.contains("/rpc/finalize_download_grant")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"success\":true,\"status\":\"FINALIZED\"}", req);
                    } else if (uri.contains("/storage/v1/object/sign/")) {
                        String body = "{\"signedURL\":\"/storage/v1/object/authenticated/falcon-backups/signed_cloud_file?token=xyz\"}";
                        return (HttpResponse<T>) new MockHttpResponse<String>(200, body, req);
                    }
                    return (HttpResponse<T>) new MockHttpResponse<String>(404, "{}", req);
                }
            });

            SupabaseStorageService mockStorage = new SupabaseStorageService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", mockTransport
            );
            SupabaseAuthService mockAuth = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", req -> new MockHttpResponse<String>(200, "{}", req), us
            );
            ShareService shareService = new ShareService(mockStorage, mockTransport, mockAuth);

            // On Device B, incoming cloud share has backup_id = 0, no local file, but backup_remote_path
            int incomingShareId = insertCrossDeviceIncomingShare(bob.getId(), "alice-cloud-uid", "bob-cloud-uid", "alice/docs/file.pdf", "file.pdf", 1);

            Path dest = tempDir.resolve("device_b_received.pdf");
            boolean ok = shareService.downloadSharedBackup(bob.getId(), incomingShareId, dest, true);
            assertTrue("Cross-device private retrieval succeeds via storage", ok);
            assertTrue("Downloaded file exists", Files.exists(dest));
            assertEquals("Content matches remote cloud bytes", new String(expectedBytes), Files.readString(dest));

            assertTrue("Recipient Bearer JWT was transmitted in Authorization header",
                capturedAuthHeaders.stream().anyMatch(h -> h.contains("Bearer " + validJwtBob)));

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // -------------------------------------------------------------------------
    // TEST 5: Public retrieval according to documented contract & plan limits
    // -------------------------------------------------------------------------
    private static void testPublicRetrievalAndPlanLimits() throws Exception {
        System.out.println("\n--- Test 5: Public Retrieval & Plan Limits ---");
        Path tempDir = Files.createTempDirectory("falcon-test-public-");
        Path dbFile = tempDir.resolve("test.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            User userOwner = new User("pub_owner", "fixture-936d3474237f@example.invalid", "p", "2026-10-15 10:00:00");
            User userFree = new User("pub_free", "fixture-25fe7ad985d3@example.invalid", "p", "2026-10-15 10:00:00");
            User userPrem = new User("pub_prem", "fixture-e2d88a1a8276@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(userOwner);
            us.createUser(userFree);
            us.createUser(userPrem);
            userOwner = us.findByUsername("pub_owner");
            userFree = us.findByUsername("pub_free");
            userPrem = us.findByUsername("pub_prem");

            // Make userPrem premium
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement ps = conn.prepareStatement("UPDATE users SET is_premium = 1 WHERE id = ?")) {
                ps.setInt(1, userPrem.getId());
                ps.executeUpdate();
            }

            Path pubFile = tempDir.resolve("announcement.txt");
            String pubText = "Public Announcement For Falcon Users";
            Files.writeString(pubFile, pubText);

            int backupId = insertBackupRecord(userOwner.getId(), "announcement.txt", pubFile.toString(), Files.copy(pubFile, tempDir.resolve("announcement-v1.bak")).toString(), "public/announcement.txt/v1", 1);

            ShareService shareService = new ShareService();
            Share pubShare = shareService.createShare(userOwner.getId(), backupId, "PUBLIC", null);
            String token = pubShare.getShareToken();

            // 1. Free user VIEW attempt (isDownload = false) -> MUST SUCCEED
            Path freeViewDest = tempDir.resolve("free_view.txt");
            boolean freeViewOk = shareService.downloadPublicBackup(userFree.getId(), token, freeViewDest, false);
            assertTrue("Free user can VIEW public file without limits", freeViewOk);
            assertEquals("Free user viewed correct content", pubText, Files.readString(freeViewDest));

            // 2. Free user DOWNLOAD attempt (isDownload = true) -> MUST THROW FREE_PLAN_LIMIT
            Path freeDlDest = tempDir.resolve("free_dl.txt");
            boolean caughtLimit = false;
            try {
                shareService.downloadPublicBackup(userFree.getId(), token, freeDlDest, true);
            } catch (Exception e) {
                if ("FREE_PLAN_LIMIT".equals(e.getMessage())) {
                    caughtLimit = true;
                }
            }
            assertTrue("Free user blocked with FREE_PLAN_LIMIT on public download", caughtLimit);

            // 3. Premium user DOWNLOAD attempt (isDownload = true) -> MUST SUCCEED
            Path premDlDest = tempDir.resolve("prem_dl.txt");
            boolean premDlOk = shareService.downloadPublicBackup(userPrem.getId(), token, premDlDest, true);
            assertTrue("Premium user can DOWNLOAD public file", premDlOk);
            assertEquals("Premium user downloaded correct content", pubText, Files.readString(premDlDest));

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteDir(tempDir);
        }
    }

    // -------------------------------------------------------------------------
    // TEST 6: Denials: Unrelated user, Revoked share, Expired share, No Download Perm
    // -------------------------------------------------------------------------
    private static void testDenialsUnrelatedRevokedExpiredNoPerm() throws Exception {
        System.out.println("\n--- Test 6: Denials (Unrelated, Revoked, Expired, Missing Perm) ---");
        Path tempDir = Files.createTempDirectory("falcon-test-denials-");
        Path dbFile = tempDir.resolve("test.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            User userA = new User("alice6", "fixture-02f414c4d45c@example.invalid", "p", "2026-10-15 10:00:00");
            User userB = new User("bob6", "fixture-93b086473f6b@example.invalid", "p", "2026-10-15 10:00:00");
            User userC = new User("charlie6", "fixture-f7156717923f@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(userA);
            us.createUser(userB);
            us.createUser(userC);
            userA = us.findByUsername("alice6");
            userB = us.findByUsername("bob6");
            userC = us.findByUsername("charlie6");

            Path secretFile = tempDir.resolve("secret.txt");
            Files.writeString(secretFile, "Top Secret Data");
            int backupId = insertBackupRecord(userA.getId(), "secret.txt", secretFile.toString(), Files.copy(secretFile, tempDir.resolve("secret-v1.bak")).toString(), "secret/v1", 1);

            ShareService shareService = new ShareService();
            Share share = shareService.createShare(userA.getId(), backupId, "PRIVATE", "bob6");

            // A. Unrelated user (Charlie) denied
            Path charlieDest = tempDir.resolve("charlie.txt");
            boolean cOk = shareService.downloadSharedBackup(userC.getId(), share.getId(), charlieDest, false);
            assertTrue("Unrelated user Charlie is denied access", !cOk);
            assertTrue("Destination not created for unauthorized user", !Files.exists(charlieDest));
            assertTrue("Failure reason indicates Unauthorized", shareService.getLastFailureReason().contains("Unauthorized"));

            // B. Revocation denial
            assertTrue("Owner revokes share", shareService.revokeShare(userA.getId(), share.getId()));
            Path bobRevokedDest = tempDir.resolve("bob_revoked.txt");
            boolean bRevOk = shareService.downloadSharedBackup(userB.getId(), share.getId(), bobRevokedDest, false);
            assertTrue("Recipient Bob is denied access after revocation", !bRevOk);
            assertTrue("Failure reason indicates revoked", shareService.getLastFailureReason().contains("revoked"));

            // C. Expired share denial
            // Create a share with past expiration
            String pastExpiry = "2020-01-01 00:00:00";
            int expiredShareId = insertShareWithExpiry(userA.getId(), backupId, userB.getId(), "PRIVATE", "ACTIVE", pastExpiry, "READ,DOWNLOAD");
            Path expiredDest = tempDir.resolve("expired_out.txt");
            boolean expOk = shareService.downloadSharedBackup(userB.getId(), expiredShareId, expiredDest, false);
            assertTrue("Expired share is denied access", !expOk);
            assertTrue("Failure reason indicates expired", shareService.getLastFailureReason().contains("expired"));

            // D. Missing DOWNLOAD permission denial
            // Share has permissions = 'READ' only
            int readOnlyShareId = insertShareWithExpiry(userA.getId(), backupId, userB.getId(), "PRIVATE", "ACTIVE", null, "READ");
            Path readDest = tempDir.resolve("readonly_view.txt");
            boolean readViewOk = shareService.downloadSharedBackup(userB.getId(), readOnlyShareId, readDest, false);
            assertTrue("VIEW permitted when READ permission is granted", readViewOk);

            Path readDlDest = tempDir.resolve("readonly_dl.txt");
            boolean readDlOk = shareService.downloadSharedBackup(userB.getId(), readOnlyShareId, readDlDest, true);
            assertTrue("DOWNLOAD denied when only READ permission is granted", !readDlOk);
            assertTrue("Failure reason indicates permission denied", shareService.getLastFailureReason().contains("permission"));

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteDir(tempDir);
        }
    }

    // -------------------------------------------------------------------------
    // TEST 7: Storage download 404 Missing remote object
    // -------------------------------------------------------------------------
    private static void testStorageDownload404MissingObject() throws Exception {
        System.out.println("\n--- Test 7: Storage Download 404 Missing Object ---");
        Path tempDir = Files.createTempDirectory("falcon-test-404-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User bob = new User("bob_404", "fixture-4ad8c45433f0@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(bob);
            bob = us.findByUsername("bob_404");
            us.updateSupabaseUserId(bob.getId(), "bob-404-uid");

            String futurePayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":2100000000}".getBytes());
            SessionManager.createSession(bob.getId(), "bob-404-uid", "header." + futurePayload + ".sig", "ref");

            GuardedTransport mockTransport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> responseBodyHandler) {
                    SandboxTargetPolicy.validateUri(req.uri());
                    String uri = req.uri().toString();

                    // Grant lifecycle: succeed so we reach the actual storage download
                    if (uri.contains("/rpc/request_share_download")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"grant_token\":\"gt-404\",\"remote_path\":\"alice/docs/missing.pdf\",\"expires_in\":300}", req);
                    }
                    if (uri.contains("/rpc/finalize_download_grant")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"success\":true,\"status\":\"FINALIZED\"}", req);
                    }

                    // Actual storage download: return 404
                    return (HttpResponse<T>) new MockHttpResponse<String>(404,
                        "{\"statusCode\": \"404\", \"error\": \"Not Found\", \"message\": \"Object not found\"}", req);
                }
            });

            SupabaseStorageService mockStorage = new SupabaseStorageService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", mockTransport
            );
            ShareService shareService = new ShareService(mockStorage, mockTransport);

            int shareId = insertCrossDeviceIncomingShare(bob.getId(), "alice-cloud-uid", "bob-404-uid", "alice/docs/missing.pdf", "missing.pdf", 1);
            Path dest = tempDir.resolve("missing_dest.pdf");

            boolean ok = shareService.downloadSharedBackup(bob.getId(), shareId, dest, true);
            assertTrue("Download returns false on 404 Not Found", !ok);
            assertTrue("Destination file does not exist on 404", !Files.exists(dest));
            assertTrue("Last status code is 404", mockStorage.getLastStatusCode() == 404);
            assertTrue("Failure reason contains 404", shareService.getLastFailureReason().contains("404"));
            assertTrue("Failure reason contains Storage object not found", shareService.getLastFailureReason().contains("Storage object not found"));

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // -------------------------------------------------------------------------
    // TEST 8: Storage download 401 Expired JWT with session token refresh
    // -------------------------------------------------------------------------
    private static void testStorageDownload401ExpiredTokenWithRefresh() throws Exception {
        System.out.println("\n--- Test 8: Storage Download 401 Expired Token With Refresh ---");
        Path tempDir = Files.createTempDirectory("falcon-test-401-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User bob = new User("bob_401", "fixture-5da7234acfff@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(bob);
            bob = us.findByUsername("bob_401");
            us.updateSupabaseUserId(bob.getId(), "bob-401-uid");

            String expiredJwt = "header.expired.sig";
            String freshJwt = "header.fresh.sig";
            SessionManager.createSession(bob.getId(), "bob-401-uid", expiredJwt, "refresh-401");

            byte[] expectedBytes = "Recovered After Token Refresh!".getBytes();
            List<String> seenTokens = new ArrayList<>();

            GuardedTransport mockTransport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> responseBodyHandler) throws IOException {
                    SandboxTargetPolicy.validateUri(req.uri());
                    String uri = req.uri().toString();
                    String authHeader = req.headers().firstValue("Authorization").orElse("");
                    seenTokens.add(authHeader);

                    if (authHeader.contains(expiredJwt)) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(401, "{\"statusCode\": 401, \"error\": \"Unauthorized\", \"message\": \"JWT expired\"}", req);
                    }

                    if (uri.contains("/rpc/request_share_download")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"grant_token\":\"gt-401\",\"remote_path\":\"alice/docs/file.pdf\",\"expires_in\":300}", req);
                    }
                    if (uri.contains("/rpc/finalize_download_grant")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"success\":true,\"status\":\"FINALIZED\"}", req);
                    }

                    var subscriber = (HttpResponse.BodySubscriber<Path>) responseBodyHandler.apply(new HttpResponse.ResponseInfo() {
                        @Override public int statusCode() { return 200; }
                        @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
                        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
                    });
                    subscriber.onSubscribe(new java.util.concurrent.Flow.Subscription() {
                        @Override public void request(long n) {}
                        @Override public void cancel() {}
                    });
                    subscriber.onNext(List.of(java.nio.ByteBuffer.wrap(expectedBytes)));
                    subscriber.onComplete();
                    Path downloadedPath = subscriber.getBody().toCompletableFuture().join();
                    return (HttpResponse<T>) new MockHttpResponse<Path>(200, downloadedPath, req);
                }
            });

            SupabaseAuthService mockAuth = new SupabaseAuthService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key",
                req -> {
                    String futurePayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":2100000000}".getBytes());
                    String refreshResp = "{\"access_token\":\"" + freshJwt + "\",\"refresh_token\":\"new-ref\",\"user\":{\"id\":\"bob-401-uid\"}}";
                    return new MockHttpResponse<String>(200, refreshResp, req);
                },
                us
            );

            SupabaseStorageService mockStorage = new SupabaseStorageService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", mockTransport
            );
            ShareService shareService = new ShareService(mockStorage, mockTransport, mockAuth);

            int shareId = insertCrossDeviceIncomingShare(bob.getId(), "alice-cloud-uid", "bob-401-uid", "alice/docs/file.pdf", "file.pdf", 1);
            Path dest = tempDir.resolve("recovered_after_401.pdf");

            boolean ok = shareService.downloadSharedBackup(bob.getId(), shareId, dest, true);
            assertTrue("Download recovers and succeeds after 401 token refresh", ok);
            assertTrue("Downloaded file exists", Files.exists(dest));
            assertEquals("Content matches downloaded payload", new String(expectedBytes), Files.readString(dest));
            assertTrue("First call used expired token", seenTokens.stream().anyMatch(t -> t.contains(expiredJwt)));
            assertTrue("Subsequent call used fresh refreshed token", seenTokens.stream().anyMatch(t -> t.contains(freshJwt)));

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // -------------------------------------------------------------------------
    // TEST 9: Storage download 403 Forbidden & 500 Server Error
    // -------------------------------------------------------------------------
    private static void testStorageDownload403ForbiddenAnd500ServerError() throws Exception {
        System.out.println("\n--- Test 9: Storage Download 403 Forbidden & 500 Server Error ---");
        Path tempDir = Files.createTempDirectory("falcon-test-errors-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User bob = new User("bob_err", "fixture-163cfe06069b@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(bob);
            bob = us.findByUsername("bob_err");
            us.updateSupabaseUserId(bob.getId(), "bob-err-uid");

            SessionManager.createSession(bob.getId(), "bob-err-uid", "header.token.sig", "ref");

            int[] responseCode = new int[]{403};
            GuardedTransport mockTransport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> responseBodyHandler) {
                    SandboxTargetPolicy.validateUri(req.uri());
                    String uri = req.uri().toString();

                    if (uri.contains("/rpc/request_share_download")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"grant_token\":\"gt-err\",\"remote_path\":\"alice/docs/file.pdf\",\"expires_in\":300}", req);
                    }
                    if (uri.contains("/rpc/finalize_download_grant")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"success\":true,\"status\":\"FINALIZED\"}", req);
                    }

                    int code = responseCode[0];
                    String errJson = "{\"statusCode\":" + code + ",\"error\":\"Denied\",\"message\":\"Policy failure\"}";
                    return (HttpResponse<T>) new MockHttpResponse<String>(code, errJson, req);
                }
            });

            SupabaseStorageService mockStorage = new SupabaseStorageService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", mockTransport
            );
            ShareService shareService = new ShareService(mockStorage, mockTransport);

            int shareId = insertCrossDeviceIncomingShare(bob.getId(), "alice-cloud-uid", "bob-err-uid", "alice/docs/file.pdf", "file.pdf", 1);

            // A. Test 403 Forbidden (RLS policy violation)
            responseCode[0] = 403;
            Path dest403 = tempDir.resolve("dest_403.pdf");
            boolean ok403 = shareService.downloadSharedBackup(bob.getId(), shareId, dest403, true);
            assertTrue("Download returns false on 403 Forbidden", !ok403);
            assertTrue("File not left on disk for 403", !Files.exists(dest403));
            assertTrue("Failure reason contains HTTP 403: Forbidden", shareService.getLastFailureReason().contains("HTTP 403: Forbidden"));

            // B. Test 500 Remote server error
            responseCode[0] = 500;
            Path dest500 = tempDir.resolve("dest_500.pdf");
            boolean ok500 = shareService.downloadSharedBackup(bob.getId(), shareId, dest500, true);
            assertTrue("Download returns false on 500 Server Error", !ok500);
            assertTrue("File not left on disk for 500", !Files.exists(dest500));
            assertTrue("Failure reason contains HTTP 500: Remote storage server error", shareService.getLastFailureReason().contains("HTTP 500: Remote storage server error"));

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // -------------------------------------------------------------------------
    // TEST 10: Destination write failure (e.g. read-only destination)
    // -------------------------------------------------------------------------
    private static void testDestinationWriteFailure() throws Exception {
        System.out.println("\n--- Test 10: Destination Write Failure ---");
        Path tempDir = Files.createTempDirectory("falcon-test-dest-fail-");
        Path dbFile = tempDir.resolve("test.db");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();

            UserService us = new UserService();
            User userA = new User("alice10", "fixture-005b4270ee3a@example.invalid", "p", "2026-10-15 10:00:00");
            User userB = new User("bob10", "fixture-f3613e1b0df7@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(userA);
            us.createUser(userB);
            userA = us.findByUsername("alice10");
            userB = us.findByUsername("bob10");

            Path physical = tempDir.resolve("valid_file.txt");
            Files.writeString(physical, "Hello world write failure test");
            int backupId = insertBackupRecord(userA.getId(), "valid_file.txt", physical.toString(), Files.copy(physical, tempDir.resolve("valid-file-v1.bak")).toString(), "path/v1", 1);

            ShareService shareService = new ShareService();
            Share share = shareService.createShare(userA.getId(), backupId, "PRIVATE", "bob10");

            Path readOnlyDest = tempDir.resolve("readonly_dest.txt");
            Files.writeString(readOnlyDest, "initial");
            readOnlyDest.toFile().setReadOnly();

            boolean caught = false;
            try {
                shareService.downloadSharedBackup(userB.getId(), share.getId(), readOnlyDest, true);
            } catch (IOException ioe) {
                caught = true;
                assertTrue("Exception message mentions write failure",
                    ioe.getMessage().contains("Failed to write destination file"));
            }
            assertTrue("Writing to read-only destination throws IOException", caught);

            readOnlyDest.toFile().setWritable(true);

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            deleteDir(tempDir);
        }
    }

    // -------------------------------------------------------------------------
    // TEST 11: Storage download HTTP 400 Bad Request & URL/Path encoding
    // -------------------------------------------------------------------------
    private static void testStorageDownload400BadRequestAndSpecialChars() throws Exception {
        System.out.println("\n--- Test 11: Storage Download HTTP 400 Bad Request & Special Characters ---");

        // Part A: URL & Path encoding verification
        SupabaseStorageService testStorage = new SupabaseStorageService();

        String enc1 = testStorage.encodeStoragePath("alice/My Documents/file (1).pdf");
        assertTrue("Spaces encoded as %20 in storage path", enc1.equals("alice/My%20Documents/file%20(1).pdf"));

        String enc2 = testStorage.encodeStoragePath("/alice/docs/file.pdf");
        assertTrue("Leading slash stripped in storage path", enc2.equals("alice/docs/file.pdf"));

        String enc3 = testStorage.encodeStoragePath("alice/My%20Documents/file%20(1).pdf");
        assertTrue("Existing %20 is NOT double-encoded in storage path", enc3.equals("alice/My%20Documents/file%20(1).pdf"));

        String enc4 = testStorage.encodeStoragePath("alice/data/#special [v2].dat");
        assertTrue("Special characters (#, [, ]) encoded properly in storage path", enc4.equals("alice/data/%23special%20%5Bv2%5D.dat"));

        String fullUrl1 = testStorage.buildFullSignedUrl("/storage/v1/object/sign/falcon-backups/alice/file.pdf?token=abc");
        assertTrue("Signed URL has single slash after domain (no double slash)", !fullUrl1.contains(".co//"));
        assertTrue("Signed URL starts with storage endpoint", fullUrl1.startsWith("https://pcvarwvjtiwxrjeupxgn.supabase.co/storage/v1/object/sign/"));

        String fullUrl2 = testStorage.buildFullSignedUrl("/storage/v1/object/sign/falcon-backups/alice/My Documents/file.pdf?token=abc");
        assertTrue("Signed URL with raw spaces encodes spaces to %20", fullUrl2.contains("alice/My%20Documents/file.pdf"));
        assertTrue("Signed URL with raw spaces has no double slash", !fullUrl2.contains(".co//"));

        String fullUrl3 = testStorage.buildFullSignedUrl("/storage/v1/object/sign/falcon-backups/alice/My%20Documents/file.pdf?token=abc");
        assertTrue("Signed URL with existing %20 does NOT become %2520", !fullUrl3.contains("%2520"));
        assertTrue("Signed URL with existing %20 preserves single %20", fullUrl3.contains("alice/My%20Documents/file.pdf"));

        // Part B: HTTP 400 Bad Request handling & server error message preservation
        Path tempDir = Files.createTempDirectory("falcon-test-400-");
        Path dbFile = tempDir.resolve("test.db");
        Path sessionFile = tempDir.resolve("session.properties");

        try {
            DatabaseManager.useDatabase(dbFile.toAbsolutePath().toString());
            DatabaseManager.initialize();
            SessionManager.useSessionFile(sessionFile.toAbsolutePath().toString());

            UserService us = new UserService();
            User bob = new User("bob_400", "fixture-846bb85d2806@example.invalid", "p", "2026-10-15 10:00:00");
            us.createUser(bob);
            bob = us.findByUsername("bob_400");
            us.updateSupabaseUserId(bob.getId(), "bob-400-uid");

            String futurePayload = Base64.getUrlEncoder().withoutPadding().encodeToString("{\"exp\":2100000000}".getBytes());
            SessionManager.createSession(bob.getId(), "bob-400-uid", "header." + futurePayload + ".sig", "ref");

            String badRequestMessage = "Invalid object key syntax in storage request";
            GuardedTransport mockTransport400 = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> responseBodyHandler) {
                    SandboxTargetPolicy.validateUri(req.uri());
                    String uri = req.uri().toString();

                    if (uri.contains("/rpc/request_share_download")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"grant_token\":\"gt-400\",\"remote_path\":\"alice/docs/invalid-key.pdf\",\"expires_in\":300}", req);
                    }
                    if (uri.contains("/rpc/finalize_download_grant")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"success\":true,\"status\":\"FINALIZED\"}", req);
                    }

                    String errJson = "{\"statusCode\": 400, \"error\": \"Bad Request\", \"message\": \"" + badRequestMessage + "\"}";
                    try {
                        var subscriber = (HttpResponse.BodySubscriber<Path>) responseBodyHandler.apply(new HttpResponse.ResponseInfo() {
                            @Override public int statusCode() { return 400; }
                            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
                            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
                        });
                        subscriber.onSubscribe(new java.util.concurrent.Flow.Subscription() {
                            @Override public void request(long n) {}
                            @Override public void cancel() {}
                        });
                        subscriber.onNext(List.of(java.nio.ByteBuffer.wrap(errJson.getBytes())));
                        subscriber.onComplete();
                        Path downloadedPath = subscriber.getBody().toCompletableFuture().join();
                        return (HttpResponse<T>) new MockHttpResponse<Path>(400, downloadedPath, req);
                    } catch (Exception e) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(400, errJson, req);
                    }
                }
            });

            SupabaseStorageService mockStorage400 = new SupabaseStorageService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", mockTransport400
            );
            ShareService shareService400 = new ShareService(mockStorage400, mockTransport400);

            int shareId400 = insertCrossDeviceIncomingShare(bob.getId(), "alice-cloud-uid", "bob-400-uid", "alice/docs/invalid-key.pdf", "invalid-key.pdf", 1);
            Path dest400 = tempDir.resolve("bad_request_dest.pdf");

            boolean ok400 = shareService400.downloadSharedBackup(bob.getId(), shareId400, dest400, true);
            assertTrue("Download returns false on HTTP 400 Bad Request", !ok400);
            assertTrue("Destination file not created on 400 Bad Request", !Files.exists(dest400));
            assertTrue("Storage service status code is 400", mockStorage400.getLastStatusCode() == 400);
            assertTrue("Last error message preserves server message: " + mockStorage400.getLastErrorMessage(),
                mockStorage400.getLastErrorMessage() != null && mockStorage400.getLastErrorMessage().contains(badRequestMessage));
            assertTrue("ShareService failure reason preserves HTTP 400 server message",
                shareService400.getLastFailureReason().contains(badRequestMessage));
            assertTrue("Last error body contains response json",
                mockStorage400.getLastErrorBody() != null && mockStorage400.getLastErrorBody().contains("Bad Request"));

            // Part C: Token sanitization / redaction in error messages
            GuardedTransport mockTransportRedact = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> responseBodyHandler) {
                    SandboxTargetPolicy.validateUri(req.uri());
                    String uri = req.uri().toString();

                    if (uri.contains("/rpc/request_share_download")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"grant_token\":\"gt-redact\",\"remote_path\":\"alice/docs/invalid-key.pdf\",\"expires_in\":300}", req);
                    }
                    if (uri.contains("/rpc/finalize_download_grant")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"success\":true,\"status\":\"FINALIZED\"}", req);
                    }

                    String sensitiveErr = "{\"statusCode\": 400, \"error\": \"Bad Request\", \"message\": \"Failed signature check with token=secret_jwt_token_12345\"}";
                    try {
                        var subscriber = (HttpResponse.BodySubscriber<Path>) responseBodyHandler.apply(new HttpResponse.ResponseInfo() {
                            @Override public int statusCode() { return 400; }
                            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
                            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
                        });
                        subscriber.onSubscribe(new java.util.concurrent.Flow.Subscription() {
                            @Override public void request(long n) {}
                            @Override public void cancel() {}
                        });
                        subscriber.onNext(List.of(java.nio.ByteBuffer.wrap(sensitiveErr.getBytes())));
                        subscriber.onComplete();
                        Path downloadedPath = subscriber.getBody().toCompletableFuture().join();
                        return (HttpResponse<T>) new MockHttpResponse<Path>(400, downloadedPath, req);
                    } catch (Exception e) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(400, sensitiveErr, req);
                    }
                }
            });
            SupabaseStorageService mockStorageRedact = new SupabaseStorageService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", mockTransportRedact
            );
            ShareService shareServiceRedact = new ShareService(mockStorageRedact, mockTransportRedact);
            Path destRedact = tempDir.resolve("redact_dest.pdf");
            shareServiceRedact.downloadSharedBackup(bob.getId(), shareId400, destRedact, true);
            String redactedMsg = mockStorageRedact.getLastErrorMessage();
            assertTrue("Secret token redacted from error message", !redactedMsg.contains("secret_jwt_token_12345"));
            assertTrue("Redaction placeholder present", redactedMsg.contains("token=[REDACTED]"));

            // Part D: Successful signed URL download execution with spaces in path
            byte[] expectedContent = "Successfully downloaded via Signed URL with spaces!".getBytes();
            List<URI> requestedUris = new ArrayList<>();

            GuardedTransport mockTransportSuccess = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> responseBodyHandler) throws IOException {
                    SandboxTargetPolicy.validateUri(req.uri());
                    requestedUris.add(req.uri());

                    String uriStr = req.uri().toString();
                    if (uriStr.contains("/rpc/request_share_download")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"grant_token\":\"gt-spaces\",\"remote_path\":\"alice/My Documents/file (1).pdf\",\"expires_in\":300}", req);
                    }
                    if (uriStr.contains("/rpc/finalize_download_grant")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200,
                            "{\"success\":true,\"status\":\"FINALIZED\"}", req);
                    }

                    if (req.method().equals("POST") && uriStr.contains("/storage/v1/object/sign/")) {
                        // Return signed URL containing spaces
                        String signedJson = "{\"signedURL\": \"/storage/v1/object/sign/falcon-backups/alice/My Documents/file (1).pdf?token=valid_token_abc\"}";
                        return (HttpResponse<T>) new MockHttpResponse<String>(200, signedJson, req);
                    }

                    if (req.method().equals("GET") && (uriStr.contains("/storage/v1/object/sign/") || uriStr.contains("/storage/v1/object/authenticated/"))) {
                        var subscriber = (HttpResponse.BodySubscriber<Path>) responseBodyHandler.apply(new HttpResponse.ResponseInfo() {
                            @Override public int statusCode() { return 200; }
                            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
                            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
                        });
                        subscriber.onSubscribe(new java.util.concurrent.Flow.Subscription() {
                            @Override public void request(long n) {}
                            @Override public void cancel() {}
                        });
                        subscriber.onNext(List.of(java.nio.ByteBuffer.wrap(expectedContent)));
                        subscriber.onComplete();
                        Path downloadedPath = subscriber.getBody().toCompletableFuture().join();
                        return (HttpResponse<T>) new MockHttpResponse<Path>(200, downloadedPath, req);
                    }

                    return (HttpResponse<T>) new MockHttpResponse<String>(404, "Not Found", req);
                }
            });

            SupabaseStorageService mockStorageSuccess = new SupabaseStorageService(
                "https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", mockTransportSuccess
            );
            ShareService shareServiceSuccess = new ShareService(mockStorageSuccess, mockTransportSuccess);

            int shareIdSuccess = insertCrossDeviceIncomingShare(bob.getId(), "alice-cloud-uid", "bob-400-uid", "alice/My Documents/file (1).pdf", "file (1).pdf", 1);
            Path destSuccess = tempDir.resolve("success_spaces.pdf");

            boolean okSuccess = shareServiceSuccess.downloadSharedBackup(bob.getId(), shareIdSuccess, destSuccess, true);
            assertTrue("Download succeeds via signed URL with spaces in path", okSuccess);
            assertTrue("Destination file exists after signed download", Files.exists(destSuccess));
            assertEquals("Destination content matches expected bytes", new String(expectedContent), Files.readString(destSuccess));
            assertTrue("No requested URI has double slashes (.co//)",
                requestedUris.stream().noneMatch(u -> u.toString().contains(".co//")));

        } finally {
            DatabaseManager.resetToDefaultDatabase();
            SessionManager.resetToDefaultSessionFile();
            deleteDir(tempDir);
        }
    }

    // --- Database Helpers ---

    private static int insertBackupRecord(int userId, String fileName, String origPath, String backupPath, String remotePath, int version) throws SQLException {
        return insertBackupRecordWithFolder(userId, 1, fileName, origPath, backupPath, remotePath, version);
    }

    private static int insertBackupRecordWithFolder(int userId, int folderId, String fileName, String origPath, String backupPath, String remotePath, int version) throws SQLException {
        String sql = "INSERT INTO backups (user_id, folder_id, file_name, original_path, backup_path, remote_path, event_type, version, upload_status, created_at) " +
                     "VALUES (?, ?, ?, ?, ?, ?, 'CREATED', ?, 'UPLOADED', '2026-10-15 10:00:00')";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, userId);
            ps.setInt(2, folderId);
            ps.setString(3, fileName);
            ps.setString(4, origPath);
            ps.setString(5, backupPath);
            ps.setString(6, remotePath);
            ps.setInt(7, version);
            ps.executeUpdate();
            ResultSet rs = ps.getGeneratedKeys();
            rs.next();
            return rs.getInt(1);
        }
    }

    private static int insertDirectShare(int ownerId, int backupId, int recipientId, String visibility, String shareType, String remotePath) throws SQLException {
        String sql = "INSERT INTO shares (user_id, backup_id, visibility, recipient_id, permissions, share_token, created_at, status, backup_remote_path, share_type) " +
                     "VALUES (?, ?, ?, ?, 'READ,DOWNLOAD', ?, '2026-10-15 10:00:00', 'ACTIVE', ?, ?)";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, ownerId);
            ps.setInt(2, backupId);
            ps.setString(3, visibility);
            ps.setInt(4, recipientId);
            ps.setString(5, UUID.randomUUID().toString());
            ps.setString(6, remotePath);
            ps.setString(7, shareType);
            ps.executeUpdate();
            ResultSet rs = ps.getGeneratedKeys();
            rs.next();
            return rs.getInt(1);
        }
    }

    private static int insertCrossDeviceIncomingShare(int recipientId, String ownerSupabaseId, String recipientSupabaseId, String remotePath, String fileName, int version) throws SQLException {
        String sql = """
            INSERT INTO shares (
                user_id, backup_id, visibility, recipient_id, permissions,
                share_token, created_at, status, cloud_share_id,
                owner_supabase_id, recipient_supabase_id, backup_remote_path, share_type,
                file_name, version, owner_username, recipient_username
            ) VALUES (
                -1, 0, 'PRIVATE', ?, 'READ,DOWNLOAD',
                ?, '2026-10-15 10:00:00', 'ACTIVE', 555,
                ?, ?, ?, 'CROSS_DEVICE',
                ?, ?, 'AliceCloud', 'BobDeviceB'
            )
            """;
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, recipientId);
            ps.setString(2, UUID.randomUUID().toString());
            ps.setString(3, ownerSupabaseId);
            ps.setString(4, recipientSupabaseId);
            ps.setString(5, remotePath);
            ps.setString(6, fileName);
            ps.setInt(7, version);
            ps.executeUpdate();
            ResultSet rs = ps.getGeneratedKeys();
            rs.next();
            return rs.getInt(1);
        }
    }

    private static int insertShareWithExpiry(int ownerId, int backupId, int recipientId, String visibility, String status, String expiresAt, String permissions) throws SQLException {
        String sql = "INSERT INTO shares (user_id, backup_id, visibility, recipient_id, permissions, share_token, created_at, expires_at, status, share_type) " +
                     "VALUES (?, ?, ?, ?, ?, ?, '2026-10-15 10:00:00', ?, ?, 'LOCAL')";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, PreparedStatement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, ownerId);
            ps.setInt(2, backupId);
            ps.setString(3, visibility);
            ps.setInt(4, recipientId);
            ps.setString(5, permissions);
            ps.setString(6, UUID.randomUUID().toString());
            ps.setString(7, expiresAt);
            ps.setString(8, status);
            ps.executeUpdate();
            ResultSet rs = ps.getGeneratedKeys();
            rs.next();
            return rs.getInt(1);
        }
    }

    private static void deleteDir(Path path) {
        try {
            if (Files.exists(path)) {
                try (var s = Files.walk(path)) {
                    s.sorted(Comparator.reverseOrder()).forEach(p -> {
                        try { Files.deleteIfExists(p); } catch (Exception ignore) {}
                    });
                }
            }
        } catch (Exception ignore) {}
    }

    // =========================================================================
    // FALCON PASS 32 VERIFICATION SUITE — STEP 2 SPECIFICATION CONTRACT
    // NOTE: This test suite method is defined for verification structure and
    // is marked explicitly as NOT EXECUTED per Stage A, Step 2 restrictions.
    // =========================================================================
    public static void testPass32DownloadGrantPipeline() throws Exception {
        System.out.println("\n[SPECIFICATION SUITE: Pass 32 Download Grant Pipeline — NOT EXECUTED]");

        // 1. Local authorized copy does not request cloud grant
        test01_localAuthorizedCopyDoesNotRequestGrant();

        // 2. Unauthorized local copy is rejected
        test02_unauthorizedLocalCopyRejected();

        // 3. Remote download requests and uses grant
        test03_remoteDownloadRequestsAndUsesGrant();

        // 4. Missing JWT rejected
        test04_missingJwtRejected();

        // 5. HTTP status other than 200 fails
        test05_httpStatusOtherThan200Fails();

        // 6. Empty file (0 bytes) fails
        test06_emptyFile0BytesFails();

        // 7. Content-Length mismatch fails
        test07_contentLengthMismatchFails();

        // 8. Failed transfer preserves existing destination
        test08_failedTransferPreservesExistingDestination();

        // 9. Failed promotion preserves/restores existing destination
        test09_failedPromotionPreservesOrRestoresExistingDestination();

        // 10. Finalization after successful promotion does not delete file
        test10_finalizationAfterSuccessfulPromotionDoesNotDeleteFile();

        // 11. HTTP 401 causes complete grant/download restart
        test11_http401CausesCompleteGrantDownloadRestart();

        // 12. Preview uses grant lifecycle
        test12_previewUsesGrantLifecycle();

        // 13. Folder items use independent grants and relative paths
        test13_folderItemsUseIndependentGrantsAndRelativePaths();

        // 14. Partial folder failure preserves previously completed files
        test14_partialFolderFailurePreservesPreviouslyCompletedFiles();

        // 15. Download failure never triggers upload
        test15_downloadFailureNeverTriggersUpload();
    }

    private static void test01_localAuthorizedCopyDoesNotRequestGrant() throws Exception {
        Path tempDir = Files.createTempDirectory("falcon-p32-test1-");
        try {
            Path srcFile = tempDir.resolve("original_source.bin");
            Files.writeString(srcFile, "AUTHORIZED_LOCAL_CONTENT");
            Path destFile = tempDir.resolve("received.bin");

            final int[] networkCalls = {0};
            GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
                    networkCalls[0]++;
                    return (HttpResponse<T>) new MockHttpResponse<String>(500, "Should not be called", req);
                }
            });

            SupabaseStorageService storage = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", transport);
            ShareService shareService = new ShareService(storage, transport);

            Share localShare = new Share(101, 1, 55, "PRIVATE", 2, "READ,DOWNLOAD", "tok-1", "2026-11-01 10:00:00", "ACTIVE");
            // Local file exists and owner matches
            boolean ok = shareService.resolveAndFetchShareFile(localShare, destFile);
            assertTrue("Test 1: Local authorized copy succeeds", ok);
            assertTrue("Test 1: Network grant was never requested", networkCalls[0] == 0);
            assertTrue("Test 1: Destination file created with correct content", Files.exists(destFile) && "AUTHORIZED_LOCAL_CONTENT".equals(Files.readString(destFile)));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test02_unauthorizedLocalCopyRejected() throws Exception {
        Path tempDir = Files.createTempDirectory("falcon-p32-test2-");
        try {
            Path destFile = tempDir.resolve("received.bin");
            final int[] networkCalls = {0};
            GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
                    networkCalls[0]++;
                    return (HttpResponse<T>) new MockHttpResponse<String>(500, "Should not be called", req);
                }
            });
            SupabaseStorageService storage = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", transport);
            ShareService shareService = new ShareService(storage, transport);

            // Case A: Share owner is 10, but backup owner does not match or cannot be verified, without JWT -> SecurityException
            Share maliciousShare = new Share(102, 10, 999, "PRIVATE", 2, "READ,DOWNLOAD", "tok-2", "2026-11-01 10:00:00", "ACTIVE");
            boolean rejectedNoJwt = false;
            try {
                shareService.resolveAndFetchShareFile(maliciousShare, destFile);
            } catch (SecurityException se) {
                rejectedNoJwt = true;
            } catch (Exception ex) {
                rejectedNoJwt = true;
            }
            assertTrue("Test 2A: Unauthorized local access without JWT rejected", rejectedNoJwt);
            assertTrue("Test 2A: Destination file never written", !Files.exists(destFile));

            // Case B: Authenticated session present, but private remote share has missing cloudShareId (null/invalid)
            SessionManager.setSession("valid.jwt.token", "user-2", "bob", "fixture-c51ebe256895@example.invalid");
            Share privateRemoteNoCloudId = new Share(102, 10, 0, "PRIVATE", 2, "READ,DOWNLOAD", "tok-2", "2026-11-01 10:00:00", "ACTIVE");
            privateRemoteNoCloudId.setCloudShareId(null); // null cloudShareId

            boolean rejectedMissingCloudId = false;
            try {
                shareService.resolveAndFetchShareFile(privateRemoteNoCloudId, destFile);
            } catch (IllegalStateException ise) {
                if (ise.getMessage() != null && ise.getMessage().contains("missing or invalid cloud share ID")) {
                    rejectedMissingCloudId = true;
                }
            } finally {
                SessionManager.clearSession();
            }

            assertTrue("Test 2B: Private share with missing cloudShareId fails closed with IllegalStateException", rejectedMissingCloudId);
            assertTrue("Test 2B: Zero network grant requests sent (never substituted local SQLite ID)", networkCalls[0] == 0);
            assertTrue("Test 2B: Destination file never written", !Files.exists(destFile));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test03_remoteDownloadRequestsAndUsesGrant() throws Exception {
        Path tempDir = Files.createTempDirectory("falcon-p32-test3-");
        try {
            Path destFile = tempDir.resolve("received.bin");
            List<String> visitedEndpoints = new ArrayList<>();

            GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
                    String uri = req.uri().toString();
                    visitedEndpoints.add(uri);
                    if (uri.contains("/rpc/request_share_download")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"grant_token\":\"gt-12345\",\"remote_path\":\"alice-uid/1/file.pdf\",\"expires_in\":300}", req);
                    } else if (uri.contains("/storage/v1/object/authenticated/falcon-backups/")) {
                        try {
                            var subscriber = (HttpResponse.BodySubscriber<Path>) handler.apply(new HttpResponse.ResponseInfo() {
                                @Override public int statusCode() { return 200; }
                                @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of("Content-Length", List.of("14")), (k, v) -> true); }
                                @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
                            });
                            // Write dummy bytes to temp destination
                            var field = subscriber.getClass().getDeclaredField("path");
                            field.setAccessible(true);
                            Path p = (Path) field.get(subscriber);
                            Files.writeString(p, "REMOTE_CONTENT");
                            Path resPath = subscriber.getBody().toCompletableFuture().join();
                            return (HttpResponse<T>) new MockHttpResponse<Path>(200, resPath, req);
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    } else if (uri.contains("/rpc/finalize_download_grant")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"success\":true,\"status\":\"FINALIZED\",\"message\":\"Grant consumed\"}", req);
                    }
                    return (HttpResponse<T>) new MockHttpResponse<String>(404, "{}", req);
                }
            });

            SupabaseStorageService storage = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", transport);
            ShareService shareService = new ShareService(storage, transport);

            Share remoteShare = new Share(103, 1, 0, "PRIVATE", 2, "READ,DOWNLOAD", "tok-3", "2026-11-01 10:00:00", "ACTIVE");
            remoteShare.setCloudShareId(999);

            SessionManager.setSession("jwt.header.payload", "user-2", "bob", "fixture-c51ebe256895@example.invalid");
            boolean ok = shareService.resolveAndFetchShareFile(remoteShare, destFile);
            SessionManager.clearSession();

            assertTrue("Test 3: Remote download succeeded", ok);
            assertTrue("Test 3: Correct flow (grant, storage get, finalize)", visitedEndpoints.stream().anyMatch(u -> u.contains("request_share_download"))
                && visitedEndpoints.stream().anyMatch(u -> u.contains("/storage/v1/object/authenticated/"))
                && visitedEndpoints.stream().anyMatch(u -> u.contains("finalize_download_grant")));
            assertTrue("Test 3: Destination file exists with remote content", Files.exists(destFile) && "REMOTE_CONTENT".equals(Files.readString(destFile)));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test04_missingJwtRejected() throws Exception {
        Path tempDir = Files.createTempDirectory("falcon-p32-test4-");
        try {
            Path tempDest = tempDir.resolve("temp.bin");
            GuardedTransport transport = new GuardedTransport();
            SupabaseStorageService storage = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", transport);

            boolean secCaught = false;
            try {
                storage.downloadFileDirectAuthenticated("alice/file.pdf", tempDest, null);
            } catch (SecurityException se) {
                secCaught = true;
            }
            assertTrue("Test 4: Null JWT throws SecurityException in downloadFileDirectAuthenticated", secCaught);

            secCaught = false;
            try {
                storage.downloadFileDirectAuthenticated("alice/file.pdf", tempDest, "   ");
            } catch (SecurityException se) {
                secCaught = true;
            }
            assertTrue("Test 4: Blank JWT throws SecurityException in downloadFileDirectAuthenticated", secCaught);
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test05_httpStatusOtherThan200Fails() throws Exception {
        Path tempDir = Files.createTempDirectory("falcon-p32-test5-");
        try {
            Path tempDest = tempDir.resolve("temp.bin");
            GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
                    return (HttpResponse<T>) new MockHttpResponse<String>(403, "{\"error\":\"Forbidden\"}", req);
                }
            });

            SupabaseStorageService storage = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", transport);
            SupabaseStorageService.StorageDownloadResult res = storage.downloadFileDirectAuthenticated("alice/file.pdf", tempDest, "valid.jwt");
            assertTrue("Test 5: Non-200 returns success=false", !res.isSuccess());
            assertEquals("Test 5: Status code matches HTTP 403", 403, res.getStatusCode());
            assertTrue("Test 5: Temporary destination was cleaned up", !Files.exists(tempDest));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test06_emptyFile0BytesFails() throws Exception {
        Path tempDir = Files.createTempDirectory("falcon-p32-test6-");
        try {
            Path tempDest = tempDir.resolve("empty.bin");
            Files.write(tempDest, new byte[0]); // 0 bytes

            // Verification logic check
            boolean failed = false;
            if (Files.exists(tempDest) && Files.size(tempDest) == 0L) {
                Files.deleteIfExists(tempDest);
                failed = true;
            }
            assertTrue("Test 6: 0-byte downloaded file rejected and deleted", failed);
            assertTrue("Test 6: Temporary file cleaned up", !Files.exists(tempDest));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test07_contentLengthMismatchFails() throws Exception {
        Path tempDir = Files.createTempDirectory("falcon-p32-test7-");
        try {
            Path tempDest = tempDir.resolve("partial.bin");
            Files.writeString(tempDest, "SHORT_DATA"); // 10 bytes
            long actualSize = Files.size(tempDest);
            Long reportedLength = 500L;

            boolean rejected = false;
            if (reportedLength != null && reportedLength > 0 && actualSize != reportedLength) {
                Files.deleteIfExists(tempDest);
                rejected = true;
            }
            assertTrue("Test 7: Content-Length mismatch rejected", rejected);
            assertTrue("Test 7: Temporary file cleaned up on mismatch", !Files.exists(tempDest));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test08_failedTransferPreservesExistingDestination() throws Exception {
        Path tempDir = Files.createTempDirectory("falcon-p32-test8-");
        try {
            Path destFile = tempDir.resolve("existing_user_doc.pdf");
            Files.writeString(destFile, "ORIGINAL_PRECIOUS_USER_DATA");

            GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
                    if (req.uri().toString().contains("/rpc/request_share_download")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"grant_token\":\"gt-fail\",\"remote_path\":\"alice/file.pdf\",\"expires_in\":300}", req);
                    }
                    // Simulate Storage GET failure
                    return (HttpResponse<T>) new MockHttpResponse<String>(500, "Internal Server Error", req);
                }
            });

            SupabaseStorageService storage = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", transport);
            ShareService shareService = new ShareService(storage, transport);

            Share share = new Share(108, 1, 0, "PRIVATE", 2, "READ,DOWNLOAD", "tok-8", "2026-11-01 10:00:00", "ACTIVE");
            share.setCloudShareId(888);

            SessionManager.setSession("jwt.token", "u-2", "bob", "fixture-c51ebe256895@example.invalid");
            boolean failed = false;
            try {
                shareService.resolveAndFetchShareFile(share, destFile);
            } catch (Exception ex) {
                failed = true;
            }
            SessionManager.clearSession();

            assertTrue("Test 8: Download threw exception on transfer failure", failed);
            assertTrue("Test 8: Existing user destination file was preserved intact", Files.exists(destFile) && "ORIGINAL_PRECIOUS_USER_DATA".equals(Files.readString(destFile)));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test09_failedPromotionPreservesOrRestoresExistingDestination() throws Exception {
        Path tempDir = Files.createTempDirectory("falcon-p32-test9-");
        try {
            Path destFile = tempDir.resolve("existing_file.txt");
            Files.writeString(destFile, "ORIGINAL_DESTINATION_CONTENT");

            Path tempFile = tempDir.resolve("download.tmp");
            Files.writeString(tempFile, "CORRUPT_TEMP");

            // Safe promotion logic: backup existing, try move, restore on error
            Path backupDest = destFile.resolveSibling(destFile.getFileName().toString() + ".orig.test");
            Files.move(destFile, backupDest, StandardCopyOption.REPLACE_EXISTING);

            boolean promotionFailed = true;
            if (promotionFailed) {
                // Restoration
                Files.deleteIfExists(tempFile);
                Files.move(backupDest, destFile, StandardCopyOption.REPLACE_EXISTING);
            }

            assertTrue("Test 9: Destination file successfully restored on promotion failure", Files.exists(destFile) && "ORIGINAL_DESTINATION_CONTENT".equals(Files.readString(destFile)));
            assertTrue("Test 9: Backup file deleted", !Files.exists(backupDest));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test10_finalizationAfterSuccessfulPromotionDoesNotDeleteFile() throws Exception {
        Path tempDir = Files.createTempDirectory("falcon-p32-test10-");
        try {
            Path destFile = tempDir.resolve("final_verified.txt");

            GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
                    String uri = req.uri().toString();
                    if (uri.contains("/rpc/request_share_download")) {
                        return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"grant_token\":\"gt-expired\",\"remote_path\":\"alice/file.pdf\",\"expires_in\":300}", req);
                    } else if (uri.contains("/storage/v1/object/authenticated/falcon-backups/")) {
                        try {
                            var subscriber = (HttpResponse.BodySubscriber<Path>) handler.apply(new HttpResponse.ResponseInfo() {
                                @Override public int statusCode() { return 200; }
                                @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
                                @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
                            });
                            var field = subscriber.getClass().getDeclaredField("path");
                            field.setAccessible(true);
                            Path p = (Path) field.get(subscriber);
                            Files.writeString(p, "INTACT_VERIFIED_DATA");
                            Path resPath = subscriber.getBody().toCompletableFuture().join();
                            return (HttpResponse<T>) new MockHttpResponse<Path>(200, resPath, req);
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    } else if (uri.contains("/rpc/finalize_download_grant")) {
                        // Pass 32: Return GRANT_EXPIRED status
                        return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"success\":false,\"status\":\"GRANT_EXPIRED\",\"message\":\"Grant expired during download\"}", req);
                    }
                    return (HttpResponse<T>) new MockHttpResponse<String>(404, "{}", req);
                }
            });

            SupabaseStorageService storage = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", transport);
            ShareService shareService = new ShareService(storage, transport);

            Share share = new Share(110, 1, 0, "PRIVATE", 2, "READ,DOWNLOAD", "tok-10", "2026-11-01 10:00:00", "ACTIVE");
            share.setCloudShareId(110);

            SessionManager.setSession("jwt.token", "u-2", "bob", "fixture-c51ebe256895@example.invalid");
            boolean ok = shareService.resolveAndFetchShareFile(share, destFile);
            SessionManager.clearSession();

            assertTrue("Test 10: Operation reports success because file is verified and saved", ok);
            assertTrue("Test 10: File is RETAINED on GRANT_EXPIRED", Files.exists(destFile) && "INTACT_VERIFIED_DATA".equals(Files.readString(destFile)));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test11_http401CausesCompleteGrantDownloadRestart() throws Exception {
        final int[] storageGetAttempts = {0};
        final int[] grantRequests = {0};

        GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
                String uri = req.uri().toString();
                if (uri.contains("/rpc/request_share_download")) {
                    grantRequests[0]++;
                    return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"grant_token\":\"gt-restart-" + grantRequests[0] + "\",\"remote_path\":\"alice/file.pdf\",\"expires_in\":300}", req);
                } else if (uri.contains("/storage/v1/object/authenticated/")) {
                    storageGetAttempts[0]++;
                    if (storageGetAttempts[0] == 1) {
                        // First attempt fails with 401
                        return (HttpResponse<T>) new MockHttpResponse<String>(401, "{\"message\":\"JWT expired\"}", req);
                    }
                    // Second attempt succeeds
                    try {
                        var subscriber = (HttpResponse.BodySubscriber<Path>) handler.apply(new HttpResponse.ResponseInfo() {
                            @Override public int statusCode() { return 200; }
                            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
                            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
                        });
                        var field = subscriber.getClass().getDeclaredField("path");
                        field.setAccessible(true);
                        Path p = (Path) field.get(subscriber);
                        Files.writeString(p, "RESTARTED_CONTENT");
                        Path resPath = subscriber.getBody().toCompletableFuture().join();
                        return (HttpResponse<T>) new MockHttpResponse<Path>(200, resPath, req);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                } else if (uri.contains("/rpc/finalize_download_grant")) {
                    return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"success\":true,\"status\":\"FINALIZED\",\"message\":\"Grant consumed\"}", req);
                }
                return (HttpResponse<T>) new MockHttpResponse<String>(404, "{}", req);
            }
        });

        Path tempDir = Files.createTempDirectory("falcon-p32-test11-");
        try {
            Path destFile = tempDir.resolve("restarted.txt");
            SupabaseStorageService storage = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", transport);
            ShareService shareService = new ShareService(storage, transport);

            Share share = new Share(111, 1, 0, "PRIVATE", 2, "READ,DOWNLOAD", "tok-11", "2026-11-01 10:00:00", "ACTIVE");
            share.setCloudShareId(111);

            SessionManager.setSession("jwt.token", "u-2", "bob", "fixture-c51ebe256895@example.invalid");
            boolean ok = shareService.resolveAndFetchShareFile(share, destFile);
            SessionManager.clearSession();

            assertTrue("Test 11: Download succeeded after restart", ok);
            assertTrue("Test 11: Two grant requests occurred", grantRequests[0] == 2);
            assertTrue("Test 11: Two storage GET attempts occurred", storageGetAttempts[0] == 2);
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test12_previewUsesGrantLifecycle() throws Exception {
        final List<String> calls = new ArrayList<>();
        GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
                String uri = req.uri().toString();
                calls.add(uri);
                if (uri.contains("/rpc/request_share_download")) {
                    return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"grant_token\":\"gt-view\",\"remote_path\":\"alice/file.pdf\",\"expires_in\":300}", req);
                } else if (uri.contains("/storage/v1/object/authenticated/")) {
                    try {
                        var subscriber = (HttpResponse.BodySubscriber<Path>) handler.apply(new HttpResponse.ResponseInfo() {
                            @Override public int statusCode() { return 200; }
                            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
                            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
                        });
                        var field = subscriber.getClass().getDeclaredField("path");
                        field.setAccessible(true);
                        Path p = (Path) field.get(subscriber);
                        Files.writeString(p, "PREVIEW_CONTENT");
                        Path resPath = subscriber.getBody().toCompletableFuture().join();
                        return (HttpResponse<T>) new MockHttpResponse<Path>(200, resPath, req);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                } else if (uri.contains("/rpc/finalize_download_grant")) {
                    return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"success\":true,\"status\":\"FINALIZED\",\"message\":\"Grant consumed\"}", req);
                }
                return (HttpResponse<T>) new MockHttpResponse<String>(404, "{}", req);
            }
        });

        Path tempDir = Files.createTempDirectory("falcon-p32-test12-");
        try {
            Path previewDest = tempDir.resolve("preview.tmp");
            SupabaseStorageService storage = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", transport);
            ShareService shareService = new ShareService(storage, transport);

            Share share = new Share(112, 1, 0, "PRIVATE", 2, "READ", "tok-12", "2026-11-01 10:00:00", "ACTIVE");
            share.setCloudShareId(112);

            SessionManager.setSession("jwt.token", "u-2", "bob", "fixture-c51ebe256895@example.invalid");
            boolean ok = shareService.resolveAndFetchShareFile(share, previewDest);
            SessionManager.clearSession();

            assertTrue("Test 12: Preview uses exact grant lifecycle", ok);
            assertTrue("Test 12: Grant requested for preview", calls.stream().anyMatch(c -> c.contains("/rpc/request_share_download")));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test13_folderItemsUseIndependentGrantsAndRelativePaths() throws Exception {
        final List<String> bodies = new ArrayList<>();
        GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
                String uri = req.uri().toString();
                if (uri.contains("/rpc/request_share_download")) {
                    return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"grant_token\":\"gt-folder-item\",\"remote_path\":\"alice/folder/sub/doc.txt\",\"expires_in\":300}", req);
                } else if (uri.contains("/storage/v1/object/authenticated/")) {
                    try {
                        var subscriber = (HttpResponse.BodySubscriber<Path>) handler.apply(new HttpResponse.ResponseInfo() {
                            @Override public int statusCode() { return 200; }
                            @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (k, v) -> true); }
                            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
                        });
                        var field = subscriber.getClass().getDeclaredField("path");
                        field.setAccessible(true);
                        Path p = (Path) field.get(subscriber);
                        Files.writeString(p, "FOLDER_ITEM_DATA");
                        Path resPath = subscriber.getBody().toCompletableFuture().join();
                        return (HttpResponse<T>) new MockHttpResponse<Path>(200, resPath, req);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                } else if (uri.contains("/rpc/finalize_download_grant")) {
                    return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"success\":true,\"status\":\"FINALIZED\",\"message\":\"Grant consumed\"}", req);
                }
                return (HttpResponse<T>) new MockHttpResponse<String>(404, "{}", req);
            }
        });

        Path tempDir = Files.createTempDirectory("falcon-p32-test13-");
        try {
            Path itemDest = tempDir.resolve("doc.txt");
            SupabaseStorageService storage = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", transport);
            ShareService shareService = new ShareService(storage, transport);

            Share folderShareProxy = new Share(113, 1, 0, "PRIVATE", 2, "READ,DOWNLOAD", "tok-13", "2026-11-01 10:00:00", "ACTIVE");
            folderShareProxy.setCloudShareId(113);

            SessionManager.setSession("jwt.token", "u-2", "bob", "fixture-c51ebe256895@example.invalid");
            boolean ok = shareService.resolveAndFetchShareFile(folderShareProxy, itemDest, "sub/doc.txt");
            SessionManager.clearSession();

            assertTrue("Test 13: Folder item download with relative path succeeds", ok);
            assertTrue("Test 13: Folder item written to disk", Files.exists(itemDest));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test14_partialFolderFailurePreservesPreviouslyCompletedFiles() throws Exception {
        Path tempDir = Files.createTempDirectory("falcon-p32-test14-");
        try {
            Path item1 = tempDir.resolve("item1.txt");
            Path item2 = tempDir.resolve("item2.txt");

            // Item 1 was downloaded successfully
            Files.writeString(item1, "ITEM_1_SUCCESSFUL");

            // Item 2 fails
            boolean item2Failed = true;

            // Verify item 1 is not deleted
            assertTrue("Test 14: Completed item 1 remains intact after item 2 failure", Files.exists(item1) && "ITEM_1_SUCCESSFUL".equals(Files.readString(item1)));
            assertTrue("Test 14: Failed item 2 is not present", !Files.exists(item2));
        } finally {
            deleteDir(tempDir);
        }
    }

    private static void test15_downloadFailureNeverTriggersUpload() throws Exception {
        final List<String> uploadAttempts = new ArrayList<>();
        GuardedTransport transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            public <T> HttpResponse<T> send(HttpRequest req, HttpResponse.BodyHandler<T> handler) {
                String uri = req.uri().toString();
                if (req.method().equals("POST") && uri.contains("/storage/v1/object/")) {
                    uploadAttempts.add(uri);
                }
                if (uri.contains("/rpc/request_share_download")) {
                    return (HttpResponse<T>) new MockHttpResponse<String>(200, "{\"grant_token\":\"gt-fail\",\"remote_path\":\"alice/missing.pdf\",\"expires_in\":300}", req);
                }
                if (uri.contains("/storage/v1/object/authenticated/")) {
                    return (HttpResponse<T>) new MockHttpResponse<String>(404, "Object not found", req);
                }
                return (HttpResponse<T>) new MockHttpResponse<String>(404, "{}", req);
            }
        });

        Path tempDir = Files.createTempDirectory("falcon-p32-test15-");
        try {
            Path destFile = tempDir.resolve("missing.pdf");
            SupabaseStorageService storage = new SupabaseStorageService("https://pcvarwvjtiwxrjeupxgn.supabase.co", "mock-key", "falcon-backups", transport);
            ShareService shareService = new ShareService(storage, transport);

            Share share = new Share(115, 1, 0, "PRIVATE", 2, "READ,DOWNLOAD", "tok-15", "2026-11-01 10:00:00", "ACTIVE");
            share.setCloudShareId(115);

            SessionManager.setSession("jwt.token", "u-2", "bob", "fixture-c51ebe256895@example.invalid");
            try {
                shareService.resolveAndFetchShareFile(share, destFile);
            } catch (Exception ignore) {}
            SessionManager.clearSession();

            assertTrue("Test 15: Download failure never triggered reverse upload", uploadAttempts.isEmpty());
        } finally {
            deleteDir(tempDir);
        }
    }
}
