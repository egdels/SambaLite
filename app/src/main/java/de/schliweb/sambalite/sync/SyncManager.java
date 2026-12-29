/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.sync;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.OutOfQuotaPolicy;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import de.schliweb.sambalite.util.LogUtils;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.inject.Inject;
import javax.inject.Singleton;

/**
 * Manages folder synchronization scheduling and configuration. Coordinates between SyncRepository
 * (persistence) and WorkManager (scheduling).
 */
@Singleton
public class SyncManager {

  private static final String TAG = "SyncManager";
  public static final String UNIQUE_WORK_NAME = "sambalite_folder_sync";
  private static final int MIN_INTERVAL_MINUTES = 15;

  private final Context context;
  private final SyncRepository syncRepository;

  @Inject
  public SyncManager(@NonNull Context context, @NonNull SyncRepository syncRepository) {
    this.context = context.getApplicationContext();
    this.syncRepository = syncRepository;
    LogUtils.d(TAG, "SyncManager initialized");
  }

  /**
   * Adds a new sync configuration and schedules periodic sync.
   *
   * @param connectionId the connection ID to use
   * @param localFolderUri the URI of the local folder (from SAF picker)
   * @param remotePath the remote path on the SMB share
   * @param localFolderDisplayName display name of the local folder
   * @param direction the sync direction
   * @param intervalMinutes the sync interval in minutes (minimum 15)
   * @return the saved SyncConfig
   */
  public @NonNull SyncConfig addSyncConfig(
      @NonNull String connectionId,
      @NonNull Uri localFolderUri,
      @NonNull String remotePath,
      @NonNull String localFolderDisplayName,
      @NonNull SyncDirection direction,
      int intervalMinutes) {
    return addSyncConfig(
        connectionId,
        localFolderUri,
        remotePath,
        localFolderDisplayName,
        direction,
        intervalMinutes,
        false,
        false,
        true);
  }

  /**
   * Adds a new sync configuration and schedules periodic sync.
   *
   * @param connectionId the connection ID to use
   * @param localFolderUri the URI of the local folder (from SAF picker)
   * @param remotePath the remote path on the SMB share
   * @param localFolderDisplayName display name of the local folder
   * @param direction the sync direction
   * @param intervalMinutes the sync interval in minutes (minimum 15)
   * @param wifiOnly whether to sync on WiFi only
   * @param mirror whether to enable mirror mode (delete entries on the target that no longer exist
   *     at the source); only meaningful for one-way directions, ignored for {@link
   *     SyncDirection#BIDIRECTIONAL}.
   * @param mirrorUseTrash if {@code true} and {@code mirror} is enabled, removed entries are moved
   *     into a per-run trash folder ({@code .sambalite-trash/<timestamp>/}) at the target root
   *     instead of being permanently deleted; falls back to permanent delete if the storage
   *     provider does not support move.
   * @return the saved SyncConfig
   */
  public @NonNull SyncConfig addSyncConfig(
      @NonNull String connectionId,
      @NonNull Uri localFolderUri,
      @NonNull String remotePath,
      @NonNull String localFolderDisplayName,
      @NonNull SyncDirection direction,
      int intervalMinutes,
      boolean wifiOnly,
      boolean mirror,
      boolean mirrorUseTrash) {
    LogUtils.d(TAG, "Adding sync config for connection: " + connectionId);

    takeFolderPermission(localFolderUri);

    SyncConfig config = new SyncConfig();
    config.setConnectionId(connectionId);
    config.setLocalFolderUri(localFolderUri.toString());
    config.setRemotePath(remotePath);
    config.setLocalFolderDisplayName(localFolderDisplayName);
    config.setDirection(direction);
    config.setIntervalMinutes(
        intervalMinutes <= 0 ? 0 : Math.max(intervalMinutes, MIN_INTERVAL_MINUTES));
    config.setWifiOnly(wifiOnly);
    // Mirror is only meaningful for one-way directions; force off for BIDIRECTIONAL.
    config.setMirror(mirror && direction != SyncDirection.BIDIRECTIONAL);
    config.setMirrorUseTrash(mirrorUseTrash);

    SyncConfig saved = syncRepository.saveSyncConfig(config);
    LogUtils.i(TAG, "Sync config added: " + saved.getId());

    schedulePeriodicSync();
    return saved;
  }

