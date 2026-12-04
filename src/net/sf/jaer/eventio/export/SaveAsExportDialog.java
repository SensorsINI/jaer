package net.sf.jaer.eventio.export;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Taskbar;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.logging.Logger;
import java.util.prefs.Preferences;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;

import eu.seebetter.ini.chips.DavisChip;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.eventio.AEDataFile;
import net.sf.jaer.util.JaerAllowedSubclasses;
import net.sf.jaer.eventio.AEFileInputStreamInterface;
import net.sf.jaer.eventio.RecordingChipDetector;
import net.sf.jaer.eventio.aedat4.Aedat4Compression;
import net.sf.jaer.eventio.aedat4.Aedat4LossyTimeBins;
import net.sf.jaer.eventio.aedat4.Aedat4FileInputStream;
import net.sf.jaer.eventprocessing.EventFilter2D;
import net.sf.jaer.eventprocessing.FilterChain;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.graphics.AEViewer.PlayMode;
import net.sf.jaer.util.FileAccessTimeout;
import net.sf.jaer.util.RecentFiles;
import net.sf.jaer.util.RecentFoldersComboAccessory;
import net.sf.jaer.util.RecentFoldersJumpCombo;
import net.sf.jaer.util.ShowFolderSaveConfirmation;
import net.sf.jaer.util.WindowSaver;
import net.sf.jaer.util.textio.DavisTextEventFormatter;

/**
 * File → Save As window: AEDAT-4, CSV/text, or DSEC HDF5 offline export of the
 * open recording (IN/OUT clip; preferred alternative to re-recording).
 * Implemented as a {@link JFrame} (not an owned {@code JDialog}) so it can go behind AEViewer.
 * {@link WindowSaver.DontResize} keeps {@link #packDialog()} size; last position may still restore.
 */
public final class SaveAsExportDialog extends JFrame implements PropertyChangeListener, WindowSaver.DontResize {

    private static final Logger log = Logger.getLogger("net.sf.jaer");
    private static final Preferences prefs = Preferences.userNodeForPackage(SaveAsExportDialog.class);
    /** Packed width cap so the path field and HTML help do not stretch the window. */
    private static final int DIALOG_MAX_WIDTH = 600;
    /** Swing HTML body width so help text wraps across the panel instead of a narrow column. */
    private static final int HTML_BODY_WIDTH = 520;

    private final AEViewer viewer;
    private SaveAsExporter exporter;
    /** Source file for an in-flight export (title); null when idle. */
    private File exportSourceFile;

    private final JTextField pathField = new JTextField(18);
    private RecentFoldersJumpCombo recentFolderCombo;
    private final JComboBox<SaveAsOptions.Format> formatCombo = new JComboBox<>(SaveAsOptions.Format.values());
    private final JCheckBox useMarkersCb = new JCheckBox("Use IN and OUT markers", true);
    private final JCheckBox applyFiltersCb = new JCheckBox("Apply EventFilters", true);
    private final JPanel filterSummaryPanel = new JPanel(new BorderLayout(6, 0));
    private final JLabel filterSummaryLabel = new JLabel();
    private final JButton openFiltersButton = new JButton("Open Filters…");
    private final JCheckBox writeFramesCb = new JCheckBox("Write XXX-frames/ PNGs", true);
    private final JCheckBox writeImuCb = new JCheckBox("Write XXX-imu.csv", true);
    private final JComboBox<String> aedat4CompressionCombo = new JComboBox<>(new String[]{
        "None",
        "LZ4 (recommended)",
        "LZ4 high",
        "ZSTD",
        "ZSTD high"
    });
    private final JCheckBox lossyTimeBinsCb = new JCheckBox("Lossy time bins");
    private final JCheckBox lossyCollapseCb = new JCheckBox("Collapse On and Off");
    private final JSpinner lossyTimeShiftSpinner = new JSpinner(new SpinnerNumberModel(
            Aedat4LossyTimeBins.SHIFT_DEFAULT,
            Aedat4LossyTimeBins.SHIFT_MIN,
            Aedat4LossyTimeBins.SHIFT_MAX,
            1));

    private final JCheckBox csvCommaCb = new JCheckBox("Comma separated (CSV)", true);
    private final JCheckBox csvUsCb = new JCheckBox("Timestamps in µs (else float seconds)", false);
    private final JCheckBox csvSignedCb = new JCheckBox("Signed polarity (−1/+1)", false);
    private final JCheckBox csvTsLastCb = new JCheckBox("Timestamp last (x,y,p,t)", false);
    private final JCheckBox csvSpecialCb = new JCheckBox("Special-event column", false);
    private final JCheckBox csvFlipCb = new JCheckBox("Flip polarity", false);
    private final JLabel csvFormatHint = new JLabel(" ");

    private final JPanel optionsHost = new JPanel(new BorderLayout());
    private JPanel aedat4Panel;
    private JPanel aedzPanel;
    private final JPanel lossyRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
    private JPanel csvPanel;
    private JPanel dsecPanel;
    private final JPanel hvsPanel = new JPanel(new GridBagLayout());
    private final JProgressBar progressBar = new JProgressBar(0, 100);
    private final JLabel statusLabel = new JLabel(" ");

    private final JButton startButton = new JButton("Save");
    private final JButton cancelButton = new JButton("Cancel");
    private final JButton closeButton = new JButton("Close");
    /** Top-level chain filters we listen to for {@code filterEnabled}. */
    private final List<EventFilter2D> filterEnabledListenTargets = new ArrayList<>();
    private FilterChain filterEnabledListenChain;

    public SaveAsExportDialog(AEViewer viewer) {
        super("Save As");
        this.viewer = viewer;
        setName("SaveAsExport");
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        if (viewer != null) {
            setIconImage(viewer.getIconImage());
        }
        buildUi();
        loadPrefs();
        updateFormatUi();
        updateHvsUi();
        updateRecordingUi(false);
        bindFilterEnabledListeners();
        packDialog();
        setLocationRelativeTo(viewer);
    }

