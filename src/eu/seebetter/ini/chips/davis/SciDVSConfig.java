/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package eu.seebetter.ini.chips.davis;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.beans.PropertyChangeSupport;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Observable;
import java.util.Observer;
import java.util.StringTokenizer;
import java.util.logging.Level;

import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

import ch.unizh.ini.jaer.chip.retina.DVSTweaks;
import ch.unizh.ini.jaer.config.spi.SPIConfigBit;
import ch.unizh.ini.jaer.config.spi.SPIConfigInt;
import ch.unizh.ini.jaer.config.spi.SPIConfigValue;
import eu.seebetter.ini.chips.davis.imu.ImuAccelScale;
import eu.seebetter.ini.chips.davis.imu.ImuControl;
import eu.seebetter.ini.chips.davis.imu.ImuControlPanel;
import net.sf.jaer.biasgen.AddressedIPotArray;
import net.sf.jaer.biasgen.Biasgen;
import net.sf.jaer.biasgen.BiasgenHardwareInterface;
import net.sf.jaer.biasgen.ChipControlPanel;
import net.sf.jaer.biasgen.Pot;
import net.sf.jaer.biasgen.PotTweakerUtilities;
import net.sf.jaer.biasgen.coarsefine.AddressedIPotCF;
import net.sf.jaer.biasgen.coarsefine.ShiftedSourceBiasCF;
import net.sf.jaer.biasgen.coarsefine.ShiftedSourceControlsCF;
import net.sf.jaer.chip.AEChip;
import net.sf.jaer.chip.Chip;
import net.sf.jaer.graphics.DavisRenderer;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;
import net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.CypressFX3;
import net.sf.jaer.hardwareinterface.usb.cypressfx3libusb.SciDVSHardwareInterface;
import net.sf.jaer.stereopsis.MultiCameraBiasgenHardwareInterface;
import net.sf.jaer.util.EngineeringFormat;
import net.sf.jaer.util.HasPropertyTooltips;
import net.sf.jaer.util.ParameterControlPanel;
import net.sf.jaer.util.PropertyTooltipSupport;
import net.sf.jaer.util.RemoteControl;
import net.sf.jaer.util.RemoteControlCommand;
import net.sf.jaer.util.RemoteControlled;

/**
 * Config class for SciDVS
 *
 * @author rpgraca
 */
public class SciDVSConfig extends DavisConfig implements DavisDisplayConfigInterface, DavisTweaks, ChipControlPanel, RemoteControlled {

    private static final String LEGACY_PREFERENCE_PREFIX = "SciDVS.";
    // these pots for DVSTweaks
    protected AddressedIPotCF refrChAmp, lpBuf;

    /** On-chip chip-control bit mirroring APS.GlobalShutter on the SciDVS package (FPGA_CHIPBIAS/147). */
    protected SPIConfigBit chipGlobalShutter;

    /** ADC references of the frame readout (voltage DACs at bias addresses 2 and 3). */
    protected TowerOnChip6BitVDAC adcRefHigh, adcRefLow;

    /** The "Frame Mode" tab; built once, see {@link #getFrameModePanel()}. */
    private JPanel frameModePanel;

