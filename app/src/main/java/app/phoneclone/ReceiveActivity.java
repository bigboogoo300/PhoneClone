package app.phoneclone;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.zxing.BarcodeFormat;
import com.journeyapps.barcodescanner.BarcodeEncoder;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;

/** NEW phone: shows a QR code, then receives and saves the files. */
public class ReceiveActivity extends AppCompatActivity implements Receiver.Listener {

    private Receiver receiver;
    private WifiManager.WifiLock wifiLock;
    private volatile boolean transferring;

    private View waitingGroup;
    private ProgressPanel progress;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_receive);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setTitle("เครื่องใหม่ · รับข้อมูล");
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());

        waitingGroup = findViewById(R.id.waitingGroup);
        progress = new ProgressPanel(this);
        findViewById(R.id.doneButton).setOnClickListener(v -> finish());

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (!transferring) {
                    finish();
                    return;
                }
                new MaterialAlertDialogBuilder(ReceiveActivity.this)
                        .setTitle("หยุดรับข้อมูล?")
                        .setMessage("ไฟล์ที่ได้รับแล้วจะยังอยู่ ส่งต่อทีหลังได้")
                        .setPositiveButton("หยุด", (d, w) -> finish())
                        .setNegativeButton("รับต่อ", null)
                        .show();
            }
        });

        List<String> ips = Protocol.localIpv4();
        if (ips.isEmpty()) {
            showNoNetwork();
            return;
        }

        ServerSocket server;
        try {
            server = openServer();
        } catch (IOException e) {
            showNoNetwork();
            Ui.banner(this, "เปิดการรับข้อมูลไม่ได้ ลองใหม่อีกครั้ง");
            return;
        }
        int port = server.getLocalPort();
        String token = String.format(Locale.US, "%06d", new SecureRandom().nextInt(1_000_000));

        ImageView qr = findViewById(R.id.qrImage);
        try {
            Bitmap bmp = new BarcodeEncoder().encodeBitmap(
                    Protocol.qrPayload(ips, port, token), BarcodeFormat.QR_CODE, 720, 720);
            qr.setImageBitmap(bmp);
        } catch (Exception e) {
            qr.setVisibility(View.GONE);
        }
        ((TextView) findViewById(R.id.codeText)).setText(Protocol.manualCode(ips.get(0), port, token));

        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            //noinspection deprecation
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "phoneclone:receive");
            wifiLock.acquire();
        }

        receiver = new Receiver(this, server, token, this);
        new Thread(receiver::run, "receiver").start();
    }

    private void showNoNetwork() {
        waitingGroup.setVisibility(View.GONE);
        findViewById(R.id.noNetworkGroup).setVisibility(View.VISIBLE);
        findViewById(R.id.retryButton).setOnClickListener(v -> recreate());
    }

    private static ServerSocket openServer() throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        try {
            s.bind(new InetSocketAddress(Protocol.DEFAULT_PORT));
        } catch (IOException busy) {
            s.close();
            s = new ServerSocket();
            s.bind(new InetSocketAddress(0)); // any free port; it is in the QR code anyway
        }
        return s;
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (receiver != null) receiver.cancel();
        releaseWifi();
    }

    private void releaseWifi() {
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
    }

    // ---- Receiver.Listener (called on the background thread) --------------------------------

    @Override
    public void onConnected(String deviceName, int files, long bytes, long freeBytes) {
        transferring = true;
        runOnUiThread(() -> {
            Ui.banner(this, freeBytes < bytes
                    ? "พื้นที่ว่างในเครื่องนี้ (" + Ui.size(this, freeBytes) + ") อาจไม่พอสำหรับข้อมูลทั้งหมด ("
                    + Ui.size(this, bytes) + ") ไฟล์ที่มีอยู่แล้วจะถูกข้าม แต่ถ้าพื้นที่เต็ม จะคัดลอกได้ไม่ครบ"
                    : null);
            waitingGroup.setVisibility(View.GONE);
            progress.reset();
            progress.show("กำลังรับข้อมูล", "จาก " + deviceName);
            progress.update(0, bytes, 0, files, 0);
        });
    }

    @Override
    public void onProgress(long doneBytes, long totalBytes, int doneFiles, int totalFiles, long movedBytes) {
        runOnUiThread(() -> progress.update(doneBytes, totalBytes, doneFiles, totalFiles, movedBytes));
    }

    @Override
    public void onFinished(Receiver.Result r) {
        transferring = false;
        runOnUiThread(() -> {
            releaseWifi();
            progress.hide();
            Ui.banner(this, null);
            waitingGroup.setVisibility(View.GONE);
            findViewById(R.id.doneView).setVisibility(View.VISIBLE);
            ((TextView) findViewById(R.id.doneTitle)).setText("ย้ายข้อมูลเสร็จแล้ว");
            ((TextView) findViewById(R.id.doneSubtitle)).setText("ถ้ารูปยังไม่ขึ้นในแกลเลอรี ให้รีสตาร์ทเครื่องหนึ่งครั้ง");

            LinearLayout rows = findViewById(R.id.doneStats);
            rows.removeAllViews();
            int ok = getColor(R.color.success), bad = getColor(R.color.danger);
            Ui.addStat(rows, "ได้รับใหม่", Ui.count(r.received) + " ไฟล์", ok);
            Ui.addStat(rows, "ขนาดที่ได้รับ", Ui.size(this, r.bytes), 0);
            if (r.skipped > 0) Ui.addStat(rows, "มีอยู่แล้ว (ข้าม)", Ui.count(r.skipped) + " ไฟล์", 0);
            if (r.renamed > 0) {
                Ui.addStat(rows, "ชื่อซ้ำกับไฟล์เดิม (ตั้งชื่อใหม่ เช่น \"ชื่อ (1)\")", Ui.count(r.renamed) + " ไฟล์", 0);
            }
            if (r.noSpace > 0) Ui.addStat(rows, "พื้นที่เต็ม คัดลอกไม่ได้", Ui.count(r.noSpace) + " ไฟล์", bad);
            if (r.failed > 0) Ui.addStat(rows, "บันทึกไม่สำเร็จ", Ui.count(r.failed) + " ไฟล์", bad);

            if (r.contactsFile != null) {
                File vcf = r.contactsFile;
                findViewById(R.id.contactsCard).setVisibility(View.VISIBLE);
                findViewById(R.id.importContacts).setOnClickListener(v -> importContacts(vcf));
            }
        });
    }

    @Override
    public void onError(String message) {
        transferring = false;
        runOnUiThread(() -> {
            progress.hide();
            Ui.banner(this, message);
            waitingGroup.setVisibility(View.VISIBLE);
            ((TextView) findViewById(R.id.waitText)).setText("ยังรออยู่ ใช้ QR code เดิมได้เลย…");
        });
    }

    @Override
    public void onLocked() {
        transferring = false;
        runOnUiThread(() -> {
            releaseWifi();
            progress.hide();
            waitingGroup.setVisibility(View.GONE);
            Ui.banner(this, "มีการใส่รหัสผิด " + Receiver.MAX_BAD_CODES + " ครั้ง เพื่อความปลอดภัยจึงหยุดรับข้อมูลแล้ว\n"
                    + "กดปุ่มด้านล่างเพื่อสร้าง QR code และรหัสใหม่");
            findViewById(R.id.noNetworkGroup).setVisibility(View.VISIBLE);
            ((ImageView) findViewById(R.id.noNetworkIcon)).setImageResource(R.drawable.ic_lock);
            ((TextView) findViewById(R.id.noNetworkTitle)).setText("หยุดรับข้อมูลชั่วคราว");
            ((TextView) findViewById(R.id.noNetworkText)).setText("ถ้าคุณพิมพ์รหัสผิดเอง ก็แค่สร้างรหัสใหม่แล้วลองอีกครั้ง");
            findViewById(R.id.retryButton).setOnClickListener(v -> recreate());
            ((TextView) findViewById(R.id.retryButton)).setText("สร้างรหัสใหม่");
        });
    }

    private void importContacts(File vcf) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".files", vcf);
            Intent i = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "text/x-vcard")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(i);
        } catch (ActivityNotFoundException | IllegalArgumentException e) {
            Toast.makeText(this, "เปิดไม่ได้ ให้เปิดแอปรายชื่อ → นำเข้า แล้วเลือกไฟล์ "
                    + Protocol.CONTACTS_PATH, Toast.LENGTH_LONG).show();
        }
    }
}
