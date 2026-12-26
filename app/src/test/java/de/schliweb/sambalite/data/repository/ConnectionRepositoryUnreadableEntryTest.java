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

import android.content.Context;
import androidx.test.core.app.ApplicationProvider;
import de.schliweb.sambalite.data.model.SmbConnection;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * One entry of the stored list that cannot be read must not empty the whole list: the next save
 * would write the empty list back and every connection would be gone.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ConnectionRepositoryUnreadableEntryTest {

  @Test
  public void theOtherConnectionsStay_alsoAfterTheNextSave() {
    Context context = ApplicationProvider.getApplicationContext();
    ConnectionStore.open(context)
        .write(
            "[{\"id\":\"a\",\"name\":\"NAS\",\"server\":\"10.0.0.2\"},"
                + "{\"id\":\"broken\",\"name\":\"no server\"},"
                + "{\"id\":\"c\",\"name\":\"Office\",\"server\":\"10.0.0.3\"}]");
    ConnectionRepositoryImpl repository = new ConnectionRepositoryImpl(context);

    List<SmbConnection> connections = repository.getAllConnections();
    assertEquals(2, connections.size());
    assertEquals("NAS", connections.get(0).getName());
    assertEquals("Office", connections.get(1).getName());

    SmbConnection added = new SmbConnection();
    added.setName("New");
    added.setServer("10.0.0.4");
    repository.saveConnection(added);

    assertEquals(3, new ConnectionRepositoryImpl(context).getAllConnections().size());
  }
}
