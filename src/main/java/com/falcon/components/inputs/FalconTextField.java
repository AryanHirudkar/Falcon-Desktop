package com.falcon.components.inputs;

import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Dimensions;
import com.falcon.ui.theme.Fonts;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

public class FalconTextField extends JTextField {

    private String placeholder;
    private Icon leftIcon;
    private boolean isFocused = false;

    public FalconTextField() {
        initialize();
    }

    public FalconTextField(String placeholder) {
        this.placeholder = placeholder;
        initialize();
    }

    public FalconTextField(String placeholder, Icon leftIcon) {
        this.placeholder = placeholder;
        this.leftIcon = leftIcon;
        initialize();
    }

    private void initialize() {
        setFont(Fonts.BODY);
        setForeground(Colors.TEXT);
        setBackground(Colors.INPUT_BG);
        setCaretColor(Colors.TEXT);
        setOpaque(false);

        int leftPad = leftIcon != null ? 42 : 14;
        setBorder(new EmptyBorder(6, leftPad, 6, 14));

        setPreferredSize(new Dimension(280, Dimensions.TEXTFIELD_HEIGHT));
        setMinimumSize(new Dimension(280, Dimensions.TEXTFIELD_HEIGHT));

        addFocusListener(new java.awt.event.FocusAdapter() {
            @Override
            public void focusGained(java.awt.event.FocusEvent e) {
                isFocused = true;
                repaint();
            }
            @Override
            public void focusLost(java.awt.event.FocusEvent e) {
                isFocused = false;
                repaint();
            }
        });
    }

    @Override
    protected void paintComponent(Graphics g) {
        setForeground(Colors.TEXT);
        setCaretColor(Colors.TEXT);

        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        g2.setColor(Colors.INPUT_BG);
        g2.fillRoundRect(
                0,
                0,
                getWidth() - 1,
                getHeight() - 1,
                Dimensions.BUTTON_RADIUS,
                Dimensions.BUTTON_RADIUS
        );

        // Draw left icon
        if (leftIcon != null) {
            int iconY = (getHeight() - leftIcon.getIconHeight()) / 2;
            leftIcon.paintIcon(this, g2, 14, iconY);
        }

        g2.dispose();

        super.paintComponent(g);

        // Draw placeholder text
        if (placeholder != null && getText().isEmpty() && !hasFocus()) {
            Graphics2D g2p = (Graphics2D) g.create();
            g2p.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2p.setFont(getFont());
            g2p.setColor(Colors.MUTED);
            int leftPad = leftIcon != null ? 42 : 14;
            FontMetrics fm = g2p.getFontMetrics();
            int textY = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            g2p.drawString(placeholder, leftPad, textY);
            g2p.dispose();
        }
    }

    @Override
    protected void paintBorder(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        if (isFocused) {
            g2.setColor(Colors.PRIMARY);
            g2.setStroke(new BasicStroke(1.5f));
        } else {
            g2.setColor(Colors.BORDER);
            g2.setStroke(new BasicStroke(1.0f));
        }

        g2.drawRoundRect(
                0,
                0,
                getWidth() - 1,
                getHeight() - 1,
                Dimensions.BUTTON_RADIUS,
                Dimensions.BUTTON_RADIUS
        );

        g2.dispose();
    }

    @Override
    public void repaint() {
        super.repaint();
    }

    public void setPlaceholder(String placeholder) {
        this.placeholder = placeholder;
        repaint();
    }

    public void setDocumentFilter(javax.swing.text.DocumentFilter filter) {
        ((javax.swing.text.AbstractDocument) getDocument()).setDocumentFilter(filter);
    }
}
