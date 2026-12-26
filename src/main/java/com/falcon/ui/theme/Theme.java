package com.falcon.ui.theme;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLightLaf;
import javax.swing.*;
import javax.swing.border.Border;
import javax.swing.border.CompoundBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.MatteBorder;
import javax.swing.text.JTextComponent;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Insets;
import java.awt.Window;
import java.util.HashMap;
import java.util.Map;

import java.util.prefs.Preferences;

public class Theme {
    public static boolean isDark = true;
    private static final String PREF_DARK_MODE = "falcon.theme.darkmode";

    static {
        initialize();
    }

    public static void initialize() {
        boolean savedDark = true;
        try {
            Preferences prefs = Preferences.userNodeForPackage(Theme.class);
            savedDark = prefs.getBoolean(PREF_DARK_MODE, true);
        } catch (Exception ignored) {}
        applyTheme(savedDark);
    }

    public static void setDarkMode(boolean dark) {
        setDarkMode(dark, null);
    }

    public static void setDarkMode(boolean dark, Window window) {
        if (isDark == dark && window != null) return;

        try {
            Preferences prefs = Preferences.userNodeForPackage(Theme.class);
            prefs.putBoolean(PREF_DARK_MODE, dark);
        } catch (Exception ignored) {}

        Color oldBackground = Colors.BACKGROUND;
        Color oldCard = Colors.CARD;
        Color oldCardHover = Colors.CARD_HOVER;
        Color oldInputBg = Colors.INPUT_BG;
        Color oldElevated = Colors.ELEVATED;
        Color oldText = Colors.TEXT;
        Color oldSubtext = Colors.SUBTEXT;
        Color oldMuted = Colors.MUTED;
        Color oldBorder = Colors.BORDER;
        Color oldBorderSubtle = Colors.BORDER_SUBTLE;
        Color oldSidebar = Colors.SIDEBAR;
        Color oldSidebarHover = Colors.SIDEBAR_HOVER;
        Color oldSidebarText = Colors.SIDEBAR_TEXT;
        Color oldSidebarActiveText = Colors.SIDEBAR_ACTIVE_TEXT;
        Color oldSidebarSelectedTint = Colors.SIDEBAR_SELECTED_TINT;
        Color oldPrimary = Colors.PRIMARY;
        Color oldPrimaryHover = Colors.PRIMARY_HOVER;
        Color oldPrimarySoft = Colors.PRIMARY_SOFT;
        Color oldSuccess = Colors.SUCCESS;
        Color oldSuccessBg = Colors.SUCCESS_BG;
        Color oldSuccessBorder = Colors.SUCCESS_BORDER;
        Color oldWarning = Colors.WARNING;
        Color oldWarningBg = Colors.WARNING_BG;
        Color oldWarningBorder = Colors.WARNING_BORDER;
        Color oldError = Colors.ERROR;
        Color oldErrorBg = Colors.ERROR_BG;
        Color oldErrorBorder = Colors.ERROR_BORDER;
        Color oldNeutralBadgeBg = Colors.NEUTRAL_BADGE_BG;
        Color oldNeutralBadgeBorder = Colors.NEUTRAL_BADGE_BORDER;

        if (window != null) {
            try {
                com.formdev.flatlaf.extras.FlatAnimatedLafChange.showSnapshot();
            } catch (Exception ignored) {}
        }

        applyTheme(dark);

        if (window != null) {
            Map<Color, Color> mapping = new HashMap<>();
            mapping.put(oldBackground, Colors.BACKGROUND);
            mapping.put(oldCard, Colors.CARD);
            mapping.put(oldCardHover, Colors.CARD_HOVER);
            mapping.put(oldInputBg, Colors.INPUT_BG);
            mapping.put(oldElevated, Colors.ELEVATED);
            mapping.put(oldText, Colors.TEXT);
            mapping.put(oldSubtext, Colors.SUBTEXT);
            mapping.put(oldMuted, Colors.MUTED);
            mapping.put(oldBorder, Colors.BORDER);
            mapping.put(oldBorderSubtle, Colors.BORDER_SUBTLE);
            mapping.put(oldSidebar, Colors.SIDEBAR);
            mapping.put(oldSidebarHover, Colors.SIDEBAR_HOVER);
            mapping.put(oldSidebarText, Colors.SIDEBAR_TEXT);
            mapping.put(oldSidebarActiveText, Colors.SIDEBAR_ACTIVE_TEXT);
            mapping.put(oldSidebarSelectedTint, Colors.SIDEBAR_SELECTED_TINT);
            mapping.put(oldPrimary, Colors.PRIMARY);
            mapping.put(oldPrimaryHover, Colors.PRIMARY_HOVER);
            mapping.put(oldPrimarySoft, Colors.PRIMARY_SOFT);
            mapping.put(oldSuccess, Colors.SUCCESS);
            mapping.put(oldSuccessBg, Colors.SUCCESS_BG);
            mapping.put(oldSuccessBorder, Colors.SUCCESS_BORDER);
            mapping.put(oldWarning, Colors.WARNING);
            mapping.put(oldWarningBg, Colors.WARNING_BG);
            mapping.put(oldWarningBorder, Colors.WARNING_BORDER);
            mapping.put(oldError, Colors.ERROR);
            mapping.put(oldErrorBg, Colors.ERROR_BG);
            mapping.put(oldErrorBorder, Colors.ERROR_BORDER);
            mapping.put(oldNeutralBadgeBg, Colors.NEUTRAL_BADGE_BG);
            mapping.put(oldNeutralBadgeBorder, Colors.NEUTRAL_BADGE_BORDER);

            updateComponentColors(window, mapping);
            if (window instanceof com.falcon.ui.workspace.MainFrame mf) {
                mf.refreshTheme();
            }
            SwingUtilities.updateComponentTreeUI(window);
            window.revalidate();
            window.repaint();

            // Re-validate and re-paint other open windows/dialogs if applicable
            for (Window w : Window.getWindows()) {
                if (w != window && w.isDisplayable()) {
                    updateComponentColors(w, mapping);
                    if (w instanceof com.falcon.ui.workspace.MainFrame mf) {
                        mf.refreshTheme();
                    }
                    SwingUtilities.updateComponentTreeUI(w);
                    w.revalidate();
                    w.repaint();
                }
            }

            try {
                com.formdev.flatlaf.extras.FlatAnimatedLafChange.hideSnapshotWithAnimation();
            } catch (Exception ignored) {}
        }
    }

