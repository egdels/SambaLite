/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.transfer.db;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** The queue of version 2 survives the update to version 3, which adds {@code keep_target}. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class TransferDatabaseMigrationTest {

  private static final String NAME = "migration_test_transfers.db";

  private Context context;
  private TransferDatabase db;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    context.deleteDatabase(NAME);
  }

  @After
  public void tearDown() {
    if (db != null) db.close();
    context.deleteDatabase(NAME);
  }

  @Test
  public void migrate2To3_keepsQueuedTransfers() {
    try (SQLiteDatabase v2 =
        SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath(NAME), null)) {
      v2.execSQL(
          "CREATE TABLE IF NOT EXISTS `pending_transfer` (`id` INTEGER PRIMARY KEY AUTOINCREMENT"
              + " NOT NULL, `transfer_type` TEXT NOT NULL, `local_uri` TEXT NOT NULL,"
              + " `remote_path` TEXT NOT NULL, `connection_id` TEXT NOT NULL, `display_name` TEXT"
              + " NOT NULL, `mime_type` TEXT NOT NULL, `file_size` INTEGER NOT NULL,"
              + " `bytes_transferred` INTEGER NOT NULL, `status` TEXT NOT NULL, `retry_count`"
              + " INTEGER NOT NULL, `max_retries` INTEGER NOT NULL, `last_error` TEXT,"
              + " `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `batch_id` TEXT"
              + " NOT NULL, `sort_order` INTEGER NOT NULL)");
      v2.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_pending_transfer_status` ON `pending_transfer`"
              + " (`status`)");
      v2.execSQL(
          "CREATE INDEX IF NOT EXISTS `index_pending_transfer_connection_id_status` ON"
              + " `pending_transfer` (`connection_id`, `status`)");
      v2.execSQL(
          "INSERT INTO pending_transfer (transfer_type, local_uri, remote_path, connection_id,"
              + " display_name, mime_type, file_size, bytes_transferred, status, retry_count,"
              + " max_retries, created_at, updated_at, batch_id, sort_order) VALUES ('DOWNLOAD',"
              + " 'content://x/doc', 'a/b.pdf', 'conn-1', 'b.pdf', 'application/pdf', 500, 0,"
              + " 'PENDING', 0, 3, 1, 1, 'batch', 0)");
      v2.setVersion(2);
    }

    // No destructive fallback here: a schema that does not match fails the test.
    db =
        Room.databaseBuilder(context, TransferDatabase.class, NAME)
            .addMigrations(TransferDatabase.MIGRATION_2_3)
            .allowMainThreadQueries()
            .build();

    List<PendingTransfer> queued = db.pendingTransferDao().getUnfinishedDownloadsByIds(List.of(1L));
    assertEquals(1, queued.size());
    assertEquals("b.pdf", queued.get(0).displayName);
    assertFalse(queued.get(0).keepTarget);
  }
}
