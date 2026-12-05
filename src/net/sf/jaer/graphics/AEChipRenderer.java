/*
 * ChipRenderer.java
 *
 * Created on May 2, 2006, 1:49 PM
 */
package net.sf.jaer.graphics;

import java.awt.Color;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.AbstractAction;
import javax.swing.Action;
import static javax.swing.Action.ACCELERATOR_KEY;
import javax.swing.ButtonGroup;

import javax.swing.JButton;
import javax.swing.JMenu;
import javax.swing.JMenuItem;

import net.sf.jaer.chip.AEChip;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.orientation.OrientationEventInterface;
import net.sf.jaer.eventio.AEInputStream;
import net.sf.jaer.util.SpikeSound;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.SwingUtilities;
import net.sf.jaer.event.ApsDvsEvent;
import net.sf.jaer.event.ApsDvsEventPacket;
import net.sf.jaer.event.TypedEvent;
import net.sf.jaer.util.EngineeringFormat;
import net.sf.jaer.util.filter.LowpassFilter;
import org.apache.commons.collections4.queue.CircularFifoQueue;
import net.sf.jaer.event.PacketBundle;
import net.sf.jaer.event.TypedDataPacket;

/**
 * Superclass for classes that render DVS and other sensor/chip AEs to a memory
 * buffer so that they can be painted on the screen. Note these classes do not
 * actually render to the graphics device; They take AEPacket's and render them
 * to a pixmap memory buffer that later gets painted by a ChipCanvas. The method
 * chosen (by user cycling method from GUI) chooses how the events are painted.
 * In effect the events are histogrammed for most rendering methods except for
 * "color-time", and even there they are histogrammed or averaged. For methods
 * that render polarized events (such as ON-OFF) then ON events increase the
 * rendered value while OFF events decreases it. Thus the rendered image fr can
 * be drawn in 3-d if desired and it will represent a histogram, although the
 * default method using for drawing the rendered frame is to paint the cell
 * brightness.
 *
 * @author tobi
 * @see ChipRendererDisplayMethod
 */
public class AEChipRenderer extends Chip2DRenderer implements PropertyChangeListener {

    protected boolean fadingEnabled = false; // prefs.getBoolean("fadingEnabled", false);
    protected boolean slidingWindowEnabled = false;  // don't make it prefrence value, confusing for users.  prefs.getBoolean("slidingWindowEnabled", false);
    protected int fadingOrSlidingFrames = prefs.getInt("fadingFrames", 4);

    public final ToggleFadingAction toggleFadingAction = new ToggleFadingAction();
    public final ToggleSlidingWindowAction toggleSlidingWindowAction = new ToggleSlidingWindowAction();
    public final ToggleAccumulation toggleAccumulationAction = new ToggleAccumulation();
    public final IncreaseContrastAction increaseContrastAction = new IncreaseContrastAction();
    public final DecreaseContrastAction decreaseContrastAction = new DecreaseContrastAction();

    private boolean addedPropertyChangeListener = false;
    public boolean externalRenderer = false;

    private ButtonGroup colorModeButtonGroup = new ButtonGroup();
    private JMenu colorModeMenu = null;
    /** View-menu submenu title. AEViewer removes every menu with this text on chip switch. */
    static final String COLOR_MODE_MENU_TEXT = "Color rendering mode";
    private HashMap<ColorMode, JMenuItem> colorModeButtonMap = new HashMap();

    protected SlidingWindowEventPacketFifo slidingWindowPacketFifo = null; // used to store copies of past packets for rendering sliding window
    // https://stackoverflow.com/questions/1963806/is-there-a-fixed-sized-queue-which-removes-excessive-elements
    // https://commons.apache.org/proper/commons-collections/apidocs/org/apache/commons/collections4/queue/CircularFifoQueue.html

    public enum ColorMode {

        GrayLevel("Each event causes linear change in brightness", .5f),
        LeftRight("FlyEye: left events green; right events red; polarity ignored; black background (overlap/alignment)", 0),
        //        Contrast("Each event causes multiplicative change in brightness to produce logarithmic scale"),
        RedGreen("ON events are green; OFF events are red, black background", 0),
        RedBlue("ON events are light blue; OFF events are red, black background", 0),
        //        FadingActivity("Events are accumulated (without polarity) and are faded away according to color scale", 0),
        //        SlidingWindow("Events are accumulated in overlapping windows", 0),
        ColorTime("Events are colored according to time within displayed slice, with red coding old events and green coding new events", 0f),
        GrayTime("Events are colored according to time within displayed slice, with white coding old events and black coding new events", 1f),
        HotCode("Event counts colored blue→red (levels span full ramp), white at full scale", 0),
        WhiteBackground("ON events are green; OFF events are red, white background", 1), //		ComplementaryFilter("Events are reconstructed using bandpass event filter")
        ;
        public String description;
        public float backgroundGrayLevel = 0;

        ColorMode(String description, float backgroundGrayLevel) {
            this.description = description;
            this.backgroundGrayLevel = backgroundGrayLevel;
        }

        @Override
        public String toString() {
            return super.toString() + ": " + description;
        }

        public float getBackgroundGrayLevel() {
            return backgroundGrayLevel;
        }

        /**
         * {@link #LeftRight} is only offered for {@link ch.unizh.ini.jaer.chip.flyeye.FlyEye}.
         */
        public boolean isAvailableFor(AEChip chip) {
            if (this == LeftRight) {
                return chip instanceof ch.unizh.ini.jaer.chip.flyeye.FlyEye;
            }
            return true;
        }
    };

    protected ColorMode[] colorModes = ColorMode.values(); // array of mode enums
    protected ColorMode colorMode;

    {
        ColorMode oldMode;
        try {
            oldMode = ColorMode.valueOf(prefs.get("ChipRenderer.colorMode", ColorMode.GrayLevel.name()));
        } catch (IllegalArgumentException e) {
            oldMode = ColorMode.GrayLevel;
        }
        for (ColorMode c : colorModes) {
            if (c == oldMode) {
                colorMode = c;
            }
        }
        if (colorMode == null) {
            colorMode = ColorMode.GrayLevel;
        }
    }

    /**
     * perceptually separated hues - as estimated quickly by tobi
     */
    protected static final int[] HUES = {0, 36, 45, 61, 70, 100, 169, 188, 205, 229, 298, 318,};
    /**
     * the number of rendering methods implemented
     */
    public static int NUM_METHODS = 4;
    /**
     * number of colors used to represent time of event
     */
    public static final int NUM_TIME_COLORS = 255;
    /**
     * chip shadows Chip2D's chip to declare it as AEChip
     */
    protected AEChip chip;
    // protected AEPacket2D ae = null;
    protected EventPacket packet = null;
    /**
     * the chip rendered for
     */
    protected boolean ignorePolarityEnabled = false;
    protected Logger log = Logger.getLogger("net.sf.jaer");
    /**
     * The Colors that different cell types are painted. checkTypeColors should
     * populate this array.
     */
    protected Color[] typeColors;
    /**
     * Used for rendering multiple cell types in different RGB colors.
     * checkTypeColors should populate this array of [numTypes][3] size. Each
     * 3-vector are the RGB color components for that cell type.
     */
    protected float[][] typeColorRGBComponents;
    protected SpikeSound spikeSound;
    protected float colorContrastAdditiveStep; // this is step of RGB value used in rendering each event
    protected boolean stereoEnabled = false;
    protected int subsampleThresholdEventCount = prefs.getInt("ChipRenderer.subsampleThresholdEventCount", 50000);
    /**
     * determines subSampling of rendered events (for speed)
     */
    protected boolean subsamplingEnabled = prefs.getBoolean("ChipRenderer.subsamplingEnabled", false);
    protected float[][] timeColors;
    /**
     * HotCode color LUT: blue→red hue sweep. Distinct from {@link #timeColors}
     * so ColorTime is unchanged. Full-scale white is applied in {@link #setHotCodeColor},
     * which also remaps counts by {@code colorScale} so discrete event levels span the full ramp.
     */
    protected float[][] hotCodeColors;
    /**
     * White mix added to R and G for {@link ColorMode#RedBlue} ON (blue) events,
     * so blue is more visible on a dark background (pure blue is perceptually dim).
     */
    protected static final float RED_BLUE_BLUE_WHITE_MIX = 0.30f;
    /**
     * Per-pixel event count (0–1) for {@link ColorMode#HotCode} on RGB pixmaps
     * that have no alpha channel (unlike {@link DavisRenderer}).
     */
    protected float[] eventCountMap;
    protected int specialCount = 0;

