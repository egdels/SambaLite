/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.data.repository;

import androidx.annotation.NonNull;
import de.schliweb.sambalite.util.LogUtils;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.TimeUnit;

/**
 * Reads a stream ahead of its reader, so that a read which hangs for a moment does not stop the
 * film.
 *
 * <p>A player treats the stream as a local file and keeps hardly more than a second of film in its
 * own buffer. Without reading ahead, every read of the player is one request to the server, and a
 * request that takes two seconds, as on a busy WiFi, shows as a pause. This stream fetches the
 * bytes after the reader's position in the background and answers the reader from memory.
 *
 * <p>A read outside of what is held (a seek) drops it and starts anew at that position, with a
 * first piece as small as the read itself, so that jumping around costs no more than before.
 */
final class ReadAheadFileStream implements SmbFileStream {

  private static final String TAG = "ReadAheadFileStream";

  /** The first piece fetched at a new position is at least this large. */
  static final int MIN_PIECE = 64 * 1024;

  /** Pieces grow to this size while the reader goes on. */
  static final int MAX_PIECE = 512 * 1024;

  /** Bytes kept behind the reader, for a player that steps back a little. */
  static final int BEHIND = 1024 * 1024;

  /** A read of the player that waited longer than this is written to the log. */
  private static final long SLOW_READ_MS = 500L;

  /** The pause before a failed fetch is tried again. */
  private static final long RETRY_PAUSE_MS = 300L;

  /**
   * For this long a read waits for a failed fetch to succeed after all, before the player is told
   * of the failure. A read that has run into its deadline blocks the reads after it for a moment,
   * and so does a server that is just coming back.
   */
  long failurePatienceMs = 5_000L;

  /** How far ahead of the reader this stream reads: 16 MB, less on a device with little memory. */
  static int defaultAhead() {
    long byMemory = Runtime.getRuntime().maxMemory() / 16;
    return (int) Math.max(4L * 1024 * 1024, Math.min(16L * 1024 * 1024, byMemory));
  }

  private static final class Piece {
    final long start;
    final byte[] data;
    final int length;

    Piece(long start, byte[] data, int length) {
      this.start = start;
      this.data = data;
      this.length = length;
    }

    long end() {
      return start + length;
    }
  }

  private final SmbFileStream source;
  private final int ahead;
  private final long readDeadlineMs;

  private final Object lock = new Object();
  private final ArrayDeque<Piece> pieces = new ArrayDeque<>();

  /** Where the next piece starts; everything from the first piece up to here is held. */
  private long fetchedTo;

  /** The position after the reader's last read. */
  private long readerAt;

  /** Counts the positions started at; a piece fetched for an older one is thrown away. */
  private int position;

  private int nextPiece = MIN_PIECE;
  private long endOfFile = Long.MAX_VALUE;
  private IOException failure;

  /** Counts the fetches started, and which of them brought the failure. */
  private int fetches;

  private int failedFetch;
  private long retryNotBeforeNanos;
  private boolean idle = true;
  private boolean fetching;
  private boolean releaseWhenFetched;
  private boolean closed;
  private Thread fetcher;

  ReadAheadFileStream(@NonNull SmbFileStream source, int ahead, long readDeadlineMs) {
    this.source = source;
    this.ahead = ahead;
    this.readDeadlineMs = readDeadlineMs;
  }

  @Override
  public long getSize() {
    return source.getSize();
  }

