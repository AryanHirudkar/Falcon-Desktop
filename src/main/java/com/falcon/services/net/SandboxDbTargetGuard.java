package com.falcon.services.net;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Validates and parses PostgreSQL and JDBC database target URLs strictly for sandbox isolation.
 *
 * Validation Rules:
 * 1. Supported schemes: 'postgresql://', 'postgres://', or 'jdbc:postgresql://'.
 * 2. Reject ambiguous, malformed, duplicate, or unsupported URL components.
 * 3. Exact approved target:
 *    - Direct host: exactly 'db.pcvarwvjtiwxrjeupxgn.supabase.co', port 5432, db '/postgres'.
 *    - Regional pooler host: matches pattern '^aws-0-[a-z0-9-]+\\.pooler\\.supabase\\.com$',
 *      port 5432 or 6543, db '/postgres', mandatory tenant-qualified username ending with '.pcvarwvjtiwxrjeupxgn'.
 * 4. sslmode parameter must be present and exactly one of: 'require', 'verify-ca', 'verify-full'.
 * 5. Duplicate query parameters rejected.
 * 6. All prohibited project refs (djahxdpgwohitvnwsvyp, zchiurrodjewnqmulbkb) rejected across all components.
 * 7. Zero secret exposure: raw passwords, keys, and full URLs are never printed or leaked in exceptions.
 */
public final class SandboxDbTargetGuard {

    public static final String DIRECT_HOST = "db.pcvarwvjtiwxrjeupxgn.supabase.co";
    public static final String SANDBOX_PROJECT_REF = "pcvarwvjtiwxrjeupxgn";
    public static final String POOLER_USER_SUFFIX = "." + SANDBOX_PROJECT_REF;
    public static final String REQUIRED_DATABASE = "/postgres";

    public static final Pattern POOLER_HOST_PATTERN =
        Pattern.compile("^aws-0-[a-z0-9-]+\\.pooler\\.supabase\\.com$", Pattern.CASE_INSENSITIVE);

    public static final Set<String> ALLOWED_SSL_MODES =
        Collections.unmodifiableSet(new HashSet<>(Arrays.asList("require", "verify-ca", "verify-full")));

    private SandboxDbTargetGuard() {
        // Utility class
    }

    /**
     * Sanitized parsed representation of a validated database target.
     * Never retains or logs raw passwords or credentials.
     */
    public static final class ParsedDbTarget {
        private final boolean isJdbc;
        private final String scheme;
        private final String host;
        private final int port;
        private final String database;
        private final String username;
        private final String sslMode;
        private final boolean isPooler;

        public ParsedDbTarget(boolean isJdbc, String scheme, String host, int port,
                              String database, String username, String sslMode, boolean isPooler) {
            this.isJdbc = isJdbc;
            this.scheme = scheme;
            this.host = host;
            this.port = port;
            this.database = database;
            this.username = username;
            this.sslMode = sslMode;
            this.isPooler = isPooler;
        }

        public boolean isJdbc() { return isJdbc; }
        public String getScheme() { return scheme; }
        public String getHost() { return host; }
        public int getPort() { return port; }
        public String getDatabase() { return database; }
        public String getUsername() { return username; }
        public String getSslMode() { return sslMode; }
        public boolean isPooler() { return isPooler; }

        /**
         * Returns a sanitized string representation safe for logging (credentials omitted).
         */
        public String toSanitizedString() {
            return (isJdbc ? "jdbc:" : "") + scheme + "://"
                + (username != null ? username + "@" : "")
                + host + ":" + port + database + "?sslmode=" + sslMode;
        }

        @Override
        public String toString() {
            return toSanitizedString();
        }
    }

    /**
     * Validates that the raw database URL strictly conforms to sandbox isolation requirements.
     * Throws SandboxGuardViolation immediately on any violation.
     */
    public static void validate(String rawDbUrl) {
        validateAndParse(rawDbUrl);
    }

    /**
     * Validates and parses the raw database URL into a sanitized ParsedDbTarget.
     * Throws SandboxGuardViolation immediately on any violation.
     */
    public static ParsedDbTarget validateAndParse(String rawDbUrl) {
        if (rawDbUrl == null || rawDbUrl.trim().isEmpty()) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL cannot be null or empty");
        }

        String trimmed = rawDbUrl.trim();

        // Fail-closed immediately if any prohibited ref appears anywhere
        for (String prohibitedRef : SandboxTargetPolicy.PROHIBITED_REFS) {
            if (trimmed.contains(prohibitedRef)) {
                throw new SandboxGuardViolation("CRITICAL SECURITY VIOLATION: Database URL references prohibited ref '"
                    + prohibitedRef + "'! Execution aborted.");
            }
        }

