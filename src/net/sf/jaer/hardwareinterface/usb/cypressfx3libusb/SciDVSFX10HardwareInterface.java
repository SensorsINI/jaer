/*
 * SciDVSFX10HardwareInterface.java
 *
 * Hardware interface for the SciDVS-FX10 camera board: Infineon EZ-USB FX10
 * (CYUSB4014) USB controller + XC7S50 FPGA running the SciDVS logic,
 * VID 0x152A PID 0x8415 (0x841E with firmware before 2026-12-04).
 */
package net.sf.jaer.hardwareinterface.usb.cypressfx3libusb;

import java.nio.ByteBuffer;


import org.usb4java.Device;
import org.usb4java.LibUsb;

import eu.seebetter.ini.chips.davis.DavisConfig;
import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;

/**
 * SciDVS-FX10 board.
 *
 * <p>
 * Transport: the FX10 clocks the FPGA with its 96 MHz wide link (request 0xC1,
 * mode 3, divider 5) and streams one raw 32-bit little-endian word per clock
 * on bulk endpoint 0x81 (384 MB/s over a 10 Gb/s link), most of them idle. The
 * FPGA sends READOUT_V2 words: G-AER event words plus auxiliary words that
 * carry every other word of the ECP3 libcaer stream. The reader converts them
 * to that 16-bit stream ({@link SciDVSFX10WordConverter}) and decodes it with
 * the FX3 SciDVS rules ({@link SciDVSFX10LibcaerDecoder}): DVS events, device
 * timestamps with wraps, external input and APS frames, in the same raw
 * address format as {@link SciDVSHardwareInterface}, so the {@code SciDVS} /
 * {@code SciDVSFX10} chip classes display them unchanged.
 * </p>
 * <p>
 * Configuration: every bias and FPGA value goes out as request 0xBF (module,
 * parameter, 4 bytes big-endian), which the firmware forwards to the FPGA for
 * modules 0, 1, 2, 4, 5, 6. Module 3 (IMU, not in this FPGA) and module 9
 * (the FPGA's FX10 bridge on this board) are never written from here; USB.Run
 * (9/0) is sent as request 0xC0 instead. Exposure and frame interval are
 * scaled to ADC clock cycles as on the FX3 board.
 * </p>
 * <p>
 * Requests used: 0xBF, 0xC0, 0xC1 (only mode 3 with divider 5, and only when
 * the firmware statistics do not already report mode 3), 0xC2 (timestamp
 * reset pulse 0/2), 0xC4, 0xCB (raw FPGA access, only for the chip hold 9/43
 * and for frames off 2/4 and event readout off 1/3 on close). Never sent:
 * modes 0-2 (they stop the FPGA clock and lose the chip configuration), other
 * dividers, 0xB2 device reset, the dev-kit emulator test-pattern writes.
 * </p>
 * <p>
 * Start and stop order ({@link SciDVSFX10StreamControl}): wide link, chip hold
 * released, bulk reads queued, then the run request. On every path that
 * cancels the bulk reads (viewer close, chip class change, interface close,
 * pause for playback, buffer resize, device error, JVM shutdown) the stop
 * request goes out first, with the reads still in flight; on the close paths
 * frames and event readout are switched off and the chip is put in hold as
 * well. No USB reset is issued on open or close.
 * </p>
 * <p>
 * Moving to jAER main: main has no FX10 classes; copy this class,
 * {@link SciDVSFX10WordConverter}, {@link SciDVSFX10LibcaerDecoder}, the chip
 * class {@code SciDVSFX10} and the factory lines for PID 0x8415 and 0x841E. On main the
 * decoder can be replaced by its {@code SciDVSGaerDecoder} (same libcaer rules)
 * fed with the converter output.
 * </p>
 *
 * @author rpgraca + Claude
 */
public class SciDVSFX10HardwareInterface extends CypressFX3Biasgen {

	/**
	 * USB product ID of the SciDVS-FX10 board (VID is the Thesycon 0x152A). Cameras
	 * with this ID also report a serial number string (16 hexadecimal digits).
	 */
	static public final short PID_FX10 = (short) 0x8415;

