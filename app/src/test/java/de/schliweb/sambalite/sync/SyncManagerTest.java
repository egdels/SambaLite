package de.schliweb.sambalite.sync;

import static org.junit.Assert.*;

import android.content.Context;
import android.net.Uri;
import androidx.test.core.app.ApplicationProvider;
import androidx.work.Configuration;
import androidx.work.WorkManager;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Tests for SyncManager coordination logic. Uses a real SyncRepository with Robolectric
 * SharedPreferences. WorkManager calls are tested indirectly (no exceptions thrown).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SyncManagerTest {

  private SyncRepository syncRepository;
  private SyncManager syncManager;

  @Before
  public void setUp() {
    Context context = ApplicationProvider.getApplicationContext();

    // A fresh test WorkManager for every test: one left behind by another test may already have
    // its database closed.
    Configuration config =
        new Configuration.Builder()
            .setMinimumLoggingLevel(android.util.Log.DEBUG)
            .setExecutor(new androidx.work.testing.SynchronousExecutor())
            .build();
    androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(context, config);

    syncRepository = new SyncRepository(context);
    syncManager = new SyncManager(context, syncRepository);
  }

  @org.junit.After
  public void tearDown() {
    androidx.work.testing.WorkManagerTestInitHelper.closeWorkDatabase();
  }

  @Test
  public void addSyncConfig_createsConfigWithCorrectValues() {
    Uri uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3APhotos");

    SyncConfig result =
        syncManager.addSyncConfig(
            "conn-1", uri, "/Photos/Backup", "Photos", SyncDirection.LOCAL_TO_REMOTE, 30);

    assertNotNull(result);
    assertNotNull(result.getId());
    assertEquals("conn-1", result.getConnectionId());
    assertEquals(uri.toString(), result.getLocalFolderUri());
    assertEquals("/Photos/Backup", result.getRemotePath());
    assertEquals("Photos", result.getLocalFolderDisplayName());
    assertEquals(SyncDirection.LOCAL_TO_REMOTE, result.getDirection());
    assertEquals(30, result.getIntervalMinutes());
    assertTrue(result.isEnabled());
  }

  @Test
  public void addSyncConfig_enforcesMinimumInterval() {
    Uri uri = Uri.parse("content://test/tree/folder");

    SyncConfig result =
        syncManager.addSyncConfig("conn-1", uri, "/path", "Folder", SyncDirection.BIDIRECTIONAL, 5);

    assertEquals(15, result.getIntervalMinutes());
  }

  @Test
  public void addSyncConfig_manualIntervalIsZero() {
    Uri uri = Uri.parse("content://test/tree/folder");

    SyncConfig result =
        syncManager.addSyncConfig("conn-1", uri, "/path", "Folder", SyncDirection.BIDIRECTIONAL, 0);

    assertEquals(0, result.getIntervalMinutes());
  }

  @Test
  public void addSyncConfig_persistsConfig() {
    Uri uri = Uri.parse("content://test/tree/folder");

    syncManager.addSyncConfig("conn-1", uri, "/path", "Folder", SyncDirection.BIDIRECTIONAL, 60);

    List<SyncConfig> all = syncManager.getAllSyncConfigs();
    assertEquals(1, all.size());
    assertEquals("conn-1", all.get(0).getConnectionId());
  }

  @Test
  public void removeSyncConfig_removesExistingConfig() {
    Uri uri = Uri.parse("content://test/tree/folder");
    SyncConfig config =
        syncManager.addSyncConfig(
            "conn-1", uri, "/path", "Folder", SyncDirection.BIDIRECTIONAL, 60);

    boolean removed = syncManager.removeSyncConfig(config.getId());

    assertTrue(removed);
    assertTrue(syncManager.getAllSyncConfigs().isEmpty());
  }

  @Test
  public void removeSyncConfig_returnsFalseForNonExistent() {
    boolean removed = syncManager.removeSyncConfig("non-existent-id");
    assertFalse(removed);
  }

  @Test
  public void setConfigEnabled_disablesConfig() {
    Uri uri = Uri.parse("content://test/tree/folder");
    SyncConfig config =
        syncManager.addSyncConfig(
            "conn-1", uri, "/path", "Folder", SyncDirection.BIDIRECTIONAL, 60);

    syncManager.setConfigEnabled(config.getId(), false);

    List<SyncConfig> all = syncManager.getAllSyncConfigs();
    assertEquals(1, all.size());
    assertFalse(all.get(0).isEnabled());
  }

  @Test
  public void setConfigEnabled_enablesConfig() {
    Uri uri = Uri.parse("content://test/tree/folder");
    SyncConfig config =
        syncManager.addSyncConfig(
            "conn-1", uri, "/path", "Folder", SyncDirection.BIDIRECTIONAL, 60);
    syncManager.setConfigEnabled(config.getId(), false);

    syncManager.setConfigEnabled(config.getId(), true);

    List<SyncConfig> all = syncManager.getAllSyncConfigs();
    assertTrue(all.get(0).isEnabled());
  }

  @Test
  public void getAllSyncConfigs_returnsEmptyListInitially() {
    List<SyncConfig> configs = syncManager.getAllSyncConfigs();
    assertNotNull(configs);
    assertTrue(configs.isEmpty());
  }

  @Test
  public void getAllSyncConfigs_returnsMultipleConfigs() {
    Uri uri1 = Uri.parse("content://test/tree/folder1");
    Uri uri2 = Uri.parse("content://test/tree/folder2");

    syncManager.addSyncConfig(
        "conn-1", uri1, "/path1", "Folder1", SyncDirection.LOCAL_TO_REMOTE, 30);
    syncManager.addSyncConfig(
        "conn-1", uri2, "/path2", "Folder2", SyncDirection.REMOTE_TO_LOCAL, 60);

    List<SyncConfig> configs = syncManager.getAllSyncConfigs();
    assertEquals(2, configs.size());
  }

  @Test
  public void removeConfigsForConnection_removesAllConfigsForConnection() {
    Uri uri1 = Uri.parse("content://test/tree/folder1");
    Uri uri2 = Uri.parse("content://test/tree/folder2");
    Uri uri3 = Uri.parse("content://test/tree/folder3");

    syncManager.addSyncConfig(
        "conn-1", uri1, "/path1", "Folder1", SyncDirection.LOCAL_TO_REMOTE, 30);
    syncManager.addSyncConfig(
        "conn-1", uri2, "/path2", "Folder2", SyncDirection.REMOTE_TO_LOCAL, 60);
    syncManager.addSyncConfig("conn-2", uri3, "/path3", "Folder3", SyncDirection.BIDIRECTIONAL, 15);

    int removed = syncManager.removeConfigsForConnection("conn-1");

    assertEquals(2, removed);
    List<SyncConfig> remaining = syncManager.getAllSyncConfigs();
    assertEquals(1, remaining.size());
    assertEquals("conn-2", remaining.get(0).getConnectionId());
  }

  @Test
  public void removeConfigsForConnection_returnsZeroForUnknownConnection() {
    int removed = syncManager.removeConfigsForConnection("unknown");
    assertEquals(0, removed);
  }

  @Test
  public void addSyncConfig_multipleConfigsDifferentConnections() {
    Uri uri1 = Uri.parse("content://test/tree/folder1");
    Uri uri2 = Uri.parse("content://test/tree/folder2");

    syncManager.addSyncConfig(
        "conn-1", uri1, "/path1", "Folder1", SyncDirection.LOCAL_TO_REMOTE, 30);
    syncManager.addSyncConfig(
        "conn-2", uri2, "/path2", "Folder2", SyncDirection.REMOTE_TO_LOCAL, 60);

    assertEquals(2, syncManager.getAllSyncConfigs().size());
    assertEquals(1, syncManager.removeConfigsForConnection("conn-1"));
    assertEquals(1, syncManager.getAllSyncConfigs().size());
  }

  @Test
  public void addSyncConfig_defaultEnabledTrue() {
    Uri uri = Uri.parse("content://test/tree/folder");
    SyncConfig config =
        syncManager.addSyncConfig(
            "conn-1", uri, "/path", "Folder", SyncDirection.BIDIRECTIONAL, 60);

    assertTrue(config.isEnabled());
  }

  @Test
  public void setConfigEnabled_toggleMultipleTimes() {
    Uri uri = Uri.parse("content://test/tree/folder");
    SyncConfig config =
        syncManager.addSyncConfig(
            "conn-1", uri, "/path", "Folder", SyncDirection.BIDIRECTIONAL, 60);

    syncManager.setConfigEnabled(config.getId(), false);
    assertFalse(syncManager.getAllSyncConfigs().get(0).isEnabled());

    syncManager.setConfigEnabled(config.getId(), true);
    assertTrue(syncManager.getAllSyncConfigs().get(0).isEnabled());

    syncManager.setConfigEnabled(config.getId(), false);
    assertFalse(syncManager.getAllSyncConfigs().get(0).isEnabled());
  }

  // --- editSyncConfig (Edit Sync in the file browser) ---

  @Test
  public void editSyncConfig_sameFolder_keepsIdAndLastSync() {
    Uri uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADown");
    SyncConfig added =
        syncManager.addSyncConfig("conn-1", uri, "QA/Down", "Down", SyncDirection.REMOTE_TO_LOCAL, 0);
    syncRepository.updateLastSyncTimestamp(added.getId(), 123_456L);
    SyncConfig stored = syncManager.getAllSyncConfigs().get(0);

    syncManager.editSyncConfig(
        stored, uri, "Down", SyncDirection.LOCAL_TO_REMOTE, 30, true, true, false);

    List<SyncConfig> all = syncManager.getAllSyncConfigs();
    assertEquals(1, all.size());
    SyncConfig edited = all.get(0);
    assertEquals(added.getId(), edited.getId());
    assertEquals(123_456L, edited.getLastSyncTimestamp());
    assertEquals(SyncDirection.LOCAL_TO_REMOTE, edited.getDirection());
    assertEquals(30, edited.getIntervalMinutes());
    assertTrue(edited.isWifiOnly());
    assertTrue(edited.isMirror());
    assertFalse(edited.isMirrorUseTrash());
  }

  @Test
  public void editSyncConfig_otherFolder_keepsIdButResetsLastSync() {
    Uri oldUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AOld");
    Uri newUri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ANew");
    SyncConfig added =
        syncManager.addSyncConfig("conn-1", oldUri, "QA/Up", "Old", SyncDirection.BIDIRECTIONAL, 60);
    syncRepository.updateLastSyncTimestamp(added.getId(), 123_456L);
    SyncConfig stored = syncManager.getAllSyncConfigs().get(0);

    syncManager.editSyncConfig(
        stored, newUri, "New", SyncDirection.BIDIRECTIONAL, 5, false, true, true);

    SyncConfig edited = syncManager.getAllSyncConfigs().get(0);
    assertEquals(added.getId(), edited.getId());
    assertEquals(newUri.toString(), edited.getLocalFolderUri());
    assertEquals("New", edited.getLocalFolderDisplayName());
    assertEquals(0L, edited.getLastSyncTimestamp());
    assertEquals(15, edited.getIntervalMinutes());
    // Mirror is not available for bidirectional syncs.
    assertFalse(edited.isMirror());
  }

  @Test
  public void changeConnection_keepsTheSyncButStartsItAfresh() {
    Uri uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ADocs");
    SyncConfig added =
        syncManager.addSyncConfig("conn-gone", uri, "QA/Docs", "Docs", SyncDirection.BIDIRECTIONAL, 60);
    syncRepository.updateLastSyncTimestamp(added.getId(), 123_456L);
    SyncConfig stored = syncManager.getAllSyncConfigs().get(0);

    syncManager.changeConnection(stored, "conn-new");

    List<SyncConfig> all = syncManager.getAllSyncConfigs();
    assertEquals(1, all.size());
    SyncConfig changed = all.get(0);
    assertEquals(added.getId(), changed.getId());
    assertEquals("conn-new", changed.getConnectionId());
    assertEquals(uri.toString(), changed.getLocalFolderUri());
    assertEquals("QA/Docs", changed.getRemotePath());
    assertEquals(0L, changed.getLastSyncTimestamp());
  }

  @Test
  public void changeConnection_sameConnection_keepsLastSync() {
    Uri uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3ASame");
    SyncConfig added =
        syncManager.addSyncConfig("conn-1", uri, "QA/Same", "Same", SyncDirection.BIDIRECTIONAL, 60);
    syncRepository.updateLastSyncTimestamp(added.getId(), 123_456L);
    SyncConfig stored = syncManager.getAllSyncConfigs().get(0);

    syncManager.changeConnection(stored, "conn-1");

    assertEquals(123_456L, syncManager.getAllSyncConfigs().get(0).getLastSyncTimestamp());
  }

  @Test
  public void removeSyncConfig_cancelsAPendingSyncNow() throws Exception {
    Uri uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AGone");
    SyncConfig added =
        syncManager.addSyncConfig("conn-1", uri, "QA/Gone", "Gone", SyncDirection.LOCAL_TO_REMOTE, 0);
    syncManager.triggerImmediateSync(added.getId());

    syncManager.removeSyncConfig(added.getId());

    List<androidx.work.WorkInfo> infos =
        WorkManager.getInstance(ApplicationProvider.getApplicationContext())
            .getWorkInfosForUniqueWork(SyncManager.manualSyncWorkName(added.getId()))
            .get();
    assertFalse(infos.isEmpty());
    for (androidx.work.WorkInfo info : infos) {
      assertEquals(androidx.work.WorkInfo.State.CANCELLED, info.getState());
    }
  }

  @Test
  public void stopSync_cancelsTheSyncNowOfTheConfig() throws Exception {
    Uri uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AStop");
    SyncConfig added =
        syncManager.addSyncConfig("conn-1", uri, "QA/Stop", "Stop", SyncDirection.LOCAL_TO_REMOTE, 0);
    syncManager.triggerImmediateSync(added.getId());

    syncManager.stopSync(added.getId(), false);

    List<androidx.work.WorkInfo> infos =
        WorkManager.getInstance(ApplicationProvider.getApplicationContext())
            .getWorkInfosForUniqueWork(SyncManager.manualSyncWorkName(added.getId()))
            .get();
    assertFalse(infos.isEmpty());
    for (androidx.work.WorkInfo info : infos) {
      assertEquals(androidx.work.WorkInfo.State.CANCELLED, info.getState());
    }
  }

  @Test
  public void stopSync_ofThePeriodicRun_keepsTheScheduleButDelaysTheNextRun() throws Exception {
    Uri uri = Uri.parse("content://com.android.externalstorage.documents/tree/primary%3AHourly");
    SyncConfig added =
        syncManager.addSyncConfig(
            "conn-1", uri, "QA/Hourly", "Hourly", SyncDirection.LOCAL_TO_REMOTE, 60);
    syncManager.schedulePeriodicSync();

    syncManager.stopSync(added.getId(), true);

    List<androidx.work.WorkInfo> infos =
        WorkManager.getInstance(ApplicationProvider.getApplicationContext())
            .getWorkInfosForUniqueWork(SyncManager.UNIQUE_WORK_NAME)
            .get();
    androidx.work.WorkInfo scheduled = null;
    for (androidx.work.WorkInfo info : infos) {
      if (info.getState() == androidx.work.WorkInfo.State.ENQUEUED) {
        scheduled = info;
      }
    }
    assertNotNull("periodic sync must stay scheduled", scheduled);
    assertEquals(60L * 60L * 1000L, scheduled.getInitialDelayMillis());
  }
}
