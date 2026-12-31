# jAER 3 — Event processing pipeline

This document summarizes how live sensor data and recorded files move through **jAER 3** (`jaer3` / `master` after the PacketBundle refactor): from USB capture, through typed packets and `EventFilter`s, to OpenGL display and optional AEDAT-4 recording.

The central idea in jAER 3 is that one **timeslice** is a [`PacketBundle`](../src/net/sf/jaer/event/PacketBundle.java): an ordered list of homogeneous [`TypedDataPacket`](../src/net/sf/jaer/event/TypedDataPacket.java)s ([`EventPacket`](../src/net/sf/jaer/event/EventPacket.java) for polarity, [`FramePacket`](../src/net/sf/jaer/event/FramePacket.java) for APS frames, [`ImuPacket`](../src/net/sf/jaer/event/ImuPacket.java) for IMU) rather than one mixed [`ApsDvsEventPacket`](../src/net/sf/jaer/event/ApsDvsEventPacket.java), where every event also carried APS and IMU fields.

Capture writes fields into reused [`BasicEvent`](../src/net/sf/jaer/event/BasicEvent.java) objects. On that path, memory is copied only when a reused packet must grow ([`EventPacket.allocate`](../src/net/sf/jaer/event/EventPacket.java) / `enlargeCapacity`): that copies the reference array and fills the new slots in order with new events, so those objects tend to land in contiguous heap memory. Filters drop events by setting `filteredOut`. The same packets are used for filtering, rendering, and recording. jAER uses compact object headers, so each event is an 8-byte header plus its fields.

Event filtering is also simplified: [`EventFilter2D.processTyped`](../src/net/sf/jaer/eventprocessing/EventFilter2D.java) dispatches to [`processPolarity`](../src/net/sf/jaer/eventprocessing/EventFilter2D.java), [`processFrame`](../src/net/sf/jaer/eventprocessing/EventFilter2D.java), or [`processImu`](../src/net/sf/jaer/eventprocessing/EventFilter2D.java) when [`accepts`](../src/net/sf/jaer/eventprocessing/EventFilter2D.java) includes that packet type. Frames arrive cooked as a [`FramePacket`](../src/net/sf/jaer/event/FramePacket.java) (a pixel buffer, not per-pixel address-events). IMU samples arrive cooked as [`IMUSample`](../src/eu/seebetter/ini/chips/davis/imu/IMUSample.java) objects in an [`ImuPacket`](../src/net/sf/jaer/event/ImuPacket.java).

---

## High-level data flow

```mermaid
flowchart LR
  subgraph USB["USB device (FX3 / NRV / …)"]
    EP[Bulk IN endpoint]
  end

  subgraph Capture["AEReader / USBTransferThread"]
    XFER[Overlapped USB transfers]
    PARSE[Translate / demux to PacketBundle]
    WBUF[PacketBundlePool write buffer]
  end

  subgraph View["AEViewer.ViewLoop"]
    ACQ[acquireAvailablePacketBundle]
    EXT[extractBundle legacy fallback]
    FILT[FilterChain.filterBundle]
    REC[recordPacket to AEDAT-4 / AEDAT-2]
    REN[Renderer + ChipCanvas OpenGL]
  end

  EP --> XFER --> PARSE --> WBUF
  WBUF -.swap.-> ACQ --> FILT
  ACQ -.-> EXT -.-> FILT
  FILT --> REC
  FILT --> REN
```

**Primary threads**

| Thread | Role |
|--------|------|
| `USBTransferThread` / `AEReader` | Submits multiple bulk IN transfers; callback parses bytes into the **write** side of a double buffer |
| `AEViewer.ViewLoop` | Game loop: acquire → extract/filter → record → render → pace FPS |
| AWT Event Dispatch (EDT) | UI, menus, bias controls (must not block on USB open/close) |
| JOGL / display | ChipCanvas paints; often driven by `paintFrame` / `repaint` from ViewLoop |

---

## Overlapped USB I/O and double buffering

**Target live path** (migrated chips): USB decode fills a typed
[`PacketBundle`](../src/net/sf/jaer/event/PacketBundle.java) via
[`PacketBundlePool`](../src/net/sf/jaer/event/PacketBundlePool.java);
ViewLoop calls `acquireAvailablePacketBundle()` and **skips**
`extractBundle`. Prefs kill-switches restore raw+extract for validation
(see [usb-live-acquisition-bench.md](usb-live-acquisition-bench.md)).

