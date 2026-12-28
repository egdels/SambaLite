/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.ui;

import android.content.ContentResolver;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.data.connectionfile.ConnectionFile;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.repository.ConnectionRepository;
import de.schliweb.sambalite.data.repository.SmbRepository;
import de.schliweb.sambalite.sync.SyncConfig;
import de.schliweb.sambalite.sync.SyncManager;
import de.schliweb.sambalite.util.LogUtils;
import de.schliweb.sambalite.util.SmartErrorHandler;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import javax.inject.Inject;

/** ViewModel for the MainActivity. Handles the list of connections and operations on them. */
public class MainViewModel extends ViewModel {

  private final ConnectionRepository connectionRepository;
  private final SmbRepository smbRepository;
  private final SyncManager syncManager;
  private final MutableLiveData<List<SyncConfig>> syncConfigs = new MutableLiveData<>();
  private final Executor executor;
  private final SmartErrorHandler errorHandler;

  private final MutableLiveData<List<SmbConnection>> connections = new MutableLiveData<>();
  private final MutableLiveData<Boolean> isLoading = new MutableLiveData<>(false);
  private final MutableLiveData<ErrorMessage> errorMessage = new MutableLiveData<>();

  /**
   * An error for the main screen: a translated text (with one {@code %1$s} for the detail) plus the
   * technical detail. The activity resolves the text, so the message follows the app language.
   */
  public static final class ErrorMessage {
    @androidx.annotation.StringRes public final int textRes;
    @NonNull public final String detail;

    ErrorMessage(@androidx.annotation.StringRes int textRes, @Nullable String detail) {
      this.textRes = textRes;
      this.detail = detail != null ? detail : "";
    }
  }

  /** Kept in the ViewModel so finished syncs are not announced again after a recreation. */
  private final SyncWorkReporter syncWorkReporter = new SyncWorkReporter();

  @Inject
  public MainViewModel(
      @NonNull ConnectionRepository connectionRepository,
      @NonNull SmbRepository smbRepository,
      @NonNull SyncManager syncManager) {
    this.connectionRepository = connectionRepository;
    this.smbRepository = smbRepository;
    this.syncManager = syncManager;
    this.executor = Executors.newSingleThreadExecutor();
    this.errorHandler = SmartErrorHandler.getInstance();

    LogUtils.d("MainViewModel", "MainViewModel initialized");

    // Load connections when the ViewModel is created
    loadConnections();

    // Debug: Add immediate debug log for connections
    LogUtils.d("MainViewModel", "MainViewModel created, connections LiveData initialized");
    loadSyncConfigs();
  }

  /** Gets the list of connections as LiveData. */
  public @NonNull LiveData<List<SmbConnection>> getConnections() {
    return connections;
  }

  /** Gets the list of sync configurations as LiveData. */
  public @NonNull LiveData<List<SyncConfig>> getSyncConfigs() {
    return syncConfigs;
  }

  /** Gets the loading state as LiveData. */
  public @NonNull LiveData<Boolean> isLoading() {
    return isLoading;
  }

  /** Gets the error message as LiveData. */
  public @NonNull LiveData<ErrorMessage> getErrorMessage() {
    return errorMessage;
  }

  /** Loads sync configurations from the database. */
  public void loadSyncConfigs() {
    executor.execute(
        () -> {
          try {
            LogUtils.d("MainViewModel", "Loading sync configurations");
            List<SyncConfig> configs = syncManager.getAllSyncConfigs();
            syncConfigs.postValue(configs);
            LogUtils.d(
                "MainViewModel",
                "Loaded " + (configs != null ? configs.size() : 0) + " sync configurations");
          } catch (Exception e) {
            LogUtils.e("MainViewModel", "Failed to load sync configurations: " + e.getMessage());
            errorHandler.recordError(
                e, "MainViewModel.loadSyncConfigs", SmartErrorHandler.ErrorSeverity.MEDIUM);
          }
        });
  }

