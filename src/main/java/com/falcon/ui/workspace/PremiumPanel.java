package com.falcon.ui.workspace;

import com.falcon.ui.UserErrors;

import com.falcon.components.buttons.FalconButton;
import com.falcon.components.inputs.FalconTextField;
import com.falcon.models.PlanLimits;
import com.falcon.models.User;
import com.falcon.services.PaymentService;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;
import com.falcon.utils.FalconIcons;

import javax.imageio.ImageIO;
import javax.swing.*;
import javax.swing.border.EmptyBorder;
import javax.swing.text.AbstractDocument;
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.InputStream;

/**
 * Falcon Premium page (reached via Profile picture -> Premium).
 * Shows the current plan, exact Free vs Premium limits, Premium benefits,
 * and real PhonePe / UPI QR payment submission for Lifetime Premium.
 */
public class PremiumPanel extends JPanel {

    private final PaymentService paymentService;
    private final JPanel body;
    private User user;
    private volatile PaymentService.PaymentSyncResult latestPaymentStatus;
    private boolean syncing;

    public PremiumPanel(User user, PaymentService paymentService) {
        this.user = user;
        this.paymentService = paymentService;
        setLayout(new BorderLayout());
        setBackground(Colors.BACKGROUND);

        body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        body.setOpaque(false);
        body.setAlignmentX(Component.LEFT_ALIGNMENT);

        JPanel column = AccountPageKit.createColumn();
        column.add(body);
        add(AccountPageKit.createPage("Premium", "Your Falcon plan and its limits.", column), BorderLayout.CENTER);

        rebuild();
        syncAndRebuild();
    }

    public PremiumPanel(User user) {
        this(user, null);
    }

    public void syncAndRebuild() {
        if (paymentService != null && user != null) {
            if (syncing) return;
            syncing = true;
            new Thread(() -> {
                PaymentService.PaymentSyncResult res = paymentService.syncPaymentStatus(user.getId());
                SwingUtilities.invokeLater(() -> {
                    latestPaymentStatus = res;
                    syncing = false;
                    if (res.success()) user.setPremium(res.isPremium());
                    rebuild();
                    if (SwingUtilities.getWindowAncestor(this) instanceof MainFrame frame) {
                        frame.getAccountPanel().rebuild();
                    }
                });
            }, "Falcon-PremiumSync").start();
        } else {
            rebuild();
        }
    }

    public void rebuild() {
        body.removeAll();
        boolean premium = user != null && user.isPremium();

        // Current plan
        body.add(AccountPageKit.sectionCaption("Current plan"));
        body.add(AccountPageKit.section(createCurrentPlanRow(premium)));
        body.add(Box.createVerticalStrut(28));

        // Pricing section
        body.add(AccountPageKit.sectionCaption("Pricing"));
        body.add(AccountPageKit.section(createPricingRow()));
        body.add(Box.createVerticalStrut(28));

        // Free vs Premium comparison
        body.add(AccountPageKit.sectionCaption("Compare plans"));
        body.add(AccountPageKit.section(
            compareRow("Feature", "Free", "Premium", true, premium),
            compareRow("Repositories",
                PlanLimits.FREE_MAX_REPOSITORIES, PlanLimits.PREMIUM_MAX_REPOSITORIES, premium),
            compareRow("Activities shown",
                PlanLimits.FREE_MAX_ACTIVITIES, PlanLimits.PREMIUM_MAX_ACTIVITIES, premium),
            compareRow("Previously monitored entries",
                PlanLimits.FREE_MAX_PREVIOUSLY_MONITORED, PlanLimits.PREMIUM_MAX_PREVIOUSLY_MONITORED, premium),
            compareRow("Checkpoints",
                PlanLimits.FREE_MAX_CHECKPOINTS, PlanLimits.PREMIUM_MAX_CHECKPOINTS, premium),
            compareRow("Versions per file",
                PlanLimits.FREE_MAX_VERSIONS, PlanLimits.PREMIUM_MAX_VERSIONS, premium)
        ));
        body.add(Box.createVerticalStrut(28));

        // Premium benefits
        body.add(AccountPageKit.sectionCaption("Premium benefits"));
        body.add(AccountPageKit.section(
            benefitRow("Download public files",
                "Download publicly shared files directly to your device (Free users can only view them)."),
            benefitRow("More repositories",
                "Protect up to " + PlanLimits.PREMIUM_MAX_REPOSITORIES + " repositories instead of "
                    + PlanLimits.FREE_MAX_REPOSITORIES + "."),
            benefitRow("Deeper file history",
                "Keep up to " + PlanLimits.PREMIUM_MAX_VERSIONS + " versions of every file instead of "
                    + PlanLimits.FREE_MAX_VERSIONS + "."),
            benefitRow("More checkpoints",
                "Create up to " + PlanLimits.PREMIUM_MAX_CHECKPOINTS + " checkpoints instead of "
                    + PlanLimits.FREE_MAX_CHECKPOINTS + "."),
            benefitRow("Fuller activity and history views",
                "See your last " + PlanLimits.PREMIUM_MAX_ACTIVITIES + " activities and "
                    + PlanLimits.PREMIUM_MAX_PREVIOUSLY_MONITORED + " previously monitored entries.")
        ));
        body.add(Box.createVerticalStrut(28));

        body.revalidate();
        body.repaint();
    }

