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
import android.view.KeyEvent;
import android.view.View;
import android.widget.AbsListView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.GridView;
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
    private static final int K_FOLDER = 0, K_TREE = 1, K_VIDEO = 2, K_ADD_TREE = 3, K_ALL = 4,
            K_NET = 5, K_SMB_SHARE = 6, K_SMB_DIR = 7, K_ADD_SMB = 8, K_WEB_SITE = 9, K_WEB_DIR = 10, K_ADD_WEB = 11;
    // Place kinds
    private static final int L_HOME = 0, L_PATH = 1, L_TREE = 2, L_ALL = 3, L_NET = 4, L_SMB = 5, L_WEB = 6;
    // L_WEB: like L_SMB, for a saved web folder (HFS)
    // L_SMB: docId = the saved share's id, path = folder below its starting folder ("" = top)

    private static final Set<String> VIDEO_EXT = new HashSet<>(Arrays.asList(
            "mkv", "mp4", "m4v", "avi", "mov", "ts", "m2ts", "mts", "webm", "mpg", "mpeg", "vob",
            "wmv", "flv", "3gp", "ogv", "divx", "xvid", "asf"));

    /** One row in the list. */
    private static final class Entry {
        final int kind; final String name; final String path; final Uri uri; final String docId; final long dur;
        int count;
        long date;           // last changed, ms (for sorting by date)
        int watchedCount;    // folders: videos inside watched to the end
        boolean watched;     // videos: watched to the end; folders: every video inside watched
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
        final String path; final String name; final Uri uri; final long dur; final long date;
        Video(String path, String name, Uri uri, long dur, long date) {
            this.path = path; this.name = name; this.uri = uri; this.dur = dur; this.date = date;
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final ArrayDeque<Loc> back = new ArrayDeque<>();
    private Loc loc = home();
    private boolean havePermission;
    private ArrayAdapter<String> adapter;
    private TextView where, status;
    private AbsListView list;             // the list or the grid, per Folder view
    private ListView listView;
    private GridView gridView;
    private Button continueButton;
    private String viewMode = "list", sortMode = "name";
    private boolean showDetails = true;
    private SharedPreferences prefs;
    private PlaybackMemory memory;
    private SharedPreferences browserPrefs;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private int generation;
    private boolean firstShow = true, firstLaunch = true;

    private final ActivityResultLauncher<String> askPermission =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
                havePermission = granted;
                refresh();
            });

    private final ActivityResultLauncher<String[]> openDocument =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), uri -> {
                if (uri != null) {
                    try {   // so Continue playing can open it again later
                        getContentResolver().takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) { }
                    ArrayList<Uri> one = new ArrayList<>(); one.add(uri); play(one, 0);
                }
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
        prefs = PreferenceManager.getDefaultSharedPreferences(this);
        listView = findViewById(R.id.list);
        gridView = findViewById(R.id.grid);
        for (AbsListView v : new AbsListView[]{listView, gridView}) {
            v.setOnItemClickListener((parent, view, position, id) -> {
                if (position < entries.size()) open(entries.get(position));
            });
            v.setOnItemLongClickListener((parent, view, position, id) -> {
                if (position >= entries.size()) return false;
                Entry e = entries.get(position);
                if (loc.kind == L_HOME && e.kind == K_TREE) { confirmRemoveTree(e); return true; }
                if (e.kind == K_VIDEO) { toggleWatched(e); return true; }
                if (e.kind == K_SMB_SHARE) { shareMenu(e); return true; }
                if (e.kind == K_WEB_SITE) { siteMenu(e); return true; }
                return false;
            });
        }
        applyViewMode(true);
        continueButton = findViewById(R.id.continue_button);
        continueButton.setOnClickListener(v -> continueRecent());
        findViewById(R.id.view_options).setOnClickListener(v -> showViewOptions());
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
        if (applyViewMode(false)) firstShow = true;   // Settings may have changed the Folder view
        updateContinue();
        refresh();      // picks up new files and updated "resume" marks
    }

    // ---- Continue playing most recent file -------------------------------------------------------

    private void updateContinue() {
        ArrayList<Uri> pl = memory.recentPlaylist();
        if (pl.isEmpty()) { continueButton.setVisibility(View.GONE); return; }
        int i = Math.max(0, Math.min(memory.recentIndex(), pl.size() - 1));
        long pos = memory.position(pl.get(i));
        String name = memory.recentName();
        continueButton.setText("▶  Continue playing most recent file\n" + name + (pos > 0 ? "   (from " + fmt(pos) + ")" : ""));
        continueButton.setVisibility(View.VISIBLE);
    }

    private void continueRecent() {
        ArrayList<Uri> pl = memory.recentPlaylist();
        if (pl.isEmpty()) return;
        play(pl, Math.max(0, Math.min(memory.recentIndex(), pl.size() - 1)));
    }

    // ---- Network shares ----------------------------------------------------------------------------

    private String smbWhere(Loc l) {
        SmbShares.Share sh = SmbShares.get(this, l.docId);
        if (sh == null) return l.title;
        return sh.title() + (l.path.isEmpty() ? "" : "  ›  " + l.path.replace("/", "  ›  "));
    }

    private String webWhere(Loc l) {
        WebFolders.Site st = WebFolders.get(this, l.docId);
        if (st == null) return l.title;
        return st.title() + (l.path.isEmpty() ? "" : "  ›  " + l.path.replace("/", "  ›  "));
    }

    private void siteMenu(Entry e) {
        WebFolders.Site st = WebFolders.get(this, e.docId);
        if (st == null) return;
        new AlertDialog.Builder(this).setTitle(st.title())
                .setItems(new String[]{"Change details", "Remove"}, (d, which) -> {
                    if (which == 0) editSite(st);
                    else new AlertDialog.Builder(this).setTitle("Remove " + st.title() + "?")
                            .setMessage("Only removes it from this list. Nothing on the server is changed.")
                            .setPositiveButton("Remove", (d2, w) -> { WebFolders.remove(this, st.id); refresh(); })
                            .setNegativeButton(android.R.string.cancel, null).show();
                }).show();
    }

    /** Add (st == null) or change a web folder (HFS): checks it lists before saving. */
    private void editSite(WebFolders.Site st) {
        final WebFolders.Site s = st != null ? st : new WebFolders.Site();
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        android.widget.EditText address = field(box,
                "Address, as HFS shows it (e.g. 192.168.1.20:8080), optionally with a folder (…:8080/Movies)",
                st == null ? "" : s.base + (s.folder.isEmpty() ? "" : "/" + s.folder),
                android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        android.widget.EditText user = field(box, "Username (blank if HFS doesn't ask for one)", st == null ? "" : s.user,
                android.text.InputType.TYPE_CLASS_TEXT);
        android.widget.EditText pass = field(box, "Password", st == null ? "" : s.pass,
                android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        android.widget.EditText label = field(box, "Name to show in the list (optional)", st == null ? "" : s.label,
                android.text.InputType.TYPE_CLASS_TEXT);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(st == null ? "Add a web folder (HFS)" : "Change " + st.title())
                .setView(scroll)
                .setPositiveButton("Connect and save", null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String a = address.getText().toString().trim();
            if (a.isEmpty()) { Toast.makeText(this, "Enter the address HFS shows.", Toast.LENGTH_LONG).show(); return; }
            WebFolders.Site t = new WebFolders.Site();
            t.id = s.id;
            try { WebFolders.parseAddress(t, a); }
            catch (Exception ex) { Toast.makeText(this, "That address doesn't look right.", Toast.LENGTH_LONG).show(); return; }
            t.user = user.getText().toString().trim();
            t.pass = pass.getText().toString();
            t.label = label.getText().toString().trim();
            v.setEnabled(false);
            Toast.makeText(this, "Connecting to " + t.base + "…", Toast.LENGTH_SHORT).show();
            io.execute(() -> {
                String why = WebFolders.test(t);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    v.setEnabled(true);
                    if (why != null) { Toast.makeText(this, why, Toast.LENGTH_LONG).show(); return; }
                    WebFolders.save(this, t);
                    dlg.dismiss();
                    Toast.makeText(this, "Connected. " + t.title() + " saved.", Toast.LENGTH_SHORT).show();
                    refresh();
                });
            });
        }));
        dlg.show();
    }

    private void shareMenu(Entry e) {
        SmbShares.Share sh = SmbShares.get(this, e.docId);
        if (sh == null) return;
        new AlertDialog.Builder(this).setTitle(sh.title())
                .setItems(new String[]{"Change details", "Remove"}, (d, which) -> {
                    if (which == 0) editShare(sh);
                    else new AlertDialog.Builder(this).setTitle("Remove " + sh.title() + "?")
                            .setMessage("Only removes it from this list. Nothing on the share is changed.")
                            .setPositiveButton("Remove", (d2, w) -> { SmbShares.remove(this, sh.id); refresh(); })
                            .setNegativeButton(android.R.string.cancel, null).show();
                }).show();
    }

    /** Add (sh == null) or change a network share: checks it connects before saving. */
    private void editShare(SmbShares.Share sh) {
        final SmbShares.Share s = sh != null ? sh : new SmbShares.Share();
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        android.widget.EditText server = field(box, "Computer name or IP address (e.g. 192.168.1.20 or MYPC)",
                sh == null ? "" : s.host, android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        android.widget.EditText share = field(box, "Shared folder name, optionally with a folder inside (e.g. Videos or Videos\\TV)",
                sh == null ? "" : s.share + (s.folder.isEmpty() ? "" : "\\" + s.folder.replace('/', '\\')),
                android.text.InputType.TYPE_CLASS_TEXT);
        android.widget.EditText user = field(box, "Username (blank for guest access)", sh == null ? "" : s.user,
                android.text.InputType.TYPE_CLASS_TEXT);
        android.widget.EditText pass = field(box, "Password", sh == null ? "" : s.pass,
                android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        android.widget.EditText domain = field(box, "Domain or workgroup (usually blank)", sh == null ? "" : s.domain,
                android.text.InputType.TYPE_CLASS_TEXT);
        android.widget.EditText label = field(box, "Name to show in the list (optional)", sh == null ? "" : s.label,
                android.text.InputType.TYPE_CLASS_TEXT);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(box);
        AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle(sh == null ? "Add a network share" : "Change " + sh.title())
                .setView(scroll)
                .setPositiveButton("Connect and save", null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dlg.setOnShowListener(d -> dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            SmbShares.Share t = new SmbShares.Share();
            t.id = s.id;
            SmbShares.parseAddress(t, server.getText().toString(), share.getText().toString());
            t.user = user.getText().toString().trim();
            t.pass = pass.getText().toString();
            t.domain = domain.getText().toString().trim();
            t.label = label.getText().toString().trim();
            if (t.host.isEmpty() || t.share.isEmpty()) {
                Toast.makeText(this, "Enter the computer and the shared folder's name.", Toast.LENGTH_LONG).show();
                return;
            }
            v.setEnabled(false);
            Toast.makeText(this, "Connecting to " + t.host + "…", Toast.LENGTH_SHORT).show();
            io.execute(() -> {
                String why = SmbShares.test(t);
                runOnUiThread(() -> {
                    if (isDestroyed()) return;
                    v.setEnabled(true);
                    if (why != null) { Toast.makeText(this, why, Toast.LENGTH_LONG).show(); return; }
                    SmbShares.save(this, t);
                    dlg.dismiss();
                    Toast.makeText(this, "Connected. " + t.title() + " saved.", Toast.LENGTH_SHORT).show();
                    refresh();
                });
            });
        }));
        dlg.show();
    }

    private android.widget.EditText field(android.widget.LinearLayout box, String hint, String value, int type) {
        TextView label = new TextView(this);
        label.setText(hint);
        label.setTextSize(13);
        label.setPadding(0, (int) (10 * getResources().getDisplayMetrics().density), 0, 0);
        box.addView(label);
        android.widget.EditText et = new android.widget.EditText(this);
        et.setSingleLine(true);
        et.setInputType(type);
        et.setText(value == null ? "" : value);
        box.addView(et);
        return et;
    }

    /** Hold OK on a video: mark it watched or not watched. */
    private void toggleWatched(Entry e) {
        boolean w = memory.isWatched(e.uri);
        new AlertDialog.Builder(this).setTitle(e.name)
                .setItems(new String[]{w ? "Mark as not watched" : "Mark as watched"}, (d, which) -> {
                    memory.setWatched(e.uri, !w);
                    if (!w) memory.clearPosition(e.uri);
                    refresh();
                }).show();
    }

    // ---- Folder view: list, compact list, large text or grid; sort; details ----------------------

    /** Reads the Folder view settings and switches list/grid. True if anything changed. */
    private boolean applyViewMode(boolean force) {
        String v = prefs.getString("folder_view", "list"), so = prefs.getString("folder_sort", "name");
        boolean d = prefs.getBoolean("folder_details", true);
        if (!force && v.equals(viewMode) && so.equals(sortMode) && d == showDetails) return false;
        int keep = list != null ? list.getFirstVisiblePosition() : 0;
        viewMode = v; sortMode = so; showDetails = d;
        boolean grid = "grid".equals(v);
        int item = grid ? R.layout.item_grid : "compact".equals(v) ? R.layout.item_video_compact
                : "large".equals(v) ? R.layout.item_video_large : R.layout.item_video;
        adapter = new ArrayAdapter<String>(this, item, R.id.name, new ArrayList<>()) {
            @Override public View getView(int position, View convertView, android.view.ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                boolean w = position < entries.size() && entries.get(position).watched;
                v.setAlpha(w ? 0.45f : 1f);      // watched: dimmed
                return v;
            }
        };
        listView.setVisibility(grid ? View.GONE : View.VISIBLE);
        gridView.setVisibility(grid ? View.VISIBLE : View.GONE);
        list = grid ? gridView : listView;
        if (grid) gridView.setAdapter(adapter); else listView.setAdapter(adapter);
        loc.scroll = keep;
        return true;
    }

    private static final String[] VIEW_VALUES = {"list", "compact", "large", "grid"};
    private static final String[] VIEW_NAMES = {"List", "Compact list", "Large text", "Grid"};
    private static final String[] SORT_VALUES = {"name", "name_desc", "newest", "oldest"};
    private static final String[] SORT_NAMES = {"Name (A to Z)", "Name (Z to A)", "Newest first", "Oldest first"};

    private void showViewOptions() {
        String[] items = {
                "Layout:  " + VIEW_NAMES[Math.max(0, Arrays.asList(VIEW_VALUES).indexOf(viewMode))],
                "Sort:  " + SORT_NAMES[Math.max(0, Arrays.asList(SORT_VALUES).indexOf(sortMode))],
                "Details (length, resume point, counts):  " + (showDetails ? "On" : "Off")};
        new AlertDialog.Builder(this).setTitle("Folder view").setItems(items, (d, which) -> {
            if (which == 0) pick("Layout", VIEW_NAMES, VIEW_VALUES, "folder_view", viewMode);
            else if (which == 1) pick("Sort", SORT_NAMES, SORT_VALUES, "folder_sort", sortMode);
            else { prefs.edit().putBoolean("folder_details", !showDetails).apply(); applyViewMode(false); refresh(); }
        }).show();
    }

    private void pick(String title, String[] names, String[] values, String key, String current) {
        new AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(names, Math.max(0, Arrays.asList(values).indexOf(current)), (d, which) -> {
                    prefs.edit().putString(key, values[which]).apply();
                    d.dismiss();
                    firstShow = true;
                    applyViewMode(false);
                    refresh();
                }).show();
    }

    private Comparator<Entry> order() {
        switch (sortMode) {
            case "name_desc": return (a, b) -> natural(b.name, a.name);
            case "newest": return (a, b) -> a.date != b.date ? Long.compare(b.date, a.date) : natural(a.name, b.name);
            case "oldest": return (a, b) -> a.date != b.date ? Long.compare(a.date, b.date) : natural(a.name, b.name);
            default: return BY_NAME;
        }
    }

    // ---- Page up / page down: left and right (or Page/Channel up-down) jump a screenful ----------

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN && list != null && list.hasFocus() && list.getCount() > 0) {
            int k = e.getKeyCode(), dir = 0;
            boolean grid = list == gridView;
            if (k == KeyEvent.KEYCODE_PAGE_DOWN || k == KeyEvent.KEYCODE_CHANNEL_DOWN
                    || k == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD || (!grid && k == KeyEvent.KEYCODE_DPAD_RIGHT)) dir = 1;
            if (k == KeyEvent.KEYCODE_PAGE_UP || k == KeyEvent.KEYCODE_CHANNEL_UP
                    || k == KeyEvent.KEYCODE_MEDIA_REWIND || (!grid && k == KeyEvent.KEYCODE_DPAD_LEFT)) dir = -1;
            if (dir != 0) { page(dir); return true; }
        }
        return super.dispatchKeyEvent(e);
    }

    private void page(int dir) {
        int first = list.getFirstVisiblePosition(), last = list.getLastVisiblePosition();
        int step = Math.max(1, last - first);
        if (list == gridView) step = Math.max(gridView.getNumColumns(), (step + 1) / gridView.getNumColumns() * gridView.getNumColumns());
        int cur = list.getSelectedItemPosition();
        if (cur < 0) cur = first;
        int target = Math.max(0, Math.min(list.getCount() - 1, cur + dir * step));
        if (target == cur) return;
        if (list == listView) {
            View sel = listView.getSelectedView();
            listView.setSelectionFromTop(target, sel != null ? sel.getTop() : 0);   // same spot on screen
        } else {
            gridView.setSelection(target);
        }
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
            case K_NET:    go(new Loc(L_NET, "Network shares", null, null, null)); break;
            case K_SMB_SHARE: case K_SMB_DIR:
                go(new Loc(L_SMB, e.name, e.path, null, e.docId)); break;
            case K_ADD_SMB: editShare(null); break;
            case K_WEB_SITE: case K_WEB_DIR:
                go(new Loc(L_WEB, e.name, e.path, null, e.docId)); break;
            case K_ADD_WEB: editSite(null); break;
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
        } else if (kind == L_NET) {
            back.push(home());
            loc = new Loc(L_NET, "Network shares", null, null, null);
        } else if (kind == L_SMB || kind == L_WEB) {
            String id = browserPrefs.getString("last_doc", null), path = browserPrefs.getString("last_path", "");
            String top = null;
            if (id != null && kind == L_SMB) { SmbShares.Share sh = SmbShares.get(this, id); if (sh != null) top = sh.title(); }
            if (id != null && kind == L_WEB) { WebFolders.Site st = WebFolders.get(this, id); if (st != null) top = st.title(); }
            if (top == null) return;
            back.push(home());
            back.push(new Loc(L_NET, "Network shares", null, null, null));
            // the trail inside the share, so Back walks up folder by folder
            if (path != null && !path.isEmpty()) {
                back.push(new Loc(kind, top, "", null, id));
                String[] parts = path.split("/");
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < parts.length - 1; i++) {
                    if (sb.length() > 0) sb.append('/');
                    sb.append(parts[i]);
                    back.push(new Loc(kind, parts[i], sb.toString(), null, id));
                }
            }
            loc = new Loc(kind, title, path == null ? "" : path, null, id);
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
                        : l.kind == L_SMB ? SmbShares.explain(ex) + " Hold the share in Network shares to change its details."
                        : l.kind == L_WEB ? WebFolders.explain(ex) + " Hold it in Network shares to change its details."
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
            if (e.kind == K_FOLDER || e.kind == K_SMB_DIR || e.kind == K_WEB_DIR || (e.kind == K_TREE && l.kind != L_HOME)) folders++;
        }
        adapter.clear();
        adapter.addAll(rows);
        adapter.notifyDataSetChanged();
        where.setText(l.kind == L_PATH ? prettyPath(l.path) : l.kind == L_SMB ? smbWhere(l) : l.kind == L_WEB ? webWhere(l) : l.title);

        if (error != null) status.setText(error);
        else if (l.kind == L_HOME && !havePermission)
            status.setText(getString(R.string.no_permission) + " Folders you add still work.");
        else if (l.kind == L_HOME) status.setText("Pick a folder. Hold a folder you added to remove it.");
        else if (l.kind == L_NET) status.setText(es.size() <= 2 ? "Add a Windows shared folder, or an HFS web file server."
                : "Pick one. Hold one to change or remove it.");
        else if (videos == 0 && folders == 0) status.setText(R.string.no_videos);
        else status.setText(count(folders, "folder") + (folders > 0 && videos > 0 ? ", " : "")
                + (videos > 0 || folders == 0 ? count(videos, "video") : ""));

        list.setSelection(Math.min(l.scroll, Math.max(0, rows.size() - 1)));
        if (firstLaunch && continueButton.getVisibility() == View.VISIBLE)
            continueButton.requestFocus();      // just opened: Continue is one press away      // just opened: Continue is one press away
        else if (firstShow || (!list.hasFocus() && !continueButton.hasFocus())) list.requestFocus();
        firstShow = false;
        firstLaunch = false;
    }

    private String rowText(Loc l, Entry e) {
        String icon, name, meta = "";
        switch (e.kind) {
            case K_FOLDER: icon = "📁"; name = e.name;
                if (e.count > 0) meta = e.watchedCount > 0 && e.watchedCount < e.count
                        ? "(" + e.watchedCount + " of " + e.count + " watched)" : "(" + e.count + ")";
                break;
            case K_TREE: icon = l.kind == L_HOME ? "📂" : "📁"; name = e.name; break;
            case K_ALL: icon = "🎞"; name = "All videos"; meta = "(" + e.count + ")"; break;
            case K_ADD_TREE: icon = "➕"; name = "Add a folder (USB drive, SD card, …)"; break;
            case K_NET: icon = "🌐"; name = "Network shares (Windows PC, NAS, HFS)"; break;
            case K_SMB_SHARE: icon = "🖧"; name = e.name; break;
            case K_SMB_DIR: icon = "📁"; name = e.name; break;
            case K_ADD_SMB: icon = "➕"; name = "Add a Windows shared folder"; break;
            case K_WEB_SITE: icon = "🌍"; name = e.name; break;
            case K_WEB_DIR: icon = "📁"; name = e.name; break;
            case K_ADD_WEB: icon = "➕"; name = "Add a web folder (HFS file server)"; break;
            default: {
                icon = e.watched ? "✓" : "🎬"; name = e.name;
                StringBuilder sb = new StringBuilder();
                if (e.dur > 0) sb.append(fmt(e.dur));
                long pos = memory.position(e.uri);
                if (pos > 0) sb.append(sb.length() > 0 ? "   " : "").append("▶ ").append(fmt(pos));
                if (!memory.bookmarks(e.uri).isEmpty()) sb.append(sb.length() > 0 ? "   " : "").append("🔖");
                meta = sb.toString();
            }
        }
        if (!showDetails && e.kind != K_ALL) meta = "";
        if ("grid".equals(viewMode)) return icon + "\n" + name + (meta.isEmpty() ? "" : "\n" + meta);
        return icon + "  " + name + (meta.isEmpty() ? "" : "   " + meta);
    }

    private List<Entry> build(Loc l, boolean perm) throws Exception {
        List<Entry> out = new ArrayList<>();
        switch (l.kind) {
            case L_HOME: {
                List<Video> vids = perm ? queryDevice() : new ArrayList<>();
                Map<String, Integer> roots = new TreeMap<>();
                for (Video v : vids) {
                    String r = rootOf(v.path);   // (storage list keeps its own order)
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
                out.add(new Entry(K_NET, "", null, null, null, 0));
                out.add(new Entry(K_ADD_TREE, "", null, null, null, 0));
                break;
            }
            case L_NET: {
                for (SmbShares.Share sh : SmbShares.all(this))
                    out.add(new Entry(K_SMB_SHARE, sh.title(), "", null, sh.id, 0));
                for (WebFolders.Site st : WebFolders.all(this))
                    out.add(new Entry(K_WEB_SITE, st.title(), "", null, st.id, 0));
                out.add(new Entry(K_ADD_SMB, "", null, null, null, 0));
                out.add(new Entry(K_ADD_WEB, "", null, null, null, 0));
                break;
            }
            case L_WEB: {
                WebFolders.Site st = WebFolders.get(this, l.docId);
                if (st == null) throw new IllegalStateException("This web folder was removed.");
                List<Entry> fl = new ArrayList<>(), videos = new ArrayList<>();
                for (WebFolders.Item it : WebFolders.list(st, l.path)) {
                    String sub = l.path.isEmpty() ? it.name : l.path + "/" + it.name;
                    Entry e = null;
                    if (it.dir) fl.add(e = new Entry(K_WEB_DIR, it.name, sub, null, st.id, 0));
                    else if (isVideo(it.name, null)) videos.add(e = new Entry(K_VIDEO, it.name, null, WebFolders.uri(this, st, sub), null, 0));
                    if (e != null) e.date = it.date;
                }
                fl.sort(order());
                videos.sort(order());
                out.addAll(fl);
                out.addAll(videos);
                break;
            }
            case L_SMB: {
                SmbShares.Share sh = SmbShares.get(this, l.docId);
                if (sh == null) throw new IllegalStateException("This share was removed.");
                List<Entry> fl = new ArrayList<>(), videos = new ArrayList<>();
                for (SmbShares.Item it : SmbShares.list(sh, l.path)) {
                    String sub = l.path.isEmpty() ? it.name : l.path + "/" + it.name;
                    Entry e = null;
                    if (it.dir) fl.add(e = new Entry(K_SMB_DIR, it.name, sub, null, sh.id, 0));
                    else if (isVideo(it.name, null)) videos.add(e = new Entry(K_VIDEO, it.name, null, SmbShares.uri(this, sh, sub), null, 0));
                    if (e != null) e.date = it.date;
                }
                fl.sort(order());
                videos.sort(order());
                out.addAll(fl);
                out.addAll(videos);
                break;
            }
            case L_ALL: {
                for (Video v : queryDevice()) {
                    Entry e = new Entry(K_VIDEO, v.name, v.path, v.uri, null, v.dur);
                    e.date = v.date;
                    out.add(e);
                }
                if (!"newest".equals(sortMode)) out.sort(order());   // the index already gives newest first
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
                        Entry e = new Entry(K_VIDEO, v.name, v.path, v.uri, null, v.dur);
                        e.date = v.date;
                        videos.add(e);
                    } else {
                        String name = rest.substring(0, slash);
                        Entry f = folders.get(name);
                        if (f == null) {
                            f = new Entry(K_FOLDER, name, prefix + name, null, null, 0);
                            folders.put(name, f);
                        }
                        f.count++;
                        f.date = Math.max(f.date, v.date);     // a folder's date: its newest video
                        if (memory.isWatched(v.uri)) f.watchedCount++;
                    }
                }
                List<Entry> fl = new ArrayList<>(folders.values());
                fl.sort(order());
                videos.sort(order());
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
                        DocumentsContract.Document.COLUMN_MIME_TYPE,
                        DocumentsContract.Document.COLUMN_LAST_MODIFIED}, null, null, null)) {
                    if (c == null) throw new IllegalStateException("no cursor");
                    while (c.moveToNext()) {
                        String id = c.getString(0), name = c.getString(1), mime = c.getString(2);
                        long date = c.isNull(3) ? 0 : c.getLong(3);
                        if (name == null || name.startsWith(".")) continue;
                        Entry e = null;
                        if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                            fl.add(e = new Entry(K_TREE, name, null, l.tree, id, 0));
                        } else if (isVideo(name, mime)) {
                            videos.add(e = new Entry(K_VIDEO, name, null,
                                    DocumentsContract.buildDocumentUriUsingTree(l.tree, id), null, 0));
                        }
                        if (e != null) e.date = date;
                    }
                }
                fl.sort(order());
                videos.sort(order());
                out.addAll(fl);
                out.addAll(videos);
                break;
            }
            default: break;
        }
        for (Entry e : out) {
            if (e.kind == K_VIDEO) e.watched = memory.isWatched(e.uri);
            else if (e.kind == K_FOLDER) e.watched = e.count > 0 && e.watchedCount >= e.count;
        }
        return out;
    }

    /** Every video in Android's media index, newest first. */
    private List<Video> queryDevice() {
        List<Video> out = new ArrayList<>();
        String[] cols = {MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME,
                MediaStore.Video.Media.DURATION, MediaStore.Video.Media.DATA, MediaStore.Video.Media.DATE_MODIFIED};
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
                long date = c.isNull(4) ? 0 : c.getLong(4) * 1000L;
                out.add(new Video(path, name, ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id), dur, date));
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
