package net.sf.jaer.graphics;

import java.util.ArrayDeque;

/**
 * Short log of a playhead value against {@link System#nanoTime()}.
 * Used so {@code m} can mark where the playhead was one reaction time ago
 * in wall-clock time, including when playback is not realtime.
 */
public final class WallClockSamples {

    /** Longer than the preferences spinner maximum (2000 ms). */
    public static final long KEEP_NS = 10_000_000_000L;

    private final ArrayDeque<long[]> samples = new ArrayDeque<>();
    private final long keepNs;

    public WallClockSamples(long keepNs) {
        this.keepNs = keepNs;
    }

    public synchronized void clear() {
        samples.clear();
    }

    public synchronized void add(long value) {
        add(value, System.nanoTime());
    }

    synchronized void add(long value, long nowNanos) {
        samples.addLast(new long[]{nowNanos, value});
        trim(nowNanos);
    }

    /**
     * Newest sample at least {@code delayNs} old, or the oldest sample when
     * the log is shorter than the delay. Null when empty.
     * {@code [0]} is the sample's nanoTime, {@code [1]} is the value.
     */
    public synchronized long[] ago(long delayNs) {
        return ago(delayNs, System.nanoTime());
    }

    synchronized long[] ago(long delayNs, long nowNanos) {
        if (samples.isEmpty()) {
            return null;
        }
        long delay = delayNs < 0 ? 0 : delayNs;
        long target = nowNanos - delay;
        long[] oldest = null;
        long[] chosen = null;
        for (long[] s : samples) {
            if (oldest == null) {
                oldest = s;
            }
            if (s[0] <= target) {
                chosen = s;
            }
        }
        long[] hit = chosen != null ? chosen : oldest;
        return new long[]{hit[0], hit[1]};
    }

    private void trim(long nowNanos) {
        long cutoff = nowNanos - keepNs;
        while (!samples.isEmpty() && samples.peekFirst()[0] < cutoff) {
            samples.removeFirst();
        }
    }
}
