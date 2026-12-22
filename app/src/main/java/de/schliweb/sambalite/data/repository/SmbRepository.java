/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.data.repository;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import de.schliweb.sambalite.data.background.BackgroundSmbManager;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.model.SmbFileItem;
import java.io.File;
import java.util.List;
import java.util.function.Consumer;

/** Repository interface for SMB operations. */
public interface SmbRepository {

  /**
   * Searches for files matching the query, calling the consumer for each result as it is found.
   * This streaming variant is used by the SearchWorker to write results to the database
   * incrementally.
   *
   * @param connection The SMB connection to use
   * @param path The path to search in
   * @param query The search query (supports wildcards)
   * @param searchType The type of items to search for (0=all, 1=files only, 2=folders only)
   * @param includeSubfolders Whether to include subfolders in the search
   * @param onResult Consumer called for each matching item
   * @throws Exception if an error occurs during the search
   */
  void searchFilesStreaming(
      @NonNull SmbConnection connection,
      @NonNull String path,
      @NonNull String query,
      int searchType,
      boolean includeSubfolders,
      @NonNull Consumer<SmbFileItem> onResult)
      throws Exception;

  /**
   * Cancels any ongoing download operation. This method should be called when a user wants to stop
   * a download in progress.
   */
  void cancelDownload();

  /**
   * Cancels any ongoing upload operation. This method should be called when a user wants to stop an
   * upload in progress.
   */
  void cancelUpload();

  /**
   * Tests a connection to an SMB server.
   *
   * @param connection The connection to test
   * @return true if the connection is successful, false otherwise
   * @throws Exception if an error occurs during the connection test
   */
  boolean testConnection(@NonNull SmbConnection connection) throws Exception;

  /**
   * Describes the negotiated protocol and encryption of the connection, e.g. "SMB 3.1.1,
   * AES-256-GCM".
   *
   * @param connection The connection to describe
   * @return the description
   * @throws Exception if an error occurs while connecting
   */
  @NonNull
  String getConnectionSecurityInfo(@NonNull SmbConnection connection) throws Exception;

  /**
   * Lists files and directories in the specified path.
   *
   * @param connection The SMB connection to use
   * @param path The path to list (null or empty for root)
   * @return A list of SmbFileItem objects representing files and directories
   * @throws Exception if an error occurs during the listing
   */
  @NonNull
  List<SmbFileItem> listFiles(@NonNull SmbConnection connection, @NonNull String path)
      throws Exception;

  /**
   * Gets the file item representing the specified path (file or directory). This is faster than
   * listing a directory if only metadata for a specific path is needed.
   *
   * @param connection The SMB connection to use
   * @param path The path to get information for
   * @return The SmbFileItem representing the path, or null if not found
   * @throws Exception if an error occurs during the operation
   */
  @Nullable
  SmbFileItem getFileItem(@NonNull SmbConnection connection, @NonNull String path) throws Exception;

  /**
   * Reads a range of bytes from a remote file.
   *
   * @param connection The SMB connection to use
   * @param remotePath The path to the file on the SMB server
   * @param offset The offset in the file to start reading from
   * @param length The number of bytes to read
   * @return A byte array containing the read data
   * @throws Exception if an error occurs during reading
   */
  byte[] readRange(
      @NonNull SmbConnection connection, @NonNull String remotePath, long offset, int length)
      throws Exception;

  /**
   * Reads the complete content of a remote file into memory using a single file handle. This is
   * significantly faster than repeated {@link #readRange} calls because the remote file is opened
   * only once.
   *
   * @param connection The SMB connection to use
   * @param remotePath The path to the file on the SMB server
   * @param maxBytes The maximum allowed file size in bytes (values &lt;= 0 disable the check)
   * @return A byte array containing the complete file content
   * @throws Exception if an error occurs during reading or the file exceeds maxBytes
   */
  byte[] readFileBytes(@NonNull SmbConnection connection, @NonNull String remotePath, long maxBytes)
      throws Exception;

  /**
   * Opens a long-lived read-only stream for a remote file. The stream supports reads at arbitrary
   * offsets, which media players use for seeking, and keeps the SMB share busy until it is closed.
   *
   * @param connection The SMB connection to use
   * @param remotePath The path to the file on the SMB server
   * @return the open stream handle
   * @throws Exception if the connection, authentication or file open fails
   */
  @NonNull
  SmbFileStream openFileStream(@NonNull SmbConnection connection, @NonNull String remotePath)
      throws Exception;

