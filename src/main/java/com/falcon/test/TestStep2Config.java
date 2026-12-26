package com.falcon.test;

import com.falcon.services.net.SandboxConfig;
import com.falcon.services.net.SandboxDbTargetGuard;
import com.falcon.services.net.SandboxGuardViolation;
import com.falcon.services.net.SandboxTargetPolicy;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.util.*;

/**
 * Step 2 Offline Test Suite:
 * Validates SandboxConfig, SandboxDbTargetGuard, environment variable fail-closed policies,
 * database URL parsing and approved target enforcement, production ref rejection,
 * zero-properties-fallback, and secret redaction.
 *
 * STRICTLY OFFLINE: ZERO network calls, ZERO socket creation, ZERO database connections.
 */
public class TestStep2Config {

    private static int totalPassed = 0;
    private static int totalFailed = 0;

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("Starting Falcon Phase 3 Step 2 Config Verification");
        System.out.println("=================================================");

        try {
            testT2_01_ValidSandboxConfigDirectHost();
            testT2_02_ValidSandboxConfigRegionalPoolerHost();
            testT2_03_MissingEnvironmentVariablesFailClosed();
            testT2_04_ProhibitedProductionProjectRefRejection();
            testT2_05_MalformedSupabaseUrlRejection();
            testT2_06_DatabaseUrlSchemeValidation();
            testT2_07_DatabaseUrlHostPatternValidation();
            testT2_08_DatabaseUrlPortValidation();
            testT2_09_DatabaseUrlPoolerTenantUserValidation();
            testT2_10_DatabaseUrlQueryParametersAndDuplicateRejection();
            testT2_11_DatabaseUrlPathAndDatabaseNameValidation();
            testT2_12_ZeroFallbackAndZeroFileIoForProperties();
            testT2_13_SecretRedactionAndExceptionLeakagePrevention();

            System.out.println("\n=================================================");
            System.out.println("Step 2 Verification Summary: " + totalPassed + " PASSED, " + totalFailed + " FAILED");
            System.out.println("=================================================");

            if (totalFailed > 0) {
                System.err.println("Step 2 test suite FAILED with " + totalFailed + " errors.");
                System.exit(1);
            }
        } catch (Exception e) {
            System.err.println("Unexpected exception during Step 2 verification: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void assertTrue(String name, boolean condition) {
        if (condition) {
            totalPassed++;
            System.out.println("PASS: " + name);
        } else {
            totalFailed++;
            System.err.println("FAIL: " + name);
        }
    }

    private static void assertEquals(String name, Object expected, Object actual) {
        boolean match = Objects.equals(expected, actual);
        if (match) {
            totalPassed++;
            System.out.println("PASS: " + name);
        } else {
            totalFailed++;
            System.err.println("FAIL: " + name + " (expected: " + expected + ", actual: " + actual + ")");
        }
    }

    private static void assertThrowsGuardViolation(String name, Runnable runnable) {
        try {
            runnable.run();
            totalFailed++;
            System.err.println("FAIL: " + name + " (expected SandboxGuardViolation but nothing was thrown)");
        } catch (SandboxGuardViolation e) {
            totalPassed++;
            System.out.println("PASS: " + name + " (caught expected SandboxGuardViolation)");
        } catch (Throwable t) {
            totalFailed++;
            System.err.println("FAIL: " + name + " (expected SandboxGuardViolation but got " + t.getClass().getName() + ": " + t.getMessage() + ")");
        }
    }

    // --- Helper to build valid mock environment map ---
    private static Map<String, String> createValidDirectEnv() {
        Map<String, String> env = new HashMap<>();
        env.put(SandboxConfig.ENV_SUPABASE_URL, "https://pcvarwvjtiwxrjeupxgn.supabase.co");
        env.put(SandboxConfig.ENV_SUPABASE_KEY, "sb_dummy_sandbox_anon_key_12345");
        env.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require");
        return env;
    }

    private static Map<String, String> createValidPoolerEnv() {
        Map<String, String> env = new HashMap<>();
        env.put(SandboxConfig.ENV_SUPABASE_URL, "https://pcvarwvjtiwxrjeupxgn.supabase.co");
        env.put(SandboxConfig.ENV_SUPABASE_KEY, "sb_dummy_sandbox_anon_key_12345");
        env.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-us-east-1.pooler.supabase.com:6543/postgres?sslmode=require");
        return env;
    }

    // =========================================================================
    // Category 1: Valid Sandbox Config (Direct Host)
    // =========================================================================
    private static void testT2_01_ValidSandboxConfigDirectHost() {
        System.out.println("\n--- T2-01: Valid Sandbox Config (Direct Host) ---");

        // 1. Standard PostgreSQL URI
        Map<String, String> env = createValidDirectEnv();
        SandboxConfig config = SandboxConfig.load(env);
        assertTrue("T2-01a: Direct config loaded successfully", config != null);
        assertEquals("T2-01b: Supabase URL matches", "https://pcvarwvjtiwxrjeupxgn.supabase.co", config.getSupabaseUrl().toString());
        assertEquals("T2-01c: DB target host is direct host", SandboxDbTargetGuard.DIRECT_HOST, config.getDbTarget().getHost());
        assertEquals("T2-01d: DB target port is 5432", 5432, config.getDbTarget().getPort());
        assertEquals("T2-01e: DB target database is /postgres", "/postgres", config.getDbTarget().getDatabase());
        assertEquals("T2-01f: DB target username is postgres", "postgres", config.getDbTarget().getUsername());
        assertEquals("T2-01g: DB target sslmode is require", "require", config.getDbTarget().getSslMode());
        assertTrue("T2-01h: DB target isPooler is false", !config.getDbTarget().isPooler());
        assertTrue("T2-01i: DB target isJdbc is false", !config.getDbTarget().isJdbc());

        // 2. JDBC PostgreSQL URL
        env.put(SandboxConfig.ENV_DATABASE_URL, "jdbc:postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require");
        SandboxConfig jdbcConfig = SandboxConfig.load(env);
        assertTrue("T2-01j: JDBC direct config loaded successfully", jdbcConfig != null);
        assertTrue("T2-01k: DB target isJdbc is true", jdbcConfig.getDbTarget().isJdbc());
        assertEquals("T2-01l: DB target host matches", SandboxDbTargetGuard.DIRECT_HOST, jdbcConfig.getDbTarget().getHost());

        // 3. Direct host with tenant-qualified username postgres.pcvarwvjtiwxrjeupxgn
        env.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require");
        SandboxConfig tenantConfig = SandboxConfig.load(env);
        assertEquals("T2-01m: Direct host tenant username accepted", "postgres.pcvarwvjtiwxrjeupxgn", tenantConfig.getDbTarget().getUsername());
    }

    // =========================================================================
    // Category 2: Valid Sandbox Config (Regional Pooler Host)
    // =========================================================================
    private static void testT2_02_ValidSandboxConfigRegionalPoolerHost() {
        System.out.println("\n--- T2-02: Valid Sandbox Config (Regional Pooler Host) ---");

        // 1. Transaction mode pooler port 6543
        Map<String, String> env = createValidPoolerEnv();
        SandboxConfig config = SandboxConfig.load(env);
        assertTrue("T2-02a: Pooler config loaded successfully", config != null);
        assertEquals("T2-02b: DB target host is pooler host", "aws-0-us-east-1.pooler.supabase.com", config.getDbTarget().getHost());
        assertEquals("T2-02c: DB target port is 6543", 6543, config.getDbTarget().getPort());
        assertTrue("T2-02d: DB target isPooler is true", config.getDbTarget().isPooler());
        assertEquals("T2-02e: DB target username is tenant qualified", "postgres.pcvarwvjtiwxrjeupxgn", config.getDbTarget().getUsername());

        // 2. Session mode pooler port 5432
        env.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-eu-central-1.pooler.supabase.com:5432/postgres?sslmode=verify-full");
        SandboxConfig sessionConfig = SandboxConfig.load(env);
        assertEquals("T2-02f: Pooler port 5432 accepted", 5432, sessionConfig.getDbTarget().getPort());
        assertEquals("T2-02g: Pooler host eu-central-1 accepted", "aws-0-eu-central-1.pooler.supabase.com", sessionConfig.getDbTarget().getHost());
        assertEquals("T2-02h: sslmode verify-full accepted", "verify-full", sessionConfig.getDbTarget().getSslMode());

        // 3. JDBC pooler URL with sslmode verify-ca
        env.put(SandboxConfig.ENV_DATABASE_URL, "jdbc:postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-ap-southeast-1.pooler.supabase.com:6543/postgres?sslmode=verify-ca");
        SandboxConfig jdbcPooler = SandboxConfig.load(env);
        assertTrue("T2-02i: JDBC pooler config loaded successfully", jdbcPooler.getDbTarget().isJdbc());
        assertEquals("T2-02j: sslmode verify-ca accepted", "verify-ca", jdbcPooler.getDbTarget().getSslMode());
    }

    // =========================================================================
    // Category 3: Missing Environment Variables Fail Closed
    // =========================================================================
    private static void testT2_03_MissingEnvironmentVariablesFailClosed() {
        System.out.println("\n--- T2-03: Missing Environment Variables Fail Closed ---");

        // 1. Null environment map
        assertThrowsGuardViolation("T2-03a: Null env map throws", () -> SandboxConfig.load(null));

        // 2. Missing SANDBOX_SUPABASE_URL
        Map<String, String> envMissingUrl = createValidDirectEnv();
        envMissingUrl.remove(SandboxConfig.ENV_SUPABASE_URL);
        assertThrowsGuardViolation("T2-03b: Missing SANDBOX_SUPABASE_URL throws", () -> SandboxConfig.load(envMissingUrl));

        // 3. Empty/whitespace SANDBOX_SUPABASE_URL
        Map<String, String> envBlankUrl = createValidDirectEnv();
        envBlankUrl.put(SandboxConfig.ENV_SUPABASE_URL, "   ");
        assertThrowsGuardViolation("T2-03c: Whitespace SANDBOX_SUPABASE_URL throws", () -> SandboxConfig.load(envBlankUrl));

        // 4. Missing SANDBOX_SUPABASE_KEY
        Map<String, String> envMissingKey = createValidDirectEnv();
        envMissingKey.remove(SandboxConfig.ENV_SUPABASE_KEY);
        assertThrowsGuardViolation("T2-03d: Missing SANDBOX_SUPABASE_KEY throws", () -> SandboxConfig.load(envMissingKey));

        // 5. Empty/whitespace SANDBOX_SUPABASE_KEY
        Map<String, String> envBlankKey = createValidDirectEnv();
        envBlankKey.put(SandboxConfig.ENV_SUPABASE_KEY, "");
        assertThrowsGuardViolation("T2-03e: Empty SANDBOX_SUPABASE_KEY throws", () -> SandboxConfig.load(envBlankKey));

        // 6. Missing SANDBOX_DATABASE_URL
        Map<String, String> envMissingDb = createValidDirectEnv();
        envMissingDb.remove(SandboxConfig.ENV_DATABASE_URL);
        assertThrowsGuardViolation("T2-03f: Missing SANDBOX_DATABASE_URL throws", () -> SandboxConfig.load(envMissingDb));

        // 7. Empty/whitespace SANDBOX_DATABASE_URL
        Map<String, String> envBlankDb = createValidDirectEnv();
        envBlankDb.put(SandboxConfig.ENV_DATABASE_URL, "  \t\n ");
        assertThrowsGuardViolation("T2-03g: Whitespace SANDBOX_DATABASE_URL throws", () -> SandboxConfig.load(envBlankDb));
    }

    // =========================================================================
    // Category 4: Prohibited Project Ref Rejection
    // =========================================================================
    private static void testT2_04_ProhibitedProductionProjectRefRejection() {
        System.out.println("\n--- T2-04: Prohibited Project Ref Rejection ---");

        for (String prodRef : SandboxTargetPolicy.PROHIBITED_REFS) {
            // 1. Prohibited ref in SANDBOX_SUPABASE_URL
            Map<String, String> envProdUrl = createValidDirectEnv();
            envProdUrl.put(SandboxConfig.ENV_SUPABASE_URL, "https://" + prodRef + ".supabase.co");
            assertThrowsGuardViolation("T2-04a: Prohibited ref (" + prodRef + ") in Supabase URL rejected", () -> SandboxConfig.load(envProdUrl));

            // 2. Prohibited ref in SANDBOX_SUPABASE_KEY
            Map<String, String> envProdKey = createValidDirectEnv();
            envProdKey.put(SandboxConfig.ENV_SUPABASE_KEY, "sbp_" + prodRef + "_key");
            assertThrowsGuardViolation("T2-04b: Prohibited ref (" + prodRef + ") in Supabase key rejected", () -> SandboxConfig.load(envProdKey));

            // 3. Prohibited ref in SANDBOX_DATABASE_URL host
            Map<String, String> envProdDbHost = createValidDirectEnv();
            envProdDbHost.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres:fixture-password@db." + prodRef + ".supabase.co:5432/postgres?sslmode=require");
            assertThrowsGuardViolation("T2-04c: Prohibited ref (" + prodRef + ") in DB URL host rejected", () -> SandboxConfig.load(envProdDbHost));

            // 4. Prohibited ref in pooler username
            Map<String, String> envProdPoolerUser = createValidPoolerEnv();
            envProdPoolerUser.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres." + prodRef + ":fixture-0cd7d5d12e38@example.invalid:6543/postgres?sslmode=require");
            assertThrowsGuardViolation("T2-04d: Prohibited ref (" + prodRef + ") in pooler username rejected", () -> SandboxConfig.load(envProdPoolerUser));

            // 5. Prohibited ref in DB password
            Map<String, String> envProdDbPass = createValidDirectEnv();
            envProdDbPass.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres:" + prodRef + "@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require");
            assertThrowsGuardViolation("T2-04e: Prohibited ref (" + prodRef + ") in DB password rejected", () -> SandboxConfig.load(envProdDbPass));

            // 6. Prohibited ref in query parameter
            Map<String, String> envProdDbQuery = createValidDirectEnv();
            envProdDbQuery.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require&target=" + prodRef);
            assertThrowsGuardViolation("T2-04f: Prohibited ref (" + prodRef + ") in DB query param rejected", () -> SandboxConfig.load(envProdDbQuery));
        }
    }

    // =========================================================================
    // Category 5: Malformed Supabase URL Rejection
    // =========================================================================
    private static void testT2_05_MalformedSupabaseUrlRejection() {
        System.out.println("\n--- T2-05: Malformed Supabase URL Rejection ---");

        // 1. Non-HTTPS scheme
        Map<String, String> envHttp = createValidDirectEnv();
        envHttp.put(SandboxConfig.ENV_SUPABASE_URL, "http://pcvarwvjtiwxrjeupxgn.supabase.co");
        assertThrowsGuardViolation("T2-05a: Non-HTTPS Supabase URL rejected", () -> SandboxConfig.load(envHttp));

        // 2. Explicit unauthorized port
        Map<String, String> envPort = createValidDirectEnv();
        envPort.put(SandboxConfig.ENV_SUPABASE_URL, "https://pcvarwvjtiwxrjeupxgn.supabase.co:8443");
        assertThrowsGuardViolation("T2-05b: Unauthorized port on Supabase URL rejected", () -> SandboxConfig.load(envPort));

        // 3. User-info present in Supabase URL
        Map<String, String> envUserInfo = createValidDirectEnv();
        envUserInfo.put(SandboxConfig.ENV_SUPABASE_URL, "https://user:fixture-e6eaa4946faa@example.invalid");
        assertThrowsGuardViolation("T2-05c: User-info in Supabase URL rejected", () -> SandboxConfig.load(envUserInfo));

        // 4. Malformed syntax
        Map<String, String> envMalformed = createValidDirectEnv();
        envMalformed.put(SandboxConfig.ENV_SUPABASE_URL, "https://[invalid-host:port");
        assertThrowsGuardViolation("T2-05d: Malformed Supabase URL syntax rejected", () -> SandboxConfig.load(envMalformed));

        // 5. Wrong host
        Map<String, String> envWrongHost = createValidDirectEnv();
        envWrongHost.put(SandboxConfig.ENV_SUPABASE_URL, "https://otherproject.supabase.co");
        assertThrowsGuardViolation("T2-05e: Foreign host in Supabase URL rejected", () -> SandboxConfig.load(envWrongHost));
    }

    // =========================================================================
    // Category 6: Database URL Scheme Validation
    // =========================================================================
    private static void testT2_06_DatabaseUrlSchemeValidation() {
        System.out.println("\n--- T2-06: Database URL Scheme Validation ---");

        assertThrowsGuardViolation("T2-06a: MySQL scheme rejected", () ->
            SandboxDbTargetGuard.validate("mysql://postgres:fixture-f1af181b7ede@example.invalid:5432/postgres?sslmode=require"));

        assertThrowsGuardViolation("T2-06b: JDBC MySQL scheme rejected", () ->
            SandboxDbTargetGuard.validate("jdbc:mysql://postgres:fixture-f1af181b7ede@example.invalid:5432/postgres?sslmode=require"));

        assertThrowsGuardViolation("T2-06c: HTTP scheme rejected", () ->
            SandboxDbTargetGuard.validate("http://db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require"));

        assertThrowsGuardViolation("T2-06d: FTP scheme rejected", () ->
            SandboxDbTargetGuard.validate("ftp://db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require"));

        assertThrowsGuardViolation("T2-06e: Missing scheme rejected", () ->
            SandboxDbTargetGuard.validate("db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require"));
    }

    // =========================================================================
    // Category 7: Database URL Host Pattern Validation
    // =========================================================================
    private static void testT2_07_DatabaseUrlHostPatternValidation() {
        System.out.println("\n--- T2-07: Database URL Host Pattern Validation ---");

        // 1. Arbitrary host ending in pooler.supabase.com
        assertThrowsGuardViolation("T2-07a: Arbitrary pooler host rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@evil.pooler.supabase.com:6543/postgres?sslmode=require"));

        // 2. Attacker subdomain appended to pooler host
        assertThrowsGuardViolation("T2-07b: Spoofed subdomain rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-us-east-1.pooler.supabase.com.attacker.com:6543/postgres?sslmode=require"));

