package nrv.chip;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.util.List;
import java.util.logging.Logger;
import java.util.prefs.InvalidPreferencesFormatException;
import java.util.prefs.Preferences;

import javax.swing.JPanel;

import net.sf.jaer.biasgen.Biasgen;
import net.sf.jaer.biasgen.BiasgenHardwareInterface;
import net.sf.jaer.biasgen.ChipControlPanel;
import net.sf.jaer.biasgen.PotArray;
import net.sf.jaer.chip.Chip;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;
import net.sf.jaer.util.VendorPrefsMigration;
import nrv.usb.NRVHardwareInterface;
import nrv.usb.NRVRegisterSetting;
import nrv.usb.NRVSettingsParser;
import nrv.usb.S5KRC1SParser;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.biasgen.PotTweakerUtilities;
import ch.unizh.ini.jaer.chip.retina.DVSTweaks;
import ch.unizh.ini.jaer.chip.retina.DvsDisplayConfigInterface;

/**
 * Bias/configuration control for NRV cameras using SDK text settings files.
 *
 * @see https://nrv.kr/
 */
public class NRVConfig extends Biasgen implements ChipControlPanel, DvsDisplayConfigInterface, DVSTweaks {

    private static final Logger log = Logger.getLogger(NRVConfig.class.getName());
    public static final String PREFS_LAST_SETTINGS_FILE = "NRVConfig.lastSettingsFile";
    /** CX3 ({@code 04b4:00f1}) and offline default. FX20 uses {@link #DEFAULT_SETTINGS_FILENAME_FX20}. */
    public static final String DEFAULT_SETTINGS_FILENAME = "S5KRC1S_300_CX3.txt";
    /**
     * FX20 ({@code 04b4:00f0}) first-open preset. NRV 2200 FPS script (Update 10.20)
     * with the sensor PLL divider block left commented. The CX3 PLL/DPHY block does
     * not stream on this bridge, and a later file load does not recover until replug.
     */
    public static final String DEFAULT_SETTINGS_FILENAME_FX20 = "Delta10.txt";

    public static final int I2C_SLAVE = 0x20;
    /** EVTH MSB range bits: REF[4], ON[3], OFF[2] (SDK: CRGS Setting). */
    public static final int REG_EVTH_MSB = 0x0157;
    /** EVTH_REF_LSB_r [5:0] — reference / brightness threshold (SDK: REG_DIV_BCM_BOT_UNIT_AMP). */
    public static final int REG_BRIGHTNESS_THRESHOLD = 0x0166;
    /** EVTH_ON_LSB_r [5:0] (SDK: REG_DIV_BCM_BOT_UNIT_ON). */
    public static final int REG_ON_UNIT = 0x0167;
    /** EVTH_OFF_LSB_r [5:0] (SDK: REG_DIV_BCM_BOT_UNIT_nOFF). */
    public static final int REG_OFF_UNIT = 0x0168;
    /** TSTAMP_SUB_UNIT_VAL_r MSB/LSB — interval between sub-timestamp USB packets. */
    public static final int REG_TSTAMP_SUB_UNIT_MSB = 0x32B1;
    public static final int REG_TSTAMP_SUB_UNIT_LSB = 0x32B2;
    /**
     * DTAG_FRM_MARGIN_r MSB/LSB ({@code 0x321D:321E}) — primary scan-rate / readout frame period.
     * SDK: {@code 1 LSB × 2^12 × event_clock_period}.
     */
    public static final int REG_DTAG_FRM_MARGIN_MSB = 0x321D;
    public static final int REG_DTAG_FRM_MARGIN_LSB = 0x321E;
    /** DTAG mode register; bit 1 enables global reset mode and bit 0 global hold mode. */
    public static final int REG_DTAG_MODE = 0x320C;
    public static final int DTAG_GLOBAL_RESET_MODE_ENABLE_MASK = 0x02;
    public static final int DTAG_GLOBAL_HOLD_MODE_ENABLE_MASK = 0x01;
    public static final int REG_DTAG_SELX = 0x3216;
    public static final int REG_DTAG_SENSE = 0x3217;
    public static final int REG_DTAG_AY = 0x3218;
    public static final int REG_DTAG_AY_RST_GAP = 0x3219;
    public static final int REG_DTAG_APS_RST = 0x321A;
    public static final int REG_DTAG_COL_MARGIN = 0x321C;
    /** OUTIF to_scnt0 — event-clock tick (factory presets: 0x7C → 1 µs). */
    public static final int REG_TO_SCNT0 = 0x3911;
    /** TSTAMP_REF_UNIT_VAL_r MSB/LSB — sub-µs field spans 0..ref within each ref ms. */
    public static final int REG_TSTAMP_REF_MSB = 0x32B3;
    public static final int REG_TSTAMP_REF_LSB = 0x32B4;
    /** External-trigger input enable, mode, and supporting control registers. */
    public static final int REG_EXTERNAL_TRIGGER_IN = 0x3A00;
    public static final int REG_EXTERNAL_TRIGGER_MODE = 0x3A02;
    public static final int REG_EXTERNAL_TRIGGER_GATE = 0x3283;
    public static final int REG_EXTERNAL_TRIGGER_CONTROL = 0x303B;
    public static final int EXTERNAL_TRIGGER_MODE_SINGLE = 0x00;
    public static final int EXTERNAL_TRIGGER_MODE_BURST = 0x01;
    public static final int EXTERNAL_TRIGGER_MODE_BURST_SINGLE = 0x11;

    /**
     * Gain on ln(K ratio) terms — analogous to DVS {@code κ_n C_2 / (κ_p² C_1)} (≈ 0.05–0.1),
     * not the literal “10” sometimes seen in NRV register numerators.
     */
    public static final float EVTH_THRESHOLD_GAIN = 0.07f;
    /** Initial offset for EVTH ln-threshold display. */
    public static final float EVTH_THRESHOLD_OFFSET = 0f;
    /** Factory presets use {@code 3911=0x7C} for a 1 µs event-clock period. */
    private static final float EVENT_CLOCK_PERIOD_US_AT_7C = 1f;
    private static final int TO_SCNT0_NOMINAL = 0x7C;

    public static final String PROPERTY_THRESHOLD = "nrvThreshold";
    public static final String PROPERTY_ON_OFF_BALANCE = "nrvOnOffBalance";
    public static final String PROPERTY_TIMESTAMP_SUB = "nrvTimestampSub";
    public static final String PROPERTY_FRAME_MARGIN = "nrvFrameMargin";
    public static final String PROPERTY_SCAN_RATE_HZ = "nrvScanRateHz";
    public static final String PROPERTY_REGISTER_UPDATED = "nrvRegisterUpdated";
    public static final String PROPERTY_PIXEL_BIAS = "nrvPixelBias";
    public static final String PROPERTY_HOST_TIME_STRETCH = "nrvHostTimeStretch";
    public static final String PREFS_HOST_TIME_STRETCH = "NRV.hostTimeStretch";

    private static final float TWEAK_MAX_RATIO = 8f;
    private static final int REG_VALUE_MIN = 1;
    private static final int REG_VALUE_MAX = 0x3F;

    /**
     * Contiguous pixel-bias / EVTH block {@code 0x0160}–{@code 0x016B} from NRV’s partial
     * register sheet ({@code NRV Pixel bias registers.xlsx}). Known EVTH LSBs are listed for
     * context; {@link #PIXEL_BIAS_EXPERIMENTAL} are the unlabeled ones exposed on the Pixel Biases tab.
     */
    public static final PixelBiasSpec[] PIXEL_BIAS_BLOCK = {
            new PixelBiasSpec(0x0160, 0x07, 0x00, 0x07, null, null),
            new PixelBiasSpec(0x0161, 0x1F, 0x00, 0x1F, null,
                    "sheet note: more OFF events at a low value. Not EVTH_OFF (0x0168)"),
            new PixelBiasSpec(0x0162, 0x0F, 0x00, 0x3F, null, null),
            new PixelBiasSpec(0x0163, 0x0F, 0x00, 0x3F, null, null),
            new PixelBiasSpec(0x0164, 0x07, 0x00, 0x3F, null, null),
            new PixelBiasSpec(0x0165, 0x03, 0x00, 0x07, null, null),
            new PixelBiasSpec(0x0166, 0x1F, 0x00, 0x3F, "EVTH_REF_LSB / REG_DIV_BCM_BOT_UNIT_AMP", null),
            new PixelBiasSpec(0x0167, 0x3F, 0x00, 0x3F, "EVTH_ON_LSB / REG_DIV_BCM_BOT_UNIT_ON", null),
            new PixelBiasSpec(0x0168, 0x0F, 0x00, 0x3F, "EVTH_OFF_LSB / REG_DIV_BCM_BOT_UNIT_OFF", null),
            new PixelBiasSpec(0x0169, 0x0F, 0x00, 0x3F, null, null),
            new PixelBiasSpec(0x016A, 0x1D, 0x00, 0x3F, null,
                    "sheet note: more ON events at a low value. Not EVTH_ON (0x0167)"),
            new PixelBiasSpec(0x016B, 0x03, 0x00, 0x07, null, null),
    };

