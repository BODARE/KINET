package app.kinet.test;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/** "Share my screen": shows the address and one-time code, then asks Android for permission. */
public class ShareActivity extends Activity {

    private static final int REQUEST_CAPTURE = 41;
    private static final int REQUEST_NOTIFICATIONS = 42;

    private String code;
    private TextView addressView;
    private TextView codeView;
    private TextView statusView;
    private Button startStop;
    private boolean wasRunning;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            refresh();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (ShareService.running && ShareService.currentCode != null) {
            code = ShareService.currentCode;
        } else if (savedInstanceState != null) {
            code = savedInstanceState.getString("code");
        }
        if (code == null) code = SecureChannel.newCode();

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.PAPER);
        LinearLayout col = Ui.column(this);

        col.addView(Ui.text(this, "Share my screen", 28, Ui.INK, true));
        col.addView(Ui.text(this, "Give these two things to the person (or class) who will watch. "
                + "All phones must be on the same Wi-Fi, or your hotspot.", 15, Ui.MUTED, false),
                Ui.wide(this, 8));

        col.addView(Ui.text(this, "PHONE ADDRESS", 13, Ui.VIOLET, true), Ui.wide(this, 24));
        addressView = Ui.text(this, "", 24, Ui.INK, true);
        styleBox(addressView);
        col.addView(addressView, Ui.wide(this, 6));

        col.addView(Ui.text(this, "SESSION CODE (new every time)", 13, Ui.VIOLET, true), Ui.wide(this, 20));
        codeView = Ui.text(this, "", 30, Ui.VIOLET, true);
        codeView.setLetterSpacing(0.08f);
        styleBox(codeView);
        col.addView(codeView, Ui.wide(this, 6));

        startStop = Ui.button(this, "Start sharing", true);
        startStop.setOnClickListener(v -> onStartStop());
        col.addView(startStop, Ui.wide(this, 28));

        statusView = Ui.text(this, "", 15, Ui.MUTED, true);
        col.addView(statusView, Ui.wide(this, 12));

        Button pointer = Ui.button(this, "Allow the helper's pointer (optional)", false);
        pointer.setOnClickListener(v -> openPointerSetting());
        col.addView(pointer, Ui.wide(this, 24));

        col.addView(Ui.text(this, "Teaching a class? Everyone with the code can watch at the same time "
                + "(up to " + ShareService.MAX_VIEWERS + "). Use a good Wi-Fi router, as phone hotspots "
                + "only allow about 10 devices. With many viewers the picture updates 2–3 times a second, "
                + "which is perfect for slides, notes and code.", 14, Ui.MUTED, false),
                Ui.wide(this, 20));

        col.addView(Ui.text(this, "Android will show a notification the whole time you are sharing. "
                + "Tap Stop there or here at any moment. Only share your code with someone you know — "
                + "never with a caller claiming to be a bank or company.", 14, Ui.MUTED, false),
                Ui.wide(this, 20));

        scroll.addView(col);
        setContentView(scroll);
    }

    private void styleBox(TextView t) {
        t.setBackground(Ui.card(this));
        int p = Ui.dp(this, 16);
        t.setPadding(p, p, p, p);
        t.setTextIsSelectable(true);
    }

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(tick);
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("code", code);
    }

    private void refresh() {
        boolean running = ShareService.running;
        if (wasRunning && !running) {
            // Session ended: make a brand-new code so the old one can never be reused.
            code = SecureChannel.newCode();
        }
        wasRunning = running;
        addressView.setText(Net.describe());
        codeView.setText(running && ShareService.currentCode != null ? ShareService.currentCode : code);
        statusView.setText(ShareService.status);
        startStop.setText(running ? "Stop sharing" : "Start sharing");
    }

    private void onStartStop() {
        if (ShareService.running) {
            startService(new Intent(this, ShareService.class).setAction(ShareService.ACTION_STOP));
            return;
        }
        if (Net.localAddresses().isEmpty()) {
            Toast.makeText(this, "Connect to Wi-Fi or turn on your hotspot first.", Toast.LENGTH_LONG).show();
            return;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQUEST_NOTIFICATIONS);
            return;
        }
        askToCapture();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_NOTIFICATIONS) {
            askToCapture();
        }
    }

    private void askToCapture() {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        startActivityForResult(mpm.createScreenCaptureIntent(), REQUEST_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            Toast.makeText(this, "Sharing was not started.", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent service = new Intent(this, ShareService.class)
                .putExtra(ShareService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(ShareService.EXTRA_PERMISSION, data)
                .putExtra(ShareService.EXTRA_CODE, code);
        startForegroundService(service);
    }

    private void openPointerSetting() {
        if (Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "The pointer is already allowed.", Toast.LENGTH_SHORT).show();
            return;
        }
        Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName()));
        startActivity(i);
    }
}
