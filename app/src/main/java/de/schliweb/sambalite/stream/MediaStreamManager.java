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
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.data.repository.SmbFileStream;
import de.schliweb.sambalite.data.repository.SmbRepository;
import de.schliweb.sambalite.ui.utils.TransferErrorText;
import de.schliweb.sambalite.util.LogUtils;
import de.schliweb.sambalite.util.MimeTypeUtils;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicLong;
import javax.inject.Singleton;

/**
 * Owns the active video stream: prepares the SMB stream, publishes it through {@link
 * MediaStreamProvider} as a {@code content://} URI and keeps it alive while a player holds a
 * descriptor for it.
 */
@Singleton
public class MediaStreamManager {

  private static final String TAG = "MediaStreamManager";

  /** How long playback may be idle while a descriptor is open before the SMB handle is released. */
  public static final long IDLE_TIMEOUT_MS = 5 * 60 * 1000L;

  static final long IDLE_CHECK_INTERVAL_MS = 30 * 1000L;

  /** How long after the last descriptor closes the SMB handle is released. */
  static final long HANDLE_RELEASE_GRACE_MS = 30 * 1000L;

  /** How long the content URI stays valid without an open descriptor. */
  static final long SESSION_IDLE_TIMEOUT_MS = 5 * 60 * 1000L;

  /** Callback for the asynchronous start. Called on the main thread. */
  public interface StartCallback {
    void onReady(@NonNull Uri uri, @NonNull String mimeType);

    void onError(@NonNull String message);
  }

  /** Keeps the process at work while a player reads; see {@link MediaStreamService}. */
  interface Keeper {
    void keep(@NonNull String fileName);

    void letGo();
  }

  private final Context appContext;
  private final SmbRepository smbRepository;
  final Executor executor;
  final Handler mainHandler = new Handler(Looper.getMainLooper());
  final Object lock = new Object();

  private Object pendingPreparation;
  private StartCallback pendingCallback;
  private Session activeSession;
  private final Set<Session> liveSessions = new HashSet<>();
  private boolean shutdown;

  Keeper keeper;
  private final Object keeperLock = new Object();
  private boolean keeping;

  public MediaStreamManager(@NonNull Context context, @NonNull SmbRepository smbRepository) {
    this(context, smbRepository, Executors.newSingleThreadExecutor(daemonFactory("MediaStream")));
  }

  MediaStreamManager(
      @NonNull Context context, @NonNull SmbRepository smbRepository, @NonNull Executor executor) {
    this.appContext = context.getApplicationContext();
    this.smbRepository = smbRepository;
    this.executor = executor;
    this.keeper =
        new Keeper() {
          @Override
          public void keep(@NonNull String fileName) {
            MediaStreamService.start(appContext, fileName);
          }

          @Override
          public void letGo() {
            MediaStreamService.stop(appContext);
          }
        };
  }

  /**
   * Starts or stops what keeps the process at work, after a change to a stream: wanted while a
   * player holds a stream's file, and for the moment between two holds (a player that looks at the
   * file, closes it and opens it again).
   */
  private void updateKeeper() {
    synchronized (keeperLock) {
      String fileName = null;
      synchronized (lock) {
        for (Session session : liveSessions) {
          if (!session.closed && (session.openDescriptors > 0 || !session.unheld)) {
            fileName = session.fileName;
            break;
          }
        }
      }
      try {
        if (fileName != null && !keeping) {
          keeping = true;
          keeper.keep(fileName);
        } else if (fileName == null && keeping) {
          keeping = false;
          keeper.letGo();
        }
      } catch (RuntimeException e) {
        LogUtils.w(TAG, "Stream service: " + e.getClass().getSimpleName());
      }
    }
  }

  /**
   * Starts a new stream, replacing any current stream or preparation. The callback is invoked on
   * the main thread when the stream URI is ready or when preparation fails.
   */
  public void startStream(
      @NonNull SmbConnection connection,
      @NonNull SmbFileItem file,
      @NonNull StartCallback callback) {
    Object preparation = new Object();
    Session previous;
    synchronized (lock) {
      if (shutdown) {
        return;
      }
      previous = activeSession;
      activeSession = null;
      pendingPreparation = preparation;
      pendingCallback = callback;
    }
    if (previous != null) {
      retireSession(previous);
    }
    execute(() -> prepare(preparation, connection, file));
  }

