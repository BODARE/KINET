package app.kinet.test;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Finds this phone's address on the local Wi-Fi or hotspot. */
final class Net {

    private Net() {
    }

    static List<String> localAddresses() {
        List<String> found = new ArrayList<>();
        try {
            for (NetworkInterface ni : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName().toLowerCase(Locale.ROOT);
                // Skip mobile-data and VPN links: phones cannot reach each other through them.
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("pdp")
                        || name.startsWith("v4-") || name.startsWith("tun") || name.startsWith("dummy")
                        || name.startsWith("ifb") || name.startsWith("seth")) {
                    continue;
                }
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        found.add(a.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
            // No network information available.
        }
        return found;
    }

    static String describe() {
        List<String> list = localAddresses();
        if (list.isEmpty()) {
            return "Not on Wi-Fi yet. Connect both phones to the same Wi-Fi, "
                    + "or turn on this phone's hotspot and join it from the other phone.";
        }
        return String.join("\n", list);
    }
}
