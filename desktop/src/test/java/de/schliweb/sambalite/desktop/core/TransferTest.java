package de.schliweb.sambalite.desktop.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Copying single files, and the queue around it, against a folder that acts as a share. */
public class TransferTest {

    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    Path share;
    Path local;
    FolderRemote remote;

    @Before
    public void folders() throws Exception {
        share = temporary.newFolder("share").toPath();
        local = temporary.newFolder("local").toPath();
        remote = new FolderRemote(share);
    }

    static byte[] bytes(int size, int seed) {
        byte[] b = new byte[size];
        new Random(seed).nextBytes(b);
        return b;
    }

    @Test
    public void downloadsWholeAndKeepsTheTime() throws Exception {
        byte[] data = bytes(3 * 1024 * 1024 + 17, 1);
        Files.write(share.resolve("a.bin"), data);
        remote.setModified("a.bin", 1_600_000_000_000L);
        AtomicLong last = new AtomicLong();
        long n = Copier.download(remote, "a.bin", local.resolve("sub/a.bin"), false, (d, s) -> last.set(d), () -> false);
        assertEquals(data.length, n);
        assertEquals(data.length, last.get());
        assertArrayEquals(data, Files.readAllBytes(local.resolve("sub/a.bin")));
        assertEquals(1_600_000_000_000L, Files.getLastModifiedTime(local.resolve("sub/a.bin")).toMillis());
        assertEquals(List.of("a.bin"), names(local.resolve("sub")));
    }

    @Test
    public void emptyFilesToo() throws Exception {
        Files.write(share.resolve("empty"), new byte[0]);
        Copier.download(remote, "empty", local.resolve("empty"), false, (d, s) -> { }, () -> false);
        assertEquals(0, Files.size(local.resolve("empty")));
        Copier.upload(local.resolve("empty"), remote, "empty2", false, (d, s) -> { }, () -> false);
        assertEquals(0, Files.size(share.resolve("empty2")));
    }

    @Test
    public void anInterruptedDownloadGoesOnWhereItStopped() throws Exception {
        byte[] data = bytes(5 * 1024 * 1024, 2);
        Files.write(share.resolve("a.bin"), data);
        AtomicInteger blocks = new AtomicInteger();
        try {
            Copier.download(remote, "a.bin", local.resolve("a.bin"), false, (d, s) -> { },
                    () -> blocks.incrementAndGet() > 2);
            fail("not stopped");
        } catch (Failure.Cancelled e) {
            // as wanted
        }
        assertFalse(Files.exists(local.resolve("a.bin")));
        List<String> parts = names(local);
        assertEquals(1, parts.size());
        assertTrue(Copier.isPart(parts.get(0)));
        long had = Files.size(local.resolve(parts.get(0)));
        assertTrue(had >= 2 * 1024 * 1024);
        CountingRemote counting = new CountingRemote(remote);
        Copier.download(counting, "a.bin", local.resolve("a.bin"), false, (d, s) -> { }, () -> false);
        assertEquals(data.length - had, counting.read.get());
        assertArrayEquals(data, Files.readAllBytes(local.resolve("a.bin")));
        assertEquals(List.of("a.bin"), names(local));
    }

    @Test
    public void anotherVersionStartsAnew() throws Exception {
        Files.write(share.resolve("a.bin"), bytes(4 * 1024 * 1024, 3));
        AtomicInteger blocks = new AtomicInteger();
        try {
            Copier.download(remote, "a.bin", local.resolve("a.bin"), false, (d, s) -> { },
                    () -> blocks.incrementAndGet() > 2);
        } catch (Failure.Cancelled e) {
            // as wanted
        }
        byte[] other = bytes(4 * 1024 * 1024, 4);
        Files.write(share.resolve("a.bin"), other);
        remote.setModified("a.bin", 1_000_000_000_000L);
        Copier.download(remote, "a.bin", local.resolve("a.bin"), false, (d, s) -> { }, () -> false);
        assertArrayEquals(other, Files.readAllBytes(local.resolve("a.bin")));
    }

