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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Reading a stream ahead of its reader. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ReadAheadFileStreamTest {

  private static final int AHEAD = 4 * 1024 * 1024;

  /** A file whose byte at a position is known, and whose reads can be slow or fail. */
  private static final class Source implements SmbFileStream {
    final long size;
    final List<long[]> reads = new ArrayList<>(); // offset, length
    final AtomicInteger releases = new AtomicInteger();
    volatile long delayMs;
    volatile IOException failure;
    volatile boolean closed;
    volatile int running;
    volatile boolean overlapped;

    Source(long size) {
      this.size = size;
    }

    static byte at(long position) {
      return (byte) (position * 31 + (position >> 12));
    }

    @Override
    public long getSize() {
      return size;
    }

    @Override
    public int read(long offset, byte[] buffer, int length) throws IOException {
      synchronized (this) {
        if (running++ > 0) {
          overlapped = true;
        }
        reads.add(new long[] {offset, length});
      }
      try {
        long delay = delayMs;
        if (delay > 0) {
          try {
            Thread.sleep(delay);
          } catch (InterruptedException e) {
            throw new IOException(e);
          }
        }
        IOException e = failure;
        if (e != null) {
          throw e;
        }
        int count = (int) Math.max(0, Math.min(length, size - offset));
        for (int i = 0; i < count; i++) {
          buffer[i] = at(offset + i);
        }
        return count;
      } finally {
        synchronized (this) {
          running--;
        }
      }
    }

    @Override
    public void releaseHandle() {
      releases.incrementAndGet();
    }

    @Override
    public void close() {
      closed = true;
    }

    synchronized long fetchedBytes() {
      long sum = 0;
      for (long[] read : reads) {
        sum += read[1];
      }
      return sum;
    }

    synchronized int readCount() {
      return reads.size();
    }

    synchronized long[] read(int index) {
      return reads.get(index);
    }
  }

  private ReadAheadFileStream stream;

  @After
  public void tearDown() {
    if (stream != null) {
      stream.close();
    }
  }

  private static byte[] expected(long offset, int length) {
    byte[] bytes = new byte[length];
    for (int i = 0; i < length; i++) {
      bytes[i] = Source.at(offset + i);
    }
    return bytes;
  }

  private static void await(String what, java.util.function.BooleanSupplier done)
      throws InterruptedException {
    long end = System.nanoTime() + 10_000_000_000L;
    while (!done.getAsBoolean()) {
      assertTrue(what, System.nanoTime() < end);
      Thread.sleep(10);
    }
  }

  @Test(timeout = 30_000)
  public void readingOn_givesTheFilesBytesInOrder() throws Exception {
    Source source = new Source(3_000_000);
    stream = new ReadAheadFileStream(source, AHEAD, 5_000);

    byte[] buffer = new byte[100_000];
    long offset = 0;
    while (offset < source.size) {
      int count = stream.read(offset, buffer, buffer.length);
      assertEquals(Math.min(buffer.length, source.size - offset), count);
      assertArrayEquals(expected(offset, count), Arrays.copyOf(buffer, count));
      offset += count;
    }
    assertEquals(0, stream.read(source.size, buffer, buffer.length));
    assertEquals(0, stream.read(source.size + 10, buffer, buffer.length));
    assertFalse("the source takes one read at a time", source.overlapped);
  }

  @Test(timeout = 30_000)
  public void aSlowServer_isNotNoticedWhileBytesAreHeldAhead() throws Exception {
    Source source = new Source(20_000_000);
    stream = new ReadAheadFileStream(source, AHEAD, 5_000);
    byte[] buffer = new byte[64 * 1024];
    assertEquals(buffer.length, stream.read(0, buffer, buffer.length));
    await("reads ahead to its limit", () -> source.fetchedBytes() >= AHEAD && source.running == 0);

    source.delayMs = 3_000; // every request to the server now takes three seconds
    long start = System.nanoTime();
    long offset = buffer.length;
    for (int i = 0; i < 30; i++) { // two megabytes of film
      assertEquals(buffer.length, stream.read(offset, buffer, buffer.length));
      assertArrayEquals(expected(offset, buffer.length), buffer);
      offset += buffer.length;
    }
    long tookMs = (System.nanoTime() - start) / 1_000_000;
    assertTrue("answered from memory, took " + tookMs + " ms", tookMs < 1_000);
  }

  @Test(timeout = 30_000)
  public void readsAheadNoFurtherThanItsLimit() throws Exception {
    Source source = new Source(50_000_000);
    stream = new ReadAheadFileStream(source, AHEAD, 5_000);
    byte[] buffer = new byte[1000];
    assertEquals(1000, stream.read(0, buffer, 1000));
    await("reads ahead to its limit", () -> source.fetchedBytes() >= AHEAD && source.running == 0);
    Thread.sleep(300);

    long fetched = source.fetchedBytes();
    assertTrue(
        "held " + fetched, fetched < AHEAD + ReadAheadFileStream.MAX_PIECE + buffer.length);
  }

  @Test(timeout = 30_000)
  public void aJump_startsAnewWithAPieceAsSmallAsTheRead() throws Exception {
    Source source = new Source(50_000_000);
    stream = new ReadAheadFileStream(source, AHEAD, 5_000);
    byte[] buffer = new byte[1000];
    assertEquals(1000, stream.read(0, buffer, 1000));
    await("reads ahead to its limit", () -> source.fetchedBytes() >= AHEAD && source.running == 0);
    int before = source.readCount();

    assertEquals(1000, stream.read(30_000_000, buffer, 1000));
    assertArrayEquals(expected(30_000_000, 1000), buffer);

    long[] first = source.read(before);
    assertEquals(30_000_000, first[0]);
    assertEquals(ReadAheadFileStream.MIN_PIECE, first[1]);
  }

  @Test(timeout = 30_000)
  public void aStepBack_isAnsweredFromMemory() throws Exception {
    Source source = new Source(50_000_000);
    stream = new ReadAheadFileStream(source, AHEAD, 5_000);
    byte[] buffer = new byte[100_000];
    for (long offset = 0; offset < 1_000_000; offset += buffer.length) {
      stream.read(offset, buffer, buffer.length);
    }
    await("reads ahead to its limit", () -> source.fetchedBytes() >= AHEAD && source.running == 0);
    int before = source.readCount();

    assertEquals(buffer.length, stream.read(500_000, buffer, buffer.length));
    assertArrayEquals(expected(500_000, buffer.length), buffer);
    assertEquals(before, source.readCount());
  }

  @Test(timeout = 30_000)
  public void aFailure_isToldToTheReaderAndTheNextReadTriesAgain() throws Exception {
    Source source = new Source(50_000_000);
    stream = new ReadAheadFileStream(source, AHEAD, 5_000);
    stream.failurePatienceMs = 300;
    byte[] buffer = new byte[1000];
    source.failure = new IOException("server gone");

    IOException e = assertThrows(IOException.class, () -> stream.read(0, buffer, 1000));
    assertEquals("server gone", e.getMessage());

    source.failure = null;
    assertEquals(1000, stream.read(0, buffer, 1000));
    assertArrayEquals(expected(0, 1000), buffer);
  }

  @Test(timeout = 30_000)
  public void aFailureThatPassesInAMoment_isNotToldToTheReader() throws Exception {
    Source source = new Source(50_000_000);
    stream = new ReadAheadFileStream(source, AHEAD, 10_000);
    byte[] buffer = new byte[1000];
    source.failure = new IOException("A previous stream read did not finish in time");
    Thread server =
        new Thread(
            () -> {
              try {
                Thread.sleep(1_000);
              } catch (InterruptedException ignored) {
              }
              source.failure = null;
            });
    server.start();

    assertEquals(1000, stream.read(0, buffer, 1000));
    assertArrayEquals(expected(0, 1000), buffer);
    server.join();
    assertTrue("tried again with pauses, " + source.readCount(), source.readCount() <= 8);
  }

  @Test(timeout = 30_000)
  public void aReadThatFindsNothingInTime_fails() {
    Source source = new Source(50_000_000);
    source.delayMs = 5_000;
    stream = new ReadAheadFileStream(source, AHEAD, 500);
    byte[] buffer = new byte[1000];

    long start = System.nanoTime();
    assertThrows(IOException.class, () -> stream.read(0, buffer, 1000));
    long tookMs = (System.nanoTime() - start) / 1_000_000;
    assertTrue("took " + tookMs + " ms", tookMs >= 500 && tookMs < 3_000);
  }

  @Test(timeout = 30_000)
  public void releasingTheHandle_stopsReadingAheadUntilTheNextRead() throws Exception {
    Source source = new Source(50_000_000);
    stream = new ReadAheadFileStream(source, AHEAD, 5_000);
    byte[] buffer = new byte[1000];
    assertEquals(1000, stream.read(0, buffer, 1000));
    await("reads ahead to its limit", () -> source.fetchedBytes() >= AHEAD && source.running == 0);

    stream.releaseHandle();
    assertEquals(1, source.releases.get());
    int before = source.readCount();
    Thread.sleep(300);
    assertEquals("nothing is fetched while idle", before, source.readCount());

    assertEquals(1000, stream.read(1000, buffer, 1000));
    assertArrayEquals(expected(1000, 1000), buffer);
  }

  @Test(timeout = 30_000)
  public void releasingTheHandleDuringAFetch_releasesItAfterwards() throws Exception {
    Source source = new Source(50_000_000);
    stream = new ReadAheadFileStream(source, AHEAD, 5_000);
    byte[] buffer = new byte[1000];
    assertEquals(1000, stream.read(0, buffer, 1000));
    source.delayMs = 500;
    await("a fetch is under way", () -> source.running > 0);

    stream.releaseHandle();
    assertEquals("not while the fetch would open it again", 0, source.releases.get());
    await("released after the fetch", () -> source.releases.get() == 1);
    int before = source.readCount();
    Thread.sleep(700);
    assertEquals(before, source.readCount());
  }

  @Test(timeout = 30_000)
  public void closing_closesTheSourceAndFailsFurtherReads() throws Exception {
    Source source = new Source(50_000_000);
    stream = new ReadAheadFileStream(source, AHEAD, 5_000);
    byte[] buffer = new byte[1000];
    stream.read(0, buffer, 1000);

    stream.close();
    assertTrue(source.closed);
    assertThrows(IOException.class, () -> stream.read(0, buffer, 1000));
  }
}
