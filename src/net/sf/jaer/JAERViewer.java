/*
 * JAERViewer.java
 *
 * Created on January 30, 2006, 10:41 PM
 *
 * To change this template, choose Tools | Template Manager
 * and open the template in the editor.
 */
package net.sf.jaer;

import java.awt.AWTEvent;
import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Component;
import java.awt.Desktop;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.Graphics2D;
import java.awt.SplashScreen;
import java.awt.Toolkit;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.net.URI;
import java.io.BufferedWriter;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.lang.module.ModuleDescriptor.Version;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.io.ObjectInputStream;
import java.io.ObjectOutput;
import java.io.ObjectOutputStream;
import java.text.DateFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.prefs.Preferences;

import javax.swing.AbstractAction;
import javax.swing.AbstractButton;
import javax.swing.Action;
import javax.swing.JDialog;
import javax.swing.JMenu;
import javax.swing.JOptionPane;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;

import net.sf.jaer.eventio.AEDataFile;
import net.sf.jaer.eventio.RecordingConfigurationSnapshot;
import net.sf.jaer.eventio.RecordingFilename;
import net.sf.jaer.eventio.aedat4.Aedat4CameraTrack;
import net.sf.jaer.eventio.aedat4.Aedat4FileOutputStream;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.graphics.AbstractAEPlayer;
import net.sf.jaer.graphics.RecordingSetupDialog;
import net.sf.jaer.graphics.RecordingVcrSession;
import net.sf.jaer.util.RecordingDiskSpace;
import net.sf.jaer.util.OutputFilename;
import net.sf.jaer.util.JaerIssueReporter;
import net.sf.jaer.util.JaerPreferencesStore;
import net.sf.jaer.util.LoggingThreadGroup;
import net.sf.jaer.util.SplashStartupAbort;
import net.sf.jaer.util.StartupProfiler;
import net.sf.jaer.util.UiInteractionLog;
import net.sf.jaer.hardwareinterface.usb.SessionCameraOpenCoordinator;
import net.sf.jaer.hardwareinterface.usb.USBRebindTester;
import net.sf.jaer.util.JaerWindowGroupRaiser;
import net.sf.jaer.util.WindowSaver;

import com.jogamp.opengl.GLAutoDrawable;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.prefs.BackingStoreException;

/**
 * Used to show multiple chips simultaneously in separate instances of
 * {@link net.sf.jaer.graphics.AEViewer}, each running in its own thread, and
 * each with its own hardware interface thread or
 * {@link net.sf.jaer.eventio.AEInputStream}. A single viewer is launched with a
 * default {@link net.sf.jaer.chip.AEChip}. New viewers can be constructed from
 * the File menu.
 *
 * @author tobi
 */
public class JAERViewer {

    public JAERViewer() {
        this(false); // set arg to true to enable experiment global view mode of JAERViewer (Peter O'Connor mode)
    }

    /**
     * Root preferences object for jAER
     *
     */
    protected static Preferences prefs = JaerConstants.PREFS_ROOT;
    /**
     * Root Logger
     *
     */
    protected static Logger log;
    private ArrayList<AEViewer> viewers = new ArrayList<AEViewer>();
    /** True while {@link RunningThread} reconstructs last-session windows. Extra File→New viewers must not autobind leftover cameras. */
    private volatile boolean restoringSessionViewers;
    private boolean syncEnabled = loadSyncEnabledPref();
    ArrayList<AbstractButton> syncEnableButtons = new ArrayList<AbstractButton>(); // list of all viewer sync enable buttons, used here to change boolean state because this is not property of Action that buttons understand
    private ToggleSyncEnabledAction toggleSyncEnabledAction = new ToggleSyncEnabledAction();
    
    public ToggleSyncEnabledAction getToggleSyncEnabledAction() {
        return toggleSyncEnabledAction;
    }
    /**
     * This public flag marks that data recording is enabled. It is
     * normally set by startRecording/stopRecording, but special applications can
     * set it
     */
    public volatile boolean recordingEnabled = false;
    //private boolean electricalTimestampResetEnabled=prefs.getBoolean("JAERViewer.electricalTimestampResetEnabled",false);
//    private String aeChipClassName=prefs.get("JAERViewer.aeChipClassName",Tmpdiff128.class.getName());
    private WindowSaver windowSaver; // TODO: encapsulate
    private boolean playBack = false;
    //some time variables for timing across threads
    static public long globalTime1, globalTime2, globalTime3;
    private SyncPlayer syncPlayer = null; // add a sync player once we have a viewer to assign it to
    protected static final String JAERVIEWER_VIEWER_CHIP_CLASS_NAMES_KEY = "JAERViewer.viewerChipClassNames";

    /** Non-blank class names from the last-session prefs blob; empty means open one default window. */
    static ArrayList<String> usableSavedChipClassNames(java.util.List<String> classNames) {
        ArrayList<String> out = new ArrayList<>();
        if (classNames == null) {
            return out;
        }
        for (String s : classNames) {
            if (s != null && !s.isBlank()) {
                out.add(s);
            }
        }
        return out;
    }
    /**
     * Semaphore file name under {@link net.sf.jaer.util.JaerTmpdir} (and leftover
     * names in the working directory / system temp root). Also used by
     * {@link JAERTrayLauncher}.
     */
    public static final String RUNNING_SEMAPHORE_FILENAME = "JAERViewerRunning.txt";
    /**
     * Preference key for the last jAER release version that was started on this
     * machine. Used to detect the first run of a new release.
     */
    public static final String LAST_RELEASE_RUN_KEY = "JAERViewer.lastReleaseRun";
    /** File → New cap; muxed playback may exceed this when the file has more cameras. */
    public static final int SOFT_MAX_VIEWERS = net.sf.jaer.eventio.aedat4.Aedat4PlaybackAssignment.SOFT_MAX_VIEWERS;

    // Internal switch: go into multiple-display mode right away?
    boolean multistartmode = false;

    /**
     * This shared GLAutoDrawable is constructed here and is used by all
     * ChipCanvas to set the shared JOGL context.
     */
    public static GLAutoDrawable sharedDrawable; // TODO tobi experimental to deal with graphics creation woes.
    // see also http://forum.jogamp.org/Multiple-GLCanvas-FPSAnimator-Hang-td4030581.html

