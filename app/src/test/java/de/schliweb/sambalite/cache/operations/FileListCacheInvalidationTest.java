/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.cache.operations;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import de.schliweb.sambalite.cache.exception.CacheExceptionHandler;
import de.schliweb.sambalite.cache.key.CacheKeyGenerator;
import de.schliweb.sambalite.cache.serialization.SerializationValidator;
import de.schliweb.sambalite.cache.statistics.CacheStatistics;
import de.schliweb.sambalite.cache.strategy.MemoryCacheStrategy;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.model.SmbFileItem;
import java.io.Serializable;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * After a folder was renamed or deleted, and after a connection was edited, every cached listing
 * of the connection has to go: the listings of the folder and of everything below it are stored
 * under paths that no longer exist, or belong to another server.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FileListCacheInvalidationTest {

  private FileListCacheOperations lists;

  @Before
  public void setUp() {
    CacheStatistics statistics = new CacheStatistics();
    CacheExceptionHandler handler = new CacheExceptionHandler(statistics);
    lists =
        new FileListCacheOperations(
            new MemoryCacheStrategy<String, Serializable>(statistics),
            new CacheKeyGenerator(handler),
            new SerializationValidator(handler),
            handler,
            statistics);
  }

  @Test
  public void invalidatingAConnection_removesTheListingsOfAllItsFolders_andOnlyThose() {
    SmbConnection nas = connection("11111111-aaaa");
    SmbConnection office = connection("22222222-bbbb");
    lists.cacheFileList(nas, "", listing("root.txt"));
    lists.cacheFileList(nas, "Photos", listing("a.jpg"));
    lists.cacheFileList(nas, "Photos/2024/Urlaub", listing("b.jpg"));
    lists.cacheFileList(office, "Photos", listing("c.jpg"));

    lists.invalidateAllFileLists(nas);

    assertNull(lists.getCachedFileList(nas, ""));
    assertNull(lists.getCachedFileList(nas, "Photos"));
    assertNull(lists.getCachedFileList(nas, "Photos/2024/Urlaub"));
    assertEquals("c.jpg", lists.getCachedFileList(office, "Photos").get(0).getName());
  }

  private static SmbConnection connection(String id) {
    SmbConnection connection = new SmbConnection();
    connection.setId(id);
    connection.setName(id);
    return connection;
  }

  private static List<SmbFileItem> listing(String name) {
    return Collections.singletonList(
        new SmbFileItem(name, name, SmbFileItem.Type.FILE, 1, new Date()));
  }
}
