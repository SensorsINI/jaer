<!--
  Draft for public jAER 3.9.0. Paste-ready once you are happy with the wording.
  The Release workflow requires this filename (jaer-3.9.0-release-notes.md)
  and VERSION.txt equal to 3.9.0.

  3.8.4 was drafted and not published. This file replaces
  jaer-3.8.4-release-notes.md. Download links point at tag 3.9.0.
  They 404 until that Release is published.
  Install steps stay the website guide.
  Image links use raw.githubusercontent.com so they render in the Release body
  after these files are on master.

  WebP in release-notes/3.9.0/ (PNG and MP4 sources kept beside them):
    PersistentView.webp                  from PersistentView.mp4
                                         20 s, 720 px wide, 4.1 MB
    event-cam-sw-comparision.webp        from event-cam-sw-comparision.mp4
                                         8 s, 1000 px wide, 3.0 MB
                                         (source filename spelling kept)
    silkycam-imx636.webp                 from silkycam-imx636.mp4
                                         5 s, 864 px wide, 1.2 MB, 15 fps
    clock-drift-with-temperature.webp    from clock-drift-with-temperature.png
    sensor-menu.webp                     from sensor-menu.png
    sparkline-popup-menu.webp            from sparkline-popup-menu.png
    silkycam-prophesee-sensors-menu-item.webp
                                         from silkycam-prophesee-sensors-menu-item.png
                                         832×425, 33 KB

  All are under the 10 MB GitHub image limit. To host them as
  user-attachments, replace each img line with the webp marker that
  scripts/upload-release-notes-media.sh reads (webp: 3.9.0/name.webp)
  and run:
    bash scripts/upload-release-notes-media.sh --tag 3.9.0
  Leave one or the other. Both on the same image inserts a second copy.
-->

