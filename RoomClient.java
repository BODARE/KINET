package app.kinet.test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * One device's connection to a meeting room. Used by both the Android and Windows apps.
 * All callbacks arrive on a background thread.
 */
final class RoomClient {

    interface Listener {
        void onJoined(int myId);

        void onRoster(List<Room.Person> people);

        void onScreen(int fromId, byte[] jpeg);

        void onCamera(int fromId, byte[] jpeg);

        void onAudio(int fromId, byte[] pcm);

        void onControlRequest(int fromId);

        void onControlReply(int targetId, boolean allowed);

        void onInput(int fromId, Room.Input input);

        void onControlEnded(int otherId);

        void onClosed(String reason);
    }

    private final Listener listener;
    private volatile Socket socket;
    private volatile RelayLink relayLink;
    private volatile SecureChannel channel;
    private volatile SecureChannel.Sealer sealer;
    private volatile boolean open;
    private volatile boolean closedByMe;
    private volatile int myId = -1;
    private volatile String notice;

    private final AtomicReference<byte[]> pendingScreen = new AtomicReference<>();
    private final AtomicReference<byte[]> pendingCamera = new AtomicReference<>();
    private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(256);
    private final Semaphore wake = new Semaphore(0);

    RoomClient(Listener listener) {
        this.listener = listener;
    }

    int myId() {
        return myId;
    }

    boolean isOpen() {
        return open;
    }

    /** Connects over the same Wi-Fi in the background. Result arrives as onJoined or onClosed. */
    void connect(String host, int port, String code, String name, String kind) {
        Thread t = new Thread(() -> run(host, port, null, code, name, kind), "kinet-room-client");
        t.setDaemon(true);
        t.start();
    }

    /** Connects through the Trustlink internet server (any network). Needs only the code. */
    void connectViaInternet(String server, String code, String name, String kind) {
        Thread t = new Thread(() -> run(null, 0, server, code, name, kind), "kinet-room-client");
        t.setDaemon(true);
        t.start();
    }

    private void run(String host, int port, String server, String code, String name, String kind) {
        Socket s = new Socket();
        socket = s;
        boolean joined = false;
        boolean reached = false;
        String reason;
        try {
            sealer = new SecureChannel.Sealer(code);
            SecureChannel ch;
            if (server != null) {
                RelayLink link = RelayLink.join(server, code); // may wait while a sleeping server wakes up
                relayLink = link;
                reached = true;
                ch = new SecureChannel(link.in(), link.out(), sealer);
            } else {
                s.setReceiveBufferSize(512 * 1024);
                s.connect(new InetSocketAddress(host, port), 6000);
                s.setTcpNoDelay(true);
                reached = true;
                ch = new SecureChannel(s.getInputStream(), s.getOutputStream(), sealer);
            }
            channel = ch;
            open = true;
            ch.send(Room.JOIN, (Room.cleanName(name) + "\t" + kind).getBytes(StandardCharsets.UTF_8));
            startWriter();

            while (open) {
                SecureChannel.Message m = ch.receive();
                byte[] body = m.body;
                switch (m.type) {
                    case Room.WELCOME:
                        myId = Room.readInt(body);
                        joined = true;
                        listener.onJoined(myId);
                        break;
                    case Room.ROSTER:
                        listener.onRoster(Room.decodeRoster(body));
                        break;
                    case Room.SCREEN:
                        if (body.length > 4) listener.onScreen(Room.readInt(body), Room.tail(body, 4));
                        break;
                    case Room.CAMERA:
                        if (body.length > 4) listener.onCamera(Room.readInt(body), Room.tail(body, 4));
                        break;
                    case Room.AUDIO:
                        if (body.length > 4) listener.onAudio(Room.readInt(body), Room.tail(body, 4));
                        break;
                    case Room.CONTROL_REQUEST:
                        listener.onControlRequest(Room.readInt(body));
                        break;
                    case Room.CONTROL_REPLY:
                        listener.onControlReply(Room.readInt(body), Room.readFlag(body, 4));
                        break;
                    case Room.INPUT: {
                        Room.Input in = Room.decodeInput(body);
                        if (in != null) listener.onInput(Room.readInt(body), in);
                        break;
                    }
                    case Room.CONTROL_END:
                        listener.onControlEnded(Room.readInt(body));
                        break;
                    case Room.NOTICE:
                        notice = new String(body, StandardCharsets.UTF_8);
                        break;
                    default:
                        break;
                }
            }
            reason = "Left the meeting.";
        } catch (SecureChannel.WrongCodeException e) {
            reason = "Wrong room code.";
        } catch (IOException e) {
            RelayLink link = relayLink;
            String relayReason = link != null ? link.closeReason() : null;
            if (closedByMe) {
                reason = "Left the meeting.";
            } else if (notice != null) {
                reason = notice;
            } else if (relayReason != null) {
                reason = relayReason;
            } else if (joined) {
                reason = "The meeting ended or the connection was lost.";
            } else if (reached) {
                reason = "The host turned us away. Check the room code.";
            } else if (server != null) {
                String m = e.getMessage();
                reason = (m != null && !m.isEmpty() && !(e instanceof java.net.SocketTimeoutException))
                        ? m : "Could not reach the internet server. Check your internet connection and try again.";
            } else {
                reason = "Could not reach the host. Check the address and that you are on the same Wi-Fi.";
            }
        } catch (RuntimeException e) {
            reason = "Unexpected problem: " + e.getClass().getSimpleName();
        } finally {
            open = false;
            wake.release();
            try {
                s.close();
            } catch (IOException ignored) {
                // Already closed.
            }
            RelayLink link = relayLink;
            if (link != null) link.close();
        }
        listener.onClosed(reason);
    }

