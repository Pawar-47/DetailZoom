#pragma once

#include "common.h"

namespace dz {

struct FlowGrid {
    bool valid = false;
    int nx = 0;
    int ny = 0;
    float originX = 0.0f;
    float originY = 0.0f;
    float stepX = 1.0f;
    float stepY = 1.0f;
    std::vector<float> dx;
    std::vector<float> dy;
    std::vector<float> weight;

    void sample(double px, double py, double& outDx, double& outDy, double& outW) const;
};

struct FrameWarp {
    bool isReference = false;
    bool accepted = false;
    // Reference guide coordinates -> frame guide coordinates: q = A * p + t + localFlow(p)
    double A[4] = {1.0, 0.0, 0.0, 1.0}; // a00, a01, a10, a11
    double t[2] = {0.0, 0.0};
    FlowGrid flow;
    double correlation = 1.0;
    double residual = 0.0;
    double coarseConfidence = 0.0;
    double shiftInputX = 0.0;
    double shiftInputY = 0.0;
    double shiftGuideX = 0.0;
    double shiftGuideY = 0.0;
    double coarseDxGuide = 0.0;
    double coarseDyGuide = 0.0;
    std::string rejectReason;

    void invertPoint(double qx, double qy, double& px, double& py) const;
    void forwardPoint(double px, double py, double& qx, double& qy) const;
};

struct GuideRoi {
    int x0 = 0;
    int y0 = 0;
    int x1 = 0;
    int y1 = 0;
};

// refGuide and frameGuide are guide-resolution luma images in [0,1] (not normalized).
// roi is the output crop area in reference guide coordinates and only limits local flow
// estimation; global alignment uses the whole overlap.
// guideToInputScale converts guide pixels to input pixels (2 for half-res RAW guide, 1 for YUV).
bool estimateFrameWarp(const FloatImage& refGuide, const FloatImage& frameGuide, const GuideRoi& roi,
                       double guideToInputScale, double noiseSigma, FrameWarp& out);

} // namespace dz
