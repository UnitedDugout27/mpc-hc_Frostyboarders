package com.frostyborders.player;

import android.content.Context;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Log;
import android.view.Surface;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.SimpleBasePlayer;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;

import com.google.common.collect.ImmutableList;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;

import java.util.List;
import java.util.Locale;

import dev.jdtech.mpv.MPVLib;

/**
 * libmpv (mpv + FFmpeg) dressed as a Media3 Player, so the rest of the app (controls, track
 * pickers, bookmarks, black bars) works unchanged. mpv decodes (hardware where the device can,
 * FFmpeg in software otherwise), renders the picture with its subtitles into FrostyRenderer's
 * Surface at the video's own size, and FrostyRenderer draws the borders from it as before.
 *
 * All calls on the main thread; mpv's events arrive on its own thread and are posted here.
 */
final class MpvPlayer extends SimpleBasePlayer implements MPVLib.EventObserver, MPVLib.LogObserver {
    private static final String TAG = "MpvPlayer";

    private static final Commands COMMANDS = new Commands.Builder().addAll(
            COMMAND_PLAY_PAUSE, COMMAND_PREPARE, COMMAND_STOP, COMMAND_RELEASE,
            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, COMMAND_SEEK_TO_DEFAULT_POSITION,
            COMMAND_SET_SPEED_AND_PITCH, COMMAND_SET_MEDIA_ITEM, COMMAND_CHANGE_MEDIA_ITEMS,
            COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_TIMELINE, COMMAND_GET_TRACKS,
            COMMAND_SET_TRACK_SELECTION_PARAMETERS, COMMAND_SET_VIDEO_SURFACE).build();

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    @Nullable private MPVLib mpv;

    // What the Player reports (main thread)
    @Nullable private MediaItem item;
    private long startMs;
    private boolean playWhenReady;
    private int state = STATE_IDLE;
    private boolean loaded;              // the current file opened (FILE_LOADED seen)
    private volatile double posSec;
    private double durSec;
    private boolean seekable;
    private float speed = 1f;
    private VideoSize videoSize = VideoSize.UNKNOWN;
    private Tracks tracks = Tracks.EMPTY;
    private TrackSelectionParameters params = TrackSelectionParameters.DEFAULT;
    @Nullable private PlaybackException error;
    private int maxLines = 1080;         // the picture mpv draws is at most this tall (Downscale / cap)
    private int videoW, videoH;          // the video's display size, from mpv

    /** How mpv hands pictures to the app (Settings > mpv video output); test which one works. */
    static final String OUT_GPU = "gpu", OUT_GPU_NOSYNC = "gpu-nosync", OUT_DIRECT = "direct";
    private final String output;

    MpvPlayer(Context context) { this(context, OUT_GPU_NOSYNC); }

