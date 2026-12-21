package de.schliweb.sambalite.desktop.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * A share on a server, as the user set it up. The password is not here but in {@link Secrets},
 * under the {@link #id}.
 *
 * @param id never changes, also not when everything else does
 * @param name as shown in the list
 * @param server host name or address, without a share or path
 * @param share the share's name; empty until one is chosen
 * @param folder the folder inside the share that opens first, as {@code a/b}; empty for the top
 * @param domain Windows domain or workgroup, may be empty
 * @param user empty with {@code guest}
 * @param guest guest access, without user and password
 * @param encrypt requires SMB 3 encryption
 * @param sign requires signing
 * @param async SMBJ's asynchronous transport
 * @param credentialsNeeded imported without a complete user and password: is not used until they
 *     are entered, so that an empty template never logs in as a guest by mistake
 */
public record Connection(String id, String name, String server, int port, String share,
        String folder, String domain, String user, boolean guest, boolean encrypt, boolean sign,
        boolean async, boolean credentialsNeeded) {

    public static final int PORT = 445;

    public Connection {
        name = name == null ? "" : name;
        server = server == null ? "" : server;
        share = share == null ? "" : share;
        folder = Paths.normal(folder == null ? "" : folder);
        domain = domain == null ? "" : domain;
        user = user == null || guest ? "" : user;
    }

    /** A new connection with a new id. */
    public static Connection of(String name, String server, int port, String share) {
        return new Connection(UUID.randomUUID().toString(), name, server, port, share, "", "", "",
                false, false, false, false, false);
    }

    /** Whether it has to be completed before it can be used: credentials or the share. */
    public boolean incomplete() {
        return credentialsNeeded || share.isBlank();
    }

    /** What it is called in the list: its name, else the server and share. */
    public String title() {
        return !name.isBlank() ? name : share.isBlank() ? server : server + "/" + share;
    }

    /** {@code smb://server/share}, as shown below the name. */
    public String address() {
        String host = server.contains(":") ? "[" + server + "]" : server;
        return "smb://" + host + (port != PORT ? ":" + port : "") + "/" + share;
    }

    public Connection withName(String value) {
        return new Connection(id, value, server, port, share, folder, domain, user, guest, encrypt,
                sign, async, credentialsNeeded);
    }

    public Connection withShare(String value) {
        return new Connection(id, name, server, port, value, folder, domain, user, guest, encrypt,
                sign, async, credentialsNeeded);
    }

    public Connection withCredentials(String newUser, boolean newGuest, boolean needed) {
        return new Connection(id, name, server, port, share, folder, domain, newUser, newGuest,
                encrypt, sign, async, needed);
    }

    /** The same settings under another id, for a connection imported next to an existing one. */
    public Connection withNewId() {
        return new Connection(UUID.randomUUID().toString(), name, server, port, share, folder,
                domain, user, guest, encrypt, sign, async, credentialsNeeded);
    }

    /** Whether it reaches the same place as another: same server, port and share. */
    public boolean samePlace(Connection other) {
        return server.equalsIgnoreCase(other.server) && port == other.port
                && share.equalsIgnoreCase(other.share);
    }

    @Override
    public String toString() { // never with a password, which is not here anyway
        return "Connection[" + title() + " " + address() + "]";
    }

    // ---- As the app keeps it

    Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("name", name);
        m.put("server", server);
        m.put("port", port);
        m.put("share", share);
        m.put("initialPath", folder);
        m.put("domain", domain);
        m.put("username", user);
        m.put("guest", guest);
        m.put("encryptData", encrypt);
        m.put("signingRequired", sign);
        m.put("asyncTransport", async);
        m.put("credentialsRequired", credentialsNeeded);
        return m;
    }

    static Connection fromJson(Map<String, Object> m) {
        String id = Json.string(m, "id");
        return new Connection(id == null || id.isBlank() ? UUID.randomUUID().toString() : id,
                Json.string(m, "name"), Json.string(m, "server"),
                (int) Json.number(m, "port", PORT), Json.string(m, "share"),
                Json.string(m, "initialPath"), Json.string(m, "domain"),
                Json.string(m, "username"), Json.bool(m, "guest", false),
                Json.bool(m, "encryptData", false), Json.bool(m, "signingRequired", false),
                Json.bool(m, "asyncTransport", false), Json.bool(m, "credentialsRequired", false));
    }
}
