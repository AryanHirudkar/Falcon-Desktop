package com.falcon.test;

import com.falcon.models.Folder;
import com.falcon.models.Share;
import com.falcon.models.User;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.ShareService;
import com.falcon.ui.workspace.AccountPanel;
import com.falcon.ui.workspace.CheckpointsPanel;
import com.falcon.ui.workspace.SettingsPanel;
import com.falcon.ui.workspace.SharingPanel;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

public class TestThreeFocusedChanges {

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

    private static void waitForSwing() {
        try {
            Thread.sleep(300);
            SwingUtilities.invokeAndWait(() -> {});
            Thread.sleep(200);
        } catch (Exception ignored) {}
    }

    public static void main(String[] args) {
        System.out.println("=== Starting TestThreeFocusedChanges ===");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            int aliceId = env.createUser("alice", "alice@example.com");
            User alice = new User(aliceId, "alice", "alice@example.com", "hash", env.now());

            int bobId = env.createUser("bob", "bob@example.com");
            User bob = new User(bobId, "bob", "bob@example.com", "hash", env.now());

            FolderService folderService = new FolderService();
            BackupService backupService = new BackupService(IsolatedTestEnv.stubStorage());
            ShareService shareService = new ShareService();

            // =========================================================================
            // PART 1: SETTINGS & ACCOUNT PANEL VERIFICATION
            // =========================================================================
            System.out.println("\n--- Part 1: Settings Panel & Account Panel Separation ---");

            SettingsPanel settingsPanel = new SettingsPanel(alice);
            List<Component> allSettingsComponents = getAllComponents(settingsPanel);
            
            boolean hasAccountCloudCard = false;
            boolean hasLinkAccountBtn = false;
            boolean hasAppearanceCard = false;
            boolean hasAboutCard = false;

            for (Component c : allSettingsComponents) {
                if (c instanceof JLabel lbl) {
                    String txt = lbl.getText();
                    if (txt != null) {
                        if (txt.toUpperCase().contains("ACCOUNT & CLOUD") || txt.toUpperCase().contains("CLOUD ACCOUNT")) {
                            hasAccountCloudCard = true;
                        }
                        if (txt.equalsIgnoreCase("Appearance")) {
                            hasAppearanceCard = true;
                        }
                        if (txt.equalsIgnoreCase("About")) {
                            hasAboutCard = true;
                        }
                    }
                }
                if (c instanceof AbstractButton btn) {
                    String txt = btn.getText();
                    if (txt != null && (txt.contains("Link Account") || txt.contains("Unlink Account"))) {
                        hasLinkAccountBtn = true;
                    }
                }
            }

            check("SettingsPanel no longer contains 'Account & Cloud' section", !hasAccountCloudCard);
            check("SettingsPanel no longer contains cloud account link buttons", !hasLinkAccountBtn);
            check("SettingsPanel retains Appearance section", hasAppearanceCard);
            check("SettingsPanel retains About section", hasAboutCard);

            // Sign-in manages the cloud identity; the account page shows its status.
            AccountPanel accountPanel = new AccountPanel(alice, folderService, backupService);
            List<Component> allAccountComponents = getAllComponents(accountPanel);
            boolean accountHasCloudSection = false;
            boolean accountHasLinkBtn = false;

            for (Component c : allAccountComponents) {
                if (c instanceof JLabel lbl) {
                    String txt = lbl.getText();
                    if (txt != null && txt.toUpperCase().contains("CLOUD ACCOUNT")) {
                        accountHasCloudSection = true;
                    }
                }
                if (c instanceof AbstractButton btn) {
                    String txt = btn.getText();
                    if (txt != null && (txt.contains("Link Supabase") || txt.contains("Link Account") || txt.contains("Unlink"))) {
                        accountHasLinkBtn = true;
                    }
                }
            }

            check("AccountPanel contains 'Cloud Account' section", accountHasCloudSection);
            check("AccountPanel has no manual cloud linking/unlinking controls", !accountHasLinkBtn);
            check("AccountPanel displays Local Only status", allAccountComponents.stream()
                    .anyMatch(c -> c instanceof JLabel label && "Local Only".equals(label.getText())));

            // =========================================================================
            // PART 2: EMPTY-STATE ALIGNMENT VERIFICATION
            // =========================================================================
            System.out.println("\n--- Part 2: Empty-State Alignment in Checkpoints and Sharing ---");

            // 2A. CheckpointsPanel with no items
            CheckpointsPanel cpPanel = new CheckpointsPanel(backupService, aliceId);
            waitForSwing();
            JFrame cpFrame = new JFrame();
            cpFrame.setContentPane(cpPanel);
            cpFrame.setSize(800, 600);
            cpFrame.doLayout();
            layoutDeep(cpFrame);

            // Find empty state label: "No checkpoints yet"
            JLabel cpEmptyLbl = findLabelContaining(cpPanel, "no checkpoints yet");
            check("CheckpointsPanel renders 'No checkpoints yet' empty label", cpEmptyLbl != null);

            if (cpEmptyLbl != null) {
                JScrollPane scroll = findComponentOfType(cpPanel, JScrollPane.class);
                check("CheckpointsPanel has JScrollPane", scroll != null);
                if (scroll != null) {
                    JViewport vp = scroll.getViewport();
                    Point lblLocInVp = SwingUtilities.convertPoint(cpEmptyLbl.getParent(), cpEmptyLbl.getX(), cpEmptyLbl.getY(), vp);
                    int lblCenterX = lblLocInVp.x + cpEmptyLbl.getWidth() / 2;
                    int vpCenterX = vp.getWidth() / 2;
                    int lblCenterY = lblLocInVp.y + cpEmptyLbl.getHeight() / 2;
                    int vpCenterY = vp.getHeight() / 2;

                    // Centering tolerances within 15px (accounting for layout margins/insets)
                    boolean hCentered = Math.abs(lblCenterX - vpCenterX) <= 15;
                    boolean vCentered = Math.abs(lblCenterY - vpCenterY) <= 30;
                    check("Checkpoints empty state horizontally centered in available area (dx=" + Math.abs(lblCenterX - vpCenterX) + ")", hCentered);
                    check("Checkpoints empty state vertically centered in available area (dy=" + Math.abs(lblCenterY - vpCenterY) + ")", vCentered);

                    // Resize window and re-verify centering
                    cpFrame.setSize(1024, 768);
                    layoutDeep(cpFrame);
                    Point lblLocResized = SwingUtilities.convertPoint(cpEmptyLbl.getParent(), cpEmptyLbl.getX(), cpEmptyLbl.getY(), vp);
                    lblCenterX = lblLocResized.x + cpEmptyLbl.getWidth() / 2;
                    vpCenterX = vp.getWidth() / 2;
                    lblCenterY = lblLocResized.y + cpEmptyLbl.getHeight() / 2;
                    vpCenterY = vp.getHeight() / 2;
                    check("Checkpoints empty state remains centered after resize (800x600 -> 1024x768)",
                            Math.abs(lblCenterX - vpCenterX) <= 15 && Math.abs(lblCenterY - vpCenterY) <= 30);
                }
            }
            cpFrame.dispose();

            // 2B. SharingPanel with no items: Public, Shared with me, and My shares tabs
            SharingPanel sharingPanel = new SharingPanel(shareService, aliceId);
            JFrame shareFrame = new JFrame();
            shareFrame.setContentPane(sharingPanel);
            shareFrame.setSize(800, 600);
            shareFrame.doLayout();
            layoutDeep(shareFrame);

            // Tab 1: Shared with me (tab index 1)
            sharingPanel.selectTab(1);
            waitForSwing();
            layoutDeep(shareFrame);

            JLabel sharedWithMeEmptyLbl = findLabelContaining(sharingPanel, "nothing shared with you");
            check("SharingPanel 'Shared with me' tab renders 'Nothing Shared With You' label", sharedWithMeEmptyLbl != null);
            if (sharedWithMeEmptyLbl != null) {
                JScrollPane scroll = findComponentOfType(sharingPanel, JScrollPane.class);
                if (scroll != null) {
                    JViewport vp = scroll.getViewport();
                    Point loc = SwingUtilities.convertPoint(sharedWithMeEmptyLbl.getParent(), sharedWithMeEmptyLbl.getX(), sharedWithMeEmptyLbl.getY(), vp);
                    int lblCenterX = loc.x + sharedWithMeEmptyLbl.getWidth() / 2;
                    int vpCenterX = vp.getWidth() / 2;
                    int lblCenterY = loc.y + sharedWithMeEmptyLbl.getHeight() / 2;
                    int vpCenterY = vp.getHeight() / 2;

                    check("Sharing 'Shared with me' empty state horizontally centered (dx=" + Math.abs(lblCenterX - vpCenterX) + ")",
                            Math.abs(lblCenterX - vpCenterX) <= 15);
                    check("Sharing 'Shared with me' empty state vertically centered (dy=" + Math.abs(lblCenterY - vpCenterY) + ")",
                            Math.abs(lblCenterY - vpCenterY) <= 30);

                    // Resize test
                    shareFrame.setSize(1024, 768);
                    layoutDeep(shareFrame);
                    loc = SwingUtilities.convertPoint(sharedWithMeEmptyLbl.getParent(), sharedWithMeEmptyLbl.getX(), sharedWithMeEmptyLbl.getY(), vp);
                    lblCenterX = loc.x + sharedWithMeEmptyLbl.getWidth() / 2;
                    vpCenterX = vp.getWidth() / 2;
                    lblCenterY = loc.y + sharedWithMeEmptyLbl.getHeight() / 2;
                    vpCenterY = vp.getHeight() / 2;
                    check("Sharing 'Shared with me' remains centered after resize",
                            Math.abs(lblCenterX - vpCenterX) <= 15 && Math.abs(lblCenterY - vpCenterY) <= 30);
                }
            }

            // Tab 2: My shares (tab index 2)
            sharingPanel.selectTab(2);
            waitForSwing();
            layoutDeep(shareFrame);

            JLabel mySharesEmptyLbl = findLabelContaining(sharingPanel, "haven't shared anything");
            check("SharingPanel 'My shares' tab renders 'You haven't shared anything' label", mySharesEmptyLbl != null);
            if (mySharesEmptyLbl != null) {
                JScrollPane scroll = findComponentOfType(sharingPanel, JScrollPane.class);
                if (scroll != null) {
                    JViewport vp = scroll.getViewport();
                    Point loc = SwingUtilities.convertPoint(mySharesEmptyLbl.getParent(), mySharesEmptyLbl.getX(), mySharesEmptyLbl.getY(), vp);
                    int lblCenterX = loc.x + mySharesEmptyLbl.getWidth() / 2;
                    int vpCenterX = vp.getWidth() / 2;
                    int lblCenterY = loc.y + mySharesEmptyLbl.getHeight() / 2;
                    int vpCenterY = vp.getHeight() / 2;

                    check("Sharing 'My shares' empty state horizontally centered (dx=" + Math.abs(lblCenterX - vpCenterX) + ")",
                            Math.abs(lblCenterX - vpCenterX) <= 15);
                    check("Sharing 'My shares' empty state vertically centered (dy=" + Math.abs(lblCenterY - vpCenterY) + ")",
                            Math.abs(lblCenterY - vpCenterY) <= 30);

                    // Tab switch back and forth
                    sharingPanel.selectTab(0);
                    waitForSwing();
                    layoutDeep(shareFrame);
                    sharingPanel.selectTab(2);
                    waitForSwing();
                    layoutDeep(shareFrame);

                    JLabel newMySharesEmptyLbl = findLabelContaining(sharingPanel, "haven't shared anything");
                    check("My shares empty label found after tab switch", newMySharesEmptyLbl != null);
                    if (newMySharesEmptyLbl != null) {
                        loc = SwingUtilities.convertPoint(newMySharesEmptyLbl.getParent(), newMySharesEmptyLbl.getX(), newMySharesEmptyLbl.getY(), vp);
                        lblCenterX = loc.x + newMySharesEmptyLbl.getWidth() / 2;
                        lblCenterY = loc.y + newMySharesEmptyLbl.getHeight() / 2;
                    }
                    vpCenterX = vp.getWidth() / 2;
                    lblCenterY = loc.y + mySharesEmptyLbl.getHeight() / 2;
                    vpCenterY = vp.getHeight() / 2;
                    check("Sharing 'My shares' remains centered after tab switching",
                            Math.abs(lblCenterX - vpCenterX) <= 15 && Math.abs(lblCenterY - vpCenterY) <= 30);
                }
            }
            shareFrame.dispose();

            // =========================================================================
            // PART 3: FOLDER-SHARING ELIGIBILITY VERIFICATION
            // =========================================================================
            System.out.println("\n--- Part 3: Folder-Sharing Eligibility Verification ---");

            // Create valid monitored folder on disk for alice
            Path monitoredDiskPath = env.createDirectory("MonitoredRepo");
            Path sub1DiskPath = env.createDirectory("MonitoredRepo/sub1");
            Path sub2DiskPath = env.createDirectory("MonitoredRepo/sub1/sub2");
            Folder validFolder = new Folder(aliceId, "MonitoredRepo", monitoredDiskPath.toString(), env.now());
            folderService.addFolder(validFolder);

            List<Folder> aliceFolders = folderService.getFoldersForUser(aliceId);
            int validFolderId = aliceFolders.stream()
                    .filter(f -> f.getFolderName().equals("MonitoredRepo"))
                    .findFirst().get().getId();

            // Create arbitrary directory on disk that is NOT registered in folders table
            Path arbitraryDiskDir = env.createDirectory("ArbitraryUnmonitoredFolder");

            // Register a folder in folders table pointing to a path that does NOT exist on disk
            Path phantomPath = env.root().resolve("NonExistentDirectoryOnDisk");
            Folder phantomFolder = new Folder(aliceId, "PhantomRepo", phantomPath.toString(), env.now());
            folderService.addFolder(phantomFolder);
            List<Folder> updatedAliceFolders = folderService.getFoldersForUser(aliceId);
            int phantomFolderId = updatedAliceFolders.stream()
                    .filter(f -> f.getFolderName().equals("PhantomRepo"))
                    .findFirst().get().getId();

            // 3A: Test isFolderMonitored helper
            check("Monitored repo root on disk is recognized as monitored",
                    shareService.isFolderMonitored(aliceId, monitoredDiskPath));
            check("Monitored subfolder on disk is recognized as monitored",
                    shareService.isFolderMonitored(aliceId, sub1DiskPath));
            check("Deeply nested monitored subfolder on disk is recognized as monitored",
                    shareService.isFolderMonitored(aliceId, sub2DiskPath));

            check("Arbitrary existing directory on disk is NOT monitored for alice",
                    !shareService.isFolderMonitored(aliceId, arbitraryDiskDir));
            check("Folder registered in SQLite that does not exist on disk is NOT monitored",
                    !shareService.isFolderMonitored(aliceId, phantomPath));
            check("Other user (Bob) does not have Alice's folder monitored",
                    !shareService.isFolderMonitored(bobId, monitoredDiskPath));
            check("Null folder path is safely rejected as not monitored",
                    !shareService.isFolderMonitored(aliceId, null));

            // Specific folderId check
            check("Valid folderId with monitored subfolder path is monitored",
                    shareService.isFolderMonitored(aliceId, validFolderId, sub1DiskPath));
            check("Arbitrary directory with valid folderId is NOT monitored",
                    !shareService.isFolderMonitored(aliceId, validFolderId, arbitraryDiskDir));
            check("Wrong user with valid folderId is NOT monitored",
                    !shareService.isFolderMonitored(bobId, validFolderId, sub1DiskPath));

            // 3B: Test getShareableFolders
            List<ShareService.ShareableFolderTarget> shareable = shareService.getShareableFolders(aliceId);
            check("getShareableFolders returns targets for monitored folder", shareable != null && !shareable.isEmpty());

            boolean hasMonitoredRoot = shareable.stream().anyMatch(t -> t.getFolderId() == validFolderId && t.isRootFolder());
            boolean hasSub1 = shareable.stream().anyMatch(t -> t.getFolderId() == validFolderId && "sub1".equals(t.getSubfolderRelativePath()));
            boolean hasSub2 = shareable.stream().anyMatch(t -> t.getFolderId() == validFolderId && "sub1/sub2".equals(t.getSubfolderRelativePath()));
            boolean hasPhantom = shareable.stream().anyMatch(t -> t.getFolderId() == phantomFolderId);
            boolean hasArbitrary = shareable.stream().anyMatch(t -> t.getAbsolutePath().contains("ArbitraryUnmonitoredFolder"));

            check("Monitored root folder is in shareable list", hasMonitoredRoot);
            check("Monitored sub1 folder is in shareable list", hasSub1);
            check("Monitored sub2 folder is in shareable list", hasSub2);
            check("Non-existent phantom folder is EXCLUDED from shareable list", !hasPhantom);
            check("Arbitrary unmonitored directory is EXCLUDED from shareable list", !hasArbitrary);

            // 3C: Test createFolderShare enforcement
            // 1) Monitored root folder can be shared
            Share validShare = shareService.createFolderShare(aliceId, validFolderId, "", "PUBLIC", null);
            check("Public folder share created successfully for monitored root folder",
                    validShare != null && validShare.isFolderShare());

            // 2) Monitored subfolder can be shared
            Share validSubShare = shareService.createFolderShare(aliceId, validFolderId, "sub1", "PRIVATE", "bob");
            check("Private folder share created successfully for monitored subfolder",
                    validSubShare != null && validSubShare.isFolderShare());

            // 3) Attempt to share non-existent folder on disk fails
            boolean phantomShareRejected = false;
            try {
                shareService.createFolderShare(aliceId, phantomFolderId, "", "PUBLIC", null);
            } catch (IllegalArgumentException e) {
                phantomShareRejected = true;
            }
            check("Creating share for registered folder that does not exist on disk is rejected", phantomShareRejected);

            // 4) Attempt to share non-existent subfolder within monitored folder fails
            boolean nonExistentSubRejected = false;
            try {
                shareService.createFolderShare(aliceId, validFolderId, "sub_does_not_exist", "PUBLIC", null);
            } catch (IllegalArgumentException e) {
                nonExistentSubRejected = true;
            }
            check("Creating share for non-existent subfolder on disk is rejected", nonExistentSubRejected);

            // 5) Attempt directory traversal is rejected
            boolean traversalRejected = false;
            try {
                shareService.createFolderShare(aliceId, validFolderId, "../ArbitraryUnmonitoredFolder", "PUBLIC", null);
            } catch (SecurityException e) {
                traversalRejected = true;
            }
            check("Directory traversal outside monitored root is rejected with SecurityException", traversalRejected);

            // 6) Other user cannot share Alice's monitored folder
            boolean bobUnauthorizedRejected = false;
            try {
                shareService.createFolderShare(bobId, validFolderId, "", "PUBLIC", null);
            } catch (SecurityException e) {
                bobUnauthorizedRejected = true;
            }
            check("Non-owner cannot share another user's monitored folder", bobUnauthorizedRejected);
        } catch (Exception e) {
            e.printStackTrace();
            failed++;
        }

        System.out.println("\n=== SUMMARY ===");
        System.out.println("Passed: " + passed + " | Failed: " + failed);
        System.exit(failed > 0 ? 1 : 0);
    }

    private static List<Component> getAllComponents(Container container) {
        List<Component> list = new ArrayList<>();
        for (Component c : container.getComponents()) {
            list.add(c);
            if (c instanceof Container childContainer) {
                list.addAll(getAllComponents(childContainer));
            }
        }
        return list;
    }

    private static JLabel findLabelContaining(Container container, String substring) {
        for (Component c : getAllComponents(container)) {
            if (c instanceof JLabel lbl) {
                String txt = lbl.getText();
                if (txt != null && txt.toLowerCase().contains(substring.toLowerCase())) {
                    return lbl;
                }
            }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T extends Component> T findComponentOfType(Container container, Class<T> clazz) {
        for (Component c : getAllComponents(container)) {
            if (clazz.isInstance(c)) {
                return (T) c;
            }
        }
        return null;
    }

    private static void layoutDeep(Container container) {
        container.doLayout();
        for (Component c : container.getComponents()) {
            if (c instanceof Container child) {
                layoutDeep(child);
            }
        }
    }
}
