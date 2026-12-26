package com.falcon.models;

public class Folder {

    private int id;
    private int userId;
    private String folderName;
    private String folderPath;
    private String createdAt;

    // Constructor for creating a new folder before the database assigns an ID
    public Folder(int userId, String folderName, String folderPath, String createdAt) {
        this.userId = userId;
        this.folderName = folderName;
        this.folderPath = folderPath;
        this.createdAt = createdAt;
    }

    // Constructor for reading an existing folder from the database
    public Folder(int id, int userId, String folderName, String folderPath, String createdAt) {
        this.id = id;
        this.userId = userId;
        this.folderName = folderName;
        this.folderPath = folderPath;
        this.createdAt = createdAt;
    }

    public int getId() {
        return id;
    }

    public int getUserId() {
        return userId;
    }

    public String getFolderName() {
        return folderName;
    }

    public String getFolderPath() {
        return folderPath;
    }

    public String getCreatedAt() {
        return createdAt;
    }
}
