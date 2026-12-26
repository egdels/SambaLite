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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.net.Uri;
import de.schliweb.sambalite.ui.controllers.FileOperationsControllerNames;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** What another app shares to SambaLite is untrusted: the URI and the file name it reports. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SharedItemSafetyTest {

  private static final String PKG = "de.schliweb.sambalite";

  @Test
  public void contentOfOtherApps_isAccepted() {
    assertTrue(shareable("content://media/external/images/media/42"));
    assertTrue(shareable("content://com.android.providers.downloads.documents/document/7"));
  }

  @Test
  public void filePaths_areRejected() {
    assertFalse(shareable("file:///data/user/0/de.schliweb.sambalite/shared_prefs/x.xml"));
    assertFalse(shareable("file:///sdcard/Download/a.pdf"));
    assertFalse(shareable("/data/data/de.schliweb.sambalite/databases/sambalite_sync.db"));
  }

  @Test
  public void sambaLitesOwnProviders_areRejected() {
    assertFalse(shareable("content://de.schliweb.sambalite.fileprovider/open_files/a/b.pdf"));
    assertFalse(shareable("content://0@de.schliweb.sambalite.fileprovider/open_files/a/b.pdf"));
    assertFalse(shareable("content://de.schliweb.sambalite/x"));
    assertTrue("another app with a similar name", shareable("content://de.schliweb.sambalite2/x"));
  }

  @Test
  public void fileNames_areReducedToTheirLastSegment() {
    assertEquals("b.txt", FileOperationsControllerNames.plain("a/b.txt"));
    assertEquals("evil.bat", FileOperationsControllerNames.plain("../x/evil.bat"));
    assertEquals("evil.bat", FileOperationsControllerNames.plain("..\\x\\evil.bat"));
    assertEquals("photo.jpg", FileOperationsControllerNames.plain("photo.jpg"));
    assertNull(FileOperationsControllerNames.plain(".."));
    assertNull(FileOperationsControllerNames.plain("dir/"));
    assertNull(FileOperationsControllerNames.plain(null));
  }

  private static boolean shareable(String uri) {
    return ShareReceiverActivity.isShareableUri(Uri.parse(uri), PKG);
  }
}
