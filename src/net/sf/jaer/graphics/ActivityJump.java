package net.sf.jaer.graphics;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Jump targets on a log-relative event-rate sparkline.
 * <p>
 * A rise counts when a bin is at least {@code threshold} above the minimum of
 * the previous {@link #LOOKBACK_BINS} bins, and the bin before was not already
 * that high. The coarse landing is the start of the bin before that rise.
 * {@link #seekUs} then asks a {@link Refiner} to place the seek about
 * {@link ActivityOnset#LEAD_US} before the packet-table onset inside that bin.
 */
public final class ActivityJump {

    public static final String PREF_KEY = "AEViewer.activityJumpThreshold";
    /** Rise on the 0–1 sparkline. 0.20 is a clearly visible step. */
    public static final float THRESHOLD_DEFAULT = 0.20f;
    public static final float THRESHOLD_MIN = 0.01f;
    public static final float THRESHOLD_MAX = 1f;
    /**
     * Bins used as the quiet baseline. A step that stays high does not make
     * another jump until the baseline itself is high.
     */
    public static final int LOOKBACK_BINS = 2;
    /**
     * A Shift+J this soon after another Shift+J skips the rise just landed on.
     * Playback has usually moved past that landing, so one step back returns to it.
     */
    public static final long JUMP_BACK_REPEAT_MS = 1000L;
    /**
     * Backward search still counts a landing this close after the playhead.
     * A seek often stops a few microseconds short of the target.
     * A repeat jump must start before this slop or it finds the same landing.
     */
    static final long BACK_SLOP_US = 2_000L;

    private ActivityJump() {
    }

    /**
     * Places the seek inside a coarse rise. Return {@code coarseUs} to keep the
     * bin edge.
     */
    @FunctionalInterface
    public interface Refiner {
        long refine(int riseBin, long coarseUs);
    }

    /** One sparkline edge. {@code coarseUs} is the start of the bin before {@code riseBin}. */
    public static final class Hit {
        public final int riseBin;
        public final long coarseUs;

        public Hit(int riseBin, long coarseUs) {
            this.riseBin = riseBin;
            this.coarseUs = coarseUs;
        }
    }

    public static float clampThreshold(float t) {
        if (Float.isNaN(t) || t < THRESHOLD_MIN) {
            return THRESHOLD_MIN;
        }
        if (t > THRESHOLD_MAX) {
            return THRESHOLD_MAX;
        }
        return t;
    }

    /**
     * Log-relative level a packet must reach to count as this rise: the quiet
     * baseline (minimum of the previous {@link #LOOKBACK_BINS} bins) plus
     * {@code threshold}, clamped to 1.
     */
    public static float hotLevel(float[] rates, int riseBin, float threshold) {
        float baseline = 0f;
        if (rates != null && riseBin > 0 && riseBin <= rates.length) {
            int from = Math.max(0, riseBin - LOOKBACK_BINS);
            baseline = rates[from];
            for (int k = from + 1; k < riseBin; k++) {
                if (rates[k] < baseline) {
                    baseline = rates[k];
                }
            }
        }
        float hot = baseline + clampThreshold(threshold);
        return hot > 1f ? 1f : hot;
    }

    /**
     * @param rates log-relative bins, equal time, or null
     * @param startUs timeline origin in the same clock as playback seek
     * @param durationUs span covered by {@code rates}
     * @param fromUs current playhead
     * @param threshold minimum sparkline rise, clamped to {@link #THRESHOLD_MIN}–{@link #THRESHOLD_MAX}
     * @param forward later than {@code fromUs} when true, earlier when false
     * @return coarse landing timestamp, or null when this trace has no such rise
     */
    public static Long landingUs(float[] rates, long startUs, long durationUs, long fromUs,
            float threshold, boolean forward) {
        return landingUs(rates, startUs, durationUs, fromUs, threshold, forward, 1);
    }

    /**
     * @param backSteps earlier rises to pass when {@code forward} is false.
     *        1 is the nearest landing before {@code fromUs}. 2 skips that one,
     *        which is the rise a jump-back just landed on. If fewer rises exist,
     *        the earliest one is returned.
     */
    public static Long landingUs(float[] rates, long startUs, long durationUs, long fromUs,
            float threshold, boolean forward, int backSteps) {
        return seekUs(rates, startUs, durationUs, fromUs, threshold, forward, backSteps, null);
    }

    /**
     * Coarse rise, then {@code refiner} for the seek time. A null refiner seeks
     * to the start of the bin before the rise.
     */
    public static Long seekUs(float[] rates, long startUs, long durationUs, long fromUs,
            float threshold, boolean forward, int backSteps, Refiner refiner) {
        if (rates == null || rates.length < 2 || durationUs <= 0L) {
            return null;
        }
        if (forward) {
            return seekForward(rates, startUs, durationUs, fromUs, threshold, refiner);
        }
        return seekBackward(rates, startUs, durationUs, fromUs, threshold, backSteps, refiner);
    }

    /**
     * Nearest coarse edge. Forward: the first landing after {@code fromUs}.
     * Backward: the latest landing before {@code fromUs}.
     */
    public static Hit find(float[] rates, long startUs, long durationUs, long fromUs,
            float threshold, boolean forward) {
        if (rates == null || rates.length < 2 || durationUs <= 0L) {
            return null;
        }
        float th = clampThreshold(threshold);
        int n = rates.length;
        Hit bestBack = null;
        boolean prevHigh = false;
        for (int i = 1; i < n; i++) {
            boolean high = rise(rates, i) >= th;
            if (high && !prevHigh) {
                long landing = timeOfBin(i - 1, startUs, durationUs, n);
                if (forward) {
                    if (landing > fromUs) {
                        return new Hit(i, landing);
                    }
                } else if (landing < fromUs) {
                    bestBack = new Hit(i, landing);
                }
            }
            prevHigh = high;
        }
        return forward ? null : bestBack;
    }

    /**
     * Every coarse landing, earliest first. Empty when {@code rates} has no rise
     * at {@code threshold}. The same edges Shift+J walks one at a time.
     */
    public static List<Hit> hits(float[] rates, long startUs, long durationUs, float threshold) {
        if (rates == null || rates.length < 2 || durationUs <= 0L) {
            return List.of();
        }
        float th = clampThreshold(threshold);
        int n = rates.length;
        List<Hit> out = new ArrayList<>();
        boolean prevHigh = false;
        for (int i = 1; i < n; i++) {
            boolean high = rise(rates, i) >= th;
            if (high && !prevHigh) {
                out.add(new Hit(i, timeOfBin(i - 1, startUs, durationUs, n)));
            }
            prevHigh = high;
        }
        return Collections.unmodifiableList(out);
    }

    /** Start of bin {@code bin}, or {@code startUs + durationUs} when {@code bin} is past the last bin. */
    public static long binEdgeUs(int bin, long startUs, long durationUs, int nBins) {
        if (nBins <= 0 || durationUs <= 0L || bin <= 0) {
            return startUs;
        }
        if (bin >= nBins) {
            return startUs + durationUs;
        }
        return startUs + (bin * durationUs) / nBins;
    }

    private static Long seekForward(float[] rates, long startUs, long durationUs, long fromUs,
            float threshold, Refiner refiner) {
        Hit contain = find(rates, startUs, durationUs, fromUs + 1L, threshold, false);
        if (contain != null && contain.coarseUs <= fromUs) {
            long binEnd = binEdgeUs(contain.riseBin + 1, startUs, durationUs, rates.length);
            if (fromUs < binEnd) {
                long seek = apply(refiner, contain);
                if (seek > fromUs) {
                    return seek;
                }
            }
        }
        Hit hit = find(rates, startUs, durationUs, fromUs, threshold, true);
        if (hit == null) {
            return null;
        }
        long seek = apply(refiner, hit);
        if (seek > fromUs) {
            return seek;
        }
        Hit next = find(rates, startUs, durationUs, hit.coarseUs, threshold, true);
        if (next == null) {
            return null;
        }
        long seek2 = apply(refiner, next);
        return seek2 > fromUs ? seek2 : null;
    }

    private static Long seekBackward(float[] rates, long startUs, long durationUs, long fromUs,
            float threshold, int backSteps, Refiner refiner) {
        int steps = Math.max(1, backSteps);
        long edge = refiner == null ? fromUs : fromUs + BACK_SLOP_US;
        long cursor = edge;
        Long chosen = null;
        int guardMax = rates.length;
        for (int guard = 0; guard < guardMax && steps > 0; guard++) {
            Hit hit = find(rates, startUs, durationUs, cursor, threshold, false);
            if (hit == null || hit.coarseUs >= cursor) {
                break;
            }
            long seek = apply(refiner, hit);
            if (seek < edge) {
                chosen = seek;
                steps--;
            }
            cursor = hit.coarseUs;
        }
        return chosen;
    }

    private static long apply(Refiner refiner, Hit hit) {
        if (refiner == null) {
            return hit.coarseUs;
        }
        return refiner.refine(hit.riseBin, hit.coarseUs);
    }

    /**
     * Playhead from which a backward seek will not accept {@code landingUs} again.
     * {@link #BACK_SLOP_US} would otherwise treat that landing as still ahead.
     */
    public static long beforeLandingUs(long landingUs) {
        return landingUs - BACK_SLOP_US - 1L;
    }

    /**
     * How close another camera's landing must be to count as the same sparkline
     * rise. Half a bin, and always less than the closest distinct rise
     * (about one bin minus the onset lead).
     */
    public static long sameRiseWindowUs(long binUs, long leadUs) {
        long bin = Math.max(1L, binUs);
        long lead = leadUs > 0L ? leadUs : 0L;
        long minGap = bin - lead;
        if (minGap < 2L) {
            return 1L;
        }
        long halfBin = Math.max(1L, bin / 2L);
        return Math.min(halfBin, minGap - 1L);
    }

    /**
     * The rise before {@code nearest}, skipping landings within {@code windowUs}
     * (the same rise on another camera). {@code nextEarlier} is one backward
     * step from a playhead. Returns {@code nearest} when nothing older exists.
     */
    public static long previousDistinctUs(long nearest, long windowUs, java.util.function.LongFunction<Long> nextEarlier) {
        long window = windowUs > 0L ? windowUs : 0L;
        long cursor = nearest;
        for (int guard = 0; guard < 16; guard++) {
            Long candidate = nextEarlier.apply(beforeLandingUs(cursor));
            if (candidate == null || candidate >= cursor) {
                return nearest;
            }
            if (nearest - candidate > window) {
                return candidate;
            }
            cursor = candidate;
        }
        return nearest;
    }

    /** True when another Shift+J within {@link #JUMP_BACK_REPEAT_MS} should skip one rise. */
    public static boolean repeatJumpBack(long lastJumpBackMs) {
        if (lastJumpBackMs <= 0L) {
            return false;
        }
        long elapsed = System.currentTimeMillis() - lastJumpBackMs;
        return elapsed >= 0L && elapsed <= JUMP_BACK_REPEAT_MS;
    }

    public static String formatAt(long timeUs, long originUs) {
        double sec = (timeUs - originUs) * 1e-6;
        if (sec < 0d) {
            sec = 0d;
        }
        return String.format("Activity %.3f s", sec);
    }

    public static String noneMessage(boolean forward, float threshold) {
        String which = forward ? "No later activity increase" : "No earlier activity increase";
        return String.format("%s (sparkline rise %.2f)", which, clampThreshold(threshold));
    }

    static float rise(float[] rates, int i) {
        int from = Math.max(0, i - LOOKBACK_BINS);
        float baseline = rates[from];
        for (int k = from + 1; k < i; k++) {
            if (rates[k] < baseline) {
                baseline = rates[k];
            }
        }
        return rates[i] - baseline;
    }

    static long timeOfBin(int bin, long startUs, long durationUs, int nBins) {
        if (bin <= 0) {
            return startUs;
        }
        if (bin >= nBins) {
            bin = nBins - 1;
        }
        return startUs + (bin * durationUs) / nBins;
    }
}
