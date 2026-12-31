#include "fusion.h"

#include <cstring>
#include <fstream>
#include <limits>

namespace dz {

namespace {

constexpr float kFixedWeightScale = 1024.0f;
constexpr float kSolverLambda = 0.10f;
constexpr int kSolverIterations = 12;
constexpr float kEdgeSigma = 0.08f;

struct EdgeField {
    int w = 0;
    int h = 0;
    std::vector<uint8_t> right;
    std::vector<uint8_t> down;
};

FloatImage normalizeGuide01(const FloatImage& guide) {
    FloatImage out = guide;
    if (out.empty()) return out;
    std::vector<float> samples;
    samples.reserve(4096);
    int stepX = std::max(1, out.w / 64);
    int stepY = std::max(1, out.h / 64);
    for (int y = 0; y < out.h; y += stepY) {
        for (int x = 0; x < out.w; x += stepX) {
            float v = out.at(x, y);
            if (std::isfinite(v) && v > 0.0f) samples.push_back(v);
        }
    }
    float p95 = 1.0f;
    if (!samples.empty()) {
        size_t k = (size_t)((samples.size() - 1) * 0.95);
        std::nth_element(samples.begin(), samples.begin() + k, samples.end());
        p95 = samples[k];
    }
    if (!(p95 > 1e-4f)) p95 = 1.0f;
    float inv = 1.0f / p95;
    for (float& v : out.data) v = std::max(-2.0f, std::min(3.0f, v * inv));
    return out;
}

EdgeField buildEdges(const FloatImage& guide01) {
    EdgeField e;
    e.w = guide01.w;
    e.h = guide01.h;
    e.right.assign((size_t)e.w * e.h, 0);
    e.down.assign((size_t)e.w * e.h, 0);
    float denom = 2.0f * kEdgeSigma * kEdgeSigma;
    for (int y = 0; y < e.h; ++y) {
        for (int x = 0; x < e.w; ++x) {
            float c = guide01.at(x, y);
            if (x + 1 < e.w) {
                float d = c - guide01.at(x + 1, y);
                float ew = std::exp(-(d * d) / denom);
                e.right[(size_t)y * e.w + x] = (uint8_t)std::lround(std::max(0.0f, std::min(1.0f, ew)) * 255.0f);
            }
            if (y + 1 < e.h) {
                float d = c - guide01.at(x, y + 1);
                float ew = std::exp(-(d * d) / denom);
                e.down[(size_t)y * e.w + x] = (uint8_t)std::lround(std::max(0.0f, std::min(1.0f, ew)) * 255.0f);
            }
        }
    }
    return e;
}

// Solves min sum_p W_p (x_p - data_p)^2 + lambda * sum_{p~q} ew_pq (x_p - x_q)^2
// with red-black Gauss-Seidel. out must be initialized (used as fallback and starting point).
void solveGuided(const std::vector<float>& data, const std::vector<uint16_t>& weightsFixed,
                 const FloatImage& guide01, FloatImage& out, float lambda = kSolverLambda,
                 int iterations = kSolverIterations, float dataWeightScale = 1.0f) {
    const int w = out.w;
    const int h = out.h;
    EdgeField edges = buildEdges(guide01);
    const float invScale = dataWeightScale / kFixedWeightScale;
    const float inv255 = 1.0f / 255.0f;
    for (int iter = 0; iter < iterations; ++iter) {
        for (int parity = 0; parity < 2; ++parity) {
            for (int y = 0; y < h; ++y) {
                int xStart = ((y & 1) == parity) ? 0 : 1;
                for (int x = xStart; x < w; x += 2) {
                    size_t idx = (size_t)y * w + x;
                    double dataW = weightsFixed[idx] * invScale;
                    double num = dataW * data[idx];
                    double den = dataW;
                    if (x + 1 < w) {
                        double ew = edges.right[idx] * inv255;
                        if (ew > 0.002) {
                            num += lambda * ew * out.data[idx + 1];
                            den += lambda * ew;
                        }
                    }
                    if (x > 0) {
                        double ew = edges.right[idx - 1] * inv255;
                        if (ew > 0.002) {
                            num += lambda * ew * out.data[idx - 1];
                            den += lambda * ew;
                        }
                    }
                    if (y + 1 < h) {
                        double ew = edges.down[idx] * inv255;
                        if (ew > 0.002) {
                            num += lambda * ew * out.data[idx + w];
                            den += lambda * ew;
                        }
                    }
                    if (y > 0) {
                        double ew = edges.down[idx - w] * inv255;
                        if (ew > 0.002) {
                            num += lambda * ew * out.data[idx - w];
                            den += lambda * ew;
                        }
                    }
                    if (den > 1e-12) out.data[idx] = (float)(num / den);
                }
            }
        }
    }
}

inline void addFixedWeight(uint16_t& cell, float add) {
    float v = cell + add;
    cell = (uint16_t)(v >= 65535.0f ? 65535 : (v < 0.0f ? 0.0f : v));
}

float computeP99_5(const std::vector<float>& values) {
    if (values.empty()) return 0.5f;
    std::vector<float> copy = values;
    size_t k = std::min(copy.size() - 1, (size_t)((copy.size() - 1) * 0.995));
    std::nth_element(copy.begin(), copy.begin() + k, copy.end());
    return copy[k];
}

FloatImage makeBoxFilter(const FloatImage& img, int radius) {
    FloatImage out(img.w, img.h, 0.0f);
    if (radius <= 0) return img;
    int W = img.w, H = img.h;
    std::vector<double> integral((size_t)(W + 1) * (H + 1), 0.0);
    for (int y = 0; y < H; ++y) {
        double rowSum = 0.0;
        for (int x = 0; x < W; ++x) {
            rowSum += img.at(x, y);
            integral[(size_t)(y + 1) * (W + 1) + (x + 1)] = integral[(size_t)y * (W + 1) + (x + 1)] + rowSum;
        }
    }
    for (int y = 0; y < H; ++y) {
        int y0 = std::max(0, y - radius);
        int y1 = std::min(H - 1, y + radius);
        for (int x = 0; x < W; ++x) {
            int x0 = std::max(0, x - radius);
            int x1 = std::min(W - 1, x + radius);
            double sum = integral[(size_t)(y1 + 1) * (W + 1) + (x1 + 1)] -
                         integral[(size_t)y0 * (W + 1) + (x1 + 1)] -
                         integral[(size_t)(y1 + 1) * (W + 1) + x0] + integral[(size_t)y0 * (W + 1) + x0];
            out.at(x, y) = (float)(sum / ((y1 - y0 + 1) * (double)(x1 - x0 + 1)));
        }
    }
    return out;
}

// Fast guided-filter colour upsample. guideC/inputC are at chroma resolution; guideHr is the
// full-resolution luma guide. Output is written into outHr (FloatImage sized outW x outH).
FloatImage guidedUpsample(const FloatImage& guideC, const FloatImage& inputC, const FloatImage& guideHr,
                          int outW, int outH) {
    const int r = 2;
    const float eps = 0.004f;
    FloatImage meanG = makeBoxFilter(guideC, r);
    FloatImage meanI = makeBoxFilter(inputC, r);
    FloatImage prod(guideC.w, guideC.h);
    FloatImage sq(guideC.w, guideC.h);
    for (size_t i = 0; i < prod.data.size(); ++i) {
        prod.data[i] = guideC.data[i] * inputC.data[i];
        sq.data[i] = guideC.data[i] * guideC.data[i];
    }
    FloatImage meanP = makeBoxFilter(prod, r);
    FloatImage meanSq = makeBoxFilter(sq, r);
    FloatImage a(guideC.w, guideC.h), b(guideC.w, guideC.h);
    for (size_t i = 0; i < a.data.size(); ++i) {
        float var = meanSq.data[i] - meanG.data[i] * meanG.data[i];
        float cov = meanP.data[i] - meanG.data[i] * meanI.data[i];
        float ai = cov / (var + eps);
        ai = std::max(-4.0f, std::min(4.0f, ai));
        a.data[i] = ai;
        b.data[i] = meanI.data[i] - ai * meanG.data[i];
    }
    FloatImage meanA = makeBoxFilter(a, r);
    FloatImage meanB = makeBoxFilter(b, r);
    FloatImage out(outW, outH, 0.5f);
    for (int y = 0; y < outH; ++y) {
        float cy = 0.5f * y - 0.25f;
        for (int x = 0; x < outW; ++x) {
            float cx = 0.5f * x - 0.25f;
            float av = sampleBilinear(meanA, cx, cy, true);
            float bv = sampleBilinear(meanB, cx, cy, true);
            float g = guideHr.at(x, y);
            out.at(x, y) = std::max(0.0f, std::min(1.0f, av * g + bv));
        }
    }
    return out;
}

void fillChromaHoles(FloatImage& img, const std::vector<uint8_t>& hasData, int iterations = 12) {
    const int w = img.w, h = img.h;
    FloatImage tmp = img;
    std::vector<uint8_t> known = hasData;
    for (int iter = 0; iter < iterations; ++iter) {
        bool anyUnknown = false;
        tmp = img;
        std::vector<uint8_t> nextKnown = known;
        for (int y = 0; y < h; ++y) {
            for (int x = 0; x < w; ++x) {
                size_t idx = (size_t)y * w + x;
                if (known[idx]) continue;
                double sum = 0.0;
                int n = 0;
                if (x > 0 && known[idx - 1]) { sum += img.data[idx - 1]; ++n; }
                if (x + 1 < w && known[idx + 1]) { sum += img.data[idx + 1]; ++n; }
                if (y > 0 && known[idx - w]) { sum += img.data[idx - w]; ++n; }
                if (y + 1 < h && known[idx + w]) { sum += img.data[idx + w]; ++n; }
                if (n > 0) {
                    tmp.data[idx] = (float)(sum / n);
                    nextKnown[idx] = 1;
                } else {
                    anyUnknown = true;
                }
            }
        }
        img.data.swap(tmp.data);
        known.swap(nextKnown);
        if (!anyUnknown) break;
    }
}

float clampScaleGain(float gain) { return std::max(0.05f, std::min(64.0f, gain)); }

// Photometric consistency weight against the reference sample (q = difference / 3-sigma scale).
// Quadratic falloff down-weights samples that disagree because of interpolation, noise or local
// motion, keeping burst averaging and detail recovery stable in static scenes.
inline float outlierGateSq(double q2) { return (float)(1.0 / (1.0 + q2)); }

inline float outlierGate(double q) { return outlierGateSq(q * q); }

float sampleVectorBilinear(const std::vector<float>& data, int w, int h, float x, float y) {
    x = std::max(0.0f, std::min((float)(w - 1), x));
    y = std::max(0.0f, std::min((float)(h - 1), y));
    int x0 = (int)std::floor(x);
    int y0 = (int)std::floor(y);
    int x1 = std::min(x0 + 1, w - 1);
    int y1 = std::min(y0 + 1, h - 1);
    float fx = x - x0;
    float fy = y - y0;
    float top = data[(size_t)y0 * w + x0] + (data[(size_t)y0 * w + x1] - data[(size_t)y0 * w + x0]) * fx;
    float bot = data[(size_t)y1 * w + x0] + (data[(size_t)y1 * w + x1] - data[(size_t)y1 * w + x0]) * fx;
    return top + (bot - top) * fy;
}

void rawBoundsForFrame(const FrameWarp& warp, const Job& job, int frameW, int frameH, int& x0, int& y0,
                       int& x1, int& y1) {
    double refMinX = (job.cropX - 0.5 - 0.5) * 0.5;
    double refMinY = (job.cropY - 0.5 - 0.5) * 0.5;
    double refMaxX = (job.cropX + job.cropW - 0.5 - 0.5) * 0.5;
    double refMaxY = (job.cropY + job.cropH - 0.5 - 0.5) * 0.5;
    double pts[4][2] = {{refMinX, refMinY}, {refMaxX, refMinY}, {refMinX, refMaxY}, {refMaxX, refMaxY}};
    double minX = 1e30, minY = 1e30, maxX = -1e30, maxY = -1e30;
    for (auto& pt : pts) {
        double qx, qy;
        warp.forwardPoint(pt[0], pt[1], qx, qy);
        minX = std::min(minX, qx);
        minY = std::min(minY, qy);
        maxX = std::max(maxX, qx);
        maxY = std::max(maxY, qy);
    }
    minX -= 30.0;
    minY -= 30.0;
    maxX += 30.0;
    maxY += 30.0;
    x0 = (int)std::floor(minX * 2.0 + 0.5) - 2;
    y0 = (int)std::floor(minY * 2.0 + 0.5) - 2;
    x1 = (int)std::ceil(maxX * 2.0 + 0.5) + 3;
    y1 = (int)std::ceil(maxY * 2.0 + 0.5) + 3;
    x0 = std::max(0, std::min(frameW, x0));
    y0 = std::max(0, std::min(frameH, y0));
    x1 = std::max(0, std::min(frameW, x1));
    y1 = std::max(0, std::min(frameH, y1));
}

void yuvBoundsForFrame(const FrameWarp& warp, const Job& job, int frameW, int frameH, int& x0, int& y0,
                       int& x1, int& y1) {
    double refMinX = job.cropX - 0.5;
    double refMinY = job.cropY - 0.5;
    double refMaxX = job.cropX + job.cropW - 0.5;
    double refMaxY = job.cropY + job.cropH - 0.5;
    double pts[4][2] = {{refMinX, refMinY}, {refMaxX, refMinY}, {refMinX, refMaxY}, {refMaxX, refMaxY}};
    double minX = 1e30, minY = 1e30, maxX = -1e30, maxY = -1e30;
    for (auto& pt : pts) {
        double qx, qy;
        warp.forwardPoint(pt[0], pt[1], qx, qy);
        minX = std::min(minX, qx);
        minY = std::min(minY, qy);
        maxX = std::max(maxX, qx);
        maxY = std::max(maxY, qy);
    }
    minX -= 32.0;
    minY -= 32.0;
    maxX += 32.0;
    maxY += 32.0;
    x0 = std::max(0, std::min(frameW, (int)std::floor(minX) - 2));
    y0 = std::max(0, std::min(frameH, (int)std::floor(minY) - 2));
    x1 = std::max(0, std::min(frameW, (int)std::ceil(maxX) + 3));
    y1 = std::max(0, std::min(frameH, (int)std::ceil(maxY) + 3));
}

void writePixelRgb(RgbaImage& img, size_t idx, float r, float g, float b) {
    img.data[idx * 4 + 0] = (uint8_t)std::lround(clamp01(r) * 255.0f);
    img.data[idx * 4 + 1] = (uint8_t)std::lround(clamp01(g) * 255.0f);
    img.data[idx * 4 + 2] = (uint8_t)std::lround(clamp01(b) * 255.0f);
    img.data[idx * 4 + 3] = 255;
}

float pixelLuma(const RgbaImage& img, size_t idx) {
    return (0.2126f * img.data[idx * 4] + 0.7152f * img.data[idx * 4 + 1] +
            0.0722f * img.data[idx * 4 + 2]) / 255.0f;
}

void finishRawRgba(RgbaImage& img, const RawCalibration& cal, const std::string& mode, float strength = 0.16f) {
    (void)cal;
    if (mode == "moon") applyRestrainedLunarContrast(img, strength);
}

} // namespace

OutputGeometry computeOutputGeometry(const Job& job) {
    OutputGeometry geo;
    double pixels = (double)job.cropW * job.cropH;
    double scale = std::max(0.25, job.desiredScale);
    if (pixels * scale * scale > job.maxOutputPixels) {
        scale = std::sqrt((double)job.maxOutputPixels / std::max(1.0, pixels));
    }
    int outW = std::max(1, (int)std::lround(job.cropW * scale));
    int outH = std::max(1, (int)std::lround(job.cropH * scale));
    // Ensure the output cap is truly respected after rounding.
    if ((long long)outW * outH > job.maxOutputPixels * 1.01) {
        double f = std::sqrt((double)job.maxOutputPixels / ((double)outW * outH));
        outW = std::max(1, (int)std::floor(outW * f));
        outH = std::max(1, (int)std::floor(outH * f));
    }
    geo.outW = outW;
    geo.outH = outH;
    geo.sx = (double)outW / job.cropW;
    geo.sy = (double)outH / job.cropH;
    geo.scale = std::min(geo.sx, geo.sy);
    return geo;
}

float toneCurveSrgb(float linear, float gain) {
    if (!(linear > 0.0f) || !(gain > 0.0f)) return 0.0f;
    float c = linear * gain;
    if (c > 0.75f) c = 0.75f + 0.25f * (1.0f - std::exp(-(c - 0.75f) / 0.35f));
    return linearToSrgb(c);
}

void applyCcm(const RawCalibration& cal, float rgb[3]) {
    float r = cal.ccm[0] * rgb[0] + cal.ccm[1] * rgb[1] + cal.ccm[2] * rgb[2];
    float g = cal.ccm[3] * rgb[0] + cal.ccm[4] * rgb[1] + cal.ccm[5] * rgb[2];
    float b = cal.ccm[6] * rgb[0] + cal.ccm[7] * rgb[1] + cal.ccm[8] * rgb[2];
    rgb[0] = std::max(0.0f, r);
    rgb[1] = std::max(0.0f, g);
    rgb[2] = std::max(0.0f, b);
}

float computeRawToneGain(const Job& job, const RawFrameData& refRaw, const RawCalibration& cal) {
    std::vector<float> lumas;
    lumas.reserve(16384);
    int nx = 128, ny = 128;
    for (int j = 0; j < ny; ++j) {
        int y = job.cropY + (int)((j + 0.5) * job.cropH / ny);
        for (int i = 0; i < nx; ++i) {
            int x = job.cropX + (int)((i + 0.5) * job.cropW / nx);
            float rgb[3];
            sampleRawDemosaicLinear(refRaw, cal, x, y, rgb);
            applyCcm(cal, rgb);
            float l = 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2];
            if (std::isfinite(l) && l > 0.0f) lumas.push_back(l);
        }
    }
    float p995 = computeP99_5(lumas);
    return clampScaleGain(0.82f / std::max(1e-4f, p995));
}

