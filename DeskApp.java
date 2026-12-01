package app.kinet.test;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.prefs.Preferences;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.UIManager;
import javax.swing.border.EmptyBorder;

/**
 * Kinet for Windows: start screen. Host a meeting or join one.
 *
 * Test/automation arguments (optional):
 *   --name "Lab PC"  --host  [--share]
 *   --name "Lab PC"  --join 192.168.1.5 K7PQM-4XWRT  [--share]
 */
public final class DeskApp {

    static final Color VIOLET = new Color(0x5B3DF5);
    static final Color TEAL = new Color(0x13C2B3);
    static final Color INK = new Color(0x14112E);
    static final Color INK_2 = new Color(0x1D1942);
    static final Color PAPER = new Color(0xF7F6FB);
    static final Color SOFT = new Color(0xECEAF6);
    static final Color MUTED = new Color(0x4B4766);
    static final Color RED = new Color(0xD93A3A);

    /** Address of the Trustlink internet server; set once in the start window and remembered. */
    static final String DEFAULT_SERVER = "";

    private DeskApp() {
    }

    static String savedServer() {
        try {
            return Preferences.userNodeForPackage(DeskApp.class).get("server", DEFAULT_SERVER);
        } catch (Exception e) {
            return DEFAULT_SERVER;
        }
    }

    static void saveServer(String server) {
        try {
            Preferences.userNodeForPackage(DeskApp.class).put("server", server == null ? "" : server.trim());
        } catch (Exception ignored) {
            // Not saved; will ask again next time.
        }
    }

