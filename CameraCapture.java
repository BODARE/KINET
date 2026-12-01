package app.kinet.test;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.Matrix;
import android.graphics.Rect;
import android.graphics.YuvImage;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Size;
import android.view.Surface;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.Collections;

/**
 * Takes small pictures from the front camera (about 4 a second) while the camera is on.
 * Pictures go only to the meeting; nothing is saved on the phone.
 */
final class CameraCapture {

    interface Sink {
        void onPicture(byte[] jpeg, Bitmap preview);

        void onCameraError(String message);
    }

    private static final long GAP_MS = 250;
    private static final int TARGET_WIDTH = 640;

    private HandlerThread thread;
    private Handler handler;
    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader reader;
    private int rotation;
    private boolean front;
    private long lastAt;
    private volatile boolean running;

    /** Needs the camera permission already granted. */
    void start(Context context, Sink sink) {
        if (running) return;
        running = true;
        thread = new HandlerThread("trustlink-camera");
        thread.start();
        handler = new Handler(thread.getLooper());
        handler.post(() -> open(context, sink));
    }

    private void open(Context context, Sink sink) {
        try {
            CameraManager cm = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            String chosen = null;
            for (String id : cm.getCameraIdList()) {
                Integer facing = cm.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING);
                if (facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT) {
                    chosen = id;
                    break;
                }
                if (chosen == null) chosen = id;
            }
            if (chosen == null) {
                sink.onCameraError("No camera found on this phone.");
                return;
            }
            CameraCharacteristics cc = cm.getCameraCharacteristics(chosen);
            Integer orientation = cc.get(CameraCharacteristics.SENSOR_ORIENTATION);
            Integer facing = cc.get(CameraCharacteristics.LENS_FACING);
            rotation = orientation != null ? orientation : 0;
            front = facing != null && facing == CameraCharacteristics.LENS_FACING_FRONT;

            Size size = new Size(640, 480);
            StreamConfigurationMap map = cc.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
            if (map != null) {
                Size[] sizes = map.getOutputSizes(ImageFormat.YUV_420_888);
                if (sizes != null) size = pickSize(sizes);
            }
            reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 2);
            reader.setOnImageAvailableListener(r -> onImage(r, sink), handler);

            cm.openCamera(chosen, new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    if (!running) {
                        camera.close();
                        return;
                    }
                    device = camera;
                    startSession(sink);
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    camera.close();
                    device = null;
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    camera.close();
                    device = null;
                    sink.onCameraError("The camera is busy or not available.");
                }
            }, handler);
        } catch (SecurityException e) {
            sink.onCameraError("Camera permission is needed.");
        } catch (Exception e) {
            sink.onCameraError("Could not start the camera.");
        }
    }

    /** A size close to 640 px wide, so pictures stay small and fast. */
    private static Size pickSize(Size[] sizes) {
        Size best = sizes[0];
        int bestScore = Integer.MAX_VALUE;
        for (Size s : sizes) {
            int score = Math.abs(s.getWidth() - TARGET_WIDTH) + (s.getWidth() < 320 ? 10000 : 0);
            if (score < bestScore) {
                best = s;
                bestScore = score;
            }
        }
        return best;
    }

    @SuppressWarnings("deprecation")
    private void startSession(Sink sink) {
        try {
            Surface surface = reader.getSurface();
            device.createCaptureSession(Collections.singletonList(surface), new CameraCaptureSession.StateCallback() {
                @Override
                public void onConfigured(CameraCaptureSession s) {
                    session = s;
                    try {
                        CaptureRequest.Builder b = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
                        b.addTarget(surface);
                        s.setRepeatingRequest(b.build(), null, handler);
                    } catch (Exception e) {
                        sink.onCameraError("Could not start the camera.");
                    }
                }

                @Override
                public void onConfigureFailed(CameraCaptureSession s) {
                    sink.onCameraError("Could not start the camera.");
                }
            }, handler);
        } catch (Exception e) {
            sink.onCameraError("Could not start the camera.");
        }
    }

    private void onImage(ImageReader r, Sink sink) {
        Image image = null;
        try {
            image = r.acquireLatestImage();
            if (image == null) return;
            long now = SystemClock.uptimeMillis();
            if (now - lastAt < GAP_MS) return;
            lastAt = now;
            int w = image.getWidth();
            int h = image.getHeight();
            byte[] nv21 = toNv21(image);
            image.close();
            image = null;

            ByteArrayOutputStream first = new ByteArrayOutputStream(64 * 1024);
            new YuvImage(nv21, ImageFormat.NV21, w, h, null).compressToJpeg(new Rect(0, 0, w, h), 70, first);
            Bitmap raw = BitmapFactory.decodeByteArray(first.toByteArray(), 0, first.size());
            if (raw == null) return;
            Matrix m = new Matrix();
            m.postRotate(rotation); // upright when the phone is held normally (portrait)
            if (front) m.postScale(-1, 1); // mirror, like looking in a mirror
            Bitmap upright = Bitmap.createBitmap(raw, 0, 0, raw.getWidth(), raw.getHeight(), m, true);
            if (upright != raw) raw.recycle();
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream(48 * 1024);
            upright.compress(Bitmap.CompressFormat.JPEG, 55, jpeg);
            sink.onPicture(jpeg.toByteArray(), upright);
        } catch (Exception ignored) {
            // Skip this picture.
        } finally {
            if (image != null) image.close();
        }
    }

    /** Camera pictures come in three planes (Y, U, V); JPEG conversion needs them interleaved (NV21). */
    private static byte[] toNv21(Image image) {
        int w = image.getWidth();
        int h = image.getHeight();
        byte[] out = new byte[w * h * 3 / 2];
        Image.Plane[] planes = image.getPlanes();
        ByteBuffer y = planes[0].getBuffer();
        int yRow = planes[0].getRowStride();
        int yPix = planes[0].getPixelStride();
        int pos = 0;
        for (int row = 0; row < h; row++) {
            int base = row * yRow;
            for (int col = 0; col < w; col++) out[pos++] = y.get(base + col * yPix);
        }
        ByteBuffer u = planes[1].getBuffer();
        ByteBuffer v = planes[2].getBuffer();
        int uvRow = planes[1].getRowStride();
        int uvPix = planes[1].getPixelStride();
        for (int row = 0; row < h / 2; row++) {
            int base = row * uvRow;
            for (int col = 0; col < w / 2; col++) {
                int i = base + col * uvPix;
                out[pos++] = v.get(i);
                out[pos++] = u.get(i);
            }
        }
        return out;
    }

    void stop() {
        running = false;
        Handler h = handler;
        if (h == null) return;
        h.post(() -> {
            try {
                if (session != null) session.close();
            } catch (Exception ignored) {
                // Already closed.
            }
            session = null;
            if (device != null) device.close();
            device = null;
            if (reader != null) reader.close();
            reader = null;
            thread.quitSafely();
        });
    }
}
