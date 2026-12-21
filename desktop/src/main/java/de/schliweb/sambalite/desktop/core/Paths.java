package de.schliweb.sambalite.desktop.core;

/**
 * Paths inside a share, written as {@code a/b/c}: no slash at the start or end, the top is the
 * empty path. Backslashes are taken as slashes.
 */
public final class Paths {

    private Paths() {}

    /** {@code \a\\b/} becomes {@code a/b}. */
    public static String normal(String path) {
        StringBuilder out = new StringBuilder();
        for (String part : path.replace('\\', '/').split("/")) {
            if (part.isEmpty() || part.equals(".")) {
                continue;
            }
            if (!out.isEmpty()) {
                out.append('/');
            }
            out.append(part);
        }
        return out.toString();
    }

    public static String join(String folder, String name) {
        return folder.isEmpty() ? name : folder + "/" + name;
    }

    /** The folder a path is in; the top for one at the top, and for the top itself. */
    public static String parent(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    /** The last part of a path. */
    public static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** Whether {@code path} is {@code folder} or inside it. */
    public static boolean within(String path, String folder) {
        return folder.isEmpty() || path.equals(folder) || path.startsWith(folder + "/");
    }
}
