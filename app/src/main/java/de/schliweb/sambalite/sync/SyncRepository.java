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
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import de.schliweb.sambalite.sync.db.SyncStateStore;
import de.schliweb.sambalite.util.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import javax.inject.Inject;
import javax.inject.Singleton;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Repository for persisting folder synchronization configurations using SharedPreferences. */
@Singleton
public class SyncRepository {

  private static final String TAG = "SyncRepository";
  private static final String PREFS_NAME = "sambalite_sync_configs";
  private static final String KEY_SYNC_CONFIGS = "sync_configs";

  private final SharedPreferences prefs;
  private final SyncStateStore syncStateStore;
  private final Context appContext;

  /**
   * Guards every read-change-write of the configuration list. The list is one preference value, and
   * it is changed from the app, the sync workers and the notification actions, each with a
   * repository of its own: without the lock a change made in between is lost, and a sync the user
   * just deleted comes back when a run that finishes stores its time.
   */
  private static final Object LOCK = new Object();

  @Inject
  public SyncRepository(@NonNull Context context) {
    LogUtils.d(TAG, "Initializing SyncRepository");
    this.appContext =
        context.getApplicationContext() != null ? context.getApplicationContext() : context;
    this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    this.syncStateStore = new SyncStateStore(context);
  }

  /**
   * Saves a sync configuration. Generates a UUID if the config has no ID.
   *
   * @param config the sync configuration to save
   * @return the saved configuration (with ID set)
   */
  public @NonNull SyncConfig saveSyncConfig(@NonNull SyncConfig config) {
    synchronized (LOCK) {
      return saveSyncConfigLocked(config);
    }
  }

  private @NonNull SyncConfig saveSyncConfigLocked(@NonNull SyncConfig config) {
    LogUtils.d(TAG, "Saving sync config: " + config);
    List<SyncConfig> configs = getAllSyncConfigs();

    if (config.getId() == null || config.getId().isEmpty()) {
      config.setId(UUID.randomUUID().toString());
      LogUtils.d(TAG, "Generated new ID for sync config: " + config.getId());
      config.setStateKey(null);
      giveOwnStateKeyIfFolderIsShared(configs, config);
      configs.add(config);
    } else {
      LogUtils.d(TAG, "Updating existing sync config with ID: " + config.getId());
      // Replace in place so an edited sync keeps its position in the list.
      int index = -1;
      for (int i = 0; i < configs.size(); i++) {
        if (configs.get(i).getId().equals(config.getId())) {
          index = i;
          break;
        }
      }
      if (index >= 0) {
        // The caller's copy may be older than the stored one: keep the state key, unless the
        // local folder changed, which starts a new record
        SyncConfig stored = configs.get(index);
        boolean sameFolder =
            stored.getLocalFolderUri() != null
                && stored.getLocalFolderUri().equals(config.getLocalFolderUri());
        config.setStateKey(sameFolder ? stored.getStateKey() : null);
        if (!sameFolder) {
          giveOwnStateKeyIfFolderIsShared(configs, config);
        }
        configs.set(index, config);
      } else {
        config.setStateKey(null);
        giveOwnStateKeyIfFolderIsShared(configs, config);
        configs.add(config);
      }
    }

    saveConfigsToPrefs(configs);
    LogUtils.i(TAG, "Sync config saved successfully: " + config.getId());
    return config;
  }

  /**
   * Gives {@code config} a state key of its own if another sync already keeps its record under the
   * key {@code config} would use, see {@link SyncConfig#getStateRoot()}.
   *
   * @return whether the key was set
   */
  private static boolean giveOwnStateKeyIfFolderIsShared(
      List<SyncConfig> configs, SyncConfig config) {
    if (config.getStateKey() != null && !config.getStateKey().isEmpty()) return false;
    String root = config.getStateRoot();
    if (root.isEmpty()) return false;
    for (SyncConfig other : configs) {
      if (other.getId() != null
          && !other.getId().equals(config.getId())
          && root.equals(other.getStateRoot())) {
        config.setStateKey(root + "#" + config.getId());
        LogUtils.i(TAG, "Sync " + config.getId() + " shares its local folder: own state key");
        return true;
      }
    }
    return false;
  }

