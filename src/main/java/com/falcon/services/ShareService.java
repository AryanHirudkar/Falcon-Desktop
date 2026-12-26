// 
// Decompiled by Procyon v0.6.0
// 

package com.falcon.services;

import com.falcon.app.AppPaths;
import com.falcon.app.FailureLog;
import java.nio.file.StandardCopyOption;
import java.nio.file.CopyOption;
import java.util.function.Function;
import java.util.Map;
import java.util.LinkedHashMap;
import java.nio.file.attribute.FileAttribute;
import java.util.stream.Stream;
import java.util.Set;
import java.util.Comparator;
import java.util.Collections;
import java.util.Collection;
import java.nio.file.FileVisitOption;
import java.util.LinkedHashSet;
import com.falcon.models.Folder;
import java.time.ZoneId;
import java.time.Instant;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.sql.ResultSet;
import java.sql.PreparedStatement;
import java.sql.Connection;
import java.nio.file.Path;
import com.falcon.models.Backup;
import java.sql.SQLException;
import com.falcon.database.DatabaseManager;
import java.time.LocalDateTime;
import java.util.UUID;
import com.falcon.models.Share;
import com.falcon.models.User;
import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.net.http.HttpRequest;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import com.falcon.services.net.GuardedTransport;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;

public class ShareService {
    public static final String BACKUP_UNAVAILABLE = "This backup is missing or damaged. Choose another version.";
    private static final DateTimeFormatter TIMESTAMP_FORMAT;
    private final SupabaseStorageService supabaseStorageService;
    private final GuardedTransport guardedTransport;
    private final SupabaseAuthService authService;
    private final UserService userService;
    private final ActivityService activityService;
    private final NotificationService notificationService;
    private String lastFailureReason;

    public String getLastFailureReason() {
        return this.lastFailureReason;
    }

    public ShareService() {
        this(new SupabaseStorageService(), new GuardedTransport(), new SupabaseAuthService());
    }

    public ShareService(final SupabaseStorageService supabaseStorageService) {
        this(supabaseStorageService, new GuardedTransport(), new SupabaseAuthService());
    }

    public ShareService(final SupabaseStorageService supabaseStorageService, final GuardedTransport guardedTransport) {
        this(supabaseStorageService, guardedTransport, new SupabaseAuthService());
    }

    public ShareService(final SupabaseStorageService supabaseStorageService, final GuardedTransport guardedTransport,
            final SupabaseAuthService authService) {
        this.userService = new UserService();
        this.activityService = new ActivityService();
        this.notificationService = new NotificationService();
        this.supabaseStorageService = ((supabaseStorageService != null) ? supabaseStorageService
                : new SupabaseStorageService());
        this.guardedTransport = ((guardedTransport != null) ? guardedTransport : new GuardedTransport());
        this.authService = ((authService != null) ? authService : new SupabaseAuthService());
    }

