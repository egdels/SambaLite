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

import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.msfscc.fileinformation.FileBasicInformation;
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation;
import com.hierynomus.mssmb2.SMB2CreateOptions;
import com.hierynomus.smbj.share.DiskEntry;
import com.hierynomus.smbj.share.DiskShare;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

/**
 * A folder can be a link to another folder (a junction on a Windows server). The server follows it
 * in every listing, so deleting "its content" deletes the content of the folder it points to.
 * Against a mocked share, since Samba does not report such links.
 */
public class SmbTreeDeleterLinkTest {

  private static final long DIR = FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue();
  private static final long LINK = FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.getValue();

  @Test
  public void aLinkInsideADeletedFolder_isRemovedWithoutListingItsTarget() throws Exception {
    DiskShare share = mock(DiskShare.class);
    // Mocks are made before they are used in a stubbing
    DiskEntry opened = plainFolder();
    List<FileIdBothDirectoryInformation> content =
        Arrays.asList(entry("photo.jpg", 0), entry("link-to-archive", DIR | LINK));
    when(share.open(anyString(), any(), any(), any(), any(), any())).thenReturn(opened);
    when(share.list("album")).thenReturn(content);

    try (SmbTreeDeleter deleter = new SmbTreeDeleter(share, 1)) {
      deleter.deleteTree("album");
    }

    verify(share, never()).list("album\\link-to-archive");
    assertTrue(optionsOfOpen(share, "album\\link-to-archive").stream().allMatch(SmbTreeDeleterLinkTest::deletesTheLinkItself));
  }

  @Test
  public void aLinkDeletedDirectly_isRemovedWithoutListingItsTarget() throws Exception {
    DiskShare share = mock(DiskShare.class);
    DiskEntry link = mock(DiskEntry.class);
    FileBasicInformation info = mock(FileBasicInformation.class);
    when(info.getFileAttributes()).thenReturn(DIR | LINK);
    when(link.getFileInformation(FileBasicInformation.class)).thenReturn(info);
    // First tried as a file: the server answers that it is a folder
    when(share.open(anyString(), any(), any(), any(), any(), any()))
        .thenThrow(
            new com.hierynomus.mssmb2.SMBApiException(
                com.hierynomus.mserref.NtStatus.STATUS_FILE_IS_A_DIRECTORY.getValue(),
                com.hierynomus.mssmb2.SMB2MessageCommandCode.SMB2_CREATE,
                null))
        .thenReturn(link);

    List<Exception> results;
    try (SmbTreeDeleter deleter = new SmbTreeDeleter(share, 1)) {
      results = deleter.deleteAll(Collections.singletonList("link-to-archive"));
    }

    assertNull(results.get(0));
    verify(share, never()).list(anyString());
    verify(share, never()).rmdir(anyString(), eq(true));
  }

  private static boolean deletesTheLinkItself(Set<SMB2CreateOptions> options) {
    return options.contains(SMB2CreateOptions.FILE_OPEN_REPARSE_POINT);
  }

  @SuppressWarnings({"unchecked", "rawtypes"})
  private static List<Set<SMB2CreateOptions>> optionsOfOpen(DiskShare share, String path) {
    ArgumentCaptor<Set> options = ArgumentCaptor.forClass(Set.class);
    verify(share, org.mockito.Mockito.atLeastOnce())
        .open(eq(path), any(), any(), any(), any(), options.capture());
    return (List) options.getAllValues();
  }

  private static DiskEntry plainFolder() {
    DiskEntry entry = mock(DiskEntry.class);
    FileBasicInformation info = mock(FileBasicInformation.class);
    when(info.getFileAttributes()).thenReturn(DIR);
    when(entry.getFileInformation(FileBasicInformation.class)).thenReturn(info);
    return entry;
  }

  private static FileIdBothDirectoryInformation entry(String name, long attributes) {
    FileIdBothDirectoryInformation info = mock(FileIdBothDirectoryInformation.class);
    when(info.getFileName()).thenReturn(name);
    when(info.getFileAttributes()).thenReturn(attributes);
    return info;
  }
}
