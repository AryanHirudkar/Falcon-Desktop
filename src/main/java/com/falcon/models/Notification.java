package com.falcon.models;

public class Notification {
    private int id;
    private int userId;
    private String title;
    private String message;
    private String type;
    private Integer referenceId;
    private boolean isRead;
    private String createdAt;

    public Notification(int id, int userId, String title, String message, String type, Integer referenceId, boolean isRead, String createdAt) {
        this.id = id;
        this.userId = userId;
        this.title = title;
        this.message = message;
        this.type = type;
        this.referenceId = referenceId;
        this.isRead = isRead;
        this.createdAt = createdAt;
    }

    public int getId() { return id; }
    public int getUserId() { return userId; }
    public String getTitle() { return title; }
    public String getMessage() { return message; }
    public String getType() { return type; }
    public Integer getReferenceId() { return referenceId; }
    public boolean isRead() { return isRead; }
    public String getCreatedAt() { return createdAt; }
    
    public void setRead(boolean isRead) { this.isRead = isRead; }
}
