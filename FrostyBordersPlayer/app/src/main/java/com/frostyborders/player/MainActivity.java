package com.frostyborders.player;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.widget.ArrayAdapter;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.preference.PreferenceManager;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Start screen: a folder browser.
 * Home lists the device's storage (internal, SD card, USB, as Android's media index sees them),
 * "All videos", any folders you added with "Add a folder", and the add button itself.
 * Back goes up one folder. The app reopens in the folder you were last in.
 */
public class MainActivity extends AppCompatActivity {

    // Row kinds
    private static final int K_FOLDER = 0, K_TREE = 1, K_VIDEO = 2, K_ADD_TREE = 3, K_ALL = 4;
    // Place kinds
    private static final int L_HOME = 0, L_PATH = 1, L_TREE = 2, L_ALL = 3;

    private static final Set<String> VIDEO_EXT = new HashSet<>(Arrays.asList(
            "mkv", "mp4", "m4v", "avi", "mov", "ts", "m2ts", "mts", "webm", "mpg", "mpeg", "vob",
            "wmv", "flv", "3gp", "ogv", "divx", "xvid", "asf"));

    /** One row in the list. */
    private static final class Entry {
        final int kind; final String name; final String path; final Uri uri; final String docId; final long dur;
        int count;
        Entry(int kind, String name, String path, Uri uri, String docId, long dur) {
            this.kind = kind; this.name = name; this.path = path; this.uri = uri; this.docId = docId; this.dur = dur;
        }
    }

    /** A place in the browser. tree/docId are for folders added with "Add a folder". */
    private static final class Loc {
        final int kind; final String title; final String path; final Uri tree; final String docId;
        int scroll;
        Loc(int kind, String title, String path, Uri tree, String docId) {
            this.kind = kind; this.title = title; this.path = path; this.tree = tree; this.docId = docId;
        }
    }

    /** A video from Android's media index. */
    private static final class Video {
        final String path; final String name; final Uri uri; final long dur;
        Video(String path, String name, Uri uri, long dur) { this.path = path; this.name = name; this.uri = uri; this.dur = dur; }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final ArrayDeque<Loc> back = new ArrayDeque<>();
    private Loc loc = home();
    private boolean havePermission;
    private ArrayAdapter<String> adapter;
    private TextView where, status;
    private ListView list;
    private PlaybackMemory memory;
    private SharedPreferences browserPrefs;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private int generation;
    private boolean firstShow = true;

