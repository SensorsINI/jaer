/*
 * SciDVSFX10DecoderSelfTest.java
 *
 * Offline, hardware-free test of the SciDVS-FX10 stream path:
 * raw READOUT_V2 wide-link words -> SciDVSFX10WordConverter -> libcaer words
 * -> SciDVSFX10LibcaerDecoder -> jAER raw addresses.
 *
 * Run (after `ant jar`):
 *   java -cp "dist/jAER.jar:jars/*:lib/*" \
 *     net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.SciDVSFX10DecoderSelfTest [VECTOR_DIR] [--bench]
 * VECTOR_DIR (optional) holds fx10_raw.bin (32-bit LE wide-link words) and
 * fx10_libcaer.bin (16-bit LE libcaer words) written by the Python reference
 * converter (fx10-pcb session .cs/artifacts/bringup/compat/make_fx10_vectors.py);
 * the Java converter output must equal it bit for bit.
 * Exit status 0 and "PASS" when every check succeeds.
 */
package net.sf.jaer.hardwareinterface.usb.cypressfx3libusb;

import java.io.File;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import eu.seebetter.ini.chips.DavisChip;

public final class SciDVSFX10DecoderSelfTest {

	private static final int SX = 112, SY = 126; // DVS / APS geometry used for the decoder checks

	private static int failures = 0;
	private static int checks = 0;

	private SciDVSFX10DecoderSelfTest() {
	}

	private static void check(final boolean ok, final String what) {
		checks++;
		if (!ok) {
			failures++;
			System.out.println("FAIL: " + what);
		}
	}

	// ------------------------------------------------------------ stream builders

	/** Packs libcaer words into READOUT_V2 words the way the FPGA transmitter does. */
	static int[] packFx10(final List<Integer> ref, final Random rng, final int maxIdle) {
		final List<Integer> words = new ArrayList<>();
		int lastY = 0;
		for (final int wd : ref) {
			if ((wd & 0xE000) == 0x2000) {
				words.add((lastY << 16) | 0x2000 | (wd & 0x1FFF));
			}
			else if ((wd & 0xF000) == 0x1000) {
				lastY = wd & 0x7F; // absorbed by the transmitter
			}
			else {
				words.add(((wd >>> 9) << 16) | 0x1000 | (wd & 0x1FF));
			}
			final int idle = rng.nextInt(maxIdle + 1);
			for (int k = 0; k < idle; k++) {
				words.add(rng.nextInt(4) << 14); // idle with sync-circuit bits
			}
		}
		final int[] out = new int[words.size()];
		for (int i = 0; i < out.length; i++) {
			out[i] = words.get(i) | (rng.nextInt(4) << 14); // sync bits on every word
		}
		return out;
	}

	/** Expected converter output: row words only before the first event of a new row. */
	static short[] dedupRows(final List<Integer> ref) {
		final List<Integer> out = new ArrayList<>();
		int ly = -1, pending = -1;
		for (final int wd : ref) {
			if ((wd & 0xF000) == 0x1000) {
				pending = wd & 0x7F;
				continue;
			}
			if ((wd & 0xE000) == 0x2000) {
				if (pending != ly) {
					out.add(0x1000 | pending);
					ly = pending;
				}
			}
			out.add(wd);
		}
		final short[] s = new short[out.size()];
		for (int i = 0; i < s.length; i++) {
			s[i] = (short) (int) out.get(i);
		}
		return s;
	}

	static List<Integer> randomLibcaer(final Random rng, final int n) {
		final List<Integer> ref = new ArrayList<>();
		ref.add(0x8000);
		int t = 0;
		for (int i = 0; i < n; i++) {
			switch (rng.nextInt(6)) {
				case 0:
					t = Math.min(0x7FFF, t + 1 + rng.nextInt(50));
					ref.add(0x8000 | t);
					break;
				case 1:
				case 2: {
					ref.add(0x1000 | rng.nextInt(SY));
					final int k = 1 + rng.nextInt(3);
					for (int j = 0; j < k; j++) {
						ref.add(0x2000 | (rng.nextInt(28) << 8) | (1 + rng.nextInt(255)));
					}
					break;
				}
				case 3:
					ref.add(0x4000 | (rng.nextInt(512) << 1));
					break;
				case 4:
					ref.add(4);
					break;
				default:
					ref.add(0x7001);
					t = 0;
					ref.add(0x8000);
					break;
			}
		}
		return ref;
	}

