/*
 * CypressFX3Biasgen.java
 *
 * Created on 23 Jan 2008
 */
package net.sf.jaer.hardwareinterface.usb.cypressfx3libusb;

import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.prefs.Preferences;

import javax.swing.SwingUtilities;

import org.usb4java.Device;

import eu.seebetter.ini.chips.DavisChip;
import eu.seebetter.ini.chips.davis.DavisBaseCamera;
import eu.seebetter.ini.chips.davis.DavisConfig;
import eu.seebetter.ini.chips.davis.DavisUsbPacketBundleBuilder;
import eu.seebetter.ini.chips.davis.SciDVS;
import eu.seebetter.ini.chips.davis.imu.IMUSample;
import net.sf.jaer.JaerConstants;
import net.sf.jaer.hardwareinterface.DeviceTimestampDrift;
import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.event.PacketBundle;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;

/**
 * Adds functionality of apsDVS sensors to based CypressFX3Biasgen class. The
 * key method is translateEvents that parses the data from the sensor to
 * construct jAER raw events. When {@code usbTypedDemux} is enabled (prefs),
 * USB decode also fills a typed {@link PacketBundle} for ViewLoop (no second
 * {@code extractBundle}).
 *
 * @author Christian/Tobi
 */
public class DAViSFX3HardwareInterface extends CypressFX3Biasgen {

    private int warningCount = 0;
    private static final int WARNING_INTERVAL = 100000;

    private static final Preferences PREFS = JaerConstants.PREFS_ROOT_HARDWARE.node("DAViSFX3");
    /**
     * Pref kill-switch: when false, ViewLoop uses AEPacketRaw + extractBundle.
     * Default true for mono APS+DVS; color RGB remains on legacy extract until
     * a color frame assembler exists.
     */
    public static final String PREF_USB_TYPED_DEMUX = "usbTypedDemux";
    /**
     * When demux is active and this is false (default), APS ADC samples and IMU
     * are not dual-written into AEPacketRaw (largest live memory win). Polarity
     * and external events are still written for AEDAT-2 reconstruct if needed.
     */
    public static final String PREF_DUAL_WRITE_APS_IMU_AE = "dualWriteApsImuAe";

    /** When demux active: also write APS/IMU synthetic AEs into raw (validation). */
    private volatile boolean dualWriteApsImuAe;

    /** Consecutive APS frames whose column/row counts did not match FPGA size. */
    private final AtomicInteger apsDesyncFrames = new AtomicInteger();
    private final AtomicBoolean apsSequencerRestartRequested = new AtomicBoolean();
    private final AtomicBoolean apsStuckReplugDialogShown = new AtomicBoolean();
    private volatile long lastApsSequencerRestartMs;
    private static final int APS_DESYNC_RESTART_FRAMES = 3;
    private static final long APS_SEQUENCER_RESTART_COOLDOWN_MS = 10000;

    protected DAViSFX3HardwareInterface(final Device device) {
        super(device);
        usbTypedDemuxActive = PREFS.getBoolean(PREF_USB_TYPED_DEMUX, true);
        dualWriteApsImuAe = PREFS.getBoolean(PREF_DUAL_WRITE_APS_IMU_AE, false);
        CypressFX3.log.fine(String.format(
                "DAViSFX3 USB typed demux=%s dualWriteApsImuAe=%s (prefs %s/%s)",
                usbTypedDemuxActive, dualWriteApsImuAe, PREF_USB_TYPED_DEMUX, PREF_DUAL_WRITE_APS_IMU_AE));
    }

    @Override
    synchronized public void sendConfiguration(final net.sf.jaer.biasgen.Biasgen biasgen) throws HardwareInterfaceException {
        if ((biasgen != null) && (biasgen instanceof DavisConfig)) {
            ((DavisConfig) biasgen).sendConfiguration();
        }
    }

    /**
     * The USB product ID of this device
     */
    static public final short PID_FX3 = (short) 0x841A;
    static public final short PID_FX2 = (short) 0x841B;
    static public final int REQUIRED_FIRMWARE_VERSION_FX3 = 6;
    static public final int REQUIRED_FIRMWARE_VERSION_FX2 = 4;
    static public final int REQUIRED_LOGIC_REVISION_FX3 = 18;
    static public final int REQUIRED_LOGIC_REVISION_FX2 = 18;

    /** Cached exact FPGA-geometry fingerprint for the shared DAVIS/SciDVS PID. */
    private Boolean sciDVSFpgaGeometryMatch;

    /**
     * Probes the two read-only FPGA DVS geometry registers (experimental).
     * The register axes are the raw stream axes, hence {@code 126x112} for the
     * logical {@code 112x126} chip. AEViewer does <strong>not</strong> call
     * this: SciDVS shares Davis346 VID/PID and firmware cannot distinguish
     * them, so SciDVS is listed as another AEChip for that VID/PID.
     *
     * @return true only for the exact validated SciDVS FPGA geometry
     * @throws HardwareInterfaceException if the FPGA geometry cannot be read
     */
    public synchronized boolean probeSciDVSByFpgaGeometry() throws HardwareInterfaceException {
        if (sciDVSFpgaGeometryMatch != null) {
            return sciDVSFpgaGeometryMatch;
        }
        final int dvsSizeX = spiConfigReceive(CypressFX3.FPGA_DVS, (short) 0);
        final int dvsSizeY = spiConfigReceive(CypressFX3.FPGA_DVS, (short) 1);
        sciDVSFpgaGeometryMatch = matchesSciDVSFpgaGeometry(dvsSizeX, dvsSizeY);
        CypressFX3.log.info(String.format(
                "DAViSFX3 FPGA DVS geometry fingerprint=%dx%d SciDVS=%s",
                dvsSizeX, dvsSizeY, sciDVSFpgaGeometryMatch));
        return sciDVSFpgaGeometryMatch;
    }

