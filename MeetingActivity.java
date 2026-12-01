package app.kinet.test;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Kinet Meetings on the phone: host or join a room, see everyone's screens in a grid,
 * talk, share this phone's screen, and tap-to-click on computers that allowed control.
 */
public class MeetingActivity extends Activity implements MeetingSession.Ui {

    private static final int REQUEST_CAPTURE = 51;
    private static final int REQUEST_MIC = 52;
    private static final int REQUEST_CAMERA = 54;

    private LinearLayout root;
    private final Map<Integer, ImageView> tileImages = new HashMap<>();
    private final Map<Integer, View> tileOverlays = new HashMap<>();
    private final Map<Integer, ImageView> tileCameras = new HashMap<>();
    private ImageView focusCamera;
    private Button cameraButton;
    private View focusOverlay;
    private ImageView focusImage;
    private TextView focusTitle;
    private Button focusControl;
    private TextView countView;
    private Button micButton;
    private Button shareButton;
    private int focusId = -1;
    private String shownPeopleKey = "";

    /** Code and server from a tapped invite link, waiting to be joined. */
    private String pendingCode;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Screens of other people are private: block screenshots of this page.
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        setContentView(root);
        readInviteLink(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        readInviteLink(intent);
        if (MeetingSession.current == null) showSetup();
    }

    /** A tapped invite link (trustlink://join?code=…&server=…) fills in the code and the server. */
    private void readInviteLink(Intent intent) {
        if (intent == null || intent.getData() == null) return;
        String link = intent.getData().toString();
        String code = Room.findCode(link);
        String server = Room.findServer(link);
        if (server != null) saveServer(server);
        if (code != null) pendingCode = code;
    }

