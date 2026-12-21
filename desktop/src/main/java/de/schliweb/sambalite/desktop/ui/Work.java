package de.schliweb.sambalite.desktop.ui;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;

/**
 * Work for the network, away from the window's thread, so that the window never stands still. The
 * window learns of it through {@link #busy} and {@link #what}, and gets the result on its thread.
 */
final class Work {

    /** Something to do, which looks at {@code cancel} where it can stop. */
    interface Job<T> {
        T run(AtomicBoolean cancel) throws Exception;
    }

    private final ExecutorService threads = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "work");
        t.setDaemon(true);
        return t;
    });
    private final AtomicInteger running = new AtomicInteger();
    private final ReadOnlyBooleanWrapper busy = new ReadOnlyBooleanWrapper();
    private final ReadOnlyStringWrapper what = new ReadOnlyStringWrapper("");
    private volatile AtomicBoolean current = new AtomicBoolean();

    ReadOnlyBooleanProperty busy() {
        return busy.getReadOnlyProperty();
    }

    ReadOnlyStringProperty what() {
        return what.getReadOnlyProperty();
    }

    boolean isBusy() {
        return running.get() > 0;
    }

    /** Stops what was started last, where it can be stopped. */
    void cancel() {
        current.set(true);
    }

    /**
     * Runs a job. {@code done} gets its result, {@code failed} what it threw, both on the window's
     * thread; nothing when it was cancelled.
     *
     * @param label what is shown meanwhile, or {@code null} for nothing
     */
    <T> AtomicBoolean run(String label, Job<T> job, Consumer<T> done, Consumer<Throwable> failed) {
        AtomicBoolean cancel = new AtomicBoolean();
        current = cancel;
        started(label);
        threads.execute(() -> {
            T result = null;
            Throwable problem = null;
            try {
                result = job.run(cancel);
            } catch (Throwable e) {
                problem = e;
            }
            T r = result;
            Throwable p = problem;
            Platform.runLater(() -> {
                ended();
                if (cancel.get()) {
                    return;
                }
                if (p == null) {
                    done.accept(r);
                } else {
                    failed.accept(p);
                }
            });
        });
        return cancel;
    }

    private void started(String label) {
        running.incrementAndGet();
        busy.set(true);
        if (label != null) {
            what.set(label);
        }
    }

    private void ended() {
        if (running.decrementAndGet() == 0) {
            busy.set(false);
            what.set("");
        }
    }
}
