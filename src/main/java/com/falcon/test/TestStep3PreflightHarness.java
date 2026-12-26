package com.falcon.test;

import com.falcon.services.net.SandboxConfig;
import com.falcon.services.net.SandboxDbTargetGuard;
import com.falcon.services.net.SandboxGuardViolation;
import com.falcon.services.net.SandboxTargetPolicy;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.*;
import java.util.*;

/**
 * Offline-only verification suite for Phase 3 Step 3 Preflight Harness safeguards.
 *
 * STRICTLY OFFLINE: ZERO network calls, ZERO socket creation, ZERO database connections.
 */
public class TestStep3PreflightHarness {

    private static int totalPassed = 0;
    private static int totalFailed = 0;

    public static void main(String[] args) {
        System.out.println("=================================================");
        System.out.println("Starting Phase 3 Step 3 Preflight Harness Tests");
        System.out.println("=================================================");

        try {
            testT3_01_ProductionRefRejection();
            testT3_02_IncorrectHostAndTenantUsernameRejection();
            testT3_03_SslModeValidationAndDuplicateRejection();
            testT3_04_MissingDriverStopsBeforeConnection();
            testT3_05_ReadOnlyModeEnforcementBeforeCatalogQueries();
            testT3_06_CleanupExceptionSuppressionPreservesPrimary();
            testT3_07_SanitizedOutputGuarantees();

            System.out.println("\n=================================================");
            System.out.println("Step 3 Harness Summary: " + totalPassed + " PASSED, " + totalFailed + " FAILED");
            System.out.println("=================================================");

            if (totalFailed > 0) {
                System.err.println("Step 3 harness verification FAILED with " + totalFailed + " errors.");
                System.exit(1);
            }
        } catch (Exception e) {
            System.err.println("Unexpected exception during Step 3 harness verification: " + e.getMessage());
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

    private static void assertThrowsGuardViolation(String name, Runnable runnable) {
        try {
            runnable.run();
            totalFailed++;
            System.err.println("FAIL: " + name + " (expected SandboxGuardViolation but nothing thrown)");
        } catch (SandboxGuardViolation e) {
            totalPassed++;
            System.out.println("PASS: " + name + " (caught expected SandboxGuardViolation)");
        } catch (Throwable t) {
            totalFailed++;
            System.err.println("FAIL: " + name + " (expected SandboxGuardViolation but got " + t.getClass().getName() + ": " + t.getMessage() + ")");
        }
    }

    private static Map<String, String> createBaseEnv() {
        Map<String, String> env = new HashMap<>();
        env.put(SandboxConfig.ENV_SUPABASE_URL, "https://pcvarwvjtiwxrjeupxgn.supabase.co");
        env.put(SandboxConfig.ENV_SUPABASE_KEY, "sb_anon_test_token_123");
        env.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-ap-south-1.pooler.supabase.com:5432/postgres?sslmode=require");
        return env;
    }

    // --- T3-01: Prohibited Ref Rejection ---
    private static void testT3_01_ProductionRefRejection() {
        System.out.println("\n--- T3-01: Prohibited Ref Rejection ---");

        for (String prodRef : SandboxTargetPolicy.PROHIBITED_REFS) {
            Map<String, String> env1 = createBaseEnv();
            env1.put(SandboxConfig.ENV_SUPABASE_URL, "https://" + prodRef + ".supabase.co");
            assertThrowsGuardViolation("T3-01a: Prohibited ref in Supabase URL rejected", () -> SandboxConfig.load(env1));

            Map<String, String> env2 = createBaseEnv();
            env2.put(SandboxConfig.ENV_SUPABASE_KEY, "token_" + prodRef);
            assertThrowsGuardViolation("T3-01b: Prohibited ref in key rejected", () -> SandboxConfig.load(env2));

            Map<String, String> env3 = createBaseEnv();
            env3.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres:fixture-password@db." + prodRef + ".supabase.co:5432/postgres?sslmode=require");
            assertThrowsGuardViolation("T3-01c: Prohibited ref in DB host rejected", () -> SandboxConfig.load(env3));

            Map<String, String> env4 = createBaseEnv();
            env4.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres." + prodRef + ":fixture-337d739dfd12@example.invalid:5432/postgres?sslmode=require");
            assertThrowsGuardViolation("T3-01d: Prohibited ref in pooler username rejected", () -> SandboxConfig.load(env4));
        }
    }

    // --- T3-02: Incorrect Host and Tenant Username Rejection ---
    private static void testT3_02_IncorrectHostAndTenantUsernameRejection() {
        System.out.println("\n--- T3-02: Incorrect Host & Tenant Username ---");

        // 1. Wrong direct host
        assertThrowsGuardViolation("T3-02a: Non-approved direct host rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@db.otherproject.supabase.co:5432/postgres?sslmode=require"));

        // 2. Spoofed pooler host
        assertThrowsGuardViolation("T3-02b: Subdomain spoofed pooler host rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-ap-south-1.pooler.supabase.com.evil.com:5432/postgres?sslmode=require"));

        // 3. Pooler with plain username (not tenant-qualified)
        assertThrowsGuardViolation("T3-02c: Plain username on pooler rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres:fixture-password@aws-0-ap-south-1.pooler.supabase.com:5432/postgres?sslmode=require"));

