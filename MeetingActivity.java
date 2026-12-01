package app.kinet.test;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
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

    private LinearLayout root;
    private final Map<Integer, ImageView> tileImages = new HashMap<>();
    private final Map<Integer, View> tileOverlays = new HashMap<>();
    private View focusOverlay;
    private ImageView focusImage;
    private TextView focusTitle;
    private Button focusControl;
    private TextView countView;
    private Button micButton;
    private Button shareButton;
    private int focusId = -1;
    private String shownPeopleKey = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Screens of other people are private: block screenshots of this page.
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        setContentView(root);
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

    // ------------------------------------------------------------------ setup (not in a meeting)

    private void showSetup() {
        root.removeAllViews();
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.PAPER);
        LinearLayout col = Ui.column(this);

        col.addView(Ui.text(this, "Trustlink Meetings", 28, Ui.INK, true));
        col.addView(Ui.text(this, "Many phones and computers in one room. Share screens, talk, "
                + "and control computers that allow it. Everyone must be on the same Wi-Fi.", 15, Ui.MUTED, false),
                Ui.wide(this, 6));

        col.addView(Ui.text(this, "YOUR NAME", 13, Ui.VIOLET, true), Ui.wide(this, 22));
        EditText name = Ui.input(this, "Your name", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        col.addView(name, Ui.wide(this, 4));

        Button host = Ui.button(this, "Host a meeting", true);
        host.setOnClickListener(v -> {
            try {
                MeetingSession s = MeetingSession.host(this, name.getText().toString());
                s.ui = this;
                showMeeting();
            } catch (IOException e) {
                Toast.makeText(this, "Could not start a meeting on this phone.", Toast.LENGTH_LONG).show();
            }
        });
        col.addView(host, Ui.wide(this, 16));

        col.addView(Ui.text(this, "JOIN A MEETING", 13, Ui.VIOLET, true), Ui.wide(this, 28));
        EditText address = Ui.input(this, "Host address, e.g. 192.168.1.5",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        col.addView(address, Ui.wide(this, 4));
        EditText code = Ui.input(this, "Room code, e.g. K7PQM-4XWRT",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        col.addView(code, Ui.wide(this, 4));
        Button join = Ui.button(this, "Join meeting", false);
        join.setOnClickListener(v -> {
            String a = address.getText().toString().trim();
            String c = code.getText().toString();
            if (a.isEmpty() || SecureChannel.normalize(c).length() != 10) {
                Toast.makeText(this, "Type the host's address and the 10-character room code.", Toast.LENGTH_LONG).show();
                return;
            }
            MeetingSession s = MeetingSession.join(this, name.getText().toString(), a, c);
            s.ui = this;
            showMeeting();
        });
        col.addView(join, Ui.wide(this, 12));

        TextView note = Ui.text(this, "Private by design: screens and voices go straight between devices on your "
                + "Wi-Fi, locked with the room code. Nothing is recorded or saved.", 13, Ui.MUTED, false);
        note.setBackground(Ui.card(this));
        int p = Ui.dp(this, 14);
        note.setPadding(p, p, p, p);
        col.addView(note, Ui.wide(this, 28));

        scroll.addView(col);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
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
            TextView info = Ui.text(this, "Address: " + Net.describe().replace("\n", "  or  ")
                    + "\nCode: " + s.code, 15, Ui.TEAL, true);
            info.setTextIsSelectable(true);
            header.addView(info, Ui.wide(this, 6));
        }
        root.addView(header);

        // Grid of everyone (the dashboard)
        ScrollView scroll = new ScrollView(this);
        LinearLayout gridCol = new LinearLayout(this);
        gridCol.setOrientation(LinearLayout.VERTICAL);
        gridCol.setPadding(pad, 0, pad, 0);
        tileImages.clear();
        tileOverlays.clear();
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
        if (b != null) img.setImageBitmap(b);
        int ip = Ui.dp(this, 6);
        img.setPadding(ip, ip, ip, ip);
        tile.addView(img, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        if (big) focusImage = img;
        else tileImages.put(p.id, img);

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
        Button leave = Ui.button(this, s.isHost ? "End" : "Leave", false);
        leave.setTextColor(0xFFD93A3A);
        leave.setOnClickListener(v -> confirmLeave());
        bar.addView(micButton, weighted(0));
        bar.addView(shareButton, weighted(8));
        bar.addView(leave, weighted(8));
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
            sb.append(p.id).append(p.sharing).append(p.micOn).append(s.controlling.contains(p.id)).append(',');
        }
        return sb.toString();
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

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_MIC && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
            toggleMic();
        }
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
            Bitmap b = s.screens.get(personId);
            if (b == null) return;
            if (focusId == personId && focusImage != null) {
                focusImage.setImageBitmap(b);
                if (focusOverlay != null) focusOverlay.setVisibility(View.GONE);
            } else {
                ImageView iv = tileImages.get(personId);
                if (iv != null) iv.setImageBitmap(b);
                View overlay = tileOverlays.get(personId);
                if (overlay != null) overlay.setVisibility(View.GONE);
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
