# Real-world and synthetic test results

## Status

Physical-device rows below are **pending**: this repository's CI has no physical Android
device with a real camera, and no sample photographs have been fabricated. Fill these rows
using [TEST_PROTOCOL.md](TEST_PROTOCOL.md) on hardware.

## Synthetic engine results (updated by CI)

The native engine CI job generates deterministic synthetic RAW/YUV bursts with known
high-resolution ground truth (lens blur σ = 0.55 HR px, 2×2 sensor integration, sub-pixel
Fourier shifts, Bayer RGGB mosaic with black/white normalisation, quantisation, Gaussian + shot
noise, and one scene with a moving car) and runs the host-built C++ engine on them. It writes
`ci-out/native-report.md` / `.json` plus 1:1 comparison crops as workflow artifacts. The table
below is copied from the latest CI run on `main` (commit `e54fd2d`, run 53033475337); the
per-run report and artifacts are the source of truth. Values are **measured synthetic results
only** and do not claim real-camera quality.

| Case | Class | PSNR base | PSNR recon | ΔPSNR | ΔLumaPSNR | ΔChromaPSNR | SSIM base | SSIM recon | ΔSSIM | Frames | Align err px | Result |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---|
| raw_static | super_resolution | 19.41 | 21.15 | +1.75 | +1.90 | +1.73 | 0.7124 | 0.8447 | +0.1323 | 8 | 0.047 | PASS |
| yuv_static | super_resolution | 25.43 | 26.43 | +0.99 | +1.81 | +0.09 | 0.9147 | 0.9581 | +0.0434 | 8 | 0.025 | PASS |
| raw_lowlight | super_resolution | 16.31 | 18.31 | +2.00 | +1.54 | +2.46 | 0.4081 | 0.4507 | +0.0426 | 10 | 0.180 | PASS |
| raw_tripod | multi_frame_fusion | 20.58 | 21.54 | +0.95 | +1.94 | -0.78 | 0.7277 | 0.8408 | +0.1131 | 6 | n/a | PASS |
| raw_moving | super_resolution | 21.06 | 22.89 | +1.82 | +1.57 | +1.47 | 0.7186 | 0.8347 | +0.1161 | 8 | 0.047 | PASS |
| raw_single | single_frame_fallback | 20.52 | 21.40 | +0.88 | +1.91 | -0.57 | 0.7300 | 0.8353 | +0.1053 | 1 | n/a | PASS |

Moving-object ghost gate (`raw_moving`, ghost-region MAE vs ground truth): single-frame baseline
0.0665, reference-frame-only reconstruction 0.0511, multi-frame reconstruction 0.0420 (limit
0.0591 = reference-only + 0.008). Multi-frame fusion therefore improves the moving region
instead of ghosting into it.

Exposure consistency gate (RAW display mean vs ground truth mean): all baseline and
reconstruction means are within 0.02 of ground truth (gate 0.05).

Gates enforced by `scripts/run_native_tests.py`:

- RAW static: class `super_resolution`; PSNR gain ≥ 1.0 dB; SSIM gain > 0; at least 6 aligned
  frames checked with worst |estimated − expected| shift error ≤ 0.25 px; exposure consistency
  for all linear-scene RAW cases.
- YUV static: class `super_resolution`; PSNR gain ≥ 0.5 dB; SSIM gain > 0.
- Low light: PSNR gain ≥ 0.8 dB; SSIM gain > 0.
- Tripod (zero shift): class `multi_frame_fusion`; reconstruction PSNR ≥ baseline − 0.15 dB
  (no fake super-resolution claim when there is no sub-pixel diversity).
- Moving object: ghost-region MAE ≤ max(0.03, reference-only reconstruction ghost MAE + 0.008)
  and ≤ baseline + 0.015; PSNR ≥ baseline − 0.25 dB.
- Single frame: class `single_frame_fallback`.

Notes and limits of this evidence:

