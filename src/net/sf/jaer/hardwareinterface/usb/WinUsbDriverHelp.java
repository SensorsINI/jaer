/*
 * WinUsbDriverHelp.java
 *
 * Once-per-JVM Windows dialog when a supported camera needs WinUSB:
 * libusb open failed with LIBUSB_ERROR_NOT_SUPPORTED, or Windows PnP sees
 * the device with no driver at all (Device Manager error 28). libusb does
 * not list the second case, so {@link WindowsDriverlessUsb} feeds it here.
 */
package net.sf.jaer.hardwareinterface.usb;

import java.awt.Component;
import java.awt.Desktop;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;

import net.sf.jaer.hardwareinterface.HardwareInterface;
import net.sf.jaer.hardwareinterface.usb.WindowsDriverlessUsb.UnboundUsbDevice;
import net.sf.jaer.util.MessageWithLink;

/**
 * Guides Windows users to install WinUSB (Zadig, or Prophesee wdi-simple for
 * EVK4) when a jAER-supported USB camera cannot be opened via libusb.
 */
public final class WinUsbDriverHelp {

    /** Official Zadig download / home page. */
    public static final String ZADIG_URL = "https://zadig.akeo.ie/";
    /** libusb Windows backend notes (WinUSB recommended). */
    public static final String LIBUSB_WINDOWS_URL = "https://github.com/libusb/libusb/wiki/Windows";
    /** Prophesee OpenEB docs: Camera Plugins / wdi-simple on Windows. */
    public static final String PROPHESEE_CAMERA_PLUGINS_URL
            = "https://docs.prophesee.ai/stable/installation/windows_openeb.html#camera-plugins";
    /** Prophesee-hosted wdi-simple.exe (linked from OpenEB / Metavision docs). */
    public static final String PROPHESEE_WDI_SIMPLE_URL
            = "https://kdrive.infomaniak.com/app/share/975517/cb164518-e68f-49fd-a6a1-eea693783bd2";

    /** Cypress VID used by Prophesee EVK4 and NRV cameras. */
    private static final short CYPRESS_VID = (short) 0x04B4;
    private static final short PROPHESEE_EVK4_PID = (short) 0x00F5;
    /** Century Arks VID; SilkyEvCam HD 0x0003 and HD Lite 0x0004 are EVK4-compatible. */
    private static final short CENTURYARKS_VID = (short) 0x31F7;
    private static final short SILKYEVCAM_HD_PID = (short) 0x0003;
    private static final short SILKYEVCAM_HD_LITE_PID = (short) 0x0004;

    private static final Logger log = Logger.getLogger("net.sf.jaer");

    /** Open-failure dialog (device was visible to libusb). */
    private static final AtomicBoolean OPEN_DIALOG_SHOWN = new AtomicBoolean();
    /** PnP error-28 dialog (device was invisible to libusb). */
    private static final AtomicBoolean DRIVERLESS_DIALOG_SHOWN = new AtomicBoolean();

    private WinUsbDriverHelp() {
    }

