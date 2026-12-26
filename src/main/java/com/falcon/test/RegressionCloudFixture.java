package com.falcon.test;

import com.falcon.database.DatabaseManager;
import com.falcon.services.SessionManager;
import com.falcon.services.ShareService;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.UserService;
import com.falcon.services.net.GuardedTransport;
import com.falcon.services.net.SandboxTargetPolicy;

import javax.net.ssl.SSLSession;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/** Cloud-linked SQLite identities and an intercepted sharing transport for offline integration tests. */
final class RegressionCloudFixture {
    private static final String MOCK_URL = "https://" + SandboxTargetPolicy.REQUIRED_HOST;
    private static final String MOCK_KEY = "offline-fixture-key";

    private RegressionCloudFixture() {}

    static String link(int userId) throws Exception {
        UserService users = new UserService();
        String existing = users.findById(userId).getSupabaseUserId();
        if (existing != null && !existing.isBlank()) return existing;
        String id = UUID.randomUUID().toString();
        users.updateSupabaseUserId(userId, id);
        return id;
    }

    static void signIn(IsolatedTestEnv env, int userId) throws Exception {
        String id = link(userId);
        SessionManager.useSessionFile(env.root().resolve("regression-session.properties").toString());
        if (!SessionManager.createSession(userId, id, "offline-access-" + id, "offline-refresh")) {
            throw new AssertionError("Could not create the isolated cloud session");
        }
    }

    static IsolatedTestEnv.InMemoryStorage objectStore() {
        return new IsolatedTestEnv.InMemoryStorage() {
            @Override public String getSupabaseUrl() { return MOCK_URL; }
            @Override public String getSupabaseKey() { return MOCK_KEY; }
            @Override public StorageDownloadResult downloadFileDirectAuthenticated(String key, Path path, String token)
                    throws IOException {
                if (token == null || !token.startsWith("offline-access-")) {
                    return new StorageDownloadResult(401, null, 0, false, "Fixture requires a session");
                }
                boolean downloaded = downloadFile(key, path, token);
                long bytes = downloaded ? Files.size(path) : 0;
                return new StorageDownloadResult(downloaded ? 200 : 404, bytes, bytes, downloaded, null);
            }
        };
    }

    static ShareService shares(IsolatedTestEnv.InMemoryStorage storage) {
        AtomicInteger shareId = new AtomicInteger(1000);
        var transport = new GuardedTransport(new GuardedTransport.TransportDelegate() {
            @Override @SuppressWarnings("unchecked")
            public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws IOException {
                String path = request.uri().getPath();
                String method = request.method();
                Response response;
                if (!request.headers().firstValue("Authorization").orElse("").startsWith("Bearer offline-access-")) {
                    response = new Response(401, "{}", request);
                } else if (path.endsWith("/register_backup_object") && "POST".equals(method)) {
                    response = new Response(200, "{\"success\":true}", request);
                } else if (path.endsWith("/shares") && "POST".equals(method)) {
                    response = new Response(201, "[{\"id\":" + shareId.incrementAndGet() + "}]", request);
                } else if (path.endsWith("/shares") && "PATCH".equals(method)) {
                    response = new Response(204, "", request);
                } else if (path.endsWith("/request_share_download") && "POST".equals(method)) {
                    response = grant(request);
                } else if (path.endsWith("/finalize_download_grant") && "POST".equals(method)) {
                    response = new Response(200, "{\"success\":true,\"status\":\"USED\"}", request);
                } else {
                    // Recipient discovery can fall back to the linked fixture profile.
                    response = new Response(404, "{}", request);
                }
                return (HttpResponse<T>) response;
            }
        });
        return new ShareService(storage, transport,
                new SupabaseAuthService(MOCK_URL, MOCK_KEY, request -> new Response(401, "{}", request), new UserService()));
    }

    private static Response grant(HttpRequest request) throws IOException {
        // This fixture creates shares for exactly one object. Use its persisted key and reject an ambiguous setup.
        try (var conn = DatabaseManager.getConnection(); var query = conn.prepareStatement(
                "SELECT DISTINCT backup_remote_path FROM shares WHERE status='ACTIVE' AND cloud_share_id IS NOT NULL");
             var rows = query.executeQuery()) {
            if (!rows.next()) return new Response(404, "{}", request);
            String key = rows.getString(1);
            if (rows.next()) throw new IOException("Fixture must have one active shared object");
            if (key == null || !key.matches("[A-Za-z0-9._/-]+")) throw new IOException("Unexpected fixture object key");
            return new Response(200, "{\"grant_token\":\"fixture-grant\",\"remote_path\":"
                    + "\"" + key + "\",\"expires_in\":60}", request);
        } catch (java.sql.SQLException e) {
            throw new IOException("Could not query the isolated grant fixture", e);
        }
    }

    private record Response(int statusCode, String body, HttpRequest request) implements HttpResponse<String> {
        @Override public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (name, value) -> true); }
        @Override public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
        @Override public Optional<SSLSession> sslSession() { return Optional.empty(); }
        @Override public URI uri() { return request.uri(); }
        @Override public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
    }
}
