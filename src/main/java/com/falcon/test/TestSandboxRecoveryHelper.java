package com.falcon.test;

import com.falcon.services.net.GuardedTransport;
import com.falcon.services.net.SandboxGuardViolation;
import com.falcon.services.net.SandboxTargetPolicy;

import javax.net.ssl.SSLSession;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.Flow;

/**
 * Offline regression suite for SandboxRecoveryHelper.
 * Tests URL validation, pre-socket host guards, token extraction,
 * mocked transport verification, error responses, and password update logic.
 * Zero network requests issued.
 */
public class TestSandboxRecoveryHelper {

    private static int passed = 0;
    private static int failed = 0;

    private static void assertTrue(String message, boolean condition) {
        if (condition) {
            passed++;
            System.out.println("  [PASS] " + message);
        } else {
            failed++;
            System.err.println("  [FAIL] " + message);
        }
    }

    private static <T> HttpResponse<T> mockResponse(int statusCode, T body) {
        return new HttpResponse<>() {
            @Override public int statusCode() { return statusCode; }
            @Override public HttpRequest request() { return null; }
            @Override public Optional<HttpResponse<T>> previousResponse() { return Optional.empty(); }
            @Override public HttpHeaders headers() {
                return HttpHeaders.of(Collections.emptyMap(), (k, v) -> true);
            }
            @Override public T body() { return body; }
            @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
            @Override public URI uri() { return URI.create(SandboxRecoveryHelper.EXPECTED_URL); }
            @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
        };
    }

    @FunctionalInterface
    private interface MockResponseHandler {
        HttpResponse<String> handle(HttpRequest request);
    }

