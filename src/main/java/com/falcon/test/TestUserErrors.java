package com.falcon.test;

import com.falcon.app.AppPaths;
import com.falcon.database.DatabaseManager;
import com.falcon.services.ActivityService;
import com.falcon.services.BackupService.RemoveFailureStage;
import com.falcon.services.BackupService.RestoreFailureStage;
import com.falcon.services.NotificationService;
import com.falcon.services.PaymentService;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.net.GuardedTransport;
import com.falcon.ui.UserErrors;

import javax.swing.JOptionPane;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.concurrent.ExecutionException;

public final class TestUserErrors {
    public static void main(String[] args) throws Exception {
        if (System.getProperty("falcon.data.dir") == null) {
            System.setProperty("falcon.data.dir", Files.createTempDirectory("falcon-error-regression-").toString());
        }
        verifyMessagesAndLogs();
        verifySavedBackupMessages();
        verifyUnconfiguredPayment();
        System.out.println("User-facing error mappings, saved alerts and secret-free diagnostics passed.");
    }

    private static void verifyMessagesAndLogs() throws Exception {
        expect("Account already exists.", UserErrors.ACCOUNT_EXISTS);
        expect("This transaction reference is already in use.", UserErrors.payment("DUPLICATE_UTR", 409));
        expect("Enter the 12-digit transaction reference.", UserErrors.payment("INVALID_UTR", 400));
        expect("Your payment is already awaiting verification.", UserErrors.payment("ALREADY_PENDING", 409));
        expect("You already have Premium.", UserErrors.payment("ALREADY_PREMIUM", 409));
        expect("Sign in again before submitting your payment.", UserErrors.payment("NOT_AUTHENTICATED", 401));
        expect(UserErrors.CONNECTION, UserErrors.payment("NETWORK_ERROR", 0));
        expect("Too many requests. Wait and try again.", UserErrors.payment(null, 429));
        expect(UserErrors.payment(null, 500), UserErrors.payment("PRIVATE_SERVER_TEXT", 500));
        expect("This backup is unavailable. Choose another version.", UserErrors.restore(RestoreFailureStage.NO_SOURCE_AVAILABLE));
        expect("Couldn't save the restored file. Check permissions and disk space.", UserErrors.restore(RestoreFailureStage.FILE_WRITE_FAILED));
        expect("This backup did not pass its integrity check. Choose another version.", UserErrors.restore(RestoreFailureStage.INTEGRITY_CHECK_FAILED));
        expect("Switch to another version before removing this one.", UserErrors.removeVersion(RemoveFailureStage.ACTIVE_VERSION));
        expect("Unpin this version before removing it.", UserErrors.removeVersion(RemoveFailureStage.PINNED_VERSION));
        expect("You can only remove your own backups.", UserErrors.removeVersion(RemoveFailureStage.UNAUTHORIZED));

        ByteArrayOutputStream logs = new ByteArrayOutputStream();
        PrintStream previous = System.err;
        try (PrintStream capture = new PrintStream(logs, true, StandardCharsets.UTF_8)) {
            System.setErr(capture);
            var error = new SQLException("private password, OTP or token", "23000", 19);
            String message = UserErrors.failed("Download test", UserErrors.DOWNLOAD, new ExecutionException(error));
            JOptionPane dialog = new JOptionPane(message, JOptionPane.ERROR_MESSAGE);
            expect(UserErrors.DOWNLOAD, (String) dialog.getMessage());
            UserErrors.response("Payment test", 429);
        } finally {
            System.setErr(previous);
        }
        String diagnostic = logs.toString(StandardCharsets.UTF_8);
        if (!diagnostic.contains("java.sql.SQLException") || !diagnostic.contains("vendor code=19")
                || !diagnostic.contains("TestUserErrors.main") || !diagnostic.contains("HTTP 429")
                || diagnostic.contains("private password, OTP or token")) {
            throw new AssertionError("Diagnostics did not preserve safe context or exposed private text.");
        }
        String persisted = Files.readString(Path.of(AppPaths.getLogsDir(), "falcon-errors-0.log"));
        if (!persisted.contains("vendor code=19") || !persisted.contains("HTTP 429")
                || persisted.contains("private password, OTP or token")) {
            throw new AssertionError("The internal log did not preserve safe diagnostics.");
        }
    }

    private static void expect(String expected, String actual) {
        if (!expected.equals(actual)) throw new AssertionError("Unexpected user message: " + actual);
    }

    private static void verifySavedBackupMessages() throws Exception {
        try (var env = IsolatedTestEnv.create()) {
            int user = env.createUser("error_fixture", "error-fixture@example.invalid");
            var activities = new ActivityService();
            String expected = "Couldn't back up the file. Check your connection and try again.";
            activities.recordActivity(user, "UPLOAD_FAILED", "Backup upload failed", "HTTP 500: private response");
            expect(expected, activities.getActivitiesForUser(user).getFirst().getDetails());
            var notifications = new NotificationService();
            expect(expected, notifications.getAllNotifications(user).getFirst().getMessage());
            try (var conn = DatabaseManager.getConnection(); var update = conn.createStatement()) {
                update.executeUpdate("UPDATE activity_log SET details = 'Legacy raw cloud response'");
                update.executeUpdate("UPDATE notifications SET message = 'Legacy raw cloud response'");
            }
            expect(expected, activities.getActivitiesForUser(user).getFirst().getDetails());
            expect(expected, notifications.getAllNotifications(user).getFirst().getMessage());
        }
    }

    private static void verifyUnconfiguredPayment() throws Exception {
        try (var env = IsolatedTestEnv.create()) {
            int user = env.createUser("payment_fixture", "payment-fixture@example.invalid");
            RegressionCloudFixture.signIn(env, user);
            var transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
                @Override
                public <T> java.net.http.HttpResponse<T> send(java.net.http.HttpRequest request,
                                                              java.net.http.HttpResponse.BodyHandler<T> handler) {
                    throw new AssertionError("An unconfigured payment must not attempt a request");
                }
            });
            var payment = new PaymentService(transport, null, null, new SupabaseAuthService(), null);
            expect("NOT_CONFIGURED", payment.syncPaymentStatus(user).errorCode());
            expect("NOT_CONFIGURED", payment.submitPaymentRequest("000000000000").errorCode());
        } finally {
            com.falcon.services.SessionManager.resetToDefaultSessionFile();
        }
    }
}
