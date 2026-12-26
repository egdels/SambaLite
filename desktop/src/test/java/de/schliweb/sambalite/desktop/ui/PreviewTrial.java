package de.schliweb.sambalite.desktop.ui;

import static de.schliweb.sambalite.desktop.ui.Texts.text;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import de.schliweb.sambalite.desktop.core.Exif;
import de.schliweb.sambalite.desktop.core.ExifTest;
import de.schliweb.sambalite.desktop.core.PdfTest;
import de.schliweb.sambalite.desktop.core.Remote;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import javafx.scene.control.TextArea;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import org.junit.Test;

/** Pictures, PDFs and texts are shown beside the list, and small in it. */
public class PreviewTrial extends Trial {

    /** A picture of one colour, as a BMP file: JavaFX reads those, and it is simple to write. */
    static byte[] bmp(int width, int height, int rgb) {
        int row = (width * 3 + 3) / 4 * 4;
        int size = 54 + row * height;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {'B', 'M'});
        int[] header = {size, 0, 54, 40, width, height};
        for (int v : header) {
            out.writeBytes(le(v));
        }
        out.writeBytes(new byte[] {1, 0, 24, 0}); // one plane, 24 bits
        for (int i = 0; i < 6; i++) {
            out.writeBytes(le(0));
        }
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                out.write(rgb & 0xFF);
                out.write(rgb >> 8 & 0xFF);
                out.write(rgb >> 16 & 0xFF);
            }
            out.writeBytes(new byte[row - width * 3]);
        }
        return out.toByteArray();
    }

    private static byte[] le(int v) {
        return new byte[] {(byte) v, (byte) (v >> 8), (byte) (v >> 16), (byte) (v >> 24)};
    }

    private static int colour(Image image, double x, double y) {
        return image.getPixelReader().getArgb((int) (image.getWidth() * x), (int) (image.getHeight() * y)) & 0xFFFFFF;
    }

    private void showWindow() {
        run(() -> { // cells and sizes come with a window on the screen; this one cannot be seen
            window.stage.setOpacity(0);
            window.stage.show();
        });
    }

    private void choose(String... names) {
        select(names);
        until("shown", () -> {
            PreviewPane p = window.previewPane;
            return p.showing() != null && !(p.showing() instanceof javafx.scene.control.ProgressIndicator)
                    && (names.length > 1 ? p.name.getText().equals(text("preview.many", Texts.number(names.length)))
                            : p.entry() != null && p.entry().name().equals(names[0]));
        });
        idle();
    }

    @Test
    public void picturesPdfsAndTextsAreShown() throws Exception {
        Path daten = server.resolve("Daten");
        Files.createDirectories(daten);
        Files.write(daten.resolve("foto.bmp"), bmp(200, 100, 0xFF0000));
        Files.write(daten.resolve("brief.pdf"), PdfTest.pdf(600, 800, "0 0.6 0", "0 0 1"));
        Files.writeString(daten.resolve("notiz.txt"), "Hallo Welt, äöü ß\nZweite Zeile");
        Files.write(daten.resolve("archiv.zip"), new byte[] {80, 75, 5, 6});
        connect(connection("NAS", "Daten", ""));
        showWindow();

        choose("notiz.txt");
        assertTrue(get(() -> window.previewPane.showing()) instanceof TextArea);
        assertEquals("Hallo Welt, äöü ß\nZweite Zeile", get(() -> window.previewPane.textArea.getText()));
        assertEquals("notiz.txt", get(() -> window.previewPane.name.getText()));

        choose("foto.bmp");
        assertTrue(get(() -> window.previewPane.showing()) instanceof ImageView);
        Image photo = get(() -> window.previewPane.picture.getImage());
        assertEquals(2.0, photo.getWidth() / photo.getHeight(), 0.05);
        assertEquals(0xFF0000, colour(photo, 0.5, 0.5));

        choose("brief.pdf");
        assertEquals(text("preview.page", "1", "2"), get(() -> window.previewPane.pageLabel.getText()));
        assertEquals(0x009900, colour(get(() -> window.previewPane.picture.getImage()), 0.5, 0.5), 0x0F0F0F);
        picture("11-preview-pdf");
        run(() -> window.previewPane.turn(1));
        until("turned", () -> window.previewPane.pageLabel.getText().equals(text("preview.page", "2", "2")));
        assertEquals(text("preview.page", "2", "2"), get(() -> window.previewPane.pageLabel.getText()));
        assertEquals(0x0000FF, colour(get(() -> window.previewPane.picture.getImage()), 0.5, 0.5));
        assertTrue(get(() -> window.previewPane.next.isDisable()));

        choose("archiv.zip");
        assertEquals(text("preview.none"), get(() -> window.previewPane.says()));

        choose("notiz.txt", "foto.bmp");
        assertEquals(text("preview.many", "2"), get(() -> window.previewPane.name.getText()));

        run(() -> window.showPreview(false));
        assertEquals(1, (int) get(() -> window.previewPane.node.getParent() == null ? 1 : 0));
        run(() -> window.showPreview(true));
        choose("foto.bmp");
        picture("12-preview-photo");
    }

    /** Within 0x0F of each other in each colour. */
    private static void assertEquals(int expected, int actual, int slack) {
        for (int shift = 0; shift <= 16; shift += 8) {
            int a = expected >> shift & 0xFF;
            int b = actual >> shift & 0xFF;
            assertTrue(String.format("%06X is not near %06X", actual, expected), Math.abs(a - b) <= (slack >> shift & 0xFF));
        }
    }

    private static void assertEquals(int expected, int actual) {
        org.junit.Assert.assertEquals(String.format("%06X", expected), String.format("%06X", actual));
    }

    private static void assertEquals(long expected, long actual) {
        org.junit.Assert.assertEquals(expected, actual);
    }

    private static void assertEquals(Object expected, Object actual) {
        org.junit.Assert.assertEquals(expected, actual);
    }

    private static void assertEquals(double expected, double actual, double delta) {
        org.junit.Assert.assertEquals(expected, actual, delta);
    }

    @Test
    public void picturesAndPdfsGetSmallPicturesInTheList() throws Exception {
        Path daten = server.resolve("Daten");
        Files.createDirectories(daten);
        Files.write(daten.resolve("rot.bmp"), bmp(64, 64, 0xFF0000));
        Files.write(daten.resolve("blatt.pdf"), PdfTest.pdf(300, 300, "0 0 1"));
        Files.writeString(daten.resolve("text.txt"), "x");
        connect(connection("NAS", "Daten", ""));
        run(() -> window.showPreview(false));
        showWindow();
        until("small pictures", () -> thumbs().size() == 2);
        // medium at first: 64 points, made at 128 pixels, so that they stay sharp
        assertEquals(64.0, get(() -> thumbViews().get(0).getFitWidth()), 0.1);
        assertTrue(thumbs().stream().allMatch(i -> Math.max(i.getWidth(), i.getHeight()) == Previews.SIZE));
        assertTrue(get(() -> window.table.lookup(".table-row-cell").getBoundsInLocal().getHeight()) >= 64);
        picture("13-thumbnails-medium");
        for (int size : List.of(32, 96)) {
            run(() -> window.showThumbnails(size));
            until("sized " + size, () -> !thumbViews().isEmpty() && thumbViews().get(0).getFitWidth() == size);
            picture("13-thumbnails-" + (size == 32 ? "small" : "large"));
        }
        run(() -> window.showThumbnails(64));
        try (var files = Files.list(data.resolve("thumbnails"))) {
            assertEquals(2L, files.filter(p -> p.toString().endsWith(".px")).count());
        }

        // switched off: the icons again
        run(() -> window.showThumbnails(0));
        until("icons", () -> thumbs().isEmpty());

        // at the next start, from the folder of the app's, without the network
        run(() -> window.stage.close());
        transfers.close();
        start();
        connect(connections.all().get(0));
        // gone from the share once listed: its small picture can come only from the app's folder
        Files.delete(daten.resolve("rot.bmp"));
        run(() -> window.showThumbnails(64));
        showWindow();
        until("small pictures again", () -> thumbs().size() == 2);
    }

    @Test
    public void aBrokenPdfSaysSo() throws Exception {
        Path daten = server.resolve("Daten");
        Files.createDirectories(daten);
        Files.writeString(daten.resolve("kaputt.pdf"), "kein PDF");
        Files.write(daten.resolve("riesig.bmp"), new byte[0]);
        connect(connection("NAS", "Daten", ""));
        showWindow();
        choose("kaputt.pdf");
        String says = get(() -> window.previewPane.says());
        assertTrue(says, says.startsWith(text("preview.failed", "").strip()));
        choose("riesig.bmp");
        assertTrue(get(() -> window.previewPane.says()) != null);
        assertNull(get(() -> window.previewPane.picture.getImage() == null ? null : "image of an empty file"));
    }

    /** A share with one file in it, that counts what is read of it. */
    private static Remote counting(byte[] file, AtomicLong read) {
        return (Remote) Proxy.newProxyInstance(Remote.class.getClassLoader(), new Class<?>[] {Remote.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("read")) {
                        throw new UnsupportedOperationException(method.getName());
                    }
                    int from = (int) (long) args[1];
                    return new FilterInputStream(new ByteArrayInputStream(file, from, file.length - from)) {
                        @Override
                        public int read(byte[] b, int off, int len) throws IOException {
                            int n = super.read(b, off, len);
                            read.addAndGet(Math.max(0, n));
                            return n;
                        }
                    };
                });
    }

    @Test
    public void ofAPhotoWithASmallPictureInsideOnlyTheBeginningIsRead() throws Exception {
        // red and blue inside, green the photo itself; taken with the camera turned to the left
        byte[] inside = ExifTest.jpeg(160, 80, 0xFF0000, 0x0000FF);
        byte[] photo = ExifTest.photo(ExifTest.jpeg(400, 200, 0x00FF00, 0x00FF00), 8, inside, 300_000, false);
        AtomicLong read = new AtomicLong();
        Image small = Previews.small(counting(photo, read), new Remote.Entry("foto.JPG", false, photo.length, 0));
        assertEquals((long) Exif.HEAD, read.get());
        assertEquals(64.0, small.getWidth(), 0.1);
        assertEquals(128.0, small.getHeight(), 0.1);
        assertEquals(0x0000FF, colour(small, 0.5, 0.25), 0x303030); // its right is the top now
        assertEquals(0xFF0000, colour(small, 0.5, 0.75), 0x303030);

        // one too small to be shown is not used: the photo itself then, each byte read once
        byte[] tiny = ExifTest.photo(ExifTest.jpeg(400, 200, 0x00FF00, 0x00FF00), 1,
                ExifTest.jpeg(40, 20, 0xFF0000, 0xFF0000), 300_000, false);
        read.set(0);
        small = Previews.small(counting(tiny, read), new Remote.Entry("foto.jpg", false, tiny.length, 0));
        assertEquals((long) tiny.length, read.get());
        assertEquals(0x00FF00, colour(small, 0.5, 0.5), 0x303030);
    }

    @Test
    public void aPhotoTakenUprightStandsUpright() throws Exception {
        byte[] photo = ExifTest.photo(ExifTest.jpeg(400, 200, 0xFF0000, 0x0000FF), 6, null, 300_000, true);
        AtomicLong read = new AtomicLong();
        Image small = Previews.small(counting(photo, read), new Remote.Entry("foto.jpeg", false, photo.length, 0));
        assertEquals((long) photo.length, read.get());
        assertEquals(64.0, small.getWidth(), 0.1);
        assertEquals(128.0, small.getHeight(), 0.1);
        assertEquals(0xFF0000, colour(small, 0.5, 0.25), 0x303030); // its left is the top now
        assertEquals(0x0000FF, colour(small, 0.5, 0.75), 0x303030);

        // the big one beside the list goes the same way
        Image big = Previews.image(photo, 1000);
        assertEquals(500.0, big.getWidth(), 0.1);
        assertEquals(1000.0, big.getHeight(), 0.1);
        assertEquals(0xFF0000, colour(big, 0.5, 0.25), 0x303030);

        // all eight ways: where the red left half and its upper left corner come to lie
        byte[] marked = ExifTest.jpeg(400, 200, 0xFF0000, 0x0000FF);
        double[][] red = {{0.25, 0.5}, {0.75, 0.5}, {0.75, 0.5}, {0.25, 0.5}, {0.5, 0.25}, {0.5, 0.25}, {0.5, 0.75}, {0.5, 0.75}};
        for (int way = 1; way <= 8; way++) {
            Image turned = Previews.image(ExifTest.photo(marked, way, null, 0, false), 0);
            assertEquals(way >= 5 ? 200.0 : 400.0, turned.getWidth(), 0.1);
            assertEquals(0xFF0000, colour(turned, red[way - 1][0], red[way - 1][1]), 0x303030);
        }
    }

    private List<ImageView> thumbViews() {
        return get(() -> window.table.lookupAll(".thumb").stream()
                .filter(n -> n.getParent() instanceof javafx.scene.control.TableCell<?, ?> c && c.getGraphic() == n)
                .map(n -> (ImageView) ((javafx.scene.layout.StackPane) n).getChildren().get(0))
                .filter(v -> v.getImage() != null).toList());
    }

    private List<Image> thumbs() {
        return get(() -> window.table.lookupAll(".thumb").stream()
                .filter(n -> n.getParent() != null && n.getParent().isVisible() && n.getScene() != null)
                .filter(n -> n.getParent() instanceof javafx.scene.control.TableCell<?, ?> c && c.getGraphic() == n)
                .map(n -> ((ImageView) ((javafx.scene.layout.StackPane) n).getChildren().get(0)).getImage())
                .filter(i -> i != null).toList());
    }
}
