package net.sf.jaer.graphics;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.beans.PropertyChangeListener;
import java.util.Locale;
import java.util.prefs.Preferences;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import net.sf.jaer.JaerConstants;
import net.sf.jaer.hardwareinterface.DeviceTimestampDrift;
import net.sf.jaer.util.chart.Axis;
import net.sf.jaer.util.chart.Category;
import net.sf.jaer.util.chart.Series;
import net.sf.jaer.util.chart.XYChart;

/**
 * File → Measure clock drift while the viewer is live.
 * A different window from the recording measurement: device time against computer time,
 * started again at each timestamp zero. Sampling continues after this window is hidden
 * until Stop, 4 h idle, or low heap.
 */
public final class LiveClockDriftDialog extends JFrame {

    private static final float[] SAMPLE_COLOR = {0.35f, 0.85f, 1f};
    private static final float[] FIT_COLOR = {1f, 0.86f, 0.25f};

    private final AEViewer viewer;
    private final LiveClockDrift drift = new LiveClockDrift();
    private final JLabel status = new JLabel(" ");
    private final JTextArea report = new JTextArea(16, 78);
    private final JButton resetButton = new JButton("Zero timestamps");
    private final JButton stopButton = new JButton("Stop");
    private final JButton plotButton = new JButton("Drift plot");
    private final JButton storeButton = new JButton("Store for this device model");
    private String storeNote = "";
    private final Timer timer;
    private final PropertyChangeListener resetListener = evt -> {
        if (AEViewer.EVENT_TIMESTAMPS_RESET.equals(evt.getPropertyName())) {
            drift.onReset(drift.hostNanos());
            SwingUtilities.invokeLater(this::refresh);
        }
    };
    private boolean attached;
    private JFrame plotFrame;
    private XYChart plotChart;
    private Series plotSamples;
    private Series plotFit;
    private Category plotFitCategory;
    private Axis plotTime;
    private Axis plotLag;
    private LiveClockDrift.Snapshot lastSnap;

    public LiveClockDriftDialog(AEViewer viewer) {
        super("Measure live clock drift");
        this.viewer = viewer;
        setName("LiveClockDrift");
        setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        report.setEditable(false);
        report.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        report.setLineWrap(false);
        status.setText("Zero timestamps starts a run. Close hides this window; the run continues until Stop.");

        resetButton.setToolTipText(
                "Same as the 0 key and Interface → Zero timestamps. Device timestamps restart, "
                        + "and this measurement starts over against computer time.");
        resetButton.addActionListener(e -> {
            drift.noteInteraction();
            viewer.zeroTimestampsForClockDrift();
        });
        stopButton.setEnabled(false);
        stopButton.setToolTipText("Keep the last report and stop taking samples. Zero timestamps starts a new run.");
        stopButton.addActionListener(e -> {
            drift.noteInteraction();
            drift.stop("The measurement stopped.");
            refresh();
        });
        JButton copy = new JButton("Copy");
        copy.setToolTipText("Copy the report to the clipboard.");
        copy.addActionListener(e -> {
            drift.noteInteraction();
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(report.getText()), null);
        });
        plotButton.setEnabled(false);
        plotButton.setToolTipText(
                "Device time minus computer time since the last zero. The yellow line is the fitted rate. "
                        + "This plot updates while the run continues.");
        plotButton.addActionListener(e -> {
            drift.noteInteraction();
            showDriftPlot();
        });
        storeButton.setEnabled(false);
        storeButton.setToolTipText(
                "Save the fitted device microseconds per host microsecond for this device model, not for one serial number. "
                        + "The factory value is 1. A factor above 1 means the device clock runs fast; the parser divides device timestamps by this factor. "
                        + "The next packets in this session use the new factor. You do not need to restart jAER or the device. "
                        + "This window still plots the raw device clock. It puts the stored factor back before the fit, so the ppm does not fall to zero. "
                        + "Events already on screen or already recorded keep the old timestamps. "
                        + "The timestamp can step by the drift accumulated so far at the moment you store. "
                        + "The next launch of jAER loads the same value.");
        storeButton.addActionListener(e -> storeMeasuredDrift());
        Preferences clockPrefs = JaerConstants.PREFS_ROOT.node("LiveClockDrift");
        JCheckBox wallClock = new JCheckBox("Wall clock (currentTimeMillis)",
                clockPrefs.getBoolean(LiveClockDrift.PREF_USE_SYSTEM_TIME_MILLIS, false));
        wallClock.setToolTipText(
                "driftMeasurementUseSystemTimeMillis. Off: System.nanoTime, the CPU counter, which NTP does not steer. "
                        + "On: System.currentTimeMillis, the wall clock NTP corrects. On Windows that clock usually steps about every 15 ms. "
                        + "The checkbox does not change event timestamps. It only changes the computer clock this fit is compared with. "
                        + "Changing it stops the current run; Zero timestamps starts the next one. "
                        + "DAVIS timestamps stay the device counter. A stored deviceUsPerHostUs divides that counter and does not read nanoTime.");
        drift.setUseSystemTimeMillis(wallClock.isSelected());
        wallClock.addActionListener(e -> {
            drift.noteInteraction();
            boolean selected = wallClock.isSelected();
            clockPrefs.putBoolean(LiveClockDrift.PREF_USE_SYSTEM_TIME_MILLIS, selected);
            drift.setUseSystemTimeMillis(selected);
            refresh();
        });
        JButton close = new JButton("Close");
        close.setToolTipText("Hide this window. Sampling continues until Stop, 4 h idle, or low memory.");
        close.addActionListener(e -> setVisible(false));

