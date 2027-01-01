# DetailZoom — Engineering Plan and Requirements Ledger

This document is the line-by-line response to the product brief. It is written before
implementation and is updated if reality forces a design change. Nothing here is a claim
that a device test has passed: device-dependent items are explicitly marked.

## 1. Goal and done condition

**Goal.** A complete, standalone, offline native Android camera that produces zoom photographs
with genuinely recovered detail by combining multiple sub-pixel-shifted sensor observations
(Bayer RAW when available, YUV otherwise), with an optional conservative neural refinement
stage, and that never represents plain cropping/interpolation as super-resolution.

**Done condition.**

1. A buildable Android project in this repository (`./gradlew assembleDebug` produces an APK).
2. Camera2 app with live zoom preview, manual/auto lens selection, tap focus, EV, burst
   capture, on-device reconstruction, progress, gallery and before/after comparison.
3. A C++/NDK reconstruction core that (a) ingests RAW or YUV bursts, (b) estimates global
   affine + local tile flow, (c) rejects bad frames and unreliable tiles, (d) reconstructs on
   a higher-resolution grid from real samples, (e) preserves an honest baseline, and (f) reports
   diagnostics used to label the result truthfully.
4. Optional NCNN/Vulkan (CPU fallback) neural refinement of the reconstructed image with
   off switch, blend strength, tiling, proxy-scale execution and disclosure.
5. Capability-based device profiles, explicit fallbacks, no silent downgrade.
6. Repeatable automated engine tests on synthetic ground-truth bursts plus an ncnn smoke
   test, run in GitHub Actions.
7. Real-world test protocol, result template, and documented limitations. Real-device captures
   are marked as pending until performed on hardware (OnePlus 7T, Xiaomi Mi 10T Lite and
   representative devices).

## 2. Audit of existing project (Stage 1)

The chat started outside any project. The project folder was empty when created
(`DetailZoom`, git repository). There is no pre-existing app, camera code, native code,
assets or build configuration to preserve. The only pre-existing artefact is the empty git
repository. Therefore no existing behaviour is at risk, and every file below is new.

## 3. Requirements ledger (brief → implementation → verification)

