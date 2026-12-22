package de.schliweb.sambalite.desktop.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.function.BooleanSupplier;

/**
 * Copies one file up or down. The data goes into {@code <name>.<mark>.sambalite-part} beside the
 * target, and only a complete copy takes the target's name: a target is always one whole version.
 * The mark stands for the source's size and time, so that an interrupted copy goes on where it
 * stopped only while the source is still the same. At the end the source is looked at again; if it
 * changed meanwhile, the copy is thrown away and fails with {@link Changed}.
 */
public final class Copier {

    public static final String PART = ".sambalite-part";
    private static final int BLOCK = 1024 * 1024;

    private Copier() {}

    /** Learns how far a copy is: bytes done of all. */
    public interface Progress {
        void at(long done, long size);
    }

    /** The source changed while it was copied. */
    public static final class Changed extends IOException {
        private static final long serialVersionUID = 1L;

        public Changed(String path) {
            super("Changed while copied: " + path);
        }
    }

    /** The longest name, in bytes of UTF-8, that file systems and shares take. */
    static final int LONGEST = 255;

    /** The name of the part file for a target and a source of this size and time. */
    public static String partName(String name, long size, long modified) {
        return partBase(name) + "." + hex(sha256(size + "/" + modified), 4) + PART;
    }

    /** Whether {@code part} is a part file of a target named {@code name}, of whatever version. */
    public static boolean isPartOf(String part, String name) {
        String base = partBase(name) + ".";
        if (!part.startsWith(base) || !part.endsWith(PART)
                || part.length() != base.length() + 8 + PART.length()) {
            return false;
        }
        for (int i = base.length(); i < base.length() + 8; i++) {
            if (Character.digit(part.charAt(i), 16) < 0) {
                return false;
            }
        }
        return true;
    }

    /**
     * The target's name in its part file's: whole while that fits within {@link #LONGEST}, else
     * shortened and told apart by a hash of the whole name.
     */
    private static String partBase(String name) {
        int room = LONGEST - 1 - 8 - PART.length();
        if (name.getBytes(StandardCharsets.UTF_8).length <= room) {
            return name;
        }
        String hash = "~" + hex(sha256(name), 4);
        int keep = room - hash.length();
        StringBuilder b = new StringBuilder();
        int bytes = 0;
        for (int i = 0; i < name.length(); ) {
            int c = name.codePointAt(i);
            int n = new String(Character.toChars(c)).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + n > keep) {
                break;
            }
            b.appendCodePoint(c);
            bytes += n;
            i += Character.charCount(c);
        }
        return b + hash;
    }

    private static byte[] sha256(String text) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes, int count) {
        return HexFormat.of().formatHex(bytes, 0, count);
    }

    /** Whether a name is one of the app's part files. */
    public static boolean isPart(String name) {
        return name.endsWith(PART);
    }

    /**
     * Copies a file of the share to this computer.
     *
     * @param replace whether a file at {@code target} may be replaced; otherwise it fails with
     *     {@link FileAlreadyExistsException}
     * @return the bytes copied
     */
    public static long download(Remote remote, String path, Path target, boolean replace,
            Progress progress, BooleanSupplier cancelled) throws IOException {
        Remote.Entry source = remote.find(path);
        if (source == null || source.folder()) {
            throw new NoSuchFileException(path);
        }
        if (!replace && Files.exists(target)) {
            throw new FileAlreadyExistsException(target.toString());
        }
        Files.createDirectories(target.toAbsolutePath().getParent());
        Path part = target.resolveSibling(partName(target.getFileName().toString(), source.size(),
                source.modified()));
        long done = Files.exists(part) ? Files.size(part) : 0;
        if (done > source.size()) {
            Files.delete(part);
            done = 0;
        }
        progress.at(done, source.size());
        if (done < source.size()) {
            try (InputStream in = remote.read(path, done);
                    OutputStream out = Files.newOutputStream(part, StandardOpenOption.CREATE,
                            StandardOpenOption.APPEND)) {
                done = pump(in, out, done, source.size(), progress, cancelled);
            }
        } else if (!Files.exists(part)) {
            Files.createFile(part); // an empty file
        }
        Remote.Entry after = remote.find(path);
        if (after == null || after.size() != source.size() || after.modified() != source.modified()
                || Files.size(part) != source.size()) {
            Files.deleteIfExists(part);
            throw new Changed(path);
        }
        Files.setLastModifiedTime(part, FileTime.fromMillis(source.modified()));
        if (!replace && Files.exists(target)) {
            throw new FileAlreadyExistsException(target.toString());
        }
        try {
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(part, target, StandardCopyOption.REPLACE_EXISTING);
        }
        return done;
    }

    /**
     * Copies a file of this computer into the share.
     *
     * @param replace whether a file at {@code target} may be replaced; otherwise it fails with
     *     {@link FileAlreadyExistsException}
     * @return the bytes copied
     */
    public static long upload(Path source, Remote remote, String target, boolean replace,
            Progress progress, BooleanSupplier cancelled) throws IOException {
        if (!Files.isRegularFile(source)) {
            throw new NoSuchFileException(source.toString());
        }
        long size = Files.size(source);
        long modified = Files.getLastModifiedTime(source).toMillis();
        Remote.Entry existing = remote.find(target);
        if (existing != null && (existing.folder() || !replace)) {
            throw new FileAlreadyExistsException(target);
        }
        String part = Paths.join(Paths.parent(target), partName(Paths.name(target), size, modified));
        Remote.Entry started = remote.find(part);
        long done = started == null || started.folder() ? 0 : started.size();
        if (done > size) {
            remote.delete(part);
            done = 0;
        }
        progress.at(done, size);
        try (InputStream in = Files.newInputStream(source);
                OutputStream out = remote.write(part, done > 0)) {
            in.skipNBytes(done);
            done = pump(in, out, done, size, progress, cancelled);
        }
        // Whole when all bytes were written and the source did not change meanwhile; the server is not
        // asked again: each question costs a round trip, and many small files make many of them.
        if (done != size || Files.size(source) != size || Files.getLastModifiedTime(source).toMillis() != modified) {
            remote.delete(part);
            throw new Changed(source.toString());
        }
        try {
            remote.setModified(part, modified);
        } catch (IOException e) {
            // some servers do not let that be set; the copy is whole all the same
        }
        // Without replace, the rename fails when a file came meanwhile: nothing is lost.
        remote.rename(part, target, replace);
        return done;
    }

    private static long pump(InputStream in, OutputStream out, long done, long size, Progress progress,
            BooleanSupplier cancelled) throws IOException {
        byte[] block = new byte[BLOCK];
        long reported = System.nanoTime();
        while (true) {
            if (cancelled.getAsBoolean()) {
                out.flush();
                throw new Failure.Cancelled();
            }
            int n = in.read(block);
            if (n < 0) {
                break;
            }
            out.write(block, 0, n);
            done += n;
            long now = System.nanoTime();
            if (now - reported > 100_000_000L) {
                progress.at(done, size);
                reported = now;
            }
        }
        out.flush();
        progress.at(done, size);
        return done;
    }
}
