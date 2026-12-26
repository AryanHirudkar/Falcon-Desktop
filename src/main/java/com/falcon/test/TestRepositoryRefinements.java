package com.falcon.test;

import com.falcon.components.buttons.FalconButton;
import com.falcon.components.inputs.FalconTextField;
import com.falcon.models.Backup;
import com.falcon.services.BackupService;
import com.falcon.ui.theme.Theme;
import com.falcon.ui.workspace.MyFilesPanel;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.text.AbstractDocument;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Verification test for Repository tab UI refinements:
 * 1. File History — Version List file size layout, formatting, resolution, and theme support
 * 2. Create Checkpoint Dialog word count limit (typing/pasting), live counter, Done/Cancel buttons, ordering, and theme support
 * 3. Render visual snapshots in Light and Dark themes
 */
public class TestRepositoryRefinements {

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("STARTING TEST: TestRepositoryRefinements");
        System.out.println("=================================================");

        int passed = 0;
        int failed = 0;

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            // Test 1: formatFileSize
            System.out.println("\n--- Test 1: formatFileSize ---");
            assertEquals("formatFileSize(null)", "Size unavailable", MyFilesPanel.formatFileSize(null));
            assertEquals("formatFileSize(-10L)", "Size unavailable", MyFilesPanel.formatFileSize(-10L));
            assertEquals("formatFileSize(0L)", "0 B", MyFilesPanel.formatFileSize(0L));
            assertEquals("formatFileSize(512L)", "512 B", MyFilesPanel.formatFileSize(512L));
            assertEquals("formatFileSize(1024L)", "1.0 KB", MyFilesPanel.formatFileSize(1024L));
            assertEquals("formatFileSize(1536L)", "1.5 KB", MyFilesPanel.formatFileSize(1536L));
            assertEquals("formatFileSize(1048576L)", "1.0 MB", MyFilesPanel.formatFileSize(1048576L));
            assertEquals("formatFileSize(5242880L)", "5.0 MB", MyFilesPanel.formatFileSize(5242880L));
            assertEquals("formatFileSize(1073741824L)", "1.00 GB", MyFilesPanel.formatFileSize(1073741824L));
            passed++;
            System.out.println("[PASS] Test 1: formatFileSize checks passed.");

            // Test 2: countWords
            System.out.println("\n--- Test 2: countWords ---");
            assertEquals("countWords(null)", 0, MyFilesPanel.countWords(null));
            assertEquals("countWords(\"\")", 0, MyFilesPanel.countWords(""));
            assertEquals("countWords(\"   \\t\\n  \")", 0, MyFilesPanel.countWords("   \t\n  "));
            assertEquals("countWords(\"hello\")", 1, MyFilesPanel.countWords("hello"));
            assertEquals("countWords(\"hello world from falcon\")", 4, MyFilesPanel.countWords("hello world from falcon"));
            assertEquals("countWords(\"  multi   spaced\\nline\\twords  \")", 4, MyFilesPanel.countWords("  multi   spaced\nline\twords  "));
            passed++;
            System.out.println("[PASS] Test 2: countWords checks passed.");

            // Test 3: WordLimitFilter (Typing & Pasting)
            System.out.println("\n--- Test 3: WordLimitFilter (Typing & Pasting) ---");
            JTextArea textArea = new JTextArea();
            ((AbstractDocument) textArea.getDocument()).setDocumentFilter(new MyFilesPanel.WordLimitFilter(80));

            // Type 10 words
            textArea.setText("Word 1 2 3 4 5 6 7 8 9");
            assertEquals("10 words typed", 10, MyFilesPanel.countWords(textArea.getText()));

            // Paste 100 words into a fresh text area
            JTextArea pasteArea = new JTextArea();
            ((AbstractDocument) pasteArea.getDocument()).setDocumentFilter(new MyFilesPanel.WordLimitFilter(80));

            StringBuilder sb100 = new StringBuilder();
            for (int i = 1; i <= 100; i++) {
                if (i > 1) sb100.append(" ");
                sb100.append("word").append(i);
            }
            pasteArea.setText(sb100.toString());

