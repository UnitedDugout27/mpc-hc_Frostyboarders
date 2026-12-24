// Downscale (Settings > Performance): the whole video at a smaller size, so the passes after it
// read a small texture instead of the full-size decoder frame. Up to 2.5x smaller one bilinear
// tap (an exact 2x2 average at 2x); more than that, four taps (an exact 4x4 average at 4x).
varying vec2 vUv;
uniform VIDEO_SAMPLER uVideo;
uniform mat4 uTexMatrix;     // SurfaceTexture transform
uniform vec3 uStep;          // one output texel u, v; 1 = four taps

vec3 tap(vec2 uv) {
    uv = clamp(uv, 0.0, 1.0);
    vec2 st = (uTexMatrix * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy;
    return texture2D(uVideo, st).rgb;
}

void main() {
    vec3 c;
    if (uStep.z > 0.5) {
        vec2 d = 0.25 * uStep.xy;
        c = 0.25 * (tap(vUv + vec2(-d.x, -d.y)) + tap(vUv + vec2(d.x, -d.y))
                  + tap(vUv + vec2(-d.x, d.y)) + tap(vUv + vec2(d.x, d.y)));
    } else {
        c = tap(vUv);
    }
    gl_FragColor = vec4(c, 1.0);
}
