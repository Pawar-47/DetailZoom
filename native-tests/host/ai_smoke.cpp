#include <cmath>
#include <cstdio>
#include <string>
#include <vector>

#include "ai_refine.h"
#include "common.h"

int main(int argc, char** argv) {
    if (argc < 4) {
        std::fprintf(stderr, "usage: detailzoom_ai_smoke <param> <bin> <outdir>\n");
        return 2;
    }
    const int w = 96, h = 96;
    std::vector<uint8_t> rgba((size_t)w * h * 4, 255);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            size_t i = ((size_t)y * w + x) * 4;
            float base = 0.25f + 0.25f * std::sin(x * 0.35f) * std::cos(y * 0.27f);
            float edge = (x > 40 && x < 62 && y > 22 && y < 74) ? 0.28f : 0.0f;
            float v = std::max(0.02f, std::min(0.95f, base + edge));
            rgba[i + 0] = (uint8_t)std::lround(v * 255.0f);
            rgba[i + 1] = (uint8_t)std::lround(std::min(1.0f, v * 0.92f + 0.03f) * 255.0f);
            rgba[i + 2] = (uint8_t)std::lround(std::min(1.0f, v * 0.85f + 0.05f) * 255.0f);
            rgba[i + 3] = 255;
        }
    }
    std::string outDir = argv[3];
    std::string reconPath = dz::pathJoin(outDir, "smoke-recon.rgba");
    std::string finalPath = dz::pathJoin(outDir, "smoke-final.rgba");
    dz::RgbaImage img;
    img.w = w;
    img.h = h;
    img.data = rgba;
    if (!dz::writeRgba(reconPath, img)) {
        std::fprintf(stderr, "cannot write recon\n");
        return 1;
    }
    dz::Diag diag;
    dz::ProgressFn progress = [](const std::string& stage, float frac) {
        std::fprintf(stderr, "[%5.1f%%] %s\n", frac * 100.0f, stage.c_str());
    };
    dz::AiRefineResult res = dz::refineWithAi(reconPath, finalPath, w, h, 0.35, argv[1], argv[2], diag, progress);
    std::printf("ok=%d status=%s backend=%s usedGpu=%d proxy=%dx%d tiles=%d ms=%.1f runtime=%s\n", res.ok ? 1 : 0,
                res.status.c_str(), res.backend.c_str(), res.usedGpu ? 1 : 0, res.proxyW, res.proxyH, res.tiles,
                res.milliseconds, dz::aiRuntimeInfo().c_str());
    if (!res.ok) return 1;
    std::vector<uint8_t> finalData;
    if (!dz::readRgba(finalPath, w, h, finalData)) {
        std::fprintf(stderr, "cannot read final\n");
        return 1;
    }
    double mean = 0.0;
    long long changed = 0;
    for (size_t i = 0; i < (size_t)w * h; ++i) {
        mean += finalData[i * 4] + finalData[i * 4 + 1] + finalData[i * 4 + 2];
        if (finalData[i * 4] != rgba[i * 4] || finalData[i * 4 + 1] != rgba[i * 4 + 1] ||
            finalData[i * 4 + 2] != rgba[i * 4 + 2]) {
            ++changed;
        }
    }
    mean /= (double)w * h * 3.0;
    std::printf("mean=%.3f changedPixels=%lld\n", mean, changed);
    if (!(mean > 5.0 && mean < 250.0)) {
        std::fprintf(stderr, "unexpected output mean\n");
        return 1;
    }
    return 0;
}