            int pastedWordCount = MyFilesPanel.countWords(pasteArea.getText());
            System.out.println("Word count after pasting 100 words: " + pastedWordCount);
            if (pastedWordCount != 80) {
                throw new AssertionError("Expected 80 words after pasting 100 words, but got: " + pastedWordCount);
            }
            if (pasteArea.getText().contains("word81")) {
                throw new AssertionError("Text should not contain word81, but it was found: " + pasteArea.getText());
            }

            // Append when at 80 words limit - should not add new words
            pasteArea.append(" extra word");
            assertEquals("No new words added when at 80 limit", 80, MyFilesPanel.countWords(pasteArea.getText()));

            passed++;
            System.out.println("[PASS] Test 3: WordLimitFilter typing & pasting limit passed.");

            // Test 4: resolveVersionFileSize
            System.out.println("\n--- Test 4: resolveVersionFileSize ---");
            Path tempDir = Files.createTempDirectory("falcon_size_test");
            File tempBackupFile = new File(tempDir.toFile(), "version_1_data");
            try (FileOutputStream fos = new FileOutputStream(tempBackupFile)) {
                fos.write(new byte[2048]); // 2 KB
            }

            Backup backup1 = new Backup(999, 888, "test.txt", "C:\\orig\\test.txt",
                    tempBackupFile.getAbsolutePath(), "remote/test.txt", "CREATED", 1, "SYNCED", "2026-10-12 12:00:00");

            Long resolvedSize = MyFilesPanel.resolveVersionFileSize(backup1, false);
            assertEquals("resolveVersionFileSize via backupPath", 2048L, resolvedSize);
            assertEquals("Formatted size", "2.0 KB", MyFilesPanel.formatFileSize(resolvedSize));

            // Test unavailable size
            Backup backupMissing = new Backup(999, 888, "ghost.txt", "C:\\orig\\ghost.txt",
                    "non_existent_path_to_file.dat", "remote/ghost.txt", "CREATED", 2, "SYNCED", "2026-10-12 12:00:00");

            Long missingSize = MyFilesPanel.resolveVersionFileSize(backupMissing, false);
            assertEquals("Missing file size should be null", null, missingSize);
            assertEquals("Formatted missing size", "Size unavailable", MyFilesPanel.formatFileSize(missingSize));

            // Test latest version fallback to originalPath
            File tempOrigFile = new File(tempDir.toFile(), "original.txt");
            try (FileOutputStream fos = new FileOutputStream(tempOrigFile)) {
                fos.write(new byte[512]); // 512 B
            }
            Backup backupLatest = new Backup(999, 888, "original.txt", tempOrigFile.getAbsolutePath(),
                    null, "remote/original.txt", "MODIFIED", 3, "SYNCED", "2026-10-12 12:00:00");

            Long latestSize = MyFilesPanel.resolveVersionFileSize(backupLatest, true);
            assertEquals("resolveVersionFileSize via originalPath for latest", 512L, latestSize);
            assertEquals("Formatted latest size", "512 B", MyFilesPanel.formatFileSize(latestSize));

            passed++;
            System.out.println("[PASS] Test 4: resolveVersionFileSize passed.");

            // Test 5: createVersionRow Component Layout & Alignment
            System.out.println("\n--- Test 5: createVersionRow Component Layout & Alignment ---");
            MyFilesPanel panel = new MyFilesPanel(new BackupService((com.falcon.services.SupabaseStorageService) null), 1);
            Method createRowMethod = MyFilesPanel.class.getDeclaredMethod(
                    "createVersionRow", Backup.class, boolean.class, boolean.class, boolean.class);
            createRowMethod.setAccessible(true);

            // Light theme test
            Theme.isDark = false;
            JPanel rowLight = (JPanel) createRowMethod.invoke(panel, backup1, false, false, false);
            verifyRowStructure(rowLight, "2.0 KB");

            // Dark theme test
            Theme.isDark = true;
            JPanel rowDark = (JPanel) createRowMethod.invoke(panel, backupMissing, false, false, false);
            verifyRowStructure(rowDark, "Size unavailable");

            passed++;
            System.out.println("[PASS] Test 5: createVersionRow component layout & alignment verified.");

