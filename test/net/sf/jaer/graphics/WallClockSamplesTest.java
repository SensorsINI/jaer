package net.sf.jaer.graphics;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class WallClockSamplesTest {

    @Test
    public void emptyIsNull() {
        WallClockSamples s = new WallClockSamples(WallClockSamples.KEEP_NS);
        assertNull(s.ago(1_000_000_000L, 5_000_000_000L));
    }

    @Test
    public void picksNewestSampleAtLeastDelayOld() {
        WallClockSamples s = new WallClockSamples(WallClockSamples.KEEP_NS);
        s.add(10L, 1_000_000_000L);
        s.add(20L, 2_000_000_000L);
        s.add(30L, 3_000_000_000L);
        // now = 3.2s, delay = 1s → target 2.2s → sample at 2s (value 20), not 1s or 3s
        assertArrayEquals(new long[]{2_000_000_000L, 20L}, s.ago(1_000_000_000L, 3_200_000_000L));
    }

    @Test
    public void shorterHistoryUsesOldest() {
        WallClockSamples s = new WallClockSamples(WallClockSamples.KEEP_NS);
        s.add(10L, 3_000_000_000L);
        s.add(20L, 3_100_000_000L);
        assertArrayEquals(new long[]{3_000_000_000L, 10L}, s.ago(1_200_000_000L, 3_200_000_000L));
    }

    @Test
    public void dropsSamplesOlderThanKeep() {
        WallClockSamples s = new WallClockSamples(1_000_000_000L);
        s.add(10L, 0L);
        s.add(20L, 1_500_000_000L);
        assertArrayEquals(new long[]{1_500_000_000L, 20L}, s.ago(0L, 1_500_000_000L));
    }
}
