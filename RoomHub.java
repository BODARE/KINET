package app.kinet.test;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The meeting room host. Runs on whichever device clicks "Host a meeting".
 * Passes screens, cameras, voices and control commands between room members.
 *
 * Members can arrive two ways:
 * - directly over the same Wi-Fi (TCP), or
 * - through the Trustlink internet server ({@link RelayLink}), from any network.
 *
 * Rules it enforces:
 * - Only devices that know the room code can join (every message is locked with it).
 * - Remote control commands reach a computer ONLY after that computer's owner clicked Allow,
 *   and only from the one person they allowed.
 * - A slow device never slows down the others: old pictures are skipped, not queued.
 */
final class RoomHub implements RelayLink.HostListener {

    interface RelayStatus {
        void onRelayClosed(String reason);
    }

    private final String code;
    private final SecureChannel.Sealer sealer;
    private final Map<Integer, Member> members = new ConcurrentHashMap<>();
    /** Who is allowed to control whom: target id -> controller id. */
    private final Map<Integer, Integer> controlGrants = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger(1);
    private volatile boolean running;
    private volatile ServerSocket server;

    private volatile RelayLink relay;
    private volatile RelayStatus relayStatus;
    private final Map<Integer, BlockingQueue<byte[]>> relayInboxes = new ConcurrentHashMap<>();

    RoomHub(String code) throws IOException {
        this.code = code;
        this.sealer = new SecureChannel.Sealer(code);
    }