  /**
   * The key under which the stored configuration keeps its record of transferred files, after
   * making sure that no other sync uses the same one. Called by a sync run before it reads or
   * writes that record.
   *
   * @return the key, or {@code null} if the configuration no longer exists
   */
  public @Nullable String claimStateRoot(@NonNull String configId) {
    synchronized (LOCK) {
      List<SyncConfig> configs = getAllSyncConfigs();
      for (SyncConfig config : configs) {
        if (configId.equals(config.getId())) {
          if (giveOwnStateKeyIfFolderIsShared(configs, config)) {
            saveConfigsToPrefs(configs);
          }
          return config.getStateRoot();
        }
      }
      return null;
    }
  }

  /** The state key of the stored configuration, or {@code null} if it does not exist. */
  public @Nullable String stateRootOf(@NonNull String configId) {
    for (SyncConfig config : getAllSyncConfigs()) {
      if (configId.equals(config.getId())) return config.getStateRoot();
    }
    return null;
  }

  /**
   * Returns all sync configurations.
   *
   * @return list of all sync configurations
   */
  public @NonNull List<SyncConfig> getAllSyncConfigs() {
    LogUtils.d(TAG, "Getting all sync configs");
    String json = prefs.getString(KEY_SYNC_CONFIGS, "[]");

    try {
      JSONArray jsonArray = new JSONArray(json);
      List<SyncConfig> configs = new ArrayList<>(jsonArray.length());

      for (int i = 0; i < jsonArray.length(); i++) {
        try {
          configs.add(jsonToConfig(jsonArray.getJSONObject(i)));
        } catch (JSONException | IllegalArgumentException e) {
          // One unreadable entry must not make all the others disappear
          LogUtils.e(TAG, "Skipping unreadable sync config " + i + ": " + e.getMessage());
        }
      }

      LogUtils.d(TAG, "Retrieved " + configs.size() + " sync configs");
      return configs;
    } catch (JSONException e) {
      LogUtils.e(TAG, "Error parsing sync configs JSON: " + e.getMessage());
      return new ArrayList<>();
    }
  }

  /**
   * Returns all enabled sync configurations.
   *
   * @return list of enabled sync configurations
   */
  public @NonNull List<SyncConfig> getAllEnabledConfigs() {
    List<SyncConfig> all = getAllSyncConfigs();
    List<SyncConfig> enabled = new ArrayList<>();
    for (SyncConfig config : all) {
      if (config.isEnabled()) {
        enabled.add(config);
      }
    }
    return enabled;
  }

  /**
   * Returns all enabled sync configurations for a specific connection.
   *
   * @param connectionId the connection ID to filter by
   * @return list of enabled sync configurations for the connection
   */
  public @NonNull List<SyncConfig> getEnabledConfigsForConnection(@NonNull String connectionId) {
    List<SyncConfig> all = getAllSyncConfigs();
    List<SyncConfig> result = new ArrayList<>();
    for (SyncConfig config : all) {
      if (config.isEnabled() && connectionId.equals(config.getConnectionId())) {
        result.add(config);
      }
    }
    return result;
  }

  /**
   * Deletes a sync configuration by ID.
   *
   * @param configId the ID of the configuration to delete
   * @return true if the configuration was found and deleted
   */
  public boolean deleteSyncConfig(@NonNull String configId) {
    synchronized (LOCK) {
      return deleteSyncConfigLocked(configId);
    }
  }

