package com.falcon.ui.workspace;

import com.falcon.models.User;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Dimensions;
import com.falcon.ui.theme.Fonts;
import com.falcon.utils.FalconIcons;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/**
 * Account menu shown from the profile/avatar. Header with username + email,
 * then Account / Settings / Premium, then Log out.
 * Navigation goes through {@link MainFrame#selectNav(String)}; logout uses the
 * existing flow via {@link MainFrame#logout()}.
 */
public class ProfileMenu extends JPopupMenu {

    private static final int MENU_WIDTH = 256;

    private final MainFrame frame;

    public ProfileMenu(MainFrame frame, User user) {
        this.frame = frame;

        setBackground(Colors.CARD);
        setOpaque(false);
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Colors.BORDER),
            new EmptyBorder(6, 6, 6, 6)
        ));

        add(createHeader(user));
        add(createSeparator());
        add(createItem(FalconIcons.person(Colors.SUBTEXT, 16), "Account", Colors.TEXT, () -> frame.selectNav(MainFrame.PAGE_ACCOUNT)));
        add(createItem(FalconIcons.settings(Colors.SUBTEXT, 16), "Settings", Colors.TEXT, () -> frame.selectNav(MainFrame.PAGE_SETTINGS)));
        add(createItem(FalconIcons.star(Colors.SUBTEXT, 16), "Premium", Colors.TEXT, () -> frame.selectNav(MainFrame.PAGE_PREMIUM)));
        add(createSeparator());
        add(createItem(FalconIcons.logout(Colors.ERROR, 16), "Log out", Colors.ERROR, frame::logout));
    }

    @Override
    protected void paintComponent(Graphics g) {
        g.setColor(Colors.CARD);
        g.fillRect(0, 0, getWidth(), getHeight());
        super.paintComponent(g);
    }

    @Override
    public Dimension getPreferredSize() {
        Dimension d = super.getPreferredSize();
        return new Dimension(MENU_WIDTH, d.height);
    }

    private JComponent createHeader(User user) {
        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setOpaque(false);
        header.setBorder(new EmptyBorder(8, 10, 10, 10));
        header.setAlignmentX(Component.LEFT_ALIGNMENT);

        header.add(createAvatar(user, 36), BorderLayout.WEST);

        JPanel text = new JPanel();
        text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
        text.setOpaque(false);

        JLabel name = new JLabel(user.getUsername());
        name.setFont(Fonts.LABEL);
        name.setForeground(Colors.TEXT);

        JLabel email = new JLabel(user.getEmail());
        email.setFont(Fonts.CAPTION);
        email.setForeground(Colors.SUBTEXT);
        email.setToolTipText(user.getEmail());

        text.add(Box.createVerticalGlue());
        text.add(name);
        text.add(Box.createVerticalStrut(2));
        text.add(email);
        text.add(Box.createVerticalGlue());
        header.add(text, BorderLayout.CENTER);
        return header;
    }

    private JComponent createSeparator() {
        JPanel holder = new JPanel(new BorderLayout());
        holder.setOpaque(false);
        holder.setBorder(new EmptyBorder(4, 4, 4, 4));
        holder.setAlignmentX(Component.LEFT_ALIGNMENT);
        holder.setMaximumSize(new Dimension(Integer.MAX_VALUE, 9));
        JPanel line = new JPanel();
        line.setBackground(Colors.BORDER);
        line.setPreferredSize(new Dimension(0, 1));
        holder.add(line, BorderLayout.CENTER);
        return holder;
    }

    private JComponent createItem(Icon icon, String text, Color fg, Runnable action) {
        JPanel item = new JPanel(new BorderLayout(10, 0)) {
            private boolean hover;

            {
                addMouseListener(new MouseAdapter() {
                    @Override
                    public void mouseEntered(MouseEvent e) { hover = true; repaint(); }

                    @Override
                    public void mouseExited(MouseEvent e) { hover = false; repaint(); }

                    @Override
                    public void mouseReleased(MouseEvent e) {
                        if (!contains(e.getPoint())) return;
                        hover = false;
                        ProfileMenu.this.setVisible(false);
                        SwingUtilities.invokeLater(action);
                    }
                });
            }

            @Override
            protected void paintComponent(Graphics g) {
                if (hover) {
                    Graphics2D g2 = (Graphics2D) g.create();
                    g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                    g2.setColor(Colors.CARD_HOVER);
                    g2.fillRoundRect(0, 0, getWidth(), getHeight(), Dimensions.BUTTON_RADIUS, Dimensions.BUTTON_RADIUS);
                    g2.dispose();
                }
                super.paintComponent(g);
            }

            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        item.setOpaque(false);
        item.setAlignmentX(Component.LEFT_ALIGNMENT);
        item.setBorder(new EmptyBorder(8, 10, 8, 10));
        item.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));

        JLabel iconLabel = new JLabel(icon);
        JLabel label = new JLabel(text);
        label.setFont(Fonts.SMALL.deriveFont(13.5f));
        label.setForeground(fg);

        item.add(iconLabel, BorderLayout.WEST);
        item.add(label, BorderLayout.CENTER);
        return item;
    }

    /** Circular initial avatar used by the menu header and the sidebar profile chip. */
    static JLabel createAvatar(User user, int size) {
        String name = user.getUsername() == null ? "" : user.getUsername();
        String initial = name.isEmpty() ? "?" : name.substring(0, 1).toUpperCase();
        JLabel avatar = new JLabel(initial, SwingConstants.CENTER) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                g2.setColor(Colors.PRIMARY);
                g2.fillOval(0, 0, getWidth() - 1, getHeight() - 1);
                g2.dispose();
                super.paintComponent(g);
            }
        };
        avatar.setFont(Fonts.LABEL.deriveFont(size * 0.42f));
        avatar.setForeground(Color.WHITE);
        avatar.setBackground(Colors.PRIMARY);
        Dimension d = new Dimension(size, size);
        avatar.setPreferredSize(d);
        avatar.setMinimumSize(d);
        avatar.setMaximumSize(d);
        return avatar;
    }
}