**Legacy live / file / network path:**
[`AEPacketRawPool`](../src/net/sf/jaer/aemonitor/AEPacketRawPool.java) still
holds packed address+timestamp AEs. [`AEPacketRaw`](../src/net/sf/jaer/aemonitor/AEPacketRaw.java)
and chip `extractPacket` / `extractBundle` remain for AEDAT-2, network AE,
sequencers, playback of AEDAT-2, and unmigrated chips — not deleted.

```mermaid
sequenceDiagram
  participant USB as USBTransferThread
  participant Pool as PacketBundlePool / AEPacketRawPool
  participant VL as AEViewer.ViewLoop

  Note over USB,Pool: Multiple libusb transfers in flight
  loop Overlapped bulk IN
    USB->>USB: transfer complete callback
    USB->>Pool: writeBuffer demux typed PacketBundle and/or raw AE
  end

  VL->>Pool: synchronized swap()
  Note over Pool: swap read and write buffers, clear new write buffer
  VL->>Pool: acquireAvailablePacketBundle or AEPacketRaw
  VL->>VL: filter / log / render (extractBundle only if no HW bundle)
  Note over USB: Continues filling the other buffer
```

| Family | USB typed demux | Pref (under `hardware/`) |
|--------|-----------------|--------------------------|
| Davis FX3 / SciDVS (same PID) | Polarity + Frame + IMU | `DAViSFX3/usbTypedDemux` (RGB color stays legacy) |
| DVXplorer / Mini / Micro | Polarity + IMU (skips live `AEPacketRaw`) | `DVXplorerFX3/usbTypedDemux` |
| NRV | Polarity | `NRV/usbTypedDemux` |
| Prophesee EVK4 | Polarity | `Prophesee/usbTypedDemux` |
| DVS128 libusb FX2 | Polarity + sync special | `CypressFX2DVS128.usbTypedDemux` |

When demux is active on Davis, APS/IMU synthetic AEs are **not** dual-written
into `AEPacketRaw` by default (`DAViSFX3/dualWriteApsImuAe=false`) — the largest
live memory win under APS+DVS. DVXplorer (classic FX3 and Mini/Micro MIPI) skips
filling live `AEPacketRaw` entirely when demux is on (`DVXplorerFX3/usbTypedDemux`).
NRV and Prophesee do the same, and they also skip allocating the raw address and
timestamp arrays (`AEMonitorInterface.allocatesRawEventArrays()`). The empty
`AEPacketRaw` pair remains so the swap lock and `overrunOccuredFlag` stay in one
place. Turning the `usbTypedDemux` pref off allocates and fills those arrays again.

**Overrun:** if the USB thread fills the write slot before ViewLoop swaps, the
pool sets `overrunOccuredFlag` (lost events). The cap is Render events
(`getAEBufferSize()`), including Prophesee. Increase it in USB tuning for
high-rate sensors such as NRV.

---

## ViewLoop processing (one frame)

```mermaid
flowchart TD
  START([ViewLoop iteration]) --> MODE{PlayMode?}

  MODE -->|LIVE / SEQUENCING| HW{HW PacketBundle?}
  HW -->|yes| BUNDLE[cookedBundle = hwBundle]
  HW -->|no / null| RAW[grabInput to AEPacketRaw]
  RAW --> EXT[extractBundle]

  MODE -->|PLAYBACK| PLAY[AEPlayer.getNextPacket]
  PLAY --> EXT2[extractBundle]
  EXT2 --> AEDAT4{AEDAT-4 stream?}
  AEDAT4 -->|yes| APPEND[appendTypedPackets FRME/IMUS]
  AEDAT4 -->|no| FILT
  APPEND --> FILT

  EXT --> FILT
  BUNDLE --> FILT

  FILT[FilterChain.filterBundle] --> STORE[chip.setLastBundle / setLastData]
  STORE --> LOG{Logging?}
  LOG -->|AEDAT-4| W4[Aedat4FileOutputStream.writeBundle]
  LOG -->|AEDAT-2| W2[AEFileOutputStream.writePacket]
  LOG -->|off| REN
  W4 --> REN
  W2 --> REN
  REN[renderBundle DavisRenderer / ChipCanvas] --> PACE[FrameRater / sleep]
  PACE --> START
```

Relevant code: `AEViewer.ViewLoop.run()` in
[`AEViewer.java`](../src/net/sf/jaer/graphics/AEViewer.java).

