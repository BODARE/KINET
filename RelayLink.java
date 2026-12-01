package app.kinet.test;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Connection to the Trustlink internet server, which lets devices on DIFFERENT networks
 * (4G, other Wi-Fi) join the same meeting.
 *
 * Privacy: the server only passes along messages that are already locked with the room
 * code. It never receives the code (only a one-way "room number" made from it), so it
 * cannot see screens, cameras or voices, or send control commands.
 *
 * Message layout on the wire: [op][int stream][payload…]
 */
final class RelayLink {

    static final byte HELLO_HOST = 1;
    static final byte HELLO_JOIN = 2;
    static final byte READY = 3;
    static final byte ERROR = 4;
    static final byte OPEN = 10;
    static final byte DATA = 11;
    static final byte CLOSE = 12;
    static final byte BCAST = 13;          // [op][int exclude][payload] to every member except one
    static final byte BCAST_SCREEN = 14;   // [op][int exclude][int key][payload]; only the newest per key is kept

    /** Waiting time for the server, including up to a minute for a sleeping free server to wake. */
    static final int CONNECT_TIMEOUT_MS = 90_000;

    interface HostListener {
        void onMemberOpen(int stream);

        void onMemberData(int stream, byte[] data);

        void onMemberClose(int stream);

        void onRelayClosed(String reason);
    }

    private final WebSocket ws;
    private volatile boolean open = true;
    private volatile String closeReason;

    // Host side: ordered queue plus newest-only screen pictures.
    private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(1024);
    private final Map<Integer, byte[]> screens = new ConcurrentHashMap<>();
    private final Semaphore wake = new Semaphore(0);

    // Member side: data arriving from the host.
    private final BlockingQueue<byte[]> incoming = new LinkedBlockingQueue<>();
    private static final byte[] END = new byte[0];

    private RelayLink(WebSocket ws) {
        this.ws = ws;
    }

    /** A one-way room number made from the code. The server sees this, never the code. */
    static String roomIdFor(String code) throws IOException {
        try {
            PBEKeySpec spec = new PBEKeySpec(SecureChannel.normalize(code).toCharArray(),
                    "trustlink-room-id-v1".getBytes(StandardCharsets.UTF_8), 20000, 128);
            byte[] raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1").generateSecret(spec).getEncoded();
            StringBuilder sb = new StringBuilder();
            for (byte b : raw) sb.append(String.format("%02x", b & 0xFF));
            return sb.toString();
        } catch (Exception e) {
            throw new IOException("Could not prepare the room number", e);
        }
    }

    static byte[] frame(byte op, int stream, byte[] payload) {
        ByteBuffer b = ByteBuffer.allocate(5 + payload.length);
        b.put(op).putInt(stream).put(payload);
        return b.array();
    }

    private static String text(byte[] msg) {
        return new String(msg, 5, msg.length - 5, StandardCharsets.UTF_8);
    }

    private static int stream(byte[] msg) {
        return ByteBuffer.wrap(msg, 1, 4).getInt();
    }

    /** Opens a meeting room on the server. Members appear through the listener. */
    static RelayLink host(String server, String code, HostListener listener) throws IOException {
        RelayLink link = open(server, code, HELLO_HOST);
        link.startHostReader(listener);
        link.startHostWriter();
        link.startKeepAlive();
        return link;
    }

    /** Joins a meeting room on the server. Use {@link #in()} and {@link #out()} to talk to the host. */
    static RelayLink join(String server, String code) throws IOException {
        RelayLink link = open(server, code, HELLO_JOIN);
        link.startMemberReader();
        link.startKeepAlive();
        return link;
    }

    private static RelayLink open(String server, String code, byte hello) throws IOException {
        if (server == null || server.trim().isEmpty()) {
            throw new IOException("No internet server is set. Add the server address in the app first.");
        }
        WebSocket ws = WebSocket.connect(server, CONNECT_TIMEOUT_MS);
        try {
            ws.send(frame(hello, 0, roomIdFor(code).getBytes(StandardCharsets.UTF_8)));
            byte[] reply = ws.read();
            if (reply.length >= 5 && reply[0] == READY) return new RelayLink(ws);
            if (reply.length >= 5 && reply[0] == ERROR) throw new IOException(text(reply));
            throw new IOException("The internet server gave an unexpected answer.");
        } catch (IOException e) {
            ws.close();
            throw e;
        }
    }

    boolean isOpen() {
        return open && !ws.isClosed();
    }

    void close() {
        open = false;
        wake.release();
        incoming.offer(END);
        ws.close();
    }

