package net.sf.jaer.graphics;

import java.awt.Component;
import java.awt.Container;
import java.awt.Cursor;
import java.awt.event.KeyAdapter;
import java.awt.event.KeyEvent;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.io.EOFException;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.ProgressMonitor;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.Timer;

import org.apache.commons.text.WordUtils;

import com.jogamp.opengl.GLException;
import java.time.ZoneId;
import java.util.logging.Level;

import net.sf.jaer.SyncPlayer;
import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.chip.EventExtractor2D;
import eu.seebetter.ini.chips.davis.DavisBaseCamera;
import net.sf.jaer.eventio.AEDataFile;
import net.sf.jaer.eventio.NonMonotonicTimeException;
import net.sf.jaer.eventprocessing.filter.AreaEventCountExposer;
import net.sf.jaer.eventio.AEFileInputStream;
import net.sf.jaer.eventio.AEFileInputStream.Marks;
import net.sf.jaer.eventio.AEFileInputStreamInterface;
import net.sf.jaer.eventio.AEInputStream;
import net.sf.jaer.eventio.PlaybackSeekAbandoned;
import net.sf.jaer.eventio.RecordingChipDetector;
import net.sf.jaer.event.PacketBundle;
import net.sf.jaer.event.TypedDataPacket;
import net.sf.jaer.eventio.aedat4.Aedat4FileInputStream;
import net.sf.jaer.eventio.ros.RosbagFileInputStream;
import net.sf.jaer.eventio.aedat4.Aedat4Lz4Rerecorder;
import net.sf.jaer.eventio.ddd.DddHdf5;
import net.sf.jaer.eventio.ddd.DddHdf5ToAedat4;
import net.sf.jaer.graphics.AEViewer.PlayMode;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;
import net.sf.jaer.util.DATFileFilter;
import net.sf.jaer.util.IndexFileFilter;
import net.sf.jaer.util.NameFilteringFileChooser;
import net.sf.jaer.util.SampleDataSupport;
import net.sf.jaer.util.ShowFolderSaveConfirmation;

/**
 * Handles file input of AEs to control the number of events/sample or period of
 * time in the sample, etc. It handles the file input stream, opening a dialog
 * box, etc. It also handles synchronization of different AEViewers as follows
 * (this refers to multiple-AEViewer time-locked playback synchronization, not
 * java object locking):
 * <p>
 * If the viewer is not synchronized, then all calls from the GUI are passed
 * directly to this instance of AEPlayer. Thus local control always happens.
 * <p>
 * If the viewer is synchronized, then all GUI calls pass instead to the
 * JAERViewer instance that contains (or started) this viewer. Then the
 * JAERViewer AEPlayer calls all the viewers to take the player action (e.g.
 * rewind, go to next slice, change direction).
 * <p>
 * Thus whichever controls the user uses to control playback, the viewers are
 * all synchronized properly without recursively. The "master" is indicated by
 * the GUI action, which routes the request either to this instance's AEPlayer
 * or to the JAERViewer AEPlayer.
 */
public class AEPlayer extends AbstractAEPlayer implements AEFileInputStreamInterface {

    JFileChooser fileChooser;

    /**
     * Make a new AEPlayer
     *
     * @param viewer the viewer who is using us.
     * @param viewer from refactoring, refers to the same viewer
     */
    public AEPlayer(AEViewer viewer) {
        super(viewer);
    }

    private boolean isSyncEnabled() {
        return viewer.getJaerViewer().isSyncEnabled();
    }

    @Override
    public boolean isChoosingFile() {
        return (fileChooser != null) && fileChooser.isVisible();
    }

    /**
     * Called when user asks to open data file file dialog.
     */
    @Override
    public void openAEInputFileDialog() {
//        try{Thread.currentThread().sleep(200);}catch(InterruptedException e){}
        fileChooser = new NameFilteringFileChooser();
        ChipDataFilePreview preview = new ChipDataFilePreview(fileChooser, viewer.getChip());
        // from book swing hacks
        new FileDeleter(fileChooser, preview);
        fileChooser.addPropertyChangeListener(preview);
        fileChooser.setAccessory(preview);
        SampleDataSupport.maybeDownload(viewer, false);
        String lastFilePath = this.viewer.prefs.get("AEViewer.lastFile", "");
        // get the last folder
        viewer.lastFile = new File(lastFilePath);
        if (lastFilePath == null || lastFilePath.isBlank() || !viewer.lastFile.exists()) {
            viewer.lastFile = SampleDataSupport.defaultOpenFolder();
        }
        DATFileFilter.installOpenDialogFilters(fileChooser, null);
        fileChooser.setCurrentDirectory(viewer.lastFile);
        // sets the working directory of the chooser
//            boolean wasPaused=isPaused();
        setPaused(true);
        try {
            int retValue = fileChooser.showOpenDialog(viewer);
            if (retValue == JFileChooser.APPROVE_OPTION) {
                viewer.lastFile = fileChooser.getSelectedFile();
                final File file = viewer.lastFile;
                if (file != null) {
                    // Logs the absolute path (AEViewer.OPENING_RECORDING_LOG) and starts playback.
                    viewer.openAedatInputFile(file);
                }
            }
        } catch (GLException e) {
            log.warning(e.toString());
        } catch (IOException e) {
            log.warning(e.toString());
        } catch (InterruptedException e) {
            log.warning(e.toString());
        } finally {
            // Open used to skip this: playTimer kept extractBundle on the live chip
            // while ViewLoop.filterBundle iterated the same reused PacketBundle (CME).
            preview.shutdown();
            fileChooser = null;
//        viewer.chipCanvas.setScale(oldScale);
            // restore persistent scale so that we don't get tiny size on next startup
            setPaused(false);
        }
    }

    @Override
    public void setDoSingleStepEnabled(boolean b) {
        viewer.doSingleStepEnabled = b;
    }

    @Override
    public void doSingleStep() {
        SyncPlayer sync = activeSyncPlayer();
        if (sync != null) {
            sync.doSingleStep();
            return;
        }
        viewer.doSingleStep();
    }

    @Override
    public void jogForwards(int packets) {
        SyncPlayer sync = activeSyncPlayer();
        if (sync != null) {
            sync.jogForwards(packets);
            return;
        }
        super.jogForwards(packets);
    }

    @Override
    public void jogBackwards(int packets) {
        SyncPlayer sync = activeSyncPlayer();
        if (sync != null) {
            sync.jogBackwards(packets);
            return;
        }
        super.jogBackwards(packets);
    }

    @Override
    public long getAbsoluteStartingTimeMs() {
        return aeInputStream.getAbsoluteStartingTimeMs();
    }

    @Override
    public int getDurationUs() {
        return aeInputStream.getDurationUs();
    }

    @Override
    public int getFirstTimestamp() {
        return aeInputStream.getFirstTimestamp();
    }

    @Override
    public File getFile() {
        return aeInputStream.getFile();
    }

    @Override
    public String getFileInfo() {
        return aeInputStream == null ? "" : aeInputStream.getFileInfo();
    }

    @Override
    public int getLastTimestamp() {
        return aeInputStream.getLastTimestamp();
    }

    @Override
    public int getMostRecentTimestamp() {
        return aeInputStream.getMostRecentTimestamp();
    }

    @Override
    public void setFile(File file) {
        throw new UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }

    @Override
    public int getTimestampResetBitmask() {
        throw new UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }

    @Override
    public void setTimestampResetBitmask(int timestampResetBitmask) {
        throw new UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }

    @Override
    public void close() throws IOException {
        throw new UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }

    @Override
    public int getCurrentStartTimestamp() {
        throw new UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }

    @Override
    public void setCurrentStartTimestamp(int currentStartTimestamp) {
        throw new UnsupportedOperationException("Not supported yet."); //To change body of generated methods, choose Tools | Templates.
    }

    @Override
    public ZoneId getZoneId() {
        if (aeInputStream != null) {
            return aeInputStream.getZoneId();
        } else {
            return ZoneId.systemDefault();
        }
    }

    @Override
    public boolean jumpToNextMarker() {
        SyncPlayer sync = activeSyncPlayer();
        if (sync != null) {
            return sync.jumpGroupToNextMarker(viewer);
        }
        if (aeInputStream != null) {
            return aeInputStream.jumpToNextMarker();
        }
        return false;
    }

    @Override
    public boolean jumpToPrevMarker() {
        return jumpToPreviousMarker();
    }

    /**
     * {@code j}. The menu action calls this name. {@link #jumpToPrevMarker()} is
     * the stream interface; both must share the synchronized-group seek.
     */
    @Override
    protected boolean jumpToPreviousMarker() {
        SyncPlayer sync = activeSyncPlayer();
        if (sync != null) {
            return sync.jumpGroupToPreviousMarker(viewer);
        }
        return super.jumpToPreviousMarker();
    }

    @Override
    protected String jumpToNextActivity() {
        return jumpToActivity(true);
    }