    private EngineeringFormat fmt = new EngineeringFormat();

    
    // number of packets to skip over rendering, used to speed up real time processing
    private static final String PREF_SKIP_PACKETS_RENDERING_MAX = "AEViewer.skipPacketsRenderingNumberMax";
    private static final String PREF_ADAPTIVE_RENDER_SKIPPING_ENABLED = "AEViewer.adaptiveRenderSkippingEnabled";
    /** Default ARS maximum when enabled and no preference is stored yet. */
    public static final int DEFAULT_SKIP_PACKETS_RENDERING_MAX = 10;
    private int configuredSkipFrameRenderingNumberMax;
    private int skipFrameRenderingNumberMax, skipFrameRenderingNumberCurrent = 0;
    protected int skipFramesCounter = 0; // this is counter for skipping rendering cycles; set to zero to render first packet always
    private LowpassFilter skipFrameRenderingLPFilter = null;
    /** Set once per ViewLoop packet when advanceSkipRenderSlot() runs; read by skipFrame() in render(). */
    private Boolean packetRenderSkipDecision = null;

    
    public AEChipRenderer(AEChip chip) {
        super(chip);
        if (chip == null) {
            throw new Error("tried to build ChipRenderer with null chip");
        }
        setChip(chip);
        colorModes = colorModesForChip();
        if (colorMode == null || !colorMode.isAvailableFor(chip)) {
            colorMode = ColorMode.GrayLevel;
        }
        timeColors = new float[NUM_TIME_COLORS][3];
        for (int i = 0; i < NUM_TIME_COLORS; i++) {
            int rgb = Color.HSBtoRGB((0.66f * (NUM_TIME_COLORS - i)) / NUM_TIME_COLORS, 1f, 1f);
            Color c = new Color(rgb);
            float[] comp = c.getRGBColorComponents(null);
            timeColors[i][0] = comp[0];
            timeColors[i][2] = comp[2];
            timeColors[i][1] = comp[1];
            // System.out.println(String.format("%.2f %.2f %.2f",comp[0],comp[1],comp[2]));
        }
        // HotCode LUT: pure blue (H=0.66) → pure red (H=0). Indexing by colorScale
        // (so every discrete level is used) is done in setHotCodeColor.
        hotCodeColors = new float[NUM_TIME_COLORS][3];
        for (int i = 0; i < NUM_TIME_COLORS; i++) {
            final float hue = 0.66f * (1f - ((float) i / (NUM_TIME_COLORS - 1)));
            int rgb = Color.HSBtoRGB(hue, 1f, 1f);
            Color c = new Color(rgb);
            float[] comp = c.getRGBColorComponents(null);
            hotCodeColors[i][0] = comp[0];
            hotCodeColors[i][1] = comp[1];
            hotCodeColors[i][2] = comp[2];
        }
        setColorScale(prefs.getInt("colorScale", 2)); // tobi changed default to 2 events full scale Apr 2013
        final int legacyMax = prefs.getInt(PREF_SKIP_PACKETS_RENDERING_MAX,
                prefs.getInt("skipPacketsRenderingNumberMax", 0));
        configuredSkipFrameRenderingNumberMax = legacyMax > 0
                ? legacyMax : DEFAULT_SKIP_PACKETS_RENDERING_MAX;
        skipFrameRenderingNumberMax = prefs.getBoolean(
                PREF_ADAPTIVE_RENDER_SKIPPING_ENABLED, legacyMax > 0)
                ? configuredSkipFrameRenderingNumberMax : 0;
        slidingWindowPacketFifo = new SlidingWindowEventPacketFifo();
        updateContrastActions();

        colorModeMenu = contructColorModeMenu();
        getSupport().addPropertyChangeListener(this);
        // DavisRenderer re-initializes after pixmap allocation (power-of-2 texture size).
        if (!(this instanceof DavisRenderer)) {
            initializeGrayLevelFromColorMode();
        }
    }

    @Override
    public float getGrayValue() {
        if (colorMode != null) {
            return colorMode.getBackgroundGrayLevel();
        }
        return super.getGrayValue();
    }

    /**
     * Applies {@link ColorMode#getBackgroundGrayLevel()} to grayValue and pixmap.
     * Called from the constructor and whenever the user selects a color mode.
     */
    protected void initializeGrayLevelFromColorMode() {
        if (colorMode != null) {
            setGrayValue(colorMode.getBackgroundGrayLevel());
        }
    }

    /**
     * Ensures pixmap size matches the chip. Does not reset pixel values here;
     * {@link #setGrayValue(float)} clears the histogram and must not run on every
     * OpenGL paint or events drawn by {@link #render} are wiped before display.
     */
    @Override
    public void ensurePixmapReadyForDisplay() {
        checkPixmapAllocation();
    }

    @Override
    protected void checkPixmapAllocation() {
        syncSizeFromChip();
        final int n = 3 * chip.getSizeX() * chip.getSizeY();
        final boolean allocating = n > 0 && (pixmap == null || pixmap.capacity() != n);
        if (allocating && colorMode != null) {
            grayValue = colorMode.getBackgroundGrayLevel();
        }
        super.checkPixmapAllocation();
    }

    /**
     * jAER 3.0: render a typed packet bundle. Default renders the first
     * {@link EventPacket}; subclasses (e.g. DavisRenderer) also handle frames/IMU.
     */
    public synchronized void render(PacketBundle bundle) {
        if (bundle == null || bundle.isEmpty()) {
            return;
        }
        EventPacket polarity = bundle.getFirstPolarityPacket();
        if (polarity == null) {
            for (TypedDataPacket p : bundle) {
                if (p instanceof EventPacket) {
                    polarity = (EventPacket) p;
                    break;
                }
            }
        }
        if (polarity != null) {
            render(polarity);
        }
    }

    /**
     * Canvas column used to index the pixmap. Subclasses may tile several
     * sensors without changing {@link BasicEvent#x}.
     */
    protected int displayX(BasicEvent e) {
        return e.x;
    }

    /**
     * Canvas row used to index the pixmap. Subclasses may tile several
     * sensors without changing {@link BasicEvent#y}.
     */
    protected int displayY(BasicEvent e) {
        return e.y;
    }