    public RecipientIdentity findRecipientIdentity(final String searchTerm, final String accessToken) {
        if (searchTerm == null || searchTerm.trim().isEmpty() || accessToken == null || accessToken.trim().isEmpty()) {
            return null;
        }
        if (!this.supabaseStorageService.isConfigured()) {
            return null;
        }
        try {
            final String url = this.supabaseStorageService.getSupabaseUrl() + "/rest/v1/rpc/find_recipient_identity";
            final String jsonPayload = "{\"lookup_term\":"
                    + this.escapeJson(searchTerm.trim()) + "}";
            final HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15L))
                    .header("apikey", this.supabaseStorageService.getSupabaseKey())
                    .header("Authorization", "Bearer " + accessToken.trim()).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload)).build();
            HttpResponse<String> res = this.guardedTransport.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 401 && this.authService != null && this.authService.refreshActiveSession()) {
                final String refreshed = SessionManager.getAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(15L))
                            .header("apikey", this.supabaseStorageService.getSupabaseKey())
                            .header("Authorization", "Bearer " + refreshed.trim())
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload)).build();
                    res = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
                }
            }
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                final String body = res.body();
                final String recipId = SupabaseAuthService.extractJsonString(body, "recipient_id");
                final String recipUsername = SupabaseAuthService.extractJsonString(body, "recipient_username");
                if (recipId != null && !recipId.isBlank()) {
                    return new RecipientIdentity(recipId, (recipUsername != null) ? recipUsername : searchTerm.trim());
                }
            }
        } catch (final Exception e) {
            FailureLog.exception("Sharing Failed to find recipient identity", e);
        }
        return null;
    }

    public RecipientLookupResult lookupShareRecipient(final String searchTerm) {
        Integer currentId = SessionManager.getCurrentUserId();
        return lookupShareRecipient(searchTerm, currentId != null ? currentId : -1);
    }

    public RecipientLookupResult lookupShareRecipient(final String searchTerm, final int callerUserId) {
        if (searchTerm == null || searchTerm.isBlank()) {
            return RecipientLookupResult.empty();
        }
        final String term = searchTerm.trim();
        try {
            Integer currentUserId = (callerUserId > 0) ? Integer.valueOf(callerUserId)
                    : SessionManager.getCurrentUserId();
            String currentSupabaseId = SessionManager.getSupabaseUserId();
            if ((currentSupabaseId == null || currentSupabaseId.isBlank()) && currentUserId != null
                    && currentUserId > 0) {
                try {
                    User currentUser = this.userService.findById(currentUserId);
                    if (currentUser != null) {
                        currentSupabaseId = currentUser.getSupabaseUserId();
                    }
                } catch (Exception ignored) {
                }
            }

            User local = this.userService.findByUsername(term);
            if (local == null) {
                local = this.userService.findByEmail(term);
            }

            if (isSelfUser(local, currentUserId, currentSupabaseId)) {
                return RecipientLookupResult.notFound();
            }

            if (this.supabaseStorageService != null && this.supabaseStorageService.isConfigured()) {
                final String accessToken = (this.authService != null) ? this.authService.getOrRefreshAccessToken()
                        : SessionManager.getAccessToken();
                if (accessToken != null && !accessToken.isBlank()) {
                    try {
                        final String url = this.supabaseStorageService.getSupabaseUrl()
                                + "/rest/v1/rpc/find_recipient_identity";
                        final String jsonPayload = "{\"lookup_term\":" + this.escapeJson(term) + "}";
                        final HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                                .timeout(Duration.ofSeconds(15L))
                                .header("apikey", this.supabaseStorageService.getSupabaseKey())
                                .header("Authorization", "Bearer " + accessToken.trim())
                                .header("Content-Type", "application/json")
                                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                                .build();
                        HttpResponse<String> res = this.guardedTransport.send(req,
                                HttpResponse.BodyHandlers.ofString());
                        if (res.statusCode() == 401 && this.authService != null
                                && this.authService.refreshActiveSession()) {
                            final String refreshed = SessionManager.getAccessToken();
                            if (refreshed != null && !refreshed.isBlank()) {
                                final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(url))
                                        .timeout(Duration.ofSeconds(15L))
                                        .header("apikey", this.supabaseStorageService.getSupabaseKey())
                                        .header("Authorization", "Bearer " + refreshed.trim())
                                        .header("Content-Type", "application/json")
                                        .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                                        .build();
                                res = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
                            }
                        }
                        if (res.statusCode() >= 200 && res.statusCode() < 300) {
                            final String body = res.body();
                            final String recipId = SupabaseAuthService.extractJsonString(body, "recipient_id");
                            final String recipUsername = SupabaseAuthService.extractJsonString(body,
                                    "recipient_username");
                            if (recipId != null && !recipId.isBlank()) {
                                if (currentSupabaseId != null && currentSupabaseId.equalsIgnoreCase(recipId)) {
                                    return RecipientLookupResult.notFound();
                                }
                                return RecipientLookupResult.found(
                                        (recipUsername != null && !recipUsername.isBlank()) ? recipUsername : term);
                            }
                            if (local != null && !isSelfUser(local, currentUserId, currentSupabaseId)) {
                                if (local.getSupabaseUserId() != null && !local.getSupabaseUserId().isBlank()) {
                                    return RecipientLookupResult.found(local.getUsername());
                                }
                            }
                            return RecipientLookupResult.notFound();
                        } else if (res.statusCode() == 401 || res.statusCode() == 403) {
                            return RecipientLookupResult.error("Session authentication required");
                        } else {
                            return RecipientLookupResult.error("Cloud server error (HTTP " + res.statusCode() + ")");
                        }
                    } catch (final IOException | InterruptedException e) {
                        return RecipientLookupResult.error("Network error during verification: " + e.getMessage());
                    } catch (final Exception e) {
                        return RecipientLookupResult.error("Verification error: " + e.getMessage());
                    }
                }
            }
            if (local != null && !isSelfUser(local, currentUserId, currentSupabaseId)) {
                return RecipientLookupResult.found(local.getUsername());
            }
            return RecipientLookupResult.notFound();
        } catch (final Exception e2) {
            FailureLog.exception("Sharing Recipient lookup failed", e2);
            return RecipientLookupResult.error("Verification failed: " + e2.getMessage());
        }
    }

    private boolean isSelfUser(final User candidate, final Integer currentUserId, final String currentSupabaseId) {
        if (candidate == null)
            return false;
        if (currentUserId != null && currentUserId.equals(candidate.getId()))
            return true;
        if (currentSupabaseId != null && !currentSupabaseId.isBlank()
                && candidate.getSupabaseUserId() != null
                && currentSupabaseId.equalsIgnoreCase(candidate.getSupabaseUserId())) {
            return true;
        }
        return false;
    }

    public boolean registerBackupOwnership(final String remotePath, final String accessToken) {
        if (remotePath == null || remotePath.trim().isEmpty() || accessToken == null || accessToken.trim().isEmpty()) {
            return false;
        }
        if (!this.supabaseStorageService.isConfigured()) {
            return false;
        }
        try {
            final String url = this.supabaseStorageService.getSupabaseUrl() + "/rest/v1/rpc/register_backup_object";
            final String jsonPayload = "{\"p_remote_path\":" + this.escapeJson(remotePath.trim()) + "}";
            final HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15L))
                    .header("apikey", this.supabaseStorageService.getSupabaseKey())
                    .header("Authorization", "Bearer " + accessToken.trim()).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload)).build();
            HttpResponse<String> res = this.guardedTransport.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 401 && this.authService != null && this.authService.refreshActiveSession()) {
                final String refreshed = SessionManager.getAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(15L))
                            .header("apikey", this.supabaseStorageService.getSupabaseKey())
                            .header("Authorization", "Bearer " + refreshed.trim())
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload)).build();
                    res = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
                }
            }
            return res.statusCode() >= 200 && res.statusCode() < 300;
        } catch (final Exception e) {
            FailureLog.exception("Sharing Failed to register backup ownership", e);
            return false;
        }
    }

    public Share createShare(final int ownerId, final int backupId, final String visibility,
            final String recipientUsername) {
        try {
            Backup backup = this.getBackupById(backupId);
            if (backup == null) {
                throw new IllegalArgumentException("Backup not found (ID: " + backupId);
            }
            if (backup.getUserId() != ownerId) {
                throw new SecurityException("Not authorized to share this backup");
            }
            if ("DELETED".equals(backup.getEventType())) {
                throw new IllegalStateException("Cannot share a deleted file version.");
            }
            final User owner = this.userService.findById(ownerId);
            final String ownerSupabaseId = (owner != null) ? owner.getSupabaseUserId() : null;
            final boolean isOwnerCloudLinked = ownerSupabaseId != null && !ownerSupabaseId.isBlank();
            if (!this.isShareable(backup) && this.resolveLocalBackupFile(backup) == null) {
                throw new IllegalStateException(BACKUP_UNAVAILABLE);
            }
            if (!isOwnerCloudLinked && "PUBLIC".equals(visibility) && !this.isShareable(backup)
                    && this.supabaseStorageService.isConfigured()) {
                throw new IllegalStateException("Sign in to share this backup.");
            }
            Integer recipientId = null;
            String recipientSupabaseId = null;
            String resolvedRecipientUsername = recipientUsername;
            Integer cloudShareId = null;
            String shareType = "LOCAL";
            final String token = UUID.randomUUID().toString();
            if ("PRIVATE".equals(visibility)) {
                if (recipientUsername == null || recipientUsername.isBlank()) {
                    throw new IllegalArgumentException("Recipient username is required");
                }
                final String cleanRecipient = recipientUsername.trim();
                User localRecipient = this.userService.findByUsername(cleanRecipient);
                if (localRecipient == null) {
                    localRecipient = this.userService.findByEmail(cleanRecipient);
                }
                if (isOwnerCloudLinked) {
                    final String accessToken = (this.authService != null) ? this.authService.getOrRefreshAccessToken()
                            : SessionManager.getAccessToken();
                    if (accessToken == null || accessToken.isBlank()) {
                        throw new IllegalStateException(
                                "Sign in to share this backup.");
                    }
                    RecipientIdentity cloudRecipient = this.findRecipientIdentity(cleanRecipient, accessToken);
                    if (cloudRecipient == null && localRecipient != null
                            && localRecipient.getSupabaseUserId() != null) {
                        cloudRecipient = this.findRecipientIdentity(localRecipient.getEmail(), accessToken);
                        if (cloudRecipient == null) {
                            cloudRecipient = new RecipientIdentity(localRecipient.getSupabaseUserId(),
                                    localRecipient.getUsername());
                        }
                    }
                    if (cloudRecipient == null) {
                        if (localRecipient == null) {
                            throw new IllegalArgumentException("User does not exist");
                        }
                        throw new IllegalArgumentException(
                                "Recipient '" + cleanRecipient + "' is not linked to a Supabase Cloud account.");
                    } else {
                        if (cloudRecipient.getRecipientId().equalsIgnoreCase(ownerSupabaseId)) {
                            throw new IllegalArgumentException("Cannot share with yourself");
                        }
                        if (localRecipient != null && localRecipient.getId() == ownerId) {
                            throw new IllegalArgumentException("Cannot share with yourself");
                        }
                        if (localRecipient != null) {
                            recipientId = localRecipient.getId();
                            if (this.hasActivePrivateShare(ownerId, recipientId, backupId)) {
                                throw new IllegalArgumentException("File already shared with this user");
                            }
                        }
                        recipientSupabaseId = cloudRecipient.getRecipientId();
                        resolvedRecipientUsername = cloudRecipient.getRecipientUsername();
                        shareType = "CROSS_DEVICE";
                        backup = this.prepareCloudShareBackup(backup, ownerSupabaseId, accessToken);
                        final boolean registered = this.registerBackupOwnership(backup.getRemotePath(), accessToken);
                        if (!registered) {
                            throw new IllegalStateException("Failed to register backup ownership in cloud storage.");
                        }
                        cloudShareId = this.publishCloudShareRecord(ownerSupabaseId, recipientSupabaseId, backup,
                                "PRIVATE", null, accessToken);
                    }
                } else {
                    if (localRecipient == null) {
                        throw new IllegalArgumentException("User does not exist");
                    }
                    if (localRecipient.getId() == ownerId) {
                        throw new IllegalArgumentException("Cannot share with yourself");
                    }
                    recipientId = localRecipient.getId();
                    resolvedRecipientUsername = localRecipient.getUsername();
                    if (this.hasActivePrivateShare(ownerId, recipientId, backupId)) {
                        throw new IllegalArgumentException("File already shared with this user");
                    }
                    shareType = "LOCAL";
                    cloudShareId = null;
                }
            } else if ("PUBLIC".equals(visibility)) {
                if (isOwnerCloudLinked && this.supabaseStorageService != null
                        && this.supabaseStorageService.isConfigured()) {
                    final String accessToken = (this.authService != null) ? this.authService.getOrRefreshAccessToken()
                            : SessionManager.getAccessToken();
                    if (accessToken == null || accessToken.isBlank()) {
                        throw new IllegalStateException(
                                "Sign in to share this backup.");
                    }
                    backup = this.prepareCloudShareBackup(backup, ownerSupabaseId, accessToken);
                    final boolean registered = this.registerBackupOwnership(backup.getRemotePath(), accessToken);
                    if (!registered) {
                        throw new IllegalStateException("Failed to register backup ownership in cloud storage.");
                    }
                    cloudShareId = this.publishCloudShareRecord(ownerSupabaseId, null, backup, "PUBLIC", token,
                            accessToken);
                    shareType = "CROSS_DEVICE";
                }
            }
            final String createdAt = LocalDateTime.now().format(ShareService.TIMESTAMP_FORMAT);
            final String sql = "\n\n\nINSERT INTO shares (user_id, backup_id, visibility, recipient_id, permissions, share_token, created_at, status,\n\n\n\n                    cloud_share_id, owner_supabase_id, recipient_supabase_id, backup_remote_path, share_type,\n\n\n\n                    file_name, version, owner_username, recipient_username)\n\n\n\nVALUES (?, ?, ?, ?, 'READ,DOWNLOAD', ?, ?, 'ACTIVE',\n\n\n\n        ?, ?, ?, ?, ?,\n\n\n\n        ?, ?, ?, ?)\n\n\n\n";
            final Connection conn = DatabaseManager.getConnection();
            try {
                final PreparedStatement pstmt = conn.prepareStatement(sql, 1);
                try {
                    pstmt.setInt(1, ownerId);
                    pstmt.setInt(2, backupId);
                    pstmt.setString(3, visibility);
                    if (recipientId != null) {
                        pstmt.setInt(4, recipientId);
                    } else {
                        pstmt.setNull(4, 4);
                    }
                    pstmt.setString(5, token);
                    pstmt.setString(6, createdAt);
                    if (cloudShareId != null) {
                        pstmt.setInt(7, cloudShareId);
                    } else {
                        pstmt.setNull(7, 4);
                    }
                    pstmt.setString(8, ownerSupabaseId);
                    pstmt.setString(9, recipientSupabaseId);
                    pstmt.setString(10, backup.getRemotePath());
                    pstmt.setString(11, shareType);
                    pstmt.setString(12, backup.getFileName());
                    pstmt.setInt(13, backup.getVersion());
                    pstmt.setString(14, (owner != null) ? owner.getUsername() : "Owner");
                    pstmt.setString(15, resolvedRecipientUsername);
                    if (pstmt.executeUpdate() > 0) {
                        final ResultSet keys = pstmt.getGeneratedKeys();
                        try {
                            if (keys.next()) {
                                final int id = keys.getInt(1);
                                final Share share = new Share(id, ownerId, backupId, visibility, recipientId,
                                        "READ,DOWNLOAD", token, createdAt, "ACTIVE");
                                share.setFileName(backup.getFileName());
                                share.setVersion(backup.getVersion());
                                share.setCloudShareId(cloudShareId);
                                share.setOwnerSupabaseId(ownerSupabaseId);
                                share.setRecipientSupabaseId(recipientSupabaseId);
                                share.setBackupRemotePath(backup.getRemotePath());
                                share.setShareType(shareType);
                                share.setOwnerUsername((owner != null) ? owner.getUsername() : "Owner");
                                share.setRecipientUsername(resolvedRecipientUsername);
                                if ("PUBLIC".equals(visibility)) {
                                    this.activityService.recordActivity(ownerId, "PUBLIC_SHARE_CREATED",
                                            "Public share created",
                                            backup.getFileName() + " · v" + backup.getVersion());
                                } else {
                                    this.activityService.recordActivity(ownerId, "PRIVATE_SHARE_CREATED",
                                            "Private share created", backup.getFileName() + " · v" + backup.getVersion()
                                                    + " · to " + resolvedRecipientUsername);
                                    if (recipientId != null) {
                                        final String ownerName = (owner != null) ? owner.getUsername() : "Someone";
                                        this.notificationService.createNotification((int) recipientId,
                                                "New Shared File",
                                                ownerName + " shared " + backup.getFileName() + " · v"
                                                        + backup.getVersion() + " with you.",
                                                "SHARE", Integer.valueOf(id));
                                    }
                                }
                                final Share share2 = share;
                                if (keys != null) {
                                    keys.close();
                                }
                                if (pstmt != null) {
                                    pstmt.close();
                                }
                                if (conn != null) {
                                    conn.close();
                                }
                                return share2;
                            }
                            if (keys != null) {
                                keys.close();
                            }
                        } catch (final Throwable t) {
                            if (keys != null) {
                                try {
                                    keys.close();
                                } catch (final Throwable exception) {
                                    t.addSuppressed(exception);
                                }
                            }
                            throw t;
                        }
                    }
                    if (pstmt != null) {
                        pstmt.close();
                    }
                } catch (final Throwable t2) {
                    if (pstmt != null) {
                        try {
                            pstmt.close();
                        } catch (final Throwable exception2) {
                            t2.addSuppressed(exception2);
                        }
                    }
                    throw t2;
                }
                if (conn != null) {
                    conn.close();
                }
            } catch (final Throwable t3) {
                if (conn != null) {
                    try {
                        conn.close();
                    } catch (final Throwable exception3) {
                        t3.addSuppressed(exception3);
                    }
                }
                throw t3;
            }
            throw new IllegalStateException("Failed to insert share record into local database.");
        } catch (final IllegalArgumentException | IllegalStateException | SecurityException e2) {
            throw e2;
        } catch (final SQLException e3) {
            FailureLog.exception("Sharing operation", e3);
            throw new IllegalStateException("Database error while creating share: " + e3.getMessage(), (Throwable) e3);
        }
    }

    public boolean removeShare(final int userId, final int shareId) {
        try {
            this.revokeShare(userId, shareId);
        } catch (final Exception ex) {
        }
        final String sql = "DELETE FROM shares WHERE id = ? AND user_id = ?";
        try (final Connection conn = DatabaseManager.getConnection();
                final PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, shareId);
            pstmt.setInt(2, userId);
            return pstmt.executeUpdate() > 0;
        } catch (final Exception e) {
            FailureLog.exception("Sharing operation", e);
            return false;
        }
    }

    public boolean revokeShare(final int ownerId, final int shareId) {
        final Share share = this.getShareById(shareId);
        if (share == null) {
            this.lastFailureReason = "Share record not found.";
            return false;
        }
        boolean isOwner = share.getOwnerId() == ownerId;
        if (!isOwner && ownerId > 0 && share.getOwnerSupabaseId() != null) {
            User caller = null;
            try {
                caller = this.userService.findById(ownerId);
            } catch (final Exception ex) {
            }
            if (caller != null && caller.getSupabaseUserId() != null && !caller.getSupabaseUserId().isBlank()
                    && caller.getSupabaseUserId().equals(share.getOwnerSupabaseId())) {
                isOwner = true;
            }
        }
        if (!isOwner) {
            this.lastFailureReason = "Unauthorized: You do not have permission to remove or revoke another user's share.";
            return false;
        }
        final String accessToken = (this.authService != null) ? this.authService.getOrRefreshAccessToken()
                : SessionManager.getAccessToken();
        if (share.getCloudShareId() != null && accessToken != null && !accessToken.isBlank()) {
            try {
                final String patchUrl = this.supabaseStorageService.getSupabaseUrl() + "/rest/v1/shares?id=eq."
                        + share.getCloudShareId();
                final HttpRequest patchReq = HttpRequest.newBuilder(URI.create(patchUrl))
                        .timeout(Duration.ofSeconds(15L)).header("apikey", this.supabaseStorageService.getSupabaseKey())
                        .header("Authorization", "Bearer " + accessToken.trim())
                        .header("Content-Type", "application/json")
                        .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"status\":\"REVOKED\"}")).build();
                HttpResponse<String> patchRes = this.guardedTransport.send(patchReq,
                        HttpResponse.BodyHandlers.ofString());
                if (patchRes.statusCode() == 401 && this.authService != null
                        && this.authService.refreshActiveSession()) {
                    final String refreshed = SessionManager.getAccessToken();
                    if (refreshed != null && !refreshed.isBlank()) {
                        final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(patchUrl))
                                .timeout(Duration.ofSeconds(15L))
                                .header("apikey", this.supabaseStorageService.getSupabaseKey())
                                .header("Authorization", "Bearer " + refreshed.trim())
                                .header("Content-Type", "application/json")
                                .method("PATCH", HttpRequest.BodyPublishers.ofString("{\"status\":\"REVOKED\"}"))
                                .build();
                        patchRes = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
                    }
                }
                if (patchRes.statusCode() < 200 || patchRes.statusCode() >= 300) {
                    FailureLog.record("Cloud share revocation failed (HTTP " + patchRes.statusCode() + ")");
                }
            } catch (final Exception e) {
                FailureLog.exception("Sharing Warning: Cloud share revocation error", e);
            }
        }
        final String sql = "UPDATE shares SET status = 'REVOKED' WHERE id = ? AND (user_id = ? OR (user_id <= 0 AND owner_supabase_id IS NOT NULL)) AND status = 'ACTIVE'";
        try {
            final Connection conn = DatabaseManager.getConnection();
            try {
                final PreparedStatement pstmt = conn.prepareStatement(sql);
                try {
                    pstmt.setInt(1, shareId);
                    pstmt.setInt(2, ownerId);
                    if (pstmt.executeUpdate() > 0) {
                        this.activityService.recordActivity(ownerId, "SHARE_REVOKED", "Share revoked",
                                "Share #" + shareId);
                        final boolean b = true;
                        if (pstmt != null) {
                            pstmt.close();
                        }
                        if (conn != null) {
                            conn.close();
                        }
                        return b;
                    }
                    if (pstmt != null) {
                        pstmt.close();
                    }
                } catch (final Throwable t) {
                    if (pstmt != null) {
                        try {
                            pstmt.close();
                        } catch (final Throwable exception) {
                            t.addSuppressed(exception);
                        }
                    }
                    throw t;
                }
                if (conn != null) {
                    conn.close();
                }
            } catch (final Throwable t2) {
                if (conn != null) {
                    try {
                        conn.close();
                    } catch (final Throwable exception2) {
                        t2.addSuppressed(exception2);
                    }
                }
                throw t2;
            }
        } catch (final SQLException e2) {
            FailureLog.exception("Sharing operation", e2);
        }
        return false;
    }

    public void syncIncomingCloudShares(final int currentUserId) {
        if (!this.supabaseStorageService.isConfigured()) {
            return;
        }
        final String accessToken = (this.authService != null) ? this.authService.getOrRefreshAccessToken()
                : SessionManager.getAccessToken();
        if (accessToken == null || accessToken.isBlank()) {
            return;
        }
        try {
            final User currentUser = this.userService.findById(currentUserId);
            if (currentUser == null || currentUser.getSupabaseUserId() == null
                    || currentUser.getSupabaseUserId().isBlank()) {
                return;
            }
            final String myUid = currentUser.getSupabaseUserId();
            final String url = this.supabaseStorageService.getSupabaseUrl()
                    + "/rest/v1/shares?recipient_supabase_id=eq." + myUid + "&status=eq.ACTIVE&visibility=eq.PRIVATE";
            final HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15L))
                    .header("apikey", this.supabaseStorageService.getSupabaseKey())
                    .header("Authorization", "Bearer " + accessToken.trim()).GET().build();
            HttpResponse<String> res = this.guardedTransport.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 401 && this.authService != null && this.authService.refreshActiveSession()) {
                final String refreshed = SessionManager.getAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15L))
                            .header("apikey", this.supabaseStorageService.getSupabaseKey())
                            .header("Authorization", "Bearer " + refreshed.trim()).GET().build();
                    res = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
                }
            }
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                final List<ShareRecord> records = this.parseShareRecords(res.body());
                for (final ShareRecord rec : records) {
                    this.upsertIncomingCloudShare(currentUserId, currentUser.getUsername(), rec, accessToken);
                }
            }
        } catch (final Exception e) {
            FailureLog.exception("Sharing Warning: Could not sync incoming cloud shares", e);
        }
    }

    private void upsertIncomingCloudShare(final int localRecipientId, final String localRecipientUsername,
            final ShareRecord rec, final String accessToken) {
        final String checkSql = "SELECT id, status FROM shares WHERE cloud_share_id = ?";
        try {
            final Connection conn = DatabaseManager.getConnection();
            try {
                final PreparedStatement checkStmt = conn.prepareStatement(checkSql);
                try {
                    checkStmt.setInt(1, rec.id);
                    try (final ResultSet rs = checkStmt.executeQuery()) {
                        if (rs.next()) {
                            final String existingStatus = rs.getString("status");
                            if (rec.status != null && !rec.status.equalsIgnoreCase(existingStatus)) {
                                final String updateSql = "UPDATE shares SET status = ? WHERE cloud_share_id = ?";
                                try (final PreparedStatement upd = conn.prepareStatement(updateSql)) {
                                    upd.setString(1, rec.status);
                                    upd.setInt(2, rec.id);
                                    upd.executeUpdate();
                                }
                            }
                            if (rs != null) {
                                rs.close();
                            }
                            if (checkStmt != null) {
                                checkStmt.close();
                            }
                            if (conn != null) {
                                conn.close();
                            }
                            return;
                        }
                    }
                    String ownerUsername = this.fetchProfileUsername(rec.ownerSupabaseId, accessToken);
                    if (ownerUsername == null || ownerUsername.isBlank()) {
                        ownerUsername = "Cloud User";
                    }
                    if ("FOLDER".equalsIgnoreCase(rec.targetType)) {
                        final List<FolderShareItem> folderItems = this.fetchIncomingFolderItems(rec.id, accessToken);
                        final String folderManifestJson = this.serializeFolderManifest(folderItems);
                        final String folderInsertSql = "\n\n\nINSERT INTO shares (\n\n\n\n    user_id, backup_id, visibility, recipient_id, permissions,\n\n\n\n    share_token, created_at, expires_at, status, cloud_share_id,\n\n\n\n    owner_supabase_id, recipient_supabase_id, backup_remote_path, share_type,\n\n\n\n    file_name, version, owner_username, recipient_username,\n\n\n\n    target_type, folder_id, shared_folder_path, folder_manifest_json\n\n\n\n) VALUES (\n\n\n\n    -1, 0, ?, ?, 'READ,DOWNLOAD',\n\n\n\n    ?, ?, ?, ?, ?,\n\n\n\n    ?, ?, ?, 'CROSS_DEVICE',\n\n\n\n    ?, ?, ?, ?,\n\n\n\n    'FOLDER', 0, ?, ?\n\n\n\n)\n\n\n\n";
                        final PreparedStatement insertStmt = conn.prepareStatement(folderInsertSql, 1);
                        try {
                            final String incomingToken = (rec.shareToken != null) ? rec.shareToken
                                    : UUID.randomUUID().toString();
                            final String resolvedFolder = (rec.fileName != null) ? rec.fileName : "shared_folder";
                            insertStmt.setString(1, (rec.visibility != null) ? rec.visibility : "PRIVATE");
                            insertStmt.setInt(2, localRecipientId);
                            insertStmt.setString(3, incomingToken);
                            insertStmt.setString(4, (rec.createdAt != null) ? rec.createdAt
                                    : LocalDateTime.now().format(ShareService.TIMESTAMP_FORMAT));
                            insertStmt.setString(5, rec.expiresAt);
                            insertStmt.setString(6, (rec.status != null) ? rec.status : "ACTIVE");
                            insertStmt.setInt(7, rec.id);
                            insertStmt.setString(8, rec.ownerSupabaseId);
                            insertStmt.setString(9, rec.recipientSupabaseId);
                            insertStmt.setString(10, (rec.backupRemotePath != null) ? rec.backupRemotePath
                                    : ("folder://" + rec.ownerSupabaseId));
                            insertStmt.setString(11, resolvedFolder);
                            insertStmt.setInt(12, folderItems.size());
                            insertStmt.setString(13, ownerUsername);
                            insertStmt.setString(14, localRecipientUsername);
                            insertStmt.setString(15,
                                    (rec.sharedFolderPath != null) ? rec.sharedFolderPath : resolvedFolder);
                            insertStmt.setString(16, folderManifestJson);
                            if (insertStmt.executeUpdate() > 0) {
                                Integer localShareId = null;
                                try (final ResultSet keys = insertStmt.getGeneratedKeys()) {
                                    if (keys.next()) {
                                        localShareId = keys.getInt(1);
                                    }
                                }
                                this.notificationService.createNotification(localRecipientId, "New Shared Folder",
                                        ownerUsername + " shared folder " + resolvedFolder + " (" + folderItems.size()
                                                + ((folderItems.size() == 1) ? " file)" : " files)") + " with you.",
                                        "SHARE", localShareId);
                            }
                            if (insertStmt != null) {
                                insertStmt.close();
                            }
                        } catch (final Throwable t4) {
                            if (insertStmt != null) {
                                try {
                                    insertStmt.close();
                                } catch (final Throwable exception4) {
                                    t4.addSuppressed(exception4);
                                }
                            }
                            throw t4;
                        }
                        if (checkStmt != null) {
                            checkStmt.close();
                        }
                        if (conn != null) {
                            conn.close();
                        }
                        return;
                    }
                    final String insertSql = "\n\n\nINSERT INTO shares (\n\n\n\n    user_id, backup_id, visibility, recipient_id, permissions,\n\n\n\n    share_token, created_at, expires_at, status, cloud_share_id,\n\n\n\n    owner_supabase_id, recipient_supabase_id, backup_remote_path, share_type,\n\n\n\n    file_name, version, owner_username, recipient_username\n\n\n\n) VALUES (\n\n\n\n    -1, 0, 'PRIVATE', ?, 'READ,DOWNLOAD',\n\n\n\n    ?, ?, ?, ?, ?,\n\n\n\n    ?, ?, ?, 'CROSS_DEVICE',\n\n\n\n    ?, ?, ?, ?\n\n\n\n)\n\n\n\n";
                    final PreparedStatement insertStmt2 = conn.prepareStatement(insertSql, 1);
                    try {
                        final String incomingToken2 = UUID.randomUUID().toString();
                        final String resolvedFile = (rec.fileName != null) ? rec.fileName : "backup_file";
                        insertStmt2.setInt(1, localRecipientId);
                        insertStmt2.setString(2, incomingToken2);
                        insertStmt2.setString(3, (rec.createdAt != null) ? rec.createdAt
                                : LocalDateTime.now().format(ShareService.TIMESTAMP_FORMAT));
                        insertStmt2.setString(4, rec.expiresAt);
                        insertStmt2.setString(5, (rec.status != null) ? rec.status : "ACTIVE");
                        insertStmt2.setInt(6, rec.id);
                        insertStmt2.setString(7, rec.ownerSupabaseId);
                        insertStmt2.setString(8, rec.recipientSupabaseId);
                        insertStmt2.setString(9, rec.backupRemotePath);
                        insertStmt2.setString(10, resolvedFile);
                        insertStmt2.setInt(11, rec.version);
                        insertStmt2.setString(12, ownerUsername);
                        insertStmt2.setString(13, localRecipientUsername);
                        if (insertStmt2.executeUpdate() > 0) {
                            Integer localShareId2 = null;
                            try (final ResultSet keys2 = insertStmt2.getGeneratedKeys()) {
                                if (keys2.next()) {
                                    localShareId2 = keys2.getInt(1);
                                }
                            }
                            this.notificationService.createNotification(localRecipientId, "New Shared File",
                                    ownerUsername + " shared " + resolvedFile + " · v" + rec.version + " with you.",
                                    "SHARE", localShareId2);
                        }
                        if (insertStmt2 != null) {
                            insertStmt2.close();
                        }
                    } catch (final Throwable t6) {
                        if (insertStmt2 != null) {
                            try {
                                insertStmt2.close();
                            } catch (final Throwable exception6) {
                                t6.addSuppressed(exception6);
                            }
                        }
                        throw t6;
                    }
                    if (checkStmt != null) {
                        checkStmt.close();
                    }
                } catch (final Throwable t7) {
                    if (checkStmt != null) {
                        try {
                            checkStmt.close();
                        } catch (final Throwable exception7) {
                            t7.addSuppressed(exception7);
                        }
                    }
                    throw t7;
                }
                if (conn != null) {
                    conn.close();
                }
            } catch (final Throwable t8) {
                if (conn != null) {
                    try {
                        conn.close();
                    } catch (final Throwable exception8) {
                        t8.addSuppressed(exception8);
                    }
                }
                throw t8;
            }
        } catch (final SQLException e) {
            System.err.println(
                    "[SHARE] Warning: Failed to upsert incoming cloud share #" + rec.id + ": " + e.getMessage());
        }
    }

    public List<FolderShareItem> fetchIncomingFolderItems(final int cloudShareId, final String accessToken) {
        final List<FolderShareItem> items = new ArrayList<FolderShareItem>();
        if (!this.supabaseStorageService.isConfigured() || cloudShareId <= 0 || accessToken == null
                || accessToken.isBlank()) {
            return items;
        }
        try {
            final String url = this.supabaseStorageService.getSupabaseUrl() + "/rest/v1/share_folder_items?share_id=eq."
                    + cloudShareId + "&order=relative_path.asc";
            final HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15L))
                    .header("apikey", this.supabaseStorageService.getSupabaseKey())
                    .header("Authorization", "Bearer " + accessToken.trim()).GET().build();
            HttpResponse<String> res = this.guardedTransport.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 401 && this.authService != null && this.authService.refreshActiveSession()) {
                final String refreshed = SessionManager.getAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15L))
                            .header("apikey", this.supabaseStorageService.getSupabaseKey())
                            .header("Authorization", "Bearer " + refreshed.trim()).GET().build();
                    res = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
                }
            }
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                final String json = res.body();
                if (json != null && json.trim().startsWith("[")) {
                    final String content = json.trim();
                    int end;
                    for (int idx = 0; (idx = content.indexOf(123, idx)) != -1; idx = end + 1) {
                        end = content.indexOf(125, idx);
                        if (end == -1) {
                            break;
                        }
                        final String obj = content.substring(idx, end + 1);
                        final String relPath = SupabaseAuthService.extractJsonString(obj, "relative_path");
                        final String fileName = SupabaseAuthService.extractJsonString(obj, "file_name");
                        final int version = SupabaseAuthService.extractJsonInt(obj, "version", 1);
                        final String remotePath = SupabaseAuthService.extractJsonString(obj, "backup_remote_path");
                        final String createdAt = SupabaseAuthService.extractJsonString(obj, "created_at");
                        if (relPath != null && !relPath.isBlank()) {
                            final String trimmedRel = relPath.trim();
                            final int lastSlash = trimmedRel.lastIndexOf(47);
                            final String relParent = (lastSlash > 0) ? trimmedRel.substring(0, lastSlash) : "";
                            items.add(new FolderShareItem(0, (fileName != null) ? fileName : trimmedRel, trimmedRel,
                                    relParent, version, (createdAt != null) ? createdAt : "",
                                    (remotePath != null) ? remotePath : "", trimmedRel));
                        }
                    }
                }
            }
        } catch (final Exception e) {
            System.err.println("[SHARE] Warning: Could not fetch child folder items for cloud share #" + cloudShareId
                    + ": " + e.getMessage());
        }
        return items;
    }

    public int callCreateFolderShareRpc(final String folderName, final String sharedFolderPath, final String visibility,
            final String recipientSupabaseId, final String shareToken, final String expiresAt,
            final List<FolderShareItem> items, final String accessToken) {
        if (this.supabaseStorageService == null || !this.supabaseStorageService.isConfigured()) {
            return -1;
        }
        final StringBuilder itemsJson = new StringBuilder("[");
        for (int i = 0; i < items.size(); ++i) {
            final FolderShareItem it = items.get(i);
            if (i > 0) {
                itemsJson.append(",");
            }
            itemsJson.append("{").append("\"relative_path\":").append(this.escapeJson(it.getRelativePath())).append(",")
                    .append("\"file_name\":").append(this.escapeJson(it.getFileName())).append(",")
                    .append("\"version\":").append(it.getVersion()).append(",").append("\"backup_remote_path\":")
                    .append(this.escapeJson(it.getRemotePath())).append("}");
        }
        itemsJson.append("]");
        final StringBuilder rpcPayload = new StringBuilder("{");
        rpcPayload.append("\"p_folder_name\":").append(this.escapeJson(folderName)).append(",");
        rpcPayload.append("\"p_shared_folder_path\":").append(this.escapeJson(sharedFolderPath)).append(",");
        rpcPayload.append("\"p_visibility\":").append(this.escapeJson(visibility)).append(",");
        if (recipientSupabaseId != null && !recipientSupabaseId.isBlank()) {
            rpcPayload.append("\"p_recipient_supabase_id\":").append(this.escapeJson(recipientSupabaseId)).append(",");
        } else {
            rpcPayload.append("\"p_recipient_supabase_id\":null,");
        }
        if (shareToken != null && !shareToken.isBlank()) {
            rpcPayload.append("\"p_share_token\":").append(this.escapeJson(shareToken)).append(",");
        } else {
            rpcPayload.append("\"p_share_token\":null,");
        }
        if (expiresAt != null && !expiresAt.isBlank()) {
            rpcPayload.append("\"p_expires_at\":").append(this.escapeJson(expiresAt)).append(",");
        } else {
            rpcPayload.append("\"p_expires_at\":null,");
        }
        rpcPayload.append("\"p_items\":").append(itemsJson.toString());
        rpcPayload.append("}");
        final String url = this.supabaseStorageService.getSupabaseUrl() + "/rest/v1/rpc/create_folder_share";
        try {
            final HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(20L))
                    .header("apikey", this.supabaseStorageService.getSupabaseKey())
                    .header("Authorization", "Bearer " + accessToken.trim()).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(rpcPayload.toString())).build();
            final HttpResponse<String> res = this.guardedTransport.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                final String body = (res.body() != null) ? res.body().trim() : "";
                try {
                    return Integer.parseInt(body);
                } catch (final NumberFormatException nfe) {
                    return SupabaseAuthService.extractJsonInt(body, "id", 0);
                }
            }
            FailureLog.record("Create cloud folder share failed (HTTP " + res.statusCode() + ")");
            if (res.statusCode() == 409 || (res.body() != null && res.body().contains("Duplicate share"))) {
                throw new IllegalArgumentException("Folder already shared with this user");
            }
            throw new IllegalStateException("Cloud folder share creation failed: " + (String) res.body());
        } catch (final IllegalArgumentException | IllegalStateException e) {
            throw e;
        } catch (final Exception e2) {
            throw new IllegalStateException("Network error calling create_folder_share RPC: " + e2.getMessage(),
                    (Throwable) e2);
        }
    }

    public String fetchProfileUsername(final String profileUuid, final String accessToken) {
        if (profileUuid == null || profileUuid.isBlank() || accessToken == null || accessToken.isBlank()) {
            return null;
        }
        if (!this.supabaseStorageService.isConfigured()) {
            return null;
        }
        try {
            final String url = this.supabaseStorageService.getSupabaseUrl() + "/rest/v1/profiles?id=eq." + profileUuid
                    + "&select=username";
            final HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10L))
                    .header("apikey", this.supabaseStorageService.getSupabaseKey())
                    .header("Authorization", "Bearer " + accessToken.trim()).GET().build();
            final HttpResponse<String> res = this.guardedTransport.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                final String body = res.body();
                return SupabaseAuthService.extractJsonString(body, "username");
            }
        } catch (final Exception e) {
            FailureLog.exception("Sharing Warning: Could not fetch profile username", e);
        }
        return null;
    }

    public void syncOutgoingCloudShares(final int ownerId) {
        if (!this.supabaseStorageService.isConfigured()) {
            return;
        }
        final String accessToken = (this.authService != null) ? this.authService.getOrRefreshAccessToken()
                : SessionManager.getAccessToken();
        if (accessToken == null || accessToken.isBlank()) {
            return;
        }
        try {
            final User owner = this.userService.findById(ownerId);
            if (owner == null || owner.getSupabaseUserId() == null || owner.getSupabaseUserId().isBlank()) {
                return;
            }
            final String myUid = owner.getSupabaseUserId();
            final String url = this.supabaseStorageService.getSupabaseUrl() + "/rest/v1/shares?owner_supabase_id=eq."
                    + myUid + "&select=*";
            final HttpRequest req = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15L))
                    .header("apikey", this.supabaseStorageService.getSupabaseKey())
                    .header("Authorization", "Bearer " + accessToken.trim()).GET().build();
            HttpResponse<String> res = this.guardedTransport.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 401 && this.authService != null && this.authService.refreshActiveSession()) {
                final String refreshed = SessionManager.getAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15L))
                            .header("apikey", this.supabaseStorageService.getSupabaseKey())
                            .header("Authorization", "Bearer " + refreshed.trim()).GET().build();
                    res = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
                }
            }
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                final List<ShareRecord> records = this.parseShareRecords(res.body());
                for (final ShareRecord rec : records) {
                    if (rec.id > 0 && rec.status != null) {
                        final String updSql = "UPDATE shares SET status = ? WHERE cloud_share_id = ? AND status <> ?";
                        try (final Connection conn = DatabaseManager.getConnection()) {
                            try (final PreparedStatement pstmt = conn.prepareStatement(updSql)) {
                                pstmt.setString(1, rec.status);
                                pstmt.setInt(2, rec.id);
                                pstmt.setString(3, rec.status);
                                pstmt.executeUpdate();
                            }
                            if (conn == null) {
                                continue;
                            }
                        }
                    }
                }
            }
        } catch (final Exception e) {
            FailureLog.exception("Sharing Warning: Could not sync outgoing cloud shares", e);
        }
    }

    private List<ShareRecord> parseShareRecords(final String json) {
        final List<ShareRecord> list = new ArrayList<ShareRecord>();
        if (json == null || json.isBlank() || !json.trim().startsWith("[")) {
            return list;
        }
        final String content = json.trim();
        int end;
        for (int idx = 0; (idx = content.indexOf(123, idx)) != -1; idx = end + 1) {
            end = content.indexOf(125, idx);
            if (end == -1) {
                break;
            }
            final String obj = content.substring(idx, end + 1);
            final ShareRecord sr = new ShareRecord();
            sr.id = SupabaseAuthService.extractJsonInt(obj, "id", 0);
            sr.ownerSupabaseId = SupabaseAuthService.extractJsonString(obj, "owner_supabase_id");
            sr.recipientSupabaseId = SupabaseAuthService.extractJsonString(obj, "recipient_supabase_id");
            sr.backupRemotePath = SupabaseAuthService.extractJsonString(obj, "backup_remote_path");
            sr.fileName = SupabaseAuthService.extractJsonString(obj, "file_name");
            sr.version = SupabaseAuthService.extractJsonInt(obj, "version", 1);
            sr.visibility = SupabaseAuthService.extractJsonString(obj, "visibility");
            sr.permissions = SupabaseAuthService.extractJsonString(obj, "permissions");
            sr.status = SupabaseAuthService.extractJsonString(obj, "status");
            sr.createdAt = SupabaseAuthService.extractJsonString(obj, "created_at");
            sr.expiresAt = SupabaseAuthService.extractJsonString(obj, "expires_at");
            sr.targetType = SupabaseAuthService.extractJsonString(obj, "target_type");
            sr.sharedFolderPath = SupabaseAuthService.extractJsonString(obj, "shared_folder_path");
            sr.shareToken = SupabaseAuthService.extractJsonString(obj, "share_token");
            if (sr.id > 0 && sr.ownerSupabaseId != null) {
                list.add(sr);
            }
        }
        return list;
    }

    public List<Share> getSharedByMe(final int ownerId) {
        this.syncOutgoingCloudShares(ownerId);
        return this.queryShares("WHERE s.user_id = ? ORDER BY s.created_at DESC", ownerId);
    }

    public List<Share> getPublicShares() {
        return this.queryShares("WHERE s.visibility = 'PUBLIC' AND s.status = 'ACTIVE' ORDER BY s.created_at DESC",
                new Object[0]);
    }

    public List<Share> getPublicShares(final int currentUserId) {
        this.syncOutgoingCloudShares(currentUserId);
        return this.getPublicShares();
    }

    public List<Share> getSharedWithMe(final int currentUserId) {
        this.syncIncomingCloudShares(currentUserId);
        return this.queryShares(
                "WHERE ((s.recipient_id = ? AND s.user_id != ?) OR s.visibility = 'PUBLIC') AND s.status = 'ACTIVE' ORDER BY s.created_at DESC",
                currentUserId, currentUserId);
    }

    private int publishCloudShareRecord(final String ownerSupabaseId, final String recipientSupabaseId,
            final Backup backup, final String visibility, final String shareToken, String accessToken) {
        final String url = this.supabaseStorageService.getSupabaseUrl() + "/rest/v1/shares";
        final String recipJson = (recipientSupabaseId != null && !recipientSupabaseId.isBlank())
                ? this.escapeJson(recipientSupabaseId)
                : "null";
        final String tokenField = (shareToken != null && !shareToken.isBlank())
                ? (",\"share_token\":" + this.escapeJson(shareToken))
                : "";
        final String postBody = String.format(
                "{\"owner_supabase_id\":%s,\"recipient_supabase_id\":%s,\"backup_remote_path\":%s,\"file_name\":%s,\"version\":%d,\"visibility\":%s,\"permissions\":\"READ,DOWNLOAD\"%s,\"status\":\"ACTIVE\"}",
                this.escapeJson(ownerSupabaseId), recipJson,
                this.escapeJson(backup.getRemotePath()), this.escapeJson(backup.getFileName()),
                backup.getVersion(), this.escapeJson(visibility), tokenField);
        try {
            final HttpRequest postReq = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15L))
                    .header("apikey", this.supabaseStorageService.getSupabaseKey())
                    .header("Authorization", "Bearer " + accessToken.trim())
                    .header("Content-Type", "application/json")
                    .header("Prefer", "return=representation")
                    .POST(HttpRequest.BodyPublishers.ofString(postBody)).build();
            HttpResponse<String> postRes = this.guardedTransport.send(postReq,
                    HttpResponse.BodyHandlers.ofString());
            if (postRes.statusCode() == 401 && this.authService != null && this.authService.refreshActiveSession()) {
                final String refreshed = SessionManager.getAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    accessToken = refreshed;
                    final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(15L))
                            .header("apikey", this.supabaseStorageService.getSupabaseKey())
                            .header("Authorization", "Bearer " + accessToken.trim())
                            .header("Content-Type", "application/json")
                            .header("Prefer", "return=representation")
                            .POST(HttpRequest.BodyPublishers.ofString(postBody)).build();
                    postRes = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
                }
            }
            if (postRes.statusCode() == 409) {
                if ("PUBLIC".equalsIgnoreCase(visibility)) {
                    throw new IllegalStateException("Public share token conflict in cloud storage; please try again.");
                }
                throw new IllegalArgumentException("File already shared with this user");
            }
            if (postRes.statusCode() < 200 || postRes.statusCode() >= 300) {
                String err = SupabaseAuthService.extractJsonString(postRes.body(), "message");
                if (err == null || err.isBlank()) {
                    err = SupabaseAuthService.extractJsonString(postRes.body(), "error");
                }
                if (err == null || err.isBlank()) {
                    err = "HTTP " + postRes.statusCode();
                }
                throw new IllegalStateException("Failed to publish share to cloud: " + err);
            }
            final int parsedId = SupabaseAuthService.extractJsonInt(postRes.body(), "id", 0);
            if (parsedId <= 0) {
                throw new IllegalStateException("Cloud share creation did not return a valid share ID");
            }
            return parsedId;
        } catch (final IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Network error communicating with Supabase: " + e.getMessage(), (Throwable) e);
        }
    }

    public Share getPublicShareByToken(final String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        final String cleanToken = token.trim();
        final List<Share> res = this.queryShares("WHERE s.share_token = ? AND s.status = 'ACTIVE'", cleanToken);
        if (!res.isEmpty()) {
            return res.get(0);
        }
        return this.fetchCloudPublicShareByToken(cleanToken);
    }

    private Share fetchCloudPublicShareByToken(final String cleanToken) {
        if (this.supabaseStorageService == null || !this.supabaseStorageService.isConfigured()
                || cleanToken == null || cleanToken.isBlank()) {
            return null;
        }
        String accessToken = (this.authService != null) ? this.authService.getOrRefreshAccessToken()
                : SessionManager.getAccessToken();
        if (accessToken == null || accessToken.isBlank()) {
            return null;
        }
        try {
            final String encodedToken = URLEncoder.encode(cleanToken, StandardCharsets.UTF_8);
            final String url = this.supabaseStorageService.getSupabaseUrl()
                    + "/rest/v1/shares?share_token=eq." + encodedToken
                    + "&visibility=eq.PUBLIC&status=eq.ACTIVE&limit=1";
            final HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(15L))
                    .header("apikey", this.supabaseStorageService.getSupabaseKey())
                    .header("Authorization", "Bearer " + accessToken.trim())
                    .header("Accept", "application/json")
                    .GET().build();
            HttpResponse<String> res = this.guardedTransport.send(req, HttpResponse.BodyHandlers.ofString());
            if (res.statusCode() == 401 && this.authService != null && this.authService.refreshActiveSession()) {
                final String refreshed = SessionManager.getAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    accessToken = refreshed;
                    final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(15L))
                            .header("apikey", this.supabaseStorageService.getSupabaseKey())
                            .header("Authorization", "Bearer " + accessToken.trim())
                            .header("Accept", "application/json")
                            .GET().build();
                    res = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
                }
            }
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                return null;
            }
            final List<ShareRecord> records = this.parseShareRecords(res.body());
            for (final ShareRecord rec : records) {
                if (rec != null && cleanToken.equals(rec.shareToken)
                        && "PUBLIC".equalsIgnoreCase(rec.visibility)
                        && "ACTIVE".equalsIgnoreCase(rec.status)) {
                    return this.buildCloudPublicShare(rec, accessToken);
                }
            }
        } catch (final IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        } catch (final Exception ignore) {
        }
        return null;
    }

    private Share buildCloudPublicShare(final ShareRecord rec, final String accessToken) {
        final String perms = (rec.permissions != null && !rec.permissions.isBlank()) ? rec.permissions : "READ,DOWNLOAD";
        final Share share = new Share(0, -1, 0, "PUBLIC", null, perms, rec.shareToken, rec.createdAt, rec.status);
        share.setCloudShareId(rec.id);
        share.setOwnerSupabaseId(rec.ownerSupabaseId);
        share.setRecipientSupabaseId(rec.recipientSupabaseId);
        share.setBackupRemotePath(rec.backupRemotePath);
        share.setShareType("CROSS_DEVICE");
        share.setFileName(rec.fileName);
        share.setVersion(rec.version > 0 ? rec.version : 1);
        share.setExpiresAt(rec.expiresAt);
        String ownerUsername = this.fetchProfileUsername(rec.ownerSupabaseId, accessToken);
        if (ownerUsername == null || ownerUsername.isBlank()) {
            ownerUsername = "Cloud User";
        }
        share.setOwnerUsername(ownerUsername);
        final String targetType = (rec.targetType != null && !rec.targetType.isBlank()) ? rec.targetType : "FILE";
        share.setTargetType(targetType);
        if ("FOLDER".equalsIgnoreCase(targetType)) {
            final String resolvedFolder = (rec.sharedFolderPath != null && !rec.sharedFolderPath.isBlank())
                    ? rec.sharedFolderPath
                    : rec.fileName;
            share.setSharedFolderPath(resolvedFolder);
            final List<FolderShareItem> items = this.fetchIncomingFolderItems(rec.id, accessToken);
            share.setFolderManifestJson(this.serializeFolderManifest(items));
            share.setFolderFileCount(items.size());
            share.setFolderSubfolderCount(this.countSubfoldersInTarget(null, items));
            share.setFolderName((rec.fileName != null && !rec.fileName.isBlank()) ? rec.fileName : resolvedFolder);
        }
        return share;
    }

    public Share getShareById(final int id) {
        final List<Share> res = this.queryShares("WHERE s.id = ?", id);
        return res.isEmpty() ? null : res.get(0);
    }

    public boolean isUserPremium(final int userId) {
        if (userId > 0 && this.supabaseStorageService != null && this.supabaseStorageService.isConfigured()) {
            try {
                final User user = this.userService.findById(userId);
                final String userCloudId = (user != null) ? user.getSupabaseUserId() : null;
                final String sessionCloudId = SessionManager.getSupabaseUserId();
                if (userCloudId != null && !userCloudId.isBlank()
                        && (sessionCloudId == null || sessionCloudId.isBlank()
                                || userCloudId.trim().equalsIgnoreCase(sessionCloudId.trim()))) {
                    String accessToken = (this.authService != null) ? this.authService.getOrRefreshAccessToken()
                            : SessionManager.getAccessToken();
                    if (accessToken != null && !accessToken.isBlank()) {
                        final String url = this.supabaseStorageService.getSupabaseUrl()
                                + "/rest/v1/user_entitlements?supabase_user_id=eq."
                                + URLEncoder.encode(userCloudId.trim(), StandardCharsets.UTF_8)
                                + "&select=is_premium&limit=1";
                        final HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                                .timeout(Duration.ofSeconds(10L))
                                .header("apikey", this.supabaseStorageService.getSupabaseKey())
                                .header("Authorization", "Bearer " + accessToken.trim())
                                .header("Accept", "application/json")
                                .GET().build();
                        HttpResponse<String> res = this.guardedTransport.send(req,
                                HttpResponse.BodyHandlers.ofString());
                        if (res.statusCode() == 401 && this.authService != null
                                && this.authService.refreshActiveSession()) {
                            final String refreshed = SessionManager.getAccessToken();
                            if (refreshed != null && !refreshed.isBlank()) {
                                accessToken = refreshed;
                                final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(url))
                                        .timeout(Duration.ofSeconds(10L))
                                        .header("apikey", this.supabaseStorageService.getSupabaseKey())
                                        .header("Authorization", "Bearer " + accessToken.trim())
                                        .header("Accept", "application/json")
                                        .GET().build();
                                res = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
                            }
                        }
                        if (res.statusCode() == 200) {
                            final String compact = (res.body() != null)
                                    ? res.body().replaceAll("\\s+", "")
                                    : "";
                            final boolean cloudPremium = compact.contains("\"is_premium\":true");
                            if (cloudPremium) {
                                this.userService.upgradeToPremium(userId);
                            } else {
                                this.userService.cancelPremium(userId);
                            }
                            return cloudPremium;
                        }
                    }
                }
            } catch (final InterruptedException ie) {
                Thread.currentThread().interrupt();
            } catch (final Exception ignored) {
            }
        }
        try (final Connection conn = DatabaseManager.getConnection();
                final PreparedStatement pstmt = conn.prepareStatement("SELECT is_premium FROM users WHERE id = ?")) {
            pstmt.setInt(1, userId);
            try (final ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getBoolean("is_premium");
                }
            }
        } catch (final Exception e) {
            FailureLog.exception("Sharing operation", e);
        }
        return false;
    }

    private Backup prepareCloudShareBackup(Backup backup, String owner, String accessToken) throws SQLException {
        if (accessToken == null || accessToken.isBlank() || !this.supabaseStorageService.isConfigured()) {
            throw new IllegalStateException("Sign in to share this backup.");
        }
        String key = backup.getRemotePath();
        try {
            if (key != null && key.matches("[^/]+/catalog/[^/]+")) {
                new BackupCatalogService(this.supabaseStorageService, this.guardedTransport, () -> accessToken)
                        .verifyForSharing(backup.getUserId(), key, backup.getVersion());
                return backup;
            }
            if (this.isShareable(backup)) {
                if (this.supabaseStorageService.checkObjectExistence(key, accessToken)
                        == SupabaseStorageService.ObjectExistence.EXISTS) {
                    return backup;
                }
                throw new IOException("Previously uploaded backup could not be verified in Storage");
            }
            Path archive = this.resolveLocalBackupFile(backup);
            if (archive == null) throw new IOException("No archived copy of the requested backup version");
            if (key == null || key.isBlank()) {
                key = this.supabaseStorageService.buildRemotePath(owner, backup.getFolderId(),
                        backup.getFileName(), backup.getVersion());
            }
            if (!this.supabaseStorageService.uploadBackupObject(archive, key, accessToken)) {
                throw new IOException("Create-only backup upload failed (HTTP "
                        + this.supabaseStorageService.getLastStatusCode() + ")");
            }
            this.updateBackupUploadInfo(backup.getId(), key, "UPLOADED");
            return this.getBackupById(backup.getId());
        } catch (IOException e) {
            FailureLog.exception("Verify backup for sharing", e);
            throw new IllegalStateException(BACKUP_UNAVAILABLE, e);
        }
    }

    public Path resolveLocalBackupFile(final Backup backup) {
        if (backup == null) {
            return null;
        }
        if (backup.getBackupPath() != null && !backup.getBackupPath().isBlank()) {
            try {
                final Path p = Paths.get(backup.getBackupPath(), new String[0]);
                if (isBackupArchive(p, backup)) {
                    return p;
                }
            } catch (final Exception ex) {
            }
        }
        final String[] array;
        final String[] archiveRoots = array = new String[] {
                AppPaths.getBackupDir(),
                "data/backups",
                "backups",
                "versions"
        };
        for (int length = array.length, i = 0; i < length; ++i) {
            final String root = array[i];
            try {
                final Path standardPath = Paths.get(root, String.valueOf(backup.getUserId()),
                        String.valueOf(backup.getFolderId()), backup.getFileName(), "version_" + backup.getVersion());
                if (isBackupArchive(standardPath, backup)) {
                    return standardPath;
                }
            } catch (final Exception ex2) {
            }
        }
        return null;
    }

    private static boolean isBackupArchive(Path archive, Backup backup) throws IOException {
        if (!Files.isRegularFile(archive, LinkOption.NOFOLLOW_LINKS) || !Files.isReadable(archive)) return false;
        Path original = normalizePathStrict(backup.getOriginalPath());
        return original == null || (!archive.toAbsolutePath().normalize().equals(original)
                && (!Files.exists(original) || !Files.isSameFile(archive, original)));
    }

    public Path resolveLocalBackupFile(final Share share, final Backup backup) {
        final Path direct = this.resolveLocalBackupFile(backup);
        if (direct != null) {
            return direct;
        }
        if (share != null && share.getBackupRemotePath() != null && !share.getBackupRemotePath().isBlank()) {
            final String rel = share.getBackupRemotePath().trim();
            try {
                final Path archiveRel = Paths.get(AppPaths.getBackupDir())
                        .resolve(rel.replace('/', File.separatorChar));
                if (Files.exists(archiveRel, new LinkOption[0]) && Files.isRegularFile(archiveRel, new LinkOption[0])
                        && Files.isReadable(archiveRel)) {
                    return archiveRel;
                }
            } catch (final Exception ex) {
            }
            try {
                final Backup byRemote = this.getBackupByRemotePath(rel);
                final Path resolvedByRemote = this.resolveLocalBackupFile(byRemote);
                if (resolvedByRemote != null) {
                    return resolvedByRemote;
                }
            } catch (final Exception ex2) {
            }
        }
        return null;
    }

    public boolean isShareExpired(final String expiresAt) {
        if (expiresAt == null || expiresAt.isBlank()) {
            return false;
        }
        try {
            Instant expiryInstant;
            if (expiresAt.contains("T")) {
                try {
                    expiryInstant = OffsetDateTime.parse(expiresAt.trim()).toInstant();
                } catch (final Exception offsetEx) {
                    expiryInstant = Instant.parse(expiresAt.trim());
                }
            } else {
                expiryInstant = LocalDateTime.parse(expiresAt, ShareService.TIMESTAMP_FORMAT)
                        .atZone(ZoneId.systemDefault()).toInstant();
            }
            return Instant.now().isAfter(expiryInstant);
        } catch (final Exception e) {
            return false;
        }
    }

    public boolean downloadSharedBackup(final int requesterId, final int shareId, final Path destPath)
            throws Exception {
        return this.downloadSharedBackup(requesterId, shareId, destPath, true);
    }

    public boolean downloadSharedBackup(final int requesterId, final int shareId, final Path destPath,
            final boolean isDownload) throws Exception {
        this.lastFailureReason = null;
        if (destPath == null) {
            this.lastFailureReason = "Destination path cannot be null.";
            return false;
        }
        try {
            final Share share = this.getShareById(shareId);
            if (share == null) {
                this.lastFailureReason = "Share record not found.";
                return false;
            }
            if (share.isFolderShare()) {
                return this.downloadSharedFolder(requesterId, shareId, destPath, isDownload);
            }
            return this.validateAndAuthorizeShareAccess(requesterId, share, isDownload, false)
                    && this.resolveAndFetchShareFile(share, destPath);
        } catch (final Exception e) {
            if (this.lastFailureReason == null) {
                this.lastFailureReason = e.getMessage();
            }
            FailureLog.exception("Sharing operation", e);
            throw e;
        }
    }

    public boolean downloadPublicBackup(final String token, final Path destPath) throws Exception {
        return this.downloadPublicBackup(-1, token, destPath, false);
    }

    public boolean downloadPublicBackup(final int requesterId, final String token, final Path destPath,
            final boolean isDownload) throws Exception {
        this.lastFailureReason = null;
        if (isDownload && !this.isUserPremium(requesterId)) {
            this.lastFailureReason = "FREE_PLAN_LIMIT";
            throw new Exception("FREE_PLAN_LIMIT");
        }
        if (destPath == null) {
            this.lastFailureReason = "Destination path cannot be null.";
            return false;
        }
        if (token == null) {
            this.lastFailureReason = "Share token cannot be null.";
            return false;
        }
        try {
            final Share share = this.getPublicShareByToken(token);
            if (share == null) {
                this.lastFailureReason = "Public share not found for provided token.";
                return false;
            }
            if (share.isFolderShare()) {
                return this.downloadPublicFolder(requesterId, token, destPath, isDownload);
            }
            return this.validateAndAuthorizeShareAccess(requesterId, share, isDownload, true)
                    && this.resolveAndFetchShareFile(share, destPath);
        } catch (final Exception e) {
            if (this.lastFailureReason == null) {
                this.lastFailureReason = e.getMessage();
            }
            FailureLog.exception("Sharing operation", e);
            throw e;
        }
    }

    private boolean validateAndAuthorizeShareAccess(final int requesterId, final Share share, final boolean isDownload,
            final boolean viaPublicToken) throws Exception {
        if (share == null) {
            this.lastFailureReason = (viaPublicToken ? "Public share not found for provided token."
                    : "Share record not found.");
            return false;
        }
        if (!"ACTIVE".equals(share.getStatus())) {
            this.lastFailureReason = "Share has been revoked or is no longer active.";
            return false;
        }
        if (viaPublicToken && !"PUBLIC".equals(share.getVisibility())) {
            this.lastFailureReason = "Share is not public.";
            return false;
        }
        if (this.isShareExpired(share.getExpiresAt())) {
            this.lastFailureReason = "Share has expired.";
            return false;
        }
        if (viaPublicToken && isDownload && !this.isUserPremium(requesterId)) {
            this.lastFailureReason = "FREE_PLAN_LIMIT";
            throw new Exception("FREE_PLAN_LIMIT");
        }
        final String perms = (share.getPermissions() != null) ? share.getPermissions() : "READ,DOWNLOAD";
        if (isDownload && !perms.contains("DOWNLOAD")) {
            this.lastFailureReason = "Download permission not granted for this share.";
            return false;
        }
        if (!isDownload && !perms.contains("READ")) {
            this.lastFailureReason = "Read permission not granted for this share.";
            return false;
        }
        boolean authorized = false;
        if ("PUBLIC".equals(share.getVisibility())) {
            authorized = true;
        } else if ("PRIVATE".equals(share.getVisibility())) {
            if (share.getOwnerId() == requesterId
                    || (share.getRecipientId() != null && share.getRecipientId() == requesterId)) {
                authorized = true;
            }
            if (!authorized && requesterId > 0) {
                final User requester = this.userService.findById(requesterId);
                if (requester != null && requester.getSupabaseUserId() != null) {
                    final String reqUid = requester.getSupabaseUserId();
                    if (reqUid.equals(share.getRecipientSupabaseId()) || reqUid.equals(share.getOwnerSupabaseId())) {
                        authorized = true;
                    }
                }
            }
        }
        if (!authorized) {
            this.lastFailureReason = "Unauthorized: You do not have access to this share.";
            return false;
        }
        return true;
    }

    private boolean isExcludedPath(final Path path) {
        if (path == null) {
            return true;
        }
        try {
            final String dbPathStr = DatabaseManager.getDatabasePath();
            if (dbPathStr != null && !dbPathStr.isBlank()) {
                final Path dbPath = Paths.get(dbPathStr, new String[0]).toAbsolutePath().normalize();
                final Path falconDataDir = dbPath.getParent();
                if (falconDataDir != null) {
                    final Path norm = path.toAbsolutePath().normalize();
                    if (norm.equals(falconDataDir) || norm.startsWith(falconDataDir)) {
                        return true;
                    }
                }
            }
        } catch (final Exception ex) {
        }
        return false;
    }

    public boolean isFolderMonitored(final int userId, final Path folderPath) {
        if (folderPath == null) {
            return false;
        }
        try {
            final Path target = folderPath.toAbsolutePath().normalize();
            if (!Files.exists(target, new LinkOption[0]) || !Files.isDirectory(target, new LinkOption[0])
                    || this.isExcludedPath(target)) {
                return false;
            }
            final String sql = "SELECT folder_path FROM folders WHERE user_id = ?";
            try (final Connection conn = DatabaseManager.getConnection();
                    final PreparedStatement pstmt = conn.prepareStatement(sql)) {
                pstmt.setInt(1, userId);
                try (final ResultSet rs = pstmt.executeQuery()) {
                    while (rs.next()) {
                        final Path repoRoot = normalizePathStrict(rs.getString("folder_path"));
                        if (repoRoot != null && Files.exists(repoRoot, new LinkOption[0])
                                && Files.isDirectory(repoRoot, new LinkOption[0]) && !this.isExcludedPath(repoRoot)
                                && isSameOrDescendantPath(repoRoot, target)) {
                            final boolean b = true;
                            if (rs != null) {
                                rs.close();
                            }
                            if (pstmt != null) {
                                pstmt.close();
                            }
                            if (conn != null) {
                                conn.close();
                            }
                            return b;
                        }
                    }
                }
            }
        } catch (final Exception e) {
            return false;
        }
        return false;
    }

    public boolean isFolderMonitored(final int userId, final int folderId, final Path folderPath) {
        if (folderPath == null) {
            return false;
        }
        try {
            final Path target = folderPath.toAbsolutePath().normalize();
            if (!Files.exists(target, new LinkOption[0]) || !Files.isDirectory(target, new LinkOption[0])
                    || this.isExcludedPath(target)) {
                return false;
            }
            final Folder folder = this.getFolderById(folderId);
            if (folder == null || folder.getUserId() != userId) {
                return false;
            }
            final Path repoRoot = normalizePathStrict(folder.getFolderPath());
            return repoRoot != null && Files.exists(repoRoot, new LinkOption[0])
                    && Files.isDirectory(repoRoot, new LinkOption[0]) && !this.isExcludedPath(repoRoot)
                    && isSameOrDescendantPath(repoRoot, target);
        } catch (final Exception e) {
            return false;
        }
    }

    public Share createFolderShare(final int ownerId, final int folderId, final String visibility,
            final String recipientUsername) {
        return this.createFolderShare(ownerId, folderId, null, visibility, recipientUsername);
    }

    public Share createFolderShare(final int ownerId, final int folderId, final String subfolderPath,
            final String visibility, final String recipientUsername) {
        try {
            if (visibility == null || (!"PUBLIC".equals(visibility) && !"PRIVATE".equals(visibility))) {
                throw new IllegalArgumentException("Invalid share visibility: " + visibility);
            }
            final Folder repoFolder = this.getFolderById(folderId);
            if (repoFolder == null) {
                throw new IllegalArgumentException("Folder not found (ID: " + folderId);
            }
            if (repoFolder.getUserId() != ownerId) {
                throw new SecurityException("Not authorized to share this folder");
            }
            final Path repoRoot = normalizePathStrict(repoFolder.getFolderPath());
            if (repoRoot == null || !Files.exists(repoRoot, new LinkOption[0])
                    || !Files.isDirectory(repoRoot, new LinkOption[0]) || this.isExcludedPath(repoRoot)) {
                throw new IllegalArgumentException(
                        "Monitored folder does not exist on disk: " + repoFolder.getFolderPath());
            }
            Path targetFolder;
            if (subfolderPath == null || subfolderPath.isBlank()) {
                targetFolder = repoRoot;
            } else {
                if (containsTraversalSegment(subfolderPath)) {
                    throw new SecurityException("Invalid folder path: directory traversal is not permitted");
                }
                final Path candidate = Paths.get(subfolderPath.trim(), new String[0]);
                if (!candidate.isAbsolute()) {
                    targetFolder = repoRoot.resolve(candidate).toAbsolutePath().normalize();
                } else {
                    targetFolder = normalizePathStrict(subfolderPath);
                }
                if (targetFolder == null || !isSameOrDescendantPath(repoRoot, targetFolder)) {
                    throw new SecurityException("Target folder path is outside the monitored repository folder");
                }
            }
            if (!this.isFolderMonitored(ownerId, folderId, targetFolder)) {
                throw new IllegalArgumentException("Folder is not monitored or does not exist on disk");
            }
            final boolean targetIsRepoRoot = pathsMatch(repoRoot, targetFolder);
            final boolean existsOnDisk = Files.exists(targetFolder, new LinkOption[0])
                    && Files.isDirectory(targetFolder, new LinkOption[0]);
            final List<Backup> candidateBackups = this.getLatestNonDeletedBackupsUnderFolder(ownerId, folderId,
                    targetFolder);
            final User owner = (this.userService != null) ? this.userService.findById(ownerId)
                    : new UserService().findById(ownerId);
            final String ownerSupabaseId = (owner != null && owner.getSupabaseUserId() != null
                    && !owner.getSupabaseUserId().isBlank()) ? owner.getSupabaseUserId().trim()
                            : SessionManager.getSupabaseUserId();
            final boolean isOwnerCloudLinked = ownerSupabaseId != null && !ownerSupabaseId.isBlank();
            if (isOwnerCloudLinked && this.supabaseStorageService.isConfigured()) {
                final String uploadToken = this.authService.getOrRefreshAccessToken();
                for (final Backup backup : candidateBackups) {
                    this.prepareCloudShareBackup(backup, ownerSupabaseId, uploadToken);
                }
            }
            final List<FolderShareItem> activeItems = this.resolveFolderItemsFromDatabase(ownerId, folderId,
                    targetFolder);
            final int subfolderCount = this.countSubfoldersInTarget(targetFolder, activeItems);
            Integer recipientId = null;
            String recipientSupabaseId = null;
            String resolvedRecipientUsername = recipientUsername;
            String shareType = isOwnerCloudLinked ? "CROSS_DEVICE" : "LOCAL";
            final String canonicalTargetStr = targetFolder.toString();
            if ("PRIVATE".equals(visibility)) {
                if (recipientUsername == null || recipientUsername.isBlank()) {
                    throw new IllegalArgumentException("Recipient username is required");
                }
                final String cleanRecipient = recipientUsername.trim();
                User localRecipient = this.userService.findByUsername(cleanRecipient);
                if (localRecipient == null) {
                    localRecipient = this.userService.findByEmail(cleanRecipient);
                }
                if (isOwnerCloudLinked) {
                    final String accessToken = (this.authService != null) ? this.authService.getOrRefreshAccessToken()
                            : SessionManager.getAccessToken();
                    if (accessToken != null && !accessToken.isBlank()) {
                        RecipientIdentity cloudRecipient = this.findRecipientIdentity(cleanRecipient, accessToken);
                        if (cloudRecipient == null && localRecipient != null
                                && localRecipient.getSupabaseUserId() != null) {
                            cloudRecipient = new RecipientIdentity(localRecipient.getSupabaseUserId(),
                                    localRecipient.getUsername());
                        }
                        if (cloudRecipient != null) {
                            if (cloudRecipient.getRecipientId().equalsIgnoreCase(ownerSupabaseId)) {
                                throw new IllegalArgumentException("Cannot share with yourself");
                            }
                            recipientSupabaseId = cloudRecipient.getRecipientId();
                            resolvedRecipientUsername = cloudRecipient.getRecipientUsername();
                        }
                    }
                }
                if (localRecipient == null && recipientSupabaseId == null) {
                    throw new IllegalArgumentException("User does not exist");
                }
                if (localRecipient != null) {
                    if (localRecipient.getId() == ownerId) {
                        throw new IllegalArgumentException("Cannot share with yourself");
                    }
                    recipientId = localRecipient.getId();
                    if (resolvedRecipientUsername == null || resolvedRecipientUsername.isBlank()) {
                        resolvedRecipientUsername = localRecipient.getUsername();
                    }
                    if (this.hasActivePrivateFolderShare(ownerId, recipientId, folderId, canonicalTargetStr)) {
                        throw new IllegalArgumentException("Folder already shared with this user");
                    }
                }
            }
            final String displayFolderName = targetIsRepoRoot ? repoFolder.getFolderName()
                    : ((targetFolder.getFileName() != null) ? targetFolder.getFileName().toString()
                            : repoFolder.getFolderName());
            final String relativeFromRepo = extractSafeRelativePath(repoRoot, targetFolder);
            final String folderContextLabel = targetIsRepoRoot ? repoFolder.getFolderPath()
                    : (repoFolder.getFolderName() + "/" + relativeFromRepo);
            final String manifestJson = this.serializeFolderManifest(activeItems);
            final String token = UUID.randomUUID().toString();
            final String createdAt = LocalDateTime.now().format(ShareService.TIMESTAMP_FORMAT);
            Integer cloudShareId = null;
            if (isOwnerCloudLinked && this.supabaseStorageService != null
                    && this.supabaseStorageService.isConfigured()) {
                final String accessToken2 = (this.authService != null) ? this.authService.getOrRefreshAccessToken()
                        : SessionManager.getAccessToken();
                if (accessToken2 == null || accessToken2.isBlank()) {
                    throw new IllegalStateException(
                            "Active cloud session required. Please re-authenticate your cloud account.");
                }
                for (final FolderShareItem it : activeItems) {
                    if (it.getRemotePath() == null || !this.registerBackupOwnership(it.getRemotePath(), accessToken2)) {
                        throw new IllegalStateException(BACKUP_UNAVAILABLE);
                    }
                }
                final int cloudId = this.callCreateFolderShareRpc(displayFolderName, folderContextLabel, visibility,
                        recipientSupabaseId, "PUBLIC".equals(visibility) ? token : null, null, activeItems,
                        accessToken2);
                if (cloudId > 0) {
                    cloudShareId = cloudId;
                    shareType = "CROSS_DEVICE";
                }
            }
            final String sql = "\n\n\nINSERT INTO shares (user_id, backup_id, visibility, recipient_id, permissions, share_token, created_at, status,\n\n\n\n                    cloud_share_id, owner_supabase_id, recipient_supabase_id, backup_remote_path, share_type,\n\n\n\n                    file_name, version, owner_username, recipient_username,\n\n\n\n                    target_type, folder_id, shared_folder_path, folder_manifest_json)\n\n\n\nVALUES (?, 0, ?, ?, 'READ,DOWNLOAD', ?, ?, 'ACTIVE',\n\n\n\n        ?, ?, ?, ?, ?,\n\n\n\n        ?, ?, ?, ?,\n\n\n\n        'FOLDER', ?, ?, ?)\n\n\n\n";
            final Connection conn = DatabaseManager.getConnection();
            try {
                final PreparedStatement pstmt = conn.prepareStatement(sql, 1);
                try {
                    pstmt.setInt(1, ownerId);
                    pstmt.setString(2, visibility);
                    if (recipientId != null) {
                        pstmt.setInt(3, recipientId);
                    } else {
                        pstmt.setNull(3, 4);
                    }
                    pstmt.setString(4, token);
                    pstmt.setString(5, createdAt);
                    if (cloudShareId != null) {
                        pstmt.setInt(6, cloudShareId);
                    } else {
                        pstmt.setNull(6, 4);
                    }
                    pstmt.setString(7, ownerSupabaseId);
                    pstmt.setString(8, recipientSupabaseId);
                    pstmt.setString(9, canonicalTargetStr);
                    pstmt.setString(10, shareType);
                    pstmt.setString(11, displayFolderName);
                    pstmt.setInt(12, activeItems.size());
                    pstmt.setString(13, (owner != null) ? owner.getUsername() : "Owner");
                    pstmt.setString(14, resolvedRecipientUsername);
                    pstmt.setInt(15, folderId);
                    pstmt.setString(16, canonicalTargetStr);
                    pstmt.setString(17, manifestJson);
                    if (pstmt.executeUpdate() > 0) {
                        final ResultSet keys = pstmt.getGeneratedKeys();
                        try {
                            if (keys.next()) {
                                final int id = keys.getInt(1);
                                final Share share = new Share(id, ownerId, 0, visibility, recipientId, "READ,DOWNLOAD",
                                        token, createdAt, "ACTIVE");
                                share.setCloudShareId(cloudShareId);
                                share.setTargetType("FOLDER");
                                share.setFolderId(folderId);
                                share.setSharedFolderPath(canonicalTargetStr);
                                share.setFolderManifestJson(manifestJson);
                                share.setFileName(displayFolderName);
                                share.setFolderName(folderContextLabel);
                                share.setVersion(activeItems.size());
                                share.setFolderFileCount(activeItems.size());
                                share.setFolderSubfolderCount(subfolderCount);
                                share.setOwnerSupabaseId(ownerSupabaseId);
                                share.setRecipientSupabaseId(recipientSupabaseId);
                                share.setBackupRemotePath(canonicalTargetStr);
                                share.setShareType(shareType);
                                share.setOwnerUsername((owner != null) ? owner.getUsername() : "Owner");
                                share.setRecipientUsername(resolvedRecipientUsername);
                                final String summaryDetail = displayFolderName + " (" + activeItems.size()
                                        + ((activeItems.size() == 1) ? " file)" : " files)");
                                if ("PUBLIC".equals(visibility)) {
                                    this.activityService.recordActivity(ownerId, "PUBLIC_SHARE_CREATED",
                                            "Public folder share created", summaryDetail);
                                } else {
                                    this.activityService.recordActivity(ownerId, "PRIVATE_SHARE_CREATED",
                                            "Private folder share created",
                                            summaryDetail + " · to " + resolvedRecipientUsername);
                                    if (recipientId != null) {
                                        final String ownerName = (owner != null) ? owner.getUsername() : "Someone";
                                        this.notificationService.createNotification((int) recipientId,
                                                "New Shared Folder",
                                                ownerName + " shared folder " + displayFolderName + " with you.",
                                                "SHARE", Integer.valueOf(id));
                                    }
                                }
                                final Share share2 = share;
                                if (keys != null) {
                                    keys.close();
                                }
                                if (pstmt != null) {
                                    pstmt.close();
                                }
                                if (conn != null) {
                                    conn.close();
                                }
                                return share2;
                            }
                            if (keys != null) {
                                keys.close();
                            }
                        } catch (final Throwable t) {
                            if (keys != null) {
                                try {
                                    keys.close();
                                } catch (final Throwable exception) {
                                    t.addSuppressed(exception);
                                }
                            }
                            throw t;
                        }
                    }
                    if (pstmt != null) {
                        pstmt.close();
                    }
                } catch (final Throwable t2) {
                    if (pstmt != null) {
                        try {
                            pstmt.close();
                        } catch (final Throwable exception2) {
                            t2.addSuppressed(exception2);
                        }
                    }
                    throw t2;
                }
                if (conn != null) {
                    conn.close();
                }
            } catch (final Throwable t3) {
                if (conn != null) {
                    try {
                        conn.close();
                    } catch (final Throwable exception3) {
                        t3.addSuppressed(exception3);
                    }
                }
                throw t3;
            }
            throw new IllegalStateException("Failed to insert folder share record into local database.");
        } catch (final IllegalArgumentException | IllegalStateException | SecurityException e) {
            throw e;
        } catch (final SQLException e2) {
            FailureLog.exception("Sharing operation", e2);
            throw new IllegalStateException("Database error while creating folder share: " + e2.getMessage(),
                    (Throwable) e2);
        }
    }

    public List<ShareableFolderTarget> getShareableFolders(final int userId) {
        final List<ShareableFolderTarget> targets = new ArrayList<ShareableFolderTarget>();
        final String folderSql = "SELECT id, user_id, folder_name, folder_path, created_at FROM folders WHERE user_id = ? ORDER BY folder_name, id";
        final List<Folder> repoFolders = new ArrayList<Folder>();
        try (final Connection conn = DatabaseManager.getConnection();
                final PreparedStatement pstmt = conn.prepareStatement(folderSql)) {
            pstmt.setInt(1, userId);
            try (final ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    repoFolders.add(new Folder(rs.getInt("id"), rs.getInt("user_id"), rs.getString("folder_name"),
                            rs.getString("folder_path"), rs.getString("created_at")));
                }
            }
        } catch (final SQLException e) {
            FailureLog.exception("Sharing operation", e);
            return targets;
        }
        for (Folder repo : repoFolders) {
            final Path repoRoot = normalizePathStrict(repo.getFolderPath());
            if (repoRoot != null && Files.exists(repoRoot, new LinkOption[0])
                    && Files.isDirectory(repoRoot, new LinkOption[0])) {
                if (this.isExcludedPath(repoRoot)) {
                    continue;
                }
                final List<FolderShareItem> allRepoItems = this.resolveFolderItemsFromDatabase(userId, repo.getId(),
                        repoRoot);
                final Set<String> relativeSubfolders = new LinkedHashSet<String>();
                for (final FolderShareItem item : allRepoItems) {
                    final String relParent = item.getRelativeParentPath();
                    if (relParent != null && !relParent.isEmpty()) {
                        final String[] parts = relParent.split("/");
                        final StringBuilder acc = new StringBuilder();
                        for (final String part : parts) {
                            if (!part.isEmpty()) {
                                if (acc.length() > 0) {
                                    acc.append("/");
                                }
                                acc.append(part);
                                relativeSubfolders.add(acc.toString());
                            }
                        }
                    }
                }
                if (Files.exists(repoRoot, new LinkOption[0]) && Files.isDirectory(repoRoot, new LinkOption[0])) {
                    try (final Stream<Path> walk = Files.walk(repoRoot, 10, new FileVisitOption[0])) {
                        walk.filter(x$0 -> Files.isDirectory(x$0, new LinkOption[0])).forEach(dir -> {
                            final Path normDir = dir.toAbsolutePath().normalize();
                            if (!normDir.equals(repoRoot) && normDir.startsWith(repoRoot)) {
                                final String rel = extractSafeRelativePath(repoRoot, normDir);
                                if (rel != null && !rel.isEmpty()) {
                                    relativeSubfolders.add(rel);
                                }
                            }
                            return;
                        });
                    } catch (final Exception ex) {
                    }
                }
                final int rootSubCount = this.countDirectOrNestedSubfolders("", relativeSubfolders);
                targets.add(new ShareableFolderTarget(repo.getId(), repo.getFolderName(), "", repoRoot.toString(),
                        repo.getFolderName(), allRepoItems.size(), rootSubCount));
                final List<String> sortedSubs = new ArrayList<String>(relativeSubfolders);
                Collections.sort(sortedSubs, String.CASE_INSENSITIVE_ORDER);
                for (String relSub : sortedSubs) {
                    final Path subPath = repoRoot.resolve(relSub.replace('/', File.separatorChar)).toAbsolutePath()
                            .normalize();
                    if (isSameOrDescendantPath(repoRoot, subPath)) {
                        if (this.isExcludedPath(subPath)) {
                            continue;
                        }
                        if (!Files.exists(subPath, new LinkOption[0])) {
                            continue;
                        }
                        if (!Files.isDirectory(subPath, new LinkOption[0])) {
                            continue;
                        }
                        int subFileCount = 0;
                        final String prefix = relSub;
                        for (final FolderShareItem item2 : allRepoItems) {
                            if (relSub.equals(item2.getRelativeParentPath()) || (item2.getRelativeParentPath() != null
                                    && item2.getRelativeParentPath().startsWith(prefix))) {
                                ++subFileCount;
                            }
                        }
                        final int nestedSubCount = this.countDirectOrNestedSubfolders(relSub, relativeSubfolders);
                        final String subName = (subPath.getFileName() != null) ? subPath.getFileName().toString()
                                : relSub;
                        targets.add(new ShareableFolderTarget(repo.getId(), subName, relSub, subPath.toString(),
                                repo.getFolderName(), subFileCount, nestedSubCount));
                    }
                }
            }
        }
        return targets;
    }

    public List<FolderShareItem> getFolderShareContents(final int requesterId, final int shareId) {
        this.lastFailureReason = null;
        try {
            final Share share = this.getShareById(shareId);
            if (share == null) {
                this.lastFailureReason = "Share record not found.";
                return Collections.emptyList();
            }
            if (!share.isFolderShare()) {
                this.lastFailureReason = "Requested share is not a folder share.";
                return Collections.emptyList();
            }
            if (!this.validateAndAuthorizeShareAccess(requesterId, share, false, false)) {
                return Collections.emptyList();
            }
            if (!this.isSharedFolderStillValid(share)) {
                return Collections.emptyList();
            }
            final List<FolderShareItem> items = this.resolveActiveFolderShareItems(share);
            return (items != null) ? items : Collections.emptyList();
        } catch (final Exception e) {
            if (this.lastFailureReason == null) {
                this.lastFailureReason = e.getMessage();
            }
            return Collections.emptyList();
        }
    }

    public List<FolderShareItem> getPublicFolderShareContents(final int requesterId, final String token) {
        this.lastFailureReason = null;
        if (token == null || token.isBlank()) {
            this.lastFailureReason = "Share token cannot be null.";
            return Collections.emptyList();
        }
        try {
            final Share share = this.getPublicShareByToken(token);
            if (share == null) {
                this.lastFailureReason = "Public share not found for provided token.";
                return Collections.emptyList();
            }
            if (!share.isFolderShare()) {
                this.lastFailureReason = "Requested share is not a folder share.";
                return Collections.emptyList();
            }
            if (!this.validateAndAuthorizeShareAccess(requesterId, share, false, true)) {
                return Collections.emptyList();
            }
            if (!this.isSharedFolderStillValid(share)) {
                return Collections.emptyList();
            }
            final List<FolderShareItem> items = this.resolveActiveFolderShareItems(share);
            return (items != null) ? items : Collections.emptyList();
        } catch (final Exception e) {
            if (this.lastFailureReason == null) {
                this.lastFailureReason = e.getMessage();
            }
            return Collections.emptyList();
        }
    }

    public boolean downloadSharedFolderItem(final int requesterId, final int shareId, final int backupId,
            final Path destPath) throws Exception {
        return this.downloadSharedFolderItem(requesterId, shareId, backupId, destPath, true);
    }

    public boolean downloadSharedFolderItem(final int requesterId, final int shareId, final int backupId,
            final Path destPath, final boolean isDownload) throws Exception {
        this.lastFailureReason = null;
        if (destPath == null) {
            this.lastFailureReason = "Destination path cannot be null.";
            return false;
        }
        final Share share = this.getShareById(shareId);
        if (share == null) {
            this.lastFailureReason = "Share record not found.";
            return false;
        }
        if (!share.isFolderShare()) {
            this.lastFailureReason = "Share is not a folder share.";
            return false;
        }
        return this.validateAndAuthorizeShareAccess(requesterId, share, isDownload, false)
                && this.isSharedFolderStillValid(share)
                && this.verifyAndFetchFolderItemByBackupId(share, backupId, destPath);
    }

    public boolean downloadSharedFolderItem(final int requesterId, final int shareId, final String relativePath,
            final Path destPath) throws Exception {
        return this.downloadSharedFolderItem(requesterId, shareId, relativePath, destPath, true);
    }

    public boolean downloadSharedFolderItem(final int requesterId, final int shareId, final String relativePath,
            final Path destPath, final boolean isDownload) throws Exception {
        this.lastFailureReason = null;
        if (destPath == null) {
            this.lastFailureReason = "Destination path cannot be null.";
            return false;
        }
        final Share share = this.getShareById(shareId);
        if (share == null) {
            this.lastFailureReason = "Share record not found.";
            return false;
        }
        if (!share.isFolderShare()) {
            this.lastFailureReason = "Share is not a folder share.";
            return false;
        }
        return this.validateAndAuthorizeShareAccess(requesterId, share, isDownload, false)
                && this.isSharedFolderStillValid(share)
                && this.verifyAndFetchFolderItemByRelativePath(share, relativePath, destPath);
    }

    public boolean downloadPublicFolderItem(final String token, final int backupId, final Path destPath)
            throws Exception {
        return this.downloadPublicFolderItem(-1, token, backupId, destPath, false);
    }

    public boolean downloadPublicFolderItem(final int requesterId, final String token, final int backupId,
            final Path destPath, final boolean isDownload) throws Exception {
        this.lastFailureReason = null;
        if (isDownload && !this.isUserPremium(requesterId)) {
            this.lastFailureReason = "FREE_PLAN_LIMIT";
            throw new Exception("FREE_PLAN_LIMIT");
        }
        if (destPath == null) {
            this.lastFailureReason = "Destination path cannot be null.";
            return false;
        }
        if (token == null || token.isBlank()) {
            this.lastFailureReason = "Share token cannot be null.";
            return false;
        }
        final Share share = this.getPublicShareByToken(token);
        if (share == null) {
            this.lastFailureReason = "Public share not found for provided token.";
            return false;
        }
        if (!share.isFolderShare()) {
            this.lastFailureReason = "Share is not a folder share.";
            return false;
        }
        return this.validateAndAuthorizeShareAccess(requesterId, share, isDownload, true)
                && this.isSharedFolderStillValid(share)
                && this.verifyAndFetchFolderItemByBackupId(share, backupId, destPath);
    }

    public boolean downloadPublicFolderItem(final String token, final String relativePath, final Path destPath)
            throws Exception {
        return this.downloadPublicFolderItem(-1, token, relativePath, destPath, false);
    }

    public boolean downloadPublicFolderItem(final int requesterId, final String token, final String relativePath,
            final Path destPath, final boolean isDownload) throws Exception {
        this.lastFailureReason = null;
        if (isDownload && !this.isUserPremium(requesterId)) {
            this.lastFailureReason = "FREE_PLAN_LIMIT";
            throw new Exception("FREE_PLAN_LIMIT");
        }
        if (destPath == null) {
            this.lastFailureReason = "Destination path cannot be null.";
            return false;
        }
        if (token == null || token.isBlank()) {
            this.lastFailureReason = "Share token cannot be null.";
            return false;
        }
        final Share share = this.getPublicShareByToken(token);
        if (share == null) {
            this.lastFailureReason = "Public share not found for provided token.";
            return false;
        }
        if (!share.isFolderShare()) {
            this.lastFailureReason = "Share is not a folder share.";
            return false;
        }
        return this.validateAndAuthorizeShareAccess(requesterId, share, isDownload, true)
                && this.isSharedFolderStillValid(share)
                && this.verifyAndFetchFolderItemByRelativePath(share, relativePath, destPath);
    }

    public boolean downloadSharedFolder(final int requesterId, final int shareId, final Path destDirectory)
            throws Exception {
        return this.downloadSharedFolder(requesterId, shareId, destDirectory, true);
    }

    public boolean downloadSharedFolder(final int requesterId, final int shareId, final Path destDirectory,
            final boolean isDownload) throws Exception {
        this.lastFailureReason = null;
        if (destDirectory == null) {
            this.lastFailureReason = "Destination directory cannot be null.";
            return false;
        }
        final Share share = this.getShareById(shareId);
        if (share == null) {
            this.lastFailureReason = "Share record not found.";
            return false;
        }
        if (!share.isFolderShare()) {
            this.lastFailureReason = "Share is not a folder share.";
            return false;
        }
        return this.validateAndAuthorizeShareAccess(requesterId, share, isDownload, false)
                && this.isSharedFolderStillValid(share) && this.extractFolderContentsToDirectory(share, destDirectory);
    }

    public boolean downloadPublicFolder(final String token, final Path destDirectory) throws Exception {
        return this.downloadPublicFolder(-1, token, destDirectory, false);
    }

    public boolean downloadPublicFolder(final int requesterId, final String token, final Path destDirectory,
            final boolean isDownload) throws Exception {
        this.lastFailureReason = null;
        if (isDownload && !this.isUserPremium(requesterId)) {
            this.lastFailureReason = "FREE_PLAN_LIMIT";
            throw new Exception("FREE_PLAN_LIMIT");
        }
        if (destDirectory == null) {
            this.lastFailureReason = "Destination directory cannot be null.";
            return false;
        }
        if (token == null || token.isBlank()) {
            this.lastFailureReason = "Share token cannot be null.";
            return false;
        }
        final Share share = this.getPublicShareByToken(token);
        if (share == null) {
            this.lastFailureReason = "Public share not found for provided token.";
            return false;
        }
        if (!share.isFolderShare()) {
            this.lastFailureReason = "Share is not a folder share.";
            return false;
        }
        return this.validateAndAuthorizeShareAccess(requesterId, share, isDownload, true)
                && this.isSharedFolderStillValid(share) && this.extractFolderContentsToDirectory(share, destDirectory);
    }

    private boolean verifyAndFetchFolderItemByBackupId(final Share share, final int backupId, final Path destPath)
            throws Exception {
        if (backupId <= 0) {
            this.lastFailureReason = "Invalid backup ID.";
            return false;
        }
        final Backup requestedBackup = this.getBackupById(backupId);
        if (requestedBackup == null) {
            this.lastFailureReason = "Requested file backup not found.";
            return false;
        }
        if (share.getOwnerId() > 0 && requestedBackup.getUserId() != share.getOwnerId()) {
            this.lastFailureReason = "Unauthorized: Requested file does not belong to the share owner.";
            return false;
        }
        if (share.getFolderId() != null && share.getFolderId() > 0
                && requestedBackup.getFolderId() != share.getFolderId()) {
            this.lastFailureReason = "Unauthorized: Requested file is outside the shared repository folder.";
            return false;
        }
        final Path sharedRoot = normalizePathStrict(share.getSharedFolderPath());
        final Path fileOrig = normalizePathStrict(requestedBackup.getOriginalPath());
        if (sharedRoot == null || fileOrig == null || !isStrictDescendantPath(sharedRoot, fileOrig)) {
            this.lastFailureReason = "Unauthorized: Requested file is outside the shared folder.";
            return false;
        }
        if ("DELETED".equalsIgnoreCase(requestedBackup.getEventType())) {
            this.lastFailureReason = "Requested file version is deleted.";
            return false;
        }
        final List<FolderShareItem> activeItems = this.resolveActiveFolderShareItems(share);
        FolderShareItem matchedItem = null;
        for (final FolderShareItem item : activeItems) {
            if (item.getBackupId() == backupId || pathsMatch(normalizePathStrict(item.getOriginalPath()), fileOrig)) {
                matchedItem = item;
                break;
            }
        }
        if (matchedItem == null) {
            this.lastFailureReason = "Unauthorized: Requested file is no longer in the shared folder.";
            return false;
        }
        if (!this.isAuthorizedFolderItemSource(share, matchedItem, sharedRoot)) {
            this.lastFailureReason = "Unauthorized: Folder item source failed ownership or boundary verification.";
            return false;
        }
        final Share itemShareProxy = new Share(share.getId(), share.getOwnerId(), matchedItem.getBackupId(),
                share.getVisibility(), share.getRecipientId(), share.getPermissions(), share.getShareToken(),
                share.getCreatedAt(), share.getStatus());
        itemShareProxy.setBackupRemotePath(matchedItem.getRemotePath());
        itemShareProxy.setFileName(matchedItem.getFileName());
        itemShareProxy.setVersion(matchedItem.getVersion());
        itemShareProxy.setOwnerSupabaseId(share.getOwnerSupabaseId());
        itemShareProxy.setRecipientSupabaseId(share.getRecipientSupabaseId());
        itemShareProxy.setShareType(share.getShareType());
        itemShareProxy.setCloudShareId(share.getCloudShareId());
        return this.resolveAndFetchShareFile(itemShareProxy, destPath, matchedItem.getRelativePath());
    }

    private boolean verifyAndFetchFolderItemByRelativePath(final Share share, final String relativePath,
            final Path destPath) throws Exception {
        if (relativePath == null || relativePath.isBlank()) {
            this.lastFailureReason = "Relative file path cannot be empty.";
            return false;
        }
        final String trimmed = relativePath.trim();
        if (trimmed.startsWith("/") || trimmed.startsWith("\\") || trimmed.contains(":")
                || containsTraversalSegment(trimmed)) {
            this.lastFailureReason = "Unauthorized: Path traversal outside the shared folder is prohibited.";
            return false;
        }
        final Path sharedRoot = this.resolveEffectiveSharedRoot(share);
        if (sharedRoot == null) {
            this.lastFailureReason = "Shared folder path is invalid.";
            return false;
        }
        Path resolvedTarget;
        try {
            resolvedTarget = sharedRoot
                    .resolve(trimmed.replace('/', File.separatorChar).replace('\\', File.separatorChar))
                    .toAbsolutePath().normalize();
        } catch (final Exception e) {
            this.lastFailureReason = "Invalid relative path.";
            return false;
        }
        if (!isStrictDescendantPath(sharedRoot, resolvedTarget)) {
            this.lastFailureReason = "Unauthorized: Requested file is outside the shared folder.";
            return false;
        }
        final String normalizedRel = extractSafeRelativePath(sharedRoot, resolvedTarget);
        if (normalizedRel == null || normalizedRel.isEmpty()) {
            this.lastFailureReason = "Unauthorized: Requested path is outside the shared folder.";
            return false;
        }
        final List<FolderShareItem> activeItems = this.resolveActiveFolderShareItems(share);
        FolderShareItem matchedItem = null;
        for (final FolderShareItem item : activeItems) {
            if (normalizedRel.equals(item.getRelativePath())
                    || pathsMatch(normalizePathStrict(item.getOriginalPath()), resolvedTarget)) {
                matchedItem = item;
                break;
            }
        }
        if (matchedItem == null) {
            this.lastFailureReason = "Requested file was not found inside the shared folder.";
            return false;
        }
        if (!this.isAuthorizedFolderItemSource(share, matchedItem, sharedRoot)) {
            this.lastFailureReason = "Unauthorized: Folder item source failed ownership or boundary verification.";
            return false;
        }
        final Share itemShareProxy = new Share(share.getId(), share.getOwnerId(), matchedItem.getBackupId(),
                share.getVisibility(), share.getRecipientId(), share.getPermissions(), share.getShareToken(),
                share.getCreatedAt(), share.getStatus());
        itemShareProxy.setBackupRemotePath(matchedItem.getRemotePath());
        itemShareProxy.setFileName(matchedItem.getFileName());
        itemShareProxy.setVersion(matchedItem.getVersion());
        itemShareProxy.setOwnerSupabaseId(share.getOwnerSupabaseId());
        itemShareProxy.setRecipientSupabaseId(share.getRecipientSupabaseId());
        itemShareProxy.setShareType(share.getShareType());
        itemShareProxy.setCloudShareId(share.getCloudShareId());
        return this.resolveAndFetchShareFile(itemShareProxy, destPath, matchedItem.getRelativePath());
    }

    private boolean extractFolderContentsToDirectory(final Share share, final Path destDirectory) throws Exception {
        final Path normDestDir = destDirectory.toAbsolutePath().normalize();
        if (Files.exists(normDestDir, new LinkOption[0]) && Files.isRegularFile(normDestDir, new LinkOption[0])) {
            Files.deleteIfExists(normDestDir);
        }
        Files.createDirectories(normDestDir, (FileAttribute<?>[]) new FileAttribute[0]);
        final Path sharedRoot = this.resolveEffectiveSharedRoot(share);
        if (share.getOwnerId() > 0 && sharedRoot != null && Files.exists(sharedRoot, new LinkOption[0])
                && Files.isDirectory(sharedRoot, new LinkOption[0])) {
            try (final Stream<Path> walk = Files.walk(sharedRoot, 10, new FileVisitOption[0])) {
                walk.filter(x$0 -> Files.isDirectory(x$0, new LinkOption[0])).forEach(subDir -> {
                    final Path normSub = subDir.toAbsolutePath().normalize();
                    if (!normSub.equals(sharedRoot) && normSub.startsWith(sharedRoot)) {
                        final String rel2 = extractSafeRelativePath(sharedRoot, normSub);
                        if (rel2 != null && !rel2.isEmpty() && !containsTraversalSegment(rel2)) {
                            final Path targetSub = normDestDir.resolve(rel2.replace('/', File.separatorChar))
                                    .normalize();
                            if (targetSub.startsWith(normDestDir)) {
                                try {
                                    Files.createDirectories(targetSub, (FileAttribute<?>[]) new FileAttribute[0]);
                                } catch (final IOException ex2) {
                                }
                            }
                        }
                    }
                    return;
                });
            } catch (final Exception ex) {
            }
        }
        final List<FolderShareItem> items = this.resolveActiveFolderShareItems(share);
        for (final FolderShareItem item : items) {
            final String rel = item.getRelativePath();
            if (rel != null && !rel.isBlank()) {
                if (containsTraversalSegment(rel)) {
                    continue;
                }
                if (!this.isAuthorizedFolderItemSource(share, item, sharedRoot)) {
                    this.lastFailureReason = "Security violation: folder item source failed ownership or boundary verification.";
                    return false;
                }
                final Path itemDest = normDestDir.resolve(rel.replace('/', File.separatorChar)).toAbsolutePath()
                        .normalize();
                if (!itemDest.startsWith(normDestDir) || itemDest.equals(normDestDir)) {
                    this.lastFailureReason = "Security violation: target path escaped destination directory.";
                    return false;
                }
                if (itemDest.getParent() != null) {
                    Files.createDirectories(itemDest.getParent(), (FileAttribute<?>[]) new FileAttribute[0]);
                }
                final Share itemShareProxy = new Share(share.getId(), share.getOwnerId(), item.getBackupId(),
                        share.getVisibility(), share.getRecipientId(), share.getPermissions(), share.getShareToken(),
                        share.getCreatedAt(), share.getStatus());
                itemShareProxy.setBackupRemotePath(item.getRemotePath());
                itemShareProxy.setFileName(item.getFileName());
                itemShareProxy.setVersion(item.getVersion());
                itemShareProxy.setOwnerSupabaseId(share.getOwnerSupabaseId());
                itemShareProxy.setRecipientSupabaseId(share.getRecipientSupabaseId());
                itemShareProxy.setShareType(share.getShareType());
                itemShareProxy.setCloudShareId(share.getCloudShareId());
                if (!this.resolveAndFetchShareFile(itemShareProxy, itemDest, item.getRelativePath())) {
                    return false;
                }
                continue;
            }
        }
        return true;
    }

    private Path resolveEffectiveSharedRoot(final Share share) {
        if (share == null) {
            return null;
        }
        if (share.getOwnerId() <= 0) {
            return Paths.get(System.getProperty("java.io.tmpdir"), "falcon_virtual_cloud_share_root").toAbsolutePath()
                    .normalize();
        }
        return normalizePathStrict(share.getSharedFolderPath());
    }

    private boolean isSharedFolderStillValid(final Share share) throws SQLException {
        if (share == null || !share.isFolderShare()) {
            this.lastFailureReason = "Share is not a folder share.";
            return false;
        }
        if (share.getStatus() != null && !"ACTIVE".equalsIgnoreCase(share.getStatus())) {
            this.lastFailureReason = "Share has been revoked or is no longer active.";
            return false;
        }
        if (this.isShareExpired(share.getExpiresAt())) {
            this.lastFailureReason = "Share has expired.";
            return false;
        }
        final Path sharedRoot = this.resolveEffectiveSharedRoot(share);
        if (sharedRoot == null) {
            this.lastFailureReason = "Shared folder path is missing or invalid.";
            return false;
        }
        if (share.getOwnerId() > 0 && share.getFolderId() != null && share.getFolderId() > 0) {
            final Folder repoFolder = this.getFolderById(share.getFolderId());
            if (repoFolder == null || repoFolder.getUserId() != share.getOwnerId()) {
                this.lastFailureReason = "Shared folder has been removed by the owner.";
                return false;
            }
            final Path repoRoot = normalizePathStrict(repoFolder.getFolderPath());
            if (repoRoot == null || !isSameOrDescendantPath(repoRoot, sharedRoot)) {
                this.lastFailureReason = "Shared folder was moved or renamed outside the monitored repository.";
                return false;
            }
            if (Files.exists(repoRoot, new LinkOption[0]) && !Files.isDirectory(sharedRoot, new LinkOption[0])) {
                this.lastFailureReason = "Shared folder was moved, renamed, or deleted.";
                return false;
            }
        }
        return true;
    }

    public List<FolderShareItem> resolveActiveFolderShareItems(final Share share) {
        if (share == null || !share.isFolderShare()) {
            return Collections.emptyList();
        }
        final Path sharedRoot = this.resolveEffectiveSharedRoot(share);
        if (sharedRoot == null) {
            return Collections.emptyList();
        }
        try {
            if (!this.isSharedFolderStillValid(share)) {
                return Collections.emptyList();
            }
        } catch (final SQLException e) {
            return Collections.emptyList();
        }
        if (share.getOwnerId() > 0 && share.getFolderId() != null && share.getFolderId() > 0) {
            final List<FolderShareItem> dbItems = this.resolveFolderItemsFromDatabase(share.getOwnerId(),
                    share.getFolderId(), sharedRoot);
            if (!dbItems.isEmpty() || share.getFolderManifestJson() == null
                    || share.getFolderManifestJson().isBlank()) {
                return dbItems;
            }
        }
        return this.deserializeFolderManifest(share, share.getFolderManifestJson(), sharedRoot);
    }

    private List<Backup> getLatestNonDeletedBackupsUnderFolder(final int ownerId, final int folderId,
            final Path targetFolder) throws SQLException {
        final String sql = "SELECT * FROM backups WHERE user_id = ? AND folder_id = ? ORDER BY version DESC, id DESC";
        final Map<String, Backup> latestByCanonicalPath = new LinkedHashMap<String, Backup>();
        try (final Connection conn = DatabaseManager.getConnection();
                final PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, ownerId);
            pstmt.setInt(2, folderId);
            try (final ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    final Backup b = this.mapBackup(rs);
                    final Path orig = normalizePathStrict(b.getOriginalPath());
                    if (orig == null) {
                        continue;
                    }
                    final String key = orig.toString();
                    if (latestByCanonicalPath.containsKey(key)) {
                        continue;
                    }
                    latestByCanonicalPath.put(key, b);
                }
            }
        }
        final boolean checkDiskPresence = Files.exists(targetFolder, new LinkOption[0])
                && Files.isDirectory(targetFolder, new LinkOption[0]);
        final List<Backup> active = new ArrayList<Backup>();
        for (final Backup latest : latestByCanonicalPath.values()) {
            if ("DELETED".equalsIgnoreCase(latest.getEventType())) {
                continue;
            }
            final Path orig = normalizePathStrict(latest.getOriginalPath());
            if (orig == null) {
                continue;
            }
            if (!isStrictDescendantPath(targetFolder, orig)) {
                continue;
            }
            if (checkDiskPresence && latest.getRemotePath() == null && latest.getBackupPath() == null
                    && !Files.isRegularFile(orig, new LinkOption[0])) {
                continue;
            }
            active.add(latest);
        }
        return active;
    }

    private List<FolderShareItem> resolveFolderItemsFromDatabase(final int ownerId, final int folderId,
            final Path targetFolder) {
        final List<FolderShareItem> items = new ArrayList<FolderShareItem>();
        try {
            final List<Backup> activeBackups = this.getLatestNonDeletedBackupsUnderFolder(ownerId, folderId,
                    targetFolder);
            for (final Backup b : activeBackups) {
                if (!this.isShareable(b) && this.resolveLocalBackupFile(b) == null) {
                    continue;
                }
                final Path orig = normalizePathStrict(b.getOriginalPath());
                if (orig == null) {
                    continue;
                }
                if (!isStrictDescendantPath(targetFolder, orig)) {
                    continue;
                }
                final String relPath = extractSafeRelativePath(targetFolder, orig);
                if (relPath == null || relPath.isEmpty()) {
                    continue;
                }
                if (containsTraversalSegment(relPath)) {
                    continue;
                }
                final int lastSlash = relPath.lastIndexOf(47);
                final String relParent = (lastSlash > 0) ? relPath.substring(0, lastSlash) : "";
                items.add(new FolderShareItem(b.getId(), b.getFileName(), relPath, relParent, b.getVersion(),
                        b.getCreatedAt(), b.getRemotePath(), orig.toString()));
            }
            items.sort(Comparator.comparing(FolderShareItem::getRelativePath, String.CASE_INSENSITIVE_ORDER));
        } catch (final SQLException e) {
            FailureLog.exception("Sharing operation", e);
        }
        return items;
    }

    private int countSubfoldersInTarget(final Path targetFolder, final List<FolderShareItem> items) {
        final Set<String> subfolders = new LinkedHashSet<String>();
        for (final FolderShareItem item : items) {
            final String relParent = item.getRelativeParentPath();
            if (relParent != null && !relParent.isEmpty()) {
                final String[] parts = relParent.split("/");
                final StringBuilder acc = new StringBuilder();
                for (final String p : parts) {
                    if (!p.isEmpty()) {
                        if (acc.length() > 0) {
                            acc.append("/");
                        }
                        acc.append(p);
                        subfolders.add(acc.toString());
                    }
                }
            }
        }
        if (targetFolder != null && Files.exists(targetFolder, new LinkOption[0])
                && Files.isDirectory(targetFolder, new LinkOption[0])) {
            try (final Stream<Path> walk = Files.walk(targetFolder, 10, new FileVisitOption[0])) {
                walk.filter(x$0 -> Files.isDirectory(x$0, new LinkOption[0])).forEach(dir -> {
                    final Path normDir = dir.toAbsolutePath().normalize();
                    if (!normDir.equals(targetFolder) && normDir.startsWith(targetFolder)) {
                        final String rel = extractSafeRelativePath(targetFolder, normDir);
                        if (rel != null && !rel.isEmpty()) {
                            subfolders.add(rel);
                        }
                    }
                    return;
                });
            } catch (final Exception ex) {
            }
        }
        return subfolders.size();
    }

    private int countDirectOrNestedSubfolders(final String parentRel, final Set<String> allRelativeSubfolders) {
        if (parentRel == null || parentRel.isEmpty()) {
            return allRelativeSubfolders.size();
        }
        final String prefix = parentRel;
        int count = 0;
        for (final String s : allRelativeSubfolders) {
            if (s.startsWith(prefix)) {
                ++count;
            }
        }
        return count;
    }

    private Folder getFolderById(final int folderId) throws SQLException {
        final String sql = "SELECT id, user_id, folder_name, folder_path, created_at FROM folders WHERE id = ?";
        try (final Connection conn = DatabaseManager.getConnection();
                final PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, folderId);
            try (final ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    final Folder folder = new Folder(rs.getInt("id"), rs.getInt("user_id"), rs.getString("folder_name"),
                            rs.getString("folder_path"), rs.getString("created_at"));
                    if (rs != null) {
                        rs.close();
                    }
                    if (pstmt != null) {
                        pstmt.close();
                    }
                    if (conn != null) {
                        conn.close();
                    }
                    return folder;
                }
            }
        }
        return null;
    }

    private boolean hasActivePrivateFolderShare(final int ownerId, final int recipientId, final int folderId,
            final String sharedFolderPath) throws SQLException {
        final String sql = "SELECT id FROM shares WHERE user_id = ? AND recipient_id = ? AND folder_id = ? AND shared_folder_path = ? AND target_type = 'FOLDER' AND status = 'ACTIVE'";
        try (Connection conn = DatabaseManager.getConnection();
                PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, ownerId);
            pstmt.setInt(2, recipientId);
            pstmt.setInt(3, folderId);
            pstmt.setString(4, sharedFolderPath);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    public static Path normalizePathStrict(final String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return null;
        }
        try {
            return Paths.get(rawPath.trim(), new String[0]).toAbsolutePath().normalize();
        } catch (final Exception e) {
            return null;
        }
    }

    public static boolean containsTraversalSegment(final String pathStr) {
        if (pathStr == null) {
            return false;
        }
        final String unified = pathStr.replace('\\', '/');
        final String[] split;
        final String[] parts = split = unified.split("/");
        for (final String part : split) {
            if ("..".equals(part.trim())) {
                return true;
            }
        }
        return false;
    }

    public static boolean pathsMatch(final Path a, final Path b) {
        return a != null && b != null && a.toAbsolutePath().normalize().equals(b.toAbsolutePath().normalize());
    }

    public static boolean isSameOrDescendantPath(final Path root, final Path candidate) {
        if (root == null || candidate == null) {
            return false;
        }
        final Path normRoot = root.toAbsolutePath().normalize();
        final Path normCand = candidate.toAbsolutePath().normalize();
        return normCand.startsWith(normRoot);
    }

    public static boolean isStrictDescendantPath(final Path root, final Path candidate) {
        if (root == null || candidate == null) {
            return false;
        }
        final Path normRoot = root.toAbsolutePath().normalize();
        final Path normCand = candidate.toAbsolutePath().normalize();
        return normCand.startsWith(normRoot) && !normCand.equals(normRoot);
    }

    public static String extractSafeRelativePath(final Path root, final Path descendant) {
        if (root == null || descendant == null) {
            return null;
        }
        final Path normRoot = root.toAbsolutePath().normalize();
        final Path normDesc = descendant.toAbsolutePath().normalize();
        if (!normDesc.startsWith(normRoot)) {
            return null;
        }
        if (normDesc.equals(normRoot)) {
            return "";
        }
        final Path rel = normRoot.relativize(normDesc);
        final StringBuilder sb = new StringBuilder();
        for (int i = 0; i < rel.getNameCount(); ++i) {
            final String seg = rel.getName(i).toString();
            if ("..".equals(seg) || ".".equals(seg) || seg.isEmpty()) {
                return null;
            }
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(seg);
        }
        return sb.toString();
    }

    public String serializeFolderManifest(final List<FolderShareItem> items) {
        if (items == null || items.isEmpty()) {
            return "[]";
        }
        final StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < items.size(); ++i) {
            if (i > 0) {
                sb.append(",");
            }
            final FolderShareItem it = items.get(i);
            sb.append("{").append("\"backup_id\":").append(it.getBackupId()).append(",").append("\"file_name\":")
                    .append(this.escapeJson(it.getFileName())).append(",").append("\"relative_path\":")
                    .append(this.escapeJson(it.getRelativePath())).append(",").append("\"version\":")
                    .append(it.getVersion()).append(",").append("\"created_at\":")
                    .append(this.escapeJson(it.getCreatedAt())).append(",").append("\"remote_path\":")
                    .append(this.escapeJson(it.getRemotePath())).append(",").append("\"original_path\":")
                    .append(this.escapeJson(it.getOriginalPath())).append("}");
        }
        sb.append("]");
        return sb.toString();
    }

    private List<FolderShareItem> deserializeFolderManifest(final Share share, final String json,
            final Path sharedRoot) {
        final List<FolderShareItem> list = new ArrayList<FolderShareItem>();
        if (json == null || json.isBlank() || !json.trim().startsWith("[")) {
            return list;
        }
        final String content = json.trim();
        int end;
        for (int idx = 0; (idx = content.indexOf(123, idx)) != -1; idx = end + 1) {
            end = content.indexOf(125, idx);
            if (end == -1) {
                break;
            }
            final String obj = content.substring(idx, end + 1);
            final int backupId = SupabaseAuthService.extractJsonInt(obj, "backup_id", 0);
            final String fileName = SupabaseAuthService.extractJsonString(obj, "file_name");
            final String relPath = SupabaseAuthService.extractJsonString(obj, "relative_path");
            final int version = SupabaseAuthService.extractJsonInt(obj, "version", 1);
            final String createdAt = SupabaseAuthService.extractJsonString(obj, "created_at");
            final String remotePath = SupabaseAuthService.extractJsonString(obj, "remote_path");
            final String originalPath = SupabaseAuthService.extractJsonString(obj, "original_path");
            if (relPath != null && !relPath.isBlank()) {
                final String trimmedRel = relPath.trim();
                if (!trimmedRel.startsWith("/") && !trimmedRel.startsWith("\\") && !trimmedRel.contains(":")
                        && !containsTraversalSegment(trimmedRel)) {
                    final int lastSlash = trimmedRel.lastIndexOf(47);
                    final String relParent = (lastSlash > 0) ? trimmedRel.substring(0, lastSlash) : "";
                    final String resolvedOrig = (originalPath != null) ? originalPath
                            : ((sharedRoot != null)
                                    ? sharedRoot.resolve(trimmedRel.replace('/', File.separatorChar)).toString()
                                    : trimmedRel);
                    final FolderShareItem candidate = new FolderShareItem(backupId,
                            (fileName != null) ? fileName : trimmedRel, trimmedRel, relParent, version, createdAt,
                            remotePath, resolvedOrig);
                    if (this.isAuthorizedFolderItemSource(share, candidate, sharedRoot)) {
                        list.add(candidate);
                    }
                }
            }
        }
        return list;
    }

    private boolean isAuthorizedFolderItemSource(final Share share, final FolderShareItem item, final Path sharedRoot) {
        if (share == null || item == null || sharedRoot == null) {
            return false;
        }
        final String relPath = item.getRelativePath();
        if (relPath == null || relPath.isBlank() || relPath.startsWith("/") || relPath.startsWith("\\")
                || relPath.contains(":") || containsTraversalSegment(relPath)) {
            return false;
        }
        Path resolvedRel;
        try {
            resolvedRel = sharedRoot.resolve(relPath.replace('/', File.separatorChar).replace('\\', File.separatorChar))
                    .toAbsolutePath().normalize();
        } catch (final Exception e) {
            return false;
        }
        if (!isStrictDescendantPath(sharedRoot, resolvedRel)) {
            return false;
        }
        if (item.getOriginalPath() != null && !item.getOriginalPath().isBlank() && share.getOwnerId() > 0) {
            final Path orig = normalizePathStrict(item.getOriginalPath());
            if (orig == null || !isStrictDescendantPath(sharedRoot, orig)) {
                return false;
            }
        }
        try {
            if (item.getBackupId() > 0) {
                final Backup b = this.getBackupById(item.getBackupId());
                if (b == null) {
                    if (share.getOwnerId() > 0) {
                        return false;
                    }
                } else {
                    if (share.getOwnerId() > 0 && b.getUserId() != share.getOwnerId()) {
                        return false;
                    }
                    if (share.getFolderId() != null && share.getFolderId() > 0
                            && b.getFolderId() != share.getFolderId()) {
                        return false;
                    }
                    final Path bOrig = normalizePathStrict(b.getOriginalPath());
                    if (bOrig == null || !isStrictDescendantPath(sharedRoot, bOrig)) {
                        return false;
                    }
                    if ("DELETED".equalsIgnoreCase(b.getEventType())) {
                        return false;
                    }
                    if (item.getRemotePath() != null && !item.getRemotePath().isBlank() && b.getRemotePath() != null
                            && !b.getRemotePath().isBlank()
                            && !item.getRemotePath().trim().equals(b.getRemotePath().trim())) {
                        return false;
                    }
                }
            }
            if (item.getRemotePath() != null && !item.getRemotePath().isBlank()) {
                final String rp = item.getRemotePath().trim();
                if (rp.startsWith("/") || rp.startsWith("\\") || containsTraversalSegment(rp)) {
                    return false;
                }
                final Backup rb = this.getBackupByRemotePath(rp);
                if (rb != null) {
                    if (share.getOwnerId() > 0 && rb.getUserId() != share.getOwnerId()) {
                        return false;
                    }
                    if (share.getFolderId() != null && share.getFolderId() > 0
                            && rb.getFolderId() != share.getFolderId()) {
                        return false;
                    }
                    final Path rbOrig = normalizePathStrict(rb.getOriginalPath());
                    if (rbOrig == null || !isStrictDescendantPath(sharedRoot, rbOrig)) {
                        return false;
                    }
                    if ("DELETED".equalsIgnoreCase(rb.getEventType())) {
                        return false;
                    }
                } else if (share.getOwnerId() > 0) {
                    return false;
                }
                if (rp.startsWith("users/") && share.getOwnerId() > 0
                        && !rp.startsWith("users/" + share.getOwnerId())) {
                    return false;
                }
                if (share.getOwnerSupabaseId() != null && !share.getOwnerSupabaseId().isBlank()
                        && !rp.startsWith("users/")) {
                    final String expectedPrefix = share.getOwnerSupabaseId().trim();
                    final boolean matchesOwnerLocal = share.getOwnerId() > 0 && rp.startsWith("" + share.getOwnerId());
                    if (!rp.startsWith(expectedPrefix) && !matchesOwnerLocal) {
                        return false;
                    }
                }
            } else if (item.getBackupId() <= 0 && share.getOwnerId() > 0) {
                return false;
            }
        } catch (final SQLException e2) {
            return false;
        }
        return true;
    }

    public static void validateRelativePath(final String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            throw new IllegalArgumentException("Relative path cannot be null or blank");
        }
        final String trimmed = relativePath.trim();
        if (trimmed.startsWith("/") || trimmed.startsWith("\\")) {
            throw new IllegalArgumentException("Relative path cannot start with a slash or backslash: " + relativePath);
        }
        if (trimmed.endsWith("/") || trimmed.endsWith("\\")) {
            throw new IllegalArgumentException("Relative path cannot end with a slash or backslash: " + relativePath);
        }
        if (trimmed.contains("\\")) {
            throw new IllegalArgumentException("Relative path cannot contain backslashes: " + relativePath);
        }
        if (trimmed.contains(":")) {
            throw new IllegalArgumentException("Relative path cannot contain colons: " + relativePath);
        }
        if (trimmed.contains("//")) {
            throw new IllegalArgumentException("Relative path cannot contain consecutive slashes: " + relativePath);
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 32 || c == 127) {
                throw new IllegalArgumentException("Relative path contains control characters: " + relativePath);
            }
        }
        final String[] segments = trimmed.split("/");
        for (final String seg : segments) {
            if (".".equals(seg) || "..".equals(seg) || seg.isEmpty()) {
                throw new IllegalArgumentException(
                        "Relative path contains invalid segment ('" + seg + "'): " + relativePath);
            }
        }
    }

    public DownloadGrantInfo requestShareDownloadGrant(final String shareToken, final Long shareId,
            final String relativePath, final String accessToken) throws Exception {
        if (accessToken == null || accessToken.isBlank()) {
            throw new SecurityException("Authentication required: missing or blank access token for download grant.");
        }
        if (!this.supabaseStorageService.isConfigured()) {
            throw new IllegalStateException("Supabase storage is not configured.");
        }
        if ((shareToken == null || shareToken.isBlank()) && shareId == null) {
            throw new IllegalArgumentException(
                    "Cannot request download grant: either shareToken or shareId must be provided.");
        }
        if (relativePath != null && !relativePath.isBlank()) {
            validateRelativePath(relativePath);
        }

        final String url = this.supabaseStorageService.getSupabaseUrl() + "/rest/v1/rpc/request_share_download";
        final String jsonPayload = "{\"p_share_token\":"
                + this.escapeJson((shareToken != null && !shareToken.isBlank()) ? shareToken.trim() : null)
                + ",\"p_share_id\":" + (shareId != null ? shareId : "null")
                + ",\"p_relative_path\":"
                + this.escapeJson((relativePath != null && !relativePath.isBlank()) ? relativePath.trim() : null) + "}";

        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(30L))
                .header("apikey", this.supabaseStorageService.getSupabaseKey())
                .header("Authorization", "Bearer " + accessToken.trim())
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                .build();

        HttpResponse<String> res = this.guardedTransport.send(req, HttpResponse.BodyHandlers.ofString());

        if (res.statusCode() == 401 && this.authService != null && this.authService.refreshActiveSession()) {
            final String refreshed = SessionManager.getAccessToken();
            if (refreshed != null && !refreshed.isBlank()) {
                final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(30L))
                        .header("apikey", this.supabaseStorageService.getSupabaseKey())
                        .header("Authorization", "Bearer " + refreshed.trim())
                        .header("Content-Type", "application/json")
                        .header("Accept", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                        .build();
                res = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
            }
        }

        final int status = res.statusCode();
        final String body = res.body();

        if (status >= 200 && status < 300) {
            final String grantToken = SupabaseAuthService.extractJsonString(body, "grant_token");
            final String remotePath = SupabaseAuthService.extractJsonString(body, "remote_path");
            int expiresIn = SupabaseAuthService.extractJsonInt(body, "expires_in", 0);
            if (expiresIn <= 0) {
                expiresIn = SupabaseAuthService.extractJsonInt(body, "expires_in_seconds", 300);
            }
            if (grantToken == null || grantToken.isBlank() || remotePath == null || remotePath.isBlank()) {
                throw new IllegalStateException("Invalid grant response from server: " + body);
            }
            return new DownloadGrantInfo(grantToken, remotePath, expiresIn);
        }

        if (status == 401) {
            throw new SecurityException("HTTP 401: Unauthorized - invalid or expired session token");
        }
        if (status == 403 || status == 400) {
            String msg = SupabaseAuthService.extractJsonString(body, "message");
            if (msg == null || msg.isBlank()) {
                msg = SupabaseAuthService.extractJsonString(body, "error_description");
            }
            if (msg == null || msg.isBlank()) {
                msg = body;
            }
            if (body != null && (body.contains("PREMIUM_REQUIRED") || body.contains("FREE_PLAN_LIMIT"))) {
                this.lastFailureReason = "FREE_PLAN_LIMIT";
                throw new Exception("FREE_PLAN_LIMIT");
            }
            throw new SecurityException("Authorization denied: " + msg);
        }
        if (status == 404) {
            throw new IOException("Share or folder item not found: HTTP 404");
        }

        throw new IOException("Failed to request download grant: HTTP " + status + " - " + body);
    }

    public FinalizeGrantResult finalizeDownloadGrant(final String grantToken, final String accessToken) {
        if (grantToken == null || grantToken.isBlank()) {
            return new FinalizeGrantResult(false, "INVALID_ARGUMENT", "Grant token is null or blank");
        }
        if (!this.supabaseStorageService.isConfigured()) {
            return new FinalizeGrantResult(false, "NOT_CONFIGURED", "Supabase storage is not configured.");
        }

        final String url = this.supabaseStorageService.getSupabaseUrl() + "/rest/v1/rpc/finalize_download_grant";
        final String jsonPayload = "{\"p_grant_token\":" + this.escapeJson(grantToken.trim()) + "}";

        final String effectiveToken = (accessToken != null && !accessToken.isBlank())
                ? accessToken.trim()
                : SessionManager.getAccessToken();

        try {
            HttpRequest.Builder reqBuilder = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(30L))
                    .header("apikey", this.supabaseStorageService.getSupabaseKey())
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload));

            if (effectiveToken != null && !effectiveToken.isBlank()) {
                reqBuilder.header("Authorization", "Bearer " + effectiveToken.trim());
            }

            HttpRequest req = reqBuilder.build();

            HttpResponse<String> res = this.guardedTransport.send(req, HttpResponse.BodyHandlers.ofString());

            if (res.statusCode() == 401 && this.authService != null && this.authService.refreshActiveSession()) {
                final String refreshed = SessionManager.getAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    final HttpRequest retryReq = HttpRequest.newBuilder(URI.create(url))
                            .timeout(Duration.ofSeconds(30L))
                            .header("apikey", this.supabaseStorageService.getSupabaseKey())
                            .header("Authorization", "Bearer " + refreshed.trim())
                            .header("Content-Type", "application/json")
                            .header("Accept", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
                            .build();
                    res = this.guardedTransport.send(retryReq, HttpResponse.BodyHandlers.ofString());
                }
            }

            final int status = res.statusCode();
            final String body = res.body();

            if (status >= 200 && status < 300) {
                boolean success = false;
                String grantStatus = "UNKNOWN";
                String message = null;
                if (body != null && !body.isBlank()) {
                    grantStatus = SupabaseAuthService.extractJsonString(body, "status");
                    if (grantStatus == null)
                        grantStatus = "UNKNOWN";
                    message = SupabaseAuthService.extractJsonString(body, "message");
                    if (body.contains("\"success\":true") || body.contains("\"success\": true")) {
                        success = true;
                    }
                }
                return new FinalizeGrantResult(success, grantStatus, message);
            } else {
                System.err.println("[SHARE] Finalize grant returned HTTP " + status);
                return new FinalizeGrantResult(false, "HTTP_" + status, body);
            }
        } catch (Exception e) {
            FailureLog.exception("Sharing Finalize grant exception", e);
            return new FinalizeGrantResult(false, "TRANSPORT_ERROR", e.getMessage());
        }
    }

    public boolean resolveAndFetchShareFile(final Share share, final Path destPath) throws Exception {
        return this.resolveAndFetchShareFile(share, destPath, null);
    }

    public boolean resolveAndFetchShareFile(final Share share, final Path destPath, final String itemRelativePath)
            throws Exception {
        if (share == null) {
            this.lastFailureReason = "Share record cannot be null.";
            return false;
        }
        if (destPath == null) {
            this.lastFailureReason = "Destination path cannot be null.";
            return false;
        }

        final Backup backup = this.resolveBackupForShare(share);
        final boolean cloudShare = share.getCloudShareId() != null && share.getCloudShareId() > 0;
        final Path localFile = cloudShare ? null : this.resolveLocalBackupFile(share, backup);

        // 1. Local copy shortcut (Local-only shares or local owner cache)
        if (localFile != null && Files.isRegularFile(localFile, new LinkOption[0])) {
            if (share.getOwnerId() <= 0 || (backup != null && backup.getUserId() == share.getOwnerId())) {
                try {
                    if (destPath.getParent() != null) {
                        Files.createDirectories(destPath.getParent(), (FileAttribute<?>[]) new FileAttribute[0]);
                    }
                    Files.copy(localFile, destPath, StandardCopyOption.REPLACE_EXISTING);
                    return true;
                } catch (final IOException ioe) {
                    this.lastFailureReason = "Failed to write destination file: " + ioe.getMessage();
                    throw new IOException(this.lastFailureReason, ioe);
                }
            }
        }

        // If not available locally and has no cloud presence, fail gracefully
        boolean hasCloudTarget = (share.getCloudShareId() != null && share.getCloudShareId() > 0)
                || (share.getBackupRemotePath() != null && !share.getBackupRemotePath().isBlank())
                || (backup != null && backup.getRemotePath() != null && !backup.getRemotePath().isBlank());
        if (!hasCloudTarget) {
            this.lastFailureReason = "Shared file is not available locally or on remote storage.";
            return false;
        }

        // 2. Cloud Storage Download via Pass 32 Grant Lifecycle
        if (destPath.getParent() != null) {
            try {
                Files.createDirectories(destPath.getParent(), (FileAttribute<?>[]) new FileAttribute[0]);
            } catch (final IOException ioe) {
                this.lastFailureReason = "Failed to create destination directory: " + ioe.getMessage();
                throw new IOException(this.lastFailureReason, ioe);
            }
        }

        String accessToken = (this.authService != null) ? this.authService.getOrRefreshAccessToken()
                : SessionManager.getAccessToken();
        if (accessToken == null || accessToken.isBlank()) {
            this.lastFailureReason = "Authentication required: user must be signed in to access shared cloud files.";
            throw new SecurityException(this.lastFailureReason);
        }

        boolean isPublic = "PUBLIC".equalsIgnoreCase(share.getVisibility());
        String shareToken = isPublic ? share.getShareToken() : null;
        Long shareId = null;
        if (!isPublic) {
            if (share.getCloudShareId() != null && share.getCloudShareId() > 0) {
                shareId = Long.valueOf(share.getCloudShareId());
            } else {
                this.lastFailureReason = "Private cloud share cannot be downloaded: missing or invalid cloud share ID.";
                throw new IllegalStateException(this.lastFailureReason);
            }
        }

        String relPath = (itemRelativePath != null && !itemRelativePath.isBlank()) ? itemRelativePath.trim() : null;

        DownloadGrantInfo grantInfo = null;
        try {
            grantInfo = this.requestShareDownloadGrant(shareToken, shareId, relPath, accessToken);
        } catch (SecurityException se) {
            if (this.authService != null && this.authService.refreshActiveSession()) {
                final String refreshed = SessionManager.getAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    accessToken = refreshed;
                    grantInfo = this.requestShareDownloadGrant(shareToken, shareId, relPath, accessToken);
                } else {
                    this.lastFailureReason = se.getMessage();
                    throw se;
                }
            } else {
                this.lastFailureReason = se.getMessage();
                throw se;
            }
        }

        if (grantInfo == null || grantInfo.getGrantToken() == null || grantInfo.getRemotePath() == null) {
            this.lastFailureReason = "Failed to obtain download grant.";
            return false;
        }

        // Staging file: download to sibling temporary file
        String tempFileName = destPath.getFileName().toString() + ".tmp." + UUID.randomUUID().toString();
        Path tempFile = destPath.resolveSibling(tempFileName);

        SupabaseStorageService.StorageDownloadResult dlResult = null;
        boolean needsRestart = false;

        try {
            dlResult = this.supabaseStorageService.downloadFileDirectAuthenticated(grantInfo.getRemotePath(), tempFile,
                    accessToken);
            if (dlResult.getStatusCode() == 401) {
                needsRestart = true;
            }
        } catch (IOException ioe) {
            try {
                Files.deleteIfExists(tempFile);
            } catch (Exception ignore) {
            }
            try {
                this.finalizeDownloadGrant(grantInfo.getGrantToken(), accessToken);
            } catch (Exception ignore) {
            }
            this.lastFailureReason = "Storage download failed: " + ioe.getMessage();
            throw ioe;
        }

        if (needsRestart) {
            if (this.authService != null && this.authService.refreshActiveSession()) {
                final String refreshed = SessionManager.getAccessToken();
                if (refreshed != null && !refreshed.isBlank()) {
                    accessToken = refreshed;
                    try {
                        this.finalizeDownloadGrant(grantInfo.getGrantToken(), accessToken);
                    } catch (Exception ignore) {
                    }
                    grantInfo = this.requestShareDownloadGrant(shareToken, shareId, relPath, accessToken);
                    try {
                        dlResult = this.supabaseStorageService
                                .downloadFileDirectAuthenticated(grantInfo.getRemotePath(), tempFile, accessToken);
                    } catch (IOException ioe) {
                        try {
                            Files.deleteIfExists(tempFile);
                        } catch (Exception ignore) {
                        }
                        try {
                            this.finalizeDownloadGrant(grantInfo.getGrantToken(), accessToken);
                        } catch (Exception ignore) {
                        }
                        this.lastFailureReason = "Storage download failed: " + ioe.getMessage();
                        throw ioe;
                    }
                }
            }
        }

        if (dlResult == null || !dlResult.isSuccess()) {
            try {
                Files.deleteIfExists(tempFile);
            } catch (Exception ignore) {
            }
            try {
                this.finalizeDownloadGrant(grantInfo.getGrantToken(), accessToken);
            } catch (Exception ignore) {
            }
            String errMsg = (dlResult != null && dlResult.getErrorMessage() != null)
                    ? dlResult.getErrorMessage()
                    : "Download from storage failed";
            this.lastFailureReason = errMsg;
            return false;
        }

        // 3. Local Verification before promotion
        if (!Files.exists(tempFile, new LinkOption[0]) || !Files.isRegularFile(tempFile, new LinkOption[0])) {
            try {
                Files.deleteIfExists(tempFile);
            } catch (Exception ignore) {
            }
            try {
                this.finalizeDownloadGrant(grantInfo.getGrantToken(), accessToken);
            } catch (Exception ignore) {
            }
            this.lastFailureReason = "Verification failed: downloaded file does not exist or is not a regular file";
            throw new IOException(this.lastFailureReason);
        }

        long fileSize = Files.size(tempFile);
        if (fileSize == 0L) {
            try {
                Files.deleteIfExists(tempFile);
            } catch (Exception ignore) {
            }
            try {
                this.finalizeDownloadGrant(grantInfo.getGrantToken(), accessToken);
            } catch (Exception ignore) {
            }
            this.lastFailureReason = "Verification failed: downloaded file is 0 bytes";
            throw new IOException(this.lastFailureReason);
        }

        if (dlResult.getContentLength() != null && dlResult.getContentLength() > 0L) {
            if (fileSize != dlResult.getContentLength()) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (Exception ignore) {
                }
                try {
                    this.finalizeDownloadGrant(grantInfo.getGrantToken(), accessToken);
                } catch (Exception ignore) {
                }
                this.lastFailureReason = "Verification failed: downloaded file size (" + fileSize
                        + " bytes) does not match Content-Length (" + dlResult.getContentLength() + " bytes)";
                throw new IOException(this.lastFailureReason);
            }
        }

        // 4. Safe promotion to final destination (atomic with backup/restore)
        Path backupDest = null;
        if (Files.exists(destPath, new LinkOption[0])) {
            backupDest = destPath
                    .resolveSibling(destPath.getFileName().toString() + ".orig." + UUID.randomUUID().toString());
            try {
                Files.move(destPath, backupDest, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ex) {
                Files.move(destPath, backupDest, StandardCopyOption.REPLACE_EXISTING);
            }
        }

        try {
            try {
                Files.move(tempFile, destPath, StandardCopyOption.ATOMIC_MOVE);
            } catch (Exception ex) {
                Files.move(tempFile, destPath, StandardCopyOption.REPLACE_EXISTING);
            }
            if (backupDest != null) {
                try {
                    Files.deleteIfExists(backupDest);
                } catch (Exception ignore) {
                }
            }
        } catch (Exception moveEx) {
            try {
                Files.deleteIfExists(tempFile);
            } catch (Exception ignore) {
            }
            if (backupDest != null && Files.exists(backupDest, new LinkOption[0])) {
                try {
                    Files.move(backupDest, destPath, StandardCopyOption.REPLACE_EXISTING);
                } catch (Exception ignore) {
                }
            }
            try {
                this.finalizeDownloadGrant(grantInfo.getGrantToken(), accessToken);
            } catch (Exception ignore) {
            }
            this.lastFailureReason = "Failed to promote downloaded file to destination: " + moveEx.getMessage();
            throw new IOException(this.lastFailureReason, moveEx);
        }

        // 5. Finalize grant (Pass 32: success=true means grant consumed, retain
        // verified file even if GRANT_EXPIRED)
        FinalizeGrantResult finResult = this.finalizeDownloadGrant(grantInfo.getGrantToken(), accessToken);
        if (!finResult.isSuccess()) {
            System.out.println("[SHARE] Finalize grant did not succeed");
        }

        return true;
    }

    public List<Backup> getShareableBackups(final int userId) {
        final List<Backup> backups = new ArrayList<Backup>();
        final String sql = "\n\n\nSELECT id, user_id, folder_id, file_name, original_path,\n\n\n\n       backup_path, remote_path, event_type, version,\n\n\n\n       upload_status, created_at\n\n\n\nFROM backups\n\n\n\nWHERE user_id = ?\n\n\n\n  AND IFNULL(UPPER(TRIM(event_type)), '') != 'DELETED'\n\n\n\nORDER BY file_name, version\n\n\n\n";
        try (final Connection conn = DatabaseManager.getConnection();
                final PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, userId);
            try (final ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    final Backup b = this.mapBackup(rs);
                    if (this.isEligibleForShareListing(b)) {
                        backups.add(b);
                    }
                }
            }
        } catch (final SQLException e) {
            FailureLog.exception("Sharing Failed to load shareable backups", e);
        }
        return backups;
    }

    private boolean hasActivePrivateShare(final int ownerId, final int recipientId, final int backupId)
            throws SQLException {
        final String sql = "SELECT id FROM shares WHERE user_id = ? AND recipient_id = ? AND backup_id = ? AND status = 'ACTIVE'";
        try (Connection conn = DatabaseManager.getConnection();
                PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, ownerId);
            pstmt.setInt(2, recipientId);
            pstmt.setInt(3, backupId);
            try (ResultSet rs = pstmt.executeQuery()) {
                return rs.next();
            }
        }
    }

    private List<Share> queryShares(final String whereClause, final Object... params) {
        final List<Share> shares = new ArrayList<Share>();
        final String sql = "\n\n\nSELECT s.*,\n\n\n\n       COALESCE(b.file_name, s.file_name) AS resolved_file_name,\n\n\n\n       COALESCE(b.version, s.version) AS resolved_version,\n\n\n\n       COALESCE(owner.username, s.owner_username) AS resolved_owner_username,\n\n\n\n       COALESCE(recipient.username, s.recipient_username) AS resolved_recipient_username,\n\n\n\n       COALESCE(f.folder_path, sf.folder_path) AS folder_name,\n\n\n\n       sf.folder_name AS shared_repo_name\n\n\n\nFROM shares s\n\n\n\nLEFT JOIN backups b ON b.id = s.backup_id\n\n\n\nLEFT JOIN folders f ON b.folder_id = f.id\n\n\n\nLEFT JOIN folders sf ON s.folder_id = sf.id\n\n\n\nLEFT JOIN users owner ON owner.id = s.user_id\n\n\n\nLEFT JOIN users recipient ON recipient.id = s.recipient_id\n\n\n\n "
                + whereClause;
        try (final Connection conn = DatabaseManager.getConnection();
                final PreparedStatement pstmt = conn.prepareStatement(sql)) {
            for (int i = 0; i < params.length; ++i) {
                if (params[i] instanceof Integer) {
                    pstmt.setInt(i + 1, (int) params[i]);
                } else if (params[i] instanceof final String s) {
                    pstmt.setString(i + 1, s);
                }
            }
            try (final ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    final Share share = new Share(rs.getInt("id"), rs.getInt("user_id"), rs.getInt("backup_id"),
                            rs.getString("visibility"),
                            (rs.getObject("recipient_id") != null) ? Integer.valueOf(rs.getInt("recipient_id")) : null,
                            rs.getString("permissions"), rs.getString("share_token"), rs.getString("created_at"),
                            rs.getString("status"));
                    share.setFileName(rs.getString("resolved_file_name"));
                    share.setVersion(rs.getInt("resolved_version"));
                    share.setOwnerUsername(rs.getString("resolved_owner_username"));
                    share.setRecipientUsername(rs.getString("resolved_recipient_username"));
                    share.setFolderName(rs.getString("folder_name"));
                    try {
                        share.setCloudShareId(
                                (rs.getObject("cloud_share_id") != null) ? Integer.valueOf(rs.getInt("cloud_share_id"))
                                        : null);
                        share.setOwnerSupabaseId(rs.getString("owner_supabase_id"));
                        share.setRecipientSupabaseId(rs.getString("recipient_supabase_id"));
                        share.setBackupRemotePath(rs.getString("backup_remote_path"));
                        share.setShareType(rs.getString("share_type"));
                        share.setExpiresAt(rs.getString("expires_at"));
                    } catch (final SQLException ex) {
                    }
                    try {
                        final String targetType = rs.getString("target_type");
                        share.setTargetType((targetType != null) ? targetType : "FILE");
                        share.setFolderId(
                                (rs.getObject("folder_id") != null) ? Integer.valueOf(rs.getInt("folder_id")) : null);
                        share.setSharedFolderPath(rs.getString("shared_folder_path"));
                        share.setFolderManifestJson(rs.getString("folder_manifest_json"));
                    } catch (final SQLException ex2) {
                    }
                    shares.add(share);
                }
            }
        } catch (final SQLException e) {
            FailureLog.exception("Sharing operation", e);
        }
        for (final Share share2 : shares) {
            if (share2.isFolderShare()) {
                final List<FolderShareItem> items = this.resolveActiveFolderShareItems(share2);
                share2.setFolderFileCount(items.size());
                final Path sharedRoot = normalizePathStrict(share2.getSharedFolderPath());
                share2.setFolderSubfolderCount(this.countSubfoldersInTarget(sharedRoot, items));
                if (share2.getFolderName() != null || share2.getSharedFolderPath() == null) {
                    continue;
                }
                share2.setFolderName(share2.getSharedFolderPath());
            }
        }
        return shares;
    }

    private boolean isShareable(final Backup backup) {
        if (backup == null) {
            return false;
        }
        if ("DELETED".equalsIgnoreCase(safeTrim(backup.getEventType()))) {
            return false;
        }
        final String status = safeTrim(backup.getUploadStatus());
        final String remote = backup.getRemotePath();
        return status != null && "UPLOADED".equalsIgnoreCase(status) && remote != null && !remote.isBlank();
    }

    public boolean isEligibleForShareListing(final Backup backup) {
        return backup != null && !"DELETED".equalsIgnoreCase(safeTrim(backup.getEventType()))
                && (this.isShareable(backup) || this.resolveLocalBackupFile(backup) != null);
    }

    private static String safeTrim(final String value) {
        return (value == null) ? null : value.trim();
    }

    private Backup resolveBackupForShare(final Share share) throws SQLException {
        if (share == null) {
            return null;
        }
        if (share.getBackupId() > 0) {
            final Backup b = this.getBackupById(share.getBackupId());
            if (b != null) {
                return b;
            }
        }
        if (share.getBackupRemotePath() != null && !share.getBackupRemotePath().isBlank()) {
            return this.getBackupByRemotePath(share.getBackupRemotePath().trim());
        }
        return null;
    }

    private Backup getBackupById(final int backupId) throws SQLException {
        final String sql = "SELECT * FROM backups WHERE id = ?";
        try (final Connection conn = DatabaseManager.getConnection();
                final PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setInt(1, backupId);
            try (final ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    final Backup mapBackup = this.mapBackup(rs);
                    if (rs != null) {
                        rs.close();
                    }
                    if (pstmt != null) {
                        pstmt.close();
                    }
                    if (conn != null) {
                        conn.close();
                    }
                    return mapBackup;
                }
            }
        }
        return null;
    }

    private Backup getBackupByRemotePath(final String remotePath) throws SQLException {
        if (remotePath == null || remotePath.isBlank()) {
            return null;
        }
        final String sql = "SELECT * FROM backups WHERE remote_path = ? ORDER BY id DESC LIMIT 1";
        try (final Connection conn = DatabaseManager.getConnection();
                final PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, remotePath);
            try (final ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    final Backup mapBackup = this.mapBackup(rs);
                    if (rs != null) {
                        rs.close();
                    }
                    if (pstmt != null) {
                        pstmt.close();
                    }
                    if (conn != null) {
                        conn.close();
                    }
                    return mapBackup;
                }
            }
        }
        return null;
    }

    private void updateBackupUploadInfo(final int backupId, final String remotePath, final String uploadStatus)
            throws SQLException {
        final String sql = "UPDATE backups SET remote_path = ?, upload_status = ? WHERE id = ?";
        try (final Connection conn = DatabaseManager.getConnection();
                final PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, remotePath);
            pstmt.setString(2, uploadStatus);
            pstmt.setInt(3, backupId);
            pstmt.executeUpdate();
        }
    }

    private Backup mapBackup(final ResultSet rs) throws SQLException {
        return new Backup(rs.getInt("id"), rs.getInt("user_id"), rs.getInt("folder_id"), rs.getString("file_name"),
                rs.getString("original_path"), rs.getString("backup_path"), rs.getString("remote_path"),
                rs.getString("event_type"), rs.getInt("version"), rs.getString("upload_status"),
                rs.getString("created_at"));
    }

    private String escapeJson(final String s) {
        if (s == null) {
            return "null";
        }
        final StringBuilder sb = new StringBuilder("\"");
        for (int i = 0; i < s.length(); ++i) {
            final char c = s.charAt(i);
            if (c == '\"') {
                sb.append("\\\"");
            } else if (c == '\\') {
                sb.append("\\\\");
            } else if (c == '\b') {
                sb.append("\\b");
            } else if (c == '\f') {
                sb.append("\\f");
            } else if (c == '\n') {
                sb.append("\\n");
            } else if (c == '\r') {
                sb.append("\\r");
            } else if (c == '\t') {
                sb.append("\\t");
            } else if (c < ' ') {
                sb.append(String.format("\\u%04x", (int) c));
            } else {
                sb.append(c);
            }
        }
        sb.append("\"");
        return sb.toString();
    }

    static {
        TIMESTAMP_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    }

    public static class RecipientIdentity {
        private final String recipientId;
        private final String recipientUsername;

        public RecipientIdentity(final String recipientId, final String recipientUsername) {
            this.recipientId = recipientId;
            this.recipientUsername = recipientUsername;
        }

        public String getRecipientId() {
            return this.recipientId;
        }

        public String getRecipientUsername() {
            return this.recipientUsername;
        }
    }

    public static class RecipientLookupResult {
        private final Status status;
        private final String confirmedUsername;
        private final String errorMessage;

        private RecipientLookupResult(final Status status, final String confirmedUsername, final String errorMessage) {
            this.status = status;
            this.confirmedUsername = confirmedUsername;
            this.errorMessage = errorMessage;
        }

        public static RecipientLookupResult empty() {
            return new RecipientLookupResult(Status.EMPTY, null, null);
        }

        public static RecipientLookupResult found(final String username) {
            return new RecipientLookupResult(Status.FOUND, username, null);
        }

        public static RecipientLookupResult notFound() {
            return new RecipientLookupResult(Status.NOT_FOUND, null, null);
        }

        public static RecipientLookupResult error() {
            return new RecipientLookupResult(Status.ERROR, null, null);
        }

        public static RecipientLookupResult error(final String message) {
            return new RecipientLookupResult(Status.ERROR, null, message);
        }

        public Status getStatus() {
            return this.status;
        }

        public String getConfirmedUsername() {
            return this.confirmedUsername;
        }

        public String getErrorMessage() {
            return this.errorMessage;
        }

        public boolean isFound() {
            return this.status == Status.FOUND;
        }

        public enum Status {
            EMPTY,
            FOUND,
            NOT_FOUND,
            ERROR;
        }
    }

    public static class DownloadGrantInfo {
        private final String grantToken;
        private final String remotePath;
        private final int expiresInSeconds;

        public DownloadGrantInfo(String grantToken, String remotePath, int expiresInSeconds) {
            this.grantToken = grantToken;
            this.remotePath = remotePath;
            this.expiresInSeconds = expiresInSeconds;
        }

        public String getGrantToken() {
            return this.grantToken;
        }

        public String getRemotePath() {
            return this.remotePath;
        }

        public int getExpiresInSeconds() {
            return this.expiresInSeconds;
        }
    }

    public static class FinalizeGrantResult {
        private final boolean success;
        private final String status;
        private final String message;

        public FinalizeGrantResult(boolean success, String status, String message) {
            this.success = success;
            this.status = status;
            this.message = message;
        }

        public boolean isSuccess() {
            return this.success;
        }

        public String getStatus() {
            return this.status;
        }

        public String getMessage() {
            return this.message;
        }
    }

    public static class ShareRecord {
        public int id;
        public String ownerSupabaseId;
        public String recipientSupabaseId;
        public String backupRemotePath;
        public String fileName;
        public int version;
        public String visibility;
        public String permissions;
        public String status;
        public String createdAt;
        public String expiresAt;
        public String targetType;
        public String sharedFolderPath;
        public String shareToken;
    }

    public static class FolderShareItem {
        private final int backupId;
        private final String fileName;
        private final String relativePath;
        private final String relativeParentPath;
        private final int version;
        private final String createdAt;
        private final String remotePath;
        private final String originalPath;

        public FolderShareItem(final int backupId, final String fileName, final String relativePath,
                final String relativeParentPath, final int version, final String createdAt, final String remotePath,
                final String originalPath) {
            this.backupId = backupId;
            this.fileName = fileName;
            this.relativePath = relativePath;
            this.relativeParentPath = relativeParentPath;
            this.version = version;
            this.createdAt = createdAt;
            this.remotePath = remotePath;
            this.originalPath = originalPath;
        }

        public int getBackupId() {
            return this.backupId;
        }

        public String getFileName() {
            return this.fileName;
        }

        public String getRelativePath() {
            return this.relativePath;
        }

        public String getRelativeParentPath() {
            return this.relativeParentPath;
        }

        public String getParentSubfolder() {
            return this.relativeParentPath;
        }

        public int getVersion() {
            return this.version;
        }

        public String getCreatedAt() {
            return this.createdAt;
        }

        public String getRemotePath() {
            return this.remotePath;
        }

        public String getOriginalPath() {
            return this.originalPath;
        }
    }

    public static class ShareableFolderTarget {
        private final int folderId;
        private final String folderName;
        private final String relativePathInRepo;
        private final String canonicalPath;
        private final String repoRootName;
        private final int fileCount;
        private final int subfolderCount;

        public ShareableFolderTarget(final int folderId, final String folderName, final String relativePathInRepo,
                final String canonicalPath, final String repoRootName, final int fileCount, final int subfolderCount) {
            this.folderId = folderId;
            this.folderName = folderName;
            this.relativePathInRepo = ((relativePathInRepo != null) ? relativePathInRepo : "");
            this.canonicalPath = canonicalPath;
            this.repoRootName = repoRootName;
            this.fileCount = fileCount;
            this.subfolderCount = subfolderCount;
        }

        public int getFolderId() {
            return this.folderId;
        }

        public String getFolderName() {
            return this.folderName;
        }

        public String getRelativePathInRepo() {
            return this.relativePathInRepo;
        }

        public String getSubfolderRelativePath() {
            return this.relativePathInRepo;
        }

        public String getCanonicalPath() {
            return this.canonicalPath;
        }

        public String getAbsolutePath() {
            return this.canonicalPath;
        }

        public String getRepoRootName() {
            return this.repoRootName;
        }

        public int getFileCount() {
            return this.fileCount;
        }

        public int getSubfolderCount() {
            return this.subfolderCount;
        }

        public boolean isRepositoryRoot() {
            return this.relativePathInRepo == null || this.relativePathInRepo.isEmpty();
        }

        public boolean isRootFolder() {
            return this.isRepositoryRoot();
        }

        public String getDisplayPathContext() {
            if (this.isRepositoryRoot()) {
                return this.repoRootName + " (Root)";
            }
            return this.repoRootName + " / " + this.relativePathInRepo;
        }

        public String getDisplayPath() {
            return this.getDisplayPathContext();
        }
    }
}
