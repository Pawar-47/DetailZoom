# Real-world and synthetic test results

## Status

Physical-device rows below are **pending**: this repository's CI has no physical Android
device with a real camera, and no sample photographs have been fabricated. Fill these rows
using [TEST_PROTOCOL.md](TEST_PROTOCOL.md) on hardware.

## Synthetic engine results (updated by CI)

The native engine CI job generates deterministic synthetic RAW/YUV bursts with known
ground truth and writes `ci-out/native-report.md` / `.json` plus 1:1 comparison crops as
workflow artifacts. Link the latest green workflow run here when available:

- Latest workflow: see GitHub Actions for commit `main`.
- Metrics table: generated per run (not hand-written). Gates: RAW static PSNR gain ≥ 1.0 dB
  and positive SSIM gain; YUV static gain ≥ 0.5 dB; low-light gain ≥ 0.8 dB; alignment error
  ≤ 0.25 px; moving-object ghost MAE ≤ 0.04 and within 0.015 of baseline; tripod classified
  `multi_frame_fusion` without PSNR regression > 0.15 dB; single frame classified
  `single_frame_fallback`.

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
