package de.schliweb.sambalite.desktop.core;

import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msdtyp.FileTime;
import com.hierynomus.mserref.NtStatus;
import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.msfscc.fileinformation.FileAllInformation;
import com.hierynomus.msfscc.fileinformation.FileBasicInformation;
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2CreateOptions;
import com.hierynomus.mssmb2.SMB2Dialect;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.common.SMBRuntimeException;
import com.hierynomus.smbj.connection.ConnectionContext;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.DiskEntry;
import com.hierynomus.smbj.share.DiskShare;
import com.hierynomus.smbj.share.File;
import com.hierynomus.smbj.share.Share;
import com.hierynomus.smbj.transport.tcp.async.AsyncDirectTcpTransportFactory;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.NoSuchFileException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** A share on an SMB 2 or 3 server, through SMBJ. Connects again by itself after the network was gone. */
public final class SmbRemote implements Remote {

    private static final Set<SMB2ShareAccess> ALL = EnumSet.allOf(SMB2ShareAccess.class);
    private static final int BUFFER = 8 * 1024 * 1024;

    private final Connection connection;
    private final String password;
    private final SMBClient client;
    private com.hierynomus.smbj.connection.Connection link;
    private Session session;
    private volatile DiskShare share;
    private volatile boolean closed;
    /** What {@link #describe} says, set when connected: never waits for the network. */
    private volatile String description = "";
    /** Calls and open files on the share now; while there are some, it is not closed for idleness. */
    private int busy;
    private long lastUsed = System.currentTimeMillis();

