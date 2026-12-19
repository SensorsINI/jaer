/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package eu.seebetter.ini.chips.davis;

import java.awt.Color;
import java.awt.Font;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.geom.Rectangle2D;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ByteBuffer;
import java.util.Iterator;
import java.util.Scanner;
import java.util.logging.Level;

import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JSeparator;
import javax.swing.KeyStroke;
import javax.swing.ProgressMonitor;

import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GL2ES2;
import com.jogamp.opengl.GLAutoDrawable;
import com.jogamp.opengl.GLException;
import com.jogamp.opengl.glu.GLU;
import com.jogamp.opengl.glu.GLUquadric;
import com.jogamp.opengl.util.awt.TextRenderer;

import eu.seebetter.ini.chips.DavisChip;
import eu.seebetter.ini.chips.davis.imu.IMUSample;
import java.util.ArrayList;
import javax.swing.JCheckBoxMenuItem;
import net.sf.jaer.JaerConstants;
import net.sf.jaer.UsbDevice;
import net.sf.jaer.UsbDevices;
import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.aemonitor.EventRaw;
import net.sf.jaer.biasgen.BiasgenHardwareInterface;
import net.sf.jaer.chip.Chip;
import net.sf.jaer.chip.EventExtractor2D;
import net.sf.jaer.chip.RetinaExtractor;
import net.sf.jaer.event.ApsDvsEvent;
import net.sf.jaer.event.ApsDvsEvent.ColorFilter;
import net.sf.jaer.event.ApsDvsEvent.ReadoutType;
import net.sf.jaer.event.ApsDvsEventPacket;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.FramePacket;
import net.sf.jaer.event.ImuPacket;
import net.sf.jaer.event.OutputEventIterator;
import net.sf.jaer.event.PacketBundle;
import net.sf.jaer.event.PolarityEvent;
import net.sf.jaer.event.TypedEvent;
import net.sf.jaer.eventio.AEFileInputStreamInterface;
import net.sf.jaer.eventio.aedat4.Aedat4FileInputStream;
import net.sf.jaer.graphics.Chip2DRenderer;
import net.sf.jaer.graphics.ChipRendererDisplayMethod;
import net.sf.jaer.graphics.DavisRenderer;
import net.sf.jaer.graphics.ChipRendererDisplayMethodRGBA;
import net.sf.jaer.graphics.DisplayMethod;
import net.sf.jaer.hardwareinterface.HardwareInterface;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;
import net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.CypressFX3;
import net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.CypressFX3.SPIConfigSequence;
import net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.DAViSFX3HardwareInterface;
import net.sf.jaer.util.EngineeringFormat;
import net.sf.jaer.util.RemoteControlCommand;
import net.sf.jaer.util.RemoteControlled;
import net.sf.jaer.util.TextRendererScale;
import net.sf.jaer.util.WarningDialogWithDontShowPreference;
import net.sf.jaer.util.histogram.AbstractHistogram;

/**
 * Abstract base camera class for SeeBetter DAVIS cameras.
 *
 * @author tobi
 */
@UsbDevices({
    @UsbDevice(vid = CypressFX3.VID, pid = DAViSFX3HardwareInterface.PID_FX3),
    @UsbDevice(vid = CypressFX3.VID, pid = DAViSFX3HardwareInterface.PID_FX2)
})
abstract public class DavisBaseCamera extends DavisChip implements RemoteControlled {

//    public static final String HELP_URL_HW_USERGUIDES = "http://inilabs.com/support/hardware/";
//    public static final String USER_GUIDE_URL_DAVIS240 = "http://inilabs.com/support/hardware/davis240/";
    // Remote control support
    private final String CMD_EXPOSURE = "exposure";
    private final String CMD_GET_IMU_TEMPERATURE_C = "getImuTemperature";
    private final String CMD_SET_APS_ENABLED = "setApsEnabled", CMD_SET_DVS_ENABLED = "setDvsEnabled", CMD_SET_IMU_ENABLED = "setImuEnabled";

    protected DavisDisplayMethod davisDisplayMethod;
    protected DavisConfig davisConfig;
    protected DavisRenderer davisRenderer = null; // renderer is set by child subclasses of particular cameras

    private int autoshotThresholdEvents = getPrefs().getInt("DavisBaseCamera.autoshotThresholdEvents", 0);
    private boolean showImageHistogram = getPrefs().getBoolean("DavisBaseCamera.showImageHistogram", false);

    // exposure variables
    private float exposureMeasuredMs;
    protected int exposureDurationUs; // measured or from register exposure time
    protected int frameExposureEndTimestampUs; // first events of signal read
    protected int frameExposureStartTimestampUs; // timestamp of first sample from frame

    // readout variables
    protected int frameReadoutStartTimestampUs;
    protected int frameReadoutEndTimestampUs;
    protected int frameIntervalUs; // internal measured variable, set during rendering. Time between this frame and previous one

    private int frameCount;
    private float frameRateHz;
    /** Last APS {@link FramePacket} already counted in {@link #noteUsbAssembledFrame}. */
    private boolean haveNotedAssembledFrame;
    private long lastNotedFrameStartUs;
    private long lastNotedFrameEndUs;

    protected IMUSample imuSample; // latest IMUSample from sensor

//    private JComponent helpMenuItem1 = null;
//    private JComponent helpMenuItem2 = null;
//    private JComponent helpMenuItem3 = null;
    /**
     * The DAVIS menu in AEViewer
     */
    protected JMenu davisMenu = null;
    private CaptureShowEventsAction captureShowEventsAction;
    private CaptureShowFramesAction captureShowFramesAction;
    private ToggleIMU toggleImuAction;

    /**
     * These points are the first and last pixel APS read out from the array.
     * Subclasses must set and use these values in the firstFrameAddress and
     * lastFrameAddress methods and event filters that transform the APS
     * addresses can modify these values to properly account for the order of
     * readout, e.g. in RotateFilter.
     *
     */
    private Point apsFirstPixelReadOut;
    private Point apsLastPixelReadOut;

    public DavisBaseCamera() {
        super();

        setName("DavisBaseCamera");
        setEventClass(ApsDvsEvent.class);

        setNumCellTypes(3); // two are polarity and last is intensity
        setPixelHeightUm(18.5f);
        setPixelWidthUm(18.5f);

        setEventExtractor(new DavisEventExtractor(this));

        davisDisplayMethod = new DavisDisplayMethod(this);
        // find ChipRendererDisplayMethod and remove it
        ArrayList<DisplayMethod> methods = getCanvas().getDisplayMethods();
        DisplayMethod toRemove = null;
        for (DisplayMethod m : methods) {
            if (m instanceof ChipRendererDisplayMethod) {
                toRemove = m;
            }
        }
        if (toRemove != null) {
            getCanvas().removeDisplayMethod(toRemove);
        }
        getCanvas().addDisplayMethod(davisDisplayMethod);
        getCanvas().setDisplayMethod(davisDisplayMethod);

        davisConfig = null; // Biasgen is assigned in child classes. Needs X/Y sizes.
        setBiasgen(davisConfig);

        setApsFirstPixelReadOut(null); // FirstPixel Point assigned in child classes. Needs X/Y sizes.
        setApsLastPixelReadOut(null); // LastPixel Point assigned in child classes. Needs X/Y sizes.

        if (getRemoteControl() != null) {
            getRemoteControl().addCommandListener(this, CMD_EXPOSURE, CMD_EXPOSURE + " val - sets exposure. val in ms.");
            getRemoteControl().addCommandListener(this, CMD_GET_IMU_TEMPERATURE_C, CMD_GET_IMU_TEMPERATURE_C + "returns string value of IMU temperature in Celsius.");
            getRemoteControl().addCommandListener(this, CMD_SET_APS_ENABLED, CMD_SET_APS_ENABLED + "[0|1] - sets APS frames enabled");
            getRemoteControl().addCommandListener(this, CMD_SET_DVS_ENABLED, CMD_SET_DVS_ENABLED + "[0|1] - sets DVS events enabled");
            getRemoteControl().addCommandListener(this, CMD_SET_IMU_ENABLED, CMD_SET_IMU_ENABLED + "[0|1]- sets IMU enabled");
        }
    }

    @Override
    public void onDeregistration() {
        super.onDeregistration();
        if (getAeViewer() == null) {
            return;
        }
//        getAeViewer().removeHelpItem(helpMenuItem1);
//        getAeViewer().removeHelpItem(helpMenuItem2);
//        getAeViewer().removeHelpItem(helpMenuItem3);
        if (davisMenu != null) {
            getAeViewer().removeMenu(davisMenu);
            davisMenu = null;
        }
        captureShowEventsAction = null;
        captureShowFramesAction = null;
        toggleImuAction = null;
    }

    @Override
    public void onRegistration() {
        super.onRegistration();
        if (getAeViewer() == null) {
            return;
        }
//        helpMenuItem1 = getAeViewer().addHelpURLItem(DavisBaseCamera.HELP_URL_HW_USERGUIDES, "inilabs hardware user guides overview", "Opens product overview guide");
//        helpMenuItem2 = getAeViewer().addHelpURLItem(DavisBaseCamera.USER_GUIDE_URL_DAVIS240, "DAVIS240 user guide",
//                "Opens DAVIS240 user guide");
//        helpMenuItem3 = getAeViewer().

        davisMenu = new JMenu("DAVIS");
        captureShowEventsAction = new CaptureShowEventsAction();
        captureShowFramesAction = new CaptureShowFramesAction();
        davisMenu.add(new JCheckBoxMenuItem(captureShowEventsAction));
        davisMenu.add(new JCheckBoxMenuItem(captureShowFramesAction));
        davisMenu.add(new JSeparator());
        davisMenu.add(new JCheckBoxMenuItem(new ShowAPSHistogramAction()));
        davisMenu.add(new JSeparator());
        davisMenu.add(new JCheckBoxMenuItem(new GlobalShutterAction()));
        davisMenu.add(new JSeparator());
        davisMenu.add(new JCheckBoxMenuItem(new AutoExposureAction()));
        davisMenu.add(new JMenuItem(new IncreaseAPSExposure()));
        davisMenu.add(new JMenuItem(new DecreaseExposureAction()));
        davisMenu.add(new JSeparator());
        davisMenu.add(new JCheckBoxMenuItem(new AutoContrastAction()));
        davisMenu.add(new JMenuItem(new IncreaseImageContrast()));
        davisMenu.add(new JMenuItem(new DecreaseImageContrast()));
        davisMenu.add(new JSeparator());
        davisMenu.add(new JMenuItem(new IncreaseFrameRateAction()));
        davisMenu.add(new JMenuItem(new DecreaseFrameRateAction()));
        davisMenu.add(new JSeparator());
        toggleImuAction = new ToggleIMU();
        davisMenu.add(new JCheckBoxMenuItem(toggleImuAction));
        davisMenu.getPopupMenu().setLightWeightPopupEnabled(false);
        getAeViewer().addMenu(davisMenu);
    }

    /**
     * File playback: show every stream present in the recording (events, APS
     * frames, IMU), even if the user had turned them off for live capture.
     * Shift+F still toggles capture and display together afterward.
     */
    public void enableDisplayForOpenRecording(AEFileInputStreamInterface stream) {
        DavisConfig cfg = getDavisConfig();
        if (cfg == null) {
            return;
        }
        boolean frames = !(stream instanceof Aedat4FileInputStream)
                || ((Aedat4FileInputStream) stream).hasFramePackets();
        boolean imu = stream instanceof Aedat4FileInputStream
                && ((Aedat4FileInputStream) stream).hasImuPackets();
        cfg.setDisplayEvents(true);
        if (frames) {
            cfg.setDisplayFrames(true);
            if (getRenderer() instanceof DavisRenderer dr) {
                dr.setDisplayFrames(true);
            }
        }
        if (imu) {
            cfg.setImuEnabled(true);
            cfg.setDisplayImu(true);
        }
        if (getCanvas() != null && davisDisplayMethod != null) {
            getCanvas().setDisplayMethod(davisDisplayMethod);
        }
        if (captureShowEventsAction != null) {
            captureShowEventsAction.putValue(Action.SELECTED_KEY, cfg.isDisplayEvents());
        }
        if (captureShowFramesAction != null) {
            captureShowFramesAction.putValue(Action.SELECTED_KEY, cfg.isDisplayFrames());
        }
        if (toggleImuAction != null) {
            toggleImuAction.putValue(Action.SELECTED_KEY, cfg.isImuEnabled());
        }
        log.info("DAVIS file playback display: events=true frames=" + cfg.isDisplayFrames()
                + " imu=" + cfg.isDisplayImu());
    }

    /**
     * Returns threshold for auto-shot.
     *
     * @return events to shoot frame
     */
    @Override
    public int getAutoshotThresholdEvents() {
        return autoshotThresholdEvents;
    }

    /**
     * Sets threshold for shooting a frame automatically
     *
     * @param thresholdEvents the number of events to trigger shot on. Less than
     * or equal to zero disables auto-shot.
     */
    @Override
    public void setAutoshotThresholdEvents(int thresholdEvents) {
        if (thresholdEvents < 0) {
            thresholdEvents = 0;
        } else if ((thresholdEvents >> 10) >= 1000) {
            WarningDialogWithDontShowPreference d = new WarningDialogWithDontShowPreference(null, false, "Long autoshot threshold",
                    "<html>You have selected <i>Auto-Shot kevents/frame</i> mode, so that an APS frame is triggered every " + (thresholdEvents >> 10) + " <b>thousand<b> events. <p>Selecting a large"
                    + " number here will make it appear that frame capture is not working");
            d.setVisible(true);
        }

        autoshotThresholdEvents = thresholdEvents;
        getPrefs().putInt("DavisBaseCamera.autoshotThresholdEvents", thresholdEvents);

        if (autoshotThresholdEvents == 0) {
            getDavisConfig().setCaptureFramesEnabled(true);
        }
    }

