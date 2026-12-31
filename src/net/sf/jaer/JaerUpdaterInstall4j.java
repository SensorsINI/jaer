/*
 * Copyright (C) 2020 tobid.
 *
 * This library is free software; you can redistribute it and/or
 * modify it under the terms of the GNU Lesser General Public
 * License as published by the Free Software Foundation; either
 * version 2.1 of the License, or (at your option) any later version.
 *
 * This library is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with this library; if not, write to the Free Software
 * Foundation, Inc., 51 Franklin Street, Fifth Floor, Boston,
 * MA 02110-1301  USA
 */
package net.sf.jaer;

import com.install4j.api.context.UserCanceledException;
import com.install4j.api.launcher.ApplicationLauncher;
import com.install4j.api.launcher.Variables;
import com.install4j.api.update.ApplicationDisplayMode;
import com.install4j.api.update.UpdateChecker;
import com.install4j.api.update.UpdateDescriptor;
import com.install4j.api.update.UpdateDescriptorEntry;
import java.io.File;
import java.io.IOException;
import java.lang.module.ModuleDescriptor.Version;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import java.util.prefs.Preferences;
import javax.swing.JFrame;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import net.sf.jaer.util.MessageWithLink;

/**
 * Handles self update with install4j. Based on HelloGui.java from install4j
 * samples.
 *
 * @author Tobi Delbruck (tobi@ini.uzh.ch)
 *
 */
public class JaerUpdaterInstall4j {

    /** Set true to always run update check; remember to revert false for production. */
    public static final boolean DEBUG = false;
    private static final Logger log = Logger.getLogger("net.sf.jaer");
    private static final Preferences prefs = JaerConstants.PREFS_ROOT;
    public static String INSTALL4J_UPDATES_URL = "https://raw.githubusercontent.com/SensorsINI/jaer/master/updates.xml";
    /** install4j Screens &amp; Actions id of the standalone update downloader. */
    public static final String UPDATER_APPLICATION_ID = "updater";
    /** Marker file in the installation directory written by brew/winget/deb packaging. */
    public static final String PACKAGE_MANAGER_MARKER = ".jaer-packaged-install";
    public static final String RELEASES_URL = "https://github.com/SensorsINI/jaer/releases";
    // Manual fallback only. The graphical path uses the desktop's PackageKit service.
    static final String APT_UPDATE_COMMAND = "sudo apt update && sudo apt install --only-upgrade jaer";

    public enum CheckFreq {
        Daily("days"), Weekly("weeks"), Monthly("months"), Never("never");
        public final String units;

        CheckFreq(String units) {
            this.units = units;
        }
    }
    public final String LAST_CHECK_TIME_KEY = "lastInstall4jCheckTime", CHECK_FREQ_KEY = "install4jCheckFreqKey";
    /** One periodic check per JVM; each AEViewer used to fire this on WINDOW_OPENED. */
    private static final AtomicBoolean periodicCheckStarted = new AtomicBoolean(false);

    /**
     * Automatic check when an AEViewer opens. Only the first window in the
     * process runs it (last-session restore can open several viewers).
     */
    public void maybeDoPeriodicUpdateCheck(JFrame parent) {
        if (!periodicCheckStarted.compareAndSet(false, true)) {
            return;
        }
        offerLinuxMigration();
        CheckFreq checkFreq = getPreferredCheckFrequency();
        if (checkFreq == CheckFreq.Never) {
            log.info("Not checking (CheckFreq is set to Never)");
            return;
        }
        long lastCheckTime = prefs.getLong(LAST_CHECK_TIME_KEY, 0);
        long timeNow = System.currentTimeMillis();
        long timeMsSinceLastCheck = timeNow - lastCheckTime;
        int days = (int) (timeMsSinceLastCheck / (24 * 60 * 60 * 1000));
        int weeks = days / 7;
        int months = weeks / 4;
        int years = weeks / 52;
        log.info(String.format("%,d y, %,d m, %,d w, %,d d since last update check. Check frequency is %s", years, months, weeks, days, checkFreq.toString()));
        switch (checkFreq) {
            case Daily ->
                updateCheck(parent, days, checkFreq);
            case Weekly ->
                updateCheck(parent, weeks, checkFreq);
            case Monthly ->
                updateCheck(parent, months, checkFreq);
        }

    }

    public CheckFreq getPreferredCheckFrequency() {
        CheckFreq checkFreq = CheckFreq.Monthly;
        try {
            checkFreq = CheckFreq.valueOf(prefs.get(CHECK_FREQ_KEY, CheckFreq.Monthly.toString()));
        } catch (Exception e) {
            log.warning(e.toString());
        }
        return checkFreq;
    }

    public void storePreferredCheckFrequency(CheckFreq freq) {
        prefs.put(CHECK_FREQ_KEY, freq.toString());
    }

