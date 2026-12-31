package net.sf.jaer;

import java.nio.file.Files;
import javax.swing.JButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import net.sf.jaer.JaerUpdaterInstall4j.UpdateMethod;
import org.junit.Test;
import static org.junit.Assert.*;

public class JaerUpdaterInstall4jTest {
    @Test
    public void onlyInstalledCopiesOfferMigration() throws Exception {
        var base = Files.createTempDirectory("jaer-migration-test");
        var deb = Files.createDirectory(base.resolve("deb"));
        var legacy = Files.createDirectory(base.resolve("legacy"));
        try {
            for (var dir : java.util.List.of(deb, legacy)) {
                Files.createDirectories(dir.resolve(".install4j"));
                Files.createFile(dir.resolve(".install4j/i4jparams.conf"));
            }
            Files.createFile(deb.resolve("jaer")).toFile().setExecutable(true);
            assertNull(JaerUpdaterInstall4j.migrationMode(legacy.toFile(), deb.toFile()));
            Files.writeString(deb.resolve(JaerUpdaterInstall4j.PACKAGE_MANAGER_MARKER), "deb\n");
            assertNull(JaerUpdaterInstall4j.migrationMode(base.toFile(), deb.toFile()));
            assertEquals("--auto", JaerUpdaterInstall4j.migrationMode(deb.toFile(), deb.toFile()));
            assertEquals("--from-legacy", JaerUpdaterInstall4j.migrationMode(legacy.toFile(), deb.toFile()));
        } finally {
            try (var paths = Files.walk(base)) {
                for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }

    @Test
    public void releaseNotesOnlyOnFirstReleaseOrUpgrade() {
        assertFalse(JAERViewer.shouldOfferReleaseNotes("3.10.0", "3.9.0"));
        assertFalse(JAERViewer.shouldOfferReleaseNotes("3.10.0", "3.10.0"));
        assertTrue(JAERViewer.shouldOfferReleaseNotes("3.9.0", "3.10.0"));
        assertTrue(JAERViewer.shouldOfferReleaseNotes("", "3.10.0"));
        assertTrue(JAERViewer.shouldOfferReleaseNotes("dev", "3.10.0"));
        assertFalse(JAERViewer.shouldOfferReleaseNotes("3.10.0", "dev"));
    }

    @Test
    public void comparesStableLinuxReleasesNumerically() throws Exception {
        assertTrue(JaerUpdaterInstall4j.newerStableRelease("3.9.9", "3.10.0"));
        assertFalse(JaerUpdaterInstall4j.newerStableRelease("3.10.0", "3.10.0"));
        assertFalse(JaerUpdaterInstall4j.newerStableRelease("3.10.1", "3.10.0"));
    }

    @Test
    public void debUsesReleaseVersionButNeverOffersTheUnixInstaller() throws Exception {
        var result = JaerUpdaterInstall4j.linuxPackageResult("3.10.0", "3.10.1");
        assertTrue(result.updateAvailable);
        assertEquals(UpdateMethod.APT, result.method);
        assertFalse(JaerUpdaterInstall4j.linuxPackageResult("3.10.1", "3.10.1").updateAvailable);
        assertFalse(JaerUpdaterInstall4j.linuxPackageResult("3.10.2", "3.10.1").updateAvailable);
        SwingUtilities.invokeAndWait(() -> {
            // Swing may wrap long lines when serializing the HTML.
            String html = result.toMessage().getText().replaceAll("\\s+", " ");
            assertTrue(html.contains("3.10.1"));
            assertTrue(html.contains("installed jAER from a .deb file"));
            assertTrue(html.contains("package manager (APT)"));
            assertTrue(html.contains("Update with APT"));
            assertTrue(html.contains("Linux .deb"));
            assertFalse(html.contains("Download and install"));
            var installer = new JaerUpdaterInstall4j.UpdateCheckResult("3.10.0", true, "3.10.1", UpdateMethod.INSTALL4J);
            assertTrue(installer.toMessage().getText().replaceAll("\\s+", " ").contains("Download and install"));
        });
    }

    @Test
    public void aptCommandIsSelectableAndTargetsOnlyJaer() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var panel = JaerUpdaterInstall4jDialog.aptCommandPanel();
            var command = (JTextField) panel.getComponent(0);
            assertFalse(command.isEditable());
            assertEquals("sudo apt update && sudo apt install --only-upgrade jaer", command.getText());
            panel.setSize(panel.getPreferredSize());
            panel.doLayout();
            int visibleWidth = command.getWidth() - command.getInsets().left - command.getInsets().right;
            assertTrue("The entire APT command must fit without scrolling",
                    visibleWidth > command.getFontMetrics(command.getFont()).stringWidth(command.getText()));
            assertEquals("Copy APT command", ((JButton) panel.getComponent(1)).getText());
        });
    }

    @Test
    public void rpmUpdatesAreManual() throws Exception {
        var marker = java.nio.file.Files.createTempFile("jaer-package", ".txt");
        try {
            java.nio.file.Files.writeString(marker, "rpm\n");
            var method = JaerUpdaterInstall4j.linuxUpdateMethod(marker.toFile());
            assertEquals(UpdateMethod.RPM, method);
            var result = JaerUpdaterInstall4j.linuxPackageResult("3.10.1", "3.10.2", method);
            SwingUtilities.invokeAndWait(() -> {
                String html = result.toMessage().getText();
                assertTrue(html.contains("DNF"));
                assertFalse(html.contains("APT"));
            });
            java.nio.file.Files.writeString(marker, "deb\n");
            assertEquals(UpdateMethod.APT, JaerUpdaterInstall4j.linuxUpdateMethod(marker.toFile()));
        } finally {
            java.nio.file.Files.deleteIfExists(marker);
        }
    }

    @Test
    public void onlyAnAvailableDebUpdateShowsTheCommand() throws Exception {
        org.junit.Assume.assumeFalse(java.awt.GraphicsEnvironment.isHeadless());
        SwingUtilities.invokeAndWait(() -> {
            for (UpdateMethod method : UpdateMethod.values()) {
                for (boolean available : new boolean[]{true, false}) {
                    var result = new JaerUpdaterInstall4j.UpdateCheckResult("3.10.0", available, "3.10.1", method);
                    var dialog = new JaerUpdaterInstall4jDialog(null, new JaerUpdaterInstall4j(),
                            result.toMessage(), available, method);
                    try {
                        boolean offersApt = available && method == UpdateMethod.APT;
                        assertEquals(offersApt, hasButton(dialog, "Copy APT command"));
                        assertEquals(offersApt, hasButton(dialog, "Update with APT"));
                        assertEquals(available && method == UpdateMethod.INSTALL4J,
                                hasButton(dialog, "Download and install"));
                    } finally {
                        dialog.dispose();
                    }
                }
            }
        });
    }

    private static boolean hasButton(java.awt.Container root, String text) {
        for (var child : root.getComponents()) {
            if (child instanceof JButton button && button.isVisible() && text.equals(button.getText())) {
                return true;
            }
            if (child instanceof java.awt.Container container && hasButton(container, text)) {
                return true;
            }
        }
        return false;
    }

    @Test
    public void recognizesPackageOutsideWorkingDirectory() throws Exception {
        var root = Files.createTempDirectory("jaer-deb-test");
        var marker = root.resolve(JaerUpdaterInstall4j.PACKAGE_MANAGER_MARKER);
        String previous = System.getProperty("install4j.appDir");
        try {
            System.setProperty("install4j.appDir", root.toString());
            Files.writeString(marker, "deb\n");
            assertTrue(new JaerUpdaterInstall4j().isPackageManagedInstall());
        } finally {
            if (previous == null) {
                System.clearProperty("install4j.appDir");
            } else {
                System.setProperty("install4j.appDir", previous);
            }
            Files.deleteIfExists(marker);
            Files.delete(root);
        }
    }
}
