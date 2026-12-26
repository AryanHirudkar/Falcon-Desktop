package com.falcon.services;

import com.falcon.app.AppPaths;
import com.falcon.database.DatabaseManager;
import com.falcon.models.User;
import com.falcon.services.net.GuardedTransport;
import com.falcon.services.net.SandboxTargetPolicy;
import com.falcon.services.net.SupabaseEndpointConfig;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import java.util.Properties;

/**
 * Dedicated Supabase GoTrue Auth client for Falcon.
 * Supports sign-in, sign-up, token refresh, sign-out, explicit account linking,
 * and resilient error/conflict handling.
 */
public class SupabaseAuthService {

public static final String CONFIG_FILE = AppPaths.getSupabaseConfigFile();

    /**
     * Pluggable HTTP transport interface enabling isolated offline unit testing
     * without live network connections or credentials.
     */
    @FunctionalInterface
    public interface AuthTransport {
        HttpResponse<String> send(HttpRequest request) throws IOException, InterruptedException;
    }

    // Models for Auth response & result
    public static class AuthUser {
        private final String id;
        private final String email;
        private final String username;

        public AuthUser(String id, String email) {
            this(id, email, null);
        }

        private AuthUser(String id, String email, String username) {
            this.id = id;
            this.email = email;
            this.username = username;
        }

        public String getId() { return id; }
        public String getEmail() { return email; }
        public String getUsername() { return username; }
    }

    public static class AuthSession {
        private final String accessToken;
        private final String refreshToken;
        private final int expiresIn;
        private final AuthUser user;

        public AuthSession(String accessToken, String refreshToken, int expiresIn, AuthUser user) {
            this.accessToken = accessToken;
            this.refreshToken = refreshToken;
            this.expiresIn = expiresIn;
            this.user = user;
        }

        public String getAccessToken() { return accessToken; }
        public String getRefreshToken() { return refreshToken; }
        public int getExpiresIn() { return expiresIn; }
        public AuthUser getUser() { return user; }
    }

    public static class AuthResult {
        private final boolean success;
        private final int statusCode;
        private final String errorCode;
        private final String errorMessage;
        private final AuthSession session;
        private long retryAfterSeconds;

        private AuthResult(boolean success, int statusCode, String errorCode, String errorMessage, AuthSession session) {
            this.success = success;
            this.statusCode = statusCode;
            this.errorCode = errorCode;
            this.errorMessage = errorMessage;
            this.session = session;
        }

        public static AuthResult success(int statusCode, AuthSession session) {
            return new AuthResult(true, statusCode, null, null, session);
        }

        public static AuthResult failure(int statusCode, String errorCode, String errorMessage) {
            return new AuthResult(false, statusCode, errorCode, errorMessage, null);
        }

        public boolean isSuccess() { return success; }
        public int getStatusCode() { return statusCode; }
        public String getErrorCode() { return errorCode; }
        public String getErrorMessage() { return errorMessage; }
        public AuthSession getSession() { return session; }
    }

    /** Error code used when a sign-up targets an email that already has an account. */
    public static final String USER_ALREADY_EXISTS_CODE = "user_already_exists";
    public static final int REGISTRATION_OTP_LENGTH = 6;
    public static final int EMAIL_RESEND_INTERVAL_SECONDS = 60;

    public record ResendDelay(long seconds, String category, String message) {}

    public static ResendDelay resendDelay(AuthResult result) {
        if (result.isSuccess()) return new ResendDelay(EMAIL_RESEND_INTERVAL_SECONDS, "accepted", "");
        if (result.getStatusCode() != 429) return new ResendDelay(0, "failed", "");
        String detail = Objects.toString(result.getErrorMessage(), "");
        var cooldown = java.util.regex.Pattern.compile(
                "^For security purposes, you can only request this after ([0-9]{1,9}) seconds?\\.?$",
                java.util.regex.Pattern.CASE_INSENSITIVE).matcher(detail);
        long header = result.retryAfterSeconds;
        if (cooldown.matches()) {
            long remaining = Long.parseLong(cooldown.group(1));
            return new ResendDelay(Math.max(header, remaining + 1), "account_cooldown",
                    "A code was requested recently for this address. Try again when the countdown ends.");
        }
        if (detail.equalsIgnoreCase("email rate limit exceeded")) {
            return new ResendDelay(header > 0 ? header : EMAIL_RESEND_INTERVAL_SECONDS, "project_email_limit",
                    "Falcon Cloud has reached its shared hourly email limit. Use your latest code if you have one. New email may remain unavailable until the quota recovers.");
        }
        if ("over_request_rate_limit".equals(result.getErrorCode())) {
            return new ResendDelay(header > 0 ? header : 300, "request_limit",
                    "Too many requests from your network. Try again when the countdown ends.");
        }
        return new ResendDelay(header > 0 ? header : EMAIL_RESEND_INTERVAL_SECONDS, "unspecified_limit",
                "Falcon Cloud limited this email request. Try again when the countdown ends.");
    }

