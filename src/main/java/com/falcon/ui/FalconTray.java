package com.falcon.ui;

import javax.swing.SwingUtilities;
import java.awt.AWTException;
import java.awt.MenuItem;
import java.awt.PopupMenu;
import java.awt.SystemTray;
import java.awt.TrayIcon;

public final class FalconTray implements AutoCloseable {
    private final TrayIcon icon;

    private FalconTray(TrayIcon icon) {
        this.icon = icon;
    }

    public static FalconTray register(Runnable openWindow, Runnable exit) {
        if (!SystemTray.isSupported()) return null;
        if (FalconWindowIcons.IMAGES.isEmpty()) return null;
        SystemTray tray = SystemTray.getSystemTray();
        int iconSize = tray.getTrayIconSize().height;
        var image = FalconWindowIcons.IMAGES.stream()
                .filter(candidate -> candidate.getHeight(null) >= iconSize)
                .findFirst()
                .orElse(FalconWindowIcons.IMAGES.getLast());

        PopupMenu menu = new PopupMenu();
        MenuItem open = new MenuItem("Open Falcon");
        open.addActionListener(event -> SwingUtilities.invokeLater(openWindow));
        menu.add(open);
        MenuItem quit = new MenuItem("Exit Falcon");
        quit.addActionListener(event -> SwingUtilities.invokeLater(exit));
        menu.add(quit);

        TrayIcon icon = new TrayIcon(image, "Falcon", menu);
        icon.setImageAutoSize(true);
        icon.addActionListener(event -> SwingUtilities.invokeLater(openWindow));
        try {
            tray.add(icon);
            return new FalconTray(icon);
        } catch (AWTException | SecurityException error) {
            System.err.println("Falcon system tray unavailable: " + error.getMessage());
            return null;
        }
    }

    @Override
    public void close() {
        SystemTray.getSystemTray().remove(icon);
    }
}
