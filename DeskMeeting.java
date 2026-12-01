package app.kinet.test;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;

/**
 * The meeting window: everyone's screens in a grid (the dashboard), voice, screen sharing,
 * and remote control of other Windows computers in the room (only after they click Allow).
 */
final class DeskMeeting extends JFrame implements RoomClient.Listener {

    private final String myName;
    private final String code;
    private final RoomHub hub; // null when joining someone else's meeting
    private final RoomClient client;
    private final DeskShare share = new DeskShare();
    private final DeskAudio audio = new DeskAudio();
    private final DeskControl control = new DeskControl();

    private volatile int myId = -1;
    private final Map<Integer, Room.Person> people = new LinkedHashMap<>();
    private final Map<Integer, BufferedImage> screens = new ConcurrentHashMap<>();
    private final Map<Integer, BufferedImage> cameras = new ConcurrentHashMap<>();
    private final String server;
    private final JLabel internetLabel = DeskApp.label(" ", Font.PLAIN, 12, new Color(0xC9C5E8));
    private final Set<Integer> controlling = ConcurrentHashMap.newKeySet();
    private final Map<Integer, Tile> tiles = new LinkedHashMap<>();
    private volatile int peopleCount = 1;
    private boolean leaving;
    private int focusId = -1;

    private final JPanel grid = new JPanel();
    private final CardLayout cards = new CardLayout();
    private final JPanel center = new JPanel(cards);
    private final Tile focusTile = new Tile(-1, true);
    private final JLabel focusTitle = DeskApp.label("", Font.BOLD, 16, DeskApp.PAPER);
    private final JButton controlButton = DeskApp.button("Request control", DeskApp.VIOLET, DeskApp.PAPER);
    private final JLabel countLabel = DeskApp.label("Connecting…", Font.PLAIN, 13, new Color(0xC9C5E8));
    private final JLabel toast = DeskApp.label(" ", Font.PLAIN, 13, DeskApp.TEAL);
    private final JButton micButton = DeskApp.button("Mic off", DeskApp.INK_2, DeskApp.PAPER);
    private final JButton shareButton = DeskApp.button("Share screen", DeskApp.VIOLET, DeskApp.PAPER);
    private long lastMoveSent;

