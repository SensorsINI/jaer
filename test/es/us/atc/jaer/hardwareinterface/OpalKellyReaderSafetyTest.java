package es.us.atc.jaer.hardwareinterface;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.sf.jaer.aemonitor.AEPacketRaw;
import net.sf.jaer.hardwareinterface.usb.UsbAsyncBulkReaderLifecycle;
import org.junit.Test;

public class OpalKellyReaderSafetyTest {
    private static void setField(Object object, String name, Object value) throws Exception {
        Field field = OpalKellyFX3Monitor.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(object, value);
    }

    @Test
    public void disabledReaderDoesNotRedeliverLastPacket() throws Exception {
        OpalKellyFX3Monitor monitor = new OpalKellyFX3Monitor();
        OpalKellyFX3Monitor.AEOpalKellyReader reader = monitor.new AEOpalKellyReader();
        setField(monitor, "eventAcquisitionEnabled", true);
        ByteBuffer data = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        data.putInt(100).putInt(1);
        reader.translateEvents(data.array(), data.position());
        assertEquals(1, monitor.acquireAvailableEventsFromDriver().getNumEvents());
        setField(monitor, "eventAcquisitionEnabled", false);
        assertEquals(0, monitor.acquireAvailableEventsFromDriver().getNumEvents());
        assertEquals(0, monitor.acquireAvailableEventsFromDriver().getNumEvents());
    }

    @Test
    public void bufferIsBoundedAndOverflowMarkersAreStillProcessed() throws Exception {
        OpalKellyFX3Monitor monitor = new OpalKellyFX3Monitor();
        setField(monitor, "aeBufferSize", 1024);
        setField(monitor, "eventAcquisitionEnabled", true);
        OpalKellyFX3Monitor.AEOpalKellyReader reader = monitor.new AEOpalKellyReader();
        ByteBuffer data = ByteBuffer.allocate(1026 * 8).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < 1024; i++) {
            data.putInt(i).putInt(i);
        }
        data.putInt(-1).putInt(-1);
        data.putInt(1).putInt(2);
        reader.translateEvents(data.array(), data.position());
        AEPacketRaw packet = monitor.acquireAvailableEventsFromDriver();
        assertEquals(1024, packet.getNumEvents());
        assertEquals(1024, packet.getCapacity());
        assertTrue(monitor.overrunOccurred());
        data.clear();
        data.putInt(1).putInt(2);
        reader.translateEvents(data.array(), data.position());
        packet = monitor.acquireAvailableEventsFromDriver();
        assertFalse(monitor.overrunOccurred());
        assertEquals((int) (long) ((4294967296L + 1) / 100.8), packet.getTimestamps()[0]);
    }

    @Test
    public void fifoStatusShowsActualAndNextCaptureSizes() throws Exception {
        OpalKellyFX3Monitor monitor = new OpalKellyFX3Monitor();
        int original = monitor.getFifoSize();
        OpalKellyFX3Monitor.AEOpalKellyReader reader = monitor.new AEOpalKellyReader();
        setField(monitor, "AEReader", reader);
        setField(monitor, "eventAcquisitionEnabled", true);
        int next = original == 1024 ? 2048 : 1024;
        try {
            monitor.setFifoSize(next);
            assertEquals(original, monitor.getActiveFifoSize());
            assertEquals(next, monitor.getPendingFifoSize());
            assertEquals(UsbAsyncBulkReaderLifecycle.Phase.STORED_FOR_NEXT_START,
                    monitor.getUsbBufferConfigStatus().phase);
        } finally {
            setField(monitor, "eventAcquisitionEnabled", false);
            monitor.setFifoSize(original);
        }
    }
}
