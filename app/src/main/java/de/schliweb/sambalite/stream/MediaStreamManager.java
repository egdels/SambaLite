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
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.data.repository.SmbFileStream;
import de.schliweb.sambalite.data.repository.SmbRepository;
import de.schliweb.sambalite.ui.utils.TransferErrorText;
import de.schliweb.sambalite.util.EnhancedFileUtils;
import de.schliweb.sambalite.util.LogUtils;
import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import javax.inject.Singleton;

/**
 * Owns the single active video stream: prepares the SMB stream, publishes it through {@link
 * MediaStreamProvider} as a {@code content://} URI and stops the stream after five idle minutes or
 * on request.
 */
@Singleton
public class MediaStreamManager {

  private static final String TAG = "MediaStreamManager";

  /** How long a stream may go without any client read before it stops. */
  public static final long IDLE_TIMEOUT_MS = 5 * 60 * 1000L;

  private static final long IDLE_CHECK_INTERVAL_MS = 30 * 1000L;

  /** Information passed to the caller once the stream is ready for the external player. */
  public static final class StreamInfo {
    private final Uri uri;
    private final String mimeType;
    private final String fileName;

    StreamInfo(@NonNull Uri uri, @NonNull String mimeType, @NonNull String fileName) {
      this.uri = uri;
      this.mimeType = mimeType;
      this.fileName = fileName;
    }

    public @NonNull Uri getUri() {
      return uri;
    }

    public @NonNull String getMimeType() {
      return mimeType;
    }

    public @NonNull String getFileName() {
      return fileName;
    }
  }

  /**
   * Read-only access to the active stream for the content provider's proxy file descriptor
   * callback. Reads update the idle timer.
   */
  public static final class StreamAccess {
    private final ActiveSession session;

    StreamAccess(@NonNull ActiveSession session) {
      this.session = session;
    }

    public @NonNull String getFileName() {
      return session.fileName;
    }

    public @NonNull String getMimeType() {
      return session.mimeType;
    }

    public long getSize() {
      session.touch();
      return session.stream.getSize();
    }

    public int read(long offset, @NonNull byte[] buffer, int length) throws IOException {
      session.touch();
      return session.stream.read(offset, buffer, length);
    }

    void touch() {
      session.touch();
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
  private ActiveSession activeSession;
  private StartCallback pendingCallback;

  public MediaStreamManager(@NonNull Context context, @NonNull SmbRepository smbRepository) {
    this.appContext = context.getApplicationContext();
    this.smbRepository = smbRepository;
  }

  /**
   * Starts a new stream, replacing any current stream or preparation. The callback is invoked on
   * the main thread when the stream URI is ready or when preparation fails.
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
      pendingCallback = callback;
    }
    if (previous != null) {
      closeSessionResources(previous);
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
      pendingCallback = null;
      if (activeSession != null && activeSession.requestId == requestId) {
        session = activeSession;
        activeSession = null;
      }
    }
    if (session != null) {
      closeSessionResources(session);
    }
  }

  /** Stops the active stream or pending preparation (for example when no player could open it). */
  public void stopActiveSession() {
    ActiveSession session;
    synchronized (lock) {
      currentRequestId = nextRequestId.incrementAndGet();
      pendingCallback = null;
      session = activeSession;
      activeSession = null;
    }
    if (session != null) {
      closeSessionResources(session);
    }
  }

  /** Returns read access to the active stream if the token belongs to it. */
  @Nullable
  StreamAccess getStream(@Nullable String token) {
    if (token == null || token.isEmpty()) {
      return null;
    }
    synchronized (lock) {
      if (activeSession != null && activeSession.token.equals(token)) {
        return new StreamAccess(activeSession);
      }
    }
    return null;
  }

  private void prepare(long requestId, SmbConnection connection, SmbFileItem file) {
    SmbFileStream stream = null;
    try {
      stream = smbRepository.openFileStream(connection, file.getPath());
      if (!isCurrent(requestId)) {
        closeQuietly(stream);
        return;
      }
      String token = UUID.randomUUID().toString().replace("-", "");
      String mimeType = EnhancedFileUtils.getVideoMimeType(file.getName());
      Uri uri = MediaStreamProvider.buildUri(appContext, token, file.getName());
      ActiveSession session = new ActiveSession(requestId, token, file.getName(), mimeType, stream);

      StartCallback callback;
      synchronized (lock) {
        if (currentRequestId != requestId) {
          // Cancelled or replaced while opening the remote stream.
          closeQuietly(stream);
          return;
        }
        activeSession = session;
        callback = pendingCallback;
        pendingCallback = null;
        session.startIdleWatcher();
      }
      StreamInfo info = new StreamInfo(uri, mimeType, file.getName());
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
      if (stream != null) {
        closeQuietly(stream);
      }
      StartCallback callback = null;
      synchronized (lock) {
        if (currentRequestId == requestId) {
          currentRequestId = nextRequestId.incrementAndGet();
          activeSession = null;
          callback = pendingCallback;
          pendingCallback = null;
        }
      }
      if (callback != null) {
        final StartCallback errorCallback = callback;
        String message = TransferErrorText.reasonFor(appContext, t);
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
        pendingCallback = null;
        cleared = true;
      }
    }
    if (cleared) {
      LogUtils.i(TAG, "Stopping idle video stream for " + session.fileName);
      closeSessionResources(session);
    }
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

  final class ActiveSession {
    final long requestId;
    final String token;
    final String fileName;
    final String mimeType;
    final SmbFileStream stream;
    final AtomicLong lastActivity = new AtomicLong(System.currentTimeMillis());
    final AtomicBoolean closed = new AtomicBoolean(false);
    final ScheduledExecutorService idleWatcher;

    ActiveSession(
        long requestId,
        @NonNull String token,
        @NonNull String fileName,
        @NonNull String mimeType,
        @NonNull SmbFileStream stream) {
      this.requestId = requestId;
      this.token = token;
      this.fileName = fileName;
      this.mimeType = mimeType;
      this.stream = stream;
      this.idleWatcher =
          Executors.newSingleThreadScheduledExecutor(daemonFactory("MediaStreamIdle"));
    }

    void touch() {
      lastActivity.set(System.currentTimeMillis());
    }

    long lastActivity() {
      return lastActivity.get();
    }

    void startIdleWatcher() {
      idleWatcher.scheduleWithFixedDelay(
          () -> {
            if (closed.get()) {
              return;
            }
            if (System.currentTimeMillis() - lastActivity() >= IDLE_TIMEOUT_MS) {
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
