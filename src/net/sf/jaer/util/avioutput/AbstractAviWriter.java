/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package net.sf.jaer.util.avioutput;

import net.sf.jaer.util.JaerUserFiles;
import com.jogamp.common.nio.Buffers;
import com.jogamp.opengl.GL;
import com.jogamp.opengl.GL2;
import com.jogamp.opengl.GLAutoDrawable;
import com.jogamp.opengl.awt.GLCanvas;
import java.awt.Desktop;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeListener;
import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.stream.FileImageOutputStream;
import javax.imageio.stream.ImageOutputStream;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.filechooser.FileFilter;
import net.sf.jaer.Description;
import net.sf.jaer.DevelopmentStatus;
import net.sf.jaer.Help;
import net.sf.jaer.Preferred;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.event.BasicEvent;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.eventio.AEInputStream;
import static net.sf.jaer.eventprocessing.EventFilter.log;
import net.sf.jaer.eventprocessing.EventFilter2DMouseAdaptor;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.graphics.FrameAnnotater;

/**
 * Base class for EventFilters that write out AVI files from jAER
 *
 * @author Tobi
 */
@Description("Base class for EventFilters that write out video (AVI, AnimatedGIF, image sequences) files from jAER")
@Help("""
<html>
<body>
<h2>AbstractAviWriter</h2>
<p>Shared recording controls for filters that write <b>AVI</b>, animated GIF, or a folder of
image frames from jAER. You normally use a subclass:
<code>JaerAviWriter</code> (AEViewer OpenGL), <code>DvsSliceAviWriter</code> (DVS slices),
<code>DavisFrameAviWriter</code> (DAVIS APS frames).</p>
<hr>
<h3>How to record</h3>
<ol>
<li>Add the subclass to the filter chain and enable it.</li>
<li>Click <code>startRecordingAndSaveAs</code> and choose a file (or folder if
<code>saveFramesAsIndividualImageFiles</code>).</li>
<li>Play the stream. Click <code>finishRecording</code> (or let <code>closeOnRewind</code>
close at file rewind).</li>
</ol>
<h3>Shared controls</h3>
<ul>
<li><code>format</code> / <code>outputContainer</code> &mdash; RAW/JPG/PNG/GIF, etc.
Use JPG if Adobe Premiere must read the AVI. RLE is not valid for OpenGL frames.</li>
<li><code>frameRate</code> &mdash; <i>playback</i> FPS of the file.
<code>matchViewerFrameRate</code> copies the AEViewer render rate when recording starts.</li>
<li><code>compressionQuality</code> &mdash; PNG/JPG quality (0&ndash;1, default 0.9).</li>
<li><code>writeTimecodeFile</code> &mdash; sidecar mapping AVI frame &rarr; AER timestamp.</li>
<li><code>rewindBeforeRecording</code> / <code>maxFrames</code> (0 = unlimited).</li>
<li><code>writeOnlyWhenMousePressed</code> / <code>writeEnabled</code> &mdash; gate frames.</li>
<li><code>showFolderInDesktop</code> opens the last output folder.</li>
</ul>
</body>
</html>
""")
@DevelopmentStatus(DevelopmentStatus.Status.Stable)
public class AbstractAviWriter extends EventFilter2DMouseAdaptor implements FrameAnnotater, PropertyChangeListener {

    /** Property fired with Boolean new value when recording starts (true) or finishes (false). */
    public static final String EVENT_RECORDING_ACTIVE = "recordingActive";

    protected final int LOG_EVERY_THIS_MANY_FRAMES = 100; // for logging concole messages

    // writers, both express our VideoFrameWriterInterface for handling
    private VideoFrameWriterInterface videoOutputStream = null;
    /** When false, close-on-rewind does not show its own JOptionPane (e.g. File/Export handles UI). */
    protected boolean showCloseOnRewindDialog = true;
    @Preferred protected AVIOutputStream.VideoFormat format = AVIOutputStream.VideoFormat.valueOf(getString("format", AVIOutputStream.VideoFormat.RAW.toString()));
    protected File frameSequenceOutputFolder = null;

