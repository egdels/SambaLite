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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** Tests for the decision how the file browser opens behind the access protection (#53). */
public class AccessGateTest {

  @Test
  public void withoutProtection_opens() {
    assertEquals(AccessGate.Decision.OPEN, AccessGate.decide(false, false, true));
    assertEquals(AccessGate.Decision.OPEN, AccessGate.decide(false, false, false));
  }

  @Test
  public void protectedAndNotYetGranted_asksForAuthentication() {
    assertEquals(AccessGate.Decision.AUTHENTICATE, AccessGate.decide(true, false, true));
  }

  @Test
  public void protectedAndGranted_opensWithoutAskingAgain() {
    assertEquals(AccessGate.Decision.OPEN, AccessGate.decide(true, true, true));
  }

  @Test
  public void protectedButNoScreenLock_refusesInsteadOfOpeningUnprotected() {
    assertEquals(AccessGate.Decision.REFUSE, AccessGate.decide(true, false, false));
  }

  @Test
  public void grant_startsDenied() {
    AccessGate.Grant grant = new AccessGate.Grant();
    assertFalse(grant.isGranted());
    grant.grant();
    assertTrue(grant.isGranted());
  }
}
