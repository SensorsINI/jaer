/*
 * Copyright (C) 2021 arios.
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
package es.us.atc.jaer.hardwareinterface;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.opalkelly.frontpanel.okCFrontPanel;
import com.opalkelly.frontpanel.okEUSBSpeed;
import com.opalkelly.frontpanel.okFrontPanel;
import com.opalkelly.frontpanel.okTDeviceInfo;
import de.thesycon.usbio.PnPNotifyInterface;
import java.awt.GraphicsEnvironment;
import java.beans.PropertyChangeEvent;
import java.beans.PropertyChangeSupport;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.lang.reflect.InvocationTargetException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.nio.file.Files;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.prefs.Preferences;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.JFileChooser;
import javax.swing.JOptionPane;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileFilter;
import javax.swing.filechooser.FileNameExtensionFilter;
import net.sf.jaer.JaerConstants;
import net.sf.jaer.aemonitor.AEListener;
import net.sf.jaer.aemonitor.AEMonitorInterface;
import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.aemonitor.AEPacketRawPool;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;
import net.sf.jaer.hardwareinterface.usb.ReaderBufferControl;
import net.sf.jaer.hardwareinterface.usb.UsbAsyncBulkReaderLifecycle;

/**
 * Monitor-only interface to the OKAERTool AER tool running on an Opal Kelly USB 3.0 board.
 * Ported from the pyOKAERTool Python driver (monitor mode).
 * <p>
 * Protocol: the FPGA sends pairs of little-endian 32-bit words (timestamp, address) through the block pipe
 * {@link #OUTPIPE_ENDPOINT}. The timestamp is an absolute counter (okClk, 100.8 MHz) that free-runs from 0 while the
 * monitor command is active. A pair with both words equal to 0xFFFFFFFF marks a timestamp counter overflow. The two
 * MSBs of the address word identify the input port.
 *
 * @author Antonio Ríos, University of Seville, arios@us.es, 01/02/2021
 */
public class OpalKellyFX3Monitor implements AEMonitorInterface, PnPNotifyInterface, ReaderBufferControl {

    private static final Logger LOG = Logger.getLogger("net.sf.jaer");

    // Opal Kelly endpoints; must match okt_cu.vhd
    public static final int OUTPIPE_ENDPOINT = 0xA0;
    public static final int INWIRE_COMMAND_ENDPOINT = 0x00;
    public static final int INWIRE_SELINPUT_ENDPOINT = 0x01;
    public static final int INWIRE_RESET_ENDPOINT = 0x02;
    public static final int INWIRE_CONFIG_ENDPOINT = 0x03;

    private static final int COMMAND_IDLE = 0;
    private static final int COMMAND_MONITOR = 1;
    private static final int COMMAND_PASS = 2;
    private static final int COMMAND_CONFIG_PORT_A = 8;
    private static final int RESET_INTERNAL = 1;
    private static final long RESET_HOLD_MS = 100;

    /** Cascade NAS configuration space (see the pyOKAERTool test notebooks). */
    private static final int[] PDM2SPIKES_PARAMS = {0x0005, 0x0006, 0x734B, 0x39C8};
    private static final int[] I2S2SPIKES_PARAMS = {0x000F};
    private static final int PDM2SPIKES_ADDR = 0x0000;
    private static final int I2S2SPIKES_ADDR = 0x0008;
    private static final int FILTERS_LEFT_ADDR = 0x0009;
    private static final int FILTERS_RIGHT_ADDR = 0x010D;
    private static final int CASCADE_CONFIG_FORMAT_VERSION = 1;
    private static final String CASCADE_CONFIG_RESOURCE = "CFBank_64_20_22000.json";
    /** Bit files containing the Cascade NAS, e.g. CNAS_okaertool_XEM6310.bit or CPNAS_okaertool_XEM7310.bit. */
    private static final Pattern CASCADE_BIT_PATTERN = Pattern.compile("^C(P)?NAS_.*\\.bit$", Pattern.CASE_INSENSITIVE);

    /** Input port bits of the input selection wire. */
    public static final int PORT_A = 1;
    public static final int PORT_B = 2;
    public static final int PORT_C = 4;

    private static final long TIMESTAMP_WRAP_VALUE = 1L << 32;
    private static final int OVERFLOW_MARKER = 0xFFFFFFFF;
    private static final int ADDRESS_MASK = 0x3FFFFFFF;
    private static final int SPIKE_SIZE_BYTES = 8;

    /** Timestamp counter runs on okClk (100.8 MHz). */
    private static final double TICK_US_CLK_FPGA = 1.0 / 100.8;
    private static final int TICK_US = 1;

    private static final int USB_TIMEOUT_MS = 500;
    /** Opal Kelly okCFrontPanel::Timeout error code. */
    private static final int OK_ERROR_TIMEOUT = -2;
    private static final long STOP_JOIN_TIMEOUT_MS = 3000;

    private static final Pattern MODEL_PATTERN = Pattern.compile("XEM\\d{4}", Pattern.CASE_INSENSITIVE);

