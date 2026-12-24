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
import android.os.Looper;
import android.os.ProxyFileDescriptorCallback;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.data.repository.SmbRepository;
import java.io.FileNotFoundException;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;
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

  private static final class TestProvider extends MediaStreamProvider {
    private final MediaStreamManager manager;

    TestProvider(MediaStreamManager manager) {
      this.manager = manager;
    }

    @Override
    MediaStreamManager manager() {
      return manager;
    }
  }

  private static final class Prepared {
    final MediaStreamManager manager;
    final MediaStreamManager.StreamInfo info;

    Prepared(MediaStreamManager manager, MediaStreamManager.StreamInfo info) {
      this.manager = manager;
      this.info = info;
    }
  }

  private static Prepared prepareStream(Context context) throws Exception {
    SmbRepository repository = mock(SmbRepository.class);
    MediaStreamManagerTest.FakeSmbFileStream stream =
        new MediaStreamManagerTest.FakeSmbFileStream(CONTENT);
    when(repository.openFileStream(any(), anyString())).thenReturn(stream);
    MediaStreamManager manager = new MediaStreamManager(context, repository);
    SmbConnection connection = new SmbConnection();
    connection.setId("conn-1");
    SmbFileItem file =
        new SmbFileItem(
            "My movie.mp4",
            "Movies/My movie.mp4",
            SmbFileItem.Type.FILE,
            CONTENT.length,
            new Date());

    AtomicReference<MediaStreamManager.StreamInfo> infoRef = new AtomicReference<>();
    AtomicReference<String> errorRef = new AtomicReference<>();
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
    assertNull(errorRef.get());
    assertNotNull(infoRef.get());
    return new Prepared(manager, infoRef.get());
  }

  private static TestProvider attach(MediaStreamManager manager, Context context) {
    TestProvider provider = new TestProvider(manager);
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

    assertEquals("video/mp4", provider.getType(prepared.info.getUri()));

    try (Cursor cursor =
        provider.query(
            prepared.info.getUri(),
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
      provider.openFile(prepared.info.getUri(), "w");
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
    prepared.manager.stopActiveSession();
    provider.shutdown();
  }

  @Test
  public void callback_readsRequestedOffsetsAndRejectsWritesAndInvalidSizes() throws Exception {
    Context context = ApplicationProvider.getApplicationContext();
    Prepared prepared = prepareStream(context);
    String token = MediaStreamProvider.tokenFromUri(prepared.info.getUri());
    MediaStreamManager.StreamAccess access = prepared.manager.getStream(token);
    assertNotNull(access);

    ProxyFileDescriptorCallback callback = MediaStreamProvider.createCallback(access);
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
    prepared.manager.stopActiveSession();
  }
}
