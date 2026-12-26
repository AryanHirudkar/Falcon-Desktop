package com.falcon.ui.workspace;

import com.falcon.app.FailureLog;

import com.falcon.ui.UserErrors;

import com.falcon.components.buttons.FalconButton;
import com.falcon.models.Folder;
import com.falcon.models.User;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Dimensions;
import com.falcon.ui.theme.Fonts;
import com.falcon.ui.theme.Theme;
import com.falcon.utils.FalconIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;

public class WorkspacePanel extends JPanel implements AutoCloseable {

    private static final DateTimeFormatter BACKUP_TIMESTAMP =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter LAST_BACKUP_TIME =
        DateTimeFormatter.ofPattern("h:mm a");
    private static final DateTimeFormatter LAST_BACKUP_FULL =
        DateTimeFormatter.ofPattern("MMM d, yyyy, h:mm a");

    private final User user;
    private final FolderService folderService;
    private final FolderMonitorService folderMonitorService;
    private final BackupService backupService;
    private final com.falcon.services.SnapshotService snapshotService;
    private final com.falcon.services.NotificationService notificationService;
    private final Runnable notificationListener = this::refreshNotifications;
    private volatile boolean closed;
    private final com.falcon.components.buttons.NotificationBell notificationBell;
    private JPanel foldersContent;
    private JPopupMenu profilePopup;

    private JLabel statusFoldersValue;
    private JLabel statusBackupValue;

    public WorkspacePanel(User user, FolderMonitorService folderMonitorService, BackupService backupService) {
        this(user, folderMonitorService, backupService, new com.falcon.services.SnapshotService());
    }

