package com.falcon.test;

import com.falcon.services.net.SandboxConfig;
import com.falcon.services.net.SandboxGuardViolation;
import com.falcon.services.net.SandboxTargetPolicy;

import java.net.URI;
import java.util.Map;

/** Additional destination and fixture checks for the explicitly authorized hosted staging harnesses. */
final class HostedStagingRegression {
    static final String PROJECT_REF = "oyzopygyfxzitmauizlv";

    private HostedStagingRegression() {}

    /** These two harnesses access cloud data through REST and Storage, with SQLite for local state. */
    static void requireClientTarget(Map<String, String> environment, boolean needsOutsider) {
        String origin = environment.get(SandboxConfig.ENV_SUPABASE_URL);
        if (origin == null || origin.isBlank()) {
            throw new SandboxGuardViolation("Missing required environment variable 'SANDBOX_SUPABASE_URL'");
        }
        if (!PROJECT_REF.equals(environment.get("FALCON_QA_STAGING_REF"))
                || !origin.equals("https://" + PROJECT_REF + ".supabase.co")) {
            throw new SandboxGuardViolation("Hosted regression requires explicit authorization and the exact Falcon staging origin");
        }
        SandboxTargetPolicy.validateUri(URI.create(origin));
        String key = environment.getOrDefault(SandboxConfig.ENV_SUPABASE_KEY, "");
        if (!key.matches("sb_publishable_[A-Za-z0-9_-]+")
                || !key.equals(environment.getOrDefault("SANDBOX_ANON_KEY", key))) {
            throw new SandboxGuardViolation("Hosted regression requires a staging publishable client key");
        }
        if (!environment.getOrDefault(SandboxConfig.ENV_DATABASE_URL, "").isBlank()) {
            throw new SandboxGuardViolation("Direct database configuration is outside this client-only staging run");
        }
        requireFixture(environment, "OWNER");
        requireFixture(environment, "RECIPIENT");
        if (needsOutsider) requireFixture(environment, "OUTSIDER");
    }

    private static void requireFixture(Map<String, String> environment, String role) {
        fixture(environment, "FALCON_QA_" + role + "_EMAIL");
        fixture(environment, "FALCON_QA_" + role + "_PASSWORD");
        fixture(environment, "FALCON_QA_" + role + "_USERNAME");
    }

    static void logFailure(Exception error) {
        if (System.getenv("SANDBOX_SUPABASE_URL") == null) {
            System.err.println("Missing required environment variable 'SANDBOX_SUPABASE_URL'");
        }
        com.falcon.app.FailureLog.exception("Hosted staging regression", error);
    }

    static String fixture(String variable) {
        return fixture(System.getenv(), variable);
    }

    private static String fixture(Map<String, String> environment, String variable) {
        String value = environment.get(variable);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing fixture setting " + variable);
        return value;
    }
}
