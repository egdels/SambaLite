package de.schliweb.sambalite.desktop.ui;

import de.schliweb.sambalite.desktop.core.Pdf;
import de.schliweb.sambalite.desktop.core.Remote;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.scene.image.Image;
import javafx.scene.image.PixelFormat;
import javafx.scene.image.PixelReader;
import javafx.scene.image.WritableImage;

/**
 * Small pictures of pictures and PDFs, for the list: loaded away from the window, the last asked
 * for first, kept in memory and in a folder of the app's, so that a folder seen once comes at once
 * the next time. As the Android app, only files up to 20 MB; made at 128 pixels, so that they stay
 * sharp when shown big, and on screens with more pixels to the point.
 */
final class Previews implements AutoCloseable {

    /** What a file can be shown as. */
    enum Kind {
        IMAGE, PDF, TEXT, NONE;

        private static final Set<String> IMAGES = Set.of("jpg", "jpeg", "png", "gif", "bmp");
        private static final Set<String> TEXTS = Set.of("txt", "text", "md", "markdown", "log", "csv",
                "tsv", "json", "xml", "yml", "yaml", "ini", "conf", "cfg", "properties", "toml", "nfo",
                "srt", "sub", "vtt", "m3u", "m3u8", "pls", "cue", "html", "htm", "css", "js", "ts", "java",
                "kt", "py", "rb", "go", "rs", "c", "h", "cpp", "hpp", "cs", "swift", "sh", "bat", "ps1",
                "sql", "gradle", "tex", "rtf", "diff", "patch");

        static Kind of(String name) {
            int dot = name.lastIndexOf('.');
            String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
            return IMAGES.contains(ext) ? IMAGE : ext.equals("pdf") ? PDF : TEXTS.contains(ext) ? TEXT : NONE;
        }
    }

    /** Sides of the small pictures, in pixels. */
    static final int SIZE = 128;
    /** Bigger files get no small picture: it would cost too much of the network. */
    static final long MOST = 20L * 1024 * 1024;
    private static final long CACHE_MOST = 100L * 1024 * 1024;
    private static final long NONE_DAYS = 7;
    private static final int MAGIC = 0x534C5032; // "SLP2": 128 pixels; "SLP1" had 96, made anew

