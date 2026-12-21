package de.schliweb.sambalite.desktop.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/** A folder on this computer that acts as a share: for the tests, and to try the app without a server. */
public class FolderRemote implements Remote {

    private final Path root;
    private volatile boolean open = true;

    public FolderRemote(Path root) {
        this.root = root.toAbsolutePath().normalize();
    }

    private Path at(String path) throws IOException {
        Path p = root.resolve(Paths.normal(path)).normalize();
        if (!p.startsWith(root)) {
            throw new NoSuchFileException(path);
        }
        if (!open) {
            throw new IOException("Closed");
        }
        return p;
    }

    private Entry entry(String path, Path p) throws IOException {
        BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        return new Entry(Paths.normal(path), a.isDirectory(), a.isDirectory() ? 0 : a.size(),
                a.lastModifiedTime().toMillis());
    }

    @Override
    public List<Entry> list(String folder) throws IOException {
        Path p = at(folder);
        if (!Files.isDirectory(p)) {
            throw new NoSuchFileException(folder);
        }
        List<Entry> out = new ArrayList<>();
        try (Stream<Path> all = Files.list(p)) {
            for (Path one : (Iterable<Path>) all::iterator) {
                out.add(entry(Paths.join(Paths.normal(folder), one.getFileName().toString()), one));
            }
        }
        return out;
    }

    @Override
    public Entry find(String path) throws IOException {
        Path p = at(path);
        return Files.exists(p, LinkOption.NOFOLLOW_LINKS) ? entry(path, p) : null;
    }

    @Override
    public void makeFolder(String path) throws IOException {
        Files.createDirectory(at(path));
    }

    @Override
    public void deleteEmptyFolder(String path) throws IOException {
        Path p = at(path);
        if (p.equals(root)) {
            throw new java.nio.file.AccessDeniedException(path);
        }
        if (!Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            throw new java.nio.file.NotDirectoryException(path);
        }
        Files.delete(p); // fails with DirectoryNotEmptyException if something is in it
    }

    @Override
    public void delete(String path) throws IOException {
        Path p = at(path);
        if (p.equals(root)) {
            throw new java.nio.file.AccessDeniedException(path);
        }
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) {
            throw new NoSuchFileException(path);
        }
        Files.walkFileTree(p, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                if (e != null) {
                    throw e;
                }
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    @Override
    public void rename(String from, String to, boolean replace) throws IOException {
        Path target = at(to);
        Path source = at(from);
        if (!Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
            throw new NoSuchFileException(from);
        }
        boolean taken = Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !sameName(source, target);
        if (taken && !(replace && Files.isRegularFile(target))) {
            throw new FileAlreadyExistsException(to);
        }
        if (taken) {
            Files.move(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } else {
            Files.move(source, target);
        }
    }

    /** A change of case only, on a system that does not tell them apart. */
    private static boolean sameName(Path a, Path b) throws IOException {
        return Files.isSameFile(a, b);
    }

    @Override
    public InputStream read(String path, long from) throws IOException {
        Path p = at(path);
        if (Files.isDirectory(p)) {
            throw new NoSuchFileException(path);
        }
        FileChannel channel = FileChannel.open(p, StandardOpenOption.READ);
        channel.position(from);
        return Channels.newInputStream(channel);
    }

    @Override
    public OutputStream write(String path, boolean append) throws IOException {
        Path p = at(path);
        if (!Files.isDirectory(p.getParent())) {
            throw new NoSuchFileException(Paths.parent(path));
        }
        return append
                ? Files.newOutputStream(p, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
                : Files.newOutputStream(p);
    }

    @Override
    public void setModified(String path, long modified) throws IOException {
        Files.setLastModifiedTime(at(path), FileTime.fromMillis(modified));
    }

    @Override
    public String describe() {
        return "Folder " + root;
    }

    @Override
    public boolean open() {
        return open;
    }

    @Override
    public void close() {
        open = false;
    }
}
