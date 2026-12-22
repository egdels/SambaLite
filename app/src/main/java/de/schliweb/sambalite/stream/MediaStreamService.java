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

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;
import androidx.core.content.ContextCompat;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.SambaLiteApp;
import de.schliweb.sambalite.ui.FileBrowserActivity;
import de.schliweb.sambalite.util.LogUtils;

/**
 * Foreground service that keeps the process alive while a video stream is served over the loopback
 * HTTP server. Declared as {@code mediaPlayback} so Android 15 does not apply the {@code dataSync}
 * time limit to long movies.
 */
public class MediaStreamService extends Service {

  private static final String TAG = "MediaStreamService";

  static final String ACTION_START = "de.schliweb.sambalite.stream.action.START";
  static final String ACTION_STOP = "de.schliweb.sambalite.stream.action.STOP";
  static final String EXTRA_FILE_NAME = "extra_file_name";
  static final String EXTRA_CONNECTION_ID = "extra_connection_id";
  static final String EXTRA_DIRECTORY_PATH = "extra_directory_path";

  private static final String CHANNEL_ID = "VIDEO_STREAMING";
  private static final int NOTIFICATION_ID = 2001;
  private static final int REQUEST_CODE_CONTENT = 4101;
  private static final int REQUEST_CODE_STOP = 4102;

  private MediaStreamManager manager;

  /** Starts (or updates) the foreground service for a new stream. */
  static void start(
      @NonNull Context context,
      @NonNull String fileName,
      @Nullable String connectionId,
      @Nullable String directoryPath) {
    Intent intent =
        new Intent(context, MediaStreamService.class)
            .setAction(ACTION_START)
            .putExtra(EXTRA_FILE_NAME, fileName)
            .putExtra(EXTRA_CONNECTION_ID, connectionId)
            .putExtra(EXTRA_DIRECTORY_PATH, directoryPath);
    ContextCompat.startForegroundService(context, intent);
  }

  /** Removes the notification and stops the service. */
  static void stop(@NonNull Context context) {
    try {
      context.stopService(new Intent(context, MediaStreamService.class));
    } catch (Throwable t) {
      LogUtils.w(TAG, "Error stopping stream service: " + t.getMessage());
    }
  }

  @Override
  public void onCreate() {
    super.onCreate();
    manager = ((SambaLiteApp) getApplication()).getAppComponent().mediaStreamManager();
    createNotificationChannel();
  }

  @Override
  public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
    if (intent == null) {
      stopSelf(startId);
      return START_NOT_STICKY;
    }
    String action = intent.getAction();
    if (ACTION_STOP.equals(action)) {
      LogUtils.i(TAG, "Stream stopped from notification");
      if (manager != null) {
        manager.stopActiveSession();
      }
      stopForeground(STOP_FOREGROUND_REMOVE);
      stopSelf(startId);
      return START_NOT_STICKY;
    }
    if (ACTION_START.equals(action)) {
      String fileName = intent.getStringExtra(EXTRA_FILE_NAME);
      if (fileName == null) {
        fileName = "";
      }
      String connectionId = intent.getStringExtra(EXTRA_CONNECTION_ID);
      String directoryPath = intent.getStringExtra(EXTRA_DIRECTORY_PATH);
      Notification notification = buildNotification(fileName, connectionId, directoryPath);
      try {
        int foregroundType =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                : 0;
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, foregroundType);
      } catch (Exception e) {
        LogUtils.e(TAG, "Could not start foreground streaming service: " + e.getMessage());
        if (manager != null) {
          manager.onServiceStartFailed(getString(R.string.stream_service_start_failed));
        }
        stopSelf(startId);
        return START_NOT_STICKY;
      }
      if (manager == null || !manager.isActiveOrPreparing()) {
        // The preparation failed or was cancelled before the service came up.
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf(startId);
      }
      return START_NOT_STICKY;
    }
    stopSelf(startId);
    return START_NOT_STICKY;
  }

  @Override
  public void onDestroy() {
    if (manager != null) {
      manager.onServiceDestroyed();
    }
    super.onDestroy();
  }

  @Override
  public @Nullable IBinder onBind(Intent intent) {
    return null;
  }

  private void createNotificationChannel() {
    NotificationManager notificationManager =
        (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
    if (notificationManager == null) {
      return;
    }
    NotificationChannel channel =
        new NotificationChannel(
            CHANNEL_ID,
            getString(R.string.stream_channel_name),
            NotificationManager.IMPORTANCE_LOW);
    channel.setDescription(getString(R.string.stream_channel_description));
    channel.setShowBadge(false);
    notificationManager.createNotificationChannel(channel);
  }

  private Notification buildNotification(
      String fileName, @Nullable String connectionId, @Nullable String directoryPath) {
    NotificationCompat.Builder builder =
        new NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.streaming_notification_title, fileName))
            .setContentText(getString(R.string.streaming_notification_text))
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC);

    if (connectionId != null && !connectionId.isEmpty()) {
      Intent contentIntent =
          FileBrowserActivity.createIntentFromStreamNotification(
              this, connectionId, directoryPath != null ? directoryPath : "");
      PendingIntent contentPendingIntent =
          PendingIntent.getActivity(
              this,
              REQUEST_CODE_CONTENT,
              contentIntent,
              PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
      builder.setContentIntent(contentPendingIntent);
    }

    Intent stopIntent = new Intent(this, MediaStreamService.class).setAction(ACTION_STOP);
    PendingIntent stopPendingIntent =
        PendingIntent.getService(
            this,
            REQUEST_CODE_STOP,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    builder.addAction(
        R.drawable.ic_notification, getString(R.string.stream_stop), stopPendingIntent);
    return builder.build();
  }
}
