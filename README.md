# jAER - Desktop Application for Event Sensors

**Welcome to jAER**

**News:** 
 * **Current development (Nov 2026):** Packaging (signed installers, snapshot builds, winget, and homebrew are all working). Long, multicamera recording support and bug fixes.
 * **Do you have a device that is not supported by jAER?** See [Adding devices](docs/README-adding-devices.md).
 * **[Give Anonymous Feedback](https://docs.google.com/forms/d/e/1FAIpQLSe1YZNLg1gN7n82YnSK3ilgSV-YBkcaKEunx5woUJ7inE9cvw/viewform?usp=header)** for desired features and fixes

**Download and Permanent link:** [jaerproject.org](https://jaerproject.org) (platform installers). [Source on GitHub](https://github.com/SensorsINI/jaer). [jAER user group](https://groups.google.com/g/jaer-users).

**Why use proprietary vendor camera software?** 
jAER is a full-featured 2026 cross-platform (Linux, Windows, macOS) desktop application for neuromorphic event cameras and silicon cochleas from all major manufacturers ([inilabs](https://inilabs.com), [iniVation](https://inivation.com/), [Prophesee](https://www.prophesee.ai/), and [NRV](https://www.nrv.kr/)). jAER is the grandparent of all event camera software, developed by the lab that [invented the **DVS** and **HVS** events+frames cameras](https://sensors.ini.ch/research/areas/event-sensors-eyes-and-ears).  <b>jAER accumulates 20 years of hands-on experience with event sensors</b>, with daily work with event cameras as silicon developers (see [actual Davis346 layout](https://drive.google.com/drive/folders/0BzvXOhBHjRhed2Z4S0RDbHFTSFU)) and [application demonstrators](#jaer-applications). 


(jAER gives you plug-and-play, "it just works" for the most popular commercial event cameras.)

<img width="720" height="480" alt="jaer3" src="https://github.com/user-attachments/assets/aec58330-25d1-4b8a-b8bd-5b841be8a2c5" />

## Installation

Download platform installers from [jaerproject.org](https://jaerproject.org) or [GitHub Releases](https://github.com/SensorsINI/jaer/releases). Step-by-step Windows, macOS (Apple Silicon and Intel), and Linux instructions: **[Install Guide](https://jaerproject.org/install/)**. Video: [installing and updating jAER](https://youtu.be/qQVt8_gwYVY).

Optional **[sample recordings](jaerSampleData/README.md)** are not in the basic installer. The Welcome screen offers a download
(`jaer-sample-data.zip` from the GitHub Latest release), or you can File → Open and **Help → Sample data → Download jAER sample data**.

## Support

Please use the GitHub issue tracker to report issues and bugs, or our Google Groups mailing list forum to ask questions.

* **USER GUIDE:** [jAER User Guide gdoc](https://docs.google.com/document/d/1fb7VA8tdoxuYqZfrPfT46_wiT1isQZwTHgX8O22dJ0Q/edit?usp=sharing)
* **VIDEO TUTORIALS:** https://www.youtube.com/playlist?list=PLVtZ8f-q0U5hD9KOM4OZ1lixhwupj9uOm
* **BUG TRACKER:** https://github.com/SensorsINI/jaer/issues/
* **USER FORUM:** https://groups.google.com/d/forum/jaer-users/

## Features

jAER
 * **captures** USB event camera output with an [efficient pipeline](docs/README-jaer3.md) from [most devices](#device-hardware-support), 
 * **optimizes** event sensor settings (biases) with [unified user-friendly DVS pixel bias tweaks](https://docs.google.com/document/d/1fb7VA8tdoxuYqZfrPfT46_wiT1isQZwTHgX8O22dJ0Q/edit?tab=t.0#bookmark=id.17h9x8ez98f)
 * **denoises** -- with [fast and accurate algorithms](https://ieeexplore.ieee.org/document/9720086)
 * **displays** -- with a variety of color, 2D/3D, and powerful fading and sliding window event accumulation options
 * **records** -- in a high-speed compressed format (AEDAT-4), including **timed and rotating extended VCR recordings** that can span days or weeks.
 * **plays back** -- a big variety of [formats](docs/README-file-formats.md), with [flexible time/event frame slicing](https://docs.google.com/document/d/1fb7VA8tdoxuYqZfrPfT46_wiT1isQZwTHgX8O22dJ0Q/edit?tab=t.0#bookmark=id.f1u8vr8jewgb), markers, and IN/OUT points
 * allows complex **post camera algorithmic processing** of the device output stream (see [jAER Applications](#jaer-applications)), using [*EventFilter*](https://docs.google.com/document/d/1fb7VA8tdoxuYqZfrPfT46_wiT1isQZwTHgX8O22dJ0Q/edit?tab=t.0#heading=h.emot1faun5jc) chains that automatically build **user-friendly UI property panels**.

Use it to set up your sensors, record and inspect your datasets, and serve recorded or live event sensor output via **File → Remote**. How-to for new users: **[live camera server + Python dataloaders](docs/README-DNN-OpenCV-ROS.md)**.

 * DNN over **shared memory** ([EventCountFrames / EventWindows](docs/README-DNN-OpenCV-ROS.md#dnn-shared-memory))
 * **[OpenCV](https://opencv.org/)** as a camera ([HTTP MJPEG / Linux webcam](docs/README-DNN-OpenCV-ROS.md#opencv-live-camera)); on Linux Zoom/Google Meet
 * **[ROS2](https://www.ros.org/) / [Foxglove](https://foxglove.dev/)** ([publisher](docs/README-DNN-OpenCV-ROS.md#ros2-and-foxglove))

You can also
* [Export your data](docs/README-file-formats.md) in CSV, hdf5, or save data to compressed AEDAT-4 with **File → Save As...** — [Python dataloaders](docs/README-DNN-OpenCV-ROS.md#python-dataloaders)
* Create MP4 videos with **File → Export video...** 

![jAER demo](/images/using_jaer_2021-01-22_08-16-47_1.gif)

*Interacting with jAER*

## Event camera software comparison

Sources, definitions, and projects left off these tables are in the [full comparison](docs/event-sensor-software-comparison-table.md). Four tables, same columns. Recording formats and export types are adjacent under I/O.

### Software

| Package | [jAER](https://jaerproject.org) | [OpenEB](https://github.com/prophesee-ai/openeb) | [DV](https://docs.inivation.com/software/dv/) | [Metavision SDK](https://docs.prophesee.ai/stable/) | [NRV](https://nrv.kr/) | [neuromorphic-drivers](https://github.com/neuromorphicsystems/neuromorphic-drivers) |
| --- | --- | --- | --- | --- | --- | --- |
| From | [Sensors Group, UZH-ETH](https://sensors.ini.ch) | [Prophesee](https://www.prophesee.ai/) | [iniVation](https://inivation.com/) | [Prophesee](https://www.prophesee.ai/) | [Neuro Reality Vision](https://nrv.kr/) | [International Centre for Neuromorphic Systems](https://github.com/neuromorphicsystems) |
| Year started | 2007 | 2021 | 2019 | by 2020 | 2026 | 2023 |
| Last release | Nov 2026 (3.8.0) | Jan 2026 (5.2.0) | Nov 2026 (1.8.0) | Apr 2026 (5.3.1) | Nov 2026 (1.5.1) | Nov 2026 (0.19.0) |
| Language | Java | C++ | Java GUI, C++ runtime | C++, Python | C++ | Python, Rust |
| FOSS | ✅ | ✅ | Partial | ❌ | — | ✅ |
| License | [LGPL-2.1](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html) | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) runtime; GUI redistributable | Proprietary | — | [MIT](https://opensource.org/license/mit) |
| Vendor unlocked | ✅ | ❌ | ❌ | ❌ | ❌ | ✅ |

### Platforms

| Feature | jAER | OpenEB | DV | Metavision | NRV | neuromorphic-drivers |
| --- | --- | --- | --- | --- | --- | --- |
| Windows | ✅ | Compile (Windows 11) | ✅ | ✅ (Windows 11) | ✅ | ✅ |
| Linux | ✅ | Compile | ✅ | ✅ (Ubuntu 22.04 / 24.04) | ✅ (Ubuntu) | ✅ |
| macOS | ✅ (Intel and Apple Silicon) | ❌ | ✅ (Apple Silicon GUI) | ❌ | ❌ | ✅ |
| Signed installers | Windows, macOS | ❌ | — | apt GPG; Windows — | — | ❌ |
| winget | `SensorsINI.jAER` | ❌ | ❌ | ❌ | ❌ | ❌ |
| Homebrew | `jaer` | ❌ | `dv-runtime` | ❌ | ❌ | ❌ |
| apt/deb | `.deb` | 🟡 `metavision-openeb` | 🟡 `dv-gui` | 🟡 `metavision-sdk` | 🟡 `delta-sdk` | ❌ |
| pip/uv | ❌ | ❌ | `dv-processing` | ❌ | ❌ | `neuromorphic-drivers` |
| Embedded ARM | ❌ | Compile | ✅ (headless) | Compile | ✅ (arm64, with viewer) | ✅ (ARM64) |
| Self-update | ✅ | ❌ | ❌ | ❌ | ❌ | ❌ |

### I/O

| Feature | jAER | OpenEB | DV | Metavision | NRV | neuromorphic-drivers |
| --- | --- | --- | --- | --- | --- | --- |
| Capture | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ (library) |
| Multi-device | ✅ | ✅ (samples) | ✅ | ✅ (sample, not Studio) | ✅ (up to 2) | ❌ |
| OpenCV live-cams | ✅ | ❌ | ❌ | ❌ | ❌ | ❌ |
| Recording formats | AEDAT-4, AEDAT-2, AEDZ | RAW | AEDAT-4 | RAW | .dvs, BMP, AVI | None |
| Export types | AEDAT-4, AEDZ, CSV, DSEC HDF5, MP4 | HDF5, DAT, CSV | AEDAT-4, CSV | HDF5, AVI, DAT, CSV | HDF5, BMP, AVI | None |
| Playback formats | AEDAT-4/3/2/1, AEDZ, RAW EVT3, DAT, DSEC HDF5, ROS1 bag, CSV | RAW, DAT, HDF5 | AEDAT-4 | RAW, HDF5, DAT | .dvs, .cisraw | None |
| Serving modes | Shared memory, HTTP MJPEG, v4l2, ROS2 | ❌ | TCP and local-socket AEDAT-4 | ❌ | ROS1 (Ubuntu 20.04) | ❌ |
| Python (DNN / SNN) | RemoteControl UDP; shared memory to an external process; AEDAT-4, HDF5, CSV offline | Python bindings; Core ML preprocess, no training loops | `dv-processing` bindings; no trainer | PyTorch training (detection, flow, classification) | No Python API; CSV, HDF5 export | In-process NumPy; no trainer (tonic is separate) |

### Capabilities

| Feature | jAER | OpenEB | DV | Metavision | NRV | neuromorphic-drivers |
| --- | --- | --- | --- | --- | --- | --- |
| User-friendly bias control | ✅ | JSON file | 🟡 | 🟡 | 🟡 | Code |
| Denoising | ✅ | In-sensor settings only | ✅ | ✅ | — | ❌ |
| 2D color modes | ✅ | Basic viewer | ✅ | ✅ (Studio themes) | ✅ | ❌ |
| 3D display | ✅ | ❌ | ❌ | ✅ (XYT sample) | — | ❌ |
| Plugin support for processing | ✅ (EventFilter panels) | HAL plugins; you compile the pipeline | ✅ (DV modules) | HAL plugins; processing is SDK code | ❌ (SDK examples) | ❌ |
| App demos | ✅(robot/app EventFilters) | ❌ | ✅ (separate repos) | ✅ (SDK samples) | ❌ | ❌ |

## Device hardware support

![jAER supported cameras](/images/supported-cameras-annotated.jpg)

Live USB cameras selectable in the AEViewer **AEChip** menu (default list and related variants). Live USB operation is verified on **Windows, macOS (including Apple Silicon), and Linux**. File playback for many more sensors is listed in [`docs/README-file-formats.md`](docs/README-file-formats.md). Status is the chip’s `@DevelopmentStatus` (`Stable` or `Experimental`).


| Camera / product | Manufacturer | Sensor / resolution | Interface | jAER chip class(es) | Status |
|------------------|--------------|---------------------|-----------|---------------------|--------|
| **DAVIS346** (red/blue/color) | [iniVation](https://inivation.com/) | APS+DVS+IMU 346×260 | USB 3.0 (5 Gbps, FX3) | `Davis346red`, `Davis346blue`, `Davis346redColor`, … | Stable |
| **DAVIS240** (A/B/C) | [iniVation](https://inivation.com/) / [inilabs](https://inilabs.com/) | APS+DVS+IMU 240×180 | USB 2.0 (480 Mbps) / USB 3.0 (5 Gbps) | `DAVIS240C`, `DAVIS240B`, … | Stable (`DAVIS240C`); Experimental (`DAVIS240A`/`B`) |
| **DVXplorer** | [iniVation](https://inivation.com/) | DVS+IMU (Samsung S5K231Y) 640×480, 9 µm | USB 3.0 (5 Gbps, FX3) | `DVXplorer` | Stable |
| **DVXplorer Mini** | [iniVation](https://inivation.com/) | same Samsung DVS+IMU 640×480, 9 µm | USB 3.0 (5 Gbps, CX3 MIPI) | `DVXplorer` | Stable |
| **DVXplorer Micro** | [iniVation](https://inivation.com/) | same Samsung DVS+IMU 640×480, 9 µm | USB 3.0 (5 Gbps, CX3 MIPI, USB-C) | `DVXplorer` | Stable |
| **DVS128** | [inilabs](https://inilabs.com/) / [SensorsINI](https://sensors.ini.ch) | DVS 128×128 | USB 2.0 (480 Mbps, FX2) | `DVS128` | Stable |
| **EVK4 HD** | [Prophesee](https://www.prophesee.ai/) | Sony IMX636 DVS 1280×720 | USB 3.0 (5 Gbps, Cypress) | `PropheseeIMX636HD` | Stable ([notes](src/prophesee/README.md)); also Metavision `.raw` EVT3 playback |
| **DELTA01** | [NRV](https://nrvcorp.github.io/docs/) | Samsung S5KRC1S DVS 960×720 | USB 3.0 (5 Gbps, CX3) | `NRVS5KRC1S` | Stable ([notes](src/nrv/README.md)) |
| **DELTA10** | [NRV](https://nrvcorp.github.io/docs/) | Samsung S5KRC1S DVS 960×720 | USB 3.2 Gen 2×2 (20 Gbps, FX20) | `NRVS5KRC1S` | Stable ([notes](src/nrv/README.md)) |
| **CDAVIS** | [SensorsINI](https://sensors.ini.ch) / [iniVation](https://inivation.com/) | Color APS+DVS+IMU 640×480 / 320×240 DVS | USB 3.0 (5 Gbps) | `CDAVIS` | Experimental |
| **SciDVS** | [SensorsINI](https://sensors.ini.ch) | Sensitive 100×114 DVS+IMU / Basic APS  | USB 3.0 (5 Gbps) | `SciDVS` | Experimental |
| **CochleaAMS / CochleaLP** | [SensorsINI](https://sensors.ini.ch) / [inilabs](https://inilabs.com/) | Silicon cochlea (audio AER) | USB 2.0 (480 Mbps) / USB 3.0 (5 Gbps) | `CochleaAMS1c`, `CochleaLP`, … | Stable (`CochleaAMS1c`); Experimental (`CochleaLP`) |
| Generic DVS viewers | — | 640×480, 1280×720 | Playback / viz | `DVS640`, `DVS1280x720SD` | Stable |

Stereo and multi-camera wrappers (e.g. `DVS128StereoPair`, `MultiDAVIS346BCameraChip`) combine several of the above over separate USB interfaces.

Hardware docs in Help → Manufacturers: iniVation cameras, Prophesee sensors, NRV cameras, and the iniVation Flashy reflashing guide.
USB enumeration, the Interface menu, EDT rules, and per-camera libusb quirks: [`docs/README-usb.md`](docs/README-usb.md).
Adding a camera and opening a pull request: [`docs/README-adding-devices.md`](docs/README-adding-devices.md).

**FOV calculator:** estimate field of view from pixel pitch, array size, and lens focal length. Lives in the sibling repo [`SensorsINI/lensFOV`](https://github.com/SensorsINI/lensFOV) (local checkout `../lensFOV` next to this `jaer` folder). Open `../lensFOV/index.html` locally; after Pages is enabled it will be at [sensorsini.github.io/lensFOV](https://sensorsini.github.io/lensFOV/).

Handy reference: [Online camera calibration chart generator](https://calib.io/pages/camera-calibration-pattern-generator)

## Quick start sample data

* The installer can download curated files into `jaer/jaerSampleData`. **Help → Sample data → Download jAER sample data** does the same, always into a folder named `jaerSampleData`. File list: [`jaerSampleData/README.md`](jaerSampleData/README.md). Packing: [`docs/README-sample-data.md`](docs/README-sample-data.md).
* Download [DVS128 data files from the DVS09 dataset](https://docs.google.com/document/d/16b4H78f4vG_QvYDK2Tq0sNBA-y7UFnRbNnsGbD1jJOg/edit?usp=sharing) and
drop them onto the jAER window to play them with the *DVS128* *AEChip*.
* Download [DAVIS346 sample data files from the DAVIS24 dataset](https://sites.google.com/view/davis24-davis-sample-data/home) and
drop them onto the jAER window to play them with the *Davis346blue* *AEChip*.
* See the *Help/Sample Data* menu in jAER for more sample data.
* See [`docs/README-file-formats.md`](docs/README-file-formats.md) for detailed information about supported file formats in jAER.
* ## Citation and credits

jAER was developed since 2007 by the [Sensors Group, Inst. of Neuroinformatics, UZH-ETH Zurich](https://sensors.ini.ch) to support event sensors and robot demonstrators.

T. Delbruck, “Frame-free dynamic digital vision,” 
in International Symposium on Secure-Life Electronics, University of Tokyo, 
Mar. 2008, pp. 21–26. 
doi: 10.5167/uzh-17620. Available: http://dx.doi.org/10.5167/uzh-17620

We gratefully acknowledge contributions from [inilabs](https://inilabs.com), [iniVation](https://inivation.com/), and [NRV](https://www.nrv.kr/), for their technical support and gifts of prototype cameras. A special thanks to Luca Longinotti and Eric Ryu.

Key contributers to jAER from [Sensors Group people](https://sensors.ini.ch/people) include Shih-Chii Liu, Patrick Lichtsteiner, Raphael Berner, Christian Brandli, Rui Graca, Minhao Yang, Chenghan Li, Gemnma Taverni, Min Liu, Diederick Moeys, Yuhuang Hu, Matthias Oster, Bodo Rueckauer, Antonio Rios, Alejandro Linares-Barranco, Junhaeng Lee, Asude Aydin, Iulia Lungu, Damien Joubert, Germain Haessig, and Shasha Guo.

jAER relies on many open source projects, including:

- [Eclipse Temurin (Adoptium)](https://adoptium.net/) – OpenJDK Java runtime bundled in installers.
- [JOGL (Java OpenGL)](https://jogamp.org/jogl/www/) – Java OpenGL bindings for visualization and display.
- [libusb](https://libusb.info/) – User space USB library for cross-platform device access.
- [usb4java](https://github.com/usb4java/usb4java) - excellent Java wrapper of libusb.
- [USBTransferThread](https://github.com/SensorsINI/USBTransferThread) - Luca Longinotti's efficient thread wrapper of usb4java
- [Neuromorphic Drivers](https://github.com/neuromorphicsystems/neuromorphic-drivers) - guiding interfacing to Prophesee cameras.
- [Apache Ant](https://ant.apache.org/) – Java-based build tool.
- [Apache Ivy](https://ant.apache.org/ivy/) – Dependency manager integrated with Ant.
- [JNA (Java Native Access)](https://github.com/java-native-access/jna) – Java wrapper for native libraries.
- [JUnit](https://junit.org/) – Unit testing framework.
- [jna-platform](https://github.com/java-native-access/jna/tree/master/contrib/platform) – Platform-specific native library access.
- [JCodec](https://github.com/jcodec/jcodec) – Pure Java video/audio encoding/decoding.
- [Guava](https://github.com/google/guava) – Google core Java libraries.
- and many more.

We thank the developers of these and other open source projects that make jAER possible.

### jAER applications
jAER originally targeted characterization of Sensors Group [event cameras and silicon cochleas](https://sensors.ini.ch/research/event-sensors),
but has also been used to build many robots:

1. [robogoalie](https://youtu.be/IC5x7ftJ96w?si=ajsJWWYJW-tSJ2MI) ([code](https://github.com/SensorsINI/jaer/blob/master/src/ch/unizh/ini/jaer/projects/tobi/goalie/Goalie.java))
2. [audio localization by spike ITD](https://www.youtube.com/watch?v=-Klbmm4vgew) ([code](https://github.com/SensorsINI/jaer/blob/master/src/ch/unizh/ini/jaer/projects/cochsoundloc/ITDFilter.java))
3. [speaker identification from spiking cochlea](https://www.youtube.com/watch?v=KFPi65WV-S8) ([code](https://github.com/SensorsINI/jaer/blob/master/src/ch/unizh/ini/jaer/projects/speakerid/CochleaSVMTwoEars.java))
4. [laser goalie](https://www.youtube.com/watch?v=5c5W18nuPQk) ([code](https://github.com/SensorsINI/jaer/blob/master/src/ch/unizh/ini/jaer/projects/tobi/goalie/LaserGoalie.java))
5. [pencil balancer](https://www.youtube.com/watch?v=yCOnDc5r7p8) ([code](https://github.com/SensorsINI/jaer/blob/master/src/ch/unizh/ini/jaer/projects/pencilbalancer/PencilBalancer.java))
6. [bill (money) catcher](https://www.youtube.com/watch?v=XtOS7jZzMaU) ([code](https://github.com/SensorsINI/jaer/blob/master/src/ch/unizh/ini/jaer/projects/tobi/billcatcher/BillCatcher.java))
7. [slot car racer](https://www.youtube.com/watch?v=CnGPGiZuFRI) ([code](https://github.com/SensorsINI/jaer/blob/master/src/ch/unizh/ini/jaer/projects/virtualslotcar/SlotCarRacer.java))
8. [Dextra roshambo (rock-scissors-paper)](https://www.youtube.com/watch?v=95GsOQbwNLU) ([code](https://github.com/SensorsINI/jaer/blob/master/src/ch/unizh/ini/jaer/projects/npp/RoShamBoCNN.java)) — hello world: File → Remote → **DNN shared memory output…** (`outputMode=EventCountFrames`) and [dextra-roshambo-python](https://github.com/SensorsINI/dextra-roshambo-python) `consumer.py --jaer-mmap` ([guide](docs/README-DNN-OpenCV-ROS.md#dnn-shared-memory))
9. [incremental learning of new roshambo hand symbols](https://www.youtube.com/watch?v=uVruhxYu5gc) ([code](https://github.com/SensorsINI/jaer/blob/master/src/ch/unizh/ini/jaer/projects/npp/RoShamBoIncremental.java))

jAER was also used to develop many event camera algorithms, including:

1. [Feature extraction](https://www.youtube.com/watch?v=IEsMkIpCE1o) ([code](https://github.com/SensorsINI/jaer/blob/master/src/net/sf/jaer/eventprocessing/label/SimpleOrientationFilter.java))
2. [tracking](https://www.youtube.com/watch?v=5I6haFXVuD8) ([code](https://github.com/SensorsINI/jaer/blob/master/src/net/sf/jaer/eventprocessing/tracking/RectangularClusterTracker.java))
3. [optical flow methods](https://www.youtube.com/watch?v=Ji1MzE4QbM4) ([code](https://github.com/SensorsINI/jaer/blob/master/src/ch/unizh/ini/jaer/projects/rbodo/opticalflow/AbstractMotionFlowIMU.java))
4. [EDFLOW hardware optical flow](https://www.youtube.com/watch?v=8LedyiHMe_A) ([code](https://github.com/SensorsINI/jaer/blob/master/src/ch/unizh/ini/jaer/projects/minliu/PatchMatchFlow.java))
5. [efficient and accurate event denoising](https://sites.google.com/view/dnd21/home?authuser=0) ([code](https://github.com/SensorsINI/jaer/blob/master/src/net/sf/jaer/eventprocessing/filter/NoiseTesterFilter.java))

## Developing with jAER

A git clone needs [JDK 25+](https://adoptium.net/) to compile (`javac` target 25) and [Apache ant](https://ant.apache.org/bindownload.cgi) to build.
* you can [initialize the release to a git working copy and pull+build within jAER](https://youtu.be/qQVt8_gwYVY). 

### Developing in an LLM AI client (Cursor, VS Code, …)

jAER is an Ant + Ivy Java project (not Maven/Gradle). An AI coding client works well for navigation, edits, and agents if you treat **Ant as the source of truth for builds**.

1. **Install a JDK 25+** (for example [Eclipse Temurin](https://adoptium.net/)) and [Apache Ant](https://ant.apache.org/), both on your `PATH`. `javac.source`/`target` is **25**. `ant check-jdk` fails with Adoptium install URLs if the JVM is older.
2. **Install the Java extension in Cursor / VS Code.** Prefer Microsoft’s [Extension Pack for Java](https://marketplace.visualstudio.com/items?itemName=vscjava.vscode-java-pack) (or at least [Language Support for Java](https://marketplace.visualstudio.com/items?itemName=redhat.java)). Without it, Java navigation, launch configs, and agent context are much weaker.
3. Open the repo root as the workspace. First-time build:

   ```bash
   ant compile
   ```

   Then run with `ant run`, or the fast scripts `scripts/run-jaer-fast.bat` (Windows) / `scripts/run-jaer-fast.sh` (Linux/macOS) after classes exist under `build/classes`. New `AEChip` / `EventFilter2D` classes appear in Customize only after `ant compile` (that writes an allowlist into `jAER.jar`); IDE compile-on-save is not enough. Packaged installers load only types from that list. To force a classpath rescan from a git tree, use `-Djaer.scanClasspath=true`.

   To test `dist/jAER.jar` inside an already-installed install4j copy (no installer rebuild): `ant replace-installed-jar` (runs `jar-fast` first). The task reads `applicationId` / `shortName` from `install4j/jaer.install4j`. Windows uses the install4j registry, else `C:\Program Files\jAER`. macOS uses `~/Library/Preferences/com.install4j.installations.plist` (`instdir<applicationId>`), else `/Applications/<application name>`. Folder media keeps `dist/jAER.jar` outside `jaer.app`, so the copy leaves the Developer ID signature intact. If the jar is inside a signed `.app`, the task stops and points at the [snapshot](https://github.com/SensorsINI/jaer/releases/tag/snapshot) installer. On Windows, if Program Files is not writable, PowerShell shows a UAC prompt (`Start-Process -Verb RunAs`) and waits; approve it in the Cursor terminal session. Override with `-Djaer.install.dir=...`. Close jAER first. A `jAER.jar.bak` is left next to the replaced file.
4. **Prefer Ant over the IDE compiler for packaging a runnable tree.** Language-server classes go to `.jdt-output` (gitignored). Ant still owns `build/classes`. If a launch fails with `Unresolved compilation problem` inside `build/classes`, run `ant clean` then `ant compile`. Do not add an Eclipse `.project` that has only the Ivy nature; the Java language server will then ignore `src` (empty Outline, Ctrl-click does nothing) until you run **Java: Clean Java Language Server Workspace** and reload.
5. **F5 runs `ant run`** as a task (no debug toolbar) after a one-time `ant install-jaer-run-shortcut` on that computer. Clones get the task; they do not get the F5 key. Details: [`docs/README-vscode-cursor-run-shortcut.md`](docs/README-vscode-cursor-run-shortcut.md). Needs `lib/` from Ivy (`ant compile` / `ant run`).

Ask the agent for Ant targets, chip/filter code under `src/`, and device USB notes rather than inventing a Maven layout.

Agent chats load a short pipeline map from [`AGENTS.md`](AGENTS.md) and attach [`docs/README-jaer3.md`](docs/README-jaer3.md) when Java under `src/` is in context. How that is wired, and how to confirm it on another computer: [`docs/README-cursor-jaer-rules-setup.md`](docs/README-cursor-jaer-rules-setup.md).

## Code signing policy

Installers are built from this repository on GitHub Actions ([release steps](docs/README-releasing-tagging.md)).

Windows `.exe` installers are Authenticode-signed with Azure Artifact Signing ([`.github/workflows/build-win-sign.yml`](.github/workflows/build-win-sign.yml)). Publisher identity is **Tobias Delbruck**. macOS Intel and Apple Silicon `.dmg` installers are Developer ID signed and notarized ([`.github/workflows/build-macos-notarize.yml`](.github/workflows/build-macos-notarize.yml)). Linux `.sh` and `.deb` packages are unsigned.

**Privacy:** This program will not transfer any information to other networked systems unless specifically requested by the user or the person installing or operating it (for example opening a camera, downloading sample data, or using optional online Help links).


![CapoCaccia Neuromorphic workshop 2021 Hotel dei Pini Hotel bar scene with DAVIS240C](/images/HotelBarDavis.png) 
 
*A snapshot of CapoCaccia Neuromorphic Workshop hotel bar activity, showing a frame with its exposure histogram, some colored events from moving people, and an event rate trace over time. Grab [this 37MB AEDAT-4 recording](https://drive.google.com/file/d/1aSuNESuf5KkmQ1HiYGYrzc-jty_zqMGu/view?usp=drive_link) from the [DAVIS24](https://sites.google.com/view/davis24-davis-sample-data/home) dataset. It has about 700k events and 700 frames over the 900s (15m) duration.*
