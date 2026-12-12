package app.phoneclone;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.provider.ContactsContract;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.journeyapps.barcodescanner.ScanContract;
import com.journeyapps.barcodescanner.ScanOptions;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** OLD phone: choose what to copy, scan the new phone's QR code, send. */
public class SendActivity extends AppCompatActivity implements Sender.Listener {
    private static final int REQ_CONTACTS = 2;

    /** One choice card in the list. */
    private static final class Category {
        final String[] folders;      // empty for contacts
        final boolean contacts;
        MaterialCardView card;
        MaterialCheckBox check;
        TextView info;
        long files = -1, bytes;

        Category(String[] folders, boolean contacts) {
            this.folders = folders;
            this.contacts = contacts;
        }

        boolean selected() {
            return check.isChecked();
        }
    }

    private final List<Category> categories = new ArrayList<>();
    private Category contactsCategory;

    private View setupGroup, bottomBar, codeRow;
    private EditText codeInput;
    private TextView totalText;
    private ProgressPanel progress;

    private Sender sender;
    private WifiManager.WifiLock wifiLock;
    private volatile boolean transferring;
    private volatile boolean destroyed;
    private Protocol.Target pendingTarget;

    private final ActivityResultLauncher<ScanOptions> scanner =
            registerForActivityResult(new ScanContract(), res -> {
                if (res.getContents() != null) onCode(res.getContents());
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_send);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        toolbar.setTitle("เครื่องเก่า · ส่งข้อมูล");
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());

        setupGroup = findViewById(R.id.setupGroup);
        bottomBar = findViewById(R.id.bottomBar);
        codeRow = findViewById(R.id.codeRow);
        codeInput = findViewById(R.id.codeInput);
        totalText = findViewById(R.id.totalText);
        progress = new ProgressPanel(this);

        LinearLayout list = findViewById(R.id.categoryList);
        addCategory(list, "รูปและวิดีโอ", R.drawable.ic_photo, R.color.brand_soft, R.color.brand,
                new Category(Protocol.PHOTOS, false));
        addCategory(list, "เพลง", R.drawable.ic_music, R.color.violet_soft, R.color.violet,
                new Category(Protocol.MUSIC, false));
        addCategory(list, "ไฟล์ดาวน์โหลดและเอกสาร", R.drawable.ic_folder, R.color.amber_soft, R.color.amber,
                new Category(Protocol.FILES, false));
        addCategory(list, "เสียงบันทึก", R.drawable.ic_mic, R.color.cyan_soft, R.color.brand_cyan,
                new Category(Protocol.RECORDINGS, false));
        contactsCategory = new Category(new String[0], true);
        addCategory(list, "รายชื่อผู้ติดต่อ", R.drawable.ic_person, R.color.pink_soft, R.color.pink,
                contactsCategory);
        measureInBackground();

