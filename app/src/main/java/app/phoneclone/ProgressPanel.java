package app.phoneclone;

import android.app.Activity;
import android.os.SystemClock;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.progressindicator.CircularProgressIndicator;

/** The big progress ring screen (view_progress.xml), shared by sending and receiving. */
final class ProgressPanel {
    private final Activity activity;
    private final View root;
    private final CircularProgressIndicator ring;
    private final TextView percent, files, title, subtitle, size, speed, eta;

    private long lastTime, lastMoved;
    private double bytesPerSecond = -1;

    ProgressPanel(Activity a) {
        activity = a;
        root = a.findViewById(R.id.progressView);
        ring = a.findViewById(R.id.progressRing);
        percent = a.findViewById(R.id.progressPercent);
        files = a.findViewById(R.id.progressFiles);
        title = a.findViewById(R.id.progressTitle);
        subtitle = a.findViewById(R.id.progressSubtitle);
        LinearLayout stats = a.findViewById(R.id.progressStats);
        size = Ui.addStat(stats, "ขนาด", "—", 0);
        speed = Ui.addStat(stats, "ความเร็ว", "—", 0);
        eta = Ui.addStat(stats, "เหลืออีกประมาณ", "กำลังคำนวณ…", 0);
    }

    void show(String titleText, String subtitleText) {
        title.setText(titleText);
        subtitle.setText(subtitleText);
        subtitle.setVisibility(subtitleText == null || subtitleText.isEmpty() ? View.GONE : View.VISIBLE);
        root.setVisibility(View.VISIBLE);
    }

    void title(String titleText) {
        title.setText(titleText);
    }

    void hide() {
        root.setVisibility(View.GONE);
    }

    void reset() {
        lastTime = 0;
        bytesPerSecond = -1;
        ring.setProgress(0);
        percent.setText("0%");
        files.setText("");
        size.setText("—");
        speed.setText("—");
        eta.setText("กำลังคำนวณ…");
    }

    void update(long doneBytes, long totalBytes, int doneFiles, int totalFiles, long movedBytes) {
        int permille = totalBytes > 0 ? (int) Math.min(1000, doneBytes * 1000 / totalBytes)
                : (totalFiles > 0 ? doneFiles * 1000 / totalFiles : 0);
        ring.setProgressCompat(permille, true);
        percent.setText((permille / 10) + "%");
        files.setText(Ui.count(doneFiles) + " / " + Ui.count(totalFiles) + " ไฟล์");
        size.setText(Ui.size(activity, doneBytes) + " / " + Ui.size(activity, totalBytes));

        // Speed from bytes really transferred, smoothed over ~1 s steps.
        long now = SystemClock.uptimeMillis();
        if (lastTime == 0) {
            lastTime = now;
            lastMoved = movedBytes;
        } else if (now - lastTime >= 1000) {
            double instant = (movedBytes - lastMoved) * 1000.0 / (now - lastTime);
            bytesPerSecond = bytesPerSecond < 0 ? instant : bytesPerSecond * 0.7 + instant * 0.3;
            lastTime = now;
            lastMoved = movedBytes;
        }
        if (bytesPerSecond >= 0) {
            speed.setText(Ui.size(activity, (long) bytesPerSecond) + "/วินาที");
            if (bytesPerSecond > 1024) {
                eta.setText(Ui.duration((long) ((totalBytes - doneBytes) / bytesPerSecond)));
            }
        }
    }

    void complete() {
        ring.setProgressCompat(1000, true);
        percent.setText("100%");
    }
}
