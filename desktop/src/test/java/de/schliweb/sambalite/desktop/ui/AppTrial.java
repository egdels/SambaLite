package de.schliweb.sambalite.desktop.ui;

import static de.schliweb.sambalite.desktop.ui.Texts.text;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import de.schliweb.sambalite.desktop.core.Connection;
import de.schliweb.sambalite.desktop.core.Transfer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javafx.scene.control.TextInputDialog;
import org.junit.Test;

/** A walk through the app as a user takes it, against a folder that acts as a server. */
public class AppTrial extends Trial {

    @Test
    public void aNewConnectionIsSetUpWithTheSharesOfTheServer() throws Exception {
        Files.createDirectories(server.resolve("Daten"));
        Files.createDirectories(server.resolve("Fotos"));
        file(server.resolve("Fotos"), "urlaub.jpg", "jpg");
        anonymousRefused = true;
        assertEquals(text("browse.start"), get(() -> window.placeholder.getText()));
        picture("01-empty");
        fillers.add(d -> {
            ConnectionDialog c = (ConnectionDialog) d;
            assertTrue(c.problem() != null); // nothing filled in: cannot be saved
            c.name.setText("NAS");
            c.server.setText("\\\\nas");
            // this server lists its shares only after a login: the dialog says so
            c.shares.fire();
            idle();
            assertEquals(text("connection.sharesNeedLogin"), c.message.getText());
            // the login comes before the share, in the order it is needed
            javafx.scene.layout.GridPane grid = (javafx.scene.layout.GridPane) c.getDialogPane().getContent();
            assertTrue(javafx.scene.layout.GridPane.getRowIndex(c.password)
                    < javafx.scene.layout.GridPane.getRowIndex(c.share.getParent()));
            c.user.setText("anna");
            c.password.setText(PASSWORD);
            c.shares.fire();
            idle();
            assertEquals(List.of("Daten", "Fotos"), c.share.getItems());
            c.share.getEditor().setText("Fotos");
            c.test.fire();
            idle();
            assertEquals(text("connection.works", "SMB 3.1.1, AES-128-GCM"), c.message.getText());
            picture("02-connection", c);
        });
        run(() -> window.newConnection());
        idle();
        Connection made = connections.all().get(0);
        assertEquals("nas", made.server());
        assertEquals("anna", made.user());
        assertEquals(PASSWORD, secrets.get(made.id()));
        assertEquals(List.of("urlaub.jpg"), names());
        assertEquals("SMB 3.1.1, AES-128-GCM", get(() -> window.security.getText()));
        picture("03-connected");
    }

    @Test
    public void aWrongPasswordIsAskedForAgain() throws Exception {
        Connection c = connection("NAS", "Daten", "anna");
        secrets.put(c.id(), "falsch");
        fillers.add(d -> {
            assertEquals(text("password.title"), d.getTitle());
            ((javafx.scene.control.PasswordField) d.getDialogPane().lookup(".password-field")).setText(PASSWORD);
        });
        connect(c);
        assertEquals(PASSWORD, secrets.get(c.id()));
        assertTrue(fillers.isEmpty());
    }

    @Test
    public void withoutAPasswordNothingIsOpened() throws Exception {
        Connection c = connection("NAS", "Daten", "anna");
        secrets.remove(c.id());
        cancelNextDialog();
        run(() -> window.connect(c));
        idle();
        assertNull(get(() -> window.remote));
        assertNull(get(() -> window.current));
    }

    @Test
    public void foldersAreWalkedThroughAndBack() throws Exception {
        file(server.resolve("Daten/a/b"), "tief.txt", "x");
        file(server.resolve("Daten"), "oben.txt", "x");
        file(server.resolve("Daten"), "halb.txt.0a1b2c3d.sambalite-part", "x");
        Connection c = connection("NAS", "Daten", "");
        connect(c);
        assertEquals(List.of("a", "oben.txt"), names()); // folders first, part files hidden
        run(() -> window.open(window.items.get(0)));
        idle();
        assertEquals("a", get(() -> window.folder));
        assertEquals(List.of("b"), names());
        run(() -> window.open(window.items.get(0)));
        idle();
        assertEquals(List.of("tief.txt"), names());
        picture("04-deep");
        run(() -> window.goUp());
        idle();
        assertEquals("a", get(() -> window.folder));
        assertEquals(List.of("b"), get(() -> window.table.getSelectionModel().getSelectedItems().stream()
                .map(e -> e.name()).toList())); // where it came from
        run(() -> window.goBack());
        idle();
        assertEquals("a/b", get(() -> window.folder));
        run(() -> window.goBack());
        idle();
        assertEquals("a", get(() -> window.folder));
        run(() -> window.goForward());
        idle();
        assertEquals("a/b", get(() -> window.folder));
        assertEquals(3, (int) get(() -> window.crumbs.getChildren().size() / 2 + 1)); // Daten › a › b
    }

