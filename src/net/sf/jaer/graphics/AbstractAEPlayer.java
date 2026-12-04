/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */
package net.sf.jaer.graphics;

import java.awt.Component;
import java.awt.Cursor;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.beans.PropertyChangeListener;
import java.beans.PropertyChangeSupport;
import java.io.IOException;
import java.util.logging.Logger;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.JFileChooser;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.eventio.AEFileInputStreamInterface;
import net.sf.jaer.util.EngineeringFormat;

import javax.swing.*;
import javax.swing.filechooser.FileNameExtensionFilter;
import java.io.File;
import java.util.logging.Level;
import java.util.prefs.Preferences;
import net.sf.jaer.JaerConstants;
import net.sf.jaer.SyncPlayer;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.eventio.AEFileInputStream;
import net.sf.jaer.eventio.aedat4.Aedat4FileInputStream;
import net.sf.jaer.eventprocessing.filter.AreaEventCountExposer;

/**
 * Base class for AEPlayers for playing back AER data files that implements some
 * parts of the interface.
 *
 * @author tobi
 *
 * This is part of jAER
 * <a href="http://jaerproject.net/">jaerproject.net</a>, licensed under the
 * LGPL (<a
 * href="http://en.wikipedia.org/wiki/GNU_Lesser_General_Public_License">http://en.wikipedia.org/wiki/GNU_Lesser_General_Public_License</a>.
 */
public abstract class AbstractAEPlayer {

    protected AEViewer viewer = null;
    protected static Logger log = Logger.getLogger("net.sf.jaer");
    public Preferences prefs = JaerConstants.PREFS_ROOT.node("AEViewer");
    /**
     * The AE file input stream.
     */
    protected AEFileInputStreamInterface aeInputStream = null;
    /**
     * The input file.
     */
    protected File inputFile = null;
    public final PausePlayAction pausePlayAction = new PausePlayAction();
    public final PlayAction playAction = new PlayAction();
    public final PlayBackwardsAction playBackwardsAction = new PlayBackwardsAction();
    public final PauseAction pauseAction = new PauseAction();
    public final RewindAction rewindAction = new RewindAction();
    public final AccumulationIncreaseAction fasterAction = new AccumulationIncreaseAction();
    public final AccumulationDecreaseAction slowerAction = new AccumulationDecreaseAction();
    public final CoarseAccumulationIncreaseAction coarseFasterAction = new CoarseAccumulationIncreaseAction();
    public final CoarseAccumulationDecreaseAction coarseSlowerAction = new CoarseAccumulationDecreaseAction();
    public final ReverseAction reverseAction = new ReverseAction();
    public final StepForwardAction stepForwardAction = new StepForwardAction();
    public final StepBackwardAction stepBackwardAction = new StepBackwardAction();
    public final JogForwardAction jogForwardAction = new JogForwardAction();
    public final JogBackwardAction jogBackwardAction = new JogBackwardAction();
    public final CancelJogAction cancelJogAction = new CancelJogAction();
    public final ToggleFlextimeAction toggleFlextimeAction = new ToggleFlextimeAction();
//    public final SyncPlaybackAction syncPlaybackAction = new SyncPlaybackAction();
    public final MarkInAction markInAction = new MarkInAction();
    public final MarkOutAction markOutAction = new MarkOutAction();
    public final ClearMarksAction clearMarksAction = new ClearMarksAction();
    public final ClearJumpMarkersAction clearJumpMarkersAction = new ClearJumpMarkersAction();
    public final ToggleMarkAction toggleMarkerAction = new ToggleMarkAction();
    public final JumpNextMarkerkAction jumpNextMarkerAction = new JumpNextMarkerkAction();
    public final JumpPrevMarkerkAction jumpPrevMarkerAction = new JumpPrevMarkerkAction();
    public final JumpNextActivityAction jumpNextActivityAction = new JumpNextActivityAction();
    public final JumpPrevActivityAction jumpPrevActivityAction = new JumpPrevActivityAction();
    public final ExportMarksAction exportMarksAction = new ExportMarksAction();
    public final ImportMarksAction importMarksAction = new ImportMarksAction();
    /**
     * After j/k marker jumps during playback, ignore the L recording shortcut
     * until this file is closed. Users often hit L instead of K.
     */
    private volatile boolean ignoreRecordingToggleKey = false;

    /**
     * Flog for all pause/resume state.
     */
    volatile protected boolean paused = false; // multiple threads will access

    /**
     * Whether playback repeats after mark out or EOF is reached
     */
    volatile protected boolean repeat = false; // preference set later

    /**
     * PropertyChangeEvent.
     */
    public static final String EVENT_PLAYBACKMODE = "playbackMode", EVENT_TIMESLICE_US = "timesliceUs",
            EVENT_PACKETSIZEEVENTS = "packetSizeEvents",
            EVENT_AREA_EVENT_COUNT = "areaEventCount",
            EVENT_NUM_AREAS = "numAreas",
            EVENT_MINIMUM_EXPOSURE_TIME = "minimumExposureTime",
            EVENT_MAXIMUM_EXPOSURE_TIME = "maximumExposureTime",
            EVENT_PLAYBACKDIRECTION = "playbackDirection", EVENT_PAUSED = "paused", EVENT_RESUMED = "resumed", EVENT_STOPPED = "stopped", EVENT_FILEOPEN = "fileopen", EVENT_REPEAT = "repeat"; // TODO not used yet in code
    /** Default minimum slice duration for ConstantCount / AreaEventCount (1 ms). 0 disables. */
    public static final float MINIMUM_EXPOSURE_TIME_S_DEFAULT = 1e-3f;
    /**
     * Stored min at or above the default CountDuration slice (20 ms) makes
     * ConstantCount / AreaEventCount look like CountDuration. RealTime's 1/FPS
     * timeslice is typically in this range and was being kept as this pref.
     */
    public static final float MINIMUM_EXPOSURE_TIME_S_TIMESLICE_FLOOR = 20e-3f;
    /** Default maximum slice duration (0 = no cap). AreaEventCount used to hard-cap at 1 s. */
    public static final float MAXIMUM_EXPOSURE_TIME_S_DEFAULT = 0f;
    /** Default wall-clock lag when placing a marker with m while playing. 0 disables. */
    public static final int MARKER_REACTION_TIME_MS_DEFAULT = 400;

    /**
     * Creates new instance of AbstractAEPlayer and adds the viewer (if not
     * null) to the list of listeners.
     *
     * @param viewer must be instance of AEViewer.
     */
    public AbstractAEPlayer(AEViewer viewer) {
        if (viewer == null) {
            throw new RuntimeException("null AEViewer; you must control a viewer");
        }
        this.viewer = viewer;
        support.addPropertyChangeListener(viewer);
        repeat = viewer.prefs.getBoolean("AbstractAEPlayer.repeat", true); // multiple threads will access
        jogPacketCount = viewer.prefs.getInt("AbstractAEPlayer.jogPacketCount", 100);
        viewHistory.setJogPacketCount(jogPacketCount);
        coarseSpeedFactor = clampCoarseSpeedFactor(readCoarseSpeedFactor());
        try {
            playbackMode = PlaybackMode.valueOf(prefs.get("AbstractAEPlayer.playbackMode", PlaybackMode.FixedTimeSlice.name()));
        } catch (IllegalArgumentException e) {
            playbackMode = PlaybackMode.FixedTimeSlice;
        }
        minimumExposureTimeS = prefs.getFloat("AbstractAEPlayer.minimumExposureTimeS", MINIMUM_EXPOSURE_TIME_S_DEFAULT);
        maximumExposureTimeS = prefs.getFloat("AbstractAEPlayer.maximumExposureTimeS", MAXIMUM_EXPOSURE_TIME_S_DEFAULT);
        maybeClearTimesliceSizedMinimumExposure();
        markerReactionTimeMs = viewer.prefs.getInt("AbstractAEPlayer.markerReactionTimeMs", MARKER_REACTION_TIME_MS_DEFAULT);
        minExposureFmt.setPrecision(2);
    }

    /**
     * RealTime servo's timeslice to ~1/FPS (often 20–40 ms). That value was
     * stored as {@code minimumExposureTimeS}, so ConstantCount/AreaEventCount
     * always waited a full CountDuration-sized window after the count.
     */
    private void maybeClearTimesliceSizedMinimumExposure() {
        if (!(minimumExposureTimeS >= MINIMUM_EXPOSURE_TIME_S_TIMESLICE_FLOOR)) {
            return;
        }
        log.warning(String.format(
                "Clearing stored min exposure %.3fs (RealTime/CountDuration-sized). "
                        + "ConstantCount and AreaEventCount were waiting this long after the count, so f/s had no effect. Set Playback min exposure if you still want a floor.",
                minimumExposureTimeS));
        minimumExposureTimeS = 0f;
        prefs.putFloat("AbstractAEPlayer.minimumExposureTimeS", 0f);
        if (areaEventCountExposer != null) {
            areaEventCountExposer.setDurationMinUs(0);
        }
    }

    protected PropertyChangeSupport support = new PropertyChangeSupport(this);

