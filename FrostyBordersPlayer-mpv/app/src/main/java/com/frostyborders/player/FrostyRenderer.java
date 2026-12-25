package com.frostyborders.player;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.opengl.GLES11Ext;
import android.opengl.GLES20;
import android.opengl.GLSurfaceView;
import android.os.SystemClock;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

import javax.microedition.khronos.egl.EGLConfig;
import javax.microedition.khronos.opengles.GL10;

/**
 * Draws the video with FrostyBorders around it, sized to the view (= the screen).
 *
 * The decoder writes frames into a SurfaceTexture. Every frame, the way the FrostyBorders script
 * makes its borders (see FrostyPlan for the numbers):
 *   1. gather   - the two clips the script blurs, side by side in a small buffer (Frosty: the outer
 *                 quarter of the picture at each edge; Clone: the edge, as wide as the border),
 *                 in Y'CbCr with the luma squared, as FastBlur's gamma mode works
 *   2. box      - FastBlur: 3 x (horizontal + vertical) box blurs
 *   3. temporal - blended with the previous frame (the script's TemporalSoften)
 *   4. final    - the picture at full resolution and the border around it: the clips stretched
 *                 across it, Blend, Levels gamma, Tweak, grain, BDivider and feather
 * Gradient and Plain borders skip 1-3.
 * With Downscale on (Settings > Performance), a pass 0 first scales the whole video down into a
 * small texture, and every pass after it reads that instead of the full-size decoder frame.
 */
final class FrostyRenderer implements GLSurfaceView.Renderer, SurfaceTexture.OnFrameAvailableListener {

    /** Tells the player which Surface to decode into (called on the GL thread). */
    interface SurfaceListener { void onSurfaceReady(Surface surface); }

    private final Context ctx;
    private final GLSurfaceView view;
    private final SurfaceListener listener;

    // GL objects (GL thread only)
    private int oesTex;
    private SurfaceTexture surfaceTexture;
    private Surface surface;
    private int progGather, progBox, progTemporal, progFinal;
    private int progScale, progGather2D, progFinal2D;   // Downscale: pass 0, and 1 and 4 reading its texture
    private int[] tA, tB, tPrev, tCur;           // {texture, framebuffer}
    private boolean buffers16 = true;            // the blur buffers are 16-bit float (else 8-bit)
    // Fragment shaders have full float precision. 8-bit buffers then hold ~16-bit luma (packed),
    // enough for FastBlur's squared luma; without it (e.g. Mali-450) packing gives ~10 bits, so
    // luma is stored as is.
    private boolean highp = true;
    private int[] tScaled;                       // Downscale result
    private int bw, bh, sw, sh, dsW, dsH;
    private final float[] texMatrix = new float[16];
    private final float[] identity = new float[16];
    private final FloatBuffer quad = GlUtil.quad();
    private boolean haveFrame;
    private int framesPending;               // pictures queued in the SurfaceTexture, not yet taken
    private long frameCount;
    private volatile boolean resetTemporal = true;   // set from the UI thread too

    // Set from the UI thread
    private volatile int videoW, videoH;
    private volatile float videoPar = 1f;
    private volatile float[] bars;              // fractions {l, t, r, b} or null
    private volatile FrostySettings settings;

    FrostyRenderer(Context ctx, GLSurfaceView view, SurfaceListener listener, FrostySettings settings) {
        this.ctx = ctx.getApplicationContext();
        this.view = view;
        this.listener = listener;
        this.settings = settings;
        android.opengl.Matrix.setIdentityM(texMatrix, 0);
        android.opengl.Matrix.setIdentityM(identity, 0);
    }

    // ---- From the UI thread ----------------------------------------------------------

    private volatile int bufW, bufH;
    private volatile long framesReceived;            // pictures that reached the Surface (mpv check)
    long framesReceived() { return framesReceived; }
    String sizeInfo() { return videoW + "x" + videoH + " (surface " + bufW + "x" + bufH + ") · draws " + draws + " · taken " + taken; }
    private volatile long draws, taken;

