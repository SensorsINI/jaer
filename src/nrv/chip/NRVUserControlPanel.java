package nrv.chip;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.beans.PropertyChangeEvent;

import java.util.Hashtable;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSlider;

import net.sf.jaer.biasgen.Biasgen;
import net.sf.jaer.chip.AEChip;
import nrv.usb.NRVRegisterSetting;
import ch.unizh.ini.jaer.chip.retina.DVSTweaks;
import ch.unizh.ini.jaer.chip.retina.DVSUserControlPanel;

/**
 * Simplified NRV controls: shared DVS tweaks plus scan-rate / USB timing.
 *
 * @see https://nrv.kr/
 */
public class NRVUserControlPanel extends DVSUserControlPanel {

    private static final String BIAS_SECTION_TOOLTIP = "<html>Sliders tweak loaded settings around file values. "
            + "<b>File→Save</b> writes the current registers, including event threshold, to a .txt file "
            + "and does not reload the camera. "
            + "<b>Undo/Redo</b> is in the Biases toolbar; <b>File→Revert</b> reloads the last loaded .txt.<br>"
            + "<b>Readout</b> is the scan of the array. NRV qualifies only 100, 300, 1000, and 2000 FPS. "
            + "100 and 300 use the same scan registers and differ only in the timestamp step "
            + "(about 91 µs vs 30 µs). 1000 and 2000 change the scan and share an 8 µs step.<br>"
            + "A sub-timestamp is not a second scan. It is a time marker in the USB event stream, "
            + "so events that share a column can carry a time finer than 1 ms. "
            + "Until the next marker, those events keep the same timestamp.";
    private static final String TIMING_SECTION_TOOLTIP = "<html>One readout preset sets the sensor scan and the paired timestamp step.<br>"
            + "NRV qualifies 100, 300, 1000, and 2000 FPS. Nothing between those is written.<br>"
            + "Host-time stretch maps decoded event us onto this computer's clock.";
    private static final String READOUT_TOOLTIP = "<html>This is the readout control. It snaps to the four presets NRV qualifies.<br>"
            + "<b>100 and 300 FPS</b> use the same scan registers. Only the timestamp step changes "
            + "(0x32B2 = 0x0B or 0x21).<br>"
            + "<b>1000 and 2000 FPS</b> change the scan registers and share timestamp step 0x7D.<br><br>"
            + "A sub-timestamp is not a second scan. It is a time marker in the USB event stream, "
            + "so events that share a column can still get a time finer than 1 ms. "
            + "Until the next marker, those events carry the same timestamp.";
    private static final String HOST_STRETCH_TOOLTIP = "<html>Line the sensor's event times up with this computer's clock.<br>"
            + "USB decode still uses the sensor timestamps. Stretching then places each event on "
            + "System.nanoTime() so a webcam in the same view stays in sync.<br>"
            + "Use this on the CX3 prototype, whose clock runs fast relative to the computer. "
            + "Turn it off when the camera firmware clock already matches the host.";
    private static final String GLOBAL_SETTING_TOOLTIP = "<html>Readout mode bits in 0x320C. "
            + "Factory presets turn global hold on and global reset off.";
    private static final String GLOBAL_RESET_TOOLTIP = "<html>DTAG_GRST_MODE, bit 1 of 0x320C.<br>"
            + "Reset every pixel together on the scan, instead of resetting each pixel when its event is read.<br>"
            + "Events then line up to the scan clock (more frame-like). Factory presets leave this off.";
    private static final String GLOBAL_HOLD_TOOLTIP = "<html>DTAG_GH_MODE, bit 0 of 0x320C.<br>"
            + "After a pixel fires, hold that event until the pixel is read out, "
            + "so a later event cannot replace it first.<br>"
            + "Factory presets leave this on. Turning it off allows another event before readout, "
            + "which can drop the one still waiting.";