| ID | Requirement (brief) | Planned implementation | Verification |
|---|---|---|---|
| R1 | Genuine computational SR, not crop+sharpen | Scatter-fusion of real RAW/YUV samples on HR grid, affine+tile alignment, robust weighting | Synthetic GT test: PSNR/SSIM vs bicubic > threshold; coverage/diversity diagnostics |
| R2 | Inspect/research MFSR, IPOL, RAW Bayer, registration, fusion, denoise, classical/neural SR, NCNN, Camera2 | `docs/RESEARCH.md`; algorithms implemented in `app/src/main/cpp/core` | Design review against cited papers; code-linked decisions |
| R3 | Inspect licences/dependencies/weights | `docs/THIRD_PARTY.md`; only NCNN (BSD-3) + Real-ESRGAN general x4v3 weights (BSD-3) | Files included in repo; ncnn version pinned in Gradle; model files committed with licences |
| R4 | Verify Android suitability, memory, ABIs, GPU | arm64-v8a + armeabi-v7a + x86_64, prebuilt NCNN, CPU fallback, profile caps, proxy-scale AI | CI builds all ABIs; AI smoke test; runtime capability fallbacks |
| R5 | Intelligent frame acquisition | Camera2 RAW/YUV ImageReaders; 3A lock via manual values/lock flags; fixed exposure/WB/focus; burst length by profile/mode; per-frame metadata + timestamps; quality/alignment frame rejection | Unit-test job metadata; synthetic rejection tests; device protocol |
| R6 | RAW when supported/beneficial; else best stream | Auto: RAW_SENSOR if advertised and session config succeeds; on failure recreate YUV session; user override | Session fallback code + diagnostics; device protocol |
| R7 | Do not depend on hand movement alone; tripod support | Tripod/stable mode, gyro stability indicator, sampling-diversity diagnostic; honest label when no subpixel diversity | Synthetic zero-shift test labelled multi-frame denoise; device protocol |
| R8 | Accurate sub-pixel alignment | Coarse normalised cross-correlation (coarsest pyramid level, parabola-refined) → robust affine Lucas–Kanade pyramid → per-tile residual flow + confidence; affine+local warp; tile masks | Synthetic known subpixel shift test (max error ≤ 0.25 px); motion test |
| R9 | Moving objects, occlusions, no ghosting | Tile correlation/confidence, per-sample photometric consistency weight vs reference, reference fallback | Synthetic moving-object test checks ghost energy and PSNR |
| R10 | Genuine MFSR per Google MFSR principles | RAW: direct Bayer-domain scatter into HR RGB without prior demosaic; robust noise-aware weights; edge-aware guided fill; YUV: HR luma scatter + guided chroma; back-projection/regularization | GT tests on RAW and YUV; reported PSNR/SSIM gain |
| R11 | Confidence-aware reconstruction, graceful fallback | Coverage weights; reconstruction class (SR / fusion / single-frame); fallback to reference if frames fail; UI disclosure | Forced-failure unit tests; diagnostics in compare screen |
| R12 | AI restoration secondary, optional, conservative | NCNN realesr-general-x4v3; luminance-only proxy-scale residual; clamp, structure-consistency mask, blend alpha; tiles with overlap; Vulkan + CPU fallback; independent toggle | NCNN smoke test; build verification; device benchmark protocol |
| R13 | No invented detail presented as optical | Save baseline/recon/final separately; metadata + UI disclosure; AI label | Storage checks; compare screen; docs |
| R14 | Adaptive zoom/hardware inspection | Enumerate logical + physical back cameras; focal lengths, active array, RAW, YUV sizes, burst/OIS/AF/AE/AWB, manual sensor, flash; runtime device profile | Unit tests for classification/zoom math; info panel shows actual dump |
| R15 | Use telephoto when appropriate; main otherwise; cautious multi-camera fusion | Explicit lens options (main, tele) from physical cameras; physical camera open with logical fallback; no cross-camera pixel fusion claimed | Enumeration code; OnePlus 7T / Mi 10T Lite protocol |
| R16 | Honest zoom range, type labels | All back lenses identified (ultra-wide/main/tele); physical cameras that the OS will not open directly fall back to the logical camera with a stated matching crop; stops up to 100× equivalent, labelled Optical / Sensor crop + multi-frame SR / Digital crop + multi-frame SR (upscaled); output grid fills the profile pixel cap | Unit tests; UI badges |
| R17 | Responsive live preview | Camera2 repeating preview + crop-region zoom only; gyro and occasional small snapshots for stability/moon/tracking; no full pipeline in preview | Code review; device profile checks |
| R18 | Separate higher-quality still pipeline | Full burst + native reconstruction only on shutter | Architecture; device tests |
| R19 | Preview does not imply detail already recovered | UI says "Burst preview"; final result shown after processing; no fake live enhancement | UI code; screenshots (not run in CI) |
| R20 | Advanced zoom stabilisation | Gyro RMS stability meter, optional auto steady wait/countdown, subject-centred framing via tap/tracker, overview mini-map (static full-FOV reference + crop box), optional subject tracker; OIS left enabled; no EIS=OIS claims | Unit-test gyro math; UI state; device protocol |
| R21 | Super Resolution Zoom mode | Primary mode; all above | GT tests + device protocol |
| R22 | Moon mode | Preview snapshot moon detector (bright compact disk, dark background, circularity); EV reduction + AF infinity where supported; fixed burst; luminance-only restrained contrast; no stock texture | Unit test detector on synthetic bitmap; device protocol |
| R23 | Low-Light Zoom | Exposure bias, locked longer exposure within range, extra frames, noise-weighted fusion, stronger AI denoise option | Low-light noisy synthetic test; device protocol |
| R24 | Tripod/Stable capture | Stability detection, extra frames, auto steady wait, low-motion handling + honest labels | Zero-shift test; device protocol |
| R25 | Fully offline | No INTERNET permission; model + NCNN in APK; no network code | Manifest audit; code search |
| R26 | C++/NDK core, Kotlin app | `app/src/main/cpp` + Kotlin/Compose | Build |
| R27 | Memory/thermal/performance | Profile caps, disk-backed bursts, one-frame-at-a-time registration/fusion, native cap checks, progress callback, no full-pipeline preview | Code review; device benchmark protocol |
| R28 | Budget/mid/flagship; capability profiles, not device names | `DeviceProfile` from RAM/cores/low-RAM/hardware level/RAW/Vulkan; profiles control burst/output/AI | Unit tests for profile boundaries; info panel |
| R29 | OnePlus 7T tele + Mi 10T Lite main-crop | Lens enumeration + fallback; docs protocol per device; not hard-coded | Device protocol (pending hardware) |
| R30 | No silent digital-crop substitution | Every result records input format, frames accepted, scale, sampling diversity, class; UI badges; limited fallback labelled | Diagnostics in result.txt, UI, compare screen |
| R31 | Image authenticity: avoid sharpening/halo/wax/ghost etc. | No aggressive unsharp; edge-aware fill; sample fidelity; conservative AI blend; baseline comparison | GT visual artefacts + metrics; device protocol |
| R32 | Preserve original; save enhanced separately; before/after | `_original.jpg` (bicubic baseline + reference), `_recon.jpg` (MFSR), optional `_final.jpg`; gallery compare slider; metadata | Save code; device protocol |
| R33 | Disclosure if AI adds uncertain detail | UI label, metadata, compare screen, docs text; AI output never labelled optical | UI + metadata |
| R34 | Polished minimal camera UI | Full-bleed viewfinder, zoom stops/pinch, shutter, gallery, lens, focus/EV, stabilisation, progress, settings, mode/type badges | Compose code; screenshot requires device (not run) |
| R35 | Testing: subjects, stock app comparison, native resolution, metrics, sample results | Automated GT tests + documented real-world protocol for all 9 subjects and static/moving; results template; in-app metadata export | CI artifacts; protocol; results pending hardware |
| R36 | Required 8 stages | This plan maps Stages 1–8 with exit conditions | Section 9 |
| R37 | Non-negotiables | Audit list in Section 10 | Review + tests |

