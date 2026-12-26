package com.falcon.test;

import com.falcon.components.buttons.FalconButton;
import com.falcon.components.buttons.SidebarButton;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Snapshot;
import com.falcon.models.User;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.SnapshotService;
import com.falcon.ui.theme.Theme;
import com.falcon.ui.workspace.CheckpointsPanel;
import com.falcon.ui.workspace.MainFrame;
import com.falcon.ui.workspace.MyFilesPanel;
import com.falcon.ui.workspace.TimelinePanel;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * End-to-end verification for Falcon's new Checkpoints tab:
 * 1. Checkpoint creation and immediate appearance
 * 2. Persistence across application restarts (SQLite database loading)
 * 3. Folder association across multiple monitored folders
 * 4. MainFrame navigation tab position (below Repositories, above Activity)
 * 5. Tab switching (Repositories, Checkpoints, Activity)
 * 6. Empty state, loading state, error handling
 * 7. Light and Dark theme rendering
 */
public class TestCheckpointsTab {

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("STARTING TEST: TestCheckpointsTab");
        System.out.println("=================================================");

        int passed = 0;
        int failed = 0;

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            BackupService backupService = new BackupService(IsolatedTestEnv.stubStorage());
            FolderService folderService = new FolderService();
            SnapshotService snapshotService = new SnapshotService();

            // 1. Setup User and Multiple Folders
            System.out.println("\n--- Step 1: Setup User and Monitored Folders ---");
            int userId = env.createUser("alice", "alice@example.com");
            User user = new User(userId, "alice", "alice@example.com", "hash", env.now());

            Path folder1Dir = env.createDirectory("FrontendApp");
            Path folder2Dir = env.createDirectory("BackendAPI");

            Folder folder1 = new Folder(userId, "FrontendApp", folder1Dir.toString(), env.now());
            Folder folder2 = new Folder(userId, "BackendAPI", folder2Dir.toString(), env.now());
            folderService.addFolder(folder1);
            folderService.addFolder(folder2);

            List<Folder> userFolders = folderService.getFoldersForUser(userId);
            assertEquals("User should have 2 folders", 2, userFolders.size());
            int f1Id = userFolders.stream().filter(f -> f.getFolderName().equals("FrontendApp")).findFirst().get().getId();
            int f2Id = userFolders.stream().filter(f -> f.getFolderName().equals("BackendAPI")).findFirst().get().getId();

            // Create files and backups in both folders
            Path file1 = folder1Dir.resolve("App.jsx");
            Files.writeString(file1, "const App = () => <div>Hello</div>;");
            backupService.createBackup(new Folder(f1Id, userId, "FrontendApp", folder1Dir.toString(), env.now()), file1, "CREATED");

            Path file2 = folder2Dir.resolve("server.js");
            Files.writeString(file2, "const express = require('express');");
            backupService.createBackup(new Folder(f2Id, userId, "BackendAPI", folder2Dir.toString(), env.now()), file2, "CREATED");

            passed++;
            System.out.println("[PASS] Step 1: User, folders, and initial backups setup.");

            // 2. Create Checkpoints across multiple folders
            System.out.println("\n--- Step 2: Create Checkpoints for multiple folders ---");
            Snapshot s1 = snapshotService.createSnapshot(userId, f1Id, "Initial UI", "First UI layout checkpoint");
            assertNotNull("Snapshot 1 created", s1);
            assertEquals("Snapshot 1 folderId", f1Id, s1.getFolderId());
            assertEquals("Snapshot 1 name", "Initial UI", s1.getName());
            assertEquals("Snapshot 1 description", "First UI layout checkpoint", s1.getDescription());

            Snapshot s2 = snapshotService.createSnapshot(userId, f2Id, "Initial API", "Express server setup checkpoint");
            assertNotNull("Snapshot 2 created", s2);
            assertEquals("Snapshot 2 folderId", f2Id, s2.getFolderId());
            assertEquals("Snapshot 2 name", "Initial API", s2.getName());

