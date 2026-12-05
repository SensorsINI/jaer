package nrv.usb;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeSupport;
import java.nio.IntBuffer;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;
import java.util.prefs.Preferences;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;

import org.usb4java.BufferUtils;
import org.usb4java.ConfigDescriptor;
import org.usb4java.Device;
import org.usb4java.DeviceDescriptor;
import org.usb4java.DeviceHandle;
import org.usb4java.EndpointDescriptor;
import org.usb4java.Interface;
import org.usb4java.InterfaceDescriptor;
import org.usb4java.LibUsb;

import net.sf.jaer.aemonitor.AEListener;
import net.sf.jaer.aemonitor.AEMonitorInterface;
import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.aemonitor.AEPacketRawPool;
import net.sf.jaer.biasgen.Biasgen;
import net.sf.jaer.biasgen.BiasgenHardwareInterface;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.graphics.AEViewer;
import net.sf.jaer.JaerConstants;
import net.sf.jaer.event.EventPacket;
import net.sf.jaer.event.PacketBundle;
import net.sf.jaer.event.PacketBundlePool;
import net.sf.jaer.util.VendorPrefsMigration;
import nrv.chip.NRVConfig;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;
import net.sf.jaer.hardwareinterface.usb.HasUsbStatistics;
import net.sf.jaer.hardwareinterface.usb.LibUsbLinkInfo;
import net.sf.jaer.hardwareinterface.usb.UsbIds;
import net.sf.jaer.hardwareinterface.usb.ReaderBufferControl;
import net.sf.jaer.hardwareinterface.usb.USBInterface;
import net.sf.jaer.hardwareinterface.usb.USBPacketStatistics;
import net.sf.jaer.hardwareinterface.usb.UsbAsyncBulkReaderLifecycle;
import li.longi.USBTransferThread.RestrictedTransfer;
import net.sf.jaer.hardwareinterface.usb.UsbReaderBufferSettings;

/**
 * LibUsb driver for NRV DVS cameras (Cypress VID 0x04B4, PID 0x00F0 / 0x00F1).
 * DELTA01 engineering samples enumerate as a generic Cypress FX3 in Windows
 * Device Manager (name is not “NRV” or “DELTA01”).
 *
 * @see https://nrv.kr/
 */
public class NRVHardwareInterface implements BiasgenHardwareInterface, AEMonitorInterface, ReaderBufferControl, USBInterface, HasUsbStatistics {

    public static final short VID = (short) 0x04B4;
    public static final short PID_FX20 = (short) 0x00F0;
    /** CX3 bridge. Engineering-sample DELTA01 often appears in Device Manager as FX3. */
    public static final short PID_CX3 = (short) 0x00F1;

    private static final Logger log = Logger.getLogger("net.sf.jaer");
    private static final int AE_BUFFER_SIZE = 2_097_152;
    private static final int MAX_AE_BUFFER_SIZE = 10_000_000;
    /**
     * Host URB size. The FX20 and CX3 end each bulk IN at 65,504 bytes, just
     * under 64 KiB, so a larger FIFO stays empty and a smaller one splits a chunk.
     */
    public static final int USB_FIFO_SIZE = 64 * 1024;
    private static final int DEFAULT_USB_NUM_BUFFERS = 16;
    /** Bump when default FIFO/buffer tuning changes; migrates stored prefs once. */
    private static final int USB_READER_PREFS_VERSION = 1;
    static final String USB_FIFO_TOOLTIP = "<html>Fixed at 65,536 bytes for NRV.<br>"
            + "The camera ends each bulk read at 65,504 bytes (just under 64 KiB)."
            + " A larger host FIFO stays empty after that short packet.<br>"
            + "A smaller one splits one camera chunk across reads."
            + " Queue more chunks with Buffers.</html>";
    /** After hotplug, Linux can list the CX3 before config 1 / iface 0 exist. */
    private static final long CLAIM_RETRY_MS = 2000L;
    /** Shown at most once per JVM; ViewLoop retries open every few hundred ms. */
    private static final AtomicBoolean LINUX_UDEV_DIALOG_SHOWN = new AtomicBoolean();
    static final String LINUX_UDEV_RULES_FILE = "/etc/udev/rules.d/99-jaer-nrv.rules";
    /**
     * Same attributes as the iniVation {@code 00f1} line. That file does not
     * list FX20 {@code 00f0} (DELTA10), so the node stays {@code root:root}
     * and libusb gets {@code EACCES}.
     */
    static final String LINUX_UDEV_RULE =
            "SUBSYSTEM==\"usb\", ATTR{idVendor}==\"04b4\", ATTR{idProduct}==\"00f0\", MODE=\"0666\", GROUP=\"video\", TAG+=\"uaccess\", TAG+=\"udev-acl\"\n"
            + "SUBSYSTEM==\"usb\", ATTR{idVendor}==\"04b4\", ATTR{idProduct}==\"00f1\", MODE=\"0666\", GROUP=\"video\", TAG+=\"uaccess\", TAG+=\"udev-acl\"";
    /**
     * S5KRC1S {@code MODE_SELECT_r}. Settings files write {@code 20:0100=01} (stream on).
     * 0 is software standby. {@code USBTransferThread} resubmits while the sensor fills
     * bulk IN, so FIFO replace and playback pause must stand the chip down before join.
     */
    public static final int REG_MODE_SELECT = 0x0100;
    public static final int MODE_SELECT_STANDBY = 0;
    public static final int MODE_SELECT_STREAM = 1;
    /** Let in-flight URBs complete after stream-off before joining the reader. */
    private static final long STREAM_OFF_DRAIN_MS = 50L;
    private static final PropertyChangeEvent NEW_EVENTS_PROPERTY_CHANGE =
            new PropertyChangeEvent(NRVHardwareInterface.class, "NewEvents", null, null);

    private static final Preferences PREFS = JaerConstants.PREFS_ROOT_HARDWARE.node("NRV");
    /** Pref kill-switch for USB→PacketBundle polarity demux. */
    public static final String PREF_USB_TYPED_DEMUX = "usbTypedDemux";

    static {
        VendorPrefsMigration.migrateHardwarePrefs(VendorPrefsMigration.LEGACY_NRV_HW_PACKAGE, PREFS);
        UsbReaderBufferSettings.migrateLegacyRootKey(
                JaerConstants.PREFS_ROOT_HARDWARE, "NRV.AEReader.fifoSize", PREFS, UsbReaderBufferSettings.PREF_KEY_FIFO_SIZE);
        UsbReaderBufferSettings.migrateLegacyRootKey(
                JaerConstants.PREFS_ROOT_HARDWARE, "NRV.AEReader.numBuffers", PREFS, UsbReaderBufferSettings.PREF_KEY_NUM_BUFFERS);
        migrateUsbReaderPrefs();
    }

