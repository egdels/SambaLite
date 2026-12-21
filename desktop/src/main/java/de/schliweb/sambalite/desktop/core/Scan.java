package de.schliweb.sambalite.desktop.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Looks for SMB servers in the local network, in two ways at once, as the Android app does: every
 * address of the local networks is asked for the ports 445 and 139, and servers that announce
 * {@code _smb._tcp} by mDNS (Bonjour, Avahi) are listened for. The same server may be reported by
 * both; whoever shows them puts them together by address.
 */
public final class Scan {

    /** A server found: by mDNS with its name, by the port scan with its address only. */
    public record Server(String name, String address, int port, boolean announced) {}

    private static final int TIMEOUT = 700;
    private static final int THREADS = 96;
    private static final InetSocketAddress MDNS = new InetSocketAddress("224.0.0.251", 5353);
    private static final String SERVICE = "_smb._tcp.local";
    /** How long mDNS answers are listened for. */
    public static final int LISTEN_MS = 15_000;

    private Scan() {}

    /** Runs both ways until done or cancelled, and hands over each server as it is found. */
    public static void run(Consumer<Server> found, BooleanSupplier cancelled) {
        Thread mdns = Thread.ofVirtual().start(() -> {
            try {
                mdns(found, cancelled, LISTEN_MS);
            } catch (IOException e) {
                // no multicast here: the port scan still works
            }
        });
        ports(found, cancelled);
        try {
            mdns.join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The IPv4 addresses of the networks this computer is in: at most a /22 around each own address. */
    static List<InetAddress> neighbours() throws IOException {
        Set<InetAddress> out = new LinkedHashSet<>();
        for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            if (!nic.isUp() || nic.isLoopback() || nic.isPointToPoint() || nic.isVirtual()) {
                continue;
            }
            for (InterfaceAddress a : nic.getInterfaceAddresses()) {
                if (!(a.getAddress() instanceof Inet4Address own) || own.isLinkLocalAddress()) {
                    continue;
                }
                int prefix = Math.max(a.getNetworkPrefixLength(), 22);
                if (prefix >= 31) {
                    continue;
                }
                int ip = ByteBuffer.wrap(own.getAddress()).getInt();
                int mask = -1 << (32 - prefix);
                int network = ip & mask;
                int count = 1 << (32 - prefix);
                for (int i = 1; i < count - 1; i++) {
                    int host = network + i;
                    if (host != ip) {
                        out.add(InetAddress.getByAddress(ByteBuffer.allocate(4).putInt(host).array()));
                    }
                }
            }
        }
        return new ArrayList<>(out);
    }

    static void ports(Consumer<Server> found, BooleanSupplier cancelled) {
        List<InetAddress> all;
        try {
            all = neighbours();
        } catch (IOException e) {
            return;
        }
        ExecutorService pool = Executors.newFixedThreadPool(THREADS, r -> {
            Thread t = new Thread(r, "scan");
            t.setDaemon(true);
            return t;
        });
        for (InetAddress a : all) {
            pool.execute(() -> {
                for (int port : new int[] {445, 139}) {
                    if (cancelled.getAsBoolean()) {
                        return;
                    }
                    if (open(a, port)) {
                        found.accept(new Server(a.getHostAddress(), a.getHostAddress(), 445, false));
                        return;
                    }
                }
            });
        }
        pool.shutdown();
        try {
            while (!pool.awaitTermination(200, TimeUnit.MILLISECONDS)) {
                if (cancelled.getAsBoolean()) {
                    pool.shutdownNow();
                }
            }
        } catch (InterruptedException e) {
            pool.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    /** Whether something takes connections at a port. */
    public static boolean open(InetAddress address, int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(address, port), TIMEOUT);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    // ---- mDNS

    static void mdns(Consumer<Server> found, BooleanSupplier cancelled, int listen) throws IOException {
        byte[] query = query();
        Map<String, String> targets = new HashMap<>(); // instance -> host
        Map<String, Integer> ports = new HashMap<>(); // instance -> port
        Map<String, String> addresses = new HashMap<>(); // host -> address
        Set<String> told = new LinkedHashSet<>();
        try (MulticastSocket socket = new MulticastSocket(0)) {
            socket.setSoTimeout(250);
            long end = System.currentTimeMillis() + listen;
            long nextQuery = 0;
            int queries = 0;
            byte[] buffer = new byte[9000];
            while (System.currentTimeMillis() < end && !cancelled.getAsBoolean()) {
                if (System.currentTimeMillis() >= nextQuery && queries < 4) {
                    send(socket, query);
                    queries++;
                    nextQuery = System.currentTimeMillis() + 1000L * (1 << queries);
                }
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (SocketTimeoutException e) {
                    continue;
                }
                List<Record> records;
                try {
                    records = parse(ByteBuffer.wrap(packet.getData(), 0, packet.getLength()));
                } catch (RuntimeException e) {
                    continue; // not something that can be read
                }
                for (Record r : records) {
                    switch (r.type) {
                        case 12 -> { if (r.name.equalsIgnoreCase(SERVICE)) targets.putIfAbsent(r.text, null); }
                        case 33 -> { targets.put(r.name, r.text); ports.put(r.name, r.port); }
                        case 1 -> addresses.put(r.name.toLowerCase(java.util.Locale.ROOT), r.text);
                        default -> { }
                    }
                }
                for (var e : targets.entrySet()) {
                    String host = e.getValue();
                    if (host == null) {
                        continue;
                    }
                    String address = addresses.get(host.toLowerCase(java.util.Locale.ROOT));
                    if (address == null) {
                        address = packet.getAddress().getHostAddress();
                    }
                    String key = e.getKey() + "|" + address;
                    if (told.add(key)) {
                        String label = e.getKey().endsWith("." + SERVICE)
                                ? e.getKey().substring(0, e.getKey().length() - SERVICE.length() - 1)
                                : host;
                        found.accept(new Server(label, address, ports.getOrDefault(e.getKey(), 445), true));
                    }
                }
            }
        }
    }

    private static void send(MulticastSocket socket, byte[] query) {
        DatagramPacket packet = new DatagramPacket(query, query.length, MDNS);
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (nic.isUp() && nic.supportsMulticast() && !nic.isLoopback()
                        && nic.inetAddresses().anyMatch(a -> a instanceof Inet4Address)) {
                    try {
                        socket.setOption(StandardSocketOptions.IP_MULTICAST_IF, nic);
                        socket.send(packet);
                    } catch (IOException e) {
                        // not on this one
                    }
                }
            }
        } catch (IOException e) {
            // no interfaces to be had
        }
    }

    /** A question for the PTR records of {@code _smb._tcp.local}, answered directly to the sender. */
    static byte[] query() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(new byte[] {0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0}); // id, flags, 1 question
        for (String label : SERVICE.split("\\.")) {
            byte[] b = label.getBytes(StandardCharsets.UTF_8);
            out.write(b.length);
            out.writeBytes(b);
        }
        out.write(0);
        out.writeBytes(new byte[] {0, 12, (byte) 0x80, 1}); // PTR, IN with "unicast answer"
        return out.toByteArray();
    }

