/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.support;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;
import androidx.annotation.NonNull;
import de.schliweb.sambalite.R;

/** The links of the project and how they are opened. */
public final class SupportLinks {

  public static final String WEBSITE = "https://egdels.github.io/SambaLite/";
  public static final String SOURCE_CODE = "https://github.com/egdels/SambaLite";
  public static final String ISSUES = "https://github.com/egdels/SambaLite/issues";

  private static final String PLAY_STORE_PACKAGE = "com.android.vending";

  private SupportLinks() {}

  /** Opens a link in the browser, or in the app that handles it. */
  public static void open(@NonNull Context context, @NonNull String url) {
    Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
    if (!start(context, intent)) {
      Toast.makeText(context, R.string.support_no_app_for_link, Toast.LENGTH_LONG).show();
    }
  }

  /** Opens the page of the app in the Play Store app, or on the web if the app is missing. */
  public static void openStoreListing(@NonNull Context context) {
    String packageName = context.getPackageName();
    Intent store =
        new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + packageName))
            .setPackage(PLAY_STORE_PACKAGE);
    if (!start(context, store)) {
      open(context, "https://play.google.com/store/apps/details?id=" + packageName);
    }
  }

  private static boolean start(@NonNull Context context, @NonNull Intent intent) {
    try {
      // Links leave the app; the flag also allows a context that is not an activity
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      context.startActivity(intent);
      return true;
    } catch (ActivityNotFoundException | SecurityException e) {
      return false;
    }
  }
}
