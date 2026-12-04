/*
 * Copyright (C) 2019 tobi.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston,
 * MA 02110-1301  USA
 */
package net.sf.jaer.eventprocessing.filter;

import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GLAutoDrawable;
import com.jogamp.opengl.util.gl2.GLUT;
import eu.seebetter.ini.chips.davis.CDAVIS;
import java.awt.Color;
import java.beans.PropertyChangeEvent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Random;
import net.sf.jaer.Preferred;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.PolarityEvent;
import net.sf.jaer.eventio.AEInputStream;
import net.sf.jaer.eventprocessing.EventFilter;
import net.sf.jaer.eventprocessing.EventFilter2D;
import net.sf.jaer.eventprocessing.FilterChain;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.graphics.FrameAnnotater;
import net.sf.jaer.util.DrawGL;
import net.sf.jaer.util.EngineeringFormat;
import net.sf.jaer.util.RemoteControlCommand;
import net.sf.jaer.util.RemoteControlled;
import net.sf.jaer.util.TobiLogger;

/**
 * Superclass for all noise filters
 *
 * @author tobi
 */
public abstract class AbstractNoiseFilter extends EventFilter2D implements FrameAnnotater, RemoteControlled {

    @Preferred
    protected boolean showFilteringStatistics = getBoolean("showFilteringStatistics", true);
    @Preferred
    private float showFilteringStatisticsFontSize = getFloat("showFilteringStatisticsFontSize", defaultShowFilteringStatisticsFontSize());
    /**
     * True after {@link #maybeFitStatisticsFontToChipWidth(String)} has
     * measured this instance against the current chip width (or skipped because
     * the user chose a size).
     */
    private boolean statisticsFontSizeChecked = false;
    /** True while {@link #maybeFitStatisticsFontToChipWidth(String)} is writing the auto-fit size (do not treat as a user choice). */
    private boolean statisticsFontFitting = false;
    private static final String PREF_STATS_FONT_AUTO = "showFilteringStatisticsFontSizeAuto";
    protected int totalEventCount = 0;
    protected int filteredOutEventCount = 0;
    /**
     * True when the current packet carries {@link SignalNoiseEvent}s that need
     * TP/TN/FP/FN classification. Set once per packet in {@link #filterPacket}
     * so the hot path avoids a per-event {@code instanceof} during normal
     * (non-NoiseTesterFilter) denoising.
     */
    protected boolean signalNoiseClassificationEnabled = false;
    /**
     * list of filtered out events
     */
    private ArrayList<BasicEvent> filteredOutEvents = new ArrayList(), filteredInEvents = new ArrayList();

    /**
     * Use to format number to engineering notation
     */
    protected EngineeringFormat eng = new EngineeringFormat();

    /**
     * Used by some filters that implement this option
     */
    @Preferred
    protected boolean filterHotPixels = getBoolean("filterHotPixels", true);
    /**
     * Map from noise filters to drawing positions of noise filtering statistics
     * annotations
     */
    static protected HashMap<Object, Integer> noiseStatDrawingMap = new HashMap();
    protected final int DEFAULT_TIMESTAMP = Integer.MIN_VALUE;
    protected int MAX_DT_US = 2000000;
    protected int MIN_DT_US = 10;

    /**
     * Correlation time in seconds
     */
    @Preferred
    protected float correlationTimeS = getFloat("correlationTimeS", 25e-3f);

    /**
     * Neighborhood radius in pixels
     */
    @Preferred
    protected int sigmaDistPixels = getInt("sigmaDistPixels", 1);

    /**
     * the amount to subsample x and y event location by in bit shifts when
     * writing to past event times map. This effectively increases the range of
     * support. E.g. setting subSamplingShift to 1 quadruples range because both
     * x and y are shifted right by one bit
     */
    @Preferred
    protected int subsampleBy = getInt("subsampleBy", 0);

    /**
     * Let the first event since reset through the filter even if not supported
     * by past events yet.
     */
    @Preferred
    protected boolean letFirstEventThrough = getBoolean("letFirstEventThrough", false);

    protected boolean antiCasualEnabled = getBoolean("antiCasualEnabled", false);

    /**
     * Automatic control of filter correlation time
     */
    protected NoiseFilterControl noiseFilterControl = null;

    protected final String TT_FILT_CONTROL = "1. Denoiser properties", TT_DISP = "2. Display", TT_ADAP = "3. Adaptive Filtering";

    /**
     * For all random generation
     */
    protected Random random = new Random();

