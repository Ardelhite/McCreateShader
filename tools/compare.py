#!/usr/bin/env python3
"""Compare captured scenes and decide whether a run passed.

Pure standard library: PNG decoding and encoding are implemented here on top of
zlib. That is deliberate. A CI runner should not need Pillow or numpy installed
before it can tell you whether the renderer broke.

Per the project plan section 11.4, each comparison writes a metrics.json and a
diff.png beside the image being judged, and the numbers decide pass or fail. A
human or a model looking at the diff afterwards is there to classify a failure,
not to declare one.

Examples:

    # One scene against its committed baseline
    tools/compare.py --expected baselines/terrain-opaque.png \\
                     --actual run/.../scenes/terrain-opaque/actual.png

    # Every scene of one run against another - this is how determinism is
    # verified: run the same script twice and expect zero differing pixels
    tools/compare.py --baseline run/.../runs/A --actual run/.../runs/B --exact

Exit status is 0 when every comparison passed.
"""

from __future__ import annotations

import argparse
import json
import struct
import sys
import zlib
from pathlib import Path

# Default tolerances, set from what two identical runs actually measure rather
# than from a round number. On a settled scene with no water in frame the
# difference is exactly zero, so anything above the noise floor is worth
# failing on.
#
# The starting values were far too loose: a thousand pixels shifted by twenty
# levels - an obvious artifact - passed. Ratios are a poor guard on their own
# at 3.7 megapixels, which is why maxChannelDifference exists alongside them.
DEFAULT_MAX_MAE = 0.05          # mean absolute error, 0-255 per channel
DEFAULT_MAX_DIFF_RATIO = 0.00005  # fraction of pixels allowed to differ at all
DEFAULT_MAX_CHANNEL_DIFF = 24   # largest single-channel difference tolerated
DEFAULT_PIXEL_TOLERANCE = 2     # per-channel difference counted as "same"

# Sits beside the scene scripts it describes, and is used unless turned off.
DEFAULT_THRESHOLDS = Path(__file__).resolve().parent / "scenes" / "thresholds.json"


class ImageError(Exception):
    """The file was not a PNG this tool can read."""


class Image:
    """An 8-bit RGBA image held as a flat bytearray."""

    __slots__ = ("width", "height", "pixels")

    def __init__(self, width: int, height: int, pixels: bytearray):
        self.width = width
        self.height = height
        self.pixels = pixels

    @property
    def size(self) -> tuple[int, int]:
        return self.width, self.height


# ---------------------------------------------------------------- PNG reading


def read_png(path: Path) -> Image:
    """Decode an 8-bit non-interlaced RGB or RGBA PNG into RGBA."""
    data = path.read_bytes()
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise ImageError(f"{path} is not a PNG")

    width = height = 0
    channels = 0
    idat = bytearray()
    offset = 8

    while offset < len(data):
        length, kind = struct.unpack(">I4s", data[offset:offset + 8])
        body = data[offset + 8:offset + 8 + length]
        offset += 12 + length  # length + type + body + crc

        if kind == b"IHDR":
            width, height, depth, colour, _, _, interlace = struct.unpack(">IIBBBBB", body)
            if depth != 8:
                raise ImageError(f"{path}: only 8-bit images are supported, got {depth}-bit")
            if interlace != 0:
                raise ImageError(f"{path}: interlaced PNGs are not supported")
            if colour == 2:
                channels = 3
            elif colour == 6:
                channels = 4
            else:
                raise ImageError(
                    f"{path}: only RGB and RGBA are supported, got colour type {colour}"
                )
        elif kind == b"IDAT":
            idat += body
        elif kind == b"IEND":
            break

    if not width or not channels:
        raise ImageError(f"{path}: no usable IHDR")

    raw = zlib.decompress(bytes(idat))
    return Image(width, height, _unfilter(raw, width, height, channels))


