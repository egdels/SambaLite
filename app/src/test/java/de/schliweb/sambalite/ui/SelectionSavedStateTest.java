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

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * "Select all" in a folder of thousands of files must not put every path into the saved instance
 * state: Android refuses a state that large with a crash.
 */
public class SelectionSavedStateTest {

  @Test
  public void anOrdinarySelection_goesIntoTheSavedState() {
    assertTrue(FileBrowserActivity.fitsInSavedState(paths(200)));
  }

  @Test
  public void thousandsOfPaths_doNot() {
    assertFalse(FileBrowserActivity.fitsInSavedState(paths(6000)));
  }

  private static List<String> paths(int count) {
    List<String> paths = new ArrayList<>();
    for (int i = 0; i < count; i++) {
      paths.add("Photos/2024/Urlaub in den Bergen/IMG_20240812_" + i + ".jpg");
    }
    return paths;
  }
}