    public AbstractNoiseFilter(AEChip chip) {
        super(chip);
        noiseFilterControl = new NoiseFilterControl(chip);
        FilterChain enclosedFilterChain = new FilterChain(chip);
        enclosedFilterChain.add(noiseFilterControl);
        setEnclosedFilterChain(enclosedFilterChain);

        setPropertyTooltip(TT_DISP, "showFilteringStatistics", "Annotates screen with percentage of filtered out events, if filter implements this count");
        setPropertyTooltip(TT_DISP, "showFilteringStatisticsFontSize", "Font size for statistics (chip pixels, fractional). On first use it is chosen to fit the chip width; change this to stop auto-sizing.");
        setPropertyTooltipBold(TT_FILT_CONTROL, "threshold", "Threshold for classifying event as signal event");
        setPropertyTooltip(TT_FILT_CONTROL, "correlationTimeS", "Correlation time for noise filters that use this parameter");
        String sigmaDistPixelsTooltip = "Neighborhood radisu in pixels to consider for event support";
        if (chip instanceof CDAVIS) {
            sigmaDistPixelsTooltip = "<html>" + sigmaDistPixelsTooltip
                    + "<p>For CDAVIS, min is 2 pixels to cover the 2x2-pixel CDAVIS DVS pixel pitch";
        }

        setPropertyTooltip(TT_FILT_CONTROL, "sigmaDistPixels", sigmaDistPixelsTooltip);
        setPropertyTooltip(TT_FILT_CONTROL, "filterHotPixels", "<html>Filter out hot pixels by not considering correlation with ourselves <br>(i.e. self-exclusion of correlation).<p>Makes no practical difference if polaritiesMustMatch is set, because shot noise events almost always are followed by the opposite polarity noise event.");
        setPropertyTooltip(TT_FILT_CONTROL, "subsampleBy", "Past events are spatially subsampled (address right shifted) by this many bits");
//        setPropertyTooltip(TT_ADAP, "adaptiveFilteringEnabled", "Controls whether filter is automatically adapted with NoiseFilterControl algorithm (if filter adopts it for controlling itself).");
        setPropertyTooltip(TT_FILT_CONTROL, "letFirstEventThrough", "After reset, lets first event through; if false, first event from each pixel is blocked");
        setPropertyTooltip(TT_FILT_CONTROL, "antiCasualEnabled", "<html>Enable sending previous events that were filtered out if later event shows they were actually correlated (depends on filter if supported).<p>Note that timestamp will not be correct; event will inherit timestamp of current event to keep event stream monotonic in time.");
        getSupport().addPropertyChangeListener(this);
//        getSupport().addPropertyChangeListener(AEInputStream.EVENT_REWOUND, this);
        // special check for CDAVIS to ensure sigmaDistPixels is at least 2, since DVS pixels have half the resolution of APS pixels
        if (chip instanceof CDAVIS && sigmaDistPixels < 2) {
            log.warning(String.format("Chip is CDAVIS, setting sigmaDistPixels to 2"));
            setSigmaDistPixels(2);
        }
    }

    /**
     * Use to filter out events. Also classifies {@link SignalNoiseEvent}s as
     * noise when {@link #signalNoiseClassificationEnabled} (NoiseTesterFilter).
     *
     * @param e
     */
    final protected void filterOut(BasicEvent e) {
        e.setFilteredOut(true);
        filteredOutEventCount++;
        if (signalNoiseClassificationEnabled) {
            ((SignalNoiseEvent) e).classifyNoise();
        }
    }

    /**
     * Use to filter in events. Also classifies {@link SignalNoiseEvent}s as
     * signal when {@link #signalNoiseClassificationEnabled} (NoiseTesterFilter).
     *
     * @param e
     */
    final protected void filterIn(BasicEvent e) {
        e.setFilteredOut(false);
        if (signalNoiseClassificationEnabled) {
            ((SignalNoiseEvent) e).classifySignal();
        }
    }

    /**
     * Subclasses should call this before filtering to clear the
     * filteredOutEventCount and filteredOutEvents
     *
     * @param in
     * @return
     */
    @Override
    public EventPacket<? extends BasicEvent> filterPacket(EventPacket<? extends BasicEvent> in) {
        resetCountsAndNegativeEvents();
        // Enable TP/TN classification only for SignalNoisePacket / SignalNoiseEvent streams
        // (NoiseTesterFilter). Keeps normal DVS denoising free of per-event instanceof.
        signalNoiseClassificationEnabled = (in instanceof SignalNoisePacket)
                || (in != null && in.getEventPrototype() instanceof SignalNoiseEvent);
        in = getEnclosedFilterChain().filterPacket(in);  // TODO sublasses might not do adaptive denoising if super.filterPacket() is not called in them
        return in;
    }

    protected void resetCountsAndNegativeEvents() {
        // Lists are legacy API (getNegativeEvents/getPositiveEvents); they are no longer
        // populated in filterIn/filterOut. Avoid clear() work unless non-empty.
        if (!filteredOutEvents.isEmpty()) {
            filteredOutEvents.clear();
        }
        if (!filteredInEvents.isEmpty()) {
            filteredInEvents.clear();
        }
        filteredOutEventCount = 0;
        totalEventCount = 0;
    }

    @Override
    public void resetFilter() {
        getNoiseFilterControl().resetFilter();
    }

    /**
     * Approximate SansSerif advance in chip pixels per font-size unit for mixed
     * ASCII. Used when GL measurement is not available yet.
     */
    private static final float STATS_FONT_CHAR_ADVANCE = 0.55f;
    /**
     * Typical overlay length ({@link #infoString()} plus {@code filtered out %xx.x}).
     */
    private static final int STATS_OVERLAY_CHARS = 90;

