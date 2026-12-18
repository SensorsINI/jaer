# pyjaer

`pyjaer` launches jAER, sends its UDP remote-control commands, and reads what **File → Remote → DNN shared memory** publishes: raw `(t, x, y, p)` windows, uint8 event-count images, or DAVIS grayscale frames.

jAER stays a desktop app. This package does not import PyTorch. OpenCV, ROS, and offline AEDAT / HDF5 / CSV readers stay in [the live-camera guide](../docs/README-DNN-OpenCV-ROS.md).

Install from **[PyPI](https://pypi.org/project/pyjaer/)**. Python 3.11 or newer. The only dependency is NumPy.

```shell
uv pip install pyjaer
```

[`uv`](https://docs.astral.sh/uv/) is the most modern, super fast way (in 2026) to manage python environments. It writes into the active environment, including a Conda environment. When `uv` is not installed, use `python -m pip install pyjaer`.

From a checkout of this repository, with your own virtual environment already active, an editable install is `uv pip install -e pyjaer`. **If you are not installing into an existing virtual environment of your own, follow [Virtual environment with uv](#virtual-environment-with-uv) at the end of this page first.**

`Failed to hardlink files; falling back to full copy` means that editable install still finished. uv's package cache and the environment are on different drives (the cache on `C:`, this Dropbox checkout on `F:`). A hard link cannot cross drives, so uv copies the files. Pass `--link-mode=copy` to skip the warning.

## Start and stop jAER

```python
import pyjaer

jaer = pyjaer.launch()          # starts the GUI if it is not already running here
print(jaer.viewer.commands())   # whatever this viewer registered
jaer.quit()                     # viewer command "quit", then wait if this session started jAER
```

`pyjaer.launch()` returns the session. There is no `pyjaer.quit()`. Call `jaer.quit()` on that session. The jAER command is `quit`, the same word as File → Exit. `jaer.viewer.quit()` sends only that command. `jaer.quit()` sends it and, when this session started the process, waits for it to exit.

`launch` starts the installed jAER launcher (`jaer.exe` on Windows, `jaer` on Linux, `jaer.app` on macOS). That program is often not on `PATH`. The search is the `executable` you pass, then `JAER_HOME` (the launcher or the folder that contains it), then the install folder (`/opt/jAER` or `~/jAER`, `/Applications/jAER`, `C:\Program Files\jAER`), then a `jaer` on `PATH` only when `dist/jAER.jar` sits next to it. It does not run `ant` and it does not run the installer.

It passes `-Djaer.remoteControl=true` to that launcher, so that process opens the control sockets without changing the saved preference.

Before starting, `launch` reads `BUILDVERSION.txt` in the installed `dist/jAER.jar`. It stops if the launcher or jar is missing, if the version is older than 3.8.3, or if that jar has no remote-control discovery. A stock 3.8.3 installer does not have that code yet. Close jAER and, from this checkout, run `ant replace-installed-jar`. That copies `dist/jAER.jar` onto the install. It does not run the installer. pyjaer does not ask the launcher for `--version`, because an older launcher would start the GUI instead of printing a version.

If a jAER on this machine is already answering discovery, `launch` returns that process and does not start a second one.

A GUI you started yourself still has remote control **off** until you turn it on under the viewer preferences and restart. `launch` is the path that turns it on for you.

## Find a running jAER

jAER listens for the UDP probe `jaer-discover` on port **8994** and replies with its control ports. That works on this computer and on the local LAN.

```python
for proc in pyjaer.discover():
    print(proc.host, proc.viewer_port, proc.chip_port, proc.chip_class)
```

When a firewall drops that probe, pass the ports yourself. Defaults are viewer **8997** (the next free port up to +10 if 8997 is taken) and chip **8995**:

```python
jaer = pyjaer.JaerRemote("127.0.0.1", viewer_port=8997, chip_port=8995)
```

## Commands

There are two sockets.

- **Viewer** — recording, playback, open file, pause, timestamps, NRV settings, quit, shared memory.
- **Chip** — biases and whatever that chip registered. The names depend on the camera.

Ask either socket what it has:

```python
for spec in jaer.viewer.commands():
    print(spec.usage, spec.description)
if jaer.chip is not None:
    for spec in jaer.chip.commands():
        print(spec.name)
```

Typed viewer calls:

```python
jaer.viewer.start_recording(r"C:\data\run.aedat4")
jaer.viewer.stop_recording()
jaer.viewer.open_file(r"C:\data\run.aedat4")
jaer.viewer.pause()
jaer.viewer.play()
jaer.viewer.rewind()
jaer.viewer.zero_timestamps()
jaer.viewer.toggle_synchronized_recording()
jaer.viewer.load_nrv_settings(r"C:\data\nrv.txt")
jaer.viewer.set_nrv_reg(0x0100, 0x3F)
jaer.viewer.quit()              # command only; jaer.quit() also waits for the process
```

Paths are sent unquoted, so a path with spaces is one filename. `setmarkin` and `setmarkout` are registered but not implemented in jAER; send them with `jaer.viewer.send("setmarkin 1000")` if you need the raw reply.

Chip and bias commands are the strings `commands()` listed:

```python
jaer.chip.send("setif_Pr 200")          # text reply, prompt removed
jaer.chip.command("setif_Pr 200")       # JSON; raises CommandError when jAER says ok is false
```

`command` sends a `json` prefix. jAER answers `{"ok": true, "value": ...}` or `{"ok": false, "error": "..."}`. Plain text, including the `> ` prompt, is unchanged when you use `send` or netcat. A command that does not answer within 2 seconds raises `JaerTimeout`.

## Events and frames

Three reads. Shared memory is on this computer only (a file plus TCP on `127.0.0.1`). It is not the raw USB stream.

```python
events = jaer.events()          # raw (t, x, y, p) windows
frame = jaer.event_frame()     # uint8 image plus start and end timestamps
aps = jaer.aps_frame()         # DAVIS grayscale: pixels uint16, image uint8
```

`event_frame()` is **not** the camera picture. It returns an `EventFrame`, the event-count histogram from `outputMode` EventCountFrames:

| Field | Type | Meaning |
|---|---|---|
| `image` | uint8 `(height, width)` | event counts scaled to 0–255 |
| `timestamp_start_us` | int | first event in the window, microseconds |
| `timestamp_end_us` | int | last event in the window, microseconds |

`aps_frame()` is the DAVIS grayscale frame. It returns an `ApsFrame`:

| Field | Type | Meaning |
|---|---|---|
| `pixels` | uint16 `(height, width)` | grayscale as captured. jAER `y=0` is the bottom row |
| `image` | uint8 `(height, width)` | `pixels` scaled from that frame’s own min and max, for display and for HRNet |
| `timestamp_us` | int | frame end, microseconds |

The first call of each read enables its publisher. `events()` and `event_frame()` select `outputMode` and are mutually exclusive with each other. `aps_frame()` publishes on its own mmap and TCP port and leaves that mode alone, so events can keep flowing. Paths and ports stay the filter’s saved preferences:

| Read | File | TCP |
|---|---|---|
| `events()` | `jaer_dvs_events.mmap` | 14101 |
| `event_frame()` | `jaer_dvs_frames.mmap` | 14100 |
| `aps_frame()` | `jaer_aps_frames.mmap` | 14102 |

On Windows those special memory-map files are under `%TEMP%\jaer\`. On Linux and macOS they are under `/tmp/jaer/`. You can also enable the DVS publisher with **File → Remote → DNN shared memory output…** and the green toggle. `sharedmemory aps on` turns on APS frames. Modes, paths, and the byte layout are in [DNN shared memory](../docs/README-DNN-OpenCV-ROS.md#dnn-shared-memory).

Each call returns the next window or frame. A live camera or an open recording has to be playing, or the call times out. `aps_frame()` needs a chip that emits grayscale `FramePacket`s (DAVIS346, DAVIS240, or a recording of one).

## Show live frames example

This example shows how to get constant-count frames or APS standard camera frames (from DAVIS or other HVS camera) from jaer into python. 

`event_frame().image` is a uint8 event-count image, shape `(height, width)`. `timestamp_start_us` and `timestamp_end_us` are the first and last event times in that window. `aps_frame().image` is the uint8 camera picture; `aps_frame().pixels` is the uint16 capture. Matplotlib is not part of pyjaer (`uv pip install matplotlib`). A camera has to be open and running, or a recording has to be playing.  Or, if a camera is plugged in, jaer should find it and start it after it launches.

The event frame exposure mode is selected via the GUI: either `Constant-Duration` (conventional computer vision Nyquist sampling), or via more interesting, activity-driven, constant-information methods (`Cosntant-Count` and `Area-Event-Count`). 

```python
import matplotlib.pyplot as plt
import numpy as np
import pyjaer

jaer = pyjaer.launch()                 # start the installed jAER, remote control on. Will warn about unnamed module load.
plt.ion()                              # interactive window that can update in the loop. It returns the object by default which you can ignore.
image = None
try:
    while True:
        evt = jaer.event_frame()      # image, timestamp_start_us, timestamp_end_us
        frame = evt.image              # uint8 (height, width) event-count histogram
        # aps = jaer.aps_frame()      # DAVIS grayscale
        # frame = np.flipud(aps.image) # uint8 scaled from this frame's min and max
        # raw = aps.pixels              # uint16 (height, width) as captured
        # t_us = aps.timestamp_us       # frame end, microseconds
        if image is None:
            image = plt.imshow(frame, cmap="gray", vmin=0, vmax=255)
            plt.axis("off")
        else:
            image.set_data(frame)      # replace pixels; keep the same window
        plt.pause(0.001)               # let matplotlib draw this frame
finally:
    jaer.quit()                        # File → Exit, then wait for the process, ^c the python loop to exit jaer
```

To control the output event frames, in jAER use **File → Remote → DNN shared memory output…** and set `outputMode` to **EventCountFrames**. The red boxes in the screenshot mark `outputMode` and the frame settings (`dvsEventsPerFrame`, `dvsGrayScale`). The bar at the top is the enable toggle: red is stopped, green is streaming. The same window is documented in [DNN shared memory](../docs/README-DNN-OpenCV-ROS.md#dnn-shared-memory).

![DNN shared memory output. Red boxes mark outputMode EventCountFrames and the Frames settings.](images/dnn-shared-memory-output.png)

## Get raw events into python example

`events()` returns the next window as a NumPy array with fields `t` (microseconds), `x`, `y`, and `p`. The first call sets **File → Remote → DNN shared memory output…** to `outputMode` **EventWindows**. A camera has to be open and running, or a recording has to be playing. Matplotlib is not part of pyjaer (`uv pip install matplotlib`).

Each line prints that window's event count and its event rate. On this camera every event in one window carries the same `t`, so the timestamp span is 0. The rate is the count divided by the wall-clock time since the previous window. The plot is that rate against time since the loop started.

```python
import time
import matplotlib.pyplot as plt
import pyjaer

jaer = pyjaer.launch()                 # start the installed jAER, remote control on
plt.ion()
times = []
rates = []
line = None
started = time.perf_counter()
previous = started
try:
    while True:
        events = jaer.events()         # next (t, x, y, p) window
        now = time.perf_counter()
        n = len(events)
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
        else:
            line.set_data(times, rates)
            plt.gca().relim()
            plt.gca().autoscale_view()
        plt.pause(0.001)
finally:
    jaer.quit()                        # Ctrl-C the loop to exit jAER
```
Here is example of successful run, showing activity from DELTA10 NRV camera with hand waving:

![Event rate from the raw-events example, next to the jAER view.](images/event-rate-example.png)

## Network trust

Remote control is off unless the preference is on or this process was started with `-Djaer.remoteControl=true`. The sockets listen on every interface. Any host that can send UDP to them can run the registered commands. Reaching those ports from outside your LAN is the job of the host firewall. There is no password. Discovery on UDP 8994 only lists ports; it does not run a command.

Reviewed command handlers do not pass the datagram to a shell, a script engine, `Class.forName` on a caller string, or Java deserialization. Bias and Davis tweak commands parse a number or an enum name.

These commands are still real effects, and a host on the LAN can use them:

- `startrecording` creates or overwrites a file at the path in the command.
- `openfile` opens a recording the jAER process can read.
- `loadnrvsettings` reads a text file and writes those register values to the camera. The parser does not run the file as code.
- `setnrvreg` writes one I2C register.
- `quit` exits jAER. It takes no arguments and uses the normal File → Exit path.
- `sharedmemory on EventWindows` or `sharedmemory on EventCountFrames` turns the shared-memory filter on or off. The mode is one of those two names. `sharedmemory aps on` publishes DAVIS grayscale frames beside that mode. The commands do not take a path.
- `NoiseTesterFilter` can aim its CSV writer at a path in `csvFilename`. The ITD filter’s `saveitd` / `savefreqbins` commands can write a file whose name is in the command.
- `ServoTest` and `DrummerServer` are separate lab windows with their own sockets. They are not the AEViewer or chip ports. Their commands set a servo value or a list of beat intervals.

The shared-memory TCP server stays on `127.0.0.1`.

## What this package does not do

It does not upload itself to PyPI, speak mDNS, or open the older UDP event-stream transport. Maintainers upload a release with `ant pyjaer-publish` ([README-pyjaer-pypi.md](README-pyjaer-pypi.md)). Live events here are EventWindows from shared memory.

## Virtual environment with uv

[`uv`](https://docs.astral.sh/uv/) installs into a virtual environment. Use this section when you are not installing into an environment you already have. pyjaer needs Python 3.11 or newer. The blocks below are an editable install from a checkout of this repository. For the published package, use `uv pip install pyjaer` in place of `uv pip install -e pyjaer`. Create the environment once per checkout, from the jAER repository root. A later terminal only needs the activate line.

Pass the version on `uv venv`. Two shortcuts reuse an old interpreter:

- `uv python install` with no version prints `Python is already installed` and does not fetch a newer one.
- `uv venv --managed-python` then uses the interpreter uv already installed. On this machine that is 3.9.25, and it ignores a Python 3.13 that is already installed.

`--python ">=3.11"` skips 3.9 and selects a newer interpreter (3.13 here). `--clear` replaces a `.venv` already in this folder. Run `deactivate` first. Windows cannot replace `.venv` while this shell is using it. `--clear` does not change an environment stored in another project.

Linux, macOS, or WSL:

```bash
deactivate
uv venv --clear --python ">=3.11"
source .venv/bin/activate
python -c "import sys; print(sys.version)"
uv pip install -e pyjaer
```

Windows PowerShell:

```powershell
deactivate
uv venv --clear --python ">=3.11"
.\.venv\Scripts\activate
python -c "import sys; print(sys.version)"
uv pip install -e pyjaer
```

The version line should start with 3.11 or higher. The prompt shows `(jaer)` because uv names it after this folder. The prompt is not the Python version. `import pyjaer` then resolves inside this `.venv`.

When nothing on the machine is 3.11 or newer, name a version so uv downloads it, then make the environment from that version:

```bash
uv python install 3.13
uv venv --clear --python 3.13
```

If PowerShell blocks `activate`, allow scripts for your user once, then activate again:

```powershell
Set-ExecutionPolicy -Scope CurrentUser RemoteSigned
.\.venv\Scripts\activate
```

This checkout is often inside Dropbox. After `.venv` exists, tell Dropbox not to sync that folder (right-click `.venv` → **Don't sync to Dropbox**, or the current selective-sync equivalent). A virtual environment is thousands of local files. `.venv/` is gitignored.

With the standard library, when `uv` is not installed, `python -m venv` also uses the `python` already on `PATH`. It does not download a newer interpreter. Point it at a Python 3.11 or newer you installed yourself:

```bash
python3.11 -m venv .venv
source .venv/bin/activate
python -m pip install -e pyjaer
```

```powershell
py -3.11 -m venv .venv
.\.venv\Scripts\activate
python -m pip install -e pyjaer
```
