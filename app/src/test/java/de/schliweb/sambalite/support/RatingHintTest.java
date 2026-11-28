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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.pm.PackageInfo;
import androidx.test.core.app.ApplicationProvider;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

/** Tests for the rule that decides when the app asks for a rating. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class RatingHintTest {

  private static final long NOW = 1_800_000_000_000L;
  private static final long OLD_ENOUGH = NOW - RatingHint.REQUIRED_AGE_MILLIS;

  private Context context;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    context
        .getSharedPreferences("de.schliweb.sambalite.support", Context.MODE_PRIVATE)
        .edit()
        .clear()
        .commit();
  }

  @Test
  public void due_afterEnoughSuccessesAndTime() {
    assertTrue(
        RatingHint.isDue(
            InstallSource.GOOGLE_PLAY, OLD_ENOUGH, NOW, RatingHint.REQUIRED_SUCCESSES, false));
  }

  @Test
  public void notDue_outsideOfGooglePlay() {
    assertFalse(
        RatingHint.isDue(
            InstallSource.FDROID, OLD_ENOUGH, NOW, RatingHint.REQUIRED_SUCCESSES, false));
    assertFalse(
        RatingHint.isDue(
            InstallSource.OTHER, OLD_ENOUGH, NOW, RatingHint.REQUIRED_SUCCESSES, false));
  }

  @Test
  public void notDue_withTooFewSuccesses() {
    assertFalse(
        RatingHint.isDue(
            InstallSource.GOOGLE_PLAY,
            OLD_ENOUGH,
            NOW,
            RatingHint.REQUIRED_SUCCESSES - 1,
            false));
  }

  @Test
  public void notDue_inTheFirstDays() {
    assertFalse(
        RatingHint.isDue(
            InstallSource.GOOGLE_PLAY,
            OLD_ENOUGH + 1,
            NOW,
            RatingHint.REQUIRED_SUCCESSES,
            false));
  }

  @Test
  public void notDue_withUnknownInstallTime() {
    assertFalse(
        RatingHint.isDue(
            InstallSource.GOOGLE_PLAY, 0, NOW, RatingHint.REQUIRED_SUCCESSES, false));
  }

  @Test
  public void notDue_onceAnswered() {
    assertFalse(
        RatingHint.isDue(
            InstallSource.GOOGLE_PLAY, OLD_ENOUGH, NOW, RatingHint.REQUIRED_SUCCESSES, true));
  }

  @Test
  public void recordedSuccesses_makeTheHintDue_untilItIsAnswered() {
    installedAt(System.currentTimeMillis() - RatingHint.REQUIRED_AGE_MILLIS - 1);

    for (int i = 0; i < RatingHint.REQUIRED_SUCCESSES - 1; i++) {
      RatingHint.recordSuccess(context);
    }
    assertFalse(RatingHint.shouldShow(context, InstallSource.GOOGLE_PLAY));

    RatingHint.recordSuccess(context);
    assertTrue(RatingHint.shouldShow(context, InstallSource.GOOGLE_PLAY));
    assertFalse(RatingHint.shouldShow(context, InstallSource.FDROID));

    RatingHint.markAnswered(context);
    assertFalse(RatingHint.shouldShow(context, InstallSource.GOOGLE_PLAY));
  }

  @Test
  public void freshInstallation_doesNotShowTheHint() {
    installedAt(System.currentTimeMillis());
    for (int i = 0; i < RatingHint.REQUIRED_SUCCESSES; i++) {
      RatingHint.recordSuccess(context);
    }
    assertFalse(RatingHint.shouldShow(context, InstallSource.GOOGLE_PLAY));
  }

  private void installedAt(long time) {
    PackageInfo info = new PackageInfo();
    info.packageName = context.getPackageName();
    info.firstInstallTime = time;
    Shadows.shadowOf(context.getPackageManager()).installPackage(info);
  }
}
