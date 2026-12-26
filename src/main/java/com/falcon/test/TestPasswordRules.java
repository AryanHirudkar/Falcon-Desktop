package com.falcon.test;

import com.falcon.ui.auth.RegisterFrame;

public class TestPasswordRules {

    public static void main(String[] args) {
        System.out.println("Starting Password Rule Tests...");
        IsolatedTestEnv dummy = null;
        int exitCode = 0;
        try {
            dummy = IsolatedTestEnv.create();
            dummy.assertTrue("6-char password accepted",
                RegisterFrame.isValidRegistrationPassword("Abcdef"));
            dummy.assertTrue("12-char password accepted",
                RegisterFrame.isValidRegistrationPassword("Abcdefghij@1"));
            dummy.assertTrue("5-char password rejected",
                !RegisterFrame.isValidRegistrationPassword("Abcd1"));
            dummy.assertTrue("13-char password rejected",
                !RegisterFrame.isValidRegistrationPassword("Abcdefghijk12"));
            dummy.assertTrue("filter max matches validation max",
                RegisterFrame.MAX_PASSWORD_LENGTH == 12);
            dummy.assertTrue("min length is 6",
                RegisterFrame.MIN_PASSWORD_LENGTH == 6);
            dummy.assertTrue("disallowed character rejected",
                !RegisterFrame.isValidRegistrationPassword("Abcdef!"));

            dummy.printSummary("TestPasswordRules");
            if (!dummy.allPassed()) {
                exitCode = 1;
            } else {
                System.out.println("Password rule tests complete.");
            }
        } catch (Exception e) {
            e.printStackTrace();
            exitCode = 1;
        } finally {
            if (dummy != null) {
                dummy.close();
            }
        }
        System.exit(exitCode);
    }
}
