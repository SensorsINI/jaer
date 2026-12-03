/*
 * SciDVSFX10LibcaerDecoder.java
 *
 * libcaer 16-bit word stream of SciDVS (G-AER) -> jAER raw addresses in the
 * DavisChip format. Hardware-free port of the SciDVS part of
 * SciDVSHardwareInterface.RetinaAEReader.translateEvents (same address
 * encoding, so the SciDVS chip class extractor and renderer apply unchanged).
 */
package net.sf.jaer.hardwareinterface.usb.cypressfx3libusb;

import java.util.logging.Logger;

import eu.seebetter.ini.chips.DavisChip;

/**
 * Decodes the libcaer words produced by {@link SciDVSFX10WordConverter} (or
 * delivered by an FX3/ECP3 SciDVS board) into jAER raw events.
 *
 * <ul>
 * <li>bit 15: timestamp, current = wrapAdd + bits 14:0 (1 us)</li>
 * <li>code 7: timestamp wrap, wrapAdd += count * 0x8000, current = wrapAdd</li>
 * <li>code 0: special: 1 timestamp reset; 2/3/4 external input falling,
 * rising, pulse (emitted as EXTERNAL_INPUT_EVENT_ADDR + code); 8/9 frame
 * start; 10 frame end; 11/12 reset/signal column start; 13 column end</li>
 * <li>code 1: row address (SciDVS: dvsLastY = sizeY - 1 - data)</li>
 * <li>code 2/3: G-AER word, group bits 12:8, ON bits 7:4, OFF bits 3:0;
 * pixel column = 4 * group + lane</li>
 * <li>code 4: APS ADC sample (10 bits)</li>
 * <li>code 5/6: misc words (IMU bytes, region of interest, exposure info):
 * ignored, the board has no IMU behind its FPGA</li>
 * </ul>
 * The counters make transport problems visible (time going backwards means
 * lost or corrupt words; wrong APS column/row counts mean lost samples).
 */
public final class SciDVSFX10LibcaerDecoder {

	private static final Logger log = Logger.getLogger("net.sf.jaer");

	/** Receives one jAER raw event; return false when there is no room (event dropped). */
	public interface Sink {

		boolean add(int address, int timestamp);
	}

	private static final int APS_READOUT_RESET = 0;
	private static final int APS_READOUT_SIGNAL = 1;
	private static final int GAER_EVENT_WIDTH = 4;

	private final int dvsSizeX, dvsSizeY;
	private final boolean dvsInvertXY;
	private final int apsSizeX, apsSizeY;
	private final boolean apsInvertXY, apsFlipX, apsFlipY;

	private int wrapAdd = 0;
	private int currentTimestamp = 0;
	private int dvsLastY = 0;
	private int apsReadoutType = SciDVSFX10LibcaerDecoder.APS_READOUT_RESET;
	private final int[] apsCountX = new int[2];
	private final int[] apsCountY = new int[2];

	/** Counters since construction. */
	public long words, dvsEvents, gaerWords, wraps, timestampResets, timestampsBackwards, extInputs, apsSamples, apsFrames,
		apsColumnErrors, apsFrameErrors, outOfRange, dropped, unknown;

	/**
	 * @param dvsSizeX FPGA 1/0
	 * @param dvsSizeY FPGA 1/1
	 * @param dvsInvertXY FPGA 1/2 bit 2
	 * @param apsSizeX FPGA 2/0
	 * @param apsSizeY FPGA 2/1
	 * @param apsOrientation FPGA 2/2 (bit 2 invert XY, bit 1 flip X, bit 0 flip Y)
	 */
	public SciDVSFX10LibcaerDecoder(final int dvsSizeX, final int dvsSizeY, final boolean dvsInvertXY, final int apsSizeX,
		final int apsSizeY, final int apsOrientation) {
		this.dvsSizeX = dvsSizeX;
		this.dvsSizeY = dvsSizeY;
		this.dvsInvertXY = dvsInvertXY;
		this.apsSizeX = apsSizeX;
		this.apsSizeY = apsSizeY;
		apsInvertXY = (apsOrientation & 0x04) != 0;
		apsFlipX = (apsOrientation & 0x02) != 0;
		apsFlipY = (apsOrientation & 0x01) != 0;
	}