def _unfilter(raw: bytes, width: int, height: int, channels: int) -> bytearray:
    """Reverse PNG scanline filtering and return RGBA bytes."""
    stride = width * channels
    out = bytearray(width * height * 4)
    previous = bytearray(stride)
    position = 0

    for y in range(height):
        filter_type = raw[position]
        position += 1
        line = bytearray(raw[position:position + stride])
        position += stride

        if filter_type == 1:      # Sub
            for i in range(channels, stride):
                line[i] = (line[i] + line[i - channels]) & 0xFF
        elif filter_type == 2:    # Up
            for i in range(stride):
                line[i] = (line[i] + previous[i]) & 0xFF
        elif filter_type == 3:    # Average
            for i in range(stride):
                left = line[i - channels] if i >= channels else 0
                line[i] = (line[i] + ((left + previous[i]) >> 1)) & 0xFF
        elif filter_type == 4:    # Paeth
            for i in range(stride):
                left = line[i - channels] if i >= channels else 0
                up = previous[i]
                upleft = previous[i - channels] if i >= channels else 0
                estimate = left + up - upleft
                da, db, dc = abs(estimate - left), abs(estimate - up), abs(estimate - upleft)
                if da <= db and da <= dc:
                    predictor = left
                elif db <= dc:
                    predictor = up
                else:
                    predictor = upleft
                line[i] = (line[i] + predictor) & 0xFF
        elif filter_type != 0:
            raise ImageError(f"Unknown PNG filter type {filter_type} on row {y}")

        if channels == 4:
            out[y * stride:(y + 1) * stride] = line
        else:
            base = y * width * 4
            for x in range(width):
                src, dst = x * 3, base + x * 4
                out[dst:dst + 3] = line[src:src + 3]
                out[dst + 3] = 255

        previous = line

    return out


# ---------------------------------------------------------------- PNG writing


def write_png(path: Path, image: Image) -> None:
    """Write RGBA bytes as an unfiltered PNG."""
    stride = image.width * 4
    raw = bytearray()
    for y in range(image.height):
        raw.append(0)  # filter: none
        raw += image.pixels[y * stride:(y + 1) * stride]

    def chunk(kind: bytes, body: bytes) -> bytes:
        return (struct.pack(">I", len(body)) + kind + body
                + struct.pack(">I", zlib.crc32(kind + body) & 0xFFFFFFFF))

    header = struct.pack(">IIBBBBB", image.width, image.height, 8, 6, 0, 0, 0)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", header)
        + chunk(b"IDAT", zlib.compress(bytes(raw), 6))
        + chunk(b"IEND", b"")
    )


# ----------------------------------------------------------------- comparison


def compare(expected: Image, actual: Image, masks: list[tuple[int, int, int, int]],
            tolerance: int) -> tuple[dict, Image]:
    """Compare two images and build a diff image.

    Alpha is ignored: a screenshot is opaque, and the alpha channel carries no
    information worth failing a run over.
    """
    if expected.size != actual.size:
        raise ImageError(
            f"Size mismatch: expected {expected.width}x{expected.height}, "
            f"actual {actual.width}x{actual.height}. Set the same resolution in "
            f"both runs with set-resolution."
        )

    width, height = expected.size
    masked = _mask_lookup(width, height, masks)

    a, b = expected.pixels, actual.pixels
    diff = bytearray(width * height * 4)

    total_error = 0
    total_squared = 0
    max_error = 0
    differing = 0
    compared = 0

    for index in range(0, len(a), 4):
        pixel = index >> 2
        if masked is not None and masked[pixel]:
            # Excluded region: mid grey, so it reads as "not judged" in the diff.
            diff[index:index + 4] = b"\x40\x40\x40\xff"
            continue

        compared += 1
        dr = a[index] - b[index]
        dg = a[index + 1] - b[index + 1]
        db_ = a[index + 2] - b[index + 2]
        dr = dr if dr >= 0 else -dr
        dg = dg if dg >= 0 else -dg
        db_ = db_ if db_ >= 0 else -db_

        worst = dr if dr > dg else dg
        if db_ > worst:
            worst = db_

        total_error += dr + dg + db_
        total_squared += dr * dr + dg * dg + db_ * db_
        if worst > max_error:
            max_error = worst

        if worst > tolerance:
            differing += 1
            # Amplify: a difference of 3 is invisible at true scale, and the
            # diff exists to be looked at.
            diff[index] = min(255, dr * 8)
            diff[index + 1] = min(255, dg * 8)
            diff[index + 2] = min(255, db_ * 8)
            diff[index + 3] = 255
        else:
            diff[index:index + 4] = b"\x00\x00\x00\xff"

    channels = max(1, compared * 3)
    metrics = {
        "width": width,
        "height": height,
        "comparedPixels": compared,
        "maskedPixels": width * height - compared,
        "mae": round(total_error / channels, 6),
        "rmse": round((total_squared / channels) ** 0.5, 6),
        "maxChannelDifference": max_error,
        "differingPixels": differing,
        "differingPixelRatio": round(differing / max(1, compared), 8),
        "pixelTolerance": tolerance,
    }
    return metrics, Image(width, height, diff)


