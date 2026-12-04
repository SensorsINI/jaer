package net.sf.jaer.graphics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Packet-table onset inside a coarse rise bin. 100 ms packets. The rise bin
 * starts at 10 s. Quiet is 10 Hz; activity is 100 kHz.
 */
public class ActivityOnsetTest {

    private static final long PACKET_US = 100_000L;
    private static final long RISE_START = 10_000_000L;
    private static final long RISE_END = 20_000_000L;
    private static final double LOG_MIN = 0d;
    private static final double LOG_MAX = 6d;
    private static final float HOT = 0.80f;

    @Test
    public void sustainedStepLandsOnTheFirstHotPacket() {
        int n = 200;
        long[] start = new long[n];
        long[] end = new long[n];
        long[] events = new long[n];
        for (int i = 0; i < n; i++) {
            start[i] = i * PACKET_US;
            end[i] = start[i] + PACKET_US;
            events[i] = start[i] >= 15_000_000L ? 10_000L : 1L;
        }
        Long onset = ActivityOnset.onsetUs(start, end, events, n, RISE_START, RISE_END, HOT, LOG_MIN, LOG_MAX);
        assertEquals(Long.valueOf(15_000_000L), onset);
        assertEquals(15_000_000L - ActivityOnset.LEAD_US, ActivityOnset.seekUs(onset, 0L));
    }

    @Test
    public void shortSpikeDoesNotCount() {
        int n = 200;
        long[] start = new long[n];
        long[] end = new long[n];
        long[] events = new long[n];
        for (int i = 0; i < n; i++) {
            start[i] = i * PACKET_US;
            end[i] = start[i] + PACKET_US;
            events[i] = 1L;
        }
        events[120] = 10_000L;
        assertNull(ActivityOnset.onsetUs(start, end, events, n, RISE_START, RISE_END, HOT, LOG_MIN, LOG_MAX));
    }

    @Test
    public void burstThatEndsBeforeTheRiseBinIsIgnored() {
        int n = 120;
        long[] start = new long[n];
        long[] end = new long[n];
        long[] events = new long[n];
        for (int i = 0; i < n; i++) {
            start[i] = i * PACKET_US;
            end[i] = start[i] + PACKET_US;
            events[i] = (start[i] >= 2_000_000L && start[i] < 3_000_000L) ? 10_000L : 1L;
        }
        assertNull(ActivityOnset.onsetUs(start, end, events, n, RISE_START, RISE_END, HOT, LOG_MIN, LOG_MAX));
    }

    @Test
    public void mildEarlyBurstDoesNotHideTheLaterStep() {
        int n = 200;
        long[] start = new long[n];
        long[] end = new long[n];
        long[] events = new long[n];
        for (int i = 0; i < n; i++) {
            start[i] = i * PACKET_US;
            end[i] = start[i] + PACKET_US;
            long t = start[i];
            if (t >= 16_000_000L) {
                events[i] = 10_000L;
            } else if (t >= 11_000_000L && t < 13_000_000L) {
                events[i] = 25L;
            } else {
                events[i] = 1L;
            }
        }
        Long onset = ActivityOnset.onsetUs(start, end, events, n, RISE_START, RISE_END, 0.20f, LOG_MIN, LOG_MAX);
        assertEquals(Long.valueOf(16_000_000L), onset);
    }

    @Test
    public void leadDoesNotGoBeforeTheOrigin() {
        assertEquals(0L, ActivityOnset.seekUs(50_000L, 0L));
        assertTrue(ActivityOnset.logRel(0L, PACKET_US, LOG_MIN, LOG_MAX) == 0f);
    }

    @Test
    public void countDurationLeadsByTenSlices() {
        assertEquals(20_000L, ActivityOnset.leadUs(true, 2_000));
        assertEquals(200_000L, ActivityOnset.leadUs(true, 20_000));
        assertEquals(20_000L, ActivityOnset.leadUs(true, -2_000));
        assertEquals(ActivityOnset.LEAD_US, ActivityOnset.leadUs(false, 20_000));
        assertEquals(ActivityOnset.LEAD_US, ActivityOnset.leadUs(true, 0));
        assertEquals(1_000_000L - 20_000L, ActivityOnset.seekUs(1_000_000L, 0L, 20_000L));
    }
}
