package com.falcon.test;

import com.falcon.services.*;
import com.falcon.models.*;
import com.falcon.database.DatabaseManager;
import java.util.List;

public class CheckBug {
    public static void main(String[] args) throws Exception {
        DatabaseManager.initialize();
        ShareService ss = new ShareService(null);
        List<Backup> backups = ss.getShareableBackups(98);
        System.out.println("User 98 shareable backups: " + backups.size());
        
        List<Backup> backups101 = ss.getShareableBackups(101);
        System.out.println("User 101 shareable backups: " + backups101.size());
    }
}
