/*
 * WindowsDriverlessUsb.java
 *
 * libusb on Windows lists only devices already bound to WinUSB (or another
 * libusb driver). A camera with no driver sits in Device Manager under
 * Other devices (ConfigManagerErrorCode 28) and never reaches
 * {@link WinUsbDriverHelp#maybeShowDialog}. This probe asks Windows PnP
 * directly and shows the Zadig prompt for VID/PID pairs jAER supports.
 */
package net.sf.jaer.hardwareinterface.usb;

import java.awt.Component;
import java.awt.GraphicsEnvironment;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Background Windows check for jAER cameras that are plugged in with no
 * driver. Started once per JVM from {@code AEViewer} after the first USB scan.
 * Disable with {@code -Djaer.skip.winusb.probe=true}.
 */
public final class WindowsDriverlessUsb {

    private static final Logger log = Logger.getLogger("net.sf.jaer");

    /** Device Manager "The drivers for this device are not installed." */
    static final int CM_PROB_FAILED_INSTALL = 28;

    private static final long FIRST_DELAY_MS = 1_500L;
    private static final long POLL_MS = 20_000L;
    private static final long QUERY_TIMEOUT_SEC = 8L;

    /**
     * One line per device: Windows name, tab, instance id. No double quotes:
     * {@code ProcessBuilder} on Windows re-quotes the {@code -Command} argument
     * and strips nested quotes, which turned {@code "`t"} into a syntax error
     * and an empty device list. UTF-8 because PowerShell 5.1 otherwise writes
     * UTF-16LE to a pipe.
     */
    static final String POWERSHELL_QUERY
            = "$OutputEncoding = [Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false; "
            + "Get-CimInstance Win32_PnPEntity | "
            + "Where-Object { $_.ConfigManagerErrorCode -eq " + CM_PROB_FAILED_INSTALL
            + " -and $_.PNPDeviceID -like 'USB\\VID_*' } | "
            + "ForEach-Object { $_.Name + [char]9 + $_.PNPDeviceID }";

    private static final Pattern VID_PID = Pattern.compile(
            "VID_([0-9A-Fa-f]{4})&PID_([0-9A-Fa-f]{4})");

    private static volatile int lastQueryExit = Integer.MIN_VALUE;
    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final AtomicBoolean QUERY_FAILURE_LOGGED = new AtomicBoolean();

    /** Exit code of the last {@link #query()}, or {@link Integer#MIN_VALUE} if it did not run. */
    static int lastQueryExit() {
        return lastQueryExit;
    }

    private WindowsDriverlessUsb() {
    }

    /**
     * A present USB device whose driver failed to install.
     */
    static final class UnboundUsbDevice {
        final String windowsName;
        final short vid;
        final short pid;
        final String instanceId;
        final String serial;

        UnboundUsbDevice(String windowsName, short vid, short pid, String instanceId, String serial) {
            this.windowsName = windowsName;
            this.vid = vid;
            this.pid = pid;
            this.instanceId = instanceId;
            this.serial = serial;
        }

        @Override
        public String toString() {
            return String.format("%s %04x:%04x %s", windowsName, vid & 0xffff, pid & 0xffff, instanceId);
        }
    }

    /**
     * Start the probe once. Safe to call from the startup USB thread.
     * {@code parent} owns the dialog (may be null).
     */
    public static void startOnce(Component parent) {
        if (!isWindows() || GraphicsEnvironment.isHeadless()
                || Boolean.getBoolean("jaer.skip.winusb.probe")) {
            return;
        }
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(() -> watch(parent), "jaer-winusb-probe");
        t.setDaemon(true);
        t.start();
    }

    private static void watch(Component parent) {
        log.fine("watching for jAER USB cameras with no Windows driver");
        sleep(FIRST_DELAY_MS);
        while (!Thread.currentThread().isInterrupted()) {
            List<UnboundUsbDevice> known = supportedOnly(query());
            if (!known.isEmpty()) {
                for (UnboundUsbDevice d : known) {
                    log.info("USB camera has no Windows driver (Device Manager error "
                            + CM_PROB_FAILED_INSTALL + "): " + d);
                }
                WinUsbDriverHelp.maybeShowDriverlessDialog(parent, known);
                return;
            }
            sleep(POLL_MS);
        }
    }

    static List<UnboundUsbDevice> supportedOnly(List<UnboundUsbDevice> devices) {
        UsbHardwareRegistry registry = UsbHardwareRegistry.instance();
        List<UnboundUsbDevice> known = new ArrayList<>();
        for (UnboundUsbDevice d : devices) {
            if (registry.isSupported(d.vid, d.pid)) {
                known.add(d);
            }
        }
        return known;
    }

