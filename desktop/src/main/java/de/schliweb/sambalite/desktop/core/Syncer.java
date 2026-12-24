package de.schliweb.sambalite.desktop.core;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * One run of a {@link Sync}, with the rules of the Android app:
 *
 * <ul>
 *   <li>Files are alike when size and time agree, give or take 3 seconds.
 *   <li>What changed on one side only since the last run goes to the other side; otherwise the newer
 *       one wins, by more than 3 seconds. In both directions nothing is deleted: what is gone on one
 *       side comes back from the other.
 *   <li>In one direction with mirror, what is gone at the source goes at the target too, into
 *       {@code .sambalite-trash/<time>/} if so chosen; but not when the source could not be read
 *       whole, when it is empty, or when more than half of more than 100 files would go.
 * </ul>
 */
public final class Syncer {

    /** Times that differ by no more than this are the same: FAT and some servers keep 2 seconds. */
    static final long TOLERANCE = 3000;
    /** A mirror does not delete more than this many... */
    static final int MOST_GONE = 100;
    /** ...when that is also more than this part of all files known. */
    static final double MOST_GONE_PART = 0.5;
    public static final String TRASH = ".sambalite-trash";
    /** Files the systems make for themselves; not passed on. */
    static final Set<String> IGNORED = Set.of(".DS_Store", "Thumbs.db", "desktop.ini", ".localized");
    /** Folders deeper than this are taken for a loop of links on the server. */
    static final int DEEPEST = 64;
    /** Room kept free on this computer, beyond the file. */
    static final long ROOM = 64L * 1024 * 1024;
    private static final String FORBIDDEN = "\\/:*?\"<>|";

    /** Hears where a run is. */
    public interface Listener {
        void at(String path, int done);
    }

    private static final class Stop extends IOException {
        private static final long serialVersionUID = 1L;
        final Failure kind;

        Stop(Failure kind, String message, Throwable cause) {
            super(message, cause);
            this.kind = kind;
        }
    }

    private final Sync sync;
    private final Remote remote;
    private final SyncState state;
    private final BooleanSupplier cancelled;
    private final Listener listener;
    private final Path localRoot;
    private final String remoteRoot;
    private final List<Sync.Line> lines = new ArrayList<>();
    private int uploaded;
    /** Folders and files here that are links, by path: a mirror deletes nothing at or under them. */
    private final Set<String> linked = new HashSet<>();
    /** Groups of names on the share that are one file here, by their key: reported once. */
    private final Set<String> twinsTold = new HashSet<>();
    private int downloaded;
    private int removed;
    private int failed;
    private String held;
    private String trashStamp;

    private Syncer(Sync sync, Remote remote, SyncState state, BooleanSupplier cancelled, Listener listener) {
        this.sync = sync;
        this.remote = remote;
        this.state = state;
        this.cancelled = cancelled;
        this.listener = listener == null ? (p, d) -> {} : listener;
        this.localRoot = Path.of(sync.local()).toAbsolutePath().normalize();
        this.remoteRoot = Paths.normal(sync.remote());
    }

    public static Sync.Run run(Sync sync, Remote remote, SyncState state, BooleanSupplier cancelled,
            Listener listener) {
        return new Syncer(sync, remote, state, cancelled, listener).run();
    }

    private Sync.Run run() {
        long started = System.currentTimeMillis();
        String problem = null;
        String message = null;
        try {
            if (!Files.isDirectory(localRoot)) {
                throw new Stop(Failure.MISSING, localRoot.toString(), null);
            }
            makeRemoteFolders(remoteRoot);
            switch (sync.direction()) {
                case UP -> {
                    up(localRoot, remoteRoot, "");
                    if (sync.mirrors()) {
                        mirrorUp();
                    }
                }
                case DOWN -> {
                    down(remoteRoot, localRoot, "", true);
                    if (sync.mirrors()) {
                        mirrorDown();
                    }
                }
                case BOTH -> {
                    up(localRoot, remoteRoot, "");
                    down(remoteRoot, localRoot, "", false);
                }
            }
            stopIfCancelled();
        } catch (Stop e) {
            problem = e.kind.name();
            message = e.getMessage();
        } catch (IOException | RuntimeException e) {
            problem = Failure.of(e).name();
            message = String.valueOf(e.getMessage());
        }
        try {
            state.save();
        } catch (IOException e) {
            if (problem == null) {
                problem = Failure.of(e).name();
                message = "sync state: " + e.getMessage();
            }
        }
        return new Sync.Run(started, System.currentTimeMillis(), uploaded, downloaded, removed, failed, problem,
                message, held, List.copyOf(lines));
    }

