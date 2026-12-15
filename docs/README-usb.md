# USB cameras, libusb, and the Interface menu

How jAER finds USB cameras, what must not run on the Swing EDT, how open/close
is sequenced, and **per-device libusb quirks**. Live USB is used on Windows
(WinUSB via usb4java), Linux, and macOS. Native `LibUsb.controlTransfer` /
`LibUsb.bulkTransfer` timeouts are often **not honored on Windows WinUSB**: a
500 ms timeout can block forever. Linux and macOS are more reliable.

Related: [usb-live-acquisition-bench.md](usb-live-acquisition-bench.md)
(FIFO / typed demux), [WIP-USBIO-purge.md](WIP-USBIO-purge.md) (Thesycon USBIO
is not registered), [src/prophesee/README.md](../src/prophesee/README.md),
[src/nrv/README.md](../src/nrv/README.md).

Headless source contracts (no hardware): after `ant compile`,

```text
java -cp build/classes;jars/*;lib/* net.sf.jaer.hardwareinterface.usb.UsbEnumerationSafetyDemo
```

On Linux/macOS use `:` instead of `;` in the classpath.

Session USB logs: `%TEMP%\jaer\jAER-0.log` (`conf/Logging.properties`).

---

## Factories and enumeration

[`HardwareInterfaceFactory`](../src/net/sf/jaer/hardwareinterface/HardwareInterfaceFactory.java)
is a singleton. Registered factories (`HardwareInterfaceFactory.factories`):

| Factory | Typical cameras |
|---------|-----------------|
| `LibUsbHardwareInterfaceFactory` | DVS128 / other Cypress FX2 libusb |
| `LibUsb3HardwareInterfaceFactory` | DAVIS346, SciDVS (same PID), DVXplorer FX3 vs Mini/Micro CX3 (`bcdDevice`), Cochlea FX3 |
| `NRVHardwareInterfaceFactory` | NRV DELTA01 FX20/CX3 |
| `PropheseeHardwareInterfaceFactory` | EVK4 HD |
| `UDPInterfaceFactory` | UDP AE |

Thesycon USBIO factories are **not** in this list.
`eDVS128_InterfaceFactory` and `SpiNNaker_InterfaceFactory` are currently
unregistered (sources remain). `OpalKellyFX3Factory` (OKAERTool on XEM6310 /
XEM7310) is registered; OpalKelly
needs FrontPanel `okjFrontPanel.jar` on the classpath and, in `jars/`
(`java.library.path`), the matching native libraries. Windows x64 requires
`okjFrontPanel.dll` and its dependency `okFrontPanel.dll`; Linux requires
`libokjFrontPanel.so`. The JVM and native libraries must match the host
architecture. If the native library cannot be loaded, the factory reports no
devices. On open, a dialog asks for a compatible OKAERTool `.bit` file matching
the board; obtain this separately for the FPGA design and board in use.

When an OKAERTool is open, **HW Configuration** provides input port A/B/C
selection and IDLE, MONITOR and PASS modes. The tool opens in IDLE with no
inputs selected; choose at least one input before applying MONITOR or PASS.
IDLE also allows no inputs. Apply restarts MONITOR when the
selection changes. MONITOR resets the OKAERTool capture counter; with multiple
inputs, raw addresses retain their two port-identification bits. The selected
chip's extractor must support those bits to distinguish ports in its display.
The configuration chooser sends the Cascade NAS JSON configuration file to the
selected CONF port, together with the existing PDM/I2S defaults, and leaves the
tool in IDLE. It is not a generic configuration-file loader for other devices.
If the chip also has its own configuration, its usual window remains available.
SEQUENCER is not implemented: the current FPGA protocol does not report when
the output FIFO and AER handshake have finished.
Changes to the OKAERTool USB block size during MONITOR are stored for the next
MONITOR start; USB Tuning shows both requested and active values.

`buildInterfaceList()` walks every factory. It is expensive. The Interface menu
uses `getCachedNumInterfacesAvailable()` / `getInterface(n)` on the **last
completed scan snapshot**. Those reads are **not** synchronized with the scan:
a hung Windows `LibUsb.getDeviceList` after NRV unplug used to freeze Swing
because the menu waited on the same factory monitor. **Refresh** still
enumerates off the EDT (`getNumInterfacesAvailable()`). WAITING kicks
`requestBackgroundScan()` so ViewLoop does not sit inside `getDeviceList`.

`usbEnumerationDirty` plus [`LibUsbHotplug`](../src/net/sf/jaer/hardwareinterface/usb/LibUsbHotplug.java)
avoid a full `getDeviceList` on every poll when hotplug is supported (Linux/macOS).
libusb in bundled libusb 1.0.22 has no hotplug, so WAITING uses
[`WindowsUsbPollSchedule`](../src/net/sf/jaer/hardwareinterface/usb/WindowsUsbPollSchedule.java):
scan every **1 s** for the first minute after startup, WAITING window focus, or any
enumerated-device change (plug/unplug), then every **3 s** for 10 minutes, then
every **15 s**. A device-list change or AEViewer focus **while WAITING** restarts
that decay and kicks an immediate `requestBackgroundScan` (ViewLoop is interrupted
so bind can follow). Focus during PLAYBACK does not scan. A second focus does not
interrupt an in-flight `jaer-usb-scan`. Phase changes are logged at INFO. USB
enumeration stays off the EDT.

