package net.sf.jaer.util;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.logging.Logger;

/** Separates shipped resources from personal files on all desktop platforms. */
public final class JaerUserFiles {
    private static final Logger log = Logger.getLogger("net.sf.jaer");
    private static final Path HOME = Path.of(System.getProperty("user.home")).toAbsolutePath();
    private static final Path INSTALL = installation();
    private static final Path DATA = dataRoot(HOME, INSTALL);

    private JaerUserFiles() {}

    private static Path installation() {
        // Packaged dist/jAER.jar and Ant build/classes can be launched from another directory.
        try {
            Path dir = Path.of(JaerUserFiles.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            for (int i = 0; dir != null && i < 5; i++, dir = dir.getParent()) {
                if (Files.isDirectory(dir.resolve("deviceSettings"))) {
                    return dir.toRealPath();
                }
            }
        } catch (Exception e) {
            log.fine(e.toString());
        }
        return Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
    }

    /** Absolute paths are already resolved. Relative defaults belong to the running app. */
    public static File resource(String path) {
        return INSTALL.resolve(path).toFile();
    }

    static Path dataRoot(Path home, Path install) {
        Path normal = home.resolve("jAER");
        Path alternate = home.resolve("jAER-Data");
        // Older install4j Linux installers used ~/jAER. Keep the alternate after uninstall.
        if (Files.isDirectory(alternate) || normal.equals(install) || Files.isRegularFile(normal) || Files.exists(normal.resolve(".install4j"))
                || Files.exists(normal.resolve(".git")) || Files.exists(normal.resolve("dist/jAER.jar"))) {
            return alternate;
        }
        return normal;
    }

    public static boolean inInstallation(File file) throws IOException {
        Path path = file.getCanonicalFile().toPath();
        // A loose classpath launch can start in the user's home directory.
        if (HOME.startsWith(INSTALL)) {
            return path.startsWith(INSTALL.resolve("deviceSettings")) || path.startsWith(INSTALL.resolve("filterSettings"));
        }
        return path.startsWith(INSTALL);
    }

    public static void checkDestination(File file) throws IOException {
        if (inInstallation(file)) {
            throw new IOException("The jAER program folder contains the factory files. Choose a personal folder outside " + INSTALL);
        }
    }

    private static File directory(Path path) throws IOException {
        checkDestination(path.toFile());
        Files.createDirectories(path);
        if (!Files.isWritable(path)) {
            throw new IOException("Cannot write to " + path);
        }
        return path.toFile();
    }

    public static File recordings() {
        try {
            return directory(DATA.resolve("recordings"));
        } catch (IOException e) {
            log.warning(e + ". Using temporary recording folder " + JaerTmpdir.get());
            return JaerTmpdir.get();
        }
    }

    /** Keep explicit absolute output paths. Resolve bare output names outside the program. */
    public static File recordingFile(String name) {
        File file = new File(name);
        return file.isAbsolute() ? file : new File(recordings(), name);
    }

    public static File recordingFolder(String remembered) {
        if (remembered != null && !remembered.isBlank()) {
            File dir = new File(remembered);
            if (dir.isAbsolute() && !dir.equals(JaerTmpdir.get()) && FileAccessTimeout.writableUserDirectory(dir)) {
                return dir;
            }
        }
        return recordings();
    }

    public enum Settings {
        DEVICE("deviceSettings"), FILTER("filterSettings");

        private final String name;

        Settings(String name) {
            this.name = name;
        }

        public File factory() {
            return INSTALL.resolve(name).toFile();
        }

        /** Mirror the chip subdirectory, without copying or modifying shipped presets. */
        public File saveDirectory(File previous) throws IOException {
            Path folder = DATA.resolve(name);
            if (previous != null) {
                File dir = previous.isDirectory() ? previous : previous.getAbsoluteFile().getParentFile();
                if (dir != null) {
                    Path path = dir.getCanonicalFile().toPath();
                    Path shipped = factory().getCanonicalFile().toPath();
                    if (path.startsWith(shipped)) {
                        folder = folder.resolve(shipped.relativize(path));
                    } else if (path.startsWith(folder.toFile().getCanonicalFile().toPath()) && dir.isDirectory()) {
                        folder = path;
                    }
                }
            }
            return directory(folder);
        }

        /** Preserve old paths for reading when a preset has no personal copy. */
        public File preferred(File shippedFile) throws IOException {
            Path file = shippedFile.getCanonicalFile().toPath();
            Path shipped = factory().getCanonicalFile().toPath();
            if (file.startsWith(shipped)) {
                File copy = DATA.resolve(name).resolve(shipped.relativize(file)).toFile();
                if (copy.exists()) {
                    return copy;
                }
            }
            return shippedFile;
        }

        /** Open starts at the factory even if the personal directory already exists. */
        public File openLocation(File previous) {
            return previous != null && previous.exists() ? previous : factory();
        }
    }

    public static File xmlFile(File file) {
        return file.getName().toLowerCase(Locale.ROOT).endsWith(".xml") ? file : new File(file.getPath() + ".xml");
    }

    @FunctionalInterface
    public interface Export<E extends Exception> {
        void write(OutputStream stream) throws E, IOException;
    }

    /** Finish serialization before replacing a user's previous settings. */
    public static <E extends Exception> void save(File target, Export<E> export) throws E, IOException {
        checkDestination(target);
        Path dest = target.toPath().toAbsolutePath();
        if (Files.isSymbolicLink(dest) || (Files.exists(dest) && (!Files.isRegularFile(dest) || !Files.isWritable(dest)))) {
            throw new IOException("Choose a writable file instead of " + dest);
        }
        Path temp = Files.createTempFile(dest.getParent(), ".jaer-", ".tmp");
        try {
            try (OutputStream stream = new BufferedOutputStream(Files.newOutputStream(temp))) {
                export.write(stream);
            }
            try {
                Files.move(temp, dest, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, dest, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
