package app.phoneclone;

import android.content.Context;
import android.media.MediaScannerConnection;
import android.os.Environment;
import android.os.SystemClock;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/** Runs on the NEW phone: waits for the old phone and saves what it sends, in the same folders. */
final class Receiver {

    interface Listener {
        void onConnected(String deviceName, int files, long bytes, long freeBytes);

        /** movedBytes counts only bytes actually received (not skipped files): used for speed. */
        void onProgress(long doneBytes, long totalBytes, int doneFiles, int totalFiles, long movedBytes);

        void onFinished(Result result);

        /** The transfer broke off; the receiver keeps waiting so the old phone can send again. */
        void onError(String message);

        /** Too many wrong codes: the receiver stopped listening. A new code must be made. */
        void onLocked();
    }

    static final class Result {
        int received, skipped, failed, noSpace;
        /** Files saved under a new name because the new phone already had a different file there. */
        int renamed;
        long bytes;
        File contactsFile;
    }

    private static final long SPACE_MARGIN = 50L * 1024 * 1024;
    /** Wrong codes allowed before the receiver stops (guessing 6 digits then has ~1 in 200,000 odds). */
    static final int MAX_BAD_CODES = 5;
    private static final long BAD_CODE_DELAY_MS = 1000;
    /** Files are handed to the media scanner in groups of this size, as they arrive. */
    private static final int SCAN_BATCH = 200;

    private final Context ctx;
    private final ServerSocket server;
    private final String token;
    private final Listener listener;

    private volatile boolean cancelled;
    private volatile Socket client;

    private long doneBytes, totalBytes, movedBytes, lastUi;
    private int doneFiles, totalFiles;
    private int badCodes;
    private int tmpCounter;
    private final List<String> toScan = new ArrayList<>();

    Receiver(Context ctx, ServerSocket server, String token, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.server = server;
        this.token = token;
        this.listener = listener;
    }

    void cancel() {
        cancelled = true;
        Protocol.closeQuietly(server);
        Protocol.closeQuietly(client);
    }

    /** Blocking: call on a background thread. Returns after one complete transfer, or when cancelled. */
    void run() {
        File root = Environment.getExternalStorageDirectory();
        while (!cancelled) {
            Socket s;
            try {
                s = server.accept();
            } catch (IOException e) {
                return; // server closed (screen left)
            }
            client = s;
            try {
                if (handle(s, root)) {
                    Protocol.closeQuietly(server);
                    return;
                }
            } catch (IOException e) {
                if (!cancelled) {
                    listener.onError("การเชื่อมต่อหลุดระหว่างรับข้อมูล\n"
                            + "ที่เครื่องเก่ากดส่งอีกครั้งได้เลย ไฟล์ที่ได้รับแล้วจะถูกข้ามให้อัตโนมัติ");
                }
            } catch (RuntimeException e) {
                if (!cancelled) listener.onError("เกิดข้อผิดพลาด: " + e);
            } finally {
                Protocol.closeQuietly(s);
                // Files saved before a break still go to the Gallery (needed on Android 7-10).
                flushScan();
            }
            if (badCodes >= MAX_BAD_CODES) {
                Protocol.closeQuietly(server);
                if (!cancelled) listener.onLocked();
                return;
            }
        }
    }

