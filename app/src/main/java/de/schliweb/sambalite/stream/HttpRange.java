/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.stream;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.Locale;

/**
 * A single byte range of an HTTP {@code Range} request. Supports the forms {@code bytes=start-end},
 * {@code bytes=start-} and {@code bytes=-suffix}. Multiple ranges and other units are ignored
 * (serving the complete file instead).
 */
public final class HttpRange {

  public enum Kind {
    NONE,
    VALID,
    UNSATISFIABLE
  }

  private final Kind kind;
  private final long start;
  private final long end;

  private HttpRange(Kind kind, long start, long end) {
    this.kind = kind;
    this.start = start;
    this.end = end;
  }

  public @NonNull Kind getKind() {
    return kind;
  }

  public long getStart() {
    return start;
  }

  /** Inclusive end offset. */
  public long getEnd() {
    return end;
  }

  public long getLength() {
    if (kind != Kind.VALID) {
      return 0;
    }
    return end - start + 1;
  }

  /**
   * Parses a Range header value against a file size.
   *
   * @param header raw header value, may be {@code null}
   * @param size total file size in bytes
   * @return the parsed range
   */
  public static @NonNull HttpRange parse(@Nullable String header, long size) {
    if (header == null) {
      return new HttpRange(Kind.NONE, 0, 0);
    }
    String value = header.trim();
    if (value.isEmpty()) {
      return new HttpRange(Kind.NONE, 0, 0);
    }
    if (!value.toLowerCase(Locale.ROOT).startsWith("bytes=")) {
      // Unknown range units are ignored per RFC 9110.
      return new HttpRange(Kind.NONE, 0, 0);
    }
    String spec = value.substring("bytes=".length()).trim();
    if (spec.contains(",")) {
      // Multipart ranges are not supported; let the client fetch the whole file instead.
      return new HttpRange(Kind.NONE, 0, 0);
    }
    if (size <= 0) {
      return new HttpRange(Kind.UNSATISFIABLE, 0, 0);
    }
    int dash = spec.indexOf('-');
    if (dash < 0 || spec.indexOf('-', dash + 1) >= 0) {
      return new HttpRange(Kind.UNSATISFIABLE, 0, 0);
    }
    String from = spec.substring(0, dash).trim();
    String to = spec.substring(dash + 1).trim();
    try {
      long start;
      long end;
      if (from.isEmpty()) {
        // Suffix range: last N bytes
        if (to.isEmpty()) {
          return new HttpRange(Kind.UNSATISFIABLE, 0, 0);
        }
        long suffix = Long.parseLong(to);
        if (suffix <= 0) {
          return new HttpRange(Kind.UNSATISFIABLE, 0, 0);
        }
        start = Math.max(0, size - suffix);
        end = size - 1;
      } else {
        start = Long.parseLong(from);
        if (start < 0 || start >= size) {
          return new HttpRange(Kind.UNSATISFIABLE, 0, 0);
        }
        if (to.isEmpty()) {
          end = size - 1;
        } else {
          end = Long.parseLong(to);
          if (end < start) {
            return new HttpRange(Kind.UNSATISFIABLE, 0, 0);
          }
          end = Math.min(end, size - 1);
        }
      }
      return new HttpRange(Kind.VALID, start, end);
    } catch (NumberFormatException e) {
      return new HttpRange(Kind.UNSATISFIABLE, 0, 0);
    }
  }
}