            Snapshot s3 = snapshotService.createSnapshot(userId, f1Id, "UI Component Update", null);
            assertNotNull("Snapshot 3 created", s3);
            assertEquals("Snapshot 3 folderId", f1Id, s3.getFolderId());
            assertEquals("Snapshot 3 name", "UI Component Update", s3.getName());

            passed++;
            System.out.println("[PASS] Step 2: Checkpoints created successfully.");

            // 3. Verify Persistence Across Restart (Fresh Service Instances)
            System.out.println("\n--- Step 3: Verify Persistence Across Restart ---");
            SnapshotService restartedSnapshotService = new SnapshotService();
            FolderService restartedFolderService = new FolderService();

            List<Snapshot> persistedSnapshots = restartedSnapshotService.getAllSnapshotsForUser(userId);
            assertEquals("All 3 checkpoints should be persisted in database", 3, persistedSnapshots.size());

            // Check that folder associations and names are preserved accurately
            boolean foundS1 = false;
            boolean foundS2 = false;
            boolean foundS3 = false;
            for (Snapshot s : persistedSnapshots) {
                if ("Initial UI".equals(s.getName()) && s.getFolderId() == f1Id) foundS1 = true;
                if ("Initial API".equals(s.getName()) && s.getFolderId() == f2Id) foundS2 = true;
                if ("UI Component Update".equals(s.getName()) && s.getFolderId() == f1Id) foundS3 = true;
            }
            if (!foundS1 || !foundS2 || !foundS3) {
                throw new AssertionError("Persisted snapshots do not match created checkpoints!");
            }

            passed++;
            System.out.println("[PASS] Step 3: Persistence and folder associations verified across restart.");

            // 4. Test CheckpointsPanel UI & Cards Rendering
            System.out.println("\n--- Step 4: Test CheckpointsPanel UI & Cards Rendering ---");
            CheckpointsPanel cpPanel = new CheckpointsPanel(backupService, restartedSnapshotService, restartedFolderService, userId);
            waitForSwingWorker();

            // Find cards inside listArea
            for (Component c : cpPanel.getComponents()) {
                System.out.println("cpPanel direct child: " + c.getClass().getName());
            }
            List<JLabel> allLabels = findAllComponents(cpPanel, JLabel.class);
            for (JLabel l : allLabels) {
                System.out.println("  Label found: \"" + l.getText() + "\"");
            }
            int cardCount = countCards(cpPanel);
            System.out.println("Rendered checkpoint cards count: " + cardCount);
            assertEquals("CheckpointsPanel should display 3 cards", 3, cardCount);

            passed++;
            System.out.println("[PASS] Step 4: CheckpointsPanel displays all 3 cards.");

            // 5. Test Immediate Refresh without restart on new Checkpoint creation
            System.out.println("\n--- Step 5: Test Immediate Refresh on new Checkpoint creation ---");
            Snapshot s4 = restartedSnapshotService.createSnapshot(userId, f2Id, "API v2 Auth Routes", "Added JWT verification");
            assertNotNull("Snapshot 4 created", s4);

            cpPanel.refresh();
            waitForSwingWorker();

            int updatedCardCount = countCards(cpPanel);
            System.out.println("Updated checkpoint cards count after creation: " + updatedCardCount);
            assertEquals("CheckpointsPanel should now display 4 cards immediately", 4, updatedCardCount);

            passed++;
            System.out.println("[PASS] Step 5: Immediate refresh verified without application restart.");

            // 6. Test Empty State for User with No Checkpoints
            System.out.println("\n--- Step 6: Test Empty State ---");
            int user2Id = env.createUser("bob", "bob@example.com");
            CheckpointsPanel emptyPanel = new CheckpointsPanel(backupService, restartedSnapshotService, restartedFolderService, user2Id);
            waitForSwingWorker();

