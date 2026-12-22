/*
 * Copyright 2025 Christian Kierdorf
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */
package de.schliweb.sambalite.stream;

import androidx.annotation.NonNull;
import de.schliweb.sambalite.data.repository.SmbFileStream;
import de.schliweb.sambalite.util.LogUtils;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Minimal loopback HTTP server that streams one {@link SmbFileStream} to an external media player.
 *
 * <p>Binds only to {@code 127.0.0.1} on an ephemeral port and serves only the one file whose
 * unguessable random token is in the request path. Supports {@code GET}, {@code HEAD} and single
 * byte ranges, which players use for seeking.
 */
public final class LoopbackHttpServer {

  private static final String TAG = "LoopbackHttpServer";
  private static final int MAX_HEADER_BYTES = 16 * 1024;
  private static final int IO_BUFFER_SIZE = 256 * 1024;
  private static final int SOCKET_READ_TIMEOUT_MS = 60_000;

  private final SmbFileStream stream;
  private final String mimeType;
  private final String token;
  private final long size;
  private final ServerSocket serverSocket;
  private final ExecutorService clientExecutor;
  private final Set<Socket> clientSockets = ConcurrentHashMap.newKeySet();
  private final AtomicLong lastActivity = new AtomicLong(System.currentTimeMillis());
  private final AtomicBoolean closed = new AtomicBoolean(false);
  private final String url;

  /**
   * Creates and binds the server. Call {@link #start()} to begin accepting connections.
   *
   * @param stream the SMB stream to serve; the server does not close it
   * @param fileName the original file name, used in the URL and response headers
   * @param mimeType the MIME type sent to the player
   */
  public LoopbackHttpServer(
      @NonNull SmbFileStream stream, @NonNull String fileName, @NonNull String mimeType)
      throws IOException {
    this.stream = stream;
    this.mimeType = mimeType;
    this.size = stream.getSize();
    this.token = generateToken();
    this.serverSocket = new ServerSocket();
    try {
      serverSocket.setReuseAddress(true);
      byte[] loopback = new byte[] {127, 0, 0, 1};
      serverSocket.bind(new InetSocketAddress(InetAddress.getByAddress(loopback), 0), 16);
    } catch (IOException e) {
      try {
        serverSocket.close();
      } catch (IOException ignored) {
      }
      throw e;
    }
    this.clientExecutor = Executors.newCachedThreadPool(daemonFactory("MediaStreamHttpClient"));
    this.url =
        "http://127.0.0.1:"
            + serverSocket.getLocalPort()
            + "/"
            + token
            + "/"
            + encodePathSegment(fileName);
  }

  /** The loopback URL of the stream, including the random session token. */
  public @NonNull String getUrl() {
    return url;
  }

  public long getSize() {
    return size;
  }

  /** The port the server is bound to on loopback. */
  public int getPort() {
    return serverSocket.getLocalPort();
  }

  /** Starts accepting connections on a daemon thread. */
  public void start() {
    Thread acceptThread =
        new Thread(
            () -> {
              while (!closed.get()) {
                try {
                  Socket socket = serverSocket.accept();
                  if (closed.get()) {
                    closeQuietly(socket);
                    break;
                  }
                  socket.setSoTimeout(SOCKET_READ_TIMEOUT_MS);
                  clientSockets.add(socket);
                  touch();
                  try {
                    clientExecutor.execute(() -> handleClient(socket));
                  } catch (RejectedExecutionException e) {
                    clientSockets.remove(socket);
                    closeQuietly(socket);
                  }
                } catch (IOException e) {
                  if (!closed.get()) {
                    LogUtils.w(TAG, "Accept failed: " + e.getMessage());
                  }
                }
              }
            },
            "MediaStreamHttpAccept");
    acceptThread.setDaemon(true);
    acceptThread.start();
  }

  /** Whether no request/response activity happened for longer than {@code timeoutMs}. */
  public boolean isIdle(long now, long timeoutMs) {
    return now - lastActivity.get() > timeoutMs;
  }