    MpvPlayer(Context context, String output) {
        super(Looper.getMainLooper());
        this.output = output;
        this.context = context.getApplicationContext();
        mpv = MPVLib.create(this.context);
        if (mpv == null) {
            error = new PlaybackException("mpv could not start on this device", null,
                    PlaybackException.ERROR_CODE_UNSPECIFIED);
            return;
        }
        // Like mpv-android: draw with OpenGL ES into the Surface; hardware decoding where the device
        // has it (copied back so mpv can draw subtitles on it), FFmpeg in software for the rest.
        mpv.setOptionString("vo", "gpu");
        mpv.setOptionString("gpu-context", "android");
        mpv.setOptionString("opengl-es", "yes");
        mpv.setOptionString("hwdec", "mediacodec-copy");
        mpv.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1");
        mpv.setOptionString("ao", "audiotrack,opensles");
        mpv.setOptionString("idle", "yes");
        mpv.setOptionString("force-window", "no");
        mpv.setOptionString("keep-open", "yes");          // stay on the last frame at the end
        mpv.setOptionString("keepaspect", "no");          // the Surface is the video's own shape
        mpv.setOptionString("input-default-bindings", "no");
        mpv.setOptionString("osd-level", "0");
        mpv.setOptionString("save-position-on-quit", "no");
        mpv.setOptionString("tls-verify", "no");
        mpv.setOptionString("demuxer-max-bytes", "64MiB");
        mpv.setOptionString("demuxer-max-back-bytes", "32MiB");
        if (OUT_GPU_NOSYNC.equals(output)) {
            // Don't wait for the screen: this Surface feeds the app's renderer, not a display, so
            // waiting for it to "show" a picture (vsync, frames in flight) can stall mpv for good
            mpv.setOptionString("opengl-swapinterval", "0");
            mpv.setOptionString("swapchain-depth", "1");
            mpv.setOptionString("video-sync", "audio");
        } else if (OUT_DIRECT.equals(output)) {
            // The device's hardware decoder draws straight into the Surface (no subtitles drawn)
            mpv.setOptionString("hwdec", "mediacodec");
            mpv.setOptionString("vo", "mediacodec_embed");
        }
        mpv.setOptionString("sub-fonts-dir", SubFonts.prepare(this.context));   // a few of the device's fonts
        mpv.init();
        mpv.addObserver(this);
        mpv.addLogObserver(this);
        mpv.observeProperty("time-pos", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE);
        mpv.observeProperty("duration", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE);
        mpv.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG);
        mpv.observeProperty("eof-reached", MPVLib.MpvFormat.MPV_FORMAT_FLAG);
        mpv.observeProperty("seekable", MPVLib.MpvFormat.MPV_FORMAT_FLAG);
        mpv.observeProperty("dwidth", MPVLib.MpvFormat.MPV_FORMAT_INT64);
        mpv.observeProperty("dheight", MPVLib.MpvFormat.MPV_FORMAT_INT64);
        mpv.observeProperty("track-list", MPVLib.MpvFormat.MPV_FORMAT_NONE);
        mpv.observeProperty("aid", MPVLib.MpvFormat.MPV_FORMAT_NONE);
        mpv.observeProperty("sid", MPVLib.MpvFormat.MPV_FORMAT_NONE);
    }

    // The part of the frame the app shows (fractions; v from the top), for placing subtitles
    private float visU0 = 0, visV0 = 0, visU1 = 1, visV1 = 1;

    /**
     * The renderer crops (black bars, manual and side crops): mpv draws the subtitles into the
     * picture, so they go just above the shown part's bottom edge (sub-pos) and are kept within
     * its sides (sub-margin-x) instead of being cut off with the bars.
     */
    void setVisibleArea(float u0, float v0, float u1, float v1) {
        visU0 = u0; visV0 = v0; visU1 = u1; visV1 = v1;
        applySubtitleArea();
    }

    /** Settings > Subtitle look, in mpv's terms. */
    void setSubtitleLook(FrostySettings s) {
        subTop = s.subTop;
        if (mpv == null) return;
        try {
            mpv.setPropertyString("sub-color", s.subColor);
            mpv.setPropertyString("sub-font", SubFonts.family(s.subFont));
            mpv.setPropertyDouble("sub-scale", s.subSize / 100.0);
            mpv.setPropertyString("sub-border-style", "box".equals(s.subEdge) ? "background-box" : "outline-and-shadow");
            mpv.setPropertyString("sub-back-color", "box".equals(s.subEdge) ? "#B0000000" : "#80000000");
            mpv.setPropertyDouble("sub-outline-size", "outline".equals(s.subEdge) ? 3.0 : "shadow".equals(s.subEdge) ? 0.8 : 0.0);
            mpv.setPropertyDouble("sub-shadow-offset", "shadow".equals(s.subEdge) ? 2.5 : 0.0);
            mpv.setPropertyString("sub-ass-override", s.subOverride ? "force" : "scale");
        } catch (Exception e) {
            Log.w(TAG, "subtitle look: " + e);
        }
        applySubtitleArea();
    }
    private boolean subTop = true;

    private void applySubtitleArea() {
        if (mpv == null) return;
        if (subTop) {
            // Top of the shown part: aligned to the top, pushed down past any cropped-off rows
            // (sub-margin-y is in pixels of a 720-line-high frame; 22 is mpv's default)
            mpv.setPropertyString("sub-align-y", "top");
            mpv.setPropertyDouble("sub-pos", 100.0);
            mpv.setPropertyString("sub-margin-y", String.valueOf(Math.round(22 + Math.max(0, visV0) * 720)));
        } else {
            mpv.setPropertyString("sub-align-y", "bottom");
            mpv.setPropertyString("sub-margin-y", "22");
            // sub-pos: 100 = the frame's bottom edge; the shown part ends at visV1
            double pos = Math.max(50.0, Math.min(100.0, visV1 * 100.0));
            mpv.setPropertyDouble("sub-pos", pos);
        }
        // sub-margin-x is in pixels of a 720-line-high frame (25 is mpv's default)
        double aspect = videoW > 0 && videoH > 0 ? videoW / (double) videoH : 16.0 / 9.0;
        double side = Math.max(0, Math.max(visU0, 1 - visU1));
        mpv.setPropertyString("sub-margin-x", String.valueOf(Math.round(25 + side * 720 * aspect)));
    }

    /** Settings > Downscale (0 = off): the picture mpv draws is at most this tall (else 1080). */
    void setDownscale(int lines) {
        int m = lines > 0 ? lines : 1080;
        if (m != maxLines) { maxLines = m; applySurfaceSize(); }
    }

    // ---- SimpleBasePlayer ---------------------------------------------------------------------

    @Override
    protected State getState() {
        State.Builder b = new State.Builder()
                .setAvailableCommands(COMMANDS)
                .setPlayWhenReady(playWhenReady, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
                .setPlaybackParameters(new PlaybackParameters(speed))
                .setTrackSelectionParameters(params)
                .setVideoSize(videoSize);
        if (item != null) {
            MediaItemData data = new MediaItemData.Builder(item.mediaId.isEmpty() ? "item" : item.mediaId)
                    .setMediaItem(item)
                    .setTracks(tracks)
                    .setIsSeekable(seekable)
                    .setDurationUs(durSec > 0 ? (long) (durSec * 1_000_000) : C.TIME_UNSET)
                    .build();
            b.setPlaylist(ImmutableList.of(data))
                    .setCurrentMediaItemIndex(0)
                    .setContentPositionMs(() -> (long) (posSec * 1000));
        }
        if (error != null) b.setPlayerError(error).setPlaybackState(STATE_IDLE);
        else b.setPlaybackState(item == null && state != STATE_IDLE ? STATE_IDLE : state);
        return b.build();
    }

    @Override
    protected ListenableFuture<?> handleSetPlayWhenReady(boolean playWhenReady) {
        this.playWhenReady = playWhenReady;
        if (mpv != null) mpv.setPropertyBoolean("pause", !playWhenReady);
        return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetMediaItems(List<MediaItem> mediaItems, int startIndex, long startPositionMs) {
        item = mediaItems.isEmpty() ? null : mediaItems.get(Math.max(0, startIndex));
        startMs = startPositionMs == C.TIME_UNSET ? 0 : startPositionMs;
        posSec = startMs / 1000.0;
        durSec = 0;
        loaded = false;
        tracks = Tracks.EMPTY;
        error = null;
        state = STATE_IDLE;
        return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handlePrepare() {
        if (mpv == null || item == null || item.localConfiguration == null) return Futures.immediateVoidFuture();
        if (!surfaceAttached) {
            // Open the file only once mpv has its surface, like a restart does: opening first and
            // adding the surface later is what froze the picture after 2 frames on every first start
            prepareWaiting = true;
            state = STATE_BUFFERING;
            return Futures.immediateVoidFuture();
        }
        prepareWaiting = false;
        error = null;
        Uri uri = item.localConfiguration.uri;
        state = STATE_BUFFERING;
        loaded = false;
        startSeen = false;
        final int gen = ++loadGen;
        mpv.setPropertyString("start", String.format(Locale.US, "%.3f", startMs / 1000.0));
        mpv.setPropertyBoolean("pause", !playWhenReady);
        // Web folder (HFS): mpv streams the address itself, with the sign-in header
        if (WebFolders.isWebUri(context, uri)) {
            String url = WebFolders.httpUrl(context, uri);
            if (url == null) return failOpen("This web folder isn't saved any more");
            StringBuilder h = new StringBuilder();
            for (java.util.Map.Entry<String, String> e : WebFolders.headers(WebFolders.siteOf(context, uri)).entrySet())
                h.append(e.getKey()).append(": ").append(e.getValue());
            mpv.setPropertyString("http-header-fields", h.toString());
            mpv.command(new String[]{"loadfile", url, "replace"});
            return Futures.immediateVoidFuture();
        }
        mpv.setPropertyString("http-header-fields", "");
        // Network share (SMB) files open over the network: not on the main thread
        if ("content".equals(uri.getScheme()) && SmbShares.authority(context).equals(uri.getAuthority())) {
            new Thread(() -> {
                String target = mpvTarget(uri);
                main.post(() -> {
                    if (gen != loadGen || mpv == null) return;
                    if (target == null) { failOpen(lastOpenProblem); invalidateState(); return; }
                    mpv.command(new String[]{"loadfile", target, "replace"});
                });
            }, "smb-open").start();
            return Futures.immediateVoidFuture();
        }
        String target = mpvTarget(uri);
        if (target == null) return failOpen("Can't open this file");
        mpv.command(new String[]{"loadfile", target, "replace"});
        return Futures.immediateVoidFuture();
    }
    private int loadGen;
    private volatile String lastOpenProblem = "Can't open this file";

    private ListenableFuture<?> failOpen(String why) {
        // with the address, so a photo of the error shows exactly what was asked for
        String where = item != null && item.localConfiguration != null ? "\n\n" + item.localConfiguration.uri : "";
        error = new PlaybackException((why == null ? "Can't open this file" : why) + where, null,
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND);
        state = STATE_IDLE;
        return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleStop() {
        if (mpv != null) mpv.command(new String[]{"stop"});
        state = STATE_IDLE;
        loaded = false;
        return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleRelease() {
        if (mpv != null) {
            mpv.removeObserver(this);
            mpv.removeLogObserver(this);
            try { mpv.detachSurface(); } catch (Throwable ignored) { }
            mpv.destroy();
            mpv = null;
        }
        return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSeek(int mediaItemIndex, long positionMs, int seekCommand) {
        long ms = positionMs == C.TIME_UNSET ? 0 : Math.max(0, positionMs);
        posSec = ms / 1000.0;
        if (mpv != null && loaded) {
            mpv.command(new String[]{"seek", String.format(Locale.US, "%.3f", posSec), "absolute"});
            if (state == STATE_ENDED) state = STATE_BUFFERING;
        } else {
            startMs = ms;
        }
        return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetPlaybackParameters(PlaybackParameters p) {
        speed = p.speed;
        if (mpv != null) mpv.setPropertyDouble("speed", p.speed);
        return Futures.immediateVoidFuture();
    }

    @Override
    protected ListenableFuture<?> handleSetVideoOutput(Object videoOutput) {
        if (mpv != null && videoOutput instanceof Surface) {
            mpv.attachSurface((Surface) videoOutput);
            surfaceAttached = true;
            // A size for mpv's video output from the start (the video's own size follows when known)
            mpv.setPropertyString("android-surface-size", videoSize.width > 0
                    ? videoSize.width + "x" + videoSize.height : "1920x1080");
            mpv.setOptionString("force-window", "yes");
            mpv.setPropertyString("vo", OUT_DIRECT.equals(output) ? "mediacodec_embed" : "gpu");
            applySurfaceSize();
            if (prepareWaiting) { handlePrepare(); invalidateState(); }
        }
        return Futures.immediateVoidFuture();
    }
    private boolean surfaceAttached, prepareWaiting;
    private boolean startSeen;        // mpv has started the file we asked for (START_FILE)

    @Override
    protected ListenableFuture<?> handleClearVideoOutput(@Nullable Object videoOutput) {
        if (mpv != null) {
            mpv.setPropertyString("vo", "null");
            mpv.setOptionString("force-window", "no");
            mpv.detachSurface();
            surfaceAttached = false;
        }
        return Futures.immediateVoidFuture();
    }

    /** Audio and subtitle choices from the track pickers: overrides become mpv's aid / sid. */
    @Override
    protected ListenableFuture<?> handleSetTrackSelectionParameters(TrackSelectionParameters p) {
        params = p;
        if (mpv == null) return Futures.immediateVoidFuture();
        for (TrackSelectionOverride o : p.overrides.values()) {
            String id = o.mediaTrackGroup.id;                   // "a:2", "s:1"...
            if (id.startsWith("a:")) mpv.setPropertyString("aid", id.substring(2));
            if (id.startsWith("s:") && !p.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT))
                mpv.setPropertyString("sid", id.substring(2));
        }
        if (p.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) mpv.setPropertyString("sid", "no");
        return Futures.immediateVoidFuture();
    }

    // ---- mpv events (its own thread) ----------------------------------------------------------

    @Override public void eventProperty(String property) {
        if (property.equals("track-list") || property.equals("aid") || property.equals("sid"))
            main.post(this::readTracks);
    }

    @Override public void eventProperty(String property, long value) {
        main.post(() -> {
            if (property.equals("dwidth")) videoW = (int) value;
            else if (property.equals("dheight")) videoH = (int) value;
            else return;
            if (videoW > 0 && videoH > 0) applySurfaceSize();
        });
    }

    @Override public void eventProperty(String property, double value) {
        if (property.equals("time-pos")) { posSec = value; return; }
        if (property.equals("duration")) main.post(() -> { durSec = value; invalidateState(); });
    }

    @Override public void eventProperty(String property, boolean value) {
        main.post(() -> {
            switch (property) {
                case "paused-for-cache":
                    if (loaded && state != STATE_ENDED) state = value ? STATE_BUFFERING : STATE_READY;
                    break;
                case "eof-reached":
                    if (value && loaded) state = STATE_ENDED;
                    else if (!value && state == STATE_ENDED) state = STATE_READY;
                    break;
                case "seekable":
                    seekable = value;
                    break;
                default:
                    return;
            }
            invalidateState();
        });
    }

    @Override public void eventProperty(String property, String value) { }

    @Override public void event(int eventId) {
        main.post(() -> {
            switch (eventId) {
                case MPVLib.MpvEvent.MPV_EVENT_START_FILE:
                    startSeen = true;
                    if (item != null) state = STATE_BUFFERING;
                    break;
                case MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED:
                    loaded = true;
                    error = null;
                    state = STATE_READY;
                    readTracks();
                    break;
                case MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART:
                    if (loaded && state != STATE_ENDED) state = STATE_READY;
                    readVideoSize();
                    break;
                case MPVLib.MpvEvent.MPV_EVENT_VIDEO_RECONFIG:
                    readVideoSize();
                    break;
                case MPVLib.MpvEvent.MPV_EVENT_END_FILE:
                    // Ended before it ever opened: mpv couldn't play it. Only once this file has
                    // started: switching files first ends the OLD one, which isn't a failure (that
                    // mix-up left the next file "broken": no saved position, controls stuck, no auto-next)
                    if (startSeen && !loaded && item != null && state == STATE_BUFFERING) {
                        error = new PlaybackException("mpv couldn't open this file", null,
                                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED);
                        state = STATE_IDLE;
                    }
                    break;
                default:
                    return;
            }
            invalidateState();
        });
    }

    // ---- mpv's log: warnings and errors kept for the "no picture" message ---------------------

    private final java.util.ArrayDeque<String> problems = new java.util.ArrayDeque<>();

    @Override public void logMessage(String prefix, int level, String text) {
        if (level > 30) return;                       // fatal 10, error 20, warn 30
        String line = prefix + ": " + text.trim();
        Log.w(TAG, line);
        synchronized (problems) {
            problems.addLast(line);
            while (problems.size() > 6) problems.removeFirst();
        }
    }

    /** The last few warnings and errors from mpv, newest last. */
    String recentProblems() {
        synchronized (problems) { return String.join("\n", problems); }
    }

    boolean hasVideoTrack() {
        for (Tracks.Group g : tracks.getGroups()) if (g.getType() == C.TRACK_TYPE_VIDEO) return true;
        return false;
    }

    /**
     * No picture arrived: switch to mpv's simplest output, the device's hardware decoder drawing
     * straight into the Surface (no subtitles in the picture this way), and reopen the file there.
     */
    boolean useDirectOutput() {
        if (mpv == null || directOutput) return false;
        directOutput = true;
        mpv.setPropertyString("hwdec", "mediacodec");
        mpv.setPropertyString("vo", "mediacodec_embed");
        startMs = (long) (posSec * 1000);
        handlePrepare();
        invalidateState();
        return true;
    }
    private boolean directOutput;

    // ---- helpers ------------------------------------------------------------------------------

    /** Asks mpv for the video's size (in case the observed values never came). */
    private void readVideoSize() {
        if (mpv == null) return;
        Integer w = mpv.getPropertyInt("dwidth"), h = mpv.getPropertyInt("dheight");
        if (w == null || h == null || w <= 0 || h <= 0) {
            w = mpv.getPropertyInt("video-params/dw"); h = mpv.getPropertyInt("video-params/dh");
        }
        if (w != null && h != null && w > 0 && h > 0 && (w != videoW || h != videoH)) {
            videoW = w; videoH = h;
            applySurfaceSize();
        }
    }

    /** One line for the on-screen status: what mpv is doing with the picture. */
    String status() {
        if (mpv == null) return "mpv not running";
        String vo = mpv.getPropertyString("current-vo");
        String hw = mpv.getPropertyString("hwdec-current");
        String codec = mpv.getPropertyString("video-codec");
        String last;
        synchronized (problems) { last = problems.isEmpty() ? "" : problems.peekLast(); }
        String extra = " · out " + output + " · time " + mpv.getPropertyString("time-pos")
                + " · idle " + mpv.getPropertyString("core-idle") + " · cache-wait " + mpv.getPropertyString("paused-for-cache")
                + " · drops " + mpv.getPropertyString("frame-drop-count") + "/" + mpv.getPropertyString("decoder-frame-drop-count")
                + " · late " + mpv.getPropertyString("vo-delayed-frame-count");
        if (codec == null) codec = mpv.getPropertyString("current-tracks/video/codec");
        return "vo " + vo + " · hwdec " + hw + " · " + codec + " · mpv size " + videoW + "x" + videoH + extra
                + (last.isEmpty() ? "" : "\nlast: " + last);
    }

    /** The picture mpv draws: the video's display size, no taller than maxLines. */
    private void applySurfaceSize() {
        if (mpv == null || videoW <= 0 || videoH <= 0) return;
        int w = videoW, h = videoH;
        int shortSide = Math.min(w, h);
        if (shortSide > maxLines) {
            float f = maxLines / (float) shortSide;
            w = Math.max(2, Math.round(w * f)); h = Math.max(2, Math.round(h * f));
        }
        mpv.setPropertyString("android-surface-size", w + "x" + h);
        applySubtitleArea();
        VideoSize vs = new VideoSize(w, h);
        if (!vs.equals(videoSize)) { videoSize = vs; invalidateState(); }
    }

    /** What mpv opens: content:// through a file descriptor it closes itself, else the URI or path. */
    @Nullable
    private String mpvTarget(Uri uri) {
        String scheme = uri.getScheme();
        if ("content".equals(scheme)) {
            try {
                ParcelFileDescriptor pfd = context.getContentResolver().openFileDescriptor(uri, "r");
                if (pfd == null) return null;
                return "fdclose://" + pfd.detachFd();
            } catch (Exception e) {
                Log.w(TAG, "open " + uri, e);
                lastOpenProblem = e.getMessage() != null ? e.getMessage() : "Can't open this file";
                return null;
            }
        }
        if ("file".equals(scheme)) return uri.getPath();
        return uri.toString();
    }

    /** mpv's track list as Media3 Tracks: one group per track, ids "v:1", "a:2", "s:1". */
    private void readTracks() {
        if (mpv == null) return;
        Integer count = mpv.getPropertyInt("track-list/count");
        if (count == null) return;
        ImmutableList.Builder<Tracks.Group> groups = ImmutableList.builder();
        for (int i = 0; i < count; i++) {
            String p = "track-list/" + i + "/";
            String type = mpv.getPropertyString(p + "type");
            Integer id = mpv.getPropertyInt(p + "id");
            if (type == null || id == null) continue;
            String prefix = type.equals("video") ? "v:" : type.equals("audio") ? "a:" : type.equals("sub") ? "s:" : null;
            if (prefix == null) continue;
            Boolean albumArt = mpv.getPropertyBoolean(p + "albumart");
            if (Boolean.TRUE.equals(albumArt)) continue;
            String codec = mpv.getPropertyString(p + "codec");
            Format.Builder f = new Format.Builder()
                    .setId(prefix + id)
                    .setSampleMimeType(mime(type, codec))
                    .setLanguage(mpv.getPropertyString(p + "lang"))
                    .setLabel(mpv.getPropertyString(p + "title"));
            int flags = 0;
            if (Boolean.TRUE.equals(mpv.getPropertyBoolean(p + "default"))) flags |= C.SELECTION_FLAG_DEFAULT;
            if (Boolean.TRUE.equals(mpv.getPropertyBoolean(p + "forced"))) flags |= C.SELECTION_FLAG_FORCED;
            f.setSelectionFlags(flags);
            Integer ch = mpv.getPropertyInt(p + "demux-channel-count");
            if (ch != null && ch > 0) f.setChannelCount(ch);
            Integer w = mpv.getPropertyInt(p + "demux-w"), h = mpv.getPropertyInt(p + "demux-h");
            if (w != null && h != null) { f.setWidth(w); f.setHeight(h); }
            boolean selected = Boolean.TRUE.equals(mpv.getPropertyBoolean(p + "selected"));
            TrackGroup g = new TrackGroup(prefix + id, f.build());
            groups.add(new Tracks.Group(g, false, new int[]{C.FORMAT_HANDLED}, new boolean[]{selected}));
        }
        tracks = new Tracks(groups.build());
        invalidateState();
    }

    /** mpv codec names to the MIME types the app's labels know (unknowns still sort by type). */
    private static String mime(String type, @Nullable String codec) {
        String c = codec == null ? "" : codec;
        switch (c) {
            case "h264": return "video/avc";
            case "hevc": return "video/hevc";
            case "vp9": return "video/x-vnd.on2.vp9";
            case "vp8": return "video/x-vnd.on2.vp8";
            case "av1": return "video/av01";
            case "mpeg4": case "msmpeg4v3": return "video/mp4v-es";
            case "mpeg2video": return "video/mpeg2";
            case "vc1": case "wmv3": return "video/wvc1";
            case "ac3": return "audio/ac3";
            case "eac3": return "audio/eac3";
            case "truehd": return "audio/true-hd";
            case "dts": return "audio/vnd.dts";
            case "aac": return "audio/mp4a-latm";
            case "mp3": return "audio/mpeg";
            case "opus": return "audio/opus";
            case "flac": return "audio/flac";
            case "vorbis": return "audio/vorbis";
            case "subrip": return "application/x-subrip";
            case "ass": case "ssa": return "text/x-ssa";
            case "hdmv_pgs_subtitle": return "application/pgs";
            case "dvd_subtitle": return "application/vobsub";
            case "webvtt": return "text/vtt";
            default:
                return type.equals("video") ? "video/x-unknown" : type.equals("audio") ? "audio/x-unknown" : "text/x-unknown";
        }
    }
}
