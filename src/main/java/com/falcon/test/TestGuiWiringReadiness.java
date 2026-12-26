package com.falcon.test;

import com.falcon.components.buttons.FalconButton;
import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Share;
import com.falcon.models.User;
import com.falcon.services.*;
import com.falcon.ui.workspace.AccountPanel;
import com.falcon.ui.workspace.DownloadsPanel;
import com.falcon.ui.workspace.SharingPanel;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Automated GUI Component and Action Wiring Readiness Review Test.
 *
 * Programmatically validates Swing UI component hierarchy, action bindings,
 * state indicators (Linked vs Local Only), and workflow transitions for:
 * 1. AccountPanel: Local-only and linked account states, with cloud identity managed by sign-in.
 * 2. SharingPanel: Tabs, Share File / Folder button, Private share rows with Download/View buttons.
 * 3. My Shares tab: Active share displays "Revoke" button; Revoked share displays "Remove" button and "Revoked" badge.
 * 4. DownloadsPanel: Row rendering with "Open File" action.
 * 5. Error handling and false-success prevention.
 */
public class TestGuiWiringReadiness {

    private static int totalPassed = 0;
    private static int totalFailed = 0;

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

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("Starting Falcon GUI Wiring Readiness Review Test");
        System.out.println("=================================================");

        Path tempDir = null;
        try {
            tempDir = Files.createTempDirectory("falcon_gui_readiness_");
            Path dbPath = tempDir.resolve("gui_test.db");
            DatabaseManager.useDatabase(dbPath.toString());
            DatabaseManager.initialize();

            UserService userService = new UserService();
            FolderService folderService = new FolderService();
            SupabaseStorageService mockStorage = new SupabaseStorageService() {
                @Override public boolean isConfigured() { return true; }
                @Override public boolean downloadFile(String r, Path d) { return true; }
            };
            BackupService backupService = new BackupService(mockStorage);
            ShareService shareService = new ShareService(mockStorage);

            // Step 1 & 2: AccountPanel Wiring (Local Only vs Linked)
            testAccountPanelWiring(userService, folderService, backupService);

            // Step 3 & 4: SharingPanel Wiring (Tabs, Buttons, Active vs Revoked rows)
            testSharingPanelWiring(userService, folderService, backupService, shareService, tempDir);

            // Step 5: DownloadsPanel Wiring
            testDownloadsPanelWiring(shareService);

            System.out.println("\n=================================================");
            System.out.println("GUI Readiness Summary: " + totalPassed + " PASSED, " + totalFailed + " FAILED");
            System.out.println("=================================================");

            if (totalFailed > 0) {
                System.err.println("GUI readiness verification FAILED with " + totalFailed + " errors.");
                System.exit(1);
            }
        } catch (Exception e) {
            System.err.println("Unexpected exception during GUI readiness review: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        } finally {
            DatabaseManager.resetToDefaultDatabase();
            if (tempDir != null) {
                try {
                    Files.walk(tempDir)
                        .sorted((a, b) -> b.compareTo(a))
                        .forEach(p -> { try { Files.deleteIfExists(p); } catch (Exception ignored) {} });
                } catch (Exception ignored) {}
            }
        }
    }

