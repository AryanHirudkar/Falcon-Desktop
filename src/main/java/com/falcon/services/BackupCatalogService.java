package com.falcon.services;

import com.falcon.database.DatabaseManager;
import com.falcon.models.Backup;
import com.falcon.models.Folder;
import com.falcon.services.net.GuardedTransport;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import static com.falcon.services.SupabaseAuthService.escapeJson;

/** Owner-only backup inventory, with a per-account offline SQLite copy. */
public final class BackupCatalogService {
    public record Version(String objectKey, String repositoryKey, String repositoryName, String relativePath,
                          int version, String sha256, String createdAt, boolean catalogued, String label,
                          boolean pinned) {
        public String fileName() {
            return relativePath.substring(Math.max(relativePath.lastIndexOf('/'), relativePath.lastIndexOf('\\')) + 1);
        }
    }
    record Reservation(String objectKey, int version) {}

    private final SupabaseStorageService storage;
    private final GuardedTransport transport;
    private final Supplier<String> accessToken;

    public BackupCatalogService(SupabaseStorageService storage) {
        this(storage, new GuardedTransport(), () -> new SupabaseAuthService().getOrRefreshAccessToken());
    }

    public BackupCatalogService(SupabaseStorageService storage, GuardedTransport transport,
                                Supplier<String> accessToken) {
        this.storage = storage;
        this.transport = transport;
        this.accessToken = accessToken;
    }

    public List<Version> refresh(int userId, List<Folder> folders, List<Backup> backups) {
        String owner = currentOwner(userId);
        if (owner == null) return List.of();
        try {
            List<Version> versions = fetch(owner);
            Map<Integer, Folder> origins = new java.util.HashMap<>();
            for (Folder folder : folders) origins.put(folder.getId(), folder);
            Map<String, Backup> byObject = new java.util.HashMap<>();
            var duplicateKeys = new HashSet<String>();
            for (Backup backup : backups) {
                String key = backup.getRemotePath();
                if (key != null && byObject.putIfAbsent(key, backup) != null) duplicateKeys.add(key);
            }
            boolean imported = false;
            for (Version version : versions) {
                Backup backup = byObject.get(version.objectKey());
                Folder folder = backup == null ? null : origins.get(backup.getFolderId());
                if (version.catalogued() || folder == null || duplicateKeys.contains(version.objectKey())) continue;
                String relative = relativePath(folder, backup.getOriginalPath());
                if (relative == null || !version.fileName().equalsIgnoreCase(backup.getFileName())) continue;
                rpc(owner, "falcon_import_backup", """
                        {"p_object_key":%s,"p_repository_name":%s,"p_relative_path":%s,
                         "p_label":%s,"p_note":%s,"p_pinned":%b}
                        """.formatted(escapeJson(version.objectKey()), escapeJson(folder.getFolderName()),
                        escapeJson(relative), escapeJson(backup.getLabel()), escapeJson(backup.getNote()), backup.isPinned()));
                imported = true;
            }
            return imported ? fetch(owner) : versions;
        } catch (CatalogUnavailable ignored) {
            return readCache(owner);
        } catch (IOException | SQLException e) {
            System.err.println("[CATALOG] Refresh failed; using the last synchronized inventory.");
            return readCache(owner);
        }
    }

    private List<Version> fetch(String owner) throws IOException, SQLException {
        List<Version> versions = new ArrayList<>();
        List<String> pages = new ArrayList<>();
        var seen = new HashSet<String>();
        String after = "";
        while (true) {
            String body = rpc(owner, "falcon_list_backups", "{\"p_after\":" + escapeJson(after) + "}").strip();
            List<Version> page = versions(body);
            for (Version version : page) {
                if (!seen.add(version.objectKey())) throw new IOException("Duplicate cloud object in inventory");
            }
            versions.addAll(page);
            if (!page.isEmpty()) pages.add(body.substring(1, body.length() - 1));
            if (page.size() < 200) break;
            after = page.getLast().objectKey();
        }
        try (var connection = DatabaseManager.getConnection()) {
            ensureCache(connection);
            try (var save = connection.prepareStatement("""
                    INSERT INTO cloud_backup_cache(owner_id, payload) VALUES (?, ?)
                    ON CONFLICT(owner_id) DO UPDATE SET payload=excluded.payload
                    """)) {
                save.setString(1, owner);
                save.setString(2, "[" + String.join(",", pages) + "]");
                save.executeUpdate();
            }
        }
        return versions;
    }

    private List<Version> readCache(String owner) {
        try (var connection = DatabaseManager.getConnection()) {
            ensureCache(connection);
            try (var read = connection.prepareStatement("SELECT payload FROM cloud_backup_cache WHERE owner_id=?")) {
                read.setString(1, owner);
                try (var result = read.executeQuery()) {
                    return result.next() ? versions(result.getString(1)) : List.of();
                }
            }
        } catch (SQLException | IOException e) {
            return List.of();
        }
    }

