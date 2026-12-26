package com.falcon.services;

import com.falcon.app.AppPaths;
import jakarta.mail.*;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Properties;

/**
 * Sends OTP verification emails via SMTP (e.g. Gmail SMTP).
 * Reads credentials from config/email.properties with automatic fallback to installation directory.
 */
public class EmailService {

    private final String smtpHost;
    private final String smtpPort;
    private final String username;
    private final String password;
    private final String fromAddress;

    public EmailService() throws IOException {
        this(resolveConfigFile());
    }

    public EmailService(String configPath) throws IOException {
        this(configPath != null && !configPath.isBlank() ? new File(configPath) : null);
    }

    public EmailService(File configFile) throws IOException {
        File fileToLoad = configFile;
        if (fileToLoad == null) {
            fileToLoad = resolveConfigFile();
        }

        if (fileToLoad == null || !fileToLoad.exists() || !fileToLoad.isFile()) {
            String path = fileToLoad != null ? fileToLoad.getAbsolutePath() : "config/email.properties";
            throw new IOException(
                    "Cannot find email configuration file: " + path
                            + "\nPlease verify that config/email.properties exists and contains valid SMTP credentials."
            );
        }

        Properties config = new Properties();
        try (FileInputStream fis = new FileInputStream(fileToLoad)) {
            config.load(fis);
        }

        this.smtpHost = config.getProperty("smtp.host", config.getProperty("mail.smtp.host", "smtp.gmail.com")).trim();
        this.smtpPort = config.getProperty("smtp.port", config.getProperty("mail.smtp.port", "587")).trim();

        String userVal = config.getProperty("smtp.username");
        if (userVal == null || userVal.isBlank()) {
            userVal = config.getProperty("email.sender");
        }
        if (userVal == null || userVal.isBlank()) {
            userVal = config.getProperty("mail.smtp.user");
        }
        this.username = userVal != null ? userVal.trim() : "";

        String passVal = config.getProperty("smtp.password");
        if (passVal == null || passVal.isBlank()) {
            passVal = config.getProperty("email.password");
        }
        if (passVal == null || passVal.isBlank()) {
            passVal = config.getProperty("mail.smtp.password");
        }
        this.password = passVal != null ? passVal.trim() : "";

        String fromVal = config.getProperty("smtp.from");
        if (fromVal == null || fromVal.isBlank()) {
            fromVal = config.getProperty("mail.smtp.from");
        }
        if (fromVal == null || fromVal.isBlank()) {
            fromVal = this.username;
        }
        this.fromAddress = fromVal.trim();

        if (username.isEmpty() || password.isEmpty()
                || username.startsWith("YOUR_") || password.startsWith("YOUR_")) {
            throw new IOException(
                    "Email credentials not configured in " + configFile.getAbsolutePath() + ".\n"
                            + "Please update config/email.properties with your Gmail App Password."
            );
        }
    }

    public EmailService(String smtpHost, String smtpPort, String username, String password, String fromAddress) {
        this.smtpHost = smtpHost != null ? smtpHost.trim() : "smtp.gmail.com";
        this.smtpPort = smtpPort != null ? smtpPort.trim() : "587";
        this.username = username != null ? username.trim() : "";
        this.password = password != null ? password.trim() : "";
        this.fromAddress = fromAddress != null ? fromAddress.trim() : this.username;
    }

    private static File resolveConfigFile() {
        // 1. Try AppPaths.getEmailConfigFile() (AppData in installed mode, relative in dev mode)
        String defaultPath = AppPaths.getEmailConfigFile();
        File f = new File(defaultPath);
        if (f.exists() && f.isFile()) {
            return f;
        }

        // 2. Try current working directory config/email.properties
        File cwdFile = new File("config/email.properties");
        if (cwdFile.exists() && cwdFile.isFile()) {
            return cwdFile;
        }

        // 3. Try installation directory
        Path installDir = AppPaths.getInstallationDirectory();
        if (installDir != null) {
            File installFile = installDir.resolve("config/email.properties").toFile();
            if (installFile.exists() && installFile.isFile()) {
                return installFile;
            }
        }

        return f;
    }

    /**
     * Sends a 6-digit OTP email to the specified recipient.
     * Sets explicit timeouts and modern TLS protocols.
     */
    public void sendOtp(String recipientEmail, String otpCode) throws MessagingException {
        if (recipientEmail == null || recipientEmail.isBlank()) {
            throw new IllegalArgumentException("Recipient email address cannot be empty.");
        }
        if (otpCode == null || otpCode.isBlank()) {
            throw new IllegalArgumentException("OTP code cannot be empty.");
        }

        Properties props = new Properties();
        props.put("mail.smtp.auth", "true");
        props.put("mail.smtp.starttls.enable", "true");
        props.put("mail.smtp.starttls.required", "true");
        props.put("mail.smtp.ssl.protocols", "TLSv1.2 TLSv1.3");
        props.put("mail.smtp.host", smtpHost);
        props.put("mail.smtp.port", smtpPort);

        // Bounded timeouts to prevent UI hangs on network or firewall delays
        props.put("mail.smtp.connectiontimeout", "10000"); // 10 seconds
        props.put("mail.smtp.timeout", "10000");           // 10 seconds
        props.put("mail.smtp.writetimeout", "10000");      // 10 seconds

        Session session = Session.getInstance(props, new Authenticator() {
            @Override
            protected PasswordAuthentication getPasswordAuthentication() {
                return new PasswordAuthentication(username, password);
            }
        });

        Message message = new MimeMessage(session);
        message.setFrom(new InternetAddress(fromAddress));
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(recipientEmail.trim()));
        message.setSubject("Falcon - Verify Your Email");
        message.setText(
                "Hello,\n\n"
                        + "Your Falcon verification code is:\n\n"
                        + "    " + otpCode.trim() + "\n\n"
                        + "This code is valid for 5 minutes.\n"
                        + "Do not share this code with anyone.\n\n"
                        + "\u2014 Falcon"
        );

        Transport.send(message);
    }

    /**
     * Translates SMTP and network exceptions into clear, actionable error messages
     * without exposing internal credentials.
     */
    public static String getFriendlyErrorMessage(Throwable t) {
        if (t == null) {
            return "Failed to send verification email: unknown error.";
        }

        String rawMsg = t.getMessage() != null ? t.getMessage() : t.toString();
        Throwable cause = t;
        while (cause.getCause() != null) {
            cause = cause.getCause();
            if (cause.getMessage() != null && !cause.getMessage().isBlank()) {
                rawMsg = cause.getMessage();
            }
        }

        String lower = rawMsg.toLowerCase();

        if (t instanceof AuthenticationFailedException || lower.contains("535") || lower.contains("authentication failed")) {
            return "SMTP authentication failed.\nPlease verify that your Gmail username and 16-character App Password are correctly set in config/email.properties.";
        }

        if (lower.contains("credentials not configured") || lower.contains("cannot find email configuration")) {
            return rawMsg;
        }

        if (lower.contains("connection timed out") || lower.contains("connect timed out") || lower.contains("connection refused") || lower.contains("unknownhost")) {
            return "Unable to connect to the email server (smtp.gmail.com:587).\nPlease check your internet connection and ensure port 587 is not blocked by a firewall.";
        }

        return "Failed to send verification email: " + rawMsg;
    }

    public String getSmtpHost() {
        return smtpHost;
    }

    public String getSmtpPort() {
        return smtpPort;
    }

    public String getUsername() {
        return username;
    }

    public String getFromAddress() {
        return fromAddress;
    }
}
