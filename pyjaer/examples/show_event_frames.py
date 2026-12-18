#!/usr/bin/env python3
"""Show event-count frames published by jAER."""

# From the jaer repo, with python on PATH (activate .venv first):
#   python pyjaer/examples/show_event_frames.py

import sys
from pathlib import Path

_SRC = Path(__file__).resolve().parents[1] / "src"
if _SRC.is_dir():
    sys.path.insert(0, str(_SRC))

import matplotlib.pyplot as plt
import numpy as np
import pyjaer


def main() -> None:
    jaer = None
    try:
        try:
            jaer = pyjaer.attach()  # window already playing
        except pyjaer.JaerTimeout:
            jaer = pyjaer.launch()  # nothing answering; start the installed jAER
        plt.ion()
        image = None
        while True:
            # jAER stores y=0 on the bottom row. imshow puts row 0 at the top.
            try:
                frame = np.flipud(jaer.event_frame(timeout=0.05).image)
            except TimeoutError:
                plt.pause(0.05)
                continue
            if image is None:
                image = plt.imshow(frame, cmap="gray", vmin=0, vmax=255)
                plt.axis("off")
                plt.title("event counts")
            else:
                image.set_data(frame)
            plt.pause(0.001)
    except KeyboardInterrupt:
        pass
    finally:
        if jaer is not None and jaer.started_here:
            jaer.quit()


if __name__ == "__main__":
    main()
