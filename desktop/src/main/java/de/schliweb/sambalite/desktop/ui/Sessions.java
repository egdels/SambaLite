package de.schliweb.sambalite.desktop.ui;

import de.schliweb.sambalite.desktop.core.Connection;
import de.schliweb.sambalite.desktop.core.Connections;
import de.schliweb.sambalite.desktop.core.Failure;
import de.schliweb.sambalite.desktop.core.Remote;
import de.schliweb.sambalite.desktop.core.Secrets;
import de.schliweb.sambalite.desktop.core.SmbRemote;
import de.schliweb.sambalite.desktop.core.Transfers;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The open shares, one per connection, used by the browser and the transfers alike. The password
 * comes from {@link Secrets}; where there is none, opening fails with
 * {@link Failure.PasswordNeeded}, and the window asks for one.
 */
final class Sessions implements Transfers.Opener, AutoCloseable {

    /** Makes the connection. In the app SMB; in the tests a folder. */
    interface Dialer {
        Remote dial(Connection connection, String password) throws IOException;

        List<String> shares(Connection connection, String password) throws IOException;
    }

    static final Dialer SMB = new Dialer() {
        @Override
        public Remote dial(Connection connection, String password) throws IOException {
            return SmbRemote.open(connection, password);
        }

        @Override
        public List<String> shares(Connection connection, String password) throws IOException {
            return SmbRemote.shares(connection, password);
        }
    };

    private final Connections connections;
    final Secrets secrets;
    final Dialer dialer;
    private final Map<String, Remote> open = new HashMap<>();
    /** Counted up when a connection is forgotten: a share dialled before that is not kept. */
    private final Map<String, Integer> generation = new HashMap<>();

    Sessions(Connections connections, Secrets secrets, Dialer dialer) {
        this.connections = connections;
        this.secrets = secrets;
        this.dialer = dialer;
    }

    /** The share of a connection, opened if it is not yet, with the password kept for it. */
    @Override
    public Remote open(String id) throws IOException {
        Connection c = connections.get(id);
        if (c == null) {
            throw new NoSuchFileException(id, null, "Connection removed");
        }
        synchronized (this) {
            Remote r = open.get(id);
            if (r != null) {
                return r;
            }
        }
        if (c.credentialsNeeded()) {
            throw new Failure.PasswordNeeded(c.title());
        }
        String password = c.guest() ? "" : secrets.get(id);
        if (password == null && !c.user().isEmpty()) {
            throw new Failure.PasswordNeeded(c.title());
        }
        return open(c, password == null ? "" : password);
    }

    /** Opens a share with a password given now, and keeps it open. */
    Remote open(Connection c, String password) throws IOException {
        int before;
        synchronized (this) {
            before = generation.getOrDefault(c.id(), 0);
        }
        Remote made = dialer.dial(c, password);
        Connection now = connections.get(c.id());
        synchronized (this) {
            if (generation.getOrDefault(c.id(), 0) == before && (now == null || c.equals(now))) {
                Remote had = open.putIfAbsent(c.id(), made);
                if (had == null) {
                    return made;
                }
                closeLater(made);
                return had;
            }
        }
        // its settings changed while it was dialled: not with the old ones
        closeLater(made);
        if (now == null) {
            throw new NoSuchFileException(c.id(), null, "Connection removed");
        }
        return open(now, password);
    }

    /** The share if it is open. */
    synchronized Remote opened(String id) {
        return open.get(id);
    }

    /** Closes a connection's share, e.g. after its settings changed. */
    void forget(String id) {
        Remote r;
        synchronized (this) {
            r = open.remove(id);
            generation.merge(id, 1, Integer::sum);
        }
        if (r != null) {
            closeLater(r);
        }
    }

    /**
     * Closes a share away from the caller: signing off waits for the server, up to a minute when the
     * connection has just died, and the caller is mostly the window's thread.
     */
    private static void closeLater(Remote r) {
        Thread t = new Thread(() -> {
            try {
                r.close();
            } catch (IOException | RuntimeException e) {
                // it is gone anyway
            }
        }, "close");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void close() {
        List<String> ids;
        synchronized (this) {
            ids = List.copyOf(open.keySet());
        }
        ids.forEach(this::forget);
    }
}
