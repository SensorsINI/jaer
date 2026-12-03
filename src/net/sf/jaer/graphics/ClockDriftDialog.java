package net.sf.jaer.graphics;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Frame;
import java.awt.Insets;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.prefs.BackingStoreException;
import java.util.prefs.Preferences;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JCheckBox;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.BoxLayout;
import javax.swing.event.ChangeListener;
import net.sf.jaer.JaerConstants;
import net.sf.jaer.eventio.AEFileInputStreamInterface;
import net.sf.jaer.eventio.aedat4.Aedat4ClockCorrection;
import net.sf.jaer.eventio.aedat4.Aedat4FileInputStream;
import net.sf.jaer.eventio.aedat4.MulticameraClockDrift;
import net.sf.jaer.util.ShowFolderSaveConfirmation;
import net.sf.jaer.util.chart.Axis;
import net.sf.jaer.util.chart.Category;
import net.sf.jaer.util.chart.Series;
import net.sf.jaer.util.chart.XYChart;

/**
 * File → Measure clock drift. Runs {@link MulticameraClockDrift} off the EDT.
 */
public final class ClockDriftDialog extends JDialog {

    /**
     * This dialog's own node ({@code jaer/ClockDrift}). Not the AEViewer node,
     * so these keys stay out of File → Preferences.
     */
    private static final Preferences PREFS = JaerConstants.PREFS_ROOT.node("ClockDrift");
    private static final int DEFAULT_BIN_MS = 80;
    private static final int DEFAULT_WINDOW_SEC = 10;
    private static final int DEFAULT_OVERLAP_SEC = 5;
    private static final int DEFAULT_MAX_LAG_S = 66;
    private static final double DEFAULT_MIN_CORR = 0.05;
    private static final int DEFAULT_INITIAL_LAG_MS = 42;
    private static final double DEFAULT_JUMP_RISE = 0.15;

    private final JLabel fileLabel = new JLabel(" ");
    private final JSpinner binMs = spinner(PREFS.getInt("binMs", DEFAULT_BIN_MS), 10, 10_000, 10);
    private final JSpinner windowSec = spinner(PREFS.getInt("windowSec", DEFAULT_WINDOW_SEC), 1, 10_800, 1);
    private final JSpinner overlapSec = spinner(PREFS.getInt("overlapSec", DEFAULT_OVERLAP_SEC), 0, 10_799, 1);
    private final JSpinner maxLagS = spinner(PREFS.getInt("maxLagS", DEFAULT_MAX_LAG_S), 1, 3600, 1);
    private final JSpinner minCorr = new JSpinner(new SpinnerNumberModel(
            PREFS.getDouble("minCorrelation", DEFAULT_MIN_CORR), 0.0, 0.99, 0.05));
    private final JCheckBox ignoreLongPackets = new JCheckBox("Ignore long packets",
            PREFS.getBoolean("ignoreLongPackets", true));
    private final JCheckBox useMarkers = new JCheckBox("Between IN and OUT",
            PREFS.getBoolean("betweenMarkers", true));
    private final JCheckBox limitInitialLag = new JCheckBox("Limit initial lag",
            PREFS.getBoolean("limitInitialLag", true));
    private final JSpinner initialLagMs = spinner(PREFS.getInt("initialLagMs", DEFAULT_INITIAL_LAG_MS), 1, 60_000, 1);
    private final JCheckBox activityJumps = new JCheckBox("Activity jumps only",
            PREFS.getBoolean("activityJumps", true));
    private final JSpinner jumpRise = new JSpinner(new SpinnerNumberModel(
            PREFS.getDouble("jumpRise", DEFAULT_JUMP_RISE), 0.01, 1.0, 0.01));
    private final JProgressBar progress = new JProgressBar(0, 100);
    private final JTextArea report = new JTextArea(18, 72);
    private final JButton measureButton = new JButton("Measure");
    private final JButton saveButton = new JButton("Save corrected copy...");
    private final JButton showFolderButton = new JButton("Show folder");
    private final JButton copyButton = new JButton("Copy");
    private final JButton plotButton = new JButton("Lag plot");
    private final AtomicBoolean cancel = new AtomicBoolean();
    private volatile Thread worker;
    private volatile MulticameraClockDrift.Result lastResult;
    private volatile File correctedFile;
    private File file;
    private JFrame plotFrame;

