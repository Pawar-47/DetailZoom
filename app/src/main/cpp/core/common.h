#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <functional>
#include <string>
#include <utility>
#include <vector>

namespace dz {

constexpr double kPi = 3.14159265358979323846;

struct Diag {
    std::vector<std::pair<std::string, std::string>> items;

    void add(const std::string& key, const std::string& value) {
        for (auto& kv : items) {
            if (kv.first == key) {
                kv.second = value;
                return;
            }
        }
        items.emplace_back(key, value);
    }
    void add(const std::string& key, const char* value) {
        add(key, std::string(value ? value : ""));
    }
    void add(const std::string& key, double value, int precision = 4);
    void add(const std::string& key, int value);
    void add(const std::string& key, bool value) { add(key, std::string(value ? "1" : "0")); }
    std::string get(const std::string& key, const std::string& fallback = "") const;
    bool write(const std::string& path) const;
};

using ProgressFn = std::function<void(const std::string&, float)>;
void reportProgress(const ProgressFn& fn, const std::string& stage, float fraction);
std::string formatDouble(double value, int precision = 4);

// Dense single-channel float image with pixels centered at integer coordinates.
struct FloatImage {
    int w = 0;
    int h = 0;
    std::vector<float> data;

    FloatImage() = default;
    FloatImage(int width, int height, float init = 0.0f) : w(width), h(height), data((size_t)width * height, init) {}

    float& at(int x, int y) { return data[(size_t)y * w + x]; }
    float at(int x, int y) const { return data[(size_t)y * w + x]; }
    bool empty() const { return w <= 0 || h <= 0 || data.empty(); }
};

// Bilinear sample at pixel-center coordinates. Outside handling:
//   clampEdges = true  -> clamp coordinates to border
//   clampEdges = false -> return oob if outside [-0.5, size-0.5]
float sampleBilinear(const FloatImage& img, float x, float y, bool clampEdges = false, float oob = 0.0f);

// Bilinear sample returning value and image gradients (piecewise bilinear derivative).
void sampleBilinearGrad(const FloatImage& img, float x, float y, float& value, float& gx, float& gy,
                        bool clampEdges = true);

float cubicCatmullRom(float t);
// Catmull-Rom bicubic sample. Returns oob if the 4x4 support is outside and clamp is false.
float sampleBicubic(const FloatImage& img, float x, float y, bool clampEdges = true, float oob = 0.0f);

// 2x box downsample. Odd last row/column is averaged from available pixels.
FloatImage downsample2(const FloatImage& img);

// Resize using bilinear sampling to arbitrary size.
FloatImage resizeBilinear(const FloatImage& img, int newW, int newH);

// Sharpness (mean absolute Laplacian after 3x3 box prefilter) and robust noise estimate
// (MAD of high-pass residual) for normalized [0,1] guide images.
float sharpnessScore(const FloatImage& img);
float estimateNoiseSigma(const FloatImage& img);
void computeImageStats(const FloatImage& img, float& mean, float& clipFraction, float& darkFraction);

// Normalize a copy to zero mean/unit standard deviation; returns false if degenerate.
bool normalizeForAlignment(FloatImage& img);

// Dither-free 8-bit RGB(A) output.
struct RgbaImage {
    int w = 0;
    int h = 0;
    std::vector<uint8_t> data;
    RgbaImage() = default;
    RgbaImage(int width, int height) : w(width), h(height), data((size_t)width * height * 4, 0) {}
};
bool writeRgba(const std::string& path, const RgbaImage& img);
// Writes the image rotated clockwise by rotationDeg (0/90/180/270). The file dimensions are
// swapped for 90/270 so the stored raster is upright.
bool writeRgbaRotated(const std::string& path, const RgbaImage& img, int rotationDeg);
bool readRgba(const std::string& path, int w, int h, std::vector<uint8_t>& out);
bool writeRgbPpm(const std::string& path, int w, int h, const std::vector<uint8_t>& rgba);
bool writeGrayPgm(const std::string& path, const FloatImage& img);

// File helpers.
bool readFileBytes(const std::string& path, std::vector<uint8_t>& out, size_t expectedMax = 0);
std::string pathJoin(const std::string& dir, const std::string& name);
std::string dirName(const std::string& path);

// sRGB transfer.
inline float linearToSrgb(float v) {
    if (!(v > 0.0f)) return 0.0f;
    if (v >= 1.0f) return 1.0f;
    return v <= 0.0031308f ? 12.92f * v : 1.055f * std::pow(v, 1.0f / 2.4f) - 0.055f;
}
inline float srgbToLinear(float v) {
    if (!(v > 0.0f)) return 0.0f;
    if (v >= 1.0f) return 1.0f;
    return v <= 0.04045f ? v / 12.92f : std::pow((v + 0.055f) / 1.055f, 2.4f);
}
inline float clamp01(float v) { return v < 0.0f ? 0.0f : (v > 1.0f ? 1.0f : v); }
inline float luma601(float r, float g, float b) { return 0.299f * r + 0.587f * g + 0.114f * b; }

// Bayer CFA helpers. cfa: 0=RGGB, 1=GRBG, 2=GBRG, 3=BGGR.
// Channel: 0=R, 1=G, 2=B.
inline int cfaColor(int cfa, int x, int y) {
    static const int lut[4][4] = {
        {0, 1, 1, 2}, // RGGB: (0,0)R (1,0)G (0,1)G (1,1)B
        {1, 0, 2, 1}, // GRBG
        {1, 2, 0, 1}, // GBRG
        {2, 1, 1, 0}, // BGGR
    };
    return lut[cfa & 3][(x & 1) + 2 * (y & 1)];
}

} // namespace dz
