#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>

namespace {

constexpr int kWidth = 360;
constexpr int kHeight = 640;
constexpr int kTotalFrames = 168; // ~2.8s at 60 fps
constexpr int kSampleRate = 48000;
constexpr int kAudioFrames = (kSampleRate * 28) / 10; // 134,400 stereo frames

constexpr double kPi = 3.14159265358979323846;

// Minimal crisp 5x7 pixel font for "EVERYBOY"
const uint8_t kGlyphE[7] = {0x1F, 0x10, 0x10, 0x1E, 0x10, 0x10, 0x1F};
const uint8_t kGlyphV[7] = {0x11, 0x11, 0x11, 0x11, 0x0A, 0x0A, 0x04};
const uint8_t kGlyphR[7] = {0x1E, 0x11, 0x11, 0x1E, 0x14, 0x12, 0x11};
const uint8_t kGlyphY[7] = {0x11, 0x11, 0x0A, 0x04, 0x04, 0x04, 0x04};
const uint8_t kGlyphB[7] = {0x1E, 0x11, 0x11, 0x1E, 0x11, 0x11, 0x1E};
const uint8_t kGlyphO[7] = {0x0E, 0x11, 0x11, 0x11, 0x11, 0x11, 0x0E};

const uint8_t* kTitleGlyphs[8] = {
    kGlyphE, kGlyphV, kGlyphE, kGlyphR, kGlyphY, kGlyphB, kGlyphO, kGlyphY
};

// Console heritage accent palette (DMG, GBP, GBC, SGB, SGB2, GBA Unhinged)
constexpr uint32_t kAccents[6] = {
    0x9BBC0Fu, 0xC7C9CCu, 0x8F6EC2u, 0xD9363Eu, 0x3CB35Au, 0x2B82E6u
};

inline int clampi(int v, int lo, int hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline float clampf(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

inline uint32_t packArgb(uint8_t r, uint8_t g, uint8_t b, uint8_t a = 255) {
    return (uint32_t(a) << 24) | (uint32_t(r) << 16) | (uint32_t(g) << 8) | uint32_t(b);
}

inline void blendPixel(uint32_t* fb, int x, int y, uint8_t r, uint8_t g, uint8_t b, float alpha) {
    if (x < 0 || x >= kWidth || y < 0 || y >= kHeight || alpha <= 0.002f) return;
    alpha = clampf(alpha, 0.0f, 1.0f);
    uint32_t dst = fb[y * kWidth + x];
    uint8_t dr = (dst >> 16) & 0xFF;
    uint8_t dg = (dst >> 8) & 0xFF;
    uint8_t db = dst & 0xFF;
    uint8_t nr = uint8_t(clampi(int(dr + (r - dr) * alpha), 0, 255));
    uint8_t ng = uint8_t(clampi(int(dg + (g - dg) * alpha), 0, 255));
    uint8_t nb = uint8_t(clampi(int(db + (b - db) * alpha), 0, 255));
    fb[y * kWidth + x] = packArgb(nr, ng, nb);
}

inline void fillRect(uint32_t* fb, int x0, int y0, int w, int h,
                     uint8_t r, uint8_t g, uint8_t b, float alpha) {
    int ex = clampi(x0 + w, 0, kWidth);
    int ey = clampi(y0 + h, 0, kHeight);
    int sx = clampi(x0, 0, kWidth);
    int sy = clampi(y0, 0, kHeight);
    for (int y = sy; y < ey; ++y) {
        for (int x = sx; x < ex; ++x) {
            blendPixel(fb, x, y, r, g, b, alpha);
        }
    }
}

inline void fillRoundedRect(uint32_t* fb, float cx, float cy, float hw, float hh,
                            float rad, uint8_t r, uint8_t g, uint8_t b, float alpha) {
    int sx = clampi(int(std::floor(cx - hw - 1)), 0, kWidth);
    int ex = clampi(int(std::ceil(cx + hw + 1)), 0, kWidth);
    int sy = clampi(int(std::floor(cy - hh - 1)), 0, kHeight);
    int ey = clampi(int(std::ceil(cy + hh + 1)), 0, kHeight);
    for (int y = sy; y < ey; ++y) {
        for (int x = sx; x < ex; ++x) {
            float dx = std::max(std::fabs(x - cx) - (hw - rad), 0.0f);
            float dy = std::max(std::fabs(y - cy) - (hh - rad), 0.0f);
            float dist = std::sqrt(dx * dx + dy * dy) - rad;
            if (dist < 1.0f) {
                float cov = clampf(0.5f - dist, 0.0f, 1.0f);
                blendPixel(fb, x, y, r, g, b, alpha * cov);
            }
        }
    }
}

inline void strokeRoundedRect(uint32_t* fb, float cx, float cy, float hw, float hh,
                              float rad, float thickness, uint8_t r, uint8_t g, uint8_t b, float alpha) {
    int sx = clampi(int(std::floor(cx - hw - thickness - 1)), 0, kWidth);
    int ex = clampi(int(std::ceil(cx + hw + thickness + 1)), 0, kWidth);
    int sy = clampi(int(std::floor(cy - hh - thickness - 1)), 0, kHeight);
    int ey = clampi(int(std::ceil(cy + hh + thickness + 1)), 0, kHeight);
    for (int y = sy; y < ey; ++y) {
        for (int x = sx; x < ex; ++x) {
            float dx = std::max(std::fabs(x - cx) - (hw - rad), 0.0f);
            float dy = std::max(std::fabs(y - cy) - (hh - rad), 0.0f);
            float d = std::fabs(std::sqrt(dx * dx + dy * dy) - rad) - thickness * 0.5f;
            if (d < 1.0f) {
                float cov = clampf(0.5f - d, 0.0f, 1.0f);
                blendPixel(fb, x, y, r, g, b, alpha * cov);
            }
        }
    }
}

inline void fillCircle(uint32_t* fb, float cx, float cy, float rad,
                       uint8_t r, uint8_t g, uint8_t b, float alpha) {
    int sx = clampi(int(std::floor(cx - rad - 1)), 0, kWidth);
    int ex = clampi(int(std::ceil(cx + rad + 1)), 0, kWidth);
    int sy = clampi(int(std::floor(cy - rad - 1)), 0, kHeight);
    int ey = clampi(int(std::ceil(cy + rad + 1)), 0, kHeight);
    for (int y = sy; y < ey; ++y) {
        for (int x = sx; x < ex; ++x) {
            float dx = x - cx;
            float dy = y - cy;
            float d = std::sqrt(dx * dx + dy * dy) - rad;
            if (d < 1.0f) {
                blendPixel(fb, x, y, r, g, b, alpha * clampf(0.5f - d, 0.0f, 1.0f));
            }
        }
    }
}

float easeOutBack(float t) {
    constexpr float c1 = 1.70158f;
    constexpr float c3 = c1 + 1.0f;
    float u = t - 1.0f;
    return 1.0f + c3 * u * u * u + c1 * u * u;
}

float easeOutCubic(float t) {
    float u = 1.0f - t;
    return 1.0f - u * u * u;
}

void renderFrameImpl(int frameIdx, uint32_t* fb) {
    const float f = float(clampi(frameIdx, 0, kTotalFrames));
    const float globalFade = (f > 140.0f)
        ? clampf(1.0f - (f - 140.0f) / 28.0f, 0.0f, 1.0f)
        : clampf(f / 10.0f, 0.0f, 1.0f);

    // 1) Deep obsidian-indigo radial vignette backdrop
    constexpr float bgCx = kWidth * 0.5f;
    constexpr float bgCy = kHeight * 0.44f;
    for (int y = 0; y < kHeight; ++y) {
        float dy = (y - bgCy) / float(kHeight * 0.62f);
        for (int x = 0; x < kWidth; ++x) {
            float dx = (x - bgCx) / float(kWidth * 0.72f);
            float d = clampf(std::sqrt(dx * dx + dy * dy), 0.0f, 1.0f);
            float glow = (1.0f - d) * (1.0f - d);
            uint8_t r = uint8_t(11 + glow * 26);
            uint8_t g = uint8_t(9 + glow * 22);
            uint8_t b = uint8_t(22 + glow * 54);
            fb[y * kWidth + x] = packArgb(r, g, b);
        }
    }

    // 2) Subtle drifting retro pixel grid lines
    const int scrollY = int(f * 0.65f) % 24;
    for (int y = scrollY; y < kHeight; y += 24) {
        float band = 1.0f - std::fabs(float(y) / kHeight - 0.48f) * 1.4f;
        if (band > 0.0f) {
            fillRect(fb, 0, y, kWidth, 1, 90, 125, 220, band * 0.07f);
        }
    }
    for (int x = 0; x < kWidth; x += 24) {
        float band = 1.0f - std::fabs(float(x) / kWidth - 0.5f) * 1.6f;
        if (band > 0.0f) {
            fillRect(fb, x, 0, 1, kHeight, 90, 125, 220, band * 0.055f);
        }
    }

    // 3) Floating heritage sparkle pixels
    for (int i = 0; i < 18; ++i) {
        float seed = float(i) * 13.71f;
        float px = std::fmod(seed * 29.0f + std::sin(f * 0.035f + seed) * 16.0f + kWidth, float(kWidth));
        float py = std::fmod(float(kHeight) - std::fmod(f * (0.65f + (i % 4) * 0.25f) + seed * 47.0f, float(kHeight)), float(kHeight));
        float tw = 0.28f + 0.72f * (0.5f + 0.5f * std::sin(f * 0.14f + seed));
        uint32_t col = kAccents[i % 6];
        uint8_t sr = (col >> 16) & 0xFF;
        uint8_t sg = (col >> 8) & 0xFF;
        uint8_t sb = col & 0xFF;
        int sz = (i % 3 == 0) ? 3 : 2;
        fillRect(fb, int(px), int(py), sz, sz, sr, sg, sb, tw * 0.65f);
    }

    // 4) Animated handheld console emblem (center upper)
    const float embT = clampf((f - 6.0f) / 30.0f, 0.0f, 1.0f);
    const float embScale = 0.55f + 0.45f * easeOutBack(embT);
    const float pulse = (f > 56.0f) ? (1.0f + 0.025f * std::sin((f - 56.0f) * 0.12f)) : 1.0f;
    const float s = embScale * pulse;
    const float ecx = kWidth * 0.5f;
    const float ecy = kHeight * 0.37f;

    if (embT > 0.01f) {
        const float bodyHW = 42.0f * s;
        const float bodyHH = 58.0f * s;
        // Ambient glow behind emblem
        fillCircle(fb, ecx, ecy, 88.0f * s, 43, 130, 230, 0.12f * embT);
        fillCircle(fb, ecx, ecy, 58.0f * s, 143, 110, 194, 0.10f * embT);

        // Handheld shell body
        fillRoundedRect(fb, ecx, ecy, bodyHW, bodyHH, 10.0f * s, 32, 37, 56, 0.96f * embT);
        strokeRoundedRect(fb, ecx, ecy, bodyHW, bodyHH, 10.0f * s, 2.5f, 88, 158, 240, 0.92f * embT);

        // Glossy screen aperture
        const float scrY = ecy - 20.0f * s;
        fillRoundedRect(fb, ecx, scrY, 31.0f * s, 23.0f * s, 4.0f * s, 10, 13, 22, 0.98f * embT);

        // Animated rainbow color bars lighting up inside screen
        const float barT = clampf((f - 20.0f) / 26.0f, 0.0f, 1.0f);
        if (barT > 0.0f) {
            const float barW = (52.0f * s) / 6.0f;
            const float startX = ecx - 26.0f * s;
            for (int c = 0; c < 6; ++c) {
                float local = clampf((barT * 1.4f) - c * 0.08f, 0.0f, 1.0f);
                int bh = int(32.0f * s * easeOutCubic(local));
                int by = int(scrY + 16.0f * s) - bh;
                uint32_t col = kAccents[c];
                fillRect(fb, int(startX + c * barW), by, std::max(1, int(barW - 1.0f)), bh,
                         (col >> 16) & 0xFF, (col >> 8) & 0xFF, col & 0xFF, 0.92f * embT);
            }
        }

        // Tiny D-pad & A/B buttons
        const float ctrlY = ecy + 27.0f * s;
        fillRect(fb, int(ecx - 24.0f * s), int(ctrlY - 3.5f * s), int(18.0f * s), int(7.0f * s), 196, 208, 226, 0.90f * embT);
        fillRect(fb, int(ecx - 18.5f * s), int(ctrlY - 9.0f * s), int(7.0f * s), int(18.0f * s), 196, 208, 226, 0.90f * embT);
        fillCircle(fb, ecx + 13.0f * s, ctrlY + 3.0f * s, 4.6f * s, 217, 54, 98, 0.95f * embT);
        fillCircle(fb, ecx + 24.0f * s, ctrlY - 3.5f * s, 4.6f * s, 60, 179, 232, 0.95f * embT);
    }

    // 5) Block-pixel "EVERYBOY" title dropping in letter-by-letter with shimmer sweep
    constexpr int pxSize = 6;
    constexpr int glyphW = 5 * pxSize;
    constexpr int glyphGap = 6;
    constexpr int totalW = 8 * glyphW + 7 * glyphGap;
    const int titleX0 = (kWidth - totalW) / 2;
    const int titleY0 = int(kHeight * 0.54f);
    const float shimmerX = -60.0f + (f - 66.0f) * 9.5f;

    for (int gi = 0; gi < 8; ++gi) {
        const float lt = clampf((f - (24.0f + gi * 4.5f)) / 18.0f, 0.0f, 1.0f);
        if (lt <= 0.0f) continue;
        const float yOff = (1.0f - easeOutBack(lt)) * -32.0f;
        const int gx = titleX0 + gi * (glyphW + glyphGap);
        const int gy = titleY0 + int(yOff);
        const uint8_t* rows = kTitleGlyphs[gi];

        // Subtle tinted accent per letter for the last 3 letters ("BOY") or crisp cool-silver/cyan
        uint8_t br = 232, bg = 240, bb = 255;
        if (gi >= 5) {
            uint32_t acc = kAccents[(gi - 5) == 0 ? 3 : ((gi - 5) == 1 ? 4 : 5)];
            br = uint8_t(170 + ((acc >> 16) & 0xFF) / 3);
            bg = uint8_t(170 + ((acc >> 8) & 0xFF) / 3);
            bb = uint8_t(180 + (acc & 0xFF) / 3);
        }

        for (int row = 0; row < 7; ++row) {
            for (int col = 0; col < 5; ++col) {
                if ((rows[row] & (1 << (4 - col))) == 0) continue;
                int px = gx + col * pxSize;
                int py = gy + row * pxSize;
                // Chromatic cyan/magenta retro drop shadow
                fillRect(fb, px + 3, py + 3, pxSize - 1, pxSize - 1, 40, 110, 230, lt * 0.55f);
                // Main crisp pixel block
                float r = br, g = bg, b = bb;
                if (f >= 66.0f && f <= 122.0f) {
                    float d = std::fabs((px + py * 0.4f) - shimmerX);
                    if (d < 28.0f) {
                        float shine = (1.0f - d / 28.0f);
                        r += (255.0f - r) * shine;
                        g += (255.0f - g) * shine;
                        b += (255.0f - b) * shine;
                    }
                }
                fillRect(fb, px, py, pxSize - 1, pxSize - 1, uint8_t(r), uint8_t(g), uint8_t(b), lt);
            }
        }
    }

    // 6) Accent gradient bar sweeping underneath title
    const float barGrow = clampf((f - 48.0f) / 34.0f, 0.0f, 1.0f);
    if (barGrow > 0.0f) {
        const int barTotalW = int(totalW * easeOutCubic(barGrow));
        const int bx0 = (kWidth - barTotalW) / 2;
        const int by0 = titleY0 + 7 * pxSize + 18;
        for (int x = 0; x < barTotalW; ++x) {
            float u = barTotalW > 1 ? float(x) / float(barTotalW - 1) : 0.0f;
            uint8_t r = uint8_t(217 * (1.0f - u) + 43 * u);
            uint8_t g = uint8_t(54 * (1.0f - u) + 175 * u);
            uint8_t b = uint8_t(120 * (1.0f - u) + 235 * u);
            fillRect(fb, bx0 + x, by0, 1, 3, r, g, b, barGrow * 0.92f);
        }
    }

    // 7) Subtle fade-in / fade-out master envelope
    if (globalFade < 0.999f) {
        for (int i = 0; i < kWidth * kHeight; ++i) {
            uint32_t c = fb[i];
            uint8_t r = uint8_t(((c >> 16) & 0xFF) * globalFade);
            uint8_t g = uint8_t(((c >> 8) & 0xFF) * globalFade);
            uint8_t b = uint8_t((c & 0xFF) * globalFade);
            fb[i] = packArgb(r, g, b);
        }
    }
}

void synthesizeAudioImpl(int16_t* outStereo) {
    // Sparkling retro handheld boot chime: C5 -> E5 -> G5 -> B5 -> C6 + warm sub thump + shimmer
    struct Note { double start; double freq; double pan; double amp; double decay; };
    const Note notes[] = {
        {0.34,  523.25, -0.35, 0.24, 2.2}, // C5
        {0.46,  659.25,  0.30, 0.24, 2.0}, // E5
        {0.58,  783.99, -0.25, 0.25, 1.8}, // G5
        {0.70,  987.77,  0.35, 0.22, 1.6}, // B5
        {0.82, 1046.50,  0.00, 0.34, 1.1}, // C6 main bell lock
        {0.82, 1567.98,  0.22, 0.14, 1.5}, // G6 harmonic sparkle
    };

    uint32_t rng = 0x51A7F00Du;
    double lpL = 0.0, lpR = 0.0;

    for (int i = 0; i < kAudioFrames; ++i) {
        double t = double(i) / double(kSampleRate);
        double outL = 0.0;
        double outR = 0.0;

        // Soft sub-bass thump as emblem pops in (0.08s .. 0.45s)
        if (t >= 0.08 && t < 0.50) {
            double lt = t - 0.08;
            double freq = 115.0 * std::exp(-lt * 8.0) + 46.0;
            double env = std::exp(-lt * 9.0) * std::min(1.0, lt / 0.012);
            double s = std::sin(2.0 * kPi * freq * lt) * env * 0.22;
            outL += s;
            outR += s;
        }

        // Airy shimmer sweep while rainbow bars light up & title drops in (0.20s .. 1.35s)
        if (t >= 0.20 && t < 1.35) {
            double lt = t - 0.20;
            double u = lt / 1.15;
            double env = std::sin(u * kPi) * 0.08;
            rng ^= rng << 13;
            rng ^= rng >> 17;
            rng ^= rng << 5;
            double noise = (double(int32_t(rng & 0xFFFF)) - 32768.0) / 32768.0;
            double cutoff = 0.03 + u * 0.18;
            lpL += (noise - lpL) * cutoff;
            lpR += (noise * (0.9 + 0.1 * std::sin(lt * 19.0)) - lpR) * cutoff;
            outL += lpL * env * (1.0 - 0.35 * u);
            outR += lpR * env * (0.65 + 0.35 * u);
        }

        // FM bell arpeggio + final chord chime
        for (const auto& n : notes) {
            if (t < n.start) continue;
            double lt = t - n.start;
            double env = std::exp(-lt * n.decay) * std::min(1.0, lt / 0.008);
            double mod = std::sin(2.0 * kPi * n.freq * 2.0 * lt) * std::exp(-lt * 4.5) * 0.55;
            double bell = std::sin(2.0 * kPi * n.freq * lt + mod) * 0.78
                        + std::sin(2.0 * kPi * n.freq * 0.5 * lt) * 0.22;
            double s = bell * env * n.amp;
            double gainL = std::sqrt(0.5 * (1.0 - n.pan));
            double gainR = std::sqrt(0.5 * (1.0 + n.pan));
            outL += s * gainL;
            outR += s * gainR;
        }

        // Clean fade-out tail during last 0.35s
        double master = (t > 2.45) ? clampf(float((2.80 - t) / 0.35), 0.0f, 1.0f) : 1.0;
        int32_t pcmL = clampi(int(outL * master * 28000.0), -32767, 32767);
        int32_t pcmR = clampi(int(outR * master * 28000.0), -32767, 32767);
        outStereo[i * 2] = int16_t(pcmL);
        outStereo[i * 2 + 1] = int16_t(pcmR);
    }
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL
Java_com_everyboy_app_EveryBoyIntroNative_getWidth(JNIEnv*, jclass) {
    return kWidth;
}

JNIEXPORT jint JNICALL
Java_com_everyboy_app_EveryBoyIntroNative_getHeight(JNIEnv*, jclass) {
    return kHeight;
}

JNIEXPORT jint JNICALL
Java_com_everyboy_app_EveryBoyIntroNative_getTotalFrames(JNIEnv*, jclass) {
    return kTotalFrames;
}

JNIEXPORT jint JNICALL
Java_com_everyboy_app_EveryBoyIntroNative_getAudioSampleCount(JNIEnv*, jclass) {
    return kAudioFrames * 2;
}

JNIEXPORT void JNICALL
Java_com_everyboy_app_EveryBoyIntroNative_renderFrame(JNIEnv* env, jclass, jint frameIdx, jintArray outPixels) {
    jint* ptr = env->GetIntArrayElements(outPixels, nullptr);
    if (!ptr) return;
    renderFrameImpl(frameIdx, reinterpret_cast<uint32_t*>(ptr));
    env->ReleaseIntArrayElements(outPixels, ptr, 0);
}

JNIEXPORT void JNICALL
Java_com_everyboy_app_EveryBoyIntroNative_generateAudio(JNIEnv* env, jclass, jshortArray outSamples) {
    jshort* ptr = env->GetShortArrayElements(outSamples, nullptr);
    if (!ptr) return;
    synthesizeAudioImpl(reinterpret_cast<int16_t*>(ptr));
    env->ReleaseShortArrayElements(outSamples, ptr, 0);
}

} // extern "C"
