/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.data.repository;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;
import de.schliweb.sambalite.util.LogUtils;
import java.util.Collections;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Where the saved connections, with their passwords, are kept: in encrypted preferences whose key
 * lives in the Android Keystore. Passwords are never written to disk unencrypted.
 *
 * <p>Two things can go wrong when the encrypted preferences are opened:
 *
 * <ul>
 *   <li>The file cannot be decrypted. This happens when it came from a backup or another device:
 *       the Keystore key stays behind. The file is then worthless, so it is removed and a new one
 *       is started. The user is told to set the connections up again ({@link #NOTICE_RESET}).
 *   <li>The Keystore does not work at all. Then the connections are kept in memory only, until the
 *       app process ends, and the file on disk is left alone in case the Keystore recovers ({@link
 *       #NOTICE_VOLATILE}).
 * </ul>
 *
 * Versions up to 3.4.1 fell back to unencrypted preferences in both cases. Such an unencrypted list
 * is moved into the store on the first start and removed from disk.
 */
public final class ConnectionStore {

  private static final String TAG = "ConnectionStore";

  static final String PREFS_NAME = "sambalite_connections";
  static final String KEY_CONNECTIONS = "connections";

  private static final String STATUS_PREFS = "connection_store_status";
  private static final String KEY_NOTICE = "notice";

  /** The saved connections could not be decrypted and were removed. */
  public static final String NOTICE_RESET = "reset";

  /** The Keystore does not work: connections are kept only until the app is closed. */
  public static final String NOTICE_VOLATILE = "volatile";

  /** Opens the encrypted preferences; replaced in tests. */
  interface Opener {
    @NonNull
    SharedPreferences open(@NonNull Context context) throws Exception;
  }

  /**
   * The in-memory lists, one per application: the repository is created several times (app, sync
   * and transfer workers) and all of them must see the same connections.
   */
  private static final Map<Context, AtomicReference<String>> VOLATILE =
      Collections.synchronizedMap(new WeakHashMap<>());

  @Nullable private final SharedPreferences prefs;
  @Nullable private final AtomicReference<String> memory;

  private ConnectionStore(
      @Nullable SharedPreferences prefs, @Nullable AtomicReference<String> memory) {
    this.prefs = prefs;
    this.memory = memory;
  }

  @NonNull
  static ConnectionStore open(@NonNull Context context) {
    return open(context, ConnectionStore::openEncrypted);
  }

  @NonNull
  static ConnectionStore open(@NonNull Context context, @NonNull Opener opener) {
    Context app = context.getApplicationContext();
    SharedPreferences plain = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    String legacyPlain = readUnencryptedList(plain);

    ConnectionStore store;
    try {
      store = new ConnectionStore(opener.open(app), null);
    } catch (Exception first) {
      LogUtils.e(TAG, "Encrypted connection store could not be opened: " + first);
      store = recover(app, plain, opener, first);
    }

    if (legacyPlain != null) {
      if (store.read() == null) {
        store.write(legacyPlain);
      }
      plain.edit().remove(KEY_CONNECTIONS).commit();
      LogUtils.w(TAG, "Moved an unencrypted connection list into the store");
    }
    return store;
  }

  @NonNull
  private static ConnectionStore recover(
      Context app, SharedPreferences plain, Opener opener, Exception first) {
    if (isUndecryptable(first)) {
      // The key that encrypted this file is not on this device. Nothing in it can be read again.
      plain.edit().clear().commit();
      try {
        ConnectionStore store = new ConnectionStore(opener.open(app), null);
        setNotice(app, NOTICE_RESET);
        LogUtils.w(TAG, "Connection store could not be decrypted and was started afresh");
        return store;
      } catch (Exception second) {
        LogUtils.e(TAG, "Encrypted connection store could not be recreated: " + second);
      }
    }
    setNotice(app, NOTICE_VOLATILE);
    LogUtils.w(TAG, "Keeping connections in memory only");
    AtomicReference<String> memory;
    synchronized (VOLATILE) {
      memory = VOLATILE.get(app);
      if (memory == null) {
        memory = new AtomicReference<>();
        VOLATILE.put(app, memory);
      }
    }
    return new ConnectionStore(null, memory);
  }

  /** The stored list as JSON, or {@code null} if nothing was stored yet. */
  @Nullable
  String read() {
    if (prefs != null) {
      return prefs.getString(KEY_CONNECTIONS, null);
    }
    return memory.get();
  }

  void write(@NonNull String json) {
    if (prefs != null) {
      prefs.edit().putString(KEY_CONNECTIONS, json).apply();
    } else {
      memory.set(json);
    }
  }

  /**
   * Returns what the user has to be told about the store, if anything, and forgets it: {@link
   * #NOTICE_RESET}, {@link #NOTICE_VOLATILE} or {@code null}.
   */
  @Nullable
  public static String takeNotice(@NonNull Context context) {
    SharedPreferences status =
        context.getApplicationContext().getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE);
    String notice = status.getString(KEY_NOTICE, null);
    if (notice != null) {
      status.edit().remove(KEY_NOTICE).apply();
    }
    return notice;
  }

  private static void setNotice(Context app, String notice) {
    app.getSharedPreferences(STATUS_PREFS, Context.MODE_PRIVATE)
        .edit()
        .putString(KEY_NOTICE, notice)
        .apply();
  }

  /** The list an older version wrote without encryption, or {@code null}. */
  @Nullable
  private static String readUnencryptedList(SharedPreferences plain) {
    try {
      return plain.getString(KEY_CONNECTIONS, null);
    } catch (ClassCastException e) {
      return null;
    }
  }

  /**
   * Whether the failure means "this file was encrypted with a key that is not here", as opposed to
   * "the Keystore cannot be used right now". Only the first justifies removing the file.
   */
  static boolean isUndecryptable(@NonNull Throwable failure) {
    for (Throwable t = failure; t != null; t = t.getCause()) {
      if (t instanceof javax.crypto.AEADBadTagException) return true;
      if (t.getClass().getName().endsWith("InvalidProtocolBufferException")) return true;
      String message = t.getMessage();
      if (message != null) {
        String m = message.toLowerCase(Locale.ROOT);
        if (m.contains("decryption failed")
            || m.contains("verification failed")
            || m.contains("invalid keyset")
            || m.contains("cannot decrypt")) {
          return true;
        }
      }
      if (t.getCause() == t) break;
    }
    return false;
  }

  @NonNull
  @SuppressWarnings("deprecation")
  private static SharedPreferences openEncrypted(@NonNull Context context) throws Exception {
    MasterKey masterKey =
        new MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build();
    return EncryptedSharedPreferences.create(
        context,
        PREFS_NAME,
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM);
  }
}