    @Override
    protected void onStart() {
        super.onStart();
        MeetingSession s = MeetingSession.current;
        if (s != null) {
            s.ui = this;
            showMeeting();
        } else {
            showSetup();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        MeetingSession s = MeetingSession.current;
        if (s != null && s.ui == this) s.ui = null;
    }

    @Override
    public void onBackPressed() {
        if (focusId >= 0) {
            focusId = -1;
            showMeeting();
            return;
        }
        super.onBackPressed(); // the meeting keeps running; reopen it from the home screen
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("trustlink", MODE_PRIVATE);
    }

    private String savedServer() {
        String s = prefs().getString("server", "");
        return s == null || s.trim().isEmpty() ? Room.DEFAULT_SERVER : s;
    }

    private void saveServer(String server) {
        SharedPreferences.Editor e = prefs().edit();
        e.putString("server", server == null ? "" : server.trim());
        e.apply();
    }

    private String savedName() {
        String n = prefs().getString("name", "");
        return n == null ? "" : n;
    }

    private void saveName(String name) {
        SharedPreferences.Editor e = prefs().edit();
        e.putString("name", name == null ? "" : name.trim());
        e.apply();
    }

    // ------------------------------------------------------------------ setup (not in a meeting)

    private void showSetup() {
        root.removeAllViews();
        root.setBackgroundColor(Ui.PAPER);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.PAPER);
        LinearLayout col = Ui.column(this);

        col.addView(Ui.text(this, "Trustlink Meetings", 28, Ui.INK, true));
        col.addView(Ui.text(this, "Works on mobile data or any Wi-Fi. No address needed: "
                + "just share the link or the code.", 15, Ui.MUTED, false), Ui.wide(this, 6));

        col.addView(Ui.text(this, "YOUR NAME", 13, Ui.VIOLET, true), Ui.wide(this, 22));
        EditText name = Ui.input(this, "Your name", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        name.setText(savedName());
        col.addView(name, Ui.wide(this, 4));

        Button create = Ui.button(this, "Create meeting", true);
        create.setOnClickListener(v -> {
            saveName(name.getText().toString());
            try {
                MeetingSession s = MeetingSession.host(this, name.getText().toString(), savedServer());
                s.ui = this;
                showMeeting();
                shareInvite(s); // offer to send the link right away
            } catch (IOException e) {
                Toast.makeText(this, "Could not start a meeting on this phone.", Toast.LENGTH_LONG).show();
            }
        });
        col.addView(create, Ui.wide(this, 18));

        col.addView(Ui.text(this, "JOIN A MEETING", 13, Ui.VIOLET, true), Ui.wide(this, 28));
        EditText code = Ui.input(this, "Paste the link or type the code",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (pendingCode != null) code.setText(pendingCode);
        col.addView(code, Ui.wide(this, 4));
        Button join = Ui.button(this, "Join meeting", false);
        join.setOnClickListener(v -> joinFrom(name.getText().toString(), code.getText().toString()));
        col.addView(join, Ui.wide(this, 12));

        TextView note = Ui.text(this, "Private by design: screens, cameras and voices are locked with the meeting "
                + "code. The Trustlink server only passes along locked data and never sees the code. "
                + "Nothing is recorded or saved.", 13, Ui.MUTED, false);
        note.setBackground(Ui.card(this));
        int p = Ui.dp(this, 14);
        note.setPadding(p, p, p, p);
        col.addView(note, Ui.wide(this, 28));

        Button settings = Ui.button(this, "Settings", false);
        settings.setOnClickListener(v -> showSettings());
        col.addView(settings, Ui.wide(this, 16));

        scroll.addView(col);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Opened from an invite link: join straight away if we already know the name.
        if (pendingCode != null && !savedName().isEmpty()) {
            String c = pendingCode;
            pendingCode = null;
            joinFrom(savedName(), c);
        }
    }

    private void joinFrom(String name, String text) {
        String c = Room.findCode(text);
        if (c == null) {
            Toast.makeText(this, "Paste the invite link or type the 10-character code.", Toast.LENGTH_LONG).show();
            return;
        }
        String linkServer = Room.findServer(text);
        if (linkServer != null) saveServer(linkServer);
        if (name.trim().isEmpty()) {
            pendingCode = c;
            Toast.makeText(this, "Type your name first.", Toast.LENGTH_LONG).show();
            showSetup();
            return;
        }
        saveName(name);
        pendingCode = null;
        Toast.makeText(this, "Joining… the first time can take up to a minute.", Toast.LENGTH_LONG).show();
        MeetingSession s = MeetingSession.join(this, name, null, c, savedServer());
        s.ui = this;
        showMeeting();
    }

    private void showSettings() {
        EditText server = Ui.input(this, Room.DEFAULT_SERVER,
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        server.setText(savedServer());
        new AlertDialog.Builder(this)
                .setTitle("Trustlink server")
                .setMessage("Only change this if you run your own Trustlink server.")
                .setView(server)
                .setPositiveButton("Save", (d, w) -> saveServer(server.getText().toString()))
                .setNegativeButton("Use default", (d, w) -> saveServer(""))
                .show();
    }

    /** Opens the phone's share menu (WhatsApp, SMS, email…) with the meeting link. */
    private void shareInvite(MeetingSession s) {
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType("text/plain");
        send.putExtra(Intent.EXTRA_TEXT, Room.inviteText(savedServer(), s.code));
        startActivity(Intent.createChooser(send, "Send the meeting link"));
    }

    // ------------------------------------------------------------------ in a meeting

    private void showMeeting() {
        MeetingSession s = MeetingSession.current;
        if (s == null) {
            showSetup();
            return;
        }
        if (focusId >= 0 && s.person(focusId) != null) {
            showFocus(focusId);
            return;
        }
        focusId = -1;
        focusImage = null;
        focusOverlay = null;
        root.removeAllViews();
        root.setBackgroundColor(Ui.INK);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        int pad = Ui.dp(this, 12);

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(pad, pad, pad, pad / 2);
        TextView title = Ui.text(this, "Trustlink meeting", 20, Ui.PAPER, true);
        header.addView(title);
        countView = Ui.text(this, "", 13, 0xFFC9C5E8, false);
        header.addView(countView);
        if (s.isHost) {
            TextView info = Ui.text(this, "Code: " + s.code + "\n" + Room.inviteLink(savedServer(), s.code)
                    + (s.internetStatus.isEmpty() ? "" : "\n" + s.internetStatus), 14, Ui.TEAL, true);
            info.setTextIsSelectable(true);
            header.addView(info, Ui.wide(this, 6));
            Button share = Ui.button(this, "Share meeting link", true);
            share.setOnClickListener(v -> shareInvite(s));
            header.addView(share, Ui.wide(this, 8));
        }
        root.addView(header);

        // Grid of everyone (the dashboard)
        ScrollView scroll = new ScrollView(this);
        LinearLayout gridCol = new LinearLayout(this);
        gridCol.setOrientation(LinearLayout.VERTICAL);
        gridCol.setPadding(pad, 0, pad, 0);
        tileImages.clear();
        tileOverlays.clear();
        tileCameras.clear();
        List<Room.Person> people = s.people;
        LinearLayout row = null;
        for (int i = 0; i < people.size(); i++) {
            if (i % 2 == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 190));
                rlp.topMargin = Ui.dp(this, 8);
                gridCol.addView(row, rlp);
            }
            Room.Person p = people.get(i);
            FrameLayout tile = tile(s, p, false);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i % 2 == 0) tlp.rightMargin = Ui.dp(this, 4);
            else tlp.leftMargin = Ui.dp(this, 4);
            row.addView(tile, tlp);
        }
        if (people.size() % 2 == 1 && row != null) {
            View spacer = new View(this);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            slp.leftMargin = Ui.dp(this, 4);
            row.addView(spacer, slp);
        }
        if (people.isEmpty()) {
            gridCol.addView(Ui.text(this, "Connecting…", 16, 0xFFC9C5E8, false), Ui.wide(this, 24));
        }
        scroll.addView(gridCol);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        root.addView(bottomBar(s));
        shownPeopleKey = peopleKey(s);
        updateCount(s);
    }

