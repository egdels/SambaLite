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

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import androidx.activity.EdgeToEdge;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.IntentCompat;
import androidx.core.os.BundleCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.SambaLiteApp;
import de.schliweb.sambalite.data.background.BackgroundSmbManager;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.data.repository.SmbRepository;
import de.schliweb.sambalite.di.AppComponent;
import de.schliweb.sambalite.security.AccessGate;
import de.schliweb.sambalite.security.BiometricAuthHelper;
import de.schliweb.sambalite.stream.MediaStreamManager;
import de.schliweb.sambalite.sync.SyncConfig;
import de.schliweb.sambalite.sync.SyncDirection;
import de.schliweb.sambalite.sync.SyncManager;
import de.schliweb.sambalite.sync.SyncRunState;
import de.schliweb.sambalite.transfer.TransferWorker;
import de.schliweb.sambalite.ui.controllers.*;
import de.schliweb.sambalite.ui.operations.FileOperationsViewModel;
import de.schliweb.sambalite.ui.utils.PreferenceUtils;
import de.schliweb.sambalite.util.KeyboardUtils;
import de.schliweb.sambalite.util.LogUtils;
import de.schliweb.sambalite.util.PreferencesManager;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.inject.Inject;

/**
 * Refactored Activity for browsing files on an SMB server. This version uses specialized
 * controllers to handle different responsibilities.
 */
