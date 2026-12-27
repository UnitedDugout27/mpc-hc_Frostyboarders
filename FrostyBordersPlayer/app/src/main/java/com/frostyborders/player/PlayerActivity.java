package com.frostyborders.player;

import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.opengl.GLSurfaceView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.CueGroup;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.SubtitleView;
import androidx.media3.exoplayer.SeekParameters;
import androidx.preference.PreferenceManager;

import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegMediaSourceFactory;
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegSubtitleExtractorsFactory;
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegSubtitleSourceKt;
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.FfmpegTextRendererKt;
import io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Plays a video (or the videos of a folder, in order) with FrostyBorders.
 * Touch: tap = play/pause, hold = controls (Settings can swap them); swipe up/down = volume;
 * drag left/right = seek; double-tap the left/right half = skip back/forward. Remote: see dispatchKeyEvent.
 * Remembers where each video was left, and keeps bookmarks (PlaybackMemory).
 */
public class PlayerActivity extends AppCompatActivity implements FrostyRenderer.SurfaceListener {

    static final String EXTRA_PLAYLIST = "playlist";
    static final String EXTRA_INDEX = "index";

    /** Every bottom-bar button, in the order they appear. Ids match res/values/strings.xml bar_button_values. */
    private static final String[] BUTTON_ORDER = {
            "prev", "rew", "fwd", "next", "restart", "bookmark", "bookmarks",
            "frosty", "blur", "feather", "smoothing", "grain", "side_crop", "tb_crop", "bars", "recheck", "night",
            "style", "profile", "speed", "audio", "downscale", "subs"};
    private static final int[] DOWNSCALE_STEPS = {0, 1080, 720, 540, 480};
    private static final int[] BLUR_STEPS = {0, 50, 75, 100, 150, 200, 300};           // 0 = the script's own
    private static final String[] STYLE_NAMES = {"Frosty", "Clone", "Clone zoomed", "Gradient", "Plain", "Frosty2"};
    private static final int[] FEATHER_STEPS = {0, 25, 50, 100, 150, 200, 300, 400, 540};
    private static final int[] SMOOTHING_STEPS = {0, 25, 50, 75, 90};
    private static final int[] GRAIN_STEPS = {0, 3, 5, 8, 12, 20};
    private static final int[] CROP_STEPS = {0, 100, 75, 50, 45, 30, 25};      // Disabled, To screen, 75 ... 25
    private static final int[] SPEED_PRESETS = {50, 75, 90, 100, 110, 125, 150, 175, 200};   // %

    private ExoPlayer player;
    private GLSurfaceView glView;
    private FrostyRenderer renderer;
    private FrostySettings settings;
    private PlaybackMemory memory;
    private SharedPreferences prefs;

    private View controls;
    private Button playButton, speedButton;
    private SeekBar seekBar;
    private TextView timeText, titleText;
    private LinearLayout buttonRow;
    private View buttonScroll;
    private final Map<String, Button> buttons = new LinkedHashMap<>();
    private Set<String> shownButtons = new HashSet<>();

    private ArrayList<Uri> playlist;
    private int index;
    private Uri uri;
    private boolean userSeeking;
    private int barsGeneration;
    private long lastSave;

    // Gestures
    private static final int G_NONE = 0, G_VOLUME = 1, G_SEEK = 2, G_IGNORE = 3;
    private GestureDetector gestureDetector;
    private AudioManager audio;
    private TextView gestureText;
    private int gestureMode = G_NONE;
    private float downX, downY, startVolume;
    private long seekFrom, seekTarget, lastLiveSeek;
    private int streakSide;                 // -1 left, +1 right: taps keep skipping while the streak lasts
    private long streakUntil;
    private int streakSeconds;
    private boolean swallowConfirm;         // a tap already used by the streak

    private View videoZone;                 // the video as a stop for the remote (OK, left/right)
    private String lastBarButton;           // bottom-bar button the remote was last on (down returns there)
    private android.widget.ImageView zoneIcon;   // play/pause in the middle while it has focus