    /** mpv build: told the part of the frame that's shown, so it can keep subtitles inside it. */
    interface CropListener { void onCrop(float u0, float v0, float u1, float v1); }
    private volatile CropListener cropListener;
    private float lastU0 = -1, lastV0 = -1, lastU1 = -1, lastV1 = -1;
    void setCropListener(CropListener l) { cropListener = l; lastV1 = -1; }

    private void reportCrop(CropMath.Layout L) {
        CropListener l = cropListener;
        if (l == null) return;
        if (Math.abs(L.u0 - lastU0) < 0.002f && Math.abs(L.u1 - lastU1) < 0.002f
                && Math.abs(L.v0 - lastV0) < 0.002f && Math.abs(L.v1 - lastV1) < 0.002f) return;
        lastU0 = L.u0; lastV0 = L.v0; lastU1 = L.u1; lastV1 = L.v1;
        final float u0 = L.u0, v0 = L.v0, u1 = L.u1, v1 = L.v1;
        view.post(() -> l.onCrop(u0, v0, u1, v1));     // to the main thread
    }

        void setVideoSize(int w, int h, float par) {
        if (w > 0 && h > 0 && (w != bufW || h != bufH)) {
            bufW = w; bufH = h;
            view.queueEvent(() -> { if (surfaceTexture != null) surfaceTexture.setDefaultBufferSize(bufW, bufH); });
        }
        videoW = w; videoH = h; videoPar = par > 0 ? par : 1f;
        resetTemporal = true;
        view.requestRender();
    }

    void setBars(float[] b) { bars = b; manualBars = null; followKey = null; resetTemporal = true; view.requestRender(); }

    /** Bars measured on the frame on screen when asked (Recheck black bars); kept until the next video
     *  or a change to the black bars settings, and used whatever the detection mode. */
    private volatile float[] manualBars;
    interface RecheckListener { void onRechecked(float[] bars); }   // null: no picture edges found
    private volatile RecheckListener recheckListener;
    void recheckBars(RecheckListener l) { recheckListener = l; view.requestRender(); }

    // Scene-by-scene black bars: the frame drawn small, read back 5 times a second
    private static final int PROBE = 320;
    private final BarFollower follower = new BarFollower();
    private int[] tProbe;
    private ByteBuffer probeBuf;
    private int[] probeLuma;
    private long nextProbe;
    private volatile String followKey;

    private volatile float[] night = {1f, 1f, 1f};
    void setNight(float[] f) {
        float[] n = f == null ? new float[]{1f, 1f, 1f} : f;
        if (!java.util.Arrays.equals(n, night)) { night = n; view.requestRender(); }
    }

    void setSettings(FrostySettings s) { settings = s; resetTemporal = true; view.requestRender(); }

    /** Current layout, for the UI (e.g. to show what was detected). */
    CropMath.Layout layout() { return computeLayout(Math.max(sw, 1), Math.max(sh, 1)); }

    // ---- GLSurfaceView.Renderer ------------------------------------------------------

    @Override
    public void onSurfaceCreated(GL10 unused, EGLConfig config) {
        GlUtil.resetCaps();
        String vert = GlUtil.asset(ctx, "shaders/quad.vert");
        String common = GlUtil.PRECISION + GlUtil.asset(ctx, "shaders/common.glsl");
        progGather = GlUtil.program(vert, GlUtil.OES_HEADER + common + GlUtil.asset(ctx, "shaders/gather.frag"));
        progBox = GlUtil.program(vert, GlUtil.asset(ctx, "shaders/box.frag"));
        progTemporal = GlUtil.program(vert, GlUtil.asset(ctx, "shaders/temporal.frag"));
        progFinal = GlUtil.program(vert, GlUtil.OES_HEADER + common + GlUtil.asset(ctx, "shaders/final.frag"));
        progScale = GlUtil.program(vert, GlUtil.OES_HEADER + GlUtil.PRECISION + GlUtil.asset(ctx, "shaders/scale.frag"));
        progGather2D = GlUtil.program(vert, GlUtil.TEX2D_HEADER + common + GlUtil.asset(ctx, "shaders/gather.frag"));
        progFinal2D = GlUtil.program(vert, GlUtil.TEX2D_HEADER + common + GlUtil.asset(ctx, "shaders/final.frag"));

        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        oesTex = t[0];
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);

