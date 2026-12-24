package de.schliweb.sambalite.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.provider.DocumentsContract;
import androidx.test.core.app.ApplicationProvider;
import androidx.work.Data;
import androidx.work.ListenableWorker;
import androidx.work.testing.TestWorkerBuilder;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.repository.ConnectionRepositoryImpl;
import java.io.IOException;
import java.net.ServerSocket;
import java.util.concurrent.Executors;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowStatFs;

/**
 * A scheduled sync that fails waits on its own and does not hold back the others: the periodic run
 * no longer asks WorkManager for a retry, whose wait grows to five hours for every sync.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SyncRetryDelayTest {

  private static final String AUTHORITY = "de.schliweb.sambalite.test.syncdocs";
  private static final long MINUTE = 60_000L;
  private static final long HOUR = 60 * MINUTE;

  private Context context;
  private SyncRetryDelay delay;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    for (String prefs :
        new String[] {
          "sambalite_sync_configs", "sambalite_connections", "sync_run_history", SyncRetryDelay.PREFS
        }) {
      context.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit().clear().commit();
    }
    delay = new SyncRetryDelay(context);
  }

  @Test
  public void theWaitDoublesFromAQuarterOfAnHourUpToTheSyncsOwnInterval() {
    assertEquals(0, SyncRetryDelay.delayMs(0, 6 * HOUR));
    assertEquals(15 * MINUTE, SyncRetryDelay.delayMs(1, 6 * HOUR));
    assertEquals(30 * MINUTE, SyncRetryDelay.delayMs(2, 6 * HOUR));
    assertEquals(4 * HOUR, SyncRetryDelay.delayMs(5, 6 * HOUR));
    assertEquals(6 * HOUR, SyncRetryDelay.delayMs(6, 6 * HOUR));
    assertEquals(6 * HOUR, SyncRetryDelay.delayMs(1000, 6 * HOUR));
    // a 15-minute sync is tried at every periodic run, as when it works
    assertEquals(15 * MINUTE, SyncRetryDelay.delayMs(7, 15 * MINUTE));
  }

  @Test
  public void aSuccessEndsTheWait() {
    delay.failed("a", 1_000);
    delay.failed("a", 2_000);
    assertEquals(2_000 + 30 * MINUTE, delay.retryAt("a", 6 * HOUR));
    assertEquals(0, delay.retryAt("b", 6 * HOUR));

    delay.succeeded("a");

    assertEquals(0, delay.retryAt("a", 6 * HOUR));
    assertEquals(0, delay.failures("a"));
  }

  @Test
  public void aPeriodicRunWithAFailedSyncSucceedsAndThatSyncWaits() throws Exception {
    saveFailingSync(6 * 60);

    ListenableWorker.Result first = run(null);

    // no retry: WorkManager would hold back every other sync with it
    assertEquals(ListenableWorker.Result.success(), first);
    assertEquals(1, delay.failures("config1"));
    assertEquals(1, runs());

    // the next periodic run, a quarter of an hour later, leaves it out while it waits
    run(null);
    assertEquals(1, delay.failures("config1"));
    assertEquals(1, runs());

    // once the wait is over it is tried again, and waits twice as long after that
    context
        .getSharedPreferences(SyncRetryDelay.PREFS, Context.MODE_PRIVATE)
        .edit()
        .putLong("failed_at_config1", System.currentTimeMillis() - 16 * MINUTE)
        .commit();
    run(null);
    assertEquals(2, delay.failures("config1"));
    assertEquals(2, runs());
    assertTrue(delay.retryAt("config1", 6 * HOUR) - System.currentTimeMillis() > 29 * MINUTE);
  }

  @Test
  public void aSyncNowThatFailsIsStillRetried() throws Exception {
    saveFailingSync(6 * 60);

    assertEquals(ListenableWorker.Result.retry(), run("config1"));
  }

  private ListenableWorker.Result run(String configId) {
    Data.Builder input = new Data.Builder();
    if (configId != null) {
      input.putString(FolderSyncWorker.KEY_SYNC_CONFIG_ID, configId);
    }
    return TestWorkerBuilder.from(context, FolderSyncWorker.class, Executors.newSingleThreadExecutor())
        .setInputData(input.build())
        .build()
        .doWork();
  }

  private int runs() {
    return new SyncRunHistoryStore(context).getHistory("config1").size();
  }

  /** A sync whose server refuses the connection, as one that is switched off. */
  private void saveFailingSync(int intervalMinutes) throws IOException {
    int blocks = (int) (512L * 1024 * 1024 / 4096);
    ShadowStatFs.registerStats(context.getFilesDir().getPath(), blocks + 10, blocks, blocks);
    ShadowStatFs.registerStats(
        Environment.getExternalStorageDirectory().getPath(), blocks + 10, blocks, blocks);
    Robolectric.buildContentProvider(FolderSyncWorkerPortTest.EmptyFolderProvider.class)
        .create(AUTHORITY);

    SmbConnection connection = new SmbConnection();
    connection.setId("conn1");
    connection.setName("NAS");
    connection.setServer("127.0.0.1");
    connection.setPort(closedPort());
    connection.setShare("share");
    connection.setUsername("user");
    connection.setPassword("secret");
    connection.setDomain("");
    new ConnectionRepositoryImpl(context).saveConnection(connection);

    SyncConfig config = new SyncConfig();
    config.setId("config1");
    config.setConnectionId("conn1");
    config.setEnabled(true);
    config.setIntervalMinutes(intervalMinutes);
    config.setDirection(SyncDirection.LOCAL_TO_REMOTE);
    Uri tree = DocumentsContract.buildTreeDocumentUri(AUTHORITY, "root");
    config.setLocalFolderUri(tree.toString());
    config.setLocalFolderDisplayName("Local");
    config.setRemotePath("/never-created");
    new SyncRepository(context).saveSyncConfig(config);
  }

  private static int closedPort() throws IOException {
    try (ServerSocket socket = new ServerSocket(0)) {
      return socket.getLocalPort();
    }
  }
}
