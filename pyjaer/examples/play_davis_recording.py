#!/usr/bin/env python3
"""Play the start of a DAVIS recording as 20 ms DVS frames and APS frames."""

# From the jaer repo, with python on PATH (activate .venv first):
#   python pyjaer/examples/play_davis_recording.py "jaerSampleData/DAVIS240C 2016  Tobi juggling.aedat4"
#   python pyjaer/examples/play_davis_recording.py clip.aedat4 --seconds 10

from __future__ import annotations

import argparse
import sys
import time
from pathlib import Path

_SRC = Path(__file__).resolve().parents[1] / "src"
if _SRC.is_dir():
    sys.path.insert(0, str(_SRC))

import matplotlib.pyplot as plt
import numpy as np

from pyjaer.reader import open_aedat4
from pyjaer.shared_memory import EVENT_OUT


def _parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("recording", type=Path, help="AEDAT-4 recording")
    parser.add_argument(
        "--seconds",
        type=float,
        default=10.0,
        help="Seconds of recording time to play (default 10)",
    )
    parser.add_argument(
        "--slice-ms",
        type=float,
        default=20.0,
        help="CountDuration DVS slice in milliseconds (default 20)",
    )
    return parser.parse_args()


def _dvs_image(events: np.ndarray, height: int, width: int) -> np.ndarray:
    """Gray background, ON bright, OFF dark. Shape (height, width), y=0 at bottom."""
    acc = np.zeros((height, width), dtype=np.int16)
    if len(events):
        x = events["x"].astype(np.int32)
        y = events["y"].astype(np.int32)
        inside = (x >= 0) & (x < width) & (y >= 0) & (y < height)
        x = x[inside]
        y = y[inside]
        on = events["p"][inside] != 0
        np.add.at(acc, (y[on], x[on]), 1)
        np.add.at(acc, (y[~on], x[~on]), -1)
    return np.clip(128 + acc * 16, 0, 255).astype(np.uint8)


def _show(fig, artist, image, title: str):
    plt.figure(fig.number)
    shown = np.flipud(image)
    if artist is None:
        artist = plt.imshow(
            shown,
            cmap="gray" if shown.ndim == 2 else None,
            vmin=0 if shown.ndim == 2 else None,
            vmax=255 if shown.ndim == 2 else None,
        )
        plt.axis("off")
    else:
        artist.set_data(shown)
    plt.title(title)
    return artist


def main() -> None:
    args = _parse_args()
    path = args.recording
    if not path.is_file():
        raise SystemExit(f"recording not found: {path}")
    if args.seconds <= 0 or args.slice_ms <= 0:
        raise SystemExit("--seconds and --slice-ms must be positive")

    slice_us = max(1, int(round(args.slice_ms * 1000.0)))
    limit_us = int(round(args.seconds * 1_000_000.0))

    with open_aedat4(path) as recording:
        width = recording.size_x
        height = recording.size_y
        has_aps = any(stream.kind == "frame" for stream in recording.streams.values())
        plt.ion()
        dvs_fig = plt.figure(f"DVS  CD {args.slice_ms:.0f} ms")
        aps_fig = plt.figure("DAVIS APS") if has_aps else None
        dvs_artist = None
        aps_artist = None
        t0: int | None = None
        bin_start: int | None = None
        pending = np.empty(0, dtype=EVENT_OUT)
        wall0 = time.monotonic()

        def note_time(timestamp_us: int) -> int:
            nonlocal t0, bin_start
            if t0 is None:
                t0 = int(timestamp_us)
                bin_start = t0
            return int(timestamp_us) - t0

        def emit_ready(now_us: int) -> bool:
            nonlocal bin_start, pending, dvs_artist
            if t0 is None or bin_start is None or width is None or height is None:
                return False
            while bin_start + slice_us <= now_us and (bin_start - t0) < limit_us:
                in_bin = pending[(pending["t"] >= bin_start) & (pending["t"] < bin_start + slice_us)]
                pending = pending[pending["t"] >= bin_start + slice_us]
                elapsed_s = (bin_start - t0) / 1e6
                dvs_artist = _show(
                    dvs_fig,
                    dvs_artist,
                    _dvs_image(in_bin, height, width),
                    f"DVS  {elapsed_s:.3f} s  {len(in_bin)} events",
                )
                delay = (wall0 + elapsed_s) - time.monotonic()
                plt.pause(delay if delay > 0.001 else 0.001)
                bin_start += slice_us
            return (now_us - t0) >= limit_us

        try:
            for packet in recording.packets():
                if packet.events is not None and len(packet.events):
                    events = packet.events
                    if width is None:
                        width = int(events["x"].max()) + 1
                    if height is None:
                        height = int(events["y"].max()) + 1
                    note_time(int(events["t"][0]))
                    pending = np.concatenate([pending, events]) if len(pending) else events
                    if emit_ready(int(events["t"][-1])):
                        break
                if packet.frame is not None:
                    frame = packet.frame
                    if width is None:
                        width = int(frame.pixels.shape[1])
                    if height is None:
                        height = int(frame.pixels.shape[0])
                    elapsed = note_time(frame.timestamp_us)
                    if elapsed >= limit_us:
                        break
                    if aps_fig is not None:
                        aps_artist = _show(
                            aps_fig,
                            aps_artist,
                            frame.image,
                            f"APS  {elapsed / 1e6:.3f} s",
                        )
                        plt.pause(0.001)
                    if emit_ready(frame.timestamp_us):
                        break
            if t0 is not None:
                emit_ready(t0 + limit_us)
        except KeyboardInterrupt:
            pass

    plt.ioff()
    plt.show()


if __name__ == "__main__":
    main()
