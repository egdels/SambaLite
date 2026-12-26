/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.transfer.db;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.LiveData;
import androidx.room.Dao;
import androidx.room.Insert;
import androidx.room.Query;
import androidx.room.Update;
import java.util.List;

/** Data Access Object for {@link PendingTransfer} entities. */
@Dao
public interface PendingTransferDao {

  /**
   * Observes transfers for the queue UI (active + recently completed within 1 hour). Limited to
   * avoid CursorWindow overflow on large queues. Open transfers come in the order the worker runs
   * them; completed ones newest first, so that the limit drops the oldest ones.
   */
  @Query(
      "SELECT * FROM pending_transfer WHERE status NOT IN ('CANCELLED')"
          + " AND (status != 'COMPLETED' OR updated_at > :cutoff)"
          + " ORDER BY CASE status"
          + "   WHEN 'ACTIVE' THEN 0"
          + "   WHEN 'PENDING' THEN 1"
          + "   WHEN 'FAILED' THEN 2"
          + "   WHEN 'COMPLETED' THEN 3"
          + "   ELSE 4 END,"
          + " CASE WHEN status = 'COMPLETED' THEN -updated_at ELSE 0 END,"
          + " sort_order, created_at"
          + " LIMIT 500")
  @NonNull
  LiveData<List<PendingTransfer>> observeActiveTransfers(long cutoff);

  /** Observes the count of transfers with PENDING status (for stats display). */
  @Query("SELECT COUNT(*) FROM pending_transfer WHERE status = 'PENDING'")
  @NonNull
  LiveData<Integer> observePendingStatusCount();

  /** Observes the count of transfers with ACTIVE status (for stats display). */
  @Query("SELECT COUNT(*) FROM pending_transfer WHERE status = 'ACTIVE'")
  @NonNull
  LiveData<Integer> observeActiveStatusCount();

  /** Observes the count of completed transfers within the cutoff (for stats display). */
  @Query(
      "SELECT COUNT(*) FROM pending_transfer WHERE status = 'COMPLETED' AND updated_at > :cutoff")
  @NonNull
  LiveData<Integer> observeCompletedStatusCount(long cutoff);

  /** Observes the count of transfers with FAILED status (for stats display). */
  @Query("SELECT COUNT(*) FROM pending_transfer WHERE status = 'FAILED'")
  @NonNull
  LiveData<Integer> observeFailedStatusCount();

  /** Observes the total count of non-cancelled transfers (for queue info display). */
  @Query(
      "SELECT COUNT(*) FROM pending_transfer WHERE status NOT IN ('CANCELLED')"
          + " AND (status != 'COMPLETED' OR updated_at > :cutoff)")
  @NonNull
  LiveData<Integer> observeTotalActiveCount(long cutoff);

  /** Observes all transfers belonging to a specific batch. */
  @Query("SELECT * FROM pending_transfer WHERE batch_id = :batchId ORDER BY sort_order")
  @NonNull
  LiveData<List<PendingTransfer>> observeBatch(@NonNull String batchId);

  /** Returns the next transfer to process (PENDING or retryable FAILED). */
  @Query(
      "SELECT * FROM pending_transfer WHERE status IN ('PENDING', 'FAILED')"
          + " AND retry_count < max_retries ORDER BY sort_order, created_at LIMIT 1")
  @Nullable
  PendingTransfer getNextPending();

  /** Returns all pending transfers for a given connection (for Connection-Reuse batching). */
  @Query(
      "SELECT * FROM pending_transfer WHERE connection_id = :connectionId"
          + " AND status IN ('PENDING', 'FAILED') AND retry_count < max_retries"
          + " ORDER BY sort_order, created_at")
  @NonNull
  List<PendingTransfer> getPendingForConnection(@NonNull String connectionId);

  /** Returns distinct connection IDs that have pending work. */
  @Query(
      "SELECT DISTINCT connection_id FROM pending_transfer"
          + " WHERE status IN ('PENDING', 'FAILED') AND retry_count < max_retries")
  @NonNull
  List<String> getConnectionsWithPendingWork();