    private static void updateComponentColors(Component c, Map<Color, Color> mapping) {
        if (c.isBackgroundSet()) {
            Color bg = c.getBackground();
            if (mapping.containsKey(bg)) {
                c.setBackground(mapping.get(bg));
            }
        }
        if (c.isForegroundSet()) {
            Color fg = c.getForeground();
            if (mapping.containsKey(fg)) {
                c.setForeground(mapping.get(fg));
            }
        }
        if (c instanceof JTextComponent tc) {
            Color caret = tc.getCaretColor();
            if (caret != null && mapping.containsKey(caret)) {
                tc.setCaretColor(mapping.get(caret));
            }
        }
        if (c instanceof JComponent jc && jc.getBorder() != null) {
            Border updatedBorder = remapBorder(jc.getBorder(), mapping);
            if (updatedBorder != jc.getBorder()) {
                jc.setBorder(updatedBorder);
            }
        }
        if (c instanceof Container) {
            for (Component child : ((Container) c).getComponents()) {
                updateComponentColors(child, mapping);
            }
        }
    }

    private static Border remapBorder(Border b, Map<Color, Color> mapping) {
        if (b instanceof LineBorder lb) {
            Color lc = lb.getLineColor();
            if (lc != null && mapping.containsKey(lc)) {
                return new LineBorder(mapping.get(lc), lb.getThickness(), lb.getRoundedCorners());
            }
        } else if (b instanceof MatteBorder mb) {
            Color mc = mb.getMatteColor();
            if (mc != null && mapping.containsKey(mc)) {
                Insets in = mb.getBorderInsets();
                return new MatteBorder(in.top, in.left, in.bottom, in.right, mapping.get(mc));
            }
        } else if (b instanceof CompoundBorder cb) {
            Border out = remapBorder(cb.getOutsideBorder(), mapping);
            Border in = remapBorder(cb.getInsideBorder(), mapping);
            if (out != cb.getOutsideBorder() || in != cb.getInsideBorder()) {
                return new CompoundBorder(out, in);
            }
        }
        return b;
    }

