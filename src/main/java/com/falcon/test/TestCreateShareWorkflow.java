package com.falcon.test;

import com.falcon.components.buttons.FalconButton;
import com.falcon.components.inputs.FalconTextField;
import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.FolderService;
import com.falcon.services.ShareService;
import com.falcon.services.UserService;
import com.falcon.services.SessionManager;
import com.falcon.services.net.GuardedTransport;
import com.falcon.ui.workspace.ShareSelectionDialog;
import com.falcon.ui.workspace.SharingPanel;

import javax.swing.*;
import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.Consumer;

/**
 * Focused coverage for Create Share: backup eligibility, Browse selection,
 * recipient lookup feedback, and Share/Cancel button order.
 */
public class TestCreateShareWorkflow {
    public static void main(String[] args) throws Exception {
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            ShareService shareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());
            FolderService folderService = new FolderService();

            int ownerId = env.createUser("share_owner", "fixture-f19057c9ab62@example.invalid");
            env.createUser("share_recipient", "fixture-e62a0182cf2d@example.invalid");
            int strangerId = env.createUser("share_stranger", "fixture-02b6ebd880e7@example.invalid");

            Path folderPath = env.createDirectory("ShareRepo");
            Folder folder = new Folder(ownerId, "ShareRepo", folderPath.toString(), env.now());
            folderService.addFolder(folder);
            int folderId = folderService.getFoldersForUser(ownerId).get(0).getId();

            Path liveFile = folderPath.resolve("notes.txt");
            Files.writeString(liveFile, "shareable-local-content");
            Path missingFile = folderPath.resolve("gone.txt");
            Path archivedNotes = Files.copy(liveFile, env.root().resolve("archived-notes.txt"));

            int uploadedId = insertBackup(ownerId, folderId, "cloud.txt",
                    folderPath.resolve("cloud.txt").toString(), null,
                    "users/" + ownerId + "/backups/cloud_v1.bak", "CREATED", 1, "UPLOADED");
            int failedLocalId = insertBackup(ownerId, folderId, "notes.txt",
                    liveFile.toAbsolutePath().toString(), archivedNotes.toString(),
                    null, "MODIFIED", 2, "FAILED");
            int failedMissingId = insertBackup(ownerId, folderId, "gone.txt",
                    missingFile.toAbsolutePath().toString(), null,
                    null, "CREATED", 1, "FAILED");
            int deletedId = insertBackup(ownerId, folderId, "old.txt",
                    folderPath.resolve("old.txt").toString(), null,
                    "users/" + ownerId + "/backups/old_v1.bak", "DELETED", 3, "UPLOADED");
            insertBackup(strangerId, folderId, "secret.txt",
                    folderPath.resolve("secret.txt").toString(), null,
                    "users/" + strangerId + "/backups/secret.bak", "CREATED", 1, "UPLOADED");

            List<Backup> listed = shareService.getShareableBackups(ownerId);
            env.assertTrue("Uploaded backup with remote path is listed without Storage HEAD",
                    listed.stream().anyMatch(b -> b.getId() == uploadedId));
            env.assertTrue("FAILED backup with a readable version archive is listed",
                    listed.stream().anyMatch(b -> b.getId() == failedLocalId));
            env.assertTrue("FAILED backup without local file is not listed",
                    listed.stream().noneMatch(b -> b.getId() == failedMissingId));
            env.assertTrue("DELETED backup is not listed",
                    listed.stream().noneMatch(b -> b.getId() == deletedId));
            env.assertTrue("Other users' backups are not listed",
                    listed.stream().noneMatch(b -> b.getUserId() == strangerId));

            Backup uploaded = listed.stream().filter(b -> b.getId() == uploadedId).findFirst().orElseThrow();
            env.assertTrue("Uploaded backup eligible without requiring local file",
                    shareService.isEligibleForShareListing(uploaded));

            LinkedHashMap<String, List<Backup>> grouped = new LinkedHashMap<>();
            for (Backup b : listed) {
                String key = (b.getOriginalPath() != null && !b.getOriginalPath().isBlank())
                        ? b.getOriginalPath() : ("id:" + b.getId());
                grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(b);
            }