    /**
     * Does the rendering using selected method.
     *
     * @param packet a packet of events (already extracted from raw events)
     * @see #setColorMode
     */
    public synchronized void render(EventPacket packet) {
        if (!addedPropertyChangeListener) {
            if (chip instanceof AEChip) {
                AEChip aeChip = chip;
                if (aeChip.getAeViewer() != null) {
                    aeChip.getAeViewer().getSupport().addPropertyChangeListener(this);
                    addedPropertyChangeListener = true;
                }
            }
        }
        if (packet == null) {
            return;
        }
        if (skipFrame()) {
            return;
        }
        colorContrastAdditiveStep = computeColorContrastAdditiveStep();
        this.packet = packet;
        int numEvents = packet.getSize();
        int skipBy = 1;
        if (isSubsamplingEnabled()) {
            while ((numEvents / skipBy) > getSubsampleThresholdEventCount()) {
                skipBy++;
            }
        }
        checkPixmapAllocation();
        if (pixmap == null) {
            return;
        }
        float[] f = getPixmapArray();
        float a;
        resetSelectedPixelEventCount(); // init it for this packet
        boolean ignorePolarity = isIgnorePolarityEnabled();
        setSpecialCount(0);
        if (isSlidingWindowEnabled()) {
            slidingWindowPacketFifo.add(packet);
        }
        Iterable<EventPacket> packets = isSlidingWindowEnabled() ? slidingWindowPacketFifo : Collections.singletonList(packet);
        preparePixmapForIncomingEvents(packet);

        try {
            for (EventPacket pkt : packets) {
                if (pkt == null) {
                    continue;
                }

                if (pkt.getNumCellTypes() > 2) {
                    checkTypeColors(pkt.getNumCellTypes());
                    for (Object obj : pkt) {
                        BasicEvent e = (BasicEvent) obj;
                        if (e.isSpecial()) {
                            setSpecialCount(specialCount + 1); // TODO optimize special count increment
                            continue;
                        }
                        int type = e.getType();
                        if ((displayX(e) == xsel) && (displayY(e) == ysel)) {
                            playSpike(type);
                        }
                        int ind = getPixMapIndex(displayX(e), displayY(e));
                        if (ind < 0) {
                            continue;
                        }
                        // float[] f = fr[e.y][e.x];
                        // setPixmapPosition(e.x, e.y);
                        float[] c = typeColorRGBComponents[type];
                        if ((obj instanceof OrientationEventInterface) && (((OrientationEventInterface) obj).isHasOrientation() == false)) {
                            // if event is orientation event but orientation was not set, just draw as gray level
                            f[ind] += colorContrastAdditiveStep; // if(f[0]>1f) f[0]=1f;
                            f[ind + 1] += colorContrastAdditiveStep; // if(f[1]>1f) f[1]=1f;
                            f[ind + 2] += colorContrastAdditiveStep; // if(f[2]>1f) f[2]=1f;
                        } else {
                            f[ind] += c[0] * colorContrastAdditiveStep; // if(f[0]>1f) f[0]=1f;
                            f[ind + 1] += c[1] * colorContrastAdditiveStep; // if(f[1]>1f) f[1]=1f;
                            f[ind + 2] += c[2] * colorContrastAdditiveStep; // if(f[2]>1f) f[2]=1f;
                        }
                    }
                } else {
                    switch (colorMode) {
                        case GrayLevel:
                            colorContrastAdditiveStep = 2f / (colorScale + 1);
                            // colorScale=1,2,3; colorContrastAdditiveStep = 1, 1/2, 1/3, 1/4, ;
                            // later type-grayValue gives -.5 or .5 for spike value, when
                            // multipled gives steps of 1/2, 1/3, 1/4 to end up with 0 or 1 when colorScale=1 and you have
                            // one event

                            for (Object obj : pkt) {
                                BasicEvent e = (BasicEvent) obj;
                                int type = e.getType();
                                if (e.isSpecial()) {
                                    setSpecialCount(specialCount + 1); // TODO optimate special count increment
                                    continue;
                                }
                                if ((displayX(e) == xsel) && (displayY(e) == ysel)) {
                                    playSpike(type);
                                }
                                int ind = getPixMapIndex(displayX(e), displayY(e));
                                if (ind < 0) {
                                    continue;
                                }
                                a = f[ind];
                                if (!ignorePolarity) {
                                    a += colorContrastAdditiveStep * (type - grayValue); // type-.5 = -.5 or .5; colorContrastAdditiveStep*type= -.5, .5, (cs=1) or
                                    // -.25, .25 (cs=2) etc.
                                } else {
                                    a += colorContrastAdditiveStep * (1 - grayValue); // type-.5 = -.5 or .5; colorContrastAdditiveStep*type= -.5, .5, (cs=1) or -.25,
                                    // .25 (cs=2) etc.
                                }
                                f[ind] = a;
                                f[ind + 1] = a;
                                f[ind + 2] = a;
                            }
                            break;
                        case RedGreen:
                            colorContrastAdditiveStep = 1f / (colorScale); // cs=1, colorContrastAdditiveStep=1, cs=2, colorContrastAdditiveStep=.5
                            for (Object obj : pkt) {
                                BasicEvent e = (BasicEvent) obj;

                                int type = e.getType();
                                if (e.isSpecial()) {
                                    setSpecialCount(specialCount + 1); // TODO optimate special count increment
                                    continue;
                                }
                                // System.out.println("x: " + e.x + " y:" + e.y);
                                if ((displayX(e) == xsel) && (displayY(e) == ysel)) {
                                    playSpike(type);
                                }
                                int ind = getPixMapIndex(displayX(e), displayY(e));
                                if (ind < 0) {
                                    continue;
                                }
                                f[ind + type] += colorContrastAdditiveStep;
                            }
                            break;
                        case RedBlue:
                            colorContrastAdditiveStep = 1f / (colorScale); // cs=1, colorContrastAdditiveStep=1, cs=2, colorContrastAdditiveStep=.5
                            for (Object obj : pkt) {
                                BasicEvent e = (BasicEvent) obj;

                                int type = e.getType();
                                if (e.isSpecial()) {
                                    setSpecialCount(specialCount + 1); // TODO optimate special count increment
                                    continue;
                                }
                                if ((displayX(e) == xsel) && (displayY(e) == ysel)) {
                                    playSpike(type);
                                }
                                int ind = getPixMapIndex(displayX(e), displayY(e));
                                if (ind < 0) {
                                    continue;
                                }
                                // type 0=OFF -> red; type 1=ON -> lightened blue (mix white into R/G)
                                if (type == 0) {
                                    f[ind] += colorContrastAdditiveStep;
                                } else {
                                    final float white = RED_BLUE_BLUE_WHITE_MIX * colorContrastAdditiveStep;
                                    f[ind] += white;
                                    f[ind + 1] += white;
                                    f[ind + 2] += colorContrastAdditiveStep;
                                }
                            }
                            break;
                        case ColorTime:
                            if (numEvents == 0) {
                                return;
                            }
                            int ts0 = pkt.getFirstTimestamp();
                            float dt = pkt.getDurationUs();
                            colorContrastAdditiveStep = 1f / (colorScale); // cs=1, colorContrastAdditiveStep=1, cs=2, colorContrastAdditiveStep=.5
                            for (Object obj : pkt) {
                                BasicEvent e = (BasicEvent) obj;

                                int type = e.getType();
                                if (e.isSpecial()) {
                                    setSpecialCount(getSpecialCount() + 1); // TODO optimate special count increment
                                    continue;
                                }
                                if ((displayX(e) == xsel) && (displayY(e) == ysel)) {
                                    playSpike(type);
                                }
                                int index = getPixMapIndex(displayX(e), displayY(e));
                                if (index < 0) {
                                    continue;
                                }
                                int ind = (int) Math.floor(((NUM_TIME_COLORS - 1) * (e.timestamp - ts0)) / dt);
                                if (ind < 0) {
                                    ind = 0;
                                } else if (ind >= timeColors.length) {
                                    ind = timeColors.length - 1;
                                }
                                if (colorScale > 1) {
                                    for (int c = 0; c < 3; c++) {
                                        f[index + c] += timeColors[ind][c] * colorContrastAdditiveStep;
                                    }
                                } else {
                                    f[index] = timeColors[ind][0];
                                    f[index + 1] = timeColors[ind][1];
                                    f[index + 2] = timeColors[ind][2];
                                }
                            }
                            break;
                        case GrayTime: {
                            if (numEvents == 0) {
                                return;
                            }
                            final int grayTs0 = pkt.getFirstTimestamp();
                            final float grayDt = pkt.getDurationUs();
                            for (Object obj : pkt) {
                                BasicEvent e = (BasicEvent) obj;

                                int type = e.getType();
                                if (e.isSpecial()) {
                                    setSpecialCount(getSpecialCount() + 1);
                                    continue;
                                }
                                if ((displayX(e) == xsel) && (displayY(e) == ysel)) {
                                    playSpike(type);
                                }
                                int index = getPixMapIndex(displayX(e), displayY(e));
                                if (index < 0) {
                                    continue;
                                }
                                final float v = grayDt <= 0 ? 0.95f
                                        : (0.95f - (0.95f * ((e.timestamp - grayTs0) / grayDt)));
                                f[index] = v;
                                f[index + 1] = v;
                                f[index + 2] = v;
                            }
                        }
                        break;
                        case HotCode: {
                            checkEventCountMapAllocation();
                            colorContrastAdditiveStep = 1f / (colorScale);
                            final int width = getWidth();
                            for (Object obj : pkt) {
                                BasicEvent e = (BasicEvent) obj;

                                int type = e.getType();
                                if (e.isSpecial()) {
                                    setSpecialCount(specialCount + 1);
                                    continue;
                                }
                                if ((displayX(e) == xsel) && (displayY(e) == ysel)) {
                                    playSpike(type);
                                }
                                int index = getPixMapIndex(displayX(e), displayY(e));
                                if (index < 0) {
                                    continue;
                                }
                                final int pix = e.x + (e.y * width);
                                float count = eventCountMap[pix] + colorContrastAdditiveStep;
                                if (count > 1f) {
                                    count = 1f;
                                }
                                eventCountMap[pix] = count;
                                setHotCodeColor(f, index, count);
                            }
                        }
                        break;
                        case WhiteBackground:
                            colorContrastAdditiveStep = 1f / (colorScale);
                            for (Object obj : pkt) {
                                BasicEvent e = (BasicEvent) obj;

                                int type = e.getType();
                                if (e.isSpecial()) {
                                    setSpecialCount(specialCount + 1);
                                    continue;
                                }
                                if ((displayX(e) == xsel) && (displayY(e) == ysel)) {
                                    playSpike(type);
                                }
                                int ind = getPixMapIndex(displayX(e), displayY(e));
                                if (ind < 0) {
                                    continue;
                                }
                                if ((type != 0) || ignorePolarity) { // ON (or ignore polarity)
                                    f[ind + 1] += colorContrastAdditiveStep; // green up
                                    f[ind] -= colorContrastAdditiveStep;
                                    f[ind + 2] -= colorContrastAdditiveStep;
                                } else { // OFF
                                    f[ind] += colorContrastAdditiveStep; // red up
                                    f[ind + 1] -= colorContrastAdditiveStep;
                                    f[ind + 2] -= colorContrastAdditiveStep;
                                }
                            }
                            break;
                        case LeftRight:
                            // DavisRenderer / FlyEyeRenderer paints this mode.
                            break;
                        default:
                            // rendering method unknown, reset to default value
                            log.warning("colorMode " + colorMode + " unknown, reset to default value 0");
                            setColorMode(ColorMode.GrayLevel);
                    }
                }
            }

        } catch (ArrayIndexOutOfBoundsException e) {
            if ((chip.getFilterChain() != null)
                    && (chip.getFilterChain().getProcessingMode() != net.sf.jaer.eventprocessing.FilterChain.ProcessingMode.ACQUISITION)) { // only
                e.printStackTrace();
                log.warning(e.toString() + ": ChipRenderer.render(), some event out of bounds for this chip type?");
            }
        }
        pixmap.rewind();
        adaptRenderSkipping();
    }

