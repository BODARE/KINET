package app.kinet.test;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The phone's place in a Kinet meeting. Lives as long as the meeting, even if the
 * meeting screen is closed, so screen sharing and voice keep working in the background.
 */
final class MeetingSession implements RoomClient.Listener {

    /** What the meeting screen wants to hear about. Called on background threads. */
    interface Ui {
        void refresh();

        void onScreen(int personId);

        void toast(String text);

        void closed(String reason);
    }

    static volatile MeetingSession current;

    private static final int SILENCE = 300;
    private static final long KEEP_SENDING_MS = 400;

    final Context app;
    final String myName;
    final String code;
    final boolean isHost;
    private final RoomHub hub;
    private final RoomClient client;
    final AudioMixer mixer = new AudioMixer();

    volatile int myId = -1;
    volatile List<Room.Person> people = new ArrayList<>();
    final Map<Integer, Bitmap> screens = new ConcurrentHashMap<>();
    final Map<Integer, Bitmap> cameras = new ConcurrentHashMap<>();
    /** For a host: whether people on other networks can join ("" when not asked for). */
    volatile String internetStatus = "";
    final boolean viaInternet;
    final Set<Integer> controlling = ConcurrentHashMap.newKeySet();
    volatile boolean micOn;
    volatile boolean sharing;
    volatile boolean cameraOn;
    volatile Ui ui;

    private volatile boolean speakerOn;
    private AudioTrack track;
    private AudioRecord recorder;

    /** Hosts a meeting. With a server address, people on any network can also join with the code. */
    static MeetingSession host(Context c, String name, String server) throws IOException {
        String code = SecureChannel.newCode();
        RoomHub hub = new RoomHub(code);
        hub.start(Room.PORT);
        MeetingSession s = new MeetingSession(c, name, "127.0.0.1", null, code, hub);
        if (server != null && !server.trim().isEmpty()) s.openToInternet(server.trim());
        return s;
    }

    /** Joins a meeting: with a host address on the same Wi-Fi, or with no address through the internet server. */
    static MeetingSession join(Context c, String name, String host, String code, String server) {
        boolean internet = host == null || host.trim().isEmpty();
        return new MeetingSession(c, name, internet ? null : host.trim(), internet ? server : null, code, null);
    }

    private MeetingSession(Context c, String name, String host, String server, String code, RoomHub hub) {
        this.app = c.getApplicationContext();
        this.myName = Room.cleanName(name);
        this.code = code;
        this.hub = hub;
        this.isHost = hub != null;
        this.viaInternet = host == null;
        this.client = new RoomClient(this);
        current = this;
        startSpeaker();
        if (host == null) {
            client.connectViaInternet(server, code, myName, Room.KIND_ANDROID);
        } else {
            client.connect(host, Room.PORT, code, myName, Room.KIND_ANDROID);
        }
    }

    private void openToInternet(String server) {
        internetStatus = "Connecting to the Trustlink server… (up to a minute the first time)";
        Thread t = new Thread(() -> {
            try {
                hub.openToInternet(server, reason -> {
                    internetStatus = "Not connected to the Trustlink server: " + reason;
                    Ui u = ui;
                    if (u != null) u.refresh();
                });
                internetStatus = "Ready: anyone with the link or code can join";
            } catch (Exception e) {
                internetStatus = "Could not reach the Trustlink server. Check mobile data or Wi-Fi. " + e.getMessage();
            }
            Ui u = ui;
            if (u != null) u.refresh();
        }, "trustlink-open-internet");
        t.setDaemon(true);
        t.start();
    }

    Room.Person person(int id) {
        for (Room.Person p : people) {
            if (p.id == id) return p;
        }
        return null;
    }

    // ------------------------------------------------------------------ voice

    private void startSpeaker() {
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            am.setMode(AudioManager.MODE_IN_COMMUNICATION);
            am.setSpeakerphoneOn(true);
            int min = AudioTrack.getMinBufferSize(Room.SAMPLE_RATE,
                    AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioTrack t = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build())
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(Room.SAMPLE_RATE)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build())
                    .setBufferSizeInBytes(Math.max(min, Room.FRAME_BYTES * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
            t.play();
            track = t;
            speakerOn = true;
            Thread th = new Thread(() -> {
                while (speakerOn) {
                    byte[] out = mixer.mix();
                    t.write(out, 0, out.length); // waits ~20 ms, keeping time
                }
            }, "kinet-speaker");
            th.setDaemon(true);
            th.start();
        } catch (Exception ignored) {
            // No speaker available: meeting still works without sound.
        }
    }

    /** Needs the microphone permission already granted. Returns false if the mic could not start. */
    boolean setMic(boolean on) {
        if (!on) {
            micOn = false;
            AudioRecord r = recorder;
            recorder = null;
            if (r != null) {
                try {
                    r.stop();
                } catch (Exception ignored) {
                    // Already stopped.
                }
                r.release();
            }
            client.sendState(sharing, false, cameraOn);
            return true;
        }
        if (micOn) return true;
        try {
            int min = AudioRecord.getMinBufferSize(Room.SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord r = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                    Room.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                    Math.max(min, Room.FRAME_BYTES * 4));
            if (r.getState() != AudioRecord.STATE_INITIALIZED) {
                r.release();
                return false;
            }
            r.startRecording();
            recorder = r;
            micOn = true;
            Thread th = new Thread(() -> {
                byte[] buf = new byte[Room.FRAME_BYTES];
                long lastLoud = 0;
                while (micOn) {
                    int n = r.read(buf, 0, buf.length);
                    if (n <= 0) continue;
                    long now = System.currentTimeMillis();
                    if (Room.loudness(buf, n) >= SILENCE) lastLoud = now;
                    if (now - lastLoud <= KEEP_SENDING_MS) {
                        byte[] packet = new byte[n];
                        System.arraycopy(buf, 0, packet, 0, n);
                        client.sendAudio(packet);
                    }
                }
            }, "kinet-mic");
            th.setDaemon(true);
            th.start();
            client.sendState(sharing, true, cameraOn);
            return true;
        } catch (Exception e) {
            micOn = false;
            return false;
        }
    }