  /**
   * Triggers an immediate synchronization for a specific configuration.
   *
   * @param configId The ID of the sync configuration to trigger
   */
  public void triggerSync(@NonNull String configId) {
    executor.execute(
        () -> {
          try {
            LogUtils.i("MainViewModel", "Triggering manual sync for config: " + configId);
            syncManager.triggerImmediateSync(configId);
          } catch (Exception e) {
            LogUtils.e("MainViewModel", "Failed to trigger sync: " + e.getMessage());
            errorHandler.recordError(
                e, "MainViewModel.triggerSync", SmartErrorHandler.ErrorSeverity.MEDIUM);
          }
        });
  }

  /**
   * Pauses or resumes a sync configuration. A paused sync keeps its settings and its sync state but
   * does not run until it is resumed.
   *
   * @param configId The ID of the sync configuration
   * @param enabled false to pause, true to resume
   */
  public void setSyncEnabled(@NonNull String configId, boolean enabled) {
    executor.execute(
        () -> {
          try {
            syncManager.setConfigEnabled(configId, enabled);
          } catch (Exception e) {
            LogUtils.e("MainViewModel", "Failed to change sync state: " + e.getMessage());
            errorHandler.recordError(
                e, "MainViewModel.setSyncEnabled", SmartErrorHandler.ErrorSeverity.MEDIUM);
          }
          loadSyncConfigs();
        });
  }

  /**
   * Stops a running synchronization of a specific configuration.
   *
   * @param configId The ID of the sync configuration to stop
   * @param stopPeriodicRun true if the config is synced by the periodic run, not by "Sync Now"
   */
  public void stopSync(@NonNull String configId, boolean stopPeriodicRun) {
    executor.execute(
        () -> {
          try {
            syncManager.stopSync(configId, stopPeriodicRun);
          } catch (Exception e) {
            LogUtils.e("MainViewModel", "Failed to stop sync: " + e.getMessage());
            errorHandler.recordError(
                e, "MainViewModel.stopSync", SmartErrorHandler.ErrorSeverity.MEDIUM);
          }
        });
  }

  /**
   * Updates an existing sync configuration.
   *
   * @param config The sync configuration to update
   */
  public void updateSyncConfig(@NonNull SyncConfig config) {
    LogUtils.d("MainViewModel", "Updating sync config: " + config.getId());
    syncManager.updateSyncConfig(config);
    loadSyncConfigs();
  }

  /** Gives a sync configuration another connection; see {@link SyncManager#changeConnection}. */
  public void changeSyncConnection(@NonNull SyncConfig config, @NonNull String connectionId) {
    syncManager.changeConnection(config, connectionId);
    loadSyncConfigs();
  }

  /**
   * Edits a sync configuration including its local folder; see {@link SyncManager#editSyncConfig}.
   * A new folder starts the sync afresh.
   */
  public void editSyncConfig(
      @NonNull SyncConfig config,
      @NonNull android.net.Uri localFolderUri,
      @NonNull String localFolderDisplayName,
      @NonNull de.schliweb.sambalite.sync.SyncDirection direction,
      int intervalMinutes,
      boolean wifiOnly,
      boolean mirror,
      boolean mirrorUseTrash) {
    syncManager.editSyncConfig(
        config,
        localFolderUri,
        localFolderDisplayName,
        direction,
        intervalMinutes,
        wifiOnly,
        mirror,
        mirrorUseTrash);
    loadSyncConfigs();
  }

  /**
   * Deletes a sync configuration.
   *
   * @param configId The ID of the sync configuration to delete
   */
  public void deleteSyncConfig(@NonNull String configId) {
    LogUtils.d("MainViewModel", "Deleting sync configuration with ID: " + configId);
    executor.execute(
        () -> {
          try {
            syncManager.removeSyncConfig(configId);
            LogUtils.i("MainViewModel", "Sync configuration deleted successfully: " + configId);
            loadSyncConfigs(); // Reload the list
          } catch (Exception e) {
            LogUtils.e("MainViewModel", "Failed to delete sync configuration: " + e.getMessage());
            errorHandler.recordError(
                e, "MainViewModel.deleteSyncConfig", SmartErrorHandler.ErrorSeverity.MEDIUM);
          }
        });
  }

