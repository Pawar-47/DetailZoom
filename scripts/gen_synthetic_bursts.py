#!/usr/bin/env python3
"""Generates deterministic synthetic Bayer/YUV bursts with high-resolution ground truth.

The simulation models lens blur, 2x sensor pixel integration, sub-pixel camera shifts,
CFA mosaicing, quantisation, Gaussian/shot noise, and (for one case) a moving object that
must not be ghosted into the static reconstruction.

This harness validates the native reconstruction engine; it is not a substitute for
real-device camera testing (see docs/TEST_PROTOCOL.md).
"""
from __future__ import annotations

import argparse
import json
import math
import os
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont

LR_W = 512
LR_H = 384
OUT_W = LR_W * 2
OUT_H = LR_H * 2
MARGIN = 40
RAW_BLACK = 64
RAW_WHITE = 4095
CAR_W = 28
CAR_H = 18


def gaussian_blur(arr: np.ndarray, sigma: float) -> np.ndarray:
    if sigma <= 0:
        return arr
    radius = int(math.ceil(3.0 * sigma))
    x = np.arange(-radius, radius + 1, dtype=np.float32)
    kernel = np.exp(-0.5 * (x / sigma) ** 2)
    kernel /= kernel.sum()
    h, w, c = arr.shape
    padded = np.pad(arr, ((0, 0), (radius, radius), (0, 0)), mode="reflect")
    acc = np.zeros_like(arr)
    for i, weight in enumerate(kernel):
        acc += weight * padded[:, i : i + w, :]
    padded = np.pad(acc, ((radius, radius), (0, 0), (0, 0)), mode="reflect")
    out = np.zeros_like(arr)
    for i, weight in enumerate(kernel):
        out += weight * padded[i : i + h, :, :]
    return out


def fourier_shift(img: np.ndarray, dx: float, dy: float) -> np.ndarray:
    """Shifts image content by (+dx right, +dy down) pixels using Fourier phase ramp."""
    if abs(dx) < 1e-9 and abs(dy) < 1e-9:
        return img.copy()
    h, w = img.shape[:2]
    fy = np.fft.fftfreq(h)[:, None]
    fx = np.fft.fftfreq(w)[None, :]
    phase = np.exp(-2j * np.pi * (fx * dx + fy * dy))
    if img.ndim == 3:
        phase = phase[:, :, None]
    spectrum = np.fft.fft2(img, axes=(0, 1))
    return np.real(np.fft.ifft2(spectrum * phase, axes=(0, 1))).astype(np.float32)


