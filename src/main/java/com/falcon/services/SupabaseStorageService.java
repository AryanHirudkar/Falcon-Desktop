package com.falcon.services;

import com.falcon.app.FailureLog;

import com.falcon.app.AppPaths;
import com.falcon.services.net.GuardedTransport;
import com.falcon.services.net.SandboxTargetPolicy;
import com.falcon.services.net.SandboxGuardViolation;
import com.falcon.models.User;
import com.falcon.services.net.SupabaseEndpointConfig;

import java.io.FileInputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Flow;
import java.util.function.ToLongFunction;

public class SupabaseStorageService {

    private static final String CONFIG_FILE = AppPaths.getSupabaseConfigFile();

    private final String supabaseUrl;
    private final String supabaseKey;
    private final String bucket;
    private final GuardedTransport guardedTransport;
    private final boolean configured;
    private final Set<Transfer> activeTransfers = ConcurrentHashMap.newKeySet();

    /** A negative percent means the byte count is unavailable. */
    public record TransferProgress(boolean upload, int percent) {}

    public List<TransferProgress> getActiveTransfers() {
        return activeTransfers.stream().map(transfer -> transfer.progress).toList();
    }

    private final class Transfer implements AutoCloseable {
        private volatile TransferProgress progress;

        private Transfer(boolean upload) {
            progress = new TransferProgress(upload, -1);
            activeTransfers.add(this);
        }

        private <T> Flow.Subscriber<T> countBytes(Flow.Subscriber<? super T> delegate,
                                                  long total, ToLongFunction<T> byteCount) {
            progress = new TransferProgress(progress.upload(), total > 0 ? 0 : -1);
            return new Flow.Subscriber<>() {
                private long transferred;

                @Override public void onSubscribe(Flow.Subscription subscription) {
                    delegate.onSubscribe(subscription);
                }

                @Override public void onNext(T item) {
                    transferred += byteCount.applyAsLong(item);
                    int percent = total > 0 ? (int) Math.min(99, transferred * 100.0 / total) : -1;
                    if (progress.percent() != percent) {
                        progress = new TransferProgress(progress.upload(), percent);
                    }
                    delegate.onNext(item);
                }

                @Override public void onError(Throwable error) { delegate.onError(error); }
                @Override public void onComplete() { delegate.onComplete(); }
            };
        }

        private HttpRequest.BodyPublisher trackUpload(HttpRequest.BodyPublisher publisher) {
            return HttpRequest.BodyPublishers.fromPublisher(subscriber ->
                    publisher.subscribe(countBytes(subscriber, publisher.contentLength(), ByteBuffer::remaining)),
                    publisher.contentLength());
        }

        private HttpResponse.BodyHandler<Path> trackDownload(Path destination) {
            HttpResponse.BodyHandler<Path> handler = HttpResponse.BodyHandlers.ofFile(destination);
            return response -> {
                HttpResponse.BodySubscriber<Path> body = handler.apply(response);
                if (response.statusCode() < 200 || response.statusCode() >= 300) return body;
                long total = response.headers().firstValue("Content-Length").map(value -> {
                    try {
                        return Long.parseLong(value);
                    } catch (NumberFormatException ignored) {
                        return -1L;
                    }
                }).orElse(-1L);
                Flow.Subscriber<List<ByteBuffer>> counted = countBytes(body, total,
                        buffers -> buffers.stream().mapToLong(ByteBuffer::remaining).sum());
                return new HttpResponse.BodySubscriber<>() {
                    @Override public CompletionStage<Path> getBody() { return body.getBody(); }
                    @Override public void onSubscribe(Flow.Subscription subscription) { counted.onSubscribe(subscription); }
                    @Override public void onNext(List<ByteBuffer> buffers) { counted.onNext(buffers); }
                    @Override public void onError(Throwable error) { counted.onError(error); }
                    @Override public void onComplete() { counted.onComplete(); }
                };
            };
        }

        @Override public void close() { activeTransfers.remove(this); }
    }

    private int lastStatusCode = 0;
    private String lastErrorMessage = null;
    private String lastErrorBody = null;

    public SupabaseStorageService() {
        this(new GuardedTransport(), CONFIG_FILE);
    }

    public SupabaseStorageService(GuardedTransport guardedTransport) {
        this(guardedTransport, CONFIG_FILE);
    }

    public SupabaseStorageService(GuardedTransport guardedTransport, String configPath) {
        this.guardedTransport = (guardedTransport != null) ? guardedTransport : new GuardedTransport();
        SupabaseEndpointConfig endpointConfig = SupabaseEndpointConfig.resolve(configPath);
        this.supabaseUrl = endpointConfig.getSupabaseUrl();
        this.supabaseKey = endpointConfig.getSupabaseKey();
        this.bucket = endpointConfig.getBucket();
        this.configured = endpointConfig.isConfigured();

        if (!configured) {
            System.err.println("[SUPABASE] Remote uploads disabled until Supabase configuration is set.");
        }
    }

