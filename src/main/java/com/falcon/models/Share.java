package com.falcon.models;

public class Share {
    private int id;
    private int ownerId;
    private int backupId;
    private String visibility;
    private Integer recipientId;
    private String permissions;
    private String shareToken;
    private String createdAt;
    private String status;

    private String fileName;
    private int version;
    private String ownerUsername;
    private String recipientUsername;
    private String folderName;

    private Integer cloudShareId;
    private String ownerSupabaseId;
    private String recipientSupabaseId;
    private String backupRemotePath;
    private String shareType = "LOCAL";

    private String targetType = "FILE";
    private Integer folderId;
    private String sharedFolderPath;
    private String folderManifestJson;
    private int folderFileCount;
    private int folderSubfolderCount;

    public Share(int id, int ownerId, int backupId, String visibility, Integer recipientId, 
                 String permissions, String shareToken, String createdAt, String status) {
        this.id = id;
        this.ownerId = ownerId;
        this.backupId = backupId;
        this.visibility = visibility;
        this.recipientId = recipientId;
        this.permissions = permissions;
        this.shareToken = shareToken;
        this.createdAt = createdAt;
        this.status = status;
    }

    public int getId() { return id; }
    public int getOwnerId() { return ownerId; }
    public int getBackupId() { return backupId; }
    public String getVisibility() { return visibility; }
    public Integer getRecipientId() { return recipientId; }
    public String getPermissions() { return permissions; }
    public String getShareToken() { return shareToken; }
    public String getCreatedAt() { return createdAt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }

    public String getFileName() { return fileName; }
    public void setFileName(String fileName) { this.fileName = fileName; }

    public int getVersion() { return version; }
    public void setVersion(int version) { this.version = version; }

    public String getOwnerUsername() { return ownerUsername; }
    public void setOwnerUsername(String ownerUsername) { this.ownerUsername = ownerUsername; }

    public String getRecipientUsername() { return recipientUsername; }
    public void setRecipientUsername(String recipientUsername) { this.recipientUsername = recipientUsername; }

    public String getFolderName() { return folderName; }
    public void setFolderName(String folderName) { this.folderName = folderName; }

    public Integer getCloudShareId() { return cloudShareId; }
    public void setCloudShareId(Integer cloudShareId) { this.cloudShareId = cloudShareId; }

    public String getOwnerSupabaseId() { return ownerSupabaseId; }
    public void setOwnerSupabaseId(String ownerSupabaseId) { this.ownerSupabaseId = ownerSupabaseId; }

    public String getRecipientSupabaseId() { return recipientSupabaseId; }
    public void setRecipientSupabaseId(String recipientSupabaseId) { this.recipientSupabaseId = recipientSupabaseId; }

    public String getBackupRemotePath() { return backupRemotePath; }
    public void setBackupRemotePath(String backupRemotePath) { this.backupRemotePath = backupRemotePath; }

    public String getShareType() { return shareType; }
    public void setShareType(String shareType) { this.shareType = shareType; }

    private String expiresAt;
    public String getExpiresAt() { return expiresAt; }
    public void setExpiresAt(String expiresAt) { this.expiresAt = expiresAt; }

    public boolean isExpired() {
        if (expiresAt == null || expiresAt.isBlank()) return false;
        try {
            java.time.Instant expiryInstant;
            if (expiresAt.contains("T")) {
                expiryInstant = java.time.Instant.parse(expiresAt.endsWith("Z") ? expiresAt : expiresAt + "Z");
            } else {
                expiryInstant = java.time.LocalDateTime.parse(expiresAt, java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))
                    .atZone(java.time.ZoneId.systemDefault()).toInstant();
            }
            return java.time.Instant.now().isAfter(expiryInstant);
        } catch (Exception e) {
            return false;
        }
    }

    public String getTargetType() { return targetType != null ? targetType : "FILE"; }
    public void setTargetType(String targetType) { this.targetType = (targetType != null && !targetType.isBlank()) ? targetType.toUpperCase() : "FILE"; }

    public boolean isFolderShare() {
        return "FOLDER".equalsIgnoreCase(getTargetType());
    }

    public Integer getFolderId() { return folderId; }
    public void setFolderId(Integer folderId) { this.folderId = folderId; }

    public String getSharedFolderPath() { return sharedFolderPath; }
    public void setSharedFolderPath(String sharedFolderPath) { this.sharedFolderPath = sharedFolderPath; }

    public String getFolderManifestJson() { return folderManifestJson; }
    public void setFolderManifestJson(String folderManifestJson) { this.folderManifestJson = folderManifestJson; }

    public int getFolderFileCount() { return folderFileCount; }
    public void setFolderFileCount(int folderFileCount) { this.folderFileCount = folderFileCount; }

    public int getFolderSubfolderCount() { return folderSubfolderCount; }
    public void setFolderSubfolderCount(int folderSubfolderCount) { this.folderSubfolderCount = folderSubfolderCount; }
}