    protected static String DEFAULT_FILENAME = "jAER";
    protected String lastFileName = JaerUserFiles.recordingFile(getString("lastFileName", DEFAULT_FILENAME)).getPath();
    protected File lastFile = null;
    protected int framesWritten = 0;
    protected boolean writeTimecodeFile = getBoolean("writeTimecodeFile", false);
    protected static final String TIMECODE_SUFFIX = "-timecode.txt";
    protected File timecodeFile = null;
    protected FileWriter timecodeWriter = null;
    @Preferred protected boolean closeOnRewind = getBoolean("closeOnRewind", true);
    @Preferred private boolean rewindBeforeRecording = getBoolean("rewindBeforeRecording", true);
    protected boolean ignoreRewinwdEventFlag = false; // used to signal to igmore first rewind event for closing file on rewind if rewindBeforeRecording=true
    private boolean chipPropertyChangeListenerAdded = false;
    protected int maxFrames = getInt("maxFrames", 0);
    @Preferred protected float compressionQuality = getFloat("compressionQuality", 0.9f);
    private String[] additionalComments = null;
    @Preferred private int frameRate = getInt("frameRate", 30);
    private boolean writeOnlyWhenMousePressed = getBoolean("writeOnlyWhenMousePressed", false);
    protected volatile boolean writeEnabled = true;
    /**
     * When true (default), AVI playback FPS is taken from {@link AEViewer#getDesiredFrameRate()}
     * at recording start so exported video plays at the target rendering rate.
     */
    @Preferred private boolean matchViewerFrameRate = getBoolean("matchViewerFrameRate", true);
    /** Lock for ViewLoop ↔ annotate handshake during synchronized frame capture. */
    private final Object frameCaptureLock = new Object();
    /** ViewLoop requested a capture of the next painted OpenGL frame. */
    private volatile boolean frameCaptureRequested = false;
    /** Annotate finished writing the requested frame (or capture was cancelled). */
    private volatile boolean frameCaptureCompleted = false;

    public enum OutputContainer {
        AVI, AnimatedGIF, ImageSequence
    }

    protected OutputContainer outputContainer = OutputContainer.valueOf(getString("outputContainer", OutputContainer.AVI.toString()));

    public AbstractAviWriter(AEChip chip) {
        super(chip);
        setPropertyTooltip("startRecordingAndSaveAs", "Opens the output file or folder and starts writing to it. The AVI file is in specified format with pixel values 0-255 coming from ApsFrameExtractor displayed frames, which are offset and scaled by it. See saveFramesAsIndividualImageFiles to select a folder for the frames.");
        setPropertyTooltip("finishRecording", "Stops recording and closes the output file if it is open.");
        setPropertyTooltip("writeTimecodeFile", "writes a file alongside AVI file (with suffix " + TIMECODE_SUFFIX + ") that maps from AVI frame to AER timestamp for that frame (the frame end timestamp)");
        setPropertyTooltip("closeOnRewind", "closes recording on rewind event, to allow unattended operation");
        setPropertyTooltip("rewindBeforeRecording", "rewinds file before recording");
        setPropertyTooltip("resizeWindowTo16To9Format", "resizes AEViewer window to 19:9 format");
        setPropertyTooltip("resizeWindowTo4To3Format", "resizes AEViewer window to 4:3 format");
        setPropertyTooltip("format", "<html>video file is writtent to this output format <br>(note that RLE will throw exception because OpenGL frames are not 4 or 8 bit images)<p>Use JPG for AVI if you want Adobe Premiere to be able to read the AVI.");
        setPropertyTooltip("outputContainer", "Choose the type of output file or files in a folder");
        setPropertyTooltip("maxFrames", "file is automatically closed after this many frames have been written; set to 0 to disable");
        setPropertyTooltip("framesWritten", "READONLY, shows number of frames written");
        setPropertyTooltip("compressionQuality", "In PNG or JPG format, sets compression quality; 0 is lowest quality and 1 is highest, 0.9 is default value");
        setPropertyTooltip("showFolderInDesktop", "Opens the folder containging the last-written AVI file");
        setPropertyTooltip("frameRate", "<html>Specifies the <b>playback</b> frame rate of the AVI file."
                + "<p>With matchViewerFrameRate, this is set automatically from AEViewer target rendering rate at recording start."
                + "<p>Recording waits for each rendered frame (may run slower than real time) so playback is smooth at this rate.");
        setPropertyTooltip("matchViewerFrameRate", "If selected, AVI playback FPS is set from AEViewer target rendering rate when recording starts");
        setPropertyTooltip("saveFramesAsIndividualImageFiles", "If selected, then the frames are saved as individual image files in the selected folder");
        setPropertyTooltip("writeOnlyWhenMousePressed", "If selected, then the frames are are saved only when the mouse is pressed in the AEViewer window");
        setPropertyTooltip("writeEnabled", "Selects if writing frames is enabled. Use this to temporarily disable output, or in conjunction with writeOnlyWhenMousePressed");
        chip.getSupport().addPropertyChangeListener(this);

    }

