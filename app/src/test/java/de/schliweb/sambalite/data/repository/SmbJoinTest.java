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

import org.junit.Test;

public class SmbJoinTest {

  @Test
  public void joinsWithBackslashes() {
    assertEquals("a\\b\\c.txt", SmbRepositoryImpl.smbJoin("a/b", "c.txt"));
    assertEquals("c.txt", SmbRepositoryImpl.smbJoin("", "c.txt"));
    assertEquals("a\\c.txt", SmbRepositoryImpl.smbJoin("a\\", "\\c.txt"));
  }

  /** A name may begin with a space; trimmed, the path named another entry or none. */
  @Test
  public void keepsALeadingSpaceOfAName() {
    assertEquals("Docs\\ notes.txt", SmbRepositoryImpl.smbJoin("Docs", " notes.txt"));
    assertEquals(" Inbox\\a.txt", SmbRepositoryImpl.smbJoin(" Inbox", "a.txt"));
  }
}
