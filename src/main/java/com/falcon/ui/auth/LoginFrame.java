package com.falcon.ui.auth;

import com.falcon.ui.UserErrors;

import com.falcon.components.buttons.FalconButton;
import com.falcon.components.containers.FalconBackgroundPanel;
import com.falcon.components.inputs.FalconPasswordField;
import com.falcon.components.inputs.FalconTextField;
import com.falcon.models.User;
import com.falcon.services.SessionManager;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseAuthService.AuthResult;
import com.falcon.services.SupabaseAuthService.AuthSession;
import com.falcon.services.UserService;
import com.falcon.ui.BaseFrame;
import com.falcon.ui.theme.Colors;
import com.falcon.ui.theme.Dimensions;
import com.falcon.ui.theme.Fonts;
import com.falcon.utils.FalconIcons;
import com.formdev.flatlaf.extras.FlatSVGIcon;

import javax.swing.*;
import javax.swing.border.EmptyBorder;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;

public class LoginFrame extends BaseFrame {

    private static final int FORM_WIDTH = 380;

    private FalconTextField usernameField;
    private FalconPasswordField passwordField;
    private FalconButton signInButton;
    private JLabel backLabel;
    private JLabel signUpLabel;
    private SupabaseAuthService authService;
    private UserService userService;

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

    public static class LoginResult {
        public enum Status { SUCCESS, EMAIL_NOT_CONFIRMED, INVALID_CREDENTIALS, NETWORK_ERROR, CONFLICT, ERROR }
        public final Status status;
        public final User user;
        public final String message;
        public final String verificationEmail;

        public LoginResult(Status status, User user, String message) {
            this(status, user, message, null);
        }

        private LoginResult(Status status, User user, String message, String verificationEmail) {
            this.status = status;
            this.user = user;
            this.message = message;
            this.verificationEmail = verificationEmail;
        }

        public static LoginResult success(User user) {
            return new LoginResult(Status.SUCCESS, user, null);
        }

        public static LoginResult fail(Status status, String message) {
            return new LoginResult(status, null, message);
        }
    }

    public LoginFrame() {
        super("Falcon");
        setSize(620, 720);
        setLocationRelativeTo(null);
        initialize();
    }