  /** Loads the list of connections from the repository. */
  public void loadConnections() {
    LogUtils.d("MainViewModel", "Loading connections");
    executor.execute(
        () -> {
          try {
            List<SmbConnection> connectionList = connectionRepository.getAllConnections();
            connections.postValue(connectionList);
            LogUtils.d("MainViewModel", "Loaded " + connectionList.size() + " connections");
          } catch (Exception e) {
            LogUtils.e("MainViewModel", "Failed to load connections: " + e.getMessage());

            // Record connection error
            errorHandler.recordError(
                e, "MainViewModel.loadConnections", SmartErrorHandler.ErrorSeverity.HIGH);

            errorMessage.postValue(
                new ErrorMessage(R.string.connections_load_failed, e.getMessage()));
          }
        });
  }

  /**
   * Saves a connection to the repository.
   *
   * @param connection The connection to save
   */
  public void saveConnection(@NonNull SmbConnection connection) {
    LogUtils.d("MainViewModel", "Saving connection: " + connection.getName());
    executor.execute(
        () -> {
          try {
            connectionRepository.saveConnection(connection);
            // An edited connection may point at another server or share: no old folder listings
            de.schliweb.sambalite.cache.IntelligentCacheManager.invalidateConnectionIfInitialized(
                connection);
            LogUtils.i("MainViewModel", "Connection saved successfully: " + connection.getName());
            loadConnections(); // Reload the list
          } catch (Exception e) {
            LogUtils.e("MainViewModel", "Failed to save connection: " + e.getMessage());

            // Record save error
            errorHandler.recordError(
                e, "MainViewModel.saveConnection", SmartErrorHandler.ErrorSeverity.MEDIUM);

            errorMessage.postValue(
                new ErrorMessage(R.string.connection_save_failed, e.getMessage()));
          }
        });
  }

  /**
   * Deletes a connection from the repository.
   *
   * @param connectionId The ID of the connection to delete
   */
  public void deleteConnection(@NonNull String connectionId) {
    LogUtils.d("MainViewModel", "Deleting connection with ID: " + connectionId);
    executor.execute(
        () -> {
          try {
            connectionRepository.deleteConnection(connectionId);
            SmbConnection deleted = new SmbConnection();
            deleted.setId(connectionId);
            de.schliweb.sambalite.cache.IntelligentCacheManager.invalidateConnectionIfInitialized(
                deleted);
            syncManager.removeConfigsForConnection(connectionId);
            LogUtils.i("MainViewModel", "Connection deleted successfully: " + connectionId);
            loadConnections(); // Reload the list
            loadSyncConfigs(); // Its sync configs are gone as well
          } catch (Exception e) {
            LogUtils.e("MainViewModel", "Failed to delete connection: " + e.getMessage());

            // Record delete error
            errorHandler.recordError(
                e, "MainViewModel.deleteConnection", SmartErrorHandler.ErrorSeverity.MEDIUM);

            errorMessage.postValue(
                new ErrorMessage(R.string.connection_delete_failed, e.getMessage()));
          }
        });
  }

  /**
   * Tests a connection to an SMB server.
   *
   * @param connection The connection to test
   * @param callback Callback to be called with the result
   */
  public void testConnection(
      @NonNull SmbConnection connection, @Nullable ConnectionTestCallback callback) {
    LogUtils.d(
        "MainViewModel",
        "Testing connection to: " + connection.getServer() + "/" + connection.getShare());
    isLoading.setValue(true);

    executor.execute(
        () -> {
          try {
            boolean success =
                de.schliweb.sambalite.util.InteractiveCalls.withTimeout(
                    () -> smbRepository.testConnection(connection));
            String detail = null;
            if (success) {
              try {
                detail = smbRepository.getConnectionSecurityInfo(connection);
              } catch (Exception e) {
                LogUtils.w(
                    "MainViewModel", "Could not read connection security: " + e.getMessage());
              }
            }
            isLoading.postValue(false);
            if (success) {
              LogUtils.i("MainViewModel", "Connection test successful: " + detail);
            } else {
              LogUtils.w("MainViewModel", "Connection test failed: " + connection.getName());
            }
            callback.onResult(success, detail);
          } catch (Exception e) {
            LogUtils.e("MainViewModel", "Connection test error: " + e.getMessage());

            // Record network/SMB error
            errorHandler.recordError(
                e, "MainViewModel.testConnection", SmartErrorHandler.ErrorSeverity.MEDIUM);

            isLoading.postValue(false);
            callback.onResult(false, describeFailure(e));
          }
        });
  }

