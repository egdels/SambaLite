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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.R;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

/** Tests that the support sheet offers what the store of the installation allows. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SupportSheetTest {

  private Context context;
  private int chosen;

  @Before
  public void setUp() {
    context =
        new ContextThemeWrapper(
            ApplicationProvider.<Context>getApplicationContext(), R.style.Theme_SambaLite);
    chosen = 0;
  }

  private View sheet(InstallSource source) {
    return SupportSheet.createContent(context, source, () -> chosen++);
  }

  @Test
  public void googlePlay_offersRating() {
    View sheet = sheet(InstallSource.GOOGLE_PLAY);

    assertNotNull(sheet.findViewById(R.id.support_row_rate));
    assertNotNull(sheet.findViewById(R.id.support_row_website));
    assertNotNull(sheet.findViewById(R.id.support_row_source));
    assertNotNull(sheet.findViewById(R.id.support_row_issue));
    assertNull(sheet.findViewById(R.id.support_row_star));
  }

  @Test
  public void fdroidAndSideloaded_offerAStarOnGitHubInsteadOfRating() {
    for (InstallSource source : new InstallSource[] {InstallSource.FDROID, InstallSource.OTHER}) {
      View sheet = sheet(source);

      assertNotNull(sheet.findViewById(R.id.support_row_star));
      assertNotNull(sheet.findViewById(R.id.support_row_website));
      assertNotNull(sheet.findViewById(R.id.support_row_issue));
      assertNull(sheet.findViewById(R.id.support_row_rate));
    }
  }

  @Test
  public void noInstallation_isOfferedLinksToDonations() {
    for (InstallSource source : InstallSource.values()) {
      assertFalse(textOf(sheet(source)).matches("(?is).*(ko-fi|paypal|donat).*"));
    }
  }

  @Test
  public void versionLine_namesTheStore() {
    TextView play = sheet(InstallSource.GOOGLE_PLAY).findViewById(R.id.support_version);
    TextView other = sheet(InstallSource.OTHER).findViewById(R.id.support_version);

    assertTrue(play.getText().toString().contains("Google Play"));
    assertTrue(other.getText().toString().startsWith("Version"));
  }

  @Test
  public void starRow_opensTheRepositoryAndClosesTheSheet() {
    sheet(InstallSource.FDROID).findViewById(R.id.support_row_star).performClick();

    Intent started =
        Shadows.shadowOf(ApplicationProvider.<android.app.Application>getApplicationContext())
            .getNextStartedActivity();
    assertNotNull(started);
    assertEquals(Intent.ACTION_VIEW, started.getAction());
    assertEquals(SupportLinks.SOURCE_CODE, started.getDataString());
    assertEquals(1, chosen);
  }

  @Test
  public void ratingRow_opensGooglePlayAndAnswersTheHint() {
    sheet(InstallSource.GOOGLE_PLAY).findViewById(R.id.support_row_rate).performClick();

    Intent started =
        Shadows.shadowOf(ApplicationProvider.<android.app.Application>getApplicationContext())
            .getNextStartedActivity();
    assertNotNull(started);
    assertEquals(
        "market://details?id=" + context.getPackageName(), started.getDataString());
    assertEquals("com.android.vending", started.getPackage());
    assertEquals(1, chosen);
  }

  private static String textOf(View view) {
    StringBuilder text = new StringBuilder();
    if (view instanceof TextView) {
      text.append(((TextView) view).getText()).append('\n');
    }
    if (view instanceof ViewGroup) {
      ViewGroup group = (ViewGroup) view;
      for (int i = 0; i < group.getChildCount(); i++) {
        text.append(textOf(group.getChildAt(i)));
      }
    }
    return text.toString();
  }
}
