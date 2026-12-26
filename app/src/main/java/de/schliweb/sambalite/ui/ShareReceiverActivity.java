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

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.SambaLiteApp;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.repository.ConnectionRepository;
import de.schliweb.sambalite.di.AppComponent;
import de.schliweb.sambalite.ui.controllers.DialogController;
import de.schliweb.sambalite.ui.controllers.FileBrowserUIState;
import de.schliweb.sambalite.ui.dialogs.DialogHelper;
import de.schliweb.sambalite.ui.utils.PreferenceUtils;
import de.schliweb.sambalite.util.LogUtils;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import javax.inject.Inject;

public class ShareReceiverActivity extends AppCompatActivity {
  private static final String TAG = "ShareReceiverActivity";

  @Inject ConnectionRepository connectionRepository;

  @Inject ViewModelProvider.Factory viewModelFactory;

  @Inject FileBrowserUIState uiState;

  private ShareReceiverViewModel viewModel;

  private final List<Uri> shareUris = new ArrayList<>();
  private String targetSmbFolder;

  private DialogController dialogController;

  private boolean folderChangeInProgress = false;

  /** Set when the folder picker was left with "Select this folder" instead of Back. */
  private boolean folderPicked = false;

  /** The share target before the folder picker was opened, restored when it is left with Back. */
  @Nullable private String targetIdBeforePicker;

  @Nullable private String targetFolderBeforePicker;

  private final androidx.activity.result.ActivityResultLauncher<Intent> folderPicker =
      registerForActivityResult(
          new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
          result -> folderPicked = result.getResultCode() == RESULT_OK);

  /** Text file created in the cache for shared text; deleted unless handed on to the upload. */
  @Nullable private File sharedTextFile;

  private boolean handedOff = false;

  /** Asks once for the location in uploaded photos (#55). */
  private final MediaLocationPrompt mediaLocationPrompt =
      new MediaLocationPrompt(
          this, (action, args) -> showShareConfirmation(args.getString("folder")));

  @Override
  protected void onCreate(@Nullable Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);

    // Lightweight transparent content to host confirmation dialogs if needed
    setContentView(R.layout.activity_transparent);

    // Inject dependencies
    AppComponent appComponent = ((SambaLiteApp) getApplication()).getAppComponent();
    appComponent.inject(this);

    viewModel = new ViewModelProvider(this, viewModelFactory).get(ShareReceiverViewModel.class);

    dialogController = new DialogController(this, viewModel, uiState);

