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

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Web folder (HFS) videos for the players: content://<app>.web/<folder id>/<path> opens as a normal,
 * seekable file descriptor. Reads come from one download kept open while the video plays in
 * order; a jump (seeking) reopens it at the new spot with an HTTP range request.
 */
public class WebProvider extends ContentProvider {
    private static final String TAG = "FrostyWeb";
    private static HandlerThread readThread;

    @Override public boolean onCreate() { return true; }

    private static synchronized Handler readHandler() {
        if (readThread == null) {
            readThread = new HandlerThread("web-read");
            readThread.start();
        }
        return new Handler(readThread.getLooper());
    }

    private static String subPath(Uri uri) {
        List<String> seg = uri.getPathSegments();
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i < seg.size(); i++) { if (sb.length() > 0) sb.append('/'); sb.append(seg.get(i)); }
        return sb.toString();
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        List<String> seg = uri.getPathSegments();
        WebFolders.Site s = seg.isEmpty() ? null : WebFolders.get(getContext(), seg.get(0));
        if (s == null) throw new FileNotFoundException("This web folder isn't saved any more");
        try {
            Reader r = new Reader(s, WebFolders.urlPath(s, subPath(uri), false));
            r.open(0);
            if (r.size <= 0) throw new IOException("The server doesn't say how big the file is, so it can't be played");
            StorageManager sm = getContext().getSystemService(StorageManager.class);
            return sm.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, r, readHandler());
        } catch (Exception e) {
            Log.w(TAG, "open " + uri + ": " + e);
            throw new FileNotFoundException(WebFolders.explain(e));
        }
    }

    private static final class Reader extends ProxyFileDescriptorCallback {
        private static final long SKIP_LIMIT = 512 * 1024;   // short jumps forward: read through instead of reconnecting
        private final WebFolders.Site site;
        private final String path;
        long size = -1;
        private HttpURLConnection conn;
        private InputStream in;
        private long pos;          // where the open download is

        Reader(WebFolders.Site site, String path) { this.site = site; this.path = path; }

        /** (Re)opens the download at offset. */
        void open(long offset) throws IOException {
            close();
            conn = WebFolders.connection(site, path);
            conn.setRequestProperty("Range", "bytes=" + offset + "-");
            int code = conn.getResponseCode();
            if (code == 401 || code == 403) throw new WebFolders.WebException("Wrong username or password, or no permission for this file.");
            if (code == 416) { pos = offset; in = null; return; }   // past the end
            if (code >= 400) throw new WebFolders.WebException("The server answered " + code + ".");
            in = conn.getInputStream();
            if (code == 206) {
                Matcher m = Pattern.compile("/(\\d+)").matcher(String.valueOf(conn.getHeaderField("Content-Range")));
                if (size < 0 && m.find()) size = Long.parseLong(m.group(1));
                pos = offset;
            } else {
                // no range support: the whole file from the start; read up to the spot
                if (size < 0) size = conn.getContentLengthLong();
                pos = 0;
                skipTo(offset);
            }
        }

        private void skipTo(long offset) throws IOException {
            byte[] junk = new byte[65536];
            while (pos < offset) {
                int n = in.read(junk, 0, (int) Math.min(junk.length, offset - pos));
                if (n <= 0) throw new IOException("ended early");
                pos += n;
            }
        }

        private void close() {
            try { if (in != null) in.close(); } catch (Exception ignored) { }
            if (conn != null) conn.disconnect();
            in = null;
            conn = null;
        }

        @Override public long onGetSize() { return size; }

        @Override
        public int onRead(long offset, int length, byte[] data) throws ErrnoException {
            if (offset >= size) return 0;
            for (int attempt = 0; ; attempt++) {
                try {
                    if (in == null || offset < pos || offset - pos > SKIP_LIMIT) open(offset);
                    else if (offset > pos) skipTo(offset);
                    if (in == null) return 0;
                    int done = 0;
                    while (done < length && pos < size) {
                        int n = in.read(data, done, length - done);
                        if (n <= 0) break;
                        done += n;
                        pos += n;
                    }
                    return done;
                } catch (Exception e) {
                    Log.w(TAG, "read at " + offset + ": " + e);
                    close();
                    if (attempt >= 1) throw new ErrnoException("read", OsConstants.EIO);
                }
            }
        }

        @Override public void onRelease() { close(); }
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sort) {
        String[] cols = projection != null ? projection : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor c = new MatrixCursor(cols);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++)
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = uri.getLastPathSegment();
        c.addRow(row);
        return c;
    }

    @Override
    public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        int dot = name == null ? -1 : name.lastIndexOf('.');
        String mime = dot < 0 ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substring(dot + 1).toLowerCase());
        return mime != null ? mime : "video/*";
    }

    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