    private void updateCheck(JFrame parent, int val, CheckFreq freq) {
        if (!DEBUG && val <= 0) {
            log.info(String.format("No update check needed (%d %s since last %s check)", val, freq.units, freq.toString()));
            return;
        }
        log.info(String.format("It has been %d %s since last check for %s check; checking for update", val, freq.units, freq.toString()));
        checkForInstall4jReleaseUpdate(parent, false);
    }

    /**
     * Check for possible release update
     *
     * @param parent the result dialog will be centered over this frame
     * @param interactive true to show dialog on results, false for automatic
     * checks where dialog only shows if there is one available
     */
    public void checkForInstall4jReleaseUpdate(JFrame parent, boolean interactive) {
        log.info(String.format("Check for updates (interactive=%s): install4j sys.version, then %s",
                interactive, INSTALL4J_UPDATES_URL));
        // check if running from installed version of jaer (fails if running from git compiled jaer)
        String currentVersion = "unknown";
        try {
            currentVersion = Variables.getCompilerVariable("sys.version");
            log.info("install4j sys.version=" + currentVersion);
        } catch (Exception e) {
            log.info("No install4j sys.version (" + e + "). Update check needs an installed copy, not ant run / git.");
            if (interactive) {
                JOptionPane.showMessageDialog(parent, "<html> Could not determine current version. <p>To check for updates, you need to install jAER with an install4j installer. <p>(Probably are you running from git compiled development environment): <p>" + e.toString(), "Version check error", JOptionPane.ERROR_MESSAGE);
            }
            if (!DEBUG) {
                return;
            }
        }

        if (interactive) { // interactive check runs in the Swing thread where the user has launched it
            try {
                UpdateCheckResult result = fetchUpdateCheckResult(currentVersion);
                showUpdateResultDialog(parent, result);
                storeUpdateCheckTime();
            } catch (Exception e) {
                log.warning("Could not check for release update: " + e);
                JOptionPane.showMessageDialog(parent, "Could not check for release update: " + e.toString(), "Update check error", JOptionPane.ERROR_MESSAGE);
            }
        } else { // noninteractive (automatic) checks run in separate thread and show result in Swing thread when done
            log.info("starting background thread to check for updates");
            BackgroundUpdateChecker updateChecker = new BackgroundUpdateChecker(parent, currentVersion, this);
            Thread t = new Thread(updateChecker);
            t.start();
        }
    }

    private UpdateCheckResult fetchUpdateCheckResult(String currentVersion) throws IOException, UserCanceledException {
        log.info("Fetching update descriptor " + INSTALL4J_UPDATES_URL);
        UpdateDescriptor updateDescriptor = UpdateChecker.getUpdateDescriptor(INSTALL4J_UPDATES_URL, ApplicationDisplayMode.GUI);
        // Only read version metadata. Older descriptors only have Unix media 37.
        UpdateMethod method = updateMethod();
        if (method == UpdateMethod.APT || method == UpdateMethod.RPM) {
            for (String id : new String[]{"45", "37"}) {
                for (UpdateDescriptorEntry entry : updateDescriptor.getEntries()) {
                    if (id.equals(entry.getTargetMediaFileId())) {
                        return linuxPackageResult(currentVersion, entry.getNewVersion(), method);
                    }
                }
            }
            throw new IOException("No Linux release version in the update descriptor");
        }
        boolean updateAvailable = updateDescriptor.getPossibleUpdateEntry() != null;
        String updateVersion = null;
        if (updateAvailable) {
            UpdateDescriptorEntry updateDescriptorEntry = updateDescriptor.getEntryForCurrentMediaFileId();
            if (updateDescriptorEntry != null) {
                updateVersion = updateDescriptorEntry.getNewVersion();
            }
        }
        log.info(String.format("Update descriptor: current=%s available=%s newVersion=%s",
                currentVersion, updateAvailable, updateVersion));
        return new UpdateCheckResult(currentVersion, updateAvailable, updateVersion, method);
    }

    static boolean newerStableRelease(String installed, String latest) throws IOException {
        try {
            return Version.parse(latest).compareTo(Version.parse(installed)) > 0;
        } catch (IllegalArgumentException e) {
            throw new IOException("Cannot compare jAER versions " + installed + " and " + latest, e);
        }
    }

    enum UpdateMethod { INSTALL4J, APT, RPM, OTHER_PACKAGE_MANAGER }

    UpdateMethod updateMethod() {
        if (!isPackageManagedInstall()) {
            return UpdateMethod.INSTALL4J;
        }
        if (!"Linux".equalsIgnoreCase(System.getProperty("os.name"))) {
            return UpdateMethod.OTHER_PACKAGE_MANAGER;
        }
        return linuxUpdateMethod(new File("/opt/jAER", PACKAGE_MANAGER_MARKER));
    }

