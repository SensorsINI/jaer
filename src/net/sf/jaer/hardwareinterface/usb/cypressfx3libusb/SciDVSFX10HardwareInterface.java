/*
 * SciDVSFX10HardwareInterface.java
 *
 * Hardware interface for the SciDVS-FX10 camera board: Infineon EZ-USB FX10
 * (CYUSB4014) USB controller + XC7S50 FPGA running the SciDVS logic,
 * VID 0x152A PID 0x841E.
 */
package net.sf.jaer.hardwareinterface.usb.cypressfx3libusb;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import javax.swing.SwingWorker;

import org.usb4java.Device;
import org.usb4java.LibUsb;

import eu.seebetter.ini.chips.davis.DavisConfig;
import li.longi.USBTransferThread.USBTransferThread;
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
 * reset pulse 0/2), 0xC4. Never sent: modes 0-2 (they stop the FPGA clock and
 * lose the chip configuration), other dividers, 0xB2 device reset, the dev-kit
 * emulator test-pattern writes.
 * </p>
 * <p>
 * Moving to jAER main: main has no FX10 classes; copy this class,
 * {@link SciDVSFX10WordConverter}, {@link SciDVSFX10LibcaerDecoder}, the chip
 * class {@code SciDVSFX10} and the factory line for PID 0x841E. On main the
 * decoder can be replaced by its {@code SciDVSGaerDecoder} (same libcaer rules)
 * fed with the converter output.
 * </p>
 *
 * @author rpgraca + Claude
 */
public class SciDVSFX10HardwareInterface extends CypressFX3Biasgen {

	/** USB product ID of the SciDVS-FX10 board (VID is the Thesycon 0x152A). */
	static public final short PID_FX10 = (short) 0x841E;

	public static final byte VR_RUN_STOP = (byte) 0xC0;
	public static final byte VR_MODE_SELECT = (byte) 0xC1;
	public static final byte VR_STATISTICS = (byte) 0xC4;

	/** Wide-link capture mode of request 0xC1. */
	public static final int MODE_WIDE_LINK = 3;
	/** 480 MHz / 5 = 96 MHz: the FPGA needs 95-105 MHz on its clock input. */
	public static final int CLOCK_DIVIDER = 5;
	/** FPGA logic revision (6/0) of the SciDVS logic. */
	public static final int REQUIRED_LOGIC_REVISION = 18;

	/** Bulk IN endpoint of the FX10 (the FX3 boards use 0x82). */
	public final static byte FX10_DATA_ENDPOINT_ADDRESS = (byte) 0x81;

	/**
	 * USB transfers kept in flight and their size. 48 x 256 KiB = 12 MiB, 33 ms
	 * of stream at 384 MB/s, inside Linux's default 16 MB usbfs limit.
	 */
	private int usbBuffers = CypressFX3.prefs.getInt("SciDVSFX10.usbBuffers", 48);
	private int usbBufferBytes = CypressFX3.prefs.getInt("SciDVSFX10.usbBufferBytes", 256 * 1024);

	private boolean updatedRealClockValues = false;
	public float logicClockFreq = 100.0f;
	public float adcClockFreq = 60.0f;
	public float usbClockFreq = 96.0f;

	protected SciDVSFX10HardwareInterface(final Device device) {
		super(device);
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
	}

	public int getUsbBufferBytes() {
		return usbBufferBytes;
	}

	public void setUsbBufferBytes(final int n) {
		usbBufferBytes = Math.max(16384, n & ~1023);
		CypressFX3.prefs.putInt("SciDVSFX10.usbBufferBytes", usbBufferBytes);
	}

	/** Reads the 32-byte statistics block (request 0xC4) as 8 little-endian uint32 words. */
	public synchronized int[] getStatistics() throws HardwareInterfaceException {
		final ByteBuffer buf = sendVendorRequestIN(SciDVSFX10HardwareInterface.VR_STATISTICS, (short) 0, (short) 0, 32);
		buf.order(ByteOrder.LITTLE_ENDIAN);
		final int[] stats = new int[8];
		for (int i = 0; i < 8; i++) {
			stats[i] = buf.getInt(i * 4);
		}
		return stats;
	}

