package de.schliweb.sambalite.sync;

import static org.junit.Assert.assertEquals;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsContract.Document;
import androidx.test.core.app.ApplicationProvider;
import androidx.work.Data;
import androidx.work.ListenableWorker;
import androidx.work.testing.TestWorkerBuilder;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.repository.ConnectionRepositoryImpl;
import de.schliweb.sambalite.util.SambaContainer;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.Executors;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowStatFs;

/**
 * Two-way sync between two devices: a change another device made earlier, but uploaded later, than
 * this device's download of the old version must not be overwritten by that old version.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FolderSyncWorkerTwoWayTest {

  private static final String AUTHORITY = "de.schliweb.sambalite.test.twowaydocs";
  private static final Uri LOCAL_TREE = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root");

  @Rule public TemporaryFolder tmp = new TemporaryFolder();

  private Context context;
  private SambaContainer samba;
  private SyncActionLog actionLog;

  @Before
  public void setUp() throws Exception {
    context = ApplicationProvider.getApplicationContext();
    context.getSharedPreferences("sambalite_sync_configs", Context.MODE_PRIVATE).edit().clear().commit();
    context.getSharedPreferences("sambalite_connections", Context.MODE_PRIVATE).edit().clear().commit();
    actionLog = new SyncActionLog(context);
    actionLog.clear();

    int blocks = (int) (512L * 1024 * 1024 / 4096);
    ShadowStatFs.registerStats(context.getFilesDir().getPath(), blocks + 10, blocks, blocks);
    ShadowStatFs.registerStats(
        Environment.getExternalStorageDirectory().getPath(), blocks + 10, blocks, blocks);
    FileFolderProvider.dir = tmp.newFolder("device-b");
    Robolectric.buildContentProvider(FileFolderProvider.class).create(AUTHORITY);

    samba =
        new SambaContainer()
            .withUsername("testuser")
            .withPassword("testpassword")
            .withDomain("WORKGROUP")
            .withShare("testshare", "/testshare");
    samba.start();
  }

  @After
  public void tearDown() {
    if (samba != null) {
      samba.stop();
    }
  }

  @Test
  public void anOlderChangeFromAnotherDeviceIsNotOverwrittenByTheDownloadedOldVersion()
      throws Exception {
    long hourAgo = System.currentTimeMillis() / 1000 - 3600;
    serverFile("old version", hourAgo);
    saveConnection();
    saveConfig();

    // Device B downloads the old version; its copy carries the time of the download
    assertEquals(actionLog.getEntries().toString(), ListenableWorker.Result.success(), runWorker());
    File local = new File(FileFolderProvider.dir, "notes.txt");
    assertEquals("old version", read(local));
    long downloadedAt = local.lastModified() / 1000;

    // Device A changed the file a minute before B's download and uploads it only now
    serverFile("change from device A", downloadedAt - 60);

    assertEquals(actionLog.getEntries().toString(), ListenableWorker.Result.success(), runWorker());

    assertEquals("change from device A", serverContent());
    assertEquals("change from device A", read(local));
  }

  private void serverFile(String content, long epochSeconds) throws Exception {
    samba.execInContainer(
        "sh",
        "-c",
        "mkdir -p /testshare/docs && printf '%s' '"
            + content
            + "' > /testshare/docs/notes.txt && touch -d @"
            + epochSeconds
            + " /testshare/docs/notes.txt && chmod -R 777 /testshare/docs");
  }

  private String serverContent() throws Exception {
    return samba.execInContainer("cat", "/testshare/docs/notes.txt").getStdout();
  }

  private static String read(File file) throws IOException {
    return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
  }

  private void saveConnection() {
    SmbConnection connection = new SmbConnection();
    connection.setId("conn1");
    connection.setName("NAS");
    connection.setServer(samba.getHost());
    connection.setPort(samba.getPort());
    connection.setShare("testshare");
    connection.setUsername(samba.getUsername());
    connection.setPassword(samba.getPassword());
    connection.setDomain(samba.getDomain());
    new ConnectionRepositoryImpl(context).saveConnection(connection);
  }

  private void saveConfig() {
    SyncConfig config = new SyncConfig();
    config.setId("config1");
    config.setConnectionId("conn1");
    config.setEnabled(true);
    config.setDirection(SyncDirection.BIDIRECTIONAL);
    config.setLocalFolderUri(LOCAL_TREE.toString());
    config.setLocalFolderDisplayName("Local");
    config.setRemotePath("/docs");
    new SyncRepository(context).saveSyncConfig(config);
  }

  private ListenableWorker.Result runWorker() throws Exception {
    FolderSyncWorker worker =
        TestWorkerBuilder.from(context, FolderSyncWorker.class, Executors.newSingleThreadExecutor())
            .setInputData(
                new Data.Builder().putString(FolderSyncWorker.KEY_SYNC_CONFIG_ID, "config1").build())
            .build();
    // Off the main thread, like WorkManager: Room refuses queries on the main thread
    return Executors.newSingleThreadExecutor().submit(worker::doWork).get();
  }

  /**
   * A local folder of plain files. Like many SAF providers it cannot set a file's time: a written
   * file keeps the time it was written. A plain {@link ContentProvider}, since Robolectric rejects
   * queries on a {@code DocumentsProvider}.
   */
  public static class FileFolderProvider extends ContentProvider {
    static File dir;

    @Override
    public boolean onCreate() {
      return true;
    }

    @Override
    public Cursor query(
        Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
      String[] columns =
          projection != null
              ? projection
              : new String[] {
                Document.COLUMN_DOCUMENT_ID,
                Document.COLUMN_DISPLAY_NAME,
                Document.COLUMN_MIME_TYPE,
                Document.COLUMN_SIZE,
                Document.COLUMN_LAST_MODIFIED,
                Document.COLUMN_FLAGS
              };
      MatrixCursor cursor = new MatrixCursor(columns);
      if (uri.getPath().endsWith("/children")) {
        File[] files = dir.listFiles();
        if (files != null) {
          for (File file : files) {
            addRow(cursor, "root/" + file.getName(), file);
          }
        }
      } else {
        String id = DocumentsContract.getDocumentId(uri);
        File file = file(id);
        if (file.exists()) {
          addRow(cursor, id, file);
        }
      }
      return cursor;
    }

    private static void addRow(MatrixCursor cursor, String id, File file) {
      MatrixCursor.RowBuilder row = cursor.newRow();
      row.add(Document.COLUMN_DOCUMENT_ID, id);
      row.add(Document.COLUMN_DISPLAY_NAME, file.equals(dir) ? "Local" : file.getName());
      row.add(
          Document.COLUMN_MIME_TYPE, file.isDirectory() ? Document.MIME_TYPE_DIR : "text/plain");
      row.add(Document.COLUMN_SIZE, file.length());
      row.add(Document.COLUMN_LAST_MODIFIED, file.lastModified());
      row.add(
          Document.COLUMN_FLAGS, Document.FLAG_SUPPORTS_WRITE | Document.FLAG_DIR_SUPPORTS_CREATE);
    }

    private static File file(String documentId) {
      return "root".equals(documentId)
          ? dir
          : new File(dir, documentId.substring("root/".length()));
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
      if (mode.contains("r") && mode.contains("w")) {
        throw new FileNotFoundException("this provider cannot set a file's time");
      }
      return ParcelFileDescriptor.open(
          file(DocumentsContract.getDocumentId(uri)), ParcelFileDescriptor.parseMode(mode));
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
      if (!"android:createDocument".equals(method)) {
        return null;
      }
      String name = extras.getString(Document.COLUMN_DISPLAY_NAME);
      try {
        if (!new File(dir, name).createNewFile()) {
          return null;
        }
      } catch (IOException e) {
        return null;
      }
      Bundle out = new Bundle();
      out.putParcelable("uri", DocumentsContract.buildDocumentUriUsingTree(LOCAL_TREE, "root/" + name));
      return out;
    }

    @Override
    public String getType(Uri uri) {
      return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
      return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
      return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
      return 0;
    }
  }
}