## 4. Research summary and technical decisions

Full notes are in [RESEARCH.md](RESEARCH.md). Decisions that shape the code:

1. **Primary engine: RAW-domain burst MFSR-inspired reconstruction (custom C++).**
   Google MFSR (Wronski et al., SIGGRAPH 2019) merges CFA RAW burst frames into RGB on a
   higher-resolution grid, jointly demosaicing, denoising and super-resolving with robust
   kernels and local motion handling. The IPOL 2023/460 reproduction by Lafenetre, Facciolo
   and Eboli confirms the method and its ≈2× linear practical limit, and documents that a
   faithful implementation is substantial (non-rigid registration, kernel regression, ~30 ms
   per frame on its setup, Python/desktop). It is not an Android library. **Decision:** implement
   a compact, Android-oriented variant in C++: direct Bayer scatter fusion into RGB, robust
   sample weights, affine + local tile registration, edge-aware guided fill and regularization,
   with a YUV luma+chroma path for devices without useful RAW. The output is 2× linear over
   the selected crop when pixels permit and sampling diversity exists; never claimed beyond it.
2. **No OpenCV.** The official OpenCV Android SDK would add tens of MB and Java/JNI friction;
   our needed operations (coarse NCC, affine LK, tile flow, guided filtering, bicubic)
   are implementable in a few thousand lines and testable on host. **Rejected:** OpenCV/BoofCV.
3. **Sub-pixel registration.** Coarse normalised cross-correlation on the coarsest pyramid level
   (parabola sub-pixel refinement), robust Gauss–Newton affine alignment on the pyramid, then
   tile residual translation with robust weights. Phase correlation was tried first but showed
   small-shift bias on aliased sensor guides, so the coarse stage uses NCC (the FFT helper
   remains in the core for testing). Fallback to identity/reference on low correlation.
   **Rejected:** pure gyroscope alignment (drift, no scene motion), feature matching only
   (sparse, no subpixel dense model).
4. **Fusion.** Normalized weighted splatting with bilinear footprint on an HR grid, per-sample
   outlier weights against the reference, tile confidence zeroing, channel-specific
   reliability, edge-preserving data-fidelity smoothing (guided by fused G/luma), guided
   red/blue color-difference propagation, soft tone mapping. No unsharp masking.
5. **AI stage: NCNN 20250503 (BSD-3) + `realesr-general-x4v3` (BSD-3 weights via Real-ESRGAN
   v0.3.0, ncnn conversion from TransparentLC release).** NCNN has official Android Vulkan
   prebuilts and CPU fallback. Real-ESRGAN x4plus (67 MB weights) is too heavy on mobile;
   `realesr-general-x4v3` is 4.86 MB and general-photo oriented. It is **not** the primary
   engine. AI runs on a proxy capped at ~0.9 MP input with 192 px tiles (+16 px padding), takes
   only a clamped luminance residual with gradient-consistency gating, blends at user-controlled
   alpha (default 0.35), and can be disabled. **Rejected:** full-resolution Real-ESRGAN online (too
   slow), stock `realesrgan-x4plus` (size/compute), CPU-only neural engine as default, cloud AI
   (disallowed), TFLite as primary runtime (no advantage here; NCNN Vulkan is mature for this model).
6. **Camera2, not CameraX.** RAW_SENSOR bursts, per-frame capture results, physical camera IDs,
   manual 3A locking and precise crop-region control are required; CameraX RAW is limited.
   Compose UI with a TextureView preview (matrix-corrected).
7. **minSdk 29.** Scoped storage without legacy permission, logical multi-camera API 28+
   available, Android 10+ covers target devices (OnePlus 7T shipped Android 10, Mi 10T Lite
   Android 11). Devices below API 29 are not supported (documented limitation).
8. **Burst size and output size from profile.** High: 12 MP output, RAW 10 frames; Mid: 8 MP,
   RAW 7; Low: 6 MP, RAW 5. The output grid always fills the profile cap (scale =
   sqrt(cap/cropPixels), up to 256×) so a zoomed photo is saved at 12/8/6 MP rather than shrinking
   with crop factor: the engine keeps its 2× reconstruction core and fills the rest by guided
   interpolation, labelled as upscaled beyond 2×. Low-light/tripod add up to +2 frames (cap 12).
9. **Storage.** MediaStore `Pictures/DetailZoom`; names include session id, variant and mode.
   Baseline, reconstruction and final saved separately. Index in app files for gallery UI;
   images survive app data clear; no storage permission.

## 5. Architecture

### 5.1 Repository layout

```
app/
  build.gradle.kts
  src/main/AndroidManifest.xml
  src/main/assets/models/realesr-general-x4v3.{param,bin}
  src/main/cpp/
    CMakeLists.txt
    core/        # portable C++ engine (host-testable)
    jni/         # JNI bridge
  src/main/java/com/pawar47/detailzoom/
    camera/      # enumeration, Camera2 controller, profiles, gyro, preview analysis
    capture/     # burst job format + writer
    engine/      # JNI binding + result parser
    storage/     # MediaStore, gallery index
    ui/          # Compose screens and theme
    model/       # shared data classes
  src/test/      # JVM unit tests
native-tests/    # host CMake build, synthetic tests, ncnn smoke
scripts/         # host synthetic generator/checks (used by CI)
docs/            # plan, research, protocol, third-party, results template
.github/workflows/android-ci.yml
```

