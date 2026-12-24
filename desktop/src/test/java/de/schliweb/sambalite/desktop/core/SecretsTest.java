package de.schliweb.sambalite.desktop.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.io.IOException;
import java.util.Locale;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/**
 * The system's own store for passwords, for real: the macOS keychain, Windows DPAPI, the Linux
 * Secret Service. It writes into the user's keychain, under a name of its own, and takes out again
 * what it put in. Runs on the build computers, and elsewhere only with {@code -Psecrets}.
 */
public class SecretsTest {

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    private Secrets system() throws IOException {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (os.contains("mac")) {
            return new Secrets.Keychain("SambaLite-Test");
        }
        if (os.contains("win")) {
            return new Secrets.Dpapi(temporary.newFolder().toPath().resolve("passwords.json"));
        }
        return new Secrets.SecretService("de.schliweb.sambalite.Test");
    }

    @Test
    public void passwordsAreKeptChangedAndRemoved() throws Exception {
        assumeTrue("only with -Psecrets or on a build computer",
                System.getProperty("secrets") != null || System.getenv("CI") != null);
        Secrets s;
        try {
            s = system();
        } catch (IllegalArgumentException e) {
            // A Linux without libsecret: the app keeps passwords in memory there (Secrets.forSystem)
            assumeTrue("no libsecret here: " + e.getMessage(), !isLinux());
            throw e;
        }
        String id = "test-" + UUID.randomUUID();
        String other = "test-" + UUID.randomUUID();
        try {
            assertNull(s.get(id));
            try {
                s.put(id, "erstes");
            } catch (IOException e) {
                // A Linux without a running Secret Service: the app keeps passwords in memory there.
                assumeTrue("no Secret Service here: " + e.getMessage(),
                        System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("mac")
                                || System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win"));
                throw e;
            }
            assertEquals("erstes", s.get(id));
            s.put(id, " Pässwört mit € und 🔑 "); // replaced, not added; spaces belong to it
            assertEquals(" Pässwört mit € und 🔑 ", s.get(id));
            s.put(other, "");
            assertEquals("", s.get(other));
            assertEquals(" Pässwört mit € und 🔑 ", s.get(id));
            String longOne = "x".repeat(4000);
            s.put(id, longOne);
            assertEquals(longOne, s.get(id));
            s.remove(id);
            assertNull(s.get(id));
            assertEquals("", s.get(other));
            s.remove(id); // gone already: no harm
            assertTrue(s.lasting());
        } finally {
            s.remove(id);
            s.remove(other);
        }
        assertNull(s.get(id));
        assertNull(s.get(other));
    }

    @Test
    public void theGuardKeepsWhatTheSystemCannot() throws Exception {
        Secrets broken = new Secrets() {
            @Override public String get(String id) throws IOException { throw new IOException("locked"); }
            @Override public void put(String id, String password) throws IOException { throw new IOException("locked"); }
            @Override public void remove(String id) throws IOException { throw new IOException("locked"); }
            @Override public boolean lasting() { return true; }
        };
        Secrets.Guarded guarded = new Secrets.Guarded(broken);
        assertTrue(guarded.lasting());
        guarded.put("a", "pw");
        assertEquals("pw", guarded.get("a"));
        assertTrue(!guarded.lasting()); // and the app says so
        guarded.remove("a");
        assertNull(guarded.get("a"));
    }

    private static boolean isLinux() {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        return !os.contains("mac") && !os.contains("win");
    }
}