  /** Takes the persistable read/write permission for a local sync folder picked via SAF. */
  private void takeFolderPermission(@NonNull Uri localFolderUri) {
    try {
      context
          .getContentResolver()
          .takePersistableUriPermission(
              localFolderUri,
              Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
      LogUtils.d(TAG, "Persistable URI permission taken for: " + localFolderUri);
    } catch (SecurityException e) {
      LogUtils.w(TAG, "Could not take persistable URI permission: " + e.getMessage());
    }
  }

  /**
   * Changes an existing sync configuration in place: it keeps its ID, and its last sync time and
   * the tracked sync state as long as the local folder stays the same. If the local folder changes,
   * the pair counts as new: the last sync time is reset and the state of the old folder deleted.
   *
   * @param config the existing configuration (as stored)
   * @param localFolderUri the local folder chosen in the dialog
   * @param localFolderDisplayName display name of that folder
   * @param direction the sync direction
   * @param intervalMinutes the sync interval in minutes (0 = manual, otherwise at least 15)
   * @param wifiOnly whether to sync on WiFi only
   * @param mirror mirror mode (forced off for {@link SyncDirection#BIDIRECTIONAL})
   * @param mirrorUseTrash whether mirror mode moves removed entries into the trash folder
   */
  public void editSyncConfig(
      @NonNull SyncConfig config,
      @NonNull Uri localFolderUri,
      @NonNull String localFolderDisplayName,
      @NonNull SyncDirection direction,
      int intervalMinutes,
      boolean wifiOnly,
      boolean mirror,
      boolean mirrorUseTrash) {
    LogUtils.d(TAG, "Editing sync config: " + config.getId());
    String oldFolderUri = config.getLocalFolderUri();
    boolean folderChanged = !localFolderUri.toString().equals(oldFolderUri);
    String oldStateRoot = syncRepository.stateRootOf(config.getId());
    if (folderChanged) {
      takeFolderPermission(localFolderUri);
      config.setLocalFolderUri(localFolderUri.toString());
      config.setLocalFolderDisplayName(localFolderDisplayName);
      config.setLastSyncTimestamp(0);
    }
    config.setDirection(direction);
    config.setIntervalMinutes(
        intervalMinutes <= 0 ? 0 : Math.max(intervalMinutes, MIN_INTERVAL_MINUTES));
    config.setWifiOnly(wifiOnly);
    config.setMirror(mirror && direction != SyncDirection.BIDIRECTIONAL);
    config.setMirrorUseTrash(mirrorUseTrash);
    updateSyncConfig(config);
    if (folderChanged) {
      syncRepository.deleteSyncStateForRoot(oldStateRoot != null ? oldStateRoot : oldFolderUri);
    }
  }

  /**
   * Gives an existing sync configuration another saved connection, e.g. when its own was deleted or
   * did not come back with a restored backup. The pair counts as new, as after a change of the
   * local folder: the last sync time is reset and the tracked sync state deleted, so that the first
   * run on the other connection compares both sides afresh instead of taking files that are missing
   * there for deleted ones.
   *
   * @param config the existing configuration (as stored)
   * @param connectionId the ID of the connection to use from now on
   */
  public void changeConnection(@NonNull SyncConfig config, @NonNull String connectionId) {
    if (connectionId.equals(config.getConnectionId())) return;
    LogUtils.d(TAG, "Changing connection of sync config: " + config.getId());
    config.setConnectionId(connectionId);
    config.setLastSyncTimestamp(0);
    updateSyncConfig(config);
    String stateRoot = syncRepository.stateRootOf(config.getId());
    syncRepository.deleteSyncStateForRoot(
        stateRoot != null ? stateRoot : config.getLocalFolderUri());
  }

  /**
   * Removes a sync configuration and cancels periodic sync if no configs remain.
   *
   * @param configId the ID of the configuration to remove
   * @return true if the configuration was found and removed
   */
  public boolean removeSyncConfig(@NonNull String configId) {
    LogUtils.d(TAG, "Removing sync config: " + configId);
    boolean removed = syncRepository.deleteSyncConfig(configId);

    if (removed) {
      cancelManualSync(configId);
      List<SyncConfig> remaining = syncRepository.getAllEnabledConfigs();
      if (remaining.isEmpty()) {
        cancelPeriodicSync();
      } else {
        schedulePeriodicSync();
      }
    }

    return removed;
  }

  /**
   * Enables or disables a sync configuration.
   *
   * @param configId the ID of the configuration
   * @param enabled whether the configuration should be enabled
   */
  public void setConfigEnabled(@NonNull String configId, boolean enabled) {
    LogUtils.d(TAG, "Setting config " + configId + " enabled: " + enabled);
    List<SyncConfig> configs = syncRepository.getAllSyncConfigs();

    for (SyncConfig config : configs) {
      if (config.getId().equals(configId)) {
        config.setEnabled(enabled);
        syncRepository.saveSyncConfig(config);
        break;
      }
    }

    List<SyncConfig> enabledConfigs = syncRepository.getAllEnabledConfigs();
    if (enabledConfigs.isEmpty()) {
      cancelPeriodicSync();
    } else {
      schedulePeriodicSync();
    }
  }

  /**
   * Updates an existing sync configuration.
   *
   * @param config the configuration to update
   */
  public void updateSyncConfig(@NonNull SyncConfig config) {
    LogUtils.d(TAG, "Updating sync config: " + config.getId());
    syncRepository.saveSyncConfig(config);

    if (config.isEnabled()) {
      schedulePeriodicSync();
    } else {
      List<SyncConfig> enabledConfigs = syncRepository.getAllEnabledConfigs();
      if (enabledConfigs.isEmpty()) {
        cancelPeriodicSync();
      } else {
        schedulePeriodicSync();
      }
    }
  }

  /**
   * Returns all sync configurations.
   *
   * @return list of all sync configurations
   */
  public @NonNull List<SyncConfig> getAllSyncConfigs() {
    return syncRepository.getAllSyncConfigs();
  }

  /** Triggers an immediate one-time sync for all enabled configurations. */
  public void triggerImmediateSync() {
    LogUtils.i(TAG, "Triggering immediate sync for all configs");

    Constraints constraints =
        new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();

    OneTimeWorkRequest request =
        new OneTimeWorkRequest.Builder(FolderSyncWorker.class)
            .setConstraints(constraints)
            .setInputData(
                new androidx.work.Data.Builder()
                    .putBoolean(FolderSyncWorker.KEY_USER_STARTED, true)
                    .build())
            .addTag(UNIQUE_WORK_NAME)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build();

    WorkManager.getInstance(context)
        .enqueueUniqueWork(UNIQUE_WORK_NAME, ExistingWorkPolicy.REPLACE, request);
  }

  /**
   * Triggers an immediate one-time sync for a specific configuration.
   *
   * @param configId the ID of the sync configuration to sync
   */
  public void triggerImmediateSync(@NonNull String configId) {
    triggerImmediateSync(configId, false);
  }

  /**
   * Triggers an immediate one-time sync for a specific configuration.
   *
   * @param configId the ID of the sync configuration to sync
   * @param ignoreWifiOnly true to sync this once over any network, even if the config is restricted
   *     to WiFi (#50: "sync once over mobile data" in the System Monitor)
   */
  public void triggerImmediateSync(@NonNull String configId, boolean ignoreWifiOnly) {
    LogUtils.i(
        TAG,
        "Triggering immediate sync for config: " + configId + ", ignoreWifiOnly=" + ignoreWifiOnly);

    Constraints constraints =
        new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();

    androidx.work.Data inputData =
        new androidx.work.Data.Builder()
            .putString(FolderSyncWorker.KEY_SYNC_CONFIG_ID, configId)
            .putBoolean(FolderSyncWorker.KEY_IGNORE_WIFI_ONLY, ignoreWifiOnly)
            .putBoolean(FolderSyncWorker.KEY_USER_STARTED, true)
            .build();

    OneTimeWorkRequest request =
        new OneTimeWorkRequest.Builder(FolderSyncWorker.class)
            .setConstraints(constraints)
            .setInputData(inputData)
            .addTag(UNIQUE_WORK_NAME)
            .addTag("manual_sync")
            .addTag("config_id:" + configId)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .build();

    WorkManager.getInstance(context)
        .enqueueUniqueWork(manualSyncWorkName(configId), ExistingWorkPolicy.REPLACE, request);
  }

  /**
   * Stops a running sync of a config (issue #41).
   *
   * <p>A "Sync Now" of the config is cancelled. If the config is being synced by the periodic run
   * (or by "sync all"), that run is cancelled as well. As cancelling the periodic work also drops
   * its schedule, the periodic sync is scheduled again, starting after one interval, so the stopped
   * sync does not start again right away.
   *
   * @param configId the ID of the sync configuration whose sync should stop
   * @param stopPeriodicRun true if the config is synced by the periodic or "sync all" run
   */
  public void stopSync(@NonNull String configId, boolean stopPeriodicRun) {
    LogUtils.i(TAG, "Stopping sync for config: " + configId + ", periodic run: " + stopPeriodicRun);
    cancelManualSync(configId);
    if (stopPeriodicRun) {
      cancelPeriodicSync();
      schedulePeriodicSync(true);
    }
  }

  /** Schedules periodic sync based on the minimum interval of all enabled configs. */
  public void schedulePeriodicSync() {
    schedulePeriodicSync(false);
  }

  /**
   * Schedules periodic sync based on the minimum interval of all enabled configs.
   *
   * @param delayFirstRun true to start the first run only after one interval
   */
  private void schedulePeriodicSync(boolean delayFirstRun) {
    List<SyncConfig> enabledConfigs = syncRepository.getAllEnabledConfigs();
    if (enabledConfigs.isEmpty()) {
      LogUtils.d(TAG, "No enabled configs, not scheduling periodic sync");
      return;
    }

    int minInterval = Integer.MAX_VALUE;
    boolean allManual = true;
    for (SyncConfig config : enabledConfigs) {
      if (config.getIntervalMinutes() > 0) {
        minInterval = Math.min(minInterval, config.getIntervalMinutes());
        allManual = false;
      }
    }
    if (allManual) {
      LogUtils.d(TAG, "All enabled configs are manual-only, cancelling periodic sync");
      cancelPeriodicSync();
      return;
    }
    minInterval = Math.max(minInterval, MIN_INTERVAL_MINUTES);

    LogUtils.i(TAG, "Scheduling periodic sync with interval: " + minInterval + " minutes");

    Constraints constraints =
        new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build();

    PeriodicWorkRequest.Builder builder =
        new PeriodicWorkRequest.Builder(FolderSyncWorker.class, minInterval, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .addTag(UNIQUE_WORK_NAME)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES);
    if (delayFirstRun) {
      builder.setInitialDelay(minInterval, TimeUnit.MINUTES);
    }
    PeriodicWorkRequest request = builder.build();

    WorkManager.getInstance(context)
        .enqueueUniquePeriodicWork(UNIQUE_WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request);
  }

  /**
   * Cancels a queued, running or retrying "Sync Now" of a config, e.g. a retry after a failed run
   * of a sync that has since been removed.
   */
  private void cancelManualSync(@NonNull String configId) {
    WorkManager.getInstance(context).cancelUniqueWork(manualSyncWorkName(configId));
  }

  /** Returns the unique work name of the manual sync of a config. */
  static @NonNull String manualSyncWorkName(@NonNull String configId) {
    return UNIQUE_WORK_NAME + "_" + configId;
  }

  /** Cancels the periodic sync. */
  public void cancelPeriodicSync() {
    LogUtils.i(TAG, "Cancelling periodic sync");
    WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_WORK_NAME);
    WorkManager.getInstance(context).cancelUniqueWork(WIFI_CATCH_UP_WORK_NAME);
  }

