package com.falcon.services.net;

import java.net.URI;
import java.util.Set;

/**
 * Enforces strict, fail-closed destination validation for all outbound HTTP requests.
 * Every request must target the authorized production project ref and use HTTPS.
 */
public final class SandboxTargetPolicy {

    public static final String REQUIRED_SCHEME = "https";
    public static final String REQUIRED_HOST   = "pcvarwvjtiwxrjeupxgn.supabase.co";
    public static final int    REQUIRED_PORT   = 443;
    public static final String PROHIBITED_REF          = "djahxdpgwohitvnwsvyp";
    public static final String PROHIBITED_SANDBOX_REF  = "zchiurrodjewnqmulbkb";
    public static final Set<String> PROHIBITED_REFS    = Set.of(PROHIBITED_REF, PROHIBITED_SANDBOX_REF);

    private SandboxTargetPolicy() {
        // Utility class
    }

    /**
     * Validates that the given URI strictly matches the authorized sandbox destination.
     * Throws SandboxGuardViolation immediately if any check fails.
     *
     * @param uri the outbound request URI to validate
     * @throws SandboxGuardViolation if destination validation fails
     */
    public static void validateUri(URI uri) {
        if (uri == null) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Target URI cannot be null");
        }

        String scheme = uri.getScheme();
        if (scheme == null || !REQUIRED_SCHEME.equalsIgnoreCase(scheme)) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Scheme must be '" 
                + REQUIRED_SCHEME + "', got: '" + scheme + "'");
        }

        String host = uri.getHost();
        if (host == null || !host.equalsIgnoreCase(REQUIRED_HOST)) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Host must be exactly '" 
                + REQUIRED_HOST + "', got: '" + host + "'");
        }
        if (host.contains("%")) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Encoded characters in host are strictly prohibited");
        }

        int port = uri.getPort();
        if (port != -1 && port != REQUIRED_PORT) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Port must be default or " 
                + REQUIRED_PORT + ", got: " + port);
        }

        String userInfo = uri.getUserInfo();
        if (userInfo != null && !userInfo.isEmpty()) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Embedded user-info in URI is strictly prohibited");
        }

        String rawAuth = uri.getRawAuthority();
        if (rawAuth != null && (rawAuth.contains("@") || rawAuth.contains("%40"))) {
            throw new SandboxGuardViolation("SANDBOX GUARD VIOLATION: Embedded user-info or '@' in URI authority is strictly prohibited");
        }

        String uriString = uri.toString();
        for (String prohibitedRef : PROHIBITED_REFS) {
            if (uriString.contains(prohibitedRef)) {
                throw new SandboxGuardViolation("CRITICAL SECURITY VIOLATION: URI references prohibited ref '" 
                    + prohibitedRef + "'! Execution aborted.");
            }
        }
    }
}