    public SciDVSConfig(final Chip chip) {
        super(chip);
        setName("SciDVSConfig");

        // masterbias
        getMasterbias().setKPrimeNFet(55e-3f); // estimated from tox=42A, mu_n=670 cm^2/Vs
        getMasterbias().setMultiplier(4); // =45 correct for dvs320
        getMasterbias().setWOverL(4.8f / 2.4f); // masterbias has nfet with w/l=2 at output
        getMasterbias().setRExternal(100e3f); // biasgen on all SeeBetter chips designed for 100kOhn resistor that makes
        // 389nA master current
        getMasterbias().setRInternal(0); // no on-chip resistor is used
        getMasterbias().addObserver(this); // changes to masterbias come back to update() here

        ipots = new AddressedIPotArray(this);

		ipots.addPot(new TowerOnChip6BitVDAC(this, "VgMfb", 0, 0,
			"Gate voltage of the photoreceptor feedback transistor."));
		ipots.addPot(new TowerOnChip6BitVDAC(this, "VCascPr", 1, 0,
			"Gate voltage of Photoreceptor feedback amplifier cascode transistor."));
		adcRefHigh = new TowerOnChip6BitVDAC(this, "ADC_RefHigh", 2, 0, "on-chip column-parallel APS ADC upper conversion limit");
		ipots.addPot(adcRefHigh);
		adcRefLow = new TowerOnChip6BitVDAC(this, "ADC_RefLow", 3, 0, "on-chip column-parallel APS ADC ADC lower limit");
		ipots.addPot(adcRefLow);
		ipots.addPot(new TowerOnChip6BitVDAC(this, "apsOverflowLevel", 4, 0,
			"Sets reset level gate voltage of APS reset FET to prevent overflow causing DVS events"));
		ipots.addPot(new TowerOnChip6BitVDAC(this, "AdcTestVoltage", 5, 0, "Voltage supply for testing the ADC"));

        diff = SciDVSConfig.addAIPot(ipots, this, "DiffBn,8,n,normal,differencing amp");
        diffOff = SciDVSConfig.addAIPot(ipots, this, "OffBn,9,n,normal,DVS darker threshold");
        diffOn = SciDVSConfig.addAIPot(ipots, this, "OnBn,10,n,normal,DVS brighter threshold");
        SciDVSConfig.addAIPot(ipots, this, "PixInvBn,11,n,normal,Pixel request inversion static inverter bias");
        SciDVSConfig.addAIPot(ipots, this, "RefrMirrAmpBp,12,p,normal,DVS Mirror Amplifier reset time (refractory period) current");
        refrChAmp = SciDVSConfig.addAIPot(ipots, this, "RefrChAmpBp,13,p,normal,DVS Change Amplifier reset time (refractory period) current");
        SciDVSConfig.addAIPot(ipots, this, "ApsROSFBn,14,n,normal,APS readout source follower bias");
        SciDVSConfig.addAIPot(ipots, this, "IFRefrBn,15,n,normal,Integrate and fire intensity neuron refractory period bias current");
        SciDVSConfig.addAIPot(ipots, this, "IFThrBn,16,n,normal,Integrate and fire intensity neuron threshold");
        SciDVSConfig.addAIPot(ipots, this, "LocalBufBn,17,n,normal,Local buffer bias");
        SciDVSConfig.addAIPot(ipots, this, "PadFollBn,18,n,normal,Follower-pad buffer bias current");
		SciDVSConfig.addAIPot(ipots, this, "ADCcompBp,19,p,normal,ADC comparator bias");
		SciDVSConfig.addAIPot(ipots, this, "ColSelLowBn,20,n,normal,Column arbiter request pull-down");
		SciDVSConfig.addAIPot(ipots, this, "DACBufBp,21,p,normal,Row request pull up");
		SciDVSConfig.addAIPot(ipots, this, "ReadoutBufBP,22,p,normal,APS readout OTA follower bias");
		SciDVSConfig.addAIPot(ipots, this, "AEPuYBp,23,p,normal,AER column pullup");
		SciDVSConfig.addAIPot(ipots, this, "AEPdYBn,24,n,normal,Request encoder pulldown static current");
		SciDVSConfig.addAIPot(ipots, this, "AEPuXBp,25,p,normal,AER row pullup");


        pr = SciDVSConfig.addAIPot(ipots, this, "PrBp,30,p,normal,Photoreceptor bias current");
        lpBuf = SciDVSConfig.addAIPot(ipots, this, "PrBufBp,31,p,normal,Photoreceptor buffer (low-pass) bias current");
        SciDVSConfig.addAIPot(ipots, this, "PrMirrBn,32,n,normal,Photoreceptor mirror amplifier bias current");

		SciDVSConfig.addAIPot(ipots, this, "biasBuffer,34,n,normal,special buffer bias ");

        setPotArray(ipots);

        // shifted sources
        ssp.setAddress(35);
        ssn.setAddress(36);

        ssBiases[0] = ssp;
        ssBiases[1] = ssn;

        // Replace, rather than retain, the DAVIS chip-chain controls registered by the
        // superclass. Keeping them in allPreferencesList would load, store, and send both
        // the obsolete DAVIS controls and the SciDVS replacements.
        allPreferencesList.removeAll(chipControl);
        chipControl.clear();
        // Chip diagnostic chain
        chipControl.add(new SPIConfigInt("Chip.DigitalMux0", "Digital multiplexer 0 (debug).", CypressFX3.FPGA_CHIPBIAS, (short) 128, 4, 0, this));
        chipControl.add(new SPIConfigInt("Chip.DigitalMux1", "Digital multiplexer 1 (debug).", CypressFX3.FPGA_CHIPBIAS, (short) 129, 4, 0, this));
        chipControl.add(new SPIConfigInt("Chip.DigitalMux2", "Digital multiplexer 2 (debug).", CypressFX3.FPGA_CHIPBIAS, (short) 130, 4, 0, this));
        chipControl.add(new SPIConfigInt("Chip.DigitalMux3", "Digital multiplexer 3 (debug).", CypressFX3.FPGA_CHIPBIAS, (short) 131, 4, 0, this));
        chipControl.add(new SPIConfigInt("Chip.AnalogMux0", "Analog multiplexer 0 (debug).", CypressFX3.FPGA_CHIPBIAS, (short) 132, 4, 0, this));
        chipControl.add(new SPIConfigInt("Chip.AnalogMux1", "Analog multiplexer 1 (debug).", CypressFX3.FPGA_CHIPBIAS, (short) 133, 4, 0, this));
        chipControl.add(new SPIConfigInt("Chip.AnalogMux2", "Analog multiplexer 2 (debug).", CypressFX3.FPGA_CHIPBIAS, (short) 134, 4, 0, this));
        chipControl.add(new SPIConfigInt("Chip.BiasMux0", "Bias multiplexer 0 (debug).", CypressFX3.FPGA_CHIPBIAS, (short) 135, 4, 0, this));

        chipControl.add(new SPIConfigInt("Chip.GAERDelay", "Controls the number of cycles for latching events in the actrive column.", CypressFX3.FPGA_CHIPBIAS, (short) 136, 8, 3, this));

        chipControl.add(new SPIConfigBit("Chip.ResetCalibNeuron", "Turn off the integrate and fire calibration neuron (bias generator).", CypressFX3.FPGA_CHIPBIAS, (short) 137, true, this));
        chipControl.add(new SPIConfigBit("Chip.TypeNCalibNeuron", "Make the integrate and fire calibration neuron configured to measure N type biases; otherwise measures P-type currents.", CypressFX3.FPGA_CHIPBIAS, (short) 138, false, this));
        chipControl.add(new SPIConfigBit("Chip.ResetTestPixel", "Keep the text pixel in reset.", CypressFX3.FPGA_CHIPBIAS, (short) 139, true, this));
        chipControl.add(new SPIConfigBit("Chip.AERnArow", "Use nArow in the AER state machine.", CypressFX3.FPGA_CHIPBIAS, (short) 140, false, this));
        chipControl.add(new SPIConfigBit("Chip.UseAOut", "Turn the pads for the analog MUX outputs on.", CypressFX3.FPGA_CHIPBIAS, (short) 141, false, this));
        chipControl.add(new SPIConfigBit("Chip.ResetShorted", "Keep all pixels in a group of 2x2 in reset state but one.", CypressFX3.FPGA_CHIPBIAS, (short) 142, false, this));
        chipControl.add(new SPIConfigBit("Chip.nDisableMirr", "Activate pre-amplifier.", CypressFX3.FPGA_CHIPBIAS, (short) 143, false, this));
        chipControl.add(new SPIConfigBit("Chip.ShortGroup", "Short-circuit pxels in groups of 2x2.", CypressFX3.FPGA_CHIPBIAS, (short) 144, true, this));
		chipControl.add(new SPIConfigBit("Chip.SelectGrayCounter", "Select internal gray counter, if disabled, external gray code is used.", CypressFX3.FPGA_CHIPBIAS, (short) 145, true, this));
        chipControl.add(new SPIConfigBit("Chip.TestADC", "Pass ADC Test Voltage to internal ADC instead of pixel voltage.", CypressFX3.FPGA_CHIPBIAS, (short) 146, false, this));
        chipGlobalShutter = new SPIConfigBit("Chip.GlobalShutter", "Global shutter vs rolling shutter (mirrors APS.GlobalShutter on-chip).", CypressFX3.FPGA_CHIPBIAS, (short) 147, true, this);
        chipControl.add(chipGlobalShutter);

        for (final SPIConfigValue cfgVal : chipControl) {
            cfgVal.addObserver(this);
            allPreferencesList.add(cfgVal);
        }

        // Constructor must align the on-chip bit with APS.GlobalShutter, the source of
        // truth, overriding any stale Chip.GlobalShutter value persisted in prefs.
        // No hardware write results: at construction the hardware interface is not yet
        // attached and update() takes the null-hardware / batch guards.
        chipGlobalShutter.set(globalShutter.isSet());

        // Keep Chip.GlobalShutter synchronized with APS.GlobalShutter even during batch
        // edit, so the value never drifts from APS. Hardware writes stay suppressed
        // because update()/updateHW() all early-return on isBatchEditOccurring().
        globalShutter.addObserver(new Observer() {
            @Override
            public void update(final Observable o, final Object arg) {
                chipGlobalShutter.set(((SPIConfigBit) o).isSet());
            }
        });
    }

