<!--
  Draft for public jAER 3.8.4. Paste-ready once you are happy with the wording.
  The Release workflow requires this filename (jaer-3.8.4-release-notes.md)
  and VERSION.txt equal to 3.8.4. VERSION.txt is still 3.8.3.

  Download links point at tag 3.8.4. They 404 until that Release is published.
  Install steps stay the website guide.
  Image links use raw.githubusercontent.com so they render in the Release body
  after these files are on master.

  WebP in release-notes/3.8.4/ (PNG and MP4 sources kept beside them):
    PersistentView.webp                  from PersistentView.mp4
                                         20 s, 720 px wide, 4.1 MB
    event-cam-sw-comparision.webp        from event-cam-sw-comparision.mp4
                                         8 s, 1000 px wide, 3.0 MB
                                         (source filename spelling kept)
    clock-drift-with-temperature.webp    from clock-drift-with-temperature.png
    sensor-menu.webp                     from sensor-menu.png
    sparkline-popup-menu.webp            from sparkline-popup-menu.png

  All five are under the 10 MB GitHub image limit. To host them as
  user-attachments, replace each img line with the webp marker that
  scripts/upload-release-notes-media.ps1 reads (webp: 3.8.4/name.webp)
  and run:
    ant upload-release-notes-media -Djaer.upload.tag=3.8.4
  Leave one or the other. Both on the same image inserts a second copy.
-->