### 5.2 Capture → result data flow

1. `CameraEnumerator` reads characteristics and builds `LensOption` list + capabilities.
2. `DeviceProfileFactory` classifies LOW/MID/HIGH from memory class, RAM, cores, low-RAM flag,
   hardware level, RAW and Vulkan availability.
3. Preview session: TextureView surface + repeating request with crop region. OIS stays on.
   Gyro monitor measures angular speed → stability meter. Optional small TextureView snapshots
   feed moon detection and NCC subject tracker; overview map uses a cached full-FOV snapshot.
4. Shutter → optional steady wait (countdown) → precapture/AF → lock 3A values → N requests
   with fixed exposure/ISO/WB/focus → `ImageReader` callbacks write compact frames to
   `cacheDir/capture-<id>/` and record per-frame metadata.
5. On-device job file (`job.txt`, flat key=value) written by Kotlin.
6. JNI `nativeProcess(jobPath, progressCallback)` runs the C++ pipeline:
   - parse job, validate caps;
   - load frames, build guide luma, score blur/exposure, reject unusable frames;
   - coarse NCC + robust affine pyramid + tile local flow + confidence; reject frames
     with weak correlation; compute sampling diversity;
   - allocate HR accumulators (RAII release); splat samples (RAW Bayer-aware or YUV);
   - guided fill/regularization, color pipeline, tone map, output baseline, reconstruction;
   - optional NCNN tile refinement → final RGBA;
   - write `baseline.rgba`, `recon.rgba`, `final.rgba` (if AI), `result.txt`.
7. Kotlin encodes JPEG(s) into MediaStore, preserves originals/recon/final, writes index
   metadata, opens Compare screen. Temp capture frames are deleted after processing.

### 5.3 Job file (flat key=value, versioned)

```
version=1
format=raw|yuv
frame.count=N
frame.i.file=f0.raw
frame.i.width=4000
frame.i.height=3000
frame.i.timestamp=...
frame.i.exposureNs=...
frame.i.iso=...
frame.i.wb=...
frame.i.ccm=...
frame.i.focusDistance=...
frame.i.black=...
frame.i.white=...
frame.i.cfa=0..3
frame.i.colorSpace=...
crop.x=..., crop.y=..., crop.width=..., crop.height=...
output.width=..., output.height=...
mode=super|moon|lowlight|tripod
ai.enabled=0|1
ai.alpha=0.35
ai.param=/path/...
ai.bin=/path/...
minFrames=1
```

Crop and frame coordinates are always full-frame coordinates. The engine computes output
dimensions itself from crop × scale capped by maxOutputPixels and writes them to result.txt;
Kotlin uses those values to decode RGBA. (Job may pass maxOutputPixels and desiredScale.)

### 5.4 Native core modules

* `math_utils`: clamp, bilinear sampling, color conversions, Catmull–Rom bicubic, Gaussian
  blur, box downsample.
* `fft`: radix-2 complex FFT + phase correlation peak with parabolic subpixel fit (retained
  helper; coarse alignment uses NCC after synthetic tests exposed phase-correlation shift bias).
* `registration`: luma pyramid, robust affine LK, tile flow grid (tile 48 guide px, stride 24),
  confidence, median smoothing.
* `fusion`: RAW/YUV splatting, channel reliability, guided diffusion, color-difference
  propagation, tone mapping, baseline builder.
* `ai_refine`: NCNN loader (Vulkan when available, CPU fallback), proxy-scale tiled 4×
  inference, residual extraction, structure-consistency gate, overlap-add blending.
* `pipeline`: job parsing, stage progress, diagnostics, error handling (no exceptions cross JNI).

### 5.5 Threading and memory

* Camera callbacks on a dedicated `HandlerThread`.
* JNI processing on a single-threaded background dispatcher; progress callback updates
  `StateFlow`.
* Frame data lives on disk, not on the Java heap. Native loads one frame at a time for
  registration and one at a time during splatting. Accumulators are four float planes
  (R,G,B,W) at output size: 12 MP → 192 MB, plus guide/working buffers ~100 MB; Low profile
  (6 MP → 96 MB) fits budget devices. Allocation failures are caught and returned as a
  diagnostic; Kotlin falls back to saving the baseline and showing an explicit error/limitation.
* AI proxy (≤ ~0.9 MP input, downscaled from output) keeps NCNN compute bounded; 192 px input
  tiles with 16 px padding and feathered valid regions.

## 6. Algorithm specification (implementation contract)

### 6.1 Frame preparation and rejection

* RAW: subtract per-channel black, scale by 1/(white−black). Guide luma = half-res average of
  the two green sites per 2×2 block (coordinate scale 0.5 relative to raw pixels). Frame
  metadata retains CFA, black/white, WB gains, 3×3 CCM.