    @Override
    public void loadPreferences() {
        migrateLegacyPreferenceKeys();
        super.loadPreferences();
        // DavisConfig invokes this override from its constructor before the SciDVS fields
        // are initialized. Once they exist, APS.GlobalShutter is the source of truth for
        // the corresponding on-chip bit, including after imported preferences are loaded.
        if ((chipGlobalShutter != null) && (globalShutter != null)) {
            chipGlobalShutter.set(globalShutter.isSet());
        }
    }

    /**
     * The SciDVS profile was historically exported from a shared package node,
     * where keys were namespaced with {@code SciDVS.}. The current chip-specific
     * node already provides that namespace, while the live configuration objects
     * read keys such as {@code DVS.Run} and {@code APS.Exposure}. Normalize an
     * imported or migrated profile before any configuration object reads it.
     * Existing canonical values win over legacy aliases.
     */
    private void migrateLegacyPreferenceKeys() {
        try {
            for (final String key : getChip().getPrefs().keys()) {
                if (!key.startsWith(LEGACY_PREFERENCE_PREFIX)) {
                    continue;
                }
                final String canonicalKey = key.substring(LEGACY_PREFERENCE_PREFIX.length());
                if (getChip().getPrefs().get(canonicalKey, null) == null) {
                    getChip().getPrefs().put(canonicalKey, getChip().getPrefs().get(key, ""));
                }
                getChip().getPrefs().remove(key);
            }
        } catch (final Exception e) {
            Biasgen.log.warning("Could not normalize legacy SciDVS preferences: " + e);
        }
    }

