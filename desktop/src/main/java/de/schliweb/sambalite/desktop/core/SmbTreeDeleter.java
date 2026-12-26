/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.desktop.core;

import static com.hierynomus.mserref.NtStatus.STATUS_DELETE_PENDING;
import static com.hierynomus.mserref.NtStatus.STATUS_DIRECTORY_NOT_EMPTY;
import static com.hierynomus.mserref.NtStatus.STATUS_FILE_IS_A_DIRECTORY;
import static com.hierynomus.mserref.NtStatus.STATUS_OBJECT_NAME_NOT_FOUND;
import static com.hierynomus.mserref.NtStatus.STATUS_OBJECT_PATH_NOT_FOUND;

import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.msfscc.fileinformation.FileBasicInformation;
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2CreateOptions;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.smbj.share.DiskEntry;
import com.hierynomus.smbj.share.DiskShare;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deletes files and folder trees on an SMB share with few, overlapping network round trips.
 *
 * <p>SMBJ's {@code DiskShare.rmdir(path, true)} walks a tree strictly sequentially and spends three
 * round trips per file (CREATE, SET_INFO "delete on close", CLOSE). Over Wi-Fi with a few
 * milliseconds per round trip, a folder of a few hundred audiobook chapters therefore took many
 * seconds. This class
 *
 * <ul>
 *   <li>opens each entry with {@code FILE_DELETE_ON_CLOSE}, so a delete costs CREATE + CLOSE only,
 *   <li>lists the whole tree first and then deletes all files concurrently over the same session
 *       (SMB2 multiplexes requests on one connection), and
 *   <li>removes the folders afterwards from the deepest level upwards, again concurrently per
 *       level.
 * </ul>
 *
 * <p>Unexpected server answers on the fast path fall back to SMBJ's own {@code rm}/{@code rmdir},
 * so error behaviour (read-only files, access denied) stays the same as before.
 */
final class SmbTreeDeleter implements AutoCloseable {

  private static final System.Logger LOG = System.getLogger("SmbTreeDeleter");

  private static void log(String message) {
    LOG.log(System.Logger.Level.DEBUG, message);
  }

  /** Learns of each top-level path when it is done, and may cancel those not started yet. */
  interface Progress {
    boolean isCancelled();

    void onItemDone(String path, boolean deleted);
  }

  /** Number of concurrently outstanding delete/list requests. */
  static final int DEFAULT_PARALLELISM = 8;

  private static final EnumSet<SMB2ShareAccess> SHARE_ALL = EnumSet.allOf(SMB2ShareAccess.class);

  private final DiskShare share;
  private final ExecutorService pool;
  private final AtomicInteger deletedEntries = new AtomicInteger();

  SmbTreeDeleter(DiskShare share) {
    this(share, DEFAULT_PARALLELISM);
  }

  SmbTreeDeleter(DiskShare share, int parallelism) {
    this.share = share;
    AtomicInteger n = new AtomicInteger();
    this.pool =
        Executors.newFixedThreadPool(
            Math.max(1, parallelism),
            r -> {
              Thread t = new Thread(r, "smb-delete-" + n.incrementAndGet());
              t.setDaemon(true);
              return t;
            });
  }

  /** Called with the running count after each removed file or folder; may be null. */
  private volatile java.util.function.IntConsumer onEntryDeleted;

  /**
   * Reports the running number of removed files and folders, e.g. to show progress while a large
   * tree is deleted. Called from the delete threads.
   *
   * @param listener receives the count after each removed entry, or null for none
   */
  void setOnEntryDeleted(java.util.function.IntConsumer listener) {
    this.onEntryDeleted = listener;
  }

  private void entryDeleted() {
    int count = deletedEntries.incrementAndGet();
    java.util.function.IntConsumer listener = onEntryDeleted;
    if (listener != null) {
      listener.accept(count);
    }
  }

  /** Number of files and folders removed so far by this instance. */
  int getDeletedEntries() {
    return deletedEntries.get();
  }

  @Override
  public void close() {
    pool.shutdownNow();
  }