	static byte[] toBytes(final int[] words) {
		final ByteBuffer b = ByteBuffer.allocate(words.length * 4).order(ByteOrder.LITTLE_ENDIAN);
		for (final int w : words) {
			b.putInt(w);
		}
		return b.array();
	}

	/** Feeds blob in random chunks; returns all converter output. */
	static short[] convertChunked(final SciDVSFX10WordConverter conv, final byte[] blob, final Random rng, final int maxChunk) {
		short[] acc = new short[1024];
		int n = 0;
		int i = 0;
		while (i < blob.length) {
			final int j = Math.min(blob.length, i + 1 + rng.nextInt(maxChunk));
			final int k = conv.convert(ByteBuffer.wrap(blob, i, j - i));
			if ((n + k) > acc.length) {
				final short[] a = new short[Math.max(n + k, acc.length * 2)];
				System.arraycopy(acc, 0, a, 0, n);
				acc = a;
			}
			System.arraycopy(conv.getOutput(), 0, acc, n, k);
			n += k;
			i = j;
		}
		final short[] out = new short[n];
		System.arraycopy(acc, 0, out, 0, n);
		return out;
	}

	static final class ListSink implements SciDVSFX10LibcaerDecoder.Sink {

		final List<int[]> ev = new ArrayList<>();

		@Override
		public boolean add(final int address, final int timestamp) {
			ev.add(new int[] { address, timestamp });
			return true;
		}
	}

	// ------------------------------------------------------------ tests

	static void testConverterRandomChunks() {
		final Random rng = new Random(1);
		final List<Integer> ref = randomLibcaer(rng, 20000);
		final byte[] blob = toBytes(packFx10(ref, rng, 3));
		final SciDVSFX10WordConverter conv = new SciDVSFX10WordConverter();
		final short[] out = convertChunked(conv, blob, rng, 4099);
		final short[] exp = dedupRows(ref);
		check(java.util.Arrays.equals(out, exp), "converter output equals the reference stream (" + out.length + " vs " + exp.length + ")");
		check(conv.malformedWords == 0, "no malformed words");
		check(conv.words == (blob.length / 4), "word count");
		check((conv.idleWords + conv.eventWords + conv.auxWords) == conv.words, "idle + event + aux = words");

		final SciDVSFX10WordConverter c1 = new SciDVSFX10WordConverter();
		final short[] out1 = convertChunked(c1, blob, rng, 1); // byte by byte: carry path
		check(java.util.Arrays.equals(out1, exp), "converter byte-by-byte equals the reference stream");
	}

	static void testSyncBitsAndMalformed() {
		final int[] w = { 0x4000, 0x8000, 0xC000, 0xC000 | 0x1000 | 0x1FF, 0x4000 | 0x2000 | 0x0F, 0x1000 | 0x200 };
		final SciDVSFX10WordConverter conv = new SciDVSFX10WordConverter();
		final int n = conv.convert(ByteBuffer.wrap(toBytes(w)));
		final short[] o = conv.getOutput();
		check((n == 4) && (o[0] == 0x01FF) && (o[1] == 0x1000) && (o[2] == 0x200F) && (o[3] == 0x0000),
			"sync bits never classify a word (n=" + n + ")");
		check(conv.malformedWords == 1, "aux word with bit 9 set is counted as malformed");
	}

