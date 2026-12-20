/*
 * ChipRenderer.java
 *
 * Created on May 2, 2006, 1:49 PM
 *
 * To change this template, choose Tools | Template Manager
 * and open the template in the editor.
 */
package net.sf.jaer.graphics;

import java.beans.PropertyChangeEvent;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Random;
import java.util.logging.Level;

import ch.unizh.ini.jaer.chip.retina.DvsDisplayConfigInterface;
import eu.seebetter.ini.chips.DavisChip;
import eu.seebetter.ini.chips.davis.DavisBaseCamera;
import eu.seebetter.ini.chips.davis.DavisConfig;
import eu.seebetter.ini.chips.davis.DavisVideoContrastController;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.eventio.AEInputStream;
import net.sf.jaer.event.ApsDvsEvent;
import net.sf.jaer.event.ApsDvsEventPacket;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.FramePacket;
import net.sf.jaer.event.ImuPacket;
import net.sf.jaer.event.PacketBundle;
import net.sf.jaer.event.PolarityEvent;
import net.sf.jaer.event.FlyEyeEvent;
import net.sf.jaer.event.TypedDataPacket;
import net.sf.jaer.event.orientation.OrientationEventInterface;
import net.sf.jaer.util.filter.LowpassFilter2D;
import net.sf.jaer.util.histogram.SimpleHistogram;

/**
 * Class adapted from AEChipRenderer to render not only AE events but also
 * frames, from most DAVIS cameras. Some cameras subclass this class.
 *
 * The frame buffer is RGBA so four bytes per pixel. The rendering uses a
 * texture which is a power of two multiple of image size, so watch out for
 * getWidth and getHeight; they return this value and not the number of pixels
 * being rendered from the chip.
 *
 * Besides the pixmaps for APS samples and ON and OFF events, an additional
 * pixmap is provided for pixel annotation; see {@link #getAnnotateMap() }.
 *
 * @author christian, tobi
 * @see ChipRendererDisplayMethod
 */
public class DavisRenderer extends AEChipRenderer {

    /**
     * PropertyChange events
     */
    public static final String EVENT_NEW_FRAME_AVAILBLE = "newFrameAvailable";

    /**
     * Set true after we have added a property change listener
     */
    protected boolean addedPropertyChangeListener = false;
    public int textureWidth; // due to hardware acceleration reasons, has to be a 2^x with x a natural number
    public int textureHeight; // due to hardware acceleration reasons, has to be a 2^x with x a natural number

    /**
     * Fields used to reduce method calls
     */
    protected int sizeX, sizeY, maxADC, numEventTypes;

    /**
     * Used to mark time of frame event
     */
    protected int timestampFrameStart = 0;

    /**
     * Used to mark time of frame event
     */
    protected int timestampFrameEnd = 0;

    /**
     * low pass temporal filter that computes time-averaged min and max gray
     * values
     */
    protected LowpassFilter2D autoContrast2DLowpassRangeFilter = new LowpassFilter2D(); // 2 lp values are min and max
    // log intensities from each
    // frame
    /**
     * min and max values of rendered gray values
     */
    protected float minValue, maxValue, annotateAlpha;

    /**
     * The linear buffer of RGBA pixel colors of image frame brightness values.
     * These maps are used e.g. in ChipRendererDisplayMethodRGBA to draw the
     * textures for each event type separately.
     */
    protected FloatBuffer pixBuffer;
    protected FloatBuffer dvsEventsMap;

    /**
     * pix map used for annotation overlay.
     *
     * @see #setAnnotateAlpha(float)
     * @see #setDisplayAnnotation(boolean)
     * @see #setAnnotateColorRGBA(int, int, float[]) and similar methods
     */
    protected FloatBuffer annotateMap;
    // double buffered histogram so we can accumulate new histogram while old one is still being rendered and returned
    // to caller
    private final int histStep = 4; // histogram bin colorContrastAdditiveStep in ADC counts of 1024 levels
    private final SimpleHistogram adcSampleValueHistogram1 = new SimpleHistogram(0, histStep, (DavisChip.MAX_ADC + 1) / histStep, 0);
    private final SimpleHistogram adcSampleValueHistogram2 = new SimpleHistogram(0, histStep, (DavisChip.MAX_ADC + 1) / histStep, 0);
    /**
     * Histogram objects used to collect APS statistics
     */
    protected SimpleHistogram currentHist = adcSampleValueHistogram1, nextHist = adcSampleValueHistogram2;

    protected DavisVideoContrastController contrastController = null;

    /**
     * Boolean on whether to compute the histogram of gray levels
     */
    protected boolean computeHistograms = false;
    private boolean displayAnnotation = false;

    /**
     * Downsampling of DVS to speed up rendering at high frame rate
     */
    private int dvsDownsamplingValue = 0, dvsDownsamplingCount = 0;

    private int framesRenderedSinceApsFrame = 0; // to deactivate frames after some time with none
    private static int NUM_RENDERED_FRAMES_WITH_NO_APS_FRAME_TO_DEACTIVATE_FRAMES = 2000;
    protected boolean renderedApsFrame = false; // flag set true on start of frame to signal not to disable frame display automatically
    /**
     * Frame-end timestamps already published for the packet currently held.
     * Paused ViewLoop redraws that packet about once a second. Remembering only
     * the last timestamp republishes every earlier frame in a multi-frame
     * packet, and the 3-D view keeps a full pixmap copy of each one.
     */
    private final HashSet<Integer> announcedFrameEndTimestamps = new HashSet<>();
    private int frameAnnouncementDepth = 0;
    private boolean haveFrameAnnouncementSignature = false;
    private int lastFrameAnnouncementSignature = 0;
    private int lastTimestampFrameEndWeSentPropertyChangeFor = 0;
    private float lastAnnotationResetValue; // last value we set annotation gray value to

    public DavisRenderer(final AEChip chip) {
        super(chip);

        checkPixmapAllocation();

        if (chip instanceof DavisChip) {
            contrastController = new DavisVideoContrastController((DavisChip) chip);
        } else {
            // DVS128 / DVXplorer reuse this renderer for DVS pixmap; APS contrast is N/A.
            log.fine("no DavisVideoContrastController: " + chip.getClass().getSimpleName()
                    + " does not extend DavisChip");
        }
        initializeGrayLevelFromColorMode();
    } // constructor

    /**
     * Overridden to make gray buffer special for DAVIS cameras
     */
    protected void resetPixmapGrayLevel(final float value) {
        maxValue = Float.MIN_VALUE;
        minValue = Float.MAX_VALUE;
        setAnnotateAlpha(1.0f);
        checkPixmapAllocation();
        final int n = 4 * textureWidth * textureHeight;
        boolean madebuffer = false;
        if ((grayBuffer == null) || (grayBuffer.capacity() != n)) {
            grayBuffer = FloatBuffer.allocate(n); // BufferUtil.newFloatBuffer(n);
            madebuffer = true;
        }
        if (madebuffer || (value != grayValue) || true) {
            log.fine("Resetting grayBuffer for colorMode=" + colorMode.name());
            grayBuffer.rewind();
            // note below preserves transparency for DVS frame pixels with no events
            final ChipCanvas canvas = getChip().getCanvas();
            int alpha = (isDisplayFrames() || colorMode == ColorMode.HotCode
                    || ((canvas != null) && canvas.is3DEnabled())) ? 0 : 1; // HotCode uses alpha channel to store events for count to map to hot code
            float gray = colorMode.getBackgroundGrayLevel();
            for (int y = 0; y < textureWidth; y++) {
                for (int x = 0; x < textureHeight; x++) {
                    grayBuffer.put(gray);
                    grayBuffer.put(gray);
                    grayBuffer.put(gray);
                    grayBuffer.put(alpha); //
                }
            }
        }
        grayBuffer.rewind();
        System.arraycopy(grayBuffer.array(), 0, pixmap.array(), 0, n);
        System.arraycopy(grayBuffer.array(), 0, pixBuffer.array(), 0, n);
        pixmap.rewind();
        pixBuffer.rewind();
        pixmap.limit(n);
        pixBuffer.limit(n);
        resetMaps();
    }