Unplugging one DVS128 of a FlyEye pair must not
`LibUsb.controlTransfer` / `LibUsb.close` while the other camera’s
`USBTransferThread` is still in `handleEventsTimeout` (shared default libusb
context). That sequence asserts `poll_windows.c` `fd != NULL` in
`libusb4java.dll`. STALL/ERROR sets `inEndpointLost`; disable-IN skips the
vendor request; pair `close()` stops both readers first and abandons the
unplugged handle.

WAITING must **not** `getDeviceList` while another viewer holds
`USB_OPEN_SERIAL_LOCK` (native open+config). Concurrent `getDeviceList` during
EVK4 ISSD bulk times out (`LIBUSB_ERROR_TIMEOUT` on `0x79`, jAER 10:14:08) and
stalls NRV I2C `applySettings`. `requestBackgroundScan` skips when
`noteUsbNativeOpenBegin` is in effect; the open worker
`awaitBackgroundScanIdle(2000)` before `open()`.

FX2 and FX3 factories list devices by **VID/PID from `LibUsb.getDeviceDescriptor`
only**. They must not `LibUsb.open` during scan: opening while another handle is
live races on Windows (`LIBUSB_ERROR_ACCESS` / WinUSB hang on the EDT).

Hardware `toString()` must not open USB. Unopened labels use
[`UsbIds.unopenedLabel`](../src/net/sf/jaer/hardwareinterface/usb/UsbIds.java)
(VID/PID, bus/address).

---

## VID/PID mapping (source of truth)

**Runtime table:**
[`UsbHardwareRegistry`](../src/net/sf/jaer/hardwareinterface/usb/UsbHardwareRegistry.java)
is the single shared map `(VID, PID) → HardwareInterface` class. Lookups go
through `UsbHardwareRegistry.interfaceClassFor` /
`HardwareInterfaceFactory.interfaceClassForUsb`. WinUSB-driver hints also use
`UsbHardwareRegistry.isSupported`.

**No driver at all (Windows error 28):** libusb's WinUSB backend does not list a
device that has no driver, so the Interface menu stays empty and
`WinUsbDriverHelp` (which runs on `LIBUSB_ERROR_NOT_SUPPORTED` during open)
never runs. Device Manager shows the camera under Other devices — a DELTA10
FX20 is **EZ-USB FX20**, instance `USB\VID_04B4&PID_00F0\...`,
`ConfigManagerErrorCode` 28. After the startup USB scan,
`WindowsDriverlessUsb` asks Windows PnP for present USB devices in that state
whose VID/PID is already in the registry, then shows the Zadig WinUSB dialog
once (`WinUsbDriverHelp.maybeShowDriverlessDialog`). The check repeats every
20 s until that dialog is shown, so a camera plugged in after launch is still
caught. Skip with `-Djaer.skip.winusb.probe=true`.

**Who fills it:** each libusb factory constructor, via `addDeviceToMap(vid, pid,
cls)`. That call also stores the pair in the factory’s private
`vidPidToClassMap` (used to **construct** the wrapper during scan) and
registers the pair with [`LibUsbHotplug`](../src/net/sf/jaer/hardwareinterface/usb/LibUsbHotplug.java).
The factories that write the registry:

| Factory | Typical `(VID, PID)` |
|---------|----------------------|
| `LibUsb3HardwareInterfaceFactory` | `152a:841a` DAVIS/SciDVS, `152a:841b` DAVIS FX2 PID, `152a:8419` DVXplorer, `152a:841c` Cochlea FX3 |
| `LibUsbHardwareInterfaceFactory` | `152a:8400` DVS128, `152a:8700` Tmpdiff128, `152a:8406` CochleaAMS, `152a:8411` SiLabs PAER, … |
| `NRVHardwareInterfaceFactory` | `04b4:00f0` FX20, `04b4:00f1` CX3 |
| `PropheseeHardwareInterfaceFactory` | `04b4:00f5` EVK4 HD, `31f7:0003` SilkyEvCam HD, `31f7:0004` SilkyEvCam HD Lite |

**Numeric constants** live on the HardwareInterface class (`DAViSFX3HardwareInterface.PID_FX3`,
`PropheseeHardwareInterface.PID_EVK4_HD`, …). Factory `addDeviceToMap` calls
must use those fields, not a second copy of the hex.

To add a live USB camera: put `VID`/`PID_*` on the HardwareInterface, call
`addDeviceToMap` in that device’s factory (this updates the registry), and
annotate matching AEChip classes with `@UsbDevices` using the **same**
constants. Fork, subclass, test plan, and what the pull request must attach:
[README-adding-devices.md](README-adding-devices.md).

