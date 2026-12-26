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

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.sync.SyncDirection;
import de.schliweb.sambalite.ui.utils.UIHelper;
import de.schliweb.sambalite.util.EnhancedFileUtils;
import de.schliweb.sambalite.util.LogUtils;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import lombok.Getter;

/** Adapter for displaying SMB files and directories in a RecyclerView. */
public class FileAdapter extends RecyclerView.Adapter<FileAdapter.FileViewHolder> {

  @Getter List<SmbFileItem> files = new ArrayList<>();
  OnFileClickListener listener;
  OnFileOptionsClickListener optionsClickListener;
  OnFileLongClickListener longClickListener;
  boolean showParentDirectory = false;

  /** Whether each row shows the folder it lies in; used for search results. */
  private boolean showLocation = false;

  // Selection support (minimal UI highlight via itemView.setActivated)
  boolean selectionMode = false;
  java.util.Set<String> selectedPaths = new java.util.HashSet<>();

  // Sync direction markers: maps folder path to its SyncDirection
  Map<String, SyncDirection> syncDirections = new HashMap<>();

  // Active upload paths: remote paths of files currently being uploaded
  java.util.Set<String> activeUploadPaths = new java.util.HashSet<>();
  // Active download paths: remote paths of files currently being downloaded
  java.util.Set<String> activeDownloadPaths = new java.util.HashSet<>();

  // Thumbnail manager for loading image previews
  @Nullable ThumbnailManager thumbnailManager;
  boolean showThumbnails = false;

  // Background executor for DiffUtil calculations to avoid blocking the main thread
  private final ExecutorService diffExecutor = Executors.newSingleThreadExecutor();
  private final Handler mainHandler = new Handler(Looper.getMainLooper());

  /**
   * Tracks the ID of the latest scheduled update to ensure that only the most recent results are
   * applied.
   */
  private long latestUpdateId = 0;

  public void shutdown() {
    diffExecutor.shutdownNow();
    LogUtils.d("FileAdapter", "DiffExecutor shutdown");
  }

  /**
   * Updates the list of files using DiffUtil on a background thread.
   *
   * @param files The new list of files
   */
  public void setFiles(@NonNull List<SmbFileItem> files) {
    setFiles(files, null);
  }

  /**
   * Updates the list of files using DiffUtil on a background thread.
   *
   * @param files The new list of files
   * @param onApplied Runs on the main thread once the new list is shown; skipped if a newer list
   *     replaced it in the meantime
   */
  @SuppressWarnings("ThreadPriorityCheck")
  public void setFiles(@NonNull List<SmbFileItem> files, @Nullable Runnable onApplied) {
    if (diffExecutor.isShutdown()) {
      // Late update after the screen was closed (delayed callback, LiveData): nothing to show
      LogUtils.d("FileAdapter", "Ignoring setFiles after shutdown");
      return;
    }
    final long updateId = ++latestUpdateId;
    int size = files != null ? files.size() : 0;
    LogUtils.d(
        "FileAdapter", "Scheduling DiffUtil for " + size + " items (updateId=" + updateId + ")");
    final List<SmbFileItem> newFiles = files != null ? new ArrayList<>(files) : new ArrayList<>();
    final List<SmbFileItem> oldFiles = new ArrayList<>(this.files);

    diffExecutor.execute(
        () -> {
          // Ensure lower priority for background diff calculation
          Thread.currentThread().setPriority(Thread.NORM_PRIORITY - 1);
          final DiffUtil.DiffResult result =
              DiffUtil.calculateDiff(new FileDiffCallback(oldFiles, newFiles));
          mainHandler.post(
              () -> {
                if (updateId == latestUpdateId) {
                  this.files = newFiles;
                  result.dispatchUpdatesTo(this);
                  LogUtils.d("FileAdapter", "Applied updateId=" + updateId);
                  if (onApplied != null) {
                    onApplied.run();
                  }
                } else {
                  LogUtils.d(
                      "FileAdapter",
                      "Discarded updateId="
                          + updateId
                          + " (stale, current is "
                          + latestUpdateId
                          + ")");
                }
              });
        });
  }