	/**
	 * Applies the bit inversion and rearrangement that the FPGA does on the other
	 * boards; the SciDVS FX2 G-AER board (PID 0x841C) has no room for it.
	 */
	private static int adjustBiasBits_SciDVSFX2(final int param) {
		final int b0 = (param >> 8) & 0xFF;
		final int b1 = param & 0xFF;
		final int invB1 = (~b1) & 0xFF;
		final int invB0 = (~b0) & 0xFF;
		final int first = ((invB1 & 0x40) << 8) // bit6 -> bit14
			| ((invB1 & 0x80) << 6) // bit7 -> bit13
			| ((invB0 & 0x01) << 12); // bit0 -> bit12
		return (first | (b1 & 0x3F)) & 0xFFFF;
	}

	@Override
	public synchronized void update(final Observable observable, final Object object) {
		super.update(observable, object);
		if (isBatchEditOccurring()) {
			return;
		}

		if ((getHardwareInterface() != null) && (getHardwareInterface() instanceof CypressFX3)) {
			final CypressFX3 fx3HwIntf = (CypressFX3) getHardwareInterface();

			try {
				if (observable instanceof TowerOnChip6BitVDAC) {
					final TowerOnChip6BitVDAC vdPot = (TowerOnChip6BitVDAC) observable;

					int biasBits = vdPot.computeBinaryRepresentation();
					if (fx3HwIntf.getPID() == SciDVSHardwareInterface.PID_FX2_GAER) {
						biasBits = adjustBiasBits_SciDVSFX2(biasBits);
					}
					fx3HwIntf.spiConfigSend(CypressFX3.FPGA_CHIPBIAS, (short) vdPot.getAddress(), biasBits);
				}
			}
			catch (final HardwareInterfaceException e) {
				Biasgen.log.warning("On update() caught " + e.toString());
			}
		}
	}

