/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.di;

import android.app.Application;
import android.content.Context;
import dagger.Module;
import dagger.Provides;
import de.schliweb.sambalite.data.background.BackgroundSmbManager;
import de.schliweb.sambalite.data.repository.ConnectionRepository;
import de.schliweb.sambalite.data.repository.ConnectionRepositoryImpl;
import de.schliweb.sambalite.data.repository.SmbRepository;
import de.schliweb.sambalite.data.repository.SmbRepositoryImpl;
import de.schliweb.sambalite.stream.MediaStreamManager;
import de.schliweb.sambalite.sync.SyncManager;
import de.schliweb.sambalite.sync.SyncRepository;
import de.schliweb.sambalite.ui.FileBrowserState;
import de.schliweb.sambalite.ui.controllers.FileBrowserUIState;
import de.schliweb.sambalite.util.LogUtils;
import de.schliweb.sambalite.util.PreferencesManager;
import javax.inject.Singleton;

/** Dagger module that provides application-level dependencies. */
@Module
public class AppModule {

  /** Provides the application context. */
  @Provides
  @Singleton
  Context provideContext(Application application) {
    LogUtils.d("AppModule", "Providing application context");
    return application;
  }

  /** Provides the BackgroundSmbManager for background-aware SMB operations. */
  @Provides
  @Singleton
  BackgroundSmbManager provideBackgroundSmbManager(Context context) {
    LogUtils.d("AppModule", "Providing BackgroundSmbManager");
    return new BackgroundSmbManager(context);
  }

  /** Provides the SmbRepository implementation. */
  @Provides
  @Singleton
  SmbRepository provideSmbRepository(SmbRepositoryImpl repository) {
    LogUtils.d("AppModule", "Providing SmbRepository implementation");
    return repository;
  }

  /** Provides the MediaStreamManager for streaming videos to external players. */
  @Provides
  @Singleton
  MediaStreamManager provideMediaStreamManager(Context context, SmbRepository smbRepository) {
    LogUtils.d("AppModule", "Providing MediaStreamManager");
    return new MediaStreamManager(context, smbRepository);
  }

  /** Provides the ConnectionRepository implementation. */
  @Provides
  @Singleton
  ConnectionRepository provideConnectionRepository(ConnectionRepositoryImpl repository) {
    LogUtils.d("AppModule", "Providing ConnectionRepository implementation");
    return repository;
  }

  /** Provides the PreferencesManager as a singleton for storing UI preferences. */
  @Provides
  @Singleton
  PreferencesManager providePreferencesManager(Context context) {
    LogUtils.d("AppModule", "Providing PreferencesManager");
    return new PreferencesManager(context);
  }

  /** Provides the FileBrowserState as a singleton to be shared between ViewModels. */
  @Provides
  @Singleton
  FileBrowserState provideFileBrowserState(PreferencesManager preferencesManager) {
    LogUtils.d("AppModule", "Providing FileBrowserState");
    return new FileBrowserState(preferencesManager);
  }

  /** Provides the FileBrowserUIState as a singleton to be shared between controllers. */
  @Provides
  @Singleton
  FileBrowserUIState provideFileBrowserUIState() {
    LogUtils.d("AppModule", "Providing FileBrowserUIState");
    return new FileBrowserUIState();
  }

  /** Provides the SyncRepository for persisting sync configurations. */
  @Provides
  @Singleton
  SyncRepository provideSyncRepository(Context context) {
    LogUtils.d("AppModule", "Providing SyncRepository");
    return new SyncRepository(context);
  }

  /** Provides the SyncManager for managing folder synchronization. */
  @Provides
  @Singleton
  SyncManager provideSyncManager(Context context, SyncRepository syncRepository) {
    LogUtils.d("AppModule", "Providing SyncManager");
    return new SyncManager(context, syncRepository);
  }
}