	/**
	 * Pre-release product ID: firmware before 2026-12-04 enumerates with it and
	 * without a serial number. It is the DVS132S in libcaer, so it is kept only
	 * until every camera carries the new firmware.
	 */
	static public final short PID_FX10_PRERELEASE = (short) 0x841E;

	/** True for both product IDs of the SciDVS-FX10 board. */
	public static boolean isFx10Pid(final short pid) {
		return (pid == PID_FX10) || (pid == PID_FX10_PRERELEASE);
	}

	public static final byte VR_RUN_STOP = SciDVSFX10StreamControl.VR_RUN_STOP;
	public static final byte VR_MODE_SELECT = SciDVSFX10StreamControl.VR_MODE_SELECT;
	public static final byte VR_STATISTICS = SciDVSFX10StreamControl.VR_STATISTICS;

	/** Wide-link capture mode of request 0xC1. */
	public static final int MODE_WIDE_LINK = SciDVSFX10StreamControl.MODE_WIDE_LINK;
	/** 480 MHz / 5 = 96 MHz: the FPGA needs 95-105 MHz on its clock input. */
	public static final int CLOCK_DIVIDER = SciDVSFX10StreamControl.CLOCK_DIVIDER;
	/** Wait after a wide-link start before the statistics are read again. */
	private static final long LINK_SETTLE_MS = 300;
	/** Longest time the JVM shutdown waits for the stop sequence. */
	private static final long SHUTDOWN_STOP_TIMEOUT_MS = 3000;
	/** FPGA logic revision (6/0) of the SciDVS logic. */
	public static final int REQUIRED_LOGIC_REVISION = 18;

	/** Bulk IN endpoint of the FX10 (the FX3 boards use 0x82). */
	public final static byte FX10_DATA_ENDPOINT_ADDRESS = (byte) 0x81;

	/**
	 * USB transfers kept in flight and their size. 96 x 128 KiB = 12 MiB, inside
	 * Linux's default 16 MB usbfs limit. The camera ends a USB packet at the
	 * latest 1 ms after an event, and every such packet ends a transfer, so the
	 * number of transfers sets how long the host may pause at normal rates.
	 */
	private int usbBuffers = CypressFX3.prefs.getInt("SciDVSFX10.usbBuffers", 96);
	private int usbBufferBytes = CypressFX3.prefs.getInt("SciDVSFX10.usbBufferBytes", 128 * 1024);

	/** First FPGA image with packet framing: from it on the compressed stream may be used on the USB link. */
	private static final int VERSION_PACKET_FRAMING = 0x5837000F;
	private static final short PARAM_BRIDGE_MODE = 0, PARAM_BRIDGE_VERSION = 42;
	private static final int MODE_READOUT = 1, MODE_READOUT_COMPRESSED = 4;
	/** Stream format written last (bridge mode), 0 = not yet written. */
	private int streamFormat = 0;

	private boolean updatedRealClockValues = false;

	/** False from a run request until the next completed stop request. */
	volatile boolean streamStopped = true;
	/** Set when a stop sequence got no answer at its first request: no further stop attempt until the next open. */
	private volatile boolean controlDead = false;
	private Thread shutdownHook = null;

	/** The vendor requests of the start and stop sequences, on this device. */
	private final SciDVSFX10StreamControl.Port usbPort = new SciDVSFX10StreamControl.Port() {
		@Override
		public void out(final byte request, final short value, final short index, final byte[] data)
			throws HardwareInterfaceException {
			if ((data == null) || (data.length == 0)) {
				sendVendorRequest(request, value, index);
			}
			else {
				sendVendorRequest(request, value, index, data);
			}
		}

		@Override
		public byte[] in(final byte request, final short value, final short index, final int length)
			throws HardwareInterfaceException {
			final ByteBuffer buf = sendVendorRequestIN(request, value, index, length);
			final byte[] b = new byte[length];
			for (int i = 0; i < length; i++) {
				b[i] = buf.get(i);
			}
			return b;
		}
	};
	public float logicClockFreq = 100.0f;
	public float adcClockFreq = 60.0f;
	public float usbClockFreq = 96.0f;

	protected SciDVSFX10HardwareInterface(final Device device) {
		super(device);
		// Transfer sizing of this board only; the shared CypressFX3 preferences are not touched.
		setSessionUsbBuffers(usbBufferBytes, usbBuffers);
	}

