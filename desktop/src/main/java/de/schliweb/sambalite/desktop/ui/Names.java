package de.schliweb.sambalite.desktop.ui;

import static de.schliweb.sambalite.desktop.ui.Texts.text;

import de.schliweb.sambalite.desktop.core.Copier;
import java.util.Locale;
import java.util.Set;

/** Which names a file or folder on a share may have: what Windows allows, as most servers do. */
final class Names {

    private static final String NOT_IN_NAME = "\\/:*?\"<>|";
    private static final Set<String> DEVICES = Set.of("CON", "PRN", "AUX", "NUL", "COM1", "COM2", "COM3",
            "COM4", "COM5", "COM6", "COM7", "COM8", "COM9", "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6",
            "LPT7", "LPT8", "LPT9");

    private Names() {}

    /** What is wrong with a name, or {@code null}. */
    static String problem(String name) {
        if (name.equals(".") || name.equals("..")) {
            return text("name.dots");
        }
        for (char c : name.toCharArray()) {
            if (NOT_IN_NAME.indexOf(c) >= 0 || c < 0x20) {
                return text("name.character", NOT_IN_NAME.replace("", " ").strip());
            }
        }
        if (name.endsWith(".") || name.endsWith(" ")) {
            return text("name.end");
        }
        String base = name.contains(".") ? name.substring(0, name.indexOf('.')) : name;
        if (DEVICES.contains(base.toUpperCase(Locale.ROOT))) {
            return text("name.device");
        }
        if (Copier.isPart(name)) {
            return text("name.part");
        }
        if (name.length() > 255) {
            return text("name.long");
        }
        return null;
    }
}