    // ── Rows ──────────────────────────────────────────────────────────────

    private JPanel createPricingRow() {
        JPanel trailingWrap = new JPanel(new GridBagLayout());
        trailingWrap.setOpaque(false);
        JLabel priceLabel = new JLabel(PlanLimits.PREMIUM_PRICE_TEXT);
        priceLabel.setFont(Fonts.TITLE.deriveFont(18f));
        priceLabel.setForeground(Colors.PRIMARY);
        trailingWrap.add(priceLabel);

        JPanel row = AccountPageKit.descriptionRow("Falcon Lifetime Premium", "One-time payment of ₹49. Full cloud and sharing limits.", trailingWrap);
        row.setBorder(new EmptyBorder(18, 18, 18, 18));
        return row;
    }

    private JPanel createCurrentPlanRow(boolean premium) {
        JComponent trailing;
        String title;
        String description;

        if (premium) {
            JPanel p = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
            p.setOpaque(false);
            p.add(AccountPageKit.primaryPill("Premium active"));

            trailing = p;
            title = "Falcon Premium";
            description = "All Lifetime Premium limits are active on your account.";
        } else if (latestPaymentStatus != null && "PENDING".equalsIgnoreCase(latestPaymentStatus.status())) {
            JPanel p = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
            p.setOpaque(false);

            JLabel pendingLabel = new JLabel("Verification Pending");
            pendingLabel.setFont(Fonts.SMALL.deriveFont(Font.BOLD, 12f));
            pendingLabel.setForeground(Colors.WARNING != null ? Colors.WARNING : new Color(230, 160, 30));
            p.add(pendingLabel);

            FalconButton refreshBtn = new FalconButton("Check Status", false);
            refreshBtn.setFont(Fonts.SMALL.deriveFont(Font.BOLD, 13f));
            refreshBtn.setBorder(new EmptyBorder(6, 16, 6, 16));
            refreshBtn.setPreferredSize(null);
            refreshBtn.addActionListener(e -> syncAndRebuild());
            p.add(refreshBtn);

            trailing = p;
            title = "Falcon Free (Verification Pending)";
            description = "Your ₹49 payment request is currently pending administrator verification. Limits will unlock upon approval.";
        } else if (latestPaymentStatus != null && "REJECTED".equalsIgnoreCase(latestPaymentStatus.status())) {
            JPanel p = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
            p.setOpaque(false);

            FalconButton reapplyBtn = new FalconButton("Retry Payment", true);
            reapplyBtn.setFont(Fonts.SMALL.deriveFont(Font.BOLD, 13f));
            reapplyBtn.setBorder(new EmptyBorder(6, 16, 6, 25));
            reapplyBtn.setPreferredSize(null);
            reapplyBtn.addActionListener(e -> showRealPaymentDialog());
            p.add(reapplyBtn);

            trailing = p;
            title = "Falcon Free (Previous Payment Rejected)";
            description = "Payment couldn't be verified. Check your transaction reference before trying again.";
        } else if (canStartPayment()) {
            FalconButton upgrade = new FalconButton("Upgrade to Premium", true);
            upgrade.setFont(Fonts.SMALL.deriveFont(Font.BOLD, 13f));
            upgrade.setBorder(new EmptyBorder(6, 16, 6, 25));
            upgrade.setPreferredSize(null);
            upgrade.addActionListener(e -> showRealPaymentDialog());
            trailing = upgrade;

            title = "Falcon Free";
            description = "Upgrade to Lifetime Premium for ₹49 to unlock higher limits and direct public downloads.";
        } else {
            FalconButton refresh = new FalconButton("Check Status", false);
            refresh.addActionListener(e -> syncAndRebuild());
            trailing = refresh;
            title = "Falcon Free";
            description = "APPROVED".equals(latestPaymentStatus == null ? null : latestPaymentStatus.status())
                    ? "A payment is on record, but Premium is inactive. Contact the owner before paying again."
                    : "Payment requests are unavailable. Check status before paying.";
        }

        JPanel trailingWrap = new JPanel(new GridBagLayout());
        trailingWrap.setOpaque(false);
        trailingWrap.add(trailing);

        JPanel row = AccountPageKit.descriptionRow(title, description, trailingWrap);
        row.setBorder(new EmptyBorder(18, 18, 18, 18));
        return row;
    }