    /**
     * After this long without use, the connection is closed, as the Android app does, and made anew
     * at the next use: a connection that lies idle may be dropped by the server, a router or the
     * WLAN without a word, and then the next call would wait for a minute before it learns so.
     */
    static final long IDLE_MS = 30_000;
    private static final java.util.Set<SmbRemote> ALL_OPEN =
            java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private static final java.util.concurrent.ScheduledExecutorService IDLE =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "smb-idle");
                t.setDaemon(true);
                return t;
            });

    static {
        IDLE.scheduleWithFixedDelay(() -> {
            List<SmbRemote> open;
            synchronized (ALL_OPEN) {
                open = List.copyOf(ALL_OPEN);
            }
            long now = System.currentTimeMillis();
            for (SmbRemote r : open) {
                r.closeIfIdle(now);
            }
        }, 10, 10, TimeUnit.SECONDS);
    }

    /** Whether a share used last at {@code lastUsed}, with {@code busy} calls on it, is idle at {@code now}. */
    static boolean idle(long lastUsed, int busy, long now) {
        return busy == 0 && now - lastUsed > IDLE_MS;
    }

    private synchronized void closeIfIdle(long now) {
        if (share != null && idle(lastUsed, busy, now)) {
            // closed at once, without signing off: on a connection that is gone already, that
            // would wait for the network
            share = null;
            session = null;
            try {
                if (link != null) {
                    link.close(true);
                }
            } catch (IOException | RuntimeException ignored) {
                // it is gone anyway
            }
            link = null;
        }
    }

    private synchronized void begin() {
        busy++;
        lastUsed = System.currentTimeMillis();
    }

    private synchronized void end() {
        busy--;
        lastUsed = System.currentTimeMillis();
    }

    private SmbRemote(Connection connection, String password) {
        this.connection = connection;
        this.password = password == null ? "" : password;
        this.client = new SMBClient(config(connection, anonymous(connection, this.password)));
        synchronized (ALL_OPEN) {
            ALL_OPEN.add(this);
        }
    }

    /** Logs in and opens the connection's share. */
    public static SmbRemote open(Connection connection, String password) throws IOException {
        if (connection.share().isBlank()) {
            throw new NoSuchFileException("", null, "No share");
        }
        SmbRemote remote = new SmbRemote(connection, password);
        try {
            remote.share();
        } catch (IOException | RuntimeException e) {
            remote.close();
            throw e;
        }
        return remote;
    }

    /** The shares of a server that hold files, as the server lists them. */
    public static List<String> shares(Connection connection, String password) throws IOException {
        boolean anonymous = anonymous(connection, password);
        try (SMBClient client = new SMBClient(config(connection, anonymous));
                var link = client.connect(connection.server(), connection.port());
                Session session = link.authenticate(login(connection, password, anonymous))) {
            return SrvsvcShareEnumerator.listDiskShares(session, connection.server());
        } catch (SMBRuntimeException e) {
            throw Failure.io(e, connection.server());
        }
    }

    private static boolean anonymous(Connection c, String password) {
        return c.guest() || (c.user().isEmpty() && (password == null || password.isEmpty()));
    }

    private static SmbConfig config(Connection c, boolean anonymous) {
        SmbConfig.Builder b = SmbConfig.builder()
                .withDirectoryLeasingEnabled(false) // as SMBJ 0.14 and the Android app
                .withEncryptData(c.encrypt())
                .withSigningRequired(c.sign())
                .withReadBufferSize(BUFFER)
                .withWriteBufferSize(BUFFER)
                .withTransactBufferSize(BUFFER)
                .withSoTimeout(60, TimeUnit.SECONDS)
                .withTimeout(60, TimeUnit.SECONDS);
        if (c.async()) {
            b.withTransportLayerFactory(new AsyncDirectTcpTransportFactory<>());
        }
        if (anonymous) {
            // SMBJ fails to derive SMB 3 keys for a session without a user when the server does not
            // mark it as one (hierynomus/smbj#792); SMB 3 protects nothing there anyway.
            b.withDialects(SMB2Dialect.SMB_2_1, SMB2Dialect.SMB_2_0_2);
        } else {
            b.withDialects(SMB2Dialect.SMB_3_1_1, SMB2Dialect.SMB_3_0_2, SMB2Dialect.SMB_3_0,
                    SMB2Dialect.SMB_2_1, SMB2Dialect.SMB_2_0_2);
        }
        return b.build();
    }

    private static AuthenticationContext login(Connection c, String password, boolean anonymous) {
        if (anonymous) {
            return new AuthenticationContext("", new char[0], c.domain()); // as mount.cifs -o guest
        }
        return new AuthenticationContext(c.user(), password.toCharArray(), c.domain());
    }

    /** The share, connected again if it was lost. */
    private synchronized DiskShare share() throws IOException {
        if (closed) {
            throw new IOException("Closed");
        }
        if (share != null && share.isConnected()) {
            return share;
        }
        drop();
        try {
            link = client.connect(connection.server(), connection.port());
            boolean anonymous = anonymous(connection, password);
            session = link.authenticate(login(connection, password, anonymous));
            Share s = session.connectShare(connection.share());
            if (!(s instanceof DiskShare disk)) {
                s.close();
                throw new NoSuchFileException(connection.share(), null, "Not a share with files");
            }
            share = disk;
            description = described();
            return share;
        } catch (SMBRuntimeException e) {
            drop();
            throw Failure.io(e, connection.share());
        } catch (IOException e) {
            drop();
            throw e;
        }
    }

    private synchronized void drop() {
        share = null;
        try {
            if (session != null) {
                session.close();
            }
        } catch (IOException | RuntimeException ignored) {
            // it is gone anyway
        }
        session = null;
        try {
            if (link != null) {
                link.close(true);
            }
        } catch (IOException | RuntimeException ignored) {
            // it is gone anyway
        }
        link = null;
    }

    private interface Call<T> {
        T on(DiskShare share) throws IOException;
    }

    /** Runs a call once more on a new connection if the old one was lost on the way. */
    private <T> T call(String path, boolean again, Call<T> call) throws IOException {
        begin();
        try {
            return calling(path, again, call);
        } finally {
            end();
        }
    }

    private <T> T calling(String path, boolean again, Call<T> call) throws IOException {
        DiskShare s = share();
        try {
            return call.on(s);
        } catch (SMBApiException e) {
            throw Failure.io(e, path);
        } catch (SMBRuntimeException | TransportException e) {
            synchronized (this) {
                if (share == s) {
                    drop();
                }
            }
            if (!again || closed) {
                throw Failure.io(e, path);
            }
            try {
                return call.on(share());
            } catch (SMBRuntimeException e2) {
                throw Failure.io(e2, path);
            }
        }
    }

    private static String smb(String path) {
        return Paths.normal(path).replace('/', '\\');
    }

    @Override
    public List<Entry> list(String folder) throws IOException {
        String f = Paths.normal(folder);
        return call(f, true, s -> {
            List<Entry> out = new ArrayList<>();
            for (FileIdBothDirectoryInformation i : s.list(smb(f))) {
                String name = i.getFileName();
                if (!Paths.isName(name)) {
                    // ".", "..", or a name no share gives: it could lead out of a folder here
                    continue;
                }
                boolean dir = (i.getFileAttributes() & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0;
                out.add(new Entry(Paths.join(f, name), dir, dir ? 0 : i.getEndOfFile(),
                        i.getLastWriteTime().toEpochMillis()));
            }
            return out;
        });
    }

    @Override
    public Entry find(String path) throws IOException {
        String p = Paths.normal(path);
        return call(p, true, s -> {
            try {
                FileAllInformation i = s.getFileInformation(smb(p));
                boolean dir = i.getStandardInformation().isDirectory();
                return new Entry(p, dir, dir ? 0 : i.getStandardInformation().getEndOfFile(),
                        i.getBasicInformation().getLastWriteTime().toEpochMillis());
            } catch (SMBApiException e) {
                if (Failure.missing(e.getStatus())) {
                    return null;
                }
                throw e;
            }
        });
    }

    @Override
    public void makeFolder(String path) throws IOException {
        String p = Paths.normal(path);
        call(p, false, s -> {
            s.mkdir(smb(p));
            return null;
        });
    }

    @Override
    public void delete(String path) throws IOException {
        String p = Paths.normal(path);
        if (p.isEmpty()) {
            throw new AccessDeniedException("", null, "The share itself");
        }
        call(p, false, s -> {
            try (SmbTreeDeleter deleter = new SmbTreeDeleter(s)) {
                Exception e = deleter.deleteAll(List.of(p)).get(0);
                if (e instanceof java.io.FileNotFoundException) {
                    throw new NoSuchFileException(p);
                }
                if (e instanceof IOException io) {
                    throw io;
                }
                if (e instanceof SMBRuntimeException r) {
                    throw r;
                }
                if (e != null) {
                    throw new IOException(e);
                }
                return null;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new java.io.InterruptedIOException();
            }
        });
    }

    @Override
    public void deleteEmptyFolder(String path) throws IOException {
        String p = Paths.normal(path);
        if (p.isEmpty()) {
            throw new AccessDeniedException("", null, "The share itself");
        }
        call(p, false, s -> {
            try {
                s.rmdir(smb(p), false);
            } catch (SMBApiException e) {
                if (e.getStatus() == com.hierynomus.mserref.NtStatus.STATUS_DIRECTORY_NOT_EMPTY) {
                    throw new java.nio.file.DirectoryNotEmptyException(p);
                }
                throw e;
            }
            return null;
        });
    }

    @Override
    public void rename(String from, String to, boolean replace) throws IOException {
        String f = Paths.normal(from);
        String t = Paths.normal(to);
        call(f, false, s -> {
            try (DiskEntry e = s.open(smb(f), EnumSet.of(AccessMask.DELETE, AccessMask.GENERIC_READ),
                    null, ALL, SMB2CreateDisposition.FILE_OPEN, null)) {
                e.rename(smb(t), replace);
            } catch (SMBApiException e) {
                if (e.getStatus() == NtStatus.STATUS_OBJECT_NAME_COLLISION) {
                    throw new FileAlreadyExistsException(t);
                }
                throw e;
            }
            return null;
        });
    }

    @Override
    public InputStream read(String path, long from) throws IOException {
        String p = Paths.normal(path);
        File file = call(p, true, s -> s.openFile(smb(p), EnumSet.of(AccessMask.GENERIC_READ), null,
                EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE),
                SMB2CreateDisposition.FILE_OPEN, EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)));
        return new Reading(file, from, p, this);
    }

    @Override
    public OutputStream write(String path, boolean append) throws IOException {
        String p = Paths.normal(path);
        File file = call(p, false, s -> s.openFile(smb(p),
                EnumSet.of(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE), null,
                EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ),
                append ? SMB2CreateDisposition.FILE_OPEN_IF : SMB2CreateDisposition.FILE_OVERWRITE_IF,
                EnumSet.of(SMB2CreateOptions.FILE_NON_DIRECTORY_FILE)));
        long at;
        try {
            at = append ? file.getLength() : 0;
        } catch (SMBRuntimeException e) {
            file.closeSilently();
            throw Failure.io(e, p);
        }
        return new Writing(file, at, p, this);
    }

    @Override
    public void setModified(String path, long modified) throws IOException {
        String p = Paths.normal(path);
        call(p, true, s -> {
            try (DiskEntry e = s.open(smb(p), EnumSet.of(AccessMask.FILE_WRITE_ATTRIBUTES), null, ALL,
                    SMB2CreateDisposition.FILE_OPEN, null)) {
                e.setFileInformation(new FileBasicInformation(FileBasicInformation.DONT_SET,
                        FileBasicInformation.DONT_SET, FileTime.ofEpochMillis(modified),
                        FileBasicInformation.DONT_SET, 0));
            }
            return null;
        });
    }

    @Override
    public String describe() {
        return description;
    }

    @Override
    public String where() {
        return connection.server().toLowerCase(java.util.Locale.ROOT) + ":" + connection.port() + "/"
                + connection.share() + "/" + connection.folder();
    }

    private String described() {
        if (session == null || link == null) {
            return "";
        }
        ConnectionContext context = link.getConnectionContext();
        SMB2Dialect dialect = context.getNegotiatedProtocol().getDialect();
        String protocol = "SMB " + dialect.name().substring("SMB_".length()).replace('_', '.');
        var cipher = context.getCipherId();
        try {
            if (!session.shouldEncryptData() || cipher == null) {
                return protocol;
            }
        } catch (TransportException e) {
            return protocol;
        }
        return protocol + ", " + cipher.name().replace('_', '-');
    }

    @Override
    public boolean open() {
        DiskShare s = share;
        return !closed && s != null && s.isConnected();
    }

    @Override
    public void close() {
        closed = true;
        synchronized (ALL_OPEN) {
            ALL_OPEN.remove(this);
        }
        drop();
        client.close();
    }

    /** Blocks read at once by a download: the next ones are asked for while one is still under way. */
    static final int READ_AHEAD = Integer.getInteger("sambalite.readAhead", 4);
    static final int READ_BLOCK = Integer.getInteger("sambalite.readBlock", 1024 * 1024);
    private static final java.util.concurrent.ExecutorService READERS =
            java.util.concurrent.Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "smb-read");
                t.setDaemon(true);
                return t;
            });

    /**
     * Reads with offsets of its own, so that it can start anywhere; asks for several blocks at once,
     * as waiting for each before asking for the next leaves the network idle for a round trip each.
     */
    private static final class Reading extends InputStream {
        private final File file;
        private final String path;
        private final SmbRemote owner;
        private final java.util.ArrayDeque<java.util.concurrent.Future<byte[]>> ahead = new java.util.ArrayDeque<>();
        /** Where the next block to ask for starts. */
        private long next;
        /** Whether a short block was seen: the file ends there, and nothing more is asked for. */
        private boolean ending;
        private byte[] block;
        private int at;
        private boolean done;
        private boolean ended;

        Reading(File file, long from, String path, SmbRemote owner) {
            this.owner = owner;
            owner.begin();
            this.file = file;
            this.next = from;
            this.path = path;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xff;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (done) {
                return -1;
            }
            if (len == 0) {
                return 0;
            }
            if (block == null || at == block.length) {
                if (block != null && block.length < READ_BLOCK) {
                    done = true; // the last block was short: the file ends
                    return -1;
                }
                askAhead();
                block = take(ahead.poll());
                at = 0;
                if (block.length < READ_BLOCK) {
                    ending = true;
                }
                if (block.length == 0) {
                    done = true;
                    return -1;
                }
            }
            int n = Math.min(len, block.length - at);
            System.arraycopy(block, at, b, off, n);
            at += n;
            return n;
        }

        private void askAhead() {
            while (!ending && ahead.size() < Math.max(1, READ_AHEAD)) {
                long from = next;
                next += READ_BLOCK;
                ahead.add(READERS.submit(() -> {
                    byte[] buffer = new byte[READ_BLOCK];
                    int filled = 0;
                    while (filled < READ_BLOCK) {
                        int n = file.read(buffer, from + filled, filled, READ_BLOCK - filled);
                        if (n <= 0) {
                            break;
                        }
                        filled += n;
                    }
                    return filled == READ_BLOCK ? buffer : java.util.Arrays.copyOf(buffer, filled);
                }));
            }
        }

        private byte[] take(java.util.concurrent.Future<byte[]> f) throws IOException {
            try {
                return f.get();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new java.io.InterruptedIOException("Read interrupted");
            } catch (java.util.concurrent.ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof SMBRuntimeException x) {
                    throw Failure.io(x, path);
                }
                if (cause instanceof IOException x) {
                    throw x;
                }
                throw new IOException(cause);
            }
        }

        @Override
        public void close() {
            // the blocks still under way end first: the file is closed below them otherwise
            for (java.util.concurrent.Future<byte[]> f : ahead) {
                try {
                    f.get(60, java.util.concurrent.TimeUnit.SECONDS);
                } catch (Exception ignored) {
                    // not wanted anymore
                }
            }
            ahead.clear();
            file.closeSilently();
            if (!ended) {
                ended = true;
                owner.end();
            }
        }
    }

    /** Writes with offsets of its own, in large blocks. */
    private static final class Writing extends OutputStream {
        private final File file;
        private final String path;
        private final byte[] buffer = new byte[1024 * 1024];
        private int filled;
        private long at;
        private boolean closed;

        private final SmbRemote owner;

        Writing(File file, long at, String path, SmbRemote owner) {
            this.owner = owner;
            owner.begin();
            this.file = file;
            this.at = at;
            this.path = path;
        }

        @Override
        public void write(int b) throws IOException {
            if (filled == buffer.length) {
                flush();
            }
            buffer[filled++] = (byte) b;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            while (len > 0) {
                if (filled == buffer.length) {
                    flush();
                }
                int n = Math.min(len, buffer.length - filled);
                System.arraycopy(b, off, buffer, filled, n);
                filled += n;
                off += n;
                len -= n;
            }
        }

        @Override
        public void flush() throws IOException {
            int done = 0;
            try {
                while (done < filled) {
                    done += (int) file.write(buffer, at + done, done, filled - done);
                }
            } catch (SMBRuntimeException e) {
                throw Failure.io(e, path);
            }
            at += filled;
            filled = 0;
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            try {
                flush();
            } finally {
                try {
                    file.close();
                } catch (SMBRuntimeException e) {
                    throw Failure.io(e, path);
                } finally {
                    owner.end();
                }
            }
        }
    }
}
