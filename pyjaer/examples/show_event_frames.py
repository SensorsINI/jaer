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


def _pause(seconds: float) -> None:
    try:
        plt.pause(seconds)
    except Exception:
        pass


def main() -> None:
    jaer = None
    try:
        try:
            jaer = pyjaer.attach()  # window already playing
        except pyjaer.JaerTimeout:
            jaer = pyjaer.launch()  # nothing answering; start the installed jAER
        plt.ion()
        fig = plt.figure("event counts")
        closed = False

        def _on_close(_event) -> None:
            nonlocal closed
            closed = True

        fig.canvas.mpl_connect("close_event", _on_close)
        image = None
        while not closed and plt.fignum_exists(fig.number):
            # jAER stores y=0 on the bottom row. imshow puts row 0 at the top.
            # A pause raises TimeoutError. If jAER exited, event_frame()
            # rediscovers a new local window and the next frames resume.
            try:
                frame = np.flipud(jaer.event_frame(timeout=0.05).image)
            except TimeoutError:
                if closed or not plt.fignum_exists(fig.number):
                    break
                _pause(0.05)
                continue
            if image is None:
                image = plt.imshow(frame, cmap="gray", vmin=0, vmax=255)
                plt.axis("off")
                plt.title("event counts")
            else:
                image.set_data(frame)
            _pause(0.001)
    except KeyboardInterrupt:
        pass
    finally:
        if jaer is not None:
            if jaer.started_here:
                jaer.quit()
            else:
                jaer.close()
        plt.close("all")


if __name__ == "__main__":
    main()
