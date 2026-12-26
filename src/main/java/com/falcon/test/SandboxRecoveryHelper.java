package com.falcon.test;

import com.falcon.services.net.GuardedTransport;
import com.falcon.services.net.SandboxGuardViolation;
import com.falcon.services.net.SandboxTargetPolicy;

import java.io.Console;
import java.io.IOException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;

/**
 * Sandbox-only interactive recovery helper for Supabase Auth password reset.
 * Strictly adheres to Phase 1 sandbox constraints:
 *  - Enforces SandboxTargetPolicy and GuardedTransport before any network socket.
 *  - Prohibits production ref djahxdpgwohitvnwsvyp pre-socket.
 *  - Validates expected sandbox account (fixture-418a6c398a4a@example.invalid) and UID (4a23f74f-8191-4406-bfbf-06f915137075).
 *  - Operates completely through authenticated POST/PUT GoTrue APIs (bypassing localhost:3000 browser redirect).
 *  - Never logs, prints, or persists tokens, passwords, or authorization headers.
 *  - Wipes mutable character arrays immediately after use.
 */
public class SandboxRecoveryHelper {

    public static final String EXPECTED_HOST  = "pcvarwvjtiwxrjeupxgn.supabase.co";
    public static final String EXPECTED_URL   = "https://pcvarwvjtiwxrjeupxgn.supabase.co";
    public static final String EXPECTED_UID   = "4a23f74f-8191-4406-bfbf-06f915137075";
    public static final String EXPECTED_EMAIL = "fixture-418a6c398a4a@example.invalid";

    private final GuardedTransport transport;
    private final String sandboxUrl;
    private final String anonKey;

    public static final class RecoverySession {
        private final String accessToken;
        private final String userId;
        private final String email;

        public RecoverySession(String accessToken, String userId, String email) {
            this.accessToken = accessToken;
            this.userId = userId;
            this.email = email;
        }

        public String getAccessToken() { return accessToken; }
        public String getUserId() { return userId; }
        public String getEmail() { return email; }
    }

    /**
     * Represents the parsed verification token and parameter type from a reset URL.
     */
    public static final class RecoveryParam {
        private final String paramName; // "token" or "token_hash"
        private final String tokenValue;

        public RecoveryParam(String paramName, String tokenValue) {
            this.paramName = paramName != null ? paramName.toLowerCase() : "token";
            this.tokenValue = tokenValue;
        }

        public String getParamName() { return paramName; }
        public String getTokenValue() { return tokenValue; }
        public boolean isRawToken() { return "token".equalsIgnoreCase(paramName); }
        public boolean isTokenHash() { return "token_hash".equalsIgnoreCase(paramName); }
    }