    /** Hardware-free exact classifier used by the probe and regression test. */
    public static boolean matchesSciDVSFpgaGeometry(final int dvsSizeX, final int dvsSizeY) {
        return dvsSizeX == 126 && dvsSizeY == 112;
    }

    private boolean updatedRealClockValues = false;
    public float logicClockFreq = 90.0f;
    public float adcClockFreq = 30.0f;
    public float usbClockFreq = 30.0f;

    /**
     * Starts reader buffer pool thread and enables in endpoints for AEs. This
     * method is overridden to construct our own reader with its translateEvents
     * method
     */
    @Override
    public void startAEReader() throws HardwareInterfaceException {
        log.info("starting AE reader thread");
        setAeReader(new RetinaAEReader(this));
        allocateAEBuffers();

        getAeReader().startThread(); // arg is number of errors before giving up
        HardwareInterfaceException.clearException();
    }

    @Override
    public AEPacketRaw acquireAvailableEventsFromDriver() throws HardwareInterfaceException {
        final AEPacketRaw packet = super.acquireAvailableEventsFromDriver();
        maybeRestartApsSequencer();
        return packet;
    }

    /**
     * Do not pulse {@code APS.Run} on column-count errors. 4:36:05–4:36:19 that
     * abort ran every ~2 s and prevented a full 89960-sample frame from finishing.
     * Log once per episode; SOF + implicit column wrap are the host resync.
     */
    private void maybeRestartApsSequencer() {
        if (!apsSequencerRestartRequested.compareAndSet(true, false)) {
            return;
        }
        final long now = System.currentTimeMillis();
        if ((now - lastApsSequencerRestartMs) < APS_SEQUENCER_RESTART_COOLDOWN_MS) {
            return;
        }
        lastApsSequencerRestartMs = now;
        CypressFX3.log.warning("DAViSFX3: APS column counts off for "
                + APS_DESYNC_RESTART_FRAMES
                + " frames (host saw fewer ADC samples than FPGA size). "
                + "WaitOnTransferStall does not create missing samples; "
                + "USB reset does not reset FPGA APS logic — unplug and replug the Davis.");
        warnReplugDavisIfApsStuck();
    }

    /**
     * Interface → Reset USB only restarts the host reader. The FPGA APS
     * sequencer can stay mid-frame (~55k/89960 forever). Tell this AEViewer
     * once per open.
     */
    private void warnReplugDavisIfApsStuck() {
        if (!apsStuckReplugDialogShown.compareAndSet(false, true)) {
            return;
        }
        final AEChip chip = getChip();
        final AEViewer viewer = chip != null ? chip.getAeViewer() : null;
        if (viewer == null) {
            return;
        }
        SwingUtilities.invokeLater(viewer::warnDavisApsStuckNeedReplug);
    }

    private void noteApsFrameCounts(final boolean columnCountsOk) {
        if (columnCountsOk) {
            apsDesyncFrames.set(0);
            return;
        }
        if (apsDesyncFrames.incrementAndGet() >= APS_DESYNC_RESTART_FRAMES) {
            apsDesyncFrames.set(0);
            apsSequencerRestartRequested.set(true);
        }
    }

    private void getRealClockValues() {
        try {
            final int logicFreq = spiConfigReceive(CypressFX3.FPGA_SYSINFO, (short) 3);
            final int adcFreq = spiConfigReceive(CypressFX3.FPGA_SYSINFO, (short) 4);
            final int usbFreq = spiConfigReceive(CypressFX3.FPGA_SYSINFO, (short) 5);
            final int clockDeviation = spiConfigReceive(CypressFX3.FPGA_SYSINFO, (short) 6);

            logicClockFreq = (float) (logicFreq * (clockDeviation / 1000.0));
            adcClockFreq = (float) (adcFreq * (clockDeviation / 1000.0));
            usbClockFreq = (float) (usbFreq * (clockDeviation / 1000.0));
        } catch (final HardwareInterfaceException e) {
            // No clock update on failure.
        }

        CypressFX3.log
                .info(String.format("Device clock frequencies - Logic: %f, ADC: %f, USB: %f.", logicClockFreq, adcClockFreq, usbClockFreq));
    }

    @Override
    protected int adjustHWParam(final short moduleAddr, final short paramAddr, final int param) {
        if (!updatedRealClockValues) {
            getRealClockValues();
            updatedRealClockValues = true;
        }

        if ((moduleAddr == CypressFX3.FPGA_APS) && (paramAddr == 12)) {
            // Exposure multiplied by clock.
            return (int) (param * adcClockFreq);
        }

        if ((moduleAddr == CypressFX3.FPGA_APS) && (paramAddr == 13)) {
            // FrameInterval multiplied by clock.
            return (int) (param * adcClockFreq);
        }

        if ((moduleAddr == CypressFX3.FPGA_USB) && (paramAddr == 1)) {
            // Early packet delay is 125µs slices on host, but in cycles
            // @ USB_CLOCK_FREQ on FPGA, so we must multiply here.
            return (int) (param * (125.0f * usbClockFreq));
        }

        // No change by default.
        return (param);
    }

