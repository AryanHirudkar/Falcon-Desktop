package com.falcon.ui.auth;

import com.falcon.ui.UserErrors;

import com.falcon.components.buttons.FalconButton;
import com.falcon.components.containers.FalconBackgroundPanel;
import com.falcon.components.inputs.FalconOtpField;
import com.falcon.services.UserService;
import com.falcon.models.User;
import com.falcon.services.SessionManager;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseAuthService.AuthResult;
import com.falcon.services.SupabaseAuthService.AuthSession;
import com.falcon.ui.BaseFrame;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Fonts;
import com.falcon.utils.FalconIcons;
import com.formdev.flatlaf.extras.FlatSVGIcon;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

/**
 * OTP verification screen shown after the user submits the Create Account form.
 * Displays 6 digit boxes, a Verify button, and a Resend Code countdown.
 */
public class VerifyEmailFrame extends BaseFrame {

    private static final int FORM_WIDTH = 360;

    private final String username;
    private final String email;
    private final String cloudUid;

    private FalconOtpField otpField;
    private FalconButton verifyButton;
    private JLabel resendLabel;
    private Timer resendTimer;
    private long resendDeadlineNanos;
    private boolean resendInFlight;
    private SupabaseAuthService authService;
    private UserService userService;

    public VerifyEmailFrame(String username, String email, String cloudUid,
                            SupabaseAuthService authService, UserService userService) {
        this(username, email, cloudUid, authService, userService, true);
    }

    VerifyEmailFrame(String username, String email, String cloudUid,
                     SupabaseAuthService authService, UserService userService, boolean emailJustRequested) {
        super("Falcon");
        this.username = username;
        this.email = email;
        this.cloudUid = cloudUid;
        this.authService = authService;
        this.userService = userService;

        setSize(620, 720);
        setLocationRelativeTo(null);
        initialize();
        startResendCountdown(emailJustRequested ? SupabaseAuthService.EMAIL_RESEND_INTERVAL_SECONDS : 0);
    }

