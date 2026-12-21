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
        Remote made = dialer.dial(c, password);
        synchronized (this) {
            Remote had = open.putIfAbsent(c.id(), made);
            if (had != null) {
                made.close();
                return had;
            }
        }
        return made;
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
        }
        if (r != null) {
            try {
                r.close();
            } catch (IOException e) {
                // it is gone anyway
            }
        }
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
