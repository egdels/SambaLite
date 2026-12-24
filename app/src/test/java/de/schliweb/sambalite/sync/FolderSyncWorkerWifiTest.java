package de.schliweb.sambalite.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.os.Environment;
import androidx.work.ListenableWorker;
import androidx.work.NetworkType;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.testing.SynchronousExecutor;
import androidx.work.testing.WorkManagerTestInitHelper;
import androidx.test.core.app.ApplicationProvider;
import androidx.work.testing.TestWorkerBuilder;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.repository.ConnectionRepositoryImpl;
import java.util.List;
import java.util.concurrent.Executors;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowStatFs;

/**
 * Tests for the WiFi connection check in FolderSyncWorker.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FolderSyncWorkerWifiTest {

  private FolderSyncWorker worker;
  private ConnectivityManager connectivityManager;

  @Before
  public void setUp() {
    Context context = ApplicationProvider.getApplicationContext();
    // Clear existing data from SharedPreferences to ensure clean state
    context.getSharedPreferences("sambalite_sync_configs", Context.MODE_PRIVATE).edit().clear().commit();
    context.getSharedPreferences("sambalite_connections", Context.MODE_PRIVATE).edit().clear().commit();
    context.getSharedPreferences("sambalite_sync_state", Context.MODE_PRIVATE).edit().clear().commit();
    context.getSharedPreferences("sync_run_history", Context.MODE_PRIVATE).edit().clear().commit();

    worker =
        TestWorkerBuilder.from(context, FolderSyncWorker.class, Executors.newSingleThreadExecutor())
            .build();
    connectivityManager = (ConnectivityManager) context.getSystemService(Context.CONNECTIVITY_SERVICE);
  }

  @Test
  public void isConnectedToWifi_noActiveNetwork_returnsFalse() {
    shadowOf(connectivityManager).setActiveNetworkInfo(null);
    assertFalse(worker.isConnectedToWifi());
  }

  @Test
  public void isConnectedToWifi_wifiConnected_returnsTrue() {
    NetworkCapabilities nc = ShadowNetworkCapabilities.newInstance();
    shadowOf(nc).addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
    shadowOf(connectivityManager).setNetworkCapabilities(connectivityManager.getActiveNetwork(), nc);

    assertTrue(worker.isConnectedToWifi());
  }

  @Test
  public void isConnectedToWifi_cellularConnected_returnsFalse() {
    NetworkCapabilities nc = ShadowNetworkCapabilities.newInstance();
    shadowOf(nc).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
    shadowOf(connectivityManager).setNetworkCapabilities(connectivityManager.getActiveNetwork(), nc);

    assertFalse(worker.isConnectedToWifi());
  }

  @Test
  public void doWork_wifiOnly_noWifi_skipsSync() {
    saveConnectionAndConfig(true);
    useCellular();

    // Skipped configs count as done; an attempted sync would fail (no local folder) and retry.
    // The result tells the UI that nothing was synced because of the WiFi restriction.
    ListenableWorker.Result result = runManualSync();
    assertTrue(result instanceof ListenableWorker.Result.Success);
    assertTrue(result.getOutputData().getBoolean(FolderSyncWorker.KEY_SKIPPED_WIFI_ONLY, false));

    // #50: the skip is stored, so the System Monitor can tell why the sync did not run
    SyncRunResult latest =
        new SyncRunHistoryStore(ApplicationProvider.getApplicationContext()).getLatest("config1");
    assertNotNull(latest);
    assertEquals(SyncRunResult.Status.SKIPPED_NO_WIFI, latest.getStatus());
  }

  @Test
  public void doWork_wifiOnly_noWifi_ignoreWifiOnly_attemptsSync() {
    saveConnectionAndConfig(true);
    useCellular();

    // "Sync once over mobile data" from the System Monitor (#50)
    androidx.work.Data inputData =
        new androidx.work.Data.Builder()
            .putString(FolderSyncWorker.KEY_SYNC_CONFIG_ID, "config1")
            .putBoolean(FolderSyncWorker.KEY_IGNORE_WIFI_ONLY, true)
            .build();
    FolderSyncWorker w =
        TestWorkerBuilder.from(
                ApplicationProvider.getApplicationContext(),
                FolderSyncWorker.class,
                Executors.newSingleThreadExecutor())
            .setInputData(inputData)
            .build();
    ListenableWorker.Result result = w.doWork();
    assertTrue(result instanceof ListenableWorker.Result.Failure);
    assertNotNull(result.getOutputData().getString(FolderSyncWorker.KEY_LOCAL_FOLDER_MISSING));
  }

  @Test
  public void doWork_withoutWifiOnly_noWifi_attemptsSync() {
    saveConnectionAndConfig(false);
    useCellular();

    // Control for the test above: the same config without wifiOnly is attempted. Its local folder
    // does not exist, which retrying cannot fix: the "Sync Now" fails for good and names the
    // config, instead of being retried forever.
    ListenableWorker.Result result = runManualSync();
    assertTrue(result instanceof ListenableWorker.Result.Failure);
    assertNotNull(result.getOutputData().getString(FolderSyncWorker.KEY_LOCAL_FOLDER_MISSING));

    // #50: the failed run is stored with its cause, although the last-sync time does not move
    SyncRunResult latest =
        new SyncRunHistoryStore(ApplicationProvider.getApplicationContext()).getLatest("config1");
    assertNotNull(latest);
    assertEquals(SyncRunResult.Status.FAILED, latest.getStatus());
    assertEquals(SyncErrorCategory.LOCAL_FOLDER_MISSING, latest.getFailureCategory());
  }

  @Test
  public void doWork_connectionGone_failsForGoodAndNamesTheCause() {
    saveConnectionAndConfig(false);
    // As after a restored backup: the sync is there, its connection is not.
    Context context = ApplicationProvider.getApplicationContext();
    new ConnectionRepositoryImpl(context).deleteConnection("conn1");

    ListenableWorker.Result result = runManualSync();
    assertTrue(result instanceof ListenableWorker.Result.Failure);
    assertNotNull(result.getOutputData().getString(FolderSyncWorker.KEY_CONNECTION_MISSING));

    SyncRunResult latest = new SyncRunHistoryStore(context).getLatest("config1");
    assertNotNull(latest);
    assertEquals(SyncRunResult.Status.FAILED, latest.getStatus());
    assertEquals(SyncErrorCategory.CONNECTION_MISSING, latest.getFailureCategory());
  }

  /**
   * #54: a daily WiFi-only sync whose periodic run finds no WiFi waits for WiFi, not for the next
   * day: one catch-up run is queued for an unmetered network.
   */
  @Test
  public void periodicRun_wifiOnlySkipped_queuesACatchUpForWifi() throws Exception {
    WorkManager workManager = initWorkManager();
    saveConnectionAndConfig(true, 24 * 60);
    useCellular();

    ListenableWorker.Result result = runPeriodic(false);

    assertTrue(result.getOutputData().getBoolean(FolderSyncWorker.KEY_SKIPPED_WIFI_ONLY, false));
    List<WorkInfo> queued =
        workManager.getWorkInfosForUniqueWork(SyncManager.WIFI_CATCH_UP_WORK_NAME).get();
    assertEquals(1, queued.size());
    assertEquals(WorkInfo.State.ENQUEUED, queued.get(0).getState());
    assertEquals(NetworkType.UNMETERED, queued.get(0).getConstraints().getRequiredNetworkType());
  }

  /** The catch-up run itself queues no further one, so a non-WiFi unmetered network loops not. */
  @Test
  public void catchUpRun_wifiOnlySkippedAgain_queuesNoFurtherCatchUp() throws Exception {
    WorkManager workManager = initWorkManager();
    saveConnectionAndConfig(true, 24 * 60);
    useCellular();

    runPeriodic(true);

    assertTrue(
        workManager.getWorkInfosForUniqueWork(SyncManager.WIFI_CATCH_UP_WORK_NAME).get().isEmpty());
  }

  @After
  public void tearDown() {
    // Close the test WorkManager's in-memory database, otherwise CloseGuard reports a leak. A
    // no-op in tests that did not open one.
    WorkManagerTestInitHelper.closeWorkDatabase();
  }

  private static WorkManager initWorkManager() {
    Context context = ApplicationProvider.getApplicationContext();
    WorkManagerTestInitHelper.initializeTestWorkManager(
        context,
        new androidx.work.Configuration.Builder()
            .setExecutor(new SynchronousExecutor())
            .build());
    return WorkManager.getInstance(context);
  }

  private ListenableWorker.Result runPeriodic(boolean catchUp) {
    FolderSyncWorker periodic =
        TestWorkerBuilder.from(
                ApplicationProvider.getApplicationContext(),
                FolderSyncWorker.class,
                Executors.newSingleThreadExecutor())
            .setInputData(
                new androidx.work.Data.Builder()
                    .putBoolean(FolderSyncWorker.KEY_WIFI_CATCH_UP, catchUp)
                    .build())
            .build();
    return periodic.doWork();
  }

  private void saveConnectionAndConfig(boolean wifiOnly) {
    saveConnectionAndConfig(wifiOnly, 0); // MANUAL SYNC
  }

  private void saveConnectionAndConfig(boolean wifiOnly, int intervalMinutes) {
    Context context = ApplicationProvider.getApplicationContext();
    // Enough free space, so an attempted sync gets past the disk check
    int blocks = (int) (512L * 1024 * 1024 / 4096);
    ShadowStatFs.registerStats(context.getFilesDir().getPath(), blocks + 10, blocks, blocks);
    ShadowStatFs.registerStats(
        Environment.getExternalStorageDirectory().getPath(), blocks + 10, blocks, blocks);
    ConnectionRepositoryImpl connectionRepository = new ConnectionRepositoryImpl(context);
    SmbConnection connection = new SmbConnection();
    connection.setId("conn1");
    connection.setName("Test Connection");
    // All fields must be set, otherwise the stored connection cannot be read back
    connection.setServer("127.0.0.1");
    connection.setShare("share");
    connection.setUsername("user");
    connection.setPassword("secret");
    connection.setDomain("");
    connectionRepository.saveConnection(connection);
    assertEquals(1, connectionRepository.getAllConnections().size());

    SyncConfig config = new SyncConfig();
    config.setId("config1");
    config.setConnectionId("conn1");
    config.setWifiOnly(wifiOnly);
    config.setEnabled(true);
    config.setIntervalMinutes(intervalMinutes);
    config.setLocalFolderUri("content://com.android.externalstorage.documents/tree/primary%3ASync");
    config.setRemotePath("/sync");
    new SyncRepository(context).saveSyncConfig(config);
  }

  private void useCellular() {
    NetworkCapabilities nc = ShadowNetworkCapabilities.newInstance();
    shadowOf(nc).addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
    shadowOf(connectivityManager).setNetworkCapabilities(connectivityManager.getActiveNetwork(), nc);
  }

  private ListenableWorker.Result runManualSync() {
    androidx.work.Data inputData =
        new androidx.work.Data.Builder()
            .putString(FolderSyncWorker.KEY_SYNC_CONFIG_ID, "config1")
            .build();
    FolderSyncWorker manualWorker =
        TestWorkerBuilder.from(
                ApplicationProvider.getApplicationContext(),
                FolderSyncWorker.class,
                Executors.newSingleThreadExecutor())
            .setInputData(inputData)
            .build();
    return manualWorker.doWork();
  }
}
