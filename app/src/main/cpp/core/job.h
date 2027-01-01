#pragma once

#include "common.h"

namespace dz {

struct JobFrame {
    std::string file;
    int width = 0;
    int height = 0;
    int64_t timestampNs = 0;
    double exposureNs = 0.0;
    double iso = 0.0;
    std::array<double, 4> wb = {1.0, 1.0, 1.0, 1.0};
    std::array<double, 9> ccm = {1, 0, 0, 0, 1, 0, 0, 0, 1};
    double focusDistance = 0.0;
    std::array<double, 4> black = {0.0, 0.0, 0.0, 0.0};
    double white = 65535.0;
    int cfa = 0;
};

struct Job {
    int version = 1;
    std::string format; // "raw" or "yuv"
    std::vector<JobFrame> frames;
    int cropX = 0;
    int cropY = 0;
    int cropW = 0;
    int cropH = 0;
    double desiredScale = 2.0;
    int maxOutputPixels = 12'000'000;
    int rotationDeg = 0;
    std::string mode = "super";
    bool aiEnabled = false;
    double aiAlpha = 0.35;
    std::string aiParam;
    std::string aiBin;
    int maxFrames = 12;
    int timeoutMs = 0;
};

bool parseJobFile(const std::string& path, Job& job, std::string& error);

} // namespace dz