    @Override
    public boolean isShowImageHistogram() {
        return showImageHistogram;
    }

    @Override
    public void setShowImageHistogram(final boolean yes) {
        showImageHistogram = yes;
        getPrefs().putBoolean("DavisBaseCamera.showImageHistogram", yes);
    }

    /**
     * Returns measured exposure time in milliseconds. This measured time is set
     * in the event extractor.
     *
     * @return exposure time in ms
     */
    @Override
    public float getMeasuredExposureMs() {
        return exposureMeasuredMs;
    }

    /**
     * Sets the measured exposureControlRegister. Does not change parameters,
     * only used for recording measured quantity.
     *
     * @param exposureMs the exposureMs to set
     */
    protected void setMeasuredExposureMs(final float exposureMs) {
        final float old = this.exposureMeasuredMs;
        this.exposureMeasuredMs = exposureMs;
        getSupport().firePropertyChange(DavisChip.PROPERTY_MEASURED_EXPOSURE_MS, old, this.exposureMeasuredMs);
    }

    /**
     * Returns the frame counter. This value is set on each end-of-frame sample.
     * It increases without bound and is not affected by rewinding a played-back
     * recording, for instance.
     *
     * @return the frameCount
     */
    @Override
    public int getFrameCount() {
        return frameCount;
    }

    @Override
    public int getFrameExposureEndTimestampUs() {
        return frameExposureEndTimestampUs;
    }

    @Override
    public int getFrameExposureStartTimestampUs() {
        return frameExposureStartTimestampUs;
    }

    @Override
    public float getFrameRateHz() {
        return frameRateHz;
    }

    /**
     * Sets the measured frame rate. Does not change parameters, only used for
     * recording measured quantity and informing GUI listeners.
     *
     * @param frameRateHz the frameRateHz to set
     */
    protected void setFrameRateHz(final float frameRateHz) {
        final float old = this.frameRateHz;
        this.frameRateHz = frameRateHz;
        getSupport().firePropertyChange(DavisChip.PROPERTY_FRAME_RATE_HZ, old, this.frameRateHz);
    }

    /**
     * Returns the current Inertial Measurement Unit sample.
     *
     * @return the imuSample, or null if there is no sample
     */
    public IMUSample getImuSample() {
        return imuSample;
    }

    /** Sets the latest IMU sample (e.g. from AEDAT-4 typed playback). */
    public void setImuSample(IMUSample imuSample) {
        this.imuSample = imuSample;
    }

    /**
     * Updates the DAVIS overlay (frame count / exposure / frame rate) for one
     * completed APS {@link FramePacket}. USB demux, extractBundle, and
     * {@code DavisRenderer} may all report the same frame; paused redraws and
     * overlapping AEDAT-4 time slices also re-blit it. Count each start/end
     * timestamp pair once so the white frame bar advances only on a new APS
     * frame.
     */
    public void noteUsbAssembledFrame(FramePacket frame) {
        if (frame != null) {
            final long start = frame.getTimestampStartUs();
            final long end = frame.getTimestampEndUs();
            if (haveNotedAssembledFrame && (start == lastNotedFrameStartUs) && (end == lastNotedFrameEndUs)) {
                return;
            }
            haveNotedAssembledFrame = true;
            lastNotedFrameStartUs = start;
            lastNotedFrameEndUs = end;
        }
        frameCount++;
        if (frame == null) {
            return;
        }
        if (frame.getExposureUs() > 0) {
            exposureDurationUs = frame.getExposureUs();
            setMeasuredExposureMs(exposureDurationUs / 1000f);
        }
        // Same bookkeeping extractBundle uses for the overlay "Frame rate: X Hz"
        final int sof = (int) frame.getTimestampStartUs();
        if (sof != 0) {
            if (frameExposureStartTimestampUs != 0) {
                final int dt = sof - frameExposureStartTimestampUs;
                if (dt > 0) {
                    frameIntervalUs = dt;
                    setFrameRateHz(1e6f / dt);
                }
            }
            frameExposureStartTimestampUs = sof;
        }
        if (frame.getTimestampEndUs() != 0) {
            frameExposureEndTimestampUs = (int) frame.getTimestampEndUs();
        }
    }

    private void resetFrameOverlayCounters() {
        frameCount = 0;
        haveNotedAssembledFrame = false;
        lastNotedFrameStartUs = 0;
        lastNotedFrameEndUs = 0;
    }

    @Override
    public int getMaxADC() {
        return DavisChip.MAX_ADC;
    }

    /**
     * Returns the preferred DisplayMethod, or ChipRendererDisplayMethod if null
     * preference.
     *
     * @return the method, or null.
     * @see #setPreferredDisplayMethod
     */
    @Override
    public DisplayMethod getPreferredDisplayMethod() {
        return new ChipRendererDisplayMethodRGBA(getCanvas());
    }

    @Override
    public void setPowerDown(final boolean powerDown) {
        getDavisConfig().setCaptureEvents(!powerDown);
    }

    @Override
    public void setADCEnabled(final boolean adcEnabled) {
        getDavisConfig().setCaptureFramesEnabled(adcEnabled);
    }

    /**
     * overrides the Chip setHardware interface to construct a biasgen if one
     * doesn't exist already. Sets the hardware interface and the bias
     * generators hardware interface
     *
     * @param hardwareInterface the interface
     */
    @Override
    public void setHardwareInterface(final HardwareInterface hardwareInterface) {
        resetFrameOverlayCounters();

        this.hardwareInterface = hardwareInterface;
        try {
            if (getBiasgen() == null) {
                setBiasgen(new DavisConfig(this));
            } else {
                getBiasgen().setHardwareInterface((BiasgenHardwareInterface) hardwareInterface);
            }
        } catch (final ClassCastException e) {
            Chip.log.warning(e.getMessage() + ": probably this chip object has a biasgen but the hardware interface doesn't, ignoring");
        }
        resetUsbApsAssembler();
    }

    /**
     * Drop a half-assembled APS frame. The chip extractor outlives AEReader
     * restart and USB reset; leftover {@code inFrame} ignores later samples.
     */
    public void resetUsbApsAssembler() {
        EventExtractor2D ex = getEventExtractor();
        if (ex instanceof DavisEventExtractor) {
            ((DavisEventExtractor) ex).resetApsAssembler();
        }
    }

    /**
     * Constructs the input stream and returns it
     *
     * @param file the file to open
     * @param progressMonitor to monitor progress and allow canceling operation
     * @return the input stream
     * @throws IOException if there is an error
     * @throws InterruptedException if the operation is canceled.
     */
    @Override
    public AEFileInputStreamInterface constuctFileInputStream(final File file, ProgressMonitor progressMonitor) throws IOException, InterruptedException {
        resetFrameOverlayCounters();
        resetUsbApsAssembler();

        return (super.constuctFileInputStream(file, progressMonitor));
    }

    /**
     * The event extractor. Each pixel has two polarities 0 and 1.
     *
     * <p>
     * The bits in the raw data coming from the device are as follows.
     * <p>
     * Bit 0 is polarity, on=1, off=0<br>
     * Bits 1-9 are x address (max value 320)<br>
     * Bits 10-17 are y address (max value 240) <br>
     * <p>
     */
    public class DavisEventExtractor extends RetinaExtractor {

        protected static final long serialVersionUID = 3890914720599660376L;
        protected static final int WARNING_COUNT_DIVIDER = 100000;
        protected static final int WARNING_COUNT_MAX = 100;
        protected int warningCount = 0;

        protected static final int IMU_WARNING_INTERVAL = 1000;
        protected IMUSample.IncompleteIMUSampleException incompleteIMUSampleException = null;
        protected int missedImuSampleCounter = 0;
        protected int badImuDataCounter = 0;

        protected int autoshotEventsSinceLastShot = 0; // autoshot counter

        /** jAER 3.0 typed demux state (extractBundle); does not affect extractPacket. */
        private DavisFrameAssembler frameAssembler;
        private EventPacket<PolarityEvent> bundlePolarityOut;
        private ImuPacket bundleImuOut;
        private PacketBundle reusedBundle;

        public DavisEventExtractor(final DavisBaseCamera chip) {
            super(chip);
            this.setXshift((byte)DavisChip.XSHIFT);
            this.setYshift((byte)DavisChip.YSHIFT);
            this.setXmask((byte)DavisChip.XMASK);
            this.setYmask((byte)DavisChip.YMASK); // used to construct raw address from synthetic events, such as those used for NoiseTesterFilter denoising studies. Ensures unique hashcode for HotPixelFilter
            if (chip instanceof DavisBaseCamera) {
                frameAssembler = new DavisFrameAssembler((DavisBaseCamera) chip);
            }
        }

        private volatile boolean abortExtract;

        /**
         * Drop in-progress APS assembly. Sets {@link #abortExtract} first so a
         * ViewLoop still inside {@link #extractBundleTyped} can stop feeding
         * leftover SignalReads after File → Close.
         */
        void resetApsAssembler() {
            abortExtract = true;
            synchronized (this) {
                if (frameAssembler != null) {
                    frameAssembler.reset();
                }
                abortExtract = false;
            }
        }

        int lastImuTs = 0; // DEBUG