        boolean isJdbc = false;
        String urlToParse = trimmed;
        if (urlToParse.startsWith("jdbc:postgresql://")) {
            isJdbc = true;
            urlToParse = urlToParse.substring(5); // strip "jdbc:"
        } else if (!urlToParse.startsWith("postgresql://") && !urlToParse.startsWith("postgres://")) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL scheme must be 'postgresql://', 'postgres://', or 'jdbc:postgresql://'");
        }

        URI uri;
        try {
            uri = new URI(urlToParse);
        } catch (URISyntaxException | IllegalArgumentException e) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Malformed database URL syntax");
        }

        // Prohibit fragment
        if (uri.getFragment() != null) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL cannot contain a fragment component");
        }

        // Scheme validation
        String scheme = uri.getScheme();
        if (scheme == null || (!scheme.equalsIgnoreCase("postgresql") && !scheme.equalsIgnoreCase("postgres"))) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL scheme must be 'postgresql' or 'postgres'");
        }

        // Host validation
        String host = uri.getHost();
        if (host == null || host.trim().isEmpty()) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL host cannot be empty");
        }

        boolean isDirect = host.equalsIgnoreCase(DIRECT_HOST);
        boolean isPooler = POOLER_HOST_PATTERN.matcher(host).matches();

        if (!isDirect && !isPooler) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL host is not an authorized sandbox endpoint");
        }

        // Port validation
        int port = uri.getPort();
        if (isDirect) {
            if (port != 5432) {
                throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Direct database target port must be 5432, got: " + port);
            }
        } else {
            // Pooler port must be 5432 or 6543
            if (port != 5432 && port != 6543) {
                throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Pooler database target port must be 5432 or 6543, got: " + port);
            }
        }

        // Database name / Path validation
        String path = uri.getPath();
        if (path == null || path.isEmpty()) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL path cannot be empty, must be '" + REQUIRED_DATABASE + "'");
        }
        if (!REQUIRED_DATABASE.equals(path)) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL target database must be '" + REQUIRED_DATABASE + "', got: '" + path + "'");
        }

        // User credentials validation
        String userInfo = uri.getUserInfo();
        if (userInfo == null || userInfo.trim().isEmpty()) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL credentials missing");
        }

        int colonIdx = userInfo.indexOf(':');
        String username;
        if (colonIdx >= 0) {
            username = userInfo.substring(0, colonIdx);
            String password = userInfo.substring(colonIdx + 1);
            if (password.isEmpty()) {
                throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL password missing");
            }
        } else {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL password missing");
        }

        if (username.trim().isEmpty()) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL username cannot be empty");
        }

        // Tenant username validation
        if (isPooler) {
            if (!username.toLowerCase(Locale.ROOT).endsWith(POOLER_USER_SUFFIX.toLowerCase(Locale.ROOT))) {
                throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Pooler connection requires tenant-qualified username ending with " + POOLER_USER_SUFFIX);
            }
            int dotIdx = username.lastIndexOf('.');
            String rolePrefix = username.substring(0, dotIdx);
            if (rolePrefix.trim().isEmpty()) {
                throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Pooler username role prefix cannot be empty");
            }
        } else {
            // Direct host: if username has a dot, tenant ref must match
            if (username.contains(".")) {
                if (!username.toLowerCase(Locale.ROOT).endsWith(POOLER_USER_SUFFIX.toLowerCase(Locale.ROOT))) {
                    throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Direct host tenant suffix must match sandbox ref " + SANDBOX_PROJECT_REF);
                }
            }
        }

        // Query parameters validation
        String rawQuery = uri.getRawQuery();
        if (rawQuery == null || rawQuery.trim().isEmpty()) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL must specify query parameters including sslmode");
        }

        String[] pairs = rawQuery.split("&", -1);
        Set<String> seenKeys = new HashSet<>();
        Map<String, String> queryParams = new LinkedHashMap<>();

        for (String pair : pairs) {
            if (pair.isEmpty()) {
                throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL contains empty query parameter element");
            }
            int eqIdx = pair.indexOf('=');
            if (eqIdx <= 0) {
                throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Malformed query parameter in database URL");
            }
            String key = pair.substring(0, eqIdx);
            String val = pair.substring(eqIdx + 1);

            String normalizedKey = key.toLowerCase(Locale.ROOT);
            if (!seenKeys.add(normalizedKey)) {
                throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL contains duplicate query parameter: " + key);
            }
            queryParams.put(normalizedKey, val);
        }

        if (!seenKeys.contains("sslmode")) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL must specify sslmode parameter");
        }

        String sslmode = queryParams.get("sslmode");
        if (!ALLOWED_SSL_MODES.contains(sslmode)) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Database URL sslmode must be 'require', 'verify-ca', or 'verify-full', got: '" + sslmode + "'");
        }

        return new ParsedDbTarget(isJdbc, scheme, host, port, path, username, sslmode, isPooler);
    }
}