  /**
   * Downloads a file from the SMB server.
   *
   * @param connection The SMB connection to use
   * @param remotePath The path to the file on the SMB server
   * @param localFile The local file to save the downloaded file to
   * @throws Exception if an error occurs during the download
   */
  void downloadFile(
      @NonNull SmbConnection connection, @NonNull String remotePath, @NonNull File localFile)
      throws Exception;

  /**
   * Uploads a file to the SMB server.
   *
   * @param connection The SMB connection to use
   * @param localFile The local file to upload
   * @param remotePath The path on the SMB server to upload the file to
   * @throws Exception if an error occurs during the upload
   */
  void uploadFile(
      @NonNull SmbConnection connection, @NonNull File localFile, @NonNull String remotePath)
      throws Exception;

  /**
   * Uploads a file to the SMB server with progress tracking.
   *
   * @param connection The SMB connection to use
   * @param localFile The local file to upload
   * @param remotePath The path on the SMB server to upload the file to
   * @param progressCallback The callback to report progress updates
   * @throws Exception if an error occurs during the upload
   */
  void uploadFileWithProgress(
      @NonNull SmbConnection connection,
      @NonNull File localFile,
      @NonNull String remotePath,
      @Nullable BackgroundSmbManager.ProgressCallback progressCallback)
      throws Exception;

  /**
   * Downloads a file from the SMB server using a local file path.
   *
   * @param connection The SMB connection to use
   * @param remotePath The path to the file on the SMB server
   * @param localFilePath The path to the local file to save the downloaded file to
   * @throws Exception if an error occurs during the download
   */
  void downloadFile(
      @NonNull SmbConnection connection, @NonNull String remotePath, @NonNull String localFilePath)
      throws Exception;

  /**
   * Deletes a file or directory on the SMB server.
   *
   * @param connection The SMB connection to use
   * @param path The path to the file or directory to delete
   * @throws Exception if an error occurs during the deletion
   */
  void deleteFile(@NonNull SmbConnection connection, @NonNull String path) throws Exception;

  /**
   * Like {@link #deleteFile(SmbConnection, String)}, reporting the running number of removed files
   * and folders while a folder tree is deleted.
   *
   * @param connection The SMB connection to use
   * @param path The path to the file or directory to delete
   * @param onEntryDeleted receives the count after each removed entry (on a worker thread), or null
   * @throws Exception if an error occurs during the deletion
   */
  default void deleteFile(
      @NonNull SmbConnection connection,
      @NonNull String path,
      @Nullable java.util.function.IntConsumer onEntryDeleted)
      throws Exception {
    deleteFile(connection, path);
  }

  /**
   * Deletes multiple files on the SMB server using a single connection. This avoids opening a new
   * SMB session for each file, which can cause issues with SMB server-side directory caching and
   * oplocks when deleting many files in quick succession.
   *
   * @param connection the SMB connection to use
   * @param paths the list of file paths to delete
   * @return a list of paths that failed to delete (empty if all succeeded)
   * @throws Exception if the connection itself fails
   */
  @NonNull
  java.util.List<String> deleteFiles(
      @NonNull SmbConnection connection, @NonNull java.util.List<String> paths) throws Exception;

  /**
   * Like {@link #deleteFiles(SmbConnection, java.util.List)}, but reports each finished item and
   * stops starting new ones once {@code progress} reports a cancellation. Items not started because
   * of the cancellation count as neither deleted nor failed.
   *
   * @param connection the SMB connection to use
   * @param paths the list of file paths to delete
   * @param progress receives the outcome of each item and is asked for cancellation, may be null
   * @return a list of paths that failed to delete
   * @throws Exception if the connection itself fails
   */
  @NonNull
  default java.util.List<String> deleteFiles(
      @NonNull SmbConnection connection,
      @NonNull java.util.List<String> paths,
      @androidx.annotation.Nullable BatchDeleteProgress progress)
      throws Exception {
    return deleteFiles(connection, paths);
  }

