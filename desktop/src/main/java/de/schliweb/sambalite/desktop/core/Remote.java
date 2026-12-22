package de.schliweb.sambalite.desktop.core;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;

/**
 * An opened share. Paths are as {@link Paths} writes them. What is not there fails with
 * {@link java.nio.file.NoSuchFileException}, what may not be done with
 * {@link java.nio.file.AccessDeniedException}, a name that is taken with
 * {@link java.nio.file.FileAlreadyExistsException}. Safe to use from several threads at once.
 */
public interface Remote extends Closeable {

    /** A file or folder in a share. {@code modified} in milliseconds since 1970. */
    record Entry(String path, boolean folder, long size, long modified) {
        public String name() {
            return Paths.name(path);
        }
    }

    /** What is in a folder, without {@code .} and {@code ..}, in no particular order. */
    List<Entry> list(String folder) throws IOException;

    /** The file or folder at a path, or {@code null} if there is none. */
    Entry find(String path) throws IOException;

    void makeFolder(String path) throws IOException;

    /** Deletes a file, or a folder with everything in it. */
    void delete(String path) throws IOException;

    /**
     * Deletes a folder only if it is empty, else fails with
     * {@link java.nio.file.DirectoryNotEmptyException}: what came into it meanwhile stays.
     */
    default void deleteEmptyFolder(String path) throws IOException {
        if (!list(path).isEmpty()) {
            throw new java.nio.file.DirectoryNotEmptyException(path);
        }
        delete(path);
    }

    /** Moves within the share; fails if {@code to} is taken, unless it is a file to be replaced. */
    void rename(String from, String to, boolean replace) throws IOException;

    /** Reads a file from a place on. */
    InputStream read(String path, long from) throws IOException;

    /** Writes a file: from its end with {@code append}, else as a new or emptied one. */
    OutputStream write(String path, boolean append) throws IOException;

    /** Sets the time a file was last changed, where the server lets it. */
    void setModified(String path, long modified) throws IOException;

    /**
     * Where the files are: the server, port, share and folder. Changes when a connection is made to
     * point elsewhere, so that a sync does not take what it knew of the old place for this one.
     */
    default String where() {
        return describe();
    }

    /** What the connection is, e.g. "SMB 3.1.1, AES-128-GCM", for showing. */
    String describe();

    /** Whether it still works, as far as can be told without asking the server. */
    boolean open();
}
