package com.falcon.components.buttons;

import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Dimensions;
import com.falcon.ui.theme.Fonts;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

public class FalconButton extends JButton {

    private boolean primary;
    private boolean ghost = false;
    private boolean destructive = false;
    private Color currentBackground = Colors.PRIMARY;
    private Color currentForeground = Color.WHITE;
    private Color currentBorder = Colors.PRIMARY;
    private Color customForeground = null;
    private boolean preserveForegroundWhenDisabled = false;
    private boolean initializing = true;
    private boolean paintingDisabled = false;

    public FalconButton(String text) {
        this(text, true);
    }

    public FalconButton(String text, boolean primary) {
        super(text);
        this.primary = primary;
        initialize();
        this.initializing = false;
    }

    private void initialize() {
        setUI(new javax.swing.plaf.basic.BasicButtonUI());
        setFont(Fonts.LABEL);
        setCursor(new Cursor(Cursor.HAND_CURSOR));
        setFocusPainted(false);
        setBorderPainted(false);
        setContentAreaFilled(false);
        setOpaque(false);
        setIconTextGap(8);
        setHorizontalTextPosition(SwingConstants.RIGHT);
        setVerticalTextPosition(SwingConstants.CENTER);
        setPreferredSize(new Dimension(320, Dimensions.BUTTON_HEIGHT));

        updateColorsForState(false, false);
        addHoverEffect();
    }

    @Override
    public void setForeground(Color fg) {
        if (!initializing && !primary && fg != null && !fg.equals(Colors.TEXT) && !fg.equals(Colors.SUBTEXT) && !fg.equals(Color.WHITE)) {
            this.customForeground = fg;
        }
        super.setForeground(fg);
    }

    public boolean isPrimary() {
        return primary;
    }

    public Color getCurrentBackground() {
        return currentBackground;
    }

    public void setPrimary(boolean p) {
        this.primary = p;
        updateColorsForState(false, false);
        repaint();
    }

    public boolean isGhost() {
        return ghost;
    }

    public void setGhost(boolean ghost) {
        this.ghost = ghost;
        updateColorsForState(false, false);
        repaint();
    }

    public boolean isDestructive() {
        return destructive;
    }

    public void setDestructive(boolean destructive) {
        this.destructive = destructive;
        updateColorsForState(false, false);
        repaint();
    }

    public void setPreserveForegroundWhenDisabled(boolean preserve) {
        preserveForegroundWhenDisabled = preserve;
        repaint();
    }

    private void updateColorsForState(boolean hovered, boolean pressed) {
        if (!isEnabled()) {
            if (primary) {
                currentBackground = new Color(Colors.PRIMARY.getRed(), Colors.PRIMARY.getGreen(), Colors.PRIMARY.getBlue(), 110);
                currentForeground = new Color(255, 255, 255, 190);
                currentBorder = currentBackground;
            } else if (ghost) {
                currentBackground = null;
                currentForeground = preserveForegroundWhenDisabled ? Colors.TEXT : Colors.MUTED;
                currentBorder = null;
            } else {
                currentBackground = Colors.CARD;
                currentForeground = preserveForegroundWhenDisabled ? Colors.TEXT : Colors.MUTED;
                currentBorder = Colors.BORDER_SUBTLE;
            }
        } else if (pressed) {
            if (primary) {
                currentBackground = Colors.PRIMARY_HOVER.darker();
                currentForeground = Color.WHITE;
                currentBorder = currentBackground;
            } else if (destructive) {
                currentBackground = Colors.ERROR_BG;
                currentForeground = Colors.ERROR;
                currentBorder = Colors.ERROR;
            } else if (ghost) {
                currentBackground = Colors.ELEVATED;
                currentForeground = customForeground != null ? customForeground : Colors.TEXT;
                currentBorder = Colors.BORDER;
            } else {
                currentBackground = Colors.CARD_HOVER;
                currentForeground = customForeground != null ? customForeground : Colors.TEXT;
                currentBorder = customForeground != null ? customForeground : Colors.SUBTEXT;
            }
        } else if (hovered) {
            if (primary) {
                currentBackground = Colors.PRIMARY_HOVER;
                currentForeground = Color.WHITE;
                currentBorder = currentBackground;
            } else if (destructive) {
                currentBackground = Colors.ERROR_BG;
                currentForeground = Colors.ERROR;
                currentBorder = Colors.ERROR_BORDER;
            } else if (ghost) {
                currentBackground = Colors.CARD_HOVER;
                currentForeground = customForeground != null ? customForeground : Colors.TEXT;
                currentBorder = Colors.BORDER_SUBTLE;
            } else {
                currentBackground = Colors.CARD_HOVER;
                currentForeground = customForeground != null ? customForeground : Colors.TEXT;
                currentBorder = customForeground != null
                        ? new Color(customForeground.getRed(), customForeground.getGreen(), customForeground.getBlue(), 140)
                        : Colors.SUBTEXT;
            }
        } else {
            if (primary) {
                currentBackground = Colors.PRIMARY;
                currentForeground = Color.WHITE;
                currentBorder = Colors.PRIMARY;
            } else if (destructive) {
                currentBackground = ghost ? null : Colors.CARD;
                currentForeground = Colors.ERROR;
                currentBorder = ghost ? null : Colors.ERROR_BORDER;
            } else if (ghost) {
                currentBackground = null;
                currentForeground = customForeground != null ? customForeground : Colors.SUBTEXT;
                currentBorder = null;
            } else {
                currentBackground = Colors.CARD;
                currentForeground = customForeground != null ? customForeground : Colors.TEXT;
                currentBorder = customForeground != null
                        ? new Color(customForeground.getRed(), customForeground.getGreen(), customForeground.getBlue(), 95)
                        : Colors.BORDER;
            }
        }
        super.setForeground(currentForeground);
    }

    private void addHoverEffect() {
        addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                updateColorsForState(true, false);
                repaint();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                updateColorsForState(false, false);
                repaint();
            }

            @Override
            public void mousePressed(MouseEvent e) {
                updateColorsForState(true, true);
                repaint();
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                updateColorsForState(contains(e.getPoint()), false);
                repaint();
            }
        });
    }

    @Override
    public void setEnabled(boolean b) {
        super.setEnabled(b);
        if (!paintingDisabled) {
            updateColorsForState(false, false);
            repaint();
        }
    }

    @Override
    protected void paintComponent(Graphics g) {
        ButtonModel m = getModel();
        updateColorsForState(m.isRollover(), m.isPressed());
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        int w = getWidth();
        int h = getHeight();
        int arc = Dimensions.BUTTON_RADIUS;

        if (currentBackground != null && currentBackground.getAlpha() > 0) {
            g2.setColor(currentBackground);
            g2.fillRoundRect(0, 0, w - 1, h - 1, arc, arc);
        }

        if (!primary && currentBorder != null && currentBorder.getAlpha() > 0) {
            g2.setColor(currentBorder);
            g2.setStroke(new BasicStroke(1f));
            g2.drawRoundRect(0, 0, w - 1, h - 1, arc, arc);
        }

        g2.dispose();

        super.setForeground(currentForeground);

        if (!isEnabled()) {
            paintingDisabled = true;
            ButtonModel model = getModel();
            try {
                model.setEnabled(true);
                super.setForeground(currentForeground);
                super.paintComponent(g);
            } finally {
                model.setEnabled(false);
                paintingDisabled = false;
            }
        } else {
            super.paintComponent(g);
        }
    }
}
