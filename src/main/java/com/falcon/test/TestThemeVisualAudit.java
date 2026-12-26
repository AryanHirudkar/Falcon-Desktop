package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.User;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.SnapshotService;
import com.falcon.ui.auth.LaunchFrame;
import com.falcon.ui.auth.LoginFrame;
import com.falcon.ui.auth.RegisterFrame;
import com.falcon.ui.auth.VerifyEmailFrame;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Theme;
import com.falcon.ui.workspace.*;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.text.JTextComponent;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Headless visual rendering & contrast verification test for Falcon Light and Dark themes.
 * Renders every major screen and dialog in both themes, captures PNG snapshots, and
 * programmatically audits every visible component's rendered foreground against its
 * actual rendered background surface.
 */
public class TestThemeVisualAudit {

    private static int passed = 0;
    private static int failed = 0;
    private static final List<String> contrastWarnings = new ArrayList<>();

    private static void assertTrue(String name, boolean cond) {
        if (cond) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name);
        }
    }

    private static double relativeLuminance(Color c) {
        double r = srgbToLinear(c.getRed() / 255.0);
        double g = srgbToLinear(c.getGreen() / 255.0);
        double b = srgbToLinear(c.getBlue() / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double srgbToLinear(double v) {
        return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    private static double contrastRatio(Color c1, Color c2) {
        double l1 = relativeLuminance(c1);
        double l2 = relativeLuminance(c2);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        return (lighter + 0.05) / (darker + 0.05);
    }

    private static BufferedImage renderComponent(Component comp, int width, int height) {
        if (comp instanceof Window w) {
            w.setSize(width, height);
            w.doLayout();
            w.validate();
        } else {
            comp.setSize(width, height);
            comp.doLayout();
            if (comp instanceof Container c) {
                c.validate();
            }
        }
        layoutRecursively(comp);
        BufferedImage img = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g2 = img.createGraphics();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        if (comp instanceof JFrame jf) {
            jf.getContentPane().setSize(width, height);
            layoutRecursively(jf.getContentPane());
            jf.getContentPane().paint(g2);
        } else if (comp instanceof JDialog jd) {
            jd.getContentPane().setSize(width, height);
            layoutRecursively(jd.getContentPane());
            jd.getContentPane().paint(g2);
        } else {
            comp.paint(g2);
        }
        g2.dispose();
        return img;
    }

    private static void layoutRecursively(Component c) {
        c.doLayout();
        if (c instanceof Container cont) {
            for (Component child : cont.getComponents()) {
                layoutRecursively(child);
            }
        }
    }

    private static void saveSnapshot(BufferedImage img, File outDir, String filename) throws Exception {
        File outFile = new File(outDir, filename);
        ImageIO.write(img, "png", outFile);
    }

    private static Color resolveEffectiveBackground(Component c) {
        if (c instanceof com.falcon.components.buttons.FalconButton fb) {
            return fb.isPrimary() ? Colors.PRIMARY : Colors.CARD;
        }
        Component curr = c;
        while (curr != null) {
            if (curr.isBackgroundSet() && curr.getBackground() != null && curr.getBackground().getAlpha() == 255
                    && !curr.getBackground().equals(new Color(242, 242, 242))
                    && !curr.getBackground().equals(new Color(60, 63, 65))) {
                return curr.getBackground();
            }
            if (curr.isOpaque() && curr.getBackground() != null && curr.getBackground().getAlpha() == 255) {
                return curr.getBackground();
            }
            curr = curr.getParent();
        }
        return Colors.BACKGROUND;
    }

    private static void auditComponentContrast(String screenName, boolean darkTheme, Component root) {
        List<String> issues = new ArrayList<>();
        auditTree(screenName, darkTheme, root, issues);
        assertTrue(screenName + " (" + (darkTheme ? "Dark" : "Light") + ") has 0 unreadable text components", issues.isEmpty());
        if (!issues.isEmpty()) {
            for (String iss : issues) {
                System.out.println("    -> " + iss);
                contrastWarnings.add(iss);
            }
        }
    }

    private static void auditTree(String screenName, boolean darkTheme, Component c, List<String> issues) {
        if (!c.isVisible()) return;

        String text = null;
        if (c instanceof JLabel lbl) {
            text = lbl.getText();
        } else if (c instanceof AbstractButton btn) {
            text = btn.getText();
        } else if (c instanceof JTextComponent tc) {
            text = tc.getText();
            if (text == null || text.isEmpty()) text = "[input]";
        } else if (c instanceof JComboBox<?> cb) {
            Object sel = cb.getSelectedItem();
            text = sel != null ? sel.toString() : "[combo]";
        }

        if (text != null && !text.trim().isEmpty()) {
            Color fg = c.getForeground();
            Color bg = resolveEffectiveBackground(c);
            if (fg != null && bg != null) {
                double cr = contrastRatio(fg, bg);
                double minRatio = c.isEnabled() ? 2.8 : 1.8;
                if (darkTheme) {
                    double fgLum = relativeLuminance(fg);
                    double bgLum = relativeLuminance(bg);
                    if (bgLum < 0.15 && fgLum < 0.12) {
                        issues.add(String.format("%s [Dark]: dark text (%d,%d,%d) on dark bg (%d,%d,%d) CR=%.2f in %s ('%s')",
                            screenName, fg.getRed(), fg.getGreen(), fg.getBlue(),
                            bg.getRed(), bg.getGreen(), bg.getBlue(),
                            cr, c.getClass().getSimpleName(), truncate(text)));
                    } else if (cr < minRatio) {
                        issues.add(String.format("%s [Dark]: low contrast CR=%.2f fg=(%d,%d,%d) bg=(%d,%d,%d) in %s ('%s')",
                            screenName, cr, fg.getRed(), fg.getGreen(), fg.getBlue(),
                            bg.getRed(), bg.getGreen(), bg.getBlue(),
                            c.getClass().getSimpleName(), truncate(text)));
                    }
                } else {
                    double fgLum = relativeLuminance(fg);
                    double bgLum = relativeLuminance(bg);
                    if (bgLum > 0.65 && fgLum > 0.70 && !(c instanceof AbstractButton && bg.equals(Colors.PRIMARY))) {
                        issues.add(String.format("%s [Light]: light text (%d,%d,%d) on light bg (%d,%d,%d) CR=%.2f in %s ('%s')",
                            screenName, fg.getRed(), fg.getGreen(), fg.getBlue(),
                            bg.getRed(), bg.getGreen(), bg.getBlue(),
                            cr, c.getClass().getSimpleName(), truncate(text)));
                    } else if (cr < minRatio && !(c instanceof AbstractButton && bg.equals(Colors.PRIMARY))) {
                        issues.add(String.format("%s [Light]: low contrast CR=%.2f fg=(%d,%d,%d) bg=(%d,%d,%d) in %s ('%s')",
                            screenName, cr, fg.getRed(), fg.getGreen(), fg.getBlue(),
                            bg.getRed(), bg.getGreen(), bg.getBlue(),
                            c.getClass().getSimpleName(), truncate(text)));
                    }
                }
            }
        }

        if (!darkTheme && c.isOpaque() && c.getBackground() != null) {
            Color bg = c.getBackground();
            if (bg.getRed() == 255 && bg.getGreen() == 255 && bg.getBlue() == 255 && bg.getAlpha() == 255) {
                issues.add(String.format("%s [Light]: pure white (255,255,255) background on %s",
                    screenName, c.getClass().getSimpleName()));
            }
        }

        if (c instanceof Container cont) {
            for (Component child : cont.getComponents()) {
                auditTree(screenName, darkTheme, child, issues);
            }
        }
    }

    private static String truncate(String s) {
        String clean = s.replaceAll("<[^>]+>", "").trim();
        return clean.length() > 35 ? clean.substring(0, 35) + "..." : clean;
    }

    private static void waitForWorkers() throws Exception {
        for (int i = 0; i < 15; i++) {
            Thread.sleep(60);
            SwingUtilities.invokeAndWait(() -> {});
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("=== Falcon Theme Contrast & Visual Audit ===");

        File snapshotsDir = new File("target/regression-screenshots/TestThemeVisualAudit");
        snapshotsDir.mkdirs();

        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            BackupService backupService = new BackupService(IsolatedTestEnv.stubStorage());
            FolderService folderService = new FolderService();
            SnapshotService snapshotService = new SnapshotService();

            int userId = env.createUser("aryan_dev", "fixture-eaa0f14c7528@example.invalid");
            User testUser = new User(userId, "aryan_dev", "fixture-eaa0f14c7528@example.invalid", "hash", env.now());

            Path repoDir = env.createDirectory("FalconRepo");
            Files.createDirectories(repoDir.resolve("src/ui"));
            Path file1 = repoDir.resolve("README.md");
            Path file2 = repoDir.resolve("src/ui/App.java");
            Path v1Archive = env.root().resolve("v1_readme.md");
            Path v2Archive = env.root().resolve("v2_readme.md");
            Files.writeString(v1Archive, "# Falcon Project\nInitial version line 1\nLine 2\n", StandardCharsets.UTF_8);
            Files.writeString(v2Archive, "# Falcon Project\nUpdated version line 1\nLine 2 modified\nAdded line 3\n", StandardCharsets.UTF_8);

            Files.writeString(file1, "# Falcon Project\nInitial version line 1\nLine 2\n", StandardCharsets.UTF_8);
            Files.writeString(file2, "public class App {\n    public static void main(String[] args) {}\n}\n", StandardCharsets.UTF_8);

            Folder folder = new Folder(userId, "FalconRepo", repoDir.toAbsolutePath().toString(), env.now());
            folderService.addFolder(folder);
            List<Folder> userFolders = folderService.getFoldersForUser(userId);
            Folder savedFolder = userFolders.get(0);
            int folderId = savedFolder.getId();

            backupService.createBackup(savedFolder, file1, "CREATED");
            Files.writeString(file1, "# Falcon Project\nUpdated version line 1\nLine 2 modified\nAdded line 3\n", StandardCharsets.UTF_8);
            backupService.createBackup(savedFolder, file1, "MODIFIED");
            backupService.createBackup(savedFolder, file2, "CREATED");

            try (var conn = DatabaseManager.getConnection()) {
                try (var ps = conn.prepareStatement("UPDATE backups SET backup_path = ?, upload_status = 'UPLOADED' WHERE file_name = 'README.md' AND version = 1")) {
                    ps.setString(1, v1Archive.toAbsolutePath().toString());
                    ps.executeUpdate();
                }
                try (var ps = conn.prepareStatement("UPDATE backups SET backup_path = ?, upload_status = 'UPLOADED' WHERE file_name = 'README.md' AND version = 2")) {
                    ps.setString(1, v2Archive.toAbsolutePath().toString());
                    ps.executeUpdate();
                }
            }

            snapshotService.createSnapshot(userId, folderId, "v1.0 Milestone", "Initial release checkpoint with core UI and dark/light theme support.");

            List<Backup> backups = backupService.getBackupsForUser(userId);
            try (var conn = DatabaseManager.getConnection();
                 var ps = conn.prepareStatement("INSERT INTO shares (user_id, backup_id, owner_username, visibility, share_token, status, file_name, version, created_at) VALUES (?, ?, 'aryan_dev', 'PUBLIC', 'tok_123', 'ACTIVE', 'README.md', 2, ?)")) {
                ps.setInt(1, userId);
                ps.setInt(2, backups.get(0).getId());
                ps.setString(3, env.now());
                ps.executeUpdate();
            }

            // 1. Verify Light Theme Token Requirements
            SwingUtilities.invokeAndWait(() -> Theme.setDarkMode(false));
            assertTrue("Light theme Colors.BACKGROUND is warm muted off-white (not pure white)",
                !Colors.BACKGROUND.equals(Color.WHITE) && Colors.BACKGROUND.getRed() >= 235 && Colors.BACKGROUND.getRed() <= 246
                && Colors.BACKGROUND.getRed() > Colors.BACKGROUND.getBlue());
            assertTrue("Light theme Colors.SIDEBAR is subtly darker than BACKGROUND",
                relativeLuminance(Colors.SIDEBAR) < relativeLuminance(Colors.BACKGROUND)
                && relativeLuminance(Colors.SIDEBAR) > 0.65);
            assertTrue("Light theme Colors.CARD is softly tinted (not pure white)",
                !Colors.CARD.equals(Color.WHITE) && Colors.CARD.getRed() < 252);
            assertTrue("Light theme Colors.INPUT_BG is softly tinted (not pure white)",
                !Colors.INPUT_BG.equals(Color.WHITE) && Colors.INPUT_BG.getRed() < 250);
            assertTrue("Light theme Colors.TEXT vs BACKGROUND contrast >= 10:1",
                contrastRatio(Colors.TEXT, Colors.BACKGROUND) >= 10.0);
            assertTrue("Light theme Colors.SUBTEXT vs BACKGROUND contrast >= 4.5:1",
                contrastRatio(Colors.SUBTEXT, Colors.BACKGROUND) >= 4.5);
            assertTrue("Light theme Colors.SIDEBAR_TEXT vs SIDEBAR contrast >= 6.0:1",
                contrastRatio(Colors.SIDEBAR_TEXT, Colors.SIDEBAR) >= 6.0);

            // 2. Verify Dark Theme Token Requirements
            SwingUtilities.invokeAndWait(() -> Theme.setDarkMode(true));
            assertTrue("Dark theme Colors.TEXT vs BACKGROUND contrast >= 12:1",
                contrastRatio(Colors.TEXT, Colors.BACKGROUND) >= 12.0);
            assertTrue("Dark theme Colors.SUBTEXT vs BACKGROUND contrast >= 5.5:1",
                contrastRatio(Colors.SUBTEXT, Colors.BACKGROUND) >= 5.5);
            assertTrue("Dark theme Colors.SIDEBAR_TEXT vs SIDEBAR contrast >= 9.0:1",
                contrastRatio(Colors.SIDEBAR_TEXT, Colors.SIDEBAR) >= 9.0);

            // 3. Render and audit all screens in both Light and Dark themes
            for (boolean dark : new boolean[]{false, true}) {
                String suffix = dark ? "dark" : "light";
                SwingUtilities.invokeAndWait(() -> Theme.setDarkMode(dark));

                // Auth Screens
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        LaunchFrame launch = new LaunchFrame();
                        BufferedImage img = renderComponent(launch, 960, 640);
                        saveSnapshot(img, snapshotsDir, "01_launch_" + suffix + ".png");
                        auditComponentContrast("LaunchFrame", dark, launch.getContentPane());
                        launch.dispose();

                        LoginFrame login = new LoginFrame();
                        BufferedImage imgLogin = renderComponent(login, 960, 640);
                        saveSnapshot(imgLogin, snapshotsDir, "02_login_" + suffix + ".png");
                        auditComponentContrast("LoginFrame", dark, login.getContentPane());
                        login.dispose();

                        RegisterFrame reg = new RegisterFrame();
                        BufferedImage imgReg = renderComponent(reg, 960, 680);
                        saveSnapshot(imgReg, snapshotsDir, "03_register_" + suffix + ".png");
                        auditComponentContrast("RegisterFrame", dark, reg.getContentPane());
                        reg.dispose();

                        VerifyEmailFrame otp = new VerifyEmailFrame("aryan_dev", "fixture-eaa0f14c7528@example.invalid", null, null, null);
                        BufferedImage imgOtp = renderComponent(otp, 960, 640);
                        saveSnapshot(imgOtp, snapshotsDir, "04_verify_otp_" + suffix + ".png");
                        auditComponentContrast("VerifyEmailFrame", dark, otp.getContentPane());
                        otp.dispose();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });

                // Main Workspace Screens
                final MainFrame[] mfHolder = new MainFrame[1];
                SwingUtilities.invokeAndWait(() -> {
                    mfHolder[0] = new MainFrame(testUser);
                    mfHolder[0].setSize(1280, 800);
                });
                waitForWorkers();

                String[] navPages = {"Overview", "Repositories", "Checkpoints", "Activity", "Sharing", "Downloads", MainFrame.PAGE_ACCOUNT, MainFrame.PAGE_SETTINGS, MainFrame.PAGE_PREMIUM};
                int idx = 5;
                for (String page : navPages) {
                    final int pageIdx = idx++;
                    SwingUtilities.invokeAndWait(() -> mfHolder[0].selectNav(page));
                    waitForWorkers();
                    SwingUtilities.invokeAndWait(() -> {
                        try {
                            BufferedImage img = renderComponent(mfHolder[0], 1280, 800);
                            saveSnapshot(img, snapshotsDir, String.format("%02d_workspace_%s_%s.png", pageIdx, page.toLowerCase(), suffix));
                            auditComponentContrast("MainFrame:" + page, dark, mfHolder[0].getContentPane());
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    });
                }

                // Sharing Grid View
                SwingUtilities.invokeAndWait(() -> {
                    mfHolder[0].selectNav("Sharing");
                    mfHolder[0].getSharingPanel().setViewMode(SharingPanel.ViewMode.GRID);
                });
                waitForWorkers();
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        BufferedImage img = renderComponent(mfHolder[0], 1280, 800);
                        saveSnapshot(img, snapshotsDir, "14_sharing_grid_" + suffix + ".png");
                        auditComponentContrast("MainFrame:SharingGrid", dark, mfHolder[0].getContentPane());
                        mfHolder[0].getSharingPanel().setViewMode(SharingPanel.ViewMode.LIST);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });

                // Version History Sub-screen inside MyFilesPanel
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        mfHolder[0].selectNav("Repositories");
                        MyFilesPanel mfp = mfHolder[0].getMyFilesPanel();
                        List<Backup> readmeBackups = new ArrayList<>();
                        for (Backup b : backups) {
                            if ("README.md".equals(b.getFileName())) readmeBackups.add(b);
                        }
                        Method showVer = MyFilesPanel.class.getDeclaredMethod("showVersions", String.class, List.class, int.class, String.class);
                        showVer.setAccessible(true);
                        showVer.invoke(mfp, "README.md", readmeBackups, readmeBackups.size(), "FalconRepo");
                        BufferedImage img = renderComponent(mfHolder[0], 1280, 800);
                        saveSnapshot(img, snapshotsDir, "15_version_history_" + suffix + ".png");
                        auditComponentContrast("MainFrame:VersionHistory", dark, mfHolder[0].getContentPane());
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });

                // Dialogs: Create Share Dialog, VersionCompareDialog, ViewVersionDialog, ProfileMenu
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        JDialog shareDlg = mfHolder[0].getSharingPanel().buildCreateShareDialog();
                        BufferedImage imgShareDlg = renderComponent(shareDlg, 490, 580);
                        saveSnapshot(imgShareDlg, snapshotsDir, "16_dialog_create_share_" + suffix + ".png");
                        auditComponentContrast("CreateShareDialog", dark, shareDlg.getContentPane());
                        shareDlg.dispose();

                        ProfileMenu pm = new ProfileMenu(mfHolder[0], testUser);
                        pm.pack();
                        BufferedImage imgPm = renderComponent(pm, pm.getPreferredSize().width, pm.getPreferredSize().height);
                        saveSnapshot(imgPm, snapshotsDir, "19_popup_profile_menu_" + suffix + ".png");
                        auditComponentContrast("ProfileMenu", dark, pm);
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });

                List<Backup> readmeBackups = new ArrayList<>();
                for (Backup b : backups) {
                    if ("README.md".equals(b.getFileName())) readmeBackups.add(b);
                }
                if (readmeBackups.size() >= 2) {
                    final VersionCompareDialog[] cmpHolder = new VersionCompareDialog[1];
                    SwingUtilities.invokeAndWait(() -> cmpHolder[0] = new VersionCompareDialog(mfHolder[0], readmeBackups.get(1), readmeBackups.get(0), backupService));
                    waitForWorkers();
                    SwingUtilities.invokeAndWait(() -> {
                        try {
                            BufferedImage imgCmp = renderComponent(cmpHolder[0], 920, 660);
                            saveSnapshot(imgCmp, snapshotsDir, "17_dialog_version_compare_" + suffix + ".png");
                            auditComponentContrast("VersionCompareDialog", dark, cmpHolder[0].getContentPane());
                            cmpHolder[0].dispose();
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    });
                }

                final ViewVersionDialog[] viewHolder = new ViewVersionDialog[1];
                SwingUtilities.invokeAndWait(() -> viewHolder[0] = new ViewVersionDialog(mfHolder[0], readmeBackups.get(0), true, backupService, null));
                waitForWorkers();
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        BufferedImage imgView = renderComponent(viewHolder[0], 860, 620);
                        saveSnapshot(imgView, snapshotsDir, "18_dialog_view_version_" + suffix + ".png");
                        auditComponentContrast("ViewVersionDialog", dark, viewHolder[0].getContentPane());
                        viewHolder[0].dispose();
                    } catch (Exception e) {
                        throw new RuntimeException(e);
                    }
                });

                // Test live theme toggle while MainFrame is open on Checkpoints
                if (!dark) {
                    SwingUtilities.invokeAndWait(() -> {
                        mfHolder[0].selectNav("Checkpoints");
                    });
                    waitForWorkers();
                    SwingUtilities.invokeAndWait(() -> {
                        Theme.setDarkMode(true, mfHolder[0]);
                    });
                    waitForWorkers();
                    SwingUtilities.invokeAndWait(() -> {
                        try {
                            BufferedImage img = renderComponent(mfHolder[0], 1280, 800);
                            saveSnapshot(img, snapshotsDir, "20_live_toggle_light_to_dark_checkpoints.png");
                            auditComponentContrast("LiveToggle:LightToDark:Checkpoints", true, mfHolder[0].getContentPane());
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    });
                }

                SwingUtilities.invokeAndWait(() -> mfHolder[0].dispose());
            }

            backupService.shutdown();
        }

        System.out.println("\n=== Summary: " + passed + " passed, " + failed + " failed ===");
        if (failed > 0) {
            System.exit(1);
        }
        System.exit(0);
    }
}