    /**
     * Heuristic font size so a typical statistics line fills the chip width.
     * First annotate then measures the real string with
     * {@link DrawGL#fontSizeToFitWidth}.
     */
    protected float defaultShowFilteringStatisticsFontSize() {
        int sizeX = (chip != null) ? chip.getSizeX() : 0;
        if (sizeX <= 0) {
            return 9f;
        }
        float fs = (sizeX * 0.96f) / (STATS_OVERLAY_CHARS * STATS_FONT_CHAR_ADVANCE);
        return Math.max(DrawGL.MIN_FONT_SIZE, Math.min(fs, 48f));
    }

    /**
     * Pick a font that fills the chip width. Runs while the auto flag is set
     * (first use, or after Defaults). A user change of
     * {@code showFilteringStatisticsFontSize} clears the auto flag.
     *
     * @param s overlay line to fit
     */
    private void maybeFitStatisticsFontToChipWidth(String s) {
        if (statisticsFontSizeChecked) {
            return;
        }
        if (!getBoolean(PREF_STATS_FONT_AUTO, true)) {
            statisticsFontSizeChecked = true;
            return;
        }
        int sizeX = (chip != null) ? chip.getSizeX() : 0;
        if (sizeX <= 0 || s == null || s.isEmpty()) {
            return;
        }
        try {
            float start = Math.max(Math.max(24f, sizeX / 4f), showFilteringStatisticsFontSize);
            float fitted = DrawGL.fontSizeToFitWidth(start, new String[]{s}, sizeX * 0.99f);
            statisticsFontFitting = true;
            try {
                setShowFilteringStatisticsFontSize(fitted);
                putBoolean(PREF_STATS_FONT_AUTO, true);
            } finally {
                statisticsFontFitting = false;
            }
            statisticsFontSizeChecked = true;
        } catch (RuntimeException e) {
            // TextRenderer needs a current GL context; retry next frame
        }
    }

    @Override
    public void initFilter() {
        if (!isPreferenceStored("showFilteringStatisticsFontSize")) {
            showFilteringStatisticsFontSize = defaultShowFilteringStatisticsFontSize();
            statisticsFontSizeChecked = false;
        } else {
            showFilteringStatisticsFontSize = getFloat("showFilteringStatisticsFontSize", defaultShowFilteringStatisticsFontSize());
            statisticsFontSizeChecked = false;
        }
    }

    @Override
    public synchronized void setFilterEnabled(boolean yes) {
        super.setFilterEnabled(yes);
    }

    /**
     * By default empty method (which logs warning if called) that initializes
     * filter to produce proper statistics for noise filtering by filling past
     * events history with past events according to Poisson times of noise
     * events
     *
     * @param noiseRateHz rate in Hz
     * @param lastTimestampUs the last timestamp; waiting times are created
     * before this time
     */
    public void initializeLastTimesMapForNoiseRate(float noiseRateHz, int lastTimestampUs) {
        log.warning("initializeLastTimesMapForNoiseRate() method should be implemented for this filter " + this.getClass().getSimpleName() + " to produce correct statistics after reset");
    }

    protected static void fill2dTimestampAndPolarityImagesWithNoiseEvents(float noiseRateHz, int lastTimestampUs, int[][] timestampImage, byte[][] polarityImage) {
        Random random = new Random();
        if (timestampImage != null) {
            final double noiseIntvlS = 1 / noiseRateHz;
            for (final int[] arrayRow : timestampImage) {
                for (int i = 0; i < arrayRow.length; i++) {
                    final double p = random.nextDouble();
                    final double t = -noiseIntvlS * Math.log(1 - p);
                    final int tUs = (int) (1000000 * t);
                    arrayRow[i] = lastTimestampUs - tUs;
                }
            }
        }
        if (polarityImage != null) {
            for (final byte[] arrayRow : polarityImage) {
                for (int i = 0; i < arrayRow.length; i++) {
                    final boolean b = random.nextBoolean();
                    arrayRow[i] = b ? (byte) 1 : (byte) -1;
                }
            }
        }
    }

    /**
     * @return the showFilteringStatistics
     */
    public boolean isShowFilteringStatistics() {
        return showFilteringStatistics;
    }

    /**
     * @param showFilteringStatistics the showFilteringStatistics to set
     */
    public void setShowFilteringStatistics(boolean showFilteringStatistics) {
        this.showFilteringStatistics = showFilteringStatistics;
        putBoolean("showFilteringStatistics", showFilteringStatistics);
    }

    @Override
    public void annotate(GLAutoDrawable drawable) {
        if (!showFilteringStatistics) {
            return;
        }
        GL2 gl = drawable.getGL().getGL2();
        gl.glPushMatrix();
//        final GLUT glut = new GLUT();
        gl.glColor3f(.2f, .2f, .8f); // must set color before raster position (raster position is like glVertex)
//        gl.glRasterPos3f(0, getAnnotationRasterYPosition(), 0);
        final float filteredOutPercent = 100 * (float) filteredOutEventCount / totalEventCount;
        String info = infoString();
        // Probe uses a full-width percent so first-packet NaN/short values do not pick an oversized font.
        maybeFitStatisticsFontToChipWidth(String.format("%s: filtered out %%%6.1f", info, 99.9f));
        String s = String.format("%s: filtered out %%%6.1f",
                info,
                filteredOutPercent);
        DrawGL.drawString(getShowFilteringStatisticsFontSize(), 0, getAnnotationRasterYPosition(), 0, Color.white, s);
        gl.glPopMatrix();

        noiseFilterControl.annotate(drawable);
    }