	static void testTimestamps() {
		final short[] w = { (short) (0x8000 | 0x7FF0), 0x2001, 0x7001, 0x2002, (short) 0x8005, 0x2004, 0x7003, (short) 0x8001, 0x2008, 0x0001,
			0x2010, (short) 0x8002, 0x2020 };
		final SciDVSFX10LibcaerDecoder dec = new SciDVSFX10LibcaerDecoder(SX, SY, false, SX, SY, 0);
		final ListSink s = new ListSink();
		dec.decode(w, w.length, s);
		final int[] exp = { 0x7FF0, 0x8000, 0x8005, 0x20001, 0, 2 };
		boolean ok = s.ev.size() == exp.length;
		for (int i = 0; ok && (i < exp.length); i++) {
			ok = s.ev.get(i)[1] == exp[i];
		}
		check(ok, "timestamps across wraps and a reset");
		check((dec.wraps == 2) && (dec.timestampResets == 1) && (dec.timestampsBackwards == 0), "wrap/reset counters");
		final SciDVSFX10LibcaerDecoder d2 = new SciDVSFX10LibcaerDecoder(SX, SY, false, SX, SY, 0);
		d2.decode(new short[] { (short) (0x8000 | 0x7FF0), (short) 0x8010 }, 2, new ListSink());
		check(d2.timestampsBackwards == 1, "a lost wrap shows as time going backwards");
	}

	static void testGaerCoordinates() {
		// row 5, group 2, ON lane 1 (bit 5), OFF lane 3 (bit 3)
		final short[] w = { (short) (0x8000 | 100), 0x1005, (short) (0x2000 | (2 << 8) | (1 << 5) | (1 << 3)) };
		final SciDVSFX10LibcaerDecoder dec = new SciDVSFX10LibcaerDecoder(SX, SY, false, SX, SY, 0);
		final ListSink s = new ListSink();
		dec.decode(w, w.length, s);
		check(s.ev.size() == 2, "one G-AER word with two bits -> two events");
		if (s.ev.size() == 2) {
			final int a0 = s.ev.get(0)[0], a1 = s.ev.get(1)[0];
			// raw address: X field = sizeX-1-column, Y field = row data (sizeY-1-dvsLastY), as SciDVSHardwareInterface
			check((((a0 & DavisChip.XMASK) >>> DavisChip.XSHIFT) == (SX - 1 - 11)) && (((a0 & DavisChip.YMASK) >>> DavisChip.YSHIFT) == 5)
				&& ((a0 & DavisChip.POLMASK) == 0), "OFF event at column 11, row 5");
			check((((a1 & DavisChip.XMASK) >>> DavisChip.XSHIFT) == (SX - 1 - 9)) && (((a1 & DavisChip.YMASK) >>> DavisChip.YSHIFT) == 5)
				&& ((a1 & DavisChip.POLMASK) != 0), "ON event at column 9, row 5");
			check((s.ev.get(0)[1] == 100) && (s.ev.get(1)[1] == 100), "event timestamps");
		}
		final SciDVSFX10LibcaerDecoder d2 = new SciDVSFX10LibcaerDecoder(SX, SY, false, SX, SY, 0);
		final ListSink s2 = new ListSink();
		d2.decode(new short[] { (short) (0x1000 | 200), (short) (0x2000 | (31 << 8) | 0xFF) }, 2, s2);
		check(s2.ev.isEmpty() && (d2.outOfRange == 2), "out-of-range row and group dropped");
	}