    @Override
    synchronized public EventPacket<? extends BasicEvent> filterPacket(EventPacket<? extends BasicEvent> in) {
        if (!chipPropertyChangeListenerAdded) {
            if (chip.getAeViewer() != null) {
                chip.getAeViewer().getSupport().addPropertyChangeListener(AEInputStream.EVENT_REWOUND, this);
                chip.getAeViewer().getSupport().addPropertyChangeListener(AEInputStream.EVENT_EOF, this);
                chipPropertyChangeListenerAdded = true;
            }
        }
        return in;
    }

    @Override
    public void resetFilter() {
    }

    @Override
    public void initFilter() {
    }

    public void doResizeWindowTo4To3Format() {
        resizeWindowTo(640, 480);

    }

    public void doResizeWindowTo16To9Format() {
        resizeWindowTo(640, 360);

    }

    private void resizeWindowTo(int w, int h) {
        if (getVideoOutputStream() != null) {
            log.warning("resizing disabled during recording to prevent AVI corruption");
            return;
        }
        AEViewer v = chip.getAeViewer();
        if (v == null) {
            log.warning("No AEViewer");
            return;
        }
        GLCanvas c = (GLCanvas) (chip.getCanvas().getCanvas());
        if (c == null) {
            log.warning("No Canvas to resize");
            return;
        }
        int ww = c.getWidth(), hh = c.getHeight();
        int vw = v.getWidth(), vh = v.getHeight();
        v.setSize(w + (vw - ww), h + (vh - hh));
        v.revalidate();
        int ww2 = c.getWidth(), hh2 = c.getHeight();
        log.info(String.format("Canvas resized from %d x %d to %d x %d pixels", ww, hh, ww2, hh2));
    }

    public void doShowFolderInDesktop() {
        if (!Desktop.isDesktopSupported()) {
            log.warning("Sorry, desktop operations are not supported");
            return;
        }
        try {
            Desktop desktop = Desktop.getDesktop();
            File f = lastFile != null ? lastFile : new File(lastFileName);
            if (f.exists()) {
                desktop.open(f.getParentFile());
            }
        } catch (Exception e) {
            log.warning(e.toString());
        }
    }

    private static boolean isDirEmpty(final Path directory) throws IOException {
        try (DirectoryStream<Path> dirStream = Files.newDirectoryStream(directory)) {
            Iterator<Path> itr = dirStream.iterator();
            if (!itr.hasNext()) {
                return true;
            }
            int count = 0;
            boolean hasDesktopIni = false;
            while (itr.hasNext()) {
                Path p = itr.next();
                hasDesktopIni = p.getFileName().toString().equals("desktop.ini");
                if (count++ > 1) {
                    return false;
                }
            }
            if (count == 1 && hasDesktopIni) {
                return true;
            }
            return false;
        }
    }

