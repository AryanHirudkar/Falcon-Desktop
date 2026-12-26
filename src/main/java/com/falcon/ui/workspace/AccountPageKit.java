package com.falcon.ui.workspace;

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

/**
 * Small, presentation-only helpers shared by the account-area pages
 * (Account, Settings, Premium) so they look consistent.
 */
final class AccountPageKit {

    static final int CONTENT_MAX_WIDTH = 760;

    private AccountPageKit() {
    }

    /** Standard page shell: padded panel with a header (back link, title, subtitle) and a scrollable body. */
    static JPanel createPage(String title, String subtitle, JPanel column) {
        JPanel page = new JPanel(new BorderLayout());
        page.setBackground(Colors.BACKGROUND);
        page.setBorder(new EmptyBorder(
            Dimensions.PAGE_PADDING_VERTICAL - 12,
            Dimensions.PAGE_PADDING_HORIZONTAL,
            Dimensions.PAGE_PADDING_VERTICAL,
            Dimensions.PAGE_PADDING_HORIZONTAL
        ));

        // Create unified header that fits inside the column
        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.setOpaque(false);
        header.setBorder(new EmptyBorder(0, 0, 32, 0));
        header.setAlignmentX(Component.LEFT_ALIGNMENT);

        JComponent back = createBackLink(page);
        back.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel titleLabel = new JLabel(title);
        titleLabel.setFont(Fonts.TITLE.deriveFont(28f));
        titleLabel.setForeground(Colors.TEXT);
        titleLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        JLabel subtitleLabel = new JLabel(subtitle);
        subtitleLabel.setFont(Fonts.BODY);
        subtitleLabel.setForeground(Colors.SUBTEXT);
        subtitleLabel.setAlignmentX(Component.LEFT_ALIGNMENT);

        header.add(back);
        header.add(Box.createVerticalStrut(14));
        header.add(titleLabel);
        header.add(Box.createVerticalStrut(4));
        header.add(subtitleLabel);

        // Insert header at the top of the shared layout column
        column.add(header, 0);

        JPanel wrapper = new JPanel(new BorderLayout());
        wrapper.setOpaque(false);
        wrapper.add(leftAligned(column), BorderLayout.NORTH);

        JScrollPane scroll = new JScrollPane(wrapper);
        scroll.setBorder(BorderFactory.createEmptyBorder());
        scroll.setOpaque(false);
        scroll.getViewport().setOpaque(false);
        scroll.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        page.add(scroll, BorderLayout.CENTER);
        return page;
    }

