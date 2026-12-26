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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * A thumbnail used to cost the transfer of the whole photo. A camera's JPEG carries a small preview
 * at its beginning; with it, only the beginning is read.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ThumbnailPreviewTest {

  private static final byte[] PREVIEW = {
    (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xDB, 0, 4, 1, 2, (byte) 0xFF, (byte) 0xD9
  };

  @Test
  public void thePreviewIsFoundInTheBeginningOfAPhoto_thoughTheRestIsMissing() throws Exception {
    byte[] head = photoHead(true);

    assertArrayEquals(PREVIEW, ThumbnailManager.embeddedPreview(head));
  }

  @Test
  public void aPhotoWithoutPreview_hasNone() throws Exception {
    assertNull(ThumbnailManager.embeddedPreview(photoHead(false)));
    assertNull(ThumbnailManager.embeddedPreview(new byte[] {1, 2, 3}));
  }

  /** Android cannot decode TIFF: such a file was transferred whole for nothing. */
  @Test
  public void tiffFilesGetNoThumbnail() {
    assertFalse(ThumbnailManager.isThumbnailSupported("scan.tif"));
    assertFalse(ThumbnailManager.isThumbnailSupported("scan.TIFF"));
    assertTrue(ThumbnailManager.isThumbnailSupported("photo.jpg"));
    assertTrue(ThumbnailManager.isThumbnailSupported("doc.pdf"));
  }

  /**
   * The first bytes of a JPEG as a camera writes it: EXIF data with the orientation and, if asked
   * for, a preview; then the start of the picture data, cut off as after a partial read.
   */
  private static byte[] photoHead(boolean withPreview) throws Exception {
    ByteArrayOutputStream tiff = new ByteArrayOutputStream();
    tiff.write(new byte[] {'M', 'M', 0, 42, 0, 0, 0, 8});
    // IFD0 at 8: one entry (orientation = 6), then the offset of IFD1
    tiff.write(new byte[] {0, 1});
    tiff.write(new byte[] {0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6, 0, 0});
    tiff.write(withPreview ? new byte[] {0, 0, 0, 26} : new byte[] {0, 0, 0, 0});
    if (withPreview) {
      // IFD1 at 26: where the preview is (56) and how long
      tiff.write(new byte[] {0, 2});
      tiff.write(new byte[] {0x02, 0x01, 0, 4, 0, 0, 0, 1, 0, 0, 0, 56});
      tiff.write(new byte[] {0x02, 0x02, 0, 4, 0, 0, 0, 1, 0, 0, 0, (byte) PREVIEW.length});
      tiff.write(new byte[] {0, 0, 0, 0});
      tiff.write(PREVIEW);
    }
    byte[] exif = tiff.toByteArray();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1});
    int length = 2 + 6 + exif.length;
    out.write(new byte[] {(byte) (length >> 8), (byte) length});
    out.write(new byte[] {'E', 'x', 'i', 'f', 0, 0});
    out.write(exif);
    // A table that claims 4000 bytes, of which 20 are there
    out.write(new byte[] {(byte) 0xFF, (byte) 0xDB, 0x0F, (byte) 0xA0});
    out.write(new byte[20]);
    return out.toByteArray();
  }
}