    private static final String INTRO = """
            Packet activity from each camera is cross-correlated.
            Windows stay inside the time both cameras have events.
            Between IN and OUT uses the markers on this viewer.
            Limit initial lag keeps the first window near zero.
            Activity jumps only uses sparkline rises, the same edges as Shift+J.
            The original file is not modified.
            After a fit, Save corrected copy writes a new file.
            """;

    public ClockDriftDialog(Frame owner) {
        super(owner, "Measure clock drift");
        setName("ClockDrift");
        setDefaultCloseOperation(WindowConstants.HIDE_ON_CLOSE);
        report.setEditable(false);
        report.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        report.setText(INTRO);
        progress.setStringPainted(true);
        progress.setString(" ");

        JPanel row1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        row1.add(labeled("Bin (ms)", binMs, TIP_BIN));
        row1.add(labeled("Window (s)", windowSec, TIP_WINDOW));
        row1.add(labeled("Overlap (s)", overlapSec, TIP_OVERLAP));
        row1.add(labeled("Max lag (s)", maxLagS, TIP_MAX_LAG));
        row1.add(labeled("Min correlation", minCorr, TIP_MIN_CORR));
        ignoreLongPackets.setToolTipText(TIP_IGNORE_LONG);
        row1.add(ignoreLongPackets);

        JPanel row2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        useMarkers.setToolTipText(TIP_MARKERS);
        limitInitialLag.setToolTipText(TIP_LIMIT_LAG);
        activityJumps.setToolTipText(TIP_JUMPS);
        row2.add(useMarkers);
        row2.add(limitInitialLag);
        row2.add(labeled("Initial lag (ms)", initialLagMs, TIP_INITIAL_LAG));
        row2.add(activityJumps);
        row2.add(labeled("Jump rise", jumpRise, TIP_JUMP_RISE));
        limitInitialLag.addActionListener(e -> {
            if (worker == null) {
                initialLagMs.setEnabled(limitInitialLag.isSelected());
            }
        });
        activityJumps.addActionListener(e -> {
            if (worker == null) {
                jumpRise.setEnabled(activityJumps.isSelected());
            }
        });

        JPanel options = new JPanel();
        options.setLayout(new BoxLayout(options, BoxLayout.Y_AXIS));
        options.add(row1);
        options.add(row2);

        JPanel north = new JPanel(new BorderLayout(0, 6));
        north.setBorder(BorderFactory.createEmptyBorder(8, 8, 0, 8));
        north.add(fileLabel, BorderLayout.NORTH);
        north.add(options, BorderLayout.CENTER);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        JButton close = new JButton("Close");
        close.setToolTipText("Hide this dialog. A measurement that is already running keeps going until Cancel.");
        close.addActionListener(e -> setVisible(false));
        plotButton.setEnabled(false);
        plotButton.setToolTipText(
                "Open a plot of window lag versus time. Gray is below the minimum correlation, "
                        + "color is the windows used in the fit, and the yellow line is the fit the correction uses. "
                        + "Time is seconds after the reference camera's first timestamp.");
        plotButton.addActionListener(e -> showLagPlot());
        copyButton.setToolTipText("Copy the report to the clipboard.");
        copyButton.addActionListener(e -> Toolkit.getDefaultToolkit().getSystemClipboard()
                .setContents(new StringSelection(report.getText()), null));
        measureButton.setToolTipText("Cross-correlate the cameras in this recording.");
        measureButton.addActionListener(e -> start());
        saveButton.setEnabled(false);
        saveButton.setToolTipText("Write a new AEDAT-4 file. Fitted cameras are mapped onto the reference clock.");
        saveButton.addActionListener(e -> {
            if (correctedFile != null) {
                playCorrected();
            } else {
                saveCorrected();
            }
        });
        showFolderButton.setEnabled(false);
        showFolderButton.setToolTipText("Show the corrected file in the system file browser.");
        showFolderButton.addActionListener(e -> ShowFolderSaveConfirmation.showInFileManager(correctedFile));
        buttons.add(measureButton);
        buttons.add(saveButton);
        buttons.add(showFolderButton);
        buttons.add(copyButton);
        buttons.add(plotButton);
        buttons.add(close);

        JPanel south = new JPanel(new BorderLayout());
        south.add(progress, BorderLayout.NORTH);
        south.add(buttons, BorderLayout.SOUTH);

        JScrollPane scroll = new JScrollPane(report);
        scroll.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        getContentPane().add(north, BorderLayout.NORTH);
        getContentPane().add(scroll, BorderLayout.CENTER);
        getContentPane().add(south, BorderLayout.SOUTH);
        getRootPane().setDefaultButton(measureButton);
        clampOverlap();
        rememberEdits();
        pack();
        setMinimumSize(getSize());
    }

