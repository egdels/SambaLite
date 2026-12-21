package de.schliweb.sambalite.desktop.core;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The syncs the user set up, kept in {@code syncs.json} with what their last run did. While the app is
 * open, each runs every so many minutes, and once at the start when its time is over; one at a time.
 */
public final class Syncs implements AutoCloseable {

    /** What a sync does now: {@code path} is the file under way, {@code null} before the first. */
    public record Status(String id, boolean running, boolean waiting, String path, int done) {}

    private final Path folder;
    private final Path file;
    private final Transfers.Opener opener;
    private final List<Sync> list = new ArrayList<>();
    private final Map<String, Sync.Run> last = new HashMap<>();
    private final Set<String> queue = new LinkedHashSet<>();
    private final Map<String, Status> status = new HashMap<>();
    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();
    private final Thread worker;
    private volatile AtomicBoolean cancel;
    private volatile boolean closed;
    private boolean started;

    public Syncs(Path folder, Transfers.Opener opener) throws IOException {
        this.folder = folder;
        this.file = folder.resolve("syncs.json");
        this.opener = opener;
        String text = Store.read(file);
        if (text != null) {
            try {
                Map<String, Object> root = Json.object(Json.parse(text));
                if (root != null && root.get("syncs") instanceof List<?> all) {
                    for (Object one : all) {
                        Map<String, Object> o = Json.object(one);
                        if (o != null && Json.string(o, "id") != null) {
                            Sync s = Sync.fromJson(o);
                            list.add(s);
                            Map<String, Object> run = Json.object(o.get("last"));
                            if (run != null) {
                                last.put(s.id(), Sync.Run.fromJson(run));
                            }
                        }
                    }
                }
            } catch (Json.FormatException e) {
                throw new IOException(file + " cannot be read: " + e.getMessage(), e);
            }
        }
        worker = new Thread(this::work, "syncs");
        worker.setDaemon(true);
    }

    /** Starts the runs by time. */
    public synchronized void start() {
        if (!started) {
            started = true;
            worker.start();
        }
    }

    public synchronized List<Sync> all() {
        return List.copyOf(list);
    }

    public synchronized Sync get(String id) {
        return list.stream().filter(s -> s.id().equals(id)).findFirst().orElse(null);
    }

    public synchronized Sync.Run last(String id) {
        return last.get(id);
    }

    public synchronized Status status(String id) {
        Status s = status.get(id);
        return s != null ? s : new Status(id, false, queue.contains(id), null, 0);
    }

    /** Hears the id of a sync that changed, on the syncs' thread. */
    public void listen(Consumer<String> listener) {
        listeners.add(listener);
    }

    /**
     * Keeps a sync. When it now joins other folders than before, what it knew of the old ones is
     * forgotten: a mirror would take the old folder's files for deleted otherwise.
     */
    public void put(Sync sync) throws IOException {
        boolean other;
        synchronized (this) {
            int at = indexOf(sync.id());
            Sync was = at >= 0 ? list.get(at) : null;
            other = was != null && !(was.connection().equals(sync.connection()) && was.local().equals(sync.local())
                    && was.remote().equals(sync.remote()));
            if (other) {
                last.remove(sync.id());
                if (status.containsKey(sync.id()) && cancel != null) {
                    cancel.set(true);
                }
            }
            if (at >= 0) {
                list.set(at, sync);
            } else {
                list.add(sync);
            }
            save();
        }
        if (other) {
            awaitStopped(sync.id());
            SyncState.forget(folder, sync.id());
        }
        synchronized (this) {
            notifyAll();
        }
        tell(sync.id());
    }