    public SupabaseStorageService(String supabaseUrl, String supabaseKey, String bucket, GuardedTransport guardedTransport) {
        SupabaseEndpointConfig endpointConfig = SupabaseEndpointConfig.direct(supabaseUrl, supabaseKey, bucket);
        this.supabaseUrl = endpointConfig.getSupabaseUrl();
        this.supabaseKey = endpointConfig.getSupabaseKey();
        this.bucket = endpointConfig.getBucket();
        this.guardedTransport = (guardedTransport != null) ? guardedTransport : new GuardedTransport();
        this.configured = endpointConfig.isConfigured();
    }

    public String getSupabaseUrl() {
        return supabaseUrl;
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

    public String getSupabaseKey() {
        return supabaseKey;
    }

    public boolean isConfigured() {
        return configured;
    }

    public int getLastStatusCode() {
        return lastStatusCode;
    }

    public String getLastErrorMessage() {
        return lastErrorMessage;
    }

    public String getLastErrorBody() {
        return lastErrorBody;
    }

    /**
     * Returns the signed-in user's access token, refreshing it first when it is missing or expired.
     * Supabase access tokens are short-lived; without a refresh, storage calls silently fall back to the
     * anonymous key and are rejected by storage RLS, which previously made uploads/downloads fail
     * even though the user was logged in.
     */
    String resolveAccessToken() {
        String token = SessionManager.getAccessToken();
        if (token != null && !token.isBlank() && !SupabaseAuthService.isJwtExpired(token)) {
            return token;
        }
        try {
            String refreshed = new SupabaseAuthService().getOrRefreshAccessToken();
            if (refreshed != null && !refreshed.isBlank()) {
                return refreshed;
            }
        } catch (Exception ignored) {
            // Fall through: caller reports the resulting HTTP/auth error to the user.
        }
        return token;
    }

    private String resolveCloudUserId(int userId) {
        try {
            Integer sessionUserId = SessionManager.getCurrentUserId();
            if (sessionUserId != null && sessionUserId == userId) {
                String uid = SessionManager.getSupabaseUserId();
                if (uid != null && !uid.isBlank()) {
                    return uid.trim();
                }
            }
            User sessionUser = SessionManager.restoreSession();
            if (sessionUser != null && sessionUser.getId() == userId) {
                String uid = sessionUser.getSupabaseUserId();
                if (uid != null && !uid.isBlank()) {
                    return uid.trim();
                }
            }
            User dbUser = new UserService().findById(userId);
            if (dbUser != null && dbUser.getSupabaseUserId() != null && !dbUser.getSupabaseUserId().isBlank()) {
                return dbUser.getSupabaseUserId().trim();
            }
        } catch (Exception ignored) {}
        return null;
    }

    public String buildRemotePath(int userId, int folderId, String fileName, int version) {
        String resolvedUuid = resolveCloudUserId(userId);
        if (resolvedUuid != null && !resolvedUuid.isBlank()) {
            return buildRemotePath(resolvedUuid, folderId, fileName, version);
        }
        return buildRemotePath(String.valueOf(userId), folderId, fileName, version);
    }

    public String buildRemotePathLegacy(int userId, int folderId, String fileName, int version) {
        return buildRemotePath(String.valueOf(userId), folderId, fileName, version);
    }

    public String buildRemotePath(String userFolder, int folderId, String fileName, int version) {
        return userFolder + "/" + folderId + "/" + fileName + "/version_" + version;
    }

    public boolean uploadFile(Path localFile, String remotePath) {
        return uploadFile(localFile, remotePath, resolveAccessToken());
    }

    public boolean uploadFile(Path localFile, String remotePath, String accessToken) {
        return uploadFile(localFile, remotePath, accessToken, true);
    }

    public boolean uploadBackupObject(Path localFile, String remotePath) {
        return uploadBackupObject(localFile, remotePath, resolveAccessToken());
    }

    public boolean uploadBackupObject(Path localFile, String remotePath, String accessToken) {
        return uploadFile(localFile, remotePath, accessToken, false);
    }

    private boolean uploadFile(Path localFile, String remotePath, String accessToken, boolean replace) {
        this.lastStatusCode = 0;
        this.lastErrorMessage = null;
        this.lastErrorBody = null;

        if (!configured) {
            this.lastStatusCode = 0;
            this.lastErrorMessage = "Supabase storage is not configured.";
            System.err.println("[SUPABASE] Upload failed: Supabase not configured");
            return false;
        }

        if (!Files.isRegularFile(localFile)) {
            this.lastStatusCode = 0;
            this.lastErrorMessage = "Local backup file not found at " + localFile;
            System.err.println("[SUPABASE] Upload failed: local backup file not found at " + localFile);
            return false;
        }

        try (Transfer transfer = new Transfer(true)) {
            String encodedPath = encodeStoragePath(remotePath);
            URI uploadUri = URI.create(supabaseUrl + "/storage/v1/object/" + bucket + "/" + encodedPath);
            System.out.println("[SUPABASE] Upload URL: " + uploadUri);
            HttpRequest.BodyPublisher body = HttpRequest.BodyPublishers.ofFile(localFile);
            String contentType = Files.probeContentType(localFile);
            if (contentType == null) {
                contentType = "application/octet-stream";
            }

            // If explicitly supplied token is null/blank, attempt session resolution
            if (accessToken == null || accessToken.isBlank()) {
                accessToken = resolveAccessToken();
            }
            if (accessToken == null || accessToken.isBlank()) {
                this.lastStatusCode = 401;
                this.lastErrorMessage = "Authentication required: no active user session for upload";
                System.err.println("[SUPABASE] Upload failed: unauthenticated request blocked pre-transport");
                return false;
            }
            String authHeader = "Bearer " + accessToken.trim();

            HttpRequest request = HttpRequest.newBuilder(uploadUri)
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", authHeader)
                .header("apikey", supabaseKey)
                .header("Content-Type", contentType)
                .header("x-upsert", Boolean.toString(replace))
                .POST(body.contentLength() == 0 ? HttpRequest.BodyPublishers.noBody() : transfer.trackUpload(body))
                .build();

            System.out.println("[SUPABASE] Uploading: " + remotePath);

            HttpResponse<String> response = guardedTransport.send(request, HttpResponse.BodyHandlers.ofString());

            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                System.out.println("[SUPABASE] Uploaded: " + remotePath);
                this.lastStatusCode = response.statusCode();
                return true;
            }

            handleHttpError("Upload", response.statusCode(), response.body(), null, remotePath);
            return false;
        } catch (SecurityException e) {
            this.lastStatusCode = 0;
            this.lastErrorMessage = "Security policy violation: " + e.getMessage();
            throw e;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            this.lastStatusCode = 0;
            this.lastErrorMessage = "Storage upload network error: " + e.getMessage();
            FailureLog.exception("Storage upload", e);
            return false;
        }
    }

