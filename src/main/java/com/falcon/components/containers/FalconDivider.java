package com.falcon.components.containers;

import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;

import javax.swing.JLabel;
import javax.swing.JPanel;
import java.awt.Component;
import java.awt.Insets;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;

public class FalconDivider extends JPanel {

    private static final int LINE_WIDTH = 90;

    public FalconDivider(String text) {

        setOpaque(false);
        setLayout(new GridBagLayout());
        setAlignmentX(Component.CENTER_ALIGNMENT);
        setMaximumSize(new Dimension(300, 26));
        setPreferredSize(new Dimension(300, 26));

        GridBagConstraints gbc = new GridBagConstraints();

        gbc.gridy = 0;
        gbc.weighty = 0;
        gbc.anchor = GridBagConstraints.CENTER;

        gbc.gridx = 0;
        gbc.weightx = 1;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        add(createLine(), gbc);

        gbc.gridx = 1;
        gbc.weightx = 0;
        gbc.fill = GridBagConstraints.NONE;
        gbc.insets = new Insets(0, 12, 0, 12);
        add(createLabel(text), gbc);

        gbc.gridx = 2;
        gbc.weightx = 1;
        gbc.fill = GridBagConstraints.HORIZONTAL;
        gbc.insets = new Insets(0, 0, 0, 0);
        add(createLine(), gbc);

    }

    private JLabel createLabel(String text) {

        JLabel label = new JLabel(text) {
            @Override
            protected void paintComponent(java.awt.Graphics g) {
                setForeground(Colors.SUBTEXT);
                super.paintComponent(g);
            }
        };

        label.setFont(Fonts.SMALL);
        label.setForeground(Colors.SUBTEXT);

        return label;

    }

    private JPanel createLine() {

        JPanel line = new JPanel() {
            @Override
            protected void paintComponent(java.awt.Graphics g) {
                setBackground(Colors.BORDER);
                super.paintComponent(g);
            }
        };

        line.setBackground(Colors.BORDER);
        line.setPreferredSize(new Dimension(LINE_WIDTH, 1));
        line.setMinimumSize(new Dimension(24, 1));
        line.setMaximumSize(new Dimension(Integer.MAX_VALUE, 1));

        return line;

    }

}
