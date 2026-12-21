package de.schliweb.sambalite.desktop.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/** PDFium, for real: the build puts it beside the tests. */
public class PdfTest {

    /** A PDF of pages of one colour each, in a frame of white: {@code r g b} from 0 to 1. */
    public static byte[] pdf(int width, int height, String... colours) {
        List<String> objects = new ArrayList<>();
        StringBuilder kids = new StringBuilder();
        objects.add("<< /Type /Catalog /Pages 2 0 R >>");
        objects.add(null); // the pages, below, when their number is known
        for (String colour : colours) {
            int pageNumber = objects.size() + 1;
            String content = colour + " rg " + width / 4 + " " + height / 4 + " " + width / 2 + " " + height / 2 + " re f";
            objects.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + width + " " + height + "] /Contents "
                    + (pageNumber + 1) + " 0 R >>");
            objects.add("<< /Length " + content.length() + " >>\nstream\n" + content + "\nendstream");
            kids.append(pageNumber).append(" 0 R ");
        }
        objects.set(1, "<< /Type /Pages /Kids [" + kids + "] /Count " + colours.length + " >>");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Integer> at = new ArrayList<>();
        write(out, "%PDF-1.4\n");
        for (int i = 0; i < objects.size(); i++) {
            at.add(out.size());
            write(out, (i + 1) + " 0 obj\n" + objects.get(i) + "\nendobj\n");
        }
        int xref = out.size();
        StringBuilder table = new StringBuilder("xref\n0 " + (objects.size() + 1) + "\n0000000000 65535 f \n");
        for (int a : at) {
            table.append(String.format("%010d 00000 n \n", a));
        }
        write(out, table + "trailer\n<< /Size " + (objects.size() + 1) + " /Root 1 0 R >>\nstartxref\n" + xref + "\n%%EOF\n");
        return out.toByteArray();
    }

    private static void write(ByteArrayOutputStream out, String s) {
        out.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    /** The pixel's colour as 0xRRGGBB. */
    static int rgb(Pdf.Page p, int x, int y) {
        int i = (y * p.width() + x) * 4;
        return (p.bgra()[i + 2] & 0xFF) << 16 | (p.bgra()[i + 1] & 0xFF) << 8 | p.bgra()[i] & 0xFF;
    }

    @Test
    public void pagesAreDrawnToTheSizeAsked() throws Exception {
        byte[] doc = pdf(600, 800, "1 0 0", "0 0 1");
        Pdf.Page first = Pdf.get().render(doc, 0, 300, 300);
        assertEquals(2, first.pages());
        assertEquals(300, first.height()); // as high as it may be, and as wide as fits
        assertEquals(225, first.width());
        assertEquals(0xFF0000, rgb(first, first.width() / 2, first.height() / 2));
        assertEquals(0xFFFFFF, rgb(first, 2, 2));
        Pdf.Page second = Pdf.get().render(doc, 1, 120, 1000);
        assertEquals(120, second.width());
        assertEquals(1, second.index());
        assertEquals(0x0000FF, rgb(second, 60, second.height() / 2));
        assertEquals(1, Pdf.get().render(doc, 7, 50, 50).index()); // past the end: the last
    }

    @Test
    public void whatIsNoPdfIsRefused() throws Exception {
        for (byte[] bad : List.of(new byte[0], "Hallo".getBytes(StandardCharsets.UTF_8),
                java.util.Arrays.copyOf(pdf(100, 100, "1 0 0"), 40))) {
            try {
                Pdf.get().render(bad, 0, 100, 100);
                fail("drawn: " + bad.length + " bytes");
            } catch (IOException e) {
                assertTrue(e.getMessage(), !(e instanceof Pdf.Unavailable));
            }
        }
    }

    @Test
    public void manyAtOnceGoOneAfterTheOther() throws Exception {
        byte[] doc = pdf(200, 200, "0 1 0");
        List<Thread> threads = new ArrayList<>();
        List<Throwable> problems = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < 8; i++) {
            Thread t = new Thread(() -> {
                try {
                    for (int n = 0; n < 20; n++) {
                        assertEquals(0x00FF00, rgb(Pdf.get().render(doc, 0, 64, 64), 32, 32));
                    }
                } catch (Throwable e) {
                    problems.add(e);
                }
            });
            threads.add(t);
            t.start();
        }
        for (Thread t : threads) {
            t.join();
        }
        assertEquals(List.of(), problems);
    }
}