    /** Unlabeled registers from the sheet — for experimental slider exploration. */
    public static final PixelBiasSpec[] PIXEL_BIAS_EXPERIMENTAL = {
            PIXEL_BIAS_BLOCK[0], PIXEL_BIAS_BLOCK[1], PIXEL_BIAS_BLOCK[2], PIXEL_BIAS_BLOCK[3],
            PIXEL_BIAS_BLOCK[4], PIXEL_BIAS_BLOCK[5], PIXEL_BIAS_BLOCK[9], PIXEL_BIAS_BLOCK[10],
            PIXEL_BIAS_BLOCK[11],
    };

    /** Scan-rate slider range (vendor presets claim ~100–2000 fps; NRV marketing cites up to 2 kHz). */
    public static final int SCAN_RATE_HZ_MIN = 100;
    public static final int SCAN_RATE_HZ_MAX = 2000;
    /**
     * Timestamp resolutions NRV qualifies. Each step is a factory {@code TSTAMP_SUB} (0x32B2).
     * 1000 and 2000 share {@code 0x7D}; 600 and other SUB values are not qualified.
     */
    public static final int[] QUALIFIED_TIMESTAMP_FPS = {100, 300, 1000, 2000};
    private static final int[] QUALIFIED_TIMESTAMP_SUB = {0x0B, 0x21, 0x7D, 0x7D};

    /**
     * Registers in the settings-file “Scan Rate Setting” block that dominate column/frame timing.
     * {@code DTAG_FRM_MARGIN} alone cannot reach 1–2 kHz under the ×2^12 padding formula.
     */
    private static final int[] SCAN_RATE_REGS = {
            0x3210, 0x3211, 0x3212, 0x3213, 0x3214, 0x3215,
            REG_DTAG_SELX, REG_DTAG_SENSE, REG_DTAG_AY, REG_DTAG_AY_RST_GAP, REG_DTAG_APS_RST,
            REG_DTAG_COL_MARGIN, REG_DTAG_FRM_MARGIN_MSB, REG_DTAG_FRM_MARGIN_LSB
    };

    /** True for scan-rate block and TSTAMP ref/sub registers that affect USB timestamp cadence. */
    public static boolean isTimingRegister(int regAddr) {
        if (regAddr == REG_TSTAMP_SUB_UNIT_MSB || regAddr == REG_TSTAMP_SUB_UNIT_LSB
                || regAddr == REG_TSTAMP_REF_MSB || regAddr == REG_TSTAMP_REF_LSB) {
            return true;
        }
        for (int scanReg : SCAN_RATE_REGS) {
            if (scanReg == regAddr) {
                return true;
            }
        }
        return false;
    }

    /**
     * Known Scan Rate Setting anchors from factory {@code S5KRC1S_*} files (nominal Hz → register bytes).
     * {@code -1} = not present in that preset (keep / take other endpoint when interpolating).
     * <p>
     * Note: CX3 100/300/600 share the same scan-rate registers (only {@code TSTAMP_SUB} differs);
     * 1000 and 2000 change the full DTAG timing block. The ×2^12 FRM_MARGIN note is padding only.
     */
    private static final int[] SCAN_ANCHOR_HZ = {100, 1000, 2000};
    private static final int[][] SCAN_ANCHOR_REGS = {
            // 100 (CX3 slow block; also used by 300/600 scan section)
            {0x1E, 0x00, 0x07, 0x1D, 0x00, 0x00, 0x04, 0x1C, 0x0C, 0x05, 0x07, 0x02, 0x00, 0x0F},
            // 1000 CX3
            {0x19, 0x00, 0x00, 0x04, 0x00, 0x00, 0x1A, 0x1B, 0x0C, 0x14, 0x1C, 0x02, 0x00, 0x02},
            // 2000 FX10
            {-1, -1, -1, -1, -1, -1, 0x04, 0x02, 0x0C, 0x05, 0x07, 0x04, 0x00, 0x01}
    };

    private NRVControlPanel controlPanel;
    private String settingsDescription = "";
    private List<NRVRegisterSetting> loadedSettings;
    private File loadedFile;
    private boolean displayEvents = true;
    private boolean displayFrames = false;
    private boolean useAutoContrast = false;
    private float contrast = 1.0f;
    private float brightness = 0.0f;
    private float gamma = 1.0f;
    private float thresholdTweak = 0f;
    private float onOffBalanceTweak = 0f;
    /** True while slider-driven ON/OFF writes are in flight (skip inverse slider sync). */
    private boolean applyingOnOffTweaks = false;
    private boolean applyingScanRateBatch = false;
    private int baselineThreshold = 0x0F;
    private int baselineOnUnit = 0x07;
    private int baselineOffUnit = 0x1F;
    private int baselineTimestampSub = 0x21;
    private int baselineFrameMargin = 0x02;
    /** Target sensor scan / frame-end rate from the user slider (nominal Hz). */
    private int scanRateHz = 300;
    /** Last qualified timestamp step chosen in the UI. 1000 and 2000 write the same 0x32B2. */
    private int timestampResolutionFps = 300;

    public NRVConfig(Chip chip) {
        super(chip);
        setName("NRVConfig");
        setPotArray(new PotArray(this));
        tryEnsureSettingsParsedFromPreferences();
    }

    /**
     * True when a register settings file has been loaded into memory (or already
     * applied to an NRV device). Used by the "uninitialized configuration" warning.
     * <p>
     * Do not require {@link NRVHardwareInterface#isSettingsApplied()}: that flag is
     * about I2C push to a live NRV camera. Returning false whenever the attached
     * interface is missing or is a different camera (e.g. Davis while NRV chip is
     * selected) caused a spurious warning even after a successful {@code .txt} load.
     */
    @Override
    public boolean isInitialized() {
        if (loadedSettings != null && !loadedSettings.isEmpty()) {
            return true;
        }
        if (getHardwareInterface() instanceof NRVHardwareInterface hw) {
            return hw.isSettingsApplied();
        }
        return false;
    }

    public void loadSettingsFile(File file) throws IOException, HardwareInterfaceException {
        parseSettingsFile(file);
        getChip().getPrefs().put(PREFS_LAST_SETTINGS_FILE, file.getAbsolutePath());
        final int registerCount = loadedSettings == null ? 0 : loadedSettings.size();
        final String description = settingsDescription == null || settingsDescription.isEmpty()
                ? ""
                : " (" + settingsDescription + ")";
        log.info(String.format(
                "Imported %d NRV registers from %s%s into the Biases window. "
                        + "Event threshold reference 0x0166=0x%02X, ON 0x0167=0x%02X, OFF 0x0168=0x%02X.",
                registerCount, file.getAbsolutePath(), description,
                getRegisterValue(REG_BRIGHTNESS_THRESHOLD),
                getRegisterValue(REG_ON_UNIT),
                getRegisterValue(REG_OFF_UNIT)));
        try {
            applyLoadedSettingsToHardware();
            if (!(getHardwareInterface() instanceof NRVHardwareInterface)) {
                log.info("No NRV camera is open, so " + file.getName()
                        + " was not written to a device. It will be written when the camera connects.");
            }
        } catch (HardwareInterfaceException | IllegalStateException e) {
            log.warning("Imported " + file.getName()
                    + " into the Biases window, but did not write it to the camera: "
                    + cameraWriteFailure(e));
        } finally {
            support.firePropertyChange(PROPERTY_CHANGE_PREFERENCES_LOADED, null, file);
            support.firePropertyChange(PROPERTY_THRESHOLD, null, thresholdTweak);
            support.firePropertyChange(DVSTweaks.THRESHOLD, null, thresholdTweak);
            support.firePropertyChange(PROPERTY_ON_OFF_BALANCE, null, onOffBalanceTweak);
            support.firePropertyChange(DVSTweaks.ON_OFF_BALANCE, null, onOffBalanceTweak);
            support.firePropertyChange(PROPERTY_SCAN_RATE_HZ, null, scanRateHz);
        }
    }

    /** Plain reason for a failed settings write. A closed libusb device throws IllegalStateException. */
    private static String cameraWriteFailure(Exception e) {
        final String msg = e.getMessage() == null ? e.toString() : e.getMessage();
        if (msg.contains("devicePointer") || msg.contains("NO_DEVICE") || msg.contains("not initialized")) {
            return "the camera is unplugged.";
        }
        return msg;
    }

    /**
     * Revert / “load preferences”: re-apply the last NRV settings {@code .txt} (and re-seed
     * experimental pixel-bias defaults). Used by the Biases frame Revert button.
     */
    @Override
    public void loadPreferences() {
        final File file = (loadedFile != null && loadedFile.isFile())
                ? loadedFile
                : resolveLastSettingsFile(null);
        if (file != null && file.isFile()) {
            try {
                loadSettingsFile(file);
                return;
            } catch (IOException | HardwareInterfaceException e) {
                log.warning("NRV revert/reload of " + file + " failed: " + e.getMessage());
            }
        }
        super.loadPreferences();
    }