    /**
     * Creates a new instance of JAERViewer
     *
     * @param multimode set to true to enable global viewer so that all sources
     * are aggregated to one window.
     * @see net.sf.jaer.graphics.GlobalViewer
     */
    public JAERViewer(boolean multimode) {

        multistartmode = multimode;

        // GLProfile and GLCapabilities should be equal across all shared GL drawable/context.
        // tobi implemented this from user guide for JOGL that suggests a shared drawable context for all uses of JOGL
//        GLProfile.initSingleton(); // recommneded by https://sites.google.com/site/justinscsstuff/jogl-tutorial-2 especially for linux systems
//        final GLCapabilities caps = new GLCapabilities(GLProfile.getDefault());
//        final GLProfile glp = GLProfile.getMaximum(true);// FixedFunc(true);
        ////        final GLProfile glp = caps.getGLProfile();
//        final boolean createNewDevice = true; // use 'own' display device!
//        sharedDrawable = GLDrawableFactory.getFactory(glp).createDummyAutoDrawable(null, createNewDevice, caps, null);
//        sharedDrawable.display(); // triggers GLContext object creation and native realization. sharedDrawable is a static variable that can be used by all AEViewers and file preview dialogs
        StartupProfiler.mark("JAERViewer ctor: WindowSaver");

        windowSaver = new WindowSaver(this, prefs);
        UiInteractionLog.syncFromPrefs();
        // WindowSaver calls for determining screen insets (e.g. Windows Taskbar) could cause problems on different OS's
        windowSaver.install(); // JVM-wide event handler for window events, and used by WindowSaver.restoreBeforeShow
        JaerWindowGroupRaiser.install();

        SwingUtilities.invokeLater(new RunningThread());
        StartupProfiler.mark("JAERViewer ctor: queued RunningThread");

        net.sf.jaer.util.Install4jFileOpen.attach(this);
        USBRebindTester.start(this);

        markViewerRunning();
        Runtime.getRuntime().addShutdownHook(new Thread() {
            @Override
            public void run() {
                System.out.println("JAERViewer shutdown hook - start of shutdown");
                System.out.flush();
                if ((viewers != null) && !viewers.isEmpty()) {
                    System.out.println("JAERViewer shutdown hook - shutting down AEViewers");
                    System.out.flush();
                    if (!JaerConstants.skipPreferenceWriteOnExit) {
                        try {

                            ArrayList<String> viewerChipClassNames = new ArrayList<String>();
                            for (AEViewer v : viewers) {
                                if (v.getChip() != null) {
                                    viewerChipClassNames.add(v.getChip().getClass().getName());
                                }
                            }
                            if (usableSavedChipClassNames(viewerChipClassNames).isEmpty()) {
                                // Empty list is poison: next start creates 0 windows and the JVM exits 0.
                                prefs.remove(JAERVIEWER_VIEWER_CHIP_CLASS_NAMES_KEY);
                            } else {
                                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                                ObjectOutput out = new ObjectOutputStream(bos);
                                out.writeObject(viewerChipClassNames);
                                out.close();
                                prefs.putByteArray(JAERVIEWER_VIEWER_CHIP_CLASS_NAMES_KEY, bos.toByteArray());
                            }
                            prefs.flush();
                        } catch (IOException e) {
                            System.err.println(String.format("could not store class names: %s", e.toString()));
                        } catch (IllegalArgumentException e2) {
                            System.err.println("tried to store too many classes in last chip classes? " + e2.toString());
                        } catch (BackingStoreException ex) {
                            System.err.println("could not flush the preferences holding AEChip class names: " + ex.toString());
                        }
                    } else {
                        System.out.println("JAERViewer shutdown hook - skipping last-chip Preferences write (reverted)");
                    }
                    try {
                        for (AEViewer v : viewers) {
                            v.persistRememberedInterfaceBinding();
                        }
                    } catch (Exception e) {
                        System.err.println("could not store AEViewer USB bindings: " + e);
                    }
                    System.out.println("JAERViewer shutdown hook - saving possible open data recording");
                    try {
                        for (AEViewer v : viewers) {
                            if (v.getRecordingFile() != null) {
                                v.stopRecording(true);
                            }
                        }
                    } catch (Exception e) {
                        System.err.println(String.format("stopping recording, caught Exception %s", e.toString()));
                    }
                }

                System.out.println("JAERViewer shutdown hook - saving window settings");
                if (windowSaver != null && !JaerConstants.skipPreferenceWriteOnExit) {
                    try {
                        windowSaver.saveSettings();
                    } catch (Exception e) {
                        System.err.println(String.format("could not save window settings: %s", e.toString()));
                    }
                }
                if (JaerConstants.skipPreferenceWriteOnExit) {
                    try {
                        JaerPreferencesStore.deleteAllJaerPreferences();
                    } catch (Exception e) {
                        System.err.println("could not re-wipe Preferences after shutdown writes: " + e);
                    }
                }
                System.out.println("JAERViewer shutdown hook - deleting running semaphore");
                try {
                    File sem = getRunningSemaphoreFile();
                    if (sem.isFile() && !sem.delete()) {
                        System.err.println("could not delete running semaphore " + sem.getAbsolutePath());
                    }
                } catch (Exception e) {
                    System.err.println("could not delete running semaphore: " + e);
                }
                System.out.println("JAERViewer shutdown hook - end of shutdown");
                System.out.flush();

            }
        });
    }

    /**
     * Semaphore file under {@link net.sf.jaer.util.JaerTmpdir} (writable for
     * installed jAER).
     */
    public static File getRunningSemaphoreFile() {
        return net.sf.jaer.util.JaerTmpdir.file(RUNNING_SEMAPHORE_FILENAME);
    }

    /**
     * If a semaphore file already exists, distinguish a live instance from an
     * unclean previous exit. A live PID offers start/cancel; a dead or missing
     * PID offers to report the problem (dumps + session log) on GitHub.
     *
     * @return false if the user cancelled startup
     */
    public static boolean confirmStartIfPossiblyAlreadyRunning() {
        File semaphore = getRunningSemaphoreFile();
        if (semaphore == null || !semaphore.isFile()) {
            // Legacy location before ${java.io.tmpdir}/jaer/
            File legacy = new File(net.sf.jaer.util.JaerTmpdir.systemTmp(), RUNNING_SEMAPHORE_FILENAME);
            if (legacy.isFile()) {
                semaphore = legacy;
            } else {
                return true;
            }
        }
        String detail = readSemaphoreDetail(semaphore);
        Long pid = JaerIssueReporter.parseSemaphorePid(detail);
        boolean alive = pid != null && JaerIssueReporter.isPidAlive(pid);
        Logger logger = log != null ? log : Logger.getLogger("net.sf.jaer");
        if (alive) {
            String summary = JaerIssueReporter.processSummary(pid);
            boolean jaerLike = JaerIssueReporter.looksLikeJaerProcess(pid, semaphore.lastModified());
            String msg = "<html>jAER may already be running (PID " + pid + ").<br>"
                    + "<code>" + escapeHtml(summary) + "</code><br><br>"
                    + "Semaphore file:<br><code>" + escapeHtml(semaphore.getAbsolutePath()) + "</code>"
                    + (detail.isEmpty() ? "" : "<br><br>" + escapeHtml(detail).replace("\n", "<br>"))
                    + "<br><br>A leftover instance can keep the camera (LIBUSB_ERROR_ACCESS) "
                    + "and block this start.<br>";
            Object[] options;
            if (jaerLike) {
                msg += "Force-quit that process, start anyway, or cancel?</html>";
                options = new Object[]{"Force quit previous", "Start anyhow", "Cancel"};
            } else {
                msg += "That PID is alive but does not look like jAER (possible PID reuse). "
                        + "jAER will not kill it.<br>Start anyway, or cancel?</html>";
                options = new Object[]{"Start anyhow", "Cancel"};
            }
            int choice = JOptionPane.showOptionDialog(null, msg, "jAER may already be running",
                    JOptionPane.YES_NO_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE, null, options,
                    options[options.length - 1]);
            if (jaerLike && choice == 0) {
                logger.warning("Force-quitting previous jAER PID " + pid + " (" + summary + ")");
                boolean gone = JaerIssueReporter.forceQuitPid(pid);
                if (!gone && JaerIssueReporter.isPidAlive(pid)) {
                    JOptionPane.showMessageDialog(null,
                            "<html>Could not stop PID " + pid + ".<br>"
                                    + "Quit that jAER window, or end the process in Task Manager / Activity Monitor, "
                                    + "then start again.</html>",
                            "Force quit failed", JOptionPane.ERROR_MESSAGE);
                    logger.warning("Force quit of PID " + pid + " failed; startup cancelled");
                    return false;
                }
                logger.info("Previous jAER PID " + pid + " is no longer running");
                try {
                    if (semaphore.isFile() && !semaphore.delete()) {
                        logger.warning("Could not delete semaphore after force quit: "
                                + semaphore.getAbsolutePath());
                    }
                } catch (Exception e) {
                    logger.warning("Could not delete semaphore after force quit: " + e);
                }
                return true;
            }
            boolean start = jaerLike ? choice == 1 : choice == 0;
            if (start) {
                logger.warning("Starting despite live semaphore PID " + pid + " " + semaphore.getAbsolutePath());
            } else {
                logger.info("Startup cancelled; live semaphore " + semaphore.getAbsolutePath());
            }
            return start;
        }
        List<File> dumps = JaerIssueReporter.findCrashDumps(pid, semaphore.lastModified());
        String dumpHtml = JaerIssueReporter.dumpFilesHtml(dumps);
        File sessionLog = JaerIssueReporter.sessionLogFile();
        if (sessionLog != null) {
            dumpHtml += "<br>Session log:<br><code>"
                    + escapeHtml(sessionLog.getAbsolutePath()) + "</code>";
        }
        String pidNote = pid != null ? " (PID " + pid + " is not running)" : "";
        String msg = "<html>The previous jAER session did not exit cleanly" + pidNote + ".<br><br>"
                + "Semaphore file:<br><code>" + escapeHtml(semaphore.getAbsolutePath()) + "</code>"
                + (detail.isEmpty() ? "" : "<br><br>" + escapeHtml(detail).replace("\n", "<br>"))
                + dumpHtml
                + "<br><br>Report this problem on GitHub, or start jAER anyway?</html>";
        Object[] options = {"Report issue", "Start anyhow", "Cancel"};
        int choice = JOptionPane.showOptionDialog(null, msg, "Previous jAER session did not exit cleanly",
                JOptionPane.YES_NO_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[1]);
        if (choice == 0) {
            logger.info("Reporting unclean previous session from " + semaphore.getAbsolutePath());
            JaerIssueReporter.report(null, "Previous session did not exit cleanly",
                    null, null, detail, dumps);
            Object[] afterReport = {"Start anyhow", "Cancel"};
            int after = JOptionPane.showOptionDialog(null,
                    "<html>The issue report was opened.<br><br>Start jAER anyway?</html>",
                    "Previous jAER session did not exit cleanly",
                    JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE, null, afterReport, afterReport[0]);
            boolean start = after == 0;
            if (start) {
                logger.warning("Starting after unclean-exit report; semaphore " + semaphore.getAbsolutePath());
            } else {
                logger.info("Startup cancelled after unclean-exit report " + semaphore.getAbsolutePath());
            }
            return start;
        }
        boolean start = choice == 1;
        if (start) {
            logger.warning("Starting after unclean exit; semaphore " + semaphore.getAbsolutePath());
        } else {
            logger.info("Startup cancelled after unclean-exit warning " + semaphore.getAbsolutePath());
        }
        return start;
    }

