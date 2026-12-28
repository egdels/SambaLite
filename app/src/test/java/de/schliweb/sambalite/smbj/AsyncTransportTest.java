package de.schliweb.sambalite.smbj;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.hierynomus.mssmb2.SMB2Packet;
import com.hierynomus.mssmb2.SMB2PacketData;
import com.hierynomus.protocol.transport.PacketFactory;
import com.hierynomus.protocol.transport.PacketHandlers;
import com.hierynomus.protocol.transport.PacketReceiver;
import com.hierynomus.protocol.transport.PacketSerializer;
import com.hierynomus.protocol.transport.TransportException;
import com.hierynomus.smb.SMBBuffer;
import com.hierynomus.smbj.transport.tcp.async.AsyncDirectTcpTransport;
import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.channels.AsynchronousChannelGroup;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/**
 * SMBJ's asynchronous transport, patched in smbj-patch: a write that fails must not be tried again
 * on the threads of the channel group, where an exception ends the app (Play Console, 3.4.0:
 * IllegalStateException "Transport is not connected" from startAsyncWrite).
 */
public class AsyncTransportTest {

  /** More than the socket buffers of both sides take, so the write stays pending. */
  private static final int PACKET = 32 * 1024 * 1024;

  private final List<Throwable> uncaught = new CopyOnWriteArrayList<>();
  private final List<Throwable> reported = new CopyOnWriteArrayList<>();
  private ExecutorService pool;
  private AsynchronousChannelGroup group;
  private ServerSocket server;

  @Before
  public void setUp() throws Exception {
    pool =
        Executors.newFixedThreadPool(
            2,
            r -> {
              Thread t = new Thread(r, "async-transport-test");
              t.setDaemon(true);
              t.setUncaughtExceptionHandler((th, e) -> uncaught.add(e));
              return t;
            });
    group = AsynchronousChannelGroup.withThreadPool(pool);
    server = new ServerSocket();
    server.setReceiveBufferSize(4096);
    server.bind(new InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 0));
  }

  @After
  public void tearDown() throws Exception {
    server.close();
    group.shutdownNow();
    group.awaitTermination(5, TimeUnit.SECONDS);
  }

  private AsyncDirectTcpTransport<SMB2PacketData, SMB2Packet> transport(int soTimeout)
      throws Exception {
    PacketSerializer<SMB2Packet, SMBBuffer> serializer = p -> new SMBBuffer(new byte[PACKET]);
    PacketReceiver<SMB2PacketData> receiver =
        new PacketReceiver<>() {
          @Override
          public void handle(SMB2PacketData packet) {}

          @Override
          public void handleError(Throwable t) {
            reported.add(t);
          }
        };
    PacketFactory<SMB2PacketData> factory =
        new PacketFactory<>() {
          @Override
          public SMB2PacketData read(byte[] data) {
            throw new UnsupportedOperationException();
          }

          @Override
          public boolean canHandle(byte[] data) {
            return false;
          }
        };
    return new AsyncDirectTcpTransport<>(
        soTimeout, new PacketHandlers<>(serializer, receiver, factory), group);
  }

  private static void await(java.util.function.BooleanSupplier condition)
      throws InterruptedException {
    long until = System.currentTimeMillis() + 10_000;
    while (!condition.getAsBoolean() && System.currentTimeMillis() < until) {
      Thread.sleep(20);
    }
    Thread.sleep(300); // a write that is tried again runs right after
  }

  private static Object field(Object transport, String name) throws Exception {
    Field f = AsyncDirectTcpTransport.class.getDeclaredField(name);
    f.setAccessible(true);
    return f.get(transport);
  }

  @Test
  public void aWriteThatFailsWhileTheTransportIsBeingClosedEndsNothing() throws Exception {
    AsyncDirectTcpTransport<SMB2PacketData, SMB2Packet> transport = transport(0);
    transport.connect((InetSocketAddress) server.getLocalSocketAddress());
    Socket peer = server.accept();
    transport.write(new SMB2Packet()); // stays pending: the peer reads nothing

    // disconnect() marks the transport disconnected before it closes the channel. Meanwhile,
    // depending on timing, the next part of the write starts, or the write fails because the peer
    // resets the connection: either way nothing may be thrown, and nothing is written again.
    ((AtomicBoolean) field(transport, "connected")).set(false);
    peer.setSoLinger(true, 0);
    peer.close();
    java.util.Queue<?> queue = (java.util.Queue<?>) field(transport, "writeQueue");

    await(queue::isEmpty);
    assertEquals("nothing thrown on the channel group's threads", List.of(), uncaught);
    assertTrue(queue.isEmpty());
    assertFalse(((AtomicBoolean) field(transport, "writingNow")).get());
    transport.disconnect();
  }

  @Test
  public void aWriteThatTimesOutIsNotTriedAgain() throws Exception {
    // The timeout is set after connecting: given to the constructor it applies to the reader too,
    // whose read times out first and closes the channel, so the write would fail for that reason
    AsyncDirectTcpTransport<SMB2PacketData, SMB2Packet> transport = transport(0);
    transport.connect((InetSocketAddress) server.getLocalSocketAddress());
    transport.setSoTimeout(500);
    Socket peer = server.accept();
    transport.write(new SMB2Packet());

    await(() -> !reported.isEmpty());
    assertTrue(
        "the write timed out: " + reported,
        reported.get(0) instanceof java.nio.channels.InterruptedByTimeoutException
            || reported.get(0).getCause()
                instanceof java.nio.channels.InterruptedByTimeoutException);
    assertEquals("nothing thrown on the channel group's threads", List.of(), uncaught);
    assertFalse("a connection with a failed write is not connected", transport.isConnected());
    try {
      transport.write(new SMB2Packet());
      fail("a write on a transport that is not connected");
    } catch (TransportException expected) {
      assertTrue(expected.getMessage(), expected.getMessage().contains("not connected"));
    }
    peer.close();
    transport.disconnect();
  }
}