    private static void migrateUsbReaderPrefs() {
        if (PREFS.getInt("AEReader.prefsVersion", 0) >= USB_READER_PREFS_VERSION) {
            return;
        }
        PREFS.putInt(UsbReaderBufferSettings.PREF_KEY_FIFO_SIZE, USB_FIFO_SIZE);
        PREFS.putInt(UsbReaderBufferSettings.PREF_KEY_NUM_BUFFERS, DEFAULT_USB_NUM_BUFFERS);
        PREFS.putInt("AEReader.prefsVersion", USB_READER_PREFS_VERSION);
        log.info("NRV USB reader prefs set to " + USB_FIFO_SIZE + "-byte FIFO x "
                + DEFAULT_USB_NUM_BUFFERS + " buffers");
    }

    private final Preferences prefs = PREFS;
    private final Device device;
    private DeviceHandle deviceHandle;
    private DeviceDescriptor deviceDescriptor;
    private AEChip chip;
    private NRVI2CTransport i2cTransport;
    private NRVAEReader aeReader;
    private int buffersize = loadAeBufferSizePref();
    private int usbFifoSize = clampStoredFifo(UsbReaderBufferSettings.loadFifoSize(
            PREFS, UsbReaderBufferSettings.PREF_KEY_FIFO_SIZE, USB_FIFO_SIZE, log, "NRV"));
    private int usbNumBuffers = UsbReaderBufferSettings.loadNumBuffers(
            PREFS, UsbReaderBufferSettings.PREF_KEY_NUM_BUFFERS, DEFAULT_USB_NUM_BUFFERS, usbFifoSize, log, "NRV");
    private final AEPacketRawPool aePacketRawPool = new AEPacketRawPool(this);
    private final PacketBundlePool packetBundlePool = new PacketBundlePool();
    private PacketBundle lastPacketBundle = new PacketBundle();
    private volatile boolean usbTypedDemuxActive = PREFS.getBoolean(PREF_USB_TYPED_DEMUX, true);
    private final PropertyChangeSupport support = new PropertyChangeSupport(this);
    private final USBPacketStatistics usbPacketStatistics = new USBPacketStatistics();

    private boolean isOpened = false;
    private volatile boolean closing = false;
    private volatile boolean usbTransferFailed = false;
    private boolean eventAcquisitionEnabled = false;
    private boolean settingsApplied = false;
    /** True after {@code MODE_SELECT=1} (settings file or resume). */
    private volatile boolean sensorStreaming = false;
    /**
     * True only after this session writes {@code MODE_SELECT=0}. A fresh open leaves it false, so a
     * settings script that never mentions {@code MODE_SELECT} does not get a standby pulse.
     */
    private volatile boolean sensorHeldInStandby = false;
    /**
     * ViewLoop acquire and {@code resumeSiblingEventAcquisition} both call
     * {@link #setEventAcquisitionEnabled(boolean)} after an exclusive open.
     * The second must not write {@code MODE_SELECT} until the first has queued URBs.
     */
    private final Object acquisitionLock = new Object();
    /** Save As keeps bulk IN queued and drops events instead of MODE_SELECT=0. */
    private volatile boolean liveStreamHeld;
    private int eventCounter = 0;
    private int estimatedEventRate = 0;
    private String[] stringDescriptors = new String[3];
    private List<NRVRegisterSetting> loadedSettings;

    public NRVHardwareInterface(Device device) {
        this.device = device;
        log.fine("NRV USB typed demux=" + usbTypedDemuxActive + " (pref " + PREF_USB_TYPED_DEMUX + ")");
    }

    boolean isUsbTypedDemuxActive() {
        return usbTypedDemuxActive;
    }

    PacketBundlePool getPacketBundlePool() {
        return packetBundlePool;
    }

    private int loadAeBufferSizePref() {
        final int saved = prefs.getInt("NRV.aeBufferSize", AE_BUFFER_SIZE);
        if (saved == 100_000 || saved == 500_000) {
            prefs.putInt("NRV.aeBufferSize", AE_BUFFER_SIZE);
            return AE_BUFFER_SIZE;
        }
        if (saved < 1000 || saved > MAX_AE_BUFFER_SIZE) {
            log.warning("Invalid NRV.aeBufferSize " + saved + ", using " + AE_BUFFER_SIZE);
            prefs.putInt("NRV.aeBufferSize", AE_BUFFER_SIZE);
            return AE_BUFFER_SIZE;
        }
        return saved;
    }

    public DeviceHandle getDeviceHandle() {
        return deviceHandle;
    }

    AEPacketRawPool getAePacketRawPool() {
        return aePacketRawPool;
    }

    PropertyChangeSupport getReaderSupportInternal() {
        return support;
    }

    private NRVAEReader ensureAeReader() {
        if (aeReader == null) {
            aeReader = new NRVAEReader(this);
        }
        return aeReader;
    }

    int getEventCounter() {
        return eventCounter;
    }

    void setEventCounter(int eventCounter) {
        this.eventCounter = eventCounter;
    }

    public boolean isSettingsApplied() {
        return settingsApplied;
    }

    public void setSettingsApplied(boolean settingsApplied) {
        this.settingsApplied = settingsApplied;
    }

    public List<NRVRegisterSetting> getLoadedSettings() {
        return loadedSettings;
    }

