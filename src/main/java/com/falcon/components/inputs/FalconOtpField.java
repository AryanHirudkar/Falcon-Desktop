package com.falcon.components.inputs;

import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Dimensions;
import com.falcon.ui.theme.Fonts;
import com.falcon.services.SupabaseAuthService;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import javax.swing.text.AbstractDocument;
import java.awt.*;
import java.awt.event.FocusAdapter;
import java.awt.event.FocusEvent;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;

/**
 * A 6-digit OTP input component with individual rounded boxes.
 * Supports auto-advance, backspace navigation, and paste.
 */
public class FalconOtpField extends JPanel {

    private static final int DIGIT_COUNT = SupabaseAuthService.REGISTRATION_OTP_LENGTH;
    private static final int BOX_SIZE = 50;
    private static final int BOX_GAP = 10;

    private final JTextField[] digitFields = new JTextField[DIGIT_COUNT];

    public FalconOtpField() {
        setOpaque(false);
        setLayout(new FlowLayout(FlowLayout.CENTER, BOX_GAP, 0));
        setMaximumSize(new Dimension(DIGIT_COUNT * (BOX_SIZE + BOX_GAP), BOX_SIZE + 10));
        setPreferredSize(new Dimension(DIGIT_COUNT * (BOX_SIZE + BOX_GAP), BOX_SIZE + 10));

        for (int i = 0; i < DIGIT_COUNT; i++) {
            digitFields[i] = createDigitBox(i);
            add(digitFields[i]);
        }
    }

    private JTextField createDigitBox(int index) {
        JTextField field = new JTextField(1) {
            private boolean focused = false;

            {
                addFocusListener(new FocusAdapter() {
                    @Override
                    public void focusGained(FocusEvent e) {
                        focused = true;
                        repaint();
                    }

                    @Override
                    public void focusLost(FocusEvent e) {
                        focused = false;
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
                g2.fillRoundRect(0, 0, getWidth() - 1, getHeight() - 1, Dimensions.CARD_RADIUS, Dimensions.CARD_RADIUS);
                g2.dispose();
                super.paintComponent(g);

                // Draw placeholder dash when empty and not focused
                if (getText().isEmpty() && !focused) {
                    Graphics2D g2p = (Graphics2D) g.create();
                    g2p.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
                    g2p.setFont(Fonts.HEADING);
                    g2p.setColor(Colors.MUTED);
                    FontMetrics fm = g2p.getFontMetrics();
                    int textX = (getWidth() - fm.stringWidth("-")) / 2;
                    int textY = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
                    g2p.drawString("-", textX, textY);
                    g2p.dispose();
                }
            }

            @Override
            protected void paintBorder(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                if (focused) {
                    g2.setColor(Colors.PRIMARY);
                    g2.setStroke(new BasicStroke(1.8f));
                } else {
                    g2.setColor(Colors.BORDER);
                    g2.setStroke(new BasicStroke(1f));
                }
                g2.drawRoundRect(0, 0, getWidth() - 1, getHeight() - 1, Dimensions.CARD_RADIUS, Dimensions.CARD_RADIUS);
                g2.dispose();
            }
        };

        field.setFont(Fonts.HEADING);
        field.setForeground(Colors.TEXT);
        field.setCaretColor(Colors.TEXT);
        field.setHorizontalAlignment(JTextField.CENTER);
        field.setOpaque(false);
        field.setBorder(new EmptyBorder(4, 4, 4, 4));
        field.setPreferredSize(new Dimension(BOX_SIZE, BOX_SIZE));
        field.setMinimumSize(new Dimension(BOX_SIZE, BOX_SIZE));
        field.setMaximumSize(new Dimension(BOX_SIZE, BOX_SIZE));

        // Allow only single digits
        ((AbstractDocument) field.getDocument()).setDocumentFilter(new DocumentFilter() {
            @Override
            public void insertString(FilterBypass fb, int offset, String string, AttributeSet attr) throws BadLocationException {
                handleInput(fb, offset, 0, string, attr, index);
            }

            @Override
            public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs) throws BadLocationException {
                handleInput(fb, offset, length, text, attrs, index);
            }

            private void handleInput(FilterBypass fb, int offset, int length, String text, AttributeSet attrs, int idx) throws BadLocationException {
                if (text == null || text.isEmpty()) {
                    fb.replace(offset, length, "", attrs);
                    return;
                }
                if (!text.matches("[0-9]+") || text.length() > DIGIT_COUNT - idx) {
                    Toolkit.getDefaultToolkit().beep();
                    return;
                }

                if (text.length() > 1) {
                    SwingUtilities.invokeLater(() -> pasteOtp(text, idx));
                } else {
                    fb.replace(0, fb.getDocument().getLength(), text, attrs);
                    if (idx < DIGIT_COUNT - 1) {
                        SwingUtilities.invokeLater(() -> digitFields[idx + 1].requestFocusInWindow());
                    }
                }
            }
        });

        // Handle backspace navigation
        field.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (e.getKeyCode() == KeyEvent.VK_BACK_SPACE) {
                    if (field.getText().isEmpty() && index > 0) {
                        digitFields[index - 1].setText("");
                        digitFields[index - 1].requestFocusInWindow();
                        e.consume();
                    }
                } else if (e.getKeyCode() == KeyEvent.VK_LEFT && index > 0) {
                    digitFields[index - 1].requestFocusInWindow();
                } else if (e.getKeyCode() == KeyEvent.VK_RIGHT && index < DIGIT_COUNT - 1) {
                    digitFields[index + 1].requestFocusInWindow();
                }
            }
        });

        return field;
    }

    private void pasteOtp(String digits, int startIndex) {
        for (int i = 0; i < digits.length(); i++) {
            digitFields[startIndex + i].setText(String.valueOf(digits.charAt(i)));
        }
        int focusIdx = Math.min(startIndex + digits.length(), DIGIT_COUNT - 1);
        digitFields[focusIdx].requestFocusInWindow();
    }

    public String getOtp() {
        StringBuilder sb = new StringBuilder();
        for (JTextField field : digitFields) {
            sb.append(field.getText());
        }
        return sb.toString();
    }

    public void clear() {
        for (JTextField field : digitFields) {
            field.setText("");
        }
        digitFields[0].requestFocusInWindow();
    }

    @Override
    public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        for (JTextField field : digitFields) {
            field.setEnabled(enabled);
        }
    }

    public void focusFirst() {
        digitFields[0].requestFocusInWindow();
    }

    public JTextField getLastField() {
        return digitFields[DIGIT_COUNT - 1];
    }
}
