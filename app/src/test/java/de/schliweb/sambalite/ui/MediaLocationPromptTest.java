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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.sync.SyncConfig;
import de.schliweb.sambalite.sync.SyncDirection;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests when the user is asked for the location in uploaded photos (#55). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MediaLocationPromptTest {

  private Application app;

  @Before
  public void setUp() {
    app = ApplicationProvider.getApplicationContext();
    app.getSharedPreferences("media_location", Context.MODE_PRIVATE).edit().clear().commit();
  }

  private static SyncConfig sync(SyncDirection direction) {
    SyncConfig c = new SyncConfig();
    c.setDirection(direction);
    return c;
  }

  @Test
  public void askedOnceAsLongAsThePermissionIsMissing() {
    assertTrue(MediaLocationPrompt.isToBeAsked(app));

    app.getSharedPreferences("media_location", Context.MODE_PRIVATE)
        .edit()
        .putBoolean("asked", true)
        .commit();

    assertFalse(MediaLocationPrompt.isToBeAsked(app));
  }

  @Test
  public void notAskedWhenThePermissionIsThere() {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);

    assertFalse(MediaLocationPrompt.isToBeAsked(app));
  }

  @Test
  public void onlySyncsThatUploadNeedIt() {
    assertFalse(MediaLocationPrompt.uploads(List.of()));
    assertFalse(MediaLocationPrompt.uploads(List.of(sync(SyncDirection.REMOTE_TO_LOCAL))));
    assertTrue(
        MediaLocationPrompt.uploads(
            List.of(sync(SyncDirection.REMOTE_TO_LOCAL), sync(SyncDirection.LOCAL_TO_REMOTE))));
    assertTrue(MediaLocationPrompt.uploads(List.of(sync(SyncDirection.BIDIRECTIONAL))));
  }
}
