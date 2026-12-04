package net.sf.jaer.util;

import java.awt.Frame;
import java.awt.Window;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

/**
 * NVIDIA kernel module still loaded from before an apt driver upgrade.
 * Userspace GL libraries are the new version, so GLX context creation fails
 * until reboot. Seen as JOGL {@code Profile GL_DEFAULT is not available} and
 * {@code nvidia-smi} {@code Driver/library version mismatch}.
 */
public final class NvidiaDriverMismatch {

    private static final Logger LOG = Logger.getLogger("net.sf.jaer");
    private static final Path PROC_VERSION = Path.of("/proc/driver/nvidia/version");
    private static final Pattern KERNEL_VERSION = Pattern.compile(
            "Kernel Module\\s+(\\d+\\.\\d+\\.\\d+)");
    private static final Pattern LIBRARY_VERSION = Pattern.compile(
            "(?<!\\d)(\\d+\\.\\d+\\.\\d+)(?!\\d)");

    private NvidiaDriverMismatch() {
    }

    /** Loaded kernel module vs on-disk GL libraries, or null when they agree or NVIDIA is absent. */
    public static Mismatch detect() {
        if (!isLinux()) {
            return null;
        }
        try {
            return mismatch(kernelVersion(readProc()), userspaceVersion());
        } catch (RuntimeException e) {
            LOG.log(Level.FINE, "NVIDIA driver version check failed", e);
            return null;
        }
    }

    /**
     * Modal dialog. Returns only after the user presses OK, then quits the JVM.
     */
    public static void showRebootDialogAndExit(Mismatch mismatch) {
        LOG.severe("OpenGL startup failed: NVIDIA kernel module " + mismatch.kernel
                + ", graphics libraries " + mismatch.userspace
                + ". Reboot required; OK quits jAER.");
        final Runnable show = () -> JOptionPane.showMessageDialog(
                dialogParent(),
                message(mismatch),
                "Reboot required",
                JOptionPane.ERROR_MESSAGE);
        try {
            if (SwingUtilities.isEventDispatchThread()) {
                show.run();
            } else {
                SwingUtilities.invokeAndWait(show);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.log(Level.WARNING, "Interrupted while showing NVIDIA reboot dialog", e);
        } catch (InvocationTargetException e) {
            LOG.log(Level.WARNING, "NVIDIA reboot dialog failed", e.getCause() != null ? e.getCause() : e);
        }
        System.exit(0);
    }

    static boolean isLinux() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("linux");
    }

    /** {@code 580.178.04} from {@code /proc/driver/nvidia/version}, or null. */
    static String kernelVersion(String procText) {
        if (procText == null || procText.isBlank()) {
            return null;
        }
        Matcher m = KERNEL_VERSION.matcher(procText);
        if (!m.find()) {
            return null;
        }
        return m.group(1);
    }

    /** {@code 580.196.07} from {@code libGLX_nvidia.so.580.196.07}, or null. */
    static String libraryVersion(String fileName) {
        if (fileName == null || fileName.isBlank()) {
            return null;
        }
        Matcher m = LIBRARY_VERSION.matcher(fileName);
        if (!m.find()) {
            return null;
        }
        return m.group(1);
    }

    /** Null when either version is unknown or the two triples are the same. */
    static Mismatch mismatch(String kernel, String userspace) {
        if (kernel == null || userspace == null || sameVersion(kernel, userspace)) {
            return null;
        }
        return new Mismatch(kernel, userspace);
    }

    static boolean sameVersion(String a, String b) {
        String[] as = a.split("\\.");
        String[] bs = b.split("\\.");
        if (as.length != 3 || bs.length != 3) {
            return a.equals(b);
        }
        try {
            for (int i = 0; i < 3; i++) {
                if (Integer.parseInt(as[i]) != Integer.parseInt(bs[i])) {
                    return false;
                }
            }
            return true;
        } catch (NumberFormatException e) {
            return a.equals(b);
        }
    }

    private static String readProc() {
        try {
            if (!Files.isRegularFile(PROC_VERSION)) {
                return null;
            }
            return Files.readString(PROC_VERSION, StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }

    /** Version of the GLX client library jAER's process will load, else NVML. */
    private static String userspaceVersion() {
        String arch = multiarchDir();
        String[] names = {"libGLX_nvidia.so.0", "libnvidia-ml.so.1"};
        Path[] roots = {
            Path.of("/usr/lib", arch),
            Path.of("/usr/lib64"),
            Path.of("/usr/lib")
        };
        for (Path root : roots) {
            for (String name : names) {
                String version = versionOfLibrary(root.resolve(name));
                if (version != null) {
                    return version;
                }
            }
        }
        return null;
    }

    private static String multiarchDir() {
        String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
        if (arch.contains("aarch64") || arch.contains("arm64")) {
            return "aarch64-linux-gnu";
        }
        if (arch.equals("x86") || arch.equals("i386") || arch.equals("i686")) {
            return "i386-linux-gnu";
        }
        return "x86_64-linux-gnu";
    }

    static String versionOfLibrary(Path start) {
        try {
            if (!Files.exists(start)) {
                return null;
            }
            Path p = start;
            String found = libraryVersion(p.getFileName().toString());
            for (int i = 0; i < 8 && Files.isSymbolicLink(p); i++) {
                Path link = Files.readSymbolicLink(p);
                Path next = link.isAbsolute() ? link : p.getParent().resolve(link).normalize();
                String version = libraryVersion(next.getFileName().toString());
                if (version != null) {
                    found = version;
                }
                p = next;
            }
            return found;
        } catch (IOException e) {
            return null;
        }
    }

    private static Window dialogParent() {
        Window fallback = null;
        for (Window w : Window.getWindows()) {
            if (!w.isShowing()) {
                continue;
            }
            if (w instanceof Frame frame) {
                String title = frame.getTitle();
                if (title != null && title.contains("AEViewer")) {
                    return w;
                }
            }
            if (fallback == null) {
                fallback = w;
            }
        }
        return fallback;
    }

    private static String message(Mismatch mismatch) {
        return "<html><body style='width: 440px'>"
                + "jAER cannot start OpenGL.<br><br>"
                + "The NVIDIA kernel module loaded in this session is <b>"
                + mismatch.kernel
                + "</b>. The graphics libraries on disk are <b>"
                + mismatch.userspace
                + "</b>. NVIDIA will not create a GL context until a reboot loads the updated module.<br><br>"
                + "Reboot the computer, then start jAER again.<br><br>"
                + "<b>OK quits jAER.</b>"
                + "</body></html>";
    }

    public static final class Mismatch {
        public final String kernel;
        public final String userspace;

        Mismatch(String kernel, String userspace) {
            this.kernel = kernel;
            this.userspace = userspace;
        }
    }
}