    public static final int CHIP_DAVIS240A = 0;
    public static final int CHIP_DAVIS240B = 1;
    public static final int CHIP_DAVIS240C = 2;
    public static final int CHIP_DAVIS128 = 3;
    public static final int CHIP_DAVIS346A = 4;
    public static final int CHIP_DAVIS346B = 5;
    public static final int CHIP_DAVIS640 = 6;
    public static final int CHIP_DAVISRGB = 7;
    public static final int CHIP_DAVIS208 = 8;
    public static final int CHIP_DAVIS346C = 9;

    /**
     * This reader understands the format of raw USB data and translates to the
     * AEPacketRaw
     */
    public class RetinaAEReader extends CypressFX3.AEReader implements PropertyChangeListener {

        private final int chipID;

        private int wrapAdd;
        private int lastTimestamp;
        private int currentTimestamp;
        private final DeviceTimestampDrift.Correction timestampDrift =
                new DeviceTimestampDrift.Correction(DeviceTimestampDrift.Model.DAVIS);

        /** Host microseconds. {@link #currentTimestamp} stays in device ticks for wrap checks. */
        private int hostTimestamp(int deviceUs) {
            return timestampDrift.toHostUs(deviceUs);
        }

        private int dvsLastY;
        private final boolean dvsInvertXY;
        private final int dvsSizeX;
        private final int dvsSizeY;

        private static final int APS_READOUT_TYPES_NUM = 2;
        private static final int APS_READOUT_RESET = 0;
        private static final int APS_READOUT_SIGNAL = 1;
        private int apsCurrentReadoutType;
        private int apsRGBPixelOffset;
        private boolean apsRGBPixelOffsetDirection;
        private final short[] apsCountX;
        private final short[] apsCountY;
        private final boolean apsInvertXY;
        private final boolean apsFlipX;
        private final boolean apsFlipY;
        private final int apsSizeX;
        private final int apsSizeY;

        private static final int IMU_DATA_LENGTH = 7;
        private static final int IMU_TYPE_TEMP = 0x01;
        private static final int IMU_TYPE_GYRO = 0x02;
        private static final int IMU_TYPE_ACCEL = 0x04;
        private final short[] imuEvents;
        private final boolean imuFlipX;
        private final boolean imuFlipY;
        private final boolean imuFlipZ;
        private int imuType;
        private int imuCount;
        private byte imuTmpData;

        /** jAER 3.0 typed demux into PacketBundle (alongside AEPacketRaw for DVS). */
        private final DavisUsbPacketBundleBuilder typedBuilder = new DavisUsbPacketBundleBuilder();
        private boolean rollingShutterFrame;

        /** SciDVS GAER decode path: eager decoder and sinks, lazy resolved mode flag. */
        private final SciDVSGaerDecoder gaerDecoder;
        private final SciDVSGaerRawSink gaerRawSink;
        private final SciDVSGaerTypedSink gaerTypedSink;
        private Boolean gaerResolved;
        private boolean streamGeometryLogged;

        public RetinaAEReader(final CypressFX3 cypress) throws HardwareInterfaceException {
            super(cypress);

            if (getPID() == DAViSFX3HardwareInterface.PID_FX2) {
                // FX2 firmware now emulates the same interface as FX3 firmware, so we support it here too.
                checkFirmwareLogic(DAViSFX3HardwareInterface.REQUIRED_FIRMWARE_VERSION_FX2,
                        DAViSFX3HardwareInterface.REQUIRED_LOGIC_REVISION_FX2);
            } else {
                checkFirmwareLogic(DAViSFX3HardwareInterface.REQUIRED_FIRMWARE_VERSION_FX3,
                        DAViSFX3HardwareInterface.REQUIRED_LOGIC_REVISION_FX3);
            }

            apsCountX = new short[RetinaAEReader.APS_READOUT_TYPES_NUM];
            apsCountY = new short[RetinaAEReader.APS_READOUT_TYPES_NUM];

            initFrame();

            imuEvents = new short[RetinaAEReader.IMU_DATA_LENGTH];

            chipID = spiConfigReceive(CypressFX3.FPGA_SYSINFO, (short) 1);
            // Color APS assembler not ready — keep legacy extractBundle for RGB chips
            if (chipID == DAViSFX3HardwareInterface.CHIP_DAVISRGB && usbTypedDemuxActive) {
                usbTypedDemuxActive = false;
                CypressFX3.log.info("DAViSFX3: USB typed demux disabled for DAVIS RGB (use extractBundle)");
            }

            apsSizeX = spiConfigReceive(CypressFX3.FPGA_APS, (short) 0);
            apsSizeY = spiConfigReceive(CypressFX3.FPGA_APS, (short) 1);

            final int chipAPSStreamStart = spiConfigReceive(CypressFX3.FPGA_APS, (short) 2);
            apsInvertXY = (chipAPSStreamStart & 0x04) != 0;
            apsFlipX = (chipAPSStreamStart & 0x02) != 0;
            apsFlipY = (chipAPSStreamStart & 0x01) != 0;

            dvsSizeX = spiConfigReceive(CypressFX3.FPGA_DVS, (short) 0);
            dvsSizeY = spiConfigReceive(CypressFX3.FPGA_DVS, (short) 1);

            dvsInvertXY = (spiConfigReceive(CypressFX3.FPGA_DVS, (short) 2) & 0x04) != 0;

            final int imuOrientation = spiConfigReceive(CypressFX3.FPGA_IMU, (short) 1);
            imuFlipX = (imuOrientation & 0x04) != 0;
            imuFlipY = (imuOrientation & 0x02) != 0;
            imuFlipZ = (imuOrientation & 0x01) != 0;

            updateTimestampMasterStatus();

            gaerDecoder = new SciDVSGaerDecoder(new SciDVSGaerDecoder.Config(
                    chipID, dvsSizeX, dvsSizeY, dvsInvertXY,
                    apsSizeX, apsSizeY, apsInvertXY, apsFlipX, apsFlipY,
                    imuFlipX, imuFlipY, imuFlipZ), super.toString(), this::shouldLogGaerWarning);
            gaerRawSink = new SciDVSGaerRawSink(
                    DAViSFX3HardwareInterface.this::getAEBufferSize,
                    this::handleGaerTimestampReset,
                    () -> !usbTypedDemuxActive || dualWriteApsImuAe);
            gaerTypedSink = new SciDVSGaerTypedSink(
                    typedBuilder, gaerRawSink,
                    () -> getChip() != null ? getChip().getSizeX() : dvsSizeX,
                    this::handleGaerTimestampReset);
            logStreamGeometry();
        }