    private final ActivityResultLauncher<String> askPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                havePermission = granted;
                refresh();
            });

    private final ActivityResultLauncher<String[]> openDocument =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) { ArrayList<Uri> one = new ArrayList<>(); one.add(uri); play(one, 0); }
            });

    private final ActivityResultLauncher<Uri> pickTree =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), this::addTree);

    private static Loc home() { return new Loc(L_HOME, "Folders", null, null, null); }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PreferenceManager.setDefaultValues(this, R.xml.preferences, false);
        setContentView(R.layout.activity_main);
        memory = new PlaybackMemory(this);
        browserPrefs = getSharedPreferences("browser", MODE_PRIVATE);
        where = findViewById(R.id.where);
        status = findViewById(R.id.status);
        list = findViewById(R.id.list);
        adapter = new ArrayAdapter<>(this, R.layout.item_video, R.id.name, new ArrayList<>());
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (position < entries.size()) open(entries.get(position));
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < entries.size() && loc.kind == L_HOME && entries.get(position).kind == K_TREE) {
                confirmRemoveTree(entries.get(position));
                return true;
            }
            return false;
        });
        findViewById(R.id.open).setOnClickListener(v -> openFile());
        findViewById(R.id.settings).setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (!back.isEmpty()) {
                    loc = back.pop();
                    saveLast();
                    refresh();
                } else {
                    finish();
                }
            }
        });

        restoreLast();

        String perm = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.READ_MEDIA_VIDEO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        havePermission = ContextCompat.checkSelfPermission(this, perm) == PackageManager.PERMISSION_GRANTED;
        if (!havePermission) askPermission.launch(perm);
    }

    @Override
    protected void onResume() {
        super.onResume();
        refresh();      // picks up new files and updated "resume" marks
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        io.shutdownNow();
    }

    // ---- Navigation ----------------------------------------------------------------------

    private void go(Loc next) {
        loc.scroll = list.getFirstVisiblePosition();
        back.push(loc);
        loc = next;
        saveLast();
        refresh();
    }

    private void open(Entry e) {
        switch (e.kind) {
            case K_FOLDER: go(new Loc(L_PATH, e.name, e.path, null, null)); break;
            case K_TREE:   go(new Loc(L_TREE, e.name, null, e.uri, e.docId)); break;
            case K_ALL:    go(new Loc(L_ALL, "All videos", null, null, null)); break;
            case K_ADD_TREE:
                try { pickTree.launch(null); }
                catch (ActivityNotFoundException ex) {
                    Toast.makeText(this, "This device has no folder picker. Use the storage folders listed here instead.",
                            Toast.LENGTH_LONG).show();
                }
                break;
            case K_VIDEO: {
                ArrayList<Uri> playlist = new ArrayList<>();
                int index = 0;
                for (Entry x : entries) {
                    if (x.kind != K_VIDEO) continue;
                    if (x == e) index = playlist.size();
                    playlist.add(x.uri);
                }
                play(playlist, index);
                break;
            }
            default: break;
        }
    }

    private void play(ArrayList<Uri> playlist, int index) {
        Intent i = new Intent(this, PlayerActivity.class);
        i.setData(playlist.get(index));
        i.putParcelableArrayListExtra(PlayerActivity.EXTRA_PLAYLIST, playlist);
        i.putExtra(PlayerActivity.EXTRA_INDEX, index);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(i);
    }

    private void openFile() {
        try {
            openDocument.launch(new String[]{"video/*"});
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_picker, Toast.LENGTH_LONG).show();
        }
    }

    // ---- Folders added with "Add a folder" (USB drives, SD cards, anything the picker offers) ----

    private void addTree(Uri tree) {
        if (tree == null) return;
        try {
            getContentResolver().takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (SecurityException ignored) { }
        Set<String> trees = new HashSet<>(browserPrefs.getStringSet("trees", new HashSet<>()));
        trees.add(tree.toString());
        browserPrefs.edit().putStringSet("trees", trees).apply();
        String docId = DocumentsContract.getTreeDocumentId(tree);
        go(new Loc(L_TREE, treeName(this, tree), null, tree, docId));
    }

    private void confirmRemoveTree(Entry e) {
        new AlertDialog.Builder(this)
                .setTitle("Remove \"" + e.name + "\" from the list?")
                .setMessage("The folder and its videos stay on the device.")
                .setPositiveButton("Remove", (d, w) -> {
                    Set<String> trees = new HashSet<>(browserPrefs.getStringSet("trees", new HashSet<>()));
                    trees.remove(e.uri.toString());
                    browserPrefs.edit().putStringSet("trees", trees).apply();
                    try {
                        getContentResolver().releasePersistableUriPermission(e.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) { }
                    refresh();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static String treeName(Context ctx, Uri tree) {
        try {
            Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree));
            try (Cursor c = ctx.getContentResolver().query(doc,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
                if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
            }
        } catch (Exception ignored) { }
        String id = DocumentsContract.getTreeDocumentId(tree);
        int colon = id.lastIndexOf(':');
        return colon >= 0 && colon < id.length() - 1 ? id.substring(colon + 1) : id;
    }

    // ---- Remember the last folder ------------------------------------------------------------

    private void saveLast() {
        browserPrefs.edit()
                .putInt("last_kind", loc.kind)
                .putString("last_title", loc.title)
                .putString("last_path", loc.path)
                .putString("last_tree", loc.tree == null ? null : loc.tree.toString())
                .putString("last_doc", loc.docId)
                .apply();
    }

    private void restoreLast() {
        int kind = browserPrefs.getInt("last_kind", L_HOME);
        String title = browserPrefs.getString("last_title", "");
        if (kind == L_PATH) {
            String path = browserPrefs.getString("last_path", null);
            if (path == null) return;
            // Rebuild the trail from the storage root so Back walks up folder by folder
            String root = rootOf(path + "/x");
            back.push(home());
            if (!path.equals(root) && path.startsWith(root + "/")) {
                back.push(new Loc(L_PATH, rootName(root), root, null, null));
                String[] parts = path.substring(root.length() + 1).split("/");
                StringBuilder p = new StringBuilder(root);
                for (int i = 0; i < parts.length - 1; i++) {
                    p.append('/').append(parts[i]);
                    back.push(new Loc(L_PATH, parts[i], p.toString(), null, null));
                }
            }
            loc = new Loc(L_PATH, path.equals(root) ? rootName(root) : title, path, null, null);
        } else if (kind == L_TREE) {
            String tree = browserPrefs.getString("last_tree", null), doc = browserPrefs.getString("last_doc", null);
            if (tree == null || doc == null) return;
            back.push(home());
            loc = new Loc(L_TREE, title, null, Uri.parse(tree), doc);
        } else if (kind == L_ALL) {
            back.push(home());
            loc = new Loc(L_ALL, "All videos", null, null, null);
        }
    }

    // ---- Loading -------------------------------------------------------------------------------

    private void refresh() {
        final int gen = ++generation;
        final Loc l = loc;
        final boolean perm = havePermission;
        status.setText("Loading…");
        io.execute(() -> {
            List<Entry> es;
            String error = null;
            try {
                es = build(l, perm);
            } catch (Exception ex) {
                es = new ArrayList<>();
                error = l.kind == L_TREE
                        ? "Can't open this folder any more. Go back and add it again with \"Add a folder\"."
                        : "Can't read this folder.";
            }
            final List<Entry> result = es;
            final String err = error;
            runOnUiThread(() -> { if (gen == generation && !isDestroyed()) show(l, result, err); });
        });
    }

    private void show(Loc l, List<Entry> es, String error) {
        entries.clear();
        entries.addAll(es);
        List<String> rows = new ArrayList<>();
        int videos = 0, folders = 0;
        for (Entry e : es) {
            rows.add(rowText(l, e));
            if (e.kind == K_VIDEO) videos++;
            if (e.kind == K_FOLDER || (e.kind == K_TREE && l.kind != L_HOME)) folders++;
        }
        adapter.clear();
        adapter.addAll(rows);
        adapter.notifyDataSetChanged();
        where.setText(l.kind == L_PATH ? prettyPath(l.path) : l.title);

        if (error != null) status.setText(error);
        else if (l.kind == L_HOME && !havePermission)
            status.setText(getString(R.string.no_permission) + " Folders you add still work.");
        else if (l.kind == L_HOME) status.setText("Pick a folder. Hold a folder you added to remove it.");
        else if (videos == 0 && folders == 0) status.setText(R.string.no_videos);
        else status.setText(count(folders, "folder") + (folders > 0 && videos > 0 ? ", " : "")
                + (videos > 0 || folders == 0 ? count(videos, "video") : ""));

        list.setSelection(Math.min(l.scroll, Math.max(0, rows.size() - 1)));
        if (firstShow || !list.hasFocus()) list.requestFocus();
        firstShow = false;
    }

    private String rowText(Loc l, Entry e) {
        switch (e.kind) {
            case K_FOLDER: return "📁  " + e.name + (e.count > 0 ? "   (" + e.count + ")" : "");
            case K_TREE: return (l.kind == L_HOME ? "📂  " : "📁  ") + e.name;
            case K_ALL: return "🎞  All videos   (" + e.count + ")";
            case K_ADD_TREE: return "➕  Add a folder (USB drive, SD card, …)";
            default: {
                StringBuilder sb = new StringBuilder("🎬  ").append(e.name);
                if (e.dur > 0) sb.append("   ").append(fmt(e.dur));
                long pos = memory.position(e.uri);
                if (pos > 0) sb.append("   ▶ ").append(fmt(pos));
                if (!memory.bookmarks(e.uri).isEmpty()) sb.append("   🔖");
                return sb.toString();
            }
        }
    }

    private List<Entry> build(Loc l, boolean perm) {
        List<Entry> out = new ArrayList<>();
        switch (l.kind) {
            case L_HOME: {
                List<Video> vids = perm ? queryDevice() : new ArrayList<>();
                Map<String, Integer> roots = new TreeMap<>();
                for (Video v : vids) {
                    String r = rootOf(v.path);
                    Integer n = roots.get(r);
                    roots.put(r, n == null ? 1 : n + 1);
                }
                for (Map.Entry<String, Integer> r : roots.entrySet()) {
                    Entry e = new Entry(K_FOLDER, rootName(r.getKey()), r.getKey(), null, null, 0);
                    e.count = r.getValue();
                    out.add(e);
                }
                for (String t : browserPrefs.getStringSet("trees", new HashSet<>())) {
                    Uri tree = Uri.parse(t);
                    out.add(new Entry(K_TREE, treeName(this, tree), null, tree, DocumentsContract.getTreeDocumentId(tree), 0));
                }
                if (!vids.isEmpty()) {
                    Entry all = new Entry(K_ALL, "All videos", null, null, null, 0);
                    all.count = vids.size();
                    out.add(all);
                }
                out.add(new Entry(K_ADD_TREE, "", null, null, null, 0));
                break;
            }
            case L_ALL: {
                for (Video v : queryDevice()) out.add(new Entry(K_VIDEO, v.name, v.path, v.uri, null, v.dur));
                break;
            }
            case L_PATH: {
                String prefix = l.path + "/";
                Map<String, Entry> folders = new LinkedHashMap<>();
                List<Entry> videos = new ArrayList<>();
                for (Video v : perm ? queryDevice() : new ArrayList<Video>()) {
                    if (!v.path.startsWith(prefix)) continue;
                    String rest = v.path.substring(prefix.length());
                    int slash = rest.indexOf('/');
                    if (slash < 0) {
                        videos.add(new Entry(K_VIDEO, v.name, v.path, v.uri, null, v.dur));
                    } else {
                        String name = rest.substring(0, slash);
                        Entry f = folders.get(name);
                        if (f == null) {
                            f = new Entry(K_FOLDER, name, prefix + name, null, null, 0);
                            folders.put(name, f);
                        }
                        f.count++;
                    }
                }
                List<Entry> fl = new ArrayList<>(folders.values());
                fl.sort(BY_NAME);
                videos.sort(BY_NAME);
                out.addAll(fl);
                out.addAll(videos);
                break;
            }
            case L_TREE: {
                Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(l.tree, l.docId);
                List<Entry> fl = new ArrayList<>(), videos = new ArrayList<>();
                try (Cursor c = getContentResolver().query(children, new String[]{
                        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
                    if (c == null) throw new IllegalStateException("no cursor");
                    while (c.moveToNext()) {
                        String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                        if (name == null || name.startsWith(".")) continue;
                        if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                            fl.add(new Entry(K_TREE, name, null, l.tree, id, 0));
                        } else if (isVideo(name, mime)) {
                            videos.add(new Entry(K_VIDEO, name, null,
                                    DocumentsContract.buildDocumentUriUsingTree(l.tree, id), null, 0));
                        }
                    }
                }
                fl.sort(BY_NAME);
                videos.sort(BY_NAME);
                out.addAll(fl);
                out.addAll(videos);
                break;
            }
            default: break;
        }
        return out;
    }

    /** Every video in Android's media index, newest first. */
    private List<Video> queryDevice() {
        List<Video> out = new ArrayList<>();
        String[] cols = {MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DURATION, MediaStore.Video.Media.DATA};
        try (Cursor c = getContentResolver().query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cols, null, null,
                MediaStore.Video.Media.DATE_ADDED + " DESC")) {
            if (c == null) return out;
            while (c.moveToNext()) {
                long id = c.getLong(0);
                String name = c.getString(1);
                long dur = c.isNull(2) ? 0 : c.getLong(2);
                String path = c.getString(3);
                if (path == null) continue;
                if (name == null) name = path.substring(path.lastIndexOf('/') + 1);
                out.add(new Video(path, name, ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id), dur));
            }
        } catch (Exception ignored) { }
        return out;
    }

    // ---- Small helpers --------------------------------------------------------------------------

    /** The storage a file lives on: /storage/emulated/0, /storage/1234-ABCD, ... */
    private static String rootOf(String path) {
        String[] p = path.split("/");
        if (p.length > 4 && p[1].equals("storage") && p[2].equals("emulated")) return "/storage/emulated/" + p[3];
        if (p.length > 3) return "/" + p[1] + "/" + p[2];
        int slash = path.lastIndexOf('/');
        return slash > 0 ? path.substring(0, slash) : "/";
    }

    private static String rootName(String root) {
        if (root.equals("/storage/emulated/0")) return "Internal storage";
        if (root.startsWith("/storage/emulated/")) return "Internal storage (user " + root.substring(18) + ")";
        if (root.startsWith("/storage/")) return "SD card / USB  (" + root.substring(9) + ")";
        return root;
    }

    private static String prettyPath(String path) {
        String root = rootOf(path + "/x");
        return path.equals(root) ? rootName(root) : rootName(root) + path.substring(root.length());
    }

    private static boolean isVideo(String name, String mime) {
        if (mime != null && mime.startsWith("video/")) return true;
        int dot = name.lastIndexOf('.');
        return dot >= 0 && VIDEO_EXT.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    private static String count(int n, String word) { return n + " " + word + (n == 1 ? "" : "s"); }

    /** Names in "natural" order: Episode 2 before Episode 10. */
    private static final Comparator<Entry> BY_NAME = (a, b) -> natural(a.name, b.name);

    static int natural(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char ca = a.charAt(i), cb = b.charAt(j);
            if (Character.isDigit(ca) && Character.isDigit(cb)) {
                int si = i, sj = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
                while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
                String na = a.substring(si, i).replaceFirst("^0+(?=.)", ""), nb = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
                if (na.length() != nb.length()) return na.length() - nb.length();
                int c = na.compareTo(nb);
                if (c != 0) return c;
            } else {
                int c = Character.compare(Character.toLowerCase(ca), Character.toLowerCase(cb));
                if (c != 0) return c;
                i++; j++;
            }
        }
        return (a.length() - i) - (b.length() - j);
    }

    static String fmt(long ms) {
        long s = ms / 1000, h = s / 3600, m = (s / 60) % 60, sec = s % 60;
        return h > 0 ? String.format(Locale.US, "%d:%02d:%02d", h, m, sec) : String.format(Locale.US, "%d:%02d", m, sec);
    }
}