**Not this map:** [`@UsbDevices`](../src/net/sf/jaer/UsbDevices.java) /
`@UsbDevice` on AEChip classes is a separate mapping for
[`LiveDeviceChipDetector`](../src/net/sf/jaer/hardwareinterface/usb/LiveDeviceChipDetector.java)
(which AEChip menu entries fit a plugged-in camera). Several chips can share
one PID (Davis346 red vs blue vs SciDVS). Chip auto-offer is described in
[README-jaer3.md](README-jaer3.md#usb-vidpid-and-aechip-auto-offer).

Same PID with a different `bcdDevice` (DVXplorer Mini/Micro type 4 vs classic
FX3 types 1–3) is **not** a second VID/PID registry entry. `getInterface`
reads `bcdDevice` from the descriptor (no `LibUsb.open`) and constructs
`DVXplorerMicroFX3HardwareInterface` or `DVXplorerFX3HardwareInterface`.
AEChips are `DVXplorerMicro` vs `DVXplorer`. Classic Samsung SPI stays on the
FX3 type only. `USBTransferThread` is async bulk IN; it does not run these
`LibUsb.controlTransfer` SPI calls.

Interface menu and Welcome overlay labels should name the family from this
VID/PID path (`UsbIds` / registered HI class), not USB string descriptors.

---

## Interface menu, EDT, Welcome overlay

- Skip this viewer's already-open camera with `UsbIds.samePhysicalDevice` (libusb
  bus/address), not product-string equality. Cameras open in **other** AEViewers
  stay listed, disabled, as `… — AEViewer #N`. Welcome overlays use the same
  labels and refresh when a claim changes.
- Menu text: `interfaceMenuLabel` / `UsbIds.unopenedLabel`. Do not call
  `getStringDescriptors()` unless `isOpen()`.
- **None** closes asynchronously: `closeHardwareInterfaceWithTimeout` (3 s
  watcher, thread `jaer-hw-close`).
- **Reset USB interface** detaches every open `USBInterface` (this viewer
  reopens; siblings stay `nullInterface` so they do not autobind mid-reset)
  and closes them on one `jaer-hw-close` thread **before** any
  `LibUsb.resetDevice` / reopen. A leftover AEReader in native USB on the
  shared default libusb context makes the next IN queue fail
  (`LIBUSB_ERROR_NOT_FOUND` / `IllegalStateException`). ViewLoop joins
  `usbBusResetCloser` before `open()`.
- Selection sets `hardwareSwitchInProgress` until bind + `WAITING`. ViewLoop
  must not `openAEMonitor` while the previous HI is nulled and the next chip
  is still being constructed. `interruptViewloop` runs **after** that flag
  clears, and open/close waits ignore it (do not unbind a 1 ms Davis open).
