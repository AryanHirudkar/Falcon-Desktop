package com.falcon.test;

import com.falcon.services.BackupService;
import com.falcon.services.ShareService;
import com.falcon.services.SupabaseStorageService;
import com.falcon.models.Backup;
import com.falcon.database.DatabaseManager;
import java.util.List;

public class TestDiag3 {
    public static void main(String[] args) throws Exception {
        DatabaseManager.initialize();
        SupabaseStorageService sup = new SupabaseStorageService();
        ShareService ss = new ShareService(sup);
        BackupService bs = new BackupService(sup);

        for (int i=1; i<=10; i++) {
            List<Backup> all = bs.getBackupsForUser(i);
            List<Backup> shareable = ss.getShareableBackups(i);
            if (!all.isEmpty() && shareable.isEmpty()) {
                System.out.println("User " + i + " has " + all.size() + " backups in History, but 0 shareable backups!");
                for (Backup b : all) {
                    System.out.println("  History Backup: " + b.getFileName() + " v" + b.getVersion() + " event=" + b.getEventType() + " upload=" + b.getUploadStatus() + " remote=" + b.getRemotePath());
                }
            }
        }
    }
}
