package app.phoneclone;

import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.Environment;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.util.Collections;

import static org.robolectric.Shadows.shadowOf;

/**
 * Renders each screen to a PNG (in app/build/screenshots) so the design can be checked
 * on a computer. Run: ./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest*'
 */
@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34, qualifiers = "w392dp-h850dp-xhdpi")
public class ScreenshotTest {
    private static final File OUT = new File(System.getProperty("user.dir"), "build/screenshots");
    private ActivityController<?> controller;

    @After
    public void tearDown() {
        Protocol.ipsForPreview = null;
        if (controller != null) controller.pause().stop().destroy();
    }

    @Test
    public void home() throws Exception {
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        shot(controller.get(), "1-home");
        shotFull(controller.get(), "1-home-full");
    }

    @Test
    public void receiveWaiting() throws Exception {
        Protocol.ipsForPreview = Collections.singletonList("192.168.1.23");
        ReceiveActivity a = startReceive();
        shot(a, "2-receive-waiting");
    }

    @Test
    public void receiveNoWifi() throws Exception {
        Protocol.ipsForPreview = Collections.emptyList();
        ReceiveActivity a = startReceive();
        shot(a, "2-receive-no-wifi");
    }

    @Test
    public void receiveProgress() throws Exception {
        Protocol.ipsForPreview = Collections.singletonList("192.168.1.23");
        ReceiveActivity a = startReceive();
        a.onConnected("Samsung Galaxy A54", 3412, 24_800_000_000L, 90_000_000_000L);
        idle();
        a.onProgress(15_400_000_000L, 24_800_000_000L, 2106, 3412, 15_400_000_000L);
        idle();
        shot(a, "3-receive-progress");
    }

    @Test
    public void receiveDone() throws Exception {
        Protocol.ipsForPreview = Collections.singletonList("192.168.1.23");
        ReceiveActivity a = startReceive();
        Receiver.Result r = new Receiver.Result();
        r.received = 3398;
        r.skipped = 14;
        r.bytes = 24_700_000_000L;
        r.contactsFile = new File("contacts.vcf");
        a.onFinished(r);
        idle();
        shot(a, "4-receive-done");
    }

    @Test
    public void receiveLocked() throws Exception {
        Protocol.ipsForPreview = Collections.singletonList("192.168.1.23");
        ReceiveActivity a = startReceive();
        a.onLocked();
        idle();
        shot(a, "8-receive-locked");
    }

    @Test
    public void sendChoose() throws Exception {
        File root = Environment.getExternalStorageDirectory();
        fake(root, "DCIM/Camera/IMG_1.jpg", 9_800_000_000L);
        fake(root, "Pictures/Screenshots/s.png", 1_400_000_000L);
        for (int i = 0; i < 40; i++) fake(root, "Music/song" + i + ".mp3", 9_000_000L);
        fake(root, "Download/doc.pdf", 350_000_000L);
        controller = Robolectric.buildActivity(SendActivity.class).setup();
        Thread.sleep(800);   // background counting
        idle();
        shot(controller.get(), "5-send-choose");
    }

    @Test
    public void sendProgress() throws Exception {
        controller = Robolectric.buildActivity(SendActivity.class).setup();
        SendActivity a = (SendActivity) controller.get();
        a.findViewById(R.id.setupGroup).setVisibility(View.GONE);
        a.findViewById(R.id.bottomBar).setVisibility(View.GONE);
        a.findViewById(R.id.progressView).setVisibility(View.VISIBLE);
        a.onStatus("กำลังส่งข้อมูล…");
        a.onProgress(6_100_000_000L, 24_800_000_000L, 840, 3412, 6_100_000_000L);
        idle();
        shot(a, "6-send-progress");
    }

    @Test
    public void sendError() throws Exception {
        controller = Robolectric.buildActivity(SendActivity.class).setup();
        SendActivity a = (SendActivity) controller.get();
        a.onError("เชื่อมต่อเครื่องใหม่ไม่ได้\n• ตรวจว่าทั้งสองเครื่องต่อ Wi‑Fi เดียวกัน\n• เครื่องใหม่ยังเปิดหน้าจอ QR code ค้างไว้อยู่");
        idle();
        shot(a, "7-send-error");
    }

    // ---------------------------------------------------------------------------------------

    private ReceiveActivity startReceive() {
        controller = Robolectric.buildActivity(ReceiveActivity.class).setup();
        idle();
        return (ReceiveActivity) controller.get();
    }

    private static void fake(File root, String rel, long size) throws Exception {
        File f = new File(root, rel);
        //noinspection ResultOfMethodCallIgnored
        f.getParentFile().mkdirs();
        try (RandomAccessFile r = new RandomAccessFile(f, "rw")) {
            r.setLength(size); // sparse: big size, no disk used
        }
    }

    private static void idle() {
        shadowOf(Looper.getMainLooper()).idle();
    }

    private static void shot(Activity a, String name) throws Exception {
        idle();
        View v = a.getWindow().getDecorView();
        save(render(v, v.getWidth(), v.getHeight()), name);
    }

    /** Whole scrollable page, not only what fits on screen. */
    private static void shotFull(Activity a, String name) throws Exception {
        idle();
        View content = ((ViewGroup) a.findViewById(android.R.id.content)).getChildAt(0);
        View page = content instanceof ScrollView ? ((ScrollView) content).getChildAt(0) : content;
        int w = a.getWindow().getDecorView().getWidth();
        page.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        page.layout(0, 0, w, page.getMeasuredHeight());
        save(render(page, w, page.getMeasuredHeight()), name);
    }

    private static Bitmap render(View v, int w, int h) {
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        c.drawColor(Color.parseColor("#F4F5FA"));
        v.draw(c);
        return b;
    }

    private static void save(Bitmap b, String name) throws Exception {
        //noinspection ResultOfMethodCallIgnored
        OUT.mkdirs();
        try (FileOutputStream os = new FileOutputStream(new File(OUT, name + ".png"))) {
            b.compress(Bitmap.CompressFormat.PNG, 100, os);
        }
    }
}