    /** A resource record of an answer: PTR (12) with the target name, SRV (33), A (1). */
    record Record(String name, int type, String text, int port) {}

    static List<Record> parse(ByteBuffer b) {
        List<Record> out = new ArrayList<>();
        b.position(4);
        int questions = b.getShort() & 0xffff;
        int records = (b.getShort() & 0xffff) + (b.getShort() & 0xffff) + (b.getShort() & 0xffff);
        for (int i = 0; i < questions; i++) {
            name(b);
            b.position(b.position() + 4);
        }
        for (int i = 0; i < records && b.hasRemaining(); i++) {
            String name = name(b);
            int type = b.getShort() & 0xffff;
            b.getShort(); // class
            b.getInt(); // time to live
            int length = b.getShort() & 0xffff;
            int start = b.position();
            switch (type) {
                case 12 -> out.add(new Record(name, type, name(b), 0));
                case 33 -> {
                    b.getShort(); // priority
                    b.getShort(); // weight
                    int port = b.getShort() & 0xffff;
                    out.add(new Record(name, type, name(b), port));
                }
                case 1 -> {
                    if (length == 4) {
                        byte[] a = new byte[4];
                        b.get(a);
                        out.add(new Record(name, type, (a[0] & 255) + "." + (a[1] & 255) + "."
                                + (a[2] & 255) + "." + (a[3] & 255), 0));
                    }
                }
                default -> { }
            }
            b.position(start + length);
        }
        return out;
    }

    /** A name, following pointers to names earlier in the message. */
    private static String name(ByteBuffer b) {
        StringBuilder out = new StringBuilder();
        int end = -1;
        int jumps = 0;
        while (true) {
            int length = b.get() & 0xff;
            if (length == 0) {
                break;
            }
            if ((length & 0xc0) == 0xc0) {
                int to = ((length & 0x3f) << 8) | (b.get() & 0xff);
                if (end < 0) {
                    end = b.position();
                }
                if (++jumps > 20) {
                    throw new IllegalArgumentException("loop");
                }
                b.position(to);
                continue;
            }
            byte[] label = new byte[length];
            b.get(label);
            if (!out.isEmpty()) {
                out.append('.');
            }
            out.append(new String(label, StandardCharsets.UTF_8));
        }
        if (end >= 0) {
            b.position(end);
        }
        return out.toString();
    }
}
