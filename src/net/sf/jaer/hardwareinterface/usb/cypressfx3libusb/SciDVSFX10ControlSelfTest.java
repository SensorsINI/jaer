/*
 * SciDVSFX10ControlSelfTest.java
 *
 * Hardware-free test of the request order of the SciDVS-FX10 board: stream
 * start, stream stop, and the close paths of SciDVSFX10HardwareInterface
 * against a fake device that records every vendor request and every cancel of
 * the bulk reads. Also checks that USB IDs 152A:8415 and 152A:841E (pre-release
 * firmware) select the SciDVSFX10 chip class whatever class is stored.
 *
 * Run (after `ant jar`), with a private preferences root:
 *   java -Djava.awt.headless=true -Djava.util.prefs.userRoot=/tmp/jprefs -cp "dist/jAER.jar:jars/*:lib/*" \
 *     net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.SciDVSFX10ControlSelfTest
 * No USB device is opened. Exit status 0 and "PASS" when every check succeeds.
 */
package net.sf.jaer.hardwareinterface.usb.cypressfx3libusb;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import eu.seebetter.ini.chips.davis.DAVIS240C;
import eu.seebetter.ini.chips.davis.SciDVS;
import eu.seebetter.ini.chips.davis.SciDVSFX10;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;
import net.sf.jaer.hardwareinterface.usb.LiveDeviceChipDetector;

public final class SciDVSFX10ControlSelfTest {

	private static int failures = 0;
	private static int checks = 0;
	private static final Logger QUIET = Logger.getAnonymousLogger();

	private SciDVSFX10ControlSelfTest() {
	}

	private static void check(final boolean ok, final String what) {
		checks++;
		if (!ok) {
			failures++;
			System.out.println("FAIL: " + what);
		}
	}

	private static void checkLog(final List<String> log, final String what, final String... expected) {
		final boolean ok = log.equals(Arrays.asList(expected));
		check(ok, what + (ok ? "" : ": got " + log + ", expected " + Arrays.asList(expected)));
	}

	/** Records every request; answers statistics and the hold read; fails from request number failFrom on. */
	static final class FakeDevice implements SciDVSFX10StreamControl.Port {

		final List<String> log = new ArrayList<>();
		int mode = 3;
		boolean fpgaPresent = true;
		/** When false, request 0xC1 is recorded and the reported mode stays unchanged. */
		boolean acceptMode = true;
		int hold = 0;
		int failFrom = Integer.MAX_VALUE;
		int requests = 0;

		private void count(final String what) throws HardwareInterfaceException {
			log.add(what);
			if (++requests >= failFrom) {
				throw new HardwareInterfaceException("fake device: LIBUSB_ERROR_NO_DEVICE");
			}
		}

		@Override
		public void out(final byte request, final short value, final short index, final byte[] data)
			throws HardwareInterfaceException {
			final int r = request & 0xFF;
			if (r == 0xCB) {
				final int v = ((data[0] & 0xFF) << 24) | ((data[1] & 0xFF) << 16) | ((data[2] & 0xFF) << 8) | (data[3] & 0xFF);
				count("raw " + value + "/" + index + "=" + v);
				if ((value == 9) && (index == 43)) {
					hold = v;
				}
			}
			else if (r == 0xC0) {
				count(value != 0 ? "run" : "stop");
			}
			else if (r == 0xC1) {
				count("link mode " + value + " divider " + index);
				if (acceptMode) {
					mode = value;
				}
			}
			else {
				count(String.format("out %02X %d/%d", r, value, index));
			}
		}

		@Override
		public byte[] in(final byte request, final short value, final short index, final int length)
			throws HardwareInterfaceException {
			final int r = request & 0xFF;
			final byte[] b = new byte[length];
			if (r == 0xC4) {
				count("statistics");
				final int w5 = mode | (fpgaPresent ? 0x80000000 : 0) | (mode == 3 ? 0x40000000 : 0);
				for (int k = 0; k < 4; k++) {
					b[20 + k] = (byte) (w5 >>> (8 * k)); // little-endian word 5
				}
			}
			else if (r == 0xCB) {
				count("read " + value + "/" + index);
				if ((value == 9) && (index == 43)) {
					b[3] = (byte) hold; // big-endian
				}
			}
			else {
				count(String.format("in %02X %d/%d", r, value, index));
			}
			return b;
		}
	}