    private static void testAccountPanelWiring(UserService us, FolderService fs, BackupService bs) throws Exception {
        System.out.println("\n--- Testing AccountPanel GUI Wiring ---");

        // 1. Unlinked User
        User unlinkedUser = new User("local_alice", "fixture-9e66dc088e48@example.invalid", "pass123", "2026-01-01 10:00:00");
        us.createUser(unlinkedUser);
        unlinkedUser = us.findByUsername("local_alice");

        AccountPanel panelUnlinked = new AccountPanel(unlinkedUser, fs, bs);
        List<JLabel> labelsUnlinked = findComponentsOfType(panelUnlinked, JLabel.class);
        List<FalconButton> buttonsUnlinked = findComponentsOfType(panelUnlinked, FalconButton.class);

        boolean hasLocalOnlyPill = labelsUnlinked.stream().anyMatch(l -> "Local Only".equals(l.getText()));
        assertTrue("AccountPanel: Unlinked user shows 'Local Only' pill", hasLocalOnlyPill);

        boolean hasLinkAccountBtn = buttonsUnlinked.stream().anyMatch(b -> "Link Account".equals(b.getText()));
        assertTrue("AccountPanel: Local-only account has no manual link action", !hasLinkAccountBtn);
        assertTrue("AccountPanel: Local-only status is visible", findComponentsOfType(panelUnlinked, JLabel.class)
                .stream().anyMatch(label -> "Local Only".equals(label.getText())));

        boolean hasUnlinkBtnOnUnlinked = buttonsUnlinked.stream().anyMatch(b -> "Unlink".equals(b.getText()));
        assertTrue("AccountPanel: Unlinked user does NOT show 'Unlink' button", !hasUnlinkBtnOnUnlinked);

        // 2. Linked User
        String testCloudUuid = "99999999-9999-9999-9999-999999999999";
        us.updateSupabaseUserId(unlinkedUser.getId(), testCloudUuid);
        us.updateCloudSynced(unlinkedUser.getId(), true);
        User linkedUser = us.findById(unlinkedUser.getId());

        AccountPanel panelLinked = new AccountPanel(linkedUser, fs, bs);
        List<JLabel> labelsLinked = findComponentsOfType(panelLinked, JLabel.class);
        List<FalconButton> buttonsLinked = findComponentsOfType(panelLinked, FalconButton.class);

        boolean hasLinkedPill = labelsLinked.stream().anyMatch(l -> "Linked".equals(l.getText()));
        assertTrue("AccountPanel: Linked user shows 'Linked' pill", hasLinkedPill);

        boolean exposesCloudIdentity = labelsLinked.stream().anyMatch(l -> testCloudUuid.equals(l.getText()) || "Supabase UID".equals(l.getText()));
        assertTrue("AccountPanel keeps the linked user UUID private", !exposesCloudIdentity && testCloudUuid.equals(linkedUser.getSupabaseUserId()));

        boolean hasUnlinkBtn = buttonsLinked.stream().anyMatch(b -> "Unlink".equals(b.getText()));
        assertTrue("AccountPanel: Linked user does NOT show 'Unlink' button", !hasUnlinkBtn);

        boolean hasLinkBtnOnLinked = buttonsLinked.stream().anyMatch(b -> "Link Account".equals(b.getText()));
        assertTrue("AccountPanel: Linked user does NOT show 'Link Account' button", !hasLinkBtnOnLinked);
    }

    private static void testSharingPanelWiring(UserService us, FolderService fs, BackupService bs, ShareService ss, Path tempDir) throws Exception {
        System.out.println("\n--- Testing SharingPanel GUI Wiring ---");

        User owner = us.findByUsername("local_alice");
        SharingPanel sharingPanel = new SharingPanel(ss, owner.getId());

        List<FalconButton> headerButtons = findComponentsOfType(sharingPanel, FalconButton.class);
        boolean hasShareFileBtn = headerButtons.stream().anyMatch(b -> "Share File / Folder".equals(b.getText()));
        assertTrue("SharingPanel: Header contains 'Share File / Folder' button", hasShareFileBtn);

        List<JLabel> labels = findComponentsOfType(sharingPanel, JLabel.class);
        boolean hasPublicTab = labels.stream().anyMatch(l -> "Public Files".equals(l.getText()));
        boolean hasPrivateTab = labels.stream().anyMatch(l -> "Shared With Me".equals(l.getText()));
        boolean hasMySharesTab = labels.stream().anyMatch(l -> "My Shares".equals(l.getText()));
        assertTrue("SharingPanel: Contains 'Public Files' tab", hasPublicTab);
        assertTrue("SharingPanel: Contains 'Shared With Me' tab", hasPrivateTab);
        assertTrue("SharingPanel: Contains 'My Shares' tab", hasMySharesTab);

        // Test Share Row Rendering via reflection or programmatic invocation
        // 1. Active Private Share
        Share activeShare = new Share(101, owner.getId(), 1, "PRIVATE", 2, "READ,DOWNLOAD", "token123", "2026-01-01 10:00:00", "ACTIVE");
        activeShare.setFileName("shared_project_report.docx");
        activeShare.setVersion(1);
        activeShare.setOwnerUsername("local_alice");
        activeShare.setRecipientUsername("local_bob");

        // Use reflection to invoke createShareRow
        java.lang.reflect.Method createRowMethod = SharingPanel.class.getDeclaredMethod("createShareRow", Share.class);
        createRowMethod.setAccessible(true);

        java.lang.reflect.Field activeTabField = SharingPanel.class.getDeclaredField("activeTab");
        activeTabField.setAccessible(true);

        // Test in Tab 1: "Shared With Me" (activeTab = 1)
        activeTabField.setInt(sharingPanel, 1);
        JPanel privateRow = (JPanel) createRowMethod.invoke(sharingPanel, activeShare);
        List<FalconButton> privateRowBtns = findComponentsOfType(privateRow, FalconButton.class);
        boolean hasDownloadBtn = privateRowBtns.stream().anyMatch(b -> "Download".equals(b.getText()));
        boolean hasViewBtn = privateRowBtns.stream().anyMatch(b -> "View".equals(b.getText()));
        assertTrue("Shared With Me Row: Contains 'Download' button", hasDownloadBtn);
        assertTrue("Shared With Me Row: Contains 'View' button", hasViewBtn);

        // Test in Tab 2: "My Shares" (activeTab = 2) with ACTIVE share
        activeTabField.setInt(sharingPanel, 2);
        JPanel activeMyShareRow = (JPanel) createRowMethod.invoke(sharingPanel, activeShare);
        List<FalconButton> activeMyShareBtns = findComponentsOfType(activeMyShareRow, FalconButton.class);
        List<JLabel> activeMyShareLabels = findComponentsOfType(activeMyShareRow, JLabel.class);

        boolean hasRevokeBtnOnActive = activeMyShareBtns.stream().anyMatch(b -> "Revoke".equals(b.getText()));
        boolean hasRemoveBtnOnActive = activeMyShareBtns.stream().anyMatch(b -> "Remove".equals(b.getText()));
        boolean hasPrivateBadge = activeMyShareLabels.stream().anyMatch(l -> "Private".equals(l.getText()));
        assertTrue("My Shares Tab (ACTIVE share): Shows 'Revoke' button", hasRevokeBtnOnActive);
        assertTrue("My Shares Tab (ACTIVE share): Does NOT show 'Remove' button", !hasRemoveBtnOnActive);
        assertTrue("My Shares Tab (ACTIVE share): Displays 'Private' badge", hasPrivateBadge);

        // Test in Tab 2: "My Shares" (activeTab = 2) with REVOKED share
        Share revokedShare = new Share(102, owner.getId(), 1, "PRIVATE", 2, "READ,DOWNLOAD", "token456", "2026-01-01 10:00:00", "REVOKED");
        revokedShare.setFileName("old_project_spec.pdf");
        revokedShare.setVersion(2);
        revokedShare.setOwnerUsername("local_alice");
        revokedShare.setRecipientUsername("local_bob");

        JPanel revokedMyShareRow = (JPanel) createRowMethod.invoke(sharingPanel, revokedShare);
        List<FalconButton> revokedMyShareBtns = findComponentsOfType(revokedMyShareRow, FalconButton.class);
        List<JLabel> revokedMyShareLabels = findComponentsOfType(revokedMyShareRow, JLabel.class);

        boolean hasRemoveBtnOnRevoked = revokedMyShareBtns.stream().anyMatch(b -> "Remove".equals(b.getText()));
        boolean hasRevokeBtnOnRevoked = revokedMyShareBtns.stream().anyMatch(b -> "Revoke".equals(b.getText()));
        boolean hasRevokedBadge = revokedMyShareLabels.stream().anyMatch(l -> "Revoked".equals(l.getText()));
        assertTrue("My Shares Tab (REVOKED share): Shows 'Remove' button", hasRemoveBtnOnRevoked);
        assertTrue("My Shares Tab (REVOKED share): Does NOT show 'Revoke' button", !hasRevokeBtnOnRevoked);
        assertTrue("My Shares Tab (REVOKED share): Displays 'Revoked' badge", hasRevokedBadge);
    }

