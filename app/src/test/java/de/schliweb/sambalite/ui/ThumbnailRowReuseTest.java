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
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Looper;
import android.widget.ImageView;
import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.repository.SmbRepository;
import java.io.ByteArrayOutputStream;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * A list reuses its rows. A thumbnail that arrives after its row shows something else must not land
 * there, and a row that shows the same file again must not miss it.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ThumbnailRowReuseTest {

  private static final int ICON = android.R.drawable.ic_menu_gallery;

  private Context context;
  private SmbRepository repository;
  private ThumbnailManager manager;
  private CountDownLatch serverAnswers;
  private CountDownLatch asked;

  @Before
  public void setUp() throws Exception {
    context = ApplicationProvider.getApplicationContext();
    repository = mock(SmbRepository.class);
    serverAnswers = new CountDownLatch(1);
    asked = new CountDownLatch(1);
    byte[] picture = picture();
    when(repository.readFileBytes(any(), eq("Photos/slow.png"), anyLong()))
        .thenAnswer(
            call -> {
              asked.countDown();
              serverAnswers.await(10, TimeUnit.SECONDS);
              return picture;
            });
    manager = new ThumbnailManager(context, repository);
    manager.clearAllCaches();
    SmbConnection connection = new SmbConnection();
    connection.setId("conn1");
    manager.setConnection(connection);
  }

  @After
  public void tearDown() {
    serverAnswers.countDown();
    manager.shutdown();
    manager.clearAllCaches();
  }

  @Test
  public void aThumbnailThatArrivesLate_doesNotReplaceTheIconOfAFolder() throws Exception {
    Row row = new Row(context);
    manager.loadThumbnail("Photos/slow.png", 100, 1L, row, ICON);
    assertTrue(asked.await(10, TimeUnit.SECONDS));

    // The list scrolls: the row now shows a folder
    ThumbnailManager.release(row);
    row.setImageResource(ICON);
    serverAnswers.countDown();
    waitForTheManager();

    assertEquals(0, row.thumbnails);
  }

  @Test
  public void aSecondRowThatShowsTheSameFileMeanwhile_getsTheThumbnailToo() throws Exception {
    Row first = new Row(context);
    Row second = new Row(context);
    manager.loadThumbnail("Photos/slow.png", 100, 1L, first, ICON);
    assertTrue(asked.await(10, TimeUnit.SECONDS));

    // The list is bound again while the picture is on its way: another row shows the file,
    // the first one something else
    manager.loadThumbnail("Photos/slow.png", 100, 1L, second, ICON);
    ThumbnailManager.release(first);
    serverAnswers.countDown();
    waitForTheManager();

    assertEquals(1, second.thumbnails);
    assertEquals(0, first.thumbnails);
    verify(repository, times(1)).readFileBytes(any(), eq("Photos/slow.png"), anyLong());
  }

  @Test
  public void aFileTooLargeForAThumbnail_takesTheRowFromTheFormerFile() throws Exception {
    Row row = new Row(context);
    manager.loadThumbnail("Photos/slow.png", 100, 1L, row, ICON);
    assertTrue(asked.await(10, TimeUnit.SECONDS));

    manager.loadThumbnail("Photos/huge.png", 500L * 1024 * 1024, 1L, row, ICON);
    serverAnswers.countDown();
    waitForTheManager();

    assertEquals(0, row.thumbnails);
    assertEquals(null, row.getTag());
  }

  /** Counts the thumbnails it was given; an icon from the resources is a bitmap too. */
  private static final class Row extends ImageView {
    int thumbnails;

    Row(Context context) {
      super(context);
    }

    @Override
    public void setImageBitmap(Bitmap bitmap) {
      thumbnails++;
      super.setImageBitmap(bitmap);
    }
  }

  private void waitForTheManager() throws Exception {
    for (int i = 0; i < 100; i++) {
      Thread.sleep(20);
      shadowOf(Looper.getMainLooper()).idle();
    }
  }

  private static byte[] picture() {
    Bitmap bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
    return out.toByteArray();
  }
}
