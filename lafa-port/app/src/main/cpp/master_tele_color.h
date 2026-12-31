#pragma once

#include <algorithm>
#include <cstdint>
#include "gr_tele.h"

namespace master_color {
// Auto-exposed, auto-balanced Master JPEG/R jobs only. Keep the manual
// controls and outdoor calibration unchanged. Strength is Q8.
constexpr int strength(int width, bool hdr, bool autoWhite, float day) {
    if (width != 16384 || !hdr || !autoWhite || !(day >= 0.f && day < 1.f)) return 0;
    return static_cast<int>(.5f + 256.f * (1.f-day));
}

struct Chroma { int cb, cr; };

// The 50 MP LMT output is interleaved 10-bit Cb,Cr. Near the yellow axis
// the midtones lose blue-yellow separation while reflections drift towards
// red. Taper to zero at the boundaries, including greys and deep orange.
constexpr Chroma restore(int y, int cb, int cr, int amount) {
    const int u = 512 - cb, v = cr - 512;
    if (u <= 14 || u >= 204 || v <= 0 || v >= u || y <= 304 || y >= 976 ||
            amount <= 0 || amount > 256) return {cb, cr};
    const int hue = std::min({16, v, u - v});
    const int sat = std::min({40, u - 14, 204 - u});
    const int light = std::min({160, y - 304, 976 - y});
    const int w = (amount * hue * sat * light + 51200) / 102400;
    // Leave the brightest reflections alone on the blue-yellow axis. Pull
    // the red component part-way towards the new yellow axis to avoid
    // pushing pale material into green or bright material into orange.
    const int extra = std::clamp((158 - u) * 7 / 10, 0, 68) * std::clamp(824-y, 0, 200) / 200;
    const int target = (u + extra) / 2;
    const int red = std::clamp((target - v) * 3 / 4, -42, 28);
    return {cb - (extra * w + 128) / 256, cr + (red * w + (red < 0 ? -128 : 128)) / 256};
}

// The 16K job's 8K LMT buffer has raised shadows before the JPEG/R pass.
// Matched quick-view and final frames put most of the lift at codes 320-576.
// Use one knot per 64 input codes, preserving black and specular white.
constexpr int tone(int y, int amount) {
    constexpr int knots[] = {0, 64, 96, 124, 152, 182, 216, 255, 323,
                             462, 602, 700, 750, 803, 864, 935, 1024};
    if (amount <= 0 || amount > 256 || y <= 0 || y >= 1023) return y;
    const int i = y / 64, f = y % 64;
    const int value = (64-f)*knots[i] + f*knots[i+1];
    return y - ((y*64-value)*amount + 8192) / 16384;
}

inline bool apply(uint16_t *y, uint16_t *uv, int width, int height, int pitch, int amount) {
    if (amount <= 0 || amount > 256 || std::max(width,height) != 8192 ||
            std::min(width,height) != 6144 || pitch != width ||
            !gr_tele::valid(y, uv, width, height, pitch, pitch)) return false;
    uint16_t lut[1024];
    // valid() has checked every sample for low-aligned 10-bit data.
    for (int i = 0; i < 1024; ++i) lut[i] = tone(i, amount);
    for (int row = 0; row < height; row += 2) {
        auto *a = y + row * pitch;
        auto *c = uv + row / 2 * pitch;
        for (int x = 0; x < width; x += 2) {
            a[x] = lut[a[x]];
            a[x+1] = lut[a[x+1]];
            a[x+pitch] = lut[a[x+pitch]];
            a[x+pitch+1] = lut[a[x+pitch+1]];
            // Weight yellow recovery by the corrected luma of this 4:2:0
            // block so restored shadows do not pick up false yellow edges.
            const int mean = (a[x] + a[x+1] + a[x+pitch] + a[x+pitch+1] + 2) / 4;
            const auto result = restore(mean, c[x], c[x+1], amount);
            c[x] = result.cb;
            c[x+1] = result.cr;
        }
    }
    return true;
}
} // namespace master_color