        JPanel north = new JPanel(new BorderLayout(0, 4));
        north.setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));
        status.setBorder(BorderFactory.createEmptyBorder(0, 0, 4, 0));
        north.add(status, BorderLayout.CENTER);
        north.add(wallClock, BorderLayout.SOUTH);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(resetButton);
        buttons.add(stopButton);
        buttons.add(copy);
        buttons.add(plotButton);
        buttons.add(storeButton);
        buttons.add(close);

        JScrollPane scroll = new JScrollPane(report);
        scroll.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        getContentPane().add(north, BorderLayout.NORTH);
        getContentPane().add(scroll, BorderLayout.CENTER);
        getContentPane().add(buttons, BorderLayout.SOUTH);
        timer = new Timer(500, e -> refresh());
        timer.setRepeats(true);
        MouseAdapter touch = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                drift.noteInteraction();
            }
        };
        addMouseListener(touch);
        report.addMouseListener(touch);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowActivated(WindowEvent e) {
                drift.noteInteraction();
            }
        });
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentShown(ComponentEvent e) {
                attach();
                drift.noteInteraction();
            }

            @Override
            public void componentHidden(ComponentEvent e) {
                // Keep sampling. The 4 h idle timer runs while this window and the plot are hidden.
            }
        });
        pack();
        setLocationRelativeTo(viewer);
        refresh();
    }

    /** Show the live measurement for this viewer. */
    public void showLive() {
        attach();
        drift.noteInteraction();
        refresh();
        setVisible(true);
        toFront();
    }

    private void attach() {
        if (attached) {
            if (!timer.isRunning()) {
                timer.start();
            }
            viewer.setLiveClockDrift(drift);
            return;
        }
        attached = true;
        viewer.setLiveClockDrift(drift);
        viewer.getSupport().addPropertyChangeListener(resetListener);
        timer.start();
        refresh();
    }

    private void refresh() {
        boolean watching = isVisible() || (plotFrame != null && plotFrame.isVisible());
        if (watching) {
            drift.noteInteraction();
        }
        drift.maybeStop(System.nanoTime(), LiveClockDrift.remainingHeap());
        boolean live = viewer.getPlayMode() == AEViewer.PlayMode.LIVE;
        resetButton.setEnabled(live);
        LiveClockDrift.Snapshot snap = drift.snapshot();
        lastSnap = snap;
        stopButton.setEnabled(live && snap.samples > 0 && !snap.stopped);
        DeviceTimestampDrift.Model model = viewer.liveTimestampDriftModel();
        storeButton.setEnabled(snap.hasFit && model != null);
        if (snap.samples == 0) {
            storeNote = "";
        }
        String preference = preferenceStatus(model);
        if (!storeNote.isEmpty()) {
            status.setText(storeNote);
        } else if (!live) {
            status.setText("The viewer is not live. Samples pause until the camera is streaming again. " + preference);
        } else if (snap.stopped) {
            status.setText(snap.stopReason + " Zero timestamps starts a new run. " + preference);
        } else if (snap.samples == 0) {
            status.setText("Zero timestamps starts a run. Close hides this window; the run continues until Stop. " + preference);
        } else {
            status.setText("Running. Close hides this window. Stop, 4 h idle, or low memory ends the run. " + preference);
        }
        drift.setCamera(viewer.liveClockDriftCaption());
        drift.setTimeBase(viewer.liveClockDriftTimeBase());
        String text = snap.report + eventResidualLine(model, snap);
        if (!text.equals(report.getText())) {
            int caret = report.getCaretPosition();
            boolean atTop = caret <= 1;
            report.setText(text);
            if (atTop) {
                report.setCaretPosition(0);
            }
        }
        plotButton.setEnabled(snap.timeSec.length >= 2);
        if (plotFrame != null && plotFrame.isVisible() && snap.timeSec.length >= 2) {
            updateDriftPlot(snap);
        }
    }

    private void storeMeasuredDrift() {
        drift.noteInteraction();
        DeviceTimestampDrift.Model model = viewer.liveTimestampDriftModel();
        LiveClockDrift.Snapshot snap = lastSnap != null ? lastSnap : drift.snapshot();
        if (model == null || !snap.hasFit || !Double.isFinite(snap.deviceUsPerHostUs)) {
            storeNote = "Nothing stored. Need a fit and a known device model.";
            refresh();
            return;
        }
        if (!DeviceTimestampDrift.store(model, snap.deviceUsPerHostUs)) {
            storeNote = "Not stored. The factor must be from 0.5 to 1.5 device µs per host µs.";
        } else {
            storeNote = String.format(Locale.ROOT,
                    "Stored %s %s = %.8f (factory %.1f). The next packets use it. No restart. host time = device time / this factor.",
                    model.displayName(), DeviceTimestampDrift.PREF_KEY_DEVICE_US_PER_HOST_US,
                    snap.deviceUsPerHostUs, DeviceTimestampDrift.FACTORY_DEVICE_US_PER_HOST_US);
        }
        refresh();
    }

    /**
     * The fit is the raw device clock. Event timestamps have already been divided by the stored factor.
     */
    private static String eventResidualLine(DeviceTimestampDrift.Model model, LiveClockDrift.Snapshot snap) {
        Double residualPpm = eventResidualPpm(model, snap);
        if (residualPpm == null) {
            return "";
        }
        double stored = DeviceTimestampDrift.deviceUsPerHostUs(model);
        return String.format(Locale.ROOT,
                "%nStored %.8f is already divided into event timestamps. This fit puts that factor back, so the plot stays the raw device clock (%+.2f ppm). Residual on events: %+.2f ppm.%n",
                stored, snap.ppm, residualPpm);
    }

    private static Double eventResidualPpm(DeviceTimestampDrift.Model model, LiveClockDrift.Snapshot snap) {
        if (model == null || !DeviceTimestampDrift.isStored(model) || !snap.hasFit
                || !Double.isFinite(snap.deviceUsPerHostUs)) {
            return null;
        }
        double stored = DeviceTimestampDrift.deviceUsPerHostUs(model);
        if (!(stored > 0.0)) {
            return null;
        }
        return (snap.deviceUsPerHostUs / stored - 1.0) * 1e6;
    }

    private static String preferenceStatus(DeviceTimestampDrift.Model model) {
        if (model == null) {
            return "";
        }
        double scale = DeviceTimestampDrift.deviceUsPerHostUs(model);
        if (DeviceTimestampDrift.isStored(model)) {
            return String.format(Locale.ROOT, "Stored %s deviceUsPerHostUs = %.8f.", model.displayName(), scale);
        }
        return String.format(Locale.ROOT, "%s deviceUsPerHostUs is the factory %.8f.", model.displayName(), scale);
    }

    private void showDriftPlot() {
        LiveClockDrift.Snapshot snap = lastSnap != null ? lastSnap : drift.snapshot();
        if (snap.timeSec.length < 2) {
            return;
        }
        if (plotFrame == null) {
            buildPlotFrame();
        }
        updateDriftPlot(snap);
        plotFrame.setVisible(true);
        plotFrame.toFront();
    }

    private void buildPlotFrame() {
        plotTime = new Axis(-0.5, 1);
        plotTime.title = "time";
        plotTime.unit = "s";
        plotLag = new Axis(-1, 1);
        plotLag.title = "device − computer";
        plotLag.unit = "ms";
        Axis[] axes = {plotTime, plotLag};
        plotSamples = new Series(2, 2_002);
        Category samples = new Category(plotSamples, axes);
        samples.setColor(SAMPLE_COLOR);
        samples.setLineWidth(2f);
        plotFit = new Series(2, 2);
        plotFitCategory = new Category(plotFit, axes);
        plotFitCategory.setColor(FIT_COLOR);
        plotFitCategory.setLineWidth(4f);
        plotChart = new XYChart("Live clock drift");
        plotChart.setTitleFontSize(36);
        plotChart.setBackground(Color.black);
        plotChart.setForeground(Color.white);
        plotChart.setGridEnabled(true);
        plotChart.setTickLabelsEnabled(true);
        plotChart.setInsets(new Insets(96, 240, 130, 28));
        plotChart.setToolTipText("Cyan: device time minus computer time. Yellow: the fitted rate.");
        plotChart.addCategory(samples);
        plotChart.addCategory(plotFitCategory);
        plotChart.addLegendEntry("samples", SAMPLE_COLOR[0], SAMPLE_COLOR[1], SAMPLE_COLOR[2]);
        plotChart.addLegendEntry("fitted line", FIT_COLOR[0], FIT_COLOR[1], FIT_COLOR[2]);
        plotFrame = new JFrame("Live clock drift");
        plotFrame.setName("LiveClockDriftPlot");
        plotFrame.setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        plotFrame.getContentPane().add(plotChart, BorderLayout.CENTER);
        plotFrame.setSize(1100, 760);
        plotFrame.setLocationRelativeTo(this);
        plotFrame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowActivated(WindowEvent e) {
                drift.noteInteraction();
            }
        });
        plotFrame.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent e) {
                drift.noteInteraction();
            }
        });
    }

    private void updateDriftPlot(LiveClockDrift.Snapshot snap) {
        if (plotChart == null || snap.timeSec.length < 2) {
            return;
        }
        double tMax = Math.max(1.0, snap.fitTime1Sec);
        for (double t : snap.timeSec) {
            tMax = Math.max(tMax, t);
        }
        double yMin = Double.POSITIVE_INFINITY;
        double yMax = Double.NEGATIVE_INFINITY;
        for (double y : snap.driftMs) {
            yMin = Math.min(yMin, y);
            yMax = Math.max(yMax, y);
        }
        if (snap.hasFit) {
            yMin = Math.min(yMin, Math.min(snap.fitDrift0Ms, snap.fitDrift1Ms));
            yMax = Math.max(yMax, Math.max(snap.fitDrift0Ms, snap.fitDrift1Ms));
        }
        if (yMin == Double.POSITIVE_INFINITY) {
            yMin = -1;
            yMax = 1;
        }
        if (yMax - yMin < 1.0) {
            double mid = 0.5 * (yMin + yMax);
            yMin = mid - 0.5;
            yMax = mid + 0.5;
        }
        double padY = Math.max(0.5, 0.08 * (yMax - yMin));
        double padT = Math.max(0.5, 0.02 * tMax);
        plotTime.setRange(-padT, tMax + padT);
        plotLag.setRange(yMin - padY, yMax + padY);
        plotSamples.clear();
        fillTrace(plotSamples, snap.timeSec, snap.driftMs);
        plotFit.clear();
        if (snap.hasFit) {
            plotFit.add(0f, (float) snap.fitDrift0Ms);
            plotFit.add((float) snap.fitTime1Sec, (float) snap.fitDrift1Ms);
        }
        Double residualPpm = eventResidualPpm(viewer.liveTimestampDriftModel(), snap);
        String title;
        if (snap.hasFit && residualPpm != null) {
            title = String.format("Live clock drift  raw %+.2f ppm, events %+.2f ppm", snap.ppm, residualPpm);
        } else if (snap.hasFit) {
            title = String.format("Live clock drift  %+.2f ppm", snap.ppm);
        } else {
            title = "Live clock drift";
        }
        plotChart.setTitle(title);
        plotFrame.setTitle(title);
        plotChart.repaint();
    }

    private static void fillTrace(Series data, double[] timeSec, double[] driftMs) {
        int n = timeSec.length;
        if (n == 1) {
            data.add((float) timeSec[0], (float) driftMs[0]);
            data.add((float) (timeSec[0] + 0.5), (float) driftMs[0]);
            return;
        }
        for (int i = 0; i < n; i++) {
            data.add((float) timeSec[i], (float) driftMs[i]);
        }
    }
}
