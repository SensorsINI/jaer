#!/usr/bin/env python3
"""Plot the event rate of each raw event window from jAER."""

# From the jaer repo, with python on PATH (activate .venv first):
#   python pyjaer/examples/plot_event_rate.py

import sys
import time
from pathlib import Path

_SRC = Path(__file__).resolve().parents[1] / "src"
if _SRC.is_dir():
    sys.path.insert(0, str(_SRC))

import matplotlib.pyplot as plt
import pyjaer


def main() -> None:
    jaer = None
    try:
        try:
            jaer = pyjaer.attach()  # window already playing
        except pyjaer.JaerTimeout:
            jaer = pyjaer.launch()  # nothing answering; start the installed jAER
        plt.ion()
        fig = plt.figure("event rate")
        closed = False

        def _on_close(_event) -> None:
            nonlocal closed
            closed = True

        fig.canvas.mpl_connect("close_event", _on_close)
        times: list[float] = []
        rates: list[float] = []
        line = None
        started = time.perf_counter()
        previous = started
        while not closed and plt.fignum_exists(fig.number):
            events = jaer.events()
            now = time.perf_counter()
            n = len(events)
            # Some cameras stamp every event in a window with the same t.
            # The rate is then the count over wall-clock time since the last window.
            dt = now - previous
            previous = now
            rate = n / dt if dt > 0 else 0.0
            print(f"{n} events, {rate:,.0f} events/s")
            times.append(now - started)
            rates.append(rate)
            if line is None:
                line, = plt.plot(times, rates)
                plt.xlabel("time (s)")
                plt.ylabel("events/s")
                plt.title("event rate")
            else:
                line.set_data(times, rates)
                plt.gca().relim()
                plt.gca().autoscale_view()
            plt.pause(0.001)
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
