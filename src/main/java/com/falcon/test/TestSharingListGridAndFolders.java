package com.falcon.test;

import com.falcon.components.buttons.FalconButton;
import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Share;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.ShareService;
import com.falcon.ui.workspace.ShareSelectionDialog;
import com.falcon.ui.workspace.SharingPanel;

import javax.swing.*;
import java.awt.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * Comprehensive verification suite for Sharing Tab Feature 1 (List/Grid View)
 * and Feature 2 (Private & Public Folder Sharing with strict path-scoped access control).
 */
public class TestSharingListGridAndFolders {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String label, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  [PASS] " + label);
        } else {
            failed++;
            System.err.println("  [FAIL] " + label);
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== Falcon Sharing: List/Grid View & Folder Sharing Verification ===");

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            int ownerId = createTestUser(env, "alice_owner", "fixture-545813a07a2b@example.invalid", true);
            int recipientFreeId = createTestUser(env, "bob_free", "fixture-efee25b36136@example.invalid", false);
            int recipientPremiumId = createTestUser(env, "carol_prem", "fixture-6231a6478916@example.invalid", true);
            int outsiderId = createTestUser(env, "mallory_outsider", "fixture-005b74a00f10@example.invalid", true);

            Path workspaceRoot = env.root().resolve("workspace_files");
            Path backupsStore = env.root().resolve("local_backups");
            Path downloadsDir = env.root().resolve("downloads");
            Files.createDirectories(workspaceRoot);
            Files.createDirectories(backupsStore);
            Files.createDirectories(downloadsDir);

            // Create monitored root folder "ProjectAlpha" with nested hierarchy and duplicate filenames
            Path projectAlpha = workspaceRoot.resolve("ProjectAlpha");
            Path docsSub = projectAlpha.resolve("docs");
            Path specsDeep = docsSub.resolve("specs");
            Path siblingSecret = projectAlpha.resolve("secret_internal");
            Path emptySubfolder = projectAlpha.resolve("empty_dir");
            Files.createDirectories(specsDeep);
            Files.createDirectories(siblingSecret);
            Files.createDirectories(emptySubfolder);

            // Create second monitored root folder "OtherRepo" outside ProjectAlpha
            Path otherRepo = workspaceRoot.resolve("OtherRepo");
            Files.createDirectories(otherRepo);

            // Populate files (including duplicate "report.txt" in root, docs/, and docs/specs/)
            Path rootReadme = writeText(projectAlpha.resolve("README.md"), "Alpha Root Readme v1");
            Path rootReport = writeText(projectAlpha.resolve("report.txt"), "ROOT_REPORT_CONTENT");
            Path docsReport = writeText(docsSub.resolve("report.txt"), "DOCS_REPORT_CONTENT");
            Path specsReport = writeText(specsDeep.resolve("report.txt"), "SPECS_DEEP_REPORT_CONTENT");
            Path specsArch = writeText(specsDeep.resolve("architecture.txt"), "ARCH_V2_CONTENT");
            Path secretNotes = writeText(siblingSecret.resolve("keys.txt"), "TOP_SECRET_SIBLING_CONTENT");
            Path otherRepoFile = writeText(otherRepo.resolve("outside.txt"), "OUTSIDE_REPO_CONTENT");

            FolderService folderService = new FolderService();
            folderService.addFolder(new Folder(ownerId, "ProjectAlpha", projectAlpha.toString(), env.now()));
            folderService.addFolder(new Folder(ownerId, "OtherRepo", otherRepo.toString(), env.now()));

            Folder alphaFolder = null;
            Folder otherFolder = null;
            for (Folder f : folderService.getFoldersForUser(ownerId)) {
                if ("ProjectAlpha".equals(f.getFolderName())) alphaFolder = f;
                else if ("OtherRepo".equals(f.getFolderName())) otherFolder = f;
            }
            check("Monitored folders created", alphaFolder != null && otherFolder != null);

            // Create local backup snapshots for these files
            int bRootReadme = insertBackupSnapshot(ownerId, alphaFolder.getId(), rootReadme, backupsStore, "readme_v1.bak", 1);
            int bRootReport = insertBackupSnapshot(ownerId, alphaFolder.getId(), rootReport, backupsStore, "root_report_v1.bak", 1);
            int bDocsReport = insertBackupSnapshot(ownerId, alphaFolder.getId(), docsReport, backupsStore, "docs_report_v1.bak", 1);
            int bSpecsReport = insertBackupSnapshot(ownerId, alphaFolder.getId(), specsReport, backupsStore, "specs_report_v1.bak", 1);
            int bSpecsArch = insertBackupSnapshot(ownerId, alphaFolder.getId(), specsArch, backupsStore, "specs_arch_v2.bak", 2);
            int bSecretNotes = insertBackupSnapshot(ownerId, alphaFolder.getId(), secretNotes, backupsStore, "secret_keys_v1.bak", 1);
            int bOutsideFile = insertBackupSnapshot(ownerId, otherFolder.getId(), otherRepoFile, backupsStore, "outside_v1.bak", 1);

            ShareService shareService = new ShareService(IsolatedTestEnv.unconfiguredStorage());

            // -----------------------------------------------------------------
            // 1. Existing single-file sharing still works
            // -----------------------------------------------------------------
            System.out.println("\n--- 1. Existing Single-File Sharing Regression Check ---");
            Share filePublicShare = shareService.createShare(ownerId, bRootReadme, "PUBLIC", null);
            Share filePrivateShare = shareService.createShare(ownerId, bRootReadme, "PRIVATE", "bob_free");
            check("Single-file public share created", filePublicShare != null && !filePublicShare.isFolderShare());
            check("Single-file private share created", filePrivateShare != null && !filePrivateShare.isFolderShare());

            Path singleFileDest = downloadsDir.resolve("single_readme.md");
            boolean singleOk = shareService.downloadSharedBackup(recipientFreeId, filePrivateShare.getId(), singleFileDest, true);
            check("Private recipient can download single-file share",
                    singleOk && "Alpha Root Readme v1".equals(Files.readString(singleFileDest, StandardCharsets.UTF_8)));

            // -----------------------------------------------------------------
            // 2. Discover shareable folders (root + nested subfolders + empty folder)
            // -----------------------------------------------------------------
            System.out.println("\n--- 2. Shareable Folders Discovery ---");
            final int alphaFolderId = alphaFolder.getId();
            List<ShareService.ShareableFolderTarget> targets = shareService.getShareableFolders(ownerId);
            check("Shareable folders discovered", targets != null && !targets.isEmpty());
            boolean foundRootAlpha = targets.stream().anyMatch(t -> t.getFolderId() == alphaFolderId && t.isRootFolder());
            boolean foundDocsSub = targets.stream().anyMatch(t -> t.getFolderId() == alphaFolderId && "docs".equals(t.getSubfolderRelativePath()));
            boolean foundSpecsDeep = targets.stream().anyMatch(t -> t.getFolderId() == alphaFolderId && "docs/specs".equals(t.getSubfolderRelativePath()));
            boolean foundEmptyDir = targets.stream().anyMatch(t -> t.getFolderId() == alphaFolderId && "empty_dir".equals(t.getSubfolderRelativePath()));
            check("Root folder 'ProjectAlpha' is listed as shareable", foundRootAlpha);
            check("Nested subfolder 'docs' is listed as shareable", foundDocsSub);
            check("Deeply nested subfolder 'docs/specs' is listed as shareable", foundSpecsDeep);
            check("Empty physical subfolder 'empty_dir' is listed as shareable", foundEmptyDir);

            // -----------------------------------------------------------------
            // 3. Private & Public Folder Sharing (Root & Nested Subfolder)
            // -----------------------------------------------------------------
            System.out.println("\n--- 3. Private & Public Folder Share Creation & Duplicate Filename Resolution ---");
            // Share nested subfolder "docs" privately with bob_free
            Share privateDocsShare = shareService.createFolderShare(ownerId, alphaFolder.getId(), "docs", "PRIVATE", "bob_free");
            check("Private folder share created for subfolder 'docs'",
                    privateDocsShare != null && privateDocsShare.isFolderShare() && "PRIVATE".equals(privateDocsShare.getVisibility()));
            check("Private folder share display name is 'docs' and parent context references 'ProjectAlpha'",
                    privateDocsShare != null && "docs".equals(privateDocsShare.getFileName())
                            && privateDocsShare.getFolderName() != null
                            && privateDocsShare.getFolderName().startsWith("ProjectAlpha"));

            // Share entire root folder "ProjectAlpha" publicly
            Share publicAlphaShare = shareService.createFolderShare(ownerId, alphaFolder.getId(), "", "PUBLIC", null);
            check("Public folder share created for root folder 'ProjectAlpha'",
                    publicAlphaShare != null && publicAlphaShare.isFolderShare() && "PUBLIC".equals(publicAlphaShare.getVisibility()));

            // Verify contents of private 'docs' folder share for bob_free
            List<ShareService.FolderShareItem> docsItems = shareService.getFolderShareContents(recipientFreeId, privateDocsShare.getId());
            check("Private 'docs' share contains exactly 3 files (report.txt, specs/architecture.txt, specs/report.txt)",
                    docsItems.size() == 3);
            check("Private 'docs' share includes 'report.txt' at relative root",
                    docsItems.stream().anyMatch(i -> "report.txt".equals(i.getRelativePath())));
            check("Private 'docs' share includes 'specs/report.txt' in nested subfolder",
                    docsItems.stream().anyMatch(i -> "specs/report.txt".equals(i.getRelativePath())));
            check("Private 'docs' share excludes root README.md and sibling secret_internal/keys.txt",
                    docsItems.stream().noneMatch(i -> i.getRelativePath().contains("README") || i.getRelativePath().contains("keys.txt")));

            // Verify duplicate filenames ("report.txt" in docs vs "specs/report.txt" in docs/specs) resolve distinct contents
            Path dlDocsReport = downloadsDir.resolve("from_docs_report.txt");
            Path dlSpecsReport = downloadsDir.resolve("from_specs_report.txt");
            boolean okDocsReport = shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), "report.txt", dlDocsReport, true);
            boolean okSpecsReport = shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), "specs/report.txt", dlSpecsReport, true);
            check("Downloading 'report.txt' from 'docs' share returns DOCS_REPORT_CONTENT",
                    okDocsReport && "DOCS_REPORT_CONTENT".equals(Files.readString(dlDocsReport, StandardCharsets.UTF_8)));
            check("Downloading 'specs/report.txt' from 'docs' share returns SPECS_DEEP_REPORT_CONTENT",
                    okSpecsReport && "SPECS_DEEP_REPORT_CONTENT".equals(Files.readString(dlSpecsReport, StandardCharsets.UTF_8)));

            // Download entire private folder share and verify nested directory tree is preserved
            Path fullDocsExtract = downloadsDir.resolve("extracted_docs_folder");
            boolean fullDocsOk = shareService.downloadSharedFolder(recipientFreeId, privateDocsShare.getId(), fullDocsExtract, true);
            check("Entire private folder download succeeded", fullDocsOk);
            check("Extracted folder preserves root 'report.txt' and nested 'specs/report.txt' + 'specs/architecture.txt'",
                    Files.exists(fullDocsExtract.resolve("report.txt"))
                            && Files.exists(fullDocsExtract.resolve("specs/report.txt"))
                            && Files.exists(fullDocsExtract.resolve("specs/architecture.txt"))
                            && "ARCH_V2_CONTENT".equals(Files.readString(fullDocsExtract.resolve("specs/architecture.txt"), StandardCharsets.UTF_8)));

            // Verify public folder share access (view allowed for free user, download blocked for free user, download allowed for premium user)
            List<ShareService.FolderShareItem> publicItems = shareService.getPublicFolderShareContents(recipientFreeId, publicAlphaShare.getShareToken());
            check("Public root folder share lists all 6 files in ProjectAlpha", publicItems.size() == 6);

            Path freeViewTemp = downloadsDir.resolve("free_view_readme.md");
            boolean freeViewOk = shareService.downloadPublicFolderItem(recipientFreeId, publicAlphaShare.getShareToken(), "README.md", freeViewTemp, false);
            check("Free user can view (isDownload=false) item in public folder share", freeViewOk);

            Path freeDlAttempt = downloadsDir.resolve("free_dl_blocked.md");
            boolean freeDlBlockedWithLimit = false;
            try {
                shareService.downloadPublicFolderItem(recipientFreeId, publicAlphaShare.getShareToken(), "README.md", freeDlAttempt, true);
            } catch (Exception e) {
                if ("FREE_PLAN_LIMIT".equals(e.getMessage())) {
                    freeDlBlockedWithLimit = true;
                }
            }
            check("Free user is blocked from downloading (isDownload=true) public folder item with FREE_PLAN_LIMIT",
                    freeDlBlockedWithLimit && "FREE_PLAN_LIMIT".equals(shareService.getLastFailureReason()));

            Path premFolderExtract = downloadsDir.resolve("premium_public_alpha");
            boolean premDlOk = shareService.downloadPublicFolder(recipientPremiumId, publicAlphaShare.getShareToken(), premFolderExtract, true);
            check("Premium user can download entire public folder share",
                    premDlOk
                            && Files.exists(premFolderExtract.resolve("README.md"))
                            && Files.exists(premFolderExtract.resolve("docs/report.txt"))
                            && Files.exists(premFolderExtract.resolve("docs/specs/report.txt")));

            // -----------------------------------------------------------------
            // 4. Strict Security & Path Traversal / Scope Enforcement
            // -----------------------------------------------------------------
            System.out.println("\n--- 4. Security & Boundary Enforcement (Outside Folder / Traversal / Unauthorized User) ---");
            Path hackTarget = downloadsDir.resolve("hacked.txt");

            // Unauthorized third party trying to read or download private folder share
            List<ShareService.FolderShareItem> outsiderList = shareService.getFolderShareContents(outsiderId, privateDocsShare.getId());
            boolean outsiderItemDl = shareService.downloadSharedFolderItem(outsiderId, privateDocsShare.getId(), "report.txt", hackTarget, true);
            boolean outsiderFolderDl = shareService.downloadSharedFolder(outsiderId, privateDocsShare.getId(), downloadsDir.resolve("outsider_dir"), true);
            check("Outsider cannot list private folder share contents", outsiderList.isEmpty());
            check("Outsider cannot download file from private folder share", !outsiderItemDl && !Files.exists(hackTarget));
            check("Outsider cannot download private folder", !outsiderFolderDl);

            // Authorized recipient ('bob_free' has access ONLY to 'ProjectAlpha/docs') attempting to escape into parent or sibling folder
            boolean traversal1 = shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), "../README.md", hackTarget, true);
            boolean traversal2 = shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), "../secret_internal/keys.txt", hackTarget, true);
            boolean traversal3 = shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), "..\\secret_internal\\keys.txt", hackTarget, true);
            boolean absoluteAttempt = shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), secretNotes.toString(), hackTarget, true);
            check("Path traversal '../README.md' is rejected", !traversal1 && !Files.exists(hackTarget));
            check("Path traversal '../secret_internal/keys.txt' is rejected", !traversal2 && !Files.exists(hackTarget));
            check("Backslash traversal '..\\secret_internal\\keys.txt' is rejected", !traversal3 && !Files.exists(hackTarget));
            check("Absolute path request is rejected", !absoluteAttempt && !Files.exists(hackTarget));

            // Attempt to download by backupId of a file outside the shared 'docs' subfolder (e.g. root README, sibling secret keys, or OtherRepo file)
            boolean parentBackupById = shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), bRootReadme, hackTarget, true);
            boolean siblingBackupById = shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), bSecretNotes, hackTarget, true);
            boolean otherRepoBackupById = shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), bOutsideFile, hackTarget, true);
            boolean validNestedBackupById = shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), bSpecsArch, hackTarget, true);
            check("Requesting parent folder backupId via subfolder share is denied", !parentBackupById);
            check("Requesting sibling folder backupId via subfolder share is denied", !siblingBackupById);
            check("Requesting another repository's backupId via folder share is denied", !otherRepoBackupById);
            check("Requesting valid nested backupId within shared subfolder succeeds",
                    validNestedBackupById && "ARCH_V2_CONTENT".equals(Files.readString(hackTarget, StandardCharsets.UTF_8)));
            Files.deleteIfExists(hackTarget);

            // -----------------------------------------------------------------
            // 5. Empty Folder Share & Rename/Move/Delete Edge Cases
            // -----------------------------------------------------------------
            System.out.println("\n--- 5. Empty Folders & Rename/Move/Delete Handling ---");
            Share emptyFolderShare = shareService.createFolderShare(ownerId, alphaFolder.getId(), "empty_dir", "PRIVATE", "bob_free");
            check("Empty folder share created cleanly", emptyFolderShare != null && emptyFolderShare.isFolderShare());
            List<ShareService.FolderShareItem> emptyContents = shareService.getFolderShareContents(recipientFreeId, emptyFolderShare.getId());
            check("Empty folder share returns 0 items without throwing", emptyContents != null && emptyContents.isEmpty());
            Path emptyDlDir = downloadsDir.resolve("empty_downloaded");
            boolean emptyDlOk = shareService.downloadSharedFolder(recipientFreeId, emptyFolderShare.getId(), emptyDlDir, true);
            check("Downloading empty folder share creates destination directory cleanly",
                    emptyDlOk && Files.isDirectory(emptyDlDir));

            // Create a monitored file inside 'docs' without a separate local backup snapshot (backup_path = null),
            // An unarchived working file must stay out of a folder share before and after deletion.
            Path ephemeralFile = writeText(docsSub.resolve("ephemeral.txt"), "LIVE_DISK_ONLY");
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement ps = conn.prepareStatement(
                         "INSERT INTO backups(user_id, folder_id, file_name, original_path, backup_path, remote_path, event_type, version, upload_status, created_at) VALUES(?, ?, 'ephemeral.txt', ?, NULL, NULL, 'CREATED', 1, 'PENDING', '2026-10-18 12:05:00')")) {
                ps.setInt(1, ownerId);
                ps.setInt(2, alphaFolder.getId());
                ps.setString(3, ephemeralFile.toAbsolutePath().normalize().toString());
                ps.executeUpdate();
            }
            List<ShareService.FolderShareItem> withEphemeral = shareService.getFolderShareContents(recipientFreeId, privateDocsShare.getId());
            check("Unarchived working file is excluded from the shared folder",
                    withEphemeral.stream().noneMatch(i -> "ephemeral.txt".equals(i.getRelativePath())));
            Files.deleteIfExists(ephemeralFile);
            List<ShareService.FolderShareItem> afterDeleteEphemeral = shareService.getFolderShareContents(recipientFreeId, privateDocsShare.getId());
            check("Deleted unbacked-up file is no longer listed in shared folder",
                    afterDeleteEphemeral.stream().noneMatch(i -> "ephemeral.txt".equals(i.getRelativePath())));
            Path deletedOut = downloadsDir.resolve("deleted_ephemeral.txt");
            boolean dlDeleted = shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), "ephemeral.txt", deletedOut, true);
            check("Attempting to download deleted unbacked-up file fails cleanly without creating corrupt file",
                    !dlDeleted && !Files.exists(deletedOut));

            // If a backed-up file is deleted from live disk, its backed-up snapshot inside the shared folder remains safely downloadable
            Files.deleteIfExists(docsReport);
            Path dlBackedUpAfterDiskDelete = downloadsDir.resolve("docs_report_from_snapshot.txt");
            boolean snapshotFallbackOk = shareService.downloadSharedFolderItem(
                    recipientFreeId, privateDocsShare.getId(), "report.txt", dlBackedUpAfterDiskDelete, true);
            check("Backed-up file inside shared folder still downloads from local backup snapshot after live file removal",
                    snapshotFallbackOk && "DOCS_REPORT_CONTENT".equals(Files.readString(dlBackedUpAfterDiskDelete, StandardCharsets.UTF_8)));

            // -----------------------------------------------------------------
            // 6. Revocation of Private & Public Folder Shares
            // -----------------------------------------------------------------
            System.out.println("\n--- 6. Folder Share Revocation ---");
            boolean outsiderRevoke = shareService.revokeShare(outsiderId, privateDocsShare.getId());
            check("Non-owner cannot revoke folder share", !outsiderRevoke);

            boolean ownerRevokePriv = shareService.revokeShare(ownerId, privateDocsShare.getId());
            check("Owner revoked private folder share", ownerRevokePriv);
            check("Revoked private folder share returns empty contents for recipient",
                    shareService.getFolderShareContents(recipientFreeId, privateDocsShare.getId()).isEmpty());
            check("Revoked private folder share rejects item download",
                    !shareService.downloadSharedFolderItem(recipientFreeId, privateDocsShare.getId(), "report.txt", downloadsDir.resolve("after_revoke.txt"), true));
            check("Revoked private folder share rejects whole-folder download",
                    !shareService.downloadSharedFolder(recipientFreeId, privateDocsShare.getId(), downloadsDir.resolve("after_revoke_dir"), true));

            // Re-create active private folder share for UI testing before revoking public share
            Share activePrivFolderForUi = shareService.createFolderShare(ownerId, alphaFolder.getId(), "docs", "PRIVATE", "bob_free");
            check("Re-created active private folder share for UI tests", activePrivFolderForUi != null);

            // -----------------------------------------------------------------
            // 7. Feature 1 & 2 UI Verification: List/Grid Toggle, Persistence, Cards, Rows & Narrow Layout
            // -----------------------------------------------------------------
            System.out.println("\n--- 7. SharingPanel List/Grid View UI & Folder Share Presentation ---");
            SwingUtilities.invokeAndWait(() -> {
                SharingPanel panel = new SharingPanel(shareService, recipientFreeId);
                panel.setSize(960, 640);
                panel.doLayout();

                // Default / initial mode check and toggle to GRID
                panel.setViewMode(SharingPanel.ViewMode.LIST);
                panel.refreshSync();
                check("SharingPanel switches to LIST view", panel.getViewMode() == SharingPanel.ViewMode.LIST && !panel.isGridView());
                check("Public tab in LIST view displays both file and folder shares",
                        panel.getCurrentShares().size() >= 2
                                && panel.getCurrentShares().stream().anyMatch(Share::isFolderShare)
                                && panel.getCurrentShares().stream().anyMatch(s -> !s.isFolderShare()));

                List<JPanel> listRowsPublic = findNamedPanelsWithPrefix(panel, "shareRow_");
                check("LIST view renders shareRow_ components for each public share", listRowsPublic.size() == panel.getCurrentShares().size());

                // Verify free-plan user has Download buttons disabled on Public tab in LIST view
                FalconButton pubDlBtnList = findButtonByName(panel, "downloadBtn_" + publicAlphaShare.getId());
                FalconButton pubBrowseBtnList = findButtonByName(panel, "viewBtn_" + publicAlphaShare.getId());
                check("Public folder share in LIST view has 'Browse' button enabled",
                        pubBrowseBtnList != null && "Browse".equals(pubBrowseBtnList.getText()) && pubBrowseBtnList.isEnabled());
                check("Public folder share in LIST view disables 'Download' button for free user",
                        pubDlBtnList != null && !pubDlBtnList.isEnabled());

                // Switch to GRID view and verify persistence
                panel.setViewMode(SharingPanel.ViewMode.GRID);
                check("SharingPanel switches to GRID view", panel.getViewMode() == SharingPanel.ViewMode.GRID && panel.isGridView());

                List<JPanel> gridCardsPublic = findNamedPanelsWithPrefix(panel, "shareCard_");
                check("GRID view renders shareCard_ components for each public share", gridCardsPublic.size() == panel.getCurrentShares().size());

                FalconButton pubDlBtnGrid = findButtonByName(panel, "downloadBtn_" + publicAlphaShare.getId());
                FalconButton pubBrowseBtnGrid = findButtonByName(panel, "viewBtn_" + publicAlphaShare.getId());
                check("Public folder share in GRID view preserves 'Browse' action",
                        pubBrowseBtnGrid != null && "Browse".equals(pubBrowseBtnGrid.getText()) && pubBrowseBtnGrid.isEnabled());
                check("Public folder share in GRID view preserves free-plan 'Download' restriction",
                        pubDlBtnGrid != null && !pubDlBtnGrid.isEnabled());

                // Verify view preference persists when a new SharingPanel is instantiated
                SharingPanel secondPanelInstance = new SharingPanel(shareService, recipientFreeId);
                check("Selected GRID view mode persists across SharingPanel instances",
                        secondPanelInstance.getViewMode() == SharingPanel.ViewMode.GRID);

                // Switch to Tab 1 ("Shared Privately With Me") in GRID view
                panel.selectTab(1);
                panel.refreshSync();
                List<JPanel> gridCardsPrivate = findNamedPanelsWithPrefix(panel, "shareCard_");
                check("Private tab in GRID view renders private file & folder cards",
                        gridCardsPrivate.size() >= 2
                                && panel.getCurrentShares().stream().anyMatch(Share::isFolderShare));
                FalconButton privDlBtnGrid = findButtonByName(panel, "downloadBtn_" + activePrivFolderForUi.getId());
                check("Private folder share in GRID view enables 'Download' button for recipient",
                        privDlBtnGrid != null && privDlBtnGrid.isEnabled());

                // Test narrow window responsiveness (e.g. 420px width) to ensure cards and buttons are not clipped
                panel.setSize(420, 640);
                panel.doLayout();
                layoutRecursively(panel);
                JPanel gridContainer = findPanelByName(panel, "sharesGridContainer");
                boolean cardsFitWithoutClipping = true;
                if (gridContainer != null) {
                    for (Component comp : gridContainer.getComponents()) {
                        if (comp.getWidth() < 200 || comp.getX() + comp.getWidth() > gridContainer.getWidth() + 2) {
                            cardsFitWithoutClipping = false;
                        }
                    }
                } else {
                    cardsFitWithoutClipping = false;
                }
                check("Narrow window (420px) lays out GRID cards in a single responsive column without horizontal clipping",
                        cardsFitWithoutClipping);

                // Check owner's "My Shares" tab (Tab 2) in both GRID and LIST views
                SharingPanel ownerPanel = new SharingPanel(shareService, ownerId);
                ownerPanel.setSize(960, 640);
                ownerPanel.selectTab(2);
                ownerPanel.refreshSync();
                List<JPanel> ownerCards = findNamedPanelsWithPrefix(ownerPanel, "shareCard_");
                check("Owner 'My Shares' tab renders cards in persisted GRID view", ownerCards.size() >= 3);
                FalconButton revokeBtnGrid = findButtonByName(ownerPanel, "revokeBtn_" + activePrivFolderForUi.getId());
                FalconButton removeBtnGrid = findButtonByName(ownerPanel, "removeBtn_" + privateDocsShare.getId());
                check("Active folder share in 'My Shares' GRID view has 'Revoke' button", revokeBtnGrid != null);
                check("Revoked folder share in 'My Shares' GRID view has 'Remove' button", removeBtnGrid != null);

                // Reset default view mode back to LIST and verify
                ownerPanel.setViewMode(SharingPanel.ViewMode.LIST);
                List<JPanel> ownerRows = findNamedPanelsWithPrefix(ownerPanel, "shareRow_");
                check("Owner 'My Shares' tab switches back to LIST view cleanly", ownerRows.size() == ownerCards.size());

                // Verify ShareSelectionDialog folder constructor builds cleanly
                ShareSelectionDialog folderDialog = new ShareSelectionDialog(null, targets);
                check("ShareSelectionDialog folder mode initializes cleanly", folderDialog.getSelectedFolder() == null);
                folderDialog.dispose();
            });

            // Test 8: Forged folder_manifest_json (cross-user backup_id / remote_path / traversal) is rejected
            Share tamperedManifestShare = new Share(
                    99991, ownerId, 0, "PRIVATE", recipientFreeId, "VIEW_DOWNLOAD",
                    null, "2026-10-18 12:00:00", "ACTIVE"
            );
            tamperedManifestShare.setTargetType("FOLDER");
            tamperedManifestShare.setFolderId(0); // force fallback to deserializeFolderManifest
            tamperedManifestShare.setSharedFolderPath(docsSub.toString());
            String forgedManifest = "["
                    + "{\"backup_id\":" + bOutsideFile + ",\"file_name\":\"forged_outside.txt\",\"relative_path\":\"forged_outside.txt\",\"version\":1,\"created_at\":\"2026-10-18\",\"remote_path\":\"users/" + outsiderId + "/backups/outsider_v1.bak\",\"original_path\":\"" + otherRepoFile.toString().replace("\\", "\\\\") + "\"},"
                    + "{\"backup_id\":" + bRootReport + ",\"file_name\":\"escaped_root.txt\",\"relative_path\":\"../report.txt\",\"version\":1,\"created_at\":\"2026-10-18\",\"remote_path\":\"users/" + ownerId + "/backups/root_report_v1.bak\",\"original_path\":\"" + rootReport.toString().replace("\\", "\\\\") + "\"},"
                    + "{\"backup_id\":0,\"file_name\":\"forged_cloud.txt\",\"relative_path\":\"forged_cloud.txt\",\"version\":1,\"created_at\":\"2026-10-18\",\"remote_path\":\"users/99999/backups/secret.bak\",\"original_path\":\"" + docsSub.resolve("forged_cloud.txt").toString().replace("\\", "\\\\") + "\"}"
                    + "]";
            tamperedManifestShare.setFolderManifestJson(forgedManifest);
            List<ShareService.FolderShareItem> tamperedItems = shareService.resolveActiveFolderShareItems(tamperedManifestShare);
            check("Forged folder_manifest_json entries (outside-folder backup_id, other user's remote_path, traversal path) are all rejected",
                    tamperedItems.isEmpty());

            // Finally revoke public folder share and verify access is blocked
            boolean pubRevoked = shareService.revokeShare(ownerId, publicAlphaShare.getId());
            check("Owner revoked public folder share", pubRevoked);
            check("Revoked public folder share denies content listing",
                    shareService.getPublicFolderShareContents(recipientPremiumId, publicAlphaShare.getShareToken()).isEmpty());
            check("Revoked public folder share denies download",
                    !shareService.downloadPublicFolder(recipientPremiumId, publicAlphaShare.getShareToken(), downloadsDir.resolve("revoked_pub_alpha"), true));
        }

        System.out.println("\n=== Summary: " + passed + " passed, " + failed + " failed ===");
        if (failed > 0) {
            System.exit(1);
        }
    }

    private static Path writeText(Path file, String content) throws Exception {
        if (file.getParent() != null) {
            Files.createDirectories(file.getParent());
        }
        Files.writeString(file, content, StandardCharsets.UTF_8);
        return file;
    }

    private static int createTestUser(IsolatedTestEnv env, String username, String email, boolean isPremium) throws Exception {
        int id = env.createUser(username, email);
        if (isPremium) {
            try (Connection conn = DatabaseManager.getConnection();
                 PreparedStatement ps = conn.prepareStatement("UPDATE users SET is_premium = 1 WHERE id = ?")) {
                ps.setInt(1, id);
                ps.executeUpdate();
            }
        }
        return id;
    }

    private static int insertBackupSnapshot(int userId, int folderId, Path liveFile, Path backupsStore, String snapName, int version) throws Exception {
        Path snapFile = backupsStore.resolve(snapName);
        Files.copy(liveFile, snapFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        String sql = """
            INSERT INTO backups(user_id, folder_id, file_name, original_path, backup_path, remote_path, event_type, version, upload_status, created_at)
            VALUES(?, ?, ?, ?, ?, ?, 'CREATED', ?, 'UPLOADED', '2026-10-18 12:00:00')
        """;
        try (Connection conn = DatabaseManager.getConnection();
             PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setInt(1, userId);
            ps.setInt(2, folderId);
            ps.setString(3, liveFile.getFileName().toString());
            ps.setString(4, liveFile.toAbsolutePath().normalize().toString());
            ps.setString(5, snapFile.toAbsolutePath().normalize().toString());
            ps.setString(6, "users/" + userId + "/backups/" + snapName);
            ps.setInt(7, version);
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (rs.next()) return rs.getInt(1);
            }
        }
        throw new IllegalStateException("Could not save backup id for " + liveFile);
    }

    private static void layoutRecursively(Container container) {
        container.doLayout();
        for (Component c : container.getComponents()) {
            if (c instanceof Container) {
                layoutRecursively((Container) c);
            }
        }
    }

    private static JPanel findPanelByName(Container root, String name) {
        for (Component c : root.getComponents()) {
            if (c instanceof JPanel && name.equals(c.getName())) {
                return (JPanel) c;
            }
            if (c instanceof Container) {
                JPanel found = findPanelByName((Container) c, name);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static List<JPanel> findNamedPanelsWithPrefix(Container root, String prefix) {
        List<JPanel> matches = new ArrayList<>();
        collectNamedPanelsWithPrefix(root, prefix, matches);
        return matches;
    }

    private static void collectNamedPanelsWithPrefix(Container root, String prefix, List<JPanel> out) {
        for (Component c : root.getComponents()) {
            if (c instanceof JPanel && c.getName() != null && c.getName().startsWith(prefix)) {
                out.add((JPanel) c);
            }
            if (c instanceof Container) {
                collectNamedPanelsWithPrefix((Container) c, prefix, out);
            }
        }
    }

    private static FalconButton findButtonByName(Container root, String name) {
        for (Component c : root.getComponents()) {
            if (c instanceof FalconButton && name.equals(c.getName())) {
                return (FalconButton) c;
            }
            if (c instanceof Container) {
                FalconButton found = findButtonByName((Container) c, name);
                if (found != null) return found;
            }
        }
        return null;
    }
}