    @Override
    protected String jumpToPreviousActivity() {
        return jumpToActivity(false);
    }

    /**
     * Forward jump target already offered. The nearest event is often a few
     * microseconds before that time; without this, Shift+K repeats the same rise.
     * Cleared on Shift+J and when the playhead moves back by more than one bin.
     */
    private long activityJumpPastUs = Long.MIN_VALUE;
    /** Wall time of the last Shift+J that sought. 0 means none yet. */
    private long lastActivityJumpBackMs;

    /**
     * Shift+K / Shift+J. Synchronized playback seeks every camera to the nearest
     * rise on any sparkline. A single file uses its own trace.
     */
    private String jumpToActivity(boolean forward) {
        if (aeInputStream == null) {
            return "No file is playing";
        }
        SyncPlayer sync = activeSyncPlayer();
        if (sync != null) {
            return sync.jumpGroupToActivity(viewer, forward);
        }
        float threshold = viewer == null ? ActivityJump.THRESHOLD_DEFAULT : viewer.getActivityJumpThreshold();
        float[] rates = viewer != null ? viewer.sparklineRates(aeInputStream)
                : aeInputStream.getLogRelativeEventRateByTime();
        if (rates == null) {
            return "No event-rate sparkline";
        }
        long durationUs = aeInputStream.getDurationUsLong();
        long fromUs = aeInputStream.getPositionTimestampUs();
        int backSteps = 1;
        if (!forward) {
            activityJumpPastUs = Long.MIN_VALUE;
            if (ActivityJump.repeatJumpBack(lastActivityJumpBackMs)) {
                backSteps = 2;
            }
        } else {
            fromUs = activitySearchFrom(fromUs, durationUs, rates.length);
            lastActivityJumpBackMs = 0L;
        }
        long leadUs = ActivityOnset.leadUs(getPlaybackMode() == PlaybackMode.FixedTimeSlice, getTimesliceUs());
        Long landing = ActivityJump.seekUs(rates, aeInputStream.getFirstTimestampUs(),
                durationUs, fromUs, threshold, forward, backSteps,
                (riseBin, coarseUs) -> aeInputStream.refineActivityLanding(riseBin, threshold, coarseUs, leadUs));
        if (landing == null) {
            return ActivityJump.noneMessage(forward, threshold);
        }
        if (forward) {
            activityJumpPastUs = landing;
        } else {
            lastActivityJumpBackMs = System.currentTimeMillis();
        }
        boolean paused = viewer != null && viewer.isPaused();
        seekToTimestampUs(landing, true);
        if (paused) {
            viewer.doSingleStep();
        }
        return ActivityJump.formatAt(landing, aeInputStream.getFirstTimestampUs());
    }

    private long activitySearchFrom(long fromUs, long durationUs, int nBins) {
        long binUs = nBins > 0 && durationUs > 0L ? Math.max(1L, durationUs / nBins) : 1L;
        if (activityJumpPastUs != Long.MIN_VALUE && fromUs + binUs < activityJumpPastUs) {
            activityJumpPastUs = Long.MIN_VALUE;
        }
        if (activityJumpPastUs > fromUs) {
            return activityJumpPastUs;
        }
        return fromUs;
    }

    public class FileDeleter extends KeyAdapter implements PropertyChangeListener {

        private JFileChooser chooser;
        private ChipDataFilePreview preview;
        File file = null;

        /**
         * adds a key-released listener on the JFileChooser FilePane inner
         * classes so that user can use Delete key to delete the file that is
         * presently being shown in the preview window
         *
         * @param chooser the chooser
         * @param preview the data file preview
         */
        public FileDeleter(JFileChooser chooser, ChipDataFilePreview preview) {
            super();
            this.chooser = chooser;
            this.preview = preview;
            chooser.addPropertyChangeListener(JFileChooser.SELECTED_FILE_CHANGED_PROPERTY, this);
            Component comp = addDeleteListener(chooser);
        }

        /**
         * is called when the file selection is changed. Bound to the
         * SELECTED_FILE_CHANGED_PROPERTY.
         */
        @Override
        public void propertyChange(PropertyChangeEvent evt) {
            // comes from chooser when new file is selected
            if (evt.getNewValue() instanceof File) {
                file = (File) evt.getNewValue();
            } else {
                file = null;
            }
        }

        private Component addDeleteListener(Component comp) {
//            System.out.println("");
//            System.out.println("comp="+comp);
//            if (comp.getClass() == sun.swing.FilePane.class) return comp;
            if (comp instanceof javax.swing.text.JTextComponent
                    || comp instanceof javax.swing.AbstractButton) {
                return null;
            }
            if (comp instanceof Container) {
//                System.out.println(comp+"\n");
//                comp.addMouseListener(new MouseAdapter(){
//                    public void mouseEntered(MouseEvent e){
//                        System.out.println("mouse entered: "+e);
//                    }
//                });
                // if this is a known filepane class, then add a key listener for deleting log files.
                // may need to remove this in future release of java and
                //find a portable way to detect we are in the FilePane
//                    if(comp.getClass().getEnclosingClass()==sun.swing.FilePane.class) {
//                        System.out.println("******adding keyListener to "+comp);
                comp.addKeyListener(new KeyAdapter() {
                    @Override
                    public void keyReleased(KeyEvent e) {
                        if (e.getKeyCode() == KeyEvent.VK_DELETE) {
//                                    System.out.println("delete key typed from "+e.getSource());
                            deleteFile();
                        }
                    }
                });
//                    }
                Component[] components = ((Container) comp).getComponents();
                for (Component component : components) {
                    Component child = addDeleteListener(component);
                    if (child != null) {
                        return child;
                    }
                }
            }
            return null;
        }

        void deleteFile() {
            if (file == null) {
                return;
            }
            log.fine("trying to delete file " + file);
            preview.deleteCurrentFile();
        }
    }