  /**
   * Joins the messages of an exception and its causes. The repository wraps SMB errors (e.g. {@code
   * STATUS_LOGON_FAILURE}) in a generic "Failed to execute share operation" exception, so the
   * reason is only found in the cause chain.
   *
   * @param error the exception thrown by the connection test
   * @return the messages of the exception and its causes, separated by ": "
   */
  @NonNull
  public static String describeFailure(@NonNull Throwable error) {
    StringBuilder text = new StringBuilder();
    java.util.Set<Throwable> seen =
        java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    for (Throwable t = error; t != null && seen.add(t); t = t.getCause()) {
      String message = t.getMessage();
      if (message == null || message.trim().isEmpty()) {
        message = t.getClass().getSimpleName();
      }
      if (text.indexOf(message) >= 0) {
        continue;
      }
      if (text.length() > 0) {
        text.append(": ");
      }
      text.append(message.trim());
    }
    return text.toString();
  }

  /**
   * Checks whether the given default folder exists on the server. If the existence check itself
   * fails (e.g. server unreachable), the folder is treated as existing so saving is not blocked.
   *
   * @param connection The connection to check the folder on
   * @param path The share-relative folder path to check
   * @param callback Callback to be called with the result
   */
  public void checkDefaultFolder(
      @NonNull SmbConnection connection,
      @NonNull String path,
      @NonNull DefaultFolderCheckCallback callback) {
    LogUtils.d("MainViewModel", "Checking default folder existence: " + path);
    isLoading.setValue(true);

    executor.execute(
        () -> {
          boolean exists;
          try {
            exists =
                de.schliweb.sambalite.util.InteractiveCalls.withTimeout(
                    () -> smbRepository.folderExists(connection, path));
          } catch (Exception e) {
            LogUtils.w("MainViewModel", "Default folder check failed: " + e.getMessage());
            // Cannot verify (e.g. server offline): do not block saving
            exists = true;
          }
          isLoading.postValue(false);
          callback.onResult(exists);
        });
  }

  /** Lists shares available on the specified server. */
  public void listShares(@NonNull SmbConnection connection, @Nullable ShareListCallback callback) {
    LogUtils.d("MainViewModel", "Listing shares for server: " + connection.getServer());
    executor.execute(
        () -> {
          try {
            List<String> shares = smbRepository.listShares(connection);
            LogUtils.i(
                "MainViewModel",
                "Found " + shares.size() + " shares on server: " + connection.getServer());
            callback.onSuccess(shares);
          } catch (Exception e) {
            String error =
                "Failed to list shares on server " + connection.getServer() + ": " + e.getMessage();
            LogUtils.e("MainViewModel", error);
            LogUtils.e(e, "Share listing exception details");

            // Record SMB/network error
            errorHandler.recordError(
                e, "MainViewModel.listShares", SmartErrorHandler.ErrorSeverity.MEDIUM);

            callback.onError(error);
          }
        });
  }

  /** Callback interface for default folder existence checks. */
  public interface DefaultFolderCheckCallback {
    void onResult(boolean exists);
  }

  /** Callback interface for connection testing. */
  public interface ConnectionTestCallback {
    /**
     * Called with the outcome of the test.
     *
     * @param success whether the connection could be opened
     * @param detail on success the negotiated protocol and cipher (may be null), on failure the
     *     technical error including its causes
     */
    void onResult(boolean success, @Nullable String detail);
  }

  /** Callback interface for share listing operations. */
  public interface ShareListCallback {
    void onSuccess(@NonNull List<String> shares);

    void onError(@NonNull String error);
  }

  // ---------------------------------------------------------------------------------------------
  // Connection files (issue #48)

  /**
   * A connection file read for import, waiting for the user to pick the connections. Kept here so
   * the preview survives a rotation; the activity clears it when the dialog is closed.
   */
  public static final class ImportPreview {
    @NonNull public final ConnectionFile.ParseResult result;