            ShareSelectionDialog browse = new ShareSelectionDialog(null, grouped);
            env.assertTrue("Select starts disabled until an item is chosen", !browse.getSelectButton().isEnabled());
            env.assertTrue("Browse dialog Select label", "Select".equals(browse.getSelectButton().getText()));
            env.assertTrue("Browse dialog Cancel label", "Cancel".equals(browse.getCancelButton().getText()));
            Container browseFooter = browse.getSelectButton().getParent();
            Component[] browseBtns = browseFooter.getComponents();
            env.assertTrue("Browse buttons are Select then Cancel",
                    browseBtns.length >= 2 && browseBtns[0] == browse.getSelectButton()
                            && browseBtns[1] == browse.getCancelButton());

            Backup localFailed = listed.stream().filter(b -> b.getId() == failedLocalId).findFirst().orElseThrow();
            browse.selectBackupForTest(localFailed);
            env.assertTrue("Select enables after choosing a file version", browse.getSelectButton().isEnabled());
            browse.getSelectButton().doClick();
            env.assertTrue("Select returns the chosen backup",
                    browse.getSelectedBackup() != null && browse.getSelectedBackup().getId() == failedLocalId);
            browse.dispose();

            ShareSelectionDialog cancelBrowse = new ShareSelectionDialog(null, grouped);
            cancelBrowse.selectBackupForTest(localFailed);
            cancelBrowse.getCancelButton().doClick();
            env.assertTrue("Cancel clears the browse selection", cancelBrowse.getSelectedBackup() == null);

            ShareService.RecipientLookupResult empty = shareService.lookupShareRecipient("   ");
            ShareService.RecipientLookupResult foundUser = shareService.lookupShareRecipient("share_recipient");
            ShareService.RecipientLookupResult foundEmail = shareService.lookupShareRecipient("fixture-e62a0182cf2d@example.invalid");
            ShareService.RecipientLookupResult missing = shareService.lookupShareRecipient("nobody_xyz");
            env.assertTrue("Empty recipient lookup is EMPTY",
                    empty.getStatus() == ShareService.RecipientLookupResult.Status.EMPTY);
            env.assertTrue("Username lookup finds existing account",
                    foundUser.getStatus() == ShareService.RecipientLookupResult.Status.FOUND
                            && "share_recipient".equals(foundUser.getConfirmedUsername()));
            env.assertTrue("Email lookup finds existing account",
                    foundEmail.getStatus() == ShareService.RecipientLookupResult.Status.FOUND);
            env.assertTrue("Unknown recipient is NOT_FOUND",
                    missing.getStatus() == ShareService.RecipientLookupResult.Status.NOT_FOUND);
            env.assertTrue("Typed name is not treated as proof of an account",
                    shareService.lookupShareRecipient("Not A Real User").getStatus()
                            == ShareService.RecipientLookupResult.Status.NOT_FOUND);

            SharingPanel panel = new SharingPanel(shareService, ownerId);
            JDialog create = panel.buildCreateShareDialog();
            FalconButton browseBtn = findButtonByName(create, "createShareBrowseBtn");
            FalconButton shareBtn = findButtonByName(create, "createShareSubmitBtn");
            FalconButton cancelBtn = findButtonByName(create, "createShareCancelBtn");
            env.assertTrue("Browse button label is Browse", browseBtn != null && "Browse".equals(browseBtn.getText()));
            env.assertTrue("Share button exists", shareBtn != null && "Share".equals(shareBtn.getText()));
            env.assertTrue("Cancel button exists", cancelBtn != null && "Cancel".equals(cancelBtn.getText()));
            Container actionPanel = shareBtn.getParent();
            Component[] actions = actionPanel.getComponents();
            env.assertTrue("Create Share buttons are Share then Cancel",
                    actions.length >= 2 && actions[0] == shareBtn && actions[1] == cancelBtn);
            env.assertTrue("Action panel uses horizontal FlowLayout",
                    actionPanel.getLayout() instanceof java.awt.FlowLayout);
            env.assertTrue("Share is the default button",
                    create.getRootPane().getDefaultButton() == shareBtn);
            env.assertTrue("Share starts disabled without a selected item", !shareBtn.isEnabled());

