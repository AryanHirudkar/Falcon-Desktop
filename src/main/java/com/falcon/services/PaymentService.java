package com.falcon.services;

import com.falcon.app.FailureLog;

import com.falcon.models.User;
import com.falcon.models.PlanLimits;
import com.falcon.services.net.GuardedTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.*;
import java.util.regex.Pattern;

public class PaymentService {
    private static final Logger logger = LoggerFactory.getLogger(PaymentService.class);
    private static final Pattern UTC_TIMESTAMP_PATTERN = 
        Pattern.compile("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(?:\\.\\d+)?Z$");
    private static final BigDecimal EXPECTED_PRICE_INR = BigDecimal.valueOf(PlanLimits.PREMIUM_PRICE_INR);
    private static final String EXPECTED_CURRENCY = PlanLimits.PAYMENT_CURRENCY;

    private final GuardedTransport guardedTransport;
    private final String supabaseUrl;
    private final String supabaseAnonKey;
    private final SupabaseAuthService authService;
    private final UserService userService;

    public record PaymentSubmissionResult(
        boolean success,
        int statusCode,
        String errorCode,
        String message,
        Long requestId,
        String status,
        BigDecimal amount,
        String currency,
        String submittedAt
    ) {
        public static PaymentSubmissionResult success(long requestId, String status, BigDecimal amount, String currency, String submittedAt) {
            return new PaymentSubmissionResult(true, 200, null, "Payment request submitted successfully", requestId, status, amount, currency, submittedAt);
        }
        public static PaymentSubmissionResult failure(int statusCode, String errorCode, String message) {
            return new PaymentSubmissionResult(false, statusCode, errorCode, message, null, null, null, null, null);
        }
    }

    public record PaymentSyncResult(
        boolean success,
        int statusCode,
        String errorCode,
        String message,
        String status,
        boolean isPremium,
        String submittedAt,
        BigDecimal amount,
        String currency,
        String notes,
        boolean localStateUpdated,
        boolean paymentRequestsAvailable
    ) {
        public static PaymentSyncResult success(String status, boolean isPremium, String submittedAt, BigDecimal amount, String currency, String notes, boolean localStateUpdated) {
            return new PaymentSyncResult(true, 200, null, "Status synced successfully", status, isPremium, submittedAt, amount, currency, notes, localStateUpdated, true);
        }
        public static PaymentSyncResult failure(int statusCode, String errorCode, String message) {
            return new PaymentSyncResult(false, statusCode, errorCode, message, null, false, null, null, null, null, false, false);
        }
        public static PaymentSyncResult entitlementOnly(boolean isPremium) {
            return new PaymentSyncResult(true, 200, null, "Entitlement synced", isPremium ? "APPROVED" : "NO_REQUEST",
                    isPremium, null, null, null, null, true, false);
        }
    }

    public PaymentService(GuardedTransport guardedTransport, String supabaseUrl, String supabaseAnonKey,
                          SupabaseAuthService authService, UserService userService) {
        this.guardedTransport = guardedTransport != null ? guardedTransport : new GuardedTransport();
        this.supabaseUrl = supabaseUrl;
        this.supabaseAnonKey = supabaseAnonKey;
        this.authService = authService;
        this.userService = userService != null ? userService : new UserService();
    }

    public PaymentService(SupabaseStorageService storageService) {
        this(
            new GuardedTransport(),
            storageService != null ? storageService.getSupabaseUrl() : null,
            storageService != null ? storageService.getSupabaseKey() : null,
            new SupabaseAuthService(),
            new UserService()
        );
    }

    public PaymentService() {
        this(new SupabaseStorageService());
    }

    private boolean hasCloudConfiguration() {
        return supabaseUrl != null && !supabaseUrl.isBlank()
                && supabaseAnonKey != null && !supabaseAnonKey.isBlank();
    }

    /**
     * Validates that a timestamp string represents a syntactically valid ISO-8601 UTC instant ending in 'Z'.
     */
    public static boolean isValidUtcTimestamp(String timestamp) {
        if (timestamp == null || timestamp.isBlank()) {
            return false;
        }
        String trimmed = timestamp.trim();
        if (!trimmed.endsWith("Z") || !UTC_TIMESTAMP_PATTERN.matcher(trimmed).matches()) {
            return false;
        }
        try {
            Instant.parse(trimmed);
            return true;
        } catch (DateTimeParseException e) {
            return false;
        }
    }