    public static void showDialog(AEViewer viewer) {
        if (viewer == null) {
            return;
        }
        if (viewer.getPlayMode() != PlayMode.PLAYBACK) {
            JOptionPane.showMessageDialog(viewer,
                    "Save As is only available while playing back a recording.",
                    "Save As", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        SaveAsExportDialog idle = findIdleForViewer(viewer);
        if (idle != null) {
            idle.syncToOpenRecording();
            idle.updateFilterSummary();
            idle.toFront();
            idle.setVisible(true);
            return;
        }
        SaveAsExportDialog d = new SaveAsExportDialog(viewer);
        d.setVisible(true);
    }

    public static boolean isExportActive(AEViewer viewer) {
        if (viewer == null) {
            return false;
        }
        for (SaveAsExportDialog d : dialogsForViewer(viewer)) {
            if (d.exporter != null && !d.exporter.isDone()) {
                return true;
            }
        }
        return false;
    }

    /** Cancels in-flight exports and disposes Save As windows for this viewer. */
    public static void disposeForViewer(AEViewer viewer) {
        for (SaveAsExportDialog d : dialogsForViewer(viewer)) {
            if (d.exporter != null && !d.exporter.isDone()) {
                log.info("Cancelling Save As of " + exportName(d) + " for closing AEViewer");
                d.exporter.cancel(false);
            }
            d.dispose();
        }
    }

    /**
     * If Save As is still running, unhide those windows and ask whether to abort.
     * {@code true} proceeds with quit (exports cancelled); {@code false} stays.
     */
    public static boolean confirmQuitIfExporting(Component parent) {
        List<SaveAsExportDialog> active = allActiveExports();
        if (active.isEmpty()) {
            return true;
        }
        revealExports(active);
        String msg = "<html>Save As is still running"
                + exportSummaryHtml(active)
                + "<p>Quit anyway and abort the export?<br>"
                + "The incomplete output file will be left on disk.</html>";
        Object[] options = {"Stay", "Quit and abort Save As"};
        int r = JOptionPane.showOptionDialog(parent, msg, "Save As in progress",
                JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[0]);
        if (r == 1) {
            abortExports(active, "AEViewer quit");
            return true;
        }
        return false;
    }

    /**
     * If this viewer still has a background Save As, unhide it and ask before closing.
     */
    public static boolean confirmCloseViewerIfExporting(AEViewer viewer, Component parent) {
        if (viewer == null || !isExportActive(viewer)) {
            return true;
        }
        List<SaveAsExportDialog> active = new ArrayList<>();
        for (SaveAsExportDialog d : dialogsForViewer(viewer)) {
            if (d.exporter != null && !d.exporter.isDone()) {
                active.add(d);
            }
        }
        revealExports(active);
        String msg = "<html>Save As is still running for this AEViewer"
                + exportSummaryHtml(active)
                + "<p>Close this window anyway and abort the export?<br>"
                + "The incomplete output file will be left on disk.</html>";
        Object[] options = {"Stay", "Close and abort Save As"};
        int r = JOptionPane.showOptionDialog(parent, msg, "Save As in progress",
                JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[0]);
        if (r == 1) {
            abortExports(active, "AEViewer close");
            return true;
        }
        return false;
    }

    private static List<SaveAsExportDialog> allActiveExports() {
        List<SaveAsExportDialog> list = new ArrayList<>();
        for (Window w : Window.getWindows()) {
            if (w instanceof SaveAsExportDialog d && d.isDisplayable()
                    && d.exporter != null && !d.exporter.isDone()) {
                list.add(d);
            }
        }
        return list;
    }

    private static void revealExports(List<SaveAsExportDialog> active) {
        for (SaveAsExportDialog d : active) {
            d.setVisible(true);
            d.toFront();
        }
    }

    private static void abortExports(List<SaveAsExportDialog> active, String reason) {
        for (SaveAsExportDialog d : active) {
            if (d.exporter != null && !d.exporter.isDone()) {
                log.info("Aborting Save As of " + exportName(d) + " (" + reason + ")");
                d.exporter.cancel(false);
            }
        }
    }

    private static String exportName(SaveAsExportDialog d) {
        File out = d.exporter != null ? d.exporter.getOutputFile() : null;
        return out != null ? out.getName() : "(unknown)";
    }

    private static String exportSummaryHtml(List<SaveAsExportDialog> active) {
        if (active == null || active.isEmpty()) {
            return ".";
        }
        StringBuilder sb = new StringBuilder(":<p>");
        for (int i = 0; i < active.size(); i++) {
            SaveAsExportDialog d = active.get(i);
            if (i > 0) {
                sb.append("<br>");
            }
            int pct = d.exporter != null ? d.exporter.getProgress() : 0;
            sb.append("<code>").append(ShowFolderSaveConfirmation.escapeHtml(exportName(d))).append("</code>");
            sb.append(" (").append(pct).append("%)");
        }
        return sb.toString();
    }

    /** Idle (not exporting) Save As window for this viewer, if any. */
    private static SaveAsExportDialog findIdleForViewer(AEViewer viewer) {
        for (SaveAsExportDialog d : dialogsForViewer(viewer)) {
            if (d.exporter == null || d.exporter.isDone()) {
                return d;
            }
        }
        return null;
    }

    private static java.util.List<SaveAsExportDialog> dialogsForViewer(AEViewer viewer) {
        java.util.List<SaveAsExportDialog> list = new java.util.ArrayList<>();
        if (viewer == null) {
            return list;
        }
        for (Window w : Window.getWindows()) {
            if (w instanceof SaveAsExportDialog && w.isDisplayable()) {
                SaveAsExportDialog d = (SaveAsExportDialog) w;
                if (d.viewer == viewer) {
                    list.add(d);
                }
            }
        }
        return list;
    }

    private void buildUi() {
        JPanel form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(3, 3, 3, 3);
        c.anchor = GridBagConstraints.WEST;
        c.fill = GridBagConstraints.HORIZONTAL;

        int row = 0;
        c.gridx = 0;
        c.gridy = row;
        c.weightx = 0;
        form.add(new JLabel("Output file:"), c);
        c.gridx = 1;
        c.weightx = 1;
        form.add(pathField, c);
        c.gridx = 2;
        c.weightx = 0;
        JButton browse = new JButton("Browse…");
        browse.addActionListener(this::browse);
        form.add(browse, c);

        row++;
        c.gridx = 0;
        c.gridy = row;
        c.weightx = 0;
        form.add(new JLabel("Recent folder:"), c);
        c.gridx = 1;
        c.gridwidth = 2;
        c.weightx = 1;
        recentFolderCombo = new RecentFoldersJumpCombo(viewer.getRecentFiles(),
                this::parentOfPathField, this::setOutputFolder);
        recentFolderCombo.setToolTipText(
                "Jump the output file to a folder from File → recent folders");
        form.add(recentFolderCombo, c);
        c.gridwidth = 1;

        row++;
        c.gridx = 0;
        c.gridy = row;
        c.weightx = 0;
        form.add(new JLabel("Format:"), c);
        c.gridx = 1;
        c.gridwidth = 2;
        c.weightx = 1;
        formatCombo.addActionListener(e -> {
            updatePathExtension();
            updateFormatUi();
        });
        form.add(formatCombo, c);
        c.gridwidth = 1;

        row++;
        c.gridx = 0;
        c.gridy = row;
        c.gridwidth = 3;
        c.weightx = 1;
        useMarkersCb.setToolTipText("<html>Checked: export only the IN–OUT interval "
                + "(unset IN = file start, unset OUT = EOF).<br>"
                + "Unchecked: export the entire recording, ignoring markers.<br>"
                + "Multi-camera AEDAT-4: IN/OUT is this viewer's event range. "
                + "Other cameras keep packets that overlap that time.</html>");
        applyFiltersCb.setToolTipText("<html>Checked: run the current EventFilter chain before writing "
                + "(same as filtered re-recording).<br>"
                + "Unchecked: write the recording as stored (AEDAT-4 copies EVTS/FRME/IMUS "
                + "packets in file order).<br>"
                + "A multi-camera AEDAT-4 keeps every camera. Each open viewer's chain "
                + "runs on that camera; a camera with no viewer is copied as stored.<br>"
                + "AEDAT-4 Save As is the preferred way to clip or filter a recording; "
                + "the recording button still re-records at playback pace.</html>");
        applyFiltersCb.addItemListener(e -> updateFilterSummary());
        JPanel markerRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 16, 0));
        markerRow.setOpaque(false);
        markerRow.add(useMarkersCb);
        markerRow.add(applyFiltersCb);
        form.add(markerRow, c);
        c.gridwidth = 1;

        row++;
        c.gridy = row;
        c.gridwidth = 3;
        c.weightx = 1;
        filterSummaryLabel.setVerticalAlignment(JLabel.TOP);
        openFiltersButton.setToolTipText("Open the Filters window to enable, disable, or reorder EventFilters before saving");
        openFiltersButton.addActionListener(e -> {
            viewer.showFilters(true);
            updateFilterSummary();
        });
        filterSummaryPanel.add(filterSummaryLabel, BorderLayout.CENTER);
        filterSummaryPanel.add(openFiltersButton, BorderLayout.EAST);
        form.add(filterSummaryPanel, c);

        csvPanel = new JPanel(new GridBagLayout());
        csvPanel.setBorder(BorderFactory.createTitledBorder("CSV / text options"));
        GridBagConstraints cc = new GridBagConstraints();
        cc.anchor = GridBagConstraints.WEST;
        cc.insets = new Insets(2, 2, 2, 2);
        cc.gridx = 0;
        cc.gridy = 0;
        cc.gridwidth = 2;
        csvCommaCb.setToolTipText("<html>Checked: comma-separated CSV.<br>Unchecked: space-separated text.</html>");
        csvUsCb.setToolTipText("<html>Checked: integer timestamps in microseconds.<br>"
                + "Unchecked: float timestamps in seconds (t_us × 1e-6).</html>");
        csvSignedCb.setToolTipText("<html>Checked: polarity −1 (off) / +1 (on).<br>"
                + "Unchecked: polarity 0 (off) / 1 (on).</html>");
        csvTsLastCb.setToolTipText("<html>Checked: columns x, y, p, t.<br>Unchecked: columns t, x, y, p.</html>");
        csvSpecialCb.setToolTipText("<html>Checked: extra 0/1 column for special/external events.<br>"
                + "Unchecked: no special-event column.</html>");
        csvFlipCb.setToolTipText("<html>Checked: invert on/off polarity.<br>Unchecked: use recorded polarity.</html>");
        csvPanel.add(csvCommaCb, cc);
        cc.gridy++;
        csvPanel.add(csvUsCb, cc);
        cc.gridy++;
        csvPanel.add(csvSignedCb, cc);
        cc.gridy++;
        csvPanel.add(csvTsLastCb, cc);
        cc.gridy++;
        csvPanel.add(csvSpecialCb, cc);
        cc.gridy++;
        csvPanel.add(csvFlipCb, cc);
        cc.gridy++;
        JButton rpg = new JButton("Set to RPG format");
        rpg.setToolTipText("Space-separated t x y p with float seconds and 0/1 polarity");
        rpg.addActionListener(e -> applyRpg());
        csvPanel.add(rpg, cc);
        cc.gridy++;
        csvFormatHint.setToolTipText("Line format with current options");
        csvPanel.add(csvFormatHint, cc);
        java.awt.event.ItemListener hint = e -> updateCsvHint();
        csvCommaCb.addItemListener(hint);
        csvUsCb.addItemListener(hint);
        csvSignedCb.addItemListener(hint);
        csvTsLastCb.addItemListener(hint);
        csvSpecialCb.addItemListener(hint);
        csvFlipCb.addItemListener(hint);

        dsecPanel = new JPanel(new GridBagLayout());
        dsecPanel.setBorder(BorderFactory.createTitledBorder("DSEC HDF5"));
        GridBagConstraints dc = new GridBagConstraints();
        dc.anchor = GridBagConstraints.NORTHWEST;
        dc.fill = GridBagConstraints.HORIZONTAL;
        dc.weightx = 1;
        dc.insets = new Insets(2, 4, 2, 4);
        dc.gridx = 0;
        dc.gridy = 0;
        dsecPanel.add(htmlWrap("Cooked <code>/events/{p,t,x,y}</code>, <code>/ms_to_idx</code>, "
                + "<code>/t_offset</code>. Uncompressed (jHDF 0.12 has no gzip write). "
                + "Width/height attributes are stored."), dc);

        aedat4Panel = new JPanel(new GridBagLayout());
        aedat4Panel.setBorder(BorderFactory.createTitledBorder("AEDAT-4"));
        GridBagConstraints ac = new GridBagConstraints();
        ac.anchor = GridBagConstraints.NORTHWEST;
        ac.insets = new Insets(2, 4, 2, 4);
        ac.gridx = 0;
        ac.gridy = 0;
        ac.gridwidth = 2;
        ac.weightx = 1;
        ac.fill = GridBagConstraints.HORIZONTAL;
        aedat4Panel.add(htmlWrap("Native DV-compatible AEDAT-4 (events, frames, IMU in one file). "
                + "Scans in the background at low priority — you can keep playing or open another file. "
                + "Preferred over re-recording to clip with IN/OUT or apply EventFilters."), ac);
        ac.gridy++;
        ac.gridwidth = 1;
        ac.weightx = 0;
        ac.fill = GridBagConstraints.NONE;
        ac.anchor = GridBagConstraints.WEST;
        aedat4Panel.add(new JLabel("Compression:"), ac);
        ac.gridx = 1;
        ac.weightx = 1;
        aedat4CompressionCombo.setToolTipText("<html>DV-compatible per-packet compression.<br>"
                + "LZ4 is best for large files. HIGH modes shrink more but take longer.</html>");
        aedat4Panel.add(aedat4CompressionCombo, ac);
        ac.gridy++;
        ac.gridx = 0;
        ac.gridwidth = 2;
        lossyTimeBinsCb.addActionListener(e -> {
            boolean bins = lossyTimeBinsCb.isSelected();
            boolean aedz = formatCombo.getSelectedItem() == SaveAsOptions.Format.AEDZ;
            lossyTimeShiftSpinner.setEnabled(bins);
            lossyCollapseCb.setEnabled(bins && !aedz);
        });
        lossyRow.add(lossyTimeBinsCb);
        lossyRow.add(new JLabel("Time right shift (bits):"));
        lossyTimeShiftSpinner.setToolTipText("<html>10 drops the low 10 bits of the microsecond timestamp"
                + " (1024 µs, about 1 ms).</html>");
        lossyRow.add(lossyTimeShiftSpinner);
        lossyCollapseCb.setToolTipText("<html>One record per pixel stores an On count and an Off count"
                + " (each a byte, 0–255).<br>Playback emits that pixel's On events, then its Off events."
                + "<br>Event order inside the bin is not kept. AEDAT-4 only."
                + "<br>A pixel with more than 255 of one polarity continues in the next record.</html>");
        lossyRow.add(lossyCollapseCb);
        ac.gridwidth = 1;

        aedzPanel = new JPanel(new GridBagLayout());
        aedzPanel.setBorder(BorderFactory.createTitledBorder("AEDAT-Z"));
        GridBagConstraints zc = new GridBagConstraints();
        zc.anchor = GridBagConstraints.NORTHWEST;
        zc.fill = GridBagConstraints.HORIZONTAL;
        zc.weightx = 1;
        zc.insets = new Insets(2, 4, 2, 4);
        zc.gridx = 0;
        zc.gridy = 0;
        zc.gridwidth = 2;
        aedzPanel.add(htmlWrap("Compressed AEDAT-2 polarity (<code>.aedz</code>). "
                + "Frames and IMU are not stored in the file (HVS sidecars still apply on DAVIS). "
                + "Lossy timestamp resolution keeps every event and stores "
                + "<code>(t &gt;&gt;&gt; shift) &lt;&lt; shift</code> so existing AEDZ playback shows the coarser times."), zc);

        row++;
        c.gridy = row;
        c.gridx = 0;
        c.gridwidth = 3;
        c.weightx = 1;
        c.fill = GridBagConstraints.HORIZONTAL;
        form.add(optionsHost, c);

        hvsPanel.setBorder(BorderFactory.createTitledBorder("HVS sidecars (DAVIS / CDAVIS)"));
        GridBagConstraints hc = new GridBagConstraints();
        hc.anchor = GridBagConstraints.WEST;
        hc.insets = new Insets(2, 2, 2, 2);
        hc.gridx = 0;
        hc.gridy = 0;
        writeFramesCb.setToolTipText("<html>Checked: write compressed PNG frames to &lt;basename&gt;-frames/ "
                + "plus timestamps.txt.<br>Unchecked: skip APS frame export.</html>");
        hvsPanel.add(writeFramesCb, hc);
        hc.gridy++;
        writeImuCb.setToolTipText("<html>Checked: write IMU samples to &lt;basename&gt;-imu.csv.<br>"
                + "Unchecked: skip IMU export.</html>");
        hvsPanel.add(writeImuCb, hc);

        row++;
        c.gridy = row;
        form.add(hvsPanel, c);

        row++;
        c.gridy = row;
        progressBar.setStringPainted(true);
        form.add(progressBar, c);

        row++;
        c.gridy = row;
        form.add(statusLabel, c);

        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        startButton.addActionListener(this::startExport);
        cancelButton.addActionListener(this::cancelExport);
        closeButton.setToolTipText("Close this window.");
        closeButton.addActionListener(e -> hideOrDispose());
        buttons.add(startButton);
        buttons.add(cancelButton);
        buttons.add(closeButton);

        getContentPane().setLayout(new BorderLayout());
        getContentPane().add(form, BorderLayout.CENTER);
        getContentPane().add(buttons, BorderLayout.SOUTH);
        updateCsvHint();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowActivated(WindowEvent e) {
                bindFilterEnabledListeners();
                updateFilterSummary();
            }

            @Override
            public void windowClosing(WindowEvent e) {
                hideOrDispose();
            }

            @Override
            public void windowClosed(WindowEvent e) {
                unbindFilterEnabledListeners();
            }
        });
        addComponentListener(new ComponentAdapter() {
            @Override
            public void componentHidden(ComponentEvent e) {
                if (exporter != null && !exporter.isDone()) {
                    exporter.setProgressLogEnabled(true);
                }
            }

            @Override
            public void componentShown(ComponentEvent e) {
                if (exporter != null) {
                    exporter.setProgressLogEnabled(false);
                }
            }
        });
    }

    private void loadPrefs() {
        try {
            formatCombo.setSelectedItem(SaveAsOptions.Format.valueOf(prefs.get("format", "AEDAT4")));
        } catch (Exception e) {
            formatCombo.setSelectedItem(SaveAsOptions.Format.AEDAT4);
        }
        useMarkersCb.setSelected(prefs.getBoolean("useMarkers", true));
        applyFiltersCb.setSelected(prefs.getBoolean("applyFilters", true));
        int compression = Aedat4Compression.clamp(prefs.getInt("aedat4Compression", viewer.getAedat4Compression()));
        aedat4CompressionCombo.setSelectedIndex(compression);
        lossyTimeBinsCb.setSelected(prefs.getBoolean("lossyTimeBins", viewer.isAedat4LossyTimeBins()));
        lossyCollapseCb.setSelected(prefs.getBoolean("lossyCollapsePolarities", viewer.isAedat4LossyCollapsePolarities()));
        lossyTimeShiftSpinner.setValue(Aedat4LossyTimeBins.clampShift(
                prefs.getInt("lossyTimeShift", viewer.getAedat4LossyTimeShift())));
        lossyTimeShiftSpinner.setEnabled(lossyTimeBinsCb.isSelected());
        lossyCollapseCb.setEnabled(lossyTimeBinsCb.isSelected());
        csvCommaCb.setSelected(prefs.getBoolean("csvComma", true));
        csvUsCb.setSelected(prefs.getBoolean("csvUs", false));
        csvSignedCb.setSelected(prefs.getBoolean("csvSigned", false));
        csvTsLastCb.setSelected(prefs.getBoolean("csvTsLast", false));
        csvSpecialCb.setSelected(prefs.getBoolean("csvSpecial", false));
        csvFlipCb.setSelected(prefs.getBoolean("csvFlip", false));
        writeFramesCb.setSelected(prefs.getBoolean("writeFrames", true));
        writeImuCb.setSelected(prefs.getBoolean("writeImu", true));
        syncToOpenRecording();
    }

    /**
     * Default output path from the currently open recording (not the last export).
     */
    private void syncToOpenRecording() {
        pathField.setText(defaultOutputPath());
        if (recentFolderCombo != null) {
            recentFolderCombo.refresh();
        }
        updateHvsUi();
        bindFilterEnabledListeners();
        updateFilterSummary();
        updateWindowTitle();
    }

    private String defaultOutputPath() {
        SaveAsOptions.Format f = (SaveAsOptions.Format) formatCombo.getSelectedItem();
        String ext = f != null ? f.extension : "aedat4";
        File src = viewer.getInputFile();
        if (src == null) {
            return "jAER-export." + ext;
        }
        String base = stripExt(src.getName());
        AEChip chip = viewer.getChip();
        if (chip != null) {
            base = RecordingChipDetector.ensureChipFilenamePrefix(base, chip.getClass().getSimpleName());
        }
        File parent = src.getParentFile();
        File out = parent != null ? new File(parent, base + "-export." + ext) : new File(base + "-export." + ext);
        return out.getAbsolutePath();
    }

    private void savePrefs() {
        SaveAsOptions.Format f = (SaveAsOptions.Format) formatCombo.getSelectedItem();
        prefs.put("format", f != null ? f.name() : "AEDAT4");
        prefs.putBoolean("useMarkers", useMarkersCb.isSelected());
        prefs.putBoolean("applyFilters", applyFiltersCb.isSelected());
        prefs.putInt("aedat4Compression", aedat4CompressionCombo.getSelectedIndex());
        prefs.putBoolean("lossyTimeBins", lossyTimeBinsCb.isSelected());
        prefs.putBoolean("lossyCollapsePolarities", lossyCollapseCb.isSelected());
        prefs.putInt("lossyTimeShift", ((Number) lossyTimeShiftSpinner.getValue()).intValue());
        prefs.putBoolean("csvComma", csvCommaCb.isSelected());
        prefs.putBoolean("csvUs", csvUsCb.isSelected());
        prefs.putBoolean("csvSigned", csvSignedCb.isSelected());
        prefs.putBoolean("csvTsLast", csvTsLastCb.isSelected());
        prefs.putBoolean("csvSpecial", csvSpecialCb.isSelected());
        prefs.putBoolean("csvFlip", csvFlipCb.isSelected());
        prefs.putBoolean("writeFrames", writeFramesCb.isSelected());
        prefs.putBoolean("writeImu", writeImuCb.isSelected());
    }

    private void applyRpg() {
        csvCommaCb.setSelected(false);
        csvUsCb.setSelected(false);
        csvSignedCb.setSelected(false);
        csvTsLastCb.setSelected(false);
        csvSpecialCb.setSelected(false);
        csvFlipCb.setSelected(false);
        updateCsvHint();
    }

    private void updateCsvHint() {
        csvFormatHint.setText("Line format: " + currentFormatter().shortFormatHint());
    }

    private DavisTextEventFormatter currentFormatter() {
        return new DavisTextEventFormatter(csvCommaCb.isSelected(), csvUsCb.isSelected(),
                csvSignedCb.isSelected(), csvTsLastCb.isSelected(),
                csvSpecialCb.isSelected(), csvFlipCb.isSelected());
    }

    private void updateFormatUi() {
        SaveAsOptions.Format f = (SaveAsOptions.Format) formatCombo.getSelectedItem();
        boolean aedz = f == SaveAsOptions.Format.AEDZ;
        boolean lossyOn = lossyTimeBinsCb.isSelected();
        lossyCollapseCb.setEnabled(!aedz && lossyOn);
        lossyTimeBinsCb.setToolTipText(aedz
                ? "<html>Right-shift each polarity timestamp before AEDZ compression.<br>"
                + "Every event is still stored. Playback in current jAER shows the quantized time.<br>"
                + "10 bits is 1024 µs, about 1 ms.</html>"
                : "<html>Group polarity events that share a right-shifted timestamp, pixel, and polarity"
                + " into a count.<br>Playback expands each count into that many events at the quantized time,"
                + " in first-seen order.<br><b>jAER-only.</b> iniVation DV and older jAER cannot read these event packets."
                + "<br>Frames and IMU stay exact. Compression above still wraps the payload.</html>");
        if (lossyRow.getParent() != null) {
            lossyRow.getParent().remove(lossyRow);
        }
        JPanel card = aedat4Panel;
        if (f == SaveAsOptions.Format.CSV) {
            card = csvPanel;
        } else if (f == SaveAsOptions.Format.DSEC_H5) {
            card = dsecPanel;
        } else if (aedz) {
            card = aedzPanel;
        }
        if (f == SaveAsOptions.Format.AEDAT4 || aedz) {
            GridBagConstraints lc = new GridBagConstraints();
            lc.gridx = 0;
            lc.gridy = aedz ? 1 : 2;
            lc.gridwidth = 2;
            lc.weightx = 1;
            lc.fill = GridBagConstraints.HORIZONTAL;
            lc.anchor = GridBagConstraints.WEST;
            lc.insets = new Insets(2, 4, 2, 4);
            card.add(lossyRow, lc);
        }
        optionsHost.removeAll();
        if (card != null) {
            optionsHost.add(card, BorderLayout.CENTER);
        }
        optionsHost.revalidate();
        optionsHost.repaint();
        updateHvsUi();
        updateWindowTitle();
        packDialog();
    }

    private void updateWindowTitle() {
        SaveAsOptions.Format f = (SaveAsOptions.Format) formatCombo.getSelectedItem();
        String ext = f != null ? f.extension : "aedat4";
        String title = AEDataFile.saveRecordedDataTitle(ext);
        File src = exportSourceFile != null ? exportSourceFile : viewer.getInputFile();
        if (src != null) {
            title = title + " — " + src.getName();
        }
        setTitle(title);
    }

    private void updateHvsUi() {
        boolean hvs = viewer.getChip() instanceof DavisChip;
        SaveAsOptions.Format f = (SaveAsOptions.Format) formatCombo.getSelectedItem();
        boolean sidecars = hvs && f != SaveAsOptions.Format.AEDAT4;
        hvsPanel.setVisible(sidecars);
        writeFramesCb.setEnabled(sidecars);
        writeImuCb.setEnabled(sidecars);
        if (!hvs) {
            writeFramesCb.setSelected(false);
            writeImuCb.setSelected(false);
        }
    }

    /**
     * Show which EventFilters would run if Apply EventFilters is checked.
     * Updates immediately when {@link EventFilter#setFilterEnabled} fires
     * {@code filterEnabled}, and when this dialog is activated.
     */
    private void updateFilterSummary() {
        boolean apply = applyFiltersCb.isSelected();
        boolean wasVisible = filterSummaryPanel.isVisible();
        filterSummaryPanel.setVisible(apply);
        openFiltersButton.setEnabled(apply && (exporter == null || exporter.isDone()));
        boolean textChanged = false;
        if (apply) {
            String html = buildEnabledFiltersHtml();
            textChanged = !html.equals(filterSummaryLabel.getText());
            if (textChanged) {
                filterSummaryLabel.setText(html);
            }
        }
        if ((wasVisible != apply || textChanged) && isDisplayable()) {
            packDialog();
        }
    }

    /**
     * Listen to each top-level filter's {@code filterEnabled} so the summary
     * updates while FilterFrame and this dialog are both open.
     */
    private void bindFilterEnabledListeners() {
        unbindFilterEnabledListeners();
        FilterChain chain = viewer.getChip() != null ? viewer.getChip().getFilterChain() : null;
        if (chain == null) {
            return;
        }
        filterEnabledListenChain = chain;
        chain.getSupport().addPropertyChangeListener("filteringEnabled", this);
        for (EventFilter2D f : chain) {
            if (f == null) {
                continue;
            }
            f.getSupport().addPropertyChangeListener("filterEnabled", this);
            filterEnabledListenTargets.add(f);
        }
    }

    private void unbindFilterEnabledListeners() {
        if (filterEnabledListenChain != null) {
            filterEnabledListenChain.getSupport().removePropertyChangeListener("filteringEnabled", this);
            filterEnabledListenChain = null;
        }
        for (EventFilter2D f : filterEnabledListenTargets) {
            if (f != null) {
                f.getSupport().removePropertyChangeListener("filterEnabled", this);
            }
        }
        filterEnabledListenTargets.clear();
    }

    private String buildEnabledFiltersHtml() {
        FilterChain chain = viewer.getChip() != null ? viewer.getChip().getFilterChain() : null;
        if (chain == null) {
            return "<html>No filter chain on this chip.";
        }
        return chain.enabledFiltersConfirmationHtml("Export");
    }

    private static JLabel htmlWrap(String htmlInner) {
        JLabel l = new JLabel(htmlWrapText(htmlInner));
        l.setVerticalAlignment(SwingConstants.TOP);
        return l;
    }

    private static String htmlWrapText(String htmlInner) {
        return "<html><body width='" + HTML_BODY_WIDTH + "'>" + htmlInner + "</body></html>";
    }

    /** Pack to content, then cap width so the dialog does not grow with long paths. */
    private void packDialog() {
        pack();
        Dimension s = getSize();
        if (s.width > DIALOG_MAX_WIDTH) {
            setSize(DIALOG_MAX_WIDTH, s.height);
        }
    }

    private void updatePathExtension() {
        SaveAsOptions.Format f = (SaveAsOptions.Format) formatCombo.getSelectedItem();
        if (f == null) {
            return;
        }
        String path = pathField.getText().trim();
        if (path.isEmpty()) {
            return;
        }
        File next = SaveAsOptions.ensureFormatExtension(new File(path), f);
        pathField.setText(next.getPath());
    }

    private static String stripExt(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private File parentOfPathField() {
        String path = pathField.getText().trim();
        if (path.isEmpty()) {
            return null;
        }
        File parent = new File(path).getParentFile();
        return parent != null ? parent : null;
    }

    /** Keep the current basename and move it into {@code folder}. */
    private void setOutputFolder(File folder) {
        if (folder == null || !FileAccessTimeout.isDirectory(folder)) {
            return;
        }
        File current = new File(pathField.getText().trim());
        String name = current.getName();
        if (name == null || name.isEmpty()) {
            SaveAsOptions.Format f = (SaveAsOptions.Format) formatCombo.getSelectedItem();
            name = "jAER-export." + (f != null ? f.extension : "aedat4");
        }
        pathField.setText(new File(folder, name).getAbsolutePath());
        updatePathExtension();
        if (recentFolderCombo != null) {
            recentFolderCombo.syncSelection(folder);
        }
    }

    private void browse(ActionEvent e) {
        SaveAsOptions.Format f = (SaveAsOptions.Format) formatCombo.getSelectedItem();
        File current = new File(pathField.getText().trim());
        JFileChooser chooser = new JFileChooser();
        File parent = current.getParentFile();
        if (parent != null && FileAccessTimeout.isDirectory(parent)) {
            chooser.setCurrentDirectory(parent);
        }
        if (f == SaveAsOptions.Format.AEDAT4) {
            chooser.setFileFilter(new FileNameExtensionFilter("AEDAT-4 (*.aedat4)", "aedat4"));
        } else if (f == SaveAsOptions.Format.AEDZ) {
            chooser.setFileFilter(new FileNameExtensionFilter("AEDAT-Z (*.aedz)", "aedz"));
        } else if (f == SaveAsOptions.Format.DSEC_H5) {
            chooser.setFileFilter(new FileNameExtensionFilter("DSEC HDF5 (*.h5, *.hdf5)", "h5", "hdf5"));
        } else {
            chooser.setFileFilter(new FileNameExtensionFilter("CSV / text (*.csv, *.txt)", "csv", "txt"));
        }
        chooser.setSelectedFile(current);
        chooser.setDialogType(JFileChooser.SAVE_DIALOG);
        RecentFiles recent = viewer.getRecentFiles();
        if (recent != null) {
            final String proposedName = current.getName();
            chooser.setAccessory(new RecentFoldersComboAccessory(recent, chooser, () -> {
                File dir = chooser.getCurrentDirectory();
                if (dir != null && proposedName != null && !proposedName.isEmpty()) {
                    chooser.setSelectedFile(new File(dir, proposedName));
                }
            }));
        }
        if (chooser.showSaveDialog(this) == JFileChooser.APPROVE_OPTION) {
            File chosen = SaveAsOptions.ensureFormatExtension(chooser.getSelectedFile(), f);
            File playing = playingRecordingFor(chosen);
            if (playing != null) {
                warnCannotOverwritePlaying(playing);
                return;
            }
            pathField.setText(chosen.getAbsolutePath());
            if (recentFolderCombo != null) {
                recentFolderCombo.refresh();
            }
        }
    }

    private void startExport(ActionEvent e) {
        if (viewer.getPlayMode() != PlayMode.PLAYBACK) {
            JOptionPane.showMessageDialog(this, "Save As is only available during playback.",
                    "Save As", JOptionPane.WARNING_MESSAGE);
            return;
        }
        String path = pathField.getText().trim();
        if (path.isEmpty()) {
            JOptionPane.showMessageDialog(this, "Choose an output file path.", "Save As", JOptionPane.WARNING_MESSAGE);
            return;
        }
        SaveAsOptions.Format format = (SaveAsOptions.Format) formatCombo.getSelectedItem();
        File out = SaveAsOptions.ensureFormatExtension(new File(path), format);
        pathField.setText(out.getPath());
        File parent = out.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            JOptionPane.showMessageDialog(this, "Could not create folder " + parent, "Save As", JOptionPane.WARNING_MESSAGE);
            return;
        }
        File playing = playingRecordingFor(out);
        if (playing != null) {
            warnCannotOverwritePlaying(playing);
            return;
        }
        if (out.exists()) {
            int r = JOptionPane.showConfirmDialog(this, "Overwrite " + out + "?", "Save As", JOptionPane.OK_CANCEL_OPTION);
            if (r != JOptionPane.OK_OPTION) {
                return;
            }
        }
        if (outputPathInUse(out)) {
            JOptionPane.showMessageDialog(this,
                    "Another Save As is already writing " + out.getName() + ".",
                    "Save As", JOptionPane.WARNING_MESSAGE);
            return;
        }
        savePrefs();
        SaveAsOptions opt = new SaveAsOptions();
        opt.outputFile = out;
        opt.format = format != null ? format : SaveAsOptions.Format.AEDAT4;
        opt.useInOutMarkers = useMarkersCb.isSelected();
        opt.applyEventFilters = applyFiltersCb.isSelected();
        opt.aedat4Compression = Aedat4Compression.clamp(aedat4CompressionCombo.getSelectedIndex());
        opt.lossyTimeBins = lossyTimeBinsCb.isSelected() && format != SaveAsOptions.Format.CSV
                && format != SaveAsOptions.Format.DSEC_H5;
        opt.lossyTimeShift = Aedat4LossyTimeBins.clampShift(((Number) lossyTimeShiftSpinner.getValue()).intValue());
        opt.lossyCollapsePolarities = format == SaveAsOptions.Format.AEDAT4
                && lossyTimeBinsCb.isSelected() && lossyCollapseCb.isSelected();
        opt.csvFormatter = currentFormatter();
        boolean hvs = viewer.getChip() instanceof DavisChip;
        boolean sidecars = hvs && opt.format != SaveAsOptions.Format.AEDAT4;
        opt.writeFrames = sidecars && writeFramesCb.isSelected();
        opt.writeImu = sidecars && writeImuCb.isSelected();
        AEChip chip = viewer.getChip();
        opt.sensorWidth = chip != null ? chip.getSizeX() : 0;
        opt.sensorHeight = chip != null ? chip.getSizeY() : 0;
        if (!capturePlaybackSnapshot(opt, chip)) {
            return;
        }
        exporter = new SaveAsExporter(opt);
        exporter.addPropertyChangeListener(this);
        updateRecordingUi(true);
        statusLabel.setText("Starting…");
        progressBar.setIndeterminate(true);
        progressBar.setString("");
        applyTaskbarProgress(0, Taskbar.State.INDETERMINATE);
        exporter.execute();
    }

    /**
     * Snapshot the open recording so export does not share playback's stream.
     * After this, the user can keep playing or open another file.
     */
    private boolean capturePlaybackSnapshot(SaveAsOptions opt, AEChip chip) {
        if (chip == null) {
            JOptionPane.showMessageDialog(this, "No AEChip is set.", "Save As", JOptionPane.WARNING_MESSAGE);
            return false;
        }
        AEFileInputStreamInterface stream = viewer.getAeFileInputStream();
        if (stream == null) {
            JOptionPane.showMessageDialog(this, "No playback file is open.", "Save As", JOptionPane.WARNING_MESSAGE);
            return false;
        }
        File src = stream.getFile();
        if (src == null || !src.isFile()) {
            JOptionPane.showMessageDialog(this, "Playback has no source file on disk.", "Save As", JOptionPane.WARNING_MESSAGE);
            return false;
        }
        opt.sourceFile = src;
        opt.sourceFileBytes = src.length();
        opt.sourceFileInfo = SaveAsExporter.snapshotSourceFileInfo(stream);
        opt.chipClass = chip.getClass();
        FilterChain chain = chip.getFilterChain();
        opt.filterChainGloballyEnabled = chain == null || chain.isFilteringEnabled();
        opt.enabledFilterClassNames = new java.util.ArrayList<>();
        if (chain != null) {
            for (EventFilter2D f : chain) {
                if (f != null && f.isFilterEnabled()) {
                    opt.enabledFilterClassNames.add(f.getClass().getName());
                }
            }
        }
        opt.rangeStart = 0;
        long size = stream.size();
        opt.rangeEnd = size > 0 ? size : Long.MAX_VALUE;
        if (opt.useInOutMarkers) {
            if (stream.isMarkInSet()) {
                opt.rangeStart = stream.getMarkInPosition();
            }
            if (stream.isMarkOutSet()) {
                opt.rangeEnd = stream.getMarkOutPosition();
            }
        }
        if (stream instanceof Aedat4FileInputStream aedat4) {
            opt.aedat4EventStreamId = aedat4.getEventStreamId();
        }
        exportSourceFile = src;
        if (opt.format == SaveAsOptions.Format.AEDAT4) {
            opt.cameraStreams = snapshotCameraStreams(src, stream);
        }
        updateWindowTitle();
        return true;
    }

    /**
     * Cameras in a jAER muxed AEDAT-4, or null when Save As should write only
     * the open stream (one camera, or stream ids that are not 0, 3, 6, …).
     */
    private java.util.ArrayList<SaveAsOptions.CameraStream> snapshotCameraStreams(
            File src, AEFileInputStreamInterface stream) {
        if (!(stream instanceof Aedat4FileInputStream)) {
            return null;
        }
        java.util.List<RecordingChipDetector.StreamHint> events;
        try {
            events = RecordingChipDetector.listAedat4EventStreams(src);
        } catch (RuntimeException ex) {
            log.log(java.util.logging.Level.WARNING, "Save As could not list AEDAT-4 cameras", ex);
            return null;
        }
        if (events.size() < 2) {
            return null;
        }
        java.util.List<Class<? extends AEChip>> loaded = loadedChipClasses();
        java.util.ArrayList<SaveAsOptions.CameraStream> cameras = new java.util.ArrayList<>(events.size());
        for (RecordingChipDetector.StreamHint hint : events) {
            SaveAsOptions.CameraStream cam = new SaveAsOptions.CameraStream();
            cam.eventStreamId = hint.streamId;
            cam.source = hint.source != null ? hint.source : "";
            AEViewer bound = viewerForStream(src, hint.streamId);
            AEChip boundChip = bound != null ? bound.getChip() : null;
            if (boundChip != null) {
                cam.chipClass = boundChip.getClass();
            } else {
                cam.chipClass = RecordingChipDetector.resolve(hint.toChipHint(), loaded);
            }
            if (cam.chipClass == null) {
                JOptionPane.showMessageDialog(this,
                        "<html>This file has several cameras, but no AEChip matches "
                        + hint.displayLabel()
                        + ".<br>Save As will write only the camera open in this window.</html>",
                        "Save As", JOptionPane.WARNING_MESSAGE);
                return null;
            }
            FilterChain chain = boundChip != null ? boundChip.getFilterChain() : null;
            cam.filterChainGloballyEnabled = chain == null || chain.isFilteringEnabled();
            cam.filterThisStream = optApplyFilters() && boundChip != null && cam.filterChainGloballyEnabled;
            if (chain != null && cam.filterThisStream) {
                for (EventFilter2D f : chain) {
                    if (f != null && f.isFilterEnabled()) {
                        cam.enabledFilterClassNames.add(f.getClass().getName());
                    }
                }
            }
            cameras.add(cam);
        }
        if (!SaveAsExporter.isJaerMuxLayout(cameras)) {
            log.info("Save As: AEDAT-4 stream ids are not jAER camera slots 0, 3, 6, …; "
                    + "exporting the open camera only");
            return null;
        }
        return cameras;
    }

    private boolean optApplyFilters() {
        return applyFiltersCb.isSelected();
    }

    private java.util.List<Class<? extends AEChip>> loadedChipClasses() {
        java.util.List<Class<? extends AEChip>> out = new java.util.ArrayList<>();
        java.util.List<String> names = viewer.getChipClassNames();
        if (names == null) {
            return out;
        }
        for (String name : names) {
            try {
                Class<?> c = JaerAllowedSubclasses.load(name, AEChip.class);
                if (AEChip.class.isAssignableFrom(c)) {
                    @SuppressWarnings("unchecked")
                    Class<? extends AEChip> chipClass = (Class<? extends AEChip>) c;
                    out.add(chipClass);
                }
            } catch (ClassNotFoundException e) {
                // Menu name with no class on the classpath.
            }
        }
        return out;
    }

    /** Viewer playing {@code streamId} of {@code file}, or null. */
    private AEViewer viewerForStream(File file, int streamId) {
        if (file == null) {
            return null;
        }
        String path = file.getAbsolutePath();
        java.util.List<AEViewer> viewers = viewer.getJaerViewer() != null
                ? viewer.getJaerViewer().getViewers()
                : java.util.List.of(viewer);
        for (AEViewer v : viewers) {
            if (v == null || v.getPlayMode() != PlayMode.PLAYBACK) {
                continue;
            }
            AEFileInputStreamInterface s = v.getAeFileInputStream();
            if (!(s instanceof Aedat4FileInputStream a4) || a4.getFile() == null) {
                continue;
            }
            if (path.equals(a4.getFile().getAbsolutePath()) && a4.getEventStreamId() == streamId) {
                return v;
            }
        }
        return null;
    }

    private boolean outputPathInUse(File out) {
        if (out == null) {
            return false;
        }
        File abs = out.getAbsoluteFile();
        for (Window w : Window.getWindows()) {
            if (w instanceof SaveAsExportDialog d && d != this && d.isDisplayable()
                    && d.exporter != null && !d.exporter.isDone()) {
                File other = d.exporter.getOutputFile();
                if (other != null && other.getAbsoluteFile().equals(abs)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Recording currently open for playback that {@code out} would overwrite,
     * or {@code null} if the path is not a playing file.
     */
    private File playingRecordingFor(File out) {
        if (out == null) {
            return null;
        }
        File playing = playingFile(viewer);
        if (SaveAsExporter.sameRecordingPath(out, playing)) {
            return playing;
        }
        if (viewer.getJaerViewer() != null) {
            for (AEViewer other : viewer.getJaerViewer().getViewers()) {
                if (other == viewer) {
                    continue;
                }
                File otherPlaying = playingFile(other);
                if (SaveAsExporter.sameRecordingPath(out, otherPlaying)) {
                    return otherPlaying;
                }
            }
        }
        return null;
    }

    private static File playingFile(AEViewer v) {
        if (v == null || v.getPlayMode() != PlayMode.PLAYBACK) {
            return null;
        }
        AEFileInputStreamInterface s = v.getAeFileInputStream();
        if (s != null && s.getFile() != null) {
            return s.getFile();
        }
        return v.getInputFile();
    }

    private void warnCannotOverwritePlaying(File playing) {
        String name = playing != null ? playing.getName() : "this recording";
        JOptionPane.showMessageDialog(this,
                "<html>You cannot overwrite a recording that is currently playing.<br><br>"
                        + "<code>" + ShowFolderSaveConfirmation.escapeHtml(name) + "</code><br><br>"
                        + "Choose a different output file (the default name adds <code>-export</code>).",
                "Save As", JOptionPane.INFORMATION_MESSAGE);
    }

    private void hideOrDispose() {
        if (exporter != null && !exporter.isDone()) {
            setVisible(false);
            return;
        }
        dispose();
    }

    private void cancelExport(ActionEvent e) {
        if (exporter != null && !exporter.isDone()) {
            exporter.cancel(false); // do not interrupt: FileChannel would close
            statusLabel.setText("Cancelling…");
        }
    }

    private void updateRecordingUi(boolean running) {
        startButton.setEnabled(!running);
        cancelButton.setEnabled(running);
        closeButton.setText(running ? "Hide" : "Close");
        closeButton.setToolTipText(running
                ? "Hide this window. Save As keeps running in the background; Cancel stops it."
                : "Close this window.");
        formatCombo.setEnabled(!running);
        pathField.setEnabled(!running);
        if (recentFolderCombo != null) {
            recentFolderCombo.setEnabled(!running && recentFolderCombo.getItemCount() > 0);
        }
        aedat4CompressionCombo.setEnabled(!running);
        lossyTimeBinsCb.setEnabled(!running);
        lossyTimeShiftSpinner.setEnabled(!running && lossyTimeBinsCb.isSelected());
        lossyCollapseCb.setEnabled(!running && lossyTimeBinsCb.isSelected()
                && formatCombo.getSelectedItem() != SaveAsOptions.Format.AEDZ);
        applyFiltersCb.setEnabled(!running);
        useMarkersCb.setEnabled(!running);
        updateFilterSummary();
    }

    @Override
    public void dispose() {
        if (exporter == null || exporter.isDone()) {
            applyTaskbarProgress(0, Taskbar.State.OFF);
        }
        unbindFilterEnabledListeners();
        super.dispose();
    }

    @Override
    public void propertyChange(PropertyChangeEvent evt) {
        if ("filterEnabled".equals(evt.getPropertyName())
                || "filteringEnabled".equals(evt.getPropertyName())) {
            if (SwingUtilities.isEventDispatchThread()) {
                updateFilterSummary();
            } else {
                SwingUtilities.invokeLater(this::updateFilterSummary);
            }
            return;
        }
        if ("progress".equals(evt.getPropertyName())) {
            if (progressBar.isIndeterminate()) {
                return;
            }
            progressBar.setIndeterminate(false);
            progressBar.setString(null);
            int pct = (Integer) evt.getNewValue();
            progressBar.setValue(pct);
            applyTaskbarProgress(pct, Taskbar.State.NORMAL);
        } else if (SaveAsExporter.PROP_INDETERMINATE.equals(evt.getPropertyName())) {
            boolean on = Boolean.TRUE.equals(evt.getNewValue());
            progressBar.setIndeterminate(on);
            progressBar.setString(on ? "" : null);
            applyTaskbarProgress(progressBar.getValue(), on ? Taskbar.State.INDETERMINATE : Taskbar.State.NORMAL);
        } else if (SaveAsExporter.PROP_STATUS.equals(evt.getPropertyName())) {
            statusLabel.setText(String.valueOf(evt.getNewValue()));
        } else if ("state".equals(evt.getPropertyName()) && exporter != null && exporter.isDone()) {
            exportSourceFile = null;
            updateWindowTitle();
            updateRecordingUi(false);
            try {
                SaveAsExporter.Result r = exporter.get();
                progressBar.setIndeterminate(false);
                progressBar.setString(null);
                progressBar.setValue(100);
                applyTaskbarProgress(100, Taskbar.State.NORMAL);
                statusLabel.setText(r.badEvents > 0
                        ? String.format("Done (skipped %,d bad events).", r.badEvents)
                        : "Done.");
                final File exported = r.outputFile;
                String after = r.outputFileInfo;
                if (r.badEvents > 0) {
                    after = (after == null ? "" : after + "\n")
                            + String.format("Skipped %,d bad events", r.badEvents);
                }
                String msg = ShowFolderSaveConfirmation.htmlSaveAsMessage(exported, after, r.sourceFileInfo);
                viewer.rememberLastSaveAs(exported, r.sourceFileInfo);
                applyTaskbarProgress(0, Taskbar.State.OFF);
                dispose();
                viewer.showSavedFileConfirmation(exported, msg);
            } catch (CancellationException | InterruptedException cancel) {
                statusLabel.setText("Cancelled.");
                progressBar.setIndeterminate(false);
                progressBar.setString(null);
                progressBar.setValue(0);
                applyTaskbarProgress(0, Taskbar.State.OFF);
            } catch (ExecutionException ex) {
                Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                if (cause instanceof CancellationException) {
                    statusLabel.setText("Cancelled.");
                    progressBar.setIndeterminate(false);
                    progressBar.setString(null);
                    progressBar.setValue(0);
                    applyTaskbarProgress(0, Taskbar.State.OFF);
                    return;
                }
                statusLabel.setText("Failed: " + cause.getMessage());
                applyTaskbarProgress(progressBar.getValue(), Taskbar.State.ERROR);
                JOptionPane.showMessageDialog(this, cause.getMessage(), "Save As failed", JOptionPane.ERROR_MESSAGE);
                applyTaskbarProgress(0, Taskbar.State.OFF);
            }
        }
    }

    /**
     * Windows-style green fill on the taskbar button (and AEViewer if this
     * window is hidden). No-op when the OS/Java {@link Taskbar} feature is missing.
     */
    private void applyTaskbarProgress(int pct, Taskbar.State state) {
        try {
            if (!Taskbar.isTaskbarSupported()) {
                return;
            }
            Taskbar tb = Taskbar.getTaskbar();
            int value = Math.max(0, Math.min(100, pct));
            boolean windowState = tb.isSupported(Taskbar.Feature.PROGRESS_STATE_WINDOW);
            boolean windowValue = tb.isSupported(Taskbar.Feature.PROGRESS_VALUE_WINDOW);
            if (windowState || windowValue) {
                Window[] targets = { this, viewer };
                for (Window w : targets) {
                    if (w == null || !w.isDisplayable()) {
                        continue;
                    }
                    if (windowState) {
                        tb.setWindowProgressState(w, state);
                    }
                    if (windowValue && (state == Taskbar.State.NORMAL || state == Taskbar.State.ERROR)) {
                        tb.setWindowProgressValue(w, value);
                    }
                }
            } else if (tb.isSupported(Taskbar.Feature.PROGRESS_VALUE)) {
                tb.setProgressValue(state == Taskbar.State.OFF ? -1 : value);
            }
        } catch (Exception e) {
            // Headless, unsupported, or a window that is not a taskbar target.
        }
    }
}
