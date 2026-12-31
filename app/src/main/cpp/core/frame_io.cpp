#include "frame_io.h"

#include <cstring>
#include <fstream>

namespace dz {

namespace {

inline float normalizeRawValue(uint16_t v, double black, double white) {
    double range = white - black;
    if (!(range > 1.0)) range = 1.0;
    double x = ((double)v - black) / range;
    if (!(x > 0.0)) return 0.0f;
    if (x > 1.0) return 1.0f;
    return (float)x;
}

int channelParityCount(int cfa, int channel, int parities[2][2]) {
    int n = 0;
    for (int py = 0; py < 2; ++py) {
        for (int px = 0; px < 2; ++px) {
            if (cfaColor(cfa, px, py) == channel) {
                if (n < 2) {
                    parities[n][0] = px;
                    parities[n][1] = py;
                }
                ++n;
            }
        }
    }
    return n;
}

float sampleChannelParity(const RawFrameData& raw, int cfa, double black, double white, int pxParity,
                          int pyParity, double px, double py) {
    int maxCellX = (raw.w - 1 - pxParity) / 2;
    int maxCellY = (raw.h - 1 - pyParity) / 2;
    if (maxCellX < 0 || maxCellY < 0) return 0.0f;
    double cx = (px - pxParity) * 0.5;
    double cy = (py - pyParity) * 0.5;
    cx = std::max(0.0, std::min((double)maxCellX, cx));
    cy = std::max(0.0, std::min((double)maxCellY, cy));
    int x0 = (int)std::floor(cx);
    int y0 = (int)std::floor(cy);
    int x1 = std::min(x0 + 1, maxCellX);
    int y1 = std::min(y0 + 1, maxCellY);
    float fx = (float)(cx - x0);
    float fy = (float)(cy - y0);
    auto valueAt = [&](int cellX, int cellY) {
        int rx = std::max(0, std::min(raw.w - 1, cellX * 2 + pxParity));
        int ry = std::max(0, std::min(raw.h - 1, cellY * 2 + pyParity));
        return normalizeRawValue(raw.pixels[(size_t)ry * raw.w + rx], black, white);
    };
    float v00 = valueAt(x0, y0);
    float v10 = valueAt(x1, y0);
    float v01 = valueAt(x0, y1);
    float v11 = valueAt(x1, y1);
    float top = v00 + (v10 - v00) * fx;
    float bot = v01 + (v11 - v01) * fx;
    return top + (bot - top) * fy;
}

} // namespace

bool loadRawFrame(const std::string& path, int w, int h, RawFrameData& out) {
    if (w <= 0 || h <= 0) return false;
    out.w = w;
    out.h = h;
    size_t count = (size_t)w * h;
    out.pixels.resize(count);
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    in.read(reinterpret_cast<char*>(out.pixels.data()), (std::streamsize)(count * sizeof(uint16_t)));
    return in.gcount() == (std::streamsize)(count * sizeof(uint16_t));
}

bool loadYuvFrame(const std::string& path, int w, int h, YuvFrameData& out) {
    if (w <= 0 || h <= 0 || (w & 1) || (h & 1)) return false;
    out.w = w;
    out.h = h;
    size_t yCount = (size_t)w * h;
    size_t cCount = (size_t)(w / 2) * (h / 2);
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    out.y.resize(yCount);
    out.u.resize(cCount);
    out.v.resize(cCount);
    in.read(reinterpret_cast<char*>(out.y.data()), (std::streamsize)yCount);
    if (in.gcount() != (std::streamsize)yCount) return false;
    in.read(reinterpret_cast<char*>(out.u.data()), (std::streamsize)cCount);
    if (in.gcount() != (std::streamsize)cCount) return false;
    in.read(reinterpret_cast<char*>(out.v.data()), (std::streamsize)cCount);
    return in.gcount() == (std::streamsize)cCount;
}

bool extractRawGuide(const RawFrameData& raw, const RawCalibration& cal, FloatImage& guide) {
    int gw = raw.w / 2;
    int gh = raw.h / 2;
    if (gw < 4 || gh < 4) return false;
    int par[2][2];
    int np = channelParityCount(cal.cfa, 1, par);
    if (np <= 0) return false;
    guide = FloatImage(gw, gh, 0.0f);
    for (int gy = 0; gy < gh; ++gy) {
        for (int gx = 0; gx < gw; ++gx) {
            double sum = 0.0;
            for (int k = 0; k < np && k < 2; ++k) {
                int rx = gx * 2 + par[k][0];
                int ry = gy * 2 + par[k][1];
                sum += normalizeRawValue(raw.pixels[(size_t)ry * raw.w + rx], cal.black[1], cal.white);
            }
            guide.at(gx, gy) = (float)(sum / std::min(np, 2));
        }
    }
    return true;
}

FloatImage extractYuvGuide(const YuvFrameData& yuv) {
    FloatImage guide(yuv.w, yuv.h, 0.0f);
    float inv = 1.0f / 255.0f;
    for (size_t i = 0; i < yuv.y.size(); ++i) guide.data[i] = yuv.y[i] * inv;
    return guide;
}

float sampleRawChannelNorm(const RawFrameData& raw, int cfa, double black, double white, int channel,
                           double px, double py) {
    int par[2][2];
    int np = channelParityCount(cfa, channel, par);
    if (np <= 0) return 0.0f;
    if (np == 1) return sampleChannelParity(raw, cfa, black, white, par[0][0], par[0][1], px, py);
    float a = sampleChannelParity(raw, cfa, black, white, par[0][0], par[0][1], px, py);
    float b = sampleChannelParity(raw, cfa, black, white, par[1][0], par[1][1], px, py);
    return 0.5f * (a + b);
}

float sampleRawChannel(const RawFrameData& raw, const RawCalibration& cal, int channel, double px, double py) {
    return sampleRawChannelNorm(raw, cal.cfa, cal.black[channel], cal.white, channel, px, py);
}

float rawNormalizedAt(const RawFrameData& raw, const RawCalibration& cal, int x, int y) {
    x = std::max(0, std::min(raw.w - 1, x));
    y = std::max(0, std::min(raw.h - 1, y));
    int c = cfaColor(cal.cfa, x, y);
    return normalizeRawValue(raw.pixels[(size_t)y * raw.w + x], cal.black[c], cal.white);
}

void sampleRawDemosaicLinear(const RawFrameData& raw, const RawCalibration& cal, double px, double py,
                             float rgb[3]) {
    for (int c = 0; c < 3; ++c) {
        float v = sampleRawChannel(raw, cal, c, px, py);
        rgb[c] = v * (float)cal.wb[c];
    }
}

void sampleYuvChroma(const YuvFrameData& yuv, double px, double py, float& u, float& v) {
    int cw = yuv.w / 2;
    int ch = yuv.h / 2;
    double cx = (px - 0.5) * 0.5;
    double cy = (py - 0.5) * 0.5;
    cx = std::max(0.0, std::min((double)cw - 1.0, cx));
    cy = std::max(0.0, std::min((double)ch - 1.0, cy));
    int x0 = (int)std::floor(cx);
    int y0 = (int)std::floor(cy);
    int x1 = std::min(x0 + 1, cw - 1);
    int y1 = std::min(y0 + 1, ch - 1);
    float fx = (float)(cx - x0);
    float fy = (float)(cy - y0);
    auto bil = [&](const std::vector<uint8_t>& plane) {
        float a = plane[(size_t)y0 * cw + x0];
        float b = plane[(size_t)y0 * cw + x1];
        float c = plane[(size_t)y1 * cw + x0];
        float d = plane[(size_t)y1 * cw + x1];
        float top = a + (b - a) * fx;
        float bot = c + (d - c) * fx;
        return (top + (bot - top) * fy) / 255.0f;
    };
    u = bil(yuv.u);
    v = bil(yuv.v);
}

void sampleYuvRgb(const YuvFrameData& yuv, double px, double py, float rgb[3]) {
    double x = std::max(0.0, std::min((double)yuv.w - 1.0, px));
    double y = std::max(0.0, std::min((double)yuv.h - 1.0, py));
    int x0 = (int)std::floor(x);
    int y0 = (int)std::floor(y);
    int x1 = std::min(x0 + 1, yuv.w - 1);
    int y1 = std::min(y0 + 1, yuv.h - 1);
    float fx = (float)(x - x0);
    float fy = (float)(y - y0);
    auto bilY = [&](int xx, int yy) { return yuv.y[(size_t)yy * yuv.w + xx] / 255.0f; };
    float top = bilY(x0, y0) + (bilY(x1, y0) - bilY(x0, y0)) * fx;
    float bot = bilY(x0, y1) + (bilY(x1, y1) - bilY(x0, y1)) * fx;
    float yy = top + (bot - top) * fy;
    float u, v;
    sampleYuvChroma(yuv, x, y, u, v);
    yuvToRgb601(yy, u, v, rgb);
}

void computeGrayWorldGains(const RawFrameData& raw, RawCalibration& cal) {
    double sums[3] = {0, 0, 0};
    long long counts[3] = {0, 0, 0};
    int step = std::max(1, std::min(raw.w, raw.h) / 512);
    for (int y = 0; y < raw.h; y += step) {
        for (int x = 0; x < raw.w; x += step) {
            int c = cfaColor(cal.cfa, x, y);
            float v = normalizeRawValue(raw.pixels[(size_t)y * raw.w + x], cal.black[c], cal.white);
            if (v > 0.02f && v < 0.95f) {
                sums[c] += v;
                ++counts[c];
            }
        }
    }
    if (counts[0] < 100 || counts[1] < 100 || counts[2] < 100) {
        cal.wb[0] = cal.wb[1] = cal.wb[2] = 1.0;
        return;
    }
    double means[3] = {sums[0] / counts[0], sums[1] / counts[1], sums[2] / counts[2]};
    double g = std::max(1e-6, means[1]);
    for (int c = 0; c < 3; ++c) {
        double gain = g / std::max(1e-6, means[c]);
        cal.wb[c] = std::max(0.25, std::min(4.0, gain));
    }
}

void sanitizeCalibration(const RawFrameData& raw, RawCalibration& cal) {
    if (cal.cfa < 0 || cal.cfa > 3) cal.cfa = 0;
    auto saneNum = [](double v) { return std::isfinite(v); };
    if (!(saneNum(cal.white) && cal.white > 1.0)) cal.white = 65535.0;
    for (int c = 0; c < 3; ++c) {
        if (!saneNum(cal.black[c]) || cal.black[c] < 0.0 || cal.black[c] >= cal.white) cal.black[c] = 0.0;
    }
    bool wbOk = true;
    for (int c = 0; c < 3; ++c) {
        if (!saneNum(cal.wb[c]) || cal.wb[c] < 0.1 || cal.wb[c] > 8.0) wbOk = false;
    }
    if (!wbOk) {
        computeGrayWorldGains(raw, cal);
    }
    double det = cal.ccm[0] * (cal.ccm[4] * cal.ccm[8] - cal.ccm[5] * cal.ccm[7]) -
                 cal.ccm[1] * (cal.ccm[3] * cal.ccm[8] - cal.ccm[5] * cal.ccm[6]) +
                 cal.ccm[2] * (cal.ccm[3] * cal.ccm[7] - cal.ccm[4] * cal.ccm[6]);
    bool ccmOk = std::isfinite(det) && std::fabs(det) > 1e-4;
    if (ccmOk) {
        for (double v : cal.ccm) {
            if (!std::isfinite(v) || std::fabs(v) > 6.0) ccmOk = false;
        }
    }
    if (!ccmOk) {
        for (int i = 0; i < 9; ++i) cal.ccm[i] = (i % 4 == 0) ? 1.0 : 0.0;
    }
}

} // namespace dz
