/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.ui.controllers;

import android.content.Context;
import android.net.Uri;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.documentfile.provider.DocumentFile;
import de.schliweb.sambalite.data.background.BackgroundSmbManager;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.transfer.PersistedGrantBudget;
import de.schliweb.sambalite.ui.FileListViewModel;
import de.schliweb.sambalite.ui.operations.FileOperationsViewModel;
import de.schliweb.sambalite.ui.operations.SelectionFolderGrant;
import de.schliweb.sambalite.ui.operations.UploadConflictFinder;
import de.schliweb.sambalite.ui.operations.UploadRequest;
import de.schliweb.sambalite.util.LogUtils;
import de.schliweb.sambalite.util.SafFolderScanner;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import lombok.Setter;

/**
 * The FileOperationsController class is responsible for managing and executing various file
 * operations such as download, upload, delete, and rename. It integrates with different components
 * of the application like ViewModels, listeners, and user feedback mechanisms to maintain
 * operability and user interactivity.
 */
public class FileOperationsController {

  // Operation type constants
  private static final String OPERATION_DOWNLOAD = "download";
  private static final String OPERATION_UPLOAD = "upload";
  private static final String OPERATION_FOLDER_UPLOAD = "folderContentsUpload";
  private static final String OPERATION_DELETE = "delete";
  private static final String OPERATION_RENAME = "rename";

  final Context context;
  final FileOperationsViewModel operationsViewModel;
  final FileListViewModel fileListViewModel;
  final FileBrowserUIState uiState;

  final BackgroundSmbManager backgroundSmbManager;

  final List<FileOperationListener> listeners = new ArrayList<>();

  @Setter private UserFeedbackProvider userFeedbackProvider; // preferred UX surface

  @Setter ProgressCallback progressCallback; // legacy feedback path
  @Setter ActivityResultController activityResultController;
  @Setter DialogController dialogController;

  public FileOperationsController(
      @NonNull Context context,
      @NonNull FileOperationsViewModel operationsViewModel,
      @NonNull FileListViewModel fileListViewModel,
      @NonNull FileBrowserUIState uiState,
      @NonNull BackgroundSmbManager backgroundSmbManager) {
    this.context = context;
    this.operationsViewModel = operationsViewModel;
    this.fileListViewModel = fileListViewModel;
    this.uiState = uiState;
    this.backgroundSmbManager = backgroundSmbManager;
    this.dialogController = null;
  }

  // Listener wiring
  public void addListener(@Nullable FileOperationListener listener) {
    if (listener != null && !listeners.contains(listener)) listeners.add(listener);
  }

  public void removeListener(@Nullable FileOperationListener listener) {
    listeners.remove(listener);
  }

  void notifyOperationStarted(String operationType, SmbFileItem file) {
    onMainThread(
        () -> {
          for (FileOperationListener l : listeners) l.onFileOperationStarted(operationType, file);
        });
  }

  void notifyOperationCompleted(
      String operationType, SmbFileItem file, boolean success, String message) {
    onMainThread(
        () -> {
          for (FileOperationListener l : listeners)
            l.onFileOperationCompleted(operationType, file, success, message);
        });
  }

  void notifyOperationProgress(
      String operationType, SmbFileItem file, int progress, String message) {
    onMainThread(
        () -> {
          for (FileOperationListener l : listeners)
            l.onFileOperationProgress(operationType, file, progress, message);
        });
  }

