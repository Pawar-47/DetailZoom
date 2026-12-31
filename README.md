# DetailZoom

DetailZoom is a standalone, offline Android camera for computational super-resolution zoom.
It captures a short burst of camera frames, registers them at sub-pixel precision, reconstructs
one higher-resolution image from the actual sensor samples (Bayer RAW when the device exposes
it, YUV otherwise), and offers an optional, conservative, fully on-device neural refinement.

There is no INTERNET permission, no cloud processing, no account and no paid service.

> Status: the app, native reconstruction engine, optional NCNN refinement stage, gallery and
> comparison UI are implemented. Automated verification covers the Android build/unit tests,
> synthetic ground-truth engine tests (RAW and YUV paths), and an on-host NCNN inference smoke
> test; see [docs/PLAN.md](docs/PLAN.md), [docs/RESEARCH.md](docs/RESEARCH.md) and
> [docs/REAL_WORLD_TEST_RESULTS.md](docs/REAL_WORLD_TEST_RESULTS.md). Physical-device capture
> quality has **not** been measured yet: it requires real hardware and the protocol in
> [docs/TEST_PROTOCOL.md](docs/TEST_PROTOCOL.md).

## Build

Requirements: JDK 17, Android SDK 35, Android NDK 27.x, CMake 3.22+, network access on the
first build.

```bash
./gradlew assembleDebug
```

The first build downloads the pinned ncnn `20250503` Android Vulkan prebuilt package
(BSD-3-Clause) from GitHub into `app/build/third_party`; the Gradle task fails if that download
or extraction fails, so a normal APK build always contains the optional AI stage. The
`realesr-general-x4v3` ncnn model (4.85 MB) is committed under `app/src/main/assets/models/`
with its licence in `app/src/main/assets/licenses/`.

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
