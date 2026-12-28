package io.relay.app.testvpn;

import android.content.Intent;
import android.net.IpPrefix;
import android.net.VpnService;
import android.os.Binder;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Map;
import java.util.TreeMap;

/**
 * A full-tunnel VPN that writes down what it was handed. It answers nothing but
 * UDP to port 7007, which it sends back, so that a round trip can be measured.
 *
 * It takes every IPv4 packet of every app, like any VPN with no "allow local
 * network" option, and counts them by flow. A packet listed here entered the
 * VPN; a reply listed here never reached the PC.
 *
 * Java, not Kotlin: this runs in the test APK's own process, which does not
 * carry the Kotlin runtime (it lives in the app under test).
 */
public final class TestVpn extends VpnService {

    /** "udp 10.0.2.15:51820>10.0.2.2:40000" to the number of packets. */
    private static final Map<String, Integer> SEEN = new TreeMap<>();
    private static ParcelFileDescriptor tun;

    final class Local extends Binder {
        TestVpn service() {
            return TestVpn.this;
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return SERVICE_INTERFACE.equals(intent.getAction()) ? super.onBind(intent) : new Local();
    }

    /** How the system starts an always-on VPN. */
    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            up(FULL);
        } catch (UnknownHostException impossible) {
            throw new IllegalStateException(impossible); // FULL looks nothing up.
        }
        return START_NOT_STICKY;
    }

    @Override
    public void onRevoke() {
        down();
        super.onRevoke();
    }

    /** One default route, which is what makes Android isolate the apps inside. */
    static final String FULL = "full";
    /** The same capture as two halves, which Android does not count as a default route. */
    static final String HALVES = "halves";
    /** A default route, and apps are allowed to bind around it. */
    static final String BYPASS = "bypass";

    /** An IPv4 default route, and IPv6 left to go around: a WireGuard profile with only 0.0.0.0/0. */
    static final String OPEN_IPV6 = "open-ipv6";

    /** Everything but the emulator's LAN, 10.0.0.0/8, spelled out as routes. */
    static final String WITHOUT_LAN = "without-lan";
    /** A default route with the LAN taken out of it, which needs Android 13. */
    static final String EXCLUDE_LAN = "exclude-lan";

    private static final String[] ALL_BUT_LAN = {
            "0.0.0.0/5", "8.0.0.0/7", "11.0.0.0/8", "12.0.0.0/6", "16.0.0.0/4",
            "32.0.0.0/3", "64.0.0.0/2", "128.0.0.0/1",
    };

    boolean up(String shape) throws UnknownHostException {
        synchronized (SEEN) {
            if (tun != null) return true;
            Builder builder = new Builder()
                    .setSession("relay-test-vpn")
                    .addAddress("10.111.0.2", 24)
                    .setMtu(1500)
                    .setBlocking(true);
            if (HALVES.equals(shape)) {
                builder.addRoute("0.0.0.0", 1).addRoute("128.0.0.0", 1);
            } else if (WITHOUT_LAN.equals(shape)) {
                for (String route : ALL_BUT_LAN) {
                    String[] parts = route.split("/");
                    builder.addRoute(parts[0], Integer.parseInt(parts[1]));
                }
            } else {
                builder.addRoute("0.0.0.0", 0);
            }
            if (BYPASS.equals(shape)) builder.allowBypass();
            // With an IPv6 address of its own the platform does not shut IPv6 off for it.
            if (OPEN_IPV6.equals(shape)) builder.addAddress("fd00:6f::2", 64);
            if (EXCLUDE_LAN.equals(shape)) {
                builder.excludeRoute(new IpPrefix(InetAddress.getByName("10.0.0.0"), 8));
            }
            tun = builder.establish();
            if (tun == null) return false;
            ParcelFileDescriptor opened = tun;
            new Thread(() -> read(opened), "test-vpn").start();
            return true;
        }
    }

    static void down() {
        synchronized (SEEN) {
            if (tun == null) return;
            try {
                tun.close();
            } catch (IOException ignored) {
                // Already gone, which is what was wanted.
            }
            tun = null;
        }
    }

    static boolean isUp() {
        synchronized (SEEN) {
            return tun != null;
        }
    }

    static void clear() {
        synchronized (SEEN) {
            SEEN.clear();
        }
    }

    static String seen() {
        synchronized (SEEN) {
            StringBuilder out = new StringBuilder();
            for (Map.Entry<String, Integer> e : SEEN.entrySet()) {
                out.append(e.getKey()).append(" x").append(e.getValue()).append(';');
            }
            return out.toString();
        }
    }

    private static void read(ParcelFileDescriptor from) {
        byte[] p = new byte[2048];
        try (FileInputStream in = new FileInputStream(from.getFileDescriptor());
             FileOutputStream out = new FileOutputStream(from.getFileDescriptor())) {
            while (true) {
                int n = in.read(p);
                if (n < 0) return;
                if (n < 20 || (p[0] >> 4) != 4) continue;
                note(p, n);
                int header = (p[0] & 0xF) * 4;
                if (p[9] == 17 && n >= header + 8 && port(p, header + 2) == 7007) {
                    // Swapping whole fields leaves both checksums right.
                    swap(p, 12, 16, 4);
                    swap(p, header, header + 2, 2);
                    out.write(p, 0, n);
                }
            }
        } catch (IOException closed) {
            // down() closed it.
        }
    }

    private static void swap(byte[] p, int a, int b, int length) {
        for (int i = 0; i < length; i++) {
            byte kept = p[a + i];
            p[a + i] = p[b + i];
            p[b + i] = kept;
        }
    }

    private static void note(byte[] p, int n) {
        int header = (p[0] & 0xF) * 4;
        int proto = p[9] & 0xFF;
        boolean ports = (proto == 6 || proto == 17) && n >= header + 4;
        String name = proto == 6 ? "tcp" : proto == 17 ? "udp" : "proto" + proto;
        String flow = name + " " + ip(p, 12) + (ports ? ":" + port(p, header) : "")
                + ">" + ip(p, 16) + (ports ? ":" + port(p, header + 2) : "");
        synchronized (SEEN) {
            Integer before = SEEN.get(flow);
            SEEN.put(flow, before == null ? 1 : before + 1);
        }
    }

    private static String ip(byte[] p, int at) {
        return (p[at] & 0xFF) + "." + (p[at + 1] & 0xFF) + "." + (p[at + 2] & 0xFF) + "." + (p[at + 3] & 0xFF);
    }

    private static int port(byte[] p, int at) {
        return ((p[at] & 0xFF) << 8) | (p[at + 1] & 0xFF);
    }
}