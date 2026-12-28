/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.transfer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.transfer.db.PendingTransfer;
import de.schliweb.sambalite.transfer.db.PendingTransferDao;
import de.schliweb.sambalite.transfer.db.TransferDatabase;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * A folder download reuses a local file that is already there. Until the download starts writing
 * to it, that file is the user's own copy: cancelling or removing the queued download must not
 * delete it.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class DownloadKeepTargetTest {

  private static final String AUTHORITY = "de.schliweb.sambalite.test.documents";
  private static final Uri OLD_COPY =
      Uri.parse("content://" + AUTHORITY + "/document/primary%3ADocs%2Freport.pdf");

  /** Knows the size of each document and records which ones were deleted. */
  public static class FakeDocuments extends ContentProvider {
    final Map<Uri, Long> sizes = new HashMap<>();
    final List<Uri> deleted = new ArrayList<>();

    @Override
    public boolean onCreate() {
      return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String sel, String[] args, String sort) {
      MatrixCursor cursor = new MatrixCursor(new String[] {OpenableColumns.SIZE});
      Long size = sizes.get(uri);
      if (size != null) cursor.addRow(new Object[] {size});
      return cursor;
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
      if ("android:deleteDocument".equals(method) && extras != null) {
        Uri uri = androidx.core.os.BundleCompat.getParcelable(extras, "uri", Uri.class);
        sizes.remove(uri);
        deleted.add(uri);
      }
      return new Bundle();
    }

    @Override
    public String getType(Uri uri) {
      return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
      return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
      return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
      return 0;
    }
  }

  private Context context;
  private FakeDocuments documents;
  private TransferDatabase db;
  private PendingTransferDao dao;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    documents = Robolectric.setupContentProvider(FakeDocuments.class, AUTHORITY);
    documents.sizes.put(OLD_COPY, 100L); // the user's older copy, the server has 500 bytes
    db =
        Room.inMemoryDatabaseBuilder(context, TransferDatabase.class)
            .allowMainThreadQueries()
            .build();
    dao = db.pendingTransferDao();
  }

  @After
  public void tearDown() {
    db.close();
  }

  @Test
  public void cancellingAQueuedDownload_keepsTheLocalFileThatWasAlreadyThere() {
    long id = dao.insert(download(true));

    UploadSourceGrants.cancelAndRelease(context, dao, List.of(id), 1L);

    assertTrue(documents.deleted.isEmpty());
    assertEquals(Long.valueOf(100L), documents.sizes.get(OLD_COPY));
  }

  @Test
  public void removingAQueuedDownload_keepsTheLocalFileThatWasAlreadyThere() {
    long id = dao.insert(download(true));

    UploadSourceGrants.deleteAndRelease(context, dao, List.of(id));

    assertTrue(documents.deleted.isEmpty());
  }

  @Test
  public void cancellingADownload_deletesTheTargetItCreatedOrStartedToOverwrite() {
    long id = dao.insert(download(false));

    UploadSourceGrants.cancelAndRelease(context, dao, List.of(id), 1L);

    assertEquals(List.of(OLD_COPY), documents.deleted);
  }

  @Test
  public void clearKeepTarget_marksTheTargetAsWrittenTo() {
    long id = dao.insert(download(true));
    assertTrue(dao.getUnfinishedDownloadsByIds(List.of(id)).get(0).keepTarget);

    dao.clearKeepTarget(id);

    assertFalse(dao.getUnfinishedDownloadsByIds(List.of(id)).get(0).keepTarget);
  }

  private static PendingTransfer download(boolean keepTarget) {
    PendingTransfer t = new PendingTransfer();
    t.transferType = "DOWNLOAD";
    t.localUri = OLD_COPY.toString();
    t.remotePath = "Docs/report.pdf";
    t.connectionId = "conn-1";
    t.displayName = "report.pdf";
    t.fileSize = 500L;
    t.status = "PENDING";
    t.keepTarget = keepTarget;
    return t;
  }
}