	@Override
	public String getTypeName() {
		return "SciDVSFX10";
	}

	public int getUsbBuffers() {
		return usbBuffers;
	}

	public void setUsbBuffers(final int n) {
		usbBuffers = Math.max(2, n);
		CypressFX3.prefs.putInt("SciDVSFX10.usbBuffers", usbBuffers);
		setSessionUsbBuffers(usbBufferBytes, usbBuffers);
	}

	public int getUsbBufferBytes() {
		return usbBufferBytes;
	}

	public void setUsbBufferBytes(final int n) {
		usbBufferBytes = Math.max(16384, n & ~1023);
		CypressFX3.prefs.putInt("SciDVSFX10.usbBufferBytes", usbBufferBytes);
		setSessionUsbBuffers(usbBufferBytes, usbBuffers);
	}

	/** The port the start and stop sequences use; a test replaces it with a fake device. */
	protected SciDVSFX10StreamControl.Port controlPort() {
		return usbPort;
	}

	/** Reads the 32-byte statistics block (request 0xC4) as 8 little-endian uint32 words. */
	public synchronized int[] getStatistics() throws HardwareInterfaceException {
		return SciDVSFX10StreamControl.statistics(controlPort());
	}

	/**
	 * Makes sure the FX10 runs the wide link, so that the FPGA has its clock
	 * before any configuration or run request, and releases a chip hold left by
	 * a previous close or by another host. This board's firmware enumerates as
	 * USB 2.10; mode 3 is sent at High Speed as well as at SuperSpeed.
	 */
	private void ensureWideLinkAndChipReleased() throws HardwareInterfaceException {
		SciDVSFX10StreamControl.ensureWideLink(controlPort(), CypressFX3.log, SciDVSFX10HardwareInterface.LINK_SETTLE_MS);
		try {
			SciDVSFX10StreamControl.releaseHold(controlPort(), CypressFX3.log);
		}
		catch (final HardwareInterfaceException e) {
			// Firmware without the raw FPGA request: it releases the hold itself at the first configuration write.
			CypressFX3.log.warning("SciDVSFX10: chip hold state not read (" + e.getMessage() + ")");
		}
	}

	/** True while control requests can reach the device. */
	protected boolean canSendControl() {
		return isOpen() && !isUsbLinkDead() && !controlDead;
	}

	/**
	 * Stop request, to be called BEFORE the bulk reads are cancelled. Never
	 * throws; ends at the first request that fails.
	 *
	 * @param quiesceChip true on close: frames off, event readout off and chip hold as well.
	 * @return true when the stream is stopped (now or already).
	 */
	protected synchronized boolean stopStream(final boolean quiesceChip, final String why) {
		if (!canSendControl()) {
			CypressFX3.log.info("SciDVSFX10: no stop sequence on " + why + ": device not open or not answering");
			return false;
		}
		if (streamStopped && !quiesceChip) {
			return true;
		}
		final int steps = quiesceChip ? SciDVSFX10StreamControl.STOP_STEPS_CLOSE : SciDVSFX10StreamControl.STOP_STEPS_PAUSE;
		final int done = SciDVSFX10StreamControl.stop(controlPort(), quiesceChip, CypressFX3.log);
		if (done >= 1) {
			streamStopped = true;
		}
		else {
			controlDead = true; // device gone or control endpoint not answering: one attempt only
		}
		CypressFX3.log.info(String.format("SciDVSFX10: stop sequence on %s: %d of %d requests (stop request%s)", why, done, steps,
			quiesceChip ? ", frames off, event readout off, chip hold" : ""));
		return done >= 1;
	}

	@Override
	synchronized public void sendConfiguration(final net.sf.jaer.biasgen.Biasgen biasgen) throws HardwareInterfaceException {
		ensureWideLinkAndChipReleased();
		if ((biasgen != null) && (biasgen instanceof DavisConfig)) {
			((DavisConfig) biasgen).sendConfiguration();
		}
	}