    private static long retryAfterSeconds(HttpResponse<?> response) {
        String header = response.headers().firstValue("Retry-After").orElse("").strip();
        if (header.matches("[0-9]{1,10}")) return Long.parseLong(header);
        try {
            var retryAt = java.time.ZonedDateTime.parse(header, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME);
            long millis = Duration.between(java.time.Instant.now(), retryAt.toInstant()).toMillis();
            return Math.max(0, (millis + 999) / 1000);
        } catch (java.time.format.DateTimeParseException e) {
            return 0;
        }
    }

    /**
     * Returns true when the JSON contains an "identities" key whose value is an empty array.
     * Supabase uses this shape for the obfuscated user it returns on duplicate sign-ups
     * while email confirmation is enabled. A missing "identities" key returns false.
     */
    public static boolean hasEmptyIdentities(String json) {
        if (json == null) return false;
        String pattern = "\"identities\"";
        int idx = json.indexOf(pattern);
        if (idx == -1) return false;
        int i = idx + pattern.length();
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= json.length() || json.charAt(i) != ':') return false;
        i++;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        if (i >= json.length() || json.charAt(i) != '[') return false;
        i++;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) i++;
        return i < json.length() && json.charAt(i) == ']';
    }

    public static boolean isEmailNotConfirmed(AuthResult result) {
        if (result == null || result.isSuccess()) return false;
        String msg = result.getErrorMessage();
        String code = result.getErrorCode();
        return (msg != null && (msg.toLowerCase().contains("email not confirmed") || msg.toLowerCase().contains("email_not_confirmed")))
            || (code != null && code.toLowerCase().contains("email_not_confirmed"));
    }

    public static boolean isInvalidCredentials(AuthResult result) {
        if (result == null || result.isSuccess()) return false;
        if (isEmailNotConfirmed(result)) return false;
        String msg = result.getErrorMessage();
        String code = result.getErrorCode();
        return (msg != null && (msg.toLowerCase().contains("invalid login credentials") || msg.toLowerCase().contains("invalid credentials")))
            || "invalid_grant".equalsIgnoreCase(code)
            || "invalid_credentials".equalsIgnoreCase(code);
    }

    public static boolean isUserAlreadyExists(AuthResult result) {
        if (result == null || result.isSuccess()) return false;
        String msg = result.getErrorMessage();
        String code = result.getErrorCode();
        return (msg != null && (msg.toLowerCase().contains("already registered") || msg.toLowerCase().contains("already exists")))
            || (code != null && (code.toLowerCase().contains("user_already_exists") || code.toLowerCase().contains("email_exists")));
    }

    public static boolean isNetworkError(AuthResult result) {
        if (result == null || result.isSuccess()) return false;
        return "NETWORK_ERROR".equals(result.getErrorCode()) || result.getStatusCode() == 0;
    }

    public enum LinkStatus {
        SUCCESS,
        INVALID_CLOUD_CREDENTIALS,
        NETWORK_ERROR,
        ALREADY_LINKED_TO_THIS_ACCOUNT,
        CONFLICT_CLOUD_ACCOUNT_IN_USE,
        CONFLICT_LOCAL_ACCOUNT_ALREADY_LINKED,
        LOCAL_USER_NOT_FOUND
    }

    public static class LinkResult {
        private final LinkStatus status;
        private final String message;
        private final String supabaseUserId;

        public LinkResult(LinkStatus status, String message, String supabaseUserId) {
            this.status = status;
            this.message = message;
            this.supabaseUserId = supabaseUserId;
        }

        public LinkStatus getStatus() { return status; }
        public String getMessage() { return message; }
        public String getSupabaseUserId() { return supabaseUserId; }
        public boolean isSuccess() { return status == LinkStatus.SUCCESS; }
    }

    private final String supabaseUrl;
    private final String supabaseKey;
    private final AuthTransport transport;
    private final boolean configured;
    private final UserService userService;

    public SupabaseAuthService() {
        this(CONFIG_FILE, null, new UserService());
    }

    public SupabaseAuthService(String configFilePath, AuthTransport customTransport, UserService userService) {
        this.userService = userService != null ? userService : new UserService();
        SupabaseEndpointConfig endpointConfig = SupabaseEndpointConfig.resolve(configFilePath);
        this.supabaseUrl = endpointConfig.getSupabaseUrl();
        this.supabaseKey = endpointConfig.getSupabaseKey();
        this.configured = endpointConfig.isConfigured();

        if (customTransport != null) {
            this.transport = req -> {
                SandboxTargetPolicy.validateUri(req.uri());
                return customTransport.send(req);
            };
        } else {
            GuardedTransport guardedTransport = new GuardedTransport();
            this.transport = req -> sendWithDiagnostics(guardedTransport, req);
        }
    }

    public SupabaseAuthService(String supabaseUrl, String supabaseKey, AuthTransport transport, UserService userService) {
        SupabaseEndpointConfig endpointConfig = SupabaseEndpointConfig.direct(supabaseUrl, supabaseKey);
        this.supabaseUrl = endpointConfig.getSupabaseUrl();
        this.supabaseKey = endpointConfig.getSupabaseKey();
        this.configured = endpointConfig.isConfigured();
        if (transport != null) {
            this.transport = req -> {
                SandboxTargetPolicy.validateUri(req.uri());
                return transport.send(req);
            };
        } else {
            GuardedTransport guardedTransport = new GuardedTransport();
            this.transport = req -> sendWithDiagnostics(guardedTransport, req);
        }
        this.userService = userService != null ? userService : new UserService();
    }

    private static HttpResponse<String> sendWithDiagnostics(GuardedTransport transport, HttpRequest request)
            throws IOException, InterruptedException {
        String path = request.uri().getPath();
        boolean trace = Boolean.getBoolean("falcon.auth.diagnostics")
                && (path.equals("/auth/v1/signup") || path.equals("/auth/v1/resend")
                    || path.equals("/auth/v1/verify")
                    || path.equals("/auth/v1/token") && "grant_type=password".equals(request.uri().getQuery()));
        try {
            HttpResponse<String> response = transport.send(request);
            if (trace) {
                String code = response.statusCode() >= 400 ? authErrorCode(response) : null;
                String category = switch (code == null ? "" : code) {
                    case "email_not_confirmed", "invalid_credentials", "invalid_grant", "user_banned", "otp_expired", "over_email_send_rate_limit",
                         "over_request_rate_limit", "email_address_not_authorized", "unexpected_failure" -> code;
                    default -> "-";
                };
                System.err.printf("[AUTH] %s %s HTTP %d %s%n", java.time.Instant.now(), path, response.statusCode(), category);
            }
            return response;
        } catch (IOException | InterruptedException e) {
            if (trace) System.err.printf("[AUTH] %s %s %s%n", java.time.Instant.now(), path, e.getClass().getSimpleName());
            throw e;
        }
    }

    public boolean isConfigured() {
        return configured;
    }

    public String getSupabaseUrl() {
        return supabaseUrl;
    }

    public String getSupabaseKey() {
        return supabaseKey;
    }

    public String getProjectRef() {
        if (supabaseUrl == null) return "UNCONFIGURED";
        try {
            URI uri = URI.create(supabaseUrl);
            String host = uri.getHost();
            if (host != null && host.endsWith(".supabase.co")) {
                return host.substring(0, host.indexOf(".supabase.co"));
            }
            return host != null ? host : "UNKNOWN";
        } catch (Exception e) {
            return "UNKNOWN";
        }
    }

    /**
     * Authenticate against Supabase GoTrue Auth with email and password.
     * Endpoint: POST /auth/v1/token?grant_type=password
     */
    public AuthResult signInWithPassword(String email, String password) {
        if (!configured) {
            return AuthResult.failure(0, "NOT_CONFIGURED", "Supabase authentication is not configured");
        }
        if (email == null || email.isBlank() || password == null || password.isEmpty()) {
            return AuthResult.failure(400, "VALIDATION_ERROR", "Email and password are required");
        }

        try {
            String endpoint = supabaseUrl + "/auth/v1/token?grant_type=password";
            String jsonPayload = String.format("{\"email\":%s,\"password\":%s}",
                escapeJson(email.trim()),
                escapeJson(password));

            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(20))
                .header("apikey", supabaseKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

            HttpResponse<String> response = transport.send(request);
            int code = response.statusCode();
            String body = response.body();

            if (code >= 200 && code < 300) {
                AuthSession session = parseAuthSession(body);
                if (session != null && session.getAccessToken() != null && session.getUser() != null) {
                    return AuthResult.success(code, session);
                } else {
                    return AuthResult.failure(code, "PARSE_ERROR", "Unexpected response structure from auth server");
                }
            } else {
                String errorMsg = extractErrorMessage(body, "Authentication failed (HTTP " + code + ")");
                String errCode = authErrorCode(response);
                return AuthResult.failure(code, errCode != null ? errCode : "AUTH_FAILED", errorMsg);
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return AuthResult.failure(0, "NETWORK_ERROR", "Failed to connect to Supabase Auth: " + e.getMessage());
        }
    }

    /**
     * Register a new account on Supabase GoTrue Auth.
     * Endpoint: POST /auth/v1/signup
     */
    public AuthResult signUp(String email, String password, String username) {
        if (!configured) {
            return AuthResult.failure(0, "NOT_CONFIGURED", "Supabase authentication is not configured");
        }
        if (email == null || email.isBlank() || password == null || password.isEmpty()) {
            return AuthResult.failure(400, "VALIDATION_ERROR", "Email and password are required");
        }

        try {
            String endpoint = supabaseUrl + "/auth/v1/signup";
            String dataPart = (username != null && !username.isBlank()) 
                ? String.format(",\"data\":{\"username\":%s}", escapeJson(username.trim()))
                : "";
            String jsonPayload = String.format("{\"email\":%s,\"password\":%s%s}",
                escapeJson(email.trim()),
                escapeJson(password),
                dataPart);

            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(20))
                .header("apikey", supabaseKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

            HttpResponse<String> response = transport.send(request);
            int code = response.statusCode();
            String body = response.body();

            if (code >= 200 && code < 300) {
                // Supabase hides existing accounts: when email confirmation is enabled and the
                // email is already registered, /signup returns 2xx with an obfuscated user whose
                // "identities" array is empty. Its id is NOT a real account id and must never be
                // persisted or linked. Report it as an existing-account failure instead.
                if (hasEmptyIdentities(body)) {
                    return AuthResult.failure(code, USER_ALREADY_EXISTS_CODE,
                        "User already registered");
                }
                AuthSession session = parseAuthSession(body);
                if (session != null && session.getUser() != null) {
                    return AuthResult.success(code, session);
                } else {
                    return AuthResult.failure(code, "PARSE_ERROR", "Registration succeeded but no user identity was returned");
                }
            } else {
                String errorMsg = extractErrorMessage(body, "Registration failed (HTTP " + code + ")");
                String errCode = extractJsonString(body, "error_code");
                if (errCode == null) errCode = extractJsonString(body, "code");
                if (errCode == null) errCode = extractJsonString(body, "error");
                return AuthResult.failure(code, errCode != null ? errCode : "SIGNUP_FAILED", errorMsg);
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return AuthResult.failure(0, "NETWORK_ERROR", "Failed to connect to Supabase Auth: " + e.getMessage());
        }
    }

    /**
     * Verifies the six-digit email OTP issued by signup or a signup resend.
     */
    public AuthResult verifyRegistrationCode(String email, String code) {
        if (email == null || email.isBlank() || code == null || !code.matches("[0-9]{" + REGISTRATION_OTP_LENGTH + "}")) {
            return AuthResult.failure(400, "VALIDATION_ERROR", "Enter the six-digit code from your email.");
        }
        return verifyOtp(email, code, "email");
    }

    /** Sends a verification request to Supabase Auth through the guarded transport. */
    public AuthResult verifyOtp(String email, String token, String type) {
        if (!configured) {
            return AuthResult.failure(0, "NOT_CONFIGURED", "Supabase authentication is not configured");
        }
        if (token == null || token.isBlank()) {
            return AuthResult.failure(400, "VALIDATION_ERROR", "Verification code is required");
        }

        try {
            String endpoint = supabaseUrl + "/auth/v1/verify";
            String verifyType = (type != null && !type.isBlank()) ? type.trim() : "signup";

            String jsonPayload;
            if (email != null && !email.isBlank()) {
                jsonPayload = String.format("{\"type\":%s,\"email\":%s,\"token\":%s}",
                    escapeJson(verifyType),
                    escapeJson(email.trim()),
                    escapeJson(token.trim()));
            } else {
                jsonPayload = String.format("{\"type\":%s,\"token_hash\":%s}",
                    escapeJson(verifyType),
                    escapeJson(token.trim()));
            }

            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(20))
                .header("apikey", supabaseKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

            HttpResponse<String> response = transport.send(request);
            int code = response.statusCode();
            String body = response.body();

            if (code >= 200 && code < 300) {
                AuthSession session = parseAuthSession(body);
                if (session != null && session.getUser() != null) {
                    return AuthResult.success(code, session);
                } else {
                    return AuthResult.failure(code, "PARSE_ERROR", "Verification succeeded but session/user could not be parsed");
                }
            } else {
                String errorMsg = extractErrorMessage(body, "Verification failed (HTTP " + code + ")");
                String errCode = extractJsonString(body, "error_code");
                if (errCode == null) errCode = extractJsonString(body, "code");
                if (errCode == null) errCode = extractJsonString(body, "error");
                return AuthResult.failure(code, errCode != null ? errCode : "VERIFY_FAILED", errorMsg);
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return AuthResult.failure(0, "NETWORK_ERROR", "Failed to connect to Supabase Auth: " + e.getMessage());
        }
    }

    /**
     * Resends a signup confirmation email/OTP via Supabase GoTrue Auth (POST /auth/v1/resend).
     */
    public AuthResult resendConfirmation(String email) {
        if (!configured) {
            return AuthResult.failure(0, "NOT_CONFIGURED", "Supabase authentication is not configured");
        }
        if (email == null || email.isBlank()) {
            return AuthResult.failure(400, "VALIDATION_ERROR", "Email is required to resend confirmation");
        }

        try {
            String endpoint = supabaseUrl + "/auth/v1/resend";
            String jsonPayload = String.format("{\"type\":\"signup\",\"email\":%s}",
                escapeJson(email.trim()));

            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(20))
                .header("apikey", supabaseKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

            HttpResponse<String> response = transport.send(request);
            int code = response.statusCode();
            String body = response.body();

            if (code >= 200 && code < 300) {
                return AuthResult.success(code, null);
            } else {
                String errorMsg = extractErrorMessage(body, "Failed to resend confirmation (HTTP " + code + ")");
                String errCode = extractJsonString(body, "error_code");
                if (errCode == null) errCode = extractJsonString(body, "code");
                if (errCode == null) errCode = extractJsonString(body, "error");
                AuthResult failure = AuthResult.failure(code,
                        response.headers().firstValue("x-sb-error-code").orElse(errCode != null ? errCode : "RESEND_FAILED"), errorMsg);
                failure.retryAfterSeconds = retryAfterSeconds(response);
                if (code == 429 && Boolean.getBoolean("falcon.auth.diagnostics")) {
                    ResendDelay delay = resendDelay(failure);
                    System.err.printf("[AUTH] %s resend scope=%s retry_after=%ds client_delay=%ds%n",
                            java.time.Instant.now(), delay.category(), failure.retryAfterSeconds, delay.seconds());
                }
                return failure;
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return AuthResult.failure(0, "NETWORK_ERROR", "Failed to connect to Supabase Auth: " + e.getMessage());
        }
    }

    /**
     * Refresh an existing session using a refresh token.
     * Endpoint: POST /auth/v1/token?grant_type=refresh_token
     */
    public AuthResult refreshToken(String refreshToken) {
        if (!configured) {
            return AuthResult.failure(0, "NOT_CONFIGURED", "Supabase authentication is not configured");
        }
        if (refreshToken == null || refreshToken.isBlank()) {
            return AuthResult.failure(400, "VALIDATION_ERROR", "Refresh token is required");
        }

        try {
            String endpoint = supabaseUrl + "/auth/v1/token?grant_type=refresh_token";
            String jsonPayload = String.format("{\"refresh_token\":%s}", escapeJson(refreshToken.trim()));

            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(20))
                .header("apikey", supabaseKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

            HttpResponse<String> response = transport.send(request);
            int code = response.statusCode();
            String body = response.body();

            if (code >= 200 && code < 300) {
                AuthSession session = parseAuthSession(body);
                if (session != null && session.getAccessToken() != null) {
                    return AuthResult.success(code, session);
                } else {
                    return AuthResult.failure(code, "PARSE_ERROR", "Invalid refresh response from server");
                }
            } else {
                String errorMsg = extractErrorMessage(body, "Token refresh failed (HTTP " + code + ")");
                String errCode = extractJsonString(body, "error_code");
                if (errCode == null) errCode = extractJsonString(body, "code");
                if (errCode == null) errCode = extractJsonString(body, "error");
                return AuthResult.failure(code, errCode != null ? errCode : "REFRESH_FAILED", errorMsg);
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return AuthResult.failure(0, "NETWORK_ERROR", "Failed to refresh token: " + e.getMessage());
        }
    }

    /**
     * Sign out on the Supabase GoTrue server.
     * Endpoint: POST /auth/v1/logout
     */
    public boolean signOut(String accessToken) {
        if (!configured || accessToken == null || accessToken.isBlank()) {
            return false;
        }

        try {
            String endpoint = supabaseUrl + "/auth/v1/logout";
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .timeout(Duration.ofSeconds(10))
                .header("apikey", supabaseKey)
                .header("Authorization", "Bearer " + accessToken.trim())
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();

            HttpResponse<String> response = transport.send(request);
            return response.statusCode() >= 200 && response.statusCode() < 300;
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Refreshes the currently active cloud session in SessionManager if tokens exist.
     * Resilient:
     * - If network is unavailable: keeps existing session tokens without wiping them.
     * - If server explicitly rejects token (revoked / expired HTTP 400): clears cloud tokens,
     *   leaving the local login session intact.
     */
    public boolean refreshActiveSession() {
        String currentRefresh = SessionManager.getRefreshToken();
        if (currentRefresh == null || currentRefresh.isBlank()) {
            return false;
        }

        AuthResult result = refreshToken(currentRefresh);
        if (result.isSuccess() && result.getSession() != null) {
            AuthSession session = result.getSession();
            String uid = session.getUser() != null ? session.getUser().getId() : SessionManager.getSupabaseUserId();
            SessionManager.updateCloudTokens(uid, session.getAccessToken(), session.getRefreshToken());
            return true;
        } else if (result.getStatusCode() == 400 || result.getStatusCode() == 401) {
            // Token is definitively invalid or revoked on server: clear cloud tokens to prevent stale auth attempts
            SessionManager.clearCloudTokens();
            return false;
        }
        // Network error or server 5xx: preserve existing session properties so user can retry later
        return false;
    }

    /**
     * Retrieves an active, valid access token from session.
     * If token is missing or expired, attempts to refresh it using refreshActiveSession().
     * Returns a valid access token or null if unlinked/unauthenticated/unrefreshable.
     */
    public String getOrRefreshAccessToken() {
        String token = SessionManager.getAccessToken();
        if (token == null || token.isBlank() || isJwtExpired(token)) {
            boolean refreshed = refreshActiveSession();
            if (refreshed) {
                token = SessionManager.getAccessToken();
            } else {
                token = null;
            }
        }
        return (token != null && !token.isBlank()) ? token : null;
    }

    public static boolean isJwtExpired(String token) {
        if (token == null || token.isBlank()) return true;
        String[] parts = token.split("\\.");
        if (parts.length < 2) return false;
        try {
            byte[] decoded = java.util.Base64.getUrlDecoder().decode(parts[1]);
            String payload = new String(decoded, java.nio.charset.StandardCharsets.UTF_8);
            long exp = extractJsonLong(payload, "exp", 0L);
            if (exp > 0) {
                long now = System.currentTimeMillis() / 1000L;
                return (exp - 30) <= now;
            }
        } catch (Exception ignored) {}
        return false;
    }

    /**
     * Explicit Account-Linking Flow:
     * Links an existing local SQLite user to a Supabase Cloud account.
     *
     * Rules enforced:
     * 1. Never links automatically by email match alone; requires explicit credentials.
     * 2. Authenticates with Supabase Cloud; aborts on invalid credentials or network error.
     * 3. Conflict Check A: If cloud account UUID is already linked to another local user in SQLite,
     *    rejects with CONFLICT_CLOUD_ACCOUNT_IN_USE.
     * 4. Conflict Check B: If the current local user is already linked to a different cloud account,
     *    rejects with CONFLICT_LOCAL_ACCOUNT_ALREADY_LINKED.
     * 5. If already linked to the EXACT same account, returns ALREADY_LINKED_TO_THIS_ACCOUNT (idempotent).
     * 6. On success: updates local SQLite users table and stores cloud tokens in SessionManager.
     */
    public LinkResult linkAccount(int localUserId, String cloudEmail, String cloudPassword) {
        try {
            User localUser = userService.findById(localUserId);
            if (localUser == null) {
                return new LinkResult(LinkStatus.LOCAL_USER_NOT_FOUND, "Local user not found (ID: " + localUserId + ")", null);
            }

            // Step 1: Explicit cloud authentication
            AuthResult authResult = signInWithPassword(cloudEmail, cloudPassword);
            if (!authResult.isSuccess()) {
                if ("NETWORK_ERROR".equals(authResult.getErrorCode())) {
                    return new LinkResult(LinkStatus.NETWORK_ERROR, authResult.getErrorMessage(), null);
                }
                return new LinkResult(LinkStatus.INVALID_CLOUD_CREDENTIALS, 
                    "Cloud authentication failed: " + authResult.getErrorMessage(), null);
            }

            AuthSession session = authResult.getSession();
            String cloudUid = session.getUser().getId();

            // Step 2: Idempotency check
            if (localUser.getSupabaseUserId() != null && localUser.getSupabaseUserId().equalsIgnoreCase(cloudUid)) {
                // Update tokens in session and return success
                SessionManager.updateCloudTokens(cloudUid, session.getAccessToken(), session.getRefreshToken());
                return new LinkResult(LinkStatus.ALREADY_LINKED_TO_THIS_ACCOUNT,
                    "Account is already linked to this cloud identity", cloudUid);
            }

            // Step 3: Conflict Check - is this local user already linked to a different cloud identity?
            if (localUser.getSupabaseUserId() != null && !localUser.getSupabaseUserId().isBlank()) {
                return new LinkResult(LinkStatus.CONFLICT_LOCAL_ACCOUNT_ALREADY_LINKED,
                    "Local account is already linked to a different Supabase account (" + localUser.getSupabaseUserId() + "). Unlink first.", null);
            }

            // Step 4: Conflict Check - is another local user already linked to this cloud identity?
            User conflictingUser = userService.findBySupabaseUserId(cloudUid);
            if (conflictingUser != null && conflictingUser.getId() != localUserId) {
                return new LinkResult(LinkStatus.CONFLICT_CLOUD_ACCOUNT_IN_USE,
                    "This Supabase cloud account is already linked to another local user ('" + conflictingUser.getUsername() + "')", null);
            }

            // Step 5: Clean linking - update database
            userService.updateSupabaseUserId(localUserId, cloudUid);
            userService.updateCloudSynced(localUserId, true);

            // Step 6: Store tokens in session
            SessionManager.updateCloudTokens(cloudUid, session.getAccessToken(), session.getRefreshToken());

            return new LinkResult(LinkStatus.SUCCESS, "Account linked successfully", cloudUid);

        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            return new LinkResult(LinkStatus.NETWORK_ERROR, "Database or linking error: " + e.getMessage(), null);
        }
    }

    /**
     * Explicit Account-Unlinking Flow:
     * Unlinks a local account from Supabase Cloud.
     */
    public boolean unlinkAccount(int localUserId) {
        try {
            userService.updateSupabaseUserId(localUserId, null);
            userService.updateCloudSynced(localUserId, false);
            SessionManager.clearCloudTokens();
            return true;
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            return false;
        }
    }

    // --- JSON Helpers (self-contained, robust, zero third-party dependencies) ---

    private AuthSession parseAuthSession(String json) {
        if (json == null) return null;
        String accessToken = extractJsonString(json, "access_token");
        String refreshToken = extractJsonString(json, "refresh_token");
        int expiresIn = extractJsonInt(json, "expires_in", 3600);

        String userObj = extractJsonObject(json, "user");
        AuthUser user = null;
        if (userObj != null) {
            String uid = extractJsonString(userObj, "id");
            String email = extractJsonString(userObj, "email");
            if (uid != null) {
                String metadata = extractJsonObject(userObj, "user_metadata");
                user = new AuthUser(uid, email, extractJsonString(metadata, "username"));
            }
        } else {
            // Some signup responses place id directly
            String uid = extractJsonString(json, "id");
            String email = extractJsonString(json, "email");
            if (uid != null) {
                user = new AuthUser(uid, email);
            }
        }

        return new AuthSession(accessToken, refreshToken, expiresIn, user);
    }

    private String extractErrorMessage(String json, String defaultMsg) {
        if (json == null) return defaultMsg;
        String desc = extractJsonString(json, "error_description");
        if (desc != null && !desc.isBlank()) return desc;

        String msg = extractJsonString(json, "msg");
        if (msg != null && !msg.isBlank()) return msg;

        String message = extractJsonString(json, "message");
        if (message != null && !message.isBlank()) return message;

        String error = extractJsonString(json, "error");
        if (error != null && !error.isBlank()) return error;

        return defaultMsg;
    }

    private static String authErrorCode(HttpResponse<String> response) {
        String code = response.headers().firstValue("x-sb-error-code").orElse(null);
        if (code == null) code = extractJsonString(response.body(), "error_code");
        if (code == null) code = extractJsonString(response.body(), "code");
        if (code == null) code = extractJsonString(response.body(), "error");
        return code;
    }

    public static String extractJsonString(String json, String key) {
        if (json == null || key == null) return null;
        String pattern = "\"" + key + "\"";
        int idx = json.indexOf(pattern);
        if (idx == -1) return null;

        int colon = json.indexOf(":", idx + pattern.length());
        if (colon == -1) return null;

        // Skip whitespace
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
                    if (c == 'n') sb.append('\n');
                    else if (c == 'r') sb.append('\r');
                    else if (c == 't') sb.append('\t');
                    else sb.append(c);
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    return sb.toString();
                } else {
                    sb.append(c);
                }
            }
        } else if (json.startsWith("null", start)) {
            return null;
        }
        return null;
    }

    public static int extractJsonInt(String json, String key, int defaultValue) {
        if (json == null || key == null) return defaultValue;
        String pattern = "\"" + key + "\"";
        int idx = json.indexOf(pattern);
        if (idx == -1) return defaultValue;

        int colon = json.indexOf(":", idx + pattern.length());
        if (colon == -1) return defaultValue;

        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        if (start >= json.length()) return defaultValue;

        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) {
            end++;
        }
        if (end > start) {
            try {
                return Integer.parseInt(json.substring(start, end));
            } catch (NumberFormatException ignored) {}
        }
        return defaultValue;
    }

    public static long extractJsonLong(String json, String key, long defaultValue) {
        if (json == null || key == null) return defaultValue;
        String pattern = "\"" + key + "\"";
        int idx = json.indexOf(pattern);
        if (idx == -1) return defaultValue;

        int colon = json.indexOf(":", idx + pattern.length());
        if (colon == -1) return defaultValue;

        int start = colon + 1;
        while (start < json.length() && Character.isWhitespace(json.charAt(start))) {
            start++;
        }
        if (start >= json.length()) return defaultValue;

        int end = start;
        while (end < json.length() && (Character.isDigit(json.charAt(end)) || json.charAt(end) == '-')) {
            end++;
        }
        if (end > start) {
            try {
                return Long.parseLong(json.substring(start, end));
            } catch (NumberFormatException ignored) {}
        }
        return defaultValue;
    }

    public static String extractJsonObject(String json, String key) {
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

    static String escapeJson(String s) {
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

    private static String normalizeUrl(String url) {
        if (url == null) return null;
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