public class FileBrowserActivity extends AppCompatActivity
    implements FileListController.FileOptionsCallback,
        FileListController.FileStatisticsCallback,
        FileOperationsController.FileOperationListener,
        DialogController.FileOpenCallback,
        DialogController.MultiSelectCallback {

  private static final String EXTRA_CONNECTION_ID = "extra_connection_id";
  private static final String STATE_INPUT_DIALOG = "state_input_dialog";
  private static final String EXTRA_SEARCH_QUERY = "extra_search_query";
  private static final String EXTRA_SEARCH_TYPE = "extra_search_type";
  private static final String EXTRA_SEARCH_INCLUDE_SUBFOLDERS = "extra_search_include_subfolders";
  private static final String EXTRA_FROM_SEARCH_NOTIFICATION = "extra_from_search_notification";
  private static final String EXTRA_DIRECTORY_PATH = "extra_directory_path";
  private static final String EXTRA_FROM_UPLOAD_NOTIFICATION = "extra_from_upload_notification";
  private static final String EXTRA_FROM_DOWNLOAD_NOTIFICATION = "extra_from_download_notification";
  private static final String EXTRA_FROM_STREAM_NOTIFICATION = "extra_from_stream_notification";
  private static final String EXTRA_FROM_SHARE_UPLOAD = "extra_from_share_upload";
  private static final String EXTRA_SHARE_URIS = "extra_share_uris";
  private static final String EXTRA_FOLDER_PICKER_MODE = "extra_folder_picker_mode";
  private static final String EXTRA_ACCESS_GRANTED = "extra_access_granted";

  @Inject ViewModelProvider.Factory viewModelFactory;

  @Inject FileBrowserUIState uiState;

  @Inject BackgroundSmbManager backgroundSmbManager;

  @Inject SyncManager syncManager;

  /** Which folder syncs run right now, kept up to date from WorkManager. */
  private SyncRunState syncRunState = SyncRunState.from(null);

  @Inject SmbRepository smbRepository;

  @Inject MediaStreamManager mediaStreamManager;

  /** Request id of a video stream currently being prepared, or -1. */
  long pendingStreamRequestId = -1;

  private ThumbnailManager thumbnailManager;

  // ViewModels
  FileListViewModel fileListViewModel;
  private FileOperationsViewModel fileOperationsViewModel;
  SearchViewModel searchViewModel;

  // Controllers
  FileListController fileListController;
  private DialogController dialogController;
  FileOperationsController fileOperationsController;

  @SuppressWarnings("WeakerAccess") /* accessed from anonymous inner class */
  ProgressController progressController;

  ActivityResultController activityResultController;
  private MediaLocationPrompt mediaLocationPrompt;
  // ServiceController removed; using BackgroundSmbManager directly
  private InputController inputController;

  // Selection state for toolbar actions
  int selectionCount = 0;
  private List<SmbFileItem> selectedItems = new ArrayList<>();

  // UI Components
  private RecyclerView recyclerView;
  private SwipeRefreshLayout swipeRefreshLayout;
  private View emptyView;
  private BreadcrumbView currentPathView;

  /** Instance state key of the multi-selection kept across a rotation. */
  private static final String STATE_SELECTED_PATHS = "selected_paths";

  private static final String STATE_SELECTION_RETAINED = "selection_retained";

  /** The most the selected paths may take up in the saved state, far below Android's limit. */
  static final int MAX_SAVED_SELECTION_BYTES = 100 * 1024;

  /** A selection too large for the saved state, see {@link #onSaveInstanceState}. */
  @Nullable private static java.util.ArrayList<String> retainedSelection;

  /** Whether the selected paths are small enough to go into the saved instance state. */
  static boolean fitsInSavedState(@NonNull java.util.List<String> paths) {
    long bytes = 0;
    for (String path : paths) {
      bytes += 8 + 2L * path.length(); // UTF-16 in a Parcel, plus length and padding
      if (bytes > MAX_SAVED_SELECTION_BYTES) return false;
    }
    return true;
  }

  /** Entries in the current folder, shown as toolbar subtitle; -1 until the first listing. */
  private int folderItemCount = -1;

  ExtendedFloatingActionButton fab;
  private FloatingActionButton fabMultiOptions;
  private FloatingActionButton fabSelectAll;
  private FloatingActionButton fabClearSelection;
  private com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
      fabSelectFolder;
  private boolean folderPickerMode = false;
  // True until the connection's default folder has been applied on a fresh start
  private boolean navigateToDefaultFolderPending = false;

  /** Transfers completed since the last summary message. */
  private int completedSinceSummary = 0;

  /** Message for a single completed transfer, used when the summary covers just one. */
  @Nullable private String lastCompletedLabel;

  /** Pending and running transfers; -1 until the database reported the first count. */
  private int openTransferCount = -1;

  private static final long SUMMARY_DELAY_MS = 800;
  private final android.os.Handler summaryHandler =
      new android.os.Handler(android.os.Looper.getMainLooper());
  private final Runnable showTransferSummaryRunnable = this::showTransferSummary;

  private final BroadcastReceiver transferCompletedReceiver =
      new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
          String displayName = intent.getStringExtra(TransferWorker.EXTRA_DISPLAY_NAME);
          String transferType = intent.getStringExtra(TransferWorker.EXTRA_TRANSFER_TYPE);
          String remotePath = intent.getStringExtra(TransferWorker.EXTRA_REMOTE_PATH);
          String label =
              "UPLOAD".equals(transferType)
                  ? getString(R.string.transfer_upload_success, displayName)
                  : getString(R.string.transfer_download_success, displayName);
          LogUtils.i("FileBrowserActivity", "Transfer completed broadcast: " + displayName);
          // One message when the queue is done instead of one per file: a batch of 50 files
          // would otherwise show 50 snackbars in a row
          completedSinceSummary++;
          lastCompletedLabel = label;
          if (openTransferCount == 0) {
            scheduleTransferSummary();
          }
          // Only refresh the file list for uploads (remote directory changed) AND only when the
          // upload target directory matches the directory currently displayed. Otherwise we
          // would needlessly reload the user's current view (and invalidate caches) on every
          // upload to an unrelated folder — e.g. during background sync. (Issue: UI refreshed
          // on every upload even when not in the affected folder.)
          if (fileListViewModel != null && "UPLOAD".equals(transferType)) {
            // Handled live while in the foreground — clear the flag set by TransferWorker so we
            // don't needlessly reload again on the next onResume.
            PreferenceUtils.setNeedsRefresh(context, false);
            if (isUploadInCurrentDirectory(remotePath)) {
              fileListViewModel.refreshCurrentDirectory();
            } else {
              LogUtils.d(
                  "FileBrowserActivity",
                  "Skipping refresh: upload target is not the currently displayed directory ("
                      + remotePath
                      + ")");
            }
          }
        }
      };

  /**
   * Shows the summary shortly after the queue ran empty. The database reports the empty queue a
   * moment before the broadcast of the last completed transfer arrives; waiting briefly lets both
   * end up in one message instead of a summary followed by a message for the last file.
   */
  private void scheduleTransferSummary() {
    summaryHandler.removeCallbacks(showTransferSummaryRunnable);
    summaryHandler.postDelayed(showTransferSummaryRunnable, SUMMARY_DELAY_MS);
  }

  /** Shows one message for the transfers completed since the last one, once the queue is empty. */
  private void showTransferSummary() {
    if (completedSinceSummary == 0 || progressController == null) {
      return;
    }
    String text =
        completedSinceSummary == 1 && lastCompletedLabel != null
            ? lastCompletedLabel
            : getResources()
                .getQuantityString(
                    R.plurals.transfers_completed_summary,
                    completedSinceSummary,
                    completedSinceSummary);
    completedSinceSummary = 0;
    lastCompletedLabel = null;
    progressController.showSuccess(text);
  }

  /**
   * Returns {@code true} when the parent directory of {@code remotePath} (as published by {@link
   * TransferWorker}) is the directory currently displayed by the file browser.
   *
   * <p>The {@code remotePath} broadcast extra is of the form {@code <share>/<internal>/<file>}
   * (forward slashes), while the ViewModel exposes the share-relative internal path. We strip the
   * share-name prefix (when known) and compare normalized parent paths.
   */
  private boolean isUploadInCurrentDirectory(@Nullable String remotePath) {
    if (fileListViewModel == null) return false;
    SmbConnection conn = fileListViewModel.getConnection();
    String share = conn != null ? conn.getShare() : null;
    return isUploadInDirectory(remotePath, share, fileListViewModel.getCurrentPathInternal());
  }

  /**
   * Pure helper for {@link #isUploadInCurrentDirectory(String)} — extracted for unit tests.
   *
   * @param remotePath full remote path of the uploaded file (as published in the broadcast), e.g.
   *     {@code "share/sub/dir/file.txt"} (forward or back slashes accepted)
   * @param share share-name of the active connection, may be {@code null}/empty
   * @param currentInternal current share-relative path displayed by the browser ({@code ""} for
   *     share root), may be {@code null}
   * @return {@code true} when {@code remotePath}'s parent directory equals {@code currentInternal}
   */
  static boolean isUploadInDirectory(
      @Nullable String remotePath, @Nullable String share, @Nullable String currentInternal) {
    if (remotePath == null || remotePath.isEmpty()) return false;
    String normalized = remotePath.replace('\\', '/');
    while (normalized.startsWith("/")) normalized = normalized.substring(1);
    while (normalized.endsWith("/")) normalized = normalized.substring(0, normalized.length() - 1);
    int lastSlash = normalized.lastIndexOf('/');
    String parent = lastSlash >= 0 ? normalized.substring(0, lastSlash) : "";
    if (share != null && !share.isEmpty()) {
      if (parent.equals(share)) {
        parent = "";
      } else if (parent.startsWith(share + "/")) {
        parent = parent.substring(share.length() + 1);
      }
    }
    String current = currentInternal == null ? "" : currentInternal;
    while (current.startsWith("/")) current = current.substring(1);
    while (current.endsWith("/")) current = current.substring(0, current.length() - 1);
    return parent.equals(current);
  }

  /**
   * Creates an intent to start this activity.
   *
   * @param context The context to use
   * @param connectionId The ID of the connection to browse
   * @return The intent to start this activity
   */
  public static @Nullable Intent createIntent(
      @NonNull Context context, @NonNull String connectionId) {
    Intent intent = new Intent(context, FileBrowserActivity.class);
    intent.putExtra(EXTRA_CONNECTION_ID, connectionId);
    return intent;
  }

  /**
   * Marks an intent as coming from a caller that has just asked for authentication itself, so that
   * the file browser does not ask a second time. Only the start screen may use this, after its own
   * access protection let the user through.
   */
  public static @NonNull Intent withAccessGranted(@NonNull Intent intent) {
    return intent.putExtra(EXTRA_ACCESS_GRANTED, true);
  }

  /**
   * Creates an intent to start this activity in folder picker mode. In this mode, a "Select this
   * folder" button is shown and regular FABs are hidden.
   *
   * @param context The context to use
   * @param connectionId The ID of the connection to browse
   * @return The intent to start this activity in folder picker mode
   */
  public static @Nullable Intent createFolderPickerIntent(
      @NonNull Context context, @NonNull String connectionId) {
    Intent intent = new Intent(context, FileBrowserActivity.class);
    intent.putExtra(EXTRA_CONNECTION_ID, connectionId);
    intent.putExtra(EXTRA_FOLDER_PICKER_MODE, true);
    return intent;
  }

  public static @Nullable Intent createIntentFromUploadNotification(
      @NonNull Context context, @NonNull String connectionId, @NonNull String directoryPath) {
    Intent intent = new Intent(context, FileBrowserActivity.class);
    intent.putExtra(EXTRA_CONNECTION_ID, connectionId);
    intent.putExtra(EXTRA_DIRECTORY_PATH, directoryPath);
    intent.putExtra(EXTRA_FROM_UPLOAD_NOTIFICATION, true);
    return intent;
  }

  /** Creates an intent to open the file browser at the folder of a streamed video. */
  public static @Nullable Intent createIntentFromStreamNotification(
      @NonNull Context context, @NonNull String connectionId, @NonNull String directoryPath) {
    Intent intent = new Intent(context, FileBrowserActivity.class);
    intent.setAction("de.schliweb.sambalite.OPEN_FROM_NOTIFICATION.STREAM");
    intent.addFlags(
        Intent.FLAG_ACTIVITY_CLEAR_TOP
            | Intent.FLAG_ACTIVITY_SINGLE_TOP
            | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
    intent.putExtra(EXTRA_CONNECTION_ID, connectionId);
    intent.putExtra(EXTRA_DIRECTORY_PATH, directoryPath);
    intent.putExtra(EXTRA_FROM_STREAM_NOTIFICATION, true);
    return intent;
  }

  /**
   * Creates an intent to start this activity with search parameters.
   *
   * @param context The context to use
   * @param connectionId The ID of the connection to browse
   * @param searchQuery The search query
   * @param searchType The type of search (0=all, 1=files only, 2=folders only)
   * @param includeSubfolders Whether to include subfolders in the search
   * @return The intent to start this activity
   */
  public static @Nullable Intent createSearchIntent(
      @NonNull Context context,
      @NonNull String connectionId,
      @NonNull String searchQuery,
      int searchType,
      boolean includeSubfolders) {
    Intent intent = new Intent(context, FileBrowserActivity.class);
    intent.putExtra(EXTRA_CONNECTION_ID, connectionId);
    intent.putExtra(EXTRA_SEARCH_QUERY, searchQuery);
    intent.putExtra(EXTRA_SEARCH_TYPE, searchType);
    intent.putExtra(EXTRA_SEARCH_INCLUDE_SUBFOLDERS, includeSubfolders);
    intent.putExtra(EXTRA_FROM_SEARCH_NOTIFICATION, true);
    return intent;
  }

  /**
   * Creates an intent to start this activity for a Share handoff that will upload URIs to a target
   * path.
   */
  @SuppressWarnings("NonApiType")
  public static @Nullable Intent createIntentForShareUpload(
      @NonNull Context context,
      @NonNull String connectionId,
      @NonNull String directoryPath,
      @NonNull java.util.ArrayList<android.net.Uri> shareUris) {
    Intent intent = new Intent(context, FileBrowserActivity.class);
    intent.putExtra(EXTRA_CONNECTION_ID, connectionId);
    intent.putExtra(EXTRA_DIRECTORY_PATH, directoryPath);
    intent.putExtra(EXTRA_FROM_SHARE_UPLOAD, true);
    intent.putParcelableArrayListExtra(EXTRA_SHARE_URIS, shareUris);
    // Reorder to front if an instance is running
    intent.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    return intent;
  }

  /** Whether access was granted to this file browser, see {@link AccessGate}. */
  private AccessGate.Grant accessGrant;

  /** True while the file browser waits for authentication and shows nothing. */
  private boolean accessLocked;

  @Override
  protected void onCreate(@Nullable Bundle savedInstanceState) {
    LogUtils.d("FileBrowserActivity", "onCreate called");
    LogUtils.d("FileBrowserActivity", "Error handler initialized");

    // Get the Dagger component and inject dependencies
    AppComponent appComponent = ((SambaLiteApp) getApplication()).getAppComponent();
    appComponent.inject(this);
    LogUtils.d("FileBrowserActivity", "Dependencies injected");

    super.onCreate(savedInstanceState);

    // Configure edge-to-edge display for better landscape experience
    configureEdgeToEdgeDisplay();

    setContentView(R.layout.activity_file_browser);
    LogUtils.d("FileBrowserActivity", "Content view set");

    // Set up Toolbar
    setupToolbar();

    // Initialize UI components
    initializeUIComponents();

    // Initialize ViewModels
    initializeViewModels();

    // Initialize shared state
    initializeSharedState();

    // Initialize controllers
    initializeControllers();

    // Set up ViewModel observers
    setupViewModelObservers();

    restoreProgressDialogsIfNeeded();

    // Set up controller callbacks
    setupControllerCallbacks();

    // Track running folder syncs, so that the folder menu can offer "Stop Sync" (#41)
    androidx.work.WorkManager.getInstance(this)
        .getWorkInfosByTagLiveData(SyncManager.UNIQUE_WORK_NAME)
        .observe(this, infos -> syncRunState = SyncRunState.from(infos));

    // Set up UI event listeners
    setupUIEventListeners();

    if (savedInstanceState != null) {
      if (savedInstanceState.getBoolean(STATE_SELECTION_RETAINED)) {
        fileListController.restoreSelection(retainedSelection);
      } else {
        fileListController.restoreSelection(
            savedInstanceState.getStringArrayList(STATE_SELECTED_PATHS));
      }
      retainedSelection = null;
      dialogController.restoreOpenInputDialog(savedInstanceState.getBundle(STATE_INPUT_DIALOG));
    }

    // Reset navigation to root on fresh start to avoid stale paths surviving a swipe-kill
    // while a foreground service keeps the process alive (singleton FileBrowserState persists).
    // Skip reset on configuration changes (e.g. rotation) where savedInstanceState is non-null.
    if (savedInstanceState == null) {
      fileListViewModel.resetNavigation();
      fileListController.clearScrollStates();
      // Only apply the connection's default folder on a fresh start, not after rotation
      navigateToDefaultFolderPending = true;
    }

    // Load connection from intent, behind the access protection (#53)
    accessGrant = new ViewModelProvider(this).get(AccessGate.Grant.class);
    if (savedInstanceState == null && getIntent().getBooleanExtra(EXTRA_ACCESS_GRANTED, false)) {
      // The start screen has just authenticated the user. Only a fresh start counts: an intent
      // that Android restores after the end of the process still carries the extra.
      accessGrant.grant();
    }
    openBehindAccessProtection();

    // Check for folder picker mode
    folderPickerMode = getIntent().getBooleanExtra(EXTRA_FOLDER_PICKER_MODE, false);
    if (folderPickerMode) {
      setupFolderPickerMode();
    }

    // Handle system back via OnBackPressedDispatcher (replaces deprecated onBackPressed())
    getOnBackPressedDispatcher()
        .addCallback(
            this,
            new androidx.activity.OnBackPressedCallback(true) {
              @Override
              public void handleOnBackPressed() {
                LogUtils.d("FileBrowserActivity", "System back pressed (dispatcher)");
                // Back first ends the multi-selection, as in other Android apps
                if (fileListController != null && fileListController.isSelectionMode()) {
                  fileListController.clearSelection();
                  return;
                }
                if (searchViewModel != null && searchViewModel.isInSearchMode()) {
                  searchViewModel.cancelSearch();
                  fileListController.setSearchMode(false);
                  fileListViewModel.refreshCurrentDirectory();
                  resetToolbarAfterSearch();
                  return;
                }
                if (fileListController != null && fileListController.navigateUp()) {
                  return;
                }
                // Already at top-level -> finish activity
                confirmFinishIfBusy();
              }
            });
  }

  /**
   * Loads the connection, after asking for biometrics or the device credential if the access
   * protection is on and nobody has asked yet. The file browser is reached from the start screen,
   * from the share target and from notifications; asking here covers all of them. Until access is
   * granted the screen stays empty, and without it the file browser closes.
   */
  private void openBehindAccessProtection() {
    AccessGate.Decision decision =
        AccessGate.decide(
            new PreferencesManager(this).isAuthRequiredForAccess(),
            accessGrant.isGranted(),
            BiometricAuthHelper.isDeviceAuthAvailable(this));
    if (decision == AccessGate.Decision.OPEN) {
      loadConnectionFromIntent();
      return;
    }
    accessLocked = true;
    View content = findViewById(android.R.id.content);
    content.setVisibility(View.INVISIBLE);
    if (decision == AccessGate.Decision.REFUSE) {
      LogUtils.w("FileBrowserActivity", "Access protection on, but no screen lock: refused");
      new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
          .setTitle(R.string.auth_lock_required_title)
          .setMessage(R.string.auth_lock_required_message)
          .setPositiveButton(android.R.string.ok, null)
          .setOnDismissListener(dialog -> finish())
          .show();
      return;
    }
    BiometricAuthHelper.authenticate(
        this,
        getString(R.string.auth_title_access),
        getString(R.string.auth_subtitle_access),
        new BiometricAuthHelper.AuthCallback() {
          @Override
          public void onAuthSuccess() {
            accessGrant.grant();
            accessLocked = false;
            content.setVisibility(View.VISIBLE);
            // getIntent() is the latest one if another arrived while the prompt was open
            loadConnectionFromIntent();
          }

          @Override
          public void onAuthFailure(@NonNull String errorMessage) {
            android.widget.Toast.makeText(
                    FileBrowserActivity.this,
                    getString(R.string.auth_failed, errorMessage),
                    android.widget.Toast.LENGTH_LONG)
                .show();
            finish();
          }

          @Override
          public void onAuthCancelled() {
            LogUtils.d("FileBrowserActivity", "Authentication cancelled, closing");
            finish();
          }
        });
  }

  @Override
  protected void onSaveInstanceState(@NonNull Bundle outState) {
    super.onSaveInstanceState(outState);
    // Keep the list position and the multi-selection across a rotation
    if (fileListController != null) {
      fileListController.saveScrollState();
      java.util.ArrayList<String> selection = fileListController.getSelectionForSave();
      if (selection == null || fitsInSavedState(selection)) {
        outState.putStringArrayList(STATE_SELECTED_PATHS, selection);
        retainedSelection = null;
      } else {
        // "Select all" in a folder of thousands of files: too large for the saved state, which
        // Android refuses with a crash (TransactionTooLargeException). Kept in memory instead; it
        // survives a rotation, though not the end of the process.
        retainedSelection = selection;
        outState.putBoolean(STATE_SELECTION_RETAINED, true);
      }
    }
    // Keep an open rename or create-folder dialog with its input
    if (dialogController != null) {
      android.os.Bundle inputDialog = dialogController.saveOpenInputDialog();
      if (inputDialog != null) {
        outState.putBundle(STATE_INPUT_DIALOG, inputDialog);
      }
    }
  }

  /** Configures edge-to-edge display for better landscape experience without deprecated flags. */
  private void configureEdgeToEdgeDisplay() {
    // Use Activity EdgeToEdge helper for backward-compatible, borderless display
    EdgeToEdge.enable(this);
  }

  /**
   * The toolbar subtitle in search mode.
   *
   * @param count results found so far
   * @param done whether the search has finished
   * @return e.g. "3 results found…" while searching, "✓ 1 result found" when done
   */
  String searchSubtitle(int count, boolean done) {
    String text = getResources().getQuantityString(R.plurals.search_result_count, count, count);
    return done ? "✓ " + text : text + "…";
  }

  /**
   * The toolbar subtitle in selection mode, e.g. "1 file, 2 folders selected".
   *
   * @param fileCount selected files
   * @param folderCount selected folders
   */
  String selectionSubtitle(int fileCount, int folderCount) {
    android.content.res.Resources res = getResources();
    if (fileCount > 0 && folderCount > 0) {
      return getString(
          R.string.selection_files_and_folders,
          res.getQuantityString(R.plurals.selection_file_part, fileCount, fileCount),
          res.getQuantityString(R.plurals.selection_folder_part, folderCount, folderCount));
    } else if (folderCount > 0) {
      return res.getQuantityString(R.plurals.selection_folders_only, folderCount, folderCount);
    }
    return res.getQuantityString(R.plurals.selection_files_only, fileCount, fileCount);
  }

  /** Shows the search status as toolbar subtitle: results found so far, or the failure. */
  private void showSearchSubtitle() {
    if (getSupportActionBar() == null) return;
    String failure = searchViewModel.getSearchFailure();
    if (failure != null) {
      String reason = de.schliweb.sambalite.ui.utils.TransferErrorText.shortReason(this, failure);
      getSupportActionBar()
          .setSubtitle(
              getString(
                  R.string.search_failed,
                  reason != null ? reason : getString(R.string.transfer_error_connection)));
      return;
    }
    java.util.List<?> results = searchViewModel.getSearchResults().getValue();
    boolean searching = Boolean.TRUE.equals(searchViewModel.isSearching().getValue());
    getSupportActionBar()
        .setSubtitle(searchSubtitle(results != null ? results.size() : 0, !searching));
  }

  /** Resets the toolbar title and subtitle after leaving search mode. */
  void resetToolbarAfterSearch() {
    if (getSupportActionBar() != null) {
      getSupportActionBar().setTitle(connectionTitle());
    }
    showFolderSubtitle();
  }

  /** The toolbar title: the connection name, or "Files" before the connection is known. */
  private String connectionTitle() {
    SmbConnection conn = fileListViewModel != null ? fileListViewModel.getConnection() : null;
    if (conn != null && conn.getName() != null && !conn.getName().isEmpty()) {
      return conn.getName();
    }
    return getString(R.string.files_tab);
  }

  /**
   * Shows the number of entries in the current folder as toolbar subtitle. Search and selection
   * mode use the subtitle themselves and are left alone.
   */
  void showFolderSubtitle() {
    if (getSupportActionBar() == null) return;
    if (searchViewModel != null && searchViewModel.isInSearchMode()) return;
    if (fileListController != null && fileListController.isSelectionMode() && selectionCount > 0) {
      return;
    }
    getSupportActionBar()
        .setSubtitle(
            folderItemCount < 0 || (fileListController != null && fileListController.hasLoadError())
                ? null
                : getResources()
                    .getQuantityString(
                        R.plurals.folder_item_count, folderItemCount, folderItemCount));
  }

  /**
   * Navigates to the folder of a breadcrumb segment.
   *
   * @param depth 0 for the share root, n for the n-th folder below it
   */
  void navigateToBreadcrumb(int depth) {
    LogUtils.d("FileBrowserActivity", "Breadcrumb clicked, depth " + depth);
    if (searchViewModel != null && searchViewModel.isInSearchMode()) {
      searchViewModel.cancelSearch();
      fileListController.setSearchMode(false);
      resetToolbarAfterSearch();
    }
    String internal = fileListViewModel.getCurrentPathInternal();
    java.util.List<String> parts = BreadcrumbView.splitPath(internal);
    if (depth >= parts.size()) {
      return; // current folder
    }
    String target = depth == 0 ? "/" : String.join("/", parts.subList(0, depth));
    fileListViewModel.navigateToPathWithHierarchy(target);
  }

  /** Sets up the toolbar. */
  private void setupToolbar() {
    androidx.appcompat.widget.Toolbar toolbar = findViewById(R.id.toolbar);
    if (toolbar != null) {
      de.schliweb.sambalite.ui.utils.UIHelper.applyHorizontalSystemInsets(toolbar);
    }
    setSupportActionBar(toolbar);
    if (getSupportActionBar() != null) {
      getSupportActionBar().setDisplayHomeAsUpEnabled(true);
      getSupportActionBar().setTitle(connectionTitle());
    }
    LogUtils.d("FileBrowserActivity", "Toolbar set up");
  }

  /** Initializes UI components. */
  private void initializeUIComponents() {
    recyclerView = findViewById(R.id.files_recycler_view);
    swipeRefreshLayout = findViewById(R.id.swipe_refresh);
    emptyView = findViewById(R.id.empty_state);
    currentPathView = findViewById(R.id.current_path);
    de.schliweb.sambalite.ui.utils.UIHelper.applyHorizontalSystemInsets(currentPathView);
    fab = findViewById(R.id.fab);
    fabMultiOptions = findViewById(R.id.fab_multi_options);
    fabSelectAll = findViewById(R.id.fab_select_all);
    fabClearSelection = findViewById(R.id.fab_clear_selection);
    fabSelectFolder = findViewById(R.id.fab_select_folder);
    LogUtils.d("FileBrowserActivity", "UI components initialized");
  }

  /** Initializes ViewModels. */
  private void initializeViewModels() {
    fileListViewModel = new ViewModelProvider(this, viewModelFactory).get(FileListViewModel.class);
    fileOperationsViewModel =
        new ViewModelProvider(this, viewModelFactory).get(FileOperationsViewModel.class);
    searchViewModel = new ViewModelProvider(this, viewModelFactory).get(SearchViewModel.class);
    // FileBrowserViewModel initialization removed as it's no longer needed
    LogUtils.d("FileBrowserActivity", "ViewModels initialized");
  }

  /** Initializes shared state. */
  private void initializeSharedState() {
    // FileBrowserUIState is now injected by Dagger
    LogUtils.d("FileBrowserActivity", "Shared state initialized");
  }

  /** Sets up observers for ViewModels. */
  private void setupViewModelObservers() {
    // The summary of completed transfers is shown when the queue has run empty
    de.schliweb.sambalite.transfer.db.TransferDatabase.getInstance(getApplicationContext())
        .pendingTransferDao()
        .observePendingCount()
        .observe(
            this,
            count -> {
              openTransferCount = count != null ? count : 0;
              if (openTransferCount == 0) {
                scheduleTransferSummary();
              } else {
                summaryHandler.removeCallbacks(showTransferSummaryRunnable);
              }
            });

    searchViewModel
        .isSearching()
        .observe(
            this,
            isSearching -> {
              if (isSearching) {
                // Prevent the getFiles() observer from overwriting search results
                fileListController.setSearchMode(true);
                fileListController.setSearchEmptyText(getString(R.string.searching_files), null);

                // Update toolbar to show search is in progress
                if (getSupportActionBar() != null) {
                  getSupportActionBar()
                      .setTitle("\uD83D\uDD0D " + searchViewModel.getCurrentSearchQuery());
                  getSupportActionBar().setSubtitle(getString(R.string.searching_files));
                }
              } else {
                // Search is complete — update toolbar to show final result count
                LogUtils.d(
                    "FileBrowserActivity",
                    "isSearching=false, isInSearchMode=" + searchViewModel.isInSearchMode());
                if (searchViewModel.isInSearchMode() && getSupportActionBar() != null) {
                  String failure = searchViewModel.getSearchFailure();
                  if (failure != null) {
                    // The worker could not search, e.g. the server is unreachable: say so
                    // instead of reporting "0 results"
                    String reason =
                        de.schliweb.sambalite.ui.utils.TransferErrorText.shortReason(
                            FileBrowserActivity.this, failure);
                    String msg =
                        getString(
                            R.string.search_failed,
                            reason != null
                                ? reason
                                : getString(R.string.transfer_error_connection));
                    getSupportActionBar().setSubtitle(msg);
                    fileListController.setSearchEmptyText(
                        getString(R.string.search_failed_title),
                        reason != null ? reason : getString(R.string.transfer_error_connection));
                    de.schliweb.sambalite.ui.utils.UIHelper.with(FileBrowserActivity.this)
                        .message(msg)
                        .error()
                        .show();
                    LogUtils.w("FileBrowserActivity", "Search failed: " + failure);
                    return;
                  }
                  java.util.List<?> results = searchViewModel.getSearchResults().getValue();
                  int count = results != null ? results.size() : 0;
                  String msg = searchSubtitle(count, true);
                  getSupportActionBar().setSubtitle(msg);
                  fileListController.setSearchEmptyText(
                      getString(R.string.search_no_matches),
                      getString(R.string.search_no_matches_message));
                  de.schliweb.sambalite.ui.utils.UIHelper.showInfo(FileBrowserActivity.this, msg);
                  LogUtils.i("FileBrowserActivity", "Search complete: " + count + " results found");
                }
                // Keep searchMode true so results stay visible until user navigates away
              }
            });

    searchViewModel
        .getSearchResults()
        .observe(
            this,
            searchResults -> {
              if (searchViewModel.isInSearchMode() && searchResults != null) {
                // After a rotation the new controller starts outside search mode; without this
                // the folder listing replaced the restored results
                if (!fileListController.isSearchMode()) {
                  fileListController.setSearchMode(true);
                }
                fileListController.updateAdapter(searchResults);
                onFileStatisticsUpdated(searchResults);
                // Update toolbar to indicate search mode
                if (getSupportActionBar() != null) {
                  getSupportActionBar()
                      .setTitle("\uD83D\uDD0D " + searchViewModel.getCurrentSearchQuery());
                  boolean stillSearching =
                      Boolean.TRUE.equals(searchViewModel.isSearching().getValue());
                  if (stillSearching || searchViewModel.getSearchFailure() == null) {
                    getSupportActionBar()
                        .setSubtitle(searchSubtitle(searchResults.size(), !stillSearching));
                  }
                }
                LogUtils.d(
                    "FileBrowserActivity",
                    "Search results updated: " + searchResults.size() + " items");
                // No direct Service call needed here – the executeOperation loop handles it.
              }
            });

    // Ensure FABs visibility reflects current list state, especially for empty folders
    fileListViewModel
        .getFiles()
        .observe(
            this,
            files -> {
              // Respect multi-select: do not show regular FABs while selection is active
              boolean selectionActive =
                  fileListController != null
                      && fileListController.isSelectionMode()
                      && selectionCount > 0;
              if (folderPickerMode) {
                // In folder picker mode, keep regular FABs hidden
                fab.setVisibility(View.GONE);
              } else if (selectionActive) {
                // Keep regular FABs fully gone so they don't take space
                fab.setVisibility(View.GONE);
              } else {
                // Ensure upload and create-folder buttons are visible
                if (!fab.isShown()) fab.show();
              }
            });

    fileOperationsViewModel
        .isAnyOperationActive()
        .observe(
            this,
            active -> {
              if (Boolean.TRUE.equals(active)) {
                if (!progressController.isTransferDialogShowing()) {
                  String title =
                      Boolean.TRUE.equals(fileOperationsViewModel.isFinalizing().getValue())
                          ? getString(R.string.finalizing)
                          : Boolean.TRUE.equals(fileOperationsViewModel.isUploading().getValue())
                              ? getString(R.string.uploading)
                              : getString(R.string.downloading);
                  progressController.showTransferProgressDialog(title);
                  progressController.setDetailedProgressDialogCancelAction(
                      () -> {
                        if (Boolean.TRUE.equals(fileOperationsViewModel.isUploading().getValue())) {
                          fileOperationsViewModel.cancelUpload();
                        } else if (Boolean.TRUE.equals(
                            fileOperationsViewModel.isDownloading().getValue())) {
                          fileOperationsViewModel.cancelDownload();
                        }
                      });
                }
              } else {
                progressController.hideTransferProgressDialog();
              }
            });

    fileOperationsViewModel
        .getTransferProgress()
        .observe(
            this,
            tp -> {
              if (tp == null) return;

              if (!progressController.isTransferDialogShowing()
                  && Boolean.TRUE.equals(
                      fileOperationsViewModel.isAnyOperationActive().getValue())) {
                String title =
                    Boolean.TRUE.equals(fileOperationsViewModel.isFinalizing().getValue())
                        ? getString(R.string.finalizing)
                        : Boolean.TRUE.equals(fileOperationsViewModel.isUploading().getValue())
                            ? getString(R.string.uploading)
                            : getString(R.string.downloading);
                progressController.showTransferProgressDialog(title);
                progressController.setDetailedProgressDialogCancelAction(
                    () -> {
                      if (Boolean.TRUE.equals(fileOperationsViewModel.isUploading().getValue())) {
                        fileOperationsViewModel.cancelUpload();
                      } else if (Boolean.TRUE.equals(
                          fileOperationsViewModel.isDownloading().getValue())) {
                        fileOperationsViewModel.cancelDownload();
                      }
                    });
              }

              progressController.updateDetailedProgress(
                  tp.percentage(), tp.statusText(), tp.fileName());
            });

    fileListViewModel
        .getShowThumbnails()
        .observe(
            this,
            showThumbnails -> {
              if (fileListController != null) {
                fileListController.setShowThumbnails(showThumbnails);
              }
            });

    LogUtils.d("FileBrowserActivity", "ViewModel observers set up");
  }

  /**
   * Restores progress dialogs for ongoing operations if needed.
   *
   * <p>This method checks the current state of ongoing operations such as searching, uploading, and
   * downloading using the respective ViewModel instances. If an operation is active, the
   * corresponding progress dialog is displayed.
   *
   * <p>The following scenarios are handled: 1. Shows a search progress dialog if a search operation
   * is active. 2. Shows a transfer progress dialog in the case of an ongoing file upload or
   * download, with appropriate titles indicating "Uploading" or "Downloading". 3. Allows setting a
   * cancel action for the transfer progress dialog to support interruption of ongoing file
   * operations based on user input.
   */
  private void restoreProgressDialogsIfNeeded() {
    // Search progress is now shown inline via toolbar — no dialog needed

    boolean uploading = Boolean.TRUE.equals(fileOperationsViewModel.isUploading().getValue());
    boolean downloading = Boolean.TRUE.equals(fileOperationsViewModel.isDownloading().getValue());
    boolean any =
        uploading
            || downloading
            || Boolean.TRUE.equals(fileOperationsViewModel.isAnyOperationActive().getValue());

    if (any) {
      boolean finalizingActive =
          Boolean.TRUE.equals(fileOperationsViewModel.isFinalizing().getValue());
      if (finalizingActive) {
        progressController.showTransferProgressDialog(getString(R.string.finalizing));
      } else if (uploading) {
        progressController.showTransferProgressDialog(getString(R.string.uploading));
      } else if (downloading) {
        progressController.showTransferProgressDialog(getString(R.string.downloading));
      } else {
        progressController.showTransferProgressDialog();
      }
    }

    // Also covers the dialog that the new ProgressController reopens from the transfer progress
    // after a rotation while a file is being opened (no upload/download flag is set for that):
    // without an action its Cancel button did nothing.
    progressController.setDetailedProgressDialogCancelAction(
        () -> {
          if (Boolean.TRUE.equals(fileOperationsViewModel.isUploading().getValue())) {
            fileOperationsViewModel.cancelUpload();
          } else {
            fileOperationsViewModel.cancelDownload();
          }
        });
  }

  /** Initializes controllers. */
  private void initializeControllers() {
    // Create controllers
    inputController = new InputController(this);
    progressController = new ProgressController(this);
    fileListController =
        new FileListController(
            recyclerView,
            swipeRefreshLayout,
            emptyView,
            currentPathView,
            fileListViewModel,
            uiState);

    dialogController =
        new DialogController(
            this, fileListViewModel, fileOperationsViewModel, searchViewModel, uiState);

    fileOperationsController =
        new FileOperationsController(
            this, fileOperationsViewModel, fileListViewModel, uiState, backgroundSmbManager);

    activityResultController = new ActivityResultController(this, uiState, inputController);
    // registers for an activity result, so it is made while the activity is created
    mediaLocationPrompt = new MediaLocationPrompt(this, this::onMediaLocationAnswered);
    // A question taken over from before waits for access and the connection: its action needs it
    mediaLocationPrompt.hold();

    // ServiceController removed; BackgroundSmbManager handles service binding internally.

    // Initialize thumbnail manager for image previews
    thumbnailManager = new ThumbnailManager(this, smbRepository);
    fileListController.setThumbnailManager(thumbnailManager);

    LogUtils.d("FileBrowserActivity", "Controllers initialized");
  }

  /** Sets up controller callbacks. */
  private void setupControllerCallbacks() {
    // Set up FileListController callbacks
    fileListController.setFileOptionsCallback(this);
    fileListController.setFileStatisticsCallback(this);
    fileListController.setFolderChangeCallback(this::onRemoteFolderChanged);

    // Set up DialogController callbacks
    dialogController.setFileOperationCallback(
        new DialogController.FileOperationCallback() {
          @Override
          public void onDownloadRequested(SmbFileItem file) {
            fileOperationsController.getFileOperationRequester().requestFileOrFolderDownload(file);
          }
        });
    dialogController.setSearchCallback(
        (query, searchType, includeSubfolders) -> {
          KeyboardUtils.hideKeyboard(this);
          searchViewModel.searchFiles(query, searchType, includeSubfolders);
        });
    dialogController.setFileOpenCallback(this);
    dialogController.setMultiSelectCallback(this);
    dialogController.setUploadCallback(
        new DialogController.UploadCallback() {
          @Override
          public void onFileUploadRequested() {
            activityResultController.selectFileToUpload();
          }

          @Override
          public void onFolderContentsUploadRequested() {
            activityResultController.selectFolderToUpload();
          }
        });

    // Set up FileOperationsController callbacks
    fileOperationsController.setProgressCallback(progressController);
    fileOperationsController.setActivityResultController(activityResultController);
    fileOperationsController.setDialogController(
        dialogController); // Set DialogController for confirmation dialogs

    // Set the FileOperationRequester on the DialogController
    dialogController.setFileOperationRequester(
        fileOperationsController.getFileOperationRequester());

    fileOperationsController.addListener(this);

    // Set up ActivityResultController callbacks
    activityResultController.setFileOperationCallback(
        new ActivityResultController.FileOperationCallback() {
          @Override
          public void onFileUploadResult(Uri uri) {
            // Photos and videos: ask for their location first, once (#55)
            if (MediaLocationPrompt.isToBeAsked(FileBrowserActivity.this)
                && MediaLocationPrompt.anyPhotoOrVideo(
                    FileBrowserActivity.this, java.util.List.of(uri))) {
              Bundle args = new Bundle();
              args.putParcelable("uri", uri);
              mediaLocationPrompt.askOnce(ASK_UPLOAD_FILE, args);
            } else {
              fileOperationsController.handleFileUpload(uri);
            }
          }

          @Override
          public void onMultipleFileUploadResult(java.util.List<Uri> uris) {
            if (MediaLocationPrompt.isToBeAsked(FileBrowserActivity.this)
                && MediaLocationPrompt.anyPhotoOrVideo(FileBrowserActivity.this, uris)) {
              Bundle args = new Bundle();
              args.putParcelableArrayList("uris", new java.util.ArrayList<>(uris));
              mediaLocationPrompt.askOnce(ASK_UPLOAD_FILES, args);
            } else {
              fileOperationsController.handleMultipleFileUploads(uris);
            }
          }

          @Override
          public void onFileDownloadResult(Uri uri) {
            fileOperationsController.handleFileDownload(uri);
          }

          @Override
          public void onFolderDownloadResult(Uri uri) {
            LogUtils.d(
                "FileBrowserActivity",
                "onFolderDownloadResult: uri="
                    + uri
                    + ", isMultiDownloadPending="
                    + uiState.isMultiDownloadPending()
                    + ", pendingItems="
                    + (uiState.getPendingMultiDownloadItems() != null
                        ? uiState.getPendingMultiDownloadItems().size()
                        : "null")
                    + ", selectedFile="
                    + (uiState.getSelectedFile() != null
                        ? uiState.getSelectedFile().getName()
                        : "null"));
            if (uiState.isMultiDownloadPending()) {
              fileOperationsController.handleMultipleFileDownloadsWithTargetUri(uri);
            } else {
              fileOperationsController.handleFolderDownload(uri);
            }
          }

          @Override
          public void onFolderUploadResult(Uri uri) {
            // A folder may hold photos: ask for their location first, once (#55)
            Bundle args = new Bundle();
            args.putParcelable("uri", uri);
            mediaLocationPrompt.askOnce(ASK_UPLOAD_FOLDER, args);
          }

          @Override
          public void onFolderGrantForSelectedFilesResult(Uri treeUri) {
            fileOperationsController.handleFolderGrantForSelectedFiles(treeUri);
          }

          @Override
          public void onSyncFolderSelected(Uri uri) {
            handleSyncFolderSelected(uri);
          }
        });

    // Listen for selection changes to update toolbar actions
    fileListController.setLeaveSearchCallback(
        () -> {
          searchViewModel.leaveSearchMode();
          fileListController.setSearchMode(false);
          resetToolbarAfterSearch();
        });
    fileListController.setSelectionChangedCallback(
        (count, items) -> {
          selectionCount = count;
          selectedItems = new java.util.ArrayList<>(items);
          // Update toolbar subtitle with selection count
          if (getSupportActionBar() != null) {
            if (fileListController.isSelectionMode() && selectionCount > 0) {
              int fileCount = 0;
              int folderCount = 0;
              for (SmbFileItem item : items) {
                if (item.isDirectory()) folderCount++;
                else fileCount++;
              }
              getSupportActionBar().setSubtitle(selectionSubtitle(fileCount, folderCount));
            } else if (searchViewModel != null && searchViewModel.isInSearchMode()) {
              // Back to the result count after a selection among search results
              showSearchSubtitle();
            } else {
              getSupportActionBar().setSubtitle(null);
              showFolderSubtitle();
            }
          }
          // Toggle FAB visibility for multi-select actions
          boolean showMultiFabs = fileListController.isSelectionMode() && selectionCount > 0;
          if (showMultiFabs) {
            // Ensure regular FABs do not take space
            fab.setVisibility(View.GONE);
            // Improve placement of multi-select FABs when regular ones are hidden
            adjustMultiSelectFabPlacement();
            if (fabMultiOptions.getVisibility() != View.VISIBLE) fabMultiOptions.show();
            if (fabSelectAll.getVisibility() != View.VISIBLE) fabSelectAll.show();
            if (fabClearSelection.getVisibility() != View.VISIBLE) fabClearSelection.show();
          } else {
            // Restore default visibility of regular FABs
            fab.setVisibility(View.VISIBLE);
            if (fabMultiOptions.isShown()) fabMultiOptions.hide();
            if (fabSelectAll.isShown()) fabSelectAll.hide();
            if (fabClearSelection.isShown()) fabClearSelection.hide();
          }
          // Update menu item visibility/enabled state
          invalidateOptionsMenu();
        });

    // Set up sync callbacks
    dialogController.setSyncSetupCallback(
        new DialogController.SyncSetupCallback() {
          @Override
          public void onSyncSetupRequested(
              SyncDirection direction,
              int intervalMinutes,
              String remotePath,
              boolean wifiOnly,
              boolean mirror,
              boolean mirrorUseTrash) {
            handleSyncSetupConfirmed(
                direction, intervalMinutes, remotePath, wifiOnly, mirror, mirrorUseTrash);
          }

          @Override
          public void onSyncFolderPickRequested() {
            activityResultController.selectFolderForSync();
          }
        });

    // Set up folder sync callback for context menu
    dialogController.setFolderSyncCallback(
        new DialogController.FolderSyncCallback() {
          @Override
          public void onSetupSyncRequested(SmbFileItem folder) {
            handleFolderSyncSetup(folder);
          }

          @Override
          public void onSyncNowRequested(SmbFileItem folder) {
            handleSyncNow(folder);
          }

          @Override
          public void onEditSyncRequested(SmbFileItem folder) {
            handleFolderSyncEdit(folder);
          }

          @Override
          public void onRemoveSyncRequested(SmbFileItem folder) {
            handleFolderSyncRemove(folder);
          }

          @Override
          public boolean hasSyncConfig(SmbFileItem folder) {
            return findSyncConfigForFolder(folder) != null;
          }

          @Override
          public boolean isSyncPaused(SmbFileItem folder) {
            SyncConfig config = findSyncConfigForFolder(folder);
            return config != null && !config.isEnabled();
          }

          @Override
          public void onResumeSyncRequested(SmbFileItem folder) {
            SyncConfig config = findSyncConfigForFolder(folder);
            if (config == null) return;
            new Thread(() -> syncManager.setConfigEnabled(config.getId(), true), "ResumeSync")
                .start();
            progressController.showInfo(getString(R.string.sync_resumed));
          }

          @Override
          public boolean isSyncRunning(SmbFileItem folder) {
            SyncConfig config = findSyncConfigForFolder(folder);
            return config != null && syncRunState.isRunning(config);
          }

          @Override
          public void onStopSyncRequested(SmbFileItem folder) {
            handleStopSync(folder);
          }
        });

    LogUtils.d("FileBrowserActivity", "Controller callbacks set up");
  }

  /** Sets up UI event listeners. */
  private void setupUIEventListeners() {
    // "New" FAB: create a folder or upload files / folder contents
    fab.setOnClickListener(
        v -> {
          LogUtils.d("FileBrowserActivity", "Main FAB clicked");
          dialogController.showUploadOptionsDialog();
        });

    // Breadcrumbs: jump straight to a parent folder
    currentPathView.setOnSegmentClickListener(this::navigateToBreadcrumb);

    // Auto-hide/show FABs on scroll
    recyclerView.addOnScrollListener(
        new RecyclerView.OnScrollListener() {
          @Override
          public void onScrolled(RecyclerView recyclerView, int dx, int dy) {
            super.onScrolled(recyclerView, dx, dy);
            boolean selectionActive =
                fileListController != null
                    && fileListController.isSelectionMode()
                    && selectionCount > 0;
            if (selectionActive) {
              // Do not manipulate regular FABs during selection
              return;
            }
            if (dy > 0) {
              // Scrolling down -> hide
              if (fab.isShown()) fab.hide();
            } else if (dy < 0) {
              // Scrolling up -> show
              if (!fab.isShown()) fab.show();
            }
          }

          @Override
          public void onScrollStateChanged(RecyclerView recyclerView, int newState) {
            super.onScrollStateChanged(recyclerView, newState);
            if (newState == RecyclerView.SCROLL_STATE_IDLE) {
              boolean selectionActive =
                  fileListController != null
                      && fileListController.isSelectionMode()
                      && selectionCount > 0;
              if (selectionActive) {
                // Keep regular FABs gone during selection
                fab.setVisibility(View.GONE);
                return;
              }
              // If at top or idle, ensure FABs are visible
              boolean canScrollUp = recyclerView.canScrollVertically(-1);
              if (!canScrollUp) {
                if (!fab.isShown()) fab.show();
              }
            }
          }
        });

    // Multi-select FABs
    if (fabSelectAll != null) {
      fabSelectAll.setOnClickListener(
          v -> {
            LogUtils.d("FileBrowserActivity", "FAB select all clicked");
            if (fileListController != null) {
              fileListController.selectAllVisible();
            }
          });
    }
    if (fabMultiOptions != null) {
      fabMultiOptions.setOnClickListener(
          v -> {
            LogUtils.d("FileBrowserActivity", "FAB multi options clicked (" + selectionCount + ")");
            if (selectionCount > 0) {
              onMultiSelectOptionsClick(selectedItems);
            }
          });
    }
    if (fabClearSelection != null) {
      fabClearSelection.setOnClickListener(
          v -> {
            LogUtils.d("FileBrowserActivity", "FAB clear selection clicked");
            fileListController.clearSelection();
          });
    }

    LogUtils.d("FileBrowserActivity", "UI event listeners set up");
  }

  /** Loads the connection from the intent. */
  private void loadConnectionFromIntent() {
    String connectionId = getIntent().getStringExtra(EXTRA_CONNECTION_ID);
    if (connectionId == null) {
      LogUtils.e("FileBrowserActivity", "No connection ID specified in intent");
      // A snackbar would vanish with the finishing activity; a toast stays visible
      android.widget.Toast.makeText(
              this, R.string.connection_not_found, android.widget.Toast.LENGTH_LONG)
          .show();
      finish();
      return;
    }
    LogUtils.d("FileBrowserActivity", "Connection ID from intent: " + connectionId);

    // Load connection from MainViewModel
    MainViewModel mainViewModel =
        new ViewModelProvider(this, viewModelFactory).get(MainViewModel.class);
    LogUtils.d("FileBrowserActivity", "MainViewModel initialized to load connection");

    mainViewModel
        .getConnections()
        .observe(
            this,
            connections -> {
              LogUtils.d(
                  "FileBrowserActivity",
                  "Searching for connection with ID: "
                      + connectionId
                      + " among "
                      + connections.size()
                      + " connections");
              for (SmbConnection connection : connections) {
                if (connection.getId().equals(connectionId)) {
                  LogUtils.i("FileBrowserActivity", "Connection found: " + connection.getName());
                  fileListViewModel.setConnection(connection);
                  mediaLocationPrompt.release();
                  if (thumbnailManager != null) {
                    thumbnailManager.setConnection(connection);
                  }
                  if (getSupportActionBar() != null
                      && (searchViewModel == null || !searchViewModel.isInSearchMode())) {
                    getSupportActionBar().setTitle(connectionTitle());
                  }

                  // Check if we were opened from a notification or share handoff and handle it
                  checkAndHandleSearchNotification();
                  checkAndHandleUploadNotification();
                  checkAndHandleDownloadNotification();
                  checkAndHandleStreamNotification();
                  checkAndHandleShareUpload();

                  // Open the connection's default folder on a plain fresh start
                  maybeNavigateToDefaultFolder(connection);
                  return;
                }
              }

              // Connection not found
              LogUtils.e("FileBrowserActivity", "Connection not found with ID: " + connectionId);
              android.widget.Toast.makeText(
                      this, R.string.connection_not_found, android.widget.Toast.LENGTH_LONG)
                  .show();
              finish();
            });
  }

  /**
   * Navigates to the connection's configured default folder (share-relative) when the activity was
   * opened normally, i.e. not from a notification or Share handoff that navigates to its own target
   * directory. Applied only once per fresh start (Issue #27 follow-up).
   *
   * @param connection the active connection
   */
  private void maybeNavigateToDefaultFolder(@NonNull SmbConnection connection) {
    if (!navigateToDefaultFolderPending) {
      return;
    }
    navigateToDefaultFolderPending = false;

    Intent intent = getIntent();
    if (intent.getBooleanExtra(EXTRA_FROM_SEARCH_NOTIFICATION, false)
        || intent.getBooleanExtra(EXTRA_FROM_UPLOAD_NOTIFICATION, false)
        || intent.getBooleanExtra(EXTRA_FROM_DOWNLOAD_NOTIFICATION, false)
        || intent.getBooleanExtra(EXTRA_FROM_STREAM_NOTIFICATION, false)
        || intent.getBooleanExtra(EXTRA_FROM_SHARE_UPLOAD, false)) {
      // These flows navigate to their own target directory
      return;
    }

    String defaultFolder = normalizeInternalPath(connection.getInitialPath());
    if (defaultFolder.isEmpty()) {
      return;
    }

    // Verify the folder still exists on the server before navigating (it may have been
    // renamed or deleted since the connection was configured). Stay at the share root and
    // inform the user if it is missing.
    new Thread(
            () -> {
              boolean exists;
              try {
                exists =
                    de.schliweb.sambalite.util.InteractiveCalls.withTimeout(
                        () -> smbRepository.folderExists(connection, defaultFolder));
              } catch (Exception e) {
                LogUtils.w(
                    "FileBrowserActivity",
                    "Failed to check default folder existence: " + e.getMessage());
                // On check failure, fall back to the previous behavior and try to navigate
                exists = true;
              }
              final boolean folderExists = exists;
              runOnUiThread(
                  () -> {
                    if (isFinishing() || isDestroyed()) {
                      return;
                    }
                    if (folderExists) {
                      LogUtils.i(
                          "FileBrowserActivity", "Navigating to default folder: " + defaultFolder);
                      fileListViewModel.navigateToPathWithHierarchy(defaultFolder);
                    } else {
                      LogUtils.w(
                          "FileBrowserActivity",
                          "Default folder does not exist, staying at share root: " + defaultFolder);
                      de.schliweb.sambalite.ui.utils.UIHelper.showInfo(
                          FileBrowserActivity.this,
                          getString(R.string.default_folder_not_found, defaultFolder));
                    }
                  });
            },
            "DefaultFolderCheck")
        .start();
  }

  /**
   * Callback for when the remote folder changes. Updates the current SMB folder in preferences.
   *
   * @param newRemotePath The new remote path
   */
  /**
   * Configures the activity for folder picker mode. Hides regular FABs and shows the "Select this
   * folder" button.
   */
  private void setupFolderPickerMode() {
    LogUtils.d("FileBrowserActivity", "Setting up folder picker mode");
    fab.setVisibility(View.GONE);
    fabSelectFolder.setVisibility(View.VISIBLE);
    fabSelectFolder.setOnClickListener(
        v -> {
          // The current folder is already saved in preferences by onRemoteFolderChanged
          LogUtils.d("FileBrowserActivity", "Folder selected in picker mode, finishing activity");
          // Tells the share dialog that this folder was chosen (Back leaves the old target)
          setResult(RESULT_OK);
          finish();
        });
  }

  private void onRemoteFolderChanged(String newRemotePath) {
    LogUtils.d("FileBrowserActivity", "Remote folder changed to: " + newRemotePath);
    // Persist both the connection ID and the *internal* path (without share-name prefix) so
    // share-handoff uploads can build the correct remote target. Issue #27: previously the
    // display path (share/sub) was persisted and the ShareReceiver mis-interpreted the first
    // segment as a connection name, leading to duplicated path segments such as "AA/AA".
    SmbConnection conn = fileListViewModel.getConnection();
    String internalPath = fileListViewModel.getCurrentPathInternal();
    if (conn != null) {
      PreferenceUtils.setCurrentSmbContext(this, conn.getId(), internalPath);
    } else {
      // Fallback for safety
      PreferenceUtils.setCurrentSmbFolder(this, internalPath);
    }
    // Update sync direction markers for the current folder (use internal path without share name)
    updateSyncDirections(internalPath);
  }

  /**
   * Updates the sync direction markers for folders in the current directory. Checks all SyncConfigs
   * for the current connection and marks folders whose remotePath starts with or equals the current
   * path.
   *
   * @param currentPath The current remote path being browsed
   */
  private void updateSyncDirections(String currentPath) {
    SmbConnection conn = fileListViewModel.getConnection();
    if (conn == null || fileListController == null) {
      LogUtils.d(
          "FileBrowserActivity",
          "updateSyncDirections: conn="
              + conn
              + ", fileListController="
              + fileListController
              + " -> ABORT");
      return;
    }

    LogUtils.d(
        "FileBrowserActivity",
        "updateSyncDirections: currentPath='"
            + currentPath
            + "', connectionId='"
            + conn.getId()
            + "'");

    java.util.Map<String, SyncDirection> syncDirections = new java.util.HashMap<>();
    java.util.List<SyncConfig> allConfigs = syncManager.getAllSyncConfigs();

    LogUtils.d(
        "FileBrowserActivity", "updateSyncDirections: total SyncConfigs=" + allConfigs.size());

    for (SyncConfig config : allConfigs) {
      LogUtils.d(
          "FileBrowserActivity",
          "updateSyncDirections: checking config: connectionId='"
              + config.getConnectionId()
              + "', remotePath='"
              + config.getRemotePath()
              + "', enabled="
              + config.isEnabled()
              + ", direction="
              + config.getDirection());
      if (!conn.getId().equals(config.getConnectionId()) || !config.isEnabled()) {
        LogUtils.d(
            "FileBrowserActivity", "updateSyncDirections: SKIPPED (wrong connection or disabled)");
        continue;
      }
      String remotePath = config.getRemotePath();
      if (remotePath == null) {
        continue;
      }
      // Normalize remotePath: replace backslashes, strip share name prefix (legacy configs)
      String normalizedRemotePath = remotePath.replace('\\', '/').trim();
      if (normalizedRemotePath.endsWith("/"))
        normalizedRemotePath = normalizedRemotePath.substring(0, normalizedRemotePath.length() - 1);
      String shareName = conn.getShare();
      if (shareName != null
          && !shareName.isEmpty()
          && normalizedRemotePath.startsWith(shareName + "/")) {
        normalizedRemotePath = normalizedRemotePath.substring(shareName.length() + 1);
      }
      // Normalize: for root path (empty), use empty string so startsWith works correctly
      String normalizedCurrent =
          currentPath.isEmpty()
              ? ""
              : (currentPath.endsWith("/") ? currentPath : currentPath + "/");
      LogUtils.d(
          "FileBrowserActivity",
          "updateSyncDirections: normalizedCurrent='"
              + normalizedCurrent
              + "', remotePath='"
              + normalizedRemotePath
              + "', startsWith="
              + normalizedRemotePath.startsWith(normalizedCurrent));
      // Check if the sync config's remotePath is a direct child of the current path
      if (normalizedRemotePath.startsWith(normalizedCurrent)) {
        // The sync folder is at or below the current directory
        // Extract the immediate child folder name
        String remainder = normalizedRemotePath.substring(normalizedCurrent.length());
        if (remainder.endsWith("/")) {
          remainder = remainder.substring(0, remainder.length() - 1);
        }
        if (!remainder.isEmpty() && !remainder.contains("/")) {
          // Only mark direct children that ARE the sync folder (not intermediate parents)
          String fullChildPath = normalizedCurrent + remainder;
          // Only add if not already present (first config wins)
          if (!syncDirections.containsKey(fullChildPath)) {
            syncDirections.put(fullChildPath, config.getDirection());
          }
        }
        // If remainder is empty, the sync folder IS the current directory (don't mark it)
      }
      // Also check exact match (the current folder itself is a sync target)
      if (normalizedRemotePath.equals(currentPath)
          || normalizedRemotePath.equals(normalizedCurrent)) {
        // Mark all items? No — the folder itself is synced, not individual children
        // We could show a general indicator, but for now we skip this case
      }
    }

    LogUtils.d(
        "FileBrowserActivity",
        "Sync directions updated: " + syncDirections.size() + " marked folders");
    fileListController.setSyncDirections(syncDirections);
  }

  /** Checks if the activity was opened from a search notification and handles it. */
  private void checkAndHandleSearchNotification() {
    Intent intent = getIntent();
    if (intent.getBooleanExtra(EXTRA_FROM_SEARCH_NOTIFICATION, false)) {
      LogUtils.d("FileBrowserActivity", "Activity opened from search notification");

      // Extract search parameters from intent
      String searchQuery = intent.getStringExtra(EXTRA_SEARCH_QUERY);
      int searchType = intent.getIntExtra(EXTRA_SEARCH_TYPE, 0);
      boolean includeSubfolders = intent.getBooleanExtra(EXTRA_SEARCH_INCLUDE_SUBFOLDERS, true);

      if (searchQuery != null && !searchQuery.isEmpty()) {
        boolean alreadySearching = Boolean.TRUE.equals(searchViewModel.isSearching().getValue());
        if (alreadySearching) {
          LogUtils.i(
              "FileBrowserActivity", "Search already in progress – results are updating live");
        } else {
          LogUtils.i("FileBrowserActivity", "Starting search from notification: " + searchQuery);
          // Start the search
          searchViewModel.searchFiles(searchQuery, searchType, includeSubfolders);
        }
      }
    }
  }

  /** Checks if the activity was opened from an upload notification and handles it. */
  private void checkAndHandleUploadNotification() {
    Intent intent = getIntent();
    if (intent.getBooleanExtra(EXTRA_FROM_UPLOAD_NOTIFICATION, false)) {
      LogUtils.d("FileBrowserActivity", "Activity opened from upload notification");

      // Extract directory path from intent
      String directoryPath = intent.getStringExtra(EXTRA_DIRECTORY_PATH);

      if (directoryPath != null && !directoryPath.isEmpty()) {
        LogUtils.i("FileBrowserActivity", "Navigating to upload directory: " + directoryPath);
        // Navigate to the directory with proper hierarchy to enable up navigation
        fileListViewModel.navigateToPathWithHierarchy(directoryPath);
        fileListViewModel.refreshCurrentDirectory();
      }

      // Ensure the regular transfer progress dialog is visible, even if this Activity
      // did not initiate the upload (e.g., upload started from ShareReceiverActivity).
      // This mirrors the regular in-app upload UX when opening from notification.
      String title = getString(R.string.uploading);
      progressController.showTransferProgressDialog(title);
      progressController.setDetailedProgressDialogCancelAction(
          () -> fileOperationsViewModel.cancelUpload());
    }
  }

  /** Checks if the activity was opened from a download notification and handles it. */
  private void checkAndHandleDownloadNotification() {
    Intent intent = getIntent();
    if (intent.getBooleanExtra(EXTRA_FROM_DOWNLOAD_NOTIFICATION, false)) {
      LogUtils.d("FileBrowserActivity", "Activity opened from download notification");

      // Extract directory path from intent
      String directoryPath = intent.getStringExtra(EXTRA_DIRECTORY_PATH);

      if (directoryPath != null && !directoryPath.isEmpty()) {
        LogUtils.i("FileBrowserActivity", "Navigating to download directory: " + directoryPath);

        // Navigate to the directory
        fileListViewModel.navigateToPath(directoryPath);
      }
    }
  }

  /** Checks if the activity was opened from a streaming notification and handles it. */
  private void checkAndHandleStreamNotification() {
    Intent intent = getIntent();
    if (intent.getBooleanExtra(EXTRA_FROM_STREAM_NOTIFICATION, false)) {
      LogUtils.d("FileBrowserActivity", "Activity opened from streaming notification");
      String directoryPath = intent.getStringExtra(EXTRA_DIRECTORY_PATH);
      if (directoryPath != null && !directoryPath.isEmpty()) {
        LogUtils.i("FileBrowserActivity", "Navigating to streamed video folder: " + directoryPath);
        fileListViewModel.navigateToPathWithHierarchy(directoryPath);
      }
    }
  }

  /**
   * Normalizes the *internal* directory path coming from a Share handoff intent. The internal path
   * does not contain the share-name prefix and may be {@code null}, empty, "/", or carry
   * leading/trailing slashes (Issue #27).
   *
   * @param directoryPath raw path from the handoff intent
   * @return a path without leading/trailing slashes; empty string for the share root
   */
  static String normalizeInternalPath(String directoryPath) {
    String p = directoryPath == null ? "" : directoryPath;
    if ("/".equals(p)) return "";
    if (p.startsWith("/")) p = p.substring(1);
    if (p.endsWith("/")) p = p.substring(0, p.length() - 1);
    return p;
  }

  /**
   * Builds the upload target path for a Share handoff. Returns the *share-relative* path (without
   * share-name prefix) because downstream upload logic ({@link
   * de.schliweb.sambalite.ui.controllers.FileOperationsController#handleMultipleFileUploads(java.util.List,
   * String)} and {@link de.schliweb.sambalite.transfer.TransferWorker}) treats the supplied target
   * as relative to the already-connected SMB share. Issue #27: previously the share name was
   * prepended, which led to {@code share/share/...} duplication on the server.
   *
   * @param share share name of the active connection (kept for API/test compatibility — currently
   *     unused since the path is share-relative)
   * @param normalizedInternal already normalized internal path (see {@link
   *     #normalizeInternalPath(String)})
   * @return the share-relative target directory path, or {@code null} when neither a share nor a
   *     path is available (signals "use ViewModel's current path")
   */
  static String buildShareUploadTargetPath(String share, String normalizedInternal) {
    String path = normalizedInternal == null ? "" : normalizedInternal;
    if (!path.isEmpty()) {
      return path;
    }
    // Share root: returning "" so handleMultipleFileUploads treats it as "no override" and falls
    // back to the ViewModel's current path (which is also the share root after navigation).
    // We still return null to keep behaviour identical when neither share nor path is set.
    return (share != null && !share.isEmpty()) ? "" : null;
  }

  /** Handles a Share handoff intent to start uploads in this activity (foreground UI). */
  private void checkAndHandleShareUpload() {
    Intent intent = getIntent();
    if (intent.getBooleanExtra(EXTRA_FROM_SHARE_UPLOAD, false)) {
      LogUtils.d("FileBrowserActivity", "Activity opened from Share handoff for upload");

      String directoryPath = intent.getStringExtra(EXTRA_DIRECTORY_PATH);
      java.util.ArrayList<android.net.Uri> uris =
          IntentCompat.getParcelableArrayListExtra(intent, EXTRA_SHARE_URIS, android.net.Uri.class);

      // Normalize: directoryPath here is the *internal* path (without share-name prefix).
      // It may be null, "" or "/" to address the share root.
      String normalizedInternalPath = normalizeInternalPath(directoryPath);

      if (!normalizedInternalPath.isEmpty()) {
        fileListViewModel.navigateToPathWithHierarchy(normalizedInternalPath);
      }

      if (uris != null && !uris.isEmpty()) {
        // Best-effort persist or self-grant read permissions for each URI. Share intents rarely
        // carry persistable grants, and per-file grants are only taken while they fit into
        // Android's per-app budget (see PersistedGrantBudget).
        final int modeFlags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
        final boolean tryPersist =
            de.schliweb.sambalite.transfer.PersistedGrantBudget.fits(this, uris.size());
        int persisted = 0;
        for (android.net.Uri u : uris) {
          try {
            String auth = u.getAuthority();
            // Google Photos provides only temporary grants; do NOT attempt to persist
            if (!tryPersist) {
              // over budget: leave the files on their temporary grants
            } else if (auth == null || !auth.startsWith("com.google.android.apps.photos")) {
              getContentResolver().takePersistableUriPermission(u, modeFlags);
              persisted++;
            } else {
              LogUtils.d(
                  "FileBrowserActivity",
                  "Skipping persistable permission for Google Photos URI: " + u);
            }
          } catch (Exception e) {
            LogUtils.w(
                "FileBrowserActivity",
                "takePersistableUriPermission skipped/failed: " + e.getMessage());
          }
          try {
            grantUriPermission(getPackageName(), u, modeFlags);
          } catch (Exception e) {
            LogUtils.w("FileBrowserActivity", "grantUriPermission failed: " + e.getMessage());
          }
        }
        if (persisted == 0) {
          // Nothing could be kept beyond the process lifetime: the uploads depend on the
          // temporary grants of this activity. ShareReceiverActivity has already told the user
          // in its confirmation dialog to keep the app open.
          LogUtils.w(
              "FileBrowserActivity",
              "No persistable grant for "
                  + uris.size()
                  + " shared files, uploads need the app open");
        }

        // Build the full remote path (share/subdir) for the upload target. Always include the
        // share name so downstream upload logic can resolve the remote location even when the
        // user picked the share root (Issue #27).
        SmbConnection conn = fileListViewModel.getConnection();
        String share = conn != null ? conn.getShare() : null;
        String uploadTargetPath = buildShareUploadTargetPath(share, normalizedInternalPath);
        LogUtils.i(
            "FileBrowserActivity",
            "Starting Share uploads for " + uris.size() + " items to " + uploadTargetPath);
        // Batch uploads via controller to ensure sequential processing and consistent progress
        fileOperationsController.handleMultipleFileUploads(uris, uploadTargetPath);
        // Clear the flag to avoid duplicate starts if onNewIntent/setIntent happens again
        intent.removeExtra(EXTRA_FROM_SHARE_UPLOAD);
        setIntent(intent);
      }
    }
  }

  @Override
  protected void onResume() {
    super.onResume();
    LogUtils.d("FileBrowserActivity", "onResume called");

    // Register for transfer completion broadcasts
    IntentFilter filter = new IntentFilter(TransferWorker.ACTION_TRANSFER_COMPLETED);
    //noinspection InlinedApi – RECEIVER_NOT_EXPORTED is inlined; safe on API 28+ (no-op pre-33)
    registerReceiver(transferCompletedReceiver, filter, Context.RECEIVER_NOT_EXPORTED);

    // Refresh the current directory when resuming
    if (PreferenceUtils.getNeedsRefresh(this)) {
      LogUtils.i("FileBrowserActivity", "Update needed, refreshing current directory");
      PreferenceUtils.setNeedsRefresh(this, false);
      fileListViewModel.refreshCurrentDirectory();
    }
  }

  @Override
  protected void onPause() {
    super.onPause();
    try {
      unregisterReceiver(transferCompletedReceiver);
    } catch (IllegalArgumentException ignored) {
      // Receiver was not registered
    }
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    LogUtils.d(
        "FileBrowserActivity",
        "onNewIntent received: " + (intent != null ? intent.getAction() : "null"));
    if (intent == null) return;
    // Update the stored intent so getIntent() returns the latest one
    setIntent(intent);
    if (accessLocked) {
      // Still waiting for authentication; the connection is loaded from this intent afterwards
      return;
    }

    // If a different connection is requested, reload; otherwise just handle the notification extras
    String newConnId = intent.getStringExtra(EXTRA_CONNECTION_ID);
    String currentConnId = null;
    SmbConnection currentConn = null;
    try {
      currentConn = fileListViewModel != null ? fileListViewModel.getConnection() : null;
      currentConnId = currentConn != null ? currentConn.getId() : null;
    } catch (Throwable ignored) {
    }

    if (newConnId != null && !newConnId.equals(currentConnId)) {
      LogUtils.i(
          "FileBrowserActivity",
          "New intent targets different connection. Reloading connection context.");
      loadConnectionFromIntent();
    } else {
      // Same connection – handle the specific notification scenarios directly
      checkAndHandleSearchNotification();
      checkAndHandleUploadNotification();
      checkAndHandleDownloadNotification();
      checkAndHandleStreamNotification();
      checkAndHandleShareUpload();
    }
  }

  @Override
  public boolean onCreateOptionsMenu(Menu menu) {
    MenuInflater inflater = getMenuInflater();
    inflater.inflate(R.menu.menu_file_browser, menu);
    return true;
  }

  @Override
  public boolean onPrepareOptionsMenu(Menu menu) {
    // Search, sort and new folder do not apply while picking a target folder for shared files
    MenuItem search = menu.findItem(R.id.action_search);
    MenuItem sort = menu.findItem(R.id.action_sort);
    if (search != null) search.setVisible(!folderPickerMode);
    if (sort != null) sort.setVisible(!folderPickerMode);
    return super.onPrepareOptionsMenu(menu);
  }

  @Override
  public boolean onOptionsItemSelected(@NonNull MenuItem item) {
    // Handle toolbar navigation
    if (item.getItemId() == android.R.id.home) {
      LogUtils.d("FileBrowserActivity", "Toolbar back button clicked");
      // If we are in search mode, exit search and return to the search start folder
      if (searchViewModel != null && searchViewModel.isInSearchMode()) {
        // Cancel any in-flight search and return to the starting folder
        searchViewModel.cancelSearch();
        fileListController.setSearchMode(false);
        fileListViewModel.refreshCurrentDirectory();
        resetToolbarAfterSearch();
        return true;
      }
      // Try to navigate up within the folder hierarchy first
      if (fileListController != null && fileListController.navigateUp()) {
        return true; // consumed by navigating up
      }
      // Already at top-level -> finish to return to connections
      confirmFinishIfBusy();
      return true;
    } else if (item.getItemId() == R.id.action_search) {
      dialogController.showSearchDialog();
      return true;
    } else if (item.getItemId() == R.id.action_sort) {
      dialogController.showSortDialog();
      return true;
    } else if (item.getItemId() == R.id.action_transfer_queue) {
      startActivity(TransferQueueActivity.createIntent(this));
      return true;
    }
    return super.onOptionsItemSelected(item);
  }

  /** Builds the full remote path (share-relative) of a folder item. */
  private String buildFullRemotePath(SmbFileItem folder) {
    return fullRemotePath(
        folder.getPath(), fileListViewModel.getCurrentPathInternal(), folder.getName());
  }

  /**
   * Returns the share-relative path of a folder item. The item's own path is used when it has one:
   * search results come from any sub-folder of the current folder, so "current folder + name" would
   * point at a different (usually non-existent) folder.
   */
  static String fullRemotePath(String itemPath, String currentPath, String name) {
    if (itemPath != null && !itemPath.trim().isEmpty()) {
      String normalized = normalizeInternalPath(itemPath.trim().replace('\\', '/'));
      if (!normalized.isEmpty()) {
        return normalized;
      }
    }
    if (currentPath == null || currentPath.isEmpty()) {
      return name;
    }
    String normalized = currentPath.endsWith("/") ? currentPath : currentPath + "/";
    return normalized + name;
  }

  /** Finds the SyncConfig that exactly matches the given folder, or null. */
  SyncConfig findSyncConfigForFolder(SmbFileItem folder) {
    SmbConnection conn = fileListViewModel.getConnection();
    if (conn == null) return null;
    String fullPath = buildFullRemotePath(folder);
    String shareName = conn.getShare();
    for (SyncConfig config : syncManager.getAllSyncConfigs()) {
      if (!conn.getId().equals(config.getConnectionId())) continue;
      String remotePath = config.getRemotePath();
      if (remotePath == null) continue;
      // Normalize: remove trailing slash and replace backslashes
      String normalizedRemote = remotePath.replace('\\', '/').trim();
      if (normalizedRemote.endsWith("/"))
        normalizedRemote = normalizedRemote.substring(0, normalizedRemote.length() - 1);
      // Strip share name prefix if present (legacy configs may include it)
      if (shareName != null
          && !shareName.isEmpty()
          && normalizedRemote.startsWith(shareName + "/")) {
        normalizedRemote = normalizedRemote.substring(shareName.length() + 1);
      }
      if (normalizedRemote.equals(fullPath)) {
        return config;
      }
    }
    return null;
  }

  /**
   * Handles setting up sync for a folder from the context menu. Checks for collisions (parent or
   * child already synced) before showing the setup dialog.
   */
  void handleFolderSyncSetup(SmbFileItem folder) {
    SmbConnection conn = fileListViewModel.getConnection();
    if (conn == null) return;

    String fullPath = buildFullRemotePath(folder);
    String fullPathWithSlash = fullPath + "/";

    String shareName = conn.getShare();
    for (SyncConfig config : syncManager.getAllSyncConfigs()) {
      // Paused syncs count too: they can be resumed and would then overlap
      if (!conn.getId().equals(config.getConnectionId())) continue;
      String remotePath = config.getRemotePath();
      if (remotePath == null) continue;
      // Normalize: replace backslashes, strip share name prefix (legacy configs)
      String normalizedRemote = remotePath.replace('\\', '/').trim();
      if (normalizedRemote.endsWith("/"))
        normalizedRemote = normalizedRemote.substring(0, normalizedRemote.length() - 1);
      if (shareName != null
          && !shareName.isEmpty()
          && normalizedRemote.startsWith(shareName + "/")) {
        normalizedRemote = normalizedRemote.substring(shareName.length() + 1);
      }
      normalizedRemote = normalizedRemote + "/";
      String normalizedFull = fullPathWithSlash;

      // Check exact match
      if (normalizedRemote.equals(normalizedFull)) {
        progressController.showError(getString(R.string.sync_folder_already_synced), null);
        return;
      }
      // Check if a parent folder is already synced (remotePath is prefix of fullPath)
      if (normalizedFull.startsWith(normalizedRemote)) {
        progressController.showError(getString(R.string.sync_parent_folder_synced), null);
        return;
      }
      // Check if a child folder is already synced (fullPath is prefix of remotePath)
      if (normalizedRemote.startsWith(normalizedFull)) {
        progressController.showError(getString(R.string.sync_child_folder_synced), null);
        return;
      }
    }

    // No collision — show the sync setup dialog with the folder's full path
    dialogController.showSyncSetupDialog(fullPath);
  }

  /**
   * Handles editing sync for a folder via the context menu. Remembers the config being edited and
   * opens the setup dialog pre-filled with its values; Save changes that config in place.
   */
  void handleFolderSyncEdit(SmbFileItem folder) {
    SyncConfig config = findSyncConfigForFolder(folder);
    if (config == null) return;

    // Store the config ID so we can remove it only when the user confirms
    uiState.setEditingSyncConfigId(config.getId());

    // Show edit dialog with pre-filled values
    dialogController.showSyncEditDialog(config);
  }

  /** Handles triggering an immediate sync for a folder via the context menu. */
  void handleSyncNow(SmbFileItem folder) {
    LogUtils.d("FileBrowserActivity", "Sync now requested for folder: " + folder.getName());
    SyncConfig config = findSyncConfigForFolder(folder);
    if (config != null) {
      syncManager.triggerImmediateSync(config.getId());
      progressController.showInfo(getString(R.string.sync_running));
    } else {
      LogUtils.w("FileBrowserActivity", "No sync config found for folder: " + folder.getName());
      progressController.showError(getString(R.string.sync_config_removed), null);
    }
  }

  /** Handles stopping a running sync of a folder via the context menu (#41). */
  void handleStopSync(SmbFileItem folder) {
    SyncConfig config = findSyncConfigForFolder(folder);
    if (config == null) {
      return;
    }
    boolean periodicRun = syncRunState.isRunningInPeriodicRun(config);
    new Thread(() -> syncManager.stopSync(config.getId(), periodicRun), "StopSync").start();
    progressController.showInfo(getString(R.string.sync_stopped));
  }

  /** Handles removing sync from a folder via the context menu. */
  void handleFolderSyncRemove(SmbFileItem folder) {
    SyncConfig config = findSyncConfigForFolder(folder);
    if (config != null) {
      syncManager.removeSyncConfig(config.getId());
      progressController.showSuccess(getString(R.string.sync_config_removed));
      String currentPath = fileListViewModel.getCurrentPathInternal();
      if (currentPath != null) {
        updateSyncDirections(currentPath);
      }
    }
  }

  /** Types of local folder collisions that can occur when setting up sync. */
  enum LocalFolderCollisionType {
    EXACT_MATCH,
    PARENT_SYNCED,
    CHILD_SYNCED
  }

  /**
   * Checks whether the given local folder URI collides with any existing sync config.
   *
   * @param folderUriStr the URI string of the folder to check
   * @param existingConfigs the list of existing sync configurations
   * @param editingConfigId the ID of the config being edited (to exclude from check), or null
   * @return the type of collision found, or null if no collision
   */
  static LocalFolderCollisionType checkLocalFolderCollision(
      String folderUriStr, java.util.List<SyncConfig> existingConfigs, String editingConfigId) {
    for (SyncConfig config : existingConfigs) {
      // Paused syncs count too: they can be resumed and would then overlap
      if (editingConfigId != null && editingConfigId.equals(config.getId())) continue;
      String existingUri = config.getLocalFolderUri();
      if (existingUri == null) continue;

      if (folderUriStr.equals(existingUri)) {
        return LocalFolderCollisionType.EXACT_MATCH;
      }
      if (isPathPrefixOf(existingUri, folderUriStr)) {
        return LocalFolderCollisionType.PARENT_SYNCED;
      }
      if (isPathPrefixOf(folderUriStr, existingUri)) {
        return LocalFolderCollisionType.CHILD_SYNCED;
      }
    }
    return null;
  }

  /**
   * Checks if candidateUri starts with prefixUri as a proper path prefix, handling both "/" and
   * "%2F" (encoded) path separators in Android content URIs.
   */
  static boolean isPathPrefixOf(String prefixUri, String candidateUri) {
    // Direct check with "/"
    String prefixWithSlash = prefixUri.endsWith("/") ? prefixUri : prefixUri + "/";
    if (candidateUri.startsWith(prefixWithSlash)) {
      return true;
    }
    // Check with encoded separator "%2F"
    String prefixWithEncoded =
        prefixUri.endsWith("%2F") || prefixUri.endsWith("%2f") ? prefixUri : prefixUri + "%2F";
    return candidateUri.startsWith(prefixWithEncoded)
        || candidateUri
            .toLowerCase(Locale.ROOT)
            .startsWith(prefixWithEncoded.toLowerCase(Locale.ROOT));
  }

  /**
   * Upper limit of folder syncs (#40). The syncs of one run are processed one after the other in a
   * foreground worker, and a run that is stopped continues with the remaining syncs on the next
   * run, so the limit only keeps the list manageable.
   */
  private static final int MAX_SYNC_CONFIGS = 25;

  private static final String ASK_UPLOAD_FILE = "upload_file";
  private static final String ASK_UPLOAD_FILES = "upload_files";
  private static final String ASK_UPLOAD_FOLDER = "upload_folder";
  private static final String ASK_SYNC_SETUP = "sync_setup";

  /** Continues what waited for the answer about the location in photos (#55). */
  private void onMediaLocationAnswered(@NonNull String action, @NonNull Bundle args) {
    switch (action) {
      case ASK_UPLOAD_FILE:
        Uri file = BundleCompat.getParcelable(args, "uri", Uri.class);
        if (file != null) fileOperationsController.handleFileUpload(file);
        break;
      case ASK_UPLOAD_FILES:
        java.util.ArrayList<Uri> files =
            BundleCompat.getParcelableArrayList(args, "uris", Uri.class);
        if (files != null) fileOperationsController.handleMultipleFileUploads(files);
        break;
      case ASK_UPLOAD_FOLDER:
        Uri folder = BundleCompat.getParcelable(args, "uri", Uri.class);
        if (folder != null) fileOperationsController.handleFolderContentsUpload(folder);
        break;
      case ASK_SYNC_SETUP:
        // The setup of the dialog, kept with the question: a new instance of this activity (a
        // rotated screen) has lost it in uiState.
        uiState.setSyncFolderUri(BundleCompat.getParcelable(args, "folderUri", Uri.class));
        uiState.setSyncFolderDisplayName(args.getString("folderName"));
        uiState.setEditingSyncConfigId(args.getString("editingId"));
        saveSyncSetupAndClose(
            SyncDirection.valueOf(args.getString("direction")),
            args.getInt("interval"),
            args.getString("remotePath"),
            args.getBoolean("wifiOnly"),
            args.getBoolean("mirror"),
            args.getBoolean("mirrorUseTrash"));
        break;
      default:
        LogUtils.w("FileBrowserActivity", "Unknown media location action: " + action);
    }
  }

  /** Handles the sync setup confirmation from the dialog. */
  void handleSyncSetupConfirmed(
      SyncDirection direction,
      int intervalMinutes,
      String remotePath,
      boolean wifiOnly,
      boolean mirror,
      boolean mirrorUseTrash) {
    // A sync that uploads runs in the background, where Android cannot ask for the location in
    // photos: ask before it is saved and its first run starts (#55)
    if (MediaLocationPrompt.uploads(direction) && MediaLocationPrompt.isToBeAsked(this)) {
      Bundle args = new Bundle();
      args.putParcelable("folderUri", uiState.getSyncFolderUri());
      args.putString("folderName", uiState.getSyncFolderDisplayName());
      args.putString("editingId", uiState.getEditingSyncConfigId());
      args.putString("direction", direction.name());
      args.putInt("interval", intervalMinutes);
      args.putString("remotePath", remotePath);
      args.putBoolean("wifiOnly", wifiOnly);
      args.putBoolean("mirror", mirror);
      args.putBoolean("mirrorUseTrash", mirrorUseTrash);
      mediaLocationPrompt.askOnce(ASK_SYNC_SETUP, args);
      return;
    }
    saveSyncSetupAndClose(direction, intervalMinutes, remotePath, wifiOnly, mirror, mirrorUseTrash);
  }

  private void saveSyncSetupAndClose(
      SyncDirection direction,
      int intervalMinutes,
      String remotePath,
      boolean wifiOnly,
      boolean mirror,
      boolean mirrorUseTrash) {
    try {
      saveSyncSetup(direction, intervalMinutes, remotePath, wifiOnly, mirror, mirrorUseTrash);
    } finally {
      // The dialog is closed either way. Without this, a rejected edit (e.g. local folder already
      // synced) left its config id behind and the next "Set Up Sync" replaced that config.
      uiState.clearSyncSetup();
    }
  }

  private void saveSyncSetup(
      SyncDirection direction,
      int intervalMinutes,
      String remotePath,
      boolean wifiOnly,
      boolean mirror,
      boolean mirrorUseTrash) {
    Uri folderUri = uiState.getSyncFolderUri();
    if (folderUri == null) {
      progressController.showError(getString(R.string.sync_select_folder_first), null);
      return;
    }

    // Check max sync configs limit (only for new configs, not edits)
    if (uiState.getEditingSyncConfigId() == null
        && syncManager.getAllSyncConfigs().size() >= MAX_SYNC_CONFIGS) {
      progressController.showError(
          getString(R.string.sync_max_configs_reached, MAX_SYNC_CONFIGS), null);
      return;
    }

    SmbConnection connection = fileListViewModel.getConnection();
    if (connection == null) {
      LogUtils.e("FileBrowserActivity", "No connection available for sync setup");
      progressController.showError(getString(R.string.connection_not_found), null);
      return;
    }

    // Check for local folder collisions (parent/child already synced)
    String editingConfigId = uiState.getEditingSyncConfigId();
    LocalFolderCollisionType collision =
        checkLocalFolderCollision(
            folderUri.toString(), syncManager.getAllSyncConfigs(), editingConfigId);
    if (collision != null) {
      switch (collision) {
        case EXACT_MATCH:
          progressController.showError(getString(R.string.sync_local_folder_already_synced), null);
          return;
        case PARENT_SYNCED:
          progressController.showError(getString(R.string.sync_local_parent_folder_synced), null);
          return;
        case CHILD_SYNCED:
          progressController.showError(getString(R.string.sync_local_child_folder_synced), null);
          return;
      }
    }

    String displayName =
        uiState.getSyncFolderDisplayName() != null
            ? uiState.getSyncFolderDisplayName()
            : folderUri.getLastPathSegment();

    // Editing changes the existing config in place, so it keeps its id, its last sync time and
    // (with the same local folder) its tracked sync state, which mirror mode relies on.
    if (editingConfigId != null) {
      SyncConfig existing = null;
      for (SyncConfig config : syncManager.getAllSyncConfigs()) {
        if (editingConfigId.equals(config.getId())) {
          existing = config;
          break;
        }
      }
      if (existing != null) {
        syncManager.editSyncConfig(
            existing,
            folderUri,
            displayName,
            direction,
            intervalMinutes,
            wifiOnly,
            mirror,
            mirrorUseTrash);
        progressController.showSuccess(getString(R.string.sync_config_updated));
        String currentPath = fileListViewModel.getCurrentPathInternal();
        if (currentPath != null) {
          updateSyncDirections(currentPath);
        }
        return;
      }
    }

    syncManager.addSyncConfig(
        connection.getId(),
        folderUri,
        remotePath,
        displayName,
        direction,
        intervalMinutes,
        wifiOnly,
        mirror,
        mirrorUseTrash);

    progressController.showSuccess(getString(R.string.sync_config_saved));

    // Refresh sync direction markers
    String currentPath = fileListViewModel.getCurrentPathInternal();
    if (currentPath != null) {
      updateSyncDirections(currentPath);
    }
  }

  /** Handles the folder selection result for sync. */
  void handleSyncFolderSelected(Uri uri) {
    LogUtils.d("FileBrowserActivity", "Sync folder selected: " + uri);
    // Check the folder right away, while the dialog is open: the check in saveSyncSetup comes
    // after the dialog is gone, and all other settings would be lost with it (#50). The
    // previous folder stays selected.
    LocalFolderCollisionType collision =
        checkLocalFolderCollision(
            uri.toString(), syncManager.getAllSyncConfigs(), uiState.getEditingSyncConfigId());
    if (collision != null) {
      int message;
      switch (collision) {
        case PARENT_SYNCED:
          message = R.string.sync_local_parent_folder_synced;
          break;
        case CHILD_SYNCED:
          message = R.string.sync_local_child_folder_synced;
          break;
        default:
          message = R.string.sync_local_folder_already_synced;
          break;
      }
      new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
          .setMessage(message)
          .setPositiveButton(android.R.string.ok, null)
          .show();
      return;
    }
    uiState.setSyncFolderUri(uri);

    // Get display name from DocumentFile
    androidx.documentfile.provider.DocumentFile docFile =
        androidx.documentfile.provider.DocumentFile.fromTreeUri(this, uri);
    String displayName = docFile != null ? docFile.getName() : uri.getLastPathSegment();
    uiState.setSyncFolderDisplayName(displayName);

    // Update the folder display in the dialog if it's still showing
    android.widget.TextView folderDisplay = uiState.getSyncFolderDisplay();
    if (folderDisplay != null) {
      folderDisplay.setText(displayName);
    }
  }

  /**
   * Checks whether a file transfer (upload/download) is active and, if so, shows a confirmation
   * dialog before finishing the activity. If no transfer is active, finishes immediately.
   */
  void confirmFinishIfBusy() {
    Boolean active = fileOperationsViewModel.isAnyOperationActive().getValue();
    if (Boolean.TRUE.equals(active)) {
      new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
          .setTitle(R.string.leave_confirm_title)
          .setMessage(R.string.leave_confirm_message)
          .setPositiveButton(R.string.leave_confirm_positive, (dialog, which) -> finish())
          .setNegativeButton(R.string.cancel, null)
          .show();
    } else {
      finish();
    }
  }

  @Override
  public boolean dispatchTouchEvent(MotionEvent event) {
    // Delegate to InputController
    inputController.handleTouchEvent(event);
    return super.dispatchTouchEvent(event);
  }

  @Override
  protected void onStart() {
    super.onStart();
    if (backgroundSmbManager != null) {
      backgroundSmbManager.onActivityStarted();
    }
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
    summaryHandler.removeCallbacks(showTransferSummaryRunnable);
    super.onDestroy();
    LogUtils.d("FileBrowserActivity", "onDestroy called");

    if (pendingStreamRequestId != -1 && mediaStreamManager != null) {
      long requestId = pendingStreamRequestId;
      pendingStreamRequestId = -1;
      mediaStreamManager.cancelRequest(requestId);
    }

    fileOperationsController.removeListener(this);

    // Clear View references in singleton UIState to prevent memory leaks
    uiState.setSyncFolderDisplay(null);

    // Immer schließen, sonst WindowLeaked bei Rotation
    progressController.closeAllDialogs();

    if (thumbnailManager != null) {
      thumbnailManager.shutdown();
    }

    fileListController.shutdown();

    boolean shouldCancelOps = isFinishing() && !isChangingConfigurations();
    if (shouldCancelOps) {
      LogUtils.d("FileBrowserActivity", "Activity finishing – requesting operation cancellations");
      fileOperationsViewModel.cancelUpload();
      fileOperationsViewModel.cancelDownload();
      searchViewModel.cancelSearch();
    } else {
      LogUtils.d("FileBrowserActivity", "Activity not finishing – keeping operations running");
    }
  }

  // DialogController.FileOpenCallback implementation
  @Override
  public void onOpenRequested(@NonNull SmbFileItem file) {
    LogUtils.d("FileBrowserActivity", "Open requested for: " + file.getName());
    openFileFromServer(file);
  }

  @Override
  public void onStreamRequested(@NonNull SmbFileItem file) {
    LogUtils.d("FileBrowserActivity", "Stream requested for: " + file.getName());
    SmbConnection connection = fileListViewModel != null ? fileListViewModel.getConnection() : null;
    if (connection == null) {
      progressController.showError(file.getName(), getString(R.string.invalid_file_or_connection));
      return;
    }
    progressController.showDetailedProgressDialog(
        getString(R.string.preparing_stream, file.getName()),
        getString(R.string.preparing_ellipsis));
    progressController.setDetailedProgressDialogCancelAction(
        () -> {
          if (pendingStreamRequestId != -1) {
            long requestId = pendingStreamRequestId;
            pendingStreamRequestId = -1;
            mediaStreamManager.cancelRequest(requestId);
          }
        });
    pendingStreamRequestId =
        mediaStreamManager.startStream(
            connection,
            file,
            new MediaStreamManager.StartCallback() {
              @Override
              public void onReady(@NonNull MediaStreamManager.StreamInfo info) {
                if (isFinishing() || isDestroyed()) return;
                pendingStreamRequestId = -1;
                progressController.hideDetailedProgressDialog();
                launchStreamPlayer(info, file);
              }

              @Override
              public void onError(@NonNull String message) {
                if (isFinishing() || isDestroyed()) return;
                pendingStreamRequestId = -1;
                progressController.hideDetailedProgressDialog();
                progressController.showError(file.getName(), message);
              }
            });
  }

  /** Hands the prepared loopback stream URL to an external player. */
  void launchStreamPlayer(@NonNull MediaStreamManager.StreamInfo info, @NonNull SmbFileItem file) {
    Intent viewIntent = new Intent(Intent.ACTION_VIEW);
    viewIntent.setDataAndType(Uri.parse(info.getUrl()), info.getMimeType());
    java.util.List<android.content.pm.ResolveInfo> candidates =
        getPackageManager()
            .queryIntentActivities(
                viewIntent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
    if (candidates == null || candidates.isEmpty()) {
      mediaStreamManager.stopActiveSession();
      progressController.showError(file.getName(), getString(R.string.no_app_to_stream_file));
      return;
    }
    try {
      startActivity(Intent.createChooser(viewIntent, getString(R.string.open_stream_with)));
    } catch (android.content.ActivityNotFoundException | SecurityException e) {
      LogUtils.w("FileBrowserActivity", "Could not open streaming player: " + e.getMessage());
      mediaStreamManager.stopActiveSession();
      progressController.showError(file.getName(), getString(R.string.no_app_to_stream_file));
    }
  }

  /** Downloads a file to the local cache and opens it with an appropriate external app. */
  private void openFileFromServer(@NonNull SmbFileItem file) {
    progressController.showDetailedProgressDialog(
        String.format(getString(R.string.opening_file), file.getName()),
        getString(R.string.preparing_ellipsis));
    progressController.setDetailedProgressDialogCancelAction(
        () -> fileOperationsViewModel.cancelDownload());

    fileOperationsViewModel.downloadToCache(
        file,
        localFile -> {
          progressController.hideDetailedProgressDialog();
          // Update thumbnail from the downloaded file
          if (thumbnailManager != null) {
            thumbnailManager.updateThumbnailFromLocalFile(
                file.getPath(),
                file.getSize(),
                file.getLastModified() != null ? file.getLastModified().getTime() : 0L,
                localFile,
                () -> fileListController.refreshFileItem(file.getPath()));
          }
          if (!de.schliweb.sambalite.util.FileOpener.openFile(this, localFile)) {
            progressController.showError(file.getName(), getString(R.string.no_app_to_open_file));
          }
        },
        error -> {
          progressController.hideDetailedProgressDialog();
          progressController.showError(file.getName(), error);
        });
  }

  // FileListController.FileOptionsCallback implementation
  @Override
  public void onFileOptionsClick(@NonNull SmbFileItem file) {
    LogUtils.d("FileBrowserActivity", "File options clicked: " + file.getName());
    dialogController.showFileOptionsDialog(file);
  }

  @Override
  public void onMultiSelectOptionsClick(@NonNull List<SmbFileItem> selectedItems) {
    LogUtils.d(
        "FileBrowserActivity", "Multi-select options clicked: " + selectedItems.size() + " items");
    dialogController.showMultiSelectOptionsDialog(selectedItems);
  }

  // DialogController.MultiSelectCallback implementation
  @Override
  public void onMultiDownloadRequested(@NonNull List<SmbFileItem> files) {
    LogUtils.d("FileBrowserActivity", "Multi-download requested for " + files.size() + " items");
    fileOperationsController.handleMultipleFileDownloads(files);
    fileListController.clearSelection();
  }

  @Override
  public void onMultiDeleteRequested(@NonNull List<SmbFileItem> files) {
    LogUtils.d("FileBrowserActivity", "Multi-delete requested for " + files.size() + " items");
    fileOperationsController.handleMultipleFileDelete(files);
    fileListController.clearSelection();
  }

  // FileListController.FileStatisticsCallback implementation
  @Override
  public void onListingPending() {
    // The previous folder's count would be wrong for the folder that is still loading
    folderItemCount = -1;
    showFolderSubtitle();
  }

  @Override
  public void onFileStatisticsUpdated(@NonNull java.util.List<SmbFileItem> files) {
    if (searchViewModel != null && searchViewModel.isInSearchMode()) {
      return; // the search observers own the subtitle while results are shown
    }
    folderItemCount = files.size();
    showFolderSubtitle();
  }

  // FileOperationsController.FileOperationListener implementation
  @Override
  public void onFileOperationStarted(@NonNull String operationType, @NonNull SmbFileItem file) {
    LogUtils.d(
        "FileBrowserActivity",
        "File operation started: "
            + operationType
            + " on "
            + (file != null ? file.getName() : "null"));
    // If a multi-select operation is starting, immediately reset selection UI for clearer UX
    try {
      if (fileListController != null && fileListController.isSelectionMode()) {
        fileListController.clearSelection();
        fileListController.enableSelectionMode(false);
      }
      showFolderSubtitle();
      invalidateOptionsMenu();
    } catch (Throwable t) {
      LogUtils.w(
          "FileBrowserActivity",
          "Failed to reset selection UI on operation start: " + t.getMessage());
    }
  }

  @Override
  public void onFileOperationCompleted(
      @NonNull String operationType,
      @NonNull SmbFileItem file,
      boolean success,
      @NonNull String message) {
    LogUtils.d(
        "FileBrowserActivity",
        "File operation completed: "
            + operationType
            + " on "
            + (file != null ? file.getName() : "null")
            + ", success: "
            + success
            + ", message: "
            + message);
    // UX polish: always reset selection UI and subtitle after any operation completes
    try {
      if (fileListController != null && fileListController.isSelectionMode()) {
        fileListController.clearSelection();
        fileListController.enableSelectionMode(false);
      }
      showFolderSubtitle();
      invalidateOptionsMenu();
    } catch (Throwable t) {
      LogUtils.w(
          "FileBrowserActivity", "Failed to reset selection UI after operation: " + t.getMessage());
    }
  }

  @Override
  public void onFileOperationProgress(
      @NonNull String operationType,
      @NonNull SmbFileItem file,
      int progress,
      @NonNull String message) {
    LogUtils.d(
        "FileBrowserActivity",
        "File operation progress: "
            + operationType
            + " on "
            + (file != null ? file.getName() : "null")
            + ", progress: "
            + progress
            + "%, message: "
            + message);
  }

  // Adjust placement of multi-select FABs when regular FABs are hidden so they sit closer to the
  // bottom
  private void adjustMultiSelectFabPlacement() {
    try {
      if (fabMultiOptions == null || fabSelectAll == null || fabClearSelection == null) return;
      // Compact layout: stack with 64dp gaps starting at 32dp from bottom
      // Order top to bottom: Select All → Unselect → Action
      int base = dpToPx(32);
      int gap = dpToPx(64);
      setFabBottomMargin(fabMultiOptions, base);
      setFabBottomMargin(fabClearSelection, base + gap);
      setFabBottomMargin(fabSelectAll, base + gap + gap);
    } catch (Throwable ignored) {
      // best-effort adjustment only
    }
  }

  private void setFabBottomMargin(View v, int bottomMarginPx) {
    if (v == null) return;
    android.view.ViewGroup.LayoutParams lp = v.getLayoutParams();
    if (lp instanceof android.view.ViewGroup.MarginLayoutParams mlp) {
      if (mlp.bottomMargin != bottomMarginPx) {
        mlp.bottomMargin = bottomMarginPx;
        v.setLayoutParams(mlp);
      }
    }
  }

  private int dpToPx(int dp) {
    float density = getResources().getDisplayMetrics().density;
    return Math.round(dp * density);
  }
}
