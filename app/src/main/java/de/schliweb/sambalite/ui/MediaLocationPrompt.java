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
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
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
 * for before one is saved, and those from before when the app is opened.
 *
 * <p>Whatever the answer, the upload goes on. Once the user has answered, the question is not
 * repeated; the permission can be given later in the app's settings of Android. That the user
 * answered is kept on this device only (it is left out of backups): on a new device the question
 * comes again unless the permission came along.
 *
 * <p>What is to happen after the answer is given as an action with its arguments, which survive a
 * new instance of the activity (a rotated screen): the explanation is shown again, or the answer to
 * Android's question goes to the new instance. Create the prompt while the activity is created: it
 * registers for an activity result and for the saved state.
 */
public final class MediaLocationPrompt {

  /** What to do once the user has answered, or right away when there is nothing to ask. */
  public interface Listener {
    void onAnswered(@NonNull String action, @NonNull Bundle args);
  }

  static final String PREFS = "media_location";
  static final String KEY_ANSWERED = "answered";

  /**
   * Whether the user allowed it: if it is gone again, Android took it back, and it is asked anew.
   */
  static final String KEY_GRANTED = "granted";

  private static final String STATE = "media_location_prompt";
  private static final String STATE_ACTION = "action";
  private static final String STATE_ARGS = "args";
  private static final String STATE_EXPLAINING = "explaining";
  private static final String STATE_ANSWERED = "answered";

  private final AppCompatActivity activity;
  private final Listener listener;
  private final ActivityResultLauncher<String> launcher;

  /** The action waiting for the answer, or {@code null}. */
  @Nullable private String action;

  @NonNull private Bundle args = new Bundle();

  /** Whether the explanation is open (shown again in a new instance of the activity). */
  private boolean explaining;

  /** Whether the saved state of the instance before has been taken over. */
  private boolean restored;

  /** Whether the activity is not ready for the question and its action yet, see {@link #hold}. */
  private boolean held;

  /** Held back: the explanation to show again, or the answer to hand on. */
  private boolean explainWhenReleased;

  private boolean answeredWhileHeld;