    static UpdateMethod linuxUpdateMethod(File marker) {
        try {
            if (marker.isFile() && "rpm".equals(java.nio.file.Files.readString(marker.toPath()).trim())) {
                return UpdateMethod.RPM;
            }
        } catch (IOException e) {
            log.warning("Could not read package marker " + marker + ": " + e);
            return UpdateMethod.OTHER_PACKAGE_MANAGER;
        }
        return UpdateMethod.APT;
    }

    static UpdateCheckResult linuxPackageResult(String current, String latest) throws IOException {
        return linuxPackageResult(current, latest, UpdateMethod.APT);
    }

    static UpdateCheckResult linuxPackageResult(String current, String latest, UpdateMethod method) throws IOException {
        return new UpdateCheckResult(current, newerStableRelease(current, latest), latest, method);
    }

    private void showUpdateResultDialog(JFrame parent, UpdateCheckResult result) {
        JaerUpdaterInstall4jDialog d = new JaerUpdaterInstall4jDialog(parent, this,
                result.toMessage(), result.updateAvailable, result.method);
        d.setVisible(true);
    }

    /**
     * True when this install should be upgraded via winget/brew/apt rather than
     * the in-app install4j downloader.
     */
    public boolean isPackageManagedInstall() {
        // The Debian launcher may be started from an unrelated working directory.
        if (System.getProperty("os.name", "").equalsIgnoreCase("Linux")) {
            var source = JaerUpdaterInstall4j.class.getProtectionDomain().getCodeSource();
            if (source != null && source.getLocation().getPath().endsWith("/opt/jAER/dist/jAER.jar")
                    && new File("/opt/jAER", PACKAGE_MANAGER_MARKER).isFile()) {
                return true;
            }
        }
        File[] roots = {
            new File(System.getProperty("install4j.appDir", ".")),
            new File("."),
            new File(System.getProperty("user.dir", ".")),
        };
        for (File root : roots) {
            if (new File(root, PACKAGE_MANAGER_MARKER).isFile()) {
                log.info("Found " + PACKAGE_MANAGER_MARKER + " under " + root.getAbsolutePath());
                return true;
            }
        }
        String path = new File(".").getAbsolutePath().toLowerCase(Locale.ROOT);
        if (path.contains("caskroom") || path.contains("/cellar/") || path.contains("\\cellar\\")
                || path.contains("windowsapps") || path.contains("winget")) {
            log.info("Installation path looks package-managed: " + path);
            return true;
        }
        return false;
    }

    // A manually launched .sh copy can otherwise keep opening from the old dock pin.
    // Invoke only the system-installed helper, never a file found on PATH.
    static String migrationMode(File appDir, File debDir) {
        if (appDir == null || !new File(appDir, ".install4j/i4jparams.conf").isFile()
                || !new File(debDir, PACKAGE_MANAGER_MARKER).isFile()
                || !new File(debDir, "jaer").canExecute()) {
            return null;
        }
        return appDir.equals(debDir) ? "--auto" : "--from-legacy";
    }

    private static void offerLinuxMigration() {
        if (!"Linux".equals(System.getProperty("os.name")) || java.awt.GraphicsEnvironment.isHeadless()
                || "1".equals(System.getenv("JAER_MIGRATION_CHECKED"))) {
            return;
        }
        File helper = new File("/usr/bin/jaer-migrate");
        if (!helper.canExecute()) {
            return;
        }
        try {
            String location = System.getProperty("install4j.appDir");
            if (location == null) {
                var source = JaerUpdaterInstall4j.class.getProtectionDomain().getCodeSource();
                if (source == null || !source.getLocation().getPath().endsWith("/dist/jAER.jar")) {
                    return;
                }
                location = new File(source.getLocation().toURI()).getParentFile().getParent();
            }
            String mode = migrationMode(new File(location).getCanonicalFile(), new File("/opt/jAER"));
            if (mode != null) {
                ProcessBuilder process = new ProcessBuilder(helper.getPath(), "--auto");
                if ("--from-legacy".equals(mode)) {
                    process.command().add(mode);
                }
                process.inheritIO().start();
            }
        } catch (IOException | java.net.URISyntaxException e) {
            log.warning("Run jaer-migrate --gui to review existing Linux launchers: " + e);
        }
    }

    private static String packageUpdateInstructions(UpdateMethod method) {
        if (method == UpdateMethod.APT) {
            return "You installed jAER from a .deb file, so your system's<br>"
                    + "package manager (APT) handles updates.<p>"
                    + "Click <b>Update with APT</b>. You may need to enter your password.<br>"
                    + "Or close jAER and run the command below in a terminal.<p>"
                    + "If APT can't find the update, install the latest "
                    + "<a href=\"" + RELEASES_URL + "/latest\">Linux .deb</a>.";
        }
        if (method == UpdateMethod.RPM) {
            return "Download the <a href=\"" + RELEASES_URL + "/latest\">latest Fedora RPM</a>. "
                    + "Close jAER, then install that file with DNF.<p>"
                    + "This standalone package requires a manual update for each release.";
        }
        return "Update with <code>winget upgrade SensorsINI.jAER</code> or "
                + "<code>brew upgrade --cask jaer</code>.";
    }