    private static final Preferences prefs = JaerConstants.PREFS_ROOT_HARDWARE.node("OpalKellyFX3Monitor");
    private static final String PREF_AEBUFFERSIZE = "aeBufferSize";
    private static final String PREF_USBBLOCKSIZE = "usbBlockSize";
    private static final String PREF_BITFILE = "bitFile";

    private static final int MIN_AEBUFFERSIZE = 1024;
    private static final int DEFAULT_AEBUFFERSIZE = 64 * 1024;
    private static final int MAX_AEBUFFERSIZE = 8 * 1024 * 1024;
    private static final int MIN_USBBLOCKSIZE = 16;
    private static final int DEFAULT_USBBLOCKSIZE = 1024;
    private static final int MAX_USBBLOCKSIZE = 16 * 1024;
    private static final int NUM_USB_PIPES = 1;

    private final int deviceIndex;
    private okFrontPanel device;
    /** Serializes every access to the device; it is not thread safe. */
    private final Object deviceLock = new Object();

    /** The pool of raw AE packets, used for data transfer */
    private final AEPacketRawPool aePacketRawPool;
    private volatile AEPacketRaw lastEventsAcquired = new AEPacketRaw();
    private volatile boolean overrunOccuredFlag;
    private int estimatedEventRate;

    public final PropertyChangeSupport support = new PropertyChangeSupport(this);
    public final PropertyChangeEvent NEW_EVENTS_PROPERTY_CHANGE = new PropertyChangeEvent(this, "NewEvents", null, null);

    private int aeBufferSize; // Must be a multiple of usbBlockSize
    private volatile int usbBlockSize;
    private volatile int inputsMask;
    private volatile OperationMode operationMode = OperationMode.IDLE;

    public enum OperationMode {
        IDLE, MONITOR, PASS
    }

    protected volatile AEOpalKellyReader AEReader;
    /** Accumulated timestamp wrap offset in FPGA ticks; only touched by the reader thread. */
    private long globalTicks;

    private volatile boolean eventAcquisitionEnabled;
    private volatile boolean isOpenedDevice;
    private volatile boolean awaitingUserInput;
    private AEChip chip;
    private String typeName = "OpalKellyFX3Monitor";

    public OpalKellyFX3Monitor() {
        this(0);
    }

    public OpalKellyFX3Monitor(int deviceIndex) {
        this.deviceIndex = deviceIndex;
        this.usbBlockSize = DEFAULT_USBBLOCKSIZE;
        this.aeBufferSize = prefs.getInt(PREF_AEBUFFERSIZE, DEFAULT_AEBUFFERSIZE);
        int blockSize = prefs.getInt(PREF_USBBLOCKSIZE, DEFAULT_USBBLOCKSIZE);
        if (blockSize >= MIN_USBBLOCKSIZE && blockSize <= MAX_USBBLOCKSIZE) {
            this.usbBlockSize = blockSize;
        }
        if (aeBufferSize < MIN_AEBUFFERSIZE || aeBufferSize > MAX_AEBUFFERSIZE) {
            aeBufferSize = DEFAULT_AEBUFFERSIZE;
        }
        this.aeBufferSize = alignToBlock(aeBufferSize);
        this.aePacketRawPool = new AEPacketRawPool(this);
    }

    /** Rounds the buffer size down to a multiple of the USB block size (at least one block). */
    private int alignToBlock(int size) {
        return Math.max(usbBlockSize, (size / usbBlockSize) * usbBlockSize);
    }

    @Override
    public AEPacketRaw acquireAvailableEventsFromDriver() throws HardwareInterfaceException {
        synchronized (aePacketRawPool) {
            if (!eventAcquisitionEnabled) {
                lastEventsAcquired = new AEPacketRaw();
                estimatedEventRate = 0;
                return lastEventsAcquired;
            }
            aePacketRawPool.swap();
            this.lastEventsAcquired = aePacketRawPool.readBuffer();
            this.overrunOccuredFlag = lastEventsAcquired.overrunOccuredFlag;
        }
        computeEstimatedEventRate(lastEventsAcquired);
        if (lastEventsAcquired.getNumEvents() != 0) {
            support.firePropertyChange(NEW_EVENTS_PROPERTY_CHANGE); // call listeners
        }
        return this.lastEventsAcquired;
    }

    void computeEstimatedEventRate(AEPacketRaw events) {
        if (events == null || events.getNumEvents() < 2) {
            this.estimatedEventRate = 0;
        } else {
            int[] ts = events.getTimestamps();
            int n = events.getNumEvents();
            int dt = ts[n - 1] - ts[0];
            this.estimatedEventRate = dt > 0 ? (int) (1e6f * (float) n / (float) dt) : 0;
        }
    }

    @Override
    public int getNumEventsAcquired() {
        return this.lastEventsAcquired.getNumEvents();
    }

    @Override
    public AEPacketRaw getEvents() {
        return this.lastEventsAcquired;
    }

    /**
     * The FPGA counter free-runs from 0 while the monitor command is active, so restarting the capture
     * (idle, then monitor) resets the hardware timestamps.
     */
    @Override
    public synchronized void resetTimestamps() {
        if (!isEventAcquisitionEnabled()) {
            return;
        }
        try {
            stopCapture();
            startCapture();
        } catch (HardwareInterfaceException ex) {
            LOG.log(Level.WARNING, "Could not restart capture to reset timestamps: {0}", ex.toString());
        }
    }

