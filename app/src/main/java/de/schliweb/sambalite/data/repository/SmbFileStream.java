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
import java.io.Closeable;
import java.io.IOException;

/**
 * A long-lived, read-only SMB file handle that supports random-offset reads. Used for streaming
 * media directly from a share without writing the whole file to local storage.
 *
 * <p>The handle keeps its cached SMB share busy for its whole lifetime, so the idle cleanup does
 * not close the session while a video is playing. Users must call {@link #close()} when done.
 */
public interface SmbFileStream extends Closeable {

  /** The size of the remote file in bytes. */
  long getSize();

  /**
   * Reads up to {@code length} bytes from the given byte offset.
   *
   * @param offset the offset in the remote file to start reading from
   * @param buffer the destination buffer
   * @param length the maximum number of bytes to read
   * @return the number of bytes read, or 0 at end of file
   * @throws IOException if the data could not be read before the retries ran out
   */
  int read(long offset, @NonNull byte[] buffer, int length) throws IOException;

  /**
   * Releases the underlying SMB file handle without ending the stream. A later {@link #read} opens
   * the file again. Used when playback has been paused for a long time so the share is not kept
   * busy while the client still holds its descriptor.
   */
  void releaseHandle();

  @Override
  void close();
}