    @Test
    public void aStartFolderOpensFirst() throws Exception {
        file(server.resolve("Daten/Fotos/2026"), "x.jpg", "x");
        Connection c = connection("NAS", "Daten", "");
        Connection with = new Connection(c.id(), c.name(), c.server(), c.port(), c.share(), "Fotos/2026",
                "", "", true, false, false, false, false);
        connections.put(with);
        run(() -> window.reloadConnections());
        connect(with);
        assertEquals("Fotos/2026", get(() -> window.folder));
        assertEquals(List.of("x.jpg"), names());
    }

    @Test
    public void filesAreMadeRenamedAndDeleted() throws Exception {
        file(server.resolve("Daten"), "alt.txt", "x");
        connect(connection("NAS", "Daten", ""));
        fillers.add(d -> ((TextInputDialog) d).getEditor().setText("Neu"));
        run(() -> window.newFolder());
        idle();
        assertTrue(Files.isDirectory(server.resolve("Daten/Neu")));
        assertEquals(List.of("Neu", "alt.txt"), names());

        select("alt.txt");
        fillers.add(d -> ((TextInputDialog) d).getEditor().setText("a:b.txt"));
        run(() -> window.renameSelected());
        idle();
        assertTrue(message().startsWith(text("name.character", "").strip().substring(0, 10)));
        assertTrue(Files.exists(server.resolve("Daten/alt.txt")));

        select("alt.txt");
        fillers.add(d -> ((TextInputDialog) d).getEditor().setText("Neu"));
        run(() -> window.renameSelected());
        idle();
        assertTrue(message().contains(text("failure.EXISTS")));

        select("alt.txt");
        fillers.add(d -> ((TextInputDialog) d).getEditor().setText("neu.txt"));
        run(() -> window.renameSelected());
        idle();
        assertEquals(List.of("Neu", "neu.txt"), names());

        select("Neu", "neu.txt");
        answer = text("dialog.save"); // not a button there: as if closed
        run(() -> window.deleteSelected());
        idle();
        assertEquals(2, names().size());
        answer = null;
        run(() -> window.deleteSelected());
        idle();
        assertEquals(List.of(), names());
        assertEquals(text("delete.askMany", "2"), asked.get(asked.size() - 1));
        assertEquals(text("browse.empty"), get(() -> window.placeholder.getText()));
        picture("05-empty-folder");
    }

    @Test
    public void filesGoUpAndDownThroughTheQueue() throws Exception {
        file(server.resolve("Daten/Ordner/innen"), "tief.txt", "tief");
        file(server.resolve("Daten"), "eins.txt", "eins");
        connect(connection("NAS", "Daten", ""));

        // down, a file and a folder with all in it
        Path into = home.resolve("Downloads");
        Files.createDirectories(into);
        folderChosen = into;
        assertTrue(get(() -> window.downloadButton.isDisable()));
        select("eins.txt", "Ordner");
        assertFalse(get(() -> window.downloadButton.isDisable()));
        run(() -> window.downloadButton.fire());
        idle();
        assertEquals("eins", Files.readString(into.resolve("eins.txt")));
        assertEquals("tief", Files.readString(into.resolve("Ordner/innen/tief.txt")));
        assertTrue(get(() -> transfersAll(Transfer.State.DONE)));

        // the same again: asked whether to replace, and skipped
        Files.writeString(into.resolve("eins.txt"), "lokal");
        select("eins.txt");
        answer = text("conflict.skip");
        run(() -> window.downloadSelected());
        idle();
        assertEquals(text("conflict.one", "eins.txt"), asked.get(asked.size() - 1));
        assertEquals("lokal", Files.readString(into.resolve("eins.txt")));
        answer = text("conflict.replace");
        run(() -> window.downloadSelected());
        idle();
        assertEquals("eins", Files.readString(into.resolve("eins.txt")));
        answer = null;

        // up, a file and a folder, into the folder shown
        Path mine = home.resolve("mine");
        file(mine.resolve("Bilder/2026"), "b.jpg", "bild");
        file(mine, "c.txt", "c");
        run(() -> window.upload(List.of(mine.resolve("Bilder"), mine.resolve("c.txt"))));
        idle();
        until("listed", () -> window.items.size() == 4);
        assertEquals("bild", Files.readString(server.resolve("Daten/Bilder/2026/b.jpg")));
        assertEquals(List.of("Bilder", "Ordner", "c.txt", "eins.txt"), names());
        run(() -> window.transfersPane.refresh());
        assertEquals(text("transfers.done", "1 B"), get(() -> window.transfersPane.describe(
                window.transfersPane.items.stream().filter(t -> t.name().equals("c.txt")).findFirst().orElseThrow())));
        picture("06-transfers");
        run(() -> window.transfers.clearFinished());
        until("cleared", () -> window.transfersPane.items.isEmpty());
    }