  private boolean deleteSyncConfigLocked(@NonNull String configId) {
    LogUtils.d(TAG, "Deleting sync config with ID: " + configId);
    List<SyncConfig> configs = getAllSyncConfigs();

    // Find config before removal to get localFolderUri for DB cleanup
    String localFolderUri = null;
    for (SyncConfig c : configs) {
      if (c.getId().equals(configId)) {
        localFolderUri = c.getStateRoot();
        break;
      }
    }

    boolean removed = configs.removeIf(c -> c.getId().equals(configId));

    if (removed) {
      LogUtils.i(TAG, "Sync config deleted successfully: " + configId);
      saveConfigsToPrefs(configs);

      // Clean up this config's record of transferred files (off main thread), unless another
      // sync still keeps its record under the same key
      if (!isStateRootInUse(configs, localFolderUri)) {
        deleteSyncStateForRoot(localFolderUri);
      }
      deleteRunHistory(configId);
    } else {
      LogUtils.w(TAG, "Sync config not found for deletion: " + configId);
    }

    return removed;
  }

  /**
   * Deletes the stored sync state (tracked files) of a local sync root, off the main thread.
   *
   * @param localFolderUri the local root URI whose state should be deleted; ignored if empty
   */
  public void deleteSyncStateForRoot(@Nullable String localFolderUri) {
    if (localFolderUri == null || localFolderUri.isEmpty()) {
      return;
    }
    final String uri = localFolderUri;
    new Thread(
            () -> {
              syncStateStore.deleteAllForRoot(uri);
              LogUtils.i(TAG, "Cleaned up sync state DB for root: " + uri);
            })
        .start();
  }

  /**
   * Deletes all sync configurations for a specific connection.
   *
   * @param connectionId the connection ID whose configs should be deleted
   * @return the number of deleted configurations
   */
  public int deleteConfigsForConnection(@NonNull String connectionId) {
    synchronized (LOCK) {
      return deleteConfigsForConnectionLocked(connectionId);
    }
  }

  private static boolean isStateRootInUse(List<SyncConfig> configs, @Nullable String root) {
    if (root == null) return false;
    for (SyncConfig c : configs) {
      if (root.equals(c.getStateRoot())) return true;
    }
    return false;
  }

  private int deleteConfigsForConnectionLocked(@NonNull String connectionId) {
    LogUtils.d(TAG, "Deleting sync configs for connection: " + connectionId);
    List<SyncConfig> configs = getAllSyncConfigs();

    // Collect localFolderUris before removal for DB cleanup
    List<String> rootUris = new ArrayList<>();
    for (SyncConfig c : configs) {
      if (connectionId.equals(c.getConnectionId()) && !c.getStateRoot().isEmpty()) {
        rootUris.add(c.getStateRoot());
      }
    }

    List<String> removedIds = new ArrayList<>();
    for (SyncConfig c : configs) {
      if (connectionId.equals(c.getConnectionId())) {
        removedIds.add(c.getId());
      }
    }

    int originalSize = configs.size();
    configs.removeIf(c -> connectionId.equals(c.getConnectionId()));
    int removed = originalSize - configs.size();

    if (removed > 0) {
      saveConfigsToPrefs(configs);
      rootUris.removeIf(root -> isStateRootInUse(configs, root));
      LogUtils.i(TAG, "Deleted " + removed + " sync configs for connection: " + connectionId);
      for (String id : removedIds) {
        deleteRunHistory(id);
      }

      // Clean up sync state DB entries for all removed configs (off main thread)
      new Thread(
              () -> {
                for (String rootUri : rootUris) {
                  syncStateStore.deleteAllForRoot(rootUri);
                }
                LogUtils.i(TAG, "Cleaned up sync state DB for " + rootUris.size() + " root URIs");
              })
          .start();
    }

    return removed;
  }

  /**
   * Updates the last sync timestamp for a specific configuration.
   *
   * @param configId the ID of the configuration to update
   * @param timestamp the new timestamp value
   */
  public void updateLastSyncTimestamp(@NonNull String configId, long timestamp) {
    synchronized (LOCK) {
      updateLastSyncTimestampLocked(configId, timestamp);
    }
  }

