package nrv.chip;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** NRV qualifies timestamp resolution only at 100, 300, 1000, and 2000 FPS. */
public class NRVTimestampResolutionTest {

    @Test
    public void snapsIntermediateRatesToQualifiedSteps() {
        assertEquals(100, NRVConfig.snapTimestampFps(100));
        assertEquals(300, NRVConfig.snapTimestampFps(600));
        assertEquals(1000, NRVConfig.snapTimestampFps(1500));
        assertEquals(2000, NRVConfig.snapTimestampFps(1600));
        assertEquals(0x0B, NRVConfig.timestampSubForFps(100));
        assertEquals(0x21, NRVConfig.timestampSubForFps(300));
        assertEquals(0x7D, NRVConfig.timestampSubForFps(1000));
        assertEquals(0x7D, NRVConfig.timestampSubForFps(2000));
        assertEquals(0x21, NRVConfig.nearestQualifiedTimestampSub(0x42));
        assertEquals(0x7D, NRVConfig.timestampSubForScanRateHz(2000));
        assertEquals(300, NRVConfig.fpsForTimestampSub(0x42, 0));
        assertEquals(2000, NRVConfig.fpsForTimestampSub(0x7D, 2000));
        assertEquals(1000, NRVConfig.fpsForTimestampSub(0x7D, 300));
    }

    @Test
    public void qualifiedSubBytesAreOnlyTheFactorySteps() {
        assertTrue(isQualified(0x0B));
        assertTrue(isQualified(0x21));
        assertTrue(isQualified(0x7D));
        assertFalse(isQualified(0x42));
        assertFalse(isQualified(0x79));
    }

    private static boolean isQualified(int sub) {
        return NRVConfig.nearestQualifiedTimestampSub(sub) == sub;
    }
}
