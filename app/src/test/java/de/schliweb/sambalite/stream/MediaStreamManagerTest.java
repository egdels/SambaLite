package de.schliweb.sambalite.stream;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.net.Uri;
import android.os.Looper;
import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.data.repository.SmbFileStream;
import de.schliweb.sambalite.data.repository.SmbRepository;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Date;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests stream preparation, content URI creation, descriptor life cycle and random-offset reads. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MediaStreamManagerTest {

  private static final byte[] CONTENT =
      "0123456789abcdefghijklmnopqrstuvwxyz".getBytes(StandardCharsets.UTF_8);

  private MediaStreamManager manager;

  static final class FakeSmbFileStream implements SmbFileStream {
    final byte[] data;
    final AtomicBoolean closed = new AtomicBoolean();
    final AtomicInteger releaseHandleCount = new AtomicInteger();
    final CountDownLatch closedLatch = new CountDownLatch(1);

    FakeSmbFileStream(byte[] data) {
      this.data = data;
    }

    @Override
    public long getSize() {
      return data.length;
    }

    @Override
    public int read(long offset, byte[] buffer, int length) throws java.io.IOException {
      if (closed.get()) {
        throw new java.io.IOException("closed");
      }
      if (offset >= data.length) {
        return 0;
      }
      int count = (int) Math.min(Math.min((long) length, buffer.length), data.length - offset);
      System.arraycopy(data, (int) offset, buffer, 0, count);
      return count;
    }

    @Override
    public void releaseHandle() {
      releaseHandleCount.incrementAndGet();
    }

    @Override
    public void close() {
      closed.set(true);
      closedLatch.countDown();
    }
  }

  @After
  public void tearDown() {
    if (manager != null) {
      manager.shutdown();
    }
  }

  private static SmbFileItem videoFile(String name) {
    return new SmbFileItem(
        name, "Movies/" + name, SmbFileItem.Type.FILE, CONTENT.length, new Date());
  }

  private static SmbConnection connection() {
    SmbConnection connection = new SmbConnection();
    connection.setId("conn-1");
    return connection;
  }

  private MediaStreamManager directManager(SmbRepository repository) {
    Context context = ApplicationProvider.getApplicationContext();
    manager = new MediaStreamManager(context, repository, Runnable::run);
    return manager;
  }

  private static final class Result {
    Uri uri;
    String mimeType;
    String error;
  }

  private static Result startAndWait(MediaStreamManager manager, SmbConnection connection)
      throws Exception {
    Result result = new Result();
    manager.startStream(
        connection,
        videoFile("My movie.mp4"),
        new MediaStreamManager.StartCallback() {
          @Override
          public void onReady(Uri uri, String mimeType) {
            result.uri = uri;
            result.mimeType = mimeType;
          }

          @Override
          public void onError(String message) {
            result.error = message;
          }
        });
    shadowOf(Looper.getMainLooper()).idle();
    return result;
  }

  @Test
  public void startStream_publishesContentUriAndServesReadsAtOffsets() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    FakeSmbFileStream fakeStream = new FakeSmbFileStream(CONTENT);
    when(repository.openFileStream(any(), anyString())).thenReturn(fakeStream);
    MediaStreamManager manager = directManager(repository);

    Result result = startAndWait(manager, connection());
    assertNull(result.error);
    assertNotNull(result.uri);
    assertEquals("video/mp4", result.mimeType);

    Uri uri = result.uri;
    assertEquals("content", uri.getScheme());
    assertEquals(
        ApplicationProvider.getApplicationContext().getPackageName() + ".streamprovider",
        uri.getAuthority());
    String token = MediaStreamProvider.tokenFromUri(uri);
    assertNotNull(token);
    assertFalse(token.isEmpty());
    assertEquals(uri.getPathSegments().get(1), token);

    MediaStreamManager.Session session = manager.getStream(token);
    assertNotNull(session);
    assertEquals("My movie.mp4", session.getFileName());
    assertEquals("video/mp4", session.getMimeType());
    assertEquals(CONTENT.length, session.getSize());

    byte[] buffer = new byte[8];
    assertEquals(5, session.read(10, buffer, 5));
    assertArrayEquals("abcde".getBytes(StandardCharsets.UTF_8), Arrays.copyOf(buffer, 5));

    assertNull(manager.getStream("wrong-token"));
    manager.shutdown();
    assertNull(manager.getStream(token));
  }

  @Test
  public void startStream_closesPreviousStreamWhenReplaced() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    FakeSmbFileStream first = new FakeSmbFileStream(CONTENT);
    FakeSmbFileStream second = new FakeSmbFileStream(CONTENT);
    when(repository.openFileStream(any(), anyString())).thenReturn(first, second);
    MediaStreamManager manager = directManager(repository);

    Result firstResult = startAndWait(manager, connection());
    assertNotNull(firstResult.uri);
    String firstToken = MediaStreamProvider.tokenFromUri(firstResult.uri);
    assertNotNull(manager.getStream(firstToken));

    Result secondResult = startAndWait(manager, connection());
    assertNotNull(secondResult.uri);
    assertNull(manager.getStream(firstToken));
    String secondToken = MediaStreamProvider.tokenFromUri(secondResult.uri);
    assertNotNull(manager.getStream(secondToken));

    assertTrue(first.closed.get());
    assertFalse(second.closed.get());
    manager.shutdown();
  }

  @Test
  public void closeStream_closesOnlyMatchingActiveStream() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    FakeSmbFileStream fakeStream = new FakeSmbFileStream(CONTENT);
    when(repository.openFileStream(any(), anyString())).thenReturn(fakeStream);
    MediaStreamManager manager = directManager(repository);

    Result result = startAndWait(manager, connection());
    String token = MediaStreamProvider.tokenFromUri(result.uri);

    manager.closeStream(Uri.parse("content://example/video/other/name.mp4"));
    assertNotNull(manager.getStream(token));
    assertFalse(fakeStream.closed.get());

    manager.closeStream(result.uri);
    assertNull(manager.getStream(token));
    assertTrue(fakeStream.closed.get());
  }

  @Test
  public void startStream_reportsOpenFailure() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    when(repository.openFileStream(any(), anyString()))
        .thenThrow(new java.io.IOException("connection lost"));
    MediaStreamManager manager = directManager(repository);

    Result result = startAndWait(manager, connection());
    assertNull(result.uri);
    assertNotNull(result.error);
    assertFalse(result.error.isEmpty());
  }

  @Test
  public void startStream_cancelDuringPreparationDoesNotPublishOrCloseTwice() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    FakeSmbFileStream fakeStream = new FakeSmbFileStream(CONTENT);
    CountDownLatch openStarted = new CountDownLatch(1);
    CountDownLatch allowOpen = new CountDownLatch(1);
    when(repository.openFileStream(any(), anyString()))
        .thenAnswer(
            invocation -> {
              openStarted.countDown();
              assertTrue(allowOpen.await(5, TimeUnit.SECONDS));
              return fakeStream;
            });
    Context context = ApplicationProvider.getApplicationContext();
    ExecutorService background = Executors.newSingleThreadExecutor();
    manager = new MediaStreamManager(context, repository, background);

    AtomicReference<Uri> ready = new AtomicReference<>();
    AtomicReference<String> error = new AtomicReference<>();
    manager.startStream(
        connection(),
        videoFile("movie.mp4"),
        new MediaStreamManager.StartCallback() {
          @Override
          public void onReady(Uri uri, String mimeType) {
            ready.set(uri);
          }

          @Override
          public void onError(String message) {
            error.set(message);
          }
        });
    assertTrue(openStarted.await(5, TimeUnit.SECONDS));

    manager.cancelPreparation();
    allowOpen.countDown();
    assertTrue(fakeStream.closedLatch.await(5, TimeUnit.SECONDS));
    shadowOf(Looper.getMainLooper()).idle();

    assertNull(ready.get());
    assertNull(error.get());
    assertTrue(fakeStream.closed.get());
  }

  @Test
  public void openDescriptor_keepsStreamAlivePastIdleTimeoutAndReleasesOnlyHandle() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    FakeSmbFileStream fakeStream = new FakeSmbFileStream(CONTENT);
    when(repository.openFileStream(any(), anyString())).thenReturn(fakeStream);
    MediaStreamManager manager = directManager(repository);

    Result result = startAndWait(manager, connection());
    String token = MediaStreamProvider.tokenFromUri(result.uri);
    MediaStreamManager.Session session = manager.getStream(token);
    assertNotNull(session);
    assertTrue(session.openDescriptor());

    shadowOf(Looper.getMainLooper())
        .idleFor(Duration.ofMillis(MediaStreamManager.IDLE_TIMEOUT_MS + 60_000L));

    assertEquals(1, fakeStream.releaseHandleCount.get());
    assertFalse("Descriptor is open, so the session must stay alive", fakeStream.closed.get());
    assertNotNull(manager.getStream(token));

    session.releaseDescriptor();
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31));
    assertNotNull(manager.getStream(token));
    assertFalse(fakeStream.closed.get());

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(4));
    assertNotNull("Token stays valid for the session idle timeout", manager.getStream(token));
    assertFalse(fakeStream.closed.get());

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(45));
    assertNull(manager.getStream(token));
    assertTrue(fakeStream.closed.get());
  }

  @Test
  public void streamWithoutDescriptor_releasesHandleAfter30sAndKeepsTokenForFiveMinutes()
      throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    FakeSmbFileStream fakeStream = new FakeSmbFileStream(CONTENT);
    when(repository.openFileStream(any(), anyString())).thenReturn(fakeStream);
    MediaStreamManager manager = directManager(repository);

    Result result = startAndWait(manager, connection());
    String token = MediaStreamProvider.tokenFromUri(result.uri);
    assertNotNull(manager.getStream(token));

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(29));
    assertEquals(0, fakeStream.releaseHandleCount.get());
    assertNotNull(manager.getStream(token));
    assertFalse(fakeStream.closed.get());

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2));
    assertEquals(1, fakeStream.releaseHandleCount.get());
    assertNotNull("Token stays valid although the SMB handle was released", manager.getStream(token));
    assertFalse(fakeStream.closed.get());

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(4));
    assertNotNull(manager.getStream(token));
    assertFalse(fakeStream.closed.get());

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(45));
    assertNull(manager.getStream(token));
    assertTrue(fakeStream.closed.get());
  }

  @Test
  public void tokenStaysValidThroughPlayerStartupAndReopenDelay() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    FakeSmbFileStream fakeStream = new FakeSmbFileStream(CONTENT);
    when(repository.openFileStream(any(), anyString())).thenReturn(fakeStream);
    MediaStreamManager manager = directManager(repository);

    Result result = startAndWait(manager, connection());
    String token = MediaStreamProvider.tokenFromUri(result.uri);
    MediaStreamManager.Session session = manager.getStream(token);
    assertNotNull(session);

    // The player may sit in its setup screens or the chooser for minutes before opening.
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(90));
    assertEquals(1, fakeStream.releaseHandleCount.get());
    assertNotNull(manager.getStream(token));
    assertTrue(session.openDescriptor());

    byte[] buffer = new byte[4];
    assertEquals(4, session.read(0, buffer, 4));
    assertArrayEquals("0123".getBytes(StandardCharsets.UTF_8), buffer);
    session.releaseDescriptor();

    // The player can close the descriptor and open the same URI again after more than 30 s.
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(60));
    assertNotNull(manager.getStream(token));
    assertFalse(fakeStream.closed.get());
    assertTrue(session.openDescriptor());
    session.releaseDescriptor();

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31));
    assertNotNull(manager.getStream(token));
    assertFalse(fakeStream.closed.get());
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5));
    assertNull(manager.getStream(token));
    assertTrue(fakeStream.closed.get());
  }

  @Test
  public void descriptorRelease_schedulesHandleReleaseAfter30s() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    FakeSmbFileStream fakeStream = new FakeSmbFileStream(CONTENT);
    when(repository.openFileStream(any(), anyString())).thenReturn(fakeStream);
    MediaStreamManager manager = directManager(repository);

    Result result = startAndWait(manager, connection());
    String token = MediaStreamProvider.tokenFromUri(result.uri);
    MediaStreamManager.Session session = manager.getStream(token);
    assertNotNull(session);
    assertTrue(session.openDescriptor());

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(29));
    assertEquals(0, fakeStream.releaseHandleCount.get());

    session.releaseDescriptor();
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(29));
    assertEquals(0, fakeStream.releaseHandleCount.get());
    assertNotNull(manager.getStream(token));

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2));
    assertEquals(1, fakeStream.releaseHandleCount.get());
    assertNotNull(manager.getStream(token));
    assertFalse(fakeStream.closed.get());
  }

  /** What the manager told the keeper, in order. */
  private static java.util.List<String> recordKeeper(MediaStreamManager manager) {
    java.util.List<String> told = new java.util.ArrayList<>();
    manager.keeper =
        new MediaStreamManager.Keeper() {
          @Override
          public void keep(String fileName) {
            told.add("keep " + fileName);
          }

          @Override
          public void letGo() {
            told.add("let go");
          }
        };
    return told;
  }

  @Test
  public void processIsKeptAtWorkWhileAPlayerHoldsTheFile() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    when(repository.openFileStream(any(), anyString())).thenReturn(new FakeSmbFileStream(CONTENT));
    MediaStreamManager manager = directManager(repository);
    java.util.List<String> told = recordKeeper(manager);

    Result result = startAndWait(manager, connection());
    assertEquals("from the moment the stream is there", Arrays.asList("keep My movie.mp4"), told);

    MediaStreamManager.Session session =
        manager.getStream(MediaStreamProvider.tokenFromUri(result.uri));
    assertTrue(session.openDescriptor());
    // a film paused for longer than any timeout: the player still holds the file
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(20));
    assertEquals(Arrays.asList("keep My movie.mp4"), told);

    session.releaseDescriptor();
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(29));
    assertEquals("a player may open the file again in a moment", 1, told.size());

    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2));
    assertEquals(Arrays.asList("keep My movie.mp4", "let go"), told);
  }

  @Test
  public void aPlayerThatNeverOpensTheFile_processIsLetGoAfter30s() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    when(repository.openFileStream(any(), anyString())).thenReturn(new FakeSmbFileStream(CONTENT));
    MediaStreamManager manager = directManager(repository);
    java.util.List<String> told = recordKeeper(manager);

    startAndWait(manager, connection());
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31));

    assertEquals(Arrays.asList("keep My movie.mp4", "let go"), told);
  }

  @Test
  public void aPlayerThatComesBackLater_processIsKeptAgain() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    when(repository.openFileStream(any(), anyString())).thenReturn(new FakeSmbFileStream(CONTENT));
    MediaStreamManager manager = directManager(repository);
    java.util.List<String> told = recordKeeper(manager);

    Result result = startAndWait(manager, connection());
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31));
    MediaStreamManager.Session session =
        manager.getStream(MediaStreamProvider.tokenFromUri(result.uri));
    assertTrue(session.openDescriptor());

    assertEquals(Arrays.asList("keep My movie.mp4", "let go", "keep My movie.mp4"), told);
  }

  @Test
  public void closingTheStream_letsTheProcessGo() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    when(repository.openFileStream(any(), anyString())).thenReturn(new FakeSmbFileStream(CONTENT));
    MediaStreamManager manager = directManager(repository);
    java.util.List<String> told = recordKeeper(manager);

    Result result = startAndWait(manager, connection());
    manager.closeStream(result.uri);

    assertEquals(Arrays.asList("keep My movie.mp4", "let go"), told);
  }

  @Test
  public void aSecondFilmWhileThePlayerStillHoldsTheFirst_processStaysKept() throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    when(repository.openFileStream(any(), anyString()))
        .thenReturn(new FakeSmbFileStream(CONTENT), new FakeSmbFileStream(CONTENT));
    MediaStreamManager manager = directManager(repository);
    java.util.List<String> told = recordKeeper(manager);

    Result first = startAndWait(manager, connection());
    MediaStreamManager.Session held =
        manager.getStream(MediaStreamProvider.tokenFromUri(first.uri));
    assertTrue(held.openDescriptor());
    startAndWait(manager, connection());

    assertEquals("kept once, never let go in between", Arrays.asList("keep My movie.mp4"), told);

    manager.shutdown();
    assertEquals(Arrays.asList("keep My movie.mp4", "let go"), told);
  }
}
