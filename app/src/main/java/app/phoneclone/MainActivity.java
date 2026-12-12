package app.phoneclone;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

/** Start screen: choose whether this phone is the new one (receive) or the old one (send). */
public class MainActivity extends AppCompatActivity {
    private static final int REQ_STORAGE = 1;

    private static final String[] STEPS = {
            "ติดตั้งแอปนี้ทั้งสองเครื่อง",
            "ต่อ Wi‑Fi เดียวกัน หรือเปิดฮอตสปอตที่เครื่องหนึ่งแล้วให้อีกเครื่องเชื่อมต่อ",
            "ที่เครื่องใหม่ กด \"เครื่องใหม่\" จะมี QR code ขึ้นมา",
            "ที่เครื่องเก่า กด \"เครื่องเก่า\" เลือกสิ่งที่จะย้าย แล้วสแกน QR code",
    };

    /** Screen to open once storage access is granted. */
    private Class<? extends Activity> pending;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        LinearLayout steps = findViewById(R.id.steps);
        for (int i = 0; i < STEPS.length; i++) {
            View row = LayoutInflater.from(this).inflate(R.layout.item_step, steps, false);
            ((TextView) row.findViewById(R.id.stepNumber)).setText(String.valueOf(i + 1));
            ((TextView) row.findViewById(R.id.stepText)).setText(STEPS[i]);
            steps.addView(row);
        }

        findViewById(R.id.cardNew).setOnClickListener(v -> open(ReceiveActivity.class));
        findViewById(R.id.cardOld).setOnClickListener(v -> open(SendActivity.class));
    }

    private void open(Class<? extends Activity> screen) {
        if (Ui.hasStorage(this)) {
            startActivity(new Intent(this, screen));
            return;
        }
        pending = screen;
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_folder)
                .setTitle("ขอสิทธิ์เข้าถึงไฟล์")
                .setMessage("แอปต้องใช้สิทธิ์ \"เข้าถึงไฟล์ทั้งหมด\" เพื่ออ่านและบันทึกรูป วิดีโอ และไฟล์\n\n"
                        + "ในหน้าถัดไป ให้เปิดสวิตช์ของแอปนี้ แล้วกดย้อนกลับมา")
                .setPositiveButton("ไปที่การตั้งค่า", (d, w) -> {
                    if (!Ui.requestStorage(this, REQ_STORAGE)) {
                        pending = null;
                        new MaterialAlertDialogBuilder(this)
                                .setTitle("มือถือรุ่นนี้ไม่รองรับ")
                                .setMessage("มือถือเครื่องนี้ไม่มีหน้าตั้งค่า \"เข้าถึงไฟล์ทั้งหมด\" "
                                        + "(พบในมือถือรุ่น Android Go) แอปจึงอ่านและบันทึกไฟล์ไม่ได้\n\n"
                                        + "ใช้แอปย้ายข้อมูลของยี่ห้อมือถือ หรือโปรแกรมสำรองผ่านคอมพิวเตอร์แทน")
                                .setPositiveButton("ตกลง", null)
                                .show();
                    }
                })
                .setNegativeButton("ยกเลิก", (d, w) -> pending = null)
                .show();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Back from the "All files access" settings page.
        if (pending != null && Ui.hasStorage(this)) {
            Class<? extends Activity> screen = pending;
            pending = null;
            startActivity(new Intent(this, screen));
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions,
                                           @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_STORAGE) return;
        if (Ui.hasStorage(this) && pending != null) {
            Class<? extends Activity> screen = pending;
            pending = null;
            startActivity(new Intent(this, screen));
        } else if (!Ui.hasStorage(this)) {
            pending = null;
            Toast.makeText(this, "ต้องอนุญาตการเข้าถึงไฟล์ก่อนจึงจะใช้งานได้", Toast.LENGTH_LONG).show();
        }
    }
}