    /**
     * Submits a 12-digit UPI transaction reference (UTR) for manual verification.
     * Strictly validates every required success field; never substitutes default values.
     */
    public PaymentSubmissionResult submitPaymentRequest(String utr) {
        String token = authService != null ? authService.getOrRefreshAccessToken() : null;
        if (token == null || token.isBlank()) {
            return PaymentSubmissionResult.failure(401, "NOT_AUTHENTICATED", "Active cloud session required to submit payment");
        }

        String cleanUtr = utr != null ? utr.trim() : "";
        if (!cleanUtr.matches("^[0-9]{12}$")) {
            return PaymentSubmissionResult.failure(400, "INVALID_UTR", "UTR must be exactly 12 numeric digits");
        }
        if (!hasCloudConfiguration()) {
            return PaymentSubmissionResult.failure(503, "NOT_CONFIGURED", "Payment cloud connection is unavailable");
        }

        try {
            String endpoint = supabaseUrl + "/rest/v1/rpc/submit_payment_request";
            String jsonPayload = "{\"p_utr\":\"" + escapeJson(cleanUtr) + "\"}";

            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .header("apikey", supabaseAnonKey)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

            HttpResponse<String> response = guardedTransport.send(request);

            if (response.statusCode() == 401 && authService != null && authService.refreshActiveSession()) {
                String refreshed = authService.getOrRefreshAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    HttpRequest retryReq = HttpRequest.newBuilder(URI.create(endpoint))
                        .header("apikey", supabaseAnonKey)
                        .header("Authorization", "Bearer " + refreshed)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .timeout(Duration.ofSeconds(15))
                        .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                        .build();
                    response = guardedTransport.send(retryReq);
                }
            }

            int code = response.statusCode();
            String body = response.body();

            if (code >= 200 && code < 300) {
                Object parsed;
                try {
                    parsed = Rfc8259Parser.parse(body);
                } catch (Rfc8259Parser.JsonParseException e) {
                    logger.error("JSON parse error on HTTP {} submit response", code);
                    FailureLog.exception("Parse payment submission", e);
                    return PaymentSubmissionResult.failure(code, "PARSE_ERROR", "Invalid JSON in response: " + e.getMessage());
                }

                if (!(parsed instanceof Map<?, ?> map)) {
                    logger.error("Malformed HTTP {} submit response: expected JSON object", code);
                    return PaymentSubmissionResult.failure(code, "VALIDATION_ERROR", "Response root is not an object");
                }

                // Strict validation: Every required field must exist with exact type; NO default fallbacks
                Object successObj = map.get("success");
                Object reqIdObj = map.get("request_id");
                Object statusObj = map.get("status");
                Object amountObj = map.get("amount");
                Object currencyObj = map.get("currency");
                Object submittedAtObj = map.get("submitted_at");

                if (!(successObj instanceof Boolean successBool) || !successBool) {
                    logger.error("Submit response missing or invalid 'success'");
                    return PaymentSubmissionResult.failure(code, "VALIDATION_ERROR", "Missing or invalid 'success' field");
                }

                if (!(reqIdObj instanceof BigDecimal reqIdDec)) {
                    logger.error("Submit response missing or invalid 'request_id'");
                    return PaymentSubmissionResult.failure(code, "VALIDATION_ERROR", "Missing or invalid 'request_id' field");
                }

                long requestId;
                try {
                    requestId = reqIdDec.longValueExact();
                } catch (ArithmeticException e) {
                    logger.error("Submit response request_id is not an exact long integer");
                    return PaymentSubmissionResult.failure(code, "VALIDATION_ERROR", "Server returned an invalid non-integral request ID: " + reqIdObj);
                }

                if (requestId <= 0) {
                    logger.error("Submit response contains invalid non-positive request_id: {}", requestId);
                    return PaymentSubmissionResult.failure(code, "VALIDATION_ERROR", "Invalid non-positive request_id: " + requestId);
                }

                if (!(statusObj instanceof String statusStr) || !"PENDING".equalsIgnoreCase(statusStr.trim())) {
                    logger.error("Submit response missing or invalid 'status'");
                    return PaymentSubmissionResult.failure(code, "VALIDATION_ERROR", "Expected status PENDING but got " + statusObj);
                }

                if (!(amountObj instanceof BigDecimal amountVal) || amountVal.compareTo(EXPECTED_PRICE_INR) != 0) {
                    logger.error("Submit response missing or invalid 'amount'");
                    return PaymentSubmissionResult.failure(code, "VALIDATION_ERROR", "Expected amount 49.00 but got " + amountObj);
                }

                if (!(currencyObj instanceof String currencyStr) || !EXPECTED_CURRENCY.equalsIgnoreCase(currencyStr.trim())) {
                    logger.error("Submit response missing or invalid 'currency'");
                    return PaymentSubmissionResult.failure(code, "VALIDATION_ERROR", "Expected currency INR but got " + currencyObj);
                }

                if (!(submittedAtObj instanceof String submittedAtStr) || submittedAtStr.isBlank()) {
                    logger.error("Submit response missing or invalid 'submitted_at'");
                    return PaymentSubmissionResult.failure(code, "VALIDATION_ERROR", "Missing or invalid 'submitted_at' timestamp");
                }

                String cleanSubmittedAt = submittedAtStr.trim();
                if (!isValidUtcTimestamp(cleanSubmittedAt)) {
                    logger.error("Submit response contains invalid ISO-8601 UTC timestamp ending in 'Z'");
                    return PaymentSubmissionResult.failure(code, "VALIDATION_ERROR", "Invalid ISO-8601 UTC timestamp in response: " + cleanSubmittedAt);
                }

                return PaymentSubmissionResult.success(requestId, "PENDING", amountVal, EXPECTED_CURRENCY, cleanSubmittedAt);
            } else {
                return mapPostgresError(code, body);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PaymentSubmissionResult.failure(0, "INTERRUPTED", "Request was interrupted");
        } catch (IOException e) {
            FailureLog.exception("Network error submitting payment request", e);
            return PaymentSubmissionResult.failure(0, "NETWORK_ERROR", "Network connection failed: " + e.getMessage());
        } catch (Exception e) {
            FailureLog.exception("Unexpected error submitting payment request", e);
            return PaymentSubmissionResult.failure(0, "INTERNAL_ERROR", "Unexpected error: " + e.getMessage());
        }
    }

