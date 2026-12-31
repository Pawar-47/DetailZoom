# Research notes and decisions

Dates: research performed during project setup from the linked primary sources. This file
records what was evaluated, what was chosen, and why alternatives were rejected. Product code
does not copy third-party code; the only third-party binaries/weights are NCNN and the
Real-ESRGAN general x4v3 ncnn model (see THIRD_PARTY.md).

## 1. Handheld Multi-Frame Super-Resolution (Google, Wronski et al., SIGGRAPH 2019)

Sources:
* https://research.google/pubs/handheld-multi-frame-super-resolution/
* https://storage.googleapis.com/gweb-research2023-media/pubtools/5211.pdf (paper; PDF not
  machine-readable in this environment, abstract/claims cross-checked with the research page)
* https://research.google/blog/see-better-and-further-with-super-res-zoom-on-the-pixel-3/

Key facts and implications:
* Creates a complete RGB image directly from a burst of CFA RAW images; no separate demosaic.
  Natural hand tremor gives small sub-pixel offsets. It increases resolution and SNR, and is
  robust to local motion/occlusion. Reported ~100 ms per 12 MP RAW frame on production phones.
* Output resolution is not 100×; the blog calls out "modest zoom factors like 2-3×" and that
  the optical resolution of a wide camera bounds practical magnification. This is why DetailZoom
  limits its computational gain to 2× linear and derives zoom range from captured pixels.
* The blog describes three core mechanisms we implement in compact form: align frames to a
  reference; robustly merge only trustworthy information (reference-anchored rejection avoids
  ghosting); merge along edges rather than across them, balancing detail against noise.
* Google's Pixel implementation uses deliberate OIS "jiggling" on a tripod. Android Camera2
  has no public API to command OIS motion. We do not claim tripod super-resolution without
  sampling diversity: tripod results are labelled multi-frame fusion unless diversity exists.
* Cost: production merges ~8-12 MP frames in ~100 ms/frame optimized C++; a portable NDK
  implementation is expected to take seconds per photo, not milliseconds. We show progress and
  keep preview free of the full pipeline.

## 2. IPOL 2023/460 — Implementing Handheld Burst Super-Resolution

Source: https://edit.ipol.im/pub/art/2023/460/ (direct page fetch hit a TLS error in this
environment; searched indexed article/abstract and summary: Lafenetre, Facciolo, Eboli, IPOL
2023, DOI 10.5201/ipol.2023.460, CC-BY-NC-SA). Related Python implementation:
https://github.com/Jamy-L/Handheld-Multi-Frame-Super-Resolution

Findings:
* Reproducible reference implementation of the SIGGRAPH method with registration, kernel
  regression, noise profiles and up-to-2× practical zoom limit.
* It is desktop/Python-oriented and uses DNG bursts; not an Android library. Its licence
  (CC-BY-NC-SA for the article; code licence must be checked separately) and runtime make it
  unsuitable to embed directly.
* Decision: implement a portable C++/NDK subset of the principles, not a line port. Explicitly
  rejected: embedding Python, using non-commercial code in the app binary.

## 3. RAW Bayer-domain reconstruction vs YUV

Android Camera2 facts (verified from CameraMetadata docs and Camera2 guides):
* `REQUEST_AVAILABLE_CAPABILITIES_RAW` means the device can output RAW buffers and metadata.
  RAW is typically available on FULL/LEVEL_3 devices; LIMITED devices may lack it.
* `ImageFormat.RAW_SENSOR` gives 16-bit Bayer samples. `CameraCharacteristics` supplies
  `SENSOR_INFO_COLOR_FILTER_ARRANGEMENT`, `SENSOR_BLACK_LEVEL_PATTERN`,
  `SENSOR_INFO_WHITE_LEVEL`, `SENSOR_INFO_ACTIVE_ARRAY_SIZE`.
