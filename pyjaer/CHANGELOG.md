# Changelog

All notable changes to `pyjaer` are listed here.

From the next public jAER after 3.9.0, the PyPI version matches the jAER installer. Publish that pyjaer with every public jAER release, even when the Python client did not change.

| jAER | pyjaer |
|------|--------|
| 3.9.0 | `0.1.0` |
| 3.10.0 | `3.10.0` |
| 3.10.1 | `3.10.1` |

`0.1.0` remains the live client for the public jAER **3.9.0** installer. That jAER accepts `sharedmemory on EventWindows` and `EventCountFrames`, and it has `events()` / `frames()`. Keep `0.1.0` on PyPI.

`3.10.0` needs jAER **3.10.0**: that build adds APS shared memory, `seq` tracking, `sharedmemory aps`, `sharedmemory window`, and the `EventPackets` / `EventFrames` names. It sends those new names, which 3.9.0 rejects. `pyjaer.reader` does not start jAER, so disk reads do not need that newer installer.

## [3.10.1]

Matches jAER 3.10.1.

### Changed

- With jAER 3.10.1, reading events or frames enables shared memory for the current session. `JaerRemote.close()` restores the previous settings. The client checks for `sharedmemory status` before using session commands.
- After a timeout, the client can reconnect to a restarted local jAER viewer and resume reading events and frames.
- Waiting for a new frame now polls the shared file without repeatedly opening TCP connections.
- Closing a live example’s Matplotlib window stops the plot and restores the shared-memory settings.

## [3.10.0]

Matches jAER 3.10.0.

### Added

- `event_frame()`, `event_window()`, and `aps_frame()` wait for a new mmap slot, track `seq`, and raise `TimeoutError` when nothing newer arrives. `first="oldest"` takes the oldest slot already in the file.
- DAVIS APS grayscale frames on their own mmap and TCP port (`publishAps` / `sharedmemory aps on`). `aps_frame()` returns `pixels` (uint16), `image` (uint8), and `timestamp_us`.
- `ApsFrame` and `EventWindow` report a shared `source_id` for each recording open. Older publishers report `0`.
- `pyjaer.reader` opens an `.aedat4` file without starting jAER. It reads DV `EVTS`, `FRME`, and `IMUS` packets, expands jAER `LBEV` lossy time bins, and returns IMU samples. `read_events()`, `read_frames()`, and `read_imu()` load the whole file. `open_aedat4()` streams one packet at a time.
- Optional extra `pyjaer[reader]` for LZ4 and ZSTD compressed recordings.
- `attach()` connects to a jAER that is already running on this computer.
- Viewer helpers: `single_step()`, `set_accumulation_mode()`, `set_accumulation_duration()`, `set_accumulation_count()`, and `set_event_window()`.
- Examples: `show_event_frames.py`, `plot_event_rate.py`, `show_davis_output.py`, `play_davis_recording.py`.

### Changed

- Shared-memory mode names are `EventPackets` and `EventFrames`. The former names `EventWindows` and `EventCountFrames` are still accepted.
- `event_frame()` returns an `EventFrame` with `image`, `timestamp_start_us`, `timestamp_end_us`, and `seq`.
- Frame and APS reads no longer repeat the last slot when jAER is paused.

### Removed

- `JaerRemote.frames()`. Use `event_frame()` for the uint8 event-count image, or `aps_frame()` for the DAVIS camera picture.

## [0.1.0] - 2026-12-15

First PyPI release. Matches jAER 3.9.0.

- `launch()`, `discover()`, and UDP RemoteControl for the viewer and chip sockets.
- `events()` reads raw `(t, x, y, p)` windows from DNN shared memory.
- `frames()` reads uint8 event-count images from the same sink.
- Remote modes are `EventWindows` and `EventCountFrames`.