    private void initialize() {
        FalconBackgroundPanel background = new FalconBackgroundPanel();
        background.setLayout(new BorderLayout());

        // Top panel — Back button
        JPanel topPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        topPanel.setOpaque(false);
        topPanel.setBorder(new EmptyBorder(20, 24, 0, 24));

        JLabel backLabel = new JLabel("Back");
        backLabel.setFont(Fonts.LABEL);
        backLabel.setForeground(Colors.SUBTEXT);
        backLabel.setIcon(FalconIcons.backArrow(Colors.SUBTEXT, 16));
        backLabel.setIconTextGap(6);
        backLabel.setCursor(new Cursor(Cursor.HAND_CURSOR));
        backLabel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseEntered(MouseEvent e) {
                backLabel.setForeground(Colors.TEXT);
                backLabel.setIcon(FalconIcons.backArrow(Colors.TEXT, 16));
            }
            @Override
            public void mouseExited(MouseEvent e) {
                backLabel.setForeground(Colors.SUBTEXT);
                backLabel.setIcon(FalconIcons.backArrow(Colors.SUBTEXT, 16));
            }
            @Override
            public void mouseClicked(MouseEvent e) {
                if (resendTimer != null) resendTimer.stop();
                new RegisterFrame().setVisible(true);
                dispose();
            }
        });
        topPanel.add(backLabel);

        // Center panel
        JPanel centerPanel = new JPanel();
        centerPanel.setOpaque(false);
        centerPanel.setLayout(new BoxLayout(centerPanel, BoxLayout.Y_AXIS));
        centerPanel.setBorder(new EmptyBorder(16, 40, 24, 40));

        // Logo
        JLabel logoLabel = new JLabel(
                new FlatSVGIcon(getClass().getResource("/images/falcon_logo.svg")).derive(72, 72));
        logoLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(logoLabel);
        centerPanel.add(Box.createVerticalStrut(18));

        // Heading
        JLabel headingLabel = new JLabel("Verify Your Email");
        headingLabel.setFont(Fonts.TITLE);
        headingLabel.setForeground(Colors.TEXT);
        headingLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(headingLabel);
        centerPanel.add(Box.createVerticalStrut(10));

        // Subtitle
        JLabel subtitleLabel = new JLabel("Enter the latest " + SupabaseAuthService.REGISTRATION_OTP_LENGTH + "-digit code sent to");
        subtitleLabel.setFont(Fonts.BODY);
        subtitleLabel.setForeground(Colors.SUBTEXT);
        subtitleLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(subtitleLabel);
        centerPanel.add(Box.createVerticalStrut(4));

        // Email display
        JLabel emailLabel = new JLabel(email);
        emailLabel.setFont(Fonts.BODY_BOLD);
        emailLabel.setForeground(Colors.PRIMARY);
        emailLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(emailLabel);
        centerPanel.add(Box.createVerticalStrut(28));

        // OTP input
        otpField = new FalconOtpField();
        otpField.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(otpField);
        centerPanel.add(Box.createVerticalStrut(24));

        // Verify button
        verifyButton = new FalconButton("Verify");
        verifyButton.setFont(Fonts.BUTTON);
        verifyButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        verifyButton.setMaximumSize(new Dimension(FORM_WIDTH, 42));
        verifyButton.setPreferredSize(new Dimension(FORM_WIDTH, 42));
        verifyButton.setMinimumSize(new Dimension(FORM_WIDTH, 42));
        verifyButton.addActionListener(e -> handleVerify());
        centerPanel.add(verifyButton);
        centerPanel.add(Box.createVerticalStrut(18));

        // Resend label
        resendLabel = new JLabel("Resend Code");
        resendLabel.setFont(Fonts.SMALL);
        resendLabel.setForeground(Colors.SUBTEXT);
        resendLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        resendLabel.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent event) {
                if (SwingUtilities.isLeftMouseButton(event)) handleResend();
            }
        });
        centerPanel.add(resendLabel);
        centerPanel.add(Box.createVerticalStrut(28));

        // Divider line
        JPanel divider = new JPanel();
        divider.setBackground(Colors.BORDER);
        divider.setMaximumSize(new Dimension(FORM_WIDTH, 1));
        divider.setPreferredSize(new Dimension(FORM_WIDTH, 1));
        divider.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(divider);
        centerPanel.add(Box.createVerticalStrut(16));

        // Security notice
        JPanel securityPanel = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 0));
        securityPanel.setOpaque(false);
        securityPanel.setAlignmentX(Component.CENTER_ALIGNMENT);

        JLabel shieldLabel = new JLabel(FalconIcons.shield(Colors.SUBTEXT, 16));
        securityPanel.add(shieldLabel);

        JLabel securityText = new JLabel("Use the latest code. Do not share it with anyone.");
        securityText.setFont(Fonts.CAPTION);
        securityText.setForeground(Colors.SUBTEXT);
        securityPanel.add(securityText);

        centerPanel.add(securityPanel);

        background.add(topPanel, BorderLayout.NORTH);
        background.add(centerPanel, BorderLayout.CENTER);

        setContentPane(background);

        // ENTER on last OTP field or verify button triggers verification
        otpField.getLastField().addActionListener(e -> handleVerify());
    }

    public void setAuthService(SupabaseAuthService authService) {
        this.authService = authService;
    }

    public void setUserService(UserService userService) {
        this.userService = userService;
    }

    private SupabaseAuthService getAuthService() {
        if (authService == null) {
            authService = new SupabaseAuthService();
        }
        return authService;
    }

    private UserService getUserService() {
        if (userService == null) {
            userService = new UserService();
        }
        return userService;
    }

    public static class VerifyResult {
        public final boolean success;
        public final boolean emailConfirmationRequired;
        public final String errorMessage;
        public final User user;

        public VerifyResult(boolean success, boolean emailConfirmationRequired, String errorMessage) {
            this(success, emailConfirmationRequired, errorMessage, null);
        }

        public VerifyResult(boolean success, boolean emailConfirmationRequired, String errorMessage, User user) {
            this.success = success;
            this.emailConfirmationRequired = emailConfirmationRequired;
            this.errorMessage = errorMessage;
            this.user = user;
        }

        public static VerifyResult ok(boolean confirmationRequired) {
            return new VerifyResult(true, confirmationRequired, null, null);
        }

        public static VerifyResult ok(User user) {
            return new VerifyResult(true, false, null, user);
        }

        public static VerifyResult fail(String msg) {
            return new VerifyResult(false, false, msg, null);
        }
    }

    public static VerifyResult performVerification(String username, String email, String otpCode, String cloudUid,
                                                   SupabaseAuthService authSvc, UserService userSvc) {
        if (authSvc == null || !authSvc.isConfigured()) {
            return VerifyResult.fail(UserErrors.VERIFY);
        }
        try {
            AuthResult result = authSvc.verifyRegistrationCode(email, otpCode);
            if (!result.isSuccess()) {
                UserErrors.response("Email verification", result.getStatusCode());
                if (SupabaseAuthService.isNetworkError(result) || result.getStatusCode() >= 500) {
                    return VerifyResult.fail(UserErrors.CONNECTION);
                }
                if (result.getStatusCode() == 429) {
                    return VerifyResult.fail("Too many attempts. Wait and try again.");
                }
                return VerifyResult.fail("Code incorrect or expired. Check your email or choose Resend Code.");
            }
            AuthSession session = result.getSession();
            if (session == null || session.getUser() == null || session.getUser().getId() == null
                    || session.getUser().getId().isBlank() || session.getAccessToken() == null
                    || session.getAccessToken().isBlank() || session.getRefreshToken() == null
                    || session.getRefreshToken().isBlank()) {
                return VerifyResult.fail("Couldn't finish verification. Try signing in.");
            }
            String confirmedUid = session.getUser().getId();
            if (cloudUid != null && !cloudUid.equalsIgnoreCase(confirmedUid)) {
                return VerifyResult.fail("This code does not match your account. Sign in with your email.");
            }

            var identity = session.getUser();
            if (identity.getEmail() == null || !email.equalsIgnoreCase(identity.getEmail())) {
                return VerifyResult.fail("This code does not match your email address.");
            }
            String preferredName = identity.getUsername() == null ? username : identity.getUsername();
            User profile = userSvc.resolveAuthenticatedProfile(confirmedUid, identity.getEmail(), preferredName);
            if (profile == null || !SessionManager.createSession(profile.getId(), confirmedUid,
                    session.getAccessToken(), session.getRefreshToken())) {
                return VerifyResult.fail("Couldn't finish setup. Try signing in.");
            }
            return VerifyResult.ok(profile);
        } catch (UserService.CloudProfileConflict e) {
            return VerifyResult.fail(UserErrors.failed("Verification profile conflict", "Couldn't open this account. Contact support.", e));
        } catch (Exception ex) {
            String msg = ex.getMessage() != null ? ex.getMessage().toLowerCase() : "";
            if (msg.contains("unique") || msg.contains("constraint")) {
                return VerifyResult.fail(UserErrors.ACCOUNT_EXISTS);
            }
            return VerifyResult.fail(UserErrors.failed("Account setup", UserErrors.VERIFY, ex));
        }
    }

    public static VerifyResult performCloudRegistration(String username, String email, String password,
                                                        SupabaseAuthService authSvc, UserService userSvc) {
        try {
            AuthResult cloudResult = authSvc.signUp(email, password, username);
            if (!cloudResult.isSuccess()) {
                UserErrors.response("Registration", cloudResult.getStatusCode());
                if (SupabaseAuthService.isUserAlreadyExists(cloudResult)) {
                    return VerifyResult.fail(UserErrors.ACCOUNT_EXISTS);
                }
                if (SupabaseAuthService.isNetworkError(cloudResult)) {
                    return VerifyResult.fail(UserErrors.CONNECTION);
                }
                return VerifyResult.fail(UserErrors.SIGN_UP);
            }

            AuthSession session = cloudResult.getSession();
            String cloudUid = (session != null && session.getUser() != null) ? session.getUser().getId() : null;
            if (cloudUid == null || cloudUid.isBlank()) {
                return VerifyResult.fail(UserErrors.SIGN_UP);
            }

            if (userSvc.findBySupabaseUserId(cloudUid) != null) {
                return VerifyResult.fail(UserErrors.ACCOUNT_EXISTS);
            }

            String createdAt = java.time.LocalDateTime.now().toString();
            User newUser = new User(username, email, null, createdAt);
            newUser.setSupabaseUserId(cloudUid);
            userSvc.createUser(newUser);

            boolean confirmationRequired = (session.getAccessToken() == null || session.getAccessToken().isBlank());
            if (!confirmationRequired) {
                User created = userSvc.findByEmail(email);
                int localId = created != null ? created.getId() : 0;
                if (localId > 0) {
                    SessionManager.createSession(localId, cloudUid, session.getAccessToken(), session.getRefreshToken());
                }
            }

            return VerifyResult.ok(confirmationRequired);
        } catch (Exception ex) {
            String msg = ex.getMessage() != null ? ex.getMessage().toLowerCase() : "";
            if (msg.contains("unique") || msg.contains("constraint")) {
                return VerifyResult.fail(UserErrors.ACCOUNT_EXISTS);
            }
            return VerifyResult.fail(UserErrors.failed("Account setup", UserErrors.VERIFY, ex));
        }
    }

    private void handleVerify() {
        if (!verifyButton.isEnabled() || resendInFlight) {
            return;
        }

        String otp = otpField.getOtp();

        if (otp.length() != SupabaseAuthService.REGISTRATION_OTP_LENGTH) {
            JOptionPane.showMessageDialog(this,
                    "Please enter the complete " + SupabaseAuthService.REGISTRATION_OTP_LENGTH + "-digit code.",
                    "Verification", JOptionPane.WARNING_MESSAGE);
            otpField.focusFirst();
            return;
        }

        verifyButton.setEnabled(false);
        updateResendLabel();
        verifyButton.setText("Verifying...");

        new SwingWorker<VerifyResult, Void>() {
            @Override
            protected VerifyResult doInBackground() {
                return performVerification(username, email, otp, cloudUid, getAuthService(), getUserService());
            }

            @Override
            protected void done() {
                try {
                    VerifyResult result = get();
                    if (result != null && result.success) {
                        JOptionPane.showMessageDialog(VerifyEmailFrame.this,
                                "Account created and verified successfully!",
                                "Success", JOptionPane.INFORMATION_MESSAGE);
                        if (result.user != null) {
                            new com.falcon.ui.workspace.MainFrame(result.user).setVisible(true);
                        } else {
                            new LoginFrame().setVisible(true);
                        }
                        dispose();
                    } else {
                        verifyButton.setEnabled(true);
                    updateResendLabel();
                        verifyButton.setText("Verify");
                        String errMsg = (result != null && result.errorMessage != null)
                                ? result.errorMessage
                                : "Failed to verify account.";
                        JOptionPane.showMessageDialog(VerifyEmailFrame.this,
                                errMsg, "Verification Failed", JOptionPane.ERROR_MESSAGE);
                        otpField.clear();
                        otpField.focusFirst();
                    }
                } catch (Exception ex) {
                    verifyButton.setEnabled(true);
                    updateResendLabel();
                    verifyButton.setText("Verify");
                    JOptionPane.showMessageDialog(VerifyEmailFrame.this,
                            UserErrors.failed("Email verification", UserErrors.VERIFY, ex),
                            "Verification Failed", JOptionPane.ERROR_MESSAGE);
                    otpField.clear();
                    otpField.focusFirst();
                }
            }
        }.execute();
    }

    private void startResendCountdown(long seconds) {
        if (resendTimer != null) resendTimer.stop();
        // Retry-After can exceed the normal 60-second account cooldown.
        resendDeadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(seconds);
        resendTimer = new Timer(250, event -> updateResendLabel());
        if (seconds > 0) resendTimer.start();
        updateResendLabel();
    }

    private long secondsUntilResend() {
        long nanos = resendDeadlineNanos - System.nanoTime();
        return nanos > 0 ? 1 + (nanos - 1) / 1_000_000_000 : 0;
    }

    private void updateResendLabel() {
        long remaining = secondsUntilResend();
        if (remaining == 0 && resendTimer != null) resendTimer.stop();
        boolean ready = remaining == 0 && !resendInFlight && verifyButton.isEnabled();
        resendLabel.setEnabled(ready);
        resendLabel.setText(resendInFlight ? "Requesting code..." :
                remaining > 0 ? "Resend Code (" + remaining + "s)" : "Resend Code");
        resendLabel.setForeground(ready ? Colors.PRIMARY : Colors.SUBTEXT);
        resendLabel.setCursor(ready ? Cursor.getPredefinedCursor(Cursor.HAND_CURSOR) : Cursor.getDefaultCursor());
    }

    void handleResend() {
        if (!resendLabel.isEnabled() || resendInFlight || secondsUntilResend() > 0) return;
        resendInFlight = true;
        verifyButton.setEnabled(false);
        updateResendLabel();

        new SwingWorker<AuthResult, Void>() {
            @Override protected AuthResult doInBackground() {
                return getAuthService().resendConfirmation(email);
            }

            @Override protected void done() {
                resendInFlight = false;
                if (!isDisplayable()) return;
                verifyButton.setEnabled(true);
                String message;
                int messageType = JOptionPane.ERROR_MESSAGE;
                try {
                    AuthResult result = get();
                    var delay = SupabaseAuthService.resendDelay(result);
                    if (!result.isSuccess()) UserErrors.response("Resend code", result.getStatusCode());
                    startResendCountdown(delay.seconds());
                    if (result.isSuccess()) {
                        otpField.clear();
                        message = "A new code was requested. Check your inbox and enter the latest code.";
                        messageType = JOptionPane.INFORMATION_MESSAGE;
                    } else if (result.getStatusCode() == 429) {
                        message = delay.message();
                    } else if ("NOT_CONFIGURED".equals(result.getErrorCode())) {
                        message = "Couldn't send a new code. Try again.";
                    } else if (SupabaseAuthService.isNetworkError(result) || result.getStatusCode() >= 500) {
                        message = "Check your connection and try again after the countdown.";
                        startResendCountdown(SupabaseAuthService.EMAIL_RESEND_INTERVAL_SECONDS);
                    } else {
                        message = "Couldn't send a new code. Try signing in again.";
                    }
                } catch (Exception ex) {
                    startResendCountdown(SupabaseAuthService.EMAIL_RESEND_INTERVAL_SECONDS);
                    message = UserErrors.failed("Resend code", "Couldn't send a new code. Try again after the countdown.", ex);
                }
                JOptionPane.showMessageDialog(VerifyEmailFrame.this, message,
                        messageType == JOptionPane.INFORMATION_MESSAGE ? "Code Requested" : "Resend Error", messageType);
            }
        }.execute();
    }

    @Override public void dispose() {
        if (resendTimer != null) resendTimer.stop();
        super.dispose();
    }
}
