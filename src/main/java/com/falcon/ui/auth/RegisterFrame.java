package com.falcon.ui.auth;

import com.falcon.ui.UserErrors;

import com.falcon.components.buttons.FalconButton;
import com.falcon.components.containers.FalconBackgroundPanel;
import com.falcon.components.inputs.FalconPasswordField;
import com.falcon.components.inputs.FalconTextField;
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
import javax.swing.text.AttributeSet;
import javax.swing.text.BadLocationException;
import javax.swing.text.DocumentFilter;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.SupabaseAuthService.AuthResult;
import com.falcon.services.UserService;

public class RegisterFrame extends BaseFrame {

    public static final int MIN_PASSWORD_LENGTH = 6;
    public static final int MAX_PASSWORD_LENGTH = 12;
    private static final int FORM_WIDTH = 380;

    private FalconTextField usernameField;
    private FalconTextField emailField;
    private FalconPasswordField passwordField;
    private FalconButton createAccountButton;
    private JLabel backLabel;
    private JLabel signInLabel;
    private SupabaseAuthService authService;
    private UserService userService;

    public void setAuthService(SupabaseAuthService authService) {
        this.authService = authService;
    }

    public void setUserService(UserService userService) {
        this.userService = userService;
    }

    public SupabaseAuthService getAuthService() {
        if (authService == null) {
            authService = new SupabaseAuthService();
        }
        return authService;
    }

    public RegisterFrame() {
        super("Falcon");
        setSize(620, 740);
        setLocationRelativeTo(null);
        initialize();
    }

    public RegisterFrame(UserService userService, SupabaseAuthService authService) {
        this();
        this.userService = userService;
        this.authService = authService;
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
        centerPanel.setBorder(new EmptyBorder(10, 40, 20, 40));

        // Logo
        JLabel logoLabel = new JLabel(new FlatSVGIcon(getClass().getResource("/images/falcon_logo.svg")).derive(72, 72));
        logoLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(logoLabel);
        centerPanel.add(Box.createVerticalStrut(14));

        // Heading
        JLabel headingLabel = new JLabel("Create Your Account");
        headingLabel.setFont(Fonts.TITLE);
        headingLabel.setForeground(Colors.TEXT);
        headingLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(headingLabel);
        centerPanel.add(Box.createVerticalStrut(6));

        // Subtitle
        JLabel subtitleLabel = new JLabel("Fill in the details below to get started.");
        subtitleLabel.setFont(Fonts.BODY);
        subtitleLabel.setForeground(Colors.SUBTEXT);
        subtitleLabel.setAlignmentX(Component.CENTER_ALIGNMENT);
        centerPanel.add(subtitleLabel);
        centerPanel.add(Box.createVerticalStrut(24));

        // Form fields
        addFormField(centerPanel, "Username", usernameField = new FalconTextField("Enter your username", FalconIcons.person(Colors.SUBTEXT, 17)));
        addFormField(centerPanel, "Email Address", emailField = new FalconTextField("Enter your email address", FalconIcons.email(Colors.SUBTEXT, 17)));
        addFormField(centerPanel, "Password", passwordField = new FalconPasswordField("Enter your password (6\u201312 chars)"));

        centerPanel.add(Box.createVerticalStrut(18));

        createAccountButton = new FalconButton("Create Account");
        createAccountButton.setFont(Fonts.BUTTON);
        createAccountButton.setAlignmentX(Component.CENTER_ALIGNMENT);
        createAccountButton.setMaximumSize(new Dimension(FORM_WIDTH, 42));
        createAccountButton.setPreferredSize(new Dimension(FORM_WIDTH, 42));
        createAccountButton.setMinimumSize(new Dimension(FORM_WIDTH, 42));
        createAccountButton.addActionListener(e -> handleRegistration());
        centerPanel.add(createAccountButton);

        centerPanel.add(Box.createVerticalStrut(16));

        // Bottom Sign In Navigation
        JPanel bottomPanel = new JPanel();
        bottomPanel.setOpaque(false);
        bottomPanel.setLayout(new FlowLayout(FlowLayout.CENTER, 4, 0));

        JLabel alreadyLabel = new JLabel("Already have an account?");
        alreadyLabel.setFont(Fonts.SMALL);
        alreadyLabel.setForeground(Colors.SUBTEXT);

        signInLabel = new JLabel("Sign In");
        signInLabel.setFont(Fonts.LABEL);
        signInLabel.setForeground(Colors.PRIMARY);
        signInLabel.setCursor(new Cursor(Cursor.HAND_CURSOR));
        signInLabel.addMouseListener(new MouseAdapter() {
            @Override
            public void mouseClicked(MouseEvent e) {
                new LoginFrame().setVisible(true);
                dispose();
            }
        });

        bottomPanel.add(alreadyLabel);
        bottomPanel.add(signInLabel);

        centerPanel.add(bottomPanel);

        background.add(topPanel, BorderLayout.NORTH);
        background.add(centerPanel, BorderLayout.CENTER);

        setContentPane(background);

        setupEnterNavigation();
        setupFilters();
    }

    private void setupEnterNavigation() {
        usernameField.addActionListener(e -> focusComponent(emailField));
        emailField.addActionListener(e -> focusComponent(passwordField));

        JPasswordField innerPassword = getInnerPasswordField(passwordField);
        if (innerPassword != null) {
            innerPassword.addActionListener(e -> handleRegistration());
        }
    }

