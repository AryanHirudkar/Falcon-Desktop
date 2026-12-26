package com.falcon.ui.workspace;

import com.falcon.ui.UserErrors;

import com.falcon.components.buttons.FalconButton;
import com.falcon.models.Download;
import com.falcon.services.DownloadService;
import com.falcon.services.ShareService;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;
import com.falcon.ui.theme.Theme;
import com.falcon.utils.FalconIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;

public class DownloadsPanel extends JPanel {
    private final DownloadService downloadService;
    private final ShareService shareService;
    private final int userId;
    private JPanel listArea;

    public DownloadsPanel(DownloadService downloadService, ShareService shareService, int userId) {
        this.downloadService = downloadService;
        this.shareService = shareService;
        this.userId = userId;
        setLayout(new BorderLayout());
        setOpaque(true);
        setBackground(Colors.BACKGROUND);
        setBorder(new EmptyBorder(0, 0, 0, 0));
        initUI();
    }

    private void initUI() {
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.setBorder(new EmptyBorder(32, 40, 24, 40));

        JPanel titlePanel = new JPanel();
        titlePanel.setLayout(new BoxLayout(titlePanel, BoxLayout.Y_AXIS));
        titlePanel.setOpaque(false);

        JLabel title = new JLabel("Downloads");
        title.setFont(Fonts.TITLE.deriveFont(26f));
        title.setForeground(Colors.TEXT);

        JLabel subtitle = new JLabel("Your successfully downloaded files from Falcon Sharing.");
        subtitle.setFont(Fonts.BODY);
        subtitle.setForeground(Colors.SUBTEXT);

        titlePanel.add(title);
        titlePanel.add(Box.createVerticalStrut(4));
        titlePanel.add(subtitle);
        header.add(titlePanel, BorderLayout.WEST);

        add(header, BorderLayout.NORTH);

        listArea = new JPanel();
        listArea.setLayout(new BoxLayout(listArea, BoxLayout.Y_AXIS));
        listArea.setOpaque(false);

        JScrollPane scroll = new JScrollPane(listArea);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, BorderLayout.CENTER);