    /**
     * Writes the current in-memory registers (including a raised event threshold) to an NRV
     * {@code .txt} script and remembers that file. Does not read the file back and does not
     * push registers to the camera — the device already has these values.
     */
    public void saveSettingsFile(File file) throws IOException {
        if (loadedSettings == null || loadedSettings.isEmpty()) {
            throw new IOException("No NRV register settings loaded to save");
        }
        NRVSettingsParser.writeFile(file, loadedSettings, settingsDescription);
        loadedFile = file;
        getChip().getPrefs().put(PREFS_LAST_SETTINGS_FILE, file.getAbsolutePath());
        adoptLiveRegistersAsBaseline();
        log.info(String.format("Saved %d NRV registers to %s (0x0166=%02X 0x0167=%02X 0x0168=%02X, camera unchanged)",
                loadedSettings.size(), file.getAbsolutePath(),
                getRegisterValue(REG_BRIGHTNESS_THRESHOLD),
                getRegisterValue(REG_ON_UNIT),
                getRegisterValue(REG_OFF_UNIT)));
    }

    private void parseSettingsFile(File file) throws IOException {
        final NRVSettingsParser.ParseResult result = NRVSettingsParser.parseFile(file);
        loadedSettings = result.getSettings();
        settingsDescription = result.getDescription();
        loadedFile = file;
        ensurePixelBiasRegistersInSettings();
        captureBaselinesFromSettings();
        thresholdTweak = 0f;
        onOffBalanceTweak = 0f;
        scanRateHz = estimateNominalScanRateHzFromFile();
        if (controlPanel != null) {
            controlPanel.updateSettings(loadedSettings, settingsDescription, loadedFile);
        }
    }

    /**
     * Factory {@code .txt} presets only program {@code 0x0166}–{@code 0x0168}. Seed the rest of the
     * {@code 0x0160}–{@code 0x016B} block from the NRV sheet defaults so sliders and the register
     * table can read/write them (applied on the next settings push).
     */
    private void ensurePixelBiasRegistersInSettings() {
        if (loadedSettings == null) {
            return;
        }
        for (PixelBiasSpec spec : PIXEL_BIAS_EXPERIMENTAL) {
            if (findRegisterSetting(spec.address) != null) {
                continue;
            }
            final String comment = spec.uiLabel();
            loadedSettings.add(new NRVRegisterSetting(I2C_SLAVE, spec.address, spec.defaultValue, comment));
        }
    }

    /** Sheet metadata for one register in {@code 0x0160}–{@code 0x016B}. */
    public static final class PixelBiasSpec {
        public final int address;
        public final int defaultValue;
        public final int min;
        public final int max;
        /** Known silicon / SDK name, or null if unlabeled. */
        public final String knownName;
        /** Qualitative note from the sheet’s Difference column. */
        public final String differenceNote;

        public PixelBiasSpec(int address, int defaultValue, int min, int max,
                String knownName, String differenceNote) {
            this.address = address;
            this.defaultValue = defaultValue;
            this.min = min;
            this.max = max;
            this.knownName = knownName;
            this.differenceNote = differenceNote;
        }

        public boolean isKnownEvth() {
            return address == REG_BRIGHTNESS_THRESHOLD || address == REG_ON_UNIT || address == REG_OFF_UNIT;
        }

        public String uiLabel() {
            final StringBuilder sb = new StringBuilder(String.format("0x%04X", address));
            if (knownName != null) {
                sb.append(" — ").append(knownName);
            } else {
                sb.append(" — unlabeled");
            }
            return sb.toString();
        }

        public int clamp(int value) {
            if (value < min) {
                return min;
            }
            if (value > max) {
                return max;
            }
            return value;
        }
    }

    /**
     * Silicon name for a register whose factory {@code .txt} comment uses the SDK label
     * ({@code CRGS Setting}, {@code REG_DIV_BCM_BOT_UNIT_*}). Null when this map has no name.
     */
    public static String knownRegisterComment(int regAddr) {
        if (regAddr == REG_EVTH_MSB) {
            return "EVTH_MSB REF[4] ON[3] OFF[2] / CRGS Setting";
        }
        final PixelBiasSpec spec = findPixelBiasSpec(regAddr);
        if (spec != null && spec.knownName != null) {
            return spec.knownName;
        }
        return null;
    }

    public static PixelBiasSpec findPixelBiasSpec(int regAddr) {
        for (PixelBiasSpec spec : PIXEL_BIAS_BLOCK) {
            if (spec.address == regAddr) {
                return spec;
            }
        }
        return null;
    }

    /**
     * Current value for a pixel-bias register, or the sheet default if not yet in loaded settings.
     */
    public int getPixelBiasValue(int regAddr) {
        final NRVRegisterSetting setting = findRegisterSetting(regAddr);
        if (setting != null) {
            return setting.getValue() & 0xff;
        }
        final PixelBiasSpec spec = findPixelBiasSpec(regAddr);
        return spec == null ? 0 : spec.defaultValue;
    }

    /**
     * Writes an experimental pixel-bias register (clamped to the sheet min/max). Creates a settings
     * entry if the factory file omitted it.
     */
    public void setPixelBiasValue(int regAddr, int value) {
        final PixelBiasSpec spec = findPixelBiasSpec(regAddr);
        if (spec == null) {
            log.warning("Not a known pixel-bias register: 0x" + Integer.toHexString(regAddr));
            return;
        }
        if (spec.isKnownEvth()) {
            log.warning("Use EVTH sliders / register table for 0x" + Integer.toHexString(regAddr));
            return;
        }
        value = spec.clamp(value);
        final int old = getPixelBiasValue(regAddr);
        if (old == value) {
            return;
        }
        try {
            writeOrCreateRegister(regAddr, value, spec.uiLabel());
        } catch (HardwareInterfaceException e) {
            log.warning("NRV pixel bias 0x" + Integer.toHexString(regAddr) + " write failed: " + e.getMessage());
            return;
        }
        support.firePropertyChange(PROPERTY_PIXEL_BIAS, Integer.valueOf(regAddr), Integer.valueOf(value));
    }

    private void applyLoadedSettingsToHardware() throws HardwareInterfaceException {
        if (loadedSettings == null) {
            return;
        }
        if (getHardwareInterface() instanceof NRVHardwareInterface hw) {
            if (!hw.isOpen()) {
                hw.open();
            }
            hw.applySettings(loadedSettings);
        }
    }

    /**
     * Ensures register settings are loaded and pushed over I2C before USB event capture.
     *
     * @return true when settings are applied to the connected device
     */
    public boolean ensureAppliedToHardware() throws HardwareInterfaceException {
        if (loadedSettings == null && !autoLoadSettingsIfNeeded()) {
            return false;
        }
        if (getHardwareInterface() instanceof NRVHardwareInterface hw) {
            if (!hw.isSettingsApplied()) {
                applyLoadedSettingsToHardware();
            }
            return hw.isSettingsApplied();
        }
        return loadedSettings != null;
    }

    /**
     * Parse settings from preferences / default folder if not already in memory.
     * Does not require hardware to be connected.
     */
    private void tryEnsureSettingsParsedFromPreferences() {
        if (loadedSettings != null) {
            return;
        }
        final File settingsFile = resolveLastSettingsFile(null);
        if (settingsFile == null) {
            return;
        }
        try {
            parseSettingsFile(settingsFile);
            log.info("Pre-loaded NRV settings from " + settingsFile);
        } catch (IOException e) {
            log.warning("Could not pre-load NRV settings from " + settingsFile + ": " + e.getMessage());
        }
    }

    /**
     * Load settings when hardware attaches and Biases frame was never opened.
     * Applies parsed settings to hardware when a device is already connected.
     */
    public boolean autoLoadSettingsIfNeeded() {
        if (loadedSettings != null) {
            try {
                if (getHardwareInterface() instanceof NRVHardwareInterface hw && !hw.isSettingsApplied()) {
                    applyLoadedSettingsToHardware();
                }
            } catch (HardwareInterfaceException e) {
                log.warning("Could not apply pre-loaded NRV settings to hardware: " + e.getMessage());
                return false;
            }
            return true;
        }
        final File settingsFile = resolveLastSettingsFile(getBiasgenFrameLastFile());
        if (settingsFile == null) {
            log.warning("NRV camera attached but no settings .txt found (check deviceSettings/NRV)");
            return false;
        }
        try {
            loadSettingsFile(settingsFile);
            return true;
        } catch (IOException | HardwareInterfaceException e) {
            log.warning("Could not auto-load NRV settings from " + settingsFile + ": " + e.getMessage());
            return false;
        }
    }

    private File getBiasgenFrameLastFile() {
        if (getChip() instanceof AEChip aeChip && aeChip.getAeViewer() != null
                && aeChip.getAeViewer().getBiasgenFrame() != null) {
            return aeChip.getAeViewer().getBiasgenFrame().getLastFile();
        }
        return null;
    }