    /**
     * Fires the following change events: (see EVENT_ public static final
     * Strings)
     * <ul>
     * <li> timesliceUs - when timeslice changes.
     * <li> packetSizeEvents - when packet size changes.
     * <li> playbackMode - when {@link #playbackMode} changes.
     * <li> playbackDirection - when {@link #playbackDirection} changes.
     * <li> paused - when paused.
     * <li> resumed - when resumed.
     * <li> stopped - when playback is stopped.
     * </ul>
     */
    public PropertyChangeSupport getSupport() {
        return support;
    }

    /**
     * Adds a listener for property changes
     *
     * @param listener the listener
     * @see #getSupport()
     */
    public void addPropertyChangeListener(PropertyChangeListener listener) {
        this.support.addPropertyChangeListener(listener);
    }

    /**
     * Removes a listener
     *
     * @param listener the listener
     * @see #getSupport()
     */
    public void removePropertyChangeListener(PropertyChangeListener listener) {
        this.support.removePropertyChangeListener(listener);
    }

    public abstract void setFractionalPosition(float fracPos);

    abstract public void setDoSingleStepEnabled(boolean b);

    abstract public void doSingleStep();

    /**
     * Returns the associated viewer.
     *
     * @return the viewer
     */
    public AEViewer getViewer() {
        return viewer;
    }

    /**
     * Use this method to set the viewer if it has changed since construction.
     *
     * @param viewer the viewer to set
     */
    public void setViewer(AEViewer viewer) {
        this.viewer = viewer;
    }

    public enum PlaybackMode {

        /** CountDuration: accumulate a fixed time slice. */
        FixedTimeSlice,
        /** ConstantCount: accumulate a fixed number of events. */
        FixedPacketSize,
        RealTime,
        /** AreaEventCount: accumulate until any spatial area reaches N events. */
        AreaEventCount
    }

    public enum PlaybackDirection {

        Forward, Backward
    }
    protected PlaybackMode playbackMode = PlaybackMode.FixedTimeSlice;
    protected PlaybackDirection playbackDirection = PlaybackDirection.Forward;
    protected int timesliceUs = 20000;
    /** CountDuration slice before {@link PlaybackMode#RealTime} started adjusting it. */
    private int timesliceUsBeforeRealtime = 20000;
    private boolean haveTimesliceBeforeRealtime;
    /**
     * Fallback ConstantCount size before a chip is set. Real default is
     * {@link #defaultPacketSizeEventsForChip(AEChip)} (256 for DVS128, 16k for EVK4).
     */
    public static final int DEFAULT_PACKET_SIZE_EVENTS = 256;
    private static final String PREF_PACKET_SIZE_EVENTS = "AbstractAEPlayer.packetSizeEvents";
    protected int packetSizeEvents = DEFAULT_PACKET_SIZE_EVENTS;
    /** Leftover raw events after an AreaEventCount cut in the middle of a read chunk. */
    protected AEPacketRaw areaEventLeftover = null;
    private AreaEventCountExposer areaEventCountExposer = null;
    /**
     * Minimum event-time span (seconds) before ConstantCount / AreaEventCount
     * may end a slice. Prevents scrolling through same-timestamp bursts.
     */
    protected float minimumExposureTimeS = MINIMUM_EXPOSURE_TIME_S_DEFAULT;
    protected float maximumExposureTimeS = MAXIMUM_EXPOSURE_TIME_S_DEFAULT;
    protected int markerReactionTimeMs = MARKER_REACTION_TIME_MS_DEFAULT;
    /** Last reaction-time offset used by {@link #toggleMarker()}; 0 if none. */
    protected int lastMarkerReactionOffsetMs = 0;
    private final EngineeringFormat minExposureFmt = new EngineeringFormat();
    protected int jogPacketCount = 20;
    /** Remaining jog steps; written from EDT (Esc cancel) and read on ViewLoop — must be volatile. */
    volatile protected int jogPacketsLeft = 0;
    /** True while a jog queue is being drained; volatile for Esc cancel from EDT. */
    volatile protected boolean jogOccuring = false;
    /**
     * Session-long index of forward view slices for jog-back. Restores the
     * playhead before a prior slice and re-reads that one slice; does not
     * reverse-read the file.
     */
    protected final PlaybackSliceHistory viewHistory = new PlaybackSliceHistory();
    /**
     * Playhead values actually shown, keyed by wall-clock time. {@code m} reads
     * this so the marker lands where the playhead was one reaction time ago
     * even when playback is faster or slower than realtime.
     */
    private final WallClockSamples shownPlayhead = new WallClockSamples(WallClockSamples.KEEP_NS);

    /** Seek / rewind / mode change: drop slice bookmarks. AEPlayer records a new origin. */
    protected void discardViewHistory() {
        viewHistory.clear();
        clearShownPlayhead();
    }

    protected void noteShownPlayhead(long value) {
        shownPlayhead.add(value);
    }

    protected void clearShownPlayhead() {
        shownPlayhead.clear();
    }

    /**
     * Playhead value about {@code delayNs} of wall-clock time ago.
     * Newest sample at least that old, or the oldest if the log is shorter.
     * Null when nothing has been shown. {@code [0]} is nanoTime, {@code [1]} the value.
     */
    protected long[] shownPlayheadAgo(long delayNs) {
        return shownPlayhead.ago(delayNs);
    }

    abstract public void openAEInputFileDialog();

    abstract public AEPacketRaw getNextPacket(AbstractAEPlayer player);

    abstract public AEPacketRaw getNextPacket();
    /**
     * How much the player speeds up or slows down with slower() and faster()
     * actions
     */
    public static double SPEED_UP_SLOW_DOWN_FACTOR = Math.pow(2, 0.25);
    /**
     * Alt+F / Alt+S multiply or divide the slice by this factor.
     * CountDuration duration, ConstantCount events, and AreaEventCount events/area.
     */
    public static final int COARSE_SPEED_FACTOR_DEFAULT = 100;
    public static final int COARSE_SPEED_FACTOR_MIN = 2;
    public static final int COARSE_SPEED_FACTOR_MAX = 1_000_000;
    /** Stored under the AEViewer node. The name contains "playback" so a prefs search finds it. */
    private static final String PREF_COARSE_SPEED_FACTOR = "AbstractAEPlayer.playbackCoarseSpeedFactor";
    /** Key written by bc9890c before the name included "playback". */
    private static final String PREF_COARSE_SPEED_FACTOR_OLD = "AbstractAEPlayer.coarseSpeedFactor";
    private int coarseSpeedFactor = COARSE_SPEED_FACTOR_DEFAULT;

    /**
     * Speeds up the playback so that more time or more events are displayed per
     * slice.
     *
     */
    public void speedUp() {
        scaleAccumulation(SPEED_UP_SLOW_DOWN_FACTOR);
        log.info("new time and event slice durations are " + getTimesliceUs() + " us and " + getPacketSizeEvents() + "events");
    }

    /**
     * Slows down the playback so that less time or fewer events are displayed
     * per slice.
     *
     */
    public void slowDown() {
        scaleAccumulation(1.0 / SPEED_UP_SLOW_DOWN_FACTOR);
    }

    /** Alt+F: multiply the current slice duration or event count by {@link #getCoarseSpeedFactor()}. */
    public void speedUpCoarse() {
        scaleAccumulation(getCoarseSpeedFactor());
        log.info("coarse accumulation ×" + getCoarseSpeedFactor()
                + " -> timeslice " + getTimesliceUs() + " us, packet " + getPacketSizeEvents() + " events");
    }

    /** Alt+S: divide the current slice duration or event count by {@link #getCoarseSpeedFactor()}. */
    public void slowDownCoarse() {
        scaleAccumulation(1.0 / getCoarseSpeedFactor());
        log.info("coarse accumulation ÷" + getCoarseSpeedFactor()
                + " -> timeslice " + getTimesliceUs() + " us, packet " + getPacketSizeEvents() + " events");
    }

    /**
     * Scale the active accumulation (AreaEventCount, ConstantCount, or CountDuration / RealTime slice).
     * {@code factor > 1} lengthens the slice. Values stay at least 1 in magnitude and within int range.
     */
    private void scaleAccumulation(double factor) {
        if (!(factor > 0.0) || !Double.isFinite(factor)) {
            return;
        }
        if (isAreaEventCountEnabled()) {
            AreaEventCountExposer exposer = getAreaEventCountExposer();
            if (exposer != null) {
                exposer.scaleEventCount(factor);
            }
        } else if (isFlexTimeEnabled()) {
            setPacketSizeEvents(scalePacketCount(getPacketSizeEvents(), factor));
        } else {
            setTimesliceUs(scaleTimesliceUs(getTimesliceUs(), factor));
        }
        if (factor < 1.0) {
            if (Math.abs(getPacketSizeEvents()) < 1) {
                setPacketSizeEvents((int) Math.signum(getPacketSizeEvents()));
            }
            if (Math.abs(getTimesliceUs()) < 1) {
                setTimesliceUs((int) Math.signum(getTimesliceUs()));
            }
        }
    }

