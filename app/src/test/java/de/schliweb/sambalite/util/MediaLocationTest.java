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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests whether the app may read the location in photos (#55). */
@RunWith(RobolectricTestRunner.class)
public class MediaLocationTest {

  @Test
  @Config(sdk = 34)
  public void grantedOnlyWithThePermission() {
    Application app = ApplicationProvider.getApplicationContext();
    assertFalse(MediaLocation.isGranted(app));

    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);

    assertTrue(MediaLocation.isGranted(app));
  }

  @Test
  @Config(sdk = 28)
  public void beforeAndroid10TheLocationIsNeverRemoved() {
    assertTrue(MediaLocation.isGranted(ApplicationProvider.getApplicationContext()));
  }
}
