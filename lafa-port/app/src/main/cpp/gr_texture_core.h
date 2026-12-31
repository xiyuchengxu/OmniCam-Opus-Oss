// Image matching and signed, low-amplitude texture for the RMX5200 tele sensor.
// One guide sample corresponds to one 2x2 RAW10 colour cell. All coordinates
// below are in sensor orientation until the final bilinear sampling.
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <memory>
#include <new>

namespace gr_texture {
constexpr int W = 2048, H = 1536;
// Two groups of three exposures. The translation bound includes large
// handheld offsets at high zoom, but the acceptance score stays at 0.70.
constexpr int frameCount = 6, reach = 14;
constexpr int patchRadius = 4, patchSize = 2 * patchRadius + 1, area = patchSize * patchSize;
constexpr float minScore = .70f;
struct Layout {
    int rotation;
    float zoom;
    bool valid(int w, int h) const {
        return (rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270) && zoom >= 1.f &&
               zoom <= 1.86f &&
               ((rotation % 180 == 0) ? (w == 4096 && h == 3072) : (w == 3072 && h == 4096));
    }
    // Closest full-size output pixel to an unrotated sensor cell.
    int address(int x, int y, int pitch) const {
        int i = int((x + .5f - W / 2) * 2 * zoom + W);
        int j = int((y + .5f - H / 2) * 2 * zoom + H);
        switch (rotation) {
        case 90:
            return pitch * i + (2 * H - 1 - j);
        case 180:
            return pitch * (2 * H - 1 - j) + (2 * W - 1 - i);
        case 270:
            return pitch * (2 * W - 1 - i) + j;
        default:
            return pitch * j + i;
        }
    }
};

struct Pair {
    int offset, step, difference;
};
struct Match {
    int shift = 0;
    float score = 0;
    // Bilinear weights in 1/16 cell units from the integer peak.
    int fx = 0, fy = 0;
};

inline int fraction(float left, float center, float right) {
    const float curvature = 2 * center - left - right;
    if (curvature <= .0001f) return 0;
    return std::clamp(int(std::round(8 * (right - left) / curvature)), -8, 8);
}
inline Match match(const uint8_t *raw, const Pair *points, int count) {
    // Use signed, clipped gradients rather than brightness. RAW exposure
    // and the GR palette differ too much to compare absolute values.
    if (count < 64) return {};
    float norm = 0;
    for (int i = 0; i < count; ++i)
        norm += points[i].difference * points[i].difference;
    Match best;
    float scores[reach * 2 + 1][reach * 2 + 1]{};
    int bx = 0, by = 0;
    // Search is bounded by the inset used when collecting the gradients.
    auto search = [&](int radius, int inner) {
        for (int dy = -radius; dy <= radius; ++dy)
            for (int dx = -radius; dx <= radius; ++dx) {
                if (std::max(std::abs(dx), std::abs(dy)) <= inner) continue;
                const int shift = dy * W + dx;
                int dot = 0, energy = 0;
                for (int i = 0; i < count; ++i) {
                    const auto &pt = points[i];
                    const auto *p = raw + (pt.offset + shift);
                    const int d = std::clamp(int(p[pt.step]) - p[-pt.step], -26, 26);
                    dot += d * pt.difference;
                    energy += d * d;
                }
                const float s = dot / std::sqrt(norm * energy + 1.f);
                // Prefer a smaller row offset when several translations score equally.
                scores[dy + reach][dx + reach] = s;
                if (s > best.score || (s == best.score && std::abs(shift) < std::abs(best.shift))) {
                    best = {shift, s};
                    bx = dx + reach;
                    by = dy + reach;
                }
            }
    };
    search(5, -1);
    if (best.score < minScore || std::abs(bx - reach) >= 5 || std::abs(by - reach) >= 5) search(reach, 5);
    if (bx > 0 && bx < 2 * reach) best.fx = fraction(scores[by][bx - 1], best.score, scores[by][bx + 1]);
    if (by > 0 && by < 2 * reach) best.fy = fraction(scores[by - 1][bx], best.score, scores[by + 1][bx]);
    return best;
}

struct Sampler {
    const uint8_t *plane;
    int fx, fy;
    void set(const uint8_t *frame, Match m) {
        plane = frame;
        offset = m.shift - (m.fx < 0) - W * (m.fy < 0);
        fx = m.fx < 0 ? m.fx + 16 : m.fx;
        fy = m.fy < 0 ? m.fy + 16 : m.fy;
    }
    // Preserve fractional intensity through both the subpixel shift and burst average.
    int sample(int pos) const {
        const uint8_t *p = plane + (pos + offset);
        const int a = p[0] * (16 - fx) + p[1] * fx;
        const int b = p[W] * (16 - fx) + p[W + 1] * fx;
        return a * (16 - fy) + b * fy;
    }