bool generateRawBaseline(const Job& job, const RawFrameData& refRaw, const RawCalibration& cal,
                         const OutputGeometry& geo, const ToneParams& tone, const std::string& outPath,
                         const std::string& mode, const ProgressFn& progress, Diag* diag) {
    const int outW = geo.outW, outH = geo.outH;
    RgbaImage img(outW, outH);
    const int cacheW = job.cropW;
    std::vector<float> rowCache[4];
    for (auto& rc : rowCache) rc.assign((size_t)cacheW * 3, 0.0f);
    int cachedRowStart = std::numeric_limits<int>::min();
    double debugLinearSum = 0.0;
    long long debugLinearCount = 0;
    double debugOutSum = 0.0;
    long long debugOutCount = 0;
    double preSum[3] = {0.0, 0.0, 0.0};
    double outSum[3] = {0.0, 0.0, 0.0};
    double weightSumCheck = 0.0;
    long long weightCount = 0;
    // Independent full-frame raw-grid mean (stride 3) to compare against the interpolated result.
    double rawGridLumaSum = 0.0;
    long long rawGridCount = 0;
    for (int y = 1; y < job.cropH; y += 3) {
        for (int x = 1; x < job.cropW; x += 3) {
            int c = cfaColor(cal.cfa, job.cropX + x, job.cropY + y);
            float v = rawNormalizedAt(refRaw, cal, job.cropX + x, job.cropY + y) * (float)cal.wb[c];
            rawGridLumaSum += v;
            ++rawGridCount;
        }
    }

    for (int v = 0; v < outH; ++v) {
        double cy = (v + 0.5) / geo.sy - 0.5;
        int iy = (int)std::floor(cy);
        float fy = (float)(cy - iy);
        if (iy - 1 != cachedRowStart) {
            cachedRowStart = iy - 1;
            for (int j = 0; j < 4; ++j) {
                int syi = std::max(0, std::min(job.cropH - 1, iy - 1 + j));
                float* dst = rowCache[j].data();
                for (int ix = 0; ix < cacheW; ++ix) {
                    int sxi = std::max(0, std::min(job.cropW - 1, ix));
                    float rgb[3];
                    sampleRawDemosaicLinear(refRaw, cal, job.cropX + sxi, job.cropY + syi, rgb);
                    applyCcm(cal, rgb);
                    if (((sxi + syi) & 31) == 0) {
                        debugLinearSum += 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2];
                        ++debugLinearCount;
                    }
                    dst[ix * 3 + 0] = rgb[0];
                    dst[ix * 3 + 1] = rgb[1];
                    dst[ix * 3 + 2] = rgb[2];
                }
            }
        }
        float wy[4];
        for (int j = 0; j < 4; ++j) wy[j] = cubicCatmullRom(fy - (j - 1));
        for (int u = 0; u < outW; ++u) {
            double cx = (u + 0.5) / geo.sx - 0.5;
            int ix = (int)std::floor(cx);
            float fx = (float)(cx - ix);
            float wx[4];
            int cxIndex[4];
            for (int j = 0; j < 4; ++j) {
                cxIndex[j] = std::max(0, std::min(cacheW - 1, ix - 1 + j));
                wx[j] = cubicCatmullRom(fx - (j - 1));
            }
            // Separable 2D Catmull-Rom: 4 rows x 4 columns. (Using one shared tap index for both
            // axes collapses this to a sparse diagonal sum and loses about 40% of the brightness.)
            float rgb[3] = {0.0f, 0.0f, 0.0f};
            for (int rj = 0; rj < 4; ++rj) {
                float wyv = wy[rj];
                if (wyv == 0.0f) continue;
                const float* row = rowCache[rj].data();
                for (int cj = 0; cj < 4; ++cj) {
                    float w = wyv * wx[cj];
                    weightSumCheck += w;
                    const float* src = &row[(size_t)cxIndex[cj] * 3];
                    rgb[0] += w * src[0];
                    rgb[1] += w * src[1];
                    rgb[2] += w * src[2];
                }
            }
            ++weightCount;
            size_t idx = (size_t)v * outW + u;
            preSum[0] += rgb[0];
            preSum[1] += rgb[1];
            preSum[2] += rgb[2];
            float r = toneCurveSrgb(rgb[0], tone.gain);
            float g = toneCurveSrgb(rgb[1], tone.gain);
            float b = toneCurveSrgb(rgb[2], tone.gain);
            debugOutSum += (clamp01(r) + clamp01(g) + clamp01(b)) / 3.0;
            ++debugOutCount;
            outSum[0] += clamp01(r);
            outSum[1] += clamp01(g);
            outSum[2] += clamp01(b);
            writePixelRgb(img, idx, r, g, b);
        }
        if ((v & 63) == 0) {
            reportProgress(progress, "Building original baseline", 0.9f * v / std::max(1, outH));
        }
    }
    finishRawRgba(img, cal, mode, 0.0f); // baseline is not artificially enhanced
    reportProgress(progress, "Building original baseline", 0.98f);
    if (diag) {
        diag->add("debug.baselineLinearMean", debugLinearCount ? debugLinearSum / debugLinearCount : 0.0, 6);
        diag->add("debug.baselineOutMean", debugOutCount ? debugOutSum / debugOutCount : 0.0, 6);
        diag->add("debug.baselineGain", tone.gain, 6);
        diag->add("debug.baselineRawGridMean", rawGridCount ? rawGridLumaSum / rawGridCount : 0.0, 6);
        diag->add("debug.baselineWeightSum", weightCount ? weightSumCheck / weightCount : 0.0, 6);
        if (debugOutCount > 0) {
            diag->add("debug.baselinePreR", preSum[0] / debugOutCount, 6);
            diag->add("debug.baselinePreG", preSum[1] / debugOutCount, 6);
            diag->add("debug.baselinePreB", preSum[2] / debugOutCount, 6);
            diag->add("debug.baselineOutR", outSum[0] / debugOutCount, 6);
            diag->add("debug.baselineOutG", outSum[1] / debugOutCount, 6);
            diag->add("debug.baselineOutB", outSum[2] / debugOutCount, 6);
        }
    }
    return writeRgba(outPath, img);
}