* YUV: compact planar I420; guide luma = Y. Chroma fused at half-resolution.
* Rejection: exposure clipping fraction > 0.65 or mean < 0.015 → reject; blur score (mean
  absolute Laplacian at guide resolution) below 0.30× reference → reject; alignment correlation
  below 0.35, unstable affine (scale outside 0.90–1.10, rotation > ~5°, shear > 0.08) or flat
  frame → reject. Always keep the sharpest best-exposed frame as reference. 1 frame minimum.
* Reference selection: per-frame score = (sharpness + ε) × exp(−3 × clipFraction), penalising
  very dark/bright frames; best score wins and is kept regardless of the alignment gate.

### 6.2 Registration

Guide images are used (half-res raw or full-res YUV) after two passes of [1 2 1]/4 binomial
smoothing for the global stage. Crop margins are excluded near edges for flow estimation. Steps
per frame:
1. Coarse translation by exhaustive normalised cross-correlation on the coarsest pyramid level
   (~32 px wide) with standardised luma; peak refined with a separable parabola (sub-pixel).
   Overlap must cover at least 20% of the coarse level. Phase correlation was the original
   design and remains in `fft`, but the synthetic tests showed small-shift bias on aliased guides.
2. Robust affine Gauss–Newton on pyramid levels up to 2048 px: warp ref→frame; centred
   parameterisation q = p + tc + S(p − c) (translation decoupled from linear terms); normalized
   luma; Huber weights (δ = 0.12); up to 18 iterations/level; weak prior pulling S toward zero.
3. Reject frame if final correlation < 0.35, affine is non-finite/outside scale 0.90–1.10,
   |rotation| > 0.09 rad or |shear| > 0.08.
4. Tile residual flow at full guide resolution: tiles 48 px (64 px above 3 MP guide), stride half
   the tile; 2-param translation LK initialized from global warp; up to 5 iterations; correlation
   computed before/after; refined value accepted only when it improves correlation (> 0.008 and
   > 0.5) and tile has sufficient gradient energy; grid is 3×3 median-filtered. Low-confidence
   tiles keep global warp; weak tiles reduce fusion weight. Moving objects are down-weighted by
   the reference-anchored photometric gate, while the reference remains intact.
5. Diagnostics: per-frame global shift (in raw/input pixels), affine matrix, final correlation,
   RMS residual, accepted/rejected reason, RMS shift diversity, coverage estimate.

### 6.3 Fusion (RAW)

For every accepted frame, for every raw pixel within an expanded crop region:
* color c = CFA[(x&1)+2*(y&1)] (with pattern mapping);
* normalize, apply WB gain (per run; if invalid use gray-world gains computed from ref);
* map frame coordinate → reference coordinate using inverse global affine and local flow;
  map to HR coordinate via output scale; skip if outside HR bounds+1;
* reliability = frameWeight × tileConfidence × photometricWeight, where photometricWeight
  = 1 / (1 + q²), q = |sample − reference same-channel bilinear sample| / max(0.035, 3σnoise);
  the reference is evaluated at the global-warped position so local flow cannot hide a moving
  object. Reference pixels always have weight 1;
* add sample×weight to the channel accumulator using bilinear splatting weights; add weight
  to the channel-specific weight plane. To keep memory bounded at 12 MP, weights are stored as
  `uint16` normalized fixed-point per channel while RGB accumulators are float: 3 float +
  3 uint16 ≈ 192 MB total.
* normalized per-channel value Vc = Accc / max(Wc, eps).
* guide Y = normalized G; fallback to reference green bilinear where W is tiny.
* Solve for green: minimize Σ Wg (g−Vg)² + λ Σ exp(−|∇Y|²/(2σ²))(g_p−g_q)² via 12 red-black
  Gauss–Seidel sweeps (λ = 0.10, σ = 0.08 in p95-normalised guide units). This preserves
  observed samples and smooths only missing/noisy gaps along edges.
* Red/blue: solve for colour difference d_c = c−g with data term Wc(Vc−Vg−d_c)² and the same
  edge-guided smoothness (guide Y), initialized with a reference-anchored colour-difference
  prior at every HR pixel (reference WB-linear R−G / B−G sampled bilinearly), then c = g + d_c.
  This transfers edge structure from the denser green channel without inventing independent
  texture and keeps colour faithful where no burst sample landed.
* Tone: shared exposure/tone gain with the baseline (no RAW back-projection pass in v1; the
  YUV path uses iterative back-projection).

### 6.4 Fusion (YUV)

* Register on Y. Splat Y samples onto HR grid with the same robust weighting/outlier gating and
  guided smoothing (guide Y itself), then run 3 iterations of iterative back-projection that
  re-assert the observed gated Y samples with clamped residuals (β = 0.55, clamp ±0.20).
* Fuse U and V at half output resolution using the same warps and robust weights; missing chroma
  filled by normalised diffusion. Upsample chroma to HR with a guided filter using HR luma as
  guide, convert BT.601 full-range YUV to RGB. No claim of reconstructed chroma detail beyond
  interpolation.
* Baseline: reference Y bicubic at output size with bilinear chroma, BT.601 conversion.

### 6.5 Colour and tone (RAW)

1. Linearize; multiply WB gains; apply CCM (if valid, sanitise to [0,4], fallback identity);
   clamp negatives softly.
