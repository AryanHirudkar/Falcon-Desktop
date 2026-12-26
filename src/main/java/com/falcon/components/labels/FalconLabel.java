package com.falcon.components.labels;

import javax.swing.JLabel;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;

public class FalconLabel extends JLabel {

    public FalconLabel(String text, Font font, Color color) {

        super(text);

        setFont(font);
        setForeground(color);
        setAlignmentX(Component.CENTER_ALIGNMENT);

    }

}
