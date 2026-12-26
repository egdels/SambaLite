package de.schliweb.sambalite.desktop.ui;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import de.schliweb.sambalite.desktop.core.Connection;
import de.schliweb.sambalite.desktop.core.Connections;
import de.schliweb.sambalite.desktop.core.FolderRemote;
import de.schliweb.sambalite.desktop.core.Remote;
import de.schliweb.sambalite.desktop.core.Secrets;
import de.schliweb.sambalite.desktop.core.Transfers;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javafx.application.Platform;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.WritableImage;
import javafx.stage.Stage;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;

/**
 * A window that is never shown, and the hands to use it: nobody's work is disturbed. Its server
 * is a folder: each folder in {@link #server} is a share. Passwords are kept in memory; a share
 * asks for the password {@link #PASSWORD} where a connection has a user.
 */
abstract class Trial {

    static final String PASSWORD = "geheim";

    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    static volatile Throwable unexpected;
    MainWindow window;
    Path data;
    Path server;
    Path home;
    Connections connections;
    Secrets secrets;
    Sessions sessions;
    Transfers transfers;
    de.schliweb.sambalite.desktop.core.Syncs syncs;
    /** Questions asked, with the words; answered by {@link #answer}. */
    final List<String> asked = new ArrayList<>();
    /** What the next question gets; {@code null} for the first button that says yes. */
    volatile String answer;
    /** Fills in the next dialog; it is confirmed afterwards. Without one, a dialog is a mistake. */
    final List<Consumer<Dialog<?>>> fillers = new ArrayList<>();
    /** Files shown with the system's app. */
    final List<Path> shown = new ArrayList<>();
    Path folderChosen;
    /** Whether the server wants a login even to list its shares. */
    volatile boolean anonymousRefused;
    List<Path> filesChosen;
    Path fileChosen;
    Path savedAs;

    @BeforeClass
    public static void startFx() throws Exception {
        CountDownLatch ready = new CountDownLatch(1);
        try {
            Platform.startup(ready::countDown);
            Platform.setImplicitExit(false);
        } catch (IllegalStateException e) {
            ready.countDown(); // it runs since the tests before
        }
        assertTrue(ready.await(30, TimeUnit.SECONDS));
        run(() -> Thread.currentThread().setUncaughtExceptionHandler((thread, e) -> unexpected = e));
    }

    @Before
    public void open() throws Exception {
        data = temporary.newFolder("data").toPath();
        server = temporary.newFolder("server").toPath();
        home = temporary.newFolder("home").toPath();
        secrets = new Secrets.Memory(true);
        // Light, whatever the system is: the pictures are the same everywhere.
        Files.writeString(data.resolve("settings.json"), "{\"looks\": \"light\"}");
        start();
    }

    /** Starts the window anew, on the same data, as the app would at its next start. */
    void start() throws IOException {
        connections = new Connections(data);
        sessions = new Sessions(connections, secrets, new Sessions.Dialer() {
            @Override
            public Remote dial(Connection c, String password) throws IOException {
                check(c, password);
                Path share = server.resolve(c.share());
                if (c.share().isEmpty() || !Files.isDirectory(share)) {
                    throw new java.nio.file.NoSuchFileException(c.share());
                }
                return new FolderRemote(share) {
                    @Override
                    public String describe() {
                        return "SMB 3.1.1, AES-128-GCM";
                    }
                };
            }

            @Override
            public List<String> shares(Connection c, String password) throws IOException {
                check(c, password);
                try (Stream<Path> all = Files.list(server)) {
                    return all.filter(Files::isDirectory).map(p -> p.getFileName().toString()).sorted().toList();
                }
            }

            private void check(Connection c, String password) throws IOException {
                boolean anonymous = c.guest() || c.user().isEmpty();
                if (anonymous ? anonymousRefused : !PASSWORD.equals(password)) {
                    throw new IOException("STATUS_LOGON_FAILURE", new com.hierynomus.mssmb2.SMBApiException(
                            0xC000006DL, com.hierynomus.mssmb2.SMB2MessageCommandCode.SMB2_SESSION_SETUP,
                            "STATUS_LOGON_FAILURE", null));
                }
            }
        });
        transfers = new Transfers(data, sessions, 2);
        syncs = new de.schliweb.sambalite.desktop.core.Syncs(data, sessions);
        window = get(() -> {
            Stage stage = new Stage();
            stage.setX(0);
            stage.setY(0);
            MainWindow made = new MainWindow(stage, new Settings(data), connections, sessions, transfers, syncs);
            made.answers = (words, buttons) -> {
                asked.add(words);
                for (ButtonType b : buttons) {
                    if (answer == null ? b.getButtonData() == ButtonBar.ButtonData.OK_DONE
                            || b.getButtonData() == ButtonBar.ButtonData.YES : b.getText().equals(answer)) {
                        return b;
                    }
                }
                return ButtonType.CANCEL;
            };
            made.dialogs = this::fill;
            made.showFile = shown::add;
            made.chooseFolder = (title, start) -> folderChosen;
            made.chooseFiles = title -> filesChosen;
            made.openFile = title -> fileChosen;
            made.saveAs = (title, name) -> savedAs;
            return made;
        });
        transfers.start();
        syncs.start();
        idle();
    }

