package app.kinet.test;

import java.awt.AWTException;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.GraphicsEnvironment;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.PointerInfo;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Robot;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.function.IntSupplier;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;

/** Captures this computer's main screen, a few pictures per second, while sharing is on. */
final class DeskShare {

    interface Sink {
        void onFrame(BufferedImage preview, byte[] jpeg);
    }

    private static final int MAX_WIDTH = 1280;

    private volatile boolean running;
    private Thread thread;

    boolean isRunning() {
        return running;
    }

    static Rectangle screenBounds() {
        return GraphicsEnvironment.getLocalGraphicsEnvironment()
                .getDefaultScreenDevice().getDefaultConfiguration().getBounds();
    }

    /** Fewer pictures per second when the room is big, so Wi-Fi keeps up. */
    static long gapFor(int people) {
        if (people <= 3) return 150;
        if (people <= 10) return 250;
        if (people <= 25) return 400;
        return 600;
    }

    static float qualityFor(int people) {
        return people <= 10 ? 0.6f : 0.45f;
    }

    void start(IntSupplier peopleInRoom, Sink sink) throws AWTException {
        if (running) return;
        Robot robot = new Robot();
        running = true;
        thread = new Thread(() -> {
            while (running) {
                long started = System.currentTimeMillis();
                int people = Math.max(1, peopleInRoom.getAsInt());
                try {
                    Rectangle bounds = screenBounds();
                    BufferedImage shot = robot.createScreenCapture(bounds);
                    BufferedImage frame = scale(shot, bounds);
                    sink.onFrame(frame, jpeg(frame, qualityFor(people)));
                } catch (Exception ignored) {
                    // Skip this picture.
                }
                long wait = gapFor(people) - (System.currentTimeMillis() - started);
                if (wait > 0) {
                    try {
                        Thread.sleep(wait);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }
        }, "kinet-desk-share");
        thread.setDaemon(true);
        thread.start();
    }

    void stop() {
        running = false;
        Thread t = thread;
        if (t != null) t.interrupt();
    }

    /** Shrinks to at most 1280 px wide and draws the mouse pointer, which screen capture leaves out. */
    private static BufferedImage scale(BufferedImage shot, Rectangle bounds) {
        int w = shot.getWidth();
        int h = shot.getHeight();
        double k = w > MAX_WIDTH ? MAX_WIDTH / (double) w : 1.0;
        int tw = Math.max(1, (int) Math.round(w * k));
        int th = Math.max(1, (int) Math.round(h * k));
        BufferedImage out = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.drawImage(shot, 0, 0, tw, th, null);
        PointerInfo pi = MouseInfo.getPointerInfo();
        if (pi != null) {
            Point p = pi.getLocation();
            if (bounds.contains(p)) {
                int x = (int) Math.round((p.x - bounds.x) * (tw / (double) bounds.width));
                int y = (int) Math.round((p.y - bounds.y) * (th / (double) bounds.height));
                g.setColor(new Color(0x13, 0xC2, 0xB3, 170));
                g.fillOval(x - 9, y - 9, 18, 18);
                g.setColor(Color.WHITE);
                g.setStroke(new BasicStroke(2f));
                g.drawOval(x - 9, y - 9, 18, 18);
            }
        }
        g.dispose();
        return out;
    }

    static byte[] jpeg(BufferedImage img, float quality) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        ImageWriter writer = writers.next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream(128 * 1024);
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            ImageWriteParam p = writer.getDefaultWriteParam();
            p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            p.setCompressionQuality(quality);
            writer.write(null, new IIOImage(img, null, null), p);
        } finally {
            writer.dispose();
        }
        return bytes.toByteArray();
    }
}