    @Test
    public void aSourceThatChangesWhileCopiedIsNotTaken() throws Exception {
        Files.write(share.resolve("a.bin"), bytes(3 * 1024 * 1024, 5));
        AtomicInteger calls = new AtomicInteger();
        try {
            Copier.download(remote, "a.bin", local.resolve("a.bin"), false, (d, s) -> {
                if (calls.incrementAndGet() == 2) {
                    try {
                        Files.write(share.resolve("a.bin"), bytes(10, 6));
                    } catch (IOException e) {
                        throw new AssertionError(e);
                    }
                }
            }, () -> false);
            fail("taken");
        } catch (Copier.Changed e) {
            // as wanted
        }
        assertEquals(List.of(), names(local));
    }

    @Test
    public void nothingIsReplacedUnlessAsked() throws Exception {
        Files.writeString(share.resolve("a.txt"), "new");
        Files.writeString(local.resolve("a.txt"), "old");
        try {
            Copier.download(remote, "a.txt", local.resolve("a.txt"), false, (d, s) -> { }, () -> false);
            fail("replaced");
        } catch (FileAlreadyExistsException e) {
            assertEquals("old", Files.readString(local.resolve("a.txt")));
        }
        Copier.download(remote, "a.txt", local.resolve("a.txt"), true, (d, s) -> { }, () -> false);
        assertEquals("new", Files.readString(local.resolve("a.txt")));
        Files.writeString(local.resolve("a.txt"), "newer");
        try {
            Copier.upload(local.resolve("a.txt"), remote, "a.txt", false, (d, s) -> { }, () -> false);
            fail("replaced");
        } catch (FileAlreadyExistsException e) {
            assertEquals("new", Files.readString(share.resolve("a.txt")));
        }
        Copier.upload(local.resolve("a.txt"), remote, "a.txt", true, (d, s) -> { }, () -> false);
        assertEquals("newer", Files.readString(share.resolve("a.txt")));
        assertEquals(List.of("a.txt"), names(share));
    }

    @Test
    public void anInterruptedUploadGoesOnWhereItStopped() throws Exception {
        byte[] data = bytes(5 * 1024 * 1024 + 3, 7);
        Files.write(local.resolve("a.bin"), data);
        Files.setLastModifiedTime(local.resolve("a.bin"), java.nio.file.attribute.FileTime.fromMillis(1_500_000_000_000L));
        AtomicInteger blocks = new AtomicInteger();
        try {
            Copier.upload(local.resolve("a.bin"), remote, "a.bin", false, (d, s) -> { },
                    () -> blocks.incrementAndGet() > 2);
            fail("not stopped");
        } catch (Failure.Cancelled e) {
            // as wanted
        }
        assertEquals(1, names(share).size());
        CountingRemote counting = new CountingRemote(remote);
        Copier.upload(local.resolve("a.bin"), counting, "a.bin", false, (d, s) -> { }, () -> false);
        assertTrue(counting.written.get() < data.length - 2 * 1024 * 1024 + 1);
        assertArrayEquals(data, Files.readAllBytes(share.resolve("a.bin")));
        assertEquals(1_500_000_000_000L, Files.getLastModifiedTime(share.resolve("a.bin")).toMillis());
        assertEquals(List.of("a.bin"), names(share));
    }

    // ---- The queue

    @Test
    public void theQueueCopiesBothWaysAndRemembers() throws Exception {
        Path data = temporary.newFolder("data").toPath();
        Files.write(share.resolve("down.bin"), bytes(100_000, 8));
        Files.write(local.resolve("up.bin"), bytes(200_000, 9));
        try (Transfers queue = new Transfers(data, id -> remote, 2)) {
            queue.start();
            queue.add(List.of(
                    Transfer.of("c", false, "down.bin", local.resolve("down.bin").toString(), 100_000, false),
                    Transfer.of("c", true, "up.bin", local.resolve("up.bin").toString(), 200_000, false)));
            until(() -> !queue.busy());
            for (Transfer t : queue.all()) {
                assertEquals(t.toString(), Transfer.State.DONE, t.state());
                assertEquals(t.size(), t.done());
            }
        }
        assertArrayEquals(bytes(100_000, 8), Files.readAllBytes(local.resolve("down.bin")));
        assertArrayEquals(bytes(200_000, 9), Files.readAllBytes(share.resolve("up.bin")));
        try (Transfers again = new Transfers(data, id -> remote, 2)) {
            assertEquals(2, again.all().size());
            again.clearFinished();
            assertEquals(0, again.all().size());
        }
    }