    private boolean transfersAll(Transfer.State state) {
        return transfers.all().stream().allMatch(t -> t.state() == state);
    }

    @Test
    public void aFileThatCannotBeTakenWaitsForTheUser() throws Exception {
        file(server.resolve("Daten"), "weg.txt", "x");
        connect(connection("NAS", "Daten", ""));
        Files.delete(server.resolve("Daten/weg.txt"));
        folderChosen = home;
        select("weg.txt");
        run(() -> window.downloadSelected());
        idle();
        Transfer t = transfers.all().get(0);
        assertEquals(Transfer.State.FAILED, t.state());
        run(() -> window.transfersPane.refresh());
        assertEquals(text("transfers.failed", text("failure.MISSING")), get(() -> window.transfersPane.describe(t)));
        assertEquals(Texts.count("transfers.summaryFailed", 1), get(() -> window.transfersPane.summary.getText()));
    }

    @Test
    public void filesAreOpenedWithTheSystemsApp() throws Exception {
        file(server.resolve("Daten"), "brief.txt", "Hallo");
        connect(connection("NAS", "Daten", ""));
        run(() -> window.open(window.items.get(0)));
        idle();
        assertEquals(1, shown.size());
        assertEquals("Hallo", Files.readString(shown.get(0)));
        assertTrue(shown.get(0).startsWith(data.resolve("open")));
    }

    @Test
    public void searchFindsInAllFoldersBelow() throws Exception {
        file(server.resolve("Daten/a"), "Rechnung-1.pdf", "x");
        file(server.resolve("Daten/b/c"), "rechnung-2.PDF", "x");
        file(server.resolve("Daten"), "notiz.txt", "x");
        connect(connection("NAS", "Daten", ""));
        run(() -> window.search("rechnung*.pdf"));
        idle();
        until("found", () -> window.items.size() == 2);
        assertEquals(List.of("a/Rechnung-1.pdf", "b/c/rechnung-2.PDF"),
                get(() -> window.items.stream().map(e -> e.path()).sorted().toList()));
        assertEquals(text("search.done", "rechnung*.pdf", "2"), get(() -> window.banner.getText()));
        picture("07-search");
        run(() -> window.goUp()); // ends the search
        idle();
        assertNull(get(() -> window.searching));
        assertEquals(List.of("a", "b", "notiz.txt"), names());
    }

    @Test
    public void connectionsAreExportedAndImported() throws Exception {
        connection("NAS Daten", "Daten", "anna");
        connection("Gast", "Public", "");
        savedAs = home.resolve("sambalite-connections.json");
        fillers.add(d -> { }); // all, without users
        run(() -> Exchange.exportFile(window));
        String written = Files.readString(savedAs);
        assertFalse(written.contains("anna"));
        assertFalse(written.contains(PASSWORD));
        assertTrue(written.contains("\"guest\": true"));

        // On another computer: the guest is there already, the other one needs credentials.
        for (Connection c : connections.all()) {
            if (c.user().isEmpty()) {
                continue;
            }
            connections.remove(c.id());
        }
        run(() -> window.reloadConnections());
        fileChosen = savedAs;
        fillers.add(d -> picture("08-import", d));
        run(() -> Exchange.importFile(window));
        assertEquals(Texts.count("import.done", 1), message());
        List<Connection> all = connections.all();
        assertEquals(2, all.size());
        Connection imported = all.get(1);
        assertTrue(imported.credentialsNeeded());
        assertTrue(imported.incomplete());

        // Opening it asks for what is missing.
        fillers.add(d -> {
            ConnectionDialog c = (ConnectionDialog) d;
            assertEquals(text("connection.needed"), c.message.getText());
            c.user.setText("bernd");
            c.password.setText(PASSWORD);
        });
        run(() -> window.connect(imported));
        idle();
        Connection done = connections.get(imported.id());
        assertFalse(done.credentialsNeeded());
        assertEquals("bernd", done.user());
        assertTrue(get(() -> window.remote) != null);
    }