        /**
         * FPGA DVS/APS registers are stream axes. Davis346 is chip 346×260 and
         * FPGA DVS 260×346 when {@code invertXY} is set — not a wrong AEChip.
         */
        private void logStreamGeometry() {
            final int dvsLogicalW = dvsInvertXY ? dvsSizeY : dvsSizeX;
            final int dvsLogicalH = dvsInvertXY ? dvsSizeX : dvsSizeY;
            final int apsLogicalW = apsInvertXY ? apsSizeY : apsSizeX;
            final int apsLogicalH = apsInvertXY ? apsSizeX : apsSizeY;
            CypressFX3.log.info(String.format(
                    "DAViSFX3 FPGA stream DVS %dx%d invertXY=%s → logical %dx%d; APS %dx%d invertXY=%s flipX=%s flipY=%s → logical %dx%d",
                    dvsSizeX, dvsSizeY, dvsInvertXY, dvsLogicalW, dvsLogicalH,
                    apsSizeX, apsSizeY, apsInvertXY, apsFlipX, apsFlipY, apsLogicalW, apsLogicalH));
            if (getChip() == null) {
                return;
            }
            streamGeometryLogged = true;
            final int chipW = getChip().getSizeX();
            final int chipH = getChip().getSizeY();
            final String chipName = getChip().getClass().getSimpleName();
            if (chipW == dvsLogicalW && chipH == dvsLogicalH) {
                if (dvsInvertXY && (chipW != dvsSizeX || chipH != dvsSizeY)) {
                    CypressFX3.log.info(String.format(
                            "DAViSFX3 %s %dx%d matches FPGA DVS after invertXY (stream %dx%d)",
                            chipName, chipW, chipH, dvsSizeX, dvsSizeY));
                }
            } else {
                CypressFX3.log.warning(String.format(
                        "DAViSFX3 %s %dx%d does not match FPGA DVS logical %dx%d (stream %dx%d invertXY=%s)",
                        chipName, chipW, chipH, dvsLogicalW, dvsLogicalH, dvsSizeX, dvsSizeY, dvsInvertXY));
            }
            if (chipW != apsLogicalW || chipH != apsLogicalH) {
                CypressFX3.log.warning(String.format(
                        "DAViSFX3 %s %dx%d does not match FPGA APS logical %dx%d (stream %dx%d invertXY=%s); "
                                + "USB frame samples may clip or leave a black region",
                        chipName, chipW, chipH, apsLogicalW, apsLogicalH, apsSizeX, apsSizeY, apsInvertXY));
            }
        }

        private boolean shouldLogGaerWarning() {
            return (warningCount++ % WARNING_INTERVAL) == 0;
        }

        private void handleGaerTimestampReset() {
            updateTimestampMasterStatus();
            discardPreResetCapturedEvents();
            rewindTypedBuildersAfterTimestampReset();
            CypressFX3.log.info("Timestamp reset event received on " + super.toString()
                    + " at System.currentTimeMillis()=" + System.currentTimeMillis());
        }

        @Override
        protected void rewindTypedBuildersAfterTimestampReset() {
            typedBuilder.rewindCurrentSlot();
            gaerRawSink.rewindCapture();
        }

        private void checkMonotonicTimestamp() {
            if (currentTimestamp <= lastTimestamp && warningCount % WARNING_INTERVAL == 0) {
                CypressFX3.log.severe(toString() + ": non strictly-monotonic timestamp detected: lastTimestamp=" + lastTimestamp
                        + ", currentTimestamp=" + currentTimestamp + ", difference=" + (lastTimestamp - currentTimestamp) + ".");
            }
            warningCount++;
        }

        private void initFrame() {
            apsCurrentReadoutType = RetinaAEReader.APS_READOUT_RESET;
            Arrays.fill(apsCountX, 0, RetinaAEReader.APS_READOUT_TYPES_NUM, (short) 0);
            Arrays.fill(apsCountY, 0, RetinaAEReader.APS_READOUT_TYPES_NUM, (short) 0);
        }

