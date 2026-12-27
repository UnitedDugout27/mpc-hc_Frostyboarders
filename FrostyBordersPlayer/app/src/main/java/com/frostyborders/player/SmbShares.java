package com.frostyborders.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import com.hierynomus.msdtyp.AccessMask;
import com.hierynomus.msfscc.FileAttributes;
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation;
import com.hierynomus.mserref.NtStatus;
import com.hierynomus.mssmb2.SMB2CreateDisposition;
import com.hierynomus.mssmb2.SMB2ShareAccess;
import com.hierynomus.mssmb2.SMBApiException;
import com.hierynomus.security.bc.BCSecurityProvider;
import com.hierynomus.smbj.SMBClient;
import com.hierynomus.smbj.SmbConfig;
import com.hierynomus.smbj.auth.AuthenticationContext;
import com.hierynomus.smbj.connection.Connection;
import com.hierynomus.smbj.session.Session;
import com.hierynomus.smbj.share.DiskShare;
import com.hierynomus.smbj.share.File;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Windows network shares (SMB 2/3): the saved list, connections, folder listings and files.
 * Videos on a share are played through SmbProvider, as content://<app>.smb/<share id>/<path>.
 * Saved in the app's private storage, sign-in included.
 */
final class SmbShares {
    private SmbShares() {}

    /** A saved share: \\host\share, optionally starting in a folder inside it. */
    static final class Share {
        String id, label, host, share, folder, user, pass, domain;

        String title() {
            return label != null && !label.isEmpty() ? label
                    : "\\\\" + host + "\\" + share + (folder.isEmpty() ? "" : "\\" + folder.replace('/', '\\'));
        }

        JSONObject toJson() throws Exception {
            return new JSONObject().put("id", id).put("label", label).put("host", host).put("share", share)
                    .put("folder", folder).put("user", user).put("pass", pass).put("domain", domain);
        }

        static Share fromJson(JSONObject o) {
            Share s = new Share();
            s.id = o.optString("id");
            s.label = o.optString("label");
            s.host = o.optString("host");
            s.share = o.optString("share");
            s.folder = o.optString("folder");
            s.user = o.optString("user");
            s.pass = o.optString("pass");
            s.domain = o.optString("domain");
            return s;
        }
    }

    /** One item in a share's folder. */
    static final class Item {
        final String name; final boolean dir; final long size, date;
        Item(String name, boolean dir, long size, long date) { this.name = name; this.dir = dir; this.size = size; this.date = date; }
    }

