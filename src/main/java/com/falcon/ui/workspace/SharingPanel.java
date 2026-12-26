package com.falcon.ui.workspace;

import com.falcon.app.FailureLog;
import com.falcon.ui.UserErrors;















import com.falcon.components.buttons.FalconButton;







import com.falcon.components.inputs.FalconTextField;







import com.falcon.models.Backup;







import com.falcon.models.Share;







import com.falcon.models.Download;







import com.falcon.services.ShareService;







import com.falcon.services.DownloadService;







import com.falcon.ui.theme.Colors;







import com.falcon.ui.theme.Fonts;







import com.falcon.ui.theme.Theme;







import com.falcon.utils.FalconIcons;







import java.awt.*;







import java.awt.datatransfer.StringSelection;







import java.awt.event.ComponentAdapter;







import java.awt.event.ComponentEvent;







import java.awt.event.MouseAdapter;







import java.awt.event.MouseEvent;







import java.io.File;







import java.nio.file.Files;







import java.nio.file.Path;







import java.nio.file.Paths;







import java.time.LocalDateTime;







import java.time.format.DateTimeFormatter;







import java.time.temporal.ChronoUnit;







import java.util.ArrayList;







import java.util.Collections;







import java.util.LinkedHashMap;







import java.util.List;







import java.util.prefs.Preferences;







import java.util.stream.Collectors;







import javax.swing.*;







import javax.swing.border.EmptyBorder;







import javax.swing.border.MatteBorder;







import javax.swing.event.DocumentEvent;







import javax.swing.event.DocumentListener;















public class SharingPanel extends JPanel {







    public enum ViewMode {







        LIST,







        GRID







    }















    private static final String PREF_VIEW_MODE = "falcon.sharing.viewmode";







    private static final Preferences PREFS = Preferences.userNodeForPackage(SharingPanel.class);















    private final ShareService shareService;







    private final DownloadService downloadService = new DownloadService();







    private final int userId;







    private JPanel listArea;







    private JScrollPane scrollPane;







    private int activeTab = 0; // 0=Public, 1=Private, 2=My Shares







    private ViewMode viewMode;







    private List<Share> currentShares = new ArrayList<>();







    private NavTab tabPublic;







    private NavTab tabPrivate;







    private NavTab tabMyShares;







    private ViewToggleButton listToggleBtn;







    private ViewToggleButton gridToggleBtn;















    public SharingPanel(ShareService shareService, int userId) {







        this.shareService = shareService;







        this.userId = userId;







        this.viewMode = loadSavedViewMode();







        setLayout(new BorderLayout());







        setOpaque(false);







        setBorder(new EmptyBorder(0, 0, 0, 0));







        initUI();







    }















    private static ViewMode loadSavedViewMode() {







        try {







            String saved = PREFS.get(PREF_VIEW_MODE, ViewMode.LIST.name());







            return ViewMode.valueOf(saved);







        } catch (Exception e) {







            return ViewMode.LIST;







        }







    }















    private static void saveViewMode(ViewMode mode) {







        if (mode == null) return;







        try {







            PREFS.put(PREF_VIEW_MODE, mode.name());







        } catch (Exception ignored) {}







    }















    public ViewMode getViewMode() {







        return viewMode;







    }















    public boolean isGridView() {







        return viewMode == ViewMode.GRID;







    }















    public void setViewMode(ViewMode mode) {







        if (mode == null || this.viewMode == mode) {







            return;







        }







        this.viewMode = mode;







        saveViewMode(mode);







        if (listToggleBtn != null && gridToggleBtn != null) {







            listToggleBtn.setActive(viewMode == ViewMode.LIST);







            gridToggleBtn.setActive(viewMode == ViewMode.GRID);







        }







        renderShares(currentShares);







    }















    public int getActiveTab() {







        return activeTab;







    }















    public void selectTab(int tabIndex) {







        setTab(tabIndex);







    }















    public List<Share> getCurrentShares() {







        return Collections.unmodifiableList(currentShares);







    }















