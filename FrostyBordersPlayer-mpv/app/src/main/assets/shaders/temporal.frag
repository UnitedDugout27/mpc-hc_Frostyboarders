// Pass 3: temporal smoothing (like TemporalSoften): blend with the previous frame's border.
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;   // older TV boxes (e.g. Mali-450)
#endif
varying vec2 vUv;
uniform sampler2D uCur;
uniform sampler2D uPrev;
uniform float uKeep;         // 0 = no smoothing, 0.9 = very smooth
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
    vec2 uv = vec2(vUv.x, 1.0 - vUv.y);
    gl_FragColor = packBuf(mix(unpackBuf(texture2D(uCur, uv)), unpackBuf(texture2D(uPrev, uv)), uKeep));
}