---

## Typed packets and PacketBundle

```mermaid
classDiagram
  class PacketBundle {
    +List~TypedDataPacket~ packets
    +AEPacketRaw rawPacket
    +getNumPolarityEvents()
    +getFirstFramePacket()
  }
  class TypedDataPacket {
    <<interface>>
    +getPacketType()
    +getSize()
  }
  class EventPacket {
    POLARITY / EAR / etc
  }
  class FramePacket {
    FRAME
  }
  class ImuPacket {
    IMU
  }
  PacketBundle --> TypedDataPacket
  TypedDataPacket <|.. EventPacket
  TypedDataPacket <|.. FramePacket
  TypedDataPacket <|.. ImuPacket
```

One ViewLoop timeslice may contain several packets in time order, e.g.
`POLARITY` → `IMU` → `POLARITY` → `FRAME`. Filters and renderers consume the
bundle as a unit.

---

## EventFilters (`FilterChain`)

[`FilterChain.filterBundle`](../src/net/sf/jaer/eventprocessing/FilterChain.java)
walks each typed packet through every **enabled** filter. Each
[`EventFilter2D`](../src/net/sf/jaer/eventprocessing/EventFilter2D.java) declares
`accepts(PacketType)`:

- Polarity denoisers typically accept `POLARITY` only — frames and IMU pass
  through unchanged.
- Filters that want IMU or frames opt in via `accepts`.

```mermaid
flowchart LR
  IN[PacketBundle in] --> P1[Typed packet 1]
  IN --> P2[Typed packet 2]
  IN --> Pn[more packets]

  subgraph Chain["FilterChain (enabled filters in order)"]
    F1[Filter A processTyped]
    F2[Filter B processTyped]
    F3[Filter C processTyped]
  end

  P1 --> F1 --> F2 --> F3 --> OUT1[out packet 1]
  P2 --> F1 --> F2 --> F3 --> OUT2[out packet 2]

  OUT1 --> OUT[PacketBundle out]
  OUT2 --> OUT
```

Legacy path: `filterPacket(EventPacket)` still exists for older call sites and
`FILTER_INPUT` mode; live ViewLoop prefers `filterBundle`.

### Acquisition cycle

`FilterChain.ProcessingMode.ACQUISITION` (Filter menu / preferences: “Process on
acquisition cycle”) is the low-latency path. It is not the diagram above.

On each USB callback, while the raw-pool lock is held:

1. Mark the write-buffer size, then append this URB.
2. `PacketSuffix` builds a view of only the new events (same `BasicEvent`
   objects, so `filteredOut` stays on the pool the display renders).
3. `filterBundle` / `processTyped` runs on that suffix. Playback, network, and
   `FILTER_INPUT` still filter on ViewLoop.
4. If recording, a deep copy is offered to `AcquisitionRecordQueue`. The USB
   thread does not wait on disk. A full queue increments `recDrop` on the
   status line and drops that slice. The writer drains before the file is closed.
5. ViewLoop does not filter or record again. Adaptive render skip stays allowed
   while filters are enabled. If a GL paint is already in progress, that frame
   is skipped. When “Show acquisition cycle overlay” is on, a white label under
   the chip reads “Low-latency mode”. With a filter enabled it adds the mean ± std
   gap between filter-chain runs over the last 100 packets, in seconds, and the
   rate {@code 1/mean}; otherwise it asks you to enable filters. That preference also
   gates the timing samples. The same line is logged at INFO, 0.1 Hz, for one
   minute after the mode is enabled and for one minute after the first sample.

Observed USB cycle intervals (the overlay gap) on live cameras:

| Device | Cycle interval | Notes |
| --- | --- | --- |
| Davis346 | 125 µs to 1 ms | Early-packet timer setting 1–8 |
| EVK4 | 4 ms to 16 ms | Depends on data rate |
| NRV | 12 ms down to a few hundred µs | Depends on data rate |

These intervals depend only weakly on the USB host buffer size and the number of buffers.

Rendering mode only checks the flag and returns; it does not snapshot packets.
Demux-off (Davis RGB, FX2 USBIO, the typed-demux kill switch) copies the new
raw suffix, labels a stereo eye bit on that copy, then `extractBundle` under
the extractor lock. When both a typed suffix and a raw suffix exist, only the
typed suffix is filtered.

---

## Rendering / OpenGL

