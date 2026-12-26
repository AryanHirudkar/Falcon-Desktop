package com.falcon.models;

import java.util.List;

public class Snapshot {

    public static final String SCOPE_FOLDER = "FOLDER";
    public static final String SCOPE_FILE = "FILE";

    public static final String STATUS_LOCAL = "LOCAL";
    public static final String STATUS_SYNCED = "SYNCED";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_FAILED = "FAILED";

    private int id;
    private int userId;
    private int folderId;
    private String name;
    private String description;
    private String createdAt;
    private String scope = SCOPE_FOLDER;
    private String targetPath;
    private String status = STATUS_LOCAL;
    private int totalFiles = 0;
    private long totalBytes = 0L;

    private List<Backup> files; // lazily populated legacy backups
    private List<SnapshotItem> items; // independent snapshot items

    public Snapshot() {}

    public Snapshot(int userId, int folderId, String name, String description, String createdAt) {
        this.userId = userId;
        this.folderId = folderId;
        this.name = name;
        this.description = description;
        this.createdAt = createdAt;
    }

    public Snapshot(int id, int userId, int folderId, String name, String description, String createdAt) {
        this.id = id;
        this.userId = userId;
        this.folderId = folderId;
        this.name = name;
        this.description = description;
        this.createdAt = createdAt;
    }

    public Snapshot(int id, int userId, int folderId, String name, String description, String createdAt,
                    String scope, String targetPath, String status, int totalFiles, long totalBytes) {
        this.id = id;
        this.userId = userId;
        this.folderId = folderId;
        this.name = name;
        this.description = description;
        this.createdAt = createdAt;
        this.scope = scope != null && !scope.isBlank() ? scope : SCOPE_FOLDER;
        this.targetPath = targetPath;
        this.status = status != null && !status.isBlank() ? status : STATUS_LOCAL;
        this.totalFiles = totalFiles;
        this.totalBytes = totalBytes;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getUserId() {
        return userId;
    }

    public void setUserId(int userId) {
        this.userId = userId;
    }

    public int getFolderId() {
        return folderId;
    }

    public void setFolderId(int folderId) {
        this.folderId = folderId;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(String createdAt) {
        this.createdAt = createdAt;
    }

    public String getScope() {
        return scope != null ? scope : SCOPE_FOLDER;
    }

    public void setScope(String scope) {
        this.scope = scope != null ? scope : SCOPE_FOLDER;
    }

    public boolean isFileScope() {
        return SCOPE_FILE.equalsIgnoreCase(scope);
    }

    public boolean isFolderScope() {
        return SCOPE_FOLDER.equalsIgnoreCase(scope);
    }

    public String getTargetPath() {
        return targetPath;
    }

    public void setTargetPath(String targetPath) {
        this.targetPath = targetPath;
    }

    public String getStatus() {
        return status != null ? status : STATUS_LOCAL;
    }

    public void setStatus(String status) {
        this.status = status != null ? status : STATUS_LOCAL;
    }

    public int getTotalFiles() {
        return totalFiles;
    }

    public void setTotalFiles(int totalFiles) {
        this.totalFiles = totalFiles;
    }

    public long getTotalBytes() {
        return totalBytes;
    }

    public void setTotalBytes(long totalBytes) {
        this.totalBytes = totalBytes;
    }

    public List<Backup> getFiles() {
        return files;
    }

    public void setFiles(List<Backup> files) {
        this.files = files;
    }

    public List<SnapshotItem> getItems() {
        return items;
    }

    public void setItems(List<SnapshotItem> items) {
        this.items = items;
    }
}
