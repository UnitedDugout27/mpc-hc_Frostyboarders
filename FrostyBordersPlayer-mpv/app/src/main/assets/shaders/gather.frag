// Pass 1 (small buffer): the two clips the FrostyBorders script blurs, side by side (top and
// bottom for letterbox). Frosty: the outer quarter of the picture at each edge; Clone: the
// picture's edge, as wide as the border. Stored as FastBlur works on them: luma squared, chroma linear.
varying vec2 vUv;
uniform VIDEO_SAMPLER uVideo;
uniform mat4 uTexMatrix;     // SurfaceTexture transform
uniform vec4 uCrop;          // part of the video shown: u0, v0, u1, v1 (0..1, top-left origin)
uniform float uPillar;       // 1 = borders left/right
uniform vec4 uRegion;        // the clips as picture fractions on the border axis: A0, A1, B0, B1
uniform vec3 uGather;        // one buffer texel in picture fractions: A along, B along, other axis

vec3 video(vec2 pf) {
    vec2 uv = mix(uCrop.xy, uCrop.zw, clamp(pf, 0.0, 1.0));
    vec2 st = (uTexMatrix * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy;
    return texture2D(uVideo, st).rgb;
}

void main() {
    bool pillar = uPillar > 0.5;
    float along = pillar ? vUv.x : vUv.y;
    bool second = along >= 0.5;
    float local = second ? (along - 0.5) * 2.0 : along * 2.0;
    float pos = mix(second ? uRegion.z : uRegion.x, second ? uRegion.w : uRegion.y, local);
    float other = pillar ? vUv.y : vUv.x;
    float fpA = second ? uGather.y : uGather.x;
    vec3 acc = vec3(0.0);
    for (int i = 0; i < 4; i++) {
        for (int j = 0; j < 4; j++) {
            float a = pos + (float(i) - 1.5) * 0.25 * fpA;
            float o = other + (float(j) - 1.5) * 0.25 * uGather.z;
            vec3 ycc = toYcc(video(pillar ? vec2(a, o) : vec2(o, a)));
            acc += vec3(sqY(ycc.x), ycc.y, ycc.z);
        }
    }
    gl_FragColor = packBuf(acc / 16.0);
}