        /**
         * USBTransferThread restart (reset, failed IN queue, cooldown retry)
         * reuses this reader. APS counters, IMU parse, and the frame assembler
         * must not keep the previous session's mid-frame state.
         */
        @Override
        protected void resetDecodeState() {
            initFrame();
            wrapAdd = 0;
            lastTimestamp = 0;
            currentTimestamp = 0;
            dvsLastY = 0;
            imuCount = 0;
            imuType = 0;
            imuTmpData = 0;
            rollingShutterFrame = false;
            typedBuilder.resetAssembler();
            if (gaerDecoder != null) {
                gaerDecoder.resetApsState();
            }
            if (getChip() instanceof DavisBaseCamera) {
                ((DavisBaseCamera) getChip()).resetUsbApsAssembler();
            }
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
                final PacketBundle typedOut = usbTypedDemuxActive ? packetBundlePool.writeBuffer() : null;
                if (typedOut != null) {
                    typedBuilder.attach(typedOut, getChip(), apsSizeX, apsSizeY);
                }

                final boolean gaerModeUnresolved = gaerResolved == null;
                if (gaerModeUnresolved && getChip() != null) {
                    gaerResolved = SciDVSGaerMode.resolveFromSystemProperty(
                            getChip() instanceof SciDVS, CypressFX3.log);
                    CypressFX3.log.info("DAViSFX3 SciDVS GAER selected=" + gaerResolved
                            + " rawProperty=" + System.getProperty(SciDVSGaerMode.PROPERTY)
                            + " chipClass=" + (getChip() == null ? "null" : getChip().getClass().getName()));
                    if (!streamGeometryLogged) {
                        logStreamGeometry();
                    }
                }

                if (gaerResolved != null && gaerResolved) {
                    gaerRawSink.begin(buffer, eventCounter);
                    gaerDecoder.decode(b, typedOut != null ? gaerTypedSink : gaerRawSink);
                    eventCounter = gaerRawSink.end();
                    if (typedOut != null) {
                        typedBuilder.flushAll();
                        typedOut.setRawPacket(buffer);
                    }
                    return;
                }

                // Truncate off any extra partial event.
                if ((b.limit() & 0x01) != 0) {
                    CypressFX3.log.severe(b.limit() + " bytes received via USB, which is not a multiple of two.");
                    b.limit(b.limit() & ~0x01);
                }

                buffer.lastCaptureIndex = eventCounter;

                final ShortBuffer sBuf = b.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer();

                for (int i = 0; i < sBuf.limit(); i++) {
                    final short event = sBuf.get(i);

                    // Check if timestamp
                    if ((event & 0x8000) != 0) {
                        // Is a timestamp! Expand to 32 bits. (Tick is 1us already.)
                        lastTimestamp = currentTimestamp;
                        currentTimestamp = wrapAdd + (event & 0x7FFF);

                        // Check monotonicity of timestamps.
                        checkMonotonicTimestamp();
                    } else {
                        // Look at the code, to determine event and data
                        // type
                        final byte code = (byte) ((event & 0x7000) >>> 12);
                        final short data = (short) (event & 0x0FFF);

                        switch (code) {
                            case 0: // Special event
                                switch (data) {
                                    case 0: // Ignore this, but log it.
                                        CypressFX3.log.severe("Caught special reserved event!");
                                        break;

                                    case 1: // Timetamp reset
                                        wrapAdd = 0;
                                        lastTimestamp = 0;
                                        currentTimestamp = 0;

                                        updateTimestampMasterStatus();
                                        discardPreResetCapturedEvents();
                                        rewindTypedBuildersAfterTimestampReset();

                                        CypressFX3.log.info("Timestamp reset event received on " + super.toString()
                                                + " at System.currentTimeMillis()=" + System.currentTimeMillis());
                                        break;

                                    case 2: // External input (falling edge)
                                    case 3: // External input (rising edge)
                                    case 4: // External input (pulse)
                                        CypressFX3.log.finer("External input event received.");

                                        if (typedOut != null) {
                                            typedBuilder.addExternal(data, hostTimestamp(currentTimestamp));
                                        }
                                        if (ensureCapacity(buffer, eventCounter + 1)) {
                                            buffer.getAddresses()[eventCounter] = DavisChip.EXTERNAL_INPUT_EVENT_ADDR + data;
                                            buffer.getTimestamps()[eventCounter++] = hostTimestamp(currentTimestamp);
                                        }
                                        break;

                                    case 5: // IMU Start (6 axes)
                                        CypressFX3.log.finest("IMU6 Start event received.");

                                        imuCount = 0;
                                        imuType = 0;

                                        break;

                                    case 7: // IMU End
                                        CypressFX3.log.finest("IMU End event received.");

                                        if (imuCount == (2 * RetinaAEReader.IMU_DATA_LENGTH)) {
                                            final IMUSample imuSample = new IMUSample(hostTimestamp(currentTimestamp), imuEvents);
                                            if (typedOut != null) {
                                                typedBuilder.addImu(imuSample);
                                            }
                                            // Dual-write IMU AEs only when demux off or prefs request validation path
                                            if ((typedOut == null || dualWriteApsImuAe)
                                                    && ensureCapacity(buffer, eventCounter + IMUSample.SIZE_EVENTS)) {
                                                eventCounter += imuSample.writeToPacket(buffer, eventCounter);
                                            }
                                        } else {
                                            if (warningCount % WARNING_INTERVAL == 0) {
                                                CypressFX3.log.info(
                                                        "IMU End: failed to validate IMU sample count (" + imuCount + "), discarding samples.");
                                                warningCount++;
                                            }
                                        }
                                        break;

                                    case 8: // APS Global Shutter Frame Start
                                        CypressFX3.log.finest("APS GS Frame Start event received.");
                                        rollingShutterFrame = false;
                                        if (typedOut != null) {
                                            typedBuilder.onFrameStart(false, hostTimestamp(currentTimestamp));
                                        }
                                        initFrame();
                                        break;

                                    case 9: // APS Rolling Shutter Frame Start
                                        CypressFX3.log.finest("APS RS Frame Start event received.");
                                        rollingShutterFrame = true;
                                        if (typedOut != null) {
                                            typedBuilder.onFrameStart(true, hostTimestamp(currentTimestamp));
                                        }
                                        initFrame();
                                        break;

                                    case 10: // APS Frame End
                                        CypressFX3.log.finest("APS Frame End event received.");

                                        boolean columnCountsOk = true;
                                        for (int j = 0; j < RetinaAEReader.APS_READOUT_TYPES_NUM; j++) {
                                            if (apsCountX[j] != apsSizeX) {
                                                columnCountsOk = false;
                                                if (warningCount % WARNING_INTERVAL == 0) {
                                                    CypressFX3.log.severe("APS Frame End: wrong column count [" + j + " - " + apsCountX[j]
                                                            + "/" + apsSizeX + "] (FPGA APS stream). Missing columns are not filled by WaitOnTransferStall.");
                                                }
                                                warningCount++;
                                            }
                                        }
                                        noteApsFrameCounts(columnCountsOk);
                                        if (typedOut != null) {
                                            typedBuilder.onFrameEnd(hostTimestamp(currentTimestamp));
                                        }

                                        break;

                                    case 11: // APS Reset Column Start
                                        CypressFX3.log.finest("APS Reset Column Start event received.");

                                        apsCurrentReadoutType = RetinaAEReader.APS_READOUT_RESET;
                                        apsCountY[apsCurrentReadoutType] = 0;

                                        apsRGBPixelOffsetDirection = false;
                                        apsRGBPixelOffset = 1; // RGB support, first pixel of row always even.

                                        break;

                                    case 12: // APS Signal Column Start
                                        CypressFX3.log.finest("APS Signal Column Start event received.");

                                        apsCurrentReadoutType = RetinaAEReader.APS_READOUT_SIGNAL;
                                        apsCountY[apsCurrentReadoutType] = 0;

                                        apsRGBPixelOffsetDirection = false;
                                        apsRGBPixelOffset = 1; // RGB support, first pixel of row always even.

                                        break;

                                    case 13: // APS Column End
                                        CypressFX3.log.finest("APS Column End event received.");

                                        if (apsCountY[apsCurrentReadoutType] != apsSizeY && warningCount % WARNING_INTERVAL == 0) {
                                            CypressFX3.log.severe("APS Column End: wrong row count [" + apsCurrentReadoutType + " - "
                                                    + apsCountY[apsCurrentReadoutType] + "/" + apsSizeY
                                                    + "] (0=reset, 1=signal). Empty or short columns: FPGA APS markers without ADC words, or host counters skipped samples.");
                                            warningCount++;
                                        }

                                        apsCountX[apsCurrentReadoutType]++;

                                        break;

                                    case 14: // APS Exposure Start
                                        // Ignore, exposure is calculated from frame timings.
                                        break;

                                    case 15: // APS Exposure End
                                        // Ignore, exposure is calculated from frame timings.
                                        break;

                                    case 16: // External generator (falling edge)
                                        // Ignore, not supported.
                                        break;

                                    case 17: // External generator (rising edge)
                                        // Ignore, not supported.
                                        break;

                                    default:
                                        CypressFX3.log.severe("Caught special event that can't be handled.");
                                        break;
                                }
                                break;

                            case 1: // Y address
                                // Check range conformity.
                                if (data >= dvsSizeY) {
                                    CypressFX3.log.severe("DVS: Y address out of range (0-" + (dvsSizeY - 1) + "): " + data + ".");
                                    break; // Skip invalid Y address (don't update lastY).
                                }

                                dvsLastY = data;

                                break;

                            case 2: // X address, Polarity OFF
                            case 3: // X address, Polarity ON
                                // Check range conformity (break must not depend on warning throttle).
                                if (data >= dvsSizeX) {
                                    if (warningCount % WARNING_INTERVAL == 0) {
                                        CypressFX3.log.severe("DVS: X address out of range (0-" + (dvsSizeX - 1) + "): " + data + ".");
                                    }
                                    warningCount++;
                                    break;
                                }

                                {
                                    final byte polarity = ((chipID == DAViSFX3HardwareInterface.CHIP_DAVIS208) && (data <= 16))
                                            ? ((byte) (~code))
                                            : (code);
                                    final boolean on = (polarity & 0x01) != 0;
                                    final int packedAddr;
                                    if (dvsInvertXY) {
                                        packedAddr = (((dvsSizeX - 1 - data) << DavisChip.YSHIFT) & DavisChip.YMASK)
                                                | (((dvsSizeY - 1 - dvsLastY) << DavisChip.XSHIFT) & DavisChip.XMASK)
                                                | (((polarity & 0x01) << DavisChip.POLSHIFT) & DavisChip.POLMASK);
                                    } else {
                                        packedAddr = (((dvsSizeY - 1 - dvsLastY) << DavisChip.YSHIFT) & DavisChip.YMASK)
                                                | (((dvsSizeX - 1 - data) << DavisChip.XSHIFT) & DavisChip.XMASK)
                                                | (((polarity & 0x01) << DavisChip.POLSHIFT) & DavisChip.POLMASK);
                                    }
                                    // Match DavisEventExtractor.extractBundleTyped: unflip X with chip sizeX,
                                    // not FPGA dvsSizeX (they differ when dvsInvertXY swaps stream axes).
                                    if (typedOut != null) {
                                        final int sx1 = (getChip() != null ? getChip().getSizeX() : dvsSizeX) - 1;
                                        final int addrX = sx1 - ((packedAddr & DavisChip.XMASK) >>> DavisChip.XSHIFT);
                                        final int addrY = (packedAddr & DavisChip.YMASK) >>> DavisChip.YSHIFT;
                                        typedBuilder.addPolarity(addrX, addrY, on, hostTimestamp(currentTimestamp), packedAddr);
                                    }

                                    if (ensureCapacity(buffer, eventCounter + 1)) {
                                        buffer.getAddresses()[eventCounter] = packedAddr;
                                        buffer.getTimestamps()[eventCounter++] = hostTimestamp(currentTimestamp);
                                    }
                                }

                                break;

                            case 4: // APS ADC sample
                                // Missed Column End/Start: wrap to the next column instead of
                                // dropping the rest of the frame (that left 61k–81k/89960 samples).
                                while (apsCountY[apsCurrentReadoutType] >= apsSizeY
                                        && apsCountX[apsCurrentReadoutType] < apsSizeX) {
                                    apsCountX[apsCurrentReadoutType]++;
                                    apsCountY[apsCurrentReadoutType] = 0;
                                    if (warningCount % WARNING_INTERVAL == 0) {
                                        CypressFX3.log.fine("APS ADC sample: implicit column wrap after missed column marker.");
                                    }
                                    warningCount++;
                                }
                                if (apsCountX[apsCurrentReadoutType] >= apsSizeX) {
                                    if (warningCount % WARNING_INTERVAL == 0) {
                                        CypressFX3.log.fine("APS ADC sample: column count is at maximum, discarding further samples.");
                                    }
                                    warningCount++;
                                    break;
                                }

                                // The DAVIS240c chip is flipped along the X axis. This means it's first reading
                                // out the leftmost columns, and not the rightmost ones as in all the other chips.
                                // So, if a 240c is detected, we don't do the artificial sign flip here.
                                int xPos;
                                int yPos;

                                if (apsFlipX) {
                                    xPos = apsSizeX - 1 - apsCountX[apsCurrentReadoutType];
                                } else {
                                    xPos = apsCountX[apsCurrentReadoutType];
                                }

                                if (apsFlipY) {
                                    yPos = apsSizeY - 1 - apsCountY[apsCurrentReadoutType];
                                } else {
                                    yPos = apsCountY[apsCurrentReadoutType];
                                }

                                if (chipID == DAViSFX3HardwareInterface.CHIP_DAVISRGB) {
                                    yPos += apsRGBPixelOffset;
                                }

                                if (apsInvertXY) {
                                    final int temp = xPos;
                                    xPos = yPos;
                                    yPos = temp;
                                }

                                // NOTE 09.2017: logic now uses upper left (CG format) as output.
                                yPos = (apsInvertXY) ? (apsSizeX - 1 - yPos) : (apsSizeY - 1 - yPos);

                                apsCountY[apsCurrentReadoutType]++;

                                // RGB support: first 320 pixels are even, then odd.
                                if (!apsRGBPixelOffsetDirection) { // Increasing
                                    apsRGBPixelOffset++;

                                    if (apsRGBPixelOffset == 321) {
                                        // Switch to decreasing after last even pixel.
                                        apsRGBPixelOffsetDirection = true;
                                        apsRGBPixelOffset = 318;
                                    }
                                } else { // Decreasing
                                    apsRGBPixelOffset -= 3;
                                }

                                if (typedOut != null) {
                                    // pixFirst/Last only for SOF/EOF timestamps; frame completion is count-based
                                    final boolean pixFirst = (apsCountX[apsCurrentReadoutType] == 0)
                                            && (apsCountY[apsCurrentReadoutType] == 1);
                                    final boolean pixLast = (apsCountX[apsCurrentReadoutType] == (apsSizeX - 1))
                                            && (apsCountY[apsCurrentReadoutType] == apsSizeY);
                                    final boolean resetRead = apsCurrentReadoutType == RetinaAEReader.APS_READOUT_RESET;
                                    typedBuilder.setRollingShutter(rollingShutterFrame);
                                    typedBuilder.addApsSample(data & DavisChip.ADC_DATA_MASK, hostTimestamp(currentTimestamp), xPos, yPos,
                                            resetRead, pixFirst, pixLast);
                                }

                                // Dual-write APS AE only for legacy extract or validation (prefs)
                                if ((typedOut == null || dualWriteApsImuAe)
                                        && ensureCapacity(buffer, eventCounter + 1)) {
                                    buffer.getAddresses()[eventCounter] = DavisChip.ADDRESS_TYPE_APS
                                            | ((yPos << DavisChip.YSHIFT) & DavisChip.YMASK) | ((xPos << DavisChip.XSHIFT) & DavisChip.XMASK)
                                            | ((apsCurrentReadoutType << DavisChip.ADC_READCYCLE_SHIFT) & DavisChip.ADC_READCYCLE_MASK)
                                            | (data & DavisChip.ADC_DATA_MASK);
                                    buffer.getTimestamps()[eventCounter++] = hostTimestamp(currentTimestamp);
                                }
                                break;

                            case 5: // Misc 8bit data.
                                final byte misc8Code = (byte) ((data & 0x0F00) >>> 8);
                                final byte misc8Data = (byte) (data & 0x00FF);

                                switch (misc8Code) {
                                    case 0:
                                        // IMU data event.
                                        switch (imuCount) {
                                            case 0:
                                            case 2:
                                            case 4:
                                            case 6:
                                            case 8:
                                            case 10:
                                            case 12:
                                                imuTmpData = misc8Data;
                                                break;

                                            case 1: // Accel X
                                                imuEvents[0] = (short) (((imuTmpData & 0x00FF) << 8) | (misc8Data & 0x00FF));
                                                if (imuFlipX) {
                                                    imuEvents[0] = (short) -imuEvents[0];
                                                }
                                                break;

                                            case 3: // Accel Y
                                                imuEvents[1] = (short) (((imuTmpData & 0x00FF) << 8) | (misc8Data & 0x00FF));
                                                if (imuFlipY) {
                                                    imuEvents[1] = (short) -imuEvents[1];
                                                }
                                                break;

                                            case 5: // Accel Z
                                                imuEvents[2] = (short) (((imuTmpData & 0x00FF) << 8) | (misc8Data & 0x00FF));
                                                if (imuFlipZ) {
                                                    imuEvents[2] = (short) -imuEvents[2];
                                                }

                                                // IMU parser count depends on which data is present.
                                                if ((imuType & RetinaAEReader.IMU_TYPE_TEMP) == 0) {
                                                    if ((imuType & RetinaAEReader.IMU_TYPE_GYRO) != 0) {
                                                        // No temperature, but gyro.
                                                        imuCount += 2;
                                                    } else {
                                                        // No others enabled.
                                                        imuCount += 8;
                                                    }
                                                }
                                                break;

                                            case 7: // Temperature
                                                imuEvents[3] = (short) (((imuTmpData & 0x00FF) << 8) | (misc8Data & 0x00FF));

                                                // IMU parser count depends on which data is present.
                                                if ((imuType & RetinaAEReader.IMU_TYPE_GYRO) == 0) {
                                                    // No others enabled.
                                                    imuCount += 6;
                                                }
                                                break;

                                            case 9: // Gyro X
                                                imuEvents[4] = (short) (((imuTmpData & 0x00FF) << 8) | (misc8Data & 0x00FF));
                                                if (imuFlipX) {
                                                    imuEvents[4] = (short) -imuEvents[4];
                                                }
                                                break;

                                            case 11: // Gyro Y
                                                imuEvents[5] = (short) (((imuTmpData & 0x00FF) << 8) | (misc8Data & 0x00FF));
                                                if (imuFlipY) {
                                                    imuEvents[5] = (short) -imuEvents[5];
                                                }
                                                break;

                                            case 13: // Gyro Z
                                                imuEvents[6] = (short) (((imuTmpData & 0x00FF) << 8) | (misc8Data & 0x00FF));
                                                if (imuFlipZ) {
                                                    imuEvents[6] = (short) -imuEvents[6];
                                                }
                                                break;
                                        }

                                        imuCount++;

                                        break;

                                    case 1: // APS ROI Size Part 1 (bits 15-8).
                                    case 2: // APS ROI Size Part 2 (bits 7-0).
                                        // Ignore ROI events, not supported.
                                        break;

                                    case 3:
                                        // Scale for accel/gyro come from its configuration directly.
                                        // Set expected type of data to come from IMU (accel, gyro, temp).
                                        imuType = (data >> 5) & 0x07;

                                        // IMU parser start count depends on which data is present.
                                        if ((imuType & RetinaAEReader.IMU_TYPE_ACCEL) != 0) {
                                            // Accelerometer.
                                            imuCount = 0;
                                        } else if ((imuType & RetinaAEReader.IMU_TYPE_TEMP) != 0) {
                                            // Temperature
                                            imuCount = 6;
                                        } else if ((imuType & RetinaAEReader.IMU_TYPE_GYRO) != 0) {
                                            // Gyroscope.
                                            imuCount = 8;
                                        } else {
                                            // Nothing, should never happen.
                                            imuCount = 14;
                                        }

                                        break;

                                    default:
                                        CypressFX3.log.severe("Caught Misc8 event that can't be handled.");
                                        break;
                                }

                                break;

                            case 6:  // Misc 11bit data.
                                final byte misc11Code = (byte) ((data & 0x0800) >> 11);

                                switch (misc11Code) {
                                    case 0:
                                        // APS Exposure Information, ignore for now.
                                        break;
                                    case 1:
                                        // Used by davis346Zynq to send hardware ip calculation result
                                        // Every hw_ip result is appened to the x address.
                                        // Current eventCounter is already added by 1 while extracting x address,
                                        // thus we need to substract 1 here.
                                        if (eventCounter >= 1 && ensureCapacity(buffer, eventCounter)) {
                                            buffer.getAddresses()[eventCounter - 1] |= data & 0x7ff;
                                        }
                                        break;

                                    default:
                                        CypressFX3.log.severe("Caught Misc10 event that can't be handled.");
                                        break;
                                }

                                break;

                            case 7: // Timestamp wrap
                                // Each wrap is 2^15 us (~32ms), and we have
                                // to multiply it with the wrap counter,
                                // which is located in the data part of this
                                // event.
                                wrapAdd += (0x8000L * data);

                                lastTimestamp = currentTimestamp;
                                currentTimestamp = wrapAdd;

                                // Check monotonicity of timestamps.
                                checkMonotonicTimestamp();

                                CypressFX3.log.finer(
                                        String.format("Timestamp wrap event received on %s with multiplier of %d.", super.toString(), data));
                                break;

                            default:
                                CypressFX3.log.severe("Caught event that can't be handled.");
                                break;
                        }
                    }
                } // end loop over usb data buffer

                if (typedOut != null) {
                    typedBuilder.flushAll();
                    typedOut.setRawPacket(buffer);
                }

                buffer.setNumEvents(eventCounter);
                // write capture size
                buffer.lastCaptureLength = eventCounter - buffer.lastCaptureIndex;
            } // sync on aePacketRawPool
        }

        @Override
        public void propertyChange(final PropertyChangeEvent arg0) {
            // Do nothing here, IMU comes directly via event-stream.
        }
    }
}
