# jAER as a live camera server, and Python dataloaders

This is the user guide for **File → Remote** and for reading jAER recordings in Python.
In-app **Show Help** on each Remote dialog has filter-specific knobs and protocol details.

jAER can be used as a live or recorded-data server for downstream applications. I.e. you can leave jAER running, and jAER outputs for your downstream application.jAER does not load TensorFlow or PyTorch. A Python (or OpenCV / ROS) process consumes what jAER publishes. 

---

## Pick a path

| You want | Open | Consumer |
|----------|------|----------|
| A **webcam-like** stream for OpenCV, YOLO, Zoom, Meet | [OpenCV live camera](#opencv-live-camera) | `cv2.VideoCapture` or a Linux v4l2 device |
| **Lowest-latency events or frames** into a local DNN | [DNN shared memory](#dnn-shared-memory) | Python `mmap` + localhost TCP. **See also [`pyjaer`](/pyjaer/README.md)** |
| Frames on a **robot** or in **Foxglove** | [ROS2 and Foxglove](#ros2-and-foxglove) | `ros2 topic` or Foxglove Studio |
| **Train / evaluate offline** on recordings | [Python dataloaders](#python-dataloaders) | `pyjaer.reader`, `aedat`, `h5py`, or CSV |

Same **File → Remote** sinks work on a **live USB camera** and on **File → Open** playback. Playback is a repeatable “camera” for debugging the consumer.

---

## Common steps (any Remote sink)

1. Select the **AEChip** that matches the camera (or the recording).
2. Open a live device, **or** File → Open a sample / your `.aedat4`.
3. **File → Remote** → the sink you want. That only **opens** the control window.
4. Press the **green enable** toggle at the top of that window. The chip-view overlay must show the sink as running.
5. Closing the window does **not** stop publishing. Use the same toggle (red) to stop.

Optional: put a denoiser **above** the Remote filter in the Filter panel so the consumer sees cleaned events.

---

## OpenCV live camera

**File → Remote → OpenCV camera output…**

jAER assembles DVS / Davis frames and serves **HTTP Motion JPEG**. Stock OpenCV treats it as a camera.

```python
import cv2

cap = cv2.VideoCapture("http://127.0.0.1:8090/video.mjpg", cv2.CAP_FFMPEG)
ok, frame = cap.read()
```

```cpp
cv::VideoCapture cap("http://127.0.0.1:8090/video.mjpg", cv::CAP_FFMPEG);
```

Browser preview: <http://127.0.0.1:8090/> · still: `/snapshot.jpg`.

**frameSource:** Auto / RenderedPixmap follows the chip view (including Davis frames). ApsFrames is intensity only. DvsEventCount is an event histogram (mid-gray = zero).

**Linux webcam (Cheese, Zoom, Google Meet):** HTTP MJPEG is not a webcam. Check **publishV4l2**, set **outputSize** to **VGA (640×480)**, leave **v4l2Mjpeg** on. Overlay must show `/dev/video10 open MJPEG`. Load the loopback device once with sudo (`modprobe` details and Cheese workaround: in-app Help, or `scripts/cheese-jaer.sh`).

---

## DNN shared memory

**File → Remote → DNN shared memory output…**. This is the output filter used by  [`pyjaer`](/pyjaer/README.md).

jAER writes a **memory-mapped file** and a localhost **TCP JSON-lines** control channel (`HELLO` on connect, `FRAME_READY` per buffer). Two DVS payload modes share one path. DAVIS APS frames use a second file and port and do not switch `outputMode` off.

| `outputMode` | Payload | Typical consumer | TCP |
|--------------|---------|------------------|-----|
| **EventFrames** | 64×64 uint8 event-count image. Frames close on **ConstantDuration**, **ConstantCount**, or **AreaEventCount**. `pyjaer` `event_frame()` | [dextra-roshambo-python](https://github.com/SensorsINI/dextra-roshambo-python) | `127.0.0.1:14100` |
| **EventPackets** | packed `(t, x, y, p)` packets. Packets close on a constant event count or a constant duration | [rpg_e2vid](https://github.com/SensorsINI/rpg_e2vid) / FireNet | `127.0.0.1:14101` |
| **APS frames** (`publishAps`, not an `outputMode`) | uint16 grayscale `FramePacket`, dtype `U16` (3). `pyjaer` `aps_frame()` | FMPose3D / DAVIS | `127.0.0.1:14102` |

Default mmap paths (also shown as `mmapPath` in the dialog):

- Linux/macOS: `/tmp/jaer/jaer_dvs_frames.mmap`, `jaer_dvs_events.mmap`, or `jaer_aps_frames.mmap`
- Windows: `%TEMP%\jaer\` with those same file names

`event_frame()` in pyjaer is the event-count image: `image` is uint8 `(height, width)`, and `timestamp_start_us` / `timestamp_end_us` are the first and last event times. `aps_frame()` is the camera picture.

Remote commands and saved preferences still accept the former names `EventWindows` and `EventCountFrames`.

### EventFrames (Roshambo hello world)

1. `outputMode` = **EventFrames**. Defaults: 64×64, `dvsGrayScale=16`, `rectifyPolarities=true`. A frame can close after a constant event count, a constant duration, or an area event count.
2. Play a live camera, or [Davis346 Roshambo throws](https://drive.google.com/file/d/1hEI4HMODwAu6Pm9P4oDecePbfv--Lwbg/view?usp=drive_link) with chip **Davis346blue**.
3. Enable the filter. Overlay shows the mmap path.
4. In `dextra-roshambo-python`:

```bash
python consumer.py --jaer-mmap /tmp/jaer/jaer_dvs_frames.mmap --serial_port None --windowed
```

(`--jaer-tcp 127.0.0.1:14100` is implied. `--jaer-tcp None` polls mmap sequence numbers only.)

If the CNN image is upside-down, toggle **flipY** (jAER default is lower-left origin; OpenCV / training sets are often top-left).

### EventPackets (FireNet / E2VID)

1. `outputMode` = **EventPackets**. Leave `eventsPerWindow=0` to use `width × height × numEventsPerPixel` (0.35, same as E2VID). A packet can close after a constant event count or a constant duration (`TimeIntervalUs`).
2. Leave **flipY** on (Python / OpenCV / FireNet use upper-left `y`).
3. In `rpg_e2vid`:

```bash
uv run python live_reconstruction.py -c pretrained/E2VID_lightweight.pth.tar --auto_hdr --display --show_events
```

### APS frames (DAVIS grayscale)

Not an `outputMode`. **publishAps** writes each new grayscale `FramePacket` while EventPackets or EventFrames keeps running. A frame is new when its start/end timestamp pair differs from the last published pair. Playback and pause redraw can hand the same `FramePacket` to the filter again; those repeats are not written to the mmap.

1. Check **publishAps**, or send `sharedmemory aps on`. pyjaer `jaer.aps_frame()` sends `sharedmemory aps on session` on the first call, then `jaer.close()` restores the previous APS and enable state. `sharedmemory off` stops APS too. `sharedmemory status` reports the current publisher.
2. Default file `jaer_aps_frames.mmap` (same folder as the other two), TCP `127.0.0.1:14102`.
3. Play a DAVIS with APS on, or open a recording that contains frames (DAVIS346, DAVIS240C). Color frames are skipped.

`aps_frame()` returns an `ApsFrame`:

| Field | Type | Meaning |
|---|---|---|
| `pixels` | uint16 `(height, width)` | grayscale as captured; jAER `y=0` is the bottom row |
| `image` | uint8 `(height, width)` | `pixels` scaled from that frame’s own min and max |
| `timestamp_us` | int | frame end, microseconds |

`event_frame()` is the event-count histogram. `image` is uint8, shape `(height, width)`. `timestamp_start_us` and `timestamp_end_us` are the first and last event times in that window, in microseconds. The mmap stores those as uint64 at header offsets 36 and 28. Both are the 32-bit jAER timestamp, zero-extended.

`event_frame(timeout=0.3)` and `aps_frame(timeout=0.3)` wait for a slot whose `seq` this process has not already returned. The same slot is not returned again. The call raises `TimeoutError` when no newer slot appears within `timeout` seconds. The first call returns the newest slot already in the file. Pass `first="oldest"` to take the oldest slot already in the file instead.

Slot layout matches the other modes: two slots, 64-byte little-endian header, magic `JAER`, `seq` written last. `dtype` is `U16` (3). The sample at `(x, y)` is a uint16 at `offset = 64 + (y * width + x) * 2`. **apsFlipY** defaults off. Full header fields: in-app **Show Help** on this filter.

Byte layout of the EventFrames and EventPackets slots (`seq` is the publication fence): in-app **Show Help**. EventFrames is a 32-slot ring. Every completed histogram is published. The reader takes the oldest unread `seq`. A slow reader misses overwritten slots.

---

## ROS2 and Foxglove

**File → Remote → ROS2 / Foxglove frame output…**

Assembled DVS frames (not the OpenGL pixmap) go to **Foxglove Studio** and/or **ROS2**. No ROS2 install is required on the jAER machine (IHMC jros2 / Fast-DDS).

**Foxglove**

1. Enable the filter; leave **publishFoxglove** checked.
2. Foxglove: Open connection → Foxglove WebSocket → `ws://localhost:8765`.
3. Image layout → topic `/jaer/event_count` (or time-surface / voxel topics).

**ROS2** (another machine or the same one with a ROS2 distro): enable **publishRos2**, then `ros2 topic hz /jaer/event_count`. Domain ID matches `ROS_DOMAIN_ID`.

Frame types: **EventCountHistogram**, **TimestampImages**, **VoxelGrid**. Details: in-app Help.

---

## Python dataloaders

jAER records **AEDAT-4** (`.aedat4`) by default — the same DV container [iniVation documents](https://docs.inivation.com/software/software-advanced-usage/file-formats/aedat-4.0.html). Format table and Save As options: [`README-file-formats.md`](README-file-formats.md).

**Y origin:** jAER’s chip view has `y=0` at the **bottom**. Files written by DV / iniVation software use OpenCV `y=0` at the **top**. Python image code almost always wants top-left; flip with `y = height - 1 - y` if the picture is upside-down. **File → Save As → DSEC HDF5** stores `y=0` at the top.

### Easiest numpy: File → Save As

Open the recording (not a live camera). **File → Save As…** (`Ctrl+Shift+S`).

**DSEC HDF5** (image coordinates, `p` 0=off / 1=on):

```python
import h5py

with h5py.File("clip.h5", "r") as f:
    t = f["events/t"][:]   # microseconds
    x = f["events/x"][:]
    y = f["events/y"][:]   # y=0 at top
    p = f["events/p"][:]   # 0=off, 1=on
```

**CSV / text** (RPG-style default is space-separated `t_sec x y p`, polarity 0/1):

```python
import numpy as np

t, x, y, p = np.loadtxt("clip.txt", unpack=True)
```

Optional IN/OUT markers clip the export. Optional **Apply EventFilters** writes the filtered stream.

### Read `.aedat4` in pyjaer, including LBEV

[`pyjaer.reader`](../pyjaer/README.md#recordings-on-disk) opens the file in this tree. It reads DV `EVTS` / `FRME` / `IMUS` packets and expands jAER **LBEV** lossy time bins. Install `pyjaer[reader]` for LZ4 and ZSTD.

```python
from pyjaer.reader import read_events, read_frames, read_imu

events = read_events("recording.aedat4")  # t, x, y, p
frames = read_frames("recording.aedat4")  # DAVIS APS uint16
imu = read_imu("recording.aedat4")        # t, temperature, accel, gyro, mag
```

### Read `.aedat4` directly: `pip install aedat`

[`aedat`](https://pypi.org/project/aedat/) (Neuromorphic Systems) is a small AEDAT-4 decoder. Events are a structured numpy array. Field names are `t`, `x`, `y`, `p`; `on` is an alias for `p` (boolean ON=True).

Tested on `jaerSampleData/`:

* **Opens** after File → Save As AEDAT-4 (snapshot is a *sibling* of `outInfo`, not a child). Current `jaerSampleData/` re-exports parse; old zip files with the snapshot *inside* `outInfo` still raise `RuntimeError: invalid digit found in string`.
* **Events / IMU** decode on DVS-only and APS-empty files (DVS128, DVS640, NRV, Steadicam).
* **Frames**: Color DV files work (8-bit RGB). Version 2.3.0 adds support for DAVIS APS frames (`OPENCV_16U_C1`).

```python
import aedat
import numpy as np

decoder = aedat.Decoder("recording.aedat4")
print(decoder.id_to_stream())  # stream id → events / frame / imus

chunks = []
for packet in decoder:
    if "events" in packet:
        chunks.append(packet["events"])
    elif "frame" in packet:
        pixels = packet["frame"]["pixels"]  # uint8 (H, W) or (H, W, 3) RGB
events = np.concatenate(chunks) if chunks else np.array([])
# events["t"], events["x"], events["y"], events["p"]  # p also as events["on"]
```

Fixed-count windows for a PyTorch `IterableDataset`:

```python
import aedat
import numpy as np
from torch.utils.data import IterableDataset

class Aedat4Windows(IterableDataset):
    def __init__(self, path, events_per_window=8192):
        self.path = path
        self.n = events_per_window

    def __iter__(self):
        decoder = aedat.Decoder(self.path)
        leftover = None
        for packet in decoder:
            if "events" not in packet:
                continue
            ev = packet["events"]
            if leftover is not None:
                ev = np.concatenate([leftover, ev])
                leftover = None
            i = 0
            while i + self.n <= len(ev):
                yield ev[i : i + self.n]
                i += self.n
            leftover = ev[i:] if i < len(ev) else None

# for window in Aedat4Windows("recording.aedat4"):
#     t, x, y, p = window["t"], window["x"], window["y"], window["p"]
```

Alternatives: [dv-processing](https://dv-processing.inivation.com/) `dv.io.MonoCameraRecording` (iniVation; events, frames, IMU); [Tonic](https://tonic.readthedocs.io/) `tonic.io.read_aedat4` (loads the whole event stream).

If jAER offers to create a sibling `-rerecord.aedat4` on open (dependent-block LZ4), accept it for faster playback and for Python readers that struggle with that compression.

---

## Related

| Doc | What it is |
|-----|------------|
| This file | Live Remote sinks + Python reading |
| In-app **Show Help** on each File → Remote dialog | Knobs, mmap bytes, v4l2, Foxglove topics |
| [`README-file-formats.md`](README-file-formats.md) | Play / record / Save As formats |
| [`README.md`](../README.md) | Install, cameras, sample data |
| [jAER User Guide](https://docs.google.com/document/d/1fb7VA8tdoxuYqZfrPfT46_wiT1isQZwTHgX8O22dJ0Q/edit?usp=sharing) | Desktop UI |
| [3.4.0 release notes](../release-notes/jaer-3.4.0-release-notes.md) | Screenshots of the Remote dialogs |