	/** Adds the "Frame Mode" tab after the standard tabs. */
	@Override
	protected void addChipSpecificTabs(final JTabbedPane tabbedPane, final Dimension preferredSize) {
		tabbedPane.addTab("Frame Mode", DavisConfig.scrollWrap(getFrameModePanel(), preferredSize));
	}

	/**
	 * The settings the frame readout depends on, in one place and in the units
	 * of the bench reports: frames on/off (APS.Run), event readout on/off
	 * (DVS.Run), exposure and frame interval in microseconds, and the ADC
	 * references as DAC codes (0-63) with their buffer current codes (0-7).
	 * The controls act on the same configuration objects as the other tabs;
	 * no default value is changed.
	 */
	JPanel getFrameModePanel() {
		if (frameModePanel != null) {
			return frameModePanel;
		}
		final JPanel p = new JPanel(new GridBagLayout());
		p.setName("SciDVSFrameModePanel");
		final GridBagConstraints c = new GridBagConstraints();
		c.gridy = 0;
		c.anchor = GridBagConstraints.WEST;
		c.insets = new Insets(3, 6, 3, 6);

		c.gridx = 0;
		c.gridwidth = 2;
		p.add(new JLabel("<html>Frame readout settings. A frame is valid only when its reset and signal reads lie inside the ADC ramp:<br>"
			+ "set the upper ADC reference to the die, keep the exposure short in bright light, and switch the event readout off<br>"
			+ "when the frame resets make events (second camera: upper reference 43, exposure 100 &micro;s, event readout off)."), c);
		c.gridwidth = 1;

		addFrameModeBit(p, c, "frameMode.captureFrames", "Capture frames (APS.Run)", apsRun);
		addFrameModeBit(p, c, "frameMode.eventReadout", "Event readout (DVS.Run)", dvsRun);
		addFrameModeBit(p, c, "frameMode.globalShutter", "Global shutter (APS.GlobalShutter)", globalShutter);
		addFrameModeInt(p, c, "frameMode.exposureUs", "Exposure (\u00b5s)", apsExposure, 1, (1 << 22) - 1, 100);
		addFrameModeInt(p, c, "frameMode.frameIntervalUs", "Frame interval (\u00b5s)", apsFrameInterval, 0, (1 << 23) - 1, 1000);
		addFrameModeVdac(p, c, "frameMode.adcRefHigh", "Upper ADC reference (ADC_RefHigh)", adcRefHigh);
		addFrameModeVdac(p, c, "frameMode.adcRefLow", "Lower ADC reference (ADC_RefLow)", adcRefLow);

		c.gridy++;
		c.gridx = 0;
		c.gridwidth = 2;
		c.weighty = 1;
		p.add(new JLabel(" "), c);
		frameModePanel = p;
		return p;
	}

	private static void runOnEdt(final Runnable r) {
		if (SwingUtilities.isEventDispatchThread()) {
			r.run();
		}
		else {
			SwingUtilities.invokeLater(r);
		}
	}

	private void addFrameModeBit(final JPanel p, final GridBagConstraints c, final String name, final String label,
		final SPIConfigBit bit) {
		final JCheckBox cb = new JCheckBox(label, bit.isSet());
		cb.setName(name);
		cb.setToolTipText(bit.getDescription());
		cb.addActionListener(e -> bit.set(cb.isSelected()));
		bit.addObserver((o, arg) -> SciDVSConfig.runOnEdt(() -> {
			if (cb.isSelected() != bit.isSet()) {
				cb.setSelected(bit.isSet());
			}
		}));
		c.gridy++;
		c.gridx = 0;
		c.gridwidth = 2;
		p.add(cb, c);
		c.gridwidth = 1;
	}

