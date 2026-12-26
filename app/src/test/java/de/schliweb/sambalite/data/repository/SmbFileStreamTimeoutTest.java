/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.data.repository;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.hierynomus.msfscc.fileinformation.FileAllInformation;
import com.hierynomus.msfscc.fileinformation.FileStandardInformation;
import com.hierynomus.smbj.share.DiskShare;
import com.hierynomus.smbj.share.File;
import de.schliweb.sambalite.data.background.BackgroundSmbManager;
import de.schliweb.sambalite.data.model.SmbConnection;
import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Tests the deadline and handle abandonment of long-lived SMB streams without a real server.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SmbFileStreamTimeoutTest {

  private static final byte[] CONTENT = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);

  @Test(timeout = 30_000)
  public void timedOutRead_doesNotTouchCallerBufferAndNextReadUsesFreshHandle() throws Exception {
    SmbConnection connection = new SmbConnection();
    connection.setId("timeout-conn");
    SmbRepositoryImpl repository = new SmbRepositoryImpl(mock(BackgroundSmbManager.class));

    CountDownLatch releaseStuckRead = new CountDownLatch(1);
    CountDownLatch stuckReadFinished = new CountDownLatch(1);
    File stuckFile = mock(File.class);
    stubFileInfo(stuckFile);
    doAnswer(
            invocation -> {
              releaseStuckRead.await();
              byte[] workerBuffer = invocation.getArgument(0);
              long offset = invocation.getArgument(1);
              int length = invocation.getArgument(3);
              for (int i = 0; i < length; i++) {
                workerBuffer[i] = CONTENT[(int) (offset + i)];
              }
              return length;
            })
        .when(stuckFile)
        .read(any(byte[].class), anyLong(), anyInt(), anyInt());
    doAnswer(
            invocation -> {
              stuckReadFinished.countDown();
              return null;
            })
        .when(stuckFile)
        .close();

    DiskShare firstShare = mock(DiskShare.class);
    when(firstShare.isConnected()).thenReturn(true);
    when(firstShare.openFile(anyString(), any(), any(), any(), any(), any())).thenReturn(stuckFile);
    putCachedShare(repository, connection, firstShare);

    SmbFileStream stream = repository.openFileStream(connection, "clip.mp4");
    byte[] callerBuffer = new byte[16];
    Arrays.fill(callerBuffer, (byte) 0x7f);
    long started = System.nanoTime();
    try {
      stream.read(0, callerBuffer, 8);
      fail("stuck read must time out");
    } catch (IOException expected) {
      assertTrue(expected.getMessage().contains("timed out"));
    }
    long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
    assertTrue("read must fail at its deadline, was " + elapsedMs + " ms", elapsedMs < 20_000);
    assertArrayEquals(
        "caller buffer must stay untouched after a timeout",
        filled((byte) 0x7f, 16),
        callerBuffer);

    // Simulate a fresh connection after the stuck one was dropped, then let the old read return.
    File freshFile = mock(File.class);
    stubFileInfo(freshFile);
    when(freshFile.read(any(byte[].class), anyLong(), anyInt(), anyInt()))
        .thenAnswer(
            invocation -> {
              byte[] workerBuffer = invocation.getArgument(0);
              long offset = invocation.getArgument(1);
              int length = invocation.getArgument(3);
              System.arraycopy(CONTENT, (int) offset, workerBuffer, 0, length);
              return length;
            });
    DiskShare freshShare = mock(DiskShare.class);
    when(freshShare.isConnected()).thenReturn(true);
    when(freshShare.openFile(anyString(), any(), any(), any(), any(), any())).thenReturn(freshFile);
    putCachedShare(repository, connection, freshShare);

    // The stalled worker still holds the old handle; the next read must not wait for it.
    byte[] nextBuffer = new byte[8];
    assertEquals(8, stream.read(0, nextBuffer, 8));
    assertArrayEquals("01234567".getBytes(StandardCharsets.UTF_8), nextBuffer);

    releaseStuckRead.countDown();
    assertTrue(stuckReadFinished.await(5, TimeUnit.SECONDS));
    stream.close();
  }

  private static byte[] filled(byte value, int length) {
    byte[] bytes = new byte[length];
    Arrays.fill(bytes, value);
    return bytes;
  }

  private static void stubFileInfo(File file) {
    FileStandardInformation standard = mock(FileStandardInformation.class);
    when(standard.getEndOfFile()).thenReturn((long) CONTENT.length);
    FileAllInformation all = mock(FileAllInformation.class);
    when(all.getStandardInformation()).thenReturn(standard);
    when(file.getFileInformation()).thenReturn(all);
  }

  @SuppressWarnings("unchecked")
  private static void putCachedShare(
      SmbRepositoryImpl repository, SmbConnection connection, DiskShare share) throws Exception {
    Field cacheField = SmbRepositoryImpl.class.getDeclaredField("sessionCache");
    cacheField.setAccessible(true);
    Map<String, SmbRepositoryImpl.CachedShare> cache =
        (Map<String, SmbRepositoryImpl.CachedShare>) cacheField.get(repository);
    SmbRepositoryImpl.CachedShare cached =
        new SmbRepositoryImpl.CachedShare(
            null, null, share, SmbRepositoryImpl.sessionSettings(connection));
    cache.put(connection.getId(), cached);
  }
}
