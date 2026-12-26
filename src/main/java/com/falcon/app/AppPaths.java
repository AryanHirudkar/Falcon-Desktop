package com.falcon.app;

import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;

public final class AppPaths {

    public static final String MIGRATION_COMPLETE_MARKER = ".migration-complete";
    public static final String MIGRATION_SOURCE_MARKER = ".migration-source";

    private static final boolean INSTALLED =
            Boolean.getBoolean("falcon.installed");

    private static final String DEFAULT_SUPABASE_TEMPLATE = """
            # Supabase Cloud Configuration
            # Used for cloud backups, versions, and multi-device sharing.
            supabase.url=https://YOUR_PROJECT_REF.supabase.co
            supabase.key=YOUR_SUPABASE_ANON_KEY
            supabase.bucket=falcon-backups
            """;

    private AppPaths() {
    }

    public static Path getApplicationRoot() {
        String dataDirOverride = System.getProperty("falcon.data.dir");
        if (dataDirOverride != null && !dataDirOverride.isBlank()) {
            return Paths.get(dataDirOverride)
                    .toAbsolutePath()
                    .normalize();
        }

        String localAppData = System.getenv("LOCALAPPDATA");

        if (localAppData == null || localAppData.isBlank()) {
            localAppData = Paths.get(
                    System.getProperty("user.home"),
                    "AppData",
                    "Local"
            ).toString();
        }

        return Paths.get(localAppData, "Falcon")
                .toAbsolutePath()
                .normalize();
    }

    public static Path getMigrationCompleteMarker() {
        return getApplicationRoot().resolve(MIGRATION_COMPLETE_MARKER);
    }

    public static Path getMigrationSourceMarker() {
        return getApplicationRoot().resolve(MIGRATION_SOURCE_MARKER);
    }

    private static String resolve(String relativePath) {

        if (!isInstalledMode()) {
            return relativePath;
        }

        return getApplicationRoot()
                .resolve(relativePath)
                .toString();
    }

    public static boolean isInstalledMode() {
        return Boolean.getBoolean("falcon.installed")
                || (System.getProperty("falcon.data.dir") != null
                && !System.getProperty("falcon.data.dir").isBlank());
    }

    /**
     * Attempts to resolve the installation base directory where Falcon's
     * binaries and immutable application resources reside (e.g. C:\\Program Files\\Falcon).
     */
    public static Path getInstallationDirectory() {
        try {
            URI uri = AppPaths.class.getProtectionDomain().getCodeSource().getLocation().toURI();
            Path path = Paths.get(uri).toAbsolutePath().normalize();
            if (Files.isRegularFile(path)) {
                // path is .../app/falcon-1.0-SNAPSHOT.jar -> parent is app -> parent is Falcon
                Path appDir = path.getParent();
                if (appDir != null) {
                    Path rootDir = appDir.getParent();
                    if (rootDir != null && Files.isDirectory(rootDir)) {
                        return rootDir;
                    }
                    return appDir;
                }
            } else if (Files.isDirectory(path)) {
                return path;
            }
        } catch (Exception ignored) {
        }
        return Paths.get("").toAbsolutePath().normalize();
    }