    synchronized public void doStartRecordingAndSaveAs() {
        if (outputContainer == OutputContainer.ImageSequence) {
            if (frameSequenceOutputFolder != null) {
                JOptionPane.showMessageDialog(getChip().getAeViewer().getFilterFrame(), "Folder " + frameSequenceOutputFolder + " is already opened for writing, close the recording first");
                return;
            }
            JFileChooser c = new JFileChooser(lastFileName);
            c.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
            c.setFileFilter(new FileFilter() {

                @Override
                public boolean accept(File f) {
                    return f.isDirectory();
                }

                @Override
                public String getDescription() {
                    return "Folder to save frames to";
                }
            });
            c.setSelectedFile(new File(lastFileName));
            int ret = c.showSaveDialog(getChip().getAeViewer().getFilterFrame());
            if (ret != JFileChooser.APPROVE_OPTION) {
                return;
            }

            File selectedFile = c.getSelectedFile();

            lastFileName = selectedFile.toString();
            putString("lastFileName", lastFileName);

            if (selectedFile.exists() && selectedFile.isDirectory()) {
                try {
                    boolean isempty = isDirEmpty(selectedFile.toPath());
                    if (!isempty) {
                        int r = JOptionPane.showConfirmDialog(getChip().getAeViewer().getFilterFrame(), "<html>Folder " + selectedFile.toString() + " is not empty, write to it?<p>It will overwrite existing frames.");
                        if (r != JOptionPane.OK_OPTION) {
                            return;
                        }
                    }
                } catch (IOException e) {
                    JOptionPane.showMessageDialog(getChip().getAeViewer().getFilterFrame(), "<html>Could not mkdir folder " + selectedFile);
                    return;
                }
            }
            if (!selectedFile.canWrite()) {
                JOptionPane.showMessageDialog(getChip().getAeViewer().getFilterFrame(), "Cannot write to folder " + selectedFile);
                return;
            }
            frameSequenceOutputFolder = selectedFile;
            setVideoOutputStream(new ImageSequenceWriter(frameSequenceOutputFolder));
            if (rewindBeforeRecording) {
                ignoreRewinwdEventFlag = true;
                chip.getAeViewer().getAePlayer().rewind();
            }
        } else {
            if (getVideoOutputStream() != null) {
                JOptionPane.showMessageDialog(getChip().getAeViewer().getFilterFrame(), "video output stream is already opened");
                return;
            }
            JFileChooser c = new JFileChooser(lastFileName);
            c.setFileFilter(new FileFilter() {

                @Override
                public boolean accept(File f) {
                    return f.isDirectory() || outputContainer == OutputContainer.AVI && f.getName().toLowerCase().endsWith(".avi") || outputContainer == OutputContainer.AnimatedGIF && f.getName().toLowerCase().endsWith(".gif");
                }

                @Override
                public String getDescription() {
                    return outputContainer.toString();
                }
            });
            c.setSelectedFile(new File(lastFileName));
            int ret = c.showSaveDialog(getChip().getAeViewer().getFilterFrame());
            if (ret != JFileChooser.APPROVE_OPTION) {
                return;
            }
            switch (outputContainer) {
                case AVI:

                    if (!c.getSelectedFile().getName().toLowerCase().endsWith(".avi")) {
                        String newName = c.getSelectedFile().toString() + ".avi";
                        c.setSelectedFile(new File(newName));
                    }
                    break;

                case AnimatedGIF:
                    if (!c.getSelectedFile().getName().toLowerCase().endsWith(".gif")) {
                        String newName = c.getSelectedFile().toString() + ".gif";
                        c.setSelectedFile(new File(newName));
                    }
                    break;
            }
            lastFileName = c.getSelectedFile().toString();
            putString("lastFileName", lastFileName);
            File selectedFile = c.getSelectedFile();


            if (selectedFile.exists()) {
                int r = JOptionPane.showConfirmDialog(getChip().getAeViewer().getFilterFrame(), "File " + selectedFile.toString() + " already exists, overwrite it?");
                if (r != JOptionPane.OK_OPTION) {
                    return;
                }
            }
            if (!startRecording(selectedFile)) {
                return;
            }
            return; // startRecording already enabled writing / rewind
        }
        setWriteEnabled(true); // make sure write is enabled if user started a recording
        setFramesWritten(0);
    }

    /**
     * Opens the AVI (or current outputContainer) file and starts recording without a file chooser.
     * Used by File/Export and by {@link #doStartRecordingAndSaveAs()} after the user picks a path.
     *
     * @param file output file (e.g. .avi); must not be null
     * @return true if recording started
     */
    synchronized public boolean startRecording(File file) {
        if (file == null) {
            log.warning("startRecording: file is null");
            return false;
        }
        if (getVideoOutputStream() != null) {
            log.warning("video output stream is already opened");
            return false;
        }
        if (outputContainer == OutputContainer.ImageSequence) {
            log.warning("startRecording(File) does not support ImageSequence; use doStartRecordingAndSaveAs()");
            return false;
        }
        if (outputContainer == OutputContainer.AVI && !file.getName().toLowerCase().endsWith(".avi")) {
            file = new File(file.toString() + ".avi");
        } else if (outputContainer == OutputContainer.AnimatedGIF && !file.getName().toLowerCase().endsWith(".gif")) {
            file = new File(file.toString() + ".gif");
        }
        applyViewerFrameRateIfEnabled();
        lastFileName = file.toString();
        lastFile = file;
        putString("lastFileName", lastFileName);
        resetFrameCaptureHandshake();
        // Rewind to IN / file start before the AVI is armed so the first captured
        // frame is not from the current mid-file position.
        if (rewindBeforeRecording && chip.getAeViewer() != null && chip.getAeViewer().getAePlayer() != null) {
            ignoreRewinwdEventFlag = true;
            chip.getAeViewer().getAePlayer().rewind();
        }
        setVideoOutputStream(openVideoOutputStream(file, additionalComments));
        if (getVideoOutputStream() == null) {
            return false;
        }
        setWriteEnabled(true);
        setFramesWritten(0);
        getSupport().firePropertyChange(EVENT_RECORDING_ACTIVE, false, true);
        return true;
    }

    /**
     * Sets {@link #frameRate} from the AEViewer target rendering rate when
     * {@link #isMatchViewerFrameRate()} is true.
     */
    protected void applyViewerFrameRateIfEnabled() {
        if (!isMatchViewerFrameRate()) {
            return;
        }
        AEViewer v = chip.getAeViewer();
        if (v == null) {
            return;
        }
        int fps = Math.max(1, Math.round(v.getDesiredFrameRate()));
        setFrameRate(fps);
        log.info("AVI playback frame rate set to AEViewer target rendering rate " + fps + " Hz");
    }

