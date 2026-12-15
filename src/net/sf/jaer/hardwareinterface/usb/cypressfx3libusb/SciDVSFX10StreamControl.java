/*
 * SciDVSFX10StreamControl.java
 *
 * Start and stop sequences of the SciDVS-FX10 camera board as ordered lists of
 * vendor requests. Hardware-free: the requests go through a Port, so the order
 * can be tested with a fake device (SciDVSFX10ControlSelfTest).
 */
package net.sf.jaer.hardwareinterface.usb.cypressfx3libusb;

import java.util.logging.Logger;

import net.sf.jaer.hardwareinterface.HardwareInterfaceException;

/**
 * Stream start and stop of the SciDVS-FX10 board.
 *
 * <p>
 * Start: wide link (request 0xC1, mode 3) before anything else, chip hold
 * released, the bulk reads queued, and only then the run request (0xC0 1). A
 * run request with no read waiting, or before the link runs, can leave the
 * stream dead.
 * </p>
 * <p>
 * Stop: the stop request (0xC0 0) BEFORE any bulk read is cancelled and before
 * any USB reset; on close also the chip hold (FPGA bridge 9/43 = 1).
 * Cancelling the reads under a running stream leaves the next host with a
 * dead stream and belongs to the trigger class of the board's deaf control
 * endpoint.
 * </p>
 * <p>
 * The FPGA bridge (module 9) and the chip quiesce are written with the raw
 * FPGA request 0xCB: it starts no link and releases no hold, unlike the
 * configuration request 0xBF.
 * </p>
 */
public final class SciDVSFX10StreamControl {

	/** Vendor requests of the device, as the hardware interface sends them. */
	public interface Port {

		void out(byte request, short value, short index, byte[] data) throws HardwareInterfaceException;

		byte[] in(byte request, short value, short index, int length) throws HardwareInterfaceException;
	}

	public static final byte VR_RUN_STOP = (byte) 0xC0;
	public static final byte VR_MODE_SELECT = (byte) 0xC1;
	public static final byte VR_STATISTICS = (byte) 0xC4;
	/** Raw FPGA configuration access: wValue = module, wIndex = parameter, 4 bytes big-endian. */
	public static final byte VR_FPGA_RAW = (byte) 0xCB;

	public static final int MODE_WIDE_LINK = 3;
	public static final int CLOCK_DIVIDER = 5;

	public static final short MODULE_DVS = 1;
	public static final short MODULE_APS = 2;
	public static final short MODULE_BRIDGE = 9;
	public static final short PARAM_DVS_RUN = 3;
	public static final short PARAM_APS_RUN = 4;
	/** Bridge 9/43: 1 = chip lines at their safe levels (chip in reset, AER clock low). */
	public static final short PARAM_BRIDGE_HOLD = 43;

	/** Steps of {@link #stop} with and without the chip quiesce. */
	public static final int STOP_STEPS_PAUSE = 1, STOP_STEPS_CLOSE = 4;

	private static final byte[] NO_DATA = new byte[0];

	private SciDVSFX10StreamControl() {
	}

	static byte[] be32(final int v) {
		return new byte[] { (byte) (v >>> 24), (byte) (v >>> 16), (byte) (v >>> 8), (byte) v };
	}

	public static int rawRead(final Port port, final short module, final short param) throws HardwareInterfaceException {
		final byte[] b = port.in(SciDVSFX10StreamControl.VR_FPGA_RAW, module, param, 4);
		if ((b == null) || (b.length < 4)) {
			throw new HardwareInterfaceException("SciDVSFX10: short answer to the raw FPGA read " + module + "/" + param);
		}
		return ((b[0] & 0xFF) << 24) | ((b[1] & 0xFF) << 16) | ((b[2] & 0xFF) << 8) | (b[3] & 0xFF);
	}

	public static void rawWrite(final Port port, final short module, final short param, final int value)
		throws HardwareInterfaceException {
		port.out(SciDVSFX10StreamControl.VR_FPGA_RAW, module, param, SciDVSFX10StreamControl.be32(value));
	}

	/** Reads the 32-byte statistics block (request 0xC4) as 8 little-endian uint32 words. */
	public static int[] statistics(final Port port) throws HardwareInterfaceException {
		final byte[] b = port.in(SciDVSFX10StreamControl.VR_STATISTICS, (short) 0, (short) 0, 32);
		if ((b == null) || (b.length < 32)) {
			throw new HardwareInterfaceException("SciDVSFX10: short answer to the statistics request");
		}
		final int[] stats = new int[8];
		for (int i = 0; i < 8; i++) {
			stats[i] = (b[i * 4] & 0xFF) | ((b[(i * 4) + 1] & 0xFF) << 8) | ((b[(i * 4) + 2] & 0xFF) << 16)
				| ((b[(i * 4) + 3] & 0xFF) << 24);
		}
		return stats;
	}