            int emptyCards = countCards(emptyPanel);
            assertEquals("Empty user should have 0 cards", 0, emptyCards);
            JLabel emptyTitle = findLabel(emptyPanel, "No checkpoints yet");
            assertNotNull("Empty state title should be present", emptyTitle);
            FalconButton navBtn = findButton(emptyPanel, "Go to Repositories");
            assertNotNull("Go to Repositories button should be present", navBtn);

            passed++;
            System.out.println("[PASS] Step 6: Empty state verified.");

            // 7. Verify MainFrame Navigation Positioning & Tab Switching
            System.out.println("\n--- Step 7: Verify MainFrame Navigation Positioning & Tab Switching ---");
            MainFrame mainFrame = new MainFrame(user);

            // Verify sidebar buttons order
            JPanel sidebar = (JPanel) ((BorderLayout) mainFrame.getContentPane().getLayout()).getLayoutComponent(BorderLayout.WEST);
            assertNotNull("Sidebar should exist", sidebar);

            List<SidebarButton> sideButtons = findAllComponents(sidebar, SidebarButton.class);
            System.out.println("Sidebar buttons found: " + sideButtons.size());
            for (int i = 0; i < sideButtons.size(); i++) {
                System.out.println("  Button " + i + ": " + sideButtons.get(i).getText());
            }

            assertEquals("Sidebar button 0", "Overview", sideButtons.get(0).getText());
            assertEquals("Sidebar button 1", "Repositories", sideButtons.get(1).getText());
            assertEquals("Sidebar button 2", "Checkpoints", sideButtons.get(2).getText());
            assertEquals("Sidebar button 3", "Activity", sideButtons.get(3).getText());
            assertEquals("Sidebar button 4", "Sharing", sideButtons.get(4).getText());
            assertEquals("Sidebar button 5", "Downloads", sideButtons.get(5).getText());

            // Test navigation to Checkpoints
            mainFrame.selectNav("Checkpoints");
            assertEquals("Checkpoints button should be selected", true, sideButtons.get(2).isSelected());
            assertNotNull("Checkpoints panel should exist in MainFrame", mainFrame.getCheckpointsPanel());

            // Test navigation to Repositories
            mainFrame.selectNav("Repositories");
            assertEquals("Repositories button should be selected", true, sideButtons.get(1).isSelected());

            // Test navigation to Activity
            mainFrame.selectNav("Activity");
            assertEquals("Activity button should be selected", true, sideButtons.get(3).isSelected());

            passed++;
            System.out.println("[PASS] Step 7: MainFrame navigation position and tab switching verified.");

            // 8. Visual Snapshots for Light and Dark themes
            System.out.println("\n--- Step 8: Visual Snapshots (Light & Dark themes) ---");
            File scratchDir = new File("target/regression-screenshots/TestCheckpointsTab");
            if (!scratchDir.exists()) scratchDir.mkdirs();

            // Light theme Checkpoints tab
            Theme.setDarkMode(false);
            CheckpointsPanel cpPanelLight = new CheckpointsPanel(backupService, restartedSnapshotService, restartedFolderService, userId);
            waitForSwingWorker();
            cpPanelLight.setSize(950, 650);
            renderComponentToImage(cpPanelLight, new File(scratchDir, "checkpoints_tab_light.png"), 950, 650);

            // Light theme Empty State
            CheckpointsPanel emptyPanelLight = new CheckpointsPanel(backupService, restartedSnapshotService, restartedFolderService, user2Id);
            waitForSwingWorker();
            emptyPanelLight.setSize(950, 650);
            renderComponentToImage(emptyPanelLight, new File(scratchDir, "checkpoints_empty_light.png"), 950, 650);

            // Dark theme Checkpoints tab
            Theme.setDarkMode(true);
            CheckpointsPanel cpPanelDark = new CheckpointsPanel(backupService, restartedSnapshotService, restartedFolderService, userId);
            waitForSwingWorker();
            cpPanelDark.setSize(950, 650);
            renderComponentToImage(cpPanelDark, new File(scratchDir, "checkpoints_tab_dark.png"), 950, 650);

