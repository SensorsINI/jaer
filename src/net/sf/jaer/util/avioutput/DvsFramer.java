/* 
 * Copyright (C) 2017 Tobi.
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
package net.sf.jaer.util.avioutput;

import java.awt.Dimension;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.logging.Logger;
import javax.swing.BoxLayout;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.event.ApsDvsEvent;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.event.EventPacket;

import net.sf.jaer.event.PolarityEvent;
import net.sf.jaer.event.PolarityEvent.Polarity;
import net.sf.jaer.eventprocessing.EventFilter2D;
import net.sf.jaer.eventprocessing.FilterChain;
import net.sf.jaer.eventprocessing.filter.AreaEventCountExposer;
import net.sf.jaer.graphics.ImageDisplay;
import net.sf.jaer.util.filter.LowpassFilter;

/**
 * Abstract class for subsampling DVS input ON and OFF events to "frames"
 *
 * The concrete subclasses either sample to a single frame or multiple regions
 * of interest frames.
 *
 * The DVSFrame is a grayscale 2D histogram. By subsampling (accumulation) of
 * events it performs much better than downsampling the sparse DVS output. The
 * output of the subsampler is available as a float array that is scaled by the
 * color scale for each event (with sign for ON and OFF events) and clipped to
 * 0-1 range.
 *
 * When DVS frame is accumulated to full exposure (dvsEventsPerFrame), the frame
 * is normalized, and a PropertyChangeEvent EVENT_NEW_FRAME_AVAILABLE is
 * generated and listeners should respond by processing the frame. The frame is
 * reset automatically the next time an new event is then added to it.
 *
 * @author tobi
 * @see #addEvent(net.sf.jaer.event.PolarityEvent)
 * @see #EVENT_NEW_FRAME_AVAILABLE
 *
 */
abstract public class DvsFramer extends EventFilter2D {

    protected static Logger log = Logger.getLogger("net.sf.jaer");
    /**
     * PropertyChangeEvent that is fired when a new DVS frame is available.
     *
     * @see #addEvent(net.sf.jaer.event.PolarityEvent)
     */
    public static final String EVENT_NEW_FRAME_AVAILABLE = "EVENT_NEW_FRAME_AVAILABLE";
    public final float GRAY_LEVEL = 0.5f;
    protected boolean rectifyPolarities = getBoolean("rectifyPolarities", true); // true by default to make RoShamBo CNN work properly out of the box
    protected volatile int dvsEventsPerFrame = getInt("dvsEventsPerFrame", 2000);
    private volatile int timeDurationUsPerFrame = getInt("timeDurationUsPerFrame", 10000);
    protected int dvsGrayScale = getInt("dvsGrayScale", 100); // 1/dvsColorScale is amount each event color the timeslice in subsampled timeslice input
    private boolean normalizeFrame = getBoolean("normalizeFrame", true);
    protected float dvsGrayScaleRecip;
    protected int warningsBadEvent = 0;

    public enum TimeSliceMethod {
        EventCount, TimeIntervalUs, AreaEvent
    }

    private volatile TimeSliceMethod timeSliceMethod = null; // init in construction with try catch
    protected AreaEventCountExposer areaEventCountExposer;

    /**
     * Global flag to show that the entire DvsFramer has been cleared
     */
    protected boolean cleared = true;
    protected int lastIntervalUs = 0;
    protected LowpassFilter frameIntervalFilter = new LowpassFilter(1000);
    protected int startTimestamp = 0;

    private boolean showFrames = getBoolean("showFrames", false);
    /**
     * When false (default), the preview window draws only the last DVS frame
     * completed in a packet. When true, every completed frame is painted.
     */
    private boolean renderAllDvsFrames = getBoolean("renderAllDvsFrames", false);
    private JFrame activationsFrame = null;
    private ImageDisplay imageDisplay;
    private float[] pendingPreviewPixmap;
    private int pendingPreviewWidth;
    private int pendingPreviewHeight;
    private boolean previewFlushScheduled;
    private final ArrayDeque<PreviewPixmap> previewQueue = new ArrayDeque<>();
    private boolean previewPlaybackScheduled;
    private Timer previewPlaybackTimer;
    /** Live playback drops older queued preview frames above this depth. */
    private static final int PREVIEW_QUEUE_LIMIT = 256;
    /** Delay between forced preview paints while the viewer is paused or stepping. */
    private static final int PREVIEW_STEP_DELAY_MS = 50;
    /** Delay between forced preview paints during live playback. */
    private static final int PREVIEW_LIVE_DELAY_MS = 16;
    /** True while code is disposing the preview; user close still clears showFrames. */
    private boolean disposingShowFramesWindow;
    /**
     * Set by {@link #cleanup()} when the AEChip is disposed. Pending EDT paints
     * must not recreate the ImageDisplay after that.
     */
    private volatile boolean filterCleanedUp;
    protected DvsFrame lastDvsFrame = null;

    /**
     * Output image width and height
     */
    protected int outputImageWidth = getInt("outputImageWidth", 64), outputImageHeight = getInt("outputImageHeight", 64);

    /**
     * frame cut is the pixels we cut from the original image, it follows [[top,
     * bottom], [left, right]]
     */
    protected int frameCutBottom = 0;
    /**
     * frame cut is the pixels we cut from the original image, it follows [[top,
     * bottom], [left, right]]
     */
    protected int frameCutLeft = 0;
    /**
     * frame cut is the pixels we cut from the original image, it follows [[top,
     * bottom], [left, right]]
     */
    protected int frameCutRight = 0;
    /**
     * frame cut is the pixels we cut from the original image, it follows [[top,
     * bottom], [left, right]]
     */
    protected int frameCutTop = 0;

