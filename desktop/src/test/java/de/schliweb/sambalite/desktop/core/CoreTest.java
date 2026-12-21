package de.schliweb.sambalite.desktop.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** JSON, paths, the connections kept, the search, and reading mDNS answers. */
public class CoreTest {

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    @Test
    public void jsonReadsAndWritesBack() throws Exception {
        String text = "{\"a\": [1, -2.5, true, false, null, \"x\\\"\\u00e4\\n\"], \"b\": {}}";
        Map<String, Object> m = Json.object(Json.parse(text));
        assertNotNull(m);
        List<?> a = (List<?>) m.get("a");
        assertEquals(new BigDecimal("1"), a.get(0));
        assertEquals(new BigDecimal("-2.5"), a.get(1));
        assertEquals(Boolean.TRUE, a.get(2));
        assertNull(a.get(4));
        assertEquals("x\"ä\n", a.get(5));
        assertEquals(m, Json.parse(Json.write(m)));
        assertEquals("{}\n", Json.write(Map.of()));
    }

    @Test
    public void jsonRefusesWhatIsNot() {
        for (String bad : new String[] {"", "{", "[1,]", "{\"a\" 1}", "01", "1.", "\"a", "tru", "{} x",
                "\"\t\"", "[".repeat(100) + "]".repeat(100)}) {
            try {
                Json.parse(bad);
                fail(bad);
            } catch (Json.FormatException e) {
                // as it should
            }
        }
    }

    @Test
    public void pathsAreWrittenOneWay() {
        assertEquals("a/b", Paths.normal("\\a\\\\b/"));
        assertEquals("", Paths.normal("/"));
        assertEquals("a/b", Paths.join("a", "b"));
        assertEquals("b", Paths.join("", "b"));
        assertEquals("a", Paths.parent("a/b"));
        assertEquals("", Paths.parent("a"));
        assertEquals("b", Paths.name("a/b"));
        assertTrue(Paths.within("a/b", "a"));
        assertFalse(Paths.within("ab", "a"));
        assertTrue(Paths.within("ab", ""));
    }

    @Test
    public void connectionsAreKeptInTheirOrder() throws Exception {
        Path folder = temporary.newFolder().toPath();
        Connections list = new Connections(folder);
        Connection a = Connection.of("A", "nas", 445, "Daten");
        Connection b = Connection.of("B", "nas", 4450, "Fotos").withCredentials("anna", false, false);
        list.put(a);
        list.put(b);
        list.move(b.id(), -1);
        list.put(a.withName("A2"));
        Connections again = new Connections(folder);
        assertEquals(List.of(b, a.withName("A2")), again.all());
        again.remove(b.id());
        assertEquals(1, new Connections(folder).all().size());
        assertFalse(Files.readString(folder.resolve("connections.json")).contains("password"));
    }

    @Test
    public void searchFindsByWildcardsAndText() throws Exception {
        Path root = temporary.newFolder().toPath();
        Files.createDirectories(root.resolve("Fotos/2024"));
        Files.writeString(root.resolve("Fotos/2024/Urlaub.JPG"), "x");
        Files.writeString(root.resolve("Fotos/notes.txt"), "x");
        Files.writeString(root.resolve("Fotos/a.txt.abcd1234" + Copier.PART), "x");
        Files.writeString(root.resolve("liste.txt"), "x");
        FolderRemote remote = new FolderRemote(root);
        assertEquals(List.of("Fotos/2024/Urlaub.JPG"), find(remote, "*.jpg", Search.Kind.ALL, true));
        assertEquals(List.of("liste.txt", "Fotos/notes.txt"), find(remote, "*.txt", Search.Kind.FILES, true));
        assertEquals(List.of("liste.txt"), find(remote, "*.txt", Search.Kind.ALL, false));
        assertEquals(List.of("Fotos/2024"), find(remote, "20?4", Search.Kind.FOLDERS, true));
        assertEquals(List.of("Fotos", "Fotos/notes.txt"), find(remote, "OT", Search.Kind.ALL, true));
        assertEquals(List.of(), find(remote, "2024", Search.Kind.FILES, true));
    }

    private static List<String> find(Remote remote, String query, Search.Kind kind, boolean deep) throws Exception {
        List<String> out = new ArrayList<>();
        new Search(query, kind, deep).run(remote, "", e -> out.add(e.path()), f -> fail(f), () -> false);
        return out;
    }

    @Test
    public void mdnsAnswersAreRead() {
        // An answer as Avahi sends it: PTR, SRV and A with a pointer back to an earlier name.
        ByteBuffer b = ByteBuffer.allocate(512);
        b.put(new byte[] {0, 0, (byte) 0x84, 0, 0, 0, 0, 3, 0, 0, 0, 0});
        int service = b.position();
        name(b, "_smb", "_tcp", "local");
        b.putShort((short) 12).putShort((short) 1).putInt(120);
        int at = b.position();
        b.putShort((short) 0);
        int instance = b.position();
        b.put((byte) 3).put("nas".getBytes()).put((byte) 0xc0).put((byte) service);
        b.putShort(at, (short) (b.position() - at - 2));
        b.put((byte) 0xc0).put((byte) instance);
        b.putShort((short) 33).putShort((short) 0x8001).putInt(120);
        at = b.position();
        b.putShort((short) 0).putShort((short) 0).putShort((short) 0).putShort((short) 4450);
        int host = b.position();
        b.put((byte) 3).put("nas".getBytes()).put((byte) 5).put("local".getBytes()).put((byte) 0);
        b.putShort(at, (short) (b.position() - at - 2));
        b.put((byte) 0xc0).put((byte) host);
        b.putShort((short) 1).putShort((short) 0x8001).putInt(120).putShort((short) 4);
        b.put(new byte[] {(byte) 192, (byte) 168, 1, 20});
        b.flip();
        List<Scan.Record> records = Scan.parse(b);
        assertEquals(new Scan.Record("_smb._tcp.local", 12, "nas._smb._tcp.local", 0), records.get(0));
        assertEquals(new Scan.Record("nas._smb._tcp.local", 33, "nas.local", 4450), records.get(1));
        assertEquals(new Scan.Record("nas.local", 1, "192.168.1.20", 0), records.get(2));
        assertEquals(33, Scan.query().length);
    }

    private static void name(ByteBuffer b, String... labels) {
        for (String l : labels) {
            b.put((byte) l.length()).put(l.getBytes());
        }
        b.put((byte) 0);
    }

    @Test
    public void failuresAreSortedIntoKinds() {
        assertEquals(Failure.MISSING, Failure.of(new java.nio.file.NoSuchFileException("x")));
        assertEquals(Failure.UNREACHABLE, Failure.of(new java.io.IOException(new java.net.ConnectException())));
        assertEquals(Failure.TIMEOUT, Failure.of(new java.net.SocketTimeoutException()));
        assertEquals(Failure.CANCELLED, Failure.of(new Failure.Cancelled()));
        assertEquals(Failure.OTHER, Failure.of(new java.io.IOException("?")));
    }

    @Test
    public void idleConnectionsAreClosedButNotBusyOnes() {
        long now = 1_000_000;
        assertTrue(SmbRemote.idle(now - SmbRemote.IDLE_MS - 1, 0, now));
        assertFalse(SmbRemote.idle(now - SmbRemote.IDLE_MS + 1000, 0, now)); // used a moment ago
        assertFalse(SmbRemote.idle(now - 10 * SmbRemote.IDLE_MS, 1, now)); // a long copy runs on it
    }
}
