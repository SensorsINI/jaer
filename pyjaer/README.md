# pyjaer

`pyjaer` is a lightweight python package that controls jAER and reads camera output over a very fast local shared memory interface. For training DNNs, it also reads offline AEDAT-4 recordings either completely into memory or by packets. It targets training or testing a local neural network from sensor output, either recorded or live.

This screenshot shows jAER supplying data to an experimental pose estimation network:

<img src="pyjaer-juggling-example.png" alt="jAER DAVIS juggling view next to a 2D pose estimation window." width="800" />

`pyjaer` [launches jAER](#start-and-stop-jaer), sends its [UDP remote-control commands](#commands), and reads what **File → Remote → DNN shared memory** publishes ([Events and frames](#events-and-frames)), either:
 * raw `(t, x, y, p)` packets (typically used downstream for algorithmic event-by event processing, or for driving DNNs with voxel-grids, formed downstream; [Event rate](#event-rate)),
 * uint8 event-count images ([Event-count frames](#event-count-frames)) and/or DAVIS grayscale frames ([DAVIS grayscale and event counts](#davis-grayscale-and-event-counts); typically used for driving CNNs),

 Additonally, [`pyjaer.reader`](#recordings-on-disk) opens an `.aedat4` file on disk, including jAER LBEV lossy event bins and IMU samples, typically used for offline training or inference ([Play a DAVIS recording](#play-a-davis-recording)).

 For testing DNNs, pyjaer can either run live, grabbing whatever is the latest sensor data and doing its best to keep up with the live data stream, or if the user is playing a recording, it can single-step jAER to allow it to keep up with the data.

jAER stays a desktop app. This package does not import PyTorch. OpenCV, ROS, HDF5, and CSV stay in [the live-camera guide](../docs/README-DNN-OpenCV-ROS.md). Version notes are in [CHANGELOG.md](CHANGELOG.md).

Install from **[PyPI](https://pypi.org/project/pyjaer/)**. Python 3.11 or newer. The live client depends on NumPy. Compressed AEDAT-4 files also need the `reader` extra (`lz4`, `zstandard`).

```shell
uv pip install pyjaer
uv pip install pyjaer[reader]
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
jaer.close()                    # restore mmap this session changed, leave jAER running
```

`pyjaer.launch()` returns the session. There is no `pyjaer.quit()`. Call `jaer.quit()` on that session. The jAER command is `quit`, the same word as File → Exit. `jaer.viewer.quit()` sends only that command. `jaer.quit()` sends it and, when this session started the process, waits for it to exit.

`jaer.close()` puts DNN shared memory back to the state this session found, then closes the control sockets. Use it when you attached to a window that should keep running. `quit()` does that restore first when this session did not start jAER. The process also restores on interpreter exit. A GUI toggle or another TCP client that changed the publisher after pyjaer started is left as it is.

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

- **Viewer** — recording, playback, open file, pause, single step, accumulation, timestamps, NRV settings, quit, shared memory.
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
jaer.viewer.single_step()
jaer.viewer.set_accumulation_mode("constant-duration")  # CD; also constant-count / CC, area-event-count / AEC
jaer.viewer.set_accumulation_duration(0.02)             # seconds, CountDuration
jaer.viewer.set_accumulation_count(30000)               # events; AEC uses events per area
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
events = jaer.events()                 # raw (t, x, y, p) windows
window = jaer.event_window()          # same windows, with seq and timestamps
frame = jaer.event_frame()            # uint8 image plus start and end timestamps
aps = jaer.aps_frame(timeout=0.3)     # DAVIS grayscale: pixels uint16, image uint8
```

`event_frame()` is **not** the camera picture. It returns an `EventFrame`, the event-count histogram from `outputMode` EventFrames:

| Field | Type | Meaning |
|---|---|---|
| `image` | uint8 `(height, width)` | event counts scaled to 0–255 |
| `timestamp_start_us` | int | first event in the window, microseconds |
| `timestamp_end_us` | int | last event in the window, microseconds |
| `seq` | int | mmap publication number |

`aps_frame()` is the DAVIS grayscale frame. It returns an `ApsFrame`:

| Field | Type | Meaning |
|---|---|---|
| `pixels` | uint16 `(height, width)` | grayscale as captured. jAER `y=0` is the bottom row |
| `image` | uint8 `(height, width)` | `pixels` scaled from that frame’s own min and max, for display and for HRNet |
| `timestamp_us` | int | frame end, microseconds |
| `seq` | int | mmap publication number |

The first call of each read enables its publisher for this session. That enable does not write the DNN filter preferences, so the next jAER start still follows the GUI toggle. `jaer.close()` restores the publisher state from before that first call. `events()` and `event_frame()` select `outputMode` and are mutually exclusive with each other. `aps_frame()` publishes on its own mmap and TCP port and leaves that mode alone, so events can keep flowing. Paths and ports stay the filter’s saved preferences:

| Read | File | TCP |
|---|---|---|
| `events()` | `jaer_dvs_events.mmap` | 14101 |
| `event_frame()` | `jaer_dvs_frames.mmap` | 14100 |
| `aps_frame()` | `jaer_aps_frames.mmap` | 14102 |

On Windows those special memory-map files are under `%TEMP%\jaer\`. On Linux and macOS they are under `/tmp/jaer/`. You can also enable the DVS publisher with **File → Remote → DNN shared memory output…** and the green toggle. `sharedmemory aps on` turns on APS frames. Modes, paths, and the byte layout are in [DNN shared memory](../docs/README-DNN-OpenCV-ROS.md#dnn-shared-memory).

`events()` returns the next raw window. It waits up to 2 seconds.

`event_window(timeout=0.3)` returns that same EventPackets packet as an `EventWindow`: `events`, `timestamp_start_us`, `timestamp_end_us`, `width`, `height`, and `seq`. It tracks `seq` the way `event_frame()` does, so a drain loop can pass `timeout=0` and `first="oldest"`. EventPackets is double-buffered. `jaer.viewer.set_event_window("TimeIntervalUs", 20000)` closes a packet after 20 ms even when the event rate is low. The default EventPackets slice is an event count. A packet can also close on a constant duration.

`EventWindow` and `ApsFrame` also expose `source_id`. It changes each time the viewer opens a recording (even if it reopens the same file). Reset any cross-packet state on a new ID and ignore older IDs that are still buffered on the other ring. `0` means no recording ID is available, as on older jAER builds.

`event_frame(timeout=0.3)` and `aps_frame(timeout=0.3)` return the oldest unread slot, the next sequence number this process has not already handed back. Event-count frames use a 32-slot ring, so a burst from one jAER packet is not skipped when the reader keeps up. A slow reader still misses slots that were overwritten. `timeout` is seconds, and the default is 0.3. A slot already returned is not returned again, including when jAER is paused and the mmap still holds that frame. When nothing newer shows up, the call raises `TimeoutError`. Catch that when a plot should stay open with no new camera frame. The first call still returns the newest frame already in the file. Pass `first="oldest"` to take the oldest slot already in the file instead. A publisher that starts its sequence over counts as new. `aps_frame()` needs a chip that emits grayscale `FramePacket`s (DAVIS346, DAVIS240, or a recording of one).

### If jAER exits and starts again

A pause still answers the control socket. After a read timeout, about once a second, `event_frame()`, `events()`, `event_window()`, and `aps_frame()` send `sharedmemory status` to the viewer they already use. If that times out, they call `discover()` for a local viewer. A new process id replaces this session: the old mmap path and sequence are dropped, mmap is enabled again with `session`, and the first new frame is the newest slot in the new file. The snapshot from the process that exited is discarded. The new session snapshots the new jAER before enabling, so `close()` still restores that window. A window started by hand still needs remote control on, the same as `attach()`. Two local jAER processes still attach to the first local discovery reply.

Skeleton. The reads already do the rediscovery; the loop only has to keep calling them:

```python
import pyjaer

jaer = pyjaer.attach()
while True:
    try:
        frame = jaer.event_frame(timeout=0.3)
    except TimeoutError:
        continue  # paused, or no local jAER is answering yet
    use(frame.image)
```

Runnable: [`examples/show_event_frames.py`](examples/show_event_frames.py). Start it while jAER is playing, quit jAER, start jAER again (`scripts/run-jaer.bat` turns remote control on), and open a recording. The plot stays up and frames resume. Close the plot window or Ctrl-C to stop.

## Recordings on disk

`pyjaer.reader` reads an `.aedat4` file without starting jAER. It decodes DV `EVTS`, `FRME`, and `IMUS` packets, LZ4 and ZSTD compression, and jAER `LBEV` lossy time bins. (External packagees [`aedat`](https://pypi.org/project/aedat/) and [`dv-processing`](https://dv-processing.inivation.com/) stop on jAER's `LBEV` packets).

`read_events()`, `read_frames()`, and `read_imu()` load the whole recording into memory. `open_aedat4()` opens the file, and `packets()` yields one decoded packet at a time. `recording.events()`, `recording.frames()`, and `recording.imu()` also collect the whole file, the same as the three helpers.

```python
from pyjaer.reader import open_aedat4, read_events, read_frames, read_imu

events = read_events("clip.aedat4")          # every event in RAM: t, x, y, p
frames = read_frames("clip.aedat4")          # every DAVIS APS frame in RAM: pixels uint16
imu = read_imu("clip.aedat4")                # every IMU sample in RAM

with open_aedat4("clip.aedat4") as recording:
    print(recording.compression_name, recording.size_x, recording.size_y)  # header only
    for packet in recording.packets():       # one packet from disk at a time
        if packet.events is not None:
            ...                              # this packet's events
        elif packet.frame is not None:
            image = packet.frame.image       # this packet's grayscale image
        elif packet.imu is not None:
            ...                              # this packet's IMU samples
```

Events use the same structured dtype as `events()`: `t` microseconds, `x`, `y`, `p` 0 or 1. A DAVIS frame matches `aps_frame()`: `pixels` uint16 `(height, width)`, `image` uint8 scaled from that frame, `timestamp_us` the frame end. Default `coordinates="jaer"` keeps jAER-written files in chip-view coordinates (`y=0` at the bottom). DV / iniVation files store OpenCV `y=0` at the top; the reader flips those into jAER coordinates. Pass `coordinates="file"` to keep the bytes as stored.

`read_imu()` returns a structured array. A camera with no IMU stream, or with the IMU turned off, returns an empty array.

| Field | Type | Meaning |
|---|---|---|
| `t` | int64 | sample time, microseconds |
| `temperature` | float32 | °C |
| `accel_x`, `accel_y`, `accel_z` | float32 | g |
| `gyro_x`, `gyro_y`, `gyro_z` | float32 | deg/s. `gyro_x` is tilt, `gyro_y` is yaw, `gyro_z` is roll, camera viewpoint |
| `mag_x`, `mag_y`, `mag_z` | float32 | magnetometer. DAVIS writes 0 |

Install the extra before opening a compressed file: `uv pip install pyjaer[reader]`, or from this checkout `uv pip install -e "pyjaer[reader]"`.

## Examples

Runnable scripts are in [`examples/`](examples/). From the jAER repository, with the virtual environment active:

```shell
python pyjaer/examples/show_event_frames.py
python pyjaer/examples/plot_event_rate.py
python pyjaer/examples/show_davis_output.py
python pyjaer/examples/play_davis_recording.py "jaerSampleData/DAVIS240C 2016  Tobi juggling.aedat4"
```

The first three scripts attach to a jAER that is already playing. If nothing answers discovery, they start the installed jAER. Close the plot window or Ctrl-C to stop. That restores DNN mmap if the script turned it on. jAER exits only when that script started it. If you quit jAER and start it again while a plot is open, the same script finds the new window. Matplotlib is separate (`uv pip install matplotlib`). A camera has to be open and running, or a recording has to be playing.

[`play_davis_recording.py`](examples/play_davis_recording.py) reads the file with `pyjaer.reader` and does not start jAER.

### Event-count frames

[`show_event_frames.py`](examples/show_event_frames.py) plots `event_frame().image`, a uint8 event-count image, shape `(height, width)`. `timestamp_start_us` and `timestamp_end_us` are the first and last event times in that window. jAER stores `y=0` on the bottom row, so the script flips the image for display.

The exposure mode is selected in the GUI: `Constant-Duration`, `Constant-Count`, or `Area-Event-Count`.

In jAER, **File → Remote → DNN shared memory output…** and `outputMode` **EventFrames**. The first `event_frame()` call sends that command. The red boxes in the screenshot mark `outputMode` and the frame settings (`dvsEventsPerFrame`, `dvsGrayScale`). The bar at the top is the enable toggle: red is stopped, green is streaming. The same window is documented in [DNN shared memory](../docs/README-DNN-OpenCV-ROS.md#dnn-shared-memory). EventFrames can close on a constant count, a constant duration, or an area event count.

![DNN shared memory output. Red boxes mark outputMode EventFrames and the Frames settings.](images/dnn-shared-memory-output.png)

### Event rate

[`plot_event_rate.py`](examples/plot_event_rate.py) reads `events()`, a NumPy array with fields `t` (microseconds), `x`, `y`, and `p`. The first call sets `outputMode` to **EventPackets**.

Each line prints that window's event count and its event rate. On some cameras every event in one window carries the same `t`, so the timestamp span is 0. The rate is then the count divided by the wall-clock time since the previous window. The plot is that rate against time since the loop started.

Here is a run with a DELTA10 NRV camera and a hand waving:

![Event rate from the raw-events example, next to the jAER view.](images/event-rate-example.png)

### DAVIS grayscale and event counts

[`show_davis_output.py`](examples/show_davis_output.py) opens two windows: the DAVIS grayscale picture (`aps_frame().image`, uint8 scaled from that frame) and the event-count image. It exits immediately when the chip class reported by discovery does not contain `Davis`. That covers a live DAVIS and a DAVIS recording. `aps_frame().pixels` is the uint16 capture. `timestamp_us` is the frame end in microseconds.

### Play a DAVIS recording

[`play_davis_recording.py`](examples/play_davis_recording.py) takes an `.aedat4` path. It plays the first 10 seconds by default (`--seconds`). DVS events are accumulated in 20 ms CountDuration slices (`--slice-ms`) in one window. If the file has APS frames, those appear in a second window. Playback follows recording timestamps. Close the windows or Ctrl-C to stop. Needs `pyjaer[reader]` and matplotlib.

## Network trust

Remote control is off unless the preference is on or this process was started with `-Djaer.remoteControl=true`. The sockets listen on every interface. Any host that can send UDP to them can run the registered commands. Reaching those ports from outside your LAN is the job of the host firewall. There is no password. Discovery on UDP 8994 only lists ports; it does not run a command.

Reviewed command handlers do not pass the datagram to a shell, a script engine, `Class.forName` on a caller string, or Java deserialization. Bias and Davis tweak commands parse a number or an enum name.

These commands are still real effects, and a host on the LAN can use them:

- `startrecording` creates or overwrites a file at the path in the command.
- `openfile` opens a recording the jAER process can read.
- `loadnrvsettings` reads a text file and writes those register values to the camera. The parser does not run the file as code.
- `setnrvreg` writes one I2C register.
- `quit` exits jAER. It takes no arguments and uses the normal File → Exit path.
- `sharedmemory status` reports whether DNN shared memory is on, the mode, APS, paths, and TCP clients. `sharedmemory on EventPackets` or `sharedmemory on EventFrames` turns the shared-memory filter on or off and writes that choice to preferences. Add `session` to change this run only. The former names `EventWindows` and `EventCountFrames` still work. `sharedmemory aps on` publishes DAVIS grayscale frames beside that mode. The commands do not take a path.
- `NoiseTesterFilter` can aim its CSV writer at a path in `csvFilename`. The ITD filter’s `saveitd` / `savefreqbins` commands can write a file whose name is in the command.
- `ServoTest` and `DrummerServer` are separate lab windows with their own sockets. They are not the AEViewer or chip ports. Their commands set a servo value or a list of beat intervals.

The shared-memory TCP server stays on `127.0.0.1`.

## What this package does not do

It does not upload itself to PyPI, speak mDNS, or open the older UDP event-stream transport. Maintainers upload a release with `ant pyjaer-publish` ([README-pyjaer-pypi.md](README-pyjaer-pypi.md)). Live events here are EventPackets from shared memory. Disk reads are `pyjaer.reader`.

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
