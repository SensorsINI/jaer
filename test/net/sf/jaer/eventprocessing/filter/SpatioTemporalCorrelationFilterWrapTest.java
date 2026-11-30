package net.sf.jaer.eventprocessing.filter;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SpatioTemporalCorrelationFilterWrapTest {

    private static final int DT = 25_000;

    @Test
    public void recentNeighborCorrelates() {
        assertTrue(SignedTimestampAge.isRecent(100_000, 80_000, DT));
    }

    @Test
    public void oldNeighborDoesNot() {
        assertFalse(SignedTimestampAge.isRecent(100_000, 0, DT));
    }

    @Test
    public void emptyCellDoesNotCorrelate() {
        assertFalse(SignedTimestampAge.isRecent(1, Integer.MIN_VALUE, DT));
    }

    @Test
    public void signedWrapKeepsAJustWrappedNeighbor() {
        int lastT = Integer.MAX_VALUE - 1_000;
        int ts = Integer.MIN_VALUE + 2_000;
        assertTrue(SignedTimestampAge.isRecent(ts, lastT, DT));
    }

    @Test
    public void staleMapAfterWrapDoesNotPassAsRecent() {
        int lastT = 2_000_000_000;
        int ts = 1_000;
        assertFalse(SignedTimestampAge.isRecent(ts, lastT, DT));
    }
}
