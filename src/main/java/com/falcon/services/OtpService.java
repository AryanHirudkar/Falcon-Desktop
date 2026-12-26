package com.falcon.services;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;

/**
 * Generates, stores, and verifies 6-digit OTPs for email verification.
 * OTPs expire after 5 minutes (300 seconds).
 */
public class OtpService {

    public static final int OTP_LENGTH = 6;
    public static final long EXPIRY_SECONDS = 5 * 60; // 5 minutes

    private final SecureRandom random = new SecureRandom();

    private String currentOtp;
    private String currentEmail;
    private Instant generatedAt;

    /**
     * Generates a new 6-digit OTP for the given email.
     * Any previously stored OTP is invalidated.
     */
    public synchronized String generateOtp(String email) {
        if (email == null || email.isBlank()) {
            throw new IllegalArgumentException("Email cannot be empty when generating OTP.");
        }
        StringBuilder otp = new StringBuilder();
        for (int i = 0; i < OTP_LENGTH; i++) {
            otp.append(random.nextInt(10));
        }
        this.currentOtp = otp.toString();
        this.currentEmail = email.trim().toLowerCase();
        this.generatedAt = Instant.now();
        return currentOtp;
    }

    /**
     * Verifies the given OTP against the stored value.
     * Returns true only if the email matches, OTP matches, and it has not expired.
     */
    public synchronized boolean verifyOtp(String email, String otp) {
        if (currentOtp == null || currentEmail == null || generatedAt == null) {
            return false;
        }
        if (email == null || !currentEmail.equalsIgnoreCase(email.trim())) {
            return false;
        }
        if (isExpired()) {
            return false;
        }
        if (otp == null) {
            return false;
        }
        return currentOtp.equals(otp.trim());
    }

    /**
     * Returns true if the current OTP has expired or was never generated.
     */
    public synchronized boolean isExpired() {
        if (generatedAt == null) {
            return true;
        }
        return Instant.now().isAfter(generatedAt.plusSeconds(EXPIRY_SECONDS));
    }

    /**
     * Returns remaining seconds until expiration, or 0 if expired.
     */
    public synchronized long getRemainingSeconds() {
        if (generatedAt == null) {
            return 0;
        }
        long elapsed = Duration.between(generatedAt, Instant.now()).toSeconds();
        long remaining = EXPIRY_SECONDS - elapsed;
        return Math.max(0, remaining);
    }

    /**
     * Invalidates the current OTP.
     */
    public synchronized void invalidate() {
        this.currentOtp = null;
        this.currentEmail = null;
        this.generatedAt = null;
    }

    public synchronized String getCurrentEmail() {
        return currentEmail;
    }

    /**
     * Package-private or testing helper to inspect current OTP.
     */
    synchronized String peekCurrentOtp() {
        return currentOtp;
    }
}
