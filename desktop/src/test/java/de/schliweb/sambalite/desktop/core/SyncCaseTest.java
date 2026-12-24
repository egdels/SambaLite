package de.schliweb.sambalite.desktop.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * Names that differ in case only, and links: a share that tells cases apart (Samba on a Linux file
 * system) against a folder here that may not, and folders here that lead out of the sync's folder.
 */
public class SyncCaseTest {

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Path data;
    private Path here;
    private Mem share;
    private final long then = System.currentTimeMillis() / 1000 * 1000 - 3_600_000;

    @Before
    public void setUp() throws IOException {
        data = temporary.newFolder("data").toPath();
        here = temporary.newFolder("here").toPath();
        share = new Mem();
    }

    private Sync sync(Sync.Direction d, boolean mirror) {
        return new Sync("s", "c", here.toString(), "", d, 60, true, mirror, false);
    }

    private Sync.Run run(Sync s) throws IOException {
        return Syncer.run(s, share, SyncState.load(data, s, share.where()), () -> false, null);
    }

    @Test
    public void namesOfTheShareThatAreOneFileHereAreLeftOutAndKeptApart() throws IOException {
        share.put("A.txt", "newer", then + 60_000);
        share.put("a.txt", "older", then);

        for (int i = 0; i < 3; i++) {
            Sync.Run r = run(sync(Sync.Direction.BOTH, false));
            assertEquals(1, r.failed());
            assertEquals(Sync.Action.TWINS, r.lines().get(0).action());
            assertEquals("A.txt", r.lines().get(0).path());
            assertEquals("a.txt", r.lines().get(0).detail());
        }
        assertEquals("newer", share.text("A.txt"));
        assertEquals("older", share.text("a.txt"));
    }

    @Test
    public void aMirrorUpDeletesNothingAfterARenameHereThatChangesOnlyTheCase() throws IOException {
        Files.writeString(here.resolve("notes.txt"), "my notes");
        run(sync(Sync.Direction.UP, true));
        assertEquals("my notes", share.text("notes.txt"));
        Files.move(here.resolve("notes.txt"), here.resolve("x.tmp"));
        Files.move(here.resolve("x.tmp"), here.resolve("Notes.txt"));

        Sync.Run r = run(sync(Sync.Direction.UP, true));

        assertEquals(r.lines().toString(), 0, r.removed());
        assertTrue(share.files.toString(), share.text("notes.txt") != null || share.text("Notes.txt") != null);
        assertEquals(0, run(sync(Sync.Direction.UP, true)).removed());
    }

    @Test
    public void aMirrorDownDeletesNothingAfterARenameOnTheShareThatChangesOnlyTheCase()
            throws IOException {
        share.put("report.txt", "the report", then);
        run(sync(Sync.Direction.DOWN, true));
        share.rename("report.txt", "Report.txt", false);

        Sync.Run r = run(sync(Sync.Direction.DOWN, true));

        assertEquals(r.lines().toString(), 0, r.removed());
        try (var all = Files.list(here)) {
            assertEquals(1, all.filter(Files::isRegularFile).count());
        }
    }

    @Test
    public void aMirrorDownDeletesNothingBehindAFolderThatIsALink() throws IOException {
        share.makeFolder("docs");
        share.put("docs/a.txt", "server a", then);
        run(sync(Sync.Direction.DOWN, true));
        Path elsewhere = temporary.newFolder("elsewhere").toPath();
        Files.move(here.resolve("docs"), elsewhere.resolve("docs"));
        Files.writeString(elsewhere.resolve("docs/a.txt"), "edited outside the sync's folder");
        link(here.resolve("docs"), elsewhere.resolve("docs"));
        share.delete("docs/a.txt");

        Sync.Run r = run(sync(Sync.Direction.DOWN, true));

        assertEquals(r.lines().toString(), 0, r.removed());
        assertEquals("edited outside the sync's folder", Files.readString(elsewhere.resolve("docs/a.txt")));
    }

