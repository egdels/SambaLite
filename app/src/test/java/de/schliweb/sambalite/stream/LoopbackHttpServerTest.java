package de.schliweb.sambalite.stream;

import static org.junit.Assert.*;

import de.schliweb.sambalite.data.repository.SmbFileStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Tests the loopback HTTP server against an in-memory {@link SmbFileStream}. */
public class LoopbackHttpServerTest {

  private static final int SIZE = 4096;
  private static final byte[] DATA = new byte[SIZE];

  static {
    for (int i = 0; i < SIZE; i++) {
      DATA[i] = (byte) (i * 31 + 7);
    }
  }

  private FakeStream stream;
  private LoopbackHttpServer server;

  @Before
  public void setUp() throws Exception {
    stream = new FakeStream(DATA);
    server = new LoopbackHttpServer(stream, "My movie.mp4", "video/mp4");
    server.start();
  }

  @After
  public void tearDown() {
    if (server != null) {
      server.close();
    }
  }

  @Test
  public void url_isLoopbackAndEncodesFileName() {
    assertTrue(server.getUrl().startsWith("http://127.0.0.1:" + server.getPort() + "/"));
    assertTrue(server.getUrl().endsWith("/My%20movie.mp4"));
  }

  @Test
  public void get_returnsFullFile() throws Exception {
    Response response = request(server.getUrl(), "GET", null);

    assertEquals(200, response.code);
    assertEquals("video/mp4", response.header("Content-Type"));
    assertEquals(String.valueOf(SIZE), response.header("Content-Length"));
    assertEquals("bytes", response.header("Accept-Ranges"));
    assertArrayEquals(DATA, response.body);
  }

  @Test
  public void rangeGet_returnsPartialContent() throws Exception {
    Response response = request(server.getUrl(), "GET", "bytes=100-199");

    assertEquals(206, response.code);
    assertEquals("bytes 100-199/" + SIZE, response.header("Content-Range"));
    assertEquals("100", response.header("Content-Length"));
    assertArrayEquals(java.util.Arrays.copyOfRange(DATA, 100, 200), response.body);
  }

  @Test
  public void openEndedAndSuffixRanges_work() throws Exception {
    Response openEnded = request(server.getUrl(), "GET", "bytes=4090-");
    assertEquals(206, openEnded.code);
    assertArrayEquals(java.util.Arrays.copyOfRange(DATA, 4090, SIZE), openEnded.body);

    Response suffix = request(server.getUrl(), "GET", "bytes=-10");
    assertEquals(206, suffix.code);
    assertEquals("bytes 4086-4095/" + SIZE, suffix.header("Content-Range"));
    assertArrayEquals(java.util.Arrays.copyOfRange(DATA, SIZE - 10, SIZE), suffix.body);
  }

  @Test
  public void head_returnsHeadersWithoutBody() throws Exception {
    Response full = request(server.getUrl(), "HEAD", null);
    assertEquals(200, full.code);
    assertEquals(String.valueOf(SIZE), full.header("Content-Length"));
    assertEquals(0, full.body.length);

    Response ranged = request(server.getUrl(), "HEAD", "bytes=10-19");
    assertEquals(206, ranged.code);
    assertEquals("10", ranged.header("Content-Length"));
    assertEquals(0, ranged.body.length);
  }

  @Test
  public void unsatisfiableRange_returns416() throws Exception {
    Response response = request(server.getUrl(), "GET", "bytes=" + SIZE + "-");

    assertEquals(416, response.code);
    assertEquals("bytes */" + SIZE, response.header("Content-Range"));
  }

  @Test
  public void wrongToken_returns404() throws Exception {
    String wrong =
        "http://127.0.0.1:" + server.getPort() + "/00000000000000000000000000000000/My%20movie.mp4";

    Response response = request(wrong, "GET", null);

    assertEquals(404, response.code);
  }

  @Test
  public void closingServer_doesNotCloseStream() {
    server.close();
    assertFalse(stream.closed);
  }

  private static Response request(String url, String method, String range) throws IOException {
    HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
    connection.setRequestMethod(method);
    connection.setConnectTimeout(3000);
    connection.setReadTimeout(3000);
    connection.setUseCaches(false);
    if (range != null) {
      connection.setRequestProperty("Range", range);
    }
    int code = connection.getResponseCode();
    InputStream input = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
    byte[] body = new byte[0];
    if (input != null) {
      try (InputStream in = input) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        int read;
        while ((read = in.read(buffer)) != -1) {
          out.write(buffer, 0, read);
        }
        body = out.toByteArray();
      }
    }
    Response response = new Response(code, connection, body);
    connection.disconnect();
    return response;
  }

  private static final class Response {
    final int code;
    final java.util.Map<String, java.util.List<String>> headers;
    final byte[] body;

    Response(int code, HttpURLConnection connection, byte[] body) {
      this.code = code;
      this.headers = connection.getHeaderFields();
      this.body = body;
    }

    String header(String name) {
      for (java.util.Map.Entry<String, java.util.List<String>> entry : headers.entrySet()) {
        if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)) {
          return entry.getValue().isEmpty() ? null : entry.getValue().get(0);
        }
      }
      return null;
    }
  }

  private static final class FakeStream implements SmbFileStream {
    private final byte[] data;
    volatile boolean closed;

    FakeStream(byte[] data) {
      this.data = data;
    }

    @Override
    public long getSize() {
      return data.length;
    }

    @Override
    public int read(long offset, byte[] buffer, int length) throws IOException {
      if (offset < 0 || offset >= data.length) {
        return 0;
      }
      int count = (int) Math.min(length, data.length - offset);
      System.arraycopy(data, (int) offset, buffer, 0, count);
      return count;
    }

    @Override
    public void close() {
      closed = true;
    }
  }
}