    /**
     * Resets all the maps to default gray values
     *
     */
    public void resetMaps() {
        checkPixmapAllocation();
        final int n = 4 * textureWidth * textureHeight;
        if ((grayBuffer == null) || (grayBuffer.capacity() != n)) {
            final float bg = colorMode != null ? colorMode.getBackgroundGrayLevel() : grayValue;
            resetPixmapGrayLevel(bg);
            return;
        }
        grayBuffer.rewind();
        System.arraycopy(grayBuffer.array(), 0, dvsEventsMap.array(), 0, n);
        dvsEventsMap.rewind();
        dvsEventsMap.limit(n);
    }

    public synchronized void clearAnnotationMap() {
        resetAnnotationFrame(0);
    }

    @Override
    public synchronized void resetAnnotationFrame(final float resetValue) {
        checkPixmapAllocation();
        final int n = 4 * textureWidth * textureHeight;
        if ((grayBuffer == null) || (grayBuffer.capacity() != n || resetValue != lastAnnotationResetValue)) {
            grayBuffer = FloatBuffer.allocate(n); // BufferUtil.newFloatBuffer(n);
            lastAnnotationResetValue = resetValue;
            // Fill maps with fully transparent values
            float[] rgba = {resetValue, resetValue, resetValue, 0};
            float[] grayArray = grayBuffer.array();
            for (int i = 0; i < n; i++) {
                grayArray[i] = rgba[i % 4];
            }
        }
        grayBuffer.rewind();
        System.arraycopy(grayBuffer.array(), 0, annotateMap.array(), 0, n);

        grayBuffer.rewind();
        annotateMap.rewind();
        annotateMap.limit(n);
    }

    @Override
    public synchronized void setColorMode(final ColorMode colorMode) {
        super.setColorMode(colorMode);
    }

    /**
     * warning counter for some warnings
     */
    protected int warningCount = 0;

    /**
     * interval to print warning messages
     */
    protected static int WARNING_INTERVAL = 100;
    private static final long APPLY_FRAME_OK_FINE_INTERVAL_MS = 2000L;
    private long lastApplyFrameOkFineMs;

    @Override
    public synchronized void render(final EventPacket pkt) {
        enterFrameAnnouncement(frameAnnouncementSignature(pkt));
        try {
            if (!addedPropertyChangeListener) {
                if (chip != null) {
                    if (chip.getAeViewer() != null) {
                        chip.getAeViewer().getSupport().addPropertyChangeListener(this);
                        addedPropertyChangeListener = true;
                    }
                }
            }

            packet = pkt;
            if (pkt.isEmpty()) {
                return;
            }
//        adaptDvsDownsampling();

            numEventTypes = pkt.getNumCellTypes();

            if (pkt instanceof ApsDvsEventPacket) {
                renderApsDvsEvents(pkt);
            } else {
                renderPureDvsEvents(pkt);
            }
        } finally {
            leaveFrameAnnouncement();
        }
    }

    /**
     * jAER 3.0: render typed packets. APS address-events are already assembled
     * into {@link FramePacket}s by the extractor; blit those here and render
     * polarity via the pure-DVS path. Legacy mixed {@link ApsDvsEventPacket}
     * (e.g. color Davis fallback) still uses {@link #render(EventPacket)}.
     */
    @Override
    public synchronized void render(final PacketBundle bundle) {
        enterFrameAnnouncement(frameAnnouncementSignature(bundle));
        try {
            renderPacketBundle(bundle);
        } finally {
            leaveFrameAnnouncement();
        }
    }

    private void renderPacketBundle(final PacketBundle bundle) {
        if (!addedPropertyChangeListener) {
            if (chip != null && chip.getAeViewer() != null) {
                chip.getAeViewer().getSupport().addPropertyChangeListener(this);
                addedPropertyChangeListener = true;
            }
        }
        if (bundle == null || bundle.isEmpty()) {
            return;
        }

        // Color Davis extractBundle still wraps a legacy mixed ApsDvsEventPacket for
        // polarity. Render that first (may resetMaps), then blit typed FramePackets
        // from AEDAT-4 / USB so they are not discarded by the early return.
        boolean renderedMixedApsDvs = false;
        for (TypedDataPacket p : bundle) {
            if (p instanceof ApsDvsEventPacket) {
                render((EventPacket) p);
                renderedMixedApsDvs = true;
                break;
            }
        }

        final boolean displayFrames = isDisplayFrames();
        // If mixed path already painted APS from address-events, keep that flag;
        // FramePackets (AEDAT-4) overwrite the pixmap when present.
        if (!renderedMixedApsDvs) {
            renderedApsFrame = false;
        }
        for (TypedDataPacket p : bundle) {
            if (p instanceof FramePacket) {
                if (displayFrames) {
                    applyFramePacket((FramePacket) p);
                }
            }
        }
        // Per-frame render chatter (FINER every ViewLoop). Do not log here.
        // Level bundleLogLevel = framePacketsInBundle > 0 ? Level.FINE : Level.FINER;
        // if (log.isLoggable(bundleLogLevel)) {
        //     log.log(bundleLogLevel,
        //             "render(PacketBundle) mixedApsDvs={0} displayFrames={1} framePackets={2} applied={3} polarityEvents={4}",
        //             new Object[]{renderedMixedApsDvs, displayFrames, framePacketsInBundle, renderedApsFrame,
        //                 bundle.getNumPolarityEvents()});
        // }

        // USB demux / extractBundle / AEDAT-4: keep chip.imuSample current for overlay
        if (chip instanceof DavisBaseCamera) {
            for (TypedDataPacket p : bundle) {
                if (p instanceof ImuPacket) {
                    final ImuPacket ip = (ImuPacket) p;
                    if (!ip.isEmpty()) {
                        ((DavisBaseCamera) chip).setImuSample(ip.get(ip.getSize() - 1));
                    }
                }
            }
        }

        if (!renderedMixedApsDvs) {
            EventPacket polarity = bundle.getFirstPolarityPacket();
            if (polarity != null && !polarity.isEmpty()) {
                numEventTypes = polarity.getNumCellTypes();
                renderPureDvsEvents(polarity);
            }
        }

        if (chip.getAeViewer() != null && !chip.getAeViewer().isPaused()) {
            if (renderedApsFrame) {
                framesRenderedSinceApsFrame = 0;
            } else if (isDisplayFrames()) {
                framesRenderedSinceApsFrame++;
            }
        }
    }

