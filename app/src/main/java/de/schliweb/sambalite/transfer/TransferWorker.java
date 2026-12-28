/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.transfer;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.documentfile.provider.DocumentFile;
import androidx.work.Constraints;
import androidx.work.ExistingWorkPolicy;
import androidx.work.ForegroundInfo;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.msfscc.fileinformation.FileBasicInformation;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.connection.Connection;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.DiskShare;
import com.hierynomus.smbj.share.File;
import com.hierynomus.smbj.transport.tcp.async.AsyncDirectTcpTransportFactory;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.repository.ConnectionRepositoryImpl;
import de.schliweb.sambalite.transfer.db.PendingTransfer;
import de.schliweb.sambalite.transfer.db.PendingTransferDao;
import de.schliweb.sambalite.transfer.db.TransferDatabase;
import de.schliweb.sambalite.ui.operations.TransferActionLog;
import de.schliweb.sambalite.ui.utils.PreferenceUtils;
import de.schliweb.sambalite.util.EnhancedFileUtils;
import de.schliweb.sambalite.util.LogUtils;
import de.schliweb.sambalite.util.SafDocumentUris;
import de.schliweb.sambalite.util.SmbClientConfigs;
import de.schliweb.sambalite.util.TimestampUtils;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.Normalizer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * WorkManager Worker that processes the persistent transfer queue. Runs as a foreground service
 * with notification, supports Connection-Reuse (one SMB session per connection), direct SAF→SMB
 * streaming (no temp copy), and resume after app kill via persisted progress in Room DB.
 */
public class TransferWorker extends Worker {

  /** Unique WorkManager name for the queue-processing work. */
  public static final String WORK_NAME = "transfer_queue";

  private static final String TAG = "TransferWorker";
  private static final int BUFFER_SIZE = 1024 * 1024;

  /**
   * SMB read/write/transact buffer size (8 MB). Modern servers negotiate maxReadSize/maxWriteSize
   * of 8 MB (SMB 3.x); requesting the maximum reduces round-trips and speeds up large transfers.
   * SMBJ caps the effective value at the server-negotiated maximum.
   */
  private static final int TRANSFER_BUFFER_SIZE = 8 * 1024 * 1024;

  private static final long PROGRESS_SAVE_INTERVAL = 2 * 1024 * 1024;

  /**
   * Progress is also saved at least this often, so that the queue and the notification keep moving
   * on slow connections, where 2 MiB can take many seconds.
   */
  private static final long PROGRESS_SAVE_MILLIS = 1000;

  /** When the progress of the running transfer was last saved (elapsed realtime). */
  private long lastProgressSaveAt = 0;

  /**
   * Files at or above this size are downloaded with multiple concurrently outstanding SMB READ
   * requests (pipelined). Smaller files use the simple streamed path.
   */
  private static final long PARALLEL_DOWNLOAD_THRESHOLD = 16L * 1024 * 1024;

  /**
   * Chunk size for parallel downloads. Each chunk is fetched with a single SMB READ request (must
   * stay at or below the negotiated maxReadSize, typically 8 MB on SMB 3.x servers).
   */
  private static final int PARALLEL_CHUNK_SIZE = 4 * 1024 * 1024;

  /**
   * Number of concurrently outstanding SMB READ requests during parallel downloads. The SMB
   * connection is multiplexed, so multiple requests are pipelined over the same TCP connection,
   * hiding network round-trip latency.
   */
  private static final int PARALLEL_READERS = 6;

  /**
   * Maximum number of chunk writes that may be queued behind the dedicated writer thread during
   * parallel downloads. Decouples slow SAF/disk writes from the SMB read pipeline while keeping
   * memory usage bounded (PARALLEL_WRITE_QUEUE * PARALLEL_CHUNK_SIZE additional bytes at most).
   */
  private static final int PARALLEL_WRITE_QUEUE = 2;

  /** Interval between disk space checks during downloads (10 MB). */
  private static final long DISK_CHECK_INTERVAL = 10 * 1024 * 1024;

  private static final String CHANNEL_ID = "TRANSFER_QUEUE";
  private static final int NOTIFICATION_ID = 2002;
  private static final long CLEANUP_AGE_DAYS = 7;

  /** Minimum interval between notification updates to avoid Android rate-limiting. */
  private static final long NOTIFICATION_MIN_INTERVAL_MS = 1000;

  /** Broadcast action sent after a transfer completes successfully. */
  public static final String ACTION_TRANSFER_COMPLETED = "de.schliweb.sambalite.TRANSFER_COMPLETED";

  public static final String EXTRA_DISPLAY_NAME = "display_name";
  public static final String EXTRA_REMOTE_PATH = "remote_path";
  public static final String EXTRA_TRANSFER_TYPE = "transfer_type";

  private NotificationManager notificationManager;
  private long lastNotificationUpdateMs;
  private final TransferActionLog transferActionLog;

  public TransferWorker(@NonNull Context context, @NonNull WorkerParameters params) {
    super(context, params);
    this.transferActionLog = new TransferActionLog(context.getApplicationContext());
  }

  @NonNull
  @Override
  public ForegroundInfo getForegroundInfo() {
    return createForegroundInfo(getApplicationContext().getString(R.string.transfer_title), "");
  }