    public static void main(String[] args) {
        String name = System.getProperty("user.name", "Computer");
        String mode = null;
        String joinHost = null;
        String joinCode = null;
        boolean share = false;
        boolean internet = false;
        String server = savedServer();
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--server":
                    if (i + 1 < args.length) server = args[++i];
                    break;
                case "--internet":
                    internet = true;
                    break;
                case "--join-internet":
                    mode = "join";
                    joinHost = "";
                    if (i + 1 < args.length) joinCode = args[++i];
                    break;
                case "--name":
                    if (i + 1 < args.length) name = args[++i];
                    break;
                case "--host":
                    mode = "host";
                    break;
                case "--join":
                    mode = "join";
                    if (i + 2 < args.length) {
                        joinHost = args[++i];
                        joinCode = args[++i];
                    }
                    break;
                case "--share":
                    share = true;
                    break;
                default:
                    break;
            }
        }
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (Exception ignored) {
            // Default look is fine.
        }
        final String fName = name;
        final String fMode = mode;
        final String fHost = joinHost;
        final String fCode = joinCode;
        final boolean fShare = share;
        final boolean fInternet = internet;
        final String fServer = server;
        SwingUtilities.invokeLater(() -> {
            if ("host".equals(fMode)) {
                startHost(null, fName, fShare, fInternet, fServer);
            } else if ("join".equals(fMode) && fHost != null) {
                startJoin(null, fName, fHost, fCode, fShare, fServer);
            } else {
                new StartWindow(fName).setVisible(true);
            }
        });
    }

    static void startHost(JFrame from, String name, boolean shareNow, boolean internet, String server) {
        String code = SecureChannel.newCode();
        RoomHub hub;
        try {
            hub = new RoomHub(code);
            hub.start(Room.PORT);
        } catch (Exception e) {
            JOptionPane.showMessageDialog(from,
                    "Could not start a meeting on this computer.\n"
                            + "Another Trustlink meeting may already be running.\n\n" + e.getMessage(),
                    "Trustlink", JOptionPane.ERROR_MESSAGE);
            return;
        }
        System.out.println("KINET HOST CODE " + code);
        System.out.println("KINET HOST ADDRESS " + String.join(", ", Net.localAddresses()));
        if (from != null) from.dispose();
        new DeskMeeting(name, "127.0.0.1", code, hub, shareNow, internet ? server : null).setVisible(true);
    }

    /** An empty host address means: join through the internet server with just the code. */
    static void startJoin(JFrame from, String name, String host, String code, boolean shareNow, String server) {
        if (from != null) from.dispose();
        boolean viaInternet = host == null || host.trim().isEmpty();
        new DeskMeeting(name, viaInternet ? null : host.trim(), code, null, shareNow, viaInternet ? server : null)
                .setVisible(true);
    }

    // ------------------------------------------------------------------ shared look

    static Font font(int style, int size) {
        return new Font("Segoe UI", style, size);
    }

    static JButton button(String text, Color bg, Color fg) {
        JButton b = new JButton(text) {
            @Override
            protected void paintComponent(Graphics g) {
                Graphics2D g2 = (Graphics2D) g.create();
                g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                Color c = getBackground();
                if (getModel().isPressed()) c = c.darker();
                else if (getModel().isRollover()) c = blend(c, Color.WHITE, 0.08f);
                if (!isEnabled()) c = blend(c, Color.GRAY, 0.5f);
                g2.setColor(c);
                g2.fill(new RoundRectangle2D.Float(0, 0, getWidth(), getHeight(), 16, 16));
                g2.dispose();
                super.paintComponent(g);
            }
        };
        b.setBackground(bg);
        b.setForeground(fg);
        b.setFont(font(Font.BOLD, 14));
        b.setContentAreaFilled(false);
        b.setBorderPainted(false);
        b.setFocusPainted(false);
        b.setOpaque(false);
        b.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
        b.setBorder(new EmptyBorder(10, 18, 10, 18));
        return b;
    }

    static Color blend(Color a, Color b, float t) {
        return new Color(
                Math.round(a.getRed() * (1 - t) + b.getRed() * t),
                Math.round(a.getGreen() * (1 - t) + b.getGreen() * t),
                Math.round(a.getBlue() * (1 - t) + b.getBlue() * t));
    }

    static JTextField field(String placeholder) {
        JTextField f = new JTextField();
        f.setFont(font(Font.PLAIN, 15));
        f.setToolTipText(placeholder);
        f.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(new Color(0xD8D4EC), 1, true),
                new EmptyBorder(8, 10, 8, 10)));
        f.setMaximumSize(new Dimension(Integer.MAX_VALUE, 42));
        return f;
    }

    static JLabel label(String text, int style, int size, Color color) {
        JLabel l = new JLabel(text);
        l.setFont(font(style, size));
        l.setForeground(color);
        return l;
    }

    /** The Kinet logo: violet rounded square, white K, teal "live" dot. */
    static final class Logo extends JComponent {
        private final int size;

        Logo(int size) {
            this.size = size;
            setPreferredSize(new Dimension(size, size));
            setMaximumSize(new Dimension(size, size));
        }

        @Override
        protected void paintComponent(Graphics g) {
            paintLogo((Graphics2D) g, size);
        }
    }

    static void paintLogo(Graphics2D g0, int size) {
        Graphics2D g = (Graphics2D) g0.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        float s = size / 200f;
        g.scale(s, s);
        // Trustlink logo: violet tile, white shield (trust), two linked rings (connection).
        g.setColor(VIOLET);
        g.fill(new RoundRectangle2D.Float(0, 0, 200, 200, 96, 96));
        Path2D shield = new Path2D.Float();
        shield.moveTo(100, 28);
        shield.lineTo(154, 46);
        shield.lineTo(154, 96);
        shield.curveTo(154, 132, 131, 158, 100, 174);
        shield.curveTo(69, 158, 46, 132, 46, 96);
        shield.lineTo(46, 46);
        shield.closePath();
        g.setColor(PAPER);
        g.fill(shield);
        g.setStroke(new BasicStroke(9));
        g.setColor(VIOLET);
        g.draw(new Ellipse2D.Float(66, 84, 40, 40));
        g.setColor(TEAL);
        g.draw(new Ellipse2D.Float(94, 84, 40, 40));
        g.dispose();
    }

    static List<BufferedImage> logoIcons() {
        List<BufferedImage> icons = new ArrayList<>();
        for (int size : new int[]{16, 32, 48, 64, 128}) {
            BufferedImage img = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = img.createGraphics();
            paintLogo(g, size);
            g.dispose();
            icons.add(img);
        }
        return icons;
    }

    // ------------------------------------------------------------------ start window

    static final class StartWindow extends JFrame {

        StartWindow(String defaultName) {
            super("Trustlink");
            setIconImages(logoIcons());
            setDefaultCloseOperation(EXIT_ON_CLOSE);
            setSize(460, 820);
            setLocationRelativeTo(null);

            JPanel root = new JPanel();
            root.setBackground(PAPER);
            root.setBorder(new EmptyBorder(28, 32, 24, 32));
            root.setLayout(new BoxLayout(root, BoxLayout.Y_AXIS));

            Logo logo = new Logo(84);
            logo.setAlignmentX(0.5f);
            root.add(logo);
            root.add(Box.createVerticalStrut(12));
            JLabel title = label("Trustlink", Font.BOLD, 34, INK);
            title.setAlignmentX(0.5f);
            root.add(title);
            JLabel tag = label("Secure collaboration across every device · v0.3", Font.PLAIN, 14, MUTED);
            tag.setAlignmentX(0.5f);
            root.add(tag);
            root.add(Box.createVerticalStrut(22));

            root.add(left(label("Your name", Font.BOLD, 13, VIOLET)));
            JTextField name = field("Your name");
            name.setText(defaultName);
            root.add(name);
            root.add(Box.createVerticalStrut(18));

            root.add(left(label("Internet server (for joining from any network)", Font.PLAIN, 12, MUTED)));
            JTextField server = field("e.g. trustlink-relay.onrender.com");
            server.setText(savedServer());
            root.add(server);
            root.add(Box.createVerticalStrut(14));

            JCheckBox internet = new JCheckBox("Let people join from any network (4G, other Wi-Fi)");
            internet.setOpaque(false);
            internet.setFont(font(Font.PLAIN, 13));
            internet.setForeground(INK);
            internet.setSelected(!savedServer().isEmpty());
            root.add(left(internet));
            root.add(Box.createVerticalStrut(6));
            JButton host = button("Host a meeting", VIOLET, PAPER);
            host.setAlignmentX(0.5f);
            host.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
            host.addActionListener(e -> {
                String srv = server.getText().trim();
                if (internet.isSelected() && srv.isEmpty()) {
                    JOptionPane.showMessageDialog(this,
                            "Type the internet server address first, or untick \"any network\".",
                            "Trustlink", JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
                saveServer(srv);
                startHost(this, name.getText(), false, internet.isSelected(), srv);
            });
            root.add(host);
            root.add(Box.createVerticalStrut(22));

            root.add(left(label("Join a meeting", Font.BOLD, 13, VIOLET)));
            JTextField address = field("Host address, e.g. 192.168.1.5");
            root.add(left(label("Host address: only on the same Wi-Fi (leave empty for any network)", Font.PLAIN, 12, MUTED)));
            root.add(address);
            root.add(Box.createVerticalStrut(6));
            root.add(left(label("Room code", Font.PLAIN, 12, MUTED)));
            JTextField code = field("Room code, e.g. K7PQM-4XWRT");
            root.add(code);
            root.add(Box.createVerticalStrut(10));
            JButton join = button("Join meeting", SOFT, VIOLET);
            join.setAlignmentX(0.5f);
            join.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
            join.addActionListener(e -> {
                String a = address.getText().trim();
                String c = code.getText().trim();
                String srv = server.getText().trim();
                if (SecureChannel.normalize(c).length() != 10) {
                    JOptionPane.showMessageDialog(this,
                            "Type the 10-character room code.",
                            "Trustlink", JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
                if (a.isEmpty() && srv.isEmpty()) {
                    JOptionPane.showMessageDialog(this,
                            "To join from any network, type the internet server address.\n"
                                    + "On the same Wi-Fi, type the host address instead.",
                            "Trustlink", JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
                saveServer(srv);
                startJoin(this, name.getText(), a, c, false, srv);
            });
            root.add(join);
            root.add(Box.createVerticalGlue());

            JLabel privacy = new JLabel("<html><div style='text-align:center;width:300px'>"
                    + "Private by design: screens, cameras and voices are locked with the room code. "
                    + "The internet server only passes along locked data and never sees the code. "
                    + "Nothing is recorded or saved. "
                    + "Nobody can control this computer unless you click Allow.</div></html>");
            privacy.setFont(font(Font.PLAIN, 12));
            privacy.setForeground(MUTED);
            privacy.setHorizontalAlignment(SwingConstants.CENTER);
            privacy.setAlignmentX(0.5f);
            root.add(privacy);

            setContentPane(root);
        }

        private static JComponent left(JComponent c) {
            JPanel p = new JPanel(new BorderLayout());
            p.setOpaque(false);
            p.add(c, BorderLayout.WEST);
            p.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));
            return p;
        }
    }
}