    /**
     * Autoscales frame data so that max value is 1. If autoscale is disabled,
     * then values are just clipped to 0-1 range. If autoscale is enabled, then
     * gray is mapped back to gray and following occurs:
     * <p>
     * Global normalizer is tricky because we want to map max value to 1 OR min
     * value to 0, whichever is greater magnitude, max or min. ALSO, max and min
     * are distances from gray level in positive and negative directions. After
     * global normalizer is computed, all values are divided by normalizer in
     * order to keep gray level constant.
     *
     * @param fr the frame rgb data [y][x][rgb]
     * @param gray the gray level
     */
//    protected void autoScaleFrame(float[][][] fr, float gray) {
//        if (!autoscaleEnabled) {
//            return;
//        }
//        { // compute min and max values and divide to keep gray level constant
//            // float[] mx={Float.MIN_VALUE,Float.MIN_VALUE,Float.MIN_VALUE},
//            // mn={Float.MAX_VALUE,Float.MAX_VALUE,Float.MAX_VALUE};
//            float max = Float.NEGATIVE_INFINITY, min = Float.POSITIVE_INFINITY;
//            // max=max-.5f; // distance of max from gray
//            // min=.5f-min; // distance of min from gray
//            for (float[][] element : fr) {
//                for (float[] element2 : element) {
//                    for (int k = 0; k < 3; k++) {
//                        float f = element2[k] - gray;
//                        if (f > max) {
//                            max = f;
//                        } else if (f < min) {
//                            min = f;
//                        }
//                    }
//                }
//            }
//            // global normalizer here
//            // this is tricky because we want to map max value to 1 OR min value to 0, whichever is greater magnitude,
//            // max or min
//            // ALSO, max and min are distances from gray level in positive and negative directions
//            float m, b = gray; // slope/intercept of mapping function
//            if (max == min) {
//                return; // if max==min then no need to normalize or do anything, just paint gray
//            }
//            if (max > -min) { // map max to 1, gray to gray
//                m = (1 - gray) / (max);
//                b = gray - (gray * m);
//            } else { // map min to 0, gray to gray
//                m = gray / (-min);
//                b = gray - (gray * m);
//            } // float norm=(float)Math.max(Math.abs(max),Math.abs(min)); // norm is max distance from gray level
//            // System.out.println("norm="+norm);
////            if (colorMode != ColorMode.Contrast) {
////                autoScaleValue = Math.round(Math.max(max, -min) / colorContrastAdditiveStep); // this is value shown to user, colorContrastAdditiveStep was
////                // computed during rendering to be (usually)
////                // 1/colorScale
////            } else {
////                if (max > -min) {
////                    autoScaleValue = 1; // this is value shown to user, colorContrastAdditiveStep was computed during rendering to be
////                    // (usually) 1/colorScale
////                } else {
////                    autoScaleValue = -1; // this is value shown to user, colorContrastAdditiveStep was computed during rendering to be
////                    // (usually) 1/colorScale
////                }
////            }
//            // normalize all channels
//            for (int i = 0; i < fr.length; i++) {
//                for (int j = 0; j < fr[i].length; j++) {
//                    for (int k = 0; k < 3; k++) {
//                        float f = fr[i][j][k];
//                        float f2 = (m * f) + b;
//                        if (f2 < 0) {
//                            f2 = 0;
//                        } else if (f2 > 1) {
//                            f2 = 1; // shouldn't need this
//                        }
//                        fr[i][j][k] = f2;
//                    }
//                }
//            }
//        }
//    }
    private HashMap<Integer, float[][]> typeColorsMap = new HashMap<Integer, float[][]>();

    /**
     * Creates colors for each cell type (e.g. orientation) so that they are
     * spread over hue space in a manner to attempt to be maximally different in
     * hue.
     *
     * <p>
     * Subclasses can override this method to customize the colors drawn but the
     * subclasses should check if the color have been created since
     * checkTypeColors is called on every rendering cycle. This method should
     * first check if typeColorRGBComponents already exists and has the correct
     * number of elements. If not, allocate and populate typeColorRGBComponents
     * so that type t corresponds to typeColorRGBComponents[t][0] for red,
     * typeColorRGBComponents[t][1] for green, and typeColorRGBComponents[t][3]
     * for blue. It should also populate the Color[] typeColors.
     *
     * new code should use the #makeTypeColors method which caches the colors in
     * a HashMap by numbers of cell types
     *
     * @param numCellTypes the number of colors to generate
     * @see #typeColors
     * @see #typeColorRGBComponents
     */
    protected void checkTypeColors(int numCellTypes) {
        if ((typeColorRGBComponents == null) || (typeColorRGBComponents.length != numCellTypes)) {
            typeColorRGBComponents = new float[numCellTypes][3];
            setTypeColors(new Color[numCellTypes]);
            StringBuffer b = new StringBuffer("cell type rendering colors (type: rgb):\n");
            for (int i = 0; i < typeColorRGBComponents.length; i++) {
                int hueIndex = (int) Math.floor(((float) i / typeColorRGBComponents.length) * HUES.length);
                // float hue=(float)(numCellTypes-i)/(numCellTypes);
                float hue = HUES[hueIndex] / 255f;
                // hue=hue*hue;
                // Color c=space.fromCIEXYZ(comp);
                Color c = Color.getHSBColor(hue, 1, 1);
                getTypeColors()[i] = c;
                typeColorRGBComponents[i][0] = (float) c.getRed() / 255;
                typeColorRGBComponents[i][1] = (float) c.getGreen() / 255;
                typeColorRGBComponents[i][2] = (float) c.getBlue() / 255;
                JButton but = new JButton(" "); // TODO why is this button here? maybe to be used by some subclasses or
                // users?
                but.setBackground(c);
                but.setForeground(c);
                b.append(String.format("type %d: %.2f, %.2f, %.2f\n", i, typeColorRGBComponents[i][0], typeColorRGBComponents[i][1],
                        typeColorRGBComponents[i][2]));
            }
            log.info(b.toString());
        }
    }

    /**
     * Creates colors for each cell type (e.g. orientation) so that they are
     * spread over hue space in a manner to attempt to be maximally different in
     * hue.
     * <p>
     * Subclasses can override this method to customize the colors drawn but the
     * subclasses should check if the color have been created since
     * checkTypeColors is called on every rendering cycle. This method should
     * first check if typeColorRGBComponents already exists and has the correct
     * number of elements. If not, allocate and populate typeColorRGBComponents
     * so that type t corresponds to typeColorRGBComponents[t][0] for red,
     * typeColorRGBComponents[t][1] for green, and typeColorRGBComponents[t][3]
     * for blue. It should also populate the Color[] typeColors.
     *
     * @param numCellTypes the number of colors to generate
     * @return the float[][] of colors, each row of which is an RGB color
     * triplet in float 0-1 range for a particular cell type
     * @see #typeColors
     * @see #typeColorRGBComponents
     */
    public float[][] makeTypeColors(int numCellTypes) {
        float[][] colors = typeColorsMap.get(numCellTypes);
        if (colors == null) {
            colors = new float[numCellTypes][3];
            setTypeColors(new Color[numCellTypes]);
            for (int i = 0; i < numCellTypes; i++) {
                int hueIndex = (int) Math.floor(((float) i / numCellTypes) * HUES.length);
                float hue = HUES[hueIndex] / 255f;
                Color c = Color.getHSBColor(hue, 1, 1);
                colors[i][0] = (float) c.getRed() / 255;
                colors[i][1] = (float) c.getGreen() / 255;
                colors[i][2] = (float) c.getBlue() / 255;
            }
            typeColorsMap.put(numCellTypes, colors);
            return colors;
        }
        return typeColorsMap.get(numCellTypes);
    }

    /**
     * go on to next or previous rendering method
     *
     * @param forwards true for forwards, false for backwards
     */
    public synchronized void cycleColorMode(boolean forwards) {
        int m = indexOfColorMode(colorMode);
        if (m < 0) {
            m = 0;
        }
        if (forwards) {
            if (++m >= colorModes.length) {
                m = 0;
            }
        } else {
            if (--m < 0) {
                m = colorModes.length - 1;
            }
        }
        setColorMode(colorModes[m]);
    }

