#!/usr/bin/env python3
"""Show DAVIS grayscale frames and event-count frames in two windows."""

# From the jaer repo, with python on PATH (activate .venv first):
#   python pyjaer/examples/show_davis_output.py

import sys
from pathlib import Path

_SRC = Path(__file__).resolve().parents[1] / "src"
if _SRC.is_dir():
    sys.path.insert(0, str(_SRC))

import matplotlib.pyplot as plt
import numpy as np
import pyjaer


def _require_davis(jaer: pyjaer.JaerRemote) -> str:
    name = jaer.chip_class or ""
    if "davis" not in name.lower():
        shown = name if name else "no chip"
        raise SystemExit(
            "show_davis_output needs a DAVIS camera or a DAVIS recording. "
            f"Discovery reported {shown}."
        )
    return name


def main() -> None:
    jaer = None
    try:
        try:
            jaer = pyjaer.attach()  # window already playing
        except pyjaer.JaerTimeout:
            jaer = pyjaer.launch()  # nothing answering; start the installed jAER
        chip = _require_davis(jaer)
        plt.ion()
        gray_fig = plt.figure("DAVIS grayscale")
        event_fig = plt.figure("DAVIS events")
        gray_image = None
        event_image = None
        while True:
            # jAER stores y=0 on the bottom row. imshow puts row 0 at the top.
            # A pause leaves the last slot in the mmap. Those reads time out
            # instead of handing that slot back, and the plot keeps handling the mouse.
            gray = None
            events = None
            try:
                gray = np.flipud(jaer.aps_frame(timeout=0.05).image)
            except TimeoutError:
                pass
            try:
                events = np.flipud(jaer.event_frame(timeout=0.05).image)
            except TimeoutError:
                pass
            if gray is None and events is None:
                plt.pause(0.05)
                continue
            if gray is not None:
                if gray_image is None:
                    plt.figure(gray_fig)
                    gray_image = plt.imshow(gray, cmap="gray", vmin=0, vmax=255)
                    plt.axis("off")
                    plt.title(chip)
                else:
                    gray_image.set_data(gray)
            if events is not None:
                if event_image is None:
                    plt.figure(event_fig)
                    event_image = plt.imshow(events, cmap="gray", vmin=0, vmax=255)
                    plt.axis("off")
                    plt.title("event counts")
                else:
                    event_image.set_data(events)
            plt.pause(0.001)
    except KeyboardInterrupt:
        pass
    finally:
        if jaer is not None and jaer.started_here:
            jaer.quit()


if __name__ == "__main__":
    main()