    public boolean downloadFile(String remotePath, Path localDestination) throws java.io.IOException {
        return downloadFile(remotePath, localDestination, resolveAccessToken());
    }

    public boolean downloadFile(String remotePath, Path localDestination, String accessToken) throws java.io.IOException {
        Path destination = localDestination.toAbsolutePath();
        Path staging = Files.createTempFile(destination.getParent(), "falcon-download-", ".part");
        try (Transfer transfer = new Transfer(false)) {
            if (!downloadFile(remotePath, staging, accessToken, transfer)) return false;
            try {
                Files.move(staging, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(staging, destination, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private boolean downloadFile(String remotePath, Path localDestination, String accessToken, Transfer transfer) throws IOException {
        this.lastStatusCode = 0;
        this.lastErrorMessage = null;
        this.lastErrorBody = null;

        if (!configured) {
            System.err.println("[SUPABASE] Download failed: Supabase not configured");
            this.lastStatusCode = 0;
            this.lastErrorMessage = "Supabase storage is not configured.";
            return false;
        }

        String encodedPath = encodeStoragePath(remotePath);
        // If explicitly supplied token is null/blank, attempt session resolution
        if (accessToken == null || accessToken.isBlank()) {
            accessToken = resolveAccessToken();
        }
        if (accessToken == null || accessToken.isBlank()) {
            this.lastStatusCode = 401;
            this.lastErrorMessage = "Authentication required: no active user session for download";
            System.err.println("[SUPABASE] Download failed: unauthenticated request blocked pre-transport");
            return false;
        }
        String authHeader = "Bearer " + accessToken.trim();

        // 1. For a private bucket, attempt creating an ephemeral signed URL
        try {
            String signUrl = supabaseUrl + "/storage/v1/object/sign/" + bucket + "/" + encodedPath;
            System.out.println("[SUPABASE] Creating signed URL: " + signUrl);

            HttpRequest signRequest = HttpRequest.newBuilder(URI.create(signUrl))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", authHeader)
                .header("apikey", supabaseKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"expiresIn\": 3600}"))
                .build();

            HttpResponse<String> signResponse = guardedTransport.send(signRequest, HttpResponse.BodyHandlers.ofString());
            if (signResponse.statusCode() >= 200 && signResponse.statusCode() < 300) {
                String responseBody = signResponse.body();
                String signedPath = extractSignedUrlPath(responseBody);
                if (signedPath != null && !signedPath.isBlank()) {
                    String fullDownloadUrl = buildFullSignedUrl(signedPath);
                    System.out.println("[SUPABASE] Downloading via signed URL");

                    URI resolvedDownloadUri = URI.create(fullDownloadUrl);
                    SandboxTargetPolicy.validateUri(resolvedDownloadUri);

                    HttpRequest downloadRequest = HttpRequest.newBuilder(resolvedDownloadUri)
                        .timeout(Duration.ofSeconds(60))
                        .GET()
                        .build();

                    HttpResponse<Path> downloadResponse = guardedTransport.send(downloadRequest, transfer.trackDownload(localDestination));
                    if (downloadResponse.statusCode() >= 200 && downloadResponse.statusCode() < 300) {
                        System.out.println("[SUPABASE] Downloaded to: " + localDestination);
                        this.lastStatusCode = downloadResponse.statusCode();
                        this.lastErrorMessage = null;
                        this.lastErrorBody = null;
                        return true;
                    } else {
                        Object rawSigned = (Object) downloadResponse.body();
                        String signedBody = (rawSigned instanceof String) ? (String) rawSigned : null;
                        handleHttpError("DOWNLOAD_SIGNED", downloadResponse.statusCode(), signedBody, localDestination, remotePath);
                    }
                }
            } else {
                System.out.println("[SUPABASE] Signed URL creation returned HTTP " + signResponse.statusCode() + ", trying direct download...");
                handleHttpError("SIGN_URL", signResponse.statusCode(), signResponse.body(), null, remotePath);
            }
        } catch (SecurityException e) {
            throw e;
        } catch (java.io.IOException e) {
            if (isNetworkOrTimeoutException(e)) {
                handleNetworkException(e, remotePath, localDestination);
            }
            FailureLog.exception("Storage Signed download failed", e);
        } catch (Exception e) {
            FailureLog.exception("Storage Signed download exception", e);
        }

        // 2. Direct authenticated download (fallback / direct endpoint)
        try {
            URI downloadUri = URI.create(supabaseUrl + "/storage/v1/object/authenticated/" + bucket + "/" + encodedPath);
            System.out.println("[SUPABASE] Direct download URL: " + downloadUri);

            HttpRequest request = HttpRequest.newBuilder(downloadUri)
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", authHeader)
                .header("apikey", supabaseKey)
                .GET()
                .build();

            System.out.println("[SUPABASE] Downloading: " + remotePath);

            HttpResponse<Path> response = guardedTransport.send(request, transfer.trackDownload(localDestination));
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                System.out.println("[SUPABASE] Downloaded to: " + localDestination);
                this.lastStatusCode = response.statusCode();
                this.lastErrorMessage = null;
                this.lastErrorBody = null;
                return true;
            }

            Object rawDirect = (Object) response.body();
            String directBody = (rawDirect instanceof String) ? (String) rawDirect : null;
            handleHttpError("DOWNLOAD_DIRECT", response.statusCode(), directBody, localDestination, remotePath);
            return false;
        } catch (SecurityException e) {
            throw e;
        } catch (java.io.IOException e) {
            throw e;
        } catch (Exception e) {
            handleNetworkException(e, remotePath, localDestination);
            return false;
        }
    }

    private String extractSignedUrlPath(String json) {
        if (json == null) return null;
        int keyIndex = json.indexOf("\"signedURL\"");
        if (keyIndex == -1) return null;
        int colonIndex = json.indexOf(":", keyIndex);
        if (colonIndex == -1) return null;
        int firstQuote = json.indexOf("\"", colonIndex);
        if (firstQuote == -1) return null;
        int secondQuote = json.indexOf("\"", firstQuote + 1);
        if (secondQuote == -1) return null;
        return json.substring(firstQuote + 1, secondQuote);
    }

    public static final class StorageDownloadResult {
        private final int statusCode;
        private final Long contentLength;
        private final long bytesWritten;
        private final boolean success;
        private final String errorMessage;

        public StorageDownloadResult(int statusCode, Long contentLength, long bytesWritten, boolean success, String errorMessage) {
            this.statusCode = statusCode;
            this.contentLength = contentLength;
            this.bytesWritten = bytesWritten;
            this.success = success;
            this.errorMessage = errorMessage;
        }

        public int getStatusCode() { return statusCode; }
        public Long getContentLength() { return contentLength; }
        public long getBytesWritten() { return bytesWritten; }
        public boolean isSuccess() { return success; }
        public String getErrorMessage() { return errorMessage; }
    }

    public StorageDownloadResult downloadFileDirectAuthenticated(String remotePath, Path tempDestination, String accessToken) throws java.io.IOException {
        this.lastStatusCode = 0;
        this.lastErrorMessage = null;
        this.lastErrorBody = null;

        if (accessToken == null || accessToken.isBlank()) {
            throw new SecurityException("Authentication required: missing or blank access token for storage download.");
        }

        if (!configured) {
            String errMsg = "Supabase storage is not configured.";
            this.lastStatusCode = 0;
            this.lastErrorMessage = errMsg;
            return new StorageDownloadResult(0, null, 0L, false, errMsg);
        }

        if (remotePath == null || remotePath.isBlank()) {
            String errMsg = "Remote path cannot be null or blank.";
            this.lastStatusCode = 0;
            this.lastErrorMessage = errMsg;
            return new StorageDownloadResult(0, null, 0L, false, errMsg);
        }

        if (tempDestination == null) {
            String errMsg = "Temporary destination path cannot be null.";
            this.lastStatusCode = 0;
            this.lastErrorMessage = errMsg;
            return new StorageDownloadResult(0, null, 0L, false, errMsg);
        }

        try {
            if (tempDestination.getParent() != null) {
                Files.createDirectories(tempDestination.getParent());
            }
            Files.deleteIfExists(tempDestination);
        } catch (IOException ioe) {
            this.lastStatusCode = 0;
            this.lastErrorMessage = "Failed to prepare temporary destination directory: " + ioe.getMessage();
            throw ioe;
        }

        try (Transfer transfer = new Transfer(false)) {
            String encodedPath = encodeStoragePath(remotePath);
            URI downloadUri = URI.create(supabaseUrl + "/storage/v1/object/authenticated/" + bucket + "/" + encodedPath);
            SandboxTargetPolicy.validateUri(downloadUri);

            HttpRequest request = HttpRequest.newBuilder(downloadUri)
                .timeout(Duration.ofMinutes(10))
                .header("Authorization", "Bearer " + accessToken.trim())
                .header("apikey", supabaseKey)
                .GET()
                .build();

            HttpResponse<Path> response = guardedTransport.send(request, transfer.trackDownload(tempDestination));
            int status = response.statusCode();
            this.lastStatusCode = status;

            if (status == 200) {
                Long contentLength = null;
                Optional<String> clHeader = response.headers().firstValue("Content-Length");
                if (clHeader.isPresent()) {
                    try {
                        contentLength = Long.parseLong(clHeader.get().trim());
                    } catch (NumberFormatException ignore) {}
                }
                long bytesWritten = Files.exists(tempDestination) ? Files.size(tempDestination) : 0L;
                this.lastErrorMessage = null;
                this.lastErrorBody = null;
                return new StorageDownloadResult(200, contentLength, bytesWritten, true, null);
            } else {
                String errorBody = "";
                try {
                    if (Files.exists(tempDestination)) {
                        errorBody = Files.readString(tempDestination);
                    }
                } catch (Exception ignore) {}
                try {
                    Files.deleteIfExists(tempDestination);
                } catch (Exception ignore) {}

                String parsedMessage = extractServerErrorMessage(errorBody);
                String errMsg = "HTTP " + status + " on Storage GET: " + remotePath;
                if (status == 400) {
                    if (parsedMessage != null && !parsedMessage.isBlank()) {
                        errMsg = "HTTP 400: " + parsedMessage;
                    } else {
                        errMsg = "HTTP 400: Storage request failed";
                    }
                } else if (status == 401) {
                    errMsg = "HTTP 401: Unauthorized - invalid or expired session token";
                } else if (status == 403) {
                    errMsg = "HTTP 403: Forbidden - storage security policy denied access";
                } else if (status == 404) {
                    errMsg = "HTTP 404: Storage object not found (" + remotePath + ")";
                } else if (status >= 500) {
                    errMsg = "HTTP " + status + ": Remote storage server error";
                } else if (parsedMessage != null && !parsedMessage.isBlank()) {
                    errMsg = "HTTP " + status + ": " + parsedMessage;
                }
                this.lastErrorMessage = errMsg;
                this.lastErrorBody = errorBody;
                return new StorageDownloadResult(status, null, 0L, false, errMsg);
            }
        } catch (SecurityException e) {
            try { Files.deleteIfExists(tempDestination); } catch (Exception ignore) {}
            this.lastStatusCode = 0;
            this.lastErrorMessage = "Security policy violation: " + e.getMessage();
            throw e;
        } catch (Exception e) {
            try { Files.deleteIfExists(tempDestination); } catch (Exception ignore) {}
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            this.lastStatusCode = 0;
            this.lastErrorMessage = "Storage download error: " + e.getMessage();
            if (e instanceof IOException) {
                throw (IOException) e;
            }
            throw new IOException("Storage download error: " + e.getMessage(), e);
        }
    }

    public boolean deleteFile(String remotePath, String accessToken) {
        if (!configured || remotePath == null || remotePath.isBlank()) {
            return false;
        }
        try {
            String cleanRemotePath = remotePath.trim();
            while (cleanRemotePath.startsWith("/")) {
                cleanRemotePath = cleanRemotePath.substring(1);
            }
            while (cleanRemotePath.endsWith("/")) {
                cleanRemotePath = cleanRemotePath.substring(0, cleanRemotePath.length() - 1);
            }
            if (cleanRemotePath.isBlank()) {
                return false;
            }

            // If explicitly supplied token is null/blank, attempt session resolution
            if (accessToken == null || accessToken.isBlank()) {
                accessToken = resolveAccessToken();
            }
            if (accessToken == null || accessToken.isBlank()) {
                this.lastStatusCode = 401;
                this.lastErrorMessage = "Authentication required: no active user session for delete";
                System.err.println("[SUPABASE] Delete failed: unauthenticated request blocked pre-transport");
                return false;
            }
            String authHeader = "Bearer " + accessToken.trim();

            // 1. Canonical Supabase Storage API: Bulk delete endpoint DELETE /storage/v1/object/{bucket} with prefixes body
            URI bulkDeleteUri = URI.create(supabaseUrl + "/storage/v1/object/" + bucket);
            String jsonPayload = "{\"prefixes\":[" + SupabaseAuthService.escapeJson(cleanRemotePath) + "]}";
            HttpRequest bulkRequest = HttpRequest.newBuilder(bulkDeleteUri)
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", authHeader)
                .header("apikey", supabaseKey)
                .header("Content-Type", "application/json")
                .method("DELETE", HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

            HttpResponse<String> bulkResponse = guardedTransport.send(bulkRequest, HttpResponse.BodyHandlers.ofString());
            int bulkStatus = bulkResponse.statusCode();
            String bulkBody = bulkResponse.body();

            if (bulkStatus >= 200 && bulkStatus < 300) {
                if (isSuccessfulBulkDeleteResponse(bulkBody, cleanRemotePath)) {
                    return true;
                }
                // If bulk delete returned 2xx but body is "[]" or error, 0 rows were deleted (RLS or not found)
                System.err.println("[SUPABASE] Bulk delete returned HTTP " + bulkStatus + " without confirming removal");
                return false;
            }

            // 2. Fallback: single object DELETE /storage/v1/object/{bucket}/{wildcard}
            // Only attempt if bulk delete returned a 404 or 405 (endpoint not supported)
            if (bulkStatus == 404 || bulkStatus == 405) {
                String encodedPath = encodeStoragePath(cleanRemotePath);
                URI deleteUri = URI.create(supabaseUrl + "/storage/v1/object/" + bucket + "/" + encodedPath);
                HttpRequest request = HttpRequest.newBuilder(deleteUri)
                    .timeout(Duration.ofSeconds(30))
                    .header("Authorization", authHeader)
                    .header("apikey", supabaseKey)
                    .DELETE()
                    .build();

                HttpResponse<String> response = guardedTransport.send(request, HttpResponse.BodyHandlers.ofString());
                int singleStatus = response.statusCode();
                if (singleStatus >= 200 && singleStatus < 300) {
                    // Must confirm actual absence via checkObjectExistence before claiming success,
                    // because Fastify can return 200 even when 0 records were deleted.
                    ObjectExistence postCheck = checkObjectExistence(cleanRemotePath, accessToken);
                    if (postCheck == ObjectExistence.ABSENT) {
                        return true;
                    }
                    System.err.println("[SUPABASE] Single object delete returned 2xx but object still exists: " + cleanRemotePath);
                }
            }

            return false;
        } catch (Exception e) {
            FailureLog.exception("Storage Delete object failed", e);
            return false;
        }
    }

    public static boolean isSuccessfulBulkDeleteResponse(String body, String remotePath) {
        if (body == null || body.isBlank()) {
            return false;
        }
        String trimmed = body.trim();
        // Empty array indicates 0 objects deleted
        if (trimmed.equals("[]") || trimmed.matches("^\\[\\s*\\]$")) {
            return false;
        }
        // Error payload or HTML response
        if (trimmed.startsWith("{") || trimmed.startsWith("<") || trimmed.contains("\"error\":") || trimmed.contains("\"statusCode\":")) {
            return false;
        }
        if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
            if (remotePath != null && !remotePath.isBlank()) {
                String cleanTarget = remotePath.trim();
                while (cleanTarget.startsWith("/")) cleanTarget = cleanTarget.substring(1);
                while (cleanTarget.endsWith("/")) cleanTarget = cleanTarget.substring(0, cleanTarget.length() - 1);

                String leaf = cleanTarget;
                int lastSlash = cleanTarget.lastIndexOf('/');
                if (lastSlash != -1 && lastSlash < cleanTarget.length() - 1) {
                    leaf = cleanTarget.substring(lastSlash + 1);
                }

                // Verify targeted path or leaf is explicitly referenced in the returned deleted array
                return trimmed.contains("\"" + cleanTarget + "\"")
                    || trimmed.contains(cleanTarget)
                    || trimmed.contains("\"" + leaf + "\"");
            }
            return trimmed.contains("\"name\"") || (trimmed.length() > 2 && trimmed.contains("{"));
        }
        return false;
    }

    public enum ObjectExistence {
        EXISTS,
        ABSENT,
        INCONCLUSIVE
    }

    public ObjectExistence checkObjectExistence(String remotePath) {
        return checkObjectExistence(remotePath, resolveAccessToken());
    }

    public ObjectExistence checkObjectExistence(String remotePath, String accessToken) {
        if (!configured || remotePath == null || remotePath.isBlank()) {
            return ObjectExistence.INCONCLUSIVE;
        }
        try {
            String encodedPath = encodeStoragePath(remotePath);
            // Read Storage metadata since a cached object response can outlive a successful delete.
            String probeUrl = supabaseUrl + "/storage/v1/object/info/authenticated/" + bucket + "/" + encodedPath;
            // If explicitly supplied token is null/blank, attempt session resolution
            if (accessToken == null || accessToken.isBlank()) {
                accessToken = resolveAccessToken();
            }
            if (accessToken == null || accessToken.isBlank()) {
                this.lastStatusCode = 401;
                this.lastErrorMessage = "Authentication required: no active user session for existence check";
                System.err.println("[SUPABASE] Existence check failed: unauthenticated request blocked pre-transport");
                return ObjectExistence.INCONCLUSIVE;
            }
            String authHeader = "Bearer " + accessToken.trim();

            HttpRequest request = HttpRequest.newBuilder(URI.create(probeUrl))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", authHeader)
                .header("apikey", supabaseKey)
                .GET()
                .build();

            HttpResponse<String> response = guardedTransport.send(request, HttpResponse.BodyHandlers.ofString());
            int code = response.statusCode();
            String body = response.body();

            if (code >= 200 && code < 300) {
                return ObjectExistence.EXISTS;
            } else if (code == 404) {
                return ObjectExistence.ABSENT;
            } else if (code == 400 && isConfirmedAbsentResponseBody(body)) {
                return ObjectExistence.ABSENT;
            } else {
                System.err.println("[SUPABASE] Existence check inconclusive (HTTP " + code + ")");
                return ObjectExistence.INCONCLUSIVE;
            }
        } catch (Exception e) {
            FailureLog.exception("Storage Existence check inconclusive (exception)", e);
            return ObjectExistence.INCONCLUSIVE;
        }
    }

    public static boolean isConfirmedAbsentResponseBody(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        String lower = body.toLowerCase();
        boolean hasNotFound = lower.contains("\"error\":\"not_found\"")
            || lower.contains("\"error\": \"not_found\"")
            || lower.contains("\"error\":\"notfound\"")
            || lower.contains("\"not_found\"")
            || lower.contains("nosuchkey")
            || lower.contains("object not found")
            || lower.contains("resource was not found");

        boolean has404Status = lower.contains("\"statuscode\":\"404\"")
            || lower.contains("\"statuscode\": 404")
            || lower.contains("\"status\":404")
            || lower.contains("\"status\": 404");

        return hasNotFound || has404Status;
    }

    public boolean fileExists(String remotePath) {
        return fileExists(remotePath, resolveAccessToken());
    }

    public boolean fileExists(String remotePath, String accessToken) {
        return checkObjectExistence(remotePath, accessToken) == ObjectExistence.EXISTS;
    }

    public boolean isFileConfirmedAbsent(String remotePath) {
        return isFileConfirmedAbsent(remotePath, resolveAccessToken());
    }

    public boolean isFileConfirmedAbsent(String remotePath, String accessToken) {
        return checkObjectExistence(remotePath, accessToken) == ObjectExistence.ABSENT;
    }

    public String buildFullSignedUrl(String signedPath) {
        if (signedPath == null || signedPath.isBlank()) {
            return "";
        }
        String trimmed = signedPath.trim();
        String base;
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            base = trimmed;
        } else if (trimmed.startsWith("/storage/v1")) {
            base = supabaseUrl + trimmed;
        } else if (trimmed.startsWith("/")) {
            base = supabaseUrl + "/storage/v1" + trimmed;
        } else {
            base = supabaseUrl + "/storage/v1/" + trimmed;
        }

        // Supabase returns signedURL which may have unencoded or partially encoded characters.
        // Properly encode the path portion before the query string without double encoding or double slashes.
        int qIdx = base.indexOf('?');
        if (qIdx != -1) {
            String pathPart = base.substring(0, qIdx);
            String queryPart = base.substring(qIdx);
            return encodeUrlPath(pathPart) + queryPart;
        }
        return encodeUrlPath(base);
    }

    public String encodeUrlPath(String pathUrl) {
        if (pathUrl == null || pathUrl.isBlank()) return "";
        int schemeEnd = pathUrl.indexOf("://");
        int hostStart = (schemeEnd != -1) ? schemeEnd + 3 : 0;
        int pathStart = pathUrl.indexOf('/', hostStart);
        if (pathStart == -1) return pathUrl;

        String prefix = pathUrl.substring(0, pathStart);
        String path = pathUrl.substring(pathStart);
        String cleanPath = path.startsWith("/") ? path.substring(1) : path;
        String[] segments = cleanPath.split("/", -1);
        StringBuilder sb = new StringBuilder(prefix);
        if (path.startsWith("/")) {
            sb.append('/');
        }
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                sb.append('/');
            }
            sb.append(encodePathSegment(segments[i]));
        }
        return sb.toString();
    }

