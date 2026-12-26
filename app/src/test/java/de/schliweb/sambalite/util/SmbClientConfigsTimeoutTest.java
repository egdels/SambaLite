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

import static org.junit.Assert.assertEquals;

import com.hierynomus.smbj.SmbConfig;
import org.junit.Test;

/**
 * An 8 MB block needs more than a minute on a slow line. Reads and writes get three minutes, all
 * other requests keep SMBJ's 60 seconds so that a dead server is still noticed quickly.
 */
public class SmbClientConfigsTimeoutTest {

  @Test
  public void readsAndWritesGetMoreTime_otherRequestsDoNot() {
    SmbConfig config = SmbClientConfigs.builder().build();

    assertEquals(180_000, config.getReadTimeout());
    assertEquals(180_000, config.getWriteTimeout());
    assertEquals(60_000, config.getTransactTimeout());
  }
}
