#pragma once

#include <string_view>

// RMX5200 / 7.006.424. All inputs and outputs use the 12-bit IPE gamma range.
namespace master_sdr {

// Before refineProcessExit generates the gain map the JPEG/R bit can still
// be zero. Leave the intermediate mask intact only for opted-in JPEG/R.
constexpr bool suppressMask(bool gainMapRequested, int valid, int jpegR) {
    return !gainMapRequested && valid == 1 && jpegR == 0;
}

// Missing OfflineGammaOutput: interpolate the camera's measured SDR response.
// Preserve every point near black and sample every eighth point past index 16.
constexpr int fallback(int i) {
    constexpr int toe[] = {0, 64, 128, 192, 256, 300, 344, 388, 432, 468, 504, 541, 577, 609, 641, 673};
    constexpr int body[] = {
        705, 929, 1129, 1305, 1469, 1622, 1766, 1902, 2030, 2154, 2274, 2390, 2502, 2607,
        2715, 2815, 2915, 3011, 3103, 3195, 3287, 3375, 3463, 3547, 3632, 3712, 3792,
        3872, 3952, 4028, 4095
    };
    if (i <= 0) return 0;
    if (i >= 256) return 4095;
    if (i < 16) return toe[i];
    const int index = (i - 16) / 8;
    return body[index] + ((body[index + 1] - body[index]) * (i % 8) + 4) / 8;
}

// Only compensate part of the ISP's dynamic range compression. Both the
// full-resolution and binned path can occur indoors, so avoid a hard ISO switch.
constexpr float lift(float drc) {
    if (!(drc > 1.0f && drc <= 32.0f)) return 1.22f;
    return drc >= 1.9f ? 1.85f : 1.22f + 0.70f * (drc - 1.0f);
}

// Check the job, not the current UI mode. Portrait shots also carry
// landscape crop dimensions at this point in the pipeline.
constexpr bool teleOutput(std::string_view width, std::string_view height,
                          std::string_view raw, std::string_view plan, std::string_view hdrFlag, bool hdr) {
    return ((width == "8192" && height == "6144") || (width == "16384" && height == "12288"))
            && raw == "jpg_max" && plan == "ALGO_HYBRIDRAW_MASTER_HQRAW"
            && hdrFlag == (hdr ? "1" : "0");
}

// 7.006.424 JPEG/R applies a second, high-contrast rendering pass. Start
// above the SDR toe and ease the lift through midtones before this pass.
constexpr float baseGain(float drc, bool hdr, bool fullTele = false) {
    // Both tele sizes use the same 50 MP base before upscale. The two
    // renders need separate midtone gains. maxTone retains the daylight roll-off.
    if (!hdr) return fullTele ? .72f * lift(drc) : lift(drc);
    return fullTele ? 2.20f : 2.70f;
}

constexpr int tone(float y, float gain, bool hdr = false) {
    if (!(y > 0.0f)) return 0;
    if (y >= 4095.0f) return 4095;
    const float x = y / 4095.0f;
    if (hdr) gain /= 1.0f + 1.65f * x + 18.25f * x * x;
    return static_cast<int>(0.5f + 4095.0f * x * gain / (1.0f + (gain - 1.0f) * x));
}

// Weight the extra highlight headroom by automatic exposure (ISO times ms).
// Do not change the earlier low-light tuning or an explicit manual exposure.
constexpr bool teleLens(float focalMm) {
    return focalMm > 15.2f && focalMm < 15.6f;
}

constexpr float daylight(int iso, long long exposureNs, int aeMode, float focalMm = 0.f) {
    if (iso <= 0 || exposureNs <= 0 || aeMode != 1) return 0.f;
    // The 15.38 mm f/2.6 unit reports a higher sensitivity in daylight
    // than the 5 mm f/1.8 camera. Fade back to stock night tuning sooner
    // than a blanket multiplier on the entire exposure range would.
    const bool tele = teleLens(focalMm);
    const float exposure = iso * (exposureNs * 1e-6f);
    const float start = tele ? 4800.f : 1600.f;
    const float end = tele ? 12000.f : 6000.f;
    return exposure <= start ? 1.f : exposure >= end ? 0.f : (end-exposure)/(end-start);
}

constexpr int maxTone(float y, float gain, bool hdr, float day, float focalMm = 0.f) {
    if (day <= 0.f) return tone(y, gain, hdr);
    if (hdr) {
        // JPEG/R expands contrast after the IPE pass. Preserve the toe and
        // roll off continuously instead of accelerating into the last knot.
        const float x = y / 4095.f;
        // The tele JPEG/R path brightens diffuse whites more than the main camera.
        const float bounded = teleLens(focalMm) ? 4095.f * 1.75f * x / (1.f + 4.38f*x)
                                                : 4095.f * 2.30f * x / (1.f + 5.2f*x);
        return static_cast<int>(0.5f + (1.f-day)*tone(y, gain, true) + day*bounded);
    }
    const int value = tone(y, gain + day * (0.97f-gain));
    return static_cast<int>(0.5f + value / (1.f + day * .06f * (value / 4095.f)));
}

// On the 16K JPEG/R branch the second rendering darkens midtones on
// shaded surfaces. Ease the contrast before the gain map is calculated.
// The 50 MP job shares the same sensor frames but not this output transform.
constexpr int tele200Tone(int value, int width, bool hdr, float day) {
    if (width != 16384 || !hdr || day >= 1.f) return value;
    const float x = value / (4095.f * .293f);
    const float cube = x * x * x;
    const float adjust = .26f * (1.f - day) * (1.f - cube) / (1.f + cube);
    return static_cast<int>(.5f + value * (1.f + adjust));
}

// GR on the physical tele camera gets linear knots even with HybridRaw enabled.
// NIGHT already compresses bright objects during its bracket merge. The
// unbracketed MASTER_MODE needs a stronger shoulder before the GR color pass.
constexpr float grLift(bool night) { return night ? 3.0f : 1.55f; }
constexpr int grTone(float y, bool night, bool high = false) {
    const float x = y / 4095.0f;
    const int value = tone(y, grLift(night) / (night ? 1.f : 1.f + 1.65f*x + 5.f*x*x));
    // Reserve headroom before the GR look and the gain-map pass.
    return high && !night ? (value * 94 + 50) / 100 : value;
}

// The tele preview stream has already been tone mapped. Resample the GR
// look on a smaller input range, before its highlight clipping. Each pass
// interpolates one cube axis from high to low so its sources are still intact.
// XPAN needs a neutral exposure correction in addition to the display
// brightness cap. Only GR tele compensates for the sensor's warm bias.
constexpr float previewScale(bool xpan, int channel) {
    return xpan ? 0.68f : channel == 0 ? 0.524f : channel == 1 ? 0.531f : 0.539f;
}

// Correct excess amber on the GR viewfinder cube, leaving cool greys and
// pure reds alone. Green lies between red and blue for the target hues.
constexpr void balancePreview(float &r, float &g, float &b) {
    if (!(r > g && g > b)) return;
    const float rg = r-g, gb = g-b;
    const float warm = rg < gb ? rg : gb;
    // A small red/blue separation on warm white needs a stronger correction
    // than coloured midtones. Keep the adjustment continuous at both ends.
    const float span = r-b;
    const float neutral = span < 0.16f ? 1.0f - span/0.16f : 0.0f;
    const float shift = (0.40f + 0.26f*neutral)*warm;
    r -= shift;
    g += 0.22f*shift;
    b += 0.55f*shift;
}

// Match GR tele's additional near-grey correction in the preview LUT.
// Preserve luminance, ramp in at hue boundaries, and avoid cooler surfaces.
constexpr void neutralPreview(float &r, float &g, float &b) {
    if (!(r > g && g > b && g > 0.20f && r-b < 0.19f)) return;
    const float warm = r-g < g-b ? r-g : g-b;
    const float hue = warm < 0.008f ? warm/0.008f : 1.0f;
    const float light = g < 0.45f ? (g-0.20f)*4.0f : 1.0f;
    const float neutral = r-b > 0.09f ? (0.19f-(r-b))*10.0f : 1.0f;
    const float amount = 0.5f * hue * light * neutral;
    const float y = 0.2126f*r + 0.7152f*g + 0.0722f*b;
    r += amount*(y-r);
    g += amount*(y-g);
    b += amount*(y-b);
}

template<int N> constexpr void lookPreview(float *rgb, bool xpan, bool neutralPalette, bool wide = false) {
    static_assert(N >= 2);
    for (int stride = 3; stride <= N*N*3; stride *= N) {
        const float scale = wide ? .54f : previewScale(xpan, stride == 3 ? 0 : stride == 3*N ? 1 : 2);
        for (int block = 0; block < N*N*N*3; block += N*stride) {
            for (int i = N - 1; i > 0; --i) {
                // Lift darker GR inputs before the steep film toe. The lookup
                // remains below i so the in-place pass never samples edited nodes.
                float x = scale * i;
                if (!xpan && neutralPalette) {
                    const float dark = 1.f - float(i)/(N-1);
                    x += (wide ? .31f : .29f) * i * dark * dark;
                }
                int lo = static_cast<int>(x);
                float f = x - lo;
                const float *a = rgb + block + lo*stride;
                const float *b = a + stride;
                float *out = rgb + block + i*stride;
                for (int k = 0; k < stride; ++k) out[k] = a[k] + (b[k] - a[k])*f;
            }
        }
    }
    if (!xpan && !wide) {
        for (int i = 0; i < N*N*N*3; i += 3) {
            balancePreview(rgb[i], rgb[i+1], rgb[i+2]);
            if (neutralPalette) neutralPreview(rgb[i], rgb[i+1], rgb[i+2]);
        }
    }
}

// Reduce chroma in linear light before the vendor HDR pass. Preserve the
// camera's luminance response, including changes to the per-frame illuminant.
constexpr bool softenChroma(float (&m)[9]) {
    for (int i = 0; i < 9; i += 3) {
        const float sum = m[i] + m[i + 1] + m[i + 2];
        if (!(sum > 0.98f && sum < 1.02f)) return false;
    }
    for (float v : m) if (!(v > -4.0f && v < 4.0f)) return false;
    for (int j = 0; j < 3; ++j) {
        const float y = 0.2126f * m[j] + 0.7152f * m[j + 3] + 0.0722f * m[j + 6];
        for (int i = j; i < 9; i += 3) m[i] += 0.16f * (y - m[i]);
    }
    return true;
}

} // namespace master_sdr