        /**
         * Extracts event objects from the int32 timestamp/address data.
         *
         * @param in the raw events, can be null
         * @return out the processed events. these are partially processed
         * in-place. empty packet is returned if null is supplied as in.
         */
        @Override
        synchronized public EventPacket extractPacket(final AEPacketRaw in) {
            if (!(getChip() instanceof DavisChip)) {
                return null;
            }
            if (out == null) {
                out = new ApsDvsEventPacket(getChip().getEventClass());
            } else {
                out.clear();
            }
            out.setRawPacket(in);
            if (in == null) {
                return out;
            }
            final int n = in.getNumEvents(); // addresses.length;
            final int sx1 = getChip().getSizeX() - 1;
            final boolean rollingShutter = !getDavisConfig().isGlobalShutter();

            final int[] datas = in.getAddresses();
            final int[] timestamps = in.getTimestamps();
            final OutputEventIterator outItr = out.outputIterator();
            // NOTE we must make sure we write ApsDvsEvents when we want them, not reuse the IMUSamples

            // at this point the raw data from the USB IN packet has already been digested to extract timestamps,
            // including timestamp wrap events and timestamp resets.
            // The datas array holds the data, which consists of a mixture of AEs and ADC values.
            // Here we extract the datas and leave the timestamps alone.
            // TODO entire rendering / processing approach is not very efficient now
            final int resetReadCode = ApsDvsEvent.ReadoutType.ResetRead.code, signalReadCode = ApsDvsEvent.ReadoutType.SignalRead.code;

            for (int i = 0; i < n; i++) { // TODO implement skipBy/subsampling, but without missing the frame start/end
                // events and still delivering frames
                final int data = datas[i];

                // IMU samples are handled using ApsDvsEvents by having a field in each ApsDvsEvent that holds a possible ImuSample.
                // The ImuSample is newed for each new sample. This is not super efficient but only occurs at max 1kHz.
                // It does mean that the IMUSamples will build up in the ApsDvsEvent objects (which are reused), so the IMUSample
                // field is set to null when the event is not an ImuSample
                if (incompleteIMUSampleException != null && !IMUSample.isImuAddress(data)) {
                    incompleteIMUSampleException = null;
                }
                if (IMUSample.shouldDecodeImu(data, incompleteIMUSampleException)) {
                        try {
                            final IMUSample.IncompleteIMUSampleException prevIncomplete = incompleteIMUSampleException;
                            final IMUSample possibleSample = IMUSample.constructFromAEPacketRaw(in, i, prevIncomplete);
                            i += IMUSample.advanceAfterCompleteSample(prevIncomplete);
                            incompleteIMUSampleException = null;
                            imuSample = possibleSample; // asking for sample from AEChip now gives this value
                            final ApsDvsEvent imuEvent = new ApsDvsEvent(); // this davis event holds the IMUSample
                            imuEvent.setTimestamp(imuSample.getTimestampUs());
                            imuEvent.setImuSample(imuSample);
                            outItr.writeToNextOutput(imuEvent); // also write the event out to the next output event
                            // System.out.println("lastImu dt="+(imuSample.timestamp-lastImuTs));
                            // lastImuTs=imuSample.timestamp;
                            continue;
                        } catch (final IMUSample.IncompleteIMUSampleException ex) {
                            incompleteIMUSampleException = ex;
                            if ((missedImuSampleCounter++ % DavisEventExtractor.IMU_WARNING_INTERVAL) == 0) {
                                Chip.log.warning(
                                        String.format("%s (obtained %d partial samples so far)", ex.toString(), missedImuSampleCounter));
                            }
                            break; // break out of loop because this packet only contained part of an IMUSample and
                            // formed the end of the packet anyhow. Next time we come back here we will complete
                            // the IMUSample
                        } catch (final IMUSample.BadIMUDataException ex2) {
                            if ((badImuDataCounter++ % DavisEventExtractor.IMU_WARNING_INTERVAL) == 0) {
                                Chip.log.warning(String.format("%s (%d bad samples so far)", ex2.toString(), badImuDataCounter));
                            }
                            incompleteIMUSampleException = null;
                            continue; // continue because there may be other data
                        }
                } // not part of IMU sample follows
                else if ((data & DavisChip.ADDRESS_TYPE_MASK) == DavisChip.ADDRESS_TYPE_DVS) {
                    // DVS event
                    final ApsDvsEvent e = nextApsDvsEvent(outItr); // imu sample possibly contained here set to null by this method
                    e.setReadoutType(ReadoutType.DVS);
                    e.setImuSample(null);
//                    if ((data & DavisChip.EXTERNAL_INPUT_EVENT_ADDR) != 0) { // tobi changed to detect just bit set to transmit rising falling and pulse events
////                    if ((data & DavisChip.EVENT_TYPE_MASK) == DavisChip.EXTERNAL_INPUT_EVENT_ADDR) {
//                        e.setSpecial(true);
//
//                        e.address = data;
//                        e.timestamp = (timestamps[i]);
//                    } else {
                    if ((data & DavisChip.EXTERNAL_INPUT_EVENT_ADDR) != 0) { // tobi changed to detect just bit set to transmit rising falling and pulse events
                        e.setSpecial(true); // if special bit for DVS address (bit 10) is set, then mark this as spscial event (e.g. signal event for denoising labeling)
                        // In June 2023 tobi add capability of v2e to label noise events as "special events"
                    }
                    e.address = data;
                    e.timestamp = (timestamps[i]);
                    e.polarity = (data & DavisChip.POLMASK) == DavisChip.POLMASK ? ApsDvsEvent.Polarity.On : ApsDvsEvent.Polarity.Off;
                    e.type = (byte) ((data & DavisChip.POLMASK) == DavisChip.POLMASK ? 1 : 0);
                    e.x = (short) (sx1 - ((data & DavisChip.XMASK) >>> DavisChip.XSHIFT));
                    e.y = (short) ((data & DavisChip.YMASK) >>> DavisChip.YSHIFT);
                    // autoshot triggering
                    autoshotEventsSinceLastShot++; // number DVS events captured here
//                    }
                } else if ((data & DavisChip.ADDRESS_TYPE_MASK) == DavisChip.ADDRESS_TYPE_APS) {
                    // APS event
                    // We first calculate the positions, so we can put events such as StartOfFrame at their
                    // right place, before the actual APS event denoting (0, 0) for example.
                    final int timestamp = timestamps[i];

                    final short x = (short) (((data & DavisChip.XMASK) >>> DavisChip.XSHIFT));
                    final short y = (short) ((data & DavisChip.YMASK) >>> DavisChip.YSHIFT);

                    final boolean pixFirst = firstFrameAddress(x, y); // First event of frame (addresses get flipped)
                    final boolean pixLast = lastFrameAddress(x, y); // Last event of frame (addresses get flipped)

                    ApsDvsEvent.ReadoutType readoutType = ApsDvsEvent.ReadoutType.Null;
                    final int readout_type = (data & DavisChip.ADC_READCYCLE_MASK) >> DavisChip.ADC_NUMBER_OF_TRAILING_ZEROS;

                    switch (readout_type) {
                        case 0: // ApsDvsEvent.ReadOutType.ResetRead.code
                            readoutType = ApsDvsEvent.ReadoutType.ResetRead;
                            break;

                        case 1: // ApsDvsEvent.ReadOutType.SignalRead.code
                            readoutType = ApsDvsEvent.ReadoutType.SignalRead;
                            break;

                        case 3:
                            Chip.log.warning("Event with readout cycle null was sent out!");
                            break;

                        default:
                            if ((warningCount < WARNING_COUNT_MAX) || ((warningCount % DavisEventExtractor.WARNING_COUNT_DIVIDER) == 0)) {
                                Chip.log.warning(
                                        "Event with unknown readout cycle " + readout_type + " was read. You might be reading a file that had the deprecated type 2 C readout mode enabled. See "+JaerConstants.HELP_USER_GUIDE_URL_FLASHY);
                            }
                            warningCount++;
                            break;
                    }
                    /* From inivation docs  https://docs.inivation.com/software/software-advanced-usage/file-formats/aedat-2.0.html
                    Frames, in this format, are laid out as a sequence of events, one for each pixel. 
                    The timestamp for each pixel is also stored and corresponds to the start of the readout of the column where the pixel resides. 
                    To get start and end of frame and exposure timestamps, 
                    one has to look at the timestamp of the pixel readouts closest to those moments:
                        Start of Frame: first reset read pixel.
                        Start of Exposure: last reset read pixel for GlobalShutter mode, first reset read pixel for RollingShutter mode.
                        End of Exposure: first signal read pixel.
                        End of Frame: last signal read pixel.
                     */

                    if (pixFirst && (readoutType == ApsDvsEvent.ReadoutType.ResetRead)) {
                        createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.SOF, timestamp);

                        if (rollingShutter) {
                            // rolling shutter start of exposure (SOE)
                            createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.SOE, timestamp);
                            frameExposureStartTimestampUs = timestamp;
                        }
                    }

                    if (pixLast && (readoutType == ApsDvsEvent.ReadoutType.ResetRead) && !rollingShutter) {
                        // global shutter start of exposure (SOE)
                        createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.SOE, timestamp);
                        frameIntervalUs = timestamp - frameExposureStartTimestampUs;
                        frameExposureEndTimestampUs = timestamp;
                        exposureDurationUs = (int) (davisConfig.getExposureDelayMs() * 1000);
                    }

                    final ApsDvsEvent e = nextApsDvsEvent(outItr);
                    e.setReadoutType(readoutType);
                    e.setImuSample(null);
                    e.setAdcSample(data & DavisChip.ADC_DATA_MASK);
                    e.address = data;
                    e.timestamp = timestamp;
                    e.type = (byte) (2);
                    e.x = x;
                    e.y = y;

                    // end of exposure, same for both
                    if (pixFirst && (readoutType == ApsDvsEvent.ReadoutType.SignalRead)) {
                        createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.EOE, timestamp);
                        frameExposureStartTimestampUs = timestamp;

                    }

                    if (pixLast && (readoutType == ApsDvsEvent.ReadoutType.SignalRead)) {
                        createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.EOF, timestamp);