    /**
     * Makes a new DvsSubsamplingTimesliceConvNetInput
     *
     * @param chip
     * @see #setDvsGrayScale(int)
     */
    public DvsFramer(AEChip chip) {
        super(chip);
        dvsGrayScaleRecip = 1f / dvsGrayScale;
        areaEventCountExposer = new AreaEventCountExposer(chip);
        areaEventCountExposer.setEventExposureMode(AreaEventCountExposer.EventExposureMode.AreaEventCount);
        FilterChain chain = new FilterChain(chip);
        chain.add(areaEventCountExposer);
        setEnclosedFilterChain(chain);
        areaEventCountExposer.setFilterEnabled(false);
        try {
            timeSliceMethod = TimeSliceMethod.valueOf(getString("timeSliceMethod", TimeSliceMethod.EventCount.toString()));
        } catch (IllegalArgumentException e) {
            log.warning("Unknown preference for timeSliceMethod; reverting to default Eventcount: " + e.toString());
            timeSliceMethod = TimeSliceMethod.EventCount;
        }
        if (timeSliceMethod == TimeSliceMethod.AreaEvent) {
            areaEventCountExposer.setFilterEnabled(true);
        }
        setPropertyTooltip("dvsEventsPerFrame", "Used with timeSliceMethod TimeInterval: number of DVS events accumulated to subsampled ROI to fill the frame");
        setPropertyTooltip("showFrames", "shows the fully exposed (accumulated with events) frames in a separate window");
        setPropertyTooltip("renderAllDvsFrames",
                "Play every completed DVS frame in the preview window. Single-step then shows a short video of that packet. Off (default) draws only the last frame of each packet");
        setPropertyTooltip("dvsGrayScale", "sets the full scale value for the DVS frame rendering");
        setPropertyTooltip("rectifyPolarities", "whether DVS events have their polarity ignored.");
        setPropertyTooltip("doNotNormalize", "Supresses post-accumulation 3-sigma normalization so that gray levels are simply accumulated using +/-1/dvsGrayScale per event");
        setPropertyTooltip("outputImageHeight", "height of output image");
        setPropertyTooltip("outputImageWidth", "width of output image");
        setPropertyTooltip("frameCutTop", "frame cut is the pixels we cut from the original image, it follows [[top, bottom], [left, right]]");
        setPropertyTooltip("frameCutBottom", "frame cut is the pixels we cut from the original image, it follows [[top, bottom], [left, right]]");
        setPropertyTooltip("frameCutLeft", "frame cut is the pixels we cut from the original image, it follows [[top, bottom], [left, right]]");
        setPropertyTooltip("frameCutRight", "frame cut is the pixels we cut from the original image, it follows [[top, bottom], [left, right]]");
        setPropertyTooltip("normalizeFrame", "normalizes DVS frames according to DvsFramer.DvsFrame.normalizeFrame(), to have zero mean and range 0-1 using 3-sigma values");
        setPropertyTooltip("timeSliceMethod", "EventCount, TimeIntervalUs, or AreaEvent (any spatial cell of enclosed AreaEventCountExposer reaches its count)");
        setPropertyTooltip("timeDurationUsPerFrame", "Used with timeSliceMethod TimeInterval: time interval for DVS frames");
        setPropertyTooltip("setOutputImageToFullFrame", "Set output image AVI frame size to full chip size");
    }

    /**
     * Accumulates polarity DVS events from the packet into the DVS frame via
     * {@link #addEvent(PolarityEvent)}. jAER 3.0 {@code processPolarity}
     * delegates here; Frame/IMU packets are not delivered to this method.
     *
     * @param in polarity (or mixed DAVIS) packet
     * @return the input packet, unchanged
     * @see #addEvent(net.sf.jaer.event.PolarityEvent)
     */
    @Override
    synchronized public EventPacket<? extends BasicEvent> filterPacket(EventPacket<? extends BasicEvent> in) {
        checkParameters();
        if (in == null || in.isEmpty()) {
            return in;
        }
        for (BasicEvent e : in) {
            if (e == null || e.isSpecial() || e.isFilteredOut()) {
                continue;
            }
            if (e instanceof ApsDvsEvent && !((ApsDvsEvent) e).isDVSEvent()) {
                continue;
            }
            if (e instanceof PolarityEvent) {
                addEvent((PolarityEvent) e);
            }
        }
        flushPendingPreviewFrame();
        return in;
    }

    /**
     * Adds event from a source event location to the map by integer division to
     * the correct location in the subsampled DVS frame.
     *
     * The implementing subclass should generate a PropertyChangeEvent
     * EVENT_NEW_FRAME_AVAILABLE when the frame is fully exposed (has
     * accumulated dvsEventsPerFrame events).
     *
     * When DVS frame is accumulated to full exposure (dvsEventsPerFrame), the
     * frame is normalized, and a PropertyChangeEvent EVENT_NEW_FRAME_AVAILABLE
     * is generated and listeners should respond by processing the frame. The
     * frame is reset automatically the next time an new event is then added to
     * it.
     *
     * @param e the event to add
     * @param srcWidth width of originating source sensor, e.g. 240 for DAVIS240
     * @param srcHeight height of source address space
     */
    abstract public void addEvent(PolarityEvent e);


