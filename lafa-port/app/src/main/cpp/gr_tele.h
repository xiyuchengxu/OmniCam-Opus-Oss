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
    if (high) return (124*y + 23*mid + 128) / 256;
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
        for (int i = 0; i < 3*N*N*N; i+=3)
            cube[i] = restoreRed(cube[i], cube[i+1], cube[i+2]);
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
inline bool prepare(uint16_t *y, uint16_t *uv, int width, int height, int pitch, int uvPitch,
                    bool high = false) {
    if (!valid(y, uv, width, height, pitch, uvPitch)) return false;
    // Account for the warmer MFNR input before GR's orange/red rendering.
    // Taper the white balance offset to zero as the colour becomes saturated.
    for (int row = 0; row < height/2; ++row) {
        auto *line = uv + row * uvPitch;
        auto *a = y + 2 * row * pitch;
        for (int col = 0; col < width; col+=2) {
            warmBlock(a+col, a+pitch+col, line+col, high);
            const int cb = line[col];
            const int cr = line[col+1];
            // Full-size remosaic has already balanced white. Leave neutral
            // chroma centred and preserve colour through the GR look.
            if (high) {
                line[col] = 512 + (cb - 512) * 119 / 256;
                line[col+1] = 512 + (cr - 512) * 112 / 256;
                continue;
            }
            const int neutral = std::clamp(40 - std::max(std::abs(cb-512),std::abs(cr-512)), 0, 32) / 8;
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

inline bool finish(uint16_t *y, uint16_t *uv, int width, int height, int pitch, int uvPitch,
                   bool neutralPalette, bool mfnr = false) {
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
                chroma[x] = u + (512-u)*amount/256 + bias/2;
                chroma[x+1] = v + (512-v)*amount/256 - bias;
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
