package app.kinet.test;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;

import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * A small, dependency-free WebSocket (RFC 6455) used to reach the Trustlink internet server.
 * Works the same on Android, Windows and the server. Binary messages only.
 */
final class WebSocket implements Closeable {

    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    static final int MAX_MESSAGE = 8 * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private final boolean isClient;
    private final Object writeLock = new Object();
    private volatile boolean closed;

    private WebSocket(Socket socket, InputStream in, OutputStream out, boolean isClient) {
        this.socket = socket;
        this.in = new DataInputStream(in);
        this.out = out;
        this.isClient = isClient;
    }

    // ------------------------------------------------------------------ client

    /** Turns "trustlink-relay.onrender.com" or "https://…" into a full ws/wss address ending in /ws. */
    static String normalizeUrl(String server) {
        String s = server == null ? "" : server.trim();
        if (s.isEmpty()) return "";
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://")) s = "wss://" + s.substring(8);
        else if (lower.startsWith("http://")) s = "ws://" + s.substring(7);
        else if (!lower.startsWith("ws://") && !lower.startsWith("wss://")) s = "wss://" + s;
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        URI u = URI.create(s);
        String path = u.getRawPath();
        if (path == null || path.isEmpty()) s = s + "/ws";
        return s;
    }

    /**
     * Connects to a WebSocket server. The wait is long because a sleeping free server
     * can take up to a minute to wake up.
     */
    static WebSocket connect(String server, int timeoutMs) throws IOException {
        URI u = URI.create(normalizeUrl(server));
        boolean secure = "wss".equalsIgnoreCase(u.getScheme());
        String host = u.getHost();
        if (host == null) throw new IOException("Server address is not valid.");
        int port = u.getPort() > 0 ? u.getPort() : (secure ? 443 : 80);
        String path = u.getRawPath() == null || u.getRawPath().isEmpty() ? "/ws" : u.getRawPath();

        Socket plain = new Socket();
        plain.connect(new InetSocketAddress(host, port), Math.min(timeoutMs, 30000));
        Socket s = plain;
        if (secure) {
            SSLSocket ssl = (SSLSocket) ((SSLSocketFactory) SSLSocketFactory.getDefault())
                    .createSocket(plain, host, port, true);
            SSLParameters p = ssl.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS"); // check the certificate matches the server name
            ssl.setSSLParameters(p);
            ssl.setSoTimeout(timeoutMs);
            ssl.startHandshake();
            s = ssl;
        }
        s.setSoTimeout(timeoutMs);
        s.setTcpNoDelay(true);
        InputStream rawIn = new BufferedInputStream(s.getInputStream(), 64 * 1024);
        OutputStream rawOut = new BufferedOutputStream(s.getOutputStream(), 64 * 1024);

        byte[] keyBytes = new byte[16];
        RANDOM.nextBytes(keyBytes);
        String key = Base64.getEncoder().encodeToString(keyBytes);
        String hostHeader = (u.getPort() > 0) ? host + ":" + port : host;
        String request = "GET " + path + " HTTP/1.1\r\n"
                + "Host: " + hostHeader + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n"
                + "User-Agent: Trustlink\r\n\r\n";
        rawOut.write(request.getBytes(StandardCharsets.US_ASCII));
        rawOut.flush();

        String head = readHttpHead(rawIn);
        String status = head.split("\r\n", 2)[0];
        if (!status.contains(" 101")) {
            s.close();
            throw new IOException("The internet server did not accept the connection (" + status.trim() + ").");
        }
        String accept = header(head, "Sec-WebSocket-Accept");
        if (accept == null || !accept.equals(acceptFor(key))) {
            s.close();
            throw new IOException("The internet server gave an unexpected answer.");
        }
        s.setSoTimeout(0);
        return new WebSocket(s, rawIn, rawOut, true);
    }

    // ------------------------------------------------------------------ server

    /** Reads the HTTP request head (up to the blank line). */
    static String readHttpHead(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream(512);
        int state = 0;
        while (state < 4) {
            int b = in.read();
            if (b < 0) throw new EOFException("Connection closed");
            head.write(b);
            if (head.size() > 16 * 1024) throw new IOException("Request too large");
            if ((state == 0 || state == 2) && b == '\r') state++;
            else if ((state == 1 || state == 3) && b == '\n') state++;
            else state = (b == '\r') ? 1 : 0;
        }
        return head.toString("ISO-8859-1");
    }