    private void startWriter() {
        Thread t = new Thread(() -> {
            try {
                while (open) {
                    wake.tryAcquire(500, TimeUnit.MILLISECONDS);
                    wake.drainPermits();
                    drain();
                    byte[] screen = pendingScreen.getAndSet(null);
                    if (screen != null) channel.sendSealed(screen);
                    drain();
                    byte[] camera = pendingCamera.getAndSet(null);
                    if (camera != null) channel.sendSealed(camera);
                    drain();
                }
            } catch (Exception ignored) {
                // Connection closed.
            }
        }, "kinet-room-client-writer");
        t.setDaemon(true);
        t.start();
    }

    private void drain() throws IOException {
        byte[] w;
        while ((w = queue.poll()) != null) channel.sendSealed(w);
    }

    private void enqueue(byte type, byte[] body) {
        SecureChannel.Sealer s = sealer;
        if (!open || s == null) return;
        try {
            if (queue.offer(s.seal(type, body))) wake.release();
        } catch (IOException ignored) {
            // Could not lock message.
        }
    }

    // ------------------------------------------------------------------ actions

    /** Newest picture of my screen. Older unsent pictures are replaced, never queued. */
    void sendScreen(byte[] jpeg) {
        SecureChannel.Sealer s = sealer;
        if (!open || s == null) return;
        try {
            pendingScreen.set(s.seal(Room.SCREEN, jpeg));
            wake.release();
        } catch (IOException ignored) {
            // Could not lock picture.
        }
    }

    /** Newest picture from my camera. Older unsent pictures are replaced, never queued. */
    void sendCamera(byte[] jpeg) {
        SecureChannel.Sealer s = sealer;
        if (!open || s == null) return;
        try {
            pendingCamera.set(s.seal(Room.CAMERA, jpeg));
            wake.release();
        } catch (IOException ignored) {
            // Could not lock picture.
        }
    }

    void sendAudio(byte[] pcm) {
        if (queue.remainingCapacity() > 64) enqueue(Room.AUDIO, pcm);
    }

    void sendState(boolean sharing, boolean micOn, boolean cameraOn) {
        enqueue(Room.STATE, new byte[]{(byte) (sharing ? 1 : 0), (byte) (micOn ? 1 : 0), (byte) (cameraOn ? 1 : 0)});
    }

    void requestControl(int targetId) {
        enqueue(Room.CONTROL_REQUEST, Room.intBytes(targetId));
    }

    void replyControl(int requesterId, boolean allow) {
        enqueue(Room.CONTROL_REPLY, Room.intAndFlag(requesterId, allow));
    }

    void sendInput(int targetId, Room.Input input) {
        enqueue(Room.INPUT, Room.encodeInput(targetId, input));
    }

    void endControl(int otherId) {
        enqueue(Room.CONTROL_END, Room.intBytes(otherId));
    }

    void leave() {
        closedByMe = true;
        open = false;
        wake.release();
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // Already closed.
            }
        }
        RelayLink link = relayLink;
        if (link != null) link.close();
    }
}
