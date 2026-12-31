#include "registration.h"

#include <array>
#include <limits>

#include "fft.h"

namespace dz {

namespace {

struct Affine {
    double A[4] = {1.0, 0.0, 0.0, 1.0};
    double t[2] = {0.0, 0.0};
};

std::vector<FloatImage> buildPyramid(const FloatImage& base, const std::vector<float>& unused) {
    (void)unused;
    std::vector<FloatImage> levels;
    levels.push_back(base);
    while (levels.back().w > 32 && levels.back().h > 32 && levels.size() < 6) {
        levels.push_back(downsample2(levels.back()));
    }
    return levels;
}

bool solveLinear(double* a, double* b, int n) {
    for (int col = 0; col < n; ++col) {
        int pivot = col;
        double best = std::fabs(a[col * n + col]);
        for (int row = col + 1; row < n; ++row) {
            double v = std::fabs(a[row * n + col]);
            if (v > best) {
                best = v;
                pivot = row;
            }
        }
        if (!(best > 1e-18) || !std::isfinite(best)) return false;
        if (pivot != col) {
            for (int k = 0; k < n; ++k) std::swap(a[col * n + k], a[pivot * n + k]);
            std::swap(b[col], b[pivot]);
        }
        double diag = a[col * n + col];
        for (int row = col + 1; row < n; ++row) {
            double factor = a[row * n + col] / diag;
            if (factor == 0.0) continue;
            for (int k = col; k < n; ++k) a[row * n + k] -= factor * a[col * n + k];
            b[row] -= factor * b[col];
        }
    }
    for (int row = n - 1; row >= 0; --row) {
        double sum = b[row];
        for (int k = row + 1; k < n; ++k) sum -= a[row * n + k] * b[k];
        b[row] = sum / a[row * n + row];
    }
    return true;
}

double huberWeight(double r, double delta) {
    double a = std::fabs(r);
    return a <= delta ? 1.0 : delta / a;
}

// Separable [1 2 1]/4 smoothing used only for alignment inputs. One pass suppresses mild noise;
// two passes (the default for global affine alignment) strongly attenuate detail above the
// sampling Nyquist limit, so LK aligns the true geometric motion instead of aliasing moire.
FloatImage binomialFilter(const FloatImage& img) {
    FloatImage tmp(img.w, img.h, 0.0f);
    FloatImage out(img.w, img.h, 0.0f);
    for (int y = 0; y < img.h; ++y) {
        for (int x = 0; x < img.w; ++x) {
            int xm = std::max(0, x - 1);
            int xp = std::min(img.w - 1, x + 1);
            tmp.at(x, y) = 0.25f * img.at(xm, y) + 0.5f * img.at(x, y) + 0.25f * img.at(xp, y);
        }
    }
    for (int y = 0; y < img.h; ++y) {
        int ym = std::max(0, y - 1);
        int yp = std::min(img.h - 1, y + 1);
        for (int x = 0; x < img.w; ++x) {
            out.at(x, y) = 0.25f * tmp.at(x, ym) + 0.5f * tmp.at(x, y) + 0.25f * tmp.at(x, yp);
        }
    }
    return out;
}

bool warpSample(const FloatImage& frame, double px, double py, const Affine& w, float& value, float& gx,
                float& gy) {
    double qx = w.A[0] * px + w.A[1] * py + w.t[0];
    double qy = w.A[2] * px + w.A[3] * py + w.t[1];
    if (!(qx >= 1.0 && qy >= 1.0 && qx <= frame.w - 2.0 && qy <= frame.h - 2.0)) return false;
    sampleBilinearGrad(frame, (float)qx, (float)qy, value, gx, gy, true);
    return true;
}

double pearsonAtLevel(const FloatImage& ref, const FloatImage& frame, const Affine& w, int stride,
                      double& outRms) {
    double sumRF = 0.0, sumR2 = 0.0, sumF2 = 0.0, sumR = 0.0, sumF = 0.0, sumRes2 = 0.0;
    long long n = 0;
    for (int y = 2; y < ref.h - 2; y += stride) {
        for (int x = 2; x < ref.w - 2; x += stride) {
            float v, gx, gy;
            if (!warpSample(frame, x, y, w, v, gx, gy)) continue;
            double r = ref.at(x, y);
            sumR += r;
            sumF += v;
            sumRF += r * v;
            sumR2 += r * r;
            sumF2 += (double)v * v;
            double d = v - r;
            sumRes2 += d * d;
            ++n;
        }
    }
    if (n < 100) {
        outRms = 1.0;
        return 0.0;
    }
    double num = n * sumRF - sumR * sumF;
    double den = std::sqrt(std::max(1e-18, (n * sumR2 - sumR * sumR) * (n * sumF2 - sumF * sumF)));
    outRms = std::sqrt(sumRes2 / n);
    return num / den;
}

// Optimizes an affine warp at one pyramid level. ref and frame are normalized copies.
// Parameterisation: q = p + tc + S * (p - c), where c is the image centre, S = A - I and tc is the
// displacement at the image centre. Centring decouples translation from scale/shear and makes the
// 6x6 normal equations well conditioned; the old (A, t) form let A absorb horizontal translation.
double optimizeAffineLevel(const FloatImage& ref, const FloatImage& frame, Affine& w) {
    const int stride = ((long long)ref.w * ref.h > 1'200'000) ? 2 : 1;
    const double huberDelta = 0.12;
    const double cx = 0.5 * (ref.w - 1);
    const double cy = 0.5 * (ref.h - 1);
    double S[4] = {w.A[0] - 1.0, w.A[1], w.A[2], w.A[3] - 1.0};
    double tc[2] = {(w.A[0] - 1.0) * cx + w.A[1] * cy + w.t[0],
                    w.A[2] * cx + (w.A[3] - 1.0) * cy + w.t[1]};

    for (int iter = 0; iter < 18; ++iter) {
        double H[36];
        double g[6];
        std::fill(H, H + 36, 0.0);
        std::fill(g, g + 6, 0.0);
        long long n = 0;
        for (int y = 2; y < ref.h - 2; y += stride) {
            double dy = y - cy;
            for (int x = 2; x < ref.w - 2; x += stride) {
                double dx = x - cx;
                double qx = x + tc[0] + S[0] * dx + S[1] * dy;
                double qy = y + tc[1] + S[2] * dx + S[3] * dy;
                if (!(qx >= 1.0 && qy >= 1.0 && qx <= frame.w - 2.0 && qy <= frame.h - 2.0)) continue;
                float v, gx, gy;
                sampleBilinearGrad(frame, (float)qx, (float)qy, v, gx, gy, true);
                double r = v - ref.at(x, y);
                double wt = huberWeight(r, huberDelta);
                double J[6] = {gx * dx, gx * dy, gy * dx, gy * dy, gx, gy};
                for (int i = 0; i < 6; ++i) {
                    double wji = wt * J[i];
                    g[i] += wji * r;
                    for (int j = 0; j < 6; ++j) H[i * 6 + j] += wji * J[j];
                }
                ++n;
            }
        }
        if (n < 200) break;
        // Weak prior pulling the linear deformation S toward zero (A toward identity); it never
        // acts on the centre translation, which is what alignment must recover accurately.
        double lam = std::max(1.0, 2.5e-4 * (H[0] + H[7] + H[14] + H[21]));
        for (int k = 0; k < 4; ++k) {
            H[k * 6 + k] += lam;
            g[k] += lam * S[k];
        }
        double trace = 0.0;
        for (int i = 0; i < 6; ++i) trace += H[i * 6 + i];
        for (int i = 0; i < 6; ++i) H[i * 6 + i] += 1e-8 * trace + 1e-10;

        double rhs[6];
        for (int i = 0; i < 6; ++i) rhs[i] = -g[i];
        if (!solveLinear(H, rhs, 6)) break;
        for (double& v : rhs) {
            if (!std::isfinite(v)) v = 0.0;
        }
        double maxS = std::max(std::max(std::fabs(rhs[0]), std::fabs(rhs[1])),
                               std::max(std::fabs(rhs[2]), std::fabs(rhs[3])));
        double maxT = std::max(std::fabs(rhs[4]), std::fabs(rhs[5]));
        double stepScale = 1.0;
        if (maxT > 2.0) stepScale = std::min(stepScale, 2.0 / maxT);
        if (maxS > 0.02) stepScale = std::min(stepScale, 0.02 / maxS);
        for (int k = 0; k < 4; ++k) S[k] += rhs[k] * stepScale;
        tc[0] += rhs[4] * stepScale;
        tc[1] += rhs[5] * stepScale;

        if (maxT * stepScale < 1e-3 && maxS * stepScale < 1e-5) break;
    }

    w.A[0] = 1.0 + S[0];
    w.A[1] = S[1];
    w.A[2] = S[2];
    w.A[3] = 1.0 + S[3];
    w.t[0] = tc[0] - (S[0] * cx + S[1] * cy);
    w.t[1] = tc[1] - (S[2] * cx + S[3] * cy);

    double rms = 1.0;
    pearsonAtLevel(ref, frame, w, stride, rms);
    return 0.0;
}

void computeGridGeometry(const GuideRoi& roi, int gw, int gh, int& tileSize, int& nx, int& ny,
                         float& originX, float& originY, float& stepX, float& stepY) {
    long long pixels = (long long)gw * gh;
    tileSize = pixels > 3'000'000 ? 64 : 48;
    int stride = std::max(8, tileSize / 2);
    int x0 = std::max(0, std::min(gw - 1, roi.x0));
    int y0 = std::max(0, std::min(gh - 1, roi.y0));
    int x1 = std::max(x0 + 1, std::min(gw, roi.x1));
    int y1 = std::max(y0 + 1, std::min(gh, roi.y1));
    int rw = x1 - x0;
    int rh = y1 - y0;
    int effTileX = std::min(tileSize, std::max(8, rw));
    int effTileY = std::min(tileSize, std::max(8, rh));
    nx = rw <= effTileX ? 1 : (int)std::ceil((rw - effTileX) / (double)stride) + 1;
    ny = rh <= effTileY ? 1 : (int)std::ceil((rh - effTileY) / (double)stride) + 1;
    nx = std::min(nx, 512);
    ny = std::min(ny, 512);
    if (nx == 1) {
        originX = (x0 + x1) * 0.5f;
    } else {
        originX = (float)(x0 + effTileX * 0.5);
        stepX = (float)((x1 - x0 - effTileX) / (double)(nx - 1));
    }
    if (nx == 1) stepX = 1.0f;
    if (ny == 1) {
        originY = (y0 + y1) * 0.5f;
    } else {
        originY = (float)(y0 + effTileY * 0.5);
        stepY = (float)((y1 - y0 - effTileY) / (double)(ny - 1));
    }
    if (ny == 1) stepY = 1.0f;
}

double tileCorrelation(const FloatImage& ref, const FloatImage& frame, const Affine& w, double ddx,
                       double ddy, int x0, int y0, int x1, int y1, int stride, long long& countOut) {
    double sumR = 0.0, sumF = 0.0, sumRF = 0.0, sumR2 = 0.0, sumF2 = 0.0;
    long long n = 0;
    for (int y = y0; y < y1; y += stride) {
        for (int x = x0; x < x1; x += stride) {
            double qx = w.A[0] * x + w.A[1] * y + w.t[0] + ddx;
            double qy = w.A[2] * x + w.A[3] * y + w.t[1] + ddy;
            if (qx < 1.0 || qy < 1.0 || qx > frame.w - 2.0 || qy > frame.h - 2.0) continue;
            double f = sampleBilinear(frame, (float)qx, (float)qy, true);
            double r = ref.at(x, y);
            sumR += r;
            sumF += f;
            sumRF += r * f;
            sumR2 += r * r;
            sumF2 += f * f;
            ++n;
        }
    }
    countOut = n;
    if (n < 64) return 0.0;
    double num = n * sumRF - sumR * sumF;
    double den = std::sqrt(std::max(1e-18, (n * sumR2 - sumR * sumR) * (n * sumF2 - sumF * sumF)));
    return num / den;
}

void medianFilterGrid(FlowGrid& flow) {
    if (!flow.valid || flow.nx < 2 || flow.ny < 2) return;
    std::vector<float> ndx = flow.dx, ndy = flow.dy;
    for (int gy = 0; gy < flow.ny; ++gy) {
        for (int gx = 0; gx < flow.nx; ++gx) {
            float vx[9], vy[9];
            int c = 0;
            for (int j = -1; j <= 1; ++j) {
                for (int i = -1; i <= 1; ++i) {
                    int xx = std::max(0, std::min(flow.nx - 1, gx + i));
                    int yy = std::max(0, std::min(flow.ny - 1, gy + j));
                    vx[c] = flow.dx[(size_t)yy * flow.nx + xx];
                    vy[c] = flow.dy[(size_t)yy * flow.nx + xx];
                    ++c;
                }
            }
            std::sort(vx, vx + c);
            std::sort(vy, vy + c);
            ndx[(size_t)gy * flow.nx + gx] = vx[c / 2];
            ndy[(size_t)gy * flow.nx + gx] = vy[c / 2];
        }
    }
    flow.dx.swap(ndx);
    flow.dy.swap(ndy);
}

void estimateFlowGrid(const FloatImage& ref, const FloatImage& frame, const Affine& w, const GuideRoi& roi,
                      double noiseSigma, FlowGrid& flow) {
    int gw = ref.w, gh = ref.h;
    int tileSize = 48, nx = 0, ny = 0;
    float originX = 0, originY = 0, stepX = 1, stepY = 1;
    computeGridGeometry(roi, gw, gh, tileSize, nx, ny, originX, originY, stepX, stepY);
    flow.valid = true;
    flow.nx = nx;
    flow.ny = ny;
    flow.originX = originX;
    flow.originY = originY;
    flow.stepX = nx > 1 ? stepX : 1.0f;
    flow.stepY = ny > 1 ? stepY : 1.0f;
    flow.dx.assign((size_t)nx * ny, 0.0f);
    flow.dy.assign((size_t)nx * ny, 0.0f);
    flow.weight.assign((size_t)nx * ny, 0.0f);
    const double huberDelta = std::max(0.035, noiseSigma * 3.0);
    int probeStep = (gw * (long long)gh > 3'000'000) ? 2 : 1;

    for (int gy = 0; gy < ny; ++gy) {
        for (int gx = 0; gx < nx; ++gx) {
            float cx = nx > 1 ? originX + stepX * gx : originX;
            float cy = ny > 1 ? originY + stepY * gy : originY;
            int tx0 = std::max(0, std::min(gw - 8, (int)std::lround(cx - tileSize * 0.5f)));
            int ty0 = std::max(0, std::min(gh - 8, (int)std::lround(cy - tileSize * 0.5f)));
            int tx1 = std::min(gw, tx0 + tileSize);
            int ty1 = std::min(gh, ty0 + tileSize);
            if (tx1 - tx0 < 8 || ty1 - ty0 < 8) {
                flow.weight[(size_t)gy * nx + gx] = 0.7f;
                continue;
            }

            // Texture energy on the reference tile.
            double tex = 0.0;
            long long texN = 0;
            for (int y = std::max(1, ty0); y < std::min(gh - 1, ty1); y += probeStep) {
                for (int x = std::max(1, tx0); x < std::min(gw - 1, tx1); x += probeStep) {
                    double dx = ref.at(x + 1, y) - ref.at(x - 1, y);
                    double dy = ref.at(x, y + 1) - ref.at(x, y - 1);
                    tex += dx * dx + dy * dy;
                    ++texN;
                }
            }
            tex = texN ? tex / texN : 0.0;
            long long corrN = 0;
            double before = tileCorrelation(ref, frame, w, 0.0, 0.0, tx0, ty0, tx1, ty1, probeStep, corrN);
            double ddx = 0.0, ddy = 0.0;
            if (tex < 0.0006) {
                // Flat/noisy region: trust global warp, do not chase noise.
                flow.weight[(size_t)gy * nx + gx] = std::max(0.65f, (float)std::min(1.0, std::max(0.0, before)));
                continue;
            }
            // Local translation refinement q += d.
            for (int iter = 0; iter < 5; ++iter) {
                double H[4] = {0, 0, 0, 0};
                double g[2] = {0, 0};
                for (int y = ty0; y < ty1; ++y) {
                    for (int x = tx0; x < tx1; ++x) {
                        double qx = w.A[0] * x + w.A[1] * y + w.t[0] + ddx;
                        double qy = w.A[2] * x + w.A[3] * y + w.t[1] + ddy;
                        if (qx < 1.0 || qy < 1.0 || qx > frame.w - 2.0 || qy > frame.h - 2.0) continue;
                        float val, fgx, fgy;
                        sampleBilinearGrad(frame, (float)qx, (float)qy, val, fgx, fgy, true);
                        double r = val - ref.at(x, y);
                        double wt = huberWeight(r, huberDelta);
                        H[0] += wt * fgx * fgx;
                        H[1] += wt * fgx * fgy;
                        H[2] += wt * fgy * fgx;
                        H[3] += wt * fgy * fgy;
                        g[0] += wt * fgx * r;
                        g[1] += wt * fgy * r;
                    }
                }
                H[0] += 1e-6;
                H[3] += 1e-6;
                double det = H[0] * H[3] - H[1] * H[2];
                if (std::fabs(det) < 1e-14) break;
                double sx = (-g[0] * H[3] + g[1] * H[1]) / det;
                double sy = (-g[1] * H[0] + g[0] * H[2]) / det;
                double mag = std::hypot(sx, sy);
                if (mag > 2.5) {
                    sx *= 2.5 / mag;
                    sy *= 2.5 / mag;
                }
                ddx += sx;
                ddy += sy;
                double radius = std::hypot(ddx, ddy);
                if (radius > 24.0) {
                    ddx *= 24.0 / radius;
                    ddy *= 24.0 / radius;
                }
                if (std::hypot(sx, sy) < 0.015) break;
            }
            long long afterN = 0;
            double after = tileCorrelation(ref, frame, w, ddx, ddy, tx0, ty0, tx1, ty1, probeStep, afterN);
            float conf;
            if (afterN >= 64 && after > before + 0.008 && after > 0.5) {
                float strength = (float)std::min(1.0, std::max(0.0, (after - 0.45) / 0.5));
                conf = std::min(1.0f, 0.35f + 0.65f * strength);
            } else {
                ddx = ddy = 0.0;
                conf = (float)std::min(1.0, std::max(0.0, before / 0.65)) * 0.7f;
                if (before > 0.85) conf = std::max(conf, 0.85f);
            }
            size_t idx = (size_t)gy * nx + gx;
            flow.dx[idx] = (float)ddx;
            flow.dy[idx] = (float)ddy;
            flow.weight[idx] = std::max(0.0f, std::min(1.0f, conf));
        }
    }
    medianFilterGrid(flow);
}

} // namespace

void FlowGrid::sample(double px, double py, double& outDx, double& outDy, double& outW) const {
    if (!valid || nx <= 0 || ny <= 0) {
        outDx = outDy = 0.0;
        outW = 1.0;
        return;
    }
    double gx = nx > 1 ? (px - originX) / stepX : 0.0;
    double gy = ny > 1 ? (py - originY) / stepY : 0.0;
    gx = std::max(0.0, std::min((double)nx - 1.0, gx));
    gy = std::max(0.0, std::min((double)ny - 1.0, gy));
    int x0 = (int)std::floor(gx);
    int y0 = (int)std::floor(gy);
    int x1 = nx > 1 ? std::min(nx - 1, x0 + 1) : 0;
    int y1 = ny > 1 ? std::min(ny - 1, y0 + 1) : 0;
    double fx = gx - x0;
    double fy = gy - y0;
    auto bil = [&](const std::vector<float>& v) {
        double a = v[(size_t)y0 * nx + x0];
        double b = v[(size_t)y0 * nx + x1];
        double c = v[(size_t)y1 * nx + x0];
        double d = v[(size_t)y1 * nx + x1];
        return (a + (b - a) * fx) + ((c + (d - c) * fx) - (a + (b - a) * fx)) * fy;
    };
    outDx = bil(dx);
    outDy = bil(dy);
    outW = bil(weight);
}

void FrameWarp::invertPoint(double qx, double qy, double& px, double& py) const {
    if (!flow.valid) {
        double det = A[0] * A[3] - A[1] * A[2];
        if (std::fabs(det) < 1e-12) {
            px = qx - t[0];
            py = qy - t[1];
            return;
        }
        double inv[4] = {A[3] / det, -A[1] / det, -A[2] / det, A[0] / det};
        double ex = qx - t[0];
        double ey = qy - t[1];
        px = inv[0] * ex + inv[1] * ey;
        py = inv[2] * ex + inv[3] * ey;
        return;
    }
    double det = A[0] * A[3] - A[1] * A[2];
    if (std::fabs(det) < 1e-12) det = 1e-12;
    double inv[4] = {A[3] / det, -A[1] / det, -A[2] / det, A[0] / det};
    auto solveWith = [&](double ex, double ey, double& x, double& y) {
        x = inv[0] * ex + inv[1] * ey;
        y = inv[2] * ex + inv[3] * ey;
    };
    double p0x, p0y;
    solveWith(qx - t[0], qy - t[1], p0x, p0y);
    double fdx, fdy, fw;
    flow.sample(p0x, p0y, fdx, fdy, fw);
    solveWith(qx - t[0] - fdx, qy - t[1] - fdy, px, py);
}

void FrameWarp::forwardPoint(double px, double py, double& qx, double& qy) const {
    double fdx = 0.0, fdy = 0.0, fw = 1.0;
    if (flow.valid) flow.sample(px, py, fdx, fdy, fw);
    qx = A[0] * px + A[1] * py + t[0] + fdx;
    qy = A[2] * px + A[3] * py + t[1] + fdy;
}

bool estimateFrameWarp(const FloatImage& refGuide, const FloatImage& frameGuide, const GuideRoi& roi,
                       double guideToInputScale, double noiseSigma, FrameWarp& out) {
    out = FrameWarp();
    if (refGuide.empty() || frameGuide.empty()) {
        out.rejectReason = "empty_guide";
        return false;
    }
    if (refGuide.w != frameGuide.w || refGuide.h != frameGuide.h) {
        out.rejectReason = "size_mismatch";
        return false;
    }

    FloatImage refSmoothLight = binomialFilter(refGuide);
    FloatImage frameSmoothLight = binomialFilter(frameGuide);
    FloatImage refSmooth = binomialFilter(refSmoothLight);
    FloatImage frameSmooth = binomialFilter(frameSmoothLight);
    auto refPyr = buildPyramid(refSmooth, {});
    auto framePyr = buildPyramid(frameSmooth, {});
    int coarsest = (int)refPyr.size() - 1;
    int finest = 0;
    while (finest < coarsest && std::max(refPyr[finest].w, refPyr[finest].h) > 2048) ++finest;

    // Normalize a working copy of every level for affine LK (coarse-to-fine).
    std::vector<FloatImage> refNorm, frameNorm;
    for (int l = finest; l <= coarsest; ++l) {
        FloatImage r = refPyr[l];
        FloatImage f = framePyr[l];
        bool okR = normalizeForAlignment(r);
        bool okF = normalizeForAlignment(f);
        if (!okR || !okF) {
            out.rejectReason = "flat_frame";
            return false;
        }
        refNorm.push_back(std::move(r));
        frameNorm.push_back(std::move(f));
    }
    // Index mapping: index i in refNorm corresponds to pyramid level (finest + i).

    // Coarse translation: exhaustive normalised cross-correlation on the coarsest level.
    // The working level is ~32 px wide, so an integer search costs little and is far more robust
    // on aliased sensor frames than phase correlation. The peak is refined with a separable
    // parabola before the pyramid LK refine starts.
    const FloatImage& coarseRef = refNorm.back();
    const FloatImage& coarseFrame = frameNorm.back();
    const int rangeX = std::min(16, std::max(2, coarseRef.w / 3));
    const int rangeY = std::min(16, std::max(2, coarseRef.h / 3));
    const int scoreW = 2 * rangeX + 1;
    const int scoreH = 2 * rangeY + 1;
    std::vector<double> scores((size_t)scoreW * scoreH, -2.0);
    const long long minOverlap = (long long)std::max(64, (coarseRef.w * coarseRef.h) / 5);
    double bestNcc = -2.0;
    int bestDx = 0, bestDy = 0;
    for (int dy = -rangeY; dy <= rangeY; ++dy) {
        for (int dx = -rangeX; dx <= rangeX; ++dx) {
            double sumR = 0.0, sumF = 0.0, sumRF = 0.0, sumR2 = 0.0, sumF2 = 0.0;
            long long cnt = 0;
            int y0 = std::max(0, -dy);
            int y1 = std::min(coarseRef.h, coarseFrame.h - dy);
            int x0 = std::max(0, -dx);
            int x1 = std::min(coarseRef.w, coarseFrame.w - dx);
            for (int y = y0; y < y1; ++y) {
                for (int x = x0; x < x1; ++x) {
                    double r = coarseRef.at(x, y);
                    double f = coarseFrame.at(x + dx, y + dy);
                    sumR += r;
                    sumF += f;
                    sumRF += r * f;
                    sumR2 += r * r;
                    sumF2 += f * f;
                    ++cnt;
                }
            }
            double score = -2.0;
            if (cnt >= minOverlap) {
                double varR = cnt * sumR2 - sumR * sumR;
                double varF = cnt * sumF2 - sumF * sumF;
                double denom = std::sqrt(std::max(0.0, varR) * std::max(0.0, varF));
                if (denom > 1e-12) score = (cnt * sumRF - sumR * sumF) / denom;
            }
            scores[(size_t)(dy + rangeY) * scoreW + (dx + rangeX)] = score;
            if (score > bestNcc) {
                bestNcc = score;
                bestDx = dx;
                bestDy = dy;
            }
        }
    }
    auto atScore = [&](int dx, int dy) {
        if (dx < -rangeX || dx > rangeX || dy < -rangeY || dy > rangeY) return -2.0;
        return scores[(size_t)(dy + rangeY) * scoreW + (dx + rangeX)];
    };
    double subX = 0.0, subY = 0.0;
    if (bestNcc > -1.5) {
        double sL = atScore(bestDx - 1, bestDy), sR = atScore(bestDx + 1, bestDy);
        double denX = sL - 2.0 * bestNcc + sR;
        if (denX < -1e-9) subX = std::max(-0.5, std::min(0.5, 0.5 * (sL - sR) / denX));
        double sU = atScore(bestDx, bestDy - 1), sD = atScore(bestDx, bestDy + 1);
        double denY = sU - 2.0 * bestNcc + sD;
        if (denY < -1e-9) subY = std::max(-0.5, std::min(0.5, 0.5 * (sU - sD) / denY));
    }
    double scaleCoarseX = (double)refGuide.w / coarseRef.w;
    double scaleCoarseY = (double)refGuide.h / coarseRef.h;
    double coarseDxCoarse = bestDx + subX;
    double coarseDyCoarse = bestDy + subY;
    out.coarseConfidence = std::max(0.0, std::min(1.0, bestNcc));
    out.coarseDxGuide = coarseDxCoarse * scaleCoarseX;
    out.coarseDyGuide = coarseDyCoarse * scaleCoarseY;

    Affine w;
    w.t[0] = coarseDxCoarse;
    w.t[1] = coarseDyCoarse;

    double corr = 0.0, rms = 1.0;
    for (int i = (int)refNorm.size() - 1; i >= 0; --i) {
        if (i != (int)refNorm.size() - 1) {
            // Upscale warp from coarser level (i+1) to this finer level (i).
            double onesA0 = w.A[0] + w.A[1];
            double onesA1 = w.A[2] + w.A[3];
            w.t[0] = 2.0 * w.t[0] + 0.5 * (1.0 - onesA0);
            w.t[1] = 2.0 * w.t[1] + 0.5 * (1.0 - onesA1);
        }
        corr = optimizeAffineLevel(refNorm[i], frameNorm[i], w);
    }
    (void)corr;

    const FloatImage& finestRef = refNorm.front();
    const FloatImage& finestFrame = frameNorm.front();
    int corrStride = ((long long)finestRef.w * finestRef.h > 1'200'000) ? 2 : 1;
    double finalCorr = pearsonAtLevel(finestRef, finestFrame, w, corrStride, rms);

    // Validate affine parameters.
    double sx = std::hypot(w.A[0], w.A[2]);
    double sy = std::hypot(w.A[1], w.A[3]);
    double rot = std::atan2(w.A[2], w.A[0]);
    double shear = (w.A[0] * w.A[1] + w.A[2] * w.A[3]) / std::max(1e-9, sx * sy);
    bool sane = std::isfinite(w.A[0]) && std::isfinite(w.A[1]) && std::isfinite(w.A[2]) &&
                std::isfinite(w.A[3]) && std::isfinite(w.t[0]) && std::isfinite(w.t[1]) &&
                sx > 0.90 && sx < 1.10 && sy > 0.90 && sy < 1.10 && std::fabs(rot) < 0.09 &&
                std::fabs(shear) < 0.08;
    out.correlation = finalCorr;
    out.residual = rms;
    if (!sane) {
        out.rejectReason = "unstable_affine";
        return false;
    }
    if (!(finalCorr >= 0.35)) {
        out.rejectReason = "low_correlation";
        return false;
    }

    // Scale warp from finest working-level coordinates to full guide coordinates.
    // With p_guide = s * p_finest + 0.5 * (s - 1), the mapping q_guide = A * p_guide + t_guide
    // has the same linear part and t_guide = s * t_finest + 0.5 * (s - 1) * (1 - A * 1).
    double sFinest = (double)refGuide.w / (double)finestRef.w;
    if (std::fabs(sFinest - 1.0) > 1e-6) {
        double a0 = w.A[0], a1 = w.A[1], a2 = w.A[2], a3 = w.A[3];
        double t0 = w.t[0], t1 = w.t[1];
        w.t[0] = sFinest * t0 + 0.5 * (sFinest - 1.0) * (1.0 - (a0 + a1));
        w.t[1] = sFinest * t1 + 0.5 * (sFinest - 1.0) * (1.0 - (a2 + a3));
    }

    out.A[0] = w.A[0];
    out.A[1] = w.A[1];
    out.A[2] = w.A[2];
    out.A[3] = w.A[3];
    out.t[0] = w.t[0];
    out.t[1] = w.t[1];

    GuideRoi safeRoi = roi;
    if (safeRoi.x1 <= safeRoi.x0 || safeRoi.y1 <= safeRoi.y0) {
        safeRoi = {0, 0, refGuide.w, refGuide.h};
    }
    estimateFlowGrid(refSmoothLight, frameSmoothLight, w, safeRoi, noiseSigma * 0.6, out.flow);

    // Global shift at crop center in guide and input pixels, for diagnostics and diversity.
    // Deliberately uses only the global affine warp, not local flow, so a moving subject near the
    // crop centre cannot masquerade as global camera motion.
    double centerX = 0.5 * (std::max(0, safeRoi.x0) + std::min(refGuide.w, safeRoi.x1));
    double centerY = 0.5 * (std::max(0, safeRoi.y0) + std::min(refGuide.h, safeRoi.y1));
    out.shiftGuideX = (out.A[0] - 1.0) * centerX + out.A[1] * centerY + out.t[0];
    out.shiftGuideY = out.A[2] * centerX + (out.A[3] - 1.0) * centerY + out.t[1];
    out.shiftInputX = out.shiftGuideX * guideToInputScale;
    out.shiftInputY = out.shiftGuideY * guideToInputScale;
    out.accepted = true;
    return true;
}

} // namespace dz
