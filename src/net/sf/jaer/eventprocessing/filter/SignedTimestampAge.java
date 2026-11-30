package net.sf.jaer.eventprocessing.filter;

/**
 * Correlation age for 32-bit event timestamps.
 * <p>
 * {@code ts - lastT} is wrapping Java int arithmetic: the unsigned age when both
 * samples lie in the same 2<sup>31</sup> µs epoch. A negative age means
 * {@code lastT} is from the previous epoch or a backward jump, so it is not
 * recent. {@code Integer.MIN_VALUE} is the empty-map sentinel (also the first
 * tick after signed wrap).
 */
final class SignedTimestampAge {

    private SignedTimestampAge() {
    }

    static boolean isRecent(int ts, int lastT, int dtUs) {
        if (lastT == Integer.MIN_VALUE) {
            return false;
        }
        final int age = ts - lastT;
        return age >= 0 && age < dtUs;
    }
}
