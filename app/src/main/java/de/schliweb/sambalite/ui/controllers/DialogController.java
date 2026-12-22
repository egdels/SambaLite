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

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.CompoundButton;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.sync.SyncConfig;
import de.schliweb.sambalite.sync.SyncDirection;
import de.schliweb.sambalite.ui.*;
import de.schliweb.sambalite.ui.controllers.FileOperationsController.FileOperationRequester;
import de.schliweb.sambalite.ui.dialogs.DialogHelper;
import de.schliweb.sambalite.ui.operations.FileOperationCallbacks;
import de.schliweb.sambalite.ui.operations.FileOperationsViewModel;
import de.schliweb.sambalite.util.EnhancedFileUtils;
import de.schliweb.sambalite.util.LogUtils;
import java.lang.ref.WeakReference;
import java.util.List;
import lombok.Setter;

/**
 * Controller for managing dialogs in the FileBrowserActivity. Handles file operation dialogs,
 * search dialogs, sort dialogs, and upload/download dialogs.
 *
 * <p>The Activity context is held via a {@link WeakReference} to prevent memory leaks when
 * background threads outlive the Activity lifecycle.
 */
public class DialogController {

  private final WeakReference<Context> contextRef;
  private final FileListViewModel fileListViewModel;
  private final FileOperationsViewModel fileOperationsViewModel;
  private final FileBrowserUIState uiState;

  @Setter private FileOperationRequester fileOperationRequester;

  @Setter private FileOperationCallback fileOperationCallback;

  @Setter private SearchCallback searchCallback;

  @Setter private UploadCallback uploadCallback;

  @Setter private SyncSetupCallback syncSetupCallback;

  @Setter private FolderSyncCallback folderSyncCallback;

  @Setter private FileOpenCallback fileOpenCallback;

  @Setter private MultiSelectCallback multiSelectCallback;

  /**
   * User feedback provider for showing success, error, and info messages. This provides a
   * standardized approach to user feedback across controllers.
   */
  @Setter private UserFeedbackProvider userFeedbackProvider;

  /**
   * Returns the context if a dialog can still be attached to it, or {@code null} if the Activity is
   * finishing, destroyed or garbage-collected. Operation callbacks (delete, rename, create folder)
   * arrive asynchronously, so the Activity may be gone by then; showing a dialog on it throws
   * {@link android.view.WindowManager.BadTokenException}.
   */
  @Nullable
  private Context getContext() {
    return usableContext(contextRef.get());
  }

  /** Returns {@code context} unless it is an Activity that is finishing or destroyed. */
  @Nullable
  static Context usableContext(@Nullable Context context) {
    if (context instanceof Activity activity
        && (activity.isFinishing() || activity.isDestroyed())) {
      return null;
    }
    return context;
  }

  /**
   * Creates a new DialogController.
   *
   * @param context The context
   * @param fileListViewModel The FileListViewModel for file list operations
   * @param fileOperationsViewModel The FileOperationsViewModel for file operations
   * @param searchViewModel The SearchViewModel for search operations
   * @param uiState The shared UI state
   */
  public DialogController(
      @NonNull Context context,
      @NonNull FileListViewModel fileListViewModel,
      @NonNull FileOperationsViewModel fileOperationsViewModel,
      @NonNull SearchViewModel searchViewModel,
      @NonNull FileBrowserUIState uiState) {
    this.contextRef = new WeakReference<>(context);
    this.fileListViewModel = fileListViewModel;
    this.fileOperationsViewModel = fileOperationsViewModel;
    this.uiState = uiState;
  }

  public DialogController(
      @NonNull Context context,
      @NonNull ShareReceiverViewModel viewModel,
      @NonNull FileBrowserUIState uiState) {
    this.contextRef = new WeakReference<>(context);
    // For ShareReceiverActivity, we do not need file list or operations view models.
    // Instead, we only need the ShareReceiverViewModel and the UI state.
    this.fileListViewModel = null;
    this.fileOperationsViewModel = null;
    this.uiState = uiState;
    LogUtils.d("DialogController", "Created for ShareReceiverActivity");
  }