    private final Path cache;
    private final Map<String, Image> memory = new LinkedHashMap<>(256, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Image> eldest) {
            return size() > 400;
        }
    };
    /** What could not be made, so that it is not tried again and again. */
    private final Set<String> none = new java.util.HashSet<>();
    private final Deque<Runnable> jobs = new ArrayDeque<>();
    private final List<Thread> threads = new ArrayList<>();
    private volatile boolean closed;

    Previews(Path cache) {
        this.cache = cache;
        for (int i = 0; i < 2; i++) {
            Thread t = new Thread(this::work, "previews");
            t.setDaemon(true);
            t.start();
            threads.add(t);
        }
        Thread tidy = new Thread(this::tidy, "previews-tidy");
        tidy.setDaemon(true);
        tidy.start();
    }

    /** Whether a file of this name and size gets a small picture. */
    static boolean pictured(Remote.Entry e) {
        Kind k = Kind.of(e.name());
        return !e.folder() && (k == Kind.IMAGE || k == Kind.PDF) && e.size() <= MOST && e.size() > 0;
    }

    /**
     * The small picture of a file, given to {@code done} on the window's thread; at once when it is
     * known, later when it has to be made, never when it cannot be made or is no longer
     * {@code wanted}.
     */
    void picture(Remote remote, String connection, Remote.Entry e, BooleanSupplier wanted, Consumer<Image> done) {
        if (!pictured(e)) {
            return;
        }
        String key = key(connection, e);
        synchronized (this) {
            Image known = memory.get(key);
            if (known != null) {
                done.accept(known);
                return;
            }
            if (none.contains(key)) {
                return;
            }
            jobs.addFirst(() -> {
                if (!wanted.getAsBoolean()) {
                    return;
                }
                Image made;
                try {
                    made = load(remote, e, key);
                } catch (IOException x) {
                    // not read this time: asked for again when shown again, unless it cannot be read
                    // at all, which is remembered while the app runs
                    var kind = de.schliweb.sambalite.desktop.core.Failure.of(x);
                    if (kind == de.schliweb.sambalite.desktop.core.Failure.MISSING
                            || kind == de.schliweb.sambalite.desktop.core.Failure.DENIED) {
                        synchronized (this) {
                            none.add(key);
                        }
                    }
                    return;
                }
                synchronized (this) {
                    if (made == null) {
                        none.add(key);
                    } else {
                        memory.put(key, made);
                    }
                }
                if (made != null) {
                    Platform.runLater(() -> {
                        if (wanted.getAsBoolean()) {
                            done.accept(made);
                        }
                    });
                }
            });
            notifyAll();
        }
    }

    /** Drops what was asked for and not yet begun: another folder is shown. */
    synchronized void forget() {
        jobs.clear();
    }

    private void work() {
        while (!closed) {
            Runnable job;
            synchronized (this) {
                while (jobs.isEmpty()) {
                    if (closed) {
                        return;
                    }
                    try {
                        wait();
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                job = jobs.pollFirst();
            }
            try {
                job.run();
            } catch (RuntimeException e) {
                System.getLogger("Previews").log(System.Logger.Level.WARNING, "Preview failed", e);
            }
        }
    }

    /**
     * The preview, or {@code null} if there can be none (remembered). Fails when the file could not
     * be read, as when the connection broke: that is not remembered.
     */
    private Image load(Remote remote, Remote.Entry e, String key) throws IOException {
        Path file = cache.resolve(key + ".px");
        Path nothing = cache.resolve(key + ".none");
        try {
            if (Files.exists(nothing)) {
                return null;
            }
            Image cached = readCached(file);
            if (cached != null) {
                Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis()));
                return cached;
            }
        } catch (IOException ignored) {
            // made anew
        }
        byte[] bytes = readAll(remote, e.path(), MOST);
        Image made = null;
        try {
            made = Kind.of(e.name()) == Kind.PDF ? page(Pdf.get().render(bytes, 0, SIZE, SIZE)) : image(bytes, SIZE);
        } catch (Pdf.Unavailable x) {
            return null; // not on this system; nothing to remember on disk
        } catch (IOException | RuntimeException x) {
            made = null;
        }
        try {
            Files.createDirectories(cache);
            if (made == null) {
                Files.writeString(nothing, "");
            } else {
                writeCached(file, made);
            }
        } catch (IOException ignored) {
            // shown all the same
        }
        return made;
    }

    // ---- Pictures

    /** A picture from its bytes, scaled to fit into {@code most} pixels a side; null if it is none. */
    static Image image(byte[] bytes, int most) {
        Image image = new Image(new ByteArrayInputStream(bytes), most, most, true, true);
        return image.isError() || image.getWidth() < 1 ? null : image;
    }

    /** A page that PDFium drew. */
    static Image page(Pdf.Page p) {
        WritableImage image = new WritableImage(p.width(), p.height());
        image.getPixelWriter().setPixels(0, 0, p.width(), p.height(), PixelFormat.getByteBgraPreInstance(),
                p.bgra(), 0, p.width() * 4);
        return image;
    }

    /** The first {@code most} bytes of a file, or all of it when it is smaller. */
    static byte[] readAll(Remote remote, String path, long most) throws IOException {
        try (InputStream in = remote.read(path, 0)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[256 * 1024];
            long left = most;
            int n;
            while (left > 0 && (n = in.read(buffer, 0, (int) Math.min(buffer.length, left))) > 0) {
                out.write(buffer, 0, n);
                left -= n;
            }
            return out.toByteArray();
        }
    }

    /** Text, as UTF-8 when it is that, else as the Windows code page that older files have. */
    static String text(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            // cut in the middle of a character at the end, or another encoding
            try {
                int end = bytes.length;
                for (int i = 0; i < 3 && end > 0 && (bytes[end - 1] & 0xC0) == 0x80; i++) {
                    end--;
                }
                if (end > 0 && (bytes[end - 1] & 0xC0) == 0xC0) {
                    end--;
                }
                return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .decode(java.nio.ByteBuffer.wrap(bytes, 0, end)).toString();
            } catch (CharacterCodingException again) {
                return new String(bytes, Charset.forName("windows-1252"));
            }
        }
    }

    // ---- The folder they are kept in

    private static String key(String connection, Remote.Entry e) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                    (connection + "\n" + e.path() + "\n" + e.size() + "\n" + e.modified()).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException x) {
            throw new IllegalStateException(x);
        }
    }

    private static Image readCached(Path file) throws IOException {
        if (!Files.exists(file)) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(Files.newInputStream(file)))) {
            if (in.readInt() != MAGIC) {
                return null;
            }
            int w = in.readInt();
            int h = in.readInt();
            if (w < 1 || h < 1 || w > 4 * SIZE || h > 4 * SIZE) {
                return null;
            }
            byte[] pixels = in.readNBytes(w * h * 4);
            if (pixels.length != w * h * 4) {
                return null;
            }
            WritableImage image = new WritableImage(w, h);
            image.getPixelWriter().setPixels(0, 0, w, h, PixelFormat.getByteBgraPreInstance(), pixels, 0, w * 4);
            return image;
        }
    }

    private static void writeCached(Path file, Image image) throws IOException {
        int w = (int) image.getWidth();
        int h = (int) image.getHeight();
        PixelReader reader = image.getPixelReader();
        if (reader == null) {
            return;
        }
        byte[] pixels = new byte[w * h * 4];
        reader.getPixels(0, 0, w, h, PixelFormat.getByteBgraPreInstance(), pixels, 0, w * 4);
        Path part = file.resolveSibling(file.getFileName() + ".new");
        try (DataOutputStream out = new DataOutputStream(new java.io.BufferedOutputStream(Files.newOutputStream(part)))) {
            out.writeInt(MAGIC);
            out.writeInt(w);
            out.writeInt(h);
            out.write(pixels);
        }
        Files.move(part, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    /** Keeps the folder under 100 MB, the least used going first; "none" is forgotten after a week. */
    private void tidy() {
        if (!Files.isDirectory(cache)) {
            return;
        }
        record One(Path path, long size, long used) {}
        List<One> all = new ArrayList<>();
        long total = 0;
        long weekAgo = System.currentTimeMillis() - NONE_DAYS * 24 * 3600 * 1000;
        try (DirectoryStream<Path> files = Files.newDirectoryStream(cache)) {
            for (Path p : files) {
                long used = Files.getLastModifiedTime(p).toMillis();
                if (p.getFileName().toString().endsWith(".none") && used < weekAgo
                        || p.getFileName().toString().endsWith(".new")) {
                    Files.deleteIfExists(p);
                    continue;
                }
                long size = Files.size(p);
                all.add(new One(p, size, used));
                total += size;
            }
            all.sort(java.util.Comparator.comparingLong(One::used));
            for (One o : all) {
                if (total <= CACHE_MOST) {
                    break;
                }
                Files.deleteIfExists(o.path());
                total -= o.size();
            }
        } catch (IOException e) {
            // tried again at the next start
        }
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            jobs.clear();
            notifyAll();
        }
    }
}
