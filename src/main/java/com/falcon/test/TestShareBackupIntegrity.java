package com.falcon.test;

import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.*;
import com.falcon.services.net.GuardedTransport;

import javax.net.ssl.SSLSession;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

public class TestShareBackupIntegrity {
    private static final String OWNER = "11111111-1111-4111-8111-111111111111";
    private static final String RECIPIENT = "22222222-2222-4222-8222-222222222222";
    private static final String OUTSIDER = "33333333-3333-4333-8333-333333333333";
    private static final String HOST = "https://pcvarwvjtiwxrjeupxgn.supabase.co";

    public static void main(String[] args) throws Exception {
        try (var env = IsolatedTestEnv.create()) {
            var users = new UserService();
            int owner = users.resolveAuthenticatedProfile(OWNER, "fixture-b2096dbc5111@example.invalid", "owner").getId();
            int recipient = users.resolveAuthenticatedProfile(RECIPIENT, "fixture-bd74334ccf71@example.invalid", "recipient").getId();
            int outsider = users.resolveAuthenticatedProfile(OUTSIDER, "fixture-540c41158c25@example.invalid", "outsider").getId();
            SessionManager.useSessionFile(env.root().resolve("integrity.session").toString());
            SessionManager.createSession(owner, OWNER, "owner-token", null);
            var fixture = new CloudFixture();
            var transport = new GuardedTransport(fixture);
            var catalog = new BackupCatalogService(fixture.storage, transport, SessionManager::getAccessToken);
            var backups = new BackupService(fixture.storage);
            backups.useCloudCatalog(catalog);
            var sharing = new ShareService(fixture.storage, transport);
            try {
                Path dir = Files.createDirectories(env.root().resolve("repository"));
                Path file = Files.createDirectories(dir.resolve("nested")).resolve("version.txt");
                var folders = new FolderService();
                check("Disposable repository registered", folders.addFolder(new Folder(owner, "repository", dir.toString(), env.now())));
                Folder folder = folders.getFoldersForUser(owner).getFirst();
                Backup first = backup(backups, folder, file, "older bytes");
                Backup second = backup(backups, folder, file, "newer bytes");
                String newerHash = backups.computeFileHash(file);
                fixture.recipientObject = second.getRemotePath();
                check("Restore changes the working file back to version one",
                        backups.restoreBackup(first) && "older bytes".equals(Files.readString(file)));

                var privateShare = sharing.createShare(owner, second.getId(), "PRIVATE", "recipient");
                sharing.createShare(owner, second.getId(), "PUBLIC", null);
                sharing.createShare(owner, second.getId(), "PUBLIC", null);
                sharing.createFolderShare(owner, folder.getId(), "PUBLIC", null);
                check("Private, public, repeated and folder publication did not upload either object",
                        fixture.writeCount == 2 && fixture.storage.fileExists(second.getRemotePath(), null));
                check("Both versions remain discoverable", catalog.refresh(owner, List.of(), List.of()).size() == 2);

                Path denied = env.root().resolve("denied.txt");
                SessionManager.createSession(outsider, OUTSIDER, "outsider-token", null);
                check("Unrelated user cannot download the private share",
                        !sharing.downloadSharedBackup(outsider, privateShare.getId(), denied) && !Files.exists(denied));
                SessionManager.createSession(recipient, RECIPIENT, "recipient-token", null);
                Path received = env.root().resolve("received.txt");
                check("Recipient downloads the selected version with its original SHA-256",
                        sharing.downloadSharedBackup(recipient, privateShare.getId(), received)
                                && newerHash.equals(backups.computeFileHash(received)) && fixture.finalized);

                SessionManager.createSession(owner, OWNER, "owner-token", null);
                Path raw = env.root().resolve("raw.txt");
                check("Selected cloud object retains the original SHA-256",
                        fixture.storage.downloadFile(second.getRemotePath(), raw, "owner-token")
                                && newerHash.equals(backups.computeFileHash(raw)));
                int publications = fixture.publications;
                Files.writeString(raw, "broken bytes"); // Same length as the selected version.
                fixture.storage.uploadFile(raw, second.getRemotePath(), "owner-token");
                reject(() -> sharing.createShare(owner, second.getId(), "PUBLIC", null));
                reject(() -> sharing.createFolderShare(owner, folder.getId(), "PUBLIC", null));
                fixture.storage.deleteFile(second.getRemotePath(), "owner-token");
                reject(() -> sharing.createShare(owner, second.getId(), "PUBLIC", null));
                check("Missing or corrupt content produced no share and no replacement",
                        fixture.publications == publications && fixture.writeCount == 3
                                && !fixture.storage.fileExists(second.getRemotePath(), null));
                check("Create-only retries cannot replace an existing version",
                        !fixture.storage.uploadBackupObject(raw, first.getRemotePath(), "owner-token")
                        && fixture.storage.downloadFile(first.getRemotePath(), raw, "owner-token")
                        && "older bytes".equals(Files.readString(raw)));
            } finally {
                backups.shutdown();
                SessionManager.resetToDefaultSessionFile();
            }
        }
    }