    private JPanel compareRow(String feature, int free, int premiumValue, boolean premium) {
        return compareRow(feature, String.valueOf(free), String.valueOf(premiumValue), false, premium);
    }

    private JPanel compareRow(String feature, String free, String premiumValue, boolean header, boolean premium) {
        JPanel row = new JPanel(new GridBagLayout()) {
            @Override
            public Dimension getMaximumSize() {
                return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
            }
        };
        row.setOpaque(false);
        row.setBorder(new EmptyBorder(header ? 10 : 12, 18, header ? 10 : 12, 18));

        JLabel featureLabel = new JLabel(feature);
        JLabel freeLabel = new JLabel(free, SwingConstants.CENTER);
        JLabel premiumLabel = new JLabel(premiumValue, SwingConstants.CENTER);

        if (header) {
            Font captionFont = Fonts.CAPTION.deriveFont(Font.BOLD);
            featureLabel.setFont(captionFont);
            freeLabel.setFont(captionFont);
            premiumLabel.setFont(captionFont);
            featureLabel.setForeground(Colors.SUBTEXT);
            freeLabel.setForeground(premium ? Colors.SUBTEXT : Colors.TEXT);
            premiumLabel.setForeground(Colors.PRIMARY);
            if (!premium) freeLabel.setText(free + "  \u00B7  Current");
            else premiumLabel.setText(premiumValue + "  \u00B7  Current");
        } else {
            featureLabel.setFont(Fonts.SMALL);
            featureLabel.setForeground(Colors.TEXT);
            freeLabel.setFont(Fonts.SMALL.deriveFont(premium ? Font.PLAIN : Font.BOLD, 14f));
            freeLabel.setForeground(premium ? Colors.SUBTEXT : Colors.TEXT);
            premiumLabel.setFont(Fonts.SMALL.deriveFont(Font.BOLD, 14f));
            premiumLabel.setForeground(Colors.PRIMARY);
        }

        GridBagConstraints c = new GridBagConstraints();
        c.gridy = 0;
        c.fill = GridBagConstraints.HORIZONTAL;
        c.anchor = GridBagConstraints.WEST;

        c.gridx = 0;
        c.weightx = 0.5;
        row.add(featureLabel, c);

        c.gridx = 1;
        c.weightx = 0.25;
        row.add(freeLabel, c);

        c.gridx = 2;
        c.weightx = 0.25;
        row.add(premiumLabel, c);

        Dimension zero = new Dimension(0, featureLabel.getPreferredSize().height);
        featureLabel.setPreferredSize(zero);
        freeLabel.setPreferredSize(zero);
        premiumLabel.setPreferredSize(zero);
        return row;
    }

    private JPanel benefitRow(String title, String description) {
        JPanel row = AccountPageKit.descriptionRow(title, description, null);
        JLabel icon = new JLabel(FalconIcons.check(Colors.PRIMARY, 16));
        icon.setVerticalAlignment(SwingConstants.TOP);
        icon.setBorder(new EmptyBorder(2, 0, 0, 0));
        row.add(icon, BorderLayout.WEST);
        return row;
    }

    // ── Real PhonePe / UPI QR Payment Modal ───────────────────────────────

    private boolean canStartPayment() {
        if (latestPaymentStatus == null || !latestPaymentStatus.paymentRequestsAvailable()) return false;
        String status = latestPaymentStatus.status();
        return "NO_REQUEST".equals(status) || "REJECTED".equals(status);
    }

