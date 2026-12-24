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
import java.util.Arrays;
import java.util.Date;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests stream preparation, content URI creation and random-offset reads. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MediaStreamManagerTest {

  private static final byte[] CONTENT =
      "0123456789abcdefghijklmnopqrstuvwxyz".getBytes(StandardCharsets.UTF_8);

  static final class FakeSmbFileStream implements SmbFileStream {
    final byte[] data;
    final AtomicBoolean closed = new AtomicBoolean();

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
    public void close() {
      closed.set(true);
    }
  }

  private static SmbFileItem videoFile(String name) {
    return new SmbFileItem(
        name, "Movies/" + name, SmbFileItem.Type.FILE, CONTENT.length, new Date());
  }

  private static MediaStreamManager.StreamInfo awaitStream(
      MediaStreamManager manager,
      SmbConnection connection,
      SmbFileItem file,
      AtomicReference<String> errorRef)
      throws Exception {
    AtomicReference<MediaStreamManager.StreamInfo> infoRef = new AtomicReference<>();
    manager.startStream(
        connection,
        file,
        new MediaStreamManager.StartCallback() {
          @Override
          public void onReady(MediaStreamManager.StreamInfo info) {
            infoRef.set(info);
          }

          @Override
          public void onError(String message) {
            errorRef.set(message);
          }
        });
    long deadline = System.currentTimeMillis() + 3000;
    while (System.currentTimeMillis() < deadline) {
      shadowOf(Looper.getMainLooper()).idle();
      if (infoRef.get() != null || errorRef.get() != null) {
        break;
      }
      Thread.sleep(10);
    }
    shadowOf(Looper.getMainLooper()).idle();
    return infoRef.get();
  }

  @Test
  public void startStream_publishesContentUriAndServesReadsAtOffsets() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    SmbRepository repository = mock(SmbRepository.class);
    FakeSmbFileStream fakeStream = new FakeSmbFileStream(CONTENT);
    when(repository.openFileStream(any(), anyString())).thenReturn(fakeStream);
    MediaStreamManager manager = new MediaStreamManager(context, repository);
    SmbConnection connection = new SmbConnection();
    connection.setId("conn-1");

    AtomicReference<String> errorRef = new AtomicReference<>();
    MediaStreamManager.StreamInfo info =
        awaitStream(manager, connection, videoFile("My movie.mp4"), errorRef);
    assertNull(errorRef.get());
    assertNotNull(info);
    assertEquals("video/mp4", info.getMimeType());

    Uri uri = info.getUri();
    assertEquals("content", uri.getScheme());
    assertEquals(context.getPackageName() + ".streamprovider", uri.getAuthority());
    String token = MediaStreamProvider.tokenFromUri(uri);
    assertNotNull(token);
    assertFalse(token.isEmpty());
    assertEquals(uri.getPathSegments().get(1), token);

    MediaStreamManager.StreamAccess access = manager.getStream(token);
    assertNotNull(access);
    assertEquals("My movie.mp4", access.getFileName());
    assertEquals("video/mp4", access.getMimeType());
    assertEquals(CONTENT.length, access.getSize());

    byte[] buffer = new byte[8];
    assertEquals(5, access.read(10, buffer, 5));
    assertArrayEquals("abcde".getBytes(StandardCharsets.UTF_8), Arrays.copyOf(buffer, 5));

    assertNull(manager.getStream("wrong-token"));
    manager.stopActiveSession();
    assertNull(manager.getStream(token));
  }

  @Test
  public void startStream_closesPreviousStreamWhenReplaced() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    SmbRepository repository = mock(SmbRepository.class);
    FakeSmbFileStream first = new FakeSmbFileStream(CONTENT);
    FakeSmbFileStream second = new FakeSmbFileStream(CONTENT);
    when(repository.openFileStream(any(), anyString())).thenReturn(first, second);
    MediaStreamManager manager = new MediaStreamManager(context, repository);
    SmbConnection connection = new SmbConnection();
    connection.setId("conn-1");

    MediaStreamManager.StreamInfo firstInfo =
        awaitStream(manager, connection, videoFile("one.mp4"), new AtomicReference<>());
    assertNotNull(firstInfo);
    String firstToken = MediaStreamProvider.tokenFromUri(firstInfo.getUri());
    assertNotNull(manager.getStream(firstToken));

    MediaStreamManager.StreamInfo secondInfo =
        awaitStream(manager, connection, videoFile("two.mp4"), new AtomicReference<>());
    assertNotNull(secondInfo);
    assertNull(manager.getStream(firstToken));
    String secondToken = MediaStreamProvider.tokenFromUri(secondInfo.getUri());
    assertNotNull(manager.getStream(secondToken));

    long deadline = System.currentTimeMillis() + 3000;
    while (!first.closed.get() && System.currentTimeMillis() < deadline) {
      Thread.sleep(10);
    }
    assertTrue(first.closed.get());
    assertFalse(second.closed.get());
    manager.stopActiveSession();
  }

  @Test
  public void startStream_reportsOpenFailure() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    SmbRepository repository = mock(SmbRepository.class);
    when(repository.openFileStream(any(), anyString()))
        .thenThrow(new java.io.IOException("connection lost"));
    MediaStreamManager manager = new MediaStreamManager(context, repository);
    SmbConnection connection = new SmbConnection();
    connection.setId("conn-1");

    AtomicReference<String> errorRef = new AtomicReference<>();
    MediaStreamManager.StreamInfo info =
        awaitStream(manager, connection, videoFile("movie.mp4"), errorRef);
    assertNull(info);
    assertNotNull(errorRef.get());
    assertFalse(errorRef.get().isEmpty());
  }
}