    // Handle the incoming intent immediately
    handleIntent(getIntent());
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    handleIntent(intent);
  }

  private void handleIntent(Intent intent) {
    LogUtils.d(TAG, "Received intent: " + intent.getAction());

    if (Intent.ACTION_SEND.equals(intent.getAction())
        || Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
      shareUris.clear();
      deleteSharedTextFile();

      if (Intent.ACTION_SEND.equals(intent.getAction())) {
        Uri uri = getParcelableExtraCompat(intent, Intent.EXTRA_STREAM);
        if (uri != null) addIfShareable(uri);
      } else {
        ArrayList<Uri> uris = getParcelableArrayListExtraCompat(intent, Intent.EXTRA_STREAM);
        if (uris != null) {
          for (Uri uri : uris) {
            if (uri != null) addIfShareable(uri);
          }
        }
      }

      // If no stream URI, check for shared text (e.g. from Notes, Chrome)
      if (shareUris.isEmpty() && Intent.ACTION_SEND.equals(intent.getAction())) {
        String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
        if (sharedText != null && !sharedText.isEmpty()) {
          Uri textUri = createTempTextFile(sharedText, intent.getStringExtra(Intent.EXTRA_SUBJECT));
          if (textUri != null) {
            shareUris.add(textUri);
          }
        }
      }

      if (shareUris.isEmpty()) {
        finish();
        return;
      }

      String connectionId = PreferenceUtils.getCurrentSmbConnectionId(this);
      String currentFolder = PreferenceUtils.getCurrentSmbFolder(this);
      LogUtils.d(
          TAG,
          "Retrieved saved context from preferences: connectionId="
              + connectionId
              + ", folder='"
              + currentFolder
              + "'");

      showShareDialogOrAskForTarget();
    }
  }

  private void addIfShareable(@NonNull Uri uri) {
    if (isShareableUri(uri, getPackageName())) {
      shareUris.add(uri);
    } else {
      LogUtils.w(TAG, "Ignoring shared item that is not another app's content: " + uri.getScheme());
    }
  }

  /**
   * Whether a URI that another app shared may be uploaded: only {@code content://} URIs of other
   * apps' providers. This activity is exported, so any app can send it an intent. A {@code file://}
   * path would be read with SambaLite's own rights, and a URI of SambaLite's own providers points
   * at its own files; either way a hostile app could have SambaLite's private data uploaded.
   */
  static boolean isShareableUri(@NonNull Uri uri, @NonNull String ownPackage) {
    if (!android.content.ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) return false;
    String authority = uri.getAuthority();
    if (authority == null || authority.isEmpty()) return false;
    // Drop a "user@" prefix as the system does before resolving the provider
    authority = authority.substring(authority.lastIndexOf('@') + 1);
    return !authority.equals(ownPackage) && !authority.startsWith(ownPackage + ".");
  }

  /**
   * Shows the confirmation dialog for the stored target, or asks for a target when there is none or
   * when its connection was deleted meanwhile (the upload would otherwise be dropped silently).
   */
  private void showShareDialogOrAskForTarget() {
    String connectionId = PreferenceUtils.getCurrentSmbConnectionId(this);
    if (findConnection(connectionId) == null) {
      LogUtils.d(TAG, "No usable target connection: " + connectionId);
      showNeedsTargetFolderDialog();
    } else {
      showShareDialog(buildDisplayFolder(connectionId, PreferenceUtils.getCurrentSmbFolder(this)));
    }
  }

  private void showNeedsTargetFolderDialog() {
    List<SmbConnection> connections =
        connectionRepository != null ? connectionRepository.getAllConnections() : null;
    if (connections == null || connections.isEmpty()) {
      // Nothing to browse yet: offer to open the app to add a connection
      dialogController.showNeedsTargetFolderDialog();
      return;
    }
    // Let the user pick a folder right away and keep the shared items
    DialogHelper.showNeedsTargetFolderDialog(
        this, this::showConnectionSelectionForFolderChange, this::finish);
  }

  @Nullable
  private SmbConnection findConnection(@Nullable String connectionId) {
    if (connectionId == null || connectionId.isEmpty() || connectionRepository == null) {
      return null;
    }
    List<SmbConnection> all = connectionRepository.getAllConnections();
    if (all != null) {
      for (SmbConnection c : all) {
        if (connectionId.equals(c.getId())) {
          return c;
        }
      }
    }
    return null;
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (folderChangeInProgress) {
      folderChangeInProgress = false;
      String connectionId = PreferenceUtils.getCurrentSmbConnectionId(this);
      String newFolder = PreferenceUtils.getCurrentSmbFolder(this);
      LogUtils.d(
          TAG,
          "Returned from folder selection, connectionId="
              + connectionId
              + ", folder='"
              + newFolder
              + "'");
      if (!folderPicked) {
        // Left with Back: the folders passed on the way out are not the chosen target
        restoreTargetBeforePicker();
      }
      if (shareUris.isEmpty()) {
        finish();
      } else {
        showShareDialogOrAskForTarget();
      }
    }
  }

  private void restoreTargetBeforePicker() {
    if (targetIdBeforePicker != null) {
      PreferenceUtils.setCurrentSmbContext(
          this,
          targetIdBeforePicker,
          targetFolderBeforePicker == null ? "" : targetFolderBeforePicker);
    } else {
      PreferenceUtils.clearCurrentSmbContext(this);
    }
  }

  /**
   * Builds a human-readable folder label of the form "share/sub/path" for the confirmation dialog.
   * The internal path persisted in preferences does not include the share name, so we resolve the
   * share name from the connection id.
   */
  private String buildDisplayFolder(String connectionId, String internalPath) {
    SmbConnection conn = findConnection(connectionId);
    String share = (conn != null && conn.getShare() != null) ? conn.getShare() : "";
    String path = internalPath == null ? "" : internalPath;
    if (path.startsWith("/")) path = path.substring(1);
    if (path.isEmpty()) return share;
    return share.isEmpty() ? path : share + "/" + path;
  }

  private void showShareDialog(String currentFolder) {
    // Ask for the location in photos first, before the upload is confirmed: leaving the app during
    // the question then loses no confirmed upload (#55)
    if (!MediaLocationPrompt.isToBeAsked(this)
        || !MediaLocationPrompt.anyPhotoOrVideo(this, shareUris)) {
      // nothing whose location Android would remove: the one question is kept for that
      showShareConfirmation(currentFolder);
      return;
    }
    Bundle args = new Bundle();
    args.putString("folder", currentFolder);
    mediaLocationPrompt.askOnce("share", args);
  }

  private void showShareConfirmation(String currentFolder) {
    LogUtils.d(TAG, "Confirming share upload for folder: " + currentFolder);
    dialogController.showShareUploadConfirmationDialog(
        shareUris.size(),
        currentFolder,
        temporaryAccessHint(),
        this::uploadShared,
        () -> {
          // Show connection selection dialog, then open FileBrowserActivity for folder browsing
          showConnectionSelectionForFolderChange();
        },
        this::finish);
  }

  /** Hands the shared files on to the upload; tells the user when that is not possible. */
  private void uploadShared() {
    try {
      startUploadsViaFileBrowser();
    } catch (IOException | SecurityException e) {
      // SecurityException: the sharing app did not grant read access to its files, so they
      // cannot be handed on to the upload either
      LogUtils.e(TAG, "Error starting uploads: " + e.getMessage());
      String message =
          e instanceof SecurityException
              ? getString(R.string.share_no_read_access)
              : String.valueOf(e.getMessage());
      // Finish only after the message was read: finishing right away closed it unseen
      new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
          .setTitle(R.string.upload_failed)
          .setMessage(message)
          .setPositiveButton(android.R.string.ok, null)
          .setOnDismissListener(d -> finish())
          .show();
    }
  }

  /**
   * The hint for the confirmation dialog when the shared files cannot be kept accessible beyond
   * this process: share intents practically never carry persistable grants, so the queued uploads
   * depend on the temporary grants and the user should keep the app open. {@code null} when the
   * sharing app did grant persistable access or when only a cached text file is uploaded.
   */
  @Nullable
  private String temporaryAccessHint() {
    boolean persistable =
        (getIntent().getFlags() & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0;
    boolean anyContentUri = false;
    for (Uri u : shareUris) {
      if ("content".equals(u.getScheme())) {
        anyContentUri = true;
        break;
      }
    }
    if (!anyContentUri || persistable) {
      return null;
    }
    return getString(R.string.upload_share_temporary_access_warning);
  }

  private void showConnectionSelectionForFolderChange() {
    List<SmbConnection> connections = new java.util.ArrayList<>();
    List<SmbConnection> all = connectionRepository.getAllConnections();
    if (all != null) {
      for (SmbConnection connection : all) {
        // An imported connection without credentials or share cannot be browsed yet (#48)
        if (!connection.isIncomplete()) connections.add(connection);
      }
    }
    if (connections.isEmpty()) {
      dialogController.showNeedsTargetFolderDialog();
      return;
    }
    if (connections.size() == 1) {
      // Only one connection, go directly to file browser
      openFileBrowserForFolderChange(connections.get(0));
      return;
    }
    // Show connection picker with custom layout
    android.view.View dialogView =
        android.view.LayoutInflater.from(this).inflate(R.layout.dialog_change_folder, null);
    android.widget.LinearLayout connectionsList = dialogView.findViewById(R.id.connections_list);

    androidx.appcompat.app.AlertDialog dialog =
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setView(dialogView)
            .setNegativeButton(R.string.cancel, (d, which) -> showShareDialogOrAskForTarget())
            .setCancelable(false)
            .create();

    for (SmbConnection connection : connections) {
      android.view.View itemView =
          android.view.LayoutInflater.from(this)
              .inflate(R.layout.item_share, connectionsList, false);
      android.widget.TextView nameText = itemView.findViewById(R.id.share_name);
      nameText.setText(connection.getName());
      itemView.setOnClickListener(
          v -> {
            dialog.dismiss();
            openFileBrowserForFolderChange(connection);
          });
      connectionsList.addView(itemView);
    }

    dialog.show();
  }

  private void openFileBrowserForFolderChange(SmbConnection connection) {
    folderChangeInProgress = true;
    folderPicked = false;
    targetIdBeforePicker = PreferenceUtils.getCurrentSmbConnectionId(this);
    targetFolderBeforePicker = PreferenceUtils.getCurrentSmbFolder(this);
    Intent intent = FileBrowserActivity.createFolderPickerIntent(this, connection.getId());
    folderPicker.launch(intent);
  }

  private void startUploadsViaFileBrowser() throws IOException {
    LogUtils.d(
        TAG, "Preparing Share handoff to FileBrowserActivity for " + shareUris.size() + " items");

    // The connection id is the authoritative reference to the target connection. The folder
    // string holds the *internal* remote path (without the share-name prefix); it may be empty
    // when the share root was selected (Issue #27).
    String connectionId = PreferenceUtils.getCurrentSmbConnectionId(this);
    if (connectionId == null || connectionId.isEmpty()) {
      throw new IOException("Connection not found for target folder");
    }

    targetSmbFolder = PreferenceUtils.getCurrentSmbFolder(this);
    String directoryPath = targetSmbFolder == null ? "" : targetSmbFolder;
    ArrayList<Uri> uris = new ArrayList<>(shareUris);

    // Propagate URI read grants to our app and the next Activity
    try {
      for (Uri u : uris) {
        grantUriPermission(getPackageName(), u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
      }
    } catch (Exception e) {
      LogUtils.w(TAG, "Self-granting URI permissions failed: " + e.getMessage());
    }

    Intent intent =
        FileBrowserActivity.createIntentForShareUpload(this, connectionId, directoryPath, uris);
    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
    // The share dialog runs in its own, short-lived task (taskAffinity="" in the manifest). The
    // upload continues in the app's task, so the next share starts a fresh dialog instead of only
    // bringing back the task of the previous share.
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    // Attach ClipData with all URIs so the permission flag applies to each
    try {
      if (!uris.isEmpty()) {
        ClipData clipData = ClipData.newUri(getContentResolver(), "shared", uris.get(0));
        for (int i = 1; i < uris.size(); i++) {
          clipData.addItem(new ClipData.Item(uris.get(i)));
        }
        intent.setClipData(clipData);
      }
    } catch (Exception e) {
      LogUtils.w(TAG, "Setting ClipData for share handoff failed: " + e.getMessage());
    }

    startActivity(intent);
    handedOff = true;
    finish();
  }

  @Override
  protected void onDestroy() {
    // Cancelled (or recreated, which creates the file again): the text file is not uploaded
    if (!handedOff && (isFinishing() || isChangingConfigurations())) {
      deleteSharedTextFile();
    }
    super.onDestroy();
  }

  private void deleteSharedTextFile() {
    if (sharedTextFile != null && sharedTextFile.exists() && !sharedTextFile.delete()) {
      LogUtils.w(TAG, "Could not delete unused shared text file: " + sharedTextFile.getName());
    }
    sharedTextFile = null;
  }

  private Uri createTempTextFile(String text, String subject) {
    try {
      String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
      String baseName =
          (subject != null && !subject.isEmpty())
              ? subject.replaceAll("[^a-zA-Z0-9._-]", "_")
              : "shared_text";
      String fileName = baseName + "_" + timestamp + ".txt";

      File cacheDir = new File(getCacheDir(), "shared_text");
      if (!cacheDir.exists() && !cacheDir.mkdirs()) {
        LogUtils.e(TAG, "Failed to create cache directory for shared text");
        return null;
      }

      File textFile = new File(cacheDir, fileName);
      try (OutputStreamWriter writer =
          new OutputStreamWriter(new FileOutputStream(textFile), StandardCharsets.UTF_8)) {
        writer.write(text);
      }

      LogUtils.d(TAG, "Created temp text file: " + textFile.getAbsolutePath());
      sharedTextFile = textFile;
      return Uri.fromFile(textFile);
    } catch (IOException e) {
      LogUtils.e(TAG, "Failed to create temp text file: " + e.getMessage());
      return null;
    }
  }

  private Uri getParcelableExtraCompat(Intent intent, String key) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      return intent.getParcelableExtra(key, Uri.class);
    } else {
      return androidx.core.content.IntentCompat.getParcelableExtra(intent, key, Uri.class);
    }
  }

  @SuppressWarnings("NonApiType")
  private ArrayList<Uri> getParcelableArrayListExtraCompat(Intent intent, String key) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      return intent.getParcelableArrayListExtra(key, Uri.class);
    } else {
      return androidx.core.content.IntentCompat.getParcelableArrayListExtra(intent, key, Uri.class);
    }
  }
}
