package com.falcon.ui.workspace;

import com.falcon.app.FailureLog;

import com.falcon.ui.UserErrors;

import com.falcon.app.AppPaths;
import com.falcon.components.buttons.FalconButton;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import com.falcon.components.inputs.FalconTextField;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.models.Snapshot;
import com.falcon.services.BackupCatalogService;
import com.falcon.services.BackupService;
import com.falcon.services.FolderService;
import com.falcon.services.SnapshotService;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;
import com.falcon.utils.FalconIcons;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.LineBorder;
import javax.swing.border.MatteBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class MyFilesPanel extends JPanel {

    private final BackupService backupService;
    private final FolderService folderService;
    private final SnapshotService snapshotService;
    private final int userId;

    private CardLayout cardLayout;
    private JPanel contentArea;

    private JPanel listPanel;
    private JPanel listContent;

    private JPanel versionPanel;
    private JPanel versionContent;
    private JLabel versionHeaderTitle;
    private JLabel versionHeaderContext;
    private JLabel versionHeaderSubtitle;

    private JPanel snapshotDetailPanel;
    private JPanel snapshotDetailContent;
    private JLabel snapshotHeaderTitle;
    private JLabel snapshotHeaderContext;
    private JLabel snapshotHeaderSubtitle;
    private FalconButton restoreSnapshotBtn;
    private FalconButton deleteSnapshotBtn;
    private Snapshot currentSnapshot;
    private String currentVersionFileName;
    private String currentVersionFolderName;
    private java.util.List<Backup> currentFileBackups;

    private boolean historicalExpanded = true;

    private java.util.Map<Integer, Boolean> folderExpandedState = new java.util.HashMap<>();
    private java.util.Map<String, Boolean> subfolderExpandedState = new java.util.HashMap<>();
    private java.util.List<Folder> cachedFolders;
    private java.util.List<Backup> cachedBackups;
    private java.util.List<Snapshot> cachedSnapshots;
    private Runnable onCheckpointCreated;

    public void setOnCheckpointCreated(Runnable onCheckpointCreated) {
        this.onCheckpointCreated = onCheckpointCreated;
    }

    public MyFilesPanel(BackupService backupService, int userId) {
        this(backupService, new SnapshotService(), userId);
    }

    public MyFilesPanel(BackupService backupService, SnapshotService snapshotService, int userId) {
        this.backupService = backupService;
        this.folderService = new FolderService();
        this.snapshotService = snapshotService;
        this.userId = userId;

        setBackground(Colors.BACKGROUND);
        setLayout(new BorderLayout());
        setBorder(new EmptyBorder(0, 0, 0, 0));

        cardLayout = new CardLayout();
        contentArea = new JPanel(cardLayout);
        contentArea.setOpaque(false);

        setupListPanel();
        setupVersionPanel();
        setupSnapshotDetailPanel();

        contentArea.add(listPanel, "LIST");
        contentArea.add(versionPanel, "VERSIONS");
        contentArea.add(snapshotDetailPanel, "SNAPSHOT_DETAILS");

        add(contentArea, BorderLayout.CENTER);

        loadFiles();
    }

    public void refresh() {
        cardLayout.show(contentArea, "LIST");
        loadFiles();
    }

    // ==========================================
    // UI SETUP METHODS (DASHBOARD)
    // ==========================================

    private void setupListPanel() {
        listPanel = new JPanel(new BorderLayout());
        listPanel.setOpaque(false);

        listContent = new JPanel();
        listContent.setLayout(new BoxLayout(listContent, BoxLayout.Y_AXIS));
        listContent.setOpaque(false);
        listContent.setBorder(new EmptyBorder(24, 0, 32, 0));

        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.add(listContent, BorderLayout.NORTH);

        JScrollPane scrollPane = new JScrollPane(wrapper);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        scrollPane.setOpaque(false);
        scrollPane.getViewport().setOpaque(false);
        scrollPane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        scrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.getVerticalScrollBar().setUnitIncrement(20);

        listPanel.add(scrollPane, BorderLayout.CENTER);
    }

    private void rerenderCachedOrRefresh() {
        if (cachedFolders != null && cachedBackups != null && cachedSnapshots != null) {
            renderFileList(cachedFolders, cachedBackups, cachedSnapshots);
        } else {
            refresh();
        }
    }

    private void renderFileList(List<Folder> folders, List<Backup> backups, List<Snapshot> snapshots) {
        this.cachedFolders = folders;
        this.cachedBackups = backups;
        this.cachedSnapshots = snapshots;

        listContent.removeAll();
        if (folders.isEmpty() && backups.isEmpty() && cloudOnlyVersions.isEmpty()) {
            listContent.add(createGlobalEmptyState());
            listContent.revalidate();
            listContent.repaint();
            return;
        }

        Map<Integer, Folder> folderMap = new LinkedHashMap<>();
        for (Folder f : folders) folderMap.put(f.getId(), f);

        Map<Integer, Map<String, List<Backup>>> groupedFiles = new LinkedHashMap<>();
        for (Backup b : backups) {
            int fid = folderMap.containsKey(b.getFolderId()) ? b.getFolderId() : -1;
            groupedFiles.computeIfAbsent(fid, k -> new LinkedHashMap<>())
                        .computeIfAbsent(b.getOriginalPath(), k -> new ArrayList<>())
                        .add(b);
        }

        Map<Integer, List<Snapshot>> groupedSnapshots = new LinkedHashMap<>();
        for (Snapshot s : snapshots) {
            int fid = folderMap.containsKey(s.getFolderId()) ? s.getFolderId() : -1;
            groupedSnapshots.computeIfAbsent(fid, k -> new ArrayList<>()).add(s);
        }

        for (Integer fid : groupedSnapshots.keySet()) {
            groupedFiles.computeIfAbsent(fid, k -> new LinkedHashMap<>());
        }

        Map<String, List<Backup>> historicalFiles = groupedFiles.remove(-1);

        for (Map.Entry<Integer, Map<String, List<Backup>>> folderEntry : groupedFiles.entrySet()) {
            int fId = folderEntry.getKey();
            Folder folder = folderMap.get(fId);
            String folderName = folder != null ? folder.getFolderName() : "Unknown Repository";
            Map<String, List<Backup>> files = folderEntry.getValue();
            List<Snapshot> folderSnapshots = groupedSnapshots.getOrDefault(fId, new ArrayList<>());
            
            listContent.add(renderActiveDashboard(folder, folderName, files, folderSnapshots));
        }

        if (historicalFiles != null || groupedSnapshots.containsKey(-1)) {
            boolean isPremium = false;
            try {
                com.falcon.models.User user = new com.falcon.services.UserService().findById(userId);
                if (user != null) isPremium = user.isPremium();
            } catch (Exception e) {}
            
            int maxPrev = com.falcon.models.PlanLimits.getMaxPreviouslyMonitored(isPremium);
            Map<String, List<Backup>> hFiles = historicalFiles != null ? historicalFiles : new LinkedHashMap<>();
            if (hFiles.size() > maxPrev) {
                Map<String, List<Backup>> limited = new LinkedHashMap<>();
                int c = 0;
                for (Map.Entry<String, List<Backup>> entry : hFiles.entrySet()) {
                    if (c++ >= maxPrev) break;
                    limited.put(entry.getKey(), entry.getValue());
                }
                hFiles = limited;
            }
            List<Snapshot> hSnapshots = groupedSnapshots.getOrDefault(-1, new ArrayList<>());
            listContent.add(renderHistoricalDashboard("Previously monitored", hFiles, hSnapshots));
        }
        renderCloudBackups();
        listContent.revalidate();
        listContent.repaint();
    }

    private List<BackupCatalogService.Version> cloudOnlyVersions = List.of();

    private void renderCloudBackups() {
        Map<String, JPanel> repositories = new LinkedHashMap<>();
        for (var version : cloudOnlyVersions) {
            JPanel repository = repositories.computeIfAbsent(version.repositoryKey(), key -> {
                JPanel card = new JPanel();
                card.setOpaque(false);
                card.setAlignmentX(Component.LEFT_ALIGNMENT);
                card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
                JLabel name = new JLabel(version.repositoryName() + " (Cloud)");
                name.setFont(Fonts.HEADING);
                name.setForeground(Colors.TEXT);
                card.add(name);
                listContent.add(card);
                return card;
            });
            JPanel row = new JPanel(new BorderLayout(12, 0));
            row.setOpaque(false);
            String label = version.label() == null || version.label().isBlank() ? "" : "  " + version.label();
            String pinned = version.pinned() ? "  (Pinned)" : "";
            JLabel name = new JLabel("Version " + version.version() + "  " + version.relativePath() + label + pinned);
            name.setFont(Fonts.BODY);
            name.setForeground(Colors.TEXT);
            row.add(name, BorderLayout.CENTER);
            FalconButton download = new FalconButton("Download", false);
            download.addActionListener(event -> downloadCloudVersion(version, download));
            row.add(download, BorderLayout.EAST);
            repository.add(row);
        }
    }

    private void downloadCloudVersion(BackupCatalogService.Version version, FalconButton button) {
        JFileChooser chooser = new JFileChooser();
        chooser.setSelectedFile(new java.io.File(version.fileName()));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        Path destination = chooser.getSelectedFile().toPath();
        if (Files.exists(destination) && JOptionPane.showConfirmDialog(this,
                "Replace the selected file?", "Confirm Download", JOptionPane.YES_NO_OPTION) != JOptionPane.YES_OPTION) return;
        button.setEnabled(false);
        button.setText("Downloading...");
        new SwingWorker<Void, Void>() {
            @Override protected Void doInBackground() throws Exception {
                backupService.getCloudCatalog().download(userId, version, destination, backupService);
                return null;
            }

            @Override protected void done() {
                button.setEnabled(true);
                button.setText("Download");
                try {
                    get();
                    JOptionPane.showMessageDialog(MyFilesPanel.this, "The backup was downloaded.");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (java.util.concurrent.ExecutionException e) {
                    String message = UserErrors.failed("Download backup", UserErrors.DOWNLOAD, e);
                    JOptionPane.showMessageDialog(MyFilesPanel.this, message, "Download Failed", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private JPanel createGlobalEmptyState() {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setOpaque(false);
        p.add(Box.createVerticalStrut(100));
        
        JLabel msg = new JLabel("Welcome to your Workspace");
        msg.setFont(Fonts.TITLE);
        msg.setForeground(Colors.TEXT);
        msg.setAlignmentX(Component.CENTER_ALIGNMENT);
        
        JLabel sub = new JLabel("Monitor a folder to see it here.");
        sub.setFont(Fonts.BODY);
        sub.setForeground(Colors.SUBTEXT);
        sub.setAlignmentX(Component.CENTER_ALIGNMENT);
        
        p.add(msg);
        p.add(Box.createVerticalStrut(12));
        p.add(sub);
        return p;
    }

    private JPanel renderActiveDashboard(Folder folder, String folderName, java.util.Map<String, java.util.List<Backup>> files, java.util.List<Snapshot> folderSnapshots) {
        int fId = folder != null ? folder.getId() : -999;
        boolean isExpanded = folderExpandedState.getOrDefault(fId, true);

        JPanel outer = new JPanel() {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        outer.setLayout(new BoxLayout(outer, BoxLayout.Y_AXIS));
        outer.setOpaque(false);
        outer.setBorder(new EmptyBorder(0, 0, 32, 0));

        JPanel hero = new JPanel(new BorderLayout());
        hero.setOpaque(true);
        hero.setBackground(Colors.BACKGROUND);
        hero.setBorder(BorderFactory.createCompoundBorder(
            new javax.swing.border.MatteBorder(0, 0, 1, 0, Colors.BORDER),
            new EmptyBorder(12, 16, 12, 16)
        ));

        JPanel titleArea = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        titleArea.setOpaque(false);

        JLabel chevronLabel = new JLabel(isExpanded ? FalconIcons.chevronDown(Colors.PRIMARY, 16) : FalconIcons.chevronRight(Colors.PRIMARY, 16));
        chevronLabel.setBorder(new EmptyBorder(0, 0, 0, 10));

        JLabel iconLabel = new JLabel(FalconIcons.folder(Colors.PRIMARY, 18));
        iconLabel.setBorder(new EmptyBorder(0, 0, 0, 8));

        JLabel nameLabel = new JLabel(folderName);
        nameLabel.setFont(Fonts.HEADING.deriveFont(16f));
        nameLabel.setForeground(Colors.TEXT);

        titleArea.add(chevronLabel);
        titleArea.add(iconLabel);
        titleArea.add(nameLabel);

        if (folder != null) {
            JLabel badge = new JLabel("ACTIVE");
            badge.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 10f));
            badge.setForeground(Color.WHITE);
            badge.setBorder(new EmptyBorder(2, 6, 2, 6));

            JPanel badgeP = new JPanel(new BorderLayout()) {
                protected void paintComponent(Graphics g) {
                    Graphics2D g2 = (Graphics2D)g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(Colors.PRIMARY);
                    g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);
                    g2.dispose();
                }
            };
            badgeP.setOpaque(false);
            badgeP.setBackground(Colors.PRIMARY);
            badgeP.add(badge);

            JPanel badgeWrap = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 2));
            badgeWrap.setOpaque(false);
            badgeWrap.add(badgeP);
            titleArea.add(badgeWrap);
        }

        JPanel heroLeft = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        heroLeft.setOpaque(false);
        heroLeft.add(titleArea);

        JLabel pathLabel = new JLabel(folder != null ? folder.getFolderPath() : "Monitoring removed");
        pathLabel.setFont(Fonts.BODY.deriveFont(12f));
        pathLabel.setForeground(Colors.SUBTEXT);
        pathLabel.setBorder(new EmptyBorder(3, 16, 0, 0));
        heroLeft.add(pathLabel);

        hero.add(heroLeft, BorderLayout.WEST);

        if (folder != null) {
            FalconButton cpBtn = new FalconButton("Create Checkpoint", true);
            cpBtn.setPreferredSize(new Dimension(140, 28));
            cpBtn.setFont(Fonts.LABEL.deriveFont(12f));
            cpBtn.addActionListener(e -> handleCreateSnapshot(folder.getId()));

            JPanel rightP = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
            rightP.setOpaque(false);
            rightP.add(cpBtn);
            hero.add(rightP, BorderLayout.EAST);
        }

        hero.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        hero.addMouseListener(new MouseAdapter() {
            public void mouseClicked(MouseEvent e) {
                folderExpandedState.put(fId, !isExpanded);
                rerenderCachedOrRefresh();
            }
        });

        outer.add(hero);

        if (isExpanded) {
            JPanel content = new JPanel();
            content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
            content.setOpaque(false);

            if (!folderSnapshots.isEmpty()) {
                JPanel cpSec = new JPanel(new BorderLayout());
                cpSec.setOpaque(false);
                cpSec.setBorder(new EmptyBorder(16, 24, 0, 24));

                JLabel cpTitle = new JLabel("Checkpoints");
                cpTitle.setFont(Fonts.CAPTION.deriveFont(Font.BOLD));
                cpTitle.setForeground(Colors.SUBTEXT);
                cpSec.add(cpTitle, BorderLayout.NORTH);

                JPanel cpList = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 8));
                cpList.setOpaque(false);
                cpList.setBorder(new EmptyBorder(8, 0, 8, 0));

                java.util.List<Snapshot> sorted = new java.util.ArrayList<>(folderSnapshots);
                sorted.sort((s1, s2) -> s2.getCreatedAt().compareTo(s1.getCreatedAt()));
                for (Snapshot s : sorted) {
                    cpList.add(createCheckpointCard(s, folderName));
                }
                cpSec.add(cpList, BorderLayout.CENTER);
                content.add(cpSec);
            }

            JPanel fileSec = new JPanel(new BorderLayout());
            fileSec.setOpaque(false);
            fileSec.setBorder(new EmptyBorder(folderSnapshots.isEmpty() ? 16 : 8, 24, 16, 24));

            JLabel fTitle = new JLabel("Monitored Files");
            fTitle.setFont(Fonts.CAPTION.deriveFont(Font.BOLD));
            fTitle.setForeground(Colors.SUBTEXT);
            fileSec.add(fTitle, BorderLayout.NORTH);

            if (files.isEmpty()) {
                JLabel emptyLbl = new JLabel("No monitored files in this repository yet.");
                emptyLbl.setFont(Fonts.BODY.deriveFont(13f));
                emptyLbl.setForeground(Colors.SUBTEXT);
                emptyLbl.setBorder(new EmptyBorder(12, 0, 12, 0));
                fileSec.add(emptyLbl, BorderLayout.CENTER);
            } else {
                JPanel table = new JPanel();
                table.setLayout(new BoxLayout(table, BoxLayout.Y_AXIS));
                table.setOpaque(false);
                table.setBorder(new EmptyBorder(8, 0, 0, 0));

                FileTreeNode rootNode = buildFileTree(folder != null ? folder.getFolderPath() : null, files);
                renderTreeNodes(table, rootNode, fId, folderName);
                fileSec.add(table, BorderLayout.CENTER);
            }
            content.add(fileSec);
            outer.add(content);
        }

        return outer;
    }

    private JPanel renderHistoricalDashboard(String title, java.util.Map<String, java.util.List<Backup>> files, java.util.List<Snapshot> snapshots) {
        JPanel dashboard = new JPanel() {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        dashboard.setLayout(new BoxLayout(dashboard, BoxLayout.Y_AXIS));
        dashboard.setOpaque(false);

        JPanel hero = new JPanel(new BorderLayout());
        hero.setOpaque(true);
        hero.setBackground(Colors.BACKGROUND);
        hero.setBorder(BorderFactory.createCompoundBorder(
            new javax.swing.border.MatteBorder(0, 0, 1, 0, Colors.BORDER),
            new EmptyBorder(12, 16, 12, 16)
        ));

        JPanel titleArea = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        titleArea.setOpaque(false);

        JLabel chevronLabel = new JLabel(historicalExpanded ? FalconIcons.chevronDown(Colors.SUBTEXT, 16) : FalconIcons.chevronRight(Colors.SUBTEXT, 16));
        chevronLabel.setBorder(new EmptyBorder(0, 0, 0, 10));

        JLabel iconLabel = new JLabel(FalconIcons.folder(Colors.SUBTEXT, 18));
        iconLabel.setBorder(new EmptyBorder(0, 0, 0, 8));

        JLabel nameLabel = new JLabel(title);
        nameLabel.setFont(Fonts.HEADING.deriveFont(16f));
        nameLabel.setForeground(Colors.SUBTEXT);

        titleArea.add(chevronLabel);
        titleArea.add(iconLabel);
        titleArea.add(nameLabel);

        hero.add(titleArea, BorderLayout.WEST);
        hero.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        dashboard.add(hero);

        if (historicalExpanded) {
            JPanel content = new JPanel();
            content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
            content.setOpaque(false);

            if (!files.isEmpty()) {
                JPanel table = new JPanel();
                table.setLayout(new BoxLayout(table, BoxLayout.Y_AXIS));
                table.setOpaque(false);
                table.setBorder(new EmptyBorder(8, 24, 16, 24));
                FileTreeNode rootNode = buildFileTree(null, files);
                renderTreeNodes(table, rootNode, -1, title);
                content.add(table);
            }
            dashboard.add(content);
        }

        hero.addMouseListener(new MouseAdapter() {
            public void mouseClicked(MouseEvent e) {
                historicalExpanded = !historicalExpanded;
                rerenderCachedOrRefresh();
            }
        });

        return dashboard;
    }

    private JPanel createCheckpointCard(Snapshot s, String folderName) {
        JPanel card = new JPanel(new BorderLayout());
        card.setOpaque(true);
        card.setBackground(Colors.CARD);
        card.setBorder(BorderFactory.createCompoundBorder(
            new javax.swing.border.MatteBorder(1, 1, 1, 1, Colors.BORDER),
            new EmptyBorder(14, 16, 14, 16)
        ));
        card.setPreferredSize(new Dimension(260, 68));

        card.addMouseListener(new MouseAdapter() {
            public void mouseEntered(MouseEvent e) {
                card.setBackground(Colors.CARD_HOVER);
                card.repaint();
            }
            public void mouseExited(MouseEvent e) {
                card.setBackground(Colors.CARD);
                card.repaint();
            }
        });

        JPanel topP = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        topP.setOpaque(false);

        JLabel icon = new JLabel(FalconIcons.camera(Colors.PRIMARY, 14));
        icon.setBorder(new EmptyBorder(0, 0, 0, 8));

        String n = s.getName() != null && s.getName().length() > 28 ? s.getName().substring(0, 28) + "..." : s.getName();
        JLabel lbl = new JLabel((n != null && !n.isEmpty() ? n : "v" + s.getId()));
        lbl.setFont(Fonts.BODY.deriveFont(Font.BOLD, 13f));
        lbl.setForeground(Colors.TEXT);

        topP.add(icon);
        topP.add(lbl);

        String d = s.getCreatedAt();
        if (d != null && d.length() > 16) d = d.substring(0, 16);
        JLabel timeLbl = new JLabel(d != null ? d : "");
        timeLbl.setFont(Fonts.CAPTION);
        timeLbl.setForeground(Colors.SUBTEXT);
        timeLbl.setBorder(new EmptyBorder(4, 22, 0, 0));

        JPanel textP = new JPanel();
        textP.setLayout(new BoxLayout(textP, BoxLayout.Y_AXIS));
        textP.setOpaque(false);
        textP.add(topP);
        textP.add(timeLbl);

        card.add(textP, BorderLayout.CENTER);
        return card;
    }

    // ==========================================
    // HIERARCHICAL FILE TREE MODEL & RENDERING
    // ==========================================

    public static class FileTreeNode {
        private final String name;
        private final String relativePath;
        private final String parentRelativePath;
        private final String canonicalPath;
        private final boolean folder;
        private final int depth;
        private final Map<String, FileTreeNode> childFolders = new LinkedHashMap<>();
        private final List<FileTreeNode> childFiles = new ArrayList<>();
        private final List<Backup> backups;

        public FileTreeNode(String name, String relativePath, String parentRelativePath,
                            String canonicalPath, boolean folder, int depth, List<Backup> backups) {
            this.name = name;
            this.relativePath = relativePath;
            this.parentRelativePath = parentRelativePath;
            this.canonicalPath = canonicalPath;
            this.folder = folder;
            this.depth = depth;
            this.backups = backups != null ? backups : new ArrayList<>();
        }

        public String getName() { return name; }
        public String getRelativePath() { return relativePath; }
        public String getParentRelativePath() { return parentRelativePath; }
        public String getCanonicalPath() { return canonicalPath; }
        public boolean isFolder() { return folder; }
        public int getDepth() { return depth; }
        public Map<String, FileTreeNode> getChildFolders() { return childFolders; }
        public List<FileTreeNode> getChildFiles() { return childFiles; }
        public List<Backup> getBackups() { return backups; }

        public Backup getLatestBackup() {
            if (backups == null || backups.isEmpty()) return null;
            for (Backup b : backups) {
                if (b.isActive()) return b;
            }
            int maxV = -1;
            Backup maxB = backups.get(0);
            for (Backup b : backups) {
                if (b.getVersion() > maxV) {
                    maxV = b.getVersion();
                    maxB = b;
                }
            }
            return maxB;
        }

        public int getTotalFileCount() {
            int total = childFiles.size();
            for (FileTreeNode sub : childFolders.values()) {
                total += sub.getTotalFileCount();
            }
            return total;
        }
    }

    public static List<Backup> sortBackupsNewestFirst(List<Backup> backups) {
        List<Backup> sorted = new ArrayList<>(backups);
        if (sorted.isEmpty()) return sorted;

        // If no backup is marked active, default the highest version to active
        boolean anyActive = sorted.stream().anyMatch(Backup::isActive);
        if (!anyActive) {
            int maxV = -1;
            Backup maxB = null;
            for (Backup b : sorted) {
                if (b.getVersion() > maxV) {
                    maxV = b.getVersion();
                    maxB = b;
                }
            }
            if (maxB != null) {
                maxB.setActive(true);
            }
        }

        sorted.sort((b1, b2) -> {
            // 1. Pinned versions must always appear above unpinned versions, regardless of creation date
            if (b1.isPinned() != b2.isPinned()) {
                return b1.isPinned() ? -1 : 1;
            }

            // 2. Within each group, active version appears first
            if (b1.isActive() != b2.isActive()) {
                return b1.isActive() ? -1 : 1;
            }

            // 3. Sort the remaining versions by creation date, newest first
            if (b1.getCreatedAt() != null && b2.getCreatedAt() != null) {
                int dateCmp = b2.getCreatedAt().compareTo(b1.getCreatedAt());
                if (dateCmp != 0) return dateCmp;
            }

            int cmp = Integer.compare(b2.getVersion(), b1.getVersion());
            if (cmp != 0) return cmp;
            return Integer.compare(b2.getId(), b1.getId());
        });
        return sorted;
    }

    public static List<String> extractRelativeSegments(String repoRootPath, String fileOriginalPath) {
        List<String> segments = new ArrayList<>();
        if (fileOriginalPath == null || fileOriginalPath.isBlank()) {
            return segments;
        }

        if (repoRootPath != null && !repoRootPath.isBlank()) {
            try {
                Path rootNorm = Paths.get(repoRootPath).toAbsolutePath().normalize();
                Path origNorm = Paths.get(fileOriginalPath).toAbsolutePath().normalize();
                if (origNorm.startsWith(rootNorm) && !origNorm.equals(rootNorm)) {
                    Path rel = rootNorm.relativize(origNorm);
                    for (int i = 0; i < rel.getNameCount(); i++) {
                        String seg = rel.getName(i).toString();
                        if (!seg.isEmpty()) segments.add(seg);
                    }
                    if (!segments.isEmpty()) return segments;
                }
            } catch (Exception ignored) {}

            String normRoot = repoRootPath.replace('\\', '/').replaceAll("/+$", "");
            String normOrig = fileOriginalPath.replace('\\', '/');
            if (normOrig.length() > normRoot.length()
                    && normOrig.regionMatches(true, 0, normRoot, 0, normRoot.length())
                    && normOrig.charAt(normRoot.length()) == '/') {
                String relStr = normOrig.substring(normRoot.length() + 1);
                for (String part : relStr.split("/")) {
                    if (!part.isEmpty()) segments.add(part);
                }
                if (!segments.isEmpty()) return segments;
            }
        }

        try {
            Path p = Paths.get(fileOriginalPath);
            if (p.getFileName() != null) {
                segments.add(p.getFileName().toString());
                return segments;
            }
        } catch (Exception ignored) {}

        String norm = fileOriginalPath.replace('\\', '/');
        int lastSlash = norm.lastIndexOf('/');
        segments.add(lastSlash >= 0 ? norm.substring(lastSlash + 1) : norm);
        return segments;
    }

    private static String resolveHistoricalCommonRoot(Map<String, List<Backup>> files) {
        if (files == null || files.isEmpty()) return null;
        Path commonParent = null;
        for (String origPath : files.keySet()) {
            if (origPath == null || origPath.isBlank()) continue;
            try {
                Path p = Paths.get(origPath).toAbsolutePath().normalize().getParent();
                if (p == null) continue;
                if (commonParent == null) {
                    commonParent = p;
                } else {
                    while (commonParent != null && !p.startsWith(commonParent)) {
                        commonParent = commonParent.getParent();
                    }
                }
            } catch (Exception ignored) {}
        }
        if (commonParent != null && commonParent.getNameCount() >= 1) {
            return commonParent.toString();
        }
        return null;
    }

    public static FileTreeNode buildFileTree(String repoRootPath, Map<String, List<Backup>> files) {
        String effectiveRoot = (repoRootPath != null && !repoRootPath.isBlank())
                ? repoRootPath
                : resolveHistoricalCommonRoot(files);

        FileTreeNode root = new FileTreeNode("", "", "", effectiveRoot != null ? effectiveRoot : "", true, -1, null);
        if (files == null || files.isEmpty()) {
            return root;
        }

        for (Map.Entry<String, List<Backup>> entry : files.entrySet()) {
            String originalPath = entry.getKey();
            List<Backup> rawBackups = entry.getValue();
            if (rawBackups == null || rawBackups.isEmpty()) continue;

            List<Backup> sortedBackups = sortBackupsNewestFirst(rawBackups);
            Backup latest = sortedBackups.get(0);

            List<String> segments = extractRelativeSegments(effectiveRoot, originalPath);
            if (segments.isEmpty()) {
                segments.add(latest.getFileName());
            }

            FileTreeNode current = root;
            StringBuilder relBuilder = new StringBuilder();
            for (int i = 0; i < segments.size() - 1; i++) {
                String folderSeg = segments.get(i);
                String parentRel = relBuilder.toString();
                if (relBuilder.length() > 0) relBuilder.append("/");
                relBuilder.append(folderSeg);
                String currentRel = relBuilder.toString();
                final int folderDepth = i;
                final String folderParentRel = parentRel;

                String folderCanonical = currentRel;
                if (effectiveRoot != null && !effectiveRoot.isBlank()) {
                    try {
                        folderCanonical = Paths.get(effectiveRoot, segments.subList(0, i + 1).toArray(new String[0]))
                                .toAbsolutePath().normalize().toString();
                    } catch (Exception ignored) {}
                }
                final String finalFolderCanonical = folderCanonical;

                current = current.getChildFolders().computeIfAbsent(
                    folderSeg,
                    k -> new FileTreeNode(folderSeg, currentRel, folderParentRel, finalFolderCanonical, true, folderDepth, null)
                );
            }

            String leafName = segments.get(segments.size() - 1);
            if (latest.getFileName() != null && !latest.getFileName().isBlank()) {
                leafName = latest.getFileName();
            }
            String parentRel = relBuilder.toString();
            String fileRel = parentRel.isEmpty() ? leafName : parentRel + "/" + leafName;
            int fileDepth = segments.size() - 1;

            FileTreeNode fileNode = new FileTreeNode(
                leafName,
                fileRel,
                parentRel,
                originalPath,
                false,
                fileDepth,
                sortedBackups
            );
            current.getChildFiles().add(fileNode);
        }

        return root;
    }

    private void renderTreeNodes(JPanel table, FileTreeNode parentNode, int folderId, String repoDisplayName) {
        for (FileTreeNode fileNode : parentNode.getChildFiles()) {
            table.add(createFileTreeRow(fileNode, repoDisplayName));
        }

        for (FileTreeNode subFolderNode : parentNode.getChildFolders().values()) {
            String stateKey = folderId + ":" + subFolderNode.getRelativePath();
            boolean expanded = subfolderExpandedState.getOrDefault(stateKey, true);
            table.add(createSubfolderTreeRow(subFolderNode, folderId, stateKey, expanded));
            if (expanded) {
                renderTreeNodes(table, subFolderNode, folderId, repoDisplayName);
            }
        }
    }

    static class TreeIndentGuide extends JPanel {
        private final int depth;
        private final boolean isFileRow;

        public TreeIndentGuide(int depth, boolean isFileRow) {
            this.depth = Math.max(0, depth);
            this.isFileRow = isFileRow;
            setOpaque(false);
            int width = this.depth * 24;
            int height = isFileRow ? 56 : 42;
            setPreferredSize(new Dimension(width, height));
            setMinimumSize(new Dimension(width, height));
            setMaximumSize(new Dimension(width, height));
        }

        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            if (depth <= 0) return;

            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            Color lineColor = Colors.BORDER;
            g2.setColor(lineColor);
            g2.setStroke(new BasicStroke(1.2f));

            int h = getHeight();
            int midY = h / 2;

            for (int level = 0; level < depth; level++) {
                int x = level * 24 + 14;
                g2.drawLine(x, 0, x, h);
                if (level == depth - 1) {
                    g2.drawLine(x, midY, x + 8, midY);
                }
            }
            g2.dispose();
        }
    }

    private JPanel createSubfolderTreeRow(FileTreeNode folderNode, int folderId, String stateKey, boolean expanded) {
        int depth = folderNode.getDepth();

        JPanel row = new JPanel(new BorderLayout());
        row.setOpaque(true);
        row.setBackground(Colors.CARD);
        row.setBorder(new MatteBorder(0, 0, 1, 0, Colors.BORDER_SUBTLE));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
        row.setPreferredSize(new Dimension(0, 42));
        row.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        row.putClientProperty("nodeType", "FOLDER");
        row.putClientProperty("folderName", folderNode.getName());
        row.putClientProperty("relativePath", folderNode.getRelativePath());
        row.putClientProperty("canonicalPath", folderNode.getCanonicalPath());
        row.putClientProperty("depth", depth);
        row.putClientProperty("expanded", expanded);

        JPanel leftWrapper = new JPanel(new BorderLayout());
        leftWrapper.setOpaque(false);
        if (depth > 0) {
            leftWrapper.add(new TreeIndentGuide(depth, false), BorderLayout.WEST);
        }

        JPanel leftContent = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 11));
        leftContent.setOpaque(false);
        leftContent.setBorder(new EmptyBorder(0, depth == 0 ? 8 : 4, 0, 0));

        JLabel chevron = new JLabel(expanded
                ? FalconIcons.chevronDown(Colors.SUBTEXT, 14)
                : FalconIcons.chevronRight(Colors.SUBTEXT, 14));
        chevron.setBorder(new EmptyBorder(0, 0, 0, 6));

        JLabel folderIcon = new JLabel(FalconIcons.folder(Colors.PRIMARY, 16));
        folderIcon.setBorder(new EmptyBorder(0, 0, 0, 8));

        JLabel nameLbl = new JLabel(folderNode.getName());
        nameLbl.setFont(Fonts.BODY.deriveFont(Font.BOLD, 13f));
        nameLbl.setForeground(Colors.TEXT);

        int subFolderCount = folderNode.getChildFolders().size();
        int totalFiles = folderNode.getTotalFileCount();
        String countText = totalFiles == 1 ? "1 file" : totalFiles + " files";
        if (subFolderCount > 0) {
            countText = (subFolderCount == 1 ? "1 subfolder, " : subFolderCount + " subfolders, ") + countText;
        }
        JLabel summaryLbl = new JLabel("  \u00B7  " + countText);
        summaryLbl.setFont(Fonts.CAPTION);
        summaryLbl.setForeground(Colors.SUBTEXT);

        leftContent.add(chevron);
        leftContent.add(folderIcon);
        leftContent.add(nameLbl);
        leftContent.add(summaryLbl);
        leftWrapper.add(leftContent, BorderLayout.CENTER);

        row.add(leftWrapper, BorderLayout.CENTER);

        if (depth > 0) {
            JPanel rightInfo = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 13));
            rightInfo.setOpaque(false);
            JLabel relPathLbl = new JLabel(folderNode.getRelativePath().replace("/", " / "));
            relPathLbl.setFont(Fonts.CAPTION);
            relPathLbl.setForeground(Colors.SUBTEXT);
            rightInfo.add(relPathLbl);
            row.add(rightInfo, BorderLayout.EAST);
        }

        MouseAdapter toggleAdapter = new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                subfolderExpandedState.put(stateKey, !expanded);
                rerenderCachedOrRefresh();
            }
            @Override
            public void mouseEntered(MouseEvent e) {
                row.setBackground(Colors.CARD_HOVER);
                row.repaint();
            }
            @Override
            public void mouseExited(MouseEvent e) {
                row.setBackground(Colors.CARD);
                row.repaint();
            }
        };
        row.addMouseListener(toggleAdapter);

        return row;
    }

    private JPanel createFileTableRow(java.util.List<Backup> backups, String folderName) {
        List<Backup> sorted = sortBackupsNewestFirst(backups);
        Backup latest = sorted.get(0);
        FileTreeNode node = new FileTreeNode(
            latest.getFileName(),
            latest.getFileName(),
            "",
            latest.getOriginalPath(),
            false,
            0,
            sorted
        );
        return createFileTreeRow(node, folderName);
    }

    private JPanel createFileTreeRow(FileTreeNode fileNode, String repoDisplayName) {
        List<Backup> backups = fileNode.getBackups();
        Backup latest = fileNode.getLatestBackup();
        int depth = fileNode.getDepth();
        String parentRel = fileNode.getParentRelativePath();
        String contextDisplay = (parentRel != null && !parentRel.isEmpty())
                ? repoDisplayName + " / " + parentRel.replace("/", " / ")
                : repoDisplayName;

        JPanel row = new JPanel(new BorderLayout());
        row.setOpaque(false);
        row.setBorder(new javax.swing.border.MatteBorder(0, 0, 1, 0, Colors.BORDER_SUBTLE));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 56));
        row.setPreferredSize(new Dimension(0, 56));

        row.putClientProperty("nodeType", "FILE");
        row.putClientProperty("fileName", latest.getFileName());
        row.putClientProperty("originalPath", latest.getOriginalPath());
        row.putClientProperty("relativePath", fileNode.getRelativePath());
        row.putClientProperty("parentRelativePath", parentRel);
        row.putClientProperty("depth", depth);

        row.addMouseListener(new MouseAdapter() {
            public void mouseEntered(MouseEvent e) {
                row.setOpaque(true);
                row.setBackground(Colors.CARD_HOVER);
                row.repaint();
            }
            public void mouseExited(MouseEvent e) {
                row.setOpaque(false);
                row.repaint();
            }
        });

        JPanel leftWrapper = new JPanel(new BorderLayout());
        leftWrapper.setOpaque(false);
        if (depth > 0) {
            leftWrapper.add(new TreeIndentGuide(depth, true), BorderLayout.WEST);
        }

        JPanel leftP = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 10));
        leftP.setOpaque(false);
        leftP.setBorder(new EmptyBorder(0, depth == 0 ? 8 : 4, 0, 0));

        JLabel icon = new JLabel(FalconIcons.file(Colors.SUBTEXT, 16));
        icon.setBorder(new EmptyBorder(0, 0, 0, 12));

        JPanel textP = new JPanel();
        textP.setLayout(new BoxLayout(textP, BoxLayout.Y_AXIS));
        textP.setOpaque(false);

        JLabel filename = new JLabel(latest.getFileName());
        filename.setFont(Fonts.BODY.deriveFont(Font.BOLD, 13f));
        filename.setForeground(Colors.TEXT);

        String verCountStr = backups.size() + (backups.size() == 1 ? " version" : " versions");
        if (parentRel != null && !parentRel.isEmpty()) {
            verCountStr += "  \u00B7  " + parentRel.replace("/", " / ");
        }
        JLabel countLbl = new JLabel(verCountStr);
        countLbl.setFont(Fonts.CAPTION);
        countLbl.setForeground(Colors.SUBTEXT);

        textP.add(filename);
        textP.add(Box.createVerticalStrut(2));
        textP.add(countLbl);

        leftP.add(icon);
        leftP.add(textP);
        leftWrapper.add(leftP, BorderLayout.CENTER);
        row.add(leftWrapper, BorderLayout.CENTER);

        JPanel trailingP = new JPanel(new BorderLayout());
        trailingP.setOpaque(false);

        JPanel midP = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 18));
        midP.setOpaque(false);
        Long resolvedSize = resolveVersionFileSize(latest, true);
        String sizeDisplay = resolvedSize != null ? formatFileSize(resolvedSize) : "-";
        JLabel sizeLbl = new JLabel(sizeDisplay);
        sizeLbl.setFont(Fonts.CAPTION);
        sizeLbl.setForeground(Colors.SUBTEXT);
        midP.add(sizeLbl);
        midP.setPreferredSize(new Dimension(110, 56));
        trailingP.add(midP, BorderLayout.WEST);

        JPanel rightP = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 12));
        rightP.setOpaque(false);

        FalconButton histBtn = new FalconButton("History", false);
        histBtn.setBorder(new EmptyBorder(4, 12, 4, 12));
        histBtn.setPreferredSize(new Dimension(84, 30));
        histBtn.setFont(Fonts.LABEL.deriveFont(12f));
        histBtn.putClientProperty("originalPath", latest.getOriginalPath());
        histBtn.putClientProperty("relativePath", fileNode.getRelativePath());
        histBtn.addActionListener(e -> showVersions(latest.getFileName(), backups, backups.size(), contextDisplay));
        rightP.add(histBtn);

        FalconButton resBtn = new FalconButton("Restore", true);
        resBtn.setBorder(new EmptyBorder(4, 12, 4, 12));
        resBtn.setPreferredSize(new Dimension(84, 30));
        resBtn.setFont(Fonts.LABEL.deriveFont(12f));
        resBtn.putClientProperty("originalPath", latest.getOriginalPath());
        resBtn.putClientProperty("relativePath", fileNode.getRelativePath());
        resBtn.putClientProperty("targetVersion", latest.getVersion());
        resBtn.addActionListener(e -> handleRestore(latest, resBtn));
        rightP.add(resBtn);

        rightP.setPreferredSize(new Dimension(204, 56));
        trailingP.add(rightP, BorderLayout.EAST);

        row.add(trailingP, BorderLayout.EAST);

        return row;
    }

    class WrapLayout extends FlowLayout {
        public WrapLayout(int align, int hgap, int vgap) { super(align, hgap, vgap); }
        @Override
        public Dimension preferredLayoutSize(Container target) { return layoutSize(target, true); }
        @Override
        public Dimension minimumLayoutSize(Container target) { return layoutSize(target, false); }
        private Dimension layoutSize(Container target, boolean preferred) {
            synchronized (target.getTreeLock()) {
                int targetWidth = target.getSize().width;
                if (targetWidth == 0) targetWidth = Integer.MAX_VALUE;
                int hgap = getHgap();
                int vgap = getVgap();
                Insets insets = target.getInsets();
                int maxWidth = targetWidth - (insets.left + insets.right + hgap * 2);
                int nmembers = target.getComponentCount();
                int x = 0, y = insets.top + vgap;
                int rowHeight = 0;
                int maxLineWidth = 0;
                for (int i = 0; i < nmembers; i++) {
                    Component m = target.getComponent(i);
                    if (m.isVisible()) {
                        Dimension d = preferred ? m.getPreferredSize() : m.getMinimumSize();
                        if (x + d.width > maxWidth && x > 0) {
                            x = 0;
                            y += rowHeight + vgap;
                            rowHeight = 0;
                        }
                        x += d.width + hgap;
                        maxLineWidth = Math.max(maxLineWidth, x);
                        rowHeight = Math.max(rowHeight, d.height);
                    }
                }
                return new Dimension(maxLineWidth + insets.left + insets.right, y + rowHeight + insets.bottom + vgap);
            }
        }
    }

    // ==========================================
    // VERSIONS (HISTORY) PANEL
    // ==========================================

    private void setupVersionPanel() {
        versionPanel = new JPanel(new BorderLayout());
        versionPanel.setOpaque(true);
        versionPanel.setBackground(Colors.BACKGROUND);

        JPanel header = new JPanel(new BorderLayout(20, 0));
        header.setOpaque(true);
        header.setBackground(Colors.CARD);
        header.setBorder(BorderFactory.createCompoundBorder(
            new MatteBorder(0, 0, 1, 0, Colors.BORDER),
            new EmptyBorder(14, 28, 14, 28)
        ));

        JPanel headerLeft = new JPanel();
        headerLeft.setLayout(new BoxLayout(headerLeft, BoxLayout.Y_AXIS));
        headerLeft.setOpaque(false);

        JPanel backRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        backRow.setOpaque(false);
        backRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        backRow.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        JLabel backIcon = new JLabel(FalconIcons.backArrow(Colors.SUBTEXT, 12));
        backIcon.setBorder(new EmptyBorder(0, 0, 0, 5));

        JLabel backLabel = new JLabel("Back to Repository");
        backLabel.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 12f));
        backLabel.setForeground(Colors.SUBTEXT);
        backRow.add(backIcon);
        backRow.add(backLabel);
        
        backRow.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) { cardLayout.show(contentArea, "LIST"); }
            @Override
            public void mouseEntered(MouseEvent e) {
                backLabel.setForeground(Colors.PRIMARY);
                backIcon.setIcon(FalconIcons.backArrow(Colors.PRIMARY, 12));
            }
            @Override
            public void mouseExited(MouseEvent e) {
                backLabel.setForeground(Colors.SUBTEXT);
                backIcon.setIcon(FalconIcons.backArrow(Colors.SUBTEXT, 12));
            }
        });

        headerLeft.add(backRow);
        headerLeft.add(Box.createVerticalStrut(8));

        JPanel titleRow = new JPanel(new BorderLayout(10, 0));
        titleRow.setOpaque(false);
        titleRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        titleRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));

        JLabel fileHeaderIcon = new JLabel(FalconIcons.file(Colors.PRIMARY, 18));
        titleRow.add(fileHeaderIcon, BorderLayout.WEST);

        versionHeaderTitle = new JLabel("File History");
        versionHeaderTitle.setFont(Fonts.TITLE.deriveFont(18f));
        versionHeaderTitle.setForeground(Colors.TEXT);
        titleRow.add(versionHeaderTitle, BorderLayout.CENTER);
        headerLeft.add(titleRow);

        headerLeft.add(Box.createVerticalStrut(4));

        JPanel contextRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        contextRow.setOpaque(false);
        contextRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        contextRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));

        JLabel folderHeaderIcon = new JLabel(FalconIcons.folder(Colors.MUTED, 13));
        folderHeaderIcon.setBorder(new EmptyBorder(0, 2, 0, 6));
        contextRow.add(folderHeaderIcon);

        versionHeaderContext = new JLabel("");
        versionHeaderContext.setFont(Fonts.BODY.deriveFont(12.5f));
        versionHeaderContext.setForeground(Colors.SUBTEXT);
        contextRow.add(versionHeaderContext);

        JLabel metaDot = new JLabel("   \u00B7   ");
        metaDot.setFont(Fonts.BODY.deriveFont(12.5f));
        metaDot.setForeground(Colors.MUTED);
        contextRow.add(metaDot);

        versionHeaderSubtitle = new JLabel("");
        versionHeaderSubtitle.setFont(Fonts.BODY.deriveFont(Font.BOLD, 12.5f));
        versionHeaderSubtitle.setForeground(Colors.SUBTEXT);
        versionHeaderSubtitle.setOpaque(false);
        contextRow.add(versionHeaderSubtitle);

        headerLeft.add(contextRow);

        header.add(headerLeft, BorderLayout.CENTER);

        JPanel headerRightWrapper = new JPanel(new GridBagLayout());
        headerRightWrapper.setOpaque(false);

        FalconButton compareAllBtn = new FalconButton("Compare Versions", false);
        compareAllBtn.setBorder(new EmptyBorder(5, 14, 5, 14));
        compareAllBtn.setPreferredSize(new Dimension(142, 32));
        compareAllBtn.setFont(Fonts.LABEL.deriveFont(12f));
        compareAllBtn.addActionListener(e -> handleCompareAnyDialog());

        headerRightWrapper.add(compareAllBtn);
        header.add(headerRightWrapper, BorderLayout.EAST);

        versionPanel.add(header, BorderLayout.NORTH);

        versionContent = new JPanel();
        versionContent.setLayout(new BoxLayout(versionContent, BoxLayout.Y_AXIS));
        versionContent.setOpaque(false);
        versionContent.setBorder(new EmptyBorder(20, 28, 24, 28));

        JScrollPane scrollPane = new JScrollPane(versionContent);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        scrollPane.setOpaque(false);
        scrollPane.getViewport().setOpaque(false);
        scrollPane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        scrollPane.getVerticalScrollBar().setUnitIncrement(20);

        versionPanel.add(scrollPane, BorderLayout.CENTER);
    }
    
    class TimelineRow extends JPanel {
        private boolean isFirst, isLast;
        public TimelineRow(boolean first, boolean last) {
            this.isFirst = first; this.isLast = last;
            setOpaque(false);
        }
        @Override
        protected void paintComponent(Graphics g) {
            super.paintComponent(g);
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            
            g2.setColor(Colors.BORDER);
            int x = 20;
            int y1 = isFirst ? 30 : 0;
            int y2 = isLast ? 30 : getHeight();
            g2.setStroke(new BasicStroke(2));
            g2.drawLine(x, y1, x, y2);
            
            g2.setColor(Colors.PRIMARY);
            g2.fillOval(x - 5, 30 - 5, 10, 10);
            g2.setColor(Colors.BACKGROUND);
            g2.fillOval(x - 3, 30 - 3, 6, 6);
            
            g2.dispose();
        }
    }

    public static int countWords(String text) {
        if (text == null) return 0;
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return 0;
        return trimmed.split("\\s+").length;
    }

    public static String formatFileSize(Long bytes) {
        if (bytes == null || bytes < 0) {
            return "Size unavailable";
        }
        if (bytes < 1024) {
            return bytes + " B";
        } else if (bytes < 1024L * 1024L) {
            double kb = bytes / 1024.0;
            return String.format(java.util.Locale.US, "%.1f KB", kb);
        } else if (bytes < 1024L * 1024L * 1024L) {
            double mb = bytes / (1024.0 * 1024.0);
            return String.format(java.util.Locale.US, "%.1f MB", mb);
        } else {
            double gb = bytes / (1024.0 * 1024.0 * 1024.0);
            return String.format(java.util.Locale.US, "%.2f GB", gb);
        }
    }

    public static Long resolveVersionFileSize(Backup backup, boolean isLatest) {
        if (backup == null) {
            return null;
        }

        // 1. Direct backupPath if present and valid
        if (backup.getBackupPath() != null && !backup.getBackupPath().isBlank()) {
            File bf = new File(backup.getBackupPath());
            if (bf.isFile() && bf.exists()) {
                return bf.length();
            }
        }

        // 2. Check standard version archive location: data/backups/<userId>/<folderId>/<fileName>/version_<version>
        try {
            Path standardPath = Paths.get(AppPaths.getBackupDir(),
    String.valueOf(backup.getUserId()),
    String.valueOf(backup.getFolderId()),
    backup.getFileName(),
    "version_" + backup.getVersion());
            if (Files.isRegularFile(standardPath)) {
                return Files.size(standardPath);
            }
        } catch (Exception ignored) {}

        // 3. For the latest non-deleted version, originalPath on disk reflects the current file
        if (isLatest && !"DELETED".equalsIgnoreCase(backup.getEventType()) && backup.getOriginalPath() != null) {
            try {
                File orig = new File(backup.getOriginalPath());
                if (orig.isFile() && orig.exists()) {
                    return orig.length();
                }
            } catch (Exception ignored) {}
        }

        return null;
    }

    public static class WordLimitFilter extends DocumentFilter {
        private final int maxWords;

        public WordLimitFilter(int maxWords) {
            this.maxWords = maxWords;
        }

        @Override
        public void insertString(FilterBypass fb, int offset, String string, AttributeSet attr)
                throws BadLocationException {
            if (string == null || string.isEmpty()) {
                super.insertString(fb, offset, string, attr);
                return;
            }
            String current = fb.getDocument().getText(0, fb.getDocument().getLength());
            String candidate = current.substring(0, offset) + string + current.substring(offset);
            if (countWords(candidate) <= maxWords) {
                super.insertString(fb, offset, string, attr);
            } else {
                String allowed = fitWords(current, offset, 0, string, maxWords);
                if (allowed != null && !allowed.isEmpty()) {
                    super.insertString(fb, offset, allowed, attr);
                }
            }
        }

        @Override
        public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs)
                throws BadLocationException {
            if (text == null || text.isEmpty()) {
                super.replace(fb, offset, length, text, attrs);
                return;
            }
            String current = fb.getDocument().getText(0, fb.getDocument().getLength());
            String candidate = current.substring(0, offset) + text + current.substring(offset + length);
            if (countWords(candidate) <= maxWords) {
                super.replace(fb, offset, length, text, attrs);
            } else {
                String allowed = fitWords(current, offset, length, text, maxWords);
                if (allowed != null && !allowed.isEmpty()) {
                    super.replace(fb, offset, length, allowed, attrs);
                }
            }
        }

        private String fitWords(String current, int offset, int length, String textToInsert, int limit) {
            String surrounding = current.substring(0, offset) + current.substring(offset + length);
            int surroundingWords = countWords(surrounding);
            int remainingAllowed = limit - surroundingWords;
            if (remainingAllowed <= 0) {
                return "";
            }
            String[] words = textToInsert.trim().split("\\s+");
            if (words.length == 0 || (words.length == 1 && words[0].isEmpty())) {
                return "";
            }
            StringBuilder sb = new StringBuilder();
            int count = 0;
            for (String w : words) {
                if (w.isEmpty()) continue;
                if (count >= remainingAllowed) break;
                if (sb.length() > 0) sb.append(" ");
                sb.append(w);
                count++;
            }
            return sb.toString();
        }
    }

    private JLabel createVersionBadge(String text, Color bg, Color fg, Color borderColor, Icon icon) {
        JLabel badge = new JLabel(text, icon, SwingConstants.LEFT) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(getBackground());
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 6, 6);
                if (borderColor != null) {
                    g2.setColor(borderColor);
                    g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 6, 6);
                }
                g2.dispose();
                super.paintComponent(g);
            }
        };
        badge.setOpaque(false);
        badge.setBackground(bg);
        badge.setForeground(fg);
        badge.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));
        badge.setBorder(new EmptyBorder(2, 7, 2, 7));
        if (icon != null) {
            badge.setIconTextGap(4);
        }
        return badge;
    }

    public JPanel createVersionRow(Backup backup, boolean isLatest, boolean isFirst, boolean isLast) {
        final boolean isActive = backup.isActive();
        final boolean hasNote = backup.getNote() != null && !backup.getNote().isBlank();
        final int cardHeight = hasNote ? 80 : 62;
        final int rowHeight = cardHeight + 8; // 8px vertical spacing below card

        JPanel row = new JPanel() {
            private boolean hovered = false;

            {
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
                        if (e.getClickCount() == 2 && SwingUtilities.isLeftMouseButton(e)) {
                            handlePreviewVersion(backup, isLatest);
                        }
                    }
                });
            }

            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

                int w = getWidth() - 1;
                int h = getHeight() - 9;
                if (h < 10) h = getHeight() - 1;

                Color baseSurface = isActive ? Colors.ELEVATED : Colors.CARD;
                g2.setColor(hovered ? Colors.CARD_HOVER : baseSurface);
                g2.fillRoundRect(0, 0, w, h, 8, 8);

                if (isActive && !hovered) {
                    g2.setColor(new Color(Colors.PRIMARY.getRed(), Colors.PRIMARY.getGreen(), Colors.PRIMARY.getBlue(), 14));
                    g2.fillRoundRect(0, 0, w, h, 8, 8);
                }

                g2.setColor(Colors.BORDER);
                g2.drawRoundRect(0, 0, w, h, 8, 8);

                if (isActive) {
                    g2.setColor(Colors.PRIMARY);
                    g2.fillRoundRect(1, 4, 3, Math.max(4, h - 7), 3, 3);
                }

                g2.dispose();
                super.paintComponent(g);
            }
        };
        row.setLayout(new BoxLayout(row, BoxLayout.X_AXIS));
        row.setOpaque(false);
        row.setBorder(new EmptyBorder(8, 18, 16, 16));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, rowHeight));
        row.setPreferredSize(new Dimension(0, rowHeight));
        row.setAlignmentX(Component.LEFT_ALIGNMENT);

        // 1. Primary (Version + Custom Label) + Status Badges + Secondary (Date, Event, Size) + Note
        JPanel leftP = new JPanel(new BorderLayout(12, 0));
        leftP.setOpaque(false);

        JPanel iconWrap = new JPanel(new GridBagLayout());
        iconWrap.setOpaque(false);
        Icon rowIcon = FalconIcons.history(isActive ? Colors.PRIMARY : Colors.MUTED, 16);
        JLabel icon = new JLabel(rowIcon);
        iconWrap.add(icon);
        leftP.add(iconWrap, BorderLayout.WEST);

        JPanel textP = new JPanel();
        textP.setLayout(new BoxLayout(textP, BoxLayout.Y_AXIS));
        textP.setOpaque(false);

        JPanel titleRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        titleRow.setOpaque(false);
        titleRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        titleRow.setBorder(new EmptyBorder(0, -6, 0, 0));

        JLabel vName = new JLabel("Version " + backup.getVersion());
        vName.setFont(Fonts.BODY.deriveFont(Font.BOLD, 13f));
        vName.setForeground(Colors.TEXT);
        titleRow.add(vName);

        if (backup.getLabel() != null && !backup.getLabel().isBlank()) {
            JLabel customLabel = new JLabel("\u2014  " + backup.getLabel());
            customLabel.setFont(Fonts.BODY.deriveFont(Font.PLAIN, 13f));
            customLabel.setForeground(Colors.TEXT);
            customLabel.setBorder(new EmptyBorder(0, 0, 0, 4));
            customLabel.setToolTipText("Label: " + backup.getLabel());
            titleRow.add(customLabel);
        }

        if (isActive) {
            titleRow.add(createVersionBadge("Active", Colors.PRIMARY_SOFT, Colors.PRIMARY, null, null));
        }
        if (isLatest) {
            titleRow.add(createVersionBadge("Latest", Colors.SUCCESS_BG, Colors.SUCCESS, null, null));
        }
        if (backup.isPinned()) {
            titleRow.add(createVersionBadge("Pinned", Colors.WARNING_BG, Colors.WARNING, null,
                FalconIcons.pin(Colors.WARNING, 10)));
        }

        JPanel subRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        subRow.setOpaque(false);
        subRow.setAlignmentX(Component.LEFT_ALIGNMENT);

        String d = backup.getCreatedAt() != null ? backup.getCreatedAt() : "";
        if (d.length() > 16) d = d.substring(0, 16);
        String eventDisplay = friendlyEventType(backup.getEventType());
        Long sizeBytes = resolveVersionFileSize(backup, isLatest);
        String sizeText = formatFileSize(sizeBytes);

        StringBuilder metaBuilder = new StringBuilder();
        if (!d.isEmpty()) {
            metaBuilder.append(d).append("   \u00B7   ");
        }
        metaBuilder.append(eventDisplay).append("   \u00B7   ").append(sizeText);

        JLabel timeLbl = new JLabel(metaBuilder.toString());
        timeLbl.setFont(Fonts.CAPTION);
        timeLbl.setForeground(Colors.SUBTEXT);
        subRow.add(timeLbl);

        textP.add(titleRow);
        textP.add(Box.createVerticalStrut(3));
        textP.add(subRow);

        if (hasNote) {
            textP.add(Box.createVerticalStrut(3));
            JLabel noteLbl = new JLabel(backup.getNote());
            noteLbl.setFont(Fonts.CAPTION);
            noteLbl.setForeground(Colors.SUBTEXT);
            noteLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
            noteLbl.setToolTipText(backup.getNote());
            textP.add(noteLbl);
        }

        leftP.add(textP, BorderLayout.CENTER);
        leftP.setMinimumSize(new Dimension(280, cardHeight - 16));
        leftP.setPreferredSize(new Dimension(440, cardHeight - 16));
        leftP.setMaximumSize(new Dimension(Integer.MAX_VALUE, cardHeight));
        row.add(leftP);

        // Flexible spacing pushing action buttons to the right
        row.add(Box.createHorizontalGlue());

        // 2. Actions (Right): Pin/Unpin (ghost), Label (ghost), Compare (outline), Restore (primary/ghost), Remove (destructive)
        int btnVerticalPad = Math.max(4, (cardHeight - 16 - 30) / 2);
        JPanel rightP = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, btnVerticalPad)) {
            @Override
            protected void paintComponent(Graphics g) {
                super.paintComponent(g);
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setColor(Colors.BORDER_SUBTLE);
                int h = getHeight();
                if (h > 20) {
                    g2.drawLine(2, 8, 2, h - 8);
                }
                g2.dispose();
            }
        };
        rightP.setOpaque(false);

        FalconButton pinBtn = new FalconButton(backup.isPinned() ? "Unpin" : "Pin", false);
        pinBtn.setGhost(true);
        if (backup.isPinned()) {
            pinBtn.setForeground(Colors.WARNING);
        }
        pinBtn.setBorder(new EmptyBorder(4, 10, 4, 10));
        pinBtn.setPreferredSize(new Dimension(64, 30));
        pinBtn.setFont(Fonts.LABEL.deriveFont(12f));
        pinBtn.setToolTipText(backup.isPinned() ? "Unpin this version from retention protection" : "Pin this version to protect it from automatic deletion");
        pinBtn.addActionListener(e -> handleTogglePin(backup, pinBtn));
        rightP.add(pinBtn);

        FalconButton labelBtn = new FalconButton("Label", false);
        labelBtn.setGhost(true);
        labelBtn.setBorder(new EmptyBorder(4, 10, 4, 10));
        labelBtn.setPreferredSize(new Dimension(62, 30));
        labelBtn.setFont(Fonts.LABEL.deriveFont(12f));
        labelBtn.setToolTipText("Edit custom label and note for this version");
        labelBtn.addActionListener(e -> handleEditVersion(backup));
        rightP.add(labelBtn);

        FalconButton compBtn = new FalconButton("Compare", false);
        compBtn.setBorder(new EmptyBorder(4, 10, 4, 10));
        compBtn.setPreferredSize(new Dimension(80, 30));
        compBtn.setFont(Fonts.LABEL.deriveFont(12f));
        compBtn.setToolTipText("Compare differences with working file or another version");
        compBtn.addActionListener(e -> handleCompareVersion(backup));
        rightP.add(compBtn);

        FalconButton resBtn = new FalconButton("Restore", !isActive);
        resBtn.setBorder(new EmptyBorder(4, 10, 4, 10));
        resBtn.setPreferredSize(new Dimension(78, 30));
        resBtn.setFont(Fonts.LABEL.deriveFont(12f));
        if (isActive) {
            resBtn.setGhost(true);
            resBtn.setEnabled(false);
            resBtn.setToolTipText("This version is currently active in your working directory.");
        } else {
            resBtn.setToolTipText("Restore this version to your working directory");
            resBtn.addActionListener(e -> handleRestore(backup, resBtn));
        }
        rightP.add(resBtn);

        boolean isSoleVersion = (isFirst && isLast) || (currentFileBackups != null && currentFileBackups.size() <= 1);
        FalconButton removeBtn = new FalconButton("Remove", false);
        removeBtn.setDestructive(true);
        removeBtn.setGhost(true);
        removeBtn.setBorder(new EmptyBorder(4, 10, 4, 10));
        removeBtn.setPreferredSize(new Dimension(76, 30));
        removeBtn.setFont(Fonts.LABEL.deriveFont(12f));
        if (isActive) {
            removeBtn.setEnabled(false);
            removeBtn.setToolTipText("Active version cannot be removed. Switch or restore another version first.");
        } else if (isSoleVersion) {
            removeBtn.setEnabled(false);
            removeBtn.setToolTipText("Cannot remove the only remaining recoverable version of this file.");
        } else {
            removeBtn.setEnabled(true);
            removeBtn.setToolTipText(backup.isPinned()
                ? "Remove this pinned version (requires explicit confirmation)"
                : "Permanently remove this version snapshot");
            removeBtn.addActionListener(e -> handleRemoveVersion(backup, removeBtn));
        }
        rightP.add(removeBtn);

        rightP.setMinimumSize(new Dimension(396, cardHeight - 16));
        rightP.setPreferredSize(new Dimension(402, cardHeight - 16));
        rightP.setMaximumSize(new Dimension(416, cardHeight));
        row.add(rightP);

        // Right-click context menu for additional accessibility
        JPopupMenu contextMenu = new JPopupMenu();

        JMenuItem viewMenuItem = new JMenuItem("Preview Version " + backup.getVersion());
        viewMenuItem.addActionListener(e -> handlePreviewVersion(backup, isLatest));
        contextMenu.add(viewMenuItem);

        contextMenu.addSeparator();

        JMenuItem removeMenuItem = new JMenuItem(backup.isPinned() ? "Remove Version " + backup.getVersion() + " (Pinned)" : "Remove Version " + backup.getVersion());
        if (isActive) {
            removeMenuItem.setEnabled(false);
            removeMenuItem.setText("Cannot Remove (Active Version)");
        } else if (isSoleVersion) {
            removeMenuItem.setEnabled(false);
            removeMenuItem.setText("Cannot Remove (Sole Version)");
        } else {
            removeMenuItem.addActionListener(e -> handleRemoveVersion(backup, removeBtn));
        }
        contextMenu.add(removeMenuItem);

        contextMenu.addSeparator();

        JMenuItem compareMenuItem = new JMenuItem("Compare Version " + backup.getVersion());
        compareMenuItem.addActionListener(e -> handleCompareVersion(backup));
        contextMenu.add(compareMenuItem);

        JMenuItem pinMenuItem = new JMenuItem(backup.isPinned() ? "Unpin Version " + backup.getVersion() : "Pin Version " + backup.getVersion());
        pinMenuItem.addActionListener(e -> handleTogglePin(backup, pinBtn));
        contextMenu.add(pinMenuItem);

        JMenuItem labelMenuItem = new JMenuItem("Edit Label & Note");
        labelMenuItem.addActionListener(e -> handleEditVersion(backup));
        contextMenu.add(labelMenuItem);

        if (!isActive) {
            JMenuItem restoreMenuItem = new JMenuItem("Restore Version " + backup.getVersion());
            restoreMenuItem.addActionListener(e -> handleRestore(backup, resBtn));
            contextMenu.add(restoreMenuItem);
        }

        row.setComponentPopupMenu(contextMenu);

        return row;
    }

    private void handlePreviewVersion(Backup backup, boolean isLatest) {
        Window owner = SwingUtilities.getWindowAncestor(this);
        ViewVersionDialog dlg = new ViewVersionDialog(owner, backup, isLatest, backupService,
            () -> handleRestore(backup, new FalconButton("Restore", true)));
        dlg.setVisible(true);
    }

    private void setupSnapshotDetailPanel() {
        snapshotDetailPanel = new JPanel(new BorderLayout());
        snapshotDetailPanel.setOpaque(true);
        snapshotDetailPanel.setBackground(Colors.BACKGROUND);

        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(true);
        header.setBackground(Colors.CARD);
        header.setBorder(BorderFactory.createCompoundBorder(
            new MatteBorder(0, 0, 1, 0, Colors.BORDER),
            new EmptyBorder(16, 28, 16, 28)
        ));

        JPanel headerLeft = new JPanel();
        headerLeft.setLayout(new BoxLayout(headerLeft, BoxLayout.Y_AXIS));
        headerLeft.setOpaque(false);

        JPanel backRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        backRow.setOpaque(false);
        backRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        backRow.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        JLabel backIcon = new JLabel(FalconIcons.backArrow(Colors.PRIMARY, 14));
        backIcon.setBorder(new EmptyBorder(0, 0, 0, 6));

        JLabel backLabel = new JLabel("Back to Repository");
        backLabel.setFont(Fonts.LABEL);
        backLabel.setForeground(Colors.PRIMARY);
        backRow.add(backIcon);
        backRow.add(backLabel);
        
        backRow.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) { cardLayout.show(contentArea, "LIST"); }
            @Override
            public void mouseEntered(MouseEvent e) { backLabel.setText("<html><u>Back to Repository</u></html>"); }
            @Override
            public void mouseExited(MouseEvent e) { backLabel.setText("Back to Repository"); }
        });

        headerLeft.add(backRow);
        headerLeft.add(Box.createVerticalStrut(16));

        snapshotHeaderTitle = new JLabel("Checkpoint Details");
        snapshotHeaderTitle.setFont(Fonts.TITLE.deriveFont(20f));
        snapshotHeaderTitle.setForeground(Colors.TEXT);
        snapshotHeaderTitle.setAlignmentX(Component.LEFT_ALIGNMENT);
        headerLeft.add(snapshotHeaderTitle);
        headerLeft.add(Box.createVerticalStrut(4));

        snapshotHeaderContext = new JLabel("");
        snapshotHeaderContext.setFont(Fonts.BODY);
        snapshotHeaderContext.setForeground(Colors.SUBTEXT);
        snapshotHeaderContext.setAlignmentX(Component.LEFT_ALIGNMENT);
        headerLeft.add(snapshotHeaderContext);

        header.add(headerLeft, BorderLayout.CENTER);
        
        JPanel actionsRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 16));
        actionsRow.setOpaque(false);
        
        deleteSnapshotBtn = new FalconButton("Delete");
        deleteSnapshotBtn.setPrimary(false);
        deleteSnapshotBtn.addActionListener(e -> handleDeleteSnapshot());
        
        restoreSnapshotBtn = new FalconButton("Restore Entire Checkpoint");
        restoreSnapshotBtn.setPrimary(true);
        restoreSnapshotBtn.addActionListener(e -> handleRestoreSnapshot());
        
        actionsRow.add(deleteSnapshotBtn);
        actionsRow.add(restoreSnapshotBtn);
        header.add(actionsRow, BorderLayout.EAST);

        snapshotDetailPanel.add(header, BorderLayout.NORTH);

        snapshotDetailContent = new JPanel();
        snapshotDetailContent.setLayout(new BoxLayout(snapshotDetailContent, BoxLayout.Y_AXIS));
        snapshotDetailContent.setOpaque(false);
        snapshotDetailContent.setBorder(new EmptyBorder(20, 28, 24, 28));

        JScrollPane scrollPane = new JScrollPane(snapshotDetailContent);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        scrollPane.setOpaque(false);
        scrollPane.getViewport().setOpaque(false);

        snapshotDetailPanel.add(scrollPane, BorderLayout.CENTER);
    }

    private JPanel createEmptyStateCard(String msg) {
        JPanel card = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 12));
        card.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(Colors.BORDER, 1),
            new EmptyBorder(8, 12, 8, 12)
        ));
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        
        JLabel label = new JLabel(msg);
        label.setFont(Fonts.BODY);
        label.setForeground(Colors.SUBTEXT);
        card.add(label);
        return card;
    }

    private void loadFiles() {
        listContent.removeAll();
        listContent.revalidate();
        listContent.repaint();

        new SwingWorker<Object[], Void>() {
            @Override
            protected Object[] doInBackground() throws Exception {
                List<Folder> folders = folderService.getFoldersForUser(userId);
                List<Backup> backups = backupService.getBackupsForUser(userId);
                List<Snapshot> snapshots = snapshotService.getAllSnapshotsForUser(userId);
                var catalog = backupService.getCloudCatalog();
                List<BackupCatalogService.Version> cloudVersions = List.of();
                if (catalog != null) {
                    var localObjects = new java.util.HashSet<String>();
                    for (Backup backup : backups) {
                        if (backup.getRemotePath() != null) localObjects.add(backup.getRemotePath());
                    }
                    cloudVersions = catalog.refresh(userId, folders, backups).stream()
                            .filter(version -> !localObjects.contains(version.objectKey()))
                            .toList();
                }
                return new Object[]{folders, backups, snapshots, cloudVersions};
            }

            @Override
            @SuppressWarnings("unchecked")
            protected void done() {
                try {
                    Object[] result = get();
                    List<Folder> folders = (List<Folder>) result[0];
                    List<Backup> backups = (List<Backup>) result[1];
                    List<Snapshot> snapshots = (List<Snapshot>) result[2];
                    cloudOnlyVersions = (List<BackupCatalogService.Version>) result[3];

                    renderFileList(folders, backups, snapshots);
                } catch (Exception e) {
                    FailureLog.exception("MyFilesPanel", e);
                    showErrorState();
                }
            }
        }.execute();
    }


    public JPanel getVersionContent() { return versionContent; }
    public List<Backup> getCurrentFileBackups() { return currentFileBackups; }

    public void showVersions(String fileName, List<Backup> fileBackups, int versionCount, String folderName) {
        List<Backup> sortedBackups = fileBackups != null ? sortBackupsNewestFirst(fileBackups) : new ArrayList<>();
        this.currentVersionFileName = fileName;
        this.currentVersionFolderName = folderName;
        this.currentFileBackups = sortedBackups;

        versionHeaderTitle.setText(fileName != null ? fileName : "File History");
        versionHeaderTitle.setToolTipText(fileName);
        String folderDisplay = (folderName != null && !folderName.isBlank()) ? "Repository: " + folderName : "Repository";
        versionHeaderContext.setText(folderDisplay);
        if (!sortedBackups.isEmpty() && sortedBackups.get(0).getOriginalPath() != null) {
            versionHeaderContext.setToolTipText(sortedBackups.get(0).getOriginalPath());
        } else {
            versionHeaderContext.setToolTipText(folderDisplay);
        }
        String vText = versionCount == 1 ? "1 version" : versionCount + " versions";
        versionHeaderSubtitle.setText(vText);
        versionContent.removeAll();

        int maxVersion = 0;
        for (Backup b : sortedBackups) {
            if (b.getVersion() > maxVersion) maxVersion = b.getVersion();
        }

        boolean isFirst = true;
        for (Backup b : sortedBackups) {
            boolean isLatestCreated = (b.getVersion() == maxVersion);
            versionContent.add(createVersionRow(b, isLatestCreated, isFirst, b == sortedBackups.get(sortedBackups.size() - 1)));
            isFirst = false;
        }

        versionContent.revalidate();
        versionContent.repaint();
        versionPanel.revalidate();
        versionPanel.repaint();
        cardLayout.show(contentArea, "VERSIONS");
    }


    private void showSnapshotDetails(Snapshot snapshot, String folderName) {
        currentSnapshot = snapshot;
        snapshotHeaderTitle.setText(snapshot.getName());
        
        String dateStr = snapshot.getCreatedAt();
        if (dateStr.length() > 16) dateStr = dateStr.substring(0, 16);
        snapshotHeaderContext.setText(folderName + " \u00B7 Created " + dateStr);
        
        snapshotDetailContent.removeAll();
        
        new SwingWorker<List<Backup>, Void>() {
            @Override
            protected List<Backup> doInBackground() throws Exception {
                return snapshotService.getSnapshotFiles(snapshot.getId(), userId);
            }
            @Override
            protected void done() {
                try {
                    List<Backup> files = get();
                    String subText = files.size() == 1 ? "1 file" : files.size() + " files";
                    snapshotHeaderSubtitle.setText(subText);
                    
                    if (files.isEmpty()) {
                        snapshotDetailContent.add(createEmptyStateCard("No files in this checkpoint."));
                    } else {
                        for (Backup b : files) {
                            snapshotDetailContent.add(createVersionRow(b, false, false, false));
                            snapshotDetailContent.add(Box.createVerticalStrut(8));
                        }
                    }
                    snapshotDetailContent.revalidate();
                    snapshotDetailContent.repaint();
                    cardLayout.show(contentArea, "SNAPSHOT_DETAILS");
                } catch (Exception e) {
                    FailureLog.exception("MyFilesPanel", e);
                    showErrorState();
                }
            }
        }.execute();
    }


    public JDialog buildCreateSnapshotDialog(int folderId) {
        return buildCreateSnapshotDialog(folderId, null);
    }

    public JDialog buildCreateSnapshotDialog(int folderId, String preselectedFilePath) {
        JDialog dialog = new JDialog((Frame) SwingUtilities.getWindowAncestor(this), "Create Checkpoint", true);
        dialog.setLayout(new BorderLayout());
        dialog.getContentPane().setBackground(Colors.BACKGROUND);
        dialog.setSize(520, 520);
        dialog.setLocationRelativeTo(this);
        dialog.setResizable(false);

        // Header Panel
        JPanel headerPanel = new JPanel();
        headerPanel.setLayout(new BoxLayout(headerPanel, BoxLayout.Y_AXIS));
        headerPanel.setOpaque(false);
        headerPanel.setBorder(new EmptyBorder(24, 32, 20, 32));

        JLabel titleLabel = new JLabel("Checkpoint");
        titleLabel.setFont(Fonts.TITLE.deriveFont(24f));
        titleLabel.setForeground(Colors.TEXT);
        titleLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        
        JLabel subtitleLabel = new JLabel("Create a named recovery point for this repository.");
        subtitleLabel.setFont(Fonts.BODY);
        subtitleLabel.setForeground(Colors.SUBTEXT);
        subtitleLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        headerPanel.add(titleLabel);
        headerPanel.add(Box.createVerticalStrut(6));
        headerPanel.add(subtitleLabel);

        // Form Panel
        JPanel formPanel = new JPanel();
        formPanel.setLayout(new BoxLayout(formPanel, BoxLayout.Y_AXIS));
        formPanel.setBorder(new EmptyBorder(0, 32, 24, 32));
        formPanel.setOpaque(false);

        // Scope selection
        JLabel scopeLabel = new JLabel("Checkpoint Scope");
        scopeLabel.setFont(Fonts.LABEL);
        scopeLabel.setForeground(Colors.TEXT);
        scopeLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        boolean isPreselectedFile = (preselectedFilePath != null && !preselectedFilePath.isBlank());
        JRadioButton folderScopeRadio = new JRadioButton("Folder / Project Checkpoint (Full repository state)", !isPreselectedFile);
        JRadioButton fileScopeRadio = new JRadioButton(isPreselectedFile ? "File Checkpoint: " + Paths.get(preselectedFilePath).getFileName().toString() : "File Checkpoint (Single file)", isPreselectedFile);
        folderScopeRadio.setFont(Fonts.BODY.deriveFont(12f));
        folderScopeRadio.setForeground(Colors.TEXT);
        folderScopeRadio.setOpaque(false);
        fileScopeRadio.setFont(Fonts.BODY.deriveFont(12f));
        fileScopeRadio.setForeground(Colors.TEXT);
        fileScopeRadio.setOpaque(false);
        ButtonGroup scopeBtnGroup = new ButtonGroup();
        scopeBtnGroup.add(folderScopeRadio);
        scopeBtnGroup.add(fileScopeRadio);

        formPanel.add(scopeLabel);
        formPanel.add(Box.createVerticalStrut(4));
        formPanel.add(folderScopeRadio);
        formPanel.add(fileScopeRadio);
        formPanel.add(Box.createVerticalStrut(14));

        JLabel nameLabel = new JLabel("Checkpoint Name *");
        nameLabel.setFont(Fonts.LABEL);
        nameLabel.setForeground(Colors.TEXT);
        nameLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        
        com.falcon.components.inputs.FalconTextField nameField = new com.falcon.components.inputs.FalconTextField("e.g. Before refactoring auth");
        nameField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        nameField.setPreferredSize(new Dimension(0, 40));
        nameField.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel descLabel = new JLabel("Description");
        descLabel.setFont(Fonts.LABEL);
        descLabel.setForeground(Colors.TEXT);

        JLabel wordCountLabel = new JLabel("0/80 words");
        wordCountLabel.setFont(Fonts.CAPTION);
        wordCountLabel.setForeground(Colors.SUBTEXT);

        JPanel descHeader = new JPanel(new BorderLayout());
        descHeader.setOpaque(false);
        descHeader.setAlignmentX(Component.LEFT_ALIGNMENT);
        descHeader.setMaximumSize(new Dimension(Integer.MAX_VALUE, 20));
        descHeader.add(descLabel, BorderLayout.WEST);
        descHeader.add(wordCountLabel, BorderLayout.EAST);
        
        // Multi-line Description
        JTextArea descArea = new JTextArea();
        descArea.setFont(Fonts.BODY);
        descArea.setForeground(Colors.TEXT);
        descArea.setBackground(Colors.INPUT_BG);
        descArea.setCaretColor(Colors.PRIMARY);
        descArea.setLineWrap(true);
        descArea.setWrapStyleWord(true);
        descArea.setMargin(new Insets(12, 14, 12, 14));

        ((AbstractDocument) descArea.getDocument()).setDocumentFilter(new WordLimitFilter(80));
        descArea.getDocument().addDocumentListener(new DocumentListener() {
            private void update() {
                int count = countWords(descArea.getText());
                wordCountLabel.setText(count + "/80 words");
            }
            public void insertUpdate(DocumentEvent e) { update(); }
            public void removeUpdate(DocumentEvent e) { update(); }
            public void changedUpdate(DocumentEvent e) { update(); }
        });
        
        JScrollPane descScroll = new JScrollPane(descArea);
        descScroll.setBorder(BorderFactory.createCompoundBorder(
            new LineBorder(Colors.BORDER, 1, true),
            BorderFactory.createEmptyBorder()
        ));
        descScroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        descScroll.setPreferredSize(new Dimension(0, 95));
        descScroll.setMaximumSize(new Dimension(Integer.MAX_VALUE, 95));
        
        // Focus state styling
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

        JLabel errorLabel = new JLabel(" ");
        errorLabel.setFont(Fonts.CAPTION);
        errorLabel.setForeground(Colors.ERROR);
        errorLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        formPanel.add(nameLabel);
        formPanel.add(Box.createVerticalStrut(8));
        formPanel.add(nameField);
        formPanel.add(Box.createVerticalStrut(20));
        formPanel.add(descHeader);
        formPanel.add(Box.createVerticalStrut(8));
        formPanel.add(descScroll);
        formPanel.add(Box.createVerticalStrut(4));
        formPanel.add(errorLabel);

        // Main Wrapper
        JPanel mainWrapper = new JPanel(new BorderLayout());
        mainWrapper.setOpaque(false);
        mainWrapper.add(headerPanel, BorderLayout.NORTH);
        mainWrapper.add(formPanel, BorderLayout.CENTER);

        // Footer Panel
        JPanel footerPanel = new JPanel(new BorderLayout());
        footerPanel.setOpaque(true);
        footerPanel.setBackground(Colors.CARD);
        footerPanel.setBorder(BorderFactory.createCompoundBorder(
            new MatteBorder(1, 0, 0, 0, Colors.BORDER),
            new EmptyBorder(16, 32, 16, 32)
        ));

        FalconButton doneBtn = new FalconButton("Done");
        doneBtn.setPrimary(true);
        doneBtn.setPreferredSize(new Dimension(100, 36));

        FalconButton cancelBtn = new FalconButton("Cancel");
        cancelBtn.setPrimary(false);
        cancelBtn.setPreferredSize(new Dimension(100, 36));
        cancelBtn.addActionListener(e -> dialog.dispose());
        
        doneBtn.addActionListener(e -> {
            String name = nameField.getText().trim();
            if (name.equals("e.g. Before refactoring auth")) name = "";
            String desc = descArea.getText().trim();
            
            if (name.isEmpty()) {
                errorLabel.setText("Checkpoint name is required.");
                nameField.requestFocus();
                return;
            }

            int words = countWords(desc);
            if (words > 80) {
                errorLabel.setText("Description cannot exceed 80 words.");
                descArea.requestFocus();
                return;
            }

            errorLabel.setText(" ");
            dialog.dispose();
            
            final String finalName = name;
            new SwingWorker<Snapshot, Void>() {
                @Override
                protected Snapshot doInBackground() throws Exception {
                    if (fileScopeRadio.isSelected() && isPreselectedFile) {
                        return snapshotService.createFileCheckpoint(userId, folderId, Paths.get(preselectedFilePath), finalName, desc.isEmpty() ? null : desc);
                    }
                    return snapshotService.createSnapshot(userId, folderId, finalName, desc.isEmpty() ? null : desc);
                }
                @Override
                protected void done() {
                    try {
                        Snapshot created = get();
                        if (created != null) {
                            loadFiles();
                            if (onCheckpointCreated != null) {
                                try {
                                    onCheckpointCreated.run();
                                } catch (Exception ignored) {}
                            }
                        } else {
                            JOptionPane.showMessageDialog(MyFilesPanel.this, 
                                "Failed to create checkpoint. The name might be a duplicate.", 
                                "Error", JOptionPane.ERROR_MESSAGE);
                        }
                    } catch (Exception ex) {
                        if (ex.getCause() instanceof com.falcon.exceptions.LimitExceededException) {
                            JOptionPane.showMessageDialog(MyFilesPanel.this,
                                UserErrors.failed("Create checkpoint", UserErrors.CHECKPOINT_LIMIT, ex),
                                "Upgrade Required",
                                JOptionPane.WARNING_MESSAGE);
                        } else {
                            JOptionPane.showMessageDialog(MyFilesPanel.this, 
                                UserErrors.failed("Create checkpoint", "Couldn't create the checkpoint. Try again.", ex),
                                "Error", JOptionPane.ERROR_MESSAGE);
                        }
                    }
                }
            }.execute();
        });

        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        buttonPanel.setOpaque(false);
        buttonPanel.add(doneBtn);
        buttonPanel.add(cancelBtn);

        footerPanel.add(buttonPanel, BorderLayout.EAST);
        
        dialog.add(mainWrapper, BorderLayout.CENTER);
        dialog.add(footerPanel, BorderLayout.SOUTH);
        
        // Add Enter key listener
        nameField.addActionListener(e -> doneBtn.doClick());

        return dialog;
    }

    private void handleCreateSnapshot(int folderId) {
        JDialog dialog = buildCreateSnapshotDialog(folderId);
        dialog.setVisible(true);
    }

    private void handleDeleteSnapshot() {
        if (currentSnapshot == null) return;
        
        int confirm = JOptionPane.showConfirmDialog(this, 
            "Are you sure you want to delete this snapshot?\nOriginal backed up files will NOT be deleted.", 
            "Delete Snapshot", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            
        if (confirm == JOptionPane.YES_OPTION) {
            deleteSnapshotBtn.setEnabled(false);
            new SwingWorker<Boolean, Void>() {
                @Override
                protected Boolean doInBackground() throws Exception {
                    return snapshotService.deleteSnapshot(currentSnapshot.getId(), userId);
                }
                @Override
                protected void done() {
                    deleteSnapshotBtn.setEnabled(true);
                    try {
                        if (get()) {
                            loadFiles();
                            cardLayout.show(contentArea, "LIST");
                            if (onCheckpointCreated != null) {
                                try {
                                    onCheckpointCreated.run();
                                } catch (Exception ignored) {}
                            }
                        } else {
                            JOptionPane.showMessageDialog(MyFilesPanel.this, "Failed to delete snapshot.", "Error", JOptionPane.ERROR_MESSAGE);
                        }
                    } catch (Exception e) {
                        FailureLog.exception("MyFilesPanel", e);
                    }
                }
            }.execute();
        }
    }


    private void handleRestoreSnapshot() {
        if (currentSnapshot == null) return;

        String[] options = {"Exact Restore (Default)", "Restore Saved Items Only", "Cancel"};
        int choice = JOptionPane.showOptionDialog(this,
            "Choose restore mode for checkpoint \"" + currentSnapshot.getName() + "\":\n\n" +
            "• Exact Restore: Restores captured files & directory structure; removes uncaptured files created later inside this scope.\n" +
            "• Restore Saved Items Only: Restores captured items; leaves later-created items untouched.\n\n" +
            "A temporary recovery copy of affected files will be preserved before restoring.",
            "Restore Checkpoint Mode",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.QUESTION_MESSAGE,
            null,
            options,
            options[0]
        );

        if (choice != 0 && choice != 1) {
            return;
        }

        SnapshotService.RestoreMode mode = (choice == 0)
                ? SnapshotService.RestoreMode.EXACT
                : SnapshotService.RestoreMode.SAVED_ONLY;

        restoreSnapshotBtn.setEnabled(false);
        restoreSnapshotBtn.setText("Restoring...");
        deleteSnapshotBtn.setEnabled(false);

        new SwingWorker<SnapshotService.RestoreResult, Void>() {
            @Override
            protected SnapshotService.RestoreResult doInBackground() throws Exception {
                return snapshotService.restoreCheckpoint(
                        currentSnapshot,
                        mode,
                        backupService.getFolderMonitorService(),
                        backupService
                );
            }

            @Override
            protected void done() {
                restoreSnapshotBtn.setEnabled(true);
                restoreSnapshotBtn.setText("Restore Entire Checkpoint");
                deleteSnapshotBtn.setEnabled(true);

                try {
                    SnapshotService.RestoreResult result = get();
                    if (result.isSuccess()) {
                        JOptionPane.showMessageDialog(MyFilesPanel.this,
                            "Checkpoint restored successfully (" + mode.name() + ").\n\n" +
                            "Files replaced: " + result.getReplacedCount() + "\n" +
                            "Files added: " + result.getAddedCount() + "\n" +
                            "Items removed: " + result.getDeletedCount(),
                            "Restore Complete",
                            JOptionPane.INFORMATION_MESSAGE);
                        loadFiles();
                        cardLayout.show(contentArea, "LIST");
                    } else {
                        JOptionPane.showMessageDialog(MyFilesPanel.this,
                            "Couldn't restore the checkpoint. Your files were kept.",
                            "Restore Error",
                            JOptionPane.ERROR_MESSAGE);
                        loadFiles();
                    }
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(MyFilesPanel.this,
                        UserErrors.failed("Restore checkpoint", "Couldn't restore the checkpoint. Try again.", ex),
                        "Restore Error",
                        JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void handleRestore(Backup backup, FalconButton restoreBtn) {
        int confirm = JOptionPane.showConfirmDialog(this,
            "Are you sure you want to restore " + backup.getFileName() + " to version " + backup.getVersion() + "?\n\n" +
            "The working file will be updated to Version " + backup.getVersion() + " and marked active.\nNo new version will be created.",
            "Confirm Restore",
            JOptionPane.YES_NO_OPTION,
            JOptionPane.QUESTION_MESSAGE);

        if (confirm != JOptionPane.YES_OPTION) {
            return;
        }

        restoreBtn.setEnabled(false);
        restoreBtn.setText("Restoring...");

        new SwingWorker<Boolean, Void>() {
            @Override
            protected Boolean doInBackground() throws Exception {
                return backupService.restoreBackup(backup);
            }

            @Override
            protected void done() {
                try {
                    boolean success = get();
                    if (success) {
                        JOptionPane.showMessageDialog(MyFilesPanel.this,
                            "Version " + backup.getVersion() + " of " + backup.getFileName() + " was restored and is now active.",
                            "Restore Successful",
                            JOptionPane.INFORMATION_MESSAGE);
                        if (currentFileBackups != null) {
                            for (Backup b : currentFileBackups) {
                                b.setActive(b.getId() == backup.getId());
                            }
                            showVersions(currentVersionFileName, currentFileBackups, currentFileBackups.size(), currentVersionFolderName);
                        }
                        loadFiles();
                    } else {
                        var stage = backupService.getLastRestoreFailureStage();
                        System.err.println("[FALCON] Restore backup failed. Stage=" + stage);
                        String failureMsg = UserErrors.restore(stage);

                        JOptionPane.showMessageDialog(MyFilesPanel.this,
                            failureMsg,
                            "Restore Failed",
                            JOptionPane.ERROR_MESSAGE);
                        restoreBtn.setEnabled(true);
                        restoreBtn.setText("Restore");
                    }
                } catch (Exception ex) {
                    FailureLog.exception("MyFilesPanel", ex);
                    JOptionPane.showMessageDialog(MyFilesPanel.this,
                        "An error occurred while restoring the file.",
                        "Error",
                        JOptionPane.ERROR_MESSAGE);
                    restoreBtn.setEnabled(true);
                    restoreBtn.setText("Restore");
                }
            }
        }.execute();
    }


    private void handleEditVersion(Backup backup) {
        JPanel panel = new JPanel(new BorderLayout(0, 10));
        panel.setOpaque(false);

        JPanel labelPanel = new JPanel(new BorderLayout(0, 4));
        labelPanel.setOpaque(false);
        JLabel lblTitle = new JLabel("Label (optional):");
        lblTitle.setFont(Fonts.LABEL);
        lblTitle.setForeground(Colors.TEXT);
        labelPanel.add(lblTitle, BorderLayout.NORTH);
        JTextField labelField = new JTextField(backup.getLabel() == null ? "" : backup.getLabel());
        labelField.setFont(Fonts.BODY);
        labelField.setBackground(Colors.INPUT_BG);
        labelField.setForeground(Colors.TEXT);
        labelField.setCaretColor(Colors.TEXT);
        labelField.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Colors.BORDER, 1),
            new EmptyBorder(6, 10, 6, 10)
        ));
        labelPanel.add(labelField, BorderLayout.CENTER);

        JPanel notePanel = new JPanel(new BorderLayout(0, 4));
        notePanel.setOpaque(false);
        JLabel noteTitle = new JLabel("Note (optional):");
        noteTitle.setFont(Fonts.LABEL);
        noteTitle.setForeground(Colors.TEXT);
        notePanel.add(noteTitle, BorderLayout.NORTH);
        JTextArea noteArea = new JTextArea(backup.getNote() == null ? "" : backup.getNote(), 4, 30);
        noteArea.setFont(Fonts.BODY);
        noteArea.setBackground(Colors.INPUT_BG);
        noteArea.setForeground(Colors.TEXT);
        noteArea.setCaretColor(Colors.TEXT);
        noteArea.setLineWrap(true);
        noteArea.setWrapStyleWord(true);
        noteArea.setBorder(new EmptyBorder(8, 10, 8, 10));
        JScrollPane noteScroll = new JScrollPane(noteArea);
        noteScroll.setBorder(BorderFactory.createLineBorder(Colors.BORDER, 1));
        noteScroll.getViewport().setBackground(Colors.INPUT_BG);
        notePanel.add(noteScroll, BorderLayout.CENTER);

        panel.add(labelPanel, BorderLayout.NORTH);
        panel.add(notePanel, BorderLayout.CENTER);

        int result = JOptionPane.showConfirmDialog(this, panel, "Edit Version Details",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);

        if (result == JOptionPane.OK_OPTION) {
            String newLabel = labelField.getText().trim();
            if (newLabel.isEmpty()) newLabel = null;
            
            String newNote = noteArea.getText().trim();
            if (newNote.isEmpty()) newNote = null;

            final String fLabel = newLabel;
            final String fNote = newNote;

            new SwingWorker<Boolean, Void>() {
                @Override
                protected Boolean doInBackground() {
                    return backupService.updateVersionMetadata(backup.getId(), userId, fLabel, fNote);
                }

                @Override
                protected void done() {
                    try {
                        if (get()) {
                            backup.setLabel(fLabel);
                            backup.setNote(fNote);
                            
                            // Re-render the version panel
                            if (currentFileBackups != null) {
                                showVersions(currentVersionFileName, currentFileBackups, currentFileBackups.size(), currentVersionFolderName);
                            }
                            // Also reload list content in background so LIST view is fresh when returned to
                            loadFiles();
                        } else {
                            JOptionPane.showMessageDialog(MyFilesPanel.this, "Failed to update version details.", "Error", JOptionPane.ERROR_MESSAGE);
                        }
                    } catch (Exception e) {
                        FailureLog.exception("MyFilesPanel", e);
                    }
                }
            }.execute();
        }
    }



    private void handleTogglePin(Backup backup, FalconButton pinBtn) {
        boolean newPinned = !backup.isPinned();
        pinBtn.setEnabled(false);
        new SwingWorker<Boolean, Void>() {
            @Override
            protected Boolean doInBackground() {
                return backupService.setBackupPinned(backup.getId(), userId, newPinned);
            }

            @Override
            protected void done() {
                try {
                    if (get()) {
                        backup.setPinned(newPinned);
                        if (currentFileBackups != null) {
                            showVersions(currentVersionFileName, currentFileBackups, currentFileBackups.size(), currentVersionFolderName);
                        }
                        loadFiles();
                    } else {
                        JOptionPane.showMessageDialog(MyFilesPanel.this, "Failed to update pin status.", "Error", JOptionPane.ERROR_MESSAGE);
                        pinBtn.setEnabled(true);
                    }
                } catch (Exception e) {
                    FailureLog.exception("MyFilesPanel", e);
                    pinBtn.setEnabled(true);
                }
            }
        }.execute();
    }

    private void handleCompareVersion(Backup target) {
        if (currentFileBackups == null || currentFileBackups.isEmpty()) {
            return;
        }
        if (currentFileBackups.size() == 1) {
            JOptionPane.showMessageDialog(this,
                "Only one version exists for this file. At least two versions are required for comparison.",
                "Version Comparison",
                JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        // Find candidate for comparison: prefer previous version, or latest if target is oldest
        Backup counterpart = null;
        for (int i = 0; i < currentFileBackups.size(); i++) {
            Backup b = currentFileBackups.get(i);
            if (b.getId() == target.getId()) {
                if (i + 1 < currentFileBackups.size()) {
                    counterpart = currentFileBackups.get(i + 1);
                } else if (i - 1 >= 0) {
                    counterpart = currentFileBackups.get(i - 1);
                }
                break;
            }
        }
        if (counterpart == null) {
            counterpart = currentFileBackups.get(0);
        }

        Backup oldVer = target.getVersion() <= counterpart.getVersion() ? target : counterpart;
        Backup newVer = target.getVersion() <= counterpart.getVersion() ? counterpart : target;
        Window owner = SwingUtilities.getWindowAncestor(this);
        VersionCompareDialog dlg = new VersionCompareDialog(owner, oldVer, newVer, backupService);
        dlg.setVisible(true);
    }

    private void handleCompareAnyDialog() {
        if (currentFileBackups == null || currentFileBackups.size() < 2) {
            JOptionPane.showMessageDialog(this,
                "At least two versions are needed to compare.",
                "Compare Versions",
                JOptionPane.INFORMATION_MESSAGE);
            return;
        }

        JComboBox<Backup> boxA = new JComboBox<>(currentFileBackups.toArray(new Backup[0]));
        JComboBox<Backup> boxB = new JComboBox<>(currentFileBackups.toArray(new Backup[0]));
        boxA.setFont(Fonts.BODY);
        boxA.setBackground(Colors.INPUT_BG);
        boxA.setForeground(Colors.TEXT);
        boxB.setFont(Fonts.BODY);
        boxB.setBackground(Colors.INPUT_BG);
        boxB.setForeground(Colors.TEXT);
        boxB.setSelectedIndex(0);
        if (currentFileBackups.size() > 1) {
            boxA.setSelectedIndex(1);
        }

        DefaultListCellRenderer renderer = new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> list, Object value, int index, boolean isSelected, boolean cellHasFocus) {
                super.getListCellRendererComponent(list, value, index, isSelected, cellHasFocus);
                if (!isSelected) {
                    setBackground(Colors.CARD);
                    setForeground(Colors.TEXT);
                }
                if (value instanceof Backup b) {
                    String lbl = (b.getLabel() != null && !b.getLabel().isBlank()) ? " (" + b.getLabel() + ")" : "";
                    String pin = b.isPinned() ? " [Pinned]" : "";
                    setText("Version " + b.getVersion() + lbl + pin + " - " + b.getCreatedAt());
                }
                return this;
            }
        };
        boxA.setRenderer(renderer);
        boxB.setRenderer(renderer);

        JPanel panel = new JPanel(new GridLayout(2, 2, 8, 12));
        panel.setOpaque(false);
        JLabel baseLbl = new JLabel("Base Version (A):");
        baseLbl.setFont(Fonts.LABEL);
        baseLbl.setForeground(Colors.TEXT);
        JLabel compLbl = new JLabel("Comparison Version (B):");
        compLbl.setFont(Fonts.LABEL);
        compLbl.setForeground(Colors.TEXT);
        panel.add(baseLbl);
        panel.add(boxA);
        panel.add(compLbl);
        panel.add(boxB);

        int res = JOptionPane.showConfirmDialog(this, panel, "Select Two Versions to Compare",
            JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (res == JOptionPane.OK_OPTION) {
            Backup a = (Backup) boxA.getSelectedItem();
            Backup b = (Backup) boxB.getSelectedItem();
            if (a != null && b != null) {
                Backup oldVer = a.getVersion() <= b.getVersion() ? a : b;
                Backup newVer = a.getVersion() <= b.getVersion() ? b : a;
                Window owner = SwingUtilities.getWindowAncestor(this);
                VersionCompareDialog dlg = new VersionCompareDialog(owner, oldVer, newVer, backupService);
                dlg.setVisible(true);
            }
        }
    }

    private void showErrorState() {
        listContent.removeAll();
        JPanel errorPanel = new JPanel(new GridBagLayout());
        errorPanel.setOpaque(false);
        errorPanel.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel errorLabel = new JLabel("Failed to load your files. Please try again.");
        errorLabel.setFont(Fonts.BODY);
        errorLabel.setForeground(Colors.ERROR);
        errorPanel.add(errorLabel);

        listContent.add(errorPanel);
        listContent.revalidate();
        listContent.repaint();
    }

// Method private String friendlyEventType not found

    public static String formatEventType(String eventType) {
        return friendlyEventType(eventType);
    }

    private static String friendlyEventType(String eventType) {
        if (eventType == null) return "Modified";
        switch (eventType.toUpperCase()) {
            case "CREATED": return "Created";
            case "MODIFIED": return "Modified";
            case "RENAMED": return "Renamed";
            case "DELETED": return "Deleted";
            default: return eventType;
        }
    }



    private void handleRemoveVersion(Backup backup, FalconButton removeBtn) {
        if (backup == null) return;

        // 1. Active version check
        if (backupService.isActiveVersion(backup)) {
            JOptionPane.showMessageDialog(this,
                "Cannot remove Version " + backup.getVersion() + ": it is currently the active version.\n" +
                "To remove this version, restore a different version first.",
                "Cannot Remove Active Version",
                JOptionPane.WARNING_MESSAGE);
            return;
        }

        // 2. Last recoverable version check
        int totalVersions = (currentFileBackups != null) ? currentFileBackups.size() : 1;
        if (totalVersions <= 1) {
            JOptionPane.showMessageDialog(this,
                "Cannot remove Version " + backup.getVersion() + ": it is the only recoverable version remaining for this file.",
                "Cannot Remove Last Version",
                JOptionPane.WARNING_MESSAGE);
            return;
        }

        // 3. Pinning check & confirmation
        boolean forceUnpin = false;
        if (backup.isPinned()) {
            int pinConfirm = JOptionPane.showConfirmDialog(this,
                "Version " + backup.getVersion() + " of " + backup.getFileName() + " is PINNED.\n\n" +
                "Are you sure you want to permanently remove this pinned version?\n" +
                "This action cannot be undone.",
                "Confirm Removal of Pinned Version",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.WARNING_MESSAGE);
            if (pinConfirm != JOptionPane.YES_OPTION) {
                return;
            }
            forceUnpin = true;
        } else {
            int confirm = JOptionPane.showConfirmDialog(this,
                "Are you sure you want to remove Version " + backup.getVersion() + " of " + backup.getFileName() + "?\n\n" +
                "This will delete this version from both your local backups and cloud storage.",
                "Confirm Remove Version",
                JOptionPane.YES_NO_OPTION,
                JOptionPane.QUESTION_MESSAGE);
            if (confirm != JOptionPane.YES_OPTION) {
                return;
            }
        }

        if (removeBtn != null) {
            removeBtn.setEnabled(false);
            removeBtn.setText("Removing...");
        }

        final boolean finalForceUnpin = forceUnpin;
        new SwingWorker<Boolean, Void>() {
            @Override
            protected Boolean doInBackground() {
                return backupService.removeVersion(backup, userId, finalForceUnpin);
            }

            @Override
            protected void done() {
                try {
                    boolean success = get();
                    if (success) {
                        JOptionPane.showMessageDialog(MyFilesPanel.this,
                            "Version " + backup.getVersion() + " of " + backup.getFileName() + " was removed.",
                            "Version Removed",
                            JOptionPane.INFORMATION_MESSAGE);
                        if (currentFileBackups != null) {
                            List<Backup> fresh = backupService.getBackupsForFile(backup.getFolderId(), backup.getOriginalPath());
                            if (fresh != null && !fresh.isEmpty()) {
                                currentFileBackups = fresh;
                            } else {
                                currentFileBackups.removeIf(b -> b.getId() == backup.getId());
                            }
                            showVersions(currentVersionFileName, currentFileBackups, currentFileBackups.size(), currentVersionFolderName);
                        }
                        loadFiles();
                    } else {
                        var stage = backupService.getLastRemoveFailureStage();
                        System.err.println("[FALCON] Remove backup failed. Stage=" + stage);
                        JOptionPane.showMessageDialog(MyFilesPanel.this,
                            UserErrors.removeVersion(stage),
                            "Remove Version Failed",
                            JOptionPane.ERROR_MESSAGE);
                        if (removeBtn != null) {
                            removeBtn.setEnabled(true);
                            removeBtn.setText("Remove");
                        }
                    }
                } catch (Exception ex) {
                    FailureLog.exception("MyFilesPanel", ex);
                    JOptionPane.showMessageDialog(MyFilesPanel.this,
                        UserErrors.failed("Remove backup", UserErrors.removeVersion(null), ex),
                        "Error",
                        JOptionPane.ERROR_MESSAGE);
                    if (removeBtn != null) {
                        removeBtn.setEnabled(true);
                        removeBtn.setText("Remove");
                    }
                }
            }
        }.execute();
    }

}
