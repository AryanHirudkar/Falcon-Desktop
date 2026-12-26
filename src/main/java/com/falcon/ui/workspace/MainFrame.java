package com.falcon.ui.workspace;

import com.falcon.components.buttons.SidebarButton;
import com.falcon.models.User;
import com.falcon.services.BackupCatalogService;
import com.falcon.services.BackupService;
import com.falcon.services.FolderMonitorService;
import com.falcon.services.FolderService;
import com.falcon.services.PaymentService;
import com.falcon.services.ShareService;
import com.falcon.services.SnapshotService;
import com.falcon.services.SupabaseStorageService;
import com.falcon.ui.BaseFrame;
import com.falcon.ui.FalconTray;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Dimensions;
import com.falcon.ui.theme.Fonts;
import com.falcon.utils.FalconIcons;
import com.formdev.flatlaf.extras.FlatSVGIcon;

import javax.swing.*;
import javax.swing.border.CompoundBorder;
import javax.swing.border.EmptyBorder;
import javax.swing.border.MatteBorder;
import java.awt.*;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

public class MainFrame extends BaseFrame {
    private WorkspacePanel workspacePanel;
    private MyFilesPanel myFilesPanel;
    private CheckpointsPanel checkpointsPanel;

    private final User user;
    private final SupabaseStorageService supabaseStorageService = new SupabaseStorageService();
    private final BackupService backupService = new BackupService(supabaseStorageService);
    private final ShareService shareService = new ShareService(supabaseStorageService);
    private final FolderMonitorService folderMonitorService = new FolderMonitorService(backupService, FolderMonitorService.ACTIVE_DEBOUNCE_DELAY_MS);
    private final PaymentService paymentService = new PaymentService(supabaseStorageService);
    private JPanel contentArea;
    private CardLayout cardLayout;
    private TimelinePanel timelinePanel;
    private SharingPanel sharingPanel;
    private DownloadsPanel downloadsPanel;
    private AccountPanel accountPanel;
    private SettingsPanel settingsPanel;
    private PremiumPanel premiumPanel;
    private String currentNavPage = "Overview";
    private Map<String, SidebarButton> navButtons = new HashMap<>();
    private final AtomicBoolean sessionShutDown = new AtomicBoolean(false);
    private Timer transferStatusTimer;
    private FalconTray tray;

    public static final String PAGE_ACCOUNT = "Account";
    public static final String PAGE_SETTINGS = "Settings";
    public static final String PAGE_PREMIUM = "Premium";
    private ProfileMenu profileMenu;
    private long profileMenuHiddenAt;

    public MainFrame(User user) {
        super("Falcon");
        this.user = user;
        backupService.useCloudCatalog(new BackupCatalogService(supabaseStorageService));
        setResizable(true);
        setMinimumSize(new Dimension(Dimensions.MIN_WINDOW_WIDTH, Dimensions.MIN_WINDOW_HEIGHT));
        setSize(Dimensions.WINDOW_WIDTH, Dimensions.WINDOW_HEIGHT);
        setLocationRelativeTo(null);
        setExtendedState(JFrame.MAXIMIZED_BOTH);
        initialize();
        tray = FalconTray.register(this::showFromLauncher, this::exitApplication);
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
    }

    public void showAtStartup(boolean background) {
        if (!(background && tray != null)) showFromLauncher();
    }

    public boolean showFromLauncher() {
        if (sessionShutDown.get()) return false;
        setExtendedState(getExtendedState() & ~Frame.ICONIFIED);
        setVisible(true);
        toFront();
        return true;
    }

    private void exitApplication() {
        dispose();
        System.exit(0);
    }