    /** The icon shows what OK will do: pause while playing, play while paused. */
    private void updateZoneIcon() {
        if (zoneIcon == null) return;
        boolean playing = player != null && player.getPlayWhenReady();
        zoneIcon.setImageResource(playing ? R.drawable.ic_pause_big : R.drawable.ic_play_big);
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable hideGestureText = () -> { if (gestureText != null) gestureText.setVisibility(View.GONE); };
    private final Runnable hideControls = () -> setControlsVisible(false);
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            updateProgress();
            checkControlsAndEnd();
            applyNight();                         // also starts/stops the schedule on time
            long now = System.currentTimeMillis();
            if (now - lastSave > 10000 && player != null && player.isPlaying()) { savePosition(); lastSave = now; }
            handler.postDelayed(this, 500);
        }
    };

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        PreferenceManager.setDefaultValues(this, R.xml.preferences, false);
        Intent in = getIntent();
        playlist = in.getParcelableArrayListExtra(EXTRA_PLAYLIST);
        index = in.getIntExtra(EXTRA_INDEX, 0);
        if (playlist == null || playlist.isEmpty()) {
            playlist = new ArrayList<>();
            if (in.getData() != null) playlist.add(in.getData());
            index = 0;
        }
        if (playlist.isEmpty()) { finish(); return; }
        index = Math.max(0, Math.min(index, playlist.size() - 1));

        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        setContentView(R.layout.activity_player);
        hideSystemBars();

        prefs = PreferenceManager.getDefaultSharedPreferences(this);
        memory = new PlaybackMemory(this);
        settings = FrostySettings.load(this);
        glView = findViewById(R.id.video);
        glView.setEGLContextClientVersion(2);
        glView.setPreserveEGLContextOnPause(true);
        renderer = new FrostyRenderer(this, glView, this, settings);
        glView.setRenderer(renderer);
        glView.setRenderMode(GLSurfaceView.RENDERMODE_WHEN_DIRTY);

        controls = findViewById(R.id.controls);
        playButton = findViewById(R.id.play);
        seekBar = findViewById(R.id.seek);
        timeText = findViewById(R.id.time);
        titleText = findViewById(R.id.title);
        buttonRow = findViewById(R.id.buttons);
        videoZone = findViewById(R.id.video_zone);
        subtitleView = findViewById(R.id.subtitles);
        applySubtitleLook();                              // Settings > Subtitle look
        glView.addOnLayoutChangeListener((lv, l1, t1, r1, b1, l0, t0, r0, b0) -> updateSubtitleViewport());
        zoneIcon = findViewById(R.id.zone_icon);
        videoZone.setOnFocusChangeListener((v, has) -> {
            zoneIcon.setVisibility(has ? View.VISIBLE : View.GONE);   // the dimming comes with the focus
            updateZoneIcon();
        });
        buttonScroll = findViewById(R.id.buttons_scroll);
        gestureText = findViewById(R.id.gesture_text);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        setupGestures();
        speedButton = findViewById(R.id.speed);
        speedButton.setOnClickListener(v -> showSpeedDialog());
        playButton.setOnClickListener(v -> { togglePlay(); showControlsForAWhile(); });
        findViewById(R.id.settings).setOnClickListener(v -> startActivity(
                new Intent(this, SettingsActivity.class).putExtra(SettingsActivity.FROM_PLAYER, true)));
        prefs.edit().remove("bars_recheck_pending").apply();
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && player != null) {
                    long d = player.getDuration();
                    if (d != C.TIME_UNSET && d > 0) player.seekTo(d * progress / 1000);
                    showControlsForAWhile();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { userSeeking = true; handler.removeCallbacks(hideControls); }
            @Override public void onStopTrackingTouch(SeekBar sb) { userSeeking = false; showControlsForAWhile(); }
        });

        createPlayer(false);

        buildButtons();
        openCurrent();
    }

    // ---- The player engine ------------------------------------------------------------------

    private Surface videoSurface;        // from FrostyRenderer; handed to each new player
    private boolean ffmpegFirst;         // this file is being played with FFmpeg ahead of the device
    private boolean ffmpegReader;        // this file is opened with FFmpeg's file reader (odd containers)
    private boolean subsDecided;         // subtitles on/off already settled for this file
    private Tracks lastTracks = Tracks.EMPTY;
    private DataSource.Factory dataSources;
    private SubtitleView subtitleView;
    private java.util.List<androidx.media3.common.text.Cue> lastCues = java.util.Collections.emptyList();

    /** Settings > Subtitle look: colour, font, size and edge. */
    private void applySubtitleLook() {
        if (subtitleView == null) return;
        FrostySettings s = settings;
        int fg;
        try { fg = Color.parseColor(s.subColor); } catch (Exception e) { fg = Color.YELLOW; }
        int edgeType;
        switch (s.subEdge) {
            case "shadow": edgeType = androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_DROP_SHADOW; break;
            case "none": case "box": edgeType = androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_NONE; break;
            default: edgeType = androidx.media3.ui.CaptionStyleCompat.EDGE_TYPE_OUTLINE;
        }
        int bg = "box".equals(s.subEdge) ? 0xB0000000 : Color.TRANSPARENT;
        subtitleView.setStyle(new androidx.media3.ui.CaptionStyleCompat(fg, bg, Color.TRANSPARENT,
                edgeType, Color.BLACK, subTypeface(s.subFont)));
        subtitleView.setFractionalTextSize(androidx.media3.ui.SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * s.subSize / 100f);
        subtitleView.setApplyEmbeddedStyles(!s.subOverride);
        subtitleView.setApplyEmbeddedFontSizes(!s.subOverride);
        subtitleView.setCues(placeCues(lastCues));
    }

    private static android.graphics.Typeface subTypeface(String font) {
        String family;
        switch (font) {
            case "serif": family = "serif"; break;
            case "mono": family = "monospace"; break;
            case "condensed": family = "sans-serif-condensed"; break;
            case "casual": family = "casual"; break;
            case "cursive": family = "cursive"; break;
            case "smallcaps": family = "sans-serif-smallcaps"; break;
            default: family = "sans-serif";
        }
        return android.graphics.Typeface.create(family, android.graphics.Typeface.NORMAL);
    }

    /** Top position: text cues moved to the top of the screen (picture cues, e.g. DVD/Blu-ray, stay put). */
    private java.util.List<androidx.media3.common.text.Cue> placeCues(java.util.List<androidx.media3.common.text.Cue> in) {
        if (!settings.subTop || in.isEmpty()) return in;
        java.util.List<androidx.media3.common.text.Cue> out = new java.util.ArrayList<>(in.size());
        int line = 0;
        for (androidx.media3.common.text.Cue c : in) {
            if (c.bitmap != null || (!settings.subOverride && c.line != androidx.media3.common.text.Cue.DIMEN_UNSET
                    && c.lineType == androidx.media3.common.text.Cue.LINE_TYPE_FRACTION && c.line < 0.5f)) {
                out.add(c);                      // pictures, and styled cues already placed up top
                continue;
            }
            out.add(c.buildUpon()
                    .setLine(0.04f + 0.08f * line++, androidx.media3.common.text.Cue.LINE_TYPE_FRACTION)
                    .setLineAnchor(androidx.media3.common.text.Cue.ANCHOR_TYPE_START)
                    .build());
        }
        return out;
    }

    /**
     * ExoPlayer with FFmpeg decoders as a backup: the device's own (hardware) decoders come first and
     * FFmpeg takes any track they can't decode. ffmpegFirst puts FFmpeg ahead, for a retry when the
     * device's decoder said yes but then failed on the file.
     */
    private void createPlayer(boolean ffmpegFirst) {
        this.ffmpegFirst = ffmpegFirst;
        NextRenderersFactory renderers = new NextRenderersFactory(getApplicationContext());
        renderers.setExtensionRendererMode(ffmpegFirst
                ? DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                : DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
        renderers.setEnableDecoderFallback(true);     // a decoder that won't start: try the next one
        if (dataSources == null) {
            // Web folder (HFS) videos stream straight from the server with Media3's HTTP reader,
            // the sign-in sent with each request; everything else reads as before
            DataSource.Factory base = new DefaultDataSource.Factory(this,
                    new androidx.media3.datasource.DefaultHttpDataSource.Factory()
                            .setUserAgent("FrostyBordersPlayer")
                            .setAllowCrossProtocolRedirects(true)
                            .setConnectTimeoutMs(15000)
                            .setReadTimeoutMs(30000));
            dataSources = new androidx.media3.datasource.ResolvingDataSource.Factory(base, spec -> {
                if (!WebFolders.isWebUri(this, spec.uri)) return spec;
                String url = WebFolders.httpUrl(this, spec.uri);
                if (url == null) throw new java.io.FileNotFoundException("This web folder isn't saved any more");
                return spec.buildUpon().setUri(Uri.parse(url)).build()
                        .withAdditionalHeaders(WebFolders.headers(WebFolders.siteOf(this, spec.uri)));
            });
        }
        // Media3's readers, with FFmpeg's for ASS/PGS/VobSub subtitles (and Matroska fonts)
        DefaultMediaSourceFactory media = new DefaultMediaSourceFactory(this, new FfmpegSubtitleExtractorsFactory());
        media.setDataSourceFactory(dataSources);
        player = new ExoPlayer.Builder(this)
                .setRenderersFactory(renderers)
                .setMediaSourceFactory(FfmpegSubtitleSourceKt.withFfmpegSubtitles(media, dataSources))
                .build();
        player.addListener(playerListener);
        if (videoSurface != null) player.setVideoSurface(videoSurface);
        updateSubtitleViewport();
    }

    /** Subtitles rendered as pictures (ASS, PGS, VobSub) are drawn for the screen's size. */
    private void updateSubtitleViewport() {
        if (player == null || glView == null || glView.getWidth() <= 0) return;
        FfmpegTextRendererKt.setSubtitleViewportSize(player, glView.getWidth(), glView.getHeight());
    }

    /** The file, as Media3 reads it, or (ffmpegReader) through FFmpeg's own file reader. */
    private void setSource(long positionMs) {
        MediaItem item = MediaItem.fromUri(uri);
        if (ffmpegReader) player.setMediaSource(new FfmpegMediaSourceFactory(dataSources).createMediaSource(item), positionMs);
        else player.setMediaItem(item, positionMs);
    }

    /** Swaps the engine for one with FFmpeg first (or back), keeping the file and position. */
    private void restartPlayer(boolean ffmpegFirst, long positionMs) {
        if (player != null) { player.removeListener(playerListener); player.release(); }
        subsDecided = false;                     // a new engine: apply the subtitle default again
        createPlayer(ffmpegFirst);
        setSource(Math.max(0, positionMs));
        player.setPlaybackSpeed(settings.speed / 100f);
        player.prepare();
        player.setPlayWhenReady(true);
    }

    /** Media3 couldn't read the file's container: FFmpeg's reader may. */
    private static boolean isContainerError(int code) {
        return code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                || code == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED;
    }

    private static boolean isDecoderError(int code) {
        return code == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
                || code == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED
                || code == PlaybackException.ERROR_CODE_DECODING_FAILED
                || code == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
                || code == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED
                || code == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED;
    }

    /** "H.264 1920x1080" etc. for a track's format. */
    private static String formatName(Format f) {
        String m = f.sampleMimeType == null ? "?" : f.sampleMimeType;
        String name;
        switch (m) {
            case "video/avc": name = "H.264"; break;
            case "video/hevc": name = "HEVC (H.265)"; break;
            case "video/x-vnd.on2.vp9": name = "VP9"; break;
            case "video/x-vnd.on2.vp8": name = "VP8"; break;
            case "video/av01": name = "AV1"; break;
            case "video/mp4v-es": name = "MPEG-4 Part 2 (DivX/Xvid)"; break;
            case "video/mpeg2": name = "MPEG-2"; break;
            case "video/wvc1": case "video/x-ms-wmv": name = "VC-1 / Windows Media"; break;
            case "video/dolby-vision": name = "Dolby Vision"; break;
            case "audio/ac3": name = "AC3 (Dolby Digital)"; break;
            case "audio/eac3": case "audio/eac3-joc": name = "E-AC3 (Dolby Digital Plus)"; break;
            case "audio/true-hd": name = "Dolby TrueHD"; break;
            case "audio/vnd.dts": case "audio/vnd.dts.hd": name = "DTS"; break;
            case "audio/mp4a-latm": name = "AAC"; break;
            case "audio/mpeg": name = "MP3"; break;
            case "audio/opus": name = "Opus"; break;
            case "audio/flac": name = "FLAC"; break;
            case "audio/vorbis": name = "Vorbis"; break;
            default: name = m;
        }
        if (f.codecs != null) name += " [" + f.codecs + "]";
        if (f.width > 0 && f.height > 0) name += " " + f.width + "x" + f.height;
        return name;
    }

    /** What's in the file, for error messages: "Video: ... · Audio: ...". */
    private String describeTracks(Tracks tracks) {
        StringBuilder sb = new StringBuilder();
        for (Tracks.Group g : tracks.getGroups()) {
            int type = g.getType();
            if (type != C.TRACK_TYPE_VIDEO && type != C.TRACK_TYPE_AUDIO) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(type == C.TRACK_TYPE_VIDEO ? "Video: " : "Audio: ").append(formatName(g.getTrackFormat(0)));
            if (!g.isSupported()) sb.append(" (not supported)");
        }
        return sb.toString();
    }

    private final Player.Listener playerListener = new Player.Listener() {
            @Override public void onVideoSizeChanged(VideoSize vs) {
                // Media3 reports rotated (phone) videos already in display orientation, and the
                // rotation itself arrives in the SurfaceTexture's transform matrix.
                renderer.setVideoSize(vs.width, vs.height, vs.pixelWidthHeightRatio);
            }
            @Override public void onIsPlayingChanged(boolean playing) {
                playButton.setText(playing ? R.string.pause : R.string.play);
                updateZoneIcon();
                // Paused by you: controls stay up. Not playing only while a file loads (next file,
                // buffering): leave the hide timer running so the controls still go away
                if (playing) showControlsForAWhile();
                else if (player == null || !player.getPlayWhenReady()) setControlsVisible(true);
            }
            @Override public void onPlaybackStateChanged(int state) {
                if (state != Player.STATE_ENDED) return;
                memory.clearPosition(uri);              // finished: next time starts from the beginning
                memory.setWatched(uri, true);
                if (settings.autoNext && index + 1 < playlist.size()) playIndex(index + 1);
                else setControlsVisible(true);
            }
            @Override public void onCues(CueGroup cues) {
                lastCues = cues.cues;
                if (subtitleView != null) subtitleView.setCues(placeCues(cues.cues));
            }
            @Override public void onTracksChanged(Tracks tracks) {
                if (!tracks.getGroups().isEmpty()) lastTracks = tracks;
                applyDefaultSubtitles(tracks);
                refreshButtons();
                // The picture plays but nothing could decode the sound: say so instead of going quiet
                boolean anyAudio = false, audioOk = false;
                for (Tracks.Group g : tracks.getGroups()) {
                    if (g.getType() != C.TRACK_TYPE_AUDIO) continue;
                    anyAudio = true;
                    audioOk |= g.isSupported();
                }
                if (anyAudio && !audioOk) {
                    Toast.makeText(PlayerActivity.this, "No sound: this file's audio isn't supported\n"
                            + describeTracks(tracks), Toast.LENGTH_LONG).show();
                }
            }
            @Override public void onPlayerError(PlaybackException error) {
                // Media3 can't read this kind of file: open it with FFmpeg's reader instead
                if (!ffmpegReader && isContainerError(error.errorCode)) {
                    long pos = Math.max(0, player.getCurrentPosition());
                    ffmpegReader = true;
                    Toast.makeText(PlayerActivity.this, "Opening with FFmpeg…", Toast.LENGTH_SHORT).show();
                    handler.post(() -> restartPlayer(ffmpegFirst, pos));
                    return;
                }
                // The device's decoder took the file but failed on it: try again with FFmpeg first
                if (!ffmpegFirst && isDecoderError(error.errorCode)) {
                    long pos = player.getCurrentPosition();
                    Toast.makeText(PlayerActivity.this, "This device's decoder failed. Trying FFmpeg…",
                            Toast.LENGTH_SHORT).show();
                    handler.post(() -> restartPlayer(true, pos));
                    return;
                }
                String what = describeTracks(lastTracks);
                String why = null;                       // the underlying reason, in its own words
                for (Throwable t = error.getCause(); t != null; t = t.getCause())
                    if (t.getMessage() != null && !t.getMessage().isEmpty()) why = t.getMessage();
                showPlaybackError(error.getErrorCodeName(), why, what);
            }
        };

    /** A playback error in a dialog: the whole reason fits (pop-up messages show only two lines). */
    private void showPlaybackError(String code, String why, String tracks) {
        if (isFinishing() || isDestroyed()) return;
        String version = "";
        try { version = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) { }
        StringBuilder msg = new StringBuilder();
        if (why != null && !why.isEmpty()) msg.append(why).append("\n\n");
        if (tracks != null && !tracks.isEmpty()) msg.append(tracks).append("\n\n");
        msg.append("(").append(code).append(", app version ").append(version).append(")");
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("Can't play this video")
                .setMessage(msg.toString())
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /** From FrostyRenderer, on the GL thread: the Surface the decoder should draw into. */
    @Override
    public void onSurfaceReady(Surface surface) {
        runOnUiThread(() -> { videoSurface = surface; if (player != null) player.setVideoSurface(surface); });
    }

    @Override
    protected void onResume() {
        super.onResume();
        glView.onResume();
        hideSystemBars();
        reloadSettings();
        handler.post(tick);
        if (prefs.getBoolean("bars_recheck_pending", false)) {   // Settings > Recheck black bars now
            prefs.edit().remove("bars_recheck_pending").apply();
            handler.postDelayed(this::recheckBars, 300);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(tick);
        if (player != null) { savePosition(); player.pause(); }
        glView.onPause();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        if (player != null) { player.release(); player = null; }
        if (renderer != null) renderer.release();
    }

    // ---- Opening videos ---------------------------------------------------------------------

    private void openCurrent() {
        uri = playlist.get(index);
        String name = displayName(uri);
        titleText.setText(playlist.size() > 1 ? name + "   (" + (index + 1) + "/" + playlist.size() + ")" : name);
        memory.setRecent(playlist, index, name);   // main screen: Continue playing most recent file
        long start = settings.resume ? memory.position(uri) : 0;
        renderer.setBars(null);
        lastTracks = Tracks.EMPTY;
        subsDecided = false;
        if (subtitleView != null) subtitleView.setCues(java.util.Collections.emptyList());
        if (ffmpegFirst || ffmpegReader) {       // the last file needed FFmpeg; this one starts normally
            ffmpegReader = false;
            player.removeListener(playerListener);
            player.release();
            createPlayer(false);
        }
        setSource(start);
        player.setPlaybackSpeed(settings.speed / 100f);
        player.prepare();
        player.setPlayWhenReady(true);
        if (start > 0) Toast.makeText(this, "Resumed at " + MainActivity.fmt(start), Toast.LENGTH_SHORT).show();
        startBarDetection();
        refreshButtons();
        showControlsForAWhile();
    }

    private void playIndex(int i) {
        if (i < 0 || i >= playlist.size() || i == index) return;
        savePosition();
        index = i;
        openCurrent();
    }

    private void savePosition() {
        if (player == null || uri == null) return;
        int state = player.getPlaybackState();
        if (state == Player.STATE_IDLE || state == Player.STATE_ENDED) return;
        memory.savePosition(uri, player.getCurrentPosition(), player.getDuration());
    }

    /** Measures the black bars on the frame on screen now and crops to them until the next video. */
    private void recheckBars() {
        if (renderer == null) return;
        ++barsGeneration;                         // a whole-video check still running mustn't undo this
        renderer.recheckBars(bars -> {
            if (isFinishing()) return;
            Toast.makeText(this, bars == null ? "Recheck: this frame is too dark to find the picture edges. "
                    + "Pause on a brighter scene and try again." : barsReport(bars).replace("Black bars:", "Recheck, black bars:"),
                    Toast.LENGTH_LONG).show();
        });
    }

    private void startBarDetection() {
        final int gen = ++barsGeneration;
        if (!settings.barsDetect || settings.barsScene) { renderer.setBars(null); return; }   // scene by scene: the renderer measures
        final Uri u = uri;
        final FrostySettings s = settings;
        new Thread(() -> {
            float[] bars = BarProbe.detect(getApplicationContext(), u, s.barsSamples, s.barsDarkness, s.barsCoverage);
            runOnUiThread(() -> {
                if (gen == barsGeneration && !isFinishing() && renderer != null) {
                    renderer.setBars(bars);
                    Toast.makeText(this, barsReport(bars), Toast.LENGTH_LONG).show();
                }
            });
        }, "FrostyBars").start();
    }

    /** Re-reads the settings (after the Settings screen or a bottom-bar button changed them). */
    private void reloadSettings() {
        nightShown = new float[]{-1f, -1f, -1f};   // re-apply the night filter with the new settings
        FrostySettings fresh = FrostySettings.load(this);
        boolean barsChanged = fresh.barsDetect != settings.barsDetect || fresh.barsScene != settings.barsScene
                || fresh.barsDarkness != settings.barsDarkness
                || fresh.barsCoverage != settings.barsCoverage || fresh.barsSamples != settings.barsSamples;
        boolean speedChanged = fresh.speed != settings.speed;
        settings = fresh;
        applySubtitleLook();
        renderer.setSettings(fresh);
        if (gestureDetector != null) gestureDetector.setOnDoubleTapListener(fresh.gestures ? doubleTaps : null);
        if (speedChanged && player != null) player.setPlaybackSpeed(fresh.speed / 100f);
        if (barsChanged) startBarDetection();
        if (!buttonChoice().equals(shownButtons)) buildButtons(); else refreshButtons();
    }

    // ---- Bottom bar ----------------------------------------------------------------------------

    private Set<String> buttonChoice() {
        Set<String> chosen = prefs.getStringSet("bar_buttons", null);
        if (chosen == null) chosen = new HashSet<>(Arrays.asList(getResources().getStringArray(R.array.bar_button_defaults)));
        return new HashSet<>(chosen);
    }

    private void buildButtons() {
        shownButtons = buttonChoice();
        buttonRow.removeAllViews();
        buttons.clear();
        for (String id : BUTTON_ORDER) {
            if (!shownButtons.contains(id)) continue;
            Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
            b.setAllCaps(false);
            b.setTextColor(Color.WHITE);
            b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
            b.setSingleLine(true);
            b.setOnClickListener(v -> { onBarButton(id); showControlsForAWhile(); });
            b.setId(View.generateViewId());
            b.setNextFocusUpId(R.id.video_zone);       // up from the bottom bar: back to the video
            b.setOnFocusChangeListener((v, has) -> { if (has) lastBarButton = id; });  // remembered for "down"
            buttonRow.addView(b);
            buttons.put(id, b);
        }
        buttonScroll.setVisibility(buttons.isEmpty() ? View.GONE : View.VISIBLE);
        // Down from the video: the first bottom-bar button (none pinned: stay on the video)
        videoZone.setNextFocusDownId(buttonRow.getChildCount() > 0 ? buttonRow.getChildAt(0).getId() : R.id.video_zone);
        refreshButtons();
    }

    private void refreshButtons() {
        if (speedButton != null) speedButton.setText(speedName(settings.speed));
        if (buttons.isEmpty()) return;
        FrostySettings s = settings;
        label("prev", "⏮ Previous", index > 0);
        label("next", "Next ⏭", index + 1 < playlist.size());
        label("rew", "« " + s.seekStep + " s", true);
        label("fwd", s.seekStep + " s »", true);
        label("restart", "↺ Start over", true);
        label("bookmark", "+ Bookmark", true);
        label("bookmarks", "🔖 Bookmarks (" + memory.bookmarks(uri).size() + ")", true);
        label("frosty", "Frosty: " + (s.enabled ? "On" : "Off"), true);
        label("blur", "Blur " + (s.blur == 0 ? "auto" : String.valueOf(s.blur)), s.enabled);
        label("feather", "Feather " + s.feather, s.enabled);
        label("smoothing", s.autoTone ? "Smoothing auto" : "Smoothing " + s.smoothing + "%", s.enabled && !s.autoTone);
        label("grain", s.autoTone ? "Grain auto" : "Grain " + s.grain, s.enabled && !s.autoTone);
        label("side_crop", "Side crop: " + cropName(s.sideCrop), true);
        label("tb_crop", "Top/bottom crop: " + cropName(s.tbCrop), true);
        label("bars", "Black bars: " + (!s.barsDetect ? "Off" : s.barsScene ? "Scene" : "Whole video"), true);
        label("recheck", "⟳ Recheck bars", true);
        label("night", "Night: " + (NightFilter.ON.equals(s.nightMode) ? "On"
                : NightFilter.SCHEDULE.equals(s.nightMode)
                    ? "Timer (" + (NightFilter.active(s, java.util.Calendar.getInstance()) ? "on" : "off") + ")" : "Off"), true);
        label("style", "Style: " + STYLE_NAMES[(s.style >= 0 && s.style < STYLE_NAMES.length) ? s.style : 0], s.enabled);
        String profile = FrostyProfiles.activeName(this);
        label("profile", "Profile: " + (profile.isEmpty() ? "–" : profile), true);
        label("speed", "Speed " + speedName(settings.speed), true);
        label("audio", "Audio: " + audioName(), true);
        label("subs", "Subtitles: " + subsName(), true);
        label("downscale", "Downscale: " + (s.downscale > 0 ? s.downscale + "p" : "Off"), true);
    }

    private void label(String id, String text, boolean enabled) {
        Button b = buttons.get(id);
        if (b == null) return;
        b.setText(text);
        b.setEnabled(enabled);
        b.setAlpha(enabled ? 1f : 0.4f);
    }

    // Night filter: the video and borders through the shader, subtitles and controls through a colour filter
    private float[] nightShown;
    private void applyNight() {
        if (renderer == null || settings == null) return;
        float[] f = NightFilter.factors(settings, java.util.Calendar.getInstance());
        if (java.util.Arrays.equals(f, nightShown) && (f != null || nightShown == null)) return;
        boolean wasOn = nightShown != null;
        nightShown = f;
        renderer.setNight(f);
        android.graphics.Paint paint = null;
        if (f != null) {
            paint = new android.graphics.Paint();
            paint.setColorFilter(new android.graphics.ColorMatrixColorFilter(new float[]{
                    f[0], 0, 0, 0, 0,   0, f[1], 0, 0, 0,   0, 0, f[2], 0, 0,   0, 0, 0, 1, 0}));
        }
        for (View v : new View[]{controls, subtitleView, findViewById(R.id.video_zone)}) {
            if (v == null) continue;
            if (paint != null) v.setLayerType(View.LAYER_TYPE_HARDWARE, paint);
            else v.setLayerType(View.LAYER_TYPE_NONE, null);
        }
        if (wasOn != (f != null) && buttons.containsKey("night")) refreshButtons();
    }

    private void onBarButton(String id) {
        if (player == null) return;
        FrostySettings s = settings;
        switch (id) {
            case "prev": playIndex(index - 1); return;
            case "next": playIndex(index + 1); return;
            case "rew": seekBy(-s.seekStep * 1000L); return;
            case "fwd": seekBy(s.seekStep * 1000L); return;
            case "restart":
                player.seekTo(0);
                memory.clearPosition(uri);
                return;
            case "bookmark": addBookmark(); return;
            case "bookmarks": showBookmarks(); return;
            case "frosty": prefs.edit().putBoolean("enabled", !s.enabled).apply(); break;
            case "blur": prefs.edit().putInt("blur", nextStep(BLUR_STEPS, s.blur)).apply(); break;
            case "feather": prefs.edit().putInt("feather", nextStep(FEATHER_STEPS, s.feather)).apply(); break;
            case "smoothing": prefs.edit().putInt("smoothing", nextStep(SMOOTHING_STEPS, s.smoothing)).apply(); break;
            case "grain": prefs.edit().putInt("grain", nextStep(GRAIN_STEPS, s.grain)).apply(); break;
            case "side_crop": prefs.edit().putString("side_crop", String.valueOf(nextInList(CROP_STEPS, s.sideCrop))).apply(); break;
            case "tb_crop": prefs.edit().putString("tb_crop", String.valueOf(nextInList(CROP_STEPS, s.tbCrop))).apply(); break;
            case "night": {   // Off -> On -> Scheduled -> Off
                String next = NightFilter.OFF.equals(s.nightMode) ? NightFilter.ON
                        : NightFilter.ON.equals(s.nightMode) ? NightFilter.SCHEDULE : NightFilter.OFF;
                prefs.edit().putString("night_mode", next).apply();
                break;
            }
            case "recheck":
                recheckBars();
                break;
            case "bars": {   // Off -> Whole video -> Scene by scene -> Off
                if (!s.barsDetect) prefs.edit().putBoolean("bars_detect", true).putString("bars_mode", "file").apply();
                else if (!s.barsScene) prefs.edit().putString("bars_mode", "scene").apply();
                else prefs.edit().putBoolean("bars_detect", false).apply();
                break;
            }
            case "style":
                prefs.edit().putString("style", String.valueOf((s.style + 1) % STYLE_NAMES.length)).apply();
                break;
            case "profile": {
                int next = FrostyProfiles.next(this);
                FrostyProfiles.apply(this, next);
                Toast.makeText(this, "Profile: " + FrostyProfiles.name(this, next), Toast.LENGTH_SHORT).show();
                break;
            }
            case "speed": showSpeedDialog(); return;
            case "audio": pickAudio(); return;
            case "subs": pickSubtitles(); return;
            case "downscale": {
                int next = nextInList(DOWNSCALE_STEPS, s.downscale);
                prefs.edit().putString("downscale", String.valueOf(next)).apply();
                Toast.makeText(this, "Downscale: " + (next > 0 ? next + "p" : "Off") + downscaleReport(next), Toast.LENGTH_LONG).show();
                break;
            }
            default: return;
        }
        reloadSettings();       // a FrostyBorders setting changed: applies at once, and is saved
    }

    /** Next value up; wraps to the first. */
    private static int nextStep(int[] steps, int cur) {
        for (int v : steps) if (v > cur) return v;
        return steps[0];
    }

    /** Next value in list order; wraps. */
    private static int nextInList(int[] list, int cur) {
        for (int i = 0; i < list.length; i++) if (list[i] == cur) return list[(i + 1) % list.length];
        return list[0];
    }

    private static String cropName(int v) {
        if (v <= 0) return "Off";
        if (v >= 100) return "To screen";
        return v + "%";
    }

    /** 125 -> "1.25×", 100 -> "1×" */
    private static String speedName(int pct) {
        String s = String.format(Locale.US, "%.2f", pct / 100f).replaceAll("0+$", "").replaceAll("\\.$", "");
        return s + "×";
    }

    /** What black bars detection found, as a short message. */
    private static String barsReport(float[] b) {
        if (b == null || b.length < 4) return "Black bars: none found";
        StringBuilder sb = new StringBuilder("Black bars: ");
        String[] names = {"left", "top", "right", "bottom"};
        boolean any = false;
        for (int i = 0; i < 4; i++) {
            if (b[i] <= 0) continue;
            if (any) sb.append(", ");
            sb.append(names[i]).append(' ').append(String.format(java.util.Locale.US, "%.1f%%", b[i] * 100));
            any = true;
        }
        if (!any) sb.append("none found");
        if (b.length >= 6) sb.append(String.format(java.util.Locale.US, " (%d of %d frames clear)", (int) b[4], (int) b[5]));
        return sb.toString();
    }

    /** What Downscale does to the video playing (the renderer applies the same rule). */
    private String downscaleReport(int lines) {
        if (player == null) return "";
        VideoSize vs = player.getVideoSize();
        int w = vs.width, h = vs.height;
        if (w <= 0 || h <= 0) return "";
        if (lines <= 0) return "\n" + w + "x" + h + " at full size";
        int shortSide = Math.min(w, h);
        if (shortSide <= lines) return "\nThis video is " + w + "x" + h + ", already that small: no change";
        float f = lines / (float) shortSide;
        return "\n" + w + "x" + h + " drawn at " + Math.round(w * f) + "x" + Math.round(h * f);
    }

    // ---- Gestures ------------------------------------------------------------------------------

    private final GestureDetector.OnDoubleTapListener doubleTaps = new GestureDetector.OnDoubleTapListener() {
        @Override public boolean onSingleTapConfirmed(MotionEvent e) {
            if (swallowConfirm) { swallowConfirm = false; return true; }
            onScreenTap(false);
            return true;
        }
        @Override public boolean onDoubleTap(MotionEvent e) {
            int side = e.getX() < glView.getWidth() / 2f ? -1 : 1;
            if (System.currentTimeMillis() > streakUntil || side != streakSide) streakSeconds = 0;
            streakSide = side;
            swallowConfirm = false;         // the second tap of a pair never gets a "confirmed"
            tapSkip();
            return true;
        }
        @Override public boolean onDoubleTapEvent(MotionEvent e) { return false; }
    };

    private void setupGestures() {
        gestureDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapUp(MotionEvent e) {
                if (!settings.gestures) { onScreenTap(false); return true; }     // no double-tap: act at once
                // During a skip streak each further tap on the same side skips again, straight away
                int side = e.getX() < glView.getWidth() / 2f ? -1 : 1;
                swallowConfirm = System.currentTimeMillis() <= streakUntil && side == streakSide;
                if (swallowConfirm) tapSkip();
                return false;
            }
            @Override public void onLongPress(MotionEvent e) {
                if (gestureMode != G_VOLUME && gestureMode != G_SEEK) onScreenTap(true);
            }
        });
        gestureDetector.setOnDoubleTapListener(settings.gestures ? doubleTaps : null);
        View.OnTouchListener touch = (v, e) -> onTouch(e);
        findViewById(R.id.root).setOnTouchListener(touch);
        controls.setOnTouchListener(touch);
    }

    /** One double-tap step back or forward; the total so far shows in the middle. */
    private void tapSkip() {
        if (player == null) return;
        int step = Math.max(1, settings.doubleTapStep);
        streakSeconds += step;
        streakUntil = System.currentTimeMillis() + 700;
        seekBy(streakSide * step * 1000L);
        showGestureText(streakSide < 0 ? "« " + streakSeconds + " s" : streakSeconds + " s »", 800);
    }

    private boolean onTouch(MotionEvent e) {
        gestureDetector.onTouchEvent(e);
        if (!settings.gestures || player == null) return true;
        float density = getResources().getDisplayMetrics().density;
        int w = glView.getWidth(), h = glView.getHeight();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN: {
                downX = e.getX();
                downY = e.getY();
                // The screen edges belong to the system (back gesture, notification shade, nav bar)
                float edge = 28 * density;
                boolean nearEdge = downX < edge || downX > w - edge || downY < edge || downY > h - edge;
                gestureMode = nearEdge ? G_IGNORE : G_NONE;
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX, dy = e.getY() - downY;
                if (gestureMode == G_NONE) {
                    int slop = ViewConfiguration.get(this).getScaledTouchSlop() * 2;
                    if (Math.hypot(dx, dy) < slop) break;
                    if (Math.abs(dy) > Math.abs(dx)) {
                        gestureMode = G_VOLUME;
                        startVolume = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
                    } else {
                        gestureMode = G_SEEK;
                        seekFrom = Math.max(0, player.getCurrentPosition());
                        seekTarget = seekFrom;
                        player.setSeekParameters(SeekParameters.CLOSEST_SYNC);   // quick previews while dragging
                    }
                    downX = e.getX();
                    downY = e.getY();
                    dx = dy = 0;
                }
                if (gestureMode == G_VOLUME) dragVolume(-dy / Math.max(1, h));
                else if (gestureMode == G_SEEK) dragSeek(dx / Math.max(1, w));
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (gestureMode == G_SEEK) {
                    player.setSeekParameters(SeekParameters.EXACT);
                    player.seekTo(seekTarget);
                    updateProgress();
                    handler.removeCallbacks(hideGestureText);
                    handler.postDelayed(hideGestureText, 600);
                } else if (gestureMode == G_VOLUME) {
                    handler.removeCallbacks(hideGestureText);
                    handler.postDelayed(hideGestureText, 600);
                }
                gestureMode = G_NONE;
                break;
            default: break;
        }
        return true;
    }

    /** Swipe up/down: 60% of the screen height covers the whole volume range. */
    private void dragVolume(float fraction) {
        if (audio.isVolumeFixed()) { showGestureText("Volume is fixed on this device", 1200); return; }
        int max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
        int v = Math.round(Math.max(0, Math.min(max, startVolume + fraction / 0.6f * max)));
        if (v != audio.getStreamVolume(AudioManager.STREAM_MUSIC)) audio.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0);
        showGestureText("Volume " + (max > 0 ? Math.round(100f * v / max) : 0) + "%", 0);
    }

    /** Drag left/right: the whole screen width is Settings' "drag seeks" seconds. */
    private void dragSeek(float fraction) {
        long d = player.getDuration();
        long to = seekFrom + Math.round(fraction * settings.swipeSeekRange * 1000.0);
        to = Math.max(0, to);
        if (d != C.TIME_UNSET && d > 0) to = Math.min(to, d - 500);
        seekTarget = to;
        long now = System.currentTimeMillis();
        if (now - lastLiveSeek > 120) { player.seekTo(to); lastLiveSeek = now; }
        long delta = to - seekFrom;
        String text = (delta < 0 ? "−" : "+") + MainActivity.fmt(Math.abs(delta)) + "\n" + MainActivity.fmt(to)
                + (d != C.TIME_UNSET && d > 0 ? " / " + MainActivity.fmt(d) : "");
        showGestureText(text, 0);
    }

    /** The label in the middle of the screen; hideAfterMs 0 = stays until the finger lifts. */
    private void showGestureText(String text, long hideAfterMs) {
        gestureText.setText(text);
        gestureText.setVisibility(View.VISIBLE);
        handler.removeCallbacks(hideGestureText);
        if (hideAfterMs > 0) handler.postDelayed(hideGestureText, hideAfterMs);
    }

    // ---- Tap and speed ------------------------------------------------------------------------

    /** Tap = play/pause by default; long-press = show/hide the controls (Settings can swap them). */
    private void onScreenTap(boolean longPress) {
        boolean playPause = settings.tapPlayPause != longPress;
        if (playPause) {
            togglePlay();      // pausing brings the controls up; playing lets them fade out again
        } else if (controls.getVisibility() == View.VISIBLE) {
            setControlsVisible(false);
        } else {
            showControlsForAWhile();
        }
    }

    /** Speed dialog: a fine slider (0.25x-3x in 0.05 steps) and preset buttons. Saved for every video. */
    private void showSpeedDialog() {
        if (player == null) return;
        handler.removeCallbacks(hideControls);
        final int min = 25, max = 300, step = 5;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);

        TextView value = new TextView(this);
        value.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        value.setTextColor(Color.WHITE);
        value.setGravity(android.view.Gravity.CENTER);
        box.addView(value);

        SeekBar bar = new SeekBar(this);
        bar.setMax((max - min) / step);
        bar.setKeyProgressIncrement(1);
        box.addView(bar);

        android.widget.HorizontalScrollView scroll = new android.widget.HorizontalScrollView(this);
        LinearLayout presets = new LinearLayout(this);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        scroll.addView(presets);
        box.addView(scroll);

        final Runnable[] show = new Runnable[1];
        show[0] = () -> {
            value.setText(speedName(settings.speed));
            bar.setProgress((Math.max(min, Math.min(max, settings.speed)) - min) / step);
        };
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean fromUser) {
                if (fromUser) setSpeed(min + p * step);
                value.setText(speedName(min + p * step));
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { }
            @Override public void onStopTrackingTouch(SeekBar sb) { }
        });
        for (int pct : SPEED_PRESETS) {
            Button b = new Button(this, null, android.R.attr.borderlessButtonStyle);
            b.setAllCaps(false);
            b.setTextColor(Color.WHITE);
            b.setText(speedName(pct));
            b.setOnClickListener(v -> { setSpeed(pct); show[0].run(); });
            presets.addView(b);
        }
        show[0].run();

        new AlertDialog.Builder(this)
                .setTitle("Playback speed")
                .setView(box)
                .setPositiveButton("Done", null)
                .setNeutralButton("Normal (1×)", (d, w) -> setSpeed(100))
                .setOnDismissListener(d -> showControlsForAWhile())
                .show();
        bar.requestFocus();
    }

    private void setSpeed(int pct) {
        pct = Math.max(25, Math.min(300, pct));
        prefs.edit().putInt("speed", pct).apply();
        settings.speed = pct;
        if (player != null) player.setPlaybackSpeed(pct / 100f);
        refreshButtons();
    }

    // ---- Bookmarks --------------------------------------------------------------------------

    private void addBookmark() {
        long pos = player.getCurrentPosition();
        memory.addBookmark(uri, pos);
        Toast.makeText(this, "Bookmark added at " + MainActivity.fmt(pos), Toast.LENGTH_SHORT).show();
        refreshButtons();
    }

    private void showBookmarks() {
        final List<Long> marks = memory.bookmarks(uri);
        String[] items = new String[marks.size()];
        for (int i = 0; i < items.length; i++) items[i] = "🔖  " + MainActivity.fmt(marks.get(i));
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(marks.isEmpty() ? "Bookmarks" : "Bookmarks (hold one to delete it)")
                .setPositiveButton("Add here", (d, w) -> addBookmark())
                .setNegativeButton("Close", null);
        if (marks.isEmpty()) b.setMessage("No bookmarks in this video yet.");
        else b.setItems(items, (d, w) -> { player.seekTo(marks.get(w)); showControlsForAWhile(); });
        AlertDialog dlg = b.create();
        dlg.show();
        if (!marks.isEmpty() && dlg.getListView() != null) {
            dlg.getListView().setOnItemLongClickListener((parent, view, position, id) -> {
                memory.removeBookmark(uri, marks.get(position));
                Toast.makeText(this, "Deleted bookmark " + MainActivity.fmt(marks.get(position)), Toast.LENGTH_SHORT).show();
                dlg.dismiss();
                refreshButtons();
                return true;
            });
        }
    }

    // ---- Audio tracks -------------------------------------------------------------------------

    private List<Tracks.Group> audioGroups() {
        List<Tracks.Group> out = new ArrayList<>();
        if (player == null) return out;
        for (Tracks.Group g : player.getCurrentTracks().getGroups())
            if (g.getType() == C.TRACK_TYPE_AUDIO && g.isSupported()) out.add(g);
        return out;
    }

    private String audioName() {
        List<Tracks.Group> groups = audioGroups();
        if (groups.isEmpty()) return "–";
        for (Tracks.Group g : groups) if (g.isSelected()) return trackName(g.getTrackFormat(0), groups.indexOf(g));
        return "Auto";
    }

    private static String trackName(Format f, int i) {
        String n = f.label;
        if (n == null && f.language != null && !f.language.equals("und"))
            n = Locale.forLanguageTag(f.language).getDisplayLanguage();
        if (n == null || n.isEmpty()) n = "Track " + (i + 1);
        if (f.channelCount > 0) n += f.channelCount == 6 ? " 5.1" : f.channelCount == 8 ? " 7.1" : " " + f.channelCount + "ch";
        return n;
    }

    private List<Tracks.Group> textGroups() {
        List<Tracks.Group> out = new ArrayList<>();
        if (player == null) return out;
        for (Tracks.Group g : player.getCurrentTracks().getGroups())
            if (g.getType() == C.TRACK_TYPE_TEXT && g.isSupported()) out.add(g);
        return out;
    }

    private String subsName() {
        List<Tracks.Group> groups = textGroups();
        if (groups.isEmpty()) return "–";
        if (player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) return "Off";
        for (Tracks.Group g : groups) if (g.isSelected()) return trackName(g.getTrackFormat(0), groups.indexOf(g));
        return "Off";
    }

    /** "English · AC3 5.1", "Commentary · AAC 2ch", "English (forced) · SubRip"... */
    private static String trackLabel(Format f, int i) {
        String n = trackName(f, i);
        if ((f.selectionFlags & C.SELECTION_FLAG_FORCED) != 0) n += " (forced)";
        String m = f.sampleMimeType == null ? "" : f.sampleMimeType;
        String codec;
        switch (m) {
            case "audio/ac3": codec = "AC3"; break;
            case "audio/eac3": case "audio/eac3-joc": codec = "E-AC3"; break;
            case "audio/true-hd": codec = "TrueHD"; break;
            case "audio/vnd.dts": case "audio/vnd.dts.hd": codec = "DTS"; break;
            case "audio/mp4a-latm": codec = "AAC"; break;
            case "audio/mpeg": codec = "MP3"; break;
            case "audio/opus": codec = "Opus"; break;
            case "audio/flac": codec = "FLAC"; break;
            case "application/x-subrip": codec = "SubRip"; break;
            case "text/x-ssa": codec = "ASS/SSA"; break;
            case "application/pgs": codec = "PGS"; break;
            case "application/vobsub": codec = "VobSub"; break;
            case "text/vtt": codec = "WebVTT"; break;
            default: codec = "";
        }
        return codec.isEmpty() ? n : n + " · " + codec;
    }

    /** Audio: a list of the file's tracks to pick from. */
    private void pickAudio() {
        List<Tracks.Group> groups = audioGroups();
        if (groups.isEmpty()) { Toast.makeText(this, "This video has no audio track.", Toast.LENGTH_SHORT).show(); return; }
        String[] names = new String[groups.size()];
        int cur = -1;
        for (int i = 0; i < groups.size(); i++) {
            names[i] = trackLabel(groups.get(i).getTrackFormat(0), i);
            if (groups.get(i).isSelected()) cur = i;
        }
        new AlertDialog.Builder(this).setTitle("Audio track")
                .setSingleChoiceItems(names, cur, (d, which) -> {
                    player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                            .setOverrideForType(new TrackSelectionOverride(groups.get(which).getMediaTrackGroup(), 0))
                            .build());
                    d.dismiss();
                    refreshButtons();
                })
                .show();
    }

    /** Subtitles: Off, or one of the file's subtitle tracks. */
    private void pickSubtitles() {
        List<Tracks.Group> groups = textGroups();
        if (groups.isEmpty()) { Toast.makeText(this, "This video has no subtitles.", Toast.LENGTH_SHORT).show(); return; }
        boolean off = player.getTrackSelectionParameters().disabledTrackTypes.contains(C.TRACK_TYPE_TEXT);
        String[] names = new String[groups.size() + 1];
        names[0] = "Off";
        int cur = 0;
        for (int i = 0; i < groups.size(); i++) {
            names[i + 1] = trackLabel(groups.get(i).getTrackFormat(0), i);
            if (!off && groups.get(i).isSelected()) cur = i + 1;
        }
        new AlertDialog.Builder(this).setTitle("Subtitles")
                .setSingleChoiceItems(names, cur, (d, which) -> {
                    subsDecided = true;
                    if (which == 0) setSubtitles(null); else setSubtitles(groups.get(which - 1));
                    d.dismiss();
                    refreshButtons();
                })
                .show();
    }

    /** Shows a subtitle track, or none (null). */
    private void setSubtitles(Tracks.Group g) {
        androidx.media3.common.TrackSelectionParameters.Builder b = player.getTrackSelectionParameters().buildUpon();
        if (g == null) {
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true);
            if (subtitleView != null) subtitleView.setCues(java.util.Collections.emptyList());
        } else {
            b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
             .setOverrideForType(new TrackSelectionOverride(g.getMediaTrackGroup(), 0));
        }
        player.setTrackSelectionParameters(b.build());
    }

    /**
     * Once per file, when its tracks are known: subtitles on (Settings: on by default) with the track
     * marked default, else one in the device's language, else the first; or off.
     */
    private void applyDefaultSubtitles(Tracks tracks) {
        if (subsDecided || player == null) return;
        List<Tracks.Group> groups = new ArrayList<>();
        for (Tracks.Group g : tracks.getGroups())
            if (g.getType() == C.TRACK_TYPE_TEXT && g.isSupported()) groups.add(g);
        if (groups.isEmpty()) {
            if (!tracks.getGroups().isEmpty()) subsDecided = true;     // tracks known, none to show
            return;
        }
        subsDecided = true;
        if (!settings.subsDefault) { setSubtitles(null); return; }
        Tracks.Group pick = null;
        for (Tracks.Group g : groups)
            if ((g.getTrackFormat(0).selectionFlags & C.SELECTION_FLAG_DEFAULT) != 0) { pick = g; break; }
        if (pick == null) {
            String lang = Locale.getDefault().getLanguage();
            for (Tracks.Group g : groups) {
                String l = g.getTrackFormat(0).language;
                if (l != null && Locale.forLanguageTag(l).getLanguage().equals(lang)) { pick = g; break; }
            }
        }
        if (pick == null) pick = groups.get(0);
        setSubtitles(pick);
    }

    private void cycleAudio() {
        List<Tracks.Group> groups = audioGroups();
        if (groups.size() < 2) {
            Toast.makeText(this, "This video has only one audio track.", Toast.LENGTH_SHORT).show();
            return;
        }
        int cur = -1;
        for (int i = 0; i < groups.size(); i++) if (groups.get(i).isSelected()) cur = i;
        Tracks.Group next = groups.get((cur + 1) % groups.size());
        player.setTrackSelectionParameters(player.getTrackSelectionParameters().buildUpon()
                .setOverrideForType(new TrackSelectionOverride(next.getMediaTrackGroup(), 0))
                .build());
    }

    // ---- Controls ---------------------------------------------------------------------

    private void togglePlay() {
        if (player == null) return;
        if (player.getPlaybackState() == Player.STATE_ENDED) player.seekTo(0);
        player.setPlayWhenReady(!player.getPlayWhenReady());
        updateZoneIcon();
    }

    private void seekBy(long ms) {
        if (player == null) return;
        long d = player.getDuration();
        long to = Math.max(0, player.getCurrentPosition() + ms);
        if (d != C.TIME_UNSET && d > 0) to = Math.min(to, d - 500);
        player.seekTo(to);
        updateProgress();
    }

    private void setControlsVisible(boolean visible) {
        handler.removeCallbacks(hideControls);
        if (!visible) hideAt = 0;
        boolean wasVisible = controls.getVisibility() == View.VISIBLE;
        controls.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (visible && !wasVisible) videoZone.requestFocus();      // the remote starts on the video
        hideSystemBars();
    }

    private void showControlsForAWhile() {
        setControlsVisible(true);
        hideAt = android.os.SystemClock.uptimeMillis() + 4000;
        if (player != null && player.isPlaying() && !userSeeking) handler.postDelayed(hideControls, 4000);
    }
    private long hideAt;              // when the controls should go once the video plays (0 = keep them)

    /** Every half second: hide the controls when due, and move on from a video stuck at its end. */
    private void checkControlsAndEnd() {
        if (player == null) return;
        long now = android.os.SystemClock.uptimeMillis();
        if (hideAt > 0 && now >= hideAt && controls.getVisibility() == View.VISIBLE
                && player.isPlaying() && !userSeeking) setControlsVisible(false);
        // Some files never say they've ended (old AVIs: odd timestamps, a length that's a little
        // longer than the video): near the end, not moving for 3 seconds while it should be
        // playing -> treat it as finished
        long dur = player.getDuration(), pos = player.getCurrentPosition();
        boolean atEnd = dur > 0 && dur != C.TIME_UNSET && pos >= Math.max(dur - 30000, dur * 95 / 100)
                && player.getPlayWhenReady() && !userSeeking && player.getPlaybackState() != Player.STATE_ENDED;
        if (atEnd && Math.abs(pos - endPos) < 100) {
            if (now - endSince > 3000) {
                endSince = Long.MAX_VALUE / 2;
                memory.clearPosition(uri);
                memory.setWatched(uri, true);
                if (settings.autoNext && index + 1 < playlist.size()) playIndex(index + 1);
            }
        } else {
            endPos = atEnd ? pos : -1;
            endSince = now;
        }
    }
    private long endPos = -1, endSince;

    private void updateProgress() {
        if (player == null) return;
        long pos = Math.max(0, player.getCurrentPosition()), dur = player.getDuration();
        if (dur == C.TIME_UNSET || dur <= 0) { timeText.setText(MainActivity.fmt(pos)); return; }
        if (!userSeeking) seekBar.setProgress((int) (pos * 1000 / dur));
        timeText.setText(MainActivity.fmt(pos) + " / -" + MainActivity.fmt(Math.max(0, dur - pos)));   // elapsed / remaining
    }

    /**
     * Remote control / keyboard. With the controls hidden: OK = play/pause, left/right = seek,
     * up/down/menu = show controls. With them showing, the arrows move between the buttons.
     */
    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e);
        int k = e.getKeyCode();
        switch (k) {
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: case KeyEvent.KEYCODE_SPACE:
                togglePlay(); showControlsForAWhile(); return true;
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                if (player != null) player.setPlayWhenReady(true); return true;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                if (player != null) player.setPlayWhenReady(false); return true;
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:
                seekBy(settings.seekStep * 3000L); showControlsForAWhile(); return true;
            case KeyEvent.KEYCODE_MEDIA_REWIND:
                seekBy(-settings.seekStep * 3000L); showControlsForAWhile(); return true;
            case KeyEvent.KEYCODE_LEFT_BRACKET:
                setSpeed(settings.speed - 5); showControlsForAWhile(); return true;
            case KeyEvent.KEYCODE_RIGHT_BRACKET:
                setSpeed(settings.speed + 5); showControlsForAWhile(); return true;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                playIndex(index + 1); return true;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                playIndex(index - 1); return true;
            default: break;
        }
        if (controls.getVisibility() != View.VISIBLE) {
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    togglePlay(); showControlsForAWhile(); return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    seekBy(-settings.seekStep * 1000L); showControlsForAWhile(); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    seekBy(settings.seekStep * 1000L); showControlsForAWhile(); return true;
                case KeyEvent.KEYCODE_DPAD_UP: case KeyEvent.KEYCODE_DPAD_DOWN: case KeyEvent.KEYCODE_MENU:
                    showControlsForAWhile(); return true;
                default: break;
            }
        } else if (videoZone.hasFocus()) {
            // Controls up, the video selected: OK = play/pause, left/right = seek; up/down move on
            switch (k) {
                case KeyEvent.KEYCODE_DPAD_CENTER: case KeyEvent.KEYCODE_ENTER: case KeyEvent.KEYCODE_NUMPAD_ENTER:
                    togglePlay(); showControlsForAWhile(); return true;
                case KeyEvent.KEYCODE_DPAD_LEFT:
                    seekBy(-settings.seekStep * 1000L); showControlsForAWhile(); return true;
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                    seekBy(settings.seekStep * 1000L); showControlsForAWhile(); return true;
                case KeyEvent.KEYCODE_DPAD_DOWN: {   // back to the bottom-bar button last used
                    Button b = lastBarButton == null ? null : buttons.get(lastBarButton);
                    if (b != null && b.isEnabled() && b.getVisibility() == View.VISIBLE) {
                        if (e.getAction() == KeyEvent.ACTION_DOWN) { b.requestFocus(); showControlsForAWhile(); }
                        return true;
                    }
                    showControlsForAWhile();
                    break;
                }
                default:
                    if (k != KeyEvent.KEYCODE_BACK) showControlsForAWhile();
                    break;
            }
        } else if (k != KeyEvent.KEYCODE_BACK) {
            showControlsForAWhile();      // any key keeps the controls up a bit longer
        }
        return super.dispatchKeyEvent(e);
    }

    private void hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        WindowInsetsControllerCompat c = WindowCompat.getInsetsController(getWindow(), getWindow().getDecorView());
        c.hide(WindowInsetsCompat.Type.systemBars());
        c.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
    }

    private String displayName(Uri u) {
        try (Cursor c = getContentResolver().query(u, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null) return n;
            }
        } catch (Exception ignored) { }
        String last = u.getLastPathSegment();
        return last != null ? last : u.toString();
    }
}
