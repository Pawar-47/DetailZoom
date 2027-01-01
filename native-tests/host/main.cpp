#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>

#include "common.h"
#include "pipeline.h"

namespace {

// Verifies the clockwise RGBA output rotation used to store photos upright.
int runSelfTest() {
    const int w = 3, h = 2;
    dz::RgbaImage img(w, h);
    for (int y = 0; y < h; ++y) {
        for (int x = 0; x < w; ++x) {
            size_t i = ((size_t)y * w + x) * 4;
            img.data[i + 0] = (uint8_t)(y * w + x);
            img.data[i + 1] = (uint8_t)(100 + x);
            img.data[i + 2] = (uint8_t)(200 + y);
            img.data[i + 3] = 255;
        }
    }
    const char* path = "detailzoom_rot_selftest.rgba";
    std::vector<uint8_t> out;

    if (!dz::writeRgbaRotated(path, img, 90)) return 1;
    if (!dz::readRgba(path, h, w, out)) return 2;
    for (int oy = 0; oy < w; ++oy) {
        for (int ox = 0; ox < h; ++ox) {
            int sx = oy, sy = h - 1 - ox;
            int expect = sy * w + sx;
            if (out[((size_t)oy * h + ox) * 4] != expect) return 3;
        }
    }

    if (!dz::writeRgbaRotated(path, img, 270)) return 4;
    if (!dz::readRgba(path, h, w, out)) return 5;
    for (int oy = 0; oy < w; ++oy) {
        for (int ox = 0; ox < h; ++ox) {
            int sx = w - 1 - oy, sy = ox;
            int expect = sy * w + sx;
            if (out[((size_t)oy * h + ox) * 4] != expect) return 6;
        }
    }

    if (!dz::writeRgbaRotated(path, img, 180)) return 7;
    if (!dz::readRgba(path, w, h, out)) return 8;
    for (int oy = 0; oy < h; ++oy) {
        for (int ox = 0; ox < w; ++ox) {
            int sx = w - 1 - ox, sy = h - 1 - oy;
            int expect = sy * w + sx;
            if (out[((size_t)oy * w + ox) * 4] != expect) return 9;
        }
    }

    std::remove(path);
    std::printf("selftest ok: rotation 90/180/270\n");
    return 0;
}

} // namespace

int main(int argc, char** argv) {
    if (argc >= 2 && std::string(argv[1]) == "--selftest") {
        return runSelfTest();
    }
    if (argc < 2) {
        std::fprintf(stderr, "usage: detailzoom_cli <job.txt> | --selftest\n");
        return 2;
    }
    dz::ProgressFn progress = [](const std::string& stage, float frac) {
        std::fprintf(stderr, "[%5.1f%%] %s\n", frac * 100.0f, stage.c_str());
    };
    dz::ProcessOutcome outcome = dz::runPipeline(argv[1], progress);
    for (const auto& kv : outcome.diag.items) {
        std::printf("%s=%s\n", kv.first.c_str(), kv.second.c_str());
    }
    if (!outcome.ok) {
        std::fprintf(stderr, "ERROR: %s\n", outcome.error.c_str());
        return 1;
    }
    return 0;
}
