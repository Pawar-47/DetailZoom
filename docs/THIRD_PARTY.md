# Third-party components and licences

DetailZoom app source is MIT-licensed. The following third-party components are used or
bundled. No third-party source code is copied into the app source; only the listed binaries,
model weights and dependencies are used.

| Component | Version / source | Licence | Use / redistribution |
|---|---|---|---|
| NCNN | `20250503` prebuilt Android Vulkan and Ubuntu 24.04 packages, https://github.com/Tencent/ncnn/releases/tag/20250503 | BSD-3-Clause (third-party notices inside `LICENSE.txt`, including zlib/BSD-2 components) | Native inference runtime linked into `libdetailzoom_core.so` (Android) and host smoke test; NCNN licence text bundled in app assets under `licenses/ncnn-LICENSE.txt` |
| Real-ESRGAN model weights `realesr-general-x4v3` | Real-ESRGAN v0.3.0 weights (Xintao Wang et al., https://github.com/xinntao/Real-ESRGAN, BSD-3-Clause); ncnn `.param`/`.bin` conversion from https://github.com/TransparentLC/realesrgan-gui/releases/tag/additional-models | BSD-3-Clause (weights/repository). Conversion repository code is AGPL-3.0; no code is copied | Model files bundled at `app/src/main/assets/models/realesr-general-x4v3.param` and `.bin` (4.86 MB). Attribution in app Info screen and this file |
| AndroidX / Jetpack Compose / Lifecycle / Activity | Maven Central / Google Maven, versions pinned in `gradle/libs.versions.toml` | Apache-2.0 | App framework/UI dependencies |
| Kotlin stdlib and coroutines | Maven Central, versions pinned | Apache-2.0 | App language/runtime |
| Gradle | 8.9 wrapper distribution | Apache-2.0 | Build tool (not redistributed) |
| Android NDK / SDK | Build environment | Apache-2.0 / Android SDK terms | Build only |

## Model licence notes

Real-ESRGAN's `LICENSE` (BSD-3-Clause, Copyright (c) 2021, Xintao Wang) is included verbatim in
`app/src/main/assets/licenses/realesrgan-LICENSE.txt` and reproduced here:

```
BSD 3-Clause License

Copyright (c) 2021, Xintao Wang
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are met:

1. Redistributions of source code must retain the above copyright notice, this
   list of conditions and the following disclaimer.

2. Redistributions in binary form must reproduce the above copyright notice,
   this list of conditions and the following disclaimer in the documentation
   and/or other materials provided with the distribution.

3. Neither the name of the copyright holder nor the names of its
   contributors may be used to endorse or promote products derived from
   this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS "AS IS"
AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE
IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT HOLDER OR CONTRIBUTORS BE LIABLE
FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL
DAMAGES (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR
SERVICES; LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER
CAUSED AND ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY,
OR TORT (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
```

The NCNN licence text is copied to `app/src/main/assets/licenses/ncnn-LICENSE.txt`.

## Research references (not bundled)

* Wronski et al., "Handheld Multi-Frame Super-Resolution", ACM TOG 38(2), 2019.
* Lafenetre, Facciolo, Eboli, "Implementing Handheld Burst Super-resolution", IPOL 2023,
  DOI 10.5201/ipol.2023.460 (article CC-BY-NC-SA; no article text/code bundled).
* Android Camera2 multi-camera guide and `CameraMetadata` reference.
* Real-ESRGAN (BSD-3-Clause), Real-ESRGAN-ncnn-vulkan (MIT), NCNN (BSD-3-Clause).
