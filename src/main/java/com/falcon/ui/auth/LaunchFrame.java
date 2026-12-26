package com.falcon.ui.auth;

import com.falcon.components.buttons.FalconButton;
import com.falcon.components.containers.FalconBackgroundPanel;
import com.falcon.components.containers.FalconDivider;
import com.falcon.components.labels.FalconLabel;
import com.falcon.ui.BaseFrame;
import com.falcon.ui.FalconTray;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Dimensions;
import com.falcon.ui.theme.Fonts;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JLabel;
import javax.swing.JPanel;
import com.formdev.flatlaf.extras.FlatSVGIcon;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;

public class LaunchFrame extends BaseFrame {

    private static final int LOGO_SIZE = 88;
    private static final int BUTTON_WIDTH = 300;
    private static final int BUTTON_HEIGHT = 40;
    private FalconTray startupTray;

    public LaunchFrame() {
        super("Falcon");
        setSize(460, 620);
        setLocationRelativeTo(null);
        initialize();
    }

    public void showAtStartup(boolean background) {
        if (background) {
            startupTray = FalconTray.register(this::showFromLauncher, () -> {
                if (startupTray != null) startupTray.close();
                System.exit(0);
            });
        }
        if (startupTray == null) setVisible(true);
    }

    public boolean showFromLauncher() {
        if (startupTray == null) return false;
        startupTray.close();
        startupTray = null;
        setVisible(true);
        toFront();
        return true;
    }

    private void initialize() {
        FalconBackgroundPanel background = new FalconBackgroundPanel();
        background.setLayout(new GridBagLayout());

        JPanel content = new JPanel();
        content.setOpaque(false);
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));

        content.add(createLogo());
        content.add(Box.createVerticalStrut(16));
        content.add(new FalconLabel("Falcon", Fonts.TITLE.deriveFont(28f), Colors.TEXT));
        content.add(Box.createVerticalStrut(8));
        content.add(new FalconLabel("Infinite creativity.", Fonts.BODY, Colors.SUBTEXT));
        content.add(Box.createVerticalStrut(3));
        content.add(new FalconLabel("Silent security.", Fonts.BODY_BOLD, Colors.PRIMARY));
        content.add(Box.createVerticalStrut(28));
        content.add(new FalconDivider("Welcome to Falcon"));
        content.add(Box.createVerticalStrut(20));
        content.add(createSignInButton());
        content.add(Box.createVerticalStrut(12));
        content.add(new FalconDivider("OR"));
        content.add(Box.createVerticalStrut(12));
        content.add(createCreateAccountButton());

        GridBagConstraints gbc = new GridBagConstraints();
        gbc.gridx = 0;
        gbc.gridy = 0;
        background.add(content, gbc);

        setContentPane(background);
    }

    private JLabel createLogo() {
        FlatSVGIcon icon = new FlatSVGIcon(
                getClass().getResource("/images/falcon_logo.svg")
        ).derive(LOGO_SIZE, LOGO_SIZE);

        JLabel logo = new JLabel(icon);
        logo.setAlignmentX(Component.CENTER_ALIGNMENT);
        return logo;
    }

    private FalconButton createSignInButton() {
        FalconButton button = new FalconButton("Sign In");
        button.setFont(Fonts.BUTTON);
        button.setAlignmentX(Component.CENTER_ALIGNMENT);
        button.setPreferredSize(new Dimension(BUTTON_WIDTH, BUTTON_HEIGHT));
        button.setMaximumSize(new Dimension(BUTTON_WIDTH, BUTTON_HEIGHT));
        button.addActionListener(e -> {
            new LoginFrame().setVisible(true);
            dispose();
        });
        return button;
    }

    private FalconButton createCreateAccountButton() {
        FalconButton button = new FalconButton("Create Account", false);
        button.setFont(Fonts.BUTTON);
        button.setAlignmentX(Component.CENTER_ALIGNMENT);
        button.setPreferredSize(new Dimension(BUTTON_WIDTH, BUTTON_HEIGHT));
        button.setMaximumSize(new Dimension(BUTTON_WIDTH, BUTTON_HEIGHT));
        button.addActionListener(e -> {
            new RegisterFrame().setVisible(true);
            dispose();
        });
        return button;
    }
}
