package de.schliweb.sambalite.desktop.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The connections the user set up, in their order, kept in {@code connections.json}. */
public final class Connections {

    private final Path file;
    private final List<Connection> list = new ArrayList<>();

    public Connections(Path folder) throws IOException {
        this.file = folder.resolve("connections.json");
        String text = Store.read(file);
        if (text == null) {
            return;
        }
        try {
            Map<String, Object> root = Json.object(Json.parse(text));
            if (root != null && root.get("connections") instanceof List<?> all) {
                for (Object one : all) {
                    Map<String, Object> o = Json.object(one);
                    if (o != null) {
                        list.add(Connection.fromJson(o));
                    }
                }
            }
        } catch (Json.FormatException e) {
            throw new IOException(file + " cannot be read: " + e.getMessage(), e);
        }
    }

    public synchronized List<Connection> all() {
        return List.copyOf(list);
    }

    public synchronized Connection get(String id) {
        return list.stream().filter(c -> c.id().equals(id)).findFirst().orElse(null);
    }

    /** Puts a connection in the place of the one with its id, or at the end. */
    public synchronized void put(Connection connection) throws IOException {
        int at = indexOf(connection.id());
        if (at >= 0) {
            list.set(at, connection);
        } else {
            list.add(connection);
        }
        save();
    }

    public synchronized void remove(String id) throws IOException {
        int at = indexOf(id);
        if (at >= 0) {
            list.remove(at);
            save();
        }
    }

    /** Moves a connection up (-1) or down (+1) in the list. */
    public synchronized void move(String id, int by) throws IOException {
        int at = indexOf(id);
        int to = at + by;
        if (at < 0 || to < 0 || to >= list.size()) {
            return;
        }
        list.add(to, list.remove(at));
        save();
    }

    private int indexOf(String id) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).id().equals(id)) {
                return i;
            }
        }
        return -1;
    }

    private void save() throws IOException {
        List<Object> all = new ArrayList<>();
        for (Connection c : list) {
            all.add(c.toJson());
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", 1);
        root.put("connections", all);
        Store.write(file, Json.write(root));
    }
}