    protected int getAnnotationRasterYPosition() {
        // find a y posiiton not used yet for us
        String key = this.getClass().getSimpleName();
        return getAnnotationRasterYPosition(key);
    }

    protected int getAnnotationRasterYPosition(Object key) {
        // find a y posiiton not used yet for us
        if (noiseStatDrawingMap.get(key) != null) {
            return noiseStatDrawingMap.get(key);
        }

        float dy = Math.max(12f, getShowFilteringStatisticsFontSize() + 4f);
        int statisticsDrawingPosition = 10;
        for (int y : noiseStatDrawingMap.values()) {
            statisticsDrawingPosition += Math.round(dy);
        }
        noiseStatDrawingMap.put(key, statisticsDrawingPosition);
        return statisticsDrawingPosition;
    }

    private String USAGE = "Need at least 2 arguments: noisefilter <command> <args>\nCommands are: specific to the filter\n";

    public String processRemoteControlCommand(RemoteControlCommand command, String input) {
        String[] tok = input.split("\\s", 3);
        if (tok.length < 2) {
            return USAGE;
        }

        log.info("Received Command:" + input);
        return USAGE;
    }

    public String setParameters(RemoteControlCommand command, String input) {
        String[] tok = input.split("\\s", 3);
        if (tok.length < 2) {
            return USAGE;
        }

        return USAGE;
    }

    /**
     * Sets the noise filter correlation time. Empty method that can be
     * overridden
     *
     * @param dtS time in seconds
     */
    public void setCorrelationTimeS(float dtS) {
        float old = this.correlationTimeS;
        if (dtS > 1e-6f * MAX_DT_US) {
            dtS = 1e-6f * MAX_DT_US;
        } else if (dtS < 1e-6f * MIN_DT_US) {
            dtS = 1e-6f * MIN_DT_US;
        }
        this.correlationTimeS = dtS;
        putFloat("correlationTimeS", correlationTimeS);
        getSupport().firePropertyChange("correlationTimeS", old, this.correlationTimeS);

    }

    /**
     * Neighborhood radius in pixels
     *
     * @return the sigmaDistPixels
     */
    public int getSigmaDistPixels() {
        return this.sigmaDistPixels;
    }

    /**
     * Neighborhood radius in pixels
     *
     * @param sigmaDistPixels the sigmaDistPixels to set
     */
    public void setSigmaDistPixels(int sigmaDistPixels) {
        int old = this.sigmaDistPixels;
        int min = (chip instanceof CDAVIS ? 2 : 1); // tobi added for CDAVIS since DVS pitch is half of full pitch
        if (sigmaDistPixels < min) {
            sigmaDistPixels = min;
        } else if (sigmaDistPixels > 15) {
            sigmaDistPixels = 15;
        }
        this.sigmaDistPixels = sigmaDistPixels;
        putInt("sigmaDistPixels", sigmaDistPixels);
        getSupport().firePropertyChange("sigmaDistPixels", old, this.sigmaDistPixels);
    }

    public float getCorrelationTimeS() {
        return this.correlationTimeS;
    }

    public float getMinCorrelationTimeS() {
        return MIN_DT_US * 1e-6f;
    }

    public float getMaxCorrelationTimeS() {
        return 0.3f;
    }

    public int getSubsampleBy() {
        return subsampleBy;
    }

    /**
     * Sets the number of bits to subsample by when storing events into the map
     * of past events. Increasing this value will increase the number of events
     * that pass through and will also allow passing events from small sources
     * that do not stimulate every pixel.
     *
     * @param subsampleBy the number of bits, 0 means no subsampling, 1 means
     * cut event time map resolution by a factor of two in x and in y
     */
    public void setSubsampleBy(int subsampleBy) {
        int old = this.getSubsampleBy();
        if (subsampleBy < 0) {
            subsampleBy = 0;
        } else if (subsampleBy > 4) {
            subsampleBy = 4;
        }
        this.subsampleBy = subsampleBy;
        putInt("subsampleBy", subsampleBy);
        resetFilter();
        getSupport().firePropertyChange("subsampleBy", old, this.subsampleBy);
    }

    /**
     * @return the letFirstEventThrough
     */
    public boolean isLetFirstEventThrough() {
        return letFirstEventThrough;
    }

    /**
     * @param letFirstEventThrough the letFirstEventThrough to set
     */
    public void setLetFirstEventThrough(boolean letFirstEventThrough) {
        boolean old = this.letFirstEventThrough;
        this.letFirstEventThrough = letFirstEventThrough;
        putBoolean("letFirstEventThrough", letFirstEventThrough);
        getSupport().firePropertyChange("letFirstEventThrough", old, this.letFirstEventThrough);
    }

    /**
     * @return the filteredOutEvents
     */
    public ArrayList<BasicEvent> getNegativeEvents() {
        return filteredOutEvents;
    }

    public ArrayList<BasicEvent> getPositiveEvents() {
        return filteredInEvents;
    }