    private final NRVConfig config;
    private final JSlider scanRateSlider = new JSlider(0, NRVConfig.QUALIFIED_TIMESTAMP_FPS.length - 1, 1);
    private final JCheckBox globalResetCheckBox = new JCheckBox("Enable global reset mode (0x320C[1])");
    private final JCheckBox globalHoldCheckBox = new JCheckBox("Enable global hold mode (0x320C[0])");
    private final JCheckBox hostTimeStretchCheckBox = new JCheckBox(
            "Stretch timestamps to host clock (CX3 prototype)");
    private final JLabel thresholdValueLabel = new JLabel();
    private final JLabel onOffValueLabel = new JLabel();
    private final JLabel kRatioLabel = new JLabel();
    private final JLabel scanRateValueLabel = new JLabel();
    private final JLabel scanRateDetailLabel = new JLabel();
    private final JLabel subTimestampTimingLabel = new JLabel();

    public NRVUserControlPanel(NRVConfig config) {
        super(config.getChip() instanceof AEChip ae ? ae : null, config, false);
        this.config = config;
        finishInit();
        syncFromConfig();
        applyPreferredSizeFromContent();
    }

    @Override
    protected String helpHtml() {
        return BIAS_SECTION_TOOLTIP;
    }

    @Override
    protected void configureTweakers() {
        configurePotTweaker(thresholdTweaker, "Event threshold", "Lower", "Higher",
                "Right: lower 0x0167 / higher 0x0168 → raise both |Θ|.");
        configurePotTweaker(onOffBalanceTweaker, "ON / OFF balance", "More OFF", "More ON",
                "Right: more ON events (independent of threshold).");
    }

    @Override
    protected void addExtraControls(JPanel extra) {
        for (JLabel lab : new JLabel[] {thresholdValueLabel, onOffValueLabel, kRatioLabel,
                scanRateValueLabel, scanRateDetailLabel, subTimestampTimingLabel}) {
            lab.setAlignmentX(Component.LEFT_ALIGNMENT);
            lab.setText(" ");
        }
        extra.add(thresholdValueLabel);
        extra.add(onOffValueLabel);
        extra.add(kRatioLabel);
        extra.add(Box.createVerticalStrut(8));
        extra.add(buildTimingSection());
        extra.add(Box.createVerticalStrut(8));
        extra.add(buildGlobalSettingSection());

        scanRateSlider.addChangeListener(e -> {
            if (!updatingFromConfig && !scanRateSlider.getValueIsAdjusting()) {
                config.setScanRateHz(NRVConfig.QUALIFIED_TIMESTAMP_FPS[scanRateSlider.getValue()]);
                updateChipSpecificLabels();
            }
        });
        globalResetCheckBox.addActionListener(e -> {
            if (!updatingFromConfig) {
                config.setGlobalResetModeEnabled(globalResetCheckBox.isSelected());
            }
        });
        globalHoldCheckBox.addActionListener(e -> {
            if (!updatingFromConfig) {
                config.setGlobalHoldModeEnabled(globalHoldCheckBox.isSelected());
            }
        });
        hostTimeStretchCheckBox.addActionListener(e -> {
            if (!updatingFromConfig) {
                config.setHostTimeStretchEnabled(hostTimeStretchCheckBox.isSelected());
            }
        });
    }

    private JPanel buildTimingSection() {
        JPanel section = new JPanel();
        section.setLayout(new BoxLayout(section, BoxLayout.Y_AXIS));
        section.setBorder(BorderFactory.createTitledBorder("Timing / readout"));
        section.setToolTipText(TIMING_SECTION_TOOLTIP);
        configurePresetSlider(scanRateSlider);
        scanRateSlider.setToolTipText(READOUT_TOOLTIP);
        scanRateValueLabel.setToolTipText(READOUT_TOOLTIP);
        scanRateDetailLabel.setToolTipText(READOUT_TOOLTIP);
        subTimestampTimingLabel.setToolTipText(READOUT_TOOLTIP);
        section.add(wrapSlider("Readout", scanRateSlider, scanRateValueLabel));
        section.add(scanRateDetailLabel);
        section.add(Box.createVerticalStrut(4));
        section.add(subTimestampTimingLabel);
        section.add(Box.createVerticalStrut(6));
        hostTimeStretchCheckBox.setToolTipText(HOST_STRETCH_TOOLTIP);
        hostTimeStretchCheckBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        section.add(hostTimeStretchCheckBox);
        stretchHorizontal(section);
        return section;
    }

