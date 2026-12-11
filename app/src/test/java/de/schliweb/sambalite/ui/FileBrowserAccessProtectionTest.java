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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.view.View;
import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.util.PreferencesManager;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

/**
 * Tests that the file browser itself enforces the access protection, whoever opens it (#53): the
 * share target and the notifications start it without having asked for authentication.
 *
 * <p>Nobody answers the authentication here; what matters is that a protected file browser shows
 * nothing unless access was granted.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = de.schliweb.sambalite.SambaLiteApp.class)
public class FileBrowserAccessProtectionTest {

  private Context context;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    // The file browser binds the background service, which this test does not need
    Shadows.shadowOf((android.app.Application) context)
        .declareComponentUnbindable(
            new ComponentName(context, de.schliweb.sambalite.service.SmbBackgroundService.class));
    context
        .getSharedPreferences("de.schliweb.sambalite.preferences", Context.MODE_PRIVATE)
        .edit()
        .clear()
        .commit();
  }

  private ActivityController<FileBrowserActivity> start(Intent intent) {
    return Robolectric.buildActivity(FileBrowserActivity.class, intent).setup();
  }

  private static View content(FileBrowserActivity activity) {
    return activity.findViewById(android.R.id.content);
  }

  @Test
  public void protectedAndOpenedByTheShareTarget_showsNothing() {
    new PreferencesManager(context).saveAuthRequiredForAccess(true);

    FileBrowserActivity activity =
        start(FileBrowserActivity.createFolderPickerIntent(context, "some-connection")).get();

    assertEquals(View.INVISIBLE, content(activity).getVisibility());
  }

  @Test
  public void protectedAndOpenedByANotification_showsNothing() {
    new PreferencesManager(context).saveAuthRequiredForAccess(true);

    FileBrowserActivity activity =
        start(
                FileBrowserActivity.createIntentFromUploadNotification(
                    context, "some-connection", "docs"))
            .get();

    assertEquals(View.INVISIBLE, content(activity).getVisibility());
  }

  @Test
  public void protectedAndOpenedByTheStartScreenAfterAuthentication_showsTheContent() {
    new PreferencesManager(context).saveAuthRequiredForAccess(true);

    FileBrowserActivity activity =
        start(
                FileBrowserActivity.withAccessGranted(
                    FileBrowserActivity.createIntent(context, "some-connection")))
            .get();

    assertEquals(View.VISIBLE, content(activity).getVisibility());
  }

  @Test
  public void grantFromTheStartScreen_doesNotSurviveARestoreAfterTheProcessEnded() {
    new PreferencesManager(context).saveAuthRequiredForAccess(true);
    Intent intent =
        FileBrowserActivity.withAccessGranted(
            FileBrowserActivity.createIntent(context, "some-connection"));
    android.os.Bundle state = new android.os.Bundle();
    start(intent).saveInstanceState(state).pause().stop().destroy();

    // A new activity from the same intent and saved state, without the retained ViewModel
    FileBrowserActivity restored =
        Robolectric.buildActivity(FileBrowserActivity.class, intent).setup(state).get();

    assertEquals(View.INVISIBLE, content(restored).getVisibility());
  }

  @Test
  public void unprotected_showsTheContent() {
    FileBrowserActivity activity =
        start(FileBrowserActivity.createFolderPickerIntent(context, "some-connection")).get();

    assertEquals(View.VISIBLE, content(activity).getVisibility());
    assertFalse(new PreferencesManager(context).isAuthRequiredForAccess());
  }
}