  /**
   * Shows the folder of each entry below its details, for search results whose entries come from
   * different folders.
   *
   * @param showLocation true to show the folder
   */
  public void setShowLocation(boolean showLocation) {
    if (this.showLocation == showLocation) {
      return;
    }
    this.showLocation = showLocation;
    notifyItemRangeChanged(0, getItemCount());
  }

  /**
   * The folder of a share-relative path, as shown below a search result: {@code /} for the share
   * root, otherwise {@code /folder/subfolder}.
   *
   * @param path the entry's path relative to the share, e.g. {@code Photos/2026/IMG_1.jpg}
   * @return the folder of the entry
   */
  static String locationOf(@Nullable String path) {
    if (path == null) {
      return "/";
    }
    String p = path.replace('\\', '/');
    while (p.endsWith("/")) {
      p = p.substring(0, p.length() - 1);
    }
    while (p.startsWith("/")) {
      p = p.substring(1);
    }
    int last = p.lastIndexOf('/');
    return last <= 0 ? "/" : "/" + p.substring(0, last);
  }

  /**
   * Sets whether to show a parent directory item at the top of the list.
   *
   * @param showParentDirectory True to show parent directory, false otherwise
   */
  public void setShowParentDirectory(boolean showParentDirectory) {
    mainHandler.post(
        () -> {
          LogUtils.d("FileAdapter", "Setting showParentDirectory: " + showParentDirectory);
          boolean oldValue = this.showParentDirectory;
          this.showParentDirectory = showParentDirectory;
          if (oldValue != showParentDirectory) {
            if (showParentDirectory) {
              notifyItemInserted(0);
            } else {
              notifyItemRemoved(0);
            }
          }
        });
  }

  /**
   * Sets the click listener for files.
   *
   * @param listener The listener to set
   */
  public void setOnFileClickListener(@Nullable OnFileClickListener listener) {
    LogUtils.d("FileAdapter", "Setting file click listener");
    this.listener = listener;
  }

  /**
   * Sets the options click listener for files.
   *
   * @param listener The listener to set
   */
  public void setOnFileOptionsClickListener(@Nullable OnFileOptionsClickListener listener) {
    LogUtils.d("FileAdapter", "Setting file options click listener");
    this.optionsClickListener = listener;
  }

  /**
   * Sets the long-click listener for files.
   *
   * @param listener The long-click listener to set
   */
  public void setOnFileLongClickListener(@Nullable OnFileLongClickListener listener) {
    LogUtils.d("FileAdapter", "Setting file long click listener");
    this.longClickListener = listener;
  }

  /** Enables or disables selection mode (affects highlighting only). */
  public void setSelectionMode(boolean enabled) {
    if (this.selectionMode != enabled) {
      this.selectionMode = enabled;
      notifyItemRangeChanged(0, getItemCount());
    }
  }

  /**
   * Notifies the adapter that a file item has changed, e.g., its thumbnail was updated.
   *
   * @param remotePath The remote path of the file
   */
  public void notifyFileItemChanged(@NonNull String remotePath) {
    for (int i = 0; i < files.size(); i++) {
      if (files.get(i).getPath().equals(remotePath)) {
        notifyItemChanged(showParentDirectory ? i + 1 : i);
        break;
      }
    }
  }

  /** Updates the selected paths used for highlighting. */
  public void setSelectedPaths(@NonNull java.util.Set<String> selectedPaths) {
    this.selectedPaths = selectedPaths != null ? selectedPaths : new java.util.HashSet<>();
    notifyItemRangeChanged(0, getItemCount());
  }

