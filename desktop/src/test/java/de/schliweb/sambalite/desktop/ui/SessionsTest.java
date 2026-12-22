package de.schliweb.sambalite.desktop.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;

import de.schliweb.sambalite.desktop.core.Connection;
import de.schliweb.sambalite.desktop.core.Connections;
import de.schliweb.sambalite.desktop.core.FolderRemote;
import de.schliweb.sambalite.desktop.core.Remote;
import de.schliweb.sambalite.desktop.core.Secrets;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** A share dialled while its connection was changed is not kept with the old settings. */
public class SessionsTest {

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void aShareDialledWithOldSettingsIsNotKept() throws IOException {
        Path data = temporary.newFolder("data").toPath();
        Connections connections = new Connections(data);
        Connection old = Connection.of("NAS", "alt", 445, "Data");
        connections.put(old);
        Connection changed = new Connection(old.id(), "NAS", "neu", 445, "Data", "", "", "", true, false,
                false, false, false);
        List<String> dialled = new ArrayList<>();
        Sessions[] sessions = new Sessions[1];
        sessions[0] = new Sessions(connections, new Secrets.Memory(false), new Sessions.Dialer() {
            @Override
            public Remote dial(Connection c, String password) throws IOException {
                dialled.add(c.server());
                if (c.server().equals("alt")) {
                    // the user saves new settings while this is dialled
                    connections.put(changed);
                    sessions[0].forget(c.id());
                }
                return new FolderRemote(temporary.getRoot().toPath());
            }

            @Override
            public List<String> shares(Connection c, String password) {
                return List.of();
            }
        });

        Remote r = sessions[0].open(old, "");

        assertEquals(List.of("alt", "neu"), dialled);
        assertSame(r, sessions[0].opened(old.id()));
    }
}
