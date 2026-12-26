package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.User;
import com.falcon.services.FolderService;
import com.falcon.services.SessionManager;
import com.falcon.services.ShareService;
import com.falcon.services.SupabaseStorageService;
import com.falcon.services.UserService;
import com.falcon.services.net.GuardedTransport;
import com.falcon.ui.workspace.SharingPanel;

import javax.net.ssl.SSLSession;
import javax.swing.*;
import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * Targeted verification for Falcon Share dialog user search:
 * - RPC request parameter verification (lookup_term vs p_search_term)
 * - Existing eligible recipient search (FOUND)
 * - Nonexistent recipient search (NOT_FOUND -> "No user found")
 * - Partial match search (NOT_FOUND -> "No user found")
 * - Self-search exclusion (NOT_FOUND -> "No user found")
 * - Empty / whitespace input (EMPTY -> "Enter a username or email")
 * - HTTP 400 validation error (ERROR -> "Unable to search users. Please try again.")
 * - Network failure / IOException (ERROR -> "Unable to search users. Please try again.")
 * - Server HTTP 500 error (ERROR -> "Unable to search users. Please try again.")
 * - Verification that technical details are NOT leaked to user UI
 */
public class TestShareUserSearch {

    private static int passed = 0;
    private static int failed = 0;

    private static void assertTrue(String message, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("PASS: " + message);
        } else {
            failed++;
            System.err.println("FAIL: " + message);
        }
    }

    private static void assertEquals(String message, Object expected, Object actual) {
        if (expected == null && actual == null) {
            assertTrue(message, true);
        } else if (expected != null && expected.equals(actual)) {
            assertTrue(message, true);
        } else {
            failed++;
            System.err.println("FAIL: " + message + " (Expected: " + expected + ", Got: " + actual + ")");
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=================================================");
        System.out.println("Starting Falcon Share Dialog User Search Verification");
        System.out.println("=================================================");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            int ownerId = env.createUser("alice_owner", "alice@example.com");
            int bobId = env.createUser("bob_recipient", "bob@example.com");
            UserService userService = new UserService();
            String ownerCloudUuid = "11111111-1111-1111-1111-111111111111";
            String bobCloudUuid = "22222222-2222-2222-2222-222222222222";
            userService.updateSupabaseUserId(ownerId, ownerCloudUuid);
            userService.updateSupabaseUserId(bobId, bobCloudUuid);

            SessionManager.createSession(ownerId, ownerCloudUuid, "fake-jwt-token-alice", "fake-refresh-token");

            FolderService folderService = new FolderService();
            Path folderPath = env.createDirectory("SearchRepo");
            Folder folder = new Folder(ownerId, "SearchRepo", folderPath.toString(), env.now());
            folderService.addFolder(folder);

            // Mock transport to inspect requests and inject responses
            AtomicReference<String> lastCapturedBody = new AtomicReference<>(null);
            AtomicReference<String> lastCapturedUrl = new AtomicReference<>(null);
            AtomicReference<HttpResponse<String>> cannedResponse = new AtomicReference<>(null);
            AtomicReference<IOException> thrownException = new AtomicReference<>(null);

            GuardedTransport mockTransport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseHandler)
                        throws IOException, InterruptedException {
                    lastCapturedUrl.set(request.uri().toString());
                    request.bodyPublisher().ifPresent(pub -> {
                        FlowSubscriber sub = new FlowSubscriber();
                        pub.subscribe(sub);
                        lastCapturedBody.set(sub.getBody());
                    });

                    if (thrownException.get() != null) {
                        throw thrownException.get();
                    }
                    @SuppressWarnings("unchecked")
                    HttpResponse<T> res = (HttpResponse<T>) cannedResponse.get();
                    return res;
                }
            });

            SupabaseStorageService mockStorage = new SupabaseStorageService(
                    "https://pcvarwvjtiwxrjeupxgn.supabase.co",
                    "sb_publishable_test_key",
                    "falcon-backups",
                    mockTransport
            );

            ShareService shareService = new ShareService(mockStorage, mockTransport);

            // Create SharingPanel to test UI behavior
            SharingPanel panel = new SharingPanel(shareService, ownerId);
            JDialog dialog = panel.buildCreateShareDialog();
            JLabel recipientIcon = findLabelByName(dialog, "createShareRecipientIcon");
            JLabel recipientStatus = findLabelByName(dialog, "createShareRecipientStatus");
            JTextField recipientField = findTextFieldByName(dialog, "createShareRecipientField");
            JButton shareBtn = findButtonByName(dialog, "createShareSubmitBtn");

            @SuppressWarnings("unchecked")
            Consumer<ShareService.RecipientLookupResult> applyDirect =
                    (Consumer<ShareService.RecipientLookupResult>) dialog.getRootPane().getClientProperty("falcon.applyRecipientResult");

            // -------------------------------------------------------------------------
            // Test 1: Empty / whitespace input
            // -------------------------------------------------------------------------
            System.out.println("\n--- Test 1: Empty and Whitespace Input ---");
            ShareService.RecipientLookupResult resEmpty = shareService.lookupShareRecipient("   ", ownerId);
            assertEquals("Empty string returns EMPTY status", ShareService.RecipientLookupResult.Status.EMPTY, resEmpty.getStatus());
            applyDirect.accept(resEmpty);
            assertEquals("Empty input UI text shows prompt", "Enter a username or email", recipientStatus.getText());
            assertEquals("Empty input UI icon is blank", " ", recipientIcon.getText());

            // -------------------------------------------------------------------------
            // Test 2: Existing eligible cloud user by username
            // -------------------------------------------------------------------------
            System.out.println("\n--- Test 2: Existing Eligible Cloud User by Username ---");
            cannedResponse.set(createMockResponse(200, "[{\"recipient_id\":\"" + bobCloudUuid + "\",\"recipient_username\":\"bob_recipient\"}]"));
            ShareService.RecipientLookupResult resFoundUser = shareService.lookupShareRecipient("bob_recipient", ownerId);

            assertTrue("Payload used lookup_term (NOT p_search_term)", lastCapturedBody.get() != null && lastCapturedBody.get().contains("\"lookup_term\":\"bob_recipient\""));
            assertTrue("Payload does NOT contain p_search_term", !lastCapturedBody.get().contains("p_search_term"));
            assertEquals("Lookup status is FOUND", ShareService.RecipientLookupResult.Status.FOUND, resFoundUser.getStatus());
            assertEquals("Confirmed username is bob_recipient", "bob_recipient", resFoundUser.getConfirmedUsername());

            applyDirect.accept(resFoundUser);
            assertEquals("Found user UI text shows Recipient found", "Recipient found: bob_recipient", recipientStatus.getText());
            assertEquals("Found user UI icon is checkmark", "\u2713", recipientIcon.getText());

            // -------------------------------------------------------------------------
            // Test 3: Existing eligible cloud user by email
            // -------------------------------------------------------------------------
            System.out.println("\n--- Test 3: Existing Eligible Cloud User by Email ---");
            cannedResponse.set(createMockResponse(200, "[{\"recipient_id\":\"" + bobCloudUuid + "\",\"recipient_username\":\"bob_recipient\"}]"));
            ShareService.RecipientLookupResult resFoundEmail = shareService.lookupShareRecipient("bob@example.com", ownerId);

            assertTrue("Payload lookup_term matches email", lastCapturedBody.get().contains("\"lookup_term\":\"bob@example.com\""));
            assertEquals("Lookup status by email is FOUND", ShareService.RecipientLookupResult.Status.FOUND, resFoundEmail.getStatus());
            assertEquals("Confirmed username resolved from email", "bob_recipient", resFoundEmail.getConfirmedUsername());

            // -------------------------------------------------------------------------
            // Test 4: Nonexistent user (200 OK with empty array)
            // -------------------------------------------------------------------------
            System.out.println("\n--- Test 4: Nonexistent User ---");
            cannedResponse.set(createMockResponse(200, "[]"));
            ShareService.RecipientLookupResult resMissing = shareService.lookupShareRecipient("nobody_in_the_world_xyz", ownerId);

            assertEquals("Unknown user status is NOT_FOUND", ShareService.RecipientLookupResult.Status.NOT_FOUND, resMissing.getStatus());
            applyDirect.accept(resMissing);
            assertEquals("Nonexistent user UI text shows exactly 'No user found'", "No user found", recipientStatus.getText());
            assertEquals("Nonexistent user UI icon is cross", "\u2715", recipientIcon.getText());

            // -------------------------------------------------------------------------
            // Test 5: Partial match (< 3 chars or partial username not existing)
            // -------------------------------------------------------------------------
            System.out.println("\n--- Test 5: Partial Match ---");
            cannedResponse.set(createMockResponse(200, "[]"));
            ShareService.RecipientLookupResult resPartial = shareService.lookupShareRecipient("bo", ownerId);
            assertEquals("Partial match status is NOT_FOUND", ShareService.RecipientLookupResult.Status.NOT_FOUND, resPartial.getStatus());
            applyDirect.accept(resPartial);
            assertEquals("Partial match UI text shows exactly 'No user found'", "No user found", recipientStatus.getText());

            // -------------------------------------------------------------------------
            // Test 6: Self-search exclusion
            // -------------------------------------------------------------------------
            System.out.println("\n--- Test 6: Self-Search Exclusion ---");
            // RPC excludes caller, returning empty []
            cannedResponse.set(createMockResponse(200, "[]"));
            ShareService.RecipientLookupResult resSelfUser = shareService.lookupShareRecipient("alice_owner", ownerId);
            assertEquals("Self username search returns NOT_FOUND (ineligible)", ShareService.RecipientLookupResult.Status.NOT_FOUND, resSelfUser.getStatus());
            applyDirect.accept(resSelfUser);
            assertEquals("Self search UI text shows 'No user found'", "No user found", recipientStatus.getText());

            ShareService.RecipientLookupResult resSelfEmail = shareService.lookupShareRecipient("alice@example.com", ownerId);
            assertEquals("Self email search returns NOT_FOUND (ineligible)", ShareService.RecipientLookupResult.Status.NOT_FOUND, resSelfEmail.getStatus());

            // Even if RPC returned caller UUID maliciously, Java client guards against self
            cannedResponse.set(createMockResponse(200, "[{\"recipient_id\":\"" + ownerCloudUuid + "\",\"recipient_username\":\"alice_owner\"}]"));
            ShareService.RecipientLookupResult resGuardedSelf = shareService.lookupShareRecipient("alice_owner", ownerId);
            assertEquals("Client strictly denies caller even if returned in payload", ShareService.RecipientLookupResult.Status.NOT_FOUND, resGuardedSelf.getStatus());

            // -------------------------------------------------------------------------
            // Test 7: HTTP 400 Bad Request (API / validation error)
            // -------------------------------------------------------------------------
            System.out.println("\n--- Test 7: HTTP 400 Validation Error ---");
            cannedResponse.set(createMockResponse(400, "{\"code\":\"PGRST202\",\"message\":\"Could not find function\"}"));
            ShareService.RecipientLookupResult resHttp400 = shareService.lookupShareRecipient("someone", ownerId);
            assertEquals("HTTP 400 returns ERROR status", ShareService.RecipientLookupResult.Status.ERROR, resHttp400.getStatus());
            applyDirect.accept(resHttp400);
            assertEquals("UI displays simplified user-facing error", "Unable to search users. Please try again.", recipientStatus.getText());
            assertTrue("UI does NOT leak raw HTTP 400", !recipientStatus.getText().contains("400"));
            assertTrue("UI does NOT leak PGRST202", !recipientStatus.getText().contains("PGRST202"));
            assertEquals("Error icon is '!'", "!", recipientIcon.getText());

            // -------------------------------------------------------------------------
            // Test 8: Network failure (IOException / timeout)
            // -------------------------------------------------------------------------
            System.out.println("\n--- Test 8: Network Failure (IOException) ---");
            thrownException.set(new IOException("Connection timed out: connect to supabase.co:443 failed"));
            ShareService.RecipientLookupResult resNetworkErr = shareService.lookupShareRecipient("someone", ownerId);
            assertEquals("Network error returns ERROR status", ShareService.RecipientLookupResult.Status.ERROR, resNetworkErr.getStatus());
            applyDirect.accept(resNetworkErr);
            assertEquals("UI displays simplified error message on network failure", "Unable to search users. Please try again.", recipientStatus.getText());
            assertTrue("UI does NOT leak Java exception or stack trace", !recipientStatus.getText().contains("Exception"));
            assertTrue("UI does NOT leak connect error details", !recipientStatus.getText().contains("connect"));

            // -------------------------------------------------------------------------
            // Test 9: HTTP 500 Server error
            // -------------------------------------------------------------------------
            System.out.println("\n--- Test 9: HTTP 500 Server Error ---");
            thrownException.set(null);
            cannedResponse.set(createMockResponse(500, "{\"message\":\"Internal server error\"}"));
            ShareService.RecipientLookupResult resHttp500 = shareService.lookupShareRecipient("someone", ownerId);
            assertEquals("HTTP 500 returns ERROR status", ShareService.RecipientLookupResult.Status.ERROR, resHttp500.getStatus());
            applyDirect.accept(resHttp500);
            assertEquals("UI displays simplified error message on 500 error", "Unable to search users. Please try again.", recipientStatus.getText());
            assertTrue("UI does NOT leak HTTP 500", !recipientStatus.getText().contains("500"));

            // -------------------------------------------------------------------------
            // Test 10: Local-only mode (unconfigured cloud storage)
            // -------------------------------------------------------------------------
            System.out.println("\n--- Test 10: Local-Only Mode ---");
            ShareService localShareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());
            ShareService.RecipientLookupResult localFound = localShareService.lookupShareRecipient("bob_recipient", ownerId);
            assertEquals("Local-only mode finds existing local account", ShareService.RecipientLookupResult.Status.FOUND, localFound.getStatus());
            assertEquals("Local confirmed username matches", "bob_recipient", localFound.getConfirmedUsername());

            ShareService.RecipientLookupResult localSelf = localShareService.lookupShareRecipient("alice_owner", ownerId);
            assertEquals("Local-only mode excludes self", ShareService.RecipientLookupResult.Status.NOT_FOUND, localSelf.getStatus());

            ShareService.RecipientLookupResult localMissing = localShareService.lookupShareRecipient("nonexistent_user", ownerId);
            assertEquals("Local-only mode returns NOT_FOUND for unknown user", ShareService.RecipientLookupResult.Status.NOT_FOUND, localMissing.getStatus());

            dialog.dispose();

            System.out.println("\n=================================================");
            System.out.println("TestShareUserSearch Summary: " + passed + " PASSED, " + failed + " FAILED");
            System.out.println("=================================================");

            System.exit(failed > 0 ? 1 : 0);
        }
    }

    private static HttpResponse<String> createMockResponse(int statusCode, String body) {
        return new HttpResponse<>() {
            @Override public int statusCode() { return statusCode; }
            @Override public HttpRequest request() { return null; }
            @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
            @Override public HttpHeaders headers() { return HttpHeaders.of(Collections.emptyMap(), (k, v) -> true); }
            @Override public String body() { return body; }
            @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
            @Override public URI uri() { return URI.create("https://pcvarwvjtiwxrjeupxgn.supabase.co/rest/v1/rpc/find_recipient_identity"); }
            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
        };
    }

    private static JLabel findLabelByName(Container container, String name) {
        for (Component c : container.getComponents()) {
            if (c instanceof JLabel && name.equals(c.getName())) return (JLabel) c;
            if (c instanceof Container) {
                JLabel nested = findLabelByName((Container) c, name);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static JTextField findTextFieldByName(Container container, String name) {
        for (Component c : container.getComponents()) {
            if (c instanceof JTextField && name.equals(c.getName())) return (JTextField) c;
            if (c instanceof Container) {
                JTextField nested = findTextFieldByName((Container) c, name);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static JButton findButtonByName(Container container, String name) {
        for (Component c : container.getComponents()) {
            if (c instanceof JButton && name.equals(c.getName())) return (JButton) c;
            if (c instanceof Container) {
                JButton nested = findButtonByName((Container) c, name);
                if (nested != null) return nested;
            }
        }
        return null;
    }

    private static class FlowSubscriber implements java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer> {
        private final java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();

        @Override public void onSubscribe(java.util.concurrent.Flow.Subscription subscription) {
            subscription.request(Long.MAX_VALUE);
        }

        @Override public void onNext(java.nio.ByteBuffer item) {
            byte[] bytes = new byte[item.remaining()];
            item.get(bytes);
            baos.write(bytes, 0, bytes.length);
        }

        @Override public void onError(Throwable throwable) {}
        @Override public void onComplete() {}

        public String getBody() {
            return baos.toString(java.nio.charset.StandardCharsets.UTF_8);
        }
    }
}