	public int getCurrentTimestamp() {
		return currentTimestamp;
	}

	/** Decodes words[0..n) in order. */
	public void decode(final short[] w, final int n, final Sink sink) {
		for (int i = 0; i < n; i++) {
			decodeWord(w[i] & 0xFFFF, sink);
		}
		words += n;
	}

	private void emit(final Sink sink, final int address, final int ts) {
		if (!sink.add(address, ts)) {
			dropped++;
		}
	}

	private void setTimestamp(final int ts) {
		if (ts < currentTimestamp) {
			if ((timestampsBackwards++ % 1000) == 0) {
				SciDVSFX10LibcaerDecoder.log.warning("SciDVSFX10: timestamp went backwards: " + currentTimestamp + " -> " + ts
					+ " (lost or corrupt words; count=" + timestampsBackwards + ")");
			}
		}
		currentTimestamp = ts;
	}

	private void decodeWord(final int event, final Sink sink) {
		if ((event & 0x8000) != 0) {
			setTimestamp(wrapAdd + (event & 0x7FFF));
			return;
		}
		final int code = (event >>> 12) & 0x7;
		final int data = event & 0x0FFF;
		switch (code) {
			case 0:
				special(data, sink);
				break;

			case 1: // row address
				if (data >= dvsSizeY) {
					outOfRange++;
					break;
				}
				dvsLastY = dvsSizeY - 1 - data;
				break;

			case 2:
			case 3: { // G-AER word
				gaerWords++;
				final int offsetX = ((event >>> 8) & 0x1F) * 4;
				if (offsetX >= dvsSizeX) {
					outOfRange++;
					break;
				}
				for (int bit = 0; bit < (2 * SciDVSFX10LibcaerDecoder.GAER_EVENT_WIDTH); bit++) {
					if ((event & (1 << bit)) == 0) {
						continue;
					}
					final int polarity = (bit < SciDVSFX10LibcaerDecoder.GAER_EVENT_WIDTH) ? 0 : 1;
					final int addrX = offsetX + (bit & 0x3);
					if (addrX >= dvsSizeX) {
						outOfRange++;
						continue;
					}
					final int address;
					if (dvsInvertXY) {
						address = (((dvsSizeX - 1 - addrX) << DavisChip.YSHIFT) & DavisChip.YMASK)
							| (((dvsSizeY - 1 - dvsLastY) << DavisChip.XSHIFT) & DavisChip.XMASK)
							| ((polarity << DavisChip.POLSHIFT) & DavisChip.POLMASK);
					}
					else {
						address = (((dvsSizeY - 1 - dvsLastY) << DavisChip.YSHIFT) & DavisChip.YMASK)
							| (((dvsSizeX - 1 - addrX) << DavisChip.XSHIFT) & DavisChip.XMASK)
							| ((polarity << DavisChip.POLSHIFT) & DavisChip.POLMASK);
					}
					dvsEvents++;
					emit(sink, address, currentTimestamp);
				}
				break;
			}

			case 4:
				apsSample(data, sink);
				break;

			case 5: // misc 8-bit (IMU bytes, region of interest)
			case 6: // misc 10/11-bit (exposure information)
				break;

			case 7: // timestamp wrap
				wraps++;
				wrapAdd += 0x8000 * data;
				setTimestamp(wrapAdd);
				break;

			default:
				unknown++;
				break;
		}
	}

