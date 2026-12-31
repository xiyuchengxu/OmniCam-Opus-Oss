// Same-shot luminance guide for RMX5200 GR tele, 4096x3072 RAW10 only.
#include "gr_texture.h"
#include "gr_texture_core.h"

#include <algorithm>
#include <android/log.h>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <jni.h>
#include <memory>
#include <mutex>
#include <new>
#include <utility>
#include <atomic>

namespace {
using gr_texture::W;
using gr_texture::H;
using gr_texture::frameCount;
using Clock = std::chrono::steady_clock;
using Plane = std::unique_ptr<uint8_t[]>;
struct Guide {
    int64_t id = 0, last = 0;
    int count = 0;
    Clock::time_point start;
    std::array<Plane,frameCount> plane;
};
std::mutex guard;
Guide pending;
constexpr auto expiry = std::chrono::seconds(3);
}
extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_gr_GrDetail_nativeObserve(JNIEnv *env, jclass, jlong id, jlong ts, jobject plane, jint pitch) {
    if (id <= 0 || ts < id || ts-id > 600000000LL || !plane || pitch < 5120 || pitch > 8192 ||
        env->GetDirectBufferCapacity(plane) < 3071*pitch+5120) return;
    const auto *pixels = static_cast<const uint8_t *>(env->GetDirectBufferAddress(plane));
    if (!pixels) return;
    std::lock_guard<std::mutex> lock(guard);
    const auto now = Clock::now();
    if (ts == id && pending.id != id) {
        pending = {};
        pending.id = id;
        pending.start = now;
    }
    if (pending.id != id || pending.count >= frameCount || ts <= pending.last || now - pending.start > expiry) return;
    Plane data(new(std::nothrow) uint8_t[W*H]);
    if (!data) return;
    // Collapse each 2x2 colour cell to one unweighted intensity. No Bayer phase
    // assumption. Skip the fifth packed byte and average the upper 8 bits.
    for (int y=0; y<H; ++y) {
        const uint8_t *a = pixels + 2*y*pitch, *b = a + pitch;
        auto *row = data.get() + y*W;
        for (int x=0; x<W; x+=2,a+=5,b+=5) {
            int lo = a[0]+a[1]+b[0]+b[1];
            int hi = a[2]+a[3]+b[2]+b[3];
            row[x] = (lo + 2)/4;
            row[x+1] = (hi + 2)/4;
        }
    }
    pending.last = ts;
    pending.plane[pending.count++] = std::move(data);
}

// Clean up a cancelled request even when its final tone pass never runs.
extern "C" JNIEXPORT void JNICALL
Java_local_jiege_hook_gr_GrDetail_expire(JNIEnv *, jclass, jlong id) {
    std::lock_guard<std::mutex> lock(guard);
    if (pending.id == id) pending = {};
}

namespace gr_texture {
static thread_local Request current;
Scope::Scope(int64_t identity, int rotation, float zoom) : previous(current) {
    current = {identity,rotation,zoom};
}
Scope::~Scope() { current = previous; }

void apply(uint16_t *y, int width, int height, int pitch) {
    if (current.id <= 0) return;
    const auto begin = Clock::now();
    Guide g;
    {
        std::lock_guard<std::mutex> lock(guard);
        if (pending.id != current.id || pending.count != frameCount) return;
        g = std::move(pending);
        pending = {};
    }
    if (Clock::now() - g.start > expiry) return;
    Match hits[frameCount]{};
    const uint8_t *frames[frameCount];
    for (int k = 0; k < frameCount; ++k) frames[k] = g.plane[k].get();
    const bool ok = render(frames, {current.rotation, current.zoom}, y, width, height, pitch, hits);
    static std::atomic<unsigned> logged{0};
    if (logged.fetch_add(1, std::memory_order_relaxed) < 6) {
        const auto ms = std::chrono::duration_cast<std::chrono::milliseconds>(Clock::now()-begin).count();
        float weakest = 1.f;
        for (const auto &hit : hits) {
            if (hit.score == 0) break;
            weakest = std::min(weakest, hit.score);
        }
        if (!ok && weakest >= minScore) weakest = 0;
        __android_log_print(ANDROID_LOG_INFO, "GR26", "guide=%d zoom=%.3f minMatch=%.3f time=%lldms",
                            int(ok), current.zoom, weakest, static_cast<long long>(ms));
    }
}
} // namespace gr_texture
