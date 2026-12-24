package com.frostyborders.player;

import android.content.Context;
import android.opengl.GLES20;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;

/** Small OpenGL ES 2.0 helpers: shaders from assets, render-target textures. */
final class GlUtil {
    private static final String TAG = "FrostyGl";

    /** Prepended to shaders that read the video (samplerExternalOES). */
    static final String OES_HEADER =
            "#extension GL_OES_EGL_image_external : require\n#define VIDEO_SAMPLER samplerExternalOES\n";
    /** Same shaders reading the Downscale texture instead of the decoder frame. */
    static final String TEX2D_HEADER = "#define VIDEO_SAMPLER sampler2D\n";

    private GlUtil() {}

    static String asset(Context ctx, String name) {
        try (InputStream in = ctx.getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RuntimeException("Missing asset " + name, e);
        }
    }

    static int program(String vertexSrc, String fragmentSrc) {
        int vs = shader(GLES20.GL_VERTEX_SHADER, vertexSrc);
        int fs = shader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, vs);
        GLES20.glAttachShader(p, fs);
        GLES20.glBindAttribLocation(p, 0, "aPos");
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            String log = GLES20.glGetProgramInfoLog(p);
            GLES20.glDeleteProgram(p);
            throw new RuntimeException("Shader link failed: " + log);
        }
        GLES20.glDeleteShader(vs);
        GLES20.glDeleteShader(fs);
        return p;
    }

    private static int shader(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            String log = GLES20.glGetShaderInfoLog(s);
            GLES20.glDeleteShader(s);
            Log.e(TAG, "Shader compile failed: " + log + "\n" + src);
            throw new RuntimeException("Shader compile failed: " + log);
        }
        return s;
    }

    /** Precision for fragment shaders: high where the GPU has it (older TV boxes don't). */
    static final String PRECISION =
            "#ifdef GL_FRAGMENT_PRECISION_HIGH\nprecision highp float;\n#else\nprecision mediump float;\n#endif\n";

    static final int GL_HALF_FLOAT_OES = 0x8D61;
    private static Boolean halfFloat;

    /** Whether 16-bit float render targets can be used (keeps the squared luma of the blur clean). */
    static boolean halfFloatTargets() {
        if (halfFloat == null) {
            String ext = GLES20.glGetString(GLES20.GL_EXTENSIONS);
            halfFloat = ext != null && ext.contains("GL_OES_texture_half_float")
                    && ext.contains("GL_OES_texture_half_float_linear")
                    && (ext.contains("GL_EXT_color_buffer_half_float") || ext.contains("GL_EXT_color_buffer_float"));
        }
        return halfFloat;
    }

    /** Forget what the GPU supports (a new GL context). */
    static void resetCaps() { halfFloat = null; }

    /** RGBA texture with a framebuffer, for an off-screen pass. Returns {texture, framebuffer}. */
    static int[] target(int w, int h) {
        if (halfFloatTargets()) {
            int[] tf = target(w, h, GL_HALF_FLOAT_OES);
            if (tf != null) return tf;
            halfFloat = false;              // listed but not renderable here: 8-bit from now on
        }
        return target(w, h, GLES20.GL_UNSIGNED_BYTE);
    }

    /** 8-bit render target (the Downscale picture needs no more). */
    static int[] target8(int w, int h) { return target(w, h, GLES20.GL_UNSIGNED_BYTE); }

    private static int[] target(int w, int h, int type) {
        int[] t = new int[1], f = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0,
                GLES20.GL_RGBA, type, null);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glGenFramebuffers(1, f, 0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, t[0], 0);
        if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glDeleteTextures(1, t, 0);
            GLES20.glDeleteFramebuffers(1, f, 0);
            if (type == GLES20.GL_UNSIGNED_BYTE) throw new RuntimeException("No render target");
            return null;
        }
        GLES20.glClearColor(0f, 0f, 0f, 1f);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        return new int[]{t[0], f[0]};
    }

    static void deleteTarget(int[] tf) {
        if (tf == null) return;
        GLES20.glDeleteTextures(1, new int[]{tf[0]}, 0);
        GLES20.glDeleteFramebuffers(1, new int[]{tf[1]}, 0);
    }

    /** Full-screen quad as a triangle strip: (-1,-1) (1,-1) (-1,1) (1,1). */
    static FloatBuffer quad() {
        float[] v = {-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f};
        FloatBuffer b = ByteBuffer.allocateDirect(v.length * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        b.put(v).position(0);
        return b;
    }
}