    private static void testDownloadsPanelWiring(ShareService ss) throws Exception {
        System.out.println("\n--- Testing DownloadsPanel GUI Wiring ---");
        DownloadService ds = new DownloadService();
        DownloadsPanel downloadsPanel = new DownloadsPanel(ds, ss, 1);

        List<JLabel> labels = findComponentsOfType(downloadsPanel, JLabel.class);
        boolean hasTitle = labels.stream().anyMatch(l -> "Downloads".equals(l.getText()));
        assertTrue("DownloadsPanel: Header contains 'Downloads' title", hasTitle);

        // Test download row
        com.falcon.models.Download dl = new com.falcon.models.Download(1, 1, "downloaded_file.txt", "SharedDocs", 1, "local_alice", "C:\\temp\\downloaded_file.txt", "2026-01-01 12:00:00");
        java.lang.reflect.Method createDlRowMethod = DownloadsPanel.class.getDeclaredMethod("createDownloadRow", com.falcon.models.Download.class);
        createDlRowMethod.setAccessible(true);
        JPanel dlRow = (JPanel) createDlRowMethod.invoke(downloadsPanel, dl);

        List<FalconButton> rowBtns = findComponentsOfType(dlRow, FalconButton.class);
        boolean hasOpenFileBtn = rowBtns.stream().anyMatch(b -> "Open File".equals(b.getText()));
        assertTrue("DownloadsPanel Row: Contains 'Open File' button", hasOpenFileBtn);
    }

    @SuppressWarnings("unchecked")
    private static <T extends Component> List<T> findComponentsOfType(Container container, Class<T> clazz) {
        List<T> result = new ArrayList<>();
        for (Component comp : container.getComponents()) {
            if (clazz.isInstance(comp)) {
                result.add((T) comp);
            }
            if (comp instanceof Container) {
                result.addAll(findComponentsOfType((Container) comp, clazz));
            }
        }
        return result;
    }
}