  /** Observes the count of pending/active transfers (for badge display). */
  @Query("SELECT COUNT(*) FROM pending_transfer WHERE status IN ('PENDING', 'ACTIVE')")
  @NonNull
  LiveData<Integer> observePendingCount();

  /**
   * Returns the count of pending/failed retryable transfers synchronously (for app-start resume).
   */
  @Query(
      "SELECT COUNT(*) FROM pending_transfer WHERE status IN ('PENDING', 'FAILED')"
          + " AND retry_count < max_retries")
  int getPendingCountSync();

  /** Observes total bytes transferred for a batch (for overall progress). */
  @Query("SELECT SUM(bytes_transferred) FROM pending_transfer WHERE batch_id = :batchId")
  @NonNull
  LiveData<Long> observeBatchBytesTransferred(@NonNull String batchId);

  /** Observes total file size for a batch (for overall progress). */
  @Query("SELECT SUM(file_size) FROM pending_transfer WHERE batch_id = :batchId")
  @NonNull
  LiveData<Long> observeBatchTotalBytes(@NonNull String batchId);

  /** Inserts a single transfer and returns its generated ID. */
  @Insert
  long insert(@NonNull PendingTransfer transfer);

  /** Inserts multiple transfers (e.g. folder upload batch). */
  @Insert
  @NonNull
  List<Long> insertAll(@NonNull List<PendingTransfer> transfers);

  /** Updates a transfer entity. */
  @Update
  void update(@NonNull PendingTransfer transfer);

  /** Updates the status of a transfer. */
  @Query("UPDATE pending_transfer SET status = :status, updated_at = :now WHERE id = :id")
  void updateStatus(long id, @NonNull String status, long now);

  /**
   * Resets a single transfer to PENDING with retry count and progress reset (manual retry from UI).
   */
  @Query(
      "UPDATE pending_transfer SET status = 'PENDING', retry_count = 0, bytes_transferred = 0, updated_at = :now"
          + " WHERE id = :id")
  void resetToPending(long id, long now);

  /** Points a transfer at a new local document, e.g. a download target that had to be recreated. */
  @Query("UPDATE pending_transfer SET local_uri = :localUri, updated_at = :now WHERE id = :id")
  void updateLocalUri(long id, @NonNull String localUri, long now);

  /** Updates the bytes-transferred progress of a transfer. */
  @Query("UPDATE pending_transfer SET bytes_transferred = :bytes, updated_at = :now WHERE id = :id")
  void updateProgress(long id, long bytes, long now);

  /** Marks a transfer as failed, increments retry count, and records the error. */
  @Query(
      "UPDATE pending_transfer SET status = 'FAILED', last_error = :error,"
          + " retry_count = retry_count + 1, updated_at = :now WHERE id = :id")
  void markFailed(long id, @NonNull String error, long now);

  /**
   * Puts a transfer back in the queue because the server could not be reached, without using up one
   * of its attempts: the transfer itself has not been tried.
   */
  @Query(
      "UPDATE pending_transfer SET status = 'PENDING', last_error = :error, updated_at = :now"
          + " WHERE id = :id AND status IN ('ACTIVE', 'PENDING')")
  void markWaitingForConnection(long id, @NonNull String error, long now);

  /**
   * Marks a transfer as failed without further automatic retries: the retry count is set to the
   * maximum so the worker skips it. A manual retry from the queue UI resets the count and is still
   * possible. Used when the cause cannot heal by itself, such as a lost SAF grant on the source.
   */
  @Query(
      "UPDATE pending_transfer SET status = 'FAILED', last_error = :error,"
          + " retry_count = max_retries, updated_at = :now WHERE id = :id")
  void markFailedPermanently(long id, @NonNull String error, long now);

  /**
   * Marks the download's local target as written to: from now on a failed, cancelled or removed
   * download may delete it, see {@link PendingTransfer#keepTarget}.
   */
  @Query("UPDATE pending_transfer SET keep_target = 0 WHERE id = :id")
  void clearKeepTarget(long id);