        if (surface != null) surface.release();
        if (surfaceTexture != null) surfaceTexture.release();
        surfaceTexture = new SurfaceTexture(oesTex);
        // mpv draws into this Surface with EGL: its size is the buffer size (set per video below)
        if (bufW <= 0 || bufH <= 0) { bufW = 1920; bufH = 1080; }
        surfaceTexture.setDefaultBufferSize(bufW, bufH);
        surfaceTexture.setOnFrameAvailableListener(this);
        surface = new Surface(surfaceTexture);
        haveFrame = false;
        framesPending = 0;
        tA = tB = tPrev = tCur = null;     // old ones belonged to the lost context
        tProbe = null;
        tScaled = null;
        dsW = dsH = 0;
        listener.onSurfaceReady(surface);
    }

    @Override
    public void onSurfaceChanged(GL10 unused, int width, int height) {
        sw = width; sh = height;
        resetTemporal = true;
    }

    /** (Re)makes the four buffers when the plan needs another size. */
    private void ensureTargets(int w, int h) {
        if (tA != null && w == bw && h == bh) return;
        GlUtil.deleteTarget(tA); GlUtil.deleteTarget(tB); GlUtil.deleteTarget(tPrev); GlUtil.deleteTarget(tCur);
        bw = w; bh = h;
        tA = GlUtil.target(bw, bh); tB = GlUtil.target(bw, bh);
        tPrev = GlUtil.target(bw, bh); tCur = GlUtil.target(bw, bh);
        resetTemporal = true;
        // 16-bit if every buffer could be (a failed one switches the rest to 8-bit)
        boolean b16 = GlUtil.halfFloatTargets();
        if (b16 != buffers16) {
            GlUtil.deleteTarget(tA); GlUtil.deleteTarget(tB); GlUtil.deleteTarget(tPrev); GlUtil.deleteTarget(tCur);
            tA = GlUtil.target(bw, bh); tB = GlUtil.target(bw, bh);
            tPrev = GlUtil.target(bw, bh); tCur = GlUtil.target(bw, bh);
        }
        buffers16 = GlUtil.halfFloatTargets();
        int[] range = new int[2], prec = new int[1];
        GLES20.glGetShaderPrecisionFormat(GLES20.GL_FRAGMENT_SHADER, GLES20.GL_HIGH_FLOAT, range, 0, prec, 0);
        highp = prec[0] >= 16;
        // For Settings > Performance: what this device's GPU gives the border blur
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(ctx).edit()
                .putString("gpu_buffers", buffers16 ? "16" : highp ? "8p" : "8").apply();
    }

    /** Scene by scene: draws the whole frame at 320x320, reads it back and feeds BarFollower. */
    private void measureBars(FrostySettings s) {
        if (manualBars != null) return;        // a recheck fixed the crop: don't follow scenes now
        String key = s.barsDarkness + "/" + videoW + "x" + videoH;
        if (!key.equals(followKey)) {           // new video, or new darkness: start again
            followKey = key;
            follower.reset();
            bars = follower.bars();
            nextProbe = 0;
        }
        long now = SystemClock.uptimeMillis();
        if (now < nextProbe) return;
        nextProbe = now + 200;
        int[] side = probeSides(s);
        if (side != null && follower.add(side, PROBE, PROBE, SystemClock.uptimeMillis(), s.barsSceneWait * 1000L)) {
            bars = follower.bars();
            resetTemporal = true;
        }
    }

    /** The frame on screen drawn at 320x320 and scanned: {l, t, r, b} in probe pixels (-1 unclear), null if all dark. */
    private int[] probeSides(FrostySettings s) {
        if (tProbe == null) tProbe = GlUtil.target8(PROBE, PROBE);
        if (tProbe == null) return null;
        bind(tProbe, PROBE, PROBE);
        GLES20.glUseProgram(progScale);
        GLES20.glUniformMatrix4fv(loc(progScale, "uTexMatrix"), 1, false, texMatrix, 0);
        GLES20.glUniform3f(loc(progScale, "uStep"), 1f / PROBE, 1f / PROBE,
                Math.max(videoW, videoH) / (float) PROBE > 2.5f ? 1f : 0f);
        video(progScale, 0, false);
        draw();
        if (probeBuf == null) probeBuf = ByteBuffer.allocateDirect(PROBE * PROBE * 4).order(ByteOrder.nativeOrder());
        if (probeLuma == null) probeLuma = new int[PROBE * PROBE];
        probeBuf.position(0);
        GLES20.glReadPixels(0, 0, PROBE, PROBE, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, probeBuf);
        for (int row = 0; row < PROBE; row++) {
            int src = row * PROBE * 4, dst = (PROBE - 1 - row) * PROBE;    // GL rows are bottom-up
            for (int x = 0; x < PROBE; x++, src += 4) {
                int r = probeBuf.get(src) & 255, g = probeBuf.get(src + 1) & 255, b = probeBuf.get(src + 2) & 255;
                probeLuma[dst + x] = (r * 77 + g * 150 + b * 29) >> 8;
            }
        }
        return BarDetector.scan(probeLuma, PROBE, PROBE, BarDetector.threshold(s.barsDarkness), BarDetector.JUMP);
    }

    /** Recheck black bars: measure the frame on screen now (paused or playing) and crop to it. */
    private void doRecheck(FrostySettings s) {
        RecheckListener l = recheckListener;
        recheckListener = null;
        int[] side = probeSides(s);
        float[] f = null;
        if (side != null) {
            f = new float[4];
            for (int i = 0; i < 4; i++) f[i] = side[i] < 0 ? 0f : side[i] / (float) PROBE;
            manualBars = f;
            resetTemporal = true;
        }
        final float[] out = f;
        if (l != null) view.post(() -> l.onRechecked(out));
    }

    /** (Re)makes the Downscale texture when the size changes. */
    private void ensureScaled(int w, int h) {
        if (tScaled != null && w == dsW && h == dsH) return;
        GlUtil.deleteTarget(tScaled);
        dsW = w; dsH = h;
        tScaled = GlUtil.target8(w, h);
    }

    @Override
    public void onFrameAvailable(SurfaceTexture st) {
        framesReceived++;
        synchronized (this) { framesPending++; }
        view.requestRender();
    }

    @Override
    public void onDrawFrame(GL10 unused) {
        // Take every picture that's waiting (the last one is drawn): a producer that queues several
        // between draws (mpv does) would otherwise fill the queue and stall after a couple of frames
        int pending;
        synchronized (this) { pending = framesPending; framesPending = 0; }
        boolean newFrame = pending > 0;
        draws++;
        taken += pending;
        for (int i = 1; i < pending; i++) surfaceTexture.updateTexImage();
        if (newFrame) {
            surfaceTexture.updateTexImage();
            surfaceTexture.getTransformMatrix(texMatrix);
            haveFrame = true;
            frameCount++;
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, sw, sh);
        if (haveFrame && (videoW <= 0 || videoH <= 0) && bufW > 0 && bufH > 0) {
            videoW = bufW; videoH = bufH;           // mpv: pictures arrive before a size did; use the Surface's
        }
        if (!haveFrame || videoW <= 0 || videoH <= 0) {
            GLES20.glClearColor(0f, 0f, 0f, 1f);
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            return;
        }
        FrostySettings s = settings;
        CropMath.Layout L = computeLayout(sw, sh);
        reportCrop(L);
        int lines = Math.round(videoH * Math.abs(L.v1 - L.v0));
        FrostyPlan plan = FrostyPlan.make(s, sw, sh, L.x, L.y, L.w, L.h, L.pillar, lines);

        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glDisable(GLES20.GL_DEPTH_TEST);
        quad.position(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, quad);
        GLES20.glEnableVertexAttribArray(0);

        // Scene-by-scene black bars: measure this frame (5 times a second); the crop moves next frame
        if (s.barsDetect && s.barsScene && newFrame) measureBars(s);
        if (recheckListener != null && haveFrame) doRecheck(s);

        // 0. Downscale: the whole video at the size asked for (only ever smaller)
        boolean scaled = false;
        int shortSide = Math.min(videoW, videoH);
        if (s.downscale > 0 && shortSide > s.downscale) {
            float f = s.downscale / (float) shortSide;
            ensureScaled(Math.max(1, Math.round(videoW * f)), Math.max(1, Math.round(videoH * f)));
            if (tScaled != null) {
                bind(tScaled, dsW, dsH);
                GLES20.glUseProgram(progScale);
                GLES20.glUniformMatrix4fv(loc(progScale, "uTexMatrix"), 1, false, texMatrix, 0);
                GLES20.glUniform3f(loc(progScale, "uStep"), 1f / dsW, 1f / dsH, 1f / f > 2.5f ? 1f : 0f);
                video(progScale, 0, false);
                draw();
                scaled = true;
            }
        }
        final int pGather = scaled ? progGather2D : progGather;
        final int pFinal = scaled ? progFinal2D : progFinal;

        boolean buffer = s.enabled && plan.needsBuffer;
        if (buffer) {
            ensureTargets(plan.bw, plan.bh);

            // 1. gather the two clips -> tA
            bind(tA, bw, bh);
            GLES20.glUseProgram(pGather);
            common(pGather, L, scaled);
            GLES20.glUniform1f(loc(pGather, "uHD"), plan.hd ? 1f : 0f);
            GLES20.glUniform4f(loc(pGather, "uRegion"), plan.a0, plan.a1, plan.b0, plan.b1);
            GLES20.glUniform3f(loc(pGather, "uGather"), plan.fpA, plan.fpB, plan.fpOther);
            video(pGather, 0, scaled);
            draw();

            // 2. FastBlur: 3 x (horizontal box, vertical box)
            int[] src = tA, dst = tB;
            GLES20.glUseProgram(progBox);
            GLES20.glUniform1f(loc(progBox, "uPack"), buffers16 ? 0f : 1f);
            GLES20.glUniform3f(loc(progBox, "uLim"), 1f / bw, 1f / bh, plan.clone ? 1f : 0f);
            GLES20.glUniform1f(loc(progBox, "uPillar"), L.pillar ? 1f : 0f);
            for (int i = 0; i < 6; i++) {
                boolean horizontal = (i % 2) == 0;
                float r = horizontal ? plan.rX : plan.rY;
                if (r <= 0f) continue;
                bind(dst, bw, bh);
                GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, src[0]);
                GLES20.glUniform1i(loc(progBox, "uTex"), 0);
                float whole = (float) Math.floor(r);
                GLES20.glUniform4f(loc(progBox, "uBox"), horizontal ? 1f / bw : 0f, horizontal ? 0f : 1f / bh, whole, r - whole);
                draw();
                int[] t = src; src = dst; dst = t;
            }

            // 3. temporal smoothing: tCur = mix(blurred, tPrev, keep)
            bind(tCur, bw, bh);
            GLES20.glUseProgram(progTemporal);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, src[0]);
            GLES20.glUniform1i(loc(progTemporal, "uCur"), 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tPrev[0]);
            GLES20.glUniform1i(loc(progTemporal, "uPrev"), 1);
            // After a change (new video, settings, rotation) start fresh; with no new frame
            // (paused) keep the border as it is; otherwise blend in the smoothing amount.
            float keep = resetTemporal ? 0f : newFrame ? plan.keep : 1f;
            resetTemporal = false;
            GLES20.glUniform1f(loc(progTemporal, "uKeep"), keep);
            GLES20.glUniform1f(loc(progTemporal, "uPack"), buffers16 ? 0f : 1f);
            draw();
            int[] t = tPrev; tPrev = tCur; tCur = t;                             // tPrev now holds this frame
        }

        // 4. final -> screen
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glViewport(0, 0, sw, sh);
        GLES20.glUseProgram(pFinal);
        common(pFinal, L, scaled);
        video(pFinal, 0, scaled);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, buffer ? tPrev[0] : 0);
        GLES20.glUniform1i(loc(pFinal, "uBorder"), 1);
        GLES20.glUniform1f(loc(pFinal, "uHD"), plan.hd ? 1f : 0f);
        GLES20.glUniform1f(loc(pFinal, "uEnabled"), s.enabled ? 1f : 0f);
        float[] nf = night;
        GLES20.glUniform3f(loc(pFinal, "uNight"), nf[0], nf[1], nf[2]);
        GLES20.glUniform4f(loc(pFinal, "uTone"), plan.bright / 255f, plan.cont, plan.sat, plan.gamma);
        GLES20.glUniform1f(loc(pFinal, "uGrain"), (float) Math.sqrt(Math.max(0f, plan.grainVar)) / 255f);
        GLES20.glUniform1f(loc(pFinal, "uSeed"), s.grainStatic ? 7f : (float) (frameCount % 997));
        GLES20.glUniform1f(loc(pFinal, "uFeather"), plan.feather);
        GLES20.glUniform1f(loc(pFinal, "uBlend"), plan.blend);
        GLES20.glUniform3f(loc(pFinal, "uStyle"), plan.style, plan.divider, plan.zoom);
        GLES20.glUniform3f(loc(pFinal, "uColor"), ((s.borderColor >> 16) & 255) / 255f,
                ((s.borderColor >> 8) & 255) / 255f, (s.borderColor & 255) / 255f);
        GLES20.glUniform3f(loc(pFinal, "uDivColor"), ((s.dividerColor >> 16) & 255) / 255f,
                ((s.dividerColor >> 8) & 255) / 255f, (s.dividerColor & 255) / 255f);
        GLES20.glUniform3f(loc(pFinal, "uLim"), bw > 0 ? 1f / bw : 0f, bh > 0 ? 1f / bh : 0f, plan.clone ? 1f : 0f);
        GLES20.glUniform4f(loc(pFinal, "uCloneW"), plan.cloneA, plan.cloneB, plan.cloneGA, plan.cloneGB);
        draw();
    }

    // ---- helpers --------------------------------------------------------------------

    private CropMath.Layout computeLayout(int w, int h) {
        FrostySettings s = settings;
        float[] mb = manualBars;
        float[] b = mb != null ? mb : s.barsDetect ? bars : null;
        return CropMath.compute(videoW, videoH, videoPar, w, h,
                s.cropLeft, s.cropTop, s.cropRight, s.cropBottom, b, s.sideCrop, s.tbCrop);
    }

    private void bind(int[] target, int w, int h) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, target[1]);
        GLES20.glViewport(0, 0, w, h);
    }

    private void common(int prog, CropMath.Layout L, boolean scaled) {
        GLES20.glUniform1f(loc(prog, "uSq"), buffers16 || highp ? 1f : 0f);
        GLES20.glUniform1f(loc(prog, "uPack"), buffers16 ? 0f : 1f);
        GLES20.glUniform2f(loc(prog, "uScreen"), sw, sh);
        GLES20.glUniform4f(loc(prog, "uPic"), L.x, L.y, L.w, L.h);
        GLES20.glUniform4f(loc(prog, "uCrop"), L.u0, L.v0, L.u1, L.v1);
        GLES20.glUniform1f(loc(prog, "uPillar"), L.pillar ? 1f : 0f);
        GLES20.glUniformMatrix4fv(loc(prog, "uTexMatrix"), 1, false, scaled ? identity : texMatrix, 0);
    }

    /** The video on a texture unit: the decoder frame, or (Downscale) the smaller copy of it. */
    private void video(int prog, int unit, boolean scaled) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        if (scaled) GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tScaled[0]);
        else GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTex);
        GLES20.glUniform1i(loc(prog, "uVideo"), unit);
    }

    private static int loc(int prog, String name) { return GLES20.glGetUniformLocation(prog, name); }

    private static void draw() { GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4); }

    /** Called from the UI thread when the activity is destroyed. */
    void release() {
        view.queueEvent(() -> {
            if (surface != null) { surface.release(); surface = null; }
            if (surfaceTexture != null) { surfaceTexture.release(); surfaceTexture = null; }
        });
    }
}
