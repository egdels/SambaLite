package de.schliweb.sambalite.desktop.core;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Where the passwords are kept: by the system, never by the app in plain text. macOS: the
 * keychain. Windows: encrypted for the logged-in user (DPAPI) in a file of the app. Linux: the
 * Secret Service (GNOME Keyring, KWallet) through libsecret. Where none of these can be had, the
 * passwords are kept for as long as the app runs, and {@link #lasting()} says so.
 */
@SuppressWarnings("restricted")
public interface Secrets {

    /** The password stored under an id, or {@code null}. */
    String get(String id) throws IOException;

    void put(String id, String password) throws IOException;

    void remove(String id) throws IOException;

    /** Whether the passwords outlast the app. */
    boolean lasting();

    /**
     * The store of this system. {@code -Dsambalite.passwords=memory} keeps them in memory only, and
     * {@code file} in plain text in the app's folder: both for trying the app out.
     */
    static Secrets forSystem(Path folder) {
        String wanted = System.getProperty("sambalite.passwords", "");
        if (wanted.equals("memory")) {
            return new Memory(false);
        }
        if (wanted.equals("file")) {
            return new PlainFile(folder.resolve("test-passwords.json"));
        }
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        try {
            if (os.contains("mac")) {
                return new Guarded(new Keychain("SambaLite Desktop"));
            }
            if (os.contains("win")) {
                return new Guarded(new Dpapi(folder.resolve("passwords.json")));
            }
            return new Guarded(new SecretService("de.schliweb.sambalite.desktop.Password"));
        } catch (Throwable e) {
            return new Memory(false);
        }
    }

    /**
     * The system's store, and memory where it fails: a Linux without a running Secret Service, a
     * keychain that is locked. What could not be stored is kept until the app ends.
     */
    final class Guarded implements Secrets {
        private final Secrets system;
        private final Memory memory = new Memory(false);
        private volatile boolean failed;

        Guarded(Secrets system) {
            this.system = system;
        }

        @Override
        public String get(String id) {
            String kept = memory.get(id);
            if (kept != null) {
                return kept;
            }
            try {
                return system.get(id);
            } catch (IOException e) {
                failed = true;
                return null;
            }
        }

        @Override
        public void put(String id, String password) {
            try {
                system.put(id, password);
                memory.remove(id);
            } catch (IOException e) {
                failed = true;
                memory.put(id, password);
            }
        }

        @Override
        public void remove(String id) {
            memory.remove(id);
            try {
                system.remove(id);
            } catch (IOException e) {
                failed = true;
            }
        }

        @Override
        public boolean lasting() {
            return !failed;
        }
    }

    /** For as long as the app runs. */
    final class Memory implements Secrets {
        private final Map<String, String> map = new ConcurrentHashMap<>();
        private final boolean lasting;

        public Memory(boolean lasting) {
            this.lasting = lasting;
        }

        @Override
        public String get(String id) {
            return map.get(id);
        }

        @Override
        public void put(String id, String password) {
            map.put(id, password);
        }

        @Override
        public void remove(String id) {
            map.remove(id);
        }

        @Override
        public boolean lasting() {
            return lasting;
        }
    }

    /** In plain text, for trying the app out only. */
    final class PlainFile implements Secrets {
        private final Path file;

        PlainFile(Path file) {
            this.file = file;
        }

        private Map<String, Object> read() throws IOException {
            String text = Store.read(file);
            if (text == null) {
                return new LinkedHashMap<>();
            }
            try {
                Map<String, Object> m = Json.object(Json.parse(text));
                return m == null ? new LinkedHashMap<>() : m;
            } catch (Json.FormatException e) {
                throw new IOException(e);
            }
        }

        @Override
        public synchronized String get(String id) throws IOException {
            return Json.string(read(), id);
        }

        @Override
        public synchronized void put(String id, String password) throws IOException {
            Map<String, Object> m = read();
            m.put(id, password);
            Store.write(file, Json.write(m));
        }

        @Override
        public synchronized void remove(String id) throws IOException {
            Map<String, Object> m = read();
            if (m.remove(id) != null) {
                Store.write(file, Json.write(m));
            }
        }

        @Override
        public boolean lasting() {
            return true;
        }
    }

    // ---- macOS

    /** The login keychain, as generic passwords of the service "SambaLite Desktop", one per connection id. */
    final class Keychain implements Secrets {
        private static final int NOT_FOUND = -25300;
        private final byte[] service;
        private final MethodHandle add;
        private final MethodHandle find;
        private final MethodHandle modify;
        private final MethodHandle delete;
        private final MethodHandle free;
        private final MethodHandle release;

        Keychain(String service) {
            this.service = service.getBytes(StandardCharsets.UTF_8);
            Linker linker = Linker.nativeLinker();
            SymbolLookup security = SymbolLookup.libraryLookup(
                    "/System/Library/Frameworks/Security.framework/Security", Arena.global());
            SymbolLookup core = SymbolLookup.libraryLookup(
                    "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation", Arena.global());
            var i = ValueLayout.JAVA_INT;
            var p = ValueLayout.ADDRESS;
            add = linker.downcallHandle(security.findOrThrow("SecKeychainAddGenericPassword"),
                    FunctionDescriptor.of(i, p, i, p, i, p, i, p, p));
            find = linker.downcallHandle(security.findOrThrow("SecKeychainFindGenericPassword"),
                    FunctionDescriptor.of(i, p, i, p, i, p, p, p, p));
            modify = linker.downcallHandle(security.findOrThrow("SecKeychainItemModifyAttributesAndData"),
                    FunctionDescriptor.of(i, p, p, i, p));
            delete = linker.downcallHandle(security.findOrThrow("SecKeychainItemDelete"),
                    FunctionDescriptor.of(i, p));
            free = linker.downcallHandle(security.findOrThrow("SecKeychainItemFreeContent"),
                    FunctionDescriptor.of(i, p, p));
            release = linker.downcallHandle(core.findOrThrow("CFRelease"), FunctionDescriptor.ofVoid(p));
        }

        private static IOException failed(String what, int status) {
            return new IOException("Keychain: " + what + " failed with " + status);
        }

        @Override
        public synchronized String get(String id) throws IOException {
            try (Arena arena = Arena.ofConfined()) {
                byte[] account = id.getBytes(StandardCharsets.UTF_8);
                MemorySegment length = arena.allocate(ValueLayout.JAVA_INT);
                MemorySegment data = arena.allocate(ValueLayout.ADDRESS);
                int status = (int) find.invokeExact(MemorySegment.NULL, service.length,
                        arena.allocateFrom(ValueLayout.JAVA_BYTE, service), account.length,
                        arena.allocateFrom(ValueLayout.JAVA_BYTE, account), length, data, MemorySegment.NULL);
                if (status == NOT_FOUND) {
                    return null;
                }
                if (status != 0) {
                    throw failed("reading", status);
                }
                MemorySegment bytes = data.get(ValueLayout.ADDRESS, 0)
                        .reinterpret(length.get(ValueLayout.JAVA_INT, 0));
                String password = new String(bytes.toArray(ValueLayout.JAVA_BYTE), StandardCharsets.UTF_8);
                int ignored = (int) free.invokeExact(MemorySegment.NULL, data.get(ValueLayout.ADDRESS, 0));
                return password;
            } catch (IOException e) {
                throw e;
            } catch (Throwable e) {
                throw new IOException(e);
            }
        }

        @Override
        public synchronized void put(String id, String password) throws IOException {
            try (Arena arena = Arena.ofConfined()) {
                byte[] account = id.getBytes(StandardCharsets.UTF_8);
                byte[] secret = password.getBytes(StandardCharsets.UTF_8);
                MemorySegment item = arena.allocate(ValueLayout.ADDRESS);
                MemorySegment s = arena.allocateFrom(ValueLayout.JAVA_BYTE, service);
                MemorySegment a = arena.allocateFrom(ValueLayout.JAVA_BYTE, account);
                MemorySegment d = secret.length == 0 ? arena.allocate(1)
                        : arena.allocateFrom(ValueLayout.JAVA_BYTE, secret);
                int status = (int) find.invokeExact(MemorySegment.NULL, service.length, s, account.length, a,
                        MemorySegment.NULL, MemorySegment.NULL, item);
                if (status == 0) {
                    MemorySegment ref = item.get(ValueLayout.ADDRESS, 0);
                    try {
                        status = (int) modify.invokeExact(ref, MemorySegment.NULL, secret.length, d);
                    } finally {
                        release.invokeExact(ref);
                    }
                    if (status != 0) {
                        throw failed("changing", status);
                    }
                    return;
                }
                if (status != NOT_FOUND) {
                    throw failed("looking", status);
                }
                status = (int) add.invokeExact(MemorySegment.NULL, service.length, s, account.length, a,
                        secret.length, d, MemorySegment.NULL);
                if (status != 0) {
                    throw failed("adding", status);
                }
            } catch (IOException e) {
                throw e;
            } catch (Throwable e) {
                throw new IOException(e);
            }
        }

        @Override
        public synchronized void remove(String id) throws IOException {
            try (Arena arena = Arena.ofConfined()) {
                byte[] account = id.getBytes(StandardCharsets.UTF_8);
                MemorySegment item = arena.allocate(ValueLayout.ADDRESS);
                int status = (int) find.invokeExact(MemorySegment.NULL, service.length,
                        arena.allocateFrom(ValueLayout.JAVA_BYTE, service), account.length,
                        arena.allocateFrom(ValueLayout.JAVA_BYTE, account), MemorySegment.NULL,
                        MemorySegment.NULL, item);
                if (status == NOT_FOUND) {
                    return;
                }
                if (status != 0) {
                    throw failed("looking", status);
                }
                MemorySegment ref = item.get(ValueLayout.ADDRESS, 0);
                try {
                    status = (int) delete.invokeExact(ref);
                } finally {
                    release.invokeExact(ref);
                }
                if (status != 0) {
                    throw failed("deleting", status);
                }
            } catch (IOException e) {
                throw e;
            } catch (Throwable e) {
                throw new IOException(e);
            }
        }

        @Override
        public boolean lasting() {
            return true;
        }
    }

    // ---- Windows

    /** Encrypted with DPAPI for the logged-in user, kept in a file of the app. */
    final class Dpapi implements Secrets {
        private static final int UI_FORBIDDEN = 1;
        private final Path file;
        private final MethodHandle protect;
        private final MethodHandle unprotect;
        private final MethodHandle localFree;
        private static final java.lang.foreign.StructLayout BLOB = java.lang.foreign.MemoryLayout.structLayout(
                ValueLayout.JAVA_INT.withName("size"), java.lang.foreign.MemoryLayout.paddingLayout(4),
                ValueLayout.ADDRESS.withName("data"));

        Dpapi(Path file) {
            this.file = file;
            Linker linker = Linker.nativeLinker();
            SymbolLookup crypt = SymbolLookup.libraryLookup("crypt32", Arena.global());
            SymbolLookup kernel = SymbolLookup.libraryLookup("kernel32", Arena.global());
            var p = ValueLayout.ADDRESS;
            var i = ValueLayout.JAVA_INT;
            protect = linker.downcallHandle(crypt.findOrThrow("CryptProtectData"),
                    FunctionDescriptor.of(i, p, p, p, p, p, i, p));
            unprotect = linker.downcallHandle(crypt.findOrThrow("CryptUnprotectData"),
                    FunctionDescriptor.of(i, p, p, p, p, p, i, p));
            localFree = linker.downcallHandle(kernel.findOrThrow("LocalFree"), FunctionDescriptor.of(p, p));
        }

        private byte[] run(MethodHandle how, byte[] input) throws IOException {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment in = arena.allocate(BLOB);
                MemorySegment bytes = arena.allocate(Math.max(1, input.length));
                bytes.copyFrom(MemorySegment.ofArray(input));
                in.set(ValueLayout.JAVA_INT, 0, input.length);
                in.set(ValueLayout.ADDRESS, 8, bytes);
                MemorySegment out = arena.allocate(BLOB);
                int ok = (int) how.invokeExact(in, MemorySegment.NULL, MemorySegment.NULL, MemorySegment.NULL,
                        MemorySegment.NULL, UI_FORBIDDEN, out);
                if (ok == 0) {
                    throw new IOException("DPAPI failed");
                }
                int size = out.get(ValueLayout.JAVA_INT, 0);
                MemorySegment data = out.get(ValueLayout.ADDRESS, 8);
                byte[] result = data.reinterpret(size).toArray(ValueLayout.JAVA_BYTE);
                MemorySegment ignored = (MemorySegment) localFree.invokeExact(data);
                return result;
            } catch (IOException e) {
                throw e;
            } catch (Throwable e) {
                throw new IOException(e);
            }
        }

        private Map<String, Object> read() throws IOException {
            String text = Store.read(file);
            if (text == null) {
                return new HashMap<>();
            }
            try {
                Map<String, Object> m = Json.object(Json.parse(text));
                return m == null ? new HashMap<>() : m;
            } catch (Json.FormatException e) {
                throw new IOException(e);
            }
        }

        @Override
        public synchronized String get(String id) throws IOException {
            String sealed = Json.string(read(), id);
            if (sealed == null) {
                return null;
            }
            return new String(run(unprotect, Base64.getDecoder().decode(sealed)), StandardCharsets.UTF_8);
        }

        @Override
        public synchronized void put(String id, String password) throws IOException {
            Map<String, Object> m = new LinkedHashMap<>(read());
            m.put(id, Base64.getEncoder().encodeToString(run(protect, password.getBytes(StandardCharsets.UTF_8))));
            Store.write(file, Json.write(m));
        }

        @Override
        public synchronized void remove(String id) throws IOException {
            Map<String, Object> m = new LinkedHashMap<>(read());
            if (m.remove(id) != null) {
                Store.write(file, Json.write(m));
            }
        }

        @Override
        public boolean lasting() {
            return true;
        }
    }

    // ---- Linux

    /** The Secret Service through libsecret: GNOME Keyring, KWallet and others. */
    final class SecretService implements Secrets {
        private final MemorySegment schema;
        private final MethodHandle store;
        private final MethodHandle lookup;
        private final MethodHandle clear;
        private final MethodHandle free;
        private final MethodHandle errorFree;
        private final MemorySegment key;

        SecretService(String name) {
            Linker linker = Linker.nativeLinker();
            SymbolLookup secret = SymbolLookup.libraryLookup("libsecret-1.so.0", Arena.global());
            SymbolLookup glib = SymbolLookup.libraryLookup("libglib-2.0.so.0", Arena.global());
            var p = ValueLayout.ADDRESS;
            var i = ValueLayout.JAVA_INT;
            // SecretSchema: name, flags, 32 attributes of {name, type}, reserved
            schema = Arena.global().allocate(592, 8);
            schema.set(p, 0, Arena.global().allocateFrom(name));
            key = Arena.global().allocateFrom("id");
            schema.set(p, 16, key); // attributes[0] = {"id", SECRET_SCHEMA_ATTRIBUTE_STRING}
            store = linker.downcallHandle(secret.findOrThrow("secret_password_store_sync"),
                    FunctionDescriptor.of(i, p, p, p, p, p, p, p, p, p), Linker.Option.firstVariadicArg(6));
            lookup = linker.downcallHandle(secret.findOrThrow("secret_password_lookup_sync"),
                    FunctionDescriptor.of(p, p, p, p, p, p, p), Linker.Option.firstVariadicArg(3));
            clear = linker.downcallHandle(secret.findOrThrow("secret_password_clear_sync"),
                    FunctionDescriptor.of(i, p, p, p, p, p, p), Linker.Option.firstVariadicArg(3));
            free = linker.downcallHandle(secret.findOrThrow("secret_password_free"), FunctionDescriptor.ofVoid(p));
            errorFree = linker.downcallHandle(glib.findOrThrow("g_error_free"), FunctionDescriptor.ofVoid(p));
        }

        private void check(MemorySegment error) throws Throwable {
            MemorySegment e = error.get(ValueLayout.ADDRESS, 0);
            if (!e.equals(MemorySegment.NULL)) {
                // GError: domain, code, message
                String message = e.reinterpret(24).get(ValueLayout.ADDRESS, 8).reinterpret(4096).getString(0);
                errorFree.invokeExact(e);
                throw new IOException("Secret Service: " + message);
            }
        }

        @Override
        public synchronized String get(String id) throws IOException {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment error = arena.allocate(ValueLayout.ADDRESS);
                MemorySegment found = (MemorySegment) lookup.invokeExact(schema, MemorySegment.NULL, error, key,
                        arena.allocateFrom(id), MemorySegment.NULL);
                check(error);
                if (found.equals(MemorySegment.NULL)) {
                    return null;
                }
                String password = found.reinterpret(Integer.MAX_VALUE).getString(0);
                free.invokeExact(found);
                return password;
            } catch (IOException e) {
                throw e;
            } catch (Throwable e) {
                throw new IOException(e);
            }
        }

        @Override
        public synchronized void put(String id, String password) throws IOException {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment error = arena.allocate(ValueLayout.ADDRESS);
                int ok = (int) store.invokeExact(schema, MemorySegment.NULL, arena.allocateFrom("SambaLite Desktop"),
                        arena.allocateFrom(password), MemorySegment.NULL, error, key, arena.allocateFrom(id),
                        MemorySegment.NULL);
                check(error);
                if (ok == 0) {
                    throw new IOException("Secret Service: not stored");
                }
            } catch (IOException e) {
                throw e;
            } catch (Throwable e) {
                throw new IOException(e);
            }
        }

        @Override
        public synchronized void remove(String id) throws IOException {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment error = arena.allocate(ValueLayout.ADDRESS);
                int ignored = (int) clear.invokeExact(schema, MemorySegment.NULL, error, key,
                        arena.allocateFrom(id), MemorySegment.NULL);
                check(error);
            } catch (IOException e) {
                throw e;
            } catch (Throwable e) {
                throw new IOException(e);
            }
        }

        @Override
        public boolean lasting() {
            return true;
        }
    }
}
