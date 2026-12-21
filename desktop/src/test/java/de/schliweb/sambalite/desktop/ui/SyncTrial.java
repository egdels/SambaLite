package de.schliweb.sambalite.desktop.ui;

import static de.schliweb.sambalite.desktop.ui.Texts.text;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import de.schliweb.sambalite.desktop.core.Connection;
import de.schliweb.sambalite.desktop.core.Sync;
import de.schliweb.sambalite.desktop.core.Syncer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javafx.scene.control.MenuItem;
import org.junit.Test;

/** A folder of the share is synced with one here: set up from the list, run, changed, removed. */
public class SyncTrial extends Trial {

    /** Waits until the list shows these badges on its synced folders: it is drawn anew a moment later. */
    private void badges(List<String> expected) {
        until("badges " + expected, () -> badges().equals(expected));
    }

    /** The badges shown in the list, of the folders that are synced. */
    private List<String> badges() {
        return get(() -> window.table.lookupAll(".sync-badge").stream().filter(SyncTrial::shownInACell)
                .map(n -> ((javafx.scene.control.Label) n).getText()).toList());
    }

    /** Whether it is part of what a filled cell shows now, and not of a graphic set aside. */
    private static boolean shownInACell(javafx.scene.Node n) {
        javafx.scene.Node graphic = n;
        for (javafx.scene.Parent p = n.getParent(); p != null; graphic = p, p = p.getParent()) {
            if (p instanceof javafx.scene.control.TableCell<?, ?> cell) {
                return cell.getItem() != null && cell.getGraphic() == graphic;
            }
        }
        return false;
    }

    private Sync only() {
        until("one sync", () -> syncs.all().size() == 1);
        return syncs.all().get(0);
    }

    @Test
    public void aFolderIsSyncedBothWaysThenMirroredThenLetGo() throws Exception {
        Path daten = server.resolve("Daten");
        file(daten.resolve("Fotos"), "dort.txt", "vom Server");
        Path mine = home.resolve("Bilder");
        file(mine, "hier.txt", "von hier");
        Connection c = connection("NAS", "Daten", "");
        connect(c);
        SyncWindow w = get(() -> window.syncWindow());
        run(() -> { // cells come with a window on the screen; these cannot be seen
            window.stage.setOpacity(0);
            window.stage.show();
            w.stage.setOpacity(0);
        });
        select("Fotos");
        folderChosen = mine;
        fillers.add(d -> {
            SyncDialog s = (SyncDialog) d;
            // where on the server is where the user is: not asked
            assertEquals("NAS: /Fotos", s.there.getText());
            assertTrue("no folder here yet", d.getDialogPane().lookupButton(SyncDialog.SAVE).isDisabled());
            s.choose.fire();
            assertEquals(mine.toString(), s.local.getText());
            assertEquals(Sync.Direction.BOTH, s.direction.getValue());
            assertTrue("no mirror both ways", s.mirror.isDisabled());
            picture("20-sync-dialog", d);
        });
        MenuItem item = get(() -> window.contextItems().stream()
                .filter(i -> text("menu.syncFolder").equals(i.getText())).findFirst().orElseThrow());
        run(item::fire);
        idle();
        assertTrue(fillers.isEmpty());

        // every hour, so the first run is at once
        String id = only().id();
        until("synced", () -> syncs.last(id) != null);
        assertEquals("vom Server", Files.readString(mine.resolve("dort.txt")));
        assertEquals("von hier", Files.readString(daten.resolve("Fotos/hier.txt")));
        until("said", () -> get(() -> w.says(id)).endsWith(text("sync.up.one") + ", " + text("sync.down.one")));
        // the folder is marked in the list, both ways, with a word on where to
        badges(List.of("⇅"));
        String tip = get(() -> window.table.lookupAll(".table-cell").stream()
                .filter(n -> n instanceof javafx.scene.control.TableCell<?, ?> cell && cell.getTooltip() != null)
                .map(n -> ((javafx.scene.control.TableCell<?, ?>) n).getTooltip().getText()).findFirst().orElse(""));
        assertEquals(text("sync.tip", mine.toString(), text("sync.direction.both")), tip);
        picture("24-synced-folder");
        run(() -> window.showThumbnails(0));
        badges(List.of("⇅"));
        picture("25-synced-folder-small");
        run(() -> window.showThumbnails(64));
        List<String> log = get(() -> w.logLines(id));
        assertTrue(log.toString(), log.contains("↑  hier.txt") && log.contains("↓  dort.txt"));
        idle();
        picture("21-syncs", get(() -> w.stage.getScene().snapshot(null)));

        // synced already: the menu offers its sync to change, and opening it makes no second one
        select("Fotos");
        MenuItem again = get(() -> window.contextItems().stream()
                .filter(i -> text("menu.syncEdit").equals(i.getText())).findFirst().orElse(null));
        assertTrue("edit offered", again != null);
        assertTrue(get(() -> window.contextItems().stream().noneMatch(i -> text("menu.syncFolder").equals(i.getText()))));
        fillers.add(d -> {
            assertEquals(text("sync.edit"), d.getTitle());
            assertEquals(mine.toString(), ((SyncDialog) d).local.getText());
            throw new Cancel();
        });
        run(again::fire);
        idle();
        assertTrue(fillers.isEmpty());
        // "New…" while in the synced folder does the same
        fillers.add(d -> {
            assertEquals(text("sync.edit"), d.getTitle());
            throw new Cancel();
        });
        run(() -> w.add(c, "Fotos"));
        idle();
        assertTrue(fillers.isEmpty());
        assertEquals(1, syncs.all().size());

        // now one way up, as a mirror: what goes here goes there, into the trash
        fillers.add(d -> {
            SyncDialog s = (SyncDialog) d;
            s.direction.setValue(Sync.Direction.UP);
            assertFalse(s.mirror.isDisabled());
            assertTrue("no trash without mirror", s.trash.isDisabled());
            s.mirror.setSelected(true);
            assertFalse(s.trash.isDisabled());
            assertTrue(s.trash.isSelected());
            picture("22-sync-mirror", d);
        });
        run(() -> w.table.getSelectionModel().select(0));
        run(w.edit::fire);
        idle();
        assertTrue(only().mirrors());
        badges(List.of("↑"));
        Files.delete(mine.resolve("hier.txt"));
        long before = syncs.last(id).ended();
        run(w.now::fire);
        until("mirrored", () -> syncs.last(id).ended() > before && !syncs.status(id).running());
        assertEquals(1, syncs.last(id).removed());
        assertFalse(Files.exists(daten.resolve("Fotos/hier.txt")));
        try (var stamps = Files.list(daten.resolve("Fotos").resolve(Syncer.TRASH))) {
            assertEquals("von hier", Files.readString(stamps.findFirst().orElseThrow().resolve("hier.txt")));
        }
        assertTrue(get(() -> w.logLines(id)).contains(text("sync.line.trashed", "hier.txt")));

        // let go: the files stay
        run(w.remove::fire);
        idle();
        assertTrue(syncs.all().isEmpty());
        assertTrue(get(() -> w.table.getItems().isEmpty()));
        badges(List.of());
        assertTrue(Files.exists(mine.resolve("dort.txt")));
        assertTrue(Files.exists(daten.resolve("Fotos/dort.txt")));
        picture("23-syncs-empty", get(() -> w.stage.getScene().snapshot(null)));
    }

