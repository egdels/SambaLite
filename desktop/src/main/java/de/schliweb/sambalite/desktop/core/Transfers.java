package de.schliweb.sambalite.desktop.core;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * The queue of files to copy, kept in {@code transfers.json}: it survives the app's end and goes
 * on where it stopped. A few run at once. What fails for a reason that may pass (the network, a
 * busy server) is tried again later by itself, with growing pauses; what cannot pass (a wrong
 * password, no right, no room) waits for the user.
 */
public final class Transfers implements AutoCloseable {

    /** Opens the share of a connection, by its id. */
    public interface Opener {
        Remote open(String connection) throws IOException;
    }

    /**
     * How often a transfer is tried by itself before it waits for the user. A server that is not
     * reached (asleep, switched off, another network) uses up none of these: the transfer waits
     * for it, asking again every minute at most.
     */
    public static final int TRIES = 8;

    private final Path file;
    private final Opener opener;
    private final int parallel;
    private final Map<String, Transfer> all = new LinkedHashMap<>();
    private final Map<String, Long> notBefore = new HashMap<>();
    /** How often in a row the server of a transfer was not reached; decides the pause only. */
    private final Map<String, Integer> unreached = new HashMap<>();
    private final Set<String> running = new HashSet<>();
    private final Set<String> stopping = new HashSet<>();
    private final List<Consumer<Transfer>> listeners = new ArrayList<>();
    private final ExecutorService workers;
    private final Thread dispatcher;
    private volatile boolean closed;
    /** Read by the saving thread without the queue's lock: it holds only {@link #saving}. */
    private volatile boolean dirty;
    private final Object saving = new Object();
    private final Object writing = new Object();
    private final Thread saver;
    private final ExecutorService cleaner = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "transfers-clean");
        t.setDaemon(true);
        return t;
    });
    /** The first pause after a failure that may pass, in milliseconds; doubled each time. */
    long pause = 5_000;

    public Transfers(Path folder, Opener opener, int parallel) throws IOException {
        this.file = folder.resolve("transfers.json");
        this.opener = opener;
        this.parallel = parallel;
        String text = Store.read(file);
        if (text != null) {
            try {
                Map<String, Object> root = Json.object(Json.parse(text));
                if (root != null && root.get("transfers") instanceof List<?> list) {
                    for (Object one : list) {
                        Map<String, Object> o = Json.object(one);
                        if (o != null) {
                            Transfer t = Transfer.fromJson(o);
                            if (t.id() != null && t.remote() != null && t.local() != null) {
                                all.put(t.id(), t);
                            }
                        }
                    }
                }
            } catch (Json.FormatException e) {
                throw new IOException(file + " cannot be read: " + e.getMessage(), e);
            }
        }
        workers = Executors.newFixedThreadPool(parallel, r -> {
            Thread t = new Thread(r, "transfer");
            t.setDaemon(true);
            return t;
        });
        dispatcher = new Thread(this::dispatch, "transfers");
        dispatcher.setDaemon(true);
        saver = new Thread(this::saveLoop, "transfers-save");
        saver.setDaemon(true);
    }

    /** Starts copying what waits. */
    public void start() {
        dispatcher.start();
        saver.start();
    }

    /** Called with every change of a transfer, on the thread that made it. */
    public synchronized void listen(Consumer<Transfer> listener) {
        listeners.add(listener);
    }

    public synchronized List<Transfer> all() {
        return List.copyOf(all.values());
    }

    public synchronized Transfer get(String id) {
        return all.get(id);
    }

    public synchronized void add(List<Transfer> transfers) {
        for (Transfer t : transfers) {
            all.put(t.id(), t);
        }
        save();
        transfers.forEach(this::tell);
        notifyAll();
    }

    /** Stops one for now; it goes on when resumed. */
    public synchronized void pause(String id) {
        Transfer t = all.get(id);
        if (t == null || t.state().finished() || t.state() == Transfer.State.PAUSED) {
            return;
        }
        if (running.contains(id)) {
            stopping.add(id);
        }
        change(t.with(Transfer.State.PAUSED));
    }

    /** Lets a paused or failed one go on, from the start of its tries. */
    public synchronized void resume(String id) {
        Transfer t = all.get(id);
        if (t == null || !(t.state() == Transfer.State.PAUSED || t.state() == Transfer.State.FAILED)) {
            return;
        }
        notBefore.remove(id);
        change(t.fresh());
        notifyAll();
    }

    /** Takes one out; what it copied so far is deleted. */
    public void cancel(String id) {
        Transfer t;
        boolean wasRunning;
        synchronized (this) {
            t = all.get(id);
            if (t == null || t.state().finished()) {
                return;
            }
            wasRunning = running.contains(id);
            if (wasRunning) {
                stopping.add(id);
            }
            change(t.with(Transfer.State.CANCELLED));
        }
        if (!wasRunning) {
            discardLater(t);
        } // else the worker discards it when it has stopped
    }

    /**
     * Removes what needs nothing more: the done, the cancelled, and the failed, which wait for the
     * user. What a failed one had copied so far is deleted.
     */
    public synchronized void clearFinished() {
        List<Transfer> failed = new ArrayList<>();
        all.values().removeIf(t -> {
            if (t.state() == Transfer.State.FAILED && !running.contains(t.id())) {
                failed.add(t);
                notBefore.remove(t.id());
                return true;
            }
            return t.state().finished();
        });
        failed.forEach(this::discardLater);
        save();
        tell(null);
    }

    /** Whether some are still to do. */
    public synchronized boolean busy() {
        return all.values().stream().anyMatch(t -> t.state() == Transfer.State.WAITING
                || t.state() == Transfer.State.RUNNING);
    }

    private void change(Transfer t) {
        all.put(t.id(), t);
        save();
        tell(t);
    }

    private void tell(Transfer t) {
        List<Consumer<Transfer>> copy;
        synchronized (this) {
            copy = List.copyOf(listeners);
        }
        for (Consumer<Transfer> l : copy) {
            l.accept(t);
        }
    }

    /**
     * Marks the queue as changed. Written by a thread of its own, at most once a second and never
     * under the queue's lock: with thousands of files, writing at each change would hold up the
     * copying and the window alike. What a crash loses is a second of states; the part files keep
     * what was copied.
     */
    private synchronized void save() {
        dirty = true;
        synchronized (saving) {
            saving.notifyAll();
        }
    }

    private void saveLoop() {
        while (true) {
            synchronized (saving) {
                while (!dirty) {
                    if (closed) {
                        return;
                    }
                    try {
                        saving.wait(1000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
            write();
            try {
                Thread.sleep(1000); // changes of the next second go together
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    /** Writes the queue as it is now; the lock is held only to take its state. */
    private void write() {
        Map<String, Object> root = new LinkedHashMap<>();
        synchronized (this) {
            dirty = false;
            List<Object> list = new ArrayList<>(all.size());
            for (Transfer t : all.values()) {
                list.add(t.toJson());
            }
            root.put("version", 1);
            root.put("transfers", list);
        }
        synchronized (writing) { // one writer at a time: the thread, or close
            try {
                Store.write(file, Json.write(root));
            } catch (IOException e) {
                // the queue goes on in memory; the next change tries again
                System.getLogger("Transfers").log(System.Logger.Level.WARNING, "Cannot save " + file, e);
            }
        }
    }

    private void dispatch() {
        while (!closed) {
            Transfer next;
            synchronized (this) {
                next = next();
                if (next == null) {
                    try {
                        wait(soonest());
                    } catch (InterruptedException e) {
                        return;
                    }
                    continue;
                }
                running.add(next.id());
                change(next.with(Transfer.State.RUNNING));
            }
            Transfer started = get(next.id());
            workers.execute(() -> run(started));
        }
    }

    /** The next one whose turn it is, if a worker is free. */
    private Transfer next() {
        if (running.size() >= parallel) {
            return null;
        }
        long now = System.currentTimeMillis();
        for (Transfer t : all.values()) {
            if (t.state() == Transfer.State.WAITING && !running.contains(t.id())
                    && notBefore.getOrDefault(t.id(), 0L) <= now) {
                return t;
            }
        }
        return null;
    }

    /** How long to wait for the next one whose pause ends; 0 is for ever. */
    private long soonest() {
        long now = System.currentTimeMillis();
        long soonest = 0;
        for (Transfer t : all.values()) {
            Long when = notBefore.get(t.id());
            if (t.state() == Transfer.State.WAITING && when != null && when > now) {
                long wait = when - now;
                soonest = soonest == 0 ? wait : Math.min(soonest, wait);
            }
        }
        return soonest;
    }

    private void run(Transfer t) {
        String id = t.id();
        Throwable problem = null;
        try {
            Remote remote = opener.open(t.connection());
            Copier.Progress progress = (done, size) -> {
                synchronized (this) {
                    Transfer now = all.get(id);
                    if (now != null && now.state() == Transfer.State.RUNNING) {
                        Transfer moved = now.progress(done, size);
                        all.put(id, moved);
                        save();
                        tell(moved);
                    }
                }
            };
            if (t.up()) {
                Copier.upload(Path.of(t.local()), remote, t.remote(), t.replace(), progress, () -> stop(id));
            } else {
                Copier.download(remote, t.remote(), Path.of(t.local()), t.replace(), progress, () -> stop(id));
            }
        } catch (Throwable e) {
            problem = e;
        }
        Transfer discard = null;
        synchronized (this) {
            running.remove(id);
            boolean stopped = stopping.remove(id);
            Transfer now = all.get(id);
            if (closed) {
                return; // kept as running: at the next start it goes on
            }
            if (now == null) {
                notifyAll();
                return;
            }
            if (now.state() == Transfer.State.CANCELLED) {
                discard = now;
            } else if (problem == null) {
                // done, even when paused at the last moment: the file is all there
                notBefore.remove(id);
                unreached.remove(id);
                change(now.progress(now.size(), now.size()).with(Transfer.State.DONE));
            } else if (stopped || now.state() == Transfer.State.PAUSED) {
                // stays paused, with its part file to go on from
                tell(now);
            } else {
                Failure why = Failure.of(problem);
                boolean passes = problem instanceof Copier.Changed || switch (why) {
                    case UNREACHABLE, TIMEOUT, BUSY, OTHER -> true;
                    default -> false;
                };
                String details = problem.getMessage() != null ? problem.getMessage() : problem.toString();
                int tries = now.attempts() + 1;
                if (why == Failure.UNREACHABLE) {
                    // nothing was tried on the file: it keeps its tries and waits for the server
                    int times = unreached.merge(id, 1, Integer::sum);
                    notBefore.put(id, System.currentTimeMillis()
                            + Math.min(60_000, pause << Math.min(times - 1, 16)));
                    change(now.failed(Transfer.State.WAITING, why, details, now.attempts()));
                } else if (passes && tries < TRIES) {
                    unreached.remove(id);
                    notBefore.put(id, System.currentTimeMillis()
                            + (problem instanceof Copier.Changed ? 0 : Math.min(60_000, pause << (tries - 1))));
                    change(now.failed(Transfer.State.WAITING, why, details, tries));
                } else {
                    change(now.failed(Transfer.State.FAILED, why, details, tries));
                }
            }
            notifyAll();
        }
        if (discard != null) {
            discard(discard);
        }
    }

    private synchronized boolean stop(String id) {
        return closed || stopping.contains(id);
    }

    /**
     * Deletes the part files away from the caller's thread: taking out thousands at once looks into
     * as many folders, and the window must not wait for that.
     */
    private void discardLater(Transfer t) {
        try {
            cleaner.execute(() -> discard(t));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // closing: the part file stays, and does no harm
        }
    }

    /** Deletes the part files of a transfer that was taken out. */
    private void discard(Transfer t) {
        try {
            if (t.up()) {
                Remote remote = opener.open(t.connection());
                String folder = Paths.parent(t.remote());
                for (Remote.Entry e : remote.list(folder)) {
                    if (!e.folder() && Copier.isPartOf(e.name(), t.name())) {
                        remote.delete(e.path());
                    }
                }
            } else {
                Path target = Path.of(t.local());
                Path folder = target.toAbsolutePath().getParent();
                if (Files.isDirectory(folder)) {
                    try (DirectoryStream<Path> parts = Files.newDirectoryStream(folder,
                            p -> { String n = p.getFileName().toString();
                                return Copier.isPartOf(n, target.getFileName().toString()); })) {
                        for (Path p : parts) {
                            Files.deleteIfExists(p);
                        }
                    }
                }
            }
        } catch (IOException e) {
            // a part file left behind does no harm; the next copy of the same version goes on from it
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            notifyAll();
        }
        dispatcher.interrupt();
        workers.shutdown();
        cleaner.shutdown();
        try {
            workers.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        saver.interrupt();
        try {
            saver.join(5000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        write();
    }
}
