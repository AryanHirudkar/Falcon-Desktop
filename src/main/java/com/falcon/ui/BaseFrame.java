package com.falcon.ui;

import com.falcon.ui.theme.Dimensions;

import javax.swing.JFrame;

public class BaseFrame extends JFrame {

    public BaseFrame(String title) {

        super(title);
        setIconImages(FalconWindowIcons.IMAGES);

        setSize(
                Dimensions.WINDOW_WIDTH,
                Dimensions.WINDOW_HEIGHT
        );

        setLocationRelativeTo(null);

        setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);

        setResizable(false);

    }

}
