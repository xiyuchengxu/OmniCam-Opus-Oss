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
constexpr int luma(int y) {
    return (y * 157 + std::min(y, 1023 - y) * 18 + 128) / 256;
}
constexpr int cbTone(int cb) {
    return 512 + (cb - 512) * (cb < 512 ? 112 : 132) / 256;
}
constexpr int crTone(int cb, int cr) {
    const int amber = std::clamp((512 - cb) * 2 - (cr - 512), 0, 72);
    return 512 + (cr - 512) * (cr > 512 ? 110 - amber/4 : 132) / 256;
}
inline bool prepare(uint16_t *y, uint16_t *uv, int width, int height, int pitch, int uvPitch) {
    if (!valid(y, uv, width, height, pitch, uvPitch)) return false;
    for (int row = 0; row < height; ++row) {
        auto *line = y + row * pitch;
        for (int col = 0; col < width; ++col) line[col] = luma(line[col]);
    }
    // Account for the warmer MFNR input before GR's orange/red rendering.
    // Taper the white balance offset to zero as the colour becomes saturated.
    for (int row = 0; row < height/2; ++row) {
        auto *line = uv + row * uvPitch;
        for (int col = 0; col < width; col+=2) {
            const int cb = line[col];
            const int cr = line[col+1];
            const int neutral = std::clamp(40 - std::max(std::abs(cb-512),std::abs(cr-512)), 0, 32) / 8;
            line[col] = cbTone(cb) + neutral;
            line[col+1] = crTone(cb, cr) - neutral;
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