    synchronized public void doFinishRecording() {
        boolean wasRecording = getVideoOutputStream() != null || frameSequenceOutputFolder != null;
        cancelPendingFrameCapture(); // unblock ViewLoop waiters
        if (getVideoOutputStream() != null) {
            try {
                getVideoOutputStream().close();
                setVideoOutputStream(null);
                if (timecodeWriter != null) {
                    timecodeWriter.close();
                    log.info("Closed timecode file " + timecodeFile.toString());
                    timecodeWriter = null;
                }
                setWriteEnabled(false);
                log.info("Closed " + lastFileName + " in format " + format + " with " + framesWritten + " frames");
            } catch (Exception ex) {
                log.warning(ex.toString());
                ex.printStackTrace();
                setVideoOutputStream(null);
            }
        }
        if (frameSequenceOutputFolder != null) {
            log.info("Finished recording frames to " + frameSequenceOutputFolder + " in format " + format + " with " + framesWritten + " frames");
            frameSequenceOutputFolder = null;
        }
        if (wasRecording) {
            getSupport().firePropertyChange(EVENT_RECORDING_ACTIVE, true, false);
        }
    }

    /**
     * ViewLoop calls this immediately before {@code paintFrame()} so annotate
     * will capture exactly that rendered frame. Blocks later via
     * {@link #awaitFrameCapture(long)} until the frame is written (or cancelled).
     */
    public void requestFrameCapture() {
        synchronized (frameCaptureLock) {
            frameCaptureRequested = true;
            frameCaptureCompleted = false;
            frameCaptureLock.notifyAll();
        }
    }

    /**
     * True when a capture was requested and not yet completed/cancelled.
     */
    public boolean isFrameCapturePending() {
        return frameCaptureRequested && !frameCaptureCompleted;
    }

    /**
     * Called from annotate after a requested frame has been written to the AVI.
     */
    protected void signalFrameCaptureComplete() {
        synchronized (frameCaptureLock) {
            frameCaptureRequested = false;
            frameCaptureCompleted = true;
            frameCaptureLock.notifyAll();
        }
    }

    /**
     * Cancels a pending capture (e.g. paint was skipped for a blank packet) so
     * the ViewLoop does not wait forever.
     */
    public void cancelPendingFrameCapture() {
        synchronized (frameCaptureLock) {
            frameCaptureRequested = false;
            frameCaptureCompleted = true;
            frameCaptureLock.notifyAll();
        }
    }

    private void resetFrameCaptureHandshake() {
        synchronized (frameCaptureLock) {
            frameCaptureRequested = false;
            frameCaptureCompleted = false;
        }
    }

    /**
     * Waits until the requested OpenGL frame has been written (or cancelled).
     * Safe to call after {@code paintFrame()} when capture runs synchronously in
     * annotate; still required when encode is slow or runs across threads.
     *
     * @param timeoutMs maximum wait; &lt;=0 waits indefinitely
     * @return true if capture completed or was cancelled; false on timeout
     */
    public boolean awaitFrameCapture(long timeoutMs) {
        synchronized (frameCaptureLock) {
            if (frameCaptureCompleted || !frameCaptureRequested) {
                return true;
            }
            try {
                if (timeoutMs <= 0) {
                    while (frameCaptureRequested && !frameCaptureCompleted) {
                        frameCaptureLock.wait();
                    }
                    return true;
                }
                long deadline = System.nanoTime() + timeoutMs * 1_000_000L;
                while (frameCaptureRequested && !frameCaptureCompleted) {
                    long remainingNs = deadline - System.nanoTime();
                    if (remainingNs <= 0) {
                        log.warning("Timed out waiting for video frame capture after " + timeoutMs + " ms");
                        frameCaptureRequested = false;
                        return false;
                    }
                    long waitMs = remainingNs / 1_000_000L;
                    int waitNs = (int) (remainingNs % 1_000_000L);
                    frameCaptureLock.wait(waitMs, waitNs);
                }
                return true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return frameCaptureCompleted;
            }
        }
    }