  /**
   * Deletes each path (file or folder, recursively) and reports the outcome per path.
   *
   * <p>Top-level entries are first tried as files, all at once. Whatever turns out to be a folder
   * is then deleted as a tree, one after another, each with full internal concurrency.
   *
   * @param paths share-relative paths without leading separator
   * @return one entry per path in input order: {@code null} if deleted, otherwise the error; a
   *     missing path yields a {@link FileNotFoundException}
   */
  List<Exception> deleteAll(List<String> paths) throws InterruptedException {
    return deleteAll(paths, null);
  }

  /**
   * Like {@link #deleteAll(List)}, reporting each finished path to {@code progress} and skipping
   * paths not started yet once it reports a cancellation (their result is {@code null}, and they
   * are not reported as done).
   */
  List<Exception> deleteAll(
      List<String> paths, Progress progress)
      throws InterruptedException {
    List<Future<TopLevel>> probes = new ArrayList<>(paths.size());
    for (String path : paths) {
      probes.add(
          pool.submit(
              () ->
                  progress != null && progress.isCancelled()
                      ? TopLevel.SKIPPED
                      : deleteTopLevelFile(path)));
    }
    List<Exception> results = new ArrayList<>(Collections.nCopies(paths.size(), null));
    for (int i = 0; i < paths.size(); i++) {
      TopLevel outcome;
      try {
        outcome = probes.get(i).get();
      } catch (ExecutionException e) {
        results.set(i, asException(e.getCause()));
        report(progress, paths.get(i), false);
        continue;
      }
      if (outcome == TopLevel.SKIPPED) {
        continue;
      }
      if (outcome == TopLevel.DIRECTORY) {
        if (progress != null && progress.isCancelled()) {
          continue;
        }
        try {
          if (isLink(paths.get(i))) {
            deleteLink(paths.get(i));
          } else {
            deleteTree(paths.get(i));
          }
        } catch (IOException | RuntimeException e) {
          results.set(i, e);
        }
      } else if (outcome == TopLevel.NOT_FOUND) {
        results.set(i, new FileNotFoundException("File or directory not found: " + paths.get(i)));
      }
      report(progress, paths.get(i), results.get(i) == null);
    }
    return results;
  }

  private static void report(
      Progress progress, String path, boolean deleted) {
    if (progress != null) {
      progress.onItemDone(path, deleted);
    }
  }

  private enum TopLevel {
    DELETED,
    DIRECTORY,
    NOT_FOUND,
    SKIPPED
  }

  /**
   * Deletes a top-level path if it is a file and verifies that it is gone. SMB servers may keep a
   * file visible for a moment when another client still holds it open (oplocks), so a still
   * existing file gets one more attempt after a short pause, as before.
   */
  private TopLevel deleteTopLevelFile(String path) throws IOException, InterruptedException {
    Entry result = tryDelete(path, false);
    if (result == Entry.IS_DIRECTORY) return TopLevel.DIRECTORY;
    if (result == Entry.NOT_FOUND) {
      // FILE_NON_DIRECTORY_FILE on a missing path; a folder would have answered IS_DIRECTORY
      return TopLevel.NOT_FOUND;
    }
    if (share.fileExists(path)) {
      log("File still exists after delete, retrying: " + path);
      Thread.sleep(200);
      if (share.fileExists(path)) {
        share.rm(path);
        if (share.fileExists(path)) {
          throw new IOException("File still exists after delete retry: " + path);
        }
      }
    }
    return TopLevel.DELETED;
  }

  /** Folders deeper than this are taken for a loop of links on the server. */
  static final int DEEPEST = 64;

