package net.sf.jaer.eventprocessing.filter;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import net.sf.jaer.eventprocessing.filter.ThresholdMeasurementEdmundChart.StepMeasurement;

public class ThresholdMeasurementEdmundChartTest {

    private static final double STEP = ThresholdMeasurementEdmundChart.STEP_LOG_E;
    private static final int GAP_US = 50_000;

    @Test
    public void fifteenPatchesStepByTenth() {
        double[] od = ThresholdMeasurementEdmundChart.opticalDensities();
        assertEquals(15, od.length);
        assertEquals(0.09, od[0], 1e-9);
        assertEquals(1.49, od[14], 1e-9);
        for (int i = 1; i < od.length; i++) {
            assertEquals(0.10, od[i] - od[i - 1], 1e-9);
        }
    }

    @Test
    public void oneStepIsNaturalLogOfTenthOpticalDensity() {
        assertEquals(0.10 * Math.log(10.0), STEP, 1e-12);
        float step = (float) STEP;
        assertEquals(0.2302585, step, 1e-5);
        assertEquals(25.8925, ThresholdMeasurementEdmundChart.percentFromLogE(step), 0.02);
        assertEquals(-20.567, ThresholdMeasurementEdmundChart.percentFromLogE(-step), 0.02);
        assertTrue(ThresholdMeasurementEdmundChart.formatLogE(step).startsWith("0.230 e-folds (25."));
        assertTrue(ThresholdMeasurementEdmundChart.formatLogE(-step).startsWith("-0.230 e-folds (-20."));
    }

    @Test
    public void thresholdIsStepDividedByEventsPerPixel() {
        assertEquals((float) STEP, ThresholdMeasurementEdmundChart.thresholdLogE(1000, 1000, true), 1e-5f);
        assertEquals((float) (STEP / 2), ThresholdMeasurementEdmundChart.thresholdLogE(2000, 1000, true), 1e-5f);
        assertEquals((float) -(STEP / 2), ThresholdMeasurementEdmundChart.thresholdLogE(2000, 1000, false), 1e-5f);
        assertTrue(Float.isNaN(ThresholdMeasurementEdmundChart.thresholdLogE(0, 1000, true)));
    }

    @Test
    public void largerPolaritySetsTheThreshold() {
        StepMeasurement m = meter();
        burst(m, true, 300, 40, 1_000);
        assertEquals(1, m.getOnEdgeCount());
        assertEquals(0, m.getOffEdgeCount());
        assertEquals((float) (STEP * 1000 / 300), m.getMedianOnLogE(), 1e-4f);
        assertTrue(m.isLastOnEdge());

        burst(m, false, 300, 40, 200_000);
        assertEquals(1, m.getOffEdgeCount());
        assertEquals((float) -(STEP * 1000 / 300), m.getMedianOffLogE(), 1e-4f);
        assertFalse(m.isLastOnEdge());
    }

    @Test
    public void equalOrWeakMajorityIsNotAnEdge() {
        StepMeasurement m = meter();
        burst(m, true, 100, 100, 1_000);
        assertEquals(0, m.edgeCount());
        assertTrue(m.getStatus().startsWith("Ignored mixed"));

        m.setMinDominance(0.7f);
        burst(m, true, 60, 40, 200_000);
        assertEquals(0, m.edgeCount());

        burst(m, true, 80, 20, 400_000);
        assertEquals(1, m.getOnEdgeCount());
    }

    @Test
    public void noiseBurstIsIgnoredAndALaterEdgeIsKept() {
        StepMeasurement m = meter();
        burst(m, true, 5, 0, 1_000);
        assertEquals(0, m.edgeCount());
        assertFalse(m.isInBurst());
        assertEquals("yellow", m.boxColorName());
        burst(m, true, 1000, 0, 200_000);
        assertEquals(1, m.getOnEdgeCount());
        assertEquals((float) STEP, m.getMedianOnLogE(), 1e-4f);
    }

    @Test
    public void gapSplitsEdgesAndAShortHoleDoesNot() {
        StepMeasurement m = meter();
        for (int i = 0; i < 500; i++) {
            m.onEvent(true, true, 1_000 + i);
        }
        for (int i = 0; i < 500; i++) {
            m.onEvent(true, true, 1_000 + 500 + 1_000 + i); // 1 ms hole, still one edge
        }
        m.onEvent(false, false, 100_000);
        assertEquals(1, m.getOnEdgeCount());
        assertEquals((float) STEP, m.getMedianOnLogE(), 1e-4f);

        burst(m, false, 1000, 0, 300_000);
        assertEquals(1, m.getOffEdgeCount());
    }

