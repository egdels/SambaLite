package de.schliweb.sambalite.desktop.ui;

import de.schliweb.sambalite.desktop.core.Connections;
import de.schliweb.sambalite.desktop.core.Secrets;
import de.schliweb.sambalite.desktop.core.Store;
import de.schliweb.sambalite.desktop.core.Syncs;
import de.schliweb.sambalite.desktop.core.Transfers;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.control.Alert;
import javafx.scene.image.Image;
import javafx.stage.Stage;

/** Starts the app: once per user, as two would copy the same queue. */
public final class App extends Application {

    private static App running;
    private static FileLock lock;
    private MainWindow window;
    private Sessions sessions;
    private Transfers transfers;
    private Syncs syncs;

    /** Made by JavaFX. */
    public App() {}

    static void run(String[] args) throws IOException {
        Path folder = Store.folder();
        Files.createDirectories(folder);
        FileChannel channel = FileChannel.open(folder.resolve("lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE);
        lock = channel.tryLock();
        if (lock == null) {
            System.err.println("SambaLite runs already.");
            Platform.startup(() -> {
                Alert a = new Alert(Alert.AlertType.INFORMATION, Texts.text("app.running"));
                a.setHeaderText(null);
                a.showAndWait();
                Platform.exit();
            });
            return;
        }
        launch(App.class, args);
    }

    @Override
    public void start(Stage stage) throws IOException {
        running = this;
        Path folder = Store.folder();
        Connections connections = new Connections(folder);
        Secrets secrets = Secrets.forSystem(folder);
        sessions = new Sessions(connections, secrets, Sessions.SMB);
        // four at once: many small files go up nearly twice as fast as with two (measured on a NAS)
        transfers = new Transfers(folder, sessions, 4);
        // Files opened from the share are copied here; what is older than a week goes.
        cleanOpened(folder.resolve("open"));
        syncs = new Syncs(folder, sessions);
        window = new MainWindow(stage, new Settings(folder), connections, sessions, transfers, syncs);
        for (int size : new int[] {32, 128, 256}) {
            var icon = App.class.getResourceAsStream("icon-" + size + ".png");
            if (icon != null) {
                stage.getIcons().add(new Image(icon));
            }
        }
        window.restoreWindow();
        stage.setOnCloseRequest(e -> window.quit());
        stage.show();
        transfers.start();
        syncs.start();
    }

    @Override
    public void stop() {
        if (syncs != null) {
            syncs.close();
        }
        if (transfers != null) {
            transfers.close();
        }
        if (sessions != null) {
            sessions.close();
        }
        System.exit(0); // SMBJ's threads would keep the app alive
    }

    /** Opens a web page in the browser. */
    static void showDocument(String uri) {
        if (running != null) {
            running.getHostServices().showDocument(uri);
        }
    }

    /**
     * Opens a file with the system's app for its type, or a folder in the file manager, as a
     * double click there would. Not through {@link #showDocument}: JavaFX gives files to the
     * browser on macOS and Linux.
     */
    static void openFile(Path path) {
        List<String> command = openCommand(System.getProperty("os.name", ""), path);
        Thread t = new Thread(() -> {
            try {
                Process p = new ProcessBuilder(command).redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                p.getOutputStream().close();
            } catch (IOException e) {
                System.getLogger("App").log(System.Logger.Level.WARNING, "Cannot open " + path, e);
                Platform.runLater(() -> showDocument(path.toUri().toString()));
            }
        }, "open");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Marks a file copied from a share as coming from elsewhere, as a browser marks a download:
     * Windows (Mark of the Web) and macOS (quarantine) then warn before a program or script in it
     * runs, rather than starting it on a double click. Where that cannot be done it stays unmarked.
     */
    static void markFromElsewhere(Path file) {
        String os = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT);
        try {
            if (os.contains("win")) {
                // the Internet zone: a share's file is no more to be trusted than a download
                try (var out = new java.io.FileOutputStream(file.toAbsolutePath() + ":Zone.Identifier")) {
                    out.write("[ZoneTransfer]\r\nZoneId=3\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
                }
            } else if (os.contains("mac")) {
                // not through Java's attribute view: it puts "user." in front of the name on macOS
                String value = String.format("0081;%08x;SambaLite;", System.currentTimeMillis() / 1000);
                Process p = new ProcessBuilder("/usr/bin/xattr", "-w", "com.apple.quarantine", value,
                        file.toAbsolutePath().toString()).redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
                if (p.waitFor() != 0) {
                    throw new IOException("xattr: " + p.exitValue());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (IOException | RuntimeException e) {
            System.getLogger("App").log(System.Logger.Level.WARNING, "Cannot mark " + file, e);
        }
    }

    static List<String> openCommand(String os, Path path) {
        String name = os.toLowerCase(java.util.Locale.ROOT);
        String file = path.toAbsolutePath().toString();
        if (name.contains("mac")) {
            return List.of("/usr/bin/open", file);
        }
        if (name.contains("win")) {
            String root = System.getenv().getOrDefault("SystemRoot", "C:\\Windows");
            return List.of(root + "\\explorer.exe", file);
        }
        return List.of("xdg-open", file);
    }

    private static void cleanOpened(Path open) {
        if (!Files.isDirectory(open)) {
            return;
        }
        long old = System.currentTimeMillis() - 7L * 24 * 3600 * 1000;
        try (var all = Files.list(open)) {
            for (Path p : all.toList()) {
                if (Files.getLastModifiedTime(p).toMillis() < old) {
                    // the copies are read-only, which Windows does not delete
                    try (var all2 = Files.walk(p)) {
                        all2.forEach(f -> f.toFile().setWritable(true));
                    }
                    new de.schliweb.sambalite.desktop.core.FolderRemote(open).delete(p.getFileName().toString());
                }
            }
        } catch (IOException e) {
            // tried again at the next start
        }
    }
}
