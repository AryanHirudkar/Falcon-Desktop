package com.falcon.components.inputs;

import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Dimensions;
import com.falcon.ui.theme.Fonts;
import com.falcon.utils.FalconIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;

public class FalconPasswordField extends JPanel {

    private final JPasswordField passwordField;
    private final JButton toggleButton;
    private boolean passwordVisible = false;
    private String placeholder;
    private boolean isFocused = false;

    public FalconPasswordField(String placeholder) {
        this.placeholder = placeholder;

        setOpaque(false);
        setLayout(new BorderLayout());
        setPreferredSize(new Dimension(280, Dimensions.TEXTFIELD_HEIGHT));
        setMinimumSize(new Dimension(280, Dimensions.TEXTFIELD_HEIGHT));
        setMaximumSize(new Dimension(Integer.MAX_VALUE, Dimensions.TEXTFIELD_HEIGHT));

        passwordField = new JPasswordField();
        passwordField.setFont(Fonts.BODY);
        passwordField.setForeground(Colors.TEXT);
        passwordField.setCaretColor(Colors.TEXT);
        passwordField.setOpaque(false);
        passwordField.setBorder(new EmptyBorder(6, 42, 6, 0));
        passwordField.setEchoChar('\u2022');

        passwordField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            public void insertUpdate(javax.swing.event.DocumentEvent e) { repaint(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { repaint(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { repaint(); }
        });

        passwordField.addFocusListener(new java.awt.event.FocusAdapter() {
            public void focusGained(java.awt.event.FocusEvent e) {
                isFocused = true;
                repaint();
            }
            public void focusLost(java.awt.event.FocusEvent e) {
                isFocused = false;
                repaint();
            }
        });

        toggleButton = new JButton();
        toggleButton.setOpaque(false);
        toggleButton.setContentAreaFilled(false);
        toggleButton.setBorderPainted(false);
        toggleButton.setFocusPainted(false);
        toggleButton.setCursor(new Cursor(Cursor.HAND_CURSOR));
        toggleButton.setPreferredSize(new Dimension(44, Dimensions.TEXTFIELD_HEIGHT));
        toggleButton.setIcon(FalconIcons.eye(Colors.SUBTEXT, 17));

        toggleButton.addActionListener(e -> {
            passwordVisible = !passwordVisible;
            if (passwordVisible) {
                passwordField.setEchoChar((char) 0);
                toggleButton.setIcon(FalconIcons.eyeOff(Colors.SUBTEXT, 17));
            } else {
                passwordField.setEchoChar('\u2022');
                toggleButton.setIcon(FalconIcons.eye(Colors.SUBTEXT, 17));
            }
        });

        add(passwordField, BorderLayout.CENTER);
        add(toggleButton, BorderLayout.EAST);
    }

    public char[] getPassword() {
        return passwordField.getPassword();
    }

    public String getPasswordText() {
        return new String(passwordField.getPassword());
    }

    @Override
    protected void paintComponent(Graphics g) {
        passwordField.setForeground(Colors.TEXT);
        passwordField.setCaretColor(Colors.TEXT);
        toggleButton.setIcon(passwordVisible
                ? FalconIcons.eyeOff(Colors.SUBTEXT, 17)
                : FalconIcons.eye(Colors.SUBTEXT, 17));

        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        g2.setColor(Colors.INPUT_BG);
        g2.fillRoundRect(
                0, 0, getWidth() - 1, getHeight() - 1,
                Dimensions.BUTTON_RADIUS, Dimensions.BUTTON_RADIUS
        );

        // Draw lock icon on the left
        Icon lockIcon = FalconIcons.lock(Colors.SUBTEXT, 17);
        lockIcon.paintIcon(this, g2, 14, (getHeight() - 17) / 2);

        g2.dispose();

        super.paintComponent(g);

        // Draw placeholder text
        if (placeholder != null && passwordField.getPassword().length == 0 && !passwordField.hasFocus()) {
            Graphics2D g2p = (Graphics2D) g.create();
            g2p.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g2p.setFont(Fonts.BODY);
            g2p.setColor(Colors.MUTED);
            FontMetrics fm = g2p.getFontMetrics();
            int textY = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            g2p.drawString(placeholder, 42, textY);
            g2p.dispose();
        }
    }

    public void setDocumentFilter(javax.swing.text.DocumentFilter filter) {
        ((javax.swing.text.AbstractDocument) passwordField.getDocument()).setDocumentFilter(filter);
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
                0, 0, getWidth() - 1, getHeight() - 1,
                Dimensions.BUTTON_RADIUS, Dimensions.BUTTON_RADIUS
        );

        g2.dispose();
    }
}