    private JPanel buildGlobalSettingSection() {
        JPanel section = new JPanel();
        section.setLayout(new BoxLayout(section, BoxLayout.Y_AXIS));
        section.setBorder(BorderFactory.createTitledBorder("Global setting"));
        section.setToolTipText(GLOBAL_SETTING_TOOLTIP);
        globalResetCheckBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        globalHoldCheckBox.setAlignmentX(Component.LEFT_ALIGNMENT);
        globalResetCheckBox.setToolTipText(GLOBAL_RESET_TOOLTIP);
        globalHoldCheckBox.setToolTipText(GLOBAL_HOLD_TOOLTIP);
        section.add(globalResetCheckBox);
        section.add(globalHoldCheckBox);
        stretchHorizontal(section);
        return section;
    }

    private static void configurePresetSlider(JSlider slider) {
        slider.setMajorTickSpacing(1);
        slider.setSnapToTicks(true);
        slider.setPaintTicks(true);
        slider.setPaintLabels(true);
        Hashtable<Integer, JLabel> labels = new Hashtable<>();
        for (int i = 0; i < NRVConfig.QUALIFIED_TIMESTAMP_FPS.length; i++) {
            labels.put(Integer.valueOf(i), new JLabel(Integer.toString(NRVConfig.QUALIFIED_TIMESTAMP_FPS[i])));
        }
        slider.setLabelTable(labels);
        int sliderH = 58;
        slider.setPreferredSize(new Dimension(220, sliderH));
        slider.setMinimumSize(new Dimension(0, sliderH));
        slider.setMaximumSize(new Dimension(Integer.MAX_VALUE, sliderH));
        slider.setAlignmentX(Component.LEFT_ALIGNMENT);
    }

    private static JPanel wrapSlider(String title, JSlider slider, JLabel valueLabel) {
        JPanel row = new JPanel(new BorderLayout(4, 2));
        row.add(new JLabel(title), BorderLayout.NORTH);
        row.add(slider, BorderLayout.CENTER);
        row.add(valueLabel, BorderLayout.SOUTH);
        stretchHorizontal(row);
        return row;
    }

    void syncFromConfig() {
        syncFromTweaks();
        updatingFromConfig = true;
        try {
            scanRateSlider.setValue(indexForFps(config.getScanRateHz()));
            globalResetCheckBox.setSelected(config.isGlobalResetModeEnabled());
            globalHoldCheckBox.setSelected(config.isGlobalHoldModeEnabled());
            hostTimeStretchCheckBox.setSelected(config.isHostTimeStretchEnabled());
        } finally {
            updatingFromConfig = false;
        }
        updateChipSpecificLabels();
    }

    void updateValueLabels() {
        updateChipSpecificLabels();
    }