    /**
     * @return the filterHotPixels
     */
    public boolean isFilterHotPixels() {
        return filterHotPixels;
    }

    /**
     * @param filterHotPixels the filterHotPixels to set
     */
    public void setFilterHotPixels(boolean filterHotPixels) {
        boolean old = this.filterHotPixels;
        this.filterHotPixels = filterHotPixels;
        putBoolean("filterHotPixels", filterHotPixels);
        getSupport().firePropertyChange("filterHotPixels", old, this.filterHotPixels);
    }

    /**
     * Returns short info string with key control parameters and short name.
     * Subclasses should override.
     *
     * @return the info string
     */
    public String infoString() {
        int nnbsize = sigmaDistPixels * 2 + 1;
        String s = String.format("%s: dT=%ss, sigma=%dpx (%dx%d) subSamp=%d", camelCaseClassname(),
                eng.format(correlationTimeS),
                sigmaDistPixels, nnbsize, nnbsize,
                subsampleBy);
        return s;
    }

    protected String camelCaseClassname() {
        String s = getClass().getSimpleName();
        s = s.replaceAll("[a-z]", "");
        return s;
    }

//    public boolean isAdaptiveFilteringEnabled() {
//        return noiseFilterControl.isAdaptiveFilteringEnabled();
//    }
//
//    public void setAdaptiveFilteringEnabled(boolean adaptiveFilteringEnabled) {
//        boolean old = noiseFilterControl.isAdaptiveFilteringEnabled();
//        noiseFilterControl.setAdaptiveFilteringEnabled(adaptiveFilteringEnabled);
//        getSupport().firePropertyChange("adaptiveFilteringEnabled", old, adaptiveFilteringEnabled);
//    }
    @Override
    public void propertyChange(PropertyChangeEvent evt) {
        super.propertyChange(evt); //To change body of generated methods, choose Tools | Templates.
        switch (evt.getPropertyName()) {
            case AEInputStream.EVENT_REWOUND:
            case AEInputStream.EVENT_WRAPPED_TIME:
                resetFilter();
                break;
            case AEViewer.EVENT_CHIP:
                resetFilter();
                statisticsFontSizeChecked = false;
                break;
            case "sigmaDistPixels":
                setSigmaDistPixels((int) evt.getNewValue());
                break;
            case "correlationTimeS":
                setCorrelationTimeS((float) evt.getNewValue());
                break;
            case "subsampleBy":
                setSubsampleBy((int) evt.getNewValue());
                break;
            case "adaptiveFilteringEnabled":
                noiseFilterControl.setAdaptiveFilteringEnabled((boolean) evt.getNewValue());
                break;
            case "filterHotPixels":
                setFilterHotPixels((boolean) evt.getNewValue());
                break;
            case "letFirstEventThrough":
                setLetFirstEventThrough((boolean) evt.getNewValue());
                break;
            case "antiCasualEnabled":
                setAntiCasualEnabled((boolean) evt.getNewValue());
                break;
        }
    }

    protected int getNumNeighbors() {
        int n = 2 * sigmaDistPixels + 1;
        int n2 = n * n - 1;
        return n2;
    }

    /**
     * Computes iteration range for neighborhood
     */
    public class NnbRange {

        int x0, x1, y0, y1;

        public NnbRange() {
        }

        /**
         * Computes range, fills in the fields
         *
         * @param x event location
         * @param y
         * @param ssx subsampling array size
         * @param ssy
         */
        void compute(final int x, final int y, final int ssx, final int ssy) {
            final int d = sigmaDistPixels;
            x0 = x < d ? 0 : x - d;
            y0 = y < d ? 0 : y - d;
            x1 = x >= ssx - d ? ssx - d : x + d;
            y1 = y >= ssy - d ? ssy - d : y + d;
        }
    }

    /**
     * @return the noiseFilterControl
     */
    public NoiseFilterControl getNoiseFilterControl() {
        return noiseFilterControl;
    }

    /**
     * @param noiseFilterControl the noiseFilterControl to set
     */
    public void setNoiseFilterControl(NoiseFilterControl noiseFilterControl) {
        this.noiseFilterControl = noiseFilterControl;
    }

    // not used in control
    /**
     * @return the antiCasualEnabled
     */
    public boolean isAntiCasualEnabled() {
        return antiCasualEnabled;
    }

    /**
     * @param antiCasualEnabled the antiCasualEnabled to set
     */
    public void setAntiCasualEnabled(boolean antiCasualEnabled) {
        boolean old = this.antiCasualEnabled;
        this.antiCasualEnabled = antiCasualEnabled;
        putBoolean("antiCasualEnabled", antiCasualEnabled);
        getSupport().firePropertyChange("antiCasualEnabled", old, this.antiCasualEnabled);
    }

//    /**
//     * Exclude a property from Introspector to hide it from GUI. Use this for
//     * example to hide the "correlationTimeS" property for noise filters that do
//     * not use it.
//     *
//     * @param property the property name.
//     */
//    protected void hideProperty(String property) {
//       beanInfo.hideProperty(property);
//    }
    protected void removeNoiseFilterControl() {
        if (getEnclosedFilterChain() == null) {
            return;
        }
        EventFilter nfc = null;
        for (EventFilter f : getEnclosedFilterChain()) {
            if (f instanceof NoiseFilterControl) {
                nfc = f;
            }
        }
        if (nfc != null) {
            getEnclosedFilterChain().remove(nfc);
        }
    }