    @Test
    public void aMirrorUpDeletesNothingOnTheShareForAFolderHereThatBecameALink() throws IOException {
        Files.createDirectories(here.resolve("docs"));
        Files.writeString(here.resolve("docs/a.txt"), "a");
        run(sync(Sync.Direction.UP, true));
        assertEquals("a", share.text("docs/a.txt"));
        Path elsewhere = temporary.newFolder("elsewhere").toPath();
        Files.move(here.resolve("docs"), elsewhere.resolve("docs"));
        link(here.resolve("docs"), elsewhere.resolve("docs"));

        Sync.Run r = run(sync(Sync.Direction.UP, true));

        assertEquals(r.lines().toString(), 0, r.removed());
        assertEquals("a", share.text("docs/a.txt"));
    }

    private static void link(Path link, Path target) throws IOException {
        try {
            Files.createSymbolicLink(link, target);
        } catch (UnsupportedOperationException | IOException e) {
            // Windows makes links only with a right ordinary accounts lack
            assumeTrue("no links here: " + e, false);
        }
    }

    /** A share in memory that tells cases apart. */
    static final class Mem implements Remote {
        final Map<String, byte[]> files = new TreeMap<>();
        private final Map<String, Long> times = new HashMap<>();
        private final Set<String> folders = new TreeSet<>(Set.of(""));

        @Override
        public List<Entry> list(String folder) throws IOException {
            String f = Paths.normal(folder);
            if (!folders.contains(f)) {
                throw new NoSuchFileException(f);
            }
            List<Entry> out = new ArrayList<>();
            for (Map.Entry<String, byte[]> e : files.entrySet()) {
                if (Paths.parent(e.getKey()).equals(f)) {
                    out.add(new Entry(e.getKey(), false, e.getValue().length, times.get(e.getKey())));
                }
            }
            for (String d : folders) {
                if (!d.isEmpty() && Paths.parent(d).equals(f)) {
                    out.add(new Entry(d, true, 0, 0));
                }
            }
            return out;
        }

        @Override
        public Entry find(String path) {
            String p = Paths.normal(path);
            if (files.containsKey(p)) {
                return new Entry(p, false, files.get(p).length, times.get(p));
            }
            return folders.contains(p) ? new Entry(p, true, 0, 0) : null;
        }

        @Override
        public void makeFolder(String path) {
            folders.add(Paths.normal(path));
        }

        @Override
        public void delete(String path) {
            files.remove(Paths.normal(path));
            folders.remove(Paths.normal(path));
        }

        @Override
        public void rename(String from, String to, boolean replace) throws IOException {
            String f = Paths.normal(from);
            String t = Paths.normal(to);
            if (files.containsKey(t) && !replace) {
                throw new FileAlreadyExistsException(t);
            }
            files.put(t, files.remove(f));
            times.put(t, times.remove(f));
        }

        @Override
        public InputStream read(String path, long from) {
            byte[] b = files.get(Paths.normal(path));
            return new ByteArrayInputStream(b, (int) from, b.length - (int) from);
        }

        @Override
        public OutputStream write(String path, boolean append) {
            String p = Paths.normal(path);
            ByteArrayOutputStream out = new ByteArrayOutputStream() {
                @Override
                public void close() {
                    files.put(p, toByteArray());
                    times.put(p, System.currentTimeMillis());
                }
            };
            if (append && files.containsKey(p)) {
                out.writeBytes(files.get(p));
            }
            return out;
        }

        @Override
        public void setModified(String path, long modified) {
            times.put(Paths.normal(path), modified);
        }

        @Override
        public String describe() {
            return "memory";
        }

        @Override
        public boolean open() {
            return true;
        }

        @Override
        public void close() {}

        void put(String path, String text, long modified) {
            files.put(path, text.getBytes(StandardCharsets.UTF_8));
            times.put(path, modified);
        }

        String text(String path) {
            byte[] b = files.get(path);
            return b == null ? null : new String(b, StandardCharsets.UTF_8);
        }
    }
}