    /**
     * After a save, the file values are the registers already on the camera. Center the
     * threshold sliders on those values without writing I2C again.
     */
    private void adoptLiveRegistersAsBaseline() {
        captureBaselinesFromSettings();
        final float oldThreshold = thresholdTweak;
        final float oldBalance = onOffBalanceTweak;
        thresholdTweak = 0f;
        onOffBalanceTweak = 0f;
        if (oldThreshold != 0f) {
            support.firePropertyChange(PROPERTY_THRESHOLD, oldThreshold, Float.valueOf(0f));
            support.firePropertyChange(DVSTweaks.THRESHOLD, oldThreshold, Float.valueOf(0f));
        }
        if (oldBalance != 0f) {
            support.firePropertyChange(PROPERTY_ON_OFF_BALANCE, oldBalance, Float.valueOf(0f));
            support.firePropertyChange(DVSTweaks.ON_OFF_BALANCE, oldBalance, Float.valueOf(0f));
        }
    }

    private void captureBaselinesFromSettings() {
        baselineThreshold = registerValueOrDefault(REG_BRIGHTNESS_THRESHOLD, 0x0F);
        baselineOnUnit = registerValueOrDefault(REG_ON_UNIT, 0x07);
        baselineOffUnit = registerValueOrDefault(REG_OFF_UNIT, 0x1F);
        baselineTimestampSub = registerValueOrDefault(REG_TSTAMP_SUB_UNIT_LSB, 0x21);
        baselineFrameMargin = ((registerValueOrDefault(REG_DTAG_FRM_MARGIN_MSB, 0) & 0xFF) << 8)
                | (registerValueOrDefault(REG_DTAG_FRM_MARGIN_LSB, 0x02) & 0xFF);
        if (baselineFrameMargin <= 0) {
            baselineFrameMargin = 0x02;
        }
    }

    private int registerValueOrDefault(int regAddr, int defaultValue) {
        final NRVRegisterSetting setting = findRegisterSetting(regAddr);
        return setting == null ? defaultValue : (setting.getValue() & 0xff);
    }

    public NRVRegisterSetting findRegisterSetting(int regAddr) {
        if (loadedSettings == null) {
            return null;
        }
        for (NRVRegisterSetting setting : loadedSettings) {
            if (!setting.isWait() && setting.getRegAddr() == regAddr) {
                return setting;
            }
        }
        return null;
    }

    public int getRegisterValue(int regAddr) {
        final NRVRegisterSetting setting = findRegisterSetting(regAddr);
        return setting == null ? 0 : (setting.getValue() & 0xff);
    }

    public int getBaselineThreshold() {
        return baselineThreshold;
    }

    public int getBaselineOnUnit() {
        return baselineOnUnit;
    }

    public int getBaselineOffUnit() {
        return baselineOffUnit;
    }

    public int getBaselineTimestampSub() {
        return baselineTimestampSub;
    }

    public int getBaselineFrameMargin() {
        return baselineFrameMargin;
    }

    public int getTimestampSubUnit() {
        return getRegisterValue(REG_TSTAMP_SUB_UNIT_LSB);
    }

    /** Combined TSTAMP_SUB_UNIT_VAL ({@code 0x32B1:32B2}). */
    public int getTimestampSubUnitCombined() {
        return (getRegisterValue(REG_TSTAMP_SUB_UNIT_MSB) << 8)
                | (getRegisterValue(REG_TSTAMP_SUB_UNIT_LSB) & 0xFF);
    }

    /**
     * Combined DTAG_FRM_MARGIN ({@code 0x321D:321E}). Prefer {@link #getFrameMarginCombined()}.
     */
    public int getFrameMargin() {
        return getFrameMarginCombined();
    }

    /** EVTH MSB bit from {@link #REG_EVTH_MSB}: 4=REF, 3=ON, 2=OFF. */
    private int evthMsb(int bitIndex) {
        return (getRegisterValue(REG_EVTH_MSB) >> bitIndex) & 1;
    }

    private static int evthLsb(int regValue) {
        return regValue & 0x3F;
    }

    /** Relative reference bias current K_REF (Id) from EVTH REF MSB/LSB. */
    private static double kRef(int refMsb, int refLsb) {
        final double numerator = refMsb * 10.0 + (1 - refMsb) * 2.5;
        return numerator / ((1 + refLsb) * 176.0);
    }

    /** Relative ON bias current K_ON (Ion) from EVTH ON MSB/LSB. */
    private static double kOn(int onMsb, int onLsb) {
        final double numerator = onMsb * 50.0 + (1 - onMsb) * 12.5;
        return numerator / ((1 + onLsb) * 88.0);
    }

    /** Relative OFF bias current K_OFF (Ioff) from EVTH OFF MSB/LSB. */
    private static double kOff(int offMsb, int offLsb) {
        final double numerator = offMsb * 5.0 + (1 - offMsb) * 1.25;
        return numerator / ((1 + offLsb) * 880.0);
    }

    private double currentKRef() {
        return kRef(evthMsb(4), evthLsb(getRegisterValue(REG_BRIGHTNESS_THRESHOLD)));
    }

    private double currentKOn() {
        return kOn(evthMsb(3), evthLsb(getRegisterValue(REG_ON_UNIT)));
    }

    private double currentKOff() {
        return kOff(evthMsb(2), evthLsb(getRegisterValue(REG_OFF_UNIT)));
    }

    /** Relative bias current K_REF (Id) from EVTH REF registers. */
    public double getKRef() {
        return currentKRef();
    }

    /** Relative bias current K_ON (Ion) from EVTH ON registers. */
    public double getKOn() {
        return currentKOn();
    }

    /** Relative bias current K_OFF (Ioff) from EVTH OFF registers. */
    public double getKOff() {
        return currentKOff();
    }

    /**
     * ON temporal-contrast threshold Θ_ON (Nozaki &amp; Delbruck, IEEE TED 2018):
     * {@code gain × ln(K_ON/K_REF)} with K ∝ bias current.
     *
     * @see <a href="https://ieeexplore.ieee.org/document/7962235">7962235</a>
     */
    public float getOnThresholdLogE() {
        final double kRef = currentKRef();
        final double kOn = currentKOn();
        if (kRef <= 0 || kOn <= 0) {
            return Float.NaN;
        }
        return (float) (EVTH_THRESHOLD_GAIN * Math.log(kOn / kRef) + EVTH_THRESHOLD_OFFSET);
    }

    /**
     * OFF temporal-contrast threshold Θ_OFF (signed, negative when K_OFF &lt; K_REF):
     * {@code gain × ln(K_OFF/K_REF)} — same form as DAVIS {@code ln(I_OFF/I_d)}.
     * <p>
     * NRV vendor docs often write {@code gain × ln(K_REF/K_OFF)} (= −Θ_OFF), i.e. magnitude only.
     */
    public float getOffThresholdLogE() {
        final double kRef = currentKRef();
        final double kOff = currentKOff();
        if (kRef <= 0 || kOff <= 0) {
            return Float.NaN;
        }
        return (float) (EVTH_THRESHOLD_GAIN * Math.log(kOff / kRef) + EVTH_THRESHOLD_OFFSET);
    }

    /** NRV vendor-documented OFF magnitude: {@code gain × ln(K_REF/K_OFF) = −Θ_OFF}. */
    public float getOffThresholdLogEVendorMagnitude() {
        final float off = getOffThresholdLogE();
        return Float.isNaN(off) ? Float.NaN : -off;
    }

    /** Percent intensity change from memorized log value: {@code 100 × (e^lnThr − 1)} (DAVIS convention). */
    public static float logThresholdToPercentChange(float logE) {
        if (Float.isNaN(logE)) {
            return Float.NaN;
        }
        return (float) (100.0 * (Math.exp(logE) - 1.0));
    }

    /** Event-clock period in µs from register 0x3911 (1 µs at factory 0x7C). */
    public float getEventClockPeriodUs() {
        final int toScnt0 = getRegisterValue(REG_TO_SCNT0);
        if (toScnt0 <= 0) {
            return EVENT_CLOCK_PERIOD_US_AT_7C;
        }
        return EVENT_CLOCK_PERIOD_US_AT_7C * toScnt0 / TO_SCNT0_NOMINAL;
    }

    /** Combined DTAG_FRM_MARGIN register (MSB:LSB). */
    public int getFrameMarginCombined() {
        return (getRegisterValue(REG_DTAG_FRM_MARGIN_MSB) << 8)
                | (getRegisterValue(REG_DTAG_FRM_MARGIN_LSB) & 0xFF);
    }

    /**
     * FRM_MARGIN padding duration in µs from the SDK note
     * {@code 1 LSB × 2^12 × event_clock}. This is <b>not</b> the full sensor frame period —
     * column scan timing ({@code 0x3216}–{@code 0x321C}, etc.) dominates at high rates.
     */
    public float getFrmMarginPaddingUs() {
        return getFrmMarginPaddingUsForMargin(getFrameMarginCombined());
    }