        // 3. Different direct supabase host
        assertThrowsGuardViolation("T2-07c: Foreign direct Supabase host rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.someotherproject.supabase.co:5432/postgres?sslmode=require"));

        // 4. Localhost
        assertThrowsGuardViolation("T2-07d: Localhost rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@localhost:5432/postgres?sslmode=require"));

        // 5. IP address
        assertThrowsGuardViolation("T2-07e: IP address rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@127.0.0.1:5432/postgres?sslmode=require"));
    }

    // =========================================================================
    // Category 8: Database URL Port Validation
    // =========================================================================
    private static void testT2_08_DatabaseUrlPortValidation() {
        System.out.println("\n--- T2-08: Database URL Port Validation ---");

        // 1. Direct host with port 5433
        assertThrowsGuardViolation("T2-08a: Direct host port 5433 rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5433/postgres?sslmode=require"));

        // 2. Direct host with port 6543
        assertThrowsGuardViolation("T2-08b: Direct host port 6543 rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:6543/postgres?sslmode=require"));

        // 3. Direct host with missing/default port (must be explicitly 5432)
        assertThrowsGuardViolation("T2-08c: Direct host with omitted port rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co/postgres?sslmode=require"));

        // 4. Pooler host with port 5433
        assertThrowsGuardViolation("T2-08d: Pooler host port 5433 rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-us-east-1.pooler.supabase.com:5433/postgres?sslmode=require"));

        // 5. Pooler host with port 80
        assertThrowsGuardViolation("T2-08e: Pooler host port 80 rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-us-east-1.pooler.supabase.com:80/postgres?sslmode=require"));

        // 6. Pooler host with port 443
        assertThrowsGuardViolation("T2-08f: Pooler host port 443 rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-us-east-1.pooler.supabase.com:443/postgres?sslmode=require"));

        // 7. Pooler host with port 9999
        assertThrowsGuardViolation("T2-08g: Pooler host port 9999 rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-us-east-1.pooler.supabase.com:9999/postgres?sslmode=require"));
    }

    // =========================================================================
    // Category 9: Database URL Pooler Tenant User Validation
    // =========================================================================
    private static void testT2_09_DatabaseUrlPoolerTenantUserValidation() {
        System.out.println("\n--- T2-09: Database URL Pooler Tenant User Validation ---");

        // 1. Plain username on pooler host (missing .pcvarwvjtiwxrjeupxgn)
        assertThrowsGuardViolation("T2-09a: Plain username on pooler rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@aws-0-us-east-1.pooler.supabase.com:6543/postgres?sslmode=require"));

        // 2. Wrong tenant suffix on pooler host
        assertThrowsGuardViolation("T2-09b: Wrong tenant suffix on pooler rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.otherproject:fixture-password@aws-0-us-east-1.pooler.supabase.com:6543/postgres?sslmode=require"));

        // 3. Missing role prefix (.pcvarwvjtiwxrjeupxgn without prefix)
        assertThrowsGuardViolation("T2-09c: Missing role prefix on pooler rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-us-east-1.pooler.supabase.com:6543/postgres?sslmode=require"));

        // 4. Missing username entirely on pooler
        assertThrowsGuardViolation("T2-09d: Missing username on pooler rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://:fixture-0cd7d5d12e38@example.invalid:6543/postgres?sslmode=require"));

        // 5. Direct host with foreign tenant suffix
        assertThrowsGuardViolation("T2-09e: Foreign tenant suffix on direct host rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.foreignproject:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require"));
    }

    // =========================================================================
    // Category 10: Database URL Query Parameters & Duplicate Rejection
    // =========================================================================
    private static void testT2_10_DatabaseUrlQueryParametersAndDuplicateRejection() {
        System.out.println("\n--- T2-10: Database URL Query Parameters & Duplicate Rejection ---");

        // 1. Duplicate sslmode with conflict
        assertThrowsGuardViolation("T2-10a: Duplicate conflicting sslmode rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require&sslmode=disable"));

        // 2. Duplicate sslmode identical
        assertThrowsGuardViolation("T2-10b: Duplicate identical sslmode rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require&sslmode=require"));

        // 3. Duplicate other parameter
        assertThrowsGuardViolation("T2-10c: Duplicate non-ssl query param rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require&app=1&app=2"));

        // 4. Insecure sslmode=disable
        assertThrowsGuardViolation("T2-10d: sslmode=disable rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=disable"));

        // 5. Insecure sslmode=allow
        assertThrowsGuardViolation("T2-10e: sslmode=allow rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=allow"));

        // 6. Insecure sslmode=prefer
        assertThrowsGuardViolation("T2-10f: sslmode=prefer rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=prefer"));

        // 7. Missing sslmode parameter
        assertThrowsGuardViolation("T2-10g: Missing sslmode rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres"));

        // 8. Empty query parameter token (&&)
        assertThrowsGuardViolation("T2-10h: Empty query param token rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require&&foo=1"));

        // 9. Malformed query parameter without '='
        assertThrowsGuardViolation("T2-10i: Query param without '=' rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode"));
    }

    // =========================================================================
    // Category 11: Database URL Path / Database Name Validation
    // =========================================================================
    private static void testT2_11_DatabaseUrlPathAndDatabaseNameValidation() {
        System.out.println("\n--- T2-11: Database URL Path & Database Name Validation ---");

        // 1. Missing database path
        assertThrowsGuardViolation("T2-11a: Missing database path rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432?sslmode=require"));

        // 2. Root slash with empty database name
        assertThrowsGuardViolation("T2-11b: Empty database name '/' rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/?sslmode=require"));

        // 3. Non-postgres database name
        assertThrowsGuardViolation("T2-11c: Non-postgres database name rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/other_db?sslmode=require"));

        // 4. Nested paths
        assertThrowsGuardViolation("T2-11d: Nested database subpath rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres/extra?sslmode=require"));

        // 5. Fragment in URL
        assertThrowsGuardViolation("T2-11e: URL fragment rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require#frag"));
    }

    // =========================================================================
    // Category 12: Zero Fallback & Zero File I/O for Properties
    // =========================================================================
    private static void testT2_12_ZeroFallbackAndZeroFileIoForProperties() {
        System.out.println("\n--- T2-12: Zero Fallback & Zero File I/O for Properties ---");

        // 1. Empty environment map fails closed immediately without reading any files
        Map<String, String> emptyEnv = Collections.emptyMap();
        assertThrowsGuardViolation("T2-12a: Empty env map fails closed without fallback", () -> SandboxConfig.load(emptyEnv));

        // 2. Inspect SandboxConfig class structure via reflection: verify no File, FileInputStream, or Properties fields
        boolean hasForbiddenField = false;
        for (Field f : SandboxConfig.class.getDeclaredFields()) {
            Class<?> type = f.getType();
            if (type.getName().contains("Properties") || type.getName().contains("File") || type.getName().contains("InputStream")) {
                hasForbiddenField = true;
                break;
            }
        }
        assertTrue("T2-12b: SandboxConfig has no File/Properties/Stream fields", !hasForbiddenField);

        // 3. Inspect SandboxConfig methods: verify no fallback methods
        boolean hasFallbackMethod = false;
        for (Method m : SandboxConfig.class.getDeclaredMethods()) {
            if (m.getName().toLowerCase(Locale.ROOT).contains("fallback") || m.getName().toLowerCase(Locale.ROOT).contains("file")) {
                hasFallbackMethod = true;
                break;
            }
        }
        assertTrue("T2-12c: SandboxConfig has no fallback or file loading methods", !hasFallbackMethod);
    }

    // =========================================================================
    // Category 13: Secret Redaction & Exception Leakage Prevention
    // =========================================================================
    private static void testT2_13_SecretRedactionAndExceptionLeakagePrevention() {
        System.out.println("\n--- T2-13: Secret Redaction & Exception Leakage Prevention ---");

        String dummySecretPassword = "SUPER_SECRET_SANDBOX_PWD_xyz999_SpecialToken";
        String dummySecretKey = "sb_secret_FIXTURE";

        // 1. Exception for invalid sslmode does NOT leak dummySecretPassword
        try {
            SandboxDbTargetGuard.validate("postgresql://postgres:" + dummySecretPassword + "@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=disable");
            totalFailed++;
            System.err.println("FAIL: T2-13a: Expected exception but passed");
        } catch (SandboxGuardViolation e) {
            String msg = e.getMessage();
            boolean leaked = msg.contains(dummySecretPassword);
            assertTrue("T2-13a: Exception does not leak secret password on invalid sslmode", !leaked);
        }

        // 2. Exception for invalid host does NOT leak dummySecretPassword
        try {
            SandboxDbTargetGuard.validate("postgresql://postgres:" + dummySecretPassword + "@evil.pooler.supabase.com:6543/postgres?sslmode=require");
            totalFailed++;
            System.err.println("FAIL: T2-13b: Expected exception but passed");
        } catch (SandboxGuardViolation e) {
            String msg = e.getMessage();
            boolean leaked = msg.contains(dummySecretPassword);
            assertTrue("T2-13b: Exception does not leak secret password on invalid host", !leaked);
        }

        // 3. Exception for malformed syntax does NOT leak dummySecretPassword
        try {
            SandboxDbTargetGuard.validate("postgresql://postgres:" + dummySecretPassword + "@[broken-host:5432/postgres?sslmode=require");
            totalFailed++;
            System.err.println("FAIL: T2-13c: Expected exception but passed");
        } catch (SandboxGuardViolation e) {
            String msg = e.getMessage();
            boolean leaked = msg.contains(dummySecretPassword);
            assertTrue("T2-13c: Exception does not leak secret password on malformed URL", !leaked);
        }

        // 4. Exception for duplicate query params does NOT leak dummySecretPassword
        try {
            SandboxDbTargetGuard.validate("postgresql://postgres:" + dummySecretPassword + "@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require&sslmode=require");
            totalFailed++;
            System.err.println("FAIL: T2-13d: Expected exception but passed");
        } catch (SandboxGuardViolation e) {
            String msg = e.getMessage();
            boolean leaked = msg.contains(dummySecretPassword);
            assertTrue("T2-13d: Exception does not leak secret password on duplicate params", !leaked);
        }

        // 5. Valid config toString() redacts secret key and DB password
        Map<String, String> env = new HashMap<>();
        env.put(SandboxConfig.ENV_SUPABASE_URL, "https://pcvarwvjtiwxrjeupxgn.supabase.co");
        env.put(SandboxConfig.ENV_SUPABASE_KEY, dummySecretKey);
        env.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres:" + dummySecretPassword + "@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require");

        SandboxConfig config = SandboxConfig.load(env);
        String configStr = config.toString();

        assertTrue("T2-13e: toString contains [REDACTED]", configStr.contains("[REDACTED]"));
        assertTrue("T2-13f: toString does NOT leak supabase key", !configStr.contains(dummySecretKey));
        assertTrue("T2-13g: toString does NOT leak database password", !configStr.contains(dummySecretPassword));

        // 6. ParsedDbTarget toString() sanitized credentials
        String dbTargetStr = config.getDbTarget().toString();
        assertTrue("T2-13h: ParsedDbTarget toString does NOT leak database password", !dbTargetStr.contains(dummySecretPassword));
        assertEquals("T2-13i: ParsedDbTarget sanitized format correct",
            "postgresql://fixture-66dcbf9ee9b2@example.invalid:5432/postgres?sslmode=require", dbTargetStr);
    }
}
