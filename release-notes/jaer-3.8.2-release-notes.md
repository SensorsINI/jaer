<!--
  Draft for public jAER 3.8.2. Paste-ready once you are happy with the wording.
  The Release workflow requires this filename (jaer-3.8.2-release-notes.md)
  and VERSION.txt equal to 3.8.2.

  Download links point at tag 3.8.2. They 404 until that Release is published.
  Install steps stay the website guide.
  Image links use raw.githubusercontent.com so they render in the Release body.
  They render after these files are on master.

  Shots in this draft (release-notes/3.8.2/):
    unknown-delta10-camera.png
    zadig-prompt.png
    zadig-site.png
    delta10-winusb-correct-driver.png

  Confirmed on Linux: menu and dialog scaling, and no uncaught exception when
  moving a window while a dialog is open (the release-notes offer is modeless).
  The Davis user-friendly slider layout still wants a look on Linux.
-->

**jAER 3.8.2** follows **[3.8.0](https://github.com/SensorsINI/jaer/releases/tag/3.8.0)**. This is a bug-fix and speed release. Synchronized playback survives a sparkline drag, a repeated activity jump moves on, and cluster-tracker logging no longer drags two-camera playback down to a few frames per second. An NRV DELTA10 keeps its timestamps when you reload settings, and a camera with no Windows driver gets a WinUSB prompt. On Linux, menus and dialogs follow the desktop scale, and moving a window while a dialog is open no longer throws. After an NVIDIA driver upgrade, jAER asks for a reboot and quits instead of dying in OpenGL startup.

## Download

| You have | CPU | Download |
|---|---|---|
| Windows 10 / 11 | x64 | [jAER_windows-x64_3_8_2.exe](https://github.com/SensorsINI/jaer/releases/download/3.8.2/jAER_windows-x64_3_8_2.exe) |
| macOS | Apple Silicon (M1–M4) | [jAER_macos_aarch64_3_8_2.dmg](https://github.com/SensorsINI/jaer/releases/download/3.8.2/jAER_macos_aarch64_3_8_2.dmg) |
| macOS | Intel | [jAER_macos_3_8_2.dmg](https://github.com/SensorsINI/jaer/releases/download/3.8.2/jAER_macos_3_8_2.dmg) |
| Linux | x64 | [jAER_unix_3_8_2.sh](https://github.com/SensorsINI/jaer/releases/download/3.8.2/jAER_unix_3_8_2.sh) |
| Linux | x64 `.deb` | [jAER_linux-amd64_3_8_2.deb](https://github.com/SensorsINI/jaer/releases/download/3.8.2/jAER_linux-amd64_3_8_2.deb) |
| Any OS | Sample data (~995 MB) | [jaer-sample-data.zip](https://github.com/SensorsINI/jaer/releases/download/3.8.2/jaer-sample-data.zip) ([README](https://github.com/SensorsINI/jaer/blob/master/jaerSampleData/README.md)) |

Each installer includes a bundled [Eclipse Temurin](https://adoptium.net/) JDK 25. You do not install Java yourself. GitHub lists the same files again under **Assets**. These links work after the `3.8.2` Release is published.

Install, update, and uninstall steps are in the **[Install Guide](https://jaerproject.org/install/)**.

On Windows, `winget install SensorsINI.jAER` installs jAER from the Microsoft catalog. The catalog moves to 3.8.2 after this release is published.

## Playback

1. Dragging the event-rate slider during synchronized playback resets the sync barrier and abandons the in-flight read. The view threads stay up, and the AEDAT-4 file stays open. ([d6ce128c8](https://github.com/SensorsINI/jaer/commit/d6ce128c8))
2. A second **Shift+J** within one second on a multicamera file searches past the rise just landed on, so the playhead moves to the previous rise. ([6872bb5b3](https://github.com/SensorsINI/jaer/commit/6872bb5b3))
3. While playback is running, **m** marks where the playhead was one reaction time ago in wall-clock time, including synced multicamera playback. Paused playback marks the current playhead. Right-click on the sparkline removes the tick under the pointer, including markers that share a pixel on a long recording. ([55906effc](https://github.com/SensorsINI/jaer/commit/55906effc))
4. A timestamp reset inside one AEDAT-4 packet no longer stretches that packet across two clocks. The sparkline stays on the real event times, and the playback thumb no longer races ahead and then jumps back. A new recording drops or closes that row. An existing file clamps the packet end when it is opened. ([9935683d6](https://github.com/SensorsINI/jaer/commit/9935683d6))
5. **SpatioTemporalCorrelationFilter** resets its noise maps when the timestamp wraps. After a signed 32-bit wrap, a negative age was treated as recent, so EVK4 background leaked through on a repeating interval. ([4f5c3da31](https://github.com/SensorsINI/jaer/commit/4f5c3da31))
6. **File → Preferences → High-pass event-rate sparkline** (on by default) subtracts a slow moving average, so a drifting background rate does not hide sparse bursts. **Shift+J** and **Shift+K** use that same trace. ([4f5c3da31](https://github.com/SensorsINI/jaer/commit/4f5c3da31))
7. **File → Save As** on a synchronized AEDAT-4 recording stays enabled and writes every camera. Each open viewer’s filters run on that camera’s events. A camera with no window is copied as stored. CSV, HDF5, and AEDZ still export the open camera only. ([da2ffe555](https://github.com/SensorsINI/jaer/commit/da2ffe555))
8. **File → Show file info** still has **Copy** for the whole table. Select cells and press **Ctrl+C** or **Command+C** to copy just those cells. ([1abc09123](https://github.com/SensorsINI/jaer/commit/1abc09123))
9. **File → Measure clock drift** can clip the fit to this viewer’s **IN** and **OUT** markers, center windows on sparkline rises (**Activity jumps only**, the same edges as **Shift+J**), and hold the lag at the reference camera’s first timestamp inside **Limit initial lag**. **Ignore long packets** leaves packets whose span is far above the median out of the fit. After the fit, a lag plot shows those windows and the line the correction uses. ([38c11a46d](https://github.com/SensorsINI/jaer/commit/38c11a46d))

## NRV DELTA10

1. Loading a settings file while an FX20 is streaming keeps the scan running. A reload that restarts the sensor clock continues output time from the last emitted timestamp, so the display does not freeze until the new clock catches up and you do not have to press **0**. ([c0fc23109](https://github.com/SensorsINI/jaer/commit/c0fc23109))
2. **File → Save** in the bias window writes the live registers, including the event threshold, to an NRV `.txt` file and leaves the camera alone. It no longer writes a preferences XML over the factory script, which had pushed the original threshold back on the next load. Loading a script whose event-threshold registers differ from the camera asks before replacing them. ([13388e014](https://github.com/SensorsINI/jaer/commit/13388e014))
3. The readout control snaps to the four rates NRV qualifies: **100, 300, 1000, and 2000 FPS**. 100 and 300 share the scan block and differ in the timestamp step. 1000 and 2000 change the scan and share the 8 µs step. ([13388e014](https://github.com/SensorsINI/jaer/commit/13388e014))
4. Importing a settings file with the camera unplugged keeps the parsed file in the Biases window. The log says what was imported and whether it reached the camera. ([c0fc23109](https://github.com/SensorsINI/jaer/commit/c0fc23109))
5. The shipped 2000 FPS script was adjusted to reduce flashing. [`deviceSettings/NRV/Delta10.txt`](https://github.com/SensorsINI/jaer/blob/master/deviceSettings/NRV/Delta10.txt) (formerly `Delta_10_2200FPS.txt`) is the FX20 first-open preset and streams (free-run set, PLL block left commented). ([768dc4e15](https://github.com/SensorsINI/jaer/commit/768dc4e15))
6. On Windows, a DELTA10 with no driver shows in Device Manager as **EZ-USB FX20** (error 28) and never appears in libusb, so the old WinUSB dialog never ran. After startup, jAER asks Windows and offers the Zadig page. Choose **WinUSB**, then unplug and replug. ([c17f3029c](https://github.com/SensorsINI/jaer/commit/c17f3029c))

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.2/unknown-delta10-camera.png" alt="Device Manager with EZ-USB FX20 under Other devices and a yellow bang" width="55%" />

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.2/zadig-prompt.png" alt="jAER dialog: Windows WinUSB driver required for an NRV DELTA10 with no driver, and a button that opens the Zadig website" width="80%" />

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.2/zadig-site.png" alt="Zadig website, with the Zadig window set to install WinUSB" width="70%" />

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.2/delta10-winusb-correct-driver.png" alt="EZ-USB FX20 Driver tab after Zadig: provider libwdi, WinUSB 6.1.7600.16385, device listed under Universal Serial Bus devices" width="70%" />

## Linux and the bias panel

1. On Linux, menus and dialogs follow the desktop scale. A high-resolution screen was leaving Swing text at the 12 px Metal size, because current JDKs on X11 take the UI scale only from `GDK_SCALE`, which GNOME does not set. jAER sets the scale from the desktop before the toolkit starts. An explicit `-Dsun.java2d.uiScale` or `GDK_SCALE` is left unchanged. `-Dsun.java2d.uiScale=1` restores the old size. This was confirmed on a high-resolution Ubuntu desktop. ([1aa088346](https://github.com/SensorsINI/jaer/commit/1aa088346))
2. Moving or closing a window on Linux while one modal dialog blocked another threw an uncaught `IllegalStateException` (`Trying to unblock window blocked by another dialog`). The first-run **New jAER release** offer is modeless, so it no longer sits in front of another startup dialog as a second modal blocker. Confirmed fixed on Linux. ([1aa088346](https://github.com/SensorsINI/jaer/commit/1aa088346))
3. Davis **User-Friendly Controls** use the row width, and the slider captions sit under the track. The tab scrolls, and the window is kept on the screen so the lower controls stay reachable. ([87fc571d4](https://github.com/SensorsINI/jaer/commit/87fc571d4))
4. On Linux, an apt NVIDIA upgrade can leave the old kernel module loaded while the GL libraries on disk are already the new version. OpenGL startup then fails (`Profile GL_DEFAULT is not available`, and `nvidia-smi` reports a driver/library mismatch) until reboot. jAER shows **Reboot required**, with the loaded module version and the library version, and **OK** quits. ([85ad5dba8](https://github.com/SensorsINI/jaer/commit/85ad5dba8))

## Filters and the view

1. **HotPixelFilter** counts events on a background thread. The display shows **collecting events**, then **computing hottest pixels**, and the viewer keeps running. The default lookup is still a hash set. The 2D mask is the faster lookup once the hot list is in the tens of thousands. ([ccc1a13f6](https://github.com/SensorsINI/jaer/commit/ccc1a13f6))
2. **View → Zoom to pixels** (**Ctrl+Shift+0**) maps each chip pixel to one display pixel. The view stays centered where it is. ([281b50e49](https://github.com/SensorsINI/jaer/commit/281b50e49))

## Speed

**RectangularClusterTracker** was formatting a FINE log line for every cluster on every update and flushing the log file twice per update interval. With two cameras, playback of 2-second slices dropped from about 40 FPS to about 6 FPS. Those lines are no longer written on the update path. ([4a486a35c](https://github.com/SensorsINI/jaer/commit/4a486a35c))
