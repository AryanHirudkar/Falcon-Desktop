package com.falcon.models;

public class Backup {

    private int id;
    private int userId;
    private int folderId;
    private String fileName;
    private String originalPath;
    private String backupPath;
    private String remotePath;
    private String eventType;
    private int version;
    private String uploadStatus;
    private String createdAt;
    private String label;
    private String note;
    private boolean pinned;
    private boolean active;

    public Backup(int userId, int folderId, String fileName, String originalPath,
                  String backupPath, String remotePath, String eventType, int version,
                  String uploadStatus, String createdAt) {
        this.userId = userId;
        this.folderId = folderId;
        this.fileName = fileName;
        this.originalPath = originalPath;
        this.backupPath = backupPath;
        this.remotePath = remotePath;
        this.eventType = eventType;
        this.version = version;
        this.uploadStatus = uploadStatus;
        this.createdAt = createdAt;
    }

    public Backup(int id, int userId, int folderId, String fileName, String originalPath,
                  String backupPath, String remotePath, String eventType, int version,
                  String uploadStatus, String createdAt) {
        this.id = id;
        this.userId = userId;
        this.folderId = folderId;
        this.fileName = fileName;
        this.originalPath = originalPath;
        this.backupPath = backupPath;
        this.remotePath = remotePath;
        this.eventType = eventType;
        this.version = version;
        this.uploadStatus = uploadStatus;
        this.createdAt = createdAt;
    }

    public int getId() {
        return id;
    }

    public int getUserId() {
        return userId;
    }

    public int getFolderId() {
        return folderId;
    }

    public String getFileName() {
        return fileName;
    }

    public String getOriginalPath() {
        return originalPath;
    }

    public String getBackupPath() {
        return backupPath;
    }

    public void setBackupPath(String backupPath) {
        this.backupPath = backupPath;
    }

    public String getRemotePath() {
        return remotePath;
    }

    public String getEventType() {
        return eventType;
    }

    public int getVersion() {
        return version;
    }

    public String getUploadStatus() {
        return uploadStatus;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    public String getLabel() {
        return label;
    }

    public void setLabel(String label) {
        this.label = label;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public boolean isPinned() {
        return pinned;
    }

    public void setPinned(boolean pinned) {
        this.pinned = pinned;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }
}
