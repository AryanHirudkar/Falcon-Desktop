package com.falcon.components.buttons;

import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;
import com.falcon.ui.theme.Theme;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

public class NotificationBell extends JPanel {
    private int unreadCount = 0;
    private boolean hovered = false;
    private boolean pressed = false;

    public NotificationBell() {
        super(null);
        setOpaque(false);
        setCursor(new Cursor(Cursor.HAND_CURSOR));
        setToolTipText("Notifications");
        setPreferredSize(new Dimension(36, 36));

        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                hovered = true;
                repaint();
            }
            @Override
            public void mouseExited(MouseEvent e) {
                hovered = false;
                pressed = false;
                repaint();
            }
            @Override
            public void mousePressed(MouseEvent e) {
                pressed = true;
                repaint();
            }
            @Override
            public void mouseReleased(MouseEvent e) {
                pressed = false;
                repaint();
            }
        });
    }

    public void setUnreadCount(int count) {
        this.unreadCount = count;
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        int w = getWidth();
        int h = getHeight();

        // Hover/Pressed Background
        if (pressed) {
            g2.setColor(Colors.CARD_HOVER);
            g2.fillRoundRect(2, 2, w - 4, h - 4, 8, 8);
            g2.setColor(Colors.BORDER);
            g2.drawRoundRect(2, 2, w - 5, h - 5, 8, 8);
        } else if (hovered) {
            g2.setColor(Colors.CARD);
            g2.fillRoundRect(2, 2, w - 4, h - 4, 8, 8);
            g2.setColor(Colors.BORDER);
            g2.drawRoundRect(2, 2, w - 5, h - 5, 8, 8);
        }

        // Bell Icon (Centered)
        g2.setColor(hovered ? Colors.TEXT : Colors.SUBTEXT);

        int iconSize = 18;
        int ix = (w - iconSize) / 2;
        int iy = (h - iconSize) / 2;

        g2.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));

        // Dome
        g2.drawArc(ix + 3, iy + 2, 12, 14, 0, 180);
        // Sides
        g2.drawLine(ix + 3, iy + 9, ix + 3, iy + 14);
        g2.drawLine(ix + 15, iy + 9, ix + 15, iy + 14);
        // Base flared
        g2.drawLine(ix + 1, iy + 14, ix + 17, iy + 14);
        // Clapper
        g2.drawArc(ix + 7, iy + 14, 4, 4, 180, 180);

        // Unread Badge
        if (unreadCount > 0) {
            String text = unreadCount > 9 ? "9+" : String.valueOf(unreadCount);
            g2.setFont(Fonts.CAPTION.deriveFont(Font.BOLD, 9.5f));
            FontMetrics fm = g2.getFontMetrics();
            int tw = fm.stringWidth(text);

            int badgeW = Math.max(15, tw + 6);
            int badgeH = 15;
            int bx = w - badgeW - 2;
            int by = 2;

            // Outer ring matching background
            g2.setColor(Colors.BACKGROUND);
            g2.fillRoundRect(bx - 1, by - 1, badgeW + 2, badgeH + 2, badgeH + 2, badgeH + 2);

            // Red badge
            g2.setColor(Colors.ERROR);
            g2.fillRoundRect(bx, by, badgeW, badgeH, badgeH, badgeH);

            // Text
            g2.setColor(Color.WHITE);
            int ty = by + ((badgeH - fm.getHeight()) / 2) + fm.getAscent();
            g2.drawString(text, bx + (badgeW - tw) / 2, ty);
        }

        g2.dispose();
    }
}
