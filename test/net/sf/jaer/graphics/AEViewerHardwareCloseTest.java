package net.sf.jaer.graphics;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import es.us.atc.jaer.hardwareinterface.OpalKellyFX3Monitor;
import net.sf.jaer.hardwareinterface.HardwareInterface;
import org.junit.Test;

public class AEViewerHardwareCloseTest {
    @Test
    public void waitsForClosingFrontPanelWrapperBeforeOpeningAnother() {
        HardwareInterface closing = new OpalKellyFX3Monitor(0);
        HardwareInterface next = new OpalKellyFX3Monitor(0);
        assertFalse(AEViewer.shouldSkipCloseWait(next, closing, false));
    }

    @Test
    public void differentNonFrontPanelInterfaceStillSkipsCloseWait() {
        HardwareInterface closing = new OpalKellyFX3Monitor(0);
        HardwareInterface next = new HardwareInterface() {
            public String getTypeName() { return "other"; }
            public void close() { }
            public void open() { }
            public boolean isOpen() { return false; }
        };
        assertTrue(AEViewer.shouldSkipCloseWait(next, closing, false));
        assertTrue(AEViewer.shouldSkipCloseWait(null, closing, true));
    }
}