    @Test
    public void medianOfRecentOnEdges() {
        StepMeasurement m = meter();
        burst(m, true, 1000, 0, 1_000);   // θ = step
        burst(m, true, 2000, 0, 200_000); // θ = step/2
        burst(m, true, 500, 0, 400_000);  // θ = 2 step
        assertEquals(3, m.getOnEdgeCount());
        assertEquals((float) STEP, m.getMedianOnLogE(), 1e-4f);
    }

    @Test
    public void baselineRaisesTheThreshold() {
        StepMeasurement m = meter();
        m.setSubtractBaseline(true);
        m.setMinEvents(80);
        // 1 kHz noise for 400 ms. A 50 ms window holds ~50 events, under minEvents, so the box stays yellow.
        for (int t = 0; t < 400_000; t += 1_000) {
            m.onEvent(true, true, t);
        }
        assertFalse(m.isInBurst());
        assertEquals("yellow", m.boxColorName());
        // Let the noise bins age out, then a 100 ms ON edge (10 kHz).
        for (int i = 0; i < 1000; i++) {
            m.onEvent(true, true, 500_000 + i * 100);
        }
        m.onEvent(false, false, 500_000 + 1000 * 100 + GAP_US);
        assertEquals(1, m.getOnEdgeCount());
        assertTrue("noise subtraction should raise the threshold, got " + m.getMedianOnLogE(),
                m.getMedianOnLogE() > (float) (STEP * 1.02));
    }

    @Test
    public void noiseBetweenEdgesClosesTheFrozenEdgeSoTheNextOffEdgeCounts() {
        StepMeasurement m = meter();
        m.setSubtractBaseline(true);
        m.setQuietGapUs(100_000);
        m.setMinEvents(80);
        for (int t = 0; t < 400_000; t += 1_000) {
            m.onEvent(true, true, t);
        }
        assertEquals("yellow", m.boxColorName());
        for (int i = 0; i < 1000; i++) {
            m.onEvent(true, false, 500_000 + i * 20); // 20 ms OFF step
        }
        assertEquals("red", m.boxColorName());
        // 1 kHz keeps arriving, so there is never a silent quietGap.
        for (int t = 530_000; t < 900_000; t += 1_000) {
            m.onEvent(true, true, t);
        }
        assertEquals(1, m.getOffEdgeCount());
        assertFalse(m.isInBurst());
        assertEquals("yellow", m.boxColorName());
        for (int i = 0; i < 1000; i++) {
            m.onEvent(true, false, 1_000_000 + i * 20);
        }
        for (int t = 1_030_000; t < 1_400_000; t += 1_000) {
            m.onEvent(true, true, t);
        }
        assertEquals(2, m.getOffEdgeCount());
        assertEquals(0, m.getOnEdgeCount());
    }

    @Test
    public void briefReturnToNoiseDoesNotCloseOrFlipTheEdge() {
        StepMeasurement m = meter();
        m.setSubtractBaseline(true);
        m.setQuietGapUs(100_000);
        m.setMinEvents(80);
        m.setRoiPixels(1000);
        for (int t = 0; t < 400_000; t += 1_000) {
            m.onEvent(true, true, t);
        }
        for (int i = 0; i < 400; i++) {
            m.onEvent(true, false, 500_000 + i * 50); // OFF step, 20 ms
        }
        assertTrue(m.isInBurst());
        // Noise for less than a quiet gap after the step leaves the window.
        // A one-bin dip must not close, and must not record a huge flipped edge.
        for (int t = 530_000; t < 680_000; t += 1_000) {
            m.onEvent(true, true, t);
        }
        assertEquals(0, m.edgeCount());
        assertTrue(m.isInBurst());
        for (int i = 0; i < 600; i++) {
            m.onEvent(true, false, 700_000 + i * 50);
        }
        for (int t = 740_000; t < 1_200_000; t += 1_000) {
            m.onEvent(true, true, t);
        }
        assertEquals(1, m.getOffEdgeCount());
        assertEquals(0, m.getOnEdgeCount());
        assertTrue(Math.abs(m.getMedianOffLogE()) < (float) (STEP * 4));
    }