    /**
     * Blit a completed CDS frame into the APS pixmap (replaces per-AE
     * {@link #updateFrameBuffer} path).
     * <p>
     * {@link FramePacket.ColorMode#GRAYSCALE} is treated as raw CFA / mono and
     * may be demosaiced by {@link #finalizeAppliedFramePacket}. RGB/RGBA packets
     * (e.g. DV OpenCV {@code 8U_C3}) are written as color and must not be
     * demosaiced again.
     */
    protected void applyFramePacket(final FramePacket frame) {
        if (frame == null) {
            log.fine("applyFramePacket: null frame");
            return;
        }
        if (frame.isEmpty()) {
            if (log.isLoggable(Level.FINE)) {
                log.fine("applyFramePacket: empty " + frame);
            }
            return;
        }
        if (skipFrame()) {
            if (log.isLoggable(Level.FINE)) {
                log.fine("applyFramePacket: skipped by adaptive render skipping " + frame);
            }
            return;
        }
        if (getChip() instanceof DavisBaseCamera) {
            computeHistograms = ((DavisBaseCamera) chip).isShowImageHistogram() || ((DavisChip) chip).isAutoExposureEnabled();
        }
        checkPixmapAllocation();
        startFrame((int) frame.getTimestampStartUs());
        final float[] buf = pixBuffer.array();
        final int w = frame.getWidth();
        final int h = frame.getHeight();
        final short[] pix = frame.getPixels();
        final int ch = Math.max(1, frame.channelsPerPixel());
        final boolean rgb = ch >= 3;
        minValue = Float.MAX_VALUE;
        maxValue = Float.MIN_VALUE;
        if (computeHistograms) {
            nextHist.reset();
        }
        int written = 0;
        int clipped = 0;
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                final int base = (y * w + x) * ch;
                final int valR = pix[base] & 0xffff;
                final int valG = rgb ? (pix[base + 1] & 0xffff) : valR;
                final int valB = rgb ? (pix[base + 2] & 0xffff) : valR;
                final int valHist = rgb ? ((valR + valG + valB) / 3) : valR;
                if (valHist < minValue) {
                    minValue = valHist;
                }
                if (valHist > maxValue) {
                    maxValue = valHist;
                }
                if (computeHistograms) {
                    if (!((DavisChip) chip).getAutoExposureController().isCenterWeighted()) {
                        nextHist.add(valHist);
                    } else {
                        float d = (1 - Math.abs(((float) x - (sizeX / 2)) / sizeX)) + Math.abs(((float) y - (sizeY / 2)) / sizeY);
                        d *= d;
                        if (random.nextFloat() > d) {
                            nextHist.add(valHist);
                        }
                    }
                }
                final int index = getPixMapIndex(x, y);
                if ((index < 0) || (index + 3 >= buf.length)) {
                    clipped++;
                    continue;
                }
                buf[index] = normalizeFramePixel(valR);
                buf[index + 1] = normalizeFramePixel(valG);
                buf[index + 2] = normalizeFramePixel(valB);
                buf[index + 3] = 1;
                written++;
            }
        }
        // CFA/mono may demosaic; already-RGB frames must skip that step.
        finalizeAppliedFramePacket((int) frame.getTimestampEndUs(), !rgb);
        if (computeHistograms) {
            final SimpleHistogram tmp = currentHist;
            currentHist = nextHist;
            nextHist = tmp;
            nextHist.reset();
        }
        renderedApsFrame = true;
        // AEDAT-4 / typed USB: overlay counts this start/end pair once, even if
        // the same FramePacket is re-blitted on pause or overlapping slices.
        if (chip instanceof DavisBaseCamera) {
            ((DavisBaseCamera) chip).noteUsbAssembledFrame(frame);
        }
        if (chip instanceof DavisChip) {
            ((DavisChip) chip).controlExposure();
        }
        if (log.isLoggable(Level.FINE)) {
            long now = System.currentTimeMillis();
            if (now - lastApplyFrameOkFineMs >= APPLY_FRAME_OK_FINE_INTERVAL_MS) {
                lastApplyFrameOkFineMs = now;
                log.log(Level.FINE,
                        "applyFramePacket OK {0} rgb={1} min={2} max={3} written={4} clipped={5} sizeX={6} sizeY={7} pixmapLen={8}",
                        new Object[]{frame, rgb, (int) minValue, (int) maxValue, written, clipped, sizeX, sizeY,
                            buf == null ? -1 : buf.length});
            }
        }
    }

    /**
     * Finish an {@link #applyFramePacket} blit. When {@code cfaOrMono} is true,
     * subclasses (color Davis) may demosaic; when false the pixmap is already RGB.
     */
    protected void finalizeAppliedFramePacket(final int timestampEndUs, final boolean cfaOrMono) {
        endFrame(timestampEndUs);
    }

    protected void renderApsDvsEvents(final EventPacket pkt) {
        packet = pkt;
        if (!(pkt.getEventPrototype() instanceof ApsDvsEvent)) {
            if ((warningCount++ % DavisRenderer.WARNING_INTERVAL) == 0) {
                log.warning("wrong input event class, got " + pkt.getEventPrototype() + " but we need to have " + ApsDvsEvent.class);
            }
            return;
        }
        if (getChip() instanceof DavisBaseCamera) {
            computeHistograms = ((DavisBaseCamera) chip).isShowImageHistogram() || ((DavisChip) chip).isAutoExposureEnabled();
        }
        renderedApsFrame = false;
        checkPixmapAllocation();
        if (grayBuffer == null || resetAccumulationFlag || (!isAccumulateEnabled() && !isFadingEnabled())) {
            resetAccumulationFlag = false;
            resetMaps();

            if (numEventTypes > 2) {
                resetAnnotationFrame(0.0f);
            }
        }

        colorContrastAdditiveStep = computeColorContrastAdditiveStep();
        final boolean displayEvents = isDisplayEvents();
        final boolean backwards = pkt.getDurationUs() < 0;

        resetSelectedPixelEventCount(); // TODO fix locating pixel with xsel ysel
        setSpecialCount(0);
        if (isFadingEnabled() && chip.getAeViewer() != null && !chip.getAeViewer().isPaused()) {
            float fadeby = computeFadingFactor();
            float[] f = dvsEventsMap.array();
            float gray = getGrayValue();
            for (int i = 0; i < f.length; i += 4) {// skip alpha channel
                f[i] = fadeToGray(f[i], fadeby, gray);
                f[i + 1] = fadeToGray(f[i + 1], fadeby, gray);
                f[i + 2] = fadeToGray(f[i + 2], fadeby, gray);
            }
        }
        if (isSlidingWindowEnabled()) {
            if (!(pkt instanceof ApsDvsEventPacket)) {
                setSlidingWindowEnabled(false);
                log.warning("disabled sliding window mode because packets are not ApsDvsEventPacket type");
            } else {
                slidingWindowPacketFifo.add(pkt);
            }
        }

        final boolean displayFrames = isDisplayFrames();

        Iterable<EventPacket> packets = isSlidingWindowEnabled() ? slidingWindowPacketFifo : Collections.singletonList(pkt);
        for (EventPacket p : packets) {
            if (!(p instanceof ApsDvsEventPacket)) {
                setSlidingWindowEnabled(false);
                log.warning("disabled sliding window mode because packets are not ApsDvsEventPacket type");
                break;
            }
            final ApsDvsEventPacket packetAPS = (ApsDvsEventPacket) p;

            final Iterator allItr = packetAPS.fullIterator();
//        packetAPS.setTimeLimitEnabled(false);
            while (allItr.hasNext()) {
                // The iterator only iterates over the DVS events
                final ApsDvsEvent e = (ApsDvsEvent) allItr.next();

                if (e.isSpecial()) {
                    incrementSpecialCount(1);
//                continue; # don't skip them, render them to array with x and y address, maybe it is zero for external input events but maybe not in case of labeling events like noise
                }

                final int type = e.getType();
                final boolean isAPSPixel = e.isApsData();

                if (!isAPSPixel) {
                    if (displayEvents) {
                        if ((xsel >= 0) && (ysel >= 0)) { // find correct mouse pixel interpretation to make sounds for
                            // large pixels
                            if ((e.x == xsel) && (e.y == ysel)) {
                                playSpike(type);
                            }
                        }

                        updateEventMaps(e);
                    }
                } else if (!backwards && isAPSPixel && displayFrames) { // TODO need to handle single colorContrastAdditiveStep updates
                    // here
                    updateFrameBuffer(e);
                }
            }
        }
        if (chip.getAeViewer() != null && !chip.getAeViewer().isPaused()) {
            if (renderedApsFrame) {
                framesRenderedSinceApsFrame = 0;
            } else if (isDisplayFrames()) {
                framesRenderedSinceApsFrame++;
            }
            if (NUM_RENDERED_FRAMES_WITH_NO_APS_FRAME_TO_DEACTIVATE_FRAMES > 0 && framesRenderedSinceApsFrame > NUM_RENDERED_FRAMES_WITH_NO_APS_FRAME_TO_DEACTIVATE_FRAMES) {
                if (displayFrames) {
                    log.warning(String.format("No APS frames for last %,d>%,d NUM_RENDERED_FRAMES_WITH_NO_APS_FRAME_TO_DEACTIVATE_FRAMES rendered frames, disabling frames",
                            framesRenderedSinceApsFrame, NUM_RENDERED_FRAMES_WITH_NO_APS_FRAME_TO_DEACTIVATE_FRAMES));
                    framesRenderedSinceApsFrame = 0;
                    String msg = String.format("<html>Disable APS frame rendering because there have been no APS frames for last %,d rendered frames?<p>Selecting No option will disable check for frames", framesRenderedSinceApsFrame);
                    SwingUtilities.invokeLater(() -> {
                        int ret = JOptionPane.showConfirmDialog(chip.getAeViewer(), msg, "Disable frames?", JOptionPane.YES_NO_OPTION);
                        switch (ret) {
                            case JOptionPane.YES_OPTION ->
                                setDisplayFrames(false);
                            case JOptionPane.NO_OPTION ->
                                NUM_RENDERED_FRAMES_WITH_NO_APS_FRAME_TO_DEACTIVATE_FRAMES = 0;
                        }
                    });

                }
            }
        }
    }