    @Test
    public void whatMayPassIsTriedAgainAndWhatCannotWaits() throws Exception {
        Path data = temporary.newFolder("data").toPath();
        Files.write(share.resolve("a.bin"), bytes(1000, 10));
        AtomicInteger failures = new AtomicInteger(2);
        Transfers.Opener flaky = id -> { // only the network to "c" comes and goes
            if (id.equals("c") && failures.getAndDecrement() > 0) {
                throw new java.net.ConnectException("gone");
            }
            return remote;
        };
        try (Transfers queue = new Transfers(data, flaky, 1)) {
            queue.pause = 10;
            queue.start();
            queue.add(List.of(
                    Transfer.of("c", false, "a.bin", local.resolve("a.bin").toString(), 1000, false),
                    Transfer.of("d", false, "missing.bin", local.resolve("m.bin").toString(), 1000, false)));
            until(() -> !queue.busy());
            List<Transfer> all = queue.all();
            assertEquals(Transfer.State.DONE, all.get(0).state());
            assertEquals(Transfer.State.FAILED, all.get(1).state());
            assertEquals(Failure.MISSING, all.get(1).problem());
            assertEquals(1, all.get(1).attempts());
            Files.write(share.resolve("missing.bin"), bytes(5, 11));
            queue.resume(all.get(1).id());
            until(() -> !queue.busy());
            assertEquals(Transfer.State.DONE, queue.get(all.get(1).id()).state());
        }
    }

    /** A NAS that sleeps for longer than all tries took: the queue had failed, to be started by hand. */
    @Test
    public void aServerThatIsNotReachedUsesUpNoTries() throws Exception {
        Path data = temporary.newFolder("data").toPath();
        Files.write(share.resolve("a.bin"), bytes(1000, 15));
        AtomicInteger asked = new AtomicInteger();
        java.util.concurrent.atomic.AtomicBoolean awake = new java.util.concurrent.atomic.AtomicBoolean();
        Transfers.Opener asleep = id -> {
            asked.incrementAndGet();
            if (!awake.get()) {
                throw new java.net.ConnectException("asleep");
            }
            return remote;
        };
        try (Transfers queue = new Transfers(data, asleep, 1)) {
            queue.pause = 1;
            queue.start();
            queue.add(List.of(
                    Transfer.of("c", false, "a.bin", local.resolve("a.bin").toString(), 1000, false)));
            Transfer t = queue.all().get(0);
            until(() -> asked.get() > Transfers.TRIES);
            Transfer waits = queue.get(t.id());
            assertEquals(Transfer.State.WAITING, waits.state());
            assertEquals(Failure.UNREACHABLE, waits.problem());
            assertEquals(0, waits.attempts());
            awake.set(true);
            until(() -> queue.get(t.id()).state() == Transfer.State.DONE);
        }
    }

    @Test
    public void pausedGoesOnAndCancelledLeavesNothing() throws Exception {
        Path data = temporary.newFolder("data").toPath();
        byte[] big = bytes(8 * 1024 * 1024, 12);
        Files.write(share.resolve("big.bin"), big);
        Remote slow = new SlowRemote(remote);
        try (Transfers queue = new Transfers(data, id -> slow, 1)) {
            queue.start();
            Transfer t = Transfer.of("c", false, "big.bin", local.resolve("big.bin").toString(), big.length, false);
            queue.add(List.of(t));
            until(() -> queue.get(t.id()).done() > 0);
            queue.pause(t.id());
            until(() -> names(local).stream().anyMatch(Copier::isPart));
            assertEquals(Transfer.State.PAUSED, queue.get(t.id()).state());
            queue.resume(t.id());
            until(() -> queue.get(t.id()).state() == Transfer.State.RUNNING && queue.get(t.id()).done() > 1024 * 1024);
            queue.cancel(t.id());
            until(() -> names(local).isEmpty());
            assertEquals(Transfer.State.CANCELLED, queue.get(t.id()).state());
        }
    }

