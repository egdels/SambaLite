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
  private static final String STATE = "media_location_prompt";
  private static final String STATE_ACTION = "action";
  private static final String STATE_ARGS = "args";
  private static final String STATE_EXPLAINING = "explaining";

  private final AppCompatActivity activity;
  private final Listener listener;
  private final ActivityResultLauncher<String> launcher;

  /** The action waiting for the answer, or {@code null}. */
  @Nullable private String action;

  @NonNull private Bundle args = new Bundle();

  /** Whether the explanation is open (shown again in a new instance of the activity). */
  private boolean explaining;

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

  /** Whether the user still is to be asked: not given, and not answered before. */
  public static boolean isToBeAsked(@NonNull Context context) {
    return Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        && !MediaLocation.isGranted(context)
        && !prefs(context).getBoolean(KEY_ANSWERED, false);
  }

  /** Whether one of the syncs uploads. */
  static boolean uploads(@NonNull List<SyncConfig> configs) {
    for (SyncConfig c : configs) {
      if (uploads(c.getDirection())) return true;
    }
    return false;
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
    if (this.action != null) return; // a question is open already
    if (!isToBeAsked(activity) || activity.isFinishing() || activity.isDestroyed()) {
      listener.onAnswered(action, a);
      return;
    }
    this.action = action;
    this.args = a;
    explain();
  }

  private void explain() {
    explaining = true;
    new MaterialAlertDialogBuilder(activity)
        .setTitle(R.string.media_location_title)
        .setMessage(R.string.media_location_message)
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
    prefs(activity).edit().putBoolean(KEY_ANSWERED, true).apply();
    if (!granted && !activity.isFinishing()) {
      Toast.makeText(activity, R.string.media_location_denied, Toast.LENGTH_LONG).show();
    }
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
      b.putBoolean(STATE_EXPLAINING, explaining);
    }
    return b;
  }

  private void restoreState() {
    Bundle b = activity.getSavedStateRegistry().consumeRestoredStateForKey(STATE);
    if (b == null || b.getString(STATE_ACTION) == null) return;
    action = b.getString(STATE_ACTION);
    Bundle restored = b.getBundle(STATE_ARGS);
    args = restored != null ? restored : new Bundle();
    // Waiting for Android's question: its answer comes to this instance's launcher
    if (b.getBoolean(STATE_EXPLAINING)) explain();
  }

  private static SharedPreferences prefs(@NonNull Context context) {
    return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }
}
