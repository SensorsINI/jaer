# Event camera software comparison

Same tables as the [jAER README](../README.md#event-camera-software-comparison), with sources and projects left off. **Last reviewed: 2026-12-08.** Cells are from public docs and release notes. ✅ is yes, ❌ is no. A footnote marker jumps to that definition below the tables.

**Corrections** welcome via pull requests or brief email to tobi@ini.uzh.ch with subject line "Event cam software comparison correction".

## Software

| Package | [jAER](https://jaerproject.org) | [OpenEB](https://github.com/prophesee-ai/openeb) | [DV](https://docs.inivation.com/software/dv/) | [Metavision SDK](https://docs.prophesee.ai/stable/) | [NRV](https://nrv.kr/) | [neuromorphic-drivers](https://github.com/neuromorphicsystems/neuromorphic-drivers) |
| --- | --- | --- | --- | --- | --- | --- |
| From | [Sensors Group, UZH-ETH](https://sensors.ini.ch) | [Prophesee](https://www.prophesee.ai/) | [iniVation](https://inivation.com/) | [Prophesee](https://www.prophesee.ai/) | [Neuro Reality Vision](https://nrv.kr/) | [International Centre for Neuromorphic Systems](https://github.com/neuromorphicsystems) |
| Year started | 2007 | 2021 | 2019 | by 2020 | 2026 | 2023 |
| Last release | Nov 2026 (3.8.0) | Jan 2026 (5.2.0) | Nov 2026 (1.8.0) | Apr 2026 (5.3.1) | Nov 2026 (1.5.1) | Nov 2026 (0.19.0) |
| Language<sup><a href="#9-language">[9]</a></sup> | Java | C++ | Java GUI, C++ runtime | C++, Python | C++ | Python, Rust |
| FOSS<sup><a href="#1-foss">[1]</a></sup> | ✅ | ✅ | Partial | ❌ | — | ✅ |
| License | [LGPL-2.1](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html) | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) runtime; GUI redistributable | Proprietary | — | [MIT](https://opensource.org/license/mit) |
| Vendor unlocked<sup><a href="#2-vendor-unlocked">[2]</a></sup> | ✅ | ❌ | ❌ | ❌ | ❌ | ✅ |

## Platforms

| Feature | jAER | OpenEB | DV | Metavision | NRV | neuromorphic-drivers |
| --- | --- | --- | --- | --- | --- | --- |
| Windows | ✅ | Compile (Windows 11) | ✅ | ✅ (Windows 11) | ✅ | ✅ |
| Linux | ✅ | Compile | ✅ | ✅ (Ubuntu 22.04 / 24.04) | ✅ (Ubuntu) | ✅ |
| macOS | ✅ (Intel and Apple Silicon) | ❌ | ✅ (Apple Silicon GUI) | ❌ | ❌ | ✅ |
| Signed installers | Windows, macOS | ❌ | — | apt GPG; Windows — | — | ❌ |
| winget | `SensorsINI.jAER` | ❌ | ❌ | ❌ | ❌ | ❌ |
| Homebrew | `jaer` | ❌ | `dv-runtime` | ❌ | ❌ | ❌ |
| apt/deb<sup><a href="#11-apt-deb">[11]</a></sup> | `.deb` | 🟡 `metavision-openeb` | 🟡 `dv-gui` | 🟡 `metavision-sdk` | 🟡 `delta-sdk` | ❌ |
| pip/uv | ❌ | ❌ | `dv-processing` | ❌ | ❌ | `neuromorphic-drivers` |
| Embedded ARM<sup><a href="#3-embedded-arm">[3]</a></sup> | ❌ | Compile | ✅ (headless) | Compile | ✅ (arm64, with viewer) | ✅ (ARM64) |
| Self-update | ✅ | ❌ | ❌ | ❌ | ❌ | ❌ |

## I/O

| Feature | jAER | OpenEB | DV | Metavision | NRV | neuromorphic-drivers |
| --- | --- | --- | --- | --- | --- | --- |
| Capture | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ (library) |
| Multi-device<sup><a href="#4-multi-device">[4]</a></sup> | ✅ | ✅ (samples) | ✅ | ✅ (sample, not Studio) | ✅ (up to 2) | ❌ |
| OpenCV live-cams<sup><a href="#5-opencv-live-cams">[5]</a></sup> | ✅ | ❌ | ❌ | ❌ | ❌ | ❌ |
| Recording formats<sup><a href="#7-recording-formats">[7]</a></sup> | AEDAT-4, AEDAT-2, AEDZ | RAW | AEDAT-4 | RAW | .dvs, BMP, AVI | None |
| Export types | AEDAT-4, AEDZ, CSV, DSEC HDF5, MP4 | HDF5, DAT, CSV | AEDAT-4, CSV | HDF5, AVI, DAT, CSV | HDF5, BMP, AVI | None |
| Playback formats | AEDAT-4/3/2/1, AEDZ, RAW EVT3, DAT, DSEC HDF5, ROS1 bag, CSV | RAW, DAT, HDF5 | AEDAT-4 | RAW, HDF5, DAT | .dvs, .cisraw | None |
| Serving modes<sup><a href="#8-serving-modes">[8]</a></sup> | Shared memory, HTTP MJPEG, v4l2, ROS2 | ❌ | TCP and local-socket AEDAT-4 | ❌ | ROS1 (Ubuntu 20.04) | ❌ |
| Python (DNN / SNN)<sup><a href="#10-python">[10]</a></sup> | RemoteControl UDP; shared memory to an external process; AEDAT-4, HDF5, CSV offline | Python bindings; Core ML preprocess, no training loops | `dv-processing` bindings; no trainer | PyTorch training (detection, flow, classification) | No Python API; CSV, HDF5 export | In-process NumPy; no trainer (tonic is separate) |

Recording formats is what a live capture writes, native format first. Export types is the next row: the other files that package writes. Playback formats is what it opens. Those cells are what that package opens or writes, not every format a separate repo can convert.

## Capabilities

| Feature | jAER | OpenEB | DV | Metavision | NRV | neuromorphic-drivers |
| --- | --- | --- | --- | --- | --- | --- |
| User-friendly bias control<sup><a href="#6-user-friendly-bias-control">[6]</a></sup> | ✅ | JSON file | 🟡 | 🟡 | 🟡 | Code |
| Denoising | ✅ | In-sensor settings only | ✅ | ✅ | — | ❌ |
| 2D color modes | ✅ | Basic viewer | ✅ | ✅ (Studio themes) | ✅ | ❌ |
| 3D display | ✅ | ❌ | ❌ | ✅ (XYT sample) | — | ❌ |
| Plugin support for processing | ✅ (EventFilter panels) | HAL plugins; you compile the pipeline | ✅ (DV modules) | HAL plugins; processing is SDK code | ❌ (SDK examples) | ❌ |
| App demos | ✅(robot/app EventFilters) | ❌ | ✅ (separate repos) | ✅ (SDK samples) | ❌ | ❌ |

<p><small id="1-foss"><strong>1. FOSS.</strong> Free and Open Source Software.</small></p>

<p><small id="2-vendor-unlocked"><strong>2. Vendor unlocked.</strong> Supports devices from multiple vendors. A cross means live cameras are only that vendor’s, including partner cameras that vendor supports through its own plugins.</small></p>

<p><small id="3-embedded-arm"><strong>3. Embedded ARM.</strong> Targets robots and embedded single board computer systems. The mark is for a headless build for an embedded Linux board. jAER is desktop only (x64, plus desktop Apple Silicon). None of these columns document an embedded target other than ARM. DV ships <code>dv-runtime</code> for arm64 and armhf, including Raspberry Pi and Jetson, and the GUI is not installed on those boards. OpenEB and Metavision packages are amd64; the docs say to compile from source for Jetson and Raspberry Pi. NRV’s Ubuntu 24.04 arm64 package includes the API, examples, and the viewer. neuromorphic-drivers publishes Linux ARM64 wheels.</small></p>

<p><small id="4-multi-device"><strong>4. Multi-device.</strong> Synchronized capture from more than one camera, and playback of that recording. jAER records the cameras into one AEDAT-4 and plays that file in one viewer. OpenEB’s open samples (<code>metavision_sync</code>, synced camera stream slicer) run a master and slaves; those RAW files play separately. DV runs several camera modules in one project. Metavision Studio does not set synchronization mode; the same sync samples ship with the SDK. NRV’s viewer shows and records up to two cameras. neuromorphic-drivers can open more than one device by serial number and has no sync or playback.</small></p>

<p><small id="5-opencv-live-cams"><strong>5. OpenCV live-cams.</strong> Detects and captures OpenCV cameras, such as a webcam, or serves a live stream that stock OpenCV opens with <code>VideoCapture</code>. jAER does both: UVC webcams are frame sources, and File → Remote serves HTTP Motion JPEG that OpenCV opens as a camera. DV uses OpenCV to show frames from its own cameras. The other columns do not document either path.</small></p>

<p><small id="6-user-friendly-bias-control"><strong>6. User-friendly bias control.</strong> A green check means the GUI wraps the pixel bias currents in abstracted functional controls such as threshold, on/off balance, bandwidth, and maximum firing rate. jAER’s panel does that, and it shows the estimated ON and OFF contrast. DV’s configuration bar lists the raw biases. Metavision Studio edits <code>bias_diff_on</code>, <code>bias_diff_off</code>, <code>bias_fo</code>, <code>bias_hpf</code>, and <code>bias_refr</code> directly. NRV’s viewer has a Sensitivity step from Very low to Very high, and the docs do not show that step driving a set of bias currents. Those three are 🟡. OpenEB loads a JSON file. neuromorphic-drivers sets biases in code.</small></p>

<p><small id="7-recording-formats"><strong>7. Recording formats.</strong> The native recording format is listed first.</small></p>

<p><small id="8-serving-modes"><strong>8. Serving modes.</strong> What the software can serve to other applications, for example ROS. Inbound control, such as jAER’s UDP RemoteControl, is the Python row, not a serving mode.</small></p>

<p><small id="9-language"><strong>9. Language.</strong> Implementation language from the project docs or the vendor’s own package description. Python bindings are row 10, not a second implementation language, except where the project is used as Python. jAER is a Java application. OpenEB and the NRV DELTA SDK are C++. Metavision’s SDK is C++, and its Advanced ML module is Python. DV’s GUI is Java and <code>dv-runtime</code> / <code>dv-processing</code> are C++: iniVation’s Arch package <a href="https://aur.archlinux.org/packages/dv-gui"><code>dv-gui</code></a> describes itself as a “Java GUI for iniVation’s Dynamic Vision (DV) C++ framework”, and the <a href="https://gitlab.com/inivation/dv/dv-runtime">runtime repository</a> describes itself as a C++ framework. neuromorphic-drivers is used from Python and from Rust.</small></p>

<p><small id="10-python"><strong>10. Python (DNN / SNN).</strong> A documented way to get events into Python for a learning project. None of these columns ship an SNN framework (snnTorch, Norse, and similar are separate). jAER does not import PyTorch. UDP <a href="user-guide/jaer-user-guide.md#udp-control-with-python-example">RemoteControl</a> lets Python send viewer commands, and File → Remote shared memory feeds frames or event windows to a separate process. Offline training reads AEDAT-4, DSEC HDF5, or CSV (<a href="README-DNN-OpenCV-ROS.md">guide</a>). OpenEB’s Python bindings ship with the apt package or a source build, not on PyPI. Its open Core ML module is event↔video preprocessing. Training loops, pretrained models, and the PyTorch <code>metavision_ml</code> package are the Advanced ML module in the proprietary SDK (<a href="https://docs.prophesee.ai/stable/modules.html">modules</a>, <a href="https://docs.prophesee.ai/stable/guides/machine_learning.html">ML guide</a>). That guide describes detection, optical flow, and classification. It does not describe an SNN trainer. DV’s <code>dv-processing</code> bindings read and process streams and do not train. NRV’s docs show a C++ API, CSV from the event example, and HDF5 from the viewer, and they do not describe a Python API. neuromorphic-drivers returns NumPy arrays in-process. Its README says to combine it with <a href="https://github.com/neuromorphs/tonic">tonic</a> or <a href="https://github.com/aestream/faery">faery</a>. Those libraries are not included.</small></p>

<p><small id="11-apt-deb"><strong>11. apt/deb.</strong> ✅ means <code>sudo apt install</code> from Ubuntu’s own archive, with no extra source. None of these columns are in that archive. 🟡 means add the vendor’s apt source, then <code>sudo apt install</code> the name in the cell. <code>.deb</code> means download a file and install it with <code>sudo apt install ./file.deb</code>; there is no apt repository. ❌ means neither. jAER’s <code>.deb</code> is a GitHub release asset. OpenEB’s package is Prophesee’s JFrog apt source. DV’s package is the iniVation PPA (<code>ppa:inivation-ppa/inivation</code>). Metavision’s package is Prophesee’s GPG-signed apt repository. NRV’s package is their own <code>deb</code> line and keyring. neuromorphic-drivers is pip only.</small></p>

The install rows are the package name for that tool. jAER is `winget install SensorsINI.jAER` and Homebrew cask `jaer` (tap `sensorsini/jaer`). The Linux installer is a downloaded `.deb`, not an apt repository. OpenEB, DV, Metavision, and NRV are 🟡 on apt/deb: add the vendor source, then install `metavision-openeb`, `dv-gui`, `metavision-sdk`, or `delta-sdk`. DV’s Homebrew formula `dv-runtime` is the runtime, and the GUI is a download. `pip install dv-processing` is the processing library, not the GUI. The pip/uv row uses the same PyPI name for both tools. neuromorphic-drivers is `neuromorphic-drivers`. jAER, OpenEB, Metavision, and NRV are not on PyPI.

App demos means a shipped application that does more than view, record, or convert a file. jAER’s demos run inside the viewer (goalie, tracking, optical flow, and others in the README). OpenEB’s open samples are a viewer, converters, and sync. Metavision’s applicative samples (counting, tracking, vibration, optical flow) ship with the SDK. DV’s demos are separate GitLab projects, including mono visual-inertial odometry and stereo SLAM, not part of the GUI installer. NRV’s installed examples stream, play, and save. neuromorphic-drivers ships no processing samples.

## Notes

**jAER.** Java desktop GUI from the Sensors Group, UZH-ETH / SensorsINI, in development since 2007 ([README](../README.md)). Latest GitHub release is [3.8.0](https://github.com/SensorsINI/jaer/releases/tag/3.8.0) (28 Nov 2026). Homnepage detects OS to offer correct signed installer and winget/homebrew installs. Live USB covers iniVation / inilabs, Prophesee EVK4, and NRV DELTA01 / DELTA10, plus silicon cochleas ([camera comparison](event-camera-comparison-table.md)). Windows installers are Authenticode-signed (publisher Tobias Delbruck) and macOS installers are Developer ID signed and notarized ([code signing](../README.md#code-signing-policy)). Linux `.sh` / `.deb` packages are not described as signed. Bias panels, software denoisers, 2D color / fading / sliding-window views, and a 3D view are the feature summary in the README. Record and play lists are in [file formats](README-file-formats.md). File → Remote serves a live or recorded stream to Python (shared memory), OpenCV / a browser (HTTP MJPEG; Linux v4l2), and ROS2 / Foxglove. UDP RemoteControl lets a Python script send viewer commands; it is not the event path. jAER does not load PyTorch. A separate process trains on the shared-memory frames or event windows, or offline on AEDAT-4, DSEC HDF5, or CSV ([DNN guide](README-DNN-OpenCV-ROS.md)). File → Save As writes AEDAT-4, AEDZ, CSV, or DSEC HDF5; File → Export video writes MP4.

**OpenEB.** Headless Apache-2.0 C++ modules of Metavision (HAL, Base, Core, Core ML, Stream, UI), with optional pybind11 Python bindings. GitHub repo created March 2021. Latest tag is [5.2.0](https://github.com/prophesee-ai/openeb/releases/tag/5.2.0) (13 Jan 2026). There is no desktop Studio and no macOS support. Ubuntu installs with `apt install metavision-openeb`. Windows is compile-from-source. There is no PyPI package. [`metavision_viewer`](https://docs.prophesee.ai/stable/samples/modules/stream/viewer.html) captures and plays RAW, DAT, and HDF5, records RAW, and loads biases, ROI, and anti-flicker from a JSON file. Software denoisers and the XYT 3D view are Advanced SDK samples, not OpenEB. CLI converters in the open Stream module write HDF5, DAT, and CSV. Core ML is event↔video preprocessing. PyTorch training loops are the Advanced ML module, not OpenEB. In June 2026 Prophesee announced end of life for OpenEB in favor of [Hearth](https://www.prophesee.ai/hearth/); 5.2.0 is still the latest public tag.

**DV.** iniVation’s desktop GUI plus headless `dv-runtime`. The GUI is Java and the runtime is C++: iniVation’s Arch package [`dv-gui`](https://aur.archlinux.org/packages/dv-gui) calls itself a “Java GUI for iniVation’s Dynamic Vision (DV) C++ framework”, and the [runtime repository](https://gitlab.com/inivation/dv/dv-runtime) describes itself as a C++ framework. [DV 1.0 shipped 5 Sep 2019](https://www.edge-ai-vision.com/2019/09/inivation-announces-launch-of-dv-software-1-0/). Current runtime tag is [1.8.0 (11 Nov 2026)](https://gitlab.com/inivation/dv/dv-runtime/-/tags/1.8.0). [Install docs](https://docs.inivation.com/software/dv/gui/install.html) (14 Nov 2026) offer a Windows x64 installer, an Apple Silicon GUI, and Linux packages; the GUI is x86_64 on Linux, and `dv-runtime` also runs on ARM for a remote GUI. The same page does not list an Intel Mac GUI. `dv-runtime` and `dv-processing` are Apache-2.0. The Arch package `dv-gui`, maintained by iniVation, lists the license as custom redistributable, so the GUI is not scored as FOSS. Cameras are iniVation’s (DAVIS, DVXplorer, DVS128, and discontinued iniVation modules, e.g. the original event cameara DVS128 from the Sensors Group and inilabs). 1.8.0 adds an Aeveon dev-kit module; the note does not say that kit is another vendor’s product. Low level raw biases are in the camera configuration bar. The Visualize project includes a noise filter (dvsnoise, knoise, ynoise) and an accumulator, and the output tab has event color coding. Built-in modules do not include a 3D view. Record and play are AEDAT-4. Export to CSV is a built-in module. Output TCP and local-socket modules serve AEDAT-4 to clients. `dv-processing` has Python bindings (`pip install dv-processing`) that read and process streams. The processing docs do not describe a DNN or SNN trainer. Install docs say to download the package; they do not describe an in-app update check or code signing.

**Metavision.** Prophesee’s C++ SDK, Python bindings, and [Studio](https://docs.prophesee.ai/stable/metavision_studio/). The Advanced ML module is Python and uses PyTorch: dataloaders, training loops, and pretrained models for detection, optical flow, and classification ([ML guide](https://docs.prophesee.ai/stable/guides/machine_learning.html)). That guide does not describe an SNN trainer. The changelog published with 5.3.1 starts at 2.1.0 (22 Sep 2020). Older builds are cited for legacy hardware (SDK 1.4.1 for EVK1 QVGA, SDK 2.0.0 for IMU), so the line started by 2020 and the public changelog does not give a first-release month. Latest documented release is [5.3.1 (28 Apr 2026)](https://docs.prophesee.ai/stable/release_notes.html). Official hosts are Ubuntu 22.04 / 24.04 x64 and Windows 11. No macOS. From 5.0 the full SDK is not free; from 5.3 the default license is development use, with a separate commercial license for production. Studio is a GUI for live view, color themes, bias panels (unknown if user-friendly abstractions), in-sensor ESP (anti-flicker, trail filter, event-rate control), RAW record, and export to HDF5 or AVI. DAT and CSV come from CLI converters. Software denoisers and [`metavision_xyt`](https://docs.prophesee.ai/stable/samples/modules/cv/xyt.html) (3D) are Advanced samples, not part of Studio’s main window and not in OpenEB. Studio does not serve a stream; Prophesee’s ROS drivers are separate repositories. Linux packages come from a GPG-signed apt repository. The docs do not state whether the Windows installer is Authenticode-signed, and they do not describe an in-app update check. In June 2026 Prophesee announced [Hearth](https://www.prophesee.ai/hearth/) as the successor to the standalone SDK. The Hearth page describes visualize, record, replay, AVI export, and sensor settings on Linux and Windows. It is not a column here: the public feature list is still a preview, and the 5.3.1 docs remain the reference for the SDK people install today.

**NRV.** [Neuro Reality Vision](https://nrv.kr/) DVS Viewer and DELTA SDK for DELTA-01 and DELTA-10. The public API is C++ (`#include <delta/DELTA_SDK.hpp>`). [Release notes](https://nrvcorp.github.io/docs/help/release_notes/) list 1.5.1 on 27 Nov 2026. First-release 2026; license unknown. The docs do not describe a Python API. The event example writes CSV, and the viewer exports HDF5, which an external Python loader can read. [Supported platforms](https://nrvcorp.github.io/docs/software/installation/) are Windows 10/11 x64 and Ubuntu 22.04 / 24.04 (x64, and arm64 on 24.04). Ubuntu 20.04 packages remain available and are no longer regularly updated; that is also the only platform line that lists a ROS1 driver. No macOS. The [viewer guide](https://nrvcorp.github.io/docs/software/viewer-guide/) (written for 1.5.0) covers live capture, display colors, preset and sensor settings (sensitivity, ROI, frame rate), raw `.dvs` recording, BMP and AVI of the generated preview, and playback of `.dvs` and `.cisraw`. Export of `.dvs` to HDF5 is documented in the viewer. The guide does not describe a software denoiser, a 3D view, an in-app plugin graph, or an in-app update check (update by running the installer again). It also does not say whether the Windows installer is code-signed.

**neuromorphic-drivers.** Headless Python and Rust USB/Ethernet library from the International Centre for Neuromorphic Systems (Alexandre Marcireau). First PyPI release is 0.1.0 (May 2023); latest is [0.19.0 (16 Nov 2026)](https://pypi.org/project/neuromorphic-drivers/). Wheels cover Linux (x64 and ARM), macOS (Intel and Apple Silicon), and Windows x64. It opens Prophesee EVK4 / EVK3 HD / EVK1 Gen4, SilkyEvCam, IDS uEye XCP-E, iniVation DVXplorer and DAVIS346, and a Lucid GigE camera, using its own protocol code rather than Metavision, libcaer, or dv-processing. The project states that it includes no processing algorithms, so there is no denoiser, display, recorder, server, or training loop. Its README says to combine it with tonic or faery; those are separate projects. Device configuration is in code. Events are in-process NumPy arrays. On-sensor noise filtering is still unimplemented for the cameras in their feature table. This column is the library, not a viewer.

## Left off

These are real projects, but they are not columns because they are not a current desktop or driver product in the same sense, or the public feature list is too thin to score.

- **Hearth** (Prophesee, announced Jun 2026). Successor to OpenEB and the standalone Metavision SDK. See the Metavision note.
- **libcaer / cAER.** Earlier iniVation libraries. DV is the current iniVation application.
- **AEStream, tonic, expelliarmus.** Stream and file libraries. They are not camera applications, and AEStream calls a vendor SDK for USB.
- **Prophesee and iniVation ROS drivers.** Separate from Studio, OpenEB, and the DV GUI.

## How to update

1. Bump **Last reviewed**.
2. Check [jAER releases](https://github.com/SensorsINI/jaer/releases), [OpenEB releases](https://github.com/prophesee-ai/openeb/releases), [dv-runtime tags](https://gitlab.com/inivation/dv/dv-runtime/-/tags), [Metavision release notes](https://docs.prophesee.ai/stable/release_notes.html), [NRV release notes](https://nrvcorp.github.io/docs/help/release_notes/), and [neuromorphic-drivers on PyPI](https://pypi.org/project/neuromorphic-drivers/).
3. Keep jAER record/play cells aligned with [file formats](README-file-formats.md).
4. Keep the Python row aligned with the [DNN guide](README-DNN-OpenCV-ROS.md) for jAER, and with the vendor ML or API docs for the other columns. Do not score an SNN trainer unless that column’s docs describe one.
5. Leave a cell as `—` when the docs do not say. Do not fill it from memory.
