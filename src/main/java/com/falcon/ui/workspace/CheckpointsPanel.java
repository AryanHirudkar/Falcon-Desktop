package com.falcon.ui.workspace;

import com.falcon.app.FailureLog;

import com.falcon.ui.UserErrors;

import com.falcon.components.buttons.FalconButton;
import com.falcon.components.inputs.FalconTextField;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Snapshot;
import com.falcon.models.SnapshotItem;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.SnapshotService;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;
import com.falcon.ui.theme.Theme;
import com.falcon.utils.FalconIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Checkpoints tab in Falcon's main navigation.
 * Displays saved folder states and recovery points across monitored repositories.
 */
public class CheckpointsPanel extends JPanel {

    private final BackupService backupService;
    private final SnapshotService snapshotService;
    private final FolderService folderService;
    private final int userId;

    private JPanel listArea;
    private ScrollableContainer contentWrapper;
    private Runnable onDataChanged;

    private CheckpointData cachedData = null;
    private String searchQuery = "";
    private String selectedScopeFilter = "All Scopes";

    public CheckpointsPanel(BackupService backupService, int userId) {
        this(backupService, new SnapshotService(), new FolderService(), userId);
    }

    public CheckpointsPanel(BackupService backupService, SnapshotService snapshotService,
                            FolderService folderService, int userId) {
        this.backupService = backupService;
        this.snapshotService = snapshotService;
        this.folderService = folderService;
        this.userId = userId;

        setLayout(new BorderLayout());
        setOpaque(true);
        setBackground(Colors.BACKGROUND);
        setBorder(new EmptyBorder(0, 0, 0, 0));

        initUI();
    }

    public void setOnDataChanged(Runnable onDataChanged) {
        this.onDataChanged = onDataChanged;
    }

    private void notifyDataChanged() {
        if (onDataChanged != null) {
            try {
                onDataChanged.run();
            } catch (Exception ignored) {}
        }
    }