    private int indexOfColorMode(ColorMode mode) {
        for (int i = 0; i < colorModes.length; i++) {
            if (colorModes[i] == mode) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Color modes shown in the menu and cycled with the keyboard. FlyEye-only
     * modes are omitted for other chips.
     */
    protected ColorMode[] colorModesForChip() {
        List<ColorMode> list = new ArrayList<>();
        for (ColorMode m : ColorMode.values()) {
            if (m.isAvailableFor(chip)) {
                list.add(m);
            }
        }
        return list.toArray(new ColorMode[0]);
    }

    /**
     * returns the last packet rendered
     *
     * @return the last packet that was rendered
     */
    public EventPacket getPacket() {
        return packet;
    }

    public void setChip(AEChip chip) {
        this.chip = chip;
    }

    public AEChip getChip() {
        return chip;
    }

    public ColorMode getColorMode() {
        return colorMode;
    }

    public int getSubsampleThresholdEventCount() {
        return subsampleThresholdEventCount;
    }

    public boolean isIgnorePolarityEnabled() {
        return ignorePolarityEnabled;
    }

    public boolean isStereoEnabled() {
        return stereoEnabled;
    }

    public boolean isSubsamplingEnabled() {
        return subsamplingEnabled;
    }

    /**
     * Plays a single spike click and increments the selectedPixelEventCount
     * counter
     *
     * @param type 0 to play left, 1 to play right
     */
    protected void playSpike(int type) {
        if (spikeSound == null) {
            spikeSound = new SpikeSound();
        }
        spikeSound.play(type);
        selectedPixelEventCount++;
    }

    /**
     * Sets whether an external renderer adds data to the array and resets it
     *
     * @param extRender
     */
    public void setExternalRenderer(boolean extRender) {
        boolean old = this.externalRenderer;
        externalRenderer = extRender;
        getSupport().firePropertyChange(EVENT_EXTERNAL_RENDERER, old, extRender);
    }

    /**
     * Sets whether to ignore event polarity when rendering so that all event
     * types increase brightness
     *
     * @param ignorePolarityEnabled true to ignore
     */
    public void setIgnorePolarityEnabled(boolean ignorePolarityEnabled) {
        this.ignorePolarityEnabled = ignorePolarityEnabled;
    }

    private class ColorModeMenuItem extends JRadioButtonMenuItem {

        ColorMode mode;

        ColorModeMenuItem(ColorMode mode) {
            this.mode = mode;
            colorModeButtonGroup.add(this);
            setName(mode.name());
            setText(mode.name());
            setToolTipText(mode.description);
            addActionListener(new ActionListener() {
                @Override
                public void actionPerformed(ActionEvent e) {
                    log.info(String.format("Setting color mode to %s", mode.toString()));
                    setColorMode(mode);
                }
            });
        }
    }

    /**
     * Construct the popup menu to select color mode from all possible modes.
     *
     * @return the menu
     */
    private JMenu contructColorModeMenu() {
        JMenu menu = new JMenu(COLOR_MODE_MENU_TEXT);
        // GLCanvas is heavyweight; a lightweight submenu popup is hidden behind it
        // (same reason as ChipCanvas display-method menu).
        menu.getPopupMenu().setLightWeightPopupEnabled(false);
        for (ColorMode m : colorModes) {
            JMenuItem item = new ColorModeMenuItem(m);
            menu.add(item);
            colorModeButtonMap.put(m, item);
            if (colorMode == m) {
                item.setSelected(true);
            }
        }
        return menu;
    }

    /**
     * Return the popup menu to select color mode
     */
    public JMenu getColorModeMenu() {
        return colorModeMenu;
    }

    /**
     * Checks the radio item for {@code mode} after the current AWT event.
     * {@code c} / Ctrl+c run as a different menu item's accelerator; selecting
     * the radio item inside that action is overwritten when the menu closes.
     */
    private void selectColorModeMenuItem(final ColorMode mode) {
        final JMenuItem item = colorModeButtonMap.get(mode);
        if (item == null) {
            return;
        }
        SwingUtilities.invokeLater(() -> {
            if (this.colorMode == mode) {
                item.setSelected(true);
            }
        });
    }

    /**
     * @param colorMode the rendering method, e.g. gray, red/green, time
     * encoded.
     */
    public synchronized void setColorMode(ColorMode colorMode) {
        if (colorMode == null || !colorMode.isAvailableFor(chip)) {
            colorMode = ColorMode.GrayLevel;
        }
        ColorMode old = this.colorMode;
        this.colorMode = colorMode;
        selectColorModeMenuItem(colorMode);
        prefs.put("ChipRenderer.colorMode", colorMode.name());
        log.info(this.getClass().getSimpleName() + ": colorMode=" + colorMode);
        getSupport().firePropertyChange(EVENT_COLOR_MODE_CHANGE, old, colorMode);
        setGrayValue(this.colorMode.backgroundGrayLevel);
    }

    /**
     * After opening a recording, show the Tab View/Playback overlay
     * (color and accumulation method, plus c / t accelerators).
     */
    public void showRenderingModeTextOnAeViewer() {
        AEViewer viewer = chip.getAeViewer();
        if (viewer != null) {
            viewer.showViewAndPlaybackOverlay(AEViewer.FILE_OPEN_VIEW_PLAYBACK_OVERLAY_MS);
        }
    }

    /**
     * set the color scale. 1 means a single event is full scale, 2 means a
     * single event is half scale, etc. only applies to some rendering methods.
     *
     * @param colorScale the new color scale.
     */
    public void setColorScale(int colorScale) {
        if (colorScale < 1) {
            colorScale = 1;
        }
        if (colorScale > chip.getFullScaleForEventAccumulationRendering()) {
            colorScale = chip.getFullScaleForEventAccumulationRendering();
        }
        this.colorScale = colorScale;
        // we set eventContrast so that colorScale events takes us from .5 to 1, i.e., .5*(eventContrast^cs)=1, so eventContrast=2^(1/cs)
        eventContrast = (float) (Math.pow(2, 1.0 / colorScale)); // e.g. cs=1, eventContrast=2, cs=2, eventContrast=2^0.5, etc
        prefs.putInt("colorScale", colorScale);
    }

    /**
     * @return current color scale, full scale in events
     */
    public int getColorScale() {
        if (!autoscaleEnabled) {
            return colorScale;
        } else {
            return autoScaleValue;
        }
    }

    public void setStereoEnabled(boolean stereoEnabled) {
        this.stereoEnabled = stereoEnabled;
    }

    public void setSubsampleThresholdEventCount(int subsampleThresholdEventCount) {
        prefs.putInt("ChipRenderer.subsampleThresholdEventCount", subsampleThresholdEventCount);
        this.subsampleThresholdEventCount = subsampleThresholdEventCount;
    }

    public void setSubsamplingEnabled(boolean subsamplingEnabled) {
        this.subsamplingEnabled = subsamplingEnabled;
        prefs.putBoolean("ChipRenderer.subsamplingEnabled", subsamplingEnabled);
    }

    /**
     * @see AEChipRenderer#typeColorRGBComponents
     * @return a 2-d float array of color components. Each row of the array is a
     * 3-vector of RGB color components for rendering a particular cell type.
     */
    public float[][] getTypeColorRGBComponents() {
        checkTypeColors(chip.getNumCellTypes()); // should be efficient
        return typeColorRGBComponents;
    }

    /**
     * @see AEChipRenderer#typeColorRGBComponents
     */
    public void setTypeColorRGBComponents(float[][] typeColors) {
        this.typeColorRGBComponents = typeColors;
    }

    /**
     * @return @see AEChipRenderer#typeColors
     */
    public Color[] getTypeColors() {
        return typeColors;
    }

    /**
     * @param typeColors
     * @see AEChipRenderer#typeColors
     */
    public void setTypeColors(Color[] typeColors) {
        Color[] old = this.typeColors;
        this.typeColors = typeColors;
        getSupport().firePropertyChange(EVENT_TYPE_COLORS, old, this.typeColors);

    }

    /**
     * @return the specialCount
     */
    public int getSpecialCount() {
        return specialCount;
    }

    /**
     * @param specialCount the specialCount to set
     */
    public void setSpecialCount(int specialCount) {
        this.specialCount = specialCount;
    }

    public void incrementSpecialCount(int specialCountInc) {
        this.specialCount += specialCountInc;
    }

    @Override
    public void propertyChange(PropertyChangeEvent pce) {
        if (null != pce.getPropertyName())//        log.info(pce.toString());
        {
            switch (pce.getPropertyName()) {
                case AEInputStream.EVENT_REWOUND:
                    resetFrame(grayValue);
                    break;
                case EVENT_COLOR_MODE_CHANGE:
                    resetFrame(getGrayValue());
                    break;
                case EVENT_SET_GRAYLEVEL:
                    resetFrame(getGrayValue());
                    break;
                case EVENT_SET_BACKGROUND:
                    resetFrame(getGrayValue());
                    break;
                default:
                    break;
            }
        }
    }

    /**
     * True when the pixmap should be cleared before drawing the next packet(s).
     * Sliding window always rebuilds from the FIFO; fading and accumulation keep
     * prior values (fading attenuates them in {@link #preparePixmapForIncomingEvents}).
     */
    protected boolean shouldResetPixmapBeforeRender() {
        if (externalRenderer) {
            return false;
        }
        if (resetAccumulationFlag) {
            return true;
        }
        if (isSlidingWindowEnabled()) {
            return true;
        }
        return !accumulateEnabled && !isFadingEnabled();
    }

    /**
     * Resets or fades the pixmap once per render call, before events are drawn.
     * Matches {@link DavisRenderer} behavior for pure DVS chips.
     */
    protected void preparePixmapForIncomingEvents(EventPacket packet) {
        if (shouldResetPixmapBeforeRender()) {
            final float bg = packet.getNumCellTypes() > 2 ? 0f : getGrayValue();
            resetFrame(bg);
            resetAccumulationFlag = false;
        } else if (isFadingEnabled() && !isSlidingWindowEnabled()) {
            fadeFrame();
        }
    }

    @Override
    synchronized public void resetFrame(float value) {
        super.resetFrame(value);
        resetEventCountMap();
    }

    /** Allocates {@link #eventCountMap} to match current chip size. */
    protected void checkEventCountMapAllocation() {
        final int n = getWidth() * getHeight();
        if (n <= 0) {
            return;
        }
        if ((eventCountMap == null) || (eventCountMap.length != n)) {
            eventCountMap = new float[n];
        }
    }

    /** Clears HotCode per-pixel counts (called when the pixmap is reset). */
    protected void resetEventCountMap() {
        if (eventCountMap != null) {
            Arrays.fill(eventCountMap, 0f);
        }
    }

    /**
     * Maps a HotCode event-count fraction in [0,1] into RGB at pixmap {@code index}.
     * Full scale (1) is white. Below that, counts are remapped by {@code colorScale} so
     * the first event is blue and the last step before full scale is red — otherwise with
     * moderate FS the first discrete step already skips past blue.
     */
    protected void setHotCodeColor(float[] map, int index, float count) {
        if (count >= 1f) {
            map[index] = 1f;
            map[index + 1] = 1f;
            map[index + 2] = 1f;
            return;
        }
        // count = k/colorScale for integer event levels k.
        // Remap so k=1 → blue (t=0) and k=colorScale-1 → red (t=1).
        final int scale = Math.max(1, getColorScale());
        final float t;
        if (scale <= 2) {
            // Only one color before white: use mid-ramp (green/yellow).
            t = 0.5f;
        } else {
            float tr = (count * scale - 1f) / (scale - 2f);
            if (tr < 0f) {
                tr = 0f;
            } else if (tr > 1f) {
                tr = 1f;
            }
            t = tr;
        }
        int ind = (int) Math.floor(((NUM_TIME_COLORS - 1) * t));
        if (ind < 0) {
            ind = 0;
        } else if (ind >= hotCodeColors.length) {
            ind = hotCodeColors.length - 1;
        }
        map[index] = hotCodeColors[ind][0];
        map[index + 1] = hotCodeColors[ind][1];
        map[index + 2] = hotCodeColors[ind][2];
    }

    /**
     * Fades frame data toward the background gray level.
     */
    protected void fadeFrame() {
        if (!isFadingEnabled()) {
            return;
        }
        if (chip.getAeViewer() != null && chip.getAeViewer().isPaused()) {
            return;
        }
        float fadeBy = computeFadingFactor();

        float[] fr = getPixmapArray();
        for (int i = 0; i < fr.length; i++) {

            fr[i] = fadeToGray(fr[i], fadeBy, grayValue);
        }
        // HotCode stores counts separately (no alpha channel); fade them toward 0.
        if ((colorMode == ColorMode.HotCode) && (eventCountMap != null)) {
            for (int i = 0; i < eventCountMap.length; i++) {
                eventCountMap[i] *= fadeBy;
            }
        }
    }

    /**
     * Set true to make the rendering accumulate and fade or false if should
     * just render last slice from gray level
     *
     * @param fadingEnabled the fadingEnabled to set
     */
    public void setFadingEnabled(boolean fadingEnabled) {
        boolean old = this.fadingEnabled;
        log.info(String.format("Set fading=%s", fadingEnabled));
        this.fadingEnabled = fadingEnabled;
        prefs.putBoolean("fadingEnabled", fadingEnabled);
        getSupport().firePropertyChange("fadingEnabled", old, fadingEnabled);
        if (fadingEnabled && slidingWindowEnabled) {
            toggleSlidingWindowAction.actionPerformed(null);
        }
        updateContrastActions();
    }

    /**
     * Returns true if the rendering should accumulate and fade or false if just
     * last slice is rendered
     *
     * @return the fadingEnabled
     */
    public boolean isFadingEnabled() {
        return fadingEnabled;
    }

    /**
     * Set true to make the rendering accumulate and fade or false if should
     * just render last slice from gray level
     *
     * @param slidingWindowEnabled the fadingEnabled to set
     */
    synchronized public void setSlidingWindowEnabled(boolean slidingWindowEnabled) {
        boolean old = this.slidingWindowEnabled;
        log.info(String.format("Set slidingWindowEnabled=%s", slidingWindowEnabled));
        this.slidingWindowEnabled = slidingWindowEnabled;
        prefs.putBoolean("slidingWindowEnabled", slidingWindowEnabled);
        getSupport().firePropertyChange("slidingWindowEnabled", old, slidingWindowEnabled);
        if (slidingWindowEnabled && fadingEnabled) {
            toggleFadingAction.actionPerformed(null);
        }
        slidingWindowPacketFifo.clear();
        updateContrastActions();
    }

    /**
     * Returns true if the rendering should accumulate and fade or false if just
     * last slice is rendered
     *
     * @return the fadingEnabled
     */
    public boolean isSlidingWindowEnabled() {
        return slidingWindowEnabled;
    }

    /**
     * @return the fadingOrSlidingFrames
     */
    public int getFadingOrSlidingFrames() {
        return fadingOrSlidingFrames;
    }

    /**
     * @param fadingOrSlidingFrames the fadingOrSlidingFrames to set
     */
    synchronized public void setFadingOrSlidingFrames(int fadingOrSlidingFrames) {
        if (fadingOrSlidingFrames < 1) {
            fadingOrSlidingFrames = 1;
        } else if (fadingOrSlidingFrames > 64) {
            fadingOrSlidingFrames = 64;
        }
        this.fadingOrSlidingFrames = fadingOrSlidingFrames;
        if (isSpaceTimeRollingDisplayActive()) {
            log.info("Space-time rolling: " + SpaceTimeRollingEventDisplayMethod.formatStatusLog((AEChip) chip, fadingOrSlidingFrames));
        } else {
            log.info(String.format("Set fading or sliding frames to %d which multiples past frame by %.2f when fading, or renders %d past frames if slidingWindowEnabled", fadingOrSlidingFrames, computeFadingFactor(), fadingOrSlidingFrames));
        }
        prefs.putInt("fadingFrames", fadingOrSlidingFrames);
        slidingWindowPacketFifo.setWindowSize(fadingOrSlidingFrames);
    }

    private boolean isSpaceTimeRollingDisplayActive() {
        if (chip.getCanvas() == null) {
            return false;
        }
        DisplayMethod displayMethod = chip.getCanvas().getDisplayMethod();
        return displayMethod instanceof SpaceTimeRollingEventDisplayMethod;
    }

    /**
     * Refreshes Up/Down contrast menu labels after display method changes.
     */
    public void refreshContrastActionLabels() {
        updateContrastActions();
    }

    /**
     * Computes how much to fade the old rendering values
     *
     * @return 1 if fadingEnabled=false, otherwise how much to fade current
     * values by, depending on fadingOrSlidingFrames. If
     * fadingOrSlidingFrames=1, then previous frame is multiplied by 1-1/2=.5,
     * if 2, then 1-1/3=.76, if 3, then 1-1/4=.75 etc.
     */
    protected float computeFadingFactor() {
        if (!isFadingEnabled()) {
            return 1;
        }
        float fadeTo = 1 - 1f / (fadingOrSlidingFrames + .25f); // TODO make it really depend on rendering rate
        return fadeTo;
    }

    /**
     * Computes the IIR tau of the current fading based on measured actual
     * rendering rate
     *
     * @return tau in seconds
     */
    protected float computeFadingTauS() {
        float renderingFps = chip.getAeViewer().getFrameRater().getAverageFPS();
        if (Float.isNaN(renderingFps)) {
            return Float.NaN;
        }
        float tau = 1 / ((1 - computeFadingFactor()) * renderingFps);
        return tau;
    }

    /**
     * Return a general description of rendering mode
     *
     * @return the string description
     */
    public String getDescription() {
        return colorMode.toString() + " with full scale " + getColorScale() + " events";
    }

    private String getFadingDescription() {
        return String.format("Fading level %d with tau=%ss", getFadingOrSlidingFrames(), fmt.format(computeFadingTauS()));
    }

    private String getSlidingWindowDescription() {
        float ms = (chip.getAeViewer().getAePlayer().getTimesliceUs() / 1e6f) * getFadingOrSlidingFrames();
        return String.format("Sliding window with %d frames (%ss)", getFadingOrSlidingFrames(), fmt.format(ms));
    }

    /**
     * Computes how much to step R,G,and B values for methods that show linear
     * contrast like gray and red/green
     *
     * @return the step size, computed from step = 1 - 1f / (getColorScale() +
     * 1)
     */
    protected float computeColorContrastAdditiveStep() {
//        if (isFadingEnabled()) {
//            return 1;
//        }
        if (chip.getAeViewer() == null) {
            return 1;
        }
//        if (chip.getAeViewer().isPaused()) {
//            return 1;
//        }
        float step = 2f / (getColorScale() + 1); // TODO make it really depend on rendering rate
        return step;
    }

    /**
     * Fades existing RGB rendering value towards gray by the amount fadeBy (1
     * to not fade, 0 to fade completely to gray)
     *
     * @param v current R,G, or B value
     * @param fadeBy factor by which to fade, 1 to not fade, 0 to completely
     * fade
     * @param gray the gray level to fade towards
     * @return the new pixel RGB value
     */
    protected final float fadeToGray(float v, float fadeBy, float gray) {
        v = (v - gray) * fadeBy + gray;
//        if (Math.abs(v - gray) < 1 / 255f) {
//            v = gray;
//        }
        return v;
    }

    private void updateContrastActions() {
        if (isSpaceTimeRollingDisplayActive()) {
            increaseContrastAction.setName("Lengthen time window");
            decreaseContrastAction.setName("Shorten time window");
        } else if (!isFadingEnabled() && !isSlidingWindowEnabled()) {
            increaseContrastAction.setName("Increase event contrast");
            decreaseContrastAction.setName("Decrease event contrast");
        } else if (isFadingEnabled()) {
            increaseContrastAction.setName("Lengthen fading");
            decreaseContrastAction.setName("Shorten fading");
        } else if (isSlidingWindowEnabled()) {
            increaseContrastAction.setName("Lengthen sliding window");
            decreaseContrastAction.setName("Shorten sliding window");
        }
    }

    abstract public class MyAction extends AbstractAction {

        protected final String path = "/net/sf/jaer/graphics/icons/";

        public MyAction() {
            super();
        }

        public MyAction(String name) {
            putValue(Action.NAME, name);
            putValue("hideActionText", "true");
            putValue(Action.SHORT_DESCRIPTION, name);
        }

        public MyAction(String name, String tooltip) {
            putValue(Action.NAME, name);
            putValue("hideActionText", "true");
            putValue(Action.SHORT_DESCRIPTION, tooltip);
        }

        protected void showAction() {
            if (chip.getAeViewer() != null) {
                chip.getAeViewer().showActionText((String) getValue(Action.SHORT_DESCRIPTION));
            }
        }

        protected void showAction(String s) {
            if (chip.getAeViewer() != null && s != null) {
                chip.getAeViewer().showActionText(s);
            }
        }

        /**
         * Sets the name, which is the menu item string
         *
         * @param name
         */
        public void setName(String name) {
            putValue(Action.NAME, name);
        }
    }

    final public class ToggleAccumulation extends MyAction {

        public ToggleAccumulation() {
            super("Accumulate", "<html>Toggles continuously accumulating events without resetting)");
            putValue(ACCELERATOR_KEY, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_P, 0));
            putValue(Action.SELECTED_KEY, isAccumulateEnabled());
        }

        @Override
        public void actionPerformed(ActionEvent e) {

            setAccumulateEnabled(!isAccumulateEnabled());
            putValue(Action.SELECTED_KEY, isAccumulateEnabled());
            showAction();
        }

        @Override
        protected void showAction() {
            if (!isAccumulateEnabled()) {
                showAction("Accumulation disabled");
            } else {
                showAction("Accumulation enabled");
            }
        }

    }

    final public class ToggleFadingAction extends MyAction {

        public ToggleFadingAction() {
            super("Fade", "<html>Fade away display of past frames according to color scale."
                    + "<p>To change the amount of fading with the UP and DOWN arrow keys."
                    + "<p>Ajust contrast of events by disabling <i>Fade</i> mode and using UP and DOWN arrow keys.");
            putValue(ACCELERATOR_KEY, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_P, java.awt.event.InputEvent.CTRL_DOWN_MASK));
            putValue(Action.SELECTED_KEY, isFadingEnabled());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            setFadingEnabled(!isFadingEnabled());
            putValue(Action.SELECTED_KEY, isFadingEnabled());
            showAction();
        }

        @Override
        protected void showAction() {
            if (!isFadingEnabled()) {
                showAction("Fading disabled");
            } else {
                float fadingTauS = computeFadingTauS();
                showAction(getFadingDescription());
                updateContrastActions();
            }
        }

    }