    /**
     * @return the dvsGrayScale
     */
    public int getDvsGrayScale() {
        return dvsGrayScale;
    }

    /**
     * Sets the amount by which the pixmap is updated by each ON/OFF event.
     *
     * @param dvsGrayScale the dvsGrayScale to set
     */
    public void setDvsGrayScale(int dvsGrayScale) {
        if (dvsGrayScale < 1) {
            dvsGrayScale = 1;
        }
        this.dvsGrayScale = dvsGrayScale;
        dvsGrayScaleRecip = 1f / dvsGrayScale;
        putInt("dvsGrayScale", dvsGrayScale);
    }

    /**
     * Allocates memory for results
     *
     * @return true if memory was allocated, false if size is zero or some other
     * condition indicates that processing should be skipped.
     */
    abstract public boolean allocateMemory();

    /**
     * Sets the internal timestamp values to initialize temporal statistics
     * filters
     *
     * @param e any event
     */
    protected void initialize(BasicEvent e) {
        if (cleared) {
            cleared = false;
            int lastStartTimestamp = startTimestamp;
            if (e.timestamp < startTimestamp) {
                frameIntervalFilter.reset();
                lastStartTimestamp = e.timestamp;
            }
            startTimestamp = e.timestamp;
            lastIntervalUs = startTimestamp - lastStartTimestamp;
            if (lastStartTimestamp != 0) {
                frameIntervalFilter.filter(lastIntervalUs, startTimestamp);
            }
        }
    }

    public float getFilteredSubsamplerIntervalUs() {
        return frameIntervalFilter.getValue();
    }

    public int getLastSubsamplerFrameIntervalUs() {
        return lastIntervalUs;
    }

    /**
     * @return the rectifyPolarties
     */
    public boolean isRectifyPolarities() {
        return rectifyPolarities;
    }

    /**
     * True: Events of both ON and OFF type produce positive pixel values;
     * starting frame is set to 0.
     * <br>
     * False: Events produce negative (for OFF events) and positive (for ON
     * events); starting frame is set to 0.5.
     *
     * @param rectifyPolarities the rectifyPolarties to set
     */
    public void setRectifyPolarities(boolean rectifyPolarities) {
        boolean old = this.rectifyPolarities;
        this.rectifyPolarities = rectifyPolarities;
        putBoolean("rectifyPolarities", rectifyPolarities);
        getSupport().firePropertyChange("rectifyPolarities", old, rectifyPolarities);
    }

    @Override
    public void resetFilter() {
        warningsBadEvent = 0;
    }

    /**
     * Should clear all frame contents to prepare for new data.
     */
    abstract public void clear();

    @Override
    public void initFilter() {
        filterCleanedUp = false;
        allocateMemory();
    }

    /**
     * Disposes the showFrames ImageDisplay. AEChip cleanup calls this on every
     * chip switch so the previous chip cannot leave an orphan preview window.
     */
    @Override
    synchronized public void cleanup() {
        filterCleanedUp = true;
        disposeShowFramesWindow();
        super.cleanup();
    }

    /**
     * @return the dvsEventsPerFrame
     */
    public int getDvsEventsPerFrame() {
        return dvsEventsPerFrame;
    }

    /**
     * @param dvsEventsPerFrame the dvsEventsPerFrame to set
     */
    public void setDvsEventsPerFrame(int dvsEventsPerFrame) {
        this.dvsEventsPerFrame = dvsEventsPerFrame;
        putInt("dvsEventsPerFrame", dvsEventsPerFrame);
    }

    /**
     * @return the normalizeFrame
     */
    public boolean isNormalizeFrame() {
        return normalizeFrame;
    }

    /**
     * @param normalizeFrame the normalizeFrame to set
     */
    public void setNormalizeFrame(boolean normalizeFrame) {
        this.normalizeFrame = normalizeFrame;
        putBoolean("normalizeFrame", normalizeFrame);
    }

    protected void checkActivationsFrame() {
        if (activationsFrame != null && activationsFrame.isDisplayable()) {
            return;
        }
        activationsFrame = null;
        imageDisplay = null;
        String windowName = "DvsFramer - last DVS frame";
        activationsFrame = new JFrame(windowName);
        activationsFrame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        activationsFrame.setLayout(new BoxLayout(activationsFrame.getContentPane(), BoxLayout.Y_AXIS));
        activationsFrame.setPreferredSize(new Dimension(400, 400));
        activationsFrame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                if (!disposingShowFramesWindow && showFrames) {
                    setShowFrames(false);
                }
            }

