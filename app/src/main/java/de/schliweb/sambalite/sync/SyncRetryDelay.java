/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.sync;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;

/**
 * When a scheduled sync that failed is tried again, per sync.
 *
 * <p>All scheduled syncs share one periodic run. If that run asked WorkManager to retry whenever
 * one sync failed, WorkManager would wait longer each time (up to five hours) and hold back every
 * other sync with it: one server that sleeps at night stopped a 15-minute sync for hours. Instead
 * the periodic run always succeeds, and a sync that failed waits on its own: 15 minutes after the
 * first failure, then 30, 60 and so on, but never longer than its own interval. The next success,
 * scheduled or by hand, ends the wait.
 */
public final class SyncRetryDelay {

  static final String PREFS = "sync_retry_delay";
  static final long FIRST_MS = 15 * 60 * 1000L;

  private static final String FAILURES = "failures_";
  private static final String FAILED_AT = "failed_at_";

  /** Enough doublings to pass any interval; keeps the shift below from overflowing. */
  private static final int MOST_DOUBLINGS = 16;

  private final SharedPreferences prefs;

  public SyncRetryDelay(@NonNull Context context) {
    prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }

  /** The wait after the given number of failures in a row, for a sync with this interval. */
  static long delayMs(int failures, long intervalMs) {
    if (failures <= 0) {
      return 0;
    }
    long delay = FIRST_MS << Math.min(failures - 1, MOST_DOUBLINGS);
    return Math.min(delay, Math.max(intervalMs, FIRST_MS));
  }

  /** The time before which the sync is not tried again, or 0 if it may run whenever it is due. */
  public long retryAt(@NonNull String configId, long intervalMs) {
    int failures = prefs.getInt(FAILURES + configId, 0);
    if (failures == 0) {
      return 0;
    }
    return prefs.getLong(FAILED_AT + configId, 0) + delayMs(failures, intervalMs);
  }

  /** Records a failed attempt, so that the next one waits longer. */
  public void failed(@NonNull String configId, long now) {
    int failures = prefs.getInt(FAILURES + configId, 0);
    prefs
        .edit()
        .putInt(FAILURES + configId, Math.min(failures + 1, MOST_DOUBLINGS + 1))
        .putLong(FAILED_AT + configId, now)
        .apply();
  }

  /** Ends the wait: the sync went through. */
  public void succeeded(@NonNull String configId) {
    if (prefs.contains(FAILURES + configId)) {
      prefs.edit().remove(FAILURES + configId).remove(FAILED_AT + configId).apply();
    }
  }

  /** The failures in a row so far. */
  public int failures(@NonNull String configId) {
    return prefs.getInt(FAILURES + configId, 0);
  }
}