After filtering:

1. `chip.setLastBundle(cookedBundle)` / `setLastData(polarity packet)`.
2. `renderBundle` → chip renderer (`DavisRenderer`, etc.) updates event maps /
   frame textures from typed packets.
3. `ChipCanvas.paintFrame()` or `repaint()` draws via JOGL. See
   [active-vs-passive-rendering.md](active-vs-passive-rendering.md).

Rendering can be **skipped** adaptively under load (`packetLevelRenderSkipping`)
when no filters need every packet and AVI sync recording is not active; recording
of raw data can still occur on the skip path. **Live** ARS skips pixmap packets.
**Forward AEDAT-4 playback** instead packs every `(skip+1)`th polarity event in
`extractPolarity` (View → Adaptive render skipping, Ctrl+Shift+A). Reverse
playback uses every event. Starting a data recording turns ARS **on** if it was off
(not persisted) and boosts skip to max so ViewLoop keeps draining USB while
LZ4/write runs; the recording overlay shows `ARS auto skip n/max`.
The previous ARS on/off state is restored when recording stops.

A minimized window (`Frame.ICONIFIED`; the frame stays `isVisible()`) skips
chip pixmap updates and `paintFrame()`. Acquisition, filters, recording, UDP,
ROS2/Foxglove, and DNN shared memory keep running — they do not read the chip
view. Rendering stays on while minimized when OpenCV output is publishing that
view (Auto or RenderedPixmap, and `skipChipRendering` is off) or when AVI
capture is active. Restoring the window resumes rendering on the next view
iteration.

---

## Saving to AEDAT-4

When recording is enabled in LIVE (or playback with recording), ViewLoop calls
`recordPacket` each slice:

```mermaid
flowchart TD
  B[chip.getLastBundle] --> W[Aedat4FileOutputStream.writeBundle]
  W --> POL{PacketType?}
  POL -->|POLARITY| EVTS[FlatBuffers EVTS packet]
  POL -->|FRAME| FRME[FlatBuffers FRME packet]
  POL -->|IMU| IMUS[FlatBuffers IMUS packet]
  EVTS --> COMP[LZ4 / ZSTD / NONE per prefs]
  FRME --> COMP
  IMUS --> COMP
  COMP --> FILE[.aedat4 file + FileDataTable on close]
```

- Default recording format can be AEDAT-4; compression is chosen in preferences
  (`Aedat4Compression`).
- **Synchronized** recording (2+ **LIVE** viewers, AEDAT-4): one file; each live
  viewer writes its `PacketBundle` onto a camera track (EVTS + frames + IMU).
  Idle **WAITING** windows are not muxed. AEDAT-2/AEDZ sync still uses per-file
  `.aeidx`.
- On close, the writer logs an estimate such as
  `compressed to XX% of raw (payload … → …)` comparing uncompressed FlatBuffer
  payloads to compressed sizes.
- AEDAT-2 path still writes reconstructed or raw `AEPacketRaw` via
  `AEFileOutputStream`.

### Timeshift while recording

While one viewer is writing its own AEDAT-4 file (not AEDAT-2/AEDZ, and not a
synchronized multi-camera mux), a position scrubber stays under the canvas.
The sparkline is a 1-second activity histogram. The view is still the camera
until you scrub behind the live edge or jog backward.

That timeshift stays in `PlayMode.LIVE`. The record path (acquire, filter,
`writeBundle`) moves off the view thread: a `LiveRecordPump` in rendering mode,
or the existing USB acquisition thread in acquisition mode. The view thread
reads a second channel on the growing file. It does not filter again and it
does not write the file. **Back to live** closes only that reader and shows
the camera again. The writer stays open. Pause, step, and the slider pause the
reader only.

The FileDataTable is still written only in `Aedat4FileOutputStream.close`
(`dataTablePosition` stays at the pending sentinel until then). A table that
fits in one FlatBuffer is one compressed `FTAB`. A longer table is an
uncompressed `FTCH` directory at `dataTablePosition`, then one compressed
`FTAB` chunk per 8 million rows after that directory. Seek uses an in-memory
catalog of the same row fields, published after each packet write. Polarity
rows close every 100 ms of event time, so the live tail can lag the camera by
that much. Frames and IMU appear as they are written. Playing into the live
edge waits for the next catalog row. The first version
plays the current cassette only; a VCR roll rebinds the reader to the new file.
Toolbar labels: the scrubber is visible for the whole recording; **Back to live**
appears beside **Stop recording** only while timeshift playback is on. The
advanced playback panel stays closed. CountDuration, ConstantCount, and
AreaEventCount stay available from View → Accumulation method.
**i**, **o**, and **m** set IN, OUT, and markers while the recording is open,
including while the view is still the camera. Clear removes them. They are
stored in the same mark sidecar playback uses, and follow a renamed file.

