package app.kinet.test;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Trustlink internet server ("relay").
 *
 * Lets devices on different networks join one meeting. The meeting host connects here
 * and opens a room; members connect with the same one-way room number and are passed
 * through to the host. Everything passing through is already locked with the room code,
 * which this server never sees. It stores nothing and keeps no logs of content.
 *
 * Run: java app.kinet.test.TrustlinkRelay   (listens on $PORT, default 8080)
 */
public final class TrustlinkRelay {

    static final int MAX_MEMBERS_PER_ROOM = 100;
    static final int MAX_ROOMS = 500;

    private final Map<String, RelayRoom> rooms = new ConcurrentHashMap<>();
    private final AtomicLong bytesOut = new AtomicLong();
    private final Map<Conn, Boolean> all = new ConcurrentHashMap<>();

    public static void main(String[] args) throws IOException {
        int port = 8080;
        String env = System.getenv("PORT");
        if (env != null && !env.isEmpty()) port = Integer.parseInt(env.trim());
        if (args.length > 0) port = Integer.parseInt(args[0]);
        new TrustlinkRelay().run(port);
    }

    void run(int port) throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port), 256);
        System.out.println("Trustlink relay listening on port " + port);
        Thread pinger = new Thread(this::pingLoop, "relay-ping");
        pinger.setDaemon(true);
        pinger.start();
        while (true) {
            Socket s = ss.accept();
            Thread t = new Thread(() -> handle(s), "relay-conn");
            t.setDaemon(true);
            t.start();
        }
    }

    /** Starts the server in the background (for tests). Returns the port. */
    int startInBackground(int port) throws IOException {
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(port), 256);
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Socket s = ss.accept();
                    Thread h = new Thread(() -> handle(s), "relay-conn");
                    h.setDaemon(true);
                    h.start();
                } catch (IOException e) {
                    return;
                }
            }
        }, "relay-accept");
        t.setDaemon(true);
        t.start();
        return ss.getLocalPort();
    }

    private void pingLoop() {
        while (true) {
            try {
                Thread.sleep(20_000);
            } catch (InterruptedException e) {
                return;
            }
            for (Conn c : all.keySet()) c.ping();
        }
    }

    // ------------------------------------------------------------------ one connection

    private final class Conn {
        final WebSocket ws;
        volatile boolean open = true;
        volatile int stream;          // member stream number (0 for host)
        volatile RelayRoom room;
        final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(1024);
        final Map<Integer, byte[]> screens = new ConcurrentHashMap<>();
        final Semaphore wake = new Semaphore(0);

        Conn(WebSocket ws) {
            this.ws = ws;
        }

        void send(byte[] frame) {
            if (open && queue.offer(frame)) wake.release();
        }

        void sendDroppable(byte[] frame) {
            if (open && queue.remainingCapacity() > 128 && queue.offer(frame)) wake.release();
        }

        void sendScreen(int key, byte[] frame) {
            if (!open) return;
            screens.put(key, frame);
            wake.release();
        }

        void ping() {
            try {
                if (open) ws.ping();
            } catch (IOException e) {
                close();
            }
        }

        void startWriter() {
            Thread t = new Thread(() -> {
                try {
                    while (open) {
                        wake.tryAcquire(500, TimeUnit.MILLISECONDS);
                        wake.drainPermits();
                        drain();
                        Iterator<Integer> it = screens.keySet().iterator();
                        while (it.hasNext()) {
                            byte[] f = screens.remove(it.next());
                            if (f != null) {
                                ws.send(f);
                                bytesOut.addAndGet(f.length);
                            }
                            drain();
                        }
                    }
                } catch (IOException | InterruptedException ignored) {
                    // Gone.
                } finally {
                    close();
                }
            }, "relay-writer");
            t.setDaemon(true);
            t.start();
        }

        private void drain() throws IOException {
            byte[] f;
            while ((f = queue.poll()) != null) {
                ws.send(f);
                bytesOut.addAndGet(f.length);
            }
        }

        void close() {
            if (!open) return;
            open = false;
            wake.release();
            ws.close();
        }
    }

    private static final class RelayRoom {
        final String id;
        final Conn host;
        final Map<Integer, Conn> members = new ConcurrentHashMap<>();
        final AtomicInteger nextStream = new AtomicInteger(1);

        RelayRoom(String id, Conn host) {
            this.id = id;
            this.host = host;
        }
    }

    // ------------------------------------------------------------------ handling

    private void handle(Socket s) {
        WebSocket ws;
        try {
            s.setSoTimeout(20_000);
            s.setTcpNoDelay(true);
            InputStream in = new BufferedInputStream(s.getInputStream(), 64 * 1024);
            String head = WebSocket.readHttpHead(in);
            String first = head.split("\r\n", 2)[0];
            boolean upgrade = "websocket".equalsIgnoreCase(String.valueOf(WebSocket.header(head, "Upgrade")));
            if (!upgrade) {
                String[] parts = first.split(" ");
                String path = parts.length > 1 ? parts[1] : "/";
                if (path.startsWith("/join")) {
                    htmlResponse(s, first.startsWith("HEAD ") ? "" : JOIN_PAGE);
                } else {
                    plainResponse(s, first.startsWith("HEAD ") ? "" : "Trustlink relay is running. Rooms open: "
                            + rooms.size() + "\n");
                }
                return;
            }
            ws = WebSocket.accept(s, in, head);
            s.setSoTimeout(60_000); // must say hello within a minute
        } catch (IOException e) {
            closeQuietly(s);
            return;
        }

        Conn c = new Conn(ws);
        all.put(c, Boolean.TRUE);
        try {
            byte[] hello = ws.read();
            s.setSoTimeout(0);
            if (hello.length < 5 + 16) throw new IOException("bad hello");
            String roomId = new String(hello, 5, hello.length - 5, StandardCharsets.UTF_8);
            if (!roomId.matches("[0-9a-f]{32}")) throw new IOException("bad room id");
            c.startWriter();
            if (hello[0] == RelayLink.HELLO_HOST) {
                runHost(c, roomId);
            } else if (hello[0] == RelayLink.HELLO_JOIN) {
                runMember(c, roomId);
            }
        } catch (IOException ignored) {
            // Connection ended.
        } finally {
            all.remove(c);
            c.close();
        }
    }

    private void runHost(Conn c, String roomId) throws IOException {
        if (rooms.size() >= MAX_ROOMS) {
            refuse(c, "The internet server is busy. Please try again later.");
            return;
        }
        RelayRoom room = new RelayRoom(roomId, c);
        RelayRoom existing = rooms.putIfAbsent(roomId, room);
        if (existing != null) {
            if (existing.host.open) {
                refuse(c, "A meeting with this code is already running.");
                return;
            }
            rooms.remove(roomId, existing);
            if (rooms.putIfAbsent(roomId, room) != null) {
                refuse(c, "A meeting with this code is already running.");
                return;
            }
        }
        c.room = room;
        c.send(RelayLink.frame(RelayLink.READY, 0, new byte[0]));
        try {
            while (c.open) {
                byte[] m = c.ws.read();
                if (m.length < 5) continue;
                int stream = ByteBuffer.wrap(m, 1, 4).getInt();
                switch (m[0]) {
                    case RelayLink.DATA: {
                        Conn member = room.members.get(stream);
                        if (member != null) member.send(RelayLink.frame(RelayLink.DATA, 0, Room.tail(m, 5)));
                        break;
                    }
                    case RelayLink.BCAST: {
                        byte[] out = RelayLink.frame(RelayLink.DATA, 0, Room.tail(m, 5));
                        for (Conn member : room.members.values()) {
                            if (member.stream != stream) member.sendDroppable(out);
                        }
                        break;
                    }
                    case RelayLink.BCAST_SCREEN: {
                        if (m.length < 9) break;
                        int key = ByteBuffer.wrap(m, 5, 4).getInt();
                        byte[] out = RelayLink.frame(RelayLink.DATA, 0, Room.tail(m, 9));
                        for (Conn member : room.members.values()) {
                            if (member.stream != stream) member.sendScreen(key, out);
                        }
                        break;
                    }
                    case RelayLink.CLOSE: {
                        Conn member = room.members.remove(stream);
                        if (member != null) member.close();
                        break;
                    }
                    default:
                        break;
                }
            }
        } finally {
            rooms.remove(roomId, room);
            byte[] bye = RelayLink.frame(RelayLink.ERROR, 0,
                    "The host ended the meeting.".getBytes(StandardCharsets.UTF_8));
            for (Conn member : room.members.values()) {
                member.send(bye);
                closeLater(member);
            }
            room.members.clear();
        }
    }

    private void runMember(Conn c, String roomId) throws IOException {
        RelayRoom room = rooms.get(roomId);
        if (room == null || !room.host.open) {
            refuse(c, "No meeting is running with this code. Check the code, and ask the host to start "
                    + "the meeting with internet joining turned on.");
            return;
        }
        if (room.members.size() >= MAX_MEMBERS_PER_ROOM) {
            refuse(c, "This meeting is full.");
            return;
        }
        int stream = room.nextStream.getAndIncrement();
        c.stream = stream;
        c.room = room;
        room.members.put(stream, c);
        c.send(RelayLink.frame(RelayLink.READY, stream, new byte[0]));
        room.host.send(RelayLink.frame(RelayLink.OPEN, stream, new byte[0]));
        try {
            while (c.open && room.host.open) {
                byte[] m = c.ws.read();
                if (m.length >= 5 && m[0] == RelayLink.DATA) {
                    room.host.send(RelayLink.frame(RelayLink.DATA, stream, Room.tail(m, 5)));
                }
            }
        } finally {
            if (room.members.remove(stream) != null) {
                room.host.send(RelayLink.frame(RelayLink.CLOSE, stream, new byte[0]));
            }
        }
    }

    /** Tells the device why, and gives the writer a moment to deliver it before closing. */
    private void refuse(Conn c, String reason) {
        c.send(RelayLink.frame(RelayLink.ERROR, 0, reason.getBytes(StandardCharsets.UTF_8)));
        try {
            Thread.sleep(1000);
        } catch (InterruptedException ignored) {
            // Close now.
        }
    }

    /** Close after the writer had a moment to send the last message. */
    private static void closeLater(Conn c) {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(1500);
            } catch (InterruptedException ignored) {
                // Close now.
            }
            c.close();
        }, "relay-close");
        t.setDaemon(true);
        t.start();
    }

    /**
     * The page an invite link opens. The meeting code is after "#" in the link, which the browser
     * never sends to this server; only the page's own script in the person's browser reads it.
     */
    static final String JOIN_PAGE = "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">"
            + "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">"
            + "<title>Join a Trustlink meeting</title><style>"
            + "body{margin:0;font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:#14112E;color:#F7F6FB;"
            + "display:flex;min-height:100vh;align-items:center;justify-content:center}"
            + ".card{background:#F7F6FB;color:#14112E;border-radius:24px;padding:32px 28px;max-width:420px;width:88%;text-align:center}"
            + ".logo{width:72px;height:72px}h1{font-size:26px;margin:14px 0 6px}p{color:#4B4766;line-height:1.5;margin:8px 0}"
            + ".code{font-size:30px;font-weight:800;letter-spacing:3px;color:#5B3DF5;background:#ECEAF6;border-radius:14px;padding:14px;margin:18px 0}"
            + "a.btn,button{display:block;width:100%;box-sizing:border-box;border:0;border-radius:14px;padding:15px;font-size:17px;"
            + "font-weight:700;margin:10px 0;text-decoration:none;cursor:pointer}"
            + ".primary{background:#5B3DF5;color:#F7F6FB}.soft{background:#ECEAF6;color:#5B3DF5}"
            + ".small{font-size:13px;color:#4B4766;margin-top:18px}</style></head><body><div class=\"card\">"
            + "<svg class=\"logo\" viewBox=\"0 0 200 200\" aria-label=\"Trustlink\"><rect width=\"200\" height=\"200\" rx=\"48\" fill=\"#5B3DF5\"/>"
            + "<path d=\"M100,28 L154,46 L154,96 C154,132 131,158 100,174 C69,158 46,132 46,96 L46,46 Z\" fill=\"#F7F6FB\"/>"
            + "<circle cx=\"86\" cy=\"104\" r=\"20\" fill=\"none\" stroke=\"#5B3DF5\" stroke-width=\"9\"/>"
            + "<circle cx=\"114\" cy=\"104\" r=\"20\" fill=\"none\" stroke=\"#13C2B3\" stroke-width=\"9\"/></svg>"
            + "<h1>Join the meeting</h1><p>You have been invited to a Trustlink meeting.</p>"
            + "<div class=\"code\" id=\"code\">\u2014</div>"
            + "<a class=\"btn primary\" id=\"open\" href=\"#\">Open in Trustlink app</a>"
            + "<button class=\"soft\" id=\"copy\">Copy meeting code</button>"
            + "<p class=\"small\">On a computer: open Trustlink, click <b>Join</b> and paste this link or the code.<br>"
            + "No app yet? Ask the person who invited you for the Trustlink app.</p>"
            + "<p class=\"small\">Private: the code never leaves your device. Screens, cameras and voices are "
            + "encrypted with it.</p></div><script>"
            + "var c=(location.hash||'').replace('#','').toUpperCase().replace(/[^A-Z0-9-]/g,'');"
            + "var host=location.host;document.getElementById('code').textContent=c||'No code in this link';"
            + "var deep='trustlink://join?code='+encodeURIComponent(c)+'&server='+encodeURIComponent(host);"
            + "var a=document.getElementById('open');"
            + "if(/Android/i.test(navigator.userAgent)){a.href='intent://join?code='+encodeURIComponent(c)+'&server='"
            + "+encodeURIComponent(host)+'#Intent;scheme=trustlink;package=app.kinet.test;end';}else{a.href=deep;}"
            + "document.getElementById('copy').onclick=function(){if(navigator.clipboard){navigator.clipboard.writeText(c);}"
            + "this.textContent='Code copied';};</script></body></html>";

    private static void htmlResponse(Socket s, String body) {
        try {
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            OutputStream out = s.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: " + b.length
                    + "\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            out.write(b);
            out.flush();
        } catch (IOException ignored) {
            // Ignore.
        } finally {
            closeQuietly(s);
        }
    }

    private static void plainResponse(Socket s, String body) {
        try {
            byte[] b = body.getBytes(StandardCharsets.UTF_8);
            OutputStream out = s.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: "
                    + b.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            out.write(b);
            out.flush();
        } catch (IOException ignored) {
            // Ignore.
        } finally {
            closeQuietly(s);
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // Already closed.
        }
    }
}