	/**
	 * Modules 3 and 9 never leave the host: the FPGA has no IMU, and module 9
	 * is the FPGA's FX10 bridge on this board (a stray write could switch the
	 * lanes off). USB.Run (9/0) becomes request 0xC0: stop always, run only
	 * while the bulk reads are in flight (the reader start sends the run
	 * request itself, after it has queued the reads).
	 */
	@Override
	public synchronized void spiConfigSend(final short moduleAddr, final short paramAddr, final int param)
		throws HardwareInterfaceException {
		if (moduleAddr == CypressFX3.FPGA_USB) {
			if (paramAddr == 0) {
				if (param == 0) {
					controlPort().out(SciDVSFX10HardwareInterface.VR_RUN_STOP, (short) 0, (short) 0, null);
					streamStopped = true;
				}
				else if (isAeReaderTransferAlive()) {
					controlPort().out(SciDVSFX10HardwareInterface.VR_RUN_STOP, (short) 1, (short) 0, null);
					streamStopped = false;
				}
			}
			return;
		}
		if (moduleAddr == CypressFX3.FPGA_IMU) {
			return;
		}
		// The compressed stream carries no frames: leave it before the first frame starts, return to it after the last.
		final boolean framesSwitched = (moduleAddr == CypressFX3.FPGA_APS) && (paramAddr == SciDVSFX10StreamControl.PARAM_APS_RUN)
			&& (streamFormat != 0);
		if (framesSwitched && (param != 0)) {
			selectStreamFormat(true);
		}
		super.spiConfigSend(moduleAddr, paramAddr, param);
		if (framesSwitched && (param == 0)) {
			selectStreamFormat(false);
		}
	}

	/**
	 * USB 2 carries about 43 MB/s, so the events are sent compressed there (1 to
	 * 4 bytes per event, no loss of information). Frames are not part of the
	 * compressed stream: with frames on, and at USB 3, the uncompressed words
	 * are used. The converter accepts both formats in any order.
	 */
	private void selectStreamFormat(final boolean framesOn) throws HardwareInterfaceException {
		final boolean usb2 = LibUsb.getDeviceSpeed(device) <= LibUsb.SPEED_HIGH;
		int mode = SciDVSFX10HardwareInterface.MODE_READOUT;
		if (usb2 && !framesOn) {
			final int version = SciDVSFX10StreamControl.rawRead(controlPort(), SciDVSFX10StreamControl.MODULE_BRIDGE,
				SciDVSFX10HardwareInterface.PARAM_BRIDGE_VERSION);
			if (((version >>> 16) == (SciDVSFX10HardwareInterface.VERSION_PACKET_FRAMING >>> 16))
				&& (version >= SciDVSFX10HardwareInterface.VERSION_PACKET_FRAMING)) {
				mode = SciDVSFX10HardwareInterface.MODE_READOUT_COMPRESSED;
			}
		}
		SciDVSFX10StreamControl.rawWrite(controlPort(), SciDVSFX10StreamControl.MODULE_BRIDGE,
			SciDVSFX10HardwareInterface.PARAM_BRIDGE_MODE, mode);
		if (mode != streamFormat) {
			CypressFX3.log.info("SciDVSFX10: " + (usb2 ? "USB 2" : "USB 3") + " link, "
				+ ((mode == SciDVSFX10HardwareInterface.MODE_READOUT_COMPRESSED) ? "compressed" : "uncompressed") + " event stream");
		}
		streamFormat = mode;
	}

	private void getRealClockValues() {
		try {
			final int logicFreq = spiConfigReceive(CypressFX3.FPGA_SYSINFO, (short) 3);
			final int adcFreq = spiConfigReceive(CypressFX3.FPGA_SYSINFO, (short) 4);
			final int usbFreq = spiConfigReceive(CypressFX3.FPGA_SYSINFO, (short) 5);
			final int clockDeviation = spiConfigReceive(CypressFX3.FPGA_SYSINFO, (short) 6);
			if (clockDeviation > 0) {
				logicClockFreq = (float) (logicFreq * (clockDeviation / 1000.0));
				adcClockFreq = (float) (adcFreq * (clockDeviation / 1000.0));
				usbClockFreq = (float) (usbFreq * (clockDeviation / 1000.0));
			}
		}
		catch (final HardwareInterfaceException e) {
			// keep the defaults
		}
		CypressFX3.log.info(String.format("SciDVSFX10: clock frequencies - logic %f, ADC %f, USB %f MHz", logicClockFreq,
			adcClockFreq, usbClockFreq));
	}