    /** @return true when a full transfer finished, false if this connection was not ours. */
    private boolean handle(Socket s, File root) throws IOException {
        s.setTcpNoDelay(true);
        s.setSoTimeout(15_000);
        DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 64 * 1024));
        DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));

        String magic, tok, name;
        int count;
        long total;
        try {
            magic = in.readUTF();
            tok = in.readUTF();
            name = in.readUTF();
            count = in.readInt();
            total = in.readLong();
        } catch (IOException e) {
            return false; // something else knocked on the port: ignore it, keep waiting
        }
        if (!Protocol.MAGIC.equals(magic)) return false;
        if (!token.equals(tok)) {
            badCodes++;
            SystemClock.sleep(BAD_CODE_DELAY_MS); // slows down guessing
            out.writeUTF("BAD");
            out.flush();
            return false;
        }
        out.writeUTF("OK");
        out.flush();
        s.setSoTimeout(120_000);

        totalFiles = count;
        totalBytes = total;
        doneFiles = 0;
        doneBytes = 0;
        movedBytes = 0;
        listener.onConnected(name, count, total, root.getUsableSpace());

        Result result = new Result();
        byte[] buf = new byte[Protocol.BUFFER];
        while (true) {
            int type = in.readByte();
            if (type == Protocol.TYPE_END) break;
            String rel = in.readUTF();
            long size = in.readLong();
            long modified = in.readLong();

            File dest = Protocol.resolve(root, rel);
            int reply;
            boolean renamed = false;
            if (dest == null || size < 0) {
                reply = Protocol.REPLY_REJECT;
            } else if (type == Protocol.TYPE_CONTACTS) {
                reply = Protocol.REPLY_SEND;           // our own file: always refresh it
            } else {
                File target = chooseTarget(dest, size);
                if (target == null) {
                    reply = Protocol.REPLY_SKIP_EXISTS;
                } else {
                    renamed = target != dest;
                    dest = target;
                    reply = Protocol.REPLY_SEND;
                }
            }
            if (reply == Protocol.REPLY_SEND && root.getUsableSpace() < size + SPACE_MARGIN) {
                reply = Protocol.REPLY_SKIP_NO_SPACE;
            }
            out.writeByte(reply);
            out.flush();

            if (reply == Protocol.REPLY_SEND) {
                boolean ok = receiveFile(in, dest, size, modified, buf);
                out.writeByte(ok ? 1 : 0);
                out.flush();
                if (ok) {
                    result.received++;
                    result.bytes += size;
                    if (renamed) result.renamed++;
                    queueScan(dest);
                    if (type == Protocol.TYPE_CONTACTS) result.contactsFile = dest;
                } else {
                    result.failed++;
                }
            } else {
                if (reply == Protocol.REPLY_SKIP_EXISTS) result.skipped++;
                else if (reply == Protocol.REPLY_SKIP_NO_SPACE) result.noSpace++;
                else result.failed++;
                doneBytes += Math.max(0, size);
            }
            doneFiles++;
            tick(false);
        }
        out.writeUTF("DONE");
        out.flush();
        tick(true);
        flushScan();
        listener.onFinished(result);
        return true;
    }

    /**
     * Where to save an incoming file, never overwriting a different file already on this phone.
     *
     * @return {@code dest} if it is free; a free "name (n).ext" if {@code dest} holds another file;
     * or null if this file is already here (same name and size, at {@code dest} or under a
     * "name (n).ext" saved by an earlier, interrupted transfer).
     */
    static File chooseTarget(File dest, long size) {
        if (!dest.exists()) return dest;
        if (dest.isFile() && dest.length() == size) return null;
        String n = dest.getName();
        int dot = n.lastIndexOf('.');
        String base = dot > 0 ? n.substring(0, dot) : n;
        String ext = dot > 0 ? n.substring(dot) : "";
        for (int i = 1; i < 1000; i++) {
            File c = new File(dest.getParentFile(), base + " (" + i + ")" + ext);
            if (!c.exists()) return c;
            if (c.isFile() && c.length() == size) return null;
        }
        return new File(dest.getParentFile(), base + " (" + System.currentTimeMillis() + ")" + ext);
    }

    /**
     * Reads exactly {@code size} bytes. Saving problems (disk full, bad folder) are reported as
     * false, but the bytes are still read so the connection stays in step for the next file.
     */
    private boolean receiveFile(DataInputStream in, File dest, long size, long modified, byte[] buf)
            throws IOException {
        File dir = dest.getParentFile();
        // Short fixed-length temp name, so even names near the 255-byte limit can be saved.
        File tmp = new File(dir, ".pclone-" + (tmpCounter++) + ".part");
        OutputStream fo = null;
        boolean ok = true;
        try {
            if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) ok = false;
            else fo = new BufferedOutputStream(new FileOutputStream(tmp), Protocol.BUFFER);
        } catch (IOException e) {
            ok = false;
        }
        try {
            long left = size;
            while (left > 0) {
                int r = in.read(buf, 0, (int) Math.min(buf.length, left));
                if (r < 0) throw new EOFException();
                if (ok) {
                    try {
                        fo.write(buf, 0, r);
                    } catch (IOException e) {
                        ok = false;
                    }
                }
                left -= r;
                doneBytes += r;
                movedBytes += r;
                tick(false);
            }
        } catch (IOException e) {
            Protocol.closeQuietly(fo);
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw e;
        }
        if (fo != null) {
            try {
                fo.close();
            } catch (IOException e) {
                ok = false;
            }
        }
        if (ok) {
            // Only our own contacts file can be here already; other files get a free name.
            if (dest.exists()) //noinspection ResultOfMethodCallIgnored
                dest.delete();
            ok = tmp.renameTo(dest);
        }
        if (!ok) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        } else if (modified > 0) {
            //noinspection ResultOfMethodCallIgnored
            dest.setLastModified(modified); // keep photo dates in order
        }
        return ok;
    }

    private void queueScan(File f) {
        toScan.add(f.getAbsolutePath());
        if (toScan.size() >= SCAN_BATCH) flushScan();
    }

    /** Makes new photos, videos and music show up in Gallery / music apps. */
    private void flushScan() {
        if (toScan.isEmpty()) return;
        MediaScannerConnection.scanFile(ctx, toScan.toArray(new String[0]), null, null);
        toScan.clear();
    }

    private void tick(boolean force) {
        long now = SystemClock.uptimeMillis();
        if (force || now - lastUi > 250) {
            lastUi = now;
            listener.onProgress(doneBytes, totalBytes, doneFiles, totalFiles, movedBytes);
        }
    }
}