    static JComponent createBackLink(JComponent parent) {
        JPanel wrap = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        wrap.setOpaque(false);
        JLabel back = new JLabel("Back to Overview", FalconIcons.backArrow(Colors.SUBTEXT, 14), SwingConstants.LEFT);
        back.setFont(Fonts.SMALL);
        back.setForeground(Colors.SUBTEXT);
        back.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        back.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                Window window = SwingUtilities.getWindowAncestor(parent);
                if (window instanceof MainFrame) {
                    ((MainFrame) window).selectNav("Overview");
                }
            }
            @Override
            public void mouseEntered(MouseEvent e) {
                back.setForeground(Colors.PRIMARY);
                back.setIcon(FalconIcons.backArrow(Colors.PRIMARY, 14));
            }
            @Override
            public void mouseExited(MouseEvent e) {
                back.setForeground(Colors.SUBTEXT);
                back.setIcon(FalconIcons.backArrow(Colors.SUBTEXT, 14));
            }
        });
        wrap.add(back);
        return wrap;
    }

    static JPanel createColumn() {
        JPanel column = new JPanel() {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(CONTENT_MAX_WIDTH, super.getMaximumSize().height);
            }
        };
        column.setLayout(new BoxLayout(column, BoxLayout.Y_AXIS));
        column.setOpaque(false);
        return column;
    }

    static JPanel leftAligned(JPanel column) {
        JPanel holder = new JPanel();
        holder.setLayout(new BoxLayout(holder, BoxLayout.X_AXIS));
        holder.setOpaque(false);
        column.setAlignmentY(Component.TOP_ALIGNMENT);
        holder.add(column);
        holder.add(Box.createHorizontalGlue());
        return holder;
    }

    static JLabel sectionCaption(String text) {
        JLabel label = new JLabel(text.toUpperCase());
        label.setFont(Fonts.CAPTION.deriveFont(Font.BOLD));
        label.setForeground(Colors.SUBTEXT);
        label.setBorder(new EmptyBorder(0, 0, 12, 0));
        label.setAlignmentX(Component.LEFT_ALIGNMENT);
        return label;
    }

    static JPanel section(JComponent... rows) {
        JPanel inner = new JPanel();
        inner.setLayout(new BoxLayout(inner, BoxLayout.Y_AXIS));
        inner.setOpaque(false);
        inner.setAlignmentX(Component.LEFT_ALIGNMENT);
        
        for (int i = 0; i < rows.length; i++) {
            rows[i].setAlignmentX(Component.LEFT_ALIGNMENT);
            inner.add(rows[i]);
            
            if (i < rows.length - 1) {
                JPanel sep = new JPanel();
                sep.setBackground(Colors.BORDER_SUBTLE);
                sep.setPreferredSize(new Dimension(0, 1));
                sep.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));
                sep.setAlignmentX(Component.LEFT_ALIGNMENT);
                inner.add(sep);
            }
        }

        JPanel box = new JPanel(new BorderLayout()) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(Colors.CARD);
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, Dimensions.CARD_RADIUS, Dimensions.CARD_RADIUS);
                g2.setColor(Colors.BORDER);
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, Dimensions.CARD_RADIUS, Dimensions.CARD_RADIUS);
                g2.dispose();
            }

            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        box.setOpaque(false);
        box.setBorder(new EmptyBorder(1, 1, 1, 1));
        box.setAlignmentX(Component.LEFT_ALIGNMENT);
        box.add(inner, BorderLayout.CENTER);
        return box;
    }

    static JPanel infoRow(String label, JComponent value) {
        JPanel row = new JPanel(new BorderLayout(16, 0)) {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        row.setOpaque(false);
        row.setBorder(new EmptyBorder(14, 18, 14, 18));

        JLabel name = new JLabel(label);
        name.setFont(Fonts.SMALL);
        name.setForeground(Colors.SUBTEXT);
        // Reduced preferred width from 200 to 140 to give value components (like Email) more room
        name.setPreferredSize(new Dimension(140, name.getPreferredSize().height));

        row.add(name, BorderLayout.WEST);
        row.add(value, BorderLayout.CENTER);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        return row;
    }

    static JPanel infoRow(String label, String value) {
        return infoRow(label, valueLabel(value));
    }

    static JLabel valueLabel(String value) {
        JLabel v = new JLabel(value == null || value.isBlank() ? "\u2014" : value);
        v.setFont(Fonts.SMALL.deriveFont(Font.BOLD, 14f));
        v.setForeground(Colors.TEXT);
        return v;
    }

    static JPanel descriptionRow(String title, String description, JComponent trailing) {
        JPanel row = new JPanel(new BorderLayout(16, 0)) {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        row.setOpaque(false);
        row.setBorder(new EmptyBorder(14, 18, 14, 18));

        JPanel text = new JPanel();
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        text.setOpaque(false);

        JLabel t = new JLabel(title);
        t.setFont(Fonts.SMALL.deriveFont(Font.BOLD, 14f));
        t.setForeground(Colors.TEXT);

        JLabel d = new JLabel("<html>" + description + "</html>");
        d.setFont(Fonts.SMALL);
        d.setForeground(Colors.SUBTEXT);

        text.add(t);
        text.add(Box.createVerticalStrut(2));
        text.add(d);

        row.add(text, BorderLayout.CENTER);
        if (trailing != null) {
            row.add(trailing, BorderLayout.EAST);
        }
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        return row;
    }

    static JLabel primaryPill(String text) {
        JLabel pill = new JLabel(text);
        pill.setFont(Fonts.CAPTION.deriveFont(Font.BOLD));
        pill.setForeground(Colors.PRIMARY);
        pill.setOpaque(true);
        pill.setBackground(Colors.PRIMARY_SOFT);
        pill.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Colors.PRIMARY, 1, true),
            new EmptyBorder(3, 8, 3, 8)
        ));
        return pill;
    }

    static JLabel neutralPill(String text) {
        JLabel pill = new JLabel(text);
        pill.setFont(Fonts.CAPTION.deriveFont(Font.BOLD));
        pill.setForeground(Colors.SUBTEXT);
        pill.setOpaque(true);
        pill.setBackground(Colors.NEUTRAL_BADGE_BG);
        pill.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Colors.BORDER, 1, true),
            new EmptyBorder(3, 8, 3, 8)
        ));
        return pill;
    }
}