    /**
     * Authoritatively synchronizes local SQLite entitlement with Supabase backend.
     * Retains local state on network error, malformed JSON, or ambiguous response.
     */
    public PaymentSyncResult syncPaymentStatus(int localUserId) {
        String token = authService != null ? authService.getOrRefreshAccessToken() : null;
        if (token == null || token.isBlank()) {
            logger.warn("Cannot sync payment status: no active Supabase session");
            return PaymentSyncResult.failure(401, "NOT_AUTHENTICATED", "No active cloud session");
        }
        if (!Objects.equals(SessionManager.getCurrentUserId(), localUserId)) return sessionChanged();
        if (!hasCloudConfiguration()) {
            return PaymentSyncResult.failure(503, "NOT_CONFIGURED", "Payment cloud connection is unavailable");
        }

        try {
            String endpoint = supabaseUrl + "/rest/v1/rpc/get_my_payment_status";
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                .header("apikey", supabaseAnonKey)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .timeout(Duration.ofSeconds(15))
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build();

            HttpResponse<String> response = guardedTransport.send(request);
            String activeToken = token;

            if (response.statusCode() == 401 && authService != null && authService.refreshActiveSession()) {
                String refreshed = authService.getOrRefreshAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    if (!Objects.equals(SessionManager.getCurrentUserId(), localUserId)) return sessionChanged();
                    activeToken = refreshed;
                    HttpRequest retryReq = HttpRequest.newBuilder(URI.create(endpoint))
                        .header("apikey", supabaseAnonKey)
                        .header("Authorization", "Bearer " + activeToken)
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .timeout(Duration.ofSeconds(15))
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build();
                    response = guardedTransport.send(retryReq);
                }
            }

            if (!Objects.equals(SessionManager.getCurrentUserId(), localUserId)) return sessionChanged();
            if (response.statusCode() == 404) {
                logger.info("get_my_payment_status RPC unavailable (HTTP 404); falling back to user_entitlements table");
                return syncEntitlementFromTable(localUserId, activeToken);
            }

            if (response.statusCode() != 200) {
                logger.warn("get_my_payment_status returned HTTP {}: retaining local state", response.statusCode());
                return PaymentSyncResult.failure(response.statusCode(), "HTTP_ERROR", "Server returned HTTP " + response.statusCode());
            }

            Object parsed;
            try {
                parsed = Rfc8259Parser.parse(response.body());
            } catch (Rfc8259Parser.JsonParseException e) {
                FailureLog.exception("RFC 8259 parse failure on payment status response", e);
                return PaymentSyncResult.failure(200, "PARSE_ERROR", "Invalid JSON: " + e.getMessage());
            }

            if (!(parsed instanceof Map<?, ?> map)) {
                logger.error("Unexpected JSON root: expected object, got {}", parsed != null ? parsed.getClass().getName() : "null");
                return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Root element is not an object");
            }

            Object statusObj = map.get("status");
            Object isPremiumObj = map.get("is_premium");

            if (!(statusObj instanceof String statusStr) || !(isPremiumObj instanceof Boolean isPremiumBool)) {
                logger.error("Missing or invalid field types");
                return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "status must be String and is_premium must be Boolean");
            }

            String status = statusStr.trim();
            boolean isPremium = isPremiumBool;
            String submittedAt = null;
            BigDecimal amount = null;
            String currency = null;

            // Strict notes type validation: must be String or null (reject non-string types)
            Object rawNotes = map.get("notes");
            if (rawNotes != null && !(rawNotes instanceof String)) {
                logger.error("Field 'notes' is not a String: {}", rawNotes.getClass().getName());
                return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Field 'notes' must be String or null");
            }
            String notes = (String) rawNotes;