  /**
   * Marks every queued transfer (pending, or failed with retries left) as failed without further
   * automatic retries, e.g. when the device ran out of storage: the worker stops, and without this
   * the transfers would look pending forever. A manual retry from the queue starts them again.
   *
   * @return The number of transfers marked failed
   */
  @Query(
      "UPDATE pending_transfer SET status = 'FAILED', last_error = :error,"
          + " retry_count = max_retries, updated_at = :now"
          + " WHERE status = 'PENDING' OR (status = 'FAILED' AND retry_count < max_retries)")
  int markQueuedFailedPermanently(@NonNull String error, long now);

  /**
   * Like {@link #markQueuedFailedPermanently} for the queued downloads of one connection, e.g. when
   * the storage they write to is full while uploads can still go on.
   *
   * @return The number of transfers marked failed
   */
  @Query(
      "UPDATE pending_transfer SET status = 'FAILED', last_error = :error,"
          + " retry_count = max_retries, updated_at = :now"
          + " WHERE connection_id = :connectionId AND transfer_type != 'UPLOAD'"
          + " AND (status = 'PENDING' OR (status = 'FAILED' AND retry_count < max_retries))")
  int markQueuedDownloadsFailedPermanently(
      @NonNull String connectionId, @NonNull String error, long now);

  /** Cancels all pending/active transfers. */
  @Query(
      "UPDATE pending_transfer SET status = 'CANCELLED', updated_at = :now"
          + " WHERE status IN ('PENDING', 'ACTIVE')")
  void cancelAll(long now);

  /** Cancels a single transfer. */
  @Query("UPDATE pending_transfer SET status = 'CANCELLED', updated_at = :now WHERE id = :id")
  void cancel(long id, long now);

  /** Deletes completed/cancelled transfers older than the given timestamp. */
  @Query(
      "DELETE FROM pending_transfer WHERE status IN ('COMPLETED', 'CANCELLED')"
          + " AND updated_at < :olderThan")
  int cleanupOld(long olderThan);

  /**
   * Resets ACTIVE transfers back to PENDING with retry count and progress reset (crash recovery on
   * app start). Setting bytes_transferred to 0 is intentional for the current phase — it ensures
   * that uploads and downloads always restart from the beginning after an unclean interruption
   * (crash/reboot). This effectively disables the resume logic in {@code
   * TransferWorker.processUpload()}.
   */
  @Query(
      "UPDATE pending_transfer SET status = 'PENDING', retry_count = 0, bytes_transferred = 0, updated_at = :now"
          + " WHERE status = 'ACTIVE'")
  int resetActiveToRetry(long now);

  /**
   * Sets FAILED transfers to PENDING after an app restart or a reboot. This applies only to
   * transfers that have retries available.
   *
   * <p>The query keeps the retry count. A transfer that cannot succeed, for example a transfer with
   * a lost URI permission, thus stays FAILED after its last retry. If the query set the retry count
   * to 0, each app start made this transfer run again, each worker run failed, and WorkManager
   * increased the retry backoff of the transfer queue. The user can still start such a transfer
   * again manually from the transfer queue screen.
   *
   * <p>The query sets bytes_transferred to 0. This is intentional for the current phase, because
   * uploads and downloads must start again from the beginning. This disables the resume logic in
   * {@code TransferWorker.processUpload()}.
   */
  @Query(
      "UPDATE pending_transfer SET status = 'PENDING', bytes_transferred = 0, updated_at = :now"
          + " WHERE status = 'FAILED' AND retry_count < max_retries")
  int resetFailedToRetry(long now);

  /**
   * Marks a queued transfer as running, but only while it is still queued: pending, or failed with
   * retries left. The worker reads its work list up front; a transfer that the user cancelled,
   * removed or that finished in the meantime must not be started from that stale list.
   *
   * @return 1 if the transfer was claimed, 0 if it is no longer queued
   */
  @Query(
      "UPDATE pending_transfer SET status = 'ACTIVE', updated_at = :now WHERE id = :id"
          + " AND (status = 'PENDING' OR (status = 'FAILED' AND retry_count < max_retries))")
  int markActiveIfQueued(long id, long now);

