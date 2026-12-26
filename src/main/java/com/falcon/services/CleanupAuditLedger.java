package com.falcon.services;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Durable, append-only cleanup audit ledger for Falcon data cleanup.
 * 
 * Safety invariants:
 * 1. DURABLE FLUSHES: Every entry is flushed and synced to physical storage via FileChannel.force(true).
 * 2. SAFE JSON SERIALIZATION: All fields are escaped to prevent JSON injection or parsing corruption.
 * 3. VALIDATED STATE TRANSITIONS: Enforces strict state-machine rules:
 *      PENDING -> CONFIRMED_DELETED
 *      PENDING -> ALREADY_ABSENT
 *      PENDING -> FAILED
 *      FAILED  -> PENDING (retry)
 *      CONFIRMED_DELETED / ALREADY_ABSENT -> PENDING (discrepancy re-check / retry)
 *    Direct terminal-to-terminal or illegal jumps (e.g. FAILED -> CONFIRMED_DELETED without PENDING) are prohibited.
 * 4. TRUNCATION RECOVERY: Gracefully discards trailing partial/corrupted records caused by abrupt power loss.
 * 5. SAFE RECONCILIATION: Resumed runs verify live cloud absence via non-mutating probes rather than
 *    blindly assuming deletion succeeded solely because a ledger entry exists.
 */
public class CleanupAuditLedger {

    public enum EntryStatus {
        PENDING,
        CONFIRMED_DELETED,
        ALREADY_ABSENT,
        FAILED
    }

    public static final class LedgerEntry {
        private final String timestamp;
        private final String target;
        private final EntryStatus status;
        private final int httpStatus;
        private final String note;

        public LedgerEntry(String timestamp, String target, EntryStatus status, int httpStatus, String note) {
            this.timestamp = timestamp;
            this.target = target;
            this.status = status;
            this.httpStatus = httpStatus;
            this.note = note != null ? note : "";
        }

        public String getTimestamp() { return timestamp; }
        public String getTarget() { return target; }
        public EntryStatus getStatus() { return status; }
        public int getHttpStatus() { return httpStatus; }
        public String getNote() { return note; }

        @Override
        public String toString() {
            return String.format("[%s] %s -> %s (HTTP %d): %s", timestamp, target, status, httpStatus, note);
        }
    }

    private final Path ledgerPath;
    private final Map<String, EntryStatus> currentStates = new LinkedHashMap<>();

    public CleanupAuditLedger(Path ledgerPath) {
        if (ledgerPath == null) {
            throw new IllegalArgumentException("Ledger path cannot be null");
        }
        this.ledgerPath = ledgerPath;
    }

    public Path getLedgerPath() {
        return ledgerPath;
    }

    /**
     * Validates whether transition from 'from' to 'to' is permitted.
     */
    public static boolean isValidTransition(EntryStatus from, EntryStatus to) {
        if (to == null) return false;
        if (from == null) {
            return to == EntryStatus.PENDING || to == EntryStatus.ALREADY_ABSENT;
        }
        switch (from) {
            case PENDING:
                return to == EntryStatus.CONFIRMED_DELETED
                    || to == EntryStatus.ALREADY_ABSENT
                    || to == EntryStatus.FAILED;
            case FAILED:
                return to == EntryStatus.PENDING; // retry allowed
            case CONFIRMED_DELETED:
            case ALREADY_ABSENT:
                return to == EntryStatus.PENDING; // allowed if live discrepancy requires re-deletion attempt
            default:
                return false;
        }
    }

    /**
     * Appends an entry with durable fsync to physical storage.
     */
    public synchronized void recordEntry(String target, EntryStatus status, int httpStatus, String note) throws IOException {
        if (target == null || target.isBlank()) {
            throw new IllegalArgumentException("Target path cannot be null or blank");
        }
        if (status == null) {
            throw new IllegalArgumentException("Status cannot be null");
        }

        EntryStatus current = currentStates.get(target);
        if (!isValidTransition(current, status)) {
            throw new IllegalStateException("ILLEGAL LEDGER TRANSITION for target '" + target 
                    + "': " + current + " -> " + status);
        }

        if (ledgerPath.getParent() != null) {
            Files.createDirectories(ledgerPath.getParent());
        }

        String timestamp = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        String json = serializeEntry(timestamp, target, status, httpStatus, note);

        // Append and force sync to disk
        try (FileOutputStream fos = new FileOutputStream(ledgerPath.toFile(), true);
             FileChannel channel = fos.getChannel()) {
            byte[] bytes = (json + "\n").getBytes(StandardCharsets.UTF_8);
            fos.write(bytes);
            fos.flush();
            channel.force(true); // fsync to physical media
        }

        currentStates.put(target, status);
    }