    /**
     * Launch the install4j standalone update downloader, then quit jAER when
     * the downloader is ready to run the new installer.
     */
    public void launchUpdateDownloader(JFrame parent) {
        UpdateMethod method = updateMethod();
        if (method != UpdateMethod.INSTALL4J) {
            JOptionPane.showMessageDialog(parent,
                    new MessageWithLink("This copy of jAER was installed with a package manager.<p>"
                    + packageUpdateInstructions(method)
                    + (method == UpdateMethod.APT ? "<p><code>" + APT_UPDATE_COMMAND.replace("&", "&amp;") + "</code>" : "")),
                    "Update via package manager", JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        try {
            log.info("Launching install4j update downloader id=" + UPDATER_APPLICATION_ID);
            ApplicationLauncher.launchApplication(UPDATER_APPLICATION_ID, null, false, new ApplicationLauncher.Callback() {
                @Override
                public void exited(int exitValue) {
                    log.info("Update downloader exited with " + exitValue);
                }

                @Override
                public void prepareShutdown() {
                    log.info("Update downloader requested jAER shutdown so the new installer can replace files");
                    System.exit(0);
                }
            });
        } catch (IOException e) {
            log.warning("Could not start update downloader: " + e);
            JOptionPane.showMessageDialog(parent,
                    "<html>Could not start the update downloader.<p>"
                    + "Download the installer for your OS from "
                    + "<a href=\"" + RELEASES_URL + "\">jAER releases</a> instead.<p>"
                    + e.toString(),
                    "Update downloader error", JOptionPane.ERROR_MESSAGE);
        }
    }

    private class BackgroundUpdateChecker implements Runnable {

        final JFrame parent;
        final String currentVersion;
        final JaerUpdaterInstall4j updater;

        public BackgroundUpdateChecker(JFrame parent, String currentVersion, JaerUpdaterInstall4j updater) {
            this.parent = parent;
            this.currentVersion = currentVersion;
            this.updater = updater;
        }

        @Override
        public void run() {
            try {
                UpdateCheckResult result = fetchUpdateCheckResult(currentVersion);
                storeUpdateCheckTime();
                if (!result.updateAvailable) {
                    log.info("No install4j release update available (current " + currentVersion + ")");
                    return;
                }
                SwingUtilities.invokeLater(() -> {
                    showUpdateResultDialog(parent, result);
                });
            } catch (IOException | UserCanceledException e) {
                log.warning(String.format("Could not check for update: %s", e.toString()));
            }
        }
    }

    private void storeUpdateCheckTime() {
        prefs.putLong(LAST_CHECK_TIME_KEY, System.currentTimeMillis());
    }

    static final class UpdateCheckResult {
        final String currentVersion;
        final boolean updateAvailable;
        final String updateVersion;
        final UpdateMethod method;

        UpdateCheckResult(String currentVersion, boolean updateAvailable, String updateVersion, UpdateMethod method) {
            this.currentVersion = currentVersion;
            this.updateAvailable = updateAvailable;
            this.updateVersion = updateVersion;
            this.method = method;
        }

        MessageWithLink toMessage() {
            if (!updateAvailable) {
                return new MessageWithLink("<html>No update available;<br> you are running current release " + currentVersion
                        + "<p>See <a href=\"" + RELEASES_URL + "\">jAER releases</a>");
            }
            String ver = updateVersion != null ? updateVersion : "a newer build";
            if (method == UpdateMethod.APT) {
                return new MessageWithLink("You have jAER " + currentVersion + ". <b>jAER " + ver
                        + " is available.</b><p>" + packageUpdateInstructions(method));
            }
            if (method == UpdateMethod.OTHER_PACKAGE_MANAGER || method == UpdateMethod.RPM) {
                return new MessageWithLink("<html>Current version: " + currentVersion + "<p>Update " + ver
                        + " is available.<p>" + packageUpdateInstructions(method)
                        + "<p>See <a href=\"" + RELEASES_URL + "\">jAER releases</a>.");
            }
            return new MessageWithLink("<html>Current version: " + currentVersion + "<p>Update " + ver
                    + " is available (~300&nbsp;MB download).<p>Choose <b>Download and install</b> to fetch the installer for this OS, quit jAER, and run it. "
                    + "Or see <a href=\"" + RELEASES_URL + "\">jAER releases</a>.");
        }
    }

}
