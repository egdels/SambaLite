package de.schliweb.sambalite.desktop.core;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * What a camera wrote at the beginning of a JPEG photo: which way up it is to be shown, and a small
 * picture of it. With these the list needs the first kilobytes of a photo, not all of its megabytes.
 *
 * @param orientation as EXIF counts it: 1 as stored, 3 upside down, 6 and 8 on its side, the even
 *     ones mirrored as well
 * @param thumbnail the small picture, a JPEG of its own, or {@code null} if there is none
 */
public record Exif(int orientation, byte[] thumbnail) {

    /** As much of a file as holds all of this: the block is at most 64 KB, and comes first. */
    public static final int HEAD = 128 * 1024;

    private static final Exif NONE = new Exif(1, null);
    private static final byte[] NAME = "Exif\0\0".getBytes(StandardCharsets.US_ASCII);

    /** Read from the beginning of a file; of anything that is no photo of a camera's, nothing. */
    public static Exif of(byte[] head) {
        try {
            return read(head);
        } catch (RuntimeException e) {
            return NONE; // written wrongly: shown as stored
        }
    }

    private static Exif read(byte[] b) {
        if (b.length < 4 || (b[0] & 0xFF) != 0xFF || (b[1] & 0xFF) != 0xD8) {
            return NONE;
        }
        int at = 2;
        while (at + 4 <= b.length) {
            if ((b[at] & 0xFF) != 0xFF) {
                return NONE;
            }
            int marker = b[at + 1] & 0xFF;
            if (marker == 0xFF) {
                at++; // filled up
                continue;
            }
            if (marker == 0xDA || marker == 0xD9) {
                return NONE; // the picture itself begins
            }
            int length = (b[at + 2] & 0xFF) << 8 | b[at + 3] & 0xFF;
            if (length < 2) {
                return NONE;
            }
            int start = at + 4 + NAME.length;
            if (marker == 0xE1 && start <= b.length && Arrays.equals(b, at + 4, start, NAME, 0, NAME.length)) {
                return new Tiff(b, start, Math.min(b.length, at + 2 + length)).exif();
            }
            at += 2 + length;
        }
        return NONE;
    }

    /** The block itself: lists of numbered values, their places counted from its beginning. */
    private record Tiff(byte[] b, int start, int end) {

        Exif exif() {
            if (end - start < 8) {
                return NONE;
            }
            boolean little = b[start] == 'I' && b[start + 1] == 'I';
            if (!little && !(b[start] == 'M' && b[start + 1] == 'M') || u16(2, little) != 42) {
                return NONE;
            }
            long first = u32(4, little);
            int orientation = (int) value(first, 0x0112, little);
            long second = next(first, little);
            long from = value(second, 0x0201, little);
            long length = value(second, 0x0202, little);
            byte[] thumbnail = null;
            if (from > 0 && length > 4 && from + length <= end - start
                    && (b[start + (int) from] & 0xFF) == 0xFF && (b[start + (int) from + 1] & 0xFF) == 0xD8) {
                thumbnail = Arrays.copyOfRange(b, start + (int) from, start + (int) (from + length));
            }
            return new Exif(orientation >= 1 && orientation <= 8 ? orientation : 1, thumbnail);
        }

        /** A value of a list, or -1 if the list has none of this number. */
        private long value(long list, int tag, boolean little) {
            if (!holds(list, 2)) {
                return -1;
            }
            int count = u16(list, little);
            for (int i = 0; i < count; i++) {
                long entry = list + 2 + 12L * i;
                if (!holds(entry, 12)) {
                    return -1;
                }
                if (u16(entry, little) == tag) {
                    return u16(entry + 2, little) == 3 ? u16(entry + 8, little) : u32(entry + 8, little);
                }
            }
            return -1;
        }

        /** Where the list after this one is, or -1. */
        private long next(long list, boolean little) {
            if (!holds(list, 2)) {
                return -1;
            }
            long at = list + 2 + 12L * u16(list, little);
            return holds(at, 4) ? u32(at, little) : -1;
        }

        private boolean holds(long at, int bytes) {
            return at > 0 && at + bytes <= end - start;
        }

        private int u16(long at, boolean little) {
            int a = b[start + (int) at] & 0xFF;
            int c = b[start + (int) at + 1] & 0xFF;
            return little ? c << 8 | a : a << 8 | c;
        }

        private long u32(long at, boolean little) {
            long a = u16(at, little);
            long c = u16(at + 2, little);
            return little ? c << 16 | a : a << 16 | c;
        }
    }
}
