package de.schliweb.sambalite.desktop.core;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import javax.imageio.ImageIO;
import org.junit.Test;

/** The way up and the small picture are read from the beginning of a photo. */
public class ExifTest {

    /** A JPEG, its left half of one colour and its right half of another. */
    public static byte[] jpeg(int width, int height, int left, int right) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                image.setRGB(x, y, x < width / 2 ? left : right);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(image, "jpg", out);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    /**
     * A JPEG as a camera writes it: with the way up, a small picture if one is given, and
     * {@code filling} bytes of notes before the picture itself.
     */
    public static byte[] photo(byte[] jpeg, int orientation, byte[] thumbnail, int filling, boolean little) {
        ByteArrayOutputStream tiff = new ByteArrayOutputStream();
        tiff.writeBytes(little ? new byte[] {'I', 'I'} : new byte[] {'M', 'M'});
        tiff.writeBytes(n(42, 2, little));
        tiff.writeBytes(n(8, 4, little));
        tiff.writeBytes(n(1, 2, little)); // the first list: the way up
        tiff.writeBytes(entry(0x0112, 3, orientation, little));
        tiff.writeBytes(n(thumbnail == null ? 0 : 26, 4, little));
        if (thumbnail != null) { // the second list: where the small picture is, and how long
            tiff.writeBytes(n(2, 2, little));
            tiff.writeBytes(entry(0x0201, 4, 56, little));
            tiff.writeBytes(entry(0x0202, 4, thumbnail.length, little));
            tiff.writeBytes(n(0, 4, little));
            tiff.writeBytes(thumbnail);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1});
        out.writeBytes(n(tiff.size() + 8, 2, false));
        out.writeBytes(new byte[] {'E', 'x', 'i', 'f', 0, 0});
        out.writeBytes(tiff.toByteArray());
        for (int left = filling; left > 0; left -= 60_000) {
            int length = Math.min(left, 60_000);
            out.writeBytes(new byte[] {(byte) 0xFF, (byte) 0xFE});
            out.writeBytes(n(length + 2, 2, false));
            out.writeBytes(new byte[length]);
        }
        out.write(jpeg, 2, jpeg.length - 2);
        return out.toByteArray();
    }

    private static byte[] entry(int tag, int type, int value, boolean little) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(n(tag, 2, little));
        out.writeBytes(n(type, 2, little));
        out.writeBytes(n(1, 4, little));
        out.writeBytes(type == 3 ? n(value, 2, little) : n(value, 4, little));
        if (type == 3) {
            out.writeBytes(new byte[2]);
        }
        return out.toByteArray();
    }

    private static byte[] n(int value, int bytes, boolean little) {
        byte[] b = new byte[bytes];
        for (int i = 0; i < bytes; i++) {
            b[little ? i : bytes - 1 - i] = (byte) (value >> 8 * i);
        }
        return b;
    }

    @Test
    public void theWayUpAndTheSmallPictureAreFoundInEitherByteOrder() {
        byte[] jpeg = jpeg(40, 20, 0xFF0000, 0x0000FF);
        byte[] small = jpeg(16, 8, 0x00FF00, 0x00FF00);
        for (boolean little : new boolean[] {false, true}) {
            Exif exif = Exif.of(photo(jpeg, 6, small, 0, little));
            assertEquals(6, exif.orientation());
            assertArrayEquals(small, exif.thumbnail());
        }
        Exif without = Exif.of(photo(jpeg, 8, null, 0, true));
        assertEquals(8, without.orientation());
        assertNull(without.thumbnail());
    }

    @Test
    public void aSmallPictureThatIsCutOffIsNone() {
        byte[] small = jpeg(16, 8, 0x00FF00, 0x00FF00);
        byte[] photo = photo(jpeg(40, 20, 0, 0), 3, small, 0, false);
        Exif exif = Exif.of(Arrays.copyOf(photo, 12 + 56 + small.length - 1));
        assertEquals(3, exif.orientation());
        assertNull(exif.thumbnail());
    }

    @Test
    public void whatIsNoPhotoOfACamerasIsShownAsStored() {
        byte[] jpeg = jpeg(40, 20, 0, 0);
        byte[] photo = photo(jpeg, 6, null, 0, false);
        byte[][] none = {new byte[0], {1, 2, 3, 4, 5, 6, 7, 8}, jpeg, Arrays.copyOf(photo, 20),
            photo(jpeg, 9, null, 0, false)};
        for (byte[] b : none) {
            assertEquals(1, Exif.of(b).orientation());
            assertNull(Exif.of(b).thumbnail());
        }
        // lists that point outside the block, or at themselves
        for (int i = 12; i < photo.length && i < 60; i++) {
            byte[] broken = photo.clone();
            broken[i] = (byte) 0xFF;
            Exif.of(broken);
        }
    }
}
