# NRV DELTA01 camera support in jAER

jAER driver for the [NRV](https://nrv.kr/) **DELTA01** DVS camera (960×720). DELTA01 is NRV’s product name for the current camera module; the event sensor inside is Samsung **S5KRC1S** silicon (that identifier is still used in SDK settings files and jAER class names).

| Package | Role |
|---------|------|
| `nrv.chip` | AEChip, bias UI, user-facing controls |
| `nrv.usb` | LibUsb hardware interface, USB readout, settings parser |

Factory presets for biasing live in [`deviceSettings/NRV/`](../../deviceSettings/NRV/).

## Hardware

- **USB:** Cypress `VID 0x04B4`
  - `PID 0x00F0` — FX20 (FX20 I2C transport, 4-byte write payload)
  - `PID 0x00F1` — CX3 (CX3 I2C transport, 1–2 byte payload). Engineering-sample DELTA01 boards appear in Windows Device Manager as a cryptic Cypress FX3, not “NRV” / “DELTA01”.
  - With no driver, Windows lists the FX20 as **EZ-USB FX20** under Other devices (error 28, `USB\VID_04B4&PID_00F0\...`). libusb does not see it. jAER asks Windows PnP after startup and prompts for a Zadig WinUSB install (`WindowsDriverlessUsb`).
- **Events:** bulk IN endpoint `0x81`
- **I2C:** vendor requests `0xBA` (write) / `0xAB` (read); sensor slave `0x20`

## USB readout

NRV uses **pipelined async bulk transfer** (`USBTransferThread`): default 16 buffers × 128 KiB each. Parsing runs on the transfer callback **outside** the `AEPacketRawPool` lock; only a brief lock is taken to commit parsed events into the jAER packet buffer.

The transfer thread resubmits every completed URB, so a streaming sensor never joins. FIFO/buffer changes and file-playback pause write I2C **`MODE_SELECT_r` (`0x0100`) = 0** (software standby) before joining, then **= 1** after new URBs are queued. Settings files already end with `20:0100=01` (stream on). Skipping that stand-down left WinUSB claimed (`LIBUSB_ERROR_ACCESS`) after Ctrl+W back to LIVE.

Wire format is **4 bytes per USB word** (port of NRV SDK `PacketParser::S5KRC1SDataProcess`):

- **Normal events** (`P=0`): column-address packets (`header 0x04`) set `posX`; individual events follow in later words.
- **Group events** (`P=1`, bit 7 set): two 8-pixel row groups per packet, bitmask expansion into up to 16 events per group.
- **Timestamp packets** (`P=0`, `pkt[0] & 0x7C == 0x08`): assemble absolute device time from a 22-bit reference millisecond field plus optional 10-bit sub-microsecond updates. Do **not** treat group-2 row-offset-2 packets as timestamps even if they look similar.

jAER address packing: 10-bit X | 10-bit Y << 10 | polarity << 20 (OFF = 1, ON = 0).

### Timestamps

NRV timestamps are **absolute on the device**, unlike DAVIS 15-bit relative timestamps with explicit wrap events in the stream.

| Layer | Representation |
|-------|----------------|
| Device | 22-bit ref ms + 10-bit sub-µs offset (`long` internally) |
| jAER output | `int` µs relative to session origin (`timestampOriginUs`), monotonic |

Notes learned in practice:

- Reference ms wraps about every **70 minutes**; internal math must use `long` (`refMs * 1000` overflows `int` after ~35 minutes).
- jAER relative timestamps are signed 32-bit µs. After ~2147 s of session span they **big-wrap** through about −2147 s and continue (same convention as DAVIS/DVX). Press **`0`** to re-zero at the current device time (`resetTimestampOrigin()` — software only; no DAVIS-style hardware reset on NRV). USB buffers are flushed on zero so pre-zero events are not recorded.
- Timestamp cadence in the USB stream is set by I2C **`TSTAMP_SUB_UNIT_VAL`** (`0x32B1:32B2`) and **`TSTAMP_REF_UNIT_VAL`** (`0x32B3:32B4`). The bias panel offers only the qualified steps: **100 FPS → `0x0B`**, **300 → `0x21`**, **1000 and 2000 → `0x7D`**. Other SUB values (including the 600 FPS file’s `0x42`) are not qualified. **Lower SUB → more frequent sub-timestamp packets**. Those registers also set how long one 22-bit reference count is. At `SUB=0x7D` and `REF=0x03E7` one count is 1003.189 µs of host time on FX20 Delta10 (measured 2026-12-04, −3179 ppm, 0.6 ppm fit error over 590 s). jAER scales the SDK `ref×1000+sub` value by `(SUB+1)/126 × REF/999`, then by `5015947/5000000`. The NRV SDK parser does neither. `Delta10.txt` uses `SUB=0x00D7` (215), so an unscaled count is 1.72 ms and the corrected count is 1.720 ms.

**Sub-timestamp decode** starts from NRV SDK `PacketParser.cpp` (`S5KRC1SDataProcess`): dedicated ref/sub packets (`header==0x08`, `P=0`) assemble `ref×1000 + sub`. jAER then multiplies by `(TSTAMP_SUB+1)/126 × TSTAMP_REF/999` (1 at `SUB=0x7D` and `REF=999`) and by the FX20 host factor `5015947/5000000`. Column address packets (`0x04`) set `posX` only — the embedded 10-bit sub field is **not** applied. Many events in one column share the same output timestamp until the next ref/sub packet. See [`S5KRC1SParser.java`](usb/S5KRC1SParser.java).

**CX3 prototype clock (~6% fast):** on engineering-sample DELTA01 (Cypress `04b4:00f1`), reconstructed device time runs about **6% fast vs `System.nanoTime()`**. That is not a jAER decode error (same formula as the SDK). Muxed OpenCV/UVC frames are stamped with host nanoTime, so playback with File→Synchronize would drift (~300 ms in 5 s) if NRV timestamps were left as device time.

jAER keeps the SDK reconstruction, then at USB decode maps each event onto host time: `outUs = round(deviceRelUs / hostScale)` with `hostScale = deviceElapsed / hostElapsed` (EMA after 0.5 s). Code: `S5KRC1SParser.updateHostScale` / `toOutputTimestamp`. Default **on**; Timing checkbox “Stretch timestamps to host clock (CX3 prototype)” or `-Djaer.nrv.hostTimeStretch=false`. Remove this when firmware matches host time. Vendor note: [`NRV-timestamp-clock-drift-report.txt`](NRV-timestamp-clock-drift-report.txt).

After a software zero (**`0`** or mux record start), `NRV clock vs host` is **FINE** in `%TEMP%\jaer\jAER-0.log` (not the console): every 5 s for 3 min, then once a minute (`NRVTrace.logClockDrift`). Silent until that zero. Disable with `-Djaer.nrv.trace.clockDrift=false`.

Optional diagnostics: `-Djaer.nrv.trace.timestampOrder=true` logs the first non-monotonic timestamp per USB chunk. For timing-register experiments use `-Djaer.nrv.trace.timing=true` (throttled summary every 2 s by default; `-Djaer.nrv.trace.timing.intervalMs=1000` to change). Live timing I2C writes trigger parser ref/full resync (column position and jAER time origin preserved).

**Pipeline microbenchmarks** (compare NRV vs EVK4 under load):

```text
-Djaer.usb.trace.pipeline=true
-Djaer.usb.trace.file=C:/temp/jaer-usb-pipeline-nrv.csv
-Djaer.usb.trace.intervalMs=2000
```

**Launch with trace (Windows):** use `scripts/run-jaer-usb-trace.bat nrv` (NRV) or `scripts/run-jaer-usb-trace.bat evk4` (Prophesee EVK4). Each camera writes a separate CSV under `C:/temp/` for later comparison. Or use `scripts/run-jaer-fast.bat` and append `-Djaer.usb.trace.pipeline=true` etc. **Do not** pass only trace flags via `ant -Drun.jvmargs=...` — that **replaces** the default `run.jvmargs` from `nbproject/project.properties` and drops required flags such as `-Djogl.disable.openglcore`, `-Djava.library.path=jars`, and `-Xmx10g`. Missing JOGL flags often shows `GLProfile[GL4bc]` and `makeCanvas` / `Unable to determine GraphicsConfiguration` on Windows.

If using `ant run`, include the full JVM argument set from `project.properties` **plus** trace flags in one `-Drun.jvmargs="..."` string.

Logs every 2 s (INFO): chunks/s, MB/s, keps, and average µs for `parse`, `commitLock`, `limitLock`, `byteCopy`, `arrayCopy`. CSV rows are per USB chunk with thread name. NRV and EVK4 both use async `USBTransferThread` (threads `NRVAEReaderThread` / `PropheseeAEReader`); `usbReadNs` is only non-zero on legacy sync paths.

## Biasing and settings files

NRV does **not** use jAER Pot/IPot biasgen XML. Configuration is loaded from **NRV SDK text files**:

```
//@ DVS_VERSION S5KRC1S
//@ Description S5KRC1S_300
20:0166=0F   // slv:addr=value  (I2C slave 0x20, register 0x0166)
wait 10      // delay in ms
```

Files are parsed by `NRVSettingsParser` and applied over I2C when the device opens or when the user loads a file from the Biases frame.

### Event threshold registers (EVTH)

ON/OFF event sensitivity is set by three threshold paths — reference, ON, and OFF — each with an MSB range bit in `0x0157` and a 6-bit LSB in its own register. NRV SDK `.txt` files often label these with legacy names (`REG_DIV_BCM_BOT_UNIT_*`, `CRGS Setting`); the silicon register names below are authoritative.

| Name | Address | Bit(s) | Reset | Description |
|------|---------|--------|-------|-------------|
| `EVTH_REF_MSB_r` | `0x0157` | [4] | `0x1` | Reference level — MSB (coarse range) |
| `EVTH_ON_MSB_r` | `0x0157` | [3] | `0x1` | ON event threshold — MSB |
| `EVTH_OFF_MSB_r` | `0x0157` | [2] | `0x1` | OFF event threshold — MSB |
| `EVTH_REF_LSB_r` | `0x0166` | [5:0] | `0x1F` | Reference level — lower 6 bits |
| `EVTH_ON_LSB_r` | `0x0167` | [5:0] | `0x3F` | ON event threshold — lower 6 bits |
| `EVTH_OFF_LSB_r` | `0x0168` | [5:0] | `0x0F` | OFF event threshold — lower 6 bits |

Factory presets set `0x0157=0x1F` (all three MSBs high) and typical LSBs `0x0166=0x0F`, `0x0167=0x07`, `0x0168=0x1F`.

Intermediate constants (MSB is 0 or 1):

```
K_REF = (EVTH_REF_MSB_r × 10 + (1 − EVTH_REF_MSB_r) × 2.5) / ((1 + EVTH_REF_LSB_r) × 176)
K_ON  = (EVTH_ON_MSB_r  × 50 + (1 − EVTH_ON_MSB_r)  × 12.5) / ((1 + EVTH_ON_LSB_r)  × 88)
K_OFF = (EVTH_OFF_MSB_r × 5  + (1 − EVTH_OFF_MSB_r) × 1.25) / ((1 + EVTH_OFF_LSB_r) × 880)
```

Intermediate **K** values are proportional **relative bias currents** from the on-chip bias generator (Id, Ion, Ioff); absolute Amps are not specified — only ratios matter for thresholds:

```
K_REF ∝ I_d     (reference / diff current)
K_ON  ∝ I_ON
K_OFF ∝ I_OFF
```

Register formulas map EVTH MSB/LSB bits to these relative K values (see table above).

Event thresholds follow the DVS change-amplifier model ([Nozaki & Delbruck, IEEE TED 2018](https://ieeexplore.ieee.org/document/7962235); see also [authors’ reply](https://doi.org/10.1109/TED.2018.2841205) on corrected formulas):

```
Θ_ON  = (κ_n C_2 / (κ_p² C_1)) × ln(I_ON / I_d)
Θ_OFF = (κ_n C_2 / (κ_p² C_1)) × ln(I_OFF / I_d)     (negative when I_OFF < I_d)
```

Assuming NRV **K** values are proportional to bias currents (`K_REF ∝ I_d`, `K_ON ∝ I_ON`, `K_OFF ∝ I_OFF`), jAER uses **gain ≈ 0.07** (same order as `κ_n C_2 / (κ_p² C_1)` in DAVIS) and **offset = 0**:

```
Θ_ON  = gain × ln(K_ON / K_REF)
Θ_OFF = gain × ln(K_OFF / K_REF)
```

NRV silicon documentation sometimes writes OFF as `gain × ln(K_REF/K_OFF)`; that equals **−Θ_OFF** (unsigned magnitude). The bias panel shows signed Θ like DAVIS.

UI shows e-folds and `100 × (e^Θ − 1)` percent intensity change. Sliders update live register K values.

Frame timing:

```
# FRM_MARGIN padding only (SDK note) — NOT the full sensor frame period:
frm_margin_padding_us = DTAG_FRM_MARGIN(0x321D:321E) × 2^12 × event_clock_period_us

# Full scan / frame-end rate is set by the whole Scan Rate Setting block
# (0x320C, 0x3210–0x321E). The readout control snaps to 100, 300, 1000, or 2000 FPS.
# 100 and 300 share the slow scan block (only TSTAMP_SUB differs). 1000 and 2000
# use their own scan blocks and share TSTAMP_SUB 0x7D. Values in between are not written.

sub_interval_us = (TSTAMP_REF_UNIT + 1) / TSTAMP_SUB_UNIT
```

`event_clock_period_us` is derived from OUTIF `0x3911` (factory `0x7C` → 1 µs).

The bias-panel **Readout** control is the scan of the array. It snaps to the four presets NRV qualifies: 100, 300, 1000, and 2000 FPS. 100 and 300 write the same scan registers and differ only in the timestamp step (about 91 µs vs 30 µs). 1000 and 2000 change the scan registers and share an 8 µs step. A sub-timestamp is not a second scan. It is a time marker in the USB event stream, so events that share a column can carry a time finer than 1 ms. Until the next marker, those events keep the same timestamp.

**Why “1000 fps” ≠ 244 Hz:** Interpreting `DTAG_FRM_MARGIN × 4096 × 1 µs` as the *full* frame period gives ~244 Hz at margin=`0x0001` and ~122 Hz at the 1000-preset margin=`0x0002`. That cannot be the vendor’s 1000/2000 fps claim (NRV marketing: up to 2 kHz imaging). Those presets change **SELX / SENSE / AY / APS_RST / MODE / FRM_MARGIN together**. CX3 files named 100/300/600 share the *same* scan-rate registers and differ mainly in `TSTAMP_SUB`. Measure true rate from USB frame-end packets (`header==0x0C`).

**Scan rate vs SDK “frame period”:** In NRV’s `DVSDevice.cpp`, `PARA_TYPE_FRAME_PERIOD` is a *software* packaging parameter (e.g. “33 → collect 33 ms of events into one viewer frame”). It does **not** program the sensor.

Qualitative behavior (with MSBs fixed as in presets):

- **`EVTH_REF_LSB_r` (`0x0166`)** — from settings file / register table only; sets `K_REF` (not on sliders).
- **Event threshold slider** — from file baselines: lower `0x0167`, higher `0x0168` when sliding right (like DVS `diffOn↑` / `diffOff↓`) → both |Θ| up.
- **ON/OFF balance slider** — from file baselines: raise both LSBs when sliding right (like raising DVS `diff`/Id) → Θ_ON down, |Θ_OFF| up (more ON / fewer OFF).
- **Higher ON/OFF LSB** → smaller K → lower |threshold| for that polarity → more events of that polarity.

### Preset naming

Settings files use the SDK sensor id **S5KRC1S** in filenames and the `//@ DVS_VERSION` header (not “DELTA01”). Under `deviceSettings/NRV/` they are named by nominal rate and USB bridge, e.g. `S5KRC1S_1000_CX3.txt` (1000 fps, CX3). First open loads `S5KRC1S_300_CX3.txt` for CX3 (`04b4:00f1`) and `Delta10.txt` (NRV 2200 FPS, Update 10.20, PLL divider block commented) for FX20 (`04b4:00f0`). `Delta_10_2000FPS.txt` remains as an alternate preset. A saved `*_CX3.txt` is not written to an FX20; that PLL does not stream, and USB reset does not undo it.

### Registers exposed in the UI

Beyond the full register table (`NRVControlPanel`), the user panel maps sliders to LSB registers. MSB bits in `0x0157` come from the loaded settings file only (editable in the full table, not on sliders).

| Register | EVTH / SDK name | UI control | Effect |
|----------|-----------------|------------|--------|
| `0x0157` [4:2] | `EVTH_*_MSB_r` / `CRGS Setting` | *(from file)* | Coarse ON/OFF/REF range select |
| `0x0166` | `EVTH_REF_LSB_r` / `REG_DIV_BCM_BOT_UNIT_AMP` | *(from file / table)* | `K_REF` — not on sliders |
| `0x0167` | `EVTH_ON_LSB_r` / `REG_DIV_BCM_BOT_UNIT_ON` | Event threshold + balance | `K_ON` |
| `0x0168` | `EVTH_OFF_LSB_r` / `REG_DIV_BCM_BOT_UNIT_nOFF` | Event threshold + balance | `K_OFF` |
| `0x320C`, `0x3210`–`0x321E` | Scan Rate Setting block | **Readout** 100 / 300 / 1000 / 2000 FPS | 100 and 300 share the slow block; 1000 and 2000 use their own |
| `0x321D:321E` | `DTAG_FRM_MARGIN_r` MSB:LSB | *(part of scan-rate block)* | Padding term (×2^12×clk); not full period alone |
| `0x32B1:32B2` | `TSTAMP_SUB_UNIT_VAL` MSB:LSB | Set with the readout preset | Time marker in the event stream, not a second scan. 0x0B / 0x21 / 0x7D / 0x7D |
| `0x32B3:32B4` | `TSTAMP_REF_UNIT_VAL` | *(from file)* | Sub-µs field span within each ref ms |

**Pixel Biases tab** — experimental sliders for unlabeled registers in the contiguous `0x0160`–`0x016B` block from NRV’s partial sheet (`NRV Pixel bias registers.xlsx`). Factory presets only write `0x0166`–`0x0168`; the rest are seeded at sheet defaults and written live when you move a slider. Slider moves support **Undo/Redo** (Biases toolbar; one undo unit per drag). **Revert** reloads the last settings `.txt` and restores these registers to sheet defaults.

| Register | Sheet default | Min–Max | Notes |
|----------|---------------|---------|-------|
| `0x0160` | `0x07` | `0x00`–`0x07` | unlabeled |
| `0x0161` | `0x1F` | `0x00`–`0x1F` | more OFF events at low value |
| `0x0162` | `0x0F` | `0x00`–`0x3F` | unlabeled |
| `0x0163` | `0x0F` | `0x00`–`0x3F` | unlabeled |
| `0x0164` | `0x07` | `0x00`–`0x3F` | unlabeled |
| `0x0165` | `0x03` | `0x00`–`0x07` | unlabeled |
| `0x0166` | `0x1F` (reset) | 6-bit | **known** `EVTH_REF_LSB` — User-Friendly / table |
| `0x0167` | `0x3F` (reset) | 6-bit | **known** `EVTH_ON_LSB` — Event threshold / balance |
| `0x0168` | `0x0F` (reset) | 6-bit | **known** `EVTH_OFF_LSB` — Event threshold / balance |
| `0x0169` | `0x0F` | `0x00`–`0x3F` | unlabeled |
| `0x016A` | `0x1D` | `0x00`–`0x3F` | more ON events at low value |
| `0x016B` | `0x03` | `0x00`–`0x07` | unlabeled |

Sheet defaults for `0x0166`–`0x0168` are silicon reset values; factory `.txt` presets typically use `0x0F` / `0x07` / `0x1F` instead.

Slider tweaks use `PotTweaker` ratios (up to 8×) around LSB values captured when a settings file is loaded; LSB writes are clamped to `0x01`–`0x3F`. Direct register edits are available in the full table with undo support.

**Implementation note:** `NRVConfig` computes K from current registers and displays Θ_ON/Θ_OFF. Sliders write only `0x0167`/`0x0168`; `K_REF` (`0x0166`) comes from the loaded settings file or full register table.

`NRVConfig.isInitialized()` is true once a settings `.txt` has been parsed into memory (or applied to an NRV device). Applying registers over I2C is separate (`ensureAppliedToHardware` / `isSettingsApplied`) and happens in `sendConfiguration` on the USB open worker after `open()`, not on the EDT during Interface bind.

## Preferences

| Node | Contents |
|------|----------|
| `/jaer/chips/NRVS5KRC1S` | Chip + bias UI state, last settings file path |
| `/jaer/hardware/NRV` | AE buffer size |
| `/jaer/hardware` keys `NRV.AEReader.*` | FIFO size, buffer count |

Legacy package paths (`ch/unizh/ini/jaer/chip/nrv`, old hardware node) are migrated automatically; bias XML import rewrites old node names.

## Code entry points

jAER chip class `NRVS5KRC1S` names the sensor silicon; select **DELTA01** / NRV S5KRC1S in the AEChip menu.

- Chip: `nrv.chip.NRVS5KRC1S`
- Settings / bias: `nrv.chip.NRVConfig`
- USB + I2C: `nrv.usb.NRVHardwareInterface`
- Parser: `nrv.usb.S5KRC1SParser`
- Reader: `nrv.usb.NRVAEReader`