  public MediaLocationPrompt(@NonNull AppCompatActivity activity, @NonNull Listener listener) {
    this.activity = activity;
    this.listener = listener;
    this.launcher =
        activity.registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), this::onAnswer);
    activity.getSavedStateRegistry().registerSavedStateProvider(STATE, this::saveState);
    activity
        .getLifecycle()
        .addObserver(
            new DefaultLifecycleObserver() {
              @Override
              public void onCreate(@NonNull LifecycleOwner owner) {
                restoreState();
              }
            });
  }

  /**
   * Whether the user still is to be asked: not given, and not answered before, or given before and
   * gone since (Android takes the permissions of apps not opened for months back).
   */
  public static boolean isToBeAsked(@NonNull Context context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || MediaLocation.isGranted(context)) {
      return false;
    }
    SharedPreferences p = prefs(context);
    return !p.getBoolean(KEY_ANSWERED, false) || p.getBoolean(KEY_GRANTED, false);
  }

  /** Whether one of the syncs uploads. */
  static boolean uploads(@NonNull List<SyncConfig> configs) {
    for (SyncConfig c : configs) {
      if (uploads(c.getDirection())) return true;
    }
    return false;
  }

  /**
   * Whether one of the files is a photo or video whose location Android would remove: by its type,
   * and not a media store URI another app shared, which is read with its location anyway.
   */
  public static boolean anyPhotoOrVideo(@NonNull Context context, @NonNull List<Uri> uris) {
    for (Uri uri : uris) {
      if (uri == null || "media".equals(authorityWithoutUser(uri.getAuthority()))) continue;
      String type;
      try {
        type = context.getContentResolver().getType(uri);
      } catch (RuntimeException e) {
        type = null;
      }
      if (type == null) {
        type =
            android.webkit.MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(
                    android.webkit.MimeTypeMap.getFileExtensionFromUrl(uri.toString()));
      }
      if (type != null && (type.startsWith("image/") || type.startsWith("video/"))) return true;
    }
    return false;
  }

  /** The authority without the user a URI of another profile names ({@code 10@media}). */
  @Nullable
  static String authorityWithoutUser(@Nullable String authority) {
    if (authority == null) return null;
    int at = authority.lastIndexOf('@');
    return at >= 0 ? authority.substring(at + 1) : authority;
  }

  /** Whether a sync of this direction uploads. */
  static boolean uploads(@Nullable SyncDirection direction) {
    return direction != SyncDirection.REMOTE_TO_LOCAL;
  }

  /**
   * Before an upload: asks if the user has not answered before, then hands {@code action} to the
   * listener, whatever the answer; right away when there is nothing to ask.
   */
  public void askOnce(@NonNull String action, @Nullable Bundle args) {
    Bundle a = args != null ? args : new Bundle();
    // Called from the activity's onCreate, before the lifecycle's ON_CREATE: the question of the
    // instance before comes first, and is not asked a second time.
    restoreState();
    if (this.action != null) return; // a question is open already
    if (!isToBeAsked(activity) || activity.isFinishing() || activity.isDestroyed()) {
      listener.onAnswered(action, a);
      return;
    }
    this.action = action;
    this.args = a;
    explain();
  }

  /**
   * Holds a question taken over from the instance before, and its answer, until {@link #release}:
   * for an activity that is not ready for them yet (still locked, its connection not loaded).
   */
  public void hold() {
    held = true;
  }

  /** Shows the held question again, or hands on its answer. */
  public void release() {
    if (!held) return;
    held = false;
    if (explainWhenReleased) {
      explainWhenReleased = false;
      explain();
    } else if (answeredWhileHeld) {
      answeredWhileHeld = false;
      handOn();
    }
  }

  private void explain() {
    if (held) {
      explainWhenReleased = true;
      return;
    }
    explaining = true;
    new MaterialAlertDialogBuilder(activity)
        .setTitle(R.string.media_location_title)
        // Up to Android 13 Android's question has "Allow" and "Don't allow"; from 14 on it has
        // "Allow all" and "Limited" (seen on the emulators for Android 10, 11, 13 and 17)
        .setMessage(
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                ? R.string.media_location_message
                : R.string.media_location_message_allow)
        .setPositiveButton(
            R.string.media_location_continue,
            (d, w) -> {
              explaining = false;
              launcher.launch(Manifest.permission.ACCESS_MEDIA_LOCATION);
            })
        .setNegativeButton(
            R.string.rate_hint_not_now,
            (d, w) -> {
              explaining = false;
              onAnswer(false);
            })
        .setOnCancelListener(
            d -> {
              explaining = false;
              onAnswer(false);
            })
        .show();
  }

  private void onAnswer(boolean granted) {
    prefs(activity).edit().putBoolean(KEY_ANSWERED, true).putBoolean(KEY_GRANTED, granted).apply();
    if (!granted && !activity.isFinishing()) {
      Toast.makeText(activity, R.string.media_location_denied, Toast.LENGTH_LONG).show();
    }
    if (held) {
      answeredWhileHeld = true;
      return;
    }
    handOn();
  }

  private void handOn() {
    String done = action;
    Bundle doneArgs = args;
    action = null;
    args = new Bundle();
    if (done != null) listener.onAnswered(done, doneArgs);
  }

  @NonNull
  private Bundle saveState() {
    Bundle b = new Bundle();
    if (action != null) {
      b.putString(STATE_ACTION, action);
      b.putBundle(STATE_ARGS, args);
      b.putBoolean(STATE_EXPLAINING, explaining || explainWhenReleased);
      b.putBoolean(STATE_ANSWERED, answeredWhileHeld);
    }
    return b;
  }

  private void restoreState() {
    if (restored || !activity.getSavedStateRegistry().isRestored()) return;
    restored = true;
    Bundle b = activity.getSavedStateRegistry().consumeRestoredStateForKey(STATE);
    if (b == null || b.getString(STATE_ACTION) == null) return;
    action = b.getString(STATE_ACTION);
    Bundle restored = b.getBundle(STATE_ARGS);
    args = restored != null ? restored : new Bundle();
    if (b.getBoolean(STATE_ANSWERED)) {
      // answered, but the action was held: it runs once released
      if (held) {
        answeredWhileHeld = true;
      } else {
        handOn();
      }
      return;
    }
    // Waiting for Android's question: its answer comes to this instance's launcher
    if (b.getBoolean(STATE_EXPLAINING)) explain();
  }

  private static SharedPreferences prefs(@NonNull Context context) {
    return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }
}
