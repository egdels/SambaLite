package de.schliweb.sambalite.desktop.core;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Pages of PDF files as pictures, drawn by PDFium, the PDF engine of Chrome, through the Foreign
 * Function &amp; Memory API. The library is the one {@code -Dsambalite.pdfium} names; without it, or
 * where it cannot be loaded, {@link #get} fails with {@link Unavailable} and the app shows no PDF
 * pages. PDFium is not made for several threads: all calls go one after the other.
 */
@SuppressWarnings("restricted")
public final class Pdf {

    /** A page drawn: {@code width × height} pixels, 4 bytes each, blue green red alpha. */
    public record Page(int width, int height, byte[] bgra, int index, int pages) {}

    /** There is no PDFium here. */
    public static final class Unavailable extends IOException {
        private static final long serialVersionUID = 1L;

        public Unavailable(String why) {
            super(why);
        }
    }

    /** The file is locked with a password. */
    public static final class Locked extends IOException {
        private static final long serialVersionUID = 1L;

        public Locked() {
            super("PDF with a password");
        }
    }

    private static final int FPDF_ANNOT = 0x01;
    private static final int FPDF_ERR_PASSWORD = 4;
    /** Pages are drawn no bigger than this many pixels a side, whatever is asked. */
    public static final int MOST = 4096;

    private static Pdf instance;
    private static IOException failed;

    private final MethodHandle loadMemDocument;
    private final MethodHandle closeDocument;
    private final MethodHandle getPageCount;
    private final MethodHandle loadPage;
    private final MethodHandle closePage;
    private final MethodHandle pageWidth;
    private final MethodHandle pageHeight;
    private final MethodHandle bitmapCreate;
    private final MethodHandle bitmapFillRect;
    private final MethodHandle bitmapBuffer;
    private final MethodHandle bitmapStride;
    private final MethodHandle bitmapDestroy;
    private final MethodHandle renderPage;
    private final MethodHandle lastError;
    private final boolean longIsInt;

    /** PDFium, loaded at the first call. */
    public static synchronized Pdf get() throws IOException {
        if (instance != null) {
            return instance;
        }
        if (failed != null) {
            throw failed;
        }
        String where = System.getProperty("sambalite.pdfium");
        try {
            if (where == null || !Files.isRegularFile(Path.of(where))) {
                throw new Unavailable("No PDFium" + (where == null ? "" : " at " + where));
            }
            instance = new Pdf(Path.of(where));
            return instance;
        } catch (Unavailable e) {
            failed = e;
            throw e;
        } catch (Throwable e) { // a library for another system, a missing function
            failed = new Unavailable("PDFium cannot be loaded: " + e);
            throw failed;
        }
    }

    private Pdf(Path library) throws Throwable {
        Linker linker = Linker.nativeLinker();
        SymbolLookup lib = SymbolLookup.libraryLookup(library, Arena.global());
        // FPDF_DWORD is an unsigned long: 32 bits on Windows, 64 elsewhere.
        MemoryLayout cLong = linker.canonicalLayouts().get("long");
        longIsInt = cLong.byteSize() == 4;
        ValueLayout dword = longIsInt ? ValueLayout.JAVA_INT : ValueLayout.JAVA_LONG;
        var A = ValueLayout.ADDRESS;
        var I = ValueLayout.JAVA_INT;
        var F = ValueLayout.JAVA_FLOAT;
        MethodHandle init = handle(linker, lib, "FPDF_InitLibrary", FunctionDescriptor.ofVoid());
        loadMemDocument = handle(linker, lib, "FPDF_LoadMemDocument", FunctionDescriptor.of(A, A, I, A));
        closeDocument = handle(linker, lib, "FPDF_CloseDocument", FunctionDescriptor.ofVoid(A));
        getPageCount = handle(linker, lib, "FPDF_GetPageCount", FunctionDescriptor.of(I, A));
        loadPage = handle(linker, lib, "FPDF_LoadPage", FunctionDescriptor.of(A, A, I));
        closePage = handle(linker, lib, "FPDF_ClosePage", FunctionDescriptor.ofVoid(A));
        pageWidth = handle(linker, lib, "FPDF_GetPageWidthF", FunctionDescriptor.of(F, A));
        pageHeight = handle(linker, lib, "FPDF_GetPageHeightF", FunctionDescriptor.of(F, A));
        bitmapCreate = handle(linker, lib, "FPDFBitmap_Create", FunctionDescriptor.of(A, I, I, I));
        bitmapFillRect = handle(linker, lib, "FPDFBitmap_FillRect", FunctionDescriptor.of(I, A, I, I, I, I, dword));
        bitmapBuffer = handle(linker, lib, "FPDFBitmap_GetBuffer", FunctionDescriptor.of(A, A));
        bitmapStride = handle(linker, lib, "FPDFBitmap_GetStride", FunctionDescriptor.of(I, A));
        bitmapDestroy = handle(linker, lib, "FPDFBitmap_Destroy", FunctionDescriptor.ofVoid(A));
        renderPage = handle(linker, lib, "FPDF_RenderPageBitmap", FunctionDescriptor.ofVoid(A, A, I, I, I, I, I, I));
        lastError = handle(linker, lib, "FPDF_GetLastError", FunctionDescriptor.of(dword));
        init.invokeExact();
    }

    private static MethodHandle handle(Linker linker, SymbolLookup lib, String name, FunctionDescriptor d) {
        return linker.downcallHandle(lib.find(name).orElseThrow(() -> new UnsatisfiedLinkError(name)), d);
    }

    /**
     * Draws a page of a PDF so that it fits into {@code width × height} pixels, on white.
     *
     * @param index the page, from 0; past the last one the last one is drawn
     */
    public Page render(byte[] pdf, int index, int width, int height) throws IOException {
        if (width < 1 || height < 1) {
            throw new IllegalArgumentException(width + "×" + height);
        }
        synchronized (Pdf.class) {
            try (Arena arena = Arena.ofConfined()) {
                // PDFium reads from this memory as long as the document is open
                MemorySegment data = arena.allocate(Math.max(1, pdf.length));
                MemorySegment.copy(pdf, 0, data, ValueLayout.JAVA_BYTE, 0, pdf.length);
                MemorySegment doc = (MemorySegment) loadMemDocument.invokeExact(data, pdf.length, MemorySegment.NULL);
                if (doc.equals(MemorySegment.NULL)) {
                    long error = longIsInt ? Integer.toUnsignedLong(lastErrorInt()) : lastErrorLong();
                    if (error == FPDF_ERR_PASSWORD) {
                        throw new Locked();
                    }
                    throw new IOException("Not a PDF that can be read (PDFium error " + error + ")");
                }
                try {
                    int pages = (int) getPageCount.invokeExact(doc);
                    if (pages < 1) {
                        throw new IOException("A PDF without pages");
                    }
                    int at = Math.max(0, Math.min(index, pages - 1));
                    MemorySegment page = (MemorySegment) loadPage.invokeExact(doc, at);
                    if (page.equals(MemorySegment.NULL)) {
                        throw new IOException("Page " + (at + 1) + " cannot be read");
                    }
                    try {
                        return draw(page, at, pages, width, height);
                    } finally {
                        closePage.invokeExact(page);
                    }
                } finally {
                    closeDocument.invokeExact(doc);
                }
            } catch (IOException | RuntimeException | Error e) {
                throw e;
            } catch (Throwable e) {
                throw new IOException(e);
            }
        }
    }

    private Page draw(MemorySegment page, int index, int pages, int most, int mostHigh) throws Throwable {
        float w = (float) pageWidth.invokeExact(page);
        float h = (float) pageHeight.invokeExact(page);
        if (!(w > 0) || !(h > 0)) {
            throw new IOException("A page without size");
        }
        double scale = Math.min(Math.min(most, MOST) / (double) w, Math.min(mostHigh, MOST) / (double) h);
        int width = Math.max(1, (int) Math.round(w * scale));
        int height = Math.max(1, (int) Math.round(h * scale));
        MemorySegment bitmap = (MemorySegment) bitmapCreate.invokeExact(width, height, 1);
        if (bitmap.equals(MemorySegment.NULL)) {
            throw new IOException("No memory for a page of " + width + "×" + height);
        }
        try {
            // white below the page: a PDF draws on paper, not on nothing
            int filled = longIsInt ? (int) bitmapFillRect.invokeExact(bitmap, 0, 0, width, height, 0xFFFFFFFF)
                    : (int) bitmapFillRect.invokeExact(bitmap, 0, 0, width, height, 0xFFFFFFFFL);
            assert filled != 0 : "FPDFBitmap_FillRect";
            renderPage.invokeExact(bitmap, page, 0, 0, width, height, 0, FPDF_ANNOT);
            int stride = (int) bitmapStride.invokeExact(bitmap);
            MemorySegment buffer = ((MemorySegment) bitmapBuffer.invokeExact(bitmap))
                    .reinterpret((long) stride * height);
            byte[] bgra = new byte[width * height * 4];
            for (int y = 0; y < height; y++) {
                MemorySegment.copy(buffer, ValueLayout.JAVA_BYTE, (long) y * stride, bgra, y * width * 4, width * 4);
            }
            return new Page(width, height, bgra, index, pages);
        } finally {
            bitmapDestroy.invokeExact(bitmap);
        }
    }

    private int lastErrorInt() throws Throwable {
        return (int) lastError.invokeExact();
    }

    private long lastErrorLong() throws Throwable {
        return (long) lastError.invokeExact();
    }
}