    /**
     * Opens AVI or AnimatedGIF output stream and optionally the timecode file,
     * and enable writing to this stream.
     *
     * @param f the file
     * @param additionalComments additional comments to be written to timecode
     * file, Comment header characters are added if not supplied.
     * @return the stream, or null if IOException occurs
     *
     */
    public VideoFrameWriterInterface openVideoOutputStream(File f, String[] additionalComments) {
        try {
            switch (outputContainer) {
                case AVI:
                    AVIOutputStream avi = new AVIOutputStream(f, format);
//            videoOutputStream.setFrameRate(chip.getAeViewer().getFrameRate());
                    avi.setFrameRate(frameRate);
                    avi.setVideoCompressionQuality(compressionQuality);
                    videoOutputStream = avi;
//            videoOutputStream.setVideoDimension(chip.getSizeX(), chip.getSizeY());
                    break;
                case AnimatedGIF:
                    ImageOutputStream outputStream = new FileImageOutputStream(f);
                    GifSequenceWriter gif = new GifSequenceWriter(outputStream, BufferedImage.TYPE_INT_BGR, 1000 / getFrameRate(), true);
                    videoOutputStream = gif;
                    break;
                case ImageSequence:
                    ImageSequenceWriter frameWriter = new ImageSequenceWriter(f);
                    videoOutputStream = frameWriter;
                    break;
            }
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(null, ex.toString(), "Couldn't create output", JOptionPane.WARNING_MESSAGE, null);
            return null;
        }
        try {
            if (isWriteTimecodeFile()) {
                String s = f.toString().subSequence(0, f.toString().lastIndexOf(".")).toString() + TIMECODE_SUFFIX;
                timecodeFile = new File(s);
                timecodeWriter = new FileWriter(timecodeFile);
                timecodeWriter.write(String.format("# timecode file relating frames of AVI file to AER timestamps\n"));
                timecodeWriter.write(String.format("# written %s\n", new Date().toString()));
                if (additionalComments != null) {
                    for (String st : additionalComments) {
                        if (!st.startsWith("#")) {
                            st = "# " + st;
                        }
                        if (!st.endsWith("\n")) {
                            st = st + "\n";
                        }
                        timecodeWriter.write(st);
                    }
                }
                timecodeWriter.write(String.format("# frameNumber timestamp(us)\n"));
                log.info("Opened timecode file " + timecodeFile.toString());
            }
        } catch (IOException e) {
            log.warning("Cannot open timecode file: " + e.toString());
        }
        log.info("Opened output file " + f.toString() + " with format " + format);
        getSupport().firePropertyChange("framesWritten", null, framesWritten);
        if (!isWriteOnlyWhenMousePressed()) {
            setWriteEnabled(true);
        }
        return videoOutputStream;
    }

    /**
     * @return the writeTimecodeFile
     */
    public boolean isWriteTimecodeFile() {
        return writeTimecodeFile;
    }

    /**
     * @param writeTimecodeFile the writeTimecodeFile to set
     */
    public void setWriteTimecodeFile(boolean writeTimecodeFile) {
        this.writeTimecodeFile = writeTimecodeFile;
        putBoolean("writeTimecodeFile", writeTimecodeFile);
    }

    /**
     * @return the closeOnRewind
     */
    public boolean isCloseOnRewind() {
        return closeOnRewind;
    }

    /**
     * @param closeOnRewind the closeOnRewind to set
     */
    public void setCloseOnRewind(boolean closeOnRewind) {
        this.closeOnRewind = closeOnRewind;
        putBoolean("closeOnRewind", closeOnRewind);
    }

    /**
     * @return the rewindBeforeRecording
     */
    public boolean isRewindBeforeRecording() {
        return rewindBeforeRecording;
    }

    /**
     * @param rewindBeforeRecording the rewindBeforeRecording to set
     */
    public void setRewindBeforeRecording(boolean rewindBeforeRecording) {
        this.rewindBeforeRecording = rewindBeforeRecording;
        putBoolean("rewindBeforeRecording", rewindBeforeRecording);
    }

    public void annotate(GLAutoDrawable drawable) {
        // empty; subclasses such as JaerAviWriter override to capture frames
    }

    /**
     * Returns true if either AVI or frame output is active
     *
     * @return true if active
     */
    public boolean isRecordingActive() {
        return getVideoOutputStream() != null || frameSequenceOutputFolder != null;
    }

    /**
     * Helper method to write the frame either to AVI or file
     *
     * @param bufferedImage
     * @param timecode
     */
    protected void writeFrame(BufferedImage bufferedImage, int timecode) {
        if (getVideoOutputStream() == null) {
            return;
        }
        if (isWriteEnabled()) {
            try {
                getVideoOutputStream().writeFrame(bufferedImage);
                if (isWriteTimecodeFile()) {
                    writeTimecode(timecode);
                }
                incrementFramecountAndMaybeCloseOutput();
            } catch (Exception e) {
                log.warning("While writing frame, caught exception, closing file: " + e.toString());
                doFinishRecording();

            }
        }
    }

    private class ImageSequenceWriter implements VideoFrameWriterInterface {

        File folder;

        public ImageSequenceWriter(File folder) {
            this.folder = folder;
        }

        @Override
        public void close() throws IOException {
            log.info("nothing to close for image sequence");
        }

