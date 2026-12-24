package de.schliweb.sambalite.desktop.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** The sync's rules, with a folder of this computer posing as the share. */
public class SyncTest {

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path data;
    private Path here;
    private Path share;
    private Remote remote;
    private static final long HOUR = 3_600_000;
    private final long then = System.currentTimeMillis() / 1000 * 1000 - 10 * HOUR;

    @Before
    public void setUp() throws IOException {
        data = temporary.newFolder("data").toPath();
        here = temporary.newFolder("here").toPath();
        share = temporary.newFolder("share").toPath();
        remote = new FolderRemote(share);
    }

    private static Path write(Path p, String text, long modified) throws IOException {
        Files.createDirectories(p.getParent());
        Files.writeString(p, text);
        Files.setLastModifiedTime(p, FileTime.fromMillis(modified));
        return p;
    }

    private static String read(Path p) throws IOException {
        return Files.readString(p, StandardCharsets.UTF_8);
    }

    private static long time(Path p) throws IOException {
        return Files.getLastModifiedTime(p).toMillis();
    }

    private Sync sync(Sync.Direction d, boolean mirror, boolean trash) {
        Sync s = Sync.of("c", here.toString(), "Backup/Fotos", d);
        return new Sync(s.id(), "c", here.toString(), "Backup/Fotos", d, 60, true, mirror, trash);
    }

    private Sync.Run run(Sync s) throws IOException {
        return Syncer.run(s, remote, SyncState.load(data, s.id()), () -> false, null);
    }

    private Path there(String rel) {
        return share.resolve("Backup/Fotos").resolve(rel);
    }

    private static long count(Path root) throws IOException {
        try (Stream<Path> all = Files.walk(root)) {
            return all.filter(Files::isRegularFile).count();
        }
    }

    @Test
    public void upMakesTheFoldersAndKeepsTheTimes() throws IOException {
        write(here.resolve("a.txt"), "a", then);
        write(here.resolve("Urlaub/b.txt"), "bb", then + HOUR);
        Files.createDirectories(here.resolve("leer"));
        Sync s = sync(Sync.Direction.UP, false, true);

        Sync.Run r = run(s);
        assertTrue(r.toString(), r.whole());
        assertEquals(2, r.uploaded());
        assertEquals("bb", read(there("Urlaub/b.txt")));
        assertEquals(then + HOUR, time(there("Urlaub/b.txt")));
        assertTrue(Files.isDirectory(there("leer")));

        Sync.Run again = run(s);
        assertEquals(0, again.uploaded());
        assertEquals(0, again.downloaded());
        assertTrue(again.lines().isEmpty());
    }

    @Test
    public void downBringsWhatIsNewAndWhatWasPutBackFromABackup() throws IOException {
        write(there("x/1.txt"), "eins", then);
        Sync s = sync(Sync.Direction.DOWN, false, true);
        assertEquals(1, run(s).downloaded());
        assertEquals("eins", read(here.resolve("x/1.txt")));
        assertEquals(then, time(here.resolve("x/1.txt")));

        // an older version is put back on the share: changed there only, so it comes down
        write(there("x/1.txt"), "alt", then - 5 * HOUR);
        Sync.Run r = run(s);
        assertEquals(1, r.downloaded());
        assertEquals("alt", read(here.resolve("x/1.txt")));

        // changed here only: a one-way sync from the share leaves it alone
        write(here.resolve("x/1.txt"), "meins", then + 2 * HOUR);
        assertEquals(0, run(s).downloaded());
        assertEquals("meins", read(here.resolve("x/1.txt")));
    }

