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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import androidx.annotation.NonNull;
import androidx.test.core.app.ApplicationProvider;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests that photos are read with their location when the app may read it (#55). */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MediaLocationTest {

  private static final String DOCS = "de.schliweb.sambalite.test.mediadocs";
  private static final Uri DOCUMENT =
      Uri.parse("content://" + DOCS + "/tree/primary%3ADCIM/document/primary%3ADCIM%2Fa.jpg");
  private static final Uri MEDIA = Uri.parse("content://media/external/images/media/7");

  private Application app;

  /** Serves "original" for a URI asking for the original, else "redacted"; records the URIs. */
  public static class FakeProvider extends ContentProvider {
    static final List<Uri> opened = new ArrayList<>();
    static boolean refuseOriginal;

    @Override
    public boolean onCreate() {
      return true;
    }

    @Override
    public ParcelFileDescriptor openFile(@NonNull Uri uri, @NonNull String mode)
        throws FileNotFoundException {
      opened.add(uri);
      boolean original = "1".equals(uri.getQueryParameter("requireOriginal"));
      if (original && refuseOriginal) throw new SecurityException("no access to the original");
      try {
        File f = File.createTempFile("media", ".jpg");
        try (FileOutputStream out = new FileOutputStream(f)) {
          out.write((original ? "original" : "redacted").getBytes(StandardCharsets.US_ASCII));
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
      } catch (IOException e) {
        throw new FileNotFoundException(e.getMessage());
      }
    }

    @Override
    public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
      return null;
    }

    @Override
    public String getType(@NonNull Uri uri) {
      return "image/jpeg";
    }

    @Override
    public Uri insert(@NonNull Uri uri, ContentValues values) {
      return null;
    }

    @Override
    public int delete(@NonNull Uri uri, String s, String[] a) {
      return 0;
    }

    @Override
    public int update(@NonNull Uri uri, ContentValues v, String s, String[] a) {
      return 0;
    }
  }

  @Before
  public void setUp() {
    app = ApplicationProvider.getApplicationContext();
    Robolectric.buildContentProvider(FakeProvider.class).create(DOCS);
    Robolectric.buildContentProvider(FakeProvider.class).create(MediaStore.AUTHORITY);
    FakeProvider.opened.clear();
    FakeProvider.refuseOriginal = false;
  }

  private String read(Uri uri) throws IOException {
    try (InputStream in = MediaLocation.open(app, uri)) {
      return new String(in.readAllBytes(), StandardCharsets.US_ASCII);
    }
  }

  @Test
  public void withoutThePermissionTheFileIsReadAsBefore() throws IOException {
    assertFalse(MediaLocation.isGranted(app));

    assertEquals("redacted", read(MEDIA));
    assertEquals(List.of(MEDIA), FakeProvider.opened);
  }

  @Test
  public void aMediaStoreUriIsAskedForTheOriginal() throws IOException {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);
    assertTrue(MediaLocation.isGranted(app));

    assertEquals("original", read(MEDIA));
    assertEquals(List.of(MediaStore.setRequireOriginal(MEDIA)), FakeProvider.opened);
  }

  /** For a document of a picked folder the permission is all it takes (checked on Android 17). */
  @Test
  public void aDocumentIsReadAsItIs() throws IOException {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);

    read(DOCUMENT);

    assertEquals(List.of(DOCUMENT), FakeProvider.opened);
  }

  @Test
  public void anOriginalThatCannotBeReadIsReadAsBefore() throws IOException {
    shadowOf(app).grantPermissions(Manifest.permission.ACCESS_MEDIA_LOCATION);
    FakeProvider.refuseOriginal = true;

    assertEquals("redacted", read(MEDIA));
  }
}