            // Test 6: Create Checkpoint Dialog Components & Buttons
            System.out.println("\n--- Test 6: Create Checkpoint Dialog Components & Buttons ---");
            Theme.isDark = false;
            JDialog dialog = panel.buildCreateSnapshotDialog(1);
            dialog.pack();

            // Locate components in dialog
            JTextArea descArea = findComponent(dialog, JTextArea.class);
            JLabel wordCountLabel = findWordCountLabel(dialog);
            FalconButton doneBtn = findButton(dialog, "Done");
            FalconButton cancelBtn = findButton(dialog, "Cancel");

            if (descArea == null) throw new AssertionError("Description JTextArea not found in dialog");
            if (wordCountLabel == null) throw new AssertionError("Word count JLabel not found in dialog");
            if (doneBtn == null) throw new AssertionError("Done FalconButton not found in dialog");
            if (cancelBtn == null) throw new AssertionError("Cancel FalconButton not found in dialog");

            // Check initial word count label
            assertEquals("Initial word count", "0/80 words", wordCountLabel.getText());

            // Check live word count update on typing
            descArea.setText("This is a live test of word count");
            assertEquals("Live word count after typing", "8/80 words", wordCountLabel.getText());

            // Check word limit on pasting
            descArea.setText(sb100.toString());
            assertEquals("Word count after pasting 100 words", "80/80 words", wordCountLabel.getText());
            assertEquals("Actual words in text area", 80, MyFilesPanel.countWords(descArea.getText()));

            // Check button ordering and properties
            Container buttonPanel = doneBtn.getParent();
            Component[] btns = buttonPanel.getComponents();
            if (btns.length < 2) throw new AssertionError("Expected at least 2 buttons in buttonPanel, got: " + btns.length);
            if (btns[0] != doneBtn) throw new AssertionError("Button 0 should be Done, but got: " + btns[0]);
            if (btns[1] != cancelBtn) throw new AssertionError("Button 1 should be Cancel, but got: " + btns[1]);

            assertEquals("Done button text", "Done", doneBtn.getText());
            assertEquals("Cancel button text", "Cancel", cancelBtn.getText());
            assertEquals("Done button width", 100, doneBtn.getPreferredSize().width);
            assertEquals("Cancel button width", 100, cancelBtn.getPreferredSize().width);

            // Test Cancel action
            cancelBtn.doClick();
            if (dialog.isVisible()) {
                throw new AssertionError("Cancel button should dispose / hide dialog");
            }

            passed++;
            System.out.println("[PASS] Test 6: Create Checkpoint dialog components, buttons, and word limit verified.");

            // Test 7: Render visual snapshots for Light and Dark themes
            System.out.println("\n--- Test 7: Render visual snapshots ---");
            File scratchDir = new File("target/regression-screenshots/TestRepositoryRefinements");
            if (!scratchDir.exists()) scratchDir.mkdirs();

            // 1. Version list container (Light)
            Theme.isDark = false;
            JPanel verContainerLight = createMockVersionListPanel(panel, createRowMethod, backup1, backupLatest, backupMissing);
            renderComponentToImage(verContainerLight, new File(scratchDir, "version_list_light.png"), 600, 220);

            // 2. Version list container (Dark)
            Theme.isDark = true;
            JPanel verContainerDark = createMockVersionListPanel(panel, createRowMethod, backup1, backupLatest, backupMissing);
            renderComponentToImage(verContainerDark, new File(scratchDir, "version_list_dark.png"), 600, 220);

            // 3. Checkpoint dialog (Light)
            Theme.isDark = false;
            JDialog dialogLight = panel.buildCreateSnapshotDialog(1);
            try {
                dialogLight.pack();
                renderComponentToImage(dialogLight.getContentPane(), new File(scratchDir, "checkpoint_dialog_light.png"), 480, 420);
            } finally {
                dialogLight.dispose();
            }

            // 4. Checkpoint dialog (Dark)
            Theme.isDark = true;
            JDialog dialogDark = panel.buildCreateSnapshotDialog(1);
            try {
                dialogDark.pack();
                renderComponentToImage(dialogDark.getContentPane(), new File(scratchDir, "checkpoint_dialog_dark.png"), 480, 420);
            } finally {
                dialogDark.dispose();
            }