    private static void applyTheme(boolean dark) {
        isDark = dark;
        try {
            if (dark) {
                UIManager.setLookAndFeel(new FlatDarkLaf());
                Colors.BACKGROUND = new Color(19, 23, 31);
                Colors.CARD = new Color(27, 33, 44);
                Colors.CARD_HOVER = new Color(34, 41, 54);
                Colors.INPUT_BG = new Color(22, 27, 36);
                Colors.ELEVATED = new Color(32, 39, 52);
                Colors.TEXT = new Color(241, 245, 249);
                Colors.SUBTEXT = new Color(148, 163, 184);
                Colors.MUTED = new Color(100, 116, 139);
                Colors.BORDER = new Color(45, 55, 72);
                Colors.BORDER_SUBTLE = new Color(36, 44, 58);
                Colors.SIDEBAR = new Color(15, 19, 26);
                Colors.SIDEBAR_HOVER = new Color(25, 31, 42);
                Colors.SIDEBAR_TEXT = new Color(203, 213, 225);
                Colors.SIDEBAR_ACTIVE_TEXT = new Color(241, 245, 249);
                Colors.SIDEBAR_SELECTED_TINT = new Color(59, 130, 246, 36);

                Colors.PRIMARY = new Color(59, 130, 246);
                Colors.PRIMARY_HOVER = new Color(37, 99, 235);
                Colors.PRIMARY_SOFT = new Color(59, 130, 246, 30);

                Colors.SUCCESS = new Color(16, 185, 129);
                Colors.SUCCESS_BG = new Color(16, 185, 129, 28);
                Colors.SUCCESS_BORDER = new Color(16, 185, 129, 75);

                Colors.WARNING = new Color(245, 158, 11);
                Colors.WARNING_BG = new Color(245, 158, 11, 28);
                Colors.WARNING_BORDER = new Color(245, 158, 11, 75);

                Colors.ERROR = new Color(239, 68, 68);
                Colors.ERROR_BG = new Color(239, 68, 68, 28);
                Colors.ERROR_BORDER = new Color(239, 68, 68, 75);

                Colors.NEUTRAL_BADGE_BG = new Color(51, 65, 85, 90);
                Colors.NEUTRAL_BADGE_BORDER = new Color(71, 85, 105);
            } else {
                UIManager.setLookAndFeel(new FlatLightLaf());
                // Warm, muted off-white background; subtly darker sidebar; softly tinted cards & inputs (never pure white)
                Colors.BACKGROUND = new Color(242, 240, 234);
                Colors.CARD = new Color(248, 246, 241);
                Colors.CARD_HOVER = new Color(236, 233, 225);
                Colors.INPUT_BG = new Color(245, 243, 238);
                Colors.ELEVATED = new Color(235, 232, 224);
                Colors.TEXT = new Color(24, 33, 47);
                Colors.SUBTEXT = new Color(90, 102, 121);
                Colors.MUTED = new Color(124, 136, 154);
                Colors.BORDER = new Color(214, 210, 200);
                Colors.BORDER_SUBTLE = new Color(226, 223, 214);
                Colors.SIDEBAR = new Color(231, 228, 220);
                Colors.SIDEBAR_HOVER = new Color(220, 216, 207);
                Colors.SIDEBAR_TEXT = new Color(62, 74, 92);
                Colors.SIDEBAR_ACTIVE_TEXT = new Color(15, 23, 42);
                Colors.SIDEBAR_SELECTED_TINT = new Color(37, 99, 235, 28);

                Colors.PRIMARY = new Color(37, 99, 235);
                Colors.PRIMARY_HOVER = new Color(29, 78, 216);
                Colors.PRIMARY_SOFT = new Color(226, 236, 252);

                Colors.SUCCESS = new Color(5, 150, 105);
                Colors.SUCCESS_BG = new Color(212, 243, 228);
                Colors.SUCCESS_BORDER = new Color(110, 220, 176);

                Colors.WARNING = new Color(202, 110, 8);
                Colors.WARNING_BG = new Color(248, 236, 198);
                Colors.WARNING_BORDER = new Color(240, 198, 84);

                Colors.ERROR = new Color(210, 38, 38);
                Colors.ERROR_BG = new Color(248, 222, 222);
                Colors.ERROR_BORDER = new Color(242, 162, 162);

                Colors.NEUTRAL_BADGE_BG = new Color(232, 229, 221);
                Colors.NEUTRAL_BADGE_BORDER = new Color(198, 194, 184);
            }

            // Standard Swing component defaults so all native/uncustomized controls respect the active theme
            UIManager.put("Panel.background", Colors.BACKGROUND);
            UIManager.put("Panel.foreground", Colors.TEXT);
            UIManager.put("Viewport.background", Colors.BACKGROUND);
            UIManager.put("Viewport.foreground", Colors.TEXT);
            UIManager.put("ScrollPane.background", Colors.BACKGROUND);
            UIManager.put("ScrollPane.foreground", Colors.TEXT);

            UIManager.put("OptionPane.background", Colors.CARD);
            UIManager.put("OptionPane.foreground", Colors.TEXT);
            UIManager.put("OptionPane.messageForeground", Colors.TEXT);

            UIManager.put("Label.foreground", Colors.TEXT);
            UIManager.put("Label.disabledForeground", Colors.MUTED);

            UIManager.put("Button.background", Colors.CARD);
            UIManager.put("Button.foreground", Colors.TEXT);
            UIManager.put("Button.disabledText", Colors.MUTED);

            UIManager.put("CheckBox.background", Colors.BACKGROUND);
            UIManager.put("CheckBox.foreground", Colors.TEXT);
            UIManager.put("CheckBox.disabledText", Colors.MUTED);

            UIManager.put("RadioButton.background", Colors.BACKGROUND);
            UIManager.put("RadioButton.foreground", Colors.TEXT);
            UIManager.put("RadioButton.disabledText", Colors.MUTED);

            UIManager.put("ComboBox.background", Colors.INPUT_BG);
            UIManager.put("ComboBox.foreground", Colors.TEXT);
            UIManager.put("ComboBox.buttonBackground", Colors.INPUT_BG);
            UIManager.put("ComboBox.selectionBackground", Colors.PRIMARY);
            UIManager.put("ComboBox.selectionForeground", new Color(248, 250, 252));
            UIManager.put("ComboBox.disabledBackground", Colors.CARD);
            UIManager.put("ComboBox.disabledForeground", Colors.MUTED);

            UIManager.put("List.background", Colors.CARD);
            UIManager.put("List.foreground", Colors.TEXT);
            UIManager.put("List.selectionBackground", Colors.PRIMARY);
            UIManager.put("List.selectionForeground", new Color(248, 250, 252));

            UIManager.put("Table.background", Colors.CARD);
            UIManager.put("Table.foreground", Colors.TEXT);
            UIManager.put("Table.selectionBackground", Colors.PRIMARY_SOFT);
            UIManager.put("Table.selectionForeground", Colors.TEXT);
            UIManager.put("TableHeader.background", Colors.ELEVATED);
            UIManager.put("TableHeader.foreground", Colors.SUBTEXT);

            UIManager.put("TextField.background", Colors.INPUT_BG);
            UIManager.put("TextField.foreground", Colors.TEXT);
            UIManager.put("TextField.caretForeground", Colors.TEXT);
            UIManager.put("TextField.inactiveForeground", Colors.MUTED);
            UIManager.put("TextField.placeholderForeground", Colors.SUBTEXT);

            UIManager.put("PasswordField.background", Colors.INPUT_BG);
            UIManager.put("PasswordField.foreground", Colors.TEXT);
            UIManager.put("PasswordField.caretForeground", Colors.TEXT);
            UIManager.put("PasswordField.placeholderForeground", Colors.SUBTEXT);

            UIManager.put("TextArea.background", Colors.INPUT_BG);
            UIManager.put("TextArea.foreground", Colors.TEXT);
            UIManager.put("TextArea.caretForeground", Colors.TEXT);
            UIManager.put("TextArea.inactiveForeground", Colors.MUTED);

            UIManager.put("PopupMenu.background", Colors.CARD);
            UIManager.put("PopupMenu.foreground", Colors.TEXT);
            UIManager.put("PopupMenu.borderColor", Colors.BORDER);

            UIManager.put("MenuItem.background", Colors.CARD);
            UIManager.put("MenuItem.foreground", Colors.TEXT);
            UIManager.put("MenuItem.selectionBackground", Colors.CARD_HOVER);
            UIManager.put("MenuItem.selectionForeground", Colors.TEXT);

            UIManager.put("ToolTip.background", Colors.ELEVATED);
            UIManager.put("ToolTip.foreground", Colors.TEXT);

            UIManager.put("Component.focusWidth", 1);
            UIManager.put("Button.arc", Dimensions.BUTTON_RADIUS);
            UIManager.put("Component.arc", Dimensions.BUTTON_RADIUS);
            UIManager.put("TextComponent.arc", Dimensions.BUTTON_RADIUS);
            UIManager.put("ScrollBar.thumbArc", 999);
            UIManager.put("ScrollBar.width", 10);
        } catch (Exception e) {
            e.printStackTrace();
        }
    }
}
