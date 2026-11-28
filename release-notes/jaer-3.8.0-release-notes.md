<!--
  Draft for public jAER 3.8.0. Paste-ready once the missing shots below are in
  and the download links resolve. The Release workflow requires this filename
  (jaer-3.8.0-release-notes.md) and VERSION.txt equal to 3.8.0.

  Download links point at tag 3.8.0. They 404 until that Release is published.
  Install steps stay the website guide.
  Image links use raw.githubusercontent.com so they render in the Release body.
  They render after these files are on master.

  Moved here from release-notes/3.7.2/:
    day-night-sparkline.png
    file-info-table.png
    filters-active.png
    filters-disable-all.png

  Clock drift shots in this draft:
    clock-drift-menu.png, clock-drift-start.png, clock-drift-conclusion.png
  FlyTracker3D shot: flytracker3d.png

  Shots still useful before tagging (drop the placeholder comments when added):
    - FlyBox2Cam tiled view: NRV on the left, EVK4 on the right, gray outline on each camera
      (flytracker3d.png includes this view above the 3D window)
    - Optional: two synchronized viewers after one jog or one IN mark
    - Optional: playhead sitting in the quiet bin just before a sparkline rise
      (day-night-sparkline.png is the slider; it does not show the jump)
    - winget: release-notes/3.7.1/wingget-install.png shows the 3.7.0 catalog
      download. A new shot belongs here after 3.8.0 is published to winget.
-->

