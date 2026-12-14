package es.us.atc.jaer.hardwareinterface;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.sf.jaer.aemonitor.AEPacketRaw;
import org.junit.Test;

public class OpalKellyTimestampTest {
    @Test
    public void translatesAcrossFpgaAndMicrosecondWraps() throws Exception {
        OpalKellyFX3Monitor monitor = new OpalKellyFX3Monitor();
        OpalKellyFX3Monitor.AEOpalKellyReader reader = monitor.new AEOpalKellyReader();
        Field enabled = OpalKellyFX3Monitor.class.getDeclaredField("eventAcquisitionEnabled");
        enabled.setAccessible(true);
        enabled.setBoolean(monitor, true);

        long[] timesUs = {0, 42_608_000L, 2_147_483_645L, 2_147_483_650L,
            4_294_967_295L, 4_294_967_300L, 12_884_901_885L};
        long wraps = 0;
        for (long timeUs : timesUs) {
            long ticks = timeUs * 504 / 5;
            long targetWraps = ticks >>> 32;
            ByteBuffer data = ByteBuffer.allocate((int) (targetWraps - wraps + 1) * 8)
                    .order(ByteOrder.LITTLE_ENDIAN);
            while (wraps < targetWraps) {
                data.putInt(-1).putInt(-1);
                wraps++;
            }
            data.putInt((int) ticks).putInt(123);
            reader.translateEvents(data.array(), data.position());

            AEPacketRaw packet = monitor.acquireAvailableEventsFromDriver();
            assertEquals(1, packet.getNumEvents());
            assertArrayEquals(new int[]{(int) timeUs}, Arrays.copyOf(packet.getTimestamps(), 1));
            assertEquals(123, packet.getAddresses()[0]);
        }
    }
}
