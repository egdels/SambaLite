/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.ui;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.sync.SyncConfig;
import de.schliweb.sambalite.sync.SyncDirection;
import de.schliweb.sambalite.util.MediaLocation;
import java.util.List;

/**
 * Asks once for the permission to read the location in photos and videos (#55), when the user first
 * uploads: by hand, by sharing to the app, or with a folder sync that uploads. Without it Android
 * zeroes the GPS data in what the app reads, and photos arrive on the server without their
 * location. A sync runs in the background, where Android cannot ask: syncs that upload are asked
 * for when one is saved, and those from before when the app is opened.
 *
 * <p>Whatever the answer, the upload goes on; the question is not repeated. The permission can be
 * given later in the app's settings of Android.
 *
 * <p>Create it while the activity is created: it registers for an activity result.
 */
public final class MediaLocationPrompt {

  private static final String PREFS = "media_location";
  private static final String KEY_ASKED = "asked";

  private final AppCompatActivity activity;
  private final ActivityResultLauncher<String> launcher;
  @Nullable private Runnable next;

  public MediaLocationPrompt(@NonNull AppCompatActivity activity) {
    this.activity = activity;
    this.launcher =
        activity.registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), this::onAnswer);
  }

  /** Whether the user still is to be asked: not given, and not asked before. */
  static boolean isToBeAsked(@NonNull Context context) {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        && !MediaLocation.isGranted(context)
        && !prefs(context).getBoolean(KEY_ASKED, false);
  }

  /** Whether one of the syncs uploads. */
  static boolean uploads(@NonNull List<SyncConfig> configs) {
    for (SyncConfig c : configs) {
      if (c.getDirection() != SyncDirection.REMOTE_TO_LOCAL) return true;
    }
    return false;
  }

  /** Before an upload: asks if not asked before, then runs {@code then}, whatever the answer. */
  public void askOnce(@NonNull Runnable then) {
    if (!isToBeAsked(activity) || activity.isFinishing()) {
      then.run();
      return;
    }
    prefs(activity).edit().putBoolean(KEY_ASKED, true).apply();
    next = then;
    new MaterialAlertDialogBuilder(activity)
        .setTitle(R.string.media_location_title)
        .setMessage(R.string.media_location_message)
        .setPositiveButton(
            R.string.media_location_continue,
            (d, w) -> launcher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION))
        .setNegativeButton(R.string.rate_hint_not_now, (d, w) -> onAnswer(false))
        .setOnCancelListener(d -> onAnswer(false))
        .show();
  }

  /** For syncs that upload, saved now or before: asks if not asked before. */
  public void askOnceFor(@NonNull List<SyncConfig> configs) {
    if (uploads(configs)) askOnce(() -> {});
  }

  /** For a sync just saved with this direction: asks if it uploads and was not asked before. */
  public void askOnceFor(@NonNull SyncDirection direction) {
    if (direction != SyncDirection.REMOTE_TO_LOCAL) askOnce(() -> {});
  }

  private void onAnswer(boolean granted) {
    if (!granted && !activity.isFinishing()) {
      Toast.makeText(activity, R.string.media_location_denied, Toast.LENGTH_LONG).show();
    }
    Runnable then = next;
    next = null;
    if (then != null) then.run();
  }

  private static SharedPreferences prefs(@NonNull Context context) {
    return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }
}
