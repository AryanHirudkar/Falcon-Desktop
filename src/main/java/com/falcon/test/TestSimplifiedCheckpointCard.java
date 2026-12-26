package com.falcon.test;

import com.falcon.components.buttons.FalconButton;
import com.falcon.models.Folder;
import com.falcon.models.Snapshot;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.SnapshotService;
import com.falcon.ui.theme.Theme;
import com.falcon.ui.workspace.CheckpointsPanel;
import com.falcon.ui.workspace.MyFilesPanel;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Verification test for simplified checkpoint entries in Falcon's Repository tab:
 * 1. Repository tab checkpoint card displays only Checkpoint name and Date/Time.
 * 2. Repository tab checkpoint card has ZERO action buttons (no "Details", "Delt...", "Delete", etc.).
 * 3. Dedicated Checkpoints tab retains full management actions (Files, Restore, Delete).
 * 4. Creation and persistence remain intact.
 * 5. Visual snapshots rendered for Light and Dark themes.
 */
public class TestSimplifiedCheckpointCard {

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("STARTING TEST: TestSimplifiedCheckpointCard");
        System.out.println("=================================================");

        int passed = 0;
        int failed = 0;

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            BackupService backupService = new BackupService(IsolatedTestEnv.stubStorage());
            FolderService folderService = new FolderService();
            SnapshotService snapshotService = new SnapshotService();

            int userId = env.createUser("testuser", "fixture-a2843438608f@example.invalid");
            Path fDir = env.createDirectory("RepoOne");
            Folder folder = new Folder(userId, "RepoOne", fDir.toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> folders = folderService.getFoldersForUser(userId);
            int folderId = folders.get(0).getId();

            // 1. Create a checkpoint
            System.out.println("\n--- Step 1: Create a checkpoint ---");
            Snapshot s = snapshotService.createSnapshot(userId, folderId, "Milestone Alpha", "Architecture refactored");
            assertNotNull("Snapshot created", s);
            assertEquals("Snapshot name", "Milestone Alpha", s.getName());
            passed++;
            System.out.println("[PASS] Step 1: Checkpoint created successfully.");

            // 2. Test Repository Tab Card: Only name and creation date/time, NO buttons
            System.out.println("\n--- Step 2: Verify Repository tab simplified card ---");
            MyFilesPanel repoPanel = new MyFilesPanel(backupService, userId);
            Method createCardMethod = MyFilesPanel.class.getDeclaredMethod("createCheckpointCard", Snapshot.class, String.class);
            createCardMethod.setAccessible(true);

            // Light theme card
            Theme.setDarkMode(false);
            JPanel cardLight = (JPanel) createCardMethod.invoke(repoPanel, s, "RepoOne");
            verifySimplifiedCard(cardLight, "Milestone Alpha", s.getCreatedAt());

            // Dark theme card
            Theme.setDarkMode(true);
            JPanel cardDark = (JPanel) createCardMethod.invoke(repoPanel, s, "RepoOne");
            verifySimplifiedCard(cardDark, "Milestone Alpha", s.getCreatedAt());

            passed++;
            System.out.println("[PASS] Step 2: Repository tab card verified: shows only name and date/time, no buttons.");

            // 3. Confirm Checkpoints tab retains full management actions
            System.out.println("\n--- Step 3: Verify Checkpoints tab retains management actions ---");
            Theme.setDarkMode(false);
            CheckpointsPanel cpPanel = new CheckpointsPanel(backupService, snapshotService, folderService, userId);
            waitForSwingWorker();

            List<FalconButton> allButtons = findAllComponents(cpPanel, FalconButton.class);
            boolean hasFilesBtn = allButtons.stream().anyMatch(b -> "Files".equals(b.getText()));
            boolean hasRestoreBtn = allButtons.stream().anyMatch(b -> "Restore".equals(b.getText()));
            boolean hasDeleteBtn = allButtons.stream().anyMatch(b -> "Delete".equals(b.getText()));

            if (!hasFilesBtn || !hasRestoreBtn || !hasDeleteBtn) {
                throw new AssertionError("Checkpoints tab must retain Files, Restore, and Delete buttons! Found: " + allButtons);
            }
            passed++;
            System.out.println("[PASS] Step 3: Checkpoints tab retains Files, Restore, and Delete actions.");

            // 4. Render visual snapshots
            System.out.println("\n--- Step 4: Render visual snapshots ---");
            File scratchDir = new File("target/regression-screenshots/TestSimplifiedCheckpointCard");
            if (!scratchDir.exists()) scratchDir.mkdirs();

            // Light theme simplified card
            Theme.setDarkMode(false);
            renderCardToImage(cardLight, new File(scratchDir, "repo_checkpoint_card_light.png"), 300, 100);

            // Dark theme simplified card
            Theme.setDarkMode(true);
            renderCardToImage(cardDark, new File(scratchDir, "repo_checkpoint_card_dark.png"), 300, 100);

            // Restore light mode
            Theme.setDarkMode(false);

            passed++;
            System.out.println("[PASS] Step 4: Visual snapshots saved to scratch/.");

        } catch (Throwable t) {
            System.err.println("[FAIL] Test failure: " + t.getMessage());
            t.printStackTrace();
            failed++;
        }