  /** Progress and cancellation of a batch delete. */
  interface BatchDeleteProgress {
    /** Returns true once the user cancelled; items not started yet are then skipped. */
    boolean isCancelled();

    /**
     * Called when an item has been processed.
     *
     * @param path the share-relative path of the item
     * @param deleted whether it was deleted
     */
    void onItemDone(@NonNull String path, boolean deleted);
  }

  /**
   * Renames a file or directory on the SMB server.
   *
   * @param connection The SMB connection to use
   * @param oldPath The current path of the file or directory
   * @param newName The new name for the file or directory
   * @throws Exception if an error occurs during the rename
   */
  void renameFile(
      @NonNull SmbConnection connection, @NonNull String oldPath, @NonNull String newName)
      throws Exception;

  /**
   * Creates a new directory on the SMB server.
   *
   * @param connection The SMB connection to use
   * @param path The path where the new directory should be created
   * @param name The name of the new directory
   * @throws Exception if an error occurs during directory creation
   */
  void createDirectory(
      @NonNull SmbConnection connection, @NonNull String path, @NonNull String name)
      throws Exception;

  /**
   * Checks if a file exists on the SMB server.
   *
   * @param connection The SMB connection to use
   * @param path The path to the file on the SMB server
   * @return true if the file exists, false otherwise
   * @throws Exception if an error occurs during the check
   */
  boolean fileExists(@NonNull SmbConnection connection, @NonNull String path) throws Exception;

  /**
   * Checks if a folder exists on the SMB server.
   *
   * @param connection The SMB connection to use
   * @param path The share-relative path to the folder on the SMB server
   * @return true if the folder exists, false otherwise
   * @throws Exception if an error occurs during the check
   */
  boolean folderExists(@NonNull SmbConnection connection, @NonNull String path) throws Exception;

  /**
   * Returns the size of a remote file in bytes.
   *
   * @param connection The SMB connection to use
   * @param path The path to the file on the SMB server
   * @return the file size in bytes, or -1 if the file does not exist or an error occurs
   */
  long getRemoteFileSize(@NonNull SmbConnection connection, @NonNull String path);

  /**
   * Lists available shares on the SMB server.
   *
   * <p>Asks the server for the disk shares it publishes to this user (srvsvc {@code
   * NetrShareEnum}). Servers that do not answer that call are probed for common share names
   * instead, which can miss custom names.
   *
   * @param connection The SMB connection to use (only server, username, password, domain are
   *     needed)
   * @return A list of share names available on the server
   * @throws Exception if an error occurs during the share listing
   */
  @NonNull
  List<String> listShares(@NonNull SmbConnection connection) throws Exception;

  /**
   * Downloads a folder from the SMB server.
   *
   * @param connection The SMB connection to use
   * @param remotePath The path to the folder on the SMB server
   * @param localFolder The local folder to save the downloaded folder to
   * @throws Exception if an error occurs during the download
   */
  void downloadFolder(
      @NonNull SmbConnection connection,
      @NonNull String remotePath,
      @NonNull java.io.File localFolder)
      throws Exception;

  /**
   * Downloads a folder from the SMB server with progress tracking.
   *
   * @param connection The SMB connection to use
   * @param remotePath The path to the folder on the SMB server
   * @param localFolder The local folder to save the downloaded folder to
   * @param progressCallback The callback to report progress updates
   * @throws Exception if an error occurs during the download
   */
  void downloadFolderWithProgress(
      @NonNull SmbConnection connection,
      @NonNull String remotePath,
      @NonNull java.io.File localFolder,
      @Nullable BackgroundSmbManager.MultiFileProgressCallback progressCallback)
      throws Exception;

  /**
   * Downloads a file from the SMB server with progress tracking.
   *
   * @param connection The SMB connection to use
   * @param remotePath The path to the file on the SMB server
   * @param localFile The local file to save the downloaded file to
   * @param progressCallback The callback to report progress updates
   * @throws Exception if an error occurs during the download
   */
  void downloadFileWithProgress(
      @NonNull SmbConnection connection,
      @NonNull String remotePath,
      @NonNull java.io.File localFile,
      @Nullable BackgroundSmbManager.ProgressCallback progressCallback)
      throws Exception;

  /** Closes all active connections and sessions in the repository. */
  void closeConnections();
}