    final public class ToggleSlidingWindowAction extends MyAction {

        public ToggleSlidingWindowAction() {
            super("Sliding Window", "<html>Frames are rendered using past <i>N</i> packets using a FIFO.<p>Adjust <i>N</i> by UP and DOWN arrow key."
                    + "<p>Ajust contrast of events by disabling <i>Sliding Window</i> mode and using UP and DOWN arrow keys.");
            putValue(ACCELERATOR_KEY,
                    javax.swing.KeyStroke.getKeyStroke(
                            java.awt.event.KeyEvent.VK_P,
                            java.awt.event.InputEvent.CTRL_DOWN_MASK | java.awt.event.InputEvent.ALT_DOWN_MASK
                    )
            );
            putValue(Action.SELECTED_KEY, isSlidingWindowEnabled());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            setSlidingWindowEnabled(!isSlidingWindowEnabled());
            putValue(Action.SELECTED_KEY, isSlidingWindowEnabled());
            showAction();
        }

        @Override
        protected void showAction() {
            if (!isSlidingWindowEnabled()) {
                showAction("Sliding window disabled");
            } else {
                showAction(getSlidingWindowDescription());
            }
        }

    }

    final public class IncreaseContrastAction extends MyAction {

        public IncreaseContrastAction() {
            super("Increase contrast", "<html>Increase constrast or shorten fading of display <br>(or spin mouse wheel)<p>To modify contrast of each event (FS=XX),"
                    + "<br>disable fading (ctrl-p).");
            putValue(ACCELERATOR_KEY, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_UP, 0));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            int modifiers = e.getModifiers();
            if (isFadingEnabled() || isSlidingWindowEnabled() || chip.getCanvas().getDisplayMethod() instanceof SpaceTimeRollingEventDisplayMethod) {
                if ((modifiers & ActionEvent.ALT_MASK) == 0) {
                    setFadingOrSlidingFrames(getFadingOrSlidingFrames() + 1);
                } else {
                    setColorScale(getColorScale() - 1);
                }
            } else {
                setColorScale(getColorScale() - 1);
            }
            showAction();
        }