**Playback** of AEDAT-4 uses a **sparse packet index** (file offsets + time
bounds + event counts), not a full per-event RAM dump. Polarity is decoded
on demand for the current timeslice; FRME/IMUS are injected via
`appendTypedPackets`.

Muxed multi-camera AEDAT-4: each selected EVTS stream is bound to the first
open AEViewer whose AEChip matches. USB serial / bus-addr is used only when
two streams are the same chip. Unmatched windows are reused (chip switched);
new windows open only if needed. Soft cap is 8 viewers unless the file has
more cameras (`Aedat4PlaybackAssignment`).

### Multi-device AEChip

A `MultiDeviceChip` plays every EVTS stream in that one viewer. It does not
open a window per camera. Events keep each camera's `x,y`;
`BasicEvent.source` is the slot. The canvas tiles the cameras for display.
Recording writes one native track per vision slot (file `x` and the timestamp
before the slot offset). One viewer per stream remains the default for every
other chip. Declare a rig by subclassing `MultiDeviceChip` and calling
`addSlot`. `FlyBox2Cam` is that rig for the fly box: NRV
(`NRVS5KRC1S`) images the yz plane and Prophesee EVK4
(`PropheseeIMX636HD`) images the xy plane. See
`net.sf.jaer.chip.multidevice`.

---

## Sources of input (PlayMode)

| Mode | Input path |
|------|------------|
| `LIVE` | USB `acquireAvailablePacketBundle` or raw acquire + extract |
| `PLAYBACK` | `AEPlayer` → `AEFileInputStream` / `Aedat4FileInputStream` |
| `FILTER_INPUT` | Feedback from filters generating events |
| `REMOTE` / sockets | Network AE streams |
| `SEQUENCING` | Hardware sequencer |

File open pauses live acquisition and suppresses USB reopen on the EDT so
ViewLoop does not fight the open dialog (`beginFilePlaybackOpen` /
`suppressHardwareOpen`).

---

## Mental model (ASCII)

```
  Sensor ──USB bulk──► [XFER][XFER][XFER]  (USBTransferThread)
                              │
                              ▼
                     AEPacketRawPool write[]
                              │  swap()
                     AEPacketRawPool read[]  ◄── ViewLoop
                              │
                     PacketBundle (typed)
                              │
                     FilterChain.filterBundle
                              │
              ┌───────────────┼───────────────┐
              ▼               ▼               ▼
           Renderer      AEDAT-4 log      Network/AVI/…
           OpenGL
```

---

## USB VID/PID and AEChip auto-offer