2. Exposure normalization: compute robust white point (99.5th percentile of linear luma over
   the reference frame crop) and scale to 0.82; apply a soft shoulder above 0.75
   (0.75 + 0.25·(1−exp(−(c−0.75)/0.35))); sRGB OETF. No saturation boost, no sharpening.
   The same gain is shared by the baseline and reconstruction. Moon mode adds restrained
   luminance local contrast to the reconstruction (radius max(2, min(w,h)/64), amount 0.16,
   clamped ±0.08); baseline is never artificially enhanced.

### 6.6 Baseline

Reference frame alone, same crop, same output dimensions and same tone chain. RAW: bilinear
demosaic at reference resolution, separable Catmull–Rom bicubic interpolation in linear light,
then CCM and tone. YUV: bicubic luma, bilinear chroma. Saved as `_original.jpg` and described as
"Original frame — conventional digital zoom baseline", not as the stock camera's output.

### 6.7 Neural refinement (secondary)

* Proxy scale p = min(1.0, sqrt(0.9 MP / output pixels)), so the network input never exceeds
  ~0.9 MP. Downscale reconstruction luma (bilinear) to the proxy; process in tiles of 192 px
  with 16 px padding (6 px valid-region expansion). NCNN input `data` is 3-channel planar float
  luma replicated to R=G=B, output `output` 3-channel 4×; 4×4 area average of the three channels
  → AI proxy luma.
* Residual r = clamp(Y_ai − Y_in, ±0.08). Structure-consistency gate: on flat input (|∇Y_in| <
  0.004) gate = 0.35; otherwise cosine similarity between input and AI gradients mapped through
  clamp((cos − 0.15)/0.60) and strength clamp(|∇Y_in|/0.03 + 0.3), gate = 0.25 + 0.75·c·s.
* Upsample gated residual to output resolution (bilinear), add α × r × gate to all three sRGB
  channels (luminance shift, no chroma change). Final = recon + delta. Diagnostics record
  backend, alpha, proxy size, tile count, AI time.
* Failure/timeouts: final = recon; diagnostic ai.status records the reason. Vulkan failure
  retries once on CPU.

### 6.8 Reconstruction classification and truthfulness

* `super_resolution`: ≥2 accepted frames, RMS sub-pixel shift ≥ 0.12 input px, output scale
  ≥ 1.25 and fusion coverage ≥ 0.20.
* `multi_frame_fusion`: ≥2 frame cases without enough shift diversity/scale/coverage
  (denoise/fusion only, e.g. tripod).
* `single_frame_fallback`: 1 accepted frame; output is guided interpolation + denoise; UI
  explicitly says "Single-frame fallback — no multi-frame super-resolution".

## 7. Camera pipeline details

* **Lenses.** Enumerate all back cameras. Add top-level logical camera(s); add physical camera
  IDs of logical cameras whose focal length differs > 1.25× (tele) from main and that expose
  output streams; dedupe. Label Main/Tele by equivalent focal length relative to widest
  non-ultra camera. Opening a physical ID that fails falls back to its parent logical ID and
  records "logical fallback" in the UI info. No cross-camera pixel fusion in v1 (documented
  rejection: calibration/timing/colour risk).
* **Formats.** Auto attempts RAW if advertised; session with preview + RAW reader. If session
  configuration fails, closes and retries preview + YUV reader. YUV reader size = largest
  YUV_420_888 <= profile input cap (8 MP on LOW/MID? 12 MP on HIGH) and <= 12 MP; aspect nearest
  4:3. RAW size = RAW_SENSOR stream size.
* **Burst lock.** Wait up to 1.5 s for an AE-converged preview metering result (or take the
  latest result at timeout). Capture exposure, ISO, frame duration, focus distance, WB gains
  and CCM from that result. If MANUAL_SENSOR and MANUAL_POST_PROCESSING are advertised:
  CONTROL_AE_MODE OFF with fixed SENSOR_EXPOSURE_TIME / SENSOR_SENSITIVITY /
  SENSOR_FRAME_DURATION, AWB lock flag on, AF OFF with the captured focus distance (0 = infinity
  when auto Moon focus is on). Otherwise fall back to AE_MODE ON with AE_LOCK/AWB_LOCK flags and
  record a warning. For YUV also request EDGE_MODE_OFF, NOISE_REDUCTION_MODE_MINIMAL and
  COLOR_CORRECTION_ABERRATION_MODE_OFF. Capture N requests (TEMPLATE_STILL_CAPTURE, full sensor
  crop, OIS on if supported) with per-frame TotalCaptureResult stored; timeout =
  max(12 s, 2.6 s × N) + 350 ms grace; partial bursts ≥ 1 frame are processed. Preview repeating
  request is restored after the burst. EV bias from the selected mode (Moon −1.7 EV, Low light
  −0.3 EV) is applied to preview before the burst; bursts add extra frames for Low light and
  Tripod (+2 each, cap 12).
* **Frame writer.** RAW: compact 16-bit LE little-endian width×height (row stride stripped).
  YUV: compact planar I420 (half-res U/V, pixel stride handled). Synchronous write on camera
  handler; close image immediately. Cache frames under `cacheDir/burst-<timestamp>/`.
