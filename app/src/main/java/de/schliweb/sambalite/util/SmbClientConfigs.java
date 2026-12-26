/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.hierynomus.mssmb2.SMB2Dialect;
import com.hierynomus.mssmb2.SMB3EncryptionCipher;
import com.hierynomus.smbj.SmbConfig;
import java.util.concurrent.TimeUnit;

/** App-wide SMBJ client settings shared by the repository and the background workers. */
public final class SmbClientConfigs {

  /** Marker used by {@link #describeSecurity} for sessions without encryption. */
  public static final String UNENCRYPTED = "unencrypted";

  /**
   * How long one read or write request may take. SambaLite asks for blocks of up to 8 MB, and
   * downloads large files with several 4 MB requests at once. With SMBJ's 60 seconds a block did
   * not arrive in time below about 1 Mbit/s (2 Mbit/s for the parallel download), as over a mobile
   * VPN: the transfer failed, started again at zero and never finished. Three minutes bring that
   * down to about 0.4 and 0.7 Mbit/s. All other requests (connect, open, list) keep 60 seconds.
   */
  static final long DATA_TIMEOUT_SECONDS = 180;

  private SmbClientConfigs() {}

  /**
   * Returns an SMBJ config builder with the app-wide defaults. SMBJ 0.15 opens directories with
   * SMB3 directory leases by default; SambaLite does not use them, so they stay off as in 0.14.
   * Read and write requests get more time, see {@link #DATA_TIMEOUT_SECONDS}. The encryption
   * ciphers keep the SMBJ default (AES-128 before AES-256, like Windows 11): the server still gets
   * AES-256 if it requires it, without slowing down everyone else.
   */
  @NonNull
  public static SmbConfig.Builder builder() {
    return SmbConfig.builder()
        .withDirectoryLeasingEnabled(false)
        .withReadTimeout(DATA_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .withWriteTimeout(DATA_TIMEOUT_SECONDS, TimeUnit.SECONDS);
  }

  /**
   * Describes the negotiated dialect and encryption for display, e.g. "SMB 3.1.1, AES-256-GCM" or
   * "SMB 2.1, unencrypted".
   *
   * @param dialect the negotiated SMB dialect
   * @param cipher the negotiated cipher, or null if none was negotiated
   * @param encrypted whether the session encrypts its messages
   */
  @NonNull
  public static String describeSecurity(
      @NonNull SMB2Dialect dialect, @Nullable SMB3EncryptionCipher cipher, boolean encrypted) {
    String protocol = "SMB " + dialect.name().substring("SMB_".length()).replace('_', '.');
    if (!encrypted || cipher == null) {
      return protocol + ", " + UNENCRYPTED;
    }
    return protocol + ", " + cipher.name().replace('_', '-');
  }
}