    public float getFrmMarginPaddingUsForMargin(int marginCombined) {
        if (marginCombined <= 0) {
            return Float.NaN;
        }
        return marginCombined * 4096f * getEventClockPeriodUs();
    }

    /**
     * @deprecated Misleading: only FRM_MARGIN padding under ×2^12, not true scan rate.
     * Use {@link #getScanRateHz()} / {@link #setScanRateHz(int)}.
     */
    @Deprecated
    public float getFramePeriodUs() {
        return getFrmMarginPaddingUs();
    }

    /** @deprecated Use {@link #getScanRateHz()}. */
    @Deprecated
    public float getReadoutFrameRateHz() {
        return scanRateHz;
    }

    /** @deprecated Use {@link #getScanRateHz()}. */
    @Deprecated
    public float getReadoutFrameRateHzForMargin(int marginCombined) {
        final float pad = getFrmMarginPaddingUsForMargin(marginCombined);
        if (Float.isNaN(pad) || pad <= 0) {
            return Float.NaN;
        }
        return 1_000_000f / pad;
    }

    /** @deprecated Use {@link #getFrmMarginPaddingUsForMargin(int)}. */
    @Deprecated
    public float getFramePeriodUsForMargin(int marginCombined) {
        return getFrmMarginPaddingUsForMargin(marginCombined);
    }

    /** Combined TSTAMP_REF_UNIT_VAL (0x32B3:32B4). */
    public int getTstampRefUnitVal() {
        return (getRegisterValue(REG_TSTAMP_REF_MSB) << 8)
                | (getRegisterValue(REG_TSTAMP_REF_LSB) & 0xFF);
    }

    /**
     * Sub-timestamp interval in µs within each reference millisecond:
     * {@code (TSTAMP_REF_UNIT + 1) / TSTAMP_SUB_UNIT}.
     */
    public float getSubTimestampIntervalUs() {
        return getSubTimestampIntervalUsForSubUnit(getTimestampSubUnit());
    }

    /** Sub-timestamp interval for a SUB register value (for slider preview). */
    public float getSubTimestampIntervalUsForSubUnit(int subUnit) {
        if (subUnit <= 0) {
            return Float.NaN;
        }
        return (getTstampRefUnitVal() + 1f) / subUnit;
    }

    public int getScanRateHz() {
        return scanRateHz;
    }

    /**
     * Applies one NRV-qualified readout preset: 100, 300, 1000, or 2000 FPS.
     * Other values snap to the nearest of those. 100 and 300 share the slow scan-rate
     * block and differ only in {@code 0x32B2}. 1000 and 2000 change the scan block and
     * share {@code 0x32B2=0x7D}.
     * <p>
     * True frame-end rate should be verified from USB {@code 0x0C} frame-end packets;
     * {@code DTAG_FRM_MARGIN × 2^12 × clk} alone cannot explain 1–2 kHz.
     */
    public void setScanRateHz(int hz) {
        hz = snapTimestampFps(hz);
        final int old = scanRateHz;
        if (old == hz) {
            return;
        }
        scanRateHz = hz;
        timestampResolutionFps = hz;
        try {
            applyingScanRateBatch = true;
            applyScanRateRegisters(hz);
            final int sub = timestampSubForFps(hz);
            if (getTimestampSubUnit() != sub) {
                applyTweakRegister(REG_TSTAMP_SUB_UNIT_LSB, sub);
            }
        } catch (HardwareInterfaceException e) {
            scanRateHz = old;
            timestampResolutionFps = snapTimestampFps(old);
            log.warning("NRV scan-rate apply failed: " + e.getMessage());
            return;
        } finally {
            applyingScanRateBatch = false;
        }
        notifyTimingRegisterChange(-1, "scanRateHz=" + hz);
        support.firePropertyChange(PROPERTY_SCAN_RATE_HZ, old, hz);
        support.firePropertyChange(PROPERTY_FRAME_MARGIN, null, getFrameMarginCombined());
        support.firePropertyChange(PROPERTY_TIMESTAMP_SUB, null, getTimestampSubUnit());
    }

    private void applyScanRateRegisters(int hz) throws HardwareInterfaceException {
        final int[] values = scanRegsForQualifiedFps(hz);
        for (int i = 0; i < SCAN_RATE_REGS.length; i++) {
            if (values[i] < 0) {
                continue;
            }
            writeOrCreateRegister(SCAN_RATE_REGS[i], values[i] & 0xFF);
        }
    }

    /**
     * Factory scan block for a qualified readout. 100 and 300 FPS are the slow block
     * (CX3 files differ only in {@code TSTAMP_SUB}). 2000 fills registers the FX10 file omits
     * from the 1000 block.
     */
    private static int[] scanRegsForQualifiedFps(int fps) {
        fps = snapTimestampFps(fps);
        if (fps <= 300) {
            return SCAN_ANCHOR_REGS[0].clone();
        }
        if (fps >= 2000) {
            return fillMissingFromLower(SCAN_ANCHOR_REGS[2], SCAN_ANCHOR_REGS[1]);
        }
        return SCAN_ANCHOR_REGS[1].clone();
    }

    private static int[] fillMissingFromLower(int[] upper, int[] lower) {
        final int[] out = upper.clone();
        for (int i = 0; i < out.length; i++) {
            if (out[i] < 0 && lower[i] >= 0) {
                out[i] = lower[i];
            }
        }
        return out;
    }

    /** Nearest NRV-qualified timestamp step (100, 300, 1000, 2000). Ties keep the lower step. */
    public static int snapTimestampFps(int hz) {
        int best = QUALIFIED_TIMESTAMP_FPS[0];
        int bestDist = Integer.MAX_VALUE;
        for (int fps : QUALIFIED_TIMESTAMP_FPS) {
            final int dist = Math.abs(fps - hz);
            if (dist < bestDist) {
                bestDist = dist;
                best = fps;
            }
        }
        return best;
    }

    /** Factory {@code 0x32B2} for a qualified FPS step. Other rates snap first. */
    public static int timestampSubForFps(int fps) {
        final int snapped = snapTimestampFps(fps);
        for (int i = 0; i < QUALIFIED_TIMESTAMP_FPS.length; i++) {
            if (QUALIFIED_TIMESTAMP_FPS[i] == snapped) {
                return QUALIFIED_TIMESTAMP_SUB[i];
            }
        }
        return QUALIFIED_TIMESTAMP_SUB[0];
    }

    /** Nearest qualified {@code 0x32B2}. 600's {@code 0x42} snaps to 300 FPS ({@code 0x21}). */
    public static int nearestQualifiedTimestampSub(int subUnit) {
        int best = QUALIFIED_TIMESTAMP_SUB[0];
        int bestDist = Integer.MAX_VALUE;
        for (int sub : QUALIFIED_TIMESTAMP_SUB) {
            final int dist = Math.abs(sub - (subUnit & 0xff));
            if (dist < bestDist) {
                bestDist = dist;
                best = sub;
            }
        }
        return best;
    }

    /** Qualified {@code 0x32B2} for a scan rate. Intermediate Hz snap; they are not written. */
    public static int timestampSubForScanRateHz(int hz) {
        return timestampSubForFps(hz);
    }

    /**
     * FPS shown for the current {@code 0x32B2}. 1000 and 2000 share {@code 0x7D};
     * {@code preferFps} picks which label to keep when the register cannot tell them apart.
     */
    public static int fpsForTimestampSub(int subUnit, int preferFps) {
        final int sub = nearestQualifiedTimestampSub(subUnit);
        if (sub == 0x7D) {
            final int prefer = snapTimestampFps(preferFps);
            if (prefer == 1000 || prefer == 2000) {
                return prefer;
            }
            return 1000;
        }
        for (int i = 0; i < QUALIFIED_TIMESTAMP_SUB.length; i++) {
            if (QUALIFIED_TIMESTAMP_SUB[i] == sub) {
                return QUALIFIED_TIMESTAMP_FPS[i];
            }
        }
        return QUALIFIED_TIMESTAMP_FPS[0];
    }

    private int estimateNominalScanRateHzFromFile() {
        final String name = loadedFile != null ? loadedFile.getName().toLowerCase() : "";
        final String desc = settingsDescription != null ? settingsDescription.toLowerCase() : "";
        if (name.contains("2000") || desc.contains("2000")) {
            return 2000;
        }
        if (name.contains("1000") || desc.contains("1000")) {
            return 1000;
        }
        if (name.contains("600") || desc.contains("600")) {
            return 600;
        }
        if (name.contains("300") || desc.contains("300")) {
            return 300;
        }
        if (name.contains("100") || desc.contains("100")) {
            return 100;
        }
        return nearestAnchorHzFromCurrentRegs();
    }

