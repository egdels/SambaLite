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

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Where this installation of the app came from. The same build is published on Google Play, on
 * F-Droid and as an APK on GitHub; only an installation from Google Play can be rated there, all
 * others are asked for a star on GitHub instead.
 */
public enum InstallSource {
  /** Installed by the Google Play Store. */
  GOOGLE_PLAY("Google Play"),
  /** Installed by an F-Droid client. */
  FDROID("F-Droid"),
  /** Sideloaded, installed by another store or unknown. */
  OTHER(null);

  private static final String PLAY_STORE_PACKAGE = "com.android.vending";
  private static final String FDROID_PACKAGE_PREFIX = "org.fdroid.";

  @Nullable private final String displayName;

  InstallSource(@Nullable String displayName) {
    this.displayName = displayName;
  }

  /** Returns the name of the store, or null if the source is not a known store. */
  @Nullable
  public String getDisplayName() {
    return displayName;
  }

  /** Maps the package name of the installer to a source. */
  @NonNull
  public static InstallSource fromInstaller(@Nullable String installerPackage) {
    if (installerPackage == null) return OTHER;
    if (PLAY_STORE_PACKAGE.equals(installerPackage)) return GOOGLE_PLAY;
    if (installerPackage.startsWith(FDROID_PACKAGE_PREFIX)) return FDROID;
    return OTHER;
  }

  /** Detects the source of this installation. */
  @NonNull
  @SuppressWarnings("deprecation")
  public static InstallSource detect(@NonNull Context context) {
    PackageManager packageManager = context.getPackageManager();
    String packageName = context.getPackageName();
    try {
      String installer;
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        installer = packageManager.getInstallSourceInfo(packageName).getInstallingPackageName();
      } else {
        installer = packageManager.getInstallerPackageName(packageName);
      }
      return fromInstaller(installer);
    } catch (PackageManager.NameNotFoundException | RuntimeException e) {
      return OTHER;
    }
  }
}
