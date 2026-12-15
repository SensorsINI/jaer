# Event camera comparison

Cameras jAER opens on USB, plus the playback-only viewers and the silicon cochleas that shared the old README list. **Last reviewed: 2026-12-14.** Cells come from the chip class (`@Description`, `setSizeX` / `setPixelWidthUm`) or from the driver notes linked below. ✅ is yes. A blank that the sources do not fill is `—`.

**Corrections** welcome via pull requests or brief email to tobi@ini.uzh.ch with subject line "Event camera comparison correction".

![jAER supported cameras](../images/supported-cameras-annotated.jpg)

The [README](../README.md#device-hardware-support) keeps the photo and the links. This file is the table. Software packages are a separate comparison: [event-sensor-software-comparison-table.md](event-sensor-software-comparison-table.md).

## Live cameras

| Product | Manufacturer | Sensor | Array | Pitch<sup><a href="#1-pitch">[1]</a></sup> | Active area<sup><a href="#2-active-area">[2]</a></sup> | Outputs<sup><a href="#3-outputs">[3]</a></sup> | Interface | jAER class | Status |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **DAVIS346** red | [iniVation](https://inivation.com/) | DAVIS346 | 346×260 | 18.5 µm | 6.40 × 4.81 mm | DVS, APS, IMU | USB 3.0 (5 Gbps, FX3) | `Davis346red` | Stable |
| **DAVIS346** color (red case) | [iniVation](https://inivation.com/) | DAVIS346 + RGBG CFA | 346×260 | 18.5 µm | 6.40 × 4.81 mm | DVS, color APS, IMU | USB 3.0 (5 Gbps, FX3) | `Davis346redColor` | Stable |
| **DAVIS346** blue | [SensorsINI](https://sensors.ini.ch) | DAVIS346 (early case) | 346×260 | 18.5 µm | 6.40 × 4.81 mm | DVS, APS, IMU | USB 2.0 (480 Mbps, FX2) | `Davis346blue` | Stable |
| **DAVIS240C** | [iniVation](https://inivation.com/) / [inilabs](https://inilabs.com/) | DAVIS240 | 240×180 | 18.5 µm | 4.44 × 3.33 mm | DVS, APS, IMU | USB 2.0 (480 Mbps) / USB 3.0 (5 Gbps) | `DAVIS240C` | Stable |
| **DVXplorer** | [iniVation](https://inivation.com/) | Samsung S5K231Y | 640×480 | 9 µm | 5.76 × 4.32 mm | DVS, IMU | USB 3.0 (5 Gbps, FX3) | `DVXplorer` | Stable |
| **DVXplorer Mini** | [iniVation](https://inivation.com/) | Samsung S5K231Y | 640×480 | 9 µm | 5.76 × 4.32 mm | DVS, IMU | USB 3.0 (5 Gbps, CX3 MIPI) | `DVXplorer` / `DVXplorerMicro` | Stable |
| **DVXplorer Micro** | [iniVation](https://inivation.com/) | Samsung S5K231Y | 640×480 | 9 µm | 5.76 × 4.32 mm | DVS, IMU | USB 3.0 (5 Gbps, CX3 MIPI, USB-C) | `DVXplorer` / `DVXplorerMicro` | Stable |
| **DVS128** | [inilabs](https://inilabs.com/) / [SensorsINI](https://sensors.ini.ch) | Tmpdiff128 | 128×128 | 40 µm | 5.12 × 5.12 mm | DVS | USB 2.0 (480 Mbps, FX2) | `DVS128` | Stable |
| **EVK4 HD** | [Prophesee](https://www.prophesee.ai/) | Sony IMX636 | 1280×720 | 5 µm | 6.40 × 3.60 mm | DVS (EVT3) | USB 3.0 (5 Gbps, Cypress `04b4:00f5`) | `PropheseeIMX636HD` | Stable ([notes](../src/prophesee/README.md)) |
| **SilkyEvCam HD** | [Century Arks](https://centuryarks.com/) | Sony IMX636 | 1280×720 | 5 µm | 6.40 × 3.60 mm | DVS (EVT3) | USB 3.0 (5 Gbps, `31f7:0003`) | `PropheseeIMX636HD` | Stable ([notes](../src/prophesee/README.md#century-arks-silkyevcam)) |
| **SilkyEvCam HD Lite** | [Century Arks](https://centuryarks.com/) | Sony IMX646 | 1280×720 | 5 µm | 6.40 × 3.60 mm | DVS (EVT3) | USB 3.0 (5 Gbps, `31f7:0004`) | `PropheseeIMX636HD` | Stable ([notes](../src/prophesee/README.md#century-arks-silkyevcam)) |
| **DELTA01** | [NRV](https://nrvcorp.github.io/docs/) | Samsung S5KRC1S | 960×720 | 9 µm | 8.64 × 6.48 mm | DVS | USB 3.0 (5 Gbps, CX3) | `NRVS5KRC1S` | Stable ([notes](../src/nrv/README.md)) |
| **DELTA10** | [NRV](https://nrvcorp.github.io/docs/) | Samsung S5KRC1S | 960×720 | 9 µm | 8.64 × 6.48 mm | DVS | USB 3.2 Gen 2×2 (20 Gbps, FX20) | `NRVS5KRC1S` | Stable ([notes](../src/nrv/README.md)) |

Same DAVIS346 silicon, other menu entries: `Davis346B` (deprecated experimental INI motherboard), `Davis346cBSI` (experimental BSI), `Davis346BColor` (experimental RGBG), `Davis346Zynq` (experimental USB 2.0 Zynq board). Production red and color cameras are the first two rows.

DAVIS240A and DAVIS240B are experimental and were not produced. The base class notes rolling-shutter APS on A and global-shutter APS on B. `DAVIS240C` is the stable camera.

Mini and Micro share the DVXplorer VID/PID. jAER picks `DVXplorerMicro` from the USB `bcdDevice` descriptor. The AEChip menu still lists `DVXplorer` for that family.

Prophesee EVK4 HD and SilkyEvCam HD are Sony IMX636. SilkyEvCam HD Lite is Sony IMX646. The three share one AEChip, `PropheseeIMX636HD`, because HD Lite matches the HD resolution, register map, and core specs. It differs in device latency and in the allowable bias ranges; a bias outside the IMX646 range has little or no effect, so jAER reuses the IMX636 settings. The Sensor menu lists that chip once, as **Prophesee/SilkyCam:EVK4 HD**. SilkyEvCam VGA (`31f7:0002`) is a Gen3.1 VGA sensor and is not this chip.

## Experimental cameras

| Product | Manufacturer | Sensor | Array | Pitch<sup><a href="#1-pitch">[1]</a></sup> | Active area<sup><a href="#2-active-area">[2]</a></sup> | Outputs<sup><a href="#3-outputs">[3]</a></sup> | Interface | jAER class | Status |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| **CDAVIS** | [SensorsINI](https://sensors.ini.ch) / [iniVation](https://inivation.com/) | Color DAVIS | APS 640×480, DVS 320×240 | 10 µm (APS spacing) | 6.40 × 4.80 mm (APS) | DVS, color APS (RGBW), IMU | USB 3.0 (5 Gbps) | `CDAVIS` | Experimental |
| **SciDVS** | [SensorsINI](https://sensors.ini.ch) | Sensitive APS-DVS | 126×112<sup><a href="#4-scidvs-size">[4]</a></sup> | 30 µm | 3.78 × 3.36 mm | DVS, APS | USB 3.0 (5 Gbps, same VID/PID as Davis346 FX3) | `SciDVS` | Experimental |

## Playback only

These classes have no USB device map. They open files.

| Viewer | Array | Pitch set in the class | Used for | jAER class | Status |
| --- | --- | --- | --- | --- | --- |
| Generic VGA DVS | 640×480 | 9 µm (display default) | File playback, including DSEC VGA `events.h5` | `DVS640` | Stable |
| Generic HD DVS | 1280×720 | 5 µm (display default) | File playback | `DVS1280x720SD` | Stable |

Metavision `.raw` EVT3 plays on `PropheseeIMX636HD`. File types for every sensor: [README-file-formats.md](README-file-formats.md).

## Silicon cochleas

Not cameras. They were on the README hardware list because they use the same USB AER path.

| Product | Manufacturer | What it is | Interface | jAER class | Status |
| --- | --- | --- | --- | --- | --- |
| **CochleaAMS1c** | [SensorsINI](https://sensors.ini.ch) / [inilabs](https://inilabs.com/) | Binaural AER cochlea, 64 channels, 8 ganglion cells of two types per channel | USB 2.0 (480 Mbps) | `CochleaAMS1c` | Stable |
| **CochleaLP** | [SensorsINI](https://sensors.ini.ch) | Low-power binaural AER cochlea, 64 channels | USB 3.0 (5 Gbps) | `CochleaLP` | Experimental |

Stereo and multi-camera wrappers (`DVS128StereoPair`, `MultiDAVIS346BCameraChip`, and others) combine several of the cameras above on separate USB interfaces.

<p><small id="1-pitch"><strong>1. Pitch.</strong> Pixel pitch stored on the chip class with <code>setPixelWidthUm</code>. DVS128 sets 40 µm. DAVIS240C and DAVIS346 use 18.5 µm from <code>DavisBaseCamera</code>. DVXplorer sets 9 µm. CDAVIS sets 10 µm and the constructor comment calls that the APS pixel spacing (subpixel). EVK4 HD, SilkyEvCam HD, and SilkyEvCam HD Lite set 5 µm on <code>PropheseeIMX636HD</code>. DELTA01 and DELTA10 set 9 µm. SciDVS sets 30 µm, which overrides the 18.5 µm inherited from <code>DavisBaseCamera</code>. Playback viewers set 9 µm and 5 µm only so the display scale has a number.</small></p>

<p><small id="2-active-area"><strong>2. Active area.</strong> <code>pixels × pitch</code>, in millimetres, from the pitch cell. This is the photosensitive array, not a package drawing (no optical black, scribe, or pads). CDAVIS is the APS array at 10 µm. The DVS array is 320×240; the class does not set a separate DVS pitch.</small></p>

<p><small id="3-outputs"><strong>3. Outputs.</strong> What that jAER chip class decodes. DVS is polarity events. APS is frames. IMU is inertial samples on the DAVIS and DVXplorer path. Color is a CFA on the APS (RGBG on <code>Davis346redColor</code>, RGBW on <code>CDAVIS</code>). EVK4 HD, SilkyEvCam HD, SilkyEvCam HD Lite, and the NRV cameras are event-only (<code>EventOnlyChipDisplay</code>). Their chip descriptions do not mention frames or IMU, so those cells stay DVS. EVT3 is the wire format for EVK4 HD, SilkyEvCam HD (IMX636), and SilkyEvCam HD Lite (IMX646) (<a href="../src/prophesee/README.md">Prophesee notes</a>).</small></p>

<p><small id="4-scidvs-size"><strong>4. SciDVS size.</strong> FPGA DVS geometry is 126×112 (<code>matchesSciDVSFpgaGeometry</code>: <code>dvsSizeX == 126</code> and <code>dvsSizeY == 112</code>). The class description says the same. <code>WIDTH_PIXELS</code> / <code>HEIGHT_PIXELS</code> are still 112 and 126, so the AEChip canvas is the other way around from the FPGA registers.</small></p>

## Open columns

These are not filled here. The chip classes and the two driver READMEs do not state them. Leave a cell `—` until a datasheet, paper, or measurement is cited.

- Latency, refractory time, contrast threshold range
- Dynamic range, fill factor, photoreceptor bandwidth
- Power, maximum event rate, timestamp tick
- Lens mount and whether an IMU is on the board when the chip class does not decode one (EVK4 HD, SilkyEvCam HD, SilkyEvCam HD Lite, DELTA01, DELTA10)

FOV from pitch, array, and focal length: [SensorsINI/lensFOV](https://github.com/SensorsINI/lensFOV).

## How to update

1. Bump **Last reviewed**.
2. Add a row when a device PR adds an `AEChip` ([adding a device](README-adding-devices.md)).
3. Take array size from `setSizeX` / `setSizeY` (or the `WIDTH` / `HEIGHT` constants those calls use).
4. Take pitch from `setPixelWidthUm` when the class sets it. If only the `@Description` states a pitch, say so in footnote 1.
5. Recompute active area from that pitch. Do not copy a die size from memory.
6. Status is the class `@DevelopmentStatus` (`Stable` or `Experimental`).
