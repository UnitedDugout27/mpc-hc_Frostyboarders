package com.frostyborders.player;

import android.content.Context;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.util.Log;

/**
 * Black bars detection: decodes a few frames spread across the file with
 * MediaMetadataRetriever and measures them with BarDetector. Runs on a background thread.
 */
final class BarProbe {
    private static final String TAG = "FrostyBars";

    private BarProbe() {}

    /** Bars as fractions {left, top, right, bottom} of the picture as displayed, then {clear frames, frames
     *  checked} for the report. All zero if none/unsure. */
    static float[] detect(Context ctx, Uri uri, int samples, int darkness, int coverage) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            if (WebFolders.isWebUri(ctx, uri)) {   // web folder (HFS): straight from the server
                String url = WebFolders.httpUrl(ctx, uri);
                if (url == null) return new float[4];
                mmr.setDataSource(url, WebFolders.headers(WebFolders.siteOf(ctx, uri)));
            } else {
                mmr.setDataSource(ctx, uri);
            }
            long durMs = parseLong(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            int rot = (int) parseLong(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
            int codedW = (int) parseLong(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int codedH = (int) parseLong(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            if (durMs <= 0) return new float[4];
            BarDetector det = new BarDetector(darkness, coverage);
            int n = Math.max(2, Math.min(32, samples));
            boolean rotated = false;
            for (int i = 0; i < n; i++) {
                long tUs = (long) ((i + 0.5) * durMs * 1000.0 / n);
                Bitmap bmp = frameAt(mmr, tUs);
                if (bmp == null) continue;
                int w = bmp.getWidth(), h = bmp.getHeight();
                int[] px = new int[w * h];
                bmp.getPixels(px, 0, w, 0, 0, w, h);
                bmp.recycle();
                det.addFrame(BarDetector.lumaFromArgb(px), w, h);
                // Is the bitmap still in the stored (unrotated) orientation?
                rotated = (rot == 90 || rot == 270) && codedW > 0 && codedH > 0 && ((w > h) == (codedW > codedH)) && w != h;
            }
            float[] f = det.result();
            if (rotated) f = rotate(f, rot);
            Log.i(TAG, String.format(java.util.Locale.US, "bars l%.3f t%.3f r%.3f b%.3f from %d clear frames",
                    f[0], f[1], f[2], f[3], det.clearFrames()));
            return new float[]{f[0], f[1], f[2], f[3], det.clearFrames(), n};
        } catch (Exception e) {
            Log.w(TAG, "Black bars detection failed: " + e);
            return new float[4];
        } finally {
            try { mmr.release(); } catch (Exception ignored) { }
        }
    }

    private static Bitmap frameAt(MediaMetadataRetriever mmr, long tUs) {
        try {
            if (Build.VERSION.SDK_INT >= 27) {
                // Smaller frames are much faster to analyse; bars are measured as fractions.
                return mmr.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 640, 640);
            }
            return mmr.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
        } catch (Exception e) {
            return null;
        }
    }

    /** Bars measured on the stored frame -> bars on the displayed (rotated clockwise by rot) frame. */
    private static float[] rotate(float[] f, int rot) {
        if (rot == 90) return new float[]{f[3], f[0], f[1], f[2]};
        if (rot == 270) return new float[]{f[1], f[2], f[3], f[0]};
        return f;
    }

    private static long parseLong(String s) {
        try { return s == null ? 0 : Long.parseLong(s.trim()); } catch (Exception e) { return 0; }
    }
}
