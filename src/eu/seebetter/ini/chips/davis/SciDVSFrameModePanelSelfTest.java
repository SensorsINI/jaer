/*
 * SciDVSFrameModePanelSelfTest.java
 *
 * Hardware-free test of the "Frame Mode" tab of the SciDVS / SciDVSFX10
 * configuration panel: the frame settings found on the second SciDVS-FX10
 * camera (event readout off, upper ADC reference 43, exposure 100 us) can be
 * set from the tab, they reach the configuration objects, and building the
 * tab changes no value.
 *
 * Run (after `ant jar`) with a display (Xvfb is enough) and a private
 * preferences root:
 *   xvfb-run -a java -Djava.util.prefs.userRoot=/tmp/jprefs -cp "dist/jAER.jar:jars/*:lib/*" \
 *     eu.seebetter.ini.chips.davis.SciDVSFrameModePanelSelfTest
 * No USB device is opened. Exit status 0 and "PASS" when every check succeeds.
 */
package eu.seebetter.ini.chips.davis;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;

import javax.swing.JCheckBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;

public final class SciDVSFrameModePanelSelfTest {

	private static int failures = 0;
	private static int checks = 0;

	private SciDVSFrameModePanelSelfTest() {
	}

	private static void check(final boolean ok, final String what) {
		checks++;
		if (!ok) {
			failures++;
			System.out.println("FAIL: " + what);
		}
	}

	private static Component find(final Container root, final String name) {
		for (final Component c : root.getComponents()) {
			if (name.equals(c.getName())) {
				return c;
			}
			if (c instanceof Container) {
				final Component f = find((Container) c, name);
				if (f != null) {
					return f;
				}
			}
		}
		return null;
	}

	private static void edt(final Runnable r) throws Exception {
		SwingUtilities.invokeAndWait(r);
		SwingUtilities.invokeAndWait(() -> {
		}); // let queued model-to-widget updates run
	}

	private static void runFor(final SciDVS chip) throws Exception {
		final String n = chip.getName();
		final SciDVSConfig cfg = (SciDVSConfig) chip.getBiasgen();
		final boolean aps0 = cfg.apsRun.isSet(), dvs0 = cfg.dvsRun.isSet(), gs0 = cfg.globalShutter.isSet();
		final int exp0 = cfg.apsExposure.get(), int0 = cfg.apsFrameInterval.get();
		final int hi0 = cfg.adcRefHigh.computeBinaryRepresentation(), lo0 = cfg.adcRefLow.computeBinaryRepresentation();

		final JPanel[] panel = new JPanel[1];
		// The whole configuration panel needs a viewer; the tab hook that DavisConfig calls for it is used directly.
		final JTabbedPane tabs = new JTabbedPane();
		edt(() -> {
			cfg.addChipSpecificTabs(tabs, new Dimension(600, 400));
			panel[0] = cfg.getFrameModePanel();
		});
		boolean tabPresent = false;
		for (int i = 0; i < tabs.getTabCount(); i++) {
			tabPresent |= "Frame Mode".equals(tabs.getTitleAt(i));
		}
		check(tabPresent && (find(tabs, "SciDVSFrameModePanel") == panel[0]), n + ": the chip adds a Frame Mode tab to the configuration tabs");
		check((cfg.apsRun.isSet() == aps0) && (cfg.dvsRun.isSet() == dvs0) && (cfg.globalShutter.isSet() == gs0)
			&& (cfg.apsExposure.get() == exp0) && (cfg.apsFrameInterval.get() == int0)
			&& (cfg.adcRefHigh.computeBinaryRepresentation() == hi0) && (cfg.adcRefLow.computeBinaryRepresentation() == lo0),
			n + ": building the panel changes no value");

		final JCheckBox frames = (JCheckBox) find(panel[0], "frameMode.captureFrames");
		final JCheckBox events = (JCheckBox) find(panel[0], "frameMode.eventReadout");
		final JSpinner exposure = (JSpinner) find(panel[0], "frameMode.exposureUs");
		final JSpinner refCode = (JSpinner) find(panel[0], "frameMode.adcRefHigh.code");
		final JSpinner refBuf = (JSpinner) find(panel[0], "frameMode.adcRefHigh.buffer");
		final JSpinner lowCode = (JSpinner) find(panel[0], "frameMode.adcRefLow.code");
		final JLabel word = (JLabel) find(panel[0], "frameMode.adcRefHigh.word");
		check((frames != null) && (events != null) && (exposure != null) && (refCode != null) && (refBuf != null) && (lowCode != null)
			&& (word != null), n + ": controls for frames, event readout, exposure and both ADC references");
		if ((frames == null) || (events == null) || (exposure == null) || (refCode == null) || (refBuf == null) || (word == null)) {
			return;
		}
		check((frames.isSelected() == aps0) && (events.isSelected() == dvs0) && (((Number) exposure.getValue()).intValue() == exp0)
			&& (((Number) refCode.getValue()).intValue() == cfg.adcRefHigh.getVdacBitValue()), n + ": the controls show the stored values");

		// The settings of the second camera, entered in the tab.
		edt(() -> {
			if (!frames.isSelected()) {
				frames.doClick();
			}
			if (events.isSelected()) {
				events.doClick();
			}
			exposure.setValue(100);
			refCode.setValue(43);
			refBuf.setValue(7);
		});
		check(cfg.apsRun.isSet(), n + ": frames on reaches APS.Run");
		check(!cfg.dvsRun.isSet(), n + ": event readout off reaches DVS.Run");
		check(cfg.apsExposure.get() == 100, n + ": exposure 100 us reaches APS.Exposure");
		check((cfg.adcRefHigh.getVdacBitValue() == 43) && (cfg.adcRefHigh.getBufferBitValue() == 7),
			n + ": upper ADC reference code 43 with buffer code 7 reaches ADC_RefHigh");
		check(cfg.adcRefHigh.computeBinaryRepresentation() == 491, n + ": the bias word of that reference is 491 (5/2 = 491), got "
			+ cfg.adcRefHigh.computeBinaryRepresentation());
		check(word.getText().startsWith("bias word 491"), n + ": the tab shows the bias word (" + word.getText() + ")");
		check(cfg.isCaptureFramesEnabled() && !cfg.isCaptureEventsEnabled(), n + ": the user-friendly controls see the same state");

		// Configuration changed elsewhere shows in the tab.
		edt(() -> {
			cfg.apsExposure.set(5000);
			cfg.dvsRun.set(true);
			cfg.adcRefHigh.setVdacBitValue(38);
		});
		check((((Number) exposure.getValue()).intValue() == 5000) && events.isSelected() && (((Number) refCode.getValue()).intValue() == 38),
			n + ": changes made in other tabs show in the Frame Mode tab");

		// Back to the values found, so that nothing of this test is stored.
		edt(() -> {
			cfg.apsRun.set(aps0);
			cfg.dvsRun.set(dvs0);
			cfg.apsExposure.set(exp0);
			cfg.adcRefHigh.setBufferBitValue((hi0 >> 6) & 7);
			cfg.adcRefHigh.setVdacBitValue(hi0 & 63);
		});
		check((cfg.adcRefHigh.computeBinaryRepresentation() == hi0) && (cfg.apsExposure.get() == exp0), n + ": values restored");
	}

	public static void main(final String[] args) throws Exception {
		runFor(new SciDVSFX10());
		runFor(new SciDVS());
		System.out.println((failures == 0 ? "PASS" : "FAILED") + ": " + (checks - failures) + "/" + checks + " checks");
		System.exit(failures == 0 ? 0 : 1);
	}
}