    private int nearestAnchorHzFromCurrentRegs() {
        int bestHz = 300;
        long bestDist = Long.MAX_VALUE;
        for (int a = 0; a < SCAN_ANCHOR_HZ.length; a++) {
            long dist = 0;
            int compared = 0;
            for (int i = 0; i < SCAN_RATE_REGS.length; i++) {
                final int anchorVal = SCAN_ANCHOR_REGS[a][i];
                if (anchorVal < 0) {
                    continue;
                }
                dist += Math.abs(getRegisterValue(SCAN_RATE_REGS[i]) - anchorVal);
                compared++;
            }
            if (compared > 0 && dist < bestDist) {
                bestDist = dist;
                bestHz = SCAN_ANCHOR_HZ[a];
            }
        }
        return bestHz;
    }

    private void writeOrCreateRegister(int regAddr, int value) throws HardwareInterfaceException {
        writeOrCreateRegister(regAddr, value, "scan-rate");
    }

    private void writeOrCreateRegister(int regAddr, int value, String comment) throws HardwareInterfaceException {
        NRVRegisterSetting setting = findRegisterSetting(regAddr);
        if (setting == null) {
            if (loadedSettings == null) {
                throw new HardwareInterfaceException("No settings loaded; cannot write 0x"
                        + Integer.toHexString(regAddr));
            }
            setting = new NRVRegisterSetting(I2C_SLAVE, regAddr, value, comment == null ? "" : comment);
            loadedSettings.add(setting);
        }
        writeRegisterValue(setting, value);
    }

    /**
     * Same as {@link #setScanRateHz(int)}: one qualified readout preset sets the scan block
     * and the paired sub-timestamp.
     */
    public void setTimestampResolutionFps(int fps) {
        setScanRateHz(fps);
    }

    /** Qualified step last chosen, or the step implied by {@code 0x32B2} if the UI has not set one. */
    public int getTimestampResolutionFps() {
        final int sub = getTimestampSubUnit();
        if (nearestQualifiedTimestampSub(sub) == 0x7D
                && (timestampResolutionFps == 1000 || timestampResolutionFps == 2000)) {
            return timestampResolutionFps;
        }
        final int prefer = nearestQualifiedTimestampSub(sub) == 0x7D ? scanRateHz : timestampResolutionFps;
        return fpsForTimestampSub(sub, prefer);
    }

    /** True when {@code 0x32B2} is exactly a qualified step (100, 300, or 1000/2000). */
    public boolean isTimestampSubQualified() {
        final int sub = getTimestampSubUnit() & 0xff;
        for (int qualified : QUALIFIED_TIMESTAMP_SUB) {
            if (sub == qualified) {
                return true;
            }
        }
        return false;
    }

    /**
     * Sets TSTAMP_SUB_UNIT LSB ({@code 0x32B2}) to the nearest qualified step.
     * MSB {@code 0x32B1} is left as loaded (usually 0). Unqualified values such as
     * 600 FPS {@code 0x42} are not written.
     */
    public void setTimestampSubUnit(int value) {
        final int snapped = nearestQualifiedTimestampSub(value);
        if (snapped != 0x7D) {
            timestampResolutionFps = fpsForTimestampSub(snapped, 0);
        } else if (timestampResolutionFps != 1000 && timestampResolutionFps != 2000) {
            timestampResolutionFps = scanRateHz >= 1500 ? 2000 : 1000;
        }
        applyDirectRegisterValue(REG_TSTAMP_SUB_UNIT_LSB, snapped, PROPERTY_TIMESTAMP_SUB);
    }

    /** Returns whether external trigger input is enabled through {@code 0x3A00}. */
    public boolean isExternalTriggerInEnabled() {
        return getRegisterValue(REG_EXTERNAL_TRIGGER_IN) == 0x01;
    }

    /**
     * Enables or disables external trigger input, updating all required trigger-control registers.
     */
    public void setExternalTriggerInEnabled(boolean enabled) {
        try {
            writeOrCreateRegister(REG_EXTERNAL_TRIGGER_IN, enabled ? 0x01 : 0x00, "external trigger in");
            writeOrCreateRegister(REG_EXTERNAL_TRIGGER_GATE, enabled ? 0x01 : 0x00, "external trigger in");
            writeOrCreateRegister(REG_EXTERNAL_TRIGGER_CONTROL, enabled ? 0x42 : 0x40, "external trigger in");
        } catch (HardwareInterfaceException e) {
            log.warning("NRV external trigger input write failed: " + e.getMessage());
        }
    }

    /** Returns the current value of external trigger mode register {@code 0x3A02}. */
    public int getExternalTriggerMode() {
        return getRegisterValue(REG_EXTERNAL_TRIGGER_MODE);
    }

    /** Sets external trigger mode register {@code 0x3A02}. */
    public void setExternalTriggerMode(int mode) {
        if (mode != EXTERNAL_TRIGGER_MODE_SINGLE && mode != EXTERNAL_TRIGGER_MODE_BURST
                && mode != EXTERNAL_TRIGGER_MODE_BURST_SINGLE) {
            throw new IllegalArgumentException("Unsupported external trigger mode: 0x" + Integer.toHexString(mode));
        }
        try {
            writeOrCreateRegister(REG_EXTERNAL_TRIGGER_MODE, mode, "external trigger mode");
        } catch (HardwareInterfaceException e) {
            log.warning("NRV external trigger mode write failed: " + e.getMessage());
        }
    }

    /** Returns whether global reset mode is enabled by {@code 0x320C[1]}. */
    public boolean isGlobalResetModeEnabled() {
        return (getRegisterValue(REG_DTAG_MODE) & DTAG_GLOBAL_RESET_MODE_ENABLE_MASK) != 0;
    }

    /** Enables or disables global reset mode through {@code 0x320C[1]}. */
    public void setGlobalResetModeEnabled(boolean enabled) {
        setDtagModeBit(DTAG_GLOBAL_RESET_MODE_ENABLE_MASK, enabled, "global reset mode");
    }

    /** Returns whether global hold mode is enabled by {@code 0x320C[0]}. */
    public boolean isGlobalHoldModeEnabled() {
        return (getRegisterValue(REG_DTAG_MODE) & DTAG_GLOBAL_HOLD_MODE_ENABLE_MASK) != 0;
    }

    /** Enables or disables global hold mode through {@code 0x320C[0]}. */
    public void setGlobalHoldModeEnabled(boolean enabled) {
        setDtagModeBit(DTAG_GLOBAL_HOLD_MODE_ENABLE_MASK, enabled, "global hold mode");
    }

    /**
     * Stretch USB-decoded event timestamps onto {@link System#nanoTime()} so muxed
     * OpenCV frames share host time. Default on for CX3 prototypes; prefs sticky.
     * {@code -Djaer.nrv.hostTimeStretch=false} is the default only until prefs exist.
     */
    public boolean isHostTimeStretchEnabled() {
        return getChip().getPrefs().getBoolean(PREFS_HOST_TIME_STRETCH,
                S5KRC1SParser.defaultHostTimeStretchEnabled());
    }

    public void setHostTimeStretchEnabled(boolean enabled) {
        boolean old = isHostTimeStretchEnabled();
        getChip().getPrefs().putBoolean(PREFS_HOST_TIME_STRETCH, enabled);
        if (getHardwareInterface() instanceof NRVHardwareInterface hw) {
            hw.setHostTimeStretchEnabled(enabled);
        }
        support.firePropertyChange(PROPERTY_HOST_TIME_STRETCH, old, enabled);
    }

    private void setDtagModeBit(int mask, boolean enabled, String comment) {
        final int current = getRegisterValue(REG_DTAG_MODE);
        final int updated = enabled ? current | mask : current & ~mask;
        if (current == updated) {
            return;
        }
        try {
            writeOrCreateRegister(REG_DTAG_MODE, updated, comment);
        } catch (HardwareInterfaceException e) {
            log.warning("NRV " + comment + " write failed: " + e.getMessage());
        }
    }

    /**
     * Sets combined DTAG_FRM_MARGIN ({@code 0x321D:321E}), writing both MSB and LSB.
     * Prefer {@link #setScanRateHz(int)} to change the full scan-rate block.
     */
    public void setFrameMargin(int combined) {
        combined = clampFrameMarginCombined(combined);
        final int old = getFrameMarginCombined();
        if (old == combined) {
            return;
        }
        final int msb = (combined >> 8) & 0xFF;
        final int lsb = combined & 0xFF;
        try {
            writeOrCreateRegister(REG_DTAG_FRM_MARGIN_MSB, msb);
            writeOrCreateRegister(REG_DTAG_FRM_MARGIN_LSB, lsb);
        } catch (HardwareInterfaceException e) {
            log.warning("NRV DTAG_FRM_MARGIN write failed: " + e.getMessage());
            return;
        }
        support.firePropertyChange(PROPERTY_FRAME_MARGIN, old, combined);
    }

    private static int clampFrameMarginCombined(int value) {
        if (value < 1) {
            return 1;
        }
        if (value > 0xFFFF) {
            return 0xFFFF;
        }
        return value;
    }