    @Override
    public void setVisible(boolean visible) {
        if (!visible) {
            flushPreferences();
        }
        super.setVisible(visible);
    }

    @Override
    public void dispose() {
        cancel.set(true);
        if (plotFrame != null) {
            plotFrame.dispose();
            plotFrame = null;
        }
        super.dispose();
    }

    /** Show this dialog for {@code recording}. A measurement already running is left alone. */
    public void showFor(File recording) {
        boolean same = recording != null && recording.equals(file);
        this.file = recording;
        fileLabel.setText(recording == null ? " " : recording.getName());
        fileLabel.setToolTipText(recording == null ? null : recording.getAbsolutePath());
        if (!same && worker == null) {
            lastResult = null;
            correctedFile = null;
            report.setText(INTRO);
            progress.setValue(0);
            progress.setString(" ");
            setRunning(false);
        }
        if (!isVisible()) {
            setLocationRelativeTo(getOwner());
            setVisible(true);
        } else {
            toFront();
        }
    }

    private void start() {
        File target = file;
        if (target == null || worker != null) {
            return;
        }
        MulticameraClockDrift.Options options = new MulticameraClockDrift.Options();
        flushPreferences();
        options.binUs = ((Number) binMs.getValue()).longValue() * 1_000L;
        long windowUs = ((Number) windowSec.getValue()).longValue() * 1_000_000L;
        long overlapUs = ((Number) overlapSec.getValue()).longValue() * 1_000_000L;
        if (overlapUs >= windowUs) {
            overlapUs = Math.max(0L, windowUs - 1_000_000L);
        }
        long stepUs = Math.max(options.binUs, windowUs - overlapUs);
        options.windowUs = windowUs;
        options.stepUs = stepUs;
        options.maxLagUs = ((Number) maxLagS.getValue()).longValue() * 1_000_000L;
        options.minCorrelation = ((Number) minCorr.getValue()).doubleValue();
        options.ignoreOutlierPackets = ignoreLongPackets.isSelected();
        options.activityJumpsOnly = activityJumps.isSelected();
        options.activityJumpThreshold = ((Number) jumpRise.getValue()).floatValue();
        options.activityJumpHighpass = true;
        if (getOwner() instanceof AEViewer viewer) {
            options.activityJumpHighpass = viewer.isSparklineHighpass();
        }
        if (limitInitialLag.isSelected()) {
            options.initialLagLimitUs = ((Number) initialLagMs.getValue()).longValue() * 1_000L;
        }
        if (useMarkers.isSelected()) {
            options.clipToMarkers = true;
            long[] range = markerRangeUs();
            options.rangeStartUs = range[0];
            options.rangeEndUs = range[1];
        }
        cancel.set(false);
        lastResult = null;
        correctedFile = null;
        setRunning(true);
        progress.setValue(0);
        progress.setString("Starting");
        report.setText("");
        Thread thread = new Thread(() -> runMeasure(target, options), "clock-drift");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
    }

