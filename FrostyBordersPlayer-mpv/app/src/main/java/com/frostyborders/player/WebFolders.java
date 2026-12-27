package com.frostyborders.player;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Web folders: Rejetto's HFS (version 3 through its file-list API; 2.x through its "list"
 * template), or any plain web folder listing (as a backup). Videos are played through
 * WebProvider, as content://<app>.web/<folder id>/<path>, read from the server with seeking.
 * Saved in the app's private storage, sign-in included.
 */
final class WebFolders {
    private WebFolders() {}

    static final class Site {
        String id, label, base, folder, user, pass;   // base: http(s)://host[:port]; folder: "Movies/TV" or ""

        String title() {
            if (label != null && !label.isEmpty()) return label;
            String host = base.replaceFirst("^https?://", "");
            return host + (folder.isEmpty() ? "" : "/" + folder);
        }

        JSONObject toJson() throws Exception {
            return new JSONObject().put("id", id).put("label", label).put("base", base).put("folder", folder)
                    .put("user", user).put("pass", pass);
        }

        static Site fromJson(JSONObject o) {
            Site s = new Site();
            s.id = o.optString("id");
            s.label = o.optString("label");
            s.base = o.optString("base");
            s.folder = o.optString("folder");
            s.user = o.optString("user");
            s.pass = o.optString("pass");
            return s;
        }
    }

    /** Folders inside are listed with a trailing "/" stripped; dir tells them apart. */
    static final class Item {
        final String name; final boolean dir; final long size, date;
        Item(String name, boolean dir, long size, long date) { this.name = name; this.dir = dir; this.size = size; this.date = date; }
    }

    static {
        // HFS signs in once and then recognises the session cookie: keeps it from checking the
        // password on every read while a video plays
        if (CookieHandler.getDefault() == null) CookieHandler.setDefault(new CookieManager());
    }