        @Override
        public void writeFrame(BufferedImage img) throws IOException {
            String fmt = getFormat().toString().toLowerCase();
            String filename = String.format("%05d.%s", framesWritten, fmt);
            String path = frameSequenceOutputFolder + File.separator + filename;
            File file = new File(path);
            ImageIO.write(img, fmt, file);
        }

    }

    /**
     * Turns gl to BufferedImage with fixed format.
     * <p>
     * Reads the <b>back</b> buffer: {@code annotate()} runs inside
     * {@code GLEventListener.display()} before the buffers are swapped, so
     * {@code GL_FRONT} would capture the previous frame (causing jerky export).
     *
     * @param gl
     * @param w
     * @param h
     * @return
     */
    protected BufferedImage toImage(GL2 gl, int w, int h) {

        gl.glFinish(); // ensure draw commands for this frame have completed
        gl.glReadBuffer(GL.GL_BACK);
        ByteBuffer glBB = Buffers.newDirectByteBuffer(4 * w * h);
        gl.glReadPixels(0, 0, w, h, GL2.GL_BGRA, GL.GL_BYTE, glBB);

        BufferedImage bi = new BufferedImage(w, h, BufferedImage.TYPE_INT_BGR);
        int[] bd = ((DataBufferInt) bi.getRaster().getDataBuffer()).getData();

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int b = 2 * glBB.get();
                int g = 2 * glBB.get();
                int r = 2 * glBB.get();
                int a = glBB.get(); // not using

                bd[(h - y - 1) * w + x] = (b << 16) | (g << 8) | r | 0xFF000000;
            }
        }

        return bi;
    }

    protected void writeTimecode(int timestamp) throws IOException {
        if (timecodeWriter != null) {
            timecodeWriter.write(String.format("%d %d\n", framesWritten, timestamp));
        }
    }

    protected void incrementFramecountAndMaybeCloseOutput() {
        if (++framesWritten % LOG_EVERY_THIS_MANY_FRAMES == 0) {
            log.info(String.format("wrote %d frames", framesWritten));
        }
        getSupport().firePropertyChange("framesWritten", null, framesWritten);
        if (maxFrames > 0 && framesWritten >= maxFrames) {
            log.info("wrote maxFrames=" + maxFrames + " frames; closing AVI file");
            doFinishRecording();
            if (chip.getAeViewer() != null) { // only show if interactive
                JOptionPane.showMessageDialog(chip.getAeViewer(), "Closed file " + lastFileName + " after " + framesWritten + " maxFrames frames were written");
            }
        }
    }

    /**
     * @return the format
     */
    public AVIOutputStream.VideoFormat getFormat() {
        return format;
    }

    /**
     * Set type of video encoding; see VideoFormat
     *
     * @param format the format to set
     */
    @Preferred public void setFormat(AVIOutputStream.VideoFormat format) {
        this.format = format;
        putString("format", format.toString());
    }

    /**
     * @return the maxFrames
     */
    public int getMaxFrames() {
        return maxFrames;
    }

    /**
     * @param maxFrames the maxFrames to set
     */
    public void setMaxFrames(int maxFrames) {
        this.maxFrames = maxFrames;
        putInt("maxFrames", maxFrames);
    }

    /**
     * @return the framesWritten
     */
    public int getFramesWritten() {
        return framesWritten;
    }

    /**
     * @param framesWritten the framesWritten to set
     */
    public void setFramesWritten(int framesWritten) {
        int old = this.framesWritten;
        this.framesWritten = framesWritten;
        getSupport().firePropertyChange("framesWritten", old, framesWritten);
    }

    /**
     * @return the compressionQuality
     */
    public float getCompressionQuality() {
        return compressionQuality;
    }

    /**
     * @param compressionQuality the compressionQuality to set
     */
    public void setCompressionQuality(float compressionQuality) {
        if (compressionQuality < 0) {
            compressionQuality = 0;
        } else if (compressionQuality > 1) {
            compressionQuality = 1;
        }
        this.compressionQuality = compressionQuality;
        putFloat("compressionQuality", compressionQuality);
    }

    /**
     * Subclasses should override this method to write frames
     *
     * @param evt
     */
    @Override
    public void propertyChange(PropertyChangeEvent evt) {
        String name = evt.getPropertyName();
        if (AEInputStream.EVENT_REWOUND.equals(name) || AEInputStream.EVENT_EOF.equals(name)) {
            boolean rewind = AEInputStream.EVENT_REWOUND.equals(name);
            if (rewind && ignoreRewinwdEventFlag) {
                ignoreRewinwdEventFlag = false;
                return;
            }
            if (closeOnRewind && getVideoOutputStream() != null) {
                doFinishRecording();
                if (showCloseOnRewindDialog && chip.getAeViewer() != null) {
                    JOptionPane.showMessageDialog(chip.getAeViewer(), "Closed file " + lastFileName
                            + (rewind ? " on Rewind" : " at end of file")
                            + " after " + framesWritten + " frames were written");
                }
            }
            if (rewind) {
                ignoreRewinwdEventFlag = false;
            }
        }
    }

    public boolean isShowCloseOnRewindDialog() {
        return showCloseOnRewindDialog;
    }

    public void setShowCloseOnRewindDialog(boolean showCloseOnRewindDialog) {
        this.showCloseOnRewindDialog = showCloseOnRewindDialog;
    }

    /**
     * @return the additionalComments
     */
    public String[] getAdditionalComments() {
        return additionalComments;
    }

    /**
     * Sets array of additional comment strings to be written to timecode file.
     *
     * @param additionalComments the additionalComments to set
     */
    public void setAdditionalComments(String[] additionalComments) {
        this.additionalComments = additionalComments;
    }

    /**
     * @return the frameRate
     */
    public int getFrameRate() {
        return frameRate;
    }

    /**
     * Returns last file written
     *
     * @return the File written
     */
    public File getFile() {
        if (lastFile != null) {
            return lastFile;
        }
        return lastFileName != null ? new File(lastFileName) : null;
    }

    /**
     * @param frameRate the frameRate to set
     */
    public void setFrameRate(int frameRate) {
        if (frameRate < 1) {
            frameRate = 1;
        }
        this.frameRate = frameRate;
        putInt("frameRate", frameRate);
    }

    public boolean isMatchViewerFrameRate() {
        return matchViewerFrameRate;
    }

    public void setMatchViewerFrameRate(boolean matchViewerFrameRate) {
        this.matchViewerFrameRate = matchViewerFrameRate;
        putBoolean("matchViewerFrameRate", matchViewerFrameRate);
    }