    private void initUI() {
        // Top Header
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.setBorder(new EmptyBorder(32, 40, 16, 40));

        JPanel titlePanel = new JPanel();
        titlePanel.setLayout(new BoxLayout(titlePanel, BoxLayout.Y_AXIS));
        titlePanel.setOpaque(false);

        JLabel title = new JLabel("Checkpoints");
        title.setFont(Fonts.TITLE.deriveFont(26f));
        title.setForeground(Colors.TEXT);

        JLabel subtitle = new JLabel("View and manage checkpoints for your folders.");
        subtitle.setFont(Fonts.BODY);
        subtitle.setForeground(Colors.SUBTEXT);

        titlePanel.add(title);
        titlePanel.add(Box.createVerticalStrut(4));
        titlePanel.add(subtitle);
        header.add(titlePanel, BorderLayout.WEST);

        // Header Actions: Search, Filter, + Create Checkpoint, Refresh
        JPanel headerActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        headerActions.setOpaque(false);

        FalconButton newCpBtn = new FalconButton("+ Checkpoint", true);
        newCpBtn.setPreferredSize(new Dimension(110, 32));
        newCpBtn.setFont(Fonts.LABEL.deriveFont(12f));
        newCpBtn.addActionListener(e -> showCreateCheckpointDialog());
        headerActions.add(newCpBtn);

        FalconButton refreshBtn = new FalconButton("Refresh", false);
        refreshBtn.setPreferredSize(new Dimension(85, 32));
        refreshBtn.setFont(Fonts.LABEL.deriveFont(12f));
        refreshBtn.addActionListener(e -> refresh());
        headerActions.add(refreshBtn);

        header.add(headerActions, BorderLayout.EAST);

        // Filter / Search Bar
        JPanel filterBar = new JPanel(new BorderLayout(12, 0));
        filterBar.setOpaque(false);
        filterBar.setBorder(new EmptyBorder(0, 40, 16, 40));

        JTextField searchField = new JTextField();
        searchField.setPreferredSize(new Dimension(220, 32));
        searchField.setFont(Fonts.BODY.deriveFont(13f));
        searchField.setBackground(Colors.INPUT_BG);
        searchField.setForeground(Colors.TEXT);
        searchField.setCaretColor(Colors.PRIMARY);
        searchField.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(Colors.BORDER, 1, true),
            new EmptyBorder(4, 10, 4, 10)
        ));
        searchField.putClientProperty("JTextField.placeholderText", "Search checkpoints...");
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            private void update() {
                searchQuery = searchField.getText().trim().toLowerCase();
                renderCards();
            }
            public void insertUpdate(DocumentEvent e) { update(); }
            public void removeUpdate(DocumentEvent e) { update(); }
            public void changedUpdate(DocumentEvent e) { update(); }
        });

        JComboBox<String> scopeCombo = new JComboBox<>(new String[]{"All Scopes", "Folder Checkpoints", "File Checkpoints"});
        scopeCombo.setPreferredSize(new Dimension(160, 32));
        scopeCombo.setFont(Fonts.BODY.deriveFont(12f));
        scopeCombo.setBackground(Colors.INPUT_BG);
        scopeCombo.setForeground(Colors.TEXT);
        scopeCombo.addActionListener(e -> {
            selectedScopeFilter = (String) scopeCombo.getSelectedItem();
            renderCards();
        });

        JPanel searchWrap = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        searchWrap.setOpaque(false);
        JLabel searchLbl = new JLabel("Search:");
        searchLbl.setFont(Fonts.BODY.deriveFont(Font.BOLD, 12f));
        searchLbl.setForeground(Colors.SUBTEXT);
        searchWrap.add(searchLbl);
        searchWrap.add(searchField);
        searchWrap.add(scopeCombo);
        filterBar.add(searchWrap, BorderLayout.WEST);

        JPanel topContainer = new JPanel(new BorderLayout());
        topContainer.setOpaque(false);
        topContainer.add(header, BorderLayout.NORTH);
        topContainer.add(filterBar, BorderLayout.SOUTH);

        add(topContainer, BorderLayout.NORTH);

        // Scrollable List Area
        listArea = new JPanel();
        listArea.setLayout(new BoxLayout(listArea, BoxLayout.Y_AXIS));
        listArea.setOpaque(false);
        listArea.setBorder(new EmptyBorder(0, 40, 32, 40));

        contentWrapper = new ScrollableContainer(new BorderLayout());
        contentWrapper.setOpaque(false);
        contentWrapper.add(listArea, BorderLayout.NORTH);

        JScrollPane scroll = new JScrollPane(contentWrapper);
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setBorder(null);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        scroll.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);

        add(scroll, BorderLayout.CENTER);

        refresh();
    }

    public void refresh() {
        if (contentWrapper != null) {
            contentWrapper.removeAll();
            contentWrapper.add(createLoadingState(), BorderLayout.CENTER);
            contentWrapper.revalidate();
            contentWrapper.repaint();
        } else {
            listArea.removeAll();
            listArea.add(createLoadingState());
            listArea.revalidate();
            listArea.repaint();
        }

        new SwingWorker<CheckpointData, Void>() {
            @Override
            protected CheckpointData doInBackground() {
                List<Snapshot> snapshots = snapshotService.getAllSnapshotsForUser(userId);
                List<Folder> folders = folderService.getFoldersForUser(userId);

                Map<Integer, String> folderNames = new HashMap<>();
                for (Folder f : folders) {
                    folderNames.put(f.getId(), f.getFolderName());
                }

                Map<Integer, Integer> fileCounts = new HashMap<>();
                for (Snapshot s : snapshots) {
                    fileCounts.put(s.getId(), snapshotService.getSnapshotFileCount(s.getId()));
                }

                return new CheckpointData(snapshots, folderNames, fileCounts);
            }

            @Override
            protected void done() {
                try {
                    cachedData = get();
                    renderCards();
                } catch (Exception e) {
                    FailureLog.exception("CheckpointsPanel", e);
                    contentWrapper.removeAll();
                    listArea.removeAll();
                    contentWrapper.add(createErrorState(UserErrors.failed("Load checkpoints", "Couldn't load checkpoints. Try again.", e)), BorderLayout.CENTER);
                    contentWrapper.revalidate();
                    contentWrapper.repaint();
                }
            }
        }.execute();
    }

    private void renderCards() {
        if (cachedData == null) return;

        contentWrapper.removeAll();
        listArea.removeAll();

        if (cachedData.snapshots == null || cachedData.snapshots.isEmpty()) {
            contentWrapper.add(createEmptyState(), BorderLayout.CENTER);
            contentWrapper.revalidate();
            contentWrapper.repaint();
            return;
        }

        List<Snapshot> filtered = cachedData.snapshots.stream()
                .filter(s -> {
                    // Scope filter
                    if ("Folder Checkpoints".equals(selectedScopeFilter) && s.isFileScope()) return false;
                    if ("File Checkpoints".equals(selectedScopeFilter) && s.isFolderScope()) return false;

                    // Text search
                    if (searchQuery.isEmpty()) return true;
                    String name = s.getName() != null ? s.getName().toLowerCase() : "";
                    String desc = s.getDescription() != null ? s.getDescription().toLowerCase() : "";
                    String fName = cachedData.folderNames.getOrDefault(s.getFolderId(), "").toLowerCase();
                    return name.contains(searchQuery) || desc.contains(searchQuery) || fName.contains(searchQuery);
                })
                .collect(Collectors.toList());

        if (filtered.isEmpty()) {
            JPanel noMatches = new JPanel(new FlowLayout(FlowLayout.CENTER, 0, 40));
            noMatches.setOpaque(false);
            JLabel lbl = new JLabel("No checkpoints match your search or filter.");
            lbl.setFont(Fonts.BODY);
            lbl.setForeground(Colors.SUBTEXT);
            noMatches.add(lbl);
            contentWrapper.add(noMatches, BorderLayout.CENTER);
        } else {
            // Section counter header
            JPanel sectionHeader = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 10));
            sectionHeader.setOpaque(false);
            sectionHeader.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
            JLabel headerLbl = new JLabel("SAVED CHECKPOINTS (" + filtered.size() + ")");
            headerLbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));
            headerLbl.setForeground(Colors.SUBTEXT);
            sectionHeader.add(headerLbl);
            listArea.add(sectionHeader);

            for (Snapshot s : filtered) {
                String folderName = cachedData.folderNames.getOrDefault(s.getFolderId(), "Repository #" + s.getFolderId());
                int fileCount = cachedData.fileCounts.getOrDefault(s.getId(), s.getTotalFiles());
                listArea.add(createCheckpointCard(s, folderName, fileCount));
                listArea.add(Box.createVerticalStrut(14));
            }
            contentWrapper.add(listArea, BorderLayout.NORTH);
        }

        contentWrapper.revalidate();
        contentWrapper.repaint();
    }

    private JPanel createLoadingState() {
        JPanel loadingWrapper = new JPanel(new GridBagLayout());
        loadingWrapper.setOpaque(false);
        loadingWrapper.setBorder(new EmptyBorder(0, 20, 0, 20));

        JPanel loadingPanel = new JPanel();
        loadingPanel.setLayout(new BoxLayout(loadingPanel, BoxLayout.Y_AXIS));
        loadingPanel.setOpaque(false);

        JLabel icon = new JLabel(FalconIcons.clock(Colors.SUBTEXT, 28));
        icon.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel label = new JLabel("Loading checkpoints...");
        label.setFont(Fonts.BODY);
        label.setForeground(Colors.SUBTEXT);
        label.setAlignmentX(Component.CENTER_ALIGNMENT);

        loadingPanel.add(icon);
        loadingPanel.add(Box.createVerticalStrut(12));
        loadingPanel.add(label);
        loadingWrapper.add(loadingPanel);
        return loadingWrapper;
    }

    private JPanel createEmptyState() {
        JPanel emptyWrapper = new JPanel(new GridBagLayout());
        emptyWrapper.setOpaque(false);
        emptyWrapper.setBorder(new EmptyBorder(0, 20, 0, 20));

        JPanel emptyState = new JPanel();
        emptyState.setLayout(new BoxLayout(emptyState, BoxLayout.Y_AXIS));
        emptyState.setOpaque(false);

        JPanel iconBadge = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color c = Colors.PRIMARY;
                g2.setColor(new Color(c.getRed(), c.getGreen(), c.getBlue(), 25));
                g2.fillOval(0, 0, getWidth(), getHeight());
                g2.dispose();
            }
        };
        iconBadge.setOpaque(false);
        iconBadge.setPreferredSize(new Dimension(64, 64));
        iconBadge.setMaximumSize(new Dimension(64, 64));
        iconBadge.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel icon = new JLabel(FalconIcons.camera(Colors.PRIMARY, 28), SwingConstants.CENTER);
        iconBadge.add(icon, BorderLayout.CENTER);

        JLabel title = new JLabel("No checkpoints yet");
        title.setFont(Fonts.TITLE.deriveFont(18f));
        title.setForeground(Colors.TEXT);
        title.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel sub2 = new JLabel("To create your first checkpoint, open the Repositories tab and click \"+ Checkpoint\" on any monitored folder.");
        sub2.setFont(Fonts.BODY);
        sub2.setForeground(Colors.SUBTEXT);
        sub2.setAlignmentX(Component.CENTER_ALIGNMENT);

        FalconButton navBtn = new FalconButton("Go to Repositories", true);
        navBtn.setPreferredSize(new Dimension(185, 36));
        navBtn.setMaximumSize(new Dimension(185, 36));
        navBtn.setAlignmentX(Component.CENTER_ALIGNMENT);
        navBtn.addActionListener(e -> {
            MainFrame mainFrame = (MainFrame) SwingUtilities.getAncestorOfClass(MainFrame.class, CheckpointsPanel.this);
            if (mainFrame != null) {
                mainFrame.selectNav("Repositories");
            }
        });

        emptyState.add(iconBadge);
        emptyState.add(Box.createVerticalStrut(18));
        emptyState.add(title);
        emptyState.add(Box.createVerticalStrut(8));
        emptyState.add(sub2);
        emptyState.add(Box.createVerticalStrut(22));
        emptyState.add(navBtn);

        emptyWrapper.add(emptyState);
        return emptyWrapper;
    }

    private JPanel createErrorState(String message) {
        JPanel errorWrapper = new JPanel(new GridBagLayout());
        errorWrapper.setOpaque(false);
        errorWrapper.setBorder(new EmptyBorder(0, 20, 0, 20));

        JPanel errorBox = new JPanel();
        errorBox.setLayout(new BoxLayout(errorBox, BoxLayout.Y_AXIS));
        errorBox.setOpaque(false);

        JLabel title = new JLabel("Unable to load checkpoints");
        title.setFont(Fonts.TITLE.deriveFont(16f));
        title.setForeground(Colors.TEXT);
        title.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel desc = new JLabel(message);
        desc.setFont(Fonts.BODY);
        desc.setForeground(Colors.SUBTEXT);
        desc.setAlignmentX(Component.CENTER_ALIGNMENT);

        FalconButton retryBtn = new FalconButton("Retry", false);
        retryBtn.setPreferredSize(new Dimension(100, 32));
        retryBtn.setAlignmentX(Component.CENTER_ALIGNMENT);
        retryBtn.addActionListener(e -> refresh());

        errorBox.add(title);
        errorBox.add(Box.createVerticalStrut(8));
        errorBox.add(desc);
        errorBox.add(Box.createVerticalStrut(16));
        errorBox.add(retryBtn);

        errorWrapper.add(errorBox);
        return errorWrapper;
    }

    private JPanel createCheckpointCard(Snapshot s, String folderName, int fileCount) {
        JPanel card = new JPanel(new BorderLayout(16, 12)) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(getBackground());
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
                g2.setColor(Colors.BORDER);
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 10, 10);
                g2.dispose();
            }
        };
        card.setOpaque(false);
        card.setBackground(Colors.CARD);
        card.setBorder(new EmptyBorder(16, 20, 16, 20));
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 160));

        card.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                card.setBackground(Colors.CARD_HOVER);
                card.repaint();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                card.setBackground(Colors.CARD);
                card.repaint();
            }
        });

        // Main Center Content
        JPanel centerPanel = new JPanel();
        centerPanel.setLayout(new BoxLayout(centerPanel, BoxLayout.Y_AXIS));
        centerPanel.setOpaque(false);

        // 1. Top row: Camera Icon + Checkpoint Name + Scope Badge + Repository Badge
        JPanel titleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        titleRow.setOpaque(false);
        titleRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel camIcon = new JLabel(FalconIcons.camera(Colors.PRIMARY, 16));
        camIcon.setBorder(new EmptyBorder(0, 0, 0, 8));

        JLabel nameLabel = new JLabel(s.getName() != null && !s.getName().isEmpty() ? s.getName() : "Checkpoint #" + s.getId());
        nameLabel.setFont(Fonts.BODY.deriveFont(Font.BOLD, 15f));
        nameLabel.setForeground(Colors.TEXT);

        // Scope Badge
        boolean isFile = s.isFileScope();
        JPanel scopeBadge = createPill(
                isFile ? FalconIcons.file(new Color(13, 148, 136), 12) : FalconIcons.folder(Colors.PRIMARY, 12),
                isFile ? "File Scope" : "Folder Scope",
                isFile ? new Color(13, 148, 136) : Colors.PRIMARY
        );

        // Repository Badge
        JPanel folderPill = createPill(
                FalconIcons.folder(Colors.PRIMARY, 12),
                folderName,
                Colors.PRIMARY
        );

        // Cloud Status Badge
        String st = s.getStatus() != null ? s.getStatus().toUpperCase() : "LOCAL";
        Color stColor = Colors.SUBTEXT;
        String stText = "Local";
        if ("SYNCED".equals(st)) {
            stColor = Colors.SUCCESS;
            stText = "Synced";
        } else if ("PENDING".equals(st)) {
            stColor = Colors.WARNING;
            stText = "Syncing";
        } else if ("FAILED".equals(st)) {
            stColor = Colors.ERROR;
            stText = "Sync Failed";
        }
        JPanel statusBadge = createPill(null, stText, stColor);

        titleRow.add(camIcon);
        titleRow.add(nameLabel);
        titleRow.add(Box.createHorizontalStrut(10));
        titleRow.add(scopeBadge);
        titleRow.add(Box.createHorizontalStrut(8));
        titleRow.add(folderPill);
        titleRow.add(Box.createHorizontalStrut(8));
        titleRow.add(statusBadge);

        centerPanel.add(titleRow);

        // 2. Middle row: Description (if provided)
        String desc = s.getDescription();
        if (desc != null && !desc.trim().isEmpty()) {
            centerPanel.add(Box.createVerticalStrut(8));
            JTextArea descLabel = new JTextArea(desc.trim());
            descLabel.setFont(Fonts.BODY.deriveFont(13f));
            descLabel.setForeground(Colors.SUBTEXT);
            descLabel.setLineWrap(true);
            descLabel.setWrapStyleWord(true);
            descLabel.setEditable(false);
            descLabel.setOpaque(false);
            descLabel.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 0));
            descLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
            centerPanel.add(descLabel);
        }

        // 3. Metadata row: File count + Creation timestamp
        centerPanel.add(Box.createVerticalStrut(10));
        JPanel metaRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 16, 0));
        metaRow.setOpaque(false);
        metaRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        // File count
        JPanel fileMeta = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        fileMeta.setOpaque(false);
        fileMeta.add(new JLabel(FalconIcons.file(Colors.SUBTEXT, 13)));
        String countStr = isFile ? "1 file captured" : (fileCount + (fileCount == 1 ? " file captured" : " files captured"));
        JLabel countLbl = new JLabel(countStr);
        countLbl.setFont(Fonts.CAPTION);
        countLbl.setForeground(Colors.SUBTEXT);
        fileMeta.add(countLbl);
        metaRow.add(fileMeta);

        // Timestamp
        JPanel timeMeta = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 0));
        timeMeta.setOpaque(false);
        timeMeta.add(new JLabel(FalconIcons.clock(Colors.SUBTEXT, 13)));
        String dateStr = s.getCreatedAt();
        if (dateStr != null && dateStr.length() > 16) {
            dateStr = dateStr.substring(0, 16);
        }
        JLabel timeLbl = new JLabel("Created " + (dateStr != null ? dateStr : ""));
        timeLbl.setFont(Fonts.CAPTION);
        timeLbl.setForeground(Colors.SUBTEXT);
        timeMeta.add(timeLbl);
        metaRow.add(timeMeta);

        centerPanel.add(metaRow);

        card.add(centerPanel, BorderLayout.CENTER);

        // 4. Action Buttons (Right)
        JPanel actionsPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        actionsPanel.setOpaque(false);

        FalconButton viewBtn = new FalconButton("Files", false);
        viewBtn.setPreferredSize(new Dimension(75, 30));
        viewBtn.setFont(Fonts.LABEL.deriveFont(12f));
        viewBtn.addActionListener(e -> showCheckpointFilesDialog(s, folderName));

        FalconButton restoreBtn = new FalconButton("Restore", true);
        restoreBtn.setPreferredSize(new Dimension(85, 30));
        restoreBtn.setFont(Fonts.LABEL.deriveFont(12f));
        restoreBtn.addActionListener(e -> showRestorePreviewDialog(s, folderName));

        FalconButton deleteBtn = new FalconButton("Delete", false);
        deleteBtn.setPreferredSize(new Dimension(75, 30));
        deleteBtn.setFont(Fonts.LABEL.deriveFont(12f));
        deleteBtn.addActionListener(e -> handleDeleteCheckpoint(s, deleteBtn));

        actionsPanel.add(viewBtn);
        actionsPanel.add(restoreBtn);
        actionsPanel.add(deleteBtn);

        // Retry Sync action for FAILED or un-synced cloud checkpoints
        if ("FAILED".equals(st) || ("LOCAL".equals(st) && isCloudConfiguredForUser())) {
            FalconButton retryBtn = new FalconButton("Retry Sync", false);
            retryBtn.setPreferredSize(new Dimension(90, 30));
            retryBtn.setFont(Fonts.LABEL.deriveFont(12f));
            retryBtn.addActionListener(e -> handleRetrySync(s, retryBtn));
            actionsPanel.add(retryBtn);
        }

        JPanel actionWrapper = new JPanel(new GridBagLayout());
        actionWrapper.setOpaque(false);
        actionWrapper.add(actionsPanel);

        card.add(actionWrapper, BorderLayout.EAST);

        return card;
    }

    private JPanel createPill(Icon icon, String text, Color baseColor) {
        JPanel pill = new JPanel(new FlowLayout(FlowLayout.LEFT, 5, 2)) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(new Color(baseColor.getRed(), baseColor.getGreen(), baseColor.getBlue(), Theme.isDark ? 35 : 22));
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 12, 12);
                g2.dispose();
            }
        };
        pill.setOpaque(false);
        pill.setBorder(new EmptyBorder(1, 6, 1, 6));
        if (icon != null) pill.add(new JLabel(icon));
        JLabel lbl = new JLabel(text);
        lbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));
        lbl.setForeground(baseColor);
        pill.add(lbl);
        return pill;
    }

    private void showCheckpointFilesDialog(Snapshot s, String folderName) {
        JDialog dialog = new JDialog((Frame) SwingUtilities.getWindowAncestor(this),
                "Checkpoint Files — " + s.getName(), true);
        dialog.setLayout(new BorderLayout());
        dialog.getContentPane().setBackground(Colors.BACKGROUND);
        dialog.setSize(560, 460);
        dialog.setLocationRelativeTo(this);

        // Header
        JPanel dHeader = new JPanel(new BorderLayout());
        dHeader.setOpaque(true);
        dHeader.setBackground(Colors.CARD);
        dHeader.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Colors.BORDER),
                new EmptyBorder(16, 24, 16, 24)
        ));

        JPanel dTitleP = new JPanel();
        dTitleP.setLayout(new BoxLayout(dTitleP, BoxLayout.Y_AXIS));
        dTitleP.setOpaque(false);

        JLabel dTitle = new JLabel(s.getName() != null ? s.getName() : "Checkpoint");
        dTitle.setFont(Fonts.TITLE.deriveFont(18f));
        dTitle.setForeground(Colors.TEXT);

        JLabel dSub = new JLabel("Scope: " + s.getScope() + " \u00B7 Repository: " + folderName + " \u00B7 " + s.getCreatedAt());
        dSub.setFont(Fonts.CAPTION);
        dSub.setForeground(Colors.SUBTEXT);

        dTitleP.add(dTitle);
        dTitleP.add(Box.createVerticalStrut(3));
        dTitleP.add(dSub);
        dHeader.add(dTitleP, BorderLayout.WEST);

        dialog.add(dHeader, BorderLayout.NORTH);

        // Content
        JPanel listContent = new JPanel();
        listContent.setLayout(new BoxLayout(listContent, BoxLayout.Y_AXIS));
        listContent.setOpaque(false);
        listContent.setBorder(new EmptyBorder(16, 24, 16, 24));

        JLabel loadingLbl = new JLabel("Loading captured files...");
        loadingLbl.setFont(Fonts.BODY);
        loadingLbl.setForeground(Colors.SUBTEXT);
        listContent.add(loadingLbl);

        JScrollPane dScroll = new JScrollPane(listContent);
        dScroll.setOpaque(false);
        dScroll.getViewport().setOpaque(false);
        dScroll.setBorder(null);
        dialog.add(dScroll, BorderLayout.CENTER);

        // Footer
        JPanel dFooter = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 12));
        dFooter.setOpaque(true);
        dFooter.setBackground(Colors.CARD);
        dFooter.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Colors.BORDER));

        FalconButton closeBtn = new FalconButton("Close", false);
        closeBtn.setPreferredSize(new Dimension(85, 32));
        closeBtn.addActionListener(e -> dialog.dispose());
        dFooter.add(closeBtn);
        dialog.add(dFooter, BorderLayout.SOUTH);

        new SwingWorker<List<SnapshotItem>, Void>() {
            @Override
            protected List<SnapshotItem> doInBackground() {
                return snapshotService.getSnapshotItems(s.getId(), userId);
            }

            @Override
            protected void done() {
                try {
                    List<SnapshotItem> items = get();
                    listContent.removeAll();
                    if (items == null || items.isEmpty()) {
                        // Fallback to legacy backup query
                        List<Backup> backups = snapshotService.getSnapshotFiles(s.getId(), userId);
                        if (backups.isEmpty()) {
                            JLabel noneLbl = new JLabel("No files found in this checkpoint.");
                            noneLbl.setFont(Fonts.BODY);
                            noneLbl.setForeground(Colors.SUBTEXT);
                            listContent.add(noneLbl);
                        } else {
                            for (Backup b : backups) {
                                listContent.add(createFileRow(b.getFileName(), b.getOriginalPath(), 0L, ""));
                            }
                        }
                    } else {
                        for (SnapshotItem it : items) {
                            String hashPreview = it.getContentHash() != null && it.getContentHash().length() >= 8
                                    ? it.getContentHash().substring(0, 8) : "";
                            listContent.add(createFileRow(it.getRelativePath(), it.getOriginalPath(), it.getFileSize(), hashPreview));
                        }
                    }
                    listContent.revalidate();
                    listContent.repaint();
                } catch (Exception ex) {
                    listContent.removeAll();
                    JLabel errLbl = new JLabel(UserErrors.failed("Load checkpoint files", "Couldn't load these files. Try again.", ex));
                    errLbl.setFont(Fonts.BODY);
                    errLbl.setForeground(Colors.ERROR);
                    listContent.add(errLbl);
                    listContent.revalidate();
                    listContent.repaint();
                }
            }
        }.execute();

        dialog.setVisible(true);
    }

    private JPanel createFileRow(String relPath, String fullPath, long sizeBytes, String hashPreview) {
        JPanel fileRow = new JPanel(new BorderLayout(12, 0));
        fileRow.setOpaque(false);
        fileRow.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Colors.BORDER_SUBTLE),
                new EmptyBorder(8, 0, 8, 0)
        ));
        fileRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));

        JPanel left = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        left.setOpaque(false);
        left.add(new JLabel(FalconIcons.file(Colors.SUBTEXT, 14)));

        JLabel fn = new JLabel(relPath);
        fn.setFont(Fonts.BODY.deriveFont(Font.BOLD, 13f));
        fn.setForeground(Colors.TEXT);
        left.add(fn);

        if (!hashPreview.isEmpty()) {
            JLabel hLbl = new JLabel("#" + hashPreview);
            hLbl.setFont(Fonts.CAPTION);
            hLbl.setForeground(Colors.SUBTEXT);
            left.add(hLbl);
        }

        fileRow.add(left, BorderLayout.WEST);

        String sizeStr = MyFilesPanel.formatFileSize(sizeBytes);
        JLabel sLbl = new JLabel(sizeStr);
        sLbl.setFont(Fonts.CAPTION);
        sLbl.setForeground(Colors.SUBTEXT);
        fileRow.add(sLbl, BorderLayout.EAST);

        return fileRow;
    }

    // ─────────────────────────────────────────────────────────────
    //  Interactive Restore Preview Dialog
    // ─────────────────────────────────────────────────────────────

    private void showRestorePreviewDialog(Snapshot s, String folderName) {
        JDialog dialog = new JDialog((Frame) SwingUtilities.getWindowAncestor(this),
                "Restore Checkpoint — " + s.getName(), true);
        dialog.setLayout(new BorderLayout());
        dialog.getContentPane().setBackground(Colors.BACKGROUND);
        dialog.setSize(620, 560);
        dialog.setLocationRelativeTo(this);

        // Header
        JPanel dHeader = new JPanel(new BorderLayout());
        dHeader.setOpaque(true);
        dHeader.setBackground(Colors.CARD);
        dHeader.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Colors.BORDER),
                new EmptyBorder(16, 24, 16, 24)
        ));

        JPanel dTitleP = new JPanel();
        dTitleP.setLayout(new BoxLayout(dTitleP, BoxLayout.Y_AXIS));
        dTitleP.setOpaque(false);

        JLabel dTitle = new JLabel("Restore Checkpoint: " + s.getName());
        dTitle.setFont(Fonts.TITLE.deriveFont(18f));
        dTitle.setForeground(Colors.TEXT);

        JLabel dSub = new JLabel("Repository: " + folderName + " \u00B7 Created: " + s.getCreatedAt());
        dSub.setFont(Fonts.CAPTION);
        dSub.setForeground(Colors.SUBTEXT);

        dTitleP.add(dTitle);
        dTitleP.add(Box.createVerticalStrut(3));
        dTitleP.add(dSub);
        dHeader.add(dTitleP, BorderLayout.WEST);

        dialog.add(dHeader, BorderLayout.NORTH);

        // Center: Mode selection + Summary + Files List
        JPanel body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setOpaque(false);
        body.setBorder(new EmptyBorder(16, 24, 16, 24));

        // Mode Selection Panel
        JPanel modeBox = new JPanel();
        modeBox.setLayout(new BoxLayout(modeBox, BoxLayout.Y_AXIS));
        modeBox.setOpaque(true);
        modeBox.setBackground(Colors.ELEVATED);
        modeBox.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Colors.BORDER, 1, true),
                new EmptyBorder(12, 16, 12, 16)
        ));

        JLabel modeTitle = new JLabel("Restore Mode:");
        modeTitle.setFont(Fonts.LABEL.deriveFont(Font.BOLD));
        modeTitle.setForeground(Colors.TEXT);
        modeBox.add(modeTitle);
        modeBox.add(Box.createVerticalStrut(6));

        JRadioButton exactRadio = new JRadioButton("Exact Restore (Default) — Restores saved items and removes uncaptured files created later in this scope");
        JRadioButton savedOnlyRadio = new JRadioButton("Restore Saved Items Only — Restores saved items and leaves later-created files untouched");
        exactRadio.setFont(Fonts.BODY.deriveFont(12f));
        exactRadio.setForeground(Colors.TEXT);
        exactRadio.setOpaque(false);
        savedOnlyRadio.setFont(Fonts.BODY.deriveFont(12f));
        savedOnlyRadio.setForeground(Colors.TEXT);
        savedOnlyRadio.setOpaque(false);

        ButtonGroup group = new ButtonGroup();
        group.add(exactRadio);
        group.add(savedOnlyRadio);
        exactRadio.setSelected(true);

        modeBox.add(exactRadio);
        modeBox.add(Box.createVerticalStrut(4));
        modeBox.add(savedOnlyRadio);

        if (s.isFileScope()) {
            exactRadio.setEnabled(false);
            savedOnlyRadio.setSelected(true);
            savedOnlyRadio.setText("Restore single file to its checkpointed contents");
        }

        body.add(modeBox);
        body.add(Box.createVerticalStrut(14));

        // Summary Card
        JPanel summaryBox = new JPanel(new GridLayout(1, 4, 10, 0));
        summaryBox.setOpaque(false);
        summaryBox.setMaximumSize(new Dimension(Integer.MAX_VALUE, 50));

        JLabel replaceLbl = createSummaryBadge("Replace: ...", Colors.PRIMARY);
        JLabel addLbl = createSummaryBadge("Add: ...", Colors.SUCCESS);
        JLabel deleteLbl = createSummaryBadge("Remove: ...", Colors.ERROR);
        JLabel unchangedLbl = createSummaryBadge("Unchanged: ...", Colors.SUBTEXT);

        summaryBox.add(replaceLbl);
        summaryBox.add(addLbl);
        summaryBox.add(deleteLbl);
        summaryBox.add(unchangedLbl);
        body.add(summaryBox);
        body.add(Box.createVerticalStrut(14));

        // Changes list
        JLabel changesHeader = new JLabel("CHANGES PREVIEW");
        changesHeader.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));
        changesHeader.setForeground(Colors.SUBTEXT);
        body.add(changesHeader);
        body.add(Box.createVerticalStrut(6));

        JPanel changesList = new JPanel();
        changesList.setLayout(new BoxLayout(changesList, BoxLayout.Y_AXIS));
        changesList.setOpaque(false);

        JScrollPane changesScroll = new JScrollPane(changesList);
        changesScroll.setOpaque(false);
        changesScroll.getViewport().setOpaque(false);
        changesScroll.setBorder(new LineBorder(Colors.BORDER, 1, true));
        changesScroll.setPreferredSize(new Dimension(0, 160));
        body.add(changesScroll);
        body.add(Box.createVerticalStrut(12));

        // Destructive warning & confirmation
        JPanel warningPanel = new JPanel(new BorderLayout(8, 0));
        warningPanel.setOpaque(true);
        warningPanel.setBackground(Colors.ERROR_BG);
        warningPanel.setBorder(BorderFactory.createCompoundBorder(
                new LineBorder(Colors.ERROR_BORDER, 1, true),
                new EmptyBorder(8, 12, 8, 12)
        ));
        warningPanel.setVisible(false);

        JCheckBox confirmCheckbox = new JCheckBox("I understand that uncaptured items created later will be permanently deleted.");
        confirmCheckbox.setFont(Fonts.CAPTION.deriveFont(Font.BOLD));
        confirmCheckbox.setForeground(Colors.ERROR);
        confirmCheckbox.setOpaque(false);
        warningPanel.add(confirmCheckbox, BorderLayout.CENTER);
        body.add(warningPanel);

        dialog.add(body, BorderLayout.CENTER);

        // Footer buttons
        JPanel dFooter = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 12));
        dFooter.setOpaque(true);
        dFooter.setBackground(Colors.CARD);
        dFooter.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Colors.BORDER));

        FalconButton cancelBtn = new FalconButton("Cancel", false);
        cancelBtn.setPreferredSize(new Dimension(85, 32));
        cancelBtn.addActionListener(e -> dialog.dispose());

        FalconButton confirmBtn = new FalconButton("Confirm Restore", true);
        confirmBtn.setPreferredSize(new Dimension(140, 32));

        dFooter.add(cancelBtn);
        dFooter.add(confirmBtn);
        dialog.add(dFooter, BorderLayout.SOUTH);

        // Plan computation worker
        Runnable updatePlan = () -> {
            SnapshotService.RestoreMode mode = exactRadio.isSelected()
                    ? SnapshotService.RestoreMode.EXACT : SnapshotService.RestoreMode.SAVED_ONLY;

            SnapshotService.RestorePlan plan = snapshotService.previewRestore(s, mode);

            replaceLbl.setText("Replace: " + plan.getToReplace().size());
            addLbl.setText("Add: " + plan.getToAdd().size());
            deleteLbl.setText("Remove: " + plan.getToDelete().size());
            unchangedLbl.setText("Unchanged: " + plan.getUnchanged().size());

            changesList.removeAll();
            if (plan.getToReplace().isEmpty() && plan.getToAdd().isEmpty() && plan.getToDelete().isEmpty()) {
                JLabel noChg = new JLabel(" All files match checkpoint. No changes required.");
                noChg.setFont(Fonts.BODY);
                noChg.setForeground(Colors.SUBTEXT);
                changesList.add(noChg);
            } else {
                for (SnapshotItem it : plan.getToReplace()) {
                    changesList.add(createChangeItemRow("[REPLACE]", it.getRelativePath(), Colors.PRIMARY));
                }
                for (SnapshotItem it : plan.getToAdd()) {
                    changesList.add(createChangeItemRow("[ADD]", it.getRelativePath(), new Color(22, 163, 74)));
                }
                for (Path p : plan.getToDelete()) {
                    String rel = plan.getScopeRoot() != null ? plan.getScopeRoot().relativize(p).toString() : p.getFileName().toString();
                    changesList.add(createChangeItemRow("[REMOVE]", rel, new Color(220, 38, 38)));
                }
            }
            changesList.revalidate();
            changesList.repaint();

            boolean hasDeletions = !plan.getToDelete().isEmpty();
            warningPanel.setVisible(hasDeletions);
            if (hasDeletions) {
                confirmBtn.setEnabled(confirmCheckbox.isSelected());
            } else {
                confirmBtn.setEnabled(true);
            }
        };

        exactRadio.addActionListener(e -> updatePlan.run());
        savedOnlyRadio.addActionListener(e -> updatePlan.run());
        confirmCheckbox.addActionListener(e -> {
            confirmBtn.setEnabled(confirmCheckbox.isSelected() || !warningPanel.isVisible());
        });

        confirmBtn.addActionListener(e -> {
            SnapshotService.RestoreMode mode = exactRadio.isSelected()
                    ? SnapshotService.RestoreMode.EXACT : SnapshotService.RestoreMode.SAVED_ONLY;

            confirmBtn.setEnabled(false);
            confirmBtn.setText("Restoring...");
            cancelBtn.setEnabled(false);

            new SwingWorker<SnapshotService.RestoreResult, Void>() {
                @Override
                protected SnapshotService.RestoreResult doInBackground() {
                    return snapshotService.restoreCheckpoint(
                            s,
                            mode,
                            backupService.getFolderMonitorService(),
                            backupService
                    );
                }

                @Override
                protected void done() {
                    dialog.dispose();
                    try {
                        SnapshotService.RestoreResult res = get();
                        if (res.isSuccess()) {
                            JOptionPane.showMessageDialog(CheckpointsPanel.this,
                                    "Checkpoint \"" + s.getName() + "\" restored successfully.\n\n" +
                                    "Files replaced: " + res.getReplacedCount() + "\n" +
                                    "Files added: " + res.getAddedCount() + "\n" +
                                    "Items removed: " + res.getDeletedCount(),
                                    "Restore Complete",
                                    JOptionPane.INFORMATION_MESSAGE);
                            notifyDataChanged();
                        } else {
                            JOptionPane.showMessageDialog(CheckpointsPanel.this,
                                    "Couldn't restore the checkpoint. Your files were kept.",
                                    "Restore Failed",
                                    JOptionPane.ERROR_MESSAGE);
                        }
                    } catch (Exception ex) {
                        JOptionPane.showMessageDialog(CheckpointsPanel.this,
                                UserErrors.failed("Restore checkpoint", "Couldn't restore the checkpoint. Try again.", ex),
                                "Restore Error",
                                JOptionPane.ERROR_MESSAGE);
                    }
                }
            }.execute();
        });

        updatePlan.run();
        dialog.setVisible(true);
    }

    private JLabel createSummaryBadge(String text, Color color) {
        JLabel lbl = new JLabel(text, SwingConstants.CENTER);
        lbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 12f));
        lbl.setForeground(color);
        lbl.setOpaque(true);
        lbl.setBackground(Colors.ELEVATED);
        lbl.setBorder(new LineBorder(Colors.BORDER, 1, true));
        return lbl;
    }

    private JPanel createChangeItemRow(String tag, String path, Color tagColor) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        row.setOpaque(false);
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));

        JLabel tagLbl = new JLabel(tag);
        tagLbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 10f));
        tagLbl.setForeground(tagColor);

        JLabel pathLbl = new JLabel(path);
        pathLbl.setFont(Fonts.BODY.deriveFont(12f));
        pathLbl.setForeground(Colors.TEXT);

        row.add(tagLbl);
        row.add(pathLbl);
        return row;
    }

    private boolean isCloudConfiguredForUser() {
        try {
            String uid = com.falcon.services.SessionManager.getSupabaseUserId();
            if (uid != null && !uid.isBlank()) return true;
            com.falcon.models.User u = new com.falcon.services.UserService().findById(userId);
            if (u != null && u.getSupabaseUserId() != null && !u.getSupabaseUserId().isBlank()) {
                return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    private void handleRetrySync(Snapshot s, FalconButton retryBtn) {
        retryBtn.setEnabled(false);
        retryBtn.setText("Syncing...");
        new SwingWorker<Boolean, Void>() {
            @Override
            protected Boolean doInBackground() {
                return snapshotService.retryCloudSync(s.getId(), userId);
            }

            @Override
            protected void done() {
                try {
                    boolean success = get();
                    refresh();
                    notifyDataChanged();
                    if (!success) {
                        JOptionPane.showMessageDialog(CheckpointsPanel.this,
                                "Cloud sync could not be completed. Check your internet connection or cloud storage configuration.",
                                "Sync Incomplete",
                                JOptionPane.WARNING_MESSAGE);
                    }
                } catch (Exception ex) {
                    refresh();
                }
            }
        }.execute();
    }

    // ─────────────────────────────────────────────────────────────
    //  Checkpoint Creation from Checkpoints Tab
    // ─────────────────────────────────────────────────────────────

    private void showCreateCheckpointDialog() {
        List<Folder> folders = folderService.getFoldersForUser(userId);
        if (folders.isEmpty()) {
            JOptionPane.showMessageDialog(this,
                    "No monitored repositories found. Please add a repository first in the Repositories tab.",
                    "No Repositories",
                    JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        JDialog dialog = new JDialog((Frame) SwingUtilities.getWindowAncestor(this), "Create Checkpoint", true);
        dialog.setLayout(new BorderLayout());
        dialog.setSize(540, 540);
        dialog.setLocationRelativeTo(this);
        dialog.getContentPane().setBackground(Colors.BACKGROUND);

        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(true);
        header.setBackground(Colors.CARD);
        header.setBorder(new EmptyBorder(20, 28, 16, 28));
        JLabel title = new JLabel("Create Checkpoint");
        title.setFont(Fonts.TITLE.deriveFont(20f));
        title.setForeground(Colors.TEXT);
        header.add(title, BorderLayout.WEST);
        dialog.add(header, BorderLayout.NORTH);

        JPanel form = new JPanel();
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.setOpaque(false);
        form.setBorder(new EmptyBorder(16, 28, 16, 28));

        // Repository selection
        JLabel repoLbl = new JLabel("Repository");
        repoLbl.setFont(Fonts.LABEL);
        repoLbl.setForeground(Colors.TEXT);
        JComboBox<FolderItem> repoCombo = new JComboBox<>();
        repoCombo.setFont(Fonts.BODY);
        repoCombo.setBackground(Colors.INPUT_BG);
        repoCombo.setForeground(Colors.TEXT);
        for (Folder f : folders) {
            repoCombo.addItem(new FolderItem(f));
        }
        form.add(repoLbl);
        form.add(Box.createVerticalStrut(6));
        form.add(repoCombo);
        form.add(Box.createVerticalStrut(12));

        // Scope selection
        JLabel scopeLbl = new JLabel("Scope");
        scopeLbl.setFont(Fonts.LABEL);
        scopeLbl.setForeground(Colors.TEXT);
        JRadioButton folderRadio = new JRadioButton("Folder / Project (Full directory state)", true);
        JRadioButton fileRadio = new JRadioButton("File (Single file)", false);
        folderRadio.setFont(Fonts.BODY);
        folderRadio.setForeground(Colors.TEXT);
        folderRadio.setOpaque(false);
        fileRadio.setFont(Fonts.BODY);
        fileRadio.setForeground(Colors.TEXT);
        fileRadio.setOpaque(false);
        ButtonGroup scopeGroup = new ButtonGroup();
        scopeGroup.add(folderRadio);
        scopeGroup.add(fileRadio);

        form.add(scopeLbl);
        form.add(Box.createVerticalStrut(4));
        form.add(folderRadio);
        form.add(fileRadio);

        // Optional File chooser panel when File scope is active
        JPanel fileSelectPanel = new JPanel(new BorderLayout(8, 0));
        fileSelectPanel.setOpaque(false);
        fileSelectPanel.setVisible(false);
        FalconTextField filePathField = new FalconTextField("Select a file from repository");
        filePathField.setEditable(false);
        FalconButton browseBtn = new FalconButton("Browse...", false);
        browseBtn.setPreferredSize(new Dimension(85, 36));
        browseBtn.addActionListener(e -> {
            FolderItem sel = (FolderItem) repoCombo.getSelectedItem();
            if (sel != null && sel.folder != null && sel.folder.getFolderPath() != null) {
                JFileChooser chooser = new JFileChooser(sel.folder.getFolderPath());
                chooser.setFileSelectionMode(JFileChooser.FILES_ONLY);
                int res = chooser.showOpenDialog(dialog);
                if (res == JFileChooser.APPROVE_OPTION) {
                    filePathField.setText(chooser.getSelectedFile().getAbsolutePath());
                }
            }
        });
        fileSelectPanel.add(filePathField, BorderLayout.CENTER);
        fileSelectPanel.add(browseBtn, BorderLayout.EAST);

        folderRadio.addActionListener(e -> {
            fileSelectPanel.setVisible(false);
            dialog.revalidate();
            dialog.repaint();
        });
        fileRadio.addActionListener(e -> {
            fileSelectPanel.setVisible(true);
            dialog.revalidate();
            dialog.repaint();
        });

        form.add(Box.createVerticalStrut(6));
        form.add(fileSelectPanel);
        form.add(Box.createVerticalStrut(12));

        // Name
        JLabel nameLbl = new JLabel("Checkpoint Name *");
        nameLbl.setFont(Fonts.LABEL);
        nameLbl.setForeground(Colors.TEXT);
        FalconTextField nameField = new FalconTextField("e.g. DB added, Milestone 1");
        form.add(nameLbl);
        form.add(Box.createVerticalStrut(6));
        form.add(nameField);
        form.add(Box.createVerticalStrut(12));

        // Description - Improved multiline text area with generous internal padding & height
        JLabel descLbl = new JLabel("Description (optional)");
        descLbl.setFont(Fonts.LABEL);
        descLbl.setForeground(Colors.TEXT);

        JTextArea descArea = new JTextArea();
        descArea.setFont(Fonts.BODY);
        descArea.setForeground(Colors.TEXT);
        descArea.setBackground(Colors.INPUT_BG);
        descArea.setCaretColor(Colors.PRIMARY);
        descArea.setLineWrap(true);
        descArea.setWrapStyleWord(true);
        descArea.setMargin(new Insets(10, 14, 10, 14));

        JScrollPane descScroll = new JScrollPane(descArea);
        descScroll.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(Colors.BORDER, 1, true),
            BorderFactory.createEmptyBorder()
        ));
        descScroll.setPreferredSize(new Dimension(0, 85));
        descScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, 85));

        descArea.addFocusListener(new java.awt.event.FocusAdapter() {
            public void focusGained(java.awt.event.FocusEvent e) {
                descScroll.setBorder(BorderFactory.createCompoundBorder(
                    new LineBorder(Colors.PRIMARY, 1, true),
                    BorderFactory.createEmptyBorder()
                ));
            }
            public void focusLost(java.awt.event.FocusEvent e) {
                descScroll.setBorder(BorderFactory.createCompoundBorder(
                    new LineBorder(Colors.BORDER, 1, true),
                    BorderFactory.createEmptyBorder()
                ));
            }
        });

        form.add(descLbl);
        form.add(Box.createVerticalStrut(6));
        form.add(descScroll);

        dialog.add(form, BorderLayout.CENTER);

        // Footer
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 12));
        footer.setOpaque(true);
        footer.setBackground(Colors.CARD);
        footer.setBorder(BorderFactory.createMatteBorder(1, 0, 0, 0, Colors.BORDER));

        FalconButton cancelBtn = new FalconButton("Cancel", false);
        cancelBtn.setPreferredSize(new Dimension(85, 32));
        cancelBtn.addActionListener(e -> dialog.dispose());

        FalconButton createBtn = new FalconButton("Create", true);
        createBtn.setPreferredSize(new Dimension(95, 32));
        createBtn.addActionListener(e -> {
            String cpName = nameField.getText().trim();
            if (cpName.isEmpty()) {
                JOptionPane.showMessageDialog(dialog, "Please enter a checkpoint name.", "Validation Error", JOptionPane.WARNING_MESSAGE);
                nameField.requestFocus();
                return;
            }

            FolderItem selected = (FolderItem) repoCombo.getSelectedItem();
            if (selected == null) return;
            Folder f = selected.folder;

            boolean isFileScope = fileRadio.isSelected();
            String chosenFilePath = filePathField.getText().trim();
            if (isFileScope && (chosenFilePath.isEmpty() || chosenFilePath.equals("Select a file from repository"))) {
                JOptionPane.showMessageDialog(dialog, "Please browse and select a file to checkpoint.", "Validation Error", JOptionPane.WARNING_MESSAGE);
                return;
            }

            createBtn.setEnabled(false);
            createBtn.setText("Creating...");

            new SwingWorker<Snapshot, Void>() {
                @Override
                protected Snapshot doInBackground() throws Exception {
                    String descText = descArea.getText().trim();
                    if (isFileScope) {
                        return snapshotService.createFileCheckpoint(
                                userId,
                                f.getId(),
                                Paths.get(chosenFilePath),
                                cpName,
                                descText
                        );
                    } else {
                        Path fPath = Paths.get(f.getFolderPath());
                        return snapshotService.createFolderCheckpoint(
                                userId,
                                f.getId(),
                                fPath,
                                cpName,
                                descText
                        );
                    }
                }

                @Override
                protected void done() {
                    dialog.dispose();
                    try {
                        Snapshot created = get();
                        if (created != null) {
                            refresh();
                            notifyDataChanged();
                        } else {
                            JOptionPane.showMessageDialog(CheckpointsPanel.this,
                                    "Failed to create checkpoint. A checkpoint with this name may already exist in this repository.",
                                    "Create Failed",
                                    JOptionPane.ERROR_MESSAGE);
                        }
                    } catch (Exception ex) {
                        String message = ex.getCause() instanceof com.falcon.exceptions.LimitExceededException
                                ? UserErrors.CHECKPOINT_LIMIT : "Couldn't create the checkpoint. Try again.";
                        JOptionPane.showMessageDialog(CheckpointsPanel.this,
                                UserErrors.failed("Create checkpoint", message, ex),
                                "Error",
                                JOptionPane.ERROR_MESSAGE);
                    }
                }
            }.execute();
        });

        footer.add(cancelBtn);
        footer.add(createBtn);
        dialog.add(footer, BorderLayout.SOUTH);

        dialog.setVisible(true);
    }

    private static class FolderItem {
        final Folder folder;
        FolderItem(Folder f) { this.folder = f; }
        @Override
        public String toString() {
            return folder.getFolderName() + " (" + folder.getFolderPath() + ")";
        }
    }

    private void handleDeleteCheckpoint(Snapshot s, FalconButton deleteBtn) {
        int confirm = JOptionPane.showConfirmDialog(this,
                "Are you sure you want to delete checkpoint \"" + s.getName() + "\"?\n\n" +
                "Live workspace files and automatic file version history will NOT be deleted.",
                "Delete Checkpoint",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE);

        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }

        deleteBtn.setEnabled(false);

        new SwingWorker<Boolean, Void>() {
            @Override
            protected Boolean doInBackground() {
                return snapshotService.deleteSnapshot(s.getId(), userId);
            }

            @Override
            protected void done() {
                deleteBtn.setEnabled(true);
                try {
                    if (get()) {
                        refresh();
                        notifyDataChanged();
                    } else {
                        JOptionPane.showMessageDialog(CheckpointsPanel.this,
                                "Failed to delete checkpoint.",
                                "Error",
                                JOptionPane.ERROR_MESSAGE);
                    }
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(CheckpointsPanel.this,
                            UserErrors.failed("Delete checkpoint", "Couldn't delete the checkpoint. Try again.", ex),
                            "Error",
                            JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private static class CheckpointData {
        final List<Snapshot> snapshots;
        final Map<Integer, String> folderNames;
        final Map<Integer, Integer> fileCounts;

        CheckpointData(List<Snapshot> snapshots, Map<Integer, String> folderNames, Map<Integer, Integer> fileCounts) {
            this.snapshots = snapshots;
            this.folderNames = folderNames;
            this.fileCounts = fileCounts;
        }
    }

    static class ScrollableContainer extends JPanel implements Scrollable {
        public ScrollableContainer(LayoutManager layout) {
            super(layout);
        }

        @Override
        public Dimension getPreferredScrollableViewportSize() {
            return getPreferredSize();
        }

        @Override
        public int getScrollableUnitIncrement(Rectangle visibleRect, int orientation, int direction) {
            return 16;
        }

        @Override
        public int getScrollableBlockIncrement(Rectangle visibleRect, int orientation, int direction) {
            return 64;
        }

        @Override
        public boolean getScrollableTracksViewportWidth() {
            return true;
        }

        @Override
        public boolean getScrollableTracksViewportHeight() {
            return getParent() != null && getParent().getHeight() > getPreferredSize().height;
        }
    }
}