    /**
     * Helper to record PENDING before dispatching delete request.
     */
    public synchronized void recordPending(String target, String note) throws IOException {
        recordEntry(target, EntryStatus.PENDING, 0, note);
    }

    /**
     * Helper to record CONFIRMED_DELETED after delete is verified.
     */
    public synchronized void recordConfirmedDeleted(String target, int httpStatus, String note) throws IOException {
        recordEntry(target, EntryStatus.CONFIRMED_DELETED, httpStatus, note);
    }

    /**
     * Helper to record ALREADY_ABSENT if probe confirmed absence prior to delete.
     */
    public synchronized void recordAlreadyAbsent(String target, int httpStatus, String note) throws IOException {
        recordEntry(target, EntryStatus.ALREADY_ABSENT, httpStatus, note);
    }

    /**
     * Helper to record FAILED on error or timeout.
     */
    public synchronized void recordFailed(String target, int httpStatus, String note) throws IOException {
        recordEntry(target, EntryStatus.FAILED, httpStatus, note);
    }

    public synchronized EntryStatus getLatestStatus(String target) {
        return currentStates.get(target);
    }

    /**
     * Loads the durable ledger from disk with graceful recovery from a truncated/corrupted final line.
     */
    public synchronized Map<String, LedgerEntry> loadDurableState() throws IOException {
        Map<String, LedgerEntry> entries = new LinkedHashMap<>();
        currentStates.clear();

        if (!Files.exists(ledgerPath)) {
            return entries;
        }

        List<String> lines = Files.readAllLines(ledgerPath, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) continue;

            LedgerEntry entry = parseEntry(line);
            if (entry == null) {
                // If it is the last line of the file, treat as a crash truncation and recover gracefully
                if (i == lines.size() - 1) {
                    System.err.println("[LEDGER RECOVERY] Discarding truncated trailing record caused by abrupt process termination: " + line);
                    break;
                } else {
                    System.err.println("[LEDGER RECOVERY] Skipping malformed non-trailing line: " + line);
                    continue;
                }
            }

            entries.put(entry.getTarget(), entry);
            currentStates.put(entry.getTarget(), entry.getStatus());
        }

        return entries;
    }

    /**
     * Safe JSON serialization with character escaping.
     */
    public static String serializeEntry(String timestamp, String target, EntryStatus status, int httpStatus, String note) {
        return String.format("{\"timestamp\":\"%s\",\"target\":\"%s\",\"status\":\"%s\",\"httpStatus\":%d,\"note\":\"%s\"}",
                escapeJson(timestamp),
                escapeJson(target),
                status.name(),
                httpStatus,
                escapeJson(note));
    }

    /**
     * Parses a single JSON line into a LedgerEntry. Returns null if malformed or truncated.
     */
    public static LedgerEntry parseEntry(String json) {
        if (json == null || !json.startsWith("{") || !json.endsWith("}")) {
            return null;
        }
        try {
            String timestamp = extractJsonString(json, "timestamp");
            String target = extractJsonString(json, "target");
            String statusStr = extractJsonString(json, "status");
            Integer httpStatus = extractJsonInt(json, "httpStatus");
            String note = extractJsonString(json, "note");

            if (timestamp == null || target == null || statusStr == null) {
                return null;
            }

            EntryStatus status = EntryStatus.valueOf(statusStr.trim());
            int code = (httpStatus != null) ? httpStatus : 0;
            return new LedgerEntry(timestamp, target, status, code, (note != null ? note : ""));
        } catch (Exception e) {
            return null;
        }
    }

    public static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':  sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private static String extractJsonString(String json, String key) {
        String search = "\"" + key + "\":\"";
        int start = json.indexOf(search);
        if (start == -1) {
            // Check for unquoted null or number
            return null;
        }
        start += search.length();
        StringBuilder sb = new StringBuilder();
        boolean escape = false;
        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (escape) {
                if (c == '"') sb.append('"');
                else if (c == '\\') sb.append('\\');
                else if (c == 'n') sb.append('\n');
                else if (c == 'r') sb.append('\r');
                else if (c == 't') sb.append('\t');
                else sb.append(c);
                escape = false;
            } else if (c == '\\') {
                escape = true;
            } else if (c == '"') {
                return sb.toString();
            } else {
                sb.append(c);
            }
        }
        return null; // Unterminated string (truncated)
    }

    private static Integer extractJsonInt(String json, String key) {
        String search = "\"" + key + "\":";
        int start = json.indexOf(search);
        if (start == -1) return null;
        start += search.length();
        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) {
            end++;
        }
        if (end > start) {
            try {
                return Integer.parseInt(json.substring(start, end));
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }
}