* Capture results expose `SENSOR_EXPOSURE_TIME`, `SENSOR_SENSITIVITY`, `COLOR_CORRECTION_GAINS`,
  `COLOR_CORRECTION_TRANSFORM`, `LENS_FOCUS_DISTANCE`, timestamp, etc.
* `ImageFormat.YUV_420_888` is guaranteed on all devices but is already demosaiced, denoised
  and usually edge-enhanced by the ISP. It is 8-bit and chroma-subsampled.

Decision: RAW first when advertised; the native core has a separate Bayer-domain path that
splats CFA samples directly into RGB on the HR grid (no demosaic-before-SR). YUV is the honest
fallback with luminance super-resolution and guided chroma; metadata records the format. We
request minimal ISP noise reduction/edge enhancement on YUV when supported, but cannot
guarantee OEM ISP bypass.

## 4. Sub-pixel registration, motion and robust fusion

Evaluated: feature matching (ORB/SIFT+homography), dense optical flow, phase correlation,
Lucas–Kanade (LK)/ECC, gyro-only alignment.

* Feature matching is sparse and can fail on foliage/facades; homography RANSAC is useful but
  not sub-pixel-dense over the whole frame. Rejected as sole alignment.
* Dense optical flow (e.g. DIS/Farneback) needs OpenCV or heavy custom code and can smear on
  moving objects. Rejected for v1.
* Gyro-only: no scene-motion handling, drift; rejected as primary, kept for stability UI.
* Chosen: coarse normalised cross-correlation on the coarsest pyramid level (sub-pixel parabola
  refined) → robust pyramidal affine LK → local tile residual translation with robust weights
  and correlation confidence. Phase correlation on a Hann-windowed image was the initial
  choice, but the synthetic sub-pixel tests showed a systematic small-shift bias on aliased
  sensor guides, so the coarse stage moved to NCC; the FFT helper stays in the core. This
  covers hand shift, small rotation/scale, and local translation; unreliable tiles fall back
  to global warp or reference. Reference-anchored photometric outlier weights prevent ghosting
  from moving objects/occlusion. A moving object is not reconstructed in higher resolution
  unless its local motion is consistently aligned; the reference object is preserved.
* Noise-aware weights: frame noise estimate from ISO/exposure metadata plus empirical
  high-frequency MAD; lower-quality/noisier frames contribute less. We do not need per-pixel
  noise calibration of production MFSR, but thresholds derive from estimated noise.

## 5. Fusion and demosaic

Considered: (a) demosaic each frame then multi-frame SR on RGB; (b) classical MAP/POCS with
explicit PSF; (c) direct scatter/drizzle fusion of sensor samples using a wider reconstruction
kernel and edge-aware regularization; (d) neural end-to-end burst SR.

* (a) loses the main MFSR advantage (joint demosaic + SR); rejected as primary.
* (b) needs precise lens PSF and sub-pixel sensor model; fragile across unknown devices.
* (c) chosen. It is essentially robust normalized splatting/drizzle with an edge-aware
  regularizer and color-difference propagation. Genuine SR comes from placing real samples at
  their sub-pixel locations on the HR grid; guided fill only repairs channels/gaps where sample
  weight is low. Diagnostics report coverage and diversity so the app can label limited cases.
* (d) end-to-end learned burst SR is data/device-specific, models are large, and quality claims
  are hard to verify offline; rejected for v1. Neural refinement is secondary only.

## 6. Neural super-resolution and runtimes

Candidates evaluated:
* **Real-ESRGAN (PyTorch, BSD-3-Clause)** — strong general restoration but PyTorch is not
  practical on-device; `RealESRGAN_x4plus` ~67 MB and heavy RRDB compute. It can invent texture
  (a known critique), so it must not be the primary zoom engine.
* **Real-ESRGAN-ncnn-vulkan (MIT wrapper, NCNN runtime)** — C++/Vulkan portable executable, not
  an Android library itself. Its model pipeline (tiling, pre/post padding) informed our wrapper.
