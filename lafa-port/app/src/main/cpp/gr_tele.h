#pragma once

#include <algorithm>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <new>

// RMX5200 7.006.424 BasicTone uses 10-bit values in the low bits of
// 16-bit words. Widths and pitches here are in samples, not bytes.
namespace gr_tele {
constexpr bool frame(int mode, int logical, int physical) {
    return mode == 37 && logical == 4 && physical == 3;
}

constexpr bool wideFrame(int mode, int logical, int physical) {
    return mode == 37 && logical == 3 && physical == 2;
}

constexpr int detail(int y, int left, int right, int up, int down) {
    const int lo = std::min(std::min(left, right), std::min(up, down));
    const int hi = std::max(std::max(left, right), std::max(up, down));
    // Restrict contrast to the measured neighbourhood. Uniform areas, low noise,
    // clipped highlights and the outside edges of strokes stay untouched.
    const int limit = std::clamp((hi - lo - 22) / 3, 0, 64);
    const int delta = (4*y - left - right - up - down) * 5 / 16;
    return y + std::clamp(delta, -std::min(limit, std::max(0, y - lo)),
                           std::min(limit, std::max(0, hi - y)));
}

// Recover local contrast lost to the six-frame denoiser before APS scales the
// image. Both scales read the same frame. Ignore isolated noise on flat
// areas and keep strong edges within the surrounding luminance range.
constexpr int mfnrDetail(int y, int nearSum, int l, int r, int u, int d) {
    const int lo = std::min(std::min(l, r), std::min(u, d));
    const int hi = std::max(std::max(l, r), std::max(u, d));
    const int nearY = (nearSum + 2) / 4;
    const int range = std::max(hi, nearY) - std::min(lo, nearY);
    if (range <= 10 || y <= 16 || y >= 1007) return y;
    const int wide = 4*y - l - r - u - d;
    const int fine = 4*y - nearSum;
    // Strength falls off for conflicting directions (e.g. a hot pixel beside
    // a dark line). Allow just a few extra levels on low-contrast fine strokes.
    const int amount = (wide*7 + std::clamp(fine, -224, 224)*9) / 16;
    const int limit = std::min({(range - 10) / 2, 94, (1023-y)/2, y/2});
    const int pad = std::min({10, range/5, std::max(0, (216 - range)/8)});
    const int up = std::min(limit, std::max(0, std::max(hi, nearY) - y + pad));
    const int down = std::min(limit, std::max(0, y - std::min(lo, nearY) + pad));
    return y + std::clamp(amount, -down, up);
}

// Fade out the residual amber cast in near-neutral, bright material.
// Leave coloured objects, grayscale, blue shadows and skin midtones alone.
constexpr int warmth(int y, int cb, int cr) {
    int light = std::clamp(y - 560, 0, 224);
    int amber = std::clamp(cr - cb, 0, 24);
    int neutral = std::clamp(112 - std::max(512 - cb, cr - 512), 0, 48);
    return light * amber * neutral / 1344; // Q8, maximum 192 / 256
}

// The white keys on the 72/120 mm samples still show excess red in the
// midtones, while some adjacent surfaces are already cool. With the default
// palette, remove at most half the remaining chroma in warm near-greys.
// Taper towards yellow, red, saturated colours and deep shadows.
constexpr int balance(int y, int cb, int cr, bool neutralPalette) {
    const int base = warmth(y, cb, cr);
    if (!neutralPalette || y <= 208 || cb >= 512 || cr <= 512) return base;
    const int blue = 512-cb, red = cr-512, peak = std::max(blue, red);
    const int neutral = std::clamp(64-peak, 0, 32);
    const int hue = std::clamp(3*std::min(blue, red)-peak, 0, 8);
    const int light = std::min(y-208, 256);
    const int extra = neutral * hue * light / 512; // Q8, maximum 128
    return base + ((256-base)*extra+128)/256;
}

// Use a second, narrower hue range for orange-yellow midtones. Fade out
// toward strongly red objects, deep shadows and low-chroma highlights.
constexpr int amberBias(int y, int cb, int cr) {
    int u = 512 - cb, v = cr - 512;
    int depth = std::clamp(u - 24, 0, 96);
    int hue = std::clamp(std::min(v, u-v), 0, 48);
    int light = std::clamp(y - 136, 0, 160);
    return depth * hue * light * 7 / 184320; // up to 28 of 1024
}

constexpr bool geometry(int width, int height) {
    const int w = std::max(width, height);
    const int h = std::min(width, height);
    return h > 0 && (w <= 4096 || (w == 5888 && h == 4416) || (w == 8192 && h == 6144));
}

// 90-degree rotations of the 26 MP buffer use 64 padded samples per row.
constexpr bool strideBytes(int w, int h, int stride) {
    return geometry(w, h) && (stride == w * 2 || (w == 4416 && h == 5888 && stride == 8960));
}

inline bool valid(const uint16_t *y, const uint16_t *uv, int width, int height, int pitch, int uvPitch) {
    if (!y || !uv || width < 16 || height < 16 || !geometry(width, height) ||
        ((width | height) & 1) || pitch < width || uvPitch < width ||
        pitch > 8192 || uvPitch > 8192) return false;
    // Reject high-aligned P010 and unexpected buffers before changing any pixel.
    for (int row = 0; row < height; ++row) {
        uint16_t mask = 0;
        for (int x = 0; x < width; ++x) mask |= y[row*pitch+x];
        if (row < height/2) {
            for (int x = 0; x < width; ++x) mask |= uv[row*uvPitch+x];
        }
        if (mask > 1023) return false;
    }
    return true;
}

// The offline processor already emits a display-referred 10-bit image.
// Give the GR look headroom before it clips bright colours at the first LMT.
// The six-frame path needs its existing shadow contrast. Roll off above
// the toe and round once to keep neighbouring input levels in order.
// Full-resolution remosaic comes in with a separate black/white range.
constexpr int luma(int y, bool high = false) {
    const int mid = std::min(y, 1023-y);
    if (high) {
        // Retain the remosaic white point and lift only shadows and lower midtones.
        const int toe = std::max(0, std::min({y, 216, 650-y}));
        return (157*y + 18*mid - 54*std::max(0, y-400) + 46*toe + 128) / 256;
    }
    return (157*y + 18*mid - 48*std::max(0, y-400) + 128) / 256;
}
constexpr int cbTone(int cb) {
    return 512 + (cb - 512) * (cb < 512 ? 112 : 132) / 256;
}
constexpr int crTone(int cb, int cr) {
    const int amber = std::clamp((512 - cb) * 2 - (cr - 512), 0, 72);
    return 512 + (cr - 512) * (cr > 512 ? 110 - amber/4 : 132) / 256;
}

// The tele ISP feeds display-referred warm colours to a look designed for
// a flatter input. Keep green and blue above the steep toe of the GR LUT.
// Use the hue before the LUT: afterwards orange and red can be indistinguishable.
struct Lift { float r, g, b; };
constexpr float ramp(float x) {
    x = std::clamp(x, 0.f, 1.f);
    return x*x*(3.f-2.f*x);
}
constexpr Lift warmInput(float r, float g, float b) {
    const float span = r-b;
    if (span <= .12f || r <= g || g <= b) return {};
    const float hue = (g-b)/span;
    const float w = ramp((hue-.10f)/.23f) * ramp((.84f-hue)/.44f)
                  * ramp((span-.12f)/.22f) * ramp((span/r-.35f)/.32f);
    // Fade only the lift near white. Disabling chroma correction as red
    // approaches clipping would turn a bright orange gradient back to red.
    const float light = .19f * std::min(1.f-r, span);
    return {w*light, w*(light+.47f*(r-g)), w*(light+.39f*span)};
}

// Neutral GR preview occasionally loses a few red levels on pale surfaces.
// Reduce only the cyan component, by at most 7/255, without crossing grey.
constexpr float restoreRed(float r, float g, float b) {
    const float low = std::min(g,b), span = std::max(g,b)-r;
    if (r >= low || span >= .16f || low <= .25f) return r;
    return r + std::min(.70f*(low-r), 7.f/255.f)
             * ramp((.16f-span)/.09f) * ramp((low-.25f)/.22f);
}

// The GR look can push pale cool reflections to fully saturated cyan. Measure
// strength before the look so a saturated blue object stays saturated.
// cb and cr are signed fractions of the full 10-bit range.
constexpr float paleCool(float y, float cb, float cr) {
    if (cb <= 0.f || cr >= 0.f || y <= .31f) return 0.f;
    const float peak = std::max(cb, -cr);
    return ramp((y-.31f)/.29f) * ramp((.235f-peak)/.105f)
         * ramp((std::min(cb,-cr)-.006f)/.03f);
}

// Sample the existing styled cube at adjusted input coordinates. Every
// offset is non-negative, so ascending traversal reads only untouched nodes.
template<int N> constexpr void prepareLook(float *cube, bool neutralPalette) {
    static_assert(N >= 2);
    for (int b = 0; b < N; ++b) for (int g = b+1; g < N; ++g) for (int r = g+1; r < N; ++r) {
        const auto d = warmInput(float(r)/(N-1), float(g)/(N-1), float(b)/(N-1));
        if (d.g <= 0.f) continue;
        const float x = std::min(r+d.r*(N-1),float(N-1));
        const float y = std::min(g+d.g*(N-1),float(N-1));
        const float z = std::min(b+d.b*(N-1),float(N-1));
        const int ix = std::min(int(x),N-2), iy = std::min(int(y),N-2), iz = std::min(int(z),N-2);
        auto *out = cube + 3*(r+N*(g+N*b));
        const auto *p = cube + 3*(ix+N*(iy+N*iz));
        for (int k = 0; k < 3; ++k) {
            auto row = [&](int off) { return p[off+k]+(x-ix)*(p[off+k+3]-p[off+k]); };
            auto plane = [&](int off) { return row(off)+(y-iy)*(row(off+3*N)-row(off)); };
            out[k] = plane(0)+(z-iz)*(plane(3*N*N)-plane(0));
        }
    }
    if (neutralPalette) {
        for (int i = 0; i < N*N*N; ++i) {
            auto *out = cube + 3*i;
            out[0] = restoreRed(out[0], out[1], out[2]);
            if (out[0] >= std::min(out[1], out[2])) continue;
            const float r = float(i%N)/(N-1), g = float((i/N)%N)/(N-1), b = float(i/(N*N))/(N-1);
            const float y = .299f*r + .587f*g + .114f*b;
            const float cool = paleCool(y, (b-y)*.564f, (r-y)*.713f);
            // Only compress chroma added by the LUT, not the source colour.
            const float span = std::max(out[1],out[2])-out[0];
            const float source = std::max(g,b)-r;
            if (cool <= 0.f || span <= source) continue;
            const float hue = ramp((std::min(out[1],out[2])-out[0])/.10f);
            const float amount = cool * hue * (span-source)/span;
            const float lum = .299f*out[0] + .587f*out[1] + .114f*out[2];
            for (int k=0; k<3; ++k) out[k] += amount * (lum-out[k]);
        }
    }
}

// The film curve clips the red channel of low-chroma blues before
// desaturation. Recover the hue and texture from the original cube node.
// Fade to the stock look at greys, violets, cyan and saturated primaries.
constexpr void bluePreview(float *out, float r, float g, float b, bool wide) {
    const float span = b-r;
    if (span <= .015f || g <= r || b <= g || out[2] <= out[0]) return;
    const float hue = (g-r)/span;
    const float weight = ramp((span-.015f)/.065f) * ramp(hue/.16f)
                       * ramp((.85f-hue)/.24f) * ramp((.96f-span)/.32f)
                       * ramp((out[2]-out[0])/.06f);
    if (weight <= 0.f) return;
    const float input = .299f*r + .587f*g + .114f*b;
    const float y = .299f*out[0] + .587f*out[1] + .114f*out[2];
    const float target = .32f*y + .68f*input*((wide ? .78f : .68f) + .21f*(1.f-input));
    const float t = .04f + .51f*hue;
    // Low-chroma blue needs the film toe correction, but its ceiling made
    // a blue subject as grey as a white surface with a cool reflection.
    // Recover chroma from the input, keeping the corrected hue and luma.
    const float vivid = ramp((span-.24f)/.26f) * ramp((.69f-hue)/.24f)
                      * ramp((input-.13f)/.27f);
    const float offset = .587f*t+.114f;
    const float range = std::min({std::max(out[2]-out[0], vivid*.91f*span),
                                  .91f*span, .39f*target+.032f+.51f*vivid,
                                  target/offset, (1.f-target)/(1.f-offset)});
    const float red = target - offset*range;
    out[0] += weight*(red-out[0]);
    out[1] += weight*(red+t*range-out[1]);
    out[2] += weight*(red+range-out[2]);
}

// The GR preview from both extra lenses has a steep black toe and bright
// diffuse whites. Keep the endpoints and scale all three channels together
// through the midtones. Use the source only to recover crushed shadows.
constexpr void previewLevels(float *out, float input, bool wide) {
    const float y = .299f*out[0] + .587f*out[1] + .114f*out[2];
    const float lift = std::clamp(.56f*input-y, 0.f, .055f)
                     * (1.f-ramp(y/.24f));
    const float gain = 1.f - (wide ? .25f : .26f) * ramp((y-.20f)/.38f)
                     * ramp((1.f-y)/.34f);
    for (int k=0; k<3; ++k) out[k] = std::min(1.f, out[k]*gain + lift);
}

// On the extra sensors the film toe can leave only red in moderately
// warm midtones. Use the hue before the toe, and preserve the film's
// variation in brightness. Do not tint a monochrome or inverted look.
constexpr void warmPreview(float *out, float r, float g, float b, bool wide) {
    const float span = r-b;
    if (span <= .025f || g >= r || out[0] <= std::max(out[1], out[2])) return;
    const float hue = (g-b)/span;
    const float input = .299f*r + .587f*g + .114f*b;
    const float saturation = span/r;
    // Leave saturated reds, yellows and highlights to the original look.
    const float weight = ramp((span-.025f)/.09f) * ramp((hue+.12f)/.28f)
                       * ramp((.65f-hue)/.20f) * ramp((.87f-saturation)/.18f)
                       * ramp((.65f-input)/.18f) * ramp((out[0]-out[1])/.055f);
    if (weight <= 0.f) return;
    const float y = .299f*out[0] + .587f*out[1] + .114f*out[2];
    const float target = wide ? .48f*y + .52f*.48f*input
                              : y + std::clamp(.64f*input-y, 0.f, .075f);
    const float t = .15f + .58f*hue;
    const float offset = .299f + .587f*t;
    const float range = std::min({out[0]-out[2], (wide ? .34f : .68f)*span,
                                  .62f*target+.008f, target/offset, (1.f-target)/(1.f-offset)});
    const float blue = target-offset*range;
    out[0] += weight*(blue+range-out[0]);
    out[1] += weight*(blue+t*range-out[1]);
    out[2] += weight*(blue-out[2]);
}

// Desaturate around luma, with a second, hue-selective reduction for
// yellows. Do not globally cool neutral greys on either sensor.
constexpr void trimPreviewChroma(float *rgb, bool wide) {
    const float r = rgb[0], g = rgb[1], b = rgb[2];
    const float y = .299f*r + .587f*g + .114f*b;
    const float yellow = ramp((std::min(r,g)-b)/.10f)
                       * ramp((g-b-.45f*(r-g))/.10f);
    // Protect neutral shadows from the film toe. Cyan remnants on the
    // tele sensor are strongest in pale, low-chroma surfaces.
    const float shadow = .14f * (1.f-ramp(y/.24f));
    const float cool = wide ? 0.f : .44f * ramp((std::min(b,g)-r)/.05f)
                     * (1.f-ramp((std::max(b,g)-r-.08f)/.18f));
    const float amount = (wide ? .19f : .135f) + .12f*yellow + shadow + cool;
    for (int k = 0; k < 3; ++k) rgb[k] += (y-rgb[k])*amount;
}

template<int N> constexpr void trimPreview(float *rgb, bool wide) {
    for (int i = 0; i < N*N*N*3; i += 3) {
        trimPreviewChroma(rgb+i, wide);
        const int node = i/3;
        const float sr = float(node%N)/(N-1), sg = float((node/N)%N)/(N-1);
        const float sb = float(node/(N*N))/(N-1);
        bluePreview(rgb+i, sr, sg, sb, wide);
        previewLevels(rgb+i, .299f*sr+.587f*sg+.114f*sb, wide);
        warmPreview(rgb+i, sr, sg, sb, wide);
    }
}

// P010 shares chroma across four luma samples. Translate the same input
// transform into Y'CbCr once per block, retaining the individual luma detail.
constexpr void warmBlock(uint16_t *a, uint16_t *b, uint16_t *c, bool high) {
    const int u = c[0]-512, v = c[1]-512;
    if (u >= 0 || v <= 0) return;
    const float y = (a[0]+a[1]+b[0]+b[1])*.25f;
    const auto d = warmInput(std::min(1.f,(y+1.402f*v)/1023.f), (y-.344f*u-.714f*v)/1023.f,
                             std::max(0.f,(y+1.772f*u)/1023.f));
    if (d.g <= 0.f) return;
    // Remosaic and six-frame MFNR use different input ranges and luma curves.
    const float scale = high ? 1.10f : .72f;
    const float dy = (.299f*d.r+.587f*d.g+.114f*d.b)*scale;
    const int delta = int(dy*1023+.5f);
    a[0]=std::min(1023,a[0]+delta); a[1]=std::min(1023,a[1]+delta);
    b[0]=std::min(1023,b[0]+delta); b[1]=std::min(1023,b[1]+delta);
    c[0]=std::clamp(int(c[0]+(d.b*scale-dy)*577.3f+.5f),0,1023);
    c[1]=std::clamp(int(c[1]+(d.r*scale-dy)*729.7f+.5f),0,1023);
}
// Hybrid RAW on the ultra-wide and non-remosaic tele paths has its own
// display curve. Compress contrast before the film LUT clips individual
// channels. Never feed this path through the half-range remosaic mapping.
constexpr int hybridY(int y, bool wide) {
    // The 16 mm frame reaches the film curve with a much lower black
    // point than tele. Roll off the shadow lift across the midtones.
    if (wide) return (64*y + 73*std::min(y,340) + 214*std::min(y,145)
                    + 545*std::min(y,40) + 128) / 256;
    return (75*y + 64*std::min(y,350) + 139*std::min(y,128)
                 + 500*std::min(y,48) + 128) / 256;
}
constexpr int trimChroma(int c, int scale) {
    return 512 + ((int(c)-512)*scale + ((c < 512) ? -128 : 128)) / 256;
}
// BasicTone can magnify both blue chroma components several times.
// Attenuate negative Cr more than positive Cb to keep blue out of cyan.
// Use a hue gate and leave a neutral core. Along any ray through grey,
// the corrected chroma still grows with the source chroma.
constexpr void blueInput(int &cb, int &cr, bool wide) {
    const int u = cb - 512, v = 512 - cr;
    if (u <= 0 || v <= 0 || v*8 <= u || u*2 <= v) return;
    const int blue = std::clamp((v*8-u)*128/u, 0, 256);
    const int cyan = std::clamp((2*u-v)*384/u, 0, 256);
    const int peak = std::max(u,v);
    const int weight = std::min({blue, cyan, std::clamp((384-peak)*2, 0, 256)});
    const int reduceU = wide ? 176 : 136;
    const int reduceV = wide ? 202 : 179;
    cb -= (std::max(0,u-5)*weight*reduceU + 32768)/65536;
    cr += (std::max(0,v-3)*weight*reduceV + 32768)/65536;
}

inline bool prepareHybrid(uint16_t *y, uint16_t *uv, int width, int height, int pitch, int uvPitch, bool wide) {
    if (!valid(y, uv, width, height, pitch, uvPitch)) return false;
    for (int row = 0; row < height; ++row) {
        auto *l = y + row*pitch;
        for (int x = 0; x < width; ++x) l[x] = hybridY(l[x], wide);
        if (row % 2 != 0) continue;
        auto *line = uv + row/2*uvPitch;
        for (int x = 0; x < width; x += 2) {
            int cb = line[x], cr = line[x+1];
            blueInput(cb, cr, wide);
            const int yellow = std::clamp(512-cb-std::abs(cr-512)/2, 0, 48);
            const int scale = (wide ? 122 : 108) - yellow/4;
            line[x] = trimChroma(cb, scale);
            line[x+1] = trimChroma(cr, scale);
        }
    }
    return true;
}
inline bool prepare(uint16_t *y, uint16_t *uv, int width, int height, int pitch, int uvPitch,
                    bool high = false, bool neutralPalette = false) {
    if (!valid(y, uv, width, height, pitch, uvPitch)) return false;
    // Account for the warmer MFNR input before GR's orange/red rendering.
    // Taper the white balance offset to zero as the colour becomes saturated.
    for (int row = 0; row < height/2; ++row) {
        auto *line = uv + row * uvPitch;
        auto *a = y + 2 * row * pitch;
        for (int col = 0; col < width; col+=2) {
            warmBlock(a+col, a+pitch+col, line+col, high);
            int cb = line[col], cr = line[col+1];
            if (neutralPalette) blueInput(cb, cr, false);
            // Full-size remosaic has already balanced white. Leave neutral
            // chroma centred and preserve colour through the GR look.
            if (high) {
                line[col] = 512 + (cb - 512) * 119 / 256;
                line[col+1] = 512 + (cr - 512) * 112 / 256;
                continue;
            }
            const int neutral = std::clamp(40 - std::max(std::abs(cb-512),std::abs(cr-512)), 0, 32) / 8;
            if (neutralPalette && cb > 512 && cr < 512) {
                const float light = float(a[col]+a[col+1]+a[pitch+col]+a[pitch+col+1])/(4*1023);
                const float amount = paleCool(light, (cb-512)/1023.f, (cr-512)/1023.f);
                if (amount > 0.f) {
                    const float scale = 1.f - .64f*amount;
                    const float offset = neutral * (1.f-amount);
                    line[col] = int(512.5f + (cbTone(cb)-512)*scale + offset);
                    line[col+1] = int(512.5f + (crTone(cb,cr)-512)*scale - offset);
                    continue;
                }
            }
            line[col] = cbTone(cb) + neutral;
            line[col+1] = crTone(cb, cr) - neutral;
        }
        for (int col = 0; col < width; ++col) {
            a[col] = luma(a[col], high);
            a[pitch+col] = luma(a[pitch+col], high);
        }
    }
    return true;
}

// The JPEG/R base can leave too little blue in gold and cream under mixed
// light. Match only a yellow-dominant excursion, not a general WB shift.
// Q8, taper at dark/noisy pixels and saturated primaries, preserve luma.
constexpr int hdrYellow(int y, int cb, int cr, bool high) {
    int yellow = 512 - cb, red = cr - 512;
    if (yellow <= 3 || red < -12 || red >= yellow || yellow >= 256) return 0;
    int hue = std::clamp(yellow - red - std::max(0, red/4), 0, 24);
    int light = std::clamp(y - 128, 0, 192);
    int falloff = std::min({64, 256-yellow, (red+12)*4});
    int weight = high ? 48 : 32;
    return (hue * light * falloff * weight) / (24 * 192 * 64);
}

// Use the measured hue and chroma rather than a global temperature
// shift. Leave neutral grey, pure blue and saturated cyan untouched.
constexpr int teleChromaScale(int cb, int cr) {
    const int u = cb - 512, v = 512 - cr;
    const int hue = std::clamp(std::min(u,v)*2, 0, 24);
    const int neutral = std::clamp(80 - std::max(u,v), 0, 48);
    return 230 - (hue * neutral) / 10;
}

inline bool finish(uint16_t *y, uint16_t *uv, int width, int height, int pitch, int uvPitch,
                   bool neutralPalette, bool mfnr = false, bool hdr = false, bool high = false) {
    const int radius = mfnr ? 6 : 4;
    if (!valid(y, uv, width, height, pitch, uvPitch)) return false;
    // Keep a ring of source rows for vertical comparisons during in-place processing.
    std::unique_ptr<uint16_t[]> rows(new(std::nothrow) uint16_t[(radius+1)*width]);
    if (!rows) return false;
    for (int row = 0; row < height; ++row) {
        uint16_t *out = y + row*pitch;
        if (row % 2 == 0) {
            uint16_t *chroma = uv + (row/2)*uvPitch;
            for (int x = 0; x < width; x += 2) {
                const int lum = (out[x]+out[x+1]+out[pitch+x]+out[pitch+x+1]+2)/4;
                const int u = chroma[x], v = chroma[x+1];
                const int amount = balance(lum, u, v, neutralPalette);
                const int bias = amberBias(lum, u, v);
                const int cb = u + (512-u)*amount/256 + bias/2;
                const int cr = v + (512-v)*amount/256 - bias;
                const int trim = hdr && neutralPalette ? hdrYellow(lum, cb, cr, high) : 0;
                const int scale = neutralPalette ? teleChromaScale(cb, cr) : 256;
                chroma[x] = trimChroma(cb + ((512-cb)*trim+128)/256, scale);
                chroma[x+1] = trimChroma(cr - (cr-512)*trim/512, scale);
            }
        }
        auto *src = rows.get() + (row % (radius+1))*width;
        std::memcpy(src, out, width*sizeof(uint16_t));
        if (row < radius || row >= height-radius) continue;
        const auto *above = rows.get() + ((row-radius) % (radius+1))*width;
        const auto *below = out + radius*pitch;
        if (mfnr) {
            const auto *up2 = rows.get() + ((row-2) % (radius+1))*width;
            const auto *down2 = out + 2*pitch;
            for (int x = radius; x < width-radius; ++x) {
                const int nearSum = src[x-2] + src[x+2] + up2[x] + down2[x];
                out[x] = mfnrDetail(src[x], nearSum, src[x-radius], src[x+radius], above[x], below[x]);
            }
        } else {
            for (int x = radius; x < width-radius; ++x)
                out[x] = detail(src[x], src[x-radius], src[x+radius], above[x], below[x]);
        }
    }
    return true;
}
} // namespace gr_tele
