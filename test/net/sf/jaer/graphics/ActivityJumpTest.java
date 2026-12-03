package net.sf.jaer.graphics;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.util.List;
import org.junit.Test;

/**
 * Sparkline rises used by Shift+J / Shift+K. Landing is the bin before the rise.
 */
public class ActivityJumpTest {

    private static final long START = 1_000_000L;
    private static final int N = 32;
    private static final long DUR = 32_000_000L;

    @Test
    public void hitsListsEveryRiseInOrder() {
        float[] rates = flat(0.1f);
        rates[10] = 0.9f;
        rates[20] = 0.9f;
        List<ActivityJump.Hit> hits = ActivityJump.hits(rates, START, DUR, 0.20f);
        assertEquals(2, hits.size());
        assertEquals(START + 9L * DUR / N, hits.get(0).coarseUs);
        assertEquals(START + 19L * DUR / N, hits.get(1).coarseUs);
        assertEquals(10, hits.get(0).riseBin);
    }

    @Test
    public void stepLandsOnTheBinBeforeTheRise() {
        float[] rates = flat(0.1f);
        rates[10] = 0.9f;
        Long t = ActivityJump.landingUs(rates, START, DUR, START, 0.20f, true);
        assertEquals(Long.valueOf(START + 9L * DUR / N), t);
    }

    @Test
    public void forwardFromTheLandingSkipsThatRise() {
        float[] rates = flat(0.1f);
        rates[10] = 0.9f;
        rates[20] = 0.9f;
        long first = ActivityJump.landingUs(rates, START, DUR, START, 0.20f, true);
        Long second = ActivityJump.landingUs(rates, START, DUR, first, 0.20f, true);
        assertEquals(Long.valueOf(START + 19L * DUR / N), second);
        // A few microseconds short of the landing is not there yet.
        Long again = ActivityJump.landingUs(rates, START, DUR, first - 50L, 0.20f, true);
        assertEquals(Long.valueOf(first), again);
    }

    @Test
    public void secondJumpBackSkipsTheRiseJustReached() {
        float[] rates = flat(0.1f);
        rates[10] = 0.9f;
        rates[20] = 0.9f;
        long afterSecond = START + 20L * DUR / N;
        Long one = ActivityJump.landingUs(rates, START, DUR, afterSecond, 0.20f, false);
        Long two = ActivityJump.landingUs(rates, START, DUR, afterSecond, 0.20f, false, 2);
        assertEquals(Long.valueOf(START + 19L * DUR / N), one);
        assertEquals(Long.valueOf(START + 9L * DUR / N), two);
    }

    @Test
    public void secondJumpBackStaysOnTheOnlyRise() {
        float[] rates = flat(0.1f);
        rates[10] = 0.9f;
        long after = START + 10L * DUR / N;
        Long two = ActivityJump.landingUs(rates, START, DUR, after, 0.20f, false, 2);
        assertEquals(Long.valueOf(START + 9L * DUR / N), two);
    }

    @Test
    public void previousFromAfterTheRiseReturnsTheSameLanding() {
        float[] rates = flat(0.1f);
        rates[10] = 0.9f;
        long after = START + 10L * DUR / N;
        Long t = ActivityJump.landingUs(rates, START, DUR, after, 0.20f, false);
        assertEquals(Long.valueOf(START + 9L * DUR / N), t);
    }

    @Test
    public void smallWiggleIsIgnored() {
        float[] rates = flat(0.2f);
        rates[8] = 0.3f;
        assertNull(ActivityJump.landingUs(rates, START, DUR, START, 0.20f, true));
    }

    @Test
    public void plateauIsOneJump() {
        float[] rates = flat(0f);
        for (int i = 10; i <= 14; i++) {
            rates[i] = 1f;
        }
        Long first = ActivityJump.landingUs(rates, START, DUR, START, 0.20f, true);
        assertEquals(Long.valueOf(START + 9L * DUR / N), first);
        assertNull(ActivityJump.landingUs(rates, START, DUR, first, 0.20f, true));
    }

    @Test
    public void noTrace() {
        assertNull(ActivityJump.landingUs(null, START, DUR, START, 0.20f, true));
        assertNull(ActivityJump.landingUs(flat(0.5f), START, 0L, START, 0.20f, true));
    }

    @Test
    public void refinerPlacesTheSeekInsideTheRiseBin() {
        float[] rates = flat(0.1f);
        rates[10] = 0.9f;
        long coarse = START + 9L * DUR / N;
        long onset = START + 10L * DUR / N + 500_000L;
        Long forward = ActivityJump.seekUs(rates, START, DUR, START, 0.20f, true, 1,
                (bin, c) -> {
                    assertEquals(10, bin);
                    assertEquals(coarse, c);
                    return onset;
                });
        assertEquals(Long.valueOf(onset), forward);
        Long back = ActivityJump.seekUs(rates, START, DUR, onset + 5_000_000L, 0.20f, false, 1,
                (bin, c) -> onset);
        assertEquals(Long.valueOf(onset), back);
    }

    @Test
    public void slopKeepsTheRefinedLandingUntilTheCursorStepsBeforeIt() {
        float[] rates = flat(0.1f);
        rates[10] = 0.9f;
        rates[20] = 0.9f;
        long onset = START + 20L * DUR / N + 400_000L;
        long earlier = START + 10L * DUR / N + 400_000L;
        ActivityJump.Refiner refiner = (bin, coarse) -> bin >= 20 ? onset : earlier;
        Long same = ActivityJump.seekUs(rates, START, DUR, onset, 0.20f, false, 1, refiner);
        assertEquals(Long.valueOf(onset), same);
        Long prev = ActivityJump.seekUs(rates, START, DUR, ActivityJump.beforeLandingUs(onset), 0.20f, false, 1, refiner);
        assertEquals(Long.valueOf(earlier), prev);
    }

    @Test
    public void repeatSkipsAnotherCameraOfTheSameRise() {
        long nearest = 10_000_000L;
        long otherCamera = nearest - 200_000L;
        long previous = nearest - 20_000_000L;
        long window = ActivityJump.sameRiseWindowUs(10_000_000L, 168_000L);
        long got = ActivityJump.previousDistinctUs(nearest, window, from -> {
            if (from > otherCamera) {
                return otherCamera;
            }
            if (from > previous) {
                return previous;
            }
            return null;
        });
        assertEquals(previous, got);
    }

    @Test
    public void repeatStaysOnTheOnlyRise() {
        long nearest = 10_000_000L;
        long got = ActivityJump.previousDistinctUs(nearest, 500_000L, from -> null);
        assertEquals(nearest, got);
    }

    @Test
    public void forwardFromInsideTheQuietBinUsesTheRefinedOnset() {
        float[] rates = flat(0.1f);
        rates[10] = 0.9f;
        long coarse = START + 9L * DUR / N;
        long onset = coarse + DUR / N + 400_000L;
        // Playhead is already past the coarse bin edge, still before the onset.
        Long t = ActivityJump.seekUs(rates, START, DUR, coarse + 50_000L, 0.20f, true, 1,
                (bin, c) -> onset);
        assertEquals(Long.valueOf(onset), t);
    }

    private static float[] flat(float v) {
        float[] rates = new float[N];
        for (int i = 0; i < N; i++) {
            rates[i] = v;
        }
        return rates;
    }
}