        System.out.println("\n=================================================");
        System.out.println("TEST RESULTS: " + passed + " PASSED, " + failed + " FAILED");
        System.out.println("=================================================");

        System.exit(failed > 0 ? 1 : 0);
    }

    private static void verifySimplifiedCard(JPanel card, String expectedName, String expectedCreatedAt) {
        // 1. MUST NOT contain any JButton or FalconButton
        List<JButton> buttons = findAllComponents(card, JButton.class);
        if (!buttons.isEmpty()) {
            throw new AssertionError("Simplified checkpoint card in Repository tab must NOT contain any buttons, but found: " + buttons.size());
        }

        // 2. MUST contain checkpoint name and creation date/time
        List<JLabel> labels = findAllComponents(card, JLabel.class);
        boolean nameFound = false;
        boolean dateFound = false;
        String datePrefix = expectedCreatedAt != null && expectedCreatedAt.length() > 16 ? expectedCreatedAt.substring(0, 16) : expectedCreatedAt;

        for (JLabel l : labels) {
            String text = l.getText();
            if (text != null) {
                if (text.equals(expectedName)) nameFound = true;
                if (datePrefix != null && text.contains(datePrefix)) dateFound = true;
                if (text.toLowerCase().contains("delt") || text.toLowerCase().contains("detail") || text.toLowerCase().contains("delete")) {
                    throw new AssertionError("Found forbidden action text in simplified card: " + text);
                }
            }
        }

        if (!nameFound) throw new AssertionError("Expected checkpoint name not found in card: " + expectedName);
        if (!dateFound) throw new AssertionError("Expected creation date not found in card: " + datePrefix);
    }

    private static void renderCardToImage(Component comp, File file, int width, int height) throws Exception {
        JPanel wrapper = new JPanel(new FlowLayout(FlowLayout.CENTER, 20, 16));
        wrapper.setOpaque(true);
        wrapper.setBackground(Theme.isDark ? new Color(24, 24, 24) : new Color(245, 246, 248));
        wrapper.add(comp);
        wrapper.setSize(width, height);
        layoutTree(wrapper);

        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        wrapper.paint(g2);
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

    private static void waitForSwingWorker() {
        try {
            Thread.sleep(300);
            SwingUtilities.invokeAndWait(() -> {});
            Thread.sleep(200);
        } catch (Exception ignored) {}
    }

    private static <T extends Component> List<T> findAllComponents(Container parent, Class<T> clazz) {
        List<T> list = new ArrayList<>();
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
