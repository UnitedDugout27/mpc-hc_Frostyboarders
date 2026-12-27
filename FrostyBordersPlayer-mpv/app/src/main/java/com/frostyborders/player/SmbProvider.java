package com.frostyborders.player;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.ParcelFileDescriptor;
import android.os.ProxyFileDescriptorCallback;
import android.os.storage.StorageManager;
import android.provider.OpenableColumns;
import android.system.ErrnoException;
import android.system.OsConstants;
import android.util.Log;
import android.webkit.MimeTypeMap;

import com.hierynomus.smbj.share.File;

import java.io.FileNotFoundException;
import java.util.List;

/**
 * Network share videos for the players: content://<app>.smb/<share id>/<path> opens as a normal,
 * seekable file descriptor whose reads go to the share. Both players (and FFmpeg) read it like a
 * local file. Only this app can use it (not exported).
 */
public class SmbProvider extends ContentProvider {
    private static final String TAG = "FrostySmb";
    private static HandlerThread readThread;

    @Override public boolean onCreate() { return true; }

    private static synchronized Handler readHandler() {
        if (readThread == null) {
            readThread = new HandlerThread("smb-read");
            readThread.start();
        }
        return new Handler(readThread.getLooper());
    }

    /** {share, path below its starting folder} for an address, or null. */
    private SmbShares.Share shareOf(Uri uri) {
        List<String> seg = uri.getPathSegments();
        return seg.isEmpty() ? null : SmbShares.get(getContext(), seg.get(0));
    }

    private static String subPath(Uri uri) {
        List<String> seg = uri.getPathSegments();
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < seg.size(); i++) { if (sb.length() > 0) sb.append('/'); sb.append(seg.get(i)); }
        return sb.toString();
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        SmbShares.Share s = shareOf(uri);
        if (s == null) throw new FileNotFoundException("This network share isn't saved any more");
        String sub = subPath(uri);
        try {
            File f = SmbShares.openFile(s, sub);
            long size = f.getFileInformation().getStandardInformation().getEndOfFile();
            StorageManager sm = getContext().getSystemService(StorageManager.class);
            return sm.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, new Reader(s, sub, f, size), readHandler());
        } catch (Exception e) {
            Log.w(TAG, "open " + uri + ": " + e);
            throw new FileNotFoundException(SmbShares.explain(e));
        }
    }

    /** Reads from the share as the player asks; reopens the file once if the connection dropped. */
    private static final class Reader extends ProxyFileDescriptorCallback {
        private final SmbShares.Share share;
        private final String sub;
        private final long size;
        private File file;

        Reader(SmbShares.Share share, String sub, File file, long size) {
            this.share = share; this.sub = sub; this.file = file; this.size = size;
        }

        @Override public long onGetSize() { return size; }

        @Override
        public int onRead(long offset, int length, byte[] data) throws ErrnoException {
            for (int attempt = 0; ; attempt++) {
                try {
                    int done = 0;
                    while (done < length && offset + done < size) {
                        int n = file.read(data, offset + done, done, length - done);
                        if (n <= 0) break;
                        done += n;
                    }
                    return done;
                } catch (Exception e) {
                    Log.w(TAG, "read at " + offset + ": " + e);
                    if (attempt >= 1) throw new ErrnoException("read", OsConstants.EIO);
                    try {
                        try { file.close(); } catch (Exception ignored) { }
                        SmbShares.drop(share.id);
                        file = SmbShares.openFile(share, sub);
                    } catch (Exception e2) {
                        throw new ErrnoException("read", OsConstants.EIO);
                    }
                }
            }
        }

        @Override
        public void onRelease() {
            try { file.close(); } catch (Exception ignored) { }
        }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        String[] cols = projection != null ? projection : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor c = new MatrixCursor(cols);
        String name = uri.getLastPathSegment();
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = name;
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = null;   // not known without asking the server
        }
        c.addRow(row);
        return c;
    }

    @Override
    public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        int dot = name == null ? -1 : name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1).toLowerCase();
        String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
        return mime != null ? mime : "video/*";
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
