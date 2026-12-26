package com.falcon.app;

import com.falcon.services.net.SandboxTargetPolicy;

import java.io.IOException;
import java.net.URI;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Properties;

/** Preserves retired-project settings and provisions the bundled production client configuration. */
final class LegacyCloudConfig {
    private LegacyCloudConfig() {}

    static void repair(Path configDir, Path bundledConfig) throws IOException {
        Path active = configDir.resolve("supabase.properties");
        if (!Files.isRegularFile(active)) return;

        String host = URI.create(read(active).getProperty("supabase.url", "").trim()).getHost();
        if (host == null || SandboxTargetPolicy.PROHIBITED_REFS.stream()
                .noneMatch(ref -> host.equalsIgnoreCase(ref + ".supabase.co"))) return;

        Properties defaults = read(bundledConfig);
        if (!("https://" + SandboxTargetPolicy.REQUIRED_HOST).equals(defaults.getProperty("supabase.url"))
                || !defaults.getProperty("supabase.key", "").matches("sb_publishable_[A-Za-z0-9_-]+")
                || !"falcon-backups".equals(defaults.getProperty("supabase.bucket"))) {
            throw new IOException("The bundled production client configuration is unavailable or invalid.");
        }

        Path backup = Files.createTempDirectory(configDir, "legacy-project-backup-");
        Files.copy(active, backup.resolve(active.getFileName()), StandardCopyOption.COPY_ATTRIBUTES);
        Path staged = backup.resolve("production-staged.properties");
        Files.copy(bundledConfig, staged);

        // Old cloud tokens must not be sent to the new project. Keep the old session on disk.
        Path session = configDir.resolve("session.properties");
        if (Files.isRegularFile(session)) Files.move(session, backup.resolve(session.getFileName()));
        try {
            Files.move(staged, active, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(staged, active, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static Properties read(Path file) throws IOException {
        Properties properties = new Properties();
        try (var input = Files.newInputStream(file)) {
            properties.load(input);
        }
        return properties;
    }
}