    public void applySettings(List<NRVRegisterSetting> settings) throws HardwareInterfaceException {
        if (!isOpen()) {
            open();
        }
        if (i2cTransport == null) {
            throw new HardwareInterfaceException("I2C transport not initialized");
        }
        final boolean readerLive = eventAcquisitionEnabled
                && aeReader != null && aeReader.isTransferThreadAlive();
        for (NRVRegisterSetting setting : settings) {
            setting.setApplied(false);
            if (setting.isWait()) {
                try {
                    Thread.sleep(setting.getValue());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new HardwareInterfaceException("Interrupted during settings wait");
                }
                setting.setApplied(true);
            } else {
                i2cTransport.writeReg(setting.getSlaveAddr(), setting.getRegAddr(), setting.getValue());
                setting.setApplied(true);
                if (setting.getSlaveAddr() == NRVConfig.I2C_SLAVE
                        && setting.getRegAddr() == REG_MODE_SELECT) {
                    final boolean streaming = (setting.getValue() & 0xff) != MODE_SELECT_STANDBY;
                    sensorStreaming = streaming;
                    sensorHeldInStandby = !streaming;
                }
            }
        }
        loadedSettings = settings;
        settingsApplied = true;
        // A repeated MODE_SELECT=1 does not restart a scan that the new registers stopped.
        // Pulse 0 then 1 while the USB reader is already queued.
        if (readerLive) {
            log.info("NRV settings applied during live streaming; pulsing MODE_SELECT so the new registers start");
            resumeStreamingAfterUsbRestart(true);
            syncParserTimestampScale();
            if (aeReader != null) {
                aeReader.getParser().releaseTimestampHoldAfterSettings();
            }
        }
        support.firePropertyChange("settingsApplied", false, true);
        log.info("Wrote " + settings.size() + " registers from the settings file to the NRV camera");
    }

    /**
     * One slave-{@link NRVConfig#I2C_SLAVE} write. Does not load a settings file and does not
     * pulse other registers. A {@link #REG_MODE_SELECT} write updates the streaming flags and
     * leaves bulk IN queued.
     */
    public void writeI2cRegister(int regAddr, int value) throws HardwareInterfaceException {
        final int v = value & 0xff;
        writeRegister(NRVConfig.I2C_SLAVE, regAddr, v);
        if (regAddr == REG_MODE_SELECT) {
            final boolean streaming = v != MODE_SELECT_STANDBY;
            sensorStreaming = streaming;
            sensorHeldInStandby = !streaming;
            log.info("NRV MODE_SELECT=" + v + " (single register write)");
            // Starting the sensor resets its timestamp counter near 0. Arm the same
            // output-hold release a live settings apply uses, or the display stays
            // on the pre-stop timestamp.
            if (streaming && aeReader != null) {
                aeReader.getParser().releaseTimestampHoldAfterSettings();
            }
        } else {
            log.info(String.format("NRV register 0x%04X=%02X", regAddr, v));
        }
    }

    /**
     * Writes one I2C register without modifying the loaded settings file.
     */
    public void writeRegister(int slaveAddr, int regAddr, int value) throws HardwareInterfaceException {
        if (!isOpen()) {
            open();
        }
        if (i2cTransport == null) {
            throw new HardwareInterfaceException("I2C transport not initialized");
        }
        i2cTransport.writeReg(slaveAddr, regAddr, value);
    }

    /**
     * Notifies the USB parser to drop stale ref/full timestamp state after timing I2C writes.
     */
    public void notifyTimingRegisterChanged(int regAddr, String reason) {
        if (aeReader != null) {
            syncParserTimestampScale();
            aeReader.resyncTimingAfterRegisterChange(regAddr, reason);
        }
    }

    /** Push TSTAMP_REF / TSTAMP_SUB and host-time stretch into the live USB parser. */
    public void syncParserTimestampScale() {
        if (aeReader == null) {
            return;
        }
        if (chip != null && chip.getBiasgen() instanceof NRVConfig config) {
            aeReader.getParser().setTimestampScale(
                    config.getTstampRefUnitVal(),
                    config.getTimestampSubUnitCombined());
            aeReader.getParser().setHostTimeStretchEnabled(config.isHostTimeStretchEnabled());
        } else {
            aeReader.getParser().setHostTimeStretchEnabled(S5KRC1SParser.defaultHostTimeStretchEnabled());
        }
    }

    public void setHostTimeStretchEnabled(boolean enabled) {
        if (aeReader != null) {
            aeReader.getParser().setHostTimeStretchEnabled(enabled);
        }
    }

    /**
     * Unstretched device microseconds since the last software timestamp zero,
     * or {@code null} until that zero. Host-time stretch does not change this.
     */
    public Long rawDeviceElapsedUs() {
        if (aeReader == null) {
            return null;
        }
        S5KRC1SParser.ClockDrift sample = aeReader.getParser().sampleClockDrift();
        if (sample == null) {
            return null;
        }
        return sample.deviceElapsedUs;
    }

    /** True when viewer timestamps are scaled onto computer time. */
    public boolean usesHostTimeStretch() {
        return aeReader != null && aeReader.getParser().isHostTimeStretchEnabled();
    }

    @Override
    public synchronized void open() throws HardwareInterfaceException {
        if (isOpen()) {
            return;
        }
        deviceHandle = new DeviceHandle();
        int status = LibUsb.open(device, deviceHandle);
        if (status != LibUsb.SUCCESS) {
            deviceHandle = null;
            throw new HardwareInterfaceException("open(): " + LibUsb.errorName(status) + libUsbOpenHint(status));
        }

        try {
            deviceDescriptor = new DeviceDescriptor();
            status = LibUsb.getDeviceDescriptor(device, deviceDescriptor);
            if (status != LibUsb.SUCCESS) {
                throw new HardwareInterfaceException("getDeviceDescriptor(): " + LibUsb.errorName(status));
            }

            acquireDevice();
            selectI2CTransport(deviceDescriptor.idProduct());

            // Never issue USB string-descriptor control transfers during open.
            // On Windows WinUSB that transfer has no timeout and can hang
            // jaer-aemon-open (same class as CypressFX3 / Prophesee).
            stringDescriptors[0] = "NRV";
            stringDescriptors[1] = getTypeName();
            if (device != null) {
                stringDescriptors[2] = String.format("bus%d-addr%d",
                        LibUsb.getBusNumber(device), LibUsb.getDeviceAddress(device));
            }
            log.info("NRV device opened VID:PID="
                    + String.format("%04x:%04x", deviceDescriptor.idVendor(), deviceDescriptor.idProduct())
                    + " (skipping USB string descriptors)");

            usbTransferFailed = false;
            closing = false;
            sensorStreaming = false;
            sensorHeldInStandby = false;
            isOpened = true;
            LibUsbLinkInfo.logOnOpen(log, "NRV", device, deviceDescriptor, deviceHandle);
            logUsbEndpoints();
        } catch (HardwareInterfaceException | RuntimeException e) {
            closePartialOpen();
            throw e;
        }
    }

    /** Drop a libusb handle from a failed {@link #open()} so the next open is not NOT_FOUND. */
    private void closePartialOpen() {
        final DeviceHandle handle = deviceHandle;
        deviceHandle = null;
        deviceDescriptor = null;
        i2cTransport = null;
        isOpened = false;
        if (handle == null) {
            return;
        }
        try {
            LibUsb.close(handle);
        } catch (Exception e) {
            log.fine("NRV close after failed open: " + e.getMessage());
        }
    }

