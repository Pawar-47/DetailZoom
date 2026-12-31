#!/usr/bin/env python3
"""Runs the native reconstruction engine on synthetic bursts and checks objective gates."""
from __future__ import annotations

import argparse
import json
import math
import shutil
import subprocess
import sys
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

import gen_synthetic_bursts as gen


def load_rgba(path: Path, w: int, h: int) -> np.ndarray:
    data = np.fromfile(path, dtype=np.uint8)
    if data.size != w * h * 4:
        raise RuntimeError(f"{path}: unexpected RGBA size {data.size}, expected {w*h*4}")
    return data.reshape(h, w, 4)[:, :, :3].astype(np.float32) / 255.0


def parse_result(path: Path) -> dict[str, str]:
    result: dict[str, str] = {}
    for line in path.read_text().splitlines():
        if "=" in line:
            k, v = line.split("=", 1)
            result[k] = v
    return result


def gaussian_kernel(size: int = 11, sigma: float = 1.5) -> np.ndarray:
    x = np.arange(size, dtype=np.float32) - (size - 1) / 2.0
    k = np.exp(-0.5 * (x / sigma) ** 2)
    return k / k.sum()


def gauss_filter(img: np.ndarray) -> np.ndarray:
    k = gaussian_kernel()
    r = len(k) // 2
    h, w = img.shape
    padded = np.pad(img, ((0, 0), (r, r)), mode="reflect")
    tmp = np.zeros_like(img)
    for i, weight in enumerate(k):
        tmp += weight * padded[:, i : i + w]
    padded = np.pad(tmp, ((r, r), (0, 0)), mode="reflect")
    out = np.zeros_like(img)
    for i, weight in enumerate(k):
        out += weight * padded[i : i + h, :]
    return out


def psnr(a: np.ndarray, b: np.ndarray) -> float:
    mse = float(np.mean((a - b) ** 2))
    if mse <= 1e-12:
        return 99.0
    return 10.0 * math.log10(1.0 / mse)


def psnr_luma(a: np.ndarray, b: np.ndarray) -> float:
    la = 0.299 * a[..., 0] + 0.587 * a[..., 1] + 0.114 * a[..., 2]
    lb = 0.299 * b[..., 0] + 0.587 * b[..., 1] + 0.114 * b[..., 2]
    return psnr(la, lb)


def psnr_chroma(a: np.ndarray, b: np.ndarray) -> float:
    # Chroma proxies: R-G and B-G chroma differences.
    ca = np.stack([a[..., 0] - a[..., 1], a[..., 2] - a[..., 1]], axis=-1)
    cb = np.stack([b[..., 0] - b[..., 1], b[..., 2] - b[..., 1]], axis=-1)
    return psnr(ca, cb)


def ssim(a: np.ndarray, b: np.ndarray) -> float:
    def luma(x):
        return 0.299 * x[..., 0] + 0.587 * x[..., 1] + 0.114 * x[..., 2]

    x = luma(a)
    y = luma(b)
    c1 = 0.01 ** 2
    c2 = 0.03 ** 2
    mu_x = gauss_filter(x)
    mu_y = gauss_filter(y)
    sigma_xx = gauss_filter(x * x) - mu_x * mu_x
    sigma_yy = gauss_filter(y * y) - mu_y * mu_y
    sigma_xy = gauss_filter(x * y) - mu_x * mu_y
    s = ((2 * mu_x * mu_y + c1) * (2 * sigma_xy + c2)) / (
        (mu_x * mu_x + mu_y * mu_y + c1) * (sigma_xx + sigma_yy + c2)
    )
    return float(np.mean(s))


def make_ground_truth(case_dir: Path, meta: dict, ref_index: int) -> np.ndarray:
    scene = np.load(case_dir / "scene.npy")
    offsets = meta["offsets"]
    dref = offsets[ref_index]
    aligned = gen.fourier_shift(scene, 2.0 * dref["dx"], 2.0 * dref["dy"])
    m = meta["margin"]
    gt = aligned[m : m + meta["outH"], m : m + meta["outW"], :].copy()
    if meta.get("linearScene"):
        gt = gen.linear_to_srgb(gt)
    gt = np.clip(gt, 0, 1).astype(np.float32)
    if meta["carMoving"]:
        ox, oy = meta["carOrigin"]
        step = meta["carStep"]
        gen.draw_car_hr(gt, 2 * (ox + ref_index * step), 2 * oy)
    return np.clip(gt, 0, 1).astype(np.float32)


