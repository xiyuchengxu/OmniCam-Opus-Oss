// C++17, host or NDK. Synthetic sensor data only, no camera permissions.
#include "../../../app/src/main/cpp/gr_texture_core.h"
#include "../../../app/src/main/cpp/gr_tele.h"

#include <array>
#include <cassert>
#include <cstdio>
#include <limits>
#include <vector>

namespace {
using namespace gr_texture;
using Pixels = std::vector<uint8_t>;
using Luma = std::vector<uint16_t>;

static_assert(shared(0, 32, 16) == 0 && shared(32, 0, 16) == 0);
static_assert(shared(15, -15, 16) == 0 && shared(-32, 20, 16) == 0);
static_assert(shared(36, 36, 16) == 36 && shared(-36, -36, 16) == -36);
static_assert(shared(4, 4, 16) < 4 && shared(25, 25, 16) == 25);

void toneTest(bool high) {
    constexpr int w = 32, h = 32, pitch = w + 4;
    Luma y(pitch*h, 0xffff), uv(pitch*h/2, 0xffff);
    for (int i = 0; i < w*h; ++i) y[i/w*pitch+i%w] = i;
    for (int i = 0; i < w*h/2; ++i) uv[i/w*pitch+i%w] = (i*2) % 1024;
    uv[0] = uv[1] = 512;
    const auto before = y;
    uv[pitch+2] = 4096;
    assert(!gr_tele::prepare(y.data(),uv.data(),w,h,pitch,pitch,high) && y == before);
    uv[pitch+2] = 0;
    assert(gr_tele::prepare(y.data(),uv.data(),w,h,pitch,pitch,high));
    if (high) assert(uv[0] == 512 && uv[1] == 512);
    for (int i = 0; i < pitch*h; ++i) {
        if (i%pitch >= w) {
            assert(y[i] == 0xffff && (i >= pitch*h/2 || uv[i] == 0xffff));
        } else {
            assert(y[i] == gr_tele::luma(before[i],high));
            if (i < pitch*h/2) assert(uv[i] <= 1023);
        }
    }
}

void bandsTest() {
    // Both signs of the fractional offset must sample the same centre.
    std::vector<uint8_t> data(4 * W, 0);
    data[W + 1] = 10;
    data[W + 2] = 30;
    data[2 * W + 1] = 50;
    data[2 * W + 2] = 70;
    Sampler sampler;
    sampler.set(data.data(), {0, 1.f, 8, 4});
    assert(sampler.sample(W + 1) == 30 * 256);
    sampler.set(data.data(), {-W, 1.f, -8, 4});
    assert(sampler.sample(2 * W + 2) == 30 * 256);
    sampler.set(data.data(), {0, 1.f, 8, -8});
    assert(sampler.sample(2 * W + 1) == 40 * 256);
    assert(fraction(.81f, .90f, .87f) == 4 && fraction(.87f, .90f, .81f) == -4);
    assert(!fraction(.9f, .9f, .9f));
    std::vector<Cell> grid(15 * W, Cell{3000, 3000});
    auto *p = grid.data() + 7 * W + 16;
    // Strong repeatable structure can only change Y by the bounded gain.
    assert((Energy{180000, 1000, 1600}.gain() == 34));
    assert((Energy{180000, 1000, 0}.gain() == 10));
    assert((Energy{-20000, 8000, 800}.gain() == 10));
    Window window;
    for (int y = 0; y < Window::size * 3; ++y)
        window.push(100, y, {y, y + 1, 1});
    assert(window.sum[100].contrast == 9 && window.sum[100].common == 198);
    Energy energy;
    assert(detail(p, 64, energy) == 0);
    p[0] = {3050, 3000};
    assert(detail(p, 64, energy) == 0);
    p[0] = {3048, 2952};
    assert(detail(p, 64, energy) == 0);
    p[0] = {4000, 4000};
    assert(detail(p, 64, energy) == 0);
    for (int j = -3; j <= 3; ++j)
        for (int i = -3; i <= 3; ++i)
            p[j * W + i] = {3050, 3050};
    assert(detail(p, 64, energy) > 0 && detail(p, 0, energy) == 0);
    for (int j = -3; j <= 3; ++j)
        for (int i = -3; i <= 3; ++i)
            p[j * W + i] = {2950, 2950};
    assert(detail(p, 64, energy) < 0);
}

int scene(int x, int y) {
    // Uneven cell widths avoid a periodic ambiguity in the translation search.
    return 84 + (((x / 43 + y / 59) & 1) ? 35 : -35) + (((x / 113 + y / 79) & 1) ? 8 : -8);
}

int texture(int x) {
    return (x / 3) & 1 ? 3 : -3;
}

void test(Layout geometry) {
    const bool rotated = geometry.rotation % 180 != 0;
    const int width = rotated ? H * 2 : W * 2, height = rotated ? W * 2 : H * 2;
    const int stride = width + 16;
    std::array<Pixels, frameCount> raw;
    const uint8_t *planes[frameCount];
    Match hits[frameCount]{};
    for (int i = 0; i < frameCount; ++i) {
        raw[i].resize(W * H);
        for (int y = 0; y < H; ++y)
            for (int x = 0; x < W; ++x) {
                int u = x - (i == 0 ? 11 : i - 3), v = y - (i % 3 - 1);
                raw[i][y * W + x] = scene(u, v) + texture(u);
            }
        planes[i] = raw[i].data();
    }
    Luma base(height * stride, 0xbeef);
    for (int j = 0; j < height; ++j)
        for (int i = 0; i < width; ++i) {
            int x = rotated ? j : i, y = rotated ? i : j;
            if (geometry.rotation >= 180) x = 2 * W - 1 - x;
            if (geometry.rotation == 90 || geometry.rotation == 180) y = 2 * H - 1 - y;
            x = int(W * .5f + (x + .5f - W) / (2 * geometry.zoom));
            y = int(H * .5f + (y + .5f - H) / (2 * geometry.zoom));
            base[stride * j + i] = 5 * scene(x, y);
        }
    auto out = base;
    assert(render(planes, geometry, out.data(), width, height, stride, hits));
    assert(hits[0].shift == 11 - W);
    double net = 0;
    int changed = 0;
    for (int y = 0; y < height; ++y)
        for (int x = 0; x < stride; ++x) {
            int p = y * stride + x;
            int d = out[p] - base[p];
            if (x >= width) {
                assert(!d);
                continue;
            }
            assert(d >= -30 && d <= 24 && out[p] <= 1023);
            changed += d != 0;
            int u = rotated ? y : x;
            if (geometry.rotation >= 180) u = 2 * W - 1 - u;
            net += d * texture(int(W * .5f + (u + .5f - W) / (2 * geometry.zoom)));
        }
    assert(changed > width * height / 4 && net > 0);
    std::printf("rotation %d zoom %.3f: correct texture sign, %.1f%% pixels changed\n", geometry.rotation,
                geometry.zoom, 100.0 * changed / (width * height));
    out = base;
    planes[3] = nullptr;
    assert(!render(planes, geometry, out.data(), width, height, stride, hits) && out == base);
    std::fill(raw[3].begin(), raw[3].end(), 75);
    planes[3] = raw[3].data();
    assert(!render(planes, geometry, out.data(), width, height, stride, hits) && out == base);
    assert(!render(planes, geometry, out.data(), width, height, width - 1, hits) && out == base);
    std::fill(out.begin(), out.end(), 512);
    assert(!render(planes, geometry, out.data(), width, height, stride, hits));
    assert(std::all_of(out.begin(), out.end(), [](int v) { return v == 512; }));
}
} // namespace

int main() {
    toneTest(false);
    toneTest(true);
    bandsTest();
    assert(!(Layout{0, std::numeric_limits<float>::quiet_NaN()}.valid(4096, 3072)));
    assert(!(Layout{90, 1.f}.valid(4096, 3072)));
    assert(!(Layout{45, 1.1f}.valid(3072, 4096)));
    assert(!(Layout{0, 2.f}.valid(4096, 3072)));
    test({0, 1.f});
    test({90, 1.111111f});
    test({180, 1.86f});
    test({270, 1.851852f});
    std::puts("GR texture tests passed");
}
