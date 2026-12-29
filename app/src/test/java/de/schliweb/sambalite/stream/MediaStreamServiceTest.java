/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.stream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

/** The service that keeps the process at work while a player reads a stream. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MediaStreamServiceTest {

  private final Context context = ApplicationProvider.getApplicationContext();

  private ServiceController<MediaStreamService> deliver(Intent started) {
    ServiceController<MediaStreamService> controller =
        Robolectric.buildService(MediaStreamService.class, started).create();
    controller.startCommand(0, 1);
    return controller;
  }

  @Test
  public void start_runsInTheForegroundWithTheFilmsName() {
    MediaStreamService.start(context, "My movie.mp4");
    Intent started = shadowOf((android.app.Application) context).getNextStartedService();
    assertNotNull(started);

    MediaStreamService service = deliver(started).get();

    assertTrue(shadowOf(service).isLastForegroundNotificationAttached());
    Notification notification = shadowOf(service).getLastForegroundNotification();
    assertEquals(
        "My movie.mp4", notification.extras.getCharSequence(Notification.EXTRA_TEXT).toString());
    assertFalse(shadowOf(service).isStoppedBySelf());
  }

  @Test
  public void stoppedBeforeItHadStarted_endsItselfOnceStarted() {
    MediaStreamService.start(context, "My movie.mp4");
    Intent started = shadowOf((android.app.Application) context).getNextStartedService();
    MediaStreamService.stop(context);

    MediaStreamService service = deliver(started).get();

    assertTrue(shadowOf(service).isStoppedBySelf());
  }

  @Test
  public void timeIsOver_theServiceEnds() {
    MediaStreamService.start(context, "My movie.mp4");
    MediaStreamService service =
        deliver(shadowOf((android.app.Application) context).getNextStartedService()).get();

    service.onTimeout(1, 1);

    assertTrue(shadowOf(service).isStoppedBySelf());
  }
}