Libusb factories register `(VID, PID) → HardwareInterface` classes in
[`UsbHardwareRegistry`](../src/net/sf/jaer/hardwareinterface/usb/UsbHardwareRegistry.java)
(the shared lookup; see [README-usb.md](README-usb.md#vidpid-mapping-source-of-truth)
for which factory writes each pair).
AEChip classes may optionally declare the same IDs with `@UsbDevices` /
`@UsbDevice` (inherited), for example on `DavisBaseCamera` or a unique camera
class such as `NRVS5KRC1S`.

When a single USB device is available and the viewer has no open interface
(startup or hot-plug),
[`LiveDeviceChipDetector`](../src/net/sf/jaer/hardwareinterface/usb/LiveDeviceChipDetector.java)
matches that device against the AEChip menu. AEViewer then:

- if a **Remember this selection** mapping exists for `{vid:pid.HardwareType}`
  and is still a valid match, applies that AEChip silently;
- binds without prompting if the current chip is the **sole** VID/PID match;
- switches automatically when exactly one menu chip matches but differs from current;
- keeps the current AEChip when it already matches the VID/PID (session restore /
  startup autobind) even if several Davis variants share the PID;
- offers a chooser (OK / Remember this selection / Cancel) only when several chips
  share the PID **and** the current AEChip cannot drive the device (Davis346 red
  vs blue vs experimental SciDVS; firmware cannot distinguish SciDVS, so it is
  listed rather than probed over USB):
  - **OK** uses the choice now and as the dialog default next time (still prompts);
  - **Remember this selection** also auto-opens that AEChip when the device is found;
- choosing an AEChip from the **AEChip menu** clears Remember mappings so a different
  camera is not forced to the old variant;

Prefs keys omit USB bus/addr (the host reassigns the device address on every
enumeration, so an address-qualified key misses on the next startup):
- `AEViewer.liveChipOffer.chip.<vid:pid>.<HardwareType>` → Remember auto-open FQCN
- `AEViewer.liveChipOffer.default.<vid:pid>.<HardwareType>` → last OK/Remember dialog default FQCN

To support a new camera chip, register its VID/PID in the appropriate
hardware-interface factory (which also updates the registry) and annotate the
AEChip:

```java
@UsbDevices({
    @UsbDevice(vid = MyHardwareInterface.VID, pid = MyHardwareInterface.PID)
})
public class MyCamera extends AETemporalConstastRetina { ... }
```

Generic playback-only chips (e.g. `DVS640`) omit `@UsbDevices` and are ignored
by live matching.

Live USB `open()` / config runs **one camera at a time** across AEViewers
(see [README-usb.md](README-usb.md#open-config-close-abandon)). Bind can still
happen in parallel.

---

## Hardware Configuration Save / Load

Biasgen **Hardware Configuration → Save / Save settings as…** exports the chip
preferences node `/jaer/chips/<ChipSimpleName>` (see
[`Biasgen.exportPreferences`](../src/net/sf/jaer/biasgen/Biasgen.java)).

First-use UX flags on that node are **not** written into the XML:

- `defaultPreferencesWereLoaded`
- `firstHardwareUseHandled`

Those keys stay local so a saved/shared settings file does not suppress the
first-use load / Hardware Configuration offer for other users. Remembered live
chip mappings (`AEViewer.liveChipOffer.chip.*`) live under `/jaer/AEViewer` and
are outside Biasgen export entirely.

Shipped defaults under [`deviceSettings/`](../deviceSettings/) use the same
`/jaer/chips/<Chip>` tree (not legacy Java package paths).

The first settings chooser opens in the factory folder. Save As and filter exports
start in personal folders. The two windows have separate Recent files/folders
menus with factory and personal shortcuts. See [Personal settings and recordings](README-user-files.md)
for paths, the write audit and upgrade checks.

**Load** warns if the XML preference node does not match the current AEChip
(prefs import follows the path in the file, so a mismatch usually does not
update the active chip). The user can cancel or load anyway.

---

## Key classes (quick index)

| Area | Classes |
|------|---------|
| Loop | `AEViewer.ViewLoop`, `AEPlayer` |
| USB | `CypressFX3`, `DAViSFX3HardwareInterface`, `NRVHardwareInterface`, `NRVAEReader`, `USBTransferThread` |
| USB match | `UsbHardwareRegistry`, `LiveDeviceChipDetector`, `@UsbDevices` |
| Buffers | `AEPacketRawPool`, `PacketBundlePool`, `AEPacketRaw` |
| Typed data | `PacketBundle`, `PacketType`, `FramePacket`, `ImuPacket`, `EventPacket` |
| Extract | `EventExtractor2D.extractBundle`, `DavisUsbPacketBundleBuilder` |
| Filters | `FilterChain`, `EventFilter2D` |
| Render | `AEChipRenderer`, `DavisRenderer`, `ChipCanvas` |
| Files | `Aedat4FileOutputStream`, `Aedat4FileInputStream`, `AEFileOutputStream` |

---

## Related docs

- [README-usb.md](README-usb.md) — USB enumeration, Interface menu, EDT rules, per-camera libusb quirks.
- [README-adding-devices.md](README-adding-devices.md) — fork, subclass, and the hardware test plan for a new-device pull request.
- [README-frame-cameras.md](README-frame-cameras.md) — OpenCV / UVC webcams as RGB `FramePacket` sources and AEDAT-4 FRME.
- [CDAVIS_GPU_DEMOSAIC.md](CDAVIS_GPU_DEMOSAIC.md) — GPU demosaic / color display path (orthogonal to PacketBundle).
- [README-cursor-jaer-rules-setup.md](README-cursor-jaer-rules-setup.md) — Cursor Agent loads this file via `AGENTS.md` and `.cursor/rules/jaer3-architecture.mdc`.