  /** Cancels a pending preparation. An already active stream is left alone. */
  public void cancelPreparation() {
    synchronized (lock) {
      pendingPreparation = null;
      pendingCallback = null;
    }
  }

  /** Closes the active stream if it still belongs to the given URI. */
  public void closeStream(@NonNull Uri uri) {
    Session session;
    synchronized (lock) {
      if (activeSession == null || !activeSession.uri.equals(uri)) {
        return;
      }
      session = activeSession;
    }
    closeSession(session);
  }

  /**
   * Closes all streams and stops accepting new ones. Primarily used when the app exits and in
   * tests.
   */
  public void shutdown() {
    List<Session> sessions;
    synchronized (lock) {
      shutdown = true;
      pendingPreparation = null;
      pendingCallback = null;
      activeSession = null;
      sessions = new ArrayList<>(liveSessions);
    }
    for (Session session : sessions) {
      closeSession(session, false);
    }
    if (executor instanceof ExecutorService executorService) {
      executorService.shutdownNow();
    }
  }

  /** Returns the active stream if the token belongs to it. */
  @Nullable
  Session getStream(@Nullable String token) {
    if (token == null || token.isEmpty()) {
      return null;
    }
    synchronized (lock) {
      if (activeSession != null && activeSession.token.equals(token) && !activeSession.closed) {
        return activeSession;
      }
    }
    return null;
  }