    @Override
    public boolean overrunOccurred() {
        return this.overrunOccuredFlag;
    }

    @Override
    public int getAEBufferSize() {
        return this.aeBufferSize;
    }

    @Override
    public void setAEBufferSize(int AEBufferSize) {
        if (AEBufferSize < MIN_AEBUFFERSIZE || AEBufferSize > MAX_AEBUFFERSIZE) {
            LOG.log(Level.WARNING, "ignoring unreasonable aeBufferSize of {0}, choose a size between {1} and {2}", new Object[]{AEBufferSize, MIN_AEBUFFERSIZE, MAX_AEBUFFERSIZE});
            return;
        }
        if (AEBufferSize % usbBlockSize != 0) {
            LOG.log(Level.WARNING, "ignoring aeBufferSize of {0}, it must be a multiple of the USB block size {1}", new Object[]{AEBufferSize, usbBlockSize});
            return;
        }
        this.aeBufferSize = AEBufferSize;
        synchronized (aePacketRawPool) {
            aePacketRawPool.allocateMemory();
        }
        prefs.putInt(PREF_AEBUFFERSIZE, this.aeBufferSize);
    }

    @Override
    public synchronized void setEventAcquisitionEnabled(boolean enable) throws HardwareInterfaceException {
        if (enable) {
            if (AEReader == null) {
                startCapture();
            }
        } else {
            stopCapture();
        }
    }

    private void requireOpen() throws HardwareInterfaceException {
        if (device == null || !isOpenedDevice) {
            throw new HardwareInterfaceException("OpalKellyFX3Monitor is not open");
        }
    }

    private void writeWire(int endpoint, int value) throws HardwareInterfaceException {
        synchronized (deviceLock) {
            if (device == null) {
                throw new HardwareInterfaceException("OpalKellyFX3Monitor is not open");
            }
            okCFrontPanel.ErrorCode error = device.SetWireInValue(endpoint, value);
            if (error == okCFrontPanel.ErrorCode.NoError) {
                error = device.UpdateWireIns();
            }
            if (error != okCFrontPanel.ErrorCode.NoError) {
                throw new HardwareInterfaceException("Could not write OKAERTool wire " + endpoint + ": " + error);
            }
        }
    }