def _mask_lookup(width: int, height: int,
                 masks: list[tuple[int, int, int, int]]) -> bytearray | None:
    if not masks:
        return None
    lookup = bytearray(width * height)
    for mx, my, mw, mh in masks:
        for y in range(max(0, my), min(height, my + mh)):
            row = y * width
            lookup[row + max(0, mx):row + min(width, mx + mw)] = b"\x01" * (
                min(width, mx + mw) - max(0, mx)
            )
    return lookup


def verdict(metrics: dict, limits: dict) -> tuple[bool, str]:
    """Decide pass or fail, and say which threshold decided it.

    Three independent guards, because each misses something the others catch.
    MAE misses a small bright artifact, the differing-pixel ratio misses a
    whole-image shift of one level, and the largest channel difference misses a
    wide field of tiny errors.
    """
    if limits["exact"]:
        if metrics["differingPixels"] == 0:
            return True, "identical"
        return False, (
            f"{metrics['differingPixels']} pixel(s) differ, exact match required"
        )

    if metrics["mae"] > limits["max_mae"]:
        return False, f"MAE {metrics['mae']} exceeds {limits['max_mae']}"
    if metrics["differingPixelRatio"] > limits["max_diff_ratio"]:
        return False, (
            f"{metrics['differingPixelRatio']:.6f} of pixels differ, "
            f"limit {limits['max_diff_ratio']}"
        )
    if metrics["maxChannelDifference"] > limits["max_channel_difference"]:
        return False, (
            f"largest channel difference {metrics['maxChannelDifference']} exceeds "
            f"{limits['max_channel_difference']}"
        )
    return True, "within tolerance"


# ----------------------------------------------------------------------- main


def parse_mask(value: str) -> tuple[int, int, int, int]:
    parts = value.split(",")
    if len(parts) != 4:
        raise argparse.ArgumentTypeError("mask must be x,y,width,height")
    return tuple(int(p) for p in parts)  # type: ignore[return-value]


class Thresholds:
    """Per-scene limits, with the command line as the fallback.

    Scenes are not equally comparable. Opaque terrain is exactly reproducible;
    water has an animated texture that never stops cycling. One global
    threshold either passes a broken renderer or fails a working one, so each
    scene carries its own, written down with the reason.
    """

    def __init__(self, options, config: dict | None, sodium: bool = False):
        self.options = options
        self.config = config or {}
        self.sodium = sodium

    def for_scene(self, name: str) -> dict:
        scene = dict(self.config.get(name, {}))
        # Sodium draws terrain itself, and it is measurably less repeatable than
        # vanilla between launches: on the same machine and build, the water
        # scene moved 0.6% of its pixels without Sodium and 4.0% with it, and
        # foliage went from 126 differing pixels to 499. Those are Sodium's
        # numbers, not a regression, but a single set of limits cannot hold both
        # -- one loose enough for Sodium would stop catching anything in the
        # vanilla path. So a scene may carry a second, looser set used only when
        # the run says Sodium was installed, and the vanilla limits stay tight.
        if self.sodium:
            scene.update(scene.get("withSodium", {}))
        return {
            "max_mae": scene.get("maxMae", self.options.max_mae),
            "max_diff_ratio": scene.get("maxDiffRatio", self.options.max_diff_ratio),
            "max_channel_difference": scene.get(
                "maxChannelDifference", self.options.max_channel_difference
            ),
            "pixel_tolerance": scene.get("pixelTolerance", self.options.pixel_tolerance),
            # A scene can opt out of exactness even when --exact was asked for.
            "exact": self.options.exact and scene.get("exact", True),
            "masks": [tuple(m) for m in scene.get("masks", [])] + list(self.options.mask),
            "note": scene.get("note", ""),
        }