	// ------------------------------------------------------------ sequences

	static void testStartOrder() throws Exception {
		final FakeDevice d = new FakeDevice();
		d.mode = 0;
		d.hold = 1;
		SciDVSFX10StreamControl.start(d, QUIET, 0, () -> d.log.add("READS QUEUED"));
		checkLog(d.log, "start from a stopped link with the chip in hold", "statistics", "link mode 3 divider 5", "statistics",
			"read 9/43", "raw 9/43=0", "READS QUEUED", "run");

		final FakeDevice e = new FakeDevice();
		SciDVSFX10StreamControl.start(e, QUIET, 0, () -> e.log.add("READS QUEUED"));
		checkLog(e.log, "start with the link running: no link request, run request last", "statistics", "read 9/43", "READS QUEUED",
			"run");

		final FakeDevice f = new FakeDevice();
		f.mode = 0;
		f.fpgaPresent = false;
		boolean thrown = false;
		try {
			SciDVSFX10StreamControl.start(f, QUIET, 0, () -> f.log.add("READS QUEUED"));
		}
		catch (final HardwareInterfaceException ex) {
			thrown = true;
		}
		check(thrown && !f.log.contains("READS QUEUED") && !f.log.contains("run"), "no FPGA logic: no reads, no run request");

		final FakeDevice stayed = new FakeDevice();
		stayed.mode = 0;
		stayed.acceptMode = false;
		check(!SciDVSFX10StreamControl.start(stayed, QUIET, 0, () -> stayed.log.add("READS QUEUED")),
			"mode stays 0: start returns false");
		check(!stayed.log.contains("READS QUEUED") && !stayed.log.contains("run"),
			"mode stays 0: no reads, no run request");

		final FakeDevice g = new FakeDevice();
		thrown = false;
		try {
			SciDVSFX10StreamControl.start(g, QUIET, 0, () -> {
				throw new HardwareInterfaceException("reads not queued");
			});
		}
		catch (final HardwareInterfaceException ex) {
			thrown = true;
		}
		check(thrown && !g.log.contains("run"), "reads not queued: no run request");
	}

	static void testStopOrder() throws Exception {
		final FakeDevice d = new FakeDevice();
		check(SciDVSFX10StreamControl.stop(d, true, QUIET) == SciDVSFX10StreamControl.STOP_STEPS_CLOSE, "close stop: all requests done");
		checkLog(d.log, "close stop order", "stop", "raw 2/4=0", "raw 1/3=0", "raw 9/43=1");

		final FakeDevice p = new FakeDevice();
		check(SciDVSFX10StreamControl.stop(p, false, QUIET) == SciDVSFX10StreamControl.STOP_STEPS_PAUSE, "pause stop: all requests done");
		checkLog(p.log, "pause stop: stop request only", "stop");

		final FakeDevice gone = new FakeDevice();
		gone.failFrom = 1;
		check(SciDVSFX10StreamControl.stop(gone, true, QUIET) == 0, "device gone: 0 requests done");
		checkLog(gone.log, "device gone: one attempt, no retry", "stop");

		final FakeDevice late = new FakeDevice();
		late.failFrom = 2;
		check(SciDVSFX10StreamControl.stop(late, true, QUIET) == 1, "failure at the second request: 1 done");
		checkLog(late.log, "failure at the second request: sequence ends there", "stop", "raw 2/4=0");
	}

