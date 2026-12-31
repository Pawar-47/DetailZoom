#include "pipeline.h"

#include <chrono>
#include <cstdlib>
#include <fstream>
#include <new>

#include "ai_refine.h"
#include "frame_io.h"
#include "fusion.h"
#include "registration.h"

namespace dz {

namespace {

ProgressFn mapProgress(const ProgressFn& outer, float start, float end) {
    if (!outer) return outer;
    return [outer, start, end](const std::string& stage, float frac) {
        outer(stage, start + (end - start) * std::max(0.0f, std::min(1.0f, frac)));
    };
}

bool copyFile(const std::string& from, const std::string& to) {
    std::ifstream in(from, std::ios::binary);
    if (!in) return false;
    std::ofstream out(to, std::ios::binary | std::ios::trunc);
    if (!out) return false;
    out << in.rdbuf();
    return static_cast<bool>(out);
}

RawCalibration makeRawCalibration(const JobFrame& spec, const RawFrameData& refRaw) {
    RawCalibration cal;
    cal.cfa = spec.cfa;
    cal.black[0] = spec.black[0];
    cal.black[1] = 0.5 * (spec.black[1] + spec.black[2]);
    cal.black[2] = spec.black[3];
    cal.white = spec.white;
    cal.wb[0] = spec.wb[0];
    cal.wb[1] = 0.5 * (spec.wb[1] + spec.wb[2]);
    cal.wb[2] = spec.wb[3];
    for (int i = 0; i < 9; ++i) cal.ccm[i] = spec.ccm[i];
    sanitizeCalibration(refRaw, cal);
    bool nearUnity = true;
    for (int c = 0; c < 3; ++c) {
        if (std::fabs(cal.wb[c] - 1.0) > 0.03) nearUnity = false;
    }
    if (nearUnity) {
        RawCalibration gw = cal;
        computeGrayWorldGains(refRaw, gw);
        if (std::fabs(gw.wb[0] - 1.0) > 0.2 || std::fabs(gw.wb[2] - 1.0) > 0.2) {
            for (int c = 0; c < 3; ++c) cal.wb[c] = gw.wb[c];
        }
    }
    return cal;
}

struct FrameEval {
    bool preRejected = false;
    std::string preReason;
    bool aligned = false;
    std::string alignReason;
    double weight = 1.0;
    float mean = 0.0f;
    float clip = 1.0f;
    float dark = 1.0f;
    float blur = 0.0f;
    float noise = 0.02f;
    double refScore = 0.0;
    FrameWarp warp;
};

GuideRoi cropRoiInReferenceGuide(const Job& job, bool raw, int gw, int gh) {
    GuideRoi roi;
    if (raw) {
        roi.x0 = (int)std::floor((job.cropX - 1.0) * 0.5);
        roi.y0 = (int)std::floor((job.cropY - 1.0) * 0.5);
        roi.x1 = (int)std::ceil((job.cropX + job.cropW - 1.0) * 0.5);
        roi.y1 = (int)std::ceil((job.cropY + job.cropH - 1.0) * 0.5);
    } else {
        roi.x0 = (int)std::floor(job.cropX - 0.5);
        roi.y0 = (int)std::floor(job.cropY - 0.5);
        roi.x1 = (int)std::ceil(job.cropX + job.cropW - 0.5);
        roi.y1 = (int)std::ceil(job.cropY + job.cropH - 0.5);
    }
    roi.x0 = std::max(0, std::min(gw, roi.x0));
    roi.y0 = std::max(0, std::min(gh, roi.y0));
    roi.x1 = std::max(roi.x0 + 1, std::min(gw, roi.x1));
    roi.y1 = std::max(roi.y0 + 1, std::min(gh, roi.y1));
    return roi;
}

bool evaluateFrameGuide(const Job& job, int frameIndex, const std::string& format, bool raw, FloatImage& guide,
                        float& mean, float& clip, float& dark, float& blur, float& noise) {
    const JobFrame& spec = job.frames[frameIndex];
    if (raw) {
        RawFrameData data;
        if (!loadRawFrame(spec.file, spec.width, spec.height, data)) return false;
        JobFrame tmp = spec;
        if (tmp.cfa < 0 || tmp.cfa > 3) tmp.cfa = 0;
        RawCalibration cal;
        cal.cfa = tmp.cfa;
        cal.black[0] = spec.black[0];
        cal.black[1] = 0.5 * (spec.black[1] + spec.black[2]);
        cal.black[2] = spec.black[3];
        cal.white = (spec.white > 1.0) ? spec.white : 65535.0;
        if (!extractRawGuide(data, cal, guide)) return false;
    } else {
        YuvFrameData data;
        if (!loadYuvFrame(spec.file, spec.width, spec.height, data)) return false;
        guide = extractYuvGuide(data);
    }
    computeImageStats(guide, mean, clip, dark);
    blur = sharpnessScore(guide);
    noise = estimateNoiseSigma(guide);
    return guide.w >= 8 && guide.h >= 8;
}

} // namespace

static ProcessOutcome runPipelineImpl(const std::string& jobPath, const ProgressFn& progress) {
    ProcessOutcome outcome;
    std::string workDir = dirName(jobPath);
    auto finish = [&]() -> ProcessOutcome {
        outcome.diag.write(pathJoin(workDir, "result.txt"));
        return outcome;
    };
    {
        auto t0 = std::chrono::steady_clock::now();
        reportProgress(progress, "Preparing burst", 0.02f);
        Job job;
        std::string error;
        if (!parseJobFile(jobPath, job, error)) {
            outcome.error = error;
            outcome.diag.add("status", "error");
            outcome.diag.add("error", error);
            return finish();
        }
        for (auto& f : job.frames) {
            if (!f.file.empty() && f.file[0] != '/') f.file = pathJoin(workDir, f.file);
        }
        if (!job.aiParam.empty() && job.aiParam[0] != '/') job.aiParam = pathJoin(workDir, job.aiParam);
        if (!job.aiBin.empty() && job.aiBin[0] != '/') job.aiBin = pathJoin(workDir, job.aiBin);

        const bool raw = job.format == "raw";
        const int frameCount = (int)job.frames.size();
        const int W = job.frames[0].width;
        const int H = job.frames[0].height;
        if (raw && ((W & 1) || (H & 1))) {
            outcome.error = "RAW frames must have even dimensions";
            outcome.diag.add("status", "error");
            outcome.diag.add("error", outcome.error);
            return finish();
        }
        if (!raw && ((W & 1) || (H & 1))) {
            outcome.error = "YUV frames must have even dimensions";
            outcome.diag.add("status", "error");
            outcome.diag.add("error", outcome.error);
            return finish();
        }
        OutputGeometry geo = computeOutputGeometry(job);
        if ((long long)geo.outW * geo.outH > 24'000'000LL) {
            outcome.error = "Output too large";
            outcome.diag.add("status", "error");
            outcome.diag.add("error", outcome.error);
            return finish();
        }
        outcome.outW = geo.outW;
        outcome.outH = geo.outH;
        outcome.diag.add("result.outputWidth", geo.outW);
        outcome.diag.add("result.outputHeight", geo.outH);
        outcome.diag.add("result.scaleX", geo.sx);
        outcome.diag.add("result.scaleY", geo.sy);
        outcome.diag.add("result.format", job.format);
        outcome.diag.add("result.mode", job.mode);
        outcome.diag.add("frames.requested", frameCount);
        outcome.diag.add("ai.runtime", aiRuntimeInfo());

        // 1. Evaluate every frame and pick the best reference.
        std::vector<FrameEval> evals(frameCount);
        int refIndex = 0;
        double bestScore = -1.0;
        for (int i = 0; i < frameCount; ++i) {
            FloatImage guide;
            float mean = 0, clip = 1, dark = 1, blur = 0, noise = 0.02f;
            bool ok = evaluateFrameGuide(job, i, job.format, raw, guide, mean, clip, dark, blur, noise);
            FrameEval& ev = evals[i];
            ev.mean = mean;
            ev.clip = clip;
            ev.dark = dark;
            ev.blur = blur;
            ev.noise = noise;
            if (!ok) {
                ev.preRejected = true;
                ev.preReason = "unreadable_frame";
                ev.refScore = -1.0;
                continue;
            }
            double exposureFactor = std::exp(-3.0 * clip);
            if (mean < 0.015f) exposureFactor *= 0.08;
            if (mean > 0.96f) exposureFactor *= 0.25;
            ev.refScore = (blur + 1e-5) * exposureFactor;
            if (ev.refScore > bestScore) {
                bestScore = ev.refScore;
                refIndex = i;
            }
            reportProgress(progress, "Evaluating frames", 0.04f + 0.08f * (i + 1) / frameCount);
        }
        outcome.diag.add("frames.reference", refIndex);
        if (bestScore < 0.0) {
            outcome.error = "No readable frames in burst";
            outcome.diag.add("status", "error");
            outcome.diag.add("error", outcome.error);
            return finish();
        }

        // 2. Load reference data + guide + calibration; keep them for baseline/fusion.
        RawFrameData refRaw;
        YuvFrameData refYuv;
        RawCalibration cal;
        FloatImage refGuide;
        {
            const JobFrame& refSpec = job.frames[refIndex];
            if (raw) {
                if (!loadRawFrame(refSpec.file, refSpec.width, refSpec.height, refRaw)) {
                    outcome.error = "Cannot load reference RAW frame";
                    outcome.diag.add("status", "error");
                    outcome.diag.add("error", outcome.error);
                    return finish();
                }
                cal = makeRawCalibration(refSpec, refRaw);
                outcome.diag.add("debug.calWbR", cal.wb[0], 5);
                outcome.diag.add("debug.calWbG", cal.wb[1], 5);
                outcome.diag.add("debug.calWbB", cal.wb[2], 5);
                outcome.diag.add("debug.calBlackR", cal.black[0], 2);
                outcome.diag.add("debug.calBlackG", cal.black[1], 2);
                outcome.diag.add("debug.calBlackB", cal.black[2], 2);
                outcome.diag.add("debug.calWhite", cal.white, 2);
                outcome.diag.add("debug.calCfa", cal.cfa);
                outcome.diag.add("debug.calCcm0", cal.ccm[0], 4);
                outcome.diag.add("debug.calCcm4", cal.ccm[4], 4);
                outcome.diag.add("debug.calCcm8", cal.ccm[8], 4);
                if (!extractRawGuide(refRaw, cal, refGuide)) {
                    outcome.error = "Cannot extract reference guide";
                    outcome.diag.add("status", "error");
                    outcome.diag.add("error", outcome.error);
                    return finish();
                }
            } else {
                if (!loadYuvFrame(refSpec.file, refSpec.width, refSpec.height, refYuv)) {
                    outcome.error = "Cannot load reference YUV frame";
                    outcome.diag.add("status", "error");
                    outcome.diag.add("error", outcome.error);
                    return finish();
                }
                refGuide = extractYuvGuide(refYuv);
            }
        }
        const GuideRoi roi = cropRoiInReferenceGuide(job, raw, refGuide.w, refGuide.h);
        const double guideToInput = raw ? 2.0 : 1.0;
        const double refBlur = std::max(1e-8, (double)evals[refIndex].blur);
        evals[refIndex].aligned = true;
        evals[refIndex].warp = FrameWarp();
        evals[refIndex].warp.isReference = true;
        evals[refIndex].warp.accepted = true;
        evals[refIndex].warp.correlation = 1.0;

        // 3. Reject unusable frames and align the rest.
        for (int i = 0; i < frameCount; ++i) {
            FrameEval& ev = evals[i];
            if (i == refIndex) continue;
            if (ev.preRejected) {
                ev.alignReason = ev.preReason;
                continue;
            }
            if (ev.clip > 0.65f) {
                ev.preRejected = true;
                ev.alignReason = "overexposed";
                continue;
            }
            if (ev.mean < 0.015f) {
                ev.preRejected = true;
                ev.alignReason = "underexposed";
                continue;
            }
            if ((double)ev.blur < 0.30 * refBlur) {
                ev.preRejected = true;
                ev.alignReason = "blurred";
                continue;
            }
            FloatImage frameGuide;
            float m, c, d, b, n;
            if (!evaluateFrameGuide(job, i, job.format, raw, frameGuide, m, c, d, b, n)) {
                ev.alignReason = "frame_reload_failed";
                continue;
            }
            FrameWarp warp;
            bool ok = estimateFrameWarp(refGuide, frameGuide, roi, guideToInput, ev.noise, warp);
            if (!ok) {
                ev.alignReason = warp.rejectReason.empty() ? "alignment_failed" : warp.rejectReason;
                outcome.diag.add("frame." + std::to_string(i) + ".reason", ev.alignReason);
                continue;
            }
            ev.aligned = true;
            ev.warp = warp;
            ev.alignReason = "ok";
            reportProgress(progress, "Aligning frames", 0.12f + 0.18f * (i + 1) / frameCount);
        }

        // 4. Cap accepted burst length while keeping the reference.
        int acceptedCount = 0;
        std::vector<int> acceptedIdx;
        for (int i = 0; i < frameCount; ++i) {
            if (evals[i].aligned) {
                ++acceptedCount;
                acceptedIdx.push_back(i);
            }
        }
        if (acceptedCount > job.maxFrames) {
            std::vector<int> nonRef;
            for (int idx : acceptedIdx) {
                if (idx != refIndex) nonRef.push_back(idx);
            }
            std::sort(nonRef.begin(), nonRef.end(), [&](int a, int b) {
                return evals[a].warp.correlation > evals[b].warp.correlation;
            });
            int keepNonRef = std::max(0, job.maxFrames - 1);
            for (int k = keepNonRef; k < (int)nonRef.size(); ++k) {
                evals[nonRef[k]].aligned = false;
                evals[nonRef[k]].alignReason = "frame_cap";
            }
        }

        // 5. Per-frame quality weights, diversity diagnostics, and per-frame diag entries.
        double minNoise = 1e9;
        for (int i = 0; i < frameCount; ++i) {
            if (evals[i].aligned) minNoise = std::min(minNoise, (double)std::max(1e-4f, evals[i].noise));
        }
        if (!(minNoise < 1e8)) minNoise = 0.02;
        std::vector<int> usedIdx;
        for (int i = 0; i < frameCount; ++i) {
            FrameEval& ev = evals[i];
            std::string prefix = "frame." + std::to_string(i) + ".";
            outcome.diag.add(prefix + "accepted", ev.aligned);
            outcome.diag.add(prefix + "reason", ev.aligned ? "ok" : (ev.alignReason.empty() ? ev.preReason : ev.alignReason));
            outcome.diag.add(prefix + "blur", ev.blur, 5);
            outcome.diag.add(prefix + "noise", ev.noise, 5);
            outcome.diag.add(prefix + "clipFraction", ev.clip, 4);
            if (ev.aligned) {
                double ratio = std::max(1e-4f, ev.noise) / minNoise;
                ev.weight = ev.warp.isReference ? 1.0 : std::max(0.15, std::min(1.0, 1.0 / (ratio * ratio)));
                if (ev.warp.isReference) {
                    ev.weight = 1.0;
                }
                usedIdx.push_back(i);
                outcome.diag.add(prefix + "correlation", ev.warp.correlation, 4);
                outcome.diag.add(prefix + "shiftX", ev.warp.shiftInputX, 4);
                outcome.diag.add(prefix + "shiftY", ev.warp.shiftInputY, 4);
                outcome.diag.add(prefix + "weight", ev.weight, 4);
                outcome.diag.add(prefix + "coarseX", ev.warp.coarseDxGuide * guideToInput, 4);
                outcome.diag.add(prefix + "coarseY", ev.warp.coarseDyGuide * guideToInput, 4);
                outcome.diag.add(prefix + "a00", ev.warp.A[0], 6);
                outcome.diag.add(prefix + "a01", ev.warp.A[1], 6);
                outcome.diag.add(prefix + "a10", ev.warp.A[2], 6);
                outcome.diag.add(prefix + "a11", ev.warp.A[3], 6);
            }
        }
        int used = (int)usedIdx.size();
        outcome.diag.add("frames.accepted", used);
        outcome.diag.add("frames.used", used);

        double meanX = 0.0, meanY = 0.0;
        for (int idx : usedIdx) {
            double sx = evals[idx].warp.isReference ? 0.0 : evals[idx].warp.shiftInputX;
            double sy = evals[idx].warp.isReference ? 0.0 : evals[idx].warp.shiftInputY;
            meanX += sx;
            meanY += sy;
        }
        if (used > 0) {
            meanX /= used;
            meanY /= used;
        }
        double varShift = 0.0;
        for (int idx : usedIdx) {
            double sx = (evals[idx].warp.isReference ? 0.0 : evals[idx].warp.shiftInputX) - meanX;
            double sy = (evals[idx].warp.isReference ? 0.0 : evals[idx].warp.shiftInputY) - meanY;
            varShift += sx * sx + sy * sy;
        }
        double rmsShift = used > 0 ? std::sqrt(varShift / used) : 0.0;
        outcome.diag.add("alignment.rmsShiftInputPx", rmsShift, 4);
        outcome.diag.add("alignment.meanShiftInputX", meanX, 4);
        outcome.diag.add("alignment.meanShiftInputY", meanY, 4);

        // 6. Baseline (original single frame, conventional digital zoom baseline).
        reportProgress(progress, "Building original baseline", 0.30f);
        ToneParams tone;
        if (raw) {
            tone.gain = computeRawToneGain(job, refRaw, cal);
            outcome.diag.add("debug.toneprepGain", tone.gain, 6);
        }
        const std::string baselinePath = pathJoin(workDir, "baseline.rgba");
        const std::string reconPath = pathJoin(workDir, "recon.rgba");
        const std::string finalPath = pathJoin(workDir, "final.rgba");
        bool baselineOk = raw ? generateRawBaseline(job, refRaw, cal, geo, tone, baselinePath, job.mode,
                                                    mapProgress(progress, 0.30f, 0.42f), &outcome.diag)
                              : generateYuvBaseline(job, refYuv, refGuide, geo, baselinePath, job.mode,
                                                    mapProgress(progress, 0.30f, 0.42f));
        if (!baselineOk) {
            outcome.error = "Failed to build baseline image";
            outcome.diag.add("status", "error");
            outcome.diag.add("error", outcome.error);
            return finish();
        }

        // 7. Reconstruction.
        std::vector<FusionFrame> fusionFrames;
        int refFusionIndex = 0;
        for (int idx : usedIdx) {
            FusionFrame ff;
            ff.jobIndex = idx;
            ff.warp = evals[idx].warp;
            ff.noiseSigma = evals[idx].noise;
            ff.weight = evals[idx].weight;
            ff.isReference = (idx == refIndex);
            if (ff.isReference) refFusionIndex = (int)fusionFrames.size();
            fusionFrames.push_back(ff);
        }
        reportProgress(progress, "Aligning complete", 0.42f);
        bool fusionOk = raw ? fuseRaw(job, cal, refRaw, refGuide, geo, fusionFrames, refFusionIndex, reconPath,
                                      job.mode, outcome.diag, mapProgress(progress, 0.42f, 0.74f), tone.gain)
                            : fuseYuv(job, refYuv, refGuide, geo, fusionFrames, refFusionIndex, reconPath, job.mode,
                                      outcome.diag, mapProgress(progress, 0.42f, 0.74f));
        if (!fusionOk) {
            outcome.error = "Reconstruction failed";
            outcome.diag.add("status", "error");
            outcome.diag.add("error", outcome.error);
            return finish();
        }

        double coverage = 0.0;
        {
            std::string covText = outcome.diag.get("fusion.coverage", "0");
            coverage = std::strtod(covText.c_str(), nullptr);
        }
        std::string klass;
        if (used < 2) {
            klass = "single_frame_fallback";
        } else if (rmsShift >= 0.12 && geo.scale >= 1.25 && coverage >= 0.20) {
            klass = "super_resolution";
        } else {
            klass = "multi_frame_fusion";
        }
        outcome.diag.add("result.class", klass);
        outcome.diag.add("result.aiAssisted", false);

        // 8. Optional neural refinement (secondary).
        bool aiUsed = false;
        if (job.aiEnabled && !job.aiParam.empty() && !job.aiBin.empty()) {
            Diag aiDiag;
            AiRefineResult ai = refineWithAi(reconPath, finalPath, geo.outW, geo.outH, job.aiAlpha, job.aiParam,
                                             job.aiBin, aiDiag, mapProgress(progress, 0.74f, 0.94f));
            outcome.diag.add("ai.requested", true);
            outcome.diag.add("ai.status", ai.status);
            outcome.diag.add("ai.backend", ai.backend);
            outcome.diag.add("ai.alpha", job.aiAlpha);
            outcome.diag.add("ai.milliseconds", ai.milliseconds, 1);
            if (ai.ok) {
                aiUsed = true;
                outcome.diag.add("ai.used", true);
                outcome.diag.add("ai.proxyWidth", ai.proxyW);
                outcome.diag.add("ai.proxyHeight", ai.proxyH);
                outcome.diag.add("ai.tiles", ai.tiles);
                outcome.diag.add("result.aiAssisted", true);
            } else {
                outcome.diag.add("ai.used", false);
                if (!copyFile(reconPath, finalPath)) {
                    outcome.error = "Failed to save fallback final image";
                    outcome.diag.add("status", "error");
                    outcome.diag.add("error", outcome.error);
                    return finish();
                }
            }
        } else {
            outcome.diag.add("ai.requested", job.aiEnabled);
            outcome.diag.add("ai.used", false);
            outcome.diag.add("ai.status", job.aiEnabled ? "model_paths_missing" : "disabled");
            if (!copyFile(reconPath, finalPath)) {
                outcome.error = "Failed to save final image";
                outcome.diag.add("status", "error");
                outcome.diag.add("error", outcome.error);
                return finish();
            }
        }
        (void)aiUsed;

        auto t1 = std::chrono::steady_clock::now();
        double ms = std::chrono::duration<double, std::milli>(t1 - t0).count();
        outcome.diag.add("processing.milliseconds", ms, 1);
        outcome.diag.add("status", "ok");
        outcome.diag.add("error", "");
        outcome.ok = true;
        reportProgress(progress, "Done", 1.0f);
        return finish();
    }
}

ProcessOutcome runPipeline(const std::string& jobPath, const ProgressFn& progress) {
#if defined(__cpp_exceptions) || defined(__EXCEPTIONS)
    try {
        return runPipelineImpl(jobPath, progress);
    } catch (const std::bad_alloc&) {
        ProcessOutcome outcome;
        outcome.ok = false;
        outcome.error = "Out of memory during reconstruction";
        outcome.diag.add("status", "error");
        outcome.diag.add("error", outcome.error);
        outcome.diag.write(pathJoin(dirName(jobPath), "result.txt"));
        return outcome;
    } catch (const std::exception& e) {
        ProcessOutcome outcome;
        outcome.ok = false;
        outcome.error = std::string("Processing exception: ") + e.what();
        outcome.diag.add("status", "error");
        outcome.diag.add("error", outcome.error);
        outcome.diag.write(pathJoin(dirName(jobPath), "result.txt"));
        return outcome;
    } catch (...) {
        ProcessOutcome outcome;
        outcome.ok = false;
        outcome.error = "Unknown processing error";
        outcome.diag.add("status", "error");
        outcome.diag.add("error", outcome.error);
        outcome.diag.write(pathJoin(dirName(jobPath), "result.txt"));
        return outcome;
    }
#else
    return runPipelineImpl(jobPath, progress);
#endif
}

} // namespace dz
