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

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import androidx.annotation.NonNull;
import java.util.concurrent.TimeUnit;

/**
 * Decides when the main screen may ask for a rating on Google Play. The hint is shown at most until
 * the user answers it once, only for installations from Google Play, and only after the app has
 * proven useful: some days of use and a number of transfers or syncs that went through.
 */
public final class RatingHint {

  /** Transfers or syncs that must have succeeded before the hint is shown. */
  public static final int REQUIRED_SUCCESSES = 10;

  /** Time since the first installation before the hint is shown. */
  public static final long REQUIRED_AGE_MILLIS = TimeUnit.DAYS.toMillis(7);

  private static final String PREFS_NAME = "de.schliweb.sambalite.support";
  private static final String KEY_SUCCESS_COUNT = "success_count";
  private static final String KEY_HINT_ANSWERED = "rating_hint_answered";

  private RatingHint() {}

  /** Counts a transfer or sync that went through without errors. */
  public static synchronized void recordSuccess(@NonNull Context context) {
    SharedPreferences prefs = prefs(context);
    int count = prefs.getInt(KEY_SUCCESS_COUNT, 0);
    if (count >= REQUIRED_SUCCESSES) return;
    prefs.edit().putInt(KEY_SUCCESS_COUNT, count + 1).apply();
  }

  /** Remembers that the user answered the hint (rated or declined); it is not shown again. */
  public static void markAnswered(@NonNull Context context) {
    prefs(context).edit().putBoolean(KEY_HINT_ANSWERED, true).apply();
  }

  /** Returns whether the hint should be shown now. */
  public static boolean shouldShow(@NonNull Context context, @NonNull InstallSource source) {
    SharedPreferences prefs = prefs(context);
    return isDue(
        source,
        firstInstallTime(context),
        System.currentTimeMillis(),
        prefs.getInt(KEY_SUCCESS_COUNT, 0),
        prefs.getBoolean(KEY_HINT_ANSWERED, false));
  }

  /** The rule itself, without any state. */
  static boolean isDue(
      @NonNull InstallSource source,
      long firstInstallTime,
      long now,
      int successes,
      boolean answered) {
    if (source != InstallSource.GOOGLE_PLAY || answered) return false;
    if (successes < REQUIRED_SUCCESSES) return false;
    return firstInstallTime > 0 && now - firstInstallTime >= REQUIRED_AGE_MILLIS;
  }

  private static long firstInstallTime(@NonNull Context context) {
    try {
      return context
          .getPackageManager()
          .getPackageInfo(context.getPackageName(), 0)
          .firstInstallTime;
    } catch (PackageManager.NameNotFoundException | RuntimeException e) {
      return 0;
    }
  }

  private static SharedPreferences prefs(@NonNull Context context) {
    return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
  }
}
