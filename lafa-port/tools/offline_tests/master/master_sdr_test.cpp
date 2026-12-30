// Host and Android NDK clang++: -std=c++17 -fsyntax-only master_sdr_test.cpp
#include "../../../app/src/main/cpp/master_sdr.h"
#include "../../../app/src/main/cpp/gr_tele.h"

namespace {
using namespace master_sdr;
constexpr bool ordered(float drc) {
    const float g = lift(drc);
    if (tone(0, g) != 0 || tone(4095, g) != 4095) return false;
    int last = 0;
    for (int y = 1; y <= 4095; ++y) {
        const int value = tone(y, g);
        if (value < last || value < y || value > 4095) return false;
        last = value;
    }
    return true;
}
constexpr bool fallbackOk() {
    for (int i = 1; i <= 256; ++i) if (fallback(i) < fallback(i - 1)) return false;
    return fallback(0) == 0 && fallback(128) == 2715 && fallback(256) == 4095;
}
static_assert(fallbackOk());
static_assert(suppressMask(false, 1, 0));
static_assert(!suppressMask(true, 1, 0) && !suppressMask(true, 1, 1));
static_assert(!suppressMask(false, 0, 0) && !suppressMask(false, 1, 1));
static_assert(!suppressMask(false, 2, 0) && !suppressMask(false, 1, 2));
static_assert(ordered(1.0f) && ordered(1.833f) && ordered(3.0f));
static_assert(lift(-1) == lift(1) && lift(100) == lift(1));
static_assert(lift(1) < lift(1.833f) && lift(1.833f) < lift(3) && lift(3) == lift(10));
static_assert(tone(1024, lift(1)) < tone(1024, lift(1.833f)));

constexpr bool jpegROk() {
    const float g = baseGain(1.8f, true);
    if (tone(0, g, true) != 0 || tone(4095, g, true) != 4095) return false;
    int last = 0;
    for (int y = 1; y <= 4095; ++y) {
        const int value = tone(y, g, true);
        if (value < last || value > 4095) return false;
        if (tone(y, baseGain(1.8f, false), false) != tone(y, lift(1.8f))) return false;
        last = value;
    }
    return tone(128, g, true) > tone(128, lift(1.8f))
        && tone(2048, g, true) < tone(2048, lift(1.8f));
}
constexpr bool chromaOk() {
    float matrix[]{1,0,0, 0,1,0, 0,0,1};
    if (!softenChroma(matrix)) return false;
    constexpr float luma[] = {0.2126f, 0.7152f, 0.0722f};
    for (int i = 0; i < 3; ++i) {
        const float sum = matrix[3*i] + matrix[3*i+1] + matrix[3*i+2];
        const float diff = luma[0]*matrix[i] + luma[1]*matrix[i+3] + luma[2]*matrix[i+6] - luma[i];
        if (sum < 0.99999f || sum > 1.00001f || diff < -0.00001f || diff > 0.00001f) return false;
        if (!(matrix[i*4] > 0 && matrix[i*4] < 1)) return false;
    }
    float bad[]{1,0,0, 0,1,0, 0,0,0};
    if (softenChroma(bad) || bad[0] != 1) return false;
    bad[6] = 5;
    bad[8] = -4;
    return !softenChroma(bad) && bad[0] == 1;
}
static_assert(jpegROk());
static_assert(chromaOk());
constexpr bool grTeleOk(bool night) {
    if (grTone(0, night) != 0 || grTone(4095, night) != 4095) return false;
    for (int y = 1; y <= 4095; ++y) {
        if (grTone(y, night) < grTone(y - 1, night) || grTone(y, night) > 4095) return false;
        if (night && grTone(y, night) != tone(y, 3.f)) return false;
    }
    return true;
}
static_assert(grTeleOk(false) && grTeleOk(true));
static_assert(grTone(256, false) > 256 && grTone(3000, false) < 3000);
constexpr bool previewOk(bool xpan) {
    constexpr int n = 5;
    float rgb[n*n*n*3]{};
    for (int i = 0; i < n*n*n; ++i)
        for (int c = 0, stride = 1; c < 3; ++c, stride *= n) rgb[3*i+c] = (i/stride)%n;
    lookPreview<n>(rgb, xpan);
    for (int i = 0; i < n*n*n; ++i) {
        const float r = previewScale(xpan,0)*(i%n);
        const float g = previewScale(xpan,1)*((i/n)%n);
        const float b = previewScale(xpan,2)*((i/(n*n))%n);
        for (int c = 0, stride = 1; c < 3; ++c, stride *= n) {
            float diff = rgb[3*i+c] - previewScale(xpan,c)*((i/stride)%n);
            if (xpan || r <= g || g <= b) {
                if (diff < -0.00001f || diff > 0.00001f) return false;
            } else if ((c == 0 && diff > 0.00001f) || (c != 0 && diff < -0.00001f)) return false;
            if (rgb[3*i+c] < 0 || rgb[3*i+c] > n-1) return false;
        }
    }
    return true;
}
static_assert(previewOk(true) && previewOk(false));
static_assert(previewScale(true, 0) == previewScale(true, 2) && previewScale(true, 1) == 0.68f);
static_assert(previewScale(false, 0) < previewScale(false, 1) && previewScale(false, 1) < previewScale(false, 2));
static_assert(gr_tele::frame(37, 4, 3) && !gr_tele::frame(37, 2, 0));
constexpr bool mfnrRange() {
    int last = 0;
    for (int v = 0; v <= 1023; ++v) {
        int next = gr_tele::luma(v);
        if (next < last || next > v) return false;
        last = next;
        int cb = gr_tele::cbTone(v);
        if (cb < 0 || cb > 1023) return false;
        for (int u : {0, 100, 450, 512, 1019, 1023}) {
            int cr = gr_tele::crTone(u, v);
            if (cr < 0 || cr > 1023) return false;
        }
    }
    return last == 627 && gr_tele::luma(512) == 350;
}
static_assert(mfnrRange());
static_assert(!gr_tele::frame(37, 4, 0) && !gr_tele::frame(34, 4, 3) && !gr_tele::frame(33, 4, 3));
static_assert(gr_tele::detail(400, 398, 402, 402, 400) == 400);
static_assert(gr_tele::detail(400, 100, 510, 400, 400) > 400);
static_assert(gr_tele::detail(240, 100, 510, 240, 240) < 240);
static_assert(gr_tele::detail(0, 900, 900, 900, 900) == 0);
static_assert(gr_tele::detail(1023, 0, 0, 0, 0) == 1023);
static_assert(gr_tele::warmth(920, 472, 545) == 192);
static_assert(gr_tele::warmth(550, 472, 545) == 0 && gr_tele::warmth(920, 600, 430) == 0);
static_assert(gr_tele::warmth(920, 506, 518) == 96);
static_assert(gr_tele::amberBias(500, 370, 590) == 28);
static_assert(gr_tele::amberBias(900, 512, 512) == 0 && gr_tele::amberBias(100, 370, 590) == 0);
static_assert(gr_tele::amberBias(500, 450, 670) == 0 && gr_tele::amberBias(500, 410, 465) == 0);
static_assert(gr_tele::warmth(920, 512, 512) == 0 && gr_tele::warmth(920, 335, 690) == 0);
} // namespace