    @Test
    public void bothWaysTheNewerWinsAndNothingIsDeleted() throws IOException {
        write(here.resolve("hier.txt"), "hier", then);
        write(there("dort.txt"), "dort", then);
        write(here.resolve("beide.txt"), "alt", then);
        Sync s = sync(Sync.Direction.BOTH, true, true); // mirror means nothing both ways
        Sync.Run first = run(s);
        assertEquals(2, first.uploaded());
        assertEquals(1, first.downloaded());
        assertEquals("dort", read(here.resolve("dort.txt")));
        assertEquals("hier", read(there("hier.txt")));

        write(here.resolve("beide.txt"), "neu hier", then + HOUR);
        write(there("dort.txt"), "neu dort", then + HOUR);
        Sync.Run second = run(s);
        assertEquals(1, second.uploaded());
        assertEquals(1, second.downloaded());
        assertEquals("neu hier", read(there("beide.txt")));
        assertEquals("neu dort", read(here.resolve("dort.txt")));

        // changed on both sides: the newer one wins
        write(here.resolve("beide.txt"), "hier später", then + 3 * HOUR);
        write(there("beide.txt"), "dort früher", then + 2 * HOUR);
        run(s);
        assertEquals("hier später", read(there("beide.txt")));

        // gone here: both ways, it comes back
        Files.delete(here.resolve("hier.txt"));
        Sync.Run r = run(s);
        assertEquals(0, r.removed());
        assertEquals("hier", read(here.resolve("hier.txt")));
    }

    @Test
    public void aMirrorPutsWhatIsGoneIntoTheTrashAndTakesEmptyFoldersAway() throws IOException {
        write(here.resolve("bleibt.txt"), "1", then);
        write(here.resolve("Alt/weg.txt"), "2", then);
        write(here.resolve("Alt/Tiefer/auch.txt"), "3", then);
        Sync s = sync(Sync.Direction.UP, true, true);
        assertEquals(3, run(s).uploaded());

        Files.delete(here.resolve("Alt/Tiefer/auch.txt"));
        Files.delete(here.resolve("Alt/weg.txt"));
        Files.delete(here.resolve("Alt/Tiefer"));
        Files.delete(here.resolve("Alt"));
        write(there("nur-dort.txt"), "fremd", then); // never synced: not the mirror's to remove
        Sync.Run r = run(s);
        assertTrue(r.toString(), r.whole());
        assertEquals(2, r.removed());
        assertFalse(Files.exists(there("Alt")));
        assertTrue(Files.exists(there("nur-dort.txt")));
        Path trash;
        try (Stream<Path> stamps = Files.list(there(Syncer.TRASH))) {
            trash = stamps.findFirst().orElseThrow();
        }
        assertEquals("2", read(trash.resolve("Alt/weg.txt")));
        assertEquals("3", read(trash.resolve("Alt/Tiefer/auch.txt")));

        // the trash is not passed on, nor taken for gone
        Sync.Run again = run(s);
        assertEquals(0, again.removed());
        assertEquals(0, again.uploaded());
        assertFalse(Files.exists(here.resolve(Syncer.TRASH)));
    }

    @Test
    public void aMirrorDownDeletesHereWithoutTrashWhenSoChosen() throws IOException {
        write(there("a.txt"), "a", then);
        write(there("b.txt"), "b", then);
        Sync s = sync(Sync.Direction.DOWN, true, false);
        run(s);
        Files.delete(there("a.txt"));
        Sync.Run r = run(s);
        assertEquals(1, r.removed());
        assertFalse(Files.exists(here.resolve("a.txt")));
        assertTrue(Files.exists(here.resolve("b.txt")));
        assertFalse(Files.exists(here.resolve(Syncer.TRASH)));
    }

    @Test
    public void aMirrorDoesNotEmptyTheTargetWhenTheSourceLooksEmptyOrMostIsGone() throws IOException {
        for (int i = 0; i < 150; i++) {
            write(here.resolve("f" + i + ".txt"), "x" + i, then);
        }
        Sync s = sync(Sync.Direction.UP, true, false);
        assertEquals(150, run(s).uploaded());

        // a folder that looks empty, as an unplugged disk: nothing goes
        try (Stream<Path> all = Files.list(here)) {
            for (Path p : all.toList()) {
                Files.delete(p);
            }
        }
        Sync.Run empty = run(s);
        assertEquals("empty", empty.held());
        assertEquals(150, count(there("")));

        // 120 of 150 gone: more than 100, and more than half
        for (int i = 0; i < 30; i++) {
            write(here.resolve("f" + i + ".txt"), "x" + i, then);
        }
        Sync.Run most = run(s);
        assertEquals("tooMany", most.held());
        assertEquals(0, most.removed());
        assertEquals(150, count(there("")));

        // 60 of 150 gone: fine
        for (int i = 30; i < 90; i++) {
            write(here.resolve("f" + i + ".txt"), "x" + i, then);
        }
        Sync.Run some = run(s);
        assertNull(some.held());
        assertEquals(60, some.removed());
        assertEquals(90, count(there("")));
    }

