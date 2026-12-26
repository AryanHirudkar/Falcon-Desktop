package com.falcon.ui.workspace;

import com.falcon.ui.UserErrors;

import com.falcon.components.buttons.FalconButton;
import com.falcon.models.Backup;
import com.falcon.services.BackupService;
import com.falcon.services.VersionDiffService;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;
import com.falcon.ui.theme.Theme;
import com.falcon.utils.FalconIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.MatteBorder;
import java.awt.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Modal preview dialog for inspecting a specific file version's content
 * (for text files) or metadata & checksums (for binary files).
 */
public class ViewVersionDialog extends JDialog {

    private final Backup backup;
    private final BackupService backupService;
    private final boolean isLatest;
    private final Runnable onRestoreRequested;

    private JPanel bodyPanel;
    private JLabel statusBar;
    private FalconButton restoreBtn;

    public ViewVersionDialog(Window owner, Backup backup, boolean isLatest,
                             BackupService backupService, Runnable onRestoreRequested) {
        super(owner, "Version Preview - " + (backup != null ? backup.getFileName() : "File"), ModalityType.APPLICATION_MODAL);
        this.backup = backup;
        this.isLatest = isLatest;
        this.backupService = backupService;
        this.onRestoreRequested = onRestoreRequested;

        setSize(820, 600);
        setMinimumSize(new Dimension(640, 440));
        setLocationRelativeTo(owner);
        getContentPane().setBackground(Colors.BACKGROUND);
        setLayout(new BorderLayout());

        initUI();
    }