  /** Stops accepting connections and closes all open client sockets. Does not close the stream. */
  public void close() {
    if (!closed.compareAndSet(false, true)) {
      return;
    }
    try {
      serverSocket.close();
    } catch (IOException ignored) {
    }
    for (Socket socket : clientSockets) {
      closeQuietly(socket);
    }
    clientSockets.clear();
    clientExecutor.shutdownNow();
  }

  private void touch() {
    lastActivity.set(System.currentTimeMillis());
  }

  private void handleClient(Socket socket) {
    try {
      InputStream input = socket.getInputStream();
      OutputStream output = socket.getOutputStream();
      String headerBlock = readHeaders(input);
      touch();
      if (headerBlock == null) {
        writeErrorResponse(output, 400, "Bad Request", null);
        return;
      }
      String[] lines = headerBlock.split("\r\n");
      if (lines.length == 0) {
        writeErrorResponse(output, 400, "Bad Request", null);
        return;
      }
      String[] request = lines[0].split(" ");
      if (request.length < 2) {
        writeErrorResponse(output, 400, "Bad Request", null);
        return;
      }
      String method = request[0];
      String target = request[1];
      int query = target.indexOf('?');
      if (query >= 0) {
        target = target.substring(0, query);
      }
      Map<String, String> headers = parseHeaders(lines);
      if (!isAuthorizedPath(target)) {
        writeErrorResponse(output, 404, "Not Found", null);
        return;
      }
      if (!"GET".equals(method) && !"HEAD".equals(method)) {
        writeErrorResponse(output, 405, "Method Not Allowed", "Allow: GET, HEAD\r\n");
        return;
      }

      HttpRange range = HttpRange.parse(headers.get("range"), size);
      if (range.getKind() == HttpRange.Kind.UNSATISFIABLE) {
        String extra = "Content-Range: bytes */" + size + "\r\n";
        writeErrorResponse(output, 416, "Range Not Satisfiable", extra);
        return;
      }

      boolean partial = range.getKind() == HttpRange.Kind.VALID;
      long start;
      long contentLength;
      if (partial) {
        start = range.getStart();
        contentLength = range.getLength();
      } else {
        start = 0;
        contentLength = size;
      }

      StringBuilder response = new StringBuilder();
      response
          .append("HTTP/1.1 ")
          .append(partial ? "206 Partial Content" : "200 OK")
          .append("\r\n")
          .append("Content-Type: ")
          .append(mimeType)
          .append("\r\n")
          .append("Content-Length: ")
          .append(contentLength)
          .append("\r\n")
          .append("Accept-Ranges: bytes\r\n")
          .append("Connection: close\r\n")
          .append("Cache-Control: no-store\r\n");
      if (partial) {
        response
            .append("Content-Range: bytes ")
            .append(range.getStart())
            .append("-")
            .append(range.getEnd())
            .append("/")
            .append(size)
            .append("\r\n");
      }
      response.append("\r\n");
      output.write(response.toString().getBytes(StandardCharsets.ISO_8859_1));
      output.flush();
      touch();

      if ("HEAD".equals(method) || contentLength == 0) {
        return;
      }

      byte[] buffer = new byte[(int) Math.min(IO_BUFFER_SIZE, Math.max(1, contentLength))];
      long offset = start;
      long remaining = contentLength;
      while (remaining > 0 && !closed.get()) {
        int want = (int) Math.min(buffer.length, remaining);
        int read = stream.read(offset, buffer, want);
        if (read <= 0) {
          LogUtils.w(
              TAG,
              "Remote stream ended early at offset "
                  + offset
                  + " ("
                  + remaining
                  + " bytes still expected)");
          return;
        }
        try {
          output.write(buffer, 0, read);
          output.flush();
        } catch (IOException clientGone) {
          LogUtils.d(TAG, "Player closed the connection: " + clientGone.getMessage());
          return;
        }
        offset += read;
        remaining -= read;
        touch();
      }
    } catch (IOException e) {
      if (!closed.get()) {
        LogUtils.d(TAG, "HTTP client connection ended: " + e.getMessage());
      }
    } catch (Exception e) {
      if (!closed.get()) {
        LogUtils.w(TAG, "Error serving HTTP request: " + e.getMessage());
      }
    } finally {
      clientSockets.remove(socket);
      closeQuietly(socket);
    }
  }