    @Test
    public void pausedAtTheLastMomentIsDoneAllTheSame() throws Exception {
        Path data = temporary.newFolder("data").toPath();
        byte[] some = bytes(3 * 1024 * 1024, 15);
        Files.write(share.resolve("fast.bin"), some);
        java.util.concurrent.atomic.AtomicReference<Runnable> atEnd = new java.util.concurrent.atomic.AtomicReference<>();
        Remote pausing = new CountingRemote(remote) {
            @Override
            public Entry find(String path) throws IOException {
                // the check after the copy, when all is read: "pause" comes now
                if (read.get() == some.length && atEnd.get() != null) {
                    atEnd.getAndSet(null).run();
                }
                return super.find(path);
            }
        };
        try (Transfers queue = new Transfers(data, id -> pausing, 1)) {
            Transfer t = Transfer.of("c", false, "fast.bin", local.resolve("fast.bin").toString(), some.length, false);
            atEnd.set(() -> queue.pause(t.id()));
            queue.start();
            queue.add(List.of(t));
            until(() -> atEnd.get() == null && Files.exists(local.resolve("fast.bin")));
            until(() -> !queue.get(t.id()).state().equals(Transfer.State.RUNNING));
            Thread.sleep(100);
            assertEquals(Transfer.State.DONE, queue.get(t.id()).state());
            assertArrayEquals(some, Files.readAllBytes(local.resolve("fast.bin")));
        }
    }

    @Test
    public void clearingTakesTheFailedToo() throws Exception {
        Path data = temporary.newFolder("data").toPath();
        Files.write(share.resolve("ok.bin"), bytes(10, 13));
        byte[] big = bytes(32 * 1024 * 1024, 14); // paused long before its end
        Files.write(share.resolve("goes.bin"), big);
        Remote slow = new SlowRemote(remote);
        try (Transfers queue = new Transfers(data, id -> id.equals("slow") ? slow : remote, 1)) {
            queue.start();
            Transfer ok = Transfer.of("c", false, "ok.bin", local.resolve("ok.bin").toString(), 10, false);
            Transfer missing = Transfer.of("c", false, "weg.bin", local.resolve("weg.bin").toString(), 10, false);
            queue.add(List.of(ok, missing));
            until(() -> !queue.busy());
            assertEquals(Transfer.State.FAILED, queue.get(missing.id()).state());

            // one that failed half way: its part file goes with it
            Transfer goes = Transfer.of("slow", false, "goes.bin", local.resolve("goes.bin").toString(), big.length, false);
            queue.add(List.of(goes));
            until(() -> queue.get(goes.id()).done() > 0);
            queue.pause(goes.id());
            until(() -> names(local).stream().anyMatch(Copier::isPart));
            stillFor(local, 300); // the worker has seen the pause, and reads no more
            Files.delete(share.resolve("goes.bin")); // now it fails for good when resumed
            queue.resume(goes.id());
            until(() -> queue.get(goes.id()).state() == Transfer.State.FAILED);
            assertTrue(names(local) + " " + queue.get(goes.id()), names(local).stream().anyMatch(Copier::isPart));

            queue.clearFinished();
            assertEquals(List.of(), queue.all());
            until(() -> names(local).equals(List.of("ok.bin")));
        }
    }

    @Test
    public void cancellingThousandsDoesNotWaitForTheDisk() throws Exception {
        Path data = temporary.newFolder("data").toPath();
        try (Transfers queue = new Transfers(data, id -> remote, 1)) { // not started: all wait
            List<Transfer> many = new java.util.ArrayList<>();
            for (int i = 0; i < 3000; i++) {
                many.add(Transfer.of("c", false, "f" + i, local.resolve("sub" + i).resolve("f" + i).toString(), 1, false));
            }
            queue.add(many);
            long start = System.nanoTime();
            for (Transfer t : many) {
                queue.cancel(t.id());
            }
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertTrue("cancelling took " + ms + " ms", ms < 500);
            queue.clearFinished();
            assertEquals(0, queue.all().size());
        }
    }

