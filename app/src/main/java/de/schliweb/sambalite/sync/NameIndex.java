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

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The entries of one folder, found by name the way an SMB server finds them: the exact name first,
 * then the same name in another Unicode form (a Mac writes "ä" as two characters), then the same
 * name in another case.
 *
 * <p>Without the two fallbacks a local {@code report.pdf} does not find the server's {@code
 * Report.pdf}, counts as missing there and is uploaded on every run, over the server's file.
 *
 * @param <T> what is kept per entry
 */
final class NameIndex<T> {

  private final Map<String, T> exact = new HashMap<>();
  private final Map<String, T> normalized = new HashMap<>();
  private final Map<String, T> folded = new HashMap<>();

  void put(@NonNull String name, @NonNull T entry) {
    exact.put(name, entry);
    String nfc = Normalizer.normalize(name, Normalizer.Form.NFC);
    // The first entry wins: which of two names that differ in case only is "the" counterpart
    // cannot be told, but it must be the same one on every run
    normalized.putIfAbsent(nfc, entry);
    folded.putIfAbsent(nfc.toLowerCase(Locale.ROOT), entry);
  }

  @Nullable
  T find(@NonNull String name) {
    T entry = exact.get(name);
    if (entry != null) return entry;
    String nfc = Normalizer.normalize(name, Normalizer.Form.NFC);
    entry = normalized.get(nfc);
    if (entry != null) return entry;
    return folded.get(nfc.toLowerCase(Locale.ROOT));
  }

  int size() {
    return exact.size();
  }
}
