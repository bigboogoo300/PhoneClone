package app.phoneclone;

import android.text.TextUtils;

import java.io.Closeable;
import java.io.File;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Wire format shared by the old phone (sender) and new phone (receiver), over one TCP connection.
 *
 * Handshake  sender -> receiver: UTF magic, UTF token, UTF device name, int fileCount, long totalBytes
 *            receiver -> sender: UTF "OK" or "BAD"
 * Per item   sender -> receiver: byte type, UTF relativePath, long size, long lastModified
 *            receiver -> sender: byte reply (SEND / SKIP_EXISTS / SKIP_NO_SPACE / REJECT)
 *            if SEND: sender sends exactly `size` bytes, receiver answers byte 1 (saved) or 0 (failed)
 * End        sender -> receiver: byte TYPE_END;  receiver -> sender: UTF "DONE"
 */
final class Protocol {
    private Protocol() {}

    static final String MAGIC = "PCLONE1";
    static final int DEFAULT_PORT = 47123;
    static final int BUFFER = 256 * 1024;

    static final int TYPE_END = 0;
    static final int TYPE_FILE = 1;
    static final int TYPE_CONTACTS = 2;

    static final int REPLY_SKIP_EXISTS = 0;
    static final int REPLY_SEND = 1;
    static final int REPLY_SKIP_NO_SPACE = 2;
    static final int REPLY_REJECT = 3;

    /** Where received contacts are saved on the new phone (relative to internal storage). */
    static final String CONTACTS_PATH = "Download/PhoneClone/contacts.vcf";
    /** Our own folder: never sent, so old contacts files are not copied twice. */
    static final String OWN_FOLDER = "Download/PhoneClone";

    /** Groups shown as checkboxes on the old phone, and the folders each one copies. */
    static final String[] PHOTOS = {"DCIM", "Pictures", "Movies"};
    static final String[] MUSIC = {"Music"};
    static final String[] FILES = {"Download", "Documents"};
    static final String[] RECORDINGS = {"Recordings", "Sounds"};

    static final class Target {
        final List<String> hosts;
        final int port;
        final String token;

        Target(List<String> hosts, int port, String token) {
            this.hosts = hosts;
            this.port = port;
            this.token = token;
        }
    }

    static String qrPayload(List<String> ips, int port, String token) {
        return MAGIC + ";" + token + ";" + port + ";" + TextUtils.join(",", ips);
    }

    /** Short code a person can type instead of scanning: ip:port:token */
    static String manualCode(String ip, int port, String token) {
        return ip + ":" + port + ":" + token;
    }

    /** Accepts either the QR payload or a typed manual code. Returns null if it is not valid. */
    static Target parse(String text) {
        if (text == null) return null;
        String s = text.trim().replace(" ", "");
        try {
            if (s.startsWith(MAGIC + ";")) {
                String[] p = s.split(";");
                if (p.length < 4 || p[1].isEmpty() || p[3].isEmpty()) return null;
                return new Target(Arrays.asList(p[3].split(",")), Integer.parseInt(p[2]), p[1]);
            }
            String[] p = s.split(":");
            if (p.length != 3 || p[0].isEmpty() || p[2].isEmpty()) return null;
            return new Target(Collections.singletonList(p[0]), Integer.parseInt(p[1]), p[2]);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * This phone's local IPv4 addresses (Wi-Fi first, then hotspot and others).
     * Mobile-data interfaces are left out: the other phone cannot reach them.
     */
    /** Only set by preview/screenshot tests (no Wi-Fi there). Always null in the app. */
    static List<String> ipsForPreview;

    static List<String> localIpv4() {
        if (ipsForPreview != null) return ipsForPreview;
        List<String> wifi = new ArrayList<>();
        List<String> other = new ArrayList<>();
        try {
            List<NetworkInterface> all = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface ni : all) {
                if (!ni.isUp() || ni.isLoopback()) continue;
                String name = ni.getName() == null ? "" : ni.getName();
                if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("pdp")
                        || name.startsWith("v4-") || name.startsWith("dummy") || name.startsWith("clat")
                        // VPNs: the other phone cannot reach these addresses
                        || name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("ipsec")) continue;
                for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        (name.startsWith("wlan") ? wifi : other).add(a.getHostAddress());
                    }
                }
            }
        } catch (Exception ignored) {
            // no network information: caller shows "connect to Wi-Fi"
        }
        wifi.addAll(other);
        return wifi;
    }

    /**
     * Turns a path sent by the other phone into a file under {@code root},
     * or returns null if it would point outside it.
     */
    static File resolve(File root, String rel) {
        if (rel == null || rel.isEmpty() || rel.startsWith("/") || rel.contains("\\")) return null;
        for (String part : rel.split("/")) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return null;
        }
        try {
            File f = new File(root, rel);
            String rootPath = root.getCanonicalPath() + File.separator;
            return f.getCanonicalPath().startsWith(rootPath) ? f : null;
        } catch (IOException e) {
            return null;
        }
    }

    static void closeQuietly(Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (IOException ignored) {
        }
    }
}