    @Test
    public void namesTheShareCannotTakeAndTheSystemsOwnFilesAreLeftOut() throws IOException {
        write(here.resolve(".DS_Store"), "mac", then);
        write(here.resolve("._foto.jpg"), "mac", then);
        // Windows itself takes no such name, so there the case cannot come up
        boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
        if (!windows) {
            write(here.resolve("Was?.txt"), "?", then);
        }
        write(here.resolve("gut.txt"), "gut", then);
        Sync.Run r = run(sync(Sync.Direction.UP, false, true));
        assertEquals(1, r.uploaded());
        assertEquals(windows ? 0 : 1, r.failed());
        if (!windows) {
            assertEquals(Sync.Action.BAD_NAME, r.lines().stream().filter(l -> l.action() != Sync.Action.UPLOADED)
                    .findFirst().orElseThrow().action());
        }
        assertEquals(1, count(there("")));
    }

    @Test
    public void namesAsMacOsWritesThemMeetTheirShareTwin() throws IOException {
        String composed = "Müller.txt";
        String decomposed = Normalizer.normalize(composed, Normalizer.Form.NFD);
        write(there(composed), "m", then);
        write(here.resolve(decomposed), "m", then);
        Sync s = sync(Sync.Direction.BOTH, false, true);
        Sync.Run r = run(s);
        assertEquals(0, r.uploaded());
        assertEquals(0, r.downloaded());
        try (Stream<Path> all = Files.list(here)) {
            assertEquals(1, all.count());
        }
    }

    @Test
    public void whenTheConnectionGoesTheRunEndsInsteadOfFailingEachFile() throws IOException {
        for (int i = 0; i < 50; i++) {
            write(here.resolve("f" + i + ".txt"), "x", then);
        }
        AtomicInteger calls = new AtomicInteger();
        remote = new FolderRemote(share) {
            @Override
            public java.io.OutputStream write(String path, boolean append) throws IOException {
                if (calls.incrementAndGet() > 5) {
                    throw new java.net.SocketTimeoutException("gone");
                }
                return super.write(path, append);
            }
        };
        Sync.Run r = run(sync(Sync.Direction.UP, false, true));
        assertEquals("TIMEOUT", r.problem());
        assertEquals(5, r.uploaded());
        assertEquals(0, r.failed());

        // the next run goes on where it stopped
        remote = new FolderRemote(share);
        Sync.Run next = run(sync(Sync.Direction.UP, false, true));
        assertEquals(45, next.uploaded());
    }

    @Test
    public void aMissingFolderHereIsSaidAndNothingElseHappens() throws IOException {
        Sync s = new Sync("id", "c", here.resolve("nicht-da").toString(), "x", Sync.Direction.DOWN, 60, true, true,
                true);
        write(share.resolve("x/a.txt"), "a", then);
        Sync.Run r = run(s);
        assertEquals("MISSING", r.problem());
        assertEquals(0, r.downloaded());
    }

    @Test
    public void syncsRunWhenAskedAndByTimeAndRememberTheirLastRun() throws Exception {
        write(here.resolve("a.txt"), "a", then);
        Sync s = new Sync("one", "c", here.toString(), "Ziel", Sync.Direction.UP, 0, true, false, true);
        try (Syncs syncs = new Syncs(data, id -> remote)) {
            syncs.start();
            syncs.put(s);
            Thread.sleep(300);
            assertNull("only when asked: not by itself", syncs.last("one"));
            syncs.runNow("one");
            long until = System.currentTimeMillis() + 10_000;
            while (syncs.last("one") == null && System.currentTimeMillis() < until) {
                Thread.sleep(20);
            }
            assertEquals(1, syncs.last("one").uploaded());

            // every hour: the first run is at once
            Sync timed = new Sync("two", "c", here.toString(), "Ziel2", Sync.Direction.UP, 60, true, false, true);
            syncs.put(timed);
            until = System.currentTimeMillis() + 10_000;
            while (syncs.last("two") == null && System.currentTimeMillis() < until) {
                Thread.sleep(20);
            }
            assertNotNull(syncs.last("two"));
            assertTrue(syncs.next("two") > System.currentTimeMillis() + 59 * 60_000L);
        }
        try (Syncs again = new Syncs(data, id -> remote)) {
            assertEquals(2, again.all().size());
            assertEquals(1, again.last("one").uploaded());
            assertTrue(Files.exists(data.resolve("sync/one.json")));
            again.remove("one");
            assertFalse(Files.exists(data.resolve("sync/one.json")));
            assertEquals(List.of("two"), again.all().stream().map(Sync::id).toList());
        }
    }

    @Test
    public void aRunCanBeStopped() throws Exception {
        for (int i = 0; i < 20; i++) {
            write(here.resolve("f" + i + ".txt"), "x", then);
        }
        AtomicInteger n = new AtomicInteger();
        Sync.Run r = Syncer.run(sync(Sync.Direction.UP, false, true), remote,
                SyncState.load(data, "s"), () -> n.get() >= 3, (path, done) -> n.incrementAndGet());
        assertEquals("CANCELLED", r.problem());
        assertTrue(r.uploaded() <= 3);
    }

    @Test
    public void anotherFolderHereStartsAfreshAndDeletesNothingThere() throws Exception {
        Path other = temporary.newFolder("anders").toPath();
        write(here.resolve("a.txt"), "a", then);
        write(here.resolve("b.txt"), "b", then);
        write(other.resolve("c.txt"), "c", then);
        Sync s = new Sync("m", "c", here.toString(), "Ziel", Sync.Direction.UP, 0, true, true, false);
        try (Syncs syncs = new Syncs(data, id -> remote)) {
            syncs.start();
            syncs.put(s);
            syncs.runNow("m");
            long until = System.currentTimeMillis() + 10_000;
            while (syncs.last("m") == null && System.currentTimeMillis() < until) {
                Thread.sleep(20);
            }
            assertEquals(2, syncs.last("m").uploaded());

            // the same sync, now for another folder here: what was known of the first is not gone
            syncs.put(new Sync("m", "c", other.toString(), "Ziel", Sync.Direction.UP, 0, true, true, false));
            assertNull("what the old folder did is not this one's", syncs.last("m"));
            syncs.runNow("m");
            until = System.currentTimeMillis() + 10_000;
            while (syncs.last("m") == null && System.currentTimeMillis() < until) {
                Thread.sleep(20);
            }
            assertEquals(0, syncs.last("m").removed());
            assertTrue(Files.exists(share.resolve("Ziel/a.txt")));
            assertTrue(Files.exists(share.resolve("Ziel/b.txt")));
            assertTrue(Files.exists(share.resolve("Ziel/c.txt")));

            // only the interval changed: what it knows stays
            syncs.put(new Sync("m", "c", other.toString(), "Ziel", Sync.Direction.UP, 60, true, true, false));
            assertNotNull(syncs.last("m"));
            assertEquals(Set.of("c.txt"), SyncState.load(data, "m").paths());
        }
    }

