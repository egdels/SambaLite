/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.ui;

import static org.mockito.Mockito.mock;

import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.data.repository.SmbRepository;
import java.io.File;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * The screen is rotated while a picture is being opened: the closed screen has shut its thumbnail
 * manager down, and the finished download still reports to it. That crashed the app with a
 * RejectedExecutionException.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ThumbnailManagerShutdownTest {

  @Test
  public void workHandedInAfterShutdown_isDroppedWithoutAnException() {
    ThumbnailManager manager =
        new ThumbnailManager(
            ApplicationProvider.getApplicationContext(), mock(SmbRepository.class));
    manager.shutdown();

    manager.updateThumbnailFromLocalFile(
        "Photos/a.jpg", 10, 0L, new File("/does/not/matter/a.jpg"), () -> {});
  }
}