            if ("NO_REQUEST".equalsIgnoreCase(status)) {
                if (isPremium) {
                    logger.error("Inconsistent payment response: status=NO_REQUEST but is_premium=true");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "NO_REQUEST requires is_premium=false");
                }
                if (map.get("amount") != null || map.get("currency") != null || map.get("submitted_at") != null || notes != null) {
                    logger.error("Inconsistent payment response: status=NO_REQUEST but fields are not all null");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "NO_REQUEST requires amount, currency, submitted_at, and notes to be null");
                }
                logger.info("Authoritative status NO_REQUEST: setting user {} to standard", localUserId);
                userService.cancelPremium(localUserId);
                return PaymentSyncResult.success("NO_REQUEST", false, null, null, null, null, true);
            } else if ("APPROVED".equalsIgnoreCase(status)) {
                // Strict two-form validation for APPROVED:
                // Form 1: Grandfathered/Administrative Entitlement (all 4 payment fields must be strictly null)
                // Form 2: Payment-Backed APPROVED (all 4 payment fields must be valid and nonblank)
                boolean allPaymentFieldsNull = (map.get("amount") == null && map.get("currency") == null && map.get("submitted_at") == null && notes == null);
                boolean allPaymentFieldsPresent = (map.get("amount") != null && map.get("currency") != null && map.get("submitted_at") != null && notes != null);

                if (allPaymentFieldsNull) {
                    if (!isPremium) return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Missing approved payment details");
                    // Grandfathered / Administrative Premium account
                    logger.info("Authoritative grandfathered/admin Premium entitlement active for user {}", localUserId);
                    userService.upgradeToPremium(localUserId);
                    return PaymentSyncResult.success("APPROVED", true, null, null, null, null, true);
                } else if (allPaymentFieldsPresent) {
                    // Payment-backed APPROVED: strictly validate each field
                    Object amtObj = map.get("amount");
                    Object curObj = map.get("currency");
                    Object subObj = map.get("submitted_at");

                    if (!(amtObj instanceof BigDecimal amtVal) || amtVal.compareTo(EXPECTED_PRICE_INR) != 0) {
                        logger.error("Invalid or missing amount for payment-backed APPROVED");
                        return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Expected amount 49.00 for payment-backed APPROVED");
                    }
                    amount = amtVal;

                    if (!(curObj instanceof String curVal) || !EXPECTED_CURRENCY.equalsIgnoreCase(curVal.trim())) {
                        logger.error("Invalid or missing currency for payment-backed APPROVED");
                        return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Expected currency INR for payment-backed APPROVED");
                    }
                    currency = EXPECTED_CURRENCY;

                    if (!(subObj instanceof String subStr) || !isValidUtcTimestamp(subStr.trim())) {
                        logger.error("Invalid or missing UTC submitted_at for payment-backed APPROVED");
                        return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Invalid UTC submitted_at timestamp for payment-backed APPROVED");
                    }
                    submittedAt = subStr.trim();

                    if (notes.trim().isEmpty()) {
                        logger.error("Payment-backed APPROVED contains empty/blank notes");
                        return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Payment-backed APPROVED requires mandatory nonblank notes");
                    }

                    if (isPremium) userService.upgradeToPremium(localUserId);
                    else userService.cancelPremium(localUserId);
                    return PaymentSyncResult.success("APPROVED", isPremium, submittedAt, amount, currency, notes.trim(), true);
                } else {
                    // Contradictory or partial payment details!
                    logger.error("APPROVED response has partial/contradictory payment fields");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "APPROVED response must have either all payment fields null (grandfathered) or all valid non-null (payment-backed)");
                }
            } else if ("PENDING".equalsIgnoreCase(status)) {
                if (isPremium) {
                    logger.error("Inconsistent payment response: status=PENDING but is_premium=true");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "PENDING status requires is_premium=false");
                }
                if (notes != null) {
                    logger.error("Inconsistent payment response: status=PENDING but notes is non-null");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "PENDING status requires notes to be null");
                }

                Object amtObj = map.get("amount");
                Object curObj = map.get("currency");
                Object subObj = map.get("submitted_at");

                if (!(amtObj instanceof BigDecimal amtVal) || amtVal.compareTo(EXPECTED_PRICE_INR) != 0) {
                    logger.error("Status response has missing or invalid amount for PENDING");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Invalid or missing amount for PENDING: " + amtObj);
                }
                amount = amtVal;

                if (!(curObj instanceof String curVal) || !EXPECTED_CURRENCY.equalsIgnoreCase(curVal.trim())) {
                    logger.error("Status response has missing or invalid currency for PENDING");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Invalid or missing currency for PENDING: " + curObj);
                }
                currency = EXPECTED_CURRENCY;

                if (!(subObj instanceof String subStr) || !isValidUtcTimestamp(subStr.trim())) {
                    logger.error("Status response has missing or invalid UTC submitted_at for PENDING");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Invalid or missing submitted_at timestamp for PENDING: " + subObj);
                }
                submittedAt = subStr.trim();

                logger.info("Authoritative status PENDING: setting user {} to standard", localUserId);
                userService.cancelPremium(localUserId);
                return PaymentSyncResult.success("PENDING", false, submittedAt, amount, currency, null, true);
            } else if ("REJECTED".equalsIgnoreCase(status)) {
                if (isPremium) {
                    logger.error("Inconsistent payment response: status=REJECTED but is_premium=true");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "REJECTED status requires is_premium=false");
                }
                if (notes == null || notes.trim().isEmpty()) {
                    logger.error("Inconsistent payment response: status=REJECTED but notes is null or blank");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "REJECTED status requires mandatory nonblank notes explaining rejection");
                }

                Object amtObj = map.get("amount");
                Object curObj = map.get("currency");
                Object subObj = map.get("submitted_at");

                if (!(amtObj instanceof BigDecimal amtVal) || amtVal.compareTo(EXPECTED_PRICE_INR) != 0) {
                    logger.error("Status response has missing or invalid amount for REJECTED");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Invalid or missing amount for REJECTED: " + amtObj);
                }
                amount = amtVal;

                if (!(curObj instanceof String curVal) || !EXPECTED_CURRENCY.equalsIgnoreCase(curVal.trim())) {
                    logger.error("Status response has missing or invalid currency for REJECTED");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Invalid or missing currency for REJECTED: " + curObj);
                }
                currency = EXPECTED_CURRENCY;

                if (!(subObj instanceof String subStr) || !isValidUtcTimestamp(subStr.trim())) {
                    logger.error("Status response has missing or invalid UTC submitted_at for REJECTED");
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Invalid or missing submitted_at timestamp for REJECTED: " + subObj);
                }
                submittedAt = subStr.trim();

                logger.info("Authoritative status REJECTED: setting user {} to standard", localUserId);
                userService.cancelPremium(localUserId);
                return PaymentSyncResult.success("REJECTED", false, submittedAt, amount, currency, notes.trim(), true);
            } else {
                logger.error("Unrecognized payment status");
                return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Unrecognized status: " + status);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PaymentSyncResult.failure(0, "INTERRUPTED", "Status sync interrupted");
        } catch (IOException e) {
            FailureLog.exception("Network error during payment status sync", e);
            return PaymentSyncResult.failure(0, "NETWORK_ERROR", "Network connection failed: " + e.getMessage());
        } catch (SQLException e) {
            FailureLog.exception("Database error updating local entitlement", e);
            return PaymentSyncResult.failure(0, "DATABASE_ERROR", "SQLite error: " + e.getMessage());
        } catch (Exception e) {
            FailureLog.exception("Unexpected error syncing payment status", e);
            return PaymentSyncResult.failure(0, "INTERNAL_ERROR", "Unexpected error: " + e.getMessage());
        }
    }

    private PaymentSyncResult sessionChanged() {
        return PaymentSyncResult.failure(401, "SESSION_CHANGED", "The active Falcon account changed. Check status again.");
    }

    private PaymentSyncResult syncEntitlementFromTable(int localUserId, String activeToken) {
        if (supabaseUrl == null || supabaseUrl.isBlank() || supabaseAnonKey == null || supabaseAnonKey.isBlank()) {
            return PaymentSyncResult.failure(503, "NOT_CONFIGURED", "Supabase URL or key not configured");
        }
        try {
            User localUser = userService.findById(localUserId);
            String uid = localUser == null ? null : localUser.getSupabaseUserId();
            if (uid == null || uid.isBlank()) {
                logger.warn("Cannot sync user_entitlements: user {} has no Supabase user ID", localUserId);
                return PaymentSyncResult.failure(400, "MISSING_CLOUD_ID", "No linked Supabase user ID");
            }
            String endpoint = supabaseUrl + "/rest/v1/user_entitlements?supabase_user_id=eq."
                    + URLEncoder.encode(uid.trim(), StandardCharsets.UTF_8)
                    + "&select=is_premium&limit=1";
            String currentToken = activeToken;
            HttpRequest request = HttpRequest.newBuilder(URI.create(endpoint))
                    .header("apikey", supabaseAnonKey)
                    .header("Authorization", "Bearer " + currentToken)
                    .header("Accept", "application/json")
                    .timeout(Duration.ofSeconds(15))
                    .GET()
                    .build();
            HttpResponse<String> response = guardedTransport.send(request);
            if (response.statusCode() == 401 && authService != null && authService.refreshActiveSession()) {
                String refreshed = authService.getOrRefreshAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    if (!Objects.equals(SessionManager.getCurrentUserId(), localUserId)) return sessionChanged();
                    currentToken = refreshed;
                    HttpRequest retryReq = HttpRequest.newBuilder(URI.create(endpoint))
                            .header("apikey", supabaseAnonKey)
                            .header("Authorization", "Bearer " + currentToken)
                            .header("Accept", "application/json")
                            .timeout(Duration.ofSeconds(15))
                            .GET()
                            .build();
                    response = guardedTransport.send(retryReq);
                }
            }
            if (response.statusCode() != 200) {
                logger.warn("user_entitlements query returned HTTP {}: retaining local state", response.statusCode());
                return PaymentSyncResult.failure(response.statusCode(), "HTTP_ERROR",
                        "Entitlement lookup returned HTTP " + response.statusCode());
            }
            Object parsed;
            try {
                parsed = Rfc8259Parser.parse(response.body());
            } catch (Rfc8259Parser.JsonParseException e) {
                FailureLog.exception("RFC 8259 parse failure on user_entitlements response", e);
                return PaymentSyncResult.failure(200, "PARSE_ERROR", "Invalid JSON: " + e.getMessage());
            }
            if (!(parsed instanceof List<?> rows)) {
                return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Expected array from user_entitlements");
            }
            boolean isPremium = false;
            if (!rows.isEmpty()) {
                Object first = rows.get(0);
                if (!(first instanceof Map<?, ?> rowMap) || !(rowMap.get("is_premium") instanceof Boolean premBool)) {
                    return PaymentSyncResult.failure(200, "VALIDATION_ERROR", "Invalid entitlement row format");
                }
                isPremium = premBool;
            }
            if (!Objects.equals(SessionManager.getCurrentUserId(), localUserId)) return sessionChanged();
            if (isPremium) {
                userService.upgradeToPremium(localUserId);
                logger.info("Synchronized Premium entitlement from user_entitlements for user {}", localUserId);
                return PaymentSyncResult.entitlementOnly(true);
            }
            userService.cancelPremium(localUserId);
            logger.info("Synchronized Free entitlement from user_entitlements for user {}", localUserId);
            return PaymentSyncResult.entitlementOnly(false);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PaymentSyncResult.failure(0, "INTERRUPTED", "Entitlement sync interrupted");
        } catch (IOException e) {
            FailureLog.exception("Network error syncing user_entitlements", e);
            return PaymentSyncResult.failure(0, "NETWORK_ERROR", "Network connection failed: " + e.getMessage());
        } catch (SQLException e) {
            FailureLog.exception("Database error updating local entitlement", e);
            return PaymentSyncResult.failure(0, "DATABASE_ERROR", "SQLite error: " + e.getMessage());
        } catch (Exception e) {
            FailureLog.exception("Unexpected error syncing user_entitlements", e);
            return PaymentSyncResult.failure(0, "INTERNAL_ERROR", "Unexpected error: " + e.getMessage());
        }
    }

    private PaymentSubmissionResult mapPostgresError(int httpCode, String body) {
        String rawMsg = "";
        String detail = "";
        String code = "";

        if (body != null && !body.isBlank()) {
            try {
                Object errParsed = Rfc8259Parser.parse(body);
                if (errParsed instanceof Map<?, ?> errMap) {
                    if (errMap.get("message") instanceof String m) rawMsg = m;
                    if (errMap.get("details") instanceof String d) detail = d;
                    if (errMap.get("code") instanceof String c) code = c;
                }
            } catch (Exception ignored) {}
        }

        String combined = (rawMsg + " " + detail).toUpperCase();

        // 1. Explicit check for Duplicate UTR:
        if (combined.contains("DUPLICATE_UTR") 
                || combined.contains("UQ_PAYMENT_REQUESTS_UTR") 
                || combined.contains("KEY (UTR)")
                || combined.contains("ALREADY BEEN SUBMITTED")) {
            return PaymentSubmissionResult.failure(httpCode, "DUPLICATE_UTR", 
                "This 12-digit UTR has already been registered. If you made a new payment, please enter the new UTR from your bank receipt.");
        }

        // 2. Explicit check for Pending Request:
        if (combined.contains("ALREADY_PENDING") 
                || combined.contains("UQ_PAYMENT_REQUESTS_PENDING_USER") 
                || combined.contains("ALREADY PENDING")) {
            return PaymentSubmissionResult.failure(httpCode, "ALREADY_PENDING", 
                "You already have a payment request pending verification. Please wait for administrator approval.");
        }

        // 3. Explicit check for Already Premium:
        if (combined.contains("ALREADY_PREMIUM") 
                || combined.contains("ALREADY HAS AN ACTIVE PREMIUM")) {
            return PaymentSubmissionResult.failure(httpCode, "ALREADY_PREMIUM", 
                "Your account is already upgraded to Premium. No additional payment is required.");
        }

        // 4. Explicit check for Invalid UTR format:
        if (combined.contains("INVALID_UTR") 
                || combined.contains("EXACTLY 12 NUMERIC")
                || combined.contains("CHK_PAYMENT_REQUESTS_UTR_FORMAT")) {
            return PaymentSubmissionResult.failure(httpCode, "INVALID_UTR", 
                "The UTR must consist of exactly 12 numeric digits. Please check your UPI payment receipt.");
        }

        // 5. Authentication check:
        if (combined.contains("AUTH_REQUIRED") || httpCode == 401) {
            return PaymentSubmissionResult.failure(httpCode, "NOT_AUTHENTICATED", 
                "Your session has expired. Please sign in again to submit your payment.");
        }

        // 6. Generic SQLSTATE 23505 fallback:
        if ("23505".equals(code) || combined.contains("23505")) {
            logger.warn("Unresolved 23505 unique violation in payment submission");
            return PaymentSubmissionResult.failure(httpCode, "CONFLICT", 
                "Payment request conflict: a request with this UTR or a pending request for your account already exists.");
        }

        // 7. General fallback:
        String fallbackMsg = !rawMsg.isBlank() ? rawMsg : ("Submission failed (HTTP " + httpCode + ")");
        return PaymentSubmissionResult.failure(httpCode, !code.isBlank() ? code : "RPC_ERROR", fallbackMsg);
    }

    private static String escapeJson(String raw) {
        if (raw == null) return "";
        return raw.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    // ============================================================
    // STRICT RFC 8259 RECURSIVE-DESCENT JSON PARSER
    // ============================================================

    public static class Rfc8259Parser {
        public static class JsonParseException extends Exception {
            public JsonParseException(String msg) { super(msg); }
        }

        public static Object parse(String json) throws JsonParseException {
            if (json == null) throw new JsonParseException("JSON input is null");
            Rfc8259Parser parser = new Rfc8259Parser(json);
            Object root = parser.parseValue();
            parser.skipWhitespace();
            if (parser.pos < parser.src.length()) {
                throw new JsonParseException("Unexpected trailing character at pos " + parser.pos);
            }
            return root;
        }

        private final String src;
        private int pos = 0;

        private Rfc8259Parser(String src) { this.src = src; }

        private Object parseValue() throws JsonParseException {
            skipWhitespace();
            if (pos >= src.length()) throw new JsonParseException("Unexpected end of input");
            char c = src.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't', 'f' -> parseBoolean();
                case 'n' -> parseNull();
                default -> {
                    if (c == '-' || (c >= '0' && c <= '9')) yield parseNumber();
                    throw new JsonParseException("Unexpected character '" + c + "' at pos " + pos);
                }
            };
        }

        private Map<String, Object> parseObject() throws JsonParseException {
            expect('{');
            Map<String, Object> map = new LinkedHashMap<>();
            Set<String> seenKeys = new HashSet<>();
            skipWhitespace();
            if (peek('}')) { pos++; return map; }

            while (true) {
                skipWhitespace();
                if (!peek('"')) throw new JsonParseException("Expected string key at pos " + pos);
                String key = parseString();
                if (!seenKeys.add(key)) {
                    throw new JsonParseException("Duplicate key '" + key + "' at pos " + pos);
                }
                skipWhitespace();
                expect(':');
                Object val = parseValue();
                map.put(key, val);

                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    skipWhitespace();
                    if (peek('}')) throw new JsonParseException("Trailing comma in object at pos " + pos);
                } else if (peek('}')) {
                    pos++;
                    break;
                } else {
                    throw new JsonParseException("Expected ',' or '}' in object at pos " + pos);
                }
            }
            return map;
        }

        private List<Object> parseArray() throws JsonParseException {
            expect('[');
            List<Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) { pos++; return list; }

            while (true) {
                list.add(parseValue());
                skipWhitespace();
                if (peek(',')) {
                    pos++;
                    skipWhitespace();
                    if (peek(']')) throw new JsonParseException("Trailing comma in array at pos " + pos);
                } else if (peek(']')) {
                    pos++;
                    break;
                } else {
                    throw new JsonParseException("Expected ',' or ']' in array at pos " + pos);
                }
            }
            return list;
        }

        private String parseString() throws JsonParseException {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') return sb.toString();
                if (c < 0x20) {
                    throw new JsonParseException("Unescaped control character 0x" + Integer.toHexString(c) + " at pos " + (pos - 1));
                }
                if (c == '\\') {
                    if (pos >= src.length()) throw new JsonParseException("Unterminated escape sequence");
                    char esc = src.charAt(pos++);
                    switch (esc) {
                        case '"' -> sb.append('"');
                        case '\\' -> sb.append('\\');
                        case '/' -> sb.append('/');
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> {
                            char primary = parseHexQuad();
                            if (Character.isHighSurrogate(primary)) {
                                if (pos + 2 <= src.length() && src.charAt(pos) == '\\' && src.charAt(pos + 1) == 'u') {
                                    pos += 2;
                                    char secondary = parseHexQuad();
                                    if (Character.isLowSurrogate(secondary)) {
                                        sb.append(primary).append(secondary);
                                    } else {
                                        throw new JsonParseException("Expected low surrogate after high surrogate in Unicode escape at pos " + (pos - 6));
                                    }
                                } else {
                                    throw new JsonParseException("Unpaired high surrogate in Unicode escape at pos " + (pos - 6));
                                }
                            } else if (Character.isLowSurrogate(primary)) {
                                throw new JsonParseException("Unpaired low surrogate in Unicode escape at pos " + (pos - 6));
                            } else {
                                sb.append(primary);
                            }
                        }
                        default -> throw new JsonParseException("Invalid escape sequence \\" + esc);
                    }
                } else {
                    // Raw character: Validate unescaped UTF-16 surrogates
                    if (Character.isHighSurrogate(c)) {
                        if (pos < src.length()) {
                            char next = src.charAt(pos);
                            if (Character.isLowSurrogate(next)) {
                                sb.append(c).append(next);
                                pos++;
                            } else {
                                throw new JsonParseException("Unpaired raw high surrogate at pos " + (pos - 1));
                            }
                        } else {
                            throw new JsonParseException("Unpaired raw high surrogate at end of string at pos " + (pos - 1));
                        }
                    } else if (Character.isLowSurrogate(c)) {
                        throw new JsonParseException("Unpaired raw low surrogate at pos " + (pos - 1));
                    } else {
                        sb.append(c);
                    }
                }
            }
            throw new JsonParseException("Unterminated string");
        }

        private char parseHexQuad() throws JsonParseException {
            if (pos + 4 > src.length()) throw new JsonParseException("Truncated Unicode escape at pos " + pos);
            String hex = src.substring(pos, pos + 4);
            pos += 4;
            for (int i = 0; i < 4; i++) {
                char h = hex.charAt(i);
                if (!((h >= '0' && h <= '9') || (h >= 'a' && h <= 'f') || (h >= 'A' && h <= 'F'))) {
                    throw new JsonParseException("Invalid character in Unicode escape: \\u" + hex);
                }
            }
            return (char) Integer.parseInt(hex, 16);
        }

        private Boolean parseBoolean() throws JsonParseException {
            if (src.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (src.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            throw new JsonParseException("Invalid boolean literal at pos " + pos);
        }

        private Object parseNull() throws JsonParseException {
            if (src.startsWith("null", pos)) { pos += 4; return null; }
            throw new JsonParseException("Invalid null literal at pos " + pos);
        }

        private BigDecimal parseNumber() throws JsonParseException {
            int start = pos;
            if (peek('-')) pos++;

            if (pos >= src.length()) throw new JsonParseException("Invalid number at pos " + start);
            char c = src.charAt(pos++);
            if (c == '0') {
                if (pos < src.length() && isAsciiDigit(src.charAt(pos))) {
                    throw new JsonParseException("Leading zero in number at pos " + start);
                }
            } else if (c >= '1' && c <= '9') {
                while (pos < src.length() && isAsciiDigit(src.charAt(pos))) pos++;
            } else {
                throw new JsonParseException("Expected digit at pos " + (pos - 1));
            }

            if (pos < src.length() && src.charAt(pos) == '.') {
                pos++;
                if (pos >= src.length() || !isAsciiDigit(src.charAt(pos))) {
                    throw new JsonParseException("Expected digit after decimal point at pos " + pos);
                }
                while (pos < src.length() && isAsciiDigit(src.charAt(pos))) pos++;
            }

            if (pos < src.length() && (src.charAt(pos) == 'e' || src.charAt(pos) == 'E')) {
                pos++;
                if (pos < src.length() && (src.charAt(pos) == '+' || src.charAt(pos) == '-')) pos++;
                if (pos >= src.length() || !isAsciiDigit(src.charAt(pos))) {
                    throw new JsonParseException("Expected digit in exponent at pos " + pos);
                }
                while (pos < src.length() && isAsciiDigit(src.charAt(pos))) pos++;
            }

            String numStr = src.substring(start, pos);
            try {
                return new BigDecimal(numStr);
            } catch (NumberFormatException e) {
                throw new JsonParseException("Invalid number format '" + numStr + "': " + e.getMessage());
            }
        }

        private static boolean isAsciiDigit(char c) {
            return c >= '0' && c <= '9';
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') pos++;
                else break;
            }
        }

        private boolean peek(char c) {
            return pos < src.length() && src.charAt(pos) == c;
        }

        private void expect(char c) throws JsonParseException {
            if (pos >= src.length() || src.charAt(pos) != c) {
                throw new JsonParseException("Expected '" + c + "' at pos " + pos + " but got " + (pos < src.length() ? "'" + src.charAt(pos) + "'" : "EOF"));
            }
            pos++;
        }
    }
}