**jAER 3.8.4** follows **[3.8.3](https://github.com/SensorsINI/jaer/releases/tag/3.8.3)**. **PersistentView** keeps a stopped fly on screen. **File → Measure clock drift…** follows a camera clock through the 32-bit timestamp wrap, plots DAVIS board temperature beside the drift, and can export the run or clear a stored calibration. The **Sensor** menu shows manufacturer and model. Right-click the playback histogram to choose the raw rate or the high-pass rise. The README now has comparison tables for the cameras and for event-camera software.

## Download

| You have | CPU | Download |
|---|---|---|
| Windows 10 / 11 | x64 | [jAER_windows-x64_3_8_4.exe](https://github.com/SensorsINI/jaer/releases/download/3.8.4/jAER_windows-x64_3_8_4.exe) |
| macOS | Apple Silicon (M1–M4) | [jAER_macos_aarch64_3_8_4.dmg](https://github.com/SensorsINI/jaer/releases/download/3.8.4/jAER_macos_aarch64_3_8_4.dmg) |
| macOS | Intel | [jAER_macos_3_8_4.dmg](https://github.com/SensorsINI/jaer/releases/download/3.8.4/jAER_macos_3_8_4.dmg) |
| Linux | x64 | [jAER_unix_3_8_4.sh](https://github.com/SensorsINI/jaer/releases/download/3.8.4/jAER_unix_3_8_4.sh) |
| Linux | x64 `.deb` | [jAER_linux-amd64_3_8_4.deb](https://github.com/SensorsINI/jaer/releases/download/3.8.4/jAER_linux-amd64_3_8_4.deb) |
| Any OS | Sample data (~995 MB) | [jaer-sample-data.zip](https://github.com/SensorsINI/jaer/releases/download/3.8.4/jaer-sample-data.zip) ([README](https://github.com/SensorsINI/jaer/blob/master/jaerSampleData/README.md)) |

Each installer includes a bundled [Eclipse Temurin](https://adoptium.net/) JDK 25. You do not install Java yourself. GitHub lists the same files again under **Assets**. These links work after the `3.8.4` Release is published.

Install, update, and uninstall steps are in the **[Install Guide](https://jaerproject.org/install/)**.

On Windows, `winget install SensorsINI.jAER` installs jAER from the Microsoft catalog. The catalog moves to 3.8.4 after this release is published.

## New features

1. [PersistentView](#persistent-view)
2. [Live clock drift](#live-clock-drift)
3. [Sensor menu](#sensor-menu)

<h3 id="persistent-view">PersistentView</h3>

**PersistentView** is an experimental filter for a fly that stops. An event camera goes blank where nothing is changing, so a fly seen from above disappears when it stops walking or hovering. The filter encloses a **RectangularClusterTracker** that follows moving flies and, by default, draws no boxes of its own. When a cluster that had been tracking is dropped, and its last events are still inside the image, those pixels stay on screen in the same polarity colors as **View → Rendering**. Gray level is white for ON and black for OFF. Red/green is green and red. Red/blue is light blue and red.

**showOutline** draws a yellow circle around the stored pixels. The radius reaches the farthest stored pixel from their center, plus a small margin, so a tight pose is a small circle and a trail still inside **captureWindowMs** is a larger one. The hold clears when a tracked fly overlaps that spot. **persistenceTauMs** of 0 holds until then. A positive value is a fade time constant in milliseconds for that spot only. Flies that leave through the image border are not held. Later filters and a recording see the original events. The held pose is graphics only. ([533f6353b](https://github.com/SensorsINI/jaer/commit/533f6353b))

1. Enable **PersistentView** and leave the enclosed tracker enabled.
2. Set the tracker’s **clusterSize** to about the size of one fly. Lengthen **clusterMassDecayTauUs** if a hold appears while a fly is still moving.
3. **captureWindowMs** is how much of the recent trail to keep. The filter still keeps at least **minPixels** of the newest pixels when the fly was moving slowly.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.4/PersistentView.webp" alt="Walking flies in jAER. PersistentView keeps a fly that stops as the last ON and OFF pixels." width="80%" />

<h3 id="live-clock-drift">Live clock drift</h3>

**File → Measure clock drift…** on a live camera still fits device time against computer time. A signed 32-bit timestamp overflows after about 36 minutes, and the new samples are negative. The fit used to keep the largest positive timestamp, so a long DAVIS run stepped at that overflow. Samples now follow the counter through the wrap. NRV time is already a full-width count and is left as the camera sent it. ([3f8aa554d](https://github.com/SensorsINI/jaer/commit/3f8aa554d))

On a DAVIS, the measurement turns the IMU on so the plot can record board temperature. The IMU overlay stays off. The drift plot adds that temperature on its own axis, in green. Sensors without an IMU have no temperature trace.

**Export CSV…** writes every stored sample. Comment lines start with `#`. The suggested file name starts with the device model and the date and time. Columns are time, device time, computer time, raw drift, residual drift, and board temperature when the sensor has one.

**Erase calibration** removes the stored scale for this device model and returns it to the factory value of 1. It asks first. The current run and the plot stay. The next packets are uncorrected. You do not restart jAER or the camera. Events already on screen or already recorded keep the timestamps they have.

The figure is a DAVIS346 run of about 15 minutes, shorter than the wrap. The fit is +2.30 ppm (device faster). The residual after the stored scale is −0.04 ppm. The green trace is board temperature.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.4/clock-drift-with-temperature.webp" alt="Measure live clock drift on a DAVIS346. Residual drift is cyan and board temperature is green over about 15 minutes. The title reads +2.30 ppm, residual -0.04 ppm." width="90%" />

<h3 id="sensor-menu">Sensor menu</h3>

Product cameras and cochleas in the **Sensor** menu are labeled **manufacturer:model**. A DAVIS346 blue is **SensorsINI:DAVIS346 blue**. An NRV camera is **NRV:DELTA01/DELTA10**. A Prophesee or SilkyEvCam HD camera is **Prophesee/SilkyCam:EVK4 HD** (one chip for EVK4 HD, SilkyEvCam HD, and SilkyEvCam HD Lite). Composite viewers and playback-only chips keep the class name (**FlyEye**, **OpenCvFrameCamera**, **FlyBox2Cam**). The tooltip still carries the description, and for a product label it adds the Java class. ([e4c1c8221](https://github.com/SensorsINI/jaer/commit/e4c1c8221))

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.4/sensor-menu.webp" alt="Sensor menu with manufacturer and model labels. NRV:DELTA01/DELTA10 is selected. The tooltip names the class nrv.chip.NRVS5KRC1S." width="45%" />

## Playback

Right-click the playback histogram. **Activity** is the log event rate, including a slow baseline. **Activity increase** high-passes that trace so rises stand out, and **Shift+J** and **Shift+K** follow the trace you picked. The two radios are the same setting as **File → Preferences → High-pass event-rate sparkline**. The choice stays when the player is replaced. ([be3c58ab8](https://github.com/SensorsINI/jaer/commit/be3c58ab8))

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.4/sparkline-popup-menu.webp" alt="Playback marker menu with Activity increase selected. The tooltip says Shift+J and Shift+K use that high-pass trace." width="50%" />

## Cameras and software

Pixel pitch is set for three cameras that had been left at 10 µm. **SciDVS** is 30 µm, **Prophesee EVK4** is 5 µm, and **NRV DELTA01 / DELTA10** are 9 µm. Steadicam, optical flow, and calibration read that pitch. ([467eb2cd0](https://github.com/SensorsINI/jaer/commit/467eb2cd0))

The camera list in the README is now a table: array size, pixel pitch, active area, outputs, USB interface, chip class, and status. Live cameras, the experimental CDAVIS and SciDVS, playback-only viewers, and the silicon cochleas are in **[event-camera-comparison-table.md](https://github.com/SensorsINI/jaer/blob/master/docs/event-camera-comparison-table.md)**. ([467eb2cd0](https://github.com/SensorsINI/jaer/commit/467eb2cd0))

The software comparison covers jAER, OpenEB, DV, Metavision, NRV, neuromorphic-drivers, faery, eventcv, and pyaer. Cells are yes, no, or a short note, with footnotes for the definitions. The full table, sources, and the projects left off the README excerpt are in **[event-sensor-software-comparison-table.md](https://github.com/SensorsINI/jaer/blob/master/docs/event-sensor-software-comparison-table.md)**. ([467eb2cd0](https://github.com/SensorsINI/jaer/commit/467eb2cd0), [ac60cef4f](https://github.com/SensorsINI/jaer/commit/ac60cef4f))

The clip scrolls the README tables (software, capabilities, and I/O) for the first six packages.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.8.4/event-cam-sw-comparision.webp" alt="README event-camera software comparison, scrolling the software, capabilities, and I/O tables." width="80%" />

## Fixes

1. Starting a recording zeros device timestamps. On a live camera that reuses one event packet, that zero could shrink the packet while it was being written and stop the viewer. The pre-zero tail of that packet is left out of the file. The log says `AEDAT-4 skipped a polarity packet rewound during write`, and recording continues. This showed up on a live NRV DELTA while the recording dialog was accepted. Prophesee, DVS128, and DVXplorer share that rewind path. ([8385dccac](https://github.com/SensorsINI/jaer/commit/8385dccac))
2. The **Filters** button waits one second before its tooltip. The tip lists the active filters and was opening over the button, and over Disable all, while the pointer was only passing by. Opening the filter window shortens the shared tooltip delay. This button keeps its own timer. A click hides the tip until the pointer leaves. ([168b1b633](https://github.com/SensorsINI/jaer/commit/168b1b633))