	static void testWireFormats() throws Exception {
		check(Arrays.equals(SciDVSFX10StreamControl.be32(0x01020304), new byte[] { 1, 2, 3, 4 }), "raw FPGA value is big-endian");
		final FakeDevice d = new FakeDevice();
		d.hold = 1;
		check(SciDVSFX10StreamControl.rawRead(d, (short) 9, (short) 43) == 1, "raw FPGA read parses big-endian");
		final int[] st = SciDVSFX10StreamControl.statistics(d);
		check(((st[5] & 0xFF) == 3) && ((st[5] & 0x80000000) != 0) && ((st[5] & 0x40000000) != 0), "statistics word 5 parses little-endian");
		check(SciDVSFX10StreamControl.releaseHold(d, QUIET) && (d.hold == 0), "hold released when set");
		check(!SciDVSFX10StreamControl.releaseHold(d, QUIET), "no hold write when the hold is already off");
	}

	// ------------------------------------------------------------ hardware interface on a fake device

	/** The hardware interface with its USB replaced: requests go to a FakeDevice, "open" is a flag. */
	static final class FakeInterface extends SciDVSFX10HardwareInterface {

		final FakeDevice dev = new FakeDevice();
		boolean open = true;

		FakeInterface() {
			super(null);
		}

		@Override
		protected SciDVSFX10StreamControl.Port controlPort() {
			return dev;
		}

		@Override
		public boolean isOpen() {
			return open;
		}

		/** A reader whose cancel of the bulk reads is recorded in the device log. */
		void attachReader() throws HardwareInterfaceException {
			setAeReader(new CypressFX3.AEReader(this) {
				@Override
				public boolean stopThread() {
					dev.log.add("READS CANCELLED");
					return super.stopThread();
				}
			});
			streamStopped = false; // as after a run request
			inEndpointEnabled = true;
		}
	}

	static void testInterfaceClosePaths() throws Exception {
		FakeInterface hi = new FakeInterface();
		hi.attachReader();
		hi.close();
		checkLog(hi.dev.log, "close(): stop, frames off, event readout off, hold, then the reads are cancelled; nothing after", "stop",
			"raw 2/4=0", "raw 1/3=0", "raw 9/43=1", "READS CANCELLED");
		check(hi.getAeReader() == null, "close(): reader released");

		hi = new FakeInterface();
		hi.attachReader();
		hi.setEventAcquisitionEnabled(false);
		checkLog(hi.dev.log, "acquisition disable (pause): stop request, then the reads are cancelled; chip untouched", "stop",
			"READS CANCELLED");
		check(!hi.isEventAcquisitionEnabled(), "acquisition disable: reported as disabled");
		hi.close();
		checkLog(hi.dev.log, "close after a pause: frames off, event readout off, hold (reads already gone)", "stop",
			"READS CANCELLED", "stop", "raw 2/4=0", "raw 1/3=0", "raw 9/43=1");

		hi = new FakeInterface();
		hi.attachReader();
		hi.stopAEReader();
		checkLog(hi.dev.log, "reader stop alone (sibling pause): stop request before the cancel", "stop", "READS CANCELLED");

		hi = new FakeInterface();
		hi.attachReader();
		hi.quiesceStreamingForUsbRestart();
		hi.resumeStreamingAfterUsbRestart();
		checkLog(hi.dev.log, "transfer session restart: stop before, run after", "stop", "run");

		hi = new FakeInterface();
		hi.attachReader();
		hi.dev.failFrom = 1; // device gone: every request fails
		final long t0 = System.nanoTime();
		hi.close();
		checkLog(hi.dev.log, "device gone: one failed stop request, reads cancelled, close completes, no retry", "stop",
			"READS CANCELLED");
		check((System.nanoTime() - t0) < 2_000_000_000L, "device gone: close returns within 2 s");

		hi = new FakeInterface();
		hi.attachReader();
		hi.stopStream(true, "JVM shutdown");
		checkLog(hi.dev.log, "JVM shutdown stop: full sequence with the reads left in flight", "stop", "raw 2/4=0", "raw 1/3=0",
			"raw 9/43=1");

		hi = new FakeInterface();
		hi.open = false;
		hi.close();
		check(hi.dev.log.isEmpty(), "close() of a closed interface sends nothing");

		hi = new FakeInterface();
		hi.spiConfigSend(CypressFX3.FPGA_USB, (short) 0, 1);
		check(hi.dev.log.isEmpty(), "USB.Run = 1 with no reads in flight sends no run request");
		hi.spiConfigSend(CypressFX3.FPGA_USB, (short) 0, 0);
		checkLog(hi.dev.log, "USB.Run = 0 sends the stop request", "stop");
		hi.spiConfigSend(CypressFX3.FPGA_USB, (short) 1, 8);
		hi.spiConfigSend(CypressFX3.FPGA_IMU, (short) 2, 1);
		check(hi.dev.log.size() == 1, "other bridge parameters and the IMU module never leave the host");

		check((hi.getUsbBuffers() == 48) && (hi.getUsbBufferBytes() == (256 * 1024)), "transfer sizing 48 x 256 KiB");
		final CypressFX3.AEReader r = hi.new AEReader(hi);
		check((r.getNumBuffers() == 48) && (r.getFifoSize() == (256 * 1024)), "a new reader takes the board's transfer sizing");
	}

