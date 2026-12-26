package com.falcon.test;

import com.falcon.services.SessionManager;
import com.falcon.services.SupabaseAuthService;
import com.falcon.services.UserService;
import com.falcon.ui.auth.VerifyEmailFrame;

public class TestRegistrationOtpIntegration {
    public static void main(String[] args) throws Exception {
        try (IsolatedTestEnv env = IsolatedTestEnv.create()) {
            SessionManager.useSessionFile(env.root().resolve("session.properties").toString());
            UserService users = new UserService();
            SupabaseAuthService unconfigured = new SupabaseAuthService(null, null, request -> {
                throw new AssertionError("Unconfigured Auth must make no request");
            }, users);
            String email = "unconfigured@example.com";
            var result = VerifyEmailFrame.performVerification("unconfigured", email, "123456", null,
                    unconfigured, users);
            if (result.success || !com.falcon.ui.UserErrors.VERIFY.equals(result.errorMessage)
                    || users.findByEmail(email) != null || SessionManager.getAccessToken() != null) {
                throw new AssertionError("Email verification must fail closed without Supabase Auth");
            }
            System.out.println("Registration integration passed: missing Auth cannot create a user or session.");
        } finally {
            SessionManager.resetToDefaultSessionFile();
        }
    }
}