    /**
     * Waits until a run of it has stopped, so that it does not save the old state after it was
     * forgotten. If it is still stuck after that, its state is of the old folders and is not taken
     * for the new ones ({@link SyncState#load(Path, Sync)}).
     */
    private void awaitStopped(String id) {
        long until = System.currentTimeMillis() + 30_000;
        synchronized (this) {
            while (status.containsKey(id) && System.currentTimeMillis() < until) {
                try {
                    wait(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    public void remove(String id) throws IOException {
        synchronized (this) {
            int at = indexOf(id);
            if (at < 0) {
                return;
            }
            list.remove(at);
            last.remove(id);
            queue.remove(id);
            if (status.containsKey(id) && cancel != null) {
                cancel.set(true);
            }
            save();
        }
        SyncState.forget(folder, id);
        tell(id);
    }

    /** Runs it as soon as the one before is done. */
    public void runNow(String id) {
        synchronized (this) {
            if (indexOf(id) < 0 || status.containsKey(id)) {
                return;
            }
            queue.add(id);
            notifyAll();
        }
        tell(id);
    }

    /** Stops the run under way, and those waiting. */
    public void cancel(String id) {
        synchronized (this) {
            queue.remove(id);
            if (status.containsKey(id) && cancel != null) {
                cancel.set(true);
            }
        }
        tell(id);
    }

    public synchronized boolean busy() {
        return !status.isEmpty() || !queue.isEmpty();
    }

    /** When it runs next by itself, or 0 when not. */
    public synchronized long next(String id) {
        Sync s = get(id);
        if (s == null || !s.enabled() || s.minutes() <= 0) {
            return 0;
        }
        Sync.Run r = last.get(id);
        return r == null ? System.currentTimeMillis() : r.started() + s.minutes() * 60_000L;
    }

    private void work() {
        while (!closed) {
            String id;
            synchronized (this) {
                id = due();
                if (id == null) {
                    try {
                        wait(next());
                    } catch (InterruptedException e) {
                        return;
                    }
                    continue;
                }
                queue.remove(id);
                cancel = new AtomicBoolean();
                status.put(id, new Status(id, true, false, null, 0));
            }
            tell(id);
            Sync s = get(id);
            Sync.Run run = s == null ? null : runOne(s, cancel);
            synchronized (this) {
                status.remove(id);
                notifyAll();
                Sync now = get(id);
                if (run != null && now != null && now.local().equals(s.local()) && now.remote().equals(s.remote())
                        && now.connection().equals(s.connection())) {
                    last.put(id, run);
                    try {
                        save();
                    } catch (IOException e) {
                        // the run is done; at worst it runs again sooner
                    }
                }
            }
            tell(id);
        }
    }

    private Sync.Run runOne(Sync s, AtomicBoolean stop) {
        long started = System.currentTimeMillis();
        try {
            Remote remote = opener.open(s.connection());
            SyncState state = SyncState.load(folder, s);
            return Syncer.run(s, remote, state, () -> stop.get() || closed, (path, done) -> {
                synchronized (this) {
                    status.put(s.id(), new Status(s.id(), true, false, path, done));
                }
                tell(s.id());
            });
        } catch (IOException | RuntimeException e) {
            return new Sync.Run(started, System.currentTimeMillis(), 0, 0, 0, 0, Failure.of(e).name(),
                    String.valueOf(e.getMessage()), null, List.of());
        }
    }

    /** The next to run now: asked for first, then those whose time is over. */
    private String due() {
        if (!queue.isEmpty()) {
            return queue.iterator().next();
        }
        long now = System.currentTimeMillis();
        for (Sync s : list) {
            long at = next(s.id());
            if (at != 0 && at <= now) {
                return s.id();
            }
        }
        return null;
    }

    /** How long to wait for the next, in milliseconds; at most a minute, as the clock may jump. */
    private long next() {
        long now = System.currentTimeMillis();
        long wait = 60_000;
        for (Sync s : list) {
            long at = next(s.id());
            if (at != 0) {
                wait = Math.min(wait, Math.max(1, at - now));
            }
        }
        return wait;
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
        for (Sync s : list) {
            Map<String, Object> o = s.toJson();
            Sync.Run r = last.get(s.id());
            if (r != null) {
                o.put("last", r.toJson());
            }
            all.add(o);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("syncs", all);
        Store.write(file, Json.write(root));
    }

    private void tell(String id) {
        for (Consumer<String> l : listeners) {
            try {
                l.accept(id);
            } catch (RuntimeException e) {
                // a listener's trouble is not the syncs'
            }
        }
    }

    /** Stops the run under way; it goes on at the next start, as its files are compared anew. */
    @Override
    public void close() {
        closed = true;
        AtomicBoolean c = cancel;
        if (c != null) {
            c.set(true);
        }
        worker.interrupt();
        try {
            worker.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