    private void applyDirectRegisterValue(int regAddr, int newValue, String propertyName) {
        final int current = getRegisterValue(regAddr);
        if (current == newValue) {
            return;
        }
        try {
            applyTweakRegister(regAddr, newValue);
        } catch (HardwareInterfaceException e) {
            log.warning("NRV register 0x" + Integer.toHexString(regAddr) + " write failed: " + e.getMessage());
            return;
        }
        support.firePropertyChange(propertyName, current, newValue);
    }

    public float getThresholdTweak() {
        return thresholdTweak;
    }

    public float getOnOffBalanceTweak() {
        return onOffBalanceTweak;
    }

    /**
     * Tweaks ON and OFF thresholds together from file baselines (like DVS {@code diffOn}/{@code diffOff}).
     * Does not modify {@code K_REF} ({@code 0x0166}) or the ON/OFF balance slider value.
     *
     * @param val slider value in -1..1 (higher → fewer events)
     */
    public void setThresholdTweak(float val) {
        val = clampTweak(val);
        if (thresholdTweak == val) {
            return;
        }
        final float old = thresholdTweak;
        thresholdTweak = val;
        try {
            applyOnOffFromTweaks();
        } catch (HardwareInterfaceException e) {
            thresholdTweak = old;
            log.warning("NRV threshold tweak failed: " + e.getMessage());
            return;
        }
        support.firePropertyChange(PROPERTY_THRESHOLD, old, val);
        support.firePropertyChange(DVSTweaks.THRESHOLD, old, val);
    }

    /**
     * Tweaks ON/OFF event balance from file baselines (like DVS {@code diff} pot).
     * Does not modify {@code K_REF} ({@code 0x0166}) or the event-threshold slider value.
     *
     * @param val slider value in -1..1 (higher → more ON events)
     */
    public void setOnOffBalanceTweak(float val) {
        val = clampTweak(val);
        if (onOffBalanceTweak == val) {
            return;
        }
        final float old = onOffBalanceTweak;
        onOffBalanceTweak = val;
        try {
            applyOnOffFromTweaks();
        } catch (HardwareInterfaceException e) {
            onOffBalanceTweak = old;
            log.warning("NRV ON/OFF balance tweak failed: " + e.getMessage());
            return;
        }
        support.firePropertyChange(PROPERTY_ON_OFF_BALANCE, old, val);
        support.firePropertyChange(DVSTweaks.ON_OFF_BALANCE, old, val);
    }

    /**
     * Applies both sliders to ON/OFF LSB registers from file baselines (DVS-style preferred ratios).
     * Higher LSB → lower K → lower |threshold| for that polarity.
     * <ul>
     * <li>Threshold right: lower ON LSB, higher OFF LSB → both |Θ| up (like DVS {@code diffOn↑}/{@code diffOff↓})</li>
     * <li>Balance right: higher ON and OFF LSB → Θ_ON down, |Θ_OFF| up (more ON / fewer OFF; like raising DVS {@code diff}/Id)</li>
     * </ul>
     */
    private void applyOnOffFromTweaks() throws HardwareInterfaceException {
        applyingOnOffTweaks = true;
        try {
            applyTweakRegister(REG_ON_UNIT, onRegisterFromTweaks());
            applyTweakRegister(REG_OFF_UNIT, offRegisterFromTweaks());
        } finally {
            applyingOnOffTweaks = false;
        }
    }

    /** {@code 0x0167}: baseline × balance / threshold. */
    private int onRegisterFromTweaks() {
        final float thrRatio = PotTweakerUtilities.getRatioTweak(thresholdTweak, TWEAK_MAX_RATIO);
        final float balRatio = PotTweakerUtilities.getRatioTweak(onOffBalanceTweak, TWEAK_MAX_RATIO);
        return clampRegister(Math.round(baselineOnUnit * balRatio / thrRatio));
    }

    /** {@code 0x0168}: baseline × balance × threshold (OFF LSB polarity opposite ON for threshold). */
    private int offRegisterFromTweaks() {
        final float thrRatio = PotTweakerUtilities.getRatioTweak(thresholdTweak, TWEAK_MAX_RATIO);
        final float balRatio = PotTweakerUtilities.getRatioTweak(onOffBalanceTweak, TWEAK_MAX_RATIO);
        return clampRegister(Math.round(baselineOffUnit * balRatio * thrRatio));
    }

    private static float clampTweak(float val) {
        if (val > 1f) {
            return 1f;
        }
        if (val < -1f) {
            return -1f;
        }
        return val;
    }

    private static int clampRegister(int value) {
        if (value < REG_VALUE_MIN) {
            return REG_VALUE_MIN;
        }
        if (value > REG_VALUE_MAX) {
            return REG_VALUE_MAX;
        }
        return value;
    }

    private void applyTweakRegister(int regAddr, int newValue) throws HardwareInterfaceException {
        final NRVRegisterSetting setting = findRegisterSetting(regAddr);
        if (setting == null) {
            throw new HardwareInterfaceException("Register not in loaded settings: 0x" + Integer.toHexString(regAddr));
        }
        writeRegisterValue(setting, newValue);
    }

    /**
     * Settings filename for a bridge. Unknown PID keeps the CX3 preset so offline
     * chip construction still has a file; {@link #setHardwareInterface} re-resolves
     * once the FX20 or CX3 PID is known, before {@code sendConfiguration} writes I2C.
     */
    public static String defaultSettingsFilename(short pid) {
        if (pid == NRVHardwareInterface.PID_FX20) {
            return DEFAULT_SETTINGS_FILENAME_FX20;
        }
        return DEFAULT_SETTINGS_FILENAME;
    }

    /**
     * True when {@code file} may be auto-loaded for {@code pid}. A {@code *_CX3.txt}
     * preset is not applied to an FX20, and a Delta10/FX10/FX20 file is not applied
     * to a CX3. Custom names with neither token are kept. PID 0 accepts any file.
     */
    public static boolean settingsFileMatchesProduct(File file, short pid) {
        if (file == null || pid == 0) {
            return true;
        }
        final String name = file.getName().toLowerCase();
        if (pid == NRVHardwareInterface.PID_FX20) {
            return !name.contains("cx3");
        }
        if (pid == NRVHardwareInterface.PID_CX3) {
            return !(name.contains("fx20") || name.contains("fx10")
                    || name.contains("delta_10") || name.contains("delta10"));
        }
        return true;
    }

    /**
     * Resolves the settings file to auto-load: saved preference, then BiasgenFrame
     * last file if it is an NRV {@code .txt}, then the bridge default in deviceSettings/NRV.
     */
    public File resolveLastSettingsFile(File biasgenFrameLastFile) {
        final short pid = attachedProductId();
        final String savedPath = getChip().getPrefs().get(PREFS_LAST_SETTINGS_FILE, "");
        if (!savedPath.isEmpty()) {
            final File saved = new File(savedPath);
            if (saved.isFile() && settingsFileMatchesProduct(saved, pid)) {
                return saved;
            }
            if (saved.isFile()) {
                log.info("Saved NRV settings " + saved.getName() + " does not match "
                        + bridgeLabel(pid) + "; using " + defaultSettingsFilename(pid));
            } else {
                log.info("Saved NRV settings file no longer exists: " + savedPath);
            }
        }
        if (biasgenFrameLastFile != null && biasgenFrameLastFile.isFile()
                && biasgenFrameLastFile.getName().toLowerCase().endsWith(".txt")
                && settingsFileMatchesProduct(biasgenFrameLastFile, pid)) {
            return biasgenFrameLastFile;
        }
        final File defaultFile = new File(getDefaultSettingsFolder(), defaultSettingsFilename(pid));
        if (defaultFile.isFile()) {
            return defaultFile;
        }
        return null;
    }

    private short attachedProductId() {
        if (getHardwareInterface() instanceof NRVHardwareInterface hw) {
            return productIdOrZero(hw);
        }
        return 0;
    }

    private static short productIdOrZero(NRVHardwareInterface hw) {
        try {
            return hw.getPID();
        } catch (RuntimeException e) {
            log.fine("NRV product id unavailable: " + e.getMessage());
            return 0;
        }
    }

    private static String bridgeLabel(short pid) {
        if (pid == NRVHardwareInterface.PID_FX20) {
            return "FX20";
        }
        if (pid == NRVHardwareInterface.PID_CX3) {
            return "CX3";
        }
        return "USB";
    }

    public static File getDefaultSettingsFolder() {
        final String rel = "deviceSettings" + File.separator + "NRV";
        final File fromUserDir = new File(System.getProperty("user.dir"), rel);
        if (fromUserDir.isDirectory()) {
            return fromUserDir;
        }
        final File relative = new File(rel);
        if (relative.isDirectory()) {
            return relative;
        }
        try {
            final URL codeLocation = NRVConfig.class.getProtectionDomain().getCodeSource().getLocation();
            File base = new File(codeLocation.toURI());
            if (base.isFile()) {
                base = base.getParentFile();
            }
            for (int depth = 0; depth < 5 && base != null; depth++) {
                final File candidate = new File(base, rel);
                if (candidate.isDirectory()) {
                    return candidate;
                }
                base = base.getParentFile();
            }
        } catch (Exception e) {
            log.fine("Could not resolve NRV settings folder from code location: " + e.getMessage());
        }
        return fromUserDir;
    }

