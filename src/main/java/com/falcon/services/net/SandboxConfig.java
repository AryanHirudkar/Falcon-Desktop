package com.falcon.services.net;

import java.net.URI;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable configuration for Supabase and Database targets strictly validated for sandbox isolation.
 *
 * All values are loaded from environment variables (or an explicit mock environment map).
 * NEVER reads config/supabase.properties, even for production-key comparison.
 * Fails closed if any required environment variable is missing, malformed, or references production.
 * Redacts secrets in toString().
 */
public final class SandboxConfig {

    public static final String ENV_SUPABASE_URL = "SANDBOX_SUPABASE_URL";
    public static final String ENV_SUPABASE_KEY = "SANDBOX_SUPABASE_KEY";
    public static final String ENV_DATABASE_URL = "SANDBOX_DATABASE_URL";

    private final URI supabaseUrl;
    private final String supabaseKey;
    private final String databaseUrl;
    private final SandboxDbTargetGuard.ParsedDbTarget dbTarget;

    private SandboxConfig(URI supabaseUrl, String supabaseKey, String databaseUrl, SandboxDbTargetGuard.ParsedDbTarget dbTarget) {
        this.supabaseUrl = Objects.requireNonNull(supabaseUrl, "supabaseUrl cannot be null");
        this.supabaseKey = Objects.requireNonNull(supabaseKey, "supabaseKey cannot be null");
        this.databaseUrl = Objects.requireNonNull(databaseUrl, "databaseUrl cannot be null");
        this.dbTarget = Objects.requireNonNull(dbTarget, "dbTarget cannot be null");
    }

    /**
     * Loads sandbox configuration from the process environment variables.
     * Fails closed if any variable is missing, invalid, or references production.
     */
    public static SandboxConfig load() {
        return load(System.getenv());
    }

    /**
     * Loads sandbox configuration from the specified environment map (for test isolation).
     * Fails closed if any variable is missing, invalid, or references production.
     * NEVER reads config/supabase.properties under any circumstances.
     */
    public static SandboxConfig load(Map<String, String> env) {
        if (env == null) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Environment map cannot be null");
        }

        String rawSupabaseUrl = env.get(ENV_SUPABASE_URL);
        if (rawSupabaseUrl == null || rawSupabaseUrl.trim().isEmpty()) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Missing required environment variable '"
                + ENV_SUPABASE_URL + "'");
        }

        String rawSupabaseKey = env.get(ENV_SUPABASE_KEY);
        if (rawSupabaseKey == null || rawSupabaseKey.trim().isEmpty()) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Missing required environment variable '"
                + ENV_SUPABASE_KEY + "'");
        }

        String rawDbUrl = env.get(ENV_DATABASE_URL);
        if (rawDbUrl == null || rawDbUrl.trim().isEmpty()) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Missing required environment variable '"
                + ENV_DATABASE_URL + "'");
        }

        String trimmedUrl = rawSupabaseUrl.trim();
        String trimmedKey = rawSupabaseKey.trim();
        String trimmedDbUrl = rawDbUrl.trim();

        // Fail-closed immediately if any prohibited ref appears anywhere
        for (String prohibitedRef : SandboxTargetPolicy.PROHIBITED_REFS) {
            if (trimmedUrl.contains(prohibitedRef)) {
                throw new SandboxGuardViolation("CRITICAL SECURITY VIOLATION: " + ENV_SUPABASE_URL
                    + " references prohibited ref '" + prohibitedRef + "'! Execution aborted.");
            }
            if (trimmedKey.contains(prohibitedRef)) {
                throw new SandboxGuardViolation("CRITICAL SECURITY VIOLATION: " + ENV_SUPABASE_KEY
                    + " references prohibited ref '" + prohibitedRef + "'! Execution aborted.");
            }
            if (trimmedDbUrl.contains(prohibitedRef)) {
                throw new SandboxGuardViolation("CRITICAL SECURITY VIOLATION: " + ENV_DATABASE_URL
                    + " references prohibited ref '" + prohibitedRef + "'! Execution aborted.");
            }
        }

        // Validate Supabase URL syntax and policy
        URI parsedSupabaseUrl;
        try {
            parsedSupabaseUrl = URI.create(trimmedUrl);
        } catch (IllegalArgumentException e) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Malformed " + ENV_SUPABASE_URL + " syntax");
        }
        SandboxTargetPolicy.validateUri(parsedSupabaseUrl);

        // Validate Database URL syntax and policy
        SandboxDbTargetGuard.ParsedDbTarget parsedDbTarget = SandboxDbTargetGuard.validateAndParse(trimmedDbUrl);

        return new SandboxConfig(parsedSupabaseUrl, trimmedKey, trimmedDbUrl, parsedDbTarget);
    }

    public URI getSupabaseUrl() {
        return supabaseUrl;
    }

    public String getSupabaseKey() {
        return supabaseKey;
    }

    public String getDatabaseUrl() {
        return databaseUrl;
    }

    public SandboxDbTargetGuard.ParsedDbTarget getDbTarget() {
        return dbTarget;
    }

    @Override
    public String toString() {
        return "SandboxConfig["
            + "supabaseUrl=" + supabaseUrl
            + ", supabaseKey=[REDACTED]"
            + ", databaseTarget=" + dbTarget.toSanitizedString()
            + "]";
    }
}