  private void sendStatusAndHeaders(
      OutputStream output, int code, String reason, String extraHeaders, long contentLength)
      throws IOException {
    StringBuilder response = new StringBuilder();
    response
        .append("HTTP/1.1 ")
        .append(code)
        .append(' ')
        .append(reason)
        .append("\r\n")
        .append("Content-Length: ")
        .append(contentLength)
        .append("\r\n")
        .append("Connection: close\r\n");
    if (extraHeaders != null) {
      response.append(extraHeaders);
    }
    response.append("\r\n");
    output.write(response.toString().getBytes(StandardCharsets.ISO_8859_1));
    output.flush();
  }

  private void writeErrorResponse(OutputStream output, int code, String reason, String extraHeaders)
      throws IOException {
    sendStatusAndHeaders(output, code, reason, extraHeaders, 0);
  }

  private boolean isAuthorizedPath(String target) {
    if (target == null || !target.startsWith("/")) {
      return false;
    }
    String[] parts = target.split("/", 3);
    if (parts.length < 2) {
      return false;
    }
    byte[] supplied = parts[1].getBytes(StandardCharsets.UTF_8);
    byte[] expected = token.getBytes(StandardCharsets.UTF_8);
    return MessageDigest.isEqual(supplied, expected);
  }

  private static String readHeaders(InputStream input) throws IOException {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    int state = 0;
    int b;
    while ((b = input.read()) != -1) {
      bytes.write(b);
      if (bytes.size() > MAX_HEADER_BYTES) {
        return null;
      }
      switch (state) {
        case 0:
          state = b == '\r' ? 1 : 0;
          break;
        case 1:
          state = b == '\n' ? 2 : (b == '\r' ? 1 : 0);
          break;
        case 2:
          state = b == '\r' ? 3 : 0;
          break;
        case 3:
          if (b == '\n') {
            return new String(bytes.toByteArray(), StandardCharsets.ISO_8859_1);
          }
          state = 0;
          break;
        default:
          state = 0;
          break;
      }
    }
    return null;
  }

  private static Map<String, String> parseHeaders(String[] lines) {
    Map<String, String> headers = new HashMap<>();
    for (int i = 1; i < lines.length; i++) {
      int colon = lines[i].indexOf(':');
      if (colon <= 0) {
        continue;
      }
      String name = lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT);
      String value = lines[i].substring(colon + 1).trim();
      headers.put(name, value);
    }
    return headers;
  }

  private static String encodePathSegment(String value) {
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
    StringBuilder encoded = new StringBuilder(bytes.length * 3);
    for (byte b : bytes) {
      int c = b & 0xff;
      boolean unreserved =
          (c >= 'A' && c <= 'Z')
              || (c >= 'a' && c <= 'z')
              || (c >= '0' && c <= '9')
              || c == '-'
              || c == '_'
              || c == '.'
              || c == '~';
      if (unreserved) {
        encoded.append((char) c);
      } else {
        encoded.append('%');
        encoded.append(Character.toUpperCase(Character.forDigit(c >> 4, 16)));
        encoded.append(Character.toUpperCase(Character.forDigit(c & 0x0f, 16)));
      }
    }
    return encoded.toString();
  }

  private static String generateToken() {
    byte[] bytes = new byte[16];
    new SecureRandom().nextBytes(bytes);
    StringBuilder hex = new StringBuilder(bytes.length * 2);
    for (byte b : bytes) {
      hex.append(String.format(Locale.ROOT, "%02x", b));
    }
    return hex.toString();
  }

  private static ThreadFactory daemonFactory(String name) {
    return r -> {
      Thread thread = new Thread(r, name);
      thread.setDaemon(true);
      return thread;
    };
  }

  private static void closeQuietly(Socket socket) {
    if (socket == null) {
      return;
    }
    try {
      socket.close();
    } catch (IOException ignored) {
    }
  }
}
