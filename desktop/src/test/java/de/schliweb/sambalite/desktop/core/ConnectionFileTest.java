package de.schliweb.sambalite.desktop.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import de.schliweb.sambalite.desktop.core.ConnectionFile.Problem;
import de.schliweb.sambalite.desktop.core.ConnectionFile.Result;
import de.schliweb.sambalite.desktop.core.ConnectionFile.Skip;
import java.util.List;
import org.junit.Test;

/** The same cases as the Android app's ConnectionFileTest: both read and write one format. */
public class ConnectionFileTest {

    @Test
    public void templateWithoutCredentialsNeedsCredentials() throws Exception {
        Result result = ConnectionFile.parse(
                "{\"format\":\"sambalite-connections\",\"version\":1,\"connections\":["
                        + "{\"name\":\"NAS Daten\",\"server\":\"nas.local\",\"port\":4450,"
                        + "\"share\":\"Daten\",\"domain\":\"WORKGROUP\",\"initialPath\":\"/Projekte/2026/\","
                        + "\"encryptData\":true,\"username\":\"\",\"password\":\"\"}]}");
        assertEquals(1, result.entries().size());
        assertTrue(result.skipped().isEmpty());
        assertFalse(result.hasPasswords());
        Connection c = result.entries().get(0).connection();
        assertEquals("NAS Daten", c.name());
        assertEquals("nas.local", c.server());
        assertEquals(4450, c.port());
        assertEquals("Daten", c.share());
        assertEquals("WORKGROUP", c.domain());
        assertEquals("Projekte/2026", c.folder());
        assertTrue(c.encrypt());
        assertFalse(c.sign());
        assertEquals("", c.user());
        assertEquals("", result.entries().get(0).password());
        assertTrue(c.credentialsNeeded());
        assertTrue(c.incomplete());
    }

    @Test
    public void onlyServerIsRequired() throws Exception {
        Connection c = ConnectionFile.parse("{\"connections\":[{\"server\":\"192.168.1.20\"}]}")
                .entries().get(0).connection();
        assertEquals("192.168.1.20", c.name());
        assertEquals(Connection.PORT, c.port());
        assertEquals("", c.share());
        assertEquals("", c.domain());
        assertTrue(c.credentialsNeeded());
    }

    @Test
    public void usernameWithoutPasswordNeedsCredentials() throws Exception {
        Connection c = ConnectionFile.parse("{\"connections\":[{\"server\":\"nas\",\"username\":\"anna\"}]}")
                .entries().get(0).connection();
        assertEquals("anna", c.user());
        assertTrue(c.credentialsNeeded());
    }

    @Test
    public void passwordsAreImportedAndReported() throws Exception {
        Result result = ConnectionFile.parse("{\"connections\":[{\"server\":\"nas\",\"username\":\"scanner\","
                + "\"password\":\" geheim \"},{\"server\":\"other\"}]}");
        assertTrue(result.hasPasswords());
        assertEquals(" geheim ", result.entries().get(0).password()); // spaces may belong to it
        assertEquals("", result.entries().get(1).password());
        assertFalse(result.entries().get(0).connection().credentialsNeeded());
    }

    @Test
    public void guestNeedsNoCredentialsAndDropsAnyGiven() throws Exception {
        Result result = ConnectionFile.parse("{\"connections\":[{\"server\":\"nas\",\"guest\":true,"
                + "\"username\":\"x\",\"password\":\"y\"}]}");
        Connection c = result.entries().get(0).connection();
        assertEquals("", c.user());
        assertTrue(c.guest());
        assertEquals("", result.entries().get(0).password());
        assertFalse(c.credentialsNeeded());
        assertFalse(result.hasPasswords());
    }

    @Test
    public void acceptsWindowsServerNotationAndIpv6() throws Exception {
        Result result = ConnectionFile.parse(
                "{\"connections\":[{\"server\":\"\\\\\\\\nas\"},{\"server\":\"fe80::1\"}]}");
        assertEquals("nas", result.entries().get(0).connection().server());
        assertEquals("fe80::1", result.entries().get(1).connection().server());
        assertEquals("smb://[fe80::1]/", result.entries().get(1).connection().address());
    }

    @Test
    public void nullValuesCountAsMissing() throws Exception {
        var e = ConnectionFile.parse("{\"connections\":[{\"server\":\"nas\",\"username\":null,"
                + "\"password\":null,\"share\":null}]}").entries().get(0);
        assertEquals("", e.connection().user());
        assertEquals("", e.password());
        assertEquals("", e.connection().share());
    }