    /** ConstantCount size. Growing by a factor that rounds to the same int steps by 1, matching {@code f}. */
    private static int scalePacketCount(int current, double factor) {
        long rounded = roundScaled(current, factor);
        if (factor > 1.0 && rounded == current && current < Integer.MAX_VALUE) {
            rounded = current + 1L;
        }
        if (rounded == 0) {
            rounded = current < 0 ? -1L : 1L;
        }
        if (rounded > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (rounded < Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return (int) rounded;
    }

    private int scaleTimesliceUs(int current, double factor) {
        long rounded = roundScaled(current, factor);
        if (factor < 1.0 && rounded == 0) {
            log.info("tried to reduce timeslice below 1us, clipped to 1us");
            return current < 0 ? -1 : 1;
        }
        return (int) rounded;
    }

    private static long roundScaled(int current, double factor) {
        double scaled = current * factor;
        if (Double.isNaN(scaled)) {
            return current;
        }
        if (scaled >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        if (scaled <= Integer.MIN_VALUE) {
            return Integer.MIN_VALUE;
        }
        return Math.round(scaled);
    }

    public static int clampCoarseSpeedFactor(int factor) {
        if (factor < COARSE_SPEED_FACTOR_MIN) {
            return COARSE_SPEED_FACTOR_MIN;
        }
        if (factor > COARSE_SPEED_FACTOR_MAX) {
            return COARSE_SPEED_FACTOR_MAX;
        }
        return factor;
    }

    /**
     * AEViewer node key {@code AbstractAEPlayer.playbackCoarseSpeedFactor}.
     * Written on first use so a prefs search for "playback" finds it. The
     * earlier key {@code AbstractAEPlayer.coarseSpeedFactor} is still read.
     */
    private int readCoarseSpeedFactor() {
        String stored = prefs.get(PREF_COARSE_SPEED_FACTOR, null);
        int factor = COARSE_SPEED_FACTOR_DEFAULT;
        if (stored != null) {
            try {
                factor = Integer.parseInt(stored.trim());
            } catch (NumberFormatException e) {
                factor = COARSE_SPEED_FACTOR_DEFAULT;
            }
        } else {
            factor = prefs.getInt(PREF_COARSE_SPEED_FACTOR_OLD, COARSE_SPEED_FACTOR_DEFAULT);
            prefs.putInt(PREF_COARSE_SPEED_FACTOR, clampCoarseSpeedFactor(factor));
        }
        return factor;
    }

    /** Alt+F/S factor. Default {@value #COARSE_SPEED_FACTOR_DEFAULT}. */
    public int getCoarseSpeedFactor() {
        return coarseSpeedFactor;
    }

    public void setCoarseSpeedFactor(int coarseSpeedFactor) {
        this.coarseSpeedFactor = clampCoarseSpeedFactor(coarseSpeedFactor);
        prefs.putInt(PREF_COARSE_SPEED_FACTOR, this.coarseSpeedFactor);
    }

    public void jogForwards(int packets) {
        jogOccuring = true;
        jogPacketsLeft += packets;
        setJogWaitCursor(true);
        if (log.isLoggable(Level.FINE)) {
            log.fine(String.format("jogForwards +%d -> left=%d", packets, jogPacketsLeft));
        }
    }

    public void jogBackwards(int packets) {
        jogOccuring = true;
        jogPacketsLeft -= packets;
        setJogWaitCursor(true);
        if (log.isLoggable(Level.FINE)) {
            log.fine(String.format("jogBackwards -%d -> left=%d", packets, jogPacketsLeft));
        }
    }

    public void cancelJog() {
        boolean wasJogging = jogOccuring || jogPacketsLeft != 0;
        if (log.isLoggable(Level.FINE) && wasJogging) {
            log.fine(String.format("cancelJog (was left=%d)", jogPacketsLeft));
        }
        jogOccuring = false;
        jogPacketsLeft = 0;
        if (wasJogging) {
            setDirectionForwards(true);
            setJogWaitCursor(false);
            if (viewer != null) {
                viewer.showActionText("Jog cancelled");
            }
        }
    }

    /** True if a jog is in progress or packets remain queued. */
    public boolean isJogOccurring() {
        return jogOccuring || jogPacketsLeft != 0;
    }

    /**
     * Show wait cursor while jog is pending (display may freeze on slow H5 seeks).
     * Safe from ViewLoop or EDT; also sets cursor on heavyweight GL canvas.
     */
    protected void setJogWaitCursor(boolean waiting) {
        if (viewer == null) {
            return;
        }
        Runnable r = () -> {
            Cursor c = waiting
                    ? Cursor.getPredefinedCursor(Cursor.WAIT_CURSOR)
                    : Cursor.getDefaultCursor();
            viewer.setCursor(c);
            try {
                if (viewer.getChip() != null && viewer.getChip().getCanvas() != null) {
                    Component canvas = viewer.getChip().getCanvas().getCanvas();
                    if (canvas != null) {
                        canvas.setCursor(c);
                    }
                }
            } catch (Exception ignore) {
            }
        };
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
        } else {
            SwingUtilities.invokeLater(r);
        }
    }

    /**
     * Should adjust the playback timeslice interval to approach real time
     * playback.
     */
    abstract public void adjustTimesliceForRealtimePlayback();

    public boolean isRealtimePlaybackEnabled() {
        return playbackMode == PlaybackMode.RealTime;
    }

    public PlaybackMode getPlaybackMode() {
        return playbackMode;
    }

    /**
     * Changes playback mode and fires PropertyChange EVENT_PLAYBACKMODE
     *
     * @param playbackMode
     */
    public void setPlaybackMode(PlaybackMode playbackMode) {
        PlaybackMode old = this.playbackMode;
        PlaybackMode requested = playbackMode;
        if ((playbackMode == PlaybackMode.FixedPacketSize || playbackMode == PlaybackMode.AreaEventCount)
                && !eventCountSlicingAllowed()) {
            log.info("event-count playback is disabled for frame/IMU-only AEDAT-4; using CountDuration");
            playbackMode = PlaybackMode.FixedTimeSlice;
        }
        if ((playbackMode == PlaybackMode.FixedPacketSize || playbackMode == PlaybackMode.AreaEventCount)
                && viewer != null && viewer.synchronizedPlaybackRequiresCountDuration()) {
            log.info("synchronized playback requires CountDuration; ignoring " + requested);
            playbackMode = PlaybackMode.FixedTimeSlice;
            if (viewer != null) {
                viewer.showActionText("CountDuration required for synchronized playback");
                viewer.refreshPlaybackAccumulationControls();
            }
        }
        if (old != PlaybackMode.RealTime && playbackMode == PlaybackMode.RealTime) {
            timesliceUsBeforeRealtime = timesliceUs == 0 ? 20000 : timesliceUs;
            haveTimesliceBeforeRealtime = true;
        }
        this.playbackMode = playbackMode;
        prefs.put("AbstractAEPlayer.playbackMode", playbackMode.name());
        if (old == PlaybackMode.RealTime && playbackMode != PlaybackMode.RealTime
                && haveTimesliceBeforeRealtime) {
            haveTimesliceBeforeRealtime = false;
            setTimesliceUs(timesliceUsBeforeRealtime);
        }
        if (old != playbackMode) {
            discardViewHistory();
        }
        // If a ConstantCount/AreaEventCount click was rejected, fire requested→actual
        // so radios snap back even when we were already on CountDuration.
        support.firePropertyChange(EVENT_PLAYBACKMODE,
                requested != playbackMode ? requested : old, playbackMode);
        if (requested != playbackMode && viewer != null && viewer.synchronizedPlaybackRequiresCountDuration()
                && viewer.getJaerViewer() != null && viewer.getJaerViewer().getSyncPlayer() != null
                && !(this instanceof SyncPlayer)) {
            viewer.getJaerViewer().getSyncPlayer().enforceSynchronizedPlaybackContract();
        }
    }

    /**
     * ConstantCount / AreaEventCount need a polarity stream. Frame/IMU-only
     * AEDAT-4 uses time slices (or latches to a synced event camera).
     */
    public boolean eventCountSlicingAllowed() {
        AEFileInputStreamInterface stream = getAEInputStream();
        if (stream instanceof Aedat4FileInputStream a4 && a4.isLiveTail()) {
            return true;
        }
        return !(stream instanceof Aedat4FileInputStream a4 && !a4.hasEventPackets());
    }

    /**
     * AEViewer-owned exposer used for {@link PlaybackMode#AreaEventCount}.
     * Prefs for count and area number are stored on the AEViewer node.
     */
    public synchronized AreaEventCountExposer getAreaEventCountExposer() {
        AEChip chip = viewer != null ? viewer.getChip() : null;
        if (chip == null) {
            return areaEventCountExposer;
        }
        if (areaEventCountExposer == null || areaEventCountExposer.getChip() != chip) {
            areaEventCountExposer = new AreaEventCountExposer(chip);
            areaEventCountExposer.setEventExposureMode(AreaEventCountExposer.EventExposureMode.AreaEventCount);
            areaEventCountExposer.setEventCount(storedAreaEventCount());
            areaEventCountExposer.setNumAreas(prefs.getInt("AbstractAEPlayer.numAreas", AreaEventCountExposer.NUM_AREAS_DEFAULT));
            areaEventCountExposer.setDurationMinUs(getMinimumExposureTimeUs());
            areaEventCountExposer.setDurationMaxUs(getMaximumExposureTimeUs());
            areaEventCountExposer.getSupport().addPropertyChangeListener(evt -> {
                if (AreaEventCountExposer.EVENT_EVENT_COUNT.equals(evt.getPropertyName())) {
                    prefs.putInt("AbstractAEPlayer.areaEventCount", areaEventCountExposer.getEventCount());
                    support.firePropertyChange(EVENT_AREA_EVENT_COUNT, evt.getOldValue(), evt.getNewValue());
                } else if (AreaEventCountExposer.EVENT_NUM_AREAS.equals(evt.getPropertyName())) {
                    prefs.putInt("AbstractAEPlayer.numAreas", areaEventCountExposer.getNumAreas());
                    support.firePropertyChange(EVENT_NUM_AREAS, evt.getOldValue(), evt.getNewValue());
                }
            });
        }
        return areaEventCountExposer;
    }

    public boolean isAreaEventCountEnabled() {
        return playbackMode == PlaybackMode.AreaEventCount;
    }

    public void setAreaEventCountEnabled() {
        setPlaybackMode(PlaybackMode.AreaEventCount);
    }

    public int getNumAreas() {
        if (areaEventCountExposer != null) {
            return areaEventCountExposer.getNumAreas();
        }
        return prefs.getInt("AbstractAEPlayer.numAreas", AreaEventCountExposer.NUM_AREAS_DEFAULT);
    }

    public int getAreaEventCount() {
        if (areaEventCountExposer != null) {
            return areaEventCountExposer.getEventCount();
        }
        return storedAreaEventCount();
    }

    /**
     * Per-area threshold. Values at or above 100k were the spinner cap (1e6) or
     * a CountDuration-sized number stored as an event count, so f/s looked stuck.
     */
    private int storedAreaEventCount() {
        int stored = prefs.getInt("AbstractAEPlayer.areaEventCount", AreaEventCountExposer.EVENT_COUNT_DEFAULT);
        if (stored >= 100_000 || stored < AreaEventCountExposer.EVENT_COUNT_MIN) {
            log.info("AreaEventCount threshold " + stored + " reset to "
                    + AreaEventCountExposer.EVENT_COUNT_DEFAULT + " events/area");
            stored = AreaEventCountExposer.EVENT_COUNT_DEFAULT;
            prefs.putInt("AbstractAEPlayer.areaEventCount", stored);
        }
        return stored;
    }

    public void setNumAreas(int numAreas) {
        if (numAreas < 1) {
            numAreas = 1;
        }
        prefs.putInt("AbstractAEPlayer.numAreas", numAreas);
        AreaEventCountExposer exposer = getAreaEventCountExposer();
        if (exposer != null) {
            exposer.setNumAreas(numAreas);
        }
    }

    /**
     * Minimum event-timestamp span for ConstantCount and AreaEventCount slices.
     */
    public float getMinimumExposureTimeS() {
        return minimumExposureTimeS;
    }

    /**
     * Same value in microseconds (rounded, ≥ 0).
     */
    public int getMinimumExposureTimeUs() {
        return secondsToUs(minimumExposureTimeS);
    }

    /**
     * Two-digit engineering format; {@code 0} for disabled.
     */
    public String formatExposureTimeS(float seconds) {
        if (!Float.isFinite(seconds) || seconds <= 0f) {
            return "0";
        }
        return minExposureFmt.format(seconds).trim();
    }

    public String formatMinimumExposureTimeS() {
        return formatExposureTimeS(minimumExposureTimeS);
    }

    public String formatMaximumExposureTimeS() {
        return formatExposureTimeS(maximumExposureTimeS);
    }

    public EngineeringFormat getMinimumExposureTimeFormat() {
        return minExposureFmt;
    }

    public void setMinimumExposureTimeS(float minimumExposureTimeS) {
        if (!Float.isFinite(minimumExposureTimeS) || minimumExposureTimeS < 0f) {
            minimumExposureTimeS = 0f;
        }
        float old = this.minimumExposureTimeS;
        this.minimumExposureTimeS = minimumExposureTimeS;
        prefs.putFloat("AbstractAEPlayer.minimumExposureTimeS", minimumExposureTimeS);
        if (areaEventCountExposer != null) {
            areaEventCountExposer.setDurationMinUs(getMinimumExposureTimeUs());
        }
        support.firePropertyChange(EVENT_MINIMUM_EXPOSURE_TIME, old, this.minimumExposureTimeS);
    }

    public float getMaximumExposureTimeS() {
        return maximumExposureTimeS;
    }

    public int getMaximumExposureTimeUs() {
        return secondsToUs(maximumExposureTimeS);
    }

    public void setMaximumExposureTimeS(float maximumExposureTimeS) {
        if (!Float.isFinite(maximumExposureTimeS) || maximumExposureTimeS < 0f) {
            maximumExposureTimeS = 0f;
        }
        float old = this.maximumExposureTimeS;
        this.maximumExposureTimeS = maximumExposureTimeS;
        prefs.putFloat("AbstractAEPlayer.maximumExposureTimeS", maximumExposureTimeS);
        if (areaEventCountExposer != null) {
            areaEventCountExposer.setDurationMaxUs(getMaximumExposureTimeUs());
        }
        support.firePropertyChange(EVENT_MAXIMUM_EXPOSURE_TIME, old, this.maximumExposureTimeS);
    }

    /** Octave step for mouse wheel on min/max exposure; 0 → 1 ms on the first up-notch. */
    public static float octaveStepExposureTimeS(float seconds, boolean increase) {
        if (!Float.isFinite(seconds) || seconds < 0f) {
            seconds = 0f;
        }
        if (increase) {
            if (seconds <= 0f) {
                return MINIMUM_EXPOSURE_TIME_S_DEFAULT;
            }
            return seconds * 2f;
        }
        if (seconds <= MINIMUM_EXPOSURE_TIME_S_DEFAULT) {
            return 0f;
        }
        return seconds / 2f;
    }

    private static int secondsToUs(float seconds) {
        if (!Float.isFinite(seconds) || seconds <= 0f) {
            return 0;
        }
        long us = Math.round(seconds * 1e6f);
        if (us > Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        return (int) us;
    }

    public void clearAreaEventLeftover() {
        areaEventLeftover = null;
        AreaEventCountExposer exposer = areaEventCountExposer;
        if (exposer != null) {
            exposer.resetAccumulation();
        }
    }

    public AEFileInputStreamInterface getAEInputStream() {
        return aeInputStream;
    }

    /**
     * Move the file playhead to {@code timeUs} without resetting filters.
     * Synchronized playback uses this so every viewer reads the same
     * CountDuration window.
     */
    public void seekPlayhead(int timeUs) {
        seekPlayheadUs(timeUs & 0xffffffffL);
    }

    /**
     * Move the file playhead to an unwrapped timestamp. Synchronized playback
     * of recordings longer than ~71.6 min must not narrow this to 32 bits.
     */
    public void seekPlayheadUs(long timeUs) {
        AEFileInputStreamInterface stream = getAEInputStream();
        if (stream == null) {
            return;
        }
        stream.setPositionFromTimestampUs(timeUs);
        stream.setCurrentStartTimestamp((int) timeUs);
    }

    abstract public int getTime();

    abstract public boolean isChoosingFile();

    public boolean isPlayingForwards() {
        return getTimesliceUs() > 0;
    }

    abstract public void clearMarks();

    /** Remove jump markers. IN and OUT stay. */
    abstract public int clearJumpMarkers();

    abstract public long setMarkIn();

    abstract public long setMarkOut();

    abstract public boolean toggleMarker();

    public void pause() {
        setPaused(true);
    }

    public void resume() {
        setPaused(false);
    }

    abstract public void rewind();

    /**
     * Returns state of playback paused.
     *
     * @return true if the playback is paused.
     */
    public boolean isPaused() {
        return paused;
    }

    /**
     * Pauses/un-pauses playback. Fires property change "paused" or "resumed".
     *
     * @param yes true to pause, false to resume.
     */
    public void setPaused(boolean yes) {
        boolean old = paused;
        paused = yes;
        support.firePropertyChange(paused ? EVENT_PAUSED : EVENT_RESUMED, old, paused);
        if (yes) {
            pausePlayAction.setPlayAction();
        } else {
            pausePlayAction.setPauseAction();
        }
    }

    /**
     * Returns state of repeat.
     *
     * @return true if the playback is repeated.
     */
    public boolean isRepeat() {
        return repeat;
    }

    /**
     * repeats/unrepeats playback. Fires property change "repeatOn" or
     * "repeatOff".
     *
     * @param yes true to repeat, false to stop after playback.
     */
    public void setRepeat(boolean yes) {
        boolean old = this.repeat;
        this.repeat = yes;
        support.firePropertyChange(EVENT_REPEAT, old, this.repeat);
        viewer.prefs.putBoolean("AbstractAEPlayer.repeat", this.repeat);
    }

    abstract public void setTime(int time);

    /**
     * Opens an input stream and starts playing it.
     *
     * @param file the file to play.
     * @param progressMonitor to monitor progress and allow canceling it
     * @throws IOException if there is some problem opening file.
     * @throws java.lang.InterruptedException if a long-running open operation
     * is interrupted
     */
    abstract public void startPlayback(File file) throws IOException, InterruptedException;

    /**
     * Should close the input stream.
     */
    abstract public void stopPlayback();

    /**
     * After a j/k marker jump, ignore the L recording shortcut until
     * {@link #clearIgnoreRecordingToggleKey()} (file close).
     */
    public void armIgnoreRecordingToggleKey() {
        ignoreRecordingToggleKey = true;
    }

    /**
     * Clears the L-key guard. Call when the playback file is closed.
     */
    public void clearIgnoreRecordingToggleKey() {
        ignoreRecordingToggleKey = false;
    }

    /**
     * True when L should not start recording (j/k used on this playback file).
     */
    public boolean isIgnoreRecordingToggleKey() {
        return ignoreRecordingToggleKey;
    }

    /**
     * Toggles the direction of playback
     */
    public void toggleDirection() {
        // Capture both magnitudes first. SyncPlayer.setPacketSizeEvents used to
        // write the packet count into the shared timeslice, so the next line
        // flipped ±256 µs instead of the real slice (b did not reverse, and
        // the duration stayed at that packet count).
        int nextPacket = getPacketSizeEvents() * -1;
        int nextSlice = getTimesliceUs() * -1;
        setPacketSizeEvents(nextPacket);
        setTimesliceUs(nextSlice);
        if (getPlaybackDirection() == PlaybackDirection.Forward) {
            setPlaybackDirection(PlaybackDirection.Backward);
        } else {
            setPlaybackDirection(PlaybackDirection.Forward);
        }
    }

    /**
     * Sets the playback direction
     *
     * @param forwards true for forwards, false for backwards
     */
    public void setDirectionForwards(boolean forwards) {
        int sign = forwards ? 1 : -1;
        int nextPacket = sign * Math.abs(getPacketSizeEvents());
        int nextSlice = sign * Math.abs(getTimesliceUs());
        setPacketSizeEvents(nextPacket);
        setTimesliceUs(nextSlice);
        setPlaybackDirection(forwards ? PlaybackDirection.Forward : PlaybackDirection.Backward);
    }

    /**
     * Sets the playback direction
     *
     * @param forwards true for backwards, false for forwards
     */
    public void setDirectionBackwards(boolean forwards) {
        int sign = forwards ? 1 : -1;
        int nextPacket = -sign * Math.abs(getPacketSizeEvents());
        int nextSlice = -sign * Math.abs(getTimesliceUs());
        setPacketSizeEvents(nextPacket);
        setTimesliceUs(nextSlice);
        // Parameter true means backwards (negative slice), matching the javadoc.
        setPlaybackDirection(forwards ? PlaybackDirection.Backward : PlaybackDirection.Forward);
    }

    /**
     * Default ConstantCount slice: nearest power of two of {@code numPixels/64}.
     * DVS128 (128x128) -> 256; Prophesee EVK4 / IMX636 (1280x720) -> 16384.
     */
    public static int defaultPacketSizeEventsForChip(AEChip chip) {
        final int pixels = chip == null ? 128 * 128 : Math.max(1, chip.getNumPixels());
        return nearestPowerOfTwo(Math.max(1, pixels / 64));
    }

    static int nearestPowerOfTwo(int n) {
        if (n <= 1) {
            return 1;
        }
        final int lower = Integer.highestOneBit(n);
        final long upper = ((long) lower) << 1;
        if (upper > Integer.MAX_VALUE) {
            return lower;
        }
        return (n - lower <= (int) upper - n) ? lower : (int) upper;
    }

    /**
     * Sets ConstantCount from this chip's prefs, or the pixel-based default if
     * none is stored. Preserves playback direction. Call when the AEChip changes.
     */
    public void applyPacketSizeEventsForChip(AEChip chip) {
        if (chip == null) {
            return;
        }
        final int sign = packetSizeEvents < 0 ? -1 : 1;
        final int def = defaultPacketSizeEventsForChip(chip);
        final int n = chip.getPrefs().getInt(PREF_PACKET_SIZE_EVENTS, def);
        setPacketSizeEvents(sign * n);
    }

    /**
     * Return the flextime packet size in events
     */
    public int getPacketSizeEvents() {
        return packetSizeEvents;
    }

    public void setPacketSizeEvents(int packetSizeEvents) {
        int old = this.packetSizeEvents;
        this.packetSizeEvents = packetSizeEvents;
        AEChip chip = viewer != null ? viewer.getChip() : null;
        if (chip != null) {
            chip.getPrefs().putInt(PREF_PACKET_SIZE_EVENTS, Math.abs(packetSizeEvents));
        }
        support.firePropertyChange(EVENT_PACKETSIZEEVENTS, old, packetSizeEvents);
    }

    public boolean isFlexTimeEnabled() {
        return playbackMode == PlaybackMode.FixedPacketSize;
    }

    public void setFlexTimeEnabled() {
        setPlaybackMode(PlaybackMode.FixedPacketSize);
    }

    public void setFixedTimesliceEnabled() {
        setPlaybackMode(PlaybackMode.FixedTimeSlice);
    }

    public boolean isRealtimeEnabled() {
        return playbackMode == PlaybackMode.RealTime;
    }

    public void setRealtimeEnabled() {
        setPlaybackMode(PlaybackMode.RealTime);
    }

    private boolean applyingSharedTimeslice;

    public void setTimesliceUs(int samplePeriodUs) {
        int old = this.timesliceUs;
        this.timesliceUs = samplePeriodUs;
        support.firePropertyChange(EVENT_TIMESLICE_US, old, timesliceUs);
        if (!applyingSharedTimeslice && !(this instanceof SyncPlayer)
                && viewer != null && viewer.synchronizedPlaybackRequiresCountDuration()
                && viewer.getJaerViewer() != null && viewer.getJaerViewer().getSyncPlayer() != null) {
            viewer.getJaerViewer().getSyncPlayer().setTimesliceUs(samplePeriodUs);
        }
    }

    /** Apply a shared timeslice without re-entering {@link net.sf.jaer.SyncPlayer#setTimesliceUs}. */
    public void applySharedTimesliceUs(int samplePeriodUs) {
        applyingSharedTimeslice = true;
        try {
            setTimesliceUs(samplePeriodUs);
        } finally {
            applyingSharedTimeslice = false;
        }
    }

    /**
     * Overlay text for the current {@link PlaybackMode} / EventExposureMode.
     */
    public void showPlaybackModeAction() {
        String s;
        if (isAreaEventCountEnabled()) {
            AreaEventCountExposer exposer = getAreaEventCountExposer();
            int n = exposer != null ? exposer.getEventCount() : AreaEventCountExposer.EVENT_COUNT_DEFAULT;
            int areas = exposer != null ? exposer.getAllocatedAreaCount() : AreaEventCountExposer.NUM_AREAS_DEFAULT;
            s = String.format("AreaEventCount: expose when any of %d areas reaches %d events", areas, n);
            if (getMinimumExposureTimeUs() > 0) {
                s += String.format(" (min %s)", formatMinimumExposureTimeS());
            }
        } else if (isFlexTimeEnabled()) {
            s = String.format("ConstantCount: %d events/frame", getPacketSizeEvents());
            if (getMinimumExposureTimeUs() > 0) {
                s += String.format(" (min %s)", formatMinimumExposureTimeS());
            }
        } else if (isRealtimeEnabled()) {
            s = "RealTime playback";
        } else {
            s = String.format("CountDuration: %ss/frame", engFmt.format(getTimesliceUs() * 1e-6f));
        }
        if (viewer != null) {
            syncAreaGridWithModeOverlay(modeOverlayDurationMs(s));
            viewer.showActionText(s);
        }
    }

    /** How long the centered mode overlay stays up for {@code text}. */
    private int modeOverlayDurationMs(String text) {
        if (viewer == null || viewer.getChip() == null || viewer.getChip().getCanvas() == null
                || viewer.getChip().getCanvas().getDisplayMethod() == null) {
            return 0;
        }
        return viewer.getChip().getCanvas().getDisplayMethod().actionTextVisibleMs(text, 0);
    }

    /**
     * Centered accumulation overlay. In AreaEventCount, also flash the area grid
     * for the same interval (f/s count changes).
     */
    private void showAccumulationAction(String text) {
        if (viewer == null || text == null) {
            return;
        }
        if (isAreaEventCountEnabled()) {
            syncAreaGridWithModeOverlay(modeOverlayDurationMs(text));
        }
        viewer.showActionText(text);
    }

    /**
     * While an AreaEventCount mode overlay is up, draw the area grid for the
     * same interval. Other modes drop a temporary grid; a permanent
     * {@code showAreas} grid is left alone.
     */
    void syncAreaGridWithModeOverlay(int durationMs) {
        if (!isAreaEventCountEnabled()) {
            hideTemporaryAreaGrid();
            return;
        }
        if (durationMs <= 0) {
            return;
        }
        AreaEventCountExposer exposer = getAreaEventCountExposer();
        if (exposer != null) {
            exposer.showAreasTemporarily(durationMs);
        }
    }

    /** Hide a grid that was flashed with a mode overlay. */
    void hideTemporaryAreaGrid() {
        if (areaEventCountExposer != null) {
            areaEventCountExposer.hideAreasTemporarily();
        }
    }

    /**
     * Cycles CountDuration → ConstantCount → AreaEventCount → CountDuration.
     * RealTime (T) returns to CountDuration and restores the pre-RealTime timeslice.
     */
    void toggleFlexTime() {
        if (viewer != null && viewer.synchronizedPlaybackRequiresCountDuration()) {
            setFixedTimesliceEnabled();
            viewer.showActionText("CountDuration required for synchronized playback");
            return;
        }
        if (playbackMode == PlaybackMode.RealTime) {
            setFixedTimesliceEnabled();
            return;
        }
        if (!eventCountSlicingAllowed()) {
            setFixedTimesliceEnabled();
            if (viewer != null) {
                viewer.showActionText("CountDuration only (no events in this stream)");
            }
            return;
        }
        if (playbackMode == PlaybackMode.FixedTimeSlice) {
            setFlexTimeEnabled();
        } else if (playbackMode == PlaybackMode.FixedPacketSize) {
            setAreaEventCountEnabled();
        } else {
            setFixedTimesliceEnabled();
        }
    }

    public int getTimesliceUs() {
        return timesliceUs;
    }

    public PlaybackDirection getPlaybackDirection() {
        return playbackDirection;
    }

    public void setPlaybackDirection(PlaybackDirection direction) {
        PlaybackDirection old = playbackDirection;

        this.playbackDirection = direction;
        if (old != direction) {
            areaEventLeftover = null;
        }
        support.firePropertyChange(EVENT_PLAYBACKDIRECTION, old, this.playbackDirection);
    }

    abstract public class MyAction extends AbstractAction {

        protected final String path = "/net/sf/jaer/graphics/icons/";

        public MyAction() {
            super();
        }

        public MyAction(String name, String icon) {
            putValue(Action.NAME, name);
            if (icon != null) {
                putValue(Action.SMALL_ICON, new javax.swing.ImageIcon(getClass().getResource(path + icon + ".gif")));
            }
            putValue("hideActionText", "true");
            putValue(Action.SHORT_DESCRIPTION, name);
        }

        protected void showAction() {
            if (viewer != null) {
                viewer.showActionText((String) getValue(Action.SHORT_DESCRIPTION));
            }
        }

        protected void showAction(String s) {
            if (viewer != null && s != null) {
                viewer.showActionText(s);
            }
        }
    }

    final public class PausePlayAction extends MyAction {

        final String pauseIcon = "Pause16", playIcon = "Play16";

        public PausePlayAction() {
            super("Pause", "Pause16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke("SPACE"));
            putValue(Action.SHORT_DESCRIPTION,
                    "Pause or resume playback (all AEViewers when synchronized)");
        }

        /** Ignore a second Space in the same key event (menu + panel button). */
        private long lastPerformNs;

        public void actionPerformed(ActionEvent e) {
            if (viewer != null) {
                AbstractAEPlayer active = viewer.getAePlayer();
                if (active.pausePlayAction != this) {
                    active.pausePlayAction.actionPerformed(e);
                    return;
                }
            }
            long now = System.nanoTime();
            if (now - lastPerformNs < 80_000_000L) {
                return;
            }
            lastPerformNs = now;
            showAction();
            if (viewer != null) {
                viewer.setPaused(!viewer.isPaused());
                return;
            }
            if (isPaused()) {
                setPaused(false);
                setPauseAction();
            } else {
                setPaused(true);
                setPlayAction();
            }
        }

        protected void setPauseAction() {
            putValue(Action.NAME, "Pause");
            setIcon(pauseIcon);
            putValue(Action.SHORT_DESCRIPTION, "Pause");
        }

        protected void setPlayAction() {
            putValue(Action.NAME, "Play");
            setIcon(playIcon);
            putValue(Action.SHORT_DESCRIPTION, "Play");
        }

        private void setIcon(String icon) {
            putValue(Action.SMALL_ICON, new javax.swing.ImageIcon(getClass().getResource(path + icon + ".gif")));
        }
    }

    final public class ClearMarksAction extends MyAction {

        public ClearMarksAction() {
            super("Clear All Markers", "ClearMarks16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke("control shift M"));
            putValue(Action.SHORT_DESCRIPTION, "Clear IN, OUT, and jump markers");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            clearMarks();
            putValue(Action.SELECTED_KEY, true);
            showAction();
        }
    }

    final public class ClearJumpMarkersAction extends MyAction {

        public ClearJumpMarkersAction() {
            super("Clear Jump Markers", "ClearMarks16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke("control M"));
            putValue(Action.SHORT_DESCRIPTION, "Clear jump markers. IN and OUT stay. Ctrl+Shift+M also clears IN and OUT.");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            int n = clearJumpMarkers();
            putValue(Action.SELECTED_KEY, true);
            showAction(n == 1 ? "Cleared 1 jump marker" : "Cleared " + n + " jump markers");
        }
    }

    final public class MarkInAction extends MyAction {

        public MarkInAction() {
            super("Mark IN", "MarkIn16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke("typed i"));
            putValue(Action.SHORT_DESCRIPTION, "Set IN marker to current position");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            showAction();
            setMarkIn();
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class MarkOutAction extends MyAction {

        public MarkOutAction() {
            super("Mark OUT", "MarkOut16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke("typed o"));
            putValue(Action.SHORT_DESCRIPTION, "Set OUT marker to current position");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            showAction();
            setMarkOut();
            putValue(Action.SELECTED_KEY, true);
        }
    }

    /** Popup that contains this menu item, or null. The item's parent is not always the popup. */
    private static javax.swing.JPopupMenu popupAncestor(Component c) {
        for (Component p = c; p != null; p = p.getParent()) {
            if (p instanceof javax.swing.JPopupMenu menu) {
                return menu;
            }
        }
        return null;
    }

    final public class ToggleMarkAction extends MyAction {

        public ToggleMarkAction() {
            super("Toggle Jump Marker", "ToggleMarker16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke("typed m"));
            putValue(Action.SHORT_DESCRIPTION, "Add a jump marker, or remove the one under the pointer. While playing, the m key marks where the playhead was one reaction time ago (wall clock). Paused: the current playhead.");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (e.getSource() instanceof javax.swing.JMenuItem item
                    && viewer != null && viewer.getPlayerControls() != null) {
                javax.swing.JPopupMenu popup = popupAncestor(item);
                if (popup != null && popup.getInvoker() instanceof PlaybackPositionSlider) {
                    boolean added = viewer.getPlayerControls().toggleJumpMarkerAtPopup();
                    putValue(Action.SELECTED_KEY, true);
                    showAction(added ? "Added jump marker" : "Removed jump marker");
                    return;
                }
            }
            boolean addedMarker = toggleMarker();
            putValue(Action.SELECTED_KEY, true);
            int off = getLastMarkerReactionOffsetMs();
            if (addedMarker && off > 0) {
                showAction(String.format("Added marker (−%d ms)", off));
            } else {
                putValue(Action.SHORT_DESCRIPTION, addedMarker ? "Added marker" : "Removed marker");
                showAction();
            }
        }
    }

    final public class JumpPrevMarkerkAction extends MyAction {

        public JumpPrevMarkerkAction() {
            super("Jump to previous marker", "ToggleMarker16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke("typed j"));
            putValue(Action.SHORT_DESCRIPTION, "Jumps to previous marker (or 2nd previous if jump occurs shortly after previous jump)");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (aeInputStream == null) {
                return;
            }
            armIgnoreRecordingToggleKey();
            boolean succeeded = jumpToPreviousMarker();
            putValue(Action.SELECTED_KEY, true);
            putValue(Action.SHORT_DESCRIPTION, succeeded ? "Jumped to previous marker" : "No previous marker");
            showAction();
        }
    }

    final public class JumpNextMarkerkAction extends MyAction {

        public JumpNextMarkerkAction() {
            super("Jump to next marker", "ToggleMarker16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke("typed k"));

        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (aeInputStream == null) {
                return;
            }
            armIgnoreRecordingToggleKey();
            boolean succeeded = jumpToNextMarker();
            putValue(Action.SELECTED_KEY, true);
            putValue(Action.SHORT_DESCRIPTION, succeeded ? "Jumped to next marker" : "No next marker");
            showAction();
        }
    }

    /** Shift+K. Sparkline rise; lands just before it. Off while playing backwards. */
    final public class JumpNextActivityAction extends MyAction {

        public JumpNextActivityAction() {
            super("Jump to next activity", null);
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_K, InputEvent.SHIFT_DOWN_MASK));
            putValue(Action.SHORT_DESCRIPTION,
                    "Shift+K. Seek to just before the next sparkline activity increase. Off while playing backwards.");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (activityJumpPlayingBackwards()) {
                return;
            }
            showAction(jumpToNextActivity());
        }
    }

    /** Shift+J. Earlier sparkline rise. Off while playing backwards. */
    final public class JumpPrevActivityAction extends MyAction {

        public JumpPrevActivityAction() {
            super("Jump to previous activity", null);
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_J, InputEvent.SHIFT_DOWN_MASK));
            putValue(Action.SHORT_DESCRIPTION,
                    "Shift+J. Seek to just before the previous sparkline activity increase. A second press within 1 s skips the rise just landed on. Off while playing backwards.");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (activityJumpPlayingBackwards()) {
                return;
            }
            showAction(jumpToPreviousActivity());
        }
    }

    /** j. Synchronized playback moves every viewer to this marker's time. */
    protected boolean jumpToPreviousMarker() {
        if (aeInputStream == null) {
            return false;
        }
        return aeInputStream.jumpToPrevMarker();
    }

    /** k. Synchronized playback moves every viewer to this marker's time. */
    protected boolean jumpToNextMarker() {
        if (aeInputStream == null) {
            return false;
        }
        return aeInputStream.jumpToNextMarker();
    }

    /**
     * Shift+K. Overlay text: landed time, or why there was no jump.
     * Playing backwards does not call this.
     */
    protected String jumpToNextActivity() {
        return "No file is playing";
    }

    /** Shift+J. Same contract as {@link #jumpToNextActivity()}. */
    protected String jumpToPreviousActivity() {
        return "No file is playing";
    }

    private boolean activityJumpPlayingBackwards() {
        AbstractAEPlayer active = viewer == null ? this : viewer.getAePlayer();
        if (active != null && active.getPlaybackDirection() == PlaybackDirection.Backward) {
            if (viewer != null) {
                viewer.showActionText("Activity jump is off while playing backwards");
            }
            return true;
        }
        return false;
    }

    private File marksCSVFileChooserShower() {

        JFileChooser fileChooser = new JFileChooser();
        fileChooser.setDialogTitle("Select Location and Name for CSV File");
        fileChooser.setFileSelectionMode(JFileChooser.FILES_ONLY);

        // Set file filter for CSV files
        FileNameExtensionFilter filter = new FileNameExtensionFilter("CSV Files (*.csv)", "csv");
        fileChooser.addChoosableFileFilter(filter);
        fileChooser.setAcceptAllFileFilterUsed(false); // allow also seeing all recordings

        // Set default directory and filename from currently-playing file
        if (aeInputStream == null) {
            JOptionPane.showMessageDialog(viewer, "Marks only available for playback", "Marks are only avaialble during playback", JOptionPane.WARNING_MESSAGE);
            return null;
        }
        if (!(aeInputStream instanceof AEFileInputStream)) {
            JOptionPane.showMessageDialog(viewer, "Marks not yet supported", "Marks are only avaialble for AEFileInputTream (.aedat) files", JOptionPane.WARNING_MESSAGE);
            return null;
        }
        AEFileInputStream aeFileInputStream = (AEFileInputStream) aeInputStream;
        File playingFile = aeFileInputStream.getFile();
        if (playingFile == null) {
            JOptionPane.showMessageDialog(viewer, "Cannot export", "No file playing, cannot export marks", JOptionPane.WARNING_MESSAGE);
            return null;
        }
//        String lastDirectoryPath = prefs.get("lastMarksDir", System.getProperty("user.home"));
//        File defaultDirectory = new File(lastDirectoryPath);
//        if (defaultDirectory.exists() && defaultDirectory.isDirectory()) {
//            fileChooser.setCurrentDirectory(defaultDirectory);
//        } else {
//            fileChooser.setCurrentDirectory(new File(System.getProperty("user.home")));
//        }
//
//        // Set default file name if available
//        String lastFileName = prefs.get("lastMarksFile", "exported-marks.csv");
        fileChooser.setCurrentDirectory(net.sf.jaer.util.JaerTmpdir.markers());
        fileChooser.setSelectedFile(AEFileInputStream.marksCacheFile(playingFile));

        int userSelection = fileChooser.showSaveDialog(null);

        if (userSelection == JFileChooser.APPROVE_OPTION) {
            File selectedFile = fileChooser.getSelectedFile();

            // Ensure the file has a .csv extension
            String filePath = selectedFile.getAbsolutePath();
            if (!filePath.toLowerCase().endsWith(".csv")) {
                selectedFile = new File(filePath + ".csv");
            }

            // Save the chosen directory and file name to preferences
            prefs.put("lastMarksDir", selectedFile.getParent());
            prefs.put("lastMarksFile", selectedFile.getName());

//            JOptionPane.showMessageDialog(null, "CSV file will be: " + selectedFile.getAbsolutePath(),
//                    "File Selected", JOptionPane.INFORMATION_MESSAGE);
            // In a real application, you would now proceed to write your CSV data
            // to 'selectedFile'.
            log.info("Selected file: " + selectedFile.getAbsolutePath());
            return selectedFile;
        } else {
            JOptionPane.showMessageDialog(null, "File selection cancelled.",
                    "Cancelled", JOptionPane.INFORMATION_MESSAGE);
        }
        return null;

    }

    final public class ExportMarksAction extends MyAction {

        public ExportMarksAction() {
            super("Export marks", "Export16");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (!(aeInputStream instanceof AEFileInputStream)) {
                JOptionPane.showMessageDialog(viewer, "Marks not supported", "Marks are not yet supported except for AEFileInputStream", JOptionPane.WARNING_MESSAGE);
                return;
            }
            File f = marksCSVFileChooserShower();
            if (f == null) {
                return;
            }
            // check if file exists already and can be overwritten by showing confirm dialog
            // Check if file exists already and can be overwritten by showing confirm dialog
            if (f.exists()) {
                int result = JOptionPane.showConfirmDialog(
                        viewer,
                        "The file '" + f.getName() + "' already exists. Do you want to overwrite it?",
                        "Confirm Overwrite",
                        JOptionPane.YES_NO_OPTION,
                        JOptionPane.WARNING_MESSAGE
                );
                if (result == JOptionPane.NO_OPTION) {
                    // If the user chooses not to overwrite, return without doing anything
                    log.info("Export cancelled by user: file already exists.");
                    return;
                }
            }

            AEFileInputStream aeFileInputStream = (AEFileInputStream) aeInputStream;
            try {
                aeFileInputStream.marksExportToCSV(f);
                putValue(Action.SELECTED_KEY, true);
                putValue(Action.SHORT_DESCRIPTION, "Exported marks");
                showAction();
            } catch (IOException ex) {
                log.warning("Could not export: " + ex.toString());
                JOptionPane.showMessageDialog(viewer, "Export failed", ex.toString(), JOptionPane.WARNING_MESSAGE);
            }

        }
    }

    final public class ImportMarksAction extends MyAction {

        public ImportMarksAction() {
            super("Import marks", "Import16");
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (!(aeInputStream instanceof AEFileInputStream)) {
                JOptionPane.showMessageDialog(viewer, "Marks not supported", "Marks are not yet supported except for AEFileInputStream", JOptionPane.WARNING_MESSAGE);
                return;
            }
            File f = marksCSVFileChooserShower();
            if (f == null) {
                return;
            }
            AEFileInputStream aeFileInputStream = (AEFileInputStream) aeInputStream;
            try {
                aeFileInputStream.marksImportFromCSV(f);
            } catch (IOException ex) {
                Logger.getLogger(AbstractAEPlayer.class.getName()).log(Level.SEVERE, null, ex);
                putValue(Action.SELECTED_KEY, true);
                putValue(Action.SHORT_DESCRIPTION, "Imported marks");
                showAction();
            } catch (IllegalArgumentException ex) {
                log.warning("Could not  import: " + ex.toString());
                JOptionPane.showMessageDialog(viewer, "Import failed", ex.toString(), JOptionPane.WARNING_MESSAGE);
            }

        }
    }

    final public class PlayAction extends MyAction {

        public PlayAction() {
            super("Play", "Play16");
        }

        public void actionPerformed(ActionEvent e) {
            showAction();
            setPlaybackDirection(PlaybackDirection.Forward);
            setPaused(false);
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class PauseAction extends MyAction {

        public PauseAction() {
            super("Pause", "Pause16");
            // Space is PausePlayAction only (toggle). A second SPACE accelerator
            // here raced the Playback menu during sync playback.
        }

        public void actionPerformed(ActionEvent e) {
            showAction();
            setPaused(true);
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class RewindAction extends MyAction {

        public RewindAction() {
            super("Rewind", "Rewind16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_R, 0));
        }

        public void actionPerformed(ActionEvent e) {
            showAction();
            rewind();
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class ReverseAction extends MyAction {

        public ReverseAction() {
            super("Reverse", "Reverse16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_B, 0));
        }

        public void actionPerformed(ActionEvent e) {
            toggleDirection();
            if (isPlayingForwards()) {
                showAction("Forward");
            } else if (viewer != null && viewer.getChipCanvas() != null) {
                // Persistent "Backwards" caption is drawn by ChipCanvas; repaint
                // so a paused player shows it immediately.
                viewer.getChipCanvas().repaint();
            }
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class PlayBackwardsAction extends MyAction {

        public PlayBackwardsAction() {
            super("Play Backwards", "PlayBackwards16");
        }

        public void actionPerformed(ActionEvent e) {
            showAction();
            setPlaybackDirection(PlaybackDirection.Backward);
            setPaused(false);
            putValue(Action.SELECTED_KEY, true);
        }
    }

    private final EngineeringFormat engFmt = new EngineeringFormat();

    private final String speedText(boolean faster) {
        if (isAreaEventCountEnabled()) {
            AreaEventCountExposer exposer = getAreaEventCountExposer();
            int n = exposer != null ? exposer.getEventCount() : AreaEventCountExposer.EVENT_COUNT_DEFAULT;
            int areas = exposer != null ? exposer.getAllocatedAreaCount() : AreaEventCountExposer.NUM_AREAS_DEFAULT;
            return String.format("DVS accumulation %s to %d events/area (%d areas)",
                    faster ? "increased" : "reduced", n, areas);
        }
        String fpsStr = isFlexTimeEnabled() ? "" : String.format(" (%sFPS)", engFmt.format(1e6f / getTimesliceUs()));
        return String.format("DVS accumulation %s to %s%s%s", faster ? "increased" : "reduced",
                isFlexTimeEnabled() ? Integer.toString(getPacketSizeEvents()) : engFmt.format(1e-6f * getTimesliceUs()),
                isFlexTimeEnabled() ? " events" : "s",
                fpsStr
        );
    }

    final public class AccumulationIncreaseAction extends MyAction {

        public AccumulationIncreaseAction() {
            super("Increase event accumulation", "Faster16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_F, 0));
        }

        public void actionPerformed(ActionEvent e) {
            speedUp();
            showAccumulationAction(speedText(true));
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class AccumulationDecreaseAction extends MyAction {

        public AccumulationDecreaseAction() {
            super("Decrease event accumulation", "Slower16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_S, 0));
        }

        public void actionPerformed(ActionEvent e) {
            slowDown();
            showAccumulationAction(speedText(false));
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class CoarseAccumulationIncreaseAction extends MyAction {

        public CoarseAccumulationIncreaseAction() {
            super("Increase event accumulation a lot", "Faster16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_F, InputEvent.ALT_DOWN_MASK));
            putValue(Action.SHORT_DESCRIPTION,
                    "Alt+F. Multiply slice duration or event count by the coarse factor (default 100×). File → Preferences → Playback.");
        }

        public void actionPerformed(ActionEvent e) {
            speedUpCoarse();
            showAccumulationAction(speedText(true));
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class CoarseAccumulationDecreaseAction extends MyAction {

        public CoarseAccumulationDecreaseAction() {
            super("Decrease event accumulation a lot", "Slower16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_S, InputEvent.ALT_DOWN_MASK));
            putValue(Action.SHORT_DESCRIPTION,
                    "Alt+S. Divide slice duration or event count by the coarse factor (default 100×). File → Preferences → Playback.");
        }

        public void actionPerformed(ActionEvent e) {
            slowDownCoarse();
            showAccumulationAction(speedText(false));
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class StepForwardAction extends MyAction {

        public StepForwardAction() {
            super("Step forward", "StepForward16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_PERIOD, 0));
        }

        public void actionPerformed(ActionEvent e) {
            showAction();
            setDirectionForwards(true);
            doSingleStep();
//            if (viewer != null) {
//                viewer.interruptViewloop();
//            }
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class StepBackwardAction extends MyAction {

        public StepBackwardAction() {
            super("Step backward", "StepBack16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_COMMA, 0));
        }

        public void actionPerformed(ActionEvent e) {
            showAction();
            if (viewer != null && viewer.offerLiveTimeshiftStepBack()) {
                setDirectionBackwards(true);
                doSingleStep();
                putValue(Action.SELECTED_KEY, true);
                return;
            }
            setDirectionBackwards(true);
            doSingleStep();
//            if (viewer != null) {
//                viewer.interruptViewloop();
//            }
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class JogForwardAction extends MyAction {

        public JogForwardAction() {
            super("Jog forward", "StepForward16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_PERIOD, java.awt.event.InputEvent.SHIFT_MASK | java.awt.event.InputEvent.CTRL_MASK));
            putValue(Action.SHORT_DESCRIPTION, "Jogs forwards N packets");
        }

        public void actionPerformed(ActionEvent e) {
            showAction(String.format("Jog forwards %d", getJogPacketCount()));
            jogForwards(getJogPacketCount());
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class JogBackwardAction extends MyAction {

        public JogBackwardAction() {
            super("Jog backward", "StepBack16");
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_COMMA, java.awt.event.InputEvent.SHIFT_MASK | java.awt.event.InputEvent.CTRL_MASK));
            putValue(Action.SHORT_DESCRIPTION, "Jumps back N forward view slices (to recording start if history covers it)");
        }

        public void actionPerformed(ActionEvent e) {
            showAction(String.format("Jog backwards %d view slices", getJogPacketCount()));
            if (viewer != null && viewer.offerLiveTimeshiftStepBack()) {
                putValue(Action.SELECTED_KEY, true);
                return;
            }
            jogBackwards(getJogPacketCount());
            // Sync playback already moved the shared playhead and refreshed.
            // A single-file jog only queues history; the parked ViewLoop must be woken.
            if (isPaused() && (viewer == null || !viewer.synchronizedPlaybackRequiresCountDuration())) {
                doSingleStep();
            }
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class CancelJogAction extends MyAction {

        public CancelJogAction() {
            super("Cancel jog", null);
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0));
            putValue(Action.SHORT_DESCRIPTION, "Cancel queued jog packets (Esc); useful for slow HDF5 seeks");
        }

        public void actionPerformed(ActionEvent e) {
            if (isJogOccurring()) {
                cancelJog();
            }
            putValue(Action.SELECTED_KEY, true);
        }
    }

    final public class ToggleFlextimeAction extends MyAction {

        public ToggleFlextimeAction() {
            super("Cycle accumulation method", null);
            putValue(Action.ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_T, 0));
            putValue(Action.SHORT_DESCRIPTION, "Cycles CountDuration, ConstantCount, and AreaEventCount accumulation (T)");
        }

        public void actionPerformed(ActionEvent e) {
            toggleFlexTime();
            showPlaybackModeAction();
            putValue(Action.SELECTED_KEY, isFlexTimeEnabled() || isAreaEventCountEnabled());
        }
    }

//    final public class SyncPlaybackAction extends AbstractAction{
//        public SyncPlaybackAction (){
//            super("Synchronized playback");
//        }
//
//        public void actionPerformed (ActionEvent e){
//            log.info(e.toString());
//
//            if ( getViewer() == null ){
//                return;
//            }
//            getViewer().getJaerViewer().getToggleSyncEnabledAction().actionPerformed(e);
//        }
//    }
    @Override
    public String toString() {
        AreaEventCountExposer exposer = areaEventCountExposer;
        return String.format("AEPlayer paused=%s repeat=%s playBackDirection=%s playBackMode=%s timesliceUs=%d packetSizeEvents=%d minExposure=%ss maxExposure=%ss areaEventCount=%s",
                paused, repeat, playbackDirection, playbackMode, timesliceUs, packetSizeEvents,
                formatMinimumExposureTimeS(), formatMaximumExposureTimeS(),
                exposer != null ? Integer.toString(exposer.getEventCount()) : "n/a");
    }

    /**
     * @return the jogPacketCount
     */
    public int getJogPacketCount() {
        return this.jogPacketCount;
    }

    /**
     * @param jogPacketCount the jogPacketCount to set
     */
    public void setJogPacketCount(int jogPacketCount) {
        this.jogPacketCount = jogPacketCount;
        viewer.prefs.putInt("AbstractAEPlayer.jogPacketCount", jogPacketCount);
        viewHistory.setJogPacketCount(jogPacketCount);
    }

    public int getMarkerReactionTimeMs() {
        return markerReactionTimeMs;
    }

    public int getLastMarkerReactionOffsetMs() {
        return lastMarkerReactionOffsetMs;
    }

    /**
     * While playing, {@code m} marks where the playhead was this many milliseconds
     * of wall-clock time ago. Paused playback always uses the current playhead.
     * 0 marks the current playhead. The same value is kept on every viewer player
     * and on {@link net.sf.jaer.SyncPlayer}, because the preferences dialog writes
     * whichever player {@link net.sf.jaer.graphics.AEViewer#getAePlayer()} returns.
     */
    public void setMarkerReactionTimeMs(int markerReactionTimeMs) {
        if (markerReactionTimeMs < 0) {
            markerReactionTimeMs = 0;
        }
        this.markerReactionTimeMs = markerReactionTimeMs;
        if (viewer == null) {
            return;
        }
        viewer.prefs.putInt("AbstractAEPlayer.markerReactionTimeMs", markerReactionTimeMs);
        var host = viewer.getJaerViewer();
        if (host == null) {
            return;
        }
        var sync = host.getSyncPlayer();
        if (sync != null && sync != this) {
            sync.markerReactionTimeMs = markerReactionTimeMs;
        }
        for (var v : host.getViewers()) {
            if (v != null && v.aePlayer != null && v.aePlayer != this) {
                v.aePlayer.markerReactionTimeMs = markerReactionTimeMs;
            }
        }
    }

}