    /** Per entry of {@link ConnectionFile.ParseResult#entries}: already saved on this device. */
    @NonNull public final boolean[] alreadySaved;

    /** Per entry: selected for import. The dialog updates it, so a rotation keeps the choice. */
    @NonNull public final boolean[] selected;

    ImportPreview(@NonNull ConnectionFile.ParseResult result, @NonNull boolean[] alreadySaved) {
      this.result = result;
      this.alreadySaved = alreadySaved;
      this.selected = new boolean[alreadySaved.length];
      for (int i = 0; i < selected.length; i++) selected[i] = !alreadySaved[i];
    }
  }

  /**
   * A message about an import or export for the main screen: a string or plurals resource with an
   * optional count and technical detail. The activity resolves it and then clears it.
   */
  public static final class ConnectionFileMessage {
    @androidx.annotation.StringRes public final int textRes;
    @androidx.annotation.PluralsRes public final int pluralsRes;
    public final int count;
    public final int credentialsNeeded;
    @NonNull public final String detail;

    ConnectionFileMessage(
        int textRes, int pluralsRes, int count, int credentialsNeeded, @Nullable String detail) {
      this.textRes = textRes;
      this.pluralsRes = pluralsRes;
      this.count = count;
      this.credentialsNeeded = credentialsNeeded;
      this.detail = detail != null ? detail : "";
    }

    static ConnectionFileMessage text(int textRes, @Nullable String detail) {
      return new ConnectionFileMessage(textRes, 0, 0, 0, detail);
    }
  }

  private final MutableLiveData<ImportPreview> importPreview = new MutableLiveData<>();
  private final MutableLiveData<ConnectionFileMessage> connectionFileMessage =
      new MutableLiveData<>();

  /** Connections chosen for an export while the system file picker is open. */
  @Nullable private List<String> pendingExportIds;

  private boolean pendingExportUsernames;

  public @NonNull LiveData<ImportPreview> getImportPreview() {
    return importPreview;
  }

  public @NonNull LiveData<ConnectionFileMessage> getConnectionFileMessage() {
    return connectionFileMessage;
  }

  public void clearImportPreview() {
    importPreview.setValue(null);
  }

  public void clearConnectionFileMessage() {
    connectionFileMessage.setValue(null);
  }

  /** Reads a connection file in the background and offers its connections for import. */
  public void readConnectionFile(@NonNull ContentResolver resolver, @NonNull Uri uri) {
    executor.execute(
        () -> {
          try {
            String text = readText(resolver, uri);
            if (text == null) {
              connectionFileMessage.postValue(
                  ConnectionFileMessage.text(R.string.import_error_too_large, null));
              return;
            }
            ConnectionFile.ParseResult result = ConnectionFile.parse(text);
            if (result.entries.isEmpty() && result.skipped.isEmpty()) {
              connectionFileMessage.postValue(
                  ConnectionFileMessage.text(R.string.import_no_connections, null));
              return;
            }
            importPreview.postValue(new ImportPreview(result, markAlreadySaved(result)));
          } catch (ConnectionFile.ConnectionFileException e) {
            LogUtils.w("MainViewModel", "Not a usable connection file: " + e.getMessage());
            connectionFileMessage.postValue(
                ConnectionFileMessage.text(textFor(e.getError()), e.getMessage()));
          } catch (IOException | RuntimeException e) {
            LogUtils.e("MainViewModel", "Could not read connection file: " + e.getMessage());
            connectionFileMessage.postValue(
                ConnectionFileMessage.text(R.string.import_error_read, e.getMessage()));
          }
        });
  }