    private Optional<?> fill(Dialog<?> dialog) {
        if (fillers.isEmpty()) {
            throw new AssertionError("Not expected: " + dialog.getTitle());
        }
        Consumer<Dialog<?>> filler = fillers.remove(0);
        try {
            filler.accept(dialog);
        } catch (Cancel e) {
            return Optional.empty();
        }
        if (dialog.getResult() != null) { // the filler said what to give
            return Optional.of(dialog.getResult());
        }
        ButtonType ok = dialog.getDialogPane().getButtonTypes().stream()
                .filter(b -> b.getButtonData() == ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow();
        var button = dialog.getDialogPane().lookupButton(ok);
        if (button != null && button.isDisabled()) {
            throw new AssertionError("Cannot be confirmed: " + dialog.getTitle());
        }
        return Optional.ofNullable(dialog.getResultConverter().call(ok));
    }

    /** The next dialog is closed without an answer. */
    void cancelNextDialog() {
        fillers.add(d -> {
            throw new Cancel();
        });
    }

    /** Thrown by a filler to close a dialog without a result. */
    static final class Cancel extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    @After
    public void close() throws Exception {
        if (window != null) {
            run(() -> window.stage.close());
        }
        if (syncs != null) {
            syncs.close();
        }
        if (transfers != null) {
            transfers.close();
        }
        if (sessions != null) {
            sessions.close();
        }
        Throwable e = unexpected;
        unexpected = null;
        if (e != null) {
            throw new AssertionError(e);
        }
    }

    // ---- Running things on JavaFX's thread

    static <T> T get(Supplier<T> what) {
        if (Platform.isFxApplicationThread()) {
            return what.get();
        }
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> problem = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Platform.runLater(() -> {
            try {
                result.set(what.get());
            } catch (Throwable e) {
                problem.set(e);
            }
            done.countDown();
        });
        try {
            if (!done.await(60, TimeUnit.SECONDS)) {
                StringBuilder dump = new StringBuilder("JavaFX hangs. Threads:\n");
                for (var t : java.lang.management.ManagementFactory.getThreadMXBean().dumpAllThreads(true, true)) {
                    dump.append(t.toString());
                    if (t.getStackTrace().length > 8) { // ThreadInfo.toString cuts at 8 frames
                        for (int i = 8; i < Math.min(40, t.getStackTrace().length); i++) {
                            dump.append("\tat ").append(t.getStackTrace()[i]).append('\n');
                        }
                    }
                }
                System.err.println(dump);
                throw new AssertionError("JavaFX hangs; the threads are in the test's output");
            }
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        if (problem.get() instanceof Cancel) {
            return null;
        }
        if (problem.get() != null) {
            throw new AssertionError(problem.get());
        }
        return result.get();
    }

    static void run(Runnable what) {
        get(() -> {
            what.run();
            return null;
        });
    }

    void until(String what, BooleanSupplier reached) {
        for (int i = 0; i < 800; i++) {
            if (get(reached::getAsBoolean)) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
        picture("stuck");
        throw new AssertionError("Did not happen: " + what + "; message: " + message());
    }

    /** Waits until the window's work is done, and the queue's. */
    void idle() {
        if (Platform.isFxApplicationThread()) { // in a dialog: as its own loop of events would
            Object key = new Object();
            long end = System.currentTimeMillis() + 20_000;
            // The loop is left once only: on a slow machine the timer ticks again before the loop
            // has ended, and leaving a loop that is no longer running is an error
            boolean[] left = {false};
            javafx.animation.Timeline poll = new javafx.animation.Timeline(new javafx.animation.KeyFrame(
                    javafx.util.Duration.millis(20), e -> {
                        if (!left[0] && (!window.work.isBusy() || System.currentTimeMillis() > end)) {
                            left[0] = true;
                            Platform.exitNestedEventLoop(key, null);
                        }
                    }));
            poll.setCycleCount(javafx.animation.Animation.INDEFINITE);
            poll.play();
            Platform.enterNestedEventLoop(key);
            poll.stop();
            assertTrue("still busy", !window.work.isBusy());
            return;
        }
        run(() -> { });
        until("idle", () -> !window.work.isBusy() && !transfers.busy());
        run(() -> { });
    }

    String message() {
        return get(() -> window.message.getText());
    }

    List<String> names() {
        return get(() -> window.items.stream().map(Remote.Entry::name).toList());
    }

    void select(String... names) {
        run(() -> {
            window.table.getSelectionModel().clearSelection();
            for (String n : names) {
                Remote.Entry e = window.items.stream().filter(x -> x.name().equals(n)).findFirst().orElseThrow(
                        () -> new AssertionError("No " + n + " in " + window.items));
                window.table.getSelectionModel().select(e);
            }
        });
    }

    Path file(Path folder, String name, String text) throws IOException {
        Files.createDirectories(folder);
        return Files.writeString(folder.resolve(name), text);
    }

    /** A connection to a share, already kept, with a password if it has a user. */
    Connection connection(String name, String share, String user) throws IOException {
        Files.createDirectories(server.resolve(share));
        Connection c = Connection.of(name, "nas", Connection.PORT, share)
                .withCredentials(user, user.isEmpty(), false);
        connections.put(c);
        if (!user.isEmpty()) {
            secrets.put(c.id(), PASSWORD);
        }
        run(() -> window.reloadConnections());
        return c;
    }

    void connect(Connection c) {
        run(() -> window.connect(c));
        idle();
        assertNotNull("not connected: " + message(), get(() -> window.remote));
    }

    // ---- Pictures

    WritableImage draw() {
        return get(() -> window.stage.getScene().snapshot(null));
    }

    void picture(String name) {
        picture(name, draw());
    }

    static void picture(String name, WritableImage image) {
        String to = System.getProperty("trial");
        if (to == null) {
            return;
        }
        int w = (int) image.getWidth();
        int h = (int) image.getHeight();
        int[] pixels = new int[w * h];
        image.getPixelReader().getPixels(0, 0, w, h, PixelFormat.getIntArgbInstance(), pixels, 0, w);
        var out = new java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB);
        out.setRGB(0, 0, w, h, pixels, 0, w);
        try {
            Files.createDirectories(Path.of(to));
            javax.imageio.ImageIO.write(out, "png", Path.of(to, name + ".png").toFile());
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /** A picture of a dialog, as it is filled in. */
    static void picture(String name, Dialog<?> dialog) {
        if (System.getProperty("trial") == null) {
            return;
        }
        var pane = dialog.getDialogPane();
        if (pane.getScene() == null) {
            new javafx.scene.Scene(pane);
        }
        pane.applyCss();
        pane.layout();
        pane.resize(Math.max(pane.prefWidth(-1), 420), pane.prefHeight(-1));
        pane.layout();
        picture(name, pane.snapshot(null, null));
    }
}