  /**
   * Marks a running transfer as completed, but only while it is still running: a transfer that the
   * user cancelled or removed, or that was paused because the worker was stopped, is not complete.
   *
   * @return 1 if the transfer was marked completed, 0 otherwise
   */
  @Query(
      "UPDATE pending_transfer SET status = 'COMPLETED', updated_at = :now"
          + " WHERE id = :id AND status = 'ACTIVE'")
  int markCompletedIfActive(long id, long now);

  /** Updates status only if the transfer is currently ACTIVE (avoids overwriting CANCELLED). */
  @Query(
      "UPDATE pending_transfer SET status = :status, updated_at = :now"
          + " WHERE id = :id AND status = 'ACTIVE'")
  void updateStatusIfActive(long id, @NonNull String status, long now);

  /** Returns the current status of a transfer (for cancellation checks during active transfer). */
  @Query("SELECT status FROM pending_transfer WHERE id = :id")
  @Nullable
  String getStatus(long id);

  /** Deletes multiple transfers by their IDs. */
  @Query("DELETE FROM pending_transfer WHERE id IN (:ids)")
  void deleteByIds(@NonNull java.util.List<Long> ids);

  /**
   * Cancels multiple transfers by their IDs. Only unfinished transfers (pending, running, failed)
   * are cancelled; a completed transfer stays completed.
   */
  @Query(
      "UPDATE pending_transfer SET status = 'CANCELLED', updated_at = :now WHERE id IN (:ids)"
          + " AND status IN ('PENDING', 'ACTIVE', 'FAILED')")
  void cancelByIds(@NonNull java.util.List<Long> ids, long now);

  /**
   * Resets all failed transfers to PENDING for a manual "retry all" from the queue UI, including
   * those whose automatic retries are exhausted. Retry count and progress start over.
   */
  @Query(
      "UPDATE pending_transfer SET status = 'PENDING', retry_count = 0, bytes_transferred = 0,"
          + " updated_at = :now WHERE status = 'FAILED'")
  int resetAllFailedToPending(long now);

  /**
   * Resets multiple failed transfers to PENDING for a manual retry. Transfers in any other state
   * are left alone: a running one would be started a second time while the worker still writes it,
   * and a completed one would silently be transferred again.
   */
  @Query(
      "UPDATE pending_transfer SET status = 'PENDING', retry_count = 0, bytes_transferred = 0, updated_at = :now"
          + " WHERE id IN (:ids) AND status = 'FAILED'")
  void resetToPendingByIds(@NonNull java.util.List<Long> ids, long now);

  /**
   * Counts open transfers for a given remote path (duplicate detection). Open means pending,
   * running, or failed with retries left: the worker picks those up again by itself.
   */
  @Query(
      "SELECT COUNT(*) FROM pending_transfer WHERE remote_path = :remotePath"
          + " AND (status IN ('PENDING', 'ACTIVE')"
          + " OR (status = 'FAILED' AND retry_count < max_retries))")
  int countActiveForPath(@NonNull String remotePath);

  /**
   * Remote paths of all open transfers (duplicate detection for batch uploads); see {@link
   * #countActiveForPath(String)} for what counts as open.
   */
  @Query(
      "SELECT remote_path FROM pending_transfer WHERE status IN ('PENDING', 'ACTIVE')"
          + " OR (status = 'FAILED' AND retry_count < max_retries)")
  @NonNull
  List<String> getActiveRemotePaths();

  /**
   * Remote paths of the open uploads of one connection. Used right before inserting new uploads, so
   * that a file is never queued twice for the same target: two uploads of the same remote file
   * write it concurrently, and a failing second one can leave the first one's result truncated.
   */
  @Query(
      "SELECT remote_path FROM pending_transfer WHERE connection_id = :connectionId"
          + " AND transfer_type = 'UPLOAD'"
          + " AND (status IN ('PENDING', 'ACTIVE')"
          + " OR (status = 'FAILED' AND retry_count < max_retries))")
  @NonNull
  List<String> getOpenUploadRemotePaths(@NonNull String connectionId);