	static void testFrameAndExtInputThroughConverter() {
		final Random rng = new Random(3);
		final List<Integer> ref = new ArrayList<>();
		ref.add(0x8000 | 1);
		ref.add(8); // global shutter frame start
		ref.add(0x6000 | 0x155);
		ref.add(0x5100);
		ref.add(14);
		ref.add(15);
		for (int rt = 11; rt <= 12; rt++) {
			for (int x = 0; x < SX; x++) {
				ref.add(rt);
				for (int y = 0; y < SY; y++) {
					ref.add(0x4000 | ((((x * 7) + y + (rt == 11 ? 300 : 0)) % 512) << 1));
				}
				ref.add(13);
				if ((x % 17) == 0) {
					ref.add(0x8000 | (x + 2));
					ref.add(0x1000 | (x % SY));
					ref.add(0x2000 | (3 << 8) | 0x81);
				}
			}
		}
		ref.add(10);
		ref.add(3); // external input rising edge
		final byte[] blob = toBytes(packFx10(ref, rng, 5));
		final SciDVSFX10WordConverter conv = new SciDVSFX10WordConverter();
		final short[] lib = convertChunked(conv, blob, rng, 70000);
		final SciDVSFX10LibcaerDecoder dec = new SciDVSFX10LibcaerDecoder(SX, SY, false, SX, SY, 0);
		final ListSink s = new ListSink();
		dec.decode(lib, lib.length, s);
		check(dec.apsFrames == 1, "one frame");
		check(dec.apsSamples == (2L * SX * SY), "all " + (2 * SX * SY) + " samples decoded (" + dec.apsSamples + ")");
		check((dec.apsFrameErrors == 0) && (dec.apsColumnErrors == 0), "no frame or column count errors");
		check(dec.extInputs == 1, "external input decoded");
		check(s.ev.get(s.ev.size() - 1)[0] == (DavisChip.EXTERNAL_INPUT_EVENT_ADDR + 3), "external input address");
		// first sample: reset read, column 0, row 0 -> APS address with y = SY-1, x = 0
		int firstAps = -1;
		for (final int[] e : s.ev) {
			if ((e[0] & DavisChip.ADDRESS_TYPE_APS) != 0) {
				firstAps = e[0];
				break;
			}
		}
		check((firstAps != -1) && (((firstAps & DavisChip.YMASK) >>> DavisChip.YSHIFT) == (SY - 1))
			&& (((firstAps & DavisChip.XMASK) >>> DavisChip.XSHIFT) == 0) && ((firstAps & DavisChip.ADC_DATA_MASK) == (300 << 1)),
			"first APS sample position and value");
	}

	/**
	 * Compressed stream captured from the camera (words.bin, 32-bit little-endian) against the events of the
	 * reference decoder evcodec.py (events.bin: 32-bit time, row, column, polarity per event, time from the first
	 * absolute time token): same events and same times, in random chunk sizes.
	 */
	static void testCompressed(final File dir) throws Exception {
		final byte[] blob = Files.readAllBytes(new File(dir, "words.bin").toPath());
		final ByteBuffer e = ByteBuffer.wrap(Files.readAllBytes(new File(dir, "events.bin").toPath())).order(java.nio.ByteOrder.LITTLE_ENDIAN);
		final int n = e.capacity() / 16;
		final SciDVSFX10WordConverter conv = new SciDVSFX10WordConverter();
		final short[] lib = convertChunked(conv, blob, new Random(7), 40000);
		final java.util.HashMap<Long, Integer> want = new java.util.HashMap<>(n * 2);
		final int t0 = e.getInt(0);
		for (int i = 0; i < n; i++) {
			want.merge((((long) (e.getInt(i * 16) - t0)) << 16) | (e.getInt((i * 16) + 4) << 8) | (e.getInt((i * 16) + 12) << 7)
				| e.getInt((i * 16) + 8), 1, Integer::sum);
		}
		long wraps = 0, t = 0, first = -1, count = 0, wrong = 0, back = 0, last = 0;
		int row = 0;
		for (final short s : lib) {
			final int w = s & 0xFFFF;
			if ((w & 0x8000) != 0) {
				t = (wraps << 15) + (w & 0x7FFF);
			}
			else if ((w & 0xF000) == 0x7000) {
				wraps += w & 0xFFF;
				t = wraps << 15;
			}
			else if ((w & 0xF000) == 0x1000) {
				row = w & 0xFF;
			}
			else if ((w & 0xE000) == 0x2000) {
				if (first < 0) {
					first = t;
				}
				if (t < last) {
					back++;
				}
				last = t;
				for (int b = 0; b < 8; b++) {
					if ((w & (1 << b)) != 0) {
						count++;
						final long key = ((t - first) << 16) | (row << 8) | ((b >> 2) << 7) | ((((w >> 8) & 31) * 4) + (b & 3));
						final Integer k = want.get(key);
						if ((k == null) || (k == 0)) {
							wrong++;
						}
						else {
							want.put(key, k - 1);
						}
					}
				}
			}
		}
		check((count == n) && (wrong == 0) && (back == 0) && (conv.malformedWords == 0) && (conv.compressedBreaks == 0),
			"compressed capture: " + count + " of " + n + " events, " + wrong + " wrong, " + back + " backwards, " + conv.compressedBreaks
				+ " breaks, " + conv.malformedWords + " malformed");
	}

