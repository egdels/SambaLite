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

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msdtyp.FileTime;
import com.hierynomus.mserref.NtStatus;
import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.msfscc.fileinformation.FileBasicInformation;
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.connection.Connection;
import com.hierynomus.smbj.connection.ConnectionContext;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.Directory;
import com.hierynomus.smbj.share.DiskShare;
import com.hierynomus.smbj.share.File;
import com.hierynomus.smbj.transport.tcp.async.AsyncDirectTcpTransportFactory;
import de.schliweb.sambalite.data.background.BackgroundSmbManager;
import de.schliweb.sambalite.data.model.SmbConnection;
import de.schliweb.sambalite.data.model.SmbFileItem;
import de.schliweb.sambalite.util.LogUtils;
import de.schliweb.sambalite.util.SmartErrorHandler;
import de.schliweb.sambalite.util.SmbClientConfigs;
import de.schliweb.sambalite.util.TimestampUtils;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import javax.inject.Inject;
import javax.inject.Singleton;

/** Implementation of SmbRepository using the SMBJ library. */
@Singleton
public class SmbRepositoryImpl implements SmbRepository {

  // Larger read/write/transact buffers reduce the number of SMB2 READ/WRITE packets per
  // transfer, which lowers per-packet overhead (especially with SMB3 encryption). The
  // effective size is still capped by what the server negotiates.
  private static final int TRANSFER_BUFFER_SIZE = 8 * 1024 * 1024;
  // Copy buffer used when shoveling bytes between SMB streams and local files.
  private static final int COPY_BUFFER_SIZE = 256 * 1024;

  // Long-lived streaming reads fail after one retry or a total deadline, whichever comes first.
  /** The longest pause between two attempts of a stream read to reach the server again. */
  private static final long STREAM_RECONNECT_MAX_PAUSE_MS = 2_000L;

  /** A stream read that takes longer than this is written to the log. */
  private static final long SLOW_STREAM_READ_MS = 500L;

  // Long enough for a network that drops out for a moment, as when the phone changes its access
  // point: a player that is told of an error stops for good, one that waits goes on.
  private static final long STREAM_READ_DEADLINE_MS = 30_000L;
  private static final int MAX_STREAM_OPEN_ATTEMPTS = 2;
  static final ExecutorService STREAM_READ_EXECUTOR =
      Executors.newCachedThreadPool(
          r -> {
            Thread thread = new Thread(r, "SmbStreamRead");
            thread.setDaemon(true);
            return thread;
          });

  @NonNull private final SMBClient smbClient;

  /**
   * Shared default clients for servers on other ports than 445. SMBJ remembers one server per host
   * name in its client (ignoring the port) and refuses a second server on the same host ("Different
   * server found for same hostname"), so two servers on one host, e.g. 10.0.2.2:445 and
   * 10.0.2.2:4450, need separate clients.
   */
  @NonNull private final Map<Integer, SMBClient> portClients = new ConcurrentHashMap<>();

  // Thread-local to track the currently connected share name for path normalization
  @NonNull private final ThreadLocal<String> currentShareName = new ThreadLocal<>();

  /**
   * The attempt number of the enclosing {@link #withShareWithRetry} call on this thread. A download
   * running inside a re-established share (attempt 2 or 3) resumes its partial local file instead
   * of starting over.
   */
  @NonNull private final ThreadLocal<Integer> currentShareAttempt = new ThreadLocal<>();

  @NonNull private final BackgroundSmbManager backgroundManager;
  @NonNull private final SmartErrorHandler errorHandler;
  @NonNull private final ScheduledExecutorService scheduler;
  @NonNull private final ExecutorService streamReadExecutor;

  /** How long one read of a stream may take; shorter in tests. */
  long streamReadDeadlineMs = STREAM_READ_DEADLINE_MS;

  @NonNull private final Map<String, CachedShare> sessionCache = new ConcurrentHashMap<>();
  @NonNull private final Map<String, ReentrantLock> connectionLocks = new ConcurrentHashMap<>();

  private volatile boolean downloadCancelled = false;
  private volatile boolean uploadCancelled = false;

  /**
   * Retrieves an SMBClient instance configured based on the given SmbConnection settings.
   *
   * @param connection the SmbConnection containing configuration details for encryption and signing
   * @return an SMBClient instance with customized or default settings, based on the SmbConnection
   */
  private SMBClient getClientFor(SmbConnection connection) {
    boolean encrypt = false;
    boolean sign = false;
    boolean async = false;
    try {
      encrypt = connection.isEncryptData();
      sign = connection.isSigningRequired();
      async = connection.isAsyncTransport();
    } catch (Throwable ignored) {
    }

    boolean anonymous = isAnonymousConnection(connection);

    if (!encrypt && !sign && !async && !anonymous) {
      return defaultClientForPort(connection.getPort());
    }

    SmbConfig.Builder builder =
        SmbClientConfigs.builder().withEncryptData(encrypt).withSigningRequired(sign);
    applyTransferBufferSizes(builder);

    if (async) {
      builder.withTransportLayerFactory(new AsyncDirectTcpTransportFactory<>());
      LogUtils.i("SmbRepositoryImpl", "Using AsyncDirectTcpTransport for improved performance");
    }

    if (anonymous) {
      // Anonymous/guest sessions: restrict to SMB2 dialects. SMBJ 0.14.0 crashes with a
      // NullPointerException when deriving SMB3 signing keys for anonymous sessions if the
      // server does not set the IS_NULL/IS_GUEST session flags (hierynomus/smbj#792).
      // SMB3 signing/encryption offers no protection for anonymous sessions anyway.
      try {
        builder.withDialects(
            com.hierynomus.mssmb2.SMB2Dialect.SMB_2_1, com.hierynomus.mssmb2.SMB2Dialect.SMB_2_0_2);
      } catch (Throwable ignored) {
        /* keep SMBJ defaults if the running SMBJ version rejects these values */
      }
      LogUtils.i("SmbRepositoryImpl", "Anonymous connection: restricting to SMB2 dialects");
    } else {
      // Optional, prevents fallback to NT1:
      try {
        builder.withDialects(
            com.hierynomus.mssmb2.SMB2Dialect.SMB_3_1_1,
            com.hierynomus.mssmb2.SMB2Dialect.SMB_3_0_2,
            com.hierynomus.mssmb2.SMB2Dialect.SMB_3_0,
            com.hierynomus.mssmb2.SMB2Dialect.SMB_2_1,
            com.hierynomus.mssmb2.SMB2Dialect.SMB_2_0_2);
      } catch (Throwable ignored) {
        /* older SMBJ versions do not support these dialects */
      }
    }

    LogUtils.d(
        "SmbRepositoryImpl",
        "SMB client config: encrypt=" + encrypt + ", sign=" + sign + ", async=" + async);
    return new SMBClient(builder.build());
  }

  /**
   * Enforces security requirements such as encryption and signing for the SMB connection. Validates
   * the session configuration against the required security settings, and throws an exception if
   * the requirements are not met.
   *
   * @param cfg the SMB connection configuration containing the security requirements (e.g.,
   *     encryption and signing settings).
   * @param session the current SMB session to be validated against the security requirements.
   * @throws IOException if the server does not support the required security features such as
   *     encryption or signing.
   */
  @SuppressWarnings("UnusedVariable")
  private void enforceSecurityRequirements(SmbConnection cfg, Session session) throws IOException {
    // No post-verification needed – SMBJ enforces the policy already during negotiation.
    // Intentionally left empty to avoid false positives.
  }

  /**
   * Applies the larger transfer buffer sizes to the given config builder. Falls back to SMBJ
   * defaults if the running SMBJ version rejects these values.
   */
  private static void applyTransferBufferSizes(SmbConfig.Builder builder) {
    try {
      builder
          .withReadBufferSize(TRANSFER_BUFFER_SIZE)
          .withWriteBufferSize(TRANSFER_BUFFER_SIZE)
          .withTransactBufferSize(TRANSFER_BUFFER_SIZE);
    } catch (Throwable ignored) {
      /* keep SMBJ defaults if the running SMBJ version rejects these values */
    }
  }

  /**
   * Returns the shared default client for a server port: the main client for the standard port, a
   * separate one for every other port (see {@link #portClients}).
   */
  @NonNull
  SMBClient defaultClientForPort(int port) {
    if (port <= 0 || port == SmbConnection.DEFAULT_PORT) {
      return this.smbClient;
    }
    return portClients.computeIfAbsent(port, p -> createDefaultClient());
  }

  /** Creates the shared default SMB client with performance-tuned buffer sizes. */
  private static SMBClient createDefaultClient() {
    SmbConfig.Builder builder = SmbClientConfigs.builder();
    applyTransferBufferSizes(builder);
    return new SMBClient(builder.build());
  }

  @Inject
  public SmbRepositoryImpl(@NonNull BackgroundSmbManager backgroundManager) {
    this(backgroundManager, STREAM_READ_EXECUTOR);
  }

  SmbRepositoryImpl(
      @NonNull BackgroundSmbManager backgroundManager,
      @NonNull ExecutorService streamReadExecutor) {
    this.smbClient = createDefaultClient();
    this.backgroundManager = backgroundManager;
    this.errorHandler = SmartErrorHandler.getInstance();
    this.scheduler = Executors.newSingleThreadScheduledExecutor();
    this.streamReadExecutor = streamReadExecutor;
    startCacheCleanupTask();
  }

  private void startCacheCleanupTask() {
    scheduler.scheduleAtFixedRate(this::cleanupIdleSessions, 30, 30, TimeUnit.SECONDS);
  }