  /**
   * Runs a listener notification on the main thread. The listeners update views (selection,
   * toolbar); the batch delete reports its end from a worker thread, where touching a view throws
   * and leaves the view tree waiting for a layout that never runs, so the list stopped updating.
   */
  private static void onMainThread(@NonNull Runnable r) {
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) {
      r.run();
    } else {
      new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
    }
  }

  // ---- Unified progress helpers ----
  void updateOperationProgress(
      String operationType, SmbFileItem file, String itemName, int percentage, String status) {
    notifyOperationProgress(operationType, file, percentage, status);
    LogUtils.d(
        "FileOperationsController",
        "Progress: " + operationType + " " + percentage + "% - " + status);
  }

  void updateFinalizingProgress(
      String operationType, SmbFileItem file, String itemName, boolean isFolder) {
    String op =
        (operationType.equals(OPERATION_UPLOAD) || operationType.equals(OPERATION_FOLDER_UPLOAD))
            ? context.getString(de.schliweb.sambalite.R.string.uploading)
            : context.getString(de.schliweb.sambalite.R.string.downloading);
    String itemType =
        isFolder
            ? context.getString(de.schliweb.sambalite.R.string.folders_tab)
            : context.getString(de.schliweb.sambalite.R.string.files_tab);
    String msg =
        context.getString(de.schliweb.sambalite.R.string.finalizing_operation, itemType, op);
    updateOperationProgress(operationType, file, itemName, 99, msg);
  }

  String titleFor(String operationType, String displayName) {
    String safeName = (displayName == null) ? "" : displayName;
    if (OPERATION_DOWNLOAD.equals(operationType))
      return context.getString(de.schliweb.sambalite.R.string.downloading_colon, safeName);
    if (OPERATION_UPLOAD.equals(operationType) || OPERATION_FOLDER_UPLOAD.equals(operationType))
      return context.getString(de.schliweb.sambalite.R.string.uploading_colon, safeName);
    if (OPERATION_DELETE.equals(operationType))
      return context.getString(de.schliweb.sambalite.R.string.deleting_colon, safeName);
    if (OPERATION_RENAME.equals(operationType))
      return context.getString(de.schliweb.sambalite.R.string.renaming_colon, safeName);
    return safeName;
  }

  // ---- Public requester ----
  public @NonNull FileOperationRequester getFileOperationRequester() {
    return new FileOperationRequesterImpl();
  }

  /**
   * Öffnet sofort den Fortschrittsdialog und hängt die Cancel-Action an, damit der Benutzer
   * unmittelbar Feedback erhält, noch bevor der Hintergrunddienst gebunden ist.
   */
  void showProgressShell(String operationType, String operationName, Runnable onCancel) {
    if (progressCallback instanceof ProgressController pc) {
      try {
        // Show the progress dialog immediately so the user sees feedback right away,
        // even before the background service is bound and the operation callback fires.
        String title;
        if (OPERATION_DOWNLOAD.equals(operationType)) {
          title = context.getString(de.schliweb.sambalite.R.string.downloading);
        } else if (OPERATION_UPLOAD.equals(operationType)
            || OPERATION_FOLDER_UPLOAD.equals(operationType)) {
          title = context.getString(de.schliweb.sambalite.R.string.uploading);
        } else {
          title = context.getString(de.schliweb.sambalite.R.string.transfer_title);
        }
        String message = context.getString(de.schliweb.sambalite.R.string.preparing_transfer);
        pc.showDetailedProgressDialog(title, message);
        pc.setDetailedProgressDialogCancelAction(onCancel);
      } catch (Throwable ignored) {
        /* optional */
      }
    }
  }

  // ---- Batch summary helper ----
  String summarizeBatch(String base, boolean cancelled, int failedCount) {
    String summary = base != null ? base : "";
    if (cancelled) {
      summary += "; " + context.getString(de.schliweb.sambalite.R.string.cancelled_suffix);
    }
    if (failedCount > 0) {
      summary +=
          "; "
              + context
                  .getResources()
                  .getQuantityString(
                      de.schliweb.sambalite.R.plurals.failed_count_suffix,
                      failedCount,
                      failedCount);
    }
    return summary;
  }

  // ---- File operations ----
  public void handleFileDownload(@NonNull Uri uri) {
    if (uiState.getSelectedFile() == null) return;
    SmbFileItem file = uiState.getSelectedFile();
    String displayName = file.getName();
    String remotePath = file.getPath();
    long fileSize = file.getSize();

    // Enqueue into persistent transfer queue — no blocking dialog
    operationsViewModel.enqueueDownload(
        uri, remotePath, displayName, fileSize, java.util.UUID.randomUUID().toString());

    if (progressCallback != null) {
      progressCallback.showSuccess(
          context.getString(de.schliweb.sambalite.R.string.transfer_added_to_queue));
    }
    LogUtils.i("FileOperationsController", "Enqueued single file download: " + displayName);
  }

  public void handleFolderDownload(@NonNull Uri uri) {
    if (uiState.getSelectedFile() == null || !uiState.getSelectedFile().isDirectory()) return;

    // Best-effort: persist read/write permission to the chosen destination folder
    try {
      final int flags =
          android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
              | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
      context.getContentResolver().takePersistableUriPermission(uri, flags);
    } catch (Exception e) {
      de.schliweb.sambalite.util.LogUtils.w(
          "FileOperationsController", "Persistable URI permission failed: " + e.getMessage());
    }

    // Remember the chosen folder so the picker opens here next time
    de.schliweb.sambalite.ui.utils.PreferenceUtils.setLastDownloadFolderUri(context, uri);

    SmbFileItem folder = uiState.getSelectedFile();
    String folderName = folder.getName();
    String remotePath = folder.getPath();

    // Enqueue into persistent transfer queue — no blocking dialog
    operationsViewModel.enqueueFolderDownload(remotePath, uri, folderName);

    if (progressCallback != null) {
      progressCallback.showSuccess(
          context.getString(de.schliweb.sambalite.R.string.transfer_added_to_queue));
    }
    LogUtils.i("FileOperationsController", "Enqueued folder download: " + folderName);
  }

  public void handleFileUpload(@NonNull Uri uri) {
    trySelfGrantRead(uri);
    final String fileNameFromUri = getFileNameFromUri(uri);
    final String fileName =
        fileNameFromUri != null ? fileNameFromUri : "uploaded_file_" + System.currentTimeMillis();
    String remotePath = buildRemotePath(fileName);
    long fileSize = getFileSizeFromUri(uri);
    String batchId = java.util.UUID.randomUUID().toString();

    // Check for duplicate in queue and file existence on server before enqueuing
    new Thread(
            () -> {
              boolean alreadyQueued =
                  operationsViewModel.getOpenUploadRemotePaths().contains(remotePath);
              Boolean existsOnServer =
                  alreadyQueued
                      ? Boolean.FALSE
                      : operationsViewModel.fileExistsOrUnknown(remotePath);

              new android.os.Handler(android.os.Looper.getMainLooper())
                  .post(
                      () -> {
                        if (alreadyQueued) {
                          // The open transfer uploads this file already; queuing it a second
                          // time would write the same remote file twice
                          showDuplicateQueueDialog(fileName, 1, null);
                        } else if (existsOnServer == null) {
                          // Unknown whether the upload would overwrite a file: ask
                          showCheckFailedDialog(
                              1,
                              null,
                              () ->
                                  enqueueAndNotify(
                                      uri, remotePath, fileName, fileSize, batchId, "unchecked"));
                        } else if (existsOnServer) {
                          showOverwriteDialog(
                              fileName,
                              () ->
                                  enqueueAndNotify(
                                      uri, remotePath, fileName, fileSize, batchId, "overwrite"));
                        } else {
                          enqueueAndNotify(uri, remotePath, fileName, fileSize, batchId, null);
                        }
                      });
            })
        .start();
  }

  /** Enqueues an upload and shows a success notification. */
  private void enqueueAndNotify(
      Uri uri,
      String remotePath,
      String fileName,
      long fileSize,
      String batchId,
      @Nullable String reason) {
    operationsViewModel.enqueueUpload(uri, remotePath, fileName, fileSize, batchId);
    showSuccess(context.getString(de.schliweb.sambalite.R.string.transfer_added_to_queue));
    String suffix = reason != null ? " (" + reason + ")" : "";
    LogUtils.i(
        "FileOperationsController", "Enqueued single file upload" + suffix + ": " + fileName);
  }

  /**
   * Tells the user that files are already in the transfer queue and are not added again. Their open
   * transfers read the local files only when they run, so nothing is lost.
   *
   * @param names the file name, or a shortened list of names
   * @param count how many files are affected
   * @param then runs after the user closed the notice, or null
   */
  private void showDuplicateQueueDialog(String names, int count, @Nullable Runnable then) {
    if (progressCallback == null || !canShowDialog()) {
      LogUtils.i("FileOperationsController", "Skipped already queued upload(s): " + names);
      if (then != null) then.run();
      return;
    }
    new com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
        .setTitle(de.schliweb.sambalite.R.string.transfer_already_queued_title)
        .setMessage(
            context
                .getResources()
                .getQuantityString(
                    de.schliweb.sambalite.R.plurals.transfer_already_queued_info,
                    count,
                    count,
                    names))
        .setPositiveButton(
            android.R.string.ok,
            (dialog, which) -> {
              LogUtils.i("FileOperationsController", "Skipped already queued upload(s): " + names);
              if (then != null) then.run();
            })
        .setCancelable(false)
        .show();
  }

  /** Shows the file-exists overwrite confirmation dialog. */
  private void showOverwriteDialog(String fileName, Runnable confirmAction) {
    if (progressCallback != null) {
      progressCallback.showFileExistsDialog(
          fileName,
          confirmAction,
          () ->
              LogUtils.i(
                  "FileOperationsController",
                  "Upload cancelled by user (file exists): " + fileName));
    }
  }

  public void handleFolderContentsUpload(@NonNull Uri folderUri) {
    String folderName = getDocumentFileName(DocumentFile.fromTreeUri(context, folderUri), "folder");
    showInfo(context.getString(de.schliweb.sambalite.R.string.folder_scan_in_progress));

    // Scan folder and check for conflicts on a background thread
    new Thread(
            () -> {
              String basePath = fileListViewModel.getCurrentPathInternal();
              if (basePath == null) basePath = "";

              // One projected query per directory instead of several queries per file
              java.util.List<UploadRequest> allFiles =
                  SafFolderScanner.forResolver(context.getContentResolver())
                      .scan(folderUri, basePath, null);
              LogUtils.i(
                  "FileOperationsController",
                  "Scanned folder " + folderName + ": " + allFiles.size() + " files");

              if (allFiles.isEmpty()) {
                runOnMain(
                    () ->
                        showInfo(
                            context.getString(
                                de.schliweb.sambalite.R.string.multi_no_files_selected)));
                return;
              }

              UploadConflictFinder.Result conflicts = findUploadConflicts(allFiles);
              runOnMain(
                  () ->
                      resolveConflictsAndEnqueue(
                          allFiles, conflicts, folderUri, "folder upload: " + folderName));
            })
        .start();
  }

  /**
   * Finds uploads that collide with queued transfers or with files on the server. The server is
   * listed once per remote directory; the queue is read once.
   */
  private UploadConflictFinder.Result findUploadConflicts(java.util.List<UploadRequest> files) {
    java.util.Set<String> directories = new java.util.HashSet<>();
    for (UploadRequest f : files) directories.add(f.remoteDirectory());
    final int fileCount = files.size();
    final int dirCount = directories.size();
    // One folder: no "in 1 folders"; with several folders there are several files as well
    String checking =
        dirCount <= 1
            ? context
                .getResources()
                .getQuantityString(
                    de.schliweb.sambalite.R.plurals.upload_conflict_check_one_folder,
                    fileCount,
                    fileCount)
            : context.getString(
                de.schliweb.sambalite.R.string.upload_conflict_check_in_progress,
                fileCount,
                dirCount);
    runOnMain(() -> showInfo(checking));

    return UploadConflictFinder.find(
        files,
        operationsViewModel.getOpenUploadRemotePaths(),
        operationsViewModel::listRemoteFileNames,
        null);
  }

  /**
   * Shows the conflict dialogs (already queued, already on the server) and enqueues the remaining
   * uploads as one batch. Must be called on the main thread.
   *
   * @param grantUri The picked tree URI whose persisted grant covers all files, or {@code null}
   *     when every file carries its own grant
   */
  private void resolveConflictsAndEnqueue(
      java.util.List<UploadRequest> allFiles,
      UploadConflictFinder.Result conflicts,
      @Nullable Uri grantUri,
      String what) {
    if (!conflicts.unchecked.isEmpty()) {
      // Some target folders could not be listed: those uploads may overwrite files without the
      // overwrite question, so the user decides first
      showCheckFailedDialog(
          conflicts.unchecked.size(),
          conflicts.uncheckedReason,
          () -> resolveCheckedConflictsAndEnqueue(allFiles, conflicts, grantUri, what));
      return;
    }
    resolveCheckedConflictsAndEnqueue(allFiles, conflicts, grantUri, what);
  }

  /**
   * Tells the user that the server could not be checked for existing files and offers to upload
   * anyway. Cancel uploads nothing. Must be called on the main thread.
   *
   * @param count How many uploads could not be checked
   * @param reason The error, or {@code null}
   * @param uploadAnyway Continues the upload
   */
  private void showCheckFailedDialog(int count, @Nullable String reason, Runnable uploadAnyway) {
    if (!canShowDialog()) {
      // Nobody can confirm the upload without conflict check, so nothing is uploaded
      LogUtils.w(
          "FileOperationsController",
          "Upload of " + count + " unchecked file(s) dropped: activity no longer active");
      return;
    }
    String why =
        reason != null
            ? de.schliweb.sambalite.ui.utils.TransferErrorText.shortReason(context, reason)
            : context.getString(de.schliweb.sambalite.R.string.transfer_error_connection);
    new com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
        .setTitle(de.schliweb.sambalite.R.string.upload_check_failed_title)
        .setMessage(
            context
                .getResources()
                .getQuantityString(
                    de.schliweb.sambalite.R.plurals.upload_check_failed_message, count, count, why))
        .setPositiveButton(
            de.schliweb.sambalite.R.string.upload_anyway,
            (dialog, which) -> {
              LogUtils.i(
                  "FileOperationsController",
                  "Upload without conflict check confirmed for " + count + " file(s)");
              uploadAnyway.run();
            })
        .setNegativeButton(
            android.R.string.cancel,
            (dialog, which) ->
                LogUtils.i("FileOperationsController", "Upload cancelled: conflict check failed"))
        .show();
  }

  /** Shows the queued and existing conflict dialogs and enqueues the remaining uploads. */
  private void resolveCheckedConflictsAndEnqueue(
      java.util.List<UploadRequest> allFiles,
      UploadConflictFinder.Result conflicts,
      @Nullable Uri grantUri,
      String what) {
    // Files already in the queue are never queued again, whatever the user picks below
    java.util.Set<String> queuedPaths = new java.util.HashSet<>();
    for (UploadRequest f : conflicts.queued) {
      queuedPaths.add(f.remotePath);
    }
    // ... so they are not asked about in the overwrite dialog either
    java.util.List<UploadRequest> existing = new java.util.ArrayList<>();
    for (UploadRequest f : conflicts.existing) {
      if (!queuedPaths.contains(f.remotePath)) existing.add(f);
    }
    boolean hasQueued = !conflicts.queued.isEmpty();
    boolean hasExisting = !existing.isEmpty();
    int toUpload = allFiles.size() - queuedPaths.size();

    // Excluded by remote path, not by name: a folder upload can hold several files of one name
    java.util.function.Consumer<java.util.Set<String>> doEnqueueFiltered =
        (excludedPaths) -> {
          java.util.List<UploadRequest> selected = new java.util.ArrayList<>();
          for (UploadRequest f : allFiles) {
            if (queuedPaths.contains(f.remotePath)) continue;
            if (excludedPaths != null && excludedPaths.contains(f.remotePath)) continue;
            selected.add(f);
          }
          String batchId = java.util.UUID.randomUUID().toString();
          if (!selected.isEmpty()) {
            operationsViewModel.enqueueUploads(selected, grantUri, batchId);
            showSuccess(context.getString(de.schliweb.sambalite.R.string.transfer_added_to_queue));
          }
          LogUtils.i(
              "FileOperationsController",
              "Enqueued "
                  + selected.size()
                  + " of "
                  + allFiles.size()
                  + " files, "
                  + what
                  + " (batch="
                  + batchId
                  + ")");
        };

    Runnable doEnqueue = () -> doEnqueueFiltered.accept(null);

    if (hasQueued) {
      String queuedNames = buildConflictNames(conflicts.queued);
      showDuplicateQueueDialog(
          queuedNames,
          conflicts.queued.size(),
          () -> {
            if (hasExisting) {
              showMultiFileExistsDialog(existing, toUpload, doEnqueueFiltered);
            } else {
              doEnqueue.run();
            }
          });
    } else if (hasExisting) {
      showMultiFileExistsDialog(existing, toUpload, doEnqueueFiltered);
    } else {
      doEnqueue.run();
    }
  }

  private static void runOnMain(Runnable r) {
    new android.os.Handler(android.os.Looper.getMainLooper()).post(r);
  }

  /**
   * Whether a dialog can still be attached to the activity. Conflict checks run on a background
   * thread, so the activity may be finishing or destroyed (back, rotation) when they return;
   * showing a dialog then throws {@link android.view.WindowManager.BadTokenException}.
   */
  boolean canShowDialog() {
    if (context instanceof android.app.Activity activity) {
      return !activity.isFinishing() && !activity.isDestroyed();
    }
    return false;
  }

  /**
   * Asks which existing files to overwrite. A batch that consists of a single existing file gets
   * the simple overwrite question; otherwise the list dialog is shown, also for one existing file
   * among others, because its "Skip all" still uploads the new files (the simple dialog's Cancel
   * would drop the whole batch).
   *
   * @param existingFiles Uploads whose target exists on the server
   * @param totalCount How many files of the batch are going to be uploaded
   * @param doEnqueueFiltered Enqueues the batch without the given remote paths
   */
  private void showMultiFileExistsDialog(
      java.util.List<UploadRequest> existingFiles,
      int totalCount,
      java.util.function.Consumer<java.util.Set<String>> doEnqueueFiltered) {
    if (existingFiles.size() == 1 && totalCount <= 1) {
      showOverwriteDialog(existingFiles.get(0).displayName, () -> doEnqueueFiltered.accept(null));
      return;
    }
    String basePath = fileListViewModel.getCurrentPathInternal();
    java.util.List<String> labels = new java.util.ArrayList<>();
    for (UploadRequest f : existingFiles) {
      labels.add(conflictLabel(f, basePath));
    }
    de.schliweb.sambalite.ui.dialogs.DialogHelper.showMultiFileExistsDialog(
        context,
        labels,
        totalCount,
        selectedLabels -> {
          // Exclude the existing files whose entry was NOT selected
          java.util.Set<String> selectedSet = new java.util.HashSet<>(selectedLabels);
          java.util.Set<String> excludedPaths = new java.util.HashSet<>();
          for (int i = 0; i < existingFiles.size(); i++) {
            if (!selectedSet.contains(labels.get(i))) {
              excludedPaths.add(existingFiles.get(i).remotePath);
            }
          }
          doEnqueueFiltered.accept(excludedPaths);
          LogUtils.i(
              "FileOperationsController",
              "Multi upload: user selected "
                  + selectedLabels.size()
                  + " of "
                  + existingFiles.size()
                  + " existing files to overwrite, excluded "
                  + excludedPaths.size());
        },
        () -> {
          // Skip all existing files, but still upload non-existing ones
          java.util.Set<String> allExistingPaths = new java.util.HashSet<>();
          for (UploadRequest f : existingFiles) {
            allExistingPaths.add(f.remotePath);
          }
          doEnqueueFiltered.accept(allExistingPaths);
          LogUtils.i(
              "FileOperationsController",
              "Multi upload: user skipped all " + existingFiles.size() + " existing files");
        });
  }

  /**
   * The entry of a file in the overwrite list: its path below the current folder, so that files of
   * the same name from different subfolders of a folder upload can be told apart.
   */
  static String conflictLabel(UploadRequest file, @Nullable String basePath) {
    String path = file.remotePath;
    if (basePath == null || basePath.isEmpty()) {
      return path;
    }
    String prefix = basePath.endsWith("/") ? basePath : basePath + "/";
    return path.startsWith(prefix) ? path.substring(prefix.length()) : file.displayName;
  }

  /** Builds a display string of conflicting file names (max 3 + count). */
  private static String buildConflictNames(java.util.List<UploadRequest> files) {
    StringBuilder names = new StringBuilder();
    for (int i = 0; i < files.size(); i++) {
      if (i > 0) names.append(", ");
      if (i >= 3) {
        names.append("… (+").append(files.size() - 3).append(")");
        break;
      }
      names.append(files.get(i).displayName);
    }
    return files.size() == 1 ? files.get(0).displayName : names.toString();
  }

  /** Helper class to hold file info during folder scan for existence check. */
  /** Batch upload multiple URIs. Files are enqueued into the persistent transfer queue. */
  public void handleMultipleFileUploads(@NonNull java.util.List<Uri> uris) {
    handleMultipleFileUploads(uris, null);
  }

  /**
   * Batch upload multiple URIs to a specific target directory. If {@code targetDirectoryPath} is
   * non-null it overrides the ViewModel's current path for building remote paths. Checks for
   * existing files on the server and duplicates in the queue before enqueuing.
   */
  public void handleMultipleFileUploads(
      @NonNull java.util.List<Uri> uris, @Nullable String targetDirectoryPath) {
    if (uris == null || uris.isEmpty()) return;

    // Collect file info on the calling thread (URIs are lightweight)
    java.util.List<UploadRequest> filesToUpload = new java.util.ArrayList<>();
    for (Uri uri : uris) {
      // Only the temporary self-grant here: persisting is budget-checked by the picker result
      // handler and by enqueueUploads, persisting 2000 files would evict other grants
      selfGrantRead(uri);
      final String fileNameFromUri = getFileNameFromUri(uri);
      final String fileName =
          fileNameFromUri != null ? fileNameFromUri : "uploaded_file_" + System.currentTimeMillis();
      String remotePath =
          targetDirectoryPath != null && !targetDirectoryPath.isEmpty()
              ? targetDirectoryPath + "/" + fileName
              : buildRemotePath(fileName);
      long fileSize = getFileSizeFromUri(uri);
      filesToUpload.add(new UploadRequest(uri, remotePath, fileName, fileSize));
    }

    // Android keeps at most 512 persisted grants per app. A selection beyond the remaining budget
    // cannot survive a reboot on per-file grants, so ask for one grant on the parent folder.
    int budget = PersistedGrantBudget.remaining(context);
    if (uris.size() > budget) {
      Uri parent = SelectionFolderGrant.commonParentDocumentUri(uris);
      if (parent != null && activityResultController != null) {
        pendingFolderGrantFiles = filesToUpload;
        showFolderGrantDialog(uris.size(), budget, parent);
        return;
      }
      showInfo(
          context.getString(
              de.schliweb.sambalite.R.string.upload_large_selection_warning, uris.size(), budget));
    }

    checkConflictsAndEnqueue(filesToUpload, null);
  }

  /** Files of a large selection waiting for the user's decision on a folder grant. */
  @Nullable private List<UploadRequest> pendingFolderGrantFiles;

  /**
   * Offers a single folder grant for a selection that exceeds the persisted grant budget. "Grant
   * folder access" opens the folder picker at the parent folder; "Continue anyway" enqueues the
   * files on their temporary grants, which last only while the app process lives.
   */
  private void showFolderGrantDialog(int fileCount, int budget, Uri parentDocumentUri) {
    if (!canShowDialog()) {
      takePendingFolderGrantFiles();
      LogUtils.w("FileOperationsController", "Large upload selection dropped: activity not active");
      return;
    }
    String folderName = SelectionFolderGrant.folderDisplayName(parentDocumentUri);
    new com.google.android.material.dialog.MaterialAlertDialogBuilder(context)
        .setTitle(de.schliweb.sambalite.R.string.upload_folder_grant_title)
        .setMessage(
            context.getString(
                de.schliweb.sambalite.R.string.upload_folder_grant_message,
                fileCount,
                budget,
                folderName))
        .setPositiveButton(
            de.schliweb.sambalite.R.string.upload_folder_grant_confirm,
            (dialog, which) -> {
              LogUtils.i(
                  "FileOperationsController",
                  "Requesting folder grant for " + fileCount + " picked files: " + folderName);
              activityResultController.selectFolderForSelectedFiles(parentDocumentUri);
            })
        .setNeutralButton(
            de.schliweb.sambalite.R.string.upload_folder_grant_continue,
            (dialog, which) -> {
              List<UploadRequest> files = takePendingFolderGrantFiles();
              if (files != null) {
                LogUtils.w(
                    "FileOperationsController",
                    "Enqueuing " + files.size() + " files on temporary grants only");
                checkConflictsAndEnqueue(files, null);
              }
            })
        .setNegativeButton(
            de.schliweb.sambalite.R.string.cancel,
            (dialog, which) -> {
              takePendingFolderGrantFiles();
              LogUtils.i("FileOperationsController", "Large upload selection cancelled by user");
            })
        .setCancelable(false)
        .show();
  }

  /**
   * Continues a large multi-file upload after the user granted access to a folder. The files are
   * re-addressed as children of the granted tree so the folder grant covers them. If the user
   * picked a folder that does not contain the files, they are enqueued on their temporary grants.
   *
   * @param treeUri The tree URI returned by the folder picker
   */
  public void handleFolderGrantForSelectedFiles(@NonNull Uri treeUri) {
    List<UploadRequest> files = takePendingFolderGrantFiles();
    if (files == null || files.isEmpty()) {
      LogUtils.w("FileOperationsController", "Folder grant received without pending selection");
      return;
    }
    List<UploadRequest> rebased = SelectionFolderGrant.rebaseOnTree(files, treeUri);
    if (rebased == null) {
      LogUtils.w(
          "FileOperationsController",
          "Granted folder " + treeUri + " does not contain the picked files, using file grants");
      showInfo(context.getString(de.schliweb.sambalite.R.string.upload_folder_grant_mismatch));
      checkConflictsAndEnqueue(files, null);
      return;
    }
    LogUtils.i(
        "FileOperationsController",
        "Folder grant covers " + rebased.size() + " picked files: " + treeUri);
    checkConflictsAndEnqueue(rebased, treeUri);
  }

  @Nullable
  private List<UploadRequest> takePendingFolderGrantFiles() {
    List<UploadRequest> files = pendingFolderGrantFiles;
    pendingFolderGrantFiles = null;
    return files;
  }

  /**
   * Checks the files against the queue and the server on a background thread, then shows the
   * conflict dialogs and enqueues the remaining files as one batch.
   *
   * @param grantUri The tree URI whose grant covers all files, or {@code null} for per-file grants
   */
  private void checkConflictsAndEnqueue(List<UploadRequest> files, @Nullable Uri grantUri) {
    new Thread(
            () -> {
              UploadConflictFinder.Result conflicts = findUploadConflicts(files);
              runOnMain(
                  () ->
                      resolveConflictsAndEnqueue(
                          files,
                          conflicts,
                          grantUri,
                          "multi-file upload of " + files.size() + " files"));
            })
        .start();
  }

  /**
   * Deletes the source file if it resides in the shared_text cache directory (i.e. it was created
   * by ShareReceiverActivity for a text share).
   */
  void cleanupSharedTextSourceFile(Uri uri) {
    if (uri == null || !"file".equals(uri.getScheme())) return;
    try {
      File sourceFile = new File(uri.getPath());
      File sharedTextDir = new File(context.getCacheDir(), "shared_text");
      if (sourceFile.exists()
          && sourceFile.getParentFile() != null
          && sourceFile.getParentFile().equals(sharedTextDir)) {
        if (sourceFile.delete()) {
          LogUtils.d(
              "FileOperationsController",
              "Deleted shared text cache file: " + sourceFile.getName());
        }
      }
    } catch (Exception e) {
      LogUtils.w(
          "FileOperationsController",
          "Failed to clean up shared text source file: " + e.getMessage());
    }
  }

  // --- Multi-select: Batch Delete implementation ---
  public void handleMultipleFileDelete(@NonNull java.util.List<SmbFileItem> files) {
    if (files == null || files.isEmpty()) {
      if (progressCallback != null)
        progressCallback.showInfo(
            context.getString(de.schliweb.sambalite.R.string.multi_no_files_selected));
      return;
    }
    // Filter files and directories with valid paths
    java.util.ArrayList<SmbFileItem> toProcess = new java.util.ArrayList<>();
    for (SmbFileItem f : files) {
      if (f != null && (f.isFile() || f.isDirectory()) && f.getPath() != null) toProcess.add(f);
    }
    if (toProcess.isEmpty()) {
      if (progressCallback != null)
        progressCallback.showInfo(
            context.getString(de.schliweb.sambalite.R.string.multi_no_files_selected));
      return;
    }
    final int total = toProcess.size();
    final String title = context.getString(de.schliweb.sambalite.R.string.delete);
    String confirmMsg =
        context
            .getResources()
            .getQuantityString(
                de.schliweb.sambalite.R.plurals.confirm_delete_multiple, total, total);

    // Add folder warning if directories are selected
    boolean hasFolders = false;
    for (SmbFileItem f : toProcess) {
      if (f.isDirectory()) {
        hasFolders = true;
        break;
      }
    }
    if (hasFolders) {
      confirmMsg +=
          "\n\n"
              + context.getString(
                  de.schliweb.sambalite.R.string.multi_delete_includes_folders_warning);
    }

    de.schliweb.sambalite.ui.dialogs.DialogHelper.showConfirmationDialog(
        context,
        context.getString(de.schliweb.sambalite.R.string.delete_multiple_title),
        confirmMsg,
        (dialog, which) -> {
          final String opTitle = title + " (" + total + ")";
          final java.util.concurrent.atomic.AtomicBoolean cancel =
              new java.util.concurrent.atomic.AtomicBoolean(false);

          // Notify listeners that the operation is starting (to allow immediate UI reset of
          // selection)
          try {
            notifyOperationStarted(OPERATION_DELETE, null);
          } catch (Throwable ignored) {
          }

          // Show a cancelable progress dialog specifically for batch delete
          if (progressCallback != null) {
            progressCallback.showDetailedProgressDialog(
                opTitle, context.getString(de.schliweb.sambalite.R.string.preparing_ellipsis));
            if (progressCallback instanceof ProgressController pc) {
              pc.setDetailedProgressDialogCancelAction(() -> cancel.set(true));
            }
          }

          var unused =
              backgroundSmbManager.executeMultiFileOperation(
                  "batchDelete:" + System.currentTimeMillis(),
                  opTitle,
                  cb -> {
                    // Collect all paths for batch deletion in a single SMB session
                    java.util.ArrayList<String> paths = new java.util.ArrayList<>();
                    java.util.LinkedHashMap<String, String> pathToName =
                        new java.util.LinkedHashMap<>();
                    for (SmbFileItem f : toProcess) {
                      paths.add(f.getPath());
                      pathToName.put(f.getPath(), f.getName());
                    }

                    // Update progress before starting
                    cb.updateFileProgress(0, total, toProcess.get(0).getName());
                    if (progressCallback != null) {
                      progressCallback.updateDetailedProgress(
                          0,
                          context.getString(de.schliweb.sambalite.R.string.deleting_ellipsis),
                          toProcess.get(0).getName());
                    }

                    // Use batch delete: single SMB session for all files. Each finished item
                    // moves the progress (which also keeps the service watchdog from aborting a
                    // long delete), and Cancel stops items that have not started yet.
                    java.util.concurrent.atomic.AtomicInteger done =
                        new java.util.concurrent.atomic.AtomicInteger();
                    java.util.concurrent.atomic.AtomicInteger deleted =
                        new java.util.concurrent.atomic.AtomicInteger();
                    de.schliweb.sambalite.data.repository.SmbRepository.BatchDeleteProgress
                        progress =
                            new de.schliweb.sambalite.data.repository.SmbRepository
                                .BatchDeleteProgress() {
                              @Override
                              public boolean isCancelled() {
                                return cancel.get();
                              }

                              @Override
                              public void onItemDone(@NonNull String path, boolean ok) {
                                int d = done.incrementAndGet();
                                if (ok) deleted.incrementAndGet();
                                String name = path.substring(path.lastIndexOf('/') + 1);
                                cb.updateFileProgress(d, total, name);
                                if (progressCallback != null) {
                                  progressCallback.updateDetailedProgress(
                                      d * 100 / total,
                                      context.getString(
                                          de.schliweb.sambalite.R.string.deleting_ellipsis),
                                      name);
                                }
                              }
                            };
                    java.util.List<String> failedPaths;
                    boolean batchError = false;
                    try {
                      failedPaths = operationsViewModel.deleteFilesBatch(paths, progress);
                    } catch (Exception e) {
                      LogUtils.e(
                          "FileOperationsController", "Batch delete failed: " + e.getMessage());
                      failedPaths = new java.util.ArrayList<>();
                      batchError = true;
                    }

                    int successCount = deleted.get();
                    java.util.ArrayList<String> failed = new java.util.ArrayList<>();
                    for (String fp : failedPaths) {
                      String name = pathToName.getOrDefault(fp, fp);
                      failed.add(name);
                    }
                    // If the session broke off, whatever was not reported as deleted failed
                    int failedCount =
                        batchError && !cancel.get() ? total - successCount : failed.size();

                    // Update final progress
                    cb.updateFileProgress(total, total, "");
                    if (progressCallback != null) {
                      progressCallback.updateDetailedProgress(
                          100,
                          context.getString(de.schliweb.sambalite.R.string.deleting_ellipsis),
                          "");
                    }

                    String base =
                        context
                            .getResources()
                            .getQuantityString(
                                de.schliweb.sambalite.R.plurals.multi_delete_summary_success,
                                // the noun belongs to the total: "Deleted 1 of 5 items"
                                total,
                                successCount,
                                total);
                    String summary = summarizeBatch(base, cancel.get(), failedCount);
                    if (progressCallback != null) {
                      progressCallback.showInfo(summary);
                      progressCallback.hideDetailedProgressDialog();
                    }
                    // Refresh file list once after all deletions (cache already
                    // invalidated by deleteFilesBatch)
                    fileListViewModel.refreshCurrentDirectory();
                    // Notify listeners that the batch delete operation has completed (for selection
                    // reset)
                    try {
                      boolean opSuccess = failedCount == 0 && !cancel.get();
                      notifyOperationCompleted(OPERATION_DELETE, null, opSuccess, summary);
                    } catch (Throwable ignored) {
                    }
                    return Boolean.TRUE;
                  });
        });
  }

  public void handleMultipleFileDownloads(@NonNull java.util.List<SmbFileItem> files) {
    if (files == null || files.isEmpty()) {
      if (progressCallback != null)
        progressCallback.showInfo(
            context.getString(de.schliweb.sambalite.R.string.multi_no_files_selected));
      return;
    }
    // Filter files and directories with valid paths
    java.util.ArrayList<SmbFileItem> toProcess = new java.util.ArrayList<>();
    for (SmbFileItem f : files) {
      if (f != null && (f.isFile() || f.isDirectory()) && f.getPath() != null) toProcess.add(f);
    }
    if (toProcess.isEmpty()) {
      if (progressCallback != null)
        progressCallback.showInfo(
            context.getString(de.schliweb.sambalite.R.string.multi_no_files_selected));
      return;
    }
    // Store pending list in shared UI state and request a target folder
    uiState.setPendingMultiDownloadItems(toProcess);
    uiState.setMultiDownloadPending(true);
    if (activityResultController != null) {
      activityResultController.selectFolderForDownloadTarget();
    } else {
      LogUtils.e(
          "FileOperationsController",
          "ActivityResultController is null; cannot choose destination folder");
      if (progressCallback != null)
        progressCallback.showError(
            context.getString(de.schliweb.sambalite.R.string.download_error),
            context.getString(
                de.schliweb.sambalite.R.string.download_error_cannot_open_folder_picker));
    }
  }

  /**
   * Continues a previously initiated multi-file download after the user picked a destination
   * folder. Enqueues all pending files into the persistent transfer queue.
   */
  public void handleMultipleFileDownloadsWithTargetUri(@NonNull Uri folderUri) {
    LogUtils.d(
        "FileOperationsController",
        "handleMultipleFileDownloadsWithTargetUri: folderUri=" + folderUri);
    java.util.List<SmbFileItem> pending = uiState.getPendingMultiDownloadItems();
    uiState.setMultiDownloadPending(false);
    uiState.setPendingMultiDownloadItems(null);
    if (pending == null || pending.isEmpty()) {
      if (progressCallback != null)
        progressCallback.showInfo(
            context.getString(de.schliweb.sambalite.R.string.multi_no_files_selected));
      return;
    }

    // Best-effort: persist read/write permission to the chosen destination folder
    try {
      final int flags =
          android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
              | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
      context.getContentResolver().takePersistableUriPermission(folderUri, flags);
    } catch (Exception e) {
      de.schliweb.sambalite.util.LogUtils.w(
          "FileOperationsController", "Persistable URI permission failed: " + e.getMessage());
    }

    // Remember the chosen folder so the picker opens here next time
    de.schliweb.sambalite.ui.utils.PreferenceUtils.setLastDownloadFolderUri(context, folderUri);

    // Enqueue into persistent transfer queue — no blocking dialog
    operationsViewModel.enqueueMultiFileDownload(pending, folderUri);

    if (progressCallback != null) {
      progressCallback.showSuccess(
          context.getString(de.schliweb.sambalite.R.string.transfer_added_to_queue));
    }
    LogUtils.i(
        "FileOperationsController", "Enqueued multi-file download: " + pending.size() + " files");
  }

  /** Self-grants temporary read access and, if the provider allows it, persists the grant. */
  void trySelfGrantRead(Uri uri) {
    selfGrantRead(uri);
    try {
      // Attempt to persist if possible (will fail silently if not persistable)
      context
          .getContentResolver()
          .takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
    } catch (Exception e) {
      // Not all providers allow this; ignore
    }
  }

  /** Self-grants temporary read access without persisting it. */
  private void selfGrantRead(Uri uri) {
    try {
      context.grantUriPermission(
          context.getPackageName(), uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
    } catch (Exception e) {
      LogUtils.w("FileOperationsController", "Self-grant read failed: " + e.getMessage());
    }
  }

  // ---- Helpers for download destinations ----
  DocumentFile createDestinationFolder(Uri uri) throws Exception {
    DocumentFile documentFile = DocumentFile.fromTreeUri(context, uri);
    if (documentFile == null || !documentFile.exists() || !documentFile.isDirectory())
      throw new Exception("Invalid destination folder");
    DocumentFile subFolder = documentFile.createDirectory(uiState.getSelectedFile().getName());
    if (subFolder == null) throw new Exception("Failed to create folder");
    return subFolder;
  }

  File createTempFolder() throws Exception {
    File tempFolder = new File(context.getCacheDir(), "download_" + System.currentTimeMillis());
    if (!tempFolder.mkdirs()) throw new Exception("Failed to create temporary folder");
    return tempFolder;
  }

  private String getFileNameFromUri(Uri uri) {
    LogUtils.d("FileOperationsController", "Getting file name from URI: " + uri);
    String result = null;
    if ("content".equals(uri.getScheme())) {
      try (android.database.Cursor cursor =
          context.getContentResolver().query(uri, null, null, null, null)) {
        if (cursor != null && cursor.moveToFirst()) {
          int nameIndex = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
          if (nameIndex != -1) result = cursor.getString(nameIndex);
        }
      } catch (Exception e) {
        LogUtils.e(
            "FileOperationsController", "Error querying content resolver: " + e.getMessage());
      }
    }
    if (result == null) {
      result = uri.getPath();
    }
    return plainFileName(result);
  }

  /**
   * Reduces a name reported by another app's provider to a plain file name. The name becomes part
   * of the path on the server: with separators or ".." in it, a file could land outside the folder
   * the user chose.
   *
   * @return the last path segment, or {@code null} if nothing usable is left
   */
  @Nullable
  static String plainFileName(@Nullable String name) {
    if (name == null) return null;
    int cut = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
    String plain = name.substring(cut + 1).trim();
    if (plain.isEmpty() || plain.equals(".") || plain.equals("..")) return null;
    return plain;
  }

  private String getDocumentFileName(DocumentFile docFile, String fallback) {
    return docFile != null ? docFile.getName() : fallback;
  }

  private long getFileSizeFromUri(Uri uri) {
    if (uri == null) return 0;
    try (android.database.Cursor cursor =
        context.getContentResolver().query(uri, null, null, null, null)) {
      if (cursor != null && cursor.moveToFirst()) {
        int sizeIndex = cursor.getColumnIndex(android.provider.OpenableColumns.SIZE);
        if (sizeIndex != -1 && !cursor.isNull(sizeIndex)) {
          return cursor.getLong(sizeIndex);
        }
      }
    } catch (Exception e) {
      LogUtils.w("FileOperationsController", "Could not determine file size: " + e.getMessage());
    }
    return 0;
  }

  private String buildRemotePath(String fileName) {
    String currentPath = fileListViewModel.getCurrentPathInternal();
    return (currentPath == null || currentPath.isEmpty()) ? fileName : currentPath + "/" + fileName;
  }

  // ---- Feedback shims ----
  private void showInfo(String message) {
    if (userFeedbackProvider != null) userFeedbackProvider.showInfo(message);
    else if (progressCallback != null) progressCallback.showInfo(message);
  }

  private void showSuccess(String message) {
    if (userFeedbackProvider != null) userFeedbackProvider.showSuccess(message);
    else if (progressCallback != null) progressCallback.showSuccess(message);
  }

  private void showError(String title, String message) {
    if (userFeedbackProvider != null) userFeedbackProvider.showError(title, message);
    else if (progressCallback != null) progressCallback.showError(title, message);
  }

  // ---- Success/Error unifiers ----
  void handleOperationSuccess(
      String operationType,
      SmbFileItem file,
      String itemName,
      boolean isFolder,
      String customMessage,
      boolean refreshFileList,
      Runnable customSuccessAction) {
    String successMessage = customMessage;
    if (successMessage == null) {
      String itemType = isFolder ? "folder" : "file";
      String opName =
          OPERATION_DOWNLOAD.equals(operationType)
              ? "downloaded"
              : (OPERATION_UPLOAD.equals(operationType)
                      || OPERATION_FOLDER_UPLOAD.equals(operationType))
                  ? "uploaded"
                  : OPERATION_DELETE.equals(operationType)
                      ? "deleted"
                      : OPERATION_RENAME.equals(operationType) ? "renamed" : "processed";
      successMessage =
          Character.toUpperCase(itemType.charAt(0))
              + itemType.substring(1)
              + " "
              + opName
              + " successfully";
    }
    if (progressCallback != null) progressCallback.animateSuccess();
    // Dismiss any progress dialog first so the success Snackbar is visible above the navbar
    if (progressCallback != null) {
      progressCallback.hideLoadingIndicator();
      LogUtils.d(
          "FileOperationsController", "Progress (short UI) cleaned up before showing success");
    }
    showSuccess(successMessage);
    if (refreshFileList) fileListViewModel.loadFiles(false);
    if (customSuccessAction != null) customSuccessAction.run();
    notifyOperationCompleted(operationType, file, true, successMessage);
  }

  void handleOperationError(
      String operationType,
      SmbFileItem file,
      String errorMessage,
      String customErrorTitle,
      boolean refreshFileList,
      Runnable customErrorAction) {
    String errorTitle = customErrorTitle;
    if (errorTitle == null) {
      errorTitle =
          OPERATION_DOWNLOAD.equals(operationType)
              ? "Download error"
              : (OPERATION_UPLOAD.equals(operationType)
                      || OPERATION_FOLDER_UPLOAD.equals(operationType))
                  ? "Upload error"
                  : OPERATION_DELETE.equals(operationType)
                      ? "Delete error"
                      : OPERATION_RENAME.equals(operationType) ? "Rename error" : "Operation error";
    }
    showError(errorTitle, errorMessage);
    if (refreshFileList) fileListViewModel.loadFiles(false);
    if (customErrorAction != null) customErrorAction.run();
    notifyOperationCompleted(operationType, file, false, errorMessage);
    if (progressCallback != null) {
      progressCallback.hideLoadingIndicator();
      progressCallback.hideDetailedProgressDialog();
      LogUtils.d("FileOperationsController", "Progress (short UI) cleaned up after error");
    }
  }

  // ---- Interfaces ----
  public interface FileOperationRequester {
    void requestFileOrFolderDownload(@NonNull SmbFileItem file);

    void requestFileUpload();

    void requestFolderContentsUpload();

    void requestFileDeletion(@NonNull SmbFileItem file);

    void requestFileRename(@NonNull SmbFileItem file);
  }

  public interface FileOperationListener {
    void onFileOperationStarted(@NonNull String operationType, @NonNull SmbFileItem file);

    void onFileOperationCompleted(
        @NonNull String operationType,
        @NonNull SmbFileItem file,
        boolean success,
        @NonNull String message);

    void onFileOperationProgress(
        @NonNull String operationType,
        @NonNull SmbFileItem file,
        int progress,
        @NonNull String message);
  }

  public interface ProgressCallback {
    void showLoadingIndicator(
        @NonNull String message, boolean cancelable, @NonNull Runnable cancelAction);

    void updateLoadingMessage(@NonNull String message);

    void setCancelButtonEnabled(boolean enabled);

    void hideLoadingIndicator();

    void showDetailedProgressDialog(@NonNull String title, @NonNull String message);

    void updateDetailedProgress(
        int percentage, @NonNull String statusText, @NonNull String fileName);

    void hideDetailedProgressDialog();

    void showProgressInUI(@NonNull String operationName, @NonNull String progressText);

    void showFileExistsDialog(
        @NonNull String fileName, @NonNull Runnable confirmAction, @NonNull Runnable cancelAction);

    void setZipButtonsEnabled(boolean enabled);

    void animateSuccess();

    void showSuccess(@NonNull String message);

    void showError(@NonNull String title, @Nullable String message);

    void showInfo(@NonNull String message);
  }

  public class FileOperationRequesterImpl implements FileOperationRequester {
    @Override
    public void requestFileOrFolderDownload(@NonNull SmbFileItem file) {
      uiState.setSelectedFile(file);
      notifyOperationStarted("download", file);
      if (activityResultController != null) activityResultController.initDownloadFileOrFolder(file);
      else
        LogUtils.e(
            "FileOperationsController",
            "ActivityResultController is null, cannot launch file picker");
    }

    @Override
    public void requestFileUpload() {
      notifyOperationStarted("upload", null); /* activity launches picker later */
    }

    @Override
    public void requestFolderContentsUpload() {
      notifyOperationStarted("folderContentsUpload", null); /* activity launches picker later */
    }

    @Override
    public void requestFileDeletion(@NonNull SmbFileItem file) {
      uiState.setSelectedFile(file);
      notifyOperationStarted("delete", file);
      if (dialogController != null) dialogController.showDeleteFileConfirmationDialog(file);
      else
        LogUtils.e(
            "FileOperationsController",
            "DialogController is null, cannot show confirmation dialog");
    }

    @Override
    public void requestFileRename(@NonNull SmbFileItem file) {
      uiState.setSelectedFile(file);
      notifyOperationStarted("rename", file);
      // Actual rename handled by DialogController elsewhere
    }
  }
}
