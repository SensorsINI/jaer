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
 * In the READOUT_COMPRESSED mode (used at USB 2) a word carries one to three
 * bytes of the compressed event stream: bits 27:26 = number of bytes (never 0;
 * bits 31:23 are 0 in every word above, which tells the two formats apart word
 * by word), bits 7:0 first byte, bits 13:8 and 17:16 second byte, bits 25:18
 * third byte, bits 31:28 count of words modulo 16. Its bytes are decoded to
 * the same libcaer words ({@link #compressedBytes}); format in the fx10-pcb
 * session, {@code .cs/artifacts/bringup/compat/COMPRESSION.md}.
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
	public long bytes, words, idleWords, eventWords, auxWords, malformedWords, compressedWords, compressedBreaks;

	/** Bits 27:26 of a compressed word: number of stream bytes. */
	private static final int COMPRESSED_COUNT_MASK = 0x0C000000;
	private byte[] cbuf = new byte[1 << 16];
	private int cbufCount = 0;
	private int cseq = -1;
	/** Compressed stream time (microseconds, absolute) and what has to be added to get the time of the output. */
	private long ctime = 0, coffset = 0;
	private boolean coffsetValid = false, ctimeSent = false;
	/** Time of the libcaer words put out so far: wraps of 32768 us and microseconds. */
	private long outWraps = 0, outTime = 0;

	/** Forgets the stream state (split word, last row); call when the stream restarts. */
	public void reset() {
		carryCount = 0;
		lastY = -1;
		cbufCount = 0;
		cseq = -1;
		coffsetValid = false;
		ctimeSent = false;
		outWraps = 0;
		outTime = 0;
	}

	public void resetCounters() {
		bytes = words = idleWords = eventWords = auxWords = malformedWords = compressedWords = compressedBreaks = 0;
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
			compressedFlush();
		}

		final int n = (lim - pos) >>> 2;
		ensureOut(outCount + (2 * n) + 2);
		words += n;
		for (int i = 0; i < n; i++, pos += 4) {
			final int w = le.getInt(pos);
			word(w);
		}
		compressedFlush();

		while (pos < lim) {
			carry[carryCount++] = le.get(pos++);
		}
		b.position(lim);
		return outCount;
	}

	private void word(final int w) {
		if ((w & SciDVSFX10WordConverter.COMPRESSED_COUNT_MASK) != 0) {
			compressedWord(w);
			return;
		}
		if (cbufCount > 0) {
			compressedFlush(); // keep the order when the format changes
			cbufCount = 0;
		}
		if ((w & 0x3000) == 0) {
			idleWords++;
			return;
		}
		ensureOut(outCount + 4);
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
			final int lib = (y << 9) | (w & 0x1FF);
			if ((lib & 0x8000) != 0) {
				outTime = (outWraps << 15) + (lib & 0x7FFF);
			}
			else if ((lib & 0xF000) == 0x7000) {
				outWraps += lib & 0x0FFF;
				outTime = outWraps << 15;
			}
			else if (lib == 1) { // timestamp reset
				outWraps = 0;
				outTime = 0;
			}
			coffsetValid = false; // a compressed stream that follows is lined up again
			out[outCount++] = (short) lib;
		}
	}

	private void compressedWord(final int w) {
		compressedWords++;
		final int seq = w >>> 28;
		if ((cseq >= 0) && (seq != ((cseq + 1) & 15))) {
			compressedFlush();
			compressedBreaks++; // stream started again (or words lost): the rest of a cut record is of no use
			cbufCount = 0;
		}
		cseq = seq;
		if ((cbufCount + 3) > cbuf.length) {
			compressedFlush();
			if ((cbufCount + 3) > cbuf.length) {
				cbufCount = 0; // cannot happen: a record has at most 40 bytes
			}
		}
		final int n = (w >>> 26) & 3;
		cbuf[cbufCount++] = (byte) w;
		if (n > 1) {
			cbuf[cbufCount++] = (byte) (((w >>> 8) & 0x3F) | (((w >>> 16) & 3) << 6));
		}
		if (n > 2) {
			cbuf[cbufCount++] = (byte) (w >>> 18);
		}
	}

	/** Decodes the complete records in cbuf; the start of an incomplete one stays for the next call. */
	private void compressedFlush() {
		if (cbufCount == 0) {
			return;
		}
		final int used = compressedBytes(cbuf, cbufCount);
		if (used > 0) {
			System.arraycopy(cbuf, used, cbuf, 0, cbufCount - used);
			cbufCount -= used;
		}
	}

	/**
	 * Decodes compressed stream bytes d[0..n) to libcaer words.
	 *
	 * @return bytes used; an incomplete record at the end is not used
	 */
	private int compressedBytes(final byte[] d, final int n) {
		int i = 0;
		while (i < n) {
			int b = d[i] & 0xFF;
			int p = i;
			if ((b & 0x7F) >= 112) {
				if ((b & 0xF0) == 0x70) { // short time step
					advance((b & 15) + 1);
					i++;
					continue;
				}
				if ((b & 0xF8) == 0xF0) { // medium time step
					if ((i + 2) > n) {
						break;
					}
					advance(17 + (((b & 7) << 8) | (d[i + 1] & 0xFF)));
					i += 2;
					continue;
				}
				if ((b == 0xF8) || (b == 0xFB)) { // long time step, absolute time
					if ((i + 5) > n) {
						break;
					}
					final long v = (d[i + 1] & 0xFFL) | ((d[i + 2] & 0xFFL) << 8) | ((d[i + 3] & 0xFFL) << 16)
						| ((d[i + 4] & 0xFFL) << 24);
					if (b == 0xF8) {
						advance(v);
					}
					else {
						absolute(v);
					}
					i += 5;
					continue;
				}
				if (b == 0xF9) { // one libcaer word (external input, timestamp reset)
					if ((i + 3) > n) {
						break;
					}
					final int lib = (d[i + 1] & 0xFF) | ((d[i + 2] & 0xFF) << 8);
					auxWords++;
					ensureOut(outCount + 20);
					sendTime();
					out[outCount++] = (short) lib;
					if (lib == 1) {
						ctime = 0;
						coffset = 0;
						coffsetValid = true;
						ctimeSent = false;
						outWraps = 0;
						outTime = 0;
					}
					i += 3;
					continue;
				}
				if (b != 0xFA) {
					if (b != 0xFF) { // 0xFF: filler
						malformed(d, n, i);
					}
					i++;
					continue;
				}
				if ((i + 2) > n) {
					break;
				}
				p = i + 1; // row record of a row 112..127
				b = d[p] & 0xFF;
			}
			// row record at p
			if ((p + 2) > n) {
				break;
			}
			final int form = d[p + 1] & 0xFF;
			int len;
			if ((b & 0x80) == 0) {
				len = 2;
			}
			else if ((form >>> 6) == 0) {
				len = 2 + (form & 63) + 2;
			}
			else if ((form >>> 6) == 1) {
				len = 2 + (2 * ((form & 63) + 1));
			}
			else if ((form >>> 6) == 2) {
				len = 2 + (16 * ((form & 1) + ((form >>> 1) & 1)));
			}
			else {
				malformed(d, n, i);
				i = p + 2;
				continue;
			}
			if ((p + len) > n) {
				break;
			}
			ensureOut(outCount + 84);
			sendTime();
			final int y = b & 0x7F;
			if (y != lastY) {
				out[outCount++] = (short) (0x1000 | y);
				lastY = y;
			}
			if ((b & 0x80) == 0) {
				pixels(d, p + 1, 1);
			}
			else if ((form >>> 6) == 0) {
				pixels(d, p + 2, len - 2);
			}
			else if ((form >>> 6) == 1) {
				for (int k = p + 2; k < (p + len); k += 2) {
					event(d[k] & 0x1F, d[k + 1] & 0xFF);
				}
			}
			else {
				final int off = ((form & 1) != 0) ? (p + 2) : -1;
				final int on = ((form & 2) != 0) ? (p + 2 + (16 * (form & 1))) : -1;
				for (int g = 31; g >= 0; g--) {
					final int sh = (g & 1) * 4;
					final int bits = ((off < 0) ? 0 : ((d[off + (g >>> 1)] >>> sh) & 15))
						| (((on < 0) ? 0 : ((d[on + (g >>> 1)] >>> sh) & 15)) << 4);
					if (bits != 0) {
						event(g, bits);
					}
				}
			}
			i = p + len;
		}
		return i;
	}

	/** Counts an undefined code in the compressed stream; the first ones are logged with the bytes around them. */
	private void malformed(final byte[] d, final int n, final int at) {
		malformedWords++;
		if (malformedWords <= 5) {
			final StringBuilder sb = new StringBuilder();
			for (int k = Math.max(0, at - 24); k < Math.min(n, at + 16); k++) {
				sb.append(k == at ? " >" : " ").append(String.format("%02x", d[k]));
			}
			java.util.logging.Logger.getLogger("net.sf.jaer").warning("SciDVSFX10: undefined code in the compressed stream at word "
				+ words + " (compressed word " + compressedWords + ", time " + ctime + " us, buffer " + at + "/" + n + "):" + sb);
		}
	}

	/** Pixel events of a list record (polarity bit 7, column bits 6:0); neighbours of one group share a word. */
	private void pixels(final byte[] d, final int from, final int count) {
		int group = -1, bits = 0;
		for (int k = from; k < (from + count); k++) {
			final int e = d[k] & 0xFF;
			final int g = (e & 0x7F) >>> 2;
			final int bit = 1 << ((e & 3) + ((e >>> 7) << 2));
			if ((g != group) || ((bits & bit) != 0)) {
				if (bits != 0) {
					event(group, bits);
				}
				group = g;
				bits = 0;
			}
			bits |= bit;
		}
		event(group, bits);
	}

	private void event(final int group, final int bits) {
		eventWords++;
		out[outCount++] = (short) (0x2000 | (group << 8) | bits);
	}

	private void advance(final long us) {
		ctime += us;
		ctimeSent = false;
	}

	/**
	 * Absolute time at the start of a compressed stream. The output continues at
	 * the first time after its last one with the same microseconds within a wrap
	 * (the uncompressed words carry no absolute time).
	 */
	private void absolute(final long v) {
		long t = (ctime & ~0xFFFFFFFFL) | v;
		if (coffsetValid && ((t + 0x80000000L) < ctime)) {
			t += 0x100000000L;
		}
		if (!coffsetValid || ((t + coffset) < outTime)) {
			coffset = (outTime + ((t - outTime) & 0x7FFF)) - t;
			coffsetValid = true;
		}
		ctime = t;
		ctimeSent = false;
	}

	/** Puts the time of the stream out if it changed: wrap words, then a timestamp word. */
	private void sendTime() {
		if (ctimeSent) {
			return;
		}
		ctimeSent = true;
		if (!coffsetValid) { // stream joined without its start
			coffset = outTime - ctime;
			coffsetValid = true;
		}
		final long t = ctime + coffset;
		long wraps = (t >> 15) - outWraps;
		while (wraps > 0) {
			final int k = (int) Math.min(wraps, 0x0FFF);
			ensureOut(outCount + 84);
			out[outCount++] = (short) (0x7000 | k);
			wraps -= k;
			outWraps += k;
		}
		out[outCount++] = (short) (0x8000 | (int) (t & 0x7FFF));
		outTime = t;
	}

	private void ensureOut(final int capacity) {
		if (capacity > out.length) {
			final short[] n = new short[Math.max(capacity, out.length * 2)];
			System.arraycopy(out, 0, n, 0, outCount);
			out = n;
		}
	}
}
