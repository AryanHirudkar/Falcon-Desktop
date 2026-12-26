package com.falcon.utils;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Cryptographic utility for hashing, verifying, and migrating passwords using PBKDF2WithHmacSHA256.
 *
 * Hash format:
 *   PBKDF2$<iterations>$<salt_hex>$<hash_hex>
 *
 * Security features:
 * - SecureRandom salt generation (16 bytes / 128 bits minimum)
 * - Configurable, strong iteration count (default 100,000)
 * - Constant-time comparison via MessageDigest.isEqual
 * - Defensive validation of format, iteration bounds, and hex characters
 * - Zero logging of passwords, salts, or hashes
 */
public final class PasswordHasher {

    public static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    public static final String PREFIX = "PBKDF2$";
    public static final int DEFAULT_ITERATIONS = 100_000;
    public static final int MIN_ITERATIONS = 10_000;
    public static final int MAX_ITERATIONS = 5_000_000;
    public static final int SALT_BYTES = 16;
    public static final int KEY_LENGTH_BITS = 256;

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private PasswordHasher() {}

    /**
     * Hashes a password using PBKDF2WithHmacSHA256 with the default iteration count
     * and a newly generated 16-byte cryptographically secure random salt.
     */
    public static String hash(String password) {
        return hash(password, DEFAULT_ITERATIONS);
    }

    /**
     * Hashes a password using the specified iteration count and a secure random salt.
     */
    public static String hash(String password, int iterations) {
        if (password == null) {
            throw new IllegalArgumentException("Password cannot be null");
        }
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            throw new IllegalArgumentException("Iteration count out of safe bounds: " + iterations);
        }

        byte[] salt = new byte[SALT_BYTES];
        SECURE_RANDOM.nextBytes(salt);

        byte[] hash = pbkdf2(password.toCharArray(), salt, iterations, KEY_LENGTH_BITS);
        return PREFIX + iterations + "$" + toHex(salt) + "$" + toHex(hash);
    }

    /**
     * Verifies an entered password against a stored PBKDF2 hash using constant-time comparison.
     * Defensively checks the format, iteration bounds, and hex validity.
     * Returns false if the format is invalid or credentials do not match.
     */
    public static boolean verify(String password, String storedHash) {
        if (password == null || storedHash == null || !storedHash.startsWith(PREFIX)) {
            return false;
        }

        String[] parts = storedHash.split("\\$");
        if (parts.length != 4) {
            return false;
        }

        if (!"PBKDF2".equals(parts[0])) {
            return false;
        }

        int iterations;
        try {
            iterations = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            return false;
        }

        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            return false;
        }

        byte[] salt = fromHex(parts[2]);
        byte[] expectedHash = fromHex(parts[3]);

        if (salt == null || salt.length < 8 || expectedHash == null || expectedHash.length < 16) {
            return false;
        }

        byte[] computedHash = pbkdf2(password.toCharArray(), salt, iterations, expectedHash.length * 8);
        return MessageDigest.isEqual(computedHash, expectedHash);
    }

    /**
     * Constant-time comparison for legacy plaintext passwords prior to upgrade.
     */
    public static boolean verifyLegacyPlaintext(String password, String storedPlaintext) {
        if (password == null || storedPlaintext == null) {
            return false;
        }
        byte[] a = password.getBytes(StandardCharsets.UTF_8);
        byte[] b = storedPlaintext.getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(a, b);
    }

    /**
     * Checks if a stored password string matches the PBKDF2 hash prefix.
     */
    public static boolean isHashed(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    private static byte[] pbkdf2(char[] password, byte[] salt, int iterations, int keyLengthBits) {
        try {
            PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, keyLengthBits);
            SecretKeyFactory skf = SecretKeyFactory.getInstance(ALGORITHM);
            return skf.generateSecret(spec).getEncoded();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("PBKDF2 algorithm unavailable", e);
        }
    }

    private static String toHex(byte[] bytes) {
        if (bytes == null) return "";
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(Character.forDigit((b >> 4) & 0xF, 16));
            sb.append(Character.forDigit(b & 0xF, 16));
        }
        return sb.toString();
    }

    private static byte[] fromHex(String hex) {
        if (hex == null || hex.isEmpty() || (hex.length() % 2 != 0)) {
            return null;
        }
        int len = hex.length();
        byte[] data = new byte[len / 2];
        for (int i = 0; i < len; i += 2) {
            int high = Character.digit(hex.charAt(i), 16);
            int low = Character.digit(hex.charAt(i + 1), 16);
            if (high == -1 || low == -1) {
                return null; // Invalid hex character
            }
            data[i / 2] = (byte) ((high << 4) + low);
        }
        return data;
    }
}
