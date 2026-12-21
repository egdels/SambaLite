package de.schliweb.sambalite.desktop.ui;

import de.schliweb.sambalite.desktop.core.Failure;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ResourceBundle;

/** The app's texts in the language of the system: German, otherwise English. */
final class Texts {
    private static final ResourceBundle ALL =
            ResourceBundle.getBundle("de.schliweb.sambalite.desktop.ui.texts");
    private static final DateTimeFormatter WHEN =
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT);

    private Texts() {}

    static String text(String key, Object... values) {
        String text = ALL.getString(key);
        return values.length == 0 ? text : text.formatted(values);
    }

    /** "1 file" or "1,204 files": the key with .one or .many. */
    static String count(String key, long count) {
        return text(key + (count == 1 ? ".one" : ".many"), number(count));
    }

    static String number(long number) {
        return NumberFormat.getIntegerInstance().format(number);
    }

    /** 0 B, 12 KB, 3.4 MB, 1.2 GB, in steps of 1000 as the systems show them. */
    static String size(long bytes) {
        if (bytes < 1000) {
            return bytes + " B";
        }
        String[] units = {"KB", "MB", "GB", "TB", "PB"};
        double value = bytes;
        int unit = -1;
        while (value >= 1000 && unit < units.length - 1) {
            value /= 1000;
            unit++;
        }
        NumberFormat f = NumberFormat.getNumberInstance();
        f.setMaximumFractionDigits(value < 10 ? 1 : 0);
        return f.format(value) + " " + units[unit];
    }

    static String time(long millis) {
        return millis <= 0 ? "" : WHEN.format(Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault()));
    }

    /** "1:05" or "2:03:10" for seconds. */
    static String duration(long seconds) {
        long h = seconds / 3600;
        long m = seconds / 60 % 60;
        long s = seconds % 60;
        return h > 0 ? "%d:%02d:%02d".formatted(h, m, s) : "%d:%02d".formatted(m, s);
    }

    /** What went wrong, for the user. */
    static String failure(Throwable e) {
        String message = e.getMessage();
        for (Throwable c = e; c != null && (message == null || message.isBlank()); c = c.getCause()) {
            message = c.getMessage();
        }
        return failure(Failure.of(e), message == null ? e.getClass().getSimpleName() : message);
    }

    /** What went wrong, from its kind and, for the others, its own words. */
    static String failure(Failure kind, String message) {
        Failure k = kind == null ? Failure.OTHER : kind;
        return k == Failure.OTHER ? text("failure.OTHER", message == null ? "?" : message)
                : text("failure." + k.name());
    }
}
