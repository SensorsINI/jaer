package net.sf.jaer.util;

import static org.junit.Assert.*;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.prefs.Preferences;
import javax.swing.JFileChooser;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.SwingUtilities;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import nrv.usb.NRVRegisterSetting;
import nrv.usb.NRVSettingsParser;

public class JaerUserFilesTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void legacyInstallerAndCheckoutStaySeparate() throws Exception {
        Path home = temp.newFolder().toPath();
        Path app = temp.newFolder().toPath();
        Path normal = home.resolve("jAER");
        Path alternate = home.resolve("jAER-Data");
        assertEquals(normal, JaerUserFiles.dataRoot(home, app));
        assertEquals(alternate, JaerUserFiles.dataRoot(home, normal));
        Files.createDirectories(normal.resolve(".install4j"));
        assertEquals(alternate, JaerUserFiles.dataRoot(home, app));
        Files.delete(normal.resolve(".install4j"));
        Files.createDirectory(normal.resolve(".git"));
        assertEquals(alternate, JaerUserFiles.dataRoot(home, app));
        Files.delete(normal.resolve(".git"));
        Files.createDirectory(alternate);
        assertEquals(alternate, JaerUserFiles.dataRoot(home, app));
    }

    @Test public void failedExportKeepsPreviousContents() throws Exception {
        File file = temp.newFile("biases.XML");
        assertEquals(file, JaerUserFiles.xmlFile(file));
        Files.writeString(file.toPath(), "previous");
        assertThrows(IOException.class, () -> JaerUserFiles.save(file, stream -> {
            stream.write(1);
            throw new IOException("interrupted export");
        }));
        assertEquals("previous", Files.readString(file.toPath()));
        assertEquals(1, temp.getRoot().list().length);
        JaerUserFiles.save(file, stream -> stream.write(42));
        assertArrayEquals(new byte[]{42}, Files.readAllBytes(file.toPath()));
    }

    /** Launch with a disposable home and a code source separate from the working directory. */
    @Test public void installedLayout() throws Exception {
        Path home = temp.newFolder("User ü").toPath();
        Path app = temp.newFolder("Program Files").toPath().resolve("jAER.app/Contents/Resources");
        Path dist = Files.createDirectories(app.resolve("dist"));
        String resource = JaerUserFiles.class.getName().replace('.', '/') + ".class";
        Files.createDirectories(dist.resolve(resource).getParent());
        try (var in = JaerUserFiles.class.getResourceAsStream("/" + resource)) {
            Files.copy(in, dist.resolve(resource));
        }
        Path chip = Files.createDirectories(app.resolve("deviceSettings/Camera"));
        Path filters = Files.createDirectory(app.resolve("filterSettings"));
        Path nrv = Files.createDirectory(app.resolve("deviceSettings/NRV"));
        Files.writeString(chip.resolve("default.xml"), "factory");
        Files.writeString(filters.resolve("chain.xml"), "factory");
        Files.writeString(nrv.resolve("preset.txt"), "factory");
        Path tmp = temp.newFolder("temp").toPath();
        Path log = temp.newFile("output").toPath();
        boolean posix = app.getFileSystem().supportedFileAttributeViews().contains("posix");
        List<Path> dirs = List.of(chip, filters, nrv, app);
        try {
            if (posix) {
                for (Path dir : dirs) {
                    assertTrue(dir.toFile().setWritable(false, false));
                }
            }
            Process child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                    "-Duser.home=" + home, "-Djava.io.tmpdir=" + tmp, "-Djava.util.prefs.userRoot=" + home,
                    "-cp", dist + File.pathSeparator + System.getProperty("java.class.path"),
                    JaerUserFilesTest.class.getName(), app.toString()).redirectErrorStream(true)
                    .redirectOutput(log.toFile()).start();
            if (!child.waitFor(30, TimeUnit.SECONDS)) {
                child.destroyForcibly();
                fail("Test JVM timed out");
            }
            assertEquals(Files.readString(log), 0, child.exitValue());
        } finally {
            if (posix) {
                for (Path dir : dirs) {
                    dir.toFile().setWritable(true);
                }
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path install = Path.of(args[0]).toRealPath();
        Path home = Path.of(System.getProperty("user.home"));
        Path data = home.resolve("jAER");
        var devices = JaerUserFiles.Settings.DEVICE;
        var filters = JaerUserFiles.Settings.FILTER;
        assertEquals(install.resolve("deviceSettings"), devices.factory().toPath());
        for (String name : List.of("deviceSettings/Camera/default.xml", "filterSettings/chain.xml")) {
            var settings = name.startsWith("device") ? devices : filters;
            File shipped = install.resolve(name).toFile();
            File copy = new File(settings.saveDirectory(shipped), shipped.getName());
            assertEquals(data.resolve(name), copy.toPath());
            assertEquals(shipped, settings.openLocation(shipped));
            JaerUserFiles.save(copy, stream -> stream.write(42));
            assertEquals(shipped, settings.openLocation(shipped));
            assertEquals(copy, settings.openLocation(copy));
            assertEquals(copy, settings.preferred(shipped));
            assertThrows(IOException.class, () -> JaerUserFiles.save(shipped, stream -> stream.write(0)));
            assertEquals("factory", Files.readString(shipped.toPath()));
        }
        File preset = install.resolve("deviceSettings/NRV/preset.txt").toFile();
        var registers = List.of(new NRVRegisterSetting(0x20, 0x0167, 0x03, "threshold"));
        assertThrows(IOException.class, () -> NRVSettingsParser.writeFile(preset, registers, "example"));
        File personal = new File(devices.saveDirectory(preset), "preset_saved.txt");
        NRVSettingsParser.writeFile(personal, registers, "example");
        assertTrue(NRVSettingsParser.isJaerSavedFile(personal));
        assertEquals("factory", Files.readString(preset.toPath()));
        assertEquals(data.resolve("recordings"), JaerUserFiles.recordings().toPath());
        assertEquals(JaerUserFiles.recordings(), JaerUserFiles.recordingFolder(JaerTmpdir.get().getPath()));
        assertEquals(JaerUserFiles.recordings(), JaerUserFiles.recordingFolder(install.toString()));
        File custom = Files.createDirectory(home.resolve("custom")).toFile();
        assertEquals(custom, JaerUserFiles.recordingFolder(custom.getPath()));
        assertEquals(data.resolve("filterSettings"), filters.saveDirectory(custom).toPath());
        assertEquals(filters.factory(), filters.openLocation(null));
        assertEquals(filters.factory(), filters.openLocation(new File(home.toFile(), "missing")));
        if (System.getProperty("os.name").startsWith("Linux")) {
            SwingUtilities.invokeAndWait(() -> {
                try {
                    checkMenus(install, data, custom);
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            });
        }
        assertFalse(SampleDataSupport.isWritableLocation(install.toFile()));
        if (System.getProperty("os.name").startsWith("Linux")) {
            assertEquals(home.resolve("jaerSampleData"), SampleDataSupport.suggestedDownloadFolder().toPath());
            Path link = Files.createSymbolicLink(home.resolve("alias"), install);
            assertThrows(IOException.class, () -> JaerUserFiles.checkDestination(link.resolve("new.xml").toFile()));
        }
    }

    private static void checkMenus(Path install, Path data, File custom) throws Exception {
        Preferences chip = Preferences.userRoot().node("jaer/chips/test");
        JMenu bias = new JMenu("File");
        JMenu filter = new JMenu("File");
        var clicked = new AtomicReference<File>();
        var device = JaerUserFiles.Settings.DEVICE;
        var filters = JaerUserFiles.Settings.FILTER;
        File factory = install.resolve("deviceSettings/Camera").toFile();
        File personal = data.resolve("deviceSettings/Camera").toFile();
        var biases = SettingsFileDialog.recentFiles(chip, bias, e -> clicked.set(new File(e.getActionCommand())),
                device, factory);
        assertNull(biases.getMostRecentFile());
        assertEquals(List.of(factory, personal), biases.getRecentFolders());
        biases.setMaxFolders(1);
        File shipped = new File(factory, "default.xml");
        biases.addFile(shipped);
        biases.addFolder(custom);
        var chains = SettingsFileDialog.recentFiles(chip, filter, e -> clicked.set(new File(e.getActionCommand())),
                filters, filters.factory());
        assertNull(chains.getMostRecentFile());
        assertEquals(List.of(filters.factory(), data.resolve("filterSettings").toFile()), chains.getRecentFolders());
        assertEquals(shipped, biases.getMostRecentFile());
        for (JMenu menu : List.of(bias, filter)) {
            var settings = menu == bias ? device : filters;
            List<File> expected = menu == bias ? List.of(factory, personal) : chains.getRecentFolders();
            int count = 0;
            for (int i = 0; i < menu.getItemCount(); i++) {
                JMenuItem item = menu.getItem(i);
                if (item != null && (item.getText().startsWith("Factory ") || item.getText().startsWith("My "))) {
                    item.doClick(0);
                    assertEquals(expected.get(count++), clicked.get());
                    JFileChooser open = new JFileChooser();
                    SettingsFileDialog.select(open, clicked.get());
                    assertEquals(clicked.get(), open.getCurrentDirectory());
                }
            }
            assertEquals(2, count);
            JFileChooser save = SettingsFileDialog.xmlChooser(settings, expected.get(0));
            assertEquals(expected.get(1), save.getCurrentDirectory());
        }
        assertEquals(new File(personal, "default.xml"), SettingsFileDialog.xmlChooser(device, shipped).getSelectedFile());
    }
}