  /**
   * Returns local URIs of uploads that may still need their persisted SAF source grant
   * (PENDING/ACTIVE, or FAILED which can be retried). Used to decide when a persisted upload URI
   * permission can safely be released.
   */
  @Query(
      "SELECT DISTINCT local_uri FROM pending_transfer WHERE transfer_type = 'UPLOAD'"
          + " AND status IN ('PENDING', 'ACTIVE', 'FAILED')")
  @NonNull
  List<String> getUnfinishedUploadLocalUris();

  /**
   * Returns local URIs of the uploads among the given transfer IDs. Used to release persisted SAF
   * source grants when transfers are removed from the queue.
   */
  @Query(
      "SELECT DISTINCT local_uri FROM pending_transfer WHERE transfer_type = 'UPLOAD'"
          + " AND id IN (:ids)")
  @NonNull
  List<String> getUploadLocalUrisByIds(@NonNull java.util.List<Long> ids);

  /**
   * Returns local target URIs of single-file downloads that may still need their persisted SAF
   * grant (PENDING/ACTIVE, or FAILED which can be retried).
   */
  @Query(
      "SELECT DISTINCT local_uri FROM pending_transfer WHERE transfer_type = 'DOWNLOAD'"
          + " AND status IN ('PENDING', 'ACTIVE', 'FAILED')")
  @NonNull
  List<String> getUnfinishedDownloadLocalUris();

  /** Returns local target URIs of the single-file downloads among the given transfer IDs. */
  @Query(
      "SELECT DISTINCT local_uri FROM pending_transfer WHERE transfer_type = 'DOWNLOAD'"
          + " AND id IN (:ids)")
  @NonNull
  List<String> getDownloadLocalUrisByIds(@NonNull java.util.List<Long> ids);

  /** Returns the unfinished (pending, running or failed) downloads among the given IDs. */
  @Query(
      "SELECT * FROM pending_transfer WHERE id IN (:ids) AND transfer_type = 'DOWNLOAD'"
          + " AND status IN ('PENDING', 'ACTIVE', 'FAILED')")
  @NonNull
  List<PendingTransfer> getUnfinishedDownloadsByIds(@NonNull java.util.List<Long> ids);

  /** Returns the total count of all transfer entries. */
  @Query("SELECT COUNT(*) FROM pending_transfer")
  int countAll();

  /** Returns active/pending uploads for a given connection (for FileBrowser upload indicators). */
  @Query(
      "SELECT * FROM pending_transfer WHERE connection_id = :connectionId"
          + " AND transfer_type = 'UPLOAD' AND status IN ('PENDING', 'ACTIVE')")
  @NonNull
  List<PendingTransfer> getActiveUploadsForConnection(@NonNull String connectionId);

  /**
   * Returns active/pending downloads for a given connection (for FileBrowser download indicators).
   */
  @Query(
      "SELECT * FROM pending_transfer WHERE connection_id = :connectionId"
          + " AND transfer_type = 'DOWNLOAD' AND status IN ('PENDING', 'ACTIVE')")
  @NonNull
  List<PendingTransfer> getActiveDownloadsForConnection(@NonNull String connectionId);

  /**
   * Returns remote paths of active/pending uploads for a connection (lightweight query for UI
   * indicators, avoids CursorWindow overflow on large queues).
   */
  @Query(
      "SELECT DISTINCT remote_path FROM pending_transfer WHERE connection_id = :connectionId"
          + " AND transfer_type = 'UPLOAD' AND status IN ('PENDING', 'ACTIVE')")
  @NonNull
  List<String> getActiveUploadPathsForConnection(@NonNull String connectionId);

  /**
   * Returns remote paths of active/pending downloads for a connection (lightweight query for UI
   * indicators, avoids CursorWindow overflow on large queues).
   */
  @Query(
      "SELECT DISTINCT remote_path FROM pending_transfer WHERE connection_id = :connectionId"
          + " AND transfer_type = 'DOWNLOAD' AND status IN ('PENDING', 'ACTIVE')")
  @NonNull
  List<String> getActiveDownloadPathsForConnection(@NonNull String connectionId);
}