  /**
   * Sets the sync direction markers for folders.
   *
   * @param syncDirections Map of folder paths to their SyncDirection
   */
  public void setSyncDirections(@NonNull Map<String, SyncDirection> syncDirections) {
    this.syncDirections = syncDirections != null ? syncDirections : new HashMap<>();
    notifyItemRangeChanged(0, getItemCount());
  }

  /**
   * Sets the active upload paths for transfer indicators.
   *
   * @param paths Set of remote paths currently being uploaded
   */
  public void setActiveUploadPaths(@NonNull java.util.Set<String> paths) {
    java.util.Set<String> newPaths = paths != null ? paths : new java.util.HashSet<>();
    java.util.Set<String> oldPaths = this.activeUploadPaths;
    this.activeUploadPaths = newPaths;
    // Only notify items whose upload status actually changed
    for (int i = 0; i < files.size(); i++) {
      String filePath = files.get(i).getPath();
      boolean wasActive = oldPaths.contains(filePath);
      boolean isActive = newPaths.contains(filePath);
      if (wasActive != isActive) {
        int adapterPos = showParentDirectory ? i + 1 : i;
        notifyItemChanged(adapterPos);
      }
    }
  }

  /**
   * Sets the thumbnail manager for loading image previews.
   *
   * @param thumbnailManager The thumbnail manager instance
   */
  public void setThumbnailManager(@Nullable ThumbnailManager thumbnailManager) {
    this.thumbnailManager = thumbnailManager;
  }

  /**
   * Sets whether thumbnails should be shown.
   *
   * @param showThumbnails Whether to show thumbnails
   */
  public void setShowThumbnails(boolean showThumbnails) {
    if (this.showThumbnails != showThumbnails) {
      this.showThumbnails = showThumbnails;
      notifyItemRangeChanged(0, getItemCount());
    }
  }

  /**
   * Sets the active download paths for transfer indicators.
   *
   * @param paths Set of remote paths currently being downloaded
   */
  public void setActiveDownloadPaths(@NonNull java.util.Set<String> paths) {
    java.util.Set<String> newPaths = paths != null ? paths : new java.util.HashSet<>();
    java.util.Set<String> oldPaths = this.activeDownloadPaths;
    this.activeDownloadPaths = newPaths;
    // Only notify items whose download status actually changed
    for (int i = 0; i < files.size(); i++) {
      String filePath = files.get(i).getPath();
      boolean wasActive = oldPaths.contains(filePath);
      boolean isActive = newPaths.contains(filePath);
      if (wasActive != isActive) {
        int adapterPos = showParentDirectory ? i + 1 : i;
        notifyItemChanged(adapterPos);
      }
    }
  }