            @Override
            public void windowClosed(WindowEvent e) {
                activationsFrame = null;
                imageDisplay = null;
                if (!disposingShowFramesWindow && showFrames) {
                    setShowFrames(false);
                }
            }
        });
    }

    public int getOutputImageWidth() {
        return outputImageWidth;
    }

    public int getOutputImageHeight() {
        return outputImageHeight;
    }

    synchronized public void setOutputImageWidth(int width) {
        int old = getOutputImageWidth();
        if (width > chip.getSizeX()) {
            width = chip.getSizeX();
        }
        this.outputImageWidth = width;
        putInt("outputImageWidth", width);
        getSupport().firePropertyChange("outputImageWidth", old, this.outputImageWidth);
    }

    synchronized public void setOutputImageHeight(int height) {
        int old = getOutputImageHeight();
        if (height > chip.getSizeY()) {
            height = chip.getSizeY();
        }
        this.outputImageHeight = height;
        putInt("outputImageHeight", height);
        getSupport().firePropertyChange("outputImageHeight", old, this.outputImageHeight);
    }

    public void doSetOutputImageToFullFrame() {
        setOutputImageHeight(chip.getSizeY());
        setOutputImageWidth(chip.getSizeX());
    }

    /**
     * @return the frameCutBottom
     */
    public int getFrameCutBottom() {
        return frameCutBottom;
    }

    /**
     * @return the frameCutLeft
     */
    public int getFrameCutLeft() {
        return frameCutLeft;
    }

    /**
     * @return the frameCutRight
     */
    public int getFrameCutRight() {
        return frameCutRight;
    }

    /**
     * @return the frameCutTop
     */
    public int getFrameCutTop() {
        return frameCutTop;
    }

    /**
     * @param frameCutBottom the frameCutBottom to set
     */
    public void setFrameCutBottom(int frameCutBottom) {
        int old = this.frameCutBottom;
        this.frameCutBottom = frameCutBottom;
        getSupport().firePropertyChange("frameCutBottom", old, frameCutBottom);
    }

    /**
     * @param frameCutLeft the frameCutLeft to set
     */
    public void setFrameCutLeft(int frameCutLeft) {
        int old = this.frameCutLeft;
        this.frameCutLeft = frameCutLeft;
        getSupport().firePropertyChange("frameCutLeft", old, frameCutLeft);
    }

    /**
     * @param frameCutRight the frameCutRight to set
     */
    public void setFrameCutRight(int frameCutRight) {
        int old = this.frameCutRight;
        this.frameCutRight = frameCutRight;
        getSupport().firePropertyChange("frameCutRight", old, frameCutRight);
    }

    /**
     * @param frameCutTop the frameCutTop to set
     */
    public void setFrameCutTop(int frameCutTop) {
        int old = this.frameCutTop;
        this.frameCutTop = frameCutTop;
        getSupport().firePropertyChange("frameCutTop", old, frameCutTop);

    }

    /**
     * Default empty method that subclasses can use to process the filled
     * DvsFrame
     */
    protected void processDvsFrame(DvsFrame frame) {
    }