    private void runMeasure(File target, MulticameraClockDrift.Options options) {
        try {
            MulticameraClockDrift.Result result = MulticameraClockDrift.measure(target, options, (note, percent) -> {
                if (cancel.get()) {
                    return false;
                }
                SwingUtilities.invokeLater(() -> {
                    if (percent >= 0) {
                        progress.setValue(Math.max(0, Math.min(100, percent)));
                    }
                    progress.setString(note);
                });
                return !cancel.get();
            });
            SwingUtilities.invokeLater(() -> {
                lastResult = result;
                showText(result.report, "Done");
                if (!MulticameraClockDrift.lagSeries(result).isEmpty()) {
                    showLagPlot();
                }
            });
        } catch (RuntimeException ex) {
            if (MulticameraClockDrift.isCancelled(ex) || cancel.get()) {
                SwingUtilities.invokeLater(() -> showText("Cancelled.\n", "Cancelled"));
            } else {
                SwingUtilities.invokeLater(() -> showText(ex.getMessage() + "\n", "Failed"));
            }
        } catch (IOException ex) {
            if (cancel.get()) {
                SwingUtilities.invokeLater(() -> showText("Cancelled.\n", "Cancelled"));
            } else {
                SwingUtilities.invokeLater(() -> showText(ex.getMessage() + "\n", "Failed"));
            }
        } finally {
            worker = null;
            SwingUtilities.invokeLater(() -> setRunning(false));
        }
    }

    private void showText(String text, String status) {
        if (!isDisplayable()) {
            return;
        }
        report.setText(text);
        report.setCaretPosition(0);
        progress.setString(status);
        if ("Done".equals(status) || "Wrote copy".equals(status)) {
            progress.setValue(100);
        }
    }

    /** Lag versus time for the last measurement. Gray traces are peaks below the minimum correlation. */
    private void showLagPlot() {
        MulticameraClockDrift.Result result = lastResult;
        if (result == null) {
            return;
        }
        List<MulticameraClockDrift.LagSeries> series = MulticameraClockDrift.lagSeries(result);
        if (series.isEmpty()) {
            return;
        }
        double tMax = 1.0;
        double yMin = Double.POSITIVE_INFINITY;
        double yMax = Double.NEGATIVE_INFINITY;
        boolean haveScale = false;
        for (MulticameraClockDrift.LagSeries s : series) {
            tMax = Math.max(tMax, s.fitTime1Sec);
            for (double y : s.acceptedLagMs) {
                yMin = Math.min(yMin, y);
                yMax = Math.max(yMax, y);
                haveScale = true;
            }
            if (s.hasFit) {
                yMin = Math.min(yMin, Math.min(s.fitLag0Ms, s.fitLag1Ms));
                yMax = Math.max(yMax, Math.max(s.fitLag0Ms, s.fitLag1Ms));
                haveScale = true;
            }
        }
        if (!haveScale) {
            for (MulticameraClockDrift.LagSeries s : series) {
                for (double y : s.otherLagMs) {
                    yMin = Math.min(yMin, y);
                    yMax = Math.max(yMax, y);
                }
            }
        }
        if (yMin == Double.POSITIVE_INFINITY) {
            yMin = -1.0;
            yMax = 1.0;
        }
        double reach = Math.max(200.0, (yMax - yMin) * 2.0 + 50.0);
        double mid = 0.5 * (yMin + yMax);
        for (MulticameraClockDrift.LagSeries s : series) {
            for (double y : s.otherLagMs) {
                if (Math.abs(y - mid) <= reach) {
                    yMin = Math.min(yMin, y);
                    yMax = Math.max(yMax, y);
                }
            }
        }
        if (yMax - yMin < 1.0) {
            yMin -= 1.0;
            yMax += 1.0;
        }
        double padY = Math.max(0.5, 0.08 * (yMax - yMin));
        double padT = Math.max(1.0, 0.02 * tMax);
        Axis time = new Axis(-padT, tMax + padT);
        time.title = "time";
        time.unit = "s";
        Axis lag = new Axis(yMin - padY, yMax + padY);
        lag.title = "lag";
        lag.unit = "ms";
        Axis[] axes = {time, lag};

        String title = series.size() == 1
                ? series.get(0).label + " lag and fit"
                : "Window lag and fitted line";
        XYChart chart = new XYChart(title);
        chart.setTitleFontSize(36);
        chart.setBackground(Color.black);
        chart.setForeground(Color.white);
        chart.setGridEnabled(true);
        chart.setTickLabelsEnabled(true);
        chart.setInsets(new Insets(96, 240, 130, 28));
        chart.setToolTipText("Gray: a peak below the minimum correlation. "
                + "Blue: a window used in the fit. Yellow: the fitted line the correction uses.");
        float[][] colors = {
            {0.35f, 0.85f, 1f},
            {1f, 0.55f, 0.2f},
            {0.55f, 1f, 0.45f}
        };
        int colorIndex = 0;
        boolean haveGray = false;
        boolean haveFit = false;
        for (MulticameraClockDrift.LagSeries s : series) {
            double[] keptT = inBand(s.otherTimeSec, s.otherLagMs, mid, reach);
            double[] keptY = inBandY(s.otherLagMs, mid, reach);
            if (keptT.length > 0) {
                chart.addCategory(trace(keptT, keptY, axes, new float[] {0.45f, 0.45f, 0.45f}, 1f));
                haveGray = true;
            }
            if (s.acceptedTimeSec.length > 0) {
                float[] color = colors[colorIndex % colors.length];
                chart.addCategory(trace(s.acceptedTimeSec, s.acceptedLagMs, axes, color, 2f));
                String caption = series.size() == 1 ? "windows in the fit" : s.label;
                chart.addLegendEntry(caption, color[0], color[1], color[2]);
            }
            if (s.hasFit) {
                Series fit = new Series(2, 2);
                fit.add(0f, (float) s.fitLag0Ms);
                fit.add((float) s.fitTime1Sec, (float) s.fitLag1Ms);
                Category line = new Category(fit, axes);
                line.setColor(new float[] {1f, 0.86f, 0.25f});
                line.setLineWidth(4f);
                chart.addCategory(line);
                haveFit = true;
            }
            colorIndex++;
        }
        if (haveGray) {
            chart.addLegendEntry("below min correlation", 0.7f, 0.7f, 0.7f);
        }
        if (haveFit) {
            chart.addLegendEntry("fitted line", 1f, 0.86f, 0.25f);
        }
        if (plotFrame != null) {
            plotFrame.dispose();
        }
        plotFrame = new JFrame(title);
        plotFrame.setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
        plotFrame.getContentPane().add(chart, BorderLayout.CENTER);
        plotFrame.setSize(1100, 760);
        plotFrame.setLocationRelativeTo(this);
        plotFrame.setVisible(true);
    }

