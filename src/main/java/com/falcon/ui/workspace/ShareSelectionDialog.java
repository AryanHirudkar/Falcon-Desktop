package com.falcon.ui.workspace;

import com.falcon.components.buttons.FalconButton;
import com.falcon.components.inputs.FalconTextField;
import com.falcon.models.Backup;
import com.falcon.services.ShareService;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;
import com.falcon.ui.theme.Theme;
import com.falcon.utils.FalconIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.border.MatteBorder;
import javax.swing.event.DocumentEvent;
import javax.swing.event.DocumentListener;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

public class ShareSelectionDialog extends JDialog {
    private final Map<String, List<Backup>> groupedBackups;
    private final List<ShareService.ShareableFolderTarget> shareableFolders;
    private final boolean folderMode;
    private Backup selectedBackup = null;
    private ShareService.ShareableFolderTarget selectedFolder = null;
    
    private JPanel fileListPanel;
    private JPanel versionListPanel;
    private String currentSelectedPath = null;
    private FalconTextField searchField;
    private JScrollPane fileScroll;
    private JScrollPane versionScroll;

    private FalconButton btnSelect;
    private FalconButton btnCancel;

    public ShareSelectionDialog(Window owner, Map<String, List<Backup>> groupedBackups) {
        super(owner, "Select File to Share", ModalityType.APPLICATION_MODAL);
        this.groupedBackups = groupedBackups;
        this.shareableFolders = null;
        this.folderMode = false;
        initDialogUI();
        renderFileList("");
    }

    public ShareSelectionDialog(Window owner, List<ShareService.ShareableFolderTarget> shareableFolders) {
        super(owner, "Select Folder to Share", ModalityType.APPLICATION_MODAL);
        this.groupedBackups = null;
        this.shareableFolders = shareableFolders;
        this.folderMode = true;
        initDialogUI();
        renderFolderList("");
    }

