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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.test.core.app.ApplicationProvider;
import java.io.IOException;
import java.security.KeyStoreException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.AEADBadTagException;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * Passwords are never written to disk unencrypted, whatever goes wrong with the encrypted store.
 * The "encrypted" preferences of these tests are a plain file of their own, {@code enc}.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ConnectionStoreTest {

  private static final String LIST = "[{\"name\":\"NAS\",\"password\":\"secret\"}]";

  private Context context;
  private SharedPreferences fileOnDisk;

  @Before
  public void setUp() {
    context = ApplicationProvider.getApplicationContext();
    fileOnDisk = context.getSharedPreferences(ConnectionStore.PREFS_NAME, Context.MODE_PRIVATE);
    fileOnDisk.edit().clear().commit();
    encrypted().edit().clear().commit();
    ConnectionStore.takeNotice(context);
  }

  private SharedPreferences encrypted() {
    return context.getSharedPreferences("enc", Context.MODE_PRIVATE);
  }

  @Test
  public void workingStore_readsWhatWasWritten_andTellsTheUserNothing() {
    ConnectionStore store = ConnectionStore.open(context, c -> encrypted());
    assertNull(store.read());

    store.write(LIST);

    assertEquals(LIST, ConnectionStore.open(context, c -> encrypted()).read());
    assertNull(ConnectionStore.takeNotice(context));
  }

  /** A restored backup: the file is there, its key is not. */
  @Test
  public void fileThatCannotBeDecrypted_isRemovedAndStartedAfresh() {
    fileOnDisk.edit().putString("encrypted-key-name", "encrypted-value").commit();
    AtomicInteger attempts = new AtomicInteger();

    ConnectionStore store =
        ConnectionStore.open(
            context,
            c -> {
              if (attempts.incrementAndGet() == 1) {
                throw new IOException("keyset", new AEADBadTagException("mac check failed"));
              }
              return encrypted();
            });

    assertTrue(fileOnDisk.getAll().isEmpty());
    assertEquals(ConnectionStore.NOTICE_RESET, ConnectionStore.takeNotice(context));
    assertNull("told once only", ConnectionStore.takeNotice(context));

    store.write(LIST);
    assertEquals(LIST, encrypted().getString(ConnectionStore.KEY_CONNECTIONS, null));
    assertFalse(fileOnDisk.contains(ConnectionStore.KEY_CONNECTIONS));
  }

  @Test
  public void brokenKeystore_keepsConnectionsInMemoryOnly_andLeavesTheFileAlone() {
    fileOnDisk.edit().putString("encrypted-key-name", "encrypted-value").commit();
    ConnectionStore.Opener broken =
        c -> {
          throw new KeyStoreException("Keystore not available");
        };

    ConnectionStore store = ConnectionStore.open(context, broken);
    store.write(LIST);

    assertFalse("nothing unencrypted on disk", fileOnDisk.contains(ConnectionStore.KEY_CONNECTIONS));
    assertEquals("encrypted-value", fileOnDisk.getString("encrypted-key-name", null));
    assertEquals(ConnectionStore.NOTICE_VOLATILE, ConnectionStore.takeNotice(context));
    // The workers create a repository of their own: they must see the same connections
    assertEquals(LIST, ConnectionStore.open(context, broken).read());
  }

  /** Versions up to 3.4.1 fell back to unencrypted preferences. */
  @Test
  public void unencryptedListOfAnOlderVersion_isMovedIntoTheStoreAndRemovedFromDisk() {
    fileOnDisk.edit().putString(ConnectionStore.KEY_CONNECTIONS, LIST).commit();

    ConnectionStore store = ConnectionStore.open(context, c -> encrypted());

    assertEquals(LIST, store.read());
    assertFalse(fileOnDisk.contains(ConnectionStore.KEY_CONNECTIONS));
  }

  @Test
  public void isUndecryptable_tellsAWrongKeyFromAnUnavailableKeystore() {
    assertTrue(ConnectionStore.isUndecryptable(new AEADBadTagException()));
    assertTrue(
        ConnectionStore.isUndecryptable(
            new IOException(new java.security.GeneralSecurityException("decryption failed"))));
    assertFalse(ConnectionStore.isUndecryptable(new KeyStoreException("Keystore not available")));
    assertFalse(ConnectionStore.isUndecryptable(new java.security.ProviderException("busy")));
  }
}