* **Preview zoom.** `SCALER_CROP_REGION`: centered or subject-centred; size = activeArray /
  zoomWithinLens (aspect kept to active array); clamped. OIS stays enabled for preview; video
  stabilisation disabled for stills to avoid unknown crop metadata (documented). No sensor
  switching during pinch; lens chosen by chips/stops. Preview orientation follows Camera2Basic
  `configureTransform` (display rotation only; the camera buffer already carries the natural
  orientation transform) and the viewfinder aspect is the upright preview aspect. Saved outputs
  are rotated clockwise by `(sensorOrientation - displayRotation + 360) % 360` before saving so
  photos and the compare view are upright. Tap/tracker coordinates are mapped from upright
  preview axes to sensor axes before crop mapping.
* **Camera features.** Tap-to-focus/EV region mapped to active array; EV slider within
  advertised range; OIS state shown; focus lock optional button. No flash in v1 (zoom subjects
  are distant; documented).
* **Stability.** Gyroscope (if present) at SENSOR_DELAY_GAME; stability = RMS angular speed over
  the last 400 ms below 0.06 / equivalentZoom rad/s. If unstable and Auto-steady-wait is on,
  shutter shows a wait overlay (max 2.2 s) and captures as soon as a stable window with ≥5
  samples occurs or the timeout ends. Indicator is measured, not decorative.
* **Tracking / framing.** Optional subject tracker: tap in the viewfinder sets the focus/EV
  point and, when tracking is enabled and a preview snapshot exists, stores a 17×17 zero-mean
  patch around the tap (160-px snapshot). Each ~650 ms preview snapshot runs an NCC search in a
  ±16 % neighborhood of the last position; score > 0.55 counts as found, three misses reset
  tracking. The crop centre bias moves 55 % toward the tracked point each update while zoomed;
  a marker is drawn at the tracked position. Overview map: static 1× full-FOV preview snapshot
  cached while the camera is at ~1×, showing the current crop rectangle; honest static map.
* **Moon detection.** On each preview snapshot (80-px downsample): find the brightest pixel
  (must be ≥ 0.70), flood-fill a connected component at threshold max(0.58, 0.72 × peak), require
  area fraction 0.2–25 %, bbox fill > 0.48, roundness 0.62–1.42, peak-to-outside contrast > 0.22
  and outside mean < 0.55; report confidence and centre. Auto-suggests Moon mode; in Moon mode
  auto sets EV and infinity focus if "Auto moon settings" is on.

## 8. UI specification

* Single Activity, portrait, edge-to-edge, dark theme. Screens: Camera, Gallery, Compare, Info
  (modal/simple state navigation with BackHandler).
* Camera layout top→bottom: status/inset spacer; top row (mode/type badge, RAW/YUV burst chip,
  Info button); viewfinder (TextureView, center-crop, focus ring, optional overview inset top
  right, stability pill bottom left, tracking marker); gradient control area containing:
  mode chips; lens chips (when >1 lens); zoom stops row + current zoom; EV compact slider
  (collapsible via EV button); shutter row [gallery thumb | shutter ring | AI toggle + settings].
* Capture overlay: progress card above shutter: "Capturing 3/8", "Aligning 2/8", "Reconstructing
  pixels", "AI refinement (Vulkan)", "Saving"; cancel not available during native phase;
  shutter disabled.
* Settings sheet: capture format Auto/RAW/YUV; burst frames Auto/4–12; AI enable; AI strength
  15–50 %; steady wait toggle; overview map toggle; subject tracking toggle; grid toggle;
  auto moon settings toggle; diagnostics/Info button. All choices persisted in SharedPreferences
  (no DataStore dependency).
* Gallery: 2-column grid of final thumbnails from index, date/mode/zoom badges, empty state,
  delete. Tap → Compare.
* Compare: image area (max ~55 % height) with A/B divider, left = Original baseline, right =
  Final (or MFSR/original via chips), pinch zoom/pan synced, reset on double-tap. Below:
  summary chips (mode, lens, equivalent zoom, class, AI on/off), diagnostics key/values,
  disclosure paragraph, buttons Share (final) / Delete. Native resolution available by pinch
  zoom; JPEGs stored full resolution in MediaStore.
* Info screen: device capabilities dump, profile, honest zoom range math, limitations,
  licences, AI disclosure, offline statement.
* Strings in `res/values/strings.xml`; colours/typography in theme files; no hardcoded colour
  constants in screens beyond alpha overlays derived from theme.

## 9. Development stages, milestones and exit checks

Plan-tracking format (agent-task-planning): each milestone has an exit condition and a check.

