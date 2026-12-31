# Real-device test protocol

This protocol covers the testing the automated CI cannot do: physical camera hardware, real
optics, HAL behaviour, Vulkan, thermals and comparison with the stock camera. Results must be
recorded as measured. Do not mark a row passed without files and timings.

## 1. Devices

Minimum matrix:

| Role | Device | Notes to record |
|---|---|---|
| Telephoto + flagship | OnePlus 7T (or regional equivalent) | Whether physical telephoto ID opens directly or logical fallback is used; RAW support; firmware build |
| Main-camera-crop mid-range | Xiaomi Mi 10T Lite 5G | No telephoto; verify honest crop + multi-frame classification and output size |
| Low-end / memory saver | Representative ≤4 GB RAM device | Profile tier, burst frames, output resolution, OOM behaviour |
| Mid-range | Representative 6 GB device | Profile tier, thermal throttling, AI timing |
| Flagship | Representative ≥8 GB device | Vulkan backend, AI timing, 12 MP output |

For each device record in the app Info screen: buildInfo, profile tier, RAM/cores, each lens
dump (id, parent, focal, active array, RAW, manual sensor/post, OIS, AF, hardware level,
capture format and size once opened), and whether tele opens directly or falls back.

## 2. Subjects and conditions (from the brief)

Test every subject at multiple zoom levels (1×, 2×, highest useful stop, and an intermediate
stop; on tele devices also tele at 1× within-lens and its maximum):

1. Distant building facades and architectural details (window grids, brick, cornices).
2. Fine text and distant signs (legible and borderline-legible lettering).
3. Tree branches and leaves (fine high-frequency detail, wind motion).
4. Birds and wildlife (moving subject; single burst vs static scene).
5. Moon and other distant high-contrast objects (Moon mode and Super Res mode).
6. Fine fabric and textured surfaces (weave, knit, printed patterns).
7. Moving people and vehicles (expect reference preservation and no ghosting).
8. Night scenes and low-light objects (Low light mode and Super Res mode).
9. Handheld and stable/tripod captures (tripod: expect multi-frame fusion label, not SR).

For each: capture the same scene with (a) the stock camera at comparable zoom/framing and
(b) DetailZoom in each relevant mode/config (Super Res, Low light, Moon, Tripod; AI off and AI
on where available). Keep lighting, distance, focus point and framing as comparable as
possible. Use a tripod for the static comparison if available, plus handheld runs. Avoid
changing zoom between DetailZoom and the stock comparison within the same scene.

## 3. Capture procedure

1. Install the CI-built APK from the workflow artifact (`app-debug.apk` or release APK).
2. Grant camera permission. Confirm Info screen shows expected lenses and capture format.
3. For each subject/zoom: set mode, lens/zoom stop, AI toggle; keep defaults otherwise.
4. Hold still until the stability pill reads Steady (or let auto steady wait complete).
5. Tap focus on the target detail; wait for lock, then press shutter.
6. Wait for processing to complete. Save/export the three JPEGs from `Pictures/DetailZoom/`
   and export/copy the metadata shown in Compare (or screenshot it).
7. Repeat for stock camera. Record stock zoom and whether it is optical or digital.
8. Note ambient light, handheld/tripod, wind, moving subjects, device temperature, battery
   level, and any banner/fallback messages.

## 4. Inspection and metrics

* Inspect 1:1 crops at native resolution (not resized previews) on a larger screen; keep the
  three variants separate: Original baseline, Multi-frame reconstruction, Final (AI on).
* Compare against the stock camera image at matched field of view; align crops if needed.
* Evaluate and record per test:
  * Real detail / texture retention (windows, lettering, weave, feathers, lunar maria).
  * Noise level and character.
  * Ghosting, double edges, smeared motion, occlusion artefacts.
  * Edge halos, oversharpening, wax/plastic surfaces, repeated or invented patterns.
  * Colour accuracy and white balance consistency between burst frames.
  * Processing time (native diagnostic) and perceived capture-to-result latency.
  * Thermal/battery observations after a 10-shot session.
  * Labels: optical vs sensor crop + SR; result class; single-frame fallback; AI disclosure.
* Controlled ground-truth scenes (optional but encouraged): print a resolution/text chart or
  display a test pattern on a monitor at a distance; where a high-resolution reference exists,
  compute PSNR/SSIM on registered crops using the saved original/recon/final JPEGs.

## 5. Defect acceptance checklist

A test fails if any of these is severe:

- Output is only bicubic/bilinear enlargement with no measurable or visible gain over the
  original baseline in a static, textured scene with good sampling diversity.
- Output is labelled super-resolution when only one frame was used or shifts were zero.
- Moving objects leave visible ghosts/double edges in the multi-frame image.
- AI output shows invented repeated patterns, fake text, synthetic feathers/building detail
  while AI is claimed to be optical; disclosure missing.
- Colours shift strongly between original, reconstruction and final.
- App crashes, ANRs, OOMs, or reports success while files are missing/corrupt.
- Tele lens is claimed while the image was taken from the logical/main fallback without note.
- Zoom range claims exceed what the output pixels/detail support.

## 6. Results recording

Copy [REAL_WORLD_TEST_RESULTS.md](REAL_WORLD_TEST_RESULTS.md) entries into a report, attach
file names or hashes for stock / original / recon / final images, and state explicitly which
rows are pending. The repository's CI cannot populate physical-device rows; it must remain
honest about that.

## 7. Automated coverage in CI (what is already checked)

* Host build of the C++ engine, synthetic ground-truth bursts for RAW static, YUV static,
  RAW low light, RAW zero-shift tripod, RAW moving object, RAW single-frame fallback.
* Gates: PSNR/SSIM improvement thresholds, alignment error bound, moving-object ghost MAE,
  truthful result classification, no regression on tripod/single-frame.
* Android debug + minified release build, JVM unit tests for zoom math, profiles, moon
  detector, subject tracker and CFA mapping.
* NCNN host smoke inference of the bundled model (when the engine CI step succeeds).

Synthetic tests validate the reconstruction math and classification logic only. They do not
replace real optics, HAL behaviour, device performance or stock-camera comparison.