  private ForegroundInfo createForegroundInfo(String title, String content) {
    Context context = getApplicationContext();

    NotificationChannel channel =
        new NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.transfer_queue_title),
            NotificationManager.IMPORTANCE_LOW);
    channel.setDescription(context.getString(R.string.transfer_channel_description));
    channel.setShowBadge(false);
    NotificationManager manager = context.getSystemService(NotificationManager.class);
    if (manager != null) {
      manager.createNotificationChannel(channel);
    }

    Notification notification = buildNotification(title, content);

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      return new ForegroundInfo(
          NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
    }
    return new ForegroundInfo(NOTIFICATION_ID, notification);
  }

  private Notification buildNotification(String title, String content) {
    return new NotificationCompat.Builder(getApplicationContext(), CHANNEL_ID)
        .setContentTitle(title)
        .setContentText(content)
        .setSmallIcon(de.schliweb.sambalite.R.drawable.ic_notification)
        .setOngoing(true)
        .setSilent(true)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        // A tap shows the queue with the progress, errors and actions of each transfer
        .setContentIntent(
            android.app.PendingIntent.getActivity(
                getApplicationContext(),
                0,
                de.schliweb.sambalite.ui.TransferQueueActivity.createIntent(getApplicationContext())
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
                android.app.PendingIntent.FLAG_IMMUTABLE
                    | android.app.PendingIntent.FLAG_UPDATE_CURRENT))
        .build();
  }

  private void updateNotification(String title, String content) {
    long now = System.currentTimeMillis();
    if (now - lastNotificationUpdateMs < NOTIFICATION_MIN_INTERVAL_MS) {
      return; // Rate-limit to avoid Android shedding notifications
    }
    lastNotificationUpdateMs = now;
    if (notificationManager == null) {
      notificationManager = getApplicationContext().getSystemService(NotificationManager.class);
    }
    if (notificationManager != null) {
      notificationManager.notify(NOTIFICATION_ID, buildNotification(title, content));
    }
  }

  /**
   * Enqueues queue processing with a policy that retry backoff cannot starve.
   *
   * <p>A failed run makes WorkManager schedule this unique work again with exponential backoff, up
   * to five hours. With the KEEP policy, transfers that the user adds during that period wait for
   * the backoff timer. This method uses REPLACE when the work is not RUNNING, because a new request
   * has no backoff and starts immediately. It uses KEEP when the work is RUNNING, because the
   * running worker does not stop and its loop finds the new transfers in the database.
   *
   * <p>This method reads the work state and can block for up to two seconds. Call it from a
   * background thread; a call from the main thread throws an {@link IllegalStateException}.
   *
   * @param context The context that gives access to WorkManager
   * @throws IllegalStateException if called from the main thread
   */
  public static void enqueueQueueProcessing(@NonNull Context context) {
    if (Looper.getMainLooper().isCurrentThread()) {
      throw new IllegalStateException(
          "enqueueQueueProcessing must not be called from the main thread: it blocks on the"
              + " WorkManager state query");
    }

    WorkManager workManager = WorkManager.getInstance(context);

    ExistingWorkPolicy policy = ExistingWorkPolicy.REPLACE;
    try {
      for (WorkInfo info :
          workManager.getWorkInfosForUniqueWork(WORK_NAME).get(2, TimeUnit.SECONDS)) {
        if (info.getState() == WorkInfo.State.RUNNING) {
          policy = ExistingWorkPolicy.KEEP;
          break;
        }
      }
    } catch (Exception e) {
      // If the state is unknown, keep the existing work to protect a running transfer
      LogUtils.w(TAG, "Could not read transfer work state, keeps existing work: " + e.getMessage());
      policy = ExistingWorkPolicy.KEEP;
    }

    OneTimeWorkRequest request =
        new OneTimeWorkRequest.Builder(TransferWorker.class)
            .setConstraints(
                new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build();
    workManager.enqueueUniqueWork(WORK_NAME, policy, request);
    LogUtils.d(TAG, "TransferWorker enqueued (" + policy + " policy)");
  }

  /**
   * Only one run works on the queue at a time. WorkManager can start a new run while a stopped one
   * is still stuck in a network call (up to the SMB timeout); the new run would take over the
   * transfer the old one is working on, and the old one would then mark it failed and delete the
   * file the new one is writing.
   */
  private static final java.util.concurrent.Semaphore QUEUE_RUN =
      new java.util.concurrent.Semaphore(1);

  /** How long a run waits for the one before it to let go, longer than the SMB timeout. */
  private static final long QUEUE_RUN_WAIT_SECONDS = 90;

  @NonNull
  @Override
  public Result doWork() {
    boolean acquired = false;
    try {
      long deadline =
          System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(QUEUE_RUN_WAIT_SECONDS);
      while (true) {
        acquired = QUEUE_RUN.tryAcquire(1, java.util.concurrent.TimeUnit.SECONDS);
        if (acquired || isStopped() || System.nanoTime() > deadline) break;
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    if (!acquired) {
      LogUtils.w(TAG, "An earlier transfer run is still busy, trying again later");
      return Result.retry();
    }
    try {
      return processQueue();
    } finally {
      QUEUE_RUN.release();
    }
  }

  @NonNull
  private Result processQueue() {
    LogUtils.i(
        TAG,
        "Starting transfer queue processing (workId="
            + getId()
            + ", runAttempt="
            + getRunAttemptCount()
            + ")");

    try {
      setForegroundAsync(
          createForegroundInfo(getApplicationContext().getString(R.string.transfer_title), ""));
    } catch (Exception e) {
      LogUtils.w(TAG, "Could not promote to foreground: " + e.getMessage());
    }

    PendingTransferDao dao =
        TransferDatabase.getInstance(getApplicationContext()).pendingTransferDao();

    // Abort early if disk is (nearly) full to avoid filling up the device
    if (!hasEnoughDiskSpace()) {
      LogUtils.e(TAG, "Insufficient disk space \u2013 aborting transfer queue");
      logLowSpaceAbort("transfer queue not started", null);
      failQueuedForLowSpace(dao);
      return Result.failure();
    }

    // Crash recovery: reset any ACTIVE transfers back to PENDING
    int reset = dao.resetActiveToRetry(System.currentTimeMillis());
    if (reset > 0) {
      LogUtils.i(TAG, "Crash recovery: reset " + reset + " ACTIVE transfers to PENDING");
    }

    ConnectionRepositoryImpl connectionRepository =
        new ConnectionRepositoryImpl(getApplicationContext());

    boolean anyFailure = false;

    // Loop: process all pending transfers, then re-check for newly added ones.
    // This is needed because we use KEEP policy — the worker is NOT replaced when
    // new transfers are enqueued while it's already running.
    // Track connections that failed with a connectivity error so we don't
    // tight-loop retrying them within the same worker run.
    Set<String> failedConnectionIds = new HashSet<>();

    while (true) {
      if (isStopped()) {
        LogUtils.i(TAG, "Worker stopped, will resume on next run");
        return Result.retry();
      }

      // Group pending work by connection for Connection-Reuse
      Map<String, SmbConnection> connectionCache = new HashMap<>();
      List<String> connectionIds = dao.getConnectionsWithPendingWork();

      // Remove connections that already failed with a connectivity error
      // in this worker run — they will be retried on the next WorkManager run.
      connectionIds.removeAll(failedConnectionIds);

      if (connectionIds.isEmpty()) {
        break; // No more work — exit loop
      }

      // Pre-load all needed connections
      for (SmbConnection conn : connectionRepository.getAllConnections()) {
        connectionCache.put(conn.getId(), conn);
      }

      for (String connectionId : connectionIds) {
        if (isStopped()) {
          LogUtils.i(TAG, "Worker stopped, will resume on next run");
          return Result.retry();
        }

        // Stop processing further connections when disk is full
        if (!hasEnoughDiskSpace()) {
          LogUtils.e(TAG, "Insufficient disk space \u2013 stopping transfer queue");
          logLowSpaceAbort("transfer queue stopped", null);
          failQueuedForLowSpace(dao);
          cleanup(dao);
          return Result.failure();
        }

        SmbConnection connection = connectionCache.get(connectionId);
        if (connection == null) {
          LogUtils.e(TAG, "Connection not found: " + connectionId);
          List<PendingTransfer> orphaned = dao.getPendingForConnection(connectionId);
          for (PendingTransfer t : orphaned) {
            dao.markFailed(
                t.id, "Connection not found: " + connectionId, System.currentTimeMillis());
          }
          anyFailure = true;
          continue;
        }

        boolean batchOk = processConnectionBatch(dao, connection);
        if (!batchOk) {
          anyFailure = true;
          // Remember this connection so we don't retry it in the same
          // worker run — avoids tight-looping on network errors.
          failedConnectionIds.add(connectionId);
        }
      }
    }

    cleanup(dao);

    if (anyFailure) {
      if (!hasEnoughDiskSpace()) {
        LogUtils.e(TAG, "Disk full after failures \u2013 returning failure instead of retry");
        failQueuedForLowSpace(dao);
        return Result.failure();
      }
      if (dao.getConnectionsWithPendingWork().isEmpty()) {
        // Only permanently failed transfers are left (e.g. lost SAF grants); a retry run would
        // find nothing to do, and a manual retry from the queue starts the worker anyway
        LogUtils.w(TAG, "Some transfers failed permanently, nothing left to retry");
        return Result.success();
      }
      LogUtils.w(TAG, "Some transfers failed, requesting retry");
      return Result.retry();
    }

    LogUtils.i(TAG, "All transfers completed successfully");
    return Result.success();
  }

  /**
   * Processes all pending transfers for a single connection using one shared SMB session.
   *
   * @return true if all transfers succeeded, false if any failed
   */
  boolean processConnectionBatch(PendingTransferDao dao, SmbConnection connection) {
    List<PendingTransfer> transfers = dao.getPendingForConnection(connection.getId());
    if (transfers.isEmpty()) return true;

    LogUtils.i(
        TAG, "Processing " + transfers.size() + " transfers for connection: " + connection.getId());

    boolean allSuccess = true;

    try (SMBClient client = createSmbClient(connection);
        Connection conn = client.connect(connection.getServer(), connection.getPort())) {

      // Log negotiated SMB protocol details
      try {
        com.hierynomus.smbj.connection.NegotiatedProtocol negotiated = conn.getNegotiatedProtocol();
        LogUtils.i(
            TAG,
            "SMB negotiated: dialect="
                + negotiated.getDialect()
                + ", maxReadSize="
                + negotiated.getMaxReadSize()
                + ", maxWriteSize="
                + negotiated.getMaxWriteSize()
                + ", maxTransactSize="
                + negotiated.getMaxTransactSize());
      } catch (Exception e) {
        LogUtils.w(TAG, "Could not log SMB negotiated protocol: " + e.getMessage());
      }

      AuthenticationContext authContext = createAuthContext(connection);
      try (Session session = conn.authenticate(authContext)) {
        String shareName = getShareName(connection.getShare());
        LogUtils.i(
            TAG,
            "SMB connection: server="
                + connection.getServer()
                + ", share="
                + connection.getShare()
                + ", shareName="
                + shareName
                + ", user="
                + connection.getUsername());
        try (DiskShare share = (DiskShare) session.connectShare(shareName)) {

          for (PendingTransfer transfer : transfers) {
            if (isStopped()) {
              LogUtils.i(TAG, "Worker stopped during batch processing");
              return false;
            }

            // Check disk space before each transfer to avoid wasting bandwidth
            if (!hasEnoughDiskSpace(transfer)) {
              LogUtils.e(
                  TAG,
                  "Insufficient disk space \u2013 aborting remaining transfers for connection: "
                      + connection.getId());
              logLowSpaceAbort(
                  "remaining transfers skipped before " + transfer.displayName, transfer);
              failQueuedDownloadsForLowSpace(dao, connection.getId());
              break;
            }

            // A download that does not fit fails on its own; smaller ones may still fit
            if (!hasRoomFor(transfer)) {
              LogUtils.e(TAG, "Not enough space for download: " + transfer.displayName);
              logLowSpaceAbort(transfer.displayName + " does not fit", transfer);
              dao.markFailedPermanently(
                  transfer.id,
                  getApplicationContext().getString(R.string.transfer_error_low_space),
                  System.currentTimeMillis());
              continue;
            }

            boolean success = processTransfer(dao, share, transfer);
            if (!success) {
              allSuccess = false;
              // If the share/connection is broken, stop processing this batch
              // so remaining transfers get a fresh connection on retry.
              if (!share.isConnected()) {
                LogUtils.w(
                    TAG,
                    "DiskShare disconnected, aborting batch for connection: " + connection.getId());
                break;
              }
              // If disk is full, stop the entire batch immediately
              if (!hasEnoughDiskSpace(transfer)) {
                LogUtils.e(
                    TAG,
                    "Disk full after failed transfer \u2013 aborting batch for connection: "
                        + connection.getId());
                logLowSpaceAbort(
                    "remaining transfers skipped after " + transfer.displayName, transfer);
                failQueuedDownloadsForLowSpace(dao, connection.getId());
                break;
              }
            }
          }
        }
      }
    } catch (Exception e) {
      LogUtils.e(TAG, "Connection error for " + connection.getId() + ": " + e.getMessage());
      // The server is not reachable (WiFi left, NAS asleep): the waiting files were not tried, so
      // this must not use up their attempts. Three runs in a row would otherwise fail the whole
      // queue for good within minutes. Anything else (wrong password, share gone) still counts.
      boolean unreachable = isServerUnreachable(e);
      try {
        for (PendingTransfer t : transfers) {
          String status = dao.getStatus(t.id);
          if ("ACTIVE".equals(status) || "PENDING".equals(status)) {
            String error = "Connection error: " + e.getMessage();
            if (unreachable && "PENDING".equals(status)) {
              dao.markWaitingForConnection(t.id, error, System.currentTimeMillis());
              continue;
            }
            dao.markFailed(t.id, error, System.currentTimeMillis());
            if ("ACTIVE".equals(status)) {
              discardIncompleteDownload(t);
            }
          }
        }
      } catch (Exception dbEx) {
        LogUtils.e(TAG, "Could not update transfer status (disk/DB full?): " + dbEx.getMessage());
      }
      return false;
    }

    return allSuccess;
  }

  /**
   * Whether the error means that the server could not be reached at all, as opposed to an answer
   * from the server (wrong password, share not found), going by the types in the cause chain.
   */
  static boolean isServerUnreachable(@Nullable Throwable error) {
    Throwable t = error;
    for (int depth = 0; t != null && depth < 10; depth++) {
      if (t instanceof java.net.SocketException // includes ConnectException, NoRouteToHost
          || t instanceof java.net.SocketTimeoutException
          || t instanceof java.net.UnknownHostException
          || t instanceof java.util.concurrent.TimeoutException
          || t instanceof com.hierynomus.protocol.transport.TransportException) {
        return true;
      }
      t = t.getCause();
    }
    return false;
  }

  /**
   * Processes a single transfer (upload or download).
   *
   * @return true if the transfer completed successfully
   */
  private boolean processTransfer(
      PendingTransferDao dao, DiskShare share, PendingTransfer transfer) {
    // The work list was read before the batch started; skip transfers that the user cancelled or
    // removed since then instead of reviving them
    if (dao.markActiveIfQueued(transfer.id, System.currentTimeMillis()) == 0) {
      LogUtils.i(TAG, "Transfer no longer queued, skipped: " + transfer.displayName);
      return true;
    }
    updateNotification(
        getApplicationContext().getString(R.string.transfer_title), transfer.displayName);

    boolean isUpload = "UPLOAD".equals(transfer.transferType);
    transferActionLog.log(
        isUpload
            ? TransferActionLog.Action.UPLOAD_STARTED
            : TransferActionLog.Action.DOWNLOAD_STARTED,
        transfer.displayName);

    try {
      if (isUpload) {
        processUpload(dao, share, transfer);
      } else if ("DOWNLOAD_DIRECTORY".equals(transfer.transferType)) {
        processDirectoryDownload(dao, share, transfer);
        // Directory placeholder is deleted inside processDirectoryDownload;
        // skip normal completion handling.
        transferActionLog.log(TransferActionLog.Action.DOWNLOAD_COMPLETED, transfer.displayName);
        return true;
      } else {
        processDownload(dao, share, transfer);
      }

      // A transfer that was cancelled or removed by the user, or paused because the worker was
      // stopped, returns early with an incomplete file; it must not be marked completed
      if (dao.markCompletedIfActive(transfer.id, System.currentTimeMillis()) == 0) {
        if (isTransferCancelled(dao, transfer.id)) {
          LogUtils.i(TAG, "Transfer was cancelled by user: " + transfer.displayName);
          if (isUpload) {
            discardIncompleteUpload(share, transfer);
          }
          // The user's choice, not a failure: the rest of the batch goes on as usual
          return true;
        }
        LogUtils.i(TAG, "Transfer paused, not completed: " + transfer.displayName);
        return false;
      }

      LogUtils.i(TAG, "Transfer completed: " + transfer.displayName);
      de.schliweb.sambalite.support.RatingHint.recordSuccess(getApplicationContext());
      transferActionLog.log(
          isUpload
              ? TransferActionLog.Action.UPLOAD_COMPLETED
              : TransferActionLog.Action.DOWNLOAD_COMPLETED,
          transfer.displayName);
      cleanupSharedTextSourceFile(transfer);
      if (isUpload) {
        UploadSourceGrants.releaseIfUnused(getApplicationContext(), dao, transfer.localUri);
      } else {
        UploadSourceGrants.releaseDownloadTargetIfUnused(
            getApplicationContext(), dao, transfer.localUri);
      }
      sendTransferCompletedBroadcast(transfer);
      return true;
    } catch (SecurityException e) {
      // The SAF grant on the local file is gone (persisted grant evicted by Android's per-app cap,
      // or a temporary grant lost with the process). Retrying cannot heal this, so fail for good
      // with a message the user can act on; a manual retry from the queue stays possible.
      LogUtils.e(
          TAG,
          "Transfer failed, access to local file lost: "
              + transfer.displayName
              + " - "
              + e.getMessage());
      if (!isTransferCancelled(dao, transfer.id)) {
        dao.markFailedPermanently(
            transfer.id,
            getApplicationContext().getString(R.string.transfer_error_source_access_lost),
            System.currentTimeMillis());
        transferActionLog.log(
            isUpload
                ? TransferActionLog.Action.UPLOAD_FAILED
                : TransferActionLog.Action.DOWNLOAD_FAILED,
            transfer.displayName,
            e.getMessage());
      }
      return false;
    } catch (TargetLostException e) {
      // The local download target vanished and could not be recreated in its folder; a retry
      // would hit the same wall, so fail for good with a message the user can act on.
      LogUtils.e(TAG, "Transfer failed, target lost: " + transfer.displayName + " - " + e);
      if (!isTransferCancelled(dao, transfer.id)) {
        dao.markFailedPermanently(
            transfer.id,
            getApplicationContext().getString(R.string.transfer_error_target_lost),
            System.currentTimeMillis());
        transferActionLog.log(
            TransferActionLog.Action.DOWNLOAD_FAILED, transfer.displayName, e.getMessage());
      }
      return false;
    } catch (Exception e) {
      LogUtils.e(TAG, "Transfer failed: " + transfer.displayName + " - " + e.getMessage());
      // Don't overwrite CANCELLED status with FAILED
      if (!isTransferCancelled(dao, transfer.id)) {
        dao.markFailed(transfer.id, e.getMessage(), System.currentTimeMillis());
        transferActionLog.log(
            isUpload
                ? TransferActionLog.Action.UPLOAD_FAILED
                : TransferActionLog.Action.DOWNLOAD_FAILED,
            transfer.displayName,
            e.getMessage());
      }
      if (!isUpload) {
        discardIncompleteDownload(transfer);
      } else if (transfer.retryCount + 1 >= transfer.maxRetries
          && (remoteWriteStartedFor == transfer.id || transfer.bytesTransferred > 0)) {
        // No further attempt will complete the file on the server: do not leave a truncated one
        // under the real name
        discardIncompleteUpload(share, transfer);
      }
      return false;
    }
  }

  /** The upload whose server file was opened for writing in this run, or -1. */
  private long remoteWriteStartedFor = -1;

  /**
   * Removes the local target of a download that did not complete, so no empty or truncated file is
   * left behind on the device. A complete copy (local size equals the known remote size) is kept.
   * The next attempt recreates the target in the same folder, see {@link #ensureDownloadTarget}.
   *
   * <p>A target outside a granted folder (a single file picked via "save as") cannot be recreated.
   * It is kept while automatic retries remain, since a retry rewrites it in place, and removed only
   * after the last attempt failed. Must be called after {@code markFailed}, with the transfer's
   * retry count as it was before that call.
   */
  private void discardIncompleteDownload(PendingTransfer transfer) {
    if (!"DOWNLOAD".equals(transfer.transferType) || transfer.localUri == null) return;
    if (transfer.keepTarget) return; // the user's own file, not written to yet
    ContentResolver resolver = getApplicationContext().getContentResolver();
    Uri uri = Uri.parse(transfer.localUri);
    boolean recreatable = SafDocumentUris.parentDocumentUri(uri) != null;
    boolean lastAttempt = transfer.retryCount + 1 >= transfer.maxRetries;
    if (!recreatable && !lastAttempt) return;
    long localSize = getLocalFileSize(resolver, uri);
    if (localSize < 0) return; // not accessible or already gone
    if (transfer.fileSize > 0 && localSize == transfer.fileSize) return;
    try {
      boolean deleted = DocumentsContract.deleteDocument(resolver, uri);
      transferActionLog.log(
          TransferActionLog.Action.DOWNLOAD_DISCARDED,
          transfer.displayName,
          localSize
              + " of "
              + transfer.fileSize
              + " bytes"
              + (deleted ? "" : ", could not delete"));
      LogUtils.w(
          TAG,
          "Discarded incomplete download "
              + transfer.displayName
              + " ("
              + localSize
              + " of "
              + transfer.fileSize
              + " bytes, deleted="
              + deleted
              + ")");
    } catch (Exception e) {
      LogUtils.w(
          TAG,
          "Could not discard incomplete download " + transfer.displayName + ": " + e.getMessage());
    }
  }

  /**
   * Deletes the remote file of an upload that the user cancelled while it ran, or that failed for
   * the last time after writing began, unless it is complete. Otherwise a truncated file with the
   * real name stays on the server and looks like a finished upload. A file it was meant to
   * overwrite is already replaced at this point.
   */
  private void discardIncompleteUpload(DiskShare share, PendingTransfer transfer) {
    try {
      long remoteSize = getRemoteFileSize(share, transfer.remotePath);
      long localSize =
          getLocalFileSize(
              getApplicationContext().getContentResolver(), Uri.parse(transfer.localUri));
      long expected = localSize >= 0 ? localSize : transfer.fileSize;
      if (remoteSize < 0 || (expected > 0 && remoteSize == expected)) {
        return;
      }
      share.rm(transfer.remotePath);
      LogUtils.i(
          TAG,
          "Removed incomplete remote file of unfinished upload "
              + transfer.displayName
              + " ("
              + remoteSize
              + " of "
              + expected
              + " bytes)");
    } catch (Exception e) {
      LogUtils.w(
          TAG,
          "Could not remove incomplete upload " + transfer.displayName + ": " + e.getMessage());
    }
  }

  /**
   * Makes sure the download target document exists, recreating it in its parent folder if an
   * earlier failed attempt discarded it. Returns the URI to write to and persists it when it
   * changed.
   *
   * @throws TargetLostException if the target is gone and cannot be recreated
   */
  private Uri ensureDownloadTarget(
      PendingTransferDao dao, ContentResolver resolver, PendingTransfer transfer)
      throws TargetLostException {
    Uri targetUri = Uri.parse(transfer.localUri);
    DocumentFile existing = DocumentFile.fromSingleUri(getApplicationContext(), targetUri);
    if (existing != null && existing.exists()) {
      return targetUri;
    }
    Uri parent = SafDocumentUris.parentDocumentUri(targetUri);
    if (parent == null) {
      throw new TargetLostException(
          "Local target is gone and its folder is unknown: " + transfer.localUri);
    }
    Uri recreated;
    try {
      String mime =
          transfer.mimeType == null || transfer.mimeType.isEmpty()
              ? "application/octet-stream"
              : transfer.mimeType;
      recreated = DocumentsContract.createDocument(resolver, parent, mime, transfer.displayName);
    } catch (Exception e) {
      throw new TargetLostException(
          "Could not recreate local target for " + transfer.displayName + ": " + e.getMessage());
    }
    if (recreated == null) {
      throw new TargetLostException("Could not recreate local target for " + transfer.displayName);
    }
    LogUtils.i(TAG, "Recreated local target for " + transfer.displayName + ": " + recreated);
    transfer.localUri = recreated.toString();
    dao.updateLocalUri(transfer.id, transfer.localUri, System.currentTimeMillis());
    return recreated;
  }

  /** The local download target vanished and could not be recreated. */
  private static class TargetLostException extends IOException {
    TargetLostException(String message) {
      super(message);
    }
  }

  /**
   * Uploads a file directly from SAF URI to SMB share without intermediate temp copy. Supports
   * resume by skipping already-transferred bytes.
   */
  private void processUpload(PendingTransferDao dao, DiskShare share, PendingTransfer transfer)
      throws Exception {
    ContentResolver resolver = getApplicationContext().getContentResolver();
    Uri sourceUri = Uri.parse(transfer.localUri);

    long localSize = getLocalFileSize(resolver, sourceUri);
    LogUtils.i(
        TAG,
        "Upload starting: file="
            + transfer.displayName
            + ", remotePath="
            + transfer.remotePath
            + ", localUri="
            + transfer.localUri
            + ", connectionId="
            + transfer.connectionId
            + ", fileSize="
            + transfer.fileSize
            + ", localFileSize="
            + localSize);

    long uploadStartTime = System.currentTimeMillis();

    try (InputStream rawIn = resolver.openInputStream(sourceUri)) {
      if (rawIn == null) {
        throw new IOException("Cannot open input stream for: " + transfer.displayName);
      }
      InputStream in = new BufferedInputStream(rawIn, BUFFER_SIZE);

      // Ensure parent directories exist
      String parentPath = getParentPath(transfer.remotePath);
      LogUtils.i(TAG, "Upload parentPath=" + parentPath + ", remotePath=" + transfer.remotePath);
      ensureRemoteDirectoryExists(share, parentPath);

      // Determine resume offset from actual remote file size (not DB progress)
      // to avoid gaps when progress was not saved before interruption.
      // NOTE: Resume does not take effect after a crash or device reboot because
      // resetActiveToRetry() in PendingTransferDao resets bytes_transferred to 0.
      // This is intentional for the current phase — uploads always restart from the
      // beginning after an unclean interruption.
      long resumeOffset = 0;
      if (transfer.bytesTransferred > 0) {
        long remoteSize = getRemoteFileSize(share, transfer.remotePath);
        if (remoteSize > 0) {
          resumeOffset = remoteSize;
          LogUtils.i(
              TAG,
              "Resume: DB progress="
                  + transfer.bytesTransferred
                  + ", actual remote size="
                  + remoteSize
                  + ", using remote size as offset");
        }
      }
      boolean resuming = resumeOffset > 0;

      try (File remoteFile =
          share.openFile(
              transfer.remotePath,
              EnumSet.of(AccessMask.GENERIC_WRITE),
              EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
              SMB2ShareAccess.ALL,
              resuming
                  ? SMB2CreateDisposition.FILE_OPEN_IF
                  : SMB2CreateDisposition.FILE_OVERWRITE_IF,
              null)) {

        remoteWriteStartedFor = transfer.id;
        OutputStream out = remoteFile.getOutputStream(resuming);

        if (resuming) {
          long skipped = skipFully(in, resumeOffset);
          if (skipped != resumeOffset) {
            LogUtils.w(
                TAG,
                "Could not skip to resume position ("
                    + skipped
                    + "/"
                    + resumeOffset
                    + "), restarting upload");
            transfer.bytesTransferred = 0;
            out.close();
            // Re-open for overwrite
            out =
                share
                    .openFile(
                        transfer.remotePath,
                        EnumSet.of(AccessMask.GENERIC_WRITE),
                        EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                        SMB2ShareAccess.ALL,
                        SMB2CreateDisposition.FILE_OVERWRITE_IF,
                        null)
                    .getOutputStream();
          } else {
            transfer.bytesTransferred = resumeOffset;
            LogUtils.i(
                TAG, "Resuming upload at byte " + resumeOffset + ": " + transfer.displayName);
          }
        }

        byte[] buffer = new byte[BUFFER_SIZE];
        int read;
        long bytesSinceLastSave = 0;

        while ((read = in.read(buffer)) != -1) {
          if (isStopped() || isTransferCancelled(dao, transfer.id)) {
            dao.updateProgress(transfer.id, transfer.bytesTransferred, System.currentTimeMillis());
            if (isTransferCancelled(dao, transfer.id)) {
              LogUtils.i(
                  TAG,
                  "Upload cancelled by user at byte "
                      + transfer.bytesTransferred
                      + ": "
                      + transfer.displayName);
              return;
            }
            // Only reset to PENDING if not already CANCELLED by user
            dao.updateStatusIfActive(transfer.id, "PENDING", System.currentTimeMillis());
            LogUtils.i(
                TAG,
                "Upload paused at byte " + transfer.bytesTransferred + ": " + transfer.displayName);
            return;
          }

          out.write(buffer, 0, read);
          transfer.bytesTransferred += read;
          bytesSinceLastSave += read;

          if (progressSaveDue(bytesSinceLastSave)) {
            dao.updateProgress(transfer.id, transfer.bytesTransferred, System.currentTimeMillis());
            updateTransferNotification(transfer);
            bytesSinceLastSave = 0;
            lastProgressSaveAt = android.os.SystemClock.elapsedRealtime();
          }
        }

        out.flush();
        long uploadDurationMs = System.currentTimeMillis() - uploadStartTime;
        double uploadDurationSec = uploadDurationMs / 1000.0;
        double throughputMBs =
            uploadDurationSec > 0
                ? (transfer.bytesTransferred / (1024.0 * 1024.0)) / uploadDurationSec
                : 0;
        LogUtils.i(
            TAG,
            "Upload stream completed: bytesTransferred="
                + transfer.bytesTransferred
                + ", file="
                + transfer.displayName
                + ", duration="
                + String.format("%.1f", uploadDurationSec)
                + "s, throughput="
                + String.format("%.2f", throughputMBs)
                + " MB/s");
      }
    }

    // Integrity check: compare actual remote file size against expected local file size
    long remoteSize = getRemoteFileSize(share, transfer.remotePath);
    localSize = getLocalFileSize(resolver, sourceUri);
    LogUtils.i(
        TAG,
        "Upload integrity check: remoteSize="
            + remoteSize
            + ", localSize="
            + localSize
            + ", expectedFileSize="
            + transfer.fileSize
            + ", file="
            + transfer.displayName);
    if (remoteSize >= 0 && localSize >= 0 && remoteSize != localSize) {
      throw new IOException(
          "Integrity check failed: remoteSize="
              + remoteSize
              + " localSize="
              + localSize
              + " bytes");
    }

    // Preserve local file timestamp on remote file
    setRemoteFileTimestamp(share, transfer, resolver);

    // Final progress update
    dao.updateProgress(transfer.id, transfer.bytesTransferred, System.currentTimeMillis());
  }

  /**
   * Sets the last modified time of the remote file to match the local source file's timestamp. This
   * preserves the original file timestamp on the server, matching the behavior of the legacy upload
   * and the FolderSyncWorker.
   */
  private void setRemoteFileTimestamp(
      DiskShare share, PendingTransfer transfer, ContentResolver resolver) {
    try {
      Uri sourceUri = Uri.parse(transfer.localUri);
      android.database.Cursor cursor = resolver.query(sourceUri, null, null, null, null);
      long lastModified = 0;
      if (cursor != null) {
        try {
          if (cursor.moveToFirst()) {
            int idx =
                cursor.getColumnIndex(
                    android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED);
            if (idx >= 0) {
              lastModified = cursor.getLong(idx);
            }
          }
        } finally {
          cursor.close();
        }
      }

      if (lastModified > 0) {
        setRemoteFileLastModified(share, transfer.remotePath, lastModified);
        LogUtils.i(
            TAG,
            "Preserved timestamp on remote file: "
                + transfer.displayName
                + " ("
                + lastModified
                + ")");
      } else {
        LogUtils.w(TAG, "Could not read local file timestamp for: " + transfer.displayName);
      }
    } catch (Exception e) {
      LogUtils.w(
          TAG, "Failed to preserve timestamp for: " + transfer.displayName + ": " + e.getMessage());
    }
  }

  /** Sets the last modified time of a remote file. */
  private void setRemoteFileLastModified(DiskShare share, String remotePath, long timeMillis) {
    try (File remoteFile =
        share.openFile(
            remotePath,
            EnumSet.of(AccessMask.FILE_READ_ATTRIBUTES, AccessMask.FILE_WRITE_ATTRIBUTES),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null)) {
      FileBasicInformation currentInfo = remoteFile.getFileInformation().getBasicInformation();
      com.hierynomus.msdtyp.FileTime newTime =
          com.hierynomus.msdtyp.FileTime.ofEpochMillis(timeMillis);
      FileBasicInformation newInfo =
          new FileBasicInformation(
              currentInfo.getCreationTime(),
              currentInfo.getLastAccessTime(),
              newTime,
              currentInfo.getChangeTime(),
              currentInfo.getFileAttributes());
      remoteFile.setFileInformation(newInfo);
      LogUtils.d(TAG, "Set remote lastWriteTime for: " + remotePath);
    } catch (Exception e) {
      LogUtils.w(
          TAG, "Could not set last modified time for: " + remotePath + ": " + e.getMessage());
    }
  }

  /**
   * Resolves a DOWNLOAD_DIRECTORY transfer by recursively listing the remote directory and
   * enqueuing individual DOWNLOAD transfers for each file found. The directory transfer itself is
   * marked as COMPLETED once all child transfers have been enqueued. This runs inside the worker
   * which has its own SMB connection, avoiding dependency on the UI-layer SMB session.
   */
  private void processDirectoryDownload(
      PendingTransferDao dao, DiskShare share, PendingTransfer transfer) throws Exception {
    Uri destFolderUri = Uri.parse(transfer.localUri);
    DocumentFile destDir = DocumentFile.fromTreeUri(getApplicationContext(), destFolderUri);
    if (destDir == null || !destDir.isDirectory()) {
      throw new IOException("Invalid destination folder: " + transfer.localUri);
    }

    // Create a subdirectory matching the remote directory name
    DocumentFile subDir = destDir.findFile(transfer.displayName);
    if (subDir == null || !subDir.isDirectory()) {
      subDir = destDir.createDirectory(transfer.displayName);
    }
    if (subDir == null) {
      throw new IOException("Cannot create local directory: " + transfer.displayName);
    }

    List<PendingTransfer> childTransfers = new ArrayList<>();
    collectDirectoryFiles(
        share,
        transfer.remotePath,
        subDir,
        transfer.connectionId,
        transfer.batchId,
        childTransfers);

    if (!childTransfers.isEmpty()) {
      dao.insertAll(childTransfers);
      LogUtils.i(
          TAG,
          "Directory resolved: "
              + transfer.displayName
              + " -> "
              + childTransfers.size()
              + " files enqueued");
    } else {
      LogUtils.i(TAG, "Directory was empty: " + transfer.displayName);
    }

    // Remove the directory placeholder so only individual files are visible in the queue
    dao.deleteByIds(java.util.Collections.singletonList(transfer.id));
  }

  /**
   * Recursively collects all files from a remote directory and creates corresponding SAF documents
   * and PendingTransfer entries.
   */
  private void collectDirectoryFiles(
      DiskShare share,
      String remotePath,
      DocumentFile localDir,
      String connectionId,
      String batchId,
      List<PendingTransfer> outTransfers)
      throws IOException {
    List<com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation> entries;
    try {
      entries = share.list(remotePath);
    } catch (Exception e) {
      throw new IOException("Failed to list remote directory: " + remotePath, e);
    }

    // One listing per folder: SAF providers silently rename a new document to "name (1)" when
    // the name is taken, so an existing child must be reused rather than created again. This
    // also keeps a re-download of a partially present folder from piling up duplicates.
    Map<String, DocumentFile> localChildren = indexChildren(localDir);

    for (com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation entry : entries) {
      String name = entry.getFileName();
      if (".".equals(name) || "..".equals(name)) continue;

      String childPath =
          remotePath.endsWith("/") || remotePath.endsWith("\\")
              ? remotePath + name
              : remotePath + "\\" + name;

      boolean isDir =
          (entry.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0;

      DocumentFile existing = lookupChild(localChildren, name);
      if (isDir) {
        DocumentFile childDir = existing != null && existing.isDirectory() ? existing : null;
        if (childDir == null) {
          childDir = localDir.createDirectory(name);
        }
        if (childDir == null) {
          LogUtils.w(TAG, "Cannot create local subdirectory: " + name);
          continue;
        }
        collectDirectoryFiles(share, childPath, childDir, connectionId, batchId, outTransfers);
      } else {
        DocumentFile localFile = existing != null && existing.isFile() ? existing : null;
        if (localFile != null) {
          LogUtils.i(TAG, "Reusing existing local file for download (overwrite): " + name);
        } else {
          localFile = localDir.createFile("application/octet-stream", name);
        }
        if (localFile == null) {
          LogUtils.w(TAG, "Cannot create local file for download: " + name);
          continue;
        }

        PendingTransfer t = new PendingTransfer();
        t.transferType = "DOWNLOAD";
        t.keepTarget = existing != null && existing.isFile();
        t.localUri = localFile.getUri().toString();
        t.remotePath = childPath;
        t.connectionId = connectionId;
        t.displayName = name;
        t.mimeType = "application/octet-stream";
        t.fileSize = entry.getEndOfFile();
        t.bytesTransferred = 0;
        t.status = "PENDING";
        t.createdAt = System.currentTimeMillis();
        t.updatedAt = System.currentTimeMillis();
        t.batchId = batchId;
        t.sortOrder = outTransfers.size();
        outTransfers.add(t);
      }
    }
  }

  /** Downloads a file from SMB share directly to the local SAF URI. */
  private void processDownload(PendingTransferDao dao, DiskShare share, PendingTransfer transfer)
      throws Exception {
    ContentResolver resolver = getApplicationContext().getContentResolver();
    Uri targetUri = ensureDownloadTarget(dao, resolver, transfer);

    LogUtils.i(
        TAG,
        "Download starting: file="
            + transfer.displayName
            + ", remotePath="
            + transfer.remotePath
            + ", localUri="
            + transfer.localUri
            + ", connectionId="
            + transfer.connectionId
            + ", fileSize="
            + transfer.fileSize);

    // Get remote file size if not already known
    long remoteSize = getRemoteFileSize(share, transfer.remotePath);
    LogUtils.i(
        TAG,
        "Remote file size for "
            + transfer.displayName
            + ": "
            + remoteSize
            + " bytes (known fileSize="
            + transfer.fileSize
            + ")");
    if (transfer.fileSize <= 0 && remoteSize > 0) {
      transfer.fileSize = remoteSize;
      dao.updateProgress(transfer.id, transfer.bytesTransferred, System.currentTimeMillis());
    }

    // Always start fresh
    transfer.bytesTransferred = 0;
    long downloadStartTime = System.currentTimeMillis();
    long remoteTimestamp = 0;

    try (File remoteFile =
        share.openFile(
            transfer.remotePath,
            EnumSet.of(AccessMask.GENERIC_READ),
            EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null)) {

      // Capture the remote lastWriteTime for timestamp preservation after the download
      try {
        remoteTimestamp =
            remoteFile
                .getFileInformation()
                .getBasicInformation()
                .getLastWriteTime()
                .toEpochMillis();
      } catch (Exception e) {
        LogUtils.w(
            TAG,
            "Could not read remote lastWriteTime for: "
                + transfer.displayName
                + ": "
                + e.getMessage());
      }

      // From here on the old content of the target is gone: it is no longer the user's own copy.
      if (transfer.keepTarget) {
        dao.clearKeepTarget(transfer.id);
        transfer.keepTarget = false;
      }
      OutputStream rawOut =
          de.schliweb.sambalite.util.SafStreams.openForOverwrite(resolver, targetUri);
      if (rawOut == null) {
        throw new IOException("Cannot open SAF output stream for: " + transfer.displayName);
      }

      try (OutputStream out = new BufferedOutputStream(rawOut, BUFFER_SIZE)) {
        boolean finished;
        if (remoteSize >= PARALLEL_DOWNLOAD_THRESHOLD) {
          LogUtils.i(
              TAG,
              "Using parallel download ("
                  + PARALLEL_READERS
                  + " readers, "
                  + PARALLEL_CHUNK_SIZE
                  + " byte chunks) for: "
                  + transfer.displayName);
          finished = downloadParallel(dao, transfer, remoteFile, out, remoteSize);
        } else {
          finished = downloadStreamed(dao, transfer, remoteFile, out);
        }
        if (!finished) {
          return; // cancelled or paused; state has already been persisted
        }
        out.flush();
      }
    }

    long downloadDurationMs = System.currentTimeMillis() - downloadStartTime;
    double downloadDurationSec = downloadDurationMs / 1000.0;
    double throughputMBs =
        downloadDurationSec > 0
            ? (transfer.bytesTransferred / (1024.0 * 1024.0)) / downloadDurationSec
            : 0;
    LogUtils.i(
        TAG,
        "Download complete: "
            + transfer.bytesTransferred
            + " bytes, file="
            + transfer.displayName
            + ", duration="
            + String.format("%.1f", downloadDurationSec)
            + "s, throughput="
            + String.format("%.2f", throughputMBs)
            + " MB/s");

    // Integrity check: compare actual local file size against remote file size
    long localSize = getLocalFileSize(resolver, targetUri);
    remoteSize = getRemoteFileSize(share, transfer.remotePath);
    LogUtils.i(
        TAG,
        "Download integrity check: localSize="
            + localSize
            + ", remoteSize="
            + remoteSize
            + ", file="
            + transfer.displayName);
    if (localSize >= 0 && remoteSize >= 0 && localSize != remoteSize) {
      throw new IOException(
          "Integrity check failed: localSize="
              + localSize
              + " remoteSize="
              + remoteSize
              + " bytes");
    }
    if (localSize < 0 || remoteSize < 0) {
      LogUtils.w(
          TAG,
          "Download integrity check skipped: localSize="
              + localSize
              + ", remoteSize="
              + remoteSize
              + ", file="
              + transfer.displayName);
    }

    // Preserve the remote timestamp on the downloaded local file (best-effort via SAF/MediaStore)
    if (remoteTimestamp > 0) {
      TimestampUtils.trySetLastModified(getApplicationContext(), targetUri, remoteTimestamp);
    } else {
      LogUtils.w(
          TAG,
          "[TIMESTAMP] Download completed without valid remote timestamp: " + transfer.displayName);
    }

    // Final progress update
    dao.updateProgress(transfer.id, transfer.bytesTransferred, System.currentTimeMillis());
  }

  /**
   * Downloads a file using multiple concurrently outstanding SMB READ requests. The SMB connection
   * multiplexes the requests over the same TCP connection, hiding network round-trip latency and
   * keeping the pipe full. Chunks are written to the output stream strictly in order.
   *
   * @return true if the download finished, false if it was cancelled or paused (state persisted)
   */
  private boolean downloadParallel(
      PendingTransferDao dao,
      PendingTransfer transfer,
      File remoteFile,
      OutputStream out,
      long fileSize)
      throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(PARALLEL_READERS);
    ExecutorService writer = Executors.newSingleThreadExecutor();
    try {
      ArrayDeque<Future<byte[]>> inFlight = new ArrayDeque<>(PARALLEL_READERS);
      ArrayDeque<Future<?>> pendingWrites = new ArrayDeque<>(PARALLEL_WRITE_QUEUE + 1);
      long submitOffset = 0;
      long[] counters = new long[2]; // [0]=bytesSinceLastSave, [1]=bytesSinceLastDiskCheck

      while (submitOffset < fileSize || !inFlight.isEmpty()) {
        // Keep the read pipeline full
        while (inFlight.size() < PARALLEL_READERS && submitOffset < fileSize) {
          final long offset = submitOffset;
          final int length = (int) Math.min(PARALLEL_CHUNK_SIZE, fileSize - offset);
          submitOffset += length;
          inFlight.add(pool.submit(() -> readChunk(remoteFile, offset, length)));
        }

        final byte[] chunk = inFlight.remove().get();

        // Hand the chunk to the dedicated writer thread so slow SAF/disk writes never stall
        // the SMB read pipeline. Writes stay strictly in order (single writer thread).
        pendingWrites.add(
            writer.submit(
                () -> {
                  out.write(chunk);
                  return null;
                }));
        // Bound the write queue to cap memory usage and surface write errors early
        while (pendingWrites.size() > PARALLEL_WRITE_QUEUE) {
          pendingWrites.remove().get();
        }

        transfer.bytesTransferred += chunk.length;
        counters[0] += chunk.length;
        counters[1] += chunk.length;

        if (!downloadCheckpoint(dao, transfer, counters)) {
          for (Future<byte[]> f : inFlight) {
            f.cancel(true);
          }
          return false;
        }
      }

      // Wait for all outstanding writes to hit the output stream before returning
      while (!pendingWrites.isEmpty()) {
        pendingWrites.remove().get();
      }
      return true;
    } finally {
      pool.shutdownNow();
      writer.shutdownNow();
    }
  }

  /** Reads exactly {@code length} bytes starting at {@code offset} from the remote file. */
  private static byte[] readChunk(File remoteFile, long offset, int length) throws IOException {
    byte[] buf = new byte[length];
    int pos = 0;
    while (pos < length) {
      int read = remoteFile.read(buf, offset + pos, pos, length - pos);
      if (read < 0) {
        throw new IOException("Unexpected EOF at offset " + (offset + pos));
      }
      pos += read;
    }
    return buf;
  }

  /**
   * Downloads a file via a sequential input stream with a single-buffer prefetch (used for small
   * files or when the remote size is unknown).
   *
   * @return true if the download finished, false if it was cancelled or paused (state persisted)
   */
  private boolean downloadStreamed(
      PendingTransferDao dao, PendingTransfer transfer, File remoteFile, OutputStream out)
      throws Exception {
    try (InputStream in = remoteFile.getInputStream()) {
      byte[] bufferA = new byte[BUFFER_SIZE];
      byte[] bufferB = new byte[BUFFER_SIZE];
      long[] counters = new long[2]; // [0]=bytesSinceLastSave, [1]=bytesSinceLastDiskCheck

      ExecutorService prefetchExecutor = Executors.newSingleThreadExecutor();
      try {
        int read = in.read(bufferA);
        while (read != -1) {
          final byte[] nextBuf = bufferB;
          Future<Integer> prefetchFuture = prefetchExecutor.submit(() -> in.read(nextBuf));

          out.write(bufferA, 0, read);

          transfer.bytesTransferred += read;
          counters[0] += read;
          counters[1] += read;

          if (!downloadCheckpoint(dao, transfer, counters)) {
            prefetchFuture.cancel(true);
            return false;
          }

          read = prefetchFuture.get();

          byte[] tmp = bufferA;
          bufferA = bufferB;
          bufferB = tmp;
        }
      } finally {
        prefetchExecutor.shutdownNow();
      }
    }
    return true;
  }

  /**
   * Whether the progress should be saved now: after {@link #PROGRESS_SAVE_INTERVAL} bytes, or after
   * {@link #PROGRESS_SAVE_MILLIS} once any bytes have moved since the last save.
   *
   * @param bytesSinceLastSave bytes transferred since the progress was last saved
   * @return true if the progress should be saved
   */
  private boolean progressSaveDue(long bytesSinceLastSave) {
    return isProgressSaveDue(
        bytesSinceLastSave, android.os.SystemClock.elapsedRealtime() - lastProgressSaveAt);
  }

  /**
   * Pure decision behind {@link #progressSaveDue(long)}.
   *
   * @param bytesSinceLastSave bytes transferred since the progress was last saved
   * @param millisSinceLastSave time since the progress was last saved
   * @return true if the progress should be saved
   */
  static boolean isProgressSaveDue(long bytesSinceLastSave, long millisSinceLastSave) {
    return bytesSinceLastSave >= PROGRESS_SAVE_INTERVAL
        || (bytesSinceLastSave > 0 && millisSinceLastSave >= PROGRESS_SAVE_MILLIS);
  }

  /**
   * Periodic checkpoint during a download: persists progress, updates the notification, verifies
   * available disk space and evaluates stop/cancellation requests.
   *
   * @param counters mutable pair of [bytesSinceLastSave, bytesSinceLastDiskCheck]
   * @return true if the download should continue, false if it was cancelled or paused (progress and
   *     status have already been persisted)
   * @throws IOException if the device is running out of disk space
   */
  private boolean downloadCheckpoint(
      PendingTransferDao dao, PendingTransfer transfer, long[] counters) throws IOException {
    if (progressSaveDue(counters[0])) {
      if (counters[1] >= DISK_CHECK_INTERVAL) {
        if (!hasEnoughDiskSpace(transfer)) {
          dao.updateProgress(transfer.id, transfer.bytesTransferred, System.currentTimeMillis());
          dao.updateStatusIfActive(transfer.id, "PENDING", System.currentTimeMillis());
          LogUtils.e(
              TAG,
              "Download aborted \u2013 disk space low at byte "
                  + transfer.bytesTransferred
                  + ": "
                  + transfer.displayName);
          throw new IOException("Insufficient disk space");
        }
        counters[1] = 0;
      }
      dao.updateProgress(transfer.id, transfer.bytesTransferred, System.currentTimeMillis());
      updateTransferNotification(transfer);
      counters[0] = 0;
      lastProgressSaveAt = android.os.SystemClock.elapsedRealtime();
    }

    if (isStopped() || isTransferCancelled(dao, transfer.id)) {
      dao.updateProgress(transfer.id, transfer.bytesTransferred, System.currentTimeMillis());
      if (isTransferCancelled(dao, transfer.id)) {
        LogUtils.i(
            TAG,
            "Download cancelled by user at byte "
                + transfer.bytesTransferred
                + ": "
                + transfer.displayName);
        return false;
      }
      dao.updateStatusIfActive(transfer.id, "PENDING", System.currentTimeMillis());
      LogUtils.i(
          TAG,
          "Download paused at byte " + transfer.bytesTransferred + ": " + transfer.displayName);
      return false;
    }
    return true;
  }

  /**
   * Checks whether the given transfer has been cancelled by the user (via queue UI). This allows
   * individual transfer cancellation while the worker continues processing others.
   */
  private boolean isTransferCancelled(PendingTransferDao dao, long transferId) {
    String status = dao.getStatus(transferId);
    return status == null || "CANCELLED".equals(status);
  }

  private void updateTransferNotification(PendingTransfer transfer) {
    String content = transfer.displayName;
    if (transfer.fileSize > 0) {
      int pct = (int) (transfer.bytesTransferred * 100 / transfer.fileSize);
      content = transfer.displayName + " • " + pct + "%";
    }
    updateNotification(getApplicationContext().getString(R.string.transfer_title), content);
  }

  /** Skips exactly {@code n} bytes from the input stream. Returns the actual number skipped. */
  private long skipFully(InputStream in, long n) throws IOException {
    long remaining = n;
    byte[] skipBuffer = new byte[BUFFER_SIZE];
    while (remaining > 0) {
      int toRead = (int) Math.min(skipBuffer.length, remaining);
      int read = in.read(skipBuffer, 0, toRead);
      if (read < 0) break;
      remaining -= read;
    }
    return n - remaining;
  }

  /** Returns the parent path of a remote file path, or empty string for root-level files. */
  private String getParentPath(String remotePath) {
    if (remotePath == null) return "";
    String normalized = remotePath.replace('/', '\\');
    int lastSep = normalized.lastIndexOf('\\');
    return lastSep > 0 ? normalized.substring(0, lastSep) : "";
  }

  /** Ensures a remote directory exists, creating it recursively if needed. */
  private void ensureRemoteDirectoryExists(DiskShare share, String path) {
    if (path == null || path.isEmpty()) return;

    String smbPath = path.replace('/', '\\');
    String[] parts = smbPath.split("\\\\");
    StringBuilder current = new StringBuilder();

    for (String part : parts) {
      if (part.isEmpty()) continue;
      if (current.length() > 0) current.append("\\");
      current.append(part);

      String dirPath = current.toString();
      try {
        if (!share.folderExists(dirPath)) {
          share.mkdir(dirPath);
          LogUtils.d(TAG, "Created remote directory: " + dirPath);
        }
      } catch (Exception e) {
        LogUtils.w(TAG, "Could not create remote directory " + dirPath + ": " + e.getMessage());
      }
    }
  }

  /** Returns the local file size via SAF ContentResolver, or -1 on error. */
  private long getLocalFileSize(ContentResolver resolver, Uri uri) {
    try (Cursor cursor = resolver.query(uri, null, null, null, null)) {
      if (cursor != null && cursor.moveToFirst()) {
        int idx = cursor.getColumnIndex(OpenableColumns.SIZE);
        if (idx >= 0 && !cursor.isNull(idx)) {
          return cursor.getLong(idx);
        }
      }
    } catch (Exception e) {
      LogUtils.w(TAG, "Could not query local file size: " + e.getMessage());
    }
    return -1;
  }

  /** Returns the remote file size, or -1 on error. */
  private long getRemoteFileSize(DiskShare share, String remotePath) {
    try (File remoteFile =
        share.openFile(
            remotePath,
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null)) {
      return remoteFile.getFileInformation().getStandardInformation().getEndOfFile();
    } catch (Exception e) {
      LogUtils.w(TAG, "Could not get remote file size for: " + remotePath);
      return -1;
    }
  }

  /**
   * Deletes the source file if it resides in the shared_text cache directory (i.e. it was created
   * by ShareReceiverActivity for a text share). Called after successful upload.
   */
  private void cleanupSharedTextSourceFile(PendingTransfer transfer) {
    if (transfer.localUri == null) return;
    try {
      Uri uri = Uri.parse(transfer.localUri);
      if (!"file".equals(uri.getScheme())) return;
      java.io.File sourceFile = new java.io.File(uri.getPath());
      java.io.File sharedTextDir =
          new java.io.File(getApplicationContext().getCacheDir(), "shared_text");
      if (sourceFile.exists()
          && sourceFile.getParentFile() != null
          && sourceFile.getParentFile().equals(sharedTextDir)) {
        if (sourceFile.delete()) {
          LogUtils.d(TAG, "Deleted shared text cache file: " + sourceFile.getName());
        }
      }
    } catch (Exception e) {
      LogUtils.w(TAG, "Failed to clean up shared text source file: " + e.getMessage());
    }
  }

  private void sendTransferCompletedBroadcast(PendingTransfer transfer) {
    // Uploads change the remote directory contents. Mark the file browser as stale so it
    // refreshes on the next resume — the live broadcast below is only received while the
    // browser is in the foreground (e.g. not while the user is in the transfer queue UI).
    if ("UPLOAD".equals(transfer.transferType)) {
      PreferenceUtils.setNeedsRefresh(getApplicationContext(), true);
    }
    Intent intent = new Intent(ACTION_TRANSFER_COMPLETED);
    intent.setPackage(getApplicationContext().getPackageName());
    intent.putExtra(EXTRA_DISPLAY_NAME, transfer.displayName);
    intent.putExtra(EXTRA_REMOTE_PATH, transfer.remotePath);
    intent.putExtra(EXTRA_TRANSFER_TYPE, transfer.transferType);
    getApplicationContext().sendBroadcast(intent);
  }

  private void cleanup(PendingTransferDao dao) {
    try {
      long cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(CLEANUP_AGE_DAYS);
      int deleted = dao.cleanupOld(cutoff);
      if (deleted > 0) {
        LogUtils.i(TAG, "Cleaned up " + deleted + " old transfer entries");
      }
    } catch (Exception e) {
      LogUtils.w(TAG, "Cleanup failed: " + e.getMessage());
    }
    // Persisted grants count against Android's per-app cap, so drop the ones no upload needs
    int released = UploadSourceGrants.releaseUnreferenced(getApplicationContext(), dao);
    if (released > 0) {
      LogUtils.i(TAG, "Released " + released + " unreferenced upload source grants");
    }
  }

  /**
   * Creates an SMBClient configured based on the connection's encryption and signing settings.
   * Mirrors the configuration logic from {@code FolderSyncWorker.createSmbClient()}.
   */
  private SMBClient createSmbClient(SmbConnection connection) {
    boolean encrypt = false;
    boolean sign = false;
    boolean async = false;
    try {
      encrypt = connection.isEncryptData();
      sign = connection.isSigningRequired();
      async = connection.isAsyncTransport();
    } catch (Throwable ignored) {
    }

    SmbConfig.Builder builder =
        SmbClientConfigs.builder().withEncryptData(encrypt).withSigningRequired(sign);
    applyTransferBufferSizes(builder);

    if (async) {
      builder.withTransportLayerFactory(new AsyncDirectTcpTransportFactory<>());
      LogUtils.i(TAG, "Using AsyncDirectTcpTransport for improved transfer performance");
    }

    try {
      builder.withDialects(
          com.hierynomus.mssmb2.SMB2Dialect.SMB_3_1_1,
          com.hierynomus.mssmb2.SMB2Dialect.SMB_3_0_2,
          com.hierynomus.mssmb2.SMB2Dialect.SMB_3_0,
          com.hierynomus.mssmb2.SMB2Dialect.SMB_2_1,
          com.hierynomus.mssmb2.SMB2Dialect.SMB_2_0_2);
    } catch (Throwable ignored) {
    }

    LogUtils.d(
        TAG, "SMB client config: encrypt=" + encrypt + ", sign=" + sign + ", async=" + async);
    return new SMBClient(builder.build());
  }

  /**
   * Applies the larger transfer buffer sizes to the given config builder. Falls back to SMBJ
   * defaults if the running SMBJ version rejects these values.
   */
  private static void applyTransferBufferSizes(SmbConfig.Builder builder) {
    try {
      builder
          .withReadBufferSize(TRANSFER_BUFFER_SIZE)
          .withWriteBufferSize(TRANSFER_BUFFER_SIZE)
          .withTransactBufferSize(TRANSFER_BUFFER_SIZE);
    } catch (Throwable ignored) {
      /* keep SMBJ defaults if the running SMBJ version rejects these values */
    }
  }

  /**
   * Checks whether the device has enough free disk space to continue transfers.
   *
   * @return true if available space >= MIN_DISK_SPACE_BYTES, false otherwise
   */
  private boolean hasEnoughDiskSpace() {
    return EnhancedFileUtils.hasEnoughDiskSpaceForTarget(getApplicationContext(), null);
  }

  /**
   * Records a low disk space abort in the transfer activity log, with the free space of the volume
   * the given download writes to (or of the shared storage if there is none).
   */
  private void logLowSpaceAbort(String what, @Nullable PendingTransfer transfer) {
    Uri target =
        transfer != null && "DOWNLOAD".equals(transfer.transferType) && transfer.localUri != null
            ? Uri.parse(transfer.localUri)
            : null;
    transferActionLog.log(
        TransferActionLog.Action.ABORTED_LOW_SPACE,
        what,
        EnhancedFileUtils.describeFreeSpace(getApplicationContext(), target));
  }

  /**
   * Marks all queued transfers failed with a readable reason when the queue stops for lack of
   * storage. The worker ends with failure and is not started again by itself, so without this the
   * transfers would stay "pending" with no hint why; "Retry" in the queue starts them again.
   */
  private void failQueuedForLowSpace(PendingTransferDao dao) {
    try {
      int failed =
          dao.markQueuedFailedPermanently(
              getApplicationContext().getString(R.string.transfer_error_low_space),
              System.currentTimeMillis());
      LogUtils.w(TAG, "Low storage: marked " + failed + " queued transfers failed");
    } catch (Exception e) {
      LogUtils.e(TAG, "Could not mark transfers failed (disk/DB full?): " + e.getMessage());
    }
  }

  /**
   * Marks the queued downloads of a connection failed when the storage they write to is full. This
   * also ends the batch loop for them, which would otherwise pick them up again and again.
   */
  private void failQueuedDownloadsForLowSpace(PendingTransferDao dao, String connectionId) {
    try {
      int failed =
          dao.markQueuedDownloadsFailedPermanently(
              connectionId,
              getApplicationContext().getString(R.string.transfer_error_low_space),
              System.currentTimeMillis());
      LogUtils.w(TAG, "Low storage: marked " + failed + " queued downloads failed");
    } catch (Exception e) {
      LogUtils.e(TAG, "Could not mark downloads failed (disk/DB full?): " + e.getMessage());
    }
  }

  /**
   * Checks the storage volume a download writes to. The SAF target may live on an SD card, which
   * the primary external storage check would never notice. Uploads only need internal space.
   */
  private boolean hasEnoughDiskSpace(PendingTransfer transfer) {
    if ("UPLOAD".equals(transfer.transferType) || transfer.localUri == null) {
      return hasEnoughDiskSpace();
    }
    return EnhancedFileUtils.hasEnoughDiskSpaceForTarget(
        getApplicationContext(), Uri.parse(transfer.localUri));
  }

  /**
   * Checks that a download fits on its target volume with the minimum left free. Before, only the
   * minimum of 10 MB was required, so a download could fill the storage or fail half way.
   */
  private boolean hasRoomFor(PendingTransfer transfer) {
    if (!"DOWNLOAD".equals(transfer.transferType) || transfer.localUri == null) {
      return true;
    }
    long remaining = transfer.fileSize - Math.max(0, transfer.bytesTransferred);
    return EnhancedFileUtils.hasRoomForDownload(
        getApplicationContext(), Uri.parse(transfer.localUri), remaining);
  }

  /** Lists a local folder once and indexes its children by name (NFC-normalized). */
  private static Map<String, DocumentFile> indexChildren(DocumentFile dir) {
    Map<String, DocumentFile> byName = new HashMap<>();
    try {
      for (DocumentFile child : dir.listFiles()) {
        String childName = child.getName();
        if (childName != null) {
          byName.put(Normalizer.normalize(childName, Normalizer.Form.NFC), child);
        }
      }
    } catch (Exception e) {
      LogUtils.w(TAG, "Could not list local folder " + dir.getUri() + ": " + e.getMessage());
    }
    return byName;
  }

  /** Exact (NFC) lookup first, then case-insensitive, as SMB names are case-insensitive. */
  private static DocumentFile lookupChild(Map<String, DocumentFile> byName, String name) {
    String key = Normalizer.normalize(name, Normalizer.Form.NFC);
    DocumentFile hit = byName.get(key);
    if (hit != null) return hit;
    for (Map.Entry<String, DocumentFile> e : byName.entrySet()) {
      if (e.getKey().equalsIgnoreCase(key)) return e.getValue();
    }
    return null;
  }

  private AuthenticationContext createAuthContext(SmbConnection connection) {
    String domain = connection.getDomain() != null ? connection.getDomain() : "";
    String username = connection.getUsername() != null ? connection.getUsername() : "";
    String password = connection.getPassword() != null ? connection.getPassword() : "";

    if (username.isEmpty() && password.isEmpty()) {
      return AuthenticationContext.guest();
    }

    return new AuthenticationContext(username, password.toCharArray(), domain);
  }

  /** Extracts the share name from the full share path. */
  private String getShareName(String sharePath) {
    if (sharePath == null || sharePath.isEmpty()) return "";

    String path = sharePath;
    while (path.startsWith("/") || path.startsWith("\\")) {
      path = path.substring(1);
    }

    int slashIndex = path.indexOf('/');
    if (slashIndex == -1) slashIndex = path.indexOf('\\');

    return slashIndex == -1 ? path : path.substring(0, slashIndex);
  }
}
