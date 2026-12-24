// Shared by gather.frag and final.frag (FrostyRenderer prepends it).
// Y'CbCr like the script's YUV video: limited range, code values / 255.
uniform float uHD;           // 1 = BT.709, 0 = BT.601
uniform float uSq;           // 1 = buffers are 16-bit: luma stored squared, as FastBlur blurs it;
                             // 0 = 8-bit buffers (some TV boxes): luma stored as is, because squared
                             // luma in 8 bits keeps too few dark shades and the borders band.
                             // With uPack the 8-bit buffers hold ~16 bits of luma, so it can be squared again.
                             // (No dither inside the small buffers: it would be stretched into streaks.)

const float Y16 = 16.0 / 255.0;
const float C128 = 128.0 / 255.0;

vec3 Kc() {
    return uHD > 0.5 ? vec3(0.2126, 0.7152, 0.0722) : vec3(0.299, 0.587, 0.114);
}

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

float sqY(float y) { return uSq > 0.5 ? y * y : y; }
float unsqY(float v) { return uSq > 0.5 ? sqrt(max(v, 0.0)) : v; }

// Uniform 0..1 from (x, y, seed). Stays random at large screen coordinates.
float hash13(vec3 p3) {
    p3 = fract(p3 * 0.1031);
    p3 += dot(p3, p3.zyx + 31.32);
    return fract((p3.x + p3.y) * p3.z);
}

// Triangular dither of +-1 step of 8 bits, per pixel: rounding to 8 bits then leaves noise too
// fine to see instead of visible steps in smooth gradients
float dither8(vec2 frag, float seed) {
    return (hash13(vec3(frag, seed)) + hash13(vec3(frag.yx, seed + 53.0)) - 1.0) / 255.0;
}

vec3 toYcc(vec3 rgb) {
    vec3 k = Kc();
    float y = dot(rgb, k);
    float cb = (rgb.b - y) / (2.0 * (1.0 - k.z));
    float cr = (rgb.r - y) / (2.0 * (1.0 - k.x));
    return vec3(Y16 + y * (219.0 / 255.0), C128 + cb * (224.0 / 255.0), C128 + cr * (224.0 / 255.0));
}

vec3 toRgb(vec3 ycc) {
    vec3 k = Kc();
    float y = (ycc.x - Y16) * (255.0 / 219.0);
    float cb = (ycc.y - C128) * (255.0 / 224.0);
    float cr = (ycc.z - C128) * (255.0 / 224.0);
    float r = y + 2.0 * (1.0 - k.x) * cr;
    float b = y + 2.0 * (1.0 - k.z) * cb;
    float g = (y - k.x * r - k.z * b) / k.y;
    return clamp(vec3(r, g, b), 0.0, 1.0);
}
