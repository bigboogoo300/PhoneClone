package app.phoneclone;

import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.SystemClock;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** Runs on the OLD phone: collects the chosen folders and streams them to the new phone. */
final class Sender {

    interface Listener {
        void onStatus(String message);

        /** movedBytes counts only bytes actually sent (not skipped files): used for speed. */
        void onProgress(long doneBytes, long totalBytes, int doneFiles, int totalFiles, long movedBytes);

        void onFinished(Result result);

        void onError(String message);
    }

    static final class Result {
        int sent, skipped, failed, noSpace;
        long bytes;
    }

    private static final class Item {
        final File file;
        final String rel;
        final int type;
        final long size;
        final long modified;

        Item(File file, String rel, int type) {
            this.file = file;
            this.rel = rel;
            this.type = type;
            this.size = file.length();
            this.modified = file.lastModified();
        }
    }

    private final Context ctx;
    private final Protocol.Target target;
    private final List<String> folders;
    private final boolean contacts;
    private final Listener listener;

    private volatile boolean cancelled;
    private volatile Socket socket;

    private long doneBytes, totalBytes, movedBytes, lastUi;
    private int doneFiles, totalFiles;

    Sender(Context ctx, Protocol.Target target, List<String> folders, boolean contacts, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.target = target;
        this.folders = folders;
        this.contacts = contacts;
        this.listener = listener;
    }

    void cancel() {
        cancelled = true;
        Protocol.closeQuietly(socket);
    }