  @Override
  public int read(long offset, @NonNull byte[] buffer, int length) throws IOException {
    if (length < 0 || length > buffer.length) {
      throw new IllegalArgumentException("Invalid read length: " + length);
    }
    if (length == 0) {
      return 0;
    }
    if (offset < 0) {
      throw new IOException("Negative read offset: " + offset);
    }
    long startNanos = System.nanoTime();
    long deadlineNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(readDeadlineMs);
    long patienceEndNanos = startNanos + TimeUnit.MILLISECONDS.toNanos(failurePatienceMs);
    IOException lastFailure = null;
    int copied = 0;
    long heldAhead;
    synchronized (lock) {
      if (closed) {
        throw new IOException("Stream is closed");
      }
      int fetchesBefore = fetches;
      long available = end() - offset;
      if (available <= 0) {
        return 0;
      }
      int wanted = (int) Math.min((long) length, available);
      if (offset < heldFrom() || offset > fetchedTo) {
        startAt(offset, wanted);
      }
      readerAt = offset;
      idle = false;
      releaseWhenFetched = false;
      startFetcher();
      lock.notifyAll();

      while (copied < wanted) {
        if (closed) {
          throw new IOException("Stream is closed");
        }
        long at = offset + copied;
        Piece piece = pieceAt(at);
        if (piece != null) {
          int from = (int) (at - piece.start);
          int count = Math.min(piece.length - from, wanted - copied);
          System.arraycopy(piece.data, from, buffer, copied, count);
          copied += count;
          readerAt = at + count;
          dropBehindReader();
          lock.notifyAll();
          continue;
        }
        if (at >= end()) {
          break;
        }
        if (failure != null) {
          IOException e = failure;
          failure = null;
          lock.notifyAll(); // the fetcher tries once more
          if (failedFetch <= fetchesBefore || System.nanoTime() - patienceEndNanos < 0) {
            // From a fetch begun before this read, or early in it: the next one may succeed
            lastFailure = e;
            continue;
          }
          if (copied > 0) {
            break;
          }
          throw e;
        }
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0) {
          if (copied > 0) {
            break;
          }
          throw lastFailure != null ? lastFailure : new IOException("SMB stream read timed out");
        }
        try {
          TimeUnit.NANOSECONDS.timedWait(lock, remainingNanos);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IOException("SMB stream read interrupted", e);
        }
      }
      heldAhead = fetchedTo - readerAt;
    }
    long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
    if (waitedMs >= SLOW_READ_MS) {
      LogUtils.w(
          TAG,
          "Player waited "
              + waitedMs
              + " ms for "
              + copied
              + " bytes at offset "
              + offset
              + ", "
              + Math.max(0, heldAhead)
              + " bytes held ahead");
    }
    return copied;
  }

  /**
   * Stops reading ahead and frees what is held, then releases the handle on the server. The next
   * read starts anew.
   */
  @Override
  public void releaseHandle() {
    synchronized (lock) {
      if (closed) {
        return;
      }
      idle = true;
      startAt(readerAt, MIN_PIECE);
      if (fetching) {
        // The piece under way would open the handle again: the fetcher releases it afterwards
        releaseWhenFetched = true;
        return;
      }
    }
    source.releaseHandle();
  }

  @Override
  public void close() {
    synchronized (lock) {
      if (closed) {
        return;
      }
      closed = true;
      pieces.clear();
      lock.notifyAll();
    }
    source.close();
  }

  private long end() {
    return Math.min(source.getSize(), endOfFile);
  }

  private long heldFrom() {
    Piece first = pieces.peekFirst();
    return first != null ? first.start : fetchedTo;
  }

  private Piece pieceAt(long at) {
    for (Piece piece : pieces) {
      if (at >= piece.start && at < piece.end()) {
        return piece;
      }
    }
    return null;
  }

  private void dropBehindReader() {
    Piece first = pieces.peekFirst();
    while (first != null && first.end() <= readerAt - BEHIND) {
      pieces.removeFirst();
      first = pieces.peekFirst();
    }
  }

  /** Drops what is held and lets the fetcher start at the given position. */
  private void startAt(long offset, int firstPiece) {
    position++;
    pieces.clear();
    fetchedTo = offset;
    readerAt = offset;
    nextPiece = Math.max(MIN_PIECE, Math.min(firstPiece, MAX_PIECE));
    failure = null;
    retryNotBeforeNanos = System.nanoTime();
  }

  private void startFetcher() {
    if (fetcher == null) {
      fetcher = new Thread(this::fetch, "SmbStreamReadAhead");
      fetcher.setDaemon(true);
      fetcher.start();
    }
  }

  private void fetch() {
    while (true) {
      long offset;
      int length;
      int forPosition;
      synchronized (lock) {
        while (!closed) {
          boolean nothingToDo =
              idle || failure != null || fetchedTo >= end() || fetchedTo - readerAt >= ahead;
          long pauseNanos = retryNotBeforeNanos - System.nanoTime();
          if (!nothingToDo && pauseNanos <= 0) {
            break;
          }
          try {
            if (nothingToDo) {
              lock.wait();
            } else {
              TimeUnit.NANOSECONDS.timedWait(lock, pauseNanos);
            }
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
          }
        }
        if (closed) {
          return;
        }
        offset = fetchedTo;
        length = (int) Math.min((long) nextPiece, end() - offset);
        forPosition = position;
        fetching = true;
        fetches++;
      }

      byte[] data = new byte[length];
      int fetch;
      synchronized (lock) {
        fetch = fetches;
      }
      int count = 0;
      IOException failed = null;
      try {
        count = source.read(offset, data, length);
      } catch (IOException e) {
        failed = e;
      } catch (RuntimeException e) {
        failed = new IOException("Failed to read SMB stream", e);
      }

      boolean release;
      synchronized (lock) {
        fetching = false;
        release = releaseWhenFetched && idle && !closed;
        releaseWhenFetched = false;
        if (!closed && forPosition == position) {
          if (failed != null) {
            failure = failed;
            failedFetch = fetch;
            retryNotBeforeNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RETRY_PAUSE_MS);
          } else if (count <= 0) {
            endOfFile = offset; // the file is shorter than it was when it was opened
          } else {
            pieces.addLast(new Piece(offset, data, count));
            fetchedTo = offset + count;
            nextPiece = Math.min(MAX_PIECE, nextPiece * 2);
          }
        }
        lock.notifyAll();
      }
      if (release) {
        source.releaseHandle();
      }
    }
  }
}
