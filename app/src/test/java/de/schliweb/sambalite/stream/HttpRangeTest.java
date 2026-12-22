package de.schliweb.sambalite.stream;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/** Unit tests for {@link HttpRange}. */
public class HttpRangeTest {

  @Test
  public void noHeader_returnsNone() {
    assertEquals(HttpRange.Kind.NONE, HttpRange.parse(null, 100).getKind());
    assertEquals(HttpRange.Kind.NONE, HttpRange.parse("", 100).getKind());
  }

  @Test
  public void unknownUnit_isIgnored() {
    assertEquals(HttpRange.Kind.NONE, HttpRange.parse("items=0-10", 100).getKind());
  }

  @Test
  public void multipleRanges_areIgnored() {
    assertEquals(HttpRange.Kind.NONE, HttpRange.parse("bytes=0-9,20-29", 100).getKind());
  }

  @Test
  public void closedRange_isParsedInclusive() {
    HttpRange range = HttpRange.parse("bytes=10-19", 100);
    assertEquals(HttpRange.Kind.VALID, range.getKind());
    assertEquals(10, range.getStart());
    assertEquals(19, range.getEnd());
    assertEquals(10, range.getLength());
  }

  @Test
  public void openEndedRange_endsAtFileSizeMinusOne() {
    HttpRange range = HttpRange.parse("bytes=90-", 100);
    assertEquals(HttpRange.Kind.VALID, range.getKind());
    assertEquals(90, range.getStart());
    assertEquals(99, range.getEnd());
    assertEquals(10, range.getLength());
  }

  @Test
  public void suffixRange_returnsLastBytes() {
    HttpRange range = HttpRange.parse("bytes=-25", 100);
    assertEquals(HttpRange.Kind.VALID, range.getKind());
    assertEquals(75, range.getStart());
    assertEquals(99, range.getEnd());
    assertEquals(25, range.getLength());
  }

  @Test
  public void suffixLongerThanFile_clampsToWholeFile() {
    HttpRange range = HttpRange.parse("bytes=-500", 100);
    assertEquals(HttpRange.Kind.VALID, range.getKind());
    assertEquals(0, range.getStart());
    assertEquals(99, range.getEnd());
  }

  @Test
  public void endPastFile_clampsToLastByte() {
    HttpRange range = HttpRange.parse("bytes=95-10000", 100);
    assertEquals(HttpRange.Kind.VALID, range.getKind());
    assertEquals(95, range.getStart());
    assertEquals(99, range.getEnd());
  }

  @Test
  public void startAtOrPastFileSize_isUnsatisfiable() {
    assertEquals(HttpRange.Kind.UNSATISFIABLE, HttpRange.parse("bytes=100-", 100).getKind());
    assertEquals(HttpRange.Kind.UNSATISFIABLE, HttpRange.parse("bytes=200-300", 100).getKind());
  }

  @Test
  public void invertedOrMalformedRange_isUnsatisfiable() {
    assertEquals(HttpRange.Kind.UNSATISFIABLE, HttpRange.parse("bytes=20-10", 100).getKind());
    assertEquals(HttpRange.Kind.UNSATISFIABLE, HttpRange.parse("bytes=-0", 100).getKind());
    assertEquals(HttpRange.Kind.UNSATISFIABLE, HttpRange.parse("bytes=abc-def", 100).getKind());
    assertEquals(HttpRange.Kind.UNSATISFIABLE, HttpRange.parse("bytes=-", 100).getKind());
  }

  @Test
  public void emptyFile_hasNoSatisfiableRange() {
    assertEquals(HttpRange.Kind.UNSATISFIABLE, HttpRange.parse("bytes=0-", 0).getKind());
  }
}
