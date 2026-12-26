package com.falcon.ui.workspace;

import com.falcon.ui.UserErrors;

import com.falcon.components.buttons.FalconButton;
import com.falcon.models.Backup;
import com.falcon.services.BackupService;
import com.falcon.services.VersionDiffService;
import com.falcon.services.VersionDiffService.DiffLine;
import com.falcon.services.VersionDiffService.DiffResult;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;
import com.falcon.ui.theme.Theme;
import com.falcon.utils.FalconIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.MatteBorder;
import java.awt.*;
import java.awt.event.KeyEvent;
import java.util.List;

public class VersionCompareDialog extends JDialog {

    private final Backup backupA;
    private final Backup backupB;
    private final BackupService backupService;
    private final VersionDiffService diffService = new VersionDiffService();

    private JPanel bodyPanel;

    public VersionCompareDialog(Window owner, Backup backupA, Backup backupB, BackupService backupService) {
        super(owner, "Compare Versions", ModalityType.APPLICATION_MODAL);
        this.backupA = backupA;
        this.backupB = backupB;
        this.backupService = backupService;

        setSize(780, 540);
        setMinimumSize(new Dimension(620, 380));
        setLocationRelativeTo(owner);
        getContentPane().setBackground(Colors.BACKGROUND);
        setLayout(new BorderLayout());

        getRootPane().registerKeyboardAction(
            e -> dispose(),
            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0),
            JComponent.WHEN_IN_FOCUSED_WINDOW
        );

