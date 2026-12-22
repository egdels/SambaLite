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

    /**
     * Whether a name from a share is one name only, and so safe to put after a folder of this
     * computer: not empty, not {@code .} or {@code ..}, with no separator, drive colon or control
     * character. A share does not give others, unless the server is broken or means harm: a name
     * like {@code ..\..\x} would lead out of the folder on Windows.
     */
    public static boolean isName(String name) {
        if (name == null || name.isEmpty() || name.equals(".") || name.equals("..")) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            if (c == '/' || c == '\\' || c == ':' || c < 32) {
                return false;
            }
        }
        return true;
    }

    /**
     * {@code rel}, a path of a share, as a file or folder inside {@code root} of this computer.
     *
     * @throws java.nio.file.AccessDeniedException if it would lead out of {@code root}
     */
    public static java.nio.file.Path local(java.nio.file.Path root, String rel)
            throws java.nio.file.AccessDeniedException {
        java.nio.file.Path base = root.toAbsolutePath().normalize();
        java.nio.file.Path p = base;
        for (String part : rel.split("/")) {
            if (part.isEmpty()) {
                continue;
            }
            if (!isName(part)) {
                throw new java.nio.file.AccessDeniedException(rel, null, "Not a name");
            }
            try {
                p = p.resolve(part);
            } catch (java.nio.file.InvalidPathException e) {
                // a name this computer's file system does not take (on Windows "a?b", "draft ")
                throw new java.nio.file.AccessDeniedException(rel, null, "Not a name here: " + e.getReason());
            }
        }
        p = p.normalize();
        if (!p.startsWith(base) || p.equals(base) && !rel.isBlank()) {
            throw new java.nio.file.AccessDeniedException(rel, null, "Outside " + base);
        }
        return p;
    }

    /** Whether {@code path} is {@code folder} or inside it. */
    public static boolean within(String path, String folder) {
        return folder.isEmpty() || path.equals(folder) || path.startsWith(folder + "/");
    }
}