        @Override
        protected void showAction() {
            if (isSpaceTimeRollingDisplayActive()) {
                showAction(SpaceTimeRollingEventDisplayMethod.formatStatusOverlay((AEChip) chip, getFadingOrSlidingFrames()));
            } else if (!isFadingEnabled() && !isSlidingWindowEnabled()) {
                showAction(String.format("Increase DVS contrast to %d events full scale", getColorScale()));
            } else if (isFadingEnabled()) {
                showAction(String.format("Lengthen fading to %s", getFadingDescription()));
            } else if (isSlidingWindowEnabled()) {
                showAction(String.format("Lengthen %s", getSlidingWindowDescription()));
            }
        }
    }

    final public class DecreaseContrastAction extends MyAction {

        public DecreaseContrastAction() {
            super("Decrease contrast", "<html>Descrease constrast or lengthen fading/sliding window of display <br>(or spin mouse wheel)<p>To modify contrast of each event (FS=XX),"
                    + "<br>disable fading (ctrl-p).");
            putValue(ACCELERATOR_KEY, javax.swing.KeyStroke.getKeyStroke(java.awt.event.KeyEvent.VK_DOWN, 0));
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            int modifiers = e.getModifiers();
            if (isFadingEnabled() || isSlidingWindowEnabled() || chip.getCanvas().getDisplayMethod() instanceof SpaceTimeRollingEventDisplayMethod) {
                if ((modifiers & ActionEvent.ALT_MASK) == 0) {
                    setFadingOrSlidingFrames(getFadingOrSlidingFrames() - 1);
                } else {
                    setColorScale(getColorScale() + 1);
                }
            } else { // if ctl key, then increase color scale
                setColorScale(getColorScale() + 1);
            }
            showAction();
        }

        @Override
        protected void showAction() {
            if (isSpaceTimeRollingDisplayActive()) {
                showAction(SpaceTimeRollingEventDisplayMethod.formatStatusOverlay((AEChip) chip, getFadingOrSlidingFrames()));
            } else if (!isFadingEnabled() && !isSlidingWindowEnabled()) {
                showAction(String.format("Decrease DVS contrast to %d events full scale", getColorScale()));
            } else if (isFadingEnabled()) {
                showAction(String.format("Shorten fading to %s", getFadingDescription()));
            } else if (isSlidingWindowEnabled()) {
                showAction(String.format("Shorten %s", getSlidingWindowDescription()));
            }
        }
    }

    /**
     * Ring buffer of {@link EventPacket} references for sliding-window rendering.
     * <p>
     * Each slot permanently holds one reusable {@link EventPacket} buffer (with
     * prefilled {@link BasicEvent} objects). On each frame the live packet from
     * the extractor is <em>not</em> stored by reference: jAER reuses the same
     * packet and the same event object instances every frame
     * ({@link net.sf.jaer.chip.TypedEventExtractor#out}), so
     * {@link EventPacket#appendCopyOfEventReferences} would alias mutable
     * objects and corrupt history on the next extract. Instead, event
     * <em>fields</em> are copied into the slot's owned prefilled events via
     * {@link BasicEvent#copyFrom} — the standard jAER output-packet idiom with
     * no per-event allocation.
     *
     * @param <E> the type of events the packets hold
     */
    protected class SlidingWindowEventPacketFifo<E extends BasicEvent> implements Iterable<EventPacket> {

        private EventPacket[] slots;
        /** Index of the next slot to overwrite (oldest entry when full). */
        private int writeIndex;
        /** Number of valid slots, at most {@link #slots}.length. */
        private int count;

        public SlidingWindowEventPacketFifo() {
            setWindowSize(fadingOrSlidingFrames);
        }

        /**
         * Resizes the window while keeping existing slot buffers (and their
         * capacities) when possible.
         */
        public void setWindowSize(int windowSize) {
            windowSize = Math.max(1, windowSize);
            if (slots != null && windowSize == slots.length) {
                return;
            }
            final EventPacket[] newSlots = new EventPacket[windowSize];
            if (slots != null) {
                System.arraycopy(slots, 0, newSlots, 0, Math.min(slots.length, windowSize));
            }
            slots = newSlots;
            if (writeIndex >= windowSize) {
                writeIndex = 0;
            }
            count = countPopulatedSlots();
        }

        public void clear() {
            writeIndex = 0;
            count = 0;
        }

        /**
         * Retains this frame in the next ring slot. The slot {@link EventPacket}
         * reference is reused; only event fields are transferred from the live
         * input packet.
         */
        public boolean add(EventPacket element) {
            EventPacket slot = slots[writeIndex];
            if (slot == null || !usesSameEventClass(slot, element)) {
                slot = createPacketForElement(element);
                slots[writeIndex] = slot;
            }
            transferEventFields(slot, element);
            writeIndex = (writeIndex + 1) % slots.length;
            count = countPopulatedSlots();
            return true;
        }

        /** Slots that have been allocated at least once. */
        private int countPopulatedSlots() {
            if (slots == null) {
                return 0;
            }
            int n = 0;
            for (EventPacket slot : slots) {
                if (slot != null) {
                    n++;
                }
            }
            return n;
        }

        /**
         * Copies event fields from {@code source} into {@code slot}'s prefilled
         * event objects. Does not allocate new event instances.
         */
        private void transferEventFields(EventPacket slot, EventPacket source) {
            slot.clear();
            final int n = source.getSize();
            if (n == 0) {
                return;
            }
            slot.allocate(n);
            final BasicEvent[] src = source.getElementData();
            final BasicEvent[] dst = slot.getElementData();
            for (int i = 0; i < n; i++) {
                dst[i].copyFrom(src[i]);
            }
            slot.setSize(n);
        }

        private EventPacket createPacketForElement(EventPacket element) {
            if (ApsDvsEvent.class.isAssignableFrom(element.getEventClass())) {
                return new ApsDvsEventPacket<>(ApsDvsEvent.class);
            }
            return new EventPacket<>(element.getEventClass());
        }

        private boolean usesSameEventClass(EventPacket slot, EventPacket element) {
            return slot.getEventClass() == element.getEventClass();
        }

        @Override
        public Iterator<EventPacket> iterator() {
            return new Iterator<EventPacket>() {
                private int remaining = count;
                private int index = count < slots.length ? 0 : writeIndex;

                @Override
                public boolean hasNext() {
                    return remaining > 0;
                }

                @Override
                public EventPacket next() {
                    while (remaining > 0) {
                        final EventPacket packet = slots[index];
                        index = (index + 1) % slots.length;
                        remaining--;
                        if (packet != null) {
                            return packet;
                        }
                    }
                    throw new NoSuchElementException();
                }
            };
        }
    }