    /**
     * @param host   host address on the same Wi-Fi, or null to join through the internet server
     * @param server internet server address (for joining, or for a host that allows internet joining), or null
     */
    DeskMeeting(String name, String host, String code, RoomHub hub, boolean shareNow, String server) {
        super("Trustlink meeting");
        this.myName = Room.cleanName(name);
        this.code = code;
        this.hub = hub;
        this.server = server;
        this.client = new RoomClient(this);
        setIconImages(DeskApp.logoIcons());
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                askToLeave();
            }
        });
        setSize(1180, 760);
        setMinimumSize(new Dimension(760, 520));
        setLocationRelativeTo(null);
        buildUi();
        audio.startSpeaker();
        if (host == null) {
            showToast("Connecting through the internet server… this can take up to a minute the first time.");
            client.connectViaInternet(server, code, myName, Room.KIND_WINDOWS);
        } else {
            client.connect(host, Room.PORT, code, myName, Room.KIND_WINDOWS);
        }
        if (hub != null && server != null && !server.trim().isEmpty()) openToInternet();
        if (shareNow) {
            Timer t = new Timer(1200, e -> {
                if (!share.isRunning()) toggleShare();
            });
            t.setRepeats(false);
            t.start();
        }
        new Timer(250, e -> repaintSpeaking()).start();
    }

    // ------------------------------------------------------------------ layout

    private void buildUi() {
        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(DeskApp.INK);

        // Header
        JPanel header = new JPanel(new BorderLayout(12, 0));
        header.setBackground(DeskApp.INK);
        header.setBorder(new EmptyBorder(12, 16, 12, 16));
        JPanel brand = new JPanel(new FlowLayout(FlowLayout.LEFT, 10, 0));
        brand.setOpaque(false);
        brand.add(new DeskApp.Logo(30));
        brand.add(DeskApp.label("Trustlink meeting", Font.BOLD, 17, DeskApp.PAPER));
        brand.add(countLabel);
        header.add(brand, BorderLayout.WEST);
        if (hub != null) {
            String addr = String.join("  or  ", Net.localAddresses());
            if (addr.isEmpty()) addr = "connect to Wi-Fi";
            JPanel info = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
            info.setOpaque(false);
            info.add(internetLabel);
            info.add(DeskApp.label("Code: " + code + "    Wi-Fi address: " + addr, Font.BOLD, 14, DeskApp.TEAL));
            JButton copy = DeskApp.button("Copy", DeskApp.INK_2, DeskApp.PAPER);
            final String invite = server != null && !server.trim().isEmpty()
                    ? "Join my Trustlink meeting from any network with code: " + code
                    + "  (on the same Wi-Fi you can also use address " + addr + ")"
                    : "Join my Trustlink meeting. Address: " + addr + "  Code: " + code;
            copy.addActionListener(e -> {
                Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(invite), null);
                showToast("Invite copied. Paste it to the people who should join.");
            });
            info.add(copy);
            header.add(info, BorderLayout.EAST);
        }
        root.add(header, BorderLayout.NORTH);

        // Grid (dashboard)
        grid.setBackground(DeskApp.INK);
        grid.setBorder(new EmptyBorder(8, 12, 8, 12));
        center.add(grid, "grid");

        // Focus (one screen big, with remote control)
        JPanel focus = new JPanel(new BorderLayout());
        focus.setBackground(DeskApp.INK);
        JPanel focusBar = new JPanel(new BorderLayout(10, 0));
        focusBar.setOpaque(false);
        focusBar.setBorder(new EmptyBorder(4, 12, 8, 12));
        JButton back = DeskApp.button("Back to all screens", DeskApp.INK_2, DeskApp.PAPER);
        back.addActionListener(e -> showGrid());
        focusBar.add(back, BorderLayout.WEST);
        focusTitle.setBorder(new EmptyBorder(0, 8, 0, 0));
        focusBar.add(focusTitle, BorderLayout.CENTER);
        controlButton.addActionListener(e -> onControlButton());
        focusBar.add(controlButton, BorderLayout.EAST);
        focus.add(focusBar, BorderLayout.NORTH);
        focusTile.setBorder(new EmptyBorder(0, 12, 8, 12));
        installRemoteInput(focusTile);
        focus.add(focusTile, BorderLayout.CENTER);
        center.add(focus, "focus");
        root.add(center, BorderLayout.CENTER);

        // Bottom bar
        JPanel bottom = new JPanel(new BorderLayout());
        bottom.setBackground(DeskApp.INK);
        bottom.setBorder(new EmptyBorder(10, 16, 14, 16));
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.CENTER, 12, 0));
        buttons.setOpaque(false);
        micButton.addActionListener(e -> toggleMic());
        shareButton.addActionListener(e -> toggleShare());
        JButton leave = DeskApp.button(hub != null ? "End meeting" : "Leave", DeskApp.RED, DeskApp.PAPER);
        leave.addActionListener(e -> askToLeave());
        buttons.add(micButton);
        buttons.add(shareButton);
        buttons.add(leave);
        bottom.add(buttons, BorderLayout.CENTER);
        bottom.add(toast, BorderLayout.SOUTH);
        toast.setHorizontalAlignment(JLabel.CENTER);
        toast.setBorder(new EmptyBorder(8, 0, 0, 0));
        root.add(bottom, BorderLayout.SOUTH);

        setContentPane(root);
        rebuildGrid();
    }

    private void rebuildGrid() {
        grid.removeAll();
        List<Integer> ids = new ArrayList<>(people.keySet());
        if (ids.isEmpty()) ids.add(-1);
        int n = ids.size();
        int cols = (int) Math.ceil(Math.sqrt(n));
        int rows = (int) Math.ceil(n / (double) cols);
        grid.setLayout(new GridLayout(rows, cols, 12, 12));
        Map<Integer, Tile> keep = new LinkedHashMap<>();
        for (int id : ids) {
            Tile t = tiles.get(id);
            if (t == null) t = new Tile(id, false);
            keep.put(id, t);
            grid.add(t);
        }
        tiles.clear();
        tiles.putAll(keep);
        countLabel.setText(people.isEmpty() ? "Connecting…"
                : people.size() == 1 ? "1 person" : people.size() + " people");
        grid.revalidate();
        grid.repaint();
        updateFocusBar();
    }

    private void showGrid() {
        focusId = -1;
        cards.show(center, "grid");
    }

    private void showFocus(int id) {
        if (!people.containsKey(id)) return;
        focusId = id;
        focusTile.personId = id;
        updateFocusBar();
        cards.show(center, "focus");
        focusTile.requestFocusInWindow();
        focusTile.repaint();
    }

    private void updateFocusBar() {
        if (focusId < 0) return;
        Room.Person p = people.get(focusId);
        if (p == null) {
            showGrid();
            return;
        }
        boolean me = p.id == myId;
        boolean inControl = controlling.contains(p.id);
        focusTitle.setText(p.name + (me ? " (you)" : "")
                + (inControl ? "  ·  You are controlling this computer: use your mouse and keyboard here" : ""));
        controlButton.setVisible(!me && Room.KIND_WINDOWS.equals(p.kind));
        controlButton.setText(inControl ? "Stop control" : "Request control");
        controlButton.setBackground(inControl ? DeskApp.RED : DeskApp.VIOLET);
        focusTile.setCursor(inControl ? Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR) : Cursor.getDefaultCursor());
        focusTile.repaint();
    }

    private void showToast(String text) {
        toast.setText(text);
        Timer t = new Timer(5000, e -> {
            if (text.equals(toast.getText())) toast.setText(" ");
        });
        t.setRepeats(false);
        t.start();
    }

    private void repaintSpeaking() {
        for (Tile t : tiles.values()) t.repaint();
        if (focusId >= 0) focusTile.repaint();
        if (audio.isMicOn()) micButton.setText("Mic on " + "|".repeat(Math.max(1, audio.micLevel() / 12)));
    }

    /** Lets people on other networks join with just the code. Runs in the background. */
    private void openToInternet() {
        internetLabel.setText("Internet: connecting…");
        Thread t = new Thread(() -> {
            try {
                hub.openToInternet(server, reason -> SwingUtilities.invokeLater(() -> {
                    if (leaving) return;
                    internetLabel.setText("Internet: off");
                    showToast("Internet joining stopped: " + reason);
                }));
                SwingUtilities.invokeLater(() -> {
                    internetLabel.setText("Internet: ON · anyone with the code can join");
                    internetLabel.setForeground(DeskApp.TEAL);
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> {
                    internetLabel.setText("Internet: off");
                    showToast("Could not open the meeting to the internet: " + e.getMessage()
                            + " People on the same Wi-Fi can still join.");
                });
            }
        }, "trustlink-open-internet");
        t.setDaemon(true);
        t.start();
    }

    // ------------------------------------------------------------------ buttons

    private void toggleMic() {
        if (myId < 0) return;
        if (audio.isMicOn()) {
            audio.setMic(false, null);
            micButton.setText("Mic off");
            micButton.setBackground(DeskApp.INK_2);
        } else {
            if (!audio.setMic(true, client::sendAudio)) {
                showToast("No microphone found on this computer.");
                return;
            }
            micButton.setText("Mic on");
            micButton.setBackground(DeskApp.TEAL);
            showToast("Tip: use headphones to avoid echo.");
        }
        client.sendState(share.isRunning(), audio.isMicOn(), false);
    }

    private void toggleShare() {
        if (myId < 0) return;
        if (share.isRunning()) {
            stopSharing();
            return;
        }
        try {
            share.start(() -> peopleCount, (preview, jpeg) -> {
                screens.put(myId, preview);
                client.sendScreen(jpeg);
                SwingUtilities.invokeLater(() -> repaintPerson(myId));
            });
        } catch (Exception e) {
            showToast("Could not capture this screen.");
            return;
        }
        shareButton.setText("Stop sharing");
        shareButton.setBackground(DeskApp.RED);
        client.sendState(true, audio.isMicOn(), false);
        showToast("Everyone in the meeting can now see your screen.");
    }

    private void stopSharing() {
        share.stop();
        screens.remove(myId);
        shareButton.setText("Share screen");
        shareButton.setBackground(DeskApp.VIOLET);
        client.sendState(false, audio.isMicOn(), false);
        if (control.isControlled()) stopBeingControlled();
        repaintPerson(myId);
    }

    private void onControlButton() {
        if (focusId < 0) return;
        int target = focusId;
        if (controlling.contains(target)) {
            controlling.remove(target);
            client.endControl(target);
            updateFocusBar();
            return;
        }
        Room.Person p = people.get(target);
        if (p == null) return;
        client.requestControl(target);
        showToast("Asked " + p.name + " for control. Waiting for them to click Allow…");
    }

    private void stopBeingControlled() {
        int c = control.controllerId();
        control.end();
        if (c >= 0) client.endControl(c);
        showToast("Remote control stopped.");
    }

    private void askToLeave() {
        if (leaving) return;
        String msg = hub != null
                ? "End the meeting for everyone?"
                : "Leave this meeting?";
        int r = JOptionPane.showConfirmDialog(this, msg, "Trustlink", JOptionPane.YES_NO_OPTION);
        if (r == JOptionPane.YES_OPTION) leave();
    }

    private void leave() {
        leaving = true;
        share.stop();
        audio.stop();
        control.end();
        client.leave();
        if (hub != null) hub.stop();
        dispose();
        new DeskApp.StartWindow(myName).setVisible(true);
    }

    // ------------------------------------------------------------------ remote input (I control someone)

    private void installRemoteInput(Tile tile) {
        tile.setFocusable(true);
        tile.setFocusTraversalKeysEnabled(false);
        MouseAdapter mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                tile.requestFocusInWindow();
                sendMouse(Room.IN_DOWN, e, buttonCode(e));
            }

            @Override
            public void mouseReleased(MouseEvent e) {
                sendMouse(Room.IN_UP, e, buttonCode(e));
            }

            @Override
            public void mouseMoved(MouseEvent e) {
                long now = System.currentTimeMillis();
                if (now - lastMoveSent < 30) return;
                lastMoveSent = now;
                sendMouse(Room.IN_MOVE, e, 0);
            }

            @Override
            public void mouseDragged(MouseEvent e) {
                mouseMoved(e);
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent e) {
                if (!controlling.contains(focusId)) return;
                client.sendInput(focusId, new Room.Input(Room.IN_WHEEL, 0, 0, e.getWheelRotation()));
            }
        };
        tile.addMouseListener(mouse);
        tile.addMouseMotionListener(mouse);
        tile.addMouseWheelListener(mouse);
        tile.addKeyListener(new KeyAdapter() {
            @Override
            public void keyPressed(KeyEvent e) {
                if (!controlling.contains(focusId)) return;
                client.sendInput(focusId, new Room.Input(Room.IN_KEY_DOWN, 0, 0, e.getKeyCode()));
                e.consume();
            }

            @Override
            public void keyReleased(KeyEvent e) {
                if (!controlling.contains(focusId)) return;
                client.sendInput(focusId, new Room.Input(Room.IN_KEY_UP, 0, 0, e.getKeyCode()));
                e.consume();
            }
        });
    }

    private static int buttonCode(MouseEvent e) {
        if (SwingUtilities.isRightMouseButton(e)) return 3;
        if (SwingUtilities.isMiddleMouseButton(e)) return 2;
        return 1;
    }

    private void sendMouse(byte action, MouseEvent e, int button) {
        if (focusId < 0 || !controlling.contains(focusId)) return;
        float[] p = focusTile.toScreen(e.getX(), e.getY());
        if (p == null) return;
        client.sendInput(focusId, new Room.Input(action, p[0], p[1], button));
    }

    // ------------------------------------------------------------------ room events (background thread)

    @Override
    public void onJoined(int id) {
        SwingUtilities.invokeLater(() -> {
            myId = id;
            client.sendState(share.isRunning(), audio.isMicOn(), false);
            showToast(hub != null
                    ? "Meeting started. Click Copy and send the invite to the people who should join."
                    : "You joined the meeting.");
        });
    }

    @Override
    public void onRoster(List<Room.Person> list) {
        SwingUtilities.invokeLater(() -> {
            Map<Integer, Room.Person> before = new LinkedHashMap<>(people);
            people.clear();
            for (Room.Person p : list) people.put(p.id, p);
            peopleCount = people.size();
            for (Integer gone : before.keySet()) {
                if (!people.containsKey(gone)) {
                    screens.remove(gone);
                    cameras.remove(gone);
                    audio.mixer.forget(gone);
                    controlling.remove(gone);
                }
            }
            for (Room.Person p : list) {
                if (!p.sharing && p.id != myId) screens.remove(p.id);
                if (!p.cameraOn) cameras.remove(p.id);
                if (!p.canBeControlled()) controlling.remove(p.id);
            }
            rebuildGrid();
        });
    }

    @Override
    public void onScreen(int fromId, byte[] jpeg) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(jpeg));
            if (img == null) return;
            screens.put(fromId, img);
            SwingUtilities.invokeLater(() -> repaintPerson(fromId));
        } catch (Exception ignored) {
            // Damaged picture: skip.
        }
    }

    private void repaintPerson(int id) {
        Tile t = tiles.get(id);
        if (t != null) t.repaint();
        if (focusId == id) focusTile.repaint();
    }

    @Override
    public void onCamera(int fromId, byte[] jpeg) {
        try {
            BufferedImage img = ImageIO.read(new ByteArrayInputStream(jpeg));
            if (img == null) return;
            cameras.put(fromId, img);
            SwingUtilities.invokeLater(() -> repaintPerson(fromId));
        } catch (Exception ignored) {
            // Damaged picture: skip.
        }
    }

    @Override
    public void onAudio(int fromId, byte[] pcm) {
        audio.mixer.add(fromId, pcm);
    }

    @Override
    public void onControlRequest(int fromId) {
        SwingUtilities.invokeLater(() -> {
            Room.Person p = people.get(fromId);
            String who = p != null ? p.name : "Someone";
            Object[] options = {"Allow", "Deny"};
            int r = JOptionPane.showOptionDialog(this,
                    who + " wants to control this computer (mouse and keyboard).\n\n"
                            + "Only allow people you know and trust. You can stop at any time\n"
                            + "with the red Stop control bar at the top of your screen.",
                    "Trustlink: remote control request", JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE,
                    null, options, options[1]);
            if (r != 0) {
                client.replyControl(fromId, false);
                return;
            }
            if (!share.isRunning()) toggleShare();
            if (!share.isRunning() || !control.allow(fromId, who, this::stopBeingControlled)) {
                client.replyControl(fromId, false);
                showToast("Could not turn on remote control on this computer.");
                return;
            }
            client.replyControl(fromId, true);
            showToast(who + " is now controlling this computer.");
        });
    }

    @Override
    public void onControlReply(int targetId, boolean allowed) {
        SwingUtilities.invokeLater(() -> {
            Room.Person p = people.get(targetId);
            String who = p != null ? p.name : "The computer";
            if (allowed) {
                controlling.add(targetId);
                showFocus(targetId);
                showToast("You are controlling " + who + ". Click on their screen and type as normal.");
            } else {
                showToast(who + " did not allow control.");
            }
            updateFocusBar();
        });
    }

    @Override
    public void onInput(int fromId, Room.Input input) {
        control.apply(fromId, input);
    }

    @Override
    public void onControlEnded(int otherId) {
        SwingUtilities.invokeLater(() -> {
            if (control.controllerId() == otherId) {
                control.end();
                showToast("Remote control ended.");
            }
            if (controlling.remove(otherId)) {
                Room.Person p = people.get(otherId);
                showToast("Control of " + (p != null ? p.name : "that computer") + " ended.");
            }
            updateFocusBar();
        });
    }

    @Override
    public void onClosed(String reason) {
        SwingUtilities.invokeLater(() -> {
            if (leaving) return;
            leaving = true;
            share.stop();
            audio.stop();
            control.end();
            if (hub != null) hub.stop();
            JOptionPane.showMessageDialog(this, reason, "Trustlink", JOptionPane.INFORMATION_MESSAGE);
            dispose();
            new DeskApp.StartWindow(myName).setVisible(true);
        });
    }

    // ------------------------------------------------------------------ one screen tile

    private final class Tile extends JComponent {
        int personId;
        final boolean big;
        private Rectangle imageRect;

        Tile(int personId, boolean big) {
            this.personId = personId;
            this.big = big;
            setPreferredSize(new Dimension(320, 200));
            if (!big) {
                setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
                addMouseListener(new MouseAdapter() {
                    @Override
                    public void mouseClicked(MouseEvent e) {
                        showFocus(Tile.this.personId);
                    }
                });
            }
        }

        /** Converts a point on this tile to 0..1 on the shared screen, or null if outside it. */
        float[] toScreen(int x, int y) {
            Rectangle r = imageRect;
            if (r == null || r.width <= 0 || r.height <= 0) return null;
            float nx = (x - r.x) / (float) r.width;
            float ny = (y - r.y) / (float) r.height;
            if (nx < 0 || nx > 1 || ny < 0 || ny > 1) return null;
            return new float[]{nx, ny};
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = (Graphics2D) g0.create();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            int pad = big ? 12 : 0;
            int w = getWidth() - pad * 2;
            int h = getHeight() - (big ? 8 : 0);
            g.translate(pad, 0);
            RoundRectangle2D box = new RoundRectangle2D.Float(0, 0, w - 1, h - 1, 22, 22);
            g.setColor(DeskApp.INK_2);
            g.fill(box);

            Room.Person p = people.get(personId);
            BufferedImage img = screens.get(personId);
            BufferedImage cam = cameras.get(personId);
            boolean camOnly = img == null && cam != null;
            if (camOnly) img = cam;
            if (img != null) {
                double k = Math.min((w - 16) / (double) img.getWidth(), (h - 16) / (double) img.getHeight());
                int iw = (int) (img.getWidth() * k);
                int ih = (int) (img.getHeight() * k);
                int ix = (w - iw) / 2;
                int iy = (h - ih) / 2;
                g.drawImage(img, ix, iy, iw, ih, null);
                imageRect = camOnly ? null : new Rectangle(ix + pad, iy, iw, ih);
                if (!camOnly && cam != null) {
                    // Camera as a small picture in the corner of the shared screen.
                    int cw = Math.max(80, (int) (w * (big ? 0.22 : 0.3)));
                    int ch = (int) (cw * cam.getHeight() / (double) cam.getWidth());
                    int cx = w - cw - 12;
                    int cy = h - ch - 44;
                    g.drawImage(cam, cx, cy, cw, ch, null);
                    g.setColor(DeskApp.PAPER);
                    g.setStroke(new BasicStroke(2f));
                    g.drawRect(cx, cy, cw, ch);
                }
            } else {
                imageRect = null;
                String initials = initials(p != null ? p.name : "…");
                int d = Math.min(Math.min(w, h) / 3, 120);
                g.setColor(DeskApp.VIOLET);
                g.fillOval((w - d) / 2, (h - d) / 2 - 10, d, d);
                g.setColor(DeskApp.PAPER);
                g.setFont(DeskApp.font(Font.BOLD, Math.max(14, d / 3)));
                FontMetrics fm = g.getFontMetrics();
                g.drawString(initials, (w - fm.stringWidth(initials)) / 2,
                        (h - d) / 2 - 10 + (d + fm.getAscent() - fm.getDescent()) / 2);
                if (p != null) {
                    g.setFont(DeskApp.font(Font.PLAIN, 12));
                    g.setColor(new Color(0xC9C5E8));
                    String s = p.id == myId ? "Click Share screen to show your screen" : "Not sharing a screen";
                    fm = g.getFontMetrics();
                    g.drawString(s, (w - fm.stringWidth(s)) / 2, (h + d) / 2 + 14);
                }
            }

            if (p != null) {
                boolean speaking = audio.mixer.isSpeaking(p.id) || (p.id == myId && audio.micLevel() > 8);
                boolean iControl = controlling.contains(p.id);
                boolean controlsMe = control.controllerId() == p.id;
                Color ring = iControl ? DeskApp.VIOLET : controlsMe ? DeskApp.RED : speaking ? DeskApp.TEAL : null;
                if (ring != null) {
                    g.setColor(ring);
                    g.setStroke(new BasicStroke(3.5f));
                    g.draw(new RoundRectangle2D.Float(1.5f, 1.5f, w - 4, h - 4, 22, 22));
                }
                String label = p.name + (p.id == myId ? " (you)" : "")
                        + (Room.KIND_WINDOWS.equals(p.kind) ? " · PC" : " · Phone");
                chip(g, label, 10, h - 34, new Color(20, 17, 46, 210), DeskApp.PAPER);
                int x = w - 10;
                if (p.sharing) x = chipRight(g, "LIVE", x, 10, DeskApp.TEAL, DeskApp.INK);
                if (p.cameraOn) x = chipRight(g, "Camera", x, 10, DeskApp.VIOLET, DeskApp.PAPER);
                x = chipRight(g, p.micOn ? "Mic on" : "Muted", x, 10,
                        p.micOn ? new Color(20, 17, 46, 210) : new Color(90, 30, 30, 210), DeskApp.PAPER);
                if (iControl) chipRight(g, "You control", x, 10, DeskApp.VIOLET, DeskApp.PAPER);
                if (controlsMe) chipRight(g, "Controls you", x, 10, DeskApp.RED, DeskApp.PAPER);
            }
            g.dispose();
        }

        private void chip(Graphics2D g, String s, int x, int y, Color bg, Color fg) {
            g.setFont(DeskApp.font(Font.BOLD, 12));
            FontMetrics fm = g.getFontMetrics();
            int w = fm.stringWidth(s) + 16;
            g.setColor(bg);
            g.fill(new RoundRectangle2D.Float(x, y, w, 24, 12, 12));
            g.setColor(fg);
            g.drawString(s, x + 8, y + 16);
        }

        private int chipRight(Graphics2D g, String s, int right, int y, Color bg, Color fg) {
            g.setFont(DeskApp.font(Font.BOLD, 12));
            int w = g.getFontMetrics().stringWidth(s) + 16;
            chip(g, s, right - w, y, bg, fg);
            return right - w - 6;
        }
    }

    private static String initials(String name) {
        String[] parts = name.trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (!part.isEmpty() && sb.length() < 2) sb.append(Character.toUpperCase(part.charAt(0)));
        }
        return sb.length() == 0 ? "?" : sb.toString();
    }
}