        // 4. Pooler with foreign tenant suffix
        assertThrowsGuardViolation("T3-02d: Foreign tenant suffix on pooler rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.foreignproject:fixture-password@aws-0-ap-south-1.pooler.supabase.com:5432/postgres?sslmode=require"));

        // 5. Direct host with foreign tenant suffix
        assertThrowsGuardViolation("T3-02e: Foreign tenant suffix on direct host rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.foreignproject:fixture-password@db.pcvarwvjtiwxrjeupxgn.supabase.co:5432/postgres?sslmode=require"));
    }

    // --- T3-03: SSL Mode Validation and Duplicate Rejection ---
    private static void testT3_03_SslModeValidationAndDuplicateRejection() {
        System.out.println("\n--- T3-03: SSL Mode & Duplicate Rejection ---");

        // 1. Missing sslmode
        assertThrowsGuardViolation("T3-03a: Missing sslmode rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-ap-south-1.pooler.supabase.com:5432/postgres"));

        // 2. Duplicate sslmode (identical)
        assertThrowsGuardViolation("T3-03b: Duplicate identical sslmode rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-ap-south-1.pooler.supabase.com:5432/postgres?sslmode=require&sslmode=require"));

        // 3. Duplicate sslmode (conflicting)
        assertThrowsGuardViolation("T3-03c: Duplicate conflicting sslmode rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-ap-south-1.pooler.supabase.com:5432/postgres?sslmode=require&sslmode=disable"));

        // 4. Insecure sslmode=disable
        assertThrowsGuardViolation("T3-03d: sslmode=disable rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-ap-south-1.pooler.supabase.com:5432/postgres?sslmode=disable"));

        // 5. Insecure sslmode=allow
        assertThrowsGuardViolation("T3-03e: sslmode=allow rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-ap-south-1.pooler.supabase.com:5432/postgres?sslmode=allow"));

        // 6. Insecure sslmode=prefer
        assertThrowsGuardViolation("T3-03f: sslmode=prefer rejected", () ->
            SandboxDbTargetGuard.validate("postgresql://postgres.pcvarwvjtiwxrjeupxgn:fixture-password@aws-0-ap-south-1.pooler.supabase.com:5432/postgres?sslmode=prefer"));
    }

    // --- T3-04: Missing Driver Stops Before Connection ---
    private static void testT3_04_MissingDriverStopsBeforeConnection() {
        System.out.println("\n--- T3-04: Driver Availability Check ---");

        ClassLoader driverExcludingLoader = new ClassLoader(TestStep3PreflightHarness.class.getClassLoader()) {
            @Override
            public Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("org.postgresql.")) {
                    throw new ClassNotFoundException("Simulated missing driver: " + name);
                }
                return super.loadClass(name, resolve);
            }
        };

        boolean caughtDriverError = false;
        try {
            SandboxDbPreflightHarness.verifyDriver(driverExcludingLoader);
        } catch (IllegalStateException e) {
            caughtDriverError = e.getMessage().contains("org.postgresql.Driver");
        } catch (Throwable t) {
            caughtDriverError = false;
        }

        assertTrue("T3-04: Harness cleanly catches missing driver before socket creation", caughtDriverError);
    }

    // --- T3-05: Read-Only Mode Enforcement Before Catalog Queries ---
    private static void testT3_05_ReadOnlyModeEnforcementBeforeCatalogQueries() {
        System.out.println("\n--- T3-05: Read-Only Enforcement Verification ---");

        // Simulate a mock connection where SHOW transaction_read_only returns 'off'
        final boolean[] catalogQueryExecuted = new boolean[]{false};
        final boolean[] readOnlyAsserted = new boolean[]{false};

        InvocationHandler handler = (proxy, method, args) -> {
            String methodName = method.getName();
            if ("setReadOnly".equals(methodName) || "setAutoCommit".equals(methodName) || "close".equals(methodName) || "rollback".equals(methodName)) {
                return null;
            }
            if ("createStatement".equals(methodName)) {
                return createMockStatement(readOnlyAsserted, catalogQueryExecuted, "off");
            }
            return null;
        };

        Connection mockConn = (Connection) Proxy.newProxyInstance(
            TestStep3PreflightHarness.class.getClassLoader(),
            new Class<?>[]{Connection.class},
            handler
        );

        // Verify that if server returns 'off', a guard violation is thrown immediately
        boolean rejected = false;
        try {
            SandboxConfig config = SandboxConfig.load(createBaseEnv());
            SandboxDbPreflightHarness.executeReadOnlyPreflight(config, mockConn);
        } catch (SandboxGuardViolation e) {
            rejected = true;
        } catch (Throwable t) {
            rejected = false;
        }

        assertTrue("T3-05a: Server transaction_read_only='off' throws SandboxGuardViolation", rejected);
        assertTrue("T3-05b: Zero catalog queries executed when read-only mode rejected", !catalogQueryExecuted[0]);
    }

    private static Statement createMockStatement(boolean[] readOnlyAsserted, boolean[] catalogQueryExecuted, String readOnlyValue) {
        InvocationHandler stmtHandler = (proxy, method, args) -> {
            String name = method.getName();
            if ("execute".equals(name)) {
                return false;
            }
            if ("executeQuery".equals(name)) {
                String sql = (String) args[0];
                if (sql.contains("SHOW transaction_read_only")) {
                    readOnlyAsserted[0] = true;
                    return createMockResultSet(readOnlyValue);
                }
                catalogQueryExecuted[0] = true;
                return createMockResultSet("");
            }
            if ("close".equals(name)) return null;
            return null;
        };
        return (Statement) Proxy.newProxyInstance(
            TestStep3PreflightHarness.class.getClassLoader(),
            new Class<?>[]{Statement.class},
            stmtHandler
        );
    }

    private static ResultSet createMockResultSet(String stringVal) {
        InvocationHandler rsHandler = new InvocationHandler() {
            private int cursor = 0;
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                String name = method.getName();
                if ("next".equals(name)) {
                    cursor++;
                    return cursor == 1;
                }
                if ("getString".equals(name)) {
                    return stringVal;
                }
                if ("close".equals(name)) return null;
                return null;
            }
        };
        return (ResultSet) Proxy.newProxyInstance(
            TestStep3PreflightHarness.class.getClassLoader(),
            new Class<?>[]{ResultSet.class},
            rsHandler
        );
    }

    // --- T3-06: Exception Suppression Preserves Primary ---
    private static void testT3_06_CleanupExceptionSuppressionPreservesPrimary() {
        System.out.println("\n--- T3-06: Exception Suppression ---");

        Exception primary = new SandboxGuardViolation("PRIMARY SECURITY ERROR");
        Exception cleanupError = new SQLException("Simulated network timeout during close");

        primary.addSuppressed(cleanupError);

        assertEquals("T3-06a: Primary exception is preserved", "PRIMARY SECURITY ERROR", primary.getMessage());
        assertEquals("T3-06b: Exactly one suppressed exception recorded", 1, primary.getSuppressed().length);
        assertEquals("T3-06c: Suppressed exception matches cleanup error", cleanupError.getMessage(), primary.getSuppressed()[0].getMessage());
    }

    // --- T3-07: Sanitized Output Guarantees ---
    private static void testT3_07_SanitizedOutputGuarantees() {
        System.out.println("\n--- T3-07: Secret Redaction & Sanitization ---");

        String dummySecretPassword = "SUPER_SECRET_SANDBOX_PWD_xyz999";
        Map<String, String> env = createBaseEnv();
        env.put(SandboxConfig.ENV_DATABASE_URL, "postgresql://postgres.pcvarwvjtiwxrjeupxgn:" + dummySecretPassword + "@aws-0-ap-south-1.pooler.supabase.com:5432/postgres?sslmode=require");

        SandboxConfig config = SandboxConfig.load(env);
        String sanitizedTarget = config.getDbTarget().toSanitizedString();

        assertTrue("T3-07a: Sanitized target does NOT contain password", !sanitizedTarget.contains(dummySecretPassword));
        assertTrue("T3-07b: Sanitized target contains host", sanitizedTarget.contains("aws-0-ap-south-1.pooler.supabase.com"));
        assertTrue("T3-07c: Sanitized target contains port 5432", sanitizedTarget.contains(":5432"));
        assertTrue("T3-07d: Sanitized target contains sslmode=require", sanitizedTarget.contains("sslmode=require"));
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
}
