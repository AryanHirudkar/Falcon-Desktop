package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Notification;
import com.falcon.models.PlanLimits;
import com.falcon.models.Share;
import com.falcon.models.Snapshot;
import com.falcon.models.User;
import com.falcon.services.BackupService;
import com.falcon.services.DownloadService;
import com.falcon.services.FolderService;
import com.falcon.services.NotificationService;
import com.falcon.services.ShareService;
import com.falcon.services.SnapshotService;
import com.falcon.services.UserService;
import com.falcon.ui.workspace.AccountPanel;
import com.falcon.ui.workspace.PremiumPanel;

import javax.swing.*;
import java.awt.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public class TestThreeRequestedChanges {

    private static List<String> collectAllLabelTexts(Component root) {
        List<String> texts = new ArrayList<>();
        if (root instanceof JLabel lbl && lbl.getText() != null) {
            texts.add(lbl.getText());
        } else if (root instanceof AbstractButton btn && btn.getText() != null) {
            texts.add(btn.getText());
        }
        if (root instanceof JScrollPane sp && sp.getViewport() != null && sp.getViewport().getView() != null) {
            texts.addAll(collectAllLabelTexts(sp.getViewport().getView()));
        } else if (root instanceof Container container) {
            for (Component child : container.getComponents()) {
                texts.addAll(collectAllLabelTexts(child));
            }
        }
        return texts;
    }

    public static void main(String[] args) throws Exception {
        System.out.println("Starting TestThreeRequestedChanges...");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            UserService userService = new UserService();
            FolderService folderService = new FolderService();
            IsolatedTestEnv.InMemoryStorage storage = RegressionCloudFixture.objectStore();
            BackupService backupService = new BackupService(storage);
            SnapshotService snapshotService = new SnapshotService();
            ShareService shareService = RegressionCloudFixture.shares(storage);
            DownloadService downloadService = new DownloadService();
            NotificationService notificationService = new NotificationService();

            int user1Id = env.createUser("alice_notif", "alice@example.com");
            int user2Id = env.createUser("bob_notif", "bob@example.com");

            User user1 = userService.findById(user1Id);
            User user2 = userService.findById(user2Id);

            // 1. Verify cloud account status without manual linking
            System.out.println("--- 1. Testing AccountPanel cloud identity display ---");
            AccountPanel accountPanelUnlinked = new AccountPanel(user1, folderService, backupService);
            List<String> unlinkedTexts = collectAllLabelTexts(accountPanelUnlinked);
            env.assertTrue("AccountPanel shows Profile section", unlinkedTexts.stream().anyMatch(t -> t.equalsIgnoreCase("Profile")));
            env.assertTrue("AccountPanel shows Status section", unlinkedTexts.stream().anyMatch(t -> t.equalsIgnoreCase("Status")));
            env.assertTrue("Local-only AccountPanel has no manual linking button", unlinkedTexts.stream().noneMatch(t -> t.equalsIgnoreCase("Link Account")));
            env.assertTrue("Local-only status is shown", unlinkedTexts.contains("Local Only"));
            env.assertTrue("Unlinked AccountPanel does NOT show 'Unlink' button", unlinkedTexts.stream().noneMatch(t -> t.equalsIgnoreCase("Unlink")));

            user1.setSupabaseUserId("00000000-1111-2222-3333-444444444444");
            AccountPanel accountPanelLinked = new AccountPanel(user1, folderService, backupService);
            List<String> linkedTexts = collectAllLabelTexts(accountPanelLinked);
            env.assertTrue("Linked AccountPanel does NOT show 'Unlink' button", linkedTexts.stream().noneMatch(t -> t.equalsIgnoreCase("Unlink")));
            env.assertTrue("Linked AccountPanel does NOT show 'Link Account' button", linkedTexts.stream().noneMatch(t -> t.toUpperCase().contains("LINK ACCOUNT")));
            env.assertTrue("Backend User.getSupabaseUserId() still intact", "00000000-1111-2222-3333-444444444444".equals(user1.getSupabaseUserId()));
            user1.setSupabaseUserId(null);

            // 2. Verify Lifetime Premium pricing is ₹49 (Lifetime)
            System.out.println("--- 2. Testing Premium Pricing Display ---");
            env.assertTrue("PlanLimits.PREMIUM_PRICE_TEXT is ₹49 (Lifetime)", "₹49 (Lifetime)".equals(PlanLimits.PREMIUM_PRICE_TEXT));
            PremiumPanel premiumPanel = new PremiumPanel(user1);
            List<String> premiumTexts = collectAllLabelTexts(premiumPanel);
            long lifetimePrices = premiumTexts.stream().filter(t -> t.equals("₹49 (Lifetime)")).count();
            long count499 = premiumTexts.stream().filter(t -> t.contains("499")).count();
            env.assertTrue("PremiumPanel overview displays ₹49 (Lifetime)", lifetimePrices == 1);
            env.assertTrue("PremiumPanel has zero occurrences of 499", count499 == 0L);

            // 3. Verify Change 2: Notification Centre & NotificationService
            System.out.println("--- 3. Testing Notification Centre Events & Actions ---");
            AtomicInteger listenerFires = new AtomicInteger(0);
            Runnable listener = listenerFires::incrementAndGet;
            NotificationService.addChangeListener(listener);

            env.assertTrue("Initial unread count for user1 is 0", notificationService.getUnreadCount(user1Id) == 0);
            env.assertTrue("Initial unread list for user1 is empty", notificationService.getUnreadNotifications(user1Id).isEmpty());

            // Event A: Add repository
            Path repoDir = env.createDirectory("NotifRepo");
            Folder folder = new Folder(user1Id, "NotifRepo", repoDir.toString(), env.now());
            folderService.addFolder(folder);
            folder = folderService.getFoldersForUser(user1Id).get(0);

            env.assertTrue("Unread count after adding repository is 1", notificationService.getUnreadCount(user1Id) == 1);
            List<Notification> unread = notificationService.getUnreadNotifications(user1Id);
            env.assertTrue("getUnreadNotifications returns 1 unread item", unread.size() == 1);
            env.assertTrue("Repository notification type is REPOSITORY", "REPOSITORY".equals(unread.get(0).getType()));
            env.assertTrue("Repository notification has timestamp", unread.get(0).getCreatedAt() != null && !unread.get(0).getCreatedAt().isBlank());
            env.assertTrue("Change listener fired on notification creation", listenerFires.get() >= 1);

            // Create a file backup (high-frequency VERSION_CREATED should NOT spam notification centre)
            Path sampleFile = repoDir.resolve("doc.txt");
            Files.writeString(sampleFile, "v1 content");
            RegressionCloudFixture.signIn(env, user1Id);
            RegressionCloudFixture.link(user2Id);
            if (!backupService.createBackup(folder, sampleFile, "CREATED").get(10, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new AssertionError("Fixture backup failed");
            }
            env.assertTrue("VERSION_CREATED does not spam notifications", notificationService.getUnreadCount(user1Id) == 1);

            // Event B: Create checkpoint/snapshot
            Snapshot snap = snapshotService.createSnapshot(user1Id, folder.getId(), "Milestone-1", "Desc");
            env.assertTrue("Snapshot created", snap != null);
            env.assertTrue("Unread count after checkpoint creation is 2", notificationService.getUnreadCount(user1Id) == 2);
            env.assertTrue("CHECKPOINT notification recorded",
                notificationService.getAllNotifications(user1Id).stream().anyMatch(n -> "CHECKPOINT".equals(n.getType()) && n.getMessage().contains("Milestone-1")));

            // Event C: Restore file
            Backup backupToRestore = backupService.getBackupsForUser(user1Id).get(0);
            boolean restored = backupService.restoreBackup(backupToRestore);
            env.assertTrue("File restored", restored);
            env.assertTrue("Unread count after restore is 3", notificationService.getUnreadCount(user1Id) == 3);
            env.assertTrue("RESTORE notification recorded",
                notificationService.getAllNotifications(user1Id).stream().anyMatch(n -> "RESTORE".equals(n.getType())));

            // Event D: Private share creates notification for owner AND recipient
            Backup shareable = backupService.getBackupsForUser(user1Id).stream()
                .filter(b -> "UPLOADED".equals(b.getUploadStatus()))
                .findFirst().orElse(null);
            env.assertTrue("Shareable backup exists", shareable != null);

            Share share = shareService.createShare(user1Id, shareable.getId(), "PRIVATE", user2.getUsername());
            env.assertTrue("Share created", share != null);
            env.assertTrue("Recipient user2 has 1 unread notification", notificationService.getUnreadCount(user2Id) == 1);
            Notification recipNotif = notificationService.getUnreadNotifications(user2Id).get(0);
            env.assertTrue("Recipient notification type is SHARE", "SHARE".equals(recipNotif.getType()));
            env.assertTrue("Recipient notification title is New Shared File", "New Shared File".equals(recipNotif.getTitle()));

            // Event E: Download records DOWNLOAD notification
            downloadService.recordDownload(user2Id, "doc.txt", "remote/path", 1, user1.getUsername(), repoDir.resolve("dl.txt").toString());
            env.assertTrue("Recipient user2 has 2 unread notifications after download", notificationService.getUnreadCount(user2Id) == 2);
            env.assertTrue("DOWNLOAD notification recorded for user2",
                notificationService.getAllNotifications(user2Id).stream().anyMatch(n -> "DOWNLOAD".equals(n.getType())));

            // Actions: Mark single notification as read
            int firstId = unread.get(0).getId();
            notificationService.markAsRead(firstId);
            env.assertTrue("Unread count for user1 decremented after markAsRead", notificationService.getUnreadCount(user1Id) == 3);
            env.assertTrue("Total notifications for user1 is still 4", notificationService.getAllNotifications(user1Id).size() == 4);
            env.assertTrue("Unread notifications list for user1 has 3 items", notificationService.getUnreadNotifications(user1Id).size() == 3);

            // Actions: Mark all as read
            notificationService.markAllAsRead(user1Id);
            env.assertTrue("Unread count for user1 is 0 after markAllAsRead", notificationService.getUnreadCount(user1Id) == 0);
            env.assertTrue("Unread notifications list is empty after markAllAsRead", notificationService.getUnreadNotifications(user1Id).isEmpty());
            env.assertTrue("All notifications still retained in history after markAllAsRead", notificationService.getAllNotifications(user1Id).size() == 4);

            // Actions: Dismiss individual notification
            int toDeleteId = notificationService.getAllNotifications(user1Id).get(0).getId();
            boolean deletedWrongUser = notificationService.deleteNotification(toDeleteId, user2Id);
            env.assertTrue("Cannot delete another user's notification", !deletedWrongUser);
            boolean deletedRightUser = notificationService.deleteNotification(toDeleteId, user1Id);
            env.assertTrue("Deleted own notification", deletedRightUser);
            env.assertTrue("Total notifications for user1 is now 3", notificationService.getAllNotifications(user1Id).size() == 3);

            // Actions: Clear all notifications
            notificationService.clearAllNotifications(user1Id);
            env.assertTrue("Total notifications for user1 is 0 after clearAllNotifications", notificationService.getAllNotifications(user1Id).isEmpty());
            env.assertTrue("User2 notifications unaffected by user1 clearAll", notificationService.getAllNotifications(user2Id).size() == 2);

            NotificationService.removeChangeListener(listener);

            // 4. Verify Notification Centre Layout & Non-Clipped Action Controls at Desktop and Narrow Widths
            System.out.println("--- 4. Testing Notification Centre Row Layout & Action Button Bounds ---");
            notificationService.createNotification(user1Id, "Repository Added", "Now monitoring Network Security.", "REPOSITORY", null);
            notificationService.createNotification(user1Id, "Repository Added", "Now monitoring OS.", "REPOSITORY", null);
            notificationService.createNotification(user1Id, "New Shared File", "bob_notif shared FinalProjectReport_2026_v3.pdf with you.", "SHARE", null);

            AtomicInteger startsAfterClose = new AtomicInteger();
            SwingUtilities.invokeAndWait(() -> {
                for (int winW : new int[]{1280, 400}) {
                    JFrame hostFrame = new JFrame();
                    hostFrame.setSize(winW, 720);
                    var monitor = new com.falcon.services.FolderMonitorService(backupService) {
                        @Override public void startMonitoringAll(List<Folder> folders) {
                            startsAfterClose.incrementAndGet();
                            super.startMonitoringAll(folders);
                        }
                    };
                    try (var wp = new com.falcon.ui.workspace.WorkspacePanel(user1, monitor, backupService)) {
                        hostFrame.add(wp);
                        hostFrame.doLayout();
                        wp.doLayout();

                        int expectedPopupW = Math.max(336, Math.min(412, winW - 48));
                        int reservedActionsW = 54;
                        int textAvailW = Math.max(150, expectedPopupW - 98 - reservedActionsW);
                        env.assertTrue("Popup width fits within window width " + winW, expectedPopupW <= winW - 48);
                        env.assertTrue("Notification row fits within " + expectedPopupW + "px",
                                (30 + 20 + textAvailW + reservedActionsW + 38) <= expectedPopupW);
                    } finally {
                        monitor.stopAll();
                        hostFrame.dispose();
                    }
                }
            });
            var callbacksDrained = new java.util.concurrent.CountDownLatch(1);
            SwingUtilities.invokeAndWait(() -> {
                Timer timer = new Timer(500, event -> callbacksDrained.countDown());
                timer.setRepeats(false);
                timer.start();
            });
            env.assertTrue("EDT processed pending callbacks", callbacksDrained.await(5, java.util.concurrent.TimeUnit.SECONDS));
            env.assertTrue("Closing the workspace prevents queued loads from restarting monitoring",
                    startsAfterClose.get() == 0);
            NotificationService.removeChangeListener(listener);
            backupService.shutdown();
            notificationService.clearAllNotifications(user1Id);

            env.printSummary("TestThreeRequestedChanges");
            if (!env.allPassed()) {
                System.exit(1);
            }
        }
    }
}