    @Test
    public void invalidEntriesAreSkippedWithReason() throws Exception {
        Result result = ConnectionFile.parse("{\"connections\":["
                + "{\"name\":\"ohne Server\"},"
                + "{\"name\":\"Pfad\",\"server\":\"nas/share\"},"
                + "{\"server\":\"nas\",\"port\":70000},"
                + "{\"server\":\"nas\",\"port\":\"abc\"},"
                + "{\"server\":\"nas\",\"share\":\"a/b\"},"
                + "\"kein Objekt\","
                + "{\"server\":\"ok\"}]}");
        assertEquals(1, result.entries().size());
        assertEquals("ok", result.entries().get(0).connection().server());
        List<ConnectionFile.Skipped> s = result.skipped();
        assertEquals(6, s.size());
        assertEquals(Skip.MISSING_SERVER, s.get(0).reason());
        assertEquals("ohne Server", s.get(0).name());
        assertEquals(1, s.get(0).position());
        assertEquals(Skip.INVALID_SERVER, s.get(1).reason());
        assertEquals(Skip.INVALID_PORT, s.get(2).reason());
        assertEquals(Skip.INVALID_PORT, s.get(3).reason());
        assertEquals(Skip.INVALID_SHARE, s.get(4).reason());
        assertEquals(Skip.MISSING_SERVER, s.get(5).reason());
        assertNull(s.get(5).name());
    }

    @Test
    public void portAsStringIsAccepted() throws Exception {
        assertEquals(139, ConnectionFile.parse("{\"connections\":[{\"server\":\"nas\",\"port\":\"139\"}]}")
                .entries().get(0).connection().port());
    }

    @Test
    public void byteOrderMarkIsIgnored() throws Exception {
        assertEquals(1, ConnectionFile.parse("﻿{\"connections\":[{\"server\":\"nas\"}]}").entries().size());
    }

    @Test
    public void rejectsNonJson() {
        refused(Problem.NOT_A_CONNECTION_FILE, "server=nas");
        refused(Problem.NOT_A_CONNECTION_FILE, "");
        refused(Problem.NOT_A_CONNECTION_FILE, "[{\"server\":\"nas\"}]");
        refused(Problem.NOT_A_CONNECTION_FILE, "{\"server\":\"nas\"}");
    }

    @Test
    public void rejectsOtherFormatAndNewerVersion() {
        refused(Problem.NOT_A_CONNECTION_FILE, "{\"format\":\"something-else\",\"connections\":[]}");
        refused(Problem.NEWER_VERSION, "{\"format\":\"sambalite-connections\",\"version\":2,\"connections\":[]}");
    }

    @Test
    public void rejectsTooMuch() {
        StringBuilder many = new StringBuilder("{\"connections\":[");
        for (int i = 0; i <= ConnectionFile.MAX_CONNECTIONS; i++) {
            many.append(i > 0 ? "," : "").append("{\"server\":\"nas").append(i).append("\"}");
        }
        refused(Problem.TOO_LARGE, many + "]}");
        refused(Problem.TOO_LARGE, "{\"connections\":[]}" + " ".repeat(ConnectionFile.MAX_CHARS));
    }

    @Test
    public void exportNeverContainsPasswords() throws Exception {
        Connection c = connection("NAS", "nas", "Daten", "anna");
        String withUsers = ConnectionFile.write(List.of(c), true);
        String withoutUsers = ConnectionFile.write(List.of(c), false);
        assertFalse(withUsers.contains("password"));
        assertTrue(withUsers.contains("\"anna\""));
        assertFalse(withoutUsers.contains("anna"));
        assertTrue(withoutUsers.contains("\"format\": \"sambalite-connections\""));
        assertTrue(withoutUsers.contains("\"version\": 1"));
    }

    @Test
    public void exportRoundTripKeepsSettingsAndAsksForCredentials() throws Exception {
        Connection c = new Connection("x", "Büro", "fileserver", 4450, "Projekt Ärger 2026", "Angebote/2026",
                "FIRMA", "anna", false, false, true, true, false);
        Connection back = ConnectionFile.parse(ConnectionFile.write(List.of(c), true))
                .entries().get(0).connection();
        assertEquals("Büro", back.name());
        assertEquals("fileserver", back.server());
        assertEquals(4450, back.port());
        assertEquals("Projekt Ärger 2026", back.share());
        assertEquals("FIRMA", back.domain());
        assertEquals("Angebote/2026", back.folder());
        assertTrue(back.sign());
        assertTrue(back.async());
        assertFalse(back.encrypt());
        assertEquals("anna", back.user());
        assertTrue(back.credentialsNeeded());
        assertFalse(back.id().equals("x"));
    }

    @Test
    public void guestConnectionExportsAsGuest() throws Exception {
        Connection guest = connection("Gast", "nas", "public", "").withCredentials("", true, false);
        Connection pending = connection("Vorlage", "nas", "Daten", "").withCredentials("", false, true);
        Result result = ConnectionFile.parse(ConnectionFile.write(List.of(guest, pending), false));
        assertTrue(result.entries().get(0).connection().guest());
        assertFalse(result.entries().get(0).connection().credentialsNeeded());
        assertTrue(result.entries().get(1).connection().credentialsNeeded());
    }

    private static Connection connection(String name, String server, String share, String user) {
        return new Connection("id-" + name, name, server, Connection.PORT, share, "", "", user, false,
                false, false, false, false);
    }

    private static void refused(Problem expected, String json) {
        try {
            ConnectionFile.parse(json);
            fail("Expected " + expected);
        } catch (ConnectionFile.RefusedException e) {
            assertEquals(expected, e.problem);
        }
    }
}
