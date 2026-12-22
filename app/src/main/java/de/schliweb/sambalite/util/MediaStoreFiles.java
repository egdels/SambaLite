/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.util;

import androidx.annotation.Nullable;
import java.util.regex.Pattern;

/**
 * Files that Android's media store keeps in a folder but that are not there for the user (#56).
 *
 * <p>A photo moved to the trash stays in its folder as {@code .trashed-<time>-IMG_0001.jpg} until
 * the time runs out; a file that is still being written is {@code .pending-<time>-name}. Storage
 * providers may report such a file under its original name ({@code IMG_0001.jpg}), so a sync would
 * upload a trashed photo as a normal one. The name in the file system is still in the document ID
 * of the external storage provider ({@code primary:DCIM/Camera/.trashed-…}), so both are checked.
 */
public final class MediaStoreFiles {

  private static final Pattern HIDDEN = Pattern.compile("^\\.(trashed|pending)-\\d+-(.+)");

  private MediaStoreFiles() {}

  /** Whether a file name is that of a trashed or pending media store file. */
  public static boolean isTrashedOrPending(@Nullable String name) {
    return name != null && HIDDEN.matcher(name).matches();
  }

  /**
   * Whether a document is a trashed or pending media store file, by its display name or by the last
   * part of its document ID.
   */
  public static boolean isTrashedOrPending(
      @Nullable String displayName, @Nullable String documentId) {
    return isTrashedOrPending(displayName) || isTrashedOrPending(lastSegment(documentId));
  }

  /**
   * The name the file had before it went to the trash ({@code IMG_0001.jpg} for {@code
   * .trashed-1767225600-IMG_0001.jpg}); any other name as it is.
   */
  @Nullable
  public static String originalName(@Nullable String name) {
    if (name == null) return null;
    java.util.regex.Matcher m = HIDDEN.matcher(name);
    return m.matches() ? m.group(2) : name;
  }

  @Nullable
  private static String lastSegment(@Nullable String documentId) {
    if (documentId == null) return null;
    int cut = Math.max(documentId.lastIndexOf('/'), documentId.lastIndexOf(':'));
    return documentId.substring(cut + 1);
  }
}