        findViewById(R.id.scanButton).setOnClickListener(v -> scanner.launch(new ScanOptions()
                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                .setPrompt("สแกน QR code ที่หน้าจอเครื่องใหม่")
                .setBeepEnabled(false)
                .setOrientationLocked(false)));
        findViewById(R.id.typeButton).setOnClickListener(v -> {
            codeRow.setVisibility(codeRow.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            if (codeRow.getVisibility() == View.VISIBLE) codeInput.requestFocus();
        });
        findViewById(R.id.codeConnect).setOnClickListener(v -> onCode(codeInput.getText().toString()));
        codeInput.setOnEditorActionListener((v, actionId, e) -> {
            if (actionId == EditorInfo.IME_ACTION_GO) {
                onCode(codeInput.getText().toString());
                return true;
            }
            return false;
        });
        findViewById(R.id.doneButton).setOnClickListener(v -> finish());

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (!transferring) {
                    finish();
                    return;
                }
                new MaterialAlertDialogBuilder(SendActivity.this)
                        .setTitle("หยุดส่งข้อมูล?")
                        .setMessage("ไฟล์ที่ส่งไปแล้วจะยังอยู่ที่เครื่องใหม่ ส่งต่อทีหลังได้")
                        .setPositiveButton("หยุด", (d, w) -> finish())
                        .setNegativeButton("ส่งต่อ", null)
                        .show();
            }
        });
    }

    private void addCategory(LinearLayout list, String title, int icon, int bubbleColor, int iconColor, Category c) {
        View v = LayoutInflater.from(this).inflate(R.layout.item_category, list, false);
        c.card = (MaterialCardView) v;
        c.check = v.findViewById(R.id.catCheck);
        c.info = v.findViewById(R.id.catInfo);
        ((TextView) v.findViewById(R.id.catTitle)).setText(title);
        ImageView iv = v.findViewById(R.id.catIcon);
        iv.setImageResource(icon);
        iv.setBackgroundTintList(getColorStateList(bubbleColor));
        iv.setImageTintList(getColorStateList(iconColor));
        v.setOnClickListener(x -> {
            c.check.setChecked(!c.check.isChecked());
            styleCard(c);
            updateTotal();
        });
        if (c.contacts) c.info.setText("ส่งเป็นไฟล์ vCard");
        styleCard(c);
        list.addView(v);
        categories.add(c);
    }

    private void styleCard(Category c) {
        c.card.setStrokeColor(c.selected() ? getColor(R.color.brand) : 0x00000000);
        c.card.setAlpha(c.selected() ? 1f : 0.75f);
    }

    /** Counts files and size of each choice, so people see what they are about to move. */
    private void measureInBackground() {
        new Thread(() -> {
            for (Category c : categories) {
                if (destroyed) return;
                if (c.contacts) {
                    int n = countContacts();
                    if (n >= 0) runOnUiThread(() -> c.info.setText(Ui.count(n) + " รายชื่อ"));
                    continue;
                }
                long[] m = Sender.measure(c.folders);
                runOnUiThread(() -> {
                    c.files = m[0];
                    c.bytes = m[1];
                    c.info.setText(m[0] == 0 ? "ไม่มีไฟล์" : Ui.count(m[0]) + " ไฟล์ · " + Ui.size(this, m[1]));
                    updateTotal();
                });
            }
        }, "measure").start();
    }

    private int countContacts() {
        if (checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return -1;
        try (Cursor c = getContentResolver().query(ContactsContract.Contacts.CONTENT_URI,
                new String[]{ContactsContract.Contacts._ID}, null, null, null)) {
            return c == null ? -1 : c.getCount();
        } catch (Exception e) {
            return -1;
        }
    }

    private void updateTotal() {
        long files = 0, bytes = 0;
        for (Category c : categories) {
            if (c.selected() && c.files > 0) {
                files += c.files;
                bytes += c.bytes;
            }
        }
        totalText.setText(files == 0 ? "" : "รวม " + Ui.count(files) + " ไฟล์ · " + Ui.size(this, bytes));
    }

    private void onCode(String text) {
        Protocol.Target t = Protocol.parse(text);
        if (t == null) {
            Toast.makeText(this, "QR code หรือรหัสไม่ถูกต้อง", Toast.LENGTH_LONG).show();
            return;
        }
        if (contactsCategory.selected()
                && checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            pendingTarget = t;
            requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, REQ_CONTACTS);
            return;
        }
        start(t);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_CONTACTS || pendingTarget == null) return;
        if (grantResults.length == 0 || grantResults[0] != PackageManager.PERMISSION_GRANTED) {
            contactsCategory.check.setChecked(false);
            styleCard(contactsCategory);
            Toast.makeText(this, "ไม่ได้รับสิทธิ์ จะไม่ย้ายรายชื่อผู้ติดต่อ", Toast.LENGTH_LONG).show();
        }
        Protocol.Target t = pendingTarget;
        pendingTarget = null;
        start(t);
    }

    private void start(Protocol.Target target) {
        List<String> folders = new ArrayList<>();
        for (Category c : categories) {
            if (c.selected() && !c.contacts) folders.addAll(Arrays.asList(c.folders));
        }
        boolean contacts = contactsCategory.selected();
        if (folders.isEmpty() && !contacts) {
            Toast.makeText(this, "เลือกอย่างน้อย 1 อย่าง", Toast.LENGTH_SHORT).show();
            return;
        }

        transferring = true;
        Ui.banner(this, null);
        setupGroup.setVisibility(View.GONE);
        bottomBar.setVisibility(View.GONE);
        progress.reset();
        progress.show("กำลังเริ่ม…", "");

        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null && wifiLock == null) {
            //noinspection deprecation
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "phoneclone:send");
        }
        if (wifiLock != null && !wifiLock.isHeld()) wifiLock.acquire();

        sender = new Sender(this, target, folders, contacts, this);
        new Thread(sender::run, "sender").start();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        destroyed = true;
        if (sender != null) sender.cancel();
        releaseWifi();
    }

    private void releaseWifi() {
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
    }

    // ---- Sender.Listener (called on the background thread) ----------------------------------

    @Override
    public void onStatus(String message) {
        runOnUiThread(() -> progress.title(message));
    }

    @Override
    public void onProgress(long doneBytes, long totalBytes, int doneFiles, int totalFiles, long movedBytes) {
        runOnUiThread(() -> progress.update(doneBytes, totalBytes, doneFiles, totalFiles, movedBytes));
    }

    @Override
    public void onFinished(Sender.Result r) {
        transferring = false;
        runOnUiThread(() -> {
            releaseWifi();
            progress.hide();
            findViewById(R.id.doneView).setVisibility(View.VISIBLE);
            ((TextView) findViewById(R.id.doneTitle)).setText("ส่งข้อมูลเสร็จแล้ว");
            ((TextView) findViewById(R.id.doneSubtitle)).setText("ข้อมูลในเครื่องนี้ยังอยู่ครบ ไม่ได้ถูกลบ");
            LinearLayout rows = findViewById(R.id.doneStats);
            rows.removeAllViews();
            int ok = getColor(R.color.success), bad = getColor(R.color.danger);
            Ui.addStat(rows, "ส่งแล้ว", Ui.count(r.sent) + " ไฟล์", ok);
            Ui.addStat(rows, "ขนาดที่ส่ง", Ui.size(this, r.bytes), 0);
            if (r.skipped > 0) Ui.addStat(rows, "เครื่องใหม่มีอยู่แล้ว (ข้าม)", Ui.count(r.skipped) + " ไฟล์", 0);
            if (r.noSpace > 0) Ui.addStat(rows, "เครื่องใหม่พื้นที่เต็ม", Ui.count(r.noSpace) + " ไฟล์", bad);
            if (r.failed > 0) Ui.addStat(rows, "ส่งไม่สำเร็จ", Ui.count(r.failed) + " ไฟล์", bad);
        });
    }

    @Override
    public void onError(String message) {
        transferring = false;
        runOnUiThread(() -> {
            releaseWifi();
            progress.hide();
            Ui.banner(this, message);
            setupGroup.setVisibility(View.VISIBLE);
            bottomBar.setVisibility(View.VISIBLE);
        });
    }
}