- Synthetic tests run with `ai.enabled=0`; they validate the reconstruction engine, not the AI
  stage. The optional NCNN refinement is covered separately by a host smoke test that loads the
  bundled `realesr-general-x4v3` model, runs tiled 4× inference and checks finite output/mean
  and pixel changes. On-device Vulkan/CPU timing and visual behaviour of the AI stage remain
  device-protocol items.
- Raw tripod and single-frame cases show a small chroma-PSNR regression versus the single-frame
  baseline (about −0.8 and −0.6 dB) while luma, overall PSNR and SSIM improve; this is reported
  as measured rather than hidden.
- Alignment is verified on synthetic frames in the range ±1.3 px; larger handheld shifts and
  rotations rely on the coarse NCC search and pyramid and must be validated on real devices.
- Processing times in the host report are desktop CI timings, not phone timings.

## Real-device matrix (pending hardware)

| Device | Firmware | Lens used | Tele opened directly? | Capture format | Mode | Zoom stop | Subject | Test date | Stock camera file | Original baseline | Multi-frame | Final | PSNR/SSIM (if chart) | Processing ms | Verdict | Notes |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| OnePlus 7T |  | Main / Tele |  | RAW / YUV | Super Res |  | Building facade |  |  |  |  |  |  |  |  | PENDING |  |
| OnePlus 7T |  | Tele |  |  | Super Res |  | Fine text |  |  |  |  |  |  |  |  | PENDING |  |
| OnePlus 7T |  | Main |  |  | Moon |  | Moon |  |  |  |  |  |  |  |  | PENDING |  |
| Xiaomi Mi 10T Lite |  | Main | n/a |  | Super Res |  | Building facade |  |  |  |  |  |  |  |  | PENDING |  |
| Xiaomi Mi 10T Lite |  | Main | n/a |  | Low light |  | Night scene |  |  |  |  |  |  |  |  | PENDING |  |
| Low-end device |  | Main |  |  | Super Res |  | Fabric |  |  |  |  |  |  |  |  | PENDING |  |
| Mid-range device |  | Main |  |  | Super Res |  | Foliage |  |  |  |  |  |  |  |  | PENDING |  |
| Flagship device |  | Main/Tele |  |  | Super Res |  | Moving people |  |  |  |  |  |  |  |  | PENDING |  |
| Any device + tripod |  | Main |  |  | Tripod |  | Building facade |  |  |  |  |  |  |  |  | PENDING |  |

## Subject checklist (pending hardware)

| # | Subject | Handheld | Tripod/stable | Moving variant | AI off | AI on | Notes |
|---|---|---|---|---|---|---|---|
| 1 | Distant building facades / architecture | PENDING | PENDING | n/a | PENDING | PENDING |  |
| 2 | Fine text / distant signs | PENDING | PENDING | n/a | PENDING | PENDING |  |
| 3 | Tree branches / leaves | PENDING | PENDING | PENDING (wind) | PENDING | PENDING |  |
| 4 | Birds / wildlife | PENDING | PENDING | PENDING | PENDING | PENDING |  |
| 5 | Moon / distant high-contrast objects | PENDING | PENDING | n/a | PENDING | PENDING |  |
| 6 | Fine fabric / textured surfaces | PENDING | PENDING | n/a | PENDING | PENDING |  |
| 7 | Moving people / vehicles | PENDING | n/a | PENDING | PENDING | PENDING |  |
| 8 | Night / low-light objects | PENDING | PENDING | PENDING | PENDING | PENDING |  |
| 9 | Handheld vs stable capture | PENDING | PENDING | n/a | PENDING | PENDING |  |

## Known checks not possible in this environment

- Physical camera capture, RAW session combos per OEM, actual telephoto openability.
- Real Vulkan/CPU timing and thermal behaviour of NCNN refinement on phones.
- Real-device UI screenshots and gesture checks (no emulator/device attached to this chat).
- Stock-camera comparison images.
- Runtime behaviour of MediaStore saving, JPEG orientation and gallery loading on device.
