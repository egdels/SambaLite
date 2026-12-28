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
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import de.schliweb.sambalite.data.background.BackgroundSmbManager;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.util.SambaContainer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;

/** Integration test for {@link SmbRepository#openFileStream} against a real Samba server. */
public class SmbFileStreamIntegrationTest {

  private static final String SHARE = "testshare";
  private static final String ROOT = "/testshare";
  private static final String CONTENT =
      "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz-streaming-video-test";

  private SambaContainer samba;
  private SmbRepositoryImpl repository;
  private SmbConnection connection;

  @Before
  public void setUp() throws Exception {
    assumeTrue("Docker is required", dockerAvailable());
    samba =
        new SambaContainer()
            .withUsername("testuser")
            .withPassword("testpassword")
            .withDomain("WORKGROUP")
            .withShare(SHARE, ROOT);
    samba.start();

    connection = new SmbConnection();
    connection.setServer(samba.getHost());
    connection.setPort(samba.getPort());
    connection.setShare(SHARE);
    connection.setUsername(samba.getUsername());
    connection.setPassword(samba.getPassword());
    connection.setDomain(samba.getDomain());

    repository = new SmbRepositoryImpl(synchronousBackgroundManager());
  }

  @After
  public void tearDown() {
    if (repository != null) repository.closeConnections();
    if (samba != null) samba.stop();
  }

  @Test
  public void openFileStream_readsRandomOffsetsAndClampsAtEof() throws Exception {
    sh("printf '%s' '" + CONTENT + "' > " + ROOT + "/clip.mp4");
    byte[] expected = CONTENT.getBytes(StandardCharsets.UTF_8);

    try (SmbFileStream stream = repository.openFileStream(connection, "clip.mp4")) {
      assertEquals(expected.length, stream.getSize());

      byte[] buffer = new byte[12];
      int read = stream.read(20, buffer, 7);
      assertEquals(7, read);
      assertArrayEquals(Arrays.copyOfRange(expected, 20, 27), Arrays.copyOf(buffer, read));

      byte[] tail = new byte[64];
      read = stream.read(expected.length - 5, tail, tail.length);
      assertEquals(5, read);
      assertArrayEquals(
          Arrays.copyOfRange(expected, expected.length - 5, expected.length),
          Arrays.copyOf(tail, read));

      assertEquals(0, stream.read(expected.length, buffer, buffer.length));
      assertEquals(0, stream.read(expected.length + 100L, buffer, buffer.length));

      // Releasing the SMB handle keeps the stream usable; the next read opens it again.
      stream.releaseHandle();
      byte[] reopened = new byte[4];
      assertEquals(4, stream.read(0, reopened, reopened.length));
      assertArrayEquals(Arrays.copyOf(expected, 4), reopened);
    }

    // Closing is idempotent and the file can be opened again after closing.
    try (SmbFileStream reopened = repository.openFileStream(connection, "/clip.mp4")) {
      byte[] first = new byte[4];
      assertEquals(4, reopened.read(0, first, first.length));
      assertArrayEquals(Arrays.copyOf(expected, 4), first);
      reopened.close();
      reopened.close();
    }
  }

  @Test
  public void openFileStream_missingFileThrows() {
    assertThrows(
        Exception.class, () -> repository.openFileStream(connection, "does-not-exist.mp4"));
  }

  private String sh(String command) throws Exception {
    SambaContainer.ExecResult r =
        samba.execInContainer("sh", "-c", command + " && chmod -R a+rwX " + ROOT);
    assertEquals("command failed: " + command + "\n" + r.getStderr(), 0, r.getExitCode());
    return r.getStdout();
  }

  private static boolean dockerAvailable() {
    try {
      return org.testcontainers.DockerClientFactory.instance().isDockerAvailable();
    } catch (Throwable t) {
      return false;
    }
  }

  private static BackgroundSmbManager synchronousBackgroundManager() {
    BackgroundSmbManager manager = Mockito.mock(BackgroundSmbManager.class);
    Mockito.when(
            manager.executeBackgroundOperation(
                Mockito.anyString(), Mockito.anyString(), Mockito.any()))
        .thenAnswer(
            invocation -> {
              BackgroundSmbManager.BackgroundOperation<?> operation = invocation.getArgument(2);
              try {
                return CompletableFuture.completedFuture(operation.execute(info -> {}));
              } catch (Exception e) {
                CompletableFuture<Object> future = new CompletableFuture<>();
                future.completeExceptionally(e);
                return future;
              }
            });
    return manager;
  }
}
