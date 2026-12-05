<!--
  Draft for public jAER 3.8.3. Paste-ready once you are happy with the wording.
  The Release workflow requires this filename (jaer-3.8.3-release-notes.md)
  and VERSION.txt equal to 3.8.3.

  3.8.1 and 3.8.2 were prepared and not published. This file replaces
  jaer-3.8.2-release-notes.md. Download links point at tag 3.8.3.
  They 404 until that Release is published.
  Install steps stay the website guide.
  Image links use raw.githubusercontent.com so they render in the Release body.
  They render after these files are on master.

  Shots in this draft (release-notes/3.8.3/):
    clock-drift-measurement.png
    clock-drift-corrected.png
    ThreshholdMeasurementEdmundChart.png
    unknown-delta10-camera.png
    zadig-prompt.png
    zadig-site.png
    delta10-winusb-correct-driver.png

  clock-drift-corrected.png has faint debug text across the middle of the plot.
  Recapture if that should not ship.

  Confirmed on Linux: menu and dialog scaling, and no uncaught exception when
  moving a window while a dialog is open (the release-notes offer is modeless).
  The Davis user-friendly slider layout still wants a look on Linux.
-->

**jAER 3.8.3** follows **[3.8.0](https://github.com/SensorsINI/jaer/releases/tag/3.8.0)**. There is no public 3.8.1 or 3.8.2. NRV DELTA10 timestamps follow the computer clock, settings save and reload while the camera keeps streaming, and Windows and Linux tell you how to open a camera that has no driver or no udev rule. **File → Measure clock drift…** on a live camera fits that camera’s clock against computer time and stores the correction for the device model. A long synchronized recording, or a real-time system with several devices, then stays on one time base. The rest of the release is playback, Linux, and speed fixes.

## Download

| You have | CPU | Download |
|---|---|---|
| Windows 10 / 11 | x64 | [jAER_windows-x64_3_8_3.exe](https://github.com/SensorsINI/jaer/releases/download/3.8.3/jAER_windows-x64_3_8_3.exe) |
| macOS | Apple Silicon (M1–M4) | [jAER_macos_aarch64_3_8_3.dmg](https://github.com/SensorsINI/jaer/releases/download/3.8.3/jAER_macos_aarch64_3_8_3.dmg) |
| macOS | Intel | [jAER_macos_3_8_3.dmg](https://github.com/SensorsINI/jaer/releases/download/3.8.3/jAER_macos_3_8_3.dmg) |
| Linux | x64 | [jAER_unix_3_8_3.sh](https://github.com/SensorsINI/jaer/releases/download/3.8.3/jAER_unix_3_8_3.sh) |
| Linux | x64 `.deb` | [jAER_linux-amd64_3_8_3.deb](https://github.com/SensorsINI/jaer/releases/download/3.8.3/jAER_linux-amd64_3_8_3.deb) |
| Any OS | Sample data (~995 MB) | [jaer-sample-data.zip](https://github.com/SensorsINI/jaer/releases/download/3.8.3/jaer-sample-data.zip) ([README](https://github.com/SensorsINI/jaer/blob/master/jaerSampleData/README.md)) |

Each installer includes a bundled [Eclipse Temurin](https://adoptium.net/) JDK 25. You do not install Java yourself. GitHub lists the same files again under **Assets**. These links work after the `3.8.3` Release is published.

Install, update, and uninstall steps are in the **[Install Guide](https://jaerproject.org/install/)**.

On Windows, `winget install SensorsINI.jAER` installs jAER from the Microsoft catalog. The catalog moves to 3.8.3 after this release is published.

## New features

1. [Live clock drift](#live-clock-drift)
2. [NRV DELTA10](#nrv-delta10)

<h3 id="live-clock-drift">Live clock drift</h3>

**File → Measure clock drift…** while a camera is live opens **Measure live clock drift**. **Zero timestamps** starts a run. The dialog compares device event time with computer time from the moment each packet reaches the viewer. Close hides the window; the run continues until **Stop**, 4 hours idle, or low memory.

The drift plot is device time minus computer time since the zero, with the fixed delay removed so the line starts at 0. The first three samples after a zero are left out of the fit. Samples far from the line are left out of the fit and of R². **Wall clock (currentTimeMillis)** fits against the wall clock. Leave it off to fit against the monotonic clock.

**Store for this device model** saves the raw scale (device microseconds per computer microsecond). Later live events use computer time = device time / that scale. The factor is one value per model — DAVIS, DVXplorer, DVS128, NRV, Prophesee, Cochlea — shared by every unit of that model. Until you store, the factor is 1 and timestamps are left as the device sent them. The stored factor applies to live USB timestamps, including a recording you start afterward. Playback of a file already on disk keeps that file’s timestamps. On a multi-camera file, the same menu still cross-correlates the cameras and can write a corrected AEDAT-4 copy.

A few tens of ppm is tens of milliseconds per hour. Two cameras, or a camera and a real-time output, walk apart over a long run unless each clock is mapped onto the computer. Store once per model and the live timestamps stay together.

Checked on Windows. A DAVIS346 against the wall clock measured **+25.81 ppm** over 50 minutes (R² 0.998). After **Store**, events from that model were **−0.13 ppm**. The same check was run on Prophesee and NRV. ([358419b79](https://github.com/SensorsINI/jaer/commit/358419b79), [dd0a2c628](https://github.com/SensorsINI/jaer/commit/dd0a2c628))

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.3/clock-drift-measurement.png" alt="Measure live clock drift on a DAVIS346. After about 5 minutes the fit is +25.89 ppm, device clock fast, and the plot shows device minus computer time with the fitted line." width="90%" />

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.3/clock-drift-corrected.png" alt="Same DAVIS346 after 50 minutes. The title reads raw +25.81 ppm and events −0.13 ppm. The plot is a straight line of about +78 ms over 3100 seconds." width="90%" />

<h3 id="nrv-delta10">NRV DELTA10</h3>

DELTA10 (FX20) time now follows the computer clock. The old reconstruction treated every reference count as 1 ms. That holds at one register pair. The shipped script uses a longer count, about 1.72 ms, so displayed time ran at about 58% of a stopwatch: 10 seconds in jAER were about 17 seconds on the wall. Timestamps are scaled from the SUB and REF registers and from a measured FX20 host tick. At the shipped script, one reference count is 1.720 ms. ([e1c98278d](https://github.com/SensorsINI/jaer/commit/e1c98278d))

[`deviceSettings/NRV/Delta10.txt`](https://github.com/SensorsINI/jaer/blob/master/deviceSettings/NRV/Delta10.txt) is the FX20 first-open preset (free-run set, PLL divider block left commented). ([c9d5f08b9](https://github.com/SensorsINI/jaer/commit/c9d5f08b9))

1. Loading a settings file while an FX20 is streaming keeps the scan running. A reload that restarts the sensor clock continues output time from the last emitted timestamp, so the display does not freeze until the new clock catches up and you do not have to press **0**. A UDP `setnrvreg` or `loadnrvsettings` that writes `MODE_SELECT=1` releases that same hold. ([c0fc23109](https://github.com/SensorsINI/jaer/commit/c0fc23109), [cfa5e74ad](https://github.com/SensorsINI/jaer/commit/cfa5e74ad))
2. **File → Save** in the bias window writes the live registers, including the event threshold, to an NRV `.txt` file and leaves the camera alone. It no longer writes a preferences XML over the factory script, which had pushed the original threshold back on the next load. Loading a script whose event-threshold registers differ from the camera asks before replacing them. ([13388e014](https://github.com/SensorsINI/jaer/commit/13388e014))
3. The readout control snaps to the four rates NRV qualifies: **100, 300, 1000, and 2000 FPS**. 100 and 300 share the scan block and differ in the timestamp step. 1000 and 2000 change the scan and share the 8 µs step. ([13388e014](https://github.com/SensorsINI/jaer/commit/13388e014))
4. Importing a settings file with the camera unplugged keeps the parsed file in the Biases window. The log says what was imported and whether it reached the camera. ([c0fc23109](https://github.com/SensorsINI/jaer/commit/c0fc23109))
5. On Windows, a DELTA10 with no driver shows in Device Manager as **EZ-USB FX20** (error 28) and never appears in libusb, so the old WinUSB dialog never ran. After startup, jAER asks Windows and offers the Zadig page. Choose **WinUSB**, then unplug and replug. ([c17f3029c](https://github.com/SensorsINI/jaer/commit/c17f3029c))
6. On Linux, the iniVation udev rules cover `04b4:00f1` and leave the FX20 `04b4:00f0` inaccessible. When libusb returns access denied, jAER shows the commands that install `/etc/udev/rules.d/99-jaer-nrv.rules`. **Copy commands**, run them, then unplug and replug. ([076b65d42](https://github.com/SensorsINI/jaer/commit/076b65d42))

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.3/unknown-delta10-camera.png" alt="Device Manager with EZ-USB FX20 under Other devices and a yellow bang" width="55%" />

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.3/zadig-prompt.png" alt="jAER dialog: Windows WinUSB driver required for an NRV DELTA10 with no driver, and a button that opens the Zadig website" width="80%" />

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.3/zadig-site.png" alt="Zadig website, with the Zadig window set to install WinUSB" width="70%" />

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.3/delta10-winusb-correct-driver.png" alt="EZ-USB FX20 Driver tab after Zadig: provider libwdi, WinUSB 6.1.7600.16385, device listed under Universal Serial Bus devices" width="70%" />

**ThresholdMeasurementEdmundChart** measures ON and OFF contrast thresholds from an Edmund Optics density-step chart panned across a center ROI. Draw a box narrower than one gray patch. The overlay reports the measured threshold in e-folds and percent, next to the bias-panel estimate when the chip has one. The recording below is an NRV DELTA10. ([d8572139e](https://github.com/SensorsINI/jaer/commit/d8572139e))

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.3/ThreshholdMeasurementEdmundChart.png" alt="NRV DELTA10 playback of a density-step chart. A yellow ROI sits on a vertical edge. The overlay lists ON and OFF thresholds in e-folds and percent." width="80%" />

## Playback

1. Dragging the event-rate slider during synchronized playback resets the sync barrier and abandons the in-flight read. The view threads stay up, and the AEDAT-4 file stays open. ([d6ce128c8](https://github.com/SensorsINI/jaer/commit/d6ce128c8))
2. A second **Shift+J** within one second on a multicamera file searches past the rise just landed on, so the playhead moves to the previous rise. ([6872bb5b3](https://github.com/SensorsINI/jaer/commit/6872bb5b3))
3. While playback is running, **m** marks where the playhead was one reaction time ago in wall-clock time, including synced multicamera playback. Paused playback marks the current playhead. Right-click on the sparkline removes the tick under the pointer, including markers that share a pixel on a long recording. ([55906effc](https://github.com/SensorsINI/jaer/commit/55906effc))
4. A timestamp reset inside one AEDAT-4 packet no longer stretches that packet across two clocks. The sparkline stays on the real event times, and the playback thumb no longer races ahead and then jumps back. A new recording drops or closes that row. An existing file clamps the packet end when it is opened. ([9935683d6](https://github.com/SensorsINI/jaer/commit/9935683d6))
5. **SpatioTemporalCorrelationFilter** resets its noise maps when the timestamp wraps. After a signed 32-bit wrap, a negative age was treated as recent, so EVK4 background leaked through on a repeating interval. ([4f5c3da31](https://github.com/SensorsINI/jaer/commit/4f5c3da31))
6. **File → Preferences → High-pass event-rate sparkline** (on by default) subtracts a slow moving average, so a drifting background rate does not hide sparse bursts. **Shift+J** and **Shift+K** use that same trace. ([4f5c3da31](https://github.com/SensorsINI/jaer/commit/4f5c3da31))
7. **File → Save As** on a synchronized AEDAT-4 recording stays enabled and writes every camera. Each open viewer’s filters run on that camera’s events. A camera with no window is copied as stored. CSV, HDF5, and AEDZ still export the open camera only. ([da2ffe555](https://github.com/SensorsINI/jaer/commit/da2ffe555))
8. **File → Show file info** still has **Copy** for the whole table. Select cells and press **Ctrl+C** or **Command+C** to copy just those cells. ([1abc09123](https://github.com/SensorsINI/jaer/commit/1abc09123))
9. On a recording, **File → Measure clock drift…** can clip the fit to this viewer’s **IN** and **OUT** markers, center windows on sparkline rises (**Activity jumps only**, the same edges as **Shift+J**), and hold the lag at the reference camera’s first timestamp inside **Limit initial lag**. **Ignore long packets** leaves packets whose span is far above the median out of the fit. After the fit, a lag plot shows those windows and the line the correction uses. ([38c11a46d](https://github.com/SensorsINI/jaer/commit/38c11a46d))

## Linux and the bias panel

1. On Linux, menus and dialogs follow the desktop scale. A high-resolution screen was leaving Swing text at the 12 px Metal size, because current JDKs on X11 take the UI scale only from `GDK_SCALE`, which GNOME does not set. jAER sets the scale from the desktop before the toolkit starts. An explicit `-Dsun.java2d.uiScale` or `GDK_SCALE` is left unchanged. `-Dsun.java2d.uiScale=1` restores the old size. This was confirmed on a high-resolution Ubuntu desktop. ([1aa088346](https://github.com/SensorsINI/jaer/commit/1aa088346))
2. Moving or closing a window on Linux while one modal dialog blocked another threw an uncaught `IllegalStateException` (`Trying to unblock window blocked by another dialog`). The first-run **New jAER release** offer is modeless, so it no longer sits in front of another startup dialog as a second modal blocker. Confirmed fixed on Linux. ([1aa088346](https://github.com/SensorsINI/jaer/commit/1aa088346))
3. Davis **User-Friendly Controls** use the row width, and the slider captions sit under the track. The tab scrolls, and the window is kept on the screen so the lower controls stay reachable. ([87fc571d4](https://github.com/SensorsINI/jaer/commit/87fc571d4))
4. On Linux, an apt NVIDIA upgrade can leave the old kernel module loaded while the GL libraries on disk are already the new version. OpenGL startup then fails (`Profile GL_DEFAULT is not available`, and `nvidia-smi` reports a driver/library mismatch) until reboot. jAER shows **Reboot required**, with the loaded module version and the library version, and **OK** quits. ([85ad5dba8](https://github.com/SensorsINI/jaer/commit/85ad5dba8))

## Filters, the view, and speed

1. **HotPixelFilter** counts events on a background thread. The display shows **collecting events**, then **computing hottest pixels**, and the viewer keeps running. The default lookup is still a hash set. The 2D mask is the faster lookup once the hot list is in the tens of thousands. ([ccc1a13f6](https://github.com/SensorsINI/jaer/commit/ccc1a13f6))
2. **View → Zoom to pixels** (**Ctrl+Shift+0**) maps each chip pixel to one display pixel. The view stays centered where it is. ([281b50e49](https://github.com/SensorsINI/jaer/commit/281b50e49))
3. The **View** color-mode menu stays on the camera that is on screen. After a chip switch it had kept the previous renderer’s submenu, so a click changed a chip that was no longer shown. ([693f75d6c](https://github.com/SensorsINI/jaer/commit/693f75d6c))
4. **RectangularClusterTracker** was formatting a FINE log line for every cluster on every update and flushing the log file twice per update interval. With two cameras, playback of 2-second slices dropped from about 40 FPS to about 6 FPS. Those lines are no longer written on the update path. ([4a486a35c](https://github.com/SensorsINI/jaer/commit/4a486a35c))
5. A DVS128 defaults to a 4 KiB USB FIFO, 8 buffers, and 100k render events. A steady stream near 100k events/s was filling a 64 KiB FIFO about six times a second, so the live view updated in jerks. USB tuning says to lower the FIFO for a low-rate sensor. ([2edbbf300](https://github.com/SensorsINI/jaer/commit/2edbbf300))
