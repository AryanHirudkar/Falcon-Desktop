package com.falcon.app;

import com.falcon.database.DatabaseManager;
import com.falcon.services.SessionManager;
import com.falcon.services.net.SupabaseEndpointConfig;
import com.falcon.ui.auth.LaunchFrame;
import com.falcon.ui.theme.Theme;
import com.falcon.ui.workspace.MainFrame;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.Frame;
import java.awt.Window;
import java.io.IOException;
import java.util.Arrays;

public class Main {

    public static void main(String[] args) {
        boolean background = Arrays.asList(args).contains("--background");
        var root = AppPaths.getApplicationRoot();
        InstanceLock instance;

        try {
            instance = InstanceLock.tryAcquire(root);
            if (instance == null) {
                if (!background) InstanceLock.requestOpen(root);
                return;
            }
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try {
                    instance.close();
                } catch (IOException error) {
                    System.err.println("Falcon could not release its instance lock: " + error.getMessage());
                }
            }, "Falcon-InstanceLock"));
            AppPaths.initialize();
            if (Boolean.getBoolean("falcon.installed")) {
                LegacyCloudConfig.repair(root.resolve("config"),
                        AppPaths.getInstallationDirectory().resolve("app/config/supabase.properties.example"));
            }
            // Report rejected explicit overrides before session refresh or construction of a window.
            SupabaseEndpointConfig.resolve();
            Theme.initialize();
            DatabaseManager.initialize();
        } catch (Exception e) {
            showStartupError(e);
            return;
        }

        var restoredUser = SessionManager.restoreCloudSession();
        SwingUtilities.invokeLater(() -> {
            try {
                if (restoredUser != null) new MainFrame(restoredUser).showAtStartup(background);
                else new LaunchFrame().showAtStartup(background);

                new Timer(250, event -> {
                    try {
                        if (instance.consumeOpenRequest()) reopenWindow();
                    } catch (IOException e) {
                        System.err.println("Falcon could not read its window activation request: " + e.getMessage());
                    }
                }).start();
            } catch (RuntimeException e) {
                showStartupError(e);
            }
        });
    }

    private static void reopenWindow() {
        Window[] windows = Window.getWindows();
        for (int i = windows.length - 1; i >= 0; i--) {
            Window window = windows[i];
            if (window.isVisible() && window.isDisplayable()) {
                if (window instanceof Frame frame) frame.setExtendedState(frame.getExtendedState() & ~Frame.ICONIFIED);
                window.toFront();
                return;
            }
            if (window instanceof MainFrame frame && frame.showFromLauncher()) return;
            if (window instanceof LaunchFrame frame && frame.showFromLauncher()) return;
        }
    }

    private static void showStartupError(Exception error) {
        error.printStackTrace();
        JOptionPane.showMessageDialog(null, "Falcon could not start. Check its local configuration and try again.",
                "Falcon Startup Error", JOptionPane.ERROR_MESSAGE);
    }
}