    static boolean shouldOfferReleaseNotes(String last, String current) {
        if (current == null || current.isBlank() || current.equals(last)) {
            return false;
        }
        Version release;
        try {
            release = Version.parse(current);
        } catch (IllegalArgumentException developmentLabel) {
            return false;
        }
        try {
            // Keep the last acknowledged version when running an older installation.
            return last.isEmpty() || release.compareTo(Version.parse(last)) > 0;
        } catch (IllegalArgumentException previousDevelopmentLabel) {
            return true;
        }
    }

    /**
     * On the first run of a new release, inform the user and offer to open
     * {@link JaerConstants#JAER_RELEASES}. The dialog is modeless and this
     * method returns immediately. {@link #LAST_RELEASE_RUN_KEY} is stored when
     * the user dismisses the dialog, so the offer appears once per version.
     * <p>
     * Startup can already be showing another dialog (fresh install, device
     * open, restored session). {@link JOptionPane#showOptionDialog} is
     * application-modal, so this prompt sat in front of that dialog. Closing
     * either one on X11 throws
     * {@code IllegalStateException: Trying to unblock window blocked by another dialog}
     * from {@code XWindowPeer.setModalBlocked}. A modeless dialog is not a
     * modal blocker, so the other dialog stays usable.
     *
     * @param parent dialog parent, typically the first {@link AEViewer}
     */
    public static void maybeOfferNewReleaseNotes(Component parent) {
        String current = JaerConstants.getReleaseVersion();
        String last = prefs.get(LAST_RELEASE_RUN_KEY, "");
        if (!shouldOfferReleaseNotes(last, current)) {
            return;
        }
        Logger logger = log != null ? log : Logger.getLogger("net.sf.jaer");
        String previousNote = last.isEmpty() ? ""
                : "<br>Previously you ran <b>" + escapeHtml(last) + "</b>.";
        String msg = "<html>You are running a new jAER release <b>" + escapeHtml(current) + "</b>."
                + previousNote
                + "<br><br>Open the release notes on GitHub?</html>";
        Object[] options = {"Open release notes", "Not now"};
        JOptionPane pane = new JOptionPane(msg, JOptionPane.INFORMATION_MESSAGE,
                JOptionPane.YES_NO_OPTION, null, options, options[0]);
        JDialog dialog = pane.createDialog(parent, "New jAER release " + current);
        dialog.setModalityType(Dialog.ModalityType.MODELESS);
        dialog.setDefaultCloseOperation(JDialog.DISPOSE_ON_CLOSE);
        final boolean[] noted = {false};
        pane.addPropertyChangeListener(evt -> {
            if (!JOptionPane.VALUE_PROPERTY.equals(evt.getPropertyName())) {
                return;
            }
            Object value = evt.getNewValue();
            if (value == null || value == JOptionPane.UNINITIALIZED_VALUE) {
                return;
            }
            noteReleaseNotesChoice(noted, dialog, value, options[0], current, parent, logger);
        });
        dialog.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent e) {
                noteReleaseNotesChoice(noted, dialog, null, options[0], current, parent, logger);
            }
        });
        dialog.setVisible(true);
    }

    /**
     * Records the one-shot release-notes offer. Safe to call from both the
     * option-pane value listener and {@code windowClosing}; only the first
     * call is kept. Closing the viewer without answering does not call this,
     * so the offer is shown again next launch.
     */
    private static void noteReleaseNotesChoice(boolean[] noted, JDialog dialog, Object value,
            Object openOption, String current, Component parent, Logger logger) {
        if (noted[0]) {
            return;
        }
        noted[0] = true;
        // Dispose after this listener returns. Disposing a dialog from its own
        // windowClosing or from the option pane's propertyChange re-enters AWT.
        SwingUtilities.invokeLater(() -> {
            if (dialog.isDisplayable()) {
                dialog.dispose();
            }
        });
        if (openOption.equals(value)) {
            logger.info("Opening release notes for new release " + current);
            openUrlInBrowser(JaerConstants.JAER_RELEASES, parent);
        } else {
            logger.info("New release " + current + " noted; release notes not opened");
        }
        prefs.put(LAST_RELEASE_RUN_KEY, current);
        try {
            prefs.flush();
        } catch (BackingStoreException e) {
            logger.warning("Could not store last release run " + current + ": " + e);
        }
    }

    private static void openUrlInBrowser(String url, Component parent) {
        if (!Desktop.isDesktopSupported()) {
            JOptionPane.showMessageDialog(parent, "No Desktop support, can't open " + url);
            return;
        }
        try {
            Desktop.getDesktop().browse(new URI(url));
        } catch (Exception ex) {
            JOptionPane.showMessageDialog(parent, "Couldn't open " + url + "; caught " + ex);
        }
    }

    private static String readSemaphoreDetail(File semaphore) {
        try {
            String s = Files.readString(semaphore.toPath(), StandardCharsets.UTF_8).trim();
            return s;
        } catch (Exception e) {
            return "";
        }
    }

    private static String escapeHtml(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /**
     * Writes the running-instance semaphore under {@link net.sf.jaer.util.JaerTmpdir}
     * and removes leftovers from the working directory and system temp root.
     */
    private void markViewerRunning() {
        File[] leftovers = {
            new File(RUNNING_SEMAPHORE_FILENAME),
            new File("jAERViewerRunning.txt"),
            new File(net.sf.jaer.util.JaerTmpdir.systemTmp(), RUNNING_SEMAPHORE_FILENAME)
        };
        for (File leftover : leftovers) {
            if (leftover.isFile() && !leftover.equals(getRunningSemaphoreFile())
                    && !leftover.delete()) {
                log.warning("Could not delete leftover " + leftover.getAbsolutePath());
            }
        }
        File temp = getRunningSemaphoreFile();
        temp.deleteOnExit();
        try (BufferedWriter out = new BufferedWriter(new FileWriter(temp, StandardCharsets.UTF_8))) {
            out.write(JaerIssueReporter.semaphoreMetadata());
            log.info("Wrote running semaphore " + temp.getAbsolutePath());
        } catch (IOException e) {
            log.warning("Could not write running semaphore " + temp + ": " + e.getMessage());
        }
    }

    class RunningThread implements Runnable {

        @Override
        public void run() {
            StartupProfiler.mark("RunningThread start");

            // try to load a list of previous chip classes that running in viewers and then reOGloopen them
            ArrayList<String> classNames = null;
            try {
                byte[] bytes = prefs.getByteArray(JAERVIEWER_VIEWER_CHIP_CLASS_NAMES_KEY, null);
                if (bytes != null) {
                    ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes));
                    classNames = (ArrayList<String>) in.readObject();
                    in.close();
                }
            } catch (Exception e) {
                log.info("couldn't load previous viewer AEChip classes, starting with last class");
            }

            AEViewer firstViewer = null;
            SessionCameraOpenCoordinator.beginUiRestore(JAERViewer.this);
            restoringSessionViewers = true;
            try {
                ArrayList<String> restore = usableSavedChipClassNames(classNames);
                if (restore.isEmpty()) {
                    if (classNames != null) {
                        log.warning("Saved AEViewer chip-class list is empty; opening one default window");
                    }
                    AEViewer v = new AEViewer(JAERViewer.this); // this call already adds the viwer to our list of viewers
                    StartupProfiler.mark("after new AEViewer");
                    v.setVisible(true);
                    StartupProfiler.mark("AEViewer.setVisible(true)");
                    StartupProfiler.scheduleExitAfterVisible();
                    firstViewer = v;
                } else {
                    log.info("Restoring " + restore.size() + " AEViewer(s) " + restore);
                    for (String s : restore) {
                        AEViewer v;
                        v = new AEViewer(JAERViewer.this, s);
                        StartupProfiler.mark("after new AEViewer " + s);
                        v.setVisible(true);
                        StartupProfiler.mark("AEViewer.setVisible(true) " + s);
                        if (firstViewer == null) {
                            firstViewer = v;
                            StartupProfiler.scheduleExitAfterVisible();
                        }
                    }
                }
                if (getNumViewers() == 0) {
                    log.warning("Session restore produced 0 windows; opening a default AEViewer");
                    AEViewer v = new AEViewer(JAERViewer.this);
                    v.setVisible(true);
                    StartupProfiler.scheduleExitAfterVisible();
                    firstViewer = v;
                }
            } catch (java.lang.UnsatisfiedLinkError err) {

                log.info("Unsatisfied link error.  Chances are that you are not running the right project configuration.  Set the project configuration to the appropiate platform (win,win64,linux32,linux64,etc...). The jAER project must be set to use a JVM that matches the project runtime configuration, e.g., if you are using a 32 bit JVM to run jAER (as selected in the project properties/Libraries/Java Platform), then you must choose the \"win\" configuration so that java.libray.path is set so that your DLLs come from host/java/jars/win32.");

                err.printStackTrace();
            } finally {
                restoringSessionViewers = false;
                SplashStartupAbort.disarm();
            }
            WindowSaver.runAfterQueuedRestores(
                    () -> SessionCameraOpenCoordinator.uiRestoreComplete(JAERViewer.this));
            if (firstViewer != null) {
                final AEViewer parent = firstViewer;
                SwingUtilities.invokeLater(() -> maybeOfferNewReleaseNotes(parent));
            }

        }

    }

    /** Optional scrolling log overlay on {@link java.awt.SplashScreen}. Off unless {@code -Djaer.splashLogOverlay=true}. */
    private static class SplashHandler extends java.util.logging.Handler {

        SplashScreen splashScreen;
        Graphics2D g;
        Logger logger = null;
        int cursor = 0;

        public SplashHandler(java.awt.SplashScreen splashScreen) {
            if (splashScreen == null) {
                log.warning("null splash screen passed in");
                return;
            }
            this.splashScreen = splashScreen;
            this.g = splashScreen.createGraphics();
            logger = Logger.getLogger("net.sf.jaer");
            logger.addHandler(this);
            drawEscHint();
        }

        @Override
        public synchronized void publish(LogRecord record) {
            if ((splashScreen == null) || !splashScreen.isVisible()) {
                // DO NOT call log.something here, leads to stack overflow
                System.out.println("JAERViewer.SplashHandler.publish(): splash screen is null or no longer visible, closing logging to it");
                close();
                return;
            }
            String s = record.getMessage();
            if (s == null) {
                return;
            }
            Dimension d = splashScreen.getSize();
            int x = 45, starty = 30, textheight = 20, ystep = 15;
            g.setComposite(AlphaComposite.Clear);
            g.setColor(Color.white);
            g.fillRect(x - (textheight / 2), (starty - 10) + cursor, (int) d.getWidth(), textheight);
            g.setPaintMode();
            g.setColor(Color.blue);
            g.drawString(s, x, starty + cursor);
            cursor += ystep;
            if ((starty + cursor) > (d.height - textheight - 22)) {
                cursor = 0;
            }
            try {
                splashScreen.update();
            } catch (IllegalStateException e) {
                System.err.println(e.toString());
            }
            drawEscHint();
        }

        private void drawEscHint() {
            if ((splashScreen == null) || !splashScreen.isVisible() || g == null) {
                return;
            }
            try {
                Dimension d = splashScreen.getSize();
                int y = Math.max(20, d.height - 18);
                g.setComposite(AlphaComposite.SrcOver);
                g.setColor(Color.blue);
                g.drawString(SplashStartupAbort.HINT, 45, y);
                splashScreen.update();
            } catch (IllegalStateException e) {
                // splash already closed
            }
        }

        @Override
        public void close() throws SecurityException {
            if (logger == null) {
                return;
            }
            try {
                logger.removeHandler(this);
                splashScreen = null;
                g = null;
                logger = null;
            } catch (Exception e) {
                log.warning(e.toString());
            }
        }

        @Override
        public void flush() {
        }
    }

    /** True only while last-session AEViewers are being reconstructed. */
    public boolean isRestoringSessionViewers() {
        return restoringSessionViewers;
    }

    public void addViewer(AEViewer viewer) {
        if (syncPlayer == null) {
            syncPlayer = new SyncPlayer(viewer, this);
            log.info("added " + syncPlayer + " to first viewer " + this);
        }
        viewer.setViewerInstanceIndex(allocateViewerIndex());
        getViewers().add(viewer);
        for (AEViewer other : getViewers()) {
            if (other == viewer) {
                continue;
            }
            other.getSupport().addPropertyChangeListener(AEViewer.EVENT_REMEMBER_LAST_INTERFACE, viewer);
            viewer.getSupport().addPropertyChangeListener(AEViewer.EVENT_REMEMBER_LAST_INTERFACE, other);
            other.getSupport().addPropertyChangeListener(AEViewer.EVENT_RAISE_ALL_WINDOWS_ON_FOCUS, viewer);
            viewer.getSupport().addPropertyChangeListener(AEViewer.EVENT_RAISE_ALL_WINDOWS_ON_FOCUS, other);
            other.getSupport().addPropertyChangeListener(AEViewer.EVENT_SYNC_ENABLED, viewer);
            viewer.getSupport().addPropertyChangeListener(AEViewer.EVENT_SYNC_ENABLED, other);
        }
        viewer.addWindowListener(new java.awt.event.WindowAdapter() {

            @Override
            public void windowClosing(java.awt.event.WindowEvent evt) {
                if (evt.getSource() instanceof AEViewer) {
                    log.info("removing " + evt.getSource() + " from list of AEViewers");
                    removeViewer((AEViewer) evt.getSource());
                }
            }
        });
        buildMenus(viewer);
        rebindPlaybackControlsOnAllViewers();
        refreshViewerTitles();
        refreshWaitingWelcomeOverlays();
    }

    /** Lowest unused {@code AEViewer-N} index so WindowSaver can restore each viewer separately. */
    private int allocateViewerIndex() {
        int i = 0;
        while (true) {
            boolean used = false;
            for (AEViewer v : viewers) {
                if (v.getViewerInstanceIndex() == i) {
                    used = true;
                    break;
                }
            }
            if (!used) {
                return i;
            }
            i++;
        }
    }

    private void refreshViewerTitles() {
        for (AEViewer v : viewers) {
            v.setTitleAccordingToState(true);
        }
    }

    void buildMenus(AEViewer v) {
        JMenu m = v.getFileMenu();

        ToggleRecordingAction action = new ToggleRecordingAction(v);
        v.getRecordingButton().setAction(action);
        v.getRecordingMenuItem().setAction(action);

        // File menu checkbox keeps its own listener (setAction left a second
        // listener that only logged "no effect here"). Player checkbox uses the Action.
        AbstractButton b = v.getSyncEnabledCheckBoxMenuItem();
        if (!syncEnableButtons.contains(b)) {
            syncEnableButtons.add(b);
        }
        b.setSelected(isSyncEnabled());

        AbstractButton bbb = v.getPlayerControls().getSyncPlaybackCheckBox(); // TODO dependency, depends on existing player control panel
        if (!syncEnableButtons.contains(bbb)) {
            syncEnableButtons.add(bbb);
        }
        bbb.setAction(getToggleSyncEnabledAction());
        bbb.setSelected(isSyncEnabled());

        boolean en = true; //viewers.size()>1? true:false;
        for (AbstractButton bb : syncEnableButtons) {
            bb.setEnabled(en);
        }

        syncPlayer.getSupport().addPropertyChangeListener(v.getPlayerControls()); // TODO not very clean way of adding property change support....

//        if(en==false) syncEnableButtons.get(0).setSelected(false); // disable sync if there is only one viewer
    }

    public void removeViewer(AEViewer v) {
        for (AEViewer other : getViewers()) {
            if (other == v) {
                continue;
            }
            other.getSupport().removePropertyChangeListener(AEViewer.EVENT_REMEMBER_LAST_INTERFACE, v);
            v.getSupport().removePropertyChangeListener(AEViewer.EVENT_REMEMBER_LAST_INTERFACE, other);
            other.getSupport().removePropertyChangeListener(AEViewer.EVENT_RAISE_ALL_WINDOWS_ON_FOCUS, v);
            v.getSupport().removePropertyChangeListener(AEViewer.EVENT_RAISE_ALL_WINDOWS_ON_FOCUS, other);
            other.getSupport().removePropertyChangeListener(AEViewer.EVENT_SYNC_ENABLED, v);
            v.getSupport().removePropertyChangeListener(AEViewer.EVENT_SYNC_ENABLED, other);
        }
        if (getViewers().remove(v) == false) {
            log.warning("JAERViewer.removeViewer(): " + v + " is not in viewers list");
        } else {
            syncEnableButtons.remove(v.getSyncEnabledCheckBoxMenuItem());
        }
        boolean en = true; //viewers.size()>1? true:false;
        for (AbstractButton bb : syncEnableButtons) {
            bb.setEnabled(en);
        }
        rebindPlaybackControlsOnAllViewers();
        refreshViewerTitles();
        refreshWaitingWelcomeOverlays();
    }

    /** WAITING overlays list the same camera claims as the Interface menu. */
    private void refreshWaitingWelcomeOverlays() {
        for (AEViewer v : viewers) {
            if (v.getPlayMode() == AEViewer.PlayMode.WAITING) {
                v.showWelcomeOverlay();
            }
        }
    }

    /**
     * @return collection of viewers we manage
     */
    public ArrayList<AEViewer> getViewers() {
        return viewers;
    }

    public int getNumViewers() {
        return viewers.size();
    }

    public int maxViewersForRecording(int deviceCount) {
        return net.sf.jaer.eventio.aedat4.Aedat4PlaybackAssignment.maxViewers(deviceCount);
    }

    /** File → New uses {@code deviceCount} 0 (cap {@link #SOFT_MAX_VIEWERS}). */
    public boolean canCreateViewer(int recordingDeviceCount) {
        return viewers.size() < maxViewersForRecording(recordingDeviceCount);
    }

    /**
     * New window for leftover muxed streams. Returns null at the soft cap
     * unless {@code recordingDeviceCount} is larger.
     */
    public AEViewer createViewerForPlayback(int recordingDeviceCount) {
        if (!canCreateViewer(recordingDeviceCount)) {
            log.warning("not opening another AEViewer (have " + viewers.size()
                    + ", max " + maxViewersForRecording(recordingDeviceCount) + ")");
            return null;
        }
        AEViewer v = new AEViewer(this);
        v.setVisible(true);
        return v;
    }
    File indexFile = null;
    Aedat4FileOutputStream muxedAedat4OutputStream = null;
    /** Serializes mux writes with VCR cassette roll (close old file, open next). */
    public final Object muxedAedat4RollLock = new Object();
    /** Viewers attached to the current muxed AEDAT-4 (excludes idle WAITING). */
    private List<AEViewer> muxedRecordingViewers = new ArrayList<>();
    final String indexFileNameHeader = "JAERViewer-";
    final String indexFileSuffix = AEDataFile.INDEX_FILE_EXTENSION;
    DateFormat recordingFilenameDateFormat = new SimpleDateFormat("yyyy-MM-dd'T'HH-mm-ssZ");

    private String getDateString() {
        String dateString = recordingFilenameDateFormat.format(new Date());
        return dateString;
    }

    /**
     * Creates the index file at location path with timestamped name
     */
    private File createIndexFile(String path) {
        String indexFileName = indexFileNameHeader + getDateString() + indexFileSuffix;
        log.info("createIndexFile " + path + File.separator + indexFileName);
        indexFile = new File(path + File.separator + indexFileName);
        if (indexFile.isFile()) {
            throw new RuntimeException("index file " + indexFile + " already exists");
        }
        return indexFile;
    }

    /**
     * Viewers that should join synchronized recording. Idle {@code WAITING}
     * windows (no live camera / file) are omitted so they do not become empty
     * mux tracks.
     */
    List<AEViewer> viewersForSynchronizedRecording() {
        List<AEViewer> out = new ArrayList<>();
        for (AEViewer v : viewers) {
            if (v == null || v.getChip() == null) {
                continue;
            }
            if (v.getPlayMode() == AEViewer.PlayMode.WAITING) {
                continue;
            }
            out.add(v);
        }
        return out;
    }

    public void startSynchronizedRecording() {
        log.info("starting synchronized recording");

        for (AEViewer v : viewers) {
            v.setPaused(true);
        }

        List<AEViewer> rec = viewersForSynchronizedRecording();
        int skippedWaiting = viewers.size() - rec.size();
        if (skippedWaiting > 0) {
            log.info("synchronized recording skips " + skippedWaiting
                    + " idle WAITING viewer(s); recording " + rec.size());
        }
        if (rec.isEmpty()) {
            log.warning("synchronized recording: no LIVE/PLAYBACK viewers (idle WAITING windows are not recorded)");
            AEViewer parent = viewers.isEmpty() ? null : viewers.get(0);
            JOptionPane.showMessageDialog(parent,
                    "No cameras are running. Idle WAITING windows are not recorded.",
                    "Recording", JOptionPane.INFORMATION_MESSAGE);
            for (AEViewer v : viewers) {
                v.setPaused(false);
            }
            recordingEnabled = false;
            return;
        }

        boolean aedzBlocked = false;
        for (AEViewer v : rec) {
            if (AEDataFile.DATA_FILE_VERSION_NUMBER_AEDZ.equals(v.getRecordingDataFileVersion())
                    && AEViewer.aedzOmitsImuOrFrames(v.getChip())) {
                aedzBlocked = true;
                break;
            }
        }
        if (aedzBlocked) {
            AEViewer dialogHost = rec.get(0);
            for (AEViewer v : rec) {
                if (AEViewer.aedzOmitsImuOrFrames(v.getChip())) {
                    dialogHost = v;
                    break;
                }
            }
            if (!dialogHost.confirmSwitchAedzToAedat4()) {
                log.warning("synchronized AEDZ recording canceled: IMU/frames would not be stored");
                for (AEViewer v : viewers) {
                    v.setPaused(false);
                }
                recordingEnabled = false;
                return;
            }
            for (AEViewer v : rec) {
                v.setRecordingDataFileVersion(AEDataFile.DATA_FILE_VERSION_NUMBER_AEDAT4);
            }
            log.info("synchronized recording switched from AEDZ to AEDAT-4 so IMU/frames are stored");
        }

        for (AEViewer v : rec) {
            v.zeroTimestamps();
        }

        boolean muxAedat4 = rec.size() > 1
                && AEDataFile.DATA_FILE_VERSION_NUMBER_AEDAT4.equals(rec.get(0).getRecordingDataFileVersion());
        if (muxAedat4) {
            if (!startMuxedAedat4Recording(rec)) {
                for (AEViewer v : viewers) {
                    v.setPaused(false);
                }
                recordingEnabled = false;
                return;
            }
        } else {
            if (rec.size() > 1) {
                log.info("synchronized recording uses per-file + .aeidx (format is not AEDAT-4)");
            }
            for (AEViewer v : rec) {
                v.startRecording();
            }
        }
        for (AEViewer v : viewers) {
            v.setPaused(false);
        }

        recordingEnabled = true;
    }

    private boolean startMuxedAedat4Recording(List<AEViewer> rec) {
        muxedRecordingViewers = new ArrayList<>(rec);
        AEViewer first = rec.get(0);
        List<Aedat4CameraTrack> tracks = new ArrayList<>();
        List<RecordingFilename.DeviceToken> tokens = new ArrayList<>();
        int i = 0;
        for (AEViewer v : rec) {
            RecordingConfigurationSnapshot snap = RecordingConfigurationSnapshot.captureFromChip(v.getChip());
            if (v.getChip() != null) {
                v.getChip().setRecordingConfigurationSnapshot(snap);
            }
            tracks.add(Aedat4CameraTrack.fromChip(v.getChip(), snap, i));
            tokens.add(RecordingFilename.tokenFromChip(v.getChip()));
            i++;
        }
        String base = RecordingFilename.muxedAedat4Base(tokens, new Date());
        File pending = first.takePendingRecordingStartFile();
        File file = pending != null
                ? pending
                : RecordingFilename.uniqueFile(first.lastRecordingFolder, base,
                        AEDataFile.DATA_FILE_EXTENSION_AEDAT4);
        if (pending != null) {
            file = OutputFilename.ensureExtension(file, "aedat4", "aedat4");
        }
        try {
            FileOutputStream fos = new FileOutputStream(file);
            long baseUs = System.currentTimeMillis() * 1000L;
            muxedAedat4OutputStream = new Aedat4FileOutputStream(fos, tracks, first.getAedat4Compression(), baseUs,
                    first.aedat4LossyTimeShiftForRecording(), first.aedat4LossyCollapseForRecording());
            int idx = 0;
            for (AEViewer v : rec) {
                v.attachSharedAedat4Recording(muxedAedat4OutputStream, file, idx, idx == 0, tracks.get(idx).snapshot);
                idx++;
            }
            log.info("muxed AEDAT-4 recording " + file.getAbsolutePath() + " cameras=" + tracks.size());
            return true;
        } catch (IOException e) {
            log.log(java.util.logging.Level.WARNING, "muxed AEDAT-4 open failed: " + e, e);
            muxedAedat4OutputStream = null;
            muxedRecordingViewers = new ArrayList<>();
            for (AEViewer v : rec) {
                if (v.getChip() != null) {
                    v.getChip().setRecordingConfigurationSnapshot(null);
                }
            }
            return false;
        }
    }

    public boolean isMuxedAedat4Recording() {
        return muxedAedat4OutputStream != null;
    }

    /**
     * Silent VCR cassette roll for the shared mux file. Caller should hold
     * {@link #muxedAedat4RollLock} when coming from a view loop write.
     */
    public void rollMuxedAedat4Cassette() {
        synchronized (muxedAedat4RollLock) {
            if (muxedAedat4OutputStream == null || muxedRecordingViewers.isEmpty()) {
                return;
            }
            AEViewer owner = muxedRecordingViewers.get(0);
            RecordingVcrSession session = owner.recordingVcrSession();
            if (session == null || !owner.isRecordingEnabled()) {
                return;
            }
            if (session.isFiniteComplete()) {
                log.info("VCR mux finite cassette count reached ("
                        + session.getRotateKeep() + "), stopping");
                stopSynchronizedRecording(true);
                return;
            }
            File sessionDir = session.getSessionDir();
            if (!RecordingDiskSpace.hasEnoughSpace(sessionDir)) {
                long free = RecordingDiskSpace.usableBytes(sessionDir);
                log.warning("VCR mux roll aborted: free space "
                        + RecordingDiskSpace.formatBytes(free)
                        + " below " + RecordingDiskSpace.minFreeSpaceLabel());
                stopSynchronizedRecording(true);
                return;
            }
            List<Aedat4CameraTrack> oldTracks = muxedAedat4OutputStream.getTracks();
            long sessionBaseUs = muxedAedat4OutputStream.getBaseUnixUs();
            int compression = owner.getAedat4Compression();
            List<Aedat4CameraTrack> tracks = new ArrayList<>(oldTracks);
            log.info("VCR mux cassette time reached, rolling to next file");
            try {
                owner.closeRecordingWritersKeepingEnabled();
                session.closeCurrentCassette();
                File next = session.openNextCassette();
                FileOutputStream fos = new FileOutputStream(next);
                muxedAedat4OutputStream = new Aedat4FileOutputStream(fos, tracks, compression, sessionBaseUs,
                        owner.aedat4LossyTimeShiftForRecording(), owner.aedat4LossyCollapseForRecording());
                int idx = 0;
                for (AEViewer v : muxedRecordingViewers) {
                    v.rebindMuxedAedat4AfterVcrRoll(muxedAedat4OutputStream, next, idx, idx == 0);
                    idx++;
                }
                log.info("VCR mux rolled to " + next.getAbsolutePath() + " cameras=" + tracks.size());
            } catch (IOException e) {
                log.log(Level.WARNING, "VCR mux cassette roll failed: " + e, e);
                stopSynchronizedRecording(true);
            }
        }
    }

    public void stopSynchronizedRecording() {
        stopSynchronizedRecording(true);
    }

    /**
     * @param offerSave true shows Save As; false closes and deletes temp files
     */
    public void stopSynchronizedRecording(boolean offerSave) {
        log.info("stopping synchronized recording" + (offerSave ? "" : " (discard)"));
        if (!viewers.isEmpty()) {
            viewers.get(0).aePlayer.pause();
        }

        if (muxedAedat4OutputStream != null) {
            List<AEViewer> rec = muxedRecordingViewers.isEmpty()
                    ? viewersForSynchronizedRecording() : muxedRecordingViewers;
            AEViewer owner = rec.isEmpty() ? viewers.get(0) : rec.get(0);
            for (AEViewer v : viewers) {
                if (v != owner) {
                    v.detachSharedAedat4RecordingWithoutClose();
                }
            }
            File f = owner.stopRecording(offerSave);
            muxedAedat4OutputStream = null;
            muxedRecordingViewers = new ArrayList<>();
            if (!offerSave && f != null && f.exists()) {
                if (!f.delete()) {
                    log.warning("Couldn't delete discarded muxed recording " + f);
                }
            } else if (f != null && f.exists()) {
                for (AEViewer v : viewers) {
                    v.getRecentFiles().addFile(f);
                }
            }
            if (!viewers.isEmpty()) {
                viewers.get(0).aePlayer.resume();
            }
            recordingEnabled = false;
            return;
        }

        FileWriter writer = null;
        boolean writingIndex = false;
        try {
            List<AEViewer> rec = viewersForSynchronizedRecording();
            if (rec.isEmpty()) {
                rec = viewers;
            }
            for (AEViewer v : rec) {
                File f = v.stopRecording(offerSave && rec.size() == 1); // only confirm filename if there is only a single viewer
                if (f == null) {
                    log.warning("something is wrong; the recording file is null when you tried to stop recording data. Ignoring this AEViewer instance. \nYou may be trying to do synchronized recording when using only a single AEViewer. \n Disable this functionality from the menu File/Synchronize AEViewer recording/playback");
                    continue;
                }
                log.info("Stopped recording to file " + f);
                if (!offerSave) {
                    if (f.exists() && !f.delete()) {
                        log.warning("Couldn't delete discarded recording " + f);
                    }
                    continue;
                }
                if (f.exists()) { // if not cancelled
                    if (rec.size() > 1) {

                        if (writer == null) {
                            writingIndex = true;
                            createIndexFile(f.getParent());
                            writer = new FileWriter(indexFile);
                        }
                        writer.write(f.getName() + "\n");//  .getPath()+"\n");
                    }
                }
            }
            if ((rec.size() > 1) && writingIndex) {
                writer.close();
            }
            if (indexFile != null) {
                for (AEViewer v : viewers) {
                    v.getRecentFiles().addFile(indexFile);
                }
                log.info("Saved index file " + indexFile.getCanonicalPath());
            }
        } catch (IOException e) {
            log.warning("creating index file " + indexFile);
            e.printStackTrace();
        }
        if (!viewers.isEmpty()) {
            viewers.get(0).aePlayer.resume();
        }

        recordingEnabled = false;
    }

    public void toggleSynchronizedRecording() {
        toggleSynchronizedRecording(false);
    }

    public void toggleSynchronizedRecording(boolean forceSetupDialog) {
        //TODO - unchecking synchronized recording in AEViewer still comes here and records synchronized
        if (recordingEnabled) {
            stopSynchronizedRecording();
            return;
        }
        AEViewer host = viewers.isEmpty() ? null : viewers.get(0);
        List<AEViewer> rec = viewersForSynchronizedRecording();
        if (!rec.isEmpty()) {
            host = rec.get(0);
        }
        if (!RecordingSetupDialog.confirmIfNeeded(host, rec.isEmpty() ? null : rec, forceSetupDialog)) {
            if (recordingEnabled) {
                return;
            }
            if (host != null) {
                host.fixRecordingControls();
            }
            return;
        }
        if (!recordingEnabled) {
            startSynchronizedRecording();
        }
    }

    public void zeroTimestamps() {
//        if(!isElectricalSyncEnabled()){
        log.info("JAERViewer.zeroTimestamps(): zeroing timestamps on all AEViewers");
        for (AEViewer v : viewers) {
            v.zeroTimestamps();

        }
//        }else{
//            log.warning("JAERViewer.zeroTimestamps(): electricalSyncEnabled, not resetting all viewer device timestamps");
//        }
    }