//    @Override
//    public void annotate(GLAutoDrawable drawable) {
//        GL2 gl = drawable.getGL().getGL2();
////        if (showFrames && lastDvsFrame != null /*&& lastDvsFrame.isFilled()*/) {
////            lastDvsFrame.draw();
////        }
//
//    }
    /**
     * The frame of accumulated DVS events. The origin of the frame is the same
     * as of the sensor, i.e. for jAER, 0,0 is the LL corner
     *
     */
    public class DvsFrame {

        protected int width = 0; // width of output
        protected int height = 0; // height of output
        protected int nPixels = 0;
        private int[] eventSum; // eventSum contains raw integer signed event count
        private float[] pixmap; // pixmap contains the scaled event count centered on 0.5 and clipped to 0-1 range
        private int accumulatedEventCount = 0;
        private int mostOffCount = Integer.MAX_VALUE, mostOnCount = Integer.MIN_VALUE;
        private float sparsity = 1;  // computed when frame is normalized
        private boolean filled = false; // set true by accumulating dvsEventsPerFrame, cleared by clear()
        private int firstTimestampUs, lastTimestampUs, durationUs;

        @Override
        public String toString() {
            return "DvsFrame{" + "width=" + width + ", height=" + height + ", accumulatedEventCount=" + accumulatedEventCount + ", durationUs=" + durationUs + ", mostOffCount=" + mostOffCount + ", mostOnCount=" + mostOnCount + ", sparsity=" + sparsity + ", filled=" + filled + '}';
        }

        public void clear() {
            if (eventSum == null) {
                log.warning("null eventSum array, memory not yet allocated");
                return;
            }
            Arrays.fill(eventSum, 0);
            Arrays.fill(pixmap, rectifyPolarities ? 0 : GRAY_LEVEL);
            mostOffCount = Integer.MAX_VALUE;
            mostOnCount = Integer.MIN_VALUE;
            lastIntervalUs = 0;
            accumulatedEventCount = 0;

            cleared = true;
            filled = false;
        }

        /**
         * Adds event of polarity <code>p</code> to location <code>x,y</code> in
         * the DVS frame.
         *
         * Calls normalizeFrame() and then fires the PropertyChangeEvent
         * EVENT_NEW_FRAME_AVAILABLE when the frame is fully exposed by
         * accumulating dvsEventsPerFrame. The next event added to the frame
         * first clears if after it is filled.
         *
         * @param x x location in frame
         * @param y y location in frame
         * @param p polarity (On/Off) of event.
         * @param timestampUs the timestamp of this event in us
         * @see #normalizeFrame()
         * @see #EVENT_NEW_FRAME_AVAILABLE
         */
        public void addEvent(int x, int y, Polarity p, int timestampUs) {
            allocateMemory(); // in case chip changed, make sure we have arrays setup
            if (filled) {
                clear();
                this.firstTimestampUs = timestampUs;
            }
            int k = getIndex(x, y);
            if (((k < 0) || (k >= eventSum.length))) {
                if (warningsBadEvent < 2) {
                    log.warning("ignoring event with index out of bounds for event x=" + x + "y=" + y);
                }
                if (warningsBadEvent == 2) {
                    log.warning("supressing further warnings");
                }
                warningsBadEvent++;
                return;
            }
            int sum = eventSum[k];
            sum += rectifyPolarities ? 1 : (p == PolarityEvent.Polarity.On ? 1 : -1);
            // clip count at full scale
            if (sum > dvsGrayScale) {
                sum = dvsGrayScale;
            } else if (sum < -dvsGrayScale) {
                sum = dvsGrayScale;
            }
            // keep track of largest and smallest count
            if (sum > mostOnCount) {
                mostOnCount = sum;
            } else if (sum < mostOffCount) {
                mostOffCount = sum;
            }
            eventSum[k] = sum; // eventSum contains raw integer signed event count
            if (accumulatedEventCount == 0) {
                firstTimestampUs = timestampUs;
            }
            // compute the pixmap value (pmv) using gray level and dvsGrayScale
            float pmv = 0;
            if (!rectifyPolarities) {
                pmv = GRAY_LEVEL + ((sum * dvsGrayScaleRecip) / 2); // full scale is +/- dvsGrayScale events
            } else {
                pmv = sum * dvsGrayScaleRecip; // full scale is just exactly dvsGrayScale events
            }
            if (pmv > 1) {
                pmv = 1;
            } else if (pmv < 0) {
                pmv = 0;
            }
            // pixmap contains the scaled event count clipped to 0-1 range and either starting at zero or centered on 0.5, depending on rectifyPolarties
            // This pixmap value is OVERWRITEN later if the frame is normalized, but otherwise if normalizeFrame is not called, then
            // the pixmap value set here is the one that is returned (and typically used for rendering image) 
            pixmap[k] = pmv;
            accumulatedEventCount++;
            lastTimestampUs = timestampUs;
            durationUs = lastTimestampUs - firstTimestampUs;
            switch (timeSliceMethod) {
                case EventCount:
                    if (getAccumulatedEventCount() >= dvsEventsPerFrame) {
                        filled = true;
                    }
                    break;
                case TimeIntervalUs:
                    if (durationUs < 0 || durationUs >= getTimeDurationUsPerFrame()) {
                        filled = true;
                    }
                    break;
                case AreaEvent:
                    if (areaEventCountExposer != null && areaEventCountExposer.isExposed()) {
                        filled = true;
                    }
                    break;
                default:
                    setFilterEnabled(false);
                    log.warning("method " + timeSliceMethod + " not yet implemented, disabled filter");
            }
            if (filled) {
                normalizeFrame();
                lastDvsFrame = this;
                if (isShowFramesPreviewActive()) {
                    queuePreviewFrame(width, height, pixmap);
                }
                getSupport().firePropertyChange(EVENT_NEW_FRAME_AVAILABLE, null, this); // TODO check if duplicated event fired
                processDvsFrame(this);
            }
        }

        /**
         * Returns the float value of the histogram clipped to 0-1 range and
         * scaled by dvsGrayScale, or normalized. To have these values
         * normalized, call normalizeFrame.
         *
         * Returns the scaled event count clipped to 0-1 range and either
         * starting at zero or centered on 0.5, depending on rectifyPolarties
         * first.
         *
         * The origin of the frame is the same as of the sensor, i.e. for jAER,
         * 0,0 is the LL corner.
         *
         * @param x
         * @param y
         * @return the value of the subsampled map
         * @see #normalizeFrame()
         */
        public float getValueAtPixel(int x, int y) {
            return pixmap[getIndex(x, y)];
        }

        /**
         * Returns value of resulting pixmap after normalization for pixels with
         * zero net event count
         *
         * @return rectifyPolarties?0: 127f / 255;
         */
        public float getZeroCountPixelValue() {
            return rectifyPolarities ? 0 : 127f / 255;
        }

        /**
         * Returns the integer event sum of the histogram clipped to +/-
         * dvsGrayScale range. If rectifyPolarties==true, then the events are
         * rectified to +1, otherwise the events are accumulated with +/-1
         * polarity value.
         *
         * @param x
         * @param y
         * @return the value of the subsampled map
         * @see #getValueAtPixel(int, int)
         */
        public int getEventSumAtPixel(int x, int y) {
            return eventSum[getIndex(x, y)];
        }

        /**
         * Sets the value of eventSum array. Utility method used for debugging
         * normalization.
         *
         * @param x
         * @param y
         */
        public void setEventSumAtPixel(int value, int x, int y) {
            eventSum[getIndex(x, y)] = value;
        }

        /**
         * Gets the index into the pixmap. The origin of the frame is the same
         * as of the sensor, i.e. for jAER, 0,0 is the LL corner. The pixels are
         * ordered in the pixmap row wise, i.e. the pixmap index is x + (width *
         * y).
         *
         * @param x
         * @param y
         * @return the index into the 1d arrays
         */
        public int getIndex(int x, int y) {
            return x + (width * y);
        }

        /**
         * @return the nPixels
         */
        public int getNumPixels() {
            return nPixels;
        }

        /**
         * Returns the float[] 0-1 clipped image. Pixels are ordered as x +
         * (width * y), i.e. by columns. The image pixmap contains the scaled
         * event count clipped to 0-1 range and either starting at zero or
         * centered on 0.5, depending on rectifyPolarties This pixmap value is
         * OVERWRITEN later if the frame is normalized, but otherwise if
         * normalizeFrame is not called, then the pixmap value set here is the
         * one that is returned (and typically used) for rendering image)
         *
         * @return the pixmap
         */
        public float[] getImage() {
            return pixmap;
        }

        /**
         * Returns total event count accumulated since clear
         *
         * @return the accumulatedEventCount
         */
        public int getAccumulatedEventCount() {
            return accumulatedEventCount;
        }

        /**
         * Returns index of pixel with most OFF count
         *
         * @return the mostOffCount
         */
        public int getMostOffCount() {
            return mostOffCount;
        }

        /**
         * Returns index of pixel with most ON count
         *
         * @return the mostOnCount
         */
        public int getMostOnCount() {
            return mostOnCount;
        }

        /**
         * Call this method to normalize accumulated frame to have zero mean and
         * range 0-1 using 3-sigma values, as is used in CNNNetwork.
         */
        public void normalizeFrame() {
            if (!normalizeFrame) {
                return;
            }
            // net trained gets 0-1 range inputs, so make our input so
            int n = eventSum.length;
            float sum = 0, var = 0, count = 0;
            // sum and average only non-zero pixels
            for (int i = 0; i < n; i++) {
                if (eventSum[i] != 0) {
                    sum += eventSum[i];
                    count++;
                }
            }
            float mean = sum / count; // compute mean of all signed event counts

            for (int i = 0; i < n; i++) {
                if (eventSum[i] != 0) {
                    float f = (eventSum[i] - mean);
                    var += f * f;
                }
            }
            var = (var / count);
            float sig = (float) Math.sqrt(var); // compute 1-sigma of signed counts
            if (sig < (0.1f / 255.0f)) {
                sig = 0.1f / 255.0f;  // restrict sigma to reasonable range
            }
            // if rectifyPolarties is false, pixels with count zero should end up with this 0-1 range value so that they come out to 127 in PNG file range of 0-255
            // if rectifyPolarties is true, pixels with zero count should end up with zero, and we use only 3 sigma range
            final float numSDevs = 3;
            final float mean_png_gray = rectifyPolarities ? 0 : 127f / 255;
            final float range = rectifyPolarities ? numSDevs * sig : 2 * numSDevs * sig, halfRange = rectifyPolarities ? 0 : numSDevs * sig;
            final float rangenew = 1;
            int nonZeroCount = 0;
            //Now pixels with zero count go to 127/255, pixels with -3sigma or larger negative count go to 0,
            // and pixels with +3sigma or larger positive count go to 1. each count contributes +/- 1/6sigma to pixmap.
            for (int i = 0; i < n; i++) {
                if (eventSum[i] == 0) {
                    pixmap[i] = mean_png_gray;
                } else {
                    nonZeroCount++;
                    // rectifyPolarties=false: shift up by 3 sigma and divide by 6 sigma to get in range 0-1
                    // rectifyPolarties=true: don't shift (already origin at zero) and divide by 3 sigma to get in range 0-1
                    float f = ((eventSum[i] + halfRange) * rangenew) / range;
                    if (f > 1) {
                        f = 1;
                    } else if (f < 0) {
                        f = 0;
                    }
                    pixmap[i] = f;
                }
            }
            sparsity = (float) (n - nonZeroCount) / n;
        }

        /**
         * Draws the DVS frame into the imageDisplay in the JFrame. Must be
         * called on the EDT; prefer {@link DvsFramer#drawCopied(int, int, float[])}
         * with a pixmap snapshot so the AE thread is not blocked.
         */
        public void draw() {
            drawCopied(width, height, pixmap);
        }

        /**
         * Returns the raw signed/rectified event count histogram. Length is
         * {@link #getNumPixels()}, indexed as {@code x + width * y}.
         *
         * @return the eventSum array, or null if not allocated
         */
        public int[] getEventSum() {
            return eventSum;
        }

        /**
         * First event timestamp accumulated into this frame, in microseconds.
         */
        public int getFirstTimestampUs() {
            return firstTimestampUs;
        }

        /**
         * Last event timestamp accumulated into this frame, in microseconds.
         */
        public int getLastTimestampUs() {
            return lastTimestampUs;
        }

        /**
         * Returns the computed sparsity (fraction of nonzero pixels) if
         * normalizeFrame is called beforehand.
         *
         * @return the sparsity
         */
        public float getSparsity() {
            return sparsity;
        }

        /**
         * Allocates pixel memory. Returns true if successful
         *
         * @return true if successful, false if size is zero or negative
         */
        public boolean allocateMemory() {
            if (isFilterEnabled() && nPixels <= 0) {
                showWarningDialogInSwingThread("zero output DVS frame size; please set width and height", "DvsFramer");
                return false;
            }
            if (pixmap == null || pixmap.length != getNumPixels() || eventSum == null) {
                pixmap = new float[getNumPixels()];
                eventSum = new int[getNumPixels()];
                clear();
            }
            return true;
        }



        /**
         * @return the width
         */
        public int getWidth() {
            return width;
        }

        /**
         * @return the height
         */
        public int getHeight() {
            return height;
        }

        /**
         * @param width the width to set
         */
        public void setWidth(int width) {
            this.width = width;
            nPixels = width * height;
        }

        /**
         * @param height the height to set
         */
        public void setHeight(int height) {
            this.height = height;
            nPixels = width * height;
        }

        /**
         * Returns true if frame is considered filled
         *
         * @return the filled
         */
        public boolean isFilled() {
            return filled;
        }

        /**
         * @param filled the filled to set
         */
        public void setFilled(boolean filled) {
            this.filled = filled;
        }

        /**
         * Returns accumulation time in us
         *
         * @return time for accumulating this frame in us
         */
        public int getDurationUs() {
            return durationUs;
        }

    }

    /**
     * @return the showFrames
     */
    public boolean isShowFrames() {
        return showFrames;
    }

    public boolean isRenderAllDvsFrames() {
        return renderAllDvsFrames;
    }

    public void setRenderAllDvsFrames(boolean renderAllDvsFrames) {
        boolean old = this.renderAllDvsFrames;
        this.renderAllDvsFrames = renderAllDvsFrames;
        putBoolean("renderAllDvsFrames", renderAllDvsFrames);
        getSupport().firePropertyChange("renderAllDvsFrames", old, renderAllDvsFrames);
    }

    private static final class PreviewPixmap {
        final int width;
        final int height;
        final float[] pixmap;

        PreviewPixmap(int width, int height, float[] pixmap) {
            this.width = width;
            this.height = height;
            this.pixmap = pixmap;
        }
    }

    /**
     * Queue a preview paint. Default {@code renderAllDvsFrames=false} keeps only
     * the latest pixmap so one packet produces one window update. When true,
     * every completed frame is queued and played with a forced
     * {@link ImageDisplay#displayNow()} so Swing/JOGL cannot collapse the packet
     * into the last image.
     */
    private void queuePreviewFrame(int width, int height, float[] pixmap) {
        if (filterCleanedUp) {
            return;
        }
        final float[] pixmapCopy = Arrays.copyOf(pixmap, pixmap.length);
        if (renderAllDvsFrames) {
            synchronized (this) {
                previewQueue.addLast(new PreviewPixmap(width, height, pixmapCopy));
                if (!isViewerPausedOrStepping() && previewQueue.size() > PREVIEW_QUEUE_LIMIT) {
                    previewQueue.removeFirst();
                }
            }
            schedulePreviewPlayback();
            return;
        }
        synchronized (this) {
            pendingPreviewPixmap = pixmapCopy;
            pendingPreviewWidth = width;
            pendingPreviewHeight = height;
        }
        schedulePreviewFlush();
    }

    private boolean isViewerPausedOrStepping() {
        AEViewer viewer = chip.getAeViewer();
        return viewer != null && (viewer.isPaused() || viewer.isSingleStep());
    }

    private int previewPlaybackDelayMs() {
        return isViewerPausedOrStepping() ? PREVIEW_STEP_DELAY_MS : PREVIEW_LIVE_DELAY_MS;
    }

    private void schedulePreviewPlayback() {
        synchronized (this) {
            if (previewPlaybackScheduled) {
                return;
            }
            previewPlaybackScheduled = true;
        }
        SwingUtilities.invokeLater(this::playNextPreviewFrame);
    }

    private void playNextPreviewFrame() {
        PreviewPixmap next;
        synchronized (this) {
            next = previewQueue.pollFirst();
            if (next == null) {
                previewPlaybackScheduled = false;
                return;
            }
        }
        drawCopied(next.width, next.height, next.pixmap, true);
        boolean more;
        synchronized (this) {
            more = !previewQueue.isEmpty();
            if (!more) {
                previewPlaybackScheduled = false;
            }
        }
        if (!more) {
            return;
        }
        int delay = previewPlaybackDelayMs();
        if (previewPlaybackTimer != null) {
            previewPlaybackTimer.stop();
        }
        previewPlaybackTimer = new Timer(delay, e -> playNextPreviewFrame());
        previewPlaybackTimer.setRepeats(false);
        previewPlaybackTimer.start();
    }

    private void schedulePreviewFlush() {
        synchronized (this) {
            if (previewFlushScheduled) {
                return;
            }
            previewFlushScheduled = true;
        }
        SwingUtilities.invokeLater(this::flushPendingPreviewFrameOnEdt);
    }

    private void flushPendingPreviewFrame() {
        if (!isShowFramesPreviewActive()) {
            return;
        }
        if (renderAllDvsFrames) {
            schedulePreviewPlayback();
            return;
        }
        schedulePreviewFlush();
    }

    private void flushPendingPreviewFrameOnEdt() {
        float[] pixmap;
        int w;
        int h;
        synchronized (this) {
            pixmap = pendingPreviewPixmap;
            w = pendingPreviewWidth;
            h = pendingPreviewHeight;
            pendingPreviewPixmap = null;
            previewFlushScheduled = false;
        }
        if (pixmap != null) {
            drawCopied(w, h, pixmap, false);
        }
    }

    /**
     * Whether the EventCountFrames ImageDisplay preview should exist.
     * Subclasses can return false to drop the window (e.g. EventWindows mode).
     */
    protected boolean isShowFramesPreviewActive() {
        return showFrames && !filterCleanedUp;
    }

    /**
     * Disposes the showFrames ImageDisplay window so it can be recreated later.
     * Chip dispose must finish this before the next AEChip opens its own preview.
     */
    protected void disposeShowFramesWindow() {
        Runnable r = this::disposeShowFramesWindowNow;
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
            return;
        }
        try {
            SwingUtilities.invokeAndWait(r);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            SwingUtilities.invokeLater(r);
        } catch (java.lang.reflect.InvocationTargetException e) {
            log.warning("disposing DvsFramer preview: " + e.getCause());
        }
    }

    private void disposeShowFramesWindowNow() {
        JFrame frame = activationsFrame;
        activationsFrame = null;
        imageDisplay = null;
        if (previewPlaybackTimer != null) {
            previewPlaybackTimer.stop();
            previewPlaybackTimer = null;
        }
        synchronized (this) {
            previewQueue.clear();
            previewPlaybackScheduled = false;
        }
        if (frame != null) {
            disposingShowFramesWindow = true;
            try {
                frame.dispose();
            } finally {
                disposingShowFramesWindow = false;
            }
        }
    }

    /**
     * Shows or hides the preview from the current {@code showFrames} flag.
     * Recreates a disposed OpenGL window and redraws {@link #lastDvsFrame} when
     * one is available, so toggling the flag brings the window back even if no
     * new DVS frame has arrived yet.
     */
    protected void applyShowFramesWindow() {
        if (filterCleanedUp) {
            disposeShowFramesWindow();
            return;
        }
        if (!SwingUtilities.isEventDispatchThread()) {
            SwingUtilities.invokeLater(this::applyShowFramesWindow);
            return;
        }
        if (!isShowFramesPreviewActive()) {
            disposeShowFramesWindowNow();
            return;
        }
        if (lastDvsFrame != null && lastDvsFrame.getImage() != null
                && lastDvsFrame.getWidth() > 0 && lastDvsFrame.getHeight() > 0) {
            float[] pixmap = lastDvsFrame.getImage();
            drawCopied(lastDvsFrame.getWidth(), lastDvsFrame.getHeight(),
                    Arrays.copyOf(pixmap, pixmap.length));
            return;
        }
        ensureShowFramesWindowVisible();
    }

    private void ensureShowFramesWindowVisible() {
        if (filterCleanedUp) {
            return;
        }
        checkActivationsFrame();
        if (imageDisplay == null || !imageDisplay.isDisplayable()) {
            imageDisplay = null;
            activationsFrame.getContentPane().removeAll();
            JPanel panel = new JPanel();
            panel.setLayout(new BoxLayout(panel, BoxLayout.X_AXIS));
            imageDisplay = ImageDisplay.createOpenGLCanvas();
            imageDisplay.setBorderSpacePixels(10);
            imageDisplay.setPreferredSize(new Dimension(400, 400));
            imageDisplay.setSize(400, 400);
            panel.add(imageDisplay);
            activationsFrame.getContentPane().add(panel);
            activationsFrame.pack();
        }
        if (!activationsFrame.isVisible()) {
            activationsFrame.setVisible(true);
        }
        activationsFrame.validate();
    }

    /**
     * Draws a snapshot of a DVS frame on the EDT. Does not block the AE thread.
     *
     * @param width frame width
     * @param height frame height
     * @param pixmapCopy gray values 0-1, length width*height
     */
    protected void drawCopied(int width, int height, float[] pixmapCopy) {
        drawCopied(width, height, pixmapCopy, renderAllDvsFrames);
    }

    private void drawCopied(int width, int height, float[] pixmapCopy, boolean paintNow) {
        if (filterCleanedUp || !isShowFramesPreviewActive()) {
            return;
        }
        if (!SwingUtilities.isEventDispatchThread()) {
            final float[] copy = pixmapCopy;
            SwingUtilities.invokeLater(() -> drawCopied(width, height, copy, paintNow));
            return;
        }
        ensureShowFramesWindowVisible();
        imageDisplay.setImageSize(width, height);
        imageDisplay.setPixmapFromGrayArray(pixmapCopy);
        if (paintNow) {
            imageDisplay.displayNow();
        } else {
            imageDisplay.repaint();
        }
    }

    /**
     * @param showFrames the showFrames to set
     */
    public void setShowFrames(boolean showFrames) {
        boolean old = this.showFrames;
        this.showFrames = showFrames;
        putBoolean("showFrames", showFrames);
        getSupport().firePropertyChange("showFrames", old, showFrames);
        if (old == showFrames && activationsFrame == null && !showFrames) {
            return;
        }
        // Recreate or dispose immediately when the user toggles the flag.
        // Construction-time setter calls happen before the filter is enabled
        // and before any frame exists, so they do not pop an empty window.
        if (filterCleanedUp) {
            disposeShowFramesWindow();
            return;
        }
        if (!showFrames || isFilterEnabled() || lastDvsFrame != null || activationsFrame != null) {
            applyShowFramesWindow();
        }
    }

    /**
     * @return the timeSliceMethod
     */
    public TimeSliceMethod getTimeSliceMethod() {
        return timeSliceMethod;
    }

    /**
     * @param timeSliceMethod the timeSliceMethod to set
     */
    public void setTimeSliceMethod(TimeSliceMethod timeSliceMethod) {
        TimeSliceMethod old = this.timeSliceMethod;
        this.timeSliceMethod = timeSliceMethod;
        putString("timeSliceMethod", timeSliceMethod.toString());
        if (areaEventCountExposer != null) {
            areaEventCountExposer.setFilterEnabled(timeSliceMethod == TimeSliceMethod.AreaEvent);
            areaEventCountExposer.resetAccumulation();
        }
        getSupport().firePropertyChange("timeSliceMethod", old, this.timeSliceMethod);
    }

    /**
     * @return the timeDurationUsPerFrame
     */
    public int getTimeDurationUsPerFrame() {
        return timeDurationUsPerFrame;
    }

    /**
     * @param timeDurationUsPerFrame the timeDurationUsPerFrame to set
     */
    public void setTimeDurationUsPerFrame(int timeDurationUsPerFrame) {
        this.timeDurationUsPerFrame = timeDurationUsPerFrame;
        putInt("timeDurationUsPerFrame", timeDurationUsPerFrame);
    }

    /**
     * Subclasses can override this method to check reasonable parameters. This
     * method should throw an exception after informing users that parameters
     * are not reasonable.
     *
     */
    public void checkParameters() {

    }

}
