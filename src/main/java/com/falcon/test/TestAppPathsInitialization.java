package com.falcon.test;

import com.falcon.app.AppPaths;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Comparator;

/**
 * Automated regression test suite for Issue 2 (Installer and Data Directory).
 * Verifies:
 * 1. Fresh installation initializes cleanly without throwing exceptions or prompting for legacy folders.
 * 2. Directory structure (data, config, logs, versions, backups) is created.
 * 3. Configuration templates are provisioned into config/ when missing.
 * 4. Existing installations / upgrades with data/falcon.db are preserved without data loss.
 * 5. Explicit migration via -Dfalcon.legacy.dir copies data safely.
 * 6. Marker files (.migration-complete) prevent repeated migration overhead.
 */
public class TestAppPathsInitialization {

    private static int checksPassed = 0;

    private static void check(String description, boolean condition) {
        if (!condition) {
            System.err.println("  [FAIL] " + description);
            throw new AssertionError("Test assertion failed: " + description);
        }
        System.out.println("  [PASS] " + description);
        checksPassed++;
    }

    public static void main(String[] args) {
        System.out.println("================================================================================");
        System.out.println("TEST SUITE: TestAppPathsInitialization (Issue 2 Data Directory & Startup)");
        System.out.println("================================================================================");

        Path tempBase = null;
        try {
            tempBase = Files.createTempDirectory("falcon_test_apppaths_");

            testFreshInstallInitialization(tempBase.resolve("fresh_install"));
            testExistingInstallUpgrade(tempBase.resolve("existing_install"));
            testExplicitLegacyMigration(tempBase.resolve("legacy_src"), tempBase.resolve("legacy_dest"));
            testMarkerIdempotency(tempBase.resolve("idempotent"));

            System.out.println("================================================================================");
            System.out.println("All AppPaths tests PASSED successfully (" + checksPassed + " assertions verified)");
            System.out.println("================================================================================");
        } catch (Exception e) {
            System.err.println("FAILED with exception: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        } finally {
            System.clearProperty("falcon.data.dir");
            System.clearProperty("falcon.installed");
            System.clearProperty("falcon.legacy.dir");
            if (tempBase != null && Files.exists(tempBase)) {
                try {
                    Files.walk(tempBase)
                            .sorted(Comparator.reverseOrder())
                            .map(Path::toFile)
                            .forEach(File::delete);
                } catch (Exception ignored) {}
            }
        }
    }

    private static void testFreshInstallInitialization(Path freshRoot) throws IOException {
        System.out.println("\n--- Test 1: Fresh Installation Directory Initialization ---");

        System.setProperty("falcon.installed", "true");
        System.setProperty("falcon.data.dir", freshRoot.toAbsolutePath().toString());
        System.clearProperty("falcon.legacy.dir");

        check("Target directory does not exist initially", !Files.exists(freshRoot));

        // Call initialize() - on a fresh install, must NOT throw IOException and must NOT prompt
        AppPaths.initialize();

        check("Application root was created", Files.isDirectory(freshRoot));
        check("data directory created", Files.isDirectory(freshRoot.resolve("data")));
        check("data/backups directory created", Files.isDirectory(freshRoot.resolve("data/backups")));
        check("data/checkpoints directory created", Files.isDirectory(freshRoot.resolve("data/checkpoints")));
        check("config directory created", Files.isDirectory(freshRoot.resolve("config")));
        check("logs directory created", Files.isDirectory(freshRoot.resolve("logs")));
        check("versions directory created", Files.isDirectory(freshRoot.resolve("versions")));
        check("backups directory created", Files.isDirectory(freshRoot.resolve("backups")));

        check("Completion marker created", Files.exists(freshRoot.resolve(AppPaths.MIGRATION_COMPLETE_MARKER)));
        String markerContent = Files.readString(freshRoot.resolve(AppPaths.MIGRATION_COMPLETE_MARKER)).trim();
        check("Completion marker notes fresh-install", "fresh-install".equals(markerContent));
        check("Source marker does not exist", !Files.exists(freshRoot.resolve(AppPaths.MIGRATION_SOURCE_MARKER)));

        check("SMTP credentials file is not provisioned", !Files.exists(freshRoot.resolve("config/email.properties")));
        check("SMTP example is not provisioned", !Files.exists(freshRoot.resolve("config/email.properties.example")));
        check("supabase.properties template provisioned", Files.exists(freshRoot.resolve("config/supabase.properties")));
        check("supabase.properties.example template provisioned", Files.exists(freshRoot.resolve("config/supabase.properties.example")));
    }

    private static void testExistingInstallUpgrade(Path existingRoot) throws IOException {
        System.out.println("\n--- Test 2: Existing Installation / Upgrade (Data Preservation) ---");

        // Simulate an existing installation where data/falcon.db already exists
        Files.createDirectories(existingRoot.resolve("data"));
        Path db = existingRoot.resolve("data/falcon.db");
        String originalDbContent = "SQLITE_HEADER_MOCK_USER_DATA_CONTENT_DO_NOT_OVERWRITE";
        Files.writeString(db, originalDbContent);

        // Pre-create custom user config
        Files.createDirectories(existingRoot.resolve("config"));
        Path customConfig = existingRoot.resolve("config/email.properties");
        Files.writeString(customConfig, "smtp.username=fixture-cb2c8ea8f869@example.invalid\n");

        System.setProperty("falcon.installed", "true");
        System.setProperty("falcon.data.dir", existingRoot.toAbsolutePath().toString());
        System.clearProperty("falcon.legacy.dir");

        // Initialize without .migration-complete marker
        AppPaths.initialize();

        check("Database file preserved untouched", originalDbContent.equals(Files.readString(db)));
        check("User email configuration preserved untouched",
                Files.readString(customConfig).contains("fixture-cb2c8ea8f869@example.invalid"));
        check("Completion marker created automatically",
                Files.exists(existingRoot.resolve(AppPaths.MIGRATION_COMPLETE_MARKER)));
    }

    private static void testExplicitLegacyMigration(Path legacySrc, Path destRoot) throws IOException {
        System.out.println("\n--- Test 3: Explicit Legacy Migration via -Dfalcon.legacy.dir ---");

        Files.createDirectories(legacySrc.resolve("data"));
        Files.createDirectories(legacySrc.resolve("config"));
        Files.createDirectories(legacySrc.resolve("versions"));
        Files.writeString(legacySrc.resolve("data/falcon.db"), "LEGACY_DATABASE_V1");
        Files.writeString(legacySrc.resolve("config/session.properties"), "user_id=42\n");
        Files.writeString(legacySrc.resolve("versions/v1.txt"), "version 1 content");

        System.setProperty("falcon.installed", "true");
        System.setProperty("falcon.data.dir", destRoot.toAbsolutePath().toString());
        System.setProperty("falcon.legacy.dir", legacySrc.toAbsolutePath().toString());

        AppPaths.initialize();

        check("Migrated database exists in destination", Files.exists(destRoot.resolve("data/falcon.db")));
        check("Migrated database content matches", "LEGACY_DATABASE_V1".equals(Files.readString(destRoot.resolve("data/falcon.db"))));
        check("Migrated session file exists in destination", Files.exists(destRoot.resolve("config/session.properties")));
        check("Migrated version exists in destination", Files.exists(destRoot.resolve("versions/v1.txt")));
        check("Source marker cleaned up after migration", !Files.exists(destRoot.resolve(AppPaths.MIGRATION_SOURCE_MARKER)));
        check("Completion marker created with legacy path", Files.readString(destRoot.resolve(AppPaths.MIGRATION_COMPLETE_MARKER)).contains(legacySrc.toString()));
    }

    private static void testMarkerIdempotency(Path root) throws IOException {
        System.out.println("\n--- Test 4: Marker Idempotency and Sub-Path Resolution ---");

        System.setProperty("falcon.installed", "true");
        System.setProperty("falcon.data.dir", root.toAbsolutePath().toString());
        System.clearProperty("falcon.legacy.dir");

        AppPaths.initialize();
        long lastMod = Files.getLastModifiedTime(root.resolve(AppPaths.MIGRATION_COMPLETE_MARKER)).toMillis();

        // Second call must return immediately without re-doing migration
        AppPaths.initialize();
        long secondMod = Files.getLastModifiedTime(root.resolve(AppPaths.MIGRATION_COMPLETE_MARKER)).toMillis();

        check("Marker not modified on subsequent initialize() calls", lastMod == secondMod);
        check("AppPaths.getDataDir() resolves under root", AppPaths.getDataDir().startsWith(root.toString()));
        check("AppPaths.getDatabaseFile() resolves to data/falcon.db", AppPaths.getDatabaseFile().endsWith("falcon.db"));
        check("AppPaths.getConfigDir() resolves under root", AppPaths.getConfigDir().startsWith(root.toString()));
        check("AppPaths.getEmailConfigFile() resolves under config", AppPaths.getEmailConfigFile().endsWith("email.properties"));
    }
}
