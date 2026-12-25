package com.frostyborders.player;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * Subtitle fonts for mpv: copies a few of the device's own fonts (from /system/fonts) into the
 * app's folder, which mpv uses as its subtitle font folder, and reads each one's family name so
 * mpv can be told which to use. Copying only these keeps mpv from loading every system font.
 */
final class SubFonts {
    private static final String TAG = "FrostySubFonts";
    // Settings > Subtitle look > Font: choice -> files to try, first found wins
    private static final String[][] CHOICES = {
            {"sans", "Roboto-Regular.ttf", "DroidSans.ttf", "NotoSans-Regular.ttf"},
            {"serif", "NotoSerif-Regular.ttf", "DroidSerif-Regular.ttf"},
            {"mono", "DroidSansMono.ttf", "CutiveMono.ttf"},
            {"condensed", "RobotoCondensed-Regular.ttf", "RobotoStatic-Regular.ttf"},
            {"casual", "ComingSoon.ttf"},
            {"cursive", "DancingScript-Regular.ttf", "DancingScript-Bold.ttf"},
            {"smallcaps", "CarroisGothicSC-Regular.ttf"},
    };
    private static final long MAX_BYTES = 3_000_000;   // skip anything huge

    private static File dir;
    private static final Map<String, String> families = new HashMap<>();

    private SubFonts() {}

    /** The folder for mpv's sub-fonts-dir, filled on first use. */
    static synchronized String prepare(Context ctx) {
        if (dir != null) return dir.getAbsolutePath();
        dir = new File(ctx.getFilesDir(), "subfonts");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        for (String[] c : CHOICES) {
            for (int i = 1; i < c.length; i++) {
                File src = new File("/system/fonts", c[i]);
                if (!src.canRead() || src.length() > MAX_BYTES) continue;
                File dst = new File(dir, c[i]);
                try {
                    if (!dst.exists() || dst.length() != src.length()) copy(src, dst);
                    String fam = familyName(dst);
                    if (fam != null) { families.put(c[0], fam); break; }
                } catch (Exception e) {
                    Log.w(TAG, "font " + src + ": " + e);
                }
            }
        }
        Log.i(TAG, "subtitle fonts: " + families);
        return dir.getAbsolutePath();
    }

    /** mpv's sub-font for a choice (falls back to the sans font, then mpv's own default). */
    static synchronized String family(String choice) {
        String f = families.get(choice);
        if (f == null) f = families.get("sans");
        return f != null ? f : "sans-serif";
    }

    private static void copy(File src, File dst) throws Exception {
        try (FileInputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
    }

    /** The font's family name (name table, name ID 1), as fonts are matched by it. */
    static String familyName(File f) throws Exception {
        try (RandomAccessFile r = new RandomAccessFile(f, "r")) {
            r.seek(4);
            int numTables = r.readUnsignedShort();
            long nameOff = -1;
            for (int i = 0; i < numTables; i++) {
                r.seek(12 + 16L * i);
                byte[] tag = new byte[4];
                r.readFully(tag);
                r.readInt();                               // checksum
                long off = r.readInt() & 0xFFFFFFFFL;
                if ("name".equals(new String(tag, StandardCharsets.US_ASCII))) { nameOff = off; break; }
            }
            if (nameOff < 0) return null;
            r.seek(nameOff);
            r.readUnsignedShort();                         // format
            int count = r.readUnsignedShort(), strings = r.readUnsignedShort();
            String mac = null;
            for (int i = 0; i < count; i++) {
                r.seek(nameOff + 6 + 12L * i);
                int platform = r.readUnsignedShort(), enc = r.readUnsignedShort(), lang = r.readUnsignedShort();
                int id = r.readUnsignedShort(), len = r.readUnsignedShort(), off = r.readUnsignedShort();
                if (id != 1 || len <= 0) continue;
                byte[] b = new byte[len];
                r.seek(nameOff + strings + off);
                r.readFully(b);
                if (platform == 3 || platform == 0) return new String(b, StandardCharsets.UTF_16BE);
                if (platform == 1 && mac == null) mac = new String(b, StandardCharsets.ISO_8859_1);
            }
            return mac;
        }
    }
}