    private FrameLayout tile(MeetingSession s, Room.Person p, boolean big) {
        FrameLayout tile = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(this, 16));
        bg.setColor(0xFF1D1942);
        if (s.controlling.contains(p.id)) bg.setStroke(Ui.dp(this, 3), Ui.VIOLET);
        tile.setBackground(bg);

        ImageView img = new ImageView(this);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Bitmap b = s.screens.get(p.id);
        Bitmap cam = s.cameras.get(p.id);
        if (b == null) b = cam; // camera fills the tile when no screen is shared
        if (b != null) img.setImageBitmap(b);
        int ip = Ui.dp(this, 6);
        img.setPadding(ip, ip, ip, ip);
        tile.addView(img, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        if (big) focusImage = img;
        else tileImages.put(p.id, img);

        // Camera as a small picture in the corner when a screen is also shared.
        ImageView pip = new ImageView(this);
        pip.setScaleType(ImageView.ScaleType.FIT_CENTER);
        boolean both = s.screens.get(p.id) != null && cam != null;
        if (both) pip.setImageBitmap(cam);
        pip.setVisibility(both ? View.VISIBLE : View.GONE);
        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                Ui.dp(this, big ? 120 : 56), Ui.dp(this, big ? 160 : 74), Gravity.BOTTOM | Gravity.END);
        plp.rightMargin = Ui.dp(this, 8);
        plp.bottomMargin = Ui.dp(this, 30);
        tile.addView(pip, plp);
        if (big) focusCamera = pip;
        else tileCameras.put(p.id, pip);

        if (b == null) {
            TextView initials = Ui.text(this, p.sharing ? "Loading screen…"
                    : p.name + (p.id == s.myId ? " (you)" : "") + "\nNot sharing", 14, 0xFFC9C5E8, false);
            initials.setGravity(Gravity.CENTER);
            tile.addView(initials, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            if (big) focusOverlay = initials;
            else tileOverlays.put(p.id, initials);
        }

        String label = p.name + (p.id == s.myId ? " (you)" : "")
                + (Room.KIND_WINDOWS.equals(p.kind) ? " · PC" : " · Phone")
                + (p.micOn ? " · Mic on" : "")
                + (p.cameraOn ? " · Camera" : "")
                + (p.sharing ? " · LIVE" : "");
        TextView name = Ui.text(this, label, 12, Ui.PAPER, true);
        name.setBackgroundColor(0xCC14112E);
        int np = Ui.dp(this, 6);
        name.setPadding(np, np / 2, np, np / 2);
        FrameLayout.LayoutParams nlp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.START);
        nlp.leftMargin = np;
        nlp.bottomMargin = np;
        tile.addView(name, nlp);

