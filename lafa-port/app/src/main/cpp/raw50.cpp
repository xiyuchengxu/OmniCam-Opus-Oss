#include <stdint.h>
#ifndef RAW50_HOST_TEST
#include <jni.h>
#include <memory>
#include <new>
#endif

namespace {
constexpr int w = 8192, h = 6144, block = 16;
constexpr int stripe = block * w, bytes = 2 * stripe;
constexpr int halo = 4;
constexpr int rows = block + 2 * halo;

// Variance of the inter-frame difference in 10-bit DN. At ISO 1171 on
// the main unit the measured slope is about 2.8, at 6400 on tele about 7.
// Cap extrapolation: neither module was calibrated for arbitrary ISO.
inline int noiseSlope64(int iso) {
    return iso <= 54 ? 8 : iso >= 3200 ? 480 : (iso * 15 + 50) / 100;
}

inline int variance(int signal, int slope) {
    return 6 + ((signal > 64 ? signal - 59 : 5) * slope + 32) / 64;
}

// Evaluate motion within one 4x4 Quad Bayer period. In addition to the
// aggregate change, check each 2x2 colour group so opposing hue changes
// cannot cancel. A bright neighbour must not set the dark-site threshold.
int merge(uint16_t *ref, const uint16_t *other, int iso) {
    int accepted = 0;
    const int slope = noiseSlope64(iso);
    for (int y = 0; y < block; y += 4) {
        for (int x = 0; x < w; x += 4) {
            auto *a = ref + y * w + x;
            const auto *b = other + y * w + x;
            int sum = 0, sumVariance = 0;
            bool motion = false;
            for (int j = 0; j < 4; j += 2) {
                for (int i = 0; i < 4; i += 2) {
                    int k = j * w + i;
                    int p = a[k] + a[k+1] + a[k+w] + a[k+w+1];
                    int q = b[k] + b[k+1] + b[k+w] + b[k+w+1];
                    int delta = p - q;
                    int v = 4 * variance((p + q + 4) / 8, slope);
                    motion |= static_cast<int64_t>(delta) * delta > 16 * v;
                    sum += delta;
                    sumVariance += v;
                }
            }
            if (motion || static_cast<int64_t>(sum) * sum > 16 * sumVariance) continue;
            for (int j = 0; j < 4; ++j) {
                for (int i = 0; i < 4; ++i) {
                    int k = j * w + i, p = a[k], q = b[k];
                    if (p >= 1000 || q >= 1000 ||
                            (p - q) * (p - q) > 10 * variance((p + q + 1) / 2, slope)) continue;
                    // Round ties to even to avoid a black-level bias.
                    int mean = (p + q) >> 1;
                    mean += (p + q) & mean & 1;
                    a[k] = static_cast<uint16_t>(mean);
                    accepted += p != mean;
                }
            }
        }
    }
    return accepted;
}

// Lossless fallback for the single-frame path. Same permutation is its inverse.
void reorder(uint16_t *stripeData) {
    for (int y = 0; y < block; y += 4) {
        uint16_t *r = stripeData + y * w;
        for (int j = 0; j < 4; ++j) {
            uint16_t *line = r + w * j;
            for (int x = 0; x < w; x += 4) {
                uint16_t v = line[x+1];
                line[x+1] = line[x+2];
                line[x+2] = v;
            }
        }
        for (int x = 0; x < w; ++x) {
            uint16_t v = r[w+x];
            r[w+x] = r[2*w+x];
            r[2*w+x] = v;
        }
    }
}

// In one dimension the native pattern is AA BB. Convert to AB AB
// without moving edges by a whole photosite. Use the same operation in
// both axes so each green phase follows its own same-colour neighbours.
// The kernel does not depend on whether the first colour is red or blue.
template<int step>
inline uint16_t interpolate(const uint16_t *p, float noise) {
    // At the missing B site, B(+1) and B(-2) bracket the true location.
    int nearValue = p[step], farValue = p[-2*step];
    float base = (2 * nearValue + farValue) * (1.f / 3.f);

    // Apply the same sampling footprint to A: linearly predict A(+1)
    // and A(-2) using A(0,+3) and A(-1,-4), then interpolate back to 0.
    // The residual vanishes on a linear ramp. Transfer only strong
    // local detail and never exceed the observed B range.
    float low = (4 * p[0] + 2 * p[3*step] + 2 * p[-step] + p[-4*step]) * (1.f / 9.f);
    float detail = p[0] - low;
    float power = detail * detail;
    float var = 1.5f + noise * (low > 64 ? low - 59 : 5);
    float ratio = (base - 48.f) / (low > 64 ? low - 48.f : 16.f);
    ratio = ratio < .5f ? .5f : ratio > 2.f ? 2.f : ratio;
    float value = base + detail * ratio * power / (power + var);
    int lo = nearValue < farValue ? nearValue : farValue;
    int hi = nearValue < farValue ? farValue : nearValue;
    return static_cast<uint16_t>((value < lo ? lo : value > hi ? hi : value) + .5f);
}

template<int step>
inline uint16_t aligned(const uint16_t *p, float noise) {
    // Already in the correct phase. Slightly suppress flat-field noise
    // using two neighbours with a zero-centroid kernel; preserve edges.
    float detail = p[0] - (3 * p[step] + p[-3*step]) * .25f;
    float var = 1.5f + noise * (p[0] > 64 ? p[0] - 59 : 5);
    return static_cast<uint16_t>(p[0] + .5f - .25f * detail * var / (var + detail * detail));
}

template<int step>
inline void boundary(const uint16_t *in, uint16_t *out, int offset) {
    // No full interpolation support at the two outermost pixel pairs.
    out[0] = in[0];
    out[step] = offset ? (2 * in[2*step] + in[-step] + 1) / 3 : in[2*step];
    out[2*step] = offset ? in[step] : (2 * in[step] + in[4*step] + 1) / 3;
    out[3*step] = in[3*step];
}

// 'intermediate' carries a four-row halo across calls. Never sample
// already-reconstructed vertical data at the seam between two stripes.
void reconstruct(uint16_t *data, uint16_t *intermediate, int y0, int iso, int height) {
    const float noise = noiseSlope64(iso) * (1.f / 256.f);
    int n = y0 + block == height ? block : block + halo;
    for (int y = 0; y < n; ++y) {
        const uint16_t *in = data + y * w;
        uint16_t *out = intermediate + (y + halo) * w;
        boundary<1>(in, out, 0);
        for (int x = 4; x < w - 4; x += 4) {
            out[x] = aligned<1>(in + x, noise);
            out[x+1] = interpolate<1>(in + x+1, noise);
            out[x+2] = interpolate<-1>(in + x+2, noise);
            out[x+3] = aligned<-1>(in + x+3, noise);
        }
        boundary<1>(in + w-4, out + w-4, 1);
    }
    for (int y = 0; y < block; y += 4) {
        const uint16_t *in = intermediate + (y + halo) * w;
        uint16_t *out = data + y * w;
        if (y0 + y == 0 || y0 + y == height - 4) {
            for (int x = 0; x < w; ++x) boundary<w>(in + x, out + x, y0 + y);
        } else {
            for (int x = 0; x < w; ++x) {
                out[x] = aligned<w>(in + x, noise);
                out[w+x] = interpolate<w>(in + w+x, noise);
                out[2*w+x] = interpolate<-w>(in + 2*w+x, noise);
                out[3*w+x] = aligned<-w>(in + 3*w+x, noise);
            }
        }
    }
    for (int i = 0; i < halo*w; ++i) intermediate[i] = intermediate[block*w + i];
}
} // namespace