    public static String encodePathSegment(String segment) {
        if (segment == null || segment.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int len = segment.length();
        for (int i = 0; i < len; i++) {
            char c = segment.charAt(i);
            if (c == '%' && i + 2 < len && isHex(segment.charAt(i + 1)) && isHex(segment.charAt(i + 2))) {
                sb.append('%');
                sb.append(segment.charAt(i + 1));
                sb.append(segment.charAt(i + 2));
                i += 2;
                continue;
            }
            if (isPcharAllowed(c)) {
                sb.append(c);
            } else {
                byte[] bytes = String.valueOf(c).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                for (byte b : bytes) {
                    sb.append(String.format("%%%02X", b & 0xFF));
                }
            }
        }
        return sb.toString();
    }

    private static boolean isHex(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isPcharAllowed(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
            || c == '-' || c == '.' || c == '_' || c == '~'
            || c == '!' || c == '$' || c == '&' || c == '\'' || c == '(' || c == ')'
            || c == '*' || c == '+' || c == ',' || c == ';' || c == '=' || c == ':' || c == '@';
    }

    private boolean isNetworkOrTimeoutException(Throwable e) {
        while (e != null) {
            String name = e.getClass().getName();
            if (name.contains("Connect") || name.contains("Timeout") || name.contains("UnknownHost")
                    || name.contains("UnresolvedAddress") || name.contains("SSL")) {
                return true;
            }
            e = e.getCause();
        }
        return false;
    }

    private void handleHttpError(String action, int statusCode, Path localDestination, String remotePath) {
        handleHttpError(action, statusCode, null, localDestination, remotePath);
    }

    private void handleHttpError(String action, int statusCode, String rawBody, Path localDestination, String remotePath) {
        this.lastStatusCode = statusCode;
        String errorBody = (rawBody != null && !rawBody.isBlank()) ? rawBody : "";
        try {
            if (errorBody.isEmpty() && localDestination != null && Files.exists(localDestination)) {
                errorBody = Files.readString(localDestination);
            }
        } catch (Exception ignore) {}
        try {
            if (localDestination != null) {
                Files.deleteIfExists(localDestination);
            }
        } catch (Exception ignore) {}
        if (!errorBody.isEmpty()) {
            this.lastErrorBody = errorBody;
        } else if (this.lastErrorBody != null && !this.lastErrorBody.isEmpty()) {
            errorBody = this.lastErrorBody;
        }

        String parsedMessage = extractServerErrorMessage(errorBody);

        String errorCode = errorBody.toLowerCase(java.util.Locale.ROOT);
        if (statusCode == 507 || errorCode.contains("storagequota") || errorCode.contains("quota exceeded")) {
            this.lastErrorMessage = "Storage quota exceeded. Free cloud space before retrying.";
        } else if (statusCode == 413 || errorCode.contains("entitytoolarge")) {
            this.lastErrorMessage = "The file exceeds the cloud upload size limit.";
        } else if (statusCode == 400) {
            if (parsedMessage != null && !parsedMessage.isBlank()) {
                this.lastErrorMessage = "HTTP 400: " + parsedMessage;
            } else {
                this.lastErrorMessage = "HTTP 400: Storage request failed";
            }
        } else if (statusCode == 401) {
            this.lastErrorMessage = "HTTP 401: Unauthorized - invalid or expired session token";
        } else if (statusCode == 403) {
            this.lastErrorMessage = "HTTP 403: Forbidden - storage security policy denied access";
        } else if (statusCode == 404) {
            this.lastErrorMessage = "HTTP 404: Storage object not found (" + remotePath + ")";
        } else if (statusCode >= 500) {
            this.lastErrorMessage = "HTTP " + statusCode + ": Remote storage server error";
        } else {
            if (parsedMessage != null && !parsedMessage.isBlank()) {
                this.lastErrorMessage = "HTTP " + statusCode + ": " + parsedMessage;
            } else {
                this.lastErrorMessage = "HTTP " + statusCode + ": Storage request failed";
            }
        }

        FailureLog.record("Storage " + action + " failed (HTTP " + statusCode + ")");
    }

    private String extractServerErrorMessage(String json) {
        if (json == null || json.isBlank()) return null;
        String trimmed = json.trim();
        String msg = extractJsonField(trimmed, "message");
        if (msg != null && !msg.isBlank()) return sanitizeErrorString(msg);
        String err = extractJsonField(trimmed, "error");
        if (err != null && !err.isBlank()) return sanitizeErrorString(err);
        String shortMsg = extractJsonField(trimmed, "msg");
        if (shortMsg != null && !shortMsg.isBlank()) return sanitizeErrorString(shortMsg);
        if (!trimmed.startsWith("{") && trimmed.length() < 200) {
            return sanitizeErrorString(trimmed);
        }
        return null;
    }

    private String extractJsonField(String json, String key) {
        if (json == null) return null;
        String pattern = "\"" + key + "\"";
        int keyIndex = json.indexOf(pattern);
        if (keyIndex == -1) return null;
        int colonIndex = json.indexOf(':', keyIndex + pattern.length());
        if (colonIndex == -1) return null;
        int firstQuote = json.indexOf('"', colonIndex + 1);
        if (firstQuote == -1) return null;
        int secondQuote = json.indexOf('"', firstQuote + 1);
        if (secondQuote == -1) return null;
        return json.substring(firstQuote + 1, secondQuote);
    }

    private String sanitizeErrorString(String text) {
        if (text == null) return null;
        return text.replaceAll("(?i)bearer\\s+[A-Za-z0-9._~+/-]+", "Bearer [REDACTED]")
                   .replaceAll("token=[^&\\s]+", "token=[REDACTED]")
                   .replaceAll("(?i)apikey=[^&\\s]+", "apikey=[REDACTED]");
    }

    private void handleNetworkException(Exception e, String remotePath, Path localDestination) throws java.io.IOException {
        if (e instanceof SecurityException) {
            throw (SecurityException) e;
        }
        if (e instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
        System.err.println("[SUPABASE DIAGNOSTICS] Action: DOWNLOAD");
        System.err.println("[SUPABASE DIAGNOSTICS] Bucket: " + bucket);
        System.err.println("[SUPABASE DIAGNOSTICS] Requested Key: " + remotePath);
        FailureLog.exception("Storage download", e);
        try { Files.deleteIfExists(localDestination); } catch (Exception ignore) {}
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        String msg = root.getMessage();
        if (msg == null || msg.trim().isEmpty() || "null".equals(msg)) {
            msg = root.getClass().getSimpleName();
        }
        if (root != e) {
            msg = e.getClass().getSimpleName() + " -> " + msg;
        }
        throw new java.io.IOException("Supabase connection failed: " + msg, e);
    }

    private String normalizeUrl(String url) {
        if (url == null) {
            return null;
        }
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    public String encodeStoragePath(String remotePath) {
        if (remotePath == null || remotePath.isBlank()) {
            return "";
        }
        String cleanPath = remotePath.trim();
        while (cleanPath.startsWith("/")) {
            cleanPath = cleanPath.substring(1);
        }
        while (cleanPath.endsWith("/")) {
            cleanPath = cleanPath.substring(0, cleanPath.length() - 1);
        }
        String[] segments = cleanPath.split("/", -1);
        StringBuilder encoded = new StringBuilder();
        for (int i = 0; i < segments.length; i++) {
            if (i > 0) {
                encoded.append('/');
            }
            encoded.append(encodePathSegment(segments[i]));
        }
        return encoded.toString();
    }
}
