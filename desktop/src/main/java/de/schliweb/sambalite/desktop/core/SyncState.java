package de.schliweb.sambalite.desktop.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * How each file of a sync looked on both sides when it was last alike: size and time here and
 * there. It tells a file that changed on one side from one that changed on both, and, for a mirror,
 * what was there before and is gone now. Kept in {@code sync/<id>.json}.
 */
public final class SyncState {

    /** A file as it was when last alike. */
    public record File(long localSize, long localModified, long remoteSize, long remoteModified) {}

    private final Path file;
    /** The folders it is of, or {@code null}. */
    private final String of;
    private final Map<String, File> files = new HashMap<>();
    private int unsaved;

    private SyncState(Path file, String of) {
        this.file = file;
        this.of = of;
    }

    public static SyncState load(Path folder, String id) throws IOException {
        return load(folder, id, null);
    }

    /**
     * The state of a sync between these folders. A state of others is as none: a run of the sync
     * before its folders were changed may save its state after that, and a mirror would take the old
     * folder's files for deleted in the new one.
     */
    public static SyncState load(Path folder, Sync sync) throws IOException {
        return load(folder, sync, "");
    }

    /**
     * The same, also for the place the connection points to now ({@link Remote#where}): a
     * connection changed to another server or share is not the one the state was made with.
     */
    public static SyncState load(Path folder, Sync sync, String where) throws IOException {
        return load(folder, sync.id(),
                sync.connection() + "\n" + where + "\n" + sync.local() + "\n" + sync.remote());
    }

    private static SyncState load(Path folder, String id, String of) throws IOException {
        SyncState s = new SyncState(folder.resolve("sync").resolve(id + ".json"), of);
        String text = Store.read(s.file);
        if (text == null) {
            return s;
        }
        try {
            Map<String, Object> root = Json.object(Json.parse(text));
            Object was = root == null ? null : root.get("of");
            if (of != null && was != null && !of.equals(was)) {
                return s;
            }
            Map<String, Object> all = root == null ? null : Json.object(root.get("files"));
            if (all != null) {
                for (var e : all.entrySet()) {
                    if (e.getValue() instanceof List<?> l && l.size() == 4) {
                        s.files.put(e.getKey(), new File(n(l.get(0)), n(l.get(1)), n(l.get(2)), n(l.get(3))));
                    }
                }
            }
        } catch (Json.FormatException e) {
            // a state that cannot be read is as none: the next run compares sizes and times
        }
        return s;
    }

    private static long n(Object o) {
        return o instanceof Number x ? x.longValue() : -1;
    }

    public static void forget(Path folder, String id) throws IOException {
        java.nio.file.Files.deleteIfExists(folder.resolve("sync").resolve(id + ".json"));
    }

    public synchronized File get(String path) {
        return files.get(path);
    }

    public synchronized void put(String path, long localSize, long localModified, long remoteSize,
            long remoteModified) throws IOException {
        files.put(path, new File(localSize, localModified, remoteSize, remoteModified));
        changed();
    }

    public synchronized void remove(String path) throws IOException {
        if (files.remove(path) != null) {
            changed();
        }
    }

    public synchronized Set<String> paths() {
        return Set.copyOf(files.keySet());
    }

    /** Saved every so many changes, so that a crash in a long run loses little. */
    private void changed() throws IOException {
        if (++unsaved >= 200) {
            save();
        }
    }

    public synchronized void save() throws IOException {
        Map<String, Object> all = new TreeMap<>();
        for (var e : files.entrySet()) {
            File f = e.getValue();
            all.put(e.getKey(), new ArrayList<>(List.of(f.localSize, f.localModified, f.remoteSize, f.remoteModified)));
        }
        Map<String, Object> root = new LinkedHashMap<>();
        if (of != null) {
            root.put("of", of);
        }
        root.put("files", all);
        Store.write(file, Json.write(root));
        unsaved = 0;
    }
}
