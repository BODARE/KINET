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
import android.graphics.PixelFormat;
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
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Keeps a meeting running in the background while the phone shares its screen or has
 * its microphone on. Android shows a notification the whole time.
 */
public class MeetingService extends Service {

    static final String ACTION_UPDATE = "app.kinet.test.MEETING_UPDATE";
    static final String ACTION_START_SHARE = "app.kinet.test.MEETING_START_SHARE";
    static final String ACTION_STOP_SHARE = "app.kinet.test.MEETING_STOP_SHARE";
    static final String ACTION_STOP_ALL = "app.kinet.test.MEETING_STOP_ALL";
    static final String ACTION_CAMERA_ON = "app.kinet.test.MEETING_CAMERA_ON";
    static final String ACTION_CAMERA_OFF = "app.kinet.test.MEETING_CAMERA_OFF";
    static final String EXTRA_RESULT_CODE = "result_code";
    static final String EXTRA_PERMISSION = "permission";

    private static final String CHANNEL_ID = "kinet_meeting";
    private static final int NOTIFICATION_ID = 8;

    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread captureThread;
    private long lastFrameAt;
    private CameraCapture camera;

    static void update(Context c) {
        c.startService(new Intent(c, MeetingService.class).setAction(ACTION_UPDATE));
    }

    static void stopAll(Context c) {
        try {
            c.startService(new Intent(c, MeetingService.class).setAction(ACTION_STOP_ALL));
        } catch (Exception ignored) {
            // Service was not running.
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        MeetingSession s = MeetingSession.current;
        String action = intent != null ? intent.getAction() : null;
        if (s == null || action == null || ACTION_STOP_ALL.equals(action)) {
            stopCamera();
            stopCapture();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        switch (action) {
            case ACTION_START_SHARE: {
                int rc = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
                Intent permission = intent.getParcelableExtra(EXTRA_PERMISSION);
                if (permission == null) break;
                goForeground(true, s.micOn, camera != null);
                MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
                projection = mpm.getMediaProjection(rc, permission);
                if (projection == null) {
                    refresh(s);
                    break;
                }
                projection.registerCallback(new MediaProjection.Callback() {
                    @Override
                    public void onStop() {
                        main.post(() -> stopSharing());
                    }
                }, main);
                startCapture(s);
                s.setSharing(true);
                break;
            }
            case ACTION_STOP_SHARE:
                stopSharing();
                break;
            case ACTION_CAMERA_ON: {
                if (camera != null) break;
                camera = new CameraCapture();
                goForeground(projection != null, s.micOn, true);
                s.setCameraOn(true);
                camera.start(this, new CameraCapture.Sink() {
                    @Override
                    public void onPicture(byte[] jpeg, Bitmap preview) {
                        MeetingSession cur = MeetingSession.current;
                        if (cur != null) cur.sendCameraPicture(jpeg, preview);
                    }

                    @Override
                    public void onCameraError(String message) {
                        main.post(() -> {
                            MeetingSession cur = MeetingSession.current;
                            if (cur != null && cur.ui != null) cur.ui.toast(message);
                            stopCamera();
                            if (cur != null) refresh(cur);
                        });
                    }
                });
                break;
            }
            case ACTION_CAMERA_OFF:
                stopCamera();
                refresh(s);
                break;
            default:
                refresh(s);
                break;
        }
        return START_NOT_STICKY;
    }

    private void stopSharing() {
        stopCapture();
        MeetingSession s = MeetingSession.current;
        if (s != null) {
            s.setSharing(false);
            refresh(s);
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private void stopCamera() {
        CameraCapture c = camera;
        camera = null;
        if (c != null) c.stop();
        MeetingSession s = MeetingSession.current;
        if (s != null && s.cameraOn) s.setCameraOn(false);
    }

    /** Keep running only while sharing, the camera or the mic is on. */
    private void refresh(MeetingSession s) {
        boolean sharing = projection != null;
        boolean cam = camera != null;
        if (!sharing && !s.micOn && !cam) {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        goForeground(sharing, s.micOn, cam);
    }

    private void goForeground(boolean sharing, boolean mic, boolean cam) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Meetings", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shown while you share your screen or your microphone is on in a meeting");
            nm.createNotificationChannel(ch);
        }
        PendingIntent open = PendingIntent.getActivity(this, 2,
                new Intent(this, MeetingActivity.class),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        StringBuilder sb = new StringBuilder();
        if (sharing) sb.append("Sharing your screen");
        if (cam) sb.append(sb.length() > 0 ? " · " : "").append("Camera on");
        if (mic) sb.append(sb.length() > 0 ? " · " : "").append("Microphone on");
        String text = sb.toString();
        Notification n = new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_kinet_small)
                .setContentTitle("Trustlink meeting")
                .setContentText(text)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .build();
        if (Build.VERSION.SDK_INT >= 30) {
            int types = 0;
            if (sharing) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
            if (mic) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            if (cam) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            startForeground(NOTIFICATION_ID, n, types);
        } else if (Build.VERSION.SDK_INT >= 29 && sharing) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(NOTIFICATION_ID, n);
        }
    }

    // ------------------------------------------------------------------ capture

    @SuppressWarnings("deprecation")
    private void startCapture(MeetingSession s) {
        WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics metrics = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(metrics);
        int width = Math.max(2, (metrics.widthPixels / 2) & ~1);
        int height = Math.max(2, (metrics.heightPixels / 2) & ~1);
        int dpi = Math.max(1, metrics.densityDpi / 2);

        captureThread = new HandlerThread("kinet-meeting-capture");
        captureThread.start();
        Handler h = new Handler(captureThread.getLooper());
        imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
        imageReader.setOnImageAvailableListener(r -> onImage(r), h);
        virtualDisplay = projection.createVirtualDisplay("kinet-meeting", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader.getSurface(), null, h);
    }

    private void onImage(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            MeetingSession s = MeetingSession.current;
            if (image == null || s == null) return;
            int people = Math.max(1, s.people.size());
            long gap = people <= 3 ? 150 : people <= 10 ? 250 : people <= 25 ? 400 : 600;
            long now = SystemClock.uptimeMillis();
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
            if (exact != padded) padded.recycle();

            ByteArrayOutputStream jpeg = new ByteArrayOutputStream(96 * 1024);
            exact.compress(Bitmap.CompressFormat.JPEG, people <= 10 ? 55 : 42, jpeg);
            s.sendFrame(jpeg.toByteArray(), exact); // exact is kept as my own preview tile
        } catch (Exception ignored) {
            // Skip this picture.
        } finally {
            if (image != null) image.close();
        }
    }

    private void stopCapture() {
        if (virtualDisplay != null) {
            virtualDisplay.release();
            virtualDisplay = null;
        }
        if (imageReader != null) {
            imageReader.close();
            imageReader = null;
        }
        MediaProjection p = projection;
        projection = null;
        if (p != null) {
            try {
                p.stop();
            } catch (Exception ignored) {
                // Already stopped.
            }
        }
        if (captureThread != null) {
            captureThread.quitSafely();
            captureThread = null;
        }
    }

    @Override
    public void onDestroy() {
        stopCamera();
        stopCapture();
        super.onDestroy();
    }
}
