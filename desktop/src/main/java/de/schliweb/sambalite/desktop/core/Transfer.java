package de.schliweb.sambalite.desktop.core;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * One file to copy, up or down, as the queue keeps it. Immutable: the queue replaces it with each
 * change.
 *
 * @param remote the path in the share
 * @param local the absolute path on this computer
 * @param size of the source, as far as known
 * @param done bytes copied so far
 * @param replace whether an existing target may be replaced
 * @param attempts how often it failed for a reason that may pass
 * @param problem what went wrong last, as {@link Failure}, or {@code null}
 * @param message the details of the problem, for the curious
 */
public record Transfer(String id, String connection, boolean up, String remote, String local,
        long size, long done, State state, boolean replace, int attempts, Failure problem,
        String message, long created) {

    public enum State {
        /** Waits for its turn, or for the network. */
        WAITING,
        RUNNING,
        /** Stopped by the user; goes on when resumed. */
        PAUSED,
        /** Gave up; can be tried again. */
        FAILED,
        DONE,
        /** Taken out by the user; its part file is deleted. */
        CANCELLED;

        public boolean finished() {
            return this == DONE || this == CANCELLED;
        }
    }

    public static Transfer of(String connection, boolean up, String remote, String local, long size,
            boolean replace) {
        return new Transfer(UUID.randomUUID().toString(), connection, up, Paths.normal(remote), local,
                size, 0, State.WAITING, replace, 0, null, null, System.currentTimeMillis());
    }

    public String name() {
        return Paths.name(remote);
    }

    Transfer with(State newState) {
        return new Transfer(id, connection, up, remote, local, size, done, newState, replace, attempts,
                problem, message, created);
    }

    Transfer progress(long newDone, long newSize) {
        return new Transfer(id, connection, up, remote, local, newSize, newDone, state, replace, attempts,
                problem, message, created);
    }

    Transfer failed(State newState, Failure why, String details, int tries) {
        return new Transfer(id, connection, up, remote, local, size, done, newState, replace, tries, why,
                details, created);
    }

    Transfer fresh() {
        return new Transfer(id, connection, up, remote, local, size, done, State.WAITING, replace, 0, null,
                null, created);
    }

    Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("connection", connection);
        m.put("up", up);
        m.put("remote", remote);
        m.put("local", local);
        m.put("size", size);
        m.put("done", done);
        m.put("state", state.name());
        m.put("replace", replace);
        m.put("attempts", attempts);
        m.put("problem", problem == null ? null : problem.name());
        m.put("message", message);
        m.put("created", created);
        return m;
    }

    static Transfer fromJson(Map<String, Object> m) {
        State state;
        try {
            state = State.valueOf(Json.string(m, "state"));
        } catch (IllegalArgumentException | NullPointerException e) {
            state = State.WAITING;
        }
        if (state == State.RUNNING) {
            state = State.WAITING; // the app ended while it ran: it goes on
        }
        Failure problem = null;
        String p = Json.string(m, "problem");
        if (p != null) {
            try {
                problem = Failure.valueOf(p);
            } catch (IllegalArgumentException e) {
                problem = Failure.OTHER;
            }
        }
        return new Transfer(Json.string(m, "id"), Json.string(m, "connection"), Json.bool(m, "up", false),
                Json.string(m, "remote"), Json.string(m, "local"), Json.number(m, "size", 0),
                Json.number(m, "done", 0), state, Json.bool(m, "replace", false),
                (int) Json.number(m, "attempts", 0), problem, Json.string(m, "message"),
                Json.number(m, "created", 0));
    }
}