    public SandboxRecoveryHelper(GuardedTransport transport, String sandboxUrl, String anonKey) {
        if (sandboxUrl == null || !sandboxUrl.equalsIgnoreCase(EXPECTED_URL)) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Target URL must be exactly '" 
                + EXPECTED_URL + "'");
        }
        if (anonKey == null || anonKey.isBlank()) {
            throw new IllegalArgumentException("Anon key is required [CATEGORY: CONFIG_MISSING]");
        }
        this.transport = transport != null ? transport : new GuardedTransport();
        this.sandboxUrl = sandboxUrl;
        this.anonKey = anonKey;
    }

    public SandboxRecoveryHelper(String sandboxUrl, String anonKey) {
        this(new GuardedTransport(), sandboxUrl, anonKey);
    }

    /**
     * Parses and validates the recovery URL, identifying whether the parameter is 'token' or 'token_hash'.
     * Enforces SandboxTargetPolicy pre-socket: validates scheme, host, port, user-info, and rejects production ref.
     * Never echoes the token in exception or error messages.
     */
    public static RecoveryParam parseRecoveryUrl(String resetUrl) {
        if (resetUrl == null || resetUrl.isBlank()) {
            throw new IllegalArgumentException("Reset URL cannot be null or blank [CATEGORY: INVALID_RECOVERY_URL]");
        }

        URI uri;
        try {
            uri = URI.create(resetUrl.trim());
        } catch (Exception ex) {
            throw new IllegalArgumentException("Malformed reset URL format [CATEGORY: INVALID_RECOVERY_URL]");
        }

        // Validate destination against SandboxTargetPolicy (checks scheme, host, port, userInfo, prohibited ref)
        SandboxTargetPolicy.validateUri(uri);

        String path = uri.getPath();
        if (path == null || !path.equals("/auth/v1/verify")) {
            throw new IllegalArgumentException("Reset URL path must be '/auth/v1/verify' [CATEGORY: INVALID_RECOVERY_PATH]");
        }

        String query = uri.getRawQuery();
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Reset URL contains no query parameters [CATEGORY: MISSING_TOKEN_HASH]");
        }

        String foundToken = null;
        String foundParamName = null;
        String foundType = null;
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            int eq = pair.indexOf('=');
            if (eq > 0) {
                String key = pair.substring(0, eq).trim();
                String val = pair.substring(eq + 1).trim();
                if ("token_hash".equalsIgnoreCase(key)) {
                    if (!val.isBlank()) {
                        foundToken = URLDecoder.decode(val, StandardCharsets.UTF_8);
                        foundParamName = "token_hash";
                    }
                } else if ("token".equalsIgnoreCase(key)) {
                    if (!val.isBlank() && foundToken == null) {
                        foundToken = URLDecoder.decode(val, StandardCharsets.UTF_8);
                        foundParamName = "token";
                    }
                } else if ("type".equalsIgnoreCase(key)) {
                    foundType = URLDecoder.decode(val, StandardCharsets.UTF_8);
                }
            }
        }

        if (foundType != null && !foundType.isBlank() && !"recovery".equalsIgnoreCase(foundType)) {
            throw new IllegalArgumentException("Reset URL type must be 'recovery' [CATEGORY: INVALID_RECOVERY_TYPE]");
        }

        if (foundToken == null || foundToken.isBlank()) {
            throw new IllegalArgumentException("Reset URL is missing token parameter [CATEGORY: MISSING_TOKEN_HASH]");
        }

        // Validate token format (must be reasonable length, alphanumeric/safe chars)
        if (foundToken.length() < 6 || !foundToken.matches("^[A-Za-z0-9_.-]+$")) {
            throw new IllegalArgumentException("Malformed recovery token format [CATEGORY: MALFORMED_TOKEN_HASH]");
        }

        return new RecoveryParam(foundParamName, foundToken);
    }

    /**
     * Extracts and validates the token or token hash string from an email reset link.
     * Backwards-compatible convenience method.
     */
    public static String extractTokenHash(String resetUrl) {
        return parseRecoveryUrl(resetUrl).getTokenValue();
    }

    /**
     * Verifies the recovery parameter with Supabase GoTrue Auth (POST /auth/v1/verify).
     * Supabase email links use '{{ .ConfirmationURL }}', which places '{{ .TokenHash }}' into '?token='.
     * Therefore, the primary verification payload for GoTrue email links is {"type":"recovery","token_hash":<token>}.
     * If the server expects raw token + email (e.g. 6-digit numeric OTP), fallback attempts
     * {"type":"recovery","token":<token>,"email":<email>}.
     * Validates session, expected account email, and expected cloud UID before returning session.
     */
    public RecoverySession verifyRecovery(RecoveryParam param) throws IOException, InterruptedException {
        if (param == null || param.getTokenValue() == null || param.getTokenValue().isBlank()) {
            throw new IllegalArgumentException("Recovery parameter cannot be null or blank [CATEGORY: MISSING_TOKEN_HASH]");
        }

        // Primary: token_hash (standard for Supabase {{ .ConfirmationURL }} email links)
        String primaryPayload = String.format("{\"type\":\"recovery\",\"token_hash\":%s}",
            escapeJson(param.getTokenValue()));
        // Fallback: token + email (standard for raw numeric OTPs)
        String fallbackPayload = String.format("{\"type\":\"recovery\",\"token\":%s,\"email\":%s}",
            escapeJson(param.getTokenValue()), escapeJson(EXPECTED_EMAIL));

        HttpResponse<String> response = sendVerifyRequest(primaryPayload);
        int statusCode = response.statusCode();

        if (statusCode >= 200 && statusCode < 300) {
            return parseSessionResponse(response.body());
        }

        // Attempt dual-mode fallback if primary fails
        HttpResponse<String> fallbackResponse = sendVerifyRequest(fallbackPayload);
        if (fallbackResponse.statusCode() >= 200 && fallbackResponse.statusCode() < 300) {
            return parseSessionResponse(fallbackResponse.body());
        }

        // Categorize based on primary response (or fallback if primary was unprocessable 422)
        handleVerifyError(statusCode == 422 && fallbackResponse.statusCode() != 422 ? fallbackResponse : response);
        return null; // Unreachable
    }

    /**
     * Convenience method for verifying by token_hash.
     */
    public RecoverySession verifyRecoveryToken(String tokenHash) throws IOException, InterruptedException {
        return verifyRecovery(new RecoveryParam("token_hash", tokenHash));
    }

    /**
     * Convenience method for verifying by raw token.
     */
    public RecoverySession verifyRecoveryWithToken(String rawToken) throws IOException, InterruptedException {
        return verifyRecovery(new RecoveryParam("token", rawToken));
    }

    private HttpResponse<String> sendVerifyRequest(String payload) throws IOException, InterruptedException {
        String endpoint = sandboxUrl + "/auth/v1/verify";
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
            .timeout(Duration.ofSeconds(20))
            .header("apikey", anonKey)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(payload))
            .build();
        return transport.send(request);
    }

    private RecoverySession parseSessionResponse(String body) {
        if (body == null || body.isBlank()) {
            throw new IllegalStateException("Empty auth verification response [CATEGORY: EMPTY_RESPONSE]");
        }

        String accessToken = extractJsonString(body, "access_token");
        if (accessToken == null || accessToken.isBlank()) {
            throw new IllegalStateException("Auth response missing access_token [CATEGORY: INVALID_RECOVERY_SESSION]");
        }

        String userObj = extractJsonObject(body, "user");
        if (userObj == null) {
            userObj = body; // Top-level user fields fallback
        }

        String userId = extractJsonString(userObj, "id");
        String userEmail = extractJsonString(userObj, "email");

        if (userId == null || !EXPECTED_UID.equalsIgnoreCase(userId)) {
            throw new IllegalStateException("Recovery user ID does not match expected sandbox UID [CATEGORY: UID_MISMATCH]");
        }

        if (userEmail == null || !EXPECTED_EMAIL.equalsIgnoreCase(userEmail)) {
            throw new IllegalStateException("Recovery user email does not match expected sandbox email [CATEGORY: EMAIL_MISMATCH]");
        }

        return new RecoverySession(accessToken, userId, userEmail);
    }

    private void handleVerifyError(HttpResponse<String> response) {
        int statusCode = response.statusCode();
        String body = response.body();
        String rawErrorCode = extractJsonString(body, "error_code");
        if (rawErrorCode == null) {
            rawErrorCode = extractJsonString(body, "error");
        }
        String cleanErrorCode = null;
        if (rawErrorCode != null && rawErrorCode.matches("^[a-zA-Z0-9_]+$") && rawErrorCode.length() <= 50) {
            cleanErrorCode = rawErrorCode.toLowerCase();
        }

        String category;
        if (statusCode == 400 || statusCode == 403 || "otp_expired".equals(cleanErrorCode)) {
            category = "RECOVERY_TOKEN_EXPIRED_OR_INVALID";
        } else if (statusCode == 422 || "validation_failed".equals(cleanErrorCode)) {
            category = "UNPROCESSABLE_RECOVERY_PAYLOAD";
        } else if (statusCode == 404 || "user_not_found".equals(cleanErrorCode)) {
            category = "USER_OR_TOKEN_NOT_FOUND";
        } else if (statusCode == 401 || "bad_jwt".equals(cleanErrorCode)) {
            category = "UNAUTHORIZED_APIKEY";
        } else if (statusCode == 429 || "over_request_rate_limit".equals(cleanErrorCode)) {
            category = "RATE_LIMITED";
        } else if (statusCode >= 500) {
            category = "SERVER_ERROR";
        } else {
            category = "RECOVERY_VERIFY_FAILED";
        }

        String detail = cleanErrorCode != null ? " (" + cleanErrorCode + ")" : "";
        throw new IllegalStateException("Recovery verification failed: HTTP " + statusCode + detail + " [CATEGORY: " + category + "]");
    }

    /**
     * Updates the password for the recovery session user (PUT /auth/v1/user).
     * Clear mutable password character buffers immediately after JSON construction.
     */
    public boolean updatePassword(String recoveryAccessToken, char[] newPasswordChars) throws IOException, InterruptedException {
        if (recoveryAccessToken == null || recoveryAccessToken.isBlank()) {
            throw new IllegalArgumentException("Recovery access token is required [CATEGORY: MISSING_RECOVERY_TOKEN]");
        }
        if (newPasswordChars == null || newPasswordChars.length < 6) {
            throw new IllegalArgumentException("Password must be at least 6 characters [CATEGORY: PASSWORD_TOO_SHORT]");
        }

        char[] sanitized = sanitizePasswordChars(newPasswordChars);
        String payload;
        try {
            payload = String.format("{\"password\":%s}", escapeJson(new String(sanitized)));
        } finally {
            Arrays.fill(sanitized, '\0');
        }

        String endpoint = sandboxUrl + "/auth/v1/user";
        HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
            .timeout(Duration.ofSeconds(20))
            .header("apikey", anonKey)
            .header("Authorization", "Bearer " + recoveryAccessToken)
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(payload))
            .build();

        HttpResponse<String> response = transport.send(request);
        int statusCode = response.statusCode();
        String body = response.body();

        if (statusCode >= 200 && statusCode < 300) {
            String updatedUid = extractJsonString(body, "id");
            if (updatedUid != null && !EXPECTED_UID.equalsIgnoreCase(updatedUid)) {
                throw new IllegalStateException("Updated user ID mismatch [CATEGORY: UID_MISMATCH]");
            }
            return true;
        } else {
            throw new IllegalStateException("Password update failed (HTTP " + statusCode + ") [CATEGORY: PASSWORD_UPDATE_FAILED]");
        }
    }

    /**
     * Trims leading and trailing whitespace from raw password input in place,
     * overwriting raw array if reallocated.
     */
    public static char[] sanitizePasswordChars(char[] raw) {
        if (raw == null) return null;
        int start = 0;
        while (start < raw.length && Character.isWhitespace(raw[start])) {
            start++;
        }
        int end = raw.length;
        while (end > start && Character.isWhitespace(raw[end - 1])) {
            end--;
        }
        if (start >= end) {
            Arrays.fill(raw, '\0');
            return new char[0];
        }
        if (start == 0 && end == raw.length) {
            return raw;
        }
        char[] sanitized = Arrays.copyOfRange(raw, start, end);
        Arrays.fill(raw, '\0');
        return sanitized;
    }

    private static String escapeJson(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < ' ') {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append("\"");
        return sb.toString();
    }

    private static String extractJsonString(String json, String key) {
        if (json == null || key == null) return null;
        String pattern = "\"" + key + "\"";
        int idx = json.indexOf(pattern);
        if (idx == -1) return null;

        int colon = json.indexOf(":", idx + pattern.length());
        if (colon == -1) return null;

        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        if (start >= json.length()) return null;

        if (json.charAt(start) == '"') {
            StringBuilder sb = new StringBuilder();
            boolean escaped = false;
            for (int i = start + 1; i < json.length(); i++) {
                char c = json.charAt(i);
                if (escaped) {
                    sb.append(c);
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    return sb.toString();
                } else {
                    sb.append(c);
                }
            }
        }
        return null;
    }

    private static String extractJsonObject(String json, String key) {
        if (json == null || key == null) return null;
        String pattern = "\"" + key + "\"";
        int idx = json.indexOf(pattern);
        if (idx == -1) return null;

        int colon = json.indexOf(":", idx + pattern.length());
        if (colon == -1) return null;

        int start = json.indexOf("{", colon);
        if (start == -1) return null;

        int depth = 0;
        boolean inQuote = false;
        boolean escaped = false;

        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == '"') {
                inQuote = !inQuote;
            } else if (!inQuote) {
                if (c == '{') depth++;
                else if (c == '}') {
                    depth--;
                    if (depth == 0) {
                        return json.substring(start, i + 1);
                    }
                }
            }
        }
        return null;
    }

    /**
     * Interactive console runner.
     * Does not log or print credentials, tokens, or URL fragments.
     */
    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("FALCON SANDBOX PASSWORD RECOVERY HELPER");
        System.out.println("Target: Sandbox project '" + EXPECTED_HOST + "' ONLY");
        System.out.println("Target Account: " + EXPECTED_EMAIL);
        System.out.println("Expected UID:   " + EXPECTED_UID);
        System.out.println("================================================================================");

        Console console = System.console();
        if (console == null) {
            System.err.println("  [FAIL] Preflight | Interactive console required for secure password recovery [CATEGORY: SECURE_INPUT_UNAVAILABLE]");
            System.exit(1);
            return;
        }

        String sandboxUrl = System.getenv("SANDBOX_SUPABASE_URL");
        if (sandboxUrl == null || sandboxUrl.isBlank()) {
            sandboxUrl = System.getProperty("sandbox.supabase.url", EXPECTED_URL);
        }
        String anonKey = System.getenv("SANDBOX_ANON_KEY");
        if (anonKey == null || anonKey.isBlank()) {
            anonKey = System.getProperty("sandbox.anon.key");
        }

        if (sandboxUrl == null || !sandboxUrl.equalsIgnoreCase(EXPECTED_URL) || anonKey == null || anonKey.isBlank()) {
            System.err.println("  [FAIL] Preflight | Sandbox environment configuration missing or invalid [CATEGORY: CONFIG_MISSING]");
            System.exit(1);
            return;
        }

        SandboxRecoveryHelper helper;
        try {
            helper = new SandboxRecoveryHelper(sandboxUrl, anonKey);
        } catch (Exception ex) {
            System.err.println("  [FAIL] Preflight | Failed to initialize guarded recovery helper [CATEGORY: INIT_FAILED]");
            System.exit(1);
            return;
        }

        System.out.println("\nStep 1: Paste the Password-Reset URL from your email.");
        System.out.println("(Right-click the 'Reset Password' link in your email and select 'Copy link address')");
        String resetUrl = console.readLine("Reset URL: ");

        RecoveryParam recoveryParam;
        try {
            recoveryParam = parseRecoveryUrl(resetUrl);
            System.out.println("  [PASS] Step 1 | Reset URL parsed and validated for sandbox host [CATEGORY: URL_VALIDATED]");
        } catch (SandboxGuardViolation sgv) {
            System.err.println("  [FAIL] Step 1 | Pre-socket host guard rejected destination [CATEGORY: HOST_GUARD_VIOLATION]");
            System.exit(1);
            return;
        } catch (IllegalArgumentException iae) {
            System.err.println("  [FAIL] Step 1 | " + iae.getMessage());
            System.exit(1);
            return;
        }

        System.out.println("\nStep 2: Verifying recovery token with sandbox auth service...");
        RecoverySession session;
        try {
            session = helper.verifyRecovery(recoveryParam);
            System.out.println("  [PASS] Step 2 | Recovery token verified; session established [CATEGORY: TOKEN_VERIFIED]");
        } catch (IllegalStateException ise) {
            System.err.println("  [FAIL] Step 2 | " + ise.getMessage());
            System.exit(1);
            return;
        } catch (Exception ex) {
            System.err.println("  [FAIL] Step 2 | Network communication failure [CATEGORY: NETWORK_ERROR]");
            System.exit(1);
            return;
        }

        System.out.println("\nStep 3: Enter new password for sandbox test account.");
        char[] pass1 = console.readPassword("New password (min 6 chars): ");
        char[] pass2 = console.readPassword("Confirm new password: ");

        if (pass1 == null || pass2 == null || pass1.length < 6) {
            if (pass1 != null) Arrays.fill(pass1, '\0');
            if (pass2 != null) Arrays.fill(pass2, '\0');
            System.err.println("  [FAIL] Step 3 | Password must be at least 6 characters [CATEGORY: PASSWORD_TOO_SHORT]");
            System.exit(1);
            return;
        }

        if (!Arrays.equals(pass1, pass2)) {
            Arrays.fill(pass1, '\0');
            Arrays.fill(pass2, '\0');
            System.err.println("  [FAIL] Step 3 | Password confirmation mismatch [CATEGORY: PASSWORD_MISMATCH]");
            System.exit(1);
            return;
        }
        Arrays.fill(pass2, '\0');

        System.out.println("\nStep 4: Updating account password on sandbox project...");
        try {
            boolean updated = helper.updatePassword(session.getAccessToken(), pass1);
            if (updated) {
                System.out.println("  [PASS] Step 4 | Password updated successfully on sandbox account [CATEGORY: RECOVERY_SUCCESS]");
            } else {
                System.err.println("  [FAIL] Step 4 | Password update rejected [CATEGORY: PASSWORD_UPDATE_FAILED]");
                System.exit(1);
                return;
            }
        } catch (IllegalStateException ise) {
            System.err.println("  [FAIL] Step 4 | " + ise.getMessage());
            System.exit(1);
            return;
        } catch (Exception ex) {
            System.err.println("  [FAIL] Step 4 | Password update failed [CATEGORY: PASSWORD_UPDATE_FAILED]");
            System.exit(1);
            return;
        } finally {
            Arrays.fill(pass1, '\0');
        }

        System.out.println("\n================================================================================");
        System.out.println("RECOVERY COMPLETED SUCCESSFULLY");
        System.out.println("User Email: " + EXPECTED_EMAIL);
        System.out.println("User UUID:  " + EXPECTED_UID);
        System.out.println("Next Step:  Run scratch/run_live_auth.ps1 with this password to complete Step 3.");
        System.out.println("================================================================================");
    }
}
