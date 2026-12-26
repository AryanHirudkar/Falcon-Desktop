package com.falcon.services;

import com.falcon.models.Backup;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Service providing comparison between two file versions.
 * Supports line-level differences for text files and metadata comparison fallback for binary files.
 */
public class VersionDiffService {

    public enum DiffLineType {
        UNCHANGED,
        ADDED,
        DELETED
    }

    public static class DiffLine {
        private final DiffLineType type;
        private final Integer oldLineNumber; // 1-based, null if ADDED
        private final Integer newLineNumber; // 1-based, null if DELETED
        private final String text;

        public DiffLine(DiffLineType type, Integer oldLineNumber, Integer newLineNumber, String text) {
            this.type = type;
            this.oldLineNumber = oldLineNumber;
            this.newLineNumber = newLineNumber;
            this.text = text;
        }

        public DiffLineType getType() {
            return type;
        }

        public Integer getOldLineNumber() {
            return oldLineNumber;
        }

        public Integer getNewLineNumber() {
            return newLineNumber;
        }

        public String getText() {
            return text;
        }

        @Override
        public String toString() {
            String prefix = (type == DiffLineType.ADDED) ? "+ " : (type == DiffLineType.DELETED ? "- " : "  ");
            return prefix + text;
        }
    }

    public static class DiffResult {
        private final boolean binary;
        private final boolean identical;
        private final String titleA;
        private final String titleB;
        private final long sizeA;
        private final long sizeB;
        private final String hashA;
        private final String hashB;
        private final List<DiffLine> lines;
        private final int additions;
        private final int deletions;
        private final int unchanged;
        private final String binarySummary;

        public DiffResult(boolean binary, boolean identical, String titleA, String titleB,
                          long sizeA, long sizeB, String hashA, String hashB,
                          List<DiffLine> lines, int additions, int deletions, int unchanged,
                          String binarySummary) {
            this.binary = binary;
            this.identical = identical;
            this.titleA = titleA;
            this.titleB = titleB;
            this.sizeA = sizeA;
            this.sizeB = sizeB;
            this.hashA = hashA;
            this.hashB = hashB;
            this.lines = lines != null ? Collections.unmodifiableList(lines) : Collections.emptyList();
            this.additions = additions;
            this.deletions = deletions;
            this.unchanged = unchanged;
            this.binarySummary = binarySummary;
        }

        public boolean isBinary() {
            return binary;
        }

        public boolean isIdentical() {
            return identical;
        }

        public String getTitleA() {
            return titleA;
        }

        public String getTitleB() {
            return titleB;
        }

        public long getSizeA() {
            return sizeA;
        }

        public long getSizeB() {
            return sizeB;
        }

        public String getHashA() {
            return hashA;
        }

        public String getHashB() {
            return hashB;
        }

        public List<DiffLine> getLines() {
            return lines;
        }

        public int getAdditions() {
            return additions;
        }

        public int getDeletions() {
            return deletions;
        }

        public int getUnchanged() {
            return unchanged;
        }

        public String getBinarySummary() {
            return binarySummary;
        }
    }

    public DiffResult compare(Backup v1, Backup v2, BackupService backupService) throws IOException {
        if (v1 == null || v2 == null) {
            throw new IllegalArgumentException("Both backup versions must be non-null for comparison.");
        }
        if (backupService == null) {
            throw new IllegalArgumentException("BackupService must be non-null.");
        }

        byte[] contentA = backupService.getVersionContent(v1);
        byte[] contentB = backupService.getVersionContent(v2);

        String titleA = "Version " + v1.getVersion() + (v1.getLabel() != null && !v1.getLabel().isBlank() ? " (" + v1.getLabel() + ")" : "");
        String titleB = "Version " + v2.getVersion() + (v2.getLabel() != null && !v2.getLabel().isBlank() ? " (" + v2.getLabel() + ")" : "");

        return compare(contentA, contentB, titleA, titleB, v1.getFileName());
    }