	static void testPythonVectors(final File dir) throws Exception {
		final byte[] raw = Files.readAllBytes(new File(dir, "fx10_raw.bin").toPath());
		final byte[] lib = Files.readAllBytes(new File(dir, "fx10_libcaer.bin").toPath());
		final SciDVSFX10WordConverter conv = new SciDVSFX10WordConverter();
		final short[] out = convertChunked(conv, raw, new Random(5), 65536);
		final ByteBuffer lb = ByteBuffer.wrap(lib).order(ByteOrder.LITTLE_ENDIAN);
		final short[] exp = new short[lib.length / 2];
		lb.asShortBuffer().get(exp);
		check(java.util.Arrays.equals(out, exp), "bit-exact with the Python reference converter (" + out.length + " / " + exp.length
			+ " words from " + (raw.length / 4) + " wide-link words)");
	}

	static void benchmark() {
		final Random rng = new Random(7);
		final int words = 1 << 18; // 1 MiB transfers
		final byte[][] bufs = new byte[16][];
		int tick = 0;
		for (int k = 0; k < bufs.length; k++) {
			final int[] w = new int[words];
			for (int i = 0; i < words; i++) {
				w[i] = rng.nextInt(4) << 14;
				final int r = rng.nextInt(1000);
				if (r == 0) {
					w[i] |= (rng.nextInt(112) << 16) | 0x2000 | (rng.nextInt(28) << 8) | (1 + rng.nextInt(255));
				}
				else if (r == 1) { // monotonic timestamps with a wrap word every 2^15 ticks
					tick++;
					final int lib = ((tick & 0x7FFF) == 0) ? 0x7001 : (0x8000 | (tick & 0x7FFF));
					w[i] |= ((lib >>> 9) << 16) | 0x1000 | (lib & 0x1FF);
				}
			}
			bufs[k] = toBytes(w);
		}
		final SciDVSFX10WordConverter conv = new SciDVSFX10WordConverter();
		final SciDVSFX10LibcaerDecoder dec = new SciDVSFX10LibcaerDecoder(SX, SY, false, SX, SY, 0);
		final SciDVSFX10LibcaerDecoder.Sink sink = (a, t) -> true;
		for (int warm = 0; warm < 20; warm++) {
			for (final byte[] b : bufs) {
				dec.decode(conv.getOutput(), conv.convert(ByteBuffer.wrap(b)), sink);
			}
		}
		final long t0 = System.nanoTime();
		long bytes = 0;
		while ((System.nanoTime() - t0) < 2_000_000_000L) {
			for (final byte[] b : bufs) {
				dec.decode(conv.getOutput(), conv.convert(ByteBuffer.wrap(b)), sink);
				bytes += b.length;
			}
		}
		final double s = (System.nanoTime() - t0) / 1e9;
		System.out.println(String.format("throughput (convert + decode, 0.2 %% non-idle words, one thread): %.0f MB/s", bytes / s / 1e6));
	}

	public static void main(final String[] args) throws Exception {
		testConverterRandomChunks();
		testSyncBitsAndMalformed();
		testTimestamps();
		testGaerCoordinates();
		testFrameAndExtInputThroughConverter();
		boolean bench = false;
		for (final String a : args) {
			if ("--bench".equals(a)) {
				bench = true;
			}
			else if (a.startsWith("--compressed=")) {
				testCompressed(new File(a.substring(13)));
			}
			else {
				testPythonVectors(new File(a));
			}
		}
		if (bench) {
			benchmark();
		}
		System.out.println((failures == 0 ? "PASS" : "FAILED") + ": " + (checks - failures) + "/" + checks + " checks");
		System.exit(failures == 0 ? 0 : 1);
	}
}