  private void updateLastSyncTimestampLocked(@NonNull String configId, long timestamp) {
    LogUtils.d(TAG, "Updating last sync timestamp for config: " + configId);
    List<SyncConfig> configs = getAllSyncConfigs();

    for (SyncConfig config : configs) {
      if (config.getId().equals(configId)) {
        config.setLastSyncTimestamp(timestamp);
        saveConfigsToPrefs(configs);
        LogUtils.d(TAG, "Last sync timestamp updated for config: " + configId);
        return;
      }
    }

    LogUtils.w(TAG, "Sync config not found for timestamp update: " + configId);
  }

  /** Deletes the stored run results and the run log of a config (#50). */
  private void deleteRunHistory(@NonNull String configId) {
    new SyncRunHistoryStore(appContext).delete(configId);
    SyncRunLog.delete(appContext, configId);
  }

  /** Saves the list of configurations to SharedPreferences. */
  private void saveConfigsToPrefs(List<SyncConfig> configs) {
    LogUtils.d(TAG, "Saving " + configs.size() + " sync configs to preferences");
    try {
      JSONArray jsonArray = new JSONArray();

      for (SyncConfig config : configs) {
        jsonArray.put(configToJson(config));
      }

      prefs.edit().putString(KEY_SYNC_CONFIGS, jsonArray.toString()).apply();
      LogUtils.d(TAG, "Sync configs saved successfully to preferences");
    } catch (JSONException e) {
      LogUtils.e(TAG, "Error saving sync configs to preferences: " + e.getMessage());
    }
  }

  /** Converts a SyncConfig to a JSONObject. */
  private JSONObject configToJson(SyncConfig config) throws JSONException {
    JSONObject json = new JSONObject();
    json.put("id", config.getId());
    json.put("connectionId", config.getConnectionId());
    json.put("localFolderUri", config.getLocalFolderUri());
    json.put("remotePath", config.getRemotePath());
    json.put("localFolderDisplayName", config.getLocalFolderDisplayName());
    json.put("enabled", config.isEnabled());
    json.put("lastSyncTimestamp", config.getLastSyncTimestamp());
    json.put("direction", config.getDirection().name());
    json.put("intervalMinutes", config.getIntervalMinutes());
    json.put("wifiOnly", config.isWifiOnly());
    json.put("mirror", config.isMirror());
    json.put("mirrorUseTrash", config.isMirrorUseTrash());
    if (config.getStateKey() != null && !config.getStateKey().isEmpty()) {
      json.put("stateKey", config.getStateKey());
    }
    return json;
  }

  /** Converts a JSONObject to a SyncConfig. */
  private SyncConfig jsonToConfig(JSONObject json) throws JSONException {
    SyncConfig config = new SyncConfig();
    config.setId(json.getString("id"));
    config.setConnectionId(json.optString("connectionId", ""));
    config.setLocalFolderUri(json.optString("localFolderUri", ""));
    config.setRemotePath(json.optString("remotePath", ""));
    config.setLocalFolderDisplayName(json.optString("localFolderDisplayName", ""));
    config.setEnabled(json.optBoolean("enabled", true));
    config.setLastSyncTimestamp(json.optLong("lastSyncTimestamp", 0));
    config.setDirection(SyncDirection.valueOf(json.optString("direction", "BIDIRECTIONAL")));
    config.setIntervalMinutes(json.optInt("intervalMinutes", 60));
    config.setWifiOnly(json.optBoolean("wifiOnly", false));
    config.setMirror(json.optBoolean("mirror", false));
    config.setMirrorUseTrash(json.optBoolean("mirrorUseTrash", true));
    String stateKey = json.optString("stateKey", "");
    config.setStateKey(stateKey.isEmpty() ? null : stateKey);
    return config;
  }
}