//    /**
//     * @return the saveFramesAsIndividualImageFiles
//     */
//    public boolean isSaveFramesAsIndividualImageFiles() {
//        return saveFramesAsIndividualImageFiles;
//    }
//
//    /**
//     * @param saveFramesAsIndividualImageFiles the saveFramesAsIndividualImageFiles to set
//     */
//    public void setSaveFramesAsIndividualImageFiles(boolean saveFramesAsIndividualImageFiles) {
//        this.saveFramesAsIndividualImageFiles = saveFramesAsIndividualImageFiles;
//        putBoolean("saveFramesAsIndividualImageFiles",saveFramesAsIndividualImageFiles);
//    }
    /**
     * @return the writeOnlyWhenMousePressed
     */
    public boolean isWriteOnlyWhenMousePressed() {
        return writeOnlyWhenMousePressed;
    }

    /**
     * @param writeOnlyWhenMousePressed the writeOnlyWhenMousePressed to set
     */
    public void setWriteOnlyWhenMousePressed(boolean writeOnlyWhenMousePressed) {
        this.writeOnlyWhenMousePressed = writeOnlyWhenMousePressed;
        putBoolean("writeOnlyWhenMousePressed", writeOnlyWhenMousePressed);
    }

    @Override
    public void mouseReleased(MouseEvent e) {
        if (writeOnlyWhenMousePressed) {
            log.info("mouse pressed, disabling writing");
            setWriteEnabled(false);
        }
    }

    @Override
    public void mousePressed(MouseEvent e) {
        if (writeOnlyWhenMousePressed) {
            log.info("mouse pressed, enabling writing");
            setWriteEnabled(true);
        }
    }

    public boolean isWriteEnabled() {
        return writeEnabled;
    }

    public void setWriteEnabled(boolean yes) {
        boolean old = this.writeEnabled;
        writeEnabled = yes;
        getSupport().firePropertyChange("writeEnabled", old, yes);
        log.info("writeEnabled=" + writeEnabled);
    }

    /**
     * @return the videoOutputStream
     */
    public VideoFrameWriterInterface getVideoOutputStream() {
        return videoOutputStream;
    }

    /**
     * @param videoOutputStream the videoOutputStream to set
     */
    public void setVideoOutputStream(VideoFrameWriterInterface videoOutputStream) {
        this.videoOutputStream = videoOutputStream;
    }

    /**
     * @return the outputContainer
     */
    public OutputContainer getOutputContainer() {
        return outputContainer;
    }

    /**
     * @param outputContainer the outputContainer to set
     */
    public void setOutputContainer(OutputContainer outputContainer) {
        this.outputContainer = outputContainer;
        putString("outputContainer", this.outputContainer.toString());
    }

}