    /**
     * Once per JVM, on Windows {@code LIBUSB_ERROR_NOT_SUPPORTED} for a
     * registered USB camera, post a WinUSB install how-to dialog on the EDT.
     * Safe to call from ViewLoop.
     *
     * @param parent dialog parent (e.g. AEViewer)
     * @param hw     interface that failed to open (may be null)
     * @param error  open failure (message should contain {@code LIBUSB_ERROR_NOT_SUPPORTED})
     */
    public static void maybeShowDialog(final Component parent, final HardwareInterface hw,
            final Throwable error) {
        if (error == null || error.getMessage() == null
                || !error.getMessage().contains("LIBUSB_ERROR_NOT_SUPPORTED")) {
            return;
        }
        if (!System.getProperty("os.name", "").startsWith("Windows")) {
            return;
        }
        if (!(hw instanceof USBInterface)) {
            return;
        }
        final UsbIds.Pair ids = UsbIds.peek(hw);
        final boolean registered = ids.isKnown()
                && UsbHardwareRegistry.instance().isSupported(ids.vid, ids.pid);
        if (!registered && !isKnownLibUsbCamera(hw)) {
            return;
        }
        if (!OPEN_DIALOG_SHOWN.compareAndSet(false, true)) {
            return;
        }
        final String typeName = safeTypeName(hw);
        final short vid = ids.isKnown() ? ids.vid : (short) 0;
        final short pid = ids.isKnown() ? ids.pid : (short) 0;
        final Runnable r = () -> showDialog(parent, typeName, vid, pid);
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
        } else {
            SwingUtilities.invokeLater(r);
        }
    }

    private static boolean isKnownLibUsbCamera(HardwareInterface hw) {
        final String n = hw.getClass().getName();
        return n.startsWith("prophesee.usb.") || n.startsWith("nrv.usb.")
                || n.contains("cypressfx2libusb") || n.contains("cypressfx3libusb");
    }

    private static String safeTypeName(HardwareInterface hw) {
        try {
            final String t = hw.getTypeName();
            if (t != null && !t.isEmpty()) {
                return t;
            }
        } catch (Throwable ignored) {
            // fall through
        }
        return hw.getClass().getSimpleName();
    }

    private static void showDialog(Component parent, String typeName, short vid, short pid) {
        final String vidPid = (vid != 0 || pid != 0)
                ? String.format("%04x:%04x", vid & 0xffff, pid & 0xffff)
                : "unknown";
        final boolean propheseeEvk4 = (vid == CYPRESS_VID && pid == PROPHESEE_EVK4_PID)
                || (vid == CENTURYARKS_VID && (pid == SILKYEVCAM_HD_PID || pid == SILKYEVCAM_HD_LITE_PID));

        final StringBuilder html = new StringBuilder();
        html.append("jAER cannot open <b>").append(escape(typeName)).append("</b>");
        html.append(" (USB <code>").append(vidPid).append("</code>).<br>");
        html.append("Windows libusb reported <code>LIBUSB_ERROR_NOT_SUPPORTED</code> — ");
        html.append("usually this USB ID is not bound to <b>WinUSB</b> (<code>winusb.sys</code>).<br><br>");

        html.append("<b>1.</b> Download <a href=\"").append(ZADIG_URL).append("\">Zadig</a>");
        html.append(" from <a href=\"").append(ZADIG_URL).append("\">").append(ZADIG_URL).append("</a>.<br>");
        html.append("<b>2.</b> Run Zadig as Administrator → <i>Options → List All Devices</i>.<br>");
        html.append("<b>3.</b> Select USB ID <code>").append(vidPid).append("</code>, ");
        html.append("choose driver <b>WinUSB</b> (not libusb-win32 / libusb0), Install Driver.<br>");
        html.append("<b>4.</b> Unplug the camera, plug it back in, then choose it again from the");
        html.append(" Interface menu (or restart jAER).<br><br>");

        if (propheseeEvk4) {
            html.append("For Prophesee EVK4 / SilkyEvCam HD you can instead install Prophesee's ");
            html.append("<a href=\"").append(PROPHESEE_WDI_SIMPLE_URL).append("\">wdi-simple</a>");
            html.append(" WinUSB package (see ");
            html.append("<a href=\"").append(PROPHESEE_CAMERA_PLUGINS_URL)
                    .append("\">OpenEB Windows camera plugins</a>");
            html.append(").<br><br>");
        }

        html.append("Background: <a href=\"").append(LIBUSB_WINDOWS_URL)
                .append("\">libusb on Windows</a>. ");
        html.append("If it still fails, close Metavision, flashy, caer, or another jAER instance.");

        JOptionPane.showMessageDialog(parent, new MessageWithLink(html.toString()),
                "Windows WinUSB driver required",
                JOptionPane.WARNING_MESSAGE);
    }

    /**
     * Once per JVM, when Windows reports a registered jAER camera with no
     * driver installed. Safe to call off the EDT.
     *
     * @param parent  dialog owner (may be null)
     * @param devices driverless devices already filtered to the USB registry
     * @return true if this call showed the dialog
     */
    public static boolean maybeShowDriverlessDialog(final Component parent,
            final List<UnboundUsbDevice> devices) {
        if (devices == null || devices.isEmpty()) {
            return false;
        }
        if (!System.getProperty("os.name", "").startsWith("Windows")) {
            return false;
        }
        if (!DRIVERLESS_DIALOG_SHOWN.compareAndSet(false, true)) {
            return false;
        }
        final Runnable r = () -> showDriverlessDialog(parent, devices);
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
        } else {
            SwingUtilities.invokeLater(r);
        }
        return true;
    }

    /** HTML body of the driverless-camera dialog. Package-visible for tests. */
    static String driverlessHtml(List<UnboundUsbDevice> devices) {
        final StringBuilder html = new StringBuilder();
        html.append("Windows sees ");
        if (devices.size() == 1) {
            UnboundUsbDevice d = devices.get(0);
            html.append("your <b>").append(escape(cameraLabel(d))).append("</b>");
            html.append(" (USB <code>").append(vidPid(d)).append("</code>");
            if (!d.serial.isEmpty()) {
                html.append(", serial <code>").append(escape(d.serial)).append("</code>");
            }
            html.append(")");
        } else {
            html.append("these cameras");
        }
        html.append(" with no driver installed (Device Manager error 28). ");
        html.append("jAER can open the camera only after the <b>WinUSB</b> driver is bound, ");
        html.append("so it is missing from the Interface menu.<br><br>");
        if (devices.size() > 1) {
            html.append("<ul>");
            for (UnboundUsbDevice d : devices) {
                html.append("<li><b>").append(escape(cameraLabel(d))).append("</b> ");
                html.append("<code>").append(vidPid(d)).append("</code>");
                if (!d.serial.isEmpty()) {
                    html.append(" serial <code>").append(escape(d.serial)).append("</code>");
                }
                html.append("</li>");
            }
            html.append("</ul>");
        }
        html.append("<b>1.</b> Download <a href=\"").append(ZADIG_URL).append("\">Zadig</a>");
        html.append(" from <a href=\"").append(ZADIG_URL).append("\">").append(ZADIG_URL).append("</a>.<br>");
        html.append("<b>2.</b> Run Zadig. It lists devices that have no driver. Select <b>");
        if (devices.size() == 1) {
            html.append(escape(devices.get(0).windowsName));
        } else {
            html.append("each camera listed above");
        }
        html.append("</b>. If it is missing from the list, use <i>Options → List All Devices</i>.<br>");
        html.append("<b>3.</b> Choose driver <b>WinUSB</b> (not libusb-win32 or libusb0) and click ");
        html.append("Install Driver. Approve the Windows administrator prompt. ");
        html.append("Apply WinUSB only to this camera.<br>");
        html.append("<b>4.</b> Unplug the camera, plug it back in, then choose it from the ");
        html.append("Interface menu (or restart jAER).");
        return html.toString();
    }

    static String cameraLabel(UnboundUsbDevice d) {
        int vid = d.vid & 0xffff;
        int pid = d.pid & 0xffff;
        String name = d.windowsName == null || d.windowsName.isEmpty() ? "USB camera" : d.windowsName;
        if (vid == (CYPRESS_VID & 0xffff) && (pid == 0x00F0 || pid == 0x00F1)) {
            return "NRV DELTA10 (" + name + ")";
        }
        if (vid == (CYPRESS_VID & 0xffff) && pid == (PROPHESEE_EVK4_PID & 0xffff)) {
            return "Prophesee EVK4 (" + name + ")";
        }
        if (vid == (CENTURYARKS_VID & 0xffff) && pid == (SILKYEVCAM_HD_PID & 0xffff)) {
            return "SilkyEvCam HD (" + name + ")";
        }
        if (vid == (CENTURYARKS_VID & 0xffff) && pid == (SILKYEVCAM_HD_LITE_PID & 0xffff)) {
            return "SilkyEvCam HD Lite (" + name + ")";
        }
        return name;
    }

    private static String vidPid(UnboundUsbDevice d) {
        return String.format("%04x:%04x", d.vid & 0xffff, d.pid & 0xffff);
    }

    private static void showDriverlessDialog(Component parent, List<UnboundUsbDevice> devices) {
        final String[] options = {"Open Zadig website", "Close"};
        int choice = JOptionPane.showOptionDialog(parent, new MessageWithLink(driverlessHtml(devices)),
                "Windows WinUSB driver required",
                JOptionPane.DEFAULT_OPTION,
                JOptionPane.WARNING_MESSAGE,
                null,
                options,
                options[0]);
        if (choice != 0) {
            return;
        }
        if (!Desktop.isDesktopSupported()) {
            log.warning("Cannot open a browser for " + ZADIG_URL);
            return;
        }
        try {
            Desktop.getDesktop().browse(URI.create(ZADIG_URL));
        } catch (IOException e) {
            log.log(Level.WARNING, "Cannot open " + ZADIG_URL, e);
        }
    }

    private static String escape(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