    /** Blocking: call on a background thread. */
    void run() {
        Result result = new Result();
        try {
            listener.onStatus("กำลังรวบรวมรายการไฟล์…");
            File root = Environment.getExternalStorageDirectory();
            List<Item> items = new ArrayList<>();
            for (String f : folders) collect(root, new File(root, f), items);

            if (contacts) {
                listener.onStatus("กำลังเตรียมรายชื่อผู้ติดต่อ…");
                File vcf = ContactsVcf.export(ctx);
                // first, so contacts arrive even if the transfer is cut off later
                if (vcf != null) items.add(0, new Item(vcf, Protocol.CONTACTS_PATH, Protocol.TYPE_CONTACTS));
            }
            if (cancelled) return;
            if (items.isEmpty()) {
                listener.onError("ไม่พบไฟล์ในหมวดที่เลือก");
                return;
            }
            totalFiles = items.size();
            for (Item it : items) totalBytes += it.size;

            listener.onStatus("กำลังเชื่อมต่อกับเครื่องใหม่…");
            Socket s = connect();
            if (s == null) {
                if (!cancelled) {
                    listener.onError("เชื่อมต่อเครื่องใหม่ไม่ได้\n"
                            + "• ตรวจว่าทั้งสองเครื่องต่อ Wi‑Fi เดียวกัน (หรือต่อฮอตสปอตของอีกเครื่อง)\n"
                            + "• เครื่องใหม่ยังเปิดหน้าจอ QR code ค้างไว้อยู่");
                }
                return;
            }
            socket = s;
            s.setTcpNoDelay(true);
            s.setSoTimeout(120_000);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 64 * 1024));
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));

            out.writeUTF(Protocol.MAGIC);
            out.writeUTF(target.token);
            out.writeUTF(deviceName());
            out.writeInt(totalFiles);
            out.writeLong(totalBytes);
            out.flush();
            if (!"OK".equals(in.readUTF())) {
                listener.onError("รหัสไม่ถูกต้อง ลองสแกน QR code ที่เครื่องใหม่อีกครั้ง");
                return;
            }

            listener.onStatus("กำลังส่งข้อมูล…");
            byte[] buf = new byte[Protocol.BUFFER];
            for (Item it : items) {
                if (cancelled) throw new InterruptedIOException();
                sendItem(it, in, out, buf, result);
                doneFiles++;
                tick(false);
            }
            out.writeByte(Protocol.TYPE_END);
            out.flush();
            in.readUTF(); // "DONE": new phone has saved everything
            tick(true);
            listener.onFinished(result);
        } catch (IOException e) {
            if (!cancelled) {
                listener.onError("การเชื่อมต่อหลุดระหว่างส่ง\n"
                        + "กดส่งอีกครั้งได้เลย ไฟล์ที่ส่งไปแล้วจะถูกข้ามให้อัตโนมัติ");
            }
        } catch (RuntimeException e) {
            if (!cancelled) listener.onError("เกิดข้อผิดพลาด: " + e);
        } finally {
            Protocol.closeQuietly(socket);
        }
    }

    private void sendItem(Item it, DataInputStream in, DataOutputStream out, byte[] buf, Result result)
            throws IOException {
        InputStream fin;
        try {
            fin = new BufferedInputStream(new FileInputStream(it.file), Protocol.BUFFER);
        } catch (IOException e) {
            result.failed++;           // unreadable here: do not announce it at all
            doneBytes += it.size;
            return;
        }
        try {
            out.writeByte(it.type);
            out.writeUTF(it.rel);
            out.writeLong(it.size);
            out.writeLong(it.modified);
            out.flush();
            int reply = in.readByte();
            if (reply == Protocol.REPLY_SEND) {
                long left = it.size;
                while (left > 0) {
                    if (cancelled) throw new InterruptedIOException();
                    int want = (int) Math.min(buf.length, left);
                    int r;
                    try {
                        r = fin.read(buf, 0, want);
                    } catch (IOException e) {
                        r = -1;
                    }
                    if (r < 0) {
                        // File shrank or became unreadable while sending: keep the stream in step.
                        Arrays.fill(buf, 0, want, (byte) 0);
                        r = want;
                    }
                    out.write(buf, 0, r);
                    left -= r;
                    doneBytes += r;
                    movedBytes += r;
                    tick(false);
                }
                out.flush();
                if (in.readByte() == 1) {
                    result.sent++;
                    result.bytes += it.size;
                } else {
                    result.failed++;
                }
            } else {
                if (reply == Protocol.REPLY_SKIP_NO_SPACE) result.noSpace++;
                else if (reply == Protocol.REPLY_REJECT) result.failed++;
                else result.skipped++;
                doneBytes += it.size;
            }
        } finally {
            Protocol.closeQuietly(fin);
        }
    }

    private void collect(File root, File start, List<Item> out) {
        walk(root, start, (f, rel) -> {
            out.add(new Item(f, rel, Protocol.TYPE_FILE));
            return !cancelled;
        });
    }

    interface Walker {
        /** @return false to stop walking */
        boolean file(File f, String rel);
    }

    /** Visits every normal file under {@code start}; skips hidden files/folders and our own folder. */
    static void walk(File root, File start, Walker w) {
        if (!start.isDirectory()) return;
        String rootPath = root.getAbsolutePath();
        ArrayDeque<File> stack = new ArrayDeque<>();
        stack.push(start);
        while (!stack.isEmpty()) {
            File[] kids = stack.pop().listFiles();
            if (kids == null) continue;
            for (File k : kids) {
                if (k.getName().startsWith(".")) continue;   // .thumbnails, .trashed, ...
                String rel = k.getAbsolutePath().substring(rootPath.length() + 1);
                if (rel.equals(Protocol.OWN_FOLDER)) continue;
                if (k.isDirectory()) stack.push(k);
                else if (k.isFile() && !w.file(k, rel)) return;
            }
        }
    }

    /** Number of files and total bytes in these folders: shown on each choice before sending. */
    static long[] measure(String[] folders) {
        File root = Environment.getExternalStorageDirectory();
        long[] r = new long[2];
        for (String f : folders) {
            walk(root, new File(root, f), (file, rel) -> {
                r[0]++;
                r[1] += file.length();
                return true;
            });
        }
        return r;
    }

    private Socket connect() {
        for (int attempt = 0; attempt < 2 && !cancelled; attempt++) {
            for (String host : target.hosts) {
                if (cancelled) return null;
                Socket s = new Socket();
                socket = s;
                try {
                    s.connect(new InetSocketAddress(host, target.port), 5000);
                    return s;
                } catch (IOException e) {
                    Protocol.closeQuietly(s);
                }
            }
        }
        return null;
    }

    private void tick(boolean force) {
        long now = SystemClock.uptimeMillis();
        if (force || now - lastUi > 250) {
            lastUi = now;
            listener.onProgress(doneBytes, totalBytes, doneFiles, totalFiles, movedBytes);
        }
    }

    private static String deviceName() {
        String m = Build.MODEL == null ? "" : Build.MODEL;
        String b = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
        return m.toLowerCase(Locale.ROOT).startsWith(b.toLowerCase(Locale.ROOT)) ? m : (b + " " + m).trim();
    }
}