//    /** Adds a copy of all events to a new EventPacket and appends it to the end of the circular fifo for past packets
//     * 
//     * @param pkt 
//     */
//    @Override
//    protected void addSlidingWindowPacket(EventPacket pkt) {
//        if(pkt.getEventClass()!=slidi)
//        ApsDvsEventPacket<ApsDvsEvent> packetCopy = new ApsDvsEventPacket(ApsDvsEvent.class);
//        packetCopy.allocate(pkt.getSize());
//        for(Object e:pkt){
//            packetCopy.appendOfEvent((ApsDvsEvent)e);
//        }
//        slidingWindowPacketFifo.add(packetCopy);
//    }
    protected void renderPureDvsEvents(final EventPacket pkt) {
        if (skipFrame()) {
            return;
        }
        if (resetAccumulationFlag || (!isAccumulateEnabled() && !isFadingEnabled())) {
            resetMaps();
            resetAccumulationFlag = false;

            if (numEventTypes > 2) {
                resetAnnotationFrame(0.0f);
            }
        }
        if (isFadingEnabled() && chip.getAeViewer() != null && !chip.getAeViewer().isPaused()) {
            checkPixmapAllocation();
            float fadeby = computeFadingFactor();
            float[] f = dvsEventsMap.array();
            for (int i = 0; i < f.length; i++) {
                f[i] = fadeToGray(f[i], fadeby, grayValue);
            }
        }
        colorContrastAdditiveStep = computeColorContrastAdditiveStep();

        if (isSlidingWindowEnabled()) {
            slidingWindowPacketFifo.add(pkt);
        }

        checkPixmapAllocation();
        resetSelectedPixelEventCount(); // TODO fix locating pixel with xsel ysel
        setSpecialCount(0);

        final boolean displayEvents = isDisplayEvents();
        packet = pkt;

        Iterable<EventPacket> packets = isSlidingWindowEnabled() ? slidingWindowPacketFifo : Collections.singletonList(pkt);
        for (EventPacket p : packets) {
            // Dedicated iterator: do not share EventPacket.inputIterator() with the GL thread
            // (ChipCanvas annotate / DisplayMethod) or next() throws NoSuchElementException.
            final Iterator itr = p.iterator();
            while (itr.hasNext()) {
                // The iterator only iterates over the DVS events
                final PolarityEvent e = (PolarityEvent) itr.next();

                if (e.isSpecial()) {
                    incrementSpecialCount(1);
//                continue; // don't skip rendering them
                }

                final int type = e.getType();

                if (displayEvents) {
                    if ((xsel >= 0) && (ysel >= 0)) { // find correct mouse pixel interpretation to make sounds for large
                        // pixels
                        final int xs = xsel, ys = ysel;
                        if ((e.x == xs) && (e.y == ys)) {
                            playSpike(type);
                        }
                    }

                    updateEventMaps(e);
                }
            }
        }
        framesRenderedSinceApsFrame++;
    }

    private final Random random = new Random();

    protected void updateFrameBuffer(final ApsDvsEvent e) {
        final float[] buf = pixBuffer.array();
        // TODO if playing backwards, then frame will come out white because B sample comes before A

        if (e.isStartOfFrame()) {
            // handle render skipping to not miss parts of frames
            if (skipFrame()) {
                return;
            }
            startFrame(e.timestamp); // clear4sframe buffer contents, must be called first for each frame or contents will be erased
            renderedApsFrame = true;
        } else if (e.isResetRead()) {
            final int index = getIndex(e);
            if ((index < 0) || (index >= buf.length)) {
                return;
            }

            final float val = e.getAdcSample();
            buf[index] = val;
        } else if (e.isSignalRead()) {
            final int index = getIndex(e);
            if ((index < 0) || (index >= buf.length)) {
                return;
            }

            int val = ((int) buf[index] - e.getAdcSample());

            if (val < 0) {
                val = 0;
            }
            if ((val >= 0) && (val < minValue)) {
                minValue = val;
            } else if (val > maxValue) {
                maxValue = val;
            }

            // right here sample-reset value of this pixel is in val
            if (computeHistograms) {
                if (!((DavisChip) chip).getAutoExposureController().isCenterWeighted()) {
                    nextHist.add(val);
                } else {
                    // randomly append histogram values to histogram depending on distance from center of image
                    // to implement a simple form of center weighting of the histogram
                    float d = (1 - Math.abs(((float) e.x - (sizeX / 2)) / sizeX)) + Math.abs(((float) e.y - (sizeY / 2)) / sizeY);
                    // d is zero at center, 1 at corners
                    d *= d;

                    final float r = random.nextFloat();
                    if (r > d) {
                        nextHist.add(val);
                    }
                }
            }

            final float fval = normalizeFramePixel(val);
            buf[index] = fval;
            buf[index + 1] = fval;
            buf[index + 2] = fval;
            buf[index + 3] = 1;
        } else if (e.isEndOfFrame()) {
            endFrame(e.timestamp); // copies frame buffer, must be called last or output will only be partial

            final SimpleHistogram tmp = currentHist;
            if (computeHistograms) {
                currentHist = nextHist;
                nextHist = tmp;
                nextHist.reset();
            }

            ((DavisChip) chip).controlExposure();
        }
    }

    protected synchronized void startFrame(final int ts) {
        timestampFrameStart = ts;
        maxValue = Float.MIN_VALUE;
        minValue = Float.MAX_VALUE;
        if (grayBuffer == null || pixBuffer == null) {
            checkPixmapAllocation();
        }
        final int n = Math.min(grayBuffer.array().length, pixBuffer.array().length);
        System.arraycopy(grayBuffer.array(), 0, pixBuffer.array(), 0, n);
    }

    protected void endFrame(final int ts) {
        endFrame(ts, true);
    }

    protected void endFrame(final int ts, final boolean copyPixmap) {
        timestampFrameEnd = ts;
        if (copyPixmap) {
            System.arraycopy(pixBuffer.array(), 0, pixmap.array(), 0, pixBuffer.array().length);
        }

        if ((contrastController != null) && (minValue != Float.MAX_VALUE) && (maxValue != Float.MIN_VALUE)) {
            contrastController.endFrame(minValue, maxValue, timestampFrameEnd);
        }
        // add() is false when this end timestamp was already published for the
        // packet ViewLoop is redrawing while paused.
        if (announcedFrameEndTimestamps.add(timestampFrameEnd)) {
            getSupport().firePropertyChange(DavisRenderer.EVENT_NEW_FRAME_AVAILBLE, null, this);
            lastTimestampFrameEndWeSentPropertyChangeFor = timestampFrameEnd;
        }
    }

    private static int mixAnnouncement(final int sig, final int value) {
        return (31 * sig) + value;
    }

    /**
     * Identity of the packet being rendered. Unchanged across paused redraws
     * of the same bundle, so {@link #announcedFrameEndTimestamps} is kept.
     * A new packet (playback or single step) gets a new signature and the set
     * is cleared so each of its frames is published once.
     */
    private int frameAnnouncementSignature(final PacketBundle bundle) {
        int sig = 17;
        int nFrames = 0;
        if (bundle != null) {
            for (TypedDataPacket p : bundle) {
                if (p instanceof FramePacket frame && !frame.isEmpty()) {
                    sig = mixAnnouncement(sig, (int) frame.getTimestampStartUs());
                    sig = mixAnnouncement(sig, (int) frame.getTimestampEndUs());
                    sig = mixAnnouncement(sig, frame.getSize());
                    nFrames++;
                }
            }
            final EventPacket polarity = bundle.getFirstPolarityPacket();
            if (polarity != null && !polarity.isEmpty()) {
                sig = mixAnnouncement(sig, polarity.getFirstTimestamp());
                sig = mixAnnouncement(sig, polarity.getLastTimestamp());
                sig = mixAnnouncement(sig, polarity.getSize());
            }
        }
        return mixAnnouncement(sig, nFrames);
    }

    private int frameAnnouncementSignature(final EventPacket pkt) {
        int sig = 17;
        if (pkt != null && !pkt.isEmpty()) {
            sig = mixAnnouncement(sig, pkt.getFirstTimestamp());
            sig = mixAnnouncement(sig, pkt.getLastTimestamp());
            sig = mixAnnouncement(sig, pkt.getSize());
        }
        return sig;
    }

    private void enterFrameAnnouncement(final int signature) {
        if (frameAnnouncementDepth == 0
                && (!haveFrameAnnouncementSignature || signature != lastFrameAnnouncementSignature)) {
            announcedFrameEndTimestamps.clear();
            lastFrameAnnouncementSignature = signature;
            haveFrameAnnouncementSignature = true;
        }
        frameAnnouncementDepth++;
    }

    private void leaveFrameAnnouncement() {
        if (frameAnnouncementDepth > 0) {
            frameAnnouncementDepth--;
        }
    }

    private void clearAnnouncedFrameEnds() {
        announcedFrameEndTimestamps.clear();
        haveFrameAnnouncementSignature = false;
    }

    /**
     * changes alpha of ON map
     *
     * @param index 0-(size of pixel array-1) of pixel
     */
    protected void updateEventMaps(final PolarityEvent e) {
        dvsDownsamplingCount = 0;
        float[] map = dvsEventsMap.array();

        final int index = getIndex(e);
        if ((index < 0) || (index >= map.length)) {
            return;
        }

        if (packet.getNumCellTypes() > 2) {
            checkTypeColors(packet.getNumCellTypes());

            if ((e instanceof OrientationEventInterface) && (((OrientationEventInterface) e).isHasOrientation() == false)) {
                // if event is orientation event but orientation was not set, just draw as gray level
                map[index] = 1.0f; // if(f[0]>1f) f[0]=1f;
                map[index + 1] = 1.0f; // if(f[1]>1f) f[1]=1f;
                map[index + 2] = 1.0f; // if(f[2]>1f) f[2]=1f;
            } else {
                // if color scale is 1, then last value is used as the pixel value, which quantizes the color to full
                // scale.
                final float[] c = typeColorRGBComponents[e.getType()];
                map[index] = c[0]; // if(f[0]>1f) f[0]=1f;
                map[index + 1] = c[1]; // if(f[1]>1f) f[1]=1f;
                map[index + 2] = c[2]; // if(f[2]>1f) f[2]=1f;
            }

//            final float alpha = map[index + 3] + (1.0f / (isFadingEnabled() ? 1 : colorScale));
            final float alpha = map[index + 3] + (1.0f / (colorScale));
            map[index + 3] += clip01(alpha);
        } else {
            updateEventMapsByPolarity(e, map, index);
        } // celltypes<=2
    } // updateEventMaps

    /**
     * ON/OFF pixmap update used for chips with two polarities. FlyEye has four
     * cell types (camera×polarity) but still wants this DVS coloring.
     */
    protected void updateEventMapsByPolarity(final PolarityEvent e, final float[] map, final int index) {
        switch (colorMode) {
                case ColorTime: {
                    final int ts0 = packet.getFirstTimestamp();
                    final float dt = packet.getDurationUs();
                    int ind = (int) Math.floor(((AEChipRenderer.NUM_TIME_COLORS - 1) * (e.timestamp - ts0)) / dt);

                    if (ind < 0) {
                        ind = 0;
                    } else if (ind >= timeColors.length) {
                        ind = timeColors.length - 1;
                    }

                    map[index] = timeColors[ind][0];
                    map[index + 1] = timeColors[ind][1];
                    map[index + 2] = timeColors[ind][2];
                    map[index + 3] = 0.5f;
                }
                break;
                case HotCode: {
                    map[index + 3] = clip01(map[index + 3] + colorContrastAdditiveStep); // use alpha channel for storing event count
                    setHotCodeColor(map, index, map[index + 3]);
                }
                break;
                case GrayTime: {
                    final int ts0 = packet.getFirstTimestamp();
                    final float dt = packet.getDurationUs();
                    final float v = 0.95f - (0.95f * ((e.timestamp - ts0) / dt));

                    map[index] = v;
                    map[index + 1] = v;
                    map[index + 2] = v;
                    map[index + 3] = 1.0f;
                }
                break;
                case GrayLevel: /*|| colorMode == ColorMode.Contrast*/ {
                    map[index + 3] = 1;  // use full alpha, just scale each color change by scale //  clip01(scale); // alpha
                    if ((e.polarity == PolarityEvent.Polarity.On) || ignorePolarityEnabled) {
                        map[index] += colorContrastAdditiveStep;
                        map[index + 1] += colorContrastAdditiveStep;
                        map[index + 2] += colorContrastAdditiveStep;
                    } else {
                        map[index] -= colorContrastAdditiveStep;
                        map[index + 1] -= colorContrastAdditiveStep;
                        map[index + 2] -= colorContrastAdditiveStep;
                    }
                }
                break;
                case LeftRight: {
                    // Polarity ignored. Overlap pixels become yellow (red+green).
                    map[index + 3] = 1;
                    boolean right = (e instanceof FlyEyeEvent fe) && fe.camera == FlyEyeEvent.Camera.RIGHT;
                    if (right) {
                        map[index] += colorContrastAdditiveStep; // red
                    } else {
                        map[index + 1] += colorContrastAdditiveStep; // green
                    }
                }
                break;
                case RedGreen: {
                    map[index + 3] = 1;  // use full alpha, just scale each color change by scale //  clip01(scale); // alpha
                    if ((e.polarity == PolarityEvent.Polarity.On) || ignorePolarityEnabled) {
                        map[index + 1] += colorContrastAdditiveStep; // green up from black 0
                    } else {
                        map[index] += colorContrastAdditiveStep; // red up
                    }
                }
                break;
                case RedBlue: {
                    map[index + 3] = 1;  // use full alpha, just scale each color change by scale //  clip01(scale); // alpha
                    if ((e.polarity == PolarityEvent.Polarity.On) || ignorePolarityEnabled) {
                        // lightened blue (mix white into R/G) — pure blue is dim on dark backgrounds
                        final float white = RED_BLUE_BLUE_WHITE_MIX * colorContrastAdditiveStep;
                        map[index] += white;
                        map[index + 1] += white;
                        map[index + 2] += colorContrastAdditiveStep;
                    } else {
                        map[index] += colorContrastAdditiveStep; // red up
                    }
                }
                break;
                case WhiteBackground: {
                    map[index + 3] = 1;  // use full alpha, just scale each color change by scale //  clip01(scale); // alpha
                    if ((e.polarity == PolarityEvent.Polarity.On) || ignorePolarityEnabled) {
                        map[index + 1] += colorContrastAdditiveStep; // green up, others down
                        map[index] -= colorContrastAdditiveStep; // red up
                        map[index + 2] -= colorContrastAdditiveStep; // red up

                    } else {
                        map[index] += colorContrastAdditiveStep; // red up, others down
                        map[index + 1] -= colorContrastAdditiveStep; // red up
                        map[index + 2] -= colorContrastAdditiveStep; // red up
                    }
                }
        } // switch colorMode
    }

    protected final int INTERVAL_BETWEEEN_OUT_OF_BOUNDS_EXCEPTIONS_PRINTED_MS = 1000;
    protected long lastWarningPrintedTimeMs = Integer.MAX_VALUE;
    protected int badEventCount = 0;
    private int lastPrintedBadEventCount = 0;

    /**
     * Returns index to R (red) value in RGBA pixmap
     *
     * @param e
     * @return index to red entry in RGBA pixmap
     */
    protected int getIndex(final BasicEvent e) {
        final int x = e.x, y = e.y;

        if ((x < 0) || (y < 0) || (x >= sizeX) || (y >= sizeY)) {
            badEventCount++;
            if ((System.currentTimeMillis() - lastWarningPrintedTimeMs) > INTERVAL_BETWEEEN_OUT_OF_BOUNDS_EXCEPTIONS_PRINTED_MS) {
                int newBadEventCount = badEventCount - lastPrintedBadEventCount;
                log.warning(String.format(
                        "Event %s out of bounds and cannot be rendered in bounds sizeX=%d sizeY=%d\n delaying next warning for %dms\n %d bad events since last warning",
                        e.toString(), sizeX, sizeY, INTERVAL_BETWEEEN_OUT_OF_BOUNDS_EXCEPTIONS_PRINTED_MS, newBadEventCount));
                lastPrintedBadEventCount = badEventCount;
                lastWarningPrintedTimeMs = System.currentTimeMillis();

            }

            return -1;
        }

        return getPixMapIndex(x, y);
    }

    @Override
    protected synchronized void checkPixmapAllocation() {
        if (chip == null) {
            return;
        }
        final int newSx = chip.getSizeX();
        final int newSy = chip.getSizeY();
        if (newSx <= 0 || newSy <= 0) {
            return;
        }
        final int newTw = DavisRenderer.ceilingPow2(newSx);
        final int newTh = DavisRenderer.ceilingPow2(newSy);
        final int n = 4 * newTw * newTh;
        final boolean grow = (pixmap == null) || (pixmap.capacity() < n)
                || (pixBuffer == null) || (pixBuffer.capacity() < n)
                || (dvsEventsMap == null) || (dvsEventsMap.capacity() < n)
                || (annotateMap == null) || (annotateMap.capacity() < n)
                || (grayBuffer == null) || (grayBuffer.capacity() < n);
        if (grow) {
            // Allocate first, then publish textureWidth so GL paint cannot
            // upload 2048x1024 from a 1024x512 pixmap (OpenCV 1280x720).
            pixmap = FloatBuffer.allocate(n);
            pixBuffer = FloatBuffer.allocate(n);
            dvsEventsMap = FloatBuffer.allocate(n);
            annotateMap = FloatBuffer.allocate(n);
            grayBuffer = FloatBuffer.allocate(n);
            fillGrayBuffer(newTw, newTh);
        }
        sizeX = newSx;
        sizeY = newSy;
        textureWidth = newTw;
        textureHeight = newTh;
        pixmap.limit(n);
        pixmap.rewind();
        pixBuffer.limit(n);
        pixBuffer.rewind();
        dvsEventsMap.limit(n);
        dvsEventsMap.rewind();
        annotateMap.limit(n);
        annotateMap.rewind();
        grayBuffer.limit(n);
        grayBuffer.rewind();
    }

    private void fillGrayBuffer(final int tw, final int th) {
        grayBuffer.rewind();
        final ChipCanvas canvas = getChip() == null ? null : getChip().getCanvas();
        int alpha = (isDisplayFrames() || colorMode == ColorMode.HotCode
                || ((canvas != null) && canvas.is3DEnabled())) ? 0 : 1;
        float gray = colorMode != null ? colorMode.getBackgroundGrayLevel() : grayValue;
        for (int y = 0; y < tw; y++) {
            for (int x = 0; x < th; x++) {
                grayBuffer.put(gray);
                grayBuffer.put(gray);
                grayBuffer.put(gray);
                grayBuffer.put(alpha);
            }
        }
        grayBuffer.rewind();
        final int n = 4 * tw * th;
        System.arraycopy(grayBuffer.array(), 0, pixmap.array(), 0, n);
        System.arraycopy(grayBuffer.array(), 0, pixBuffer.array(), 0, n);
    }

    /**
     * computes power of two value that is equal to or greater than argument
     *
     * @param n value, e.g. 3
     * @return power of two that is >=n, e.g. 4
     */
    protected static int ceilingPow2(final int n) {
        int pow2 = 1;
        while (n > pow2) {
            pow2 = pow2 << 1;
        }
        return pow2;
    }

    /**
     * Returns pixmap for DVS events (RGBA, same {@link #getPixMapIndex} layout
     * as the APS pixmap). Used by the chip display overlay and by
     * {@code SingleCameraCalibration} for {@code RenderedEventFrames}.
     *
     * @return a float buffer. Obtain a pixel from it using getPixMapIndex
     * @see #getPixMapIndex(int, int)
     */
    public FloatBuffer getDvsEventsMap() {
        checkPixmapAllocation();
        dvsEventsMap.rewind();
        return dvsEventsMap;
    }

