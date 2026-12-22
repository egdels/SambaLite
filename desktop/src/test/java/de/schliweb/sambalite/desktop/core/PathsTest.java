package de.schliweb.sambalite.desktop.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.file.AccessDeniedException;
import java.nio.file.Path;
import org.junit.Test;

/** Names from a share that lead out of a folder of this computer are refused. */
public class PathsTest {

    private final Path root = Path.of("/tmp/sync").toAbsolutePath();

    @Test
    public void aNameIsOneNameOnly() {
        assertTrue(Paths.isName("Foto 1.jpg"));
        assertTrue(Paths.isName(".hidden"));
        assertTrue(Paths.isName("a..b"));
        for (String bad : new String[] {"", ".", "..", "a/b", "..\\..\\x", "C:x", "a\0b", "a\nb"}) {
            assertFalse(bad, Paths.isName(bad));
        }
    }

    @Test
    public void aPathOfTheShareStaysInsideTheFolder() throws AccessDeniedException {
        assertEquals(root.resolve("a").resolve("b.txt"), Paths.local(root, "a/b.txt"));
        for (String bad : new String[] {"..", "a/../../x", "..\\..\\x", "C:\\Windows\\x", "a/C:x"}) {
            assertThrows(bad, AccessDeniedException.class, () -> Paths.local(root, bad));
        }
    }

    @Test
    public void aPartFileBelongsToItsTargetOnly() {
        String part = Copier.partName("archive.tar", 10, 20);
        assertTrue(Copier.isPartOf(part, "archive.tar"));
        assertFalse(Copier.isPartOf(Copier.partName("archive.tar.gz", 10, 20), "archive.tar"));
        assertFalse(Copier.isPartOf("archive.tar.x.sambalite-part", "archive.tar"));
    }

    @Test
    public void thePartFileOfALongNameStaysWithinTheLimit() {
        String name = "ä".repeat(120) + ".jpg"; // 244 bytes in UTF-8
        String part = Copier.partName(name, 1, 2);
        assertTrue(part.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 255);
        assertTrue(Copier.isPartOf(part, name));
        assertFalse(Copier.isPartOf(part, "ä".repeat(119) + "b.jpg"));
        assertEquals(Copier.partName("kurz.jpg", 1, 2).length(), "kurz.jpg".length() + 24);
    }
}
