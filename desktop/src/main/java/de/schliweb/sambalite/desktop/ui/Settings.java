package de.schliweb.sambalite.desktop.ui;

import de.schliweb.sambalite.desktop.core.Json;
import de.schliweb.sambalite.desktop.core.Store;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/** What the app remembers about its window and the user's choices, in {@code settings.json}. */
final class Settings {

    final Path folder;
    private final Path file;
    private final Map<String, Object> values = new LinkedHashMap<>();

    Settings(Path folder) {
        this.folder = folder;
        this.file = folder.resolve("settings.json");
        try {
            String text = Store.read(file);
            if (text != null) {
                Map<String, Object> read = Json.object(Json.parse(text));
                if (read != null) {
                    values.putAll(read);
                }
            }
        } catch (IOException | Json.FormatException e) {
            // starts with the usual settings
        }
    }

    String get(String key, String otherwise) {
        String v = Json.string(values, key);
        return v == null ? otherwise : v;
    }

    long number(String key, long otherwise, long min, long max) {
        long v = Json.number(values, key, otherwise);
        return v < min || v > max ? otherwise : v;
    }

    boolean bool(String key, boolean otherwise) {
        return Json.bool(values, key, otherwise);
    }

    void set(String key, Object value) {
        if (value == null) {
            values.remove(key);
        } else {
            values.put(key, value instanceof Double d ? (long) (double) d : value);
        }
    }

    void save() {
        try {
            Store.write(file, Json.write(values));
        } catch (IOException e) {
            // the settings are not worth a message
        }
    }
}