    @Test
    public void steadyNoiseBelowMinEventsStaysYellow() {
        StepMeasurement m = meter();
        m.setQuietGapUs(100_000);
        m.setMinEvents(20);
        // 3 events every 40 ms for 2 s. The running total is far above minEvents,
        // but one quiet window never is, so the box stays yellow.
        for (int t = 0; t <= 2_000_000; t += 40_000) {
            for (int i = 0; i < 3; i++) {
                m.onEvent(true, true, t + i);
            }
        }
        assertFalse(m.isInBurst());
        assertEquals(0, m.edgeCount());
        assertEquals("yellow", m.boxColorName());
        String text = m.overlay(48, 96, Float.NaN, Float.NaN);
        assertTrue(text.contains("yellow = idle"));
        assertTrue(text.contains("green = ON edge"));
        assertTrue(text.contains("red = OFF edge"));
        assertTrue(text.contains("(now yellow)"));
    }

    @Test
    public void minEventsGatesLeavingYellow() {
        StepMeasurement m = meter();
        m.setMinEvents(50);
        for (int i = 0; i < 40; i++) {
            m.onEvent(true, true, 1_000 + i);
        }
        assertEquals("yellow", m.boxColorName());
        m.setMinEvents(10);
        m.onEvent(true, true, 1_100);
        assertEquals("green", m.boxColorName());
    }

    @Test
    public void wallClockQuietReturnsToYellow() {
        StepMeasurement m = meter();
        for (int i = 0; i < 30; i++) {
            m.onEvent(true, true, 1_000 + i);
        }
        assertEquals("green", m.boxColorName());
        m.pollWallClock(System.nanoTime() + 1_000_000_000L, 50_000_000L);
        assertEquals("yellow", m.boxColorName());
        assertEquals(1, m.getOnEdgeCount());
    }

    @Test
    public void rewindDropsTheOpenBurstAndKeepsFinishedEdges() {
        StepMeasurement m = meter();
        burst(m, true, 1000, 0, 5_000_000);
        assertEquals(1, m.edgeCount());
        for (int i = 0; i < 20; i++) {
            m.onEvent(true, true, 5_200_000 + i);
        }
        assertTrue(m.isInBurst());
        m.onEvent(false, false, 5_200_000 - 2_000_000);
        assertFalse(m.isInBurst());
        assertEquals(1, m.edgeCount());
    }

    @Test
    public void biasEstimateIsPrintedBesideTheMeasurement() {
        StepMeasurement m = meter();
        float biasOn = 0.210f;
        float biasOff = -0.161f;
        String before = m.overlay(48, 96, biasOn, biasOff);
        assertTrue(before.contains("bias " + ThresholdMeasurementEdmundChart.formatLogE(biasOn)));
        assertTrue(before.contains("bias " + ThresholdMeasurementEdmundChart.formatLogE(biasOff)));
        assertFalse(before.contains("meas-bias"));

        burst(m, true, 1000, 0, 1_000);
        String after = m.overlay(48, 96, biasOn, biasOff);
        assertTrue(after.contains("ON measured " + ThresholdMeasurementEdmundChart.formatLogE((float) STEP)));
        assertTrue(after.contains("bias " + ThresholdMeasurementEdmundChart.formatLogE(biasOn)));
        assertTrue(after.contains("meas-bias"));

        String noChipEstimate = m.overlay(48, 96, Float.NaN, Float.NaN);
        assertFalse(noChipEstimate.contains("bias"));
        assertTrue(noChipEstimate.contains("ON measured"));
    }

    private static StepMeasurement meter() {
        StepMeasurement m = new StepMeasurement();
        m.setRoiPixels(1000);
        m.setQuietGapUs(GAP_US);
        m.setMinEvents(10);
        m.setMinDominance(0.5f);
        m.setSubtractBaseline(false);
        return m;
    }

    /** {@code count} events of {@code on} and {@code other} of the opposite polarity, then a closing gap. */
    private static void burst(StepMeasurement m, boolean on, int count, int other, int t0) {
        for (int i = 0; i < count; i++) {
            m.onEvent(true, on, t0 + i);
        }
        for (int i = 0; i < other; i++) {
            m.onEvent(true, !on, t0 + count + i);
        }
        m.onEvent(false, false, t0 + count + other + GAP_US + 10);
    }
}