| Stage | Milestone | Change | Exit condition / check |
|---|---|---|---|
| 1 | M0 Plan+research | docs, licences, CI design | Docs committed; licences fetched (`docs/THIRD_PARTY.md`) |
| 1 | M1 Build skeleton | Gradle project, manifest, CI workflow | CI: `assembleDebug` green |
| 2 | M2 Native core registration+fusion | host-testable C++ engine | Host tests compile; synthetic static RAW test passes PSNR gain gate |
| 2 | M3 YUV+fallback+motion | YUV fusion, rejection, moving test | Host tests: YUV PSNR gain; moving-object ghost gate; alignment error gate |
| 3 | M4 Camera app | Kotlin Camera2 controller, Compose UI | CI: `assembleDebug`, `testDebugUnitTest`; APK artifact |
| 4 | M5 AI refine | NCNN JNI, model, proxy tile refinement, host smoke | CI: ncnn smoke test output dims/finite; APK links ncnn; disabled build also compiles |
| 5 | M6 Profiles+modes+stabilisation | profiles, gyro, moon/tracker, modes, settings, storage, gallery/compare | Unit tests for profiles/zoom/moon/detector; APK builds |
| 6 | M7 Device adaptation | fallback paths, caps, error handling, release build/R8 | `assembleRelease` green; code audit for OOM/bounds |
| 7 | M8 Verification | host tests expanded, docs test protocol/results template | CI green; known limitations listed; real-device results marked pending |
| 8 | M9 Delivery | README, docs, APK artifact, final report | CI run URL + artifact; honest status |

Verification gates used in this environment:
* `./gradlew assembleDebug` (GitHub Actions, JDK 17, SDK 35, NDK 27.2.12479018)
* `./gradlew assembleRelease testDebugUnitTest` (R8 on)
* Host CMake build + synthetic tests (`scripts/run_native_tests.sh` behaviour in CI)
* NCNN model smoke test (host)
* Not runnable here: physical-device camera capture, Vulkan on a real phone, UI screenshots on a
  device/emulator (no emulator/device attached to this chat).

## 10. Non-negotiables audit plan

| Instruction | How satisfied | Verified by |
|---|---|---|
| Not a basic digital zoom app | Burst acquisition + sample-domain fusion + diagnostics/class labels | Core tests; code review |
| Not interpolation as main enhancement | Sample splatting dominates where coverage exists; guided fill only fills gaps; baseline is bicubic for comparison | PSNR gain; implementation |
| Not generic AI upscaler as substitute | AI is optional secondary luminance residual on reconstructed output | Code + UI + docs |
| No fabricated results/claims | Only CI-measured synthetic metrics reported as such; device results left pending | CI logs/artifacts; docs |
| No placeholder camera frames/simulated processing in app | Real Camera2 capture, real native processing; synthetic only in host test harness | Code review |
| No silent crop downgrade | result.txt + UI class/badges; single-frame fallback explicit | Code + tests |
| No online/paid services | No INTERNET permission; bundled model | Manifest search |
| Preserve existing components | None existed; empty repo audited | Section 2 |
| Authenticity over sharpness | No aggressive sharpening; clamped gated AI; preserve 3 variants | Code + protocol |

## 11. Known limitations / open risks (to be finalized after CI)

* Real-device verification is pending hardware. Specifically: OnePlus 7T physical telephoto ID
  openability, Mi 10T Lite logical-only camera behaviour, per-OEM RAW session combinations,
  real gyro thresholds and AI timings. The app reports capability dumps and fallbacks honestly.
* RAW session with preview may be rejected by some HALs; automatic YUV fallback is implemented.
* Some devices expose physical camera IDs that cannot be opened directly; fallback to parent
  logical camera with a visible note.
* Vulkan availability varies; CPU fallback works but AI refinement is slow (proxy scale and
  tiling bound memory; time remains device-dependent).
* `realesr-general-x4v3` can hallucinate textures; mitigation is luminance-only proxy residual,
  clamp, structural gate, low alpha, separate saved recon and off switch. Residual risk exists
  and is disclosed.
* Moon detector is heuristic; false positives/negatives possible. Manual mode always available.
* Overview map is a cached 1× snapshot, not a live second camera stream; labelled as such in UI.
* No flash, no front camera, no video, portrait-only UI, Android 10+.
* Cross-camera fusion is not attempted in v1.
* Multi-frame reconstruction cannot recover detail when lens/sensor MTF or sampling diversity
  is inadequate; labels say so.

## 12. Skill requirements applied

Loaded skills and concrete effect on this work:

| Skill | Concrete requirement applied |
|---|---|
| freemilk-skill-orchestration | Read relevant skills before coding; keep verification ledger |
| agent-task-planning | Milestones with exit conditions (Section 9) |
| agent-verification-gates | Only report checks actually run, after final edit |
| android-gradle-expert | Kotlin DSL, version catalog, R8 minify on release |
| android-feature-implementation | Layer-by-layer implementation and tests |
| android-build-verification | Build + unit tests + lint as gates |
| android-repo-exploration | Empty-repo audit recorded |
| android-jetpack-compose | State hoisting, stable keys, theme tokens |
| android-performance-audit | Memory/profile caps, no eager heavy init, context-safe singletons |
| android-test-strategy | Engine tests at native/host layer; JVM unit tests for pure logic |

Additional skills consulted before final delivery: android-edge-to-edge-predictive-back (window
insets/back handling), android-permissions-security (camera permission, no exported
components except launcher), android-test-strategy/android-unit-testing (pure tests). They will
be loaded before those parts are written and listed in the final report.