    /**
     * Present USB devices with {@link #CM_PROB_FAILED_INSTALL}. Empty on
     * failure or when PowerShell returns nothing. Does not filter by VID/PID.
     */
    static List<UnboundUsbDevice> query() {
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(
                    "powershell.exe", "-NoProfile", "-NonInteractive", "-Command", POWERSHELL_QUERY);
            pb.redirectErrorStream(false);
            process = pb.start();
            ByteArrayOutputStream stdout = new ByteArrayOutputStream();
            ByteArrayOutputStream stderr = new ByteArrayOutputStream();
            Thread outThread = drain(process.getInputStream(), stdout, "jaer-winusb-pnp-out");
            Thread errThread = drain(process.getErrorStream(), stderr, "jaer-winusb-pnp-err");
        if (!process.waitFor(QUERY_TIMEOUT_SEC, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                lastQueryExit = -1;
                log.fine("Windows driverless-USB query timed out");
                return List.of();
            }
            outThread.join(1_000L);
            errThread.join(1_000L);
            lastQueryExit = process.exitValue();
            if (lastQueryExit != 0) {
                String err = decodeOutput(stderr.toByteArray()).trim();
                if (QUERY_FAILURE_LOGGED.compareAndSet(false, true)) {
                    log.log(Level.INFO, "Windows driverless-USB query exit {0}: {1}",
                            new Object[] {lastQueryExit, err});
                } else {
                    log.log(Level.FINE, "Windows driverless-USB query exit {0}: {1}",
                            new Object[] {lastQueryExit, err});
                }
                return List.of();
            }
            return parseLines(decodeOutput(stdout.toByteArray()));
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            log.log(Level.FINE, "Windows driverless-USB query failed: " + e, e);
            if (process != null) {
                process.destroyForcibly();
            }
            lastQueryExit = -1;
            return List.of();
        }
    }

    private static Thread drain(InputStream in, ByteArrayOutputStream dest, String name) {
        Thread t = new Thread(() -> {
            try {
                in.transferTo(dest);
            } catch (IOException ignored) {
                // process destroyed, or the pipe closed
            }
        }, name);
        t.setDaemon(true);
        t.start();
        return t;
    }

    /**
     * PowerShell 5.1 may still emit UTF-16LE despite the UTF-8 assignment
     * when stdout is a pipe. Accept UTF-8, a UTF-8 BOM, and UTF-16LE.
     */
    static String decodeOutput(byte[] raw) {
        if (raw == null || raw.length == 0) {
            return "";
        }
        if (raw.length >= 3 && (raw[0] & 0xff) == 0xEF && (raw[1] & 0xff) == 0xBB
                && (raw[2] & 0xff) == 0xBF) {
            return new String(raw, 3, raw.length - 3, StandardCharsets.UTF_8);
        }
        if (raw.length >= 2 && (raw[0] & 0xff) == 0xFF && (raw[1] & 0xff) == 0xFE) {
            return new String(raw, 2, raw.length - 2, StandardCharsets.UTF_16LE);
        }
        if (looksLikeUtf16Le(raw)) {
            return new String(raw, StandardCharsets.UTF_16LE);
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    private static boolean looksLikeUtf16Le(byte[] raw) {
        int odds = 0;
        int zeros = 0;
        int n = Math.min(raw.length, 64);
        for (int i = 1; i < n; i += 2) {
            odds++;
            if (raw[i] == 0) {
                zeros++;
            }
        }
        return odds >= 2 && zeros == odds;
    }

    static List<UnboundUsbDevice> parseLines(String text) {
        List<UnboundUsbDevice> out = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return out;
        }
        for (String line : text.split("\\R")) {
            UnboundUsbDevice device = parseLine(line.trim());
            if (device != null) {
                out.add(device);
            }
        }
        return out;
    }

    private static UnboundUsbDevice parseLine(String line) {
        if (line.isEmpty()) {
            return null;
        }
        int tab = line.lastIndexOf('\t');
        if (tab <= 0 || tab == line.length() - 1) {
            return null;
        }
        String name = line.substring(0, tab).trim();
        String instanceId = line.substring(tab + 1).trim();
        Matcher m = VID_PID.matcher(instanceId);
        if (!m.find()) {
            return null;
        }
        short vid = (short) Integer.parseInt(m.group(1), 16);
        short pid = (short) Integer.parseInt(m.group(2), 16);
        if (name.isEmpty()) {
            name = "USB device";
        }
        return new UnboundUsbDevice(name, vid, pid, instanceId, serialOf(instanceId));
    }

    static String serialOf(String instanceId) {
        int slash = Math.max(instanceId.lastIndexOf('\\'), instanceId.lastIndexOf('/'));
        if (slash < 0 || slash >= instanceId.length() - 1) {
            return "";
        }
        String tail = instanceId.substring(slash + 1);
        if (tail.regionMatches(true, 0, "VID_", 0, 4)) {
            return "";
        }
        return tail;
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "").startsWith("Windows");
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