def compare_one(expected_path: Path, actual_path: Path, out_dir: Path,
                limits: dict) -> tuple[bool, dict]:
    expected = read_png(expected_path)
    actual = read_png(actual_path)
    metrics, diff = compare(expected, actual, limits["masks"], limits["pixel_tolerance"])

    passed, reason = verdict(metrics, limits)
    if limits["note"]:
        metrics["note"] = limits["note"]
    metrics["expected"] = str(expected_path)
    metrics["actual"] = str(actual_path)
    metrics["passed"] = passed
    metrics["reason"] = reason

    write_png(out_dir / "diff.png", diff)
    (out_dir / "metrics.json").write_text(
        json.dumps(metrics, indent=2) + "\n", encoding="utf-8"
    )
    return passed, metrics


def main() -> int:
    parser = argparse.ArgumentParser(
        description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter
    )
    parser.add_argument("--expected", type=Path, help="baseline image")
    parser.add_argument("--actual", type=Path, help="image to judge, or a run directory")
    parser.add_argument("--baseline", type=Path, help="run directory to compare against")
    parser.add_argument("--out-dir", type=Path, help="where diff.png and metrics.json go")
    parser.add_argument("--mask", type=parse_mask, action="append", default=[],
                        metavar="X,Y,W,H", help="exclude a rectangle; repeatable")
    parser.add_argument("--max-mae", type=float, default=DEFAULT_MAX_MAE)
    parser.add_argument("--max-diff-ratio", type=float, default=DEFAULT_MAX_DIFF_RATIO)
    parser.add_argument("--max-channel-difference", type=int,
                        default=DEFAULT_MAX_CHANNEL_DIFF)
    parser.add_argument("--pixel-tolerance", type=int, default=DEFAULT_PIXEL_TOLERANCE)
    parser.add_argument(
        "--sodium",
        action="store_true",
        help="use each scene's withSodium limits; inferred from the run manifest "
             "when comparing two runs",
    )
    parser.add_argument("--exact", action="store_true",
                        help="require zero differing pixels; use for determinism checks")
    parser.add_argument("--thresholds", type=Path, default=DEFAULT_THRESHOLDS,
                        help="JSON file of per-scene limits (default: %(default)s)")
    parser.add_argument("--no-thresholds", action="store_true",
                        help="ignore the per-scene limits file and use the defaults")
    options = parser.parse_args()

    # Defaulted rather than opt-in. The per-scene limits carry the reason each
    # scene is allowed to move, measured rather than guessed; leaving them off
    # by default meant every comparison silently ran on the global defaults and
    # the file was decoration. A scene that needs looser limits then failed, and
    # one that should have been exact was judged against a limit far looser than
    # its own.
    config = None
    if not options.no_thresholds:
        try:
            config = json.loads(options.thresholds.read_text(encoding="utf-8")).get("scenes")
        except (OSError, json.JSONDecodeError) as e:
            print(f"error: cannot read {options.thresholds}: {e}", file=sys.stderr)
            return 1
    sodium = bool(options.sodium)
    if options.baseline and not sodium:
        # Both runs are known to agree on Sodium by the time comparison starts,
        # so either one answers this.
        sodium = _sodium_state(options.baseline) not in (None, "absent")
    thresholds = Thresholds(options, config, sodium)

    try:
        if options.baseline:
            if not options.actual:
                parser.error("--baseline needs --actual pointing at another run directory")
            return compare_runs(options, thresholds)

        if not (options.expected and options.actual):
            parser.error("give --expected and --actual, or --baseline and --actual")

        out_dir = options.out_dir or options.actual.parent
        name = options.actual.parent.name
        passed, metrics = compare_one(
            options.expected, options.actual, out_dir, thresholds.for_scene(name)
        )
        print(_summary(name, passed, metrics))
        return 0 if passed else 1

    except (ImageError, OSError) as e:
        print(f"error: {e}", file=sys.stderr)
        return 1


