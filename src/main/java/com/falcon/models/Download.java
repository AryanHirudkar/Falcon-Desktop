package com.falcon.models;

public class Download {
    private int id;
    private int userId;
    private String filename;
    private String sourcePath;
    private int version;
    private String ownerUsername;
    private String localPath;
    private String downloadedAt;

    public Download(int id, int userId, String filename, String sourcePath, int version, String ownerUsername, String localPath, String downloadedAt) {
        this.id = id;
        this.userId = userId;
        this.filename = filename;
        this.sourcePath = sourcePath;
        this.version = version;
        this.ownerUsername = ownerUsername;
        this.localPath = localPath;
        this.downloadedAt = downloadedAt;
    }

    public int getId() { return id; }
    public int getUserId() { return userId; }
    public String getFilename() { return filename; }
    public String getSourcePath() { return sourcePath; }
    public int getVersion() { return version; }
    public String getOwnerUsername() { return ownerUsername; }
    public String getLocalPath() { return localPath; }
    public String getDownloadedAt() { return downloadedAt; }
}
