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
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.Context;
import android.content.DialogInterface;
import android.content.pm.PackageManager;
import android.os.Bundle;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.sync.SyncConfig;
import de.schliweb.sambalite.sync.SyncDirection;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowLooper;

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

  private final List<ActivityController<?>> started = new java.util.ArrayList<>();

  /** Starts an activity that is destroyed after the test, so that its window is released. */
  private <T extends android.app.Activity> ActivityController<T> start(Class<T> type) {
    ActivityController<T> controller = Robolectric.buildActivity(type);
    started.add(controller);
    return controller.setup();
  }

  @org.junit.After
  public void tearDown() {
    for (ActivityController<?> controller : started) {
      controller.pause().stop().destroy();
    }
    ShadowLooper.idleMainLooper();
    // The window of an activity replaced by recreate() and those of open dialogs stay attached
    Object windows =
        org.robolectric.util.ReflectionHelpers.callStaticMethod(
            org.robolectric.util.ReflectionHelpers.loadClass(
                getClass().getClassLoader(), "android.view.WindowManagerGlobal"),
            "getInstance");
    org.robolectric.util.ReflectionHelpers.callInstanceMethod(
        windows,
        "closeAll",
        org.robolectric.util.ReflectionHelpers.ClassParameter.from(android.os.IBinder.class, null),
        org.robolectric.util.ReflectionHelpers.ClassParameter.from(String.class, null),
        org.robolectric.util.ReflectionHelpers.ClassParameter.from(String.class, null));
    ShadowLooper.idleMainLooper();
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
        .putBoolean(MediaLocationPrompt.KEY_ANSWERED, true)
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
  /** An activity with a prompt, as the app's activities create it. */
  public static class Host extends AppCompatActivity {
    static final List<String> answered = new ArrayList<>();
    MediaLocationPrompt prompt;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
      setTheme(com.google.android.material.R.style.Theme_Material3_DayNight);
      super.onCreate(savedInstanceState);
      prompt =
          new MediaLocationPrompt(
              this, (action, args) -> answered.add(action + ":" + args.getString("x")));
    }
  }

  private static Bundle args(String x) {
    Bundle b = new Bundle();
    b.putString("x", x);
    return b;
  }

  private static AlertDialog shownDialog() {
    ShadowLooper.idleMainLooper();
    return (AlertDialog) ShadowDialog.getLatestDialog();
  }

  @Test
  public void withNothingToAskTheActionRunsAtOnce() {
    Host.answered.clear();
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);
    Host host = start(Host.class).get();

    host.prompt.askOnce("upload", args("a"));

    assertEquals(List.of("upload:a"), Host.answered);
  }

  @Test
  public void notNowGoesOnWithTheUploadAndIsNotAskedAgain() {
    Host.answered.clear();
    Host host = start(Host.class).get();

    host.prompt.askOnce("upload", args("a"));
    assertTrue(Host.answered.isEmpty());
    shownDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
    ShadowLooper.idleMainLooper();

    assertEquals(List.of("upload:a"), Host.answered);
    assertFalse(MediaLocationPrompt.isToBeAsked(app));
  }

  @Test
  public void aFinishingActivityGoesOnWithoutAskingOrLooping() {
    Host.answered.clear();
    Host host = start(Host.class).get();
    host.finish();

    host.prompt.askOnce("sync", args("s"));

    assertEquals(List.of("sync:s"), Host.answered);
  }

  @Test
  public void theQuestionAndItsActionSurviveARotatedScreen() {
    Host.answered.clear();
    ActivityController<Host> controller = start(Host.class);
    controller.get().prompt.askOnce("sync", args("s"));
    ShadowLooper.idleMainLooper();

    controller.recreate();
    // Not answered yet: the explanation is there again, and nothing ran
    assertTrue(Host.answered.isEmpty());
    assertTrue(MediaLocationPrompt.isToBeAsked(app));
    shownDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
    ShadowLooper.idleMainLooper();

    assertEquals(List.of("sync:s"), Host.answered);
  }

  @Test
  public void theAnswerOfAndroidsQuestionReachesTheNewActivity() {
    Host.answered.clear();
    ActivityController<Host> controller = start(Host.class);
    controller.get().prompt.askOnce("sync", args("s"));
    shownDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();
    int requestCode = shadowOf(controller.get()).getLastRequestedPermission().requestCode;

    controller.recreate(); // rotated while Android asks
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);
    controller
        .get()
        .onRequestPermissionsResult(
            requestCode,
            new String[] {Manifest.permission.ACCESS_MEDIA_LOCATION},
            new int[] {PackageManager.PERMISSION_GRANTED});
    ShadowLooper.idleMainLooper();

    assertEquals(List.of("sync:s"), Host.answered);
    assertFalse(MediaLocationPrompt.isToBeAsked(app));
  }

  /** An activity that asks while it is created, as the start screen and the share do. */
  public static class AskingHost extends Host {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
      super.onCreate(savedInstanceState);
      prompt.askOnce("start", args("s"));
    }
  }

  private static long openDialogs() {
    ShadowLooper.idleMainLooper();
    // a dialog of a destroyed activity is gone with its window on a device
    return ShadowDialog.getShownDialogs().stream()
        .filter(d -> d.isShowing() && !activityOf(d.getContext()).isDestroyed())
        .count();
  }

  private static android.app.Activity activityOf(Context c) {
    while (!(c instanceof android.app.Activity)) {
      c = ((android.content.ContextWrapper) c).getBaseContext();
    }
    return (android.app.Activity) c;
  }

  @Test
  public void anActivityAskingWhileCreatedAsksOnceAfterANewInstance() {
    Host.answered.clear();
    ActivityController<AskingHost> controller = start(AskingHost.class);
    assertEquals(1, openDialogs());

    controller.recreate();

    assertEquals(1, openDialogs());
    shownDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
    ShadowLooper.idleMainLooper();
    assertEquals(List.of("start:s"), Host.answered);
    assertEquals(0, openDialogs());
  }

  @Test
  public void theAnswerAfterANewInstanceOfAnAskingActivityRunsTheActionOnce() {
    Host.answered.clear();
    ActivityController<AskingHost> controller = start(AskingHost.class);
    shownDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();
    int requestCode = shadowOf(controller.get()).getLastRequestedPermission().requestCode;

    controller.recreate();
    assertEquals(0, openDialogs());
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);
    controller
        .get()
        .onRequestPermissionsResult(
            requestCode,
            new String[] {Manifest.permission.ACCESS_MEDIA_LOCATION},
            new int[] {PackageManager.PERMISSION_GRANTED});
    ShadowLooper.idleMainLooper();

    assertEquals(List.of("start:s"), Host.answered);
  }

  @Test
  public void askedAgainWhenAndroidTookThePermissionBack() {
    app.getSharedPreferences("media_location", Context.MODE_PRIVATE)
        .edit()
        .putBoolean(MediaLocationPrompt.KEY_ANSWERED, true)
        .putBoolean(MediaLocationPrompt.KEY_GRANTED, true)
        .commit();

    assertTrue(MediaLocationPrompt.isToBeAsked(app));
  }

  @Test
  public void onlyPhotosAndVideosNeedIt() {
    android.net.Uri pdf = android.net.Uri.parse("content://docs/document/a.pdf");
    android.net.Uri jpg = android.net.Uri.parse("content://docs/document/IMG_1.jpg");
    android.net.Uri shared = android.net.Uri.parse("content://media/external/images/media/7");
    android.net.Uri otherProfile = android.net.Uri.parse("content://10@media/external/images/media/7");

    assertFalse(MediaLocationPrompt.anyPhotoOrVideo(app, List.of(pdf)));
    assertTrue(MediaLocationPrompt.anyPhotoOrVideo(app, List.of(pdf, jpg)));
    // a media store URI another app shares is read with its location anyway
    assertFalse(MediaLocationPrompt.anyPhotoOrVideo(app, List.of(shared, otherProfile)));
  }

  /** An activity that is not ready for the question taken over from before, until it says so. */
  public static class HoldingHost extends Host {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
      super.onCreate(savedInstanceState);
      prompt.hold();
    }
  }

  @Test
  public void aHeldQuestionWaitsUntilTheActivityIsReady() {
    Host.answered.clear();
    ActivityController<HoldingHost> controller = start(HoldingHost.class);
    controller.get().prompt.release(); // ready at first
    controller.get().prompt.askOnce("sync", args("s"));
    assertEquals(1, openDialogs());

    controller.recreate(); // e.g. after the process was gone: locked, no connection yet
    assertEquals(0, openDialogs());
    assertTrue(Host.answered.isEmpty());

    controller.get().prompt.release();
    assertEquals(1, openDialogs());
    shownDialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick();
    ShadowLooper.idleMainLooper();
    assertEquals(List.of("sync:s"), Host.answered);
  }

  @Test
  public void anAnswerWhileHeldRunsTheActionOnlyWhenReleased() {
    Host.answered.clear();
    ActivityController<HoldingHost> controller = start(HoldingHost.class);
    controller.get().prompt.release();
    controller.get().prompt.askOnce("sync", args("s"));
    shownDialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick();
    ShadowLooper.idleMainLooper();
    int requestCode = shadowOf(controller.get()).getLastRequestedPermission().requestCode;

    controller.recreate();
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);
    controller
        .get()
        .onRequestPermissionsResult(
            requestCode,
            new String[] {Manifest.permission.ACCESS_MEDIA_LOCATION},
            new int[] {PackageManager.PERMISSION_GRANTED});
    ShadowLooper.idleMainLooper();
    assertTrue(Host.answered.isEmpty());

    controller.get().prompt.release();
    assertEquals(List.of("sync:s"), Host.answered);
  }
}