	/**
	 * Makes sure the FX10 runs the wide link, so that the FPGA has its clock
	 * before any configuration is sent. The firmware also starts it by itself on
	 * the first configuration request.
	 */
	private void ensureWideLink() throws HardwareInterfaceException {
		int[] st = getStatistics();
		final int mode = st[5] & 0xFF;
		if (mode != SciDVSFX10HardwareInterface.MODE_WIDE_LINK) {
			CypressFX3.log.info("SciDVSFX10: starting the wide link (mode " + mode + " -> 3, divider "
				+ SciDVSFX10HardwareInterface.CLOCK_DIVIDER + ")");
			sendVendorRequest(SciDVSFX10HardwareInterface.VR_MODE_SELECT, (short) SciDVSFX10HardwareInterface.MODE_WIDE_LINK,
				(short) SciDVSFX10HardwareInterface.CLOCK_DIVIDER);
			try {
				Thread.sleep(300);
			}
			catch (final InterruptedException e) {
				// continue
			}
			st = getStatistics();
		}
		final boolean fpgaPresent = (st[5] & 0x80000000) != 0;
		final boolean linkUp = (st[5] & 0x40000000) != 0;
		CypressFX3.log.info(String.format("SciDVSFX10: firmware statistics: mode %d, FPGA present %b, link up %b, port overflow count %d",
			st[5] & 0xFF, fpgaPresent, linkUp, st[2]));
		if (!fpgaPresent) {
			throw new HardwareInterfaceException(
				"SciDVSFX10: the firmware reports no FPGA logic (statistics word 5 bit 31 = 0); load the SciDVS FPGA image");
		}
	}

	@Override
	synchronized public void sendConfiguration(final net.sf.jaer.biasgen.Biasgen biasgen) throws HardwareInterfaceException {
		ensureWideLink();
		if ((biasgen != null) && (biasgen instanceof DavisConfig)) {
			((DavisConfig) biasgen).sendConfiguration();
		}
	}

	/**
	 * Modules 3 and 9 never leave the host: the FPGA has no IMU, and module 9
	 * is the FPGA's FX10 bridge on this board (a stray write could switch the
	 * lanes off). USB.Run (9/0) becomes request 0xC0.
	 */
	@Override
	public synchronized void spiConfigSend(final short moduleAddr, final short paramAddr, final int param)
		throws HardwareInterfaceException {
		if (moduleAddr == CypressFX3.FPGA_USB) {
			if (paramAddr == 0) {
				sendVendorRequest(SciDVSFX10HardwareInterface.VR_RUN_STOP, (short) ((param != 0) ? 1 : 0), (short) 0);
			}
			return;
		}
		if (moduleAddr == CypressFX3.FPGA_IMU) {
			return;
		}
		super.spiConfigSend(moduleAddr, paramAddr, param);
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
	synchronized public void close() {
		updatedRealClockValues = false;
		super.close();
	}

	@Override
	public void startAEReader() throws HardwareInterfaceException {
		ensureWideLink(); // one statistics read; the FPGA must be clocked before the reader reads its geometry
		setAeReader(new Fx10AEReader(this));
		allocateAEBuffers();
		getAeReader().startThread();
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

		/** Same as the base AEReader.startThread(), on endpoint 0x81 with the FX10 transfer sizing. */
		@Override
		public void startThread() {
			if (!isOpen()) {
				try {
					open();
				}
				catch (final HardwareInterfaceException e) {
					CypressFX3.log.warning(e.toString());
				}
			}
			converter.reset();
			CypressFX3.log.info("Starting SciDVSFX10 reader on EP 0x81: " + usbBuffers + " x " + usbBufferBytes + " bytes in flight");
			usbTransfer = new USBTransferThread(deviceHandle, SciDVSFX10HardwareInterface.FX10_DATA_ENDPOINT_ADDRESS,
				LibUsb.TRANSFER_TYPE_BULK, new ProcessAEData(), usbBuffers, usbBufferBytes, null, null, new Runnable() {
					@Override
					public void run() {
						final SwingWorker<Void, Void> shutdownWorker = new SwingWorker<Void, Void>() {
							@Override
							public Void doInBackground() {
								close();
								return (null);
							}
						};
						shutdownWorker.execute();
					}
				});
			usbTransfer.setName("SciDVSFX10AEReaderThread");
			usbTransfer.start();
			getSupport().firePropertyChange("readerStarted", false, true);
		}

		@Override
		public void stopThread() {
			super.stopThread();
			CypressFX3.log.info("SciDVSFX10 reader stopped: " + streamSummary());
		}

		/** Host-side counters of the stream (converter and decoder). */
		public String streamSummary() {
			return String.format("%d bytes, %d words (%d idle, %d event, %d auxiliary, %d malformed); %s", converter.bytes,
				converter.words, converter.idleWords, converter.eventWords, converter.auxWords, converter.malformedWords,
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
