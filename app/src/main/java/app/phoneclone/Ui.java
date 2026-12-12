package app.phoneclone;

import android.Manifest;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** Small shared helpers: formatting, stat rows, storage permission. */
final class Ui {
    private Ui() {}

    static String size(Context c, long bytes) {
        return Formatter.formatShortFileSize(c, Math.max(0, bytes));
    }

    static String count(long n) {
        return String.format(Locale.US, "%,d", n);
    }

    /** "ไม่ถึง 1 นาที", "12 นาที", "1 ชม. 5 นาที" */
    static String duration(long seconds) {
        if (seconds < 60) return "ไม่ถึง 1 นาที";
        long min = (seconds + 59) / 60;
        if (min < 60) return min + " นาที";
        return (min / 60) + " ชม. " + (min % 60) + " นาที";
    }

    /** Adds a "label ........ value" row (item_stat.xml) and returns its value TextView. */
    static TextView addStat(LinearLayout rows, String label, String value, int valueColor) {
        if (rows.getChildCount() > 0) {
            View line = new View(rows.getContext());
            line.setBackgroundColor(rows.getContext().getColor(R.color.line));
            rows.addView(line, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1));
        }
        View row = LayoutInflater.from(rows.getContext()).inflate(R.layout.item_stat, rows, false);
        ((TextView) row.findViewById(R.id.statLabel)).setText(label);
        TextView v = row.findViewById(R.id.statValue);
        v.setText(value);
        if (valueColor != 0) v.setTextColor(valueColor);
        rows.addView(row);
        return v;
    }

    /** Shows or hides the red message box at the top of a screen (view_banner.xml). */
    static void banner(Activity a, String message) {
        View card = a.findViewById(R.id.bannerCard);
        if (message == null) {
            card.setVisibility(View.GONE);
        } else {
            ((TextView) a.findViewById(R.id.bannerText)).setText(message);
            card.setVisibility(View.VISIBLE);
        }
    }

    // ---- storage permission -------------------------------------------------------------

    static boolean hasStorage(Context c) {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return c.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                && c.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Opens the permission screen. Returns false if this phone has no way to grant it
     * (Android Go editions of Android 11+ have no "All files access" page).
     */
    static boolean requestStorage(Activity a, int requestCode) {
        if (Build.VERSION.SDK_INT >= 30) {
            Intent[] tries = {
                    new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                            Uri.parse("package:" + a.getPackageName())),
                    new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
            };
            for (Intent i : tries) {
                try {
                    a.startActivity(i);
                    return true;
                } catch (ActivityNotFoundException | SecurityException ignored) {
                    // try the next one
                }
            }
            return false;
        } else {
            a.requestPermissions(new String[]{
                    Manifest.permission.READ_EXTERNAL_STORAGE,
                    Manifest.permission.WRITE_EXTERNAL_STORAGE}, requestCode);
            return true;
        }
    }
}
