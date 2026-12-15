# SciDVS-FX10 board: jAER support

jAER hardware interface for the SciDVS-FX10 camera board: Infineon EZ-USB FX10
(CYUSB4014) USB controller + XC7S50 FPGA running the SciDVS logic (the ECP3
logic re-hosted). VID `0x152A`, PID `0x8415` with a serial number string of 16
hexadecimal digits (firmware from 2026-12-04). Cameras with the pre-release
firmware enumerate as PID `0x841E` without serial number; jAER accepts both.
`0x841E` is the DVS132S in libcaer, so it goes when every camera carries the
new firmware.

Events stream on a direct SuperSpeed (5 Gbit/s) port. USB 2.0 is not working
yet. This firmware enumerates as USB 2.10 (`bcdUSB=0x0210`) on a High Speed
hub. Mode 3 is sent on that link as well. If the statistics stay out of mode
3, bulk reads are not queued and the run request is not sent.

## Classes

| Class | Role |
|---|---|
| `net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.SciDVSFX10HardwareInterface` | `CypressFX3Biasgen` subclass: wide-link start, configuration, run/stop, reader on bulk EP 0x81 |
| `...cypressfx3libusb.SciDVSFX10WordConverter` | raw 32-bit READOUT_V2 words -> 16-bit libcaer words (hardware-free) |
| `...cypressfx3libusb.SciDVSFX10LibcaerDecoder` | libcaer words -> jAER raw addresses, same format as `SciDVSHardwareInterface` (hardware-free) |
| `...cypressfx3libusb.SciDVSFX10DecoderSelfTest` | offline test of converter + decoder (`main`, no USB) |
| `...cypressfx3libusb.SciDVSFX10StreamControl` | start and stop sequences as ordered vendor requests (hardware-free) |
| `...cypressfx3libusb.SciDVSFX10ControlSelfTest` | offline test of the request order on start, stop and every close path against a fake device, and of the chip class for PID 0x8415 and 0x841E (`main`, no USB) |
| `eu.seebetter.ini.chips.davis.SciDVSFrameModePanelSelfTest` | offline test of the Frame Mode tab (`main`, needs a display, no USB) |
| `eu.seebetter.ini.chips.davis.SciDVSFX10` | chip class: `SciDVS` unchanged, own name/preferences |
| `LibUsb3HardwareInterfaceFactory` | registers PID 0x8415 and the pre-release PID 0x841E |

## Stream

The FX10 clocks the FPGA with its 96 MHz wide link (request 0xC1, mode 3,
divider 5) and streams one 32-bit little-endian word per clock on EP 0x81:
384 MB/s, mostly idle words, over a 10 Gb/s link. In READOUT_V2 a word is an
event word (bit 13: G-AER group/ON/OFF in bits 12:0, row in 22:16), an
auxiliary word (bits 13:12 = 01: one libcaer word, w[8:0] = bits 8:0,
w[15:9] = bits 22:16) or idle (bits 13:12 = 00). Bits 14/15 are the sync
circuit, never data. The converter rebuilds the libcaer stream of the FX3/ECP3
board and the decoder applies the FX3 SciDVS rules: DVS events, device
timestamps with wraps and resets, external input, APS frames (reset and signal
reads, frame/column markers).

Reader sizing: 48 transfers x 256 KiB in flight (preferences
`SciDVSFX10.usbBuffers`, `SciDVSFX10.usbBufferBytes`; Linux limits in-flight
usbfs memory to 16 MB by default). Every 10 s the reader logs MB/s and its
counters (idle/event/auxiliary/malformed words, wraps, timestamps going
backwards, APS frames and frame/column errors, dropped events).

## Configuration

All biases and FPGA values go out as request 0xBF (module, parameter, 4 bytes
big-endian); the firmware forwards modules 0, 1, 2, 4, 5, 6 to the FPGA.
Module 3 (IMU, absent) and module 9 (the FPGA's FX10 bridge on this board) are
never written; USB.Run (9/0) is sent as request 0xC0. Exposure (2/12) and
frame interval (2/13) are scaled from microseconds to ADC-clock cycles with
the clock read from 6/4 and 6/6, as on the FX3 board. Timestamp reset is the
FX3 pulse 0/2 through request 0xC2.

Never sent: 0xC1 modes 0-2 (they stop the FPGA clock and lose the chip
configuration), other dividers, 0xB2 device reset, the dev-kit emulator
test-pattern writes to module 5. The dev-kit 8-byte formats and the dev-kit
rig lane map are no longer supported by this class.

## Start and stop

Start (`SciDVSFX10StreamControl.start`): statistics (0xC4); wide link (0xC1,
mode 3) when it does not run; chip hold released when set (raw FPGA request
0xCB, bridge 9/43 = 0); bulk reads queued on EP 0x81; run request (0xC0 1)
last. The emulated USB.Run write (9/0 = 1) sends a run request only while
reads are in flight.

Stop: the stop request (0xC0 0) goes out before any bulk read is cancelled,
on every path: viewer close, chip class change, interface close, pause for
playback or a dialog, buffer resize, transfer error, JVM shutdown (TERM,
exit; a shutdown hook is installed while the camera is open). On the close
paths, the shutdown hook and a USB reset from the Interface menu the sequence
is: stop request, frames off (0xCB 2/4 = 0), event readout off (0xCB 1/3 = 0),
chip hold (0xCB 9/43 = 1); a pause sends the stop request only. The sequence
ends at the first request that fails and is not retried. No USB reset is
issued on open or close. A process killed with KILL sends nothing.

## Frame mode

The configuration panel has a "Frame Mode" tab (chip classes `SciDVS` and
`SciDVSFX10`): frames on/off (APS.Run), event readout on/off (DVS.Run), global
shutter, exposure and frame interval in microseconds, upper and lower ADC
reference as DAC code (0-63) with buffer current code (0-7) and the resulting
bias word. The controls act on the same values as the User-Friendly, DVS
Config, APS Config and Bias Current Config tabs; defaults are unchanged.

## Use

```sh
ant jar                    # JDK 25 or newer
ant run                    # or scripts/run-jaer.sh; the SciDVSFX10 chip class is offered for PID 0x8415 and 0x841E
java -cp "dist/jAER.jar:jars/*:lib/*" \
  net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.SciDVSFX10DecoderSelfTest [VECTOR_DIR] [--bench]
java -Djava.awt.headless=true -Djava.util.prefs.userRoot=/tmp/jprefs -cp "dist/jAER.jar:jars/*:lib/*" \
  net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.SciDVSFX10ControlSelfTest
xvfb-run -a java -Djava.util.prefs.userRoot=/tmp/jprefs -cp "dist/jAER.jar:jars/*:lib/*" \
  eu.seebetter.ini.chips.davis.SciDVSFrameModePanelSelfTest
```

`getStatistics()` returns the firmware statistics (request 0xC4, 8 x uint32;
word 5 = mode | FPGA present bit 31 | link up bit 30).

## Relation to jAER main

These classes are on `master`: the `@UsbDevices` entry on `SciDVSFX10`, the
factory lines for PID 0x8415 and 0x841E, and the `dataEndpointAddress()` hook
of `CypressFX3.AEReader` (endpoint 0x81). The reader uses the transfer session
handling of `CypressFX3.AEReader`. The FX10 decoder can be replaced by
`SciDVSGaerDecoder` fed with the converter output.

Bias XML under `biasgenSettings/SciDVS` is a local working set and is not in
git. A few working sets will live in `deviceSettings/SciDVS`.