//    protected void addSlidingWindowPacket(EventPacket pkt) {
//        EventPacket<TypedEvent> packetCopy = new EventPacket();
//        packetCopy.allocate(pkt.getSize());
//        for (Object e : pkt) {
//            packetCopy.appendOfEvent((TypedEvent) e);
//        }
//        slidingWindowPacketFifo.add(packetCopy);
//    }
    
    /**
     * Clears per-packet skip state; call at start of each ViewLoop iteration.
     */
    public void clearPacketRenderSkipDecision() {
        packetRenderSkipDecision = null;
    }

    /**
     * True when adaptive render skipping is enabled (max skip &gt; 0).
     */
    public boolean isAdaptiveRenderSkippingEnabled() {
        return skipFrameRenderingNumberMax > 0;
    }

    /**
     * True when the ViewLoop should decide skip once per packet (pure DVS and
     * non-frame Davis display). APS frame display uses per-frame skip in
     * updateFrameBuffer(). Playback never skips pixmap frames; ARS thins events
     * in AEDAT-4 extract instead.
     */
    public boolean isPacketLevelRenderSkipping() {
        return isAdaptiveRenderSkippingEnabled() && !isPlaybackPlayMode();
    }

    /**
     * Advance skip state once per packet in ViewLoop. Returns true if extract
     * and render should be skipped for this packet.
     */
    public boolean advanceSkipRenderSlot() {
        if (isPlaybackPlayMode()) {
            packetRenderSkipDecision = Boolean.FALSE;
            return false;
        }
        final boolean skip = computeAndAdvanceSkipRenderSlot();
        packetRenderSkipDecision = skip;
        return skip;
    }

    /**
     * Skips frames if enabled in AEViewer
     *
     * @return true to skip rendering this frame
     */
    protected boolean skipFrame() {
        if (isPlaybackPlayMode()) {
            return false;
        }
        if (packetRenderSkipDecision != null) {
            return packetRenderSkipDecision;
        }
        return computeAndAdvanceSkipRenderSlot();
    }

    private boolean isPlaybackPlayMode() {
        return chip.getAeViewer() != null
                && chip.getAeViewer().getPlayMode() == AEViewer.PlayMode.PLAYBACK;
    }

    private boolean computeAndAdvanceSkipRenderSlot() {
        if (skipFrameRenderingNumberCurrent > 0 && skipFramesCounter > 0) {
            skipFramesCounter--;
            return true;
        }
        skipFramesCounter = skipFrameRenderingNumberCurrent;
        return false;
    }
    
    
    protected boolean skipApsEvent(){
        if (isPlaybackPlayMode()) {
            return false;
        }
        return skipFramesCounter>0;
    }
    
    protected void adaptRenderSkipping() {
        if (skipFrameRenderingNumberMax == 0) {
            skipFrameRenderingNumberCurrent = 0;
            return;
        }
        final AEViewer viewer = chip.getAeViewer();
        if (viewer == null || viewer.isPaused()) {
            return;
        }
        // Reverse playback is for inspection; pack every event.
        if (viewer.getPlayMode() == AEViewer.PlayMode.PLAYBACK
                && (viewer.getAePlayer() == null || !viewer.getAePlayer().isPlayingForwards())) {
            skipFrameRenderingNumberCurrent = 0;
            skipFramesCounter = 0;
            return;
        }
        if (skipFrameRenderingLPFilter == null) {
            skipFrameRenderingLPFilter = new LowpassFilter(AEViewer.FPS_LOWPASS_FILTER_TIMECONSTANT_MS);
        }
        int oldSkip = getSkipFrameRenderingNumberCurrent();
        int newSkip = oldSkip;

        final float loopLoad = viewer.getFrameRater().getLastLoopLoad();
        if (!viewer.getFrameRater().isPeriodFilterInitialized()) {
            return;
        }
        // Use loop load only; comparing average FPS to desired FPS falsely overloads when
        // the pipeline intentionally runs below target (e.g. 30/48 fps with low event rate).
        final boolean overloaded = loopLoad > 1.05f;
        final boolean underloaded = loopLoad < 0.80f;
        if (overloaded) {
            if (oldSkip == 0) {
                newSkip = loopLoad > 1.5f ? 2 : 1;
            } else {
                newSkip = Math.round((2 * oldSkip) + 1);
            }
            if (newSkip > getSkipFrameRenderingNumberMax()) {
                newSkip = getSkipFrameRenderingNumberMax();
            }
        } else if (underloaded) {
            if (loopLoad < 0.35f) {
                newSkip = 0;
            } else if (oldSkip <= 1) {
                newSkip = 0;
            } else {
                newSkip = (oldSkip + 1) / 2;
            }
        }
        skipFrameRenderingNumberCurrent = Math.round(skipFrameRenderingLPFilter.filter(newSkip,
                (int) (System.nanoTime() / 1000L)));
        if (log.isLoggable(Level.FINE)
                && viewer.getPlayMode() == AEViewer.PlayMode.PLAYBACK
                && skipFrameRenderingNumberCurrent != oldSkip) {
            log.fine(String.format("ARS adapt playback skip %d -> %d (want %d load=%.2f max=%d)",
                    oldSkip, skipFrameRenderingNumberCurrent, newSkip, loopLoad,
                    getSkipFrameRenderingNumberMax()));
        }
    }
    
        /**
     * @return the skipFrameRenderingNumberMax
     */
    public int getSkipFrameRenderingNumberMax() {
        return skipFrameRenderingNumberMax;
    }

    /**
     * Returns the persistent ARS maximum, including while ARS is disabled.
     */
    public int getConfiguredSkipFrameRenderingNumberMax() {
        return configuredSkipFrameRenderingNumberMax;
    }

    /**
     * Changes and persists the ARS maximum without changing its enabled state.
     */
    public void setConfiguredSkipFrameRenderingNumberMax(int maximum) {
        configuredSkipFrameRenderingNumberMax = Math.max(1, maximum);
        prefs.putInt(PREF_SKIP_PACKETS_RENDERING_MAX, configuredSkipFrameRenderingNumberMax);
        if (isAdaptiveRenderSkippingEnabled()) {
            skipFrameRenderingNumberMax = configuredSkipFrameRenderingNumberMax;
        }
    }

    /**
     * Enables/disables ARS while retaining the configured maximum.
     */
    public void setAdaptiveRenderSkippingEnabled(boolean enabled) {
        prefs.putBoolean(PREF_ADAPTIVE_RENDER_SKIPPING_ENABLED, enabled);
        skipFrameRenderingNumberMax = enabled ? configuredSkipFrameRenderingNumberMax : 0;
        if (!enabled) {
            skipFrameRenderingNumberCurrent = 0;
            skipFramesCounter = 0;
        }
    }

    /**
     * Jump skip to max so the next packets skip pixmap render (recording / overload).
     * {@link #adaptRenderSkipping()} can lower it again if the loop is idle.
     */
    public void boostSkipToMaximum() {
        if (skipFrameRenderingNumberMax <= 0) {
            return;
        }
        skipFrameRenderingNumberCurrent = skipFrameRenderingNumberMax;
        skipFramesCounter = skipFrameRenderingNumberCurrent;
    }

    /**
     * @return the skipFramesCounter
     */
    public int getSkipPacketsRenderingCount() {
        return skipFramesCounter;
    }

    /**
     * @param skipPacketsRenderingCount the skipFramesCounter to set
     */
    public void setSkipPacketsRenderingCount(int skipPacketsRenderingCount) {
        this.skipFramesCounter = skipPacketsRenderingCount;
    }

    /**
     * @return the skipFrameRenderingNumberCurrent
     */
    public int getSkipFrameRenderingNumberCurrent() {
        return skipFrameRenderingNumberCurrent;
    }

    /**
     * @param skipFrameRenderingNumberMax the skipFrameRenderingNumberMax to set
     */
    public void setSkipFrameRenderingNumberMax(int skipFrameRenderingNumberMax) {
        setSkipFrameRenderingNumberMax(skipFrameRenderingNumberMax, true);
    }

    /**
     * @param skipFrameRenderingNumberMax the skipFrameRenderingNumberMax to set
     * @param persist when false, only changes runtime state (e.g. temporary on for recording)
     */
    public void setSkipFrameRenderingNumberMax(int skipFrameRenderingNumberMax, boolean persist) {
        if (persist) {
            if (skipFrameRenderingNumberMax > 0) {
                configuredSkipFrameRenderingNumberMax = skipFrameRenderingNumberMax;
                prefs.putInt(PREF_SKIP_PACKETS_RENDERING_MAX, configuredSkipFrameRenderingNumberMax);
            }
            prefs.putBoolean(PREF_ADAPTIVE_RENDER_SKIPPING_ENABLED, skipFrameRenderingNumberMax > 0);
        }
        this.skipFrameRenderingNumberMax = Math.max(0, skipFrameRenderingNumberMax);
        if (skipFrameRenderingNumberMax == 0) {
            skipFrameRenderingNumberCurrent = 0;
            skipFramesCounter = 0;
        }
    }



}