    @Test
    public void aFilePutBackFromABackupHereGoesUpThoughItIsOlder() throws IOException {
        for (Sync.Direction d : List.of(Sync.Direction.UP, Sync.Direction.BOTH)) {
            write(here.resolve("bericht.txt"), "neu", then);
            Sync s = sync(d, false, true);
            assertEquals(d.toString(), 1, run(s).uploaded());

            // yesterday's version, put back here: changed here only
            write(here.resolve("bericht.txt"), "gestern", then - 5 * HOUR);
            Sync.Run r = run(s);
            assertEquals(d.toString(), 1, r.uploaded());
            assertEquals(d.toString(), 0, r.downloaded());
            assertEquals("gestern", read(there("bericht.txt")));
            assertEquals("gestern", read(here.resolve("bericht.txt")));
            Files.delete(here.resolve("bericht.txt"));
            Files.delete(there("bericht.txt"));
        }
    }

    @Test
    public void bothWaysAFilePutBackFromABackupOnTheShareComesDown() throws IOException {
        write(here.resolve("bericht.txt"), "neu", then);
        Sync s = sync(Sync.Direction.BOTH, false, true);
        assertEquals(1, run(s).uploaded());

        write(there("bericht.txt"), "gestern", then - 5 * HOUR);
        Sync.Run r = run(s);
        assertEquals(0, r.uploaded());
        assertEquals(1, r.downloaded());
        assertEquals("gestern", read(here.resolve("bericht.txt")));
    }

    @Test
    public void theStateOfOtherFoldersIsAsNone() throws IOException {
        write(here.resolve("a.txt"), "a", then);
        Sync s = sync(Sync.Direction.UP, true, false);
        SyncState state = SyncState.load(data, s);
        state.put("a.txt", 1, then, 1, then);
        state.save();

        assertEquals(Set.of("a.txt"), SyncState.load(data, s).paths());
        Sync moved = new Sync(s.id(), "c", here.resolve("x").toString(), "Backup/Fotos", s.direction(), 60, true,
                true, false);
        assertTrue(SyncState.load(data, moved).paths().isEmpty());
    }

    @Test
    public void aMirrorTakesAwayAFolderOfTheShareOnlyIfItIsEmpty() throws IOException {
        Files.createDirectories(there("alt"));
        write(there("alt/neu.jpg"), "x", then);
        try {
            remote.deleteEmptyFolder("Backup/Fotos/alt");
            org.junit.Assert.fail("not empty");
        } catch (java.nio.file.DirectoryNotEmptyException expected) {
            // stays
        }
        assertTrue(Files.exists(there("alt/neu.jpg")));
        Files.delete(there("alt/neu.jpg"));
        remote.deleteEmptyFolder("Backup/Fotos/alt");
        assertFalse(Files.exists(there("alt")));
    }

    @Test
    public void aMirrorDoesNotDeleteAFolderPutWhereAFileWas() throws IOException {
        write(here.resolve("a.txt"), "a", then);
        Sync s = sync(Sync.Direction.UP, true, false);
        run(s);
        Files.delete(here.resolve("a.txt"));
        Files.delete(there("a.txt"));
        write(there("a.txt/drin.txt"), "d", then);

        run(s);

        assertTrue(Files.exists(there("a.txt/drin.txt")));
    }

    @Test
    public void theStateOfAnotherServerIsAsNone() throws IOException {
        Sync s = sync(Sync.Direction.UP, true, false);
        SyncState state = SyncState.load(data, s, "nas:445/Data/");
        state.put("a.txt", 1, then, 1, then);
        state.save();

        assertEquals(Set.of("a.txt"), SyncState.load(data, s, "nas:445/Data/").paths());
        assertTrue(SyncState.load(data, s, "neu:445/Data/").paths().isEmpty());
    }

    @Test
    public void aMirrorFromTheShareDeletesAFileWhoseNameIsDecomposedHere() throws IOException {
        String nfd = Normalizer.normalize("Bücher.txt", Normalizer.Form.NFD);
        write(there(nfd), "b", then);
        write(there("bleibt.txt"), "x", then); // an empty share holds a mirror back
        Sync s = sync(Sync.Direction.DOWN, true, false);
        assertEquals(2, run(s).downloaded());
        Files.delete(there(nfd));

        run(s);

        try (Stream<Path> all = Files.list(here)) {
            assertEquals(List.of("bleibt.txt"), all.map(p -> p.getFileName().toString()).toList());
        }
    }
}