    /** Times whose lag sits inside the plotted band, so an outlier does not draw a line to the edge. */
    private static double[] inBand(double[] timeSec, double[] lagMs, double mid, double reach) {
        int n = 0;
        for (double y : lagMs) {
            if (Math.abs(y - mid) <= reach) {
                n++;
            }
        }
        double[] t = new double[n];
        int i = 0;
        for (int k = 0; k < lagMs.length; k++) {
            if (Math.abs(lagMs[k] - mid) <= reach) {
                t[i++] = timeSec[k];
            }
        }
        return t;
    }

    private static double[] inBandY(double[] lagMs, double mid, double reach) {
        int n = 0;
        for (double y : lagMs) {
            if (Math.abs(y - mid) <= reach) {
                n++;
            }
        }
        double[] y = new double[n];
        int i = 0;
        for (double lag : lagMs) {
            if (Math.abs(lag - mid) <= reach) {
                y[i++] = lag;
            }
        }
        return y;
    }

    private static Category trace(double[] timeSec, double[] lagMs, Axis[] axes, float[] color, float width) {
        int n = timeSec.length;
        Series data = new Series(2, Math.max(2, n));
        if (n == 1) {
            data.add((float) timeSec[0], (float) lagMs[0]);
            data.add((float) (timeSec[0] + 0.5), (float) lagMs[0]);
        } else {
            for (int i = 0; i < n; i++) {
                data.add((float) timeSec[i], (float) lagMs[i]);
            }
        }
        Category category = new Category(data, axes);
        category.setColor(color);
        category.setLineWidth(width);
        return category;
    }

