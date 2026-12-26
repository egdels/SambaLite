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

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.NotificationManagerCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.SambaLiteApp;
import de.schliweb.sambalite.data.background.BackgroundSmbManager;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.di.AppComponent;
import de.schliweb.sambalite.security.BiometricAuthHelper;
import de.schliweb.sambalite.support.InstallSource;
import de.schliweb.sambalite.support.RatingHint;
import de.schliweb.sambalite.support.SupportLinks;
import de.schliweb.sambalite.support.SupportSheet;
import de.schliweb.sambalite.sync.SyncConfig;
import de.schliweb.sambalite.sync.SyncDirection;
import de.schliweb.sambalite.sync.SyncManager;
import de.schliweb.sambalite.ui.adapters.SharesAdapter;
import de.schliweb.sambalite.ui.controllers.ConnectionFileController;
import de.schliweb.sambalite.ui.dialogs.NetworkSearchDialog;
import de.schliweb.sambalite.ui.utils.LoadingIndicator;
import de.schliweb.sambalite.ui.utils.TransferErrorText;
import de.schliweb.sambalite.util.*;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import javax.inject.Inject;

/**
 * Main entry point for the SambaLite app. Displays a list of saved SMB connections and allows
 * adding new ones.
 */
public class MainActivity extends AppCompatActivity
    implements ConnectionAdapter.OnConnectionClickListener {

  private static final String INVALID_SHARE_NAME_CHARS = "/\\:*?\"<>|";
  // Like share names but '/' and '\' are allowed as folder separators
  private static final String INVALID_INITIAL_PATH_CHARS = ":*?\"<>|";

  @Inject ViewModelProvider.Factory viewModelFactory;

  @Inject BackgroundSmbManager backgroundSmbManager;

  private MainViewModel viewModel;
  private ConnectionAdapter adapter;
  private SyncConfigAdapter syncAdapter;

  private final java.util.concurrent.ExecutorService syncHealthExecutor =
      java.util.concurrent.Executors.newSingleThreadExecutor();
  private LoadingIndicator loadingIndicator;
  private com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton fab;
  private NetworkScanner networkScanner;
  private SmbServiceDiscovery smbServiceDiscovery;
  private PreferencesManager preferencesManager;

  // Track running sync config IDs from WorkManager to apply after config reloads
  private final Set<String> currentRunningConfigIds = new HashSet<>();
  private boolean currentAnySyncRunning = false;

  // Temporary flags for share discovery to honor per-connection security during discovery
  boolean discoverRequireEncrypt = false;
  boolean discoverRequireSigning = false;
  int discoverPort = SmbConnection.DEFAULT_PORT;

  /**
   * Counts share discoveries; only the newest may update the dialog. Typing the server starts an
   * anonymous discovery and the credentials start another one; a slow anonymous attempt that fails
   * must not replace the list found with the credentials.
   */
  private final java.util.concurrent.atomic.AtomicInteger shareDiscoveryGeneration =
      new java.util.concurrent.atomic.AtomicInteger();

  /** Import and export of connection files (#48); created in onCreate. */
  private ConnectionFileController connectionFileController;

  // Felder (optional, um Erstversuch zu tracken – vermeidet aggressives "ab in die Settings")
  private static final String PREFS = "perm_prefs";
  private static final String KEY_ASKED_NOTIF_ONCE = "asked_notif_once";
  // The user chose "Do not show again" in a notification dialog (#58): the start asks no more
  private static final String KEY_NOTIF_DO_NOT_ASK = "notif_do_not_ask";

  /** Local folder chosen in the open "Edit Sync" dialog, and the view that shows it. */
  @Nullable private android.net.Uri editSyncFolderUri;

  @Nullable private String editSyncFolderName;
  @Nullable private TextView editSyncFolderDisplay;

  /** The config edited in the open "Edit Sync" dialog, for the folder collision check. */
  @Nullable private SyncConfig editSyncConfig;

  /** Asks once for the location in uploaded photos (#55). */
  private final MediaLocationPrompt mediaLocationPrompt =
      new MediaLocationPrompt(this, (action, args) -> {}); // nothing waits for the answer here

  /** The next question of the start, once the notification question is answered or closed. */
  @Nullable private Runnable afterNotificationQuestion;

  private final ActivityResultLauncher<android.net.Uri> pickEditSyncFolder =
      registerForActivityResult(
          new ActivityResultContracts.OpenDocumentTree(),
          uri -> {
            if (uri == null || editSyncFolderDisplay == null) return;
            // Check the folder right away, while the dialog is open: a check in the Save button
            // would come after the dialog is gone, and all other changes would be lost with it.
            // The previous folder stays selected.
            Integer collision = folderCollisionMessage(uri, editSyncConfig);
            if (collision != null) {
              new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                  .setMessage(collision)
                  .setPositiveButton(android.R.string.ok, null)
                  .show();
              return;
            }
            // Keep the access beyond this process at once: picking the same folder again (after
            // its permission was lost) leaves the URI unchanged, so the edit would not take it.
            try {
              getContentResolver()
                  .takePersistableUriPermission(
                      uri,
                      Intent.FLAG_GRANT_READ_URI_PERMISSION
                          | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (SecurityException e) {
              LogUtils.w("MainActivity", "Could not keep folder permission: " + e.getMessage());
            }
            androidx.documentfile.provider.DocumentFile folder =
                androidx.documentfile.provider.DocumentFile.fromTreeUri(this, uri);
            String name = folder != null ? folder.getName() : null;
            editSyncFolderUri = uri;
            editSyncFolderName = name != null ? name : uri.getLastPathSegment();
            editSyncFolderDisplay.setText(editSyncFolderName);
          });

  private final ActivityResultLauncher<String> requestNotifPermission =
      registerForActivityResult(
          new ActivityResultContracts.RequestPermission(),
          isGranted -> {
            Runnable then =
                afterNotificationQuestion != null ? afterNotificationQuestion : () -> {};
            afterNotificationQuestion = null;
            // Whatever the answer, go on. A "no" is not followed by a second dialog about the same
            // thing right away; the next start explains what notifications are for and offers
            // "Do not show again".
            LogUtils.d("MainActivity", "Notification permission granted: " + isGranted);
            then.run();
          });

  /**
   * Asks for notifications if they are off, then runs {@code then} once that question is answered
   * or closed (right away if there is none): the questions of the start come one after the other.
   */
  private void maybeRequestNotificationPermission(@NonNull Runnable then) {
    if (Build.VERSION.SDK_INT < 33
        || getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_NOTIF_DO_NOT_ASK, false)) {
      then.run();
      return;
    }

    // 1) Ist die Runtime-Permission schon erteilt?
    if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
        != PackageManager.PERMISSION_GRANTED) {

      // Schon mal gefragt? Dann ggf. Rationale – sonst direkt den System-Prompt
      boolean askedOnce =
          getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_ASKED_NOTIF_ONCE, false);

      if (shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
        showNotifRationale(then); // erklärt kurz & triggert danach request
      } else {
        // Erster Versuch: direkt anfragen (zeigt System-Dialog)
        if (!askedOnce) {
          getSharedPreferences(PREFS, MODE_PRIVATE)
              .edit()
              .putBoolean(KEY_ASKED_NOTIF_ONCE, true)
              .apply();
          afterNotificationQuestion = then;
          requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
        } else {
          // Wiederholt abgelehnt (oder OEM-Sonderfall): freundlich zu den Einstellungen anbieten
          showGoToSettingsDialog(then);
        }
      }
      return;
    }

    // 2) Permission ist erteilt -> sind App-Notifications evtl. global aus?
    if (!NotificationManagerCompat.from(this).areNotificationsEnabled()) {
      // Nicht automatisch springen – erst einen Dialog mit Button anbieten:
      showGoToSettingsDialog(then);
    } else {
      then.run();
    }
  }

  @android.annotation.SuppressLint("InlinedApi") // guarded by Build.VERSION.SDK_INT >= 33
  private void showNotifRationale(@NonNull Runnable then) {
    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.permission_title_notifications)
        .setMessage(R.string.permission_explain_notifications)
        .setPositiveButton(
            android.R.string.ok,
            (d, w) -> {
              afterNotificationQuestion = then;
              requestNotifPermission.launch(Manifest.permission.POST_NOTIFICATIONS);
            })
        .setNegativeButton(android.R.string.cancel, (d, w) -> then.run())
        .setNeutralButton(
            R.string.do_not_show_again,
            (d, w) -> {
              doNotAskForNotificationsAgain();
              then.run();
            })
        .setOnCancelListener(d -> then.run())
        .show();
  }

  private void showGoToSettingsDialog(@NonNull Runnable then) {
    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.permission_title_notifications)
        .setMessage(R.string.permission_explain_notifications)
        .setPositiveButton(R.string.open_settings, (d, w) -> openAppNotificationSettings())
        .setNegativeButton(android.R.string.cancel, null)
        .setNeutralButton(R.string.do_not_show_again, (d, w) -> doNotAskForNotificationsAgain())
        .setOnDismissListener(d -> then.run())
        .show();
  }

  private void doNotAskForNotificationsAgain() {
    getSharedPreferences(PREFS, MODE_PRIVATE).edit().putBoolean(KEY_NOTIF_DO_NOT_ASK, true).apply();
  }

  private void openAppNotificationSettings() {
    Intent intent =
        new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
    startActivity(intent);
  }

  @Override
  protected void onCreate(@Nullable Bundle savedInstanceState) {
    LogUtils.d("MainActivity", "onCreate called");

    // Initialize loading indicator
    loadingIndicator = new LoadingIndicator(this);
    LogUtils.d("MainActivity", "Loading indicator initialized");

    // Initialize network scanner
    networkScanner = new NetworkScanner(this);
    smbServiceDiscovery = new SmbServiceDiscovery(this);
    LogUtils.d("MainActivity", "Network scanner initialized");

    // Initialize preferences manager
    preferencesManager = new PreferencesManager(this);
    LogUtils.d("MainActivity", "Preferences manager initialized");

    // Get the Dagger component and inject dependencies
    AppComponent appComponent = ((SambaLiteApp) getApplication()).getAppComponent();
    appComponent.inject(this);
    LogUtils.d("MainActivity", "Dependencies injected");

    // Ensure background service is running (restores foreground notification after quit+reopen)
    if (backgroundSmbManager != null) {
      backgroundSmbManager.ensureServiceRunning();
    }

    super.onCreate(savedInstanceState);

    // Configure edge-to-edge display with backward-compatible helper
    EdgeToEdge.enable(this);

    setContentView(R.layout.activity_main);
    LogUtils.d("MainActivity", "Content view set");

    // Set up the toolbar as action bar
    androidx.appcompat.widget.Toolbar toolbar = findViewById(R.id.toolbar);
    if (toolbar != null) {
      de.schliweb.sambalite.ui.utils.UIHelper.applyHorizontalSystemInsets(toolbar);
    }
    if (toolbar != null) {
      setSupportActionBar(toolbar);
      LogUtils.d("MainActivity", "Toolbar set as action bar");
    } else {
      LogUtils.w("MainActivity", "Toolbar not found in layout");
    }

    // Initialize ViewModel
    viewModel = new ViewModelProvider(this, viewModelFactory).get(MainViewModel.class);
    LogUtils.d("MainActivity", "ViewModel initialized");

    // Set up RecyclerView
    RecyclerView recyclerView = findViewById(R.id.connections_recycler_view);
    recyclerView.setLayoutManager(new LinearLayoutManager(this));
    adapter = new ConnectionAdapter();
    adapter.setOnConnectionClickListener(this);
    recyclerView.setAdapter(adapter);
    LogUtils.d("MainActivity", "RecyclerView and adapter set up");

    // Set up Sync RecyclerView
    RecyclerView syncRecyclerView = findViewById(R.id.sync_recycler_view);
    syncRecyclerView.setLayoutManager(new LinearLayoutManager(this));
    syncAdapter = new SyncConfigAdapter();
    syncAdapter.setOnSyncClickListener(
        new SyncConfigAdapter.OnSyncClickListener() {
          @Override
          public void onSyncClick(@NonNull SyncConfig config) {
            LogUtils.d("MainActivity", "Sync config clicked: " + config.getId());
          }

          @Override
          public void onOptionsClick(@NonNull View view, @NonNull SyncConfig config) {
            showSyncOptions(view, config);
          }
        });
    syncRecyclerView.setAdapter(syncAdapter);
    LogUtils.d("MainActivity", "Sync RecyclerView and adapter set up");

    // Long click functionality is used for connection options including delete
    LogUtils.d("MainActivity", "Long click functionality for connection options is already set up");

    // Set up FAB for adding new connections with enhanced animation
    fab = findViewById(R.id.fab_add_connection);
    if (fab != null) {
      fab.setOnClickListener(
          v -> {
            v.setEnabled(false);
            EnhancedUIUtils.scaleUp(v);
            showAddConnectionDialog();
            v.postDelayed(() -> v.setEnabled(true), 500);
          });
      EnhancedUIUtils.addRippleEffect(fab);
      LogUtils.d("MainActivity", "FAB set up with enhanced animations");
    } else {
      LogUtils.w("MainActivity", "FAB not found in layout");
    }

    // Get UI elements for empty state management
    View welcomeCard = findViewById(R.id.welcome_card);
    View connectionsHeader = findViewById(R.id.connections_header);
    View syncHeader = findViewById(R.id.sync_header);

    // Observe connections
    viewModel
        .getConnections()
        .observe(
            this,
            connections -> {
              LogUtils.d(
                  "MainActivity", "Connections updated: " + connections.size() + " connections");
              LogUtils.d(
                  "MainActivity",
                  "Connections list: " + (connections != null ? connections.toString() : "null"));
              adapter.setConnections(connections);
              syncAdapter.setConnections(connections);

              // Manage empty state visibility
              if (connections == null || connections.isEmpty()) {
                LogUtils.d("MainActivity", "No connections available - showing welcome card");
                if (welcomeCard != null) welcomeCard.setVisibility(View.VISIBLE);
                if (connectionsHeader != null) connectionsHeader.setVisibility(View.GONE);
              } else {
                LogUtils.d("MainActivity", "Connections available - hiding welcome card");
                if (welcomeCard != null) welcomeCard.setVisibility(View.GONE);
                if (connectionsHeader != null) connectionsHeader.setVisibility(View.VISIBLE);
              }
              updateRatingHint();
            });

    // Observe sync configurations
    viewModel
        .getSyncConfigs()
        .observe(
            this,
            syncConfigs -> {
              int size = syncConfigs != null ? syncConfigs.size() : 0;
              LogUtils.d("MainActivity", "Sync configs updated: " + size + " configs");
              List<SyncConfig> configs =
                  syncConfigs != null ? syncConfigs : new java.util.ArrayList<>();
              // Re-apply running state from WorkManager after config reload
              applyRunningState(configs);
              syncAdapter.setSyncConfigs(configs);
              loadSyncHealth();

              if (size > 0) {
                if (syncHeader != null) syncHeader.setVisibility(View.VISIBLE);
              } else {
                if (syncHeader != null) syncHeader.setVisibility(View.GONE);
              }
            });

    observeOpenTransfers();

    connectionFileController = new ConnectionFileController(this, viewModel, this::runProtected);

    // Observe error messages with enhanced UI feedback
    viewModel
        .getErrorMessage()
        .observe(
            this,
            error -> {
              if (error != null) {
                String message = getString(error.textRes, error.detail);
                LogUtils.w("MainActivity", "Error message received: " + message);
                EnhancedUIUtils.showError(this, message);
              }
            });

    // Observe loading state with unified loading indicator
    viewModel
        .isLoading()
        .observe(
            this,
            isLoading -> {
              LogUtils.d("MainActivity", "Loading state changed: " + isLoading);
              if (isLoading) {
                // Only the connection test and the default folder check report loading here
                loadingIndicator.show(R.string.connecting_to_server);
              } else {
                loadingIndicator.hide();
              }
            });

    // Log performance metrics

    LogUtils.i("MainActivity", SimplePerformanceMonitor.getMemoryInfo());

    // Force trigger the initial connections load for debugging
    LogUtils.d("MainActivity", "Triggering initial connections load");
    viewModel.loadConnections();

    // The questions of the start, one after the other: notifications, battery optimization, and
    // for syncs that upload from before #55 the location in their photos
    // Before them, and not underneath them, what the user has to know about lost connections.
    showConnectionStoreNotice(
        () ->
            maybeRequestNotificationPermission(
                () -> checkBatteryOptimizationOnFirstRun(this::askMediaLocationForSyncs)));

    // Debug: Check if there are already connections loaded
    if (viewModel.getConnections().getValue() != null) {
      LogUtils.d(
          "MainActivity",
          "ViewModel already has connections: " + viewModel.getConnections().getValue().size());
    } else {
      LogUtils.d("MainActivity", "ViewModel connections are null at startup");
    }

    // Check if a previous operation was cancelled due to swipe-kill
    checkForCancelledOperations();

    // Observe WorkManager for sync status to refresh UI
    WorkManager.getInstance(this)
        .getWorkInfosByTagLiveData(SyncManager.UNIQUE_WORK_NAME)
        .observe(
            this,
            workInfos -> {
              int infoCount = workInfos != null ? workInfos.size() : 0;
              LogUtils.d("MainActivity", "Received " + infoCount + " work infos from WorkManager");

              boolean anySyncRunning = false;
              Set<String> runningConfigIds = new HashSet<>();
              // Finished work is kept by WorkManager and delivered on every change; announce
              // each run only once (and none that had finished before this screen started).
              List<WorkInfo> newlyFinished =
                  viewModel.getSyncWorkReporter().takeNewlyFinished(workInfos);

              if (workInfos != null) {
                for (WorkInfo workInfo : workInfos) {
                  boolean isRunning = workInfo.getState() == WorkInfo.State.RUNNING;

                  LogUtils.v(
                      "MainActivity",
                      "WorkInfo: ID="
                          + workInfo.getId()
                          + ", State="
                          + workInfo.getState()
                          + ", Tags="
                          + workInfo.getTags());

                  if (isRunning) {
                    String configId = null;
                    boolean isManual = false;
                    for (String tag : workInfo.getTags()) {
                      if (tag.equals("manual_sync")) {
                        isManual = true;
                      }
                      if (tag.startsWith("config_id:")) {
                        configId = tag.substring("config_id:".length());
                      }
                    }
                    if (configId != null) {
                      runningConfigIds.add(configId);
                    } else if (!isManual) {
                      // Periodic RUNNING worker without specific config_id; affects eligible
                      // periodic configs
                      anySyncRunning = true;
                    }
                  }

                  // Detect RETRY: state goes back to ENQUEUED while config was previously running
                  if (workInfo.getState() == WorkInfo.State.ENQUEUED) {
                    String configId = null;
                    for (String tag : workInfo.getTags()) {
                      if (tag.startsWith("config_id:")) {
                        configId = tag.substring("config_id:".length());
                      }
                    }
                    if (configId != null && currentRunningConfigIds.contains(configId)) {
                      LogUtils.i(
                          "MainActivity",
                          "Sync work "
                              + workInfo.getId()
                              + " was retried (ENQUEUED after RUNNING). Config: "
                              + configId);
                      EnhancedUIUtils.showError(
                          MainActivity.this, getString(R.string.sync_cancelled));
                    }
                  }
                }
              }

              if (!newlyFinished.isEmpty()) {
                announceFinishedSyncs(newlyFinished);
              }

              LogUtils.d(
                  "MainActivity", "Running config IDs from WorkManager: " + runningConfigIds);

              // Store running state for re-application after config reloads
              currentRunningConfigIds.clear();
              currentRunningConfigIds.addAll(runningConfigIds);
              currentAnySyncRunning = anySyncRunning;

              // Update isRunning state in current list
              List<SyncConfig> currentConfigs = viewModel.getSyncConfigs().getValue();
              if (currentConfigs != null) {
                if (applyRunningState(currentConfigs)) {
                  LogUtils.d("MainActivity", "Notifying adapter of data change");
                  syncAdapter.notifyDataSetChanged();
                  // A periodic run never "finishes" as work; when a sync of it stops running, its
                  // result is there
                  loadSyncHealth();
                }
              }
            });

    // Opened from the System Monitor to fix a sync (#50)
    handleEditSyncIntent(getIntent());
  }

  /**
   * Refreshes the sync cards and tells the user how the given, just finished sync runs ended. A
   * missing local folder or connection wins over other failures, a failure over a run that skipped
   * a WiFi-only config, which wins over success.
   */
  private void announceFinishedSyncs(@NonNull List<WorkInfo> finished) {
    boolean failed = false;
    boolean skippedWifiOnly = false;
    String missingLocalFolder = null;
    String missingConnection = null;
    for (WorkInfo workInfo : finished) {
      LogUtils.i(
          "MainActivity",
          "Sync work " + workInfo.getId() + " finished with state: " + workInfo.getState());
      String missing =
          workInfo
              .getOutputData()
              .getString(de.schliweb.sambalite.sync.FolderSyncWorker.KEY_LOCAL_FOLDER_MISSING);
      String noConnection =
          workInfo
              .getOutputData()
              .getString(de.schliweb.sambalite.sync.FolderSyncWorker.KEY_CONNECTION_MISSING);
      if (noConnection != null) missingConnection = noConnection;
      if (missing != null) {
        missingLocalFolder = missing;
      } else if (noConnection != null) {
        // told below
      } else if (workInfo.getState() == WorkInfo.State.FAILED) {
        failed = true;
      } else if (workInfo
          .getOutputData()
          .getBoolean(de.schliweb.sambalite.sync.FolderSyncWorker.KEY_SKIPPED_WIFI_ONLY, false)) {
        skippedWifiOnly = true;
      }
    }
    viewModel.loadSyncConfigs();
    if (missingLocalFolder != null) {
      EnhancedUIUtils.showError(
          this, getString(R.string.sync_local_folder_missing, missingLocalFolder));
    } else if (missingConnection != null) {
      EnhancedUIUtils.showError(
          this, getString(R.string.sync_connection_missing, missingConnection));
    } else if (failed) {
      EnhancedUIUtils.showError(this, getString(R.string.sync_failed));
    } else if (skippedWifiOnly) {
      EnhancedUIUtils.showInfo(this, getString(R.string.sync_skipped_wifi_only));
    } else {
      EnhancedUIUtils.showInfo(this, getString(R.string.sync_completed));
    }
  }

  /**
   * Applies the current WorkManager running state to the given config list.
   *
   * @param configs the list of sync configurations to update
   * @return true if any config's running state was changed
   */
  private boolean applyRunningState(List<SyncConfig> configs) {
    boolean changed = false;
    for (SyncConfig config : configs) {
      boolean nowRunning;
      if (currentRunningConfigIds.isEmpty()) {
        nowRunning = currentAnySyncRunning && config.isEnabled() && config.getIntervalMinutes() > 0;
      } else {
        nowRunning = currentRunningConfigIds.contains(config.getId());
      }
      if (config.isRunning() != nowRunning) {
        LogUtils.d(
            "MainActivity",
            "Updating config "
                + config.getId()
                + " isRunning: "
                + config.isRunning()
                + " -> "
                + nowRunning);
        config.setRunning(nowRunning);
        changed = true;
      }
    }
    return changed;
  }

  /**
   * Checks SharedPreferences for persisted state from a previous swipe-kill and shows a Snackbar to
   * inform the user about cancelled operations.
   */
  private void checkForCancelledOperations() {
    try {
      SharedPreferences prefs = getSharedPreferences("swipe_kill_state", MODE_PRIVATE);
      boolean hadActiveOps = prefs.getBoolean("had_active_operations", false);
      if (hadActiveOps) {
        String lastOp = prefs.getString("last_operation", "");
        LogUtils.i("MainActivity", "Previous operation was cancelled due to swipe-kill: " + lastOp);

        // Clear the persisted state immediately
        prefs.edit().clear().apply();

        // Show info message after a short delay to ensure the layout is ready
        View rootView = findViewById(android.R.id.content);
        if (rootView != null) {
          rootView.postDelayed(
              () ->
                  de.schliweb.sambalite.ui.utils.UIHelper.showInfo(
                      this, getString(R.string.previous_operation_cancelled)),
              500);
        }
      }
    } catch (Throwable t) {
      LogUtils.w("MainActivity", "Failed to check for cancelled operations: " + t.getMessage());
    }
  }

  @Override
  public void onConnectionClick(@NonNull SmbConnection connection) {
    LogUtils.d("MainActivity", "Connection clicked: " + connection.getName());
    runProtected(() -> proceedWithConnection(connection));
  }

  /**
   * Runs an action behind the access protection: asks for biometrics or the device PIN first if the
   * protection is on, and refuses if it is on but the device has no screen lock anymore.
   */
  private void runProtected(@NonNull Runnable action) {
    if (preferencesManager.isAuthRequiredForAccess()
        && !BiometricAuthHelper.isDeviceAuthAvailable(this)) {
      // The protection is on, but the screen lock it relies on was removed: refuse instead of
      // opening the connection unprotected
      LogUtils.w("MainActivity", "Access protection on, but no screen lock: access refused");
      showScreenLockRequiredDialog();
    } else if (preferencesManager.isAuthRequiredForAccess()) {
      BiometricAuthHelper.authenticate(
          this,
          getString(R.string.auth_title_access),
          getString(R.string.auth_subtitle_access),
          new BiometricAuthHelper.AuthCallback() {
            @Override
            public void onAuthSuccess() {
              action.run();
            }

            @Override
            public void onAuthFailure(String errorMessage) {
              EnhancedUIUtils.showError(
                  MainActivity.this, getString(R.string.auth_failed, errorMessage));
            }

            @Override
            public void onAuthCancelled() {
              LogUtils.d("MainActivity", "Authentication cancelled by user");
            }
          });
    } else {
      action.run();
    }
  }

  void proceedWithConnection(@NonNull SmbConnection connection) {

    if (connection.isIncomplete()) {
      showIncompleteConnectionDialog(connection);
      return;
    }

    if (!isValidShareName(connection.getShare())) {
      showInvalidExistingShareDialog(connection);
      return;
    }

    openFileBrowser(connection);
  }

  private boolean isValidShareName(@Nullable String share) {
    if (share == null || share.trim().isEmpty()) {
      return false;
    }
    for (int i = 0; i < share.length(); i++) {
      if (INVALID_SHARE_NAME_CHARS.indexOf(share.charAt(i)) >= 0) {
        return false;
      }
    }
    return true;
  }

  /**
   * Normalizes an optional default folder path inside the share: converts backslashes to forward
   * slashes, trims whitespace and strips leading/trailing/duplicate slashes. Returns an empty
   * string when no path is set.
   */
  static String normalizeInitialPath(@Nullable String path) {
    if (path == null) {
      return "";
    }
    String p = path.trim().replace('\\', '/');
    while (p.contains("//")) {
      p = p.replace("//", "/");
    }
    while (p.startsWith("/")) {
      p = p.substring(1);
    }
    while (p.endsWith("/")) {
      p = p.substring(0, p.length() - 1);
    }
    return p;
  }

  private boolean validateInitialPath(
      @NonNull com.google.android.material.textfield.TextInputLayout initialPathLayout,
      @Nullable String path,
      @NonNull String logPrefix) {
    if (path == null || path.trim().isEmpty()) {
      initialPathLayout.setError(null);
      return true;
    }
    for (int i = 0; i < path.length(); i++) {
      if (INVALID_INITIAL_PATH_CHARS.indexOf(path.charAt(i)) >= 0) {
        LogUtils.d("MainActivity", logPrefix + ": default folder contains invalid characters");
        initialPathLayout.setError(getString(R.string.error_default_folder_invalid));
        return false;
      }
    }
    initialPathLayout.setError(null);
    return true;
  }

  /**
   * Returns the password as typed. Unlike the other fields it is not trimmed, because leading and
   * trailing spaces are valid parts of a password.
   */
  @NonNull
  static String passwordFrom(@Nullable CharSequence text) {
    return text == null ? "" : text.toString();
  }

  /**
   * Parses the port entered in the connection dialog. An empty field means the default SMB port.
   *
   * @return the port, or -1 if the input is not a number between 1 and 65535
   */
  static int parsePort(@Nullable String text) {
    if (text == null || text.trim().isEmpty()) {
      return SmbConnection.DEFAULT_PORT;
    }
    try {
      int port = Integer.parseInt(text.trim());
      return port >= 1 && port <= 65535 ? port : -1;
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  private boolean validatePort(
      @NonNull com.google.android.material.textfield.TextInputLayout portLayout,
      @Nullable String port,
      @NonNull String logPrefix) {
    if (parsePort(port) < 0) {
      LogUtils.d("MainActivity", logPrefix + ": port is invalid");
      portLayout.setError(getString(R.string.error_port_invalid));
      return false;
    }
    portLayout.setError(null);
    return true;
  }

  private boolean validateShareName(
      @NonNull com.google.android.material.textfield.TextInputLayout shareLayout,
      @Nullable String share,
      @NonNull String logPrefix) {
    if (share == null || share.isEmpty()) {
      LogUtils.d("MainActivity", logPrefix + ": share is empty");
      shareLayout.setError(getString(R.string.error_share_required));
      return false;
    }
    if (!isValidShareName(share)) {
      LogUtils.d("MainActivity", logPrefix + ": share contains invalid characters");
      shareLayout.setError(getString(R.string.error_share_invalid));
      return false;
    }
    shareLayout.setError(null);
    return true;
  }

  private void focusFirstInvalidField(@Nullable EditText firstInvalidField) {
    if (firstInvalidField == null) {
      return;
    }
    firstInvalidField.post(
        () -> {
          firstInvalidField.requestFocus();
          firstInvalidField.setSelection(firstInvalidField.getText().length());
          InputMethodManager imm =
              (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
          if (imm != null) {
            imm.showSoftInput(firstInvalidField, InputMethodManager.SHOW_IMPLICIT);
          }
        });
  }

  /**
   * Verifies that the configured default folder exists on the server before saving the connection.
   * When no default folder is set, the connection is saved immediately. If the folder cannot be
   * found on the server, the dialog stays open and an error is shown on the default folder field.
   * When the existence check itself fails (e.g. server unreachable), the connection is saved
   * anyway.
   */
  private void saveConnectionAfterDefaultFolderCheck(
      @NonNull SmbConnection connection,
      @NonNull AlertDialog dialog,
      @NonNull com.google.android.material.textfield.TextInputLayout defaultFolderLayout,
      @NonNull com.google.android.material.textfield.TextInputEditText defaultFolderEditText) {
    String defaultFolder = connection.getInitialPath();
    if (defaultFolder == null || defaultFolder.isEmpty()) {
      persistConnectionAndDismiss(connection, dialog);
      return;
    }
    viewModel.checkDefaultFolder(
        connection,
        defaultFolder,
        exists ->
            runOnUiThread(
                () -> {
                  if (isFinishing() || isDestroyed() || !dialog.isShowing()) {
                    return;
                  }
                  if (exists) {
                    defaultFolderLayout.setError(null);
                    persistConnectionAndDismiss(connection, dialog);
                  } else {
                    LogUtils.d(
                        "MainActivity", "Default folder not found on server: " + defaultFolder);
                    defaultFolderLayout.setError(
                        getString(R.string.error_default_folder_not_found, defaultFolder));
                    focusFirstInvalidField(defaultFolderEditText);
                  }
                }));
  }

  private void persistConnectionAndDismiss(
      @NonNull SmbConnection connection, @NonNull AlertDialog dialog) {
    LogUtils.i("MainActivity", "Saving connection: " + connection.getName());
    viewModel.saveConnection(connection);
    KeyboardUtils.hideKeyboard(dialog);
    dialog.dismiss();
  }

  /** Explains that an imported connection lacks credentials or a share, and offers to edit it. */
  private void showIncompleteConnectionDialog(@NonNull SmbConnection connection) {
    int message =
        connection.isCredentialsRequired()
            ? R.string.incomplete_credentials_message
            : R.string.incomplete_share_message;
    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.incomplete_connection_title)
        .setMessage(getString(message, connection.getName()))
        .setPositiveButton(
            R.string.edit_connection, (dialog, which) -> showEditConnectionDialog(connection))
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void showInvalidExistingShareDialog(@NonNull SmbConnection connection) {
    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.invalid_share_name_title)
        .setMessage(getString(R.string.invalid_existing_share_name_message, connection.getName()))
        .setPositiveButton(
            R.string.edit_connection, (dialog, which) -> showEditConnectionDialog(connection))
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private void openFileBrowser(@NonNull SmbConnection connection) {
    // Reached only through runProtected, which has already asked for authentication
    Intent intent =
        FileBrowserActivity.withAccessGranted(
            FileBrowserActivity.createIntent(this, connection.getId()));
    startActivity(intent);
    LogUtils.i(
        "MainActivity",
        "Opening RefactoredFileBrowserActivity for connection: " + connection.getName());
  }

  @Override
  public void onConnectionOptionsClick(@NonNull SmbConnection connection) {
    LogUtils.d("MainActivity", "Connection options clicked: " + connection.getName());
    showConnectionOptionsDialog(connection);
  }

  /** Extra: the ID of a sync whose edit dialog opens, e.g. from the System Monitor (#50). */
  public static final String EXTRA_EDIT_SYNC_CONFIG_ID = "edit_sync_config_id";

  /** Returns an intent that opens the main screen with the edit dialog of a sync. */
  public static @NonNull Intent createEditSyncIntent(
      @NonNull android.content.Context context, @NonNull String configId) {
    return new Intent(context, MainActivity.class)
        .putExtra(EXTRA_EDIT_SYNC_CONFIG_ID, configId)
        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
  }

  @Override
  protected void onNewIntent(@NonNull Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    handleEditSyncIntent(intent);
  }

  private void handleEditSyncIntent(@Nullable Intent intent) {
    if (intent == null) return;
    String configId = intent.getStringExtra(EXTRA_EDIT_SYNC_CONFIG_ID);
    if (configId == null) return;
    intent.removeExtra(EXTRA_EDIT_SYNC_CONFIG_ID);
    for (SyncConfig config :
        new de.schliweb.sambalite.sync.SyncRepository(this).getAllSyncConfigs()) {
      if (config.getId().equals(configId)) {
        getWindow().getDecorView().post(() -> showEditSyncDialog(config));
        return;
      }
    }
  }

  /**
   * Shows a popup menu with options for a sync configuration.
   *
   * @param view The view to anchor the popup menu to
   * @param config The sync configuration
   */
  /**
   * Loads the state of the syncs for their cards. The run history is read in the background; with
   * many syncs it is too much for the main thread.
   */
  private void loadSyncHealth() {
    android.content.Context appContext = getApplicationContext();
    syncHealthExecutor.execute(
        () -> {
          java.util.Map<String, de.schliweb.sambalite.sync.SyncHealth> health =
              new java.util.HashMap<>();
          try {
            for (de.schliweb.sambalite.ui.monitor.SyncMonitorState.Entry entry :
                de.schliweb.sambalite.ui.monitor.SyncMonitorState.load(appContext, null).entries) {
              health.put(entry.config.getId(), entry.health);
            }
          } catch (RuntimeException e) {
            LogUtils.w("MainActivity", "Could not load the sync state: " + e.getMessage());
            return;
          }
          runOnUiThread(
              () -> {
                if (!isFinishing() && !isDestroyed() && syncAdapter != null) {
                  syncAdapter.setHealth(health);
                }
              });
        });
  }

  private void showSyncOptions(View view, SyncConfig config) {
    androidx.appcompat.widget.PopupMenu popup = new androidx.appcompat.widget.PopupMenu(this, view);
    boolean running = config.isRunning();
    // While the config syncs, "Sync Now" makes no sense; offer to stop the sync instead (#41).
    popup.getMenu().add(0, 1, 0, running ? R.string.sync_stop : R.string.sync_now);
    popup.getMenu().add(0, 5, 1, R.string.sync_show_status);
    popup.getMenu().add(0, 2, 2, R.string.sync_edit_option);
    popup.getMenu().add(0, 4, 3, config.isEnabled() ? R.string.sync_pause : R.string.sync_resume);
    popup.getMenu().add(0, 3, 4, R.string.sync_remove_option);
    if (!config.isEnabled()) {
      // A paused sync does not run; "Resume" starts it again
      popup.getMenu().findItem(1).setVisible(false);
    }

    popup.setOnMenuItemClickListener(
        item -> {
          int itemId = item.getItemId();
          if (itemId == 1 && running) {
            // Running without its own "Sync Now" work means the periodic run syncs it.
            boolean periodicRun = !currentRunningConfigIds.contains(config.getId());
            viewModel.stopSync(config.getId(), periodicRun);
            EnhancedUIUtils.showInfo(this, getString(R.string.sync_stopped));
            return true;
          } else if (itemId == 1) {
            viewModel.triggerSync(config.getId());
            EnhancedUIUtils.showInfo(this, getString(R.string.sync_running));
            return true;
          } else if (itemId == 5) {
            startActivity(
                de.schliweb.sambalite.ui.monitor.SyncStatusDetailActivity.createIntent(
                    this, config.getId()));
            return true;
          } else if (itemId == 2) {
            showEditSyncDialog(config);
            return true;
          } else if (itemId == 3) {
            confirmDeleteSync(config);
            return true;
          } else if (itemId == 4) {
            boolean pause = config.isEnabled();
            if (pause && running) {
              viewModel.stopSync(config.getId(), !currentRunningConfigIds.contains(config.getId()));
            }
            viewModel.setSyncEnabled(config.getId(), !pause);
            EnhancedUIUtils.showInfo(
                this, getString(pause ? R.string.sync_paused_info : R.string.sync_resumed));
            return true;
          }
          return false;
        });
    popup.show();
  }

  /**
   * Shows a confirmation dialog before deleting a sync configuration.
   *
   * @param config The sync configuration to delete
   */
  private void confirmDeleteSync(SyncConfig config) {
    new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
        .setTitle(R.string.sync_delete_confirm_title)
        .setMessage(
            getString(R.string.sync_delete_confirm_message, config.getLocalFolderDisplayName()))
        .setPositiveButton(
            R.string.delete,
            (dialog, which) -> {
              viewModel.deleteSyncConfig(config.getId());
              EnhancedUIUtils.showInfo(this, getString(R.string.sync_config_removed));
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  /**
   * Shows a dialog to edit an existing sync configuration.
   *
   * @param config The sync configuration to edit
   */
  private void showEditSyncDialog(SyncConfig config) {
    LogUtils.d("MainActivity", "Showing edit sync dialog for config: " + config.getId());

    View dialogView = getLayoutInflater().inflate(R.layout.dialog_sync_setup, null);

    RadioGroup directionGroup = dialogView.findViewById(R.id.sync_direction_group);
    Spinner intervalSpinner = dialogView.findViewById(R.id.sync_interval_spinner);
    com.google.android.material.textfield.TextInputEditText remotePathField =
        dialogView.findViewById(R.id.sync_remote_path);
    com.google.android.material.materialswitch.MaterialSwitch wifiOnlySwitch =
        dialogView.findViewById(R.id.sync_wifi_only_switch);
    com.google.android.material.materialswitch.MaterialSwitch mirrorSwitch =
        dialogView.findViewById(R.id.sync_mirror_switch);
    TextView mirrorWarning = dialogView.findViewById(R.id.sync_mirror_warning);
    View mirrorTrashRow = dialogView.findViewById(R.id.sync_mirror_trash_row);
    View mirrorTrashHint = dialogView.findViewById(R.id.sync_mirror_trash_hint);
    com.google.android.material.materialswitch.MaterialSwitch mirrorTrashSwitch =
        dialogView.findViewById(R.id.sync_mirror_use_trash_switch);
    TextView folderDisplay = dialogView.findViewById(R.id.sync_local_folder_display);
    Button selectFolderButton = dialogView.findViewById(R.id.sync_select_folder_button);

    // Pre-fill remote path and make it non-editable
    if (config.getRemotePath() != null && !config.getRemotePath().isEmpty()) {
      remotePathField.setText(config.getRemotePath());
    }
    remotePathField.setEnabled(false);

    // Pre-fill direction
    switch (config.getDirection()) {
      case LOCAL_TO_REMOTE:
        directionGroup.check(R.id.radio_local_to_remote);
        break;
      case REMOTE_TO_LOCAL:
        directionGroup.check(R.id.radio_remote_to_local);
        break;
      case BIDIRECTIONAL:
      default:
        directionGroup.check(R.id.radio_bidirectional);
        break;
    }

    // Setup interval spinner
    String[] intervalLabels = {
      getString(R.string.sync_interval_manual),
      getString(R.string.sync_interval_15min),
      getString(R.string.sync_interval_30min),
      getString(R.string.sync_interval_1h),
      getString(R.string.sync_interval_6h),
      getString(R.string.sync_interval_12h),
      getString(R.string.sync_interval_24h)
    };
    int[] intervalValues = {0, 15, 30, 60, 360, 720, 1440};

    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, intervalLabels);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    intervalSpinner.setAdapter(adapter);

    // Pre-select interval
    int currentInterval = config.getIntervalMinutes();
    int selectedIndex = 3; // default: 1h
    for (int i = 0; i < intervalValues.length; i++) {
      if (intervalValues[i] == currentInterval) {
        selectedIndex = i;
        break;
      }
    }
    intervalSpinner.setSelection(selectedIndex);

    // Pre-fill wifiOnly
    wifiOnlySwitch.setChecked(config.isWifiOnly());

    // Pre-fill mirror + warning visibility logic
    mirrorSwitch.setChecked(config.isMirror());
    mirrorTrashSwitch.setChecked(config.isMirrorUseTrash());
    Runnable updateMirrorWarning =
        () -> {
          int checked = directionGroup.getCheckedRadioButtonId();
          boolean oneWay =
              checked == R.id.radio_local_to_remote || checked == R.id.radio_remote_to_local;
          boolean active = mirrorSwitch.isChecked() && oneWay;
          mirrorWarning.setVisibility(active ? View.VISIBLE : View.GONE);
          mirrorTrashRow.setVisibility(active ? View.VISIBLE : View.GONE);
          mirrorTrashHint.setVisibility(active ? View.VISIBLE : View.GONE);
        };
    mirrorSwitch.setOnCheckedChangeListener((b, c) -> updateMirrorWarning.run());
    directionGroup.setOnCheckedChangeListener(
        (g, id) -> {
          updateMirrorWarning.run();
          // Uploading from now on: ask for the location in photos while the dialog is open, so
          // that it is answered before the sync is saved and runs (#55)
          if (id == R.id.radio_local_to_remote || id == R.id.radio_bidirectional) {
            mediaLocationPrompt.askOnce("edit_sync", null);
          }
        });
    updateMirrorWarning.run();

    // Pre-fill local folder display
    if (config.getLocalFolderDisplayName() != null
        && !config.getLocalFolderDisplayName().isEmpty()) {
      folderDisplay.setText(config.getLocalFolderDisplayName());
    }

    // Choosing another local folder, e.g. when the old one is gone (#50: "Edit Sync" from the
    // System Monitor). A new folder starts the sync afresh, as in the file browser.
    editSyncFolderUri = null;
    editSyncFolderName = null;
    editSyncFolderDisplay = folderDisplay;
    editSyncConfig = config;
    selectFolderButton.setVisibility(View.VISIBLE);
    selectFolderButton.setOnClickListener(
        v -> {
          try {
            pickEditSyncFolder.launch(null);
          } catch (android.content.ActivityNotFoundException e) {
            EnhancedUIUtils.showError(this, getString(R.string.sync_select_folder_first));
          }
        });

    // A sync whose saved connection is gone (deleted, or the syncs came back from a backup without
    // their connections) cannot run. Only then the dialog offers the saved connections.
    View connectionCard = dialogView.findViewById(R.id.sync_connection_card);
    Spinner connectionSpinner = dialogView.findViewById(R.id.sync_connection_spinner);
    List<SmbConnection> connectionChoices = new ArrayList<>();
    androidx.lifecycle.Observer<List<SmbConnection>> connectionObserver =
        saved -> {
          if (saved == null) return;
          connectionChoices.clear();
          for (SmbConnection c : saved) {
            if (c.getId() != null && c.getId().equals(config.getConnectionId())) {
              connectionCard.setVisibility(View.GONE);
              return;
            }
          }
          connectionChoices.addAll(saved);
          List<String> labels = new ArrayList<>();
          labels.add(getString(R.string.sync_connection_choose));
          for (SmbConnection c : saved) {
            labels.add(c.getName() + " (//" + c.getServer() + "/" + c.getShare() + ")");
          }
          ArrayAdapter<String> connectionAdapter =
              new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
          connectionAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
          connectionSpinner.setAdapter(connectionAdapter);
          connectionCard.setVisibility(View.VISIBLE);
        };
    viewModel.getConnections().observe(this, connectionObserver);

    // The layout's header is the dialog title; it reads "Edit Sync" here.
    TextView dialogTitle = dialogView.findViewById(R.id.sync_dialog_title);
    dialogTitle.setText(R.string.sync_edit_option);

    new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
        .setView(dialogView)
        .setPositiveButton(
            R.string.save,
            (dialog, which) -> {
              // Get direction
              SyncDirection direction = SyncDirection.BIDIRECTIONAL;
              int checkedId = directionGroup.getCheckedRadioButtonId();
              if (checkedId == R.id.radio_local_to_remote) {
                direction = SyncDirection.LOCAL_TO_REMOTE;
              } else if (checkedId == R.id.radio_remote_to_local) {
                direction = SyncDirection.REMOTE_TO_LOCAL;
              }

              // Get interval
              int intervalMinutes = intervalValues[intervalSpinner.getSelectedItemPosition()];

              // Get wifiOnly
              boolean wifiOnly = wifiOnlySwitch.isChecked();

              // Get mirror flag (ignored for BIDIRECTIONAL)
              boolean mirror = mirrorSwitch.isChecked() && direction != SyncDirection.BIDIRECTIONAL;
              boolean mirrorUseTrash = mirrorTrashSwitch.isChecked();

              int connectionChoice = connectionSpinner.getSelectedItemPosition();
              if (connectionCard.getVisibility() == View.VISIBLE
                  && connectionChoice >= 1
                  && connectionChoice <= connectionChoices.size()) {
                viewModel.changeSyncConnection(
                    config, connectionChoices.get(connectionChoice - 1).getId());
              }

              android.net.Uri newFolder = editSyncFolderUri;
              String newFolderName = editSyncFolderName;
              editSyncFolderDisplay = null;
              editSyncConfig = null;
              if (newFolder != null && !newFolder.toString().equals(config.getLocalFolderUri())) {
                // Checked when the folder was picked; again here in case another sync took the
                // folder meanwhile.
                Integer collision = folderCollisionMessage(newFolder, config);
                if (collision != null) {
                  EnhancedUIUtils.showError(this, getString(collision));
                  return;
                }
                viewModel.editSyncConfig(
                    config,
                    newFolder,
                    newFolderName != null ? newFolderName : "",
                    direction,
                    intervalMinutes,
                    wifiOnly,
                    mirror,
                    mirrorUseTrash);
                EnhancedUIUtils.showInfo(this, getString(R.string.sync_config_updated));
                return;
              }

              // Update config
              config.setDirection(direction);
              config.setIntervalMinutes(intervalMinutes);
              config.setWifiOnly(wifiOnly);
              config.setMirror(mirror);
              config.setMirrorUseTrash(mirrorUseTrash);

              viewModel.updateSyncConfig(config);
              EnhancedUIUtils.showInfo(this, getString(R.string.sync_config_updated));
            })
        .setNegativeButton(R.string.cancel, null)
        .setOnDismissListener(
            d -> {
              editSyncFolderDisplay = null;
              editSyncConfig = null;
              viewModel.getConnections().removeObserver(connectionObserver);
            })
        .show();
    // A sync that uploads already: answered before Save, if not answered at the start (#55)
    if (MediaLocationPrompt.uploads(config.getDirection())) {
      mediaLocationPrompt.askOnce("edit_sync", null);
    }
  }

  /**
   * Returns the message why {@code folder} cannot be the local folder of {@code config}, because
   * another sync covers it, a folder above it or one inside it; {@code null} if it can.
   */
  @Nullable
  private Integer folderCollisionMessage(
      @NonNull android.net.Uri folder, @Nullable SyncConfig config) {
    if (config != null && folder.toString().equals(config.getLocalFolderUri())) return null;
    FileBrowserActivity.LocalFolderCollisionType collision =
        FileBrowserActivity.checkLocalFolderCollision(
            folder.toString(),
            new de.schliweb.sambalite.sync.SyncRepository(this).getAllSyncConfigs(),
            config != null ? config.getId() : null);
    if (collision == null) return null;
    switch (collision) {
      case PARENT_SYNCED:
        return R.string.sync_local_parent_folder_synced;
      case CHILD_SYNCED:
        return R.string.sync_local_child_folder_synced;
      default:
        return R.string.sync_local_folder_already_synced;
    }
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent event) {
    if (event.getAction() == MotionEvent.ACTION_DOWN) {
      View v = getCurrentFocus();
      if (v instanceof com.google.android.material.textfield.TextInputEditText) {
        // Check if the touch was outside the focused text field
        float x = event.getRawX();
        float y = event.getRawY();
        int[] location = new int[2];
        v.getLocationOnScreen(location);

        if (x < location[0]
            || x > location[0] + v.getWidth()
            || y < location[1]
            || y > location[1] + v.getHeight()) {
          LogUtils.d("MainActivity", "Touch outside of text field, clearing focus");
          // Clear focus instead of hiding keyboard directly to avoid interfering with button clicks
          v.clearFocus();
        }
      }
    }
    return super.dispatchTouchEvent(event);
  }

  /** Shows a dialog for adding a new connection. */
  @SuppressWarnings("deprecation")
  private void showAddConnectionDialog() {
    LogUtils.d("MainActivity", "Showing add connection dialog");
    // Inflate the dialog layout
    View dialogView = getLayoutInflater().inflate(R.layout.dialog_add_connection, null);

    // Get references to the input fields
    com.google.android.material.textfield.TextInputLayout nameLayout =
        dialogView.findViewById(R.id.name_layout);
    com.google.android.material.textfield.TextInputLayout serverLayout =
        dialogView.findViewById(R.id.server_layout);
    com.google.android.material.textfield.TextInputLayout shareLayout =
        dialogView.findViewById(R.id.share_layout);
    com.google.android.material.textfield.TextInputEditText nameEditText =
        dialogView.findViewById(R.id.name_edit_text);
    com.google.android.material.textfield.TextInputEditText serverEditText =
        dialogView.findViewById(R.id.server_edit_text);
    com.google.android.material.textfield.TextInputLayout portLayout =
        dialogView.findViewById(R.id.port_layout);
    com.google.android.material.textfield.TextInputEditText portEditText =
        dialogView.findViewById(R.id.port_edit_text);
    com.google.android.material.textfield.TextInputEditText shareEditText =
        dialogView.findViewById(R.id.share_edit_text);
    com.google.android.material.textfield.TextInputLayout defaultFolderLayout =
        dialogView.findViewById(R.id.default_folder_layout);
    com.google.android.material.textfield.TextInputEditText defaultFolderEditText =
        dialogView.findViewById(R.id.default_folder_edit_text);
    com.google.android.material.textfield.TextInputEditText usernameEditText =
        dialogView.findViewById(R.id.username_edit_text);
    com.google.android.material.textfield.TextInputEditText passwordEditText =
        dialogView.findViewById(R.id.password_edit_text);
    com.google.android.material.textfield.TextInputEditText domainEditText =
        dialogView.findViewById(R.id.domain_edit_text);

    Button testConnectionButton = dialogView.findViewById(R.id.test_connection_button);
    Button scanNetworkButton = dialogView.findViewById(R.id.scan_network_button);
    com.google.android.material.materialswitch.MaterialSwitch encryptSwitch =
        dialogView.findViewById(R.id.encrypt_switch);
    com.google.android.material.materialswitch.MaterialSwitch signingSwitch =
        dialogView.findViewById(R.id.signing_switch);
    com.google.android.material.materialswitch.MaterialSwitch asyncTransportSwitch =
        dialogView.findViewById(R.id.async_transport_switch);

    // Get references to shares UI elements
    View sharesSection = dialogView.findViewById(R.id.shares_section);
    ProgressBar sharesProgress = dialogView.findViewById(R.id.shares_progress);
    RecyclerView sharesRecyclerView = dialogView.findViewById(R.id.shares_recycler_view);
    TextView sharesStatusText = dialogView.findViewById(R.id.shares_status_text);

    // Set up shares RecyclerView
    SharesAdapter sharesAdapter = new SharesAdapter();
    sharesRecyclerView.setLayoutManager(new LinearLayoutManager(this));
    sharesRecyclerView.setAdapter(sharesAdapter);

    // Set up share selection listener
    sharesAdapter.setOnShareSelectedListener(
        shareName -> {
          LogUtils.d("MainActivity", "Share selected: " + shareName);
          shareEditText.setText(shareName);
        });

    // Set up server field text watcher for automatic share discovery
    final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    final java.util.concurrent.atomic.AtomicReference<Runnable> pendingDiscovery =
        new java.util.concurrent.atomic.AtomicReference<>();

    // Shared discovery logic
    final Runnable triggerDiscovery =
        () -> {
          String serverText = serverEditText.getText().toString().trim();
          if (isValidServerAddress(serverText)) {
            // Cancel any pending discovery
            Runnable pending = pendingDiscovery.get();
            if (pending != null) {
              handler.removeCallbacks(pending);
            }

            Runnable discoveryTask =
                () -> {
                  discoverRequireEncrypt = (encryptSwitch != null && encryptSwitch.isChecked());
                  discoverRequireSigning = (signingSwitch != null && signingSwitch.isChecked());
                  int port = parsePort(portEditText.getText().toString());
                  discoverPort = port > 0 ? port : SmbConnection.DEFAULT_PORT;
                  discoverShares(
                      serverText,
                      usernameEditText.getText().toString().trim(),
                      passwordFrom(passwordEditText.getText()),
                      domainEditText.getText().toString().trim(),
                      sharesSection,
                      sharesProgress,
                      sharesAdapter,
                      sharesStatusText);
                };

            pendingDiscovery.set(discoveryTask);
            handler.postDelayed(discoveryTask, 1500); // Wait 1.5 seconds after user stops typing
          } else {
            sharesSection.setVisibility(View.GONE);
          }
        };

    TextWatcher discoveryWatcher =
        new TextWatcher() {
          @Override
          public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

          @Override
          public void onTextChanged(CharSequence s, int start, int before, int count) {
            Runnable pending = pendingDiscovery.get();
            if (pending != null) {
              handler.removeCallbacks(pending);
            }
          }

          @Override
          public void afterTextChanged(Editable s) {
            triggerDiscovery.run();
          }
        };

    serverEditText.addTextChangedListener(discoveryWatcher);
    portEditText.addTextChangedListener(discoveryWatcher);
    discoverSharesWhenCredentialsAreComplete(
        handler,
        pendingDiscovery,
        triggerDiscovery,
        usernameEditText,
        passwordEditText,
        domainEditText);

    // Get references to custom buttons
    Button btnSave = dialogView.findViewById(R.id.btn_save);
    Button btnCancel = dialogView.findViewById(R.id.btn_cancel);

    // Create the dialog without default buttons (using custom buttons instead)
    AlertDialog dialog =
        new MaterialAlertDialogBuilder(this)
            // The layout's header names the dialog; a builder title would repeat it
            .setView(dialogView)
            .create();

    // Prevent accidental dismissal by touching outside the dialog
    dialog.setCanceledOnTouchOutside(false);
    // No login to the server after the dialog is gone
    dialog.setOnDismissListener(d -> handler.removeCallbacksAndMessages(null));

    // Show the dialog
    dialog.show();

    // Ensure the dialog resizes when the keyboard appears so buttons remain visible
    if (dialog.getWindow() != null) {
      dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    // Set up the cancel button click listener
    btnCancel.setOnClickListener(
        v -> {
          LogUtils.d("MainActivity", "Add connection dialog cancelled");
          KeyboardUtils.hideKeyboard(dialog);
          dialog.dismiss();
        });

    // Set up the save button click listener
    btnSave.setOnClickListener(
        v -> {
          // Validate input
          LogUtils.d("MainActivity", "Validating connection input");
          boolean isValid = true;
          EditText firstInvalidField = null;

          String name = nameEditText.getText().toString().trim();
          if (name.isEmpty()) {
            LogUtils.d("MainActivity", "Validation failed: name is empty");
            nameLayout.setError(getString(R.string.error_name_required));
            if (firstInvalidField == null) firstInvalidField = nameEditText;
            isValid = false;
          } else {
            nameLayout.setError(null);
          }

          String server = serverEditText.getText().toString().trim();
          if (server.isEmpty()) {
            LogUtils.d("MainActivity", "Validation failed: server is empty");
            serverLayout.setError(getString(R.string.error_server_required));
            if (firstInvalidField == null) firstInvalidField = serverEditText;
            isValid = false;
          } else {
            serverLayout.setError(null);
          }

          String portText = portEditText.getText().toString();
          if (!validatePort(portLayout, portText, "Validation failed")) {
            if (firstInvalidField == null) firstInvalidField = portEditText;
            isValid = false;
          }

          String share = shareEditText.getText().toString().trim();
          if (!validateShareName(shareLayout, share, "Validation failed")) {
            if (firstInvalidField == null) firstInvalidField = shareEditText;
            isValid = false;
          }

          String defaultFolder = defaultFolderEditText.getText().toString();
          if (!validateInitialPath(defaultFolderLayout, defaultFolder, "Validation failed")) {
            if (firstInvalidField == null) firstInvalidField = defaultFolderEditText;
            isValid = false;
          }

          // If validation passes, save the connection
          if (isValid) {
            LogUtils.d("MainActivity", "Validation passed, creating connection object");
            SmbConnection connection = new SmbConnection();
            connection.setName(name);
            connection.setServer(server);
            connection.setPort(parsePort(portText));
            connection.setShare(share);
            connection.setInitialPath(normalizeInitialPath(defaultFolder));
            connection.setUsername(usernameEditText.getText().toString().trim());
            connection.setPassword(passwordFrom(passwordEditText.getText()));
            connection.setDomain(domainEditText.getText().toString().trim());
            if (encryptSwitch != null) connection.setEncryptData(encryptSwitch.isChecked());
            if (signingSwitch != null) connection.setSigningRequired(signingSwitch.isChecked());
            if (asyncTransportSwitch != null)
              connection.setAsyncTransport(asyncTransportSwitch.isChecked());

            LogUtils.i("MainActivity", "Saving new connection: " + name);
            saveConnectionAfterDefaultFolderCheck(
                connection, dialog, defaultFolderLayout, defaultFolderEditText);
          } else {
            focusFirstInvalidField(firstInvalidField);
          }
        });

    // Set up the test connection button
    testConnectionButton.setOnClickListener(
        v -> {
          // Validate input
          LogUtils.d("MainActivity", "Validating connection for testing");
          boolean isValid = true;
          EditText firstInvalidField = null;

          String server = serverEditText.getText().toString().trim();
          if (server.isEmpty()) {
            LogUtils.d("MainActivity", "Test validation failed: server is empty");
            serverLayout.setError(getString(R.string.error_server_required));
            if (firstInvalidField == null) firstInvalidField = serverEditText;
            isValid = false;
          } else {
            serverLayout.setError(null);
          }

          String portText = portEditText.getText().toString();
          if (!validatePort(portLayout, portText, "Test validation failed")) {
            if (firstInvalidField == null) firstInvalidField = portEditText;
            isValid = false;
          }

          String share = shareEditText.getText().toString().trim();
          if (!validateShareName(shareLayout, share, "Test validation failed")) {
            if (firstInvalidField == null) firstInvalidField = shareEditText;
            isValid = false;
          }

          // If validation passes, test the connection
          if (isValid) {
            LogUtils.d("MainActivity", "Test validation passed, creating test connection object");
            SmbConnection testConnection = new SmbConnection();
            testConnection.setServer(server);
            testConnection.setPort(parsePort(portText));
            testConnection.setShare(share);
            testConnection.setUsername(usernameEditText.getText().toString().trim());
            testConnection.setPassword(passwordFrom(passwordEditText.getText()));
            testConnection.setDomain(domainEditText.getText().toString().trim());
            if (encryptSwitch != null) testConnection.setEncryptData(encryptSwitch.isChecked());
            if (signingSwitch != null) testConnection.setSigningRequired(signingSwitch.isChecked());
            if (asyncTransportSwitch != null)
              testConnection.setAsyncTransport(asyncTransportSwitch.isChecked());

            LogUtils.i("MainActivity", "Testing connection to server: " + server);
            testConnection(testConnection);
          } else {
            focusFirstInvalidField(firstInvalidField);
          }
        });

    // Set up the scan network button
    scanNetworkButton.setOnClickListener(
        v -> {
          LogUtils.d("MainActivity", "Scan network button clicked");
          showNetworkScanDialog(serverEditText, portEditText, nameEditText);
        });
  }

  /**
   * Starts the share discovery for the credential fields only when the user leaves one of them.
   *
   * <p>The discovery logs in to the server. Started after every pause in typing, it logged in with
   * half-typed passwords: several failed logins in a row, enough for a NAS to block the device or
   * for a domain to lock the account. While a credential is being typed, a discovery that is
   * already waiting (started by the server or port field) is cancelled as well.
   */
  static void discoverSharesWhenCredentialsAreComplete(
      android.os.Handler handler,
      java.util.concurrent.atomic.AtomicReference<Runnable> pendingDiscovery,
      Runnable triggerDiscovery,
      android.widget.EditText... credentialFields) {
    TextWatcher cancelPending =
        new TextWatcher() {
          @Override
          public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

          @Override
          public void onTextChanged(CharSequence s, int start, int before, int count) {
            Runnable pending = pendingDiscovery.get();
            if (pending != null) {
              handler.removeCallbacks(pending);
            }
          }

          @Override
          public void afterTextChanged(Editable s) {}
        };
    for (android.widget.EditText field : credentialFields) {
      field.addTextChangedListener(cancelPending);
      field.setOnFocusChangeListener(
          (v, hasFocus) -> {
            if (!hasFocus) {
              triggerDiscovery.run();
            }
          });
    }
  }

  /** Shows a dialog with options for a connection. */
  private void showConnectionOptionsDialog(SmbConnection connection) {
    LogUtils.d("MainActivity", "Showing options dialog for connection: " + connection.getName());
    String[] options = {
      getString(R.string.connection_option_edit),
      getString(R.string.test_connection),
      getString(R.string.delete)
    };

    AlertDialog.Builder builder = new MaterialAlertDialogBuilder(this);
    builder
        .setTitle(connection.getName())
        .setItems(
            options,
            (dialog, which) -> {
              switch (which) {
                case 0: // Edit
                  LogUtils.d(
                      "MainActivity",
                      "Selected edit option for connection: " + connection.getName());
                  // Shows and can change the saved credentials: same protection as opening
                  runProtected(() -> showEditConnectionDialog(connection));
                  break;
                case 1: // Test Connection
                  LogUtils.d(
                      "MainActivity",
                      "Selected test option for connection: " + connection.getName());
                  testConnection(connection);
                  break;
                case 2: // Delete
                  LogUtils.d(
                      "MainActivity",
                      "Selected delete option for connection: " + connection.getName());
                  runProtected(() -> confirmDeleteConnection(connection));
                  break;
              }
            })
        .setNegativeButton(
            R.string.cancel,
            (dialog, which) -> {
              LogUtils.d("MainActivity", "Connection options dialog cancelled");
              dialog.dismiss();
            })
        .show();
  }

  /** Tests a connection and shows the result. */
  private void testConnection(SmbConnection connection) {
    LogUtils.d(
        "MainActivity",
        "Testing connection to: " + connection.getServer() + "/" + connection.getShare());
    viewModel.testConnection(
        connection,
        (success, detail) -> {
          LogUtils.d(
              "MainActivity",
              "Connection test result: " + (success ? "success" : "failure") + " - " + detail);
          runOnUiThread(
              () -> {
                String message = connectionTestMessage(success, detail);
                if (success) {
                  de.schliweb.sambalite.ui.utils.UIHelper.with(this)
                      .message(message)
                      .success()
                      .show();
                } else {
                  de.schliweb.sambalite.ui.utils.UIHelper.with(this)
                      .message(message)
                      .error()
                      .show();
                }
              });
        });
  }

  /**
   * Builds the localized result message of a connection test.
   *
   * @param success whether the test succeeded
   * @param detail on success the negotiated protocol and cipher, on failure the technical error
   * @return e.g. "Connection successful (SMB 3.1.1, AES-128-GCM)" or "Connection failed: Login to
   *     the server failed"
   */
  @NonNull
  String connectionTestMessage(boolean success, @Nullable String detail) {
    if (success) {
      if (detail == null || detail.trim().isEmpty()) {
        return getString(R.string.connection_test_success);
      }
      String security =
          detail.replace(
              SmbClientConfigs.UNENCRYPTED, getString(R.string.connection_security_unencrypted));
      return getString(R.string.connection_test_success_details, security);
    }
    String reason = TransferErrorText.shortReason(this, detail);
    return reason == null
        ? getString(R.string.connection_test_failed)
        : getString(R.string.connection_test_failed_reason, reason);
  }

  /** Shows a dialog for editing an existing connection. */
  @SuppressWarnings("deprecation")
  private void showEditConnectionDialog(SmbConnection connection) {
    LogUtils.d("MainActivity", "Showing edit connection dialog for: " + connection.getName());
    // Inflate the dialog layout
    View dialogView = getLayoutInflater().inflate(R.layout.dialog_add_connection, null);
    ((TextView) dialogView.findViewById(R.id.connection_dialog_title))
        .setText(R.string.edit_connection);

    // Get references to the input fields
    com.google.android.material.textfield.TextInputLayout nameLayout =
        dialogView.findViewById(R.id.name_layout);
    com.google.android.material.textfield.TextInputLayout serverLayout =
        dialogView.findViewById(R.id.server_layout);
    com.google.android.material.textfield.TextInputLayout shareLayout =
        dialogView.findViewById(R.id.share_layout);
    com.google.android.material.textfield.TextInputEditText nameEditText =
        dialogView.findViewById(R.id.name_edit_text);
    com.google.android.material.textfield.TextInputEditText serverEditText =
        dialogView.findViewById(R.id.server_edit_text);
    com.google.android.material.textfield.TextInputLayout portLayout =
        dialogView.findViewById(R.id.port_layout);
    com.google.android.material.textfield.TextInputEditText portEditText =
        dialogView.findViewById(R.id.port_edit_text);
    com.google.android.material.textfield.TextInputEditText shareEditText =
        dialogView.findViewById(R.id.share_edit_text);
    com.google.android.material.textfield.TextInputLayout defaultFolderLayout =
        dialogView.findViewById(R.id.default_folder_layout);
    com.google.android.material.textfield.TextInputEditText defaultFolderEditText =
        dialogView.findViewById(R.id.default_folder_edit_text);
    com.google.android.material.textfield.TextInputEditText usernameEditText =
        dialogView.findViewById(R.id.username_edit_text);
    com.google.android.material.textfield.TextInputEditText passwordEditText =
        dialogView.findViewById(R.id.password_edit_text);
    com.google.android.material.textfield.TextInputEditText domainEditText =
        dialogView.findViewById(R.id.domain_edit_text);

    Button testConnectionButton = dialogView.findViewById(R.id.test_connection_button);
    Button scanNetworkButton = dialogView.findViewById(R.id.scan_network_button);
    com.google.android.material.materialswitch.MaterialSwitch encryptSwitchEdit =
        dialogView.findViewById(R.id.encrypt_switch);
    com.google.android.material.materialswitch.MaterialSwitch signingSwitchEdit =
        dialogView.findViewById(R.id.signing_switch);
    com.google.android.material.materialswitch.MaterialSwitch asyncTransportSwitchEdit =
        dialogView.findViewById(R.id.async_transport_switch);
    com.google.android.material.textfield.TextInputLayout passwordLayoutEdit =
        dialogView.findViewById(R.id.password_layout);

    // Protect password reveal with biometric authentication if enabled; without a screen lock
    // the protection cannot ask, so revealing is refused instead of allowed
    if (passwordLayoutEdit != null
        && preferencesManager.isAuthRequiredForPasswordReveal()
        && !BiometricAuthHelper.isDeviceAuthAvailable(this)) {
      passwordLayoutEdit.setEndIconOnClickListener(v -> showScreenLockRequiredDialog());
    } else if (passwordLayoutEdit != null && preferencesManager.isAuthRequiredForPasswordReveal()) {
      passwordLayoutEdit.setEndIconMode(
          com.google.android.material.textfield.TextInputLayout.END_ICON_NONE);
      passwordLayoutEdit.setEndIconMode(
          com.google.android.material.textfield.TextInputLayout.END_ICON_PASSWORD_TOGGLE);
      passwordLayoutEdit.setEndIconOnClickListener(
          v -> {
            if (passwordEditText.getTransformationMethod()
                instanceof android.text.method.PasswordTransformationMethod) {
              BiometricAuthHelper.authenticate(
                  MainActivity.this,
                  getString(R.string.auth_title_password),
                  getString(R.string.auth_subtitle_password),
                  new BiometricAuthHelper.AuthCallback() {
                    @Override
                    public void onAuthSuccess() {
                      passwordEditText.setTransformationMethod(null);
                      passwordEditText.setSelection(passwordEditText.getText().length());
                    }

                    @Override
                    public void onAuthFailure(String errorMessage) {
                      EnhancedUIUtils.showError(
                          MainActivity.this, getString(R.string.auth_failed, errorMessage));
                    }

                    @Override
                    public void onAuthCancelled() {
                      LogUtils.d("MainActivity", "Password reveal auth cancelled");
                    }
                  });
            } else {
              passwordEditText.setTransformationMethod(
                  android.text.method.PasswordTransformationMethod.getInstance());
              passwordEditText.setSelection(passwordEditText.getText().length());
            }
          });
    }

    // Get references to shares UI elements
    View sharesSection = dialogView.findViewById(R.id.shares_section);
    ProgressBar sharesProgress = dialogView.findViewById(R.id.shares_progress);
    RecyclerView sharesRecyclerView = dialogView.findViewById(R.id.shares_recycler_view);
    TextView sharesStatusText = dialogView.findViewById(R.id.shares_status_text);

    // Set up shares RecyclerView
    SharesAdapter sharesAdapter = new SharesAdapter();
    sharesRecyclerView.setLayoutManager(new LinearLayoutManager(this));
    sharesRecyclerView.setAdapter(sharesAdapter);

    // Set up share selection listener
    sharesAdapter.setOnShareSelectedListener(
        shareName -> {
          LogUtils.d("MainActivity", "Share selected: " + shareName);
          shareEditText.setText(shareName);
        });

    // Set up server field text watcher for automatic share discovery
    final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    final java.util.concurrent.atomic.AtomicReference<Runnable> pendingDiscovery =
        new java.util.concurrent.atomic.AtomicReference<>();

    // Shared discovery logic
    final Runnable triggerDiscovery =
        () -> {
          String serverText = serverEditText.getText().toString().trim();
          if (isValidServerAddress(serverText)) {
            // Cancel any pending discovery
            Runnable pending = pendingDiscovery.get();
            if (pending != null) {
              handler.removeCallbacks(pending);
            }

            Runnable discoveryTask =
                () -> {
                  discoverRequireEncrypt =
                      (encryptSwitchEdit != null && encryptSwitchEdit.isChecked());
                  discoverRequireSigning =
                      (signingSwitchEdit != null && signingSwitchEdit.isChecked());
                  int port = parsePort(portEditText.getText().toString());
                  discoverPort = port > 0 ? port : SmbConnection.DEFAULT_PORT;
                  discoverShares(
                      serverText,
                      usernameEditText.getText().toString().trim(),
                      passwordFrom(passwordEditText.getText()),
                      domainEditText.getText().toString().trim(),
                      sharesSection,
                      sharesProgress,
                      sharesAdapter,
                      sharesStatusText);
                };

            pendingDiscovery.set(discoveryTask);
            handler.postDelayed(discoveryTask, 1500); // Wait 1.5 seconds after user stops typing
          } else {
            sharesSection.setVisibility(View.GONE);
          }
        };

    TextWatcher discoveryWatcher =
        new TextWatcher() {
          @Override
          public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

          @Override
          public void onTextChanged(CharSequence s, int start, int before, int count) {
            Runnable pending = pendingDiscovery.get();
            if (pending != null) {
              handler.removeCallbacks(pending);
            }
          }

          @Override
          public void afterTextChanged(Editable s) {
            triggerDiscovery.run();
          }
        };

    serverEditText.addTextChangedListener(discoveryWatcher);
    portEditText.addTextChangedListener(discoveryWatcher);
    discoverSharesWhenCredentialsAreComplete(
        handler,
        pendingDiscovery,
        triggerDiscovery,
        usernameEditText,
        passwordEditText,
        domainEditText);

    // Pre-populate fields with existing connection data
    nameEditText.setText(connection.getName());
    serverEditText.setText(connection.getServer());
    portEditText.setText(String.valueOf(connection.getPort()));
    shareEditText.setText(connection.getShare());
    defaultFolderEditText.setText(connection.getInitialPath());
    usernameEditText.setText(connection.getUsername());
    passwordEditText.setText(connection.getPassword());
    domainEditText.setText(connection.getDomain());
    if (encryptSwitchEdit != null) encryptSwitchEdit.setChecked(connection.isEncryptData());
    if (signingSwitchEdit != null) signingSwitchEdit.setChecked(connection.isSigningRequired());
    if (asyncTransportSwitchEdit != null)
      asyncTransportSwitchEdit.setChecked(connection.isAsyncTransport());

    // Get references to custom buttons
    Button btnSave = dialogView.findViewById(R.id.btn_save);
    Button btnCancel = dialogView.findViewById(R.id.btn_cancel);

    // Create the dialog without default buttons (using custom buttons instead)
    AlertDialog dialog =
        new MaterialAlertDialogBuilder(this)
            // The layout's header names the dialog; a builder title would repeat it
            .setView(dialogView)
            .create();

    // Prevent accidental dismissal by touching outside the dialog
    dialog.setCanceledOnTouchOutside(false);
    // No login to the server after the dialog is gone
    dialog.setOnDismissListener(d -> handler.removeCallbacksAndMessages(null));

    // Show the dialog
    dialog.show();

    // Ensure the dialog resizes when the keyboard appears so buttons remain visible
    if (dialog.getWindow() != null) {
      dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    // Set up the cancel button click listener
    btnCancel.setOnClickListener(
        v -> {
          LogUtils.d("MainActivity", "Edit connection dialog cancelled");
          KeyboardUtils.hideKeyboard(dialog);
          dialog.dismiss();
        });

    // Set up the save button click listener
    btnSave.setOnClickListener(
        v -> {
          // Validate input
          LogUtils.d("MainActivity", "Validating edited connection input");
          boolean isValid = true;
          EditText firstInvalidField = null;

          String name = nameEditText.getText().toString().trim();
          if (name.isEmpty()) {
            LogUtils.d("MainActivity", "Edit validation failed: name is empty");
            nameLayout.setError(getString(R.string.error_name_required));
            if (firstInvalidField == null) firstInvalidField = nameEditText;
            isValid = false;
          } else {
            nameLayout.setError(null);
          }

          String server = serverEditText.getText().toString().trim();
          if (server.isEmpty()) {
            LogUtils.d("MainActivity", "Edit validation failed: server is empty");
            serverLayout.setError(getString(R.string.error_server_required));
            if (firstInvalidField == null) firstInvalidField = serverEditText;
            isValid = false;
          } else {
            serverLayout.setError(null);
          }

          String portText = portEditText.getText().toString();
          if (!validatePort(portLayout, portText, "Edit validation failed")) {
            if (firstInvalidField == null) firstInvalidField = portEditText;
            isValid = false;
          }

          String share = shareEditText.getText().toString().trim();
          if (!validateShareName(shareLayout, share, "Edit validation failed")) {
            if (firstInvalidField == null) firstInvalidField = shareEditText;
            isValid = false;
          }

          String defaultFolder = defaultFolderEditText.getText().toString();
          if (!validateInitialPath(defaultFolderLayout, defaultFolder, "Edit validation failed")) {
            if (firstInvalidField == null) firstInvalidField = defaultFolderEditText;
            isValid = false;
          }

          // If validation passes, update the connection
          if (isValid) {
            LogUtils.d("MainActivity", "Edit validation passed, updating connection object");
            // Create a new connection with the same ID to update the existing one
            SmbConnection updatedConnection = new SmbConnection();
            updatedConnection.setId(connection.getId());
            updatedConnection.setName(name);
            updatedConnection.setServer(server);
            updatedConnection.setPort(parsePort(portText));
            updatedConnection.setShare(share);
            updatedConnection.setInitialPath(normalizeInitialPath(defaultFolder));
            updatedConnection.setUsername(usernameEditText.getText().toString().trim());
            updatedConnection.setPassword(passwordFrom(passwordEditText.getText()));
            updatedConnection.setDomain(domainEditText.getText().toString().trim());

            if (encryptSwitchEdit != null)
              updatedConnection.setEncryptData(encryptSwitchEdit.isChecked());
            if (signingSwitchEdit != null)
              updatedConnection.setSigningRequired(signingSwitchEdit.isChecked());
            if (asyncTransportSwitchEdit != null)
              updatedConnection.setAsyncTransport(asyncTransportSwitchEdit.isChecked());

            LogUtils.i("MainActivity", "Updating connection: " + name);
            saveConnectionAfterDefaultFolderCheck(
                updatedConnection, dialog, defaultFolderLayout, defaultFolderEditText);
          } else {
            focusFirstInvalidField(firstInvalidField);
          }
        });

    // Set up the test connection button
    testConnectionButton.setOnClickListener(
        v -> {
          // Validate input
          LogUtils.d("MainActivity", "Validating connection for testing (edit dialog)");
          boolean isValid = true;
          EditText firstInvalidField = null;

          String server = serverEditText.getText().toString().trim();
          if (server.isEmpty()) {
            LogUtils.d("MainActivity", "Edit test validation failed: server is empty");
            serverLayout.setError(getString(R.string.error_server_required));
            if (firstInvalidField == null) firstInvalidField = serverEditText;
            isValid = false;
          } else {
            serverLayout.setError(null);
          }

          String portText = portEditText.getText().toString();
          if (!validatePort(portLayout, portText, "Edit test validation failed")) {
            if (firstInvalidField == null) firstInvalidField = portEditText;
            isValid = false;
          }

          String share = shareEditText.getText().toString().trim();
          if (!validateShareName(shareLayout, share, "Edit test validation failed")) {
            if (firstInvalidField == null) firstInvalidField = shareEditText;
            isValid = false;
          }

          // If validation passes, test the connection
          if (isValid) {
            LogUtils.d(
                "MainActivity", "Edit test validation passed, creating test connection object");
            SmbConnection testConnection = new SmbConnection();
            testConnection.setServer(server);
            testConnection.setPort(parsePort(portText));
            testConnection.setShare(share);
            testConnection.setUsername(usernameEditText.getText().toString().trim());
            testConnection.setPassword(passwordFrom(passwordEditText.getText()));
            testConnection.setDomain(domainEditText.getText().toString().trim());

            LogUtils.i(
                "MainActivity", "Testing connection to server: " + server + " (from edit dialog)");
            if (encryptSwitchEdit != null)
              testConnection.setEncryptData(encryptSwitchEdit.isChecked());
            if (signingSwitchEdit != null)
              testConnection.setSigningRequired(signingSwitchEdit.isChecked());
            if (asyncTransportSwitchEdit != null)
              testConnection.setAsyncTransport(asyncTransportSwitchEdit.isChecked());
            testConnection(testConnection);
          } else {
            focusFirstInvalidField(firstInvalidField);
          }
        });

    // Set up the scan network button
    scanNetworkButton.setOnClickListener(
        v -> {
          LogUtils.d("MainActivity", "Scan network button clicked (edit dialog)");
          showNetworkScanDialog(serverEditText, portEditText, nameEditText);
        });
  }

  /** Shows a confirmation dialog for deleting a connection. */
  private void confirmDeleteConnection(SmbConnection connection) {
    LogUtils.d("MainActivity", "Showing delete confirmation dialog for: " + connection.getName());
    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.delete_connection)
        .setMessage(getString(R.string.confirm_delete_connection, connection.getName()))
        .setPositiveButton(
            R.string.delete,
            (dialog, which) -> {
              LogUtils.i(
                  "MainActivity", "Confirming deletion of connection: " + connection.getName());
              viewModel.deleteConnection(connection.getId());
            })
        .setNegativeButton(
            R.string.cancel,
            (dialog, which) -> {
              LogUtils.d(
                  "MainActivity", "Deletion cancelled for connection: " + connection.getName());
            })
        .show();
  }

  @Override
  public boolean onCreateOptionsMenu(Menu menu) {
    LogUtils.d("MainActivity", "Creating options menu");
    getMenuInflater().inflate(R.menu.menu_main, menu);
    MenuItem rate = menu.findItem(R.id.action_rate_app);
    if (rate != null) {
      rate.setVisible(InstallSource.detect(this) == InstallSource.GOOGLE_PLAY);
    }
    LogUtils.d("MainActivity", "Options menu created with " + menu.size() + " items");
    return true;
  }

  @Override
  public boolean onOptionsItemSelected(@NonNull MenuItem item) {
    if (item.getItemId() == R.id.action_transfer_queue) {
      LogUtils.d("MainActivity", "Transfer queue menu item selected");
      startActivity(TransferQueueActivity.createIntent(this));
      return true;
    }
    if (item.getItemId() == R.id.action_security_settings) {
      LogUtils.d("MainActivity", "Security settings menu item selected");
      authenticateBeforeSecuritySettings();
      return true;
    }
    if (item.getItemId() == R.id.action_system_monitor) {
      LogUtils.d("MainActivity", "System Monitor menu item selected");
      Intent intent = SystemMonitorActivity.createIntent(this);
      startActivity(intent);
      return true;
    }
    if (item.getItemId() == R.id.action_import_connections) {
      connectionFileController.startImport();
      return true;
    }
    if (item.getItemId() == R.id.action_export_connections) {
      connectionFileController.startExport();
      return true;
    }
    if (item.getItemId() == R.id.action_rate_app) {
      rateOnGooglePlay();
      return true;
    }
    if (item.getItemId() == R.id.action_support_app) {
      SupportSheet.show(this, InstallSource.detect(this));
      return true;
    }
    if (item.getItemId() == R.id.action_quit) {
      LogUtils.d("MainActivity", "Quit menu item selected");
      handleQuit();
      return true;
    }
    return super.onOptionsItemSelected(item);
  }

  /** Opens the app's page on Google Play; the rating hint has then served its purpose. */
  private void rateOnGooglePlay() {
    RatingHint.markAnswered(this);
    SupportLinks.openStoreListing(this);
    updateRatingHint();
  }

  /**
   * Shows the rating hint above the connections once it is due (see {@link RatingHint}), and hides
   * it otherwise. Not shown next to the welcome card of an app without connections.
   */
  private void updateRatingHint() {
    View card = findViewById(R.id.rate_hint_card);
    if (card == null) return;
    View welcomeCard = findViewById(R.id.welcome_card);
    boolean hasConnections = welcomeCard == null || welcomeCard.getVisibility() != View.VISIBLE;
    boolean show = hasConnections && RatingHint.shouldShow(this, InstallSource.detect(this));
    card.setVisibility(show ? View.VISIBLE : View.GONE);
    if (!show) return;
    card.findViewById(R.id.rate_hint_not_now)
        .setOnClickListener(
            v -> {
              RatingHint.markAnswered(this);
              updateRatingHint();
            });
    card.findViewById(R.id.rate_hint_rate).setOnClickListener(v -> rateOnGooglePlay());
  }

  /** Number of queued or running transfers, kept up to date for the quit question. */
  private int openTransferCount;

  /** Observes the transfer queue so that Quit can mention transfers that keep running. */
  private void observeOpenTransfers() {
    de.schliweb.sambalite.transfer.db.TransferDatabase.getInstance(this)
        .pendingTransferDao()
        .observePendingCount()
        .observe(this, count -> openTransferCount = count != null ? count : 0);
  }

  private void handleQuit() {
    int transfers = openTransferCount;
    if (transfers > 0) {
      // Transfers run in WorkManager and continue after Quit: say so, and offer to cancel them
      new MaterialAlertDialogBuilder(this)
          .setTitle(R.string.quit_transfers_title)
          .setMessage(
              getResources()
                  .getQuantityString(R.plurals.quit_transfers_message, transfers, transfers))
          .setPositiveButton(R.string.quit_app_short, (dialog, which) -> handleQuitOperations())
          .setNeutralButton(
              R.string.quit_cancel_transfers,
              (dialog, which) -> {
                cancelAllTransfers();
                handleQuitOperations();
              })
          .setNegativeButton(R.string.cancel, null)
          .show();
    } else {
      handleQuitOperations();
    }
  }

  /** Cancels all queued and running transfers and stops the transfer worker. */
  private void cancelAllTransfers() {
    android.content.Context app = getApplicationContext();
    new Thread(
            () -> {
              de.schliweb.sambalite.transfer.UploadSourceGrants.cancelAllAndRelease(
                  app,
                  de.schliweb.sambalite.transfer.db.TransferDatabase.getInstance(app)
                      .pendingTransferDao(),
                  System.currentTimeMillis());
              androidx.work.WorkManager.getInstance(app)
                  .cancelUniqueWork(de.schliweb.sambalite.transfer.TransferWorker.WORK_NAME);
            },
            "CancelTransfersOnQuit")
        .start();
  }

  private void handleQuitOperations() {
    if (backgroundSmbManager != null && backgroundSmbManager.hasActiveOperations()) {
      int count = backgroundSmbManager.getActiveOperationCount();
      new MaterialAlertDialogBuilder(this)
          .setTitle(R.string.quit_app_confirm_title)
          .setMessage(
              getResources().getQuantityString(R.plurals.quit_app_confirm_message, count, count))
          .setPositiveButton(R.string.quit_app_confirm_positive, (dialog, which) -> performQuit())
          .setNegativeButton(R.string.cancel, null)
          .show();
    } else {
      performQuit();
    }
  }

  private void performQuit() {
    if (backgroundSmbManager != null) {
      backgroundSmbManager.requestStopService();
    }
    finishAffinity();
  }

  /**
   * Requires authentication before opening the security settings dialog if any auth setting is
   * currently enabled. This prevents unauthorized users from disabling security protections.
   */
  private void authenticateBeforeSecuritySettings() {
    boolean anyAuthEnabled =
        preferencesManager.isAuthRequiredForAccess()
            || preferencesManager.isAuthRequiredForPasswordReveal();

    if (anyAuthEnabled && BiometricAuthHelper.isDeviceAuthAvailable(this)) {
      BiometricAuthHelper.authenticate(
          this,
          getString(R.string.auth_title_access),
          getString(R.string.auth_subtitle_security_settings),
          new BiometricAuthHelper.AuthCallback() {
            @Override
            public void onAuthSuccess() {
              showSecuritySettingsDialog();
            }

            @Override
            public void onAuthFailure(String errorMessage) {
              EnhancedUIUtils.showError(
                  MainActivity.this, getString(R.string.auth_failed, errorMessage));
            }

            @Override
            public void onAuthCancelled() {
              LogUtils.d("MainActivity", "Security settings authentication cancelled by user");
            }
          });
    } else {
      showSecuritySettingsDialog();
    }
  }

  /**
   * Explains that access is protected but the device has no screen lock anymore, and offers to set
   * one up or to turn the protection off.
   */
  /**
   * Tells the user once when the saved connections were lost or cannot be saved, see {@link
   * de.schliweb.sambalite.data.repository.ConnectionStore}, then runs {@code then} (right away if
   * there is nothing to tell).
   */
  private void showConnectionStoreNotice(@NonNull Runnable then) {
    String notice = de.schliweb.sambalite.data.repository.ConnectionStore.takeNotice(this);
    if (notice == null) {
      then.run();
      return;
    }
    boolean reset =
        de.schliweb.sambalite.data.repository.ConnectionStore.NOTICE_RESET.equals(notice);
    new MaterialAlertDialogBuilder(this)
        .setTitle(reset ? R.string.connections_reset_title : R.string.connections_not_saved_title)
        .setMessage(
            reset ? R.string.connections_reset_message : R.string.connections_not_saved_message)
        .setPositiveButton(android.R.string.ok, null)
        .setOnDismissListener(d -> then.run())
        .show();
  }

  void showScreenLockRequiredDialog() {
    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.auth_lock_required_title)
        .setMessage(R.string.auth_lock_required_message)
        .setPositiveButton(
            R.string.auth_open_lock_settings,
            (dialog, which) -> {
              try {
                startActivity(new Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS));
              } catch (android.content.ActivityNotFoundException e) {
                startActivity(new Intent(android.provider.Settings.ACTION_SETTINGS));
              }
            })
        .setNeutralButton(
            R.string.security_options, (dialog, which) -> showSecuritySettingsDialog())
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  /** Shows a dialog for configuring security settings. */
  private void showSecuritySettingsDialog() {
    LogUtils.d("MainActivity", "Showing security settings dialog");

    boolean deviceAuthAvailable = BiometricAuthHelper.isDeviceAuthAvailable(this);

    View dialogView = getLayoutInflater().inflate(R.layout.dialog_security_settings, null);
    com.google.android.material.materialswitch.MaterialSwitch authAccessSwitch =
        dialogView.findViewById(R.id.auth_access_switch);
    com.google.android.material.materialswitch.MaterialSwitch authPasswordSwitch =
        dialogView.findViewById(R.id.auth_password_reveal_switch);
    TextView authNotAvailableText = dialogView.findViewById(R.id.auth_not_available_text);

    // Set current values
    authAccessSwitch.setChecked(preferencesManager.isAuthRequiredForAccess());
    authPasswordSwitch.setChecked(preferencesManager.isAuthRequiredForPasswordReveal());

    // Without a screen lock the options cannot be turned on, but options that are still on must
    // stay switchable, so that the user can turn them off (they refuse access in the meantime)
    if (!deviceAuthAvailable) {
      boolean anyOn = authAccessSwitch.isChecked() || authPasswordSwitch.isChecked();
      authAccessSwitch.setEnabled(authAccessSwitch.isChecked());
      authPasswordSwitch.setEnabled(authPasswordSwitch.isChecked());
      android.widget.CompoundButton.OnCheckedChangeListener offOnly =
          (button, checked) -> {
            if (checked) {
              button.setChecked(false);
            } else {
              button.setEnabled(false);
            }
          };
      authAccessSwitch.setOnCheckedChangeListener(offOnly);
      authPasswordSwitch.setOnCheckedChangeListener(offOnly);
      authNotAvailableText.setText(
          anyOn ? R.string.auth_not_available_active : R.string.auth_not_available);
      authNotAvailableText.setVisibility(View.VISIBLE);
    } else {
      authNotAvailableText.setVisibility(View.GONE);
    }

    new MaterialAlertDialogBuilder(this)
        .setTitle(R.string.security_settings_title)
        .setView(dialogView)
        .setPositiveButton(
            R.string.save,
            (dialog, which) -> {
              preferencesManager.saveAuthRequiredForAccess(authAccessSwitch.isChecked());
              preferencesManager.saveAuthRequiredForPasswordReveal(authPasswordSwitch.isChecked());
              LogUtils.i(
                  "MainActivity",
                  "Security settings saved: access="
                      + authAccessSwitch.isChecked()
                      + ", passwordReveal="
                      + authPasswordSwitch.isChecked());
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  /**
   * Shows the network search dialog (port scan and mDNS/DNS-SD) and fills the chosen server, its
   * port and, if still empty, a connection name into the connection dialog.
   */
  private void showNetworkScanDialog(
      com.google.android.material.textfield.TextInputEditText serverEditText,
      com.google.android.material.textfield.TextInputEditText portEditText,
      com.google.android.material.textfield.TextInputEditText nameEditText) {
    LogUtils.d("MainActivity", "Showing network search dialog");
    new NetworkSearchDialog(
            this,
            networkScanner,
            smbServiceDiscovery,
            (server, port, suggestedName) -> {
              serverEditText.setText(server);
              if (port > 0) {
                portEditText.setText(String.valueOf(port));
              }
              if (nameEditText.getText().toString().trim().isEmpty()) {
                nameEditText.setText(suggestedName);
              }
            })
        .show();
  }

  /**
   * Checks if the server address is complete enough to attempt a connection. Validates IP addresses
   * (xxx.xxx.xxx.xxx) and hostnames.
   */
  boolean isValidServerAddress(String serverAddress) {
    if (serverAddress == null || serverAddress.trim().isEmpty()) {
      return false;
    }

    String trimmed = serverAddress.trim();

    // Check if it looks like a complete IP address
    if (trimmed.matches("\\d+\\.\\d+\\.\\d+\\.\\d+")) {
      return true;
    }

    // Check if it looks like a hostname (contains at least one letter and no incomplete IP
    // patterns)
    if (trimmed.matches(".*[a-zA-Z].*") && !trimmed.matches("\\d+\\.\\d*\\.?\\d*\\.?\\d*")) {
      return trimmed.length() >= 3; // Minimum reasonable hostname length
    }

    return false;
  }

  /** Discovers available shares on the specified server. */
  void discoverShares(
      String server,
      String username,
      String password,
      String domain,
      View sharesSection,
      ProgressBar sharesProgress,
      SharesAdapter sharesAdapter,
      TextView sharesStatusText) {
    LogUtils.d("MainActivity", "Discovering shares on server: " + server);
    final int generation = shareDiscoveryGeneration.incrementAndGet();

    // Show shares section and progress
    sharesSection.setVisibility(View.VISIBLE);
    sharesProgress.setVisibility(View.VISIBLE);
    sharesStatusText.setText(R.string.discovering_shares);

    // Clear previous shares
    sharesAdapter.clearShares();

    // Create a temporary connection for share discovery
    SmbConnection tempConnection = new SmbConnection();
    tempConnection.setServer(server);
    tempConnection.setPort(discoverPort);
    tempConnection.setUsername(username);
    tempConnection.setPassword(password);
    tempConnection.setDomain(domain);
    // Honor current security toggles for discovery
    tempConnection.setEncryptData(discoverRequireEncrypt);
    tempConnection.setSigningRequired(discoverRequireSigning);

    viewModel.listShares(
        tempConnection,
        new MainViewModel.ShareListCallback() {
          @Override
          public void onSuccess(java.util.List<String> shares) {
            runOnUiThread(
                () -> {
                  if (generation != shareDiscoveryGeneration.get()) return; // superseded
                  LogUtils.d(
                      "MainActivity", "Found " + shares.size() + " shares on server: " + server);
                  sharesProgress.setVisibility(View.GONE);

                  if (shares.isEmpty()) {
                    sharesStatusText.setText(R.string.no_shares_found);
                  } else {
                    sharesStatusText.setText(R.string.tap_share_to_select);
                    sharesAdapter.setShares(shares);
                  }
                });
          }

          @Override
          public void onError(String error) {
            runOnUiThread(
                () -> {
                  if (generation != shareDiscoveryGeneration.get()) return; // superseded
                  LogUtils.w("MainActivity", "Failed to discover shares: " + error);
                  sharesProgress.setVisibility(View.GONE);
                  sharesStatusText.setText(R.string.could_not_connect_check_credentials);
                  sharesAdapter.clearShares();
                });
          }
        });
  }

  @Override
  protected void onStart() {
    super.onStart();
    updateRatingHint();
    // The state of a sync may have changed while the screen was not visible
    loadSyncHealth();
    if (backgroundSmbManager != null) {
      backgroundSmbManager.onActivityStarted();
    }
    viewModel.loadSyncConfigs();
  }

  @Override
  protected void onStop() {
    super.onStop();
    if (backgroundSmbManager != null) {
      backgroundSmbManager.onActivityStopped(isChangingConfigurations());
    }
  }

  @Override
  protected void onDestroy() {
    super.onDestroy();
    syncHealthExecutor.shutdownNow();
    if (connectionFileController != null) {
      connectionFileController.onDestroy();
    }
    // Clean up network scanner
    if (networkScanner != null) {
      networkScanner.shutdown();
    }
    if (smbServiceDiscovery != null) {
      smbServiceDiscovery.stop();
    }
    LogUtils.d("MainActivity", "onDestroy called");
  }

  /**
   * Asks once for the location in photos when a sync uploads (#55): a sync runs in the background,
   * where Android cannot ask. Comes after the other questions of the start.
   */
  private void askMediaLocationForSyncs() {
    if (isFinishing() || isDestroyed() || !MediaLocationPrompt.isToBeAsked(this)) return;
    if (MediaLocationPrompt.uploads(
        new de.schliweb.sambalite.sync.SyncRepository(this).getAllSyncConfigs())) {
      mediaLocationPrompt.askOnce("syncs", null);
    }
  }

  /**
   * Checks battery optimization settings on first app start, then runs {@code then} once that
   * question is closed (right away if there is none).
   */
  private void checkBatteryOptimizationOnFirstRun(@NonNull Runnable then) {
    if (BatteryOptimizationUtils.shouldShowBatteryOptimizationDialog(this)) {
      // Show dialog only after short delay so MainActivity is fully loaded
      findViewById(android.R.id.content)
          .postDelayed(
              () -> BatteryOptimizationUtils.requestBatteryOptimizationExemption(this, then),
              2000); // 2 seconds delay
    } else {
      then.run();
    }
  }
}
