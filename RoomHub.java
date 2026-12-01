package app.kinet.test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The meeting room host. Runs on whichever device clicks "Host a meeting".
 * Passes screens, voices and control commands between room members.
 *
 * Rules it enforces:
 * - Only devices that know the room code can join (every message is locked with it).
 * - Remote control commands reach a computer ONLY after that computer's owner clicked Allow,
 *   and only from the one person they allowed.
 * - A slow device never slows down the others: old screen pictures are skipped, not queued.
 */
final class RoomHub {

    private final SecureChannel.Sealer sealer;
    private final Map<Integer, Member> members = new ConcurrentHashMap<>();
    /** Who is allowed to control whom: target id -> controller id. */
    private final Map<Integer, Integer> controlGrants = new ConcurrentHashMap<>();
    private final AtomicInteger nextId = new AtomicInteger(1);
    private volatile boolean running;
    private volatile ServerSocket server;

    RoomHub(String code) throws IOException {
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
                    Thread h = new Thread(() -> serve(s), "kinet-room-member");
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
    }

    // ------------------------------------------------------------------ one member

    private final class Member {
        final int id;
        final String name;
        final String kind;
        final Socket socket;
        final SecureChannel channel;
        volatile boolean sharing;
        volatile boolean micOn;
        volatile boolean open = true;

        /** Latest screen picture from each other member; older ones are skipped. */
        final Map<Integer, byte[]> pendingScreens = new ConcurrentHashMap<>();
        final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(256);
        final Semaphore wake = new Semaphore(0);

        Member(int id, String name, String kind, Socket socket, SecureChannel channel) {
            this.id = id;
            this.name = name;
            this.kind = kind;
            this.socket = socket;
            this.channel = channel;
        }

        void send(byte[] wire) {
            if (open && queue.offer(wire)) wake.release();
        }

        /** Voice is dropped first when a device falls behind, so control messages still get through. */
        void sendVoice(byte[] wire) {
            if (open && queue.remainingCapacity() > 64 && queue.offer(wire)) wake.release();
        }

        void sendScreen(int from, byte[] wire) {
            if (!open) return;
            pendingScreens.put(from, wire);
            wake.release();
        }

        void startWriter() {
            Thread t = new Thread(() -> {
                try {
                    while (open) {
                        wake.tryAcquire(500, TimeUnit.MILLISECONDS);
                        wake.drainPermits();
                        drainQueue();
                        Iterator<Integer> it = pendingScreens.keySet().iterator();
                        while (it.hasNext()) {
                            byte[] frame = pendingScreens.remove(it.next());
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
            open = false;
            wake.release();
            try {
                socket.close();
            } catch (IOException ignored) {
                // Already closed.
            }
        }

        Room.Person toPerson() {
            return new Room.Person(id, name, kind, sharing, micOn);
        }
    }

    // ------------------------------------------------------------------ serving

    private void serve(Socket socket) {
        Member me = null;
        try {
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(15000);
            SecureChannel channel = new SecureChannel(socket.getInputStream(), socket.getOutputStream(), sealer);
            SecureChannel.Message join = channel.receive();
            if (join.type != Room.JOIN) throw new IOException("Not a Trustlink meeting app");
            if (members.size() >= Room.MAX_PEOPLE) {
                channel.send(Room.NOTICE, "This meeting is full.".getBytes(StandardCharsets.UTF_8));
                throw new IOException("Room full");
            }
            String[] parts = new String(join.body, StandardCharsets.UTF_8).split("\t", 2);
            String name = Room.cleanName(parts[0]);
            String kind = parts.length > 1 && Room.KIND_WINDOWS.equals(parts[1]) ? Room.KIND_WINDOWS : Room.KIND_ANDROID;

            me = new Member(nextId.getAndIncrement(), name, kind, socket, channel);
            members.put(me.id, me);
            socket.setSoTimeout(0);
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
            try {
                socket.close();
            } catch (IOException ignored) {
                // Already closed.
            }
            if (me != null) {
                me.close();
                members.remove(me.id);
                endAllControlFor(me.id);
                broadcastRoster();
            }
        }
    }

    private void route(Member from, SecureChannel.Message m) throws IOException {
        byte[] body = m.body;
        switch (m.type) {
            case Room.STATE: {
                from.sharing = Room.readFlag(body, 0);
                from.micOn = Room.readFlag(body, 1);
                if (!from.sharing) endAllControlFor(from.id);
                broadcastRoster();
                break;
            }
            case Room.SCREEN: {
                if (!from.sharing || body.length == 0) break;
                byte[] wire = sealer.seal(Room.SCREEN, Room.withId(from.id, body));
                for (Member other : members.values()) {
                    if (other != from) other.sendScreen(from.id, wire);
                }
                break;
            }
            case Room.AUDIO: {
                if (!from.micOn || body.length == 0 || body.length > 4 * Room.FRAME_BYTES) break;
                byte[] wire = sealer.seal(Room.AUDIO, Room.withId(from.id, body));
                for (Member other : members.values()) {
                    if (other != from) other.sendVoice(wire);
                }
                break;
            }
            case Room.CONTROL_REQUEST: {
                if (body.length < 4) break;
                Member target = members.get(Room.readInt(body));
                if (target != null && target != from && Room.KIND_WINDOWS.equals(target.kind)) {
                    target.send(sealer.seal(Room.CONTROL_REQUEST, Room.intBytes(from.id)));
                } else {
                    int targetId = Room.readInt(body);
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
            for (Member m : members.values()) m.send(wire);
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
