/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.stream;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.data.repository.SmbFileStream;
import de.schliweb.sambalite.data.repository.SmbRepository;
import de.schliweb.sambalite.ui.utils.TransferErrorText;
import de.schliweb.sambalite.util.EnhancedFileUtils;
import de.schliweb.sambalite.util.LogUtils;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.inject.Singleton;

/**
 * Owns the single active video stream: prepares the SMB stream, starts the loopback HTTP server,
 * keeps the foreground service alive and stops the stream after five idle minutes or on request.
 */
@Singleton
public class MediaStreamManager {

  private static final String TAG = "MediaStreamManager";

  /** How long a stream may go without any HTTP request/response activity before it stops. */
  public static final long IDLE_TIMEOUT_MS = 5 * 60 * 1000L;

  private static final long IDLE_CHECK_INTERVAL_MS = 30 * 1000L;

  /** Information passed to the caller once the stream is ready for the external player. */
  public static final class StreamInfo {
    private final String url;
    private final String mimeType;
    private final String fileName;

    StreamInfo(String url, String mimeType, String fileName) {
      this.url = url;
      this.mimeType = mimeType;
      this.fileName = fileName;
    }

    public @NonNull String getUrl() {
      return url;
    }

    public @NonNull String getMimeType() {
      return mimeType;
    }

    public @NonNull String getFileName() {
      return fileName;
    }
  }

  /** Callback for the asynchronous start. Called on the main thread. */
  public interface StartCallback {
    void onReady(@NonNull StreamInfo info);

    void onError(@NonNull String message);
  }

  private final Context appContext;
  private final SmbRepository smbRepository;
  private final Handler mainHandler = new Handler(Looper.getMainLooper());
  private final ExecutorService prepareExecutor =
      Executors.newCachedThreadPool(daemonFactory("MediaStreamPrepare"));
  private final ExecutorService cleanupExecutor =
      Executors.newCachedThreadPool(daemonFactory("MediaStreamCleanup"));
  private final AtomicLong nextRequestId = new AtomicLong(1);

  private final Object lock = new Object();
  private long currentRequestId = 0;
  private boolean preparing = false;
  private ActiveSession activeSession;
  private StartCallback pendingCallback;

  public MediaStreamManager(@NonNull Context context, @NonNull SmbRepository smbRepository) {
    this.appContext = context.getApplicationContext();
    this.smbRepository = smbRepository;
  }

  /** Whether a stream is being prepared or currently active; used by the foreground service. */
  public boolean isActiveOrPreparing() {
    synchronized (lock) {
      return preparing || activeSession != null;
    }
  }

  /**
   * Starts a new stream, replacing any current stream or preparation. The callback is invoked on
   * the main thread when the stream URL is ready or when preparation fails.
   *
   * @return the request id, which can be passed to {@link #cancelRequest(long)}
   */
  public long startStream(
      @NonNull SmbConnection connection,
      @NonNull SmbFileItem file,
      @NonNull StartCallback callback) {
    long requestId = nextRequestId.incrementAndGet();
    ActiveSession previous;
    synchronized (lock) {
      previous = activeSession;
      activeSession = null;
      currentRequestId = requestId;
      preparing = true;
      pendingCallback = callback;
    }
    if (previous != null) {
      closeSessionResources(previous);
    }

    String directoryPath = parentDirectory(file.getPath());
    try {
      MediaStreamService.start(appContext, file.getName(), connection.getId(), directoryPath);
    } catch (Throwable t) {
      LogUtils.e(TAG, "Could not start streaming service: " + t.getMessage());
      synchronized (lock) {
        if (currentRequestId == requestId) {
          currentRequestId = nextRequestId.incrementAndGet();
          preparing = false;
          pendingCallback = null;
        }
      }
      MediaStreamService.stop(appContext);
      String message = TransferErrorText.reasonFor(appContext, t);
      mainHandler.post(() -> callback.onError(message));
      return requestId;
    }

    prepareExecutor.execute(() -> prepare(requestId, connection, file));
    return requestId;
  }

  /** Cancels a pending preparation or stops the stream that belongs to the request. */
  public void cancelRequest(long requestId) {
    ActiveSession session = null;
    synchronized (lock) {
      if (currentRequestId != requestId) {
        return;
      }
      currentRequestId = nextRequestId.incrementAndGet();
      preparing = false;
      pendingCallback = null;
      if (activeSession != null && activeSession.requestId == requestId) {
        session = activeSession;
        activeSession = null;
      }
    }
    if (session != null) {
      closeSessionResources(session);
    }
    MediaStreamService.stop(appContext);
  }

  /** Stops the active stream or pending preparation (e.g. from the notification Stop action). */
  public void stopActiveSession() {
    ActiveSession session;
    synchronized (lock) {
      currentRequestId = nextRequestId.incrementAndGet();
      preparing = false;
      pendingCallback = null;
      session = activeSession;
      activeSession = null;
    }
    if (session != null) {
      closeSessionResources(session);
    }
    MediaStreamService.stop(appContext);
  }

  /** Called by the service if it could not enter the foreground. */
  public void onServiceStartFailed(@NonNull String message) {
    ActiveSession session;
    StartCallback callback;
    synchronized (lock) {
      currentRequestId = nextRequestId.incrementAndGet();
      preparing = false;
      session = activeSession;
      activeSession = null;
      callback = pendingCallback;
      pendingCallback = null;
    }
    if (session != null) {
      closeSessionResources(session);
    }
    if (callback != null) {
      mainHandler.post(() -> callback.onError(message));
    }
  }

