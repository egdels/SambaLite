package de.schliweb.sambalite.stream;

import static org.junit.Assert.*;

import de.schliweb.sambalite.util.EnhancedFileUtils;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Tests MIME-type based video detection used by the streaming feature. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class VideoStreamHelpersTest {

  @Test
  public void recognizesVideoMimeTypes() {
    assertTrue(EnhancedFileUtils.isVideoFile("movie.mkv"));
    assertTrue(EnhancedFileUtils.isVideoFile("clip.mp4"));
    assertTrue(EnhancedFileUtils.isVideoFile("clip.webm"));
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
}
