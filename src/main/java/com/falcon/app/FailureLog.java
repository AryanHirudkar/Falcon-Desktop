package com.falcon.app;

import java.sql.SQLException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ExecutionException;
import java.util.logging.FileHandler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.SimpleFormatter;

public final class FailureLog {
    private static final class Output {
        private static final FileHandler FILE = open();

        private static FileHandler open() {
            try {
                Path directory = Files.createDirectories(Path.of(AppPaths.getLogsDir()));
                FileHandler handler = new FileHandler(directory.resolve("falcon-errors-%g.log").toString(), 512 * 1024, 3, true);
                handler.setFormatter(new SimpleFormatter());
                return handler;
            } catch (IOException | SecurityException error) {
                System.err.println("[FALCON] Could not open the diagnostic log: " + error.getClass().getSimpleName());
                return null;
            }
        }
    }

    private FailureLog() {}

    /** Receives application-authored diagnostic context, never external text. */
    public static void record(String message) {
        System.err.println("[FALCON] " + message);
        if (Output.FILE != null) Output.FILE.publish(new LogRecord(Level.WARNING, message));
    }

    /** Records diagnostic context without exception text, request data or arbitrary server values. */
    public static void exception(String operation, Throwable error) {
        Throwable cause = error instanceof ExecutionException && error.getCause() != null ? error.getCause() : error;
        if (cause == null) return;
        StringBuilder details = new StringBuilder(operation).append(" failed: ").append(cause.getClass().getName());
        if (cause instanceof SQLException sql) {
            details.append("\n  SQL vendor code=").append(sql.getErrorCode());
        }
        for (StackTraceElement frame : cause.getStackTrace()) {
            if (frame.getClassName().startsWith("com.falcon.")) details.append("\n  at ").append(frame);
        }
        record(details.toString());
    }
}