    private void setupFilters() {
        usernameField.setDocumentFilter(new DocumentFilter() {
            @Override
            public void insertString(FilterBypass fb, int offset, String string, AttributeSet attr) throws BadLocationException {
                if (string != null && string.matches("^[A-Za-z0-9_]+$")) {
                    super.insertString(fb, offset, string, attr);
                }
            }

            @Override
            public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs) throws BadLocationException {
                if (text != null && text.matches("^[A-Za-z0-9_]*$")) {
                    super.replace(fb, offset, length, text, attrs);
                }
            }
        });

        DocumentFilter passwordFilter = new DocumentFilter() {
            @Override
            public void insertString(FilterBypass fb, int offset, String string, AttributeSet attr) throws BadLocationException {
                if (string != null && string.matches("^[A-Za-z0-9@]+$") && (fb.getDocument().getLength() + string.length() <= MAX_PASSWORD_LENGTH)) {
                    super.insertString(fb, offset, string, attr);
                }
            }

            @Override
            public void replace(FilterBypass fb, int offset, int length, String text, AttributeSet attrs) throws BadLocationException {
                if (text != null && text.matches("^[A-Za-z0-9@]*$") && (fb.getDocument().getLength() - length + text.length() <= MAX_PASSWORD_LENGTH)) {
                    super.replace(fb, offset, length, text, attrs);
                }
            }
        };

        passwordField.setDocumentFilter(passwordFilter);
    }

    private JPasswordField getInnerPasswordField(FalconPasswordField field) {
        for (Component c : field.getComponents()) {
            if (c instanceof JPasswordField) {
                return (JPasswordField) c;
            }
        }
        return null;
    }

    public static boolean isValidRegistrationPassword(String password) {
        return password != null
            && password.length() >= MIN_PASSWORD_LENGTH
            && password.length() <= MAX_PASSWORD_LENGTH
            && password.matches("^[A-Za-z0-9@]+$");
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
        container.add(Box.createVerticalStrut(12));
    }

    private void handleRegistration() {
        String username = usernameField.getText();
        String email = emailField.getText();
        String password = passwordField.getPasswordText();

        if (username.isEmpty() || !username.matches("^[A-Za-z0-9_]+$") || Character.isDigit(username.charAt(0))) {
            JOptionPane.showMessageDialog(this, "Enter a valid username", "Validation Error", JOptionPane.ERROR_MESSAGE);
            focusComponent(usernameField);
            return;
        }

        if (email.isEmpty() || !email.matches("^[A-Za-z][A-Za-z0-9]*@gmail\\.com$")) {
            JOptionPane.showMessageDialog(this, "Enter a valid email address.", "Validation Error", JOptionPane.ERROR_MESSAGE);
            focusComponent(emailField);
            return;
        }

        if (!isValidRegistrationPassword(password)) {
            JOptionPane.showMessageDialog(this, "Password must be 6\u201312 characters.", "Validation Error", JOptionPane.ERROR_MESSAGE);
            focusComponent(passwordField);
            return;
        }

        createAccountButton.setPreserveForegroundWhenDisabled(true);
        createAccountButton.setEnabled(false);
        createAccountButton.setText("Sending verification code...");

        new SwingWorker<Boolean, Void>() {
            private Exception error;
            private boolean duplicateUser = false;
            private String cloudError = null;
            private String cloudUid = null;

            @Override
            protected Boolean doInBackground() {
                try {
                    UserService uService = userService != null ? userService : new UserService();
                    if (uService.userExists(username, email)) {
                        duplicateUser = true;
                        return false;
                    }

                    SupabaseAuthService aService = getAuthService();
                    if (aService == null || !aService.isConfigured()) {
                        cloudError = UserErrors.SIGN_UP;
                        return false;
                    }
                    AuthResult res = aService.signUp(email, password, username);
                    if (!res.isSuccess()) {
                        UserErrors.response("Registration", res.getStatusCode());
                        if (SupabaseAuthService.isUserAlreadyExists(res)) {
                            duplicateUser = true;
                            return false;
                        } else if (SupabaseAuthService.isNetworkError(res)) {
                            cloudError = UserErrors.CONNECTION;
                            return false;
                        } else {
                            cloudError = res.getStatusCode() == 429
                                    ? "Too many email requests. Wait before trying again."
                                    : UserErrors.SIGN_UP;
                            return false;
                        }
                    }
                    if (res.getSession() != null && res.getSession().getUser() != null) {
                        cloudUid = res.getSession().getUser().getId();
                    }
                    return true;
                } catch (Exception ex) {
                    this.error = ex;
                    return false;
                }
            }

            @Override
            protected void done() {
                createAccountButton.setPreserveForegroundWhenDisabled(false);
                createAccountButton.setEnabled(true);
                createAccountButton.setText("Create Account");

                try {
                    if (get()) {
                        UserService uService = userService != null ? userService : new UserService();
                        SupabaseAuthService aService = getAuthService();
                        new VerifyEmailFrame(username, email, cloudUid, aService, uService).setVisible(true);
                        dispose();
                    } else if (duplicateUser) {
                        JOptionPane.showMessageDialog(RegisterFrame.this,
                                UserErrors.ACCOUNT_EXISTS, "Registration Failed", JOptionPane.ERROR_MESSAGE);
                    } else if (cloudError != null) {
                        JOptionPane.showMessageDialog(RegisterFrame.this,
                                cloudError, "Registration Error", JOptionPane.ERROR_MESSAGE);
                    } else {
                        JOptionPane.showMessageDialog(RegisterFrame.this,
                                UserErrors.failed("Registration", UserErrors.SIGN_UP, error),
                                "Registration Error", JOptionPane.ERROR_MESSAGE);
                    }
                } catch (Exception ex) {
                    JOptionPane.showMessageDialog(RegisterFrame.this,
                            UserErrors.failed("Registration", UserErrors.SIGN_UP, ex),
                            "Registration Error", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }
}
