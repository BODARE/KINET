package app.kinet.test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Kinet Meetings: the shared "language" spoken by the Android and Windows apps.
 *
 * One device hosts a room (the hub). Everyone else connects to it. Every message is
 * locked with the room code (see {@link SecureChannel}), so only room members can
 * read screens, voices or control commands.
 */
final class Room {

    private Room() {
    }

    static final int PORT = 47810;
    static final int MAX_PEOPLE = 50;

    // Message types (v0.2 one-to-one sharing uses 1–3; meetings use 10+).
    static final byte JOIN = 10;            // client -> hub: "name \t kind"
    static final byte WELCOME = 11;         // hub -> client: int yourId
    static final byte ROSTER = 12;          // hub -> all: everyone in the room
    static final byte SCREEN = 13;          // client -> hub: jpeg | hub -> client: int from + jpeg
    static final byte AUDIO = 14;           // client -> hub: pcm  | hub -> client: int from + pcm
    static final byte CONTROL_REQUEST = 15; // client -> hub: int target | hub -> target: int requester
    static final byte CONTROL_REPLY = 16;   // target -> hub: int requester + ok | hub -> requester: int target + ok
    static final byte INPUT = 17;           // controller -> hub: int target + event | hub -> target: int from + event
    static final byte CONTROL_END = 18;     // either side -> hub: int other | hub -> other: int who
    static final byte STATE = 19;           // client -> hub: sharing + micOn
    static final byte NOTICE = 20;          // hub -> client: short text (e.g. room full)
    static final byte CAMERA = 21;          // client -> hub: jpeg | hub -> client: int from + jpeg

    /** Screen and camera pictures share one "newest only" slot per person; this separates them. */
    static final int CAMERA_KEY = 0x40000000;

    static final String KIND_ANDROID = "android";
    static final String KIND_WINDOWS = "windows";

    // Voice: 16 kHz, 16-bit, mono, 20 ms packets.
    static final int SAMPLE_RATE = 16000;
    static final int FRAME_SAMPLES = 320;
    static final int FRAME_BYTES = FRAME_SAMPLES * 2;

    // Remote-control actions.
    static final byte IN_MOVE = 1;
    static final byte IN_DOWN = 2;
    static final byte IN_UP = 3;
    static final byte IN_KEY_DOWN = 4;
    static final byte IN_KEY_UP = 5;
    static final byte IN_WHEEL = 6;
    static final byte IN_CLICK = 7;

    /** One person in the room. */
    static final class Person {
        final int id;
        final String name;
        final String kind;
        final boolean sharing;
        final boolean micOn;
        final boolean cameraOn;

        Person(int id, String name, String kind, boolean sharing, boolean micOn, boolean cameraOn) {
            this.id = id;
            this.name = name;
            this.kind = kind;
            this.sharing = sharing;
            this.micOn = micOn;
            this.cameraOn = cameraOn;
        }

        boolean canBeControlled() {
            return KIND_WINDOWS.equals(kind) && sharing;
        }
    }

    /** A remote mouse/keyboard action. x and y are 0..1 across the shared screen. */
    static final class Input {
        final byte action;
        final float x;
        final float y;
        final int code;

        Input(byte action, float x, float y, int code) {
            this.action = action;
            this.x = x;
            this.y = y;
            this.code = code;
        }
    }

    // ------------------------------------------------------------------ encoding helpers

    static byte[] intBytes(int v) {
        return ByteBuffer.allocate(4).putInt(v).array();
    }

    static byte[] intAndFlag(int v, boolean flag) {
        return ByteBuffer.allocate(5).putInt(v).put((byte) (flag ? 1 : 0)).array();
    }

    static int readInt(byte[] body) {
        return ByteBuffer.wrap(body, 0, 4).getInt();
    }

    static boolean readFlag(byte[] body, int offset) {
        return body.length > offset && body[offset] != 0;
    }

    /** Puts a 4-byte person id in front of a payload. */
    static byte[] withId(int id, byte[] payload) {
        return withId(id, payload, 0, payload.length);
    }

    static byte[] withId(int id, byte[] payload, int offset, int length) {
        ByteBuffer b = ByteBuffer.allocate(4 + length);
        b.putInt(id);
        b.put(payload, offset, length);
        return b.array();
    }

    static byte[] tail(byte[] body, int from) {
        byte[] out = new byte[Math.max(0, body.length - from)];
        System.arraycopy(body, from, out, 0, out.length);
        return out;
    }

    static byte[] encodeInput(int targetOrSource, Input in) {
        return ByteBuffer.allocate(17)
                .putInt(targetOrSource)
                .put(in.action)
                .putFloat(in.x)
                .putFloat(in.y)
                .putInt(in.code)
                .array();
    }

    /** Reads an input event that comes after the 4-byte id. */
    static Input decodeInput(byte[] body) {
        if (body.length < 17) return null;
        ByteBuffer b = ByteBuffer.wrap(body);
        b.getInt();
        byte action = b.get();
        float x = b.getFloat();
        float y = b.getFloat();
        int code = b.getInt();
        if (Float.isNaN(x) || Float.isNaN(y)) return null;
        return new Input(action, clamp01(x), clamp01(y), code);
    }

    static float clamp01(float v) {
        return Math.max(0f, Math.min(1f, v));
    }

    static byte[] encodeRoster(List<Person> people) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(people.size());
        for (Person p : people) {
            out.writeInt(p.id);
            out.writeUTF(p.name);
            out.writeUTF(p.kind);
            out.writeBoolean(p.sharing);
            out.writeBoolean(p.micOn);
            out.writeBoolean(p.cameraOn);
        }
        out.flush();
        return bytes.toByteArray();
    }

    static List<Person> decodeRoster(byte[] body) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(body));
        int n = in.readInt();
        if (n < 0 || n > 1000) throw new IOException("Bad roster");
        List<Person> people = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            int id = in.readInt();
            String name = in.readUTF();
            String kind = in.readUTF();
            boolean sharing = in.readBoolean();
            boolean mic = in.readBoolean();
            boolean camera = in.readBoolean();
            people.add(new Person(id, name, kind, sharing, mic, camera));
        }
        return people;
    }

    /** Keeps names short and printable. */
    static String cleanName(String name) {
        if (name == null) return "Guest";
        String s = name.replaceAll("[\\t\\r\\n]", " ").trim();
        if (s.isEmpty()) s = "Guest";
        if (s.length() > 30) s = s.substring(0, 30);
        return s;
    }

    /** Loudness of a 16-bit little-endian PCM packet (0..32767). */
    static int loudness(byte[] pcm, int length) {
        long sum = 0;
        int samples = length / 2;
        if (samples == 0) return 0;
        for (int i = 0; i + 1 < length; i += 2) {
            int s = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            sum += (long) s * s;
        }
        return (int) Math.sqrt(sum / (double) samples);
    }
}