    /**
     * @return the showFilteringStatisticsFontSize
     */
    public float getShowFilteringStatisticsFontSize() {
        return showFilteringStatisticsFontSize;
    }

    /**
     * @param showFilteringStatisticsFontSize the
     * showFilteringStatisticsFontSize to set
     */
    public void setShowFilteringStatisticsFontSize(float showFilteringStatisticsFontSize) {
        float old = this.showFilteringStatisticsFontSize;
        if (showFilteringStatisticsFontSize < DrawGL.MIN_FONT_SIZE) {
            showFilteringStatisticsFontSize = DrawGL.MIN_FONT_SIZE;
        }
        this.showFilteringStatisticsFontSize = showFilteringStatisticsFontSize;
        putFloat("showFilteringStatisticsFontSize", showFilteringStatisticsFontSize);
        if (!statisticsFontFitting) {
            putBoolean(PREF_STATS_FONT_AUTO, false);
            statisticsFontSizeChecked = true;
        }
        getSupport().firePropertyChange("showFilteringStatisticsFontSize", old, this.showFilteringStatisticsFontSize);
    }

    /**
     * Implements the AbstractNoiseFilter control of the correlation time
     * control of BA denoising entropy reduction
     *
     * @author tobid, Jan 2020
     */
    public class NoiseFilterControl extends EventFilter2D {

        private int activityBinDimBits = getInt("activityBinDimBits", 4);
        private int[][] activityHistInput, activityHistFiltered;
        private int binDim, nBinsX, nBinsY, nBinsTotal;
        private float entropyInput = 0, entropyFiltered = 0;
        private float entropyReduction;
        @Preferred
        private boolean adaptiveFilteringEnabled = getBoolean("adaptiveFilteringEnabled", false);
        private float entropyReductionHighLimit = getFloat("entropyReductionHighLimit", 1f);
        private float entropyReductionLowLimit = getFloat("entropyReductionLowLimit", .5f);
        @Preferred
        private float dtChangeFraction = getFloat("dtChangeFraction", 0.05f);
        private TobiLogger tobiLogger = null;
        private final float LOG2_FACTOR = (float) (1 / Math.log(2));
        @Preferred
        private float controlIntervalS = getFloat("controlIntervalS", 0.1f);
        private int lastControlActionTimestamp = Integer.MIN_VALUE, nextControlActionTimestep = lastControlActionTimestamp + (int) (1e6f * controlIntervalS), lastInputPacketTimestamp = Integer.MIN_VALUE;
        private boolean performControlOnNextPacket = false; // flag marked true when input packet last timestep is past the lastControlActionTimestamp

        public NoiseFilterControl(AEChip chip) {
            super(chip);
            setPropertyTooltip(TT_ADAP, "adaptiveFilteringEnabled", "enables adaptive control of dt to achieve a target entropy reduction between two limits");
            setPropertyTooltip(TT_ADAP, "entropyReductionLowLimit", "if entropy reduction from filtering is below this limit, decrease dt");
            setPropertyTooltip(TT_ADAP, "entropyReductionHighLimit", "if entropy reduction from filtering is above this limit, increase dt");
            setPropertyTooltip(TT_ADAP, "dtChangeFraction", "fraction by which correlation time (dt) is increased/decreased per packet if entropyReduction is too low/high");
            setPropertyTooltip(TT_ADAP, "controlIntervalS", "minimum time interval in seconds between control actions (min for efficiency; control is only performed at most once per event packet)");
            setPropertyTooltip(TT_DISP, "showFilteringStatistics", "annotate display with statistics");
            setPropertyTooltip(TT_ADAP, "activityBinDimBits", "2^this is the size of rectangular blocks that histogram event activity for measuring entropy (structure) to evaluate effectiveness of filtering");
            setPropertyTooltip(TT_DISP, "LogControl", "write CSV with control data");
        }

        /**
         * Should call this on each event before denoising.
         *
         * @param e
         */
        private void processInputEvent(BasicEvent e) {
            if (!adaptiveFilteringEnabled) {
                return;
            }
            activityHistInput[e.x >> activityBinDimBits][e.y >> activityBinDimBits]++;
        }

        /**
         * Call on each event after denoising
         *
         * @param e
         */
        private void processOutputEvent(BasicEvent e) {
            if (!adaptiveFilteringEnabled) {
                return;
            }
            activityHistFiltered[e.x >> activityBinDimBits][e.y >> activityBinDimBits]++;
        }

        /**
         * Will automatically be called BEFORE the noise filter processes the
         * packet
         *
         * @param in
         * @return same packet
         */
        @Override
        public EventPacket<? extends BasicEvent> filterPacket(EventPacket<? extends BasicEvent> in) {
            if (in == null || in.isEmpty()) {
                return in;
            }
            if (!adaptiveFilteringEnabled) {
                return in;
            }
            for (BasicEvent e : in) {
                processInputEvent(e); // fill activity histograms of before denoising
            }
            lastInputPacketTimestamp = in.getLastTimestamp(); // save it because filtered packet might not have it

            if (lastInputPacketTimestamp > nextControlActionTimestep) {
                performControlOnNextPacket = true;
                nextControlActionTimestep = lastControlActionTimestamp + (int) (1e6f * controlIntervalS);
            } else {
                performControlOnNextPacket = false;
            }

            return in;
        }

