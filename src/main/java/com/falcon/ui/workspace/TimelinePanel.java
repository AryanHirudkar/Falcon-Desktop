package com.falcon.ui.workspace;

import com.falcon.services.ActivityService;
import com.falcon.services.ActivityService.Activity;
import com.falcon.services.BackupService;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;
import com.falcon.utils.FalconIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

public class TimelinePanel extends JPanel {

    private final ActivityService activityService;
    private final int userId;
    private JPanel timelineContent;

    public TimelinePanel(BackupService backupService, int userId) {
        this.activityService = new ActivityService();
        this.userId = userId;

        setBackground(Colors.BACKGROUND);
        setLayout(new BorderLayout());
        setBorder(new EmptyBorder(
            com.falcon.ui.theme.Dimensions.PAGE_PADDING_VERTICAL,
            com.falcon.ui.theme.Dimensions.PAGE_PADDING_HORIZONTAL,
            com.falcon.ui.theme.Dimensions.PAGE_PADDING_VERTICAL,
            com.falcon.ui.theme.Dimensions.PAGE_PADDING_HORIZONTAL
        ));

        setupUI();
    }

    private void setupUI() {
        JPanel headerPanel = new JPanel();
        headerPanel.setLayout(new BoxLayout(headerPanel, BoxLayout.Y_AXIS));
        headerPanel.setOpaque(false);
        headerPanel.setBorder(new EmptyBorder(0, 0, 24, 0));

        JLabel title = new JLabel("Activity");
        title.setFont(Fonts.TITLE);
        title.setForeground(Colors.TEXT);
        title.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel subtitle = new JLabel("Recent activity across your repositories.");
        subtitle.setFont(Fonts.BODY);
        subtitle.setForeground(Colors.SUBTEXT);
        subtitle.setAlignmentX(Component.LEFT_ALIGNMENT);

        headerPanel.add(title);
        headerPanel.add(Box.createVerticalStrut(4));
        headerPanel.add(subtitle);

        add(headerPanel, BorderLayout.NORTH);

        timelineContent = new JPanel();
        timelineContent.setLayout(new BoxLayout(timelineContent, BoxLayout.Y_AXIS));
        timelineContent.setOpaque(false);

        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.add(timelineContent, BorderLayout.NORTH);

        JScrollPane scrollPane = new JScrollPane(wrapper);
        scrollPane.setBorder(BorderFactory.createEmptyBorder());
        scrollPane.setOpaque(false);
        scrollPane.getViewport().setOpaque(false);
        scrollPane.setVerticalScrollBarPolicy(JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED);
        scrollPane.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scrollPane.getVerticalScrollBar().setUnitIncrement(16);

        add(scrollPane, BorderLayout.CENTER);

        loadActivities();
    }

    public void refresh() {
        loadActivities();
    }