    private void showRealPaymentDialog() {
        if (!canStartPayment()) return;
        Window parent = SwingUtilities.getWindowAncestor(this);
        JDialog dialog = new JDialog(parent, "Falcon Premium — UPI Payment", Dialog.ModalityType.APPLICATION_MODAL);

        JPanel content = new JPanel(new BorderLayout());
        content.setBackground(Colors.BACKGROUND);
        content.setBorder(new EmptyBorder(24, 28, 24, 28));

        JPanel mainPanel = new JPanel();
        mainPanel.setLayout(new BoxLayout(mainPanel, BoxLayout.Y_AXIS));
        mainPanel.setOpaque(false);

        // Header Title
        JLabel title = new JLabel("Falcon Lifetime Premium");
        title.setFont(Fonts.HEADING.deriveFont(Font.BOLD, 20f));
        title.setForeground(Colors.TEXT);
        title.setAlignmentX(Component.CENTER_ALIGNMENT);
        mainPanel.add(title);
        mainPanel.add(Box.createVerticalStrut(6));

        // Price Tag
        JLabel priceTag = new JLabel("₹49 — One-Time Lifetime Activation");
        priceTag.setFont(Fonts.BODY.deriveFont(Font.BOLD, 15f));
        priceTag.setForeground(Colors.PRIMARY);
        priceTag.setAlignmentX(Component.CENTER_ALIGNMENT);
        mainPanel.add(priceTag);
        mainPanel.add(Box.createVerticalStrut(16));

        // QR Code Display Card
        JPanel qrCard = new JPanel(new BorderLayout());
        qrCard.setOpaque(true);
        qrCard.setBackground(Color.WHITE);
        qrCard.setBorder(BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Colors.BORDER, 1, true),
            new EmptyBorder(12, 12, 12, 12)
        ));
        qrCard.setAlignmentX(Component.CENTER_ALIGNMENT);
        qrCard.setMaximumSize(new Dimension(238, 238));
        qrCard.setPreferredSize(new Dimension(238, 238));

        JLabel qrImageLabel = new JLabel();
        qrImageLabel.setHorizontalAlignment(SwingConstants.CENTER);
        try (InputStream is = getClass().getResourceAsStream("/images/phonepe_qr.png")) {
            BufferedImage original = is == null ? null : ImageIO.read(is);
            if (original == null) throw new java.io.IOException("Missing PhonePe image");
            qrImageLabel.setIcon(new ImageIcon(original));
        } catch (Exception ex) {
            dialog.dispose();
            JOptionPane.showMessageDialog(parent, "The PhonePe QR code is unavailable. Please try again later.",
                    "UPI Payment", JOptionPane.WARNING_MESSAGE);
            return;
        }
        qrCard.add(qrImageLabel, BorderLayout.CENTER);
        mainPanel.add(qrCard);
        mainPanel.add(Box.createVerticalStrut(16));

        // Step-by-step instructions
        JLabel instructions = new JLabel("<html><div style='text-align: center; width: 340px;'>"
            + "<b>1.</b> Scan with PhonePe, Google Pay, or any UPI app.<br>"
            + "<b>2.</b> Confirm the recipient and prefilled <b>₹49.00</b>. After payment, find the <b>12-digit UTR</b>.<br>"
            + "<b>3.</b> Enter the 12-digit UTR below and submit for verification."
            + "</div></html>");
        instructions.setFont(Fonts.SMALL);
        instructions.setForeground(Colors.SUBTEXT);
        instructions.setAlignmentX(Component.CENTER_ALIGNMENT);
        mainPanel.add(instructions);
        mainPanel.add(Box.createVerticalStrut(18));

        // UTR Input Field
        FalconTextField utrField = new FalconTextField("Enter 12-digit numeric UTR");
        utrField.setAlignmentX(Component.CENTER_ALIGNMENT);
        utrField.setMaximumSize(new Dimension(340, 42));
        utrField.setPreferredSize(new Dimension(340, 42));
        utrField.setHorizontalAlignment(JTextField.CENTER);

        // Document filter allowing only digits up to 12
        ((AbstractDocument) utrField.getDocument()).setDocumentFilter(new DocumentFilter() {
            @Override
            public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs) throws BadLocationException {
                String current = fb.getDocument().getText(0, fb.getDocument().getLength());
                StringBuilder b = new StringBuilder(current);
                b.replace(offset, offset + length, text != null ? text : "");
                String raw = b.toString().replaceAll("[^0-9]", "");
                if (raw.length() <= 12) {
                    fb.replace(0, fb.getDocument().getLength(), raw, attrs);
                }
            }

            @Override
            public void insertString(FilterBypass fb, int offset, String string, AttributeSet attr) throws BadLocationException {
                replace(fb, offset, 0, string, attr);
            }
        });
        mainPanel.add(utrField);
        mainPanel.add(Box.createVerticalStrut(8));

        // Error Label
        JLabel errorLabel = new JLabel(" ");
        errorLabel.setFont(Fonts.SMALL);
        errorLabel.setForeground(Colors.ERROR);
        errorLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        mainPanel.add(errorLabel);

        content.add(mainPanel, BorderLayout.CENTER);

        // Buttons Panel
        JPanel buttonPanel = new JPanel(new FlowLayout(FlowLayout.RIGHT, 12, 0));
        buttonPanel.setOpaque(false);
        buttonPanel.setBorder(new EmptyBorder(16, 0, 0, 0));

        FalconButton cancelBtn = new FalconButton("Cancel", false);
        cancelBtn.setBorder(new EmptyBorder(8, 20, 8, 20));
        cancelBtn.setPreferredSize(null);
        cancelBtn.addActionListener(e -> dialog.dispose());

        FalconButton submitBtn = new FalconButton("Submit Payment", true);
        submitBtn.setBorder(new EmptyBorder(8, 20, 8, 20));
        submitBtn.setPreferredSize(null);
        submitBtn.setEnabled(false);

        // Enable button strictly when length == 12
        utrField.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            private void check() {
                String val = utrField.getText().trim();
                submitBtn.setEnabled(val.length() == 12);
                if (val.length() == 12) {
                    errorLabel.setText(" ");
                }
            }
            public void insertUpdate(javax.swing.event.DocumentEvent e) { check(); }
            public void removeUpdate(javax.swing.event.DocumentEvent e) { check(); }
            public void changedUpdate(javax.swing.event.DocumentEvent e) { check(); }
        });

        submitBtn.addActionListener(e -> {
            String utr = utrField.getText().trim();
            if (utr.length() != 12) {
                errorLabel.setText("The UTR must be exactly 12 numeric digits.");
                return;
            }

            if (paymentService == null) {
                errorLabel.setText("Payment service is unavailable. Please check cloud connection.");
                return;
            }

            submitBtn.setEnabled(false);
            cancelBtn.setEnabled(false);
            utrField.setEnabled(false);
            errorLabel.setForeground(Colors.PRIMARY);
            errorLabel.setText("Submitting payment request...");

            new Thread(() -> {
                PaymentService.PaymentSubmissionResult result = paymentService.submitPaymentRequest(utr);
                SwingUtilities.invokeLater(() -> {
                    if (result.success()) {
                        dialog.dispose();
                        JOptionPane.showMessageDialog(
                            parent,
                            "Payment request submitted successfully!\n\n"
                                + "Status: PENDING verification.\n"
                                + "Amount: ₹49.00\n"
                                + "Reference UTR: " + utr + "\n\n"
                                + "Your account will be upgraded to Lifetime Premium as soon as an administrator verifies the transaction.",
                            "Payment Submitted",
                            JOptionPane.INFORMATION_MESSAGE
                        );
                        syncAndRebuild();
                    } else {
                        submitBtn.setEnabled(true);
                        cancelBtn.setEnabled(true);
                        utrField.setEnabled(true);
                        errorLabel.setForeground(Colors.ERROR);
                        UserErrors.response("Payment submission", result.statusCode());
                        errorLabel.setText("<html><div style='text-align: center; width: 320px;'>"
                                + UserErrors.payment(result.errorCode(), result.statusCode()) + "</div></html>");
                    }
                });
            }, "Falcon-PaymentSubmit").start();
        });

        buttonPanel.add(cancelBtn);
        buttonPanel.add(submitBtn);
        content.add(buttonPanel, BorderLayout.SOUTH);

        dialog.setContentPane(content);
        dialog.pack();
        dialog.setResizable(false);
        dialog.setLocationRelativeTo(parent);
        dialog.setVisible(true);
    }

}