    private void initDialogUI() {
        setSize(550, 480);
        setLocationRelativeTo(getOwner());
        setResizable(false);
        
        JPanel contentPane = new JPanel(new BorderLayout());
        contentPane.setBackground(Colors.BACKGROUND);
        
        // Search Header
        JPanel header = new JPanel(new BorderLayout());
        header.setOpaque(false);
        header.setBorder(new EmptyBorder(16, 20, 12, 20));
        
        searchField = new FalconTextField(folderMode ? "Search folders..." : "Search files...", null);
        searchField.setPreferredSize(new Dimension(500, 36));
        searchField.getDocument().addDocumentListener(new DocumentListener() {
            public void insertUpdate(DocumentEvent e) { if (folderMode) filterFolders(); else filterFiles(); }
            public void removeUpdate(DocumentEvent e) { if (folderMode) filterFolders(); else filterFiles(); }
            public void changedUpdate(DocumentEvent e) { if (folderMode) filterFolders(); else filterFiles(); }
        });
        header.add(searchField, BorderLayout.CENTER);
        contentPane.add(header, BorderLayout.NORTH);
        
        // File/Folder list
        fileListPanel = new JPanel();
        fileListPanel.setLayout(new BoxLayout(fileListPanel, BoxLayout.Y_AXIS));
        fileListPanel.setOpaque(false);
        
        fileScroll = new JScrollPane(fileListPanel);
        fileScroll.setBorder(BorderFactory.createLineBorder(Colors.BORDER));
        fileScroll.getViewport().setBackground(Colors.CARD);
        
        if (folderMode) {
            JPanel listWrapper = new JPanel(new BorderLayout());
            listWrapper.setOpaque(false);
            listWrapper.setBorder(new EmptyBorder(0, 20, 16, 20));
            listWrapper.add(fileScroll, BorderLayout.CENTER);
            contentPane.add(listWrapper, BorderLayout.CENTER);
        } else {
            // Split view for File + Version
            JPanel splitView = new JPanel(new GridLayout(1, 2, 12, 0));
            splitView.setOpaque(false);
            splitView.setBorder(new EmptyBorder(0, 20, 16, 20));
            
            // Version list
            versionListPanel = new JPanel();
            versionListPanel.setLayout(new BoxLayout(versionListPanel, BoxLayout.Y_AXIS));
            versionListPanel.setOpaque(false);
            
            versionScroll = new JScrollPane(versionListPanel);
            versionScroll.setBorder(BorderFactory.createLineBorder(Colors.BORDER));
            versionScroll.getViewport().setBackground(Colors.CARD);
            
            splitView.add(fileScroll);
            splitView.add(versionScroll);
            contentPane.add(splitView, BorderLayout.CENTER);
        }
        
        // Footer
        JPanel footer = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 12));
        footer.setBackground(Colors.CARD);
        footer.setBorder(new MatteBorder(1, 0, 0, 0, Colors.BORDER));
        
        btnSelect = new FalconButton("Select", true);
        btnSelect.setName("shareBrowseSelectBtn");
        btnSelect.setEnabled(false);
        btnSelect.addActionListener(e -> confirmSelection());

        btnCancel = new FalconButton("Cancel", false);
        btnCancel.setName("shareBrowseCancelBtn");
        btnCancel.addActionListener(e -> {
            selectedBackup = null;
            selectedFolder = null;
            dispose();
        });

        footer.add(btnSelect);
        footer.add(btnCancel);
        getRootPane().setDefaultButton(btnSelect);
        contentPane.add(footer, BorderLayout.SOUTH);
        
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent e) {
                selectedBackup = null;
                selectedFolder = null;
            }
        });
        getRootPane().registerKeyboardAction(e -> btnCancel.doClick(),
                KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_ESCAPE, 0),
                JComponent.WHEN_IN_FOCUSED_WINDOW);

        setContentPane(contentPane);
    }

    private void filterFolders() {
        renderFolderList(searchField.getText().trim().toLowerCase());
        selectedFolder = null;
        btnSelect.setEnabled(false);
    }

    private void renderFolderList(String query) {
        fileListPanel.removeAll();
        if (shareableFolders != null) {
            for (ShareService.ShareableFolderTarget target : shareableFolders) {
                String label = target.getDisplayPath() != null ? target.getDisplayPath() : target.getFolderName();
                String absPath = target.getAbsolutePath() != null ? target.getAbsolutePath() : "";
                if (!query.isEmpty()
                        && !label.toLowerCase().contains(query)
                        && !absPath.toLowerCase().contains(query)) {
                    continue;
                }

                JPanel item = new JPanel(new BorderLayout(10, 0));
                item.setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));
                item.setBorder(new EmptyBorder(8, 12, 8, 12));
                boolean isSelected = (selectedFolder != null
                        && selectedFolder.getFolderId() == target.getFolderId()
                        && java.util.Objects.equals(selectedFolder.getSubfolderRelativePath(), target.getSubfolderRelativePath()));

                item.setBackground(isSelected
                        ? Colors.PRIMARY_SOFT
                        : Colors.CARD);
                item.setOpaque(true);

                JLabel icon = new JLabel(FalconIcons.folder(Colors.PRIMARY, 18));
                item.add(icon, BorderLayout.WEST);

                JPanel textPanel = new JPanel(new GridLayout(2, 1));
                textPanel.setOpaque(false);

                JLabel nameLbl = new JLabel(label);
                nameLbl.setFont(Fonts.BODY.deriveFont(Font.BOLD, 12f));
                nameLbl.setForeground(Colors.TEXT);

                String meta = target.getFileCount() + (target.getFileCount() == 1 ? " file" : " files");
                if (target.getSubfolderCount() > 0) {
                    meta += " \u00B7 " + target.getSubfolderCount() + (target.getSubfolderCount() == 1 ? " subfolder" : " subfolders");
                }
                if (!absPath.isEmpty()) {
                    meta += " \u00B7 " + absPath;
                }
                JLabel pathLbl = new JLabel(meta);
                pathLbl.setFont(Fonts.CAPTION);
                pathLbl.setForeground(Colors.SUBTEXT);

                textPanel.add(nameLbl);
                textPanel.add(pathLbl);
                item.add(textPanel, BorderLayout.CENTER);

                item.setCursor(new Cursor(Cursor.HAND_CURSOR));
                item.addMouseListener(new MouseAdapter() {
                    @Override
                    public void mousePressed(MouseEvent e) {
                        selectedFolder = target;
                        renderFolderList(query);
                        btnSelect.setEnabled(true);
                        if (e.getClickCount() >= 2) {
                            confirmSelection();
                        }
                    }
                    @Override
                    public void mouseEntered(MouseEvent e) {
                        if (selectedFolder == null
                                || selectedFolder.getFolderId() != target.getFolderId()
                                || !java.util.Objects.equals(selectedFolder.getSubfolderRelativePath(), target.getSubfolderRelativePath())) {
                            item.setBackground(Colors.CARD_HOVER);
                        }
                    }
                    @Override
                    public void mouseExited(MouseEvent e) {
                        if (selectedFolder == null
                                || selectedFolder.getFolderId() != target.getFolderId()
                                || !java.util.Objects.equals(selectedFolder.getSubfolderRelativePath(), target.getSubfolderRelativePath())) {
                            item.setBackground(Colors.CARD);
                        }
                    }
                });

                fileListPanel.add(item);
                fileListPanel.add(new JSeparator());
            }
        }
        fileListPanel.add(Box.createVerticalGlue());
        fileListPanel.revalidate();
        fileListPanel.repaint();
    }
    
    private void filterFiles() {
        renderFileList(searchField.getText().trim().toLowerCase());
        versionListPanel.removeAll();
        versionListPanel.revalidate();
        versionListPanel.repaint();
        currentSelectedPath = null;
        selectedBackup = null;
        btnSelect.setEnabled(false);
    }
    
    private void renderFileList(String query) {
        fileListPanel.removeAll();
        for (Map.Entry<String, List<Backup>> entry : groupedBackups.entrySet()) {
            List<Backup> versions = entry.getValue();
            if (versions == null || versions.isEmpty()) continue;
            List<Backup> validVersions = versions.stream()
                .filter(v -> v != null && !"DELETED".equalsIgnoreCase(v.getEventType()))
                .toList();
            if (validVersions.isEmpty()) continue;

            String path = entry.getKey() != null ? entry.getKey() : groupKey(validVersions.get(0));
            String fileName = validVersions.get(0).getFileName() != null ? validVersions.get(0).getFileName() : "";
            if (!query.isEmpty() && !fileName.toLowerCase().contains(query) && !path.toLowerCase().contains(query)) {
                continue;
            }
            
            JPanel item = new JPanel(new BorderLayout(8, 0));
            item.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
            item.setBorder(new EmptyBorder(8, 12, 8, 12));
            boolean isSelected = path.equals(currentSelectedPath);
            
            item.setBackground(isSelected 
                ? Colors.PRIMARY_SOFT
                : Colors.CARD);
            item.setOpaque(true);
            
            JLabel icon = new JLabel(FalconIcons.file(Colors.SUBTEXT, 16));
            item.add(icon, BorderLayout.WEST);
            
            JPanel textPanel = new JPanel(new GridLayout(2, 1));
            textPanel.setOpaque(false);
            
            JLabel nameLbl = new JLabel(fileName);
            nameLbl.setFont(Fonts.BODY.deriveFont(Font.BOLD, 12f));
            nameLbl.setForeground(Colors.TEXT);
            
            JLabel pathLbl = new JLabel(validVersions.size() + (validVersions.size() == 1 ? " version" : " versions"));
            pathLbl.setFont(Fonts.CAPTION);
            pathLbl.setForeground(Colors.SUBTEXT);
            
            textPanel.add(nameLbl);
            textPanel.add(pathLbl);
            item.add(textPanel, BorderLayout.CENTER);
            
            item.setCursor(new Cursor(Cursor.HAND_CURSOR));
            item.addMouseListener(new MouseAdapter() {
                @Override
                public void mousePressed(MouseEvent e) {
                    currentSelectedPath = path;
                    selectedBackup = latestVersion(validVersions);
                    renderFileList(query);
                    renderVersionList(validVersions);
                    btnSelect.setEnabled(selectedBackup != null);
                }
                @Override
                public void mouseEntered(MouseEvent e) {
                    if (!path.equals(currentSelectedPath)) {
                        item.setBackground(Colors.CARD_HOVER);
                    }
                }
                @Override
                public void mouseExited(MouseEvent e) {
                    if (!path.equals(currentSelectedPath)) {
                        item.setBackground(Colors.CARD);
                    }
                }
            });
            
            fileListPanel.add(item);
            fileListPanel.add(new JSeparator());
        }
        
        fileListPanel.add(Box.createVerticalGlue());
        fileListPanel.revalidate();
        fileListPanel.repaint();
    }
    
    private void renderVersionList(List<Backup> versions) {
        versionListPanel.removeAll();
        for (Backup b : versions) {
            if (b == null || "DELETED".equalsIgnoreCase(b.getEventType())) {
                continue;
            }
            JPanel item = new JPanel(new BorderLayout(8, 0));
            item.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
            item.setBorder(new EmptyBorder(8, 12, 8, 12));
            boolean isSelected = (selectedBackup != null && b.getId() == selectedBackup.getId());
            
            item.setBackground(isSelected 
                ? Colors.PRIMARY_SOFT
                : Colors.CARD);
            item.setOpaque(true);
            
            JPanel textPanel = new JPanel(new GridLayout(2, 1));
            textPanel.setOpaque(false);
            
            JLabel verLbl = new JLabel("Version " + b.getVersion());
            verLbl.setFont(Fonts.BODY.deriveFont(Font.BOLD, 12f));
            verLbl.setForeground(Colors.TEXT);
            
            String displayTime = b.getCreatedAt();
            try {
                LocalDateTime dt = LocalDateTime.parse(displayTime, DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
                displayTime = dt.format(DateTimeFormatter.ofPattern("MMM d, yyyy HH:mm"));
            } catch (Exception ignored) {}
            
            JLabel timeLbl = new JLabel(displayTime);
            timeLbl.setFont(Fonts.CAPTION);
            timeLbl.setForeground(Colors.SUBTEXT);
            
            textPanel.add(verLbl);
            textPanel.add(timeLbl);
            item.add(textPanel, BorderLayout.CENTER);
            
            item.setCursor(new Cursor(Cursor.HAND_CURSOR));
            item.addMouseListener(new MouseAdapter() {
                @Override
                    public void mousePressed(MouseEvent e) {
                    selectedBackup = b;
                    renderVersionList(versions);
                    btnSelect.setEnabled(true);
                    if (e.getClickCount() >= 2) {
                        confirmSelection();
                    }
                }
                @Override
                public void mouseEntered(MouseEvent e) {
                    if (selectedBackup == null || b.getId() != selectedBackup.getId()) {
                        item.setBackground(Colors.CARD_HOVER);
                    }
                }
                @Override
                public void mouseExited(MouseEvent e) {
                    if (selectedBackup == null || b.getId() != selectedBackup.getId()) {
                        item.setBackground(Colors.CARD);
                    }
                }
            });
            
            versionListPanel.add(item);
            versionListPanel.add(new JSeparator());
        }
        
        versionListPanel.add(Box.createVerticalGlue());
        versionListPanel.revalidate();
        versionListPanel.repaint();
    }
    
    public Backup getSelectedBackup() {
        return selectedBackup;
    }

    public ShareService.ShareableFolderTarget getSelectedFolder() {
        return selectedFolder;
    }

    public FalconButton getSelectButton() {
        return btnSelect;
    }

    public FalconButton getCancelButton() {
        return btnCancel;
    }

    public void selectBackupForTest(Backup backup) {
        if (backup == null) return;
        currentSelectedPath = backup.getOriginalPath();
        selectedBackup = backup;
        selectedFolder = null;
        if (!folderMode && groupedBackups != null) {
            List<Backup> versions = groupedBackups.get(currentSelectedPath);
            if (versions == null) {
                versions = groupedBackups.getOrDefault(groupKey(backup), List.of(backup));
            }
            renderFileList(searchField.getText().trim().toLowerCase());
            renderVersionList(versions);
        }
        btnSelect.setEnabled(true);
    }

    public void selectFolderForTest(ShareService.ShareableFolderTarget target) {
        if (target == null) return;
        selectedFolder = target;
        selectedBackup = null;
        if (folderMode) {
            renderFolderList(searchField.getText().trim().toLowerCase());
        }
        btnSelect.setEnabled(true);
    }

    private void confirmSelection() {
        if (folderMode) {
            if (selectedFolder == null) return;
        } else {
            if (selectedBackup == null || "DELETED".equalsIgnoreCase(selectedBackup.getEventType())) {
                return;
            }
        }
        dispose();
    }

    private static Backup latestVersion(List<Backup> versions) {
        if (versions == null || versions.isEmpty()) return null;
        Backup latest = null;
        for (Backup version : versions) {
            if (version == null || "DELETED".equalsIgnoreCase(version.getEventType())) {
                continue;
            }
            if (latest == null || version.getVersion() > latest.getVersion()) {
                latest = version;
            }
        }
        return latest;
    }

    private static String groupKey(Backup backup) {
        if (backup.getOriginalPath() != null && !backup.getOriginalPath().isBlank()) {
            return backup.getOriginalPath();
        }
        return "id:" + backup.getId();
    }
}
