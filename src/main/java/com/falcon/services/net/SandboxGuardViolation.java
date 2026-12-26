package com.falcon.services.net;

/**
 * Thrown when an outbound network request targets a destination that violates
 * sandbox isolation policies (e.g. non-HTTPS, wrong host, port mismatch, or production ref).
 */
public class SandboxGuardViolation extends SecurityException {

    public SandboxGuardViolation(String message) {
        super(message);
    }

    public SandboxGuardViolation(String message, Throwable cause) {
        super(message, cause);
    }
}
