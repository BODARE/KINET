package app.kinet.test;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Icon;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs while the screen is being shared. Captures the screen, and sends the
 * encrypted pictures to ONE viewer that knows the session code. Nothing is saved.
 */
public class ShareService extends Service {

    static final String ACTION_STOP = "app.kinet.test.STOP";
    static final String EXTRA_RESULT_CODE = "result_code";
    static final String EXTRA_PERMISSION = "permission";
    static final String EXTRA_CODE = "code";

    static volatile boolean running = false;
    static volatile String status = "Not sharing.";
    static volatile String currentCode = null;

    private static final String CHANNEL_ID = "kinet_sharing";
    private static final int NOTIFICATION_ID = 7;
    private static final long FRAME_GAP_MS = 110;      // about 9 pictures a second
    private static final long IDLE_FRAME_GAP_MS = 1000; // while nobody is watching

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object frameLock = new Object();
    private final AtomicReference<byte[]> latestFrame = new AtomicReference<>();
    private final AtomicReference<Socket> viewer = new AtomicReference<>();

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread captureThread;
    private volatile ServerSocket serverSocket;
    private long lastFrameAt;
    private int screenWidth;
    private int screenHeight;

    private WindowManager windowManager;
    private PointerView pointerView;
    private WindowManager.LayoutParams pointerParams;
    private final Runnable hidePointer = () -> {
        if (pointerView != null) pointerView.setVisibility(View.GONE);
    };

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        if (running) return START_NOT_STICKY;

        String code = intent.getStringExtra(EXTRA_CODE);
        int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent permission = intent.getParcelableExtra(EXTRA_PERMISSION);
        if (code == null || permission == null) {
            stopSelf();
            return START_NOT_STICKY;
        }