    @Test
    public void notAConnectionFileIsRefused() throws Exception {
        fileChosen = file(home, "x.json", "[1, 2]");
        run(() -> Exchange.importFile(window));
        assertEquals(text("import.refused.NOT_A_CONNECTION_FILE"), message());
    }

    @Test
    public void theQueueGoesOnAfterARestart() throws Exception {
        Connection c = connection("NAS", "Daten", "");
        file(server.resolve("Daten"), "a.txt", "aaa");
        transfers.add(List.of(Transfer.of(c.id(), false, "a.txt", home.resolve("a.txt").toString(), 3, false)));
        idle();
        run(() -> window.stage.close());
        transfers.close();
        start();
        assertEquals(1, (int) get(() -> window.transfersPane.items.size()));
        assertEquals("aaa", Files.readString(home.resolve("a.txt")));
    }

    @Test
    public void namesThatServersRefuseAreCaught() {
        assertNull(Names.problem("Bericht 2026.pdf"));
        assertTrue(Names.problem("a/b") != null);
        assertTrue(Names.problem("CON.txt") != null);
        assertTrue(Names.problem("ende.") != null);
        assertTrue(Names.problem("..") != null);
        assertTrue(Names.problem("x.abcd1234.sambalite-part") != null);
    }

    @Test
    public void darkLooksToo() throws Exception {
        file(server.resolve("Daten/Ordner"), "x.txt", "x");
        file(server.resolve("Daten"), "Bericht.pdf", "x".repeat(123_456));
        connect(connection("NAS", "Daten", "anna"));
        run(() -> {
            window.settings.set("looks", "dark");
            window.stage.getScene().getRoot().pseudoClassStateChanged(
                    javafx.css.PseudoClass.getPseudoClass("dark"), true);
        });
        picture("09-dark");
    }

    @Test
    public void aRightClickOpensTheMenuOfWhatIsUnderIt() throws Exception {
        file(server.resolve("Daten/Ordner"), "x.txt", "x");
        connect(connection("NAS", "Daten", ""));
        run(() -> { // a menu needs a window on the screen; this one cannot be seen
            window.stage.setOpacity(0);
            window.stage.show();
        });
        select("Ordner");
        javafx.scene.control.ContextMenu menu = get(() -> rightClick(window.table));
        assertTrue("no menu", menu != null && get(() -> menu.isShowing()));
        assertTrue(get(() -> menu.getItems().stream().anyMatch(i -> text("menu.download").equals(i.getText()))));
        picture("10-menu");
        run(menu::hide);
        assertTrue(get(() -> {
            javafx.scene.control.ContextMenu m = rightClick(window.connectionList);
            boolean showing = m != null && m.isShowing();
            if (m != null) {
                m.hide();
            }
            return showing;
        }));
        folderChosen = home;
        select("Ordner");
        run(() -> window.downloadSelected());
        idle();
        until("shown", () -> !window.transfersPane.items.isEmpty());
        run(() -> window.transfersPane.table.getSelectionModel().select(0));
        assertTrue(get(() -> {
            javafx.scene.control.ContextMenu m = rightClick(window.transfersPane.table);
            boolean showing = m != null && m.isShowing();
            if (m != null) {
                m.hide();
            }
            return showing;
        }));
    }

    /** As a right click, or a click with two fingers, in the middle of a control. */
    private static javafx.scene.control.ContextMenu rightClick(javafx.scene.control.Control c) {
        javafx.geometry.Point2D local = new javafx.geometry.Point2D(c.getWidth() / 2, 40);
        javafx.geometry.Point2D screen = c.localToScreen(local);
        javafx.scene.input.PickResult pick = new javafx.scene.input.PickResult(c, local.getX(), local.getY());
        javafx.event.Event.fireEvent(c, new javafx.scene.input.ContextMenuEvent(
                javafx.scene.input.ContextMenuEvent.CONTEXT_MENU_REQUESTED, local.getX(), local.getY(),
                screen.getX(), screen.getY(), false, pick));
        return c.getContextMenu();
    }
}
