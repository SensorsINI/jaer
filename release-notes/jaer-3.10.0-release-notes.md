<!--
  Draft for public jAER 3.10.0. Paste-ready once you are happy with the wording.
  The Release workflow requires this filename (jaer-3.10.0-release-notes.md)
  and VERSION.txt equal to 3.10.0.

  Download links point at tag 3.10.0. They 404 until that Release is published.
  Install steps stay the website guide.
  Image links use raw.githubusercontent.com so they render in the Release body
  after these files are on master.

  Shot in this draft (release-notes/3.10.0/):
    dnn-shared-memory-output.png
      New outputMode names EventPackets and EventFrames. PNG, not yet WebP.

  pyjaer 3.10.0 is published to PyPI after this jAER is Latest.
  Tagging does not upload PyPI. jAER 3.9.0 stays paired with pyjaer 0.1.0.

  SciDVSFX10 USB 2 streaming is still unreliable. Camera-side work to fix
  that is ongoing. These notes do not present USB 2 as a working path.
-->

**jAER 3.10.0** follows **[3.9.0](https://github.com/SensorsINI/jaer/releases/tag/3.9.0)**. The major new features are in **[pyjaer](https://github.com/SensorsINI/jaer/blob/master/pyjaer/README.md)** on **[PyPI](https://pypi.org/project/pyjaer/)**, which now uses the same version number as this installer: `uv pip install pyjaer==3.10.0`. Now a live pyjaer client reads raw event packets, uint8 event-count frames, and DAVIS grayscale frames from **File → Remote → DNN shared memory**. `pyjaer.reader` opens an `.aedat4` recording, including jAER LBEV event bins and IMU samples, without starting jAER. 
[Fixes:](#fixes) 
Shared-memory modes are renamed to **EventPackets** and **EventFrames**. DAVIS APS frames publish on their own mmap. **Filters** hides the remote I/O outputs by default. ROS bag playback shows frames, events, and IMU on one timeline. Windows restore their saved size before they appear.

## Download

| You have | CPU | Download |
|---|---|---|
| Windows 10 / 11 | x64 | [jAER_windows-x64_3_10_0.exe](https://github.com/SensorsINI/jaer/releases/download/3.10.0/jAER_windows-x64_3_10_0.exe) |
| macOS | Apple Silicon (M1–M4) | [jAER_macos_aarch64_3_10_0.dmg](https://github.com/SensorsINI/jaer/releases/download/3.10.0/jAER_macos_aarch64_3_10_0.dmg) |
| macOS | Intel | [jAER_macos_3_10_0.dmg](https://github.com/SensorsINI/jaer/releases/download/3.10.0/jAER_macos_3_10_0.dmg) |
| Linux | x64 | [jAER_unix_3_10_0.sh](https://github.com/SensorsINI/jaer/releases/download/3.10.0/jAER_unix_3_10_0.sh) |
| Linux | x64 `.deb` | [jAER_linux-amd64_3_10_0.deb](https://github.com/SensorsINI/jaer/releases/download/3.10.0/jAER_linux-amd64_3_10_0.deb) |
| Any OS | Sample data (~995 MB) | [jaer-sample-data.zip](https://github.com/SensorsINI/jaer/releases/download/3.10.0/jaer-sample-data.zip) ([README](https://github.com/SensorsINI/jaer/blob/master/jaerSampleData/README.md)) |

Each installer includes a bundled [Eclipse Temurin](https://adoptium.net/) JDK 25. You do not install Java yourself. GitHub lists the same files again under **Assets**. These links work after the `3.10.0` Release is published.

Install, update, and uninstall steps are in the **[Install Guide](https://jaerproject.org/install/)**.

On Windows, `winget install SensorsINI.jAER` installs jAER from the Microsoft catalog. The catalog moves to 3.10.0 after this release is published. On macOS, `brew install --cask jaer` from the `sensorsini/jaer` tap does the same after the cask is updated.

Python users: install jAER 3.10.0 first, then `uv pip install pyjaer==3.10.0`. PyPI is updated after this Release is Latest. jAER **3.9.0** stays paired with **pyjaer 0.1.0**. Keep that pin if you stay on the 3.9.0 installer. `pip install pyjaer` after this release installs 3.10.0, and that live client talks to jAER 3.10.0.

## New features

1. [pyjaer 3.10.0](#pyjaer)
2. [DNN shared memory](#dnn-shared-memory)
3. [SciDVS biases](#scidvs)
4. [Filters and the view](#filters-and-view)

## Also in this release

The [software comparison](https://github.com/SensorsINI/jaer/blob/master/docs/event-sensor-software-comparison-table.md) lists **EvHandy** and keeps the same package rows as the README excerpt. [jaerproject.org](https://jaerproject.org) shows the Stable release date on **Download Stable**, and the landing page has **Give Feedback** and **Forum**.


<h3 id="pyjaer">pyjaer 3.10.0</h3>

**[pyjaer](https://github.com/SensorsINI/jaer/blob/master/pyjaer/README.md)** 3.10.0 launches jAER 3.10.0, sends its UDP remote-control commands, and reads what **File → Remote → DNN shared memory** publishes. jAER stays the desktop app. The package does not import PyTorch. The live client depends on NumPy. Python 3.11 or newer. Compressed AEDAT-4 files also need the `reader` extra (`lz4`, `zstandard`). After this jAER is Latest, install from **[PyPI](https://pypi.org/project/pyjaer/)**:

```shell
uv pip install pyjaer==3.10.0
uv pip install pyjaer[reader]==3.10.0
```

A checkout of this repository can use `uv pip install -e pyjaer` instead. Testers of an `-rc` installer use that same checkout. Do not upload PyPI from an `-rc` tag.

```python
import pyjaer

jaer = pyjaer.launch()                 # starts the installed jAER if it is not already running
events = jaer.events()                 # NumPy array, fields t, x, y, p
window = jaer.event_window()           # same packets, with seq and timestamps
frame = jaer.event_frame()             # uint8 event-count image
aps = jaer.aps_frame(timeout=0.3)      # DAVIS grayscale: pixels uint16, image uint8
jaer.quit()
```

`attach()` connects to a jAER that is already running on this computer and does not start a second process. Viewer helpers now include `single_step()`, `set_accumulation_mode()`, `set_accumulation_duration()`, `set_accumulation_count()`, and `set_event_window()`.

`event_frame()` returns an `EventFrame`: `image` (uint8), `timestamp_start_us`, `timestamp_end_us`, and `seq`. `aps_frame()` returns an `ApsFrame`: `pixels` (uint16), `image` (uint8 scaled from that frame), `timestamp_us`, and `seq`. `event_window()` returns the EventPackets packet with the same `seq` tracking. `EventWindow` and `ApsFrame` also report `source_id`. That number changes each time the viewer opens a recording, including a reopen of the same file. Reset cross-packet state on a new ID. Older publishers report `0`.

Frame and APS reads wait for a newer mmap slot. They raise `TimeoutError` when nothing newer arrives. A paused viewer does not hand back the last slot again. The first call returns the newest slot already in the file. Pass `first="oldest"` to take the oldest slot already there.

`pyjaer.reader` opens an `.aedat4` file without starting jAER. It reads DV `EVTS`, `FRME`, and `IMUS` packets, expands jAER `LBEV` lossy time bins, and returns IMU samples. `read_events()`, `read_frames()`, and `read_imu()` load the whole file. `open_aedat4()` streams one packet at a time. Default `coordinates="jaer"` keeps jAER-written files in chip-view coordinates (`y=0` at the bottom) and flips DV / iniVation files into that same view.

Examples in [`pyjaer/examples/`](https://github.com/SensorsINI/jaer/tree/master/pyjaer/examples): `show_event_frames.py`, `plot_event_rate.py`, `show_davis_output.py`, `play_davis_recording.py`.

This client sends `EventPackets`, `EventFrames`, `sharedmemory aps`, and `sharedmemory window`. jAER 3.9.0 rejects those names. Live use of 3.10.0 needs the 3.10.0 installer. Disk reads with `pyjaer.reader` do not start jAER.

`frames()` is gone. Use `event_frame()` for the uint8 event-count image, or `aps_frame()` for the DAVIS camera picture. The former mode names `EventWindows` and `EventCountFrames` are still accepted by jAER.

The full guide, including the virtual-environment steps and the command list, is in **[pyjaer/README.md](https://github.com/SensorsINI/jaer/blob/master/pyjaer/README.md)**. Version notes are in **[pyjaer/CHANGELOG.md](https://github.com/SensorsINI/jaer/blob/master/pyjaer/CHANGELOG.md)**. ([2ef13afe6](https://github.com/SensorsINI/jaer/commit/2ef13afe6), [da27bd876](https://github.com/SensorsINI/jaer/commit/da27bd876), [55c377cef](https://github.com/SensorsINI/jaer/commit/55c377cef), [7052f1f9c](https://github.com/SensorsINI/jaer/commit/7052f1f9c), [0c304d20a](https://github.com/SensorsINI/jaer/commit/0c304d20a))

<h3 id="dnn-shared-memory">DNN shared memory</h3>

**File → Remote → DNN shared memory output…** is the publisher pyjaer reads. Two DVS modes share one path. DAVIS APS frames use a second file and port and leave `outputMode` alone.

| Mode | Payload | pyjaer | TCP |
|---|---|---|---|
| **EventPackets** | packed `(t, x, y, p)` packets | `events()`, `event_window()` | `127.0.0.1:14101` |
| **EventFrames** | uint8 event-count image | `event_frame()` | `127.0.0.1:14100` |
| **APS frames** (`publishAps`) | uint16 grayscale `FramePacket` | `aps_frame()` | `127.0.0.1:14102` |

**EventPackets** close on a constant event count or a constant duration (`TimeIntervalUs`). **EventFrames** close on a constant count, a constant duration, or an area event count. Event-count frames are clipped to the sensor size, so **Set Output Image To Full Frame** stops at full resolution. EventFrames is a 32-slot ring. Every completed histogram is published. A slow reader misses overwritten slots.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.10.0/dnn-shared-memory-output.png" alt="DNN shared memory output dialog. outputMode is EventPackets. The overview lists EventFrames and EventPackets." width="55%" />

**publishAps** writes each new grayscale frame while EventPackets or EventFrames keeps running. A frame is new when its start/end timestamp pair differs from the last published pair. Playback and pause redraws of the same `FramePacket` are left out of the mmap. `sharedmemory aps on` turns that publisher on. `sharedmemory off` stops APS too.

**Show output (EventFrames only)** hides or restores the histogram window. Closing that window and turning the toggle back on rebuilds it. Hiding **Filters** leaves the preview open. **renderAllDvsFrames** paints every queued histogram, so a single step can show a short burst.

The first `event_frame()` or `events()` call selects the matching mode. `aps_frame()` turns on APS publishing and leaves the DVS mode running, so events and grayscale can flow together. Paths and ports stay the filter’s saved preferences. Shared memory stays on `127.0.0.1`.

File preview chips no longer restore a saved DNN, ROS, or OpenCV output and take the live viewer ports. A bind failure now names the process that holds the port. ([50f8502b9](https://github.com/SensorsINI/jaer/commit/50f8502b9), [fb284c35a](https://github.com/SensorsINI/jaer/commit/fb284c35a), [7d1ad6c87](https://github.com/SensorsINI/jaer/commit/7d1ad6c87), [9c6a701f2](https://github.com/SensorsINI/jaer/commit/9c6a701f2), [a2ad2fee0](https://github.com/SensorsINI/jaer/commit/a2ad2fee0), [3fff56c42](https://github.com/SensorsINI/jaer/commit/3fff56c42))

<h3 id="scidvs">SciDVS biases</h3>

**SciDVS** and **SciDVSFX10** load default biases from [`deviceSettings/SciDVS/SciDVS.xml`](https://github.com/SensorsINI/jaer/blob/master/deviceSettings/SciDVS/SciDVS.xml). `SciDVS_APS.xml` is the other shipped set. The bias dialog starts in that folder. ([c044b8f8f](https://github.com/SensorsINI/jaer/commit/c044b8f8f))

**SciDVSFX10** streaming on USB 2 is still unreliable. Work on the camera to fix that is ongoing. Use a SuperSpeed port.

<h3 id="filters-and-view">Filters and the view</h3>

**Filters** has **Hide remote**, on by default. DNN shared memory, ROS2 / Foxglove, and OpenCV camera output stay off the filter list. Those three are also on **File → Remote**. Uncheck **Hide remote** to show them. A remote filter whose controls are expanded stays visible. ([d9fbc40ef](https://github.com/SensorsINI/jaer/commit/d9fbc40ef))

**File → Preferences** focuses the Filter field when the dialog opens. The mouse wheel steps the spinners. **Minimum rendering rate** can go down to 0.1 Hz (one frame every 10 s). The default floor stays 1 Hz. LEFT, **View → Set rendering rate**, and the Rendering rate spinner honor the floor you set. Going below the current minimum shows a warning that points at the setting. ([f9ed04c77](https://github.com/SensorsINI/jaer/commit/f9ed04c77), [41c43f0bc](https://github.com/SensorsINI/jaer/commit/41c43f0bc))

<h2 id="fixes">Fixes</h2>

###  ROS Playback and Save-As fix

A ROS bag now plays frames, events, and IMU on one timeline. Bag images used to expand into readout address-events, so the APS FIFO filled and dropped frames, and **Save As** deleted busy DVS stretches. Frames use the image header stamp, which matches DVS time. Marker keys on a bag log a warning. ([528f1297e](https://github.com/SensorsINI/jaer/commit/528f1297e))

### Opening recordings always shows the recording path
Opening a recording logs `Opening recording:` and the absolute path, including Recent Files and a drop on the OpenGL canvas. ([8daa457f1](https://github.com/SensorsINI/jaer/commit/8daa457f1))

### More fixes
1. Saved window bounds are restored before the viewer, Filters, and bias windows are first shown. Those windows used to appear at packed size and then jump. ([9bd910707](https://github.com/SensorsINI/jaer/commit/9bd910707))
2. After sleep, a hidden `ImageDisplay` skips a failed OpenGL paint. Waking the machine had thrown an uncaught `GLException` from `GLJPanel.paintComponent`. Confirmed over three wake cycles. The cochlea ADC strip is a plain panel. ([e6eee37ea](https://github.com/SensorsINI/jaer/commit/e6eee37ea))
3. The DAVIS overlay counts each APS frame once. The white frame bar and **Frame N** caption used to increment on every blit of the same `FramePacket`, including paused redraws and overlapping AEDAT-4 slices. ([8dcc9eb6c](https://github.com/SensorsINI/jaer/commit/8dcc9eb6c))
4. `ImageDisplay` centers the first paint on a HiDPI screen. The GL viewport uses surface pixels. ([3fff56c42](https://github.com/SensorsINI/jaer/commit/3fff56c42))
5. Windows EventPackets remaps release the mapped buffer. Chip cleanup closes DNN sockets and DVS preview windows. ([da27bd876](https://github.com/SensorsINI/jaer/commit/da27bd876))
6. Orphan DAVIS APS `SignalRead` warnings print twice per burst, then once every three seconds, and again after a quiet gap. ([8daa457f1](https://github.com/SensorsINI/jaer/commit/8daa457f1))

