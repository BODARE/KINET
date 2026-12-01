package app.kinet.test;

import java.awt.AWTException;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Rectangle;
import java.awt.Robot;
import java.awt.event.InputEvent;
import java.util.HashSet;
import java.util.Set;

import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JWindow;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;

/**
 * Lets an ALLOWED room member move this computer's mouse and type on its keyboard.
 * While someone is in control, a red bar stays on top of the screen with a Stop button.
 */
final class DeskControl {

    private Robot robot;
    private volatile int controllerId = -1;
    private JWindow banner;
    private final Set<Integer> heldKeys = new HashSet<>();
    private final Set<Integer> heldButtons = new HashSet<>();

    int controllerId() {
        return controllerId;
    }

    boolean isControlled() {
        return controllerId >= 0;
    }

    /** Called on the Swing thread after the owner clicked Allow. */
    boolean allow(int id, String name, Runnable onStop) {
        try {
            if (robot == null) robot = new Robot();
        } catch (AWTException e) {
            return false;
        }
        controllerId = id;
        showBanner(name, onStop);
        return true;
    }

    /** Called on the Swing thread when control ends for any reason. */
    void end() {
        controllerId = -1;
        releaseEverything();
        if (banner != null) {
            banner.dispose();
            banner = null;
        }
    }

    /** Runs one remote action. Only called for the allowed controller. */
    void apply(int fromId, Room.Input in) {
        if (fromId != controllerId || robot == null) return;
        Rectangle r = DeskShare.screenBounds();
        int x = r.x + Math.round(in.x * (r.width - 1));
        int y = r.y + Math.round(in.y * (r.height - 1));
        synchronized (this) {
            switch (in.action) {
                case Room.IN_MOVE:
                    robot.mouseMove(x, y);
                    break;
                case Room.IN_DOWN: {
                    robot.mouseMove(x, y);
                    int mask = buttonMask(in.code);
                    robot.mousePress(mask);
                    heldButtons.add(mask);
                    break;
                }
                case Room.IN_UP: {
                    robot.mouseMove(x, y);
                    int mask = buttonMask(in.code);
                    robot.mouseRelease(mask);
                    heldButtons.remove(mask);
                    break;
                }
                case Room.IN_CLICK:
                    robot.mouseMove(x, y);
                    robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
                    robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
                    break;
                case Room.IN_WHEEL:
                    robot.mouseWheel(Math.max(-10, Math.min(10, in.code)));
                    break;
                case Room.IN_KEY_DOWN:
                    try {
                        robot.keyPress(in.code);
                        heldKeys.add(in.code);
                    } catch (IllegalArgumentException ignored) {
                        // Key not available on this keyboard.
                    }
                    break;
                case Room.IN_KEY_UP:
                    try {
                        robot.keyRelease(in.code);
                    } catch (IllegalArgumentException ignored) {
                        // Key not available on this keyboard.
                    }
                    heldKeys.remove(in.code);
                    break;
                default:
                    break;
            }
        }
    }

    private static int buttonMask(int code) {
        if (code == 3) return InputEvent.BUTTON3_DOWN_MASK;
        if (code == 2) return InputEvent.BUTTON2_DOWN_MASK;
        return InputEvent.BUTTON1_DOWN_MASK;
    }

    /** Never leave a key or mouse button stuck down when control ends. */
    private synchronized void releaseEverything() {
        if (robot == null) return;
        for (int k : heldKeys) {
            try {
                robot.keyRelease(k);
            } catch (IllegalArgumentException ignored) {
                // Ignore.
            }
        }
        for (int b : heldButtons) robot.mouseRelease(b);
        heldKeys.clear();
        heldButtons.clear();
    }

    private void showBanner(String name, Runnable onStop) {
        if (banner != null) banner.dispose();
        JWindow w = new JWindow();
        w.setAlwaysOnTop(true);
        JPanel p = new JPanel(new BorderLayout(14, 0));
        p.setBackground(DeskApp.RED);
        p.setBorder(new EmptyBorder(8, 16, 8, 8));
        JLabel text = new JLabel(name + " is controlling this computer");
        text.setForeground(DeskApp.PAPER);
        text.setFont(DeskApp.font(Font.BOLD, 14));
        p.add(text, BorderLayout.CENTER);
        JButton stop = DeskApp.button("Stop control", DeskApp.PAPER, DeskApp.RED);
        stop.addActionListener(e -> SwingUtilities.invokeLater(onStop));
        p.add(stop, BorderLayout.EAST);
        w.setContentPane(p);
        w.pack();
        Rectangle r = DeskShare.screenBounds();
        Dimension d = w.getSize();
        w.setLocation(r.x + (r.width - d.width) / 2, r.y + 8);
        w.setVisible(true);
        banner = w;
    }
}
