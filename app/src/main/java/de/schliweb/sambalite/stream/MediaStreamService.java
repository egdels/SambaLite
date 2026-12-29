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
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import de.schliweb.sambalite.R;
import de.schliweb.sambalite.util.LogUtils;

/**
 * Keeps the app's process running while a player reads a video stream.
 *
 * <p>The player is another app. Once it is on the screen, SambaLite has no window, and Android
 * freezes such a process after a minute or so: the player's reads are then not answered, the film
 * stands still, and the connection to the server is dead when the app is thawed. A foreground
 * service is what tells Android that the process is at work. It does nothing itself; {@link
 * MediaStreamManager} starts it with a stream and stops it when no player holds the file any more.
 */
public class MediaStreamService extends Service {

  private static final String TAG = "MediaStreamService";
  private static final String CHANNEL_ID = "MEDIA_STREAM";
  private static final int NOTIFICATION_ID = 2101;
  private static final String EXTRA_FILE_NAME = "file_name";

  private static final Object STATE = new Object();

  /** Whether the manager wants the service now; told to a start that is still under way. */
  private static boolean wanted;

  /** Asks for the service. Fails quietly where Android does not allow it from the background. */
  static void start(@NonNull Context context, @NonNull String fileName) {
    synchronized (STATE) {
      wanted = true;
    }
    try {
      ContextCompat.startForegroundService(
          context,
          new Intent(context, MediaStreamService.class).putExtra(EXTRA_FILE_NAME, fileName));
    } catch (RuntimeException e) {
      // not allowed from the background: the stream goes on as long as Android lets the process
      LogUtils.w(TAG, "Could not start the stream service: " + e.getClass().getSimpleName());
    }
  }

  /** Ends the service; one that is still starting ends itself as soon as it has started. */
  static void stop(@NonNull Context context) {
    synchronized (STATE) {
      wanted = false;
    }
    try {
      context.stopService(new Intent(context, MediaStreamService.class));
    } catch (RuntimeException e) {
      LogUtils.w(TAG, "Could not stop the stream service: " + e.getClass().getSimpleName());
    }
  }

  @Override
  public int onStartCommand(@Nullable Intent intent, int flags, int startId) {
    String fileName = intent != null ? intent.getStringExtra(EXTRA_FILE_NAME) : null;
    try {
      // owed to Android after every startForegroundService(), also when the stream is over already
      Notification notification = notification(fileName);
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        startForeground(
            NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
      } else {
        startForeground(NOTIFICATION_ID, notification);
      }
    } catch (RuntimeException e) {
      // refused, as when the day's time for such services is used up
      LogUtils.w(TAG, "No foreground service for the stream: " + e.getClass().getSimpleName());
      stopSelf();
      return START_NOT_STICKY;
    }
    boolean stillWanted;
    synchronized (STATE) {
      stillWanted = wanted;
    }
    if (!stillWanted) {
      stopForeground(STOP_FOREGROUND_REMOVE);
      stopSelf();
    }
    return START_NOT_STICKY;
  }

  /** Android 15 and later: the day's time for services of this type is over. */
  @Override
  public void onTimeout(int startId, int fgsType) {
    LogUtils.w(TAG, "The time for the stream service is over");
    stopForeground(STOP_FOREGROUND_REMOVE);
    stopSelf();
  }

  @Nullable
  @Override
  public IBinder onBind(Intent intent) {
    return null;
  }

  private Notification notification(@Nullable String fileName) {
    NotificationManager manager = getSystemService(NotificationManager.class);
    if (manager != null) {
      NotificationChannel channel =
          new NotificationChannel(
              CHANNEL_ID,
              getString(R.string.stream_notification_channel),
              NotificationManager.IMPORTANCE_LOW);
      channel.setShowBadge(false);
      manager.createNotificationChannel(channel);
    }
    NotificationCompat.Builder builder =
        new NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.stream_notification_title))
            .setSmallIcon(R.drawable.ic_notification)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE);
    if (fileName != null && !fileName.isEmpty()) {
      builder.setContentText(fileName);
    }
    return builder.build();
  }
}