  private:
    int offset;
};

// Each field stores an independent three-frame average in Q5 sensor units.
// The active area has a six cell guard for matching and for interpolation.
struct Cell {
    int16_t a, b;
};
inline Cell merge(const Sampler (&samplers)[frameCount], int p, int8_t &valid) {
    int u = 0, v = 0, lo = 255 * 256, hi = 0;
    for (int i = 0; i < frameCount; ++i) {
        const int s = samplers[i].sample(p);
        lo = std::min(lo, s);
        hi = std::max(hi, s);
        (i < 3 ? u : v) += s;
    }
    valid = (lo < 21 * 256 || hi > 242 * 256) ? 0 : std::clamp((15 * 256 - hi + lo) / 32, 0, 64);
    return {int16_t((u + 12) / 24), int16_t((v + 12) / 24)};
}

// Reject a sign change, and taper the signal when it is mostly present in
// one half of the burst. Larger scale bands have a lower noise floor.
constexpr int shared(int u, int v, int floor) {
    if (u * v <= 0) return 0;
    const int a = u < 0 ? -u : u, b = v < 0 ? -v : v;
    const int small = std::min(a, b), delta = std::max(a, b) - small;
    const int weight = std::min({32, small * 32 / floor, std::max(0, 64 - delta)});
    const int value = (small + std::min(small, delta) / 2) * weight / 32;
    return u < 0 ? -value : value;
}

struct Bands {
    int fine, medium, broad, span;
};
template <int16_t Cell::*channel> inline Bands bands(const Cell *p) {
    const int q = (*p).*channel;
    auto ring = [&](int step, int diagonal) {
        const int t = step * W, d = diagonal * W;
        return (p[step].*channel + p[-step].*channel + p[t].*channel + p[-t].*channel +
                p[d + diagonal].*channel + p[d - diagonal].*channel + p[-d + diagonal].*channel +
                p[-d - diagonal].*channel + 4) /
               8;
    };
    const int near = ring(1, 1), mid = ring(3, 2), far = ring(6, 4);
    const int center = (q + near + 1) / 2;
    const int smooth = (center + mid + 1) / 2;
    return {q - near, center - mid, smooth - far,
            std::max({std::abs(q - mid), std::abs(q - far), std::abs(q - near)})};
}

// Estimate texture energy from the cross-product of two independent burst
// averages. The difference measures local noise, including ISO changes.
// The rolling 9x9 window needs only a few rows of scratch space.
struct Energy {
    int common = 0, noise = 0, contrast = 0;
    Energy &operator+=(Energy other) {
        common += other.common;
        noise += other.noise;
        contrast += other.contrast;
        return *this;
    }
    Energy &operator-=(Energy other) {
        common -= other.common;
        noise -= other.noise;
        contrast -= other.contrast;
        return *this;
    }
    int gain() const {
        constexpr int floor = area * 96;
        // Where the denoised photograph is smooth, keep a small signal
        // for very fine texture without amplifying fixed sensor patterns.
        const int cap = std::clamp(7 + contrast * 4 / area, 10, 34);
        return std::min(cap, 10 + std::clamp((common * 78 - noise * 8) / (noise + floor), 0, 24));
    }
};
struct Window {
    static constexpr int radius = patchRadius, size = patchSize;
    Energy memory[size][W]{}, sum[W]{};
    void push(int x, int y, Energy e) {
        Energy &old = memory[y % size][x];
        sum[x] -= old;
        sum[x] += e;
        old = e;
    }
};

inline int detail(const Cell *p, int validity, Energy &energy) {
    energy = {};
    if (validity <= 0) return 0;
    const Bands a = bands<&Cell::a>(p), b = bands<&Cell::b>(p);
    const int u = std::clamp(a.medium + a.fine / 2, -96, 96);
    const int v = std::clamp(b.medium + b.fine / 2, -96, 96);
    energy = {u * v, (u - v) * (u - v)};
    // Keep high contrast lettering on the vendor image. The wider band is
    // only for faint texture and must not form a light rim around objects.
    const int span = std::max(a.span, b.span);
    const int gate = std::min(validity, std::clamp((384 - span) / 3, 0, 64));
    if (!gate) return 0;
    const int fine = shared(a.fine, b.fine, 24);
    const int medium = shared(a.medium, b.medium, 16);
    const int broad = shared(a.broad, b.broad, 12);
    // Roll off extreme contributions before the reliability gain. This caps
    // the eventual luma correction to [-30,24] out of 1023.
    const int value = (fine * 26 + medium * 17 + broad * 7) / 32;
    const int soft = std::clamp(value, -24, 24);
    return std::clamp(soft + (value - soft) / 3, -58, 46) * gate / 64;
}

struct Coordinate {
    int offset, fraction;
};
inline Coordinate locate(int x, int length, int step, bool reverse, float zoom) {
    float f = ((reverse ? length - 1 - x : x) + .5f - .5f * length) / (2 * zoom) + .25f * length - .5f;
    int i = std::clamp(int(f), 0, length / 2 - 2);
    return {i * step, std::clamp(int((f - i) * 256), 0, 256)};
}

inline bool render(const uint8_t *const (&frames)[frameCount], Layout layout, uint16_t *y, int width,
                   int height, int pitch, Match (&hits)[frameCount]) {
    for (const auto *f : frames)
        if (!f) return false;
    if (!y || !layout.valid(width, height) || pitch < width || pitch > 8192) return false;
    constexpr int maxPoints = 4096;
    std::unique_ptr<Pair[]> points(new (std::nothrow) Pair[maxPoints]);
    if (!points) return false;
    constexpr int radius = 6, rows = radius * 2 + 1;
    constexpr int inset = reach + radius + 2;
    const int left = int((W - W / layout.zoom) * .5f) + inset,
              top = int((H - H / layout.zoom) * .5f) + inset;
    const int step = std::max(8, int(17 / layout.zoom));
    int count = 0;
    for (int j = top; j < H - top && count < maxPoints; j += step) {
        for (int i = left; i < W - left && count < maxPoints; i += step) {
            auto px = [&](int x, int row) { return int(y[layout.address(x, row, pitch)]); };
            const int dx = px(i + 3, j) - px(i - 3, j), dy = px(i, j + 3) - px(i, j - 3);
            const bool horizontal = std::abs(dx) > std::abs(dy);
            const int d = horizontal ? dx : dy;
            if (std::abs(d) >= 65)
                points[count++] = {j * W + i, horizontal ? 3 : 3 * W, std::clamp(d, -250, 250)};
        }
    }
    Sampler samplers[frameCount];
    for (int k = 0; k < frameCount; ++k) {
        hits[k] = match(frames[k], points.get(), count);
        if (!(hits[k].score >= minScore)) return false;
        samplers[k].set(frames[k], hits[k]);
    }
    std::unique_ptr<int8_t[]> high(new (std::nothrow) int8_t[W * H]());
    // The two three-frame means are needed only within six rows of the
    // current position. Mirror each row in the ring to keep all three
    // spatial kernels contiguous without retaining a full intermediate frame.
    std::unique_ptr<Cell[]> ring(new (std::nothrow) Cell[2 * rows * W]);
    std::unique_ptr<Window> window(new (std::nothrow) Window);
    std::unique_ptr<Coordinate[]> cols(new (std::nothrow) Coordinate[width]);
    if (!high || !cols || !ring || !window) return false;
    for (int tail = top - radius; tail < H - top + radius; ++tail) {
        Cell *line = ring.get() + (tail % rows) * W;
        for (int i = left - radius; i < W - left + radius; ++i) {
            const int index = tail * W + i;
            int8_t valid;
            line[i] = merge(samplers, index, valid);
            if (i >= left && i < W - left && tail >= top && tail < H - top) high[index] = valid;
        }
        std::copy(line + left - radius, line + W - left + radius, line + rows * W + left - radius);
        const int j = tail - radius;
        if (j < top) continue;
        const Cell *mean = ring.get() + (((tail + 1) % rows) + radius) * W;
        Energy box;
        for (int i = left; i < W - left; ++i) {
            const int p = j * W + i;
            Energy e;
            high[p] = int8_t(detail(mean + i, high[p], e));
            const uint16_t *sample = y + layout.address(i, j, pitch);
            const int h = sample[-5] + sample[5] + sample[-5 * pitch] + sample[5 * pitch];
            e.contrast = std::min(30, std::abs(4 * sample[0] - h) / 4);
            window->push(i, j, e);
            box += window->sum[i];
            if (i >= left + Window::size) box -= window->sum[i - Window::size];
            if (i >= left + Window::size - 1 && j >= top + Window::size - 1) {
                auto &value = high[p - Window::radius * (W + 1)];
                value = int8_t(value * box.gain() / 64);
            }
        }
    }
    // Exclude partial support at the outside of the crop.
    for (int j = top; j < H - top; ++j) {
        int8_t *row = high.get() + j * W;
        if (j < top + Window::radius || j >= H - top - Window::radius)
            std::fill(row + left, row + W - left, 0);
        else {
            std::fill(row + left, row + left + Window::radius, 0);
            std::fill(row + W - left - Window::radius, row + W - left, 0);
        }
    }
    const bool portrait = layout.rotation % 180 != 0;
    const int sx = portrait ? W : 1, sy = portrait ? 1 : W;
    for (int i = 0; i < width; ++i)
        cols[i] = locate(i, width, sx, layout.rotation == 90 || layout.rotation == 180, layout.zoom);
    for (int j = 0; j < height; ++j) {
        auto row = locate(j, height, sy, layout.rotation >= 180, layout.zoom);
        auto *out = y + j * pitch;
        for (int i = 0; i < width; ++i) {
            int lum = out[i];
            if (lum <= 96 || lum >= 992) continue;
            const int8_t *p = high.get() + (row.offset + cols[i].offset);
            int f = cols[i].fraction;
            int t = (256 - f) * p[0] + f * p[sx], u = (256 - f) * p[sy] + f * p[sy + sx];
            int d = ((256 - row.fraction) * t + row.fraction * u + 32768) >> 16;
            int gain = std::min({128, lum - 96, (992 - lum) * 2});
            out[i] = lum + d * gain / 128;
        }
    }
    return true;
}
} // namespace gr_texture