    private static void ensureCache(java.sql.Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS cloud_backup_cache (
                        owner_id TEXT PRIMARY KEY, payload TEXT NOT NULL
                    )
                    """);
        }
    }

    Reservation reserve(Folder folder, String original, Path staged, String sha256, String repositoryKey, int localVersion)
            throws IOException {
        String owner = currentOwner(folder.getUserId());
        if (owner == null) throw new IOException("Sign in to reserve a cloud backup");
        String relative = relativePath(folder, original);
        if (relative == null || sha256 == null) throw new IOException("Could not identify the backup source");
        UUID operation = UUID.randomUUID();
        Object payload = parse(rpc(owner, "falcon_reserve_backup", """
                {"p_repository_key":%s,"p_name":%s,"p_relative_path":%s,
                 "p_operation_id":%s,"p_sha256":%s,"p_size_bytes":%d,"p_local_version":%d}
                """.formatted(escapeJson(repositoryKey), escapeJson(folder.getFolderName()), escapeJson(relative),
                escapeJson(operation.toString()), escapeJson(sha256), Files.size(staged), localVersion)));
        if (!(payload instanceof Map<?, ?> row) || !(row.get("version") instanceof Number number)
                || !(owner + "/catalog/" + operation).equals(row.get("object_key"))) {
            throw new IOException("Invalid backup reservation response");
        }
        return new Reservation((String) row.get("object_key"), number.intValue());
    }

    boolean upload(int userId, Path source, Reservation reservation) throws IOException {
        String owner = currentOwner(userId);
        if (owner == null || !reservation.objectKey().startsWith(owner + "/catalog/")) {
            throw new IOException("Sign in to upload this backup");
        }
        return storage.uploadBackupObject(source, reservation.objectKey(), token(owner));
    }

    void verifyForSharing(int userId, String objectKey, int expectedVersion) throws IOException {
        String owner = currentOwner(userId);
        if (owner == null || !objectKey.startsWith(owner + "/catalog/")) {
            throw new IOException("No matching cloud backup owner");
        }
        Object response = parse(rpc(owner, "falcon_get_backup", "{\"p_object_key\":" + escapeJson(objectKey) + "}"));
        if (!(response instanceof Map<?, ?> row)) throw new IOException("Cloud backup unavailable");
        Version active = version(row);
        if (!objectKey.equals(active.objectKey()) || active.version() != expectedVersion
                || !active.catalogued() || active.sha256() == null) {
            throw new IOException("Cloud backup metadata does not match the selected version");
        }
        Path staged = Files.createTempFile("falcon-share-verify-", ".tmp");
        try {
            var result = storage.downloadFileDirectAuthenticated(objectKey, staged, token(owner));
            if (!result.isSuccess() || (result.getContentLength() != null
                    && result.getContentLength() != Files.size(staged))
                    || !active.sha256().equalsIgnoreCase(BackupService.sha256(staged))) {
                throw new IOException("Cloud backup content did not match its recorded checksum");
            }
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    boolean edit(int userId, String objectKey, String label, String note, Boolean pinned) throws IOException {
        String owner = currentOwner(userId);
        if (owner == null) return false;
        return Boolean.TRUE.equals(parse(rpc(owner, "falcon_edit_backup", """
                {"p_object_key":%s,"p_label":%s,"p_note":%s,"p_pinned":%s}
                """.formatted(escapeJson(objectKey), escapeJson(label), escapeJson(note), pinned))));
    }

    public void download(int userId, Version version, Path target, BackupService backupService) throws IOException {
        download(userId, version.objectKey(), target, backupService);
    }

    void download(int userId, String objectKey, Path target, BackupService backupService) throws IOException {
        String owner = currentOwner(userId);
        if (owner == null) throw new IOException("Sign in to download the backup.");
        // The cache stays readable offline, but downloads require live owner verification.
        Version active = null;
        try {
            Object response = parse(rpc(owner, "falcon_get_backup", "{\"p_object_key\":" + escapeJson(objectKey) + "}"));
            if (response instanceof Map<?, ?> row) active = version(row);
        } catch (CatalogUnavailable unavailable) {
            throw new IOException("The cloud catalog is temporarily unavailable.");
        }
        if (active == null || !active.objectKey().equals(objectKey)) {
            throw new IOException("This backup is no longer available to your account.");
        }
        Path destination = target.toAbsolutePath().normalize();
        Path staging = Files.createTempFile(destination.getParent(), ".falcon-catalog-", ".tmp");
        try {
            if (!storage.downloadFile(active.objectKey(), staging, token(owner))) {
                throw new IOException("Cloud download failed. Check your connection and try again.");
            }
            if (active.sha256() != null && !active.sha256().equals(backupService.computeFileHash(staging))) {
                throw new IOException("The downloaded file did not match the backup checksum.");
            }
            try {
                Files.move(staging, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(staging, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(staging);
        }
    }

    private static String relativePath(Folder folder, String original) {
        try {
            Path root = Path.of(folder.getFolderPath()).toAbsolutePath().normalize();
            Path file = Path.of(original).toAbsolutePath().normalize();
            return file.startsWith(root) && !file.equals(root)
                    ? root.relativize(file).toString().replace('\\', '/') : null;
        } catch (java.nio.file.InvalidPathException e) {
            return null;
        }
    }

    private static String currentOwner(int userId) {
        return Integer.valueOf(userId).equals(SessionManager.getCurrentUserId())
                ? SessionManager.getSupabaseUserId() : null;
    }

    private String token(String owner) throws IOException {
        String token = accessToken.get();
        if (token == null || token.isBlank() || !owner.equals(SessionManager.getSupabaseUserId())) {
            throw new IOException("No active cloud session");
        }
        return token;
    }

    private String rpc(String owner, String function, String body) throws IOException {
        if (!storage.isConfigured()) throw new CatalogUnavailable();
        HttpRequest request = HttpRequest.newBuilder(URI.create(storage.getSupabaseUrl() + "/rest/v1/rpc/" + function))
                .timeout(Duration.ofSeconds(20))
                .header("apikey", storage.getSupabaseKey())
                .header("Authorization", "Bearer " + token(owner))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        try {
            HttpResponse<String> response = transport.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404 && response.body().contains("PGRST202")) throw new CatalogUnavailable();
            if (response.statusCode() / 100 != 2) throw new IOException("Cloud catalog HTTP " + response.statusCode());
            return response.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Cloud catalog request interrupted", e);
        }
    }

    static final class CatalogUnavailable extends IOException {}

    String repositoryKey(Folder folder, String owner, List<Backup> localBackups) throws IOException {
        String oldPrefix = owner + "/" + folder.getId() + "/";
        boolean hasLegacyObjects = false;
        for (Backup backup : localBackups) {
            if (backup.getFolderId() == folder.getId() && backup.getRemotePath() != null
                    && backup.getRemotePath().startsWith(oldPrefix)) {
                hasLegacyObjects = true;
                break;
            }
        }
        try (var connection = DatabaseManager.getConnection(); var statement = connection.createStatement()) {
            statement.execute("CREATE TABLE IF NOT EXISTS cloud_catalog_device (id INTEGER PRIMARY KEY, device_uuid TEXT NOT NULL)");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS cloud_catalog_bindings (
                        owner_id TEXT NOT NULL, folder_id INTEGER NOT NULL, repository_key TEXT NOT NULL,
                        PRIMARY KEY(owner_id, folder_id)
                    )
                    """);
            try (var insert = connection.prepareStatement(
                    "INSERT OR IGNORE INTO cloud_catalog_device (id, device_uuid) VALUES (1, ?)")) {
                insert.setString(1, UUID.randomUUID().toString());
                insert.executeUpdate();
            }
            try (var bind = connection.prepareStatement("""
                    INSERT OR IGNORE INTO cloud_catalog_bindings (owner_id, folder_id, repository_key)
                    SELECT ?, ?, CASE WHEN ? THEN 'legacy:' || ? ELSE 'device:' || device_uuid || ':' || ? END
                    FROM cloud_catalog_device WHERE id=1
                    """);
                 var find = connection.prepareStatement("""
                    SELECT repository_key FROM cloud_catalog_bindings WHERE owner_id=? AND folder_id=?
                    """)) {
                bind.setString(1, owner);
                bind.setInt(2, folder.getId());
                bind.setBoolean(3, hasLegacyObjects);
                bind.setInt(4, folder.getId());
                bind.setInt(5, folder.getId());
                bind.executeUpdate();
                find.setString(1, owner);
                find.setInt(2, folder.getId());
                try (var result = find.executeQuery()) {
                    if (!result.next()) throw new IOException("Missing device catalog identity");
                    return result.getString(1);
                }
            }
        } catch (SQLException e) {
            throw new IOException("Could not read the device catalog identity", e);
        }
    }

    private static Object parse(String json) throws IOException {
        try {
            return PaymentService.Rfc8259Parser.parse(json);
        } catch (PaymentService.Rfc8259Parser.JsonParseException e) {
            throw new IOException("Malformed cloud catalog response", e);
        }
    }

    private static List<Version> versions(String json) throws IOException {
        if (!(parse(json) instanceof List<?> rows)) throw new IOException("Invalid cloud catalog page");
        List<Version> versions = new ArrayList<>();
        for (Object value : rows) {
            if (!(value instanceof Map<?, ?> row)) throw new IOException("Invalid cloud catalog entry");
            versions.add(version(row));
        }
        return versions;
    }

    private static Version version(Map<?, ?> row) throws IOException {
        if (!(row.get("object_key") instanceof String key) || !(row.get("relative_path") instanceof String relative)
                || !(row.get("repository_key") instanceof String repo) || !(row.get("repository_name") instanceof String name)
                || !(row.get("version") instanceof Number number)) throw new IOException("Missing cloud backup metadata");
        return new Version(key, repo, name, relative, number.intValue(), (String) row.get("sha256"),
                (String) row.get("created_at"), Boolean.TRUE.equals(row.get("catalogued")),
                (String) row.get("label"), Boolean.TRUE.equals(row.get("pinned")));
    }
}
