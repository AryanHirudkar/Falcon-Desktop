package com.falcon.test;

import com.falcon.services.EmailService;
import com.falcon.services.OtpService;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.MessagingException;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Automated regression test suite for Issue 1 (Email OTP Validation).
 * Verifies:
 * 1. OtpService generates valid 6-digit numeric strings.
 * 2. Case-insensitive email matching on OTP verification.
 * 3. Correct OTP verifies successfully.
 * 4. Incorrect OTP is rejected.
 * 5. Wrong email address is rejected.
 * 6. Invalidation clears active OTP.
 * 7. Expiration behavior.
 * 8. EmailService rejects missing or placeholder credentials.
 * 9. EmailService friendly error message mapping.
 */
public class TestEmailAndOtpValidation {

    private static int checksPassed = 0;

    private static void check(String description, boolean condition) {
        if (!condition) {
            System.err.println("  [FAIL] " + description);
            throw new AssertionError("Test assertion failed: " + description);
        }
        System.out.println("  [PASS] " + description);
        checksPassed++;
    }

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("TEST SUITE: TestEmailAndOtpValidation (Issue 1 OTP Generation & Verification)");
        System.out.println("================================================================================");

        try {
            testOtpGenerationAndVerification();
            testOtpExpiryAndInvalidation();
            testEmailServiceCredentialValidation();
            testEmailServiceErrorMessageFormatting();

            System.out.println("================================================================================");
            System.out.println("All Email & OTP tests PASSED successfully (" + checksPassed + " assertions verified)");
            System.out.println("================================================================================");
        } catch (Exception e) {
            System.err.println("FAILED with exception: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void testOtpGenerationAndVerification() {
        System.out.println("\n--- Test 1: OTP Generation and Verification ---");

        OtpService svc = new OtpService();
        String email = "fixture-1ab4ad8db323@example.invalid";
        String otp = svc.generateOtp(email);

        check("OTP is not null", otp != null);
        check("OTP is 6 characters long", otp.length() == 6);
        check("OTP contains only digits", otp.matches("^[0-9]{6}$"));
        check("Current email is stored lowercase", "fixture-1ab4ad8db323@example.invalid".equals(svc.getCurrentEmail()));
        check("Remaining seconds is between 1 and 300", svc.getRemainingSeconds() > 0 && svc.getRemainingSeconds() <= 300);
        check("isExpired is false immediately after generation", !svc.isExpired());

        // Incorrect OTP must fail
        check("Incorrect OTP rejected", !svc.verifyOtp(email, "000000".equals(otp) ? "111111" : "000000"));

        // Wrong email must fail
        check("Wrong email rejected with correct OTP", !svc.verifyOtp("fixture-0f8b75fb5a42@example.invalid", otp));

        // Correct OTP with case insensitivity must succeed
        check("Exact match verifies successfully", svc.verifyOtp("fixture-1ab4ad8db323@example.invalid", otp));
        check("Case-insensitive email verifies successfully", svc.verifyOtp("fixture-1ab4ad8db323@example.invalid", otp));
    }

    private static void testOtpExpiryAndInvalidation() {
        System.out.println("\n--- Test 2: Invalidation and Fresh Generation ---");

        OtpService svc = new OtpService();
        String email = "test@example.com";
        String firstOtp = svc.generateOtp(email);
        check("First OTP generated", firstOtp != null);

        // Invalidate
        svc.invalidate();
        check("Verification fails after invalidate()", !svc.verifyOtp(email, firstOtp));
        check("Current email cleared after invalidate()", svc.getCurrentEmail() == null);
        check("isExpired is true after invalidate()", svc.isExpired());
        check("Remaining seconds is 0 after invalidate()", svc.getRemainingSeconds() == 0);

        // Generating a new OTP replaces previous
        String secondOtp = svc.generateOtp(email);
        check("Second OTP generated", secondOtp != null);
        check("Old OTP is rejected against new session", !svc.verifyOtp(email, firstOtp) || firstOtp.equals(secondOtp));
        check("New OTP verifies successfully", svc.verifyOtp(email, secondOtp));
    }

    private static void testEmailServiceCredentialValidation() throws IOException {
        System.out.println("\n--- Test 3: EmailService Credential and Configuration Validation ---");

        Path tempDir = Files.createTempDirectory("falcon_test_email_");
        try {
            // Test missing file
            boolean threwMissing = false;
            try {
                new EmailService(tempDir.resolve("non_existent.properties").toString());
            } catch (IOException e) {
                threwMissing = true;
                check("Error message mentions cannot find configuration file",
                        e.getMessage().contains("Cannot find email configuration"));
            }
            check("Missing config throws IOException", threwMissing);

            // Test placeholder credentials
            Path placeholderFile = tempDir.resolve("placeholder.properties");
            Files.writeString(placeholderFile, """
                    smtp.host=smtp.gmail.com
                    smtp.port=587
                    smtp.username=fixture-731e5272cb85@example.invalid
                    smtp.password=YOUR_GMAIL_APP_PASSWORD
                    """);

            boolean threwPlaceholder = false;
            try {
                new EmailService(placeholderFile.toString());
            } catch (IOException e) {
                threwPlaceholder = true;
                check("Error message informs user about placeholder credentials",
                        e.getMessage().contains("Email credentials not configured"));
            }
            check("Placeholder credentials throw IOException", threwPlaceholder);

            // Test empty credentials
            Path emptyFile = tempDir.resolve("empty.properties");
            Files.writeString(emptyFile, """
                    smtp.host=smtp.gmail.com
                    smtp.port=587
                    smtp.username=
                    smtp.password=
                    """);

            boolean threwEmpty = false;
            try {
                new EmailService(emptyFile.toString());
            } catch (IOException e) {
                threwEmpty = true;
            }
            check("Empty credentials throw IOException", threwEmpty);

        } finally {
            try {
                Files.walk(tempDir)
                        .map(Path::toFile)
                        .forEach(File::delete);
            } catch (Exception ignored) {}
        }
    }

    private static void testEmailServiceErrorMessageFormatting() {
        System.out.println("\n--- Test 4: Friendly SMTP Error Translation ---");

        // Auth failed exception
        AuthenticationFailedException authEx = new AuthenticationFailedException("535-5.7.8 Username and Password not accepted");
        String authMsg = EmailService.getFriendlyErrorMessage(authEx);
        check("Auth failure translated to clear App Password instruction",
                authMsg.contains("SMTP authentication failed") && authMsg.contains("App Password"));

        // Connection timeout
        MessagingException netEx = new MessagingException("Connect timed out to smtp.gmail.com");
        String netMsg = EmailService.getFriendlyErrorMessage(netEx);
        check("Network timeout translated to connectivity check",
                netMsg.contains("Unable to connect to the email server") && netMsg.contains("587"));

        // Generic error
        RuntimeException generic = new RuntimeException("Unexpected mail server reset");
        String genericMsg = EmailService.getFriendlyErrorMessage(generic);
        check("Generic error preserves original message safely",
                genericMsg.contains("Unexpected mail server reset"));
    }
}
