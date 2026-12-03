/*
 * SciDVSFX10WordConverter.java
 *
 * SciDVS-FX10 board: raw 32-bit wide-link words (READOUT_V2) -> the 16-bit
 * libcaer word stream that the FX3/ECP3 SciDVS boards deliver.
 */
package net.sf.jaer.hardwareinterface.usb.cypressfx3libusb;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Converts the SciDVS-FX10 wide-link stream to libcaer words. Hardware-free,
 * so it is unit-tested offline (SciDVSFX10DecoderSelfTest).
 *
 * <p>
 * The board streams one 32-bit little-endian word per 96 MHz clock on bulk
 * endpoint 0x81 (384 MB/s), most of them idle. Word classes in the FPGA's
 * READOUT_V2 mode (board logic {@code fx10/Fx10Transmitter.vhd} lines 67-75 and
 * 111-124):
 * <ul>
 * <li>bit 13 = 1: event word. Bits 12:0 are bits 12:0 of the libcaer G-AER
 * word (001, group 5 bits, ON 4 bits, OFF 4 bits), bits 22:16 the row.</li>
 * <li>bits 13:12 = 01: auxiliary word carrying one libcaer word w:
 * w[8:0] = bits 8:0, w[15:9] = bits 22:16 (timestamps, wraps, APS samples and
 * markers, external input, misc words).</li>
 * <li>bits 13:12 = 00: idle, dropped.</li>
 * </ul>
 * Bits 14 and 15 are the board's sync circuit on every word, never data, so
 * classification uses the mask 0x3000 and never compares a word with zero.
 * Before an event word whose row differs from the last row word emitted, a row
 * word {@code 0x1000 | row} is inserted. The result is decoded by the same
 * rules as the FX3 SciDVS stream ({@link SciDVSFX10LibcaerDecoder}).
 * </p>
 * <p>
 * Reference implementation with self-test: fx10-pcb session
 * {@code .cs/artifacts/bringup/compat/fx10_words.py}; eventually
 * {@code eventually/hardware/fx10_words.py}.
 * </p>
 */
public final class SciDVSFX10WordConverter {

	/** Bits that must be zero in an auxiliary word (31:23 and 11:9). */
	public static final int AUX_RESERVED_MASK = 0xFF800E00;
	/** Bits that must be zero in an event word (31:23). */
	public static final int EVENT_RESERVED_MASK = 0xFF800000;

	private final byte[] carry = new byte[4];
	private int carryCount = 0;
	private int lastY = -1;
	private short[] out = new short[1 << 14];
	private int outCount = 0;

	/** Counters since construction or {@link #resetCounters()}. */
	public long bytes, words, idleWords, eventWords, auxWords, malformedWords;

	/** Forgets the stream state (split word, last row); call when the stream restarts. */
	public void reset() {
		carryCount = 0;
		lastY = -1;
	}

	public void resetCounters() {
		bytes = words = idleWords = eventWords = auxWords = malformedWords = 0;
	}

	/** Output of the last {@link #convert} call; valid entries are [0, count). */
	public short[] getOutput() {
		return out;
	}

	/**
	 * Converts the bytes between position and limit of b (one bulk transfer).
	 * The position is moved to the limit; 0-3 trailing bytes of a split word are
	 * kept for the next call.
	 *
	 * @return number of libcaer words in {@link #getOutput()}
	 */
	public int convert(final ByteBuffer b) {
		outCount = 0;
		int pos = b.position();
		final int lim = b.limit();
		bytes += lim - pos;
		final ByteBuffer le = b.duplicate().order(ByteOrder.LITTLE_ENDIAN);

		if (carryCount > 0) {
			while ((carryCount < 4) && (pos < lim)) {
				carry[carryCount++] = le.get(pos++);
			}
			if (carryCount < 4) {
				b.position(lim);
				return 0;
			}
			carryCount = 0;
			ensureOut(2);
			words++;
			word((carry[0] & 0xFF) | ((carry[1] & 0xFF) << 8) | ((carry[2] & 0xFF) << 16) | ((carry[3] & 0xFF) << 24));
		}

		final int n = (lim - pos) >>> 2;
		ensureOut(outCount + (2 * n) + 2);
		words += n;
		for (int i = 0; i < n; i++, pos += 4) {
			final int w = le.getInt(pos);
			if ((w & 0x3000) == 0) {
				idleWords++;
				continue;
			}
			word(w);
		}

		while (pos < lim) {
			carry[carryCount++] = le.get(pos++);
		}
		b.position(lim);
		return outCount;
	}

	private void word(final int w) {
		if ((w & 0x3000) == 0) {
			idleWords++;
			return;
		}
		final int y = (w >>> 16) & 0x7F;
		if ((w & 0x2000) != 0) {
			eventWords++;
			if ((w & SciDVSFX10WordConverter.EVENT_RESERVED_MASK) != 0) {
				malformedWords++;
			}
			if (y != lastY) {
				out[outCount++] = (short) (0x1000 | y);
				lastY = y;
			}
			out[outCount++] = (short) (w & 0x3FFF);
		}
		else {
			auxWords++;
			if ((w & SciDVSFX10WordConverter.AUX_RESERVED_MASK) != 0) {
				malformedWords++;
			}
			out[outCount++] = (short) ((y << 9) | (w & 0x1FF));
		}
	}

	private void ensureOut(final int capacity) {
		if (capacity > out.length) {
			final short[] n = new short[Math.max(capacity, out.length * 2)];
			System.arraycopy(out, 0, n, 0, outCount);
			out = n;
		}
	}
}
