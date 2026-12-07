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
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Instant;
import java.util.Locale;
import java.util.prefs.Preferences;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import net.sf.jaer.JaerConstants;
import org.apache.commons.text.WordUtils;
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
    private static final float[] TEMP_COLOR = {0.45f, 0.95f, 0.5f};

    private final AEViewer viewer;
    private final LiveClockDrift drift = new LiveClockDrift();
    private final JLabel status = new JLabel(" ");
    private final JTextArea report = new JTextArea(16, 78);
    private final JButton resetButton = new JButton("Zero timestamps");
    private final JButton stopButton = new JButton("Stop");
    private final JButton plotButton = new JButton("Drift plot");
    private final JButton exportButton = new JButton("Export CSV...");
    private final JButton storeButton = new JButton("Store for this device model");
    private final JButton eraseButton = new JButton("Erase calibration");
    private String storeNote = "";
    /** Keep an erase note on the idle status line, which otherwise clears storeNote. */
    private boolean keepStatusNote;
    private String exportNote = "";
    private final Timer timer;
    private final PropertyChangeListener resetListener;
    private boolean attached;
    private JFrame plotFrame;
    private XYChart plotChart;
    private Series plotSamples;
    private Series plotFit;
    private Series plotTemperature;
    private Category plotFitCategory;
    private Axis plotTime;
    private Axis plotLag;
    private Axis plotTemperatureAxis;
    private boolean temperatureAxisShown;
    private LiveClockDrift.Snapshot lastSnap;

    public LiveClockDriftDialog(AEViewer viewer) {
        super("Measure live clock drift");
        this.viewer = viewer;
        resetListener = evt -> {
            if (AEViewer.EVENT_TIMESTAMPS_RESET.equals(evt.getPropertyName())) {
                drift.onReset(drift.hostNanos());
                SwingUtilities.invokeLater(() -> {
                    this.viewer.ensureLiveDriftTemperature();
                    refresh();
                });
            }
        };
        setName("LiveClockDrift");
        setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        report.setEditable(false);
        report.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        report.setLineWrap(false);
        status.setText("Zero timestamps starts a run. Close hides this window; the run continues until Stop.");

        resetButton.setToolTipText(tip(
                "Same as the 0 key and Interface → Zero timestamps. Device timestamps restart, "
                        + "and this measurement starts over against computer time."));
        resetButton.addActionListener(e -> {
            drift.noteInteraction();
            viewer.zeroTimestampsForClockDrift();
        });
        stopButton.setEnabled(false);
        stopButton.setToolTipText(tip(
                "Keep the last report and stop taking samples. Zero timestamps starts a new run."));
        stopButton.addActionListener(e -> {
            drift.noteInteraction();
            drift.stop("The measurement stopped.");
            refresh();
        });
        JButton copy = new JButton("Copy");
        copy.setToolTipText(tip("Copy the report to the clipboard."));
        copy.addActionListener(e -> {
            drift.noteInteraction();
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(report.getText()), null);
        });
        plotButton.setEnabled(false);
        plotButton.setToolTipText(tip(
                "Accumulated residual drift since the start of this run. The fixed delay is removed, so the line starts at 0. "
                        + "The title lists the measured raw drift and this residual. "
                        + "This plot updates while the run continues."));
        plotButton.addActionListener(e -> {
            drift.noteInteraction();
            showDriftPlot();
        });
        exportButton.setEnabled(false);
        exportButton.setToolTipText(tip(
                "Write every stored sample to a CSV file. Comment lines start with #. "
                        + "The suggested file name starts with the device model and the date and time. "
                        + "Columns are time, device time, computer time, raw drift, residual drift, and board temperature when the sensor has one."));
        exportButton.addActionListener(e -> exportCsv());
        storeButton.setEnabled(false);
        storeButton.setToolTipText(tip(
                "Save the fitted device microseconds per host microsecond for this device model, not for one serial number. "
                        + "The factory value is 1. A factor above 1 means the device clock runs fast; the parser divides device timestamps by this factor. "
                        + "The next packets in this session use the new factor. You do not need to restart jAER or the device. "
                        + "Store saves the measured raw scale, the device microseconds per computer microsecond. "
                        + "The plot is the residual after the factor already stored, accumulated since the start. "
                        + "A new store replaces the raw scale. It does not stack. "
                        + "Events already on screen or already recorded keep the old timestamps. "
                        + "The timestamp can step by the drift accumulated so far at the moment you store. "
                        + "The next launch of jAER loads the same value."));
        storeButton.addActionListener(e -> storeMeasuredDrift());
        eraseButton.setEnabled(false);
        eraseButton.setToolTipText(tip(
                "Remove the stored deviceUsPerHostUs for this device model, not for one serial number. "
                        + "The factor returns to the factory 1. The next packets are not corrected. You do not need to restart jAER or the device. "
                        + "Events already on screen or already recorded keep the old timestamps. "
                        + "The timestamp can step when the factor changes. "
                        + "Asks for confirmation. This does not erase the plot or the current run."));
        eraseButton.addActionListener(e -> eraseCalibration());
        Preferences clockPrefs = JaerConstants.PREFS_ROOT.node("LiveClockDrift");
        JCheckBox wallClock = new JCheckBox("Wall clock (currentTimeMillis)",
                clockPrefs.getBoolean(LiveClockDrift.PREF_USE_SYSTEM_TIME_MILLIS, false));
        wallClock.setToolTipText(tip(
                "driftMeasurementUseSystemTimeMillis. Off: System.nanoTime, the CPU counter, which NTP does not steer. "
                        + "On: System.currentTimeMillis, the wall clock NTP corrects. On Windows that clock usually steps about every 15 ms. "
                        + "The checkbox does not change event timestamps. It only changes the computer clock this fit is compared with. "
                        + "Changing it stops the current run; Zero timestamps starts the next one. "
                        + "DAVIS timestamps stay the device counter. A stored deviceUsPerHostUs divides that counter and does not read nanoTime."));
        drift.setUseSystemTimeMillis(wallClock.isSelected());
        wallClock.addActionListener(e -> {
            drift.noteInteraction();
            boolean selected = wallClock.isSelected();
            clockPrefs.putBoolean(LiveClockDrift.PREF_USE_SYSTEM_TIME_MILLIS, selected);
            drift.setUseSystemTimeMillis(selected);
            refresh();
        });
        JButton close = new JButton("Close");
        close.setToolTipText(tip(
                "Hide this window. Sampling continues until Stop, 4 h idle, or low memory."));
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
        buttons.add(exportButton);
        buttons.add(storeButton);
        buttons.add(eraseButton);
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
        viewer.ensureLiveDriftTemperature();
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
        eraseButton.setEnabled(model != null && DeviceTimestampDrift.isStored(model));
        if (snap.samples > 0) {
            keepStatusNote = false;
        }
        if (snap.samples == 0 && !keepStatusNote) {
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
        if (!exportNote.isEmpty() && storeNote.isEmpty()) {
            status.setText(status.getText() + " " + exportNote);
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
        exportButton.setEnabled(snap.samples > 0);
        if (snap.samples == 0) {
            exportNote = "";
        }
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

    private void eraseCalibration() {
        drift.noteInteraction();
        DeviceTimestampDrift.Model model = viewer.liveTimestampDriftModel();
        if (model == null || !DeviceTimestampDrift.isStored(model)) {
            keepStatusNote = false;
            storeNote = "Nothing to erase. This model is already at the factory factor.";
            refresh();
            return;
        }
        double scale = DeviceTimestampDrift.deviceUsPerHostUs(model);
        String message = String.format(Locale.ROOT,
                "Erase the stored clock calibration for every %s camera?\n\n"
                        + "deviceUsPerHostUs is %.8f. It returns to the factory 1.\n"
                        + "The next packets are not corrected. You do not need to restart jAER or the device.\n"
                        + "The timestamp can step. Events already on screen or already recorded keep the old timestamps.\n"
                        + "This does not erase the plot.",
                model.displayName(), scale);
        int choice = JOptionPane.showOptionDialog(this, message, "Erase calibration",
                JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null,
                new Object[] {"Erase calibration", "Cancel"}, "Cancel");
        if (choice != 0) {
            return;
        }
        if (!DeviceTimestampDrift.erase(model)) {
            keepStatusNote = false;
            storeNote = "Nothing erased. This model is already at the factory factor.";
            refresh();
            return;
        }
        keepStatusNote = true;
        storeNote = String.format(Locale.ROOT,
                "Erased %s %s (was %.8f). Factory %.1f. The next packets are not corrected.",
                model.displayName(), DeviceTimestampDrift.PREF_KEY_DEVICE_US_PER_HOST_US,
                scale, DeviceTimestampDrift.FACTORY_DEVICE_US_PER_HOST_US);
        refresh();
    }

    /**
     * The fit and R² are the raw device clock. The plot is the residual accumulated since the start.
     */
    private static String eventResidualLine(DeviceTimestampDrift.Model model, LiveClockDrift.Snapshot snap) {
        if (model == null || !snap.hasFit || !Double.isFinite(snap.deviceUsPerHostUs)) {
            return "";
        }
        double stored = storedScale(model);
        double residualPpm = residualPpm(snap, stored);
        double accumulatedMs = residualPpm * snap.fitTime1Sec / 1000.0;
        return String.format(Locale.ROOT,
                "%nResidual drift: %+.2f ppm, %s (%+.2f ms accumulated since the start). A positive residual means the recorded device clock is faster.%nThe plot is that residual with the fixed delay removed, so it starts at 0. R² above is the raw device clock versus computer time. Store saves the measured scale %.8f.%n",
                residualPpm, LiveClockDrift.ratePhrase(residualPpm), accumulatedMs, snap.deviceUsPerHostUs);
    }

    /** Swing tooltips wrap only at an HTML break, not at a newline. */
    private static String tip(String text) {
        return "<html>" + WordUtils.wrap(text, 80, "<br>", false) + "</html>";
    }

    /** Chart heading. The device model replaces the word Live. */
    private String driftChartName() {
        DeviceTimestampDrift.Model model = viewer.liveTimestampDriftModel();
        String who = model == null ? "Live" : model.displayName();
        return who + " clock drift";
    }

    private static double storedScale(DeviceTimestampDrift.Model model) {
        if (model == null) {
            return 1.0;
        }
        double stored = DeviceTimestampDrift.deviceUsPerHostUs(model);
        return stored > 0.0 ? stored : 1.0;
    }

    private static double residualPpm(LiveClockDrift.Snapshot snap, double stored) {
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
        plotLag.title = "accumulated drift, + device faster";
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
        plotChart = new XYChart(driftChartName());
        plotChart.setTitleFontSize(22);
        plotChart.setBackground(Color.black);
        plotChart.setForeground(Color.white);
        plotChart.setGridEnabled(true);
        plotChart.setZeroLineEnabled(true);
        plotChart.setYAxisLabelVertical(true);
        plotChart.setTickLabelsEnabled(true);
        plotChart.setInsets(new Insets(96, 240, 130, 28));
        plotChart.setToolTipText("Cyan: residual drift accumulated since the start. Yellow: that residual rate. "
                + "Green, on the right axis: board temperature when the sensor provides it.");
        plotTemperatureAxis = new Axis(0, 1);
        plotTemperatureAxis.title = "temperature";
        plotTemperatureAxis.unit = "°C";
        plotTemperature = new Series(2, 2_002);
        Category temperature = new Category(plotTemperature, new Axis[] {plotTime, plotTemperatureAxis});
        temperature.setColor(TEMP_COLOR);
        temperature.setLineWidth(2f);
        plotChart.addCategory(samples);
        plotChart.addCategory(plotFitCategory);
        plotChart.addCategory(temperature);
        plotFrame = new JFrame(driftChartName());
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
        double stored = storedScale(viewer.liveTimestampDriftModel());
        double[] accumulatedMs = accumulatedResidualMs(snap, stored);
        double fit1Ms = snap.hasFit ? residualPpm(snap, stored) * snap.fitTime1Sec / 1000.0 : 0.0;
        double yMin = Double.POSITIVE_INFINITY;
        double yMax = Double.NEGATIVE_INFINITY;
        for (double y : accumulatedMs) {
            yMin = Math.min(yMin, y);
            yMax = Math.max(yMax, y);
        }
        if (snap.hasFit) {
            yMin = Math.min(yMin, Math.min(0.0, fit1Ms));
            yMax = Math.max(yMax, Math.max(0.0, fit1Ms));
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
        double[] lagRange = rangeWithZeroOnGrid(yMin - padY, yMax + padY);
        plotLag.setRange(lagRange[0], lagRange[1]);
        plotSamples.clear();
        fillTrace(plotSamples, snap.timeSec, accumulatedMs);
        plotFit.clear();
        if (snap.hasFit) {
            plotFit.add(0f, 0f);
            plotFit.add((float) snap.fitTime1Sec, (float) fit1Ms);
        }
        boolean haveTemperature = fillTemperature(plotTemperature, snap);
        if (haveTemperature && !temperatureAxisShown) {
            plotChart.setRightAxis(plotTemperatureAxis, "temperature [°C]",
                    TEMP_COLOR[0], TEMP_COLOR[1], TEMP_COLOR[2]);
            temperatureAxisShown = true;
        } else if (!haveTemperature && temperatureAxisShown) {
            plotChart.clearRightAxis();
            temperatureAxisShown = false;
        }
        plotChart.clearLegend();
        plotChart.addLegendEntry("samples", SAMPLE_COLOR[0], SAMPLE_COLOR[1], SAMPLE_COLOR[2]);
        plotChart.addLegendEntry("fitted line", FIT_COLOR[0], FIT_COLOR[1], FIT_COLOR[2]);
        if (haveTemperature) {
            plotChart.addLegendEntry("temperature", TEMP_COLOR[0], TEMP_COLOR[1], TEMP_COLOR[2]);
        }
        String title = driftChartName();
        if (snap.hasFit) {
            double residual = residualPpm(snap, stored);
            title = String.format("%s  measured %+.2f ppm, %s; residual %+.2f ppm, %s",
                    driftChartName(), snap.ppm, LiveClockDrift.ratePhrase(snap.ppm),
                    residual, LiveClockDrift.ratePhrase(residual));
        }
        plotChart.setTitle(title);
        plotFrame.setTitle(title);
        plotChart.repaint();
    }

    /**
     * Stretch the lag axis so 0 ms lands on a grid line (1/4, 1/2, or 3/4 of the axis).
     * The bold overlay is drawn at that line.
     */
    private static double[] rangeWithZeroOnGrid(double lo, double hi) {
        if (!(hi > lo)) {
            return new double[] {-1.0, 1.0};
        }
        lo = Math.min(lo, 0.0);
        hi = Math.max(hi, 0.0);
        double bestSpan = Double.POSITIVE_INFINITY;
        double bestFraction = 0.5;
        for (double fraction : new double[] {0.25, 0.5, 0.75}) {
            double below = lo < 0.0 ? -lo / fraction : 0.0;
            double above = hi > 0.0 ? hi / (1.0 - fraction) : 0.0;
            double span = Math.max(below, above);
            if (span < bestSpan) {
                bestSpan = span;
                bestFraction = fraction;
            }
        }
        if (!(bestSpan > 0.0)) {
            bestSpan = 1.0;
        }
        return new double[] {-bestFraction * bestSpan, (1.0 - bestFraction) * bestSpan};
    }

    /**
     * Residual of the recorded timestamps, minus the fitted delay at the zero.
     * The raw samples stay in the snapshot; dividing by the stored factor is the recording.
     */
    private static double[] accumulatedResidualMs(LiveClockDrift.Snapshot snap, double stored) {
        double interceptMs = snap.hasFit ? snap.interceptUs / stored / 1000.0 : 0.0;
        double[] accumulated = new double[snap.driftMs.length];
        for (int i = 0; i < accumulated.length; i++) {
            double hostMs = snap.timeSec[i] * 1000.0;
            double recordedDriftMs = snap.driftMs[i] / stored + hostMs * (1.0 / stored - 1.0);
            accumulated[i] = recordedDriftMs - interceptMs;
        }
        return accumulated;
    }

    /**
     * Board temperature on its own vertical scale. Returns false when this run has none.
     */
    private boolean fillTemperature(Series data, LiveClockDrift.Snapshot snap) {
        data.clear();
        double[] temp = snap.temperatureC;
        if (temp == null || temp.length != snap.timeSec.length) {
            return false;
        }
        double lo = Double.POSITIVE_INFINITY;
        double hi = Double.NEGATIVE_INFINITY;
        int count = 0;
        for (int i = 0; i < temp.length; i++) {
            if (!Double.isFinite(temp[i])) {
                continue;
            }
            lo = Math.min(lo, temp[i]);
            hi = Math.max(hi, temp[i]);
            count++;
        }
        if (count == 0) {
            return false;
        }
        double pad = Math.max(0.2, 0.08 * (hi - lo));
        if (hi - lo < 0.05) {
            pad = 0.5;
        }
        plotTemperatureAxis.setRange(lo - pad, hi + pad);
        if (count == 1) {
            for (int i = 0; i < temp.length; i++) {
                if (Double.isFinite(temp[i])) {
                    data.add((float) snap.timeSec[i], (float) temp[i]);
                    data.add((float) (snap.timeSec[i] + 0.5), (float) temp[i]);
                    break;
                }
            }
            return true;
        }
        for (int i = 0; i < temp.length; i++) {
            if (Double.isFinite(temp[i])) {
                data.add((float) snap.timeSec[i], (float) temp[i]);
            }
        }
        return true;
    }

    private void exportCsv() {
        drift.noteInteraction();
        DeviceTimestampDrift.Model model = viewer.liveTimestampDriftModel();
        String modelName = model == null ? "camera" : model.displayName();
        Preferences clockPrefs = JaerConstants.PREFS_ROOT.node("LiveClockDrift");
        String dir = clockPrefs.get("csvDirectory", System.getProperty("user.home"));
        File folder = new File(dir);
        if (!folder.isDirectory()) {
            folder = new File(System.getProperty("user.home"));
        }
        String name = LiveClockDrift.csvFileName(modelName, Instant.now());
        JFileChooser chooser = new JFileChooser(folder);
        chooser.setDialogTitle("Export clock drift");
        chooser.setSelectedFile(new File(folder, name));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File file = chooser.getSelectedFile();
        if (file == null) {
            return;
        }
        if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".csv")) {
            File parent = file.getParentFile() == null ? folder : file.getParentFile();
            file = new File(parent, file.getName() + ".csv");
        }
        String csv = drift.toCsv(modelName, storedScale(model));
        try {
            Files.writeString(file.toPath(), csv, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            exportNote = "Could not write " + file.getName() + ".";
            refresh();
            return;
        }
        if (file.getParent() != null) {
            clockPrefs.put("csvDirectory", file.getParent());
        }
        exportNote = "Wrote " + file.getName() + ".";
        refresh();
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
