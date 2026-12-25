// Pass 4 (screen): the picture at full resolution, and the border around it the way the
// FrostyBorders script makes it (Frosty, Clone, gradient or plain), with BDivider, Blend,
// Levels gamma, Tweak, AddGrainC-like grain and feather.
varying vec2 vUv;
uniform vec3 uNight;
uniform VIDEO_SAMPLER uVideo;
uniform mat4 uTexMatrix;
uniform sampler2D uBorder;   // the blurred clips (stored bottom-up)
uniform vec2 uScreen;
uniform vec4 uPic;           // picture rectangle on screen: x, y, w, h
uniform vec4 uCrop;
uniform float uPillar;
uniform float uEnabled;      // 0 = plain black borders
uniform vec4 uTone;          // Tweak bright (0..1 scale), cont, sat; Levels gamma
uniform float uGrain;        // grain standard deviation (0..1 scale)
uniform float uSeed;
uniform float uFeather;      // screen px
uniform float uBlend;        // Frosty: opacity of the other side, flipped
uniform vec3 uStyle;         // style, divider px, clone zoom
uniform vec3 uColor;         // border colour (gradient, plain)
uniform vec3 uDivColor;
uniform vec3 uLim;           // buffer texel u, v, 1 = Clone
uniform vec4 uCloneW;        // clone clip widths, screen px: side A, side B; the clips held: A, B

