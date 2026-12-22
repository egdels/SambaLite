/*
 * Copyright 2026 Christian Kierdorf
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

import org.junit.Test;

/** Tests the recognition of trashed and pending media store files (#56). */
public class MediaStoreFilesTest {

  @Test
  public void trashedAndPendingNamesAreRecognized() {
    assertTrue(MediaStoreFiles.isTrashedOrPending(".trashed-1767225600-IMG_0001.jpg"));
    assertTrue(MediaStoreFiles.isTrashedOrPending(".pending-1767225600-VID_0002.mp4"));
  }

  @Test
  public void ordinaryAndSimilarNamesAreKept() {
    assertFalse(MediaStoreFiles.isTrashedOrPending("IMG_0001.jpg"));
    assertFalse(MediaStoreFiles.isTrashedOrPending(".nomedia"));
    assertFalse(MediaStoreFiles.isTrashedOrPending(".trashed-IMG_0001.jpg"));
    assertFalse(MediaStoreFiles.isTrashedOrPending("trashed-1767225600-IMG_0001.jpg"));
    assertFalse(MediaStoreFiles.isTrashedOrPending(".trashed-1767225600-"));
    assertFalse(MediaStoreFiles.isTrashedOrPending(null));
  }

  @Test
  public void theFileSystemNameInTheDocumentIdCountsWhenTheDisplayNameHidesIt() {
    assertTrue(
        MediaStoreFiles.isTrashedOrPending(
            "IMG_0001.jpg", "primary:DCIM/Camera/.trashed-1767225600-IMG_0001.jpg"));
    assertTrue(
        MediaStoreFiles.isTrashedOrPending(
            "IMG_0001.jpg", "primary:.trashed-1767225600-IMG_0001.jpg"));
    assertFalse(MediaStoreFiles.isTrashedOrPending("IMG_0001.jpg", "primary:DCIM/Camera/IMG_0001.jpg"));
    assertFalse(MediaStoreFiles.isTrashedOrPending("IMG_0001.jpg", "msf:1234"));
    assertFalse(MediaStoreFiles.isTrashedOrPending("IMG_0001.jpg", null));
  }

  @Test
  public void theOriginalNameOfATrashedPhoto() {
    org.junit.Assert.assertEquals(
        "IMG_0001.jpg", MediaStoreFiles.originalName(".trashed-1767225600-IMG_0001.jpg"));
    org.junit.Assert.assertEquals(
        "a-b.jpg", MediaStoreFiles.originalName(".pending-1-a-b.jpg"));
    org.junit.Assert.assertEquals("IMG_0001.jpg", MediaStoreFiles.originalName("IMG_0001.jpg"));
  }
}
