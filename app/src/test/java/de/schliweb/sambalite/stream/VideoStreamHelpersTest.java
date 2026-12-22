package de.schliweb.sambalite.stream;

import static org.junit.Assert.*;

import de.schliweb.sambalite.util.EnhancedFileUtils;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests video detection and path helpers used by the streaming feature. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class VideoStreamHelpersTest {

  @Test
  public void recognizesVideoExtensions() {
    assertTrue(EnhancedFileUtils.isVideoFile("movie.mkv"));
    assertTrue(EnhancedFileUtils.isVideoFile("clip.mp4"));
    assertTrue(EnhancedFileUtils.isVideoFile("clip.mpg"));
    assertTrue(EnhancedFileUtils.isVideoFile("clip.mpeg"));
    assertTrue(EnhancedFileUtils.isVideoFile("clip.ts"));
    assertTrue(EnhancedFileUtils.isVideoFile("clip.m2ts"));
  }

  @Test
  public void rejectsNonVideoFiles() {
    assertFalse(EnhancedFileUtils.isVideoFile("report.pdf"));
    assertFalse(EnhancedFileUtils.isVideoFile("photo.jpg"));
    assertFalse(EnhancedFileUtils.isVideoFile("song.mp3"));
    assertFalse(EnhancedFileUtils.isVideoFile("README"));
    assertFalse(EnhancedFileUtils.isVideoFile(""));
    assertFalse(EnhancedFileUtils.isVideoFile(null));
  }

  @Test
  public void videoMimeType_fallsBackToWildcard() {
    assertEquals("video/mp4", EnhancedFileUtils.getVideoMimeType("movie.mp4"));
    assertEquals("video/*", EnhancedFileUtils.getVideoMimeType("movie.unknownvideo"));
  }

  @Test
  public void parentDirectory_normalizesPaths() {
    assertEquals("Movies/Action", MediaStreamManager.parentDirectory("Movies/Action/clip.mp4"));
    assertEquals("", MediaStreamManager.parentDirectory("clip.mp4"));
    assertEquals("root", MediaStreamManager.parentDirectory("/root/clip.mp4"));
    assertEquals("dir", MediaStreamManager.parentDirectory("dir\\clip.mp4"));
    assertEquals("", MediaStreamManager.parentDirectory(null));
  }
}