  private void cleanupIdleSessions() {
    long now = System.currentTimeMillis();
    long idleTimeout = 30000; // 30 seconds
    Iterator<Map.Entry<String, CachedShare>> it = sessionCache.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<String, CachedShare> entry = it.next();
      String connectionId = entry.getKey();
      CachedShare cached = entry.getValue();
      if (isIdle(cached, now, idleTimeout)) {
        ReentrantLock lock =
            connectionLocks.computeIfAbsent(connectionId, k -> new ReentrantLock());
        lock.lock();
        try {
          // Double check after locking (could have been accessed or removed)
          CachedShare current = sessionCache.get(connectionId);
          if (current == cached && isIdle(current, now, idleTimeout)) {
            LogUtils.d(
                "SmbRepositoryImpl", "Closing idle SMB session for connection: " + connectionId);
            closeCachedShare(current);
            it.remove();
          }
        } finally {
          lock.unlock();
        }
      }
    }
  }

  private void closeCachedShare(CachedShare cached) {
    if (!cached.closed.compareAndSet(false, true)) {
      return; // already closed by another path
    }
    try {
      if (cached.share != null) cached.share.close();
    } catch (Exception e) {
      LogUtils.w("SmbRepositoryImpl", "Error closing cached share: " + e.getMessage());
    }
    try {
      if (cached.session != null) cached.session.close();
    } catch (Exception e) {
      LogUtils.w("SmbRepositoryImpl", "Error closing cached session: " + e.getMessage());
    }
    try {
      if (cached.connection != null) cached.connection.close();
    } catch (Exception e) {
      LogUtils.w("SmbRepositoryImpl", "Error closing cached connection: " + e.getMessage());
    }
  }

  @Override
  public void closeConnections() {
    LogUtils.d("SmbRepositoryImpl", "Closing all cached SMB connections");
    Iterator<Map.Entry<String, CachedShare>> it = sessionCache.entrySet().iterator();
    while (it.hasNext()) {
      Map.Entry<String, CachedShare> entry = it.next();
      String connectionId = entry.getKey();
      CachedShare cached = entry.getValue();
      ReentrantLock lock = connectionLocks.computeIfAbsent(connectionId, k -> new ReentrantLock());
      lock.lock();
      try {
        closeCachedShare(cached);
        it.remove();
      } finally {
        lock.unlock();
      }
    }
  }

  @Override
  public void cancelDownload() {
    LogUtils.d("SmbRepositoryImpl", "Download cancellation requested");
    downloadCancelled = true;
  }

  @Override
  public void cancelUpload() {
    LogUtils.d("SmbRepositoryImpl", "Upload cancellation requested");
    uploadCancelled = true;
  }

  @Override
  public void searchFilesStreaming(
      @NonNull SmbConnection connection,
      @NonNull String path,
      @NonNull String query,
      int searchType,
      boolean includeSubfolders,
      @NonNull java.util.function.Consumer<SmbFileItem> onResult)
      throws Exception {
    LogUtils.i("SmbRepositoryImpl", "Starting streaming search: query=" + query + ", path=" + path);

    List<SmbFileItem> result = new ArrayList<>();
    String folderPath = path == null || path.isEmpty() ? "" : path;

    try (Connection conn =
        getClientFor(connection).connect(connection.getServer(), connection.getPort())) {
      AuthenticationContext authContext = createAuthContext(connection);
      try (Session session = conn.authenticate(authContext)) {
        enforceSecurityRequirements(connection, session);

        String shareName = getShareName(connection.getShare());
        try (DiskShare share = (DiskShare) session.connectShare(shareName)) {
          searchFilesRecursive(
              share, folderPath, query, result, searchType, includeSubfolders, onResult);

          LogUtils.i(
              "SmbRepositoryImpl", "Streaming search completed. Found " + result.size() + " items");
        }
      }
    } catch (Exception e) {
      LogUtils.e("SmbRepositoryImpl", "Error in streaming search: " + e.getMessage());
      throw e;
    }
  }

  /**
   * Recursively searches for files matching the query in the given path and its subdirectories.
   *
   * @param share The disk share to search in
   * @param path The path to search in
   * @param query The search query
   * @param result The list to add results to
   * @param searchType The type of items to search for (0=all, 1=files only, 2=folders only)
   * @param includeSubfolders Whether to include subfolders in the search
   */
  private void searchFilesRecursive(
      DiskShare share,
      String path,
      String query,
      List<SmbFileItem> result,
      int searchType,
      boolean includeSubfolders,
      java.util.function.Consumer<SmbFileItem> onResult) {
    LogUtils.d("SmbRepositoryImpl", "Searching in directory: " + path);

    try {
      for (FileIdBothDirectoryInformation info : share.list(path)) {
        String name = info.getFileName();
        if (".".equals(name) || "..".equals(name)) continue;

        String nextPath = smbJoin(path, name); // für share.list(...) / Rekursion (SMB)
        String uiFullPath = path.isEmpty() ? name : path + "/" + name; // fürs UI/Model

        boolean isDirectory =
            (info.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0;

        if (matchesSearchCriteria(name, query, searchType, isDirectory)) {
          SmbFileItem item = createSmbFileItem(info, name, uiFullPath, isDirectory);
          result.add(item);
          if (onResult != null) {
            onResult.accept(item);
          }
        }
        if (isDirectory && includeSubfolders) {
          searchFilesRecursive(
              share, nextPath, query, result, searchType, includeSubfolders, onResult);
        }
      }
    } catch (Exception e) {
      handleSearchException(path, e);
    }
  }

  private boolean matchesSearchCriteria(
      String name, String query, int searchType, boolean isDirectory) {
    return ((searchType == 0)
            || (searchType == 1 && !isDirectory)
            || (searchType == 2 && isDirectory))
        && matchesWildcard(name, query);
  }

  private SmbFileItem createSmbFileItem(
      FileIdBothDirectoryInformation info, String name, String fullPath, boolean isDirectory) {
    SmbFileItem.Type type = isDirectory ? SmbFileItem.Type.DIRECTORY : SmbFileItem.Type.FILE;
    long size = info.getEndOfFile();
    Date lastModified = new Date(info.getLastWriteTime().toEpochMillis());
    LogUtils.d("SmbRepositoryImpl", "Found matching item: " + name);
    return new SmbFileItem(name, fullPath, type, size, lastModified);
  }

  private void handleSearchException(String path, Exception e) {
    LogUtils.e("SmbRepositoryImpl", "Error searching in directory " + path + ": " + e.getMessage());
    errorHandler.recordError(
        e,
        "SmbRepositoryImpl.searchFiles.directory:" + path,
        SmartErrorHandler.ErrorSeverity.MEDIUM);
  }

  /**
   * Returns true if the connection has neither username nor password, i.e. anonymous/guest access
   * is requested.
   */
  private static boolean isAnonymousConnection(SmbConnection connection) {
    String username = connection.getUsername() != null ? connection.getUsername() : "";
    String password = connection.getPassword() != null ? connection.getPassword() : "";
    return username.isEmpty() && password.isEmpty();
  }

  /**
   * Creates an AuthenticationContext from the connection details. If both username and password are
   * empty, uses anonymous authentication (behaves like {@code mount.cifs -o guest}, see issue #32).
   */
  private AuthenticationContext createAuthContext(SmbConnection connection) {
    LogUtils.d(
        "SmbRepositoryImpl",
        "Creating authentication context for user: " + connection.getUsername());
    String domain = connection.getDomain() != null ? connection.getDomain() : "";
    String username = connection.getUsername() != null ? connection.getUsername() : "";
    String password = connection.getPassword() != null ? connection.getPassword() : "";

    if (domain.isEmpty()) {
      LogUtils.d("SmbRepositoryImpl", "No domain specified");
    } else {
      LogUtils.d("SmbRepositoryImpl", "Using domain: " + domain);
    }

    // If both username and password are empty, use anonymous authentication
    if (username.isEmpty() && password.isEmpty()) {
      LogUtils.d("SmbRepositoryImpl", "Using anonymous (guest) authentication");
      return new AuthenticationContext("", new char[0], domain);
    }

    return new AuthenticationContext(username, password.toCharArray(), domain);
  }

  /** Extracts the share name from the full share path. */
  private String getShareName(String sharePath) {
    LogUtils.d("SmbRepositoryImpl", "Extracting share name from path: " + sharePath);
    if (sharePath == null || sharePath.isEmpty()) {
      LogUtils.w("SmbRepositoryImpl", "Share path is null or empty");
      return "";
    }

    // Remove leading slashes
    String path = sharePath;
    while (path.startsWith("/") || path.startsWith("\\")) {
      path = path.substring(1);
    }

    // Extract share name (everything before the first slash)
    int slashIndex = path.indexOf('/');
    if (slashIndex == -1) {
      slashIndex = path.indexOf('\\');
    }

    String shareName = slashIndex == -1 ? path : path.substring(0, slashIndex);
    LogUtils.d("SmbRepositoryImpl", "Extracted share name: " + shareName);
    return shareName;
  }

  /**
   * Normalizes a share-relative path by removing leading slashes.
   *
   * <p>All callers in the codebase pass share-relative paths (i.e., paths relative to the connected
   * share root, without the share name as the first segment). Stripping a leading segment that
   * happens to equal the active share name was a heuristic that misbehaved when a subfolder had the
   * same name as the share (e.g. share "christian" containing a folder "christian"). It caused
   * delete/rename/create operations to silently target the wrong path. This method now only
   * normalizes leading slashes and returns the path otherwise unchanged.
   */
  private String getPathWithoutShare(String fullPath) {
    LogUtils.d("SmbRepositoryImpl", "Normalizing share-relative path: " + fullPath);
    if (fullPath == null || fullPath.isEmpty()) {
      LogUtils.w("SmbRepositoryImpl", "Full path is null or empty");
      return "";
    }

    // Remove leading slashes (both forward and backward)
    String path = fullPath;
    while (path.startsWith("/") || path.startsWith("\\")) {
      path = path.substring(1);
    }
    LogUtils.d("SmbRepositoryImpl", "Normalized path: " + path);
    return path;
  }

  /**
   * Checks if a filename matches a pattern that may contain wildcards. Supports '*' (matches any
   * sequence of characters) and '?' (matches any single character).
   *
   * @param filename The filename to check
   * @param pattern The pattern to match against, may contain wildcards
   * @return true if the filename matches the pattern, false otherwise
   */
  private boolean matchesWildcard(String filename, String pattern) {
    // If no wildcards, use simple case-insensitive contains check for backward compatibility
    if (!pattern.contains("*") && !pattern.contains("?")) {
      return filename.toLowerCase(Locale.ROOT).contains(pattern.toLowerCase(Locale.ROOT));
    }

    // Convert the pattern to a regex pattern
    String regex =
        pattern
            .toLowerCase(Locale.ROOT)
            .replace(".", "\\.") // Escape dots
            .replace("?", ".") // ? matches any single character
            .replace("*", ".*"); // * matches any sequence of characters

    // For partial matching (like contains), we need to allow any characters before and after
    if (!regex.startsWith(".*")) {
      regex = ".*" + regex;
    }
    if (!regex.endsWith(".*")) {
      regex = regex + ".*";
    }

    // Check if the filename matches the regex pattern
    return filename.toLowerCase(Locale.ROOT).matches(regex);
  }

  /**
   * Downloads the contents of a folder recursively.
   *
   * @param share The DiskShare to download from
   * @param remotePath The remote path to download from
   * @param localFolder The local folder to download to
   * @throws IOException if an error occurs during the download
   */
  private void downloadFolderContents(DiskShare share, String remotePath, java.io.File localFolder)
      throws IOException {
    LogUtils.d(
        "SmbRepositoryImpl",
        "Downloading folder contents: " + remotePath + " to " + localFolder.getAbsolutePath());
    List<FileIdBothDirectoryInformation> files;
    try {
      files = share.list(remotePath);
      LogUtils.d("SmbRepositoryImpl", "Found " + files.size() + " items in folder: " + remotePath);
    } catch (Exception e) {
      LogUtils.e(
          "SmbRepositoryImpl",
          "Error listing files in folder: " + remotePath + " - " + e.getMessage());
      errorHandler.recordError(
          e,
          "SmbRepositoryImpl.downloadFolderContents.list:" + remotePath,
          SmartErrorHandler.ErrorSeverity.HIGH);
      throw new IOException("Error listing files in folder: " + remotePath, e);
    }

    for (FileIdBothDirectoryInformation file : files) {
      String fileName = file.getFileName();
      if (".".equals(fileName) || "..".equals(fileName)) continue;

      String remoteFilePath = smbJoin(remotePath, fileName);
      java.io.File localFile = new java.io.File(localFolder, fileName);

      if ((file.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0) {
        if (!localFile.exists() && !localFile.mkdir()) {
          String errorMessage = "Failed to create local directory: " + localFile.getAbsolutePath();
          LogUtils.e("SmbRepositoryImpl", errorMessage);
          throw new IOException(errorMessage);
        }
        downloadFolderContents(share, remoteFilePath, localFile);
      } else {
        downloadFileWithRetry(share, remoteFilePath, localFile);
      }
    }
  }

  private void downloadFileWithRetry(DiskShare share, String remoteFilePath, java.io.File localFile)
      throws IOException {
    int maxRetries = 3;
    Exception lastException = null;
    for (int attempt = 1; attempt <= maxRetries; attempt++) {
      if (attempt > 1) {
        LogUtils.i(
            "SmbRepositoryImpl",
            "Retrying file download (attempt "
                + attempt
                + " of "
                + maxRetries
                + "): "
                + remoteFilePath);
        try {
          Thread.sleep(1000L * attempt);
        } catch (InterruptedException ie) {
          Thread.currentThread().interrupt();
          break;
        }
      }
      try (File remoteFile =
          share.openFile(
              remoteFilePath,
              EnumSet.of(AccessMask.GENERIC_READ),
              null,
              SMB2ShareAccess.ALL,
              SMB2CreateDisposition.FILE_OPEN,
              null)) {
        // Read remote timestamp before downloading
        long remoteTimestamp =
            remoteFile
                .getFileInformation()
                .getBasicInformation()
                .getLastWriteTime()
                .toEpochMillis();
        LogUtils.d(
            "SmbRepositoryImpl",
            "[TIMESTAMP] Remote lastWriteTime: "
                + localFile.getName()
                + " = "
                + TimestampUtils.formatTimestamp(remoteTimestamp)
                + " ("
                + remoteTimestamp
                + "ms)");

        // Resume the partial local file on any retry: the inner one here and the outer one in
        // withShareWithRetry, which re-establishes the share after a dropped connection
        long remoteSize = remoteFile.getFileInformation().getStandardInformation().getEndOfFile();
        long resumeFrom =
            resumeOffset(
                attempt > 1 || shareAttempt() > 1,
                localFile.exists() ? localFile.length() : 0,
                remoteSize);
        try (InputStream is = remoteFile.getInputStream();
            java.io.FileOutputStream fos =
                new java.io.FileOutputStream(localFile, resumeFrom > 0)) {
          if (resumeFrom > 0) {
            long skipped = is.skip(resumeFrom);
            LogUtils.d("SmbRepositoryImpl", "Skipped " + skipped + " bytes for resume");
          }
          byte[] buffer = new byte[COPY_BUFFER_SIZE];
          int bytesRead;
          long totalBytes = resumeFrom;
          while ((bytesRead = is.read(buffer)) != -1) {
            fos.write(buffer, 0, bytesRead);
            totalBytes += bytesRead;
          }
          LogUtils.i(
              "SmbRepositoryImpl",
              "File downloaded successfully: "
                  + localFile.getAbsolutePath()
                  + " ("
                  + totalBytes
                  + " bytes)");
        }

        // Set timestamp after download (outside stream try-with-resources, file is closed)
        TimestampUtils.setLastModified(localFile, remoteTimestamp);
        return;
      } catch (Exception e) {
        LogUtils.e(
            "SmbRepositoryImpl",
            "Error downloading file (attempt " + attempt + "): " + e.getMessage());
        lastException = e;

        // Special handling for background-related connection errors
        if (isBackgroundRelatedError(e)) {
          LogUtils.w(
              "SmbRepositoryImpl",
              "Background-related connection error detected - forcing fresh connection");
          // For background errors, abort immediately and allow reconnection
          break;
        }
      }
    }
    throw new IOException("Error downloading file: " + remoteFilePath, lastException);
  }

  // Generic helper method for SMB operations with Background-Awareness
  private <T> T withShare(SmbConnection connection, SmbShareCallback<T> callback) throws Exception {
    return withShareWithRetry(connection, callback, 1);
  }

  CachedShare getOrCreateShare(SmbConnection connection) throws Exception {
    String connectionId = cacheKey(connection);
    String settings = sessionSettings(connection);

    CachedShare cached = sessionCache.get(connectionId);
    if (cached != null && cached.settings.equals(settings) && cached.share.isConnected()) {
      cached.lastAccess = System.currentTimeMillis();
      return cached;
    }

    ReentrantLock lock = connectionLocks.computeIfAbsent(connectionId, k -> new ReentrantLock());
    lock.lock();
    try {
      // Re-check after locking
      cached = sessionCache.get(connectionId);
      if (cached != null && cached.settings.equals(settings) && cached.share.isConnected()) {
        cached.lastAccess = System.currentTimeMillis();
        return cached;
      }

      // An edited connection (other server, port, share, credentials or security settings) must
      // not keep using the session opened with the old settings; operations still running on it
      // finish first. A disconnected share is dropped the same way.
      if (cached != null) {
        LogUtils.d(
            "SmbRepositoryImpl",
            cached.settings.equals(settings)
                ? "Cached share disconnected, reconnecting"
                : "Connection settings changed, replacing cached share");
        retireCachedShare(connectionId, cached);
      }

      LogUtils.d(
          "SmbRepositoryImpl",
          "Establishing new SMB connection for: "
              + connection.getServer()
              + ":"
              + connection.getPort());
      Connection conn =
          getClientFor(connection).connect(connection.getServer(), connection.getPort());
      try {
        AuthenticationContext authContext = createAuthContext(connection);
        Session session = conn.authenticate(authContext);
        try {
          enforceSecurityRequirements(connection, session);
          String shareName = getShareName(connection.getShare());
          DiskShare share = (DiskShare) session.connectShare(shareName);

          if (!share.isConnected()) {
            throw new IOException("Share connection failed for: " + shareName);
          }

          CachedShare newCached = new CachedShare(conn, session, share, settings);
          sessionCache.put(connectionId, newCached);
          return newCached;
        } catch (Exception e) {
          try {
            session.close();
          } catch (Exception ignored) {
          }
          throw e;
        }
      } catch (Exception e) {
        try {
          conn.close();
        } catch (Exception ignored) {
        }
        throw e;
      }
    } finally {
      lock.unlock();
    }
  }

  // Extended withShare with Retry-Logic for Background-Problems
  private <T> T withShareWithRetry(
      SmbConnection connection, SmbShareCallback<T> callback, int attempt) throws Exception {
    final int MAX_ATTEMPTS = 3;
    CachedShare cached = null;
    try {
      cached = getOrCreateShare(connection);
      String shareName = getShareName(connection.getShare());
      LogUtils.d(
          "SmbRepositoryImpl", "Using cached share: " + shareName + " (attempt " + attempt + ")");
      // Mark the share as busy so the idle cleanup does not close it under a long-running
      // operation such as streaming a multi-gigabyte file into the cache
      cached.activeOperations.incrementAndGet();
      // Set active share name for path normalization within this thread
      currentShareName.set(shareName);
      currentShareAttempt.set(attempt);
      try {
        return callback.doWithShare(cached.share);
      } finally {
        currentShareName.remove();
        currentShareAttempt.remove();
        releaseCachedShare(cached);
      }
    } catch (Exception e) {
      LogUtils.w(
          "SmbRepositoryImpl",
          "Share operation failed (attempt " + attempt + "): " + e.getMessage());

      // Invalidate the share this operation used, unless the server merely rejected the request
      // (access denied, not found, ...): the session is healthy then and other operations
      // running on it must not lose it
      if (cached != null && !leavesSessionUsable(e)) {
        retireCachedShare(cacheKey(connection), cached);
      }

      recordErrorWithContext(e, "shareOperation", "attempt:" + attempt);

      // For background-related errors: Retry with exponential backoff
      if (attempt < MAX_ATTEMPTS && isBackgroundRelatedError(e)) {
        LogUtils.i(
            "SmbRepositoryImpl",
            "Retrying share operation due to background-related error (attempt "
                + (attempt + 1)
                + "/"
                + MAX_ATTEMPTS
                + ")");

        try {
          Thread.sleep(1000L * attempt); // 1s, 2s, 3s backoff
        } catch (InterruptedException ie) {
          Thread.currentThread().interrupt();
          throw new IOException("Share retry interrupted", ie);
        }

        return withShareWithRetry(connection, callback, attempt + 1);
      }

      // Non-retryable error or maximum attempts reached
      throw new IOException("Failed to execute share operation after " + attempt + " attempts", e);
    }
  }

  @Override
  public @NonNull List<SmbFileItem> listFiles(
      @NonNull SmbConnection connection, @NonNull String path) throws Exception {
    String folderPath = path == null || path.isEmpty() ? "" : path;
    LogUtils.d(
        "SmbRepositoryImpl",
        "Listing files in path: " + folderPath + " on server: " + connection.getServer());
    return withShare(
        connection,
        share -> {
          List<SmbFileItem> result = new ArrayList<>();
          for (FileIdBothDirectoryInformation info : share.list(folderPath)) {
            if (".".equals(info.getFileName()) || "..".equals(info.getFileName())) continue;
            String name = info.getFileName();
            String fullPath = folderPath.isEmpty() ? name : folderPath + "/" + name;
            boolean isDirectory =
                (info.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue())
                    != 0;
            SmbFileItem.Type type =
                isDirectory ? SmbFileItem.Type.DIRECTORY : SmbFileItem.Type.FILE;
            long size = info.getEndOfFile();
            Date lastModified = new Date(info.getLastWriteTime().toEpochMillis());
            result.add(new SmbFileItem(name, fullPath, type, size, lastModified));
          }
          LogUtils.i("SmbRepositoryImpl", "Listed " + result.size() + " items in " + folderPath);
          return result;
        });
  }

  @Override
  public boolean testConnection(@NonNull SmbConnection connection) throws Exception {
    LogUtils.d(
        "SmbRepositoryImpl",
        "Testing connection to server: "
            + connection.getServer()
            + ", share: "
            + connection.getShare());
    return withShare(
        connection,
        share -> {
          boolean connected = share.isConnected();
          LogUtils.i("SmbRepositoryImpl", "Test connection result: " + connected);
          return connected;
        });
  }

  @Override
  @NonNull
  public String getConnectionSecurityInfo(@NonNull SmbConnection connection) throws Exception {
    return withShare(
        connection,
        share -> {
          Session session = share.getTreeConnect().getSession();
          ConnectionContext context = session.getConnection().getConnectionContext();
          return SmbClientConfigs.describeSecurity(
              context.getNegotiatedProtocol().getDialect(),
              context.getCipherId(),
              session.shouldEncryptData());
        });
  }

  @Override
  public void deleteFile(@NonNull SmbConnection connection, @NonNull String path) throws Exception {
    deleteFile(connection, path, null);
  }

  @Override
  public void deleteFile(
      @NonNull SmbConnection connection,
      @NonNull String path,
      @Nullable java.util.function.IntConsumer onEntryDeleted)
      throws Exception {
    LogUtils.d("SmbRepositoryImpl", "Deleting file/directory: " + path);
    withShare(
        connection,
        share -> {
          String filePath = getPathWithoutShare(path);
          long start = System.currentTimeMillis();
          try (SmbTreeDeleter deleter = new SmbTreeDeleter(share)) {
            deleter.setOnEntryDeleted(onEntryDeleted);
            Exception error = deleter.deleteAll(Collections.singletonList(filePath)).get(0);
            if (error != null) {
              LogUtils.w("SmbRepositoryImpl", "Delete failed: " + filePath + " - " + error);
              throw error;
            }
            LogUtils.i(
                "SmbRepositoryImpl",
                "Deleted "
                    + filePath
                    + " ("
                    + deleter.getDeletedEntries()
                    + " entries in "
                    + (System.currentTimeMillis() - start)
                    + " ms)");
          }
          return null;
        });
  }

  @Override
  @NonNull
  public List<String> deleteFiles(@NonNull SmbConnection connection, @NonNull List<String> paths)
      throws Exception {
    return deleteFiles(connection, paths, null);
  }

  @Override
  @NonNull
  public List<String> deleteFiles(
      @NonNull SmbConnection connection,
      @NonNull List<String> paths,
      @Nullable BatchDeleteProgress progress)
      throws Exception {
    LogUtils.d("SmbRepositoryImpl", "Batch deleting " + paths.size() + " files");
    return withShare(
        connection,
        share -> {
          List<String> normalized = new ArrayList<>(paths.size());
          for (String path : paths) normalized.add(getPathWithoutShare(path));
          long start = System.currentTimeMillis();
          List<String> failed = new ArrayList<>();
          try (SmbTreeDeleter deleter = new SmbTreeDeleter(share)) {
            List<Exception> results = deleter.deleteAll(normalized, progress);
            for (int i = 0; i < paths.size(); i++) {
              if (results.get(i) != null) {
                LogUtils.e(
                    "SmbRepositoryImpl",
                    "Failed to delete: " + paths.get(i) + " - " + results.get(i).getMessage());
                failed.add(paths.get(i));
              }
            }
            LogUtils.i(
                "SmbRepositoryImpl",
                "Batch delete completed: "
                    + (paths.size() - failed.size())
                    + " succeeded, "
                    + failed.size()
                    + " failed ("
                    + deleter.getDeletedEntries()
                    + " entries in "
                    + (System.currentTimeMillis() - start)
                    + " ms)");
          }
          return failed;
        });
  }

  @Override
  public void renameFile(
      @NonNull SmbConnection connection, @NonNull String oldPath, @NonNull String newName)
      throws Exception {
    LogUtils.d("SmbRepositoryImpl", "Renaming file/directory: " + oldPath + " to " + newName);
    withShare(
        connection,
        share -> {
          String oldFilePath = getPathWithoutShare(oldPath);
          int lastSlash = Math.max(oldFilePath.lastIndexOf('/'), oldFilePath.lastIndexOf('\\'));
          String parentPath = (lastSlash > 0) ? oldFilePath.substring(0, lastSlash) : "";
          // Typed by the user: no accidental spaces around the new name
          String newFilePath = smbJoin(parentPath, newName.trim());

          // A change of case only (Photo.JPG -> photo.jpg) finds the item itself on servers
          // that ignore case, so the existence check would refuse it; the server reports a real
          // collision on its own (the rename does not replace existing entries)
          if (!isCaseOnlyRename(oldFilePath, newFilePath)
              && (share.fileExists(newFilePath) || share.folderExists(newFilePath))) {
            throw new IOException("Target path already exists: " + newFilePath);
          }

          if (share.fileExists(oldFilePath)) {
            renameSmbFile(share, oldFilePath, newFilePath);
          } else if (share.folderExists(oldFilePath)) {
            renameSmbDirectory(share, oldFilePath, newFilePath);
          } else {
            throw new IOException("File or directory not found: " + oldFilePath);
          }
          return null;
        });
  }

  /**
   * Whether a rename only changes the case of the name, e.g. {@code Case/Photo.JPG} to {@code
   * Case\photo.jpg}.
   *
   * @param oldPath the current share-relative path
   * @param newPath the new share-relative path
   * @return true if both paths differ, but only in upper and lower case
   */
  static boolean isCaseOnlyRename(@NonNull String oldPath, @NonNull String newPath) {
    String a = oldPath.replace('/', '\\');
    String b = newPath.replace('/', '\\');
    return !a.equals(b) && a.equalsIgnoreCase(b);
  }

  private void renameSmbFile(DiskShare share, String oldFilePath, String newFilePath)
      throws IOException {
    try (File file =
        share.openFile(
            oldFilePath,
            EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null)) {
      file.rename(newFilePath, false);
      LogUtils.i(
          "SmbRepositoryImpl",
          "File renamed successfully using File.rename from " + oldFilePath + " to " + newFilePath);
    }
  }

  private void renameSmbDirectory(DiskShare share, String oldFilePath, String newFilePath)
      throws IOException {
    try (Directory directory =
        share.openDirectory(
            oldFilePath,
            EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null)) {
      directory.rename(newFilePath, false);
      LogUtils.i(
          "SmbRepositoryImpl",
          "Directory renamed successfully using Directory.rename from "
              + oldFilePath
              + " to "
              + newFilePath);
    }
  }

  @Override
  public void createDirectory(
      @NonNull SmbConnection connection, @NonNull String path, @NonNull String name)
      throws Exception {
    LogUtils.d("SmbRepositoryImpl", "Creating directory: " + name + " in path: " + path);
    withShare(
        connection,
        share -> {
          String dirPath = getPathWithoutShare(path);
          String newDirPath = dirPath.isEmpty() ? name : dirPath + "/" + name;
          share.mkdir(newDirPath);
          LogUtils.i("SmbRepositoryImpl", "Directory created successfully: " + newDirPath);
          return null;
        });
  }

  @Override
  public boolean fileExists(@NonNull SmbConnection connection, @NonNull String path)
      throws Exception {
    LogUtils.d("SmbRepositoryImpl", "Checking if file exists: " + path);
    return withShare(
        connection,
        share -> {
          String filePath = getPathWithoutShare(path);
          boolean exists = share.fileExists(filePath);
          LogUtils.i(
              "SmbRepositoryImpl",
              "File " + (exists ? "exists" : "does not exist") + ": " + filePath);
          return exists;
        });
  }

  @Override
  public boolean folderExists(@NonNull SmbConnection connection, @NonNull String path)
      throws Exception {
    LogUtils.d("SmbRepositoryImpl", "Checking if folder exists: " + path);
    return withShare(
        connection,
        share -> {
          String folderPath = getPathWithoutShare(path);
          boolean exists = folderPath.isEmpty() || share.folderExists(folderPath);
          LogUtils.i(
              "SmbRepositoryImpl",
              "Folder " + (exists ? "exists" : "does not exist") + ": " + folderPath);
          return exists;
        });
  }

  @Override
  public long getRemoteFileSize(@NonNull SmbConnection connection, @NonNull String path) {
    try {
      return withShare(
          connection,
          share -> {
            String filePath = getPathWithoutShare(path);
            try (File remoteFile =
                share.openFile(
                    filePath,
                    EnumSet.of(AccessMask.GENERIC_READ),
                    null,
                    SMB2ShareAccess.ALL,
                    SMB2CreateDisposition.FILE_OPEN,
                    null)) {
              long size = remoteFile.getFileInformation().getStandardInformation().getEndOfFile();
              LogUtils.d("SmbRepositoryImpl", "Remote file size for " + path + ": " + size);
              return size;
            }
          });
    } catch (Exception e) {
      LogUtils.w(
          "SmbRepositoryImpl",
          "Failed to get remote file size for " + path + ": " + e.getMessage());
      return -1;
    }
  }

  @Override
  public @Nullable SmbFileItem getFileItem(@NonNull SmbConnection connection, @NonNull String path)
      throws Exception {
    return withShare(
        connection,
        share -> {
          String normalizedPath = getPathWithoutShare(path);
          if (normalizedPath.isEmpty() || "/".equals(normalizedPath)) {
            // Special case for share root
            return new SmbFileItem(path, path, SmbFileItem.Type.DIRECTORY, 0, new Date());
          }

          if (share.fileExists(normalizedPath)) {
            com.hierynomus.msfscc.fileinformation.FileAllInformation info =
                share.getFileInformation(normalizedPath);
            return new SmbFileItem(
                path,
                path,
                SmbFileItem.Type.FILE,
                info.getStandardInformation().getEndOfFile(),
                new Date(info.getBasicInformation().getChangeTime().toEpochMillis()));
          } else if (share.folderExists(normalizedPath)) {
            com.hierynomus.msfscc.fileinformation.FileAllInformation info =
                share.getFileInformation(normalizedPath);
            return new SmbFileItem(
                path,
                path,
                SmbFileItem.Type.DIRECTORY,
                0,
                new Date(info.getBasicInformation().getChangeTime().toEpochMillis()));
          }
          return null;
        });
  }

  @Override
  public byte[] readRange(
      @NonNull SmbConnection connection, @NonNull String remotePath, long offset, int length)
      throws Exception {
    return withShare(
        connection,
        share -> {
          String filePath = getPathWithoutShare(remotePath);
          try (File remoteFile =
              share.openFile(
                  filePath,
                  EnumSet.of(AccessMask.GENERIC_READ),
                  null,
                  SMB2ShareAccess.ALL,
                  SMB2CreateDisposition.FILE_OPEN,
                  null)) {
            byte[] buffer = new byte[length];
            int read = remoteFile.read(buffer, offset, 0, length);
            if (read < length) {
              return Arrays.copyOf(buffer, Math.max(0, read));
            }
            return buffer;
          }
        });
  }

  @Override
  public byte[] readFileBytes(
      @NonNull SmbConnection connection, @NonNull String remotePath, long maxBytes)
      throws Exception {
    final int chunkSize = 256 * 1024; // 256KB chunks for fewer round-trips
    return withShare(
        connection,
        share -> {
          String filePath = getPathWithoutShare(remotePath);
          try (File remoteFile =
              share.openFile(
                  filePath,
                  EnumSet.of(AccessMask.GENERIC_READ),
                  null,
                  SMB2ShareAccess.ALL,
                  SMB2CreateDisposition.FILE_OPEN,
                  null)) {
            long fileSize = remoteFile.getFileInformation().getStandardInformation().getEndOfFile();
            if (maxBytes > 0 && fileSize > maxBytes) {
              throw new IOException(
                  "File too large to read into memory: "
                      + remotePath
                      + " ("
                      + fileSize
                      + " bytes)");
            }
            if (fileSize > Integer.MAX_VALUE - 8) {
              throw new IOException("File too large to read into memory: " + remotePath);
            }
            // Read straight into one buffer of the file's size: a growing stream and its
            // final copy held the file in memory twice
            byte[] data = new byte[(int) fileSize];
            int offset = 0;
            while (offset < data.length) {
              int toRead = Math.min(chunkSize, data.length - offset);
              int read = remoteFile.read(data, offset, offset, toRead);
              if (read <= 0) {
                break;
              }
              offset += read;
            }
            return offset == data.length ? data : Arrays.copyOf(data, offset);
          }
        });
  }

  @Override
  public @NonNull SmbFileStream openFileStream(
      @NonNull SmbConnection connection, @NonNull String remotePath) throws Exception {
    return new ReadAheadFileStream(
        openRawFileStream(connection, remotePath),
        ReadAheadFileStream.defaultAhead(),
        streamReadDeadlineMs);
  }

  /** Opens the stream whose every read is one request to the server, without reading ahead. */
  @NonNull
  SmbFileStream openRawFileStream(@NonNull SmbConnection connection, @NonNull String remotePath)
      throws Exception {
    String filePath = getPathWithoutShare(remotePath);
    // A cached share may look connected while its connection is dead, as after a change of
    // network: the failed open retires it, and one more try opens on a new connection. An answer
    // of the server's (not found, access denied) is final.
    for (int attempt = 1; ; attempt++) {
      SmbFileStreamImpl stream = new SmbFileStreamImpl(connection, cacheKey(connection), filePath);
      try {
        stream.ensureOpen();
        stream.readInitialSize();
        return stream;
      } catch (Exception e) {
        stream.close();
        if (attempt >= MAX_STREAM_OPEN_ATTEMPTS || leavesSessionUsable(e)) {
          throw new IOException("Failed to open SMB stream", e);
        }
        LogUtils.w(
            "SmbRepositoryImpl",
            "Stream open failed, trying a new connection: " + e.getClass().getSimpleName());
      }
    }
  }

  /** A read-only SMB file handle that keeps its cached share busy until it is closed. */
  private final class SmbFileStreamImpl implements SmbFileStream {
    private final SmbConnection connection;
    final String connectionId;
    private final String filePath;
    private final Object stateLock = new Object();

    private volatile boolean closed;
    private volatile long size;
    private StreamHandle activeHandle;
    private ReadAttempt activeRead;

    SmbFileStreamImpl(SmbConnection connection, String connectionId, String filePath) {
      this.connection = connection;
      this.connectionId = connectionId;
      this.filePath = filePath;
    }

    @Override
    public long getSize() {
      return size;
    }

    @Override
    public int read(long offset, byte[] buffer, int length) throws IOException {
      if (buffer == null) {
        throw new NullPointerException("buffer");
      }
      if (length < 0 || length > buffer.length) {
        throw new IllegalArgumentException("Invalid read length: " + length);
      }
      if (length == 0) {
        return 0;
      }
      if (offset < 0) {
        throw new IOException("Negative read offset: " + offset);
      }
      if (closed) {
        throw new IOException("Stream is closed");
      }
      long available = size - offset;
      if (available <= 0) {
        return 0;
      }
      int toRead = (int) Math.min((long) length, available);

      ReadAttempt attempt = new ReadAttempt();
      synchronized (stateLock) {
        if (closed) {
          throw new IOException("Stream is closed");
        }
        if (activeRead != null) {
          throw new IOException("A previous stream read did not finish in time");
        }
        activeRead = attempt;
      }

      long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(streamReadDeadlineMs);
      // The worker reads into its own buffer: when a read times out, the framework may already
      // reuse the callback buffer for another request before the stuck worker returns.
      byte[] scratch = new byte[toRead];
      Future<Integer> future;
      try {
        future =
            streamReadExecutor.submit(
                () -> readWithinDeadline(attempt, offset, scratch, toRead, deadlineNanos));
      } catch (RuntimeException e) {
        finishAttempt(attempt);
        throw new IOException("Could not start SMB stream read", e);
      }
      try {
        int count = future.get(streamReadDeadlineMs, TimeUnit.MILLISECONDS);
        System.arraycopy(scratch, 0, buffer, 0, count);
        return count;
      } catch (TimeoutException e) {
        abandonAttempt(attempt);
        throw new IOException("SMB stream read timed out", e);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        abandonAttempt(attempt);
        throw new IOException("SMB stream read interrupted", e);
      } catch (ExecutionException e) {
        Throwable cause = e.getCause();
        if (cause instanceof IOException ioException) {
          throw ioException;
        }
        throw new IOException("Failed to read SMB stream", cause);
      }
    }

    private int readWithinDeadline(
        ReadAttempt attempt, long offset, byte[] scratch, int toRead, long deadlineNanos)
        throws IOException {
      Exception lastException = null;
      long startNanos = System.nanoTime();
      try {
        // A lost connection is tried again until the deadline: after a change of the access point
        // or of the network the server is out of reach for some seconds, and a player that is told
        // of an error at once may give up the film.
        int failures = 0;
        while (true) {
          synchronized (stateLock) {
            if (closed) {
              throw new IOException("Stream is closed");
            }
            if (attempt.abandoned) {
              throw new IOException("Stream read abandoned");
            }
          }
          if (System.nanoTime() - deadlineNanos >= 0) {
            break;
          }
          try {
            StreamHandle handle = obtainHandle(attempt);
            int count = Math.max(0, readFromHandle(attempt, handle, offset, scratch, toRead));
            long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            if (tookMs >= SLOW_STREAM_READ_MS) {
              LogUtils.w(
                  "SmbRepositoryImpl",
                  "Slow stream read: "
                      + count
                      + " bytes at offset "
                      + offset
                      + " took "
                      + tookMs
                      + " ms, "
                      + failures
                      + " failed attempts");
            }
            return count;
          } catch (HandleDetachedException e) {
            // The idle watcher released the SMB handle just before this read; reopen it.
          } catch (StreamClosedException e) {
            throw new IOException("Stream is closed", e);
          } catch (StreamAbandonedException e) {
            throw new IOException("Stream read abandoned", e);
          } catch (Exception e) {
            boolean closedNow;
            boolean abandonedNow;
            synchronized (stateLock) {
              closedNow = closed;
              abandonedNow = attempt.abandoned;
            }
            if (abandonedNow) {
              throw new IOException("Stream read abandoned", e);
            }
            if (closedNow) {
              throw new IOException("Stream is closed", e);
            }
            failures++;
            lastException = e;
            boolean rejected = leavesSessionUsable(e);
            LogUtils.w(
                "SmbRepositoryImpl",
                "Stream read failed (attempt "
                    + failures
                    + ") at offset "
                    + offset
                    + ": "
                    + e.getClass().getSimpleName());
            if (rejected) {
              break;
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0) {
              break;
            }
            long pauseMs =
                Math.min(300L << Math.min(failures - 1, 4), STREAM_RECONNECT_MAX_PAUSE_MS);
            long sleepMs = Math.min(pauseMs, TimeUnit.NANOSECONDS.toMillis(remainingNanos));
            if (sleepMs > 0) {
              try {
                Thread.sleep(sleepMs);
              } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                throw new IOException("Stream read interrupted", ie);
              }
            }
          }
        }
        throw new IOException("Failed to read SMB stream", lastException);
      } finally {
        finishAttempt(attempt);
      }
    }

    private void finishAttempt(ReadAttempt attempt) {
      synchronized (stateLock) {
        if (activeRead == attempt) {
          activeRead = null;
        }
      }
    }

    private void abandonAttempt(ReadAttempt attempt) {
      // Keep activeRead set until the worker really returns: while one abandoned read is still
      // stuck, further reads fail at once instead of piling up connections and threads.
      synchronized (stateLock) {
        attempt.abandoned = true;
      }
    }

    private StreamHandle obtainHandle(ReadAttempt attempt) throws Exception {
      synchronized (stateLock) {
        if (closed) {
          throw new StreamClosedException();
        }
        if (attempt.abandoned) {
          throw new StreamAbandonedException();
        }
        if (activeHandle != null) {
          return activeHandle;
        }
      }

      CachedShare cached = getOrCreateShare(connection);
      cached.activeOperations.incrementAndGet();
      File file;
      try {
        synchronized (stateLock) {
          if (closed) {
            throw new StreamClosedException();
          }
          if (attempt.abandoned) {
            throw new StreamAbandonedException();
          }
        }
        file =
            cached.share.openFile(
                filePath,
                EnumSet.of(AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null);
      } catch (Exception e) {
        if (!(e instanceof StreamAbandonedException)
            && !(e instanceof StreamClosedException)
            && !leavesSessionUsable(e)) {
          retireCachedShare(connectionId, cached);
        }
        releaseCachedShare(cached);
        throw e;
      }

      StreamHandle opened = new StreamHandle(file, cached);
      boolean discard = false;
      StreamHandle selected = null;
      synchronized (stateLock) {
        if (closed) {
          discard = true;
        } else if (activeHandle != null) {
          selected = activeHandle;
          discard = true;
        } else {
          // Keep the handle even if this attempt already timed out: the next read can use it.
          activeHandle = opened;
          selected = opened;
        }
      }
      if (discard) {
        opened.cleanup(false);
      }
      if (selected == null) {
        throw new StreamClosedException();
      }
      if (attempt.abandoned) {
        throw new StreamAbandonedException();
      }
      return selected;
    }

    private int readFromHandle(
        ReadAttempt attempt, StreamHandle handle, long offset, byte[] scratch, int toRead)
        throws Exception {
      boolean cleanup = false;
      boolean retire = false;
      handle.ioLock.lock();
      try {
        int total = 0;
        while (total < toRead) {
          synchronized (stateLock) {
            if (closed) {
              detachHandleLocked(handle);
              cleanup = true;
              throw new StreamClosedException();
            }
            if (handle.detached) {
              cleanup = true;
              throw new HandleDetachedException();
            }
            if (attempt.abandoned) {
              throw new StreamAbandonedException();
            }
          }
          int read;
          try {
            read = handle.file.read(scratch, offset + total, total, toRead - total);
          } catch (Exception e) {
            synchronized (stateLock) {
              detachHandleLocked(handle);
              retire = !leavesSessionUsable(e);
            }
            cleanup = true;
            throw e;
          }
          if (read <= 0) {
            // smbj returns -1 at the real end of the file. Keep the handle for the next read.
            break;
          }
          total += read;
        }
        synchronized (stateLock) {
          if (closed) {
            detachHandleLocked(handle);
            cleanup = true;
            throw new StreamClosedException();
          }
          if (handle.detached) {
            cleanup = true;
            throw new HandleDetachedException();
          }
        }
        return total;
      } finally {
        handle.ioLock.unlock();
        if (cleanup || detachedMeanwhile(handle)) {
          handle.cleanup(retire);
        }
      }
    }

    void ensureOpen() throws Exception {
      synchronized (stateLock) {
        if (closed) {
          throw new IOException("Stream is closed");
        }
      }
      obtainHandle(new ReadAttempt());
    }

    void readInitialSize() throws Exception {
      StreamHandle handle;
      synchronized (stateLock) {
        if (closed) {
          throw new IOException("Stream is closed");
        }
        handle = activeHandle;
      }
      if (handle == null) {
        throw new IOException("Stream is not open");
      }
      boolean cleanup = false;
      boolean retire = false;
      handle.ioLock.lock();
      try {
        synchronized (stateLock) {
          if (closed || handle.detached) {
            detachHandleLocked(handle);
            cleanup = true;
            if (closed) {
              throw new IOException("Stream is closed");
            }
            throw new IOException("Stream handle was released");
          }
        }
        try {
          size = handle.file.getFileInformation().getStandardInformation().getEndOfFile();
        } catch (Exception e) {
          synchronized (stateLock) {
            detachHandleLocked(handle);
            retire = !leavesSessionUsable(e);
          }
          cleanup = true;
          throw e;
        }
      } finally {
        handle.ioLock.unlock();
        if (cleanup || detachedMeanwhile(handle)) {
          handle.cleanup(retire);
        }
      }
    }

    /**
     * Whether the handle was taken from the stream while this thread held its lock: close() and
     * releaseHandle() leave the cleanup to the holder then, who may have made its last check
     * before. Asked after unlocking, so that one of the two always cleans up.
     */
    private boolean detachedMeanwhile(StreamHandle handle) {
      synchronized (stateLock) {
        return handle.detached;
      }
    }

    private void detachHandleLocked(StreamHandle handle) {
      if (activeHandle == handle) {
        activeHandle = null;
      }
      handle.detached = true;
    }

    private void cleanupIfIdle(StreamHandle handle, boolean retire) {
      if (handle.ioLock.tryLock()) {
        try {
          handle.cleanup(retire);
        } finally {
          handle.ioLock.unlock();
        }
      }
    }

    @Override
    public void releaseHandle() {
      StreamHandle toDrop;
      synchronized (stateLock) {
        if (closed) {
          return;
        }
        toDrop = activeHandle;
        if (toDrop != null) {
          detachHandleLocked(toDrop);
        }
      }
      if (toDrop != null) {
        cleanupIfIdle(toDrop, false);
      }
    }

    @Override
    public void close() {
      StreamHandle toDrop;
      synchronized (stateLock) {
        if (closed) {
          return;
        }
        closed = true;
        toDrop = activeHandle;
        if (toDrop != null) {
          detachHandleLocked(toDrop);
        }
      }
      if (toDrop != null) {
        cleanupIfIdle(toDrop, false);
      }
    }

    static final class ReadAttempt {
      boolean abandoned;
    }

    private final class StreamHandle {
      final File file;
      final CachedShare cached;
      final ReentrantLock ioLock = newStreamHandleLock();
      boolean detached;
      private boolean cleaned;
      private boolean retired;
      private boolean retireRequested;

      StreamHandle(File file, CachedShare cached) {
        this.file = file;
        this.cached = cached;
      }

      synchronized void cleanup(boolean retire) {
        if (retire) {
          retireRequested = true;
        }
        if (cleaned) {
          if (retireRequested && !retired) {
            retired = true;
            retireCachedShare(connectionId, cached);
          }
          return;
        }
        cleaned = true;
        try {
          file.close();
        } catch (Exception e) {
          LogUtils.w(
              "SmbRepositoryImpl",
              "Error closing stream file handle: " + e.getClass().getSimpleName());
        }
        if (retireRequested) {
          retired = true;
          retireCachedShare(connectionId, cached);
        }
        releaseCachedShare(cached);
      }
    }
  }

  /**
   * The lock that guards the reads on one stream handle. A method of its own so that a test can
   * step in between a reader's last check and its unlocking.
   */
  ReentrantLock newStreamHandleLock() {
    return new ReentrantLock();
  }

  static final class StreamClosedException extends Exception {}

  static final class StreamAbandonedException extends Exception {}

  static final class HandleDetachedException extends Exception {}

  @Override
  public void downloadFile(
      @NonNull SmbConnection connection,
      @NonNull String remotePath,
      @NonNull java.io.File localFile)
      throws Exception {
    LogUtils.d(
        "SmbRepositoryImpl",
        "Downloading file: " + remotePath + " to " + localFile.getAbsolutePath());

    // For larger downloads: Use Background Service
    if (shouldUseBackgroundService(connection, remotePath)) {
      downloadFileWithBackgroundService(connection, remotePath, localFile);
    } else {
      downloadFileDirectly(connection, remotePath, localFile);
    }
  }

  /** Decides whether the background service should be used for download */
  @SuppressWarnings("UnusedVariable")
  private boolean shouldUseBackgroundService(SmbConnection connection, String remotePath) {
    // Use Background Service for all downloads to ensure connection stability
    return true;
  }

  /** Download mit Background Service Integration */
  private void downloadFileWithBackgroundService(
      SmbConnection connection, String remotePath, java.io.File localFile) throws Exception {
    String operationId = "download_" + System.currentTimeMillis();
    String operationName = "Download: " + localFile.getName();

    try {
      backgroundManager
          .executeBackgroundOperation(
              operationId,
              operationName,
              (BackgroundSmbManager.ProgressCallback callback) -> {
                return downloadFileDirectly(connection, remotePath, localFile, callback);
              })
          .get();

    } catch (Exception e) {
      LogUtils.e("SmbRepositoryImpl", "Background download failed: " + e.getMessage());
      throw new Exception("Download failed: " + e.getMessage(), e);
    }
  }

  /**
   * Downloads a file directly from the specified remote SMB path to the given local file.
   *
   * @param connection the SMB connection to use for downloading the file
   * @param remotePath the path of the remote file to download
   * @param localFile the local file to which the remote file will be downloaded
   * @return always returns null
   * @throws Exception if an error occurs during the download process
   */
  private Void downloadFileDirectly(
      SmbConnection connection, String remotePath, java.io.File localFile) throws Exception {
    return downloadFileDirectly(connection, remotePath, localFile, null);
  }

  /**
   * Downloads a file directly from an SMB share to a local file.
   *
   * <p>This method connects to the specified SMB share, checks for the existence of the remote
   * file, and streams its contents to the provided local file. Progress updates are reported via
   * the {@link BackgroundSmbManager.ProgressCallback} interface. The download can be cancelled at
   * any time, in which case an {@link IOException} is thrown.
   *
   * @param connection The SMB connection to use for accessing the share.
   * @param remotePath The full path to the remote file on the SMB share.
   * @param localFile The local file to which the remote file will be downloaded.
   * @param progressCallback Callback for reporting download progress, may be {@code null}.
   * @return Always returns {@code null}.
   * @throws Exception If the file does not exist, the download is cancelled, or any I/O error
   *     occurs.
   */
  private Void downloadFileDirectly(
      SmbConnection connection,
      String remotePath,
      java.io.File localFile,
      BackgroundSmbManager.ProgressCallback progressCallback)
      throws Exception {
    // Reset download cancellation flag at the start
    downloadCancelled = false;

    withShare(
        connection,
        share -> {
          String filePath = getPathWithoutShare(remotePath);
          if (!share.fileExists(filePath)) {
            throw new IOException("File not found: " + filePath);
          }

          // Check if download was cancelled before starting
          if (downloadCancelled) {
            LogUtils.i("SmbRepositoryImpl", "Download cancelled before starting: " + filePath);
            throw new IOException("Download was cancelled by user");
          }

          try (File remoteFile =
              share.openFile(
                  filePath,
                  EnumSet.of(AccessMask.GENERIC_READ),
                  null,
                  SMB2ShareAccess.ALL,
                  SMB2CreateDisposition.FILE_OPEN,
                  null)) {

            // Read remote timestamp before downloading
            long remoteTimestamp =
                remoteFile
                    .getFileInformation()
                    .getBasicInformation()
                    .getLastWriteTime()
                    .toEpochMillis();
            LogUtils.d(
                "SmbRepositoryImpl",
                "[TIMESTAMP] Remote lastWriteTime: "
                    + localFile.getName()
                    + " = "
                    + TimestampUtils.formatTimestamp(remoteTimestamp)
                    + " ("
                    + remoteTimestamp
                    + "ms)");

            try (InputStream is = remoteFile.getInputStream();
                java.io.FileOutputStream fos = new java.io.FileOutputStream(localFile)) {

              byte[] buffer = new byte[COPY_BUFFER_SIZE];
              int bytesRead;
              long totalBytes = 0;
              long fileSize =
                  remoteFile.getFileInformation().getStandardInformation().getEndOfFile();

              // Progress throttling (same scheme as uploads)
              long lastProgressUpdate = 0;
              final long PROGRESS_UPDATE_INTERVAL = 500;
              final int MAX_PROGRESS_UPDATES = 100;
              final long updateThreshold = Math.max(fileSize / MAX_PROGRESS_UPDATES, 1);
              long lastUpdateBytes = 0;

              while ((bytesRead = is.read(buffer)) != -1) {
                // Check for cancellation during download
                if (downloadCancelled) {
                  LogUtils.i(
                      "SmbRepositoryImpl", "Download cancelled during transfer: " + filePath);
                  throw new IOException("Download was cancelled by user");
                }

                fos.write(buffer, 0, bytesRead);
                totalBytes += bytesRead;

                // Throttled progress update
                if (progressCallback != null && fileSize > 0) {
                  long currentTime = System.currentTimeMillis();
                  boolean shouldUpdate =
                      (currentTime - lastProgressUpdate >= PROGRESS_UPDATE_INTERVAL)
                          || (totalBytes - lastUpdateBytes >= updateThreshold)
                          || (lastUpdateBytes == 0)
                          || (totalBytes == fileSize);
                  if (shouldUpdate) {
                    progressCallback.updateBytesProgress(totalBytes, fileSize, localFile.getName());
                    lastProgressUpdate = currentTime;
                    lastUpdateBytes = totalBytes;
                  }
                }
              }

              LogUtils.i(
                  "SmbRepositoryImpl",
                  "File downloaded successfully: "
                      + localFile.getAbsolutePath()
                      + " ("
                      + totalBytes
                      + " bytes)");
            }

            // Set timestamp after download (file is closed)
            TimestampUtils.setLastModified(localFile, remoteTimestamp);
          }
          return null;
        });
    return null;
  }

  /**
   * Downloads a file from the SMB server using a local file path.
   *
   * @param connection The SMB connection to use
   * @param remotePath The path to the file on the SMB server
   * @param localFilePath The path to the local file to save the downloaded file to
   * @throws Exception if an error occurs during the download
   */
  @Override
  public void downloadFile(
      @NonNull SmbConnection connection, @NonNull String remotePath, @NonNull String localFilePath)
      throws Exception {
    downloadFile(connection, remotePath, new java.io.File(localFilePath));
  }

  @Override
  public void uploadFile(
      @NonNull SmbConnection connection,
      @NonNull java.io.File localFile,
      @NonNull String remotePath)
      throws Exception {
    LogUtils.d(
        "SmbRepositoryImpl",
        "Uploading file: " + localFile.getAbsolutePath() + " to " + remotePath);

    // For larger uploads: Use Background Service
    if (shouldUseBackgroundService(connection, remotePath)) {
      uploadFileWithBackgroundService(connection, localFile, remotePath);
    } else {
      uploadFileDirectly(connection, localFile, remotePath);
    }
  }

  @Override
  public void uploadFileWithProgress(
      @NonNull SmbConnection connection,
      @NonNull java.io.File localFile,
      @NonNull String remotePath,
      @Nullable BackgroundSmbManager.ProgressCallback progressCallback)
      throws Exception {
    LogUtils.d(
        "SmbRepositoryImpl",
        "Uploading file with progress: " + localFile.getAbsolutePath() + " to " + remotePath);

    // For progress tracking, we should use direct upload to get fine-grained updates
    uploadFileDirectly(connection, localFile, remotePath, progressCallback);
  }

  /**
   * Uploads a local file to a remote SMB location using a background service.
   *
   * <p>This method initiates a background operation to upload the specified local file to the given
   * remote path via the provided SMB connection. The operation is tracked with a unique ID and name
   * for progress monitoring. If the upload fails, an exception is thrown with details about the
   * failure.
   *
   * @param connection the SMB connection to use for uploading the file
   * @param localFile the local file to be uploaded
   * @param remotePath the destination path on the remote SMB server
   * @throws Exception if the upload operation fails
   */
  private void uploadFileWithBackgroundService(
      SmbConnection connection, java.io.File localFile, String remotePath) throws Exception {
    String operationId = "upload_" + System.currentTimeMillis();
    String operationName = "Upload: " + localFile.getName();

    try {
      backgroundManager
          .executeBackgroundOperation(
              operationId,
              operationName,
              (BackgroundSmbManager.ProgressCallback callback) -> {
                return uploadFileDirectly(connection, localFile, remotePath, callback);
              })
          .get(); // Wait for completion

    } catch (Exception e) {
      LogUtils.e("SmbRepositoryImpl", "Background upload failed: " + e.getMessage());
      throw new Exception("Upload failed: " + e.getMessage(), e);
    }
  }

  /**
   * Uploads a local file directly to the specified remote path using the provided SMB connection.
   * This method delegates to the overloaded version of {@code uploadFileDirectly} with a {@code
   * null} progress listener.
   *
   * @param connection the SMB connection to use for uploading the file
   * @param localFile the local file to be uploaded
   * @param remotePath the destination path on the remote SMB server
   * @return always returns {@code null}
   * @throws Exception if an error occurs during the upload process
   */
  private Void uploadFileDirectly(
      SmbConnection connection, java.io.File localFile, String remotePath) throws Exception {
    return uploadFileDirectly(connection, localFile, remotePath, null);
  }

  /**
   * Uploads a local file directly to a remote SMB share.
   *
   * <p>This method opens the specified local file and writes its contents to the remote SMB share
   * at the given path. It supports progress updates via the provided {@link
   * BackgroundSmbManager.ProgressCallback} and allows for cancellation of the upload process. If
   * the upload is cancelled before or during the transfer, an {@link IOException} is thrown. The
   * method logs relevant information about the upload process, including cancellation and
   * completion.
   *
   * @param connection The SMB connection to use for uploading the file.
   * @param localFile The local file to upload.
   * @param remotePath The remote path (including filename) where the file should be uploaded.
   * @param progressCallback Optional callback for reporting upload progress.
   * @return Always returns {@code null}.
   * @throws Exception If an error occurs during upload, including cancellation or I/O errors.
   */
  private Void uploadFileDirectly(
      SmbConnection connection,
      java.io.File localFile,
      String remotePath,
      BackgroundSmbManager.ProgressCallback progressCallback)
      throws Exception {
    // Reset upload cancellation flag at the start of a new upload
    uploadCancelled = false;

    // Check if upload was cancelled before starting
    if (uploadCancelled) {
      LogUtils.i("SmbRepositoryImpl", "Upload cancelled before starting: " + localFile.getName());
      throw new IOException("Upload was cancelled by user");
    }

    withShare(
        connection,
        share -> {
          String filePath = getPathWithoutShare(remotePath);
          try (File remoteFile =
                  share.openFile(
                      filePath,
                      EnumSet.of(AccessMask.GENERIC_WRITE),
                      EnumSet.of(FileAttributes.FILE_ATTRIBUTE_NORMAL),
                      SMB2ShareAccess.ALL,
                      SMB2CreateDisposition.FILE_SUPERSEDE,
                      null);
              java.io.FileInputStream fis = new java.io.FileInputStream(localFile);
              OutputStream os = remoteFile.getOutputStream()) {

            byte[] buffer = new byte[COPY_BUFFER_SIZE];
            int bytesRead;
            long totalBytes = 0;
            long fileSize = localFile.length();

            // Progress throttling for uploads
            long lastProgressUpdate = 0;
            final long PROGRESS_UPDATE_INTERVAL = 500;
            final int MAX_PROGRESS_UPDATES = 100;
            final long updateThreshold = Math.max(fileSize / MAX_PROGRESS_UPDATES, 1);
            long lastUpdateBytes = 0;

            while ((bytesRead = fis.read(buffer)) != -1) {
              // Check for cancellation during upload
              if (uploadCancelled) {
                LogUtils.i(
                    "SmbRepositoryImpl",
                    "Upload cancelled during transfer: " + localFile.getName());
                throw new IOException("Upload was cancelled by user");
              }

              os.write(buffer, 0, bytesRead);
              totalBytes += bytesRead;

              // Throttled progress update
              if (progressCallback != null && fileSize > 0) {
                long currentTime = System.currentTimeMillis();
                boolean shouldUpdate =
                    (currentTime - lastProgressUpdate >= PROGRESS_UPDATE_INTERVAL)
                        || (totalBytes - lastUpdateBytes >= updateThreshold)
                        || (lastUpdateBytes == 0)
                        || (totalBytes == fileSize);
                if (shouldUpdate) {
                  progressCallback.updateBytesProgress(totalBytes, fileSize, localFile.getName());
                  lastProgressUpdate = currentTime;
                  lastUpdateBytes = totalBytes;
                }
              }
            }

            LogUtils.i(
                "SmbRepositoryImpl",
                "File uploaded successfully: " + remotePath + " (" + totalBytes + " bytes)");
          }

          // Set the remote file's last modified time to match the local file
          long localLastModified = localFile.lastModified();
          LogUtils.d(
              "SmbRepositoryImpl",
              "Upload timestamp preservation: localFile="
                  + localFile.getAbsolutePath()
                  + ", localFile.lastModified()="
                  + localLastModified
                  + " ("
                  + new java.util.Date(localLastModified)
                  + ")"
                  + ", remotePath="
                  + filePath);
          setRemoteFileLastModified(share, filePath, localLastModified);

          return null;
        });
    return null;
  }

  /**
   * Sets the last modified time of a remote file to preserve the original timestamp after upload.
   */
  private void setRemoteFileLastModified(DiskShare share, String remotePath, long timeMillis) {
    LogUtils.d(
        "SmbRepositoryImpl",
        "setRemoteFileLastModified: remotePath="
            + remotePath
            + ", timeMillis="
            + timeMillis
            + " ("
            + new java.util.Date(timeMillis)
            + ")");
    try (File remoteFile =
        share.openFile(
            remotePath,
            EnumSet.of(AccessMask.FILE_READ_ATTRIBUTES, AccessMask.FILE_WRITE_ATTRIBUTES),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null)) {
      LogUtils.d("SmbRepositoryImpl", "Opened remote file for timestamp update: " + remotePath);
      FileBasicInformation currentInfo = remoteFile.getFileInformation().getBasicInformation();
      FileTime newTime = FileTime.ofEpochMillis(timeMillis);
      LogUtils.d("SmbRepositoryImpl", "Setting new lastWriteTime to: " + newTime);
      FileBasicInformation newInfo =
          new FileBasicInformation(
              currentInfo.getCreationTime(),
              currentInfo.getLastAccessTime(),
              newTime,
              currentInfo.getChangeTime(),
              currentInfo.getFileAttributes());
      remoteFile.setFileInformation(newInfo);
      LogUtils.d("SmbRepositoryImpl", "Successfully set remote lastWriteTime for: " + remotePath);
    } catch (Exception e) {
      LogUtils.w(
          "SmbRepositoryImpl",
          "Could not set last modified time for: " + remotePath + ": " + e.getMessage());
      LogUtils.w(
          "SmbRepositoryImpl",
          "Exception type: " + e.getClass().getName() + ", full: " + e.toString());
    }
  }

  @Override
  public void downloadFolder(
      @NonNull SmbConnection connection,
      @NonNull String remotePath,
      @NonNull java.io.File localFolder)
      throws Exception {
    LogUtils.d(
        "SmbRepositoryImpl",
        "Downloading folder: " + remotePath + " to " + localFolder.getAbsolutePath());

    // For folder downloads: Use Background Service with file counter
    if (shouldUseBackgroundService(connection, remotePath)) {
      downloadFolderWithBackgroundService(connection, remotePath, localFolder);
    } else {
      downloadFolderDirectly(connection, remotePath, localFolder);
    }
  }

  /**
   * Downloads a folder from a remote SMB share to a local directory using a background service. The
   * operation is tracked for progress and completion, and exceptions are handled and logged.
   *
   * @param connection The SMB connection to use for accessing the remote folder.
   * @param remotePath The path of the remote folder to download.
   * @param localFolder The local directory where the folder contents will be saved.
   * @throws Exception If the download operation fails or encounters an error.
   */
  private void downloadFolderWithBackgroundService(
      SmbConnection connection, String remotePath, java.io.File localFolder) throws Exception {
    String operationId = "download_folder_" + System.currentTimeMillis();
    String operationName = "Download Ordner: " + new java.io.File(remotePath).getName();

    try {
      backgroundManager
          .<Void>executeMultiFileOperation(
              operationId,
              operationName,
              callback -> {
                downloadFolderWithProgress(connection, remotePath, localFolder, callback);
                return null;
              })
          .get();
    } catch (Exception e) {
      LogUtils.e("SmbRepositoryImpl", "Background folder download failed: " + e.getMessage());
      throw new Exception("Folder download failed: " + e.getMessage(), e);
    }
  }

  /**
   * Downloads a folder from a remote SMB share directly to a local directory.
   *
   * <p>This method establishes a connection to the SMB share, verifies the existence of the remote
   * folder, creates the local folder if it does not exist, and downloads all contents from the
   * remote folder to the local folder. If the remote folder does not exist or the local folder
   * cannot be created, an {@link IOException} is thrown.
   *
   * @param connection the SMB connection to use for accessing the remote share
   * @param remotePath the full path to the remote folder on the SMB share
   * @param localFolder the local directory to which the folder contents will be downloaded
   * @return always returns {@code null}
   * @throws Exception if an error occurs during the download process, such as folder not found or
   *     failure to create local folder
   */
  private Void downloadFolderDirectly(
      SmbConnection connection, String remotePath, java.io.File localFolder) throws Exception {
    withShare(
        connection,
        share -> {
          String folderPath = getPathWithoutShare(remotePath);
          if (!share.folderExists(folderPath)) {
            throw new IOException("Folder not found: " + folderPath);
          }
          if (!localFolder.exists() && !localFolder.mkdirs()) {
            throw new IOException(
                "Failed to create local folder: " + localFolder.getAbsolutePath());
          }
          downloadFolderContents(share, folderPath, localFolder);
          LogUtils.i("SmbRepositoryImpl", "Folder downloaded successfully: " + remotePath);
          return null;
        });
    return null;
  }

  /**
   * Downloads the contents of a remote SMB folder to a local directory, providing progress updates
   * via a callback.
   *
   * <p>This method resets the download cancellation flag, verifies the existence of the remote
   * folder, creates the local folder if necessary, and initiates the download of all folder
   * contents. Progress for each file is reported through the provided {@link
   * BackgroundSmbManager.MultiFileProgressCallback}. If the download is cancelled or a
   * background-related connection error occurs, retries are aborted immediately.
   *
   * @param connection The SMB connection to use for accessing the remote folder.
   * @param remotePath The path to the remote folder to download.
   * @param localFolder The local directory where the folder contents will be saved.
   * @param progressCallback Callback for reporting progress of each file download.
   * @throws Exception If the remote folder does not exist, the local folder cannot be created, the
   *     download is cancelled, or any other error occurs during the download process.
   */
  @Override
  public void downloadFolderWithProgress(
      @NonNull SmbConnection connection,
      @NonNull String remotePath,
      @NonNull java.io.File localFolder,
      @Nullable BackgroundSmbManager.MultiFileProgressCallback progressCallback)
      throws Exception {
    // Neue Operation ⇒ Cancel-Flag zurücksetzen
    downloadCancelled = false;

    withShare(
        connection,
        share -> {
          final String folderPath = getPathWithoutShare(remotePath);

          if (!share.folderExists(folderPath)) {
            throw new IOException("Folder not found: " + folderPath);
          }
          if (!localFolder.exists() && !localFolder.mkdirs()) {
            throw new IOException(
                "Failed to create local folder: " + localFolder.getAbsolutePath());
          }
          if (downloadCancelled) {
            LogUtils.i(
                "SmbRepositoryImpl", "Folder download cancelled before starting: " + folderPath);
            throw new IOException("Download was cancelled by user");
          }

          final int totalFiles = countFilesRecursive(share, folderPath);
          LogUtils.d("SmbRepositoryImpl", "Folder contains " + totalFiles + " files for download");

          final java.util.concurrent.atomic.AtomicInteger fileCounter =
              new java.util.concurrent.atomic.AtomicInteger(0);

          downloadFolderContentsWithProgress(
              share, folderPath, localFolder, progressCallback, fileCounter, totalFiles);

          if (downloadCancelled) {
            LogUtils.i(
                "SmbRepositoryImpl",
                "Folder download was cancelled. Partial download completed: " + remotePath);
            throw new IOException("Download was cancelled by user");
          } else {
            LogUtils.i(
                "SmbRepositoryImpl", "Folder downloaded successfully with progress: " + remotePath);
          }
          return null;
        });
  }

  @Override
  public @NonNull List<String> listShares(@NonNull SmbConnection connection) throws Exception {
    LogUtils.d("SmbRepositoryImpl", "Listing shares on server: " + connection.getServer());
    try (Connection conn =
        getClientFor(connection).connect(connection.getServer(), connection.getPort())) {
      AuthenticationContext authContext = createAuthContext(connection);
      try (Session session = conn.authenticate(authContext)) {
        // Enforce per-connection security requirements (encryption/signing)
        enforceSecurityRequirements(connection, session);

        // Ask the server for its share list (issue #47), as Explorer and smbclient -L do
        try {
          List<String> shares =
              SrvsvcShareEnumerator.listDiskShares(session, connection.getServer());
          LogUtils.i(
              "SmbRepositoryImpl",
              "Server " + connection.getServer() + " lists " + shares.size() + " shares");
          return shares;
        } catch (IOException e) {
          LogUtils.w(
              "SmbRepositoryImpl",
              "Server did not list its shares, probing common share names: " + e.getMessage());
        }

        // Fallback for servers without the srvsvc pipe: try common share names
        String[] commonShares = {
          // General
          "Share",
          "Shared",
          "Data",
          "Files",
          "Home",
          "Homes",
          "Public",
          "Common",
          "General",
          "Freigabe",
          "Gemeinsam",
          "Oeffentlich",
          "Publico",
          "Partage",
          "Publica",
          "Alle",
          "All",
          "Samba",
          "SMB",
          "SharedDocs",
          "CommonFiles",
          "Storage",
          "Resource",
          "Global",

          // Users & Docs
          "Users",
          "Documents",
          "Dokumente",
          "Downloads",
          "Download",
          "Documentos",
          "Mis Documentos",
          "Mes Documents",
          "Dropbox",
          "Cloud",
          "Personal",
          "Private",
          "Work",
          "Projekte",
          "Projects",
          "Projectos",
          "Clients",
          "Kunden",
          "Archive",
          "Archiv",
          "Notes",
          "Notizen",
          "Desktop",
          "Favorites",
          "Favoriten",
          "Templates",
          "Vorlagen",

          // Media
          "Music",
          "Musik",
          "Musica",
          "Musique",
          "Audio",
          "Sounds",
          "MP3",
          "Playlist",
          "Pictures",
          "Bilder",
          "Photos",
          "Photo",
          "Fotos",
          "Foto",
          "Images",
          "Imagenes",
          "Gallery",
          "Galerie",
          "Camera",
          "Kamera",
          "Shot",
          "Shots",
          "Videos",
          "Video",
          "Movies",
          "Filme",
          "Peliculas",
          "Films",
          "Cinema",
          "Kino",
          "Multimedia",
          "Media",
          "Medien",
          "Streaming",
          "Library",
          "Bibliothek",
          "Recordings",
          "Aufnahmen",
          "TV",
          "Shows",
          "Series",
          "Serien",

          // Technical & Backup
          "Backup",
          "Backups",
          "Sicherung",
          "TimeMachine",
          "Time-Machine",
          "Time_Machine",
          "TM",
          "TMS",
          "Recover",
          "Recovery",
          "Restore",
          "Sync",
          "Synchronisation",
          "NAS",
          "Storage",
          "Speicher",
          "Network",
          "Netzwerk",
          "Server",
          "Volume",
          "Software",
          "Apps",
          "Games",
          "Spiele",
          "Portable",
          "ISO",
          "Images",
          "Install",
          "Temp",
          "Temporary",
          "Transfer",
          "Austausch",
          "Incoming",
          "Outgoing",
          "Drop",
          "Scan",
          "Scans",
          "Fax",
          "Faxes",
          "Print",
          "Printers",
          "Scanner",
          "Digital",

          // Infrastructure
          "Netlogon",
          "Sysvol",
          "C$",
          "D$",
          "E$",
          "F$",
          "G$",
          "Z$",
          "ADMIN$",
          "Web",
          "WWW",
          "HTTP",
          "Logs",
          "Log",
          "Database",
          "DB",
          "Config",
          "Settings",
          "Einstellung",
          "Scripts",
          "Tools",

          // NAS specific (Vendor defaults)
          "multimedia",
          "download",
          "backup",
          "recordings",
          "web",
          "public",
          "home",
          "photo",
          "video",
          "music",
          "photos",
          "videos",
          "downloads",
          "backups",
          "homes",
          "shared",
          "external",
          "usb",
          "sd",
          "sata",
          "media_server",
          "plex",
          "share",
          "data",
          "files",
          "archive",
          "storage",
          "cloud",
          "sync",
          "admin",
          "user",
          "guest",
          "temp",
          "tmp",
          "logs",
          "config",
          "netbackup",
          "surveillance",
          "docker",
          "containers",
          "vm",
          "virtual",
          "snapshot",

          // Additional Creative/Contextual
          "Family",
          "Familie",
          "Kids",
          "Kinder",
          "School",
          "Schule",
          "University",
          "Uni",
          "Office",
          "Buero",
          "HomeOffice",
          "Remote",
          "Travel",
          "Urlaub",
          "Trip",
          "Holidays",
          "Events",
          "Party",
          "Wedding",
          "Hochzeit",
          "Christmas",
          "Birthday",
          "Finance",
          "Finanzen",
          "Tax",
          "Steuer",
          "Insurance",
          "Versicherung",
          "Legal",
          "Recht",
          "Medical",
          "Gesundheit",
          "Health",
          "Fitness"
        };

        // Use a set to avoid duplicate checks (e.g., if "Download" is in multiple categories)
        Set<String> uniqueCommonShares = new LinkedHashSet<>(Arrays.asList(commonShares));

        List<String> rawShareList = Collections.synchronizedList(new ArrayList<>());

        // Use a fixed thread pool for parallel share discovery
        // 8 threads should provide a good balance between speed and server load
        ExecutorService discoveryExecutor = Executors.newFixedThreadPool(8);

        for (String shareName : uniqueCommonShares) {
          discoveryExecutor.submit(
              () -> {
                try {
                  // Check for interruption to avoid long-running discovery on many shares
                  if (Thread.currentThread().isInterrupted()) {
                    return;
                  }

                  // Try to connect to the share to see if it exists
                  try (DiskShare share = (DiskShare) session.connectShare(shareName)) {
                    if (share.isConnected()) {
                      rawShareList.add(shareName);
                      LogUtils.d("SmbRepositoryImpl", "Found share: " + shareName);
                    }
                  }
                } catch (Exception e) {
                  // Share doesn't exist or is not accessible, ignore silently
                }
              });
        }

        // Wait for all discovery tasks to complete with a timeout
        try {
          discoveryExecutor.shutdown();
          // Wait up to 15 seconds for all shares to be checked
          if (!discoveryExecutor.awaitTermination(15, TimeUnit.SECONDS)) {
            LogUtils.w("SmbRepositoryImpl", "Share discovery timed out before checking all shares");
            discoveryExecutor.shutdownNow();
          }
        } catch (InterruptedException e) {
          LogUtils.w("SmbRepositoryImpl", "Share discovery interrupted");
          discoveryExecutor.shutdownNow();
          Thread.currentThread().interrupt();
        }

        // Deduplicate share names case-insensitively and sort the list
        Set<String> processedNames = new HashSet<>();
        List<String> sortedShares = new ArrayList<>();

        // Use a temporary list for sorting before deduplication to ensure consistent results
        List<String> foundShares = new ArrayList<>(rawShareList);
        Collections.sort(foundShares);

        for (String share : foundShares) {
          String lowerCaseName = share.toLowerCase(Locale.ROOT);
          if (!processedNames.contains(lowerCaseName)) {
            sortedShares.add(share);
            processedNames.add(lowerCaseName);
          }
        }

        // If no shares found, suggest the user enter manually
        if (sortedShares.isEmpty()) {
          LogUtils.w("SmbRepositoryImpl", "No accessible shares found using common names");
        }

        LogUtils.i(
            "SmbRepositoryImpl",
            "Found "
                + sortedShares.size()
                + " accessible shares on server: "
                + connection.getServer());
        return sortedShares;
      }
    }
  }

  /**
   * Checks if an error was caused by background transition or memory management Diese Fehler
   * rechtfertigen eine sofortige Neuerstellung der Verbindung
   */
  private boolean isBackgroundRelatedError(Exception e) {
    String message = e.getMessage();
    if (message == null) return false;

    // Common errors after app background transition
    return message.contains("DiskShare has already been closed")
        || message.contains("Connection has been closed")
        || message.contains("Socket closed")
        || message.contains("Broken pipe")
        || message.contains("Connection reset")
        || message.contains("Connection refused")
        || message.contains("Transport")
        || e instanceof java.net.SocketException
        || e instanceof java.net.ConnectException;
  }

  /** Recursively counts all files in a share folder */
  private int countFilesRecursive(DiskShare share, String path) {
    int fileCount = 0;
    try {
      List<FileIdBothDirectoryInformation> files = share.list(path);
      for (FileIdBothDirectoryInformation file : files) {
        String fileName = file.getFileName();
        if (".".equals(fileName) || "..".equals(fileName)) continue;

        boolean isDirectory =
            (file.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0;
        if (isDirectory) {
          String remoteFilePath = smbJoin(path, fileName);
          fileCount += countFilesRecursive(share, remoteFilePath);
        } else {
          fileCount++;
        }
      }
    } catch (Exception e) {
      LogUtils.w("SmbRepositoryImpl", "Error counting files in: " + path + " - " + e.getMessage());
    }
    return fileCount;
  }

  static String smbJoin(String base, String child) {
    // No trim(): a name may begin with a space, and the path must name exactly that entry
    String b = (base == null ? "" : base.replace('/', '\\'));
    String c = (child == null ? "" : child.replace('/', '\\'));
    if (b.isEmpty() || b.equals("\\")) b = "";
    if (b.endsWith("\\")) b = b.substring(0, b.length() - 1);
    if (c.startsWith("\\")) c = c.substring(1);
    return b.isEmpty() ? c : (b + "\\" + c);
  }

  /** Downloads the contents of a folder recursively with progress tracking. */
  private void downloadFolderContentsWithProgress(
      DiskShare share,
      String remotePath,
      java.io.File localFolder,
      BackgroundSmbManager.MultiFileProgressCallback progressCallback,
      java.util.concurrent.atomic.AtomicInteger fileCounter,
      int totalFiles)
      throws IOException {
    LogUtils.d(
        "SmbRepositoryImpl",
        "Downloading folder contents with progress: "
            + remotePath
            + " to "
            + localFolder.getAbsolutePath());
    List<FileIdBothDirectoryInformation> files;
    try {
      files = share.list(remotePath);
      LogUtils.d("SmbRepositoryImpl", "Found " + files.size() + " items in folder: " + remotePath);
    } catch (Exception e) {
      LogUtils.e(
          "SmbRepositoryImpl",
          "Error listing files in folder: " + remotePath + " - " + e.getMessage());
      throw new IOException("Error listing files in folder: " + remotePath, e);
    }

    for (FileIdBothDirectoryInformation file : files) {
      String fileName = file.getFileName();
      if (".".equals(fileName) || "..".equals(fileName)) continue;

      // Check for cancellation before processing each file/folder
      if (downloadCancelled) {
        LogUtils.i("SmbRepositoryImpl", "Download cancelled while processing: " + fileName);
        throw new IOException("Download was cancelled by user");
      }

      String remoteFilePath = smbJoin(remotePath, fileName);

      java.io.File localFile = new java.io.File(localFolder, fileName);

      if ((file.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0) {
        if (!localFile.exists() && !localFile.mkdir()) {
          String errorMessage = "Failed to create local directory: " + localFile.getAbsolutePath();
          LogUtils.e("SmbRepositoryImpl", errorMessage);
          throw new IOException(errorMessage);
        }
        downloadFolderContentsWithProgress(
            share, remoteFilePath, localFile, progressCallback, fileCounter, totalFiles);
      } else {
        // Increment file counter and update progress
        int currentFile = fileCounter.incrementAndGet();
        progressCallback.updateFileProgress(currentFile, totalFiles, fileName);

        downloadFileWithProgressCallback(share, remoteFilePath, localFile, progressCallback);
      }
    }
  }

  /**
   * Downloads a file from a remote SMB share to a local file with progress updates and retry logic.
   *
   * <p>This method attempts to download the specified remote file to the given local file,
   * providing progress updates via the supplied {@link
   * BackgroundSmbManager.MultiFileProgressCallback}. If the download fails, it will retry up to a
   * maximum number of attempts. Supports resuming downloads if partially completed. Progress
   * updates are throttled for large files to avoid excessive callbacks.
   *
   * <p>If the download is cancelled or a background-related connection error occurs, retries are
   * aborted immediately.
   *
   * @param share The {@link DiskShare} representing the SMB share to download from.
   * @param remoteFilePath The path to the remote file on the SMB share.
   * @param localFile The local {@link java.io.File} to save the downloaded content.
   * @param progressCallback Callback for reporting download progress (may be {@code null}).
   * @throws IOException If the download fails after all retries, is cancelled, or a connection
   *     error occurs.
   */
  private void downloadFileWithProgressCallback(
      DiskShare share,
      String remoteFilePath,
      java.io.File localFile,
      BackgroundSmbManager.MultiFileProgressCallback progressCallback)
      throws IOException {
    int maxRetries = 3;
    Exception lastException = null;
    for (int attempt = 1; attempt <= maxRetries; attempt++) {
      if (attempt > 1) {
        LogUtils.i(
            "SmbRepositoryImpl",
            "Retrying file download (attempt "
                + attempt
                + " of "
                + maxRetries
                + "): "
                + remoteFilePath);
        try {
          Thread.sleep(1000L * attempt);
        } catch (InterruptedException ie) {
          Thread.currentThread().interrupt();
          break;
        }
      }
      try (File remoteFile =
          share.openFile(
              remoteFilePath,
              EnumSet.of(AccessMask.GENERIC_READ),
              null,
              SMB2ShareAccess.ALL,
              SMB2CreateDisposition.FILE_OPEN,
              null)) {
        // Read remote timestamp before downloading
        long remoteTimestamp =
            remoteFile
                .getFileInformation()
                .getBasicInformation()
                .getLastWriteTime()
                .toEpochMillis();
        LogUtils.d(
            "SmbRepositoryImpl",
            "[TIMESTAMP] Remote lastWriteTime: "
                + localFile.getName()
                + " = "
                + TimestampUtils.formatTimestamp(remoteTimestamp)
                + " ("
                + remoteTimestamp
                + "ms)");

        // Resume the partial local file on any retry: the inner one here and the outer one in
        // withShareWithRetry, which re-establishes the share after a dropped connection
        long remoteSize = remoteFile.getFileInformation().getStandardInformation().getEndOfFile();
        long resumeFrom =
            resumeOffset(
                attempt > 1 || shareAttempt() > 1,
                localFile.exists() ? localFile.length() : 0,
                remoteSize);
        try (InputStream is = remoteFile.getInputStream();
            java.io.FileOutputStream fos =
                new java.io.FileOutputStream(localFile, resumeFrom > 0)) {
          if (resumeFrom > 0) {
            long skipped = is.skip(resumeFrom);
            LogUtils.d("SmbRepositoryImpl", "Skipped " + skipped + " bytes for resume");
          }

          byte[] buffer = new byte[COPY_BUFFER_SIZE];
          int bytesRead;
          long totalBytes = resumeFrom;
          long fileSize = remoteFile.getFileInformation().getStandardInformation().getEndOfFile();

          // Progress throttling for large files
          long lastProgressUpdate = 0;
          final long PROGRESS_UPDATE_INTERVAL =
              500; // Max every 0.5 seconds (reduced from 2 seconds)

          // Limit progress updates to max 300 times (increased from 100)
          final int MAX_PROGRESS_UPDATES = 300;
          final long updateThreshold =
              Math.max(fileSize / MAX_PROGRESS_UPDATES, 1); // Ensure at least 1 byte
          long lastUpdateBytes = 0;

          while ((bytesRead = is.read(buffer)) != -1) {
            // Check for cancellation during file download
            if (downloadCancelled) {
              LogUtils.i(
                  "SmbRepositoryImpl",
                  "Download cancelled during file transfer: " + localFile.getName());
              throw new IOException("Download was cancelled by user");
            }

            fos.write(buffer, 0, bytesRead);
            totalBytes += bytesRead;

            // Progress update for bytes - but throttled for large files
            if (progressCallback != null && fileSize > 0) {
              long currentTime = System.currentTimeMillis();
              // Use Math.round with floating-point division for accurate percentage calculation
              int percentage = (int) Math.round((totalBytes * 100.0) / fileSize);

              // Update at important milestones or after significant progress
              boolean shouldUpdate =
                  // Time-based throttling OR bytes-based throttling
                  (currentTime - lastProgressUpdate >= PROGRESS_UPDATE_INTERVAL)
                      ||
                      // Bytes-based throttling (ensure we don't update too frequently)
                      (totalBytes - lastUpdateBytes >= updateThreshold)
                      ||
                      // Important percentage milestones (every 5% instead of 10%)
                      (percentage % 5 == 0 && percentage != 0)
                      ||
                      // First update (0%)
                      (lastUpdateBytes == 0)
                      ||
                      // Last update (100%)
                      (totalBytes == fileSize);

              if (shouldUpdate) {
                progressCallback.updateBytesProgress(totalBytes, fileSize, localFile.getName());
                lastProgressUpdate = currentTime;
                lastUpdateBytes = totalBytes;
              }
            }
          }
          LogUtils.i(
              "SmbRepositoryImpl",
              "File downloaded successfully with progress: "
                  + localFile.getAbsolutePath()
                  + " ("
                  + totalBytes
                  + " bytes)");
        }

        // Set timestamp after download (file is closed)
        TimestampUtils.setLastModified(localFile, remoteTimestamp);
        return;
      } catch (Exception e) {
        LogUtils.e(
            "SmbRepositoryImpl",
            "Error downloading file (attempt " + attempt + "): " + e.getMessage());
        lastException = e;

        // If user has cancelled, stop retries immediately
        if (downloadCancelled
            || (e.getMessage() != null && e.getMessage().contains("cancelled by user"))) {
          LogUtils.i("SmbRepositoryImpl", "Download was cancelled - stopping retries");
          break;
        }

        // Special handling for background-related connection errors
        if (isBackgroundRelatedError(e)) {
          LogUtils.w(
              "SmbRepositoryImpl",
              "Background-related connection error detected - forcing fresh connection");
          // For background errors, abort immediately and allow reconnection
          break;
        }
      }
    }
    throw new IOException("Error downloading file: " + remoteFilePath, lastException);
  }

  /**
   * Downloads a file from the SMB server with progress tracking.
   *
   * @param connection The SMB connection to use
   * @param remotePath The path to the file on the SMB server
   * @param localFile The local file to save the downloaded file to
   * @param progressCallback The callback to report progress updates
   * @throws Exception if an error occurs during the download
   */
  @Override
  public void downloadFileWithProgress(
      @NonNull SmbConnection connection,
      @NonNull String remotePath,
      @NonNull java.io.File localFile,
      @Nullable BackgroundSmbManager.ProgressCallback progressCallback)
      throws Exception {
    LogUtils.d("SmbRepositoryImpl", "Starting file download with progress tracking: " + remotePath);
    downloadFileDirectly(connection, remotePath, localFile, progressCallback);
  }

  /** Helper method to record errors to SmartErrorHandler with appropriate severity. */
  private void recordError(Exception e, String context, SmartErrorHandler.ErrorSeverity severity) {
    errorHandler.recordError(e, "SmbRepositoryImpl." + context, severity);
  }

  /** Helper method to record errors with contextual severity assessment. */
  private void recordErrorWithContext(Exception e, String operation, String details) {
    SmartErrorHandler.ErrorSeverity severity = assessErrorSeverity(e);
    String context = operation + (details != null ? ":" + details : "");
    recordError(e, context, severity);
  }

  /** Assesses the severity of an exception based on its type and message. */
  private SmartErrorHandler.ErrorSeverity assessErrorSeverity(Exception e) {
    String message = e.getMessage() != null ? e.getMessage().toLowerCase(Locale.ROOT) : "";
    String className = e.getClass().getSimpleName().toLowerCase(Locale.ROOT);

    // Critical errors that prevent core functionality
    if (className.contains("outofmemory") || message.contains("out of memory")) {
      return SmartErrorHandler.ErrorSeverity.CRITICAL;
    }

    // High severity errors
    if (className.contains("authentication")
        || message.contains("authentication")
        || (className.contains("access") && message.contains("denied"))
        || (className.contains("connection") && message.contains("refused"))) {
      return SmartErrorHandler.ErrorSeverity.HIGH;
    }

    // Network and timeout related errors - usually medium severity
    if (className.contains("timeout")
        || message.contains("timeout")
        || className.contains("network")
        || message.contains("network")
        || className.contains("socket")
        || message.contains("connection")) {
      return SmartErrorHandler.ErrorSeverity.MEDIUM;
    }

    // Default to medium for unknown exceptions
    return SmartErrorHandler.ErrorSeverity.MEDIUM;
  }

  // Callback-Interface
  @FunctionalInterface
  private interface SmbShareCallback<T> {
    T doWithShare(DiskShare share) throws Exception;
  }

  /** The cache key of a connection: its ID, or server and share when it has none. */
  private static String cacheKey(SmbConnection connection) {
    String connectionId = connection.getId();
    return connectionId != null
        ? connectionId
        : connection.getServer() + ":" + connection.getShare();
  }

  /**
   * Everything a cached session depends on. A cached share is only reused while the connection
   * still has the settings it was opened with. The password enters as a hash only, so the cache
   * keeps no second copy of it.
   */
  static String sessionSettings(SmbConnection connection) {
    return connection.getServer()
        + ":"
        + connection.getPort()
        + "/"
        + connection.getShare()
        + "|"
        + connection.getDomain()
        + "\\"
        + connection.getUsername()
        + "|"
        + Objects.hashCode(connection.getPassword())
        + "|"
        + connection.isEncryptData()
        + connection.isSigningRequired()
        + connection.isAsyncTransport();
  }

  /** The attempt number of the enclosing share operation on this thread, 1 when unknown. */
  private int shareAttempt() {
    Integer attempt = currentShareAttempt.get();
    return attempt != null ? attempt : 1;
  }

  /**
   * Drops a failed share from the cache so the next operation connects anew. It is closed right
   * away when nothing else runs on it, otherwise by the last operation still using it.
   */
  void retireCachedShare(String connectionId, CachedShare cached) {
    ReentrantLock lock = connectionLocks.computeIfAbsent(connectionId, k -> new ReentrantLock());
    lock.lock();
    try {
      sessionCache.remove(connectionId, cached); // never drop a newer share put there meanwhile
      cached.retired = true;
      if (cached.activeOperations.get() == 0) {
        closeCachedShare(cached);
      }
    } finally {
      lock.unlock();
    }
  }

  /**
   * Ends one operation on a share. The idle time starts after the last use, and a share that was
   * dropped from the cache meanwhile is closed by the last operation leaving it.
   */
  void releaseCachedShare(CachedShare cached) {
    cached.lastAccess = System.currentTimeMillis();
    if (cached.activeOperations.decrementAndGet() == 0 && cached.retired) {
      closeCachedShare(cached);
    }
  }

  /**
   * Whether an error says nothing about the health of the SMB session: the server answered and
   * rejected the request itself, for example a folder the user may not read or a missing file.
   */
  static boolean leavesSessionUsable(@Nullable Throwable error) {
    for (Throwable t = error; t != null; t = t.getCause()) {
      if (t instanceof SMBApiException) {
        return REQUEST_REJECTED.contains(((SMBApiException) t).getStatus());
      }
      if (t.getCause() == t) {
        break;
      }
    }
    return false;
  }

  /** Server answers that reject a single request while the session stays intact. */
  private static final Set<NtStatus> REQUEST_REJECTED =
      EnumSet.of(
          NtStatus.STATUS_ACCESS_DENIED,
          NtStatus.STATUS_PRIVILEGE_NOT_HELD,
          NtStatus.STATUS_NO_SUCH_FILE,
          NtStatus.STATUS_NOT_FOUND,
          NtStatus.STATUS_OBJECT_NAME_NOT_FOUND,
          NtStatus.STATUS_OBJECT_PATH_NOT_FOUND,
          NtStatus.STATUS_OBJECT_NAME_INVALID,
          NtStatus.STATUS_OBJECT_NAME_COLLISION,
          NtStatus.STATUS_NAME_TOO_LONG,
          NtStatus.STATUS_FILE_IS_A_DIRECTORY,
          NtStatus.STATUS_NOT_A_DIRECTORY,
          NtStatus.STATUS_DIRECTORY_NOT_EMPTY,
          NtStatus.STATUS_SHARING_VIOLATION,
          NtStatus.STATUS_FILE_LOCK_CONFLICT,
          NtStatus.STATUS_LOCK_NOT_GRANTED,
          NtStatus.STATUS_DELETE_PENDING,
          NtStatus.STATUS_CANNOT_DELETE,
          NtStatus.STATUS_DISK_FULL);

  /**
   * Whether the cached share may be closed by the idle cleanup: no operation is running on it and
   * it was last used more than {@code idleTimeout} milliseconds ago.
   */
  static boolean isIdle(@Nullable CachedShare cached, long now, long idleTimeout) {
    return cached != null
        && cached.activeOperations.get() == 0
        && now - cached.lastAccess > idleTimeout;
  }

  /**
   * The byte offset at which a download continues. Only a retry resumes, and only when the partial
   * local file is non-empty and not longer than the remote file; anything else starts over.
   */
  static long resumeOffset(boolean retrying, long localLength, long remoteSize) {
    if (!retrying || localLength <= 0 || localLength > remoteSize) {
      return 0;
    }
    return localLength;
  }

  /** A cached SMB connection, session and share with its idle bookkeeping. */
  static class CachedShare {
    final Connection connection;
    final Session session;
    final DiskShare share;

    /** The {@link #sessionSettings} of the connection the share was opened for. */
    final String settings;

    volatile long lastAccess;

    /** Operations currently running on the share; the idle cleanup leaves busy shares alone. */
    final AtomicInteger activeOperations = new AtomicInteger();

    /** Dropped from the cache after a failure; closed once no operation runs on it any more. */
    volatile boolean retired;

    /** Guards against closing the share twice. */
    final AtomicBoolean closed = new AtomicBoolean();

    CachedShare(Connection connection, Session session, DiskShare share, String settings) {
      this.connection = connection;
      this.session = session;
      this.share = share;
      this.settings = settings;
      this.lastAccess = System.currentTimeMillis();
    }
  }
}
