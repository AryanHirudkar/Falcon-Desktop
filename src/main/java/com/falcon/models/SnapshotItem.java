package com.falcon.models;

public class SnapshotItem {

    private int id;
    private int snapshotId;
    private String relativePath;
    private String originalPath;
    private long fileSize;
    private String contentHash;
    private String storagePath;
    private String remotePath;
    private boolean directory;
    private String createdAt;

    public SnapshotItem() {}

    public SnapshotItem(int snapshotId, String relativePath, String originalPath,
                        long fileSize, String contentHash, String storagePath,
                        String remotePath, boolean directory, String createdAt) {
        this.snapshotId = snapshotId;
        this.relativePath = relativePath;
        this.originalPath = originalPath;
        this.fileSize = fileSize;
        this.contentHash = contentHash;
        this.storagePath = storagePath;
        this.remotePath = remotePath;
        this.directory = directory;
        this.createdAt = createdAt;
    }

    public SnapshotItem(int id, int snapshotId, String relativePath, String originalPath,
                        long fileSize, String contentHash, String storagePath,
                        String remotePath, boolean directory, String createdAt) {
        this.id = id;
        this.snapshotId = snapshotId;
        this.relativePath = relativePath;
        this.originalPath = originalPath;
        this.fileSize = fileSize;
        this.contentHash = contentHash;
        this.storagePath = storagePath;
        this.remotePath = remotePath;
        this.directory = directory;
        this.createdAt = createdAt;
    }

    public int getId() {
        return id;
    }

    public void setId(int id) {
        this.id = id;
    }

    public int getSnapshotId() {
        return snapshotId;
    }

    public void setSnapshotId(int snapshotId) {
        this.snapshotId = snapshotId;
    }

    public String getRelativePath() {
        return relativePath;
    }

    public void setRelativePath(String relativePath) {
        this.relativePath = relativePath;
    }

    public String getOriginalPath() {
        return originalPath;
    }

    public void setOriginalPath(String originalPath) {
        this.originalPath = originalPath;
    }

    public long getFileSize() {
        return fileSize;
    }

    public void setFileSize(long fileSize) {
        this.fileSize = fileSize;
    }

    public String getContentHash() {
        return contentHash;
    }

    public void setContentHash(String contentHash) {
        this.contentHash = contentHash;
    }

    public String getStoragePath() {
        return storagePath;
    }

    public void setStoragePath(String storagePath) {
        this.storagePath = storagePath;
    }

    public String getRemotePath() {
        return remotePath;
    }

    public void setRemotePath(String remotePath) {
        this.remotePath = remotePath;
    }

    public boolean isDirectory() {
        return directory;
    }

    public void setDirectory(boolean directory) {
        this.directory = directory;
    }

    public String getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(String createdAt) {
        this.createdAt = createdAt;
    }

    public String getFileName() {
        if (relativePath == null || relativePath.isEmpty()) {
            return "";
        }
        int idx = Math.max(relativePath.lastIndexOf('/'), relativePath.lastIndexOf('\\'));
        return idx >= 0 ? relativePath.substring(idx + 1) : relativePath;
    }

    @Override
    public String toString() {
        return "SnapshotItem{" +
                "id=" + id +
                ", snapshotId=" + snapshotId +
                ", relativePath='" + relativePath + '\'' +
                ", fileSize=" + fileSize +
                ", contentHash='" + contentHash + '\'' +
                ", directory=" + directory +
                '}';
    }
}