//    public class ViewerAction extends AbstractAction{
//        AEViewer viewer;
//        public ViewerAction(AEViewer viewer){
//            this.viewer=viewer;
//        }
//        public void actionPerformed(ActionEvent e){
//            throw new UnsupportedOperationException("this Action doesn't do anything, use subclass");
//        }
//    }
    File logIndexFile;

    /**
     * this action toggles recording, possibly for all viewers depending on
     * switch
     */
    public class ToggleRecordingAction extends AbstractAction {

        AEViewer viewer; // to find source of recording action

        public ToggleRecordingAction(AEViewer viewer) {
            this.viewer = viewer;
            putValue(NAME, "Start recording");
            putValue(SHORT_DESCRIPTION,
                    "Start or stop recording (L). File → Start recording data always opens the setup dialog.");
            putValue(ACCELERATOR_KEY, KeyStroke.getKeyStroke(KeyEvent.VK_L, 0));
            putValue(MNEMONIC_KEY, KeyEvent.VK_L);
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            if (shouldIgnoreAccidentalRecordingToggleKey()) {
                log.info("Ignoring L key after marker jump (j/k); use the recording button to start recording");
                if (viewer != null) {
                    viewer.showActionText("L ignored after j/k (use recording button)");
                }
                return;
            }
            if (isSyncEnabled()) {
                boolean forceSetup = RecordingSetupDialog.isExplicitFileMenuStart(e);
                toggleSynchronizedRecording(forceSetup);
                if (recordingEnabled) {
                    putValue(NAME, "Stop recording");
                } else if (viewers.get(0).getPlayMode() == AEViewer.PlayMode.PLAYBACK) {
                    putValue(NAME, "Start re-recording");
                } else {
                    putValue(NAME, "Start recording");
                }
                log.info("recordingEnabled=" + recordingEnabled);
            } else {
                viewer.toggleRecording(RecordingSetupDialog.isExplicitFileMenuStart(e));
            }
        }

        /**
         * True when L was pressed during playback after a j/k marker jump.
         * Mouse clicks on the recording button or menu still start recording.
         */
        private boolean shouldIgnoreAccidentalRecordingToggleKey() {
            if (viewer == null || viewer.isRecordingEnabled()) {
                return false;
            }
            if (viewer.getPlayMode() != AEViewer.PlayMode.PLAYBACK) {
                return false;
            }
            // j/k menu accelerators are bound to the viewer's local AEPlayer, not SyncPlayer.
            AbstractAEPlayer player = viewer.aePlayer;
            if (player == null || !player.isIgnoreRecordingToggleKey()) {
                return false;
            }
            AWTEvent ev = EventQueue.getCurrentEvent();
            if (!(ev instanceof KeyEvent)) {
                return false;
            }
            KeyEvent ke = (KeyEvent) ev;
            if (ke.getModifiersEx() != 0) {
                return false;
            }
            return ke.getKeyCode() == KeyEvent.VK_L
                    || ke.getKeyChar() == 'l'
                    || ke.getKeyChar() == 'L';
        }
    }

    /**
     * Toggles player synchronization over all viewers.
     *
     */
    public class ToggleSyncEnabledAction extends AbstractAction {

        public ToggleSyncEnabledAction() {
            String name = "Synchronize AEViewer recording/playback";
            putValue(NAME, name);
            putValue(SHORT_DESCRIPTION, "<html>When enabled, multiple viewer recording and playback are synchronized. <br>Does not affect timestamp synchronization except to send timestamp reset to all viewers."
                    + "<br>Device electrical synchronization is independent of this setting.");
            putValue(Action.SELECTED_KEY, isSyncEnabled());
        }

        @Override
        public void actionPerformed(ActionEvent e) {
            boolean next;
            if (e != null && e.getSource() instanceof AbstractButton) {
                next = ((AbstractButton) e.getSource()).isSelected();
            } else {
                next = !isSyncEnabled();
            }
            setSyncEnabled(next);
        }
    }
    
    /** Returns true if any AEViewer (or its HardwareConfiguration or FilterSetting) windows are active, i.e. has focus
     * 
     * @return true if some jAER window has focus
     */
    public boolean isAnyWindowActive(){
        for(AEViewer v:viewers){
            if(v.isAnyWindowActive()){
                return true;
            }
        }
        return false;
    }

    /**
     * Controls whether multiple viewers are synchronized for recording and
     * playback.
     *
     * @return true if sychronized.
     */
    public boolean isSyncEnabled() {
        return syncEnabled;
    }

    private static boolean loadSyncEnabledPref() {
        Preferences ae = JaerConstants.PREFS_ROOT.node("AEViewer");
        if (ae.get("syncEnabled", null) != null) {
            return ae.getBoolean("syncEnabled", false);
        }
        return prefs.getBoolean("JAERViewer.syncEnabled", false);
    }

    /**
     * Controls whether multiple viewers are synchronized for recording and
     * playback. Unchanged values return without firing so sibling
     * {@link AEViewer#EVENT_SYNC_ENABLED} listeners cannot loop. Persists on
     * the shared AEViewer prefs node and {@code JAERViewer.syncEnabled}.
     *
     * @param syncEnabled true to be synchronized.
     */
    public void setSyncEnabled(boolean syncEnabled) {
        if (this.syncEnabled == syncEnabled) {
            return;
        }
        boolean old = this.syncEnabled;
        this.syncEnabled = syncEnabled;
        prefs.putBoolean("JAERViewer.syncEnabled", syncEnabled);
        JaerConstants.PREFS_ROOT.node("AEViewer").putBoolean("syncEnabled", syncEnabled);
        toggleSyncEnabledAction.putValue(Action.SELECTED_KEY, syncEnabled);
        for (AbstractButton b : syncEnableButtons) {
            b.setSelected(syncEnabled);
        }
        for (AEViewer v : viewers) {
            v.applySyncEnabledUi(syncEnabled);
            v.bindPlaybackControlsToActivePlayer();
            v.refreshPlaybackAccumulationControls();
            v.getSupport().firePropertyChange(AEViewer.EVENT_SYNC_ENABLED, old, syncEnabled);
        }
        if (syncEnabled && syncPlayer != null) {
            syncPlayer.rebuildPlayingViewersFromOpenPlayback();
            syncPlayer.enforceSynchronizedPlaybackContract();
        }
    }

    /** Playback Pause/Space follows SyncPlayer when sync is on and there are 2+ viewers. */
    void rebindPlaybackControlsOnAllViewers() {
        for (AEViewer v : viewers) {
            v.bindPlaybackControlsToActivePlayer();
        }
    }

    public void pause() {
        log.info("this pause shouldn't normally be called");
    }

    /**
     * True when File → Synchronize is on and at least two viewers are in
     * PLAYBACK. Those viewers must share CountDuration slices and a rendering
     * FPS so they paint the same event-time window together.
     */
    public boolean isSynchronizedPlayback() {
        if (!syncEnabled || viewers.size() < 2) {
            return false;
        }
        int n = 0;
        for (AEViewer v : viewers) {
            if (v.getPlayMode() == AEViewer.PlayMode.PLAYBACK) {
                n++;
            }
        }
        return n >= 2;
    }

    /**
     * LEFT/RIGHT and Preferences FPS apply to every playback viewer in a sync
     * group. Writes each chip's FrameRater prefs.
     */
    public void setDesiredFrameRateForSyncedPlayback(float fps) {
        for (AEViewer v : viewers) {
            if (v.getPlayMode() == AEViewer.PlayMode.PLAYBACK
                    || (syncPlayer != null && syncPlayer.getPlayingViewers().contains(v))) {
                v.applySyncedDesiredFrameRate(fps);
            }
        }
    }

    public SyncPlayer getSyncPlayer() {
        return syncPlayer;
    }

    /**
     * @return true if boards are electrically connected and this connection
     * synchronizes the local timestamp value
     */
    /*public boolean isElectricalSyncEnabled(){
    return electricalTimestampResetEnabled;
    }*/
 /* public void setElectricalSyncEnabled(boolean b) {
    electricalTimestampResetEnabled=b;
    prefs.putBoolean("JAERViewer.electricalTimestampResetEnabled",electricalTimestampResetEnabled);
    for(AEViewer v:viewers){
    v.getElectricalSyncEnabledCheckBoxMenuItem().setSelected(b);
    }
    }*/
    public boolean isPlayBack() {
        return playBack;
    }

    public void setPlayBack(boolean playBack) {
        this.playBack = playBack;
    }

    /**
     * The main launcher for AEViewer's.
     *
     * @param args optional recorded AE data filename, and/or {@code -Dname=value}
     * flags (applied via {@link System#setProperty} when a shell passed them as
     * app args instead of JVM args — common with unquoted {@code -D} in PowerShell)
     */
    public static void main(String[] args) {
        StartupProfiler.mark("main");
        final String[] fileArgs = applyLauncherArgsAsSystemProperties(args);
        // Before Toolkit: JDK 17+ on X11 otherwise stays at scale 1 when GNOME
        // does not export GDK_SCALE, and menus stay unreadably small on HiDPI.
        net.sf.jaer.util.LinuxUiScale.applyIfUnset();
        // Before first Logger (and FileHandler): ensure ${java.io.tmpdir}/jaer exists.
        net.sf.jaer.util.JaerTmpdir.get();
        StartupProfiler.mark("after JaerTmpdir");

        Thread.UncaughtExceptionHandler handler = new LoggingThreadGroup("jAER UncaughtExceptionHandler");
        Thread.setDefaultUncaughtExceptionHandler(handler);
        try {
            Toolkit.getDefaultToolkit().getSystemEventQueue().push(new EventQueue() {
                @Override
                protected void dispatchEvent(AWTEvent event) {
                    try {
                        super.dispatchEvent(event);
                    } catch (Throwable t) {
                        // Defer so LoggingWindow is shown after this failed event, not inside dispatchEvent.
                        final Thread thread = Thread.currentThread();
                        EventQueue.invokeLater(() -> handler.uncaughtException(thread, t));
                    }
                }
            });
        } catch (Exception e) {
            System.err.println("Could not install EDT exception handler: " + e);
        }

        //init static fields
        log = Logger.getLogger("net.sf.jaer");
        net.sf.jaer.util.LinuxUiScale.logResult(log);

        final java.awt.SplashScreen splash = java.awt.SplashScreen.getSplashScreen();
        if (splash != null && SplashStartupAbort.isLogOverlayEnabled()) {
            new SplashHandler(splash);
        } else if (splash != null) {
            log.info("Java splash present; log overlay off (-Djaer.splashLogOverlay=true to enable)");
        }
        log.info("jAERViewer starting up");
        JaerConstants.getBuildVersion();
        StartupProfiler.mark("after Logger init / splash");
        final File launchFile = fileArgs.length > 0
                ? net.sf.jaer.util.Install4jFileOpen.parseLaunchArgument(fileArgs[0]) : null;
        if (net.sf.jaer.util.Install4jFileOpen.tryHandoffToLiveInstance(launchFile)) {
            log.info("Asked the already-running jAER to open " + launchFile.getAbsolutePath());
            System.exit(0);
        }
        net.sf.jaer.util.Install4jFileOpen.register();
        if (!confirmStartIfPossiblyAlreadyRunning()) {
            System.exit(0);
        }
        StartupProfiler.mark("after confirmStartIfPossiblyAlreadyRunning");
        SplashStartupAbort.install();
        Thread tfClasspath = new Thread(
                net.sf.jaer.util.TensorFlowNativeSupport::installDownloadedJarsOnClasspath,
                "jaer-tf-classpath");
        tfClasspath.setDaemon(true);
        tfClasspath.start();
        StartupProfiler.mark("after TensorFlowNativeSupport classpath queued");
        log.info("java.version=" + System.getProperty("java.version") + "  java.vm.version=" + System.getProperty("java.vm.version") + " user.dir=" + System.getProperty("user.dir"));
        net.sf.jaer.util.MemoryDiagnostics.maybeStartPeriodicLogging(log);
        log.info("Java logging is configured by the command line option -Djava.util.logging.config.file=<filename>."
                + " \nThe current value of java.util.logging.config.file is " + System.getProperty("java.util.logging.config.file")
                + "\nEdit this file to configure logging."
                + "\njava.io.tmpdir=" + System.getProperty("java.io.tmpdir")
                + "\njaer.tmpdir=" + net.sf.jaer.util.JaerTmpdir.get().getAbsolutePath()
                + "\nhs_err=" + net.sf.jaer.util.JaerIssueReporter.configuredErrorFileOrFallback());
        log.info("Preferences come from root located at " + prefs.absolutePath());
        Logger root = log;
        while (root.getParent() != null) {
            root = root.getParent(); // find root logger
        }
        log.info("logging configuration read from java.util.logging.config.file=" + System.getProperty("java.util.logging.config.file"));
        for (Handler h : root.getHandlers()) {
            log.info(String.format("Handler %s logging with Level=%s", h, h.getLevel()));
//            if (h instanceof ConsoleHandler) {
//                log.info("debug logging to console with Level=" + ((ConsoleHandler) h).getLevel());
//            } else if (h instanceof FileHandler) {
//                log.info("debug logging to file with Level=" + ((FileHandler) h).getLevel() + " to file (see config file for location)");
//            } else {
//                log.info("debug logging to handler that is not ConsoleHandler or FileHandler using " + h);
//            }
        }

        if (launchFile != null) {
            log.info("starting with file=" + launchFile.getAbsolutePath() + " in working directory=" + System.getProperty("user.dir"));
            // Windows file association / double-click passes the path as argv[0].
            // Linux desktop Exec=%U may pass file://; parseLaunchArgument already resolved that.
            // AEViewer registers itself in JAERViewer before setAeChipClass finishes,
            // so waiting only for getNumViewers()>0 races and startPlayback hits a null chip.
            net.sf.jaer.util.Install4jFileOpen.openOnViewer(new JAERViewer(), launchFile);
        } else {
            if (fileArgs.length > 0) {
                log.warning("Ignoring non-file launch argument \"" + fileArgs[0]
                        + "\" (from PowerShell quote -D flags, use --%, or set JAER_JVM_ARGS)");
            } else {
                log.info("starting with no file arguments in working directory=" + System.getProperty("user.dir"));
            }
            StartupProfiler.mark("queue JAERViewer on EDT");
            SwingUtilities.invokeLater(new Runnable() {

                @Override
                public void run() {
                    StartupProfiler.mark("EDT JAERViewer ctor");
                    new JAERViewer();
                    StartupProfiler.mark("EDT JAERViewer ctor returned");
                }
            });
        }

    }

    /**
     * Wait until at least one {@link AEViewer} has finished constructing its
     * {@link net.sf.jaer.chip.AEChip}. Used when opening a file from argv
     * (Windows "Open with" / file association).
     *
     * @param jv top-level viewer manager
     * @param timeoutMs max wait; return null on timeout
     */
    public static AEViewer waitForReadyViewer(JAERViewer jv, long timeoutMs) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + Math.max(0L, timeoutMs);
        while (System.currentTimeMillis() <= deadline) {
            if (jv.getNumViewers() > 0) {
                final AEViewer v = jv.getViewers().get(0);
                if (v != null && v.getChip() != null && jv.getSyncPlayer() != null) {
                    return v;
                }
            }
            Thread.sleep(50);
        }
        return null;
    }

    /**
     * Apply {@code -Dname=value} from the app argument list via
     * {@link System#setProperty}; return remaining file-path args. Also repairs
     * PowerShell mangling of {@code -Djaer.live.bench=true} into
     * {@code .live.bench} + {@code true}.
     */
    static String[] applyLauncherArgsAsSystemProperties(String[] args) {
        if (args == null || args.length == 0) {
            return new String[0];
        }
        final ArrayList<String> files = new ArrayList<>(args.length);
        for (int i = 0; i < args.length; i++) {
            final String a = args[i];
            if (a == null || a.isEmpty()) {
                continue;
            }
            if (a.startsWith("-D") && a.length() > 2) {
                setPropertyFromDashD(a.substring(2));
                continue;
            }
            // PowerShell: -Djaer.live.bench=true → ".live.bench", "true"
            if (a.startsWith(".") && i + 1 < args.length && isLooseTrueFalse(args[i + 1])) {
                final String key = "jaer" + a;
                if (key.startsWith("jaer.")) {
                    System.setProperty(key, args[i + 1]);
                    i++;
                    continue;
                }
            }
            if (a.startsWith("jaer.") && a.indexOf('=') > 0) {
                setPropertyFromDashD(a);
                continue;
            }
            if (a.startsWith("-")) {
                continue; // unknown option, not a data file
            }
            files.add(a);
        }
        return files.toArray(new String[0]);
    }

    private static void setPropertyFromDashD(String nameEqualsValue) {
        final int eq = nameEqualsValue.indexOf('=');
        if (eq <= 0) {
            System.setProperty(nameEqualsValue, "");
            return;
        }
        System.setProperty(nameEqualsValue.substring(0, eq), nameEqualsValue.substring(eq + 1));
    }

    private static boolean isLooseTrueFalse(String s) {
        return "true".equalsIgnoreCase(s) || "false".equalsIgnoreCase(s);
    }

}