    /** Internal reset of the OKAERTool (wire 0x02), held for 100 ms like pyOKAERTool.reset_board('internal'). */
    private void resetBoard() throws HardwareInterfaceException {
        writeWire(INWIRE_RESET_ENDPOINT, RESET_INTERNAL);
        try {
            Thread.sleep(RESET_HOLD_MS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        writeWire(INWIRE_RESET_ENDPOINT, 0);
    }

    /** Writes a 16-bit register (address in the upper 16 bits of the config wire). */
    private void setConfig(int command, int registerAddress, int registerValue) throws HardwareInterfaceException {
        writeWire(INWIRE_CONFIG_ENDPOINT, ((registerAddress & 0xFFFF) << 16) | (registerValue & 0xFFFF));
        writeWire(INWIRE_COMMAND_ENDPOINT, command);
        writeWire(INWIRE_COMMAND_ENDPOINT, COMMAND_IDLE);
        writeWire(INWIRE_CONFIG_ENDPOINT, 0);
    }

    private static List<Integer> loadCascadeFilterParams() throws HardwareInterfaceException {
        try (InputStream in = OpalKellyFX3Monitor.class.getResourceAsStream(CASCADE_CONFIG_RESOURCE)) {
            if (in == null) {
                throw new HardwareInterfaceException("Resource " + CASCADE_CONFIG_RESOURCE + " not found");
            }
            return parseCascadeFilterParams(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new HardwareInterfaceException("Could not read " + CASCADE_CONFIG_RESOURCE + ": " + ex);
        }
    }

    static List<Integer> parseCascadeFilterParams(String text) throws HardwareInterfaceException {
        if (text == null) {
            throw new HardwareInterfaceException("Cascade NAS JSON must not be null");
        }
        final JsonElement root;
        try {
            root = new JsonParser().parse(text);
        } catch (JsonParseException | IllegalStateException ex) {
            throw new HardwareInterfaceException("Invalid Cascade NAS JSON: " + ex.getMessage());
        }
        if (root == null || !root.isJsonObject()) {
            throw new HardwareInterfaceException("Cascade NAS JSON must contain a root object");
        }
        JsonObject config = root.getAsJsonObject();
        if (requireCascadeInteger(config, "formatVersion") != CASCADE_CONFIG_FORMAT_VERSION) {
            throw new HardwareInterfaceException("Unsupported Cascade NAS JSON format version");
        }
        JsonElement filtersElement = config.get("filters");
        if (filtersElement == null || !filtersElement.isJsonArray()) {
            throw new HardwareInterfaceException("Cascade NAS JSON must contain a filters array");
        }
        JsonArray filters = filtersElement.getAsJsonArray();
        int expectedFilters = (FILTERS_RIGHT_ADDR - FILTERS_LEFT_ADDR) / 4;
        if (filters.size() != expectedFilters) {
            throw new HardwareInterfaceException("Expected " + expectedFilters + " Cascade NAS filters, found " + filters.size());
        }

        List<Integer> values = new ArrayList<>(expectedFilters * 4);
        for (int i = 0; i < filters.size(); i++) {
            JsonElement filterElement = filters.get(i);
            if (!filterElement.isJsonObject()) {
                throw new HardwareInterfaceException("Cascade NAS filter " + i + " must be an object");
            }
            JsonObject filter = filterElement.getAsJsonObject();
            if (requireCascadeInteger(filter, "index") != i) {
                throw new HardwareInterfaceException("Cascade NAS filter indexes must be ordered from 0 to " + (expectedFilters - 1));
            }
            requireCascadeNumber(filter, "idealCutoffHz");
            requireCascadeNumber(filter, "realCutoffHz");
            requireCascadeNumber(filter, "errorPercent");
            for (String name : new String[]{"freqDiv", "spikesDivFb", "spikesDivOut", "spikesDivBpf"}) {
                int value = requireCascadeInteger(filter, name);
                if (value < 0 || value > 0xffff) {
                    throw new HardwareInterfaceException("Cascade NAS " + name + " must be a 16-bit unsigned value");
                }
                values.add(value);
            }
        }
        return values;
    }

    private static int requireCascadeInteger(JsonObject object, String name) throws HardwareInterfaceException {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new HardwareInterfaceException("Cascade NAS field " + name + " must be an integer");
        }
        try {
            return element.getAsBigDecimal().intValueExact();
        } catch (ArithmeticException | NumberFormatException ex) {
            throw new HardwareInterfaceException("Cascade NAS field " + name + " must be an integer");
        }
    }

    private static double requireCascadeNumber(JsonObject object, String name) throws HardwareInterfaceException {
        JsonElement element = object.get(name);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw new HardwareInterfaceException("Cascade NAS field " + name + " must be numeric");
        }
        double value = element.getAsDouble();
        if (!Double.isFinite(value)) {
            throw new HardwareInterfaceException("Cascade NAS field " + name + " must be finite");
        }
        return value;
    }

    /** Configures the stereo 64-channel Cascade NAS inside the FPGA, as done in the pyOKAERTool notebook. */
    private void configureCascadeNas() throws HardwareInterfaceException {
        List<Integer> filters = loadCascadeFilterParams();
        resetBoard();
        writeCascadeNas(COMMAND_CONFIG_PORT_A, filters);
    }

    private void writeCascadeNas(int command, List<Integer> filters) throws HardwareInterfaceException {
        int addr = PDM2SPIKES_ADDR;
        for (int ear = 0; ear < 2; ear++) {
            for (int v : PDM2SPIKES_PARAMS) {
                setConfig(command, addr++, v);
            }
        }
        for (int v : I2S2SPIKES_PARAMS) {
            setConfig(command, I2S2SPIKES_ADDR, v);
        }
        addr = FILTERS_LEFT_ADDR;
        for (int v : filters) {
            setConfig(command, addr++, v);
        }
        addr = FILTERS_RIGHT_ADDR;
        for (int v : filters) {
            setConfig(command, addr++, v);
        }
        LOG.log(Level.INFO, "Cascade NAS configured with {0} filters per cochlea", filters.size() / 4);
    }

    private void startCapture() throws HardwareInterfaceException {
        requireOpen();
        if (inputsMask == 0) {
            throw new HardwareInterfaceException("Select at least one input port before starting MONITOR");
        }
        synchronized (aePacketRawPool) {
            aePacketRawPool.reset();
        }
        lastEventsAcquired = new AEPacketRaw();
        globalTicks = 0;
        LOG.log(Level.INFO, "OpalKellyFX3Monitor starting monitor, inputs mask {0}, USB block {1}, transfer {2} bytes",
                new Object[]{inputsMask, usbBlockSize, aeBufferSize});
        writeWire(INWIRE_SELINPUT_ENDPOINT, inputsMask);
        // Same sequence as the Python notebook: reset the board so every capture starts from a clean state
        resetBoard();
        writeWire(INWIRE_COMMAND_ENDPOINT, COMMAND_MONITOR);
        AEReader = new AEOpalKellyReader();
        eventAcquisitionEnabled = true;
        operationMode = OperationMode.MONITOR;
        AEReader.start();
    }

    private void stopCapture() throws HardwareInterfaceException {
        synchronized (aePacketRawPool) {
            synchronized (aePacketRawPool) {
                eventAcquisitionEnabled = false;
            }
            lastEventsAcquired = new AEPacketRaw();
        }
        AEOpalKellyReader reader = AEReader;
        if (reader != null) {
            reader.finish();
            try {
                reader.join(STOP_JOIN_TIMEOUT_MS);
                if (reader.isAlive()) {
                    throw new HardwareInterfaceException("OKAERTool reader thread did not stop");
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new HardwareInterfaceException("Interrupted while stopping OKAERTool reader");
            }
        }
        AEReader = null;
        writeWire(INWIRE_COMMAND_ENDPOINT, COMMAND_IDLE);
        operationMode = OperationMode.IDLE;
    }

    @Override
    public boolean isEventAcquisitionEnabled() {
        return this.eventAcquisitionEnabled;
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
        return MAX_AEBUFFERSIZE;
    }

    @Override
    public int getEstimatedEventRate() {
        return this.estimatedEventRate;
    }

    @Override
    public int getTimestampTickUs() {
        return TICK_US;
    }

    @Override
    public void setChip(AEChip chip) {
        this.chip = chip;
    }

    @Override
    public AEChip getChip() {
        return this.chip;
    }

    @Override
    public String getTypeName() {
        return typeName;
    }

    @Override
    public String toString() {
        return "OKAERTool";
    }

    /** @return the selected input ports as a bit mask of {@link #PORT_A}, {@link #PORT_B}, {@link #PORT_C} */
    public int getInputsMask() {
        return inputsMask;
    }

    public OperationMode getOperationMode() {
        return operationMode;
    }

    /** Changes the selected inputs and operation mode. Call off the Swing event thread. */
    public synchronized void setOperationMode(OperationMode mode, int mask) throws HardwareInterfaceException {
        requireOpen();
        validateModeInputs(mode, mask);
        stopCapture();
        inputsMask = mask;
        if (mode == OperationMode.IDLE) {
            writeWire(INWIRE_SELINPUT_ENDPOINT, mask);
        }
        if (mode == OperationMode.MONITOR) {
            startCapture();
        } else if (mode == OperationMode.PASS) {
            writeWire(INWIRE_SELINPUT_ENDPOINT, mask);
            writeWire(INWIRE_COMMAND_ENDPOINT, COMMAND_PASS);
            operationMode = OperationMode.PASS;
        }
    }

    static void validateModeInputs(OperationMode mode, int mask) throws HardwareInterfaceException {
        if (mode == null || (mask & ~(PORT_A | PORT_B | PORT_C)) != 0) {
            throw new HardwareInterfaceException("Select a mode and valid input ports");
        }
        if (mode != OperationMode.IDLE && mask == 0) {
            throw new HardwareInterfaceException("Select at least one input port for MONITOR or PASS");
        }
    }

    /** Loads the Cascade NAS JSON configuration for one selected input and leaves the tool idle. */
    public synchronized void configureCascadeNas(File file, int port) throws HardwareInterfaceException {
        requireOpen();
        if (port != PORT_A && port != PORT_B && port != PORT_C) {
            throw new HardwareInterfaceException("Select one configuration port");
        }
        final List<Integer> filters;
        try {
            filters = parseCascadeFilterParams(Files.readString(file.toPath(), StandardCharsets.UTF_8));
        } catch (IOException ex) {
            throw new HardwareInterfaceException("Could not read Cascade NAS file: " + ex.getMessage());
        }
        stopCapture();
        try {
            writeCascadeNas(COMMAND_CONFIG_PORT_A * port, filters);
        } finally {
            writeWire(INWIRE_COMMAND_ENDPOINT, COMMAND_IDLE);
        }
    }

    /**
     * Selects the input ports to capture; applied the next time the acquisition starts. With a single port selected
     * the port bits are stripped from the addresses; with several ports the two MSBs of each address identify the port
     * (0 = A, 1 = B, 2 = C).
     */
    public void setInputsMask(int mask) {
        mask &= (PORT_A | PORT_B | PORT_C);
        if (mask == 0) {
            LOG.warning("OpalKellyFX3Monitor: at least one input port must be selected");
            return;
        }
        this.inputsMask = mask;
    }

    @Override
    public synchronized void close() {
        if (device == null) {
            return;
        }
        try {
            setEventAcquisitionEnabled(false);
        } catch (HardwareInterfaceException ex) {
            LOG.log(Level.WARNING, ex.toString());
        }
        synchronized (deviceLock) {
            if (device != null) {
                device.Close();
                device.delete();
                device = null;
            }
        }
        this.isOpenedDevice = false;
    }

    @Override
    public synchronized void open() throws HardwareInterfaceException {
        if (isOpenedDevice) {
            return;
        }
        try {
            OpalKellyFX3Factory.loadNativeLibraries();
        } catch (UnsatisfiedLinkError e) {
            throw new HardwareInterfaceException("OpalKelly okjFrontPanel native library not loaded: " + e.getMessage());
        }
        okFrontPanel panel = new okFrontPanel();
        File bitFileUsed;
        try {
            String serial = panel.GetDeviceListSerial(deviceIndex);
            okCFrontPanel.ErrorCode error = panel.OpenBySerial(serial == null ? "" : serial);
            if (error != okCFrontPanel.ErrorCode.NoError) {
                throw new HardwareInterfaceException("Could not open Opal Kelly device " + deviceIndex + ": " + error);
            }
            okTDeviceInfo info = new okTDeviceInfo();
            error = panel.GetDeviceInfo(info);
            if (error != okCFrontPanel.ErrorCode.NoError) {
                throw new HardwareInterfaceException("Opal Kelly GetDeviceInfo failed: " + error);
            }
            String productName = info.getProductName();
            typeName = "OKAERTool (" + productName + ")";
            bitFileUsed = programFpga(panel, productName);
            configureUsbBlockSize(info.getUsbSpeed());
            info.delete();
            panel.SetTimeout(USB_TIMEOUT_MS);
        } catch (HardwareInterfaceException | RuntimeException ex) {
            panel.Close();
            panel.delete();
            throw ex instanceof HardwareInterfaceException ? (HardwareInterfaceException) ex
                    : new HardwareInterfaceException(ex.toString());
        }
        synchronized (deviceLock) {
            device = panel;
        }
        this.isOpenedDevice = true;
        try {
            writeWire(INWIRE_COMMAND_ENDPOINT, COMMAND_IDLE);
            if (bitFileUsed != null && CASCADE_BIT_PATTERN.matcher(bitFileUsed.getName()).matches()) {
                configureCascadeNas();
            } else {
                LOG.info("Cascade NAS not configured (bit file is not a CNAS/CPNAS design or none was programmed)");
            }
            writeWire(INWIRE_SELINPUT_ENDPOINT, 0);
            inputsMask = 0;
            operationMode = OperationMode.IDLE;
            LOG.info("OKAERTool ready in IDLE with no input ports selected");
        } catch (HardwareInterfaceException ex) {
            close();
            throw ex;
        }
        LOG.log(Level.INFO, "OpalKellyFX3Monitor opened {0}", typeName);
    }

    /** @return board model such as "XEM6310" or "XEM7310" from a product name such as "XEM6310-LX150" */
    static String boardModel(String productName) {
        Matcher m = MODEL_PATTERN.matcher(productName == null ? "" : productName);
        return m.find() ? m.group().toUpperCase() : null;
    }

    /**
     * Asks the user for the FPGA .bit file matching the board model (the XEM6310 and XEM7310 need different files) and
     * programs the FPGA with it. If the user cancels, the FPGA is left as it is, assuming it is already programmed.
     */
    private File programFpga(okFrontPanel panel, String productName) throws HardwareInterfaceException {
        String model = boardModel(productName);
        File bitFile = chooseBitFile(model, productName);
        if (bitFile == null) {
            LOG.info("No OKAERTool bit file selected; assuming the FPGA is already programmed");
            return null;
        }
        okCFrontPanel.ErrorCode error = panel.ConfigureFPGA(bitFile.getAbsolutePath());
        if (error != okCFrontPanel.ErrorCode.NoError) {
            throw new HardwareInterfaceException("Could not program FPGA with " + bitFile + ": " + error);
        }
        if (model != null) {
            prefs.put(PREF_BITFILE + "." + model, bitFile.getAbsolutePath());
        }
        LOG.log(Level.INFO, "OKAERTool FPGA programmed with {0}", bitFile);
        return bitFile;
    }

    /** Shows the chooser on the EDT; in headless mode returns the last file used with this board model, if any. */
    private File chooseBitFile(String model, String productName) {
        String key = PREF_BITFILE + "." + (model == null ? "other" : model);
        File last = new File(prefs.get(key, ""));
        // AEViewer aborts open() after 25 s, so answer the dialog quickly (the last file is preselected);
        // -Dokaertool.reuseBitFile=true skips the dialog and reuses the last file
        if (GraphicsEnvironment.isHeadless()
                || (last.isFile() && Boolean.getBoolean("okaertool.reuseBitFile"))) {
            return last.isFile() ? last : null;
        }
        final File[] result = new File[1];
        Runnable r = () -> result[0] = showBitFileChooser(model, productName, last);
        awaitingUserInput = true;
        try {
            if (SwingUtilities.isEventDispatchThread()) {
                r.run();
            } else {
                SwingUtilities.invokeAndWait(r);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (InvocationTargetException ex) {
            LOG.log(Level.WARNING, "Bit file chooser failed: {0}", ex.getCause());
        } finally {
            awaitingUserInput = false;
        }
        return result[0];
    }

    /** True while open() waits for the user to choose the .bit file; AEViewer does not apply its open timeout then. */
    public boolean isAwaitingUserInput() {
        return awaitingUserInput;
    }

    private File showBitFileChooser(String model, String productName, File last) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Select the OKAERTool .bit file for the " + productName + " board (Cancel: keep current FPGA configuration)");
        chooser.setAcceptAllFileFilterUsed(false);
        FileNameExtensionFilter allBits = new FileNameExtensionFilter("FPGA bit files (*.bit)", "bit");
        FileFilter modelBits = model == null ? null : new FileFilter() {
            @Override
            public boolean accept(File f) {
                return f.isDirectory() || (f.getName().toLowerCase().endsWith(".bit") && f.getName().toUpperCase().contains(model));
            }

            @Override
            public String getDescription() {
                return model + " bit files";
            }
        };
        if (modelBits != null) {
            chooser.addChoosableFileFilter(modelBits);
        }
        chooser.addChoosableFileFilter(allBits);
        chooser.setFileFilter(modelBits != null ? modelBits : allBits);
        // The file field stays empty so the user has to click the file explicitly; the last folder is remembered
        if (last.getParentFile() != null && last.getParentFile().isDirectory()) {
            chooser.setCurrentDirectory(last.getParentFile());
        }
        // Ownerless dialogs can open behind the jAER window; use an always-on-top invisible owner
        javax.swing.JDialog owner = new javax.swing.JDialog();
        owner.setUndecorated(true);
        owner.setAlwaysOnTop(true);
        owner.setSize(1, 1);
        owner.setLocationRelativeTo(null);
        owner.setVisible(true);
        LOG.log(Level.INFO, "Waiting for the user to choose the .bit file for {0} (dialog may be behind other windows)", productName);
        try {
            while (chooser.showDialog(owner, "Program FPGA") == JFileChooser.APPROVE_OPTION) {
                File f = chooser.getSelectedFile();
                Matcher m = MODEL_PATTERN.matcher(f.getName());
                if (!f.isFile()) {
                    JOptionPane.showMessageDialog(owner, f + " does not exist.", "OKAERTool", JOptionPane.ERROR_MESSAGE);
                } else if (model != null && m.find() && !m.group().equalsIgnoreCase(model)) {
                    JOptionPane.showMessageDialog(owner, f.getName() + " is for the " + m.group().toUpperCase()
                            + " but the connected board is a " + productName + ".", "OKAERTool", JOptionPane.ERROR_MESSAGE);
                } else {
                    return f;
                }
            }
        } finally {
            owner.dispose();
        }
        return null;
    }

    /** The maximum block size depends on the negotiated USB speed. */
    private void configureUsbBlockSize(okEUSBSpeed speed) {
        int block;
        if (speed == okEUSBSpeed.okUSBSPEED_SUPER) {
            block = 16 * 1024;
        } else if (speed == okEUSBSpeed.okUSBSPEED_HIGH) {
            block = 1024;
        } else {
            block = 64;
        }
        // One block per USB transfer (as large as the speed allows): the FPGA only releases data in blocks, and
        // small transfers keep the latency low for real-time display. aeBufferSize is the event buffer capacity.
        usbBlockSize = block;
        aeBufferSize = alignToBlock(aeBufferSize);
        LOG.log(Level.INFO, "OKAERTool USB speed {0}: block size {1}, event buffer {2} bytes", new Object[]{speed, usbBlockSize, aeBufferSize});
    }

    @Override
    public boolean isOpen() {
        return this.isOpenedDevice;
    }

    @Override
    public void onAdd() {
        LOG.log(Level.INFO, "OpalKellyFX3Monitor device added");
    }

    @Override
    public void onRemove() {
        LOG.log(Level.INFO, "OpalKellyFX3Monitor device removed");
    }

    @Override
    public int getFifoSize() {
        return usbBlockSize;
    }

    @Override
    public int getActiveFifoSize() {
        AEOpalKellyReader reader = AEReader;
        return eventAcquisitionEnabled && reader != null ? reader.blockSize : usbBlockSize;
    }

    @Override
    public UsbAsyncBulkReaderLifecycle.Status getUsbBufferConfigStatus() {
        int requested = getFifoSize();
        int active = getActiveFifoSize();
        boolean pending = eventAcquisitionEnabled && requested != active;
        return new UsbAsyncBulkReaderLifecycle.Status(
                !eventAcquisitionEnabled || pending ? UsbAsyncBulkReaderLifecycle.Phase.STORED_FOR_NEXT_START
                        : UsbAsyncBulkReaderLifecycle.Phase.ACTIVE,
                new UsbAsyncBulkReaderLifecycle.Config(requested, NUM_USB_PIPES),
                new UsbAsyncBulkReaderLifecycle.Config(active, NUM_USB_PIPES), 0,
                pending ? "Restart MONITOR to apply" : null);
    }

    @Override
    public void setFifoSize(int fifoSize) {
        int size = Math.max(MIN_USBBLOCKSIZE, Math.min(MAX_USBBLOCKSIZE, fifoSize));
        if (size != fifoSize) {
            LOG.log(Level.WARNING, "USB block size {0} out of range [{1}, {2}], using {3}", new Object[]{fifoSize, MIN_USBBLOCKSIZE, MAX_USBBLOCKSIZE, size});
        }
        usbBlockSize = size;
        if (eventAcquisitionEnabled && getActiveFifoSize() != size) {
            LOG.info("USB block size stored for next MONITOR start; current capture keeps its active size");
        }
        if (aeBufferSize % usbBlockSize != 0) {
            aeBufferSize = alignToBlock(aeBufferSize);
            LOG.log(Level.INFO, "Transfer length adjusted to {0} to be a multiple of the USB block size", aeBufferSize);
            synchronized (aePacketRawPool) {
                aePacketRawPool.allocateMemory();
            }
            prefs.putInt(PREF_AEBUFFERSIZE, aeBufferSize);
        }
        prefs.putInt(PREF_USBBLOCKSIZE, usbBlockSize);
    }

    @Override
    public int getNumBuffers() {
        return NUM_USB_PIPES;
    }

    @Override
    public void setNumBuffers(int numBuffers) {
        LOG.log(Level.WARNING, "USB pipes cannot be modified.");
    }

    @Override
    public PropertyChangeSupport getReaderSupport() {
        return this.support;
    }

    public class AEOpalKellyReader extends Thread {

        private volatile boolean running = true;
        private final byte[] usbBuffer = new byte[usbBlockSize];
        private final int blockSize = usbBlockSize;
        private final int captureInputsMask = inputsMask;

        public AEOpalKellyReader() {
            setName("OpalKellyFX3Monitor AEReader");
            setDaemon(true);
        }

        @Override
        public void run() {
            long startNs = System.nanoTime();
            long bytesReceived = 0;
            long timeouts = 0;
            long emptyReads = 0;
            boolean reportedNoData = false;
            while (running) {
                int readBytes;
                synchronized (deviceLock) {
                    if (device == null) {
                        break;
                    }
                    readBytes = device.ReadFromBlockPipeOut(OUTPIPE_ENDPOINT, blockSize, usbBuffer.length, usbBuffer);
                }
                if (readBytes > 0) {
                    if (bytesReceived == 0) {
                        LOG.log(Level.INFO, "OKAERTool monitor inputs {0}: first USB block {1} bytes after {2} ms ({3} timeouts, {4} empty reads)",
                                new Object[]{captureInputsMask, readBytes, (System.nanoTime() - startNs) / 1_000_000, timeouts, emptyReads});
                    }
                    bytesReceived += readBytes;
                    translateEvents(usbBuffer, readBytes);
                } else if (readBytes == OK_ERROR_TIMEOUT) {
                    timeouts++;
                    if (running) {
                        LOG.log(Level.SEVERE, "OKAERTool USB read timeout with inputs {0}: switching to IDLE. "
                                + "Select the OKAERTool interface again and reprogram the FPGA with the .bit file.", captureInputsMask);
                        synchronized (aePacketRawPool) {
                            eventAcquisitionEnabled = false;
                        }
                        operationMode = OperationMode.IDLE;
                        try {
                            writeWire(INWIRE_COMMAND_ENDPOINT, COMMAND_IDLE);
                        } catch (HardwareInterfaceException ex) {
                            LOG.log(Level.WARNING, "Could not send IDLE after timeout", ex);
                        }
                    }
                    break;
                } else if (readBytes == 0) {
                    emptyReads++;
                } else {
                    if (running) {
                        LOG.log(Level.SEVERE, "USB read error: {0} ({1}). Unplug and plug the board power supply and USB cable if it persists.",
                                new Object[]{okCFrontPanel.GetErrorString(readBytes), readBytes});
                        eventAcquisitionEnabled = false;
                    }
                    break;
                }
                if (!reportedNoData && bytesReceived == 0 && System.nanoTime() - startNs >= 5_000_000_000L) {
                    LOG.log(Level.INFO, "OKAERTool monitor inputs {0}: no USB data after 5 seconds ({1} timeouts, {2} empty reads); selected inputs may be silent",
                            new Object[]{captureInputsMask, timeouts, emptyReads});
                    reportedNoData = true;
                }
            }
            LOG.log(Level.INFO, "OpalKellyFX3Monitor reader thread ending: inputs {0}, received {1} bytes, {2} timeouts, {3} empty reads",
                    new Object[]{captureInputsMask, bytesReceived, timeouts, emptyReads});
        }

        public void finish() {
            this.running = false;
        }

        protected void translateEvents(byte[] buff, int numBytes) {
            int numWords = (numBytes / SPIKE_SIZE_BYTES) * 2; // truncate any partial event
            IntBuffer words = ByteBuffer.wrap(buff, 0, numWords * 4).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
            final boolean multiPort = Integer.bitCount(inputsMask) > 1;

            synchronized (aePacketRawPool) {
                AEPacketRaw buffer = aePacketRawPool.writeBuffer();
                int n = buffer.getNumEvents();
                int[] addresses = buffer.getAddresses();
                int[] timestamps = buffer.getTimestamps();
                buffer.lastCaptureIndex = n;

                while (words.remaining() >= 2) {
                    int ts = words.get();
                    int addr = words.get();

                    // Overflow marker: both words are 0xFFFFFFFF and the address does not represent a real device address
                    if (ts == OVERFLOW_MARKER && addr == OVERFLOW_MARKER) {
                        globalTicks += TIMESTAMP_WRAP_VALUE;
                        continue;
                    }
                    if (n >= buffer.getCapacity()) {
                        overrunOccuredFlag = true;
                        buffer.overrunOccuredFlag = true;
                        continue;
                    }
                    long ticks = globalTicks + (ts & 0xFFFFFFFFL);
                    addresses[n] = multiPort ? addr : (addr & ADDRESS_MASK);
                    // Convert through long so the 32-bit microsecond timestamp wraps instead of saturating.
                    timestamps[n] = (int) (long) (ticks * TICK_US_CLK_FPGA);
                    n++;
                }
                buffer.setNumEvents(n);
                buffer.lastCaptureLength = n - buffer.lastCaptureIndex;
            }
        }
    }
}
