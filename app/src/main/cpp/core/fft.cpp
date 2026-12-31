#include "fft.h"

#include <complex>

namespace dz {

namespace {

int nextPow2(int v) {
    int n = 1;
    while (n < v) n <<= 1;
    return n;
}

void fft1d(std::vector<std::complex<double>>& a, bool inverse) {
    int n = (int)a.size();
    for (int i = 1, j = 0; i < n; ++i) {
        int bit = n >> 1;
        for (; j & bit; bit >>= 1) j ^= bit;
        j ^= bit;
        if (i < j) std::swap(a[i], a[j]);
    }
    for (int len = 2; len <= n; len <<= 1) {
        double ang = 2.0 * kPi / len * (inverse ? 1.0 : -1.0);
        std::complex<double> wlen(std::cos(ang), std::sin(ang));
        for (int i = 0; i < n; i += len) {
            std::complex<double> w(1.0, 0.0);
            for (int j = 0; j < len / 2; ++j) {
                auto u = a[i + j];
                auto v = a[i + j + len / 2] * w;
                a[i + j] = u + v;
                a[i + j + len / 2] = u - v;
                w *= wlen;
            }
        }
    }
    if (inverse) {
        double inv = 1.0 / n;
        for (auto& x : a) x *= inv;
    }
}

void fft2d(std::vector<std::complex<double>>& a, int n, bool inverse) {
    std::vector<std::complex<double>> line(n);
    for (int y = 0; y < n; ++y) {
        for (int x = 0; x < n; ++x) line[x] = a[(size_t)y * n + x];
        fft1d(line, inverse);
        for (int x = 0; x < n; ++x) a[(size_t)y * n + x] = line[x];
    }
    for (int x = 0; x < n; ++x) {
        for (int y = 0; y < n; ++y) line[y] = a[(size_t)y * n + x];
        fft1d(line, inverse);
        for (int y = 0; y < n; ++y) a[(size_t)y * n + x] = line[y];
    }
}

void makeWindowedPcImage(const FloatImage& img, int pw, int ph, int n, std::vector<std::complex<double>>& out) {
    out.assign((size_t)n * n, std::complex<double>(0.0, 0.0));
    float sx = (float)img.w / pw;
    float sy = (float)img.h / ph;
    std::vector<double> vals((size_t)pw * ph);
    double mean = 0.0;
    for (int y = 0; y < ph; ++y) {
        float gy = (y + 0.5f) * sy - 0.5f;
        for (int x = 0; x < pw; ++x) {
            float gx = (x + 0.5f) * sx - 0.5f;
            float v = sampleBilinear(img, gx, gy, true);
            vals[(size_t)y * pw + x] = v;
            mean += v;
        }
    }
    mean /= (double)((size_t)pw * ph);
    for (int y = 0; y < ph; ++y) {
        double wy = 0.5 - 0.5 * std::cos(2.0 * kPi * (y + 0.5) / ph);
        for (int x = 0; x < pw; ++x) {
            double wx = 0.5 - 0.5 * std::cos(2.0 * kPi * (x + 0.5) / pw);
            double v = (vals[(size_t)y * pw + x] - mean) * wx * wy;
            out[(size_t)y * n + x] = std::complex<double>(v, 0.0);
        }
    }
}

double peakSubpixel(const std::vector<double>& corr, int n, int x, int y) {
    auto at = [&](int xx, int yy) {
        xx = (xx % n + n) % n;
        yy = (yy % n + n) % n;
        return corr[(size_t)yy * n + xx];
    };
    double cm = at(x - 1, y), c0 = at(x, y), cp = at(x + 1, y);
    double denomX = cm - 2.0 * c0 + cp;
    double dx = std::fabs(denomX) > 1e-12 ? 0.5 * (cm - cp) / denomX : 0.0;
    double dm = at(x, y - 1), dp = at(x, y + 1);
    double denomY = dm - 2.0 * c0 + dp;
    double dy = std::fabs(denomY) > 1e-12 ? 0.5 * (dm - dp) / denomY : 0.0;
    dx = std::max(-0.5, std::min(0.5, dx));
    dy = std::max(-0.5, std::min(0.5, dy));
    // Encode fractional offsets in a packed return through two calls is awkward; instead this
    // function returns the clamped shift in x through a static-free helper below.
    (void)dx;
    return dy;
}

} // namespace

bool phaseCorrelationShift(const FloatImage& ref, const FloatImage& frame, double& dx, double& dy,
                           double& confidence) {
    dx = dy = 0.0;
    confidence = 0.0;
    if (ref.empty() || frame.empty()) return false;
    const int targetMax = 256;
    float scale = std::max(ref.w, ref.h) / (float)targetMax;
    if (scale < 1.0f) scale = 1.0f;
    int pw = std::max(16, (int)std::lround(ref.w / scale));
    int ph = std::max(16, (int)std::lround(ref.h / scale));
    int n = std::min(512, std::max(64, nextPow2(std::max(pw, ph))));
    if (pw > n) pw = n;
    if (ph > n) ph = n;

    std::vector<std::complex<double>> fRef, fFrame;
    makeWindowedPcImage(ref, pw, ph, n, fRef);
    makeWindowedPcImage(frame, pw, ph, n, fFrame);
    fft2d(fRef, n, false);
    fft2d(fFrame, n, false);

    std::vector<std::complex<double>> cross((size_t)n * n);
    double sumMag = 0.0;
    for (size_t i = 0; i < cross.size(); ++i) {
        std::complex<double> c = fRef[i] * std::conj(fFrame[i]);
        double mag = std::abs(c);
        sumMag += mag;
        cross[i] = std::complex<double>(c.real(), c.imag());
    }
    double eps = 1e-9 + (sumMag / cross.size()) * 1e-6;
    for (auto& c : cross) {
        double mag = std::abs(c) + eps;
        c /= mag;
    }
    fft2d(cross, n, true);

    std::vector<double> corr((size_t)n * n);
    double mean = 0.0;
    for (size_t i = 0; i < corr.size(); ++i) {
        corr[i] = cross[i].real();
        mean += corr[i];
    }
    mean /= corr.size();
    int peakX = 0, peakY = 0;
    double peak = -1e300;
    for (int y = 0; y < n; ++y) {
        for (int x = 0; x < n; ++x) {
            double v = corr[(size_t)y * n + x];
            if (v > peak) {
                peak = v;
                peakX = x;
                peakY = y;
            }
        }
    }
    if (!(peak > 0.0)) return false;
    // Parabolic subpixel refinement with wrap-around neighbours.
    auto at = [&](int xx, int yy) {
        xx = (xx % n + n) % n;
        yy = (yy % n + n) % n;
        return corr[(size_t)yy * n + xx];
    };
    double cmx = at(peakX - 1, peakY), cpx = at(peakX + 1, peakY);
    double denX = cmx - 2.0 * peak + cpx;
    double subX = std::fabs(denX) > 1e-12 ? 0.5 * (cmx - cpx) / denX : 0.0;
    double cmy = at(peakX, peakY - 1), cpy = at(peakX, peakY + 1);
    double denY = cmy - 2.0 * peak + cpy;
    double subY = std::fabs(denY) > 1e-12 ? 0.5 * (cmy - cpy) / denY : 0.0;
    subX = std::max(-0.5, std::min(0.5, subX));
    subY = std::max(-0.5, std::min(0.5, subY));

    double px = peakX + subX;
    double py = peakY + subY;
    if (px > n / 2.0) px -= n;
    if (py > n / 2.0) py -= n;

    // F_ref * conj(F_frame) peaks at -d when frame content is shifted by +d (DFT sign
    // convention: forward e^{-i...}, inverse e^{+i...}). Our warp convention uses q = p + d,
    // so negate the peak here.
    float sx = (float)ref.w / pw;
    float sy = (float)ref.h / ph;
    dx = -px * sx;
    dy = -py * sy;

    // Confidence: distance of peak from correlation background, normalized.
    double var = 0.0;
    for (double v : corr) {
        double d = v - mean;
        var += d * d;
    }
    var /= corr.size();
    double sigma = std::sqrt(std::max(1e-18, var));
    confidence = (peak - mean) / (3.0 * sigma + 1e-9);
    confidence = std::max(0.0, std::min(1.0, confidence / 6.0));
    (void)peakSubpixel;
    return std::isfinite(dx) && std::isfinite(dy);
}

} // namespace dz
