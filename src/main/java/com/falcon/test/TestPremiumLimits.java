package com.falcon.test;

import com.falcon.models.Folder;
import com.falcon.models.User;
import com.falcon.models.PlanLimits;
import com.falcon.services.FolderService;
import com.falcon.services.UserService;
import com.falcon.exceptions.LimitExceededException;

import java.nio.file.Files;
import java.nio.file.Path;

public class TestPremiumLimits {
    public static void main(String[] args) throws Exception {
        System.out.println("Starting TestPremiumLimits...");
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            UserService userService = new UserService();
            FolderService folderService = new FolderService();

            // Create free user
            int userId = env.createUser("limit_free_user", "free@example.com");
            User freeUser = userService.findById(userId);
            
            System.out.println("Testing Free Limits...");
            
            // 1. Free repository limit: 3
            for (int i = 1; i <= 3; i++) {
                Path dir = env.createDirectory("free_repo_" + i);
                Folder f = new Folder(freeUser.getId(), "free_repo_" + i, dir.toString(), env.now());
                try {
                    folderService.addFolder(f);
                } catch (LimitExceededException e) {
                    env.assertTrue("Should not fail before limit", false);
                }
            }
            // 4th should fail
            try {
                Path dir4 = env.createDirectory("free_repo_4");
                Folder f4 = new Folder(freeUser.getId(), "free_repo_4", dir4.toString(), env.now());
                folderService.addFolder(f4);
                env.assertTrue("Free user exceeded repo limit silently", false);
            } catch (LimitExceededException e) {
                env.assertTrue("Free repo limit enforced", true);
            }

            // Test Activation
            System.out.println("Testing Premium Activation...");
            userService.upgradeToPremium(freeUser.getId());
            User upgradedUser = userService.findById(freeUser.getId());
            env.assertTrue("User is now premium", upgradedUser.isPremium());

            // 2. Premium repository limit: 7
            System.out.println("Testing Premium Limits...");
            for (int i = 4; i <= 7; i++) {
                Path dir = env.createDirectory("prem_repo_" + i);
                Folder f = new Folder(upgradedUser.getId(), "prem_repo_" + i, dir.toString(), env.now());
                try {
                    folderService.addFolder(f);
                } catch (LimitExceededException e) {
                    env.assertTrue("Should not fail before Premium limit", false);
                }
            }
            // 8th should fail
            try {
                Path dir8 = env.createDirectory("prem_repo_8");
                Folder f8 = new Folder(upgradedUser.getId(), "prem_repo_8", dir8.toString(), env.now());
                folderService.addFolder(f8);
                env.assertTrue("Premium user exceeded repo limit silently", false);
            } catch (LimitExceededException e) {
                env.assertTrue("Premium repo limit enforced", true);
            }

            // Persistence
            System.out.println("Testing Premium Persistence...");
            User persisted = userService.authenticateUser("limit_free_user", "test-password");
            env.assertTrue("Premium persists across authentication", persisted.isPremium());
            
            env.printSummary("TestPremiumLimits");
        }
    }
}