  /**
   * Deletes a folder and everything below it.
   *
   * @param root share-relative folder path
   */
  void deleteTree(String root) throws IOException, InterruptedException {
    // walked whole first: a loop is found before anything is deleted
    // 1. Walk the tree level by level, listing all folders of a level concurrently
    List<List<String>> levels = new ArrayList<>();
    List<String> files = new ArrayList<>();
    List<String> links = new ArrayList<>();
    List<String> current = Collections.singletonList(root);
    while (!current.isEmpty()) {
      if (levels.size() >= DEEPEST) {
        // a loop of links on the server: found before anything was deleted
        throw new java.nio.file.FileSystemLoopException(root);
      }
      levels.add(current);
      List<Future<Listing>> listings = new ArrayList<>(current.size());
      for (String dir : current) {
        listings.add(pool.submit(() -> list(dir)));
      }
      List<String> next = new ArrayList<>();
      for (Future<Listing> f : listings) {
        Listing l = await(f);
        files.addAll(l.files);
        links.addAll(l.links);
        next.addAll(l.dirs);
      }
      current = next;
    }

    // 1b. Remove links to folders without looking at what they point to
    IOException linkError = runAll(links, this::deleteLink);
    if (linkError != null) {
      throw linkError;
    }

    // 2. Delete all files concurrently; keep going on errors so as much as possible is removed
    IOException firstError = runAll(files, p -> deleteEntry(p, false));
    if (firstError != null) {
      throw firstError;
    }

    // 3. Delete the folders, deepest level first
    for (int i = levels.size() - 1; i >= 0; i--) {
      IOException error = runAll(levels.get(i), p -> deleteEntry(p, true));
      if (error != null) {
        throw error;
      }
    }
  }

  private interface EntryAction {
    void run(String path) throws IOException;
  }

  private IOException runAll(List<String> paths, EntryAction action) throws InterruptedException {
    List<Future<?>> futures = new ArrayList<>(paths.size());
    for (String p : paths) {
      futures.add(
          pool.submit(
              () -> {
                action.run(p);
                return null;
              }));
    }
    IOException first = null;
    for (Future<?> f : futures) {
      try {
        await(f);
      } catch (IOException e) {
        if (first == null) first = e;
      }
    }
    return first;
  }

  /**
   * Whether the folder at {@code path} is a link to another folder (a junction or a symbolic link
   * on a Windows server). The server follows such a link in every listing, so walking "into" it
   * would list, and delete, the content of the folder it points to.
   */
  private boolean isLink(String path) {
    try (DiskEntry entry =
        share.open(
            path,
            EnumSet.of(AccessMask.FILE_READ_ATTRIBUTES),
            null,
            SHARE_ALL,
            SMB2CreateDisposition.FILE_OPEN,
            EnumSet.of(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT))) {
      long attributes = entry.getFileInformation(FileBasicInformation.class).getFileAttributes();
      return (attributes & FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.getValue()) != 0;
    } catch (RuntimeException e) {
      // Cannot tell: treat it as the folder it was until now
      log("Could not read attributes of " + path + ": " + e.getMessage());
      return false;
    }
  }

  /**
   * Removes a link to a folder, and only the link. None of the fallbacks of the other deletes are
   * used here, since they open the path without {@code FILE_OPEN_REPARSE_POINT} and would act on
   * the folder the link points to.
   */
  private void deleteLink(String path) throws IOException {
    try (DiskEntry _ =
        share.open(
            path,
            EnumSet.of(AccessMask.DELETE),
            null,
            SHARE_ALL,
            SMB2CreateDisposition.FILE_OPEN,
            EnumSet.of(
                SMB2CreateOptions.FILE_OPEN_REPARSE_POINT,
                SMB2CreateOptions.FILE_DELETE_ON_CLOSE))) {
      entryDeleted();
    } catch (SMBApiException e) {
      long status = e.getStatusCode();
      if (status == STATUS_DELETE_PENDING.getValue()
          || status == STATUS_OBJECT_NAME_NOT_FOUND.getValue()
          || status == STATUS_OBJECT_PATH_NOT_FOUND.getValue()) {
        return;
      }
      throw new IOException("Failed to delete link " + path + ": " + e.getMessage(), e);
    }
  }

  /** Deletes one entry inside a tree that is known to be a file or a folder. */
  private Void deleteEntry(String path, boolean directory) throws IOException {
    try {
      return deleteEntryOrThrow(path, directory);
    } catch (SMBApiException e) {
      throw new IOException("Failed to delete " + path + ": " + e.getMessage(), e);
    }
  }

  private Void deleteEntryOrThrow(String path, boolean directory) throws IOException {
    Entry result = tryDelete(path, directory);
    if (result == Entry.NOT_EMPTY) {
      // Something appeared in the folder meanwhile (another client); fall back to SMBJ's walk
      log("Folder not empty after deleting its content, walking again: " + path);
      share.rmdir(path, true);
      entryDeleted();
    } else if (result == Entry.IS_DIRECTORY) {
      // Listed as a file but is a folder (changed meanwhile)
      share.rmdir(path, true);
      entryDeleted();
    }
    return null;
  }

