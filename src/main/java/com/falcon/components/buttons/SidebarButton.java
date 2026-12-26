package com.falcon.components.buttons;

import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Dimensions;
import com.falcon.ui.theme.Fonts;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

public class SidebarButton extends JButton {

    private boolean selected = false;

    public SidebarButton(String text, Icon icon) {
        super(text, icon);
        setUI(new javax.swing.plaf.basic.BasicButtonUI());

        setFont(Fonts.BODY.deriveFont(13.5f));
        setForeground(Colors.SIDEBAR_TEXT);
        setCursor(new Cursor(Cursor.HAND_CURSOR));
        setFocusPainted(false);
        setBorderPainted(false);
        setContentAreaFilled(false);
        setOpaque(false);
        setIconTextGap(12);
        setHorizontalAlignment(SwingConstants.LEFT);
        setBorder(new EmptyBorder(10, 20, 10, 16));

        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                if (!selected) {
                    setForeground(Colors.SIDEBAR_ACTIVE_TEXT);
                }
                repaint();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                if (!selected) {
                    setForeground(Colors.SIDEBAR_TEXT);
                }
                repaint();
            }
        });
    }

    public boolean isSelected() {
        return selected;
    }

    public void setSelectedState(boolean selected) {
        this.selected = selected;
        if (selected) {
            setForeground(Colors.SIDEBAR_ACTIVE_TEXT);
            setFont(Fonts.BODY.deriveFont(Font.BOLD, 13.5f));
            setBackground(Colors.PRIMARY);
        } else {
            setForeground(Colors.SIDEBAR_TEXT);
            setFont(Fonts.BODY.deriveFont(13.5f));
            setBackground(Colors.SIDEBAR);
        }
        repaint();
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        int arc = Dimensions.BUTTON_RADIUS;
        if (selected) {
            g2.setColor(Colors.SIDEBAR_SELECTED_TINT);
            g2.fillRoundRect(10, 2, getWidth() - 20, getHeight() - 4, arc, arc);

            // Subtle border around selected pill
            g2.setColor(new Color(Colors.PRIMARY.getRed(), Colors.PRIMARY.getGreen(), Colors.PRIMARY.getBlue(), 65));
            g2.drawRoundRect(10, 2, getWidth() - 21, getHeight() - 5, arc, arc);

            // Crisp left accent bar
            g2.setColor(Colors.PRIMARY);
            g2.fillRoundRect(2, getHeight() / 2 - 9, 3, 18, 3, 3);
        } else if (getModel().isRollover()) {
            g2.setColor(Colors.SIDEBAR_HOVER);
            g2.fillRoundRect(10, 2, getWidth() - 20, getHeight() - 4, arc, arc);
        }

        g2.dispose();
        super.paintComponent(g);
    }
}