  /** Unique work name of the run that catches up on syncs skipped for lack of WiFi. */
  static final String WIFI_CATCH_UP_WORK_NAME = UNIQUE_WORK_NAME + "_wifi_catch_up";

  /**
   * Catches up on the syncs a periodic run skipped for lack of WiFi (#54): one run as soon as an
   * unmetered network is there, instead of waiting a whole interval (a day, say) for the next
   * periodic run, which may find no WiFi again. It syncs only what is due, as a periodic run does.
   *
   * @param slot when the periodic run skipped the syncs; a caught-up sync counts as synced then
   */
  public void scheduleWifiCatchUp(long slot) {
    LogUtils.i(TAG, "Scheduling a sync for when WiFi is back");
    Constraints constraints =
        new Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build();
    OneTimeWorkRequest request =
        new OneTimeWorkRequest.Builder(FolderSyncWorker.class)
            .setConstraints(constraints)
            .setInputData(
                new androidx.work.Data.Builder()
                    .putBoolean(FolderSyncWorker.KEY_WIFI_CATCH_UP, true)
                    .putLong(FolderSyncWorker.KEY_CATCH_UP_SLOT, slot)
                    .build())
            .addTag(UNIQUE_WORK_NAME)
            .build();
    WorkManager.getInstance(context)
        .enqueueUniqueWork(WIFI_CATCH_UP_WORK_NAME, ExistingWorkPolicy.KEEP, request);
  }

  /**
   * Removes all sync configurations for a specific connection.
   *
   * @param connectionId the connection ID whose configs should be removed
   * @return the number of removed configurations
   */
  public int removeConfigsForConnection(@NonNull String connectionId) {
    LogUtils.d(TAG, "Removing sync configs for connection: " + connectionId);
    List<String> configIds = new java.util.ArrayList<>();
    for (SyncConfig config : syncRepository.getAllSyncConfigs()) {
      if (connectionId.equals(config.getConnectionId())) {
        configIds.add(config.getId());
      }
    }
    int removed = syncRepository.deleteConfigsForConnection(connectionId);

    if (removed > 0) {
      for (String configId : configIds) {
        cancelManualSync(configId);
      }
      List<SyncConfig> remaining = syncRepository.getAllEnabledConfigs();
      if (remaining.isEmpty()) {
        cancelPeriodicSync();
      } else {
        schedulePeriodicSync();
      }
    }

    return removed;
  }
}