    /**
     * Hint after {@link LibUsb#open} failure. WinUSB/Zadig is Windows-only;
     * ACCESS/BUSY often means another process holds the device.
     */
    static String libUsbOpenHint(int status) {
        if (status != LibUsb.ERROR_ACCESS && status != LibUsb.ERROR_NOT_SUPPORTED
                && status != LibUsb.ERROR_BUSY) {
            return "";
        }
        final String os = System.getProperty("os.name", "");
        if (os.startsWith("Windows")) {
            return " Install WinUSB via Zadig (not libusb-win32) for VID 04B4 PID 00F0/00F1.";
        }
        if (os.contains("Linux")) {
            return " Close other jAER/SDK instances, or check udev permissions for 04b4:00f0/00f1.";
        }
        return " Close other processes using the camera.";
    }

    static String linuxUdevInstallCommands() {
        return "sudo tee " + LINUX_UDEV_RULES_FILE + " >/dev/null <<'EOF'\n"
                + LINUX_UDEV_RULE + "\n"
                + "EOF\n"
                + "sudo udevadm control --reload-rules\n"
                + "sudo udevadm trigger\n";
    }

    /**
     * Once per JVM, on Linux {@code LIBUSB_ERROR_ACCESS}, post a udev how-to dialog on the EDT.
     * Safe to call from ViewLoop.
     */
    public static void maybeShowLinuxUdevAccessDialog(final Component parent, final Throwable error) {
        if (error == null || error.getMessage() == null
                || !error.getMessage().contains("LIBUSB_ERROR_ACCESS")) {
            return;
        }
        if (!System.getProperty("os.name", "").contains("Linux")) {
            return;
        }
        if (!LINUX_UDEV_DIALOG_SHOWN.compareAndSet(false, true)) {
            return;
        }
        final Runnable r = () -> showLinuxUdevAccessDialog(parent);
        if (SwingUtilities.isEventDispatchThread()) {
            r.run();
        } else {
            SwingUtilities.invokeLater(r);
        }
    }

    private static void showLinuxUdevAccessDialog(final Component parent) {
        final String commands = linuxUdevInstallCommands();
        final JPanel panel = new JPanel();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        final JLabel intro = new JLabel("<html>"
                + "jAER cannot open the NRV camera (USB <code>04b4:00f0</code> DELTA10 / FX20"
                + " or <code>04b4:00f1</code> CX3)."
                + " Linux denied libusb access (<code>LIBUSB_ERROR_ACCESS</code>).<br><br>"
                + "<b>1.</b> Copy the commands below.<br>"
                + "<b>2.</b> Paste them into a terminal and run them (enter your sudo password).<br>"
                + "<b>3.</b> Unplug the camera, plug it back in, then choose it again from the"
                + " Interface menu (or restart jAER).<br><br>"
                + "If it still fails, close another jAER, the NRV SDK, flashy, or caer."
                + "</html>");
        intro.setAlignmentX(Component.LEFT_ALIGNMENT);
        panel.add(intro);
        panel.add(Box.createVerticalStrut(8));

        final JTextArea area = new JTextArea(commands);
        area.setEditable(false);
        area.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        area.setLineWrap(false);
        area.setTabSize(4);
        area.selectAll();
        final JScrollPane scroll = new JScrollPane(area);
        scroll.setAlignmentX(Component.LEFT_ALIGNMENT);
        scroll.setPreferredSize(new Dimension(640, 140));
        panel.add(scroll);
        panel.add(Box.createVerticalStrut(8));

        final JButton copy = new JButton("Copy commands");
        copy.setAlignmentX(Component.LEFT_ALIGNMENT);
        copy.addActionListener(e -> {
            Toolkit.getDefaultToolkit().getSystemClipboard()
                    .setContents(new StringSelection(area.getText()), null);
            copy.setText("Copied");
        });
        panel.add(copy);

        final JPanel wrap = new JPanel(new BorderLayout());
        wrap.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        wrap.add(panel, BorderLayout.CENTER);

        JOptionPane.showMessageDialog(parent, wrap,
                "Linux USB permission for NRV camera",
                JOptionPane.WARNING_MESSAGE);
    }

    /**
     * Called from the USB transfer thread when bulk reads fail (e.g. unplug).
     * Must not call {@link #close()} on the transfer thread (would deadlock).
     */
    void markUsbDisconnected(int transferStatus) {
        if (usbTransferFailed || closing) {
            return;
        }
        usbTransferFailed = true;
        log.warning("NRV USB disconnected: " + LibUsb.errorName(transferStatus));
        // Do not hold this monitor across close(): AEReader stop + LibUsb.close
        // join would block synchronized open() / ViewLoop for the whole teardown.
        new Thread(this::close, "NRV-USB-disconnect").start();
    }

    void recoverFailedBufferReconfig(Exception cause) {
        log.warning("NRV USB reader session failed (" + cause + "); closing device instead of overlapping transfers");
        if (!isOpen() || closing) {
            return;
        }
        markUsbDisconnected(LibUsb.ERROR_IO);
    }

    boolean isUsbTransferFailed() {
        return usbTransferFailed;
    }

    boolean isClosing() {
        return closing;
    }

    /**
     * Stand the S5KRC1S down ({@code MODE_SELECT=0}) so {@code USBTransferThread}
     * can drain URBs. Call before {@code interruptAndJoin}. Same role as EVK4
     * ISSD stop and Mini/Micro {@code DVS_RUN=0}.
     */
    void quiesceStreamingForUsbRestart() {
        writeModeSelect(MODE_SELECT_STANDBY, true);
    }

    /**
     * Restore streaming after URBs are queued (FIFO replace or playback→LIVE).
     * Pulses {@code MODE_SELECT} 0 then 1 only when this session already wrote standby.
     * A settings script that omits {@code MODE_SELECT}, and a first start after open, only write 1.
     */
    void resumeStreamingAfterUsbRestart() {
        resumeStreamingAfterUsbRestart(sensorHeldInStandby);
    }

