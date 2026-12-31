#pragma once

#include "common.h"

namespace dz {

struct RawFrameData {
    int w = 0;
    int h = 0;
    std::vector<uint16_t> pixels;
};

struct YuvFrameData {
    int w = 0;
    int h = 0;
    std::vector<uint8_t> y; // w*h
    std::vector<uint8_t> u; // (w/2)*(h/2)
    std::vector<uint8_t> v; // (w/2)*(h/2)
};

struct RawCalibration {
    int cfa = 0;
    double black[3] = {0.0, 0.0, 0.0}; // by color R,G,B
    double white = 65535.0;
    double wb[3] = {1.0, 1.0, 1.0};     // by color R,G,B
    double ccm[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
};

bool loadRawFrame(const std::string& path, int w, int h, RawFrameData& out);
bool loadYuvFrame(const std::string& path, int w, int h, YuvFrameData& out);

// Guide image at half resolution: average of the two green sites per 2x2 CFA cell.
bool extractRawGuide(const RawFrameData& raw, const RawCalibration& cal, FloatImage& guide);
FloatImage extractYuvGuide(const YuvFrameData& yuv);

// Normalized, black-subtracted sample for one CFA channel at a full-frame continuous coordinate
// (pixel centers at integers), bilinear across that channel's lattice and averaged over green
// parities for channel 1. Values are in [0,1].
float sampleRawChannel(const RawFrameData& raw, const RawCalibration& cal, int channel, double px, double py);
// Same, using precomputed black/white only (channel lattice sampling) with explicit normalization
// parameters so callers can reuse a cached calibration.
float sampleRawChannelNorm(const RawFrameData& raw, int cfa, double black, double white, int channel,
                           double px, double py);
// Normalized raw sample at an integer pixel (clamped to bounds).
float rawNormalizedAt(const RawFrameData& raw, const RawCalibration& cal, int x, int y);

// White-balanced linear RGB from bilinear demosaic at a full-frame continuous coordinate.
void sampleRawDemosaicLinear(const RawFrameData& raw, const RawCalibration& cal, double px, double py,
                             float rgb[3]);

// YUV BT.601 full-range helpers. Planar u/v are half resolution.
inline void yuvToRgb601(float y, float u, float v, float rgb[3]) {
    float uu = u - 0.5f;
    float vv = v - 0.5f;
    rgb[0] = y + 1.402f * vv;
    rgb[1] = y - 0.344136f * uu - 0.714136f * vv;
    rgb[2] = y + 1.772f * uu;
}
void sampleYuvChroma(const YuvFrameData& yuv, double px, double py, float& u, float& v);
void sampleYuvRgb(const YuvFrameData& yuv, double px, double py, float rgb[3]);

// Compute robust gray-world WB gains from a raw reference frame (fills cal.wb when metadata is
// missing or implausible).
void computeGrayWorldGains(const RawFrameData& raw, RawCalibration& cal);

// Estimate black/white sanity; clamps invalid metadata values.
void sanitizeCalibration(const RawFrameData& raw, RawCalibration& cal);

} // namespace dz