    private void setRunning(boolean running) {
        measureButton.setEnabled(!running);
        binMs.setEnabled(!running);
        windowSec.setEnabled(!running);
        overlapSec.setEnabled(!running);
        maxLagS.setEnabled(!running);
        minCorr.setEnabled(!running);
        ignoreLongPackets.setEnabled(!running);
        useMarkers.setEnabled(!running);
        limitInitialLag.setEnabled(!running);
        activityJumps.setEnabled(!running);
        initialLagMs.setEnabled(!running && limitInitialLag.isSelected());
        jumpRise.setEnabled(!running && activityJumps.isSelected());
        saveButton.setEnabled(false);
        showFolderButton.setEnabled(false);
        plotButton.setEnabled(!running && lastResult != null && !MulticameraClockDrift.lagSeries(lastResult).isEmpty());
        if (running) {
            measureButton.setText("Cancel");
            measureButton.setToolTipText("Stop this measurement.");
            for (var listener : measureButton.getActionListeners()) {
                measureButton.removeActionListener(listener);
            }
            measureButton.addActionListener(e -> cancel.set(true));
            measureButton.setEnabled(true);
        } else {
            measureButton.setText("Measure");
            measureButton.setToolTipText("Cross-correlate the cameras in this recording.");
            for (var listener : measureButton.getActionListeners()) {
                measureButton.removeActionListener(listener);
            }
            measureButton.addActionListener(e -> start());
            if (correctedFile != null) {
                saveButton.setText("Play corrected recording");
                saveButton.setToolTipText("Open the corrected AEDAT-4 file.");
                saveButton.setEnabled(true);
                showFolderButton.setEnabled(true);
            } else {
                saveButton.setText("Save corrected copy...");
                saveButton.setToolTipText("Write a new AEDAT-4 file. Fitted cameras are mapped onto the reference clock.");
                saveButton.setEnabled(lastResult != null && lastResult.crossCorrelationOk());
            }
        }
    }

    private void saveCorrected() {
        File source = file;
        MulticameraClockDrift.Result result = lastResult;
        if (source == null || result == null || !result.crossCorrelationOk() || worker != null) {
            return;
        }
        JFileChooser chooser = new JFileChooser(source.getParentFile());
        chooser.setDialogTitle("Save clock-corrected copy");
        chooser.setSelectedFile(Aedat4ClockCorrection.sibling(source));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File dest = chooser.getSelectedFile();
        if (dest == null) {
            return;
        }
        if (!dest.getName().toLowerCase(Locale.ROOT).endsWith(".aedat4")) {
            dest = new File(dest.getParentFile(), dest.getName() + ".aedat4");
        }
        File target = dest;
        cancel.set(false);
        setRunning(true);
        progress.setValue(0);
        progress.setString("Starting");
        Thread thread = new Thread(() -> runSave(source, target, result), "clock-drift-copy");
        thread.setDaemon(true);
        worker = thread;
        thread.start();
    }

    private void runSave(File source, File dest, MulticameraClockDrift.Result result) {
        try {
            File out = Aedat4ClockCorrection.writeCorrectedCopy(source, dest, result, (note, percent) -> {
                if (cancel.get()) {
                    return false;
                }
                SwingUtilities.invokeLater(() -> {
                    if (percent >= 0) {
                        progress.setValue(Math.max(0, Math.min(100, percent)));
                    }
                    progress.setString(note);
                });
                return !cancel.get();
            });
            correctedFile = out;
            SwingUtilities.invokeLater(() -> {
                rememberCorrected(out);
                showText(result.report + "\n" + MulticameraClockDrift.wrapReport(
                        "Wrote " + out.getAbsolutePath() + "\n"
                                + "The original recording was not changed.\n"),
                        "Wrote copy");
            });
        } catch (RuntimeException ex) {
            if (MulticameraClockDrift.isCancelled(ex) || cancel.get()) {
                SwingUtilities.invokeLater(() -> showText(result.report + "\nCancelled.\n", "Cancelled"));
            } else {
                SwingUtilities.invokeLater(() -> showText(result.report + "\n" + ex.getMessage() + "\n", "Failed"));
            }
        } catch (IOException ex) {
            if (cancel.get()) {
                SwingUtilities.invokeLater(() -> showText(result.report + "\nCancelled.\n", "Cancelled"));
            } else {
                SwingUtilities.invokeLater(() -> showText(result.report + "\n" + ex.getMessage() + "\n", "Failed"));
            }
        } finally {
            worker = null;
            SwingUtilities.invokeLater(() -> setRunning(false));
        }
    }

