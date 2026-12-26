package com.falcon.ui.workspace;

import com.falcon.database.DatabaseManager;
import com.falcon.models.User;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.io.File;

/**
 * Settings page. Only shows things that are real in the current application:
 * read-only status of protection/cloud backup, the local data location (with a working
 * "Open folder" action), appearance and version info. No placeholder toggles.
 */
public class SettingsPanel extends JPanel {

    public SettingsPanel(User user) {
        this(user, false);
    }

    public SettingsPanel(User user, boolean cloudBackupConfigured) {
        setLayout(new BorderLayout());
        setBackground(Colors.BACKGROUND);

        JPanel column = AccountPageKit.createColumn();

        // Appearance
        column.add(AccountPageKit.sectionCaption("Appearance"));
        
        JPanel themeRow = new JPanel(new BorderLayout(16, 0)) {
            @Override
            public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        themeRow.setOpaque(false);
        themeRow.setBorder(new EmptyBorder(14, 18, 14, 18));
        
        JLabel themeLabel = new JLabel("Theme");
        themeLabel.setFont(Fonts.SMALL);
        themeLabel.setForeground(Colors.SUBTEXT);
        themeLabel.setPreferredSize(new Dimension(140, themeLabel.getPreferredSize().height));
        
        String[] themes = {"Light", "Dark"};
        JComboBox<String> themeCombo = new JComboBox<>(themes);
        themeCombo.setSelectedItem(com.falcon.ui.theme.Theme.isDark ? "Dark" : "Light");
        themeCombo.setFont(Fonts.BODY);
        themeCombo.setBackground(Colors.INPUT_BG);
        themeCombo.setForeground(Colors.TEXT);
        themeCombo.setPreferredSize(new Dimension(140, 32));
        themeCombo.addActionListener(e -> {
            boolean isDark = "Dark".equals(themeCombo.getSelectedItem());
            Window window = SwingUtilities.getWindowAncestor(this);
            com.falcon.ui.theme.Theme.setDarkMode(isDark, window);
        });
        
        JPanel rightPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        rightPanel.setOpaque(false);
        rightPanel.add(themeCombo);
        
        themeRow.add(themeLabel, BorderLayout.WEST);
        themeRow.add(rightPanel, BorderLayout.CENTER);
        
        column.add(AccountPageKit.section(themeRow));
        column.add(Box.createVerticalStrut(28));

        // About
        column.add(AccountPageKit.sectionCaption("About"));
        column.add(AccountPageKit.section(
            AccountPageKit.infoRow("Application", "Falcon"),
            AccountPageKit.infoRow("Version", "1.0.0"),
            AccountPageKit.infoRow("Signed in as", user.getEmail())
        ));

        add(AccountPageKit.createPage("Settings", "Preferences and application information.", column), BorderLayout.CENTER);
    }

    private File resolveDataDirectory() {
        File db = new File(DatabaseManager.getDatabasePath()).getAbsoluteFile();
        File parent = db.getParentFile();
        return parent != null ? parent : db;
    }

    private void openDirectory(File dir) {
        try {
            Desktop.getDesktop().open(dir);
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(this,
                "Could not open the folder:\n" + dir.getAbsolutePath(),
                "Settings", JOptionPane.WARNING_MESSAGE);
        }
    }
}
