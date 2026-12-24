// Pass 2: one box blur pass of FastBlur (3 iterations, each horizontal then vertical, make an
// approximate Gaussian). Radius = uBox.z (whole) + uBox.w (fraction); edges repeat the edge pixel.
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;   // older TV boxes (e.g. Mali-450)
#endif
varying vec2 vUv;
uniform sampler2D uTex;
uniform vec4 uBox;           // step u, step v (one texel, in the blur direction), radius whole, fraction
uniform vec3 uLim;           // texel u, texel v, 1 = the two clips are blurred separately (Clone)
uniform float uPillar;
uniform float uPack;         // 1 = 8-bit buffers: luma split over two channels (high part in red,
                             // low part in alpha) for ~16-bit precision; 0 = 16-bit float buffers
vec4 packBuf(vec3 c) {
    if (uPack < 0.5) return vec4(c, 1.0);
    float y = clamp(c.x, 0.0, 1.0) * 255.0;
    float hi = floor(y);
    return vec4(hi / 255.0, c.y, c.z, y - hi);
}
vec3 unpackBuf(vec4 t) {
    return uPack < 0.5 ? t.rgb : vec3(t.r + t.a / 255.0, t.g, t.b);
}

void main() {
    vec2 lo = 0.5 * uLim.xy;
    vec2 hi = 1.0 - 0.5 * uLim.xy;
    if (uLim.z > 0.5) {
        if (uPillar > 0.5) {
            if (vUv.x < 0.5) hi.x = 0.5 - 0.5 * uLim.x; else lo.x = 0.5 + 0.5 * uLim.x;
        } else {
            if (vUv.y < 0.5) hi.y = 0.5 - 0.5 * uLim.y; else lo.y = 0.5 + 0.5 * uLim.y;
        }
    }
    vec3 s = vec3(0.0);
    float wsum = 0.0;
    for (int i = -14; i <= 14; i++) {
        float fi = abs(float(i));
        float w = fi <= uBox.z ? 1.0 : (fi <= uBox.z + 1.0 ? uBox.w : 0.0);
        vec2 uv = clamp(vUv + uBox.xy * float(i), lo, hi);
        s += unpackBuf(texture2D(uTex, vec2(uv.x, 1.0 - uv.y))) * w;   // buffers are stored bottom-up
        wsum += w;
    }
    gl_FragColor = packBuf(s / max(wsum, 0.0001));
}
