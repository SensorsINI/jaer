package es.us.atc.jaer.hardwareinterface;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import java.awt.Component;
import javax.swing.JCheckBox;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;
import net.sf.jaer.hardwareinterface.HardwareInterfaceException;
import org.junit.Test;

public class OKAERToolControlTest {
    @Test
    public void initialControlsShowIdleWithoutSelectedInputs() throws Exception {
        OpalKellyFX3Monitor monitor = new OpalKellyFX3Monitor();
        assertEquals(0, monitor.getInputsMask());
        assertEquals(OpalKellyFX3Monitor.OperationMode.IDLE, monitor.getOperationMode());
        assertFalse(monitor.isEventAcquisitionEnabled());
        SwingUtilities.invokeAndWait(() -> {
            OKAERToolControlPanel panel = new OKAERToolControlPanel(monitor);
            JPanel inputs = (JPanel) panel.getComponent(0);
            for (Component component : inputs.getComponents()) {
                if (component instanceof JCheckBox) {
                    assertFalse(((JCheckBox) component).isSelected());
                }
            }
            JPanel modes = (JPanel) panel.getComponent(1);
            assertTrue(((JRadioButton) modes.getComponent(0)).isSelected());
        });
    }

    @Test
    public void idleAcceptsNoInputsButActiveModesRequireInputs() throws Exception {
        OpalKellyFX3Monitor.validateModeInputs(OpalKellyFX3Monitor.OperationMode.IDLE, 0);
        OpalKellyFX3Monitor.validateModeInputs(OpalKellyFX3Monitor.OperationMode.MONITOR,
                OpalKellyFX3Monitor.PORT_A | OpalKellyFX3Monitor.PORT_B);
        OpalKellyFX3Monitor.validateModeInputs(OpalKellyFX3Monitor.OperationMode.PASS, OpalKellyFX3Monitor.PORT_C);
        assertThrows(HardwareInterfaceException.class,
                () -> OpalKellyFX3Monitor.validateModeInputs(OpalKellyFX3Monitor.OperationMode.MONITOR, 0));
        assertThrows(HardwareInterfaceException.class,
                () -> OpalKellyFX3Monitor.validateModeInputs(OpalKellyFX3Monitor.OperationMode.PASS, 0));
        assertThrows(HardwareInterfaceException.class,
                () -> OpalKellyFX3Monitor.validateModeInputs(OpalKellyFX3Monitor.OperationMode.IDLE, 8));
    }
}