        // Android requires the notification to be showing before capture starts.
        goForeground("Waiting for the other phone to connect…");

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(resultCode, permission);
        if (projection == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        currentCode = code;
        running = true;
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                main.post(ShareService.this::stopSelf);
            }
        }, main);

        startCapture();
        startServer(code);
        return START_NOT_STICKY;
    }

    // ---------------------------------------------------------------- notification

    private Notification buildNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Screen sharing", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shown the whole time Kinet is sharing your screen");
            nm.createNotificationChannel(ch);
        }
        PendingIntent stop = PendingIntent.getService(this, 0,
                new Intent(this, ShareService.class).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent open = PendingIntent.getActivity(this, 1,
                new Intent(this, ShareActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(this, R.drawable.ic_kinet_small), "Stop sharing", stop).build();
        return new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_kinet_small)
                .setContentTitle("Kinet is sharing your screen")
                .setContentText(text)
                .setOngoing(true)
                .setContentIntent(open)
                .addAction(stopAction)
                .build();
    }

    private void goForeground(String text) {
        status = text;
        Notification n = buildNotification(text);
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    private void updateStatus(String text) {
        status = text;
        if (!running) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(NOTIFICATION_ID, buildNotification(text));
    }

    // ---------------------------------------------------------------- screen capture

    @SuppressWarnings("deprecation")
    private void startCapture() {
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics metrics = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(metrics);
        screenWidth = metrics.widthPixels;
        screenHeight = metrics.heightPixels;

        // Half size keeps it fast on normal Wi-Fi and saves battery.
        int width = Math.max(2, (screenWidth / 2) & ~1);
        int height = Math.max(2, (screenHeight / 2) & ~1);
        int dpi = Math.max(1, metrics.densityDpi / 2);

        captureThread = new HandlerThread("kinet-capture");
        captureThread.start();
        Handler captureHandler = new Handler(captureThread.getLooper());

        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        imageReader.setOnImageAvailableListener(this::onImageAvailable, captureHandler);
        virtualDisplay = projection.createVirtualDisplay("kinet-share", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, captureHandler);
    }

    private void onImageAvailable(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) return;
            long now = SystemClock.uptimeMillis();
            long gap = viewer.get() != null ? FRAME_GAP_MS : IDLE_FRAME_GAP_MS;
            if (now - lastFrameAt < gap) return;
            lastFrameAt = now;

            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int width = image.getWidth();
            int height = image.getHeight();
            int paddedWidth = plane.getRowStride() / plane.getPixelStride();

            Bitmap padded = Bitmap.createBitmap(paddedWidth, height, Bitmap.Config.ARGB_8888);
            padded.copyPixelsFromBuffer(buffer);
            Bitmap exact = paddedWidth == width ? padded : Bitmap.createBitmap(padded, 0, 0, width, height);

            ByteArrayOutputStream jpeg = new ByteArrayOutputStream(96 * 1024);
            exact.compress(Bitmap.CompressFormat.JPEG, 55, jpeg);
            if (exact != padded) exact.recycle();
            padded.recycle();

            latestFrame.set(jpeg.toByteArray());
            synchronized (frameLock) {
                frameLock.notifyAll();
            }
        } catch (Exception ignored) {
            // Skip this picture; the next one will come shortly.
        } finally {
            if (image != null) image.close();
        }
    }

    // ---------------------------------------------------------------- network

    private void startServer(String code) {
        Thread t = new Thread(() -> {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(SecureChannel.PORT));
                serverSocket = ss;
                while (running) {
                    Socket s = ss.accept();
                    handleViewer(s, code);
                }
            } catch (IOException e) {
                if (running) {
                    main.post(() -> updateStatus("Could not start sharing on this network. Try again."));
                }
            }
        }, "kinet-server");
        t.start();
    }

    private void handleViewer(Socket socket, String code) {
        Thread t = new Thread(() -> {
            boolean admitted = false;
            try {
                socket.setTcpNoDelay(true);
                socket.setSoTimeout(15000);
                SecureChannel channel = new SecureChannel(socket.getInputStream(), socket.getOutputStream(), code);

                // The first message must open correctly with our code, or the phone is turned away.
                SecureChannel.Message hello = channel.receive();
                if (hello.type != SecureChannel.HELLO) throw new IOException("Not a Kinet viewer");
                if (!viewer.compareAndSet(null, socket)) throw new IOException("Someone is already watching");
                admitted = true;
                socket.setSoTimeout(0);
                main.post(() -> updateStatus("Someone is viewing your screen now. Tap Stop to end."));

                Thread incoming = new Thread(() -> {
                    try {
                        while (true) {
                            SecureChannel.Message m = channel.receive();
                            if (m.type == SecureChannel.POINTER && m.body.length == 8) {
                                ByteBuffer b = ByteBuffer.wrap(m.body);
                                float x = b.getFloat();
                                float y = b.getFloat();
                                main.post(() -> showPointer(x, y));
                            }
                        }
                    } catch (IOException ignored) {
                        // Viewer left.
                    } finally {
                        closeQuietly(socket);
                        synchronized (frameLock) {
                            frameLock.notifyAll();
                        }
                    }
                }, "kinet-viewer-in");
                incoming.start();

                byte[] lastSent = null;
                while (running && !socket.isClosed()) {
                    byte[] frame;
                    synchronized (frameLock) {
                        frame = latestFrame.get();
                        if (frame == lastSent) {
                            frameLock.wait(1000);
                            frame = latestFrame.get();
                        }
                    }
                    if (frame != null && frame != lastSent) {
                        channel.send(SecureChannel.FRAME, frame);
                        lastSent = frame;
                    }
                }
            } catch (SecureChannel.WrongCodeException e) {
                // Wrong code: slow down guessing.
                SystemClock.sleep(1000);
            } catch (Exception ignored) {
                // Connection ended.
            } finally {
                closeQuietly(socket);
                if (admitted && viewer.compareAndSet(socket, null) && running) {
                    main.post(() -> updateStatus("The viewer left. Waiting for the other phone to connect…"));
                }
            }
        }, "kinet-viewer");
        t.start();
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException ignored) {
            // Already closed.
        }
    }

    // ---------------------------------------------------------------- pointer dot

    private void showPointer(float nx, float ny) {
        if (!running || !Settings.canDrawOverlays(this)) return;
        nx = Math.max(0f, Math.min(1f, nx));
        ny = Math.max(0f, Math.min(1f, ny));
        int size = Math.round(36 * getResources().getDisplayMetrics().density);
        if (pointerView == null) {
            pointerView = new PointerView(this);
            pointerParams = new WindowManager.LayoutParams(size, size,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            pointerParams.gravity = Gravity.TOP | Gravity.START;
            try {
                windowManager.addView(pointerView, pointerParams);
            } catch (Exception e) {
                pointerView = null;
                return;
            }
        }
        pointerParams.x = Math.round(nx * screenWidth) - size / 2;
        pointerParams.y = Math.round(ny * screenHeight) - size / 2;
        pointerView.setVisibility(View.VISIBLE);
        try {
            windowManager.updateViewLayout(pointerView, pointerParams);
        } catch (Exception ignored) {
            // Overlay was removed.
        }
        main.removeCallbacks(hidePointer);
        main.postDelayed(hidePointer, 1500);
    }

    private static final class PointerView extends View {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);

        PointerView(Context c) {
            super(c);
            fill.setColor(Ui.TEAL);
            ring.setColor(0xFFFFFFFF);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(4 * c.getResources().getDisplayMetrics().density);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float r = Math.min(getWidth(), getHeight()) / 2f;
            canvas.drawCircle(r, r, r * 0.8f, fill);
            canvas.drawCircle(r, r, r * 0.8f, ring);
        }
    }

    // ---------------------------------------------------------------- shut down

    @Override
    public void onDestroy() {
        running = false;
        currentCode = null;
        status = "Not sharing.";
        main.removeCallbacks(hidePointer);

        Socket v = viewer.getAndSet(null);
        if (v != null) closeQuietly(v);
        ServerSocket ss = serverSocket;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
                // Already closed.
            }
        }
        synchronized (frameLock) {
            frameLock.notifyAll();
        }
        latestFrame.set(null);

        if (virtualDisplay != null) virtualDisplay.release();
        if (imageReader != null) imageReader.close();
        if (projection != null) {
            try {
                projection.stop();
            } catch (Exception ignored) {
                // Already stopped.
            }
        }
        if (captureThread != null) captureThread.quitSafely();
        if (pointerView != null) {
            try {
                windowManager.removeView(pointerView);
            } catch (Exception ignored) {
                // Already removed.
            }
            pointerView = null;
        }
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }
}