    private void initUI() {
        if (backup == null) {
            dispose();
            return;
        }

        // 1. Header Panel
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(true);
        header.setBackground(Colors.CARD);
        header.setBorder(BorderFactory.createCompoundBorder(
            new MatteBorder(0, 0, 1, 0, Colors.BORDER),
            new EmptyBorder(16, 24, 16, 24)
        ));

        JPanel headerLeft = new JPanel();
        headerLeft.setLayout(new BoxLayout(headerLeft, BoxLayout.Y_AXIS));
        headerLeft.setOpaque(false);

        // Title row: File Icon + File Name + Badges
        JPanel titleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        titleRow.setOpaque(false);
        titleRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        titleRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));

        JLabel fileIcon = new JLabel(FalconIcons.file(Colors.PRIMARY, 18));
        titleRow.add(fileIcon);

        JLabel titleLbl = new JLabel(backup.getFileName());
        titleLbl.setFont(Fonts.TITLE.deriveFont(18f));
        titleLbl.setForeground(Colors.TEXT);
        titleRow.add(titleLbl);

        JLabel verBadge = createPillBadge("Version " + backup.getVersion(),
            Colors.NEUTRAL_BADGE_BG,
            Colors.TEXT);
        titleRow.add(verBadge);

        if (isLatest) {
            JLabel latestBadge = createPillBadge("Latest",
                Colors.PRIMARY_SOFT,
                Colors.PRIMARY);
            titleRow.add(latestBadge);
        }

        if (backup.isPinned()) {
            JLabel pinBadge = createPillBadge("Pinned",
                Colors.WARNING_BG,
                Colors.WARNING);
            pinBadge.setIcon(FalconIcons.pin(Colors.WARNING, 10));
            pinBadge.setIconTextGap(4);
            titleRow.add(pinBadge);
        }

        if (backup.getLabel() != null && !backup.getLabel().isBlank()) {
            JLabel labelLbl = new JLabel("\u2014  " + backup.getLabel().trim());
            labelLbl.setFont(Fonts.BODY.deriveFont(13f));
            labelLbl.setForeground(Colors.TEXT);
            labelLbl.setBorder(new EmptyBorder(0, 0, 0, 6));
            titleRow.add(labelLbl);
        }

        headerLeft.add(titleRow);
        headerLeft.add(Box.createVerticalStrut(6));

        // Subtitle row: Date, size, event
        String dateStr = backup.getCreatedAt() != null ? backup.getCreatedAt() : "Unknown date";
        if (dateStr.length() > 16) dateStr = dateStr.substring(0, 16);
        Long sizeBytes = MyFilesPanel.resolveVersionFileSize(backup, isLatest);
        String sizeFormatted = MyFilesPanel.formatFileSize(sizeBytes);
        String event = MyFilesPanel.formatEventType(backup.getEventType());

        JPanel subRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        subRow.setOpaque(false);
        subRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        subRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));
        subRow.setBorder(new EmptyBorder(0, 26, 0, 0));

        JLabel subLbl = new JLabel(String.format("Recorded %s   \u00B7   %s   \u00B7   %s", dateStr, event, sizeFormatted));
        subLbl.setFont(Fonts.BODY.deriveFont(12f));
        subLbl.setForeground(Colors.SUBTEXT);
        subRow.add(subLbl);
        headerLeft.add(subRow);

        header.add(headerLeft, BorderLayout.CENTER);
        add(header, BorderLayout.NORTH);

        // 2. Body Panel (Loading indicator first)
        bodyPanel = new JPanel(new BorderLayout());
        bodyPanel.setOpaque(false);

        JLabel loadingLbl = new JLabel("Loading version content...", SwingConstants.CENTER);
        loadingLbl.setFont(Fonts.BODY);
        loadingLbl.setForeground(Colors.SUBTEXT);
        bodyPanel.add(loadingLbl, BorderLayout.CENTER);

        add(bodyPanel, BorderLayout.CENTER);

        // 3. Footer with Status Bar & Actions
        JPanel footer = new JPanel(new BorderLayout());
        footer.setOpaque(true);
        footer.setBackground(Colors.CARD);
        footer.setBorder(new MatteBorder(1, 0, 0, 0, Colors.BORDER));

        JPanel footerLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 20, 12));
        footerLeft.setOpaque(false);
        statusBar = new JLabel("Loading...");
        statusBar.setFont(Fonts.CAPTION);
        statusBar.setForeground(Colors.SUBTEXT);
        footerLeft.add(statusBar);
        footer.add(footerLeft, BorderLayout.WEST);

        JPanel footerRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 12));
        footerRight.setOpaque(false);

        if (onRestoreRequested != null) {
            restoreBtn = new FalconButton("Restore This Version", true);
            restoreBtn.setPreferredSize(new Dimension(160, 32));
            restoreBtn.setFont(Fonts.LABEL.deriveFont(12f));
            restoreBtn.addActionListener(e -> {
                dispose();
                onRestoreRequested.run();
            });
            footerRight.add(restoreBtn);
        }

        FalconButton closeBtn = new FalconButton("Close", false);
        closeBtn.setPreferredSize(new Dimension(84, 32));
        closeBtn.setFont(Fonts.LABEL.deriveFont(12f));
        closeBtn.addActionListener(e -> dispose());
        footerRight.add(closeBtn);

        footer.add(footerRight, BorderLayout.EAST);
        add(footer, BorderLayout.SOUTH);

        // 4. Load Content in background worker
        loadContent();
    }

    private void loadContent() {
        new SwingWorker<byte[], Void>() {
            @Override
            protected byte[] doInBackground() throws Exception {
                return backupService.getVersionContent(backup);
            }

            @Override
            protected void done() {
                bodyPanel.removeAll();
                try {
                    byte[] data = get();
                    boolean binary = VersionDiffService.isBinary(data, backup.getFileName());

                    if (binary) {
                        bodyPanel.add(createBinaryView(data), BorderLayout.CENTER);
                        statusBar.setText(String.format("Binary Content \u00B7 %s (%d bytes)",
                            MyFilesPanel.formatFileSize((long) data.length), data.length));
                    } else {
                        bodyPanel.add(createTextView(data), BorderLayout.CENTER);
                    }
                } catch (Exception ex) {
                    bodyPanel.add(createUnavailableView(ex), BorderLayout.CENTER);
                    statusBar.setText("Content Unavailable");
                    if (restoreBtn != null) {
                        restoreBtn.setEnabled(false);
                    }
                }
                bodyPanel.revalidate();
                bodyPanel.repaint();
            }
        }.execute();
    }

    private JComponent createTextView(byte[] data) {
        String text = new String(data, StandardCharsets.UTF_8);
        int lineCount = text.isEmpty() ? 0 : text.split("\r\n|\r|\n", -1).length;
        int charCount = text.length();
        statusBar.setText(String.format("Lines: %d  \u00B7  Characters: %d  \u00B7  Size: %s  \u00B7  Encoding: UTF-8",
            lineCount, charCount, MyFilesPanel.formatFileSize((long) data.length)));

        JTextArea textArea = new JTextArea(text);
        textArea.setEditable(false);
        textArea.setFont(Fonts.MONO.deriveFont(13f));
        textArea.setForeground(Colors.TEXT);
        textArea.setBackground(Colors.INPUT_BG);
        textArea.setCaretColor(Colors.TEXT);
        textArea.setMargin(new Insets(12, 16, 12, 16));
        textArea.setTabSize(4);

        JScrollPane scrollPane = new JScrollPane(textArea);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        scrollPane.getVerticalScrollBar().setUnitIncrement(20);
        scrollPane.getHorizontalScrollBar().setUnitIncrement(20);

        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.setBorder(new EmptyBorder(16, 20, 16, 20));

        JPanel cardBorder = new JPanel(new BorderLayout());
        cardBorder.setOpaque(false);
        cardBorder.setBorder(new LineBorder(Colors.BORDER, 1, true));
        cardBorder.add(scrollPane, BorderLayout.CENTER);

        wrapper.add(cardBorder, BorderLayout.CENTER);
        return wrapper;
    }

    private JComponent createBinaryView(byte[] data) {
        JPanel wrapper = new JPanel(new GridBagLayout());
        wrapper.setOpaque(false);
        wrapper.setBorder(new EmptyBorder(24, 28, 24, 28));

        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setOpaque(true);
        card.setBackground(Colors.CARD);
        card.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(Colors.BORDER, 1, true),
            new EmptyBorder(24, 28, 24, 28)
        ));
        card.setPreferredSize(new Dimension(540, 260));

        JLabel title = new JLabel("Binary File Version", FalconIcons.file(Colors.PRIMARY, 20), SwingConstants.LEFT);
        title.setFont(Fonts.TITLE.deriveFont(16f));
        title.setForeground(Colors.TEXT);
        card.add(title);
        card.add(Box.createVerticalStrut(12));

        String sha256 = VersionDiffService.computeSha256(data);

        JLabel info = new JLabel(String.format("<html><b>File:</b> %s<br><b>Size:</b> %s (%d bytes)<br><b>SHA-256 Checksum:</b></html>",
            backup.getFileName(), MyFilesPanel.formatFileSize((long) data.length), data.length));
        info.setFont(Fonts.BODY.deriveFont(13f));
        info.setForeground(Colors.TEXT);
        card.add(info);
        card.add(Box.createVerticalStrut(6));

        JTextField hashField = new JTextField(sha256);
        hashField.setEditable(false);
        hashField.setFont(Fonts.MONO);
        hashField.setForeground(Colors.TEXT);
        hashField.setBackground(Colors.INPUT_BG);
        hashField.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(Colors.BORDER, 1, true),
            new EmptyBorder(4, 8, 4, 8)
        ));
        hashField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
        card.add(hashField);
        card.add(Box.createVerticalStrut(16));

        JLabel note = new JLabel("<html>Direct text preview is not applicable to binary files.<br>Use <b>Restore</b> to extract this version to disk.</html>");
        note.setFont(Fonts.BODY.deriveFont(12f));
        note.setForeground(Colors.SUBTEXT);
        card.add(note);

        wrapper.add(card);
        return wrapper;
    }

    private JComponent createUnavailableView(Exception ex) {
        JPanel wrapper = new JPanel(new GridBagLayout());
        wrapper.setOpaque(false);
        wrapper.setBorder(new EmptyBorder(24, 28, 24, 28));

        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setOpaque(true);
        card.setBackground(Colors.CARD);
        card.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(Colors.BORDER, 1, true),
            new EmptyBorder(24, 28, 24, 28)
        ));
        card.setPreferredSize(new Dimension(540, 200));

        JLabel title = new JLabel("Version Content Not Available");
        title.setFont(Fonts.TITLE.deriveFont(16f));
        title.setForeground(Colors.ERROR);
        card.add(title);
        card.add(Box.createVerticalStrut(10));

        JLabel msg = new JLabel(UserErrors.failed("View version", "Couldn't open this version. Choose another version.", ex));
        msg.setFont(Fonts.BODY.deriveFont(13f));
        msg.setForeground(Colors.SUBTEXT);
        card.add(msg);

        wrapper.add(card);
        return wrapper;
    }

    private static JLabel createPillBadge(String text, Color bg, Color fg) {
        JLabel badge = new JLabel(text);
        badge.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));
        badge.setForeground(fg);
        badge.setOpaque(true);
        badge.setBackground(bg);
        badge.setBorder(new EmptyBorder(3, 8, 3, 8));
        return badge;
    }
}
