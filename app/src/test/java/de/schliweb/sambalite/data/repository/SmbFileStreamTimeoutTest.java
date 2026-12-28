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
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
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
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Tests short reads, deadlines and handle abandonment of long-lived SMB streams without a real
 * server.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SmbFileStreamTimeoutTest {

  private static final byte[] CONTENT = "0123456789abcdef".getBytes(StandardCharsets.UTF_8);

  private ThreadPoolExecutor streamReadExecutor;

  @After
  public void tearDown() {
    if (streamReadExecutor != null) {
      streamReadExecutor.shutdownNow();
    }
  }

  private SmbRepositoryImpl repository(CountDownLatch readDone) {
    streamReadExecutor =
        new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.MILLISECONDS,
            new LinkedBlockingQueue<Runnable>()) {
          @Override
          protected void afterExecute(Runnable r, Throwable t) {
            super.afterExecute(r, t);
            if (readDone != null) {
              readDone.countDown();
            }
          }
        };
    SmbRepositoryImpl repository =
        new SmbRepositoryImpl(mock(BackgroundSmbManager.class), streamReadExecutor);
    repository.streamReadDeadlineMs = TEST_DEADLINE_MS;
    return repository;
  }

  /** The deadline of a read in these tests: the real one is far longer. */
  private static final long TEST_DEADLINE_MS = 2_000L;

  @Test(timeout = 30_000)
  public void shortReads_areLoopedUntilRequestedBytesOrEof() throws Exception {
    SmbConnection connection = new SmbConnection();
    connection.setId("short-read-conn");
    SmbRepositoryImpl repository = repository(null);

    File shortFile = mock(File.class);
    stubFileInfo(shortFile);
    when(shortFile.read(any(byte[].class), anyLong(), anyInt(), anyInt()))
        .thenAnswer(
            invocation -> {
              byte[] workerBuffer = invocation.getArgument(0);
              long offset = invocation.getArgument(1);
              int bufferOffset = invocation.getArgument(2);
              int length = invocation.getArgument(3);
              if (offset >= CONTENT.length) {
                return -1;
              }
              int count =
                  (int)
                      Math.min(
                          Math.min(3L, (long) length),
                          CONTENT.length - offset);
              System.arraycopy(CONTENT, (int) offset, workerBuffer, bufferOffset, count);
              return count;
            });

    DiskShare share = mock(DiskShare.class);
    when(share.isConnected()).thenReturn(true);
    when(share.openFile(anyString(), any(), any(), any(), any(), any())).thenReturn(shortFile);
    putCachedShare(repository, connection, share);

    try (SmbFileStream stream = repository.openRawFileStream(connection, "clip.mp4")) {
      byte[] first = new byte[10];
      assertEquals(10, stream.read(0, first, first.length));
      assertArrayEquals(Arrays.copyOfRange(CONTENT, 0, 10), first);

      byte[] tail = new byte[8];
      assertEquals(4, stream.read(12, tail, tail.length));
      assertArrayEquals(Arrays.copyOfRange(CONTENT, 12, 16), Arrays.copyOf(tail, 4));

      assertEquals(0, stream.read(CONTENT.length, tail, tail.length));
    }
  }

  @Test(timeout = 30_000)
  public void timedOutRead_blocksFurtherReadsAndKeepsHandle() throws Exception {
    SmbConnection connection = new SmbConnection();
    connection.setId("timeout-conn");
    CountDownLatch readDone = new CountDownLatch(1);
    SmbRepositoryImpl repository = repository(readDone);

    CountDownLatch releaseStuckRead = new CountDownLatch(1);
    File stuckFile = mock(File.class);
    stubFileInfo(stuckFile);
    doAnswer(
            invocation -> {
              releaseStuckRead.await();
              byte[] workerBuffer = invocation.getArgument(0);
              long offset = invocation.getArgument(1);
              int bufferOffset = invocation.getArgument(2);
              int length = invocation.getArgument(3);
              for (int i = 0; i < length; i++) {
                workerBuffer[bufferOffset + i] = CONTENT[(int) (offset + i)];
              }
              return length;
            })
        .when(stuckFile)
        .read(any(byte[].class), anyLong(), anyInt(), anyInt());

    DiskShare share = mock(DiskShare.class);
    when(share.isConnected()).thenReturn(true);
    when(share.openFile(anyString(), any(), any(), any(), any(), any())).thenReturn(stuckFile);
    putCachedShare(repository, connection, share);

    SmbFileStream stream = repository.openRawFileStream(connection, "clip.mp4");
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
    assertTrue("read must fail at its deadline, was " + elapsedMs + " ms", elapsedMs >= TEST_DEADLINE_MS && elapsedMs < 10_000);
    assertArrayEquals(
        "caller buffer must stay untouched after a timeout",
        filled((byte) 0x7f, 16),
        callerBuffer);

    // The abandoned worker is still stuck in read(): a new read must fail at once and not open
    // another connection.
    try {
      stream.read(0, new byte[8], 8);
      fail("a further read must fail while the abandoned read is still running");
    } catch (IOException expected) {
      assertTrue(expected.getMessage().contains("did not finish in time"));
    }
    verify(share, times(1)).openFile(anyString(), any(), any(), any(), any(), any());

    releaseStuckRead.countDown();
    assertTrue("abandoned read worker must finish", readDone.await(5, TimeUnit.SECONDS));

    // The handle survived the timeout and is reused by the next read.
    byte[] nextBuffer = new byte[6];
    assertEquals(6, stream.read(2, nextBuffer, nextBuffer.length));
    assertArrayEquals("234567".getBytes(StandardCharsets.UTF_8), nextBuffer);
    verify(share, times(1)).openFile(anyString(), any(), any(), any(), any(), any());
    stream.close();
  }

  @Test(timeout = 30_000)
  public void timedOutOpen_keepsOpenedHandleAndBlocksFurtherReads() throws Exception {
    SmbConnection connection = new SmbConnection();
    connection.setId("slow-open-conn");
    CountDownLatch firstReadDone = new CountDownLatch(1);
    SmbRepositoryImpl repository = repository(firstReadDone);

    File initialFile = mock(File.class);
    stubFileInfo(initialFile);
    File slowlyOpenedFile = mock(File.class);
    stubFileInfo(slowlyOpenedFile);
    when(slowlyOpenedFile.read(any(byte[].class), anyLong(), anyInt(), anyInt()))
        .thenAnswer(
            invocation -> {
              byte[] workerBuffer = invocation.getArgument(0);
              long offset = invocation.getArgument(1);
              int bufferOffset = invocation.getArgument(2);
              int length = invocation.getArgument(3);
              System.arraycopy(CONTENT, (int) offset, workerBuffer, bufferOffset, length);
              return length;
            });

    CountDownLatch openStarted = new CountDownLatch(1);
    CountDownLatch allowOpen = new CountDownLatch(1);
    AtomicInteger openCalls = new AtomicInteger();
    DiskShare share = mock(DiskShare.class);
    when(share.isConnected()).thenReturn(true);
    when(share.openFile(anyString(), any(), any(), any(), any(), any()))
        .thenAnswer(
            invocation -> {
              if (openCalls.incrementAndGet() == 1) {
                return initialFile;
              }
              openStarted.countDown();
              assertTrue(allowOpen.await(30, TimeUnit.SECONDS));
              return slowlyOpenedFile;
            });
    putCachedShare(repository, connection, share);

    SmbFileStream stream = repository.openRawFileStream(connection, "clip.mp4");
    stream.releaseHandle();

    try {
      stream.read(0, new byte[8], 8);
      fail("slow reopen must time out");
    } catch (IOException expected) {
      assertTrue(expected.getMessage().contains("timed out"));
    }
    assertTrue(openStarted.await(5, TimeUnit.SECONDS));

    try {
      stream.read(0, new byte[8], 8);
      fail("a further read must fail while the abandoned open is still running");
    } catch (IOException expected) {
      assertTrue(expected.getMessage().contains("did not finish in time"));
    }
    assertEquals(2, openCalls.get());

    allowOpen.countDown();
    assertTrue("abandoned open worker must finish", firstReadDone.await(5, TimeUnit.SECONDS));

    // The handle that finished opening after the deadline is kept for the next read.
    byte[] nextBuffer = new byte[8];
    assertEquals(8, stream.read(0, nextBuffer, nextBuffer.length));
    assertArrayEquals("01234567".getBytes(StandardCharsets.UTF_8), nextBuffer);
    assertEquals("next read must reuse the kept handle", 2, openCalls.get());
    stream.close();
  }

  @Test(timeout = 30_000)
  public void staleShare_openIsTriedOnceMoreOnANewConnection() throws Exception {
    SmbConnection connection = new SmbConnection();
    connection.setId("stale-conn");
    SmbRepositoryImpl repository = repository(null);

    File file = mock(File.class);
    stubFileInfo(file);
    DiskShare fresh = mock(DiskShare.class);
    when(fresh.isConnected()).thenReturn(true);
    when(fresh.openFile(anyString(), any(), any(), any(), any(), any())).thenReturn(file);

    // Looks connected, but its connection is dead: the open fails in the transport. The share
    // that a reconnect would bring is put into the cache at that moment.
    DiskShare stale = mock(DiskShare.class);
    when(stale.isConnected()).thenReturn(true);
    when(stale.openFile(anyString(), any(), any(), any(), any(), any()))
        .thenAnswer(
            invocation -> {
              putCachedShare(repository, connection, fresh);
              throw new com.hierynomus.smbj.common.SMBRuntimeException(
                  new com.hierynomus.protocol.transport.TransportException("Broken pipe"));
            });
    putCachedShare(repository, connection, stale);

    try (SmbFileStream stream = repository.openRawFileStream(connection, "clip.mp4")) {
      assertEquals(CONTENT.length, stream.getSize());
    }
    verify(stale, times(1)).openFile(anyString(), any(), any(), any(), any(), any());
    verify(fresh, times(1)).openFile(anyString(), any(), any(), any(), any(), any());
  }

  @Test(timeout = 30_000)
  public void serverOutOfReachForAMoment_readWaitsAndGoesOn() throws Exception {
    SmbConnection connection = new SmbConnection();
    connection.setId("roaming-conn");
    connection.setServer("sambalite-test.invalid"); // a new connection cannot be made
    connection.setShare("share");
    SmbRepositoryImpl repository = repository(null);
    repository.streamReadDeadlineMs = 15_000L;

    File good = mock(File.class);
    stubFileInfo(good);
    when(good.read(any(byte[].class), anyLong(), anyInt(), anyInt()))
        .thenAnswer(
            invocation -> {
              byte[] workerBuffer = invocation.getArgument(0);
              int length = invocation.getArgument(3);
              System.arraycopy(CONTENT, 0, workerBuffer, 0, length);
              return length;
            });
    DiskShare back = mock(DiskShare.class);
    when(back.isConnected()).thenReturn(true);
    when(back.openFile(anyString(), any(), any(), any(), any(), any())).thenReturn(good);

    // The connection breaks under the first read, as when the phone changes the access point
    File broken = mock(File.class);
    stubFileInfo(broken);
    when(broken.read(any(byte[].class), anyLong(), anyInt(), anyInt()))
        .thenThrow(
            new com.hierynomus.smbj.common.SMBRuntimeException(
                new com.hierynomus.protocol.transport.TransportException("Broken pipe")));
    DiskShare lost = mock(DiskShare.class);
    when(lost.isConnected()).thenReturn(true);
    when(lost.openFile(anyString(), any(), any(), any(), any(), any())).thenReturn(broken);
    putCachedShare(repository, connection, lost);

    try (SmbFileStream stream = repository.openRawFileStream(connection, "clip.mp4")) {
      // The server can be reached again a good second later: two attempts are not enough
      Thread network =
          new Thread(
              () -> {
                try {
                  Thread.sleep(1_200);
                  putCachedShare(repository, connection, back);
                } catch (Exception ignored) {
                }
              });
      network.start();

      byte[] buffer = new byte[8];
      assertEquals(8, stream.read(0, buffer, buffer.length));
      assertArrayEquals(Arrays.copyOfRange(CONTENT, 0, 8), buffer);
      network.join();
    }
  }

  @Test(timeout = 30_000)
  public void anAnswerOfTheServers_isNotTriedAgain() throws Exception {
    SmbConnection connection = new SmbConnection();
    connection.setId("denied-conn");
    SmbRepositoryImpl repository = repository(null);

    com.hierynomus.mssmb2.SMBApiException denied =
        mock(com.hierynomus.mssmb2.SMBApiException.class);
    when(denied.getStatus()).thenReturn(com.hierynomus.mserref.NtStatus.STATUS_ACCESS_DENIED);
    DiskShare share = mock(DiskShare.class);
    when(share.isConnected()).thenReturn(true);
    when(share.openFile(anyString(), any(), any(), any(), any(), any())).thenThrow(denied);
    putCachedShare(repository, connection, share);

    try {
      repository.openRawFileStream(connection, "clip.mp4");
      fail("an open that the server refuses must fail");
    } catch (IOException expected) {
      assertTrue(expected.getCause() == denied);
    }
    verify(share, times(1)).openFile(anyString(), any(), any(), any(), any(), any());
  }

  /**
   * The handle is released just when a read has made its last check and still holds the handle's
   * lock: releaseHandle() cannot clean up then and leaves it to the reader, who has to look again.
   * Else nobody closes the file, and the share stays counted as in use.
   */
  @Test(timeout = 30_000)
  public void handleReleasedAfterAReadsLastCheck_isClosedByTheReader() throws Exception {
    SmbConnection connection = new SmbConnection();
    connection.setId("race-conn");
    java.util.concurrent.atomic.AtomicReference<SmbFileStream> streamRef =
        new java.util.concurrent.atomic.AtomicReference<>();
    java.util.concurrent.atomic.AtomicBoolean armed = new java.util.concurrent.atomic.AtomicBoolean();
    AtomicInteger steppedIn = new AtomicInteger();
    streamReadExecutor =
        new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<Runnable>());
    SmbRepositoryImpl repository =
        new SmbRepositoryImpl(mock(BackgroundSmbManager.class), streamReadExecutor) {
          @Override
          java.util.concurrent.locks.ReentrantLock newStreamHandleLock() {
            return new java.util.concurrent.locks.ReentrantLock() {
              private static final long serialVersionUID = 1L;

              @Override
              public void unlock() {
                if (armed.compareAndSet(true, false)) {
                  // another thread, as the idle watcher is: it finds the lock held
                  Thread releaser = new Thread(() -> streamRef.get().releaseHandle(), "releaser");
                  releaser.start();
                  try {
                    releaser.join();
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  }
                  steppedIn.incrementAndGet();
                }
                super.unlock();
              }
            };
          }
        };

    File file = mock(File.class);
    stubFileInfo(file);
    when(file.read(any(byte[].class), anyLong(), anyInt(), anyInt()))
        .thenAnswer(invocation -> invocation.getArgument(3));
    DiskShare share = mock(DiskShare.class);
    when(share.isConnected()).thenReturn(true);
    when(share.openFile(anyString(), any(), any(), any(), any(), any())).thenReturn(file);
    SmbRepositoryImpl.CachedShare cached = putCachedShare(repository, connection, share);

    SmbFileStream stream = repository.openRawFileStream(connection, "clip.mp4");
    streamRef.set(stream);
    assertEquals("the open stream uses the share", 1, cached.activeOperations.get());

    armed.set(true);
    assertEquals(8, stream.read(0, new byte[8], 8));
    // the worker cleans up after it has handed over the result
    streamReadExecutor.shutdown();
    assertTrue(streamReadExecutor.awaitTermination(5, TimeUnit.SECONDS));

    assertEquals("the release came while the read held the lock", 1, steppedIn.get());
    verify(file, times(1)).close();
    assertEquals("the share is not left in use", 0, cached.activeOperations.get());
    stream.close();
    verify(file, times(1)).close();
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
  private static SmbRepositoryImpl.CachedShare putCachedShare(
      SmbRepositoryImpl repository, SmbConnection connection, DiskShare share) throws Exception {
    Field cacheField = SmbRepositoryImpl.class.getDeclaredField("sessionCache");
    cacheField.setAccessible(true);
    Map<String, SmbRepositoryImpl.CachedShare> cache =
        (Map<String, SmbRepositoryImpl.CachedShare>) cacheField.get(repository);
    SmbRepositoryImpl.CachedShare cached =
        new SmbRepositoryImpl.CachedShare(
            null, null, share, SmbRepositoryImpl.sessionSettings(connection));
    cache.put(connection.getId(), cached);
    return cached;
  }
}