    public WorkspacePanel(User user, FolderMonitorService folderMonitorService, BackupService backupService,
                          com.falcon.services.SnapshotService snapshotService) {
        this.user = user;
        this.folderService = new FolderService();
        this.folderMonitorService = folderMonitorService;
        this.backupService = backupService;
        this.snapshotService = snapshotService;
        setBackground(Colors.BACKGROUND);
        setLayout(new BorderLayout());
        setBorder(new EmptyBorder(
                Dimensions.PAGE_PADDING_VERTICAL,
                Dimensions.PAGE_PADDING_HORIZONTAL,
                Dimensions.PAGE_PADDING_VERTICAL,
                Dimensions.PAGE_PADDING_HORIZONTAL
        ));

        // ── Main vertical container ──
        JPanel mainColumn = new JPanel();
        mainColumn.setLayout(new BoxLayout(mainColumn, BoxLayout.Y_AXIS));
        mainColumn.setOpaque(false);

        // ── Header: Title + Subtitle + Notification Bell + Avatar ──
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.setAlignmentX(Component.LEFT_ALIGNMENT);
        header.setMaximumSize(new Dimension(Integer.MAX_VALUE, 56));

        JPanel titleGroup = new JPanel();
        titleGroup.setLayout(new BoxLayout(titleGroup, BoxLayout.Y_AXIS));
        titleGroup.setOpaque(false);

        JLabel title = new JLabel("Overview");
        title.setFont(Fonts.TITLE);
        title.setForeground(Colors.TEXT);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel subtitle = new JLabel("Monitor your repositories and track real-time backup status.");
        subtitle.setFont(Fonts.BODY);
        subtitle.setForeground(Colors.SUBTEXT);
        subtitle.setAlignmentX(Component.LEFT_ALIGNMENT);

        titleGroup.add(title);
        titleGroup.add(Box.createVerticalStrut(4));
        titleGroup.add(subtitle);
        header.add(titleGroup, BorderLayout.WEST);

        JLabel avatar = createProfileAvatar();
        avatar.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                Window window = SwingUtilities.getWindowAncestor(WorkspacePanel.this);
                if (window instanceof MainFrame) {
                    ((MainFrame) window).showProfileMenu(avatar, true, false);
                }
            }
        });
        JPanel avatarWrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 4));
        avatarWrap.setOpaque(false);

        this.notificationService = new com.falcon.services.NotificationService();
        this.notificationBell = new com.falcon.components.buttons.NotificationBell();
        this.notificationBell.setToolTipText("Notifications");
        this.notificationBell.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                showNotificationsMenu(notificationBell, notificationService);
            }
        });
        com.falcon.services.NotificationService.addChangeListener(notificationListener);
        refreshNotifications();

        avatarWrap.add(notificationBell);
        avatarWrap.add(avatar);
        header.add(avatarWrap, BorderLayout.EAST);

        mainColumn.add(header);
        mainColumn.add(Box.createVerticalStrut(22));

        // ── Status Bar ──
        mainColumn.add(createStatusBar());
        mainColumn.add(Box.createVerticalStrut(24));

        // ── Repositories Section Header ──
        JPanel repoHeader = new JPanel(new BorderLayout());
        repoHeader.setOpaque(false);
        repoHeader.setAlignmentX(Component.LEFT_ALIGNMENT);
        repoHeader.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));

        JLabel repoTitle = new JLabel("Monitored Repositories");
        repoTitle.setFont(Fonts.SUBHEADING);
        repoTitle.setForeground(Colors.TEXT);
        repoHeader.add(repoTitle, BorderLayout.WEST);

        FalconButton addBtn = new FalconButton("Add Repository", true);
        addBtn.setFont(Fonts.LABEL.deriveFont(12.5f));
        addBtn.setIcon(FalconIcons.plus(Color.WHITE, 13));
        addBtn.setIconTextGap(6);
        addBtn.setPreferredSize(new Dimension(148, 32));
        addBtn.setMaximumSize(new Dimension(148, 32));
        addBtn.addActionListener(e -> handleAddFolder());

        JPanel btnWrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        btnWrap.setOpaque(false);
        btnWrap.add(addBtn);
        repoHeader.add(btnWrap, BorderLayout.EAST);

        mainColumn.add(repoHeader);
        mainColumn.add(Box.createVerticalStrut(12));

        // ── Thin separator ──
        JPanel sep = new JPanel();
        sep.setBackground(Colors.BORDER);
        sep.setAlignmentX(Component.LEFT_ALIGNMENT);
        sep.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
        sep.setPreferredSize(new Dimension(0, 1));
        mainColumn.add(sep);
        mainColumn.add(Box.createVerticalStrut(14));

        add(mainColumn, BorderLayout.NORTH);

        // ── Folders Content (scrollable) ──
        foldersContent = new JPanel();
        foldersContent.setLayout(new BoxLayout(foldersContent, BoxLayout.Y_AXIS));
        foldersContent.setOpaque(false);

        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.add(foldersContent, BorderLayout.NORTH);

        JScrollPane scrollPane = new JScrollPane(wrapper);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        scrollPane.setOpaque(false);
        scrollPane.getViewport().setOpaque(false);
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);
        scrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);

        add(scrollPane, BorderLayout.CENTER);

        loadFolders();
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Status bar: a single compact row with key workspace metrics
    // ────────────────────────────────────────────────────────────────────────
    private JPanel createStatusBar() {
        JPanel bar = new JPanel() {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(Colors.CARD);
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, Dimensions.CARD_RADIUS, Dimensions.CARD_RADIUS);
                g2.setColor(Colors.BORDER);
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, Dimensions.CARD_RADIUS, Dimensions.CARD_RADIUS);
                g2.dispose();
                super.paintComponent(g);
            }
        };
        bar.setOpaque(false);
        bar.setLayout(new BoxLayout(bar, BoxLayout.X_AXIS));
        bar.setBorder(new EmptyBorder(12, 18, 12, 18));
        bar.setAlignmentX(Component.LEFT_ALIGNMENT);
        bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 50));

        statusFoldersValue = new JLabel("0 Folders");
        bar.add(createMetric(FalconIcons.shield(Colors.PRIMARY, 16), "Protection:", statusFoldersValue));

        bar.add(createVerticalDivider());

        statusBackupValue = new JLabel("No backups yet");
        bar.add(createMetric(FalconIcons.clock(Colors.SUBTEXT, 16), "Last Backup:", statusBackupValue));

        return bar;
    }

    private JPanel createMetric(Icon icon, String label, JLabel valueLabel) {
        JPanel metric = new JPanel(new FlowLayout(FlowLayout.LEFT, 7, 0));
        metric.setOpaque(false);

        JLabel iconLbl = new JLabel(icon);
        metric.add(iconLbl);

        JLabel lbl = new JLabel(label);
        lbl.setFont(Fonts.SMALL);
        lbl.setForeground(Colors.SUBTEXT);
        metric.add(lbl);

        valueLabel.setFont(Fonts.SMALL.deriveFont(Font.BOLD, 13f));
        valueLabel.setForeground(Colors.TEXT);
        metric.add(valueLabel);

        return metric;
    }

    private JPanel createVerticalDivider() {
        JPanel divPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 16, 0));
        divPanel.setOpaque(false);
        JPanel line = new JPanel();
        line.setBackground(Colors.BORDER);
        line.setPreferredSize(new Dimension(1, 20));
        divPanel.add(line);
        return divPanel;
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Profile avatar
    // ────────────────────────────────────────────────────────────────────────
    private JLabel createProfileAvatar() {
        String initial = user.getUsername().substring(0, 1).toUpperCase();
        JLabel avatar = new JLabel(initial, SwingConstants.CENTER) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(Colors.PRIMARY);
                g2.fillOval(0, 0, getWidth() - 1, getHeight() - 1);
                super.paintComponent(g);
                g2.dispose();
            }
        };
        avatar.setFont(Fonts.LABEL);
        avatar.setForeground(Color.WHITE);
        avatar.setBackground(Colors.PRIMARY);
        Dimension size = new Dimension(Dimensions.AVATAR_SIZE, Dimensions.AVATAR_SIZE);
        avatar.setPreferredSize(size);
        avatar.setMinimumSize(size);
        avatar.setMaximumSize(size);
        avatar.setCursor(new Cursor(Cursor.HAND_CURSOR));
        avatar.setToolTipText("Profile");
        avatar.setFocusable(true);
        return avatar;
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Backup timestamp formatting
    // ────────────────────────────────────────────────────────────────────────
    private String formatLastBackup(String createdAt) {
        LocalDateTime timestamp = parseBackupTimestamp(createdAt);
        if (timestamp == null) {
            return (createdAt == null || createdAt.isBlank()) ? "No backups yet" : createdAt;
        }
        LocalDate date = timestamp.toLocalDate();
        LocalDate today = LocalDate.now();
        String time = timestamp.format(LAST_BACKUP_TIME);
        if (date.equals(today)) {
            return "Today, " + time;
        }
        if (date.equals(today.minusDays(1))) {
            return "Yesterday, " + time;
        }
        return timestamp.format(LAST_BACKUP_FULL);
    }

    private LocalDateTime parseBackupTimestamp(String createdAt) {
        if (createdAt == null || createdAt.isBlank()) {
            return null;
        }
        try {
            return LocalDateTime.parse(createdAt, BACKUP_TIMESTAMP);
        } catch (DateTimeParseException ignored) {
        }
        try {
            return LocalDateTime.parse(createdAt);
        } catch (DateTimeParseException ignored) {
            return null;
        }
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Add / Remove folder handlers
    // ────────────────────────────────────────────────────────────────────────
    private void handleAddFolder() {
        File selectedFolder = com.falcon.utils.NativeFolderPicker.pickFolder(this);
        if (selectedFolder == null) return;

        String folderName = selectedFolder.getName();
        String folderPath = selectedFolder.getAbsolutePath();

        new SwingWorker<Boolean, Void>() {
            @Override
            protected Boolean doInBackground() throws Exception {
                if (folderService.folderExists(user.getId(), folderPath)) {
                    return false;
                }
                String createdAt = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
                Folder folder = new Folder(user.getId(), folderName, folderPath, createdAt);
                return folderService.addFolder(folder);
            }

            @Override
            protected void done() {
                try {
                    boolean added = get();
                    if (added) {
                        loadFolders();
                    } else {
                        JOptionPane.showMessageDialog(WorkspacePanel.this,
                            "This folder is already monitored or could not be added.",
                            "Folder Exists", JOptionPane.WARNING_MESSAGE);
                    }
                } catch (Exception e) {
                    if (e.getCause() instanceof com.falcon.exceptions.LimitExceededException) {
                        JOptionPane.showMessageDialog(WorkspacePanel.this,
                            UserErrors.failed("Add monitored folder", "Folder limit reached. Remove a folder or upgrade to Premium.", e),
                            "Upgrade Required",
                            JOptionPane.WARNING_MESSAGE);
                    } else {
                        JOptionPane.showMessageDialog(WorkspacePanel.this,
                            UserErrors.failed("Add monitored folder", "Couldn't add this folder. Try again.", e),
                            "Folder Error", JOptionPane.ERROR_MESSAGE);
                    }
                }
            }
        }.execute();
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Load folders + update stats
    // ────────────────────────────────────────────────────────────────────────
    private void loadFolders() {
        if (closed) return;
        new SwingWorker<Object[], Void>() {
            @Override
            protected Object[] doInBackground() throws Exception {
                java.util.List<Folder> folders = folderService.getFoldersForUser(user.getId());
                java.util.List<com.falcon.models.Backup> backups = backupService.getBackupsForUser(user.getId());
                java.util.List<com.falcon.models.Snapshot> snapshots = snapshotService.getAllSnapshotsForUser(user.getId());
                return new Object[]{folders, backups, snapshots};
            }

            @Override
            @SuppressWarnings("unchecked")
            protected void done() {
                if (closed) return;
                try {
                    Object[] result = get();
                    java.util.List<Folder> folders = (java.util.List<Folder>) result[0];
                    java.util.List<com.falcon.models.Backup> backups = (java.util.List<com.falcon.models.Backup>) result[1];
                    java.util.List<com.falcon.models.Snapshot> snapshots = (java.util.List<com.falcon.models.Snapshot>) result[2];

                    if (statusFoldersValue != null) {
                        statusFoldersValue.setText(folders.size() + (folders.size() == 1 ? " Folder Active" : " Folders Active"));
                    }
                    if (statusBackupValue != null) {
                        if (backups.isEmpty()) {
                            statusBackupValue.setText("No backups yet");
                            statusBackupValue.setForeground(Colors.SUBTEXT);
                        } else {
                            statusBackupValue.setText(formatLastBackup(backups.get(0).getCreatedAt()));
                            statusBackupValue.setForeground(Colors.TEXT);
                        }
                    }

                    java.util.Map<Integer, java.util.Set<String>> folderFiles = new java.util.HashMap<>();
                    java.util.Map<Integer, Integer> folderVersions = new java.util.HashMap<>();
                    java.util.Map<Integer, Integer> folderCheckpoints = new java.util.HashMap<>();

                    for (com.falcon.models.Backup b : backups) {
                        folderFiles.computeIfAbsent(b.getFolderId(), k -> new java.util.HashSet<>()).add(b.getOriginalPath());
                        folderVersions.put(b.getFolderId(), folderVersions.getOrDefault(b.getFolderId(), 0) + 1);
                    }
                    for (com.falcon.models.Snapshot s : snapshots) {
                        folderCheckpoints.put(s.getFolderId(), folderCheckpoints.getOrDefault(s.getFolderId(), 0) + 1);
                    }

                    foldersContent.removeAll();
                    if (folders.isEmpty()) {
                        foldersContent.add(createEmptyState());
                    } else {
                        for (int i = 0; i < folders.size(); i++) {
                            Folder folder = folders.get(i);
                            int fileCount = folderFiles.containsKey(folder.getId()) ? folderFiles.get(folder.getId()).size() : 0;
                            int versionCount = folderVersions.getOrDefault(folder.getId(), 0);
                            int checkpointCount = folderCheckpoints.getOrDefault(folder.getId(), 0);
                            if (i > 0) {
                                foldersContent.add(Box.createVerticalStrut(10));
                            }
                            foldersContent.add(createFolderEntry(folder, fileCount, versionCount, checkpointCount));
                        }
                    }

                    foldersContent.revalidate();
                    foldersContent.repaint();
                    synchronized (WorkspacePanel.this) {
                        if (!closed) folderMonitorService.startMonitoringAll(folders);
                    }
                    refreshNotifications();
                } catch (Exception e) {
                    FailureLog.exception("WorkspacePanel", e);
                    showErrorState();
                }
            }
        }.execute();
    }

    private void showErrorState() {
        foldersContent.removeAll();
        JPanel errorPanel = new JPanel(new GridBagLayout());
        errorPanel.setOpaque(false);
        errorPanel.setAlignmentX(Component.CENTER_ALIGNMENT);
        errorPanel.setBorder(new EmptyBorder(40, 0, 40, 0));

        JLabel errorLabel = new JLabel("Failed to load workspace data. Please try again.");
        errorLabel.setFont(Fonts.BODY);
        errorLabel.setForeground(Colors.ERROR);
        errorPanel.add(errorLabel);

        foldersContent.add(errorPanel);
        foldersContent.revalidate();
        foldersContent.repaint();
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Empty state
    // ────────────────────────────────────────────────────────────────────────
    private JPanel createEmptyState() {
        JPanel empty = new JPanel();
        empty.setOpaque(false);
        empty.setLayout(new BoxLayout(empty, BoxLayout.Y_AXIS));
        empty.setBorder(new EmptyBorder(56, 0, 56, 0));
        empty.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel emptyIcon = new JLabel(FalconIcons.folder(Colors.SUBTEXT, 36));
        emptyIcon.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel emptyTitle = new JLabel("No repositories monitored yet");
        emptyTitle.setFont(Fonts.SUBHEADING);
        emptyTitle.setForeground(Colors.TEXT);
        emptyTitle.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel emptySubtitle = new JLabel("Add a local folder to start tracking versions and cloud backups automatically.");
        emptySubtitle.setFont(Fonts.SMALL);
        emptySubtitle.setForeground(Colors.SUBTEXT);
        emptySubtitle.setAlignmentX(Component.CENTER_ALIGNMENT);

        FalconButton emptyAddBtn = new FalconButton("Add Repository", true);
        emptyAddBtn.setFont(Fonts.LABEL.deriveFont(12.5f));
        emptyAddBtn.setIcon(FalconIcons.plus(Color.WHITE, 13));
        emptyAddBtn.setIconTextGap(6);
        emptyAddBtn.setPreferredSize(new Dimension(156, 34));
        emptyAddBtn.setMaximumSize(new Dimension(156, 34));
        emptyAddBtn.setAlignmentX(Component.CENTER_ALIGNMENT);
        emptyAddBtn.addActionListener(e -> handleAddFolder());

        empty.add(emptyIcon);
        empty.add(Box.createVerticalStrut(12));
        empty.add(emptyTitle);
        empty.add(Box.createVerticalStrut(6));
        empty.add(emptySubtitle);
        empty.add(Box.createVerticalStrut(18));
        empty.add(emptyAddBtn);

        return empty;
    }

    // ────────────────────────────────────────────────────────────────────────
    //  Folder entry row (hover-aware card)
    // ────────────────────────────────────────────────────────────────────────
    private JPanel createFolderEntry(Folder folder, int fileCount, int versionCount, int checkpointCount) {
        JLabel nameLabel = new JLabel(folder.getFolderName());
        nameLabel.setFont(Fonts.BODY_BOLD);
        nameLabel.setForeground(Colors.TEXT);
        nameLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        String pathText = folder.getFolderPath() != null ? folder.getFolderPath() : "";
        String statsText = String.format("%d file%s \u00B7 %d version%s \u00B7 %d checkpoint%s%s",
            fileCount, fileCount == 1 ? "" : "s",
            versionCount, versionCount == 1 ? "" : "s",
            checkpointCount, checkpointCount == 1 ? "" : "s",
            pathText.isEmpty() ? "" : "  \u00B7  " + pathText);
        JLabel statsLabel = new JLabel(statsText);
        statsLabel.setFont(Fonts.CAPTION);
        statsLabel.setForeground(Colors.SUBTEXT);
        statsLabel.setToolTipText(pathText);
        statsLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel card = new JPanel(new BorderLayout(14, 0)) {
            private boolean hovered = false;

            {
                setOpaque(false);
                addMouseListener(new MouseAdapter() {
                    @Override
                    public void mouseEntered(MouseEvent e) {
                        hovered = true;
                        repaint();
                    }

                    @Override
                    public void mouseExited(MouseEvent e) {
                        hovered = false;
                        repaint();
                    }

                    @Override
                    public void mouseClicked(MouseEvent e) {
                        Window window = SwingUtilities.getWindowAncestor(WorkspacePanel.this);
                        if (window instanceof MainFrame) {
                            ((MainFrame) window).selectNav("Repositories");
                        }
                    }
                });
            }

            @Override
            public void updateUI() {
                super.updateUI();
                if (nameLabel != null) nameLabel.setForeground(Colors.TEXT);
                if (statsLabel != null) statsLabel.setForeground(Colors.SUBTEXT);
                repaint();
            }

            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, 68);
            }

            @Override
            public Dimension getPreferredSize() {
                return new Dimension(super.getPreferredSize().width, 68);
            }

            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

                int w = getWidth();
                int h = getHeight();
                int arc = Dimensions.CARD_RADIUS;

                g2.setColor(hovered ? Colors.CARD_HOVER : Colors.CARD);
                g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc);

                g2.setColor(hovered ? Colors.SUBTEXT : Colors.BORDER);
                g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc);

                g2.dispose();
                super.paintComponent(g);
            }
        };
        card.setCursor(new Cursor(Cursor.HAND_CURSOR));
        card.setBorder(new EmptyBorder(12, 18, 12, 18));
        card.setAlignmentX(Component.LEFT_ALIGNMENT);

        // Icon badge
        JPanel iconBadge = new JPanel(new GridBagLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(Colors.PRIMARY_SOFT);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                g2.dispose();
            }
        };
        iconBadge.setOpaque(false);
        iconBadge.setPreferredSize(new Dimension(38, 38));
        iconBadge.add(new JLabel(FalconIcons.folder(Colors.PRIMARY, 18)));

        JPanel iconPanel = new JPanel(new GridBagLayout());
        iconPanel.setOpaque(false);
        iconPanel.add(iconBadge);

        // Text
        JPanel textPanel = new JPanel();
        textPanel.setLayout(new BoxLayout(textPanel, BoxLayout.Y_AXIS));
        textPanel.setOpaque(false);

        textPanel.add(Box.createVerticalGlue());
        textPanel.add(nameLabel);
        textPanel.add(Box.createVerticalStrut(4));
        textPanel.add(statsLabel);
        textPanel.add(Box.createVerticalGlue());

        // Remove button
        FalconButton removeBtn = new FalconButton("Remove", false);
        removeBtn.setPreferredSize(new Dimension(88, 30));
        removeBtn.setMaximumSize(new Dimension(88, 30));
        removeBtn.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 12f));
        removeBtn.addActionListener(e -> handleRemoveFolder(folder, removeBtn));

        JPanel btnPanel = new JPanel(new GridBagLayout());
        btnPanel.setOpaque(false);
        btnPanel.add(removeBtn);

        card.add(iconPanel, BorderLayout.WEST);
        card.add(textPanel, BorderLayout.CENTER);
        card.add(btnPanel, BorderLayout.EAST);

        return card;
    }

    private void handleRemoveFolder(Folder folder, FalconButton removeBtn) {
        int confirm = JOptionPane.showConfirmDialog(this,
            "Remove this folder from Falcon?\n\n" +
            "Falcon will stop monitoring this folder.\n" +
            "Existing backups and history will not be deleted.",
            "Remove Folder",
            JOptionPane.OK_CANCEL_OPTION,
            JOptionPane.WARNING_MESSAGE,
            null);

        if (confirm != JOptionPane.OK_OPTION) {
            return;
        }

        removeBtn.setEnabled(false);
        removeBtn.setText("...");

        new SwingWorker<Boolean, Void>() {
            @Override
            protected Boolean doInBackground() throws Exception {
                folderMonitorService.stopMonitoring(folder.getFolderPath());
                return folderService.removeFolder(folder.getId(), user.getId());
            }

            @Override
            protected void done() {
                try {
                    boolean removed = get();
                    if (removed) {
                        loadFolders();
                    } else {
                        JOptionPane.showMessageDialog(WorkspacePanel.this,
                            "Failed to remove the folder. Please try again.",
                            "Error", JOptionPane.ERROR_MESSAGE);
                        removeBtn.setEnabled(true);
                        removeBtn.setText("Remove");
                    }
                } catch (Exception e) {
                    FailureLog.exception("WorkspacePanel", e);
                    JOptionPane.showMessageDialog(WorkspacePanel.this,
                        "An error occurred while removing the folder.",
                        "Error", JOptionPane.ERROR_MESSAGE);
                    removeBtn.setEnabled(true);
                    removeBtn.setText("Remove");
                }
            }
        }.execute();
    }

    public void refresh() {
        loadFolders();
        refreshNotifications();
    }

    public void refreshNotifications() {
        Runnable update = () -> {
            if (!closed && notificationBell != null && notificationService != null && user != null) {
                int unreadCount = notificationService.getUnreadCount(user.getId());
                notificationBell.setUnreadCount(unreadCount);
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            update.run();
        } else {
            SwingUtilities.invokeLater(update);
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        com.falcon.services.NotificationService.removeChangeListener(notificationListener);
    }

    private String formatNotificationTime(String createdAt) {
        LocalDateTime ts = parseBackupTimestamp(createdAt);
        if (ts == null) {
            return (createdAt == null || createdAt.isBlank()) ? "" : createdAt;
        }
        LocalDateTime now = LocalDateTime.now();
        long mins = java.time.temporal.ChronoUnit.MINUTES.between(ts, now);
        if (mins < 1) return "Just now";
        if (mins < 60) return mins + "m ago";
        long hrs = java.time.temporal.ChronoUnit.HOURS.between(ts, now);
        if (hrs < 24 && ts.toLocalDate().equals(now.toLocalDate())) {
            return hrs + "h ago \u00B7 " + ts.format(LAST_BACKUP_TIME);
        }
        if (ts.toLocalDate().equals(now.toLocalDate().minusDays(1))) {
            return "Yesterday, " + ts.format(LAST_BACKUP_TIME);
        }
        return ts.format(LAST_BACKUP_FULL);
    }

    private Icon getNotificationIcon(String type, Color color) {
        if (type == null) {
            return FalconIcons.bell(color, 16);
        }
        return switch (type.toUpperCase()) {
            case "SHARE" -> FalconIcons.users(color, 16);
            case "CHECKPOINT", "SNAPSHOT" -> FalconIcons.camera(color, 16);
            case "RESTORE" -> FalconIcons.history(color, 16);
            case "REPOSITORY", "FOLDER" -> FalconIcons.folder(color, 16);
            case "DOWNLOAD" -> FalconIcons.download(color, 16);
            default -> FalconIcons.bell(color, 16);
        };
    }

    private void navigateForNotification(String type) {
        Window window = SwingUtilities.getWindowAncestor(WorkspacePanel.this);
        if (!(window instanceof MainFrame mainFrame) || type == null) {
            return;
        }
        switch (type.toUpperCase()) {
            case "SHARE" -> mainFrame.selectNav("Sharing");
            case "CHECKPOINT", "SNAPSHOT" -> mainFrame.selectNav("Checkpoints");
            case "RESTORE" -> mainFrame.selectNav("Activity");
            case "REPOSITORY", "FOLDER" -> mainFrame.selectNav("Repositories");
            case "DOWNLOAD" -> mainFrame.selectNav("Downloads");
            default -> mainFrame.selectNav("Activity");
        }
    }

    private String escapeHtml(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;");
    }

    private JLabel createHeaderActionPill(String text, Color fgColor, Color hoverFill, Runnable onClick) {
        JLabel pill = new JLabel(text, SwingConstants.CENTER) {
            private boolean hovered = false;
            {
                addMouseListener(new java.awt.event.MouseAdapter() {
                    @Override
                    public void mouseEntered(java.awt.event.MouseEvent e) {
                        hovered = true;
                        repaint();
                    }
                    @Override
                    public void mouseExited(java.awt.event.MouseEvent e) {
                        hovered = false;
                        repaint();
                    }
                    @Override
                    public void mousePressed(java.awt.event.MouseEvent e) {
                        hovered = false;
                        onClick.run();
                    }
                });
            }
            @Override
            protected void paintComponent(Graphics g) {
                if (hovered) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(hoverFill);
                    g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                    g2.dispose();
                }
                super.paintComponent(g);
            }
        };
        pill.setFont(com.falcon.ui.theme.Fonts.SMALL.deriveFont(java.awt.Font.BOLD, 12f));
        pill.setForeground(fgColor);
        pill.setBorder(new javax.swing.border.EmptyBorder(4, 8, 4, 8));
        pill.setCursor(new java.awt.Cursor(java.awt.Cursor.HAND_CURSOR));
        return pill;
    }

    private static Icon createCloseCrossIcon(Color color, int size) {
        return new Icon() {
            @Override
            public void paintIcon(Component c, Graphics g, int x, int y) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(color);
                g2.setStroke(new BasicStroke(1.7f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                int pad = Math.max(3, size / 4);
                g2.drawLine(x + pad, y + pad, x + size - pad - 1, y + size - pad - 1);
                g2.drawLine(x + size - pad - 1, y + pad, x + pad, y + size - pad - 1);
                g2.dispose();
            }
            @Override public int getIconWidth() { return size; }
            @Override public int getIconHeight() { return size; }
        };
    }

    private JPanel createRowActionButton(Icon normalIcon, Icon hoverIcon, Color hoverFill, String tooltip, Runnable onClick) {
        JLabel inner = new JLabel(normalIcon, SwingConstants.CENTER);
        JPanel btn = new JPanel(new BorderLayout()) {
            private boolean hovered = false;
            {
                addMouseListener(new java.awt.event.MouseAdapter() {
                    @Override
                    public void mouseEntered(java.awt.event.MouseEvent e) {
                        hovered = true;
                        if (hoverIcon != null) inner.setIcon(hoverIcon);
                        repaint();
                    }
                    @Override
                    public void mouseExited(java.awt.event.MouseEvent e) {
                        hovered = false;
                        inner.setIcon(normalIcon);
                        repaint();
                    }
                    @Override
                    public void mousePressed(java.awt.event.MouseEvent e) {
                        e.consume();
                        onClick.run();
                    }
                });
            }
            @Override
            protected void paintComponent(Graphics g) {
                if (hovered) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(hoverFill);
                    g2.fillRoundRect(0, 0, getWidth(), getHeight(), 6, 6);
                    g2.dispose();
                }
                super.paintComponent(g);
            }
        };
        btn.setOpaque(false);
        Dimension d = new Dimension(24, 24);
        btn.setPreferredSize(d);
        btn.setMinimumSize(d);
        btn.setMaximumSize(d);
        btn.setToolTipText(tooltip);
        btn.setCursor(new java.awt.Cursor(java.awt.Cursor.HAND_CURSOR));
        btn.add(inner, BorderLayout.CENTER);
        return btn;
    }

    private void showNotificationsMenu(java.awt.Component invoker, com.falcon.services.NotificationService notifService) {
        refreshNotifications();
        final boolean isDark = Theme.isDark;
        final Color menuBg = Colors.CARD;
        final Color hoverBg = Colors.CARD_HOVER;
        final Color unreadRowBg = isDark ? new java.awt.Color(30, 41, 59, 135) : new java.awt.Color(239, 246, 255);
        final Color unreadHoverBg = isDark ? new java.awt.Color(38, 52, 74) : new java.awt.Color(229, 240, 255);
        final Color badgeFill = new java.awt.Color(
            Colors.PRIMARY.getRed(),
            Colors.PRIMARY.getGreen(),
            Colors.PRIMARY.getBlue(),
            isDark ? 42 : 24
        );
        final Color neutralBadgeFill = isDark ? new java.awt.Color(255, 255, 255, 16) : new java.awt.Color(17, 24, 39, 10);
        final Color actionHoverFill = isDark ? new java.awt.Color(255, 255, 255, 20) : new java.awt.Color(17, 24, 39, 12);
        final Color dismissHoverFill = new java.awt.Color(
            Colors.ERROR.getRed(),
            Colors.ERROR.getGreen(),
            Colors.ERROR.getBlue(),
            isDark ? 40 : 20
        );

        Window ownerWindow = SwingUtilities.getWindowAncestor(this);
        int availableWinW = (ownerWindow != null && ownerWindow.getWidth() > 0) ? ownerWindow.getWidth() : 1024;
        final int popupWidth = Math.max(336, Math.min(412, availableWinW - 48));

        javax.swing.JPopupMenu menu = new javax.swing.JPopupMenu() {
            @Override
            protected void paintComponent(Graphics g) {
                g.setColor(menuBg);
                g.fillRect(0, 0, getWidth(), getHeight());
                super.paintComponent(g);
            }
        };
        menu.setOpaque(false);
        menu.setBackground(menuBg);
        menu.setBorder(javax.swing.BorderFactory.createLineBorder(Colors.BORDER, 1));
        menu.setLayout(new java.awt.BorderLayout());

        java.util.List<com.falcon.models.Notification> notifs = notifService.getAllNotifications(user.getId());
        int unreadCount = notifService.getUnreadCount(user.getId());

        // ── Header ──
        javax.swing.JPanel header = new javax.swing.JPanel(new java.awt.BorderLayout(8, 0));
        header.setOpaque(false);
        header.setBorder(javax.swing.BorderFactory.createCompoundBorder(
            javax.swing.BorderFactory.createMatteBorder(0, 0, 1, 0, Colors.BORDER),
            javax.swing.BorderFactory.createEmptyBorder(12, 16, 11, 12)
        ));

        javax.swing.JPanel titleWrap = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 0, 0));
        titleWrap.setOpaque(false);
        javax.swing.JLabel title = new javax.swing.JLabel("Notifications");
        title.setFont(Fonts.LABEL.deriveFont(java.awt.Font.BOLD, 14.5f));
        title.setForeground(Colors.TEXT);
        titleWrap.add(title);

        if (unreadCount > 0) {
            titleWrap.add(Box.createHorizontalStrut(8));
            javax.swing.JLabel countPill = new javax.swing.JLabel(unreadCount + " new") {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(badgeFill);
                    g2.fillRoundRect(0, 0, getWidth(), getHeight(), getHeight(), getHeight());
                    g2.dispose();
                    super.paintComponent(g);
                }
            };
            countPill.setFont(Fonts.CAPTION.deriveFont(java.awt.Font.BOLD, 11f));
            countPill.setForeground(Colors.PRIMARY);
            countPill.setBorder(new javax.swing.border.EmptyBorder(2, 8, 2, 8));
            titleWrap.add(countPill);
        }
        header.add(titleWrap, java.awt.BorderLayout.WEST);

        if (!notifs.isEmpty()) {
            javax.swing.JPanel headerActions = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 2, 0));
            headerActions.setOpaque(false);

            if (unreadCount > 0) {
                JLabel markAllBtn = createHeaderActionPill(
                    "Mark all read",
                    Colors.PRIMARY,
                    badgeFill,
                    () -> {
                        menu.setVisible(false);
                        notifService.markAllAsRead(user.getId());
                        refreshNotifications();
                        SwingUtilities.invokeLater(() -> showNotificationsMenu(invoker, notifService));
                    }
                );
                headerActions.add(markAllBtn);
            }

            JLabel clearAllBtn = createHeaderActionPill(
                "Clear all",
                Colors.SUBTEXT,
                actionHoverFill,
                () -> {
                    menu.setVisible(false);
                    notifService.clearAllNotifications(user.getId());
                    refreshNotifications();
                }
            );
            headerActions.add(clearAllBtn);
            header.add(headerActions, java.awt.BorderLayout.EAST);
        }
        menu.add(header, java.awt.BorderLayout.NORTH);

        // ── Body List ──
        javax.swing.JPanel listPanel = new javax.swing.JPanel();
        listPanel.setLayout(new javax.swing.BoxLayout(listPanel, javax.swing.BoxLayout.Y_AXIS));
        listPanel.setOpaque(false);
        listPanel.setBorder(new javax.swing.border.EmptyBorder(6, 8, 6, 8));

        if (notifs.isEmpty()) {
            javax.swing.JPanel emptyP = new javax.swing.JPanel();
            emptyP.setLayout(new javax.swing.BoxLayout(emptyP, javax.swing.BoxLayout.Y_AXIS));
            emptyP.setOpaque(false);
            emptyP.setBorder(new javax.swing.border.EmptyBorder(38, 24, 38, 24));

            javax.swing.JPanel iconBadge = new javax.swing.JPanel(new java.awt.BorderLayout()) {
                @Override
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(neutralBadgeFill);
                    g2.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                    g2.dispose();
                }
            };
            iconBadge.setOpaque(false);
            Dimension badgeDim = new Dimension(40, 40);
            iconBadge.setPreferredSize(badgeDim);
            iconBadge.setMinimumSize(badgeDim);
            iconBadge.setMaximumSize(badgeDim);
            iconBadge.setAlignmentX(Component.CENTER_ALIGNMENT);
            iconBadge.add(new javax.swing.JLabel(FalconIcons.bell(Colors.SUBTEXT, 18), SwingConstants.CENTER), BorderLayout.CENTER);

            javax.swing.JLabel emptyTitle = new javax.swing.JLabel("You're all caught up");
            emptyTitle.setFont(Fonts.LABEL.deriveFont(java.awt.Font.BOLD, 13.5f));
            emptyTitle.setForeground(Colors.TEXT);
            emptyTitle.setAlignmentX(Component.CENTER_ALIGNMENT);

            int emptyTextWidth = Math.max(200, popupWidth - 110);
            javax.swing.JLabel emptySub = new javax.swing.JLabel(
                "<html><body style='width: " + emptyTextWidth + "px; text-align: center; margin: 0;'>New shares, checkpoints, and repository updates will appear here.</body></html>",
                SwingConstants.CENTER
            );
            emptySub.setFont(Fonts.CAPTION.deriveFont(12f));
            emptySub.setForeground(Colors.SUBTEXT);
            emptySub.setAlignmentX(Component.CENTER_ALIGNMENT);

            emptyP.add(iconBadge);
            emptyP.add(Box.createVerticalStrut(12));
            emptyP.add(emptyTitle);
            emptyP.add(Box.createVerticalStrut(4));
            emptyP.add(emptySub);
            listPanel.add(emptyP);
        } else {
            for (int i = 0; i < notifs.size(); i++) {
                com.falcon.models.Notification n = notifs.get(i);
                final boolean isUnread = !n.isRead();
                final Color itemRestBg = isUnread ? unreadRowBg : new java.awt.Color(0, 0, 0, 0);
                final Color itemHoverBg = isUnread ? unreadHoverBg : hoverBg;

                javax.swing.JPanel rowCard = new javax.swing.JPanel(new java.awt.BorderLayout(10, 0)) {
                    private boolean hovered = false;
                    {
                        addMouseListener(new java.awt.event.MouseAdapter() {
                            @Override
                            public void mouseEntered(java.awt.event.MouseEvent e) {
                                hovered = true;
                                repaint();
                            }
                            @Override
                            public void mouseExited(java.awt.event.MouseEvent e) {
                                hovered = false;
                                repaint();
                            }
                            @Override
                            public void mousePressed(java.awt.event.MouseEvent e) {
                                menu.setVisible(false);
                                if (isUnread) {
                                    notifService.markAsRead(n.getId());
                                }
                                refreshNotifications();
                                navigateForNotification(n.getType());
                            }
                        });
                    }
                    @Override
                    public Dimension getMaximumSize() {
                        return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
                    }
                    @Override
                    protected void paintComponent(Graphics g) {
                        Graphics2D g2 = (Graphics2D) g.create();
                        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        if (hovered) {
                            g2.setColor(itemHoverBg);
                            g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                        } else if (isUnread) {
                            g2.setColor(itemRestBg);
                            g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                        }
                        if (isUnread) {
                            g2.setColor(Colors.PRIMARY);
                            g2.fillRoundRect(2, 10, 3, Math.max(14, getHeight() - 20), 3, 3);
                        }
                        g2.dispose();
                        super.paintComponent(g);
                    }
                };
                rowCard.setOpaque(false);
                rowCard.setAlignmentX(Component.LEFT_ALIGNMENT);
                rowCard.setBorder(new javax.swing.border.EmptyBorder(9, 12, 9, 10));
                rowCard.setCursor(new java.awt.Cursor(java.awt.Cursor.HAND_CURSOR));

                Color iconColor = isUnread ? Colors.PRIMARY : Colors.SUBTEXT;
                Color iconBg = isUnread ? badgeFill : neutralBadgeFill;
                javax.swing.JPanel iconBox = new javax.swing.JPanel(new java.awt.BorderLayout()) {
                    @Override
                    protected void paintComponent(Graphics g) {
                        Graphics2D g2 = (Graphics2D) g.create();
                        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                        g2.setColor(iconBg);
                        g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                        g2.dispose();
                    }
                };
                iconBox.setOpaque(false);
                Dimension iconDim = new Dimension(30, 30);
                iconBox.setPreferredSize(iconDim);
                iconBox.setMinimumSize(iconDim);
                iconBox.setMaximumSize(iconDim);
                iconBox.add(new javax.swing.JLabel(getNotificationIcon(n.getType(), iconColor), SwingConstants.CENTER), BorderLayout.CENTER);

                javax.swing.JPanel leftWrap = new javax.swing.JPanel(new java.awt.BorderLayout());
                leftWrap.setOpaque(false);
                leftWrap.add(iconBox, java.awt.BorderLayout.NORTH);
                rowCard.add(leftWrap, java.awt.BorderLayout.WEST);

                final int actionsReservedWidth = isUnread ? 54 : 26;
                javax.swing.JPanel actionsRow = new javax.swing.JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 4, 0));
                actionsRow.setOpaque(false);

                if (isUnread) {
                    Icon checkIcon = FalconIcons.check(Colors.PRIMARY, 13);
                    JPanel markReadBtn = createRowActionButton(
                        checkIcon,
                        checkIcon,
                        badgeFill,
                        "Mark as read",
                        () -> {
                            menu.setVisible(false);
                            notifService.markAsRead(n.getId());
                            refreshNotifications();
                            SwingUtilities.invokeLater(() -> showNotificationsMenu(invoker, notifService));
                        }
                    );
                    actionsRow.add(markReadBtn);
                }

                JPanel dismissBtn = createRowActionButton(
                    createCloseCrossIcon(Colors.SUBTEXT, 12),
                    createCloseCrossIcon(Colors.ERROR, 12),
                    dismissHoverFill,
                    "Dismiss notification",
                    () -> {
                        menu.setVisible(false);
                        notifService.deleteNotification(n.getId(), user.getId());
                        refreshNotifications();
                        SwingUtilities.invokeLater(() -> showNotificationsMenu(invoker, notifService));
                    }
                );
                actionsRow.add(dismissBtn);

                javax.swing.JPanel rightWrap = new javax.swing.JPanel(new java.awt.BorderLayout());
                rightWrap.setOpaque(false);
                Dimension rightDim = new Dimension(actionsReservedWidth, 24);
                rightWrap.setPreferredSize(rightDim);
                rightWrap.setMinimumSize(rightDim);
                rightWrap.add(actionsRow, java.awt.BorderLayout.NORTH);
                rowCard.add(rightWrap, java.awt.BorderLayout.EAST);

                int textAvailableWidth = Math.max(150, popupWidth - 98 - actionsReservedWidth);
                int htmlBodyWidth = Math.max(115, (int) (textAvailableWidth * 0.74));

                javax.swing.JPanel textCol = new javax.swing.JPanel(new java.awt.BorderLayout(0, 3));
                textCol.setOpaque(false);

                javax.swing.JPanel topRow = new javax.swing.JPanel(new java.awt.BorderLayout(8, 0));
                topRow.setOpaque(false);

                javax.swing.JLabel nTitle = new javax.swing.JLabel(n.getTitle());
                nTitle.setFont(Fonts.SMALL.deriveFont(
                    isUnread ? java.awt.Font.BOLD : java.awt.Font.PLAIN, 13f
                ));
                nTitle.setForeground(isUnread ? Colors.TEXT : Colors.SUBTEXT);
                nTitle.setMinimumSize(new Dimension(40, 18));
                topRow.add(nTitle, java.awt.BorderLayout.CENTER);

                String formattedTime = formatNotificationTime(n.getCreatedAt());
                if (!formattedTime.isEmpty()) {
                    javax.swing.JLabel timeLbl = new javax.swing.JLabel(formattedTime);
                    timeLbl.setFont(Fonts.CAPTION.deriveFont(11f));
                    timeLbl.setForeground(Colors.SUBTEXT);
                    topRow.add(timeLbl, java.awt.BorderLayout.EAST);
                }

                javax.swing.JLabel nMsg = new javax.swing.JLabel(
                    "<html><body style='width: " + htmlBodyWidth + "px; margin: 0;'>"
                        + escapeHtml(n.getMessage()) + "</body></html>"
                );
                nMsg.setFont(Fonts.CAPTION.deriveFont(12f));
                nMsg.setForeground(Colors.SUBTEXT);

                textCol.add(topRow, java.awt.BorderLayout.NORTH);
                textCol.add(nMsg, java.awt.BorderLayout.CENTER);
                rowCard.add(textCol, java.awt.BorderLayout.CENTER);

                listPanel.add(rowCard);

                if (i < notifs.size() - 1) {
                    listPanel.add(Box.createVerticalStrut(1));
                    javax.swing.JPanel sepWrap = new javax.swing.JPanel(new java.awt.BorderLayout());
                    sepWrap.setOpaque(false);
                    sepWrap.setAlignmentX(Component.LEFT_ALIGNMENT);
                    sepWrap.setMaximumSize(new Dimension(Integer.MAX_VALUE, 5));
                    sepWrap.setBorder(new javax.swing.border.EmptyBorder(2, 52, 2, 10));
                    javax.swing.JPanel sepLine = new javax.swing.JPanel();
                    sepLine.setBackground(Colors.BORDER_SUBTLE);
                    sepLine.setPreferredSize(new Dimension(0, 1));
                    sepWrap.add(sepLine, java.awt.BorderLayout.CENTER);
                    listPanel.add(sepWrap);
                    listPanel.add(Box.createVerticalStrut(1));
                }
            }
        }

        class ViewportWidthPanel extends javax.swing.JPanel implements javax.swing.Scrollable {
            ViewportWidthPanel() {
                super(new java.awt.BorderLayout());
            }
            @Override
            public Dimension getPreferredScrollableViewportSize() {
                return getPreferredSize();
            }
            @Override
            public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
                return 14;
            }
            @Override
            public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
                return 56;
            }
            @Override
            public boolean getScrollableTracksViewportWidth() {
                return true;
            }
            @Override
            public boolean getScrollableTracksViewportHeight() {
                return false;
            }
        }

        ViewportWidthPanel scrollContent = new ViewportWidthPanel();
        scrollContent.setOpaque(true);
        scrollContent.setBackground(menuBg);
        scrollContent.add(listPanel, java.awt.BorderLayout.NORTH);

        javax.swing.JScrollPane scroll = new javax.swing.JScrollPane(scrollContent);
        scroll.setBorder(javax.swing.BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(true);
        scroll.getViewport().setBackground(menuBg);
        scroll.setHorizontalScrollBarPolicy(javax.swing.ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.setVerticalScrollBarPolicy(javax.swing.ScrollPaneConstants.VERTICAL_SCROLLBAR_AS_NEEDED);
        scroll.getVerticalScrollBar().setUnitIncrement(14);
        scroll.getVerticalScrollBar().setPreferredSize(new Dimension(6, 0));

        menu.add(scroll, java.awt.BorderLayout.CENTER);

        menu.setPreferredSize(null);
        scrollContent.setSize(popupWidth - 2, Integer.MAX_VALUE);
        scrollContent.doLayout();
        int headerH = header.getPreferredSize().height;
        int contentH = listPanel.getPreferredSize().height;
        int naturalHeight = headerH + contentH + 6;
        int minHeight = notifs.isEmpty() ? 200 : 140;
        int maxHeight = 440;
        if (ownerWindow != null && ownerWindow.getHeight() > 260) {
            maxHeight = Math.min(440, Math.max(220, ownerWindow.getHeight() - 120));
        }
        int popupHeight = Math.max(minHeight, Math.min(maxHeight, naturalHeight));

        menu.setPopupSize(popupWidth, popupHeight);
        menu.show(invoker, invoker.getWidth() - popupWidth, invoker.getHeight() + 6);
    }
}