def load_font(size: int) -> ImageFont.ImageFont:
    candidates = [
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
        "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
        "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    ]
    for path in candidates:
        if os.path.exists(path):
            try:
                return ImageFont.truetype(path, size)
            except Exception:
                pass
    return ImageFont.load_default()


def make_scene(width: int, height: int, seed: int) -> np.ndarray:
    rng = np.random.default_rng(seed)
    yy, xx = np.mgrid[0:height, 0:width].astype(np.float32)
    # Sky to ground gradient with subtle colour variation.
    t = np.clip(yy / max(1, height - 1), 0, 1)
    sky = np.stack(
        [
            0.22 + 0.45 * t,
            0.30 + 0.34 * t,
            0.46 + 0.20 * (1 - t) + 0.05 * t,
        ],
        axis=-1,
    )
    base = (sky * 255).astype(np.uint8)
    pil = Image.new("RGB", (width, height))
    pil.paste(Image.fromarray(base))
    draw = ImageDraw.Draw(pil)

    def rect(x0, y0, x1, y1, fill):
        draw.rectangle([x0, y0, x1, y1], fill=tuple(int(c * 255) for c in fill))

    def line(x0, y0, x1, y1, fill, width=1):
        draw.line([x0, y0, x1, y1], fill=tuple(int(c * 255) for c in fill), width=width)

    # Distant buildings with fine repetitive windows (SR should resolve the grids).
    rect(70, 150, 360, 560, (0.55, 0.47, 0.40))
    rect(60, 140, 370, 156, (0.30, 0.26, 0.23))
    for wy in range(176, 548, 12):
        for wx in range(86, 350, 10):
            lit = rng.random() < 0.18
            col = (0.92, 0.82, 0.45) if lit else (0.18 + 0.1 * rng.random(), 0.22, 0.28)
            rect(wx, wy, wx + 6, wy + 8, col)
            draw.rectangle([wx, wy, wx + 6, wy + 8], outline=(40, 32, 28))
    # Fine architectural hatching on the facade edge.
    for k in range(0, 120, 3):
        line(330 + k * 0.25, 170, 330 + k * 0.25, 540, (0.78, 0.70, 0.58), 1)

    rect(430, 70, 800, 470, (0.36, 0.44, 0.52))
    rect(420, 56, 810, 78, (0.20, 0.24, 0.30))
    for wy in range(96, 456, 18):
        for wx in range(448, 784, 14):
            col = (0.12, 0.17, 0.22) if (wx // 14 + wy // 18) % 3 else (0.70, 0.84, 0.95)
            rect(wx, wy, wx + 8, wy + 12, col)
            line(wx + 4, wy, wx + 4, wy + 12, (0.25, 0.31, 0.37), 1)
    # Diagonal bracing.
    for k in range(0, 5):
        line(440 + k * 84, 80, 500 + k * 84, 460, (0.85, 0.72, 0.42), 1)

    # Striped high-frequency panel (aliasing stress).
    rect(820, 74, 1050, 300, (0.95, 0.78, 0.18))
    for sx in range(822, 1048, 4):
        rect(sx, 76, sx + 1, 298, (0.07, 0.07, 0.08))

    # Adaptive-style line-pair target with converging bars.
    rect(820, 322, 1050, 560, (0.92, 0.92, 0.90))
    for i, period in enumerate([12, 9, 7, 5, 4, 3]):
        y = 344 + i * 34
        for x in range(836, 1034, period):
            rect(x, y, x + max(1, period // 2 - 1), y + 22, (0.06, 0.06, 0.07))

    # Signage text (fine lettering; checks for invented lettering).
    title_font = load_font(30)
    small_font = load_font(16)
    tiny_font = load_font(11)
    draw.text((90, 584), "DETAIL 2026", fill=(245, 240, 228), font=title_font)
    draw.text((370, 590), "ZOOM TEST 4.8x", fill=(250, 215, 110), font=small_font)
    draw.text((90, 630), "fine text: 0123456789 ABCDEFGHIJKLM", fill=(230, 232, 236), font=small_font)
    draw.text((90, 658), "station  platform  07:45  gate B12", fill=(210, 215, 222), font=tiny_font)

    # Foliage-like ground with random fine twigs/leaves.
    rect(0, 690, width, height, (0.16, 0.28, 0.14))
    for _ in range(2100):
        x = int(rng.integers(0, width))
        y = int(rng.integers(690, height))
        col = (
            0.12 + 0.28 * rng.random(),
            0.30 + 0.40 * rng.random(),
            0.10 + 0.20 * rng.random(),
        )
        r = int(rng.integers(1, 3))
        draw.ellipse([x, y, x + r, y + r], fill=tuple(int(c * 255) for c in col))
    for _ in range(90):
        x = int(rng.integers(0, width))
        y = int(rng.integers(640, height - 4))
        line(x, y, x + int(rng.integers(-12, 13)), y - int(rng.integers(12, 48)), (0.25, 0.20, 0.12), 1)

    # Concentric rings and tiny dots.
    for radius in range(6, 44, 4):
        draw.ellipse([610 - radius, 600 - radius, 610 + radius, 600 + radius], outline=(235, 235, 235))
    for _ in range(500):
        x = int(rng.integers(0, width))
        y = int(rng.integers(0, 690))
        if 690 < y:
            continue
        c = int(rng.integers(20, 240))
        draw.point((x, y), fill=(c, c, c))

    arr = np.asarray(pil).astype(np.float32) / 255.0

    # Micro-texture: high-frequency chirp patches (real luminance detail below LR Nyquist).
    patch_y0, patch_y1 = 600, 686
    patch_x0 = 810
    patch_x1 = min(width, patch_x0 + 290)
    py, px = np.mgrid[patch_y0:patch_y1, patch_x0:patch_x1].astype(np.float32)
    chirp_freq = 0.45 + 0.09 * (px - patch_x0)
    chirp = 0.10 * np.sin(px * 0.35 + py * 0.2 + chirp_freq * (px - patch_x0) * 0.9)
    for c in range(3):
        arr[patch_y0:patch_y1, patch_x0:patch_x1, c] = np.clip(
            arr[patch_y0:patch_y1, patch_x0:patch_x1, c] + chirp, 0, 1
        )

    # Fine random chroma/luma speckle on the text sign board to test detail-preserving denoise.
    speck = rng.normal(0, 0.025, size=(80, 240, 3)).astype(np.float32)
    arr[578:658, 80:320, :] = np.clip(arr[578:658, 80:320, :] + speck, 0, 1)
    return np.clip(arr, 0, 1).astype(np.float32)


def srgb_to_linear(arr: np.ndarray) -> np.ndarray:
    a = np.clip(arr, 0.0, 1.0)
    return np.where(a <= 0.04045, a / 12.92, ((a + 0.055) / 1.055) ** 2.4).astype(np.float32)


def linear_to_srgb(arr: np.ndarray) -> np.ndarray:
    a = np.clip(arr, 0.0, 1.0)
    return np.where(a <= 0.0031308, a * 12.92, 1.055 * (a ** (1.0 / 2.4)) - 0.055).astype(np.float32)


def downsample2(arr: np.ndarray) -> np.ndarray:
    h, w, c = arr.shape
    return arr.reshape(h // 2, 2, w // 2, 2, c).mean(axis=(1, 3)).astype(np.float32)


def add_sensor_noise(lr: np.ndarray, rng: np.random.Generator, sigma: float, shot: float) -> np.ndarray:
    noise = rng.normal(0.0, sigma, size=lr.shape).astype(np.float32)
    if shot > 0:
        noise += rng.normal(0.0, 1.0, size=lr.shape).astype(np.float32) * np.sqrt(np.clip(lr, 0, 1)) * shot
    return np.clip(lr + noise, 0.0, 1.0).astype(np.float32)


def draw_car_lr(img: np.ndarray, x: int, y: int) -> None:
    h, w, _ = img.shape
    x0, y0 = max(0, x), max(0, y)
    x1, y1 = min(w, x + CAR_W), min(h, y + CAR_H)
    if x1 <= x0 or y1 <= y0:
        return
    sub = img[y0:y1, x0:x1]
    sh, sw, _ = sub.shape
    sub[:, :] = (0.82, 0.16, 0.12)
    sub[int(sh * 0.22) : int(sh * 0.58), int(sw * 0.22) : int(sw * 0.78)] = (0.15, 0.25, 0.36)
    sub[int(sh * 0.70) :, : int(sw * 0.18)] = (0.05, 0.05, 0.06)
    sub[int(sh * 0.70) :, -int(sw * 0.18) :] = (0.05, 0.05, 0.06)
    sub[:, :2] = (0.95, 0.85, 0.35)
    sub[:, -2:] = (0.95, 0.25, 0.15)


def draw_car_hr(img: np.ndarray, x: int, y: int) -> None:
    h, w, _ = img.shape
    cw, ch = CAR_W * 2, CAR_H * 2
    x0, y0 = max(0, x), max(0, y)
    x1, y1 = min(w, x + cw), min(h, y + ch)
    if x1 <= x0 or y1 <= y0:
        return
    sub = img[y0:y1, x0:x1]
    sh, sw, _ = sub.shape
    sub[:, :] = (0.82, 0.16, 0.12)
    sub[int(sh * 0.22) : int(sh * 0.58), int(sw * 0.22) : int(sw * 0.78)] = (0.15, 0.25, 0.36)
    sub[int(sh * 0.70) :, : int(sw * 0.18)] = (0.05, 0.05, 0.06)
    sub[int(sh * 0.70) :, -int(sw * 0.18) :] = (0.05, 0.05, 0.06)
    sub[:, :3] = (0.95, 0.85, 0.35)
    sub[:, -3:] = (0.95, 0.25, 0.15)


def mosaic_raw(lr: np.ndarray) -> np.ndarray:
    h, w, _ = lr.shape
    raw = np.zeros((h, w), dtype=np.float32)
    raw[0::2, 0::2] = lr[0::2, 0::2, 0]
    raw[0::2, 1::2] = lr[0::2, 1::2, 1]
    raw[1::2, 0::2] = lr[1::2, 0::2, 1]
    raw[1::2, 1::2] = lr[1::2, 1::2, 2]
    raw16 = np.clip(np.round(RAW_BLACK + raw * (RAW_WHITE - RAW_BLACK)), 0, 65535).astype("<u2")
    return raw16


def yuv_from_rgb(lr: np.ndarray) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    r, g, b = lr[..., 0], lr[..., 1], lr[..., 2]
    y = 0.299 * r + 0.587 * g + 0.114 * b
    u = -0.168736 * r - 0.331264 * g + 0.5 * b + 0.5
    v = 0.5 * r - 0.418688 * g - 0.081312 * b + 0.5
    h, w = y.shape
    u_sub = u.reshape(h // 2, 2, w // 2, 2).mean(axis=(1, 3))
    v_sub = v.reshape(h // 2, 2, w // 2, 2).mean(axis=(1, 3))
    return (
        np.clip(np.round(y * 255.0), 0, 255).astype(np.uint8),
        np.clip(np.round(u_sub * 255.0), 0, 255).astype(np.uint8),
        np.clip(np.round(v_sub * 255.0), 0, 255).astype(np.uint8),
    )


def build_case(root: Path, name: str, fmt: str, offsets: list[tuple[float, float]], *, seed: int,
               sigma: float, shot: float, lit_scale: float = 1.0, car_moving: bool = False,
               single_frame: bool = False, fixed_zero_shift: bool = False) -> dict:
    case_dir = root / name
    case_dir.mkdir(parents=True, exist_ok=True)
    rng = np.random.default_rng(seed)
    scene_w, scene_h = OUT_W + 2 * MARGIN, OUT_H + 2 * MARGIN
    scene = make_scene(scene_w, scene_h, seed)
    # RAW is linear sensor data: linearise the sRGB scene before optical blur and sampling.
    # The pipeline's tone curve then turns it back into a display photograph comparable to GT.
    linear_scene = fmt == "raw"
    scene_for_frames = srgb_to_linear(scene) if linear_scene else scene
    scene_blurred = gaussian_blur(scene_for_frames, 0.55).astype(np.float32)
    np.save(case_dir / "scene.npy", scene_blurred)

    frames = []
    car_origin = (210, 170)
    for i, (dx, dy) in enumerate(offsets):
        if fixed_zero_shift:
            dx, dy = 0.0, 0.0
        shifted = fourier_shift(scene_blurred, 2.0 * dx, 2.0 * dy)
        crop = shifted[MARGIN : MARGIN + OUT_H, MARGIN : MARGIN + OUT_W, :]
        lr = downsample2(crop) * lit_scale
        if car_moving:
            cx = car_origin[0] + i * 5
            draw_car_lr(lr, cx, car_origin[1])
        noisy = add_sensor_noise(lr, rng, sigma, shot)
        if fmt == "raw":
            raw16 = mosaic_raw(noisy)
            fname = f"f{i}.raw"
            raw16.tofile(case_dir / fname)
            frames.append({"file": fname, "width": LR_W, "height": LR_H, "dx": dx, "dy": dy})
        else:
            y, u, v = yuv_from_rgb(noisy)
            fname = f"f{i}.yuv"
            with open(case_dir / fname, "wb") as f:
                f.write(y.tobytes())
                f.write(u.tobytes())
                f.write(v.tobytes())
            frames.append({"file": fname, "width": LR_W, "height": LR_H, "dx": dx, "dy": dy})
    if single_frame:
        frames = frames[:1]

    job_lines = [
        "version=1",
        f"format={fmt}",
        f"frame.count={len(frames)}",
    ]
    for i, fr in enumerate(frames):
        base = f"frame.{i}."
        job_lines.append(f"{base}file={fr['file']}")
        job_lines.append(f"{base}width={fr['width']}")
        job_lines.append(f"{base}height={fr['height']}")
        job_lines.append(f"{base}timestamp={i * 33_000_000}")
        job_lines.append(f"{base}exposureNs=8000000")
        job_lines.append(f"{base}iso=200")
        job_lines.append(f"{base}focusDistance=0.1")
        if fmt == "raw":
            job_lines.append(f"{base}black={RAW_BLACK},{RAW_BLACK},{RAW_BLACK},{RAW_BLACK}")
            job_lines.append(f"{base}white={RAW_WHITE}")
            job_lines.append(f"{base}cfa=0")
            job_lines.append(f"{base}wb=1,1,1,1")
            job_lines.append(f"{base}ccm=1,0,0,0,1,0,0,0,1")
    job_lines += [
        "crop.x=0",
        "crop.y=0",
        f"crop.width={LR_W}",
        f"crop.height={LR_H}",
        "desiredScale=2.0",
        f"maxOutputPixels={OUT_W * OUT_H}",
        "mode=tripod" if fixed_zero_shift else "mode=super",
        "ai.enabled=0",
        "maxFrames=12",
    ]
    (case_dir / "job.txt").write_text("\n".join(job_lines) + "\n")

    meta = {
        "name": name,
        "format": fmt,
        "offsets": [{"dx": (0.0 if fixed_zero_shift else dx), "dy": (0.0 if fixed_zero_shift else dy)}
                    for dx, dy, in offsets[: len(frames)]],
        "sigma": sigma,
        "shot": shot,
        "litScale": lit_scale,
        "carMoving": car_moving,
        "carOrigin": list(car_origin),
        "carStep": 5,
        "carWidth": CAR_W,
        "carHeight": CAR_H,
        "margin": MARGIN,
        "outW": OUT_W,
        "outH": OUT_H,
        "fixedZeroShift": fixed_zero_shift,
        "singleFrame": single_frame,
        "linearScene": linear_scene,
        "seed": seed,
    }
    (case_dir / "meta.json").write_text(json.dumps(meta, indent=2))
    return meta


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--out", default="ci-out/synth")
    args = parser.parse_args()
    root = Path(args.out)
    root.mkdir(parents=True, exist_ok=True)

    subpixel_offsets = [
        (0.0, 0.0),
        (0.43, 0.16),
        (-0.38, 0.57),
        (0.72, -0.31),
        (-0.64, -0.59),
        (0.21, 0.84),
        (-0.17, -0.47),
        (0.56, 0.39),
    ]
    moving_offsets = [
        (0.0, 0.0),
        (0.35, -0.22),
        (-0.28, 0.31),
        (0.61, 0.48),
        (-0.55, -0.36),
        (0.19, 0.67),
        (-0.41, 0.12),
        (0.48, -0.52),
    ]

    build_case(root, "raw_static", "raw", subpixel_offsets, seed=11, sigma=0.006, shot=0.004)
    build_case(
        root,
        "raw_lowlight",
        "raw",
        subpixel_offsets + [(0.31, -0.72), (-0.47, 0.62)],
        seed=23,
        sigma=0.032,
        shot=0.0,
        lit_scale=0.25,
    )
    build_case(
        root,
        "raw_tripod",
        "raw",
        [(0.0, 0.0)] * 6,
        seed=31,
        sigma=0.006,
        shot=0.003,
        fixed_zero_shift=True,
    )
    build_case(
        root,
        "raw_moving",
        "raw",
        moving_offsets,
        seed=41,
        sigma=0.005,
        shot=0.003,
        car_moving=True,
    )
    build_case(
        root,
        "yuv_static",
        "yuv",
        subpixel_offsets,
        seed=53,
        sigma=0.0045,
        shot=0.003,
    )
    build_case(root, "raw_single", "raw", [(0.0, 0.0)], seed=61, sigma=0.005, shot=0.003, single_frame=True)
    print(f"Generated synthetic bursts under {root}")


if __name__ == "__main__":
    main()
