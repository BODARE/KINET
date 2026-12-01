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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs while the screen is being shared. Captures the screen, locks (encrypts) each
 * picture ONCE, and sends the same locked picture to every viewer who knows the
 * session code. Supports a whole classroom: up to {@link #MAX_VIEWERS} viewers.
 * Nothing is saved.
 */
public class ShareService extends Service {

    static final String ACTION_STOP = "app.kinet.test.STOP";
    static final String EXTRA_RESULT_CODE = "result_code";
    static final String EXTRA_PERMISSION = "permission";
    static final String EXTRA_CODE = "code";

    /** Upper limit on viewers at one time. */
    static final int MAX_VIEWERS = 250;

    static volatile boolean running = false;
    static volatile String status = "Not sharing.";
    static volatile String currentCode = null;
    static volatile int viewerCount = 0;

    private static final String CHANNEL_ID = "kinet_sharing";
    private static final int NOTIFICATION_ID = 7;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object frameLock = new Object();
    /** The newest screen picture, already encrypted and ready to send. */
    private final AtomicReference<byte[]> latestFrame = new AtomicReference<>();
    private final Set<Socket> viewers = ConcurrentHashMap.newKeySet();

    private SecureChannel.Sealer sealer;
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
        goForeground(waitingText());

        try {
            sealer = new SecureChannel.Sealer(code);
        } catch (IOException e) {
            stopSelf();
            return START_NOT_STICKY;
        }

        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(resultCode, permission);
        if (projection == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        currentCode = code;
        viewerCount = 0;
        running = true;
        projection.registerCallback(new MediaProjection.Callback() {
            @Override
            public void onStop() {
                main.post(ShareService.this::stopSelf);
            }
        }, main);

        startCapture();
        startServer();
        return START_NOT_STICKY;
    }

    // ---------------------------------------------------------------- notification

    private static String waitingText() {
        return "Waiting for viewers to connect…";
    }

    private static String watchingText(int count) {
        if (count <= 0) return waitingText();
        if (count == 1) return "1 person is viewing your screen.";
        return count + " people are viewing your screen.";
    }

    private Notification buildNotification(String text) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "Screen sharing", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shown the whole time Trustlink is sharing your screen");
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
                .setContentTitle("Trustlink is sharing your screen")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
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

    /** Called on the main thread whenever viewers join or leave. */
    private void refreshViewerCount() {
        int count = viewers.size();
        viewerCount = count;
        String text = watchingText(count);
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

        // Half size keeps it fast and saves battery and Wi-Fi.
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

    /**
     * More viewers = fewer pictures per second, so the phone's Wi-Fi can keep up.
     * 1 viewer ≈ 9 per second, a full class ≈ 2–3 per second (fine for slides, notes, code).
     */
    static long frameGapFor(int viewers) {
        if (viewers <= 0) return 1000;
        if (viewers == 1) return 110;
        if (viewers <= 10) return 160;
        if (viewers <= 40) return 250;
        if (viewers <= 100) return 350;
        return 500;
    }

    static int jpegQualityFor(int viewers) {
        if (viewers <= 1) return 55;
        if (viewers <= 40) return 45;
        return 38;
    }

    private void onImageAvailable(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) return;
            int count = viewers.size();
            long now = SystemClock.uptimeMillis();
            if (now - lastFrameAt < frameGapFor(count)) return;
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
            exact.compress(Bitmap.CompressFormat.JPEG, jpegQualityFor(count), jpeg);
            if (exact != padded) exact.recycle();
            padded.recycle();

            // Lock the picture once; every viewer receives the same locked bytes.
            latestFrame.set(sealer.seal(SecureChannel.FRAME, jpeg.toByteArray()));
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

    private void startServer() {
        Thread t = new Thread(() -> {
            try {
                ServerSocket ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(SecureChannel.PORT), 256);
                serverSocket = ss;
                while (running) {
                    Socket s = ss.accept();
                    handleViewer(s);
                }
            } catch (IOException e) {
                if (running) {
                    main.post(() -> status = "Could not start sharing on this network. Stop and try again.");
                }
            }
        }, "kinet-server");
        t.start();
    }

    private void handleViewer(Socket socket) {
        Thread t = new Thread(() -> {
            boolean admitted = false;
            try {
                socket.setTcpNoDelay(true);
                socket.setSendBufferSize(256 * 1024);
                socket.setSoTimeout(15000);
                SecureChannel channel = new SecureChannel(socket.getInputStream(), socket.getOutputStream(), sealer);

                // The first message must open correctly with our code, or the phone is turned away.
                SecureChannel.Message hello = channel.receive();
                if (hello.type != SecureChannel.HELLO) throw new IOException("Not a Trustlink viewer");
                synchronized (viewers) {
                    if (viewers.size() >= MAX_VIEWERS) throw new IOException("Session is full");
                    viewers.add(socket);
                }
                admitted = true;
                socket.setSoTimeout(0);
                main.post(this::refreshViewerCount);

                Thread incoming = new Thread(() -> {
                    try {
                        while (true) {
                            SecureChannel.Message m = channel.receive();
                            // Pointer only in one-to-one help. In a class, viewers cannot draw on your screen.
                            if (m.type == SecureChannel.POINTER && m.body.length == 8 && viewers.size() == 1) {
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

                // Each viewer gets the newest picture; a slow phone simply skips pictures
                // instead of slowing everyone else down.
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
                        channel.sendSealed(frame);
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
                if (admitted) {
                    viewers.remove(socket);
                    if (running) main.post(this::refreshViewerCount);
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
        viewerCount = 0;
        status = "Not sharing.";
        main.removeCallbacks(hidePointer);

        for (Socket s : viewers) closeQuietly(s);
        viewers.clear();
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
