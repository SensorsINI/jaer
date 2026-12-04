package net.sf.jaer.graphics;

/**
 * Packet-table onset inside one coarse sparkline rise.
 * <p>
 * Packets are file order, times on the sparkline clock. A window is hot when
 * its event rate, mapped with the file's log-relative scale, reaches
 * {@code hotLevel} and covers at least half of {@link #SUSTAIN_US}. The onset
 * is the first packet that is itself hot and whose following
 * {@link #SUSTAIN_US} stays hot, so one noisy packet does not count. Windows
 * that end before the rise bin are ignored.
 * <p>
 * {@code hotLevel} is only the floor (quiet baseline plus the sparkline
 * threshold). On a long file that floor is ordinary packet noise, and the
 * rise bin is many minutes wide. The onset is where the rate reaches
 * {@link #RISE_FRACTION} of the way from that floor to the strongest sustained
 * rate inside the rise bin.
 */
public final class ActivityOnset {

    /** Seek this far before the onset in ConstantCount and AreaEventCount. */
    public static final long LEAD_US = 100_000L;
    /** CountDuration lands this many slices before the onset. */
    public static final int COUNT_DURATION_LEAD_SLICES = 10;
    /** Rate must stay up about this long. One noisy packet does not. */
    public static final long SUSTAIN_US = 400_000L;
    /**
     * Fraction of the gap from the floor to the peak sustained rate. 0.7 sits
     * on the step that made the coarse bin rise, above background packets.
     */
    public static final float RISE_FRACTION = 0.7f;
    /** Slice width when scanning inside a long packet. */
    public static final long FINE_US = 100_000L;
    /** Same floor as the AEDAT-4 sparkline, so a quiet bin stays at 0. */
    public static final double LOG_FLOOR_HZ = 1.0;

    private ActivityOnset() {
    }

    /** Onset inside a rise bin, plus the peak and level that selected it. */
    public static final class Match {
        public final long timeUs;
        public final float peak;
        public final float level;

        Match(long timeUs, float peak, float level) {
            this.timeUs = timeUs;
            this.peak = peak;
            this.level = level;
        }
    }

    /**
     * @param startUs packet start, same clock as the sparkline
     * @param endUs packet end
     * @param events event counts
     * @param n packets in those arrays
     * @param riseStartUs start of the coarse rise bin
     * @param riseEndUs end of the coarse rise bin
     * @param hotLevel log-relative level from {@link ActivityJump#hotLevel}
     * @param logMin sparkline log10 floor
     * @param logMax sparkline log10 ceiling
     * @return packet time where the rise starts, or null
     */
    public static Long onsetUs(long[] startUs, long[] endUs, long[] events, int n,
            long riseStartUs, long riseEndUs, float hotLevel, double logMin, double logMax) {
        Match match = match(startUs, endUs, events, n, riseStartUs, riseEndUs, hotLevel, logMin, logMax);
        return match == null ? null : match.timeUs;
    }

    public static Match match(long[] startUs, long[] endUs, long[] events, int n,
            long riseStartUs, long riseEndUs, float hotLevel, double logMin, double logMax) {
        if (startUs == null || endUs == null || events == null || n <= 0 || riseEndUs <= riseStartUs
                || !(logMax > logMin)) {
            return null;
        }
        int limit = Math.min(n, startUs.length);
        limit = Math.min(limit, Math.min(endUs.length, events.length));
        float peak = 0f;
        for (int left = 0; left < limit; left++) {
            long t0 = startUs[left];
            if (t0 < riseStartUs) {
                continue;
            }
            if (t0 >= riseEndUs) {
                break;
            }
            float sustained = sustainLogRel(startUs, endUs, events, limit, left, logMin, logMax);
            if (sustained > peak) {
                peak = sustained;
            }
        }
        float level = hotLevel;
        if (peak > hotLevel) {
            level = hotLevel + RISE_FRACTION * (peak - hotLevel);
        }
        for (int left = 0; left < limit; left++) {
            long t0 = startUs[left];
            if (t0 >= riseEndUs) {
                break;
            }
            long selfSpan = endUs[left] - t0;
            if (selfSpan <= 0L) {
                continue;
            }
            if (logRel(events[left], selfSpan, logMin, logMax) < level) {
                continue;
            }
            long t1 = t0 + SUSTAIN_US;
            if (t1 <= riseStartUs) {
                continue;
            }
            float sustained = sustainLogRel(startUs, endUs, events, limit, left, logMin, logMax);
            if (sustained >= level) {
                return new Match(t0, peak, level);
            }
        }
        return null;
    }

    /** Log-relative rate over {@link #SUSTAIN_US} starting at packet {@code left}, or 0 when the window is too short. */
    private static float sustainLogRel(long[] startUs, long[] endUs, long[] events, int limit, int left,
            double logMin, double logMax) {
        long t0 = startUs[left];
        long t1 = t0 + SUSTAIN_US;
        long ev = 0L;
        long coveredEnd = t0;
        for (int k = left; k < limit && startUs[k] < t1; k++) {
            long span = endUs[k] - startUs[k];
            if (span <= 0L || events[k] <= 0L) {
                continue;
            }
            long a = Math.max(startUs[k], t0);
            long b = Math.min(endUs[k], t1);
            if (b <= a) {
                continue;
            }
            ev += events[k] * (b - a) / span;
            if (b > coveredEnd) {
                coveredEnd = b;
            }
        }
        long dt = coveredEnd - t0;
        if (dt < SUSTAIN_US / 2L) {
            return 0f;
        }
        return logRel(ev, dt, logMin, logMax);
    }

    /** Log-relative rate on the sparkline's 0–1 scale. */
    public static float logRel(long events, long spanUs, double logMin, double logMax) {
        if (events <= 0L || spanUs <= 0L || !(logMax > logMin)) {
            return 0f;
        }
        double hz = events / (spanUs * 1e-6);
        double v = (Math.log10(Math.max(hz, LOG_FLOOR_HZ)) - logMin) / (logMax - logMin);
        if (v < 0d) {
            return 0f;
        }
        if (v > 1d) {
            return 1f;
        }
        return (float) v;
    }

    /**
     * Lead before the onset. CountDuration uses {@link #COUNT_DURATION_LEAD_SLICES}
     * times the slice. ConstantCount and AreaEventCount use {@link #LEAD_US}.
     *
     * @param countDuration true for CountDuration ({@code FixedTimeSlice})
     * @param timesliceUs current slice; sign is ignored
     */
    public static long leadUs(boolean countDuration, int timesliceUs) {
        if (countDuration) {
            long slice = Math.abs((long) timesliceUs);
            if (slice > 0L) {
                return COUNT_DURATION_LEAD_SLICES * slice;
            }
        }
        return LEAD_US;
    }

    /** Onset minus {@link #LEAD_US}, not before {@code originUs}. */
    public static long seekUs(long onsetUs, long originUs) {
        return seekUs(onsetUs, originUs, LEAD_US);
    }

    /** Onset minus {@code leadUs}, not before {@code originUs}. A non-positive lead uses {@link #LEAD_US}. */
    public static long seekUs(long onsetUs, long originUs, long leadUs) {
        long lead = leadUs > 0L ? leadUs : LEAD_US;
        long t = onsetUs - lead;
        return t < originUs ? originUs : t;
    }
}