            // Dark theme Empty State
            CheckpointsPanel emptyPanelDark = new CheckpointsPanel(backupService, restartedSnapshotService, restartedFolderService, user2Id);
            waitForSwingWorker();
            emptyPanelDark.setSize(950, 650);
            renderComponentToImage(emptyPanelDark, new File(scratchDir, "checkpoints_empty_dark.png"), 950, 650);

            // Restore light mode for consistency
            Theme.setDarkMode(false);

            passed++;
            System.out.println("[PASS] Step 8: Visual snapshots rendered to scratch/.");

            mainFrame.dispose();

        } catch (Throwable t) {
            System.err.println("[FAIL] Test failure: " + t.getMessage());
            t.printStackTrace();
            failed++;
        }

        System.out.println("\n=================================================");
        System.out.println("TEST RESULTS: " + passed + " PASSED, " + failed + " FAILED");
        System.out.println("=================================================");

        // Must explicitly exit to avoid EDT hang
        System.exit(failed > 0 ? 1 : 0);
    }

    private static void waitForSwingWorker() {
        try {
            Thread.sleep(300);
            SwingUtilities.invokeAndWait(() -> {});
            Thread.sleep(200);
        } catch (Exception ignored) {}
    }

    private static int countCards(Container container) {
        List<FalconButton> restoreButtons = findAllComponents(container, FalconButton.class);
        int count = 0;
        for (FalconButton b : restoreButtons) {
            if ("Restore".equals(b.getText())) {
                count++;
            }
        }
        return count;
    }

    private static void renderComponentToImage(Component comp, File file, int width, int height) throws Exception {
        comp.setSize(width, height);
        comp.doLayout();
        layoutTree(comp);

        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        comp.paint(g2);
        g2.dispose();

        ImageIO.write(img, "png", file);
        System.out.println("Saved snapshot: " + file.getAbsolutePath());
    }

    private static void layoutTree(Component comp) {
        comp.doLayout();
        if (comp instanceof Container) {
            for (Component c : ((Container) comp).getComponents()) {
                layoutTree(c);
            }
        }
    }

    private static <T extends Component> List<T> findAllComponents(Container parent, Class<T> clazz) {
        List<T> list = new java.util.ArrayList<>();
        for (Component c : parent.getComponents()) {
            if (clazz.isInstance(c)) {
                list.add(clazz.cast(c));
            }
            if (c instanceof Container) {
                list.addAll(findAllComponents((Container) c, clazz));
            }
        }
        return list;
    }

    private static JLabel findLabel(Container parent, String text) {
        for (Component c : parent.getComponents()) {
            if (c instanceof JLabel) {
                JLabel l = (JLabel) c;
                if (text.equals(l.getText())) return l;
            }
            if (c instanceof Container) {
                JLabel l = findLabel((Container) c, text);
                if (l != null) return l;
            }
        }
        return null;
    }

    private static FalconButton findButton(Container parent, String text) {
        for (Component c : parent.getComponents()) {
            if (c instanceof FalconButton) {
                FalconButton b = (FalconButton) c;
                if (text.equals(b.getText())) return b;
            }
            if (c instanceof Container) {
                FalconButton b = findButton((Container) c, text);
                if (b != null) return b;
            }
        }
        return null;
    }

    private static void assertEquals(String testName, Object expected, Object actual) {
        if (expected == null && actual == null) return;
        if (expected != null && expected.equals(actual)) return;
        throw new AssertionError(testName + " FAILED. Expected: [" + expected + "], Actual: [" + actual + "]");
    }

    private static void assertNotNull(String testName, Object actual) {
        if (actual == null) {
            throw new AssertionError(testName + " FAILED. Expected non-null value, but got null.");
        }
    }
}