        initUI();
    }

    private void initUI() {
        // 1. Compact Header
        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setOpaque(true);
        header.setBackground(Colors.CARD);
        header.setBorder(BorderFactory.createCompoundBorder(
            new MatteBorder(0, 0, 1, 0, Colors.BORDER),
            new EmptyBorder(12, 20, 12, 20)
        ));

        JPanel headerLeft = new JPanel();
        headerLeft.setLayout(new BoxLayout(headerLeft, BoxLayout.Y_AXIS));
        headerLeft.setOpaque(false);

        // Title row: File icon + "Compare Versions" + " · " + filename
        JPanel titleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        titleRow.setOpaque(false);
        titleRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        titleRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));

        JLabel iconLbl = new JLabel(FalconIcons.file(Colors.PRIMARY, 16));
        iconLbl.setBorder(new EmptyBorder(0, 0, 0, 8));
        titleRow.add(iconLbl);

        JLabel title = new JLabel("Compare Versions");
        title.setFont(Fonts.TITLE.deriveFont(16f));
        title.setForeground(Colors.TEXT);
        titleRow.add(title);

        JLabel sep = new JLabel("   \u00B7   ");
        sep.setFont(Fonts.BODY.deriveFont(13f));
        sep.setForeground(Colors.MUTED);
        titleRow.add(sep);

        String fileName = backupA != null && backupA.getFileName() != null ? backupA.getFileName() : "File";
        JLabel fileLbl = new JLabel(fileName);
        fileLbl.setFont(Fonts.BODY.deriveFont(Font.BOLD, 14f));
        fileLbl.setForeground(Colors.TEXT);
        titleRow.add(fileLbl);

        // Version flow line: Version X  →  Version Y (Label)
        JPanel metaRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        metaRow.setOpaque(false);
        metaRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        metaRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
        metaRow.setBorder(new EmptyBorder(2, 24, 0, 0));

        JLabel versionFlowLbl = new JLabel(formatVersionComparisonPath(backupA, backupB));
        versionFlowLbl.setFont(Fonts.BODY.deriveFont(12f));
        versionFlowLbl.setForeground(Colors.SUBTEXT);
        metaRow.add(versionFlowLbl);

        headerLeft.add(titleRow);
        headerLeft.add(metaRow);
        header.add(headerLeft, BorderLayout.CENTER);

        add(header, BorderLayout.NORTH);

        // 2. Body Panel (Shows loading indicator first, then diff)
        bodyPanel = new JPanel(new BorderLayout());
        bodyPanel.setOpaque(false);

        JLabel loadingLbl = new JLabel("Analyzing version differences...", SwingConstants.CENTER);
        loadingLbl.setFont(Fonts.BODY);
        loadingLbl.setForeground(Colors.SUBTEXT);
        bodyPanel.add(loadingLbl, BorderLayout.CENTER);

        add(bodyPanel, BorderLayout.CENTER);

        // 3. Footer with Close button
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 20, 10));
        footer.setOpaque(true);
        footer.setBackground(Colors.CARD);
        footer.setBorder(new MatteBorder(1, 0, 0, 0, Colors.BORDER));

        FalconButton closeBtn = new FalconButton("Close", false);
        closeBtn.setPreferredSize(new Dimension(84, 30));
        closeBtn.setFont(Fonts.LABEL.deriveFont(12f));
        closeBtn.addActionListener(e -> dispose());
        footer.add(closeBtn);

        add(footer, BorderLayout.SOUTH);

        // Run diff in background worker
        loadDiff();
    }

    private static String formatVersionComparisonPath(Backup a, Backup b) {
        return formatVersionBrief(a) + "   \u2192   " + formatVersionBrief(b);
    }

    private static String formatVersionBrief(Backup b) {
        if (b == null) return "Unknown Version";
        StringBuilder sb = new StringBuilder("Version ").append(b.getVersion());
        boolean hasLabel = b.getLabel() != null && !b.getLabel().isBlank();
        if (hasLabel || b.isPinned()) {
            sb.append(" (");
            if (hasLabel) {
                sb.append(b.getLabel().trim());
                if (b.isPinned()) sb.append(", Pinned");
            } else if (b.isPinned()) {
                sb.append("Pinned");
            }
            sb.append(")");
        }
        return sb.toString();
    }

    private void loadDiff() {
        new SwingWorker<DiffResult, Void>() {
            @Override
            protected DiffResult doInBackground() throws Exception {
                return diffService.compare(backupA, backupB, backupService);
            }

            @Override
            protected void done() {
                bodyPanel.removeAll();
                try {
                    DiffResult result = get();
                    if (result.isBinary()) {
                        bodyPanel.add(createBinaryView(result), BorderLayout.CENTER);
                    } else {
                        bodyPanel.add(createTextView(result), BorderLayout.CENTER);
                    }
                } catch (Exception ex) {
                    bodyPanel.add(createErrorView(ex), BorderLayout.CENTER);
                }
                bodyPanel.revalidate();
                bodyPanel.repaint();
            }
        }.execute();
    }

    /**
     * One simple status line: e.g. "Modified · Size increased by 90 B"
     */
    private JPanel createStatusLine(String status, Color statusColor, String details) {
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        bar.setOpaque(true);
        bar.setBackground(Colors.CARD);
        bar.setBorder(BorderFactory.createCompoundBorder(
            new MatteBorder(0, 0, 1, 0, Colors.BORDER_SUBTLE),
            new EmptyBorder(8, 20, 8, 20)
        ));

        JLabel statusLbl = new JLabel(status);
        statusLbl.setFont(Fonts.BODY.deriveFont(Font.BOLD, 12f));
        statusLbl.setForeground(statusColor);
        bar.add(statusLbl);

        if (details != null && !details.isBlank()) {
            JLabel sepLbl = new JLabel("   \u00B7   ");
            sepLbl.setFont(Fonts.BODY.deriveFont(12f));
            sepLbl.setForeground(Colors.MUTED);
            bar.add(sepLbl);

            JLabel detailsLbl = new JLabel(details);
            detailsLbl.setFont(Fonts.BODY.deriveFont(12f));
            detailsLbl.setForeground(Colors.SUBTEXT);
            bar.add(detailsLbl);
        }

        return bar;
    }

    private static String formatSizeChange(long sizeA, long sizeB) {
        long diff = sizeB - sizeA;
        if (diff > 0) {
            return "Size increased by " + MyFilesPanel.formatFileSize(diff);
        } else if (diff < 0) {
            return "Size decreased by " + MyFilesPanel.formatFileSize(Math.abs(diff));
        } else {
            return "Size unchanged (" + MyFilesPanel.formatFileSize(sizeA) + ")";
        }
    }

    private JComponent createBinaryView(DiffResult result) {
        JPanel root = new JPanel(new BorderLayout());
        root.setOpaque(false);

        // Simple status line: "Modified · Size increased by 90 B" or "Identical · Size unchanged (47 B)"
        String status = result.isIdentical() ? "Identical" : "Modified";
        Color statusColor = result.isIdentical() ? Colors.SUCCESS : Colors.WARNING;
        String sizeSummary = formatSizeChange(result.getSizeA(), result.getSizeB());
        root.add(createStatusLine(status, statusColor, sizeSummary), BorderLayout.NORTH);

        // Main content area anchored at the top
        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.setBorder(new EmptyBorder(16, 20, 16, 20));

        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setOpaque(false);

        // Short notice for binary files
        JLabel noticeLbl = new JLabel("Binary file comparison checks stored content, not document text.");
        noticeLbl.setFont(Fonts.BODY.deriveFont(12f));
        noticeLbl.setForeground(Colors.SUBTEXT);
        noticeLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        noticeLbl.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
        content.add(noticeLbl);
        content.add(Box.createVerticalStrut(12));

        // Compact details card: essential details only (content status, source size, target size, size difference)
        JPanel detailsCard = new JPanel();
        detailsCard.setLayout(new BoxLayout(detailsCard, BoxLayout.Y_AXIS));
        detailsCard.setOpaque(true);
        detailsCard.setBackground(Colors.CARD);
        detailsCard.setAlignmentX(Component.LEFT_ALIGNMENT);
        detailsCard.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(Colors.BORDER, 1, false),
            new EmptyBorder(12, 16, 12, 16)
        ));

        String diffResultText = result.isIdentical()
            ? "Identical (Stored bytes match)"
            : "Content differs between versions";
        Color diffResultColor = result.isIdentical() ? Colors.SUCCESS : Colors.WARNING;

        detailsCard.add(createDetailRow("Content", diffResultText, diffResultColor, false));
        detailsCard.add(Box.createVerticalStrut(6));

        String labelA = backupA != null ? "Version " + backupA.getVersion() + " size" : "Source size";
        detailsCard.add(createDetailRow(labelA,
            String.format("%s (%d bytes)", MyFilesPanel.formatFileSize(result.getSizeA()), result.getSizeA()),
            Colors.TEXT, false));
        detailsCard.add(Box.createVerticalStrut(6));

        String labelB = backupB != null ? "Version " + backupB.getVersion() + " size" : "Target size";
        detailsCard.add(createDetailRow(labelB,
            String.format("%s (%d bytes)", MyFilesPanel.formatFileSize(result.getSizeB()), result.getSizeB()),
            Colors.TEXT, false));
        detailsCard.add(Box.createVerticalStrut(6));

        long diffBytes = result.getSizeB() - result.getSizeA();
        String diffText = diffBytes == 0
            ? "0 B (Same size)"
            : String.format("%s%s (%s%d bytes)",
                diffBytes > 0 ? "+" : "-",
                MyFilesPanel.formatFileSize(Math.abs(diffBytes)),
                diffBytes > 0 ? "+" : "",
                diffBytes);
        detailsCard.add(createDetailRow("Size difference", diffText, Colors.TEXT, false));

        // SHA-256 hidden by default in collapsible panel
        JPanel checksumsPanel = new JPanel();
        checksumsPanel.setLayout(new BoxLayout(checksumsPanel, BoxLayout.Y_AXIS));
        checksumsPanel.setOpaque(false);
        checksumsPanel.setVisible(false);
        checksumsPanel.setAlignmentX(Component.LEFT_ALIGNMENT);
        checksumsPanel.setBorder(BorderFactory.createCompoundBorder(
            new MatteBorder(1, 0, 0, 0, Colors.BORDER_SUBTLE),
            new EmptyBorder(10, 0, 2, 0)
        ));

        checksumsPanel.add(createDetailRow("Source SHA-256", result.getHashA(), Colors.SUBTEXT, true));
        checksumsPanel.add(Box.createVerticalStrut(6));
        checksumsPanel.add(createDetailRow("Target SHA-256", result.getHashB(), Colors.SUBTEXT, true));

        detailsCard.add(checksumsPanel);

        // Toggle button to reveal SHA-256 hashes if needed for diagnostics
        JPanel toggleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        toggleRow.setOpaque(false);
        toggleRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        toggleRow.setBorder(new EmptyBorder(10, 0, 0, 0));

        FalconButton toggleBtn = new FalconButton("Show Checksums", false);
        toggleBtn.setGhost(true);
        toggleBtn.setHorizontalAlignment(SwingConstants.LEFT);
        toggleBtn.setBorder(new EmptyBorder(0, 0, 0, 0));
        toggleBtn.setFont(Fonts.LABEL.deriveFont(11f));
        toggleBtn.setPreferredSize(new Dimension(110, 22));
        toggleBtn.addActionListener(e -> {
            boolean nextState = !checksumsPanel.isVisible();
            checksumsPanel.setVisible(nextState);
            toggleBtn.setText(nextState ? "Hide Checksums" : "Show Checksums");
            root.revalidate();
            root.repaint();
        });
        toggleRow.add(toggleBtn);
        detailsCard.add(toggleRow);

        content.add(detailsCard);
        wrapper.add(content, BorderLayout.NORTH);

        root.add(wrapper, BorderLayout.CENTER);
        return root;
    }

    private static JPanel createDetailRow(String label, String value, Color valueColor, boolean mono) {
        JPanel row = new JPanel(new BorderLayout(12, 0));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));

        JLabel lbl = new JLabel(label + ":");
        lbl.setFont(Fonts.LABEL.deriveFont(12f));
        lbl.setForeground(Colors.SUBTEXT);
        lbl.setPreferredSize(new Dimension(140, 20));

        JLabel val = new JLabel(value != null ? value : "\u2014");
        val.setFont(mono ? Fonts.MONO.deriveFont(11f) : Fonts.BODY.deriveFont(12f));
        val.setForeground(valueColor);

        row.add(lbl, BorderLayout.WEST);
        row.add(val, BorderLayout.CENTER);
        return row;
    }

    private JComponent createTextView(DiffResult result) {
        JPanel container = new JPanel(new BorderLayout());
        container.setOpaque(false);

        // Simple status line: e.g. "Modified · Size increased by 29 B · +2 additions, -1 deletions"
        String status = result.isIdentical() ? "Identical" : "Modified";
        Color statusColor = result.isIdentical() ? Colors.SUCCESS : Colors.WARNING;
        StringBuilder details = new StringBuilder();
        if (result.isIdentical()) {
            details.append("No line differences (").append(MyFilesPanel.formatFileSize(result.getSizeA())).append(")");
        } else {
            details.append(formatSizeChange(result.getSizeA(), result.getSizeB()));
            details.append("   \u00B7   +").append(result.getAdditions()).append(" additions, -").append(result.getDeletions()).append(" deletions");
            if (result.getUnchanged() > 0) {
                details.append(", ").append(result.getUnchanged()).append(" unchanged");
            }
        }
        container.add(createStatusLine(status, statusColor, details.toString()), BorderLayout.NORTH);

        // Code Diff Lines Panel
        JPanel linesPanel = new JPanel();
        linesPanel.setLayout(new BoxLayout(linesPanel, BoxLayout.Y_AXIS));
        linesPanel.setOpaque(true);
        linesPanel.setBackground(Colors.INPUT_BG);

        Font codeFont = Fonts.MONO.deriveFont(12f);
        Color addedBg = Theme.isDark ? new Color(18, 48, 34) : new Color(220, 252, 231);
        Color addedFg = Theme.isDark ? new Color(134, 239, 172) : new Color(22, 101, 52);
        Color deletedBg = Theme.isDark ? new Color(56, 22, 26) : new Color(254, 226, 226);
        Color deletedFg = Theme.isDark ? new Color(252, 165, 165) : new Color(153, 27, 27);
        Color normalFg = Colors.TEXT;
        Color numFg = Colors.MUTED;

        List<DiffLine> lines = result.getLines();
        for (DiffLine line : lines) {
            JPanel lineRow = new JPanel(new BorderLayout());
            lineRow.setOpaque(true);
            lineRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));
            lineRow.setPreferredSize(new Dimension(0, 22));

            String numA = line.getOldLineNumber() != null ? String.valueOf(line.getOldLineNumber()) : "";
            String numB = line.getNewLineNumber() != null ? String.valueOf(line.getNewLineNumber()) : "";
            String sign = (line.getType() == VersionDiffService.DiffLineType.ADDED) ? "+"
                        : (line.getType() == VersionDiffService.DiffLineType.DELETED ? "-" : " ");

            JLabel gutterLbl = new JLabel(String.format("%4s %4s  %s", numA, numB, sign));
            gutterLbl.setFont(codeFont);
            gutterLbl.setForeground(numFg);
            gutterLbl.setOpaque(true);
            gutterLbl.setBackground(Colors.CARD);
            gutterLbl.setBorder(BorderFactory.createCompoundBorder(
                new MatteBorder(0, 0, 0, 1, Colors.BORDER_SUBTLE),
                new EmptyBorder(0, 6, 0, 6)
            ));

            JLabel textLbl = new JLabel(" " + line.getText());
            textLbl.setFont(codeFont);
            textLbl.setBorder(new EmptyBorder(0, 6, 0, 8));

            if (line.getType() == VersionDiffService.DiffLineType.ADDED) {
                lineRow.setBackground(addedBg);
                gutterLbl.setForeground(addedFg);
                textLbl.setForeground(addedFg);
            } else if (line.getType() == VersionDiffService.DiffLineType.DELETED) {
                lineRow.setBackground(deletedBg);
                gutterLbl.setForeground(deletedFg);
                textLbl.setForeground(deletedFg);
            } else {
                lineRow.setBackground(Colors.INPUT_BG);
                textLbl.setForeground(normalFg);
            }

            lineRow.add(gutterLbl, BorderLayout.WEST);
            lineRow.add(textLbl, BorderLayout.CENTER);
            linesPanel.add(lineRow);
        }

        JScrollPane scrollPane = new JScrollPane(linesPanel);
        scrollPane.setBorder(new LineBorder(Colors.BORDER, 1, false));
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        scrollPane.getHorizontalScrollBar().setUnitIncrement(16);

        JPanel diffWrapper = new JPanel(new BorderLayout());
        diffWrapper.setOpaque(false);
        diffWrapper.setBorder(new EmptyBorder(12, 20, 12, 20));
        diffWrapper.add(scrollPane, BorderLayout.CENTER);

        container.add(diffWrapper, BorderLayout.CENTER);
        return container;
    }

    private JComponent createErrorView(Exception ex) {
        JPanel root = new JPanel(new BorderLayout());
        root.setOpaque(false);

        root.add(createStatusLine("Unable to compare", Colors.ERROR, "Could not load version archive"), BorderLayout.NORTH);

        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.setBorder(new EmptyBorder(16, 20, 16, 20));

        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setOpaque(true);
        card.setBackground(Colors.CARD);
        card.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(Colors.BORDER, 1, false),
            new EmptyBorder(14, 16, 14, 16)
        ));

        JLabel errTitle = new JLabel("Comparison Unavailable");
        errTitle.setFont(Fonts.BODY.deriveFont(Font.BOLD, 13f));
        errTitle.setForeground(Colors.ERROR);
        errTitle.setAlignmentX(Component.LEFT_ALIGNMENT);

        String msg = UserErrors.failed("Compare versions", "A version is unavailable. Choose another version.", ex);
        JLabel errDesc = new JLabel(msg);
        errDesc.setFont(Fonts.BODY.deriveFont(12f));
        errDesc.setForeground(Colors.SUBTEXT);
        errDesc.setAlignmentX(Component.LEFT_ALIGNMENT);

        card.add(errTitle);
        card.add(Box.createVerticalStrut(4));
        card.add(errDesc);

        wrapper.add(card, BorderLayout.NORTH);
        root.add(wrapper, BorderLayout.CENTER);
        return root;
    }
}