def ghost_mask(meta: dict, ref_index: int, outW: int, outH: int) -> np.ndarray:
    if not meta["carMoving"]:
        return np.zeros((outH, outW), dtype=bool)
    offsets = meta["offsets"]
    dref = offsets[ref_index]
    ox, oy = meta["carOrigin"]
    step = meta["carStep"]
    cw, ch = meta["carWidth"] * 2, meta["carHeight"] * 2
    mask = np.zeros((outH, outW), dtype=bool)
    ref_car = np.zeros((outH, outW), dtype=bool)

    def paint(x0: int, y0: int, target: np.ndarray, margin: int = 3):
        xa, ya = max(0, x0 - margin), max(0, y0 - margin)
        xb, yb = min(outW, x0 + cw + margin), min(outH, y0 + ch + margin)
        if xb > xa and yb > ya:
            target[ya:yb, xa:xb] = True

    paint(2 * (ox + ref_index * step), 2 * oy, ref_car)
    for k, d in enumerate(offsets):
        if k == ref_index:
            continue
        x_ref = ox + k * step + (dref["dx"] - d["dx"])
        y_ref = oy + (dref["dy"] - d["dy"])
        paint(int(round(2 * x_ref)), int(round(2 * y_ref)), mask)
    return mask & (~ref_car)


def save_comparison(out_path: Path, gt: np.ndarray, baseline: np.ndarray, recon: np.ndarray,
                    final: np.ndarray) -> None:
    h, w, _ = gt.shape
    cw, ch = min(512, w), min(384, h)
    x0, y0 = (w - cw) // 2, (h - ch) // 2
    panels = []
    for arr, label in [(gt, "GT"), (baseline, "Baseline"), (recon, "MFSR"), (final, "Final (AI off)")]:
        crop = (np.clip(arr[y0 : y0 + ch, x0 : x0 + cw], 0, 1) * 255.0 + 0.5).astype(np.uint8)
        im = Image.fromarray(crop)
        d = ImageDraw.Draw(im)
        d.rectangle([0, 0, 150, 18], fill=(0, 0, 0))
        d.text((4, 3), label, fill=(255, 255, 255))
        panels.append(im)
    out = Image.new("RGB", (cw * len(panels), ch))
    for i, p in enumerate(panels):
        out.paste(p, (i * cw, 0))
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out.save(out_path)


def run_single_reference_floor(cli: Path, case_dir: Path, ref_index: int, ghost: np.ndarray, gt: np.ndarray) -> dict:
    """Runs the engine on the reference frame alone in the same burst geometry.

    The moving-object gate compares the multi-frame reconstruction against this floor: if merging
    the other frames introduced ghosting in the moving region, the error there would exceed the
    reference-only reconstruction.
    """
    lines = (case_dir / "job.txt").read_text().splitlines()
    single_lines: list[str] = []
    ref_prefix = f"frame.{ref_index}."
    for line in lines:
        if line.startswith("frame."):
            continue
        if line.startswith("maxFrames="):
            single_lines.append("frame.count=1")
            for orig in lines:
                if not orig.startswith(ref_prefix):
                    continue
                key, value = orig.split("=", 1)
                suffix = key[len(ref_prefix):]
                if suffix == "file":
                    value = "../" + value
                single_lines.append(f"frame.0.{suffix}={value}")
        single_lines.append(line)
    sub = case_dir / "single_ref"
    sub.mkdir(parents=True, exist_ok=True)
    job = sub / "job.txt"
    job.write_text("\n".join(single_lines) + "\n")
    proc = subprocess.run([str(cli), str(job)], capture_output=True, text=True)
    result_file = sub / "result.txt"
    info: dict = {}
    if proc.returncode != 0 or not result_file.exists():
        return info
    res = parse_result(result_file)
    if res.get("status") != "ok":
        return info
    w, h = int(res["result.outputWidth"]), int(res["result.outputHeight"])
    single_recon = load_rgba(sub / "recon.rgba", w, h)
    if single_recon.shape == gt.shape:
        info["psnr"] = round(psnr(single_recon, gt), 4)
        info["ssim"] = round(ssim(single_recon, gt), 5)
        info["ghostMae"] = round(float(np.mean(np.abs(single_recon[ghost] - gt[ghost]))), 5)
    return info