	/** Exposure (2/12) and frame interval (2/13) are microseconds on the host and ADC-clock cycles in the FPGA. */
	@Override
	protected int adjustHWParam(final short moduleAddr, final short paramAddr, final int param) {
		if ((moduleAddr == CypressFX3.FPGA_APS) && ((paramAddr == 12) || (paramAddr == 13))) {
			if (!updatedRealClockValues) {
				getRealClockValues();
				updatedRealClockValues = true;
			}
			return (int) (param * adcClockFreq);
		}
		return param;
	}

	@Override
	synchronized public void open() throws HardwareInterfaceException {
		final boolean wasOpen = isOpen();
		super.open();
		if (!wasOpen && isOpen()) {
			streamStopped = true;
			controlDead = false;
			streamFormat = 0;
			installShutdownHook();
		}
	}

	/**
	 * A JVM that ends (TERM, exit) with the camera open stops the stream and
	 * puts the chip in hold before the process releases the device.
	 */
	private void installShutdownHook() {
		if (shutdownHook != null) {
			return;
		}
		final Thread hook = new Thread(() -> {
			final Thread worker = new Thread(() -> {
				final boolean ok = stopStream(true, "JVM shutdown");
				// The logging handlers may already be closed at this point.
				System.err.println("SciDVSFX10: JVM shutdown stop sequence " + (ok ? "sent" : "not sent"));
			}, "SciDVSFX10-shutdown-stop");
			worker.setDaemon(true);
			worker.start();
			try {
				worker.join(SciDVSFX10HardwareInterface.SHUTDOWN_STOP_TIMEOUT_MS);
			}
			catch (final InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}, "SciDVSFX10-shutdown-hook");
		try {
			Runtime.getRuntime().addShutdownHook(hook);
			shutdownHook = hook;
		}
		catch (final IllegalStateException | SecurityException e) {
			CypressFX3.log.warning("SciDVSFX10: shutdown hook not installed: " + e);
		}
	}

	private void removeShutdownHook() {
		if (shutdownHook == null) {
			return;
		}
		try {
			Runtime.getRuntime().removeShutdownHook(shutdownHook);
		}
		catch (final IllegalStateException | SecurityException e) {
			// JVM already shutting down: the hook runs or has run.
		}
		shutdownHook = null;
	}

	/**
	 * Close: stop request, frames off, event readout off and chip hold while the
	 * bulk reads are still in flight; only then the base class cancels the reads
	 * and releases the device. No USB reset.
	 */
	@Override
	synchronized public void close() {
		final AEReader reader = getAeReader();
		if ((reader != null) && (reader.usbTransfer == Thread.currentThread())) {
			// The base class defers the close off the reader thread and calls close() again from there.
			super.close();
			return;
		}
		if (isOpen()) {
			stopStream(true, "close");
			// Already stopped: the base class must not send its own disable sequence after the reads are gone.
			inEndpointEnabled = false;
			removeShutdownHook();
		}
		updatedRealClockValues = false;
		super.close();
	}

	/** Every cancel of the bulk reads is preceded by the stop request. */
	@Override
	public boolean stopAEReader() {
		if (getAeReader() != null) {
			stopStream(false, "reader stop");
		}
		return super.stopAEReader();
	}

	/** Buffer resize: the base class cancels and requeues the reads around these two calls. */
	@Override
	protected void quiesceStreamingForUsbRestart() {
		stopStream(false, "transfer session restart");
	}

	@Override
	protected void resumeStreamingAfterUsbRestart() {
		try {
			synchronized (this) {
				SciDVSFX10StreamControl.run(controlPort());
				streamStopped = false;
			}
		}
		catch (final HardwareInterfaceException e) {
			CypressFX3.log.warning("SciDVSFX10: stream not resumed after the transfer session restart: " + e);
		}
	}

	/** A USB reset from the Interface menu is preceded by the stop sequence. */
	@Override
	public void resetUSB() {
		stopStream(true, "USB reset");
		super.resetUSB();
	}

	/**
	 * Link first, chip hold released, multiplexer on. The run request is not
	 * sent here: {@link #startAEReader()} sends it after the reads are queued.
	 */
	@Override
	protected synchronized void enableINEndpoint() throws HardwareInterfaceException {
		if (deviceHandle == null) {
			CypressFX3.log.warning("SciDVSFX10: enableINEndpoint(): device not open");
			return;
		}
		ensureWideLinkAndChipReleased();
		spiConfigSend(CypressFX3.FPGA_MUX, (short) 3, 1); // bias generator enable
		spiConfigSend(CypressFX3.FPGA_MUX, (short) 1, 1); // timestamps
		spiConfigSend(CypressFX3.FPGA_MUX, (short) 0, 1); // multiplexer
		inEndpointEnabled = true;
	}

	/**
	 * Stop request only; chip and configuration are left as they are, so that
	 * acquisition can be enabled again (pause for playback or a dialog).
	 */
	@Override
	protected synchronized void disableINEndpoint() {
		stopStream(false, "acquisition disable");
		inEndpointEnabled = false;
	}

	/**
	 * Starts the reader: wide link, chip hold released, bulk reads queued, then
	 * the run request. A failure stops the stream and the reader again; nothing
	 * is retried here.
	 */
	@Override
	public synchronized void startAEReader() throws HardwareInterfaceException {
		if (isAeReaderTransferAlive()) {
			return;
		}
		final Fx10AEReader[] started = new Fx10AEReader[1];
		try {
			if (!SciDVSFX10StreamControl.start(controlPort(), CypressFX3.log, SciDVSFX10HardwareInterface.LINK_SETTLE_MS, () -> {
				// The FPGA is clocked here: the reader reads its geometry from it.
				final Fx10AEReader reader = new Fx10AEReader(SciDVSFX10HardwareInterface.this);
				setAeReader(reader);
				started[0] = reader;
				allocateAEBuffers();
				selectStreamFormat(SciDVSFX10StreamControl.rawRead(controlPort(), SciDVSFX10StreamControl.MODULE_APS,
					SciDVSFX10StreamControl.PARAM_APS_RUN) != 0);
				reader.startThread(); // returns with the reads in flight
			})) {
				return;
			}
			streamStopped = false;
		}
		catch (final HardwareInterfaceException e) {
			CypressFX3.log.warning("SciDVSFX10: stream start failed: " + e.getMessage());
			if (started[0] != null) {
				SciDVSFX10StreamControl.stop(controlPort(), false, CypressFX3.log);
				streamStopped = true;
				started[0].stopThread();
				setAeReader(null);
			}
			throw e;
		}
		HardwareInterfaceException.clearException();
	}

	/** Reads the wide-link words from endpoint 0x81, converts and decodes them. */
	public class Fx10AEReader extends CypressFX3.AEReader {

		private final SciDVSFX10WordConverter converter = new SciDVSFX10WordConverter();
		private final SciDVSFX10LibcaerDecoder decoder;
		private AEPacketRaw current;
		private long lastLogNanos = 0;
		private long lastLogBytes = 0;

		private final SciDVSFX10LibcaerDecoder.Sink sink = new SciDVSFX10LibcaerDecoder.Sink() {
			@Override
			public boolean add(final int address, final int timestamp) {
				if (!ensureCapacity(current, eventCounter + 1)) {
					return false;
				}
				current.getAddresses()[eventCounter] = address;
				current.getTimestamps()[eventCounter++] = timestamp;
				return true;
			}
		};

		public Fx10AEReader(final CypressFX3 cypress) throws HardwareInterfaceException {
			super(cypress);
			// The firmware release number is 0 on this board, so only the logic revision is checked.
			final int logic = spiConfigReceive(CypressFX3.FPGA_SYSINFO, (short) 0);
			final int chipId = spiConfigReceive(CypressFX3.FPGA_SYSINFO, (short) 1);
			if (logic != SciDVSFX10HardwareInterface.REQUIRED_LOGIC_REVISION) {
				CypressFX3.log.warning("SciDVSFX10: FPGA logic revision " + logic + ", expected "
					+ SciDVSFX10HardwareInterface.REQUIRED_LOGIC_REVISION);
			}
			final int dvsSizeX = spiConfigReceive(CypressFX3.FPGA_DVS, (short) 0);
			final int dvsSizeY = spiConfigReceive(CypressFX3.FPGA_DVS, (short) 1);
			final boolean dvsInvertXY = (spiConfigReceive(CypressFX3.FPGA_DVS, (short) 2) & 0x04) != 0;
			final int apsSizeX = spiConfigReceive(CypressFX3.FPGA_APS, (short) 0);
			final int apsSizeY = spiConfigReceive(CypressFX3.FPGA_APS, (short) 1);
			final int apsOrientation = spiConfigReceive(CypressFX3.FPGA_APS, (short) 2);
			CypressFX3.log.info(String.format(
				"SciDVSFX10: logic revision %d, chip id %d, DVS %dx%d (invert XY %b), APS %dx%d (orientation 0x%x)", logic, chipId,
				dvsSizeX, dvsSizeY, dvsInvertXY, apsSizeX, apsSizeY, apsOrientation));
			decoder = new SciDVSFX10LibcaerDecoder(dvsSizeX, dvsSizeY, dvsInvertXY, apsSizeX, apsSizeY, apsOrientation);
		}

		public SciDVSFX10WordConverter getConverter() {
			return converter;
		}

		public SciDVSFX10LibcaerDecoder getDecoder() {
			return decoder;
		}

		/** The event stream of this board is on endpoint 0x81. */
		@Override
		protected byte dataEndpointAddress() {
			return SciDVSFX10HardwareInterface.FX10_DATA_ENDPOINT_ADDRESS;
		}

		/**
		 * Called by the base AEReader.startThread() before every new transfer
		 * session: a new session starts on a word boundary.
		 */
		@Override
		protected void resetDecodeState() {
			if (converter != null) {
				converter.reset();
			}
			CypressFX3.log.info("Starting SciDVSFX10 reader on EP 0x81: " + getNumBuffers() + " x " + getFifoSize()
				+ " bytes in flight");
		}

		@Override
		public boolean stopThread() {
			final boolean stopped = super.stopThread();
			CypressFX3.log.info("SciDVSFX10 reader stopped: " + streamSummary());
			return stopped;
		}

		/** Host-side counters of the stream (converter and decoder). */
		public String streamSummary() {
			return String.format("%d bytes, %d words (%d idle, %d event, %d auxiliary, %d compressed, %d malformed, %d breaks); %s",
				converter.bytes, converter.words, converter.idleWords, converter.eventWords, converter.auxWords,
				converter.compressedWords, converter.malformedWords, converter.compressedBreaks,
				decoder.summary());
		}

		private boolean ensureCapacity(final AEPacketRaw buffer, final int capacity) {
			if (buffer.getCapacity() > getAEBufferSize()) {
				if (buffer.overrunOccuredFlag || (capacity > buffer.getCapacity())) {
					buffer.overrunOccuredFlag = true;
					return (false);
				}
				return (true);
			}
			buffer.ensureCapacity(capacity);
			return (true);
		}

		@Override
		protected void translateEvents(final ByteBuffer b) {
			synchronized (aePacketRawPool) {
				final AEPacketRaw buffer = aePacketRawPool.writeBuffer();
				buffer.lastCaptureIndex = eventCounter;
				current = buffer;
				final int n = converter.convert(b);
				if (n > 0) {
					decoder.decode(converter.getOutput(), n, sink);
				}
				buffer.setNumEvents(eventCounter);
				buffer.lastCaptureLength = eventCounter - buffer.lastCaptureIndex;
			}
			final long now = System.nanoTime();
			if (lastLogNanos == 0) {
				lastLogNanos = now;
				lastLogBytes = converter.bytes;
			}
			else if ((now - lastLogNanos) > 10_000_000_000L) {
				final double mbs = ((converter.bytes - lastLogBytes) / ((now - lastLogNanos) / 1e9)) / 1e6;
				CypressFX3.log.info(String.format("SciDVSFX10: %.1f MB/s; %s", mbs, streamSummary()));
				lastLogNanos = now;
				lastLogBytes = converter.bytes;
			}
		}
	}
}