def _sodium_state(run_dir: Path):
    """The Sodium version a run recorded, or None when it did not record one."""
    manifest = run_dir / "manifest.json"
    try:
        sodium = json.loads(manifest.read_text(encoding="utf-8")).get("sodium")
    except (OSError, json.JSONDecodeError):
        return None
    if not isinstance(sodium, dict):
        return None
    return sodium.get("version") or "absent"


def _sodium_mismatch(baseline: Path, actual: Path):
    """
    Why these two runs must not be compared, or None when they may be.

    Sodium replaces terrain rendering, and the pixels are not the same: a full
    scene set differs by a mean of 0.24 to 0.54 per channel between the two,
    which is well past every threshold in thresholds.json. Comparing across the
    boundary reports five failures that are Sodium working correctly, and the
    real regression they would be hiding goes unnoticed among them.

    Runs written before the manifest recorded Sodium have no state to check, so
    they are allowed through rather than blocked on an absence.
    """
    left = _sodium_state(baseline)
    right = _sodium_state(actual)
    if left is None or right is None or left == right:
        return None
    return (
        f"these runs used different terrain renderers -- baseline has Sodium "
        f"{left}, the run under test has Sodium {right}. Their pixels differ "
        f"because of that, not because of a change under test. Re-capture the "
        f"baseline with the same Sodium state."
    )


def compare_runs(options, thresholds: Thresholds) -> int:
    """Compare every scene shared by two run directories."""
    baseline_scenes = options.baseline / "scenes"
    actual_scenes = options.actual / "scenes"

    if not baseline_scenes.is_dir():
        print(f"error: {baseline_scenes} has no scenes", file=sys.stderr)
        return 1
    if not actual_scenes.is_dir():
        print(f"error: {actual_scenes} has no scenes", file=sys.stderr)
        return 1

    names = sorted(p.name for p in actual_scenes.iterdir() if p.is_dir())
    if not names:
        print(f"error: {actual_scenes} contains no scenes", file=sys.stderr)
        return 1

    mismatch = _sodium_mismatch(options.baseline, options.actual)
    if mismatch:
        print(f"error: {mismatch}", file=sys.stderr)
        return 1

    failures = 0
    missing = 0

    for name in names:
        expected = baseline_scenes / name / "actual.png"
        actual = actual_scenes / name / "actual.png"

        if not expected.exists():
            print(f"[SKIP] {name}: no baseline at {expected}")
            missing += 1
            continue
        if not actual.exists():
            print(f"[SKIP] {name}: no capture at {actual}")
            missing += 1
            continue

        try:
            passed, metrics = compare_one(
                expected, actual, actual.parent, thresholds.for_scene(name)
            )
        except ImageError as e:
            print(f"[FAIL] {name}: {e}")
            failures += 1
            continue

        print(_summary(name, passed, metrics))
        if not passed:
            failures += 1

    compared = len(names) - missing
    print(f"\n{compared} scene(s) compared, {failures} failed, {missing} skipped")
    return 1 if failures else 0


def _summary(name: str, passed: bool, metrics: dict) -> str:
    return (
        f"[{'PASS' if passed else 'FAIL'}] {name}: "
        f"MAE {metrics['mae']}, RMSE {metrics['rmse']}, "
        f"max {metrics['maxChannelDifference']}, "
        f"{metrics['differingPixels']} differing "
        f"({metrics['differingPixelRatio']:.6f}) - {metrics['reason']}"
    )


if __name__ == "__main__":
    sys.exit(main())