  /** Called when the service is destroyed; cleans up a session that is still running. */
  public void onServiceDestroyed() {
    ActiveSession session;
    StartCallback callback;
    synchronized (lock) {
      if (currentRequestId == 0 && activeSession == null && !preparing) {
        return;
      }
      currentRequestId = nextRequestId.incrementAndGet();
      preparing = false;
      session = activeSession;
      activeSession = null;
      callback = pendingCallback;
      pendingCallback = null;
    }
    if (session != null) {
      closeSessionResources(session);
    }
    if (callback != null) {
      String message = appContext.getString(R.string.stream_service_ended);
      mainHandler.post(() -> callback.onError(message));
    }
  }

  private void prepare(long requestId, SmbConnection connection, SmbFileItem file) {
    SmbFileStream stream = null;
    LoopbackHttpServer server = null;
    try {
      stream = smbRepository.openFileStream(connection, file.getPath());
      if (!isCurrent(requestId)) {
        closeQuietly(stream);
        return;
      }
      String mimeType = EnhancedFileUtils.getVideoMimeType(file.getName());
      server = new LoopbackHttpServer(stream, file.getName(), mimeType);
      server.start();

      ActiveSession session = new ActiveSession(requestId, file.getName(), stream, server);
      StartCallback callback;
      synchronized (lock) {
        if (currentRequestId != requestId) {
          // Cancelled or replaced while opening the remote stream.
          server.close();
          closeQuietly(stream);
          return;
        }
        activeSession = session;
        preparing = false;
        callback = pendingCallback;
        pendingCallback = null;
      }
      session.startIdleWatcher();
      StreamInfo info = new StreamInfo(server.getUrl(), mimeType, file.getName());
      mainHandler.post(
          () -> {
            synchronized (lock) {
              if (currentRequestId != requestId) {
                return;
              }
            }
            if (callback != null) {
              callback.onReady(info);
            }
          });
    } catch (Throwable t) {
      LogUtils.e(TAG, "Could not prepare video stream: " + t.getMessage());
      if (server != null) {
        server.close();
      }
      if (stream != null) {
        closeQuietly(stream);
      }
      StartCallback callback = null;
      synchronized (lock) {
        if (currentRequestId == requestId) {
          currentRequestId = nextRequestId.incrementAndGet();
          preparing = false;
          activeSession = null;
          callback = pendingCallback;
          pendingCallback = null;
        }
      }
      if (callback != null) {
        final StartCallback errorCallback = callback;
        String message = TransferErrorText.reasonFor(appContext, t);
        MediaStreamService.stop(appContext);
        mainHandler.post(() -> errorCallback.onError(message));
      }
    }
  }

  private boolean isCurrent(long requestId) {
    synchronized (lock) {
      return currentRequestId == requestId;
    }
  }

  private void closeSessionResources(@NonNull ActiveSession session) {
    if (!session.closed.compareAndSet(false, true)) {
      return;
    }
    session.shutdownIdleWatcher();
    session.server.close();
    cleanupExecutor.execute(
        () -> {
          try {
            session.stream.close();
          } catch (Throwable t) {
            LogUtils.w(TAG, "Error closing SMB stream: " + t.getMessage());
          }
        });
  }

  void stopIdleSession(@NonNull ActiveSession session) {
    boolean cleared = false;
    synchronized (lock) {
      if (activeSession == session) {
        currentRequestId = nextRequestId.incrementAndGet();
        activeSession = null;
        preparing = false;
        pendingCallback = null;
        cleared = true;
      }
    }
    if (cleared) {
      LogUtils.i(TAG, "Stopping idle video stream for " + session.fileName);
      closeSessionResources(session);
      MediaStreamService.stop(appContext);
    }
  }

  static @NonNull String parentDirectory(@Nullable String remotePath) {
    if (remotePath == null) {
      return "";
    }
    String path = remotePath.replace('\\', '/');
    while (path.startsWith("/")) {
      path = path.substring(1);
    }
    int slash = path.lastIndexOf('/');
    return slash <= 0 ? "" : path.substring(0, slash);
  }

  private static void closeQuietly(@NonNull SmbFileStream stream) {
    try {
      stream.close();
    } catch (Throwable ignored) {
    }
  }

  static ThreadFactory daemonFactory(String name) {
    return r -> {
      Thread thread = new Thread(r, name);
      thread.setDaemon(true);
      return thread;
    };
  }

  private final class ActiveSession {
    final long requestId;
    final String fileName;
    final SmbFileStream stream;
    final LoopbackHttpServer server;
    final AtomicBoolean closed = new AtomicBoolean(false);
    final ScheduledExecutorService idleWatcher;

    ActiveSession(
        long requestId,
        @NonNull String fileName,
        @NonNull SmbFileStream stream,
        @NonNull LoopbackHttpServer server) {
      this.requestId = requestId;
      this.fileName = fileName;
      this.stream = stream;
      this.server = server;
      this.idleWatcher =
          Executors.newSingleThreadScheduledExecutor(daemonFactory("MediaStreamIdle"));
    }

    void startIdleWatcher() {
      idleWatcher.scheduleWithFixedDelay(
          () -> {
            if (closed.get()) {
              return;
            }
            if (server.isIdle(System.currentTimeMillis(), IDLE_TIMEOUT_MS)) {
              stopIdleSession(this);
            }
          },
          IDLE_CHECK_INTERVAL_MS,
          IDLE_CHECK_INTERVAL_MS,
          TimeUnit.MILLISECONDS);
    }

    void shutdownIdleWatcher() {
      idleWatcher.shutdownNow();
    }
  }
}