	// ------------------------------------------------------------ chip class for USB IDs 152A:8415 and 152A:841E

	static void testChipClassSelection() {
		check((SciDVSFX10HardwareInterface.PID_FX10 == (short) 0x8415) && (SciDVSFX10HardwareInterface.PID_FX10_PRERELEASE == (short) 0x841E),
			"product IDs: 0x8415, and 0x841E for the pre-release firmware");
		check(SciDVSFX10HardwareInterface.isFx10Pid((short) 0x8415) && SciDVSFX10HardwareInterface.isFx10Pid((short) 0x841E)
			&& !SciDVSFX10HardwareInterface.isFx10Pid(DAViSFX3HardwareInterface.PID_FX3) && !SciDVSFX10HardwareInterface.isFx10Pid(SciDVSHardwareInterface.PID_FX2_GAER),
			"isFx10Pid accepts both product IDs and no other board");
		for (final short pid : new short[] { SciDVSFX10HardwareInterface.PID_FX10, SciDVSFX10HardwareInterface.PID_FX10_PRERELEASE }) {
			testChipClassSelection(pid);
		}
	}

	static void testChipClassSelection(final short pid) {
		final short vid = CypressFX3.VID;
		final String id = String.format("152A:%04X", pid & 0xFFFF);
		final List<Class<? extends AEChip>> fromDefaults = LiveDeviceChipDetector.findMatches(vid, pid,
			Arrays.asList(AEViewer.DEFAULT_CHIP_CLASS_NAMES));
		check((fromDefaults.size() == 1) && (fromDefaults.get(0) == SciDVSFX10.class),
			id + " has exactly one chip class among the default classes: SciDVSFX10 (got " + fromDefaults + ")");
		check(LiveDeviceChipDetector.findMatches(vid, pid, Arrays.asList(DAVIS240C.class.getName())).isEmpty(),
			id + ": a stored viewer list naming only DAVIS240C has no match, so the default list is searched");
		check(LiveDeviceChipDetector.declaresAnyUsbDevices(DAVIS240C.class) && !LiveDeviceChipDetector.declaresVidPid(DAVIS240C.class, vid, pid),
			"DAVIS240C declares USB IDs but not " + id + ": the viewer refuses to bind the camera to it");
		check(!LiveDeviceChipDetector.declaresVidPid(SciDVS.class, vid, pid), "SciDVS (FX3 board) does not claim " + id);
		check(LiveDeviceChipDetector.detectUnique(vid, pid, Arrays.asList(DAVIS240C.class.getName(), SciDVSFX10.class.getName())) == SciDVSFX10.class,
			id + ": unique match with both classes in the viewer list");
	}

	public static void main(final String[] args) throws Exception {
		Logger.getLogger("net.sf.jaer").setLevel(Level.WARNING);
		testStartOrder();
		testStopOrder();
		testWireFormats();
		testInterfaceClosePaths();
		testChipClassSelection();
		System.out.println((failures == 0 ? "PASS" : "FAILED") + ": " + (checks - failures) + "/" + checks + " checks");
		System.exit(failures == 0 ? 0 : 1);
	}
}
