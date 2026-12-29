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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.NotificationManager;
import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import androidx.work.Data;
import androidx.work.ForegroundUpdater;
import androidx.work.ListenableWorker;
import androidx.work.testing.TestWorkerBuilder;
import androidx.work.impl.utils.futures.SettableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Which sync runs ask for a foreground service. From Android 15 on the service has a daily time
 * limit, and a scheduled run that is refused it must still stop when the system stops its job.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FolderSyncWorkerForegroundTest {

  private Context context;
  private final AtomicInteger foregroundRequests = new AtomicInteger();

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    for (String name :
        new String[] {
          "sambalite_sync_configs", "sambalite_connections", "sambalite_sync_state",
          "sync_run_history"
        }) {
      context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit();
    }
  }

  @org.junit.After
  public void tearDown() {
    FolderSyncWorker.sdk = android.os.Build.VERSION.SDK_INT;
  }

  @SuppressWarnings("RestrictedApi")
  private ListenableWorker.Result run(boolean userStarted) {
    ForegroundUpdater counting =
        (ctx, id, info) -> {
          foregroundRequests.incrementAndGet();
          SettableFuture<Void> done = SettableFuture.create();
          done.set(null);
          return done;
        };
    FolderSyncWorker worker =
        TestWorkerBuilder.from(context, FolderSyncWorker.class, Executors.newSingleThreadExecutor())
            .setInputData(
                new Data.Builder()
                    .putBoolean(FolderSyncWorker.KEY_USER_STARTED, userStarted)
                    .build())
            .setForegroundUpdater(counting)
            .build();
    return worker.doWork();
  }

  private int shownNotifications() {
    return shadowOf(context.getSystemService(NotificationManager.class))
        .getAllNotifications()
        .size();
  }

  @Test
  public void theRule() {
    assertTrue("Android 14, scheduled", FolderSyncWorker.runsAsForegroundService(false, 34));
    assertFalse("Android 15, scheduled", FolderSyncWorker.runsAsForegroundService(false, 35));
    assertFalse("Android 16, scheduled", FolderSyncWorker.runsAsForegroundService(false, 36));
    assertTrue("Android 15, by the user", FolderSyncWorker.runsAsForegroundService(true, 35));
    assertTrue("Android 9, by the user", FolderSyncWorker.runsAsForegroundService(true, 28));
  }

  @Test
  public void android15_aScheduledRunAsksForNoForegroundService() {
    FolderSyncWorker.sdk = 35;
    assertEquals(ListenableWorker.Result.success(), run(false));

    assertEquals(0, foregroundRequests.get());
    assertEquals("its own notification is gone when it ends", 0, shownNotifications());
  }

  @Test
  public void android15_aRunStartedByTheUserAsksForTheForegroundService() {
    FolderSyncWorker.sdk = 35;
    assertEquals(ListenableWorker.Result.success(), run(true));

    assertEquals(1, foregroundRequests.get());
  }

  @Test
  public void android14_aScheduledRunAsksForTheForegroundServiceAsBefore() {
    FolderSyncWorker.sdk = 34;
    assertEquals(ListenableWorker.Result.success(), run(false));

    assertEquals(1, foregroundRequests.get());
  }
}