            passed++;
            System.out.println("[PASS] Test 7: Visual snapshots rendered to " + scratchDir);

            // Cleanup temp test files
            try {
                tempBackupFile.delete();
                tempOrigFile.delete();
                Files.deleteIfExists(tempDir);
            } catch (Exception ignored) {}

        } catch (Throwable t) {
            System.err.println("[FAIL] Test failure: " + t.getMessage());
            t.printStackTrace();
            failed++;
        }

        System.out.println("\n=================================================");
        System.out.println("TEST RESULTS: " + passed + " PASSED, " + failed + " FAILED");
        System.out.println("=================================================");

        if (failed > 0) {
            System.exit(1);
        }
    }

    private static JPanel createMockVersionListPanel(MyFilesPanel panel, Method createRowMethod,
                                                      Backup b1, Backup bLatest, Backup bMissing) throws Exception {
        JPanel list = new JPanel();
        list.setLayout(new BoxLayout(list, BoxLayout.Y_AXIS));
        list.setBackground(com.falcon.ui.theme.Colors.CARD);
        list.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));

        JPanel rLatest = (JPanel) createRowMethod.invoke(panel, bLatest, true, true, false);
        JPanel r1 = (JPanel) createRowMethod.invoke(panel, b1, false, false, false);
        JPanel rMissing = (JPanel) createRowMethod.invoke(panel, bMissing, false, false, true);

        list.add(rLatest);
        list.add(Box.createVerticalStrut(8));
        list.add(r1);
        list.add(Box.createVerticalStrut(8));
        list.add(rMissing);

        return list;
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

    private static void verifyRowStructure(JPanel row, String expectedSizeText) {
        assertEquals("Version row has summary, flexible space, and actions", 3, row.getComponentCount());
        if (!(row.getComponent(0) instanceof JPanel summary)
                || !(row.getComponent(1) instanceof Box.Filler)
                || !(row.getComponent(2) instanceof JPanel actions)) {
            throw new AssertionError("Version row summary, spacer, and actions are out of order");
        }
        assertEquals("Summary minimum width", 280, summary.getMinimumSize().width);
        if (!containsLabelSuffix(summary, "·   " + expectedSizeText)) {
            throw new AssertionError("Expected size in version summary: " + expectedSizeText);
        }
        for (String action : java.util.List.of("Pin", "Label", "Compare", "Restore", "Remove")) {
            FalconButton button = findButton(actions, action);
            if (button == null) throw new AssertionError("Missing version action: " + action);
            if ("Restore".equals(action) && !button.isEnabled()) {
                throw new AssertionError("The inactive version must be restorable");
            }
        }
    }

    private static boolean containsLabelSuffix(Container parent, String suffix) {
        for (Component child : parent.getComponents()) {
            if (child instanceof JLabel label && label.getText() != null && label.getText().endsWith(suffix)) return true;
            if (child instanceof Container nested && containsLabelSuffix(nested, suffix)) return true;
        }
        return false;
    }

    private static <T extends Component> T findComponent(Container parent, Class<T> clazz) {
        for (Component c : parent.getComponents()) {
            if (clazz.isInstance(c)) {
                return clazz.cast(c);
            }
            if (c instanceof Container) {
                T found = findComponent((Container) c, clazz);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static JLabel findWordCountLabel(Container parent) {
        for (Component c : parent.getComponents()) {
            if (c instanceof JLabel) {
                JLabel lbl = (JLabel) c;
                if (lbl.getText() != null && lbl.getText().contains("words")) {
                    return lbl;
                }
            }
            if (c instanceof Container) {
                JLabel found = findWordCountLabel((Container) c);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static FalconButton findButton(Container parent, String text) {
        for (Component c : parent.getComponents()) {
            if (c instanceof FalconButton) {
                FalconButton btn = (FalconButton) c;
                if (text.equals(btn.getText())) {
                    return btn;
                }
            }
            if (c instanceof Container) {
                FalconButton found = findButton((Container) c, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void assertEquals(String testName, Object expected, Object actual) {
        if (expected == null && actual == null) return;
        if (expected != null && expected.equals(actual)) return;
        throw new AssertionError(testName + " FAILED. Expected: [" + expected + "], Actual: [" + actual + "]");
    }
}
