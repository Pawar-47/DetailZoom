#include "ai_refine.h"

#include <chrono>
#include <mutex>

#if DETAILZOOM_USE_NCNN
#include "gpu.h"
#include "net.h"
#endif

namespace dz {

namespace {

#if DETAILZOOM_USE_NCNN
std::once_flag gGpuOnce;

void ensureGpuInstance() {
    std::call_once(gGpuOnce, []() { ncnn::create_gpu_instance(); });
}

// Runs one tile through an already loaded network.
bool runTile(ncnn::Net& net, const FloatImage& yProxy, int tx0, int ty0, int iw, int ih, FloatImage& outY) {
    ncnn::Mat in(iw, ih, 3);
    if (in.empty()) return false;
    for (int c = 0; c < 3; ++c) {
        float* plane = in.channel(c);
        for (int y = 0; y < ih; ++y) {
            const float* src = &yProxy.data[(size_t)(ty0 + y) * yProxy.w + tx0];
            float* dst = plane + (size_t)y * iw;
            for (int x = 0; x < iw; ++x) dst[x] = src[x];
        }
    }
    ncnn::Extractor ex = net.create_extractor();
    ex.set_light_mode(true);
    if (ex.input("data", in) != 0) return false;
    ncnn::Mat out;
    if (ex.extract("output", out) != 0) return false;
    if (out.empty() || out.w != iw * 4 || out.h != ih * 4 || out.c < 3) return false;
    outY = FloatImage(iw, ih, 0.0f);
    for (int y = 0; y < ih; ++y) {
        for (int x = 0; x < iw; ++x) {
            float sum = 0.0f;
            for (int c = 0; c < 3; ++c) {
                const float* plane = out.channel(c);
                for (int dy = 0; dy < 4; ++dy) {
                    for (int dx = 0; dx < 4; ++dx) {
                        sum += plane[(size_t)(y * 4 + dy) * (iw * 4) + (x * 4 + dx)];
                    }
                }
            }
            outY.at(x, y) = sum / 48.0f;
        }
    }
    return true;
}
#endif

} // namespace

std::string aiRuntimeInfo() {
#if DETAILZOOM_USE_NCNN
    ensureGpuInstance();
    int gpus = ncnn::get_gpu_count();
    return "ncnn=enabled;gpus=" + std::to_string(gpus);
#else
    return "ncnn=disabled;gpus=0";
#endif
}

AiRefineResult refineWithAi(const std::string& reconPath, const std::string& finalPath, int outW, int outH,
                            double alpha, const std::string& paramPath, const std::string& binPath,
                            Diag& diag, const ProgressFn& progress) {
    AiRefineResult res;
    auto start = std::chrono::steady_clock::now();
    std::vector<uint8_t> recon;
    if (!readRgba(reconPath, outW, outH, recon)) {
        res.status = "failed:recon_unreadable";
        return res;
    }
    alpha = std::max(0.0, std::min(0.65, alpha));
    if (alpha <= 1e-4) {
        res.status = "disabled_alpha_zero";
        return res;
    }

#if !DETAILZOOM_USE_NCNN
    (void)paramPath;
    (void)binPath;
    (void)diag;
    (void)progress;
    res.status = "failed:ncnn_not_compiled";
    return res;
#else
    FILE* pf = std::fopen(paramPath.c_str(), "rb");
    if (!pf) {
        res.status = "failed:param_missing";
        return res;
    }
    std::fclose(pf);
    FILE* bf = std::fopen(binPath.c_str(), "rb");
    if (!bf) {
        res.status = "failed:bin_missing";
        return res;
    }
    std::fclose(bf);

    // Full-resolution sRGB luma.
    FloatImage yFull(outW, outH, 0.0f);
    for (size_t i = 0; i < (size_t)outW * outH; ++i) {
        float r = recon[i * 4 + 0] / 255.0f;
        float g = recon[i * 4 + 1] / 255.0f;
        float b = recon[i * 4 + 2] / 255.0f;
        yFull.data[i] = 0.299f * r + 0.587f * g + 0.114f * b;
    }

    // Proxy scale: at most ~0.9 MP input so the 4x network stays bounded on phones.
    double p = std::sqrt(900000.0 / ((double)outW * outH));
    p = std::max(0.05, std::min(1.0, p));
    int pw = std::max(16, (int)std::lround(outW * p));
    int ph = std::max(16, (int)std::lround(outH * p));
    pw = std::min(pw, outW);
    ph = std::min(ph, outH);
    res.proxyW = pw;
    res.proxyH = ph;
    FloatImage yProxy = resizeBilinear(yFull, pw, ph);

    ensureGpuInstance();
    bool tryGpu = ncnn::get_gpu_count() > 0;
    ncnn::Net net;

    auto loadNet = [&](bool useGpu) -> bool {
        net.clear();
        net.opt.use_vulkan_compute = useGpu;
        if (useGpu) {
            net.opt.use_fp16_packed = true;
            net.opt.use_fp16_storage = true;
            net.opt.use_fp16_arithmetic = false;
            net.set_vulkan_device(0);
        } else {
            net.opt.use_fp16_packed = false;
            net.opt.use_fp16_storage = false;
            net.opt.use_fp16_arithmetic = false;
        }
        if (net.load_param(paramPath.c_str()) != 0) return false;
        if (net.load_model(binPath.c_str()) != 0) return false;
        return true;
    };

    bool useGpu = false;
    bool loaded = false;
    if (tryGpu) {
        loaded = loadNet(true);
        useGpu = loaded;
    }
    if (!loaded) {
        loaded = loadNet(false);
        useGpu = false;
    }
    if (!loaded) {
        res.status = "failed:model_load";
        return res;
    }
    res.usedGpu = useGpu;
    res.backend = useGpu ? "Vulkan (ncnn)" : "CPU (ncnn)";

    const int tile = 192;
    const int pad = 16;
    const int expand = 6;
    std::vector<float> acc((size_t)pw * ph, 0.0f);
    std::vector<float> wsum((size_t)pw * ph, 0.0f);

    auto runWithBackend = [&](bool gpu) -> bool {
        if (!loadNet(gpu)) return false;
        res.usedGpu = gpu;
        res.backend = gpu ? "Vulkan (ncnn)" : "CPU (ncnn)";
        for (int y0 = 0; y0 < ph; y0 += tile) {
            int y1 = std::min(ph, y0 + tile);
            int ty0 = std::max(0, y0 - pad);
            int ty1 = std::min(ph, y1 + pad);
            for (int x0 = 0; x0 < pw; x0 += tile) {
                int x1 = std::min(pw, x0 + tile);
                int tx0 = std::max(0, x0 - pad);
                int tx1 = std::min(pw, x1 + pad);
                int iw = tx1 - tx0;
                int ih = ty1 - ty0;
                FloatImage yAi;
                if (!runTile(net, yProxy, tx0, ty0, iw, ih, yAi)) return false;
                int ax0 = std::max(0, x0 - expand);
                int ax1 = std::min(pw, x1 + expand);
                int ay0 = std::max(0, y0 - expand);
                int ay1 = std::min(ph, y1 + expand);
                for (int vy = ay0; vy < ay1; ++vy) {
                    int ly = vy - ty0;
                    for (int vx = ax0; vx < ax1; ++vx) {
                        int lx = vx - tx0;
                        float yin = yProxy.at(vx, vy);
                        float yai = yAi.at(lx, ly);
                        float residual = std::max(-0.08f, std::min(0.08f, yai - yin));
                        int lxp = std::max(0, lx - 1), lxn = std::min(iw - 1, lx + 1);
                        int lyp = std::max(0, ly - 1), lyn = std::min(ih - 1, ly + 1);
                        float gix = 0.5f * (yProxy.at(std::min(pw - 1, vx + 1), vy) -
                                            yProxy.at(std::max(0, vx - 1), vy));
                        float giy = 0.5f * (yProxy.at(vx, std::min(ph - 1, vy + 1)) -
                                            yProxy.at(vx, std::max(0, vy - 1)));
                        float gax = 0.5f * (yAi.at(lxn, ly) - yAi.at(lxp, ly));
                        float gay = 0.5f * (yAi.at(lx, lyn) - yAi.at(lx, lyp));
                        float magI = std::hypot(gix, giy);
                        float magA = std::hypot(gax, gay);
                        float gate;
                        if (magI < 0.004f) {
                            // Flat input: allow noise cleanup but resist newly invented texture.
                            gate = 0.35f;
                        } else {
                            float cosv = (gix * gax + giy * gay) / (magI * magA + 1e-6f);
                            float c = clamp01((cosv - 0.15f) / 0.60f);
                            float strength = clamp01(magI / 0.03f + 0.3f);
                            gate = 0.25f + 0.75f * c * strength;
                        }
                        size_t idx = (size_t)vy * pw + vx;
                        acc[idx] += residual * gate;
                        wsum[idx] += 1.0f;
                    }
                }
            }
            float frac = (float)y1 / ph;
            reportProgress(progress, res.usedGpu ? "AI refinement (Vulkan)" : "AI refinement (CPU)", frac * 0.95f);
        }
        return true;
    };

    bool ok = runWithBackend(useGpu);
    if (!ok && useGpu) {
        // A Vulkan failure (driver/device) falls back to CPU and retries once.
        std::fill(acc.begin(), acc.end(), 0.0f);
        std::fill(wsum.begin(), wsum.end(), 0.0f);
        ok = runWithBackend(false);
        res.status = ok ? "cpu_fallback_after_vulkan_failure" : "failed:tile_inference";
    } else if (!ok) {
        res.status = "failed:tile_inference";
    } else {
        res.status = "ok";
    }
    if (!ok) return res;

    FloatImage residualProxy(pw, ph, 0.0f);
    for (size_t i = 0; i < residualProxy.data.size(); ++i) {
        residualProxy.data[i] = wsum[i] > 0.5f ? acc[i] / wsum[i] : 0.0f;
    }
    FloatImage residualFull = resizeBilinear(residualProxy, outW, outH);
    RgbaImage finalImg(outW, outH);
    for (size_t i = 0; i < (size_t)outW * outH; ++i) {
        float r = recon[i * 4 + 0] / 255.0f + (float)alpha * residualFull.data[i];
        float g = recon[i * 4 + 1] / 255.0f + (float)alpha * residualFull.data[i];
        float b = recon[i * 4 + 2] / 255.0f + (float)alpha * residualFull.data[i];
        finalImg.data[i * 4 + 0] = (uint8_t)std::lround(clamp01(r) * 255.0f);
        finalImg.data[i * 4 + 1] = (uint8_t)std::lround(clamp01(g) * 255.0f);
        finalImg.data[i * 4 + 2] = (uint8_t)std::lround(clamp01(b) * 255.0f);
        finalImg.data[i * 4 + 3] = 255;
    }
    if (!writeRgba(finalPath, finalImg)) {
        res.status = "failed:write_final";
        return res;
    }
    reportProgress(progress, "AI refinement complete", 1.0f);
    auto end = std::chrono::steady_clock::now();
    res.milliseconds = std::chrono::duration<double, std::milli>(end - start).count();
    res.tiles = ((pw + tile - 1) / tile) * ((ph + tile - 1) / tile);
    res.ok = true;
    diag.add("ai.proxyWidth", pw);
    diag.add("ai.proxyHeight", ph);
    diag.add("ai.tiles", res.tiles);
    return res;
#endif
}

} // namespace dz