    static String header(String head, String name) {
        for (String line : head.split("\r\n")) {
            int c = line.indexOf(':');
            if (c > 0 && line.substring(0, c).trim().equalsIgnoreCase(name)) {
                return line.substring(c + 1).trim();
            }
        }
        return null;
    }

    static String acceptFor(String key) {
        try {
            MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
            byte[] d = sha1.digest((key + GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(d);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Completes the server side of the upgrade after the request head was read. */
    static WebSocket accept(Socket s, InputStream bufferedIn, String head) throws IOException {
        String key = header(head, "Sec-WebSocket-Key");
        if (key == null) throw new IOException("Not a WebSocket request");
        OutputStream rawOut = new BufferedOutputStream(s.getOutputStream(), 64 * 1024);
        String response = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + acceptFor(key) + "\r\n\r\n";
        rawOut.write(response.getBytes(StandardCharsets.US_ASCII));
        rawOut.flush();
        s.setSoTimeout(0);
        return new WebSocket(s, bufferedIn, rawOut, false);
    }

    // ------------------------------------------------------------------ messages

    /** Next complete binary (or text) message. Answers pings by itself. */
    byte[] read() throws IOException {
        ByteArrayOutputStream message = null;
        while (true) {
            int b0 = in.read();
            if (b0 < 0) throw new EOFException("Connection closed");
            int b1 = in.readUnsignedByte();
            boolean fin = (b0 & 0x80) != 0;
            int op = b0 & 0x0F;
            boolean masked = (b1 & 0x80) != 0;
            long len = b1 & 0x7F;
            if (len == 126) len = in.readUnsignedShort();
            else if (len == 127) len = in.readLong();
            if (len < 0 || len > MAX_MESSAGE) throw new IOException("Message too large");
            byte[] mask = null;
            if (masked) {
                mask = new byte[4];
                in.readFully(mask);
            }
            byte[] payload = new byte[(int) len];
            in.readFully(payload);
            if (mask != null) {
                for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i & 3];
            }
            switch (op) {
                case 0x8: // close
                    try {
                        sendFrame(0x8, new byte[0]);
                    } catch (IOException ignored) {
                        // Other side already gone.
                    }
                    closeQuietly();
                    throw new EOFException("Connection closed");
                case 0x9: // ping
                    sendFrame(0xA, payload);
                    continue;
                case 0xA: // pong
                    continue;
                case 0x1:
                case 0x2:
                    if (fin) return payload;
                    message = new ByteArrayOutputStream(payload.length * 2);
                    message.write(payload);
                    continue;
                case 0x0:
                    if (message == null) throw new IOException("Unexpected continuation");
                    message.write(payload);
                    if (message.size() > MAX_MESSAGE) throw new IOException("Message too large");
                    if (fin) return message.toByteArray();
                    continue;
                default:
                    throw new IOException("Unknown message kind");
            }
        }
    }

    void send(byte[] data) throws IOException {
        sendFrame(0x2, data);
    }

    void ping() throws IOException {
        sendFrame(0x9, new byte[0]);
    }

    private void sendFrame(int op, byte[] data) throws IOException {
        if (closed) throw new EOFException("Connection closed");
        int len = data.length;
        synchronized (writeLock) {
            out.write(0x80 | op);
            int maskBit = isClient ? 0x80 : 0;
            if (len < 126) {
                out.write(maskBit | len);
            } else if (len <= 0xFFFF) {
                out.write(maskBit | 126);
                out.write(len >>> 8);
                out.write(len);
            } else {
                out.write(maskBit | 127);
                for (int i = 7; i >= 0; i--) out.write((int) ((long) len >>> (8 * i)));
            }
            if (isClient) {
                byte[] mask = new byte[4];
                RANDOM.nextBytes(mask);
                out.write(mask);
                byte[] masked = new byte[len];
                for (int i = 0; i < len; i++) masked[i] = (byte) (data[i] ^ mask[i & 3]);
                out.write(masked);
            } else {
                out.write(data);
            }
            out.flush();
        }
    }

    boolean isClosed() {
        return closed;
    }

    private void closeQuietly() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
            // Already closed.
        }
    }

    @Override
    public void close() {
        if (closed) return;
        try {
            sendFrame(0x8, new byte[]{0x03, (byte) 0xE8});
        } catch (IOException ignored) {
            // Already gone.
        }
        closeQuietly();
    }
}
