import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.imageio.ImageIO;

/**
 * Draws the macOS icon of the desktop app, packaging/icon.icns: java packaging/Icon.java (in desktop/)
 *
 * <p>The picture of the Swift app (../macos/scripts/icon.swift): the network tree on its blue, in a
 * tile that leaves a tenth of the canvas free on every side, with corners of 18 % of the canvas. Unlike
 * there nothing is drawn outside the tile, no shadow either: macOS 26 puts an icon whose outline it does
 * not take for an app tile on a grey plate of its own, smaller, in the Dock. The same tile as KeepAKey's
 * and MoveAPiece's, whose icons pass.
 */
public class Icon {
    public static void main(String[] args) throws IOException {
        Files.write(Path.of("packaging/icon.icns"), icns());
    }

    /** In the grid of 1024, y downwards. */
    static BufferedImage image(int size) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.scale(size / 1024.0, size / 1024.0);
        Shape tile = new RoundRectangle2D.Double(102.4, 102.4, 819.2, 819.2, 368.64, 368.64);
        // lighter at the top, as the Android blue under a light
        g.setPaint(new GradientPaint(0, 102.4f, new Color(0.36f, 0.78f, 0.93f),
                0, 921.6f, new Color(0.16f, 0.57f, 0.78f)));
        g.fill(tile);
        g.setColor(Color.WHITE);
        g.setStroke(new BasicStroke(34, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        double bar = 524;
        Path2D lines = new Path2D.Double();
        lines.moveTo(512, 384);
        lines.lineTo(512, bar);
        lines.moveTo(330, 664);
        lines.lineTo(330, bar);
        lines.lineTo(694, bar);
        lines.lineTo(694, 664);
        g.draw(lines);
        g.fill(circle(512, 384, 98));
        g.fill(circle(330, 664, 82));
        g.fill(circle(694, 664, 82));
        g.dispose();
        return image;
    }

    private static Shape circle(double x, double y, double r) {
        return new Ellipse2D.Double(x - r, y - r, 2 * r, 2 * r);
    }

    private static byte[] png(int size) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image(size), "png", out);
        return out.toByteArray();
    }

    /**
     * The sizes as Apple's iconutil writes them. The two smallest are not PNG: the Finder shows a PNG in
     * "icp4" and "icp5" as noise in its lists (as found for KeepAKey).
     */
    private static byte[] icns() throws IOException {
        Map<String, Integer> kinds = new LinkedHashMap<>();
        kinds.put("ic11", 32);
        kinds.put("ic12", 64);
        kinds.put("ic07", 128);
        kinds.put("ic13", 256);
        kinds.put("ic08", 256);
        kinds.put("ic14", 512);
        kinds.put("ic09", 512);
        kinds.put("ic10", 1024);
        ByteArrayOutputStream images = new ByteArrayOutputStream();
        images.writeBytes(block("ic04", argb(16)));
        images.writeBytes(block("ic05", argb(32)));
        for (Map.Entry<String, Integer> kind : kinds.entrySet()) {
            images.writeBytes(block(kind.getKey(), png(kind.getValue())));
        }
        return block("icns", images.toByteArray());
    }

    /** "ARGB", then alpha, red, green and blue of all pixels, each in runs of up to 128 bytes. */
    private static byte[] argb(int size) {
        int[] pixels = image(size).getRGB(0, 0, size, size, null, 0, size);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("ARGB".getBytes(StandardCharsets.US_ASCII));
        for (int shift = 24; shift >= 0; shift -= 8) {
            for (int start = 0; start < pixels.length; start += 128) {
                int count = Math.min(128, pixels.length - start);
                out.write(count - 1); // a run of bytes as they are
                for (int i = start; i < start + count; i++) {
                    out.write(pixels[i] >>> shift & 0xFF);
                }
            }
        }
        return out.toByteArray();
    }

    private static byte[] block(String name, byte[] content) {
        return ByteBuffer.allocate(8 + content.length)
                .put(name.getBytes(StandardCharsets.US_ASCII))
                .putInt(8 + content.length)
                .put(content)
                .array();
    }
}
