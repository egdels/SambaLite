/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.security;

import androidx.annotation.NonNull;
import androidx.lifecycle.ViewModel;

/**
 * The access protection of the file browser. Every way into the content of a share ends in the file
 * browser: the start screen, the share target and the notifications of transfers and searches. The
 * file browser therefore decides on its own whether it may show its content, instead of trusting
 * that whoever opened it asked for authentication (#53).
 */
public final class AccessGate {

  /** What the file browser has to do before it shows the content of a share. */
  public enum Decision {
    /** Show the content. */
    OPEN,
    /** Ask for biometrics or the device credential first. */
    AUTHENTICATE,
    /** The protection is on, but the device has no screen lock anymore: show nothing. */
    REFUSE
  }

  private AccessGate() {}

  /**
   * Decides how the file browser opens.
   *
   * @param protectionOn whether the user turned on the access protection
   * @param granted whether access was already granted to this file browser
   * @param deviceAuthAvailable whether the device can authenticate its user
   */
  @NonNull
  public static Decision decide(
      boolean protectionOn, boolean granted, boolean deviceAuthAvailable) {
    if (!protectionOn || granted) return Decision.OPEN;
    return deviceAuthAvailable ? Decision.AUTHENTICATE : Decision.REFUSE;
  }

  /**
   * Remembers that access was granted to one file browser. As a ViewModel it survives a rotation,
   * but neither the end of the activity nor the end of the process, so a file browser that Android
   * restores later asks again.
   */
  public static final class Grant extends ViewModel {
    private boolean granted;

    public boolean isGranted() {
      return granted;
    }

    public void grant() {
      granted = true;
    }
  }
}