**jAER 3.8.0** follows **[3.7.0](https://github.com/SensorsINI/jaer/releases/tag/3.7.0)**. A multi-device AEChip records and processes several sensors on one synchronized time base. Clock drift can be measured and written out as a corrected AEDAT-4 copy, and playback can jump to the next rise on the event-rate slider. A multi-week file opens in one index pass, and **File → Show file info** is a table you can copy. A fly box with an NRV and a Prophesee EVK4 plays in one viewer, with a 3D track of the fly.

## Download

| You have | CPU | Download |
|---|---|---|
| Windows 10 / 11 | x64 | [jAER_windows-x64_3_8_0.exe](https://github.com/SensorsINI/jaer/releases/download/3.8.0/jAER_windows-x64_3_8_0.exe) |
| macOS | Apple Silicon (M1–M4) | [jAER_macos_aarch64_3_8_0.dmg](https://github.com/SensorsINI/jaer/releases/download/3.8.0/jAER_macos_aarch64_3_8_0.dmg) |
| macOS | Intel | [jAER_macos_3_8_0.dmg](https://github.com/SensorsINI/jaer/releases/download/3.8.0/jAER_macos_3_8_0.dmg) |
| Linux | x64 | [jAER_unix_3_8_0.sh](https://github.com/SensorsINI/jaer/releases/download/3.8.0/jAER_unix_3_8_0.sh) |
| Linux | x64 `.deb` | [jAER_linux-amd64_3_8_0.deb](https://github.com/SensorsINI/jaer/releases/download/3.8.0/jAER_linux-amd64_3_8_0.deb) |
| Any OS | Sample data (~995 MB) | [jaer-sample-data.zip](https://github.com/SensorsINI/jaer/releases/download/3.8.0/jaer-sample-data.zip) ([README](https://github.com/SensorsINI/jaer/blob/master/jaerSampleData/README.md)) |

Each installer includes a bundled [Eclipse Temurin](https://adoptium.net/) JDK 25. You do not install Java yourself. GitHub lists the same files again under **Assets**. These links work after the `3.8.0` Release is published.

Install, update, and uninstall steps are in the **[Install Guide](https://jaerproject.org/install/)**.

On Windows, `winget install SensorsINI.jAER` installs jAER from the Microsoft catalog. The catalog moves to 3.8.0 after this release is published.

## New features

1. [Measure clock drift](#clock-drift)
2. [Generalized multi-device AEChip](#multi-device-chip)
3. [Jump to activity](#activity-jump)
4. [File info you can copy](#file-info)
5. [Enhanced Filters button](#enhanced-filters-button)
6. [Enhanced filter settings import](#enhanced-filter-settings-import)
7. [Coarse playback speed change accelerators](#coarse-playback-speed)
8. [Opening a multi-week file](#multi-week-open)
9. [Fly box, one viewer](#fly-box)
10. [3D fly track](#fly-tracker-3d)

<h3 id="clock-drift">Measure clock drift</h3>

**File → Measure clock drift...** is enabled while playing a muxed AEDAT-4 that contains at least two event cameras. Different cameras, for example, from different manufacturers, have significant clock drift relative to each other. For example, the Prophesee EVK4 runs -9ppm slow compared to the (jAER calibrated) NRV DELTA10 camera, i.e. the drift is 32.4 ms per hour of recording. Over a long recording of 20h this causes the activity to go out of sync by e.g. 600ms. jAER can now cross correlate the activity from the two cameras to attempt to meausre this drift and write a copy of the recording with the drift corrected, so that activity is synchronized much better over the entire recording.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.0/clock-drift-menu.png" alt="File menu with Measure clock drift selected. The tooltip says the command cross-correlates packet activity of each camera." width="55%" />

**Measure** cross-correlates packet activity. The camera with the most events is the reference. Bin, window, step, maximum lag, and minimum correlation are at the top of the dialog. This fly-box recording uses a 250 ms bin, a 10 minute window, a 5 minute step, and a lag search of ±120 s.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.0/clock-drift-start.png" alt="Measure clock drift dialog at the start of a run on an NRV plus EVK4 fly-box recording. The reference camera is the NRV stream." width="80%" />

The report ends with the scale in parts per million and the start offset. On this file the Prophesee camera is 9.09 ppm slow versus the NRV and starts 4.9 ms later. By the end of the recording its timestamps are 649.5 ms earlier. **Save corrected copy...** writes a new file: packet times and event, frame, IMU, and lossy-bin timestamps of the other cameras are mapped onto the reference camera. The reference camera is copied unchanged, and the original file stays as it is. **Copy** puts the report on the clipboard. After the copy is written it can be played, shown in the file browser, and opened from Recent Files.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.0/clock-drift-conclusion.png" alt="End of the clock-drift report. The Prophesee camera is 9.09 ppm slow and starts 4.9 ms after the NRV. Save corrected copy is enabled." width="80%" />

The same measurement runs from `scripts/measure-clock-drift.ps1` on Windows and `scripts/measure-clock-drift.sh` on Linux and macOS.

<h3 id="multi-device-chip">Generalized multi-device AEChip</h3>

`MultiDeviceChip` is an AEChip for recording and processing a multi-device system under a single synchronized time base. One viewer and one filter chain see every device. Each event keeps that camera’s own coordinates, and the canvas tiles the cameras for display. A recording writes one native track per vision camera, on that shared clock. A muxed AEDAT-4 file stays in this one window.

A rig is a Sensor subclass that adds one slot per device. **FlyBox2Cam**, below, is the first. Other sensors still open one viewer per camera. The [jAER 3 readme](https://github.com/SensorsINI/jaer/blob/master/docs/README-jaer3.md#multi-device-aechip) describes recording, playback, and how to declare a rig.

<h3 id="activity-jump">Jump to activity</h3>

**Playback → Jump to previous activity** (Shift+J) and **Jump to next activity** (Shift+K) seek to a rise on the event-rate slider while playback is running forward. CountDuration lands about 10 slices before that rise (a 20 ms slice lands about 200 ms before). ConstantCount and AreaEventCount land about 100 ms before. The rise has to clear **Activity jump threshold** under **File → Preferences → Playback** (default 0.20 on the 0–1 sparkline). A second Shift+J within 1 second skips the rise just landed on. Both keys stay off while playing backwards. Synchronized playback seeks every viewer to the nearest rise on any camera.

**Clear Jump Markers** (Ctrl+M) removes jump markers and leaves IN and OUT. **Clear All Markers** is Ctrl+Shift+M. Right-click **Toggle Jump Marker** uses the point under the pointer. The **m** key still uses the playhead.

Daytime on a recording longer than 12 hours stays blue and night stays red, as in 3.7.0. The thumb is translucent so a mark under it stays visible. ([096b83fc8](https://github.com/SensorsINI/jaer/commit/096b83fc8))

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.0/day-night-sparkline.png" alt="Multi-day playback. The event-rate slider is blue in local daytime and red at night. Shift+J and Shift+K jump to a rise on this slider." width="80%" />

<h3 id="file-info">File info you can copy</h3>

**File → Show file info...** opens a property table: path, format, compression, chip, stream, recording start, duration, event rate, and the event, frame, IMU, and packet counts, plus file size and payload sizes. **Copy** puts tab-separated text on the clipboard for a paper or a spreadsheet. The path cell keeps the start and the end on screen. The full path is in the tooltip and on the clipboard.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.0/file-info-table.png" alt="File info table for a two-week Prophesee AEDAT-4 recording, with Copy and Close" width="80%" />

<h3 id="enhanced-filters-button">Enhanced Filters button</h3>

The **Filters** button is green while any filter is running. The tooltip lists the active filters. Click the button, or press Ctrl-F, to show or hide the filter window. The arrow opens **Disable all**, the same temporary pause as the filter-window toolbar.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.0/filters-active.png" alt="Green Filters button. The tooltip names SpatioTemporalCorrelationFilter as the active filter." width="45%" />

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.0/filters-disable-all.png" alt="Filters arrow menu with Disable all, which temporarily pauses every filter" width="45%" />

<h3 id="enhanced-filter-settings-import">Enhanced filter settings import</h3>

**Import** on a filter reads matching property names from an XML preferences file. The file can come from another chip, or from this filter when it was enclosed in a different filter. You are asked before the filter chain is renewed. A sample for the fly trackers is `filterSettings/RCT-flies.xml`.

<h3 id="coarse-playback-speed">Coarse playback speed change accelerators</h3>

**f** and **s** still step the playback slice. **Alt+F** and **Alt+S** multiply or divide it by the coarse factor (default 100). A 1 ms slice becomes 100 ms. The factor is **File → Preferences → Playback**, and the Playback menu items read **Increase accumulation ×100** and **Decrease accumulation ×100**. Shift+F remains the DAVIS frame toggle. The keys work while the view has focus.

<h3 id="multi-week-open">Opening a multi-week file</h3>

Building the AEDAT-4 playback index is one pass. Opening a 14.8 billion event file no longer keeps three packet tables in memory at once, which exhausted a 10 GB heap at about 48 million packets. Packet slots stay 32-bit. The event cursor was already a long. If the heap still runs out, the open is logged at WARNING with its stack. ([e8e105069](https://github.com/SensorsINI/jaer/commit/e8e105069))

A tail EVTS packet whose start jumps more than one second before the previous packet end is skipped. ([879cf86fb](https://github.com/SensorsINI/jaer/commit/879cf86fb))

<h3 id="fly-box">Fly box, one viewer</h3>

**Sensor → FlyBox2Cam** (Experimental) plays a muxed AEDAT-4 of an NRV and a Prophesee EVK4 in one window and one filter chain. The cameras observe a transparent box with fruit flies in it. FlyBox2Cam targets recording flights of these flies in the box. The NRV tile is on the left and images the yz plane. The EVK4 tile is on the right and images the xy plane. Each camera keeps its own pixel coordinates. A gray outline marks each tile. The Devices defaults are NRV azimuth 90° and EVK4 elevation −90°, until a pose is saved.

Live USB stays on the NRV and Prophesee chips. Open those, record, then play the muxed file on FlyBox2Cam.

<!-- screenshot: FlyBox2Cam tiled canvas -->

<h3 id="fly-tracker-3d">3D fly track</h3>

**FlyTracker3D** is on the FlyBox2Cam chain. Each camera has its own RectangularClusterTracker. The 3D point is the closest point of the two rays, drawn in a Java2D window. The origin is the center of the box. Set **boxWidth**, **boxDepth**, and **boxHeight** in millimetres. **showBox** draws the edges.

A flight ends when either camera loses its cluster. The window keeps the last **trajectoriesToShow** flights (default 8) and gives each a new hue. Flights shorter than **minFlightDuration** (default 0.1 s) are dropped. The head of the path is white. **markFlights** places a playback marker 100 ms before a flight that lasts. **Clear Flight Markers** removes those markers and leaves manual marks and IN/OUT.

A setting changed on one enclosed tracker is copied to the other. **locationMixingFactor**, **velocityTauMs**, and **clusterSize** are the shared ones. **clusterSize** is a fraction of each sensor’s longer side.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.0/flytracker3d.png" alt="FlyBox2Cam playback above the FlyTracker3D window. Colored flights fill the box, and each path ends in a white point." width="80%" />

## Also since 3.7.0

- Playing backwards always shows the direction reminder. ([1663b7ced](https://github.com/SensorsINI/jaer/commit/1663b7ced))
- A filter takes the mouse for an ROI only when its controls are exposed. ([4510d1b3a](https://github.com/SensorsINI/jaer/commit/4510d1b3a))
- RectangularClusterTracker labels use **Display → fontSize**, in chip pixels, so the text scales with the view. ([6c3be31ca](https://github.com/SensorsINI/jaer/commit/6c3be31ca))
- Cluster speed is taken from path points sampled at the filter update interval (default 1 ms). ([a16628231](https://github.com/SensorsINI/jaer/commit/a16628231))
- WitMotion rate-gyro vectors can extend past the compass disk. The display is labeled DPS and rates print to 0.1 deg/s. ([331adfeaf](https://github.com/SensorsINI/jaer/commit/331adfeaf))
- The NRV DELTA camera packet format, from Minseok Jo, is [src/nrv/NRV_DELTA_camera_DVS_RC1_Packet_Format.pdf](https://github.com/SensorsINI/jaer/blob/master/src/nrv/NRV_DELTA_camera_DVS_RC1_Packet_Format.pdf).

## Bug fixes

1. If the disk that holds the open recording disappears, playback pauses and the exception is shown. ([2d60cc164](https://github.com/SensorsINI/jaer/commit/2d60cc164))
2. On macOS, **Use this folder** accepts the recording folder when the chooser is already inside it. ([d01755cb1](https://github.com/SensorsINI/jaer/commit/d01755cb1))
3. An NRV that is already streaming keeps streaming while an EVK4 opens. Opening the EVK4 first still holds its acquire off during the other camera’s exclusive open, so the FX20 stays on the bus. ([eab47e0b5](https://github.com/SensorsINI/jaer/commit/eab47e0b5))
4. Flight markers on a long file use the unwrapped playhead, so a mark past the first hour is kept. Marker updates and rewind no longer deadlock the interface thread. ([4554e16f1](https://github.com/SensorsINI/jaer/commit/4554e16f1))