	/**
	 * Makes sure the FX10 runs the wide link, so that the FPGA has its clock
	 * before any configuration or run request. Sends request 0xC1 (mode 3,
	 * divider 5) only when the statistics do not report mode 3.
	 *
	 * @return true when the firmware reports mode 3 afterwards. False when the
	 *         command was sent and the mode stayed something else: the caller
	 *         must not queue bulk reads or send the run request.
	 * @throws HardwareInterfaceException when the firmware reports no FPGA logic,
	 *             or a control request fails.
	 */
	public static boolean ensureWideLink(final Port port, final Logger log, final long settleMs) throws HardwareInterfaceException {
		int[] st = SciDVSFX10StreamControl.statistics(port);
		final int mode = st[5] & 0xFF;
		if (mode != SciDVSFX10StreamControl.MODE_WIDE_LINK) {
			log.info("SciDVSFX10: starting the wide link (mode " + mode + " -> 3, divider " + SciDVSFX10StreamControl.CLOCK_DIVIDER
				+ ")");
			port.out(SciDVSFX10StreamControl.VR_MODE_SELECT, (short) SciDVSFX10StreamControl.MODE_WIDE_LINK,
				(short) SciDVSFX10StreamControl.CLOCK_DIVIDER, SciDVSFX10StreamControl.NO_DATA);
			if (settleMs > 0) {
				try {
					Thread.sleep(settleMs);
				}
				catch (final InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}
			st = SciDVSFX10StreamControl.statistics(port);
		}
		final boolean fpgaPresent = (st[5] & 0x80000000) != 0;
		final boolean linkUp = (st[5] & 0x40000000) != 0;
		log.info(String.format("SciDVSFX10: firmware statistics: mode %d, FPGA present %b, link up %b, port overflow count %d",
			st[5] & 0xFF, fpgaPresent, linkUp, st[2]));
		if (!fpgaPresent) {
			throw new HardwareInterfaceException(
				"SciDVSFX10: the firmware reports no FPGA logic (statistics word 5 bit 31 = 0); load the SciDVS FPGA image");
		}
		if ((st[5] & 0xFF) != SciDVSFX10StreamControl.MODE_WIDE_LINK) {
			log.warning(String.format(
				"SciDVSFX10: wide link stayed down after mode 3 (mode %d, link up %b). Not queueing the reader or sending run.",
				st[5] & 0xFF, linkUp));
			return false;
		}
		return true;
	}

	/**
	 * Releases the chip hold (9/43 = 0) when it is set. The firmware releases
	 * the hold only once per link start; a hold written by a previous close or
	 * by another host therefore has to be released here.
	 *
	 * @return true when a hold was found and released.
	 */
	public static boolean releaseHold(final Port port, final Logger log) throws HardwareInterfaceException {
		final int hold = SciDVSFX10StreamControl.rawRead(port, SciDVSFX10StreamControl.MODULE_BRIDGE,
			SciDVSFX10StreamControl.PARAM_BRIDGE_HOLD);
		if (hold == 0) {
			return false;
		}
		SciDVSFX10StreamControl.rawWrite(port, SciDVSFX10StreamControl.MODULE_BRIDGE, SciDVSFX10StreamControl.PARAM_BRIDGE_HOLD, 0);
		log.info("SciDVSFX10: chip hold released (9/43 1 -> 0)");
		return true;
	}

	/** The run request. Call it with the bulk reads already queued. */
	public static void run(final Port port) throws HardwareInterfaceException {
		port.out(SciDVSFX10StreamControl.VR_RUN_STOP, (short) 1, (short) 0, SciDVSFX10StreamControl.NO_DATA);
	}

	/**
	 * Start of a stream: link, hold release, reads, run request, in this order.
	 *
	 * @param queueReads queues the bulk reads on endpoint 0x81 and returns when they are in flight.
	 * @return false when the firmware did not enter mode 3. No reads are queued and no run request is sent.
	 */
	public static boolean start(final Port port, final Logger log, final long linkSettleMs, final ReadQueuer queueReads)
		throws HardwareInterfaceException {
		if (!SciDVSFX10StreamControl.ensureWideLink(port, log, linkSettleMs)) {
			return false;
		}
		SciDVSFX10StreamControl.releaseHold(port, log);
		queueReads.queue();
		SciDVSFX10StreamControl.run(port);
		return true;
	}

	/** Queues the bulk reads of a stream. */
	public interface ReadQueuer {

		void queue() throws HardwareInterfaceException;
	}

	/**
	 * Stop of a stream; to be called while the bulk reads are still in flight.
	 * Order: stop request (0xC0 0); with {@code quiesceChip} also frames off
	 * (2/4 = 0), event readout off (1/3 = 0) and chip hold (9/43 = 1). The
	 * sequence ends at the first request that fails (device gone or control
	 * endpoint not answering): no retry, the remaining requests are not sent.
	 *
	 * @param quiesceChip true on close (the chip is left in hold with the
	 *            readout off); false for a pause, which sends the stop request
	 *            only and leaves chip and configuration as they are, so that a
	 *            run request resumes the stream and a bias changed during the
	 *            pause still reaches the chip.
	 * @return number of requests completed ({@link #STOP_STEPS_CLOSE} or
	 *         {@link #STOP_STEPS_PAUSE} when all went through).
	 */
	public static int stop(final Port port, final boolean quiesceChip, final Logger log) {
		int done = 0;
		try {
			port.out(SciDVSFX10StreamControl.VR_RUN_STOP, (short) 0, (short) 0, SciDVSFX10StreamControl.NO_DATA);
			done++;
			if (quiesceChip) {
				SciDVSFX10StreamControl.rawWrite(port, SciDVSFX10StreamControl.MODULE_APS, SciDVSFX10StreamControl.PARAM_APS_RUN, 0);
				done++;
				SciDVSFX10StreamControl.rawWrite(port, SciDVSFX10StreamControl.MODULE_DVS, SciDVSFX10StreamControl.PARAM_DVS_RUN, 0);
				done++;
				SciDVSFX10StreamControl.rawWrite(port, SciDVSFX10StreamControl.MODULE_BRIDGE, SciDVSFX10StreamControl.PARAM_BRIDGE_HOLD,
					1);
				done++;
			}
		}
		catch (final HardwareInterfaceException | RuntimeException e) {
			log.warning("SciDVSFX10: stop sequence ended after " + done + " of "
				+ (quiesceChip ? SciDVSFX10StreamControl.STOP_STEPS_CLOSE : SciDVSFX10StreamControl.STOP_STEPS_PAUSE)
				+ " requests: " + e);
		}
		return done;
	}
}
