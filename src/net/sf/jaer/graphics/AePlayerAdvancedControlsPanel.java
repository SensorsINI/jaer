/*
 * To change this template, choose Tools | Templates
 * and open the template in the editor.
 */

 /*
 * AePlayerAdvancedControlsPanel.java
 *
 * Created on Aug 3, 2009, 12:34:34 AM
 */
package net.sf.jaer.graphics;

import java.awt.Component;
import java.awt.MouseInfo;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.event.MouseWheelListener;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.AbstractAction;
import javax.swing.Action;
import javax.swing.ButtonGroup;
import javax.swing.JCheckBox;
import javax.swing.JRadioButtonMenuItem;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPopupMenu;
import javax.swing.JSlider;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import net.sf.jaer.JAERViewer;
import net.sf.jaer.SyncPlayer;
import net.sf.jaer.eventio.AEFileInputStream;
import net.sf.jaer.eventio.AEFileInputStream.Marks;
import net.sf.jaer.eventio.AEFileInputStreamInterface;
import net.sf.jaer.eventio.AEInputStream;
import net.sf.jaer.eventio.aedat4.Aedat4FileInputStream;
import net.sf.jaer.graphics.AbstractAEPlayer.PlaybackMode;
import net.sf.jaer.eventprocessing.filter.AreaEventCountExposer;

/**
 * All the controls for playback are in this GUI.
 *
 * @author tobi
 */
public class AePlayerAdvancedControlsPanel extends javax.swing.JPanel implements PropertyChangeListener {

    static final Logger log = Logger.getLogger("net.sf.jaer");
    private AbstractAEPlayer aePlayer;
    private final AEViewer aeViewer;
    MoreLessAction moreLessAction = new MoreLessAction();
    private volatile boolean sliderDontProcess = false; // semaphore used to prevent slider actions when slider is set programmatically
    /** JSlider label table; Hashtable forbids null keys (NPE on put/remove). */
    private final Hashtable<Integer, JLabel> marksTable = new Hashtable<Integer, JLabel>() {
        @Override
        public synchronized JLabel put(Integer key, JLabel value) {
            if (key == null || value == null) {
                return null;
            }
            return super.put(key, value);
        }

        @Override
        public synchronized JLabel remove(Object key) {
            if (key == null) {
                return null;
            }
            return super.remove(key);
        }
    };
    private final JLabel markInLabel, markOutLabel, markerLabel;
    private Integer markInPosition = null, markOutPosition = null, markPosition = null; // store keys in markTable so we can remove them
    private JPopupMenu markerPopupMenu = null;
    private JRadioButtonMenuItem activityHistogramItem;
    private JRadioButtonMenuItem activityIncreaseHistogramItem;
    /** Slider x of the right-click that opened the marker menu, or -1. */
    private int popupClickX = -1;
    /** Mouse slop around a jump-marker tick. The line itself is only a few pixels wide. */
    static final int JUMP_MARKER_HIT_PX = 16;
    /**
     * Marks closer than this on screen are one tick. A long recording quantizes
     * many event indices onto the same pixel; one click should clear that tick.
     */
    static final int JUMP_MARKER_SAME_TICK_PX = 3;

