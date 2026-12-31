// Host and Android NDK clang++: -std=c++17 -fsyntax-only master_sdr_test.cpp
#include "../../../app/src/main/cpp/master_sdr.h"
#include "../../../app/src/main/cpp/master_tele_color.h"
#include "../../../app/src/main/cpp/gr_tele.h"

namespace {
using namespace master_sdr;
static_assert(master_color::strength(16384, true, true, 0.f) == 256);
static_assert(master_color::strength(16384, true, true, .5f) == 128);
static_assert(master_color::strength(16384, true, true, 1.f) == 0);
static_assert(master_color::strength(8192, true, true, 0.f) == 0);
static_assert(master_color::strength(0, true, true, 0.f) == 0);
static_assert(master_color::strength(16384, false, true, 0.f) == 0);
static_assert(master_color::strength(16384, true, false, 0.f) == 0);
constexpr bool checkMasterLuma() {
    for (int q : {0, 1, 64, 128, 192, 255, 256, 257}) {
        int last = 0;
        for (int i = 0; i <= 1023; ++i) {
            const auto y = master_color::tone(i, q);
            if (y < last || y > i || y-last > 3) return false;
            if ((i <= 64 || i == 1023 || q == 0 || q > 256) && y != i) return false;
            if (y < master_color::tone(i, 256)) return false;
            last = y;
        }
    }
    return true;
}
static_assert(checkMasterLuma());
static_assert(master_color::tone(480, 256) < 330);
static_assert(master_color::tone(512, 128) > master_color::tone(512, 256));
static_assert(master_color::tone(704, 256) >= 675);
static_assert(master_color::tone(900, 256) >= 845);
constexpr bool original(int y, int cb, int cr, int amount = 256) {
    const auto value = master_color::restore(y, cb, cr, amount);
    return value.cb == cb && value.cr == cr;
}
static_assert(original(575, 512, 512) && original(720, 505, 519));
static_assert(original(632, 583, 473) && original(626, 460, 608));
static_assert(original(973, 512, 512) && original(990, 440, 553));
static_assert(original(180, 440, 553) && original(638, 265, 591));
static_assert(original(master_color::tone(448, 256), 440, 553));
static_assert(master_color::restore(608, 440, 553, 256).cb < master_color::restore(748, 440, 553, 256).cb);
static_assert(master_color::restore(824, 440, 553, 256).cb == 440);
static_assert(original(642, 440, 553, 0) && original(642, 440, 553, 257));
static_assert(master_color::restore(642, 440, 553, 256).cb < 400);
static_assert(master_color::restore(740, 380, 602, 256).cr < 602);
constexpr bool boundedChroma() {
    for (int u = 14; u <= 204; u += 3) {
        for (int v = 0; v <= u; v += 3) {
            const auto value = master_color::restore(640, 512-u, 512+v, 256);
            if (value.cb < 0 || value.cb > 512-u || value.cr < 512 || value.cr > 1023 ||
                    512-u-value.cb > 68 || value.cr-(512+v) > 28 || 512+v-value.cr > 42)
                return false;
        }
    }
    return true;
}
static_assert(boundedChroma());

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
constexpr std::string_view plan = "ALGO_HYBRIDRAW_MASTER_HQRAW";
static_assert(teleOutput("8192","6144","jpg_max",plan,"1",true));
static_assert(teleOutput("16384","12288","jpg_max",plan,"0",false));
static_assert(!teleOutput("8192","6144","jpg_max",plan,"0",true));
static_assert(!teleOutput("8192","6144","jpg_max",plan,"",false));
static_assert(!teleOutput("8192","4608","jpg_max",plan,"1",true));
static_assert(!teleOutput("4096","3072","jpg_max",plan,"1",true));
static_assert(!teleOutput("16384","12288","super_raw",plan,"1",true));
static_assert(!teleOutput("8192","6144","jpg_max","ALGO_HR_REAR_50M","1",true));
constexpr bool check200(float day) {
    int last = 0;
    for (int y = 0; y <= 4095; ++y) {
        const int result = tele200Tone(y, 16384, true, day);
        if (result < last || result > 4095 || (day == 1.f && result != y)
                || tele200Tone(y, 0, true, day) != y || tele200Tone(y, 8192, true, day) != y
                || tele200Tone(y, 16384, false, day) != y) return false;
        last = result;
    }
    return true;
}
static_assert(check200(0.f) && check200(.5f) && check200(1.f));
static_assert(tele200Tone(0,16384,true,0.f) == 0);
static_assert(tele200Tone(768,16384,true,0.f) > 768);
static_assert(tele200Tone(2200,16384,true,0.f) < 2200);
constexpr bool teleCurve(bool hdr, float day) {
    int last = 0;
    const float oldGain = baseGain(1.f, hdr);
    const float newGain = baseGain(1.f, hdr, true);
    for (int i = 0; i <= 4095; ++i) {
        int old = maxTone(i, oldGain, hdr, day, 15.38f);
        int cur = maxTone(i, newGain, hdr, day, 15.38f);
        if (cur < last || cur > old || (day == 1.f && old != cur)) return false;
        if (i == 256 && day < 1.f && old <= cur) return false;
        last = cur;
    }
    return true;
}
static_assert(teleCurve(true,0.f) && teleCurve(true,.5f) && teleCurve(true,1.f));
static_assert(teleCurve(false,0.f) && teleCurve(false,.5f) && teleCurve(false,1.f));
constexpr bool autoMaxOk(bool hdr, float day, float lens = 5.f) {
    const float gain = baseGain(1.2f, hdr);
    int prev = 0;
    for (int y = 0; y <= 4095; ++y) {
        const int v = maxTone(y, gain, hdr, day, lens);
        if (v < prev || v > 4095 || (y >= 3400 && v > tone(y, gain, hdr))) return false;
        if (day == 0 && v != tone(y, gain, hdr)) return false;
        prev = v;
    }
    return day == 0 || prev < 4095;
}
static_assert(master_sdr::daylight(200,5000000,1) == 1.f && master_sdr::daylight(200,5000000,0) == 0.f);
static_assert(master_sdr::daylight(800,12000000,1) == 0.f && master_sdr::daylight(0,5000000,1) == 0.f);
static_assert(master_sdr::daylight(806,4997000,1,15.38f) == 1.f);
static_assert(master_sdr::daylight(806,4997000,1,5.f) < .5f);
static_assert(master_sdr::daylight(806,4997000,0,15.38f) == 0.f);
static_assert(master_sdr::daylight(1600,10000000,1,15.38f) == 0.f);
static_assert(maxTone(4095,2.7f,true,1.f) < 1600 && maxTone(4000,2.7f,true,1.f) < maxTone(4095,2.7f,true,1.f));
static_assert(autoMaxOk(true,0.f,15.38f) && autoMaxOk(true,.5f,15.38f) && autoMaxOk(true,1.f,15.38f));
static_assert(autoMaxOk(true,0.f) && autoMaxOk(true,.5f) && autoMaxOk(true,1.f));
static_assert(autoMaxOk(false,0.f) && autoMaxOk(false,.5f) && autoMaxOk(false,1.f));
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
constexpr bool grHighCurve() {
    int last = 0;
    for (int i=0; i<=4095; ++i) {
        int cur = grTone(i,false,true);
        if (cur < last || cur > grTone(i,false) || grTone(i,true,true) != grTone(i,true)) return false;
        last = cur;
    }
    return last > 3000 && last < 3400;
}
static_assert(grHighCurve());
static_assert(grTone(256, false) > 256 && grTone(3000, false) < 3000);
constexpr bool previewOk(bool xpan) {
    constexpr int n = 5;
    float rgb[n*n*n*3]{};
    for (int i = 0; i < n*n*n; ++i)
        for (int c = 0, stride = 1; c < 3; ++c, stride *= n) rgb[3*i+c] = (i/stride)%n;
    lookPreview<n>(rgb, xpan, true);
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
constexpr bool neutralPreviewOk() {
    float r = .65f, g = .63f, b = .61f;
    const float y = .2126f*r + .7152f*g + .0722f*b;
    neutralPreview(r, g, b);
    const float delta = .2126f*r + .7152f*g + .0722f*b - y;
    if (delta < -.00001f || delta > .00001f || r-b > .02001f || !(r > g && g > b)) return false;
    for (float red : {.2f, .5f, .61f, .99f}) {
        r = red;
        g = .60f; b = .61f;
        neutralPreview(r, g, b);
        if (r != red || g != .60f || b != .61f) return false;
    }
    r = .95f; g = .65f; b = .4f;
    neutralPreview(r, g, b);
    return r == .95f && g == .65f && b == .4f;
}
static_assert(neutralPreviewOk());
// A constant cube makes the palette guard independent of the GR and XPAN
// input scale. Only an unadjusted GR image should get the extra correction.
constexpr bool palettePreviewOk(bool xpan, bool neutral) {
    float cube[2*2*2*3]{};
    for (int i = 0; i < 24; i += 3) {
        cube[i] = .70f; cube[i+1] = .65f; cube[i+2] = .60f;
    }
    float r = cube[0], g = cube[1], b = cube[2];
    if (!xpan) balancePreview(r, g, b);
    lookPreview<2>(cube, xpan, neutral);
    for (int i = 0; i < 24; i += 3) {
        if (xpan || !neutral) {
            if (cube[i] != r || cube[i+1] != g || cube[i+2] != b) return false;
        } else if (!(cube[i] < r && cube[i+2] > b && cube[i] > cube[i+1] && cube[i+1] > cube[i+2])) {
            return false;
        }
    }
    return true;
}
static_assert(palettePreviewOk(true, true) && palettePreviewOk(true, false));
static_assert(palettePreviewOk(false, true) && palettePreviewOk(false, false));
static_assert(previewScale(true, 0) == previewScale(true, 2) && previewScale(true, 1) == 0.68f);
static_assert(previewScale(false, 0) < previewScale(false, 1) && previewScale(false, 1) < previewScale(false, 2));
// Check the in-place trilinear pass against the analytic transform on an
// identity cube, including the last red plane and untouched colours.
constexpr bool grWarmCube() {
    constexpr int n = 9;
    float rgb[n*n*n*3]{};
    for (int i = 0; i < n*n*n; ++i)
        for (int c = 0, stride = 1; c < 3; ++c, stride *= n)
            rgb[3*i+c] = float((i/stride)%n)/(n-1);
    gr_tele::prepareLook<n>(rgb, false);
    for (int i = 0; i < n*n*n; ++i) {
        const float r = float(i%n)/(n-1), g = float((i/n)%n)/(n-1), b = float(i/(n*n))/(n-1);
        const auto d = gr_tele::warmInput(r, g, b);
        const float expected[]{r+d.r, g+d.g, b+d.b};
        for (int c = 0; c < 3; ++c) {
            const float v = rgb[3*i+c], e = v-expected[c];
            if (e < -.00001f || e > .00001f || v < 0 || v > 1) return false;
        }
    }
    return true;
}
static_assert(grWarmCube());
static_assert(gr_tele::warmInput(.60f,.32f,.12f).g > .18f);
static_assert(gr_tele::warmInput(.60f,.32f,.12f).b > .22f);
static_assert(gr_tele::warmInput(.65f,.01f,.00f).g == 0);
static_assert(gr_tele::warmInput(.85f,.83f,.12f).g == 0);
static_assert(gr_tele::warmInput(.50f,.46f,.41f).g == 0);
static_assert(gr_tele::warmInput(.20f,.28f,.55f).g == 0);
constexpr bool grPreviewWhite() {
    float cube[24]{};
    for (int i = 0; i < 24; i+=3) {
        cube[i] = .55f; cube[i+1] = .60f; cube[i+2] = .61f;
    }
    gr_tele::prepareLook<2>(cube, false);
    if (cube[0] != .55f) return false;
    gr_tele::prepareLook<2>(cube, true);
    return cube[0] > .55f && cube[0] < .578f && cube[1] == .60f && cube[2] == .61f;
}
static_assert(grPreviewWhite());
static_assert(gr_tele::restoreRed(.61f,.61f,.61f) == .61f);
static_assert(gr_tele::restoreRed(.30f,.61f,.61f) == .30f);
static_assert(gr_tele::restoreRed(.06f,.10f,.11f) == .06f);
constexpr bool grWarmBlock(bool high) {
    uint16_t y[]{406,410,414,418}, uv[]{343,692};
    gr_tele::warmBlock(y, y+2, uv, high);
    if (y[0] <= 406 || y[3] > 1023 || y[3]-y[0] != 12 || y[2]-y[1] != 4
            || uv[0] <= 343 || uv[0] >= 512 || uv[1] >= 692 || uv[1] <= 512) return false;
    uint16_t grey[]{0,1,1022,1023}, neutral[]{512,512};
    gr_tele::warmBlock(grey,grey+2,neutral,high);
    return grey[0] == 0 && grey[3] == 1023 && neutral[0] == 512 && neutral[1] == 512;
}
static_assert(grWarmBlock(true) && grWarmBlock(false));
static_assert(!gr_tele::geometry(0,4096) && !gr_tele::geometry(-1,3072));
static_assert(gr_tele::strideBytes(5888,4416,11776) && gr_tele::strideBytes(4416,5888,8960));
static_assert(gr_tele::strideBytes(6144,8192,12288) && !gr_tele::strideBytes(8192,6144,8192));
static_assert(!gr_tele::geometry(8192,8192) && !gr_tele::strideBytes(4416,5888,9024));
static_assert(gr_tele::frame(37, 4, 3) && !gr_tele::frame(37, 2, 0));
constexpr bool mfnrRange() {
    int last = 0, high = 0;
    for (int v = 0; v <= 1023; ++v) {
        int next = gr_tele::luma(v);
        int hr = gr_tele::luma(v, true);
        int old = (157*v + 18*std::min(v, 1023-v) + 128)/256;
        if (next < last || next > old || (v <= 400 && next != old) || hr < high || hr > old) return false;
        high = hr;
        last = next;
        int cb = gr_tele::cbTone(v);
        if (cb < 0 || cb > 1023) return false;
        for (int u : {0, 100, 450, 512, 1019, 1023}) {
            int cr = gr_tele::crTone(u, v);
            if (cr < 0 || cr > 1023) return false;
        }
    }
    return last == 511 && gr_tele::luma(512) == 329 && high == 496;
}
static_assert(mfnrRange());
static_assert(!gr_tele::frame(37, 4, 0) && !gr_tele::frame(34, 4, 3) && !gr_tele::frame(33, 4, 3));
static_assert(gr_tele::detail(400, 398, 402, 402, 400) == 400);
static_assert(gr_tele::detail(400, 100, 510, 400, 400) > 400);
static_assert(gr_tele::detail(240, 100, 510, 240, 240) < 240);
static_assert(gr_tele::detail(0, 900, 900, 900, 900) == 0);
static_assert(gr_tele::detail(1023, 0, 0, 0, 0) == 1023);
// The two scales use the same full frame. No boost on flat, impulsive or
// saturated samples. Preserve a linear ramp, and keep hard steps halo-free.
static_assert(gr_tele::mfnrDetail(400, 1600, 396, 405, 398, 402) == 400);
static_assert(gr_tele::mfnrDetail(688, 1600, 400, 400, 400, 400) == 688);
static_assert(gr_tele::mfnrDetail(400, 1600, 270, 530, 320, 480) == 400);
static_assert(gr_tele::mfnrDetail(888, 3552, 80, 888, 888, 888) == 888);
static_assert(gr_tele::mfnrDetail(80, 320, 80, 888, 80, 80) == 80);
static_assert(gr_tele::mfnrDetail(460, 1720, 200, 530, 460, 460) > 460);
static_assert(gr_tele::mfnrDetail(280, 1240, 200, 530, 280, 280) < 280);
static_assert(gr_tele::mfnrDetail(1023, 3000, 130, 979, 922, 750) == 1023);
static_assert(gr_tele::mfnrDetail(0, 1000, 130, 979, 922, 750) == 0);
constexpr bool boundedGrDetail() {
    for (int y = 0; y < 1024; ++y) {
        int hi = gr_tele::mfnrDetail(y, 0, 1023, 0, 0, 0);
        int lo = gr_tele::mfnrDetail(y, 4092, 0, 1023, 1023, 1023);
        if (hi > 1023 || hi < 0 || lo > 1023 || lo < 0 ||
            hi > y + 94 || hi < y - 94 || lo > y + 94 || lo < y - 94) return false;
    }
    return true;
}
static_assert(boundedGrDetail());
static_assert(gr_tele::balance(920, 480, 544, true) == 224);
static_assert(gr_tele::balance(500, 496, 528, true) == 128);
static_assert(gr_tele::balance(500, 496, 528, false) == 0);
static_assert(gr_tele::balance(500, 528, 496, true) == 0);
static_assert(gr_tele::balance(500, 496, 560, true) == 0);
static_assert(gr_tele::balance(100, 496, 528, true) == 0);
static_assert(gr_tele::balance(920, 370, 590, true) == 0);
static_assert(gr_tele::warmth(920, 472, 545) == 192);
static_assert(gr_tele::warmth(550, 472, 545) == 0 && gr_tele::warmth(920, 600, 430) == 0);
static_assert(gr_tele::warmth(920, 506, 518) == 96);
static_assert(gr_tele::amberBias(500, 370, 590) == 28);
static_assert(gr_tele::amberBias(900, 512, 512) == 0 && gr_tele::amberBias(100, 370, 590) == 0);
static_assert(gr_tele::amberBias(500, 450, 670) == 0 && gr_tele::amberBias(500, 410, 465) == 0);
static_assert(gr_tele::warmth(920, 512, 512) == 0 && gr_tele::warmth(920, 335, 690) == 0);
} // namespace
