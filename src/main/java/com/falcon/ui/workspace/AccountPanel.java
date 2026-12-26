package com.falcon.ui.workspace;

import com.falcon.ui.UserErrors;

import com.falcon.models.User;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

import com.falcon.components.buttons.FalconButton;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.SupabaseAuthService;
import com.falcon.models.Folder;
import com.falcon.models.Backup;
import java.util.List;

/**
 * Read-only account overview. Shows information already held by the signed-in {@link User};
 * no profile editing (that would need database support).
 */
public class AccountPanel extends JPanel {

    private final User user;

    public AccountPanel(User user, FolderService folderService, BackupService backupService) {
        this.user = user;
        setLayout(new BorderLayout());
        setBackground(Colors.BACKGROUND);
        rebuild();
    }

    public void rebuild() {
        removeAll();
        JPanel column = AccountPageKit.createColumn();

        // Identity summary
        column.add(createIdentityHeader(user));
        column.add(Box.createVerticalStrut(28));

        // Profile details
        column.add(AccountPageKit.sectionCaption("Profile"));

        // Editable Username Row
        JPanel usernameRow = new JPanel(new BorderLayout(16, 0)) {
            @Override
            public Dimension getMaximumSize() { return new Dimension(Integer.MAX_VALUE, getPreferredSize().height); }
        };
        usernameRow.setOpaque(false);
        usernameRow.setBorder(new EmptyBorder(14, 18, 14, 18));
        
        JLabel usernameLabel = new JLabel("Username");
        usernameLabel.setFont(Fonts.SMALL);
        usernameLabel.setForeground(Colors.SUBTEXT);
        usernameLabel.setPreferredSize(new Dimension(140, usernameLabel.getPreferredSize().height));
        
        JTextField usernameField = new JTextField(user.getUsername());
        usernameField.setFont(Fonts.BODY);
        usernameField.setBackground(Colors.INPUT_BG);
        usernameField.setForeground(Colors.TEXT);
        usernameField.setCaretColor(Colors.PRIMARY);
        usernameField.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Colors.BORDER, 1, true),
            new EmptyBorder(6, 10, 6, 10)
        ));
        
        com.falcon.components.buttons.FalconButton saveBtn = new com.falcon.components.buttons.FalconButton("Save", true);
        saveBtn.setPreferredSize(new Dimension(80, 32));
        saveBtn.addActionListener(e -> {
            String newName = usernameField.getText().trim();
            if (!newName.isEmpty() && !newName.equals(user.getUsername())) {
                try {
                    com.falcon.services.UserService userService = new com.falcon.services.UserService();
                    if (userService.updateUsername(user.getId(), newName)) {
                        user.setUsername(newName);
                        JOptionPane.showMessageDialog(this, "Username updated successfully.", "Profile", JOptionPane.INFORMATION_MESSAGE);
                        SwingUtilities.getWindowAncestor(this).repaint();
                    } else {
                        JOptionPane.showMessageDialog(this, "Failed to update username.", "Error", JOptionPane.ERROR_MESSAGE);
                    }
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(this, UserErrors.failed("Update profile", "Couldn't update your username. Try again.", ex), "Error", JOptionPane.ERROR_MESSAGE);
                }
            }
        });

        JPanel rightPanel = new JPanel(new BorderLayout(10, 0));
        rightPanel.setOpaque(false);
        rightPanel.add(usernameField, BorderLayout.CENTER);
        rightPanel.add(saveBtn, BorderLayout.EAST);
        
        usernameRow.add(usernameLabel, BorderLayout.WEST);
        usernameRow.add(rightPanel, BorderLayout.CENTER);

        JPanel profileSection = AccountPageKit.section(
            usernameRow,
            AccountPageKit.infoRow("Email", user.getEmail()),
            AccountPageKit.infoRow("Member since", formatDate(user.getCreatedAt()))
        );

        column.add(profileSection);
        column.add(Box.createVerticalStrut(28));

        // Cloud Account (Mandatory in Falcon cloud-first architecture; unlinking is disabled)
        column.add(AccountPageKit.sectionCaption("Cloud Account"));
        boolean isLinked = user.getSupabaseUserId() != null && !user.getSupabaseUserId().isBlank();
        column.add(AccountPageKit.section(
            AccountPageKit.infoRow("Cloud status", isLinked
                ? AccountPageKit.primaryPill("Linked")
                : AccountPageKit.neutralPill("Local Only"))
        ));
        column.add(Box.createVerticalStrut(28));

        // Status
        column.add(AccountPageKit.sectionCaption("Status"));
        column.add(AccountPageKit.section(
            AccountPageKit.infoRow("Account status", AccountPageKit.primaryPill("Active")),
            AccountPageKit.infoRow("Email verification", AccountPageKit.primaryPill("Verified")),
            AccountPageKit.infoRow("Plan", user.isPremium() ? AccountPageKit.primaryPill("Premium") : AccountPageKit.neutralPill("Free"))
        ));
        column.add(Box.createVerticalStrut(16));

        add(AccountPageKit.createPage("Account", "Your Falcon account details.", column),
            BorderLayout.CENTER);
            
        revalidate();
        repaint();
    }

    private JPanel createIdentityHeader(User user) {
        JPanel row = new JPanel(new BorderLayout(16, 0)) {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);

        String name = user.getUsername() == null ? "" : user.getUsername();
        String initial = name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase();
        JLabel avatar = new JLabel(initial, SwingConstants.CENTER) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(Colors.PRIMARY);
                g2.fillOval(0, 0, getWidth(), getHeight());
                g2.dispose();
                super.paintComponent(g);
            }
        };
        avatar.setFont(Fonts.HEADING.deriveFont(22f));
        avatar.setForeground(Color.WHITE);
        avatar.setBackground(Colors.PRIMARY);
        Dimension size = new Dimension(56, 56);
        avatar.setPreferredSize(size);
        avatar.setMinimumSize(size);

        JPanel text = new JPanel();
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        text.setOpaque(false);

        JLabel nameLabel = new JLabel(name);
        nameLabel.setFont(Fonts.BODY_BOLD.deriveFont(18f));
        nameLabel.setForeground(Colors.TEXT);

        JLabel emailLabel = new JLabel(user.getEmail());
        emailLabel.setFont(Fonts.SMALL);
        emailLabel.setForeground(Colors.SUBTEXT);

        text.add(Box.createVerticalGlue());
        text.add(nameLabel);
        text.add(Box.createVerticalStrut(2));
        text.add(emailLabel);
        text.add(Box.createVerticalGlue());

        JPanel avatarHolder = new JPanel(new GridBagLayout());
        avatarHolder.setOpaque(false);
        avatarHolder.add(avatar);

        row.add(avatarHolder, BorderLayout.WEST);
        row.add(text, BorderLayout.CENTER);
        return row;
    }

    /** Shows just the date part of the stored timestamp (e.g. "2026-10-04"). */
    private String formatDate(String createdAt) {
        if (createdAt == null || createdAt.isBlank()) {
            return "\u2014";
        }
        return createdAt.length() >= 10 ? createdAt.substring(0, 10) : createdAt;
    }
}
