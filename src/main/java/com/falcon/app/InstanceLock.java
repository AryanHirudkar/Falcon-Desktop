package com.falcon.app;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;

/** Holds the operating-system lock for this Falcon data directory until process exit. */
final class InstanceLock implements AutoCloseable {
    private final FileChannel channel;
    private final FileLock lock;
    private final Path openRequest;
    private final Instant started;

    private InstanceLock(FileChannel channel, FileLock lock, Path root, Instant started) {
        this.channel = channel;
        this.lock = lock;
        this.openRequest = root.resolve("falcon-open.request");
        this.started = started;
    }

    static InstanceLock tryAcquire(Path root) throws IOException {
        Instant started = Instant.now();
        Files.createDirectories(root);
        FileChannel channel = FileChannel.open(root.resolve("falcon-instance.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            FileLock lock = channel.tryLock();
            if (lock != null) return new InstanceLock(channel, lock, root, started);
        } catch (OverlappingFileLockException alreadyRunning) {
            // A second entry point in this JVM is also a duplicate.
        } catch (IOException | RuntimeException error) {
            channel.close();
            throw error;
        }
        channel.close();
        return null;
    }

    static void requestOpen(Path root) throws IOException {
        Files.writeString(root.resolve("falcon-open.request"), "open\n");
    }

    boolean consumeOpenRequest() throws IOException {
        try {
            Instant requested = Files.getLastModifiedTime(openRequest).toInstant();
            return Files.deleteIfExists(openRequest) && !requested.isBefore(started.minusSeconds(1));
        } catch (NoSuchFileException absent) {
            return false;
        }
    }

    @Override
    public void close() throws IOException {
        try (channel) {
            lock.release();
        }
    }
}