  private void prepare(Object preparation, SmbConnection connection, SmbFileItem file) {
    SmbFileStream stream = null;
    try {
      stream = smbRepository.openFileStream(connection, file.getPath());
      StartCallback callback;
      Session session;
      synchronized (lock) {
        if (shutdown || pendingPreparation != preparation) {
          closeQuietly(stream);
          return;
        }
        String token = UUID.randomUUID().toString().replace("-", "");
        String mimeType = MimeTypeUtils.getMimeType(file.getName());
        Uri uri = MediaStreamProvider.buildUri(appContext, token, file.getName());
        session = new Session(token, file.getName(), mimeType, stream, uri);
        pendingPreparation = null;
        callback = pendingCallback;
        pendingCallback = null;
        activeSession = session;
        liveSessions.add(session);
      }
      session.scheduleWatchers();
      updateKeeper();
      if (callback != null) {
        mainHandler.post(
            () -> {
              synchronized (lock) {
                if (activeSession != session || session.closed) {
                  return;
                }
              }
              callback.onReady(session.uri, session.mimeType);
            });
      }
    } catch (Throwable t) {
      if (stream != null) {
        closeQuietly(stream);
      }
      LogUtils.e(TAG, "Could not prepare video stream: " + t.getClass().getSimpleName());
      StartCallback callback = null;
      synchronized (lock) {
        if (pendingPreparation == preparation) {
          pendingPreparation = null;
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

  private void retireSession(Session session) {
    boolean closeNow;
    synchronized (lock) {
      if (session.closed) {
        return;
      }
      closeNow = session.openDescriptors == 0;
    }
    if (closeNow) {
      closeSession(session);
    }
  }

  void closeSession(Session session) {
    closeSession(session, true);
  }

  private void closeSession(Session session, boolean async) {
    synchronized (lock) {
      if (session.closed) {
        return;
      }
      session.closed = true;
      liveSessions.remove(session);
      if (activeSession == session) {
        activeSession = null;
      }
    }
    mainHandler.removeCallbacks(session.handleReleaseTask);
    mainHandler.removeCallbacks(session.sessionExpiryTask);
    mainHandler.removeCallbacks(session.idleCheck);
    updateKeeper();
    Runnable close =
        () -> {
          try {
            session.stream.close();
          } catch (Throwable t) {
            LogUtils.w(TAG, "Error closing SMB stream: " + t.getClass().getSimpleName());
          }
        };
    if (!async) {
      close.run();
    } else if (!execute(close)) {
      close.run();
    }
  }

  boolean execute(Runnable task) {
    try {
      executor.execute(task);
      return true;
    } catch (RejectedExecutionException e) {
      return false;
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

  /** One prepared stream. Its lifetime is tied to the player's open proxy descriptors. */
  final class Session {
    final String token;
    final String fileName;
    final String mimeType;
    final SmbFileStream stream;
    final Uri uri;
    final AtomicLong lastActivity = new AtomicLong(SystemClock.uptimeMillis());
    final Runnable idleCheck = this::checkIdle;
    final Runnable handleReleaseTask = this::onHandleReleaseExpired;
    final Runnable sessionExpiryTask = this::onSessionExpired;

    int openDescriptors;
    boolean closed;
    boolean handleReleased;

    /** No player has held the file for a while: nothing to keep the process at work for. */
    boolean unheld;

    Session(
        @NonNull String token,
        @NonNull String fileName,
        @NonNull String mimeType,
        @NonNull SmbFileStream stream,
        @NonNull Uri uri) {
      this.token = token;
      this.fileName = fileName;
      this.mimeType = mimeType;
      this.stream = stream;
      this.uri = uri;
    }

    @NonNull
    String getFileName() {
      return fileName;
    }

    @NonNull
    String getMimeType() {
      return mimeType;
    }

    long getSize() {
      touch();
      return stream.getSize();
    }

    int read(long offset, @NonNull byte[] buffer, int length) throws IOException {
      synchronized (lock) {
        if (closed) {
          throw new IOException("Stream is closed");
        }
        handleReleased = false;
      }
      touch();
      return stream.read(offset, buffer, length);
    }

    void touch() {
      lastActivity.set(SystemClock.uptimeMillis());
    }

    boolean openDescriptor() {
      synchronized (lock) {
        if (closed) {
          return false;
        }
        openDescriptors++;
        handleReleased = false;
        unheld = false;
        touch();
      }
      mainHandler.removeCallbacks(handleReleaseTask);
      mainHandler.removeCallbacks(sessionExpiryTask);
      updateKeeper();
      return true;
    }

    void releaseDescriptor() {
      boolean scheduleTimers = false;
      synchronized (lock) {
        if (closed) {
          return;
        }
        if (openDescriptors > 0) {
          openDescriptors--;
        }
        scheduleTimers = openDescriptors == 0;
      }
      if (scheduleTimers) {
        scheduleNoDescriptorTimers();
      }
    }

    void scheduleWatchers() {
      mainHandler.postDelayed(idleCheck, IDLE_CHECK_INTERVAL_MS);
      scheduleNoDescriptorTimers();
    }

    private void scheduleNoDescriptorTimers() {
      mainHandler.removeCallbacks(handleReleaseTask);
      mainHandler.removeCallbacks(sessionExpiryTask);
      mainHandler.postDelayed(handleReleaseTask, HANDLE_RELEASE_GRACE_MS);
      mainHandler.postDelayed(sessionExpiryTask, SESSION_IDLE_TIMEOUT_MS);
    }

    private void onHandleReleaseExpired() {
      boolean releaseHandle = false;
      synchronized (lock) {
        if (!closed && openDescriptors == 0) {
          unheld = true;
          if (!handleReleased) {
            handleReleased = true;
            releaseHandle = true;
          }
        }
      }
      updateKeeper();
      if (releaseHandle) {
        releaseHandle();
      }
    }

    private void checkIdle() {
      boolean releaseHandle = false;
      synchronized (lock) {
        if (closed) {
          return;
        }
        if (openDescriptors > 0
            && !handleReleased
            && SystemClock.uptimeMillis() - lastActivity.get() >= IDLE_TIMEOUT_MS) {
          handleReleased = true;
          releaseHandle = true;
        }
        mainHandler.postDelayed(idleCheck, IDLE_CHECK_INTERVAL_MS);
      }
      if (releaseHandle) {
        releaseHandle();
      }
    }

    private void releaseHandle() {
      execute(
          () -> {
            synchronized (lock) {
              if (closed) {
                return;
              }
            }
            try {
              stream.releaseHandle();
            } catch (Throwable t) {
              LogUtils.w(TAG, "Error releasing SMB stream handle: " + t.getClass().getSimpleName());
            }
          });
    }

    private void onSessionExpired() {
      boolean closeNow;
      synchronized (lock) {
        closeNow = !closed && openDescriptors == 0;
      }
      if (closeNow) {
        closeSession(this);
      }
    }
  }
}