    // ------------------------------------------------------------------ screen + control

    void setSharing(boolean on) {
        sharing = on;
        if (!on) screens.remove(myId);
        client.sendState(on, micOn, cameraOn);
        Ui u = ui;
        if (u != null) u.refresh();
    }

    void setCameraOn(boolean on) {
        cameraOn = on;
        if (!on) cameras.remove(myId);
        client.sendState(sharing, micOn, on);
        Ui u = ui;
        if (u != null) u.refresh();
    }

    void sendCameraPicture(byte[] jpeg, Bitmap preview) {
        if (preview != null) cameras.put(myId, preview);
        client.sendCamera(jpeg);
        Ui u = ui;
        if (u != null) u.onScreen(myId);
    }

    void sendFrame(byte[] jpeg, Bitmap preview) {
        if (preview != null) screens.put(myId, preview);
        client.sendScreen(jpeg);
        Ui u = ui;
        if (u != null) u.onScreen(myId);
    }

    void requestControl(int targetId) {
        client.requestControl(targetId);
    }

    void stopControl(int targetId) {
        controlling.remove(targetId);
        client.endControl(targetId);
        Ui u = ui;
        if (u != null) u.refresh();
    }

    /** A tap on a computer I am allowed to control becomes a left click there. */
    void tap(int targetId, float x, float y) {
        if (controlling.contains(targetId)) {
            client.sendInput(targetId, new Room.Input(Room.IN_CLICK, x, y, 1));
        }
    }

    void leave() {
        client.leave();
        shutDown();
    }

    private void shutDown() {
        setMicQuietly();
        speakerOn = false;
        AudioTrack t = track;
        track = null;
        if (t != null) {
            try {
                t.stop();
            } catch (Exception ignored) {
                // Already stopped.
            }
            t.release();
        }
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            am.setSpeakerphoneOn(false);
            am.setMode(AudioManager.MODE_NORMAL);
        } catch (Exception ignored) {
            // Ignore.
        }
        if (hub != null) hub.stop();
        if (current == this) current = null;
        MeetingService.stopAll(app);
    }

    private void setMicQuietly() {
        micOn = false;
        AudioRecord r = recorder;
        recorder = null;
        if (r != null) {
            try {
                r.stop();
            } catch (Exception ignored) {
                // Already stopped.
            }
            r.release();
        }
    }

    // ------------------------------------------------------------------ room events

    @Override
    public void onJoined(int id) {
        myId = id;
        client.sendState(sharing, micOn, cameraOn);
        Ui u = ui;
        if (u != null) {
            u.toast(isHost ? "Meeting started. Share the address and code with others." : "You joined the meeting.");
            u.refresh();
        }
    }

    @Override
    public void onRoster(List<Room.Person> list) {
        people = list;
        for (Integer id : screens.keySet()) {
            Room.Person p = person(id);
            if (p == null || (!p.sharing && id != myId)) screens.remove(id);
        }
        for (Integer id : cameras.keySet()) {
            Room.Person p = person(id);
            if (p == null || (!p.cameraOn && id != myId)) cameras.remove(id);
        }
        for (Integer id : controlling) {
            Room.Person p = person(id);
            if (p == null || !p.canBeControlled()) controlling.remove(id);
        }
        Ui u = ui;
        if (u != null) u.refresh();
    }

    @Override
    public void onScreen(int fromId, byte[] jpeg) {
        Bitmap b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (b == null) return;
        screens.put(fromId, b);
        Ui u = ui;
        if (u != null) u.onScreen(fromId);
    }

    @Override
    public void onCamera(int fromId, byte[] jpeg) {
        Bitmap b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (b == null) return;
        cameras.put(fromId, b);
        Ui u = ui;
        if (u != null) u.onScreen(fromId);
    }

    @Override
    public void onAudio(int fromId, byte[] pcm) {
        mixer.add(fromId, pcm);
    }

    @Override
    public void onControlRequest(int fromId) {
        // Phones cannot be remote-controlled in this version.
        client.replyControl(fromId, false);
    }

    @Override
    public void onControlReply(int targetId, boolean allowed) {
        Room.Person p = person(targetId);
        String who = p != null ? p.name : "The computer";
        if (allowed) controlling.add(targetId);
        Ui u = ui;
        if (u != null) {
            u.toast(allowed ? "You can now control " + who + ". Tap on its screen to click."
                    : who + " did not allow control.");
            u.refresh();
        }
    }

    @Override
    public void onInput(int fromId, Room.Input input) {
        // Not supported on phones.
    }

    @Override
    public void onControlEnded(int otherId) {
        if (controlling.remove(otherId)) {
            Ui u = ui;
            if (u != null) {
                u.toast("Remote control ended.");
                u.refresh();
            }
        }
    }

    @Override
    public void onClosed(String reason) {
        shutDown();
        Ui u = ui;
        if (u != null) u.closed(reason);
    }
}