        if (!big) tile.setOnClickListener(v -> showFocus(p.id));
        return tile;
    }

    private LinearLayout bottomBar(MeetingSession s) {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        int pad = Ui.dp(this, 10);
        bar.setPadding(pad, pad, pad, pad);
        micButton = Ui.button(this, s.micOn ? "Mic on" : "Mic off", s.micOn);
        micButton.setOnClickListener(v -> toggleMic());
        shareButton = Ui.button(this, s.sharing ? "Stop share" : "Share", !s.sharing);
        shareButton.setOnClickListener(v -> toggleShare());
        cameraButton = Ui.button(this, s.cameraOn ? "Cam on" : "Camera", !s.cameraOn);
        cameraButton.setOnClickListener(v -> toggleCamera());
        Button leave = Ui.button(this, s.isHost ? "End" : "Leave", false);
        leave.setTextColor(0xFFD93A3A);
        leave.setOnClickListener(v -> confirmLeave());
        bar.addView(micButton, weighted(0));
        bar.addView(cameraButton, weighted(6));
        bar.addView(shareButton, weighted(6));
        bar.addView(leave, weighted(6));
        return bar;
    }

    private LinearLayout.LayoutParams weighted(int leftMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = Ui.dp(this, leftMarginDp);
        return lp;
    }

    private void showFocus(int id) {
        MeetingSession s = MeetingSession.current;
        if (s == null) return;
        Room.Person p = s.person(id);
        if (p == null) {
            focusId = -1;
            showMeeting();
            return;
        }
        focusId = id;
        focusOverlay = null;
        focusCamera = null;
        root.removeAllViews();
        root.setBackgroundColor(Ui.INK);
        int pad = Ui.dp(this, 10);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setPadding(pad, pad, pad, pad);
        Button back = Ui.button(this, "All screens", false);
        back.setOnClickListener(v -> {
            focusId = -1;
            showMeeting();
        });
        top.addView(back);
        focusTitle = Ui.text(this, p.name, 16, Ui.PAPER, true);
        focusTitle.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        tlp.leftMargin = pad;
        top.addView(focusTitle, tlp);
        focusControl = Ui.button(this, "", true);
        focusControl.setOnClickListener(v -> onControlPressed());
        top.addView(focusControl);
        root.addView(top);

        FrameLayout big = tile(s, p, true);
        big.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_UP) onFocusTap(e.getX(), e.getY());
            return true;
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        blp.leftMargin = pad;
        blp.rightMargin = pad;
        root.addView(big, blp);
        root.addView(bottomBar(s));
        shownPeopleKey = peopleKey(s);
        updateFocusBar(s);
    }

    private void updateFocusBar(MeetingSession s) {
        if (focusId < 0 || focusControl == null) return;
        Room.Person p = s.person(focusId);
        if (p == null) return;
        boolean computer = Room.KIND_WINDOWS.equals(p.kind) && p.id != s.myId;
        boolean inControl = s.controlling.contains(p.id);
        focusControl.setVisibility(computer ? View.VISIBLE : View.GONE);
        focusControl.setText(inControl ? "Stop control" : "Control");
        focusTitle.setText(p.name + (inControl ? "\nTap the screen to click" : ""));
    }

    private void onControlPressed() {
        MeetingSession s = MeetingSession.current;
        if (s == null || focusId < 0) return;
        if (s.controlling.contains(focusId)) {
            s.stopControl(focusId);
        } else {
            Room.Person p = s.person(focusId);
            if (p != null && !p.sharing) {
                Toast.makeText(this, p.name + " will be asked to share and allow control.", Toast.LENGTH_SHORT).show();
            }
            s.requestControl(focusId);
            Toast.makeText(this, "Asked for control. Waiting for them to click Allow…", Toast.LENGTH_LONG).show();
        }
        updateFocusBar(s);
    }

    private void onFocusTap(float x, float y) {
        MeetingSession s = MeetingSession.current;
        ImageView img = focusImage;
        if (s == null || img == null || focusId < 0 || !s.controlling.contains(focusId)) return;
        Drawable d = img.getDrawable();
        if (d == null) return;
        float iw = d.getIntrinsicWidth();
        float ih = d.getIntrinsicHeight();
        float vw = img.getWidth() - img.getPaddingLeft() - img.getPaddingRight();
        float vh = img.getHeight() - img.getPaddingTop() - img.getPaddingBottom();
        if (iw <= 0 || ih <= 0 || vw <= 0 || vh <= 0) return;
        float k = Math.min(vw / iw, vh / ih);
        float left = img.getPaddingLeft() + (vw - iw * k) / 2f;
        float top = img.getPaddingTop() + (vh - ih * k) / 2f;
        float nx = (x - left) / (iw * k);
        float ny = (y - top) / (ih * k);
        if (nx < 0 || nx > 1 || ny < 0 || ny > 1) return;
        s.tap(focusId, nx, ny);
    }

    private void updateCount(MeetingSession s) {
        if (countView == null) return;
        int n = s.people.size();
        countView.setText(n == 0 ? "Connecting…" : n == 1 ? "1 person in the room" : n + " people in the room");
    }

    private static String peopleKey(MeetingSession s) {
        StringBuilder sb = new StringBuilder();
        for (Room.Person p : s.people) {
            sb.append(p.id).append(p.sharing).append(p.micOn).append(p.cameraOn)
                    .append(s.controlling.contains(p.id)).append(',');
        }
        return sb.append(s.internetStatus).toString();
    }

    // ------------------------------------------------------------------ mic + share

    private void toggleMic() {
        MeetingSession s = MeetingSession.current;
        if (s == null) return;
        if (s.micOn) {
            s.setMic(false);
            MeetingService.update(this);
            refreshButtons(s);
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
            return;
        }
        if (!s.setMic(true)) {
            Toast.makeText(this, "Could not turn on the microphone.", Toast.LENGTH_SHORT).show();
            return;
        }
        MeetingService.update(this);
        refreshButtons(s);
    }

    private void toggleCamera() {
        MeetingSession s = MeetingSession.current;
        if (s == null) return;
        if (s.cameraOn) {
            startService(new Intent(this, MeetingService.class).setAction(MeetingService.ACTION_CAMERA_OFF));
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQUEST_CAMERA);
            return;
        }
        startService(new Intent(this, MeetingService.class).setAction(MeetingService.ACTION_CAMERA_ON));
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        boolean granted = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (requestCode == REQUEST_MIC && granted) toggleMic();
        if (requestCode == REQUEST_CAMERA && granted) toggleCamera();
    }

    private void toggleShare() {
        MeetingSession s = MeetingSession.current;
        if (s == null) return;
        if (s.sharing) {
            startService(new Intent(this, MeetingService.class).setAction(MeetingService.ACTION_STOP_SHARE));
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 53);
        }
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQUEST_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Screen sharing was not started.", Toast.LENGTH_SHORT).show();
            return;
        }
        startForegroundService(new Intent(this, MeetingService.class)
                .setAction(MeetingService.ACTION_START_SHARE)
                .putExtra(MeetingService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(MeetingService.EXTRA_PERMISSION, data));
    }

    private void refreshButtons(MeetingSession s) {
        if (micButton != null) micButton.setText(s.micOn ? "Mic on" : "Mic off");
        if (shareButton != null) shareButton.setText(s.sharing ? "Stop share" : "Share");
        if (cameraButton != null) cameraButton.setText(s.cameraOn ? "Cam on" : "Camera");
    }

    private void confirmLeave() {
        MeetingSession s = MeetingSession.current;
        if (s == null) return;
        new AlertDialog.Builder(this)
                .setTitle(s.isHost ? "End the meeting?" : "Leave the meeting?")
                .setMessage(s.isHost ? "Everyone will be disconnected." : "You can join again with the same code.")
                .setPositiveButton(s.isHost ? "End" : "Leave", (d, w) -> {
                    s.ui = null;
                    s.leave();
                    focusId = -1;
                    showSetup();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ------------------------------------------------------------------ MeetingSession.Ui (background threads)

    @Override
    public void refresh() {
        runOnUiThread(() -> {
            MeetingSession s = MeetingSession.current;
            if (s == null) return;
            String key = peopleKey(s);
            if (!key.equals(shownPeopleKey)) {
                if (focusId >= 0) showFocus(focusId);
                else showMeeting();
            }
            refreshButtons(s);
            updateCount(s);
            updateFocusBar(s);
        });
    }

    @Override
    public void onScreen(int personId) {
        runOnUiThread(() -> {
            MeetingSession s = MeetingSession.current;
            if (s == null) return;
            Bitmap screen = s.screens.get(personId);
            Bitmap cam = s.cameras.get(personId);
            Bitmap main = screen != null ? screen : cam;
            if (main == null) return;
            boolean both = screen != null && cam != null;
            if (focusId == personId && focusImage != null) {
                focusImage.setImageBitmap(main);
                if (focusOverlay != null) focusOverlay.setVisibility(View.GONE);
                if (focusCamera != null) {
                    focusCamera.setVisibility(both ? View.VISIBLE : View.GONE);
                    if (both) focusCamera.setImageBitmap(cam);
                }
            } else {
                ImageView iv = tileImages.get(personId);
                if (iv != null) iv.setImageBitmap(main);
                View overlay = tileOverlays.get(personId);
                if (overlay != null) overlay.setVisibility(View.GONE);
                ImageView pip = tileCameras.get(personId);
                if (pip != null) {
                    pip.setVisibility(both ? View.VISIBLE : View.GONE);
                    if (both) pip.setImageBitmap(cam);
                }
            }
        });
    }

    @Override
    public void toast(String text) {
        runOnUiThread(() -> Toast.makeText(this, text, Toast.LENGTH_LONG).show());
    }

    @Override
    public void closed(String reason) {
        runOnUiThread(() -> {
            focusId = -1;
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show();
            showSetup();
        });
    }
}