    public DiffResult compare(byte[] bytesA, byte[] bytesB, String titleA, String titleB, String fileName) {
        byte[] a = (bytesA != null) ? bytesA : new byte[0];
        byte[] b = (bytesB != null) ? bytesB : new byte[0];

        long sizeA = a.length;
        long sizeB = b.length;
        String hashA = computeSha256(a);
        String hashB = computeSha256(b);
        boolean identical = hashA.equalsIgnoreCase(hashB);

        boolean binaryA = isBinary(a, fileName);
        boolean binaryB = isBinary(b, fileName);
        boolean isBinaryFile = binaryA || binaryB;

        if (isBinaryFile) {
            long sizeDiff = sizeB - sizeA;
            String diffSign = sizeDiff > 0 ? "+" : "";
            String status = identical ? "Identical binary content" : "Modified binary content";
            String summary = String.format(
                "Binary File Comparison (%s):\n" +
                "  Version 1: %d bytes (SHA-256: %s)\n" +
                "  Version 2: %d bytes (SHA-256: %s)\n" +
                "  Size delta: %s%d bytes\n" +
                "  Status: %s\n\n" +
                "Line-level differences are not applicable to binary files.",
                fileName != null ? fileName : "file",
                sizeA, hashA,
                sizeB, hashB,
                diffSign, sizeDiff,
                status
            );
            return new DiffResult(true, identical, titleA, titleB, sizeA, sizeB, hashA, hashB,
                Collections.emptyList(), 0, 0, 0, summary);
        }

        // Text comparison
        String textA = new String(a, StandardCharsets.UTF_8);
        String textB = new String(b, StandardCharsets.UTF_8);

        List<String> linesA = splitLines(textA);
        List<String> linesB = splitLines(textB);

        List<DiffLine> diffLines = computeLineDiff(linesA, linesB);

        int additions = 0;
        int deletions = 0;
        int unchanged = 0;
        for (DiffLine line : diffLines) {
            switch (line.getType()) {
                case ADDED -> additions++;
                case DELETED -> deletions++;
                case UNCHANGED -> unchanged++;
            }
        }

        return new DiffResult(false, identical, titleA, titleB, sizeA, sizeB, hashA, hashB,
            diffLines, additions, deletions, unchanged, null);
    }

    public static boolean isBinary(byte[] data, String fileName) {
        if (data == null || data.length == 0) {
            return false;
        }

        // Check well-known binary file extensions (including Office / OpenDocument containers)
        if (fileName != null) {
            String lower = fileName.toLowerCase();
            if (lower.endsWith(".docx") || lower.endsWith(".doc") || lower.endsWith(".xlsx")
                    || lower.endsWith(".xls") || lower.endsWith(".pptx") || lower.endsWith(".ppt")
                    || lower.endsWith(".odt") || lower.endsWith(".ods") || lower.endsWith(".odp")
                    || lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                    || lower.endsWith(".gif") || lower.endsWith(".ico") || lower.endsWith(".webp")
                    || lower.endsWith(".pdf") || lower.endsWith(".zip") || lower.endsWith(".jar")
                    || lower.endsWith(".tar") || lower.endsWith(".gz") || lower.endsWith(".7z")
                    || lower.endsWith(".exe") || lower.endsWith(".dll") || lower.endsWith(".class")
                    || lower.endsWith(".db") || lower.endsWith(".sqlite") || lower.endsWith(".bin")
                    || lower.endsWith(".iso") || lower.endsWith(".mp3") || lower.endsWith(".mp4")
                    || lower.endsWith(".wav") || lower.endsWith(".avi") || lower.endsWith(".mov")) {
                return true;
            }
        }

        // Inspect up to first 8192 bytes for null byte
        int checkLen = Math.min(data.length, 8192);
        for (int i = 0; i < checkLen; i++) {
            if (data[i] == 0) {
                return true;
            }
        }

        // Strict UTF-8 decoding check
        try {
            StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(data, 0, checkLen));
            return false;
        } catch (CharacterCodingException e) {
            return true;
        }
    }

    public static List<String> splitLines(String text) {
        List<String> list = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return list;
        }
        String[] arr = text.split("\r?\n", -1);
        Collections.addAll(list, arr);
        return list;
    }

    public static List<DiffLine> computeLineDiff(List<String> a, List<String> b) {
        int n = a.size();
        int m = b.size();
        int[][] dp = new int[n + 1][m + 1];

        for (int i = 0; i < n; i++) {
            for (int j = 0; j < m; j++) {
                if (a.get(i).equals(b.get(j))) {
                    dp[i + 1][j + 1] = dp[i][j] + 1;
                } else {
                    dp[i + 1][j + 1] = Math.max(dp[i + 1][j], dp[i][j + 1]);
                }
            }
        }

        List<DiffLine> reverse = new ArrayList<>();
        int i = n, j = m;
        while (i > 0 || j > 0) {
            if (i > 0 && j > 0 && a.get(i - 1).equals(b.get(j - 1))) {
                reverse.add(new DiffLine(DiffLineType.UNCHANGED, i, j, a.get(i - 1)));
                i--;
                j--;
            } else if (j > 0 && (i == 0 || dp[i][j - 1] >= dp[i - 1][j])) {
                reverse.add(new DiffLine(DiffLineType.ADDED, null, j, b.get(j - 1)));
                j--;
            } else if (i > 0 && (j == 0 || dp[i][j - 1] < dp[i - 1][j])) {
                reverse.add(new DiffLine(DiffLineType.DELETED, i, null, a.get(i - 1)));
                i--;
            }
        }

        List<DiffLine> diff = new ArrayList<>(reverse.size());
        for (int k = reverse.size() - 1; k >= 0; k--) {
            diff.add(reverse.get(k));
        }
        return diff;
    }

    public static String computeSha256(byte[] data) {
        if (data == null) return "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