    private void initialize() {
        setLayout(new BorderLayout());

        // Sidebar
        JPanel sidebar = new JPanel();
        sidebar.setBackground(Colors.SIDEBAR);
        sidebar.setLayout(new BoxLayout(sidebar, BoxLayout.Y_AXIS));
        sidebar.setPreferredSize(new Dimension(Dimensions.SIDEBAR_WIDTH, 0));
        sidebar.setMinimumSize(new Dimension(Dimensions.SIDEBAR_WIDTH, 0));
        sidebar.setMaximumSize(new Dimension(Dimensions.SIDEBAR_WIDTH, Integer.MAX_VALUE));
        sidebar.setBorder(new CompoundBorder(
                new MatteBorder(0, 0, 0, 1, Colors.BORDER),
                new EmptyBorder(20, 10, 18, 10)
        ));

        // Logo in sidebar
        JPanel logoPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        logoPanel.setOpaque(false);
        logoPanel.setAlignmentX(Component.CENTER_ALIGNMENT);
        logoPanel.setMaximumSize(new Dimension(Dimensions.SIDEBAR_NAV_WIDTH, 54));
        logoPanel.setBorder(new EmptyBorder(6, 12, 26, 10));

        JLabel logoIcon = new JLabel(new FlatSVGIcon(getClass().getResource("/images/falcon_logo.svg")).derive(30, 30));
        JLabel logoText = new JLabel("Falcon");
        logoText.setFont(Fonts.HEADING.deriveFont(Font.BOLD, 21f));
        logoText.setForeground(Colors.SIDEBAR_ACTIVE_TEXT);

        logoPanel.add(logoIcon);
        logoPanel.add(logoText);
        sidebar.add(logoPanel);

        // Content Area
        cardLayout = new CardLayout();
        contentArea = new JPanel(cardLayout);
        contentArea.setBackground(Colors.BACKGROUND);

        // Add pages
        workspacePanel = new WorkspacePanel(user, folderMonitorService, backupService,
                new SnapshotService(supabaseStorageService));
        contentArea.add(workspacePanel, "Overview");
        myFilesPanel = new MyFilesPanel(backupService, new SnapshotService(supabaseStorageService), user.getId());
        contentArea.add(myFilesPanel, "Repositories");
        checkpointsPanel = new CheckpointsPanel(backupService, new SnapshotService(supabaseStorageService),
                new FolderService(), user.getId());
        contentArea.add(checkpointsPanel, "Checkpoints");
        myFilesPanel.setOnCheckpointCreated(() -> {
            if (checkpointsPanel != null) {
                checkpointsPanel.refresh();
            }
        });
        checkpointsPanel.setOnDataChanged(() -> {
            if (myFilesPanel != null) {
                myFilesPanel.refresh();
            }
            if (timelinePanel != null) {
                timelinePanel.refresh();
            }
        });
        folderMonitorService.setOnBackupCreated(() -> {
            if (myFilesPanel != null) {
                myFilesPanel.refresh();
            }
            if (timelinePanel != null) {
                timelinePanel.refresh();
            }
        });
        timelinePanel = new TimelinePanel(backupService, user.getId());
        contentArea.add(timelinePanel, "Activity");
        sharingPanel = new SharingPanel(shareService, user.getId());
        contentArea.add(sharingPanel, "Sharing");

        downloadsPanel = new DownloadsPanel(new com.falcon.services.DownloadService(), shareService, user.getId());
        contentArea.add(downloadsPanel, "Downloads");
        // Account area (opened from the profile menu, not the nav list)
        accountPanel = new AccountPanel(user, new com.falcon.services.FolderService(), backupService);
        contentArea.add(accountPanel, PAGE_ACCOUNT);
        settingsPanel = new SettingsPanel(user, supabaseStorageService.isConfigured());
        contentArea.add(settingsPanel, PAGE_SETTINGS);
        premiumPanel = new PremiumPanel(user, paymentService);
        contentArea.add(premiumPanel, PAGE_PREMIUM);
        profileMenu = new ProfileMenu(this, user);
        profileMenu.addPopupMenuListener(new javax.swing.event.PopupMenuListener() {
            @Override public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) { }
            @Override public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) { profileMenuHiddenAt = System.currentTimeMillis(); }
            @Override public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) { }
        });

        // Navigation
        addNavButton(sidebar, "Overview", FalconIcons.folder(Colors.SIDEBAR_TEXT, 17));
        addNavButton(sidebar, "Repositories", FalconIcons.file(Colors.SIDEBAR_TEXT, 17));
        addNavButton(sidebar, "Checkpoints", FalconIcons.camera(Colors.SIDEBAR_TEXT, 17));
        addNavButton(sidebar, "Activity", FalconIcons.history(Colors.SIDEBAR_TEXT, 17));
        addNavButton(sidebar, "Sharing", FalconIcons.users(Colors.SIDEBAR_TEXT, 17));
        addNavButton(sidebar, "Downloads", FalconIcons.download(Colors.SIDEBAR_TEXT, 17));

        sidebar.add(Box.createVerticalGlue());

        // Subtle divider above profile chip
        JPanel bottomDivider = new JPanel();
        bottomDivider.setOpaque(true);
        bottomDivider.setBackground(Colors.BORDER);
        bottomDivider.setAlignmentX(Component.CENTER_ALIGNMENT);
        bottomDivider.setMaximumSize(new Dimension(Dimensions.SIDEBAR_NAV_WIDTH - 16, 1));
        bottomDivider.setPreferredSize(new Dimension(Dimensions.SIDEBAR_NAV_WIDTH - 16, 1));
        sidebar.add(bottomDivider);
        sidebar.add(Box.createVerticalStrut(10));

        // Profile chip at the bottom of the sidebar (accessible from every screen)
        JPanel profileChip = new JPanel(new BorderLayout(10, 0)) {
            private boolean hover = false;
            {
                addMouseListener(new java.awt.event.MouseAdapter() {
                    @Override public void mouseEntered(java.awt.event.MouseEvent e) { hover = true; repaint(); }
                    @Override public void mouseExited(java.awt.event.MouseEvent e) { hover = false; repaint(); }
                    @Override public void mousePressed(java.awt.event.MouseEvent e) {
                        showProfileMenu(thisPanel(), false, true);
                    }
                });
            }
            private JPanel thisPanel() { return this; }
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (hover) {
                    g2.setColor(Colors.SIDEBAR_HOVER);
                    g2.fillRoundRect(4, 0, getWidth() - 8, getHeight(), Dimensions.BUTTON_RADIUS, Dimensions.BUTTON_RADIUS);
                }
                g2.dispose();
                super.paintComponent(g);
            }
        };
        profileChip.setOpaque(false);
        profileChip.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        profileChip.setBorder(new EmptyBorder(7, 12, 7, 12));
        profileChip.setAlignmentX(Component.CENTER_ALIGNMENT);
        profileChip.setMaximumSize(new Dimension(Dimensions.SIDEBAR_NAV_WIDTH, 48));
        profileChip.setPreferredSize(new Dimension(Dimensions.SIDEBAR_NAV_WIDTH, 48));

        JLabel avatarLabel = ProfileMenu.createAvatar(user, 32);

        JPanel textPanel = new JPanel();
        textPanel.setLayout(new BoxLayout(textPanel, BoxLayout.Y_AXIS));
        textPanel.setOpaque(false);
        JLabel nameLabel = new JLabel(user.getUsername());
        nameLabel.setFont(Fonts.SMALL.deriveFont(Font.BOLD, 13f));
        nameLabel.setForeground(Colors.SIDEBAR_ACTIVE_TEXT);
        JLabel subLabel = new JLabel("Account & Settings");
        subLabel.setFont(Fonts.CAPTION.deriveFont(11f));
        subLabel.setForeground(Colors.SIDEBAR_TEXT);
        textPanel.add(Box.createVerticalGlue());
        textPanel.add(nameLabel);
        textPanel.add(Box.createVerticalStrut(1));
        textPanel.add(subLabel);
        textPanel.add(Box.createVerticalGlue());

        profileChip.add(avatarLabel, BorderLayout.WEST);
        profileChip.add(textPanel, BorderLayout.CENTER);

        sidebar.add(profileChip);

        add(sidebar, BorderLayout.WEST);
        JPanel mainArea = new JPanel(new BorderLayout());
        mainArea.add(contentArea, BorderLayout.CENTER);
        mainArea.add(createTransferStatus(), BorderLayout.SOUTH);
        add(mainArea, BorderLayout.CENTER);

        // Select default
        selectNav("Overview");

        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (tray != null) setVisible(false);
                else exitApplication();
            }
        });
    }

    private JPanel createTransferStatus() {
        JPanel status = new JPanel(new FlowLayout(FlowLayout.LEFT, 12, 5));
        status.setBackground(Colors.BACKGROUND);
        JLabel label = new JLabel();
        label.setForeground(Colors.TEXT);
        JProgressBar progress = new JProgressBar(0, 100);
        status.add(label);
        status.add(progress);
        status.setVisible(false);

        transferStatusTimer = new Timer(50, event -> {
            var transfers = supabaseStorageService.getActiveTransfers();
            if (transfers.isEmpty()) {
                status.setVisible(false);
                progress.setIndeterminate(false);
                return;
            }

            int percent = -1;
            if (transfers.size() == 1) {
                var transfer = transfers.getFirst();
                label.setText(transfer.upload() ? "Uploading file…" : "Downloading file…");
                percent = transfer.percent();
            } else {
                label.setText("Transferring files…");
            }
            progress.setIndeterminate(percent < 0);
            progress.setStringPainted(percent >= 0);
            if (percent >= 0) progress.setValue(percent);
            status.setVisible(true);
        });
        transferStatusTimer.start();
        return status;
    }

    @Override
    public void dispose() {
        shutdownSession();
        super.dispose();
    }

    public void showProfileMenu(Component anchor, boolean alignRight, boolean alignBottom) {
        if (System.currentTimeMillis() - profileMenuHiddenAt < 250) {
            return;
        }

        profileMenu = new ProfileMenu(this, user);
        profileMenu.addPopupMenuListener(new javax.swing.event.PopupMenuListener() {
            @Override public void popupMenuWillBecomeVisible(javax.swing.event.PopupMenuEvent e) { }
            @Override public void popupMenuWillBecomeInvisible(javax.swing.event.PopupMenuEvent e) { profileMenuHiddenAt = System.currentTimeMillis(); }
            @Override public void popupMenuCanceled(javax.swing.event.PopupMenuEvent e) { }
        });

        profileMenu.pack();
        int x = alignRight ? anchor.getWidth() - profileMenu.getPreferredSize().width : 0;
        int y = alignBottom ? -profileMenu.getPreferredSize().height - 6 : anchor.getHeight() + 6;
        profileMenu.show(anchor, x, y);
    }

    public void logout() {
        com.falcon.services.SessionManager.clearSession();
        dispose();
        new com.falcon.ui.auth.LoginFrame().setVisible(true);
    }

    /**
     * Stops folder monitoring and the backup upload executor.
     * Safe to call from window close and from logout ({@link #dispose()}).
     */
    void shutdownSession() {
        if (!sessionShutDown.compareAndSet(false, true)) {
            return;
        }
        if (tray != null) {
            tray.close();
            tray = null;
        }
        if (transferStatusTimer != null) transferStatusTimer.stop();
        if (workspacePanel != null) workspacePanel.close();
        folderMonitorService.stopAll();
        backupService.shutdown();
    }

    private void addNavButton(JPanel sidebar, String name, Icon icon) {
        SidebarButton btn = new SidebarButton(name, icon);
        btn.setAlignmentX(Component.CENTER_ALIGNMENT);
        btn.setMaximumSize(new Dimension(Dimensions.SIDEBAR_NAV_WIDTH, Dimensions.SIDEBAR_NAV_HEIGHT));
        btn.setPreferredSize(new Dimension(Dimensions.SIDEBAR_NAV_WIDTH, Dimensions.SIDEBAR_NAV_HEIGHT));

        btn.addActionListener(e -> selectNav(name));

        navButtons.put(name, btn);
        sidebar.add(btn);
        sidebar.add(Box.createVerticalStrut(4));
    }

    public void selectNav(String name) {
        this.currentNavPage = name;
        updateNavButtonVisuals();
        cardLayout.show(contentArea, name);
        if ("Overview".equals(name)) {
            if (workspacePanel != null) {
                workspacePanel.refreshNotifications();
            }
        } else if ("Repositories".equals(name)) {
            myFilesPanel.refresh();
        } else if ("Checkpoints".equals(name)) {
            checkpointsPanel.refresh();
        } else if ("Activity".equals(name)) {
            timelinePanel.refresh();
        } else if ("Sharing".equals(name)) {
            sharingPanel.refresh();
        } else if ("Downloads".equals(name)) {
            downloadsPanel.refresh();
        } else if (PAGE_ACCOUNT.equals(name)) {
            if (accountPanel != null) {
                accountPanel.rebuild();
            }
        } else if (PAGE_PREMIUM.equals(name)) {
            premiumPanel.syncAndRebuild();
        }
    }

    private void updateNavButtonVisuals() {
        for (Map.Entry<String, SidebarButton> entry : navButtons.entrySet()) {
            boolean isSelected = entry.getKey().equals(currentNavPage);
            entry.getValue().setSelectedState(isSelected);
            Color iconColor = isSelected ? Colors.SIDEBAR_ACTIVE_TEXT : Colors.SIDEBAR_TEXT;
            String key = entry.getKey();
            if (key.equals("Overview")) entry.getValue().setIcon(FalconIcons.folder(iconColor, 17));
            else if (key.equals("Repositories")) entry.getValue().setIcon(FalconIcons.file(iconColor, 17));
            else if (key.equals("Checkpoints")) entry.getValue().setIcon(FalconIcons.camera(iconColor, 17));
            else if (key.equals("Activity")) entry.getValue().setIcon(FalconIcons.history(iconColor, 17));
            else if (key.equals("Sharing")) entry.getValue().setIcon(FalconIcons.users(iconColor, 17));
            else if (key.equals("Downloads")) entry.getValue().setIcon(FalconIcons.download(iconColor, 17));
        }
    }

    public void refreshTheme() {
        updateNavButtonVisuals();
        if (workspacePanel != null) {
            workspacePanel.refresh();
        }
        if (myFilesPanel != null) {
            myFilesPanel.refresh();
        }
        if (checkpointsPanel != null) {
            checkpointsPanel.refresh();
        }
        if (timelinePanel != null) {
            timelinePanel.refresh();
        }
        if (sharingPanel != null) {
            sharingPanel.refreshTheme();
        }
        if (downloadsPanel != null) {
            downloadsPanel.refresh();
        }
        if (accountPanel != null) {
            accountPanel.rebuild();
        }
        if (premiumPanel != null) {
            premiumPanel.rebuild();
        }
    }

    public Map<String, SidebarButton> getNavButtons() {
        return navButtons;
    }

    public JPanel getContentArea() {
        return contentArea;
    }

    public SharingPanel getSharingPanel() {
        return sharingPanel;
    }

    public AccountPanel getAccountPanel() {
        return accountPanel;
    }

    public CheckpointsPanel getCheckpointsPanel() {
        return checkpointsPanel;
    }

    public MyFilesPanel getMyFilesPanel() {
        return myFilesPanel;
    }

    public WorkspacePanel getWorkspacePanel() {
        return workspacePanel;
    }

    public PremiumPanel getPremiumPanel() {
        return premiumPanel;
    }

    public PaymentService getPaymentService() {
        return paymentService;
    }
}