    /**
     * Creates new form AePlayerAdvancedControlsPanel.
     *
     * @param viewer the viewer to control.
     */
    public AePlayerAdvancedControlsPanel(AEViewer viewer) {
        this.markOutLabel = new JLabel("]");
        this.markInLabel = new JLabel("[");
        this.markerLabel = new JLabel("^");
        markInLabel.setForeground(new java.awt.Color(20, 180, 60));
        markOutLabel.setForeground(new java.awt.Color(220, 60, 20));
        markInLabel.setFont(markInLabel.getFont().deriveFont(java.awt.Font.BOLD, 12f));
        markOutLabel.setFont(markOutLabel.getFont().deriveFont(java.awt.Font.BOLD, 12f));
        markerLabel.setForeground(new java.awt.Color(200, 160, 0));
        markInLabel.setToolTipText("IN marker");
        markOutLabel.setToolTipText("OUT marker");
        markerLabel.setToolTipText("Marker");
        this.aeViewer = viewer;
        this.aePlayer = viewer.getAePlayer();
        initComponents();
        setAePlayer(viewer.getAePlayer()); // TODO double set needed because aePlayer is needed in initComponents and we still need to do more component binding in setAePlayer
        moreControlsPanel.setVisible(false);
        markerPopupMenu = new JPopupMenu("Markers");
        ButtonGroup histogramMode = new ButtonGroup();
        activityHistogramItem = new JRadioButtonMenuItem("Activity");
        activityHistogramItem.setToolTipText("Log event rate vs time, including a slow baseline.");
        activityIncreaseHistogramItem = new JRadioButtonMenuItem("Activity increase");
        activityIncreaseHistogramItem.setToolTipText(
                "<html>High-pass the activity histogram so rises stand out.<br>"
                + "Shift+J and Shift+K use this trace.</html>");
        histogramMode.add(activityHistogramItem);
        histogramMode.add(activityIncreaseHistogramItem);
        activityHistogramItem.addActionListener(e -> {
            if (activityHistogramItem.isSelected()) {
                aeViewer.setSparklineHighpass(false);
            }
        });
        activityIncreaseHistogramItem.addActionListener(e -> {
            if (activityIncreaseHistogramItem.isSelected()) {
                aeViewer.setSparklineHighpass(true);
            }
        });
        fillMarkerPopupMenu();
        markerPopupMenu.addPopupMenuListener(new PopupMenuListener() {
            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent e) {
                syncHistogramModeMenu();
                // mousePressed/Released already stored the click on the slider.
                // MouseInfo is only a fallback, and it can be off once the menu is up.
                if (popupClickX >= 0) {
                    return;
                }
                java.awt.PointerInfo info = MouseInfo.getPointerInfo();
                if (info == null) {
                    popupClickX = -1;
                    return;
                }
                Point p = new Point(info.getLocation());
                SwingUtilities.convertPointFromScreen(p, playerSlider);
                popupClickX = p.x;
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent e) {
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent e) {
            }
        });
        // PlaybackSliderUI click-to-seek; begin/end before setValue so doSingleStep
        // does not steal the pause state. Do not replace TrackListener as a
        // MouseListener only — that drops mouseDragged on Aqua (fIsDragging).
        playerSlider.setSeekGestureHandler(this::beginSliderSeekGesture, this::endSliderSeekGesture);
        playerSlider.setComponentPopupMenu(markerPopupMenu);
//        playerSlider.setExtent(100);
        repeatPlaybackButton.setSelected(aePlayer.isRepeat());
    }

    /**
     * Utility method to find out if the slider is being manipulated, so that
     * event filters and other processing can be turned off for better
     * responsiveness.
     *
     * @return true if the slider is currently being manipulated.
     */
    public boolean isSliderBeingAdjusted() {
        return playerSlider.getValueIsAdjusting();
    }

    /**
     * Use this method to add this to the AEFileInputStream listener list for
     * position updates.
     *
     * @param is the input stream.
     */
    public void addMeToPropertyChangeListeners(AEFileInputStreamInterface is) {
//        is.getSupport().addPropertyChangeListener(AEInputStream.EVENT_MARK_IN_SET, this);
//        is.getSupport().addPropertyChangeListener(AEInputStream.EVENT_MARK_OUT_SET, this);
//        is.getSupport().addPropertyChangeListener(AEInputStream.EVENT_MARKS_CLEARED, this);
//        is.getSupport().addPropertyChangeListener(AEInputStream.EVENT_POSITION, this);
        is.getSupport().addPropertyChangeListener(this);
        bindSliderToStream(is);
    }

    public void removeMeFromPropertyChangeListeners(AEFileInputStreamInterface is) {
        if (is != null) {
            is.getSupport().removePropertyChangeListener(this);
        }
    }

    /** Slider positions already mapped. Used while recording before a reader is open. */
    public void showMarkPositions(Integer inPos, Integer outPos, java.util.Collection<Integer> others) {
        marksTable.clear();
        markInPosition = null;
        markOutPosition = null;
        putMark(inPos, markInLabel);
        markInPosition = inPos;
        putMark(outPos, markOutLabel);
        markOutPosition = outPos;
        if (others != null) {
            for (Integer p : others) {
                putMark(p, markerLabel);
            }
        }
        refreshSliderMarkPaint();
    }

    /** Move existing file marks as the recording grows. */
    public void repositionMarksFromStream() {
        reapplyMarksFromStream(playbackStream());
    }

    /**
     * Attach the log event-rate sparkline to the current file (EDT).
     */
    public void bindEventRateSparkline(AEFileInputStreamInterface stream) {
        bindSliderToStream(stream);
    }

    /**
     * Marker actions plus the histogram radios. {@link #setAePlayer} rebuilds
     * this menu when the player is replaced, so the radios have to be added here
     * and not only in the constructor.
     */
    private void fillMarkerPopupMenu() {
        if (markerPopupMenu == null || aePlayer == null) {
            return;
        }
        markerPopupMenu.removeAll();
        markerPopupMenu.add(aePlayer.pausePlayAction);
        markerPopupMenu.add(aePlayer.markInAction);
        markerPopupMenu.add(aePlayer.markOutAction);
        markerPopupMenu.add(aePlayer.toggleMarkerAction);
        markerPopupMenu.add(aePlayer.clearJumpMarkersAction);
        markerPopupMenu.add(aePlayer.clearMarksAction);
        if (activityHistogramItem == null) {
            return;
        }
        markerPopupMenu.addSeparator();
        markerPopupMenu.add(activityHistogramItem);
        markerPopupMenu.add(activityIncreaseHistogramItem);
        syncHistogramModeMenu();
    }

    /** Right-click radios: Activity, or Activity increase (high-pass). */
    void syncHistogramModeMenu() {
        if (activityHistogramItem == null || aeViewer == null) {
            return;
        }
        boolean increase = aeViewer.isSparklineHighpass();
        activityIncreaseHistogramItem.setSelected(increase);
        activityHistogramItem.setSelected(!increase);
    }

    private String histogramModeLabel() {
        return aeViewer.isSparklineHighpass()
                ? "activity increase (high-passed log event rate vs time)"
                : "activity (log event rate vs time)";
    }

    /**
     * Messages come back here from e.g. programmatic state changes, like a new
     * aePlayer file position. This methods sets the GUI components to a
     * consistent state, using a flag to tell the slider that it has not been
     * set by a user mouse action
     */
    public void propertyChange(PropertyChangeEvent evt) {
        try {
            if (evt.getSource() instanceof AEFileInputStreamInterface) {
                if (evt.getPropertyName().equals(AEInputStream.EVENT_POSITION)) { // comes from AEFileInputStream
                    if (aeViewer.isViewLoopSuspendedForOfflineExport()) {
                        // Exclusive stream park (legacy); do not drive the slider from a scan.
                        return;
                    }
                    sliderDontProcess = true;
                    // note this cool semaphore/flag trick to avoid processing the
                    // event generated when we programmatically set the slider position here
                    playerSlider.setValue(Math.round(sliderFractionForThumb() * playerSlider.getMaximum()));
                    if (moreControlsPanel.isVisible() || aeViewer.aePlayer.getAEInputStream() != null) {
                        eventField.setText(Long.toString(aeViewer.aePlayer.position()));
                        timeField.setText(Integer.toString(aeViewer.aePlayer.getTime()));
                    }
                } else if (evt.getPropertyName().equals(AEInputStream.EVENT_MARK_IN_SET)) {
                    synchronized (aePlayer) {
                        AEFileInputStreamInterface src = streamFrom(evt);
                        Integer pos = sliderPosFromEvent(evt, src);
                        if (markInPosition != null) {
                            marksTable.remove(markInPosition);
                        }
                        markInPosition = pos;
                        putMark(markInPosition, markInLabel);
                        refreshSliderMarkPaint();
                    }
                } else if (evt.getPropertyName().equals(AEInputStream.EVENT_MARK_OUT_SET)) {
                    synchronized (aePlayer) {
                        AEFileInputStreamInterface src = streamFrom(evt);
                        Integer pos = sliderPosFromEvent(evt, src);
                        if (markOutPosition != null) {
                            marksTable.remove(markOutPosition);
                        }
                        markOutPosition = pos;
                        putMark(markOutPosition, markOutLabel);
                        refreshSliderMarkPaint();
                    }
                } else if (evt.getPropertyName().equals(AEInputStream.EVENT_MARK_TOGGLED)) {
                    synchronized (aePlayer) {
                        applyMarkToggled(evt, streamFrom(evt));
                    }
                } else if (evt.getPropertyName().equals(AEInputStream.EVENT_MARKS_CLEARED)) {
                    clearSliderMarks();
                } else if (evt.getPropertyName().equals(AEInputStream.EVENT_MARKS_LOADED)) {
                    if (evt.getNewValue() instanceof Marks marks) {
                        setMarks(marks);
                    } else {
                        reapplyMarksFromStream(streamFrom(evt));
                    }
                    playerSlider.repaint();
                } else if (evt.getPropertyName().equals(AEInputStream.EVENT_INIT)) {
                    if (evt.getSource() instanceof AEFileInputStreamInterface stream) {
                        bindSliderToStream(stream);
                    }
                }
            } else if (evt.getPropertyName().equals(AEInputStream.EVENT_MARKS_CLEARED)) {
                // SyncPlayer (and other AbstractAEPlayer sources) are not AEFileInputStreamInterface
                clearSliderMarks();
            } else if (evt.getPropertyName().equals(AEInputStream.EVENT_MARK_TOGGLED)) {
                synchronized (aePlayer) {
                    applyMarkToggled(evt, playbackStream());
                }
            } else if (evt.getPropertyName().equals(AEInputStream.EVENT_MARK_IN_SET)
                    || evt.getPropertyName().equals(AEInputStream.EVENT_MARK_OUT_SET)
                    || evt.getPropertyName().equals(AEInputStream.EVENT_MARKS_LOADED)) {
                if (AEInputStream.EVENT_MARKS_LOADED.equals(evt.getPropertyName())
                        && evt.getNewValue() instanceof Marks marks) {
                    setMarks(marks);
                } else if (AEInputStream.EVENT_MARK_IN_SET.equals(evt.getPropertyName())) {
                    Integer pos = sliderPosFromEvent(evt, playbackStream());
                    if (markInPosition != null) {
                        marksTable.remove(markInPosition);
                    }
                    markInPosition = pos;
                    putMark(markInPosition, markInLabel);
                    refreshSliderMarkPaint();
                } else if (AEInputStream.EVENT_MARK_OUT_SET.equals(evt.getPropertyName())) {
                    Integer pos = sliderPosFromEvent(evt, playbackStream());
                    if (markOutPosition != null) {
                        marksTable.remove(markOutPosition);
                    }
                    markOutPosition = pos;
                    putMark(markOutPosition, markOutLabel);
                    refreshSliderMarkPaint();
                }
            } else if (evt.getPropertyName().equals(AbstractAEPlayer.EVENT_TIMESLICE_US)) { // TODO replace with public static Sttring
                timesliceSpinner.setValue(aePlayer.getTimesliceUs());
            } else if (evt.getPropertyName().equals(AbstractAEPlayer.EVENT_PACKETSIZEEVENTS)) {
                if (!aePlayer.isAreaEventCountEnabled()) {
                    packetSizeSpinner.setValue(aePlayer.getPacketSizeEvents());
                }
            } else if (evt.getPropertyName().equals(AbstractAEPlayer.EVENT_AREA_EVENT_COUNT)) {
                packetSizeSpinner.setValue(evt.getNewValue());
            } else if (evt.getPropertyName().equals(AbstractAEPlayer.EVENT_NUM_AREAS)) {
                if (numAreasSpinner != null && evt.getNewValue() instanceof Number n) {
                    int v = n.intValue();
                    if (((Number) numAreasSpinner.getValue()).intValue() != v) {
                        numAreasSpinner.setValue(v);
                    }
                }
            } else if (evt.getPropertyName().equals(AbstractAEPlayer.EVENT_MINIMUM_EXPOSURE_TIME)) {
                refreshMinimumExposureField();
            } else if (evt.getPropertyName().equals(AbstractAEPlayer.EVENT_MAXIMUM_EXPOSURE_TIME)) {
                refreshMaximumExposureField();
            } else if (evt.getPropertyName().equals(AbstractAEPlayer.EVENT_PLAYBACKMODE)) {
                switch (aePlayer.getPlaybackMode()) {
                    case FixedPacketSize:
                        fixedPacketSizeButton.setSelected(true);
                        packetSizeSpinner.setValue(aePlayer.getPacketSizeEvents());
                        break;
                    case FixedTimeSlice:
                        fixedTimeSliceButton.setSelected(true);
                        break;
                    case AreaEventCount:
                        areaEventCountButton.setSelected(true);
                        if (aePlayer.getAreaEventCountExposer() != null) {
                            packetSizeSpinner.setValue(aePlayer.getAreaEventCountExposer().getEventCount());
                        }
                        break;
                    case RealTime:
                        realtimeButton.setSelected(true);
                        break;
                }
                updateCountModeControlEnablement();
            } else if (evt.getPropertyName().equals(AbstractAEPlayer.EVENT_PAUSED)) {
                aePlayer.pausePlayAction.setPlayAction();
            } else if (evt.getPropertyName().equals(AbstractAEPlayer.EVENT_RESUMED)) {
                aePlayer.pausePlayAction.setPauseAction();
            } else if (evt.getPropertyName().equals(AbstractAEPlayer.EVENT_REPEAT)) {
                repeatPlaybackButton.setSelected((boolean) evt.getNewValue());
            }
        } catch (Throwable t) {
            log.log(Level.WARNING, "caught error in player control panel", t);
        }
    }

    public JCheckBox getSyncPlaybackCheckBox() {
        return syncPlaybackCheckBox;
    }

    private float getPlaybackSliderFraction() {
        AEFileInputStreamInterface stream = aeViewer.aePlayer.getAEInputStream();
        if (stream == null) {
            log.warning("AEViewer.AEPlayer.getPlaybackSliderFraction: null fileAEInputStream, returning 0");
            return 0;
        }
        return stream.getPlaybackSliderFraction();
    }

    /**
     * Thumb position. Synced viewers share one axis from the earliest start to
     * the latest end, so both handles show the same fraction of that span.
     */
    private float sliderFractionForThumb() {
        SyncPlayer sync = syncedPlayer();
        if (sync != null) {
            return sync.sliderFractionForPlayhead();
        }
        return getPlaybackSliderFraction();
    }

    /**
     * Place this stream's sparkline on the shared time axis. A 2 h camera next
     * to a 4 h camera draws only on the left half of the track.
     */
    public void applySyncedSparklineSpan() {
        if (playerSlider == null) {
            return;
        }
        SyncPlayer sync = syncedPlayer();
        AEFileInputStreamInterface stream = playbackStream();
        if (sync == null || stream == null || !stream.usesTimeMappedSlider()) {
            playerSlider.setSparklineTimeSpan(0f, 1f);
            return;
        }
        playerSlider.setSparklineTimeSpan(sync.streamStartFraction(stream), sync.streamEndFraction(stream));
    }

    private SyncPlayer syncedPlayer() {
        if (aeViewer == null) {
            return null;
        }
        JAERViewer jv = aeViewer.getJaerViewer();
        if (jv == null || !jv.isSyncEnabled() || jv.getViewers().size() < 2 || jv.getSyncPlayer() == null) {
            return null;
        }
        return jv.getSyncPlayer();
    }

    private void bindSliderToStream(AEFileInputStreamInterface stream) {
        if (stream instanceof net.sf.jaer.eventio.aedat4.Aedat4FileInputStream a4 && a4.isLiveTail()) {
            playerSlider.setToolTipText(
                    "Recording time since this file started. Overlay is "
                    + histogramModeLabel()
                    + ". Right-click to choose Activity or Activity increase.");
            reapplyMarksFromStream(stream);
            return;
        }
        float[] rates = stream != null ? aeViewer.sparklineRates(stream) : null;
        boolean[] night = stream != null ? stream.getEventRateBinNight() : null;
        boolean timeMapped = stream != null && stream.usesTimeMappedSlider();
        playerSlider.setLogRelativeRates(timeMapped ? rates : null, timeMapped ? night : null);
        applySyncedSparklineSpan();
        if (timeMapped && night != null) {
            playerSlider.setToolTipText(
                    "Playback position in recording time. Overlay is "
                    + histogramModeLabel()
                    + ". Blue is local daytime (06:00–18:00), red is night. Right-click to choose Activity or Activity increase.");
        } else if (timeMapped) {
            playerSlider.setToolTipText(
                    "Playback position in recording time. Overlay is "
                    + histogramModeLabel()
                    + " (5th–98th percentile). Right-click to choose Activity or Activity increase.");
        } else {
            playerSlider.setToolTipText("Shows and controls playback position (in events, not time)");
        }
        reapplyMarksFromStream(stream);
        if (log.isLoggable(Level.FINE) || timeMapped) {
            String msg = String.format(
                    "AEPlayer sparkline bind: stream=%s timeMapped=%s rates=%s",
                    stream == null ? "null" : stream.getClass().getSimpleName(),
                    timeMapped,
                    rates == null ? "null" : Integer.toString(rates.length));
            if (timeMapped) {
                log.info(msg);
            } else {
                log.fine(msg);
            }
        }
    }

    /**
     * ConstantCount / AreaEventCount need polarity events.
     */
    public void setEventCountSlicingEnabled(boolean allowed) {
        if (fixedPacketSizeButton != null) {
            fixedPacketSizeButton.setEnabled(allowed);
        }
        if (areaEventCountButton != null) {
            areaEventCountButton.setEnabled(allowed);
        }
        if (packetSizeSpinner != null) {
            packetSizeSpinner.setEnabled(allowed);
        }
        updateCountModeControlEnablement();
    }

    private void updateCountModeControlEnablement() {
        boolean allowed = aePlayer != null && aePlayer.eventCountSlicingAllowed();
        boolean countMode = aePlayer != null && (aePlayer.isFlexTimeEnabled() || aePlayer.isAreaEventCountEnabled());
        boolean area = aePlayer != null && aePlayer.isAreaEventCountEnabled();
        if (numAreasSpinner != null) {
            numAreasSpinner.setEnabled(allowed && area);
        }
        if (minExposureField != null) {
            minExposureField.setEnabled(allowed && countMode);
        }
        if (minExposureLabel != null) {
            minExposureLabel.setEnabled(allowed && countMode);
        }
        if (maxExposureField != null) {
            maxExposureField.setEnabled(allowed && countMode);
        }
        if (maxExposureLabel != null) {
            maxExposureLabel.setEnabled(allowed && countMode);
        }
        if (areasLabel != null) {
            areasLabel.setEnabled(allowed && area);
        }
    }

    private void refreshMinimumExposureField() {
        if (minExposureField == null || aePlayer == null) {
            return;
        }
        String s = aePlayer.formatMinimumExposureTimeS();
        if (!s.equals(minExposureField.getText())) {
            minExposureField.setText(s);
        }
    }

    private void refreshMaximumExposureField() {
        if (maxExposureField == null || aePlayer == null) {
            return;
        }
        String s = aePlayer.formatMaximumExposureTimeS();
        if (!s.equals(maxExposureField.getText())) {
            maxExposureField.setText(s);
        }
    }

    private void commitMinimumExposureField() {
        if (aePlayer == null || minExposureField == null) {
            return;
        }
        try {
            float s = aePlayer.getMinimumExposureTimeFormat().parseFloat(minExposureField.getText().trim());
            aePlayer.setMinimumExposureTimeS(s);
            refreshMinimumExposureField();
        } catch (Exception e) {
            log.warning(e.toString());
            minExposureField.selectAll();
            refreshMinimumExposureField();
        }
    }

    private void commitMaximumExposureField() {
        if (aePlayer == null || maxExposureField == null) {
            return;
        }
        try {
            float s = aePlayer.getMinimumExposureTimeFormat().parseFloat(maxExposureField.getText().trim());
            aePlayer.setMaximumExposureTimeS(s);
            refreshMaximumExposureField();
        } catch (Exception e) {
            log.warning(e.toString());
            maxExposureField.selectAll();
            refreshMaximumExposureField();
        }
    }

    private void rightAlignNumericFields() {
        if (timeField != null) {
            timeField.setHorizontalAlignment(JTextField.RIGHT);
        }
        if (eventField != null) {
            eventField.setHorizontalAlignment(JTextField.RIGHT);
        }
        if (minExposureField != null) {
            minExposureField.setHorizontalAlignment(JTextField.RIGHT);
        }
        if (maxExposureField != null) {
            maxExposureField.setHorizontalAlignment(JTextField.RIGHT);
        }
        rightAlignSpinner(timesliceSpinner);
        rightAlignSpinner(packetSizeSpinner);
        rightAlignSpinner(numAreasSpinner);
    }

    private static void rightAlignSpinner(JSpinner spinner) {
        if (spinner == null) {
            return;
        }
        if (spinner.getEditor() instanceof JSpinner.DefaultEditor editor) {
            editor.getTextField().setHorizontalAlignment(JTextField.RIGHT);
        }
    }

    /** Mouse wheel uses the spinner's next/previous (octave for time/count, ±1 for areas). */
    private static void installSpinnerMouseWheel(JSpinner spinner) {
        if (spinner == null) {
            return;
        }
        MouseWheelListener wheel = (MouseWheelEvent e) -> {
            if (!spinner.isEnabled()) {
                return;
            }
            e.consume();
            int rotation = e.getWheelRotation();
            if (rotation == 0) {
                return;
            }
            Object next = rotation < 0 ? spinner.getNextValue() : spinner.getPreviousValue();
            if (next != null) {
                spinner.setValue(next);
            }
        };
        spinner.addMouseWheelListener(wheel);
        for (Component child : spinner.getComponents()) {
            child.addMouseWheelListener(wheel);
            if (child instanceof JSpinner.DefaultEditor editor) {
                editor.getTextField().addMouseWheelListener(wheel);
            }
        }
    }

    private void installExposureFieldMouseWheel(JTextField field, boolean min) {
        field.addMouseWheelListener((MouseWheelEvent e) -> {
            if (!field.isEnabled() || aePlayer == null) {
                return;
            }
            e.consume();
            int rotation = e.getWheelRotation();
            if (rotation == 0) {
                return;
            }
            float cur = min ? aePlayer.getMinimumExposureTimeS() : aePlayer.getMaximumExposureTimeS();
            float next = AbstractAEPlayer.octaveStepExposureTimeS(cur, rotation < 0);
            if (min) {
                aePlayer.setMinimumExposureTimeS(next);
            } else {
                aePlayer.setMaximumExposureTimeS(next);
            }
        });
    }

    /**
     * @return the playerSlider
     */
    public javax.swing.JSlider getPlayerSlider() {
        return playerSlider;
    }

    /**
     * Recording scrubber: slider only until timeshift, then the pause/step row too.
     */
    void showRecordingScrubber(boolean show, boolean fullControls) {
        moreControlsPanel.setVisible(show && fullControls);
        showMoreControlsButton.setVisible(!show || fullControls);
        if (show) {
            setVisible(true);
        }
    }

    /** Keep the thumb on the live edge without seeking. */
    void pinSliderToEnd() {
        if (playerSlider.getValueIsAdjusting()) {
            return;
        }
        int end = playerSlider.getMaximum();
        if (playerSlider.getValue() == end) {
            return;
        }
        sliderDontProcess = true;
        playerSlider.setValue(end);
    }

    /**
     * Use to set player if player changes, e.g. when SyncPlayer replaces player
     * for player functionality.
     *
     * @param aePlayer the aePlayer to set
     */
    public void setAePlayer(AbstractAEPlayer aePlayer) {
        if (this.aePlayer != null) {
            this.aePlayer.getSupport().removePropertyChangeListener(this);
        }
        this.aePlayer = aePlayer;
        aePlayer.getSupport().addPropertyChangeListener(this);
        switch (aePlayer.getPlaybackMode()) {
            case FixedPacketSize:
                fixedPacketSizeButton.setSelected(true);
                break;
            case FixedTimeSlice:
                fixedTimeSliceButton.setSelected(true);
                break;
            case AreaEventCount:
                areaEventCountButton.setSelected(true);
                break;
            case RealTime:
                realtimeButton.setSelected(true);
        }
        timesliceSpinner.setValue(aePlayer.getTimesliceUs());
        if (aePlayer.isAreaEventCountEnabled() && aePlayer.getAreaEventCountExposer() != null) {
            packetSizeSpinner.setValue(aePlayer.getAreaEventCountExposer().getEventCount());
        } else {
            packetSizeSpinner.setValue(aePlayer.getPacketSizeEvents());
        }
        if (numAreasSpinner != null) {
            numAreasSpinner.setValue(Math.max(1, aePlayer.getNumAreas()));
        }
        refreshMinimumExposureField();
        refreshMaximumExposureField();
        updateCountModeControlEnablement();

        pauseButton.setAction(aePlayer.pausePlayAction);
        // Space is the Playback menu accelerator. The button would also
        // register SPACE on WHEN_IN_FOCUSED_WINDOW and double-toggle.
        pauseButton.getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
                .put(KeyStroke.getKeyStroke("SPACE"), "none");
        playForwardsButton.setAction(aePlayer.playAction);
        reverseButton.setAction(aePlayer.reverseAction);
        playBackwardsButton.setAction(aePlayer.playBackwardsAction);
        playFasterButton.setAction(aePlayer.fasterAction);
        playSlowerButton.setAction(aePlayer.slowerAction);
        stepBackwardsButon.setAction(aePlayer.stepBackwardAction);
        stepForwardsButton.setAction(aePlayer.stepForwardAction);
        rewindButton.setAction(aePlayer.rewindAction);
        clearMarksB.setAction(aePlayer.clearMarksAction);
        setInB.setAction(aePlayer.markInAction);
        setOutB.setAction(aePlayer.markOutAction);
        toggleMarkerB.setAction(aePlayer.toggleMarkerAction);

        fillMarkerPopupMenu();

        showMoreControlsButton.setAction(moreLessAction);

    }

    /**
     * Remove IN/OUT/other mark labels from the playback slider. Call when
     * opening a different file or stopping playback so leftover markers from
     * the previous recording are not shown.
     */
    public void clearSliderMarks() {
        marksTable.clear();
        markInPosition = null;
        markOutPosition = null;
        markPosition = null;
        playerSlider.setLabelTable(marksTable);
        playerSlider.setPaintLabels(false);
        playerSlider.setPlaybackMarks(null, null, null);
        playerSlider.repaint();
    }

    public void setMarks(Marks marks) {
        setMarks(marks, playbackStream());
    }

    private void setMarks(Marks marks, AEFileInputStreamInterface stream) {
        if (marks == null) {
            clearSliderMarks();
            return;
        }
        if (stream == null) {
            stream = playbackStream();
        }
        if (stream == null || stream.size() <= 0) {
            log.fine("setMarks deferred/skipped: AEInputStream not ready");
            return;
        }
        marksTable.clear();
        markInPosition = null;
        markOutPosition = null;
        boolean inSet = stream.isMarkInSet();
        boolean outSet = stream.isMarkOutSet();
        if (inSet) {
            markInPosition = convertToSlider(stream, marks.markIn);
            putMark(markInPosition, markInLabel);
        }
        if (outSet) {
            markOutPosition = convertToSlider(stream, marks.markOut);
            putMark(markOutPosition, markOutLabel);
        }
        if (marks.otherMarks != null) {
            for (long pos : marks.otherMarks) {
                putMark(convertToSlider(stream, pos), markerLabel);
            }
        }
        refreshSliderMarkPaint();
    }

    private void applyMarkToggled(PropertyChangeEvent evt, AEFileInputStreamInterface src) {
        Object oldLocation = evt != null ? evt.getOldValue() : null;
        Object newLocation = evt != null ? evt.getNewValue() : null;
        boolean added = newLocation != null;
        Object loc = added ? newLocation : oldLocation;
        Integer sliderPos = loc instanceof Number n ? convertToSlider(src, n.longValue()) : null;
        if (sliderPos == null) {
            log.fine("toggle marker: no slider position (stream or mapping unavailable)");
        } else if (added) {
            putMark(sliderPos, markerLabel);
        } else {
            marksTable.remove(sliderPos);
        }
        refreshSliderMarkPaint();
    }

    private void putMark(Integer sliderPos, JLabel label) {
        if (sliderPos == null || label == null) {
            return;
        }
        marksTable.put(sliderPos, label);
    }

    private AEFileInputStreamInterface streamFrom(PropertyChangeEvent evt) {
        if (evt != null && evt.getSource() instanceof AEFileInputStreamInterface s) {
            return s;
        }
        return playbackStream();
    }

    /** Viewer's file player stream — not {@link net.sf.jaer.SyncPlayer#getAEInputStream()} (always null). */
    private AEFileInputStreamInterface playbackStream() {
        if (aeViewer != null && aeViewer.aePlayer != null) {
            AEFileInputStreamInterface s = aeViewer.aePlayer.getAEInputStream();
            if (s != null) {
                return s;
            }
        }
        return aePlayer != null ? aePlayer.getAEInputStream() : null;
    }

    private Integer sliderPosFromEvent(PropertyChangeEvent evt, AEFileInputStreamInterface stream) {
        Object nv = evt != null ? evt.getNewValue() : null;
        if (nv instanceof Number n) {
            return convertToSlider(stream, n.longValue());
        }
        return null;
    }

    private void reapplyMarksFromStream(AEFileInputStreamInterface stream) {
        if (stream == null) {
            stream = playbackStream();
        }
        if (stream == null) {
            refreshSliderMarkPaint();
            return;
        }
        Marks m = new Marks();
        m.markIn = stream.getMarkInPosition();
        m.markOut = stream.getMarkOutPosition();
        if (stream instanceof AEFileInputStream a2) {
            m = a2.getMarks();
        } else if (stream instanceof Aedat4FileInputStream a4) {
            m = a4.getPlaybackMarks();
        }
        setMarks(m, stream);
    }

    private void refreshSliderMarkPaint() {
        List<Integer> others = new ArrayList<>();
        for (var e : marksTable.entrySet()) {
            if (e.getValue() == markerLabel && e.getKey() != null) {
                others.add(e.getKey());
            }
        }
        playerSlider.setPlaybackMarks(markInPosition, markOutPosition, others);
        playerSlider.setLabelTable(marksTable);
        playerSlider.setPaintLabels(false);
        playerSlider.repaint();
    }

    /**
     * Toggle the jump marker under the slider right-click. A marker within
     * {@link #JUMP_MARKER_HIT_PX} is removed, including every other marker that
     * paints as the same tick. Otherwise one is added at the click.
     *
     * @return true when a marker was added
     */
    public boolean toggleJumpMarkerAtPopup() {
        AEFileInputStreamInterface stream = playbackStream();
        if (stream == null || playerSlider == null || popupClickX < 0) {
            return aePlayer.toggleMarker();
        }
        List<Long> positions = new ArrayList<>();
        int[] markerX = markerPixels(stream, positions, popupClickX);
        int[] hit = jumpMarkerTickAt(popupClickX, markerX, JUMP_MARKER_HIT_PX, JUMP_MARKER_SAME_TICK_PX);
        if (hit.length > 0) {
            for (int i : hit) {
                stream.removeMarkerAt(positions.get(i));
            }
            return false;
        }
        int max = Math.max(1, playerSlider.getMaximum());
        float groupFrac = playerSlider.valueAtX(popupClickX) / (float) max;
        float streamFrac = groupFrac;
        SyncPlayer sync = syncedPlayer();
        if (sync != null) {
            float start = sync.streamStartFraction(stream);
            float end = sync.streamEndFraction(stream);
            float span = end - start;
            if (span > 0f) {
                streamFrac = (groupFrac - start) / span;
            }
        }
        long index;
        if (stream instanceof Aedat4FileInputStream a4) {
            index = a4.eventIndexForSliderFraction(streamFrac);
        } else {
            long n = stream.size();
            index = (long) (Math.max(0f, Math.min(1f, streamFrac)) * n);
        }
        return stream.toggleMarkerAt(index);
    }

    /**
     * Screen x of each jump marker. A marker in the same slider bin as
     * {@code clickX} is reported at {@code clickX} so a long recording's
     * quantized tick still counts as the mark under the pointer.
     */
    private int[] markerPixels(AEFileInputStreamInterface stream, List<Long> positions, int clickX) {
        int clickValue = playerSlider.valueAtX(clickX);
        List<Integer> xs = new ArrayList<>();
        for (Long pos : jumpMarkerPositions(stream)) {
            Integer sv = convertToSlider(stream, pos);
            if (sv == null || pos == null) {
                continue;
            }
            int x = playerSlider.xAtValue(sv);
            if (sv.intValue() == clickValue) {
                x = clickX;
            }
            positions.add(pos);
            xs.add(x);
        }
        int[] markerX = new int[xs.size()];
        for (int i = 0; i < xs.size(); i++) {
            markerX[i] = xs.get(i);
        }
        return markerX;
    }

    /**
     * Indices into {@code markerX} of the tick under {@code clickX}.
     * Empty when the nearest marker is farther than {@code hitPx}.
     * Markers within {@code sameTickPx} of that nearest line are the same tick.
     */
    static int[] jumpMarkerTickAt(int clickX, int[] markerX, int hitPx, int sameTickPx) {
        if (markerX == null || markerX.length == 0) {
            return new int[0];
        }
        int bestI = -1;
        int best = Integer.MAX_VALUE;
        for (int i = 0; i < markerX.length; i++) {
            int d = Math.abs(markerX[i] - clickX);
            if (d < best) {
                best = d;
                bestI = i;
            }
        }
        if (bestI < 0 || best > hitPx) {
            return new int[0];
        }
        int anchor = markerX[bestI];
        int n = 0;
        for (int x : markerX) {
            if (Math.abs(x - anchor) <= sameTickPx) {
                n++;
            }
        }
        int[] hit = new int[n];
        int k = 0;
        for (int i = 0; i < markerX.length; i++) {
            if (Math.abs(markerX[i] - anchor) <= sameTickPx) {
                hit[k++] = i;
            }
        }
        return hit;
    }

    private List<Long> jumpMarkerPositions(AEFileInputStreamInterface stream) {
        if (stream instanceof Aedat4FileInputStream a4) {
            Marks marks = a4.getPlaybackMarks();
            return marks.otherMarks == null ? List.of() : new ArrayList<>(marks.otherMarks);
        }
        if (stream instanceof AEFileInputStream a2) {
            Marks marks = a2.getMarks();
            return marks.otherMarks == null ? List.of() : new ArrayList<>(marks.otherMarks);
        }
        return List.of();
    }

    private Integer convertToSlider(long pos) {
        return convertToSlider(playbackStream(), pos);
    }

    private Integer convertToSlider(AEFileInputStreamInterface stream, long pos) {
        if (stream == null) {
            stream = playbackStream();
        }
        if (stream == null || playerSlider == null) {
            return null;
        }
        int local = stream.eventPositionToSliderValue(pos, playerSlider.getMaximum());
        SyncPlayer sync = syncedPlayer();
        if (sync == null || playerSlider.getMaximum() <= 0) {
            return local;
        }
        float streamFrac = local / (float) playerSlider.getMaximum();
        float start = sync.streamStartFraction(stream);
        float end = sync.streamEndFraction(stream);
        float groupFrac = start + streamFrac * (end - start);
        if (groupFrac < 0f) {
            groupFrac = 0f;
        } else if (groupFrac > 1f) {
            groupFrac = 1f;
        }
        return Math.round(groupFrac * playerSlider.getMaximum());
    }

    /**
     * The action that shows more or less controls.
     */
    public class MoreLessAction extends AbstractAction {

        public MoreLessAction() {
            putValue(Action.NAME, "More");
            putValue(Action.SHORT_DESCRIPTION, "Shows more or less controls for playback");
        }

        public void actionPerformed(ActionEvent e) {
            moreControlsPanel.setVisible(!moreControlsPanel.isVisible());
            if (moreControlsPanel.isVisible()) {
                putValue(Action.NAME, "Less");
            } else {
                putValue(Action.NAME, "More");
            }
        }
    }

    /**
     * This method is called from within the constructor to initialize the form.
     * WARNING: Do NOT modify this code. The content of this method is always
     * regenerated by the Form Editor.
     */
    @SuppressWarnings("unchecked")
    // <editor-fold defaultstate="collapsed" desc="Generated Code">//GEN-BEGIN:initComponents
    private void initComponents() {

        buttonGroup1 = new javax.swing.ButtonGroup();
        controlsPanel = new javax.swing.JPanel();
        sliderPanel = new javax.swing.JPanel();
        playerSlider = new PlaybackPositionSlider();
        showMoreControlsButton = new javax.swing.JButton();
        moreControlsPanel = new javax.swing.JPanel();
        playerControlPanel = new javax.swing.JPanel();
        pauseButton = new javax.swing.JButton();
        playForwardsButton = new javax.swing.JButton();
        reverseButton = new javax.swing.JButton();
        playBackwardsButton = new javax.swing.JButton();
        playFasterButton = new javax.swing.JButton();
        playSlowerButton = new javax.swing.JButton();
        stepForwardsButton = new javax.swing.JButton();
        stepBackwardsButon = new javax.swing.JButton();
        rewindButton = new javax.swing.JButton();
        clearMarksB = new javax.swing.JButton();
        setInB = new javax.swing.JButton();
        setOutB = new javax.swing.JButton();
        toggleMarkerB = new javax.swing.JButton();
        repeatPlaybackButton = new javax.swing.JToggleButton();
        jPanel3 = new javax.swing.JPanel();
        playerStatusPanel = new javax.swing.JPanel();
        timeField = new javax.swing.JTextField();
        timeFieldLabel = new javax.swing.JLabel();
        eventField = new javax.swing.JTextField();
        eventFieldLabel = new javax.swing.JLabel();
        jPanel2 = new javax.swing.JPanel();
        playbackModePanel = new javax.swing.JPanel();
        fixedTimeSliceButton = new javax.swing.JRadioButton();
        fixedPacketSizeButton = new javax.swing.JRadioButton();
        areaEventCountButton = new javax.swing.JRadioButton();
        realtimeButton = new javax.swing.JRadioButton();
        timesliceSpinner = new javax.swing.JSpinner();
        msLabel = new javax.swing.JLabel();
        packetSizeSpinner = new javax.swing.JSpinner();
        eventsLabel = new javax.swing.JLabel();
        numAreasSpinner = new javax.swing.JSpinner();
        areasLabel = new javax.swing.JLabel();
        minExposureField = new javax.swing.JTextField();
        minExposureLabel = new javax.swing.JLabel();
        maxExposureField = new javax.swing.JTextField();
        maxExposureLabel = new javax.swing.JLabel();
        syncPanel = new javax.swing.JPanel();
        syncPlaybackCheckBox = new javax.swing.JCheckBox();

        setLayout(new java.awt.BorderLayout());

        controlsPanel.setLayout(new javax.swing.BoxLayout(controlsPanel, javax.swing.BoxLayout.Y_AXIS));

        sliderPanel.setAlignmentX(0.0F);
        sliderPanel.setPreferredSize(new java.awt.Dimension(100, 40));
        sliderPanel.setLayout(new javax.swing.BoxLayout(sliderPanel, javax.swing.BoxLayout.LINE_AXIS));

        playerSlider.setMaximum(1000);
        playerSlider.setToolTipText("Shows and controls playback position (in events, not time)");
        playerSlider.setValue(0);
        playerSlider.setMaximumSize(new java.awt.Dimension(800, 25));
        playerSlider.setPreferredSize(new java.awt.Dimension(600, 25));
        playerSlider.addChangeListener(new javax.swing.event.ChangeListener() {
            public void stateChanged(javax.swing.event.ChangeEvent evt) {
                playerSliderStateChanged(evt);
            }
        });
        playerSlider.addMouseWheelListener(new java.awt.event.MouseWheelListener() {
            public void mouseWheelMoved(java.awt.event.MouseWheelEvent evt) {
                playerSliderMouseWheelMoved(evt);
            }
        });
        playerSlider.addMouseListener(new java.awt.event.MouseAdapter() {
            public void mousePressed(java.awt.event.MouseEvent evt) {
                playerSliderMousePressed(evt);
            }
            public void mouseReleased(java.awt.event.MouseEvent evt) {
                playerSliderMouseReleased(evt);
            }
        });
        sliderPanel.add(playerSlider);

        showMoreControlsButton.setAction(moreLessAction);
        showMoreControlsButton.setToolTipText("");
        sliderPanel.add(showMoreControlsButton);

        controlsPanel.add(sliderPanel);

        moreControlsPanel.setAlignmentX(0.0F);
        moreControlsPanel.setLayout(new javax.swing.BoxLayout(moreControlsPanel, javax.swing.BoxLayout.Y_AXIS));

        playerControlPanel.setToolTipText("playback controls");
        playerControlPanel.setAlignmentX(0.0F);
        playerControlPanel.setPreferredSize(new java.awt.Dimension(600, 40));
        playerControlPanel.setLayout(new javax.swing.BoxLayout(playerControlPanel, javax.swing.BoxLayout.LINE_AXIS));

        pauseButton.setAction(aePlayer.pausePlayAction);
        pauseButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/Pause16.gif"))); // NOI18N
        pauseButton.setToolTipText("");
        pauseButton.setHideActionText(true);
        pauseButton.setIconTextGap(2);
        pauseButton.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(pauseButton);

        playForwardsButton.setAction(aePlayer.playAction);
        playForwardsButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/Play16.gif"))); // NOI18N
        playForwardsButton.setToolTipText("Play forwards");
        playForwardsButton.setHideActionText(true);
        playForwardsButton.setIconTextGap(2);
        playForwardsButton.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(playForwardsButton);

        reverseButton.setAction(aePlayer.reverseAction);
        reverseButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/Reverse16.gif"))); // NOI18N
        reverseButton.setToolTipText("");
        reverseButton.setHideActionText(true);
        reverseButton.setIconTextGap(2);
        reverseButton.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(reverseButton);

        playBackwardsButton.setAction(aePlayer.playBackwardsAction);
        playBackwardsButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/PlayBackwards16.gif"))); // NOI18N
        playBackwardsButton.setToolTipText("Play backwards");
        playBackwardsButton.setHideActionText(true);
        playBackwardsButton.setIconTextGap(2);
        playBackwardsButton.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(playBackwardsButton);

        playFasterButton.setAction(aePlayer.fasterAction);
        playFasterButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/Faster16.gif"))); // NOI18N
        playFasterButton.setToolTipText("Faster");
        playFasterButton.setHideActionText(true);
        playFasterButton.setIconTextGap(2);
        playFasterButton.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(playFasterButton);

        playSlowerButton.setAction(aePlayer.slowerAction);
        playSlowerButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/Slower16.gif"))); // NOI18N
        playSlowerButton.setToolTipText("Slower");
        playSlowerButton.setHideActionText(true);
        playSlowerButton.setIconTextGap(2);
        playSlowerButton.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(playSlowerButton);

        stepForwardsButton.setAction(aePlayer.stepForwardAction);
        stepForwardsButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/StepForward16.gif"))); // NOI18N
        stepForwardsButton.setToolTipText("Step fowrads");
        stepForwardsButton.setHideActionText(true);
        stepForwardsButton.setIconTextGap(2);
        stepForwardsButton.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(stepForwardsButton);

        stepBackwardsButon.setAction(aePlayer.stepBackwardAction);
        stepBackwardsButon.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/StepBack16.gif"))); // NOI18N
        stepBackwardsButon.setToolTipText("Step backwards");
        stepBackwardsButon.setHideActionText(true);
        stepBackwardsButon.setIconTextGap(2);
        stepBackwardsButon.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(stepBackwardsButon);

        rewindButton.setAction(aePlayer.rewindAction);
        rewindButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/Rewind16.gif"))); // NOI18N
        rewindButton.setToolTipText("Rewind");
        rewindButton.setHideActionText(true);
        rewindButton.setIconTextGap(2);
        rewindButton.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(rewindButton);

        clearMarksB.setAction(aePlayer.clearMarksAction);
        clearMarksB.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/ClearMarks16.gif"))); // NOI18N
        clearMarksB.setHideActionText(true);
        clearMarksB.setIconTextGap(2);
        clearMarksB.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(clearMarksB);

        setInB.setAction(aePlayer.markInAction);
        setInB.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/MarkIn16.gif"))); // NOI18N
        setInB.setHideActionText(true);
        setInB.setIconTextGap(2);
        setInB.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(setInB);

        setOutB.setAction(aePlayer.markOutAction);
        setOutB.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/MarkOut16.gif"))); // NOI18N
        setOutB.setHideActionText(true);
        setOutB.setIconTextGap(2);
        setOutB.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(setOutB);

        toggleMarkerB.setAction(aePlayer.markOutAction);
        toggleMarkerB.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/ToggleMarker16.gif"))); // NOI18N
        toggleMarkerB.setHideActionText(true);
        toggleMarkerB.setIconTextGap(2);
        toggleMarkerB.setMargin(new java.awt.Insets(2, 5, 2, 5));
        playerControlPanel.add(toggleMarkerB);

        repeatPlaybackButton.setIcon(new javax.swing.ImageIcon(getClass().getResource("/net/sf/jaer/graphics/icons/Repeat.gif"))); // NOI18N
        repeatPlaybackButton.setSelected(true);
        repeatPlaybackButton.setToolTipText("");
        repeatPlaybackButton.setIconTextGap(2);
        repeatPlaybackButton.setMargin(new java.awt.Insets(2, 5, 2, 5));
        repeatPlaybackButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                repeatPlaybackButtonActionPerformed(evt);
            }
        });
        playerControlPanel.add(repeatPlaybackButton);

        javax.swing.GroupLayout jPanel3Layout = new javax.swing.GroupLayout(jPanel3);
        jPanel3.setLayout(jPanel3Layout);
        jPanel3Layout.setHorizontalGroup(
            jPanel3Layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGap(0, 0, Short.MAX_VALUE)
        );
        jPanel3Layout.setVerticalGroup(
            jPanel3Layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGap(0, 28, Short.MAX_VALUE)
        );

        playerControlPanel.add(jPanel3);

        moreControlsPanel.add(playerControlPanel);

        playerStatusPanel.setAlignmentX(0.0F);
        playerStatusPanel.setLayout(new javax.swing.BoxLayout(playerStatusPanel, javax.swing.BoxLayout.X_AXIS));

        timeField.setColumns(15);
        timeField.setHorizontalAlignment(javax.swing.JTextField.TRAILING);
        timeField.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                timeFieldActionPerformed(evt);
            }
        });
        playerStatusPanel.add(timeField);

        timeFieldLabel.setLabelFor(timeField);
        timeFieldLabel.setText("Time(us)");
        playerStatusPanel.add(timeFieldLabel);

        eventField.setColumns(15);
        eventField.setHorizontalAlignment(javax.swing.JTextField.RIGHT);
        eventField.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                eventFieldActionPerformed(evt);
            }
        });
        playerStatusPanel.add(eventField);

        eventFieldLabel.setLabelFor(eventField);
        eventFieldLabel.setText("event");
        playerStatusPanel.add(eventFieldLabel);

        javax.swing.GroupLayout jPanel2Layout = new javax.swing.GroupLayout(jPanel2);
        jPanel2.setLayout(jPanel2Layout);
        jPanel2Layout.setHorizontalGroup(
            jPanel2Layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGap(0, 70, Short.MAX_VALUE)
        );
        jPanel2Layout.setVerticalGroup(
            jPanel2Layout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGap(0, 20, Short.MAX_VALUE)
        );

        playerStatusPanel.add(jPanel2);

        moreControlsPanel.add(playerStatusPanel);

        playbackModePanel.setAlignmentX(0.0F);
        playbackModePanel.setPreferredSize(new java.awt.Dimension(700, 95));

        buttonGroup1.add(fixedTimeSliceButton);
        fixedTimeSliceButton.setText("Fixed time slice");
        fixedTimeSliceButton.setToolTipText("Accumulate events for a fixed duration in time");
        fixedTimeSliceButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                fixedTimeSliceButtonActionPerformed(evt);
            }
        });

        buttonGroup1.add(fixedPacketSizeButton);
        fixedPacketSizeButton.setText("Fixed number of events");
        fixedPacketSizeButton.setToolTipText("Accumulate frames that have a fixed number of events");
        fixedPacketSizeButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                fixedPacketSizeButtonActionPerformed(evt);
            }
        });

        buttonGroup1.add(areaEventCountButton);
        areaEventCountButton.setText("Area event count");
        areaEventCountButton.setToolTipText("Accumulate until any spatial area reaches N events (f/s changes N). # areas is the grid size.");
        areaEventCountButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                areaEventCountButtonActionPerformed(evt);
            }
        });

        buttonGroup1.add(realtimeButton);
        realtimeButton.setText("Real time playback");
        realtimeButton.setToolTipText("Continually modifies the time slice or event number so that the playback is close to real time, given current rendering rate");
        realtimeButton.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                realtimeButtonActionPerformed(evt);
            }
        });

        timesliceSpinner.setModel(new OctaveSpinnerNumberModel(20000, 1, 3000000, 100));
        timesliceSpinner.setToolTipText("The time slice duration in us");
        timesliceSpinner.addChangeListener(new javax.swing.event.ChangeListener() {
            public void stateChanged(javax.swing.event.ChangeEvent evt) {
                timesliceSpinnerStateChanged(evt);
            }
        });

        msLabel.setText("us");

        packetSizeSpinner.setModel(new OctaveSpinnerNumberModel(256, 1, 1000000, 128));
        packetSizeSpinner.setToolTipText("ConstantCount events per slice. Default is nearest power of two of (pixels/64): 256 for DVS128, 16k for EVK4.");
        packetSizeSpinner.addChangeListener(new javax.swing.event.ChangeListener() {
            public void stateChanged(javax.swing.event.ChangeEvent evt) {
                packetSizeSpinnerStateChanged(evt);
            }
        });

        eventsLabel.setText("events");

        numAreasSpinner.setModel(new SpinnerNumberModel(AreaEventCountExposer.NUM_AREAS_DEFAULT, 1, 1024, 1));
        numAreasSpinner.setToolTipText("AreaEventCount: target number of spatial cells covering the chip.");
        numAreasSpinner.addChangeListener(new javax.swing.event.ChangeListener() {
            public void stateChanged(javax.swing.event.ChangeEvent evt) {
                if (aePlayer != null) {
                    aePlayer.setNumAreas(((Number) numAreasSpinner.getValue()).intValue());
                }
            }
        });
        areasLabel.setText("areas");

        minExposureField.setColumns(6);
        minExposureField.setToolTipText("Count methods: do not end a slice until this much event time has passed (0 = no minimum). Default 1 ms.");
        minExposureField.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                commitMinimumExposureField();
            }
        });
        minExposureField.addFocusListener(new java.awt.event.FocusAdapter() {
            public void focusLost(java.awt.event.FocusEvent evt) {
                commitMinimumExposureField();
            }
        });
        minExposureLabel.setText("s min");

        maxExposureField.setColumns(6);
        maxExposureField.setToolTipText("Count methods: end the slice after this much event time even if the count is not reached (0 = no maximum).");
        maxExposureField.addActionListener(new java.awt.event.ActionListener() {
            public void actionPerformed(java.awt.event.ActionEvent evt) {
                commitMaximumExposureField();
            }
        });
        maxExposureField.addFocusListener(new java.awt.event.FocusAdapter() {
            public void focusLost(java.awt.event.FocusEvent evt) {
                commitMaximumExposureField();
            }
        });
        maxExposureLabel.setText("s max");

        installSpinnerMouseWheel(timesliceSpinner);
        installSpinnerMouseWheel(packetSizeSpinner);
        installSpinnerMouseWheel(numAreasSpinner);
        installExposureFieldMouseWheel(minExposureField, true);
        installExposureFieldMouseWheel(maxExposureField, false);
        rightAlignNumericFields();

        javax.swing.GroupLayout playbackModePanelLayout = new javax.swing.GroupLayout(playbackModePanel);
        playbackModePanel.setLayout(playbackModePanelLayout);
        playbackModePanelLayout.setHorizontalGroup(
            playbackModePanelLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGroup(playbackModePanelLayout.createSequentialGroup()
                .addContainerGap()
                .addGroup(playbackModePanelLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
                    .addGroup(playbackModePanelLayout.createSequentialGroup()
                        .addComponent(fixedTimeSliceButton)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(fixedPacketSizeButton)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(areaEventCountButton)
                        .addGap(2, 2, 2)
                        .addComponent(realtimeButton))
                    .addGroup(playbackModePanelLayout.createSequentialGroup()
                        .addComponent(timesliceSpinner, javax.swing.GroupLayout.PREFERRED_SIZE, 114, javax.swing.GroupLayout.PREFERRED_SIZE)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(msLabel)
                        .addGap(18, 18, 18)
                        .addComponent(packetSizeSpinner, javax.swing.GroupLayout.PREFERRED_SIZE, 95, javax.swing.GroupLayout.PREFERRED_SIZE)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(eventsLabel)
                        .addGap(18, 18, 18)
                        .addComponent(numAreasSpinner, javax.swing.GroupLayout.PREFERRED_SIZE, 70, javax.swing.GroupLayout.PREFERRED_SIZE)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(areasLabel))
                    .addGroup(playbackModePanelLayout.createSequentialGroup()
                        .addGap(138, 138, 138)
                        .addComponent(minExposureField, javax.swing.GroupLayout.PREFERRED_SIZE, 95, javax.swing.GroupLayout.PREFERRED_SIZE)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(minExposureLabel)
                        .addGap(18, 18, 18)
                        .addComponent(maxExposureField, javax.swing.GroupLayout.PREFERRED_SIZE, 95, javax.swing.GroupLayout.PREFERRED_SIZE)
                        .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                        .addComponent(maxExposureLabel)))
                .addContainerGap(20, Short.MAX_VALUE))
        );
        playbackModePanelLayout.setVerticalGroup(
            playbackModePanelLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.LEADING)
            .addGroup(playbackModePanelLayout.createSequentialGroup()
                .addContainerGap()
                .addGroup(playbackModePanelLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.BASELINE)
                    .addComponent(fixedTimeSliceButton)
                    .addComponent(fixedPacketSizeButton)
                    .addComponent(areaEventCountButton)
                    .addComponent(realtimeButton))
                .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                .addGroup(playbackModePanelLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.BASELINE)
                    .addComponent(timesliceSpinner, javax.swing.GroupLayout.PREFERRED_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.PREFERRED_SIZE)
                    .addComponent(msLabel)
                    .addComponent(packetSizeSpinner, javax.swing.GroupLayout.PREFERRED_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.PREFERRED_SIZE)
                    .addComponent(eventsLabel)
                    .addComponent(numAreasSpinner, javax.swing.GroupLayout.PREFERRED_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.PREFERRED_SIZE)
                    .addComponent(areasLabel))
                .addPreferredGap(javax.swing.LayoutStyle.ComponentPlacement.RELATED)
                .addGroup(playbackModePanelLayout.createParallelGroup(javax.swing.GroupLayout.Alignment.BASELINE)
                    .addComponent(minExposureField, javax.swing.GroupLayout.PREFERRED_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.PREFERRED_SIZE)
                    .addComponent(minExposureLabel)
                    .addComponent(maxExposureField, javax.swing.GroupLayout.PREFERRED_SIZE, javax.swing.GroupLayout.DEFAULT_SIZE, javax.swing.GroupLayout.PREFERRED_SIZE)
                    .addComponent(maxExposureLabel))
                .addContainerGap(javax.swing.GroupLayout.DEFAULT_SIZE, Short.MAX_VALUE))
        );

        moreControlsPanel.add(playbackModePanel);

        syncPanel.setAlignmentX(0.0F);
        syncPanel.setLayout(new java.awt.BorderLayout());

        syncPlaybackCheckBox.setToolTipText("");
        syncPanel.add(syncPlaybackCheckBox, java.awt.BorderLayout.WEST);

        moreControlsPanel.add(syncPanel);

        controlsPanel.add(moreControlsPanel);

        add(controlsPanel, java.awt.BorderLayout.CENTER);
    }// </editor-fold>//GEN-END:initComponents

    private void fixedTimeSliceButtonActionPerformed (java.awt.event.ActionEvent evt) {//GEN-FIRST:event_fixedTimeSliceButtonActionPerformed
        aePlayer.setPlaybackMode(PlaybackMode.FixedTimeSlice);
        timesliceSpinner.setValue(aePlayer.getTimesliceUs());
        updateCountModeControlEnablement();
}//GEN-LAST:event_fixedTimeSliceButtonActionPerformed

    private void fixedPacketSizeButtonActionPerformed (java.awt.event.ActionEvent evt) {//GEN-FIRST:event_fixedPacketSizeButtonActionPerformed
        if (aeViewer != null && aeViewer.synchronizedPlaybackRequiresCountDuration()) {
            JOptionPane.showMessageDialog(this,
                    "Synchronized playback uses CountDuration so all viewers show the same time slices.");
            aePlayer.setPlaybackMode(PlaybackMode.FixedTimeSlice);
            updateCountModeControlEnablement();
            return;
        }
        aePlayer.setPlaybackMode(PlaybackMode.FixedPacketSize);
        updateCountModeControlEnablement();
}//GEN-LAST:event_fixedPacketSizeButtonActionPerformed

    private void areaEventCountButtonActionPerformed(java.awt.event.ActionEvent evt) {
        if (aeViewer != null && aeViewer.synchronizedPlaybackRequiresCountDuration()) {
            JOptionPane.showMessageDialog(this,
                    "Synchronized playback uses CountDuration so all viewers show the same time slices.");
            aePlayer.setPlaybackMode(PlaybackMode.FixedTimeSlice);
            updateCountModeControlEnablement();
            return;
        }
        aePlayer.setPlaybackMode(PlaybackMode.AreaEventCount);
        if (aePlayer.getAreaEventCountExposer() != null) {
            packetSizeSpinner.setValue(aePlayer.getAreaEventCountExposer().getEventCount());
        }
        updateCountModeControlEnablement();
    }

    private void realtimeButtonActionPerformed (java.awt.event.ActionEvent evt) {//GEN-FIRST:event_realtimeButtonActionPerformed
        aePlayer.setPlaybackMode(PlaybackMode.RealTime);
        updateCountModeControlEnablement();
}//GEN-LAST:event_realtimeButtonActionPerformed

    private void timesliceSpinnerStateChanged (javax.swing.event.ChangeEvent evt) {//GEN-FIRST:event_timesliceSpinnerStateChanged
        try {
            aePlayer.setTimesliceUs((Integer) (timesliceSpinner.getValue()));
        } catch (Exception e) {
            log.warning(e.toString());
        }
}//GEN-LAST:event_timesliceSpinnerStateChanged

    private void packetSizeSpinnerStateChanged (javax.swing.event.ChangeEvent evt) {//GEN-FIRST:event_packetSizeSpinnerStateChanged
        try {
            if (aePlayer.isAreaEventCountEnabled() && aePlayer.getAreaEventCountExposer() != null) {
                aePlayer.getAreaEventCountExposer().setEventCount((Integer) packetSizeSpinner.getValue());
                return;
            }
            aePlayer.setPacketSizeEvents((Integer) (packetSizeSpinner.getValue()));
        } catch (Exception e) {
            log.warning(e.toString());
        }
}//GEN-LAST:event_packetSizeSpinnerStateChanged
    /** Pause state at mouse-down, before seek/single-step. */
    private boolean playerSliderWasPaused = false;
    /** True between left-button press and matching resume on release. */
    private boolean playerSliderGestureActive = false;

    /**
     * Remember play/pause before TrackListener or stateChanged pause for a preview frame.
     */
    private void beginSliderSeekGesture() {
        if (playerSliderGestureActive) {
            return;
        }
        playerSliderGestureActive = true;
        playerSliderWasPaused = aeViewer.isPaused();
    }

    /**
     * Restore the pause state from mouse-down. ViewLoop may already be parked in
     * the pause wait from {@code doSingleStep}; {@code setPaused(false)} notifies
     * that wait. Do not interrupt: interrupt closes the playback FileChannel and
     * breaks the sync barrier.
     */
    private void endSliderSeekGesture() {
        if (!playerSliderGestureActive) {
            return;
        }
        playerSliderGestureActive = false;
        JAERViewer jv = aeViewer.getJaerViewer();
        if (jv != null) {
            for (AEViewer v : jv.getViewers()) {
                v.setDoSingleStepEnabled(false);
            }
        } else {
            aeViewer.setDoSingleStepEnabled(false);
        }
        aeViewer.setPaused(playerSliderWasPaused);
    }

    private void playerSliderMousePressed (java.awt.event.MouseEvent evt) {//GEN-FIRST:event_playerSliderMousePressed
        if (evt.isPopupTrigger()) {
            popupClickX = evt.getX();
        }
        if (evt.getButton() == MouseEvent.BUTTON1) {
            beginSliderSeekGesture();
        }
}//GEN-LAST:event_playerSliderMousePressed

    private void playerSliderMouseReleased (java.awt.event.MouseEvent evt) {//GEN-FIRST:event_playerSliderMouseReleased
        if (evt.isPopupTrigger()) {
            popupClickX = evt.getX();
        }
        endSliderSeekGesture();
}//GEN-LAST:event_playerSliderMouseReleased

    private void playerSliderStateChanged (javax.swing.event.ChangeEvent evt) {//GEN-FIRST:event_playerSliderStateChanged
        if (sliderDontProcess) {
            sliderDontProcess = false; // to avoid player callbacks generating more AWT events
            return;

        }

        float fracPos = (float) playerSlider.getValue() / (playerSlider.getMaximum());
        if (aeViewer.offerLiveTimeshiftSlider(fracPos)) {
            return;
        }

        if (aeViewer.aePlayer.getAEInputStream() == null) {
            return;
        }

        synchronized (aePlayer) {
            JAERViewer jv = aeViewer.getJaerViewer();
            try {
                AEFileInputStreamInterface stream = aeViewer.aePlayer.getAEInputStream();
                SyncPlayer sync = syncedPlayer();
                long timeUs;
                if (sync != null) {
                    // Fraction of the shared axis, not of this camera's own duration.
                    // Set the playhead before seeking so both thumbs read the same fraction.
                    timeUs = sync.timestampForSliderFraction(fracPos);
                    boolean resetFilters = !playerSlider.getValueIsAdjusting();
                    sync.seekAllToTimestamp(timeUs, aeViewer);
                    aeViewer.aePlayer.seekToTimestampUs(timeUs, resetFilters);
                } else {
                    aeViewer.aePlayer.setPlaybackSliderFraction(fracPos);
                    timeUs = stream.getPositionTimestampUs();
                    stream.setCurrentStartTimestamp((int) timeUs);
                }
                String s = String.format("%8.3f s, %10d position",
                        timeUs * 1e-6, stream.position());
                aeViewer.setStatusMessage(s);
            } catch (IllegalArgumentException e) {
                e.printStackTrace();
            }
            // Preview the new packet. doSingleStep always pauses; restore on mouse up.
            // After a click, mouseClicked can fire after we already restored play — do not pause again.
            if (playerSliderGestureActive || aeViewer.isPaused()) {
                if (jv != null && jv.getSyncPlayer() != null) {
                    jv.getSyncPlayer().refreshPausedFrame();
                } else {
                    aeViewer.doSingleStep();
                }
            }
            if (jv != null) {
                for (AEViewer v : jv.getViewers()) {
                    AEPlayer local = v.getLocalAePlayer();
                    if (local != null && local.getAEInputStream() != null) {
                        local.getSupport().firePropertyChange(AEInputStream.EVENT_REPOSITIONED, null, local.getAEInputStream().position());
                    }
                }
            }
        }
}//GEN-LAST:event_playerSliderStateChanged

    private void timeFieldActionPerformed (java.awt.event.ActionEvent evt) {//GEN-FIRST:event_timeFieldActionPerformed
        if (aePlayer == null) {
            return;
        }
        try {
            int t = Integer.parseInt(timeField.getText());
            aePlayer.setTime(t);
        } catch (Exception e) {
            log.warning(e.toString());
            timeField.selectAll();
        }
    }//GEN-LAST:event_timeFieldActionPerformed

    private void eventFieldActionPerformed (java.awt.event.ActionEvent evt) {//GEN-FIRST:event_eventFieldActionPerformed
        if (aePlayer == null) {
            return;
        }
        try {
            long pos = Long.parseLong(eventField.getText());
            aePlayer.getAEInputStream().position(pos);
        } catch (Exception e) {
            log.warning(e.toString());
            eventField.selectAll();
        }
    }//GEN-LAST:event_eventFieldActionPerformed

    private void repeatPlaybackButtonActionPerformed(java.awt.event.ActionEvent evt) {//GEN-FIRST:event_repeatPlaybackButtonActionPerformed
        if (aePlayer == null) {
            return;
        }
        aePlayer.setRepeat(repeatPlaybackButton.isSelected());
    }//GEN-LAST:event_repeatPlaybackButtonActionPerformed

    private void playerSliderMouseWheelMoved(java.awt.event.MouseWheelEvent evt) {//GEN-FIRST:event_playerSliderMouseWheelMoved
//       log.info(String.format("Scrolling %,d clicks",evt.getWheelRotation()));
       playerSlider.setValue(playerSlider.getValue()+evt.getWheelRotation());
    }//GEN-LAST:event_playerSliderMouseWheelMoved

    // Variables declaration - do not modify//GEN-BEGIN:variables
    private javax.swing.ButtonGroup buttonGroup1;
    private javax.swing.JButton clearMarksB;
    private javax.swing.JPanel controlsPanel;
    private javax.swing.JTextField eventField;
    private javax.swing.JLabel eventFieldLabel;
    private javax.swing.JLabel eventsLabel;
    private javax.swing.JSpinner numAreasSpinner;
    private javax.swing.JLabel areasLabel;
    private javax.swing.JTextField minExposureField;
    private javax.swing.JLabel minExposureLabel;
    private javax.swing.JTextField maxExposureField;
    private javax.swing.JLabel maxExposureLabel;
    private javax.swing.JRadioButton areaEventCountButton;
    private javax.swing.JRadioButton fixedPacketSizeButton;
    private javax.swing.JRadioButton fixedTimeSliceButton;
    private javax.swing.JPanel jPanel2;
    private javax.swing.JPanel jPanel3;
    private javax.swing.JPanel moreControlsPanel;
    private javax.swing.JLabel msLabel;
    private javax.swing.JSpinner packetSizeSpinner;
    private javax.swing.JButton pauseButton;
    private javax.swing.JButton playBackwardsButton;
    private javax.swing.JButton playFasterButton;
    private javax.swing.JButton playForwardsButton;
    private javax.swing.JButton playSlowerButton;
    private javax.swing.JPanel playbackModePanel;
    private javax.swing.JPanel playerControlPanel;
    private PlaybackPositionSlider playerSlider;
    private javax.swing.JPanel playerStatusPanel;
    private javax.swing.JRadioButton realtimeButton;
    private javax.swing.JToggleButton repeatPlaybackButton;
    private javax.swing.JButton reverseButton;
    private javax.swing.JButton rewindButton;
    private javax.swing.JButton setInB;
    private javax.swing.JButton setOutB;
    private javax.swing.JButton showMoreControlsButton;
    private javax.swing.JPanel sliderPanel;
    private javax.swing.JButton stepBackwardsButon;
    private javax.swing.JButton stepForwardsButton;
    private javax.swing.JPanel syncPanel;
    private javax.swing.JCheckBox syncPlaybackCheckBox;
    private javax.swing.JTextField timeField;
    private javax.swing.JLabel timeFieldLabel;
    private javax.swing.JSpinner timesliceSpinner;
    private javax.swing.JButton toggleMarkerB;
    // End of variables declaration//GEN-END:variables
}