    @Override
    protected void updateChipSpecificLabels() {
        if (config == null) {
            return;
        }
        thresholdValueLabel.setText(String.format("0x0167=0x%02X, 0x0168=0x%02X (file: 0x%02X, 0x%02X)",
                config.getRegisterValue(NRVConfig.REG_ON_UNIT),
                config.getRegisterValue(NRVConfig.REG_OFF_UNIT),
                config.getBaselineOnUnit(),
                config.getBaselineOffUnit()));
        onOffValueLabel.setText(String.format("balance → 0x0167=0x%02X, 0x0168=0x%02X",
                config.getRegisterValue(NRVConfig.REG_ON_UNIT),
                config.getRegisterValue(NRVConfig.REG_OFF_UNIT)));
        float kOnRatio = (float) (config.getKOn() / config.getKRef());
        float kOffRatio = (float) (config.getKOff() / config.getKRef());
        kRatioLabel.setText(String.format("K_ON/K_REF = %.4g    K_OFF/K_REF = %.4g", kOnRatio, kOffRatio));

        int fps = NRVConfig.snapTimestampFps(config.getScanRateHz());
        scanRateValueLabel.setText(fps + " FPS");
        int margin = config.getFrameMarginCombined();
        float padUs = config.getFrmMarginPaddingUsForMargin(margin);
        String pad = Float.isNaN(padUs) ? "—" : String.format("%.2f ms", padUs / 1000f);
        scanRateDetailLabel.setText(String.format("FRM_MARGIN 0x%04X (pad %s)  SELX 0x%02X SENSE 0x%02X COL 0x%02X",
                margin, pad,
                config.getRegisterValue(NRVConfig.REG_DTAG_SELX),
                config.getRegisterValue(NRVConfig.REG_DTAG_SENSE),
                config.getRegisterValue(NRVConfig.REG_DTAG_COL_MARGIN)));
        int sub = config.getTimestampSubUnit() & 0xff;
        int paired = NRVConfig.timestampSubForFps(fps);
        float subUs = config.getSubTimestampIntervalUsForSubUnit(sub == 0 ? paired : sub);
        String step = Float.isNaN(subUs) ? "—" : String.format("%.2f µs", subUs);
        String relation;
        if (fps <= 300) {
            relation = "100 and 300 FPS use the same scan. Only this timestamp step changes.";
        } else {
            relation = "1000 and 2000 FPS share this timestamp step. The scan registers above are what change.";
        }
        String mismatch = sub == paired ? "" : String.format(" Live 0x32B2=0x%02X is not this preset.", sub);
        subTimestampTimingLabel.setText("<html>Timestamp step " + step + " (0x32B2=0x"
                + String.format("%02X", paired) + "). "
                + "A sub-timestamp marks time in the event stream. It does not scan the array again.<br>"
                + relation + mismatch + "</html>");
    }

    private static int indexForFps(int hz) {
        int snapped = NRVConfig.snapTimestampFps(hz);
        for (int i = 0; i < NRVConfig.QUALIFIED_TIMESTAMP_FPS.length; i++) {
            if (NRVConfig.QUALIFIED_TIMESTAMP_FPS[i] == snapped) {
                return i;
            }
        }
        return 1;
    }

    @Override
    public void propertyChange(PropertyChangeEvent evt) {
        super.propertyChange(evt);
        String name = evt.getPropertyName();
        if (Biasgen.PROPERTY_CHANGE_PREFERENCES_LOADED.equals(name)) {
            syncFromConfig();
            return;
        }
        if (NRVConfig.PROPERTY_SCAN_RATE_HZ.equals(name) && evt.getNewValue() instanceof Integer v) {
            updatingFromConfig = true;
            scanRateSlider.setValue(indexForFps(v));
            updatingFromConfig = false;
            updateChipSpecificLabels();
        } else if (NRVConfig.PROPERTY_TIMESTAMP_SUB.equals(name)) {
            updateChipSpecificLabels();
        } else if (NRVConfig.PROPERTY_HOST_TIME_STRETCH.equals(name) && evt.getNewValue() instanceof Boolean v) {
            updatingFromConfig = true;
            hostTimeStretchCheckBox.setSelected(v);
            updatingFromConfig = false;
        } else if (NRVConfig.PROPERTY_FRAME_MARGIN.equals(name)
                || NRVConfig.PROPERTY_THRESHOLD.equals(name)
                || NRVConfig.PROPERTY_ON_OFF_BALANCE.equals(name)
                || DVSTweaks.THRESHOLD.equals(name)
                || DVSTweaks.ON_OFF_BALANCE.equals(name)) {
            updateChipSpecificLabels();
        } else if (NRVConfig.PROPERTY_REGISTER_UPDATED.equals(name)
                && evt.getNewValue() instanceof NRVRegisterSetting src) {
            int addr = src.getRegAddr();
            if (addr == NRVConfig.REG_TSTAMP_SUB_UNIT_LSB || addr == NRVConfig.REG_TSTAMP_SUB_UNIT_MSB
                    || addr == NRVConfig.REG_DTAG_FRM_MARGIN_LSB || addr == NRVConfig.REG_DTAG_FRM_MARGIN_MSB
                    || addr == NRVConfig.REG_DTAG_SELX || addr == NRVConfig.REG_DTAG_SENSE
                    || addr == NRVConfig.REG_DTAG_MODE) {
                syncFromConfig();
            } else {
                updateChipSpecificLabels();
            }
        }
    }
}