bool generateYuvBaseline(const Job& job, const YuvFrameData& refYuv, const FloatImage& refGuide,
                         const OutputGeometry& geo, const std::string& outPath, const std::string& mode,
                         const ProgressFn& progress) {
    (void)mode;
    const int outW = geo.outW, outH = geo.outH;
    RgbaImage img(outW, outH);
    for (int v = 0; v < outH; ++v) {
        double py = job.cropY + (v + 0.5) / geo.sy - 0.5;
        for (int u = 0; u < outW; ++u) {
            double px = job.cropX + (u + 0.5) / geo.sx - 0.5;
            float y = sampleBicubic(refGuide, (float)px, (float)py, true);
            float cu, cv;
            sampleYuvChroma(refYuv, px, py, cu, cv);
            float rgb[3];
            yuvToRgb601(y, cu, cv, rgb);
            size_t idx = (size_t)v * outW + u;
            writePixelRgb(img, idx, rgb[0], rgb[1], rgb[2]);
        }
        if ((v & 63) == 0) {
            reportProgress(progress, "Building original baseline", 0.9f * v / std::max(1, outH));
        }
    }
    reportProgress(progress, "Building original baseline", 0.98f);
    return writeRgba(outPath, img);
}

bool fuseRaw(const Job& job, const RawCalibration& cal, const RawFrameData& refRaw,
             const FloatImage& refGuide, const OutputGeometry& geo,
             const std::vector<FusionFrame>& frames, int refFusionIndex, const std::string& outPath,
             const std::string& mode, Diag& diag, const ProgressFn& progress, float fixedToneGain) {
    (void)refGuide;
    if (frames.empty() || refFusionIndex < 0 || refFusionIndex >= (int)frames.size()) return false;
    const int outW = geo.outW, outH = geo.outH;
    const size_t n = (size_t)outW * outH;
    std::vector<float> accR(n, 0.0f), accG(n, 0.0f), accB(n, 0.0f);
    std::vector<uint16_t> wR(n, 0), wG(n, 0), wB(n, 0);
    const double cropOriginX = job.cropX - 0.5;
    const double cropOriginY = job.cropY - 0.5;

    for (size_t fi = 0; fi < frames.size(); ++fi) {
        const FusionFrame& ff = frames[fi];
        const JobFrame& spec = job.frames[ff.jobIndex];
        RawFrameData frameRaw;
        if (!loadRawFrame(spec.file, spec.width, spec.height, frameRaw)) {
            diag.add("fusion.skippedLoad", diag.get("fusion.skippedLoad", "0") + ",file");
            continue;
        }
        int bx0, by0, bx1, by1;
        rawBoundsForFrame(ff.warp, job, frameRaw.w, frameRaw.h, bx0, by0, bx1, by1);
        const double gateScale = std::max(0.035, ff.noiseSigma * 3.0);
        for (int y = by0; y < by1; ++y) {
            for (int x = bx0; x < bx1; ++x) {
                int color = cfaColor(cal.cfa, x, y);
                float v = rawNormalizedAt(frameRaw, cal, x, y);
                double qgx = (x - 0.5) * 0.5;
                double qgy = (y - 0.5) * 0.5;
                double pgx, pgy;
                ff.warp.invertPoint(qgx, qgy, pgx, pgy);
                double refX = 2.0 * pgx + 0.5;
                double refY = 2.0 * pgy + 0.5;
                double u = (refX - cropOriginX) * geo.sx - 0.5;
                double vv = (refY - cropOriginY) * geo.sy - 0.5;
                if (u < -1.0 || vv < -1.0 || u >= outW || vv >= outH) continue;
                float tw = 1.0f;
                if (ff.warp.flow.valid) {
                    double dx, dy, wgt;
                    ff.warp.flow.sample(pgx, pgy, dx, dy, wgt);
                    tw = (float)wgt;
                }
                if (tw <= 0.02f) continue;
                float gate = 1.0f;
                if (!ff.isReference) {
                    float expected = sampleRawChannelNorm(refRaw, cal.cfa, cal.black[color], cal.white, color,
                                                          refX, refY);
                    gate = outlierGate(std::fabs((double)v - expected) / gateScale);
                }
                float wt = (float)(ff.weight * tw * gate);
                if (wt <= 8e-4f) continue;
                float val = v * (float)cal.wb[color] * wt;
                int x0h = (int)std::floor(u);
                int y0h = (int)std::floor(vv);
                float fx = (float)(u - x0h);
                float fy = (float)(vv - y0h);
                for (int hy = 0; hy < 2; ++hy) {
                    int iy = y0h + hy;
                    if (iy < 0 || iy >= outH) continue;
                    float wy = hy ? fy : (1.0f - fy);
                    for (int hx = 0; hx < 2; ++hx) {
                        int ix = x0h + hx;
                        if (ix < 0 || ix >= outW) continue;
                        float bil = (hx ? fx : (1.0f - fx)) * wy;
                        if (bil <= 1e-5f) continue;
                        size_t idx = (size_t)iy * outW + ix;
                        if (color == 0) {
                            accR[idx] += val * bil;
                            addFixedWeight(wR[idx], wt * bil * kFixedWeightScale);
                        } else if (color == 1) {
                            accG[idx] += val * bil;
                            addFixedWeight(wG[idx], wt * bil * kFixedWeightScale);
                        } else {
                            accB[idx] += val * bil;
                            addFixedWeight(wB[idx], wt * bil * kFixedWeightScale);
                        }
                    }
                }
            }
        }
        reportProgress(progress, "Reconstructing pixels", 0.10f + 0.30f * (float)(fi + 1) / frames.size());
    }

    // Coverage diagnostics.
    long long covered = 0, dense = 0;
    for (size_t i = 0; i < n; ++i) {
        if (wG[i] >= 128) ++covered;
        if (wG[i] >= 768) ++dense;
    }
    diag.add("fusion.coverage", (double)covered / (double)n);
    diag.add("fusion.denseCoverage", (double)dense / (double)n);

    // Fallback green from the reference frame at every HR position (WB linear units).
    FloatImage fallbackG(outW, outH, 0.0f);
    for (int v = 0; v < outH; ++v) {
        double refY = cropOriginY + (v + 0.5) / geo.sy;
        for (int u = 0; u < outW; ++u) {
            double refX = cropOriginX + (u + 0.5) / geo.sx;
            fallbackG.at(u, v) = sampleRawChannelNorm(refRaw, cal.cfa, cal.black[1], cal.white, 1, refX, refY) *
                                 (float)cal.wb[1];
        }
    }

    reportProgress(progress, "Guiding channel reconstruction", 0.42f);
    // Green channel: data = normalized fused green, weight = wG/1024.
    for (size_t i = 0; i < n; ++i) {
        float wg = wG[i] / kFixedWeightScale;
        if (wg > 1e-4f) accG[i] /= wg;
        else accG[i] = fallbackG.data[i];
    }
    FloatImage guideG(outW, outH);
    for (size_t i = 0; i < n; ++i) {
        float wg = wG[i] / kFixedWeightScale;
        guideG.data[i] = wg > 0.20f ? accG[i] : fallbackG.data[i];
    }
    FloatImage guideG01 = normalizeGuide01(guideG);
    FloatImage outG = fallbackG;
    solveGuided(accG, wG, guideG01, outG);
    // Move solved green into accG and release data/guide buffers.
    accG.swap(outG.data);
    {
        FloatImage tmp;
        tmp.data.swap(outG.data);
    }
    guideG = FloatImage();
    guideG01 = FloatImage();
    fallbackG = FloatImage();

    // Build guide edge fields from the reconstructed green once and reuse for R and B.
    FloatImage greenGuide01 = normalizeGuide01(FloatImage(outW, outH));
    for (size_t i = 0; i < n; ++i) greenGuide01.data[i] = accG[i];
    greenGuide01 = normalizeGuide01(greenGuide01);

    auto solveColor = [&](std::vector<float>& acc, const std::vector<uint16_t>& wFixed, int channel) {
        for (size_t i = 0; i < n; ++i) {
            float wc = wFixed[i] / kFixedWeightScale;
            if (wc > 1e-4f) acc[i] = acc[i] / wc - accG[i];
            else acc[i] = 0.0f;
        }
        // Reference-anchored colour-difference prior at every HR pixel (WB-linear, pre-CCM).
        // It initialises and fills pixels no burst frame sampled, so colour stays faithful to the
        // reference rather than bleeding across edges or defaulting to neutral grey.
        FloatImage diff(outW, outH, 0.0f);
        for (int v = 0; v < outH; ++v) {
            double refY = cropOriginY + (v + 0.5) / geo.sy;
            for (int u = 0; u < outW; ++u) {
                double refX = cropOriginX + (u + 0.5) / geo.sx;
                float g = sampleRawChannelNorm(refRaw, cal.cfa, cal.black[1], cal.white, 1, refX, refY) *
                          (float)cal.wb[1];
                float c = sampleRawChannelNorm(refRaw, cal.cfa, cal.black[channel], cal.white, channel,
                                               refX, refY) * (float)cal.wb[channel];
                diff.at(u, v) = c - g;
            }
        }
        solveGuided(acc, wFixed, greenGuide01, diff);
        for (size_t i = 0; i < n; ++i) {
            float v = accG[i] + diff.data[i];
            // Allow slight negative values for the CCM, but prevent runaway extrapolation.
            acc[i] = std::max(-0.25f * std::max(0.05f, accG[i]), std::min(2.0f, v));
        }
    };
    reportProgress(progress, "Propagating colour detail", 0.55f);
    solveColor(accR, wR, 0);
    solveColor(accB, wB, 2);
    reportProgress(progress, "Propagating colour detail", 0.70f);

    wR.clear(); wG.clear(); wB.clear();
    wR.shrink_to_fit(); wG.shrink_to_fit(); wB.shrink_to_fit();

    // Apply colour matrix and collect luminance samples for exposure.
    std::vector<float> lumas;
    lumas.reserve(8192);
    double linSum[3] = {0.0, 0.0, 0.0};
    for (size_t i = 0; i < n; ++i) {
        float rgb[3] = {accR[i], accG[i], accB[i]};
        applyCcm(cal, rgb);
        accR[i] = rgb[0];
        accG[i] = rgb[1];
        accB[i] = rgb[2];
        linSum[0] += rgb[0];
        linSum[1] += rgb[1];
        linSum[2] += rgb[2];
        if ((i & 7) == 0) {
            float l = 0.2126f * rgb[0] + 0.7152f * rgb[1] + 0.0722f * rgb[2];
            if (std::isfinite(l) && l > 0.0f) lumas.push_back(l);
        }
    }
    float p995 = computeP99_5(lumas);
    // Use the same exposure/tone scale as the original baseline when supplied, so comparison
    // between original, reconstruction and final is not confounded by different brightness.
    float gain = fixedToneGain > 0.0f ? clampScaleGain(fixedToneGain)
                                      : clampScaleGain(0.82f / std::max(1e-4f, p995));
    diag.add("tone.gain", gain);
    {
        double sum = 0.0;
        long long cnt = 0;
        for (size_t i = 0; i < n; i += 64) {
            sum += 0.2126f * accR[i] + 0.7152f * accG[i] + 0.0722f * accB[i];
            ++cnt;
        }
        diag.add("debug.reconLinearMean", cnt ? sum / cnt : 0.0, 6);
        diag.add("debug.lumaP995", p995, 6);
        if (n > 0) {
            diag.add("debug.reconPreR", linSum[0] / n, 6);
            diag.add("debug.reconPreG", linSum[1] / n, 6);
            diag.add("debug.reconPreB", linSum[2] / n, 6);
        }
    }

    reportProgress(progress, "Rendering photograph", 0.78f);
    RgbaImage img(outW, outH);
    double outSum[3] = {0.0, 0.0, 0.0};
    for (size_t i = 0; i < n; ++i) {
        float r = toneCurveSrgb(accR[i], gain);
        float g = toneCurveSrgb(accG[i], gain);
        float b = toneCurveSrgb(accB[i], gain);
        outSum[0] += clamp01(r);
        outSum[1] += clamp01(g);
        outSum[2] += clamp01(b);
        writePixelRgb(img, i, r, g, b);
    }
    if (n > 0) {
        diag.add("debug.reconOutR", outSum[0] / n, 6);
        diag.add("debug.reconOutG", outSum[1] / n, 6);
        diag.add("debug.reconOutB", outSum[2] / n, 6);
    }
    accR.clear(); accR.shrink_to_fit();
    accG.clear(); accG.shrink_to_fit();
    accB.clear(); accB.shrink_to_fit();

    finishRawRgba(img, cal, mode);
    reportProgress(progress, "Rendering photograph", 0.88f);
    return writeRgba(outPath, img);
}