    private static GuardedTransport createMockTransport(MockResponseHandler handler) {
        return new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override
            @SuppressWarnings("unchecked")
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> responseBodyHandler) {
                return (HttpResponse<T>) handler.handle(request);
            }
        });
    }

    private static String extractRequestBody(HttpRequest request) {
        if (request == null || request.bodyPublisher().isEmpty()) return "";
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        Flow.Subscriber<ByteBuffer> subscriber = new Flow.Subscriber<>() {
            @Override public void onSubscribe(Flow.Subscription subscription) {
                subscription.request(Long.MAX_VALUE);
            }
            @Override public void onNext(ByteBuffer item) {
                byte[] bytes = new byte[item.remaining()];
                item.get(bytes);
                baos.write(bytes, 0, bytes.length);
            }
            @Override public void onError(Throwable throwable) {}
            @Override public void onComplete() {}
        };
        request.bodyPublisher().get().subscribe(subscriber);
        return baos.toString(StandardCharsets.UTF_8);
    }

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("OFFLINE TEST SUITE: TestSandboxRecoveryHelper");
        System.out.println("================================================================================");

        try {
            testHostGuardAndProductionRejection();
            testResetUrlParsingAndValidation();
            testVerifyRecoveryTokenMockedResponses();
            testUpdatePasswordMockedResponses();
            testPasswordSanitizerAndBufferHygiene();
            testFailedVerificationPreventsPasswordUpdate();
        } catch (Exception ex) {
            System.err.println("Unexpected failure in test suite: " + ex.getMessage());
            ex.printStackTrace();
            failed++;
        }

        System.out.println("\n================================================================================");
        System.out.println("TestSandboxRecoveryHelper Summary: Passed=" + passed + ", Failed=" + failed);
        System.out.println("================================================================================");

        if (failed > 0) {
            System.exit(1);
        }
    }

    private static void testHostGuardAndProductionRejection() {
        System.out.println("\n--- Part 1: Pre-Socket Host Guard & Production Ref Rejection ---");

        // 1. Prohibited production ref in URL
        boolean prodBlocked = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://djahxdpgwohitvnwsvyp.supabase.co/auth/v1/verify?token=validtoken123");
        } catch (SandboxGuardViolation sgv) {
            prodBlocked = true;
        }
        assertTrue("Production project host rejected pre-socket", prodBlocked);

        // 2. Production ref as query param or substring
        boolean prodRefBlocked = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify?token=validtoken123&ref=djahxdpgwohitvnwsvyp");
        } catch (SandboxGuardViolation sgv) {
            prodRefBlocked = true;
        }
        assertTrue("Production ref substring rejected pre-socket", prodRefBlocked);

        // 3. External host
        boolean extBlocked = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://api.github.com/auth/v1/verify?token=validtoken123");
        } catch (SandboxGuardViolation sgv) {
            extBlocked = true;
        }
        assertTrue("External host rejected pre-socket", extBlocked);

        // 4. HTTP scheme
        boolean httpBlocked = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("http://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify?token=validtoken123");
        } catch (SandboxGuardViolation sgv) {
            httpBlocked = true;
        }
        assertTrue("HTTP (unencrypted) scheme rejected pre-socket", httpBlocked);

        // 5. Embedded credentials in URL
        boolean userInfoBlocked = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://admin:fixture-e6eaa4946faa@example.invalid/auth/v1/verify?token=validtoken123");
        } catch (SandboxGuardViolation sgv) {
            userInfoBlocked = true;
        }
        assertTrue("Embedded credentials in URI rejected pre-socket", userInfoBlocked);

        // 6. Non-default port
        boolean portBlocked = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://pcvarwvjtiwxrjeupxgn.supabase.co:8443/auth/v1/verify?token=validtoken123");
        } catch (SandboxGuardViolation sgv) {
            portBlocked = true;
        }
        assertTrue("Non-default port rejected pre-socket", portBlocked);

        // 7. Authority with user-info trick '@'
        boolean rawAuthAtBlocked = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://fixture-0d65e078f477@example.invalid/auth/v1/verify?token=validtoken123");
        } catch (SandboxGuardViolation sgv) {
            rawAuthAtBlocked = true;
        }
        assertTrue("Authority user-info trick with '@' rejected pre-socket", rawAuthAtBlocked);

        // 8. Percent-encoded host trick
        boolean encodedHostBlocked = false;
        try {
            SandboxTargetPolicy.validateUri(URI.create("https://pcvarwvjtiwxrjeupxgn%2esupabase%2eco/auth/v1/verify"));
        } catch (SandboxGuardViolation sgv) {
            encodedHostBlocked = true;
        }
        assertTrue("Percent-encoded host trick rejected pre-socket", encodedHostBlocked);

        // 9. Helper constructor enforces sandbox URL
        boolean constructorProdBlocked = false;
        try {
            new SandboxRecoveryHelper("https://djahxdpgwohitvnwsvyp.supabase.co", "mock-anon-key");
        } catch (SandboxGuardViolation sgv) {
            constructorProdBlocked = true;
        }
        assertTrue("Constructor rejects production project URL", constructorProdBlocked);

        // 10. GuardedTransport rejects HttpClient without Redirect.NEVER
        boolean followRedirectsBlocked = false;
        try {
            HttpClient badClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();
            new GuardedTransport(badClient);
        } catch (SandboxGuardViolation sgv) {
            followRedirectsBlocked = true;
        }
        assertTrue("GuardedTransport rejects HttpClient with followRedirects=ALWAYS", followRedirectsBlocked);

        // 11. GuardedTransport intercepts 3xx redirect to prohibited production ref
        boolean redirectProdBlocked = false;
        try {
            GuardedTransport redirectTransport = createMockTransport(req -> {
                HttpHeaders headers = HttpHeaders.of(
                    Collections.singletonMap("Location", Collections.singletonList("https://djahxdpgwohitvnwsvyp.supabase.co/evil")),
                    (k, v) -> true);
                return new HttpResponse<String>() {
                    @Override public int statusCode() { return 302; }
                    @Override public HttpRequest request() { return req; }
                    @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
                    @Override public HttpHeaders headers() { return headers; }
                    @Override public String body() { return ""; }
                    @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
                    @Override public URI uri() { return req.uri(); }
                    @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_2; }
                };
            });
            HttpRequest req = HttpRequest.newBuilder(URI.create("https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify"))
                .POST(HttpRequest.BodyPublishers.noBody()).build();
            redirectTransport.send(req);
        } catch (SandboxGuardViolation sgv) {
            redirectProdBlocked = true;
        } catch (Exception ex) {
            if (ex.getCause() instanceof SandboxGuardViolation) redirectProdBlocked = true;
        }
        assertTrue("GuardedTransport rejects 3xx redirect to production destination", redirectProdBlocked);
    }

    private static void testResetUrlParsingAndValidation() {
        System.out.println("\n--- Part 2: Reset URL Parsing & Token Extraction ---");

        // 1. Valid token_hash param
        String url1 = "https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify?token_hash=th_abc123456789&type=recovery&redirect_to=http%3A%2F%2Flocalhost%3A3000";
        String extracted1 = SandboxRecoveryHelper.extractTokenHash(url1);
        assertTrue("token_hash extracted correctly", "th_abc123456789".equals(extracted1));

        // 2. Valid token param
        String url2 = "https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify?token=tk_xyz987654321&type=recovery";
        String extracted2 = SandboxRecoveryHelper.extractTokenHash(url2);
        assertTrue("token param extracted correctly", "tk_xyz987654321".equals(extracted2));

        // 3. Missing token param
        boolean missingToken = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify?type=recovery&redirect_to=http%3A%2F%2Flocalhost%3A3000");
        } catch (IllegalArgumentException ex) {
            missingToken = ex.getMessage().contains("MISSING_TOKEN_HASH");
        }
        assertTrue("Missing token parameter throws MISSING_TOKEN_HASH", missingToken);

        // 4. Empty token param
        boolean emptyToken = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify?token=&type=recovery");
        } catch (IllegalArgumentException ex) {
            emptyToken = ex.getMessage().contains("MISSING_TOKEN_HASH");
        }
        assertTrue("Empty token parameter throws MISSING_TOKEN_HASH", emptyToken);

        // 5. Null URL
        boolean nullUrl = false;
        try {
            SandboxRecoveryHelper.extractTokenHash(null);
        } catch (IllegalArgumentException ex) {
            nullUrl = ex.getMessage().contains("INVALID_RECOVERY_URL");
        }
        assertTrue("Null URL throws INVALID_RECOVERY_URL", nullUrl);

        // 6. Blank URL
        boolean blankUrl = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("   ");
        } catch (IllegalArgumentException ex) {
            blankUrl = ex.getMessage().contains("INVALID_RECOVERY_URL");
        }
        assertTrue("Blank URL throws INVALID_RECOVERY_URL", blankUrl);

        // 7. Wrong path
        boolean wrongPath = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/signup?token=validtoken123");
        } catch (IllegalArgumentException ex) {
            wrongPath = ex.getMessage().contains("INVALID_RECOVERY_PATH");
        }
        assertTrue("Non-verify path throws INVALID_RECOVERY_PATH", wrongPath);

        // 8. Malformed token (too short)
        boolean shortToken = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify?token=123");
        } catch (IllegalArgumentException ex) {
            shortToken = ex.getMessage().contains("MALFORMED_TOKEN_HASH");
        }
        assertTrue("Too short token throws MALFORMED_TOKEN_HASH", shortToken);

        // 9. Malformed token (invalid characters)
        boolean badChars = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify?token=bad$token;hash");
        } catch (IllegalArgumentException ex) {
            badChars = ex.getMessage().contains("MALFORMED_TOKEN_HASH");
        }
        assertTrue("Invalid characters in token throw MALFORMED_TOKEN_HASH", badChars);

        // 10. Non-recovery type (e.g. signup confirmation link mistakenly pasted)
        boolean wrongType = false;
        try {
            SandboxRecoveryHelper.extractTokenHash("https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify?token=validtoken123&type=signup");
        } catch (IllegalArgumentException ex) {
            wrongType = ex.getMessage().contains("INVALID_RECOVERY_TYPE");
        }
        assertTrue("Non-recovery type parameter throws INVALID_RECOVERY_TYPE", wrongType);

        // 11. parseRecoveryUrl distinguishes 'token_hash' vs 'token' parameter names
        SandboxRecoveryHelper.RecoveryParam p1 = SandboxRecoveryHelper.parseRecoveryUrl(url1);
        assertTrue("parseRecoveryUrl identifies token_hash parameter", p1.isTokenHash());
        assertTrue("parseRecoveryUrl extracts token_hash value", "th_abc123456789".equals(p1.getTokenValue()));

        SandboxRecoveryHelper.RecoveryParam p2 = SandboxRecoveryHelper.parseRecoveryUrl(url2);
        assertTrue("parseRecoveryUrl identifies raw token parameter", p2.isRawToken());
        assertTrue("parseRecoveryUrl extracts raw token value", "tk_xyz987654321".equals(p2.getTokenValue()));

        // 12. Real-world email link format with query param 'token' and redirect_to
        String realLink = "https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify?token=pkce_reset_token_001&type=recovery&redirect_to=http%3A%2F%2Flocalhost%3A3000";
        SandboxRecoveryHelper.RecoveryParam pReal = SandboxRecoveryHelper.parseRecoveryUrl(realLink);
        assertTrue("Real email link parameter name is 'token'", pReal.isRawToken());
        assertTrue("Real email link token value extracted", "pkce_reset_token_001".equals(pReal.getTokenValue()));
    }

    private static void testVerifyRecoveryTokenMockedResponses() throws Exception {
        System.out.println("\n--- Part 3: Verify Recovery Token Mocked Responses ---");

        String sandboxUrl = SandboxRecoveryHelper.EXPECTED_URL;
        String anonKey = "mock-anon-key";

        // Case A: Successful verification with matching UID & Email
        String successJson = "{\n" +
            "  \"access_token\": \"mock_recovery_jwt_access_token\",\n" +
            "  \"token_type\": \"bearer\",\n" +
            "  \"expires_in\": 3600,\n" +
            "  \"user\": {\n" +
            "    \"id\": \"4a23f74f-8191-4406-bfbf-06f915137075\",\n" +
            "    \"email\": \"fixture-418a6c398a4a@example.invalid\"\n" +
            "  }\n" +
            "}";

        GuardedTransport successTransport = createMockTransport(req -> mockResponse(200, successJson));
        SandboxRecoveryHelper helperSuccess = new SandboxRecoveryHelper(successTransport, sandboxUrl, anonKey);
        SandboxRecoveryHelper.RecoverySession session = helperSuccess.verifyRecoveryToken("valid_token_hash_123");

        assertTrue("Session has non-null access token", session.getAccessToken() != null && !session.getAccessToken().isBlank());
        assertTrue("Session has matching expected UID", SandboxRecoveryHelper.EXPECTED_UID.equalsIgnoreCase(session.getUserId()));
        assertTrue("Session has matching expected email", SandboxRecoveryHelper.EXPECTED_EMAIL.equalsIgnoreCase(session.getEmail()));

        // Case A2: Email link token verified via primary 'token_hash' payload (without double-hashing email)
        String[] capturedPrimaryPayload = new String[1];
        GuardedTransport emailLinkTransport = createMockTransport(req -> {
            capturedPrimaryPayload[0] = extractRequestBody(req);
            return mockResponse(200, successJson);
        });
        SandboxRecoveryHelper helperEmailLink = new SandboxRecoveryHelper(emailLinkTransport, sandboxUrl, anonKey);
        SandboxRecoveryHelper.RecoverySession sessionEmailLink = helperEmailLink.verifyRecovery(
            new SandboxRecoveryHelper.RecoveryParam("token", "pkce_link_token_777"));
        assertTrue("Primary request body contains '\"type\":\"recovery\"'", capturedPrimaryPayload[0].contains("\"type\":\"recovery\""));
        assertTrue("Primary request body contains '\"token_hash\":\"pkce_link_token_777\"'",
            capturedPrimaryPayload[0].contains("\"token_hash\":\"pkce_link_token_777\""));
        assertTrue("Primary request body does NOT contain '\"email\":'", !capturedPrimaryPayload[0].contains("\"email\":"));
        assertTrue("Primary email-link verification returned valid session", sessionEmailLink != null && sessionEmailLink.getAccessToken() != null);

        // Case A3: Fallback from token_hash to token + email when server expects raw OTP signature
        int[] attempts = new int[]{0};
        String[] capturedFallbackPayload = new String[1];
        GuardedTransport fallbackTransport = createMockTransport(req -> {
            attempts[0]++;
            String body = extractRequestBody(req);
            if (body.contains("\"token_hash\":")) {
                return mockResponse(400, "{\"code\":400,\"error_code\":\"validation_failed\"}");
            }
            capturedFallbackPayload[0] = body;
            return mockResponse(200, successJson);
        });
        SandboxRecoveryHelper helperFallback = new SandboxRecoveryHelper(fallbackTransport, sandboxUrl, anonKey);
        SandboxRecoveryHelper.RecoverySession sessionFallback = helperFallback.verifyRecovery(
            new SandboxRecoveryHelper.RecoveryParam("token", "123456"));
        assertTrue("Fallback attempt dispatched 2 total requests", attempts[0] == 2);
        assertTrue("Fallback request body contains '\"token\":\"123456\"'", capturedFallbackPayload[0].contains("\"token\":\"123456\""));
        assertTrue("Fallback request body contains '\"email\":\"" + SandboxRecoveryHelper.EXPECTED_EMAIL + "\"'",
            capturedFallbackPayload[0].contains("\"email\":\"" + SandboxRecoveryHelper.EXPECTED_EMAIL + "\""));
        assertTrue("Fallback verification returned valid session", sessionFallback != null && sessionFallback.getAccessToken() != null);

        // Case A4: Real-world email link format end-to-end payload verification
        String[] capturedRealPayload = new String[1];
        GuardedTransport realLinkTransport = createMockTransport(req -> {
            capturedRealPayload[0] = extractRequestBody(req);
            return mockResponse(200, successJson);
        });
        SandboxRecoveryHelper helperReal = new SandboxRecoveryHelper(realLinkTransport, sandboxUrl, anonKey);
        String realLink = "https://pcvarwvjtiwxrjeupxgn.supabase.co/auth/v1/verify?token=pkce_abc987654321&type=recovery&redirect_to=http%3A%2F%2Flocalhost%3A3000";
        SandboxRecoveryHelper.RecoveryParam pReal = SandboxRecoveryHelper.parseRecoveryUrl(realLink);
        SandboxRecoveryHelper.RecoverySession sessionReal = helperReal.verifyRecovery(pReal);
        assertTrue("Real email link verifies with primary token_hash payload",
            capturedRealPayload[0].contains("\"token_hash\":\"pkce_abc987654321\""));
        assertTrue("Real email link verification returns expected user UUID",
            SandboxRecoveryHelper.EXPECTED_UID.equalsIgnoreCase(sessionReal.getUserId()));
        assertTrue("Real email link verification returns expected email",
            SandboxRecoveryHelper.EXPECTED_EMAIL.equalsIgnoreCase(sessionReal.getEmail()));

        // Case B: UID mismatch
        String uidMismatchJson = "{\n" +
            "  \"access_token\": \"mock_jwt\",\n" +
            "  \"user\": {\n" +
            "    \"id\": \"00000000-0000-0000-0000-000000000000\",\n" +
            "    \"email\": \"fixture-418a6c398a4a@example.invalid\"\n" +
            "  }\n" +
            "}";
        GuardedTransport uidMismatchTransport = createMockTransport(req -> mockResponse(200, uidMismatchJson));
        SandboxRecoveryHelper helperUidMismatch = new SandboxRecoveryHelper(uidMismatchTransport, sandboxUrl, anonKey);
        boolean uidMismatchThrown = false;
        try {
            helperUidMismatch.verifyRecoveryToken("valid_token_hash_123");
        } catch (IllegalStateException ex) {
            uidMismatchThrown = ex.getMessage().contains("UID_MISMATCH");
        }
        assertTrue("UID mismatch throws UID_MISMATCH", uidMismatchThrown);

        // Case C: Email mismatch
        String emailMismatchJson = "{\n" +
            "  \"access_token\": \"mock_jwt\",\n" +
            "  \"user\": {\n" +
            "    \"id\": \"4a23f74f-8191-4406-bfbf-06f915137075\",\n" +
            "    \"email\": \"other_email@example.com\"\n" +
            "  }\n" +
            "}";
        GuardedTransport emailMismatchTransport = createMockTransport(req -> mockResponse(200, emailMismatchJson));
        SandboxRecoveryHelper helperEmailMismatch = new SandboxRecoveryHelper(emailMismatchTransport, sandboxUrl, anonKey);
        boolean emailMismatchThrown = false;
        try {
            helperEmailMismatch.verifyRecoveryToken("valid_token_hash_123");
        } catch (IllegalStateException ex) {
            emailMismatchThrown = ex.getMessage().contains("EMAIL_MISMATCH");
        }
        assertTrue("Email mismatch throws EMAIL_MISMATCH", emailMismatchThrown);

        // Case D: Missing access_token
        String missingTokenJson = "{\n" +
            "  \"user\": {\n" +
            "    \"id\": \"4a23f74f-8191-4406-bfbf-06f915137075\",\n" +
            "    \"email\": \"fixture-418a6c398a4a@example.invalid\"\n" +
            "  }\n" +
            "}";
        GuardedTransport missingTokenTransport = createMockTransport(req -> mockResponse(200, missingTokenJson));
        SandboxRecoveryHelper helperMissingToken = new SandboxRecoveryHelper(missingTokenTransport, sandboxUrl, anonKey);
        boolean missingTokenThrown = false;
        try {
            helperMissingToken.verifyRecoveryToken("valid_token_hash_123");
        } catch (IllegalStateException ex) {
            missingTokenThrown = ex.getMessage().contains("INVALID_RECOVERY_SESSION");
        }
        assertTrue("Missing access_token throws INVALID_RECOVERY_SESSION", missingTokenThrown);

        // Case E: Token expired / invalid (HTTP 400)
        String expiredJson = "{\"code\":400,\"error_code\":\"otp_expired\",\"msg\":\"Token has expired or is invalid\"}";
        GuardedTransport expiredTransport = createMockTransport(req -> mockResponse(400, expiredJson));
        SandboxRecoveryHelper helperExpired = new SandboxRecoveryHelper(expiredTransport, sandboxUrl, anonKey);
        boolean expiredThrown = false;
        try {
            helperExpired.verifyRecoveryToken("expired_token_hash");
        } catch (IllegalStateException ex) {
            expiredThrown = ex.getMessage().contains("RECOVERY_TOKEN_EXPIRED_OR_INVALID");
        }
        assertTrue("HTTP 400 throws RECOVERY_TOKEN_EXPIRED_OR_INVALID", expiredThrown);

        // Case F: Server error (HTTP 500)
        GuardedTransport errorTransport = createMockTransport(req -> mockResponse(500, "{\"error\":\"Internal Server Error\"}"));
        SandboxRecoveryHelper helperError = new SandboxRecoveryHelper(errorTransport, sandboxUrl, anonKey);
        boolean errorThrown = false;
        try {
            helperError.verifyRecoveryToken("valid_token_hash");
        } catch (IllegalStateException ex) {
            errorThrown = ex.getMessage().contains("SERVER_ERROR");
        }
        assertTrue("HTTP 500 throws SERVER_ERROR", errorThrown);

        // Case G: Unprocessable entity (HTTP 422)
        String unprocessableJson = "{\"code\":422,\"error_code\":\"validation_failed\",\"msg\":\"Unprocessable entity\"}";
        GuardedTransport unprocessableTransport = createMockTransport(req -> mockResponse(422, unprocessableJson));
        SandboxRecoveryHelper helperUnprocessable = new SandboxRecoveryHelper(unprocessableTransport, sandboxUrl, anonKey);
        boolean unprocessableThrown = false;
        try {
            helperUnprocessable.verifyRecovery(new SandboxRecoveryHelper.RecoveryParam("token_hash", "bad_param_val"));
        } catch (IllegalStateException ex) {
            unprocessableThrown = ex.getMessage().contains("UNPROCESSABLE_RECOVERY_PAYLOAD");
        }
        assertTrue("HTTP 422 throws UNPROCESSABLE_RECOVERY_PAYLOAD", unprocessableThrown);

        // Case H: User not found (HTTP 404)
        String notFoundJson = "{\"code\":404,\"error_code\":\"user_not_found\",\"msg\":\"User not found\"}";
        GuardedTransport notFoundTransport = createMockTransport(req -> mockResponse(404, notFoundJson));
        SandboxRecoveryHelper helperNotFound = new SandboxRecoveryHelper(notFoundTransport, sandboxUrl, anonKey);
        boolean notFoundThrown = false;
        try {
            helperNotFound.verifyRecovery(new SandboxRecoveryHelper.RecoveryParam("token_hash", "nonexistent_token"));
        } catch (IllegalStateException ex) {
            notFoundThrown = ex.getMessage().contains("USER_OR_TOKEN_NOT_FOUND");
        }
        assertTrue("HTTP 404 throws USER_OR_TOKEN_NOT_FOUND", notFoundThrown);

        // Case I: Unauthorized apikey (HTTP 401)
        String unauthorizedJson = "{\"code\":401,\"error_code\":\"bad_jwt\",\"msg\":\"Invalid API key\"}";
        GuardedTransport unauthorizedTransport = createMockTransport(req -> mockResponse(401, unauthorizedJson));
        SandboxRecoveryHelper helperUnauthorized = new SandboxRecoveryHelper(unauthorizedTransport, sandboxUrl, anonKey);
        boolean unauthorizedThrown = false;
        try {
            helperUnauthorized.verifyRecovery(new SandboxRecoveryHelper.RecoveryParam("token_hash", "any_token_val"));
        } catch (IllegalStateException ex) {
            unauthorizedThrown = ex.getMessage().contains("UNAUTHORIZED_APIKEY");
        }
        assertTrue("HTTP 401 throws UNAUTHORIZED_APIKEY", unauthorizedThrown);

        // Case J: Rate limited (HTTP 429)
        String rateLimitJson = "{\"code\":429,\"error_code\":\"over_request_rate_limit\",\"msg\":\"Too many requests\"}";
        GuardedTransport rateLimitTransport = createMockTransport(req -> mockResponse(429, rateLimitJson));
        SandboxRecoveryHelper helperRateLimit = new SandboxRecoveryHelper(rateLimitTransport, sandboxUrl, anonKey);
        boolean rateLimitThrown = false;
        try {
            helperRateLimit.verifyRecovery(new SandboxRecoveryHelper.RecoveryParam("token_hash", "any_token_val"));
        } catch (IllegalStateException ex) {
            rateLimitThrown = ex.getMessage().contains("RATE_LIMITED");
        }
        assertTrue("HTTP 429 throws RATE_LIMITED", rateLimitThrown);
    }

    private static void testUpdatePasswordMockedResponses() throws Exception {
        System.out.println("\n--- Part 4: Update Password Mocked Responses ---");

        String sandboxUrl = SandboxRecoveryHelper.EXPECTED_URL;
        String anonKey = "mock-anon-key";
        String validJwt = "mock_recovery_jwt_access_token";

        // Case A: Successful password update
        String successUserJson = "{\"id\":\"4a23f74f-8191-4406-bfbf-06f915137075\",\"email\":\"fixture-418a6c398a4a@example.invalid\"}";
        GuardedTransport successTransport = createMockTransport(req -> {
            // Verify request headers
            assertTrue("Request method is PUT", "PUT".equalsIgnoreCase(req.method()));
            assertTrue("Request header apikey present", req.headers().firstValue("apikey").isPresent());
            assertTrue("Authorization header contains Bearer", req.headers().firstValue("Authorization").orElse("").startsWith("Bearer "));
            return mockResponse(200, successUserJson);
        });
        SandboxRecoveryHelper helperSuccess = new SandboxRecoveryHelper(successTransport, sandboxUrl, anonKey);
        boolean ok = helperSuccess.updatePassword(validJwt, "ValidNewPassword123".toCharArray());
        assertTrue("Password update succeeds and returns true", ok);

        // Case B: Password too short
        boolean shortThrown = false;
        try {
            helperSuccess.updatePassword(validJwt, "123".toCharArray());
        } catch (IllegalArgumentException ex) {
            shortThrown = ex.getMessage().contains("PASSWORD_TOO_SHORT");
        }
        assertTrue("Password < 6 characters throws PASSWORD_TOO_SHORT", shortThrown);

        // Case C: Missing recovery token
        boolean missingJwt = false;
        try {
            helperSuccess.updatePassword(null, "ValidNewPassword123".toCharArray());
        } catch (IllegalArgumentException ex) {
            missingJwt = ex.getMessage().contains("MISSING_RECOVERY_TOKEN");
        }
        assertTrue("Missing recovery token throws MISSING_RECOVERY_TOKEN", missingJwt);

        // Case D: Password update HTTP 422 failure
        GuardedTransport failTransport = createMockTransport(req -> mockResponse(422, "{\"error\":\"unprocessable_entity\"}"));
        SandboxRecoveryHelper helperFail = new SandboxRecoveryHelper(failTransport, sandboxUrl, anonKey);
        boolean failThrown = false;
        try {
            helperFail.updatePassword(validJwt, "ValidNewPassword123".toCharArray());
        } catch (IllegalStateException ex) {
            failThrown = ex.getMessage().contains("PASSWORD_UPDATE_FAILED");
        }
        assertTrue("HTTP 422 throws PASSWORD_UPDATE_FAILED", failThrown);

        // Case E: UID mismatch on update response
        String mismatchUserJson = "{\"id\":\"99999999-9999-9999-9999-999999999999\",\"email\":\"fixture-418a6c398a4a@example.invalid\"}";
        GuardedTransport mismatchTransport = createMockTransport(req -> mockResponse(200, mismatchUserJson));
        SandboxRecoveryHelper helperMismatch = new SandboxRecoveryHelper(mismatchTransport, sandboxUrl, anonKey);
        boolean mismatchThrown = false;
        try {
            helperMismatch.updatePassword(validJwt, "ValidNewPassword123".toCharArray());
        } catch (IllegalStateException ex) {
            mismatchThrown = ex.getMessage().contains("UID_MISMATCH");
        }
        assertTrue("UID mismatch on update throws UID_MISMATCH", mismatchThrown);
    }

    private static void testPasswordSanitizerAndBufferHygiene() {
        System.out.println("\n--- Part 5: Password Sanitizer & Buffer Hygiene ---");

        // 1. Password with trailing \r\n from terminal
        char[] rawWithNewlines = new char[]{'P', 'a', 's', 's', 'w', 'o', 'r', 'd', '1', '\r', '\n'};
        char[] sanitized = SandboxRecoveryHelper.sanitizePasswordChars(rawWithNewlines);
        assertTrue("Sanitized password length is 9", sanitized.length == 9);
        assertTrue("Sanitized password is 'Password1'", "Password1".equals(new String(sanitized)));
        assertTrue("Raw array was wiped with null bytes", rawWithNewlines[0] == '\0' && rawWithNewlines[rawWithNewlines.length - 1] == '\0');

        // 2. Clean password unmodified
        char[] clean = "SecurePass123!".toCharArray();
        char[] cleanSanitized = SandboxRecoveryHelper.sanitizePasswordChars(clean);
        assertTrue("Clean password returned directly", clean == cleanSanitized);

        // 3. Wiping helper buffer
        Arrays.fill(sanitized, '\0');
        assertTrue("Sanitized buffer wiped", sanitized[0] == '\0');

        // 4. Secret hygiene in exceptions
        String testToken = "secret_token_hash_abc999";
        try {
            SandboxRecoveryHelper.extractTokenHash("https://pcvarwvjtiwxrjeupxgn.supabase.co/invalid_path?token=" + testToken);
        } catch (IllegalArgumentException ex) {
            assertTrue("Exception message does NOT leak token hash", !ex.getMessage().contains(testToken));
            assertTrue("Exception uses sanitized category tag", ex.getMessage().contains("CATEGORY:"));
        }
    }

    private static void testFailedVerificationPreventsPasswordUpdate() throws Exception {
        System.out.println("\n--- Part 6: Failed Verification Strictly Blocks Password Update ---");

        String sandboxUrl = SandboxRecoveryHelper.EXPECTED_URL;
        String anonKey = "mock-anon-key";

        // Negative control: Simulate failed verify (HTTP 400 otp_expired)
        boolean[] passwordUpdateCalled = new boolean[]{false};
        GuardedTransport mockTransport = createMockTransport(req -> {
            if ("PUT".equalsIgnoreCase(req.method())) {
                passwordUpdateCalled[0] = true;
                return mockResponse(200, "{\"id\":\"4a23f74f-8191-4406-bfbf-06f915137075\"}");
            }
            return mockResponse(400, "{\"code\":400,\"error_code\":\"otp_expired\"}");
        });

        SandboxRecoveryHelper helper = new SandboxRecoveryHelper(mockTransport, sandboxUrl, anonKey);
        boolean verifyFailed = false;
        SandboxRecoveryHelper.RecoverySession session = null;
        try {
            session = helper.verifyRecoveryToken("invalid_expired_token");
        } catch (IllegalStateException ex) {
            verifyFailed = true;
        }

        assertTrue("Verification fails on expired token", verifyFailed);
        assertTrue("Session remains null after failed verification", session == null);

        // Prove updatePassword cannot be called with null session
        boolean updateRejected = false;
        try {
            String token = session != null ? session.getAccessToken() : null;
            helper.updatePassword(token, "NewPassword123".toCharArray());
        } catch (IllegalArgumentException ex) {
            updateRejected = ex.getMessage().contains("MISSING_RECOVERY_TOKEN");
        }

        assertTrue("updatePassword strictly rejects execution with null recovery token", updateRejected);
        assertTrue("Password update network call was NEVER dispatched", !passwordUpdateCalled[0]);
    }
}