//    /**
//     * Returns pixmap for OFF events
//     *
//     * @return a float buffer. Obtain a pixel from it using getPixMapIndex
//     * @see #getPixMapIndex(int, int)
//     */
//    protected FloatBuffer getOffMap() {
//        offMap.rewind();
//        checkPixmapAllocation();
//        return offMap;
//    }
    /**
     * Returns pixmap for annotated pixels
     *
     * @return a float buffer. Obtain a pixel from it using getPixMapIndex
     * @see #getPixMapIndex(int, int)
     */
    protected FloatBuffer getAnnotateMap() {
        checkPixmapAllocation();
        annotateMap.rewind();
        return annotateMap;
    }

    /**
     * Returns index into pixmap. To access RGB values, just appendCopy 0,1, or
     * 2 to the returned index.
     *
     * @param x
     * @param y
     * @return the index
     * @see #getPixmapArray()
     * @see #getPixmap()
     */
    @Override
    final public int getPixMapIndex(final int x, final int y) {
        return 4 * ((y * textureWidth) + x);
    }

    /**
     * Overridden to return ON and OFF map values as R and G channels. B channel
     * is returned as well and might have value as well depending on rendering
     * mode. Note that this method returns rendering of events; it disregards
     * APS frame values.
     *
     * @param x
     * @param y
     * @return
     */
    public float[] getDvsRenderedValuesAtPixel(final int x, final int y) {
        final int k = getPixMapIndex(x, y);
        final float[] f = new float[3];
        f[0] = dvsEventsMap.get(k);
        f[1] = dvsEventsMap.get(k + 1);
        f[2] = dvsEventsMap.get(k + 2);
//        f[2] = 0; // return alpha channel which is the ON and OFF value that is rendered (RGB are 1 for ON and OFF maps)
        return f;
    }

    /**
     * Overridden to combine RGB values to a gray value by averaging them. Note
     * that this method returns rendering of frame image; it returns the
     * rendered APS samples and not the raw ADC values.
     *
     * @param x
     * @param y
     * @return
     */
    public float getApsGrayValueAtPixel(final int x, final int y) {
        final int k = getPixMapIndex(x, y);
        final float[] pm = pixmap.array();
        return (pm[k] + pm[k + 1] + pm[k + 2]) / 3;
    }

    /**
     * Sets RGB color components all to same gray value g
     *
     * @param x pixel x, 0,0 is LL corner
     * @param y pixel y
     * @param g gray value in range 0-1
     */
    public void setApsGrayValueAtPixel(final int x, final int y, final float g) {
        final int k = getPixMapIndex(x, y);
        final float[] pm = pixmap.array();
        pm[k] = g;
        pm[k + 1] = g;
        pm[k + 2] = g;
    }

    /**
     * Returns the buffer holding the image frame brightness values in RGBA
     * order
     */
    protected FloatBuffer getPixBuffer() {
        return pixBuffer;
    }

    /**
     * sets a specific value of the pixmap
     *
     * @param index
     * @param value
     */
    @Override
    public void setAnnotateValue(final int index, final float value) {
        annotateMap.put(index, value);
    }

    /**
     * sets a specific color (rgb float 0-1) of the pixmap
     *
     * @param index
     * @param value
     */
    @Override
    public void setAnnotateColorRGB(final int index, final float[] value) {
        annotateMap.put(index, value[0]);
        annotateMap.put(index + 1, value[1]);
        annotateMap.put(index + 2, value[2]);
        annotateMap.put(index + 3, getAnnotateAlpha());
    }

    /**
     * sets a specific color (rgb float 0-1) of the pixmap
     *
     * @param index
     * @param value
     */
    public void setAnnotateColorRGBA(final int index, final float[] value) {
        annotateMap.put(index, value[0]);
        annotateMap.put(index + 1, value[1]);
        annotateMap.put(index + 2, value[2]);
        annotateMap.put(index + 3, value[3]);
    }

    /**
     * sets a specific color (rgb float 0-1) of the pixmap with default alpha
     * value
     *
     * @param x
     * @param y
     * @param value a float[3] array of RGB values
     * @see #setAnnotateAlpha(float)
     */
    @Override
    public void setAnnotateColorRGB(final int x, final int y, final float[] value) {
        final int index = getPixMapIndex(x, y);
        annotateMap.put(index, value[0]);
        annotateMap.put(index + 1, value[1]);
        annotateMap.put(index + 2, value[2]);
        annotateMap.put(index + 3, getAnnotateAlpha());
    }

    /**
     * sets a specific color (rgb float 0-1) of the pixmap including alpha
     *
     * @param x
     * @param y
     * @param value a float[4] array of RGBA values
     */
    public void setAnnotateColorRGBA(final int x, final int y, final float[] value) {
        final int index = getPixMapIndex(x, y);
        annotateMap.put(index, value[0]);
        annotateMap.put(index + 1, value[1]);
        annotateMap.put(index + 2, value[2]);
        annotateMap.put(index + 3, value[3]);
    }

    /**
     * sets the alpha value of a specific pixel
     *
     * @param x
     * @param y
     * @param value a float alpha value
     */
    public void setAnnotateAlpha(final int x, final int y, final float alpha) {
        final int index = getPixMapIndex(x, y);
        annotateMap.put(index + 3, alpha);
    }

    /**
     * Returns the width of the texture used to render output. Note this is NOT
     * the chip dimension; it is a power of 2 multiple that is next larger to
     * chip size.
     *
     * @return power of 2 multiple that is next larger to chip size
     */
    @Override
    public int getWidth() {
        return textureWidth;
    }

    /**
     * Returns the height of the texture used to render output. Note this is NOT
     * the chip dimension; it is a power of 2 multiple that is next larger to
     * chip size.
     *
     * @return power of 2 multiple that is next larger to chip size
     */
    @Override
    public int getHeight() {
        return textureHeight;
    }

    /**
     * Computes the normalized gray value from an ADC sample value using
     * brightness (offset), contrast (multiplier), and gamma (power law). Takes
     * account of the autoContrast setting which attempts to set value
     * automatically to get image in range of display.
     *
     * @param value the ADC value
     * @return the gray value
     */
    protected float normalizeFramePixel(final float value) {
        if (contrastController != null) {
            return contrastController.normalizePixelGrayValue(value, maxADC);
        }

        // Return unchanged in absence of contrast controller.
        return value;
    }

    final protected float clip01(float value) {
        if (value < 0) {
            value = 0;
        } else if (value > 1) {
            value = 1;
        }

        return value;
    }

    public int getMaxADC() {
        return maxADC;
    }

    public void setMaxADC(final int max) {
        maxADC = max;
    }

    /**
     * Overrides default method to return the color mode gray value.
     *
     * @return the gray level of the rendered data; used to determine whether a
     * pixel needs to be drawn
     */
    @Override
    public float getGrayValue() {
        return colorMode.getBackgroundGrayLevel();
    }

    /**
     * Returns the current valid histogram of ADC sample values. New ADC values
     * are accumulated to another histogram and the histograms are swapped when
     * a new frame has finished being captured.
     *
     * @return the adcSampleValueHistogram
     */
    public SimpleHistogram getAdcSampleValueHistogram() {
        return currentHist;
    }

    public int getWidthInPixels() {
        return getWidth();
    }

    public int getHeightInPixels() {
        return getHeight();
    }

    /**
     * @return the annotateAlpha
     */
    public float getAnnotateAlpha() {
        return annotateAlpha;
    }

    /**
     * Sets the alpha of the annotation layer. This alpha determines the
     * transparency of the annotation.
     *
     * @param annotateAlpha the annotateAlpha to set
     * @see #setDisplayAnnotation(boolean)
     * @see #setAnnotateColorRGBA(int, int, float[]) and similar methods
     */
    public void setAnnotateAlpha(final float annotateAlpha) {
        this.annotateAlpha = annotateAlpha;
    }

    /**
     * Returns whether the annotation layer is displayed
     *
     * @return the displayAnnotation
     */
    public boolean isDisplayAnnotation() {
        return displayAnnotation;
    }

    /**
     * Sets whether the annotation layer is displayed.
     *
     * @param displayAnnotation the displayAnnotation to set
     */
    public void setDisplayAnnotation(final boolean displayAnnotation) {
        this.displayAnnotation = displayAnnotation;
    }

    /**
     * Sets whether an external renderer adds data to the array and resets it
     *
     * @param extRender
     */
    @Override
    public void setExternalRenderer(final boolean extRender) {
        externalRenderer = extRender;
        displayAnnotation = extRender;
    }

    /**
     * Some chip constructors create this renderer before {@code setBiasgen}, and
     * {@link #initializeGrayLevelFromColorMode()} runs from the constructor.
     */
    private DvsDisplayConfigInterface getDvsDisplayConfig() {
        if (chip == null) {
            return null;
        }
        Object biasgen = chip.getBiasgen();
        return (biasgen instanceof DvsDisplayConfigInterface) ? (DvsDisplayConfigInterface) biasgen : null;
    }

    public boolean isDisplayFrames() {
        DvsDisplayConfigInterface config = getDvsDisplayConfig();
        return config == null || config.isDisplayFrames(); // default true, same as DavisConfig
    }

    public boolean isDisplayEvents() {
        DvsDisplayConfigInterface config = getDvsDisplayConfig();
        return config == null || config.isDisplayEvents(); // default true, same as DavisConfig
    }

    public void setDisplayFrames(boolean yes) {
        framesRenderedSinceApsFrame = 0;
        DvsDisplayConfigInterface config = getDvsDisplayConfig();
        if (config != null) {
            config.setDisplayFrames(yes);
        }
        resetFrame(getGrayValue()); // add in case background changes
    }

    public void setDisplayEvents(boolean yes) {
        DvsDisplayConfigInterface config = getDvsDisplayConfig();
        if (config != null) {
            config.setDisplayEvents(yes);
        }
        resetFrame(getGrayValue()); // add in case background changes
    }

    /**
     * @return the contrastController
     */
    public DavisVideoContrastController getContrastController() {
        return contrastController;
    }

    /**
     * @param contrastController the contrastController to set
     */
    public void setContrastController(final DavisVideoContrastController contrastController) {
        this.contrastController = contrastController;
    }

    public boolean isUseAutoContrast() {
        return contrastController.isUseAutoContrast();
    }

    public void setUseAutoContrast(final boolean useAutoContrast) {
        contrastController.setUseAutoContrast(useAutoContrast);
    }

    public float getContrast() {
        return contrastController.getContrast();
    }

    public void setContrast(final float contrast) {
        contrastController.setContrast(contrast);
    }

    public float getBrightness() {
        return contrastController.getBrightness();
    }

    public void setBrightness(final float brightness) {
        contrastController.setBrightness(brightness);
    }

    public float getGamma() {
        return contrastController.getGamma();
    }

    public void setGamma(final float gamma) {
        contrastController.setGamma(gamma);
    }

    public void setAutoContrastTimeconstantMs(final float tauMs) {
        contrastController.setAutoContrastTimeconstantMs(tauMs);
    }

    @Override
    public void propertyChange(final PropertyChangeEvent pce) {
        if (AEInputStream.EVENT_REWOUND.equals(pce.getPropertyName())) {
            // The 3-D view drops its frame copies on rewind. Republish the
            // packet that is redrawn next, even if it is the same one.
            synchronized (this) {
                clearAnnouncedFrameEnds();
            }
        }
        super.propertyChange(pce); // To change body of generated methods, choose Tools | Templates.
        if (chip != null && chip.getBiasgen() != null) {
            chip.getBiasgen().getSupport().firePropertyChange(pce); // pass on events to chip configuration
        }
    }

    /**
     * Returns the timestamp of the pixel read out at the start of the frame
     * readout (not the exposure start)
     *
     * @return the timestampFrameStart
     */
    public int getTimestampFrameStart() {
        return timestampFrameStart;
    }

    /**
     * Returns the timestamp of the pixel read out at end of the frame (not the
     * exposure end)
     *
     * @return the timestampFrameEnd
     */
    public int getTimestampFrameEnd() {
        return timestampFrameEnd;
    }

    @Override
    public boolean isPacketLevelRenderSkipping() {
        return super.isPacketLevelRenderSkipping() && !isDisplayFrames();
    }

    private void adaptDvsDownsampling() {
        if (chip.getAeViewer() == null || chip.getAeViewer().isPaused()) {
            return;
        }
        final float averageFPS = chip.getAeViewer().getFrameRater().getAverageFPS();
        final float desiredFrameRate = chip.getAeViewer().getDesiredFrameRate();
        boolean skipMore = averageFPS < (int) (0.75f * desiredFrameRate);
        boolean skipLess = averageFPS > (int) (0.25f * desiredFrameRate);
        if (skipMore) {
            dvsDownsamplingValue = (Math.round(2 * dvsDownsamplingValue + 1));
            if (dvsDownsamplingValue > 5) {
                dvsDownsamplingValue = 5;
            }
        } else if (skipLess) {
            dvsDownsamplingValue = (int) (0.5f * dvsDownsamplingValue);
            if (dvsDownsamplingValue < 0) {
                dvsDownsamplingValue = 0;
            }
        }
//        System.out.println("downsampling "+dvsDownsamplingValue);
    }

}