        refresh();
    }

    public void refresh() {
        listArea.removeAll();
        listArea.revalidate();
        listArea.repaint();
        new SwingWorker<List<Download>, Void>() {
            @Override
            protected List<Download> doInBackground() throws Exception {
                return downloadService.getDownloads(userId);
            }
            @Override
            protected void done() {
                try {
                    List<Download> items = get();
                    if (items.isEmpty()) {
                        showEmptyState("Nothing to show", "Files you download will appear here.");
                    } else {
                        JPanel sectionHeader = new JPanel(new FlowLayout(FlowLayout.LEFT, 40, 16));
                        sectionHeader.setOpaque(false);
                        sectionHeader.setMaximumSize(new Dimension(Integer.MAX_VALUE, 50));
                        JLabel headerLbl = new JLabel("DOWNLOADS (" + items.size() + ")");
                        headerLbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));
                        headerLbl.setForeground(Colors.SUBTEXT);
                        sectionHeader.add(headerLbl);
                        listArea.add(sectionHeader);

                        for (Download item : items) {
                            listArea.add(createDownloadRow(item));
                        }
                    }
                    listArea.revalidate();
                    listArea.repaint();
                } catch (Exception e) {
                    String msg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
                    if ("FREE_PLAN_LIMIT".equals(msg)) {
                        showEmptyState("Only for Premium users", "Upgrade to Premium to view and access your download history.");
                    } else {
                        showEmptyState("Error loading downloads", "An error occurred while loading your download history.");
                        UserErrors.failed("Load downloads", "", e);
                    }
                    listArea.revalidate();
                    listArea.repaint();
                }
            }
        }.execute();
    }

    private void showEmptyState(String headText, String subText) {
        JPanel emptyWrapper = new JPanel(new GridBagLayout());
        emptyWrapper.setOpaque(false);
        emptyWrapper.setMaximumSize(new Dimension(Integer.MAX_VALUE, Integer.MAX_VALUE));
        JPanel emptyState = new JPanel();
        emptyState.setLayout(new BoxLayout(emptyState, BoxLayout.Y_AXIS));
        emptyState.setOpaque(false);
        JLabel icon = new JLabel(FalconIcons.download(Colors.SUBTEXT, 40));
        icon.setAlignmentX(Component.CENTER_ALIGNMENT);
        
        JLabel head = new JLabel(headText);
        head.setFont(Fonts.BODY.deriveFont(Font.BOLD, 15f));
        head.setForeground(Colors.TEXT);
        head.setAlignmentX(Component.CENTER_ALIGNMENT);
        JLabel sub = new JLabel(subText);
        sub.setFont(Fonts.BODY);
        sub.setForeground(Colors.SUBTEXT);
        sub.setAlignmentX(Component.CENTER_ALIGNMENT);
        emptyState.add(icon);
        emptyState.add(Box.createVerticalStrut(16));
        emptyState.add(head);
        emptyState.add(Box.createVerticalStrut(8));
        emptyState.add(sub);
        emptyWrapper.add(emptyState);
        listArea.add(emptyWrapper);
    }

    private JPanel createDownloadRow(Download download) {
        JPanel row = new JPanel(new BorderLayout(16, 0));
        row.setOpaque(false);
        row.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createMatteBorder(0, 0, 1, 0, Colors.BORDER_SUBTLE),
            BorderFactory.createEmptyBorder(12, 40, 12, 40)
        ));
        
        row.addMouseListener(new MouseAdapter() {
            public void mouseEntered(MouseEvent e) { row.setOpaque(true); row.setBackground(Colors.CARD_HOVER); row.repaint(); }
            public void mouseExited(MouseEvent e) { row.setOpaque(false); row.setBackground(null); row.repaint(); }
        });

        JLabel icon = new JLabel(FalconIcons.file(Colors.SUBTEXT, 22), SwingConstants.CENTER);
        icon.setPreferredSize(new Dimension(32, 32));
        JPanel iconWrapper = new JPanel(new BorderLayout());
        iconWrapper.setOpaque(false);
        iconWrapper.setBorder(new EmptyBorder(4, 0, 0, 0));
        iconWrapper.add(icon, BorderLayout.NORTH);
        row.add(iconWrapper, BorderLayout.WEST);

        JPanel centerCol = new JPanel();
        centerCol.setLayout(new BoxLayout(centerCol, BoxLayout.Y_AXIS));
        centerCol.setOpaque(false);
        centerCol.setBorder(new EmptyBorder(6, 0, 0, 0));

        JLabel filename = new JLabel(download.getFilename());
        filename.setFont(Fonts.BODY.deriveFont(Font.BOLD, 14f));
        filename.setForeground(Colors.TEXT);
        filename.setAlignmentX(Component.LEFT_ALIGNMENT);
        centerCol.add(filename);
        centerCol.add(Box.createVerticalStrut(2));

        String contextStr = (download.getSourcePath() != null ? download.getSourcePath() : "Root") + " \u00B7 v" + download.getVersion();
        JLabel contextLbl = new JLabel(contextStr);
        contextLbl.setFont(Fonts.CAPTION.deriveFont(12f));
        contextLbl.setForeground(Colors.SUBTEXT);
        contextLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        centerCol.add(contextLbl);

        JLabel senderLabel = new JLabel("Shared by " + download.getOwnerUsername());
        senderLabel.setFont(Fonts.CAPTION.deriveFont(11f));
        senderLabel.setForeground(Colors.SUBTEXT);
        senderLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        centerCol.add(Box.createVerticalStrut(2));
        centerCol.add(senderLabel);

        row.add(centerCol, BorderLayout.CENTER);
        
        int targetHeight = 94;
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, targetHeight));
        row.setPreferredSize(new Dimension(0, targetHeight));

        JPanel rightCol = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        rightCol.setOpaque(false);

        JLabel timeLabel = new JLabel(formatTimeAgo(download.getDownloadedAt()), SwingConstants.RIGHT);
        timeLabel.setFont(Fonts.CAPTION);
        timeLabel.setForeground(Colors.SUBTEXT);
        timeLabel.setPreferredSize(new Dimension(70, 28));
        timeLabel.setBorder(new EmptyBorder(0, 0, 0, 16));
        rightCol.add(timeLabel);

        JPanel actionP = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actionP.setOpaque(false);
        actionP.setPreferredSize(new Dimension(185, 28));

        FalconButton openBtn = new FalconButton("Open File", false);
        openBtn.setPreferredSize(new Dimension(95, 28));
        openBtn.setFont(Fonts.LABEL.deriveFont(12f));
        openBtn.addActionListener(e -> {
            try {
                File f = new File(download.getLocalPath());
                if (f.exists() && Desktop.isDesktopSupported()) Desktop.getDesktop().open(f);
                else JOptionPane.showMessageDialog(DownloadsPanel.this, "File not found or cannot be opened.", "Error", JOptionPane.ERROR_MESSAGE);
            } catch(Exception ex) {
                JOptionPane.showMessageDialog(DownloadsPanel.this, "Error opening file.", "Error", JOptionPane.ERROR_MESSAGE);
            }
        });
        actionP.add(openBtn);

        rightCol.add(actionP);

        JPanel rightWrapper = new JPanel(new BorderLayout());
        rightWrapper.setOpaque(false);
        rightWrapper.setBorder(new EmptyBorder(4, 0, 0, 0));
        rightWrapper.add(rightCol, BorderLayout.NORTH);
        row.add(rightWrapper, BorderLayout.EAST);

        return row;
    }

    private String formatTimeAgo(String dtStr) {
        try {
            LocalDateTime dt = LocalDateTime.parse(dtStr, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            long mins = ChronoUnit.MINUTES.between(dt, LocalDateTime.now());
            if (mins < 60) return mins + "m ago";
            long hrs = ChronoUnit.HOURS.between(dt, LocalDateTime.now());
            if (hrs < 24) return hrs + "h ago";
            return ChronoUnit.DAYS.between(dt, LocalDateTime.now()) + "d ago";
        } catch(Exception e) { return ""; }
    }
}