* **realesr-general-x4v3** — 1.21 M parameters, 4.86 MB ncnn model, general-scene oriented
  (Real-ESRGAN v0.3.0). Fits mobile memory. NCNN conversion published by TransparentLC in the
  `additional-models` release of realesrgan-gui, with input blob `data`, output `output`, 4×
  pixel-shuffle + residual. Chosen.
* **NCNN 20250503 (BSD-3)** — official Android prebuilt `android-vulkan` static package with
  CMake config per ABI; CPU NEON and Vulkan backends; no runtime dependencies beyond system
  Vulkan. Chosen runtime.
* Rejected: TFLite/LiteRT (no prebuilt model of this quality readily pinned; GPU delegate
  variability), ONNX Runtime Mobile (larger dependency, no benefit for this single model),
  MNN (extra runtime evaluation with no clear advantage), Waifu2x/anime models (wrong domain).
* Real-ESRGAN x4plus was rejected for size/compute; animevideo models rejected as anime-tuned.

Android suitability analysis:
* NCNN prebuilt zip layout (from docs): `${ANDROID_ABI}/lib/cmake/ncnn`; `find_package(ncnn)`
  handles Vulkan dependencies. Verified by CI build.
* Compute bound: x4v3 evaluated at 4× output is expensive at 12 MP. Our design evaluates it on
  a proxy capped at ~0.9 MP input in 192-px tiles and uses only a clamped luminance residual,
  so it refines the MFSR result rather than replacing it. On Vulkan it is expected to be
  seconds; CPU fallback is slower and can be disabled. Timing on real devices is unverified in
  this environment and must be recorded in the test protocol.
* Model licence: Real-ESRGAN repository and weights are BSD-3-Clause; conversion repo code is
  AGPL-3.0 but no code is copied; attribution retained in THIRD_PARTY.md.

## 7. Camera2 multi-camera and lenses

Source: https://developer.android.com/media/camera/camera2/multi-camera and CameraMetadata.

* Since Android 9, logical cameras group physical cameras. `getPhysicalCameraIds()` lists
  physical IDs; each physical ID can have its own characteristics (focal length, sensor size,
  RAW). Some OEMs expose physical cameras as separately openable devices; the guide notes
  simultaneous streams are guaranteed only within documented combinations and extra streams
  require per-device testing.
* Decision: do not fuse pixels across cameras in v1 (exposure/colour/timing calibration risk).
  Use one camera at a time: explicit main/tele lens options (physical ID where available;
  logical fallback), and select strategy by lens and zoom. This directly serves the OnePlus 7T
  telephoto case and avoids the Mi 10T Lite's lack of a tele lens, which just uses main-sensor
  crop + multi-frame SR.
* Zoom via `SCALER_CROP_REGION` is supported broadly. `CONTROL_ZOOM_RATIO` (API 30) is newer;
  crop region is used for consistency. Preview crop changes do not imply detail recovery; the
  UI labels the preview as a framing view and performs the burst reconstruction at shutter.

## 8. Other product decisions

* **Moon mode**: no stock texture. Real exposure/focus control + burst fusion + restrained
  luminance contrast only. Detection is a preview heuristic; manual Moon mode is always usable.
* **Low-light**: fixed long exposure within range + more frames + noise-aware weights; no
  multi-exposure HDR fusion in v1 (keeps alignment/colour consistent).
* **Tripod**: more frames; honest classification when there is no sub-pixel diversity. No
  fake OIS jiggle claim.
* **Stabilisation**: gyro-based measured stability meter and optional auto-wait countdown;
  subject tracking with NCC on small preview snapshots; cached full-FOV overview map. Software
  stabilisation never claimed to replace OIS; OIS remains enabled.
* **Device profiles**: capability-based (RAM class, cores, low-RAM flag, hardware level, RAW,
  Vulkan) — no device-name whitelists. Profiles reduce output megapixels and burst length on
  weaker devices; they do not silently replace the reconstruction with resize.
* **Authenticity**: separate original/recon/final files; no sharpening pass; AI gated and
  disclosed; diagnostics stored and shown.