    private void initialize() {
        FalconBackgroundPanel background = new FalconBackgroundPanel();
        background.setLayout(new BorderLayout());

        // Top panel for back button
        JPanel topPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        topPanel.setOpaque(false);
        topPanel.setBorder(new EmptyBorder(20, 24, 0, 24));

        backLabel = new JLabel("Back");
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
                new LaunchFrame().setVisible(true);
                dispose();
            }
        });
        topPanel.add(backLabel);

        // Center panel for form
        JPanel centerPanel = new JPanel();
        centerPanel.setOpaque(false);
        centerPanel.setLayout(new BoxLayout(centerPanel, BoxLayout.Y_AXIS));
        centerPanel.setBorder(new EmptyBorder(16, 40, 24, 40));

        // Logo
        JLabel logoLabel = new JLabel(new FlatSVGIcon(getClass().getResource("/images/falcon_logo.svg")).derive(72, 72));
        logoLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(logoLabel);
        centerPanel.add(Box.createVerticalStrut(16));

        // Heading
        JLabel headingLabel = new JLabel("Welcome Back");
        headingLabel.setFont(Fonts.TITLE);
        headingLabel.setForeground(Colors.TEXT);
        headingLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(headingLabel);
        centerPanel.add(Box.createVerticalStrut(6));

        // Subtitle
        JLabel subtitleLabel = new JLabel("Sign in to your Falcon workspace to continue.");
        subtitleLabel.setFont(Fonts.BODY);
        subtitleLabel.setForeground(Colors.SUBTEXT);
        subtitleLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(subtitleLabel);
        centerPanel.add(Box.createVerticalStrut(28));

        // Form fields
        addFormField(centerPanel, "Username or Email", usernameField = new FalconTextField("Enter your email or username", FalconIcons.person(Colors.SUBTEXT, 17)));
        addFormField(centerPanel, "Password", passwordField = new FalconPasswordField("Enter your password"));

        centerPanel.add(Box.createVerticalStrut(20));

        signInButton = new FalconButton("Sign In");
        signInButton.setFont(Fonts.BUTTON);
        signInButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        signInButton.setMaximumSize(new Dimension(FORM_WIDTH, 42));
        signInButton.setPreferredSize(new Dimension(FORM_WIDTH, 42));
        signInButton.setMinimumSize(new Dimension(FORM_WIDTH, 42));
        signInButton.setPreserveForegroundWhenDisabled(true);
        signInButton.addActionListener(e -> handleLogin());
        centerPanel.add(signInButton);

        centerPanel.add(Box.createVerticalStrut(18));

        // Bottom Sign Up Navigation
        JPanel bottomPanel = new JPanel();
        bottomPanel.setOpaque(false);
        bottomPanel.setLayout(new FlowLayout(FlowLayout.CENTER, 4, 0));

        JLabel dontHaveLabel = new JLabel("Don't have an account?");
        dontHaveLabel.setFont(Fonts.SMALL);
        dontHaveLabel.setForeground(Colors.SUBTEXT);

        signUpLabel = new JLabel("Sign Up");
        signUpLabel.setFont(Fonts.LABEL);
        signUpLabel.setForeground(Colors.PRIMARY);
        signUpLabel.setCursor(new Cursor(Cursor.HAND_CURSOR));
        signUpLabel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                new RegisterFrame().setVisible(true);
                dispose();
            }
        });

        bottomPanel.add(dontHaveLabel);
        bottomPanel.add(signUpLabel);

        centerPanel.add(bottomPanel);

        background.add(topPanel, BorderLayout.NORTH);
        background.add(centerPanel, BorderLayout.CENTER);

        setContentPane(background);

        setupEnterNavigation();
    }

    private void setupEnterNavigation() {
        usernameField.addActionListener(e -> focusComponent(passwordField));

        JPasswordField innerPassword = getInnerPasswordField(passwordField);
        if (innerPassword != null) {
            innerPassword.addActionListener(e -> handleLogin());
        }
    }

    private JPasswordField getInnerPasswordField(FalconPasswordField field) {
        for (Component c : field.getComponents()) {
            if (c instanceof JPasswordField) {
                return (JPasswordField) c;
            }
        }
        return null;
    }

    private void focusComponent(JComponent comp) {
        if (comp instanceof FalconPasswordField) {
            JPasswordField inner = getInnerPasswordField((FalconPasswordField) comp);
            if (inner != null) {
                inner.requestFocusInWindow();
                return;
            }
        }
        comp.requestFocusInWindow();
    }

    private void addFormField(JPanel container, String labelText, JComponent field) {
        JPanel fieldPanel = new JPanel();
        fieldPanel.setOpaque(false);
        fieldPanel.setLayout(new BoxLayout(fieldPanel, BoxLayout.Y_AXIS));
        fieldPanel.setAlignmentX(Component.CENTER_ALIGNMENT);
        fieldPanel.setMaximumSize(new Dimension(FORM_WIDTH, 70));

        JLabel label = new JLabel(labelText);
        label.setFont(Fonts.LABEL);
        label.setForeground(Colors.TEXT);
        label.setAlignmentX(Component.LEFT_ALIGNMENT);

        field.setAlignmentX(Component.LEFT_ALIGNMENT);
        field.setMaximumSize(new Dimension(FORM_WIDTH, Dimensions.TEXTFIELD_HEIGHT));
        field.setPreferredSize(new Dimension(FORM_WIDTH, Dimensions.TEXTFIELD_HEIGHT));
        field.setMinimumSize(new Dimension(FORM_WIDTH, Dimensions.TEXTFIELD_HEIGHT));

        fieldPanel.add(label);
        fieldPanel.add(Box.createVerticalStrut(6));
        fieldPanel.add(field);

        container.add(fieldPanel);
        container.add(Box.createVerticalStrut(14));
    }

    /**
     * Background login logic (runs off the EDT). Authenticates against Supabase Auth,
     * links or provisions identities only after conflict checks, and never sets cloud_synced.
     */
    public static LoginResult performLogin(String username, String password,
                                           SupabaseAuthService authSvc, UserService userSvc) {
        try {
            String loginInput = username == null ? "" : username.strip();
            if (authSvc == null || !authSvc.isConfigured()) {
                return LoginResult.fail(LoginResult.Status.ERROR, UserErrors.SIGN_IN);
            }
            String emailToAuth = loginInput;
            if (!loginInput.contains("@")) {
                User alias = userSvc.findByUsername(loginInput);
                if (alias == null || alias.getEmail() == null || alias.getEmail().isBlank()) {
                    return LoginResult.fail(LoginResult.Status.INVALID_CREDENTIALS,
                            "Sign in with your registered email address.");
                }
                emailToAuth = alias.getEmail();
            }

            AuthResult cloudAuth = authSvc.signInWithPassword(emailToAuth, password);
            if (!cloudAuth.isSuccess()) {
                UserErrors.response("Sign-in", cloudAuth.getStatusCode());
                if (SupabaseAuthService.isEmailNotConfirmed(cloudAuth)) {
                    return new LoginResult(LoginResult.Status.EMAIL_NOT_CONFIRMED, null,
                            "Your email address has not been confirmed yet.", emailToAuth);
                }
                if (SupabaseAuthService.isNetworkError(cloudAuth) || cloudAuth.getStatusCode() >= 500) {
                    return LoginResult.fail(LoginResult.Status.NETWORK_ERROR,
                            UserErrors.CONNECTION);
                }
                if (cloudAuth.getStatusCode() == 429) {
                    return LoginResult.fail(LoginResult.Status.ERROR, "Too many sign-in attempts. Wait and try again.");
                }
                if (SupabaseAuthService.isInvalidCredentials(cloudAuth)) {
                    return LoginResult.fail(LoginResult.Status.INVALID_CREDENTIALS, "Invalid email address or password.");
                }
                return LoginResult.fail(LoginResult.Status.ERROR, UserErrors.SIGN_IN);
            }

            AuthSession session = cloudAuth.getSession();
            if (session == null || session.getUser() == null || session.getUser().getId() == null
                    || session.getUser().getId().isBlank() || session.getUser().getEmail() == null
                    || !emailToAuth.equalsIgnoreCase(session.getUser().getEmail())
                    || session.getAccessToken() == null || session.getAccessToken().isBlank()
                    || session.getRefreshToken() == null || session.getRefreshToken().isBlank()) {
                com.falcon.app.FailureLog.record("Sign-in session validation failed");
                return LoginResult.fail(LoginResult.Status.ERROR, UserErrors.SIGN_IN);
            }
            var identity = session.getUser();
            User profile = userSvc.resolveAuthenticatedProfile(identity.getId(), identity.getEmail(), identity.getUsername());
            if (profile == null || !SessionManager.createSession(profile.getId(), identity.getId(),
                    session.getAccessToken(), session.getRefreshToken())) {
                return LoginResult.fail(LoginResult.Status.ERROR,
                        "Couldn't save your sign-in. Try again.");
            }
            return LoginResult.success(profile);
        } catch (UserService.CloudProfileConflict e) {
            return LoginResult.fail(LoginResult.Status.CONFLICT, UserErrors.failed("Profile conflict", "Couldn't open this account. Contact support.", e));
        } catch (java.sql.SQLException e) {
            if (Boolean.getBoolean("falcon.auth.diagnostics")) {
                System.err.printf("[AUTH] %s local_profile_failed SQL code=%d%n", java.time.Instant.now(), e.getErrorCode());
            }
            return LoginResult.fail(LoginResult.Status.ERROR, UserErrors.failed("Sign-in profile", UserErrors.SIGN_IN, e));
        }
    }

    private void handleLogin() {
        if (!signInButton.isEnabled()) return;
        String username = usernameField.getText().trim();
        String password = passwordField.getPasswordText();

        if (username.isEmpty()) {
                JOptionPane.showMessageDialog(this, "Please enter your email or username.", "Validation Error", JOptionPane.ERROR_MESSAGE);
            focusComponent(usernameField);
            return;
        }

        if (password.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Please enter your password.", "Validation Error", JOptionPane.ERROR_MESSAGE);
            focusComponent(passwordField);
            return;
        }

        signInButton.setEnabled(false);
        signInButton.setText("Signing in...");

        new SwingWorker<LoginResult, Void>() {
            @Override
            protected LoginResult doInBackground() {
                return performLogin(username, password, getAuthService(), getUserService());
            }

            @Override
            protected void done() {
                signInButton.setEnabled(true);
                signInButton.setText("Sign In");

                try {
                    LoginResult result = get();
                    if (result != null && result.status == LoginResult.Status.SUCCESS && result.user != null) {
                        new com.falcon.ui.workspace.MainFrame(result.user).setVisible(true);
                        dispose();
                    } else {
                        String title = "Login Failed";
                        int msgType = JOptionPane.ERROR_MESSAGE;
                        if (result != null && result.status == LoginResult.Status.EMAIL_NOT_CONFIRMED) {
                            String emailForVerify = result.verificationEmail;
                            String verifyUsername = emailForVerify.split("@", 2)[0];

                            String[] options = {"Enter Code", "Resend Code", "Cancel"};
                            int choice = JOptionPane.showOptionDialog(
                                    LoginFrame.this,
                                    "Verify your email to sign in.",
                                    "Email Confirmation Required",
                                    JOptionPane.YES_NO_CANCEL_OPTION,
                                    JOptionPane.WARNING_MESSAGE,
                                    null,
                                    options,
                                    options[0]
                            );

                            if (choice == 0 || choice == 1) {
                                VerifyEmailFrame verification = new VerifyEmailFrame(
                                        verifyUsername, emailForVerify, null, getAuthService(), getUserService(), false);
                                verification.setVisible(true);
                                dispose();
                                if (choice == 1) verification.handleResend();
                                return;
                            }
                            JPasswordField inner = getInnerPasswordField(passwordField);
                            if (inner != null) inner.setText("");
                            focusComponent(passwordField);
                            return;
                        } else if (result != null && result.status == LoginResult.Status.NETWORK_ERROR) {
                            title = "Connection Error";
                        }
                        String message = (result != null && result.message != null) ? result.message : "Invalid username or password.";
                        JOptionPane.showMessageDialog(LoginFrame.this, message, title, msgType);
                        JPasswordField inner = getInnerPasswordField(passwordField);
                        if (inner != null) inner.setText("");
                        focusComponent(passwordField);
                    }
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(LoginFrame.this,
                            UserErrors.failed("Sign-in", UserErrors.SIGN_IN, ex),
                            "Login Error", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }
}
