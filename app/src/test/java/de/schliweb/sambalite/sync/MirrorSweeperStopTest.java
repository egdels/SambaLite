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
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import de.schliweb.sambalite.sync.db.FileSyncState;
import de.schliweb.sambalite.sync.db.SyncStateStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Before;
import org.junit.Test;

/**
 * A stopped sync run may have cut the source listing short. Entries missing from such a listing
 * still exist, so the mirror sweep must not delete them on the target.
 */
public class MirrorSweeperStopTest {

  private static final String ROOT = "content://tree/root";

  private SyncStateStore stateStore;
  private MirrorSweeper sweeper;

  @Before
  public void setUp() {
    stateStore = mock(SyncStateStore.class);
    sweeper = new MirrorSweeper(stateStore);
  }

  @Test
  public void stoppedBeforeTheSweep_deletesNothing() {
    track("a.txt", "b.txt", "c.txt", "d.txt");
    // The listing was cut short after a.txt and b.txt; c.txt and d.txt still exist.
    Set<String> listed = setOf("a.txt", "b.txt");
    List<String> deleted = new ArrayList<>();

    MirrorSweeper.Result result = sweeper.sweep(ROOT, listed, true, deleted::add, () -> true);

    assertTrue(deleted.isEmpty());
    assertTrue(result.skipped);
    assertEquals(0, result.deleted);
    verify(stateStore, never()).deleteState(anyString(), anyString());
  }

  @Test
  public void stoppedDuringTheSweep_leavesTheRemainingEntriesAlone() {
    track("a.txt", "b.txt", "c.txt", "d.txt", "e.txt");
    Set<String> listed = setOf("a.txt", "b.txt");
    List<String> deleted = new ArrayList<>();
    AtomicBoolean stopped = new AtomicBoolean(false);

    MirrorSweeper.Result result =
        sweeper.sweep(
            ROOT,
            listed,
            true,
            rel -> {
              deleted.add(rel);
              stopped.set(true); // the stop arrives while the first entry is being deleted
              return true;
            },
            stopped::get);

    assertEquals(1, deleted.size());
    assertEquals(1, result.deleted);
  }

  @Test
  public void notStopped_deletesWhatIsMissingFromTheSource() {
    track("a.txt", "b.txt", "c.txt");
    List<String> deleted = new ArrayList<>();

    MirrorSweeper.Result result =
        sweeper.sweep(ROOT, setOf("a.txt", "b.txt"), true, deleted::add, () -> false);

    assertEquals(List.of("c.txt"), deleted);
    assertEquals(1, result.deleted);
    verify(stateStore).deleteState(ROOT, "c.txt");
  }

  private void track(String... relativePaths) {
    List<FileSyncState> tracked = new ArrayList<>();
    for (String rel : relativePaths) {
      FileSyncState state = new FileSyncState();
      state.rootUri = ROOT;
      state.relativePath = rel;
      tracked.add(state);
    }
    when(stateStore.getAllForRoot(ROOT)).thenReturn(tracked);
  }

  private static Set<String> setOf(String... values) {
    return new HashSet<>(List.of(values));
  }
}