def run_case(cli: Path, case_dir: Path, artifact_dir: Path) -> dict:
    meta = json.loads((case_dir / "meta.json").read_text())
    proc = subprocess.run([str(cli), str(case_dir / "job.txt")], capture_output=True, text=True)
    result_file = case_dir / "result.txt"
    raw_result = result_file.read_text() if result_file.exists() else "(no result.txt)"
    if proc.returncode != 0:
        return {
            "name": meta["name"],
            "passed": False,
            "reason": f"engine exit {proc.returncode}: {proc.stderr.strip()[-1500:]} | result: {raw_result[-800:]}",
            "stdout": proc.stdout,
        }
    result = parse_result(result_file) if result_file.exists() else {}
    if result.get("status") != "ok":
        return {"name": meta["name"], "passed": False, "reason": f"status={result.get('status')} error={result.get('error')}"}
    ref_index = int(result["frames.reference"])
    outW = int(result["result.outputWidth"])
    outH = int(result["result.outputHeight"])
    gt = make_ground_truth(case_dir, meta, ref_index)
    baseline = load_rgba(case_dir / "baseline.rgba", outW, outH)
    recon = load_rgba(case_dir / "recon.rgba", outW, outH)
    final = load_rgba(case_dir / "final.rgba", outW, outH)
    if gt.shape != baseline.shape:
        return {"name": meta["name"], "passed": False, "reason": f"shape mismatch {gt.shape} vs {baseline.shape}"}

    metrics = {
        "name": meta["name"],
        "format": meta["format"],
        "refIndex": ref_index,
        "class": result.get("result.class"),
        "psnrBaseline": round(psnr(baseline, gt), 4),
        "psnrRecon": round(psnr(recon, gt), 4),
        "psnrFinal": round(psnr(final, gt), 4),
        "ssimBaseline": round(ssim(baseline, gt), 5),
        "ssimRecon": round(ssim(recon, gt), 5),
        "coverage": float(result.get("fusion.coverage", "0")),
        "rmsShiftInputPx": float(result.get("alignment.rmsShiftInputPx", "0")),
        "framesUsed": int(result.get("frames.used", "0")),
        "processingMs": float(result.get("processing.milliseconds", "0")),
        "meanGt": round(float(np.mean(gt)), 4),
        "meanBaseline": round(float(np.mean(baseline)), 4),
        "meanRecon": round(float(np.mean(recon)), 4),
        "failed": False,
    }
    metrics["gainPsnr"] = round(metrics["psnrRecon"] - metrics["psnrBaseline"], 4)
    metrics["gainSsim"] = round(metrics["ssimRecon"] - metrics["ssimBaseline"], 5)
    metrics["psnrLumaBaseline"] = round(psnr_luma(baseline, gt), 4)
    metrics["psnrLumaRecon"] = round(psnr_luma(recon, gt), 4)
    metrics["gainLumaPsnr"] = round(metrics["psnrLumaRecon"] - metrics["psnrLumaBaseline"], 4)
    metrics["psnrChromaBaseline"] = round(psnr_chroma(baseline, gt), 4)
    metrics["psnrChromaRecon"] = round(psnr_chroma(recon, gt), 4)
    metrics["gainChromaPsnr"] = round(metrics["psnrChromaRecon"] - metrics["psnrChromaBaseline"], 4)
    for key in ("tone.gain", "debug.toneprepGain", "debug.baselineLinearMean", "debug.baselineOutMean",
                "debug.baselineGain", "debug.reconLinearMean", "debug.lumaP995",
                "debug.baselinePreR", "debug.baselinePreG", "debug.baselinePreB",
                "debug.baselineOutR", "debug.baselineOutG", "debug.baselineOutB",
                "debug.reconPreR", "debug.reconPreG", "debug.reconPreB",
                "debug.reconOutR", "debug.reconOutG", "debug.reconOutB",
                "debug.baselineRawGridMean", "debug.baselineWeightSum",
                "debug.calWbR", "debug.calWbG", "debug.calWbB", "debug.calBlackR", "debug.calBlackG",
                "debug.calBlackB", "debug.calWhite", "debug.calCfa", "debug.calCcm0", "debug.calCcm4",
                "debug.calCcm8"):
        if key in result:
            metrics["diag." + key] = result[key]
    if meta.get("linearScene"):
        lin = gen.srgb_to_linear(gt)
        metrics["gtLinearMean"] = round(float(np.mean(lin)), 4)
        metrics["gtLinearR"] = round(float(np.mean(lin[..., 0])), 4)
        metrics["gtLinearG"] = round(float(np.mean(lin[..., 1])), 4)
        metrics["gtLinearB"] = round(float(np.mean(lin[..., 2])), 4)
    metrics["meanBaseR"] = round(float(np.mean(baseline[..., 0])), 4)
    metrics["meanBaseG"] = round(float(np.mean(baseline[..., 1])), 4)
    metrics["meanBaseB"] = round(float(np.mean(baseline[..., 2])), 4)
    metrics["meanReconR"] = round(float(np.mean(recon[..., 0])), 4)
    metrics["meanReconG"] = round(float(np.mean(recon[..., 1])), 4)
    metrics["meanReconB"] = round(float(np.mean(recon[..., 2])), 4)

    # Alignment accuracy gate for sub-pixel cases (both RAW and YUV paths).
    if not meta["fixedZeroShift"] and not meta["singleFrame"]:
        dref = meta["offsets"][ref_index]
        max_err = 0.0
        checked = 0
        checks = []
        for i, d in enumerate(meta["offsets"]):
            if i == ref_index:
                continue
            if result.get(f"frame.{i}.accepted") != "1":
                continue
            est_x = float(result.get(f"frame.{i}.shiftX", "nan"))
            est_y = float(result.get(f"frame.{i}.shiftY", "nan"))
            exp_x = d["dx"] - dref["dx"]
            exp_y = d["dy"] - dref["dy"]
            max_err = max(max_err, abs(est_x - exp_x), abs(est_y - exp_y))
            checked += 1
            checks.append({"frame": i, "est": [round(est_x, 3), round(est_y, 3)],
                           "expected": [round(exp_x, 3), round(exp_y, 3)],
                           "coarse": [result.get(f"frame.{i}.coarseX"), result.get(f"frame.{i}.coarseY")],
                           "A": [result.get(f"frame.{i}.a00"), result.get(f"frame.{i}.a01"),
                                 result.get(f"frame.{i}.a10"), result.get(f"frame.{i}.a11")]})
        metrics["alignmentMaxErrorPx"] = round(max_err, 4)
        metrics["alignmentCheckedFrames"] = checked
        metrics["alignmentChecks"] = checks
        metrics["refShift"] = [dref["dx"], dref["dy"]]

    reasons: list[str] = []
    klass = result.get("result.class")
    # Exposure honesty: for the linear-scene RAW cases both the single-frame baseline and the
    # reconstruction must be exposed like the ground truth, otherwise PSNR gains are confounded.
    if meta.get("linearScene") and not meta.get("carMoving"):
        if abs(metrics["meanBaseline"] - metrics["meanGt"]) > 0.05:
            reasons.append(f"baseline exposure differs from GT ({metrics['meanBaseline']:.3f} vs {metrics['meanGt']:.3f})")
        if abs(metrics["meanRecon"] - metrics["meanGt"]) > 0.05:
            reasons.append(f"recon exposure differs from GT ({metrics['meanRecon']:.3f} vs {metrics['meanGt']:.3f})")
    if meta["name"] == "raw_static":
        if klass != "super_resolution":
            reasons.append(f"class={klass}, expected super_resolution")
        if metrics["gainPsnr"] < 1.0:
            reasons.append(f"PSNR gain {metrics['gainPsnr']:.2f} dB < 1.0 dB")
        if metrics["gainSsim"] <= 0.0:
            reasons.append("SSIM did not improve over baseline")
        if metrics.get("alignmentCheckedFrames", 0) < 6:
            reasons.append(f"only {metrics.get('alignmentCheckedFrames', 0)} aligned frames checked")
        if metrics.get("alignmentMaxErrorPx", 99.0) > 0.25:
            reasons.append(f"alignment error {metrics.get('alignmentMaxErrorPx'):.3f} px > 0.25 px")
    elif meta["name"] == "yuv_static":
        if klass != "super_resolution":
            reasons.append(f"class={klass}, expected super_resolution")
        if metrics["gainPsnr"] < 0.5:
            reasons.append(f"YUV PSNR gain {metrics['gainPsnr']:.2f} dB < 0.5 dB")
        if metrics["gainSsim"] <= 0.0:
            reasons.append("YUV SSIM did not improve over baseline")
    elif meta["name"] == "raw_lowlight":
        if metrics["gainPsnr"] < 0.8:
            reasons.append(f"low-light PSNR gain {metrics['gainPsnr']:.2f} dB < 0.8 dB")
        if metrics["gainSsim"] <= 0.0:
            reasons.append("low-light SSIM did not improve over baseline")
    elif meta["name"] == "raw_tripod":
        if klass != "multi_frame_fusion":
            reasons.append(f"class={klass}, expected multi_frame_fusion for zero shifts")
        if metrics["psnrRecon"] < metrics["psnrBaseline"] - 0.15:
            reasons.append(f"zero-shift PSNR regressed by {metrics['psnrBaseline'] - metrics['psnrRecon']:.2f} dB")
    elif meta["name"] == "raw_moving":
        gm = ghost_mask(meta, ref_index, outW, outH)
        if gm.any():
            ghost_base = float(np.mean(np.abs(baseline[gm] - gt[gm])))
            ghost_recon = float(np.mean(np.abs(recon[gm] - gt[gm])))
            metrics["ghostMaeBaseline"] = round(ghost_base, 5)
            metrics["ghostMaeRecon"] = round(ghost_recon, 5)
            # Reference-frame-only reconstruction in the same geometry is the no-ghost floor.
            floor = run_single_reference_floor(cli, case_dir, ref_index, gm, gt)
            if "ghostMae" in floor:
                metrics["ghostMaeSingleRef"] = floor["ghostMae"]
                metrics["singleRefPsnr"] = floor.get("psnr")
                metrics["singleRefSsim"] = floor.get("ssim")
                limit = max(0.03, floor["ghostMae"] + 0.008)
                if ghost_recon > limit:
                    reasons.append(
                        f"ghost MAE {ghost_recon:.4f} > reference-only floor {floor['ghostMae']:.4f} "
                        f"+ 0.008 (limit {limit:.4f})")
            else:
                reasons.append("single-reference floor run failed")
            if ghost_recon > ghost_base + 0.015:
                reasons.append(f"ghost MAE {ghost_recon:.4f} exceeds baseline {ghost_base:.4f} + 0.015")
            metrics["ghostMaeLimit"] = round(max(0.03, metrics.get("ghostMaeSingleRef", 0.03) + 0.008), 5)
        if metrics["psnrRecon"] < metrics["psnrBaseline"] - 0.25:
            reasons.append(f"moving-scene PSNR regressed by {metrics['psnrBaseline'] - metrics['psnrRecon']:.2f} dB")
    elif meta["name"] == "raw_single":
        if klass != "single_frame_fallback":
            reasons.append(f"class={klass}, expected single_frame_fallback")
    metrics["passed"] = len(reasons) == 0
    metrics["reason"] = "; ".join(reasons)
    save_comparison(artifact_dir / f"{meta['name']}.png", gt, baseline, recon, final)
    (case_dir / "result.txt").exists() and shutil.copyfile(case_dir / "result.txt", artifact_dir / f"{meta['name']}-result.txt")
    return metrics


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--cli", required=True)
    parser.add_argument("--work", default="ci-out/synth")
    parser.add_argument("--artifacts", default="ci-out/native-artifacts")
    parser.add_argument("--report", default="ci-out/native-report.md")
    parser.add_argument("--generate", action="store_true")
    args = parser.parse_args()
    work = Path(args.work)
    artifacts = Path(args.artifacts)
    artifacts.mkdir(parents=True, exist_ok=True)
    if args.generate:
        subprocess.run([sys.executable, str(Path(__file__).with_name("gen_synthetic_bursts.py")), "--out", str(work)], check=True)

    cases = ["raw_static", "yuv_static", "raw_lowlight", "raw_tripod", "raw_moving", "raw_single"]
    metrics = []
    for name in cases:
        case_dir = work / name
        if not (case_dir / "job.txt").exists():
            metrics.append({"name": name, "passed": False, "reason": "missing generated case"})
            continue
        print(f"=== Running {name} ===", flush=True)
        m = run_case(Path(args.cli), case_dir, artifacts)
        metrics.append(m)
        print(json.dumps({k: v for k, v in m.items() if k not in ("stdout",)}, indent=2), flush=True)

    lines = ["# Native reconstruction synthetic test report", "", "All results below were produced by running the C++ engine on generated synthetic bursts.", ""]
    lines.append("| Case | Class | PSNR base | PSNR recon | ΔPSNR | ΔLumaPSNR | ΔChromaPSNR | SSIM base | SSIM recon | ΔSSIM | Frames | Align err px | Result |")
    lines.append("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|")
    for m in metrics:
        if m.get("failed") or "psnrBaseline" not in m:
            lines.append(f"| {m['name']} | - | - | - | - | - | - | - | - | - | - | - | FAIL: {m.get('reason','')} |")
            continue
        lines.append(
            f"| {m['name']} | {m['class']} | {m['psnrBaseline']:.2f} | {m['psnrRecon']:.2f} | {m['gainPsnr']:+.2f} | "
            f"{m.get('gainLumaPsnr', 0):+.2f} | {m.get('gainChromaPsnr', 0):+.2f} | "
            f"{m['ssimBaseline']:.4f} | {m['ssimRecon']:.4f} | {m['gainSsim']:+.4f} | {m['framesUsed']} | "
            f"{m.get('alignmentMaxErrorPx', float('nan')):.3f} | {'PASS' if m['passed'] else 'FAIL: ' + m.get('reason','')} |"
        )
    ghost = [m for m in metrics if "ghostMaeRecon" in m]
    if ghost:
        lines.append("")
        lines.append("Moving-object ghost gate: ghost-region MAE vs ground truth — " +
                     ", ".join(
                         f"{g['name']}: baseline {g['ghostMaeBaseline']:.4f}, "
                         f"reference-only recon {g.get('ghostMaeSingleRef', float('nan')):.4f}, "
                         f"multi-frame recon {g['ghostMaeRecon']:.4f} "
                         f"(limit {g.get('ghostMaeLimit', float('nan')):.4f})"
                         for g in ghost))
    debug_metrics = [m for m in metrics if any(k.startswith("diag.") for k in m)]
    if debug_metrics:
        lines.append("")
        lines.append("Tone/linear diagnostics:")
        for m in debug_metrics:
            pairs = ", ".join(f"{k[5:]}={v}" for k, v in m.items() if k.startswith("diag."))
            lines.append(f"- {m['name']}: {pairs}")
            extra = ", ".join(
                f"{k}={m[k]}" for k in ("gtLinearMean", "gtLinearR", "gtLinearG", "gtLinearB",
                                        "meanBaseR", "meanBaseG", "meanBaseB",
                                        "meanReconR", "meanReconG", "meanReconB") if k in m)
            if extra:
                lines.append(f"  - channel/linear: {extra}")
        lines.append("")
        for m in metrics:
            if m.get("name") in ("raw_static", "yuv_static") and "alignmentChecks" in m:
                lines.append(f"- {m['name']} alignment checks: refShift={m.get('refShift')} checks={m['alignmentChecks']}")
    lines += ["", "Artifacts: `ci-out/native-artifacts/*.png` (1:1 centre crops, GT | baseline | MFSR | final), full per-case result.txt files."]
    Path(args.report).parent.mkdir(parents=True, exist_ok=True)
    Path(args.report).write_text("\n".join(lines) + "\n")
    Path(args.report).with_suffix(".json").write_text(json.dumps(metrics, indent=2))
    print("\n".join(lines))

    failed = [m["name"] for m in metrics if not m.get("passed")]
    if failed:
        print("FAILED CASES: " + ", ".join(failed), file=sys.stderr)
        return 1
    print("All native synthetic gates passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
