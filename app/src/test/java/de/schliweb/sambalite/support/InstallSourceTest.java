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

import org.junit.Test;

/** Tests for the mapping of the installer to the source of the installation. */
public class InstallSourceTest {

  @Test
  public void playStore_isGooglePlay() {
    assertEquals(InstallSource.GOOGLE_PLAY, InstallSource.fromInstaller("com.android.vending"));
  }

  @Test
  public void fdroidClients_areFdroid() {
    assertEquals(InstallSource.FDROID, InstallSource.fromInstaller("org.fdroid.fdroid"));
    assertEquals(InstallSource.FDROID, InstallSource.fromInstaller("org.fdroid.basic"));
    assertEquals(
        InstallSource.FDROID, InstallSource.fromInstaller("org.fdroid.fdroid.privileged"));
  }

  @Test
  public void sideloadedOrUnknown_isOther() {
    assertEquals(InstallSource.OTHER, InstallSource.fromInstaller(null));
    assertEquals(
        InstallSource.OTHER, InstallSource.fromInstaller("com.google.android.packageinstaller"));
  }
}
