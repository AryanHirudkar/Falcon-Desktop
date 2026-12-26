package com.falcon.test;

import com.falcon.components.buttons.FalconButton;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.ui.theme.Theme;
import com.falcon.ui.workspace.MyFilesPanel;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseEvent;
import java.awt.event.MouseListener;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

public class TestMonitoredFilesHierarchy {

    private static List<JPanel> collectMarkedRows(Container root) {
        List<JPanel> rows = new ArrayList<>();
        for (Component c : root.getComponents()) {
            if (c instanceof JPanel panel && panel.getClientProperty("nodeType") != null) {
                rows.add(panel);
            }
            if (c instanceof JScrollPane sp && sp.getViewport() != null && sp.getViewport().getView() instanceof Container view) {
                rows.addAll(collectMarkedRows(view));
            } else if (c instanceof Container childContainer) {
                rows.addAll(collectMarkedRows(childContainer));
            }
        }
        return rows;
    }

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

    private static FalconButton findButtonInRow(Container row, String text) {
        for (Component c : row.getComponents()) {
            if (c instanceof FalconButton btn && text.equals(btn.getText())) {
                return btn;
            }
            if (c instanceof Container child) {
                FalconButton found = findButtonInRow(child, text);
                if (found != null) return found;
            }
        }
        return null;
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== Starting TestMonitoredFilesHierarchy ===");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            IsolatedTestEnv.InMemoryStorage storage = IsolatedTestEnv.stubStorage();
            BackupService backupService = new BackupService(storage);
            FolderService folderService = new FolderService();

            int userId = env.createUser("hierarchy_user", "fixture-47615d33ef0c@example.invalid");
            RegressionCloudFixture.signIn(env, userId);

            // Create monitored repository "OS"
            Path osRepo = env.createDirectory("OS");
            Folder osFolder = new Folder(userId, "OS", osRepo.toAbsolutePath().normalize().toString(), env.now());
            folderService.addFolder(osFolder);
            osFolder = folderService.getFoldersForUser(userId).get(0);

            // 1. Root-level files:
            //    OS/Sample.txt (2 versions)
            //    OS/New Text Document.txt (1 version)
            //    OS/Sample testing folder - root file.txt (filename contains subfolder words, but lives at root)
            Path rootSample = osRepo.resolve("Sample.txt");
            Files.writeString(rootSample, "root sample v1");
            backupService.createBackup(osFolder, rootSample, "CREATED");
            Files.writeString(rootSample, "root sample v2");
            backupService.createBackup(osFolder, rootSample, "MODIFIED");

            Path rootNewDoc = osRepo.resolve("New Text Document.txt");
            Files.writeString(rootNewDoc, "new text doc v1");
            backupService.createBackup(osFolder, rootNewDoc, "CREATED");

            Path rootTrickyName = osRepo.resolve("Sample testing folder - root file.txt");
            Files.writeString(rootTrickyName, "tricky root v1");
            backupService.createBackup(osFolder, rootTrickyName, "CREATED");

            // 2. Depth-1 subfolder: OS/Sample testing folder/sample.txt (3 versions)
            Path sub1 = osRepo.resolve("Sample testing folder");
            Files.createDirectories(sub1);
            Path sub1Sample = sub1.resolve("sample.txt");
            Files.writeString(sub1Sample, "sub1 sample v1");
            backupService.createBackup(osFolder, sub1Sample, "CREATED");
            Files.writeString(sub1Sample, "sub1 sample v2");
            backupService.createBackup(osFolder, sub1Sample, "MODIFIED");
            Files.writeString(sub1Sample, "sub1 sample v3");
            backupService.createBackup(osFolder, sub1Sample, "MODIFIED");

            // 3. Arbitrary deep nesting: OS/Sample testing folder/ kernel / lab3 / Sample.txt (1 version)
            Path subDeep = sub1.resolve("kernel").resolve("lab3");
            Files.createDirectories(subDeep);
            Path deepSample = subDeep.resolve("Sample.txt");
            Files.writeString(deepSample, "deep kernel lab3 sample v1");
            backupService.createBackup(osFolder, deepSample, "CREATED");

            // Wait until all 8 backups are uploaded/recorded
            env.waitUntil("All 8 backups recorded", 5000, () -> backupService.getBackupsForUser(userId).size() == 8);
            env.waitUntil("Seven distinct legacy keys upload and the colliding key fails safely", 5000, () ->
                backupService.getBackupsForUser(userId).stream().filter(b -> "UPLOADED".equals(b.getUploadStatus())).count() == 7
                    && backupService.getBackupsForUser(userId).stream().filter(b -> "FAILED".equals(b.getUploadStatus())).count() == 1
            );

            // --- Test A: Tree model construction from canonical paths ---
            System.out.println("--- 1. Verifying FileTreeNode Hierarchy Model ---");
            List<Backup> allBackups = backupService.getBackupsForUser(userId);
            Map<String, List<Backup>> fileMap = new LinkedHashMap<>();
            for (Backup b : allBackups) {
                fileMap.computeIfAbsent(b.getOriginalPath(), k -> new ArrayList<>()).add(b);
            }

            MyFilesPanel.FileTreeNode rootNode = MyFilesPanel.buildFileTree(osFolder.getFolderPath(), fileMap);
            env.assertTrue("Root has 3 root-level files", rootNode.getChildFiles().size() == 3);
            env.assertTrue("Root has 1 top-level subfolder ('Sample testing folder')",
                rootNode.getChildFolders().size() == 1 && rootNode.getChildFolders().containsKey("Sample testing folder"));

            // Check that root tricky filename was NOT placed in subfolder
            boolean trickyAtRoot = rootNode.getChildFiles().stream()
                .anyMatch(n -> "Sample testing folder - root file.txt".equals(n.getName()) && n.getDepth() == 0 && "".equals(n.getParentRelativePath()));
            env.assertTrue("Root file with folder-like name stays at root depth 0", trickyAtRoot);

            MyFilesPanel.FileTreeNode sampleTestingNode = rootNode.getChildFolders().get("Sample testing folder");
            env.assertTrue("Subfolder 'Sample testing folder' is at depth 0", sampleTestingNode.getDepth() == 0);
            env.assertTrue("Subfolder 'Sample testing folder' has 1 direct file", sampleTestingNode.getChildFiles().size() == 1);
            MyFilesPanel.FileTreeNode sub1FileNode = sampleTestingNode.getChildFiles().get(0);
            env.assertTrue("Direct file in 'Sample testing folder' is sample.txt at depth 1",
                "sample.txt".equals(sub1FileNode.getName())
                && sub1FileNode.getDepth() == 1
                && "Sample testing folder/sample.txt".equals(sub1FileNode.getRelativePath())
                && "Sample testing folder".equals(sub1FileNode.getParentRelativePath())
                && sub1FileNode.getBackups().size() == 3
                && sub1FileNode.getLatestBackup().getVersion() == 3);

            MyFilesPanel.FileTreeNode kernelNode = sampleTestingNode.getChildFolders().get("kernel");
            env.assertTrue("Nested subfolder 'kernel' exists at depth 1", kernelNode != null && kernelNode.getDepth() == 1);
            MyFilesPanel.FileTreeNode lab3Node = kernelNode.getChildFolders().get("lab3");
            env.assertTrue("Deep subfolder 'lab3' exists at depth 2", lab3Node != null && lab3Node.getDepth() == 2);
            env.assertTrue("Deep file 'Sample.txt' inside lab3 is at depth 3",
                lab3Node.getChildFiles().size() == 1
                && "Sample.txt".equals(lab3Node.getChildFiles().get(0).getName())
                && lab3Node.getChildFiles().get(0).getDepth() == 3
                && "Sample testing folder/kernel/lab3/Sample.txt".equals(lab3Node.getChildFiles().get(0).getRelativePath()));

            // --- Test B: Swing UI Rendering, Indentation, Collapse/Expand, and History/Restore Wiring ---
            System.out.println("--- 2. Verifying Swing Hierarchical Rendering & Actions ---");
            final MyFilesPanel[] panelRef = new MyFilesPanel[1];
            CountDownLatch initLatch = new CountDownLatch(1);
            SwingUtilities.invokeLater(() -> {
                Theme.isDark = false;
                panelRef[0] = new MyFilesPanel(backupService, userId);
                initLatch.countDown();
            });
            initLatch.await(5, TimeUnit.SECONDS);

            // Wait for SwingWorker in loadFiles() to populate listContent
            env.waitUntil("MyFilesPanel rendered rows", 5000, () -> {
                final boolean[] ready = {false};
                try {
                    SwingUtilities.invokeAndWait(() -> {
                        List<JPanel> rows = collectMarkedRows(panelRef[0]);
                        ready[0] = !rows.isEmpty();
                    });
                } catch (Exception ignored) {}
                return ready[0];
            });

            SwingUtilities.invokeAndWait(() -> {
                MyFilesPanel panel = panelRef[0];
                panel.setSize(950, 700);
                layoutRecursive(panel);

                // Verify repository header, root path, ACTIVE badge, Create Checkpoint button preserved
                List<String> allTexts = collectAllLabelTexts(panel);
                env.assertTrue("Repository name 'OS' displayed", allTexts.contains("OS"));
                env.assertTrue("ACTIVE badge displayed", allTexts.contains("ACTIVE"));
                env.assertTrue("Create Checkpoint button displayed", allTexts.contains("Create Checkpoint"));
                env.assertTrue("Monitored Files section header displayed", allTexts.contains("Monitored Files"));

                List<JPanel> rows = collectMarkedRows(panel);
                // Expected rows when expanded:
                // 3 root files + 1 folder ("Sample testing folder") + 1 file ("sample.txt") + 1 folder ("kernel") + 1 folder ("lab3") + 1 file ("Sample.txt") = 8 rows
                env.assertTrue("All 8 hierarchical tree rows rendered when expanded (got " + rows.size() + ")", rows.size() == 8);

                // Verify root files precede subfolder and have depth 0, and nested items appear under their parent folders
                JPanel rootSampleRow = rows.stream()
                    .filter(r -> "FILE".equals(r.getClientProperty("nodeType")) && "Sample.txt".equals(r.getClientProperty("relativePath")))
                    .findFirst().orElse(null);
                JPanel folderSampleTestingRow = rows.stream()
                    .filter(r -> "FOLDER".equals(r.getClientProperty("nodeType")) && "Sample testing folder".equals(r.getClientProperty("relativePath")))
                    .findFirst().orElse(null);
                JPanel sub1SampleRow = rows.stream()
                    .filter(r -> "FILE".equals(r.getClientProperty("nodeType")) && "Sample testing folder/sample.txt".equals(r.getClientProperty("relativePath")))
                    .findFirst().orElse(null);
                JPanel deepSampleRow = rows.stream()
                    .filter(r -> "FILE".equals(r.getClientProperty("nodeType")) && "Sample testing folder/kernel/lab3/Sample.txt".equals(r.getClientProperty("relativePath")))
                    .findFirst().orElse(null);

                env.assertTrue("Root Sample.txt row exists at depth 0",
                    rootSampleRow != null && Integer.valueOf(0).equals(rootSampleRow.getClientProperty("depth")));
                env.assertTrue("Subfolder 'Sample testing folder' row exists at depth 0",
                    folderSampleTestingRow != null && Integer.valueOf(0).equals(folderSampleTestingRow.getClientProperty("depth")));
                env.assertTrue("Nested 'Sample testing folder/sample.txt' row exists at depth 1",
                    sub1SampleRow != null && Integer.valueOf(1).equals(sub1SampleRow.getClientProperty("depth")));
                env.assertTrue("Deep 'Sample testing folder/kernel/lab3/Sample.txt' row exists at depth 3",
                    deepSampleRow != null && Integer.valueOf(3).equals(deepSampleRow.getClientProperty("depth")));

                // Verify ordering: folderSampleTestingRow comes BEFORE sub1SampleRow, which comes BEFORE deepSampleRow
                int idxFolder = rows.indexOf(folderSampleTestingRow);
                int idxSub1File = rows.indexOf(sub1SampleRow);
                int idxDeepFile = rows.indexOf(deepSampleRow);
                env.assertTrue("Subfolder row appears before its child file", idxFolder < idxSub1File);
                env.assertTrue("Depth-1 child file appears before depth-3 grandchild file", idxSub1File < idxDeepFile);

                // Verify row action buttons (History & Restore) are not clipped even on deeply nested rows
                FalconButton rootHistoryBtn = findButtonInRow(rootSampleRow, "History");
                FalconButton sub1HistoryBtn = findButtonInRow(sub1SampleRow, "History");
                FalconButton deepHistoryBtn = findButtonInRow(deepSampleRow, "History");
                FalconButton deepRestoreBtn = findButtonInRow(deepSampleRow, "Restore");
                env.assertTrue("History buttons present on all file rows",
                    rootHistoryBtn != null && sub1HistoryBtn != null && deepHistoryBtn != null && deepRestoreBtn != null);
                env.assertTrue("Deep row Restore button has positive width and fits within row bounds",
                    deepRestoreBtn.getWidth() >= 70 && deepHistoryBtn.getWidth() >= 70
                    && deepSampleRow.getWidth() >= 800);

                // Render visual snapshot of the expanded hierarchy in Light theme
                try {
                    java.io.File scratchDir = new java.io.File("target/regression-screenshots/TestMonitoredFilesHierarchy");
                    if (!scratchDir.exists()) scratchDir.mkdirs();
                    renderToPng(panel, new java.io.File(scratchDir, "monitored_files_tree_light.png"), 950, 560);
                } catch (Exception ignored) {}

                try {
                    Field currentBackupsField = MyFilesPanel.class.getDeclaredField("currentFileBackups");
                    Field contextLabelField = MyFilesPanel.class.getDeclaredField("versionHeaderContext");
                    currentBackupsField.setAccessible(true);
                    contextLabelField.setAccessible(true);

                    // Click History on root Sample.txt (2 versions)
                    rootHistoryBtn.doClick();
                    @SuppressWarnings("unchecked")
                    List<Backup> rootHistBackups = (List<Backup>) currentBackupsField.get(panel);
                    JLabel contextLbl = (JLabel) contextLabelField.get(panel);
                    env.assertTrue("Root Sample.txt History has 2 versions", rootHistBackups.size() == 2);
                    env.assertTrue("Root Sample.txt History latest version is v2", rootHistBackups.get(0).getVersion() == 2);
                    env.assertTrue("Root Sample.txt History targets root originalPath",
                        rootSample.toAbsolutePath().normalize().toString().equals(rootHistBackups.get(0).getOriginalPath()));
                    env.assertTrue("Root Sample.txt History header context is 'OS'", "Repository: OS".equals(contextLbl.getText()));

                    // Click History on nested Sample testing folder/sample.txt (3 versions)
                    sub1HistoryBtn.doClick();
                    @SuppressWarnings("unchecked")
                    List<Backup> sub1HistBackups = (List<Backup>) currentBackupsField.get(panel);
                    env.assertTrue("Nested sample.txt History has 3 versions", sub1HistBackups.size() == 3);
                    env.assertTrue("Nested sample.txt History sorted newest-first (v3 first)", sub1HistBackups.get(0).getVersion() == 3);
                    env.assertTrue("Nested sample.txt History targets subfolder originalPath",
                        sub1Sample.toAbsolutePath().normalize().toString().equals(sub1HistBackups.get(0).getOriginalPath()));
                    env.assertTrue("Nested sample.txt History header context shows 'OS / Sample testing folder'",
                        "Repository: OS / Sample testing folder".equals(contextLbl.getText()));

                    // Click History on deep Sample testing folder/kernel/lab3/Sample.txt (1 version)
                    deepHistoryBtn.doClick();
                    @SuppressWarnings("unchecked")
                    List<Backup> deepHistBackups = (List<Backup>) currentBackupsField.get(panel);
                    env.assertTrue("Deep Sample.txt History has 1 version", deepHistBackups.size() == 1);
                    env.assertTrue("Deep Sample.txt History targets deep originalPath",
                        deepSample.toAbsolutePath().normalize().toString().equals(deepHistBackups.get(0).getOriginalPath()));
                    env.assertTrue("Deep Sample.txt History header context shows 'OS / Sample testing folder / kernel / lab3'",
                        "Repository: OS / Sample testing folder / kernel / lab3".equals(contextLbl.getText()));
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }

                // Test Subfolder Collapse / Expand toggle
                for (MouseListener ml : folderSampleTestingRow.getMouseListeners()) {
                    ml.mouseClicked(new MouseEvent(folderSampleTestingRow, MouseEvent.MOUSE_CLICKED,
                        System.currentTimeMillis(), 0, 10, 10, 1, false));
                }
                List<JPanel> collapsedRows = collectMarkedRows(panel);
                // When "Sample testing folder" is collapsed, only the 3 root files + 1 collapsed subfolder row = 4 rows should be present
                env.assertTrue("Collapsing 'Sample testing folder' hides nested rows (expected 4 rows, got " + collapsedRows.size() + ")",
                    collapsedRows.size() == 4);

                // Expand it back
                JPanel collapsedFolderRow = collapsedRows.stream()
                    .filter(r -> "FOLDER".equals(r.getClientProperty("nodeType")) && "Sample testing folder".equals(r.getClientProperty("relativePath")))
                    .findFirst().orElse(null);
                for (MouseListener ml : collapsedFolderRow.getMouseListeners()) {
                    ml.mouseClicked(new MouseEvent(collapsedFolderRow, MouseEvent.MOUSE_CLICKED,
                        System.currentTimeMillis(), 0, 10, 10, 1, false));
                }
                List<JPanel> reexpandedRows = collectMarkedRows(panel);
                env.assertTrue("Expanding 'Sample testing folder' restores all 8 rows", reexpandedRows.size() == 8);

                // Test Dark theme rendering and save dark snapshot
                Theme.isDark = true;
                for (MouseListener ml : reexpandedRows.stream()
                        .filter(r -> "FOLDER".equals(r.getClientProperty("nodeType")) && "Sample testing folder".equals(r.getClientProperty("relativePath")))
                        .findFirst().orElseThrow().getMouseListeners()) {
                    // Toggle twice to re-render synchronously in Dark mode
                    ml.mouseClicked(new MouseEvent(panel, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0, 10, 10, 1, false));
                }
                List<JPanel> darkCollapsed = collectMarkedRows(panel);
                JPanel darkFolderRow = darkCollapsed.stream()
                    .filter(r -> "FOLDER".equals(r.getClientProperty("nodeType")) && "Sample testing folder".equals(r.getClientProperty("relativePath")))
                    .findFirst().orElseThrow();
                for (MouseListener ml : darkFolderRow.getMouseListeners()) {
                    ml.mouseClicked(new MouseEvent(darkFolderRow, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0, 10, 10, 1, false));
                }
                layoutRecursive(panel);
                try {
                    java.io.File scratchDir = new java.io.File("target/regression-screenshots/TestMonitoredFilesHierarchy");
                    renderToPng(panel, new java.io.File(scratchDir, "monitored_files_tree_dark.png"), 950, 560);
                } catch (Exception ignored) {}
                Theme.isDark = false;
            });

            // --- Test C: Verify Restore targets the exact path when duplicate filenames exist ---
            System.out.println("--- 3. Verifying Path-Accurate Restore for Duplicate Filenames ---");
            // Overwrite sub1Sample on disk with corrupted text, while leaving rootSample untouched
            Files.writeString(sub1Sample, "corrupted nested content");
            Backup sub1V1 = allBackups.stream()
                .filter(b -> b.getOriginalPath().equals(sub1Sample.toAbsolutePath().normalize().toString()) && b.getVersion() == 1)
                .findFirst().orElse(null);
            env.assertTrue("Found v1 backup for nested sample.txt", sub1V1 != null);

            boolean restored = backupService.restoreBackup(sub1V1);
            env.assertTrue("Restored nested sample.txt v1", restored);
            env.assertTrue("Nested sample.txt content restored to 'sub1 sample v1'",
                "sub1 sample v1".equals(Files.readString(sub1Sample)));
            env.assertTrue("Root Sample.txt content remained untouched ('root sample v2')",
                "root sample v2".equals(Files.readString(rootSample)));
            env.assertTrue("Deep Sample.txt content remained untouched ('deep kernel lab3 sample v1')",
                "deep kernel lab3 sample v1".equals(Files.readString(deepSample)));

            backupService.shutdown();
            env.printSummary("TestMonitoredFilesHierarchy");
            if (!env.allPassed()) {
                System.exit(1);
            }
        }
        System.exit(0);
    }

    private static void layoutRecursive(Component comp) {
        comp.doLayout();
        if (comp instanceof Container container) {
            for (Component child : container.getComponents()) {
                layoutRecursive(child);
            }
        }
    }

    private static void renderToPng(Component comp, java.io.File outFile, int w, int h) throws Exception {
        comp.setSize(w, h);
        layoutRecursive(comp);
        java.awt.image.BufferedImage img = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        comp.paint(g2);
        g2.dispose();
        javax.imageio.ImageIO.write(img, "png", outFile);
        System.out.println("Saved visual snapshot: " + outFile.getAbsolutePath());
    }
}
