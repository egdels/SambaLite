package de.schliweb.sambalite.desktop.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * The connection files of the Android app ({@code docs/connection_file.md}): connections without
 * passwords, to set them up once and import them on every device.
 */
public final class ConnectionFile {

    public static final String FORMAT = "sambalite-connections";
    public static final int VERSION = 1;
    public static final int MAX_CHARS = 1024 * 1024;
    public static final int MAX_CONNECTIONS = 500;
    public static final String FILE_NAME = "sambalite-connections.json";

    private static final String NOT_IN_SHARE = "/\\:*?\"<>|";
    private static final String NOT_IN_SERVER = "/\\:*?\"<>| \t\r\n";

    private ConnectionFile() {}

    /** Why a whole file is refused. */
    public enum Problem { NOT_A_CONNECTION_FILE, NEWER_VERSION, TOO_LARGE }

    /** Why one connection in a file is skipped. */
    public enum Skip { MISSING_SERVER, INVALID_SERVER, INVALID_PORT, INVALID_SHARE }

    public static final class RefusedException extends Exception {
        private static final long serialVersionUID = 1L;
        public final Problem problem;

        public RefusedException(Problem problem, String message) {
            super(message);
            this.problem = problem;
        }
    }

    /** A connection read from a file, with the password it had there, or an empty one. */
    public record Entry(Connection connection, String password) {
        @Override
        public String toString() {
            return "Entry[" + connection + "]";
        }
    }

    /** A connection that could not be taken: its place in the file (from 1), its name if it had one. */
    public record Skipped(int position, String name, Skip reason) {}

    public record Result(List<Entry> entries, List<Skipped> skipped) {
        public boolean hasPasswords() {
            return entries.stream().anyMatch(e -> !e.password().isEmpty());
        }
    }

    public static Result parse(String text) throws RefusedException {
        if (text.length() > MAX_CHARS) {
            throw new RefusedException(Problem.TOO_LARGE, "File too large");
        }
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        Map<String, Object> root;
        try {
            root = Json.object(Json.parse(text));
        } catch (Json.FormatException e) {
            throw new RefusedException(Problem.NOT_A_CONNECTION_FILE, e.getMessage());
        }
        if (root == null) {
            throw new RefusedException(Problem.NOT_A_CONNECTION_FILE, "Not a JSON object");
        }
        String format = root.containsKey("format") ? Json.string(root, "format") : FORMAT;
        if (!FORMAT.equals(format)) {
            throw new RefusedException(Problem.NOT_A_CONNECTION_FILE, "Unknown format: " + format);
        }
        if (Json.number(root, "version", VERSION) > VERSION) {
            throw new RefusedException(Problem.NEWER_VERSION, "Newer format");
        }
        if (!(root.get("connections") instanceof List<?> list)) {
            throw new RefusedException(Problem.NOT_A_CONNECTION_FILE, "No connections");
        }
        if (list.size() > MAX_CONNECTIONS) {
            throw new RefusedException(Problem.TOO_LARGE, list.size() + " connections");
        }
        List<Entry> entries = new ArrayList<>();
        List<Skipped> skipped = new ArrayList<>();
        for (int i = 0; i < list.size(); i++) {
            Map<String, Object> o = Json.object(list.get(i));
            if (o == null) {
                skipped.add(new Skipped(i + 1, null, Skip.MISSING_SERVER));
                continue;
            }
            Skip reason = check(o);
            if (reason != null) {
                String name = trimmed(o, "name");
                skipped.add(new Skipped(i + 1, name.isEmpty() ? null : name, reason));
            } else {
                entries.add(entry(o));
            }
        }
        return new Result(entries, skipped);
    }

    private static Skip check(Map<String, Object> o) {
        String server = server(trimmed(o, "server"));
        if (server.isEmpty()) {
            return Skip.MISSING_SERVER;
        }
        boolean v6 = ipv6(server);
        for (char c : server.toCharArray()) {
            if (NOT_IN_SERVER.indexOf(c) >= 0 && !(c == ':' && v6)) {
                return Skip.INVALID_SERVER;
            }
        }
        if (o.containsKey("port")) {
            long port = Json.number(o, "port", -1);
            if (port < 1 || port > 65535) {
                return Skip.INVALID_PORT;
            }
        }
        for (char c : trimmed(o, "share").toCharArray()) {
            if (NOT_IN_SHARE.indexOf(c) >= 0) {
                return Skip.INVALID_SHARE;
            }
        }
        return null;
    }

    private static Entry entry(Map<String, Object> o) {
        String server = server(trimmed(o, "server"));
        String name = trimmed(o, "name");
        boolean guest = Json.bool(o, "guest", false);
        String user = guest ? "" : trimmed(o, "username");
        // A password is taken as it is: spaces at its ends may belong to it.
        String given = Json.string(o, "password");
        String password = guest || given == null ? "" : given;
        Connection c = new Connection(UUID.randomUUID().toString(),
                name.isEmpty() ? server : name, server, (int) Json.number(o, "port", Connection.PORT),
                trimmed(o, "share"), trimmed(o, "initialPath"), trimmed(o, "domain"), user, guest,
                Json.bool(o, "encryptData", false), Json.bool(o, "signingRequired", false),
                Json.bool(o, "asyncTransport", false),
                // Without guest access, a missing user or password is for the user to fill in: an
                // empty user alone would mean logging in as a guest.
                !guest && (user.isEmpty() || password.isEmpty()));
        return new Entry(c, password);
    }

    /** Never with passwords; with the user names only if asked to. */
    public static String write(List<Connection> connections, boolean withUsers) {
        List<Object> list = new ArrayList<>();
        for (Connection c : connections) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("name", c.name());
            o.put("server", c.server());
            o.put("port", c.port() > 0 ? c.port() : Connection.PORT);
            if (!c.share().isEmpty()) {
                o.put("share", c.share());
            }
            if (!c.folder().isEmpty()) {
                o.put("initialPath", c.folder());
            }
            if (!c.domain().isEmpty()) {
                o.put("domain", c.domain());
            }
            if (c.guest()) {
                o.put("guest", true);
            } else if (withUsers && !c.user().isEmpty()) {
                o.put("username", c.user());
            }
            o.put("encryptData", c.encrypt());
            o.put("signingRequired", c.sign());
            o.put("asyncTransport", c.async());
            list.add(o);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", FORMAT);
        root.put("version", VERSION);
        root.put("connections", list);
        return Json.write(root);
    }

    private static String trimmed(Map<String, Object> o, String key) {
        String s = Json.string(o, key);
        return s == null ? "" : s.trim();
    }

    /** {@code \\nas} means {@code nas}. */
    public static String server(String server) {
        int start = 0;
        while (start < server.length() && server.charAt(start) == '\\') {
            start++;
        }
        return server.substring(start);
    }

    private static boolean ipv6(String server) {
        String s = server.toLowerCase(Locale.ROOT);
        if (s.indexOf(':') == s.lastIndexOf(':')) {
            return false; // host:port, not IPv6
        }
        for (char c : s.toCharArray()) {
            if (!(c == ':' || c == '.' || (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }
}
