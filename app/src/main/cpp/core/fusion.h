#pragma once

#include "common.h"
#include "frame_io.h"
#include "job.h"
#include "registration.h"

namespace dz {

struct OutputGeometry {
    int outW = 0;
    int outH = 0;
    double sx = 1.0; // output pixels per reference input pixel (x)
    double sy = 1.0;
    double scale = 1.0;
    int rotationDeg = 0; // clockwise rotation applied when writing the upright output files
};

OutputGeometry computeOutputGeometry(const Job& job);

struct FusionFrame {
    int jobIndex = 0;
    FrameWarp warp; // reference guide -> frame guide
    double noiseSigma = 0.02;
    double weight = 1.0;
    bool isReference = false;
};

struct ToneParams {
    float gain = 1.0f;
};

float computeRawToneGain(const Job& job, const RawFrameData& refRaw, const RawCalibration& cal);

bool generateRawBaseline(const Job& job, const RawFrameData& refRaw, const RawCalibration& cal,
                         const OutputGeometry& geo, const ToneParams& tone, const std::string& outPath,
                         const std::string& mode, const ProgressFn& progress, Diag* diag = nullptr);

bool generateYuvBaseline(const Job& job, const YuvFrameData& refYuv, const FloatImage& refGuide,
                         const OutputGeometry& geo, const std::string& outPath, const std::string& mode,
                         const ProgressFn& progress);

bool fuseRaw(const Job& job, const RawCalibration& cal, const RawFrameData& refRaw,
             const FloatImage& refGuide, const OutputGeometry& geo,
             const std::vector<FusionFrame>& frames, int refFusionIndex, const std::string& outPath,
             const std::string& mode, Diag& diag, const ProgressFn& progress, float fixedToneGain = 0.0f);

bool fuseYuv(const Job& job, const YuvFrameData& refYuv, const FloatImage& refGuide,
             const OutputGeometry& geo, const std::vector<FusionFrame>& frames, int refFusionIndex,
             const std::string& outPath, const std::string& mode, Diag& diag, const ProgressFn& progress);

// Shared tone mapping / lunar local contrast helper (exposed for host tests).
void applyRestrainedLunarContrast(RgbaImage& img, float strength = 0.16f);
void applyCcm(const RawCalibration& cal, float rgb[3]);
float toneCurveSrgb(float linear, float gain);

} // namespace dz
