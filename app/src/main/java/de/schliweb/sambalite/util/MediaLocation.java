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
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;

/**
 * The location in photos and videos the app uploads (#55).
 *
 * <p>Since Android 10 the system zeroes the GPS data in the EXIF block of a photo (and the location
 * of a video) that an app reads through the Storage Access Framework (a picked file, a picked
 * folder, a synced folder), unless the app holds {@link Manifest.permission#ACCESS_MEDIA_LOCATION}.
 * The file keeps its size, so an upload looked complete. With the permission a plain read gives the
 * original bytes. Checked on Android 17:
 *
 * <ul>
 *   <li>A media store URI another app shares, with a read grant, is read with its location whether
 *       or not the app has the permission.
 *   <li>{@code MediaStore.setRequireOriginal} does not help: the grant covers the URI as shared,
 *       not the one asking for the original, so the read is refused.
 * </ul>
 */
public final class MediaLocation {

  private MediaLocation() {}

  /** Whether the app may read the location in photos and videos. */
  public static boolean isGranted(@NonNull Context context) {
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        || ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_MEDIA_LOCATION)
            == PackageManager.PERMISSION_GRANTED;
  }
}
