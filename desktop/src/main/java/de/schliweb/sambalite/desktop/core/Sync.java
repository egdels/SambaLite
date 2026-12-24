package de.schliweb.sambalite.desktop.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A folder of this computer kept alike with a folder of a share, as the Android app does it: in one
 * direction or in both, every so many minutes while the app is open, or when asked.
 *
 * @param local the folder of this computer
 * @param remote the folder of the share, from the share's top
 * @param minutes how often it runs by itself; 0 only when asked
 * @param mirror for one direction only: what is gone at the source goes at the target too
 * @param trash with {@code mirror}: put into {@code .sambalite-trash} at the target instead of deleted
 */
public record Sync(String id, String connection, String local, String remote, Direction direction,
        int minutes, boolean enabled, boolean mirror, boolean trash) {

    public enum Direction {
        /** From this computer to the share. */
        UP,
        /** From the share to this computer. */
        DOWN,
        /** Both ways: what is newer wins. */
        BOTH
    }

    /** The intervals to choose from, in minutes; 0 for only when asked. */
    public static final List<Integer> INTERVALS = List.of(0, 15, 30, 60, 180, 360, 720, 1440);

    public static Sync of(String connection, String local, String remote, Direction direction) {
        return new Sync(UUID.randomUUID().toString(), connection, local, Paths.normal(remote), direction, 60,
                true, false, true);
    }

    /** Whether deletions are passed on: in one direction with mirror only. */
    public boolean mirrors() {
        return mirror && direction != Direction.BOTH;
    }

    Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("connection", connection);
        m.put("local", local);
        m.put("remote", remote);
        m.put("direction", direction.name());
        m.put("minutes", (long) minutes);
        m.put("enabled", enabled);
        m.put("mirror", mirror);
        m.put("trash", trash);
        return m;
    }

    static Sync fromJson(Map<String, Object> m) {
        Direction d;
        try {
            d = Direction.valueOf(Json.string(m, "direction"));
        } catch (IllegalArgumentException | NullPointerException e) {
            d = Direction.BOTH;
        }
        return new Sync(Json.string(m, "id"), Json.string(m, "connection"), Json.string(m, "local"),
                Paths.normal(String.valueOf(Json.string(m, "remote"))), d,
                (int) Json.number(m, "minutes", 60), Json.bool(m, "enabled", true), Json.bool(m, "mirror", false),
                Json.bool(m, "trash", true));
    }

    /** One thing a run did, or could not do. */
    public record Line(Action action, String path, String detail) {
        Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("action", action.name());
            m.put("path", path);
            if (detail != null) {
                m.put("detail", detail);
            }
            return m;
        }

        static Line fromJson(Map<String, Object> m) {
            Action a;
            try {
                a = Action.valueOf(Json.string(m, "action"));
            } catch (IllegalArgumentException | NullPointerException e) {
                a = Action.FAILED;
            }
            return new Line(a, String.valueOf(Json.string(m, "path")), Json.string(m, "detail"));
        }
    }

    public enum Action {
        UPLOADED, DOWNLOADED, FOLDER, TRASHED, DELETED, FAILED, BAD_NAME, HELD, TWINS
    }

    /**
     * What a run did.
     *
     * @param problem why it ended before its end, as a {@link Failure} name; {@code null} when it ran through
     * @param message more words about the problem
     * @param held why the mirror passed nothing on this time, when it did not
     */
    public record Run(long started, long ended, int uploaded, int downloaded, int removed, int failed,
            String problem, String message, String held, List<Line> lines) {

        /** At most this many lines are kept. */
        public static final int LINES = 1000;

        public boolean whole() {
            return problem == null && failed == 0 && held == null;
        }

        Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("started", started);
            m.put("ended", ended);
            m.put("uploaded", (long) uploaded);
            m.put("downloaded", (long) downloaded);
            m.put("removed", (long) removed);
            m.put("failed", (long) failed);
            if (problem != null) {
                m.put("problem", problem);
            }
            if (message != null) {
                m.put("message", message);
            }
            if (held != null) {
                m.put("held", held);
            }
            List<Object> l = new ArrayList<>();
            lines.forEach(one -> l.add(one.toJson()));
            m.put("lines", l);
            return m;
        }

        static Run fromJson(Map<String, Object> m) {
            List<Line> lines = new ArrayList<>();
            if (m.get("lines") instanceof List<?> all) {
                for (Object one : all) {
                    Map<String, Object> o = Json.object(one);
                    if (o != null) {
                        lines.add(Line.fromJson(o));
                    }
                }
            }
            return new Run(Json.number(m, "started", 0), Json.number(m, "ended", 0),
                    (int) Json.number(m, "uploaded", 0), (int) Json.number(m, "downloaded", 0),
                    (int) Json.number(m, "removed", 0), (int) Json.number(m, "failed", 0),
                    Json.string(m, "problem"), Json.string(m, "message"), Json.string(m, "held"),
                    List.copyOf(lines));
        }
    }
}
