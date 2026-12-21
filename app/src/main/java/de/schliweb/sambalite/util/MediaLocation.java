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

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import java.io.IOException;
import java.io.InputStream;

/**
 * Reads photos and videos with their location (#55).
 *
 * <p>Since Android 10 the system zeroes the GPS data in the EXIF block of a photo (and the location
 * of a video) that an app reads, unless the app holds {@link
 * Manifest.permission#ACCESS_MEDIA_LOCATION}. The file keeps its size, so an upload looked
 * complete.
 *
 * <p>For a document of the Storage Access Framework (a picked file or folder) the permission is all
 * it takes: the provider then gives the original bytes (checked on Android 17). A media store URI,
 * as some apps share, gives them only when asked with {@link MediaStore#setRequireOriginal}. If
 * that does not work, the file is read as before: an upload never fails because of this, at worst
 * it has no location.
 */
public final class MediaLocation {

  private static final String TAG = "MediaLocation";

  private MediaLocation() {}

  /** Whether the app may read the location in photos and videos. */
  public static boolean isGranted(@NonNull Context context) {
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        || ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION)
            == PackageManager.PERMISSION_GRANTED;
  }

  /**
   * Opens a file for reading, a photo or video with its location if the app may read it.
   *
   * @return the stream, or {@code null} if the provider gives none
   */
  @Nullable
  public static InputStream open(@NonNull Context context, @NonNull Uri uri) throws IOException {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && isGranted(context)) {
      Uri original = originalOf(uri);
      if (original != null) {
        try {
          InputStream in = context.getContentResolver().openInputStream(original);
          if (in != null) return in;
        } catch (IOException | RuntimeException e) {
          LogUtils.d(TAG, "Original of " + uri + " not readable, reading it as is: " + e);
        }
      }
    }
    return context.getContentResolver().openInputStream(uri);
  }

  /** The URI asking for the unredacted file, or {@code null} if a plain read gives it. */
  @Nullable
  private static Uri originalOf(@NonNull Uri uri) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null;
    return MediaStore.AUTHORITY.equals(uri.getAuthority())
        ? MediaStore.setRequireOriginal(uri)
        : null;
  }
}
