# DetailZoom

DetailZoom is a standalone, offline Android camera for computational super-resolution zoom.
It captures a short burst of camera frames, registers them at sub-pixel precision, reconstructs
one higher-resolution image from the actual sensor samples (Bayer RAW when the device exposes
it, YUV otherwise), and offers an optional, conservative, fully on-device neural refinement.

There is no INTERNET permission, no cloud processing, no account and no paid service.

> Status: implementation is in progress. See [docs/PLAN.md](docs/PLAN.md) for the full
> engineering plan and [docs/RESEARCH.md](docs/RESEARCH.md) for the research decisions.
> Real-device capture verification requires physical Android hardware and is documented in
> [docs/TEST_PROTOCOL.md](docs/TEST_PROTOCOL.md).

## Build

Requirements: JDK 17, Android SDK 35, Android NDK 27.x, CMake 3.22+.

```bash
./gradlew assembleDebug
```

The build downloads two pinned, checksum-verified third-party archives on first use:

* ncnn `20250503` Android Vulkan prebuilt package (BSD-3-Clause) for the optional AI stage.
* `realesr-general-x4v3` ncnn model weights (4.86 MB, Real-ESRGAN BSD-3-Clause weights).

The APK contains the runtime libraries and the model; the app never downloads anything at
runtime.

## Test

GitHub Actions runs:

* `./gradlew assembleDebug assembleRelease testDebugUnitTest`
* Host builds of the pure C++ reconstruction engine, synthetic ground-truth burst tests
  (PSNR/SSIM, alignment error, moving-object ghosting test, RAW and YUV paths), and an ncnn
  model inference smoke test.

Physical-device quality testing follows [docs/TEST_PROTOCOL.md](docs/TEST_PROTOCOL.md).
Captured images are saved under `Pictures/DetailZoom/` with the original baseline,
multi-frame reconstruction and optional AI-refined final image preserved separately.

## Licence

App source: MIT. Third-party components and model terms: [docs/THIRD_PARTY.md](docs/THIRD_PARTY.md).