    private void loadActivities() {
        timelineContent.removeAll();
        JLabel loadingLabel = new JLabel("Loading activity...");
        loadingLabel.setFont(Fonts.BODY);
        loadingLabel.setForeground(Colors.SUBTEXT);
        loadingLabel.setAlignmentX(Component.LEFT_ALIGNMENT);
        loadingLabel.setBorder(new EmptyBorder(24, 8, 24, 0));
        timelineContent.add(loadingLabel);
        timelineContent.revalidate();
        timelineContent.repaint();

        new SwingWorker<List<Activity>, Void>() {
            @Override
            protected List<Activity> doInBackground() {
                return activityService.getActivitiesForUser(userId);
            }

            @Override
            protected void done() {
                try {
                    List<Activity> activities = get();
                    timelineContent.removeAll();

                    if (activities.isEmpty()) {
                        timelineContent.add(createEmptyState());
                    } else {
                        String currentDateGroup = "";
                        for (Activity activity : activities) {
                            String ts = activity.getCreatedAt();
                            String dateOnly = (ts != null && ts.length() >= 10) ? ts.substring(0, 10) : "Unknown Date";
                            String groupName = getDateGroupName(dateOnly);
                            
                            if (!groupName.equals(currentDateGroup)) {
                                if (!currentDateGroup.isEmpty()) {
                                    timelineContent.add(Box.createVerticalStrut(24));
                                }
                                JLabel dateLbl = new JLabel(groupName);
                                dateLbl.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 11f));
                                dateLbl.setForeground(Colors.SUBTEXT);
                                dateLbl.setBorder(new EmptyBorder(0, 8, 8, 0));
                                timelineContent.add(dateLbl);
                                currentDateGroup = groupName;
                            }
                            
                            timelineContent.add(createActivityRow(activity));
                            timelineContent.add(Box.createVerticalStrut(4));
                        }
                    }

                    timelineContent.revalidate();
                    timelineContent.repaint();
                } catch (Exception e) {
                    e.printStackTrace();
                    showErrorState();
                }
            }
        }.execute();
    }
    
    private String getDateGroupName(String dateStr) {
        try {
            LocalDate date = LocalDate.parse(dateStr);
            LocalDate today = LocalDate.now();
            if (date.equals(today)) return "TODAY";
            if (date.equals(today.minusDays(1))) return "YESTERDAY";
            return date.format(DateTimeFormatter.ofPattern("MMMM d, yyyy")).toUpperCase();
        } catch (Exception e) {
            return dateStr;
        }
    }

    private void showErrorState() {
        timelineContent.removeAll();
        JPanel errorPanel = new JPanel(new GridBagLayout());
        errorPanel.setOpaque(false);
        errorPanel.setBorder(new EmptyBorder(48, 0, 48, 0));

        JLabel errorLabel = new JLabel("Failed to load activity. Please try again.");
        errorLabel.setFont(Fonts.BODY);
        errorLabel.setForeground(Colors.ERROR);
        errorPanel.add(errorLabel);

        timelineContent.add(errorPanel);
        timelineContent.revalidate();
        timelineContent.repaint();
    }

    private JPanel createEmptyState() {
        JPanel emptyPanel = new JPanel();
        emptyPanel.setLayout(new BoxLayout(emptyPanel, BoxLayout.Y_AXIS));
        emptyPanel.setOpaque(false);
        emptyPanel.setBorder(new EmptyBorder(64, 0, 64, 0));

        JLabel iconLabel = new JLabel(FalconIcons.history(Colors.BORDER, 48));
        iconLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        
        JLabel emptyTitle = new JLabel("No recent activity");
        emptyTitle.setFont(Fonts.HEADING);
        emptyTitle.setForeground(Colors.TEXT);
        emptyTitle.setAlignmentX(Component.CENTER_ALIGNMENT);
        
        JLabel emptyLabel = new JLabel("When you monitor folders or create checkpoints, your activity will appear here.");
        emptyLabel.setFont(Fonts.BODY);
        emptyLabel.setForeground(Colors.SUBTEXT);
        emptyLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        
        emptyPanel.add(iconLabel);
        emptyPanel.add(Box.createVerticalStrut(16));
        emptyPanel.add(emptyTitle);
        emptyPanel.add(Box.createVerticalStrut(8));
        emptyPanel.add(emptyLabel);

        return emptyPanel;
    }

    private JPanel createActivityRow(Activity activity) {
        JPanel row = new JPanel(new BorderLayout(16, 0)) {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, super.getPreferredSize().height);
            }
        };
        row.setOpaque(false); 
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        row.setBorder(new EmptyBorder(10, 8, 10, 16));

        row.addMouseListener(new java.awt.event.MouseAdapter() {
            public void mouseEntered(java.awt.event.MouseEvent evt) {
                row.setOpaque(true);
                row.setBackground(Colors.CARD_HOVER);
                row.repaint();
            }
            public void mouseExited(java.awt.event.MouseEvent evt) {
                row.setOpaque(false);
                row.repaint();
            }
        });

        row.add(createIconBadge(activity.getActivityType()), BorderLayout.WEST);
        
        JPanel textPanel = new JPanel();
        textPanel.setLayout(new BoxLayout(textPanel, BoxLayout.Y_AXIS));
        textPanel.setOpaque(false);

        JLabel titleLabel = new JLabel(activity.getTitle());
        titleLabel.setFont(Fonts.BODY.deriveFont(Font.BOLD, 14f));
        titleLabel.setForeground(Colors.TEXT);
        textPanel.add(titleLabel);

        String details = activity.getDetails();
        if (details != null && !details.trim().isEmpty()) {
            textPanel.add(Box.createVerticalStrut(4));
            JLabel detailsLabel = new JLabel(details);
            detailsLabel.setFont(Fonts.BODY.deriveFont(13f));
            detailsLabel.setForeground(Colors.SUBTEXT);
            textPanel.add(detailsLabel);
        }

        row.add(textPanel, BorderLayout.CENTER);

        JLabel timeLabel = new JLabel(formatTimeOnly(activity.getCreatedAt()));
        timeLabel.setFont(Fonts.CAPTION.deriveFont(12f));
        timeLabel.setForeground(Colors.SUBTEXT);
        
        JPanel rightPanel = new JPanel(new BorderLayout());
        rightPanel.setOpaque(false);
        rightPanel.add(timeLabel, BorderLayout.NORTH); 

        row.add(rightPanel, BorderLayout.EAST);

        return row;
    }

    private JPanel createIconBadge(String activityType) {
        Color baseColor = Colors.PRIMARY;
        if (activityType != null) {
            if (activityType.contains("REMOVED") || activityType.contains("DELETED") || 
                activityType.contains("REVOKED") || activityType.contains("REJECTED")) {
                baseColor = Colors.SUBTEXT;
            } else if (activityType.contains("RESTORED") || activityType.contains("CREATED")) {
                baseColor = Colors.PRIMARY;
            }
        }
        
        Icon icon = getIconForType(activityType, baseColor);
        final Color bgColor = new Color(baseColor.getRed(), baseColor.getGreen(), baseColor.getBlue(), 25);
        
        JPanel badge = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(bgColor);
                g2.fillRoundRect(0, 0, getWidth(), getHeight(), 16, 16);
                g2.dispose();
            }
        };
        badge.setOpaque(false);
        badge.setPreferredSize(new Dimension(36, 36));
        badge.setMinimumSize(new Dimension(36, 36));
        badge.setMaximumSize(new Dimension(36, 36));
        
        JLabel iconLabel = new JLabel(icon);
        iconLabel.setHorizontalAlignment(SwingConstants.CENTER);
        badge.add(iconLabel, BorderLayout.CENTER);
        
        JPanel wrapper = new JPanel(new GridBagLayout());
        wrapper.setOpaque(false);
        wrapper.add(badge);
        
        return wrapper;
    }

    private Icon getIconForType(String activityType, Color color) {
        if (activityType == null) {
            return FalconIcons.clock(color, 16);
        }
        return switch (activityType) {
            case "FOLDER_ADDED", "FOLDER_REMOVED" -> FalconIcons.folder(color, 16);
            case "VERSION_CREATED" -> FalconIcons.file(color, 16);
            case "FILE_RESTORED" -> FalconIcons.history(color, 16);
            case "SNAPSHOT_CREATED", "SNAPSHOT_DELETED" -> FalconIcons.camera(color, 16);
            case "SHARE_REQUEST_SENT", "SHARE_REQUEST_ACCEPTED", "SHARE_REQUEST_REJECTED", "SHARE_ACCESS_REVOKED" -> FalconIcons.users(color, 16);
            case "FILE_RENAMED" -> FalconIcons.edit(color, 16);
            default -> FalconIcons.clock(color, 16);
        };
    }

    private String formatTimeOnly(String timestamp) {
        if (timestamp != null && timestamp.length() >= 16) {
            return timestamp.substring(11, 16);
        }
        return timestamp != null ? timestamp : "";
    }
}