  /** Saves the connections selected in the import preview as new connections. */
  public void importConnections(@NonNull List<SmbConnection> selected) {
    executor.execute(
        () -> {
          int imported = 0;
          int credentialsNeeded = 0;
          try {
            for (SmbConnection connection : selected) {
              connection.setId(null); // saved as a new connection
              if (connectionRepository.saveConnection(connection) != null) {
                imported++;
                if (connection.isCredentialsRequired()) credentialsNeeded++;
              }
            }
            connectionFileMessage.postValue(
                new ConnectionFileMessage(
                    0, R.plurals.connections_imported, imported, credentialsNeeded, null));
          } catch (RuntimeException e) {
            LogUtils.e("MainViewModel", "Import failed: " + e.getMessage());
            connectionFileMessage.postValue(
                ConnectionFileMessage.text(R.string.connection_save_failed, e.getMessage()));
          } finally {
            loadConnections();
          }
        });
  }

  /** Remembers what to export while the system picker for the target file is open. */
  public void setPendingExport(@NonNull List<String> connectionIds, boolean includeUsernames) {
    pendingExportIds = new ArrayList<>(connectionIds);
    pendingExportUsernames = includeUsernames;
  }

  /**
   * Writes the pending export to the chosen file, or drops it if no file was chosen ({@code uri}
   * null).
   */
  public void writePendingExport(@NonNull ContentResolver resolver, @Nullable Uri uri) {
    List<String> ids = pendingExportIds;
    boolean includeUsernames = pendingExportUsernames;
    pendingExportIds = null;
    if (uri == null || ids == null) return;
    executor.execute(
        () -> {
          try {
            List<SmbConnection> chosen = new ArrayList<>();
            for (SmbConnection connection : connectionRepository.getAllConnections()) {
              if (ids.contains(connection.getId())) chosen.add(connection);
            }
            byte[] bytes =
                ConnectionFile.write(chosen, includeUsernames).getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = resolver.openOutputStream(uri, "wt")) {
              if (out == null) throw new IOException("No output stream for " + uri);
              out.write(bytes);
            }
            connectionFileMessage.postValue(
                new ConnectionFileMessage(
                    0, R.plurals.connections_exported, chosen.size(), 0, null));
          } catch (IOException | RuntimeException e) {
            LogUtils.e("MainViewModel", "Export failed: " + e.getMessage());
            connectionFileMessage.postValue(
                ConnectionFileMessage.text(R.string.export_failed, e.getMessage()));
          }
        });
  }

  /** Reads the file as UTF-8, or returns null if it is larger than a connection file can be. */
  @Nullable
  private static String readText(ContentResolver resolver, Uri uri) throws IOException {
    try (InputStream in = resolver.openInputStream(uri)) {
      if (in == null) throw new IOException("No input stream for " + uri);
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buffer = new byte[8192];
      int read;
      while ((read = in.read(buffer)) != -1) {
        out.write(buffer, 0, read);
        if (out.size() > ConnectionFile.MAX_BYTES) return null;
      }
      return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
  }

  private boolean[] markAlreadySaved(ConnectionFile.ParseResult result) {
    Set<String> saved = new HashSet<>();
    List<SmbConnection> existing = connectionRepository.getAllConnections();
    for (SmbConnection connection :
        existing != null ? existing : Collections.<SmbConnection>emptyList()) {
      saved.add(identity(connection));
    }
    boolean[] alreadySaved = new boolean[result.entries.size()];
    for (int i = 0; i < alreadySaved.length; i++) {
      alreadySaved[i] = saved.contains(identity(result.entries.get(i).connection));
    }
    return alreadySaved;
  }

  /** Server, port and share: two connections with the same identity reach the same place. */
  static String identity(@NonNull SmbConnection connection) {
    String server = connection.getServer() != null ? connection.getServer() : "";
    String share = connection.getShare() != null ? connection.getShare() : "";
    return server.trim().toLowerCase(Locale.ROOT)
        + ":"
        + connection.getPort()
        + "/"
        + share.trim().toLowerCase(Locale.ROOT);
  }

  private static int textFor(ConnectionFile.FileError error) {
    switch (error) {
      case NEWER_VERSION:
        return R.string.import_error_newer_version;
      case TOO_LARGE:
        return R.string.import_error_too_large;
      case NOT_A_CONNECTION_FILE:
      default:
        return R.string.import_error_not_a_file;
    }
  }

  /** Returns the tracker of finished sync work already announced on the main screen. */
  @NonNull
  SyncWorkReporter getSyncWorkReporter() {
    return syncWorkReporter;
  }
}
