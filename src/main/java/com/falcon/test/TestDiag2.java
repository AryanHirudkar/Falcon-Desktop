package com.falcon.test;

import com.falcon.services.ShareService;
import com.falcon.services.SupabaseStorageService;
import com.falcon.models.Backup;
import com.falcon.database.DatabaseManager;
import java.util.List;

public class TestDiag2 {
    public static void main(String[] args) throws Exception {
        DatabaseManager.initialize();
        SupabaseStorageService sup = new SupabaseStorageService();
        ShareService ss = new ShareService(sup);

        // find a user with uploaded backups
        for (int i=1; i<=10; i++) {
            List<Backup> backups = ss.getShareableBackups(i);
            if (!backups.isEmpty()) {
                System.out.println("User " + i + " has " + backups.size() + " shareable backups.");
            }
        }
    }
}