                        frameExposureEndTimestampUs = timestamp;
                        if (rollingShutter) {
                            exposureDurationUs = timestamp - frameExposureStartTimestampUs;
                        } else {
                            exposureDurationUs = (int) (davisConfig.getExposureDelayMs() * 1000);
                        }
                        increaseFrameCount(1);
                    }
                }
            } // loop over raw packet

            if ((getAutoshotThresholdEvents() > 0) && (autoshotEventsSinceLastShot > getAutoshotThresholdEvents())) {
                takeSnapshot();
                autoshotEventsSinceLastShot = 0;
            }

            return out;
        } // extractPacket

        /**
         * jAER 3.0 hard break: demux raw AE into typed {@link PacketBundle}
         * (DVS → {@link PolarityEvent}, APS → {@link FramePacket}, IMU →
         * {@link ImuPacket}). Does not emit mixed {@link ApsDvsEventPacket}.
         * Legacy {@link #extractPacket} remains for tools that still need it.
         * Opt out with {@code -Djaer.legacyExtractBundle=true}.
         */
        @Override
        synchronized public PacketBundle extractBundle(final AEPacketRaw in) {
            if (Boolean.getBoolean("jaer.legacyExtractBundle")) {
                if (reusedBundle == null) {
                    reusedBundle = new PacketBundle();
                } else {
                    reusedBundle.clear();
                }
                EventPacket cooked = extractPacket(in);
                if (cooked != null) {
                    cooked.setRawPacket(in);
                    reusedBundle.addAllowEmpty(cooked);
                }
                reusedBundle.setRawPacket(in);
                return reusedBundle.copyPacketList();
            }
            return extractBundleTyped(in);
        }

        /**
         * Typed demux implementation (default {@link #extractBundle} path).
         */
        synchronized public PacketBundle extractBundleTyped(final AEPacketRaw in) {
            if (reusedBundle == null) {
                reusedBundle = new PacketBundle();
            } else {
                reusedBundle.clear();
            }
            if (!(getChip() instanceof DavisChip) || in == null) {
                reusedBundle.setRawPacket(in);
                return reusedBundle.copyPacketList();
            }
            if (bundlePolarityOut == null) {
                bundlePolarityOut = new EventPacket<>(PolarityEvent.class);
            }
            if (bundleImuOut == null) {
                bundleImuOut = new ImuPacket();
            }
            if (frameAssembler == null) {
                frameAssembler = new DavisFrameAssembler(DavisBaseCamera.this);
            }
            bundlePolarityOut.clear();
            bundleImuOut.clear();

            final int n = in.getNumEvents();
            final int sx1 = getChip().getSizeX() - 1;
            final boolean rollingShutter = !getDavisConfig().isGlobalShutter();
            final int[] datas = in.getAddresses();
            final int[] timestamps = in.getTimestamps();
            OutputEventIterator<PolarityEvent> polItr = bundlePolarityOut.outputIterator();

            enum ActiveKind { NONE, POLARITY, IMU }
            ActiveKind active = ActiveKind.NONE;

            for (int i = 0; i < n; i++) {
                if (abortExtract) {
                    break;
                }
                final int data = datas[i];

                if (incompleteIMUSampleException != null && !IMUSample.isImuAddress(data)) {
                    incompleteIMUSampleException = null;
                }
                if (IMUSample.shouldDecodeImu(data, incompleteIMUSampleException)) {
                    try {
                            final IMUSample.IncompleteIMUSampleException prevIncomplete = incompleteIMUSampleException;
                            final IMUSample possibleSample = IMUSample.constructFromAEPacketRaw(in, i, prevIncomplete);
                            i += IMUSample.advanceAfterCompleteSample(prevIncomplete);
                            incompleteIMUSampleException = null;
                            imuSample = possibleSample;
                            // Do not flush or reset polarity here: outputIterator() resets size to 0,
                            // and flushing per-IMU left only the first DVS chunk for render/stats.
                            active = ActiveKind.IMU;
                            bundleImuOut.appendCopy(possibleSample);
                            continue;
                        } catch (final IMUSample.IncompleteIMUSampleException ex) {
                            incompleteIMUSampleException = ex;
                            if ((missedImuSampleCounter++ % DavisEventExtractor.IMU_WARNING_INTERVAL) == 0) {
                                Chip.log.warning(String.format("%s (obtained %d partial samples so far)", ex.toString(), missedImuSampleCounter));
                            }
                            break;
                        } catch (final IMUSample.BadIMUDataException ex2) {
                            if ((badImuDataCounter++ % DavisEventExtractor.IMU_WARNING_INTERVAL) == 0) {
                                Chip.log.warning(String.format("%s (%d bad samples so far)", ex2.toString(), badImuDataCounter));
                            }
                            incompleteIMUSampleException = null;
                            continue;
                        }
                } else if ((data & DavisChip.ADDRESS_TYPE_MASK) == DavisChip.ADDRESS_TYPE_DVS) {
                    active = ActiveKind.POLARITY;
                    final PolarityEvent e = polItr.nextOutput();
                    e.reset();
                    e.address = data;
                    e.timestamp = timestamps[i];
                    if ((data & DavisChip.EXTERNAL_INPUT_EVENT_ADDR) != 0) {
                        e.setSpecial(true);
                    }
                    e.polarity = (data & DavisChip.POLMASK) == DavisChip.POLMASK ? PolarityEvent.Polarity.On : PolarityEvent.Polarity.Off;
                    e.type = (byte) ((data & DavisChip.POLMASK) == DavisChip.POLMASK ? 1 : 0);
                    e.x = (short) (sx1 - ((data & DavisChip.XMASK) >>> DavisChip.XSHIFT));
                    e.y = (short) ((data & DavisChip.YMASK) >>> DavisChip.YSHIFT);
                    autoshotEventsSinceLastShot++;
                } else if ((data & DavisChip.ADDRESS_TYPE_MASK) == DavisChip.ADDRESS_TYPE_APS) {
                    // Do NOT flush polarity on APS (interleaved with DVS). Keep one polarity buffer
                    // for the whole extractBundle; frames are added as they complete.
                    if (active == ActiveKind.POLARITY || active == ActiveKind.IMU) {
                        active = ActiveKind.NONE;
                    }

                    final int timestamp = timestamps[i];
                    final short x = (short) (((data & DavisChip.XMASK) >>> DavisChip.XSHIFT));
                    final short y = (short) (((data & DavisChip.YMASK) >>> DavisChip.YSHIFT));
                    final boolean pixFirst = firstFrameAddress(x, y);
                    final boolean pixLast = lastFrameAddress(x, y);
                    ApsDvsEvent.ReadoutType readoutType = ApsDvsEvent.ReadoutType.Null;
                    final int readout_type = (data & DavisChip.ADC_READCYCLE_MASK) >> DavisChip.ADC_NUMBER_OF_TRAILING_ZEROS;
                    switch (readout_type) {
                        case 0:
                            readoutType = ApsDvsEvent.ReadoutType.ResetRead;
                            break;
                        case 1:
                            readoutType = ApsDvsEvent.ReadoutType.SignalRead;
                            break;
                        default:
                            break;
                    }
                    if (readoutType == ApsDvsEvent.ReadoutType.Null) {
                        continue;
                    }

                    // Keep chip exposure bookkeeping in sync with legacy extractPacket
                    if (pixFirst && (readoutType == ApsDvsEvent.ReadoutType.ResetRead)) {
                        if (rollingShutter) {
                            frameExposureStartTimestampUs = timestamp;
                        }
                    }
                    if (pixLast && (readoutType == ApsDvsEvent.ReadoutType.ResetRead) && !rollingShutter) {
                        frameIntervalUs = timestamp - frameExposureStartTimestampUs;
                        frameExposureEndTimestampUs = timestamp;
                        exposureDurationUs = (int) (davisConfig.getExposureDelayMs() * 1000);
                    }
                    if (pixFirst && (readoutType == ApsDvsEvent.ReadoutType.SignalRead)) {
                        frameExposureStartTimestampUs = timestamp;
                    }
                    if (pixLast && (readoutType == ApsDvsEvent.ReadoutType.SignalRead)) {
                        frameExposureEndTimestampUs = timestamp;
                        if (rollingShutter) {
                            exposureDurationUs = timestamp - frameExposureStartTimestampUs;
                        } else {
                            exposureDurationUs = (int) (davisConfig.getExposureDelayMs() * 1000);
                        }
                    }

                    final FramePacket frame = frameAssembler.process(data & DavisChip.ADC_DATA_MASK, timestamp, x, y,
                            readoutType, pixFirst, pixLast, rollingShutter);
                    if (frame != null) {
                        reusedBundle.add(frame);
                        noteUsbAssembledFrame(frame);
                    }
                }
            }

            // Flush remaining typed packets once at end (single polarity packet for the whole slice)
            if (bundleImuOut != null && !bundleImuOut.isEmpty()) {
                flushImu(reusedBundle, bundleImuOut);
            }
            if (bundlePolarityOut != null && !bundlePolarityOut.isEmpty()) {
                flushPolarity(reusedBundle, bundlePolarityOut);
            }

            if ((getAutoshotThresholdEvents() > 0) && (autoshotEventsSinceLastShot > getAutoshotThresholdEvents())) {
                takeSnapshot();
                autoshotEventsSinceLastShot = 0;
            }

            reusedBundle.setRawPacket(in);
            return reusedBundle.copyPacketList();
        }

        /**
         * Moves polarity events into the bundle without allocating a full copy
         * EventPacket when possible (ownership transfer of the working buffer).
         */
        private void flushPolarity(PacketBundle bundle, EventPacket<PolarityEvent> src) {
            if (src == null || src.isEmpty()) {
                return;
            }
            // Ownership transfer: add the working packet, then replace it so further
            // extractBundle calls do not mutate the packet already in the bundle.
            bundle.add(src);
            bundlePolarityOut = new EventPacket<>(PolarityEvent.class);
        }

        private void flushImu(PacketBundle bundle, ImuPacket src) {
            if (src == null || src.isEmpty()) {
                return;
            }
            ImuPacket copy = new ImuPacket(Math.max(ImuPacket.DEFAULT_CAPACITY, src.getSize()));
            for (int i = 0; i < src.getSize(); i++) {
                copy.appendCopy(src.get(i));
            }
            bundle.add(copy);
            src.clear();
        }

        protected ApsDvsEvent nextApsDvsEvent(final OutputEventIterator outItr) {
            final ApsDvsEvent e = (ApsDvsEvent) outItr.nextOutput();
            e.reset();
            return e;
        }

        /**
         * creates a special ApsDvsEvent in output packet just for flagging APS
         * frame markers such as start of frame, reset, end of frame.
         *
         * @param outItr
         * @param flag
         * @param timestamp
         * @return
         */
        protected ApsDvsEvent createApsFlagEvent(final OutputEventIterator outItr, final ApsDvsEvent.ReadoutType flag,
                final int timestamp) {
            final ApsDvsEvent a = nextApsDvsEvent(outItr);
            a.timestamp = timestamp;
            a.setReadoutType(flag);
            return a;
        }

        @Override
        public AEPacketRaw reconstructRawPacket(final EventPacket packet) {
            if (raw == null) {
                raw = new AEPacketRaw();
            }
            if (!(packet instanceof ApsDvsEventPacket)) {
                return super.reconstructRawPacket(packet);
            }

            final ApsDvsEventPacket apsDVSpacket = (ApsDvsEventPacket) packet;
            raw.ensureCapacity(packet.getSize()); // TODO must handle extra capacity needed for inserting multiple raw
            // events for each IMU sample below
            raw.setNumEvents(0);
            final Iterator evItr = apsDVSpacket.fullIterator();
            int k = 0;
            final EventRaw tmpRawEvent = new EventRaw();
//            boolean detectedZeroTimestamp=false;
            while (evItr.hasNext()) {
                final ApsDvsEvent e = (ApsDvsEvent) evItr.next();
                // not writing out these EOF events (which were synthesized on extraction) results in reconstructed
                // packets with giant time gaps, reason unknown
                if (e.isFilteredOut() || e.isEndOfFrame() || e.isStartOfFrame() || e.isStartOfExposure() || e.isEndOfExposure()) {
                    continue; // these flag events were synthesized from data in first place
                }

                if (e.isImuSample()) {
                    final IMUSample imuSample = e.getImuSample();
                    k += imuSample.writeToPacket(raw, k);
                } else {
                    tmpRawEvent.timestamp = e.timestamp;
//                    if(e.timestamp==0 && !detectedZeroTimestamp){
//                        log.warning("zero timestamp detected for event "+e);
//                        detectedZeroTimestamp=true;
//                    }
                    tmpRawEvent.address = reconstructRawAddressFromEvent(e);
                    raw.addEvent(tmpRawEvent);
                    k++;
                }
            }

            raw.setNumEvents(k);
            return raw;
        }

        /**
         * To handle filtered ApsDvsEvents, this method rewrites the fields of
         * the raw address encoding x and y addresses to reflect the event's x
         * and y fields.
         *
         * @param e the ApsDvsEvent
         * @return the raw address
         */
        @Override
        public int reconstructRawAddressFromEvent(final TypedEvent te) {
            // see https://docs.inivation.com/software/software-advanced-usage/file-formats/aedat-2.0.html
            if (!(te instanceof ApsDvsEvent)) {
                throw new RuntimeException("event is not an ApsDvsEvent, cannot reconstruct from it");
            }
            ApsDvsEvent e = (ApsDvsEvent) te;
            int address = te.address;

            if (e.isDVSEvent()) {
                // Do inversion for DVS events.
                final int sx1 = getChip().getSizeX() - 1;
                address = (address & ~DavisChip.XMASK) | ((sx1 - e.x) << DavisChip.XSHIFT);
                address = (address & ~DavisChip.YMASK) | (e.y << DavisChip.YSHIFT);
                address = (address & ~DavisChip.POLMASK) | (e.type << DavisChip.POLSHIFT);
            } else if (e.isApsData()) {
                // see DavisEventExtractor for APS frame exposure event handling (there are no special events to mark these; they are inferred from readout of pixels which sucks)
                /* switch ((data & DavisChip.ADC_READCYCLE_MASK) >> DavisChip.ADC_NUMBER_OF_TRAILING_ZEROS) {
                        case 0:
                            readoutType = ApsDvsEvent.ReadoutType.ResetRead;
                            break;

                        case 1:
                            readoutType = ApsDvsEvent.ReadoutType.SignalRead;
                            break;
                 */
                address = (address & ~DavisChip.XMASK) | (e.x << DavisChip.XSHIFT);
                address = (address & ~DavisChip.YMASK) | (e.y << DavisChip.YSHIFT);
                address = (address & ~DavisChip.ADC_DATA_MASK) | (e.getAdcSample() & DavisChip.ADC_DATA_MASK);
                address = (address & ~DavisChip.ADDRESS_TYPE_MASK) | DavisChip.ADDRESS_TYPE_APS;
                switch (e.getReadoutType()) {
                    case ResetRead:
                        address = (address & ~DavisChip.ADC_READCYCLE_MASK) | (ApsDvsEvent.ReadoutType.ResetRead.code << DavisChip.ADC_READCYCLE_SHIFT);
                        break;
                    case SignalRead:
                        address = (address & ~DavisChip.ADC_READCYCLE_MASK) | (ApsDvsEvent.ReadoutType.SignalRead.code << DavisChip.ADC_READCYCLE_SHIFT);
                        break;
                    default:
                        address = (address & ~DavisChip.ADC_READCYCLE_MASK) | (ApsDvsEvent.ReadoutType.Null.code << DavisChip.ADC_READCYCLE_SHIFT);
                }
            } else {
                address = (address & ~DavisChip.XMASK) | (e.x << DavisChip.XSHIFT);
            }

            return address;
        }

        public final void increaseFrameCount(final int i) {
            frameCount += i;
        }

    } // extractor

    public class DavisColorEventExtractor extends DavisBaseCamera.DavisEventExtractor {

        private static final long serialVersionUID = -4739546277540104560L;

        // Special pixel arrangement, where DVS is only found once every four pixels.
        private final boolean isDVSQuarterOfAPS;

        // Wether the DVS pixels also have a color filter or not.
        private final boolean isDVSColorFilter;

        // Color filter pattern arrangement.
        // First lower left, then lower right, then upper right, then upper left.
        private final ColorFilter[] colorFilterSequence;

        // Whether the APS readout follows normal procedure (reset then signal read), or
        // the special readout: signal then reset, as in CDAVIS.
        private final boolean isDavisNotCDavisReadout;

        /**
         * CDAVIS and DAVIS with RGB CFA event extractor
         *
         * @param chip
         * @param isDVSQuarterOfAPS true for CDAVIS, false for DAVIS
         * @param isDVSColorFilter true if chip has CFA
         * @param colorFilterSequence sequence of color filter colors
         * @param isDavisNotCDavisReadout true for DAVIS, false for CDAVIS
         */
        public DavisColorEventExtractor(final DavisBaseCamera chip, final boolean isDVSQuarterOfAPS, final boolean isDVSColorFilter,
                final ColorFilter[] colorFilterSequence, final boolean isDavisNotCDavisReadout) {
            super(chip);

            this.isDVSQuarterOfAPS = isDVSQuarterOfAPS;
            this.isDVSColorFilter = isDVSColorFilter;
            this.colorFilterSequence = colorFilterSequence;
            this.isDavisNotCDavisReadout = isDavisNotCDavisReadout;
        }

        /**
         * Color APS demux into FramePacket is not yet implemented. Keep legacy
         * mixed extractPacket wrapped in a PacketBundle until color assembler lands.
         */
        @Override
        synchronized public PacketBundle extractBundle(final AEPacketRaw in) {
            PacketBundle bundle = new PacketBundle();
            EventPacket cooked = extractPacket(in);
            if (cooked != null) {
                cooked.setRawPacket(in);
                bundle.addAllowEmpty(cooked);
                bundle.setRawPacket(in);
            }
            return bundle;
        }

        /**
         * extracts the meaning of the raw events.
         *
         * @param in the raw events, can be null
         * @return out the processed events. these are partially processed
         * in-place. empty packet is returned if null is supplied as in.
         */
        @Override
        synchronized public EventPacket extractPacket(final AEPacketRaw in) {
            if (!(getChip() instanceof DavisChip)) {
                return null;
            }
            if (out == null) {
                out = new ApsDvsEventPacket(getChip().getEventClass());
            } else {
                out.clear();
            }
            out.setRawPacket(in);
            if (in == null) {
                return out;
            }
            final int n = in.getNumEvents(); // addresses.length;
            final int sx1 = ((isDVSQuarterOfAPS) ? (getChip().getSizeX() / 2) : (getChip().getSizeX())) - 1;
            final boolean rollingShutter = !getDavisConfig().isGlobalShutter();

            final int[] datas = in.getAddresses();
            final int[] timestamps = in.getTimestamps();
            final OutputEventIterator outItr = out.outputIterator();
            // NOTE we must make sure we write ApsDvsEvents when we want them, not reuse the IMUSamples

            // at this point the raw data from the USB IN packet has already been digested to extract timestamps,
            // including timestamp wrap events and timestamp resets.
            // The datas array holds the data, which consists of a mixture of AEs and ADC values.
            // Here we extract the datas and leave the timestamps alone.
            // TODO entire rendering / processing approach is not very efficient now
            for (int i = 0; i < n; i++) { // TODO implement skipBy/subsampling, but without missing the frame start/end
                // events and still delivering frames
                final int data = datas[i];

                if (incompleteIMUSampleException != null && !IMUSample.isImuAddress(data)) {
                    incompleteIMUSampleException = null;
                }
                if (IMUSample.shouldDecodeImu(data, incompleteIMUSampleException)) {
                        try {
                            final IMUSample.IncompleteIMUSampleException prevIncomplete = incompleteIMUSampleException;
                            final IMUSample possibleSample = IMUSample.constructFromAEPacketRaw(in, i, prevIncomplete);
                            i += IMUSample.advanceAfterCompleteSample(prevIncomplete);
                            incompleteIMUSampleException = null;
                            imuSample = possibleSample; // asking for sample from AEChip now gives this value
                            final ApsDvsEvent imuEvent = new ApsDvsEvent(); // this davis event holds the IMUSample
                            imuEvent.setTimestamp(imuSample.getTimestampUs());
                            imuEvent.setImuSample(imuSample);
                            outItr.writeToNextOutput(imuEvent); // also write the event out to the next output event
                            // System.out.println("lastImu dt="+(imuSample.timestamp-lastImuTs));
                            // lastImuTs=imuSample.timestamp;
                            continue;
                        } catch (final IMUSample.IncompleteIMUSampleException ex) {
                            incompleteIMUSampleException = ex;
                            if ((missedImuSampleCounter++ % DavisEventExtractor.IMU_WARNING_INTERVAL) == 0) {
                                Chip.log.warning(
                                        String.format("%s (obtained %d partial samples so far)", ex.toString(), missedImuSampleCounter));
                            }
                            break; // break out of loop because this packet only contained part of an IMUSample and
                            // formed the end of the packet anyhow. Next time we come back here we will complete
                            // the IMUSample
                        } catch (final IMUSample.BadIMUDataException ex2) {
                            if ((badImuDataCounter++ % DavisEventExtractor.IMU_WARNING_INTERVAL) == 0) {
                                Chip.log.warning(String.format("%s (%d bad samples so far)", ex2.toString(), badImuDataCounter));
                            }
                            incompleteIMUSampleException = null;
                            continue; // continue because there may be other data
                        }
                } else if ((data & DavisChip.ADDRESS_TYPE_MASK) == DavisChip.ADDRESS_TYPE_DVS) {
                    // DVS event
                    final ApsDvsEvent e = nextApsDvsEvent(outItr);

                    if ((data & DavisChip.EVENT_TYPE_MASK) == DavisChip.EXTERNAL_INPUT_EVENT_ADDR) {
                        e.setReadoutType(ReadoutType.DVS);
                        e.setSpecial(true);

                        e.address = data;
                        e.timestamp = (timestamps[i]);
                    } else {
                        e.setReadoutType(ReadoutType.DVS);

                        e.address = data;
                        e.timestamp = (timestamps[i]);
                        e.polarity = (data & DavisChip.POLMASK) == DavisChip.POLMASK ? ApsDvsEvent.Polarity.On : ApsDvsEvent.Polarity.Off;
                        e.type = (byte) ((data & DavisChip.POLMASK) == DavisChip.POLMASK ? 1 : 0);
                        e.x = (short) (sx1 - ((data & DavisChip.XMASK) >>> DavisChip.XSHIFT));
                        e.y = (short) ((data & DavisChip.YMASK) >>> DavisChip.YSHIFT);

                        if (isDVSQuarterOfAPS) {
                            e.x *= 2;
                            e.y *= 2;
                        }

                        // DVS COLOR SUPPORT.
                        if (isDVSColorFilter) {
                            if ((e.y % 2) == 0) {
                                if ((e.x % 2) == 0) {
                                    // Lower left.
                                    e.setColorFilter(colorFilterSequence[0]);
                                } else {
                                    // Lower right.
                                    e.setColorFilter(colorFilterSequence[1]);
                                }
                            } else if ((e.x % 2) == 0) {
                                // Upper left.
                                e.setColorFilter(colorFilterSequence[3]);
                            } else {
                                // Upper right.
                                e.setColorFilter(colorFilterSequence[2]);
                            }
                        }

                        // autoshot triggering
                        autoshotEventsSinceLastShot++; // number DVS events captured here
                    }
                } else if ((data & DavisChip.ADDRESS_TYPE_MASK) == DavisChip.ADDRESS_TYPE_APS) {
                    // APS event
                    // We first calculate the positions, so we can put events such as StartOfFrame at their
                    // right place, before the actual APS event denoting (0, 0) for example.
                    final int timestamp = timestamps[i];

                    final short x = (short) (((data & DavisChip.XMASK) >>> DavisChip.XSHIFT));
                    final short y = (short) ((data & DavisChip.YMASK) >>> DavisChip.YSHIFT);

                    ApsDvsEvent.ColorFilter colorFilter = ApsDvsEvent.ColorFilter.W;

                    if ((y % 2) == 0) {
                        if ((x % 2) == 0) {
                            // Lower left.
                            colorFilter = colorFilterSequence[0];
                        } else {
                            // Lower right.
                            colorFilter = colorFilterSequence[1];
                        }
                    } else if ((x % 2) == 0) {
                        // Upper left.
                        colorFilter = colorFilterSequence[3];
                    } else {
                        // Upper right.
                        colorFilter = colorFilterSequence[2];
                    }

                    final boolean pixFirst = firstFrameAddress(x, y); // First event of frame (addresses get flipped)
                    final boolean pixLast = lastFrameAddress(x, y); // Last event of frame (addresses get flipped)

                    ApsDvsEvent.ReadoutType readoutType = ApsDvsEvent.ReadoutType.Null;

                    switch ((data & DavisChip.ADC_READCYCLE_MASK) >>> DavisChip.ADC_NUMBER_OF_TRAILING_ZEROS) {
                        case 0:
                            readoutType = ApsDvsEvent.ReadoutType.ResetRead;
                            break;

                        case 1:
                            readoutType = ApsDvsEvent.ReadoutType.SignalRead;
                            break;

                        case 3:
                            Chip.log.warning("Event with readout cycle null was sent out!");
                            break;

                        default:
                            if ((warningCount < 10) || ((warningCount % DavisEventExtractor.WARNING_COUNT_DIVIDER) == 0)) {
                                Chip.log.warning("Event with unknown readout cycle was sent out!.");
                            }
                            warningCount++;
                            break;
                    }

                    if (isDavisNotCDavisReadout) { //DAVIS
                        if (pixFirst && (readoutType == ApsDvsEvent.ReadoutType.ResetRead)) {
                            createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.SOF, timestamp);

                            if (true) { /// either rolling or global shutter
                                // rolling shutter start of exposure (SOE)
                                createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.SOE, timestamp);
                                frameIntervalUs = timestamp - frameExposureStartTimestampUs;
                                frameExposureStartTimestampUs = timestamp;
                            }
                        }

                        if (pixLast && (readoutType == ApsDvsEvent.ReadoutType.ResetRead)/* && !rollingShutter*/) {
                            // global shutter start of exposure (SOE)
                            createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.EOE, timestamp);
                            frameIntervalUs = timestamp - frameExposureStartTimestampUs;
                            frameExposureStartTimestampUs = timestamp;
                        }
                    } else { // CDAVIS
                        // for CDAVIS in global shutter mode, we cannot read out events that measure the actual
                        // transfer gate timing, therefore here we set the exposureDurationUs to the register value
                        // Start of Frame (SOF)
                        // TODO: figure out exposure/interval for both GS and RS.
                        if (pixFirst) {
                            if (rollingShutter && (readoutType == ApsDvsEvent.ReadoutType.ResetRead)) { // RS
                                createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.SOF, timestamp);
                                createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.SOE, timestamp);

                                frameIntervalUs = timestamp - frameReadoutStartTimestampUs; // time from last frame
                                frameReadoutStartTimestampUs = timestamp; // TODO: incorrect, not exposure start!
                            }

                            if (!rollingShutter && (readoutType == ApsDvsEvent.ReadoutType.SignalRead)) { // GS
                                createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.SOF, timestamp);

                                frameIntervalUs = timestamp - frameReadoutStartTimestampUs;
                                frameReadoutStartTimestampUs = timestamp; // TODO: incorrect, not exposure start!
                            }
                        }

