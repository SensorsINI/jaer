package nrv.usb;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Optional NRV diagnostics. Timestamp-order and timing traces are off unless
 * enabled with {@code -D} flags. Host-vs-device clock drift is {@code FINE}
 * (file log, not console), silent until a software timestamp zero, then every
 * 5 s for 3 min and once a minute after that. Disable with
 * {@code -Djaer.nrv.trace.clockDrift=false}.
 * <ul>
 * <li>{@code -Djaer.nrv.trace.timestampOrder=true} — log first non-monotonic timestamp per USB chunk</li>
 * <li>{@code -Djaer.nrv.trace.timing=true} — throttled parser / timing-resync trace (development)</li>
 * <li>{@code -Djaer.nrv.trace.timing.intervalMs=2000} — throttle interval for timing trace (default 2000)</li>
 * <li>{@code -Djaer.nrv.trace.clockDrift=false} — disable host vs device clock log</li>
 * <li>{@code -Djaer.nrv.hostTimeStretch=false} — leave USB timestamps as device µs (default stretches onto nanoTime)</li>
 * </ul>
 * A backward 22-bit reference of at least {@link #BACKWARD_REF_LOG_MIN_DROP_MS} is always
 * logged at INFO ({@code NRV backward ref}). No {@code -D} flag. Output timestamps stay clamped.
 * USB data with no reference or sub-timestamp packet for a second is a WARNING
 * ({@code NRV: no timestamp packets}), repeated at most every 5 s.
 *
 * @see https://nrv.kr/
 */
final class NRVTrace {

    private static final Logger LOG = Logger.getLogger("net.sf.jaer");

    static final boolean TIMESTAMP_ORDER_ENABLED = Boolean.getBoolean("jaer.nrv.trace.timestampOrder");
    static final boolean TIMING_ENABLED = Boolean.getBoolean("jaer.nrv.trace.timing");
    static final boolean CLOCK_DRIFT_ENABLED = !"false".equalsIgnoreCase(
            System.getProperty("jaer.nrv.trace.clockDrift", "true"));
    static final long TIMING_INTERVAL_MS = parsePositiveLong(
            System.getProperty("jaer.nrv.trace.timing.intervalMs"), 2000L);
    private static final long CLOCK_DRIFT_FAST_WINDOW_MS = 3L * 60L * 1000L;
    private static final long CLOCK_DRIFT_FAST_INTERVAL_MS = 5_000L;
    private static final long CLOCK_DRIFT_SLOW_INTERVAL_MS = 60_000L;

    /** Backward reference drops smaller than this are the +1 ms repair, not the rewind. */
    static final long BACKWARD_REF_LOG_MIN_DROP_MS = 1000L;
    private static final long BACKWARD_LOG_REPEAT_MS = 1000L;
    /** Repeat interval for the missing-timestamp-packet warning. */
    private static final long TIMESTAMP_MISSING_REPEAT_MS = 5_000L;

    private static long lastTimingLogMs;
    private static long lastClockDriftLogMs;
    private static long lastBackwardRefLogMs;
    private static long lastBackwardDropMs = Long.MIN_VALUE;
    private static int lastBackwardSensor = -1;
    private static boolean lastBackwardWrap;
    private static int suppressedBackwardRefs;
    private static long lastBackwardFullLogMs;
    private static long lastBackwardFullDropUs = Long.MIN_VALUE;
    private static int suppressedBackwardFulls;
    private static long lastForwardRefLogMs;
    private static long lastForwardJumpMs = Long.MIN_VALUE;
    private static int lastForwardSensor = -1;
    private static int suppressedForwardRefs;
    private static long lastOutputClampLogMs;
    private static int suppressedOutputClamps;
    private static long lastFullStallLogMs;
    private static long lastTimestampMissingWarnMs;

    private NRVTrace() {
    }

    static void logTimingResync(int regAddr, String reason, long originUs, long lastOutUs, int posX0) {
        if (!TIMING_ENABLED) {
            return;
        }
        LOG.info(String.format(
                "NRV timing resync: reg=0x%04X reason=%s originUs=%d lastOutUs=%d posX0=%d (ref/full cleared, column kept)",
                regAddr, reason, originUs, lastOutUs, posX0));
    }

    static void logTimingSummary(S5KRC1SParser.TimingStats stats) {
        if (!TIMING_ENABLED) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (now - lastTimingLogMs < TIMING_INTERVAL_MS) {
            return;
        }
        lastTimingLogMs = now;
        LOG.info(String.format(
                "NRV timing trace: ref=%d sub=%d frmEnd=%d col=%d events=%d | refMs=%d fullUs=%d outUs=%d posX=%d maxChunkSpanUs=%d",
                stats.refPackets, stats.subPackets, stats.frameEndPackets, stats.colPackets, stats.eventCount,
                stats.refMs0, stats.fullUs0, stats.lastOutUs, stats.posX0, stats.maxChunkSpanUs));
        stats.resetIntervalCounters();
    }

    static void onClockDriftOriginReset() {
        lastClockDriftLogMs = 0L;
    }

    /**
     * Software Zero ({@code 0}). {@code liveFullUs} is the reconstructed device time the origin was set to.
     * {@code previousHoldUs} is the monotonic watermark before this zero. A sensor-clock restart leaves
     * the hold ahead of {@code liveFullUs}; zero drops that hold. No sensor timestamp register is written.
     */
    static void logSoftwareTimestampZero(long liveFullUs, long previousHoldUs, long originUs) {
        final long releasedUs = previousHoldUs > liveFullUs ? previousHoldUs - liveFullUs : 0L;
        LOG.info(String.format(
                "NRV software timestamp zero: liveFullUs=%d previousHoldUs=%d originUs=%d"
                        + " (no hardware timestamp reset%s)",
                liveFullUs, previousHoldUs, originUs,
                releasedUs > 0L ? "; released " + releasedUs + " us hold" : ""));
    }

    /**
     * A live settings apply or {@code MODE_SELECT} start restarted the sensor clock. Output time
     * continues at {@code continuedOutUs} instead of waiting for the new clock to catch {@code previousHoldUs}.
     */
    static void logTimestampHoldReleased(long liveUs, long previousHoldUs, long continuedOutUs) {
        LOG.info(String.format(
                "NRV sensor clock restarted; released %d us timestamp hold"
                        + " (liveUs=%d, output continues at %d)",
                previousHoldUs - liveUs, liveUs, continuedOutUs));
    }

    /** Output time was held because the reconstructed device time stepped backward. FINE, at most once a second. */
    static void logOutputClamped(long rawDeviceUs, long heldDeviceUs) {
        if (!LOG.isLoggable(Level.FINE)) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (now - lastOutputClampLogMs < BACKWARD_LOG_REPEAT_MS) {
            suppressedOutputClamps++;
            return;
        }
        final int suppressed = suppressedOutputClamps;
        suppressedOutputClamps = 0;
        lastOutputClampLogMs = now;
        LOG.fine(String.format(
                "NRV output clamped: deviceUs=%d held at %d (behind %d us)%s",
                rawDeviceUs, heldDeviceUs, heldDeviceUs - rawDeviceUs,
                suppressed > 0 ? " earlierNotLogged=" + suppressed : ""));
    }

    /**
     * Events are being emitted but the reconstructed device time has not increased for at least a second.
     * FINE, at most once a second. {@code refMs} is the last 22-bit reference field, or 0 if none has arrived.
     */
    /** A new stream should warn on the first gap, not sit out the previous session's throttle. */
    static void resetTimestampPacketWarning() {
        lastTimestampMissingWarnMs = 0L;
    }

    /**
     * USB payloads are still arriving and no reference or sub-timestamp packet has been seen
     * for {@code silentMs}. WARNING, at most every {@link #TIMESTAMP_MISSING_REPEAT_MS}.
     */
    static void logTimestampPacketsMissing(long silentMs, long refMs, long fullUs) {
        final long now = System.currentTimeMillis();
        if (now - lastTimestampMissingWarnMs < TIMESTAMP_MISSING_REPEAT_MS) {
            return;
        }
        lastTimestampMissingWarnMs = now;
        LOG.warning(String.format(
                "NRV: no timestamp packets for %d ms (last refMs=%d, fullUs=%d)",
                silentMs, refMs, fullUs));
    }

    static void logFullTimestampStalled(long fullUs, long refMs, long stalledMs) {
        if (!LOG.isLoggable(Level.FINE)) {
            return;
        }
        final long now = System.currentTimeMillis();
        if (now - lastFullStallLogMs < BACKWARD_LOG_REPEAT_MS) {
            return;
        }
        lastFullStallLogMs = now;
        LOG.fine(String.format(
                "NRV full timestamp stalled %d ms: fullUs=%d refMs=%d (0x%X)",
                stalledMs, fullUs, refMs, refMs));
    }

    /**
     * Compare NRV device µs since origin to {@link System#nanoTime()} since the
     * same origin. Silent until software timestamp zero; then FINE every 5 s for
     * 3 min and once a minute after that.
     */
    static void logClockDrift(S5KRC1SParser parser) {
        if (!CLOCK_DRIFT_ENABLED || parser == null || !LOG.isLoggable(Level.FINE)) {
            return;
        }
        final long armMs = parser.getClockDriftLogArmMs();
        if (armMs <= 0) {
            return;
        }
        final long now = System.currentTimeMillis();
        final long intervalMs = (now - armMs) < CLOCK_DRIFT_FAST_WINDOW_MS
                ? CLOCK_DRIFT_FAST_INTERVAL_MS
                : CLOCK_DRIFT_SLOW_INTERVAL_MS;
        if (now - lastClockDriftLogMs < intervalMs) {
            return;
        }
        final S5KRC1SParser.ClockDrift d = parser.sampleClockDrift();
        if (d == null || d.hostElapsedUs < 500_000L) {
            return;
        }
        lastClockDriftLogMs = now;
        final double pct = d.hostElapsedUs > 0 ? 100.0 * d.driftUs / d.hostElapsedUs : 0;
        final long stretchedDriftUs = d.stretchedElapsedUs - d.hostElapsedUs;
        LOG.fine(String.format(
                "NRV clock vs host: device=%.3fs host=%.3fs drift=%+.0fms (%+.2f%%) extraMsBumps=%d (%.2f/s)"
                        + " stretch=%s scale=%.5f stretchedDrift=%+.0fms",
                d.deviceElapsedUs * 1e-6, d.hostElapsedUs * 1e-6, d.driftUs / 1000.0, pct,
                d.extraMsBumps, d.hostElapsedUs > 0 ? 1e6 * d.extraMsBumps / d.hostElapsedUs : 0,
                d.stretchEnabled ? "on" : "off", d.hostScale, stretchedDriftUs / 1000.0));
    }

    /**
     * One USB reference stepped backward by at least {@link #BACKWARD_REF_LOG_MIN_DROP_MS}.
     * {@code refWrapUs} is the cycle accumulator after this packet. A similar drop on the
     * same sensor within {@link #BACKWARD_LOG_REPEAT_MS} is counted instead of logged.
     */
    static void logBackwardRef(int sensorID, long prevRefMs, long newRefMs, long dropMs,
            boolean wrapAdded, long refWrapUs) {
        final long now = System.currentTimeMillis();
        final boolean same = sensorID == lastBackwardSensor
                && wrapAdded == lastBackwardWrap
                && Math.abs(dropMs - lastBackwardDropMs) <= 2
                && now - lastBackwardRefLogMs < BACKWARD_LOG_REPEAT_MS;
        if (same) {
            suppressedBackwardRefs++;
            return;
        }
        final int suppressed = suppressedBackwardRefs;
        suppressedBackwardRefs = 0;
        lastBackwardRefLogMs = now;
        lastBackwardDropMs = dropMs;
        lastBackwardSensor = sensorID;
        lastBackwardWrap = wrapAdded;
        LOG.info(String.format(
                "NRV backward ref: sensor=%d prevRefMs=%d (0x%X) newRefMs=%d (0x%X) dropMs=%d (%.3fs)"
                        + " wrapAdded=%s refWrapUs=%d%s",
                sensorID, prevRefMs, prevRefMs, newRefMs, newRefMs, dropMs, dropMs / 1000.0,
                wrapAdded, refWrapUs,
                suppressed > 0 ? " earlierSimilarNotLogged=" + suppressed : ""));
    }

    /**
     * Sub-timestamp packet stored a full timestamp at least 1 s behind the previous one.
     * {@code bumped} means the +1 ms repair ran and did not close the gap.
     */
    static void logBackwardFull(int sensorID, long prevFullUs, long newFullUs, long dropUs, boolean bumped) {
        final long now = System.currentTimeMillis();
        if (Math.abs(dropUs - lastBackwardFullDropUs) <= 2000L
                && now - lastBackwardFullLogMs < BACKWARD_LOG_REPEAT_MS) {
            suppressedBackwardFulls++;
            return;
        }
        final int suppressed = suppressedBackwardFulls;
        suppressedBackwardFulls = 0;
        lastBackwardFullLogMs = now;
        lastBackwardFullDropUs = dropUs;
        LOG.info(String.format(
                "NRV backward full time: sensor=%d prevFullUs=%d newFullUs=%d dropUs=%d (%.3fs) bumped=%s%s",
                sensorID, prevFullUs, newFullUs, dropUs, dropUs / 1e6, bumped,
                suppressed > 0 ? " earlierSimilarNotLogged=" + suppressed : ""));
    }

    /**
     * One USB reference stepped forward by at least {@link #BACKWARD_REF_LOG_MIN_DROP_MS}.
     * A similar jump on the same sensor within {@link #BACKWARD_LOG_REPEAT_MS} is counted.
     */
    static void logForwardRef(int sensorID, long prevRefMs, long newRefMs, long jumpMs, long refWrapUs) {
        final long now = System.currentTimeMillis();
        final boolean same = sensorID == lastForwardSensor
                && Math.abs(jumpMs - lastForwardJumpMs) <= 2
                && now - lastForwardRefLogMs < BACKWARD_LOG_REPEAT_MS;
        if (same) {
            suppressedForwardRefs++;
            return;
        }
        final int suppressed = suppressedForwardRefs;
        suppressedForwardRefs = 0;
        lastForwardRefLogMs = now;
        lastForwardJumpMs = jumpMs;
        lastForwardSensor = sensorID;
        LOG.info(String.format(
                "NRV forward ref: sensor=%d prevRefMs=%d (0x%X) newRefMs=%d (0x%X) jumpMs=%d (%.3fs) refWrapUs=%d%s",
                sensorID, prevRefMs, prevRefMs, newRefMs, newRefMs, jumpMs, jumpMs / 1000.0, refWrapUs,
                suppressed > 0 ? " earlierSimilarNotLogged=" + suppressed : ""));
    }

    /** Host +1 ms repair crossed the 22-bit mask and added one reference cycle. */
    static void logRefWrappedOnSubBump(int sensorID, long refWrapUs) {
        LOG.info(String.format(
                "NRV ref wrapped on sub bump: sensor=%d refMs=0 refWrapUs=%d",
                sensorID, refWrapUs));
    }

    static void logTimingRefSub(int sensorID, boolean sub, long refMs, int subUs, long fullUs) {
        if (!TIMING_ENABLED) {
            return;
        }
        LOG.log(Level.FINE, String.format(
                "NRV ts pkt sensor=%d %s refMs=%d subUs=%d fullUs=%d",
                sensorID, sub ? "SUB" : "REF", refMs, subUs, fullUs));
    }

    private static long parsePositiveLong(String raw, long defaultValue) {
        if (raw == null || raw.isEmpty()) {
            return defaultValue;
        }
        try {
            final long v = Long.parseLong(raw.trim());
            return v > 0 ? v : defaultValue;
        } catch (NumberFormatException e) {
            return defaultValue;
        }
    }
}
