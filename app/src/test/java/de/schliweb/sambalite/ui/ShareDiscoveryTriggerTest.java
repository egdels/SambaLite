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

import static org.junit.Assert.assertEquals;

import android.os.Handler;
import android.os.Looper;
import android.widget.EditText;
import androidx.test.core.app.ApplicationProvider;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

/**
 * The share discovery logs in to the server. It must not do so with a half-typed password: several
 * failed logins in a row can get the device blocked or the account locked.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ShareDiscoveryTriggerTest {

  @Test
  public void typingAPassword_startsNoDiscovery_leavingTheFieldDoes() {
    EditText password = new EditText(ApplicationProvider.getApplicationContext());
    AtomicInteger discoveries = new AtomicInteger();
    MainActivity.discoverSharesWhenCredentialsAreComplete(
        new Handler(Looper.getMainLooper()),
        new AtomicReference<>(),
        discoveries::incrementAndGet,
        password);

    password.setText("s");
    password.setText("se");
    password.setText("secret");
    ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS);
    assertEquals(0, discoveries.get());

    password.getOnFocusChangeListener().onFocusChange(password, false);
    assertEquals(1, discoveries.get());
  }

  @Test
  public void typingAPassword_cancelsADiscoveryThatIsAlreadyWaiting() {
    EditText password = new EditText(ApplicationProvider.getApplicationContext());
    Handler handler = new Handler(Looper.getMainLooper());
    AtomicInteger logins = new AtomicInteger();
    Runnable waiting = logins::incrementAndGet; // started by the server field, 1.5 s delay
    AtomicReference<Runnable> pending = new AtomicReference<>(waiting);
    handler.postDelayed(waiting, 1500);
    MainActivity.discoverSharesWhenCredentialsAreComplete(handler, pending, () -> {}, password);

    password.setText("s");
    ShadowLooper.idleMainLooper(5, TimeUnit.SECONDS);

    assertEquals(0, logins.get());
  }
}