    private static Backup backup(BackupService service, Folder folder, Path path, String data) throws Exception {
        Files.writeString(path, data);
        check("Backup created through Falcon service", service.createBackup(folder, path, "MODIFIED").get(15, TimeUnit.SECONDS));
        return service.getBackupsForFile(folder.getId(), path.toString()).getFirst();
    }

    private static void reject(Runnable operation) {
        try {
            operation.run();
            throw new AssertionError("An unavailable or damaged backup was shared");
        } catch (IllegalStateException expected) {
            check("Unavailable backup rejected safely", expected.getMessage().contains("missing or damaged"));
        }
    }

    private static void check(String name, boolean pass) {
        if (!pass) throw new AssertionError(name);
        System.out.println("PASS: " + name);
    }

    private static final class CloudFixture implements GuardedTransport.TransportDelegate {
        private final Map<String, String> rows = new LinkedHashMap<>();
        private int publications;
        private int writeCount;
        private String recipientObject;
        private boolean finalized;

        private final IsolatedTestEnv.InMemoryStorage storage = new IsolatedTestEnv.InMemoryStorage() {
            @Override public String getSupabaseUrl() { return HOST; }
            @Override public String getSupabaseKey() { return "fixture-key"; }
            @Override public boolean uploadFile(Path source, String key, String token) {
                boolean written = super.uploadFile(source, key, token);
                if (written) writeCount++;
                return written;
            }
            @Override public boolean uploadBackupObject(Path source, String key, String token) {
                boolean written = super.uploadBackupObject(source, key, token);
                if (written) writeCount++;
                return written;
            }
        };

        @Override @SuppressWarnings("unchecked")
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler) throws IOException {
            String endpoint = request.uri().getPath().substring(request.uri().getPath().lastIndexOf('/') + 1);
            Map<?, ?> content;
            try {
                content = request.bodyPublisher().isPresent()
                        ? (Map<?, ?>) PaymentService.Rfc8259Parser.parse(body(request)) : Map.of();
            } catch (PaymentService.Rfc8259Parser.JsonParseException e) {
                throw new IOException("Invalid test request", e);
            }
            String response = switch (endpoint) {
                case "falcon_reserve_backup" -> {
                    int version = ((Number) content.get("p_local_version")).intValue();
                    String key = OWNER + "/catalog/" + content.get("p_operation_id");
                    String row = """
                            {"object_key":"%s","version":%d,"sha256":"%s","catalogued":true,
                            "relative_path":"nested/version.txt","repository_key":"fixture","repository_name":"repository"}
                            """.formatted(key, version, content.get("p_sha256")).strip();
                    rows.put(key, row);
                    yield row;
                }
                case "falcon_list_backups" -> rows.entrySet().stream().filter(e -> storage.fileExists(e.getKey(), null))
                        .map(Map.Entry::getValue).collect(Collectors.joining(",", "[", "]"));
                case "falcon_get_backup" -> {
                    String key = (String)content.get("p_object_key");
                    yield storage.fileExists(key, null) ? rows.getOrDefault(key, "null") : "null";
                }
                case "register_backup_object" -> "true";
                case "find_recipient_identity" -> """
                        {"recipient_id":"%s","recipient_username":"recipient"}
                        """.formatted(RECIPIENT);
                case "shares" -> "[{\"id\":" + (++publications) + "}]";
                case "create_folder_share" -> String.valueOf(++publications);
                case "request_share_download" -> {
                    check("Only the intended recipient requested the private grant",
                            request.headers().firstValue("Authorization").orElse("").equals("Bearer recipient-token"));
                    yield """
                            {"grant_token":"fixture-grant","remote_path":"%s","expires_in":300}
                            """.formatted(recipientObject);
                }
                case "finalize_download_grant" -> {
                    finalized = true;
                    yield "{\"success\":true}";
                }
                default -> throw new IOException("Unexpected test endpoint " + endpoint);
            };
            return (HttpResponse<T>) (HttpResponse<?>) new Reply(request, response);
        }
    }

    private static String body(HttpRequest req) {
        var bytes = new ByteArrayOutputStream();
        var complete = new CompletableFuture<String>();
        req.bodyPublisher().orElseThrow().subscribe(new Flow.Subscriber<ByteBuffer>() {
            public void onSubscribe(Flow.Subscription subscription) { subscription.request(Long.MAX_VALUE); }
            public void onNext(ByteBuffer buffer) {
                byte[] data = new byte[buffer.remaining()];
                buffer.get(data);
                bytes.writeBytes(data);
            }
            public void onError(Throwable error) { complete.completeExceptionally(error); }
            public void onComplete() { complete.complete(bytes.toString(StandardCharsets.UTF_8)); }
        });
        return complete.join();
    }

    private record Reply(HttpRequest request, String body) implements HttpResponse<String> {
        public int statusCode() { return 200; }
        public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
        public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (key, value) -> true); }
        public Optional<SSLSession> sslSession() { return Optional.empty(); }
        public URI uri() { return request.uri(); }
        public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
    }
}