- Libusb factory refresh matches devices by bus/addr (`UsbIds.mergeLibUsbDeviceScan`).
  `Device.equals` is a new JNI pointer after each `getDeviceList`; treating that
  as removal unrefs a LIVE CypressFX3/Prophesee handle and starts a
  drop → map-autobind loop (Prophesee ISSD finish vs AEViewer #1 DVX).
- Selection binds on the EDT (`ensureChipCompatibleWithLiveDevice`). SciDVS shares
  Davis346 VID/PID (`152a:841a` / `841b`); firmware cannot distinguish them, so
  jAER does **not** open USB to read FPGA geometry. SciDVS is a default AEChip
  for that VID/PID and appears in the chooser with Davis346 red/blue. If this
  window's AEChip already matches the VID/PID, keep it (no chooser). Menu labels
  include bus/addr and `— already open` when the handle is claimed but not yet
  on a chip.
- Several plugged cameras: remembered map (tmpdir) plus unused cameras matching
  each restored AEChip (same family only; never leftover-bind EVK4 onto a DVS128
  window). A remembered USB id is ignored when the window's current AEChip does
  not declare it (e.g. DVS128 playback leftover vs a live Davis) so WAITING
  polls do not log skip-chooser / not-binding every second. File → New (and other
  extra AEViewers) stay WAITING until the user
  picks Interface. ViewLoops claim under one lock so two DVX windows do not grab
  the same device. Sole-device auto-bind still requires one viewer. Welcome lists
  Interface-menu labels. Interface radio always binds that viewer (never drops
  the click); a busy sibling `open()` is waited on `USB_OPEN_SERIAL_LOCK`.
- **FlyEye / stereo pair:** Sensor → FlyEye claims **two** unused DVS128 wrappers
  for that one AEViewer (`FlyEyeHardwareInterface`, no `LibUsb.open` in the
  getter). WAITING autobind calls `bindDvs128PairIfAvailable` directly because
  `@UsbDevices` is empty, so a VID/PID match never selects FlyEye. The getter
  does not claim while Interface → None is set or while USB open/close is in
  flight (that claim aborted the open already running). A DVS128 whose
  synchronized `open`/`close` still holds the monitor is skipped.
  [`UsbIds.samePhysicalDevice`](../src/net/sf/jaer/hardwareinterface/usb/UsbIds.java)
  unwraps [`CompositeHardwareInterface`](../src/net/sf/jaer/hardwareinterface/CompositeHardwareInterface.java)
  so both cameras show as taken (`— AEViewer #N`). Empty `@UsbDevices({})` on
  FlyEye so a single DVS128 does not auto-offer FlyEye. A closed or failed
  FlyEye pair is dropped (not ACCESS-retried); `nullInterface` stays false so
  WAITING can claim the current two DVS128s after an unplug, a mistaken DVX
  plug, or a second DVS128 arriving. Composite “still plugged” requires
  **every** child in the factory cache. `CypressFX2` wrappers with
  `inEndpointLost` / an abandoned handle are skipped.
- While WAITING with no open hardware, [`ChipCanvas`](../src/net/sf/jaer/graphics/ChipCanvas.java)
  blanks the chip pixmap (`shouldSkipChipDisplay` / `isWelcomeOverlayActive`) so
  leftover APS/DVS is not drawn under the overlay. Interface click / bind shows
  [`Welcome.opening`](../src/net/sf/jaer/Welcome.java) (title plus “Opening …”).

---

## Open, config, close, abandon

Session restore does **not** open USB while windows are still being created.
`JAERViewer.RunningThread` calls
[`SessionCameraOpenCoordinator.beginUiRestore`](../src/net/sf/jaer/hardwareinterface/usb/SessionCameraOpenCoordinator.java)
before any `AEViewer`. After every frame is visible,
`WindowSaver.runAfterQueuedRestores` applies saved bounds, then
`uiRestoreComplete` pre-scans off the EDT and enters **RUNNING**. Session-restored
viewers keep autobind (`autobindOnWaiting`) so a restart rebinds without Interface.
File → New stays WAITING until the user picks a camera.

Interface / Refresh calls `userRequestedOpen` on **that** viewer and always
succeeds. After bind, that viewer **unpauses** (not during PLAYBACK) so ViewLoop
can `openAEMonitor` and show live events; pause leftover from synced playback
used to bind the camera and sit in WAITING forever. Native `open()` waits on
`USB_OPEN_SERIAL_LOCK` if another camera is still in `open()`. A map miss does
not set `nullInterface`.

`AEViewer.openAEMonitor()` uses thread `jaer-aemon-open` and
`USB_OPEN_SERIAL_LOCK`. Bind uses `HARDWARE_CLAIM_LOCK` (chooser is not held).
The per-camera open timeout starts **after** this serializer is acquired.
The next camera waits {@code USB_OPEN_SERIAL_GAP_MS} (1.5 s) after the previous
open+config before its own control transfers (classic DVX FPGA logic 0 / SPI
size 0x0 at 10:54:56). The camera that just opened unlocks immediately and can
go LIVE; first open in the process and later Interface clicks skip the wait.
Skip the wait on ViewLoop stop.
AEReader starts on ViewLoop after PlayMode LIVE. Closing a viewer joins
`aemon.close()` so leftover windows do not get `LIBUSB_ERROR_ACCESS`.

On timeout, unbind that camera and release the serializer. Session autobind
order on WinUSB: **EVK4 first** (`shouldDeferUntilEvk4Open`), then Mini / DVS /
Davis / NRV, then classic FX3 DVX **last** (`shouldDeferClassicDvxOpen`). EVK4
Treuzell ISSD bulk (`0x79`) times out while any other WinUSB device is claimed
even after sibling AEReaders are paused (jAER 13:04). Interface may open any
camera immediately. Classic DVX still skips SPI **IN** size/orientation when
siblings are LIVE (defaults 640×480). SPI **OUT** (opening / default / DVS_RUN)
runs after sibling AEReaders are paused so the sensor produces events. Classic
DVX does not {@code LibUsb.resetDevice} on open/close (that reset took down
sibling cameras on Interface → None). A hung classic SPI unbinds **that**
wrapper only — do not {@code close()} it (same monitor as the stuck native
call). The next camera’s `open()` does **not** join a closer for a **different**
bus/addr (that 20 s wait delayed DVS128 after a hung DVX).

Session trace: `${java.io.tmpdir}/jaer/usb-open-trace.log` (`UsbOpenTrace`).

ViewLoop waits:

| Device | Wait |
|--------|------|
| Cypress FX2/FX3, DVX, NRV, … | 25 s (`HARDWARE_OPEN_WAIT_MS`) after serializer |
| Prophesee EVK4 | 45 s (`HARDWARE_OPEN_WAIT_PROPHESEE_MS`) — ISSD / Treuzell bulk |

On timeout or Interface change: `unbindAbandonedHardware`.
Do **not** call `close()` on a hung synchronized `open()` (that waits on the same
monitor as the stuck native transfer). `LIBUSB_ERROR_ACCESS` after an Interface
select of a still-enumerated **single** device is retried at most twice
(sibling close may still hold WinUSB). A `FlyEyeHardwareInterface` is not
retried: drop the pair and leave `nullInterface` false so the next WAITING
poll can claim whatever DVS128s are on the bus. ISSD `LIBUSB_ERROR_TIMEOUT` is
**not** ACCESS: it stops and sets `nullInterface` so WAITING does not loop
every 2 s (EVK4 after Interface → None). Permanent `nullInterface` stays for a
ghost device, ISSD failure, or Interface → None. None aborts an in-flight
Prophesee open and will not reopen a closed wrapper.

`sendConfiguration` / DVX `dvxConfig` runs on **the same opener thread** after
`open()` returns, **before** PlayMode LIVE. There is no parallel `jaer-send-biases`
thread.

EVK4 ISSD Treuzell bulk (`Evk4BoardCommand`, first `0x79` firmware read) times
out on WinUSB while another camera is already claimed, even with sibling
`USBTransferThread`s paused out of `handleEventsTimeout` (claim succeeds; jAER
12:46:45 pause, 13:04 still timeout). Session restore therefore opens EVK4
**before** other autobind cameras. The opener also pauses sibling event
acquisition whenever any sibling loop is live (classic DVX SPI OUT as well as
ISSD), **clears the pause flag**, then resumes those AEReaders (resuming while
the flag was still set deadlocked Davis `enable IN` for 20 s and held
`USB_OPEN_SERIAL_LOCK`, so classic DVX never left defer; jAER 12:59:51).
Prophesee `acquireAvailableEventsFromDriver` honors that pause. Without the
check, EVK4 ViewLoop restarted bulk IN during an NRV open and the FX20 dropped
off the bus (`04b4:00f0` hotplug remove, then reconnect; 9 Nov 2026 17:26:38).
An EVK4 open does **not** pause a live NRV and does not write `MODE_SELECT`.
`MODE_SELECT` 0 then 1 after the URBs were already queued still left FX20 bulk
IN at 0 completions (17:37:11). Close, playback pause, and FIFO replace still
stand the sensor down so the reader can join.
Stopping one sibling `USBTransferThread` on the shared libusb context empties
other cameras' URBs (`LIBUSB_TRANSFER_ERROR`); that must not `close()` the live
camera (Davis dropped while opening EVK4, jAER 14:58:42). A failed firmware
handshake does not run ISSD Stop/Destroy on `releasePartialOpen`.
Interface-selected EVK4 while others are already LIVE may still time out on
WinUSB; open EVK4 first or unplug siblings if that happens.

`CypressFX3Biasgen.open()` does not send biases; that is the opener’s job.

FX3 `close()` must stop the AEReader and `setInEndpointEnabled(false)` **while
`isOpen()` is still true**, then set `isOpened = false`. Clearing `isOpened` first
made `setEventAcquisitionEnabled(false)` a no-op; leftover bulk URBs then hung
the next open (None → Davis). `setEventAcquisitionEnabled(false)` itself must
`stopAEReader()` **before** `setInEndpointEnabled(false)`: cutting IN first
truncated in-flight DVX IMU samples and flooded SEVERE `invalid IMU update
sequence` (jAER 19:46:58 window close). `isOpen()` is not synchronized (`volatile isOpened`)
so EDT paint / Interface menu does not wait on a hung USB monitor. CypressFX2
libusb uses the same contract: after a DVS128 unplug, `disableINEndpoint` sets
`inEndpointLost` so acquire does not retry `setEventAcquisitionEnabled` (that
native control transfer hangs on Windows and froze Interface → Refresh).

If the AEReader join times out, **do not** `LibUsb.releaseInterface` /
`LibUsb.close`: that crashed the JVM (`hs_err_pid34924`, `ntdll` AV on
`jaer-hw-close` with two `AEReaderThread`s still in native). Abandon the Java
handle. `CypressFX3-USB-recover` must not start a second `close()` from inside
the synchronized closer.

ViewLoop `openAEMonitor` **joins** the previous `jaer-hw-close` (20 s,
`HARDWARE_CLOSE_JOIN_MS`) only when that closer is the **same physical
device**. Prophesee ISSD stop/destroy often exceeds 3 s; a 3 s join then
opened Davis while EVK4 close was still in Treuzell, and `interruptViewloop`
unbound the Davis wrapper. `interruptViewloop` during that join or the
following `open()` wait is ignored unless ViewLoop is stopping. Interface
switch must not open Prophesee/Davis while the previous close of **that**
camera is still in native USB.

FX2 libusb `close()` already stops acquisition before `isOpened = false`.

Remember-last Cypress serial: no `LibUsb.open` on ViewLoop.

---

## Peculiarities of particular USB interfaces (libusb)

Windows WinUSB: `LibUsb.getStringDescriptor` has **no timeout**. After a rapid
Interface switch, both that API and `controlTransfer(GET_DESCRIPTOR)` can hang
indefinitely. FX3 and Prophesee therefore **do not** read USB strings on open.
[`LibUsbStringDescriptors`](../src/net/sf/jaer/hardwareinterface/usb/LibUsbStringDescriptors.java)
exists for timed GET_DESCRIPTOR (500 ms); FX3/Prophesee skip strings entirely
instead, because the timeout is often ignored on WinUSB.

Vendor `controlTransfer` timeout in Cypress FX3 is 500 ms (`VENDOR_REQUEST_TIMEOUT_MS`).
On Windows it may never return.

Default `CypressFX3.shouldResetUsbDevice()` is **false**. USB reset after open
was a historical workaround for hanging string descriptors and can itself hang
after a rapid switch. `DVXplorerFX3HardwareInterface` still resets **non-CX3**
(classic FX3 DVXplorer, `bcdDevice` type 1–3); Mini/Micro (type 4) do not reset.

### Cypress FX3 DAVIS / SciDVS — VID:PID `152a:841a` (FX3), `152a:841b` (FX2 PID on some boards)

- Factory: `LibUsb3HardwareInterfaceFactory` → `DAViSFX3HardwareInterface`.
  SciDVS shares these PIDs (`SciDVSHardwareInterface` is not registered). Pick
  SciDVS from the AEChip menu or the USB AEChip chooser; do not open the camera
  to fingerprint FPGA geometry.
- Open: skip USB string descriptors; no USB reset (`shouldResetUsbDevice` false).
- After Interface switch, first SPI `controlTransfer` (`getRealClockValues` /
  `adjustHWParam` / `sendConfiguration`) can hang even with a 500 ms timeout.
  The 8 s opener abort unbinds Java-side; the native thread may stay in USB.
- Close: stop AEReader before `isOpened = false`. AEReader join is 3 s; then
  `disableINEndpoint` SPI can still hang if the reader did not stop.
- AEReader `startThread` calls `resetDecodeState()` (DAViS: APS column
  counters, IMU parse, USB and chip `DavisFrameAssembler`). A reused reader
  after reset/cooldown must not resume a half-frame.
- A stable APS signal count well below `W*H` (e.g. ~55k/89960 every EOF) is
  missing ADC words from the FPGA stream, not a host FIFO-stall setting.
  `APS.WaitOnTransferStall` cannot invent samples. Column End `[0 - 0]` on
  RESET is FPGA markers without ADC words or host counters that skipped them.
  Interface → Reset USB does not reset FPGA APS state. After three short
  frames the viewer shows **Davis APS readout stuck** (replug the camera).
- After unplug, Welcome / Interface labels must not call usb4java
  `DeviceDescriptor.idProduct` on a stale wrapper
  (`deviceDescriptorPointer is not initialized` killed ViewLoop, jAER
  5:31:47). `UsbIds.readDeviceDescriptor` never returns an uninitialized
  descriptor; `CypressFX3.toString` and `showWelcomeOverlay` catch
  `RuntimeException`; ViewLoop continues if `grabInput` still throws.
- Do not select the same camera again while `jaer-hw-close` is still running:
  a new `LibUsb.open` can succeed in 1 ms, then the first SPI IN hangs.

### DVXplorer Mini / Micro — VID:PID `152a:8419`, `bcdDevice` type 4, firmware ≥ 10

AEChip `DVXplorerMicro` and HI `DVXplorerMicroFX3HardwareInterface`. Same
factory PID as classic FX3 `DVXplorer`; `getInterface` uses `bcdDevice` high
byte (`DEVICE_TYPE_CX3_MIPI = 4`). Classic SPI is not used on this type.

- Skip vendor `VR_DATA_CLEANUP` (0xC6) on open: native `controlTransfer` did not
  return (timeout unused).
- After claim, wait/retry (2 s) for bulk IN `0x82` and IMU interrupt `0x81`.
  WinUSB SuperSpeed after hotplug can claim iface 0 before those endpoints
  exist (`LIBUSB_ERROR_NOT_FOUND`). If they live on another alt-setting, call
  `LibUsb.setInterfaceAltSetting`. Fail `open()` rather than start AEReader.
- `USBTransferThread.allocateTransfers` throws uncaught
  `IllegalStateException` (`could not submit` / `NOT_FOUND`) and never reaches
  the shutdown callback. `UsbTransferSubmit` installs a handler and joins
  400 ms until URBs are queued. ViewLoop then gets
  `HardwareInterfaceException` → close → WAITING instead of LIVE with a dead
  reader. Later reader death closes the device (`CypressFX3-USB-recover`).
- Skip 8-byte SPI **IN** and `DVS_FLATTEN` **OUT** (`spiConfigReceive` /
  `spiConfigSend`, req 0xBF): size/orientation and DVS_FLATTEN hang on WinUSB.
  Size defaults to **640×480**. After USB IN URBs are queued (`startThread`
  joined), send **8-byte**
  `DVS_RUN`, Hardware Configuration DVS params (`DVS_EFPS_S5K231Y`, contrast,
  global hold/reset), and IMU (`IMU_RUN_*`, BMI160 ODR/range). Firmware 10
  stalls 4-byte `wLength` with `LIBUSB_ERROR_PIPE` (jAER 8:58:38). Do not
  spawn+join that send while holding the CypressFX3 monitor.
- Classic FX3 DVXplorer (types 1–3): session restore opens this camera **last**
  so Mini / DVS / Davis are already LIVE. On WinUSB, classic 4-byte SPI
  (`VR_FPGA_CONFIG` IN or OUT) deadlocks in native `controlTransfer` while
  another `USBTransferThread` is in `handleEvents` (timeout unused). Skip
  that SPI and go LIVE on firmware defaults; sole-camera open still sends
  SPI. Abort of a hung wrapper must not set `nullInterface` if the user
  already bound another camera. USB reset on close/open is off.

### Prophesee EVK4 HD — VID:PID `04b4:00f5` (also SilkyEvCam HD `31f7:0003`, HD Lite `31f7:0004`)

Century Arks SilkyEvCam HD (IMX636) and HD Lite (IMX646) are EVK4-compatible.
HD Lite shares the IMX636 resolution, register map, and board protocol; an
out-of-range bias has little or no effect. Both take the same path below.
The session-restore EVK4-first rule also matches their remembered VID:PID.

The (AI summary) summary of differences: The Sony IMX636 and IMX646 are both HD (1280×720) stacked event-based vision sensors co-developed by Sony and Prophesee—the main difference is speed vs. low-light dynamic range, with the IMX636 built for ultra-low latency (<100 µs at 1,000 lux) and the IMX646 tuned for wider low-light dynamic range (>110 dB down to 30 mlux) at higher pixel latency (<800 µs at 1,000 lux).

- No `LibUsb.getStringDescriptor` on open (serial comes from ISSD).
- Interface menu lists every enumerated VID:PID; it does not claim. “Already
  open” is only another jAER window with `isOpen()`. `LIBUSB_ERROR_NOT_FOUND`
  on `claimInterface` is USB **config 0** (no interface 0), not a busy handle
  (`ACCESS`). After a failed ISSD, set configuration 1 and retry claim (same
  as NRV / CypressFX3).
- After claim, `Imx636Init` + `Evk4BoardCommand.bulkTransfer` (synchronous
  Treuzell). `requestOpenAbort()` cannot cancel an in-flight native
  `LibUsb.bulkTransfer`. ViewLoop waits **45 s** then abandons.
- ISSD first command (`0x79`) is a bulk OUT (5 s timeout). A WAITING sibling
  `getDeviceList` during that write is `LIBUSB_ERROR_TIMEOUT`; AEViewer then
  sets `nullInterface` and shows the device list again (jAER 10:14:08 after
  Interface → None on every other camera). Do not scan USB during native open.
  Session restore opens EVK4 before other cameras so ISSD is not racing a
  claimed sibling WinUSB device.
- Event path is async `USBTransferThread` on bulk IN `0x81`. Control path is
  sync bulk. Both use a **dedicated libusb `Context`** (`PropheseeLibUsb`)
  so ISSD and the 2 MiB event reader do not `handleEvents` on the default
  context shared by Cypress/DVS128 readers (those cameras stalled or
  exceptional-closed during EVK4 open, jAER 12:48).
- Draining a streaming EVK4 to reconfigure FIFO can block for tens
  of seconds and stall 0x81 (`LIBUSB_ERROR_IO`); see
  [usb-live-acquisition-bench.md](usb-live-acquisition-bench.md).
- Linux `LIBUSB_ERROR_ACCESS`: udev permissions or another process; Windows:
  WinUSB (Zadig / Prophesee wdi-simple), not libusb-win32.

### NRV DELTA01 — VID:PID `04b4:00f0` (FX20), `04b4:00f1` (CX3)

- Factory: `NRVHardwareInterfaceFactory` → `NRVHardwareInterface`. Scan is
  VID/PID only; device-list merge is `UsbIds.mergeLibUsbDeviceScan` (same as
  FX3/Prophesee) so a WAITING sibling scan does not unref a LIVE NRV `Device`.
- Linux `LIBUSB_ERROR_ACCESS`: once per session, a dialog shows the
  `sudo tee` commands for `/etc/udev/rules.d/99-jaer-nrv.rules`
  (`04b4:00f0` and `04b4:00f1`, `MODE="0666"`, same tags as the iniVation
  `00f1` line). The shipped iniVation rules file lists `00f1` and not FX20
  `00f0`, so a first DELTA10 plug-in stays `root:root` and libusb returns
  `EACCES`. Unplug and replug after running the commands.
- After Linux hotplug, `LibUsb.open` can succeed while the CX3 is still
  **config 0**; `claimInterface(0)` then returns `LIBUSB_ERROR_NOT_FOUND`.
  `acquireDevice` sets configuration 1 (same as Cypress FX3) and retries for 2 s.
  A failed open closes the libusb handle so the next try is not a second open
  on a leaked handle.
- Do not `open()` from `NRVConfig.setHardwareInterface` (EDT bind). I2C apply is
  `sendConfiguration` on `jaer-aemon-open` after `open()`.
- `setAeChipClass` must not unregister `LibUsbHotplug` (`cleanup()` is reused
  for chip switch). Without the listener, WAITING stays deaf to ARRIVED/LEFT.
- Open does **not** call `LibUsb.getStringDescriptor` (no timeout on WinUSB;
  same hang as FX3/Prophesee). Labels use type name plus bus/addr.
- Unplug `markUsbDisconnected` starts `NRV-USB-disconnect` and calls `close()`
  **without** holding the HI monitor for the whole teardown (that blocked
  synchronized `open()` / ViewLoop).
- Async bulk readout like Prophesee (`USBTransferThread`). I2C via vendor
  requests `0xBA` / `0xAB`. Exceptional AEReader shutdown must
  `closeHostOffReaderThread` (same as FX2/FX3): a dead reader that does not
  `close()` leaves LIVE with no events.
- `USBTransferThread` resubmits while the S5KRC1S fills bulk IN, so a 3 s join
  times out and `abandonNativeHandle` leaves WinUSB claimed
  (`LIBUSB_ERROR_ACCESS` on playback→LIVE / FIFO change). Stop the sensor
  first: I2C `MODE_SELECT_r` (`0x0100`) = 0, join, then = 1 after new URBs
  are queued (same pattern as EVK4 ISSD stop and Mini/Micro `DVS_RUN=0`).

### DVS128 Cypress FX2 libusb

- Factory: `LibUsbHardwareInterfaceFactory`. Scan is VID/PID only (no
  `LibUsb.open`).
- Open still uses `LibUsb.getStringDescriptor` (no timeout) in
  `CypressFX2.populateDescriptors()`. Linux OK in recent tests; Windows after
  a rapid switch is the same class of hang as FX3 strings used to be.
- Close stops acquisition while still open, then clears `isOpened`.
- AEReader exceptional-shutdown must **not** call `close()` on the transfer
  thread. That `interruptAndJoin`s itself, looks like a 3 s timeout, and
  `abandonNativeHandle` leaves WinUSB holding the device
  (`LIBUSB_ERROR_ACCESS` on the next open — jAER 09:56:29 AEViewer #2
  DVS128-V1 0633). Both FX2 and FX3 schedule
  `UsbAsyncBulkReaderLifecycle.closeHostOffReaderThread` so join can wait for
  the reader to exit, then `LibUsb.close`.

### Other libusb devices on the FX3 factory

- **Cochlea FX3** (`152a:841c`): same CypressFX3 open/close/string-skip path as
  DAVIS.
- UDP, eDVS128, SpiNNaker, OpalKelly: not usb4java bulk/control; they do not
  share these WinUSB timeout issues.

---

## USB tuning

**USB → USB tuning…** (`UsbTuningFrame`) is the live control for host USB reads and the rendering event buffer. Spinners apply after a short pause while the camera is running. The **Help** button opens the same text (`@Help` on `UsbTuningFrame`) in the standard HTML help window. USB IN statistics are collected only while the window is open, in about 1 s windows.

### Parameters

| Control | Range | What it does |
|---------|-------|----------------|
| FIFO bytes | 4 KiB–2 MiB | Size of each host bulk-IN request. The camera completes a transfer when its own chunk ends (a short packet) or when this many bytes have arrived. A larger FIFO does not make the camera send larger bursts. |
| Buffers | 1–32 | How many of those requests are queued. Extra buffers absorb a pause in the reader. They do not change the camera’s packet size. FIFO × buffers is capped at 8 MB. |
| Render events | 64 Ki–8 Mi events | Polarity events kept per display frame. If it fills, events are dropped even when USB transfers succeed. This is the control behind the “increase rendering buffer” drop message. |

Observed USB cycle interval depends only weakly on FIFO size and buffer count. The camera’s own commit size dominates: a large FIFO that the camera fills only a few percent is normal, and “FIFO full” on a small FIFO is average fill, not proof of overflow.

### Statistics

| Metric | Meaning |
|--------|---------|
| FIFO, Buffers | Active request size and queue depth |
| Fill | Average completed size ÷ FIFO. At least 85% with a long interval and no short reads means a continuous stream is filling the host buffer before the camera commits a short packet; lower FIFO for a smoother display. At least 85% otherwise says reads are full-size, and FIFO should be raised only when the status line says overrun. At most 15% shows that the FIFO is larger than what the camera sends. |
| Avg / Min / Max size | Bytes in completed bulk INs during the window |
| Interval | Mean time between completions |
| Throughput | Bytes per second |
| Completions | Completed transfers per second |
| Empty | Zero-length completions per second |
| Short | Completions shorter than FIFO. Normal when the camera ends the transfer early. |
| Errors | Failed USB transfers per second |

Davis346, NRV, and EVK4 mark a host overrun when the display frame fills before ViewLoop swaps; the status line turns red and shows **(overrun)**. NRV has no overflow word in the USB stream. A bulk IN that waits because no URB is queued is a NAK, not an error, so the panel can stay at 0 errors while the sensor drops events internally. When the overlay says events are dropping, increase **Render events**, or raise the DVS threshold or refractory period.

---

## Exceptions during enumeration and open

| Symptom | Typical cause | What jAER does |
|---------|---------------|----------------|
| `LIBUSB_ERROR_ACCESS` | Another handle, udev, wrong WinUSB driver | Single camera after Interface: retry twice; then `nullInterface`. FlyEye: drop pair, do not set `nullInterface`. Autobind / None: `nullInterface` |
| ISSD `LIBUSB_ERROR_TIMEOUT` | EVK4 control write during bring-up; often WAITING `getDeviceList` on WinUSB | Fail open; `nullInterface` (do not retry every 2 s) |
| `LIBUSB_ERROR_BUSY` / `NOT_SUPPORTED` | Driver or exclusive owner | Same; Windows hint in `libUsbOpenHint` |
| Open worker still alive after 8 s / 45 s | Native control/bulk never returned | Unbind; do not `close()` the hung instance |
| Interface menu / EDT freeze | Cache read waited on factory lock while `getDeviceList` hung (NRV unplug) | Snapshot reads; WAITING uses `requestBackgroundScan`; NRV skips string descriptors |
| Ghost CypressFX3 after failed open | Menu skip by `toString()` equality | Skip by `UsbIds.samePhysicalDevice` |

Unplug does not unblock a thread already inside a hung WinUSB transfer; kill the
JVM.

---

## USBRebindTester (optional CLI)

[`USBRebindTester`](../src/net/sf/jaer/hardwareinterface/usb/USBRebindTester.java)
is **off** unless jAER is started with `-Djaer.usbRebindTester=true`. Then it
listens on `127.0.0.1:18997` and dumps viewer / factory / binding-map /
coordinator state. It can inject Interface-menu clicks; do not use that for
routine testing.

```text
java -Djaer.usbRebindTester=true ...
powershell -File scripts/usb-rebind.ps1 help
powershell -File scripts/usb-rebind.ps1 status
```