	private void addFrameModeInt(final JPanel p, final GridBagConstraints c, final String name, final String label,
		final SPIConfigInt cfg, final int min, final int max, final int step) {
		final int v0 = Math.max(min, Math.min(max, cfg.get()));
		final JSpinner sp = new JSpinner(new SpinnerNumberModel(v0, min, max, step));
		sp.setName(name);
		sp.setToolTipText(cfg.getDescription());
		sp.addChangeListener(e -> {
			final int v = ((Number) sp.getValue()).intValue();
			if (v != cfg.get()) {
				cfg.set(v);
			}
		});
		cfg.addObserver((o, arg) -> SciDVSConfig.runOnEdt(() -> {
			final int v = Math.max(min, Math.min(max, cfg.get()));
			if (((Number) sp.getValue()).intValue() != v) {
				sp.setValue(v);
			}
		}));
		c.gridy++;
		c.gridx = 0;
		p.add(new JLabel(label), c);
		c.gridx = 1;
		p.add(sp, c);
	}

	private void addFrameModeVdac(final JPanel p, final GridBagConstraints c, final String name, final String label,
		final TowerOnChip6BitVDAC pot) {
		final JSpinner code = new JSpinner(new SpinnerNumberModel(pot.getVdacBitValue(), 0, pot.maxVdacBitValue, 1));
		code.setName(name + ".code");
		code.setToolTipText("DAC code, 0 to " + pot.maxVdacBitValue + " (the value named in the bench reports)");
		final JSpinner buf = new JSpinner(new SpinnerNumberModel(pot.getBufferBitValue(), 0, pot.maxBufBitValue, 1));
		buf.setName(name + ".buffer");
		buf.setToolTipText("Buffer current code, 0 to " + pot.maxBufBitValue);
		final JLabel word = new JLabel();
		word.setName(name + ".word");
		final Runnable show = () -> word.setText(String.format("bias word %d, %.3f V", pot.computeBinaryRepresentation(),
			pot.getVdacVoltage()));
		show.run();
		code.addChangeListener(e -> {
			final int v = ((Number) code.getValue()).intValue();
			if (v != pot.getVdacBitValue()) {
				pot.setVdacBitValue(v);
			}
		});
		buf.addChangeListener(e -> {
			final int v = ((Number) buf.getValue()).intValue();
			if (v != pot.getBufferBitValue()) {
				pot.setBufferBitValue(v);
			}
		});
		pot.addObserver((o, arg) -> SciDVSConfig.runOnEdt(() -> {
			if (((Number) code.getValue()).intValue() != pot.getVdacBitValue()) {
				code.setValue(pot.getVdacBitValue());
			}
			if (((Number) buf.getValue()).intValue() != pot.getBufferBitValue()) {
				buf.setValue(pot.getBufferBitValue());
			}
			show.run();
		}));
		c.gridy++;
		c.gridx = 0;
		p.add(new JLabel(label + ", code"), c);
		c.gridx = 1;
		p.add(code, c);
		c.gridy++;
		c.gridx = 0;
		p.add(new JLabel(label + ", buffer current code"), c);
		c.gridx = 1;
		p.add(buf, c);
		c.gridy++;
		c.gridx = 1;
		p.add(word, c);
	}

	/**
	 * The parent (ordinary DAVIS) would keep the legacy chip-chain address 142 in
	 * sync with APS.GlobalShutter. On SciDVS that address is Chip.ResetShorted, so
	 * the legacy write would corrupt it. Instead synchronize the real on-chip
	 * Chip.GlobalShutter bit (FPGA_CHIPBIAS/147), leaving ResetShorted untouched.
	 * The SPIConfigBit.set only notifies on change, so no redundant hardware write.
	 */
	@Override
	protected void updateGlobalShutterChipBias(final SPIConfigBit gsBit) {
		chipGlobalShutter.set(gsBit.isSet());
	}
}
