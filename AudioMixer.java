package app.kinet.test;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * Mixes the voices of everyone talking into one 20 ms sound packet for the speaker.
 * Each voice gets a small buffer (60–200 ms) to smooth out Wi-Fi hiccups.
 */
final class AudioMixer {

    private static final int START_AFTER = 3;  // packets buffered before a voice starts playing
    private static final int MAX_BUFFER = 10;  // ~200 ms; older sound is dropped to stay in sync

    private static final class Voice {
        final ArrayDeque<short[]> packets = new ArrayDeque<>();
        boolean playing;
        long lastHeard;
    }

    private final Map<Integer, Voice> voices = new HashMap<>();

    synchronized void add(int fromId, byte[] pcm) {
        Voice v = voices.get(fromId);
        if (v == null) {
            v = new Voice();
            voices.put(fromId, v);
        }
        int samples = pcm.length / 2;
        for (int start = 0; start < samples; start += Room.FRAME_SAMPLES) {
            short[] frame = new short[Room.FRAME_SAMPLES];
            for (int i = 0; i < Room.FRAME_SAMPLES && start + i < samples; i++) {
                int b = (start + i) * 2;
                frame[i] = (short) ((pcm[b] & 0xFF) | (pcm[b + 1] << 8));
            }
            v.packets.addLast(frame);
        }
        while (v.packets.size() > MAX_BUFFER) v.packets.pollFirst();
        v.lastHeard = System.currentTimeMillis();
    }

    /** True if this person made sound in the last half second (for the "speaking" glow). */
    synchronized boolean isSpeaking(int id) {
        Voice v = voices.get(id);
        return v != null && System.currentTimeMillis() - v.lastHeard < 500;
    }

    synchronized void forget(int id) {
        voices.remove(id);
    }

    /** Next 20 ms of mixed sound as 16-bit little-endian bytes, or silence. */
    synchronized byte[] mix() {
        int[] sum = new int[Room.FRAME_SAMPLES];
        Iterator<Map.Entry<Integer, Voice>> it = voices.entrySet().iterator();
        while (it.hasNext()) {
            Voice v = it.next().getValue();
            if (!v.playing && v.packets.size() >= START_AFTER) v.playing = true;
            if (!v.playing) continue;
            short[] frame = v.packets.pollFirst();
            if (frame == null) {
                v.playing = false; // wait to refill
                continue;
            }
            for (int i = 0; i < frame.length; i++) sum[i] += frame[i];
        }
        byte[] out = new byte[Room.FRAME_BYTES];
        for (int i = 0; i < Room.FRAME_SAMPLES; i++) {
            int s = Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, sum[i]));
            out[i * 2] = (byte) s;
            out[i * 2 + 1] = (byte) (s >> 8);
        }
        return out;
    }
}