  private enum Entry {
    DELETED,
    NOT_FOUND,
    IS_DIRECTORY,
    NOT_EMPTY
  }

  /**
   * Opens the entry with {@code FILE_DELETE_ON_CLOSE} and closes it again, which removes it in two
   * round trips. Answers the fast path cannot handle are retried with SMBJ's {@code rm}/{@code
   * rmdir}, which also produce the familiar exceptions.
   */
  private Entry tryDelete(String path, boolean directory) throws IOException {
    EnumSet<SMB2CreateOptions> options =
        EnumSet.of(
            directory
                ? SMB2CreateOptions.FILE_DIRECTORY_FILE
                : SMB2CreateOptions.FILE_NON_DIRECTORY_FILE,
            // a file that is a symbolic link is removed itself, not the file it points to
            SMB2CreateOptions.FILE_OPEN_REPARSE_POINT,
            SMB2CreateOptions.FILE_DELETE_ON_CLOSE);
    EnumSet<FileAttributes> attributes =
        EnumSet.of(
            directory
                ? FileAttributes.FILE_ATTRIBUTE_DIRECTORY
                : FileAttributes.FILE_ATTRIBUTE_NORMAL);
    try (DiskEntry _ =
        share.open(
            path,
            EnumSet.of(AccessMask.DELETE),
            attributes,
            SHARE_ALL,
            SMB2CreateDisposition.FILE_OPEN,
            options)) {
      entryDeleted();
      return Entry.DELETED;
    } catch (SMBApiException e) {
      long status = e.getStatusCode();
      if (status == STATUS_DELETE_PENDING.getValue()) {
        return Entry.DELETED;
      }
      if (status == STATUS_OBJECT_NAME_NOT_FOUND.getValue()
          || status == STATUS_OBJECT_PATH_NOT_FOUND.getValue()) {
        return Entry.NOT_FOUND;
      }
      if (!directory && status == STATUS_FILE_IS_A_DIRECTORY.getValue()) {
        return Entry.IS_DIRECTORY;
      }
      if (directory && status == STATUS_DIRECTORY_NOT_EMPTY.getValue()) {
        return Entry.NOT_EMPTY;
      }
      log("Fast delete refused (" + e.getStatus() + "), falling back: " + path);
      try {
        if (directory) {
          share.rmdir(path, false);
        } else {
          share.rm(path);
        }
      } catch (SMBApiException fallback) {
        throw new IOException("Failed to delete " + path + ": " + fallback.getMessage(), fallback);
      }
      entryDeleted();
      return Entry.DELETED;
    }
  }

  private static final class Listing {
    final List<String> files = new ArrayList<>();
    final List<String> dirs = new ArrayList<>();

    /** Links to folders: removed as they are, never listed. */
    final List<String> links = new ArrayList<>();
  }

  private Listing list(String dir) throws IOException {
    Listing listing = new Listing();
    List<FileIdBothDirectoryInformation> entries;
    try {
      entries = share.list(dir);
    } catch (SMBApiException e) {
      throw new IOException("Failed to list " + dir + ": " + e.getMessage(), e);
    }
    for (FileIdBothDirectoryInformation info : entries) {
      String name = info.getFileName();
      if (".".equals(name) || "..".equals(name)) continue;
      String child = dir + "\\" + name;
      boolean isDir =
          (info.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0;
      boolean isLink =
          (info.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.getValue()) != 0;
      if (isDir && isLink) {
        listing.links.add(child);
      } else {
        (isDir ? listing.dirs : listing.files).add(child);
      }
    }
    return listing;
  }

  private static <T> T await(Future<T> future) throws IOException, InterruptedException {
    try {
      return future.get();
    } catch (ExecutionException e) {
      Throwable cause = e.getCause();
      if (cause instanceof IOException io) throw io;
      if (cause instanceof RuntimeException re) throw re;
      throw new IOException(cause);
    }
  }

  private static Exception asException(Throwable t) {
    return t instanceof Exception e ? e : new IOException(t);
  }
}