bool fuseYuv(const Job& job, const YuvFrameData& refYuv, const FloatImage& refGuide,
             const OutputGeometry& geo, const std::vector<FusionFrame>& frames, int refFusionIndex,
             const std::string& outPath, const std::string& mode, Diag& diag, const ProgressFn& progress) {
    (void)refFusionIndex;
    if (frames.empty()) return false;
    const int outW = geo.outW, outH = geo.outH;
    const size_t n = (size_t)outW * outH;
    const int outWc = std::max(1, outW / 2);
    const int outHc = std::max(1, outH / 2);
    const size_t nc = (size_t)outWc * outHc;
    const double cropOriginX = job.cropX - 0.5;
    const double cropOriginY = job.cropY - 0.5;

    std::vector<float> accY(n, 0.0f), accU(nc, 0.0f), accV(nc, 0.0f);
    std::vector<uint16_t> wY(n, 0), wC(nc, 0);

    for (size_t fi = 0; fi < frames.size(); ++fi) {
        const FusionFrame& ff = frames[fi];
        const JobFrame& spec = job.frames[ff.jobIndex];
        YuvFrameData frameYuv;
        if (!loadYuvFrame(spec.file, spec.width, spec.height, frameYuv)) {
            diag.add("fusion.skippedLoad", diag.get("fusion.skippedLoad", "0") + ",file");
            continue;
        }
        int bx0, by0, bx1, by1;
        yuvBoundsForFrame(ff.warp, job, frameYuv.w, frameYuv.h, bx0, by0, bx1, by1);
        const double gateScaleY = std::max(0.03, ff.noiseSigma * 3.0);
        const double gateScaleC = std::max(0.05, ff.noiseSigma * 5.0);

        // Luma splat.
        for (int y = by0; y < by1; ++y) {
            for (int x = bx0; x < bx1; ++x) {
                float v = frameYuv.y[(size_t)y * frameYuv.w + x] / 255.0f;
                double pgx, pgy;
                ff.warp.invertPoint(x, y, pgx, pgy);
                double u = (pgx - cropOriginX) * geo.sx - 0.5;
                double vv = (pgy - cropOriginY) * geo.sy - 0.5;
                if (u < -1.0 || vv < -1.0 || u >= outW || vv >= outH) continue;
                float tw = 1.0f;
                if (ff.warp.flow.valid) {
                    double dx, dy, wgt;
                    ff.warp.flow.sample(pgx, pgy, dx, dy, wgt);
                    tw = (float)wgt;
                }
                if (tw <= 0.02f) continue;
                float gate = 1.0f;
                if (!ff.isReference) {
                    float expected = sampleBilinear(refGuide, (float)pgx, (float)pgy, true);
                    gate = outlierGate(std::fabs((double)v - expected) / gateScaleY);
                }
                float wt = (float)(ff.weight * tw * gate);
                if (wt <= 8e-4f) continue;
                float val = v * wt;
                int x0h = (int)std::floor(u);
                int y0h = (int)std::floor(vv);
                float fx = (float)(u - x0h);
                float fy = (float)(vv - y0h);
                for (int hy = 0; hy < 2; ++hy) {
                    int iy = y0h + hy;
                    if (iy < 0 || iy >= outH) continue;
                    float wy = hy ? fy : (1.0f - fy);
                    for (int hx = 0; hx < 2; ++hx) {
                        int ix = x0h + hx;
                        if (ix < 0 || ix >= outW) continue;
                        float bil = (hx ? fx : (1.0f - fx)) * wy;
                        if (bil <= 1e-5f) continue;
                        size_t idx = (size_t)iy * outW + ix;
                        accY[idx] += val * bil;
                        addFixedWeight(wY[idx], wt * bil * kFixedWeightScale);
                    }
                }
            }
        }

        // Chroma splat on the half-resolution chroma grid.
        int cx0 = std::max(0, bx0 / 2 - 2), cy0 = std::max(0, by0 / 2 - 2);
        int cx1 = std::min(frameYuv.w / 2, bx1 / 2 + 3), cy1 = std::min(frameYuv.h / 2, by1 / 2 + 3);
        int cw = frameYuv.w / 2;
        for (int cy = cy0; cy < cy1; ++cy) {
            for (int cx = cx0; cx < cx1; ++cx) {
                double fullX = cx * 2.0 + 0.5;
                double fullY = cy * 2.0 + 0.5;
                double pgx, pgy;
                ff.warp.invertPoint(fullX, fullY, pgx, pgy);
                double uc = (pgx - cropOriginX) * (geo.sx * 0.5) - 0.5;
                double vc = (pgy - cropOriginY) * (geo.sy * 0.5) - 0.5;
                if (uc < -1.0 || vc < -1.0 || uc >= outWc || vc >= outHc) continue;
                float tw = 1.0f;
                if (ff.warp.flow.valid) {
                    double dx, dy, wgt;
                    ff.warp.flow.sample(pgx, pgy, dx, dy, wgt);
                    tw = (float)wgt;
                }
                if (tw <= 0.02f) continue;
                size_t cidx = (size_t)cy * cw + cx;
                float uVal = frameYuv.u[cidx] / 255.0f;
                float vVal = frameYuv.v[cidx] / 255.0f;
                float gate = 1.0f;
                if (!ff.isReference) {
                    float eu, ev;
                    sampleYuvChroma(refYuv, pgx, pgy, eu, ev);
                    double qu = std::fabs((double)uVal - eu) / gateScaleC;
                    double qv = std::fabs((double)vVal - ev) / gateScaleC;
                    gate = outlierGateSq(qu * qu + qv * qv);
                }
                float wt = (float)(ff.weight * tw * gate);
                if (wt <= 8e-4f) continue;
                int x0h = (int)std::floor(uc);
                int y0h = (int)std::floor(vc);
                float fx = (float)(uc - x0h);
                float fy = (float)(vc - y0h);
                for (int hy = 0; hy < 2; ++hy) {
                    int iy = y0h + hy;
                    if (iy < 0 || iy >= outHc) continue;
                    float wy = hy ? fy : (1.0f - fy);
                    for (int hx = 0; hx < 2; ++hx) {
                        int ix = x0h + hx;
                        if (ix < 0 || ix >= outWc) continue;
                        float bil = (hx ? fx : (1.0f - fx)) * wy;
                        if (bil <= 1e-5f) continue;
                        size_t idx = (size_t)iy * outWc + ix;
                        accU[idx] += uVal * wt * bil;
                        accV[idx] += vVal * wt * bil;
                        addFixedWeight(wC[idx], wt * bil * kFixedWeightScale);
                    }
                }
            }
        }
        reportProgress(progress, "Reconstructing pixels", 0.10f + 0.30f * (float)(fi + 1) / frames.size());
    }

    long long covered = 0, dense = 0;
    for (size_t i = 0; i < n; ++i) {
        if (wY[i] >= 128) ++covered;
        if (wY[i] >= 768) ++dense;
    }
    diag.add("fusion.coverage", (double)covered / (double)n);
    diag.add("fusion.denseCoverage", (double)dense / (double)n);

    // Fallback luma from the reference frame at HR.
    FloatImage fallbackY(outW, outH, 0.0f);
    for (int v = 0; v < outH; ++v) {
        double refY = cropOriginY + (v + 0.5) / geo.sy;
        for (int u = 0; u < outW; ++u) {
            double refX = cropOriginX + (u + 0.5) / geo.sx;
            fallbackY.at(u, v) = sampleBilinear(refGuide, (float)refX, (float)refY, true);
        }
    }
    reportProgress(progress, "Guiding luma reconstruction", 0.42f);
    for (size_t i = 0; i < n; ++i) {
        float wy = wY[i] / kFixedWeightScale;
        if (wy > 1e-4f) accY[i] /= wy;
        else accY[i] = fallbackY.data[i];
    }
    FloatImage guideY(outW, outH);
    for (size_t i = 0; i < n; ++i) {
        float wy = wY[i] / kFixedWeightScale;
        guideY.data[i] = wy > 0.20f ? accY[i] : fallbackY.data[i];
    }
    FloatImage guideY01 = normalizeGuide01(guideY);
    FloatImage outY = fallbackY;
    solveGuided(accY, wY, guideY01, outY);
    accY.swap(outY.data);
    guideY = FloatImage();
    guideY01 = FloatImage();
    fallbackY = FloatImage();
    wY.clear();
    wY.shrink_to_fit();

    // Iterative back-projection: re-assert every reliable observed frame sample against the
    // current HR estimate. This recovers high-frequency content that the wide bilinear splat
    // kernel and edge-preserving regulariser attenuate, using only real observed samples
    // (outliers are gated against the reference and down-weighted by tile confidence).
    for (int iter = 0; iter < 3; ++iter) {
        std::vector<float> delta(n, 0.0f);
        std::vector<float> deltaW(n, 0.0f);
        for (size_t fi = 0; fi < frames.size(); ++fi) {
            const FusionFrame& ff = frames[fi];
            const JobFrame& spec = job.frames[ff.jobIndex];
            YuvFrameData frameYuv;
            if (!loadYuvFrame(spec.file, spec.width, spec.height, frameYuv)) continue;
            int bx0, by0, bx1, by1;
            yuvBoundsForFrame(ff.warp, job, frameYuv.w, frameYuv.h, bx0, by0, bx1, by1);
            const double gateScaleY = std::max(0.03, ff.noiseSigma * 3.0);
            for (int y = by0; y < by1; ++y) {
                for (int x = bx0; x < bx1; ++x) {
                    double pgx, pgy;
                    ff.warp.invertPoint(x, y, pgx, pgy);
                    double u = (pgx - cropOriginX) * geo.sx - 0.5;
                    double vv = (pgy - cropOriginY) * geo.sy - 0.5;
                    if (u < -1.0 || vv < -1.0 || u >= outW || vv >= outH) continue;
                    float tw = 1.0f;
                    if (ff.warp.flow.valid) {
                        double dx, dy, wgt;
                        ff.warp.flow.sample(pgx, pgy, dx, dy, wgt);
                        tw = (float)wgt;
                    }
                    if (tw <= 0.02f) continue;
                    float observed = frameYuv.y[(size_t)y * frameYuv.w + x] / 255.0f;
                    float gate = 1.0f;
                    if (!ff.isReference) {
                        float expected = sampleBilinear(refGuide, (float)pgx, (float)pgy, true);
                        gate = outlierGate(std::fabs((double)observed - expected) / gateScaleY);
                    }
                    float wt = (float)(ff.weight * tw * gate);
                    if (wt <= 8e-4f) continue;
                    float predicted = sampleVectorBilinear(accY, outW, outH, (float)u, (float)vv);
                    float residual = std::max(-0.20f, std::min(0.20f, observed - predicted));
                    int x0h = (int)std::floor(u);
                    int y0h = (int)std::floor(vv);
                    float fx = (float)(u - x0h);
                    float fy = (float)(vv - y0h);
                    for (int hy = 0; hy < 2; ++hy) {
                        int iy = y0h + hy;
                        if (iy < 0 || iy >= outH) continue;
                        float wy = hy ? fy : (1.0f - fy);
                        for (int hx = 0; hx < 2; ++hx) {
                            int ix = x0h + hx;
                            if (ix < 0 || ix >= outW) continue;
                            float bil = (hx ? fx : (1.0f - fx)) * wy;
                            if (bil <= 1e-5f) continue;
                            size_t idx = (size_t)iy * outW + ix;
                            delta[idx] += residual * wt * bil;
                            deltaW[idx] += wt * bil;
                        }
                    }
                }
            }
        }
        const float beta = 0.55f;
        for (size_t i = 0; i < n; ++i) {
            if (deltaW[i] > 1e-4f) {
                accY[i] = std::max(0.0f, std::min(1.0f, accY[i] + beta * delta[i] / deltaW[i]));
            }
        }
        reportProgress(progress, "Refining with observed samples", 0.55f + 0.05f * (iter + 1));
    }

    // Chroma fill and guided upsample.
    reportProgress(progress, "Upsampling colour", 0.60f);
    FloatImage Uc(outWc, outHc, 0.5f), Vc(outWc, outHc, 0.5f);
    std::vector<uint8_t> hasChroma(nc, 0);
    for (size_t i = 0; i < nc; ++i) {
        float wc = wC[i] / kFixedWeightScale;
        if (wc > 1e-3f) {
            Uc.data[i] = std::max(0.0f, std::min(1.0f, accU[i] / wc));
            Vc.data[i] = std::max(0.0f, std::min(1.0f, accV[i] / wc));
            hasChroma[i] = 1;
        }
    }
    fillChromaHoles(Uc, hasChroma);
    fillChromaHoles(Vc, hasChroma);
    accU.clear(); accU.shrink_to_fit();
    accV.clear(); accV.shrink_to_fit();
    wC.clear(); wC.shrink_to_fit();

    FloatImage guideC(outWc, outHc, 0.0f);
    for (int y = 0; y < outHc; ++y) {
        for (int x = 0; x < outWc; ++x) {
            int x0 = std::min(outW - 1, x * 2), x1 = std::min(outW - 1, x * 2 + 1);
            int y0 = std::min(outH - 1, y * 2), y1 = std::min(outH - 1, y * 2 + 1);
            guideC.at(x, y) = 0.25f * (accY[(size_t)y0 * outW + x0] + accY[(size_t)y0 * outW + x1] +
                                       accY[(size_t)y1 * outW + x0] + accY[(size_t)y1 * outW + x1]);
        }
    }
    FloatImage guideHr(outW, outH);
    for (size_t i = 0; i < n; ++i) guideHr.data[i] = std::max(0.0f, std::min(1.0f, accY[i]));
    FloatImage Uout = guidedUpsample(guideC, Uc, guideHr, outW, outH);
    FloatImage Vout = guidedUpsample(guideC, Vc, guideHr, outW, outH);

    reportProgress(progress, "Rendering photograph", 0.80f);
    RgbaImage img(outW, outH);
    for (size_t i = 0; i < n; ++i) {
        float y = std::max(0.0f, std::min(1.0f, accY[i]));
        float rgb[3];
        yuvToRgb601(y, Uout.data[i], Vout.data[i], rgb);
        writePixelRgb(img, i, rgb[0], rgb[1], rgb[2]);
    }
    accY.clear(); accY.shrink_to_fit();
    if (mode == "moon") applyRestrainedLunarContrast(img, 0.16f);
    reportProgress(progress, "Rendering photograph", 0.88f);
    return writeRgba(outPath, img);
}

void applyRestrainedLunarContrast(RgbaImage& img, float strength) {
    const int w = img.w, h = img.h;
    if (w < 8 || h < 8 || strength <= 0.0f) return;
    FloatImage luma(w, h);
    for (size_t i = 0; i < (size_t)w * h; ++i) luma.data[i] = pixelLuma(img, i);
    int radius = std::max(2, std::min(w, h) / 64);
    FloatImage blur = makeBoxFilter(luma, radius);
    for (size_t i = 0; i < (size_t)w * h; ++i) {
        float delta = (luma.data[i] - blur.data[i]) * strength;
        float add = std::max(-0.08f, std::min(0.08f, delta)) * 255.0f;
        for (int c = 0; c < 3; ++c) {
            float v = img.data[i * 4 + c] + add;
            img.data[i * 4 + c] = (uint8_t)std::lround(std::max(0.0f, std::min(255.0f, v)));
        }
    }
}

} // namespace dz
