package de.schliweb.sambalite.desktop.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;

/** Files of the app's own, each written whole or not at all. */
public final class Store {

    private Store() {}

    /**
     * Where the app keeps its files: {@code -Dsambalite.data}, else the place each system has for
     * it.
     */
    public static Path folder() {
        String own = System.getProperty("sambalite.data");
        if (own != null && !own.isBlank()) {
            return Path.of(own);
        }
        String home = System.getProperty("user.home");
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        if (os.contains("win")) {
            String appData = System.getenv("APPDATA");
            return Path.of(appData != null ? appData : home, "SambaLite Desktop");
        }
        if (os.contains("mac")) {
            // Not "SambaLite": that is the folder of the Swift app for macOS, with files of its own.
            return Path.of(home, "Library", "Application Support", "SambaLite Desktop");
        }
        String config = System.getenv("XDG_CONFIG_HOME");
        return config != null && !config.isBlank() ? Path.of(config, "sambalite-desktop")
                : Path.of(home, ".config", "sambalite-desktop");
    }

    /** The text of a file, or {@code null} if there is none. */
    public static String read(Path file) throws IOException {
        if (!Files.exists(file)) {
            return null;
        }
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    /** Writes beside the file, forces it to the disk, and puts it in the file's place in one step. */
    public static void write(Path file, String text) throws IOException {
        write(file, text.getBytes(StandardCharsets.UTF_8));
    }

    public static void write(Path file, byte[] bytes) throws IOException {
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temporary = file.resolveSibling(file.getFileName() + ".new");
        try (var channel = java.nio.channels.FileChannel.open(temporary, StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            var buffer = java.nio.ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
        try {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