    private void startKeepAlive() {
        Thread t = new Thread(() -> {
            // Pings keep the connection (and a free server) awake during quiet moments.
            while (open) {
                try {
                    Thread.sleep(20_000);
                    if (open) ws.ping();
                } catch (Exception e) {
                    return;
                }
            }
        }, "trustlink-relay-ping");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------ member side

    private void startMemberReader() {
        Thread t = new Thread(() -> {
            try {
                while (open) {
                    byte[] msg = ws.read();
                    if (msg.length < 5) continue;
                    if (msg[0] == DATA) {
                        incoming.offer(Room.tail(msg, 5));
                    } else if (msg[0] == ERROR) {
                        closeReason = text(msg);
                        break;
                    }
                }
            } catch (IOException ignored) {
                // Connection ended.
            } finally {
                open = false;
                incoming.offer(END);
                ws.close();
            }
        }, "trustlink-relay-member-in");
        t.setDaemon(true);
        t.start();
    }

    String closeReason() {
        return closeReason;
    }

    /** Bytes coming from the meeting host. */
    InputStream in() {
        return new QueueInputStream(incoming);
    }

    /** Bytes going to the meeting host. Each flush becomes one message. */
    OutputStream out() {
        return new FlushingOutputStream(data -> {
            if (!open) throw new EOFException("Connection closed");
            ws.send(frame(DATA, 0, data));
        });
    }

    // ------------------------------------------------------------------ host side

    private void startHostReader(HostListener listener) {
        Thread t = new Thread(() -> {
            String reason = "The internet server closed the connection.";
            try {
                while (open) {
                    byte[] msg = ws.read();
                    if (msg.length < 5) continue;
                    int s = stream(msg);
                    switch (msg[0]) {
                        case OPEN:
                            listener.onMemberOpen(s);
                            break;
                        case DATA:
                            listener.onMemberData(s, Room.tail(msg, 5));
                            break;
                        case CLOSE:
                            listener.onMemberClose(s);
                            break;
                        case ERROR:
                            reason = text(msg);
                            open = false;
                            break;
                        default:
                            break;
                    }
                }
            } catch (IOException ignored) {
                // Connection ended.
            } finally {
                open = false;
                wake.release();
                ws.close();
                listener.onRelayClosed(reason);
            }
        }, "trustlink-relay-host-in");
        t.setDaemon(true);
        t.start();
    }

    private void startHostWriter() {
        Thread t = new Thread(() -> {
            try {
                while (open) {
                    wake.tryAcquire(500, TimeUnit.MILLISECONDS);
                    wake.drainPermits();
                    drain();
                    Iterator<Integer> it = screens.keySet().iterator();
                    while (it.hasNext()) {
                        byte[] f = screens.remove(it.next());
                        if (f != null) ws.send(f);
                        drain(); // keep voice and control quick between big pictures
                    }
                }
            } catch (IOException | InterruptedException ignored) {
                // Connection ended.
            }
        }, "trustlink-relay-host-out");
        t.setDaemon(true);
        t.start();
    }

    private void drain() throws IOException {
        byte[] f;
        while ((f = queue.poll()) != null) ws.send(f);
    }

    private void enqueue(byte[] f) {
        if (open && queue.offer(f)) wake.release();
    }

    /** One message to one member. */
    void sendTo(int stream, byte[] wire) {
        enqueue(frame(DATA, stream, wire));
    }

    /** The same message to every member except one (0 = nobody excluded). */
    void broadcast(int exclude, byte[] wire, boolean droppable) {
        if (droppable && queue.remainingCapacity() < 128) return;
        enqueue(frame(BCAST, exclude, wire));
    }

    /** A screen or camera picture to everyone; older unsent pictures with the same key are replaced. */
    void broadcastScreen(int exclude, int key, byte[] wire) {
        if (!open) return;
        ByteBuffer b = ByteBuffer.allocate(9 + wire.length);
        b.put(BCAST_SCREEN).putInt(exclude).putInt(key).put(wire);
        screens.put(key, b.array());
        wake.release();
    }

    void kick(int stream) {
        enqueue(frame(CLOSE, stream, new byte[0]));
    }

    // ------------------------------------------------------------------ small stream helpers

    interface Sender {
        void send(byte[] data) throws IOException;
    }

    /** Collects writes and sends them as one message on flush. */
    static final class FlushingOutputStream extends OutputStream {
        private final ByteArrayOutputStream buf = new ByteArrayOutputStream(8 * 1024);
        private final Sender sender;

        FlushingOutputStream(Sender sender) {
            this.sender = sender;
        }

        @Override
        public synchronized void write(int b) {
            buf.write(b);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            buf.write(b, off, len);
        }

        @Override
        public synchronized void flush() throws IOException {
            if (buf.size() == 0) return;
            byte[] data = buf.toByteArray();
            buf.reset();
            sender.send(data);
        }
    }

    /** Reads chunks from a queue; an empty chunk means the end. */
    static final class QueueInputStream extends InputStream {
        private final BlockingQueue<byte[]> queue;
        private byte[] current = new byte[0];
        private int pos;
        private boolean ended;

        QueueInputStream(BlockingQueue<byte[]> queue) {
            this.queue = queue;
        }

        private boolean fill() throws IOException {
            while (!ended && pos >= current.length) {
                try {
                    byte[] next = queue.take();
                    if (next.length == 0) {
                        ended = true;
                        queue.offer(next); // let other readers see the end too
                        return false;
                    }
                    current = next;
                    pos = 0;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted");
                }
            }
            return !ended;
        }

        @Override
        public int read() throws IOException {
            if (!fill()) return -1;
            return current[pos++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (!fill()) return -1;
            int n = Math.min(len, current.length - pos);
            System.arraycopy(current, pos, b, off, n);
            pos += n;
            return n;
        }

        @Override
        public int available() {
            return Math.max(0, current.length - pos);
        }
    }
}
