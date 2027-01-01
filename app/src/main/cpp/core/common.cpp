#include "common.h"

#include <cstdio>
#include <cstring>
#include <fstream>
#include <iomanip>
#include <sstream>

namespace dz {

void Diag::add(const std::string& key, double value, int precision) {
    add(key, formatDouble(value, precision));
}

void Diag::add(const std::string& key, int value) {
    add(key, std::to_string(value));
}

std::string Diag::get(const std::string& key, const std::string& fallback) const {
    for (const auto& kv : items) {
        if (kv.first == key) return kv.second;
    }
    return fallback;
}

bool Diag::write(const std::string& path) const {
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    if (!out) return false;
    for (const auto& kv : items) {
        out << kv.first << "=" << kv.second << "\n";
    }
    return static_cast<bool>(out);
}

void reportProgress(const ProgressFn& fn, const std::string& stage, float fraction) {
    if (fn) fn(stage, std::max(0.0f, std::min(1.0f, fraction)));
}

std::string formatDouble(double value, int precision) {
    if (!std::isfinite(value)) return "nan";
    std::ostringstream oss;
    oss << std::fixed << std::setprecision(precision) << value;
    return oss.str();
}

float sampleBilinear(const FloatImage& img, float x, float y, bool clampEdges, float oob) {
    if (img.empty()) return oob;
    if (clampEdges) {
        x = std::max(0.0f, std::min((float)(img.w - 1), x));
        y = std::max(0.0f, std::min((float)(img.h - 1), y));
    } else {
        if (x < -0.5f || y < -0.5f || x > img.w - 0.5f || y > img.h - 0.5f) return oob;
        x = std::max(0.0f, std::min((float)(img.w - 1), x));
        y = std::max(0.0f, std::min((float)(img.h - 1), y));
    }
    int x0 = (int)std::floor(x);
    int y0 = (int)std::floor(y);
    float fx = x - x0;
    float fy = y - y0;
    int x1 = std::min(x0 + 1, img.w - 1);
    int y1 = std::min(y0 + 1, img.h - 1);
    x0 = std::max(0, std::min(x0, img.w - 1));
    y0 = std::max(0, std::min(y0, img.h - 1));
    float v00 = img.at(x0, y0);
    float v10 = img.at(x1, y0);
    float v01 = img.at(x0, y1);
    float v11 = img.at(x1, y1);
    float top = v00 + (v10 - v00) * fx;
    float bot = v01 + (v11 - v01) * fx;
    return top + (bot - top) * fy;
}

void sampleBilinearGrad(const FloatImage& img, float x, float y, float& value, float& gx, float& gy,
                        bool clampEdges) {
    if (img.empty()) {
        value = gx = gy = 0.0f;
        return;
    }
    if (clampEdges) {
        x = std::max(0.0f, std::min((float)(img.w - 1), x));
        y = std::max(0.0f, std::min((float)(img.h - 1), y));
    }
    int x0 = (int)std::floor(x);
    int y0 = (int)std::floor(y);
    float fx = x - x0;
    float fy = y - y0;
    int x1 = std::min(x0 + 1, img.w - 1);
    int y1 = std::min(y0 + 1, img.h - 1);
    x0 = std::max(0, std::min(x0, img.w - 1));
    y0 = std::max(0, std::min(y0, img.h - 1));
    float v00 = img.at(x0, y0);
    float v10 = img.at(x1, y0);
    float v01 = img.at(x0, y1);
    float v11 = img.at(x1, y1);
    float top = v00 + (v10 - v00) * fx;
    float bot = v01 + (v11 - v01) * fx;
    value = top + (bot - top) * fy;
    gx = (v10 - v00) * (1.0f - fy) + (v11 - v01) * fy;
    gy = (bot - top);
}

float cubicCatmullRom(float t) {
    float a = std::fabs(t);
    if (a <= 1.0f) return 1.5f * a * a * a - 2.5f * a * a + 1.0f;
    if (a < 2.0f) return -0.5f * a * a * a + 2.5f * a * a - 4.0f * a + 2.0f;
    return 0.0f;
}

float sampleBicubic(const FloatImage& img, float x, float y, bool clampEdges, float oob) {
    if (img.empty()) return oob;
    int ix = (int)std::floor(x);
    int iy = (int)std::floor(y);
    float fx = x - ix;
    float fy = y - iy;
    if (!clampEdges) {
        if (ix < 1 || iy < 1 || ix + 2 >= img.w || iy + 2 >= img.h) return oob;
    }
    float accum = 0.0f;
    float wsum = 0.0f;
    for (int j = -1; j <= 2; ++j) {
        float wy = cubicCatmullRom(fy - j);
        int sy = clampEdges ? std::max(0, std::min(img.h - 1, iy + j)) : iy + j;
        for (int i = -1; i <= 2; ++i) {
            float wx = cubicCatmullRom(fx - i);
            int sx = clampEdges ? std::max(0, std::min(img.w - 1, ix + i)) : ix + i;
            float w = wx * wy;
            accum += w * img.at(sx, sy);
            wsum += w;
        }
    }
    return wsum > 1e-8f ? accum / wsum : oob;
}

FloatImage downsample2(const FloatImage& img) {
    if (img.empty()) return {};
    int ow = std::max(1, img.w / 2);
    int oh = std::max(1, img.h / 2);
    FloatImage out(ow, oh, 0.0f);
    for (int y = 0; y < oh; ++y) {
        int sy0 = y * 2;
        int sy1 = std::min(sy0 + 1, img.h - 1);
        for (int x = 0; x < ow; ++x) {
            int sx0 = x * 2;
            int sx1 = std::min(sx0 + 1, img.w - 1);
            out.at(x, y) = 0.25f * (img.at(sx0, sy0) + img.at(sx1, sy0) + img.at(sx0, sy1) + img.at(sx1, sy1));
        }
    }
    return out;
}

FloatImage resizeBilinear(const FloatImage& img, int newW, int newH) {
    FloatImage out(std::max(1, newW), std::max(1, newH), 0.0f);
    if (img.empty()) return out;
    float sx = (float)img.w / out.w;
    float sy = (float)img.h / out.h;
    for (int y = 0; y < out.h; ++y) {
        float srcY = (y + 0.5f) * sy - 0.5f;
        for (int x = 0; x < out.w; ++x) {
            float srcX = (x + 0.5f) * sx - 0.5f;
            out.at(x, y) = sampleBilinear(img, srcX, srcY, true);
        }
    }
    return out;
}

static FloatImage boxBlur3(const FloatImage& img) {
    FloatImage out(img.w, img.h, 0.0f);
    for (int y = 0; y < img.h; ++y) {
        for (int x = 0; x < img.w; ++x) {
            float s = 0.0f;
            int n = 0;
            for (int j = -1; j <= 1; ++j) {
                int yy = y + j;
                if (yy < 0 || yy >= img.h) continue;
                for (int i = -1; i <= 1; ++i) {
                    int xx = x + i;
                    if (xx < 0 || xx >= img.w) continue;
                    s += img.at(xx, yy);
                    ++n;
                }
            }
            out.at(x, y) = n ? s / n : 0.0f;
        }
    }
    return out;
}

float sharpnessScore(const FloatImage& img) {
    if (img.w < 8 || img.h < 8) return 0.0f;
    FloatImage smooth = boxBlur3(img);
    double sum = 0.0;
    long long count = 0;
    // Subsample for speed on very large guides.
    int step = (img.w * img.h > 4'000'000) ? 2 : 1;
    for (int y = 1; y < img.h - 1; y += step) {
        for (int x = 1; x < img.w - 1; x += step) {
            float lap = 4.0f * smooth.at(x, y) - smooth.at(x - 1, y) - smooth.at(x + 1, y) -
                        smooth.at(x, y - 1) - smooth.at(x, y + 1);
            sum += std::fabs(lap);
            ++count;
        }
    }
    return count ? (float)(sum / count) : 0.0f;
}

float estimateNoiseSigma(const FloatImage& img) {
    if (img.w < 8 || img.h < 8) return 0.01f;
    FloatImage blur = boxBlur3(img);
    std::vector<float> residuals;
    residuals.reserve(4096);
    int stepX = std::max(1, img.w / 96);
    int stepY = std::max(1, img.h / 64);
    for (int y = 1; y < img.h - 1; y += stepY) {
        for (int x = 1; x < img.w - 1; x += stepX) {
            float lap = 4.0f * img.at(x, y) - img.at(x - 1, y) - img.at(x + 1, y) - img.at(x, y - 1) -
                        img.at(x, y + 1);
            residuals.push_back(std::fabs(lap) / 6.0f);
        }
    }
    if (residuals.empty()) return 0.01f;
    std::nth_element(residuals.begin(), residuals.begin() + residuals.size() / 2, residuals.end());
    float mad = residuals[residuals.size() / 2];
    (void)blur;
    // 1.4826 * MAD / sqrt(20) is the sigma of the normalized Laplacian; the 5-point stencil
    // above already divides by 6, so scale down conservatively. Clamp to a sane range.
    float sigma = mad * 1.4826f * 0.35f;
    return std::max(0.002f, std::min(0.25f, sigma));
}

void computeImageStats(const FloatImage& img, float& mean, float& clipFraction, float& darkFraction) {
    if (img.empty()) {
        mean = 0.0f;
        clipFraction = 1.0f;
        darkFraction = 1.0f;
        return;
    }
    double sum = 0.0;
    long long clip = 0, dark = 0, count = 0;
    int step = (img.w * img.h > 2'000'000) ? 2 : 1;
    for (int y = 0; y < img.h; y += step) {
        for (int x = 0; x < img.w; x += step) {
            float v = img.at(x, y);
            sum += v;
            if (v >= 0.985f) ++clip;
            if (v <= 0.01f) ++dark;
            ++count;
        }
    }
    mean = count ? (float)(sum / count) : 0.0f;
    clipFraction = count ? (float)clip / count : 1.0f;
    darkFraction = count ? (float)dark / count : 1.0f;
}

bool normalizeForAlignment(FloatImage& img) {
    if (img.empty()) return false;
    double sum = 0.0;
    long long count = 0;
    int step = (img.w * img.h > 2'000'000) ? 2 : 1;
    for (int y = 0; y < img.h; y += step) {
        for (int x = 0; x < img.w; x += step) {
            float v = img.at(x, y);
            if (std::isfinite(v)) {
                sum += v;
                ++count;
            }
        }
    }
    if (count == 0) return false;
    double mean = sum / count;
    double var = 0.0;
    for (int y = 0; y < img.h; y += step) {
        for (int x = 0; x < img.w; x += step) {
            double d = img.at(x, y) - mean;
            var += d * d;
        }
    }
    var /= count;
    if (!(var > 1e-8)) return false;
    float inv = (float)(1.0 / std::sqrt(var));
    float m = (float)mean;
    for (float& v : img.data) v = (v - m) * inv;
    return true;
}

bool writeRgba(const std::string& path, const RgbaImage& img) {
    if (img.data.size() != (size_t)img.w * img.h * 4) return false;
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    if (!out) return false;
    out.write(reinterpret_cast<const char*>(img.data.data()), (std::streamsize)img.data.size());
    return static_cast<bool>(out);
}

bool writeRgbaRotated(const std::string& path, const RgbaImage& img, int rotationDeg) {
    if (img.data.size() != (size_t)img.w * img.h * 4) return false;
    int rot = ((rotationDeg % 360) + 360) % 360;
    rot = ((rot + 45) / 90 * 90) % 360;
    if (rot == 0) return writeRgba(path, img);
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    if (!out) return false;
    const int w = img.w;
    const int h = img.h;
    const int outW = (rot == 180) ? w : h;
    const int outH = (rot == 180) ? h : w;
    std::vector<uint8_t> row((size_t)outW * 4);
    for (int oy = 0; oy < outH; ++oy) {
        for (int ox = 0; ox < outW; ++ox) {
            int sx, sy;
            if (rot == 90) {
                sx = oy;
                sy = h - 1 - ox;
            } else if (rot == 180) {
                sx = w - 1 - ox;
                sy = h - 1 - oy;
            } else {
                sx = w - 1 - oy;
                sy = ox;
            }
            const uint8_t* src = &img.data[((size_t)sy * w + sx) * 4];
            uint8_t* dst = &row[(size_t)ox * 4];
            dst[0] = src[0];
            dst[1] = src[1];
            dst[2] = src[2];
            dst[3] = src[3];
        }
        out.write(reinterpret_cast<const char*>(row.data()), (std::streamsize)row.size());
    }
    return static_cast<bool>(out);
}

bool readRgba(const std::string& path, int w, int h, std::vector<uint8_t>& out) {
    out.resize((size_t)w * h * 4);
    std::ifstream in(path, std::ios::binary);
    if (!in) return false;
    in.read(reinterpret_cast<char*>(out.data()), (std::streamsize)out.size());
    return in.gcount() == (std::streamsize)out.size();
}

bool writeRgbPpm(const std::string& path, int w, int h, const std::vector<uint8_t>& rgba) {
    if (rgba.size() != (size_t)w * h * 4) return false;
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    if (!out) return false;
    out << "P6\n" << w << " " << h << "\n255\n";
    std::vector<uint8_t> rgb((size_t)w * h * 3);
    for (size_t i = 0, j = 0; i < rgba.size(); i += 4, j += 3) {
        rgb[j] = rgba[i];
        rgb[j + 1] = rgba[i + 1];
        rgb[j + 2] = rgba[i + 2];
    }
    out.write(reinterpret_cast<const char*>(rgb.data()), (std::streamsize)rgb.size());
    return static_cast<bool>(out);
}

bool writeGrayPgm(const std::string& path, const FloatImage& img) {
    std::ofstream out(path, std::ios::binary | std::ios::trunc);
    if (!out) return false;
    out << "P5\n" << img.w << " " << img.h << "\n255\n";
    std::vector<uint8_t> row(img.w);
    for (int y = 0; y < img.h; ++y) {
        for (int x = 0; x < img.w; ++x) {
            row[x] = (uint8_t)std::lround(clamp01(img.at(x, y)) * 255.0f);
        }
        out.write(reinterpret_cast<const char*>(row.data()), row.size());
    }
    return static_cast<bool>(out);
}

bool readFileBytes(const std::string& path, std::vector<uint8_t>& out, size_t expectedMax) {
    std::ifstream in(path, std::ios::binary | std::ios::ate);
    if (!in) return false;
    std::streamoff size = in.tellg();
    if (size < 0) return false;
    if (expectedMax > 0 && (size_t)size > expectedMax) return false;
    out.resize((size_t)size);
    in.seekg(0, std::ios::beg);
    if (size > 0) in.read(reinterpret_cast<char*>(out.data()), size);
    return static_cast<bool>(in) || size == 0;
}

std::string pathJoin(const std::string& dir, const std::string& name) {
    if (dir.empty()) return name;
    if (!name.empty() && name[0] == '/') return name;
    if (dir.back() == '/') return dir + name;
    return dir + "/" + name;
}

std::string dirName(const std::string& path) {
    size_t pos = path.find_last_of('/');
    if (pos == std::string::npos) return ".";
    if (pos == 0) return "/";
    return path.substr(0, pos);
}

} // namespace dz