    public boolean loadLastSettingsFromPreferences(File biasgenFrameLastFile) {
        final File settingsFile = resolveLastSettingsFile(biasgenFrameLastFile);
        if (settingsFile == null) {
            return false;
        }
        try {
            loadSettingsFile(settingsFile);
            return true;
        } catch (IOException | HardwareInterfaceException e) {
            log.warning("Could not auto-load NRV settings from " + settingsFile + ": " + e.getMessage());
            return false;
        }
    }

    @Override
    public JPanel buildControlPanel() {
        return getControlPanel();
    }

    @Override
    public void setHardwareInterface(final BiasgenHardwareInterface hardwareInterface) {
        super.setHardwareInterface(hardwareInterface);
        if (!(hardwareInterface instanceof NRVHardwareInterface hw)) {
            return;
        }
        // Do not hw.open() here. Bind runs on the EDT while the previous camera
        // may still be closing; a failed claim leaked the libusb handle so
        // ViewLoop's later openAEMonitor got NOT_FOUND (jAER-0.log 4:36:13).
        // I2C apply is sendConfiguration on jaer-aemon-open after open().
        // Drop a preset parsed before the PID was known. The first I2C write is
        // the one that sticks across USB reset; a CX3 file on FX20 needs replug.
        final short pid = productIdOrZero(hw);
        if (loadedFile != null && !settingsFileMatchesProduct(loadedFile, pid)) {
            loadedSettings = null;
            loadedFile = null;
            settingsDescription = "";
        }
        tryEnsureSettingsParsedFromPreferences();
    }

    public List<NRVRegisterSetting> getLoadedSettings() {
        return loadedSettings;
    }

    public String getSettingsDescription() {
        return settingsDescription;
    }

    public File getLoadedFile() {
        return loadedFile;
    }

    /**
     * Updates a register in the loaded settings list and writes it to hardware when connected.
     * Offline edits are kept in memory ({@code applied=false}) and pushed on the next connect/apply.
     */
    public void writeRegisterValue(NRVRegisterSetting setting, int newValue) throws HardwareInterfaceException {
        if (setting == null || setting.isWait()) {
            throw new HardwareInterfaceException("Cannot write wait entry");
        }
        if (newValue < 0 || newValue > 0xFF) {
            throw new HardwareInterfaceException("Register value out of range: " + newValue);
        }
        final int oldValue = setting.getValue() & 0xff;
        if (oldValue == (newValue & 0xff)) {
            return;
        }

        setting.setValue(newValue);

        if (getHardwareInterface() instanceof NRVHardwareInterface hw) {
            hw.writeRegister(setting.getSlaveAddr(), setting.getRegAddr(), newValue);
            setting.setApplied(true);
            log.fine(String.format("Wrote NRV register %02x:%04x=%02x", setting.getSlaveAddr(),
                    setting.getRegAddr(), newValue & 0xff));
        } else {
            setting.setApplied(false);
            log.fine(String.format("Stored NRV register %02x:%04x=%02x (hardware not connected)",
                    setting.getSlaveAddr(), setting.getRegAddr(), newValue & 0xff));
        }

        syncTweaksFromRegisterWrite(setting.getRegAddr(), newValue & 0xff);
        if (controlPanel != null) {
            controlPanel.updateRegisterRow(setting);
        }
        support.firePropertyChange(PROPERTY_REGISTER_UPDATED, null, setting);
        if (!applyingScanRateBatch && isTimingRegister(setting.getRegAddr())) {
            notifyTimingRegisterChange(setting.getRegAddr(), "registerWrite");
        }
    }

    private void notifyTimingRegisterChange(int regAddr, String reason) {
        if (getHardwareInterface() instanceof NRVHardwareInterface hw) {
            hw.notifyTimingRegisterChanged(regAddr, reason);
        }
    }

    NRVControlPanel getNrvControlPanel() {
        if (controlPanel == null) {
            getControlPanel();
        }
        return controlPanel;
    }

    private void syncTweaksFromRegisterWrite(int regAddr, int newValue) {
        if (applyingOnOffTweaks) {
            return;
        }
        if (regAddr != REG_ON_UNIT && regAddr != REG_OFF_UNIT) {
            return;
        }
        final int on = Math.max(1, getRegisterValue(REG_ON_UNIT));
        final int off = Math.max(1, getRegisterValue(REG_OFF_UNIT));
        if (baselineOnUnit <= 0 || baselineOffUnit <= 0) {
            return;
        }
        // on/baselineOn = bal/thr , off/baselineOff = bal*thr
        final float onRatio = (float) on / baselineOnUnit;
        final float offRatio = (float) off / baselineOffUnit;
        final float balRatio = (float) Math.sqrt(onRatio * offRatio);
        final float thrRatio = (float) Math.sqrt(offRatio / onRatio);

        final float oldBalance = onOffBalanceTweak;
        onOffBalanceTweak = tweakFromRatio(balRatio);
        if (oldBalance != onOffBalanceTweak) {
            support.firePropertyChange(PROPERTY_ON_OFF_BALANCE, oldBalance, onOffBalanceTweak);
            support.firePropertyChange(DVSTweaks.ON_OFF_BALANCE, oldBalance, onOffBalanceTweak);
        }

        final float oldThreshold = thresholdTweak;
        thresholdTweak = tweakFromRatio(thrRatio);
        if (oldThreshold != thresholdTweak) {
            support.firePropertyChange(PROPERTY_THRESHOLD, oldThreshold, thresholdTweak);
            support.firePropertyChange(DVSTweaks.THRESHOLD, oldThreshold, thresholdTweak);
        }
    }

    private static float tweakFromRatio(float ratio) {
        if (ratio <= 0f) {
            return 0f;
        }
        final float logRatio = (float) (Math.log(ratio) / Math.log(TWEAK_MAX_RATIO));
        return clampTweak(logRatio);
    }

    @Override
    public JPanel getControlPanel() {
        if (controlPanel == null) {
            controlPanel = new NRVControlPanel(this);
        }
        return controlPanel;
    }

    @Override
    public boolean isDisplayFrames() {
        return displayFrames;
    }

    @Override
    public void setDisplayFrames(boolean displayFrames) {
        this.displayFrames = displayFrames;
    }

    @Override
    public boolean isDisplayEvents() {
        return displayEvents;
    }

    @Override
    public void setDisplayEvents(boolean displayEvents) {
        this.displayEvents = displayEvents;
    }

    @Override
    public boolean isUseAutoContrast() {
        return useAutoContrast;
    }

    @Override
    public void setUseAutoContrast(boolean useAutoContrast) {
        this.useAutoContrast = useAutoContrast;
    }

    @Override
    public float getContrast() {
        return contrast;
    }

    @Override
    public void setContrast(float contrast) {
        this.contrast = contrast;
    }

    @Override
    public float getBrightness() {
        return brightness;
    }

    @Override
    public void setBrightness(float brightness) {
        this.brightness = brightness;
    }

    @Override
    public float getGamma() {
        return gamma;
    }

    @Override
    public void setGamma(float gamma) {
        this.gamma = gamma;
    }

    /**
     * XML preference files do not contain NRV I2C registers. Importing one must not reload the
     * {@code .txt} script: that push is what put the factory event threshold back on the camera
     * after a Save of {@code Delta10.xml}.
     */
    @Override
    public void importPreferences(InputStream is) throws IOException, InvalidPreferencesFormatException,
            HardwareInterfaceException {
        final String scriptPath = loadedFile != null
                ? loadedFile.getAbsolutePath()
                : getChip().getPrefs().get(PREFS_LAST_SETTINGS_FILE, "");
        Preferences.importPreferences(VendorPrefsMigration.rewriteLegacyPreferencesXml(is));
        if (scriptPath != null && !scriptPath.isEmpty()) {
            getChip().getPrefs().put(PREFS_LAST_SETTINGS_FILE, scriptPath);
        }
        log.info("Imported NRV viewer preferences; left the register script on the camera unchanged"
                + (scriptPath == null || scriptPath.isEmpty() ? "" : " (" + scriptPath + ")"));
    }

    @Override
    public boolean supportsBandwidthTweak() {
        return false;
    }

    @Override
    public boolean supportsMaxFiringRateTweak() {
        return false;
    }

    @Override
    public void setBandwidthTweak(float val) {
    }

    @Override
    public float getBandwidthTweak() {
        return 0f;
    }

    @Override
    public void setMaxFiringRateTweak(float val) {
    }

    @Override
    public float getMaxFiringRateTweak() {
        return 0f;
    }

    @Override
    public float getPhotoreceptorSourceFollowerBandwidthHz() {
        return Float.NaN;
    }

    @Override
    public float getRefractoryPeriodS() {
        return Float.NaN;
    }
}