//                        if (pixLast && (readoutType == ApsDvsEvent.ReadoutType.ResetRead) /*&& !rollingShutter*/) {
//                            // global shutter start of exposure (SOE)
//                            createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.EOE, timestamp);
//                            frameExposureEndTimestampUs = timestamp;
//                            frameIntervalUs = frameExposureEndTimestampUs - frameExposureStartTimestampUs;
//                        }
                    }

                    final ApsDvsEvent e = nextApsDvsEvent(outItr);
                    e.setReadoutType(readoutType);
                    e.setAdcSample(data & DavisChip.ADC_DATA_MASK);
                    e.address = data;
                    e.timestamp = timestamp;
                    e.type = (byte) (2);
                    e.x = x;
                    e.y = y;

                    // APS COLOR SUPPORT.
                    e.setColorFilter(colorFilter);

                    if (isDavisNotCDavisReadout) {
                        // end of exposure, same for both
                        if (pixFirst && (readoutType == ApsDvsEvent.ReadoutType.SignalRead)) {
                            createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.EOE, timestamp);
                            frameExposureEndTimestampUs = timestamp;
                            exposureDurationUs = timestamp - frameExposureStartTimestampUs;
                        }

                        if (pixLast && (readoutType == ApsDvsEvent.ReadoutType.SignalRead)) {
                            createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.EOF, timestamp);
                            frameExposureEndTimestampUs = timestamp;
                            exposureDurationUs = timestamp - frameExposureStartTimestampUs;

                            increaseFrameCount(1);
                        }
                    } else { // special readout (CDAVIS)
                        // End of Frame (EOF)
                        // TODO: figure out exposure/interval for both GS and RS.
                        if (pixLast) {
                            frameReadoutEndTimestampUs = timestamp;
                            if (rollingShutter && (readoutType == ApsDvsEvent.ReadoutType.SignalRead)) {
                                // if we use ResetRead+SignalRead+C readout, OR, if we use ResetRead-SignalRead readout and
                                // we
                                // are at last APS pixel, then write EOF event
                                // insert a new "end of frame" event not present in original data
                                createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.EOF, timestamp);

                                exposureDurationUs = (int) (davisConfig.getExposureDelayMs() * 1000);
                                increaseFrameCount(1);
                            }

                            if (!rollingShutter && (readoutType == ApsDvsEvent.ReadoutType.ResetRead)) {
                                // if we use ResetRead+SignalRead+C readout, OR, if we use ResetRead-SignalRead readout and
                                // we
                                // are at last APS pixel, then write EOF event
                                // insert a new "end of frame" event not present in original data
                                createApsFlagEvent(outItr, ApsDvsEvent.ReadoutType.EOF, timestamp);

                                exposureDurationUs = (int) (davisConfig.getExposureDelayMs() * 1000);
                                increaseFrameCount(1);
                            }
                        }
                    }
                }
            }

            if ((getAutoshotThresholdEvents() > 0) && (autoshotEventsSinceLastShot > getAutoshotThresholdEvents())) {
                takeSnapshot();
                autoshotEventsSinceLastShot = 0;
            }

            return out;
        } // extractPacket

        /**
         * To handle filtered ApsDvsEvents, this method rewrites the fields of
         * the raw address encoding x and y addresses to reflect the event's x
         * and y fields.
         *
         * @param e the ApsDvsEvent
         * @return the raw address
         */
        @Override
        public int reconstructRawAddressFromEvent(final TypedEvent e) {
            int address = e.address;

            if (((ApsDvsEvent) e).isDVSEvent()) {
                // Do inversion for DVS events.
                if (isDVSQuarterOfAPS) {
                    final int sx1 = (getChip().getSizeX() / 2) - 1;
                    address = (address & ~DavisChip.XMASK) | ((sx1 - (e.x / 2)) << DavisChip.XSHIFT);
                    address = (address & ~DavisChip.YMASK) | ((e.y / 2) << DavisChip.YSHIFT);
                } else {
                    final int sx1 = getChip().getSizeX() - 1;
                    address = (address & ~DavisChip.XMASK) | ((sx1 - e.x) << DavisChip.XSHIFT);
                    address = (address & ~DavisChip.YMASK) | (e.y << DavisChip.YSHIFT);
                }
            } else {
                address = (address & ~DavisChip.XMASK) | (e.x << DavisChip.XSHIFT);
                address = (address & ~DavisChip.YMASK) | (e.y << DavisChip.YSHIFT);
            }

            return address;
        }
    } // extractor

    /**
     * Displays data from DAVIS camera
     *
     * @author Tobi
     */
    public class DavisDisplayMethod extends ChipRendererDisplayMethodRGBA {

        private static final int FONTSIZE = 24;
        private static final int FRAME_COUNTER_BAR_LENGTH_FRAMES = 10;
        private boolean checkedCameraPresent = false; // flag to check if camera present at least once

//        private TextRenderer exposureRenderer = null; // memory hog
        public DavisDisplayMethod(final DavisBaseCamera chip) {
            super(chip.getCanvas());
        }

        @Override
        public void onGlContextUnreliable() {
            super.onGlContextUnreliable();
            exposureTextRenderer = null;
            imuTextRenderer = null;
        }

        private TextRenderer exposureTextRenderer = null;

        @Override
        public void display(final GLAutoDrawable drawable) {
            getCanvas().setBorderSpacePixels(getPrefs().getInt("borderSpacePixels", 10));
            displayFrameLayers(drawable);
            displayDavisOverlays(drawable);
        }

        /**
         * APS frame, DVS events, and annotation layers. Override for GPU compositing.
         */
        protected void displayFrameLayers(final GLAutoDrawable drawable) {
            super.display(drawable);
        }

        protected void displayDavisOverlays(final GLAutoDrawable drawable) {
            if (exposureTextRenderer == null) {
                exposureTextRenderer = new TextRenderer(new Font("SansSerif", Font.PLAIN, DavisDisplayMethod.FONTSIZE), true, true);
                exposureTextRenderer.setUseVertexArrays(false);
            }

            if (!checkedCameraPresent && (getHardwareInterface() != null) && (getHardwareInterface() instanceof CypressFX3)) {
                final CypressFX3 fx3HwIntf = (CypressFX3) getHardwareInterface();

                if (fx3HwIntf.isTimestampMaster() == false) {
                    exposureTextRenderer.setColor(Color.WHITE);
                    exposureTextRenderer.begin3DRendering();
                    exposureTextRenderer.draw3D("Slave camera", 0, -(DavisDisplayMethod.FONTSIZE / 2), 0, 0.4f);
                    exposureTextRenderer.end3DRendering();
                }
            }
            checkedCameraPresent = true;

            if ((getDavisConfig().getVideoControl() != null) && getDavisConfig().getVideoControl().isDisplayFrames()) {
                final GL2 gl = drawable.getGL().getGL2();
                exposureRender(gl, exposureTextRenderer);
            }

            if (isShowImageHistogram() && getDavisConfig().isDisplayFrames() && (renderer instanceof DavisRenderer)) {
                final int size = 100;
                final AbstractHistogram hist = ((DavisRenderer) renderer).getAdcSampleValueHistogram();
                final GL2 gl = drawable.getGL().getGL2();
                gl.glPushAttrib(GL.GL_COLOR_BUFFER_BIT);
                gl.glColor3f(0, 0, 1);
                gl.glLineWidth(1f);
                hist.draw(drawable, exposureTextRenderer, (sizeX / 2) - (size / 2), (sizeY / 2) + (size / 2), size, size);
                gl.glPopAttrib();
            }

            if ((getDavisConfig() != null) && getDavisConfig().isDisplayImu() && (chip instanceof DavisBaseCamera)) {
                final IMUSample imuSampleRender = ((DavisBaseCamera) chip).getImuSample();
                if (imuSampleRender != null) {
                    imuRender(drawable, imuSampleRender);
                }
            }
        }

        GLUquadric accelCircle = null;
        private TextRenderer imuTextRenderer = null;

        private void imuRender(final GLAutoDrawable drawable, final IMUSample imuSampleRender) {
            // System.out.println("on rendering: "+imuSample.toString());
            final GL2 gl = drawable.getGL().getGL2();
            if (imuTextRenderer == null) {
                imuTextRenderer = new TextRenderer(new Font("SansSerif", Font.PLAIN, 36)); // recreate, memory hog if instance variable
                imuTextRenderer.setUseVertexArrays(false);
            }
            gl.glPushMatrix();

            gl.glTranslatef(chip.getSizeX() / 2, chip.getSizeY() / 2, 0);
            gl.glLineWidth(3);

            final float vectorScale = 1f;
            final float textScale = TextRendererScale.draw3dScale(imuTextRenderer,
                    "XXX.XXf,%XXX.XXf dps", getChipCanvas().getScale(),
                    getSizeX(), .3f);
            final float trans = .9f;
            float x, y;

            // acceleration x,y
            x = ((vectorScale * imuSampleRender.getAccelX() * getSizeY()) / 2) / IMUSample.getFullScaleAccelG();
            y = ((vectorScale * imuSampleRender.getAccelY() * getSizeY()) / 2) / IMUSample.getFullScaleAccelG();
            gl.glColor3f(0, 1, 0);
            gl.glBegin(GL.GL_LINES);
            gl.glVertex2f(0, 0);
            gl.glVertex2f(x, y);
            gl.glEnd();

            imuTextRenderer.begin3DRendering();
            imuTextRenderer.setColor(0, .5f, 0, trans);
            imuTextRenderer.draw3D(String.format("%.2f,%.2f g", imuSampleRender.getAccelX(), imuSampleRender.getAccelY()), x, y, 0,
                    textScale); // x,y,z,
            // scale
            // factor
            imuTextRenderer.end3DRendering();

            // acceleration z, drawn as circle
            if (glu == null) {
                glu = new GLU();
            }
            if (accelCircle == null) {
                accelCircle = glu.gluNewQuadric();
            }
            final float az = ((vectorScale * imuSampleRender.getAccelZ() * getSizeY())) / IMUSample.getFullScaleAccelG();
            final float rim = .5f;
            glu.gluQuadricDrawStyle(accelCircle, GLU.GLU_FILL);
            glu.gluDisk(accelCircle, az - rim, az + rim, 16, 1);

            imuTextRenderer.begin3DRendering();
            imuTextRenderer.setColor(0, .5f, 0, trans);
            final String saz = String.format("%.2f g", imuSampleRender.getAccelZ());
            final Rectangle2D rect = imuTextRenderer.getBounds(saz);
            imuTextRenderer.draw3D(saz, az, -(float) rect.getHeight() * textScale * 0.5f, 0, textScale);
            imuTextRenderer.end3DRendering();

            // gyro pan/tilt
            gl.glColor3f(1f, 0, 1);
            gl.glBegin(GL.GL_LINES);
            gl.glVertex2f(0, 0);
            final float gyroVectorScale = 5;
            x = ((gyroVectorScale * vectorScale * imuSampleRender.getGyroYawY() * getMinSize()) / 2) / IMUSample.getFullScaleGyroDegPerSec();
            y = ((gyroVectorScale * vectorScale * imuSampleRender.getGyroTiltX() * getMinSize()) / 2) / IMUSample.getFullScaleGyroDegPerSec();
            gl.glVertex2f(x, y);
            gl.glEnd();

            imuTextRenderer.begin3DRendering();
            imuTextRenderer.setColor(1f, 0, 1, trans);
            imuTextRenderer.draw3D(String.format("%.2f,%.2f dps", imuSampleRender.getGyroYawY(), imuSampleRender.getGyroTiltX()), x, y + 5,
                    0, textScale); // x,y,z, scale factor
            imuTextRenderer.end3DRendering();

            // gyro roll
            x = ((gyroVectorScale * vectorScale * imuSampleRender.getGyroRollZ() * getMinSize()) / 2) / IMUSample.getFullScaleGyroDegPerSec();
            y = chip.getSizeY() * .25f;
            gl.glBegin(GL.GL_LINES);
            gl.glVertex2f(0, y);
            gl.glVertex2f(x, y);
            gl.glEnd();

            imuTextRenderer.begin3DRendering();
            imuTextRenderer.draw3D(String.format("%.2f dps", imuSampleRender.getGyroRollZ()), x, y, 0, textScale);
            imuTextRenderer.end3DRendering();

            // color annotation to show what is being rendered
            imuTextRenderer.begin3DRendering();
            imuTextRenderer.setColor(1f, 1f, 1f, trans);
//            final String ratestr = String.format("IMU: timestamp=%+9.3fs last dtMs=%6.1fms  avg dtMs=%6.1fms deg C=%5.1fC",
//                    1e-6f * imuSampleRender.getTimestampUs(), imuSampleRender.getDeltaTimeUs() * .001f,
//                    IMUSample.getAverageSampleIntervalUs() / 1000, imuSampleRender.getTemperature());
            final String ratestr = String.format("IMU: last dt=%6.1fms temperature=%5.1fC",
                    imuSampleRender.getDeltaTimeUs() * .001f,
                    imuSampleRender.getTemperature());
            final Rectangle2D raterect = imuTextRenderer.getBounds(ratestr);
            imuTextRenderer.draw3D(ratestr, -(float) raterect.getWidth() * textScale * 0.5f * 1f, -20, 0, textScale * 1f); // x,y,z,
            // scale
            // factor
            imuTextRenderer.end3DRendering();

            gl.glPopMatrix();
        }

        private void exposureRender(final GL2 gl, final TextRenderer textRenderer) {
            gl.glPushMatrix();

            textRenderer.setColor(Color.WHITE);
            textRenderer.begin3DRendering();
            if (frameIntervalUs > 0) {
                setFrameRateHz((float) 1000000 / frameIntervalUs);
            }
            setMeasuredExposureMs((float) exposureDurationUs / 1000);
            final String s = String.format("Frame: %d; Exposure %.2f ms; Frame rate: %.2f Hz", getFrameCount(), getMeasuredExposureMs(),
                    getFrameRateHz());
            final float scale = TextRendererScale.draw3dScale(textRenderer, s, getChipCanvas().getScale(), getSizeX(), 1f);
            // determine width of string in pixels and scale accordingly
            textRenderer.draw3D(s, 0, getSizeY() + ((DavisDisplayMethod.FONTSIZE / 2) * scale), 0, scale);
            textRenderer.end3DRendering();

            final int nframes = getFrameCount() % DavisDisplayMethod.FRAME_COUNTER_BAR_LENGTH_FRAMES;
            final int rectw = getSizeX() / DavisDisplayMethod.FRAME_COUNTER_BAR_LENGTH_FRAMES;
            gl.glColor4f(1, 1, 1, .5f);
            for (int i = 0; i < nframes; i++) {
                gl.glRectf(nframes * rectw, getSizeY() + 1, ((nframes + 1) * rectw) - 3,
                        (getSizeY() + (DavisDisplayMethod.FONTSIZE / 2)) - 1);
            }
            gl.glPopMatrix();
        }
    }

    /**
     * A convenience method that returns the Biasgen object cast to DavisConfig.
     * This object contains all configuration of the camera. This method was
     * added for use in all configuration classes of subclasses fo
     * DavisBaseCamera.
     *
     * @return the configuration object
     * @author tobi
     */
    public DavisConfig getDavisConfig() {
        return (DavisConfig) getBiasgen();
    }

    /**
     * Triggers shot of one APS frame
     */
    @Override
    public void takeSnapshot() {
        // Use a multi-command to send enable and then disable in quickest possible
        // succession to the APS state machine.
        getDavisConfig().setCaptureFramesEnabled(false);

        if ((getHardwareInterface() != null) && (getHardwareInterface() instanceof CypressFX3)) {
            final CypressFX3 fx3HwIntf = (CypressFX3) getHardwareInterface();
            final SPIConfigSequence configSequence = fx3HwIntf.new SPIConfigSequence();

            try {
                configSequence.addConfig(CypressFX3.FPGA_APS, (short) 4, 1);
                configSequence.addConfig(CypressFX3.FPGA_APS, (short) 4, 0);

                configSequence.sendConfigSequence();
            } catch (final HardwareInterfaceException e) {
                // Ignore.
            }
        }
    }

    /**
     * Subclasses should set the apsFirstPixelReadOut and apsLastPixelReadOut
     *
     * @param x the x location of APS readout
     * @param y the y location of APS readout
     * @see #apsFirstPixelReadOut
     */
    public boolean firstFrameAddress(final short x, final short y) {
        return (x == getApsFirstPixelReadOut().x) && (y == getApsFirstPixelReadOut().y);
    }

    /**
     * Subclasses should set the apsFirstPixelReadOut and apsLastPixelReadOut
     *
     * @param x the x location of APS readout
     * @param y the y location of APS readout
     * @see #apsLastPixelReadOut
     */
    public boolean lastFrameAddress(final short x, final short y) {
        return (x == getApsLastPixelReadOut().x) && (y == getApsLastPixelReadOut().y);
    }

    /**
     * @return the apsFirstPixelReadOut
     */
    public Point getApsFirstPixelReadOut() {
        return apsFirstPixelReadOut;
    }

    /**
     * @param apsFirstPixelReadOut the apsFirstPixelReadOut to set
     */
    public void setApsFirstPixelReadOut(final Point apsFirstPixelReadOut) {
        this.apsFirstPixelReadOut = apsFirstPixelReadOut;
    }

    /**
     * @return the apsLastPixelReadOut
     */
    public Point getApsLastPixelReadOut() {
        return apsLastPixelReadOut;
    }

    /**
     * @param apsLastPixelReadOut the apsLastPixelReadOut to set
     */
    public void setApsLastPixelReadOut(final Point apsLastPixelReadOut) {
        this.apsLastPixelReadOut = apsLastPixelReadOut;
    }

    @Override
    public String processRemoteControlCommand(final RemoteControlCommand command, final String input) {
        Chip.log.log(Level.INFO, "processing RemoteControlCommand {0} with input={1}", new Object[]{command, input});

        if (command == null) {
            return null;
        }

        final String[] tokens = input.split(" ");
        if (tokens.length < 2) {
            return input + ": unknown command - did you forget the argument?";
        }
        if ((tokens[1] == null) || (tokens[1].length() == 0)) {
            return input + ": argument too short - need a number";
        }
        float v = 0;
        try {
            v = Float.parseFloat(tokens[1]);
        } catch (final NumberFormatException e) {
            return input + ": bad argument? Caught " + e.toString();
        }
        boolean boolVal = (int) v == 1;
        final String c = command.getCmdName();
        if (c.equals(CMD_EXPOSURE)) {
            getDavisConfig().setExposureDelayMs(v);
        } else if (c.equals(CMD_GET_IMU_TEMPERATURE_C)) {
            return String.format("%.6f", getImuSample().getTemperature());
        } else if (c.equals(CMD_SET_APS_ENABLED)) {
            getDavisConfig().setCaptureFramesEnabled(boolVal);
            getDavisConfig().setDisplayFrames(boolVal);
        } else if (c.equals(CMD_SET_DVS_ENABLED)) {
            getDavisConfig().setCaptureEvents(boolVal);
            getDavisConfig().setDisplayEvents(boolVal);
        } else if (c.equals(CMD_SET_IMU_ENABLED)) {
            getDavisConfig().setImuEnabled(boolVal);
            getDavisConfig().setDisplayImu(boolVal);
        }
        return "successfully processed command " + input;
    }

    /**
     * @return the autoExposureController
     */
    @Override
    public AutoExposureController getAutoExposureController() {
        return davisConfig.getAutoExposureController();
    }

    @Override
    public boolean isAutoExposureEnabled() {
        return getAutoExposureController().isAutoExposureEnabled();
    }

    @Override
    public void controlExposure() {
        getAutoExposureController().controlExposure();
    }

    @Override
    public void setAutoExposureEnabled(final boolean yes) {
        getAutoExposureController().setAutoExposureEnabled(yes);
    }

    /**
     * Used to append custom Menu items and keyboard accelerators for DAVIS
     * cameras
     */
    abstract public class DavisMenuAction extends AbstractAction {

        protected final String path = "/eu/seebetter/ini/chips/davis/icons/"; // C:\Users\tobi\Documents\~jaer2\jAER\trunk\build\classes\net\sf\jaer\graphics\icons

        public DavisMenuAction() {
            super();
        }

        public DavisMenuAction(String name, String tooltip, String icon) {
            putValue(Action.NAME, name);
            URL url = getClass().getResource(path + icon + ".gif");
            if (url != null) {
                putValue(Action.SMALL_ICON, new javax.swing.ImageIcon(url));
            }
            putValue("hideActionText", "true");
            putValue(Action.SHORT_DESCRIPTION, tooltip);
        }
    }

    /**
     * Adds frame capture/display toggle
     */
    final public class CaptureShowFramesAction extends DavisMenuAction {

        public CaptureShowFramesAction() {
            super("Capture&Show Frames", "Toggle DAVIS frame capture and display", "ToggleFrames");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_F, java.awt.event.InputEvent.SHIFT_DOWN_MASK));
            putValue(Action.SELECTED_KEY, getDavisConfig().isDisplayFrames());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            boolean old = getDavisConfig().isDisplayFrames();
            getDavisConfig().setCaptureFramesEnabled(!old);
            getDavisConfig().setDisplayFrames(!old);
            ((DavisRenderer) getRenderer()).setDisplayFrames(!old);
            log.info("capturing and displaying frames: capture="
                    + getDavisConfig().isCaptureFramesEnabled()
                    + " display=" + getDavisConfig().isDisplayFrames());
            davisDisplayMethod.showActionText("frames=" + getDavisConfig().isDisplayFrames());
            putValue(Action.SELECTED_KEY, getDavisConfig().isDisplayFrames());
        }
    }

    /**
     * Adds event capture/display option
     */
    final public class CaptureShowEventsAction extends DavisMenuAction {

        public CaptureShowEventsAction() {
            super("Capture&Show Events", "Toggle DAVIS event capture and display", "ToggleEvents");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_E, java.awt.event.InputEvent.SHIFT_DOWN_MASK));
            putValue(Action.SELECTED_KEY, getDavisConfig().isDisplayEvents());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            boolean old = getDavisConfig().isDisplayEvents();
            getDavisConfig().setCaptureEvents(!old);
            getDavisConfig().setDisplayEvents(!old);
            log.info("capturing and displaying events: capture="
                    + getDavisConfig().isCaptureEventsEnabled()
                    + " display=" + getDavisConfig().isDisplayEvents());
            davisDisplayMethod.showActionText("events=" + getDavisConfig().isDisplayEvents());
            putValue(Action.SELECTED_KEY, getDavisConfig().isDisplayEvents());
        }
    }

    /**
     * Adds event capture/display option
     */
    final public class ShowAPSHistogramAction extends DavisMenuAction {

        public ShowAPSHistogramAction() {
            super("Show APS Histogram Display", "Toggles whether the histogram of APS levels is display", "ToggleHistogram");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_H, java.awt.event.InputEvent.SHIFT_DOWN_MASK));
            putValue(Action.SELECTED_KEY, isShowImageHistogram());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            setShowImageHistogram(!isShowImageHistogram());
            log.info("autoContrast = " + isShowImageHistogram());
            putValue(Action.SELECTED_KEY, isShowImageHistogram());
        }
    }

    /**
     * Adds event capture/display option
     */
    final public class AutoContrastAction extends DavisMenuAction {

        public AutoContrastAction() {
            super("APS AutoContrast",
                    "<html>Toggles whether automatic display contrast control is enabled<p>See <i>Auto contrast</i>  and <i>Constrat</i> controls in the <i>User-Friendly Controls</i> tab in HW Configuration panel for full control."
                    + "<p>Note that this control is only for displayed image rendering.",
                    "ToggleAutoContrast");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_C, java.awt.event.InputEvent.SHIFT_DOWN_MASK));
            DavisVideoContrastController controller = ((DavisRenderer) getRenderer()).getContrastController();
            putValue(Action.SELECTED_KEY, controller.isUseAutoContrast());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            DavisVideoContrastController controller = ((DavisRenderer) getRenderer()).getContrastController();
            controller.setUseAutoContrast(!controller.isUseAutoContrast());
            log.info("autoContrast = " + controller.isUseAutoContrast());
            davisDisplayMethod.showActionText("autoContrast = " + controller.isUseAutoContrast());
            putValue(Action.SELECTED_KEY, controller.isUseAutoContrast());
        }
    }

    /**
     * Adds event capture/display option
     */
    final public class GlobalShutterAction extends DavisMenuAction {

        public GlobalShutterAction() {
            super("Global shutter mode",
                    "<html>Toggles global vs. rolling shutter mode. See <i>User Friendly Controls</i> or <i>APS Config</i> tab in HW configuration panel for full control",
                    "Global Shutter");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_G, java.awt.event.InputEvent.SHIFT_DOWN_MASK));
            putValue(Action.SELECTED_KEY, getDavisConfig().isGlobalShutter());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            getDavisConfig().setGlobalShutter(!getDavisConfig().isGlobalShutter());
            log.info("globalShutter = " + getDavisConfig().isGlobalShutter());
            davisDisplayMethod.showActionText("globalShutter = " + getDavisConfig().isGlobalShutter());
            putValue(Action.SELECTED_KEY, getDavisConfig().isGlobalShutter());
        }
    }

    /**
     * Adds event capture/display option
     */
    final public class AutoExposureAction extends DavisMenuAction {

        public AutoExposureAction() {
            super("APS Autoexposure",
                    "<html>Toggles whether autoexposure control is enabled<p>See <i>APS AutoExposure Control</i> tab in HW configuration panel for full control",
                    "ToggleAutoExposure");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_A, java.awt.event.InputEvent.SHIFT_DOWN_MASK));
            putValue(Action.SELECTED_KEY, isAutoExposureEnabled());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            setAutoExposureEnabled(!isAutoExposureEnabled());
            log.info("autoExposure = " + isAutoExposureEnabled());
            davisDisplayMethod.showActionText("autoExposure = " + isAutoExposureEnabled());
            putValue(Action.SELECTED_KEY, isAutoExposureEnabled());
        }
    }

    final float exposureChangeFactor = (float) Math.sqrt(2);

    /**
     * Adds event capture/display option
     */
    final public class DecreaseExposureAction extends DavisMenuAction {

        public DecreaseExposureAction() {
            super("Decrease APS exposure",
                    "<html>Decreases APS exposure<p>See <i>User-Friendly Controls</i> tab in HW configuration panel for more control",
                    "DecreaseExposure");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, java.awt.event.InputEvent.SHIFT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            try {
                getDavisConfig().setExposureDelayMs(getDavisConfig().getExposureDelayMs() / exposureChangeFactor);
            } catch (IllegalArgumentException ex) {
            }
            final String s = "set exposure delay = " + getDavisConfig().getExposureDelayMs() + " ms";
            log.info(s);
            davisDisplayMethod.showActionText(s);
        }
    }

    final public class IncreaseAPSExposure extends DavisMenuAction {

        public IncreaseAPSExposure() {
            super("Increase APS exposure",
                    "<html>Increases APS exposure<p>See <i>User-Friendly Controls</i> tab in HW configuration panel for more control",
                    "IncreaseExposure");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_UP, java.awt.event.InputEvent.SHIFT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            try {
                int expUsNow = (int) (1000 * getDavisConfig().getExposureDelayMs());
                int expUsNew = (int) (expUsNow * exposureChangeFactor);
                if (expUsNew == expUsNow) {
                    expUsNew++; // solve problem of being stuck as 1us
                }
                getDavisConfig().setExposureDelayMs(0.001f * expUsNew);
            } catch (IllegalArgumentException ex) {
            }
            final String s = "set exposure delay = " + getDavisConfig().getExposureDelayMs() + " ms";
            log.info(s);
            davisDisplayMethod.showActionText(s);
        }
    }

    final public class IncreaseImageContrast extends DavisMenuAction {

        public IncreaseImageContrast() {
            super("Increase Image Contrast",
                    "<html>Increases APS image constrast",
                    "IncreaseImageContrast");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_UP, java.awt.event.InputEvent.SHIFT_DOWN_MASK + java.awt.event.InputEvent.CTRL_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            try {
                getDavisConfig().setUseAutoContrast(false);
                float constrastNow = (getDavisConfig().getContrast());
                float contrastNew = (exposureChangeFactor * constrastNow);
                getDavisConfig().setContrast(contrastNew);
            } catch (IllegalArgumentException ex) {
            }
            EngineeringFormat engFmt = new EngineeringFormat();

            final String s = "Increased constrast to " + engFmt.format(getDavisConfig().getContrast());
            log.info(s);
            davisDisplayMethod.showActionText(s);
        }
    }

    final public class DecreaseImageContrast extends DavisMenuAction {

        public DecreaseImageContrast() {
            super("Decrease Image Contrast",
                    "<html>Decreases APS image constrast",
                    "DecreaseImageContrast");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_DOWN, java.awt.event.InputEvent.SHIFT_DOWN_MASK + java.awt.event.InputEvent.CTRL_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            try {
                getDavisConfig().setUseAutoContrast(false);
                float constrastNow = (getDavisConfig().getContrast());
                float contrastNew = (constrastNow / exposureChangeFactor);
                getDavisConfig().setContrast(contrastNew);
            } catch (IllegalArgumentException ex) {
            }
            EngineeringFormat engFmt = new EngineeringFormat();

            final String s = "Decreased constrast to " + engFmt.format(getDavisConfig().getContrast());
            log.info(s);
            davisDisplayMethod.showActionText(s);
        }
    }

    /**
     * Adds event capture/display option
     */
    final public class DecreaseFrameRateAction extends DavisMenuAction {

        public DecreaseFrameRateAction() {
            super("Decrease APS frame rate",
                    "<html>Decreases APS rate by increasing frame interval<p>See <i>User-Friendly Controls</i> tab in HW configuration panel for more control",
                    "DecreaseFrameRate");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, java.awt.event.InputEvent.SHIFT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            try {
                float fRate = (1000.0f / getDavisConfig().getFrameIntervalMs());
                fRate /= exposureChangeFactor;
                if (fRate < 0.125f) {
                    fRate = 0.125f;
                }
                getDavisConfig().setFrameIntervalMs(1000.0f / fRate);
            } catch (IllegalArgumentException ex) {
            }
            final String s = "set frame interval = " + getDavisConfig().getFrameIntervalMs() + " ms";
            log.info(s);
            davisDisplayMethod.showActionText(s);
        }
    }

    /**
     * Adds event capture/display option
     */
    final public class IncreaseFrameRateAction extends DavisMenuAction {

        public IncreaseFrameRateAction() {
            super("Increase APS frame rate",
                    "<html>Increases APS rate by decreasing frame interval<p>See <i>User-Friendly Controls</i> tab in HW configuration panel for more control",
                    "IncreaseFrameRate");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_RIGHT, java.awt.event.InputEvent.SHIFT_DOWN_MASK));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            try {
                float fRate = (1000.0f / getDavisConfig().getFrameIntervalMs());
                fRate *= exposureChangeFactor;
                if (fRate > 200.0f) {
                    fRate = 200.0f;
                }
                getDavisConfig().setFrameIntervalMs(1000.0f / fRate);
            } catch (IllegalArgumentException ex) {
            }
            final String s = "set frame interval = " + getDavisConfig().getFrameIntervalMs() + " ms";
            log.info(s);
            davisDisplayMethod.showActionText(s);
        }
    }

    final public class ToggleIMU extends DavisMenuAction {

        public ToggleIMU() {
            super("Capture&Show IMU",
                    "<html>Toggles IMU (inertial measurement unit) capture and display<p>See <i>IMU Config</i> tab in HW configuration panel for more control",
                    "ToggleIMU");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_I, java.awt.event.InputEvent.SHIFT_DOWN_MASK));
            putValue(Action.SELECTED_KEY, getDavisConfig().isImuEnabled());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            boolean old = getDavisConfig().isImuEnabled();
            getDavisConfig().setImuEnabled(!old);
            getDavisConfig().setDisplayImu(!old);
            davisDisplayMethod.showActionText("IMU enabled = " + getDavisConfig().isImuEnabled());
            putValue(Action.SELECTED_KEY, getDavisConfig().isImuEnabled());
        }
    }

    /**
     * CDAVIS GPU display: CFA demosaic, AWB, color correction, and DVS event overlay in one shader.
     */
    public class CDavisGpuDisplayMethod extends DavisDisplayMethod {

        private static final int TEX_MOSAIC = 1;
        private static final int TEX_EVENTS = 2;
        private static final int TEX_ANNOTATE = 3;

        private boolean shadersInstalled = false;
        private int shaderProgram;
        private int vbo;
        private int idMosaic;
        private int idEvents;
        private int idChipSize;
        private int idTextureSize;
        private int idCfa;
        private int idDisplayFrames;
        private int idDisplayEvents;
        private int idAwbEnabled;
        private int idCcEnabled;
        private int idMonochrome;
        private int idAwbGR;
        private int idAwbGB;
        private int idCcMatrix;
        private int idCcOffset;
        private boolean mosaicTextureAllocated;
        private boolean eventsTextureAllocated;

        public CDavisGpuDisplayMethod(final DavisBaseCamera chip) {
            super(chip);
        }

        @Override
        protected void displayFrameLayers(final GLAutoDrawable drawable) {
            final Chip2DRenderer r = getRenderer();
            if (!(r instanceof DavisColorRenderer)) {
                super.displayFrameLayers(drawable);
                return;
            }
            final DavisColorRenderer colorRenderer = (DavisColorRenderer) r;
            if (!colorRenderer.isGpuDemosaicEnabled() || getDavisConfig().isSeparateAPSByColor()) {
                super.displayFrameLayers(drawable);
                return;
            }
            try {
                displayGpuComposite(drawable, colorRenderer);
            } catch (IOException | GLException ex) {
                log.warning("GPU display failed, falling back to CPU path: " + ex);
                super.displayFrameLayers(drawable);
            }
            displayStatusChangeText(drawable);
        }

        private void displayGpuComposite(final GLAutoDrawable drawable, final DavisColorRenderer colorRenderer)
                throws IOException {
            final int width = colorRenderer.getWidth();
            final int height = colorRenderer.getHeight();
            if ((width == 0) || (height == 0)) {
                return;
            }

            final GL2 gl = drawable.getGL().getGL2();
            final float gray = colorRenderer.getGrayValue();
            gl.glClearColor(gray, gray, gray, 1f);
            gl.glClear(GL.GL_COLOR_BUFFER_BIT);
            getChipCanvas().checkGLError(gl, glu, "cdavis gpu before composite");

            gl.glDisable(GL.GL_DEPTH_TEST);
            installShaders(gl);

            synchronized (colorRenderer) {
                uploadTextures(gl, colorRenderer, width, height);
            }
            setUniforms(gl, colorRenderer);

            gl.glPushMatrix();
            final ChipRendererDisplayMethodRGBA.ImageTransform transform = getImageTransform();
            if (transform != null) {
                final int sx = chip.getSizeX() / 2;
                final int sy = chip.getSizeY() / 2;
                gl.glTranslatef(sx, sy, 0);
                gl.glRotatef((float) ((transform.rotationRad * 180) / Math.PI), 0, 0, 1);
                gl.glTranslatef(transform.translationPixels.x - sx, transform.translationPixels.y - sy, 0);
            }
            updateQuadBuffer(gl, colorRenderer.textureWidth, colorRenderer.textureHeight);

            gl.glUseProgram(shaderProgram);
            gl.glBindBuffer(GL.GL_ARRAY_BUFFER, vbo);
            gl.glEnableVertexAttribArray(0);
            gl.glEnableVertexAttribArray(1);
            gl.glVertexAttribPointer(0, 2, GL.GL_FLOAT, false, 4 * 4, 0);
            gl.glVertexAttribPointer(1, 2, GL.GL_FLOAT, false, 4 * 4, 2 * 4);

            gl.glActiveTexture(GL.GL_TEXTURE0);
            gl.glBindTexture(GL.GL_TEXTURE_2D, TEX_MOSAIC);
            gl.glUniform1i(idMosaic, 0);
            gl.glActiveTexture(GL.GL_TEXTURE1);
            gl.glBindTexture(GL.GL_TEXTURE_2D, TEX_EVENTS);
            gl.glUniform1i(idEvents, 1);

            gl.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4);

            gl.glDisableVertexAttribArray(0);
            gl.glDisableVertexAttribArray(1);
            gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
            gl.glUseProgram(0);
            gl.glActiveTexture(GL.GL_TEXTURE0);
            gl.glBindTexture(GL.GL_TEXTURE_2D, 0);
            gl.glPopMatrix();

            displayAnnotationLayer(drawable, colorRenderer, width, height);
            displayChipOutline(gl);
            getChipCanvas().checkGLError(gl, glu, "cdavis gpu after composite");
        }

        private void uploadTextures(final GL2 gl, final DavisColorRenderer colorRenderer, final int width, final int height) {
            final int chipSx = chip.getSizeX();
            final int chipSy = chip.getSizeY();
            // Use endFrame snapshot, not live pixBuffer (rolling shutter updates pixBuffer mid-frame).
            final FloatBuffer frameSnapshot = colorRenderer.getGpuDisplayPixmap();
            final FloatBuffer dvsEventsMap = colorRenderer.getGpuDisplayDvsEventsMap();

            gl.glActiveTexture(GL.GL_TEXTURE0);
            gl.glBindTexture(GL.GL_TEXTURE_2D, TEX_MOSAIC);
            gl.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 1);
            gl.glPixelStorei(GL2.GL_UNPACK_ROW_LENGTH, width);
            setTextureParams(gl);
            if (!mosaicTextureAllocated) {
                gl.glTexImage2D(GL.GL_TEXTURE_2D, 0, GL.GL_RGBA, width, height, 0, GL.GL_RGBA, GL.GL_FLOAT, frameSnapshot);
                mosaicTextureAllocated = true;
            } else {
                gl.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, chipSx, chipSy, GL.GL_RGBA, GL.GL_FLOAT, frameSnapshot);
            }

            gl.glActiveTexture(GL.GL_TEXTURE1);
            gl.glBindTexture(GL.GL_TEXTURE_2D, TEX_EVENTS);
            gl.glPixelStorei(GL2.GL_UNPACK_ROW_LENGTH, width);
            setTextureParams(gl);
            if (dvsEventsMap != null) {
                if (!eventsTextureAllocated) {
                    gl.glTexImage2D(GL.GL_TEXTURE_2D, 0, GL.GL_RGBA, width, height, 0, GL.GL_RGBA, GL.GL_FLOAT, dvsEventsMap);
                    eventsTextureAllocated = true;
                } else {
                    gl.glTexSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, width, height, GL.GL_RGBA, GL.GL_FLOAT, dvsEventsMap);
                }
            }
            gl.glPixelStorei(GL2.GL_UNPACK_ROW_LENGTH, 0);
        }

        private static void setTextureParams(final GL2 gl) {
            gl.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, GL2.GL_CLAMP_TO_EDGE);
            gl.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, GL2.GL_CLAMP_TO_EDGE);
            gl.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, GL.GL_NEAREST);
            gl.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_NEAREST);
        }

        private void setUniforms(final GL2 gl, final DavisColorRenderer colorRenderer) {
            gl.glUseProgram(shaderProgram);
            final ColorFilter[] cfa = colorRenderer.getColorFilterSequence();
            gl.glUniform2f(idChipSize, chip.getSizeX(), chip.getSizeY());
            gl.glUniform2f(idTextureSize, colorRenderer.textureWidth, colorRenderer.textureHeight);
            gl.glUniform4f(idCfa, cfa[0].ordinal(), cfa[1].ordinal(), cfa[2].ordinal(), cfa[3].ordinal());
            gl.glUniform1i(idDisplayFrames, colorRenderer.isDisplayFrames() ? 1 : 0);
            gl.glUniform1i(idDisplayEvents, colorRenderer.isDisplayEvents() ? 1 : 0);
            gl.glUniform1i(idAwbEnabled, colorRenderer.isAutoWhiteBalance() && !colorRenderer.isMonochrome() ? 1 : 0);
            gl.glUniform1i(idCcEnabled, colorRenderer.isColorCorrection() ? 1 : 0);
            gl.glUniform1i(idMonochrome, colorRenderer.isMonochrome() ? 1 : 0);
            gl.glUniform1f(idAwbGR, colorRenderer.getAwbGreenOverRed());
            gl.glUniform1f(idAwbGB, colorRenderer.getAwbGreenOverBlue());

            final float[][] cc = colorRenderer.getColorCorrectionMatrix();
            final float[] mat = new float[]{
                cc[0][0], cc[1][0], cc[2][0],
                cc[0][1], cc[1][1], cc[2][1],
                cc[0][2], cc[1][2], cc[2][2]
            };
            final float[] off = new float[]{cc[0][3], cc[1][3], cc[2][3]};
            gl.glUniformMatrix3fv(idCcMatrix, 1, false, mat, 0);
            gl.glUniform3fv(idCcOffset, 1, off, 0);
        }

        private void updateQuadBuffer(final GL2 gl, final int textureWidth, final int textureHeight) {
            final float xRatio = (float) chip.getSizeX() / (float) textureWidth;
            final float yRatio = (float) chip.getSizeY() / (float) textureHeight;
            final float cx = chip.getSizeX();
            final float cy = chip.getSizeY();
            final float[] quad = {
                0f, 0f, 0f, 0f,
                cx, 0f, xRatio, 0f,
                0f, cy, 0f, yRatio,
                cx, cy, xRatio, yRatio
            };
            gl.glBindBuffer(GL.GL_ARRAY_BUFFER, vbo);
            gl.glBufferData(GL.GL_ARRAY_BUFFER, (long) quad.length * 4, FloatBuffer.wrap(quad), GL.GL_DYNAMIC_DRAW);
            gl.glBindBuffer(GL.GL_ARRAY_BUFFER, 0);
        }

        private void displayAnnotationLayer(final GLAutoDrawable drawable, final DavisColorRenderer colorRenderer,
                final int width, final int height) {
            final FloatBuffer annotateMap = colorRenderer.getGpuDisplayAnnotateMap();
            if (annotateMap == null || !colorRenderer.isDisplayAnnotation()) {
                return;
            }
            final GL2 gl = drawable.getGL().getGL2();
            final int nearestFilter = GL.GL_NEAREST;
            gl.glEnable(GL.GL_BLEND);
            gl.glBlendFuncSeparate(GL.GL_SRC_COLOR, GL.GL_ONE_MINUS_SRC_COLOR, GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA);
            gl.glEnable(GL2.GL_ALPHA_TEST);
            gl.glAlphaFunc(GL2.GL_GREATER, 0);
            gl.glBindTexture(GL.GL_TEXTURE_2D, TEX_ANNOTATE);
            gl.glPixelStorei(GL.GL_UNPACK_ALIGNMENT, 1);
            gl.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, GL2.GL_CLAMP);
            gl.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, GL2.GL_CLAMP);
            gl.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, nearestFilter);
            gl.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, nearestFilter);
            gl.glTexImage2D(GL.GL_TEXTURE_2D, 0, GL.GL_RGBA, width, height, 0, GL.GL_RGBA, GL.GL_FLOAT, annotateMap);
            gl.glEnable(GL.GL_TEXTURE_2D);
            drawPolygon(gl, width, height);
            gl.glDisable(GL.GL_TEXTURE_2D);
            gl.glDisable(GL2.GL_ALPHA_TEST);
            gl.glDisable(GL.GL_BLEND);
        }

        private void displayChipOutline(final GL2 gl) {
            gl.glColor3f(0, 0, 1f);
            gl.glLineWidth(1f);
            gl.glBegin(GL.GL_LINE_LOOP);
            final float o = 0f;
            final float w = chip.getSizeX();
            final float h = chip.getSizeY();
            gl.glVertex2f(-o, -o);
            gl.glVertex2f(w + o, -o);
            gl.glVertex2f(w + o, h + o);
            gl.glVertex2f(-o, h + o);
            gl.glEnd();
        }

        private void installShaders(final GL2 gl) throws IOException {
            if (shadersInstalled) {
                return;
            }
            final IntBuffer b = IntBuffer.allocate(4);
            shaderProgram = gl.glCreateProgram();
            final int vertexShader = gl.glCreateShader(GL2ES2.GL_VERTEX_SHADER);
            final int fragmentShader = gl.glCreateShader(GL2ES2.GL_FRAGMENT_SHADER);

            final String vsrc = readShaderResource("cdavis_composite.vert");
            gl.glShaderSource(vertexShader, 1, new String[]{vsrc}, (int[]) null, 0);
            gl.glCompileShader(vertexShader);
            b.clear();
            gl.glGetShaderiv(vertexShader, GL2ES2.GL_COMPILE_STATUS, b);
            if (b.get(0) != GL.GL_TRUE) {
                log.warning("CDAVIS vertex shader: " + shaderInfoLog(gl, vertexShader, 1024));
                throw new GLException("CDAVIS vertex shader compile failed");
            }

            final String fsrc = readShaderResource("cdavis_composite.frag");
            gl.glShaderSource(fragmentShader, 1, new String[]{fsrc}, (int[]) null, 0);
            gl.glCompileShader(fragmentShader);
            b.clear();
            gl.glGetShaderiv(fragmentShader, GL2ES2.GL_COMPILE_STATUS, b);
            if (b.get(0) != GL.GL_TRUE) {
                log.warning("CDAVIS fragment shader: " + shaderInfoLog(gl, fragmentShader, 1024));
                throw new GLException("CDAVIS fragment shader compile failed");
            }

            gl.glAttachShader(shaderProgram, vertexShader);
            gl.glAttachShader(shaderProgram, fragmentShader);
            gl.glBindAttribLocation(shaderProgram, 0, "aPos");
            gl.glBindAttribLocation(shaderProgram, 1, "aTexCoord");
            gl.glLinkProgram(shaderProgram);
            b.clear();
            gl.glGetProgramiv(shaderProgram, GL2ES2.GL_LINK_STATUS, b);
            if (b.get(0) != GL.GL_TRUE) {
                log.warning("CDAVIS shader program: " + programInfoLog(gl, shaderProgram, 1024));
                throw new GLException("CDAVIS shader link failed");
            }

            idMosaic = gl.glGetUniformLocation(shaderProgram, "uMosaic");
            idEvents = gl.glGetUniformLocation(shaderProgram, "uEvents");
            idChipSize = gl.glGetUniformLocation(shaderProgram, "uChipSize");
            idTextureSize = gl.glGetUniformLocation(shaderProgram, "uTextureSize");
            idCfa = gl.glGetUniformLocation(shaderProgram, "uCfa");
            idDisplayFrames = gl.glGetUniformLocation(shaderProgram, "uDisplayFrames");
            idDisplayEvents = gl.glGetUniformLocation(shaderProgram, "uDisplayEvents");
            idAwbEnabled = gl.glGetUniformLocation(shaderProgram, "uAwbEnabled");
            idCcEnabled = gl.glGetUniformLocation(shaderProgram, "uCcEnabled");
            idMonochrome = gl.glGetUniformLocation(shaderProgram, "uMonochrome");
            idAwbGR = gl.glGetUniformLocation(shaderProgram, "uAwbGR");
            idAwbGB = gl.glGetUniformLocation(shaderProgram, "uAwbGB");
            idCcMatrix = gl.glGetUniformLocation(shaderProgram, "uCcMatrix");
            idCcOffset = gl.glGetUniformLocation(shaderProgram, "uCcOffset");

            b.clear();
            gl.glGenBuffers(1, b);
            vbo = b.get(0);

            shadersInstalled = true;
        }

        private static String readShaderResource(final String name) throws IOException {
            final InputStream ins = DavisBaseCamera.class.getResourceAsStream(name);
            if (ins == null) {
                throw new IOException("shader resource not found: " + name);
            }
            try (InputStream in = ins; Scanner s = new Scanner(in).useDelimiter("\\A")) {
                return s.hasNext() ? s.next() : "";
            }
        }

        private static String shaderInfoLog(final GL2 gl, final int shader, final int logLen) {
            final IntBuffer len = IntBuffer.allocate(1);
            final ByteBuffer buf = ByteBuffer.allocate(logLen);
            gl.glGetShaderInfoLog(shader, logLen, len, buf);
            return new String(buf.array(), 0, len.get(0), java.nio.charset.StandardCharsets.UTF_8);
        }

        private static String programInfoLog(final GL2 gl, final int program, final int logLen) {
            final IntBuffer len = IntBuffer.allocate(1);
            final ByteBuffer buf = ByteBuffer.allocate(logLen);
            gl.glGetProgramInfoLog(program, logLen, len, buf);
            return new String(buf.array(), 0, len.get(0), java.nio.charset.StandardCharsets.UTF_8);
        }
    }

}