    @Test
    public void withoutAnOpenConnectionItSaysWhereToGoFirst() throws Exception {
        connection("NAS", "Daten", "");
        SyncWindow w = get(() -> window.syncWindow());
        run(() -> w.add(null, null));
        assertEquals(List.of(text("sync.openFirst")), asked);
        assertTrue(syncs.all().isEmpty());
    }

    @Test
    public void withoutAFolderHereItCannotBeSaved() throws Exception {
        Connection c = connection("NAS", "Daten", "");
        connect(c);
        SyncWindow w = get(() -> window.syncWindow());
        folderChosen = null;
        fillers.add(d -> {
            SyncDialog s = (SyncDialog) d;
            s.local.setText(home.resolve("gibt-es-nicht").toString());
            assertTrue(d.getDialogPane().lookupButton(SyncDialog.SAVE).isDisabled());
            s.local.setText("relativ");
            assertTrue(d.getDialogPane().lookupButton(SyncDialog.SAVE).isDisabled());
            s.local.setText(home.toString());
            assertFalse(d.getDialogPane().lookupButton(SyncDialog.SAVE).isDisabled());
            s.interval.setValue(0); // only by hand: it does not run by itself
        });
        run(() -> w.add(null, null));
        idle();
        Sync s = only();
        assertEquals(0, s.minutes());
        Thread.sleep(300);
        assertEquals(null, syncs.last(s.id()));
        assertEquals(text("sync.state.never"), get(() -> w.says(s.id())));
    }

    @Test
    public void aQuestionFromTheSyncWindowBelongsToIt() throws Exception {
        Connection c = connection("NAS", "Daten", "");
        connect(c);
        SyncWindow w = get(() -> window.syncWindow());
        run(() -> {
            window.stage.setOpacity(0);
            window.stage.show();
            w.stage.setOpacity(0);
            w.show();
        });
        // the sync window is the one in front; which one has the keyboard here depends on the desktop
        run(() -> window.front = () -> w.stage);
        javafx.stage.Window owner = get(() -> {
            javafx.scene.control.Alert a = new javafx.scene.control.Alert(javafx.scene.control.Alert.AlertType.INFORMATION);
            window.dress(a);
            return a.getOwner();
        });
        assertTrue("owned by the sync window, not shown behind it", owner == w.stage);
    }

    @Test
    public void quittingEndsTheAppAlsoWithADialogWaiting() throws Exception {
        java.util.concurrent.atomic.AtomicInteger ended = new java.util.concurrent.atomic.AtomicInteger();
        run(() -> window.quitting = ended::incrementAndGet);
        run(() -> window.quit());
        assertEquals(1, ended.get());
    }
}
