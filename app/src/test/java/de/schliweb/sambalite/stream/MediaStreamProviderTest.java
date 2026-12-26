package de.schliweb.sambalite.stream;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.OsConstants;
import androidx.annotation.NonNull;
import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.data.repository.SmbFileStream;
import de.schliweb.sambalite.data.repository.SmbRepository;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests content URI handling, metadata queries and the proxy file descriptor callback. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class MediaStreamProviderTest {

  private static final byte[] CONTENT =
      "0123456789abcdefghijklmnopqrstuvwxyz".getBytes(StandardCharsets.UTF_8);

  private MediaStreamManager manager;
  private TestProvider provider;

  @After
  public void tearDown() {
    if (provider != null) {
      provider.shutdown();
    }
    if (manager != null) {
      manager.shutdown();
    }
  }

  private static final class TestProvider extends MediaStreamProvider {
    private final MediaStreamManager manager;
    ProxyFileDescriptorCallback lastCallback;
    boolean failOpen;

    TestProvider(MediaStreamManager manager) {
      this.manager = manager;
    }

    @Override
    MediaStreamManager manager() {
      return manager;
    }

    @Override
    ParcelFileDescriptor openProxyFileDescriptor(
        @NonNull StorageManager storageManager,
        @NonNull ProxyFileDescriptorCallback callback,
        @NonNull Handler handler)
        throws IOException {
      if (failOpen) {
        throw new IOException("proxy unavailable");
      }
      lastCallback = callback;
      File file = File.createTempFile("stream-provider-test", ".bin");
      file.deleteOnExit();
      return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
    }
  }

  private static final class Prepared {
    final MediaStreamManager manager;
    final Uri uri;

    Prepared(MediaStreamManager manager, Uri uri) {
      this.manager = manager;
      this.uri = uri;
    }
  }

  private Prepared prepareStream(Context context) throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    MediaStreamManagerTest.FakeSmbFileStream stream =
        new MediaStreamManagerTest.FakeSmbFileStream(CONTENT);
    when(repository.openFileStream(any(), anyString())).thenReturn(stream);
    manager = new MediaStreamManager(context, repository, Runnable::run);
    SmbConnection connection = new SmbConnection();
    connection.setId("conn-1");
    SmbFileItem file =
        new SmbFileItem(
            "My movie.mp4",
            "Movies/My movie.mp4",
            SmbFileItem.Type.FILE,
            CONTENT.length,
            new Date());

    AtomicReference<Uri> uriRef = new AtomicReference<>();
    AtomicReference<String> errorRef = new AtomicReference<>();
    manager.startStream(
        connection,
        file,
        new MediaStreamManager.StartCallback() {
          @Override
          public void onReady(Uri uri, String mimeType) {
            uriRef.set(uri);
          }

          @Override
          public void onError(String message) {
            errorRef.set(message);
          }
        });
    shadowOf(Looper.getMainLooper()).idle();
    assertNull(errorRef.get());
    assertNotNull(uriRef.get());
    return new Prepared(manager, uriRef.get());
  }

  private TestProvider attach(MediaStreamManager manager, Context context) {
    provider = new TestProvider(manager);
    ProviderInfo info = new ProviderInfo();
    info.authority = context.getPackageName() + ".streamprovider";
    provider.attachInfo(context, info);
    return provider;
  }

  @Test
  public void uriHelpers_buildAndParseTokensAndRejectOtherPaths() {
    Context context = ApplicationProvider.getApplicationContext();
    Uri uri = MediaStreamProvider.buildUri(context, "token123", "My movie.mp4");
    assertEquals(context.getPackageName() + ".streamprovider", uri.getAuthority());
    assertEquals("token123", MediaStreamProvider.tokenFromUri(uri));
    assertNull(MediaStreamProvider.tokenFromUri(null));
    assertNull(MediaStreamProvider.tokenFromUri(Uri.parse("content://x/other/token")));
    assertNull(MediaStreamProvider.tokenFromUri(Uri.parse("content://x/video")));
  }

  @Test
  public void provider_queryAndGetTypeUseActiveStream() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Prepared prepared = prepareStream(context);
    TestProvider provider = attach(prepared.manager, context);

    assertEquals("video/mp4", provider.getType(prepared.uri));

    try (Cursor cursor =
        provider.query(
            prepared.uri,
            new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE},
            null,
            null,
            null)) {
      assertNotNull(cursor);
      assertTrue(cursor.moveToFirst());
      assertEquals("My movie.mp4", cursor.getString(0));
      assertEquals(CONTENT.length, cursor.getLong(1));
      assertFalse(cursor.moveToNext());
    }

    assertNull(provider.getType(Uri.parse("content://wrong/video/token/name.mp4")));
    assertNull(
        provider.query(
            MediaStreamProvider.buildUri(context, "wrong-token", "name.mp4"),
            null,
            null,
            null,
            null));

    try {
      provider.openFile(prepared.uri, "w");
      fail("write mode must be rejected");
    } catch (FileNotFoundException expected) {
      // expected
    }
    try {
      provider.openFile(Uri.parse("content://wrong/video/token/name.mp4"), "r");
      fail("unknown token must be rejected");
    } catch (FileNotFoundException expected) {
      // expected
    }
  }

  @Test
  public void openFile_readSuccessPathOpensDescriptorAndReleaseKeepsTokenValid()
      throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Prepared prepared = prepareStream(context);
    TestProvider provider = attach(prepared.manager, context);

    try (ParcelFileDescriptor descriptor = provider.openFile(prepared.uri, "r")) {
      assertNotNull(descriptor);
      assertNotNull(provider.lastCallback);
      String token = MediaStreamProvider.tokenFromUri(prepared.uri);
      assertNotNull(prepared.manager.getStream(token));

      // The open descriptor keeps the session alive beyond the idle timeout and grace period.
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(40));
      assertNotNull(prepared.manager.getStream(token));

      provider.lastCallback.onRelease();
      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31));
      assertNotNull(
          "Token stays valid after the SMB handle is released", prepared.manager.getStream(token));

      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(4));
      assertNotNull("Still inside the session idle timeout", prepared.manager.getStream(token));

      shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(45));
      assertNull("Active stream is gone after the session idle timeout", manager.getStream(token));
    }
  }

  @Test
  public void openFile_failureReleasesDescriptorCount() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Prepared prepared = prepareStream(context);
    TestProvider provider = attach(prepared.manager, context);
    provider.failOpen = true;

    try {
      provider.openFile(prepared.uri, "r");
      fail("proxy open failure must be reported");
    } catch (FileNotFoundException expected) {
      // expected
    }

    String token = MediaStreamProvider.tokenFromUri(prepared.uri);
    MediaStreamManager.Session session = manager.getStream(token);
    assertNotNull(session);
    assertEquals("Failed open must not leak a descriptor count", 0, session.openDescriptors);
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(31));
    assertNotNull("Token stays valid after the failed open", manager.getStream(token));
    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMinutes(5));
    assertNull(manager.getStream(token));
  }

  @Test
  public void callback_readsRequestedOffsetsAndRejectsWritesAndInvalidSizes() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Prepared prepared = prepareStream(context);
    String token = MediaStreamProvider.tokenFromUri(prepared.uri);
    MediaStreamManager.Session session = prepared.manager.getStream(token);
    assertNotNull(session);

    ProxyFileDescriptorCallback callback = MediaStreamProvider.createCallback(session);
    assertEquals(CONTENT.length, callback.onGetSize());

    byte[] buffer = new byte[8];
    int read = callback.onRead(10, 5, buffer);
    assertEquals(5, read);
    assertArrayEquals(
        "abcde".getBytes(StandardCharsets.UTF_8), java.util.Arrays.copyOf(buffer, read));

    assertEquals(0, callback.onRead(CONTENT.length + 10, 5, buffer));

    try {
      callback.onRead(0, buffer.length + 1, buffer);
      fail("oversized read must fail");
    } catch (ErrnoException expected) {
      // expected
    }

    try {
      callback.onWrite(0, 1, new byte[1]);
      fail("write must fail");
    } catch (ErrnoException expected) {
      // expected
    }

    callback.onFsync();
    callback.onRelease();
  }

  @Test
  public void callback_readFailureThrowsEio() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Prepared prepared = prepareStream(context);
    String token = MediaStreamProvider.tokenFromUri(prepared.uri);
    MediaStreamManager.Session session = prepared.manager.getStream(token);
    assertNotNull(session);

    MediaStreamManager.Session failingSession =
        prepared.manager
        .new Session(
            "failing",
            "broken.mp4",
            "video/mp4",
            new SmbFileStream() {
              @Override
              public long getSize() {
                return 10;
              }

              @Override
              public int read(long offset, byte[] buffer, int length) throws IOException {
                throw new IOException("network lost");
              }

              @Override
              public void releaseHandle() {}

              @Override
              public void close() {}
            },
            prepared.uri);
    ProxyFileDescriptorCallback callback = MediaStreamProvider.createCallback(failingSession);
    try {
      callback.onRead(0, 4, new byte[4]);
      fail("read failure must fail");
    } catch (ErrnoException expected) {
      assertEquals(OsConstants.EIO, expected.errno);
    }
    assertNotNull(session);
  }
}