  @NonNull
  @Override
  public FileViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
    LogUtils.d("FileAdapter", "Creating new file view holder");
    View view = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_file, parent, false);
    return new FileViewHolder(view);
  }

  @Override
  public void onBindViewHolder(@NonNull FileViewHolder holder, int position) {
    LogUtils.d("FileAdapter", "Binding file at position: " + position);
    if (showParentDirectory && position == 0) {
      // Parent directory item
      LogUtils.d("FileAdapter", "Binding parent directory item");
      holder.bind(null);
    } else {
      // Regular file or directory
      int filePosition = showParentDirectory ? position - 1 : position;
      SmbFileItem file = files.get(filePosition);
      LogUtils.d(
          "FileAdapter",
          "Binding file at adjusted position "
              + filePosition
              + ": "
              + file.getName()
              + ", isDirectory: "
              + file.isDirectory());
      holder.bind(file);
    }
  }

  /**
   * Returns the adapter position of the directory with the given name, counting the parent
   * directory row if it is shown.
   *
   * @param name the directory name
   * @return the adapter position, or -1 if the list has no such directory
   */
  public int getDirectoryPosition(@NonNull String name) {
    for (int i = 0; i < files.size(); i++) {
      SmbFileItem file = files.get(i);
      if (file.isDirectory() && name.equals(file.getName())) {
        return showParentDirectory ? i + 1 : i;
      }
    }
    return -1;
  }

  @Override
  public int getItemCount() {
    int count = files.size() + (showParentDirectory ? 1 : 0);
    LogUtils.d(
        "FileAdapter",
        "Getting item count: "
            + count
            + " (files: "
            + files.size()
            + ", showParentDirectory: "
            + showParentDirectory
            + ")");
    return count;
  }

  /**
   * Returns the appropriate icon resource ID for a file based on its extension.
   *
   * @param filename The name of the file
   * @return Resource ID for the appropriate icon
   */
  int getFileIcon(String filename) {
    if (filename == null) {
      return R.drawable.ic_file;
    }

    String extension = EnhancedFileUtils.getFileExtension(filename).toLowerCase(Locale.ROOT);

    switch (extension) {
      case "pdf":
        return R.drawable.ic_picture_as_pdf;
      case "txt":
      case "md":
      case "log":
      case "doc":
      case "docx":
      case "odt":
        return R.drawable.ic_description;
      case "jpg":
      case "jpeg":
      case "png":
      case "gif":
      case "bmp":
      case "webp":
      case "heic":
      case "heif":
      case "avif":
      case "tif":
      case "tiff":
      case "svg":
      case "dng":
        return R.drawable.ic_image;
      case "mp4":
      case "avi":
      case "mkv":
      case "mov":
      case "wmv":
      case "webm":
      case "m4v":
      case "3gp":
      case "mpg":
      case "mpeg":
      case "ts":
        return R.drawable.ic_movie;
      case "mp3":
      case "wav":
      case "flac":
      case "ogg":
      case "m4a":
      case "aac":
      case "opus":
      case "wma":
      case "aiff":
        return R.drawable.ic_music_note;
      case "zip":
      case "rar":
      case "7z":
      case "tar":
      case "gz":
        return R.drawable.ic_archive;
      case "xls":
      case "xlsx":
      case "ods":
        return R.drawable.ic_table_chart;
      case "ppt":
      case "pptx":
      case "odp":
        return R.drawable.ic_slideshow;
      case "exe":
      case "msi":
      case "deb":
      case "rpm":
      case "apk":
        return R.drawable.ic_apps;
      default:
        return R.drawable.ic_file;
    }
  }

  /** Interface for file click events. */
  public interface OnFileClickListener {
    void onFileClick(@NonNull SmbFileItem file);

    void onParentDirectoryClick();
  }

  /** Interface for file options button click events. */
  public interface OnFileOptionsClickListener {
    void onFileOptionsClick(@NonNull SmbFileItem file);
  }

  /** Interface for long-click events on files. */
  public interface OnFileLongClickListener {
    void onFileLongClick(@NonNull SmbFileItem file);
  }

  /** ViewHolder for a file item. */
  class FileViewHolder extends RecyclerView.ViewHolder {

    private final ImageView iconView;
    private final MaterialCardView iconContainer;
    private final TextView nameView;
    private final TextView dateView;
    private final TextView sizeView;
    private final View metaSeparator;
    private final TextView locationView;
    private final ImageButton moreOptionsButton;
    private final MaterialCardView rootCard;
    private final View syncIndicator;
    private final ImageView syncIndicatorIcon;
    private final View transferIndicator;
    private final ImageView transferIndicatorIcon;

    FileViewHolder(@NonNull View itemView) {
      super(itemView);
      iconView = itemView.findViewById(R.id.file_icon);
      iconContainer = itemView.findViewById(R.id.icon_container);
      nameView = itemView.findViewById(R.id.file_name);
      dateView = itemView.findViewById(R.id.file_date);
      sizeView = itemView.findViewById(R.id.file_size);
      metaSeparator = itemView.findViewById(R.id.file_meta_separator);
      locationView = itemView.findViewById(R.id.file_location);
      moreOptionsButton = itemView.findViewById(R.id.more_options);
      rootCard = (itemView instanceof MaterialCardView matched) ? matched : null;
      syncIndicator = itemView.findViewById(R.id.sync_indicator);
      syncIndicatorIcon = itemView.findViewById(R.id.sync_indicator_icon);
      transferIndicator = itemView.findViewById(R.id.transfer_indicator);
      transferIndicatorIcon = itemView.findViewById(R.id.transfer_indicator_icon);

      itemView.setOnClickListener(
          v -> {
            int position = getBindingAdapterPosition();
            LogUtils.d("FileAdapter", "File item clicked at position: " + position);
            if (position != RecyclerView.NO_POSITION && listener != null) {
              if (showParentDirectory && position == 0) {
                // Parent directory clicked
                LogUtils.d("FileAdapter", "Parent directory clicked, notifying listener");
                listener.onParentDirectoryClick();
              } else {
                // Regular file or directory clicked
                int filePosition = showParentDirectory ? position - 1 : position;
                SmbFileItem file = files.get(filePosition);
                LogUtils.d(
                    "FileAdapter",
                    "File clicked at adjusted position "
                        + filePosition
                        + ": "
                        + file.getName()
                        + ", isDirectory: "
                        + file.isDirectory());
                // A tap on a file opens its actions (rename, delete, ...), which must not run
                // while the file is being transferred; folders still open
                if (!file.isDirectory() && blockedByTransfer(v, file)) {
                  return;
                }
                listener.onFileClick(file);
              }
            } else {
              LogUtils.d("FileAdapter", "Click ignored: position invalid or no listener");
            }
          });

      itemView.setOnLongClickListener(
          v -> {
            int position = getBindingAdapterPosition();
            LogUtils.d("FileAdapter", "File item long-clicked at position: " + position);
            if (position != RecyclerView.NO_POSITION && longClickListener != null) {
              if (showParentDirectory && position == 0) {
                // Ignore long press on parent directory
                return true;
              } else {
                int filePosition = showParentDirectory ? position - 1 : position;
                SmbFileItem file = files.get(filePosition);
                if (blockedByTransfer(v, file)) {
                  return true;
                }
                longClickListener.onFileLongClick(file);
                return true;
              }
            }
            return false;
          });

      moreOptionsButton.setOnClickListener(
          v -> {
            int position = getBindingAdapterPosition();
            LogUtils.d("FileAdapter", "More options clicked at position: " + position);
            if (position != RecyclerView.NO_POSITION && optionsClickListener != null) {
              if (showParentDirectory && position == 0) {
                // Parent directory - no options menu
                LogUtils.d("FileAdapter", "More options ignored for parent directory");
              } else {
                // Regular file or directory
                int filePosition = showParentDirectory ? position - 1 : position;
                SmbFileItem file = files.get(filePosition);
                LogUtils.d(
                    "FileAdapter",
                    "File options clicked at adjusted position "
                        + filePosition
                        + ": "
                        + file.getName());
                if (!blockedByTransfer(v, file)) {
                  optionsClickListener.onFileOptionsClick(file);
                }
              }
            } else {
              LogUtils.d("FileAdapter", "Options click ignored: position invalid or no listener");
            }
          });
    }

    /**
     * Whether actions on the entry must wait because it is being uploaded or downloaded right now;
     * tells the user so.
     *
     * @param v the tapped view, for the message
     * @param file the entry
     * @return true if the action is blocked
     */
    private boolean blockedByTransfer(View v, SmbFileItem file) {
      String path = file.getPath();
      if (path == null) {
        return false;
      }
      int message;
      if (activeUploadPaths.contains(path)) {
        message = R.string.file_upload_in_progress;
      } else if (activeDownloadPaths.contains(path)) {
        message = R.string.file_download_in_progress;
      } else {
        return false;
      }
      LogUtils.d("FileAdapter", "Action blocked during transfer: " + file.getName());
      if (v.getContext() instanceof Activity activity) {
        UIHelper.showInfo(activity, v.getContext().getString(message));
      }
      return true;
    }

    void bind(SmbFileItem file) {
      if (file == null) {
        // Parent directory
        LogUtils.d("FileAdapter", "Binding parent directory item");
        iconView.setImageResource(R.drawable.ic_arrow_upward);
        nameView.setText(R.string.parent_directory);
        dateView.setText("");
        sizeView.setText("");
        if (metaSeparator != null) {
          metaSeparator.setVisibility(View.GONE);
        }
        if (locationView != null) {
          locationView.setVisibility(View.GONE);
        }
        if (syncIndicator != null) {
          syncIndicator.setVisibility(View.GONE);
        }
        if (transferIndicator != null) {
          transferIndicator.setVisibility(View.GONE);
        }
        return;
      }

      LogUtils.d(
          "FileAdapter",
          "Binding file: " + file.getName() + ", isDirectory: " + file.isDirectory());

      // Set icon based on file type, with thumbnail support for images
      boolean isThumbnail =
          showThumbnails
              && thumbnailManager != null
              && !file.isDirectory()
              && ThumbnailManager.isThumbnailSupported(file.getName())
              && file.getPath() != null;

      if (isThumbnail) {
        LogUtils.d("FileAdapter", "Loading thumbnail for: " + file.getName());
        // Expand ImageView to fill the container for thumbnails
        ViewGroup.LayoutParams lp = iconView.getLayoutParams();
        lp.width = ViewGroup.LayoutParams.MATCH_PARENT;
        lp.height = ViewGroup.LayoutParams.MATCH_PARENT;
        iconView.setLayoutParams(lp);
        iconView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iconView.setImageTintList(null);
        if (iconContainer != null) {
          iconContainer.setCardBackgroundColor(android.graphics.Color.TRANSPARENT);
        }
        int fallbackIcon = getFileIcon(file.getName());
        thumbnailManager.loadThumbnail(
            file.getPath(),
            file.getSize(),
            file.getLastModified() != null ? file.getLastModified().getTime() : 0L,
            iconView,
            fallbackIcon);
      } else {
        // A thumbnail still on its way for this row's former file must not replace the icon
        ThumbnailManager.release(iconView);
        // Restore default icon layout
        float density = itemView.getContext().getResources().getDisplayMetrics().density;
        int iconSizePx = (int) (24 * density);
        ViewGroup.LayoutParams lp = iconView.getLayoutParams();
        lp.width = iconSizePx;
        lp.height = iconSizePx;
        iconView.setLayoutParams(lp);
        iconView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iconView.setImageTintList(
            android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(
                    iconView,
                    com.google.android.material.R.attr.colorOnPrimaryContainer,
                    android.graphics.Color.BLACK)));
        if (iconContainer != null) {
          iconContainer.setCardBackgroundColor(
              MaterialColors.getColor(
                  iconContainer,
                  com.google.android.material.R.attr.colorPrimaryContainer,
                  android.graphics.Color.LTGRAY));
        }
        iconView.setTag(null);
        if (file.isDirectory()) {
          LogUtils.d("FileAdapter", "Setting directory icon for: " + file.getName());
          iconView.setImageResource(R.drawable.ic_folder);
        } else {
          LogUtils.d("FileAdapter", "Setting file icon for: " + file.getName());
          iconView.setImageResource(getFileIcon(file.getName()));
        }
      }

      // Set file name
      nameView.setText(file.getName());

      // Set file date
      if (file.getLastModified() != null) {
        // Medium date in the user's locale and date settings, e.g. "Oct 31, 2026" or "31.10.2026"
        String formattedDate =
            DateFormat.getMediumDateFormat(itemView.getContext()).format(file.getLastModified());
        LogUtils.d("FileAdapter", "Setting date for " + file.getName() + ": " + formattedDate);
        dateView.setText(formattedDate);
      } else {
        LogUtils.d("FileAdapter", "No date available for: " + file.getName());
        dateView.setText("");
      }

      // Set file size (only for files, not directories)
      if (file.isFile()) {
        String formattedSize = Formatter.formatFileSize(itemView.getContext(), file.getSize());
        LogUtils.d("FileAdapter", "Setting size for " + file.getName() + ": " + formattedSize);
        sizeView.setText(formattedSize);
      } else {
        LogUtils.d("FileAdapter", "No size for directory: " + file.getName());
        sizeView.setText("");
      }

      // The dot separates date and size; folders have no size, so it would dangle
      if (metaSeparator != null) {
        boolean both = dateView.getText().length() > 0 && sizeView.getText().length() > 0;
        metaSeparator.setVisibility(both ? View.VISIBLE : View.GONE);
      }

      if (locationView != null) {
        if (showLocation) {
          locationView.setText(locationOf(file.getPath()));
          locationView.setVisibility(View.VISIBLE);
        } else {
          locationView.setVisibility(View.GONE);
        }
      }

      // Show sync direction indicator
      if (syncIndicator != null && syncIndicatorIcon != null) {
        String filePath = file.getPath();
        LogUtils.d(
            "FileAdapter",
            "Sync check for '"
                + file.getName()
                + "': filePath='"
                + filePath
                + "', syncDirections.size="
                + syncDirections.size()
                + ", keys="
                + syncDirections.keySet());
        SyncDirection direction = syncDirections.get(filePath);
        if (direction == null && filePath != null && !filePath.endsWith("/")) {
          direction = syncDirections.get(filePath + "/");
          LogUtils.d(
              "FileAdapter", "Retry with trailing slash: '" + filePath + "/' -> " + direction);
        }
        if (direction != null) {
          LogUtils.d("FileAdapter", "MATCH FOUND for '" + filePath + "': direction=" + direction);
          syncIndicator.setVisibility(View.VISIBLE);
          switch (direction) {
            case LOCAL_TO_REMOTE:
              syncIndicatorIcon.setImageResource(R.drawable.ic_sync_upload);
              break;
            case REMOTE_TO_LOCAL:
              syncIndicatorIcon.setImageResource(R.drawable.ic_sync_download);
              break;
            case BIDIRECTIONAL:
              syncIndicatorIcon.setImageResource(R.drawable.ic_sync_bidirectional);
              break;
          }
        } else {
          syncIndicator.setVisibility(View.GONE);
        }
      }

      // Show transfer indicator for uploads and downloads
      if (transferIndicator != null) {
        String filePath = file.getPath();
        boolean isUploading = filePath != null && activeUploadPaths.contains(filePath);
        boolean isDownloading = filePath != null && activeDownloadPaths.contains(filePath);
        if (isUploading || isDownloading) {
          transferIndicator.setVisibility(View.VISIBLE);
          if (transferIndicatorIcon != null) {
            transferIndicatorIcon.setImageResource(R.drawable.ic_sync_active);
          }
        } else {
          transferIndicator.setVisibility(View.GONE);
        }
      }

      // Enhanced visual selection highlight for multi-select
      boolean selected = selectionMode && selectedPaths.contains(file.getPath());
      itemView.setActivated(selected);

      // Show selection indicator
      /*if (selectionIndicator != null) {
          selectionIndicator.setVisibility(selected ? View.VISIBLE : View.GONE);
      }*/

      // Change card background color to make selection more prominent
      if (rootCard != null) {
        int bgColor =
            MaterialColors.getColor(
                itemView,
                selected
                    ? com.google.android.material.R.attr.colorSecondaryContainer
                    : com.google.android.material.R.attr.colorSurface);
        rootCard.setCardBackgroundColor(bgColor);
      }
    }
  }
}
