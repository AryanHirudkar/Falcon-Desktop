package com.falcon.services.net;

import com.falcon.app.AppPaths;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.net.URI;
import java.util.Map;
import java.util.Properties;

/**
 * Resolves active Supabase endpoint configuration ensuring strict sandbox isolation.
 *
 * Resolution order:
 * 1. Process environment variables (SANDBOX_SUPABASE_URL and SANDBOX_ANON_KEY / SANDBOX_SUPABASE_KEY).
 * 2. Dedicated sandbox properties file: config/supabase.sandbox.properties (if present).
 * 3. Explicit configuration file path passed by caller (e.g. config/supabase.properties).
 *
 * Strict Security Invariants:
 * - Target URI must pass SandboxTargetPolicy.validateUri() (strictly HTTPS, port 443, host pcvarwvjtiwxrjeupxgn.supabase.co).
 * - Target must NEVER contain any prohibited project ref (djahxdpgwohitvnwsvyp or zchiurrodjewnqmulbkb).
 * - Prohibited URLs are kept completely out of the active runtime.
 * - Fails closed immediately if invalid or targeting production.
 * - Redacts secrets in toString().
 */
public final class SupabaseEndpointConfig {

    public static final String DEFAULT_SANDBOX_CONFIG_FILE =
        AppPaths.getSandboxConfigFile();

public static final String DEFAULT_CONFIG_FILE =
        AppPaths.getSupabaseConfigFile();
    public static final String DEFAULT_BUCKET = "falcon-backups";

    private final String supabaseUrl;
    private final String supabaseKey;
    private final String bucket;
    private final boolean configured;

    private SupabaseEndpointConfig(String supabaseUrl, String supabaseKey, String bucket) {
        if (supabaseUrl != null && !supabaseUrl.isBlank()) {
            String trimmedUrl = normalizeUrl(supabaseUrl);
            for (String prohibitedRef : SandboxTargetPolicy.PROHIBITED_REFS) {
                if (trimmedUrl.contains(prohibitedRef)) {
                    throw new SandboxGuardViolation("CRITICAL SECURITY VIOLATION: Supabase URL references prohibited ref '" 
                        + prohibitedRef + "'! Execution aborted.");
                }
            }
            URI uri = URI.create(trimmedUrl);
            SandboxTargetPolicy.validateUri(uri);
            this.supabaseUrl = trimmedUrl;
        } else {
            this.supabaseUrl = null;
        }

        if (supabaseKey != null) {
            for (String prohibitedRef : SandboxTargetPolicy.PROHIBITED_REFS) {
                if (supabaseKey.contains(prohibitedRef)) {
                    throw new SandboxGuardViolation("CRITICAL SECURITY VIOLATION: Supabase key references prohibited ref '" 
                        + prohibitedRef + "'! Execution aborted.");
                }
            }
        }
        this.supabaseKey = supabaseKey;
        this.bucket = bucket != null && !bucket.isBlank() ? bucket.trim() : DEFAULT_BUCKET;

        this.configured = this.supabaseUrl != null && this.supabaseKey != null
            && !this.supabaseUrl.isBlank() && !this.supabaseKey.isBlank()
            && !this.supabaseUrl.contains("YOUR_") && !this.supabaseKey.contains("YOUR_");
    }

    public static SupabaseEndpointConfig resolve() {
        return resolve(DEFAULT_CONFIG_FILE);
    }

    public static SupabaseEndpointConfig resolve(String fallbackConfigPath) {
        return resolve(fallbackConfigPath, System.getenv());
    }

    public static SupabaseEndpointConfig resolve(String fallbackConfigPath, Map<String, String> env) {
        String url = null;
        String key = null;
        String bucket = DEFAULT_BUCKET;

        // 1. Prioritize explicit sandbox environment variables
        if (env != null) {
            String envUrl = env.get(SandboxConfig.ENV_SUPABASE_URL);
            String envKey = env.get("SANDBOX_ANON_KEY");
            if (envKey == null || envKey.trim().isEmpty()) {
                envKey = env.get(SandboxConfig.ENV_SUPABASE_KEY);
            }

            if (envUrl != null && !envUrl.trim().isEmpty()) {
                url = envUrl.trim();
                key = envKey != null ? envKey.trim() : null;
                return new SupabaseEndpointConfig(url, key, bucket);
            }
        }

        // 2. Check dedicated sandbox configuration file
        File sandboxFile = new File(DEFAULT_SANDBOX_CONFIG_FILE);
        if (sandboxFile.exists() && sandboxFile.isFile()) {
            Properties props = loadProperties(sandboxFile);
            url = props.getProperty("supabase.url");
            key = props.getProperty("supabase.key");
            bucket = props.getProperty("supabase.bucket", DEFAULT_BUCKET);
            return new SupabaseEndpointConfig(url, key, bucket);
        }

        // 3. Fallback configuration file
        if (fallbackConfigPath != null) {
            File fallbackFile = new File(fallbackConfigPath);
            if (fallbackFile.exists() && fallbackFile.isFile()) {
                Properties props = loadProperties(fallbackFile);
                url = props.getProperty("supabase.url");
                key = props.getProperty("supabase.key");
                bucket = props.getProperty("supabase.bucket", DEFAULT_BUCKET);
                return new SupabaseEndpointConfig(url, key, bucket);
            }
        }

        return new SupabaseEndpointConfig(null, null, bucket);
    }

    public static SupabaseEndpointConfig direct(String supabaseUrl, String supabaseKey) {
        return direct(supabaseUrl, supabaseKey, DEFAULT_BUCKET);
    }

    public static SupabaseEndpointConfig direct(String supabaseUrl, String supabaseKey, String bucket) {
        return new SupabaseEndpointConfig(supabaseUrl, supabaseKey, bucket);
    }

    private static Properties loadProperties(File file) {
        Properties props = new Properties();
        try (FileInputStream fis = new FileInputStream(file)) {
            props.load(fis);
        } catch (IOException ignored) {}
        return props;
    }

    private static String normalizeUrl(String url) {
        if (url == null) return null;
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    public String getSupabaseUrl() {
        return supabaseUrl;
    }

    public String getSupabaseKey() {
        return supabaseKey;
    }

    public String getBucket() {
        return bucket;
    }

    public boolean isConfigured() {
        return configured;
    }

    public String getProjectRef() {
        if (supabaseUrl == null) return "UNCONFIGURED";
        try {
            URI uri = URI.create(supabaseUrl);
            String host = uri.getHost();
            if (host != null && host.endsWith(".supabase.co")) {
                return host.substring(0, host.indexOf(".supabase.co"));
            }
            return host != null ? host : "UNKNOWN";
        } catch (Exception e) {
            return "UNKNOWN";
        }
    }

    @Override
    public String toString() {
        return "SupabaseEndpointConfig[projectRef=" + getProjectRef() 
            + ", host=" + (supabaseUrl != null ? URI.create(supabaseUrl).getHost() : "null")
            + ", bucket=" + bucket
            + ", configured=" + configured
            + ", key=[REDACTED]]";
    }
}
