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

import android.content.Context;
import androidx.room.Room;
import androidx.test.core.app.ApplicationProvider;
import androidx.work.testing.TestWorkerBuilder;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.transfer.db.PendingTransfer;
import de.schliweb.sambalite.transfer.db.PendingTransferDao;
import de.schliweb.sambalite.transfer.db.TransferDatabase;
import java.net.ServerSocket;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * The user leaves the WiFi with files waiting in the queue. Every run that cannot reach the server
 * used up one of the three attempts of each waiting file, so that within minutes the whole queue
 * had failed for good. Files that were not tried keep their attempts.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class TransferQueueServerUnreachableTest {

  private TransferDatabase db;
  private PendingTransferDao dao;
  private TransferWorker worker;

  @Before
  public void setUp() {
    Context context = ApplicationProvider.getApplicationContext();
    db =
        Room.inMemoryDatabaseBuilder(context, TransferDatabase.class)
            .allowMainThreadQueries()
            .build();
    dao = db.pendingTransferDao();
    worker =
        TestWorkerBuilder.from(context, TransferWorker.class, Executors.newSingleThreadExecutor())
            .build();
  }

  @After
  public void tearDown() {
    db.close();
  }

  @Test
  public void waitingFilesKeepTheirAttempts_whenTheServerCannotBeReached() throws Exception {
    for (int i = 0; i < 3; i++) {
      PendingTransfer t = new PendingTransfer();
      t.transferType = "UPLOAD";
      t.remotePath = "Uploads/" + i + ".jpg";
      t.localUri = "content://media/external/images/media/" + i;
      t.status = "PENDING";
      t.maxRetries = 3;
      t.connectionId = "c1";
      t.displayName = i + ".jpg";
      t.createdAt = System.currentTimeMillis();
      t.updatedAt = t.createdAt;
      dao.insert(t);
    }
    SmbConnection nobodyThere = new SmbConnection();
    nobodyThere.setId("c1");
    nobodyThere.setName("NAS");
    nobodyThere.setServer("127.0.0.1");
    nobodyThere.setPort(closedPort());
    nobodyThere.setShare("share");
    nobodyThere.setUsername("user");
    nobodyThere.setPassword("pw");

    // More runs than a file has attempts
    for (int run = 0; run < 4; run++) {
      assertFalse(worker.processConnectionBatch(dao, nobodyThere));
    }

    List<PendingTransfer> waiting = dao.getPendingForConnection("c1");
    assertEquals(3, waiting.size());
    for (PendingTransfer t : waiting) {
      assertEquals("PENDING", t.status);
      assertEquals(0, t.retryCount);
      assertTrue(t.lastError, t.lastError.startsWith("Connection error"));
    }
  }

  @Test
  public void anAnswerFromTheServer_isNotTakenForAnUnreachableServer() {
    assertTrue(TransferWorker.isServerUnreachable(new java.net.ConnectException("refused")));
    assertTrue(
        TransferWorker.isServerUnreachable(
            new RuntimeException(new java.net.SocketTimeoutException("timeout"))));
    assertFalse(TransferWorker.isServerUnreachable(new IllegalStateException("logon failure")));
    assertFalse(TransferWorker.isServerUnreachable(null));
  }

  private static int closedPort() throws Exception {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }
}