    private void rememberCorrected(File out) {
        if (getOwner() instanceof AEViewer viewer && viewer.recentFiles != null) {
            viewer.recentFiles.addFile(out);
        }
    }

    private void playCorrected() {
        File out = correctedFile;
        if (!(getOwner() instanceof AEViewer viewer) || out == null) {
            return;
        }
        try {
            viewer.getAePlayer().startPlayback(out);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this,
                    ex.getMessage() != null ? ex.getMessage() : ex.toString(),
                    "Could not play file", JOptionPane.ERROR_MESSAGE);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * IN/OUT as unwrapped file timestamps, the clock {@link MulticameraClockDrift} uses.
     * An unset end is {@link Long#MIN_VALUE} or {@link Long#MAX_VALUE}.
     */
    private long[] markerRangeUs() {
        long start = Long.MIN_VALUE;
        long end = Long.MAX_VALUE;
        if (!(getOwner() instanceof AEViewer viewer) || file == null) {
            return new long[]{start, end};
        }
        AEFileInputStreamInterface in = viewer.getAeFileInputStream();
        if (!(in instanceof Aedat4FileInputStream stream) || stream.getFile() == null || file == null) {
            return new long[]{start, end};
        }
        if (!stream.getFile().getAbsolutePath().equals(file.getAbsolutePath())) {
            return new long[]{start, end};
        }
        if (stream.isMarkInSet()) {
            long rel = stream.timestampUsAt(stream.getMarkInPosition());
            if (rel >= 0L) {
                start = rel + stream.getBaseUnixUs();
            }
        }
        if (stream.isMarkOutSet()) {
            long rel = stream.timestampUsAt(stream.getMarkOutPosition());
            if (rel >= 0L) {
                end = rel + stream.getBaseUnixUs();
            }
        }
        return new long[]{start, end};
    }

    /** Overlap has to stay shorter than the window, or the next window would not move. */
    private void clampOverlap() {
        int window = ((Number) windowSec.getValue()).intValue();
        int maxOverlap = Math.max(0, window - 1);
        SpinnerNumberModel model = (SpinnerNumberModel) overlapSec.getModel();
        model.setMaximum(maxOverlap);
        int overlap = ((Number) overlapSec.getValue()).intValue();
        if (overlap > maxOverlap) {
            overlapSec.setValue(maxOverlap);
        }
    }

    private void rememberEdits() {
        ChangeListener save = e -> storePreferences();
        binMs.addChangeListener(save);
        windowSec.addChangeListener(e -> {
            clampOverlap();
            storePreferences();
        });
        overlapSec.addChangeListener(save);
        maxLagS.addChangeListener(save);
        minCorr.addChangeListener(save);
        initialLagMs.addChangeListener(save);
        jumpRise.addChangeListener(save);
        ignoreLongPackets.addActionListener(e -> storePreferences());
        useMarkers.addActionListener(e -> storePreferences());
        limitInitialLag.addActionListener(e -> storePreferences());
        activityJumps.addActionListener(e -> storePreferences());
    }

    private void storePreferences() {
        PREFS.putInt("binMs", ((Number) binMs.getValue()).intValue());
        PREFS.putInt("windowSec", ((Number) windowSec.getValue()).intValue());
        PREFS.putInt("overlapSec", ((Number) overlapSec.getValue()).intValue());
        PREFS.putInt("maxLagS", ((Number) maxLagS.getValue()).intValue());
        PREFS.putDouble("minCorrelation", ((Number) minCorr.getValue()).doubleValue());
        PREFS.putBoolean("ignoreLongPackets", ignoreLongPackets.isSelected());
        PREFS.putBoolean("betweenMarkers", useMarkers.isSelected());
        PREFS.putBoolean("limitInitialLag", limitInitialLag.isSelected());
        PREFS.putInt("initialLagMs", ((Number) initialLagMs.getValue()).intValue());
        PREFS.putBoolean("activityJumps", activityJumps.isSelected());
        PREFS.putDouble("jumpRise", ((Number) jumpRise.getValue()).doubleValue());
    }

    private void flushPreferences() {
        storePreferences();
        try {
            PREFS.flush();
        } catch (BackingStoreException ex) {
            // The controls still hold the values for this session.
        }
    }

    private static JSpinner spinner(int value, int min, int max, int step) {
        int clamped = Math.max(min, Math.min(max, value));
        return new JSpinner(new SpinnerNumberModel(clamped, min, max, step));
    }

    private static JPanel labeled(String name, JSpinner spinner, String tip) {
        JPanel panel = new JPanel(new BorderLayout(0, 2));
        JLabel label = new JLabel(name);
        label.setToolTipText(tip);
        spinner.setToolTipText(tip);
        panel.setToolTipText(tip);
        panel.add(label, BorderLayout.NORTH);
        panel.add(spinner, BorderLayout.CENTER);
        return panel;
    }

    private static final String TIP_BIN = "<html>Width of each activity bin. The lag search steps by one bin."
            + "<br>An initial-lag limit smaller than this bin can only return zero lag.</html>";
    private static final String TIP_WINDOW = "<html>Length of each cross-correlation window, in seconds."
            + "<br>The window stays inside the time both cameras have events."
            + "<br>A few seconds is enough when the shared activity is a short burst.</html>";
    private static final String TIP_OVERLAP = "<html>How many seconds consecutive windows share."
            + "<br>The next window starts (window − overlap) later."
            + "<br>With Activity jumps only, jumps closer than that spacing are skipped.</html>";
    private static final String TIP_MAX_LAG = "<html>How far the search looks on either side of zero when Limit initial lag is off."
            + "<br>When that limit is on, the first window uses Initial lag, and later windows stay within 5 s"
            + "<br>of the previous lag, still not past this maximum.</html>";
    private static final String TIP_MIN_CORR = "<html>A window is kept only when its best lag peak is at least this."
            + "<br>\"3 of 51\" means 51 windows were tried and 3 peaks met this value."
            + "<br>Median correlation is those kept windows only.</html>";
    private static final String TIP_IGNORE_LONG = "<html>Skip packets whose timestamp span is more than 50 times the median packet and at least 1 s."
            + "<br>A short sync burst can be stored with a span of a minute or more. The report lists how many were left out.</html>";
    private static final String TIP_MARKERS = "<html>Measure only from this viewer's IN marker to its OUT marker."
            + "<br>An unset marker leaves that end of the recording open.</html>";
    private static final String TIP_LIMIT_LAG = "<html>Hold the fitted lag at the reference camera's first timestamp inside ± Initial lag."
            + "<br>That is when the cameras started. The IN marker only chooses which part of the file is correlated."
            + "<br>The first kept window also searches only this far from zero. Later windows stay within 5 s of the previous lag."
            + "<br>A limit smaller than the bin keeps that first window at zero lag.</html>";
    private static final String TIP_INITIAL_LAG = "<html>Largest fitted lag at the reference camera's first timestamp, either side of zero."
            + "<br>The cameras start together, so the reported offset stays inside this value."
            + "<br>The IN marker does not move this limit. The first window's search uses the same value.</html>";
    private static final String TIP_JUMPS = "<html>Center each window on a rise in the reference camera's activity, the same rule as Shift+J."
            + "<br>Bins are the measurement bins. High-pass follows this viewer's sparkline setting."
            + "<br>Jumps closer than (window − overlap) are skipped. \"3 of 51\" is kept peaks out of windows placed.</html>";
    private static final String TIP_JUMP_RISE = "<html>Minimum rise on the 0–1 log-relative activity trace. Same meaning as the Shift+J threshold."
            + "<br>A lower value finds more jumps.</html>";
}