vec3 video(vec2 ab) {
    vec2 uv = mix(uCrop.xy, uCrop.zw, clamp(ab, 0.0, 1.0));
    vec2 st = (uTexMatrix * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy;
    return texture2D(uVideo, st).rgb;
}
// AddGrainC's grain: one Gaussian sample per pixel (Box-Muller), a fresh field per frame unless
// static (the seed is a third coordinate, so moving grain doesn't slide)
float gaussNoise(vec2 p) {
    vec2 q = floor(p);
    float u1 = max(hash13(vec3(q, uSeed)), 1e-6);
    float u2 = hash13(vec3(q.yx, uSeed + 101.0));
    return sqrt(-2.0 * log(u1)) * cos(6.2831853 * u2);
}
float tanh1(float x) { float e = exp(2.0 * clamp(x, -10.0, 10.0)); return (e - 1.0) / (e + 1.0); }
float Phi(float x) {         // clamped: 0 or 1 beyond +-4 anyway, and the cube overflows far out
    x = clamp(x, -4.0, 4.0);
    return clamp(0.5 * (1.0 + tanh1(0.7978845608 * (x + 0.044715 * x * x * x))), 0.0, 1.0);
}

vec3 sampleS(float u, float v, bool pillar, bool sideA) {
    if (uLim.z > 0.5) {
        float h = 0.5 * (pillar ? uLim.x : uLim.y);
        u = sideA ? min(u, 0.5 - h) : max(u, 0.5 + h);
    }
    vec2 uv = pillar ? vec2(u, v) : vec2(v, u);
    vec2 st = vec2(uv.x, 1.0 - uv.y);
    if (uPack < 0.5) return texture2D(uBorder, st).rgb;
    // Packed: read the four texels at their centres and blend the decoded values here
    vec2 t = st / uLim.xy - 0.5;
    vec2 i = floor(t);
    vec2 f = t - i;
    vec2 c0 = (i + 0.5) * uLim.xy;
    vec3 a = unpackBuf(texture2D(uBorder, c0));
    vec3 b = unpackBuf(texture2D(uBorder, c0 + vec2(uLim.x, 0.0)));
    vec3 c = unpackBuf(texture2D(uBorder, c0 + vec2(0.0, uLim.y)));
    vec3 d = unpackBuf(texture2D(uBorder, c0 + uLim.xy));
    return mix(mix(a, b, f.x), mix(c, d, f.x), f.y);
}

// Feather in screen px, capped like the script (a sixth of the picture)
float featherPx() {
    return uFeather > 0.0 ? min(uFeather, (uPillar > 0.5 ? uPic.z : uPic.w) / 6.0) : 0.0;
}

vec3 borderYcc(vec2 p) {
    bool pillar = uPillar > 0.5;
    float div = uStyle.y;
    float lo = (pillar ? uPic.x : uPic.y) - div;
    float size = (pillar ? uPic.z : uPic.w) + 2.0 * div;
    float scr = pillar ? uScreen.x : uScreen.y;
    float pos = pillar ? p.x : p.y;
    float other = clamp(((pillar ? p.y : p.x) - (pillar ? uPic.y : uPic.x)) / (pillar ? uPic.w : uPic.z), 0.0, 1.0);
    float bA = lo;
    float bB = scr - lo - size;
    bool sideA = pos < lo + 0.5 * size;
    float border = sideA ? bA : bB;
    float f = sideA ? clamp(pos / max(bA, 1.0), 0.0, 1.0) : clamp((pos - lo - size) / max(bB, 1.0), 0.0, 1.0);
    float style = uStyle.x;
    // Frosty with Feather: the script stretches the strip over the border plus 3 x Feather of the picture
    float fx = 3.0 * featherPx();
    float fF = sideA ? clamp(pos / max(bA + fx, 1.0), 0.0, 1.0) : clamp((pos - lo - size + fx) / max(bB + fx, 1.0), 0.0, 1.0);
    if (style > 3.5 && style < 4.5) {                  // Plain
        return toYcc(uColor);
    }
    if (style > 2.5 && style < 3.5) {                  // FrostyGradient
        float x = (sideA ? 1.0 - f : f) * 96.0;
        float c = 1.0 - Phi((x - 24.0) / 30.0);
        return mix(vec3(Y16, C128, C128), toYcc(uColor), c);
    }
    if (style > 0.5 && style < 2.5) {                  // Clone
        // Inside the picture (feather) the border carries on past its inner edge, up to 3 x Feather
        float ext = 3.0 * featherPx() / max(border, 1.0);
        f = sideA ? clamp(pos / max(bA, 1.0), 0.0, 1.0 + ext) : clamp((pos - lo - size) / max(bB, 1.0), -ext, 1.0);
        float w = sideA ? uCloneW.x : uCloneW.y;
        float R = (w >= border) ? uStyle.z : border / max(w, 1.0);
        float zw = max(border, w * R);
        float c = (f * border + (zw - border) * 0.5) / max(zw, 1.0);
        float g = max(sideA ? uCloneW.z : uCloneW.w, 1.0);  // the clip held (wider than w with feather)
        c = sideA ? c * w / g : 1.0 - (1.0 - c) * w / g;
        vec3 v = sampleS(sideA ? c * 0.5 : 0.5 + c * 0.5, 0.5 + (other - 0.5) / R, pillar, sideA);
        v.x = unsqY(v.x);
        return v;
    }
    float k = 0.05;                                    // Frosty: outer 1/20 of the blurred clips
    float uOwn = sideA ? fF * k : 1.0 - k + fF * k;
    float uOpp = sideA ? 1.0 - fF * k : k - fF * k;
    vec3 own = sampleS(uOwn, other, pillar, sideA);
    vec3 opp = sampleS(uOpp, other, pillar, !sideA);
    own.x = unsqY(own.x);
    opp.x = unsqY(opp.x);
    return mix(own, opp, uBlend);
}

// Clone with Feather: the picture by its own edge, blurred like the border (the script blurs the
// clone strip and the picture's first 3 x Feather together), so the picture fades into a blurred
// copy of itself rather than into the border's content.
vec3 clonePicture(vec2 p) {
    bool pillar = uPillar > 0.5;
    float lo = pillar ? uPic.x : uPic.y;
    float size = pillar ? uPic.z : uPic.w;
    float pos = pillar ? p.x : p.y;
    float other = clamp(((pillar ? p.y : p.x) - (pillar ? uPic.y : uPic.x)) / (pillar ? uPic.w : uPic.z), 0.0, 1.0);
    bool sideA = pos < lo + 0.5 * size;
    float g = max(sideA ? uCloneW.z : uCloneW.w, 1.0);
    float c = sideA ? (pos - lo) / g : 1.0 - (lo + size - pos) / g;
    vec3 v = sampleS(sideA ? c * 0.5 : 0.5 + c * 0.5, other, pillar, sideA);
    v.x = unsqY(v.x);
    return v;
}

vec3 grained(vec3 ycc, vec2 p) {
    // std sqrt(var) in 8-bit levels, rounded to whole levels like AddGrainC's 8-bit noise; luma only
    ycc.x += floor(gaussNoise(p) * uGrain * 255.0 + 0.5) / 255.0;
    return toRgb(ycc);
}

vec3 toned(vec3 ycc, vec2 p) {
    float y = Y16 + (219.0 / 255.0) * pow(clamp((ycc.x - Y16) * (255.0 / 219.0), 0.0, 1.0), 1.0 / max(uTone.w, 0.05));
    y = (y - Y16) * uTone.y + Y16 + uTone.x;
    vec2 c = (ycc.yz - C128) * uTone.z + C128;
    return grained(vec3(y, c), p);
}

void main() {
    vec2 p = vUv * uScreen;
    vec2 ab = (p - uPic.xy) / uPic.zw;
    bool inside = ab.x >= 0.0 && ab.x <= 1.0 && ab.y >= 0.0 && ab.y <= 1.0;
    vec3 c;
    bool border = false;         // drawn by FrostyBorders (gets the output dither)
    if (inside) {
        c = video(ab);
        if (uFeather > 0.0 && uEnabled > 0.5) {
            float d = uPillar > 0.5 ? min(p.x - uPic.x, uPic.x + uPic.z - p.x)
                                    : min(p.y - uPic.y, uPic.y + uPic.w - p.y);
            // The script's mask: white over the border and Feather px in, blurred by Feather / 2.25
            float F = max(featherPx(), 0.5);
            float a = d > 3.0 * F ? 0.0 : Phi((F - d) / max(F / 2.25, 0.5));
            c = mix(c, toned(borderYcc(p), p), a);
            border = a > 0.0;
        }
    } else if (uEnabled < 0.5) {
        c = vec3(0.0);
    } else {
        float o = uPillar > 0.5 ? max(uPic.x - p.x, p.x - uPic.x - uPic.z) : max(uPic.y - p.y, p.y - uPic.y - uPic.w);
        c = (o >= 0.0 && o < uStyle.y) ? uDivColor : toned(borderYcc(p), p);
        border = true;
    }
    // The screen is 8-bit: dither the borders' smooth gradients so they don't show steps
    if (border) c += dither8(gl_FragCoord.xy, uSeed + 211.0);
    c *= uNight;                 // night filter (1,1,1 when off): warmer and dimmer, black stays black
    gl_FragColor = vec4(c, 1.0);
}