    // ---- From this computer to the share

    private void up(Path dir, String rdir, String rel) throws IOException {
        stopIfCancelled();
        List<Path> locals;
        try (Stream<Path> s = Files.list(dir)) {
            locals = s.sorted().toList();
        } catch (IOException e) {
            folderFailed(rel, e);
            return;
        }
        Map<String, Remote.Entry> remotes;
        Map<String, List<String>> twins;
        try {
            List<Remote.Entry> listed = remote.list(rdir);
            remotes = byName(listed);
            twins = twins(listed);
        } catch (NoSuchFileException e) {
            remotes = Map.of();
            twins = Map.of();
        } catch (IOException e) {
            folderFailed(rel, e);
            return;
        }
        for (Path p : locals) {
            stopIfCancelled();
            String name = nfc(p.getFileName().toString());
            if (skipped(name, rel) || Files.isSymbolicLink(p)) {
                continue;
            }
            String r = join(rel, name);
            if (twins.containsKey(key(name))) {
                twins(rel, twins.get(key(name)));
                continue;
            }
            Character bad = forbidden(name);
            if (bad != null) {
                failed++;
                line(Sync.Action.BAD_NAME, r, String.valueOf(bad));
                continue;
            }
            Remote.Entry there = lookup(remotes, name);
            String rpath = Paths.join(rdir, there != null ? there.name() : name);
            try {
                if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                    if (there == null) {
                        remote.makeFolder(rpath);
                        line(Sync.Action.FOLDER, r, null);
                    } else if (!there.folder()) {
                        throw new FileAlreadyExistsException(rpath);
                    }
                    up(p, rpath, r);
                } else if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) {
                    if (there != null && there.folder()) {
                        throw new FileAlreadyExistsException(rpath);
                    }
                    upFile(p, there, rpath, r);
                }
            } catch (Stop e) {
                throw e;
            } catch (IOException e) {
                fileFailed(r, e);
            }
        }
    }

    private void upFile(Path p, Remote.Entry there, String rpath, String r) throws IOException {
        long ls = Files.size(p);
        long lm = Files.getLastModifiedTime(p).toMillis();
        if (there == null) {
            upload(p, rpath, r, ls, lm);
            return;
        }
        long rs = there.size();
        long rm = there.modified();
        SyncState.File known = state.get(r);
        if (bothMatch(known, ls, lm, rs, rm)) {
            return;
        }
        if (localChanged(known, ls, lm) && remoteMatches(known, rs, rm)) {
            // changed here only: up, whatever the times say (a file put back from a backup is older
            // than the share's copy)
            upload(p, rpath, r, ls, lm);
        } else if (same(ls, lm, rs, rm)) {
            state.put(r, ls, lm, rs, rm);
        } else if (sync.direction() == Sync.Direction.BOTH && localMatches(known, ls, lm)) {
            // changed on the share only: the way down takes it, whatever the times say
        } else if (lm - rm > TOLERANCE) {
            upload(p, rpath, r, ls, lm);
        }
        // else the share's copy is newer: the way down, if any, takes it
    }

    private void upload(Path p, String rpath, String r, long ls, long lm) throws IOException {
        listener.at(r, uploaded + downloaded);
        Copier.upload(p, remote, rpath, true, (d, s) -> {}, cancelled);
        // as the share has it now: some servers do not take the time, or round it
        Remote.Entry now = remote.find(rpath);
        state.put(r, ls, lm, now == null ? ls : now.size(), now == null ? lm : now.modified());
        uploaded++;
        line(Sync.Action.UPLOADED, r, null);
    }

    // ---- From the share to this computer

    private void down(String rdir, Path dir, String rel, boolean source) throws IOException {
        stopIfCancelled();
        if (depth(rel) >= DEEPEST) {
            // a loop of links on the server
            folderFailed(rel, new java.nio.file.FileSystemLoopException(rdir));
            return;
        }
        List<Remote.Entry> remotes;
        try {
            remotes = new ArrayList<>(remote.list(rdir));
        } catch (IOException e) {
            folderFailed(rel, e);
            return;
        }
        remotes.sort(Comparator.comparing(Remote.Entry::name));
        Map<String, List<String>> twins = twins(remotes);
        Map<String, Path> locals = new HashMap<>();
        Map<String, Path> lower = new HashMap<>();
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                String n = nfc(p.getFileName().toString());
                locals.put(n, p);
                lower.putIfAbsent(n.toLowerCase(Locale.ROOT), p);
            }
        } catch (IOException e) {
            folderFailed(rel, e);
            return;
        }
        for (Remote.Entry e : remotes) {
            stopIfCancelled();
            String name = nfc(e.name());
            if (skipped(name, rel)) {
                continue;
            }
            String r = join(rel, name);
            if (twins.containsKey(key(name))) {
                twins(rel, twins.get(key(name)));
                continue;
            }
            Path here = locals.get(name);
            if (here == null) {
                here = lower.get(name.toLowerCase(Locale.ROOT));
            }
            try {
                if (e.folder()) {
                    if (here == null) {
                        here = Files.createDirectory(Paths.local(dir, e.name()));
                        line(Sync.Action.FOLDER, r, null);
                    } else if (!Files.isDirectory(here, LinkOption.NOFOLLOW_LINKS)) {
                        throw new FileAlreadyExistsException(here.toString());
                    }
                    down(e.path(), here, r, source);
                } else {
                    if (here != null && !Files.isRegularFile(here, LinkOption.NOFOLLOW_LINKS)) {
                        throw new FileAlreadyExistsException(here.toString());
                    }
                    downFile(e, here == null ? Paths.local(dir, e.name()) : here, here != null, r, source);
                }
            } catch (Stop x) {
                throw x;
            } catch (IOException x) {
                fileFailed(r, x);
            }
        }
    }

    private void downFile(Remote.Entry e, Path here, boolean exists, String r, boolean source) throws IOException {
        long rs = e.size();
        long rm = e.modified();
        if (!exists) {
            download(e, here, r);
            return;
        }
        long ls = Files.size(here);
        long lm = Files.getLastModifiedTime(here).toMillis();
        SyncState.File known = state.get(r);
        if (bothMatch(known, ls, lm, rs, rm)) {
            return;
        }
        if (localMatches(known, ls, lm) && !remoteMatches(known, rs, rm)) {
            // changed on the share only: down, whatever the times say (a file put back from a backup
            // is older than the copy here)
            download(e, here, r);
        } else if (same(ls, lm, rs, rm)) {
            state.put(r, ls, lm, rs, rm);
        } else if (rm - lm > TOLERANCE) {
            download(e, here, r);
        } else if (source && known == null) {
            state.put(r, ls, lm, rs, rm);
        }
    }

    private void download(Remote.Entry e, Path here, String r) throws IOException {
        Path dir = here.toAbsolutePath().getParent();
        long free = Files.getFileStore(dir).getUsableSpace();
        if (free < e.size() + ROOM) {
            throw new Stop(Failure.FULL, dir.toString(), null);
        }
        listener.at(r, uploaded + downloaded);
        Copier.download(remote, e.path(), here, true, (d, s) -> {}, cancelled);
        state.put(r, Files.size(here), Files.getLastModifiedTime(here).toMillis(), e.size(), e.modified());
        downloaded++;
        line(Sync.Action.DOWNLOADED, r, null);
    }

    // ---- Mirror

    /** Passes on what is gone here to the share. */
    private void mirrorUp() throws IOException {
        Set<String> source = new HashSet<>();
        boolean whole = collectLocal(localRoot, "", source);
        if (!sweep(source, whole, this::goneOnShare)) {
            return;
        }
        pruneShare(remoteRoot, "", source);
    }

    /** Passes on what is gone on the share to here. */
    private void mirrorDown() throws IOException {
        Set<String> source = new HashSet<>();
        boolean whole = collectRemote(remoteRoot, "", source);
        if (!sweep(source, whole, this::goneHere)) {
            return;
        }
        pruneHere(localRoot, "", source);
    }

    private interface Deleter {
        boolean delete(String rel) throws IOException;
    }

    /** Whether it ran: not held back by a safeguard. */
    private boolean sweep(Set<String> source, boolean whole, Deleter deleter) throws IOException {
        Set<String> known = state.paths();
        if (!whole) {
            hold("incomplete", null);
            return false;
        }
        if (source.isEmpty() && !known.isEmpty()) {
            hold("empty", null);
            return false;
        }
        // A name the source has in another case only (renamed so, or recorded from the other side)
        // is the same file on a share or a folder that does not tell cases apart: not gone
        Set<String> sourceKeys = new HashSet<>();
        for (String k : source) {
            sourceKeys.add(key(k));
        }
        List<String> gone = new ArrayList<>();
        for (String k : known) {
            if (source.contains(k) || underLink(k)) {
                continue;
            }
            if (sourceKeys.contains(key(k))) {
                state.remove(k);
            } else {
                gone.add(k);
            }
        }
        if (gone.size() > MOST_GONE && gone.size() > MOST_GONE_PART * known.size()) {
            hold("tooMany", String.valueOf(gone.size()));
            return false;
        }
        gone.sort(Comparator.comparingInt((String s) -> depth(s)).reversed().thenComparing(s -> s));
        for (String rel : gone) {
            stopIfCancelled();
            try {
                if (deleter.delete(rel)) {
                    state.remove(rel);
                }
            } catch (Stop e) {
                throw e;
            } catch (IOException e) {
                fileFailed(rel, e);
            }
        }
        return true;
    }

    private boolean goneOnShare(String rel) throws IOException {
        Remote.Entry e = findThere(rel);
        if (e == null || e.folder()) {
            // a folder where the file was has been put there since: not this sync's to delete
            return true;
        }
        if (sync.trash()) {
            String into = Paths.join(trashRemote(), rel);
            makeRemoteFolders(Paths.parent(into));
            remote.rename(e.path(), into, false);
            line(Sync.Action.TRASHED, rel, null);
        } else {
            remote.delete(e.path());
            line(Sync.Action.DELETED, rel, null);
        }
        removed++;
        return true;
    }

    private boolean goneHere(String rel) throws IOException {
        Path p = findHere(rel);
        if (p == null || Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
            return true;
        }
        if (sync.trash()) {
            Path into = Paths.local(localRoot, TRASH + "/" + stamp() + "/" + rel);
            Files.createDirectories(into.getParent());
            Files.move(p, into);
            line(Sync.Action.TRASHED, rel, null);
        } else {
            Files.delete(p);
            line(Sync.Action.DELETED, rel, null);
        }
        removed++;
        return true;
    }

    /**
     * The file here of a path the state knows, or {@code null}: the state keeps names composed
     * (NFC), the folder may have them decomposed, as names from macOS often are.
     */
    private Path findHere(String rel) throws IOException {
        Path found = findHereFollowing(rel);
        // A folder on the way that is a link leads out of the sync's folder: nothing there is ours
        for (Path p = found; p != null && !p.equals(localRoot); p = p.getParent()) {
            if (Files.isSymbolicLink(p)) {
                return null;
            }
        }
        return found;
    }

    private Path findHereFollowing(String rel) throws IOException {
        Path exact = Paths.local(localRoot, rel);
        if (Files.exists(exact, LinkOption.NOFOLLOW_LINKS)) {
            return exact;
        }
        Path dir = localRoot;
        for (String part : rel.split("/")) {
            Path next = null;
            try (Stream<Path> s = Files.list(dir)) {
                for (Path c : (Iterable<Path>) s::iterator) {
                    if (nfc(c.getFileName().toString()).equals(part)) {
                        next = c;
                        break;
                    }
                }
            } catch (IOException e) {
                return null;
            }
            if (next == null) {
                return null;
            }
            dir = next;
        }
        return dir;
    }

    /** The entry of the share of a path the state knows, or {@code null}; see {@link #findHere}. */
    private Remote.Entry findThere(String rel) throws IOException {
        Remote.Entry exact = remote.find(Paths.join(remoteRoot, rel));
        if (exact != null) {
            return exact;
        }
        String dir = remoteRoot;
        Remote.Entry at = null;
        for (String part : rel.split("/")) {
            at = null;
            try {
                for (Remote.Entry e : remote.list(dir)) {
                    if (nfc(e.name()).equals(part)) {
                        at = e;
                        break;
                    }
                }
            } catch (java.nio.file.NoSuchFileException e) {
                return null;
            }
            if (at == null) {
                return null;
            }
            dir = at.path();
        }
        return at;
    }

    /** Takes away folders of the share that are gone here and are empty now. Whether this one is empty. */
    private boolean pruneShare(String rdir, String rel, Set<String> source) throws IOException {
        if (depth(rel) >= DEEPEST) {
            return false; // a loop of links on the server
        }
        List<Remote.Entry> all;
        try {
            all = remote.list(rdir);
        } catch (IOException e) {
            return false;
        }
        int left = all.size();
        for (Remote.Entry e : all) {
            String name = nfc(e.name());
            String r = join(rel, name);
            if (!e.folder() || skipped(name, rel)) {
                continue;
            }
            if (pruneShare(e.path(), r, source) && !source.contains(r)) {
                try {
                    remote.deleteEmptyFolder(e.path());
                    line(Sync.Action.DELETED, r + "/", null);
                    left--;
                } catch (IOException x) {
                    // something came into it meanwhile: it stays
                }
            }
        }
        return left == 0;
    }

    private boolean pruneHere(Path dir, String rel, Set<String> source) throws IOException {
        List<Path> all;
        try (Stream<Path> s = Files.list(dir)) {
            all = s.toList();
        } catch (IOException e) {
            return false;
        }
        int left = all.size();
        for (Path p : all) {
            String name = nfc(p.getFileName().toString());
            String r = join(rel, name);
            if (!Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) || skipped(name, rel)) {
                continue;
            }
            if (pruneHere(p, r, source) && !source.contains(r)) {
                try {
                    Files.delete(p);
                    line(Sync.Action.DELETED, r + "/", null);
                    left--;
                } catch (DirectoryNotEmptyException x) {
                    // something came into it meanwhile: it stays
                }
            }
        }
        return left == 0;
    }

    /** Whether all could be read. */
    private boolean collectLocal(Path dir, String rel, Set<String> out) throws IOException {
        stopIfCancelled();
        List<Path> all;
        try (Stream<Path> s = Files.list(dir)) {
            all = s.toList();
        } catch (IOException e) {
            return false;
        }
        boolean whole = true;
        for (Path p : all) {
            String name = nfc(p.getFileName().toString());
            if (skipped(name, rel)) {
                continue;
            }
            if (Files.isSymbolicLink(p)) {
                linked.add(join(rel, name));
                continue;
            }
            String r = join(rel, name);
            out.add(r);
            if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) {
                whole &= collectLocal(p, r, out);
            }
        }
        return whole;
    }

    private boolean collectRemote(String rdir, String rel, Set<String> out) throws IOException {
        stopIfCancelled();
        if (depth(rel) >= DEEPEST) {
            return false; // a loop of links on the server: not read whole, so nothing is deleted
        }
        List<Remote.Entry> all;
        try {
            all = remote.list(rdir);
        } catch (IOException e) {
            return false;
        }
        boolean whole = true;
        for (Remote.Entry e : all) {
            String name = nfc(e.name());
            if (skipped(name, rel)) {
                continue;
            }
            String r = join(rel, name);
            out.add(r);
            if (e.folder()) {
                whole &= collectRemote(e.path(), r, out);
            }
        }
        return whole;
    }

    private String trashRemote() {
        return Paths.join(remoteRoot, TRASH + "/" + stamp());
    }

    private String stamp() {
        if (trashStamp == null) {
            trashStamp = String.valueOf(System.currentTimeMillis());
        }
        return trashStamp;
    }

    // ---- Rules

    static boolean same(long ls, long lm, long rs, long rm) {
        return ls == rs && Math.abs(lm - rm) <= TOLERANCE;
    }

    static boolean localMatches(SyncState.File k, long ls, long lm) {
        return k != null && k.localSize() >= 0 && k.localSize() == ls && Math.abs(k.localModified() - lm) <= TOLERANCE;
    }

    static boolean remoteMatches(SyncState.File k, long rs, long rm) {
        return k != null && k.remoteSize() == rs && Math.abs(k.remoteModified() - rm) <= TOLERANCE;
    }

    static boolean bothMatch(SyncState.File k, long ls, long lm, long rs, long rm) {
        return localMatches(k, ls, lm) && remoteMatches(k, rs, rm);
    }

    /** Changed here since the last run: known before, and not as it was. */
    static boolean localChanged(SyncState.File k, long ls, long lm) {
        return k != null && k.localSize() >= 0 && !localMatches(k, ls, lm);
    }

    // ---- Helpers

    /** The trash at the top, part files and the systems' own files are not passed on. */
    static boolean skipped(String name, String rel) {
        return rel.isEmpty() && name.equals(TRASH) || Copier.isPart(name) || IGNORED.contains(name)
                || name.startsWith("._");
    }

    /** A character a share does not take in a name, or {@code null}. */
    static Character forbidden(String name) {
        for (char c : name.toCharArray()) {
            if (FORBIDDEN.indexOf(c) >= 0 || c < 32) {
                return c;
            }
        }
        return null;
    }

    /** macOS gives names decomposed, shares mostly composed: compared composed. */
    static String nfc(String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFC);
    }

    private static Map<String, Remote.Entry> byName(List<Remote.Entry> list) {
        Map<String, Remote.Entry> m = new HashMap<>();
        for (Remote.Entry e : list) {
            m.put(nfc(e.name()), e);
        }
        for (Remote.Entry e : list) {
            m.putIfAbsent("\0" + nfc(e.name()).toLowerCase(Locale.ROOT), e);
        }
        return m;
    }

    /** By the name, else by the name in any case: shares mostly do not tell cases apart. */
    private static Remote.Entry lookup(Map<String, Remote.Entry> m, String name) {
        Remote.Entry e = m.get(name);
        return e != null ? e : m.get("\0" + name.toLowerCase(Locale.ROOT));
    }

    /** A name as the file systems that do not tell cases apart see it. */
    static String key(String name) {
        return nfc(name).toLowerCase(Locale.ROOT);
    }

    /** Names of a folder of the share that are one file here, by their key. */
    static Map<String, List<String>> twins(List<Remote.Entry> entries) {
        Map<String, List<String>> all = new HashMap<>();
        for (Remote.Entry e : entries) {
            all.computeIfAbsent(key(e.name()), k -> new ArrayList<>()).add(nfc(e.name()));
        }
        all.values().removeIf(names -> names.size() < 2);
        return all;
    }

    /** Leaves out names of the share that are one file here: syncing them would put one over the other. */
    private void twins(String rel, List<String> names) {
        if (twinsTold.add(key(join(rel, names.get(0))))) {
            failed++;
            List<String> sorted = names.stream().sorted().toList();
            line(Sync.Action.TWINS, join(rel, sorted.get(0)), String.join(", ", sorted.subList(1, sorted.size())));
        }
    }

    private boolean underLink(String rel) {
        for (String l : linked) {
            if (rel.equals(l) || rel.startsWith(l + "/")) {
                return true;
            }
        }
        return false;
    }

    private static String join(String rel, String name) {
        return rel.isEmpty() ? name : rel + "/" + name;
    }

    private static int depth(String rel) {
        int d = 0;
        for (int i = 0; i < rel.length(); i++) {
            if (rel.charAt(i) == '/') {
                d++;
            }
        }
        return d;
    }

    private void makeRemoteFolders(String path) throws IOException {
        if (path.isEmpty()) {
            return;
        }
        Remote.Entry e = remote.find(path);
        if (e == null) {
            makeRemoteFolders(Paths.parent(path));
            try {
                remote.makeFolder(path);
            } catch (FileAlreadyExistsException x) {
                // made meanwhile
            }
        } else if (!e.folder()) {
            throw new FileAlreadyExistsException(path);
        }
    }

    private void stopIfCancelled() throws Stop {
        if (cancelled.getAsBoolean()) {
            throw new Stop(Failure.CANCELLED, null, null);
        }
    }

    private void hold(String why, String detail) {
        held = why;
        line(Sync.Action.HELD, "", detail == null ? why : why + " " + detail);
    }

    private void folderFailed(String rel, IOException e) throws Stop {
        fileFailed(rel.isEmpty() ? "/" : rel + "/", e);
    }

    /** One file could not be done; when the whole connection is gone, the run ends. */
    private void fileFailed(String rel, IOException e) throws Stop {
        Failure kind = Failure.of(e);
        if (kind == Failure.CANCELLED || kind == Failure.LOGIN || kind == Failure.UNREACHABLE
                || kind == Failure.TIMEOUT || kind == Failure.SECURITY || !remote.open()) {
            throw new Stop(kind, e.getMessage(), e);
        }
        failed++;
        line(Sync.Action.FAILED, rel, kind.name() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
    }

    private void line(Sync.Action action, String path, String detail) {
        if (lines.size() < Sync.Run.LINES) {
            lines.add(new Sync.Line(action, path, detail));
        }
    }
}
