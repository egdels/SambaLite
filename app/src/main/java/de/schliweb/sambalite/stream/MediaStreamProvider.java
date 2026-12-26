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

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.OsConstants;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import de.schliweb.sambalite.SambaLiteApp;
import de.schliweb.sambalite.di.AppComponent;
import de.schliweb.sambalite.util.LogUtils;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.List;

/**
 * Exposes the active video stream to external players as a read-only {@code content://} URI.
 *
 * <p>{@link #openFile(Uri, String)} returns a proxy file descriptor backed by {@link
 * StorageManager#openProxyFileDescriptor}; reads are served directly from the SMB stream at the
 * requested byte offset, which lets players seek without copying the file to disk.
 */
public class MediaStreamProvider extends ContentProvider {

  private static final String TAG = "MediaStreamProvider";

  static final String PATH_VIDEO = "video";
  private static final String AUTHORITY_SUFFIX = ".streamprovider";

  private HandlerThread callbackThread;
  private Handler callbackHandler;

  @Override
  public boolean onCreate() {
    return true;
  }

  @Override
  public void shutdown() {
    HandlerThread thread;
    synchronized (this) {
      thread = callbackThread;
      callbackThread = null;
      callbackHandler = null;
    }
    if (thread != null) {
      thread.quitSafely();
    }
    super.shutdown();
  }

  /** Builds the content URI for a stream token and file name. */
  static @NonNull Uri buildUri(
      @NonNull Context context, @NonNull String token, @NonNull String fileName) {
    return new Uri.Builder()
        .scheme(ContentResolver.SCHEME_CONTENT)
        .authority(context.getPackageName() + AUTHORITY_SUFFIX)
        .appendPath(PATH_VIDEO)
        .appendPath(token)
        .appendPath(fileName)
        .build();
  }

  /** Returns the stream token from a provider URI, or {@code null} if it is not a stream URI. */
  static @Nullable String tokenFromUri(@Nullable Uri uri) {
    if (uri == null) {
      return null;
    }
    List<String> segments = uri.getPathSegments();
    if (segments.size() < 2 || !PATH_VIDEO.equals(segments.get(0))) {
      return null;
    }
    return segments.get(1);
  }

  @Override
  public @Nullable String getType(@NonNull Uri uri) {
    MediaStreamManager.Session session = resolve(uri);
    return session != null ? session.getMimeType() : null;
  }

  @Override
  public @Nullable Cursor query(
      @NonNull Uri uri,
      @Nullable String[] projection,
      @Nullable String selection,
      @Nullable String[] selectionArgs,
      @Nullable String sortOrder) {
    MediaStreamManager.Session session = resolve(uri);
    if (session == null) {
      return null;
    }
    String[] columns =
        projection != null
            ? projection
            : new String[] {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
    MatrixCursor cursor = new MatrixCursor(columns, 1);
    Object[] row = new Object[columns.length];
    for (int i = 0; i < columns.length; i++) {
      String column = columns[i];
      if (OpenableColumns.DISPLAY_NAME.equals(column)) {
        row[i] = session.getFileName();
      } else if (OpenableColumns.SIZE.equals(column)) {
        row[i] = session.getSize();
      } else {
        row[i] = null;
      }
    }
    cursor.addRow(row);
    return cursor;
  }

  @Override
  public @Nullable ParcelFileDescriptor openFile(@NonNull Uri uri, @Nullable String mode)
      throws FileNotFoundException {
    if (!"r".equals(mode)) {
      throw new FileNotFoundException("Stream provider is read-only");
    }
    MediaStreamManager.Session session = resolve(uri);
    if (session == null) {
      throw new FileNotFoundException("No active stream");
    }
    Context context = getContext();
    StorageManager storageManager =
        context != null ? context.getSystemService(StorageManager.class) : null;
    if (storageManager == null) {
      throw new FileNotFoundException("StorageManager unavailable");
    }
    if (!session.openDescriptor()) {
      throw new FileNotFoundException("No active stream");
    }
    session.touch();
    try {
      return openProxyFileDescriptor(storageManager, createCallback(session), callbackHandler());
    } catch (IOException e) {
      session.releaseDescriptor();
      LogUtils.w(TAG, "Could not open proxy file descriptor: " + e.getClass().getSimpleName());
      throw new FileNotFoundException("Could not open stream");
    }
  }

  @NonNull
  ParcelFileDescriptor openProxyFileDescriptor(
      @NonNull StorageManager storageManager,
      @NonNull ProxyFileDescriptorCallback callback,
      @NonNull Handler handler)
      throws IOException {
    return storageManager.openProxyFileDescriptor(
        ParcelFileDescriptor.MODE_READ_ONLY, callback, handler);
  }

  static @NonNull ProxyFileDescriptorCallback createCallback(
      @NonNull MediaStreamManager.Session session) {
    return new ProxyFileDescriptorCallback() {
      @Override
      public long onGetSize() {
        return session.getSize();
      }

      @Override
      public int onRead(long offset, int size, @NonNull byte[] data) throws ErrnoException {
        if (size < 0 || size > data.length) {
          throw new ErrnoException("read", OsConstants.EINVAL);
        }
        try {
          return session.read(offset, data, size);
        } catch (IOException e) {
          LogUtils.w(
              TAG, "Stream read failed at offset " + offset + ": " + e.getClass().getSimpleName());
          throw new ErrnoException("read", OsConstants.EIO, e);
        }
      }

      @Override
      public int onWrite(long offset, int size, @NonNull byte[] data) throws ErrnoException {
        throw new ErrnoException("write", OsConstants.EBADF);
      }

      @Override
      public void onFsync() {
        // Read-only stream; nothing to sync.
      }

      @Override
      public void onRelease() {
        LogUtils.d(TAG, "Player released stream");
        session.releaseDescriptor();
      }
    };
  }

  @Override
  public @Nullable Uri insert(@NonNull Uri uri, @Nullable ContentValues values) {
    return null;
  }

  @Override
  public int delete(
      @NonNull Uri uri, @Nullable String selection, @Nullable String[] selectionArgs) {
    return 0;
  }

  @Override
  public int update(
      @NonNull Uri uri,
      @Nullable ContentValues values,
      @Nullable String selection,
      @Nullable String[] selectionArgs) {
    return 0;
  }

  @Nullable
  private MediaStreamManager.Session resolve(@Nullable Uri uri) {
    String token = tokenFromUri(uri);
    if (token == null) {
      return null;
    }
    MediaStreamManager manager = manager();
    return manager != null ? manager.getStream(token) : null;
  }

  @Nullable
  MediaStreamManager manager() {
    Context context = getContext();
    if (context == null) {
      return null;
    }
    Context appContext = context.getApplicationContext();
    if (appContext instanceof SambaLiteApp) {
      AppComponent component = ((SambaLiteApp) appContext).getAppComponent();
      if (component != null) {
        return component.mediaStreamManager();
      }
    }
    return null;
  }

  private synchronized @NonNull Handler callbackHandler() {
    if (callbackThread == null) {
      callbackThread = new HandlerThread("MediaStreamProxy");
      callbackThread.start();
      callbackHandler = new Handler(callbackThread.getLooper());
    }
    return callbackHandler;
  }
}