        protected void maybePerformControl(EventPacket<? extends BasicEvent> in) {
            if (!adaptiveFilteringEnabled) {
                return;
            }
            for (BasicEvent e : in) {
                processOutputEvent(e); // record activity into after-denoising histgram
            }

            if (!performControlOnNextPacket) {
                return;
            }

            // compute entropies of activities in input and filtered activity histograms
            int sumInput = 0;
            for (int[] i : activityHistInput) {
                for (int ii : i) {
                    sumInput += ii;
                }
            }
            int sumFiltered = 0;
            for (int[] i : activityHistFiltered) {
                for (int ii : i) {
                    sumFiltered += ii;
                }
            }
            entropyInput = 0;
            if (sumInput > 0) {
                for (int[] i : activityHistInput) {
                    for (int ii : i) {
                        final float p = (float) ii / sumInput;
                        if (p > 0) {
                            entropyInput += p * (float) Math.log(p);
                        }
                    }
                }
            }
            entropyFiltered = 0;
            if (sumFiltered > 0) {
                for (int[] i : activityHistFiltered) {
                    for (int ii : i) {
                        final float p = (float) ii / sumFiltered;
                        if (p > 0) {
                            entropyFiltered += p * (float) Math.log(p);
                        }
                    }
                }
            }
            entropyFiltered = -LOG2_FACTOR * entropyFiltered;
            entropyInput = -LOG2_FACTOR * entropyInput;
            entropyReduction = entropyInput - entropyFiltered;
            float olddt = getCorrelationTimeS();
            if (entropyReduction > entropyReductionHighLimit) {
                float newdt = (olddt * (1 + dtChangeFraction));
                setCorrelationTimeS(newdt); // increase dt to force less correlation
                log.info(String.format("entropy reduced too much, increased dt from %ss to %ss", eng.format(olddt), eng.format(newdt)));
            } else if (entropyReduction < entropyReductionLowLimit) {
                float newdt = (olddt * (1 - dtChangeFraction));
                setCorrelationTimeS(newdt); // decrease dt to force more correlation
                log.info(String.format("entropy not reduced enough, decreased dt from %ss to %ss", eng.format(olddt), eng.format(newdt)));
            }
            if (tobiLogger != null && tobiLogger.isEnabled()) { // record control action for paper experiments
                float syntheticNoiseRateHzPerPixel = Float.NaN;
                if (getEnclosingFilter() != null && getEnclosingFilter() instanceof NoiseTesterFilter) {
                    NoiseTesterFilter ntf = (NoiseTesterFilter) getEnclosingFilter();
                    syntheticNoiseRateHzPerPixel = ntf.getLeakNoiseRateHz() + ntf.getShotNoiseRateHz();
                }
                String s = String.format("%d,%f,%f,%f,%f,%f,%f,%g,%g", in.getLastTimestamp(), syntheticNoiseRateHzPerPixel, entropyReductionLowLimit, entropyReductionHighLimit, entropyInput, entropyFiltered, entropyReduction, olddt, getCorrelationTimeS());
                tobiLogger.log(s);
            }
            lastControlActionTimestamp = lastInputPacketTimestamp;
            nextControlActionTimestep = lastControlActionTimestamp + (int) (1e6f * controlIntervalS);
            resetActivityHistograms();

        }

        public void annotate(GLAutoDrawable drawable) {
            if (!showFilteringStatistics || !adaptiveFilteringEnabled) {
                return;
            }
            GL2 gl = drawable.getGL().getGL2();
            gl.glPushMatrix();
            final GLUT glut = new GLUT();
            gl.glColor3f(.2f, .2f, .8f); // must set color before raster position (raster position is like glVertex)
            gl.glRasterPos3f(0, getAnnotationRasterYPosition("NoiseFilterControl"), 0);
            final float filteredOutPercent = 100 * (float) filteredOutEventCount / totalEventCount;
            String s = null;
            s = String.format("%s: dt=%.1fms filOut=%%%.1f entropy bef/aft/reduc=%.1f/%.1f/%.1f",
                    infoString(), getCorrelationTimeS() * 1e-3f, filteredOutPercent, entropyInput, entropyFiltered, entropyReduction);
            glut.glutBitmapString(GLUT.BITMAP_HELVETICA_18, s);
            gl.glPopMatrix();
        }

        private void resetActivityHistograms() {
            if (!adaptiveFilteringEnabled) {
                return;
            }
            for (int[] i : activityHistInput) {
                Arrays.fill(i, 0);
            }
            for (int[] i : activityHistFiltered) {
                Arrays.fill(i, 0);
            }
        }

        /**
         * @return the activityBinDimBits
         */
        public int getActivityBinDimBits() {
            return activityBinDimBits;
        }

