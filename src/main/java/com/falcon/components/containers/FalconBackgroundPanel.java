package com.falcon.components.containers;

import com.falcon.ui.theme.Colors;

import javax.swing.JPanel;
import java.awt.Color;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RadialGradientPaint;
import java.awt.RenderingHints;

public class FalconBackgroundPanel extends JPanel {

    public FalconBackgroundPanel() {

        setBackground(Colors.BACKGROUND);

    }

    @Override
    protected void paintComponent(Graphics g) {

        super.paintComponent(g);

        Graphics2D g2 = (Graphics2D) g.create();

        g2.setRenderingHint(
                RenderingHints.KEY_ANTIALIASING,
                RenderingHints.VALUE_ANTIALIAS_ON
        );

        g2.setColor(Colors.BACKGROUND);
        g2.fillRect(0, 0, getWidth(), getHeight());

        float centerX = getWidth() * 0.85f;
        float centerY = getHeight() * 0.12f;
        float radius = getWidth() * 0.45f;

        Color edge = new Color(37, 99, 235, 0);
        Color center = new Color(37, 99, 235, 30);

        RadialGradientPaint gradient1 = new RadialGradientPaint(
                centerX,
                centerY,
                radius,
                new float[]{0f, 1f},
                new Color[]{center, edge}
        );

        g2.setPaint(gradient1);
        g2.fillRect(0, 0, getWidth(), getHeight());

        g2.dispose();

    }

}
