package app.phoneclone;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.net.Uri;
import android.provider.ContactsContract;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/** Exports every contact on the phone into one .vcf file, using Android's own vCard export. */
final class ContactsVcf {
    private ContactsVcf() {}

    /** Returns the .vcf file in the app's cache, or null if there are no contacts or it failed. */
    static File export(Context ctx) {
        ContentResolver cr = ctx.getContentResolver();
        File out = new File(ctx.getCacheDir(), "contacts.vcf");
        int count = 0;
        byte[] buf = new byte[16 * 1024];
        try (Cursor c = cr.query(ContactsContract.Contacts.CONTENT_URI,
                new String[]{ContactsContract.Contacts.LOOKUP_KEY}, null, null, null);
             OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
            if (c == null) return null;
            while (c.moveToNext()) {
                String key = c.getString(0);
                if (key == null) continue;
                Uri uri = Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_VCARD_URI, key);
                // One contact at a time: slower than one big request, but works on every brand.
                try (AssetFileDescriptor fd = cr.openAssetFileDescriptor(uri, "r")) {
                    if (fd == null) continue;
                    try (InputStream in = fd.createInputStream()) {
                        int r;
                        while ((r = in.read(buf)) > 0) os.write(buf, 0, r);
                        count++;
                    }
                } catch (Exception ignored) {
                    // skip a contact that cannot be exported
                }
            }
        } catch (Exception e) {
            return null;
        }
        return count > 0 ? out : null;
    }
}
