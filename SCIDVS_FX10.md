# SciDVS-FX10 board: jAER support

jAER hardware interface for the SciDVS-FX10 camera board: Infineon EZ-USB FX10
(CYUSB4014) USB controller + XC7S50 FPGA running the SciDVS logic (the ECP3
logic re-hosted). VID `0x152A`, PID `0x841E`.

## Classes

| Class | Role |
|---|---|
| `net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.SciDVSFX10HardwareInterface` | `CypressFX3Biasgen` subclass: wide-link start, configuration, run/stop, reader on bulk EP 0x81 |
| `...cypressfx3libusb.SciDVSFX10WordConverter` | raw 32-bit READOUT_V2 words -> 16-bit libcaer words (hardware-free) |
| `...cypressfx3libusb.SciDVSFX10LibcaerDecoder` | libcaer words -> jAER raw addresses, same format as `SciDVSHardwareInterface` (hardware-free) |
| `...cypressfx3libusb.SciDVSFX10DecoderSelfTest` | offline test of converter + decoder (`main`, no USB) |
| `eu.seebetter.ini.chips.davis.SciDVSFX10` | chip class: `SciDVS` unchanged, own name/preferences |
| `LibUsb3HardwareInterfaceFactory` | registers PID 0x841E |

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

## Use

```sh
ant jar                    # JDK 25 or newer
ant run                    # or scripts/run-jaer.sh; the SciDVSFX10 chip class is offered for PID 0x841E
java -cp "dist/jAER.jar:jars/*:lib/*" \
  net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.SciDVSFX10DecoderSelfTest [VECTOR_DIR] [--bench]
```

`getStatistics()` returns the firmware statistics (request 0xC4, 8 x uint32;
word 5 = mode | FPGA present bit 31 | link up bit 30).

## Relation to jAER main

This branch contains jAER main (3.8.2) plus the FX10 classes above, the
`@UsbDevices` entry on `SciDVSFX10`, the factory line for PID 0x841E and the
`dataEndpointAddress()` hook of `CypressFX3.AEReader` (endpoint 0x81). The
reader uses the transfer session handling of main's `CypressFX3.AEReader`. To
move the board to main, copy those; the decoder can be replaced by main's
`SciDVSGaerDecoder` fed with the converter output.