    // ---- Saved shares ----------------------------------------------------------------------------

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("smb_shares", Context.MODE_PRIVATE); }

    static List<Share> all(Context c) {
        List<Share> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(Share.fromJson(a.getJSONObject(i)));
        } catch (Exception ignored) { }
        return out;
    }

    static Share get(Context c, String id) {
        for (Share s : all(c)) if (s.id.equals(id)) return s;
        return null;
    }

    /** Adds the share, or replaces the saved one with the same id. */
    static void save(Context c, Share s) {
        if (s.id == null || s.id.isEmpty()) s.id = UUID.randomUUID().toString().substring(0, 8);
        List<Share> list = all(c);
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) if (list.get(i).id.equals(s.id)) { list.set(i, s); replaced = true; }
        if (!replaced) list.add(s);
        write(c, list);
        drop(s.id);
    }

    static void remove(Context c, String id) {
        List<Share> list = all(c);
        list.removeIf(s -> s.id.equals(id));
        write(c, list);
        drop(id);
    }

    private static void write(Context c, List<Share> list) {
        JSONArray a = new JSONArray();
        try { for (Share s : list) a.put(s.toJson()); } catch (Exception ignored) { }
        prefs(c).edit().putString("list", a.toString()).apply();
    }

    /**
     * Reads what the person typed: "192.168.1.20", "\\PC\Videos\TV", "smb://pc/videos/tv" or
     * "PC/Videos". Fills host, share and folder (share and folder may come from the share box too).
     */
    static void parseAddress(Share s, String server, String shareBox) {
        String all = (server.trim() + "/" + shareBox.trim()).replace('\\', '/');
        if (all.toLowerCase().startsWith("smb:")) all = all.substring(4);
        List<String> parts = new ArrayList<>();
        for (String p : all.split("/")) if (!p.trim().isEmpty()) parts.add(p.trim());
        s.host = parts.size() > 0 ? parts.get(0) : "";
        s.share = parts.size() > 1 ? parts.get(1) : "";
        StringBuilder f = new StringBuilder();
        for (int i = 2; i < parts.size(); i++) { if (f.length() > 0) f.append('/'); f.append(parts.get(i)); }
        s.folder = f.toString();
    }

    // ---- Connections -----------------------------------------------------------------------------

    private static SMBClient client;
    private static final Map<String, DiskShare> open = new HashMap<>();

    private static synchronized SMBClient client() {
        if (client == null) {
            client = new SMBClient(SmbConfig.builder()
                    .withSecurityProvider(new BCSecurityProvider())   // Android's own crypto lacks what SMB sign-in needs
                    .withTimeout(20, TimeUnit.SECONDS)
                    .withSoTimeout(30, TimeUnit.SECONDS)
                    .withMultiProtocolNegotiate(true)
                    .build());
        }
        return client;
    }

    /** The share, connected (reusing an open connection when it's still alive). */
    static synchronized DiskShare connect(Share s) throws IOException {
        DiskShare d = open.get(s.id);
        if (d != null && d.isConnected()) return d;
        drop(s.id);
        Connection conn = client().connect(s.host);
        AuthenticationContext auth = s.user == null || s.user.isEmpty()
                ? AuthenticationContext.guest()
                : new AuthenticationContext(s.user, s.pass == null ? new char[0] : s.pass.toCharArray(),
                        s.domain == null || s.domain.isEmpty() ? null : s.domain);
        Session session = conn.authenticate(auth);
        d = (DiskShare) session.connectShare(s.share);
        open.put(s.id, d);
        return d;
    }

    /** Forgets a connection (after an error, or when the share's details change). */
    static synchronized void drop(String id) {
        DiskShare d = open.remove(id);
        if (d != null) try { d.getTreeConnect().getSession().getConnection().close(true); } catch (Exception ignored) { }
    }

    /** A path inside the share, in the share's own form (backslashes, no leading slash). */
    static String smbPath(Share s, String sub) {
        String p = (s.folder.isEmpty() ? "" : s.folder) + (sub == null || sub.isEmpty() ? "" : (s.folder.isEmpty() ? "" : "/") + sub);
        return p.replace('/', '\\');
    }

    /** What's in a folder (sub: path below the share's starting folder, "/" between parts). */
    static List<Item> list(Share s, String sub) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                List<Item> out = new ArrayList<>();
                for (FileIdBothDirectoryInformation f : connect(s).list(smbPath(s, sub))) {
                    String n = f.getFileName();
                    if (n.equals(".") || n.equals("..") || n.startsWith(".")) continue;
                    long attr = f.getFileAttributes();
                    if ((attr & FileAttributes.FILE_ATTRIBUTE_HIDDEN.getValue()) != 0
                            || (attr & FileAttributes.FILE_ATTRIBUTE_SYSTEM.getValue()) != 0) continue;
                    boolean dir = (attr & FileAttributes.FILE_ATTRIBUTE_DIRECTORY.getValue()) != 0;
                    out.add(new Item(n, dir, f.getEndOfFile(), f.getChangeTime().toEpochMillis()));
                }
                return out;
            } catch (SMBApiException e) {
                throw e;                              // the server answered: no point retrying
            } catch (Exception e) {
                drop(s.id);                           // a stale connection: one fresh try
                if (attempt >= 1) throw e instanceof IOException ? (IOException) e : new IOException(e);
            }
        }
    }

    /** Opens a file for reading. */
    static File openFile(Share s, String sub) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                return connect(s).openFile(smbPath(s, sub), EnumSet.of(AccessMask.GENERIC_READ), null,
                        SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null);
            } catch (SMBApiException e) {
                throw e;
            } catch (Exception e) {
                drop(s.id);
                if (attempt >= 1) throw e instanceof IOException ? (IOException) e : new IOException(e);
            }
        }
    }

    /** Checks the details work: connects and lists the starting folder. Null if fine, else why not. */
    static String test(Share s) {
        try {
            drop(s.id == null ? "" : s.id);
            DiskShare d = connect(s);
            d.list(smbPath(s, ""));
            return null;
        } catch (Exception e) {
            return explain(e);
        } finally {
            if (s.id != null) drop(s.id);
        }
    }

    /** A plain-words reason for a failure. */
    static String explain(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof SMBApiException) {
                NtStatus st = ((SMBApiException) t).getStatus();
                switch (st) {
                    case STATUS_LOGON_FAILURE: return "Wrong username or password.";
                    case STATUS_ACCOUNT_RESTRICTION: return "This account can't sign in over the network (it may need a password).";
                    case STATUS_BAD_NETWORK_NAME: return "The server has no share with that name.";
                    case STATUS_ACCESS_DENIED: return "This account isn't allowed to open that share or folder.";
                    case STATUS_OBJECT_NAME_NOT_FOUND: case STATUS_OBJECT_PATH_NOT_FOUND:
                        return "That folder isn't on the share.";
                    default: return "The server said: " + st.name();
                }
            }
            if (t instanceof UnknownHostException) return "Can't find a computer with that name. Try its IP address (e.g. 192.168.1.20).";
            if (t instanceof java.net.ConnectException || t instanceof java.net.SocketTimeoutException)
                return "Can't reach that computer. Check it's on, on the same network, and file sharing is turned on.";
        }
        String m = e.getMessage();
        return "Couldn't connect" + (m != null ? ": " + m : ".");
    }

    // ---- Addresses for the players -----------------------------------------------------------------

    static String authority(Context c) { return c.getPackageName() + ".smb"; }

    /** content://<app>.smb/<share id>/<path below the starting folder> */
    static Uri uri(Context c, Share s, String sub) {
        Uri.Builder b = new Uri.Builder().scheme("content").authority(authority(c)).appendPath(s.id);
        for (String p : sub.split("/")) if (!p.isEmpty()) b.appendPath(p);
        return b.build();
    }
}