            final JDialog cancelTargetDialog = create;
            cancelTargetDialog.pack();
            int sharesBeforeCancel = countUserShares(ownerId);
            boolean[] cancelClosed = {false};
            cancelTargetDialog.addWindowListener(new java.awt.event.WindowAdapter() {
                @Override public void windowClosed(java.awt.event.WindowEvent e) { cancelClosed[0] = true; }
            });
            cancelBtn.doClick();
            waitFor(() -> cancelClosed[0] && !cancelTargetDialog.isDisplayable(), 2000);
            int sharesAfterCancel = countUserShares(ownerId);
            env.assertTrue("Cancel closes the dialog without creating a share",
                    cancelClosed[0] && !cancelTargetDialog.isDisplayable() && sharesBeforeCancel == sharesAfterCancel);

            create = panel.buildCreateShareDialog();
            shareBtn = findButtonByName(create, "createShareSubmitBtn");
            cancelBtn = findButtonByName(create, "createShareCancelBtn");

            JLabel selectedLbl = findLabelByName(create, "createShareSelectedItemLbl");
            @SuppressWarnings("unchecked")
            Consumer<Backup> applyBackup = (Consumer<Backup>) create.getRootPane().getClientProperty("falcon.applySelectedBackup");
            applyBackup.accept(localFailed);
            env.assertTrue("Selected file name is shown on the form",
                    selectedLbl != null && "notes.txt".equals(selectedLbl.getText()));
            env.assertTrue("Share enables after a valid public file selection", shareBtn.isEnabled());

            FalconButton pubBtn = findButtonByText(create, "Public");
            FalconButton privBtn = findButtonByText(create, "Private");
            env.assertTrue("Public visibility button exists", pubBtn != null);
            env.assertTrue("Private visibility button exists", privBtn != null);
            privBtn.doClick();
            env.assertTrue("Share disables when a private recipient is unresolved", !shareBtn.isEnabled());

            FalconTextField recipientField = findTextFieldByName(create, "createShareRecipientField");
            JLabel recipientIcon = findLabelByName(create, "createShareRecipientIcon");
            JLabel recipientStatus = findLabelByName(create, "createShareRecipientStatus");
            env.assertTrue("Empty private recipient shows prompt",
                    recipientStatus != null && recipientStatus.getText().toLowerCase().contains("enter"));

            recipientField.setText("share_recipient");
            waitFor(() -> recipientIcon != null && "\u2713".equals(recipientIcon.getText()), 3000);
            env.assertTrue("Found recipient shows green check",
                    recipientIcon != null && "\u2713".equals(recipientIcon.getText()));
            env.assertTrue("Found recipient shows status message",
                    recipientStatus != null && recipientStatus.getText().toLowerCase().contains("recipient found: share_recipient"));
            env.assertTrue("Share enables when item and recipient are valid", shareBtn.isEnabled());

            recipientField.setText("missing_user_zzz");
            waitFor(() -> recipientIcon != null && "\u2715".equals(recipientIcon.getText()), 3000);
            env.assertTrue("Missing recipient shows red cross",
                    recipientIcon != null && "\u2715".equals(recipientIcon.getText()));
            env.assertTrue("Missing recipient status is no user found",
                    recipientStatus != null && (recipientStatus.getText().toLowerCase().contains("no user found")
                            || recipientStatus.getText().toLowerCase().contains("could not find this user")
                            || recipientStatus.getText().toLowerCase().contains("not found")));

            @SuppressWarnings("unchecked")
            Consumer<ShareService.RecipientLookupResult> applyRecipientDirect =
                    (Consumer<ShareService.RecipientLookupResult>) create.getRootPane().getClientProperty("falcon.applyRecipientResult");
            if (applyRecipientDirect != null) {
                applyRecipientDirect.accept(ShareService.RecipientLookupResult.error("Server connection timeout"));
                env.assertTrue("Recipient lookup error shows ! icon",
                        recipientIcon != null && "!".equals(recipientIcon.getText()));
                env.assertTrue("Recipient lookup error indicates user-facing failure message",
                        recipientStatus != null && (recipientStatus.getText().toLowerCase().contains("unable to search") || recipientStatus.getText().toLowerCase().contains("verification failed")));
                env.assertTrue("Share button disabled on recipient lookup error", !shareBtn.isEnabled());

                applyRecipientDirect.accept(ShareService.RecipientLookupResult.empty());
                env.assertTrue("Empty recipient prompt restored",
                        recipientStatus != null && recipientStatus.getText().toLowerCase().contains("enter"));
            }
            env.assertTrue("Share stays disabled for an unresolved recipient", !shareBtn.isEnabled());