#ifndef RAW50_HOST_TEST
extern "C" JNIEXPORT jint JNICALL
Java_local_jiege_hook_master_Gt8Raw50_process(JNIEnv *env, jclass, jbyteArray ref,
                                             jobject second, jint iso) {
    if (!ref || env->GetArrayLength(ref) != w * h * 2) return -1;
    const uint16_t *other = nullptr;
    if (second) {
        if (env->GetDirectBufferCapacity(second) != w * h * 2) return -1;
        other = static_cast<const uint16_t *>(env->GetDirectBufferAddress(second));
        if (!other || (reinterpret_cast<uintptr_t>(other) & 1u)) return -1;
    }
    // Only a successful temporal merge enables the second-pass remosaic.
    const bool enhance = !other && iso > 0;
    const int extra = enhance ? halo * w : 0;
    std::unique_ptr<uint16_t[]> temp(new (std::nothrow) uint16_t[stripe + extra]);
    std::unique_ptr<uint16_t[]> work(enhance ? new (std::nothrow) uint16_t[rows * w] : nullptr);
    if (!temp || (enhance && !work)) return -1;
    int count = 0;
    for (int i = 0; i < w * h; i += stripe) {
        auto *p = reinterpret_cast<jbyte *>(temp.get());
        int extraBytes = i + stripe == w * h ? 0 : extra * 2;
        env->GetByteArrayRegion(ref, i * 2, bytes + extraBytes, p);
        if (env->ExceptionCheck()) return -1;
        if (other) count += merge(temp.get(), other + i, iso);
        else if (enhance) reconstruct(temp.get(), work.get(), i / w, iso, h);
        else reorder(temp.get());
        env->SetByteArrayRegion(ref, i * 2, bytes, p);
        if (env->ExceptionCheck()) return -1;
    }
    return count;
}
#endif