**jAER 3.9.0** follows **[3.8.3](https://github.com/SensorsINI/jaer/releases/tag/3.8.3)**. There is no public 3.8.4. **[pyjaer](https://github.com/SensorsINI/jaer/blob/master/pyjaer/README.md)** ([PyPI](https://pypi.org/project/pyjaer/)) launches jAER from Python, sends its remote-control commands, and reads the events jAER publishes as NumPy arrays or constant-time or activity-driven frames. **File → Measure clock drift…** can measure and correct device clock drift to allow long term synchronized recordings. The **Sensor** menu shows manufacturer and model rather than cryptic internal class. Century Arks SilkyEvCam HD and HD Lite open as **Prophesee/SilkyCam:EVK4 HD**. **NAS128Stereo** captures a stereo cochlea from an OKAERTool. The experimental **SciDVSFX10** camera is supported in master. **Right-click the playback histogram** to choose the raw rate or the high-pass rise. The README now has comparison tables for the **[cameras](https://github.com/SensorsINI/jaer/blob/master/docs/event-camera-comparison-table.md)** and for **[event-camera software](https://github.com/SensorsINI/jaer/blob/master/docs/event-sensor-software-comparison-table.md)**. On Linux the recording overlay is readable, and stopping a recording leaves the other live cameras running. Tobi's experimental **PersistentView** keeps walking and then stopped fruit fly on screen.

## Download

| You have | CPU | Download |
|---|---|---|
| Windows 10 / 11 | x64 | [jAER_windows-x64_3_9_0.exe](https://github.com/SensorsINI/jaer/releases/download/3.9.0/jAER_windows-x64_3_9_0.exe) |
| macOS | Apple Silicon (M1–M4) | [jAER_macos_aarch64_3_9_0.dmg](https://github.com/SensorsINI/jaer/releases/download/3.9.0/jAER_macos_aarch64_3_9_0.dmg) |
| macOS | Intel | [jAER_macos_3_9_0.dmg](https://github.com/SensorsINI/jaer/releases/download/3.9.0/jAER_macos_3_9_0.dmg) |
| Linux | x64 | [jAER_unix_3_9_0.sh](https://github.com/SensorsINI/jaer/releases/download/3.9.0/jAER_unix_3_9_0.sh) |
| Linux | x64 `.deb` | [jAER_linux-amd64_3_9_0.deb](https://github.com/SensorsINI/jaer/releases/download/3.9.0/jAER_linux-amd64_3_9_0.deb) |
| Any OS | Sample data (~995 MB) | [jaer-sample-data.zip](https://github.com/SensorsINI/jaer/releases/download/3.9.0/jaer-sample-data.zip) ([README](https://github.com/SensorsINI/jaer/blob/master/jaerSampleData/README.md)) |

Each installer includes a bundled [Eclipse Temurin](https://adoptium.net/) JDK 25. You do not install Java yourself. GitHub lists the same files again under **Assets**. These links work after the `3.9.0` Release is published.

Install, update, and uninstall steps are in the **[Install Guide](https://jaerproject.org/install/)**.

On Windows, `winget install SensorsINI.jAER` installs jAER from the Microsoft catalog. The catalog moves to 3.9.0 after this release is published.

## New features

1. [pyjaer](#pyjaer)
2. [Live clock drift](#live-clock-drift)
3. [Sensor menu](#sensor-menu)
4. [SilkyEvCam HD](#silkyevcam)
5. [OKAERTool and NAS128Stereo](#okaertool)
6. [PersistentView](#persistent-view)
7. [Cameras and event-camera software](#cameras-and-software)

<h3 id="pyjaer">pyjaer</h3>

**[pyjaer](https://github.com/SensorsINI/jaer/blob/master/pyjaer/README.md)** 0.1.0 launches jAER, sends its UDP remote-control commands, and reads the events jAER publishes through **File → Remote → DNN shared memory**. jAER stays the desktop app. The package does not import PyTorch. The only dependency is NumPy. Python 3.11 or newer. Install from **[PyPI](https://pypi.org/project/pyjaer/)**:

```shell
uv pip install pyjaer
```

A checkout of this repository can use `uv pip install -e pyjaer` instead.

```python
import pyjaer

jaer = pyjaer.launch()     # starts the installed jAER if it is not already running
events = jaer.events()     # NumPy array, fields t, x, y, p
frame = jaer.frames()      # uint8 event-count image
jaer.quit()
```

`launch` finds the installed launcher (`jaer.exe`, `jaer`, or `jaer.app`) and passes `-Djaer.remoteControl=true`, so that process opens the control sockets without changing the saved preference. It stops if the launcher or jar is missing, if the version is older than 3.8.3, or if that jar has no remote-control discovery. If a jAER on this machine is already answering discovery, `launch` uses that process and does not start a second one.

`events()` and `frames()` each return the next window. The first call turns that output mode on. A live camera has to be open, or a recording has to be playing. Viewer commands cover recording, playback, open file, pause, and quit. Chip commands are the bias names that camera registered. Remote control listens on every interface and has no password. The shared-memory TCP server stays on `127.0.0.1`. ([e1052e12e](https://github.com/SensorsINI/jaer/commit/e1052e12e))

The figure is the raw-events example on a live NRV DELTA10. Each point is the event rate of one window.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/pyjaer/images/event-rate-example.png" alt="jAER showing a live NRV DELTA10 beside a matplotlib plot of events per second from pyjaer.events()." width="90%" />

The full guide, including the virtual-environment steps and the command list, is in **[pyjaer/README.md](https://github.com/SensorsINI/jaer/blob/master/pyjaer/README.md)**.

<h3 id="live-clock-drift">Live clock drift</h3>

**File → Measure clock drift…** on a live camera still fits device time against computer time and allows storing a clock drift calibration value. **This feature targets users who make long recordings from multiple devices and want to keep the recordings as synchronized as possible over the entire recording.**

A signed 32-bit timestamp overflows after about 36 minutes, and the new samples are negative. The fit used to keep the largest positive timestamp, so a long DAVIS run stepped at that overflow. Samples now follow the counter through the wrap. NRV time is already a full-width count and is left as the camera sent it. ([3f8aa554d](https://github.com/SensorsINI/jaer/commit/3f8aa554d))

On a DAVIS, the measurement turns the IMU on so the plot can record board temperature. The IMU overlay stays off. The drift plot adds that temperature on its own axis, in green. Sensors without an IMU have no temperature trace.

**Export CSV…** writes every stored sample. Comment lines start with `#`. The suggested file name starts with the device model and the date and time. Columns are time, device time, computer time, raw drift, residual drift, and board temperature when the sensor has one.

**Erase calibration** removes the stored scale for this device model and returns it to the factory value of 1. It asks first. The current run and the plot stay. The next packets are uncorrected. You do not restart jAER or the camera. Events already on screen or already recorded keep the timestamps they have.

The figure is a DAVIS346 run of about 15 minutes, shorter than the wrap. The fit is +2.30 ppm (device faster). The residual after the stored scale is −0.04 ppm. The green trace is board temperature.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.9.0/clock-drift-with-temperature.webp" alt="Measure live clock drift on a DAVIS346. Residual drift is cyan and board temperature is green over about 15 minutes. The title reads +2.30 ppm, residual -0.04 ppm." width="90%" />

<h3 id="sensor-menu">Sensor menu</h3>

To make it easier for users to identify the particular sensor in the Sensors menu, product cameras and cochleas in the **Sensor** menu are now labeled **manufacturer:model**, rather than the former possibly cryptic software AEChip class. For example, a DAVIS346 blue is **SensorsINI:DAVIS346 blue**. An NRV camera is **NRV:DELTA01/DELTA10**. A Prophesee or SilkyEvCam HD camera is **Prophesee/SilkyCam:EVK4 HD** (one chip for EVK4 HD, SilkyEvCam HD, and SilkyEvCam HD Lite). Composite viewers and playback-only chips keep the class name (**FlyEye**, **OpenCvFrameCamera**, **FlyBox2Cam**). The tooltip still carries the description, and for a product label it adds the Java class. ([e4c1c8221](https://github.com/SensorsINI/jaer/commit/e4c1c8221))

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.9.0/sensor-menu.webp" alt="Sensor menu with manufacturer and model labels. NRV:DELTA01/DELTA10 is selected. The tooltip names the class nrv.chip.NRVS5KRC1S." width="45%" />

<h3 id="silkyevcam">SilkyEvCam HD</h3>

Thanks to (cryptically-named) contributor xaz3da, Century Arks **SilkyEvCam HD** (`31f7:0003`, Sony IMX636) and **SilkyEvCam HD Lite** (`31f7:0004`, Sony IMX646) use the same Treuzell board protocol and EVT3 stream as Prophesee EVK4 HD (`04b4:00f5`, Sony IMX636). nakago-centuryarks notes that HD Lite shares the HD resolution, register map, and core specs. It differs in device latency and in the allowable bias ranges. A bias value outside the IMX646 range does not cause a problem; it has little or no effect, so jAER reuses the IMX636 bias settings. There is no second chip class. **Sensor** lists **Prophesee/SilkyCam:EVK4 HD** once, and the tooltip names all three cameras and the two sensors. The Linux udev rule and the Windows WinUSB hint cover the new IDs. **SilkyEvCam VGA** (`31f7:0002`) is a Gen3.1 VGA sensor and is not opened. ([6a07e53df](https://github.com/SensorsINI/jaer/commit/6a07e53df), [d5fa41539](https://github.com/SensorsINI/jaer/commit/d5fa41539))

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.9.0/silkycam-prophesee-sensors-menu-item.webp" alt="Sensor menu with Prophesee/SilkyCam:EVK4 HD selected. The tooltip says one IMX636 chip covers Prophesee EVK4 HD, SilkyEvCam HD, and SilkyEvCam HD Lite." width="70%" />

A SilkyEvCam running live in jAER. Gray level is white for ON and black for OFF. The hand is the SilkyEvCam logo.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.9.0/silkycam-imx636.webp" alt="SilkyEvCam live in jAER. A hand carrying the SilkyEvCam logo moves in front of the camera. ON events are white and OFF events are black." width="80%" />

<h3 id="okaertool">OKAERTool and NAS128Stereo</h3>

From the Seville guys: **NAS128Stereo** is a stereo silicon cochlea, 64 channels per ear. Each event is an ear, a channel, and a spike polarity. The view menu adds **CochleaGramNAS**, **SonoGram**, and **PhaseLock**. Capture is from an Opal Kelly **OKAERTool** on an XEM6310 or XEM7310. Windows needs `okFrontPanel.dll` and `okjFrontPanel.dll` beside the other jars. Linux needs `libokjFrontPanel.so`. If that library does not load, the Interface menu does not list the board.

Open asks for a `.bit` file that matches the board. That FPGA file is not shipped with jAER. **HW Configuration** starts in **IDLE** with no inputs selected. Check port **A**, **B**, and/or **C**, choose **MONITOR** or **PASS**, and press **Apply**. **MONITOR** needs at least one port. One port strips the port bits from the address. Several ports keep the top two bits so the display can tell the ports apart (0 is A, 1 is B, 2 is C). **Load Cascade NAS configuration…** sends a Cascade NAS JSON file to the chosen CONF port and leaves the tool in **IDLE**. A USB block-size change during **MONITOR** waits for the next **MONITOR** start. ([98ab07bdb](https://github.com/SensorsINI/jaer/commit/98ab07bdb))

The FPGA timestamp is a free-running 100.8 MHz counter. A full-scale word pair marks the wrap, and the microsecond timestamp wraps instead of sticking at the top of the range. The NAS address decode is ear, channel, and polarity. ([fc3aa41f3](https://github.com/SensorsINI/jaer/commit/fc3aa41f3))

<h3 id="persistent-view">PersistentView</h3>

Tobi's **PersistentView** is an experimental filter for walking fruit flies. They stop walking and disappear. An event camera goes blank where nothing is changing, so a fly seen from above disappears when it stops moving. The filter encloses a **RectangularClusterTracker** that follows moving flies and, by default, draws no boxes of its own. When a cluster that had been tracking is dropped, and its last events are still inside the image, those pixels stay on screen in the same polarity colors as **View → Rendering**. Gray level is white for ON and black for OFF. Red/green is green and red. Red/blue is light blue and red.

**showOutline** draws a yellow circle around the stored pixels. The radius reaches the farthest stored pixel from their center, plus a small margin, so a tight pose is a small circle and a trail still inside **captureWindowMs** is a larger one. The hold clears when a tracked fly overlaps that spot. **persistenceTauMs** of 0 holds until then. A positive value is a fade time constant in milliseconds for that spot only. Flies that leave through the image border are not held. Later filters and a recording see the original events. The held pose is graphics only. ([533f6353b](https://github.com/SensorsINI/jaer/commit/533f6353b))

1. Enable **PersistentView** and leave the enclosed tracker enabled.
2. Set the tracker’s **clusterSize** to about the size of one fly. Lengthen **clusterMassDecayTauUs** if a hold appears while a fly is still moving.
3. **captureWindowMs** is how much of the recent trail to keep. The filter still keeps at least **minPixels** of the newest pixels when the fly was moving slowly.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.9.0/PersistentView.webp" alt="Walking flies in jAER. PersistentView keeps a fly that stops as the last ON and OFF pixels." width="80%" />

## Playback

Now you can right-click the playback histogram to select what the histogram shows -- activity, or activity change. **Activity** is the log event rate, including a slow baseline. **Activity increase** high-passes that trace so rises stand out, and **Shift+J** and **Shift+K** follow the trace you picked. The two radios are the same setting as **File → Preferences → High-pass event-rate sparkline**. The choice stays when the player is replaced. ([be3c58ab8](https://github.com/SensorsINI/jaer/commit/be3c58ab8))

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.9.0/sparkline-popup-menu.webp" alt="Playback marker menu with Activity increase selected. The tooltip says Shift+J and Shift+K use that high-pass trace." width="50%" />

## Cameras and software

Pixel pitch is set for three cameras that had been left at 10 µm. **SciDVS** is 30 µm, **Prophesee EVK4** is 5 µm, and **NRV DELTA01 / DELTA10** are 9 µm. Steadicam, optical flow, and calibration read that pitch. ([467eb2cd0](https://github.com/SensorsINI/jaer/commit/467eb2cd0))

The camera list in the README is now a table: array size, pixel pitch, active area, outputs, USB interface, chip class, and status. Live cameras, the experimental CDAVIS and SciDVS, playback-only viewers, and the silicon cochleas are in the **[cameras](https://github.com/SensorsINI/jaer/blob/master/docs/event-camera-comparison-table.md)** table. ([467eb2cd0](https://github.com/SensorsINI/jaer/commit/467eb2cd0))

The software comparison covers jAER, OpenEB, DV, Metavision, NRV, neuromorphic-drivers, faery, eventcv, and pyaer. Cells are yes, no, or a short note, with footnotes for the definitions. The full table, sources, and the projects left off the README excerpt are in **[event-camera software](https://github.com/SensorsINI/jaer/blob/master/docs/event-sensor-software-comparison-table.md)**. The devices row names Century Arks SilkyEvCam HD and HD Lite. The multi-device row is **Multi-device synchronized recording and playback**. jAER’s serving modes include unicast UDP datagrams of the event stream. UDP RemoteControl, which sends viewer commands, stays on the Python row. ([467eb2cd0](https://github.com/SensorsINI/jaer/commit/467eb2cd0), [ac60cef4f](https://github.com/SensorsINI/jaer/commit/ac60cef4f), [d5fa41539](https://github.com/SensorsINI/jaer/commit/d5fa41539), [ba39e8b43](https://github.com/SensorsINI/jaer/commit/ba39e8b43), [58310c82f](https://github.com/SensorsINI/jaer/commit/58310c82f), [d7f152ded](https://github.com/SensorsINI/jaer/commit/d7f152ded))

The clip scrolls the README tables (software, capabilities, and I/O) for the first six packages.

<img src="https://raw.githubusercontent.com/SensorsINI/jaer/master/release-notes/3.9.0/event-cam-sw-comparision.webp" alt="README event-camera software comparison, scrolling the software, capabilities, and I/O tables." width="80%" />

## Fixes

1. Starting a recording zeros device timestamps. On a live camera that reuses one event packet, that zero could shrink the packet while it was being written and stop the viewer. The pre-zero tail of that packet is left out of the file. The log says `AEDAT-4 skipped a polarity packet rewound during write`, and recording continues. This showed up on a live NRV DELTA while the recording dialog was accepted. Prophesee, DVS128, and DVXplorer share that rewind path. ([8385dccac](https://github.com/SensorsINI/jaer/commit/8385dccac))
2. The **Filters** button waits one second before its tooltip. The tip lists the active filters and was opening over the button, and over Disable all, while the pointer was only passing by. Opening the filter window shortens the shared tooltip delay. This button keeps its own timer. A click hides the tip until the pointer leaves. ([168b1b633](https://github.com/SensorsINI/jaer/commit/168b1b633))
3. On Linux X11 the **Recording** title and the lines under it were a few pixels tall. JOGL sizes the font by the display surface scale, which is 1 on X11 and about 1.5–2 on macOS and Windows. The title is now at least 20 screen pixels and the detail lines at least 16. A line that would not fit the view can still shrink. A window that was already that tall, including HiDPI macOS and Windows, is unchanged. ([04f89d13a](https://github.com/SensorsINI/jaer/commit/04f89d13a))
4. Stopping a recording no longer pauses the live cameras. A backward timestamp of less than one second stays in the open AEDAT-4 row. DAVIS packets step backward by a few milliseconds, and the old 1 ms test treated each step as a clock reset, dropped the open row, and logged a warning. A jump larger than one second still splits the row, so a real zero of the clock does not smear the playback thumb. Opening another camera no longer stops an NRV camera that is already streaming. On Linux, opening a camera does not pause the other live readers. On Windows, a non-NRV camera is still paused while another non-NRV camera is opened. ([7fd2c46f9](https://github.com/SensorsINI/jaer/commit/7fd2c46f9))