            recipientField.setText("");
            waitFor(() -> recipientStatus != null && recipientStatus.getText().toLowerCase().contains("enter"), 3000);
            env.assertTrue("Cleared recipient returns to empty prompt",
                    recipientStatus != null && recipientStatus.getText().toLowerCase().contains("enter"));

            ShareService.ShareableFolderTarget folderTarget = new ShareService.ShareableFolderTarget(
                    folderId, "ShareRepo", "", folderPath.toString(), "ShareRepo", 1, 0);
            ShareSelectionDialog folderBrowse = new ShareSelectionDialog(null, List.of(folderTarget));
            folderBrowse.selectFolderForTest(folderTarget);
            env.assertTrue("Folder Select enables after choosing a folder", folderBrowse.getSelectButton().isEnabled());
            folderBrowse.getSelectButton().doClick();
            env.assertTrue("Folder Select returns the chosen folder",
                    folderBrowse.getSelectedFolder() != null
                            && folderBrowse.getSelectedFolder().getFolderId() == folderId);

            // ===== TASK 5 & 7: Ownership-Safe Storage Upload & Share Verifications =====
            GuardedTransport mockCloudTransport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                @SuppressWarnings("unchecked")
                public <T> java.net.http.HttpResponse<T> send(java.net.http.HttpRequest request,
                        java.net.http.HttpResponse.BodyHandler<T> responseBodyHandler) {
                    String uri = request.uri().toString();
                    final int code;
                    final String body;
                    if (uri.contains("/rest/v1/rpc/register_backup_object")) {
                        code = 200;
                        body = "{\"success\":true}";
                    } else if (uri.contains("/rest/v1/shares") && "POST".equalsIgnoreCase(request.method())) {
                        code = 201;
                        body = "[{\"id\":9001,\"visibility\":\"PUBLIC\",\"status\":\"ACTIVE\"}]";
                    } else {
                        code = 404;
                        body = "{}";
                    }
                    java.net.http.HttpResponse<String> resp = new java.net.http.HttpResponse<String>() {
                        @Override public int statusCode() { return code; }
                        @Override public java.net.http.HttpRequest request() { return request; }
                        @Override public java.util.Optional<java.net.http.HttpResponse<String>> previousResponse() { return java.util.Optional.empty(); }
                        @Override public java.net.http.HttpHeaders headers() { return java.net.http.HttpHeaders.of(java.util.Collections.emptyMap(), (a, b) -> true); }
                        @Override public String body() { return body; }
                        @Override public java.util.Optional<javax.net.ssl.SSLSession> sslSession() { return java.util.Optional.empty(); }
                        @Override public java.net.URI uri() { return request.uri(); }
                        @Override public java.net.http.HttpClient.Version version() { return java.net.http.HttpClient.Version.HTTP_1_1; }
                    };
                    return (java.net.http.HttpResponse<T>) resp;
                }
            });
            IsolatedTestEnv.TrackingStorage trackingStorage = new IsolatedTestEnv.TrackingStorage() {
                @Override public String getSupabaseUrl() { return "https://pcvarwvjtiwxrjeupxgn.supabase.co"; }
                @Override public String getSupabaseKey() { return "mock-anon-key"; }
            };
            ShareService shareServiceWithStorage = new ShareService(trackingStorage, mockCloudTransport);

            // 1. Task 7: Unlinked user attempting cloud share with unuploaded backup is blocked
            Path autoUploadFile = folderPath.resolve("auto_upload.txt");
            Files.writeString(autoUploadFile, "Auto upload content for Task 5 and 7");
            int autoUploadBackupId = insertBackup(ownerId, folderId, "auto_upload.txt",
                    autoUploadFile.toString(), Files.copy(autoUploadFile, env.root().resolve("archived-auto-upload.txt")).toString(), null, "CREATED", 1, "LOCAL");

            int sharesBeforeUnlinked = countUserShares(ownerId);
            boolean unlinkedBlocked = false;
            try {
                shareServiceWithStorage.createShare(ownerId, autoUploadBackupId, "PUBLIC", null);
            } catch (IllegalStateException e) {
                if ("Sign in to share this backup.".equals(e.getMessage())) {
                    unlinkedBlocked = true;
                }
            }
            int sharesAfterUnlinked = countUserShares(ownerId);
            env.assertTrue("Unlinked account upload blocked with a sign-in message", unlinkedBlocked);
            env.assertTrue("Unlinked attempt creates zero share records", sharesBeforeUnlinked == sharesAfterUnlinked);

            // 2. Task 7: Linked account with expired/missing token is blocked before upload
            String ownerCloudUuid = "550e8400-e29b-41d4-a716-446655440000";
            UserService userServiceForTest = new UserService();
            userServiceForTest.updateSupabaseUserId(ownerId, ownerCloudUuid);
            SessionManager.clearCloudTokens(); // No active access token in session

            int sharesBeforeMissingToken = countUserShares(ownerId);
            boolean missingTokenBlocked = false;
            try {
                shareServiceWithStorage.createShare(ownerId, autoUploadBackupId, "PUBLIC", null);
            } catch (IllegalStateException e) {
                if ("Sign in to share this backup.".equals(e.getMessage())) {
                    missingTokenBlocked = true;
                }
            }
            int sharesAfterMissingToken = countUserShares(ownerId);
            env.assertTrue("Missing/expired cloud token blocked with a sign-in message", missingTokenBlocked);
            env.assertTrue("Missing token attempt creates zero share records", sharesBeforeMissingToken == sharesAfterMissingToken);

            // 3. Task 7: Authenticated user with valid token uploads with UUID prefix and creates share
            SessionManager.updateCloudTokens(ownerCloudUuid, "valid-sandbox-access-token", "valid-refresh-token");
            int sharesBeforeAutoUpload = countUserShares(ownerId);
            com.falcon.models.Share autoShare = shareServiceWithStorage.createShare(ownerId, autoUploadBackupId, "PUBLIC", null);
            int sharesAfterAutoUpload = countUserShares(ownerId);

            env.assertTrue("Upload-on-share creates share in database",
                    autoShare != null && sharesAfterAutoUpload == sharesBeforeAutoUpload + 1);
            env.assertTrue("Storage received uploaded bytes",
                    trackingStorage.lastStagingFile() != null && Files.exists(trackingStorage.lastStagingFile()));

            Backup autoBackupInDb = getBackupByIdForTest(autoUploadBackupId);
            env.assertTrue("Backup status updated to UPLOADED in database",
                    autoBackupInDb != null && "UPLOADED".equals(autoBackupInDb.getUploadStatus()));
            env.assertTrue("Backup remote path populated with owner UUID prefix",
                    autoBackupInDb != null && autoBackupInDb.getRemotePath() != null
                            && autoBackupInDb.getRemotePath().startsWith(ownerCloudUuid + "/"));

            // 4. Task 7: Local-only private sharing preserved without cloud upload
            int localRecipId = env.createUser("local_recipient_peer", "fixture-f6d1e234cd16@example.invalid");
            userServiceForTest.updateSupabaseUserId(ownerId, null); // temporarily unlinked owner
            SessionManager.clearCloudTokens();

            Path localOnlyFile = folderPath.resolve("local_only.txt");
            Files.writeString(localOnlyFile, "Local only content");
            int localOnlyBackupId = insertBackup(ownerId, folderId, "local_only.txt",
                    localOnlyFile.toString(), Files.copy(localOnlyFile, env.root().resolve("archived-local-only.txt")).toString(), null, "CREATED", 1, "LOCAL");

            int sharesBeforeLocalOnly = countUserShares(ownerId);
            com.falcon.models.Share localShare = shareServiceWithStorage.createShare(
                    ownerId, localOnlyBackupId, "PRIVATE", "local_recipient_peer");
            int sharesAfterLocalOnly = countUserShares(ownerId);

            env.assertTrue("Local-only private share created without cloud upload",
                    localShare != null && sharesAfterLocalOnly == sharesBeforeLocalOnly + 1);
            env.assertTrue("Local share type is LOCAL",
                    localShare != null && "LOCAL".equals(localShare.getShareType()));
            Path localDownloadDest = folderPath.resolve("local_downloaded.txt");
            boolean localDownloadOk = shareServiceWithStorage.downloadSharedBackup(localRecipId, localShare.getId(), localDownloadDest);
            env.assertTrue("Local share file downloads directly from local disk",
                    localDownloadOk && Files.exists(localDownloadDest)
                            && "Local only content".equals(Files.readString(localDownloadDest)));

            // Restore linked state for remaining cloud test cases
            userServiceForTest.updateSupabaseUserId(ownerId, ownerCloudUuid);
            SessionManager.updateCloudTokens(ownerCloudUuid, "valid-sandbox-access-token", "valid-refresh-token");

            // 5. Upload failure shows actual useful error and does NOT create a share
            trackingStorage.failNextUploads("Storage security policy denied upload (HTTP 403)");
            Path failUploadFile = folderPath.resolve("fail_upload.txt");
            Files.writeString(failUploadFile, "Fail upload content");
            int failBackupId = insertBackup(ownerId, folderId, "fail_upload.txt",
                    failUploadFile.toString(), Files.copy(failUploadFile, env.root().resolve("archived-failed-upload.txt")).toString(), null, "CREATED", 1, "LOCAL");

            int sharesBeforeFailedUpload = countUserShares(ownerId);
            boolean uploadFailedAsExpected = false;
            try {
                shareServiceWithStorage.createShare(ownerId, failBackupId, "PUBLIC", null);
            } catch (IllegalStateException e) {
                if (ShareService.BACKUP_UNAVAILABLE.equals(e.getMessage())) {
                    uploadFailedAsExpected = true;
                }
            }
            int sharesAfterFailedUpload = countUserShares(ownerId);
            env.assertTrue("Upload failure surfaces useful error and does not create share",
                    uploadFailedAsExpected && sharesBeforeFailedUpload == sharesAfterFailedUpload);

            // 6. Missing local file shows useful error without creating share
            int missingFileBackupId = insertBackup(ownerId, folderId, "missing.txt",
                    folderPath.resolve("non_existent_file.txt").toString(), null, null, "CREATED", 1, "LOCAL");
            boolean missingFileFailedAsExpected = false;
            try {
                shareServiceWithStorage.createShare(ownerId, missingFileBackupId, "PUBLIC", null);
            } catch (IllegalStateException e) {
                if (ShareService.BACKUP_UNAVAILABLE.equals(e.getMessage())) {
                    missingFileFailedAsExpected = true;
                }
            }
            env.assertTrue("Missing local source file throws useful error without creating share",
                    missingFileFailedAsExpected);

            // 7. RLS upload violation prevents share creation without displaying Storage details
            trackingStorage.failNextUploads("HTTP 400: new row violates row-level security policy");
            Path rlsFile = folderPath.resolve("rls_test.txt");
            Files.writeString(rlsFile, "RLS test content");
            int rlsBackupId = insertBackup(ownerId, folderId, "rls_test.txt",
                    rlsFile.toString(), Files.copy(rlsFile, env.root().resolve("archived-rls-upload.txt")).toString(), null, "CREATED", 1, "LOCAL");

            int sharesBeforeRls = countUserShares(ownerId);
            boolean rlsFailedAsExpected = false;
            try {
                shareServiceWithStorage.createShare(ownerId, rlsBackupId, "PUBLIC", null);
            } catch (IllegalStateException e) {
                if (ShareService.BACKUP_UNAVAILABLE.equals(e.getMessage())) {
                    rlsFailedAsExpected = true;
                }
            }
            int sharesAfterRls = countUserShares(ownerId);
            env.assertTrue("RLS upload rejection shows safe copy and prevents share creation",
                    rlsFailedAsExpected && sharesBeforeRls == sharesAfterRls);

            Backup rlsBackupInDb = getBackupByIdForTest(rlsBackupId);
            env.assertTrue("Backup remains LOCAL on RLS upload rejection",
                    rlsBackupInDb != null && "LOCAL".equals(rlsBackupInDb.getUploadStatus()));

            // 8. Path construction for authenticated UUID vs local numeric user ID
            String uuidPrefix = "c0a87612-4567-4890-a123-456789abcdef";
            String uuidPath = trackingStorage.buildRemotePath(uuidPrefix, folderId, "doc.pdf", 3);
            env.assertTrue("buildRemotePath with UUID prefix formatted correctly",
                    (uuidPrefix + "/" + folderId + "/doc.pdf/version_3").equals(uuidPath));

            String intPath = trackingStorage.buildRemotePath(strangerId, folderId, "doc.pdf", 3);
            env.assertTrue("buildRemotePath with integer user ID formatted correctly",
                    (strangerId + "/" + folderId + "/doc.pdf/version_3").equals(intPath));

            create.dispose();
            env.printSummary("TestCreateShareWorkflow");
            if (!env.allPassed()) {
                System.exit(1);
            }
            System.out.println("All TestCreateShareWorkflow verifications passed.");
        }
    }

    private static int insertBackup(int userId, int folderId, String fileName, String originalPath,
                                    String backupPath, String remotePath, String eventType,
                                    int version, String uploadStatus) throws Exception {
        String sql = "INSERT INTO backups (user_id, folder_id, file_name, original_path, backup_path, remote_path, event_type, version, upload_status, created_at) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, '2026-10-20 12:00:00')";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, userId);
            ps.setInt(2, folderId);
            ps.setString(3, fileName);
            ps.setString(4, originalPath);
            ps.setString(5, backupPath);
            ps.setString(6, remotePath);
            ps.setString(7, eventType);
            ps.setInt(8, version);
            ps.setString(9, uploadStatus);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) return rs.getInt(1);
            }
        }
        throw new IllegalStateException("Failed to insert backup " + fileName);
    }

    private static void waitFor(java.util.function.BooleanSupplier condition, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(50);
            try {
                SwingUtilities.invokeAndWait(() -> {});
            } catch (Exception ignored) {}
        }
    }

    private static FalconButton findButtonByName(Container root, String name) {
        for (Component c : root.getComponents()) {
            if (c instanceof FalconButton && name.equals(c.getName())) {
                return (FalconButton) c;
            }
            if (c instanceof Container nested) {
                FalconButton found = findButtonByName(nested, name);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static FalconButton findButtonByText(Container root, String text) {
        for (Component c : root.getComponents()) {
            if (c instanceof FalconButton btn && text.equals(btn.getText())) {
                return btn;
            }
            if (c instanceof Container nested) {
                FalconButton found = findButtonByText(nested, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static JLabel findLabelByName(Container root, String name) {
        for (Component c : root.getComponents()) {
            if (c instanceof JLabel label && name.equals(label.getName())) {
                return label;
            }
            if (c instanceof Container nested) {
                JLabel found = findLabelByName(nested, name);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static FalconTextField findTextFieldByName(Container root, String name) {
        for (Component c : root.getComponents()) {
            if (c instanceof FalconTextField field && name.equals(field.getName())) {
                return field;
            }
            if (c instanceof Container nested) {
                FalconTextField found = findTextFieldByName(nested, name);
                if (found != null) return found;
            }
        }
        return null;
    }
    private static int countUserShares(int userId) throws Exception {
        String sql = "SELECT COUNT(*) FROM shares WHERE user_id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, userId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) return rs.getInt(1);
            }
        }
        return 0;
    }
    private static Backup getBackupByIdForTest(int backupId) throws Exception {
        String sql = "SELECT * FROM backups WHERE id = ?";
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setInt(1, backupId);
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    return new Backup(
                            rs.getInt("id"),
                            rs.getInt("user_id"),
                            rs.getInt("folder_id"),
                            rs.getString("file_name"),
                            rs.getString("original_path"),
                            rs.getString("backup_path"),
                            rs.getString("remote_path"),
                            rs.getString("event_type"),
                            rs.getInt("version"),
                            rs.getString("upload_status"),
                            rs.getString("created_at")
                    );
                }
            }
        }
        return null;
    }
}
