/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class NameIndexTest {

  @Test
  public void findsANameInAnotherCase() {
    NameIndex<String> index = new NameIndex<>();
    index.put("Report.pdf", "server file");

    assertEquals("server file", index.find("report.pdf"));
    assertEquals("server file", index.find("REPORT.PDF"));
    assertNull(index.find("report2.pdf"));
  }

  @Test
  public void findsANameInAnotherUnicodeForm() {
    NameIndex<String> index = new NameIndex<>();
    index.put("Ma\u0308rz.txt", "written by a Mac"); // a + combining diaeresis

    assertEquals("written by a Mac", index.find("M\u00e4rz.txt"));
  }

  @Test
  public void prefersTheExactName_whenTheServerKeepsBothCases() {
    NameIndex<String> index = new NameIndex<>();
    index.put("Report.pdf", "upper");
    index.put("report.pdf", "lower");

    assertEquals("lower", index.find("report.pdf"));
    assertEquals("upper", index.find("Report.pdf"));
    assertEquals("upper", index.find("REPORT.pdf")); // the first one, on every run
    assertEquals(2, index.size());
  }
}