    /**
     * Starts playback on the data file. If the file is an index file, the
     * JAERViewer is called to start playback of the set of data files. Fires a
     * property change event "fileopen", after playMode is changed to PLAYBACK.
     * After chip-compat and convert/rerecord prompts succeed, the original
     * {@code file} is added to File → recent files (needed for launch and
     * double-click, which skip {@link AEViewer#openAedatInputFile}).
     *
     * @param file the File to play.
     */
    @Override
    public synchronized void startPlayback(final File file) throws IOException, InterruptedException {
        if (file != null && RecordingChipDetector.isExternalVideoFile(file) && file.isFile()) {
            rememberInRecentFiles(file);
            if (!ShowFolderSaveConfirmation.openWithDesktop(file)) {
                JOptionPane.showMessageDialog(viewer,
                        WordUtils.wrap("Could not open " + file.getName() + " with the system video player.", 80),
                        "Open video", JOptionPane.WARNING_MESSAGE);
            }
            return;
        }
        if (aeInputStream != null) {
            try {
                aeInputStream.close();
            } catch (IOException e) {
                log.warning(String.format("Could not close existing file: %s", e.toString()));
            }
        }
        // Drop leftover IN/OUT slider labels from the previous file immediately;
        // restored marks for *this* file are applied after the stream is open.
        clearPlayerControlMarks();
        log.fine("starting playback with file=" + (file == null ? "null" : file.getAbsolutePath()));
        clearIgnoreRecordingToggleKey();
        inputFile = file;
        if ((file == null) || !file.isFile()) {
            throw new FileNotFoundException("file not found: " + file);
        }
        if (RecordingVcrSession.isManifest(file)) {
            JOptionPane.showMessageDialog(viewer,
                    "<html><code>vcr-session.txt</code> is the VCR folder manifest, not a recording.<br>"
                    + "Open a cassette <code>.aedat4</code>, or use File → Merge VCR deck…</html>",
                    "VCR session", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        // Stop ViewLoop from opening USB / flipping to LIVE before any AEChip switch.
        // Chip switch may close a live interface; doing that while ViewLoop is in LIVE hangs
        // (seen with NRV plugged in). Known race: ViewLoop openAEMonitor() can set LIVE.
        viewer.beginFilePlaybackOpen();
        setPaused(true);
        // Extra windows construct the chip on a later EDT turn; do that now so
        // we never sleep on the EDT waiting for getChip() (that blocks finishLivePath).
        viewer.ensureLivePathFinished();
        // Filename / header / multi-stream check (may switch AEChip or cancel).
        if (!viewer.ensureChipCompatibleWithRecording(file)) {
            viewer.endFilePlaybackOpen();
            setPaused(false);
            return;
        }
        final DddHdf5.OpenPlan dddPlan = viewer.offerDddHdf5Convert(file);
        if (dddPlan == null || dddPlan.fileToOpen == null) {
            viewer.endFilePlaybackOpen();
            viewer.setPaused(false);
            viewer.clearPendingExtraAedat4Streams();
            return;
        }
        File afterDdd = dddPlan.fileToOpen;
        // Dependent-block LZ4 DV files: offer sibling *-rerecord.aedat4 for fast playback.
        final Aedat4Lz4Rerecorder.OpenPlan lz4Plan = viewer.offerAedat4Lz4Rerecord(afterDdd);
        if (lz4Plan == null || lz4Plan.fileToOpen == null) {
            viewer.endFilePlaybackOpen();
            viewer.setPaused(false);
            viewer.clearPendingExtraAedat4Streams();
            return;
        }
        final File playFile = lz4Plan.fileToOpen;
        final File rerecordFrom = lz4Plan.rerecordFrom;
        final File dddConvertFrom = dddPlan.convertFrom;
        inputFile = playFile;
        // File>Open / drag-drop already add before calling here; launch and
        // double-click (install4j / SyncPlayer) do not. addFile is idempotent.
        rememberInRecentFiles(file);
        if (viewer.consumeSkipOriginAedat4Open()) {
            viewer.spawnPendingExtraAedat4Streams(playFile);
            viewer.endFilePlaybackOpen();
            setPaused(false);
            return;
        }
        // idea is that we set open the file and set playback mode and the ViewLoop.run
        // loop will then render from the file.
        String ext = "." + IndexFileFilter.getExtension(playFile); // TODO change to use of a new static method in AEDataFile for determining file type
        if (ext.equals(AEDataFile.INDEX_FILE_EXTENSION) || ext.equals(AEDataFile.OLD_INDEX_FILE_EXTENSION)) {
            try {
                if (viewer.getJaerViewer() != null) {
                    viewer.getJaerViewer().getSyncPlayer().startPlayback(playFile);
                }
            } finally {
                viewer.endFilePlaybackOpen();
                setPaused(false);
            }
            return;
        }

        if (viewer.getChip() == null) {
            viewer.endFilePlaybackOpen();
            setPaused(false);
            throw new IOException("chip is not set in AEViewer so we cannot construct the file input stream for it");
        }
        final ProgressMonitor progressMonitor = new ProgressMonitor(viewer, "Opening " + playFile,
                dddConvertFrom != null ? "Converting DDD HDF5 to AEDAT-4"
                        : (rerecordFrom != null ? "Re-recording LZ4 for faster playback" : "Generating or loading cache of events"),
                0, 100);
        progressMonitor.setMillisToPopup(300);
        progressMonitor.setMillisToDecideToPopup(300);
        final Timer[] cancelPollRef = new Timer[1];
        final SwingWorker<AEFileInputStreamInterface, Void> worker = new SwingWorker<AEFileInputStreamInterface, Void>() {
            volatile Throwable exception = null;

            @Override
            protected AEFileInputStreamInterface doInBackground() throws Exception {
                AEFileInputStreamInterface stream = null;
                try {
                    log.fine("startPlayback.doInBackground begin file=" + playFile.getName()
                            + " chip=" + viewer.getChip().getClass().getSimpleName()
                            + " thread=" + Thread.currentThread().getName());
                    setPaused(true);
                    log.fine("paused=true");
                    // Do not set WAIT_CURSOR for the whole open — ProgressMonitor is enough.
                    // A stuck wait cursor was left behind when open hung or cancel raced.
                    progressMonitor.setProgress(0);
                    if (dddConvertFrom != null) {
                        progressMonitor.setNote("Converting DDD17/DDD20 HDF5 to AEDAT-4…");
                        try {
                            DddHdf5ToAedat4.convert(dddConvertFrom, playFile, viewer.getChip(), progressMonitor);
                        } catch (InterruptedException ie) {
                            log.info("DDD HDF5 convert canceled: " + dddConvertFrom.getName());
                            return null;
                        } catch (Exception e) {
                            exception = e;
                            log.warning("DDD HDF5 convert failed: " + e);
                            e.printStackTrace();
                            return null;
                        }
                        if (isCancelled() || progressMonitor.isCanceled()) {
                            log.info("File open canceled after DDD convert: " + playFile.getName());
                            return null;
                        }
                    }
                    if (rerecordFrom != null) {
                        progressMonitor.setNote("Re-recording LZ4 (independent blocks)…");
                        try {
                            Aedat4Lz4Rerecorder.rerecord(rerecordFrom, playFile, progressMonitor);
                        } catch (InterruptedException ie) {
                            log.info("AEDAT-4 LZ4 re-record canceled: " + rerecordFrom.getName());
                            return null;
                        } catch (Exception e) {
                            exception = e;
                            log.warning("AEDAT-4 LZ4 re-record failed: " + e);
                            e.printStackTrace();
                            return null;
                        }
                        if (isCancelled() || progressMonitor.isCanceled()) {
                            log.info("File open canceled after re-record: " + playFile.getName());
                            return null;
                        }
                    }
                    progressMonitor.setNote("Opening " + playFile.getName());
                    try {
                        log.fine("constuctFileInputStream calling");
                        stream = viewer.getChip().constuctFileInputStream(playFile, progressMonitor);
                        log.fine("constuctFileInputStream returned " + (stream == null ? "null" : stream.getClass().getSimpleName()));
                    } catch (Exception e) {
                        if (progressMonitor.isCanceled() || Thread.currentThread().isInterrupted()
                                || (e.getMessage() != null && e.getMessage().toLowerCase().contains("cancel"))) {
                            log.info("File open canceled: " + playFile.getName());
                            return null;
                        }
                        exception = e;
                        log.log(Level.WARNING, "Could not construct input stream: " + playFile.getName(), e);
                        return null;
                    } catch (OutOfMemoryError oom) {
                        exception = oom;
                        log.log(Level.WARNING, "Out of memory opening " + playFile.getName(), oom);
                        return null;
                    }
                    if (isCancelled() || progressMonitor.isCanceled()) {
                        log.info("File open canceled after construct: " + playFile.getName());
                        if (stream != null) {
                            try {
                                stream.close();
                            } catch (IOException ignore) {
                            }
                        }
                        return null;
                    }
                    // Configure stream only on this worker thread; UI updates run in done() on EDT.
                    log.fine("configuring stream on worker thread");
                    stream.setFile(playFile);
                    stream.marksInitialize();
                    log.fine("marksInitialize done (" + stream.getClass().getSimpleName() + ")");
                    stream.setRepeat(isRepeat());
                    stream.setNonMonotonicTimeExceptionsChecked(viewer.getCheckNonMonotonicTimeExceptionsEnabledCheckBoxMenuItem().isSelected());
                    stream.setTimestampResetBitmask(viewer.getAeFileInputStreamTimestampResetBitmask());
                    stream.getSupport().addPropertyChangeListener(viewer);
                    log.fine("stream listeners attached");
                    if ((viewer.getJaerViewer() != null) && (viewer.getJaerViewer().getViewers().size() > 1)) {
                        try {
                            log.fine("multi-viewer rewind");
                            stream.rewind();
                        } catch (IOException e) {
                            e.printStackTrace();
                        }
                    }
                    log.fine("doInBackground returning stream ok");
                    return stream;
                } catch (Exception e) {
                    exception = e;
                    log.log(Level.WARNING, "AEPlayer.startPlayback background failed: " + playFile.getName(), e);
                    if (stream != null) {
                        try {
                            stream.close();
                        } catch (IOException ignore) {
                        }
                    }
                    return null;
                } catch (OutOfMemoryError oom) {
                    exception = oom;
                    log.log(Level.WARNING, "Out of memory opening " + playFile.getName(), oom);
                    if (stream != null) {
                        try {
                            stream.close();
                        } catch (IOException ignore) {
                        }
                    }
                    return null;
                }
            }

            @Override
            protected void done() {
                log.fine("startPlayback.done() begin EDT=" + SwingUtilities.isEventDispatchThread()
                        + " cancelled=" + isCancelled()
                        + " monitorCancelled=" + progressMonitor.isCanceled());
                try {
                    AEFileInputStreamInterface stream = null;
                    try {
                        log.fine("done(): worker.get()");
                        stream = isCancelled() ? null : get();
                        log.fine("done(): get() -> " + (stream == null ? "null" : stream.getClass().getSimpleName()));
                    } catch (Exception e) {
                        log.log(Level.WARNING, "AEPlayer.startPlayback failed: " + playFile.getName(), e);
                        if (exception == null) {
                            exception = e.getCause() != null ? e.getCause() : e;
                        }
                    }
                    if (exception != null) {
                        JOptionPane.showMessageDialog(
                                viewer != null ? viewer : null,
                                WordUtils.wrap("in AEPlayer.startPlayback(), caught " + exception, 80),
                                "AEPlayer Exception",
                                JOptionPane.ERROR_MESSAGE);
                    }
                    if (stream == null || isCancelled() || progressMonitor.isCanceled()) {
                        viewer.clearPendingExtraAedat4Streams();
                        log.fine("done(): aborting open (null stream or cancel)");
                        if (stream != null) {
                            try {
                                stream.close();
                            } catch (IOException ignore) {
                            }
                        }
                        aeInputStream = null;
                        // beginFilePlaybackOpen() forced PLAYBACK before the stream existed;
                        // leave WAITING so ViewLoop does not call getNextPacket() on a null stream.
                        if (viewer.getPlayMode() == AEViewer.PlayMode.PLAYBACK) {
                            viewer.setPlayMode(AEViewer.PlayMode.WAITING);
                        }
                        viewer.endFilePlaybackOpen();
                        viewer.setPaused(false);
                        if (isCancelled() || progressMonitor.isCanceled()) {
                            log.info("Playback open canceled for " + playFile.getName());
                        } else if (rerecordFrom != null) {
                            log.info("Playback open aborted (re-record/open failed) for "
                                    + rerecordFrom.getName());
                        } else {
                            log.info("Playback open aborted for " + playFile.getName());
                        }
                        return;
                    }
                    aeInputStream = stream;
                    resetViewHistoryOrigin();
                    if (stream instanceof Aedat4FileInputStream a4 && !a4.hasEventPackets()) {
                        if (isFlexTimeEnabled() || isAreaEventCountEnabled()) {
                            setFixedTimesliceEnabled();
                        }
                        log.info("Frame/IMU-only AEDAT-4: CountDuration slicing (ConstantCount/AreaEventCount disabled)");
                    }
                    // Close progress before setPlayMode — dialog/EDT must not contend with ViewLoop locks.
                    try {
                        progressMonitor.setProgress(100);
                    } catch (Exception ignore) {
                    }
                    progressMonitor.close();
                    log.info("AEDAT-4 open: EDT setup begin (setPlayMode PLAYBACK)");
                    log.fine("done(): setPlayMode(PLAYBACK)");
                    viewer.setPlayMode(AEViewer.PlayMode.PLAYBACK);
                    log.info("AEDAT-4 open: setPlayMode(PLAYBACK) returned");
                    log.fine("done(): addMeToPropertyChangeListeners");
                    viewer.getPlayerControls().addMeToPropertyChangeListeners(aeInputStream);
                    log.fine("done(): setPlaybackControlsEnabledState");
                    viewer.setPlaybackControlsEnabledState(true);
                    log.fine("done(): fixRecordingControls");
                    viewer.fixRecordingControls();
                    if (viewer.getChip() instanceof eu.seebetter.ini.chips.davis.DavisBaseCamera davis) {
                        davis.enableDisplayForOpenRecording(aeInputStream);
                    }
                    try {
                        log.fine("done(): renderer.resetFrame");
                        viewer.getChip().getRenderer().resetFrame(0);
                    } catch (Exception e) {
                        log.warning("tried to reset renderer but caught " + e);
                    }
                    log.fine("done(): applying restored marks to player controls");
                    applyRestoredMarksToPlayerControls(aeInputStream);
                    viewer.getPlayerControls().bindEventRateSparkline(aeInputStream);
                    viewer.refreshPlaybackAccumulationControls();
                    if (viewer.getChip().getRenderer() != null && (viewer.getChip().getRenderer() instanceof AEChipRenderer)) {
                        log.fine("done(): showRenderingModeTextOnAeViewer");
                        AEChipRenderer renderer = (AEChipRenderer) viewer.getChip().getRenderer();
                        renderer.showRenderingModeTextOnAeViewer();
                    }
                    log.fine("done(): fire EVENT_FILEOPEN");
                    try {
                        getSupport().firePropertyChange(EVENT_FILEOPEN, null, playFile);
                    } catch (RuntimeException e) {
                        log.log(Level.WARNING, "EVENT_FILEOPEN listener failed (continuing open): " + e, e);
                    }
                    log.fine("done(): setInputFile");
                    viewer.setInputFile(playFile);
                    log.fine("done(): endFilePlaybackOpen + setPaused(false)");
                    viewer.endFilePlaybackOpen();
                    viewer.setPaused(false);
                    viewer.spawnPendingExtraAedat4Streams(playFile);
                    log.info("AEDAT-4 open: EDT setup complete, playback should run");
                    log.fine("done(): playback UI setup complete");
                } finally {
                    log.fine("done(): finally close progress + cursor");
                    try {
                        progressMonitor.setProgress(100);
                    } catch (Exception ignore) {
                    }
                    try {
                        progressMonitor.close();
                    } catch (Exception ignore) {
                    }
                    if (viewer != null) {
                        viewer.endFilePlaybackOpen(); // idempotent if already cleared after successful setup
                        viewer.setCursor(Cursor.getDefaultCursor());
                    }
                    if (cancelPollRef[0] != null) {
                        cancelPollRef[0].stop();
                    }
                    log.fine("done(): finally complete");
                }
            }
        };
        cancelPollRef[0] = new Timer(200, e -> {
            if (progressMonitor.isCanceled() && !worker.isDone()) {
                log.info("Cancel requested while opening " + file.getName());
                worker.cancel(true);
            }
        });
        cancelPollRef[0].setRepeats(true);
        cancelPollRef[0].start();
        worker.addPropertyChangeListener(new PropertyChangeListener() {
            @Override
            public void propertyChange(PropertyChangeEvent evt) {
                if (evt.getSource() == worker && progressMonitor.isCanceled() && !worker.isDone()) {
                    worker.cancel(true);
                }
            }
        });

        worker.execute();
    }

    /**
     * After open, push restored IN/OUT/other marks onto the slider on the EDT.
     * Always clears leftover slider labels from the previous file first.
     * {@link AEFileInputStreamInterface#marksInitialize()} may have loaded them
     * on a worker thread before property listeners were attached.
     */
    private void applyRestoredMarksToPlayerControls(AEFileInputStreamInterface stream) {
        if (viewer.getPlayerControls() == null) {
            return;
        }
        clearPlayerControlMarks();
        if (stream == null) {
            return;
        }
        Marks restored = null;
        if (stream instanceof AEFileInputStream a2) {
            restored = a2.getMarks();
        } else if (stream instanceof Aedat4FileInputStream a4) {
            restored = a4.getPlaybackMarks();
        }
        boolean hasOther = restored != null && restored.otherMarks != null && !restored.otherMarks.isEmpty();
        if (stream.isMarkInSet() || stream.isMarkOutSet() || hasOther) {
            if (restored == null) {
                restored = new Marks();
                restored.markIn = stream.getMarkInPosition();
                restored.markOut = stream.getMarkOutPosition();
            }
            viewer.getPlayerControls().setMarks(restored);
            if (stream.isMarkInSet()) {
                getSupport().firePropertyChange(AEInputStream.EVENT_MARK_IN_SET, null, stream.getMarkInPosition());
            }
            if (stream.isMarkOutSet()) {
                getSupport().firePropertyChange(AEInputStream.EVENT_MARK_OUT_SET, null, stream.getMarkOutPosition());
            }
        }
    }

    /** Erase IN/OUT/other labels on the AEPlayer slider (EDT-safe). */
    private void clearPlayerControlMarks() {
        AePlayerAdvancedControlsPanel controls = viewer.getPlayerControls();
        if (controls == null) {
            return;
        }
        Runnable r = controls::clearSliderMarks;
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
        } else {
            SwingUtilities.invokeLater(r);
        }
    }

    /**
     * stops playback. If not in PLAYBACK mode, then just returns. If playing
     * back, could be waiting during sleep or during CyclicBarrier.await call in
     * CaviarViewer. In case this is the case, we send an interrupt to the the
     * ViewLoop thread to stop this waiting.
     */
    @Override
    public void stopPlayback() {
        stopPlayback(true);
    }

    /**
     * Stops file playback.
     *
     * @param resumeLive if true and the camera is still open, re-enable USB
     *        acquisition and go {@code LIVE}. Pass false from {@code cleanup()}
     *        so exit/chip-switch does not start ISSD streaming just to close the device.
     */
    public void stopPlayback(boolean resumeLive) {
        if (viewer.getPlayMode() != AEViewer.PlayMode.PLAYBACK) {
            return;
        }

        // Resume live only if hardware is already open. Never call aemon.open() here:
        // cleanup() used to close the device then call stopPlayback(), and open() can hang
        // the EDT in native USB (NRV LibUsb.getStringDescriptorAscii while the reader thread
        // is stuck in deallocateTransfers/handleEventsTimeout).
        resetDavisApsAssembler();
        viewer.dropLeftoverPlaybackVisuals();
        if (resumeLive && viewer.aemon != null && viewer.aemon.isOpen()) {
            try {
                viewer.aemon.setEventAcquisitionEnabled(true);
                // device timestamps restart, otherwise they are non-monotonic after playback
                viewer.aemon.resetTimestamps();
                if (viewer.aemon.getChip().getBiasgen() != null) {
                    viewer.aemon.getChip().getBiasgen().sendConfiguration(viewer.aemon.getChip().getBiasgen());
                }
                viewer.setPlayMode(AEViewer.PlayMode.LIVE);
            } catch (HardwareInterfaceException e) {
                viewer.setPlayMode(AEViewer.PlayMode.WAITING);
                log.warning(e.toString());
                e.printStackTrace();
            } catch (IllegalStateException ise) {
                viewer.setPlayMode(AEViewer.PlayMode.WAITING);
                log.warning(ise.toString());
            }
        } else {
            viewer.setPlayMode(AEViewer.PlayMode.WAITING);
        }
        if (viewer.filterChain != null) {
            viewer.filterChain.reset();
        }
        viewer.setPlaybackControlsEnabledState(false);
        try {
            if (aeInputStream != null) {
                aeInputStream.close();
                aeInputStream = null;
            }
            clearAreaEventLeftover();
            viewHistory.clear();
            clearShownPlayhead();
        } catch (IOException ignore) {
            ignore.printStackTrace();
        }
        clearPlayerControlMarks();
        clearIgnoreRecordingToggleKey();
        viewer.setTitleAccordingToState();
    }

    /** Abort in-flight Davis APS assembly so File → Close does not keep logging SignalReads. */
    private void resetDavisApsAssembler() {
        if (viewer != null && viewer.getChip() instanceof DavisBaseCamera) {
            ((DavisBaseCamera) viewer.getChip()).resetUsbApsAssembler();
        }
    }

    @Override
    public void rewind() {
        if (viewer != null && viewer.synchronizedPlaybackRequiresCountDuration()
                && viewer.getJaerViewer() != null && viewer.getJaerViewer().getSyncPlayer() != null) {
            viewer.getJaerViewer().getSyncPlayer().rewind();
            return;
        }
        rewindStreamOnly();
    }

    /**
     * Bind a live-tail reader without changing {@link AEViewer.PlayMode}.
     * Recording stays on the camera path.
     */
    public void attachLiveTail(AEFileInputStreamInterface stream) {
        cancelJog();
        aeInputStream = stream;
        setPaused(false);
        resetViewHistoryOrigin();
    }

    /** Close and drop the live-tail reader. Does not change play mode. */
    public void detachLiveTail() {
        cancelJog();
        AEFileInputStreamInterface s = aeInputStream;
        aeInputStream = null;
        viewHistory.clear();
        clearShownPlayhead();
        setPaused(false);
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignore) {
            }
        }
    }

    /** Rewind this viewer's stream only. {@link net.sf.jaer.SyncPlayer} calls this for every member. */
    public void rewindStreamOnly() {
        cancelJog();
        if (aeInputStream == null) {
            if (viewer != null && viewer.offerLiveTimeshiftRewind()) {
                // reader opened at the start of the cassette
            } else {
                viewHistory.clear();
                clearShownPlayhead();
                return;
            }
        }
        try {
            aeInputStream.rewind();
            resetDavisApsAssembler();
            clearAreaEventLeftover();
            resetViewHistoryOrigin();
            if (viewer != null) {
                viewer.filterChain.reset();
                viewer.getRenderer().resetAccumulation();
            } else {
                log.warning("null AEViewer, cannot reset filter change or accumulation mode");
            }
        } catch (Exception e) {
            log.warning("rewind exception: " + e.getMessage());
            e.printStackTrace();
        }
    }

    /**
     * Other PLAYBACK viewers in a synced group have polarity; this stream
     * should latch the last frame/IMU at that event time instead of slicing.
     */
    private boolean followsEventCameraSlices() {
        if (viewer == null || viewer.getJaerViewer() == null || !viewer.getJaerViewer().isSyncEnabled()) {
            return false;
        }
        int others = 0;
        for (AEViewer v : viewer.getJaerViewer().getViewers()) {
            if (v == viewer || v.getPlayMode() != AEViewer.PlayMode.PLAYBACK) {
                continue;
            }
            AEFileInputStreamInterface s = v.getAeFileInputStream();
            if (s instanceof Aedat4FileInputStream a4 && a4.hasEventPackets()) {
                others++;
            }
        }
        return others > 0;
    }

    private int eventSliceAuthorityTimeUs() {
        if (viewer != null && viewer.getJaerViewer() != null && viewer.getJaerViewer().getSyncPlayer() != null) {
            return viewer.getJaerViewer().getSyncPlayer().getTime();
        }
        return getTime();
    }

    private AEPacketRaw latchToEventSlice() throws IOException {
        if (!(aeInputStream instanceof Aedat4FileInputStream a4)) {
            return new AEPacketRaw(0);
        }
        return a4.latchTypedAtOrBefore(eventSliceAuthorityTimeUs() & 0xffffffffL);
    }

    @Override
    public AEPacketRaw getNextPacket() {
        return getNextPacket(null);
    }

    @Override
    public AEPacketRaw getNextPacket(AbstractAEPlayer player) {
        if (player != this) {
            throw new UnsupportedOperationException("tried to get data from some other player");
        }
        AEPacketRaw aeRaw = null;
        if (aeInputStream == null) {
            // Common after canceling file open / LZ4 re-record before the stream is ready.
            return new AEPacketRaw(0);
        }

        try {
            final boolean typedOnly = aeInputStream instanceof Aedat4FileInputStream a4typed
                    && !a4typed.isLiveTail()
                    && !a4typed.hasEventPackets();
            final boolean followEvents = typedOnly && followsEventCameraSlices();
            boolean area = !typedOnly && viewer.aePlayer.isAreaEventCountEnabled();
            boolean flex = !typedOnly && !area && viewer.aePlayer.isFlexTimeEnabled();
            if (!jogOccuring || jogPacketsLeft == 0) {
                if (area && !isPlayingForwards()) {
                    PlaybackSliceHistory.RewindResult r = viewHistory.rewind(1);
                    if (r.stepsTaken > 0) {
                        aeRaw = replayBookmark(r, followEvents, area, flex);
                    } else {
                        notifyHistoryStart(r);
                        setDirectionForwards(true);
                        aeRaw = r.stateBefore != null
                                ? replayBookmark(r, followEvents, area, flex)
                                : new AEPacketRaw(0);
                    }
                } else {
                    aeRaw = readOnePlaybackSlice(followEvents, area, flex);
                    if (isPlayingForwards()) {
                        recordForwardViewSlice(aeRaw);
                    }
                }
            } else if (jogPacketsLeft < 0) {
                int want = -jogPacketsLeft;
                PlaybackSliceHistory.RewindResult r = viewHistory.rewind(want);
                if (r.stepsTaken > 0) {
                    aeRaw = replayBookmark(r, followEvents, area, flex);
                    jogPacketsLeft += r.stepsTaken;
                    if (jogPacketsLeft < 0) {
                        notifyHistoryStart(r);
                        jogPacketsLeft = 0;
                    }
                } else {
                    notifyHistoryStart(r);
                    jogPacketsLeft = 0;
                    aeRaw = r.stateBefore != null
                            ? replayBookmark(r, followEvents, area, flex)
                            : new AEPacketRaw(0);
                }
                finishJogIfComplete();
            } else {
                // Jog forward still reads the file (no redo stack).
                if (log.isLoggable(Level.FINE)) {
                    log.fine(String.format(
                            "jog begin left=%d flex=%s pos=%d stream=%s",
                            jogPacketsLeft, flex,
                            aeInputStream != null ? aeInputStream.position() : -1,
                            aeInputStream != null ? aeInputStream.getClass().getSimpleName() : "null"));
                }
                // Check jogOccuring each step so Esc (cancelJog on EDT) can abort remaining
                // queued steps between slow reads (e.g. DSEC HDF5 window loads).
                while (jogOccuring && jogPacketsLeft > 0) {
                    setDirectionForwards(true);
                    long posBefore = aeInputStream.position();
                    int slice = area ? 0 : (flex ? viewer.aePlayer.getPacketSizeEvents() : viewer.aePlayer.getTimesliceUs());
                    aeRaw = readOnePlaybackSlice(followEvents, area, flex);
                    recordForwardViewSlice(aeRaw);
                    if (log.isLoggable(Level.FINE)) {
                        log.fine(String.format(
                                "jog step forwards=true slice=%d pos %d->%d events=%d left=%d",
                                slice, posBefore, aeInputStream.position(),
                                aeRaw != null ? aeRaw.getNumEvents() : -1, jogPacketsLeft));
                    }
                    if (!jogOccuring) {
                        break; // cancelled during read
                    }
                    jogPacketsLeft--;
                }
                finishJogIfComplete();
            }
            noteShownPlayheadFromStream();
            return aeRaw;
        } catch (EOFException e) {
            if (aeInputStream instanceof Aedat4FileInputStream a4 && a4.isLiveTail()
                    && e.getMessage() != null && e.getMessage().contains("live edge")) {
                return aeRaw != null ? aeRaw : new AEPacketRaw(0);
            }
            AEFileInputStreamInterface ended = player == null ? aeInputStream : player.getAEInputStream();
            if (ended == null) {
                return aeRaw != null ? aeRaw : new AEPacketRaw(0);
            }
            log.fine(String.format("%s: %s", ended.getFile(), e.toString()));
            cancelJog();
            setDirectionForwards(true);
            if (viewer != null && viewer.synchronizedPlaybackRequiresCountDuration()
                    && viewer.getJaerViewer() != null && viewer.getJaerViewer().getSyncPlayer() != null) {
                viewer.getJaerViewer().getSyncPlayer().noteSliceEndedPrematurely();
                return aeRaw != null ? aeRaw : new AEPacketRaw(0);
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException ignore) {
            }
            if (repeat) {
                viewer.getAePlayer().rewind();
            }
            return aeRaw;
        } catch (PlaybackSeekAbandoned e) {
            // Slider moved the playhead. The channel is still open; SyncPlayer reads again.
            log.fine("playback read abandoned for seek");
            return new AEPacketRaw(0);
        } catch (java.nio.channels.ClosedChannelException e) {
            // A leftover interrupt status closes FileChannel on the next read. Clear it
            // so ensureChannelOpen's reopen survives.
            Thread.interrupted();
            long now = System.currentTimeMillis();
            if (now - lastClosedChannelWarnMs > 2000) {
                lastClosedChannelWarnMs = now;
                log.warning("FileChannel closed (often by ViewLoop interrupt); returning empty packet: " + e);
            }
            setDirectionForwards(true);
            cancelJog();
            return new AEPacketRaw(0);
        } catch (IOException e) {
            if (!isPlaybackStorageFailure(e)) {
                // Interrupt wraps a closed FileChannel as IOException. Same as
                // ClosedChannelException: empty packet, no dialog.
                long now = System.currentTimeMillis();
                if (now - lastClosedChannelWarnMs > 2000) {
                    lastClosedChannelWarnMs = now;
                    log.warning("playback file channel closed; returning empty packet: " + e);
                }
                setDirectionForwards(true);
                cancelJog();
                return new AEPacketRaw(0);
            }
            // Disk unplug / stale volume. An empty packet makes ViewLoop spin and
            // SyncPlayer.await blocks the other viewer. Pause and show the exception.
            cancelJog();
            long now = System.currentTimeMillis();
            if (now - lastGetNextPacketWarnMs > 2000) {
                lastGetNextPacketWarnMs = now;
                log.log(Level.WARNING, "playback read failed", e);
            }
            if (viewer != null) {
                viewer.playbackReadFailed(e);
            }
            return new AEPacketRaw(0);
        } catch (Exception anyOtherException) {
            setDirectionForwards(true);
            cancelJog();
            // Rate-limit: cancel races used to spam NPE stack traces every ViewLoop frame.
            long now = System.currentTimeMillis();
            if (now - lastGetNextPacketWarnMs > 2000) {
                lastGetNextPacketWarnMs = now;
                log.warning(anyOtherException.toString() + ", returning empty AEPacketRaw");
                anyOtherException.printStackTrace();
            }
            return new AEPacketRaw(0);
        }
    }

    private AEPacketRaw readOnePlaybackSlice(boolean followEvents, boolean area, boolean flex) throws IOException {
        if (followEvents) {
            return latchToEventSlice();
        }
        if (area) {
            return readPacketByAreaEventCount();
        }
        int slice = flex ? viewer.aePlayer.getPacketSizeEvents() : viewer.aePlayer.getTimesliceUs();
        if (!flex) {
            return aeInputStream.readPacketByTime(slice);
        }
        return extendToMinimumExposure(aeInputStream.readPacketByNumber(slice));
    }

    private void recordForwardViewSlice(AEPacketRaw aeRaw) {
        if (aeInputStream == null) {
            return;
        }
        boolean typed = aeInputStream instanceof RosbagFileInputStream bag && bag.hasPendingTypedPackets();
        if (!typed && (aeRaw == null || aeRaw.getNumEvents() <= 0)) {
            return;
        }
        viewHistory.push(areaEventLeftover, aeInputStream.position(),
                aeInputStream.getCurrentStartTimestamp());
    }

    /**
     * Restore the playhead from before the target slice and re-read that slice
     * forward. Always reads forward even if reverse play is armed (B / comma).
     */
    private AEPacketRaw replayBookmark(PlaybackSliceHistory.RewindResult r, boolean followEvents,
            boolean area, boolean flex) throws IOException {
        PlaybackSliceHistory.Bookmark state = r == null ? null : r.stateBefore;
        if (state == null || aeInputStream == null) {
            return new AEPacketRaw(0);
        }
        boolean wasForward = isPlayingForwards();
        setDirectionForwards(true);
        aeInputStream.position(state.positionAfter);
        aeInputStream.setCurrentStartTimestamp(state.currentStartTimestamp);
        clearAreaEventLeftover();
        areaEventLeftover = PlaybackSliceHistory.copyPacket(state.leftover);
        resetPlaybackView(true, false);
        AEPacketRaw packet = readOnePlaybackSlice(followEvents, area, flex);
        if (!wasForward) {
            setDirectionForwards(false);
        }
        return packet != null ? packet : new AEPacketRaw(0);
    }

    private void notifyHistoryStart(PlaybackSliceHistory.RewindResult r) {
        if (viewer == null) {
            return;
        }
        if (r == null || r.stateBefore == null) {
            viewer.showActionText("View history empty — play forward first");
            return;
        }
        if (r.stepsTaken > 0) {
            String where = viewHistory.originPosition() <= 0 ? "start of recording" : "start of history";
            viewer.showActionText(String.format("Rewound %d view slices (%s)", r.stepsTaken, where));
        } else if (r.atOldest) {
            viewer.showActionText(viewHistory.originPosition() <= 0
                    ? "Start of recording"
                    : "Start of view history");
        }
    }

    private void resetViewHistoryOrigin() {
        clearShownPlayhead();
        if (aeInputStream == null) {
            viewHistory.clear();
            return;
        }
        viewHistory.resetOrigin(aeInputStream.position(), aeInputStream.getCurrentStartTimestamp(),
                areaEventLeftover);
    }

    @Override
    protected void discardViewHistory() {
        resetViewHistoryOrigin();
    }

    private void finishJogIfComplete() {
        if (jogOccuring && jogPacketsLeft == 0) {
            jogOccuring = false;
            setDirectionForwards(true);
            setJogWaitCursor(false);
            if (log.isLoggable(Level.FINE)) {
                log.fine(String.format("jog done pos=%d history=%d",
                        aeInputStream != null ? aeInputStream.position() : -1,
                        viewHistory.size()));
            }
        } else if (!jogOccuring) {
            setJogWaitCursor(false);
        }
    }

    /**
     * Reads raw events until {@link AreaEventCountExposer} says any spatial area
     * is full. Leftover events after the cut are kept for the next call.
     */
    private AEPacketRaw readPacketByAreaEventCount() throws IOException {
        AreaEventCountExposer exposer = getAreaEventCountExposer();
        if (exposer == null || viewer.getChip() == null || viewer.getChip().getEventExtractor() == null) {
            return aeInputStream.readPacketByNumber(getPacketSizeEvents());
        }
        EventExtractor2D extractor = viewer.getChip().getEventExtractor();
        exposer.resetAccumulation();
        AEPacketRaw out = new AEPacketRaw(0);
        final int chunk = 256;
        final int direction = isPlayingForwards() ? 1 : -1;
        int guard = 0;
        while (!exposer.isExposed() && guard++ < 200_000) {
            AEPacketRaw chunkPkt;
            if (areaEventLeftover != null && areaEventLeftover.getNumEvents() > 0) {
                chunkPkt = areaEventLeftover;
                areaEventLeftover = null;
            } else {
                chunkPkt = aeInputStream.readPacketByNumber(direction * chunk);
            }
            if (chunkPkt == null || chunkPkt.getNumEvents() == 0) {
                break;
            }
            int n = chunkPkt.getNumEvents();
            int cut = exposer.addRawEvents(chunkPkt.getAddresses(), chunkPkt.getTimestamps(), n, extractor);
            if (cut < 0) {
                try {
                    out.append(chunkPkt);
                } catch (NonMonotonicTimeException e) {
                    out = new AEPacketRaw(out, chunkPkt);
                }
            } else {
                int used = cut + 1;
                try {
                    out.append(copyRawRange(chunkPkt, 0, used));
                } catch (NonMonotonicTimeException e) {
                    out = new AEPacketRaw(out, copyRawRange(chunkPkt, 0, used));
                }
                if (used < n) {
                    areaEventLeftover = copyRawRange(chunkPkt, used, n - used);
                }
                break;
            }
        }
        return out;
    }

    /**
     * Constant-count playback reads one rosbag bundle, then may read another
     * time slice. Merge them so the second read does not discard the first.
     */
    private void extendRosbagBundle(RosbagFileInputStream bag) throws IOException {
        PacketBundle base = bag.takePendingBundle();
        if (base == null || base.isEmpty()) {
            bag.offerPendingBundle(base);
            return;
        }
        int minUs = getMinimumExposureTimeUs();
        int maxUs = getMaximumExposureTimeUs();
        long dt = base.getLastTimestampUs() - base.getFirstTimestampUs();
        if (dt < 0 || minUs <= 0 || dt >= minUs || (maxUs > 0 && dt >= maxUs)) {
            bag.offerPendingBundle(base);
            return;
        }
        int remaining = minUs - (int) dt;
        if (maxUs > 0 && remaining > maxUs - (int) dt) {
            remaining = maxUs - (int) dt;
        }
        if (remaining <= 0) {
            bag.offerPendingBundle(base);
            return;
        }
        PacketBundle more = null;
        try {
            more = bag.readBundleByTime(isPlayingForwards() ? remaining : -remaining);
        } catch (EOFException eof) {
            more = bag.takePendingBundle();
        }
        PacketBundle merged = new PacketBundle();
        for (TypedDataPacket packet : base) {
            merged.add(packet);
        }
        if (more != null) {
            for (TypedDataPacket packet : more) {
                merged.add(packet);
            }
        }
        bag.offerPendingBundle(merged);
    }

    /**
     * After a ConstantCount read, keep reading until event time spans at least
     * the min exposure, but not past the max (0 disables that bound).
     */
    private AEPacketRaw extendToMinimumExposure(AEPacketRaw packet) throws IOException {
        if (aeInputStream instanceof RosbagFileInputStream bag) {
            extendRosbagBundle(bag);
            return packet;
        }
        int minUs = getMinimumExposureTimeUs();
        int maxUs = getMaximumExposureTimeUs();
        if (packet == null || packet.getNumEvents() == 0) {
            return packet;
        }
        int dt = packet.getLastTimestamp() - packet.getFirstTimestamp();
        if (dt < 0) {
            return packet;
        }
        if (maxUs > 0 && dt >= maxUs) {
            return packet;
        }
        if (minUs <= 0 || dt >= minUs) {
            return packet;
        }
        int remaining = minUs - dt;
        if (maxUs > 0 && remaining > maxUs - dt) {
            remaining = maxUs - dt;
        }
        if (remaining <= 0) {
            return packet;
        }
        int signedRemaining = isPlayingForwards() ? remaining : -remaining;
        AEPacketRaw more = aeInputStream.readPacketByTime(signedRemaining);
        if (more == null || more.getNumEvents() == 0) {
            return packet;
        }
        if (more.getNumEvents() > packet.getNumEvents() && log.isLoggable(Level.FINE)) {
            log.fine(String.format(
                    "ConstantCount: %d events spanned %d us; min exposure %d us added %d events (%d us)",
                    packet.getNumEvents(), dt, minUs, more.getNumEvents(), remaining));
        }
        try {
            packet.append(more);
            return packet;
        } catch (NonMonotonicTimeException e) {
            return new AEPacketRaw(packet, more);
        }
    }

    private static AEPacketRaw copyRawRange(AEPacketRaw src, int from, int len) {
        if (src == null || len <= 0) {
            return new AEPacketRaw(0);
        }
        AEPacketRaw dest = new AEPacketRaw(len);
        System.arraycopy(src.getAddresses(), from, dest.getAddresses(), 0, len);
        System.arraycopy(src.getTimestamps(), from, dest.getTimestamps(), 0, len);
        dest.setNumEvents(len);
        return dest;
    }

    /**
     * True when a playback read failed because the file or volume is gone
     * (or the bytes are unreadable). Closed-channel IOExceptions are interrupts
     * and must not pause playback or open a dialog.
     */
    static boolean isPlaybackStorageFailure(IOException e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.nio.channels.ClosedChannelException
                    || t instanceof PlaybackSeekAbandoned) {
                return false;
            }
            String m = t.getMessage();
            if (m == null) {
                continue;
            }
            String lower = m.toLowerCase();
            if (lower.contains("filechannel is closed")
                    || lower.contains("filechannel unexpectedly was closed")
                    || lower.contains("channel closed and file is null")) {
                return false;
            }
        }
        return true;
    }

    private long lastGetNextPacketWarnMs;

    private long lastClosedChannelWarnMs;

    /**
     * Tries to adjust timeslice to approach realtime playback.
     *
     */
    @Override
    public void adjustTimesliceForRealtimePlayback() {
        if (!isRealtimeEnabled() || isPaused()) {
            return;
        }
        float fps = viewer.getFrameRater().getAverageFPS();
        float minFps = viewer.getFrameRater().getMinFPS();
        if ((fps < minFps) || !Float.isFinite(fps)) {
            return; // avoid timeslice → ∞ when first frames are slow (sparse AEDAT-4 decode)
        }
        float samplePeriodS = getTimesliceUs() * 1.0E-6F;
        float factor = fps * samplePeriodS;
        if (factor < 1e-3f || !Float.isFinite(factor)) {
            return;
        }
        setTimesliceUs((int) (getTimesliceUs() / factor));
    }

    @Override
    public float getFractionalPosition() {
        if (aeInputStream == null) {
            log.warning("AEViewer.AEPlayer.getFractionalPosition: null fileAEInputStream, returning 0");
            return 0;
        }
        float fracPos = aeInputStream.getFractionalPosition();
        return fracPos;
    }

    @Override
    public long position() {
        return aeInputStream.position();
    }

    @Override
    public void position(long event) {
        aeInputStream.position(event);
    }

    @Override
    public AEPacketRaw readPacketByNumber(int n) throws IOException {
        return aeInputStream.readPacketByNumber(n);
    }

    @Override
    public AEPacketRaw readPacketByTime(int dt) throws IOException {
        return aeInputStream.readPacketByTime(dt);
    }

    @Override
    public long size() {
        return aeInputStream.size();
    }

    @Override
    public void clearMarks() {
        if (aeInputStream != null) {
            SyncPlayer sync = activeSyncPlayer();
            if (sync != null) {
                sync.clearMarks();
                return;
            }
        }
        clearMarksHere();
    }

    @Override
    public int clearJumpMarkers() {
        if (aeInputStream != null) {
            SyncPlayer sync = activeSyncPlayer();
            if (sync != null) {
                return sync.clearJumpMarkers();
            }
        }
        return clearJumpMarkersHere();
    }

    /** Jump markers on this viewer. IN and OUT stay. */
    public int clearJumpMarkersHere() {
        if (aeInputStream == null) {
            return 0;
        }
        return aeInputStream.clearJumpMarkers();
    }

    /** This viewer's marks only. {@link SyncPlayer} calls this for every member. */
    public void clearMarksHere() {
        if (aeInputStream != null) {
            aeInputStream.clearMarks();
            if (viewer != null) {
                viewer.captureLiveRecordingMarks();
            }
        } else if (viewer != null && viewer.liveRecordingMarksArmed()) {
            viewer.clearLiveRecordingMarks();
        }
    }

    @Override
    public long getMarkInPosition() {
        if (aeInputStream == null) {
            return -1;
        }
        return aeInputStream.getMarkInPosition();
    }

    @Override
    public long getMarkOutPosition() {
        if (aeInputStream == null) {
            return -1;
        }
        return aeInputStream.getMarkOutPosition();
    }

    @Override
    public boolean isMarkInSet() {
        if (aeInputStream == null) {
            return false;
        }
        return aeInputStream.isMarkInSet();
    }

    @Override
    public boolean isMarkOutSet() {
        if (aeInputStream == null) {
            return false;
        }
        return aeInputStream.isMarkOutSet();
    }

    @Override
    public long setMarkIn() {
        if (aeInputStream != null) {
            SyncPlayer sync = activeSyncPlayer();
            if (sync != null) {
                return sync.setMarkIn();
            }
        }
        return setMarkInHere();
    }

    /** IN at this viewer's cursor. {@link SyncPlayer} uses {@link #setMarkInAtTimestamp}. */
    long setMarkInHere() {
        if (aeInputStream == null) {
            return viewer != null && viewer.liveRecordingMarksArmed()
                    ? viewer.offerLiveRecordingMarkIn() : -1;
        }
        long v = aeInputStream.setMarkIn();
        if (viewer != null) {
            viewer.captureLiveRecordingMarks();
        }
        return v;
    }

    /** IN at {@code timestampUs} on this file, without moving the playhead. */
    public long setMarkInAtTimestamp(long timestampUs) {
        if (aeInputStream == null) {
            return -1;
        }
        long v = aeInputStream.markInAtTimestampUs(timestampUs);
        if (viewer != null) {
            viewer.captureLiveRecordingMarks();
        }
        return v;
    }

    @Override
    public long setMarkOut() {
        if (aeInputStream != null) {
            SyncPlayer sync = activeSyncPlayer();
            if (sync != null) {
                return sync.setMarkOut();
            }
        }
        return setMarkOutHere();
    }

    long setMarkOutHere() {
        if (aeInputStream == null) {
            return viewer != null && viewer.liveRecordingMarksArmed()
                    ? viewer.offerLiveRecordingMarkOut() : -1;
        }
        long v = aeInputStream.setMarkOut();
        if (viewer != null) {
            viewer.captureLiveRecordingMarks();
        }
        return v;
    }

    /** OUT at {@code timestampUs} on this file, without moving the playhead. */
    public long setMarkOutAtTimestamp(long timestampUs) {
        if (aeInputStream == null) {
            return -1;
        }
        long v = aeInputStream.markOutAtTimestampUs(timestampUs);
        if (viewer != null) {
            viewer.captureLiveRecordingMarks();
        }
        return v;
    }

    @Override
    public boolean toggleMarker() {
        if (aeInputStream != null) {
            SyncPlayer sync = activeSyncPlayer();
            if (sync != null) {
                boolean added = sync.toggleMarker();
                lastMarkerReactionOffsetMs = sync.getLastMarkerReactionOffsetMs();
                return added;
            }
        }
        return toggleMarkerHere();
    }

    /** Marker at {@code timestampUs} on this file, without moving the playhead. */
    public boolean toggleMarkerAtTimestamp(long timestampUs) {
        if (aeInputStream == null) {
            return false;
        }
        boolean added = aeInputStream.toggleMarkerAtTimestampUs(timestampUs);
        if (viewer != null) {
            viewer.captureLiveRecordingMarks();
        }
        return added;
    }

    /**
     * Flight marker at {@code timestampUs} on this file, without moving the playhead.
     * A marker already at that event is left in place.
     *
     * @return the event index, or {@code -1} when none was added
     */
    public long addFlightMarkerAtTimestamp(long timestampUs) {
        return addFlightMarkerAtTimestamp(timestampUs, 0L);
    }

    /**
     * @param nearbyWindowUs do not add when a marker is already within this many
     *        microseconds of {@code timestampUs}
     */
    public long addFlightMarkerAtTimestamp(long timestampUs, long nearbyWindowUs) {
        if (aeInputStream == null) {
            return -1L;
        }
        return aeInputStream.addFlightMarkerAtTimestampUs(timestampUs, nearbyWindowUs);
    }

    /**
     * Remove automatic flight markers on this file. Manual markers and IN/OUT stay.
     *
     * @return how many markers were removed
     */
    public int clearFlightMarkers() {
        if (aeInputStream == null) {
            return 0;
        }
        return aeInputStream.clearFlightMarkers();
    }

    private boolean toggleMarkerHere() {
        lastMarkerReactionOffsetMs = 0;
        if (aeInputStream == null) {
            if (viewer != null && viewer.liveRecordingMarksArmed()) {
                boolean added = viewer.toggleLiveRecordingMarker();
                lastMarkerReactionOffsetMs = viewer.liveRecordingMarkerOffsetMs();
                return added;
            }
            return false;
        }
        boolean paused = viewer != null ? viewer.isPaused() : isPaused();
        boolean added;
        if (!paused && markerReactionTimeMs > 0) {
            long[] sample = shownPlayheadAgo(markerReactionTimeMs * 1_000_000L);
            if (sample != null) {
                lastMarkerReactionOffsetMs = reactionLagMs(sample[0]);
                added = aeInputStream.toggleMarkerAtTimestampUs(sample[1]);
                if (viewer != null) {
                    viewer.captureLiveRecordingMarks();
                }
                return added;
            }
        }
        added = aeInputStream.toggleMarker();
        if (viewer != null) {
            viewer.captureLiveRecordingMarks();
        }
        return added;
    }

    /** Record the playhead time of the slice just handed to ViewLoop. */
    private void noteShownPlayheadFromStream() {
        if (aeInputStream == null) {
            return;
        }
        long ts = aeInputStream.getPositionTimestampUs();
        if (ts >= 0) {
            noteShownPlayhead(ts);
        }
    }

    private static int reactionLagMs(long sampleNanos) {
        long lagNs = System.nanoTime() - sampleNanos;
        if (lagNs <= 0) {
            return 0;
        }
        long ms = lagNs / 1_000_000L;
        return ms > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) ms;
    }

    /**
     * Sync player while two or more viewers are in playback together.
     * Null for a single file, so marks stay on this stream.
     */
    private SyncPlayer activeSyncPlayer() {
        if (viewer == null || !viewer.synchronizedPlaybackRequiresCountDuration()) {
            return null;
        }
        if (viewer.getJaerViewer() == null) {
            return null;
        }
        return viewer.getJaerViewer().getSyncPlayer();
    }

    @Override
    public void setFractionalPosition(float frac) {
        if (aeInputStream == null) {
            return;
        }
        aeInputStream.setFractionalPosition(frac);
        resetPlaybackView(true);
    }

    /**
     * Slider seek: time fraction on indexed AEDAT-4, event fraction otherwise.
     * Filter-chain reset is deferred while the slider is dragged ({@code valueIsAdjusting});
     * ViewLoop already skips filtering then. Accumulation still resets so the preview is the new packet.
     */
    public void setPlaybackSliderFraction(float frac) {
        if (aeInputStream == null) {
            return;
        }
        aeInputStream.setPlaybackSliderFraction(frac);
        resetPlaybackView(!isPlaybackSliderDragging(), true);
    }

    private boolean isPlaybackSliderDragging() {
        return viewer != null && viewer.getPlayerControls() != null
                && viewer.getPlayerControls().isSliderBeingAdjusted();
    }

    /** Reset renderer accumulation; reset filters unless the playback slider is mid-drag. */
    private void resetPlaybackView() {
        resetPlaybackView(!isPlaybackSliderDragging(), true);
    }

    private void resetPlaybackView(boolean resetFilters) {
        resetPlaybackView(resetFilters, resetFilters);
    }

    private void resetPlaybackView(boolean resetFilters, boolean clearHistory) {
        if (clearHistory) {
            resetViewHistoryOrigin();
        }
        if (viewer == null) {
            return;
        }
        if (resetFilters && viewer.filterChain != null) {
            viewer.filterChain.reset();
        }
        if (viewer.getRenderer() != null) {
            viewer.getRenderer().resetAccumulation();
        }
    }

    @Override
    public void setTime(int time) {
        if (aeInputStream != null) {
            aeInputStream.setCurrentStartTimestamp(time);
        } else {
            log.fine("setTime ignored (no AEInputStream yet)");
        }
    }

    /**
     * Seek this player's stream to the packet nearest {@code timestampUs} and
     * reset accumulation. Filter reset follows the playback-slider drag rule.
     */
    public void seekToTimestamp(int timestampUs) {
        seekToTimestamp(timestampUs, !isPlaybackSliderDragging());
    }

    /**
     * @param resetFilters false while the origin playback slider is dragged
     */
    public void seekToTimestamp(int timestampUs, boolean resetFilters) {
        seekToTimestampUs(timestampUs & 0xffffffffL, resetFilters);
    }

    /**
     * @param resetFilters false while the origin playback slider is dragged
     */
    public void seekToTimestampUs(long timestampUs, boolean resetFilters) {
        if (aeInputStream == null) {
            return;
        }
        aeInputStream.setPositionFromTimestampUs(timestampUs);
        resetPlaybackView(resetFilters, true);
    }

    @Override
    public int getTime() {
        if (aeInputStream == null) {
            return 0;
        }
        return aeInputStream.getMostRecentTimestamp();
    }

    @Override
    public AEFileInputStreamInterface getAEInputStream() {
        return aeInputStream;
    }

    /**
     * Returns state of repeat.
     *
     * @return true if the playback is repeated.
     */
    @Override
    public boolean isRepeat() {
        return repeat;
    }

    /**
     * Repeats playback and sets this property on the existing AEFileInputStream
     * if it is not null. Fires property change EVENT_REPEAT.
     *
     * @param yes true to pause, false to resume.
     * @see #EVENT_REPEAT
     */
    @Override
    public void setRepeat(boolean yes) {
        if (aeInputStream != null) {
            aeInputStream.setRepeat(yes);
        }
        super.setRepeat(yes);
    }

    /**
     * Says if checking for non-monotonic timestamps in input file is enabled.
     *
     * @return true if enabled.
     */
    @Override
    public boolean isNonMonotonicTimeExceptionsChecked() {
        if (aeInputStream == null) {
            return false;
        }
        return aeInputStream.isNonMonotonicTimeExceptionsChecked();
    }

    /**
     * Enables or disables checking for non-monotonic timestamps in input file.
     *
     * @param yes true to check and log exceptions (up to some limit)
     */
    @Override
    public void setNonMonotonicTimeExceptionsChecked(boolean yes) {
        if (aeInputStream == null) {
            log.warning("null fileAEInputStream");
            return;
        }
        aeInputStream.setNonMonotonicTimeExceptionsChecked(yes);
    }

    /**
     * Records a file that playback accepted. Cancelled chip-compat or
     * convert prompts return before this is called.
     */
    private void rememberInRecentFiles(File f) {
        if (f == null || viewer == null || viewer.getRecentFiles() == null) {
            return;
        }
        viewer.getRecentFiles().addFile(f);
    }
}
