package app.kinet.test;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.InputType;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * "View another phone": connects with the address + code and shows the live screen.
 * Works the same for one helper or a whole classroom of students.
 */
public class ViewActivity extends Activity {

    private LinearLayout form;
    private EditText addressInput;
    private EditText codeInput;
    private Button connectButton;
    private TextView statusView;
    private ImageView screen;

    private final ExecutorService incoming = Executors.newSingleThreadExecutor();
    private final ExecutorService outgoing = Executors.newSingleThreadExecutor();
    private volatile Socket socket;
    private volatile SecureChannel channel;
    private volatile boolean closedByUser;
    private long lastPointerAt;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // Viewed screens are private: block screenshots and recent-apps previews of this page.
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);

        LinearLayout col = Ui.column(this);

        form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.addView(Ui.text(this, "View another phone", 26, Ui.INK, true));

        addressInput = Ui.input(this, "Phone address, e.g. 192.168.1.5",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        form.addView(addressInput, Ui.wide(this, 12));

        codeInput = Ui.input(this, "Session code, e.g. K7PQM-4XWRT",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                        | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        form.addView(codeInput, Ui.wide(this, 4));
        col.addView(form, Ui.wide(this, 0));

        connectButton = Ui.button(this, "Connect", true);
        connectButton.setOnClickListener(v -> onConnectPressed());
        col.addView(connectButton, Ui.wide(this, 12));

        statusView = Ui.text(this, "Your phone must be on the same Wi-Fi as the sharing phone.",
                14, Ui.MUTED, false);
        col.addView(statusView, Ui.wide(this, 10));

        screen = new ImageView(this);
        screen.setBackgroundColor(Ui.INK);
        screen.setScaleType(ImageView.ScaleType.FIT_CENTER);
        screen.setOnTouchListener((v, event) -> {
            onScreenTouched(event);
            return true;
        });
        LinearLayout.LayoutParams screenLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        screenLp.topMargin = Ui.dp(this, 12);
        col.addView(screen, screenLp);

        setContentView(col);
    }

    private void onConnectPressed() {
        if (socket != null) {
            disconnect();
            return;
        }
        String address = addressInput.getText().toString().trim();
        String code = codeInput.getText().toString();
        if (address.isEmpty()) {
            Toast.makeText(this, "Type the phone address shown on the sharing phone.", Toast.LENGTH_SHORT).show();
            return;
        }
        if (SecureChannel.normalize(code).length() != 10) {
            Toast.makeText(this, "The session code has 10 letters and numbers.", Toast.LENGTH_SHORT).show();
            return;
        }
        closedByUser = false;
        connectButton.setText("Disconnect");
        statusView.setText("Connecting…");
        incoming.execute(() -> runSession(address, code));
    }

    private void runSession(String address, String code) {
        Socket s = new Socket();
        socket = s;
        boolean gotPicture = false;
        String endMessage;
        try {
            s.setReceiveBufferSize(256 * 1024);
            s.connect(new InetSocketAddress(address, SecureChannel.PORT), 6000);
            s.setTcpNoDelay(true);
            SecureChannel ch = new SecureChannel(s.getInputStream(), s.getOutputStream(), code);
            channel = ch;
            ch.send(SecureChannel.HELLO, "kinet-hello".getBytes(StandardCharsets.UTF_8));
            setStatus("Connected. Waiting for the screen…");

            while (true) {
                SecureChannel.Message m = ch.receive();
                if (m.type != SecureChannel.FRAME) continue;
                final Bitmap picture = BitmapFactory.decodeByteArray(m.body, 0, m.body.length);
                if (picture == null) continue;
                runOnUiThread(() -> screen.setImageBitmap(picture));
                if (!gotPicture) {
                    gotPicture = true;
                    runOnUiThread(this::enterLiveMode);
                }
            }
        } catch (IOException e) {
            if (closedByUser) {
                endMessage = "Disconnected.";
            } else if (gotPicture) {
                endMessage = "Sharing ended on the other phone.";
            } else if (s.isConnected()) {
                endMessage = "The sharing phone turned us away. Check the session code. "
                        + "The session may also be full.";
            } else {
                endMessage = "Could not reach that phone. Check the address, that sharing is started, "
                        + "and that you are on the same Wi-Fi.";
            }
        } finally {
            try {
                s.close();
            } catch (IOException ignored) {
                // Already closed.
            }
            channel = null;
            socket = null;
        }
        final String message = endMessage;
        runOnUiThread(() -> leaveLiveMode(message));
    }

    /** Hide the form so the shared screen uses the whole display, and keep the display on. */
    private void enterLiveMode() {
        form.setVisibility(View.GONE);
        statusView.setText("Live. In one-to-one help, tap the picture to point.");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void leaveLiveMode(String message) {
        form.setVisibility(View.VISIBLE);
        statusView.setText(message);
        connectButton.setText("Connect");
        screen.setImageDrawable(null);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void setStatus(String text) {
        runOnUiThread(() -> statusView.setText(text));
    }

    private void onScreenTouched(MotionEvent event) {
        int action = event.getActionMasked();
        if (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_MOVE) return;
        long now = SystemClock.uptimeMillis();
        if (action == MotionEvent.ACTION_MOVE && now - lastPointerAt < 60) return;
        lastPointerAt = now;

        Drawable d = screen.getDrawable();
        SecureChannel ch = channel;
        if (d == null || ch == null) return;
        float iw = d.getIntrinsicWidth();
        float ih = d.getIntrinsicHeight();
        float vw = screen.getWidth();
        float vh = screen.getHeight();
        if (iw <= 0 || ih <= 0 || vw <= 0 || vh <= 0) return;
        float scale = Math.min(vw / iw, vh / ih);
        float left = (vw - iw * scale) / 2f;
        float top = (vh - ih * scale) / 2f;
        float nx = (event.getX() - left) / (iw * scale);
        float ny = (event.getY() - top) / (ih * scale);
        if (nx < 0 || nx > 1 || ny < 0 || ny > 1) return;

        byte[] body = ByteBuffer.allocate(8).putFloat(nx).putFloat(ny).array();
        outgoing.execute(() -> {
            try {
                ch.send(SecureChannel.POINTER, body);
            } catch (IOException ignored) {
                // Connection is closing.
            }
        });
    }

    private void disconnect() {
        closedByUser = true;
        Socket s = socket;
        if (s != null) {
            outgoing.execute(() -> {
                try {
                    s.close();
                } catch (IOException ignored) {
                    // Already closed.
                }
            });
        }
    }

    @Override
    protected void onDestroy() {
        disconnect();
        incoming.shutdownNow();
        outgoing.shutdown();
        super.onDestroy();
    }
}
