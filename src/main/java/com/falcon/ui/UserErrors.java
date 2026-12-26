package com.falcon.ui;

import com.falcon.services.BackupService.RemoveFailureStage;
import com.falcon.services.BackupService.RestoreFailureStage;

import com.falcon.app.FailureLog;

/** User copy and diagnostics for failures crossing into the desktop UI. */
public final class UserErrors {
    public static final String ACCOUNT_EXISTS = "Account already exists.";
    public static final String CONNECTION = "Can't reach Falcon Cloud. Check your connection and try again.";
    public static final String SIGN_IN = "Couldn't sign in. Try again.";
    public static final String SIGN_UP = "Couldn't create your account. Try again.";
    public static final String VERIFY = "Couldn't verify your account. Try again.";
    public static final String DOWNLOAD = "Couldn't download the file. Check your connection and try again.";
    public static final String PREVIEW = "Couldn't open this file. Check your connection and try again.";
    public static final String SHARE = "Couldn't create the share. Check the item and try again.";
    public static final String REMOVE_SHARE = "Couldn't remove the share. Try again.";
    public static final String CHECKPOINT_LIMIT = "Checkpoint limit reached. Remove a checkpoint or upgrade to Premium.";

    private UserErrors() {}

    public static String failed(String operation, String message, Throwable error) {
        FailureLog.exception(operation, error);
        return message;
    }

    public static void response(String operation, int status) {
        FailureLog.record(operation + " failed (HTTP " + status + ")");
    }

    public static String restore(RestoreFailureStage stage) {
        return switch (stage) {
            case NO_SOURCE_AVAILABLE, LOCAL_FILE_MISSING -> "This backup is unavailable. Choose another version.";
            case INTEGRITY_CHECK_FAILED -> "This backup did not pass its integrity check. Choose another version.";
            case CLOUD_DOWNLOAD_FAILED -> "Couldn't download the backup. Check your connection and try again.";
            case INVALID_ORIGINAL_PATH -> "The original folder is unavailable. Check the folder and try again.";
            case PRESERVATION_FAILED, FILE_WRITE_FAILED -> "Couldn't save the restored file. Check permissions and disk space.";
            case null -> "Couldn't restore the backup. Try again.";
        };
    }

    public static String removeVersion(RemoveFailureStage stage) {
        return switch (stage) {
            case ACTIVE_VERSION -> "Switch to another version before removing this one.";
            case LAST_RECOVERABLE_VERSION -> "The last recoverable version can't be removed.";
            case PINNED_VERSION -> "Unpin this version before removing it.";
            case UNAUTHORIZED -> "You can only remove your own backups.";
            case CLOUD_DELETE_FAILED -> "Couldn't remove the cloud backup. Try again when the transfer finishes.";
            case LOCAL_FILE_MISSING, DATABASE_ERROR -> "Couldn't remove the version. Try again.";
            case null -> "Couldn't remove the version. Try again.";
        };
    }

    public static String payment(String code, int status) {
        if (status == 429) return "Too many requests. Wait and try again.";
        return switch (code) {
            case "DUPLICATE_UTR" -> "This transaction reference is already in use.";
            case "INVALID_UTR" -> "Enter the 12-digit transaction reference.";
            case "ALREADY_PENDING" -> "Your payment is already awaiting verification.";
            case "ALREADY_PREMIUM" -> "You already have Premium.";
            case "NOT_AUTHENTICATED" -> "Sign in again before submitting your payment.";
            case "NETWORK_ERROR" -> CONNECTION;
            case null, default -> "Couldn't submit your payment. Check its status before trying again.";
        };
    }
}