        /**
         * @param activityBinDimBits the activityBinDimBits to set
         */
        synchronized public void setActivityBinDimBits(int activityBinDimBits) {
            int old = this.activityBinDimBits;
            this.activityBinDimBits = activityBinDimBits;
            if (old != activityBinDimBits) {
                initFilter();
            }
            putInt("activityBinDimBits", activityBinDimBits);
        }

        /**
         * @return the adaptiveFilteringEnabled
         */
        public boolean isAdaptiveFilteringEnabled() {
            return adaptiveFilteringEnabled;
        }

        /**
         * @param adaptiveFilteringEnabled the adaptiveFilteringEnabled to set
         */
        public void setAdaptiveFilteringEnabled(boolean adaptiveFilteringEnabled) {
            this.adaptiveFilteringEnabled = adaptiveFilteringEnabled;
            putBoolean("adaptiveFilteringEnabled", adaptiveFilteringEnabled);
        }

        /**
         * @return the entropyReductionHighLimit
         */
        public float getEntropyReductionHighLimit() {
            return entropyReductionHighLimit;
        }

        /**
         * @param entropyReductionHighLimit the entropyReductionHighLimit to set
         */
        public void setEntropyReductionHighLimit(float entropyReductionHighLimit) {
            if (entropyReductionHighLimit < entropyReductionLowLimit) {
                entropyReductionHighLimit = entropyReductionLowLimit;
            }
            this.entropyReductionHighLimit = entropyReductionHighLimit;
            putFloat("entropyReductionHighLimit", entropyReductionHighLimit);
        }

        /**
         * @return the entropyReductionLowLimit
         */
        public float getEntropyReductionLowLimit() {
            return entropyReductionLowLimit;
        }

        /**
         * @param entropyReductionLowLimit the entropyReductionLowLimit to set
         */
        public void setEntropyReductionLowLimit(float entropyReductionLowLimit) {
            if (entropyReductionLowLimit > entropyReductionHighLimit) {
                entropyReductionLowLimit = entropyReductionHighLimit;
            }
            this.entropyReductionLowLimit = entropyReductionLowLimit;
            putFloat("entropyReductionLowLimit", entropyReductionLowLimit);
        }

        /**
         * @return the dtChangeFraction
         */
        public float getDtChangeFraction() {
            return dtChangeFraction;
        }

        /**
         * @param dtChangeFraction the dtChangeFraction to set
         */
        public void setDtChangeFraction(float dtChangeFraction) {
            this.dtChangeFraction = dtChangeFraction;
            putFloat("dtChangeFraction", dtChangeFraction);
        }

        @Override
        public void resetFilter() {
            lastControlActionTimestamp = Integer.MIN_VALUE;
            lastInputPacketTimestamp = Integer.MIN_VALUE;
            nextControlActionTimestep = lastControlActionTimestamp + (int) (1e6f * controlIntervalS);
        }

        @Override
        public void initFilter() {
            binDim = 1 << activityBinDimBits;
            nBinsX = chip.getSizeX() / binDim;
            nBinsY = chip.getSizeY() / binDim;
            nBinsTotal = nBinsX * nBinsY;
            activityHistInput = new int[nBinsX + 1][nBinsY + 1];
            activityHistFiltered = new int[nBinsX + 1][nBinsY + 1];
        }

        /**
         * @return the controlIntervalS
         */
        public float getControlIntervalS() {
            return controlIntervalS;
        }

        /**
         * @param controlIntervalS the controlIntervalS to set
         */
        public void setControlIntervalS(float controlIntervalS) {
            this.controlIntervalS = controlIntervalS;
            putFloat("controlIntervalS", controlIntervalS);
            nextControlActionTimestep = lastControlActionTimestamp + (int) (1e6f * controlIntervalS);
        }

        // to record control actions for adaptive dT
        public void doToggleOnLogControl() {
            if (tobiLogger != null) {
                tobiLogger.setEnabled(false);
                tobiLogger.setEnabled(true);
            } else {
                tobiLogger = new TobiLogger("NoiseFilterControl-log.csv", "NoiseFilterControl control logging");
                tobiLogger.setColumnHeaderLine("timeMs,lastTimestamp,syntheticNoiseRateHzPerPixel,entropyReductionLowLimit,entropyReductionHighLimit,entropyInput,entropyFiltered,entropyReduction,newdt");
                tobiLogger.setEnabled(true);
            }
        }

        public void doToggleOffLogControl() {
            if (tobiLogger != null) {
                tobiLogger.setEnabled(false);
            }
        }

    } // NoiseFilterControl

//    /** Return the classification threshold, typically the correlation time. By default this is getCorrelationTimeS
//     */
//    public float getThreshold(){
//        return getCorrelationTimeS();
//    }
//    /** Sets the classification threshold, by default setCorrelationTimeS(float s)
//     * 
//     * @param threshold
//     * @return 
//     */
//    public void setThreshold(float threshold){
//        setCorrelationTimeS(threshold);
//    }
//    /** Returns units of threshold
//     * 
//     * @return 
//     */
//    public String getThresholdUnits(){
//        return "s";
//    }
//    public float getMaxThreshold(){
//        return getMaxCorrelationTimeS();
//    }
//    public float getMinThreshold(){
//        return getMinCorrelationTimeS();
//    }
}
