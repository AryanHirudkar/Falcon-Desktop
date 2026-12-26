package com.falcon.models;

public class User {

    private int id;
    private String username;
    private String email;
    private String password;
    private String createdAt;
    private boolean isPremium = false;
    private String supabaseUserId;
    private boolean cloudSynced = false;

    // Constructor for creating a new user before the database assigns an ID
    public User(String username, String email, String password, String createdAt) {
        this.username = username;
        this.email = email;
        this.password = password;
        this.createdAt = createdAt;
    }

    // Constructor for reading an existing user from the database
    public User(int id, String username, String email, String password, String createdAt) {
        this.id = id;
        this.username = username;
        this.email = email;
        this.password = password;
        this.createdAt = createdAt;
    }

    // Full constructor including premium, cloud identity UUID, and sync state
    public User(int id, String username, String email, String password, String createdAt,
                boolean isPremium, String supabaseUserId, boolean cloudSynced) {
        this.id = id;
        this.username = username;
        this.email = email;
        this.password = password;
        this.createdAt = createdAt;
        this.isPremium = isPremium;
        this.supabaseUserId = supabaseUserId;
        this.cloudSynced = cloudSynced;
    }

    public int getId() {
        return id;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getEmail() {
        return email;
    }

    public String getPassword() {
        return password;
    }

    public String getCreatedAt() {
        return createdAt;
    }
    
    public boolean isPremium() {
        return isPremium;
    }
    
    public void setPremium(boolean premium) {
        isPremium = premium;
    }

    public String getSupabaseUserId() {
        return supabaseUserId;
    }

    public void setSupabaseUserId(String supabaseUserId) {
        this.supabaseUserId = supabaseUserId;
    }

    public boolean isCloudSynced() {
        return cloudSynced;
    }

    public void setCloudSynced(boolean cloudSynced) {
        this.cloudSynced = cloudSynced;
    }
}