    // ---- Saved web folders -------------------------------------------------------------------------

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("web_folders", Context.MODE_PRIVATE); }

    static List<Site> all(Context c) {
        List<Site> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("list", "[]"));
            for (int i = 0; i < a.length(); i++) out.add(Site.fromJson(a.getJSONObject(i)));
        } catch (Exception ignored) { }
        return out;
    }

    static Site get(Context c, String id) {
        for (Site s : all(c)) if (s.id.equals(id)) return s;
        return null;
    }

    static void save(Context c, Site s) {
        if (s.id == null || s.id.isEmpty()) s.id = UUID.randomUUID().toString().substring(0, 8);
        List<Site> list = all(c);
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) if (list.get(i).id.equals(s.id)) { list.set(i, s); replaced = true; }
        if (!replaced) list.add(s);
        write(c, list);
    }

    static void remove(Context c, String id) {
        List<Site> list = all(c);
        list.removeIf(s -> s.id.equals(id));
        write(c, list);
    }

    private static void write(Context c, List<Site> list) {
        JSONArray a = new JSONArray();
        try { for (Site s : list) a.put(s.toJson()); } catch (Exception ignored) { }
        prefs(c).edit().putString("list", a.toString()).apply();
    }

    /** "192.168.1.20:8080", "http://pc:8080/Movies/TV" -> base + starting folder. */
    static void parseAddress(Site s, String address) {
        String a = address.trim().replace('\\', '/');
        if (!a.matches("(?i)^https?://.*")) a = "http://" + a;
        Uri u = Uri.parse(a);
        s.base = u.getScheme().toLowerCase() + "://" + u.getEncodedAuthority();
        StringBuilder f = new StringBuilder();
        for (String p : u.getPathSegments()) if (!p.isEmpty()) { if (f.length() > 0) f.append('/'); f.append(p); }
        s.folder = f.toString();
    }

    // ---- Addresses -------------------------------------------------------------------------------------

    private static String enc(String segment) {
        try {
            return URLEncoder.encode(segment, "UTF-8").replace("+", "%20");
        } catch (Exception e) { return segment; }
    }

    /** The URL path ("/Movies/My%20Film.mkv", folders ending in "/") for a path below the starting folder. */
    static String urlPath(Site s, String sub, boolean folder) {
        StringBuilder sb = new StringBuilder("/");
        String all = s.folder + (s.folder.isEmpty() || sub == null || sub.isEmpty() ? "" : "/") + (sub == null ? "" : sub);
        for (String p : all.split("/")) if (!p.isEmpty()) sb.append(enc(p)).append('/');
        if (!folder && sb.length() > 1) sb.setLength(sb.length() - 1);
        return sb.toString();
    }

    static HttpURLConnection connection(Site s, String urlPathAndQuery) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(s.base + urlPathAndQuery).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", "FrostyBordersPlayer");
        if (s.user != null && !s.user.isEmpty()) {
            String cred = s.user + ":" + (s.pass == null ? "" : s.pass);
            c.setRequestProperty("Authorization", "Basic "
                    + Base64.encodeToString(cred.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        }
        return c;
    }

    private static String readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        int total = 0;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            total += n;
            if (total > 20_000_000) break;   // a listing is never this big
        }
        return out.toString("UTF-8");
    }

    /** An HTTP failure in plain words. */
    static final class WebException extends IOException {
        WebException(String m) { super(m); }
    }

    private static String fetch(Site s, String pathAndQuery, String accept) throws IOException {
        HttpURLConnection c = connection(s, pathAndQuery);
        if (accept != null) c.setRequestProperty("Accept", accept);
        int code = c.getResponseCode();
        if (code == 401 || code == 403)
            throw new WebException(s.user == null || s.user.isEmpty()
                    ? "This folder needs a username and password." : "Wrong username or password, or this account can't open that folder.");
        if (code == 404) throw new WebException("Not found (" + code + ")");
        if (code >= 400) throw new WebException("The server answered " + code + ".");
        try (InputStream in = c.getInputStream()) { return readAll(in); }
    }

    // ---- Listing ---------------------------------------------------------------------------------------

    /** What's in a folder (sub: path below the starting folder, "/" between parts). */
    static List<Item> list(Site s, String sub) throws IOException {
        String folderPath = urlPath(s, sub, true);
        // HFS 3: the file-list API
        try {
            String json = fetch(s, "/~/api/get_file_list?uri=" + enc(folderPath), "application/json");
            JSONObject o = new JSONObject(json);
            if (o.has("list")) {
                List<Item> out = new ArrayList<>();
                JSONArray a = o.getJSONArray("list");
                for (int i = 0; i < a.length(); i++) {
                    JSONObject e = a.getJSONObject(i);
                    if (e.has("url") && !e.isNull("url") && !e.optString("url").isEmpty()) continue;   // links elsewhere
                    String n = e.optString("n");
                    boolean dir = n.endsWith("/");
                    if (dir) n = n.substring(0, n.length() - 1);
                    if (n.isEmpty() || n.startsWith(".")) continue;
                    long date = parseDate(e.optString("m", null));
                    if (date == 0) date = parseDate(e.optString("c", null));
                    out.add(new Item(n, dir, e.optLong("s", 0), date));
                }
                return out;
            }
        } catch (WebException we) {
            if (!we.getMessage().startsWith("Not found")) throw we;   // a sign-in problem: say so
        } catch (Exception ignored) { /* not HFS 3: try the others */ }

        // HFS 2.x: the "list" template gives one full address per line, folders ending in "/"
        try {
            String text = fetch(s, folderPath + "?tpl=list", null);
            if (text.trim().isEmpty() || text.trim().matches("(?s)^https?://.*")) {
                List<Item> out = new ArrayList<>();
                for (String line : text.split("\\r?\\n")) {
                    line = line.trim();
                    if (!line.matches("^https?://.*")) continue;
                    String path = Uri.parse(line).getEncodedPath();
                    Item it = childOf(folderPath, path);
                    if (it != null) out.add(it);
                }
                return out;
            }
        } catch (WebException we) {
            if (!we.getMessage().startsWith("Not found")) throw we;
        } catch (Exception ignored) { }

        // Any web folder listing: the links on the page that point one level down
        String html = fetch(s, folderPath, "text/html");
        Map<String, Item> found = new LinkedHashMap<>();
        Matcher m = Pattern.compile("(?i)href\\s*=\\s*[\"']([^\"'#]+)[\"']").matcher(html);
        while (m.find()) {
            String href = m.group(1).trim();
            if (href.startsWith("?") || href.startsWith("javascript:") || href.startsWith("mailto:")) continue;
            String path;
            if (href.matches("(?i)^https?://.*")) {
                Uri u = Uri.parse(href);
                if (!(u.getScheme() + "://" + u.getEncodedAuthority()).equalsIgnoreCase(s.base)) continue;
                path = u.getEncodedPath();
            } else if (href.startsWith("/")) {
                path = href;
            } else {
                path = folderPath + href;
            }
            int q = path.indexOf('?');
            if (q >= 0) path = path.substring(0, q);
            Item it = childOf(folderPath, path);
            if (it != null) found.put(it.name + (it.dir ? "/" : ""), it);
        }
        return new ArrayList<>(found.values());
    }

    /** The item if path is directly inside folderPath, else null. */
    private static Item childOf(String folderPath, String path) {
        if (path == null || !path.startsWith(folderPath) || path.length() == folderPath.length()) return null;
        String rest = path.substring(folderPath.length());
        boolean dir = rest.endsWith("/");
        if (dir) rest = rest.substring(0, rest.length() - 1);
        if (rest.isEmpty() || rest.contains("/")) return null;
        String name;
        try { name = URLDecoder.decode(rest.replace("+", "%2B"), "UTF-8"); } catch (Exception e) { name = rest; }
        if (name.startsWith(".") || name.startsWith("~")) return null;
        return new Item(name, dir, 0, 0);
    }

    private static long parseDate(String iso) {
        if (iso == null || iso.isEmpty() || iso.equals("null")) return 0;
        try { return java.time.Instant.parse(iso).toEpochMilli(); } catch (Exception e) { return 0; }
    }

    /** Checks the details work: lists the starting folder. Null if fine, else why not. */
    static String test(Site s) {
        try {
            list(s, "");
            return null;
        } catch (Exception e) {
            return explain(e);
        }
    }

    static String explain(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof WebException) return t.getMessage();
            if (t instanceof java.net.UnknownHostException) return "Can't find a computer with that name. Try its IP address.";
            if (t instanceof java.net.ConnectException || t instanceof java.net.SocketTimeoutException)
                return "Can't reach it. Check the address and port (HFS shows them in its window), and that HFS is running.";
            if (t instanceof javax.net.ssl.SSLException)
                return "The secure (https) connection failed. Try the http:// address instead.";
        }
        String m = e.getMessage();
        return "Couldn't connect" + (m != null ? ": " + m : ".");
    }

    // ---- Addresses for the players -----------------------------------------------------------------

    static String authority(Context c) { return c.getPackageName() + ".web"; }

    /** True for a web folder video's address (content://<app>.web/...). */
    static boolean isWebUri(Context c, Uri u) {
        return u != null && "content".equals(u.getScheme()) && authority(c).equals(u.getAuthority());
    }

    /** The saved web folder a video address belongs to, or null. */
    static Site siteOf(Context c, Uri u) {
        List<String> seg = u.getPathSegments();
        return seg.isEmpty() ? null : get(c, seg.get(0));
    }

    /** The video's real web address (the players stream it directly), or null. */
    static String httpUrl(Context c, Uri u) {
        Site s = siteOf(c, u);
        if (s == null) return null;
        List<String> seg = u.getPathSegments();
        StringBuilder sub = new StringBuilder();
        for (int i = 1; i < seg.size(); i++) { if (sub.length() > 0) sub.append('/'); sub.append(seg.get(i)); }
        return s.base + urlPath(s, sub.toString(), false);
    }

    /** The sign-in header for a site's requests (empty if none). */
    static Map<String, String> headers(Site s) {
        Map<String, String> h = new LinkedHashMap<>();
        if (s != null && s.user != null && !s.user.isEmpty()) {
            String cred = s.user + ":" + (s.pass == null ? "" : s.pass);
            h.put("Authorization", "Basic " + Base64.encodeToString(cred.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
        }
        return h;
    }

    /** content://<app>.web/<folder id>/<path below the starting folder> */
    static Uri uri(Context c, Site s, String sub) {
        Uri.Builder b = new Uri.Builder().scheme("content").authority(authority(c)).appendPath(s.id);
        for (String p : sub.split("/")) if (!p.isEmpty()) b.appendPath(p);
        return b.build();
    }
}
