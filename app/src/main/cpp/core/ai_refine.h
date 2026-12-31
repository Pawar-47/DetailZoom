#pragma once

#include "common.h"

namespace dz {

struct AiRefineResult {
    bool ok = false;
    bool usedGpu = false;
    std::string status;
    std::string backend;
    int proxyW = 0;
    int proxyH = 0;
    int tiles = 0;
    double milliseconds = 0.0;
};

// Reads reconstructed RGBA, applies a conservative luminance-only residual from the NCNN
// Real-ESRGAN general x4v3 model on a reduced proxy, and writes the final RGBA.
AiRefineResult refineWithAi(const std::string& reconPath, const std::string& finalPath, int outW, int outH,
                            double alpha, const std::string& paramPath, const std::string& binPath,
                            Diag& diag, const ProgressFn& progress);

std::string aiRuntimeInfo();

} // namespace dz