    private void initUI() {







        JPanel header = new JPanel(new BorderLayout());







        header.setOpaque(false);







        header.setBorder(new EmptyBorder(32, 40, 24, 40));















        JPanel titlePanel = new JPanel();







        titlePanel.setLayout(new BoxLayout(titlePanel, BoxLayout.Y_AXIS));







        titlePanel.setOpaque(false);















        JLabel title = new JLabel("Sharing");







        title.setFont(Fonts.TITLE.deriveFont(26f));







        title.setForeground(Colors.TEXT);















        JLabel subtitle = new JLabel("Share your files and folders with others.");







        subtitle.setFont(Fonts.BODY);







        subtitle.setForeground(Colors.SUBTEXT);















        titlePanel.add(title);







        titlePanel.add(Box.createVerticalStrut(4));







        titlePanel.add(subtitle);















        FalconButton shareBtn = new FalconButton("Share File / Folder", true);







        shareBtn.setName("openShareDialogBtn");







        shareBtn.setPreferredSize(new Dimension(150, 32));







        shareBtn.setFont(Fonts.LABEL.deriveFont(13f));







        shareBtn.addActionListener(e -> showShareDialog());















        JPanel rightHeader = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));







        rightHeader.setOpaque(false);







        rightHeader.add(shareBtn);















        header.add(titlePanel, BorderLayout.WEST);







        header.add(rightHeader, BorderLayout.EAST);















        JPanel tabsWrapper = new JPanel(new BorderLayout());







        tabsWrapper.setOpaque(false);







        tabsWrapper.setBorder(new MatteBorder(0, 0, 1, 0, Colors.BORDER));















        JPanel tabsLeftContainer = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));







        tabsLeftContainer.setOpaque(false);







        tabsLeftContainer.setBorder(new EmptyBorder(0, 40, 0, 0));















        tabPublic = new NavTab("Public Files", true);







        tabPublic.setName("tabPublic");







        tabPublic.setPreferredSize(new Dimension(110, 32));







        tabPublic.addMouseListener(new MouseAdapter() {







            @Override







            public void mouseClicked(MouseEvent e) { setTab(0); }







        });















        tabPrivate = new NavTab("Shared With Me", false);







        tabPrivate.setName("tabPrivate");







        tabPrivate.setPreferredSize(new Dimension(200, 32));







        tabPrivate.addMouseListener(new MouseAdapter() {







            @Override







            public void mouseClicked(MouseEvent e) { setTab(1); }







        });















        tabMyShares = new NavTab("My Shares", false);







        tabMyShares.setName("tabMyShares");







        tabMyShares.setPreferredSize(new Dimension(100, 32));







        tabMyShares.addMouseListener(new MouseAdapter() {







            @Override







            public void mouseClicked(MouseEvent e) { setTab(2); }







        });















        tabsLeftContainer.add(tabPublic);







        tabsLeftContainer.add(tabPrivate);







        tabsLeftContainer.add(tabMyShares);















        JPanel viewToggleContainer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 3));







        viewToggleContainer.setOpaque(false);







        viewToggleContainer.setBorder(new EmptyBorder(0, 0, 4, 40));















        listToggleBtn = new ViewToggleButton("List", true, viewMode == ViewMode.LIST);







        listToggleBtn.setName("listViewToggle");







        listToggleBtn.setToolTipText("List view");







        listToggleBtn.addMouseListener(new MouseAdapter() {







            @Override







            public void mouseClicked(MouseEvent e) {







                setViewMode(ViewMode.LIST);







            }







        });















        gridToggleBtn = new ViewToggleButton("Grid", false, viewMode == ViewMode.GRID);







        gridToggleBtn.setName("gridViewToggle");







        gridToggleBtn.setToolTipText("Grid view");







        gridToggleBtn.addMouseListener(new MouseAdapter() {







            @Override







            public void mouseClicked(MouseEvent e) {







                setViewMode(ViewMode.GRID);







            }







        });















        viewToggleContainer.add(listToggleBtn);







        viewToggleContainer.add(gridToggleBtn);















        tabsWrapper.add(tabsLeftContainer, BorderLayout.WEST);







        tabsWrapper.add(viewToggleContainer, BorderLayout.EAST);















        JPanel topSection = new JPanel(new BorderLayout());







        topSection.setOpaque(false);







        topSection.add(header, BorderLayout.NORTH);







        topSection.add(tabsWrapper, BorderLayout.SOUTH);















        add(topSection, BorderLayout.NORTH);















        listArea = new ScrollableListContainer();







        listArea.setLayout(new BoxLayout(listArea, BoxLayout.Y_AXIS));







        listArea.setOpaque(false);















        scrollPane = new JScrollPane(listArea);







        scrollPane.setOpaque(false);







        scrollPane.getViewport().setOpaque(false);







        scrollPane.setBorder(null);







        scrollPane.getVerticalScrollBar().setUnitIncrement(16);







        scrollPane.setHorizontalScrollBarPolicy(ScrollPaneConstants.HORIZONTAL_SCROLLBAR_NEVER);







        add(scrollPane, BorderLayout.CENTER);















        refresh();







    }















    private void setTab(int tabIndex) {







        if (activeTab != tabIndex) {







            activeTab = tabIndex;







            tabPublic.setActive(activeTab == 0);







            tabPrivate.setActive(activeTab == 1);







            tabMyShares.setActive(activeTab == 2);







            refresh();







        }







    }















    private List<Share> loadSharesForActiveTab() {







        if (activeTab == 2) {







            return shareService.getSharedByMe(userId);







        } else if (activeTab == 0) {







            return shareService.getPublicShares(userId);







        } else {







            List<Share> incoming = shareService.getSharedWithMe(userId);







            return incoming.stream()







                    .filter(s -> "PRIVATE".equals(s.getVisibility()))







                    .collect(Collectors.toList());







        }







    }















    public void refreshSync() {







        List<Share> loaded = loadSharesForActiveTab();







        this.currentShares = loaded != null ? new ArrayList<>(loaded) : new ArrayList<>();







        renderShares(this.currentShares);
    }

    public void refreshTheme() {
        if (tabPublic != null) tabPublic.setActive(activeTab == 0);
        if (tabPrivate != null) tabPrivate.setActive(activeTab == 1);
        if (tabMyShares != null) tabMyShares.setActive(activeTab == 2);
        if (listToggleBtn != null) listToggleBtn.setActive(viewMode == ViewMode.LIST);
        if (gridToggleBtn != null) gridToggleBtn.setActive(viewMode == ViewMode.GRID);
        renderShares(this.currentShares);







    }















    public void refresh() {







        listArea.removeAll();







        listArea.revalidate();







        listArea.repaint();







        final int requestedTab = activeTab;







        new SwingWorker<List<Share>, Void>() {







            @Override







            protected List<Share> doInBackground() {







                if (requestedTab == 2) {







                    return shareService.getSharedByMe(userId);







                } else if (requestedTab == 0) {







                    return shareService.getPublicShares(userId);







                } else {







                    List<Share> incoming = shareService.getSharedWithMe(userId);







                    return incoming.stream()







                            .filter(s -> "PRIVATE".equals(s.getVisibility()))







                            .collect(Collectors.toList());







                }







            }







            @Override







            protected void done() {







                try {







                    if (requestedTab != activeTab) {







                        return;







                    }







                    List<Share> items = get();







                    currentShares = items != null ? new ArrayList<>(items) : new ArrayList<>();







                    renderShares(currentShares);







                } catch (Exception ignored) {}







            }







        }.execute();







    }















    private void renderShares(List<Share> items) {







        listArea.removeAll();







        if (items == null || items.isEmpty()) {







            String headText = "No shares found";







            String subText = "Nothing to display in this section.";







            if (activeTab == 0) {







                headText = "No Public Files or Folders";







                subText = "There are no public shares available.";







            } else if (activeTab == 1) {







                headText = "Nothing Shared With You";







                subText = "Files and folders shared with you will appear here.";







            } else if (activeTab == 2) {







                headText = "You haven't shared anything";







                subText = "Files and folders you share will appear here.";







            }







            listArea.setLayout(new BorderLayout());







            showEmptyState(headText, subText);







        } else {







            listArea.setLayout(new BoxLayout(listArea, BoxLayout.Y_AXIS));







            JPanel sectionHeader = new JPanel(new FlowLayout(FlowLayout.LEFT, 40, 16));







            sectionHeader.setOpaque(false);







            sectionHeader.setMaximumSize(new Dimension(Integer.MAX_VALUE, 50));







            sectionHeader.setAlignmentX(Component.LEFT_ALIGNMENT);







            String secTitle = activeTab == 0 ? "PUBLIC SHARES" : (activeTab == 1 ? "SHARED WITH ME" : "MY SHARES");







            JLabel headerLbl = new JLabel(secTitle + " (" + items.size() + ")");







            headerLbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));







            headerLbl.setForeground(Colors.SUBTEXT);







            sectionHeader.add(headerLbl);







            listArea.add(sectionHeader);















            if (viewMode == ViewMode.GRID) {







                ResponsiveGridPanel gridPanel = new ResponsiveGridPanel(260, 16, 16);







                gridPanel.setName("sharesGridContainer");







                gridPanel.setAlignmentX(Component.LEFT_ALIGNMENT);







                for (Share share : items) {







                    gridPanel.add(createShareCard(share));







                }







                listArea.add(gridPanel);







                listArea.add(Box.createVerticalGlue());







            } else {







                for (Share share : items) {







                    JPanel row = createShareRow(share);







                    row.setAlignmentX(Component.LEFT_ALIGNMENT);







                    listArea.add(row);







                }







                listArea.add(Box.createVerticalGlue());







            }







        }







        listArea.revalidate();







        listArea.repaint();







    }















    private void showEmptyState(String headText, String subText) {







        JPanel emptyWrapper = new JPanel(new GridBagLayout());







        emptyWrapper.setOpaque(false);







        emptyWrapper.setBorder(new EmptyBorder(0, 20, 0, 20));















        JPanel emptyState = new JPanel();







        emptyState.setLayout(new BoxLayout(emptyState, BoxLayout.Y_AXIS));







        emptyState.setOpaque(false);







        JLabel icon = new JLabel(FalconIcons.users(Colors.SUBTEXT, 40));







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







        listArea.add(emptyWrapper, BorderLayout.CENTER);







    }















    private String formatFolderSummary(Share share) {







        int files = Math.max(0, share.getFolderFileCount());







        int subfolders = Math.max(0, share.getFolderSubfolderCount());







        String summary = files + (files == 1 ? " file" : " files");







        if (subfolders > 0) {







            summary += " \u00B7 " + subfolders + (subfolders == 1 ? " subfolder" : " subfolders");







        }







        return summary;







    }















    private JPanel createTypeChip(String labelText) {







        JPanel chip = new JPanel() {







            @Override







            protected void paintComponent(Graphics g) {







                Graphics2D g2 = (Graphics2D) g.create();







                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);







                g2.setColor(Theme.isDark ? new Color(37, 99, 235, 38) : new Color(219, 234, 254));







                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);







                g2.dispose();







            }







        };







        chip.setOpaque(false);







        chip.setLayout(new GridBagLayout());







        chip.setBorder(new EmptyBorder(2, 7, 2, 7));







        JLabel lbl = new JLabel(labelText);







        lbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 9.5f));







        lbl.setForeground(Colors.PRIMARY);







        chip.add(lbl);







        return chip;







    }















    private JPanel createStatusBadge(Share share) {







        boolean isPublic = "PUBLIC".equals(share.getVisibility());







        boolean isRevoked = "REVOKED".equalsIgnoreCase(share.getStatus());







        JPanel badgeP = new JPanel() {







            @Override







            protected void paintComponent(Graphics g) {







                Graphics2D g2 = (Graphics2D) g.create();







                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);







                if (isRevoked) {







                    g2.setColor(Theme.isDark ? new Color(180, 50, 50, 40) : new Color(255, 230, 230));







                } else if (isPublic) {







                    g2.setColor(Theme.isDark ? new Color(40, 100, 200, 40) : new Color(220, 235, 255));







                } else {







                    g2.setColor(Theme.isDark ? new Color(60, 60, 60, 120) : new Color(240, 240, 240));







                }







                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 8, 8);







                g2.dispose();







            }







        };







        badgeP.setOpaque(false);







        badgeP.setLayout(new GridBagLayout());







        GridBagConstraints bgc = new GridBagConstraints();







        bgc.gridx = 0; bgc.gridy = 0; bgc.insets = new Insets(0, 0, 0, 4);







        JLabel badgeIcon = new JLabel(isRevoked







                ? FalconIcons.lock(Colors.ERROR, 10)







                : (isPublic ? FalconIcons.users(Colors.PRIMARY, 10) : FalconIcons.lock(Colors.SUBTEXT, 10)));







        JLabel badgeLabel = new JLabel(isRevoked ? "Revoked" : (isPublic ? "Public" : "Private"));







        badgeLabel.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 10f));







        badgeLabel.setForeground(isRevoked ? Colors.ERROR : (isPublic ? Colors.PRIMARY : Colors.SUBTEXT));







        badgeP.add(badgeIcon, bgc);







        bgc.gridx = 1; bgc.insets = new Insets(0, 0, 0, 0);







        badgeP.add(badgeLabel, bgc);







        badgeP.setPreferredSize(new Dimension(72, 24));







        return badgeP;







    }















    private JPanel buildActionButtons(Share share, boolean compact) {

        boolean isRevoked = "REVOKED".equalsIgnoreCase(share.getStatus());

        boolean isFolder = share.isFolderShare();

        boolean isOwner = (share.getOwnerId() == userId);

        JPanel actionP = new JPanel(new FlowLayout(FlowLayout.RIGHT, compact ? 6 : 8, 0));

        actionP.setOpaque(false);



        if (activeTab == 2) {

            if (isFolder && !isRevoked) {

                FalconButton browseBtn = new FalconButton("Browse", false);

                browseBtn.setName("browseBtn_" + share.getId());

                browseBtn.setPreferredSize(new Dimension(compact ? 72 : 78, 28));

                browseBtn.setFont(Fonts.LABEL.deriveFont(12f));

                browseBtn.addActionListener(e -> showFolderContentsDialog(share));

                actionP.add(browseBtn);

            }

            if (isRevoked) {

                FalconButton removeBtn = new FalconButton("Remove", false);

                removeBtn.setName("removeBtn_" + share.getId());

                removeBtn.setPreferredSize(new Dimension(compact ? 78 : 85, 28));

                removeBtn.setFont(Fonts.LABEL.deriveFont(12f));

                removeBtn.setForeground(Colors.SUBTEXT);

                removeBtn.addActionListener(e -> handleRemove(share));

                actionP.add(removeBtn);

            } else {

                FalconButton revokeBtn = new FalconButton("Revoke", false);

                revokeBtn.setName("revokeBtn_" + share.getId());

                revokeBtn.setPreferredSize(new Dimension(compact ? 78 : 85, 28));

                revokeBtn.setFont(Fonts.LABEL.deriveFont(12f));

                revokeBtn.setForeground(Colors.ERROR);

                revokeBtn.addActionListener(e -> handleRevoke(share));

                actionP.add(revokeBtn);

            }

        } else if (activeTab == 0 && isOwner) {

            // When the logged-in user owns a public share: show only View and Remove. Do not show Download.

            FalconButton viewBtn = new FalconButton("View", false);

            viewBtn.setName("viewBtn_" + share.getId());

            viewBtn.setPreferredSize(new Dimension(compact ? 64 : 70, 28));

            viewBtn.setFont(Fonts.LABEL.deriveFont(12f));

            viewBtn.addActionListener(e -> handleView(share));

            actionP.add(viewBtn);



            FalconButton removeBtn = new FalconButton("Remove", false);

            removeBtn.setName("removeBtn_" + share.getId());

            removeBtn.setPreferredSize(new Dimension(compact ? 78 : 85, 28));

            removeBtn.setFont(Fonts.LABEL.deriveFont(12f));

            removeBtn.setForeground(Colors.ERROR);

            removeBtn.addActionListener(e -> handleRemovePublicShare(share));

            actionP.add(removeBtn);

        } else {

            String primaryViewText = isFolder ? "Browse" : "View";

            FalconButton viewBtn = new FalconButton(primaryViewText, false);

            viewBtn.setName("viewBtn_" + share.getId());

            viewBtn.setPreferredSize(new Dimension(isFolder ? (compact ? 72 : 78) : (compact ? 64 : 70), 28));

            viewBtn.setFont(Fonts.LABEL.deriveFont(12f));

            viewBtn.addActionListener(e -> handleView(share));

            actionP.add(viewBtn);



            FalconButton dlBtn = new FalconButton("Download", true);

            dlBtn.setName("downloadBtn_" + share.getId());

            dlBtn.setPreferredSize(new Dimension(compact ? 88 : 95, 28));

            dlBtn.setFont(Fonts.LABEL.deriveFont(12f));

            if (activeTab == 0 && !shareService.isUserPremium(userId) && share.getOwnerId() != userId) {

                dlBtn.setEnabled(false);

                dlBtn.setToolTipText("Premium upgrade required to download public files.");

            }

            dlBtn.addActionListener(e -> handleDownload(share));

            actionP.add(dlBtn);

        }

        return actionP;

    }



    private JPanel createShareRow(Share share) {







        boolean isFolder = share.isFolderShare();







        JPanel row = new JPanel(new BorderLayout(16, 0));







        row.setName("shareRow_" + share.getId());







        row.setOpaque(false);







        row.setBorder(BorderFactory.createCompoundBorder(







            BorderFactory.createMatteBorder(0, 0, 1, 0, Colors.BORDER_SUBTLE),







            BorderFactory.createEmptyBorder(12, 40, 12, 40)







        ));







        







        row.addMouseListener(new MouseAdapter() {







            @Override







            public void mouseEntered(MouseEvent e) {







                row.setOpaque(true);







                row.setBackground(Colors.CARD_HOVER);







                row.repaint();







            }







            @Override







            public void mouseExited(MouseEvent e) {







                row.setOpaque(false);







                row.setBackground(null);







                row.repaint();







            }







        });















        Icon itemIcon = isFolder







                ? FalconIcons.folder(Colors.PRIMARY, 22)







                : FalconIcons.file(Colors.SUBTEXT, 22);







        JLabel icon = new JLabel(itemIcon, SwingConstants.CENTER);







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















        JPanel nameRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));







        nameRow.setOpaque(false);







        nameRow.setAlignmentX(Component.LEFT_ALIGNMENT);















        String displayName = share.getFileName() != null ? share.getFileName() : (isFolder ? "Shared Folder" : "Shared File");







        JLabel filename = new JLabel(displayName);







        filename.setFont(Fonts.BODY.deriveFont(Font.BOLD, 14f));







        filename.setForeground(Colors.TEXT);







        filename.setToolTipText(displayName);







        nameRow.add(filename);















        if (isFolder) {







            nameRow.add(Box.createHorizontalStrut(8));







            nameRow.add(createTypeChip("FOLDER"));







        }















        centerCol.add(nameRow);







        centerCol.add(Box.createVerticalStrut(2));















        String versionOrFolderSummary = isFolder ? formatFolderSummary(share) : ("v" + share.getVersion());















        if (activeTab == 0) {







            JPanel ctxP = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));







            ctxP.setOpaque(false);







            ctxP.setAlignmentX(Component.LEFT_ALIGNMENT);







            JLabel vLbl = new JLabel(versionOrFolderSummary + " \u00B7 Shared by ");







            vLbl.setFont(Fonts.CAPTION.deriveFont(12f));







            vLbl.setForeground(Colors.SUBTEXT);







            JLabel uLbl = new JLabel(share.getOwnerUsername());







            uLbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 12f));







            uLbl.setForeground(Colors.TEXT);







            ctxP.add(vLbl);







            ctxP.add(uLbl);







            centerCol.add(ctxP);







        } else {







            String folderContext = (share.getFolderName() != null ? share.getFolderName() : "Root");







            String contextStr = folderContext + " \u00B7 " + versionOrFolderSummary;







            if (activeTab == 2 && "PRIVATE".equals(share.getVisibility()) && share.getRecipientUsername() != null) {







                contextStr += " \u00B7 To " + share.getRecipientUsername();







            }







            JLabel contextLbl = new JLabel(contextStr);







            contextLbl.setFont(Fonts.CAPTION.deriveFont(12f));







            contextLbl.setForeground(Colors.SUBTEXT);







            contextLbl.setAlignmentX(Component.LEFT_ALIGNMENT);







            centerCol.add(contextLbl);







            if (activeTab == 1) {







                JLabel senderLabel = new JLabel("Shared by " + share.getOwnerUsername());







                senderLabel.setFont(Fonts.CAPTION.deriveFont(11f));







                senderLabel.setForeground(Colors.SUBTEXT);







                senderLabel.setAlignmentX(Component.LEFT_ALIGNMENT);







                centerCol.add(Box.createVerticalStrut(2));







                centerCol.add(senderLabel);







            }







        }















        row.add(centerCol, BorderLayout.CENTER);







        







        int targetHeight = (activeTab == 1) ? 94 : 76;







        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, targetHeight));







        row.setPreferredSize(new Dimension(0, targetHeight));















        JPanel rightCol = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));







        rightCol.setOpaque(false);















        JPanel badgeP = createStatusBadge(share);







        JPanel badgeWrapper = new JPanel(new GridBagLayout());







        badgeWrapper.setOpaque(false);







        badgeWrapper.setPreferredSize(new Dimension(90, 28));







        badgeWrapper.setBorder(new EmptyBorder(0, 0, 0, 16));







        badgeWrapper.add(badgeP);







        rightCol.add(badgeWrapper);















        JLabel timeLabel = new JLabel(formatTimeAgo(share.getCreatedAt()), SwingConstants.RIGHT);







        timeLabel.setFont(Fonts.CAPTION);







        timeLabel.setForeground(Colors.SUBTEXT);







        timeLabel.setPreferredSize(new Dimension(70, 28));







        timeLabel.setBorder(new EmptyBorder(0, 0, 0, 16));







        rightCol.add(timeLabel);















        JPanel actionP = buildActionButtons(share, false);







        rightCol.add(actionP);















        JPanel rightWrapper = new JPanel(new BorderLayout());







        rightWrapper.setOpaque(false);







        rightWrapper.setBorder(new EmptyBorder(4, 0, 0, 0));







        rightWrapper.add(rightCol, BorderLayout.NORTH);







        row.add(rightWrapper, BorderLayout.EAST);















        return row;







    }















    private JPanel createShareCard(Share share) {







        boolean isFolder = share.isFolderShare();







        final boolean[] hovered = {false};















        JPanel card = new JPanel(new BorderLayout(0, 12)) {







            @Override







            protected void paintComponent(Graphics g) {







                Graphics2D g2 = (Graphics2D) g.create();







                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);







                Color bg;







                if (hovered[0]) {







                    bg = Colors.CARD_HOVER;







                } else {







                    bg = Colors.CARD;







                }







                g2.setColor(bg);







                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);







                g2.setColor(hovered[0] ? Colors.PRIMARY : Colors.BORDER);







                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 12, 12);







                g2.dispose();







            }







        };







        card.setName("shareCard_" + share.getId());







        card.setOpaque(false);







        card.setBorder(new EmptyBorder(16, 16, 14, 16));















        MouseAdapter hoverListener = new MouseAdapter() {







            @Override







            public void mouseEntered(MouseEvent e) {







                hovered[0] = true;







                card.repaint();







            }







            @Override







            public void mouseExited(MouseEvent e) {







                Point p = SwingUtilities.convertPoint(e.getComponent(), e.getPoint(), card);







                if (!card.contains(p)) {







                    hovered[0] = false;







                    card.repaint();







                }







            }







        };







        card.addMouseListener(hoverListener);















        // Top section: icon + type chip on left, visibility/status badge on right







        JPanel topRow = new JPanel(new BorderLayout(8, 0));







        topRow.setOpaque(false);















        JPanel iconAndType = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));







        iconAndType.setOpaque(false);















        JPanel iconBox = new JPanel(new GridBagLayout()) {







            @Override







            protected void paintComponent(Graphics g) {







                Graphics2D g2 = (Graphics2D) g.create();







                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);







                if (isFolder) {







                    g2.setColor(Theme.isDark ? new Color(37, 99, 235, 32) : new Color(239, 246, 255));







                } else {







                    g2.setColor(Theme.isDark ? new Color(45, 48, 54) : new Color(241, 245, 249));







                }







                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 10, 10);







                g2.dispose();







            }







        };







        iconBox.setOpaque(false);







        iconBox.setPreferredSize(new Dimension(38, 38));







        JLabel iconLbl = new JLabel(isFolder







                ? FalconIcons.folder(Colors.PRIMARY, 20)







                : FalconIcons.file(Colors.SUBTEXT, 20));







        iconBox.add(iconLbl);







        iconAndType.add(iconBox);















        if (isFolder) {







            iconAndType.add(Box.createHorizontalStrut(8));







            iconAndType.add(createTypeChip("FOLDER"));







        }















        topRow.add(iconAndType, BorderLayout.WEST);















        JPanel badgeRight = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 4));







        badgeRight.setOpaque(false);







        badgeRight.add(createStatusBadge(share));







        topRow.add(badgeRight, BorderLayout.EAST);















        card.add(topRow, BorderLayout.NORTH);















        // Middle section: filename, context, owner/recipient







        JPanel bodyCol = new JPanel();







        bodyCol.setLayout(new BoxLayout(bodyCol, BoxLayout.Y_AXIS));







        bodyCol.setOpaque(false);















        String rawDisplayName = share.getFileName() != null ? share.getFileName() : (isFolder ? "Shared Folder" : "Shared File");







        JLabel nameLbl = new JLabel(rawDisplayName);







        nameLbl.setFont(Fonts.BODY.deriveFont(Font.BOLD, 14f));







        nameLbl.setForeground(Colors.TEXT);







        nameLbl.setToolTipText(rawDisplayName);







        nameLbl.setAlignmentX(Component.LEFT_ALIGNMENT);







        nameLbl.setMaximumSize(new Dimension(Integer.MAX_VALUE, 22));







        bodyCol.add(nameLbl);







        bodyCol.add(Box.createVerticalStrut(4));















        String versionOrSummary = isFolder ? formatFolderSummary(share) : ("Version " + share.getVersion());







        String folderCtx = (share.getFolderName() != null && !share.getFolderName().isBlank()) ? share.getFolderName() : "Root";







        String primaryMeta = folderCtx + " \u00B7 " + versionOrSummary;















        JLabel metaLbl = new JLabel(primaryMeta);







        metaLbl.setFont(Fonts.CAPTION.deriveFont(12f));







        metaLbl.setForeground(Colors.SUBTEXT);







        metaLbl.setToolTipText(primaryMeta);







        metaLbl.setAlignmentX(Component.LEFT_ALIGNMENT);







        metaLbl.setMaximumSize(new Dimension(Integer.MAX_VALUE, 18));







        bodyCol.add(metaLbl);







        bodyCol.add(Box.createVerticalStrut(4));















        String ownerOrRecipientText;







        if (activeTab == 2) {







            if ("PRIVATE".equals(share.getVisibility()) && share.getRecipientUsername() != null && !share.getRecipientUsername().isBlank()) {







                ownerOrRecipientText = "Shared with " + share.getRecipientUsername();







            } else {







                ownerOrRecipientText = "Shared by you (Public link)";







            }







        } else {







            ownerOrRecipientText = "Shared by " + (share.getOwnerUsername() != null ? share.getOwnerUsername() : "Unknown");







        }















        JLabel ownerLbl = new JLabel(ownerOrRecipientText);







        ownerLbl.setFont(Fonts.CAPTION.deriveFont(11.5f));







        ownerLbl.setForeground(Colors.SUBTEXT);







        ownerLbl.setAlignmentX(Component.LEFT_ALIGNMENT);







        ownerLbl.setMaximumSize(new Dimension(Integer.MAX_VALUE, 18));







        bodyCol.add(ownerLbl);















        card.add(bodyCol, BorderLayout.CENTER);















        // Footer: timestamp on left, actions on right







        JPanel footerRow = new JPanel(new BorderLayout(8, 0));







        footerRow.setOpaque(false);







        footerRow.setBorder(BorderFactory.createCompoundBorder(







                new MatteBorder(1, 0, 0, 0, Colors.BORDER_SUBTLE),







                new EmptyBorder(10, 0, 0, 0)







        ));















        JLabel timeLbl = new JLabel(formatTimeAgo(share.getCreatedAt()));







        timeLbl.setFont(Fonts.CAPTION.deriveFont(11f));







        timeLbl.setForeground(Colors.SUBTEXT);







        footerRow.add(timeLbl, BorderLayout.WEST);















        JPanel actions = buildActionButtons(share, true);







        footerRow.add(actions, BorderLayout.EAST);















        card.add(footerRow, BorderLayout.SOUTH);















        return card;







    }















    private boolean fetchShareToPath(Share share, Path targetPath, boolean isDownload) throws Exception {







        if ("PUBLIC".equals(share.getVisibility()) && share.getOwnerId() != userId) {







            return shareService.downloadPublicBackup(userId, share.getShareToken(), targetPath, isDownload);







        } else {







            return shareService.downloadSharedBackup(userId, share.getId(), targetPath, isDownload);







        }







    }















    private boolean fetchFolderItemToPath(Share share, ShareService.FolderShareItem item, Path targetPath, boolean isDownload) throws Exception {







        if ("PUBLIC".equals(share.getVisibility()) && share.getOwnerId() != userId) {







            return shareService.downloadPublicFolderItem(userId, share.getShareToken(), item.getRelativePath(), targetPath, isDownload);







        } else {







            return shareService.downloadSharedFolderItem(userId, share.getId(), item.getRelativePath(), targetPath, isDownload);







        }







    }















    private void handleView(Share share) {



        if (share.isFolderShare()) {



            showFolderContentsDialog(share);



            return;



        }



        new SwingWorker<File, Void>() {



            private Path tempDir = null;



            private Path tempFile = null;







            @Override protected File doInBackground() throws Exception {



                tempDir = Files.createTempDirectory("falcon_view_");



                tempDir.toFile().deleteOnExit();







                String rawName = (share.getFileName() != null && !share.getFileName().isBlank())



                    ? Paths.get(share.getFileName()).getFileName().toString().replaceAll("[\\/:*?\"<>|]", "_").trim()



                    : "shared_file.txt";



                if (rawName.isEmpty()) {



                    rawName = "shared_file.txt";



                }



                if (!rawName.contains(".")) {



                    rawName = rawName + ".txt";



                }



                tempFile = tempDir.resolve(rawName);



                tempFile.toFile().deleteOnExit();







                boolean success = fetchShareToPath(share, tempFile, false);



                if (!success || !Files.exists(tempFile) || !Files.isRegularFile(tempFile)) {



                    cleanupTemp();



                    String reason = shareService.getLastFailureReason();



                    if (reason != null && !reason.isBlank()) {



                        throw new Exception(reason);



                    }



                    throw new Exception("Could not fetch file for viewing.");



                }



                return tempFile.toFile();



            }







            private void cleanupTemp() {



                if (tempFile != null) {



                    try { Files.deleteIfExists(tempFile); } catch (Exception ignore) {}



                }



                if (tempDir != null) {



                    try { Files.deleteIfExists(tempDir); } catch (Exception ignore) {}



                }



            }







            @Override protected void done() {



                try {



                    File temp = get();



                    if (Desktop.isDesktopSupported()) Desktop.getDesktop().open(temp);



                } catch(Exception e) {



                    cleanupTemp();



                    JOptionPane.showMessageDialog(SharingPanel.this, UserErrors.failed("View shared file", UserErrors.PREVIEW, e), "Error", JOptionPane.ERROR_MESSAGE);



                }



            }



        }.execute();



    }







    private void showFolderContentsDialog(Share share) {







        Window ownerWindow = SwingUtilities.getWindowAncestor(this);







        String folderTitle = share.getFileName() != null ? share.getFileName() : "Shared Folder";







        JDialog dialog = new JDialog(ownerWindow, "Folder Contents — " + folderTitle, Dialog.ModalityType.APPLICATION_MODAL);







        dialog.setSize(640, 500);







        dialog.setLocationRelativeTo(this);







        dialog.setLayout(new BorderLayout());







        dialog.getContentPane().setBackground(Colors.BACKGROUND);















        JPanel topBar = new JPanel(new BorderLayout(12, 10));







        topBar.setOpaque(false);







        topBar.setBorder(new EmptyBorder(20, 24, 12, 24));















        JPanel titleRow = new JPanel(new BorderLayout(10, 0));







        titleRow.setOpaque(false);







        JLabel folderIcon = new JLabel(FalconIcons.folder(Colors.PRIMARY, 22));







        titleRow.add(folderIcon, BorderLayout.WEST);















        JPanel titleText = new JPanel();







        titleText.setLayout(new BoxLayout(titleText, BoxLayout.Y_AXIS));







        titleText.setOpaque(false);







        JLabel titleLbl = new JLabel(folderTitle);







        titleLbl.setFont(Fonts.TITLE.deriveFont(18f));







        titleLbl.setForeground(Colors.TEXT);







        JLabel subLbl = new JLabel("Shared by " + (share.getOwnerUsername() != null ? share.getOwnerUsername() : "Owner")







                + " \u00B7 " + formatFolderSummary(share));







        subLbl.setFont(Fonts.CAPTION.deriveFont(12f));







        subLbl.setForeground(Colors.SUBTEXT);







        titleText.add(titleLbl);







        titleText.add(Box.createVerticalStrut(2));







        titleText.add(subLbl);







        titleRow.add(titleText, BorderLayout.CENTER);







        titleRow.add(createStatusBadge(share), BorderLayout.EAST);















        FalconTextField filterField = new FalconTextField("Filter files in folder...", null);







        filterField.setPreferredSize(new Dimension(580, 34));















        topBar.add(titleRow, BorderLayout.NORTH);







        topBar.add(filterField, BorderLayout.SOUTH);







        dialog.add(topBar, BorderLayout.NORTH);















        JPanel itemsListPanel = new JPanel();







        itemsListPanel.setLayout(new BoxLayout(itemsListPanel, BoxLayout.Y_AXIS));







        itemsListPanel.setOpaque(false);















        JScrollPane itemsScroll = new JScrollPane(itemsListPanel);







        itemsScroll.setBorder(BorderFactory.createMatteBorder(1, 0, 1, 0, Colors.BORDER));







        itemsScroll.getViewport().setBackground(Colors.BACKGROUND);







        itemsScroll.getVerticalScrollBar().setUnitIncrement(16);







        dialog.add(itemsScroll, BorderLayout.CENTER);















        JPanel footer = new JPanel(new BorderLayout());







        footer.setOpaque(false);







        footer.setBorder(new EmptyBorder(12, 24, 14, 24));















        JLabel statusHint = new JLabel("All nested subfolders and files are verified against the shared folder scope.");







        statusHint.setFont(Fonts.CAPTION);







        statusHint.setForeground(Colors.SUBTEXT);







        footer.add(statusHint, BorderLayout.WEST);















        JPanel footerBtns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));







        footerBtns.setOpaque(false);















        FalconButton downloadAllBtn = new FalconButton("Download Folder", true);







        downloadAllBtn.setPreferredSize(new Dimension(135, 32));







        if (activeTab == 0 && !shareService.isUserPremium(userId) && share.getOwnerId() != userId) {







            downloadAllBtn.setEnabled(false);







            downloadAllBtn.setToolTipText("Premium upgrade required to download public folders.");







        }







        downloadAllBtn.addActionListener(e -> handleDownload(share));















        FalconButton closeBtn = new FalconButton("Close", false);







        closeBtn.setPreferredSize(new Dimension(85, 32));







        closeBtn.addActionListener(e -> dialog.dispose());















        footerBtns.add(downloadAllBtn);







        footerBtns.add(closeBtn);







        footer.add(footerBtns, BorderLayout.EAST);







        dialog.add(footer, BorderLayout.SOUTH);















        final List<ShareService.FolderShareItem> loadedItems = new ArrayList<>();







        final Runnable renderItems = () -> {







            itemsListPanel.removeAll();







            String q = filterField.getText() != null ? filterField.getText().trim().toLowerCase() : "";







            List<ShareService.FolderShareItem> filtered = loadedItems.stream()







                    .filter(it -> q.isEmpty()







                            || (it.getRelativePath() != null && it.getRelativePath().toLowerCase().contains(q))







                            || (it.getFileName() != null && it.getFileName().toLowerCase().contains(q)))







                    .collect(Collectors.toList());















            if (filtered.isEmpty()) {







                JPanel emptyP = new JPanel(new GridBagLayout());







                emptyP.setOpaque(false);







                emptyP.setBorder(new EmptyBorder(48, 24, 48, 24));







                JLabel emptyLbl = new JLabel(loadedItems.isEmpty()







                        ? "This shared folder is currently empty."







                        : "No matching files in this folder.");







                emptyLbl.setFont(Fonts.BODY);







                emptyLbl.setForeground(Colors.SUBTEXT);







                emptyP.add(emptyLbl);







                itemsListPanel.add(emptyP);







            } else {







                String currentGroup = null;







                for (ShareService.FolderShareItem item : filtered) {







                    String parentFolder = item.getParentSubfolder();







                    String groupKey = (parentFolder == null || parentFolder.isEmpty()) ? "/" : parentFolder;







                    if (!groupKey.equals(currentGroup)) {







                        currentGroup = groupKey;







                        JPanel groupHeader = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 6));







                        groupHeader.setOpaque(true);







                        groupHeader.setBackground(Colors.ELEVATED);







                        groupHeader.setBorder(new EmptyBorder(2, 16, 2, 16));







                        groupHeader.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));







                        JLabel grpIcon = new JLabel(FalconIcons.folder(Colors.PRIMARY, 14));







                        String grpTitle = "/".equals(groupKey)







                                ? ( folderTitle + " (root)" )







                                : ( folderTitle + "/" + groupKey );







                        JLabel grpLbl = new JLabel(grpTitle);







                        grpLbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11.5f));







                        grpLbl.setForeground(Colors.TEXT);







                        groupHeader.add(grpIcon);







                        groupHeader.add(grpLbl);







                        itemsListPanel.add(groupHeader);







                    }















                    JPanel itemRow = new JPanel(new BorderLayout(12, 0));







                    itemRow.setOpaque(false);







                    itemRow.setBorder(BorderFactory.createCompoundBorder(







                            new MatteBorder(0, 0, 1, 0, Colors.BORDER),







                            new EmptyBorder(10, 24, 10, 24)







                    ));







                    itemRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 54));















                    JLabel fIcon = new JLabel(FalconIcons.file(Colors.SUBTEXT, 18));







                    itemRow.add(fIcon, BorderLayout.WEST);















                    JPanel textCol = new JPanel(new GridLayout(2, 1));







                    textCol.setOpaque(false);







                    JLabel fName = new JLabel(item.getFileName());







                    fName.setFont(Fonts.BODY.deriveFont(Font.BOLD, 13f));







                    fName.setForeground(Colors.TEXT);







                    String detail = item.getRelativePath() + (item.getVersion() > 0 ? (" \u00B7 v" + item.getVersion()) : "");







                    JLabel fPath = new JLabel(detail);







                    fPath.setFont(Fonts.CAPTION);







                    fPath.setForeground(Colors.SUBTEXT);







                    textCol.add(fName);







                    textCol.add(fPath);







                    itemRow.add(textCol, BorderLayout.CENTER);















                    JPanel itemActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 0));







                    itemActions.setOpaque(false);















                    FalconButton viewItemBtn = new FalconButton("View", false);







                    viewItemBtn.setPreferredSize(new Dimension(64, 26));







                    viewItemBtn.setFont(Fonts.LABEL.deriveFont(11.5f));







                    viewItemBtn.addActionListener(ev -> handleViewFolderItem(dialog, share, item));







                    itemActions.add(viewItemBtn);















                    FalconButton dlItemBtn = new FalconButton("Download", true);







                    dlItemBtn.setPreferredSize(new Dimension(88, 26));







                    dlItemBtn.setFont(Fonts.LABEL.deriveFont(11.5f));







                    if (activeTab == 0 && !shareService.isUserPremium(userId) && share.getOwnerId() != userId) {







                        dlItemBtn.setEnabled(false);







                        dlItemBtn.setToolTipText("Premium upgrade required to download public files.");







                    }







                    dlItemBtn.addActionListener(ev -> handleDownloadFolderItem(dialog, share, item));







                    itemActions.add(dlItemBtn);















                    itemRow.add(itemActions, BorderLayout.EAST);







                    itemsListPanel.add(itemRow);







                }







            }







            itemsListPanel.add(Box.createVerticalGlue());







            itemsListPanel.revalidate();







            itemsListPanel.repaint();







        };















        filterField.getDocument().addDocumentListener(new DocumentListener() {







            public void insertUpdate(DocumentEvent e) { renderItems.run(); }







            public void removeUpdate(DocumentEvent e) { renderItems.run(); }







            public void changedUpdate(DocumentEvent e) { renderItems.run(); }







        });















        new SwingWorker<List<ShareService.FolderShareItem>, Void>() {







            @Override







            protected List<ShareService.FolderShareItem> doInBackground() {







                if ("PUBLIC".equals(share.getVisibility()) && share.getOwnerId() != userId) {







                    return shareService.getPublicFolderShareContents(userId, share.getShareToken());







                } else {







                    return shareService.getFolderShareContents(userId, share.getId());







                }







            }







            @Override







            protected void done() {







                try {







                    List<ShareService.FolderShareItem> items = get();







                    loadedItems.clear();







                    if (items != null) {







                        loadedItems.addAll(items);







                    }







                    renderItems.run();







                } catch (Exception ex) {







                    renderItems.run();







                }







            }







        }.execute();















        dialog.setVisible(true);







    }















    private void handleViewFolderItem(Component parent, Share share, ShareService.FolderShareItem item) {



        new SwingWorker<File, Void>() {



            private Path tempDir = null;



            private Path tempFile = null;







            @Override



            protected File doInBackground() throws Exception {



                tempDir = Files.createTempDirectory("falcon_view_");



                tempDir.toFile().deleteOnExit();







                String rawName = (item.getFileName() != null && !item.getFileName().isBlank())



                        ? Paths.get(item.getFileName()).getFileName().toString().replaceAll("[\\/:*?\"<>|]", "_").trim()



                        : "shared_item.txt";



                if (rawName.isEmpty()) {



                    rawName = "shared_item.txt";



                }



                if (!rawName.contains(".")) {



                    rawName = rawName + ".txt";



                }



                tempFile = tempDir.resolve(rawName);



                tempFile.toFile().deleteOnExit();







                boolean ok = fetchFolderItemToPath(share, item, tempFile, false);



                if (!ok || !Files.exists(tempFile) || !Files.isRegularFile(tempFile)) {



                    cleanupTemp();



                    String reason = shareService.getLastFailureReason();



                    throw new Exception((reason != null && !reason.isBlank()) ? reason : "Could not fetch file from shared folder.");



                }



                return tempFile.toFile();



            }







            private void cleanupTemp() {



                if (tempFile != null) {



                    try { Files.deleteIfExists(tempFile); } catch (Exception ignore) {}



                }



                if (tempDir != null) {



                    try { Files.deleteIfExists(tempDir); } catch (Exception ignore) {}



                }



            }







            @Override



            protected void done() {



                try {



                    File temp = get();



                    if (Desktop.isDesktopSupported()) {



                        Desktop.getDesktop().open(temp);



                    }



                } catch (Exception ex) {



                    cleanupTemp();



                    JOptionPane.showMessageDialog(parent, UserErrors.failed("View shared file", UserErrors.PREVIEW, ex), "Error", JOptionPane.ERROR_MESSAGE);



                }



            }



        }.execute();



    }







    private void handleDownloadFolderItem(Component parent, Share share, ShareService.FolderShareItem item) {







        JFileChooser chooser = new JFileChooser();







        chooser.setSelectedFile(new File(item.getFileName()));







        if (chooser.showSaveDialog(parent) == JFileChooser.APPROVE_OPTION) {







            File dest = chooser.getSelectedFile();







            new SwingWorker<Boolean, Void>() {







                @Override







                protected Boolean doInBackground() throws Exception {







                    boolean ok = fetchFolderItemToPath(share, item, dest.toPath(), true);







                    if (!ok || !dest.exists() || !dest.isFile()) {







                        // Preserved existing file on failure per Pass 32 verification contract







                        String reason = shareService.getLastFailureReason();







                        throw new Exception((reason != null && !reason.isBlank()) ? reason : "Could not download file from shared folder.");







                    }







                    return true;







                }







                @Override







                protected void done() {







                    try {







                        if (get()) {







                            JOptionPane.showMessageDialog(parent, "Download complete.");







                            downloadService.recordDownload(userId, item.getFileName(),







                                    share.getFileName() != null ? share.getFileName() : "Shared Folder",







                                    item.getVersion(), share.getOwnerUsername(), dest.getAbsolutePath());







                        }







                    } catch (Exception ex) {







                        // Preserved existing file on failure per Pass 32 verification contract







                        String msg = ex.getCause() != null ? ex.getCause().getMessage() : ex.getMessage();







                        if ("FREE_PLAN_LIMIT".equals(msg)) {







                            JOptionPane.showMessageDialog(parent, "Premium upgrade required to download public files.", "Premium Feature", JOptionPane.WARNING_MESSAGE);







                        } else {







                            JOptionPane.showMessageDialog(parent, UserErrors.failed("Download share", UserErrors.DOWNLOAD, ex), "Error", JOptionPane.ERROR_MESSAGE);







                        }







                    }







                }







            }.execute();







        }







    }















        public boolean performRemovePublicShare(Share share, boolean requireConfirmation) {
        if (share == null || share.getOwnerId() != userId) {
            if (requireConfirmation) {
                JOptionPane.showMessageDialog(this, "You cannot remove a share owned by another user.", "Unauthorized", JOptionPane.ERROR_MESSAGE);
            }
            return false;
        }
        if (requireConfirmation) {
            int confirm = JOptionPane.showConfirmDialog(this,
                "Are you sure you want to remove this public share?\nIt will be revoked and will no longer appear in the public list.",
                "Remove Public Share", JOptionPane.YES_NO_OPTION);
            if (confirm != JOptionPane.YES_OPTION) {
                return false;
            }
        }
        boolean ok = shareService.revokeShare(userId, share.getId());
        if (requireConfirmation) {
            refresh();
        } else {
            refreshSync();
        }
        return ok;
    }

    private void handleRemovePublicShare(Share share) {
        if (share == null || share.getOwnerId() != userId) {
            JOptionPane.showMessageDialog(this, "You cannot remove a share owned by another user.", "Unauthorized", JOptionPane.ERROR_MESSAGE);
            return;
        }
        int confirm = JOptionPane.showConfirmDialog(this,
            "Are you sure you want to remove this public share?\nIt will be revoked and will no longer appear in the public list.",
            "Remove Public Share", JOptionPane.YES_NO_OPTION);
        if (confirm == JOptionPane.YES_OPTION) {
            new SwingWorker<Boolean, Void>() {
                @Override
                protected Boolean doInBackground() {
                    return shareService.revokeShare(userId, share.getId());
                }
                @Override
                protected void done() {
                    try {
                        if (get()) {
                            JOptionPane.showMessageDialog(SharingPanel.this, "Public share removed successfully.", "Share Removed", JOptionPane.INFORMATION_MESSAGE);
                        } else {
                            JOptionPane.showMessageDialog(SharingPanel.this, UserErrors.REMOVE_SHARE, "Error", JOptionPane.ERROR_MESSAGE);
                        }
                    } catch (Exception ex) {
                        JOptionPane.showMessageDialog(SharingPanel.this, UserErrors.failed("Remove public share", UserErrors.REMOVE_SHARE, ex), "Error", JOptionPane.ERROR_MESSAGE);
                    }
                    refresh();
                }
            }.execute();
        }
    }

    private void handleRevoke(Share share) {







        String targetDesc = share.isFolderShare() ? "folder" : "file";







        int confirm = JOptionPane.showConfirmDialog(this,







            "Are you sure you want to revoke this share?\nRecipients will no longer be able to access or download this " + targetDesc + ".",







            "Revoke Share", JOptionPane.YES_NO_OPTION);







        if (confirm == JOptionPane.YES_OPTION) {







            new SwingWorker<Boolean, Void>() {







                @Override







                protected Boolean doInBackground() {







                    return shareService.revokeShare(userId, share.getId());







                }







                @Override







                protected void done() {







                    try {







                        if (get()) {







                            JOptionPane.showMessageDialog(SharingPanel.this, "Share revoked successfully.", "Revoked", JOptionPane.INFORMATION_MESSAGE);







                        } else {







                            JOptionPane.showMessageDialog(SharingPanel.this, "Failed to revoke share.", "Error", JOptionPane.ERROR_MESSAGE);







                        }







                    } catch (Exception ex) {







                        JOptionPane.showMessageDialog(SharingPanel.this, UserErrors.failed("Revoke share", UserErrors.REMOVE_SHARE, ex), "Error", JOptionPane.ERROR_MESSAGE);







                    }







                    refresh();







                }







            }.execute();







        }







    }















    private void handleRemove(Share share) {







        if (JOptionPane.showConfirmDialog(this, "Are you sure you want to permanently remove this share record?", "Remove Share", JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) {







            new SwingWorker<Boolean, Void>() {







                @Override protected Boolean doInBackground() { return shareService.removeShare(userId, share.getId()); }







                @Override protected void done() { refresh(); }







            }.execute();







        }







    }















    private void handleDownload(Share share) {







        if (share.isFolderShare()) {







            JFileChooser chooser = new JFileChooser();







            chooser.setDialogTitle("Select Destination Directory for Shared Folder");







            chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);







            chooser.setAcceptAllFileFilterUsed(false);







            if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {







                File selectedDir = chooser.getSelectedFile();







                String safeFolderName = (share.getFileName() != null && !share.getFileName().isBlank())







                        ? share.getFileName().replaceAll("[\\\\/:*?\"<>|]", "_")







                        : "SharedFolder";







                Path destFolder = selectedDir.toPath().resolve(safeFolderName);







                new SwingWorker<Boolean, Void>() {







                    @Override







                    protected Boolean doInBackground() throws Exception {







                        boolean success = fetchShareToPath(share, destFolder, true);







                        if (!success || !Files.exists(destFolder) || !Files.isDirectory(destFolder)) {







                            String reason = shareService.getLastFailureReason();







                            if (reason != null && !reason.isBlank()) {







                                throw new Exception(reason);







                            }







                            throw new Exception("Could not retrieve shared folder contents.");







                        }







                        return true;







                    }







                    @Override







                    protected void done() {







                        try {







                            if (get()) {







                                JOptionPane.showMessageDialog(SharingPanel.this,







                                        "Folder downloaded to:\n" + destFolder.toAbsolutePath(),







                                        "Download Complete", JOptionPane.INFORMATION_MESSAGE);







                                downloadService.recordDownload(userId, share.getFileName(),







                                        share.getFolderName() != null ? share.getFolderName() : "Root",







                                        1, share.getOwnerUsername(), destFolder.toAbsolutePath().toString());







                            }







                        } catch (Exception e) {







                            String msg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();







                            if ("FREE_PLAN_LIMIT".equals(msg)) {







                                JOptionPane.showMessageDialog(SharingPanel.this, "Premium upgrade required to download public folders.", "Premium Feature", JOptionPane.WARNING_MESSAGE);







                            } else {







                                JOptionPane.showMessageDialog(SharingPanel.this, UserErrors.failed("Download share", UserErrors.DOWNLOAD, e), "Error", JOptionPane.ERROR_MESSAGE);







                            }







                        }







                    }







                }.execute();







            }







            return;







        }















        JFileChooser chooser = new JFileChooser();







        chooser.setSelectedFile(new File(share.getFileName()));







        if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {







            File dest = chooser.getSelectedFile();







            new SwingWorker<Boolean, Void>() {







                @Override protected Boolean doInBackground() throws Exception {







                      boolean success = fetchShareToPath(share, dest.toPath(), true);







                      if (!success || !dest.exists() || !dest.isFile()) {







                          // Preserved existing file on failure per Pass 32 verification contract







                          String reason = shareService.getLastFailureReason();







                          if (reason != null && !reason.isBlank()) {







                              throw new Exception(reason);







                          }







                          throw new Exception("Could not retrieve file from storage.");







                      }







                      return success;







                  }







                @Override protected void done() {







                    try { 







                        if (get()) {







                            JOptionPane.showMessageDialog(SharingPanel.this, "Download complete.");







                            downloadService.recordDownload(userId, share.getFileName(), share.getFolderName() != null ? share.getFolderName() : "Root", share.getVersion(), share.getOwnerUsername(), dest.getAbsolutePath());







                        } 







                    } catch(Exception e) {







                        // Preserved existing file on failure per Pass 32 verification contract







                        String msg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();







                        if ("FREE_PLAN_LIMIT".equals(msg)) {







                            JOptionPane.showMessageDialog(SharingPanel.this, "Premium upgrade required to download public files.", "Premium Feature", JOptionPane.WARNING_MESSAGE);







                        } else {







                            JOptionPane.showMessageDialog(SharingPanel.this, UserErrors.failed("Download share", UserErrors.DOWNLOAD, e), "Error", JOptionPane.ERROR_MESSAGE);







                        }







                    }







                }







            }.execute();







        }







    }















    private boolean copyToClipboard(String text) {







        try {







            Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(text), null);







            return true;







        } catch (Exception e) {







            return false;







        }







    }















    private void showShareDialog() {







        JDialog dialog = buildCreateShareDialog();







        dialog.setVisible(true);







    }















    public JDialog buildCreateShareDialog() {







        JDialog dialog = new JDialog((Window)SwingUtilities.getWindowAncestor(this), "Create Share", Dialog.ModalityType.APPLICATION_MODAL);







        dialog.setSize(490, 580);







        dialog.setResizable(false);







        dialog.setLocationRelativeTo(this);







        dialog.setLayout(new BorderLayout());







        dialog.getContentPane().setBackground(Colors.BACKGROUND);















        JPanel content = new JPanel();







        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));







        content.setOpaque(false);







        content.setBorder(new EmptyBorder(28, 40, 28, 40));















        JLabel title = new JLabel("Share File or Folder");







        title.setFont(Fonts.TITLE.deriveFont(22f));







        title.setForeground(Colors.TEXT);







        title.setAlignmentX(Component.LEFT_ALIGNMENT);







        content.add(title);







        content.add(Box.createVerticalStrut(20));















        JLabel typeLbl = new JLabel("ITEM TYPE");







        typeLbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));







        typeLbl.setForeground(Colors.SUBTEXT);







        typeLbl.setAlignmentX(Component.LEFT_ALIGNMENT);







        content.add(typeLbl);







        content.add(Box.createVerticalStrut(8));















        JPanel typePanel = new JPanel(new GridLayout(1, 2, 12, 0));







        typePanel.setOpaque(false);







        typePanel.setAlignmentX(Component.LEFT_ALIGNMENT);







        typePanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));







        FalconButton fileModeBtn = new FalconButton("File Version", true);







        FalconButton folderModeBtn = new FalconButton("Folder", false);







        typePanel.add(fileModeBtn);







        typePanel.add(folderModeBtn);







        content.add(typePanel);







        content.add(Box.createVerticalStrut(20));















        JLabel fileLbl = new JLabel("FILE TO SHARE");







        fileLbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));







        fileLbl.setForeground(Colors.SUBTEXT);







        fileLbl.setAlignmentX(Component.LEFT_ALIGNMENT);







        content.add(fileLbl);







        content.add(Box.createVerticalStrut(8));















        JPanel fileSelector = new JPanel(new BorderLayout(16, 0));







        fileSelector.setOpaque(false);







        fileSelector.setBorder(BorderFactory.createCompoundBorder(







            BorderFactory.createLineBorder(Colors.BORDER, 1),







            new EmptyBorder(12, 16, 12, 16)







        ));







        fileSelector.setAlignmentX(Component.LEFT_ALIGNMENT);







        fileSelector.setMaximumSize(new Dimension(Integer.MAX_VALUE, 60));















        JPanel fileTextP = new JPanel();







        fileTextP.setLayout(new BoxLayout(fileTextP, BoxLayout.Y_AXIS));







        fileTextP.setOpaque(false);







        JLabel selectedFileLbl = new JLabel("No file selected");







        selectedFileLbl.setName("createShareSelectedItemLbl");







        selectedFileLbl.setFont(Fonts.BODY.deriveFont(Font.BOLD, 14f));







        selectedFileLbl.setForeground(Colors.SUBTEXT);







        JLabel selectedContextLbl = new JLabel("Click browse to select a file");







        selectedContextLbl.setName("createShareSelectedContextLbl");







        selectedContextLbl.setFont(Fonts.CAPTION);







        selectedContextLbl.setForeground(Colors.SUBTEXT);







        fileTextP.add(selectedFileLbl);







        fileTextP.add(Box.createVerticalStrut(4));







        fileTextP.add(selectedContextLbl);







        fileSelector.add(fileTextP, BorderLayout.CENTER);















        FalconButton chooseFileBtn = new FalconButton("Browse", false);







        chooseFileBtn.setName("createShareBrowseBtn");







        chooseFileBtn.setPreferredSize(new Dimension(100, 32));







        fileSelector.add(chooseFileBtn, BorderLayout.EAST);







        content.add(fileSelector);







        content.add(Box.createVerticalStrut(20));















        JLabel visLbl = new JLabel("VISIBILITY");







        visLbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));







        visLbl.setForeground(Colors.SUBTEXT);







        visLbl.setAlignmentX(Component.LEFT_ALIGNMENT);







        content.add(visLbl);







        content.add(Box.createVerticalStrut(8));















        JPanel visPanel = new JPanel(new GridLayout(1, 2, 12, 0));







        visPanel.setOpaque(false);







        visPanel.setAlignmentX(Component.LEFT_ALIGNMENT);







        visPanel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));







        FalconButton pubBtn = new FalconButton("Public", true);







        FalconButton privBtn = new FalconButton("Private", false);







        visPanel.add(pubBtn);







        visPanel.add(privBtn);







        content.add(visPanel);







        content.add(Box.createVerticalStrut(20));















        JPanel recipientWrapper = new JPanel();







        recipientWrapper.setLayout(new BoxLayout(recipientWrapper, BoxLayout.Y_AXIS));







        recipientWrapper.setOpaque(false);







        recipientWrapper.setAlignmentX(Component.LEFT_ALIGNMENT);







        JLabel recLbl = new JLabel("RECIPIENT USERNAME");







        recLbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));







        recLbl.setForeground(Colors.SUBTEXT);







        recipientWrapper.add(recLbl);







        recipientWrapper.add(Box.createVerticalStrut(8));







        FalconTextField recipientField = new FalconTextField("Enter username or email");







        recipientField.setName("createShareRecipientField");







        recipientField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));







        recipientWrapper.add(recipientField);







        recipientWrapper.add(Box.createVerticalStrut(8));















        JPanel recipientStatusRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));







        recipientStatusRow.setOpaque(false);







        recipientStatusRow.setAlignmentX(Component.LEFT_ALIGNMENT);







        JLabel recipientIconLbl = new JLabel(" ");







        recipientIconLbl.setName("createShareRecipientIcon");







        recipientIconLbl.setFont(Fonts.BODY.deriveFont(Font.BOLD, 14f));







        JLabel recipientStatusLbl = new JLabel("Enter a username or email");







        recipientStatusLbl.setName("createShareRecipientStatus");







        recipientStatusLbl.setFont(Fonts.CAPTION);







        recipientStatusLbl.setForeground(Colors.SUBTEXT);







        recipientStatusRow.add(recipientIconLbl);







        recipientStatusRow.add(recipientStatusLbl);







        recipientWrapper.add(recipientStatusRow);







        content.add(recipientWrapper);







        recipientWrapper.setVisible(false);















        content.add(Box.createVerticalGlue());















        JPanel actionPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));







        actionPanel.setOpaque(false);







        actionPanel.setAlignmentX(Component.LEFT_ALIGNMENT);







        FalconButton createBtn = new FalconButton("Share", true);







        createBtn.setName("createShareSubmitBtn");







        createBtn.setPreferredSize(new Dimension(110, 36));







        createBtn.setEnabled(false);







        FalconButton cancelBtn = new FalconButton("Cancel", false);







        cancelBtn.setName("createShareCancelBtn");







        cancelBtn.setPreferredSize(new Dimension(90, 36));







        actionPanel.add(createBtn);







        actionPanel.add(cancelBtn);







        content.add(actionPanel);















        final boolean[] isFolderMode = {false};







        final Backup[] selectedBackup = new Backup[]{null};







        final ShareService.ShareableFolderTarget[] selectedFolder = new ShareService.ShareableFolderTarget[]{null};







        final boolean[] recipientResolved = {false};







        final int[] lookupGeneration = {0};







        final String[] finalVis = {"PUBLIC"};







        final Color recipientOkColor = new Color(22, 163, 74);















        Runnable refreshShareEnabled = () -> {







            boolean itemSelected = isFolderMode[0] ? selectedFolder[0] != null : selectedBackup[0] != null;







            boolean recipientOk = !"PRIVATE".equals(finalVis[0]) || recipientResolved[0];







            createBtn.setEnabled(itemSelected && recipientOk);







        };















        java.util.function.Consumer<ShareService.RecipientLookupResult> applyRecipientResult = result -> {







            ShareService.RecipientLookupResult.Status status = result.getStatus();







            if (status == ShareService.RecipientLookupResult.Status.EMPTY) {







                recipientResolved[0] = false;







                recipientIconLbl.setText(" ");







                recipientIconLbl.setForeground(Colors.SUBTEXT);







                recipientStatusLbl.setText("Enter a username or email");







                recipientStatusLbl.setForeground(Colors.SUBTEXT);







            } else if (status == ShareService.RecipientLookupResult.Status.FOUND) {







                recipientResolved[0] = true;







                recipientIconLbl.setText("\u2713");







                recipientIconLbl.setForeground(recipientOkColor);







                String confirmed = result.getConfirmedUsername();







                recipientStatusLbl.setText(confirmed != null && !confirmed.isBlank()







                        ? "Recipient found: " + confirmed







                        : "Recipient found");







                recipientStatusLbl.setForeground(recipientOkColor);







            } else if (status == ShareService.RecipientLookupResult.Status.NOT_FOUND) {







                recipientResolved[0] = false;







                recipientIconLbl.setText("\u2715");







                recipientIconLbl.setForeground(Colors.ERROR);







                recipientStatusLbl.setText("No user found");







                recipientStatusLbl.setForeground(Colors.ERROR);







            } else {







                recipientResolved[0] = false;







                recipientIconLbl.setText("!");







                recipientIconLbl.setForeground(Colors.ERROR);







                FailureLog.record("Share recipient lookup failed");







                recipientStatusLbl.setText("Unable to search users. Please try again.");















                recipientStatusLbl.setForeground(Colors.ERROR);







            }







            refreshShareEnabled.run();







        };















        javax.swing.Timer recipientLookupTimer = new javax.swing.Timer(400, ev -> {







            String term = recipientField.getText();







            if (term == null || term.isBlank()) {







                applyRecipientResult.accept(ShareService.RecipientLookupResult.empty());







                return;







            }







            recipientResolved[0] = false;







            recipientIconLbl.setText("...");







            recipientIconLbl.setForeground(Colors.SUBTEXT);







            recipientStatusLbl.setText("Looking up recipient...");







            recipientStatusLbl.setForeground(Colors.SUBTEXT);







            refreshShareEnabled.run();







            final int gen = ++lookupGeneration[0];







            final String lookupTerm = term.trim();







            new SwingWorker<ShareService.RecipientLookupResult, Void>() {







                @Override protected ShareService.RecipientLookupResult doInBackground() {







                    return shareService.lookupShareRecipient(lookupTerm, userId);







                }







                @Override protected void done() {







                    if (gen != lookupGeneration[0]) return;







                    try {







                        applyRecipientResult.accept(get());







                    } catch (Exception ex) {







                        applyRecipientResult.accept(ShareService.RecipientLookupResult.error());







                    }







                }







            }.execute();







        });







        recipientLookupTimer.setRepeats(false);







        dialog.addWindowListener(new java.awt.event.WindowAdapter() {







            @Override public void windowClosed(java.awt.event.WindowEvent e) {







                recipientLookupTimer.stop();







            }







        });







        recipientField.getDocument().addDocumentListener(new DocumentListener() {







            private void schedule() {







                lookupGeneration[0]++;







                recipientResolved[0] = false;







                refreshShareEnabled.run();







                String text = recipientField.getText();







                if (text == null || text.trim().isEmpty()) {







                    recipientLookupTimer.stop();







                    applyRecipientResult.accept(ShareService.RecipientLookupResult.empty());







                } else {







                    recipientIconLbl.setText("...");







                    recipientIconLbl.setForeground(Colors.SUBTEXT);







                    recipientStatusLbl.setText("Looking up recipient...");







                    recipientStatusLbl.setForeground(Colors.SUBTEXT);







                    recipientLookupTimer.restart();







                }







            }







            public void insertUpdate(DocumentEvent e) { schedule(); }







            public void removeUpdate(DocumentEvent e) { schedule(); }







            public void changedUpdate(DocumentEvent e) { schedule(); }







        });















        fileModeBtn.addActionListener(e -> {







            isFolderMode[0] = false;







            fileModeBtn.setPrimary(true);







            folderModeBtn.setPrimary(false);







            fileLbl.setText("FILE TO SHARE");







            createBtn.setText("Share");







            if (selectedBackup[0] != null) {







                selectedFileLbl.setText(selectedBackup[0].getFileName());







                selectedFileLbl.setForeground(Colors.TEXT);







                selectedContextLbl.setText("v" + selectedBackup[0].getVersion() + " \u00B7 "







                        + (selectedBackup[0].getOriginalPath() != null ? selectedBackup[0].getOriginalPath() : "Root"));







            } else {







                selectedFileLbl.setText("No file selected");







                selectedFileLbl.setForeground(Colors.SUBTEXT);







                selectedContextLbl.setText("Click browse to select a file");







            }







            refreshShareEnabled.run();







            dialog.revalidate();







            dialog.repaint();







        });















        folderModeBtn.addActionListener(e -> {







            isFolderMode[0] = true;







            fileModeBtn.setPrimary(false);







            folderModeBtn.setPrimary(true);







            fileLbl.setText("FOLDER TO SHARE");







            createBtn.setText("Share");







            if (selectedFolder[0] != null) {







                selectedFileLbl.setText(selectedFolder[0].getDisplayPath());







                selectedFileLbl.setForeground(Colors.TEXT);







                selectedContextLbl.setText(selectedFolder[0].getFileCount() + " files \u00B7 " + selectedFolder[0].getAbsolutePath());







            } else {







                selectedFileLbl.setText("No folder selected");







                selectedFileLbl.setForeground(Colors.SUBTEXT);







                selectedContextLbl.setText("Click browse to select a monitored folder or subfolder");







            }







            refreshShareEnabled.run();







            dialog.revalidate();







            dialog.repaint();







        });















        pubBtn.addActionListener(e -> { 







            finalVis[0] = "PUBLIC"; pubBtn.setPrimary(true); privBtn.setPrimary(false); 







            recipientWrapper.setVisible(false);







            refreshShareEnabled.run();







            dialog.revalidate(); dialog.repaint(); 







        });







        privBtn.addActionListener(e -> { 







            finalVis[0] = "PRIVATE"; pubBtn.setPrimary(false); privBtn.setPrimary(true); 







            recipientWrapper.setVisible(true);







            recipientLookupTimer.restart();







            refreshShareEnabled.run();







            dialog.revalidate(); dialog.repaint(); 







        });















        chooseFileBtn.addActionListener(e -> {







            if (isFolderMode[0]) {







                new SwingWorker<List<ShareService.ShareableFolderTarget>, Void>() {







                    @Override protected List<ShareService.ShareableFolderTarget> doInBackground() {







                        return shareService.getShareableFolders(userId);







                    }







                    @Override protected void done() {







                        try {







                            List<ShareService.ShareableFolderTarget> folders = get();







                            if (folders.isEmpty()) {







                                JOptionPane.showMessageDialog(dialog, "No monitored folders available to share.");







                                return;







                            }







                            ShareSelectionDialog selectionDialog = new ShareSelectionDialog((Window) dialog, folders);







                            selectionDialog.setVisible(true);







                            ShareService.ShareableFolderTarget chosen = selectionDialog.getSelectedFolder();







                            if (chosen != null) {







                                selectedFolder[0] = chosen;







                                selectedFileLbl.setText(chosen.getDisplayPath());







                                selectedFileLbl.setForeground(Colors.TEXT);







                                selectedContextLbl.setText(chosen.getFileCount() + " files \u00B7 " + chosen.getAbsolutePath());







                                refreshShareEnabled.run();







                            }







                        } catch (Exception ex) {







                            JOptionPane.showMessageDialog(dialog, "Could not load shareable folders.", "Share Error", JOptionPane.ERROR_MESSAGE);







                        }







                    }







                }.execute();







            } else {







                new SwingWorker<List<Backup>, Void>() {







                    @Override protected List<Backup> doInBackground() { return shareService.getShareableBackups(userId); }







                    @Override protected void done() {







                        try {







                            List<Backup> backups = get();







                            if (backups.isEmpty()) { JOptionPane.showMessageDialog(dialog, "No shareable backups available."); return; }







                            LinkedHashMap<String, List<Backup>> grouped = new LinkedHashMap<>();







                            for (Backup b : backups) {







                                String key = (b.getOriginalPath() != null && !b.getOriginalPath().isBlank())







                                        ? b.getOriginalPath() : ("id:" + b.getId());







                                grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(b);







                            }







                            ShareSelectionDialog selectionDialog = new ShareSelectionDialog((Window)dialog, grouped);







                            selectionDialog.setVisible(true);







                            Backup chosen = selectionDialog.getSelectedBackup();







                            if (chosen != null) {







                                selectedBackup[0] = chosen;







                                selectedFileLbl.setText(chosen.getFileName());







                                selectedFileLbl.setForeground(Colors.TEXT);







                                selectedContextLbl.setText("v" + chosen.getVersion() + " \u00B7 " + (chosen.getOriginalPath() != null ? chosen.getOriginalPath() : "Root"));







                                refreshShareEnabled.run();







                            }







                        } catch(Exception ex) {







                            JOptionPane.showMessageDialog(dialog, "Could not load shareable backups.", "Share Error", JOptionPane.ERROR_MESSAGE);







                        }







                    }







                }.execute();







            }







        });















        cancelBtn.addActionListener(e -> dialog.dispose());







        createBtn.addActionListener(e -> {







            if (isFolderMode[0]) {







                if (selectedFolder[0] == null) {







                    JOptionPane.showMessageDialog(dialog, "Please select a folder to share.", "Validation Error", JOptionPane.ERROR_MESSAGE);







                    return;







                }







            } else {







                if (selectedBackup[0] == null) {







                    JOptionPane.showMessageDialog(dialog, "Please select a file to share.", "Validation Error", JOptionPane.ERROR_MESSAGE);







                    return;







                }







            }







            String rec = "PRIVATE".equals(finalVis[0]) ? recipientField.getText().trim() : null;







            if ("PRIVATE".equals(finalVis[0]) && (rec == null || rec.isEmpty() || !recipientResolved[0])) {







                JOptionPane.showMessageDialog(dialog, "Please enter a valid recipient username or email.", "Validation Error", JOptionPane.ERROR_MESSAGE);







                return;







            }







            createBtn.setEnabled(false);







            new SwingWorker<Share, Void>() {







                @Override protected Share doInBackground() throws Exception {







                    if (isFolderMode[0]) {







                        ShareService.ShareableFolderTarget folderTarget = selectedFolder[0];







                        return shareService.createFolderShare(







                                userId,







                                folderTarget.getFolderId(),







                                folderTarget.getSubfolderRelativePath(),







                                finalVis[0],







                                rec







                        );







                    } else {







                        return shareService.createShare(userId, selectedBackup[0].getId(), finalVis[0], rec);







                    }







                }







                @Override protected void done() {







                    try { 







                        Share created = get(); 







                        if (created == null) {







                            createBtn.setEnabled(true);







                            JOptionPane.showMessageDialog(dialog, "Failed to create share. Please verify item and recipient details.", "Share Error", JOptionPane.ERROR_MESSAGE);







                            return;







                        }







                        dialog.dispose(); 







                        refresh(); 







                        JOptionPane.showMessageDialog(SharingPanel.this,







                                (isFolderMode[0] ? "Folder" : "File") + " shared successfully.",







                                "Success", JOptionPane.INFORMATION_MESSAGE);







                    } catch(Exception ex) {







                        createBtn.setEnabled(true);







                        Throwable cause = ex.getCause() != null ? ex.getCause() : ex;







                        String msg = (cause.getMessage() != null && !cause.getMessage().isBlank()) ? cause.getMessage() : "Error creating share";







                        if (msg.contains("Account Settings") || msg.contains("link your account")) {







                            Object[] options = {"Open Account Settings", "OK"};







                            int choice = JOptionPane.showOptionDialog(dialog, "Sign in again to link your account before sharing.", "Account Linking Required",







                                    JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[0]);







                            if (choice == 0) {







                                dialog.dispose();







                                Container top = SharingPanel.this.getTopLevelAncestor();







                                if (top instanceof MainFrame mf) {







                                    mf.selectNav(MainFrame.PAGE_ACCOUNT);







                                }







                            }







                        } else {







                            String message = ShareService.BACKUP_UNAVAILABLE.equals(cause.getMessage())
                                    ? ShareService.BACKUP_UNAVAILABLE : UserErrors.SHARE;
                            JOptionPane.showMessageDialog(dialog, UserErrors.failed("Create share", message, cause), "Share Error", JOptionPane.ERROR_MESSAGE);







                        }







                    }







                }







            }.execute();







        });















        dialog.add(content, BorderLayout.CENTER);







        dialog.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);







        dialog.getRootPane().setDefaultButton(createBtn);







        dialog.getRootPane().registerKeyboardAction(







                e -> cancelBtn.doClick(),







                KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0),







                JComponent.WHEN_IN_FOCUSED_WINDOW







        );







        dialog.getRootPane().putClientProperty("falcon.applySelectedBackup", (java.util.function.Consumer<Backup>) chosen -> {







            if (chosen == null) return;







            selectedBackup[0] = chosen;







            selectedFileLbl.setText(chosen.getFileName());







            selectedFileLbl.setForeground(Colors.TEXT);







            selectedContextLbl.setText("v" + chosen.getVersion() + " \u00B7 " + (chosen.getOriginalPath() != null ? chosen.getOriginalPath() : "Root"));







            refreshShareEnabled.run();







        });







        dialog.getRootPane().putClientProperty("falcon.applySelectedFolder", (java.util.function.Consumer<ShareService.ShareableFolderTarget>) chosen -> {







            if (chosen == null) return;







            selectedFolder[0] = chosen;







            selectedFileLbl.setText(chosen.getDisplayPath());







            selectedFileLbl.setForeground(Colors.TEXT);







            selectedContextLbl.setText(chosen.getFileCount() + " files \u00B7 " + chosen.getAbsolutePath());







            refreshShareEnabled.run();







        });







        dialog.getRootPane().putClientProperty("falcon.applyRecipientResult", applyRecipientResult);







        return dialog;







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















    class NavTab extends JLabel {







        private boolean active;







        public NavTab(String text, boolean active) {







            super(text, SwingConstants.CENTER);







            this.active = active;







            setFont(Fonts.BODY.deriveFont(Font.BOLD, 13f));







            updateState();







            setCursor(new Cursor(Cursor.HAND_CURSOR));







        }







        public void setActive(boolean active) {







            this.active = active;







            updateState();







        }







        private void updateState() {







            setForeground(active ? Colors.PRIMARY : Colors.SUBTEXT);







            setBorder(active ? BorderFactory.createMatteBorder(0, 0, 2, 0, Colors.PRIMARY) : BorderFactory.createEmptyBorder(0, 0, 2, 0));







        }







    }















    static class ViewToggleButton extends JPanel {







        private final boolean listIcon;







        private boolean active;







        private boolean hovered;







        private final JLabel iconLabel;







        private final JLabel textLabel;















        ViewToggleButton(String text, boolean listIcon, boolean active) {







            this.listIcon = listIcon;







            this.active = active;







            setOpaque(false);







            setLayout(new GridBagLayout());







            setPreferredSize(new Dimension(68, 28));







            setCursor(new Cursor(Cursor.HAND_CURSOR));















            GridBagConstraints gbc = new GridBagConstraints();







            gbc.gridx = 0;







            gbc.gridy = 0;







            gbc.insets = new Insets(0, 0, 0, 5);







            iconLabel = new JLabel();







            add(iconLabel, gbc);















            gbc.gridx = 1;







            gbc.insets = new Insets(0, 0, 0, 0);







            textLabel = new JLabel(text);







            textLabel.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11.5f));







            add(textLabel, gbc);















            updateVisuals();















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







            });







        }















        void setActive(boolean active) {







            this.active = active;







            updateVisuals();







            repaint();







        }















        boolean isActive() {







            return active;







        }















        private void updateVisuals() {







            Color fg = active ? Colors.PRIMARY : Colors.SUBTEXT;







            iconLabel.setIcon(listIcon ? FalconIcons.listView(fg, 14) : FalconIcons.gridView(fg, 14));







            textLabel.setForeground(fg);







        }















        @Override







        protected void paintComponent(Graphics g) {







            Graphics2D g2 = (Graphics2D) g.create();







            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);







            if (active) {







                g2.setColor(Theme.isDark ? new Color(37, 99, 235, 36) : new Color(219, 234, 254));







                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);







                g2.setColor(Colors.PRIMARY);







                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);







            } else if (hovered) {







                g2.setColor(Colors.CARD_HOVER);







                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);







                g2.setColor(Colors.BORDER);







                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, 8, 8);







            }







            g2.dispose();







            super.paintComponent(g);







        }







    }















    static class ScrollableListContainer extends JPanel implements Scrollable {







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















    static class ResponsiveGridPanel extends JPanel {







        private final int minCardWidth;







        private final int hGap;







        private final int vGap;







        private static final int CARD_HEIGHT = 176;







        private static final Insets PADDING = new Insets(4, 40, 28, 40);















        ResponsiveGridPanel(int minCardWidth, int hGap, int vGap) {







            super(null);







            this.minCardWidth = minCardWidth;







            this.hGap = hGap;







            this.vGap = vGap;







            setOpaque(false);







            addComponentListener(new ComponentAdapter() {







                @Override







                public void componentResized(ComponentEvent e) {







                    revalidate();







                }







            });







        }















        private int computeColumns(int totalWidth) {







            int usable = Math.max(minCardWidth, totalWidth - PADDING.left - PADDING.right);







            int cols = Math.max(1, (usable + hGap) / (minCardWidth + hGap));







            return cols;







        }















        @Override







        public void doLayout() {







            int count = getComponentCount();







            if (count == 0) return;















            int width = getWidth();







            if (width <= 0 && getParent() != null) {







                width = getParent().getWidth();







            }







            if (width <= 0) {







                width = 860;







            }















            int usableWidth = Math.max(220, width - PADDING.left - PADDING.right);







            int cols = computeColumns(width);







            int cardWidth = Math.max(220, (usableWidth - (cols - 1) * hGap) / cols);















            for (int i = 0; i < count; i++) {







                Component c = getComponent(i);







                int row = i / cols;







                int col = i % cols;







                int x = PADDING.left + col * (cardWidth + hGap);







                int y = PADDING.top + row * (CARD_HEIGHT + vGap);







                c.setBounds(x, y, cardWidth, CARD_HEIGHT);







            }







        }















        @Override







        public Dimension getPreferredSize() {







            int count = getComponentCount();







            int width = getWidth();







            if (width <= 0 && getParent() != null) {







                width = getParent().getWidth();







            }







            if (width <= 0) {







                width = 860;







            }







            if (count == 0) {







                return new Dimension(width, PADDING.top + PADDING.bottom);







            }







            int cols = computeColumns(width);







            int rows = (count + cols - 1) / cols;







            int totalHeight = PADDING.top + rows * CARD_HEIGHT + Math.max(0, rows - 1) * vGap + PADDING.bottom;







            return new Dimension(width, totalHeight);







        }















        @Override







        public Dimension getMaximumSize() {







            Dimension pref = getPreferredSize();







            return new Dimension(Integer.MAX_VALUE, pref.height);







        }







    }







}







