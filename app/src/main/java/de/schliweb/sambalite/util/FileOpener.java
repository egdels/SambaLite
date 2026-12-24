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

import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.core.content.FileProvider;
import java.io.File;

/** Utility class for opening files with an appropriate app via Intent.ACTION_VIEW. */
public final class FileOpener {

  private FileOpener() {}

  /**
   * Opens a local file with a matching app via Intent.ACTION_VIEW.
   *
   * @param context Activity context
   * @param file the locally cached file to open
   * @return true if an app was found and the file was opened, false otherwise
   */
  public static boolean openFile(@NonNull Context context, @NonNull File file) {
    String mimeType = MimeTypeUtils.getMimeType(file.getName());
    Uri contentUri =
        FileProvider.getUriForFile(context, context.getPackageName() + ".fileprovider", file);
    return openUri(context, contentUri, mimeType);
  }

  /**
   * Opens a content URI with a matching app via Intent.ACTION_VIEW, granting temporary read access
   * to the receiving app.
   *
   * @param context Activity context
   * @param uri the content URI to open
   * @param mimeType the MIME type of the content
   * @return true if an app was found and the URI was opened, false otherwise
   */
  public static boolean openUri(
      @NonNull Context context, @NonNull Uri uri, @NonNull String mimeType) {
    Intent intent = new Intent(Intent.ACTION_VIEW);
    intent.setDataAndType(uri, mimeType);
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    // Also carry the URI in ClipData so the read grant reaches the chosen player reliably.
    intent.setClipData(ClipData.newRawUri("", uri));

    try {
      context.startActivity(intent);
      return true;
    } catch (android.content.ActivityNotFoundException | SecurityException e) {
      return false;
    }
  }
}
