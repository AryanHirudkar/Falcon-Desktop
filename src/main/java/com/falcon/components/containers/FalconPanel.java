package com.falcon.components.containers;

import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Dimensions;

import javax.swing.*;
import java.awt.*;

public class FalconPanel extends JPanel {

    private int radius = Dimensions.CARD_RADIUS;

    public FalconPanel() {
        setOpaque(false);
    }

    public FalconPanel(int radius) {
        this.radius = radius;
        setOpaque(false);
    }

    @Override
    protected void paintComponent(Graphics g) {
        Graphics2D g2 = (Graphics2D) g.create();
        g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON
        );

        g2.setColor(Colors.CARD);
        g2.fillRoundRect(
                0,
                0,
                getWidth() - 1,
                getHeight() - 1,
                radius,
                radius
        );

        g2.setColor(Colors.BORDER);
        g2.drawRoundRect(
                0,
                0,
                getWidth() - 1,
                getHeight() - 1,
                radius,
                radius
        );

        g2.dispose();
        super.paintComponent(g);
    }
}