	private void special(final int data, final Sink sink) {
		switch (data) {
			case 1: // timestamp reset
				wrapAdd = 0;
				currentTimestamp = 0;
				timestampResets++;
				break;

			case 2: // external input falling / rising / pulse
			case 3:
			case 4:
				extInputs++;
				emit(sink, DavisChip.EXTERNAL_INPUT_EVENT_ADDR + data, currentTimestamp);
				break;

			case 8: // frame start, global / rolling shutter
			case 9:
				apsReadoutType = SciDVSFX10LibcaerDecoder.APS_READOUT_RESET;
				apsCountX[0] = apsCountX[1] = 0;
				apsCountY[0] = apsCountY[1] = 0;
				break;

			case 10: // frame end
				apsFrames++;
				if ((apsCountX[0] != apsSizeX) || (apsCountX[1] != apsSizeX)) {
					apsFrameErrors++;
					if ((apsFrameErrors % 100) == 1) {
						SciDVSFX10LibcaerDecoder.log.warning("SciDVSFX10: APS frame end with column counts " + apsCountX[0] + "/"
							+ apsCountX[1] + " (expected " + apsSizeX + "; count=" + apsFrameErrors + ")");
					}
				}
				break;

			case 11: // reset column start
				apsReadoutType = SciDVSFX10LibcaerDecoder.APS_READOUT_RESET;
				apsCountY[apsReadoutType] = 0;
				break;

			case 12: // signal column start
				apsReadoutType = SciDVSFX10LibcaerDecoder.APS_READOUT_SIGNAL;
				apsCountY[apsReadoutType] = 0;
				break;

			case 13: // column end
				if (apsCountY[apsReadoutType] != apsSizeY) {
					apsColumnErrors++;
				}
				apsCountX[apsReadoutType]++;
				break;

			case 0: // reserved
			case 5: // IMU start / end: no IMU on this board
			case 7:
			case 14: // exposure start / end
			case 15:
			case 16: // external generator edges
			case 17:
			case 32: // region of interest information
			case 33:
			case 34:
			case 35:
			case 48:
			case 49:
			case 50:
			case 51:
			case 52:
				break;

			default:
				unknown++;
				break;
		}
	}

	private void apsSample(final int data, final Sink sink) {
		final int rt = apsReadoutType;
		if ((apsCountY[rt] >= apsSizeY) || (apsCountX[rt] >= apsSizeX)) {
			return; // more samples than the array has: lost markers
		}
		int xPos = apsFlipX ? (apsSizeX - 1 - apsCountX[rt]) : apsCountX[rt];
		int yPos = apsFlipY ? (apsSizeY - 1 - apsCountY[rt]) : apsCountY[rt];
		if (apsInvertXY) {
			final int t = xPos;
			xPos = yPos;
			yPos = t;
		}
		yPos = apsInvertXY ? (apsSizeX - 1 - yPos) : (apsSizeY - 1 - yPos);
		apsCountY[rt]++;
		apsSamples++;
		emit(sink,
			DavisChip.ADDRESS_TYPE_APS | ((yPos << DavisChip.YSHIFT) & DavisChip.YMASK) | ((xPos << DavisChip.XSHIFT) & DavisChip.XMASK)
				| ((rt << DavisChip.ADC_READCYCLE_SHIFT) & DavisChip.ADC_READCYCLE_MASK) | (data & DavisChip.ADC_DATA_MASK),
			currentTimestamp);
	}

	/** One-line summary of the counters, for logs. */
	public String summary() {
		return String.format(
			"words %d, DVS events %d, G-AER words %d, wraps %d, timestamp resets %d, timestamps backwards %d, ext inputs %d, "
				+ "APS samples %d, APS frames %d (frame errors %d, column errors %d), out of range %d, dropped %d, unknown %d",
			words, dvsEvents, gaerWords, wraps, timestampResets, timestampsBackwards, extInputs, apsSamples, apsFrames,
			apsFrameErrors, apsColumnErrors, outOfRange, dropped, unknown);
	}
}