    @Test
    public void whatRanWhenTheAppEndedGoesOnAtTheNextStart() throws Exception {
        Path data = temporary.newFolder("data").toPath();
        byte[] big = bytes(6 * 1024 * 1024, 13);
        Files.write(share.resolve("big.bin"), big);
        Transfer t = Transfer.of("c", false, "big.bin", local.resolve("big.bin").toString(), big.length, false);
        try (Transfers queue = new Transfers(data, id -> new SlowRemote(remote), 1)) {
            queue.start();
            queue.add(List.of(t));
            until(() -> queue.get(t.id()).done() > 0);
        }
        try (Transfers queue = new Transfers(data, id -> remote, 1)) {
            assertEquals(Transfer.State.WAITING, queue.get(t.id()).state());
            queue.start();
            until(() -> !queue.busy());
            assertEquals(Transfer.State.DONE, queue.get(t.id()).state());
        }
        assertArrayEquals(big, Files.readAllBytes(local.resolve("big.bin")));
    }

    // ---- Helpers

    static List<String> names(Path folder) {
        try (Stream<Path> s = Files.list(folder)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /** Waits until the sizes of the files in a folder have not changed for a while. */
    static void stillFor(Path folder, long millis) throws Exception {
        long end = System.currentTimeMillis() + 20_000;
        String before = sizes(folder);
        long since = System.currentTimeMillis();
        while (System.currentTimeMillis() - since < millis) {
            if (System.currentTimeMillis() > end) {
                fail("never still");
            }
            Thread.sleep(20);
            String now = sizes(folder);
            if (!now.equals(before)) {
                before = now;
                since = System.currentTimeMillis();
            }
        }
    }

    private static String sizes(Path folder) throws IOException {
        StringBuilder b = new StringBuilder();
        for (String n : names(folder)) {
            b.append(n).append('=').append(Files.size(folder.resolve(n))).append(';');
        }
        return b.toString();
    }

    static void until(BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + 20_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > end) {
                fail("did not happen");
            }
            Thread.sleep(10);
        }
    }

    /** Counts the bytes that go through. */
    static class CountingRemote implements Remote {
        final Remote inner;
        final AtomicLong read = new AtomicLong();
        final AtomicLong written = new AtomicLong();

        CountingRemote(Remote inner) {
            this.inner = inner;
        }

        @Override public List<Entry> list(String f) throws IOException { return inner.list(f); }
        @Override public Entry find(String p) throws IOException { return inner.find(p); }
        @Override public void makeFolder(String p) throws IOException { inner.makeFolder(p); }
        @Override public void delete(String p) throws IOException { inner.delete(p); }
        @Override public void rename(String a, String b, boolean r) throws IOException { inner.rename(a, b, r); }
        @Override public void setModified(String p, long m) throws IOException { inner.setModified(p, m); }
        @Override public String describe() { return inner.describe(); }
        @Override public boolean open() { return inner.open(); }
        @Override public void close() throws IOException { inner.close(); }

        @Override
        public InputStream read(String path, long from) throws IOException {
            InputStream in = inner.read(path, from);
            return new java.io.FilterInputStream(in) {
                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    int n = super.read(b, off, len);
                    if (n > 0) {
                        read.addAndGet(n);
                    }
                    pause();
                    return n;
                }
            };
        }

        @Override
        public OutputStream write(String path, boolean append) throws IOException {
            OutputStream out = inner.write(path, append);
            return new java.io.FilterOutputStream(out) {
                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    written.addAndGet(len);
                    pause();
                    out.write(b, off, len);
                }
            };
        }

        void pause() {
            // no pause here
        }
    }

    /** Takes 30 ms a block, so that there is time to stop it. */
    static class SlowRemote extends CountingRemote {
        SlowRemote(Remote inner) {
            super(inner);
        }

        @Override
        void pause() {
            try {
                Thread.sleep(30);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