    void start(int port) throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port), 128);
        server = ss;
        running = true;
        Thread t = new Thread(() -> {
            while (running) {
                try {
                    Socket s = ss.accept();
                    Thread h = new Thread(() -> serveSocket(s), "kinet-room-member");
                    h.setDaemon(true);
                    h.start();
                } catch (IOException e) {
                    if (!running) return;
                }
            }
        }, "kinet-room-hub");
        t.setDaemon(true);
        t.start();
    }

    /**
     * Also lets people join through the internet server. Blocks while connecting
     * (up to about a minute if the server is waking up), so call it off the main thread.
     */
    void openToInternet(String server, RelayStatus status) throws IOException {
        relayStatus = status;
        relay = RelayLink.host(server, code, this);
    }

    boolean isOpenToInternet() {
        RelayLink r = relay;
        return r != null && r.isOpen();
    }

    int peopleCount() {
        return members.size();
    }

    void stop() {
        running = false;
        ServerSocket ss = server;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
                // Already closed.
            }
        }
        for (Member m : members.values()) m.close();
        members.clear();
        controlGrants.clear();
        RelayLink r = relay;
        relay = null;
        if (r != null) r.close();
    }

    // ------------------------------------------------------------------ internet members

    @Override
    public void onMemberOpen(int stream) {
        BlockingQueue<byte[]> inbox = new LinkedBlockingQueue<>();
        relayInboxes.put(stream, inbox);
        RelayLink r = relay;
        if (r == null) return;
        InputStream in = new RelayLink.QueueInputStream(inbox);
        OutputStream out = new RelayLink.FlushingOutputStream(data -> r.sendTo(stream, data));
        Thread h = new Thread(() -> serve(in, out, stream, () -> {
            BlockingQueue<byte[]> q = relayInboxes.remove(stream);
            if (q != null) q.offer(new byte[0]);
            RelayLink rl = relay;
            if (rl != null) rl.kick(stream);
        }), "kinet-room-internet-member");
        h.setDaemon(true);
        h.start();
    }

    @Override
    public void onMemberData(int stream, byte[] data) {
        BlockingQueue<byte[]> q = relayInboxes.get(stream);
        if (q != null && data.length > 0) q.offer(data);
    }

    @Override
    public void onMemberClose(int stream) {
        BlockingQueue<byte[]> q = relayInboxes.remove(stream);
        if (q != null) q.offer(new byte[0]); // ends that member's stream
    }

    @Override
    public void onRelayClosed(String reason) {
        for (BlockingQueue<byte[]> q : relayInboxes.values()) q.offer(new byte[0]);
        relayInboxes.clear();
        RelayStatus s = relayStatus;
        if (running && s != null) s.onRelayClosed(reason);
    }

    // ------------------------------------------------------------------ one member

    private final class Member {
        final int id;
        final String name;
        final String kind;
        final SecureChannel channel;
        final int relayStream;        // 0 = on the same Wi-Fi; >0 = through the internet server
        final Runnable closer;
        volatile boolean sharing;
        volatile boolean micOn;
        volatile boolean cameraOn;
        volatile boolean open = true;

        /** Latest picture from each other member (screen and camera); older ones are skipped. */
        final Map<Integer, byte[]> pendingPictures = new ConcurrentHashMap<>();
        final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(256);
        final Semaphore wake = new Semaphore(0);

        Member(int id, String name, String kind, SecureChannel channel, int relayStream, Runnable closer) {
            this.id = id;
            this.name = name;
            this.kind = kind;
            this.channel = channel;
            this.relayStream = relayStream;
            this.closer = closer;
        }

        boolean viaInternet() {
            return relayStream > 0;
        }

        void send(byte[] wire) {
            if (!open) return;
            if (viaInternet()) {
                RelayLink r = relay;
                if (r != null) r.sendTo(relayStream, wire);
                return;
            }
            if (queue.offer(wire)) wake.release();
        }

        /** Voice is dropped first when a device falls behind, so control messages still get through. */
        void sendVoice(byte[] wire) {
            if (open && queue.remainingCapacity() > 64 && queue.offer(wire)) wake.release();
        }

        void sendPicture(int key, byte[] wire) {
            if (!open) return;
            pendingPictures.put(key, wire);
            wake.release();
        }

        void startWriter() {
            if (viaInternet()) return; // the internet server does the sending for these members
            Thread t = new Thread(() -> {
                try {
                    while (open) {
                        wake.tryAcquire(500, TimeUnit.MILLISECONDS);
                        wake.drainPermits();
                        drainQueue();
                        Iterator<Integer> it = pendingPictures.keySet().iterator();
                        while (it.hasNext()) {
                            byte[] frame = pendingPictures.remove(it.next());
                            if (frame != null) channel.sendSealed(frame);
                            drainQueue(); // keep voice smooth between big pictures
                        }
                    }
                } catch (Exception ignored) {
                    // Connection closed.
                } finally {
                    close();
                }
            }, "kinet-room-writer");
            t.setDaemon(true);
            t.start();
        }

        private void drainQueue() throws IOException {
            byte[] w;
            while ((w = queue.poll()) != null) channel.sendSealed(w);
        }

        void close() {
            if (!open) return;
            open = false;
            wake.release();
            closer.run();
        }

        Room.Person toPerson() {
            return new Room.Person(id, name, kind, sharing, micOn, cameraOn);
        }
    }

    // ------------------------------------------------------------------ serving

    private void serveSocket(Socket socket) {
        try {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(15000);
            serve(socket.getInputStream(), socket.getOutputStream(), 0, () -> {
                try {
                    socket.close();
                } catch (IOException ignored) {
                    // Already closed.
                }
            }, socket);
        } catch (IOException e) {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Already closed.
            }
        }
    }

    private void serve(InputStream in, OutputStream out, int relayStream, Runnable closer) {
        serve(in, out, relayStream, closer, null);
    }

    private void serve(InputStream in, OutputStream out, int relayStream, Runnable closer, Socket socket) {
        Member me = null;
        try {
            SecureChannel channel = new SecureChannel(in, out, sealer);
            SecureChannel.Message join = channel.receive();
            if (join.type != Room.JOIN) throw new IOException("Not a Trustlink meeting app");
            if (members.size() >= Room.MAX_PEOPLE) {
                channel.send(Room.NOTICE, "This meeting is full.".getBytes(StandardCharsets.UTF_8));
                throw new IOException("Room full");
            }
            String[] parts = new String(join.body, StandardCharsets.UTF_8).split("\t", 2);
            String name = Room.cleanName(parts[0]);
            String kind = parts.length > 1 && Room.KIND_WINDOWS.equals(parts[1]) ? Room.KIND_WINDOWS : Room.KIND_ANDROID;

            me = new Member(nextId.getAndIncrement(), name, kind, channel, relayStream, closer);
            members.put(me.id, me);
            if (socket != null) socket.setSoTimeout(0);
            me.startWriter();
            me.send(sealer.seal(Room.WELCOME, Room.intBytes(me.id)));
            broadcastRoster();

            while (running && me.open) {
                route(me, channel.receive());
            }
        } catch (SecureChannel.WrongCodeException e) {
            sleepQuietly(1000); // slow down code guessing
        } catch (Exception ignored) {
            // Member left.
        } finally {
            closer.run();
            if (me != null) {
                me.close();
                members.remove(me.id);
                endAllControlFor(me.id);
                broadcastRoster();
            }
        }
    }

    private boolean anyViaInternet() {
        for (Member m : members.values()) {
            if (m.viaInternet()) return true;
        }
        return false;
    }

    private void route(Member from, SecureChannel.Message m) throws IOException {
        byte[] body = m.body;
        switch (m.type) {
            case Room.STATE: {
                from.sharing = Room.readFlag(body, 0);
                from.micOn = Room.readFlag(body, 1);
                from.cameraOn = Room.readFlag(body, 2);
                if (!from.sharing) endAllControlFor(from.id);
                broadcastRoster();
                break;
            }
            case Room.SCREEN:
            case Room.CAMERA: {
                boolean camera = m.type == Room.CAMERA;
                if (body.length == 0 || (camera ? !from.cameraOn : !from.sharing)) break;
                int key = camera ? (from.id | Room.CAMERA_KEY) : from.id;
                byte[] wire = sealer.seal(m.type, Room.withId(from.id, body));
                for (Member other : members.values()) {
                    if (other != from && !other.viaInternet()) other.sendPicture(key, wire);
                }
                RelayLink r = relay;
                if (r != null && anyViaInternet()) r.broadcastScreen(from.relayStream, key, wire);
                break;
            }
            case Room.AUDIO: {
                if (!from.micOn || body.length == 0 || body.length > 4 * Room.FRAME_BYTES) break;
                byte[] wire = sealer.seal(Room.AUDIO, Room.withId(from.id, body));
                for (Member other : members.values()) {
                    if (other != from && !other.viaInternet()) other.sendVoice(wire);
                }
                RelayLink r = relay;
                if (r != null && anyViaInternet()) r.broadcast(from.relayStream, wire, true);
                break;
            }
            case Room.CONTROL_REQUEST: {
                if (body.length < 4) break;
                int targetId = Room.readInt(body);
                Member target = members.get(targetId);
                if (target != null && target != from && Room.KIND_WINDOWS.equals(target.kind)) {
                    target.send(sealer.seal(Room.CONTROL_REQUEST, Room.intBytes(from.id)));
                } else {
                    from.send(sealer.seal(Room.CONTROL_REPLY, Room.intAndFlag(targetId, false)));
                }
                break;
            }
            case Room.CONTROL_REPLY: {
                if (body.length < 5) break;
                int requesterId = Room.readInt(body);
                boolean ok = Room.readFlag(body, 4);
                Member requester = members.get(requesterId);
                if (requester == null) break;
                if (ok) {
                    Integer previous = controlGrants.put(from.id, requesterId);
                    if (previous != null && previous != requesterId) {
                        Member old = members.get(previous);
                        if (old != null) old.send(sealer.seal(Room.CONTROL_END, Room.intBytes(from.id)));
                    }
                }
                requester.send(sealer.seal(Room.CONTROL_REPLY, Room.intAndFlag(from.id, ok)));
                break;
            }
            case Room.INPUT: {
                if (body.length < 17) break;
                int targetId = Room.readInt(body);
                Integer allowed = controlGrants.get(targetId);
                if (allowed == null || allowed != from.id) break; // not allowed: dropped silently
                Member target = members.get(targetId);
                if (target != null) {
                    target.send(sealer.seal(Room.INPUT, Room.withId(from.id, body, 4, body.length - 4)));
                }
                break;
            }
            case Room.CONTROL_END: {
                if (body.length < 4) break;
                int otherId = Room.readInt(body);
                boolean ended = controlGrants.remove(from.id, otherId) || controlGrants.remove(otherId, from.id);
                Member other = members.get(otherId);
                if (ended && other != null) other.send(sealer.seal(Room.CONTROL_END, Room.intBytes(from.id)));
                break;
            }
            default:
                break;
        }
    }

    private void endAllControlFor(int id) {
        Iterator<Map.Entry<Integer, Integer>> it = controlGrants.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Integer> e = it.next();
            int target = e.getKey();
            int controller = e.getValue();
            if (target == id || controller == id) {
                it.remove();
                int other = target == id ? controller : target;
                Member m = members.get(other);
                if (m != null) {
                    try {
                        m.send(sealer.seal(Room.CONTROL_END, Room.intBytes(id)));
                    } catch (IOException ignored) {
                        // Could not lock message.
                    }
                }
            }
        }
    }

    private void broadcastRoster() {
        try {
            List<Room.Person> people = new ArrayList<>();
            for (Member m : members.values()) people.add(m.toPerson());
            people.sort((a, b) -> Integer.compare(a.id, b.id));
            byte[] wire = sealer.seal(Room.ROSTER, Room.encodeRoster(people));
            for (Member m : members.values()) {
                if (!m.viaInternet()) m.send(wire);
            }
            RelayLink r = relay;
            if (r != null && anyViaInternet()) r.broadcast(0, wire, false);
        } catch (IOException ignored) {
            // Could not build roster.
        }
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