  /**
   * Shows a dialog with options for a file.
   *
   * @param file The file to show options for
   */
  public void showFileOptionsDialog(@NonNull SmbFileItem file) {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing file options dialog for: " + file.getName());

    // Store the selected file in the UI state
    uiState.setSelectedFile(file);

    String[] options;
    boolean isVideo = false;
    if (file.isDirectory()) {
      // Check if this folder already has a sync config
      boolean hasSyncConfig = folderSyncCallback != null && folderSyncCallback.hasSyncConfig(file);
      if (hasSyncConfig) {
        // While the folder syncs, offer to stop the sync instead of "Sync Now" (#41)
        boolean running = folderSyncCallback.isSyncRunning(file);
        boolean paused = folderSyncCallback.isSyncPaused(file);
        options =
            new String[] {
              context.getString(R.string.download),
              context.getString(R.string.rename),
              context.getString(R.string.delete),
              context.getString(
                  paused ? R.string.sync_resume : running ? R.string.sync_stop : R.string.sync_now),
              context.getString(R.string.sync_edit_option),
              context.getString(R.string.sync_remove_option)
            };
      } else {
        options =
            new String[] {
              context.getString(R.string.download),
              context.getString(R.string.rename),
              context.getString(R.string.delete),
              context.getString(R.string.sync_folder_option)
            };
      }
    } else {
      isVideo = EnhancedFileUtils.isVideoFile(file.getName());
      if (isVideo) {
        options =
            new String[] {
              context.getString(R.string.open_file),
              context.getString(R.string.open_stream),
              context.getString(R.string.download),
              context.getString(R.string.rename),
              context.getString(R.string.delete)
            };
      } else {
        options =
            new String[] {
              context.getString(R.string.open_file),
              context.getString(R.string.download),
              context.getString(R.string.rename),
              context.getString(R.string.delete)
            };
      }
    }

    final boolean streamOption = isVideo;
    new MaterialAlertDialogBuilder(context)
        .setTitle(file.getName())
        .setItems(
            options,
            (dialog, which) -> {
              if (!file.isDirectory()) {
                if (which == 0) {
                  // Open file
                  if (fileOpenCallback != null) {
                    fileOpenCallback.onOpenRequested(file);
                  }
                  return;
                }
                if (streamOption && which == 1) {
                  // Stream video directly to an external player
                  if (fileOpenCallback != null) {
                    fileOpenCallback.onStreamRequested(file);
                  }
                  return;
                }
              }
              int adjustedWhich = file.isDirectory() ? which : which - (streamOption ? 2 : 1);
              switch (adjustedWhich) {
                case 0: // Download
                  if (fileOperationCallback != null) {
                    fileOperationCallback.onDownloadRequested(file);
                  }
                  break;
                case 1: // Rename
                  // First request the rename operation through the requester
                  if (fileOperationRequester != null) {
                    fileOperationRequester.requestFileRename(file);
                  }
                  // Then show the rename dialog
                  showRenameFileDialog(file);
                  break;
                case 2: // Delete
                  // Request the delete operation through the requester
                  // The requester will show the confirmation dialog
                  if (fileOperationRequester != null) {
                    fileOperationRequester.requestFileDeletion(file);
                  }
                  break;
                case 3: // Sync now or setup (only for directories)
                  if (folderSyncCallback != null) {
                    boolean hasSync = folderSyncCallback.hasSyncConfig(file);
                    if (hasSync && folderSyncCallback.isSyncPaused(file)) {
                      folderSyncCallback.onResumeSyncRequested(file);
                    } else if (hasSync && folderSyncCallback.isSyncRunning(file)) {
                      folderSyncCallback.onStopSyncRequested(file);
                    } else if (hasSync) {
                      folderSyncCallback.onSyncNowRequested(file);
                    } else {
                      folderSyncCallback.onSetupSyncRequested(file);
                    }
                  }
                  break;
                case 4: // Sync edit (only for directories with sync)
                  if (folderSyncCallback != null) {
                    folderSyncCallback.onEditSyncRequested(file);
                  }
                  break;
                case 5: // Sync remove (only for directories with sync)
                  if (folderSyncCallback != null) {
                    folderSyncCallback.onRemoveSyncRequested(file);
                  }
                  break;
              }
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  /**
   * Shows a dialog with options for multiple selected files.
   *
   * @param selectedItems The list of selected files
   */
  public void showMultiSelectOptionsDialog(@NonNull List<SmbFileItem> selectedItems) {
    Context context = getContext();
    if (context == null || selectedItems.isEmpty()) return;

    LogUtils.d(
        "DialogController",
        "Showing multi-select options dialog for " + selectedItems.size() + " items");

    // Check if folders are in the selection
    boolean hasFolders = false;
    for (SmbFileItem item : selectedItems) {
      if (item.isDirectory()) {
        hasFolders = true;
        break;
      }
    }

    String downloadLabel = context.getString(R.string.download);
    String deleteLabel = context.getString(R.string.delete);
    if (hasFolders) {
      String folderHint = context.getString(R.string.multi_download_includes_folders);
      downloadLabel += "\n" + folderHint;
    }

    String[] options = new String[] {downloadLabel, deleteLabel};

    new MaterialAlertDialogBuilder(context)
        .setTitle(context.getString(R.string.multi_select_options))
        .setItems(
            options,
            (dialog, which) -> {
              if (multiSelectCallback != null) {
                switch (which) {
                  case 0: // Download
                    multiSelectCallback.onMultiDownloadRequested(selectedItems);
                    break;
                  case 1: // Delete
                    multiSelectCallback.onMultiDeleteRequested(selectedItems);
                    break;
                }
              }
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  private static final String INPUT_RENAME = "rename";
  private static final String INPUT_CREATE_FOLDER = "create_folder";
  private static final String KEY_KIND = "kind";
  private static final String KEY_TEXT = "text";
  private static final String KEY_NAME = "name";
  private static final String KEY_PATH = "path";
  private static final String KEY_IS_DIRECTORY = "is_directory";

  /** The open rename or create-folder dialog, to keep its input across a rotation. */
  @Nullable private DialogHelper.InputDialog openInputDialog;

  @Nullable private String openInputDialogKind;
  @Nullable private SmbFileItem openInputDialogFile;

  /**
   * Saves an open rename or create-folder dialog with the text typed so far, and closes it. The
   * activity is recreated on rotation, which would otherwise close the dialog and lose the input.
   *
   * @return the saved dialog, or {@code null} if none is open
   */
  @Nullable
  public android.os.Bundle saveOpenInputDialog() {
    DialogHelper.InputDialog open = openInputDialog;
    if (open == null || !open.isShowing() || openInputDialogKind == null) {
      return null;
    }
    android.os.Bundle state = new android.os.Bundle();
    state.putString(KEY_KIND, openInputDialogKind);
    state.putString(KEY_TEXT, open.text());
    if (openInputDialogFile != null) {
      state.putString(KEY_NAME, openInputDialogFile.getName());
      state.putString(KEY_PATH, openInputDialogFile.getPath());
      state.putBoolean(KEY_IS_DIRECTORY, openInputDialogFile.isDirectory());
    }
    open.dialog.dismiss();
    openInputDialog = null;
    return state;
  }

  /** Opens a dialog saved by {@link #saveOpenInputDialog()} again, with its text. */
  public void restoreOpenInputDialog(@Nullable android.os.Bundle state) {
    if (state == null) return;
    String text = state.getString(KEY_TEXT, "");
    if (INPUT_CREATE_FOLDER.equals(state.getString(KEY_KIND))) {
      showCreateFolderDialog(text);
    } else if (INPUT_RENAME.equals(state.getString(KEY_KIND))) {
      String name = state.getString(KEY_NAME);
      String path = state.getString(KEY_PATH);
      if (name == null || path == null) return;
      SmbFileItem file =
          new SmbFileItem(
              name,
              path,
              state.getBoolean(KEY_IS_DIRECTORY)
                  ? SmbFileItem.Type.DIRECTORY
                  : SmbFileItem.Type.FILE,
              0,
              new java.util.Date());
      if (fileOperationRequester != null) {
        fileOperationRequester.requestFileRename(file);
      }
      showRenameFileDialog(file, text);
    }
  }

  /**
   * Shows a dialog to rename a file.
   *
   * @param file The file to rename
   */
  public void showRenameFileDialog(@NonNull SmbFileItem file) {
    showRenameFileDialog(file, file.getName());
  }

  /** Shows the rename dialog with the given text in its field. */
  private void showRenameFileDialog(@NonNull SmbFileItem file, @NonNull String text) {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing rename file dialog for: " + file.getName());
    openInputDialogFile = file;
    openInputDialogKind = INPUT_RENAME;
    openInputDialog =
        DialogHelper.showRenameDialog(
            context,
            file.getName(),
            text,
            newName -> {
              if (newName != null && !newName.isEmpty()) {
                // The requestFileRename method has already been called before showing this dialog
                // Now we just need to perform the actual rename operation
                fileOperationsViewModel.renameFile(file, newName, createRenameCallback());
              }
            });
  }

  /**
   * Shows a confirmation dialog for file deletion.
   *
   * @param file The file to delete
   */
  public void showDeleteFileConfirmationDialog(@NonNull SmbFileItem file) {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d(
        "DialogController", "Showing delete file confirmation dialog for: " + file.getName());
    // A folder is deleted with all its contents: say so
    boolean folder = file.isDirectory();
    DialogHelper.showConfirmationDialog(
        context,
        context.getString(
            folder ? R.string.delete_folder_dialog_title : R.string.delete_file_dialog_title),
        context.getString(
            folder ? R.string.confirm_delete_folder : R.string.confirm_delete_file, file.getName()),
        (dialog, which) -> deleteFileWithFeedback(file));
  }

  /**
   * Deletes a file with feedback. Uses UserFeedbackProvider if available, falls back to
   * DialogHelper for backward compatibility.
   *
   * @param file The file to delete
   */
  private void deleteFileWithFeedback(SmbFileItem file) {
    LogUtils.d("DialogController", "Deleting file with feedback: " + file.getName());
    fileOperationsViewModel.deleteFile(
        file,
        (success, message) -> {
          Context context = getContext();
          if (context == null) return;

          if (success) {
            if (userFeedbackProvider != null) {
              userFeedbackProvider.showSuccess(context.getString(R.string.delete_success));
            } else {
              de.schliweb.sambalite.ui.utils.UIHelper.with((Activity) context)
                  .message(context.getString(R.string.delete_success))
                  .success()
                  .show();
            }
          } else {
            if (userFeedbackProvider != null) {
              userFeedbackProvider.showError(context.getString(R.string.delete_error), message);
            } else {
              DialogHelper.showErrorDialog(
                  context, context.getString(R.string.delete_error), message);
            }
          }
        });
  }

  /** Shows a dialog to create a new folder. */
  public void showCreateFolderDialog() {
    showCreateFolderDialog("");
  }

  /** Shows the create folder dialog with the given text in its field. */
  private void showCreateFolderDialog(@NonNull String text) {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing create folder dialog");
    openInputDialogFile = null;
    openInputDialogKind = INPUT_CREATE_FOLDER;
    openInputDialog =
        DialogHelper.showInputDialog(
            context,
            context.getString(R.string.create_folder),
            context.getString(R.string.create_folder_dialog_title),
            context.getString(R.string.folder_name),
            text,
            folderName -> {
              if (folderName != null && !folderName.isEmpty()) {
                fileOperationsViewModel.createFolder(folderName, createFolderCallback());
              }
            });
  }

  /** Shows a dialog for sorting files. */
  public void showSortDialog() {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing sort dialog");

    View dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_sort, null);
    RadioGroup sortGroup = dialogView.findViewById(R.id.sort_type_radio_group);
    RadioGroup directionGroup = dialogView.findViewById(R.id.sort_direction_radio_group);
    CompoundButton ascendingButton = dialogView.findViewById(R.id.radio_ascending);
    CompoundButton descendingButton = dialogView.findViewById(R.id.radio_descending);
    CompoundButton directoriesFirstCheckbox =
        dialogView.findViewById(R.id.directories_first_checkbox);
    CompoundButton showHiddenFilesCheckbox =
        dialogView.findViewById(R.id.show_hidden_files_checkbox);
    CompoundButton showThumbnailsCheckbox = dialogView.findViewById(R.id.show_thumbnails_checkbox);

    // Set initial values
    FileSortOption currentSortOption = fileListViewModel.getSortOption().getValue();
    SortDirection currentSortDirection = fileListViewModel.getSortDirection().getValue();
    boolean directoriesFirst =
        Boolean.TRUE.equals(fileListViewModel.getDirectoriesFirst().getValue());
    boolean showHiddenFiles =
        Boolean.TRUE.equals(fileListViewModel.getShowHiddenFiles().getValue());
    boolean showThumbnails = Boolean.TRUE.equals(fileListViewModel.getShowThumbnails().getValue());

    if (currentSortOption == FileSortOption.NAME) {
      sortGroup.check(R.id.radio_name);
    } else if (currentSortOption == FileSortOption.DATE) {
      sortGroup.check(R.id.radio_date);
    } else if (currentSortOption == FileSortOption.SIZE) {
      sortGroup.check(R.id.radio_size);
    }

    // The direction is labelled for the selected criterion (A–Z, newest first, ...); choosing
    // another criterion starts with its usual direction
    applyDirectionLabels(ascendingButton, descendingButton, sortOptionFor(sortGroup));
    directionGroup.check(
        currentSortDirection == SortDirection.DESCENDING
            ? R.id.radio_descending
            : R.id.radio_ascending);
    sortGroup.setOnCheckedChangeListener(
        (group, checkedId) -> {
          FileSortOption option = sortOptionFor(sortGroup);
          applyDirectionLabels(ascendingButton, descendingButton, option);
          directionGroup.check(
              option.getDefaultDirection() == SortDirection.DESCENDING
                  ? R.id.radio_descending
                  : R.id.radio_ascending);
        });

    directoriesFirstCheckbox.setChecked(directoriesFirst);
    showHiddenFilesCheckbox.setChecked(showHiddenFiles);
    showThumbnailsCheckbox.setChecked(showThumbnails);

    new MaterialAlertDialogBuilder(context)
        .setView(dialogView)
        .setPositiveButton(
            R.string.ok,
            (dialog, which) -> {
              FileSortOption sortOption = sortOptionFor(sortGroup);
              SortDirection sortDirection =
                  directionGroup.getCheckedRadioButtonId() == R.id.radio_descending
                      ? SortDirection.DESCENDING
                      : SortDirection.ASCENDING;

              // Apply sort settings
              fileListViewModel.setSortDirection(sortDirection);
              fileListViewModel.setSortOption(sortOption);
              fileListViewModel.setDirectoriesFirst(directoriesFirstCheckbox.isChecked());
              fileListViewModel.setShowHiddenFiles(showHiddenFilesCheckbox.isChecked());
              fileListViewModel.setShowThumbnails(showThumbnailsCheckbox.isChecked());
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  /** Returns the sort option checked in the sort dialog. */
  private static FileSortOption sortOptionFor(RadioGroup sortGroup) {
    int checkedId = sortGroup.getCheckedRadioButtonId();
    if (checkedId == R.id.radio_date) {
      return FileSortOption.DATE;
    } else if (checkedId == R.id.radio_size) {
      return FileSortOption.SIZE;
    }
    return FileSortOption.NAME;
  }

  /** Labels the direction buttons of the sort dialog for the given sort option. */
  private static void applyDirectionLabels(
      CompoundButton ascendingButton, CompoundButton descendingButton, FileSortOption option) {
    if (option == FileSortOption.DATE) {
      ascendingButton.setText(R.string.sort_date_ascending);
      descendingButton.setText(R.string.sort_date_descending);
    } else if (option == FileSortOption.SIZE) {
      ascendingButton.setText(R.string.sort_size_ascending);
      descendingButton.setText(R.string.sort_size_descending);
    } else {
      ascendingButton.setText(R.string.sort_name_ascending);
      descendingButton.setText(R.string.sort_name_descending);
    }
  }

  /** Shows a dialog for searching files. */
  public void showSearchDialog() {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing search dialog");
    DialogHelper.showSearchDialog(
        context,
        (query, searchType, includeSubfolders) -> {
          if (query != null && !query.isEmpty()) {
            if (searchCallback != null) {
              searchCallback.onSearchRequested(query, searchType, includeSubfolders);
            }
          }
        });
  }

  /** Shows the "New" dialog: create a folder, upload files or upload folder contents. */
  public void showUploadOptionsDialog() {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing new/upload options dialog");

    String[] options =
        new String[] {
          context.getString(R.string.create_folder),
          context.getString(R.string.upload_files),
          context.getString(R.string.zip_download_folder)
        };

    new MaterialAlertDialogBuilder(context)
        .setTitle(R.string.new_item)
        .setItems(
            options,
            (dialog, which) -> {
              switch (which) {
                case 0: // Create folder
                  showCreateFolderDialog();
                  break;
                case 1: // Upload file
                  // First request the file upload operation through the requester
                  if (fileOperationRequester != null) {
                    fileOperationRequester.requestFileUpload();
                  }
                  // Then call the callback to handle the actual upload
                  if (uploadCallback != null) {
                    uploadCallback.onFileUploadRequested();
                  }
                  break;
                case 2: // Upload folder contents
                  // First request the folder contents upload operation through the requester
                  if (fileOperationRequester != null) {
                    fileOperationRequester.requestFolderContentsUpload();
                  }
                  // Then call the callback to handle the actual upload
                  if (uploadCallback != null) {
                    uploadCallback.onFolderContentsUploadRequested();
                  }
                  break;
              }
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }

  /**
   * Creates a callback for rename operations. Uses UserFeedbackProvider if available, falls back to
   * DialogHelper for backward compatibility.
   *
   * @return The callback
   */
  private FileOperationCallbacks.RenameFileCallback createRenameCallback() {
    return (success, message) -> {
      Context context = getContext();
      if (context == null) return;

      if (success) {
        if (userFeedbackProvider != null) {
          userFeedbackProvider.showSuccess(context.getString(R.string.rename_success));
        } else {
          de.schliweb.sambalite.ui.utils.UIHelper.with((Activity) context)
              .message(context.getString(R.string.rename_success))
              .success()
              .show();
        }
      } else {
        if (userFeedbackProvider != null) {
          userFeedbackProvider.showError(context.getString(R.string.rename_error), message);
        } else {
          DialogHelper.showErrorDialog(context, context.getString(R.string.rename_error), message);
        }
      }
    };
  }

  /**
   * Creates a callback for folder creation operations. Uses UserFeedbackProvider if available,
   * falls back to DialogHelper for backward compatibility.
   *
   * @return The callback
   */
  private FileOperationCallbacks.CreateFolderCallback createFolderCallback() {
    return (success, message) -> {
      Context context = getContext();
      if (context == null) return;

      if (success) {
        if (userFeedbackProvider != null) {
          userFeedbackProvider.showSuccess(context.getString(R.string.folder_created));
        } else {
          de.schliweb.sambalite.ui.utils.UIHelper.with((Activity) context)
              .message(context.getString(R.string.folder_created))
              .success()
              .show();
        }
      } else {
        if (userFeedbackProvider != null) {
          userFeedbackProvider.showError(
              context.getString(R.string.folder_creation_error), message);
        } else {
          DialogHelper.showErrorDialog(
              context, context.getString(R.string.folder_creation_error), message);
        }
      }
    };
  }

  /** Shows a dialog when no target folder is set for sharing. */
  public void showNeedsTargetFolderDialog() {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing needs target folder dialog");
    DialogHelper.showNeedsTargetFolderDialog(
        context,
        () -> {
          Context ctx = getContext();
          if (ctx == null) return;
          // Navigate to MainActivity to select folder
          Intent intent = new Intent(ctx, MainActivity.class);
          ctx.startActivity(intent);
          ((Activity) ctx).finish();
        },
        () -> {
          Context ctx = getContext();
          if (ctx == null) return;
          // Cancel and finish
          ((Activity) ctx).finish();
        });
  }

  /**
   * Shows a confirmation dialog before uploading shared files.
   *
   * @param fileCount Number of files to upload
   * @param targetFolder Target folder for upload
   * @param onUpload Callback when user confirms upload
   * @param onCancel Callback when user cancels upload
   */
  public void showShareUploadConfirmationDialog(
      int fileCount,
      @NonNull String targetFolder,
      @Nullable Runnable onUpload,
      @Nullable Runnable onCancel) {
    showShareUploadConfirmationDialog(fileCount, targetFolder, onUpload, null, onCancel);
  }

  /**
   * Shows a confirmation dialog before uploading shared files with an optional folder change
   * button.
   *
   * @param fileCount Number of files to upload
   * @param targetFolder Target folder for upload
   * @param onUpload Callback when user confirms upload
   * @param onChangeFolder Callback when user wants to change the target folder (may be null)
   * @param onCancel Callback when user cancels upload
   */
  public void showShareUploadConfirmationDialog(
      int fileCount,
      @NonNull String targetFolder,
      @NonNull Runnable onUpload,
      @NonNull Runnable onChangeFolder,
      @NonNull Runnable onCancel) {
    showShareUploadConfirmationDialog(
        fileCount, targetFolder, null, onUpload, onChangeFolder, onCancel);
  }

  /**
   * Shows the share upload confirmation dialog with an optional hint below the message.
   *
   * @param hint Additional text, e.g. that the shared files stay accessible only while the app is
   *     open, or {@code null}
   */
  public void showShareUploadConfirmationDialog(
      int fileCount,
      @NonNull String targetFolder,
      @Nullable String hint,
      @NonNull Runnable onUpload,
      @Nullable Runnable onChangeFolder,
      @NonNull Runnable onCancel) {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing share upload confirmation dialog with custom cancel");
    DialogHelper.showShareUploadConfirmationDialog(
        context, fileCount, targetFolder, hint, onUpload, onChangeFolder, onCancel);
  }

  /**
   * Shows a dialog after successful uploads with option to view uploaded files.
   *
   * @param uploadedCount Number of successfully uploaded files
   * @param totalCount Total number of files attempted
   * @param failedCount Number of failed uploads
   * @param onViewFiles Callback when user wants to view uploaded files
   */
  public void showUploadCompleteDialog(
      int uploadedCount, int totalCount, int failedCount, @Nullable Runnable onViewFiles) {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing upload complete dialog");
    DialogHelper.showUploadCompleteDialog(
        context,
        uploadedCount,
        totalCount,
        failedCount,
        onViewFiles,
        () -> {
          Context ctx = getContext();
          if (ctx == null) return;
          // Close and finish
          ((Activity) ctx).finish();
        });
  }

  /**
   * Shows a dialog when a file already exists during upload.
   *
   * @param fileName Name of the existing file
   * @param onOverwrite Callback when user chooses to overwrite
   * @param onCancel Callback when user cancels
   */
  public void showFileExistsDialog(
      @NonNull String fileName, @NonNull Runnable onOverwrite, @NonNull Runnable onCancel) {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing file exists dialog for: " + fileName);
    DialogHelper.showFileExistsDialog(context, fileName, onOverwrite, onCancel);
  }

  /** Callback for opening a file with an external app. */
  public interface FileOpenCallback {
    void onOpenRequested(@NonNull SmbFileItem file);

    /** Called when a video file should be streamed to an external player. */
    void onStreamRequested(@NonNull SmbFileItem file);
  }

  /** Callback for multi-select file operations. */
  public interface MultiSelectCallback {
    void onMultiDownloadRequested(@NonNull List<SmbFileItem> files);

    void onMultiDeleteRequested(@NonNull List<SmbFileItem> files);
  }

  /** Callback for file operations. */
  public interface FileOperationCallback {
    /**
     * Called when a download is requested.
     *
     * @param file The file to download
     */
    void onDownloadRequested(@NonNull SmbFileItem file);
  }

  /** Callback for search operations. */
  public interface SearchCallback {
    /**
     * Called when a search is requested.
     *
     * @param query The search query
     * @param searchType The type of items to search for (0=all, 1=files only, 2=folders only)
     * @param includeSubfolders Whether to include subfolders in the search
     */
    void onSearchRequested(@NonNull String query, int searchType, boolean includeSubfolders);
  }

  /** Callback for upload operations. */
  public interface UploadCallback {
    /** Called when a file upload is requested. */
    void onFileUploadRequested();

    /** Called when a folder contents upload is requested. */
    void onFolderContentsUploadRequested();
  }

  /** Callback interface for folder-level sync operations from the context menu. */
  public interface FolderSyncCallback {
    /** Called when the user wants to set up sync for a folder. */
    void onSetupSyncRequested(@NonNull SmbFileItem folder);

    /** Called when the user wants to sync a folder immediately. */
    void onSyncNowRequested(@NonNull SmbFileItem folder);

    /** Called when the user wants to edit sync for a folder. */
    void onEditSyncRequested(@NonNull SmbFileItem folder);

    /** Called when the user wants to remove sync from a folder. */
    void onRemoveSyncRequested(@NonNull SmbFileItem folder);

    /** Checks if the given folder already has a sync configuration. */
    boolean hasSyncConfig(@NonNull SmbFileItem folder);

    /** Checks if the sync of the given folder is paused. */
    default boolean isSyncPaused(@NonNull SmbFileItem folder) {
      return false;
    }

    /** Called when the user wants to resume the paused sync of a folder. */
    default void onResumeSyncRequested(@NonNull SmbFileItem folder) {}

    /** Checks if the sync of the given folder is running right now. */
    default boolean isSyncRunning(@NonNull SmbFileItem folder) {
      return false;
    }

    /** Called when the user wants to stop the running sync of a folder. */
    default void onStopSyncRequested(@NonNull SmbFileItem folder) {}
  }

  public interface SyncSetupCallback {
    /**
     * Called when sync setup is confirmed with the selected parameters.
     *
     * @param direction the sync direction
     * @param intervalMinutes the sync interval in minutes
     * @param remotePath the remote path
     */
    void onSyncSetupRequested(
        @NonNull SyncDirection direction,
        int intervalMinutes,
        @NonNull String remotePath,
        boolean wifiOnly,
        boolean mirror,
        boolean mirrorUseTrash);

    /** Called when the user wants to select a local folder for sync. */
    void onSyncFolderPickRequested();
  }

  /**
   * Shows the sync setup dialog.
   *
   * @param currentRemotePath the current remote path to pre-fill
   */
  public void showSyncSetupDialog(@NonNull String currentRemotePath) {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing sync setup dialog");

    // A new setup starts without a local folder and is never an edit; a folder picked in an
    // earlier, cancelled dialog must not be saved with this one.
    uiState.clearSyncSetup();

    View dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_sync_setup, null);

    RadioGroup directionGroup = dialogView.findViewById(R.id.sync_direction_group);
    Spinner intervalSpinner = dialogView.findViewById(R.id.sync_interval_spinner);
    com.google.android.material.materialswitch.MaterialSwitch wifiOnlySwitch =
        dialogView.findViewById(R.id.sync_wifi_only_switch);
    com.google.android.material.materialswitch.MaterialSwitch mirrorSwitch =
        dialogView.findViewById(R.id.sync_mirror_switch);
    TextView mirrorWarning = dialogView.findViewById(R.id.sync_mirror_warning);
    View mirrorTrashRow = dialogView.findViewById(R.id.sync_mirror_trash_row);
    View mirrorTrashHint = dialogView.findViewById(R.id.sync_mirror_trash_hint);
    com.google.android.material.materialswitch.MaterialSwitch mirrorTrashSwitch =
        dialogView.findViewById(R.id.sync_mirror_use_trash_switch);
    TextView remotePathField = dialogView.findViewById(R.id.sync_remote_path);
    TextView folderDisplay = dialogView.findViewById(R.id.sync_local_folder_display);
    View selectFolderButton = dialogView.findViewById(R.id.sync_select_folder_button);

    // Mirror warning + trash row are only meaningful for one-way mirror; visibility follows state.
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
    directionGroup.setOnCheckedChangeListener((g, id) -> updateMirrorWarning.run());
    updateMirrorWarning.run();

    // Pre-fill remote path and make it non-editable
    if (currentRemotePath != null && !currentRemotePath.isEmpty()) {
      remotePathField.setText(currentRemotePath);
    }
    remotePathField.setEnabled(false);

    // Setup interval spinner
    String[] intervalLabels = {
      context.getString(R.string.sync_interval_manual),
      context.getString(R.string.sync_interval_15min),
      context.getString(R.string.sync_interval_30min),
      context.getString(R.string.sync_interval_1h),
      context.getString(R.string.sync_interval_6h),
      context.getString(R.string.sync_interval_12h),
      context.getString(R.string.sync_interval_24h)
    };
    int[] intervalValues = {0, 15, 30, 60, 360, 720, 1440};

    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(context, android.R.layout.simple_spinner_item, intervalLabels);
    adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
    intervalSpinner.setAdapter(adapter);
    intervalSpinner.setSelection(3); // Default: Every hour

    // Folder picker button
    selectFolderButton.setOnClickListener(
        v -> {
          if (syncSetupCallback != null) {
            syncSetupCallback.onSyncFolderPickRequested();
          }
        });

    // Store reference to folder display for updating from outside
    uiState.setSyncFolderDisplay(folderDisplay);

    // The layout carries its own header ("Set Up Folder Sync"), so the dialog has no extra title.
    new MaterialAlertDialogBuilder(context)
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

              // Get remote path
              String remotePath = remotePathField.getText().toString().trim();

              if (syncSetupCallback != null) {
                syncSetupCallback.onSyncSetupRequested(
                    direction, intervalMinutes, remotePath, wifiOnly, mirror, mirrorUseTrash);
              }
            })
        .setNegativeButton(R.string.cancel, (dialog, which) -> uiState.clearSyncSetup())
        .setOnCancelListener(dialog -> uiState.clearSyncSetup())
        .show();
  }

  /**
   * Shows the sync edit dialog with pre-filled values from an existing config.
   *
   * @param config the existing sync configuration to edit
   */
  public void showSyncEditDialog(@NonNull SyncConfig config) {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing sync edit dialog for config: " + config.getId());

    View dialogView = LayoutInflater.from(context).inflate(R.layout.dialog_sync_setup, null);

    RadioGroup directionGroup = dialogView.findViewById(R.id.sync_direction_group);
    Spinner intervalSpinner = dialogView.findViewById(R.id.sync_interval_spinner);
    com.google.android.material.materialswitch.MaterialSwitch wifiOnlySwitch =
        dialogView.findViewById(R.id.sync_wifi_only_switch);
    com.google.android.material.materialswitch.MaterialSwitch mirrorSwitch =
        dialogView.findViewById(R.id.sync_mirror_switch);
    TextView mirrorWarning = dialogView.findViewById(R.id.sync_mirror_warning);
    View mirrorTrashRow = dialogView.findViewById(R.id.sync_mirror_trash_row);
    View mirrorTrashHint = dialogView.findViewById(R.id.sync_mirror_trash_hint);
    com.google.android.material.materialswitch.MaterialSwitch mirrorTrashSwitch =
        dialogView.findViewById(R.id.sync_mirror_use_trash_switch);
    TextView remotePathField = dialogView.findViewById(R.id.sync_remote_path);
    TextView folderDisplay = dialogView.findViewById(R.id.sync_local_folder_display);
    View selectFolderButton = dialogView.findViewById(R.id.sync_select_folder_button);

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
    directionGroup.setOnCheckedChangeListener((g, id) -> updateMirrorWarning.run());

    // Pre-fill remote path and make it non-editable in edit mode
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
      context.getString(R.string.sync_interval_manual),
      context.getString(R.string.sync_interval_15min),
      context.getString(R.string.sync_interval_30min),
      context.getString(R.string.sync_interval_1h),
      context.getString(R.string.sync_interval_6h),
      context.getString(R.string.sync_interval_12h),
      context.getString(R.string.sync_interval_24h)
    };
    int[] intervalValues = {0, 15, 30, 60, 360, 720, 1440};

    ArrayAdapter<String> adapter =
        new ArrayAdapter<>(context, android.R.layout.simple_spinner_item, intervalLabels);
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

    // Pre-fill mirror
    mirrorSwitch.setChecked(config.isMirror());
    mirrorTrashSwitch.setChecked(config.isMirrorUseTrash());
    updateMirrorWarning.run();

    // Pre-fill local folder display
    if (config.getLocalFolderDisplayName() != null
        && !config.getLocalFolderDisplayName().isEmpty()) {
      folderDisplay.setText(config.getLocalFolderDisplayName());
    }
    if (config.getLocalFolderUri() != null) {
      uiState.setSyncFolderUri(android.net.Uri.parse(config.getLocalFolderUri()));
      uiState.setSyncFolderDisplayName(config.getLocalFolderDisplayName());
    }

    // Folder picker button
    selectFolderButton.setOnClickListener(
        v -> {
          if (syncSetupCallback != null) {
            syncSetupCallback.onSyncFolderPickRequested();
          }
        });

    // Store reference to folder display for updating from outside
    uiState.setSyncFolderDisplay(folderDisplay);

    TextView dialogTitle = dialogView.findViewById(R.id.sync_dialog_title);
    dialogTitle.setText(R.string.sync_edit_option);

    new MaterialAlertDialogBuilder(context)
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

              // Get remote path
              String remotePath = remotePathField.getText().toString().trim();

              if (syncSetupCallback != null) {
                syncSetupCallback.onSyncSetupRequested(
                    direction, intervalMinutes, remotePath, wifiOnly, mirror, mirrorUseTrash);
              }
            })
        // Clear editing state so the config is not changed on cancel, back or outside tap
        .setNegativeButton(R.string.cancel, (dialog, which) -> uiState.clearSyncSetup())
        .setOnCancelListener(dialog -> uiState.clearSyncSetup())
        .show();
  }

  /**
   * Shows a dialog to manage existing sync configurations.
   *
   * @param configs the list of sync configurations
   * @param onDelete callback when a config should be deleted
   * @param onToggle callback when a config should be enabled/disabled
   * @param onSyncNow callback when immediate sync is requested
   */
  public void showManageSyncConfigsDialog(
      @NonNull java.util.List<SyncConfig> configs,
      @NonNull java.util.function.Consumer<String> onDelete,
      @NonNull java.util.function.BiConsumer<String, Boolean> onToggle,
      @NonNull Runnable onSyncNow) {
    Context context = getContext();
    if (context == null) return;

    LogUtils.d("DialogController", "Showing manage sync configs dialog");

    if (configs.isEmpty()) {
      new MaterialAlertDialogBuilder(context)
          .setTitle(R.string.sync_manage_title)
          .setMessage(R.string.sync_no_configs)
          .setPositiveButton(R.string.ok, null)
          .show();
      return;
    }

    String[] items = new String[configs.size()];
    for (int i = 0; i < configs.size(); i++) {
      SyncConfig config = configs.get(i);
      String status =
          config.isEnabled()
              ? context.getString(R.string.sync_enabled)
              : context.getString(R.string.sync_disabled);
      String lastSync =
          config.getLastSyncTimestamp() > 0
              ? android.text.format.DateFormat.format(
                      "yyyy-MM-dd HH:mm", config.getLastSyncTimestamp())
                  .toString()
              : context.getString(R.string.sync_never);
      items[i] =
          config.getLocalFolderDisplayName()
              + " → "
              + config.getRemotePath()
              + "\n"
              + status
              + " | "
              + context.getString(R.string.sync_last_sync, lastSync);
    }

    new MaterialAlertDialogBuilder(context)
        .setTitle(R.string.sync_manage_title)
        .setItems(
            items,
            (dialog, which) -> {
              SyncConfig selected = configs.get(which);
              showSyncConfigOptionsDialog(selected, onDelete, onToggle);
            })
        .setNeutralButton(
            R.string.sync_now,
            (dialog, which) -> {
              if (onSyncNow != null) onSyncNow.run();
            })
        .setNegativeButton(R.string.close, null)
        .show();
  }

  /** Shows options for a single sync configuration. */
  private void showSyncConfigOptionsDialog(
      SyncConfig config,
      java.util.function.Consumer<String> onDelete,
      java.util.function.BiConsumer<String, Boolean> onToggle) {
    Context context = getContext();
    if (context == null) return;

    String toggleLabel =
        config.isEnabled()
            ? context.getString(R.string.sync_disabled)
            : context.getString(R.string.sync_enabled);
    String[] options = {toggleLabel, context.getString(R.string.delete)};

    new MaterialAlertDialogBuilder(context)
        .setTitle(config.getLocalFolderDisplayName())
        .setItems(
            options,
            (dialog, which) -> {
              switch (which) {
                case 0: // Toggle
                  if (onToggle != null) {
                    onToggle.accept(config.getId(), !config.isEnabled());
                  }
                  break;
                case 1: // Delete
                  if (onDelete != null) {
                    onDelete.accept(config.getId());
                  }
                  break;
              }
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }
}