    /**
     * @param restartEdge true to write standby, wait, then stream, while URBs
     *                    are already queued. FX20 {@code ReadThread} primes the
     *                    pipe before data and resets the endpoint when a transfer
     *                    is stuck. A lone {@code MODE_SELECT=1} after the Save As
     *                    dialog left the bus idle does not restart the scan.
     */
    void resumeStreamingAfterUsbRestart(boolean restartEdge) {
        if (restartEdge) {
            writeModeSelect(MODE_SELECT_STANDBY, false, "stream off (restart edge)");
            try {
                Thread.sleep(STREAM_OFF_DRAIN_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        writeModeSelect(MODE_SELECT_STREAM, false, "stream on");
    }

    /**
     * Save As. Leave the sensor in stream mode and keep endpoint 0x81 queued.
     * Standing down and idling the bus does not restart on MODE_SELECT=1; a later
     * pipe reset dropped the FX20 off the bus (LIBUSB_TRANSFER_NO_DEVICE) and
     * events returned only after re-enumeration.
     */
    public void holdLiveStream() {
        liveStreamHeld = true;
        if (aeReader != null) {
            aeReader.setDiscardEvents(true);
        }
        synchronized (aePacketRawPool) {
            aePacketRawPool.reset();
            packetBundlePool.reset();
            eventCounter = 0;
        }
        log.info("NRV live stream held; bulk IN stays queued");
    }

    public void releaseLiveStreamHold() {
        liveStreamHeld = false;
        if (aeReader != null) {
            aeReader.setDiscardEvents(false);
        }
        log.info("NRV live stream hold released");
    }

    public boolean isLiveStreamHeld() {
        return liveStreamHeld;
    }

    private void writeModeSelect(int value, boolean drainAfterStandby) {
        writeModeSelect(value, drainAfterStandby,
                value == MODE_SELECT_STANDBY ? "stream off before USB join" : "stream on");
    }

    private void writeModeSelect(int value, boolean drainAfterStandby, String reason) {
        final NRVI2CTransport i2c = i2cTransport;
        if (i2c == null || !isOpened) {
            return;
        }
        try {
            i2c.writeReg(NRVConfig.I2C_SLAVE, REG_MODE_SELECT, value);
            sensorStreaming = value != MODE_SELECT_STANDBY;
            sensorHeldInStandby = !sensorStreaming;
            log.info("NRV MODE_SELECT=" + value + " (" + reason + ")");
            if (drainAfterStandby && value == MODE_SELECT_STANDBY) {
                Thread.sleep(STREAM_OFF_DRAIN_MS);
            }
        } catch (HardwareInterfaceException e) {
            log.warning("NRV MODE_SELECT=" + value + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void selectI2CTransport(short pid) throws HardwareInterfaceException {
        if (pid == PID_FX20) {
            i2cTransport = new NRVI2CFX20Transport(deviceHandle);
        } else if (pid == PID_CX3) {
            i2cTransport = new NRVI2CCX3Transport(deviceHandle);
        } else {
            throw new HardwareInterfaceException("Unsupported NRV PID: " + String.format("%04x", pid));
        }
    }

    private void acquireDevice() throws HardwareInterfaceException {
        final int autoDetach = LibUsb.setAutoDetachKernelDriver(deviceHandle, true);
        if (autoDetach != LibUsb.SUCCESS && autoDetach != LibUsb.ERROR_NOT_SUPPORTED) {
            log.fine("setAutoDetachKernelDriver: " + LibUsb.errorName(autoDetach));
        }
        if (LibUsb.kernelDriverActive(deviceHandle, 0) == 1) {
            final int detach = LibUsb.detachKernelDriver(deviceHandle, 0);
            if (detach != LibUsb.SUCCESS && detach != LibUsb.ERROR_NOT_SUPPORTED) {
                log.warning("detachKernelDriver: " + LibUsb.errorName(detach));
            }
        }
        ensureUsbConfiguration();
        int status = LibUsb.ERROR_OTHER;
        int attempt = 0;
        final long deadline = System.currentTimeMillis() + CLAIM_RETRY_MS;
        while (System.currentTimeMillis() < deadline) {
            status = LibUsb.claimInterface(deviceHandle, 0);
            if (status == LibUsb.SUCCESS) {
                if (attempt > 0) {
                    log.info("NRV claimInterface succeeded after " + attempt + " retries");
                }
                return;
            }
            if (status != LibUsb.ERROR_NOT_FOUND && status != LibUsb.ERROR_BUSY
                    && status != LibUsb.ERROR_NO_DEVICE) {
                break;
            }
            attempt++;
            log.fine("NRV claimInterface " + LibUsb.errorName(status) + " attempt " + attempt
                    + "; setting config 1 and retrying");
            ensureUsbConfiguration();
            try {
                Thread.sleep(50);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        String hint = (status == LibUsb.ERROR_ACCESS || status == LibUsb.ERROR_BUSY)
                ? " Another process may hold the CX3/FX20, or the driver is not WinUSB."
                : (status == LibUsb.ERROR_NOT_FOUND
                        ? " Device may still be enumerating after hotplug; try USB Interface → Refresh."
                        : "");
        throw new HardwareInterfaceException("claimInterface(): " + LibUsb.errorName(status) + hint);
    }

    /** Active configuration endpoints. Delta10 FX20 may not use the CX3 bulk IN. */
    private void logUsbEndpoints() {
        final ConfigDescriptor config = new ConfigDescriptor();
        final int status = LibUsb.getActiveConfigDescriptor(device, config);
        if (status != LibUsb.SUCCESS) {
            log.warning("NRV config descriptor: " + LibUsb.errorName(status));
            return;
        }
        try {
            final StringBuilder sb = new StringBuilder("NRV USB endpoints:");
            for (final Interface iface : config.iface()) {
                for (final InterfaceDescriptor alt : iface.altsetting()) {
                    sb.append(String.format(" iface=%d alt=%d class=0x%02x eps=%d",
                            alt.bInterfaceNumber() & 0xFF,
                            alt.bAlternateSetting() & 0xFF,
                            alt.bInterfaceClass() & 0xFF,
                            alt.bNumEndpoints() & 0xFF));
                    for (final EndpointDescriptor ep : alt.endpoint()) {
                        sb.append(String.format(" [ep=0x%02x attr=0x%02x max=%d]",
                                ep.bEndpointAddress() & 0xFF,
                                ep.bmAttributes() & 0xFF,
                                ep.wMaxPacketSize() & 0xFFFF));
                    }
                }
            }
            log.info(sb.toString());
        } finally {
            LibUsb.freeConfigDescriptor(config);
        }
    }

    /** CX3 after hotplug is often still config 0; claim iface 0 then returns NOT_FOUND. */
    private void ensureUsbConfiguration() {
        final IntBuffer activeConfig = BufferUtils.allocateIntBuffer();
        try {
            final int rc = LibUsb.getConfiguration(deviceHandle, activeConfig);
            if (rc == LibUsb.SUCCESS && activeConfig.get() == 1) {
                return;
            }
            if (rc != LibUsb.SUCCESS) {
                log.fine("NRV getConfiguration: " + LibUsb.errorName(rc));
            }
        } catch (Exception e) {
            log.fine("NRV getConfiguration: " + e.getMessage());
        }
        final int set = LibUsb.setConfiguration(deviceHandle, 1);
        if (set != LibUsb.SUCCESS) {
            log.fine("NRV setConfiguration(1): " + LibUsb.errorName(set));
        }
    }

    private void releaseDevice() throws HardwareInterfaceException {
        final int status = LibUsb.releaseInterface(deviceHandle, 0);
        if (status != LibUsb.SUCCESS) {
            throw new HardwareInterfaceException("releaseInterface(): " + LibUsb.errorName(status));
        }
    }

    private static final long LIBUSB_CLOSE_TIMEOUT_MS = 2000L;

    @Override
    public void close() {
        final NRVAEReader currentReader = aeReader;
        if (currentReader != null && currentReader.isTransferThread()) {
            log.warning("NRV close() from AEReader; deferring off that thread so join can succeed");
            UsbAsyncBulkReaderLifecycle.closeHostOffReaderThread(this::close);
            return;
        }
        final NRVAEReader reader;
        synchronized (this) {
            if (!isOpened && deviceHandle == null) {
                return;
            }
            if (closing) {
                return;
            }
            closing = true;
            reader = aeReader;
        }
        log.info("NRV close: MODE_SELECT=0 then stop AEReader");
        boolean readerDead = true;
        try {
            quiesceStreamingForUsbRestart();
            if (reader != null) {
                try {
                    readerDead = reader.stopThread();
                } catch (Exception e) {
                    log.warning("Error stopping NRV AEReader on close: " + e.getMessage());
                    readerDead = false;
                }
            }
        } finally {
            // Keep I2C until after stream-off + join. ViewLoop sees closing=true.
            synchronized (this) {
                isOpened = false;
                eventAcquisitionEnabled = false;
                aeReader = null;
                deviceDescriptor = null;
                i2cTransport = null;
                settingsApplied = false;
                sensorStreaming = false;
                sensorHeldInStandby = false;
                usbTransferFailed = false;
                aePacketRawPool.reset();
            }
        }
        final DeviceHandle handle;
        synchronized (this) {
            handle = deviceHandle;
            deviceHandle = null;
        }
        try {
            if (handle == null) {
                return;
            }
            if (UsbAsyncBulkReaderLifecycle.abandonNativeHandle(readerDead, log, "NRV")) {
                return;
            }
        // releaseInterface / LibUsb.close can hang forever on Windows WinUSB; bound it.
        Thread usbClose = new Thread(() -> {
            try {
                final int status = LibUsb.releaseInterface(handle, 0);
                if (status != LibUsb.SUCCESS) {
                    log.warning("releaseInterface on close: " + LibUsb.errorName(status));
                }
            } catch (Exception e) {
                log.warning("Error releasing NRV interface on close: " + e.getMessage());
            }
            try {
                LibUsb.close(handle);
            } catch (Exception e) {
                log.warning("Error in LibUsb.close: " + e.getMessage());
            }
        }, "NRV-LibUsb-close");
        usbClose.setDaemon(true);
        usbClose.start();
        try {
            usbClose.join(LIBUSB_CLOSE_TIMEOUT_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (usbClose.isAlive()) {
            log.warning("NRV LibUsb.close/releaseInterface timed out after "
                    + LIBUSB_CLOSE_TIMEOUT_MS + " ms; abandoning daemon teardown thread");
        }
        } finally {
            closing = false;
        }
    }

    @Override
    public boolean isOpen() {
        return isOpened;
    }

    @Override
    public String getTypeName() {
        if (deviceDescriptor == null) {
            return "NRV DVS";
        }
        if (deviceDescriptor.idProduct() == PID_FX20) {
            return "NRV DVS FX20";
        }
        if (deviceDescriptor.idProduct() == PID_CX3) {
            return "NRV DVS CX3";
        }
        return "NRV DVS";
    }

    /** Libusb device pointer for identity compares; does not open the handle. */
    public Device getLibUsbDevice() {
        return device;
    }

    @Override
    public String toString() {
        try {
            if (isOpened && stringDescriptors != null && stringDescriptors[1] != null
                    && !stringDescriptors[1].isBlank()) {
                String sn = (stringDescriptors[2] != null && !stringDescriptors[2].isBlank())
                        ? " " + stringDescriptors[2] : "";
                return stringDescriptors[1] + sn;
            }
            return UsbIds.unopenedLabel(this, getTypeName());
        } catch (RuntimeException e) {
            return getTypeName();
        }
    }

    @Override
    public AEPacketRaw acquireAvailableEventsFromDriver() throws HardwareInterfaceException {
        if (usbTransferFailed || closing) {
            throw new HardwareInterfaceException("NRV USB device disconnected");
        }
        if (!isOpen()) {
            open();
        }
        ensureSettingsBeforeAcquisition();
        if (!settingsApplied) {
            synchronized (aePacketRawPool) {
                aePacketRawPool.swap();
                packetBundlePool.swap();
                lastPacketBundle = packetBundlePool.readBuffer();
                eventCounter = 0;
            }
            if (aeReader != null) {
                aeReader.onWriteBufferConsumed();
            }
            return aePacketRawPool.readBuffer();
        }
        if (!eventAcquisitionEnabled) {
            AEViewer viewer = chip != null ? chip.getAeViewer() : null;
            if (viewer != null && viewer.isLiveUsbPausedForRecordingDialog()) {
                return aePacketRawPool.readBuffer();
            }
            if (net.sf.jaer.hardwareinterface.usb.LibUsbAsyncReaderRegistry.eventLoopsPausedForExclusiveSync()) {
                synchronized (aePacketRawPool) {
                    aePacketRawPool.swap();
                    packetBundlePool.swap();
                    lastPacketBundle = packetBundlePool.readBuffer();
                    eventCounter = 0;
                }
                return aePacketRawPool.readBuffer();
            }
            setEventAcquisitionEnabled(true);
        }
        final AEPacketRaw lastEventsAcquired;
        synchronized (aePacketRawPool) {
            aePacketRawPool.swap();
            packetBundlePool.swap();
            lastPacketBundle = packetBundlePool.readBuffer();
            eventCounter = 0;
            lastEventsAcquired = aePacketRawPool.readBuffer();
        }
        if (aeReader != null) {
            aeReader.onWriteBufferConsumed();
        }
        final int nEvents = usbTypedDemuxActive
                ? lastPacketBundle.getNumPolarityEvents()
                : lastEventsAcquired.getNumEvents();
        if (usbTypedDemuxActive) {
            computeEstimatedEventRate(lastPacketBundle);
        } else {
            computeEstimatedEventRate(lastEventsAcquired);
        }
        if (nEvents != 0 || lastEventsAcquired.overrunOccuredFlag) {
            support.firePropertyChange(NEW_EVENTS_PROPERTY_CHANGE);
        }
        return lastEventsAcquired;
    }

    @Override
    public PacketBundle acquireAvailablePacketBundle() throws HardwareInterfaceException {
        if (!usbTypedDemuxActive) {
            return null;
        }
        acquireAvailableEventsFromDriver();
        return lastPacketBundle;
    }

    private String defaultSettingsPath() {
        return "deviceSettings/NRV/" + NRVConfig.defaultSettingsFilename(getPID());
    }

    private void ensureSettingsBeforeAcquisition() throws HardwareInterfaceException {
        if (settingsApplied) {
            return;
        }
        if (loadedSettings != null) {
            applySettings(loadedSettings);
            return;
        }
        if (chip != null && chip.getBiasgen() instanceof NRVConfig config) {
            if (!config.ensureAppliedToHardware()) {
                log.warning("NRV: register settings not applied — load " + defaultSettingsPath()
                        + " via Biases > File > Load settings");
            }
        }
    }

    private void computeEstimatedEventRate(AEPacketRaw events) {
        if (events == null || events.getNumEvents() < 2) {
            estimatedEventRate = 0;
            return;
        }
        final int[] ts = events.getTimestamps();
        final int n = events.getNumEvents();
        final int dt = ts[n - 1] - ts[0];
        if (dt <= 0) {
            estimatedEventRate = 0;
        } else {
            estimatedEventRate = (int) ((1e6f * n) / dt);
        }
    }

    private void computeEstimatedEventRate(PacketBundle bundle) {
        if (bundle == null) {
            estimatedEventRate = 0;
            return;
        }
        final EventPacket<?> polarity = bundle.getFirstPolarityPacket();
        if (polarity == null || polarity.getSize() < 2) {
            estimatedEventRate = 0;
            return;
        }
        final int n = polarity.getSize();
        final int t0 = polarity.getEvent(0).timestamp;
        final int t1 = polarity.getEvent(n - 1).timestamp;
        final int dt = t1 - t0;
        if (dt <= 0) {
            estimatedEventRate = 0;
        } else {
            estimatedEventRate = (int) ((1e6f * n) / dt);
        }
    }

    @Override
    public int getNumEventsAcquired() {
        return eventCounter;
    }

    @Override
    public AEPacketRaw getEvents() {
        throw new UnsupportedOperationException("Use acquireAvailableEventsFromDriver()");
    }

    @Override
    public void resetTimestamps() {
        log.info("NRV resetTimestamps(): zeroing jAER time at current device time (no hardware reset on CX3/FX20)");
        if (aeReader != null) {
            aeReader.resetTimestamps();
        }
        // Drop events already parsed with the previous origin so muxed recordings
        // do not mix ~session-age timestamps with the new zero.
        synchronized (aePacketRawPool) {
            aePacketRawPool.reset();
            packetBundlePool.reset();
            eventCounter = 0;
        }
    }

    @Override
    public boolean overrunOccurred() {
        return aePacketRawPool.readBuffer().overrunOccuredFlag;
    }

    @Override
    public boolean allocatesRawEventArrays() {
        return !usbTypedDemuxActive;
    }

    @Override
    public int getAEBufferSize() {
        return buffersize;
    }

    @Override
    public void setAEBufferSize(int size) {
        if (size < 1000 || size > MAX_AE_BUFFER_SIZE) {
            log.warning("Ignoring unreasonable aeBufferSize " + size
                    + " (allowed range 1000.." + MAX_AE_BUFFER_SIZE + ")");
            return;
        }
        buffersize = size;
        prefs.putInt("NRV.aeBufferSize", size);
        allocateAEBuffers();
    }

    private void allocateAEBuffers() {
        synchronized (aePacketRawPool) {
            aePacketRawPool.allocateMemory();
        }
    }

    @Override
    public void setEventAcquisitionEnabled(boolean enable) throws HardwareInterfaceException {
        synchronized (acquisitionLock) {
            if (closing) {
                return;
            }
            if (enable) {
                // The in-progress start owns the restart edge. A second caller
                // that sees the thread already alive used to write MODE_SELECT
                // before awaitQueued returned, and FX20 bulk IN stayed at 0.
                if (eventAcquisitionEnabled && aeReader != null && aeReader.isTransferThreadAlive()) {
                    return;
                }
                ensureSettingsBeforeAcquisition();
                if (!settingsApplied) {
                    log.warning("NRV: event reader not started until settings are applied "
                            + "(Biases > File > Load settings, or " + defaultSettingsPath() + ")");
                    return;
                }
                if (aeReader == null) {
                    aeReader = new NRVAEReader(this);
                    allocateAEBuffers();
                }
                syncParserTimestampScale();
                aeReader.startThread();
                resumeStreamingAfterUsbRestart();
            } else if (aeReader != null) {
                liveStreamHeld = false;
                aeReader.setDiscardEvents(false);
                aeReader.stopThread();
            }
            eventAcquisitionEnabled = enable;
        }
    }

    @Override
    public boolean isEventAcquisitionEnabled() {
        return eventAcquisitionEnabled;
    }

    @Override
    public void addAEListener(AEListener listener) {
        support.addPropertyChangeListener(listener);
    }

    @Override
    public void removeAEListener(AEListener listener) {
        support.removePropertyChangeListener(listener);
    }

    @Override
    public int getMaxCapacity() {
        return MAX_AE_BUFFER_SIZE;
    }

    @Override
    public int getEstimatedEventRate() {
        return estimatedEventRate;
    }

    @Override
    public int getTimestampTickUs() {
        return 1;
    }

    @Override
    public void setChip(AEChip chip) {
        this.chip = chip;
    }

    @Override
    public AEChip getChip() {
        return chip;
    }

    @Override
    public String[] getStringDescriptors() {
        if (stringDescriptors == null) {
            return new String[]{"", "", ""};
        }
        return stringDescriptors.clone();
    }

    /**
     * Populate device descriptor from libusb without claiming the interface.
     */
    public void ensureUsbDeviceDescriptor() {
        if (UsbIds.descriptorReadable(deviceDescriptor)) {
            return;
        }
        deviceDescriptor = UsbIds.readDeviceDescriptor(device);
    }

    @Override
    public short getVID_THESYCON_FX2_CPLD() {
        ensureUsbDeviceDescriptor();
        try {
            return deviceDescriptor == null ? VID : deviceDescriptor.idVendor();
        } catch (IllegalStateException e) {
            deviceDescriptor = null;
            return VID;
        }
    }

    @Override
    public short getPID() {
        ensureUsbDeviceDescriptor();
        try {
            return deviceDescriptor == null ? 0 : deviceDescriptor.idProduct();
        } catch (IllegalStateException e) {
            deviceDescriptor = null;
            return 0;
        }
    }

    @Override
    public short getDID() {
        ensureUsbDeviceDescriptor();
        try {
            return deviceDescriptor == null ? 0 : deviceDescriptor.bcdDevice();
        } catch (IllegalStateException e) {
            deviceDescriptor = null;
            return 0;
        }
    }

    @Override
    public void setPowerDown(boolean powerDown) throws HardwareInterfaceException {
        log.info("setPowerDown(" + powerDown + ") not implemented for NRV devices");
    }

    @Override
    public void sendConfiguration(Biasgen biasgen) throws HardwareInterfaceException {
        if (biasgen instanceof NRVConfig config && config.getLoadedSettings() != null) {
            applySettings(config.getLoadedSettings());
            return;
        }
        if (loadedSettings != null) {
            applySettings(loadedSettings);
        }
    }

    @Override
    public void flashConfiguration(Biasgen biasgen) throws HardwareInterfaceException {
        log.info("flashConfiguration not supported for NRV devices");
    }

    @Override
    public byte[] formatConfigurationBytes(Biasgen biasgen) {
        return new byte[0];
    }

    private static int clampStoredFifo(int loaded) {
        if (loaded == USB_FIFO_SIZE) {
            return loaded;
        }
        log.info("NRV USB FIFO " + loaded + " bytes clamped to " + USB_FIFO_SIZE);
        return UsbReaderBufferSettings.applyFifoSize(
                PREFS, UsbReaderBufferSettings.PREF_KEY_FIFO_SIZE, USB_FIFO_SIZE, log, "NRV");
    }

    @Override
    public int getMinFifoSize() {
        return USB_FIFO_SIZE;
    }

    @Override
    public int getMaxFifoSize() {
        return USB_FIFO_SIZE;
    }

    @Override
    public String getFifoSizeToolTip() {
        return USB_FIFO_TOOLTIP;
    }

    @Override
    public int getFifoSize() {
        return usbFifoSize;
    }

    @Override
    public void setFifoSize(int fifoSize) {
        if (fifoSize != USB_FIFO_SIZE) {
            log.info("NRV USB FIFO is fixed at " + USB_FIFO_SIZE + " bytes; ignoring " + fifoSize);
        }
        this.usbFifoSize = UsbReaderBufferSettings.applyFifoSize(
                prefs, UsbReaderBufferSettings.PREF_KEY_FIFO_SIZE, USB_FIFO_SIZE, log, "NRV");
        this.usbNumBuffers = UsbReaderBufferSettings.applyNumBuffers(
                prefs, UsbReaderBufferSettings.PREF_KEY_NUM_BUFFERS, usbNumBuffers, this.usbFifoSize, log, "NRV");
        if (aeReader != null) {
            aeReader.applyBufferSettingsAndRestart(usbFifoSize, usbNumBuffers);
        }
    }

    @Override
    public int getNumBuffers() {
        return usbNumBuffers;
    }

    @Override
    public void setNumBuffers(int numBuffers) {
        this.usbNumBuffers = UsbReaderBufferSettings.applyNumBuffers(
                prefs, UsbReaderBufferSettings.PREF_KEY_NUM_BUFFERS, numBuffers, usbFifoSize, log, "NRV");
        if (aeReader != null) {
            aeReader.applyBufferSettingsAndRestart(usbFifoSize, usbNumBuffers);
        }
    }

    @Override
    public boolean isUsbBufferReconfigPending() {
        return aeReader != null && aeReader.isBufferReconfigPending();
    }

    @Override
    public int getActiveFifoSize() {
        return aeReader != null ? aeReader.getActiveFifoSize() : usbFifoSize;
    }

    @Override
    public int getActiveNumBuffers() {
        return aeReader != null ? aeReader.getActiveNumBuffers() : usbNumBuffers;
    }

    @Override
    public UsbAsyncBulkReaderLifecycle.Status getUsbBufferConfigStatus() {
        return aeReader != null ? aeReader.getBufferConfigStatus() : null;
    }

    @Override
    public PropertyChangeSupport getReaderSupport() {
        return support;
    }

    void noteUsbTransfer(RestrictedTransfer transfer) {
        usbPacketStatistics.addSample(transfer, getActiveFifoSize(), getActiveNumBuffers());
    }

    @Override
    public void setShowUsbStatistics(boolean yes) {
        usbPacketStatistics.setPipeParams(getActiveFifoSize(), getActiveNumBuffers());
        usbPacketStatistics.setShowUsbStatistics(yes);
    }

    @Override
    public void setPrintUsbStatistics(boolean yes) {
        usbPacketStatistics.setPipeParams(getActiveFifoSize(), getActiveNumBuffers());
        usbPacketStatistics.setPrintUsbStatistics(yes);
    }

    @Override
    public boolean isShowUsbStatistics() {
        return usbPacketStatistics.isShowUsbStatistics();
    }

    @Override
    public boolean isPrintUsbStatistics() {
        return usbPacketStatistics.isPrintUsbStatistics();
    }

    @Override
    public USBPacketStatistics.Snapshot snapshotUsbStatistics() {
        return usbPacketStatistics.peekSnapshot();
    }

    @Override
    public USBPacketStatistics.Snapshot takeUsbStatisticsSnapshot() {
        return usbPacketStatistics.takeSnapshot();
    }

    @Override
    public void resetUsbStatistics() {
        usbPacketStatistics.reset();
    }
}