    /**
     * Called before database and session initialization.
     * Ensures writable application directories exist, handles upgrades,
     * provisions configuration templates, and cleanly initializes fresh installs
     * without blocking UI dialogs or assuming a fixed current working directory.
     */
    public static void initialize() throws IOException {

        Path root = getApplicationRoot();
        Files.createDirectories(root);

        if (!isInstalledMode()) {
            ensureRequiredDirectories(root);
            provisionDefaultConfigs(root);
            return;
        }

        Path completionMarker = root.resolve(MIGRATION_COMPLETE_MARKER);
        Path sourceMarker = root.resolve(MIGRATION_SOURCE_MARKER);
        Path database = root.resolve("data/falcon.db");

        // 1. If completion marker exists, this installation is already initialized.
        if (Files.exists(completionMarker)) {
            ensureRequiredDirectories(root);
            provisionDefaultConfigs(root);
            return;
        }

        // 2. If data/falcon.db already exists, this is an existing installation / upgrade.
        // Never delete or prompt to overwrite existing user data.
        if (Files.isRegularFile(database)) {
            ensureRequiredDirectories(root);
            provisionDefaultConfigs(root);
            try {
                Files.writeString(
                        completionMarker,
                        "existing-data",
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE
                );
                Files.deleteIfExists(sourceMarker);
            } catch (Exception e) {
                System.err.println("Warning: could not write completion marker: " + e.getMessage());
            }
            return;
        }

        // 3. Check for explicit legacy migration:
        // - Resume from saved source marker if present.
        // - Explicit system property -Dfalcon.legacy.dir=<path>.
        // - Or if the current working directory is explicitly a legacy development root (contains data/falcon.db).
        Path legacyRoot = null;

        if (Files.exists(sourceMarker)) {
            try {
                String saved = Files.readString(sourceMarker).trim();
                if (!saved.isBlank()) {
                    Path candidate = Paths.get(saved).toAbsolutePath().normalize();
                    if (!candidate.equals(root) && isValidLegacyRoot(candidate)) {
                        legacyRoot = candidate;
                        System.out.println("Resuming Falcon data migration from: " + legacyRoot);
                    }
                }
            } catch (Exception e) {
                System.err.println("Failed to read migration source marker: " + e.getMessage());
            }
        }

        String configured = System.getProperty("falcon.legacy.dir");
        if (legacyRoot == null && configured != null && !configured.isBlank()) {
            Path candidate = Paths.get(configured).toAbsolutePath().normalize();
            if (candidate.equals(root)) {
                throw new IOException(
                        "The configured legacy directory cannot be the same as the destination: "
                                + candidate
                );
            }
            if (!isValidLegacyRoot(candidate)) {
                throw new IOException(
                        "The configured legacy directory is invalid or does not contain data/falcon.db: "
                                + candidate
                );
            }
            legacyRoot = candidate;
        }

        // 4. If a valid legacy project was identified, migrate files safely.
        if (legacyRoot != null) {
            System.out.println("Migrating existing Falcon data from: " + legacyRoot);

            Files.writeString(
                    sourceMarker,
                    legacyRoot.toString(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
            );

            String[] folders = {
                    "data", "config", "backups", "logs", "versions"
            };

            for (String folder : folders) {
                Path source = legacyRoot.resolve(folder);
                if (Files.isDirectory(source)) {
                    copyDirectorySafely(source, root.resolve(folder));
                }
            }

            Files.writeString(
                    completionMarker,
                    legacyRoot.toString(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE
            );
            Files.deleteIfExists(sourceMarker);
            System.out.println("Falcon data migration completed successfully.");
        } else {
            // 5. FRESH INSTALLATION:
            // No legacy directory was requested. Initialize clean writable user directories
            // without blocking modal dialogs or crashing on missing old project roots.
            System.out.println("Initializing fresh Falcon user data at: " + root);
            try {
                Files.writeString(
                        completionMarker,
                        "fresh-install",
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE
                );
                Files.deleteIfExists(sourceMarker);
            } catch (Exception e) {
                System.err.println("Warning: could not write completion marker: " + e.getMessage());
            }
        }

        // Ensure all required user directories exist and copy config templates if missing.
        ensureRequiredDirectories(root);
        provisionDefaultConfigs(root);
    }

    private static void ensureRequiredDirectories(Path root) throws IOException {
        Files.createDirectories(root.resolve("data"));
        Files.createDirectories(root.resolve("data/backups"));
        Files.createDirectories(root.resolve("data/checkpoints"));
        Files.createDirectories(root.resolve("config"));
        Files.createDirectories(root.resolve("logs"));
        Files.createDirectories(root.resolve("versions"));
        Files.createDirectories(root.resolve("backups"));
    }

    /**
     * Provisions configuration files into the writable config directory if not already present.
     * Searches the local working directory and installation directory for templates,
     * falling back to standard commented defaults.
     */
    private static void provisionDefaultConfigs(Path root) {
        Path configDir = root.resolve("config");
        try {
            Files.createDirectories(configDir);

            Path installDir = getInstallationDirectory();
            Path[] candidateSourceDirs = new Path[]{
                    Paths.get("config").toAbsolutePath().normalize(),
                    installDir.resolve("config"),
                    installDir.resolve("app/config")
            };

            provisionConfigFile(
                    candidateSourceDirs,
                    "supabase.properties.example",
                    configDir.resolve("supabase.properties"),
                    DEFAULT_SUPABASE_TEMPLATE
            );

            provisionConfigFile(
                    candidateSourceDirs,
                    "supabase.properties.example",
                    configDir.resolve("supabase.properties.example"),
                    DEFAULT_SUPABASE_TEMPLATE
            );

        } catch (Exception e) {
            System.err.println("Warning: could not provision default configs: " + e.getMessage());
        }
    }

    private static void provisionConfigFile(
            Path[] candidateSourceDirs,
            String filename,
            Path targetFile,
            String fallbackContent
    ) {
        if (Files.exists(targetFile)) {
            return; // Never overwrite existing user configuration
        }

        // 1. Try to copy from candidate directories
        for (Path srcDir : candidateSourceDirs) {
            if (srcDir != null && Files.isDirectory(srcDir)) {
                Path candidate = srcDir.resolve(filename);
                if (Files.isRegularFile(candidate)) {
                    try {
                        Files.copy(candidate, targetFile, StandardCopyOption.COPY_ATTRIBUTES);
                        return;
                    } catch (Exception ignored) {
                    }
                }
            }
        }

        // 2. Write embedded fallback template
        if (fallbackContent != null && !fallbackContent.isBlank()) {
            try {
                Files.writeString(
                        targetFile,
                        fallbackContent,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.TRUNCATE_EXISTING,
                        StandardOpenOption.WRITE
                );
            } catch (Exception ignored) {
            }
        }
    }

    public static boolean isValidLegacyRoot(Path root) {
        if (root == null) {
            return false;
        }
        try {
            return Files.isRegularFile(
                    root.resolve("data/falcon.db")
            );
        } catch (Exception e) {
            return false;
        }
    }

    private static void copyDirectorySafely(
            Path source,
            Path destination
    ) throws IOException {

        Files.walkFileTree(source, new SimpleFileVisitor<>() {

            @Override
            public FileVisitResult preVisitDirectory(
                    Path dir,
                    BasicFileAttributes attrs
            ) throws IOException {

                if (Files.isSymbolicLink(dir)) {
                    return FileVisitResult.SKIP_SUBTREE;
                }

                Path relative = source.relativize(dir);
                Path target = destination.resolve(relative);

                Files.createDirectories(target);

                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(
                    Path file,
                    BasicFileAttributes attrs
            ) throws IOException {

                if (!attrs.isRegularFile()
                        || Files.isSymbolicLink(file)) {
                    return FileVisitResult.CONTINUE;
                }

                Path relative = source.relativize(file);
                Path target = destination.resolve(relative);

                // Never overwrite existing files.
                if (Files.exists(target)) {
                    return FileVisitResult.CONTINUE;
                }

                Files.createDirectories(target.getParent());

                Path temporary = target.resolveSibling(
                        target.getFileName() + ".migration-tmp"
                );

                try {
                    Files.copy(
                            file,
                            temporary,
                            StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.COPY_ATTRIBUTES
                    );

                    try {
                        Files.move(
                                temporary,
                                target,
                                StandardCopyOption.ATOMIC_MOVE
                        );
                    } catch (AtomicMoveNotSupportedException ex) {
                        Files.move(temporary, target);
                    } catch (FileAlreadyExistsException ex) {
                        Files.deleteIfExists(temporary);
                    }

                } finally {
                    Files.deleteIfExists(temporary);
                }

                return FileVisitResult.CONTINUE;
            }
        });
    }

    public static String getDataDir() {
        return resolve("data");
    }

    public static String getDatabaseFile() {
        return resolve("data/falcon.db");
    }

    public static String getBackupDir() {
        return resolve("data/backups");
    }

    public static String getCheckpointDir() {
        return resolve("data/checkpoints");
    }

    public static String getCleanupAuditFile() {
        return resolve("data/cleanup_audit_ledger.jsonl");
    }

    public static String getConfigDir() {
        return resolve("config");
    }

    public static String getEmailConfigFile() {
        return resolve("config/email.properties");
    }

    public static String getSessionFile() {
        return resolve("config/session.properties");
    }

    public static String getSupabaseConfigFile() {
        return resolve("config/supabase.properties");
    }

    public static String getSandboxConfigFile() {
        return resolve("config/supabase.sandbox.properties");
    }

    public static String getLogsDir() {
        return resolve("logs");
    }

    public static String getVersionsDir() {
        return resolve("versions");
    }

    public static String getLegacyBackupDir() {
        return resolve("backups");
    }
}
