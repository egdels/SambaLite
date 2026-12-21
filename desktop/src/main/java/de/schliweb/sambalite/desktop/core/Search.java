package de.schliweb.sambalite.desktop.core;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Finds files and folders by name, with {@code *} for any number of characters and {@code ?} for
 * one. Without either, a name that contains the text is found. Case does not count.
 */
public final class Search {

    public enum Kind { ALL, FILES, FOLDERS }

    private final Pattern pattern;
    private final Kind kind;
    private final boolean deep;

    public Search(String query, Kind kind, boolean deep) {
        String q = query.strip();
        if (q.indexOf('*') < 0 && q.indexOf('?') < 0) {
            q = "*" + q + "*";
        }
        StringBuilder regex = new StringBuilder();
        for (char c : q.toCharArray()) {
            switch (c) {
                case '*' -> regex.append(".*");
                case '?' -> regex.append('.');
                default -> regex.append(Pattern.quote(String.valueOf(c)));
            }
        }
        this.pattern = Pattern.compile(regex.toString(),
                Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.DOTALL);
        this.kind = kind;
        this.deep = deep;
    }

    public boolean matches(Remote.Entry e) {
        if (kind == Kind.FILES && e.folder() || kind == Kind.FOLDERS && !e.folder()) {
            return false;
        }
        return pattern.matcher(e.name()).matches();
    }

    /** Folders deeper than this below the start are not searched: a loop of links on the server. */
    static final int DEEPEST = 64;

    private static int depth(String path) {
        return path.isEmpty() ? 0 : (int) path.chars().filter(c -> c == '/').count() + 1;
    }

    /**
     * Walks a folder, and with {@code deep} all below it, and hands each match over as it is found.
     * A folder that cannot be read is skipped and told to {@code skipped}.
     */
    public void run(Remote remote, String folder, Consumer<Remote.Entry> found, Consumer<String> skipped,
            BooleanSupplier cancelled) throws IOException {
        Deque<String> todo = new ArrayDeque<>();
        todo.add(Paths.normal(folder));
        int top = depth(Paths.normal(folder));
        boolean first = true;
        while (!todo.isEmpty()) {
            if (cancelled.getAsBoolean()) {
                throw new Failure.Cancelled();
            }
            String f = todo.poll();
            java.util.List<Remote.Entry> list;
            try {
                list = remote.list(f);
            } catch (IOException e) {
                if (first || Failure.of(e) == Failure.CANCELLED) {
                    throw e;
                }
                skipped.accept(f);
                continue;
            }
            first = false;
            list.sort((a, b) -> a.name().toLowerCase(Locale.ROOT).compareTo(b.name().toLowerCase(Locale.ROOT)));
            for (Remote.Entry e : list) {
                if (Copier.isPart(e.name())) {
                    continue;
                }
                if (matches(e)) {
                    found.accept(e);
                }
                if (deep && e.folder() && depth(e.path()) - top <= DEEPEST) {
                    // deeper is taken for a loop of links on the server
                    todo.add(e.path());
                }
            }
        }
    }
}
