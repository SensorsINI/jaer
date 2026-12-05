package nrv.usb;

import java.util.logging.Logger;
import net.sf.jaer.hardwareinterface.DeviceTimestampDrift;

/**
 * Decodes S5KRC1S AER USB packets into jAER raw addresses and timestamps.
 * Port of PacketParser::S5KRC1SDataProcess and AnalyzeData from the NRV SDK.
 *
 * <p>NRV timestamps are absolute device time: a 22-bit reference count plus a
 * 10-bit sub-count. Unlike DAVIS (15-bit timestamps plus explicit wrap events in
 * the USB stream), NRV time must be assembled in software. Internal math uses
 * {@code long} because {@code ref * 1000} overflows signed 32-bit int above ~35
 * minutes at the nominal scale, and the 22-bit reference rolls over about every
 * 70 minutes when one count is 1003 µs.
 *
 * <p>jAER output timestamps are {@code int} microseconds relative to {@link #timestampOriginUs},
 * starting at 0. When relative time exceeds {@link Integer#MAX_VALUE} (~2147 s), output wraps
 * through {@link Integer#MIN_VALUE} and continues (DAVIS/DVX big-wrap convention).
 *
 * <p>CX3 prototypes run the reconstructed device clock ~6% fast vs the PC. USB decode still
 * uses the SDK formula {@code ref_ms * 1000 + sub}; {@link #toOutputTimestamp} then stretches
 * that device µs onto {@link System#nanoTime()} so live packets and AEDAT-4 recordings share
 * host time with OpenCV. Disable with {@code -Djaer.nrv.hostTimeStretch=false} or the Timing
 * checkbox. A stored {@code deviceUsPerHostUs} for the NRV model replaces that live stretch.
 * The factory factor is 1 until a measurement is stored.
 *
 * <p>Reference/sub timestamp packets are normal packets (P=0). Group event packets
 * (P=1) can also have {@code pkt[0] & 0x7C == 0x08} when the group-2 row offset is 2;
 * they must not be parsed as timestamps (see NRV FileStream timestamp detection).
 *
 * <p>Hardware timestamp cadence is controlled by I2C registers
 * {@code TSTAMP_SUB_UNIT_VAL} (0x32B1:32B2) and {@code TSTAMP_REF_UNIT_VAL} (0x32B3:32B4).
 * One reference count is 1003.189 µs of host time at {@code SUB=0x7D} and {@code REF=0x03E7}
 * (FX20 Delta10, 2026-12-04). Other values change the count length as
 * {@code (SUB+1)/126 × REF/999}. The parser scales the SDK {@code ref×1000+sub}
 * reconstruction by that factor and by {@link #HOST_TICK_NUM}/{@link #HOST_TICK_DEN}.
 * Lower SUB also inserts sub-timestamp packets more often.
 *
 * @see https://nrv.kr/
 */
public class S5KRC1SParser {

    public static final int WIDTH = 960;
    public static final int HEIGHT = 720;
    public static final int DEFAULT_SKIP_PERIOD_MS = 10;
    /** 22-bit reference timestamp field. One count is 1003.189 µs at the nominal SUB/REF below. */
    private static final long REF_MS_MASK = 0x3FFFFFL;
    /**
     * {@code TSTAMP_SUB} where the SUB/REF scale is 1 (qualified 2000 FPS step).
     * {@code TSTAMP_REF} at that point is {@link #TIMESTAMP_NOMINAL_REF}.
     */
    private static final int TIMESTAMP_NOMINAL_SUB = 0x7D;
    private static final int TIMESTAMP_NOMINAL_REF = 999;
    /** Denominator of {@code (SUB+1) × REF / ((0x7D+1) × 999)}. */
    private static final long TIMESTAMP_SCALE_DENOM =
            (TIMESTAMP_NOMINAL_SUB + 1L) * TIMESTAMP_NOMINAL_REF;
    /**
     * Host-time length of one nominal reference count, as a reduced fraction of 1000 µs.
     * FX20 Delta10, {@code Delta10.txt}, 2026-12-04: after the SUB/REF scale, a 590 s fit of
     * unstretched device time against {@code System.nanoTime()} was {@code device = 0.99682074 × host}
     * (SE 0.6 ppm, no extra-ms bumps). {@code 5015947/5000000 = 1/0.99682074}.
     */
    private static final long HOST_TICK_NUM = 5_015_947L;
    private static final long HOST_TICK_DEN = 5_000_000L;
    /** Full span of signed {@code int} timestamps in microseconds (~4295 s). */
    private static final long OUTPUT_INT_US_SPAN = (long) Integer.MAX_VALUE - (long) Integer.MIN_VALUE + 1L;
    private static final int SENSOR_COUNT = 2;

    /** Per-interval USB packet counters (development trace). */
    public static final class TimingStats {
        int refPackets;
        int subPackets;
        int frameEndPackets;
        int colPackets;
        int eventCount;
        long refMs0;
        long fullUs0;
        long lastOutUs;
        int posX0;
        int maxChunkSpanUs;

        void resetIntervalCounters() {
            refPackets = 0;
            subPackets = 0;
            frameEndPackets = 0;
            colPackets = 0;
            eventCount = 0;
            maxChunkSpanUs = 0;
        }

        void noteChunkSpanUs(int spanUs) {
            if (spanUs > maxChunkSpanUs) {
                maxChunkSpanUs = spanUs;
            }
        }
    }

    private final TimingStats timingStats = new TimingStats();

    private final long[] refTimeStampMs = new long[SENSOR_COUNT];
    private final long[] refWrapUs = new long[SENSOR_COUNT];
    private final long[] fullTimeStampUs = new long[SENSOR_COUNT];
    private final int[] posX = new int[SENSOR_COUNT];
    private long frameStartTimeMs = 0;
    private int skipPeriodMs = DEFAULT_SKIP_PERIOD_MS;
    private boolean mirrorFlag = false;
    private boolean droppedEventsBeforeColumnAddress;
    /** Combined {@code TSTAMP_REF_UNIT_VAL} (0x32B3:32B4). Nominal {@code 0x03E7}. */
    private int tstampRefUnitVal = TIMESTAMP_NOMINAL_REF;
    /** Combined {@code TSTAMP_SUB_UNIT_VAL} (0x32B1:32B2). Nominal {@code 0x7D}. */
    private int tstampSubUnitVal = TIMESTAMP_NOMINAL_SUB;
    /** Raw reference count that produced {@link #fullTimeStampUs}, or {@code -1} if none. */
    private final long[] fullRefCount = new long[SENSOR_COUNT];
    /**
     * Absolute device time (µs) subtracted from output; jAER time 0 = this value.
     * Negative after a sensor-clock restart that keeps output continuous, so unset is
     * {@link #timestampOriginSet}, not {@code timestampOriginUs < 0}.
     */
    private long timestampOriginUs = -1;
    private boolean timestampOriginSet;
    /** Last emitted device-domain absolute timestamp (µs), for monotonic device time. */
    private long lastDeviceAbsoluteUs = -1;
    /** Latest reconstructed device time (µs) from a sub-timestamp packet, before the output clamp. */
    private long lastReconstructedUs = -1;
    /**
     * {@link System#nanoTime()} deadline for accepting a sensor-clock restart after a live
     * settings apply or a {@code MODE_SELECT} start. {@code -1} when no restart is expected.
     * A restart of a few seconds is not a 22-bit wrap, so the output hold would otherwise
     * keep event time at the pre-restart value until that clock caught up.
     */
    private long releaseHoldUntilNanos = -1;
    /** {@link System#nanoTime()} when {@link #lastDeviceAbsoluteUs} last increased. */
    private long lastDeviceAdvanceNanos = -1;
    /** {@link System#nanoTime()} of the last reference or sub-timestamp packet; {@code -1} until one arrives. */
    private long lastTimestampPacketNanos = -1;
    /** {@link System#nanoTime()} of the first USB payload after {@link #reset()}; {@code -1} until then. */
    private long firstUsbPayloadNanos = -1;
    /** Last emitted host-stretched relative µs (before signed-int wrap). */
    private long lastStretchedRelUs = -1;
    /** {@link System#nanoTime()} when {@link #timestampOriginUs} was set. */
    private long hostOriginNanos = -1;
    /** Software +1 ms corrections in {@link #applySubTimestamp} since last origin. */
    private long extraMsBumps;
    /** Count of signed 32-bit output timestamp big-wraps since {@link #reset()}. */
    private int bigWrapCount;
    /** Map device µs onto host nanoTime at USB decode (CX3 prototype clock). */
    private boolean hostTimeStretchEnabled = defaultHostTimeStretchEnabled();
    private final DeviceTimestampDrift.Correction timestampDrift =
            new DeviceTimestampDrift.Correction(DeviceTimestampDrift.Model.NRV);
    /** {@code deviceElapsed / hostElapsed}; 1.0 until warmup or stretch is off. */
    private double hostScale = 1.0;
    private boolean hostScaleReady;
    private long lastScaleUpdateNanos = -1;
    /** Wall time when {@link #resetTimestampOrigin()} armed clock-drift FINE logs; {@code -1} until then. */
    private long clockDriftLogArmMs = -1;

    /** USB data with no reference or sub-timestamp packet for this long raises a throttled warning. */
    private static final long TIMESTAMP_PACKET_GAP_WARN_MS = 1000L;
    /** How long after a live settings apply or {@code MODE_SELECT=1} a backward sensor clock may replace the output hold. */
    private static final long SETTINGS_HOLD_RELEASE_WINDOW_NS = 2_000_000_000L;
    /** Drops smaller than this are timestamp jitter, not a settings-triggered clock restart. */
    private static final long SETTINGS_HOLD_RELEASE_MIN_DROP_US = 1_000_000L;
    private static final long HOST_SCALE_WARMUP_US = 500_000L;
    private static final double HOST_SCALE_MIN = 0.90;
    private static final double HOST_SCALE_MAX = 1.20;
    private static final double HOST_SCALE_EMA_TAU_S = 2.0;

    /** Host vs device elapsed time since the current jAER origin. */
    static final class ClockDrift {
        final long deviceElapsedUs;
        final long hostElapsedUs;
        final long driftUs;
        final long extraMsBumps;
        final double hostScale;
        final long stretchedElapsedUs;
        final boolean stretchEnabled;

        ClockDrift(long deviceElapsedUs, long hostElapsedUs, long extraMsBumps,
                double hostScale, long stretchedElapsedUs, boolean stretchEnabled) {
            this.deviceElapsedUs = deviceElapsedUs;
            this.hostElapsedUs = hostElapsedUs;
            this.driftUs = deviceElapsedUs - hostElapsedUs;
            this.extraMsBumps = extraMsBumps;
            this.hostScale = hostScale;
            this.stretchedElapsedUs = stretchedElapsedUs;
            this.stretchEnabled = stretchEnabled;
        }
    }

    public static boolean defaultHostTimeStretchEnabled() {
        return !"false".equalsIgnoreCase(System.getProperty("jaer.nrv.hostTimeStretch", "true"));
    }

    public S5KRC1SParser() {
        reset();
    }

    /**
     * Clears reference/full timestamp state after a live timing-register write.
     * Keeps column position and jAER session origin so the next USB ref/sub packets re-base event time.
     */
    public synchronized void resyncTimingState(int regAddr, String reason) {
        final long savedOrigin = timestampOriginUs;
        final long savedLastOut = lastDeviceAbsoluteUs;
        final int savedPosX0 = posX[0];
        for (int i = 0; i < SENSOR_COUNT; i++) {
            refTimeStampMs[i] = 0;
            refWrapUs[i] = 0;
            fullTimeStampUs[i] = 0;
            fullRefCount[i] = -1;
        }
        frameStartTimeMs = 0;
        NRVTrace.logTimingResync(regAddr, reason, savedOrigin, savedLastOut, savedPosX0);
    }

    TimingStats getTimingStats() {
        return timingStats;
    }

    void noteChunkTimestampSpanUs(int spanUs) {
        timingStats.noteChunkSpanUs(spanUs);
    }

    /** Clears all parser state (stream restart). */
    public synchronized void reset() {
        for (int i = 0; i < SENSOR_COUNT; i++) {
            refTimeStampMs[i] = 0;
            refWrapUs[i] = 0;
            fullTimeStampUs[i] = 0;
            fullRefCount[i] = -1;
            posX[i] = -1;
        }
        frameStartTimeMs = 0;
        skipPeriodMs = DEFAULT_SKIP_PERIOD_MS;
        mirrorFlag = false;
        droppedEventsBeforeColumnAddress = false;
        timestampOriginUs = -1;
        timestampOriginSet = false;
        lastDeviceAbsoluteUs = -1;
        lastReconstructedUs = -1;
        releaseHoldUntilNanos = -1;
        lastDeviceAdvanceNanos = -1;
        lastTimestampPacketNanos = -1;
        firstUsbPayloadNanos = -1;
        lastStretchedRelUs = -1;
        NRVTrace.resetTimestampPacketWarning();
        hostOriginNanos = -1;
        extraMsBumps = 0;
        bigWrapCount = 0;
        hostScale = 1.0;
        hostScaleReady = false;
        lastScaleUpdateNanos = -1;
        clockDriftLogArmMs = -1;
    }

    /** Signed 32-bit output wraps since the last {@link #reset()}. */
    public int getBigWrapCount() {
        return bigWrapCount;
    }

    /**
     * Re-zero jAER output timestamps at the reconstructed device time without clearing
     * column position or reference-timestamp tracking. Used when the user presses '0'.
     * NRV CX3/FX20 firmware exposes no DAVIS-style hardware timestamp-reset command.
     * <p>A settings reload can restart the sensor clock near 0 while {@link #lastDeviceAbsoluteUs}
     * still holds the pre-restart time. Output stays at that hold until the new clock catches it.
     * Zero anchors to {@link #lastReconstructedUs} and drops the hold, including a stale second-sensor
     * copy that {@link #syncFullTimestampToOtherSensors} never pulls downward.
     */
    public synchronized void resetTimestampOrigin() {
        final long previousHoldUs = lastDeviceAbsoluteUs;
        final long oldOriginUs = timestampOriginUs;
        long anchorUs = lastReconstructedUs;
        if (anchorUs < 0) {
            anchorUs = previousHoldUs;
        }
        if (anchorUs < 0) {
            anchorUs = Math.max(fullTimeStampUs[0], fullTimeStampUs[1]);
        }
        NRVTrace.logSoftwareTimestampZero(anchorUs, previousHoldUs, oldOriginUs);
        timestampOriginUs = anchorUs;
        timestampOriginSet = true;
        lastDeviceAbsoluteUs = anchorUs;
        lastStretchedRelUs = 0;
        lastDeviceAdvanceNanos = System.nanoTime();
        for (int i = 0; i < SENSOR_COUNT; i++) {
            if (fullTimeStampUs[i] > anchorUs) {
                fullTimeStampUs[i] = anchorUs;
            }
        }
        markHostOrigin();
        clockDriftLogArmMs = System.currentTimeMillis();
        NRVTrace.onClockDriftOriginReset();
    }

    /**
     * A live settings apply or {@code MODE_SELECT=1} can restart the sensor timestamp counter near 0.
     * For the next {@link #SETTINGS_HOLD_RELEASE_WINDOW_NS}, a reconstructed time at least
     * {@link #SETTINGS_HOLD_RELEASE_MIN_DROP_US} behind the output hold replaces that hold
     * and keeps jAER output time continuous. Column position and reference wrap state stay.
     */
    public synchronized void releaseTimestampHoldAfterSettings() {
        releaseHoldUntilNanos = System.nanoTime() + SETTINGS_HOLD_RELEASE_WINDOW_NS;
    }

    /** {@code -1} until {@link #resetTimestampOrigin()} (press {@code 0} or mux record). */
    synchronized long getClockDriftLogArmMs() {
        return clockDriftLogArmMs;
    }

    public synchronized void setHostTimeStretchEnabled(boolean enabled) {
        hostTimeStretchEnabled = enabled;
    }

    public synchronized boolean isHostTimeStretchEnabled() {
        return hostTimeStretchEnabled;
    }

    /**
     * Device µs vs host nanoTime since the current origin, or {@code null} until
     * the first event (or {@link #resetTimestampOrigin()}) has anchored both.
     * {@code deviceElapsedUs} is the unstretched SDK reconstruction so the log
     * still shows the raw CX3 rate error after stretch is applied to output.
     */
    synchronized ClockDrift sampleClockDrift() {
        if (!timestampOriginSet || hostOriginNanos < 0 || lastDeviceAbsoluteUs < 0) {
            return null;
        }
        long hostUs = (System.nanoTime() - hostOriginNanos) / 1000L;
        if (hostUs < 0) {
            hostUs = 0;
        }
        long deviceUs = lastDeviceAbsoluteUs - timestampOriginUs;
        if (deviceUs < 0) {
            deviceUs = 0;
        }
        long stretchedUs = lastStretchedRelUs >= 0 ? lastStretchedRelUs : deviceUs;
        return new ClockDrift(deviceUs, hostUs, extraMsBumps, hostScale, stretchedUs, hostTimeStretchEnabled);
    }

    private void markHostOrigin() {
        hostOriginNanos = System.nanoTime();
        extraMsBumps = 0;
    }

    public void setSkipPeriodMs(int skipPeriodMs) {
        this.skipPeriodMs = skipPeriodMs;
    }

    /**
     * Combined {@code TSTAMP_REF} (0x32B3:32B4) and {@code TSTAMP_SUB} (0x32B1:32B2).
     * One raw reference count is 1003.189 µs at SUB {@code 0x7D} and REF {@code 999}.
     * A non-positive value keeps that nominal pair.
     */
    public synchronized void setTimestampScale(int refUnitVal, int subUnitVal) {
        final int ref = refUnitVal > 0 ? refUnitVal : TIMESTAMP_NOMINAL_REF;
        final int sub = subUnitVal > 0 ? subUnitVal : TIMESTAMP_NOMINAL_SUB;
        if (ref == tstampRefUnitVal && sub == tstampSubUnitVal) {
            return;
        }
        tstampRefUnitVal = ref;
        tstampSubUnitVal = sub;
        final long usPerCount = scaleTimestampUs(1000L);
        Logger.getLogger("net.sf.jaer").info(String.format(
                "NRV timestamp scale: SUB=%d REF=%d, one reference count = %d.%03d ms",
                sub, ref, usPerCount / 1000L, usPerCount % 1000L));
    }

    /**
     * SDK microseconds ({@code ref×1000+sub}) times {@code (SUB+1)/126 × REF/999},
     * then times {@link #HOST_TICK_NUM}/{@link #HOST_TICK_DEN}.
     * At the nominal pair the first product is 1 and one reference count is 1003.189 µs.
     */
    private long scaleTimestampUs(long rawUs) {
        if (rawUs <= 0) {
            return rawUs;
        }
        final long mul = (tstampSubUnitVal + 1L) * (long) tstampRefUnitVal;
        final long den = TIMESTAMP_SCALE_DENOM;
        final long scaled = mul == den
                ? rawUs
                : (rawUs / den) * mul + ((rawUs % den) * mul) / den;
        return (scaled / HOST_TICK_DEN) * HOST_TICK_NUM
                + ((scaled % HOST_TICK_DEN) * HOST_TICK_NUM) / HOST_TICK_DEN;
    }

    /** Microseconds represented by one full 22-bit reference cycle at the current scale. */
    private long scaledRefCycleUs() {
        return scaleTimestampUs((REF_MS_MASK + 1L) * 1000L);
    }

    /** Column packet embeds a 10-bit sub field (unused — SDK does not apply it to {@code mFullTimeStamp}). */
    static int decodeColumnSubTimestamp(byte pkt1, byte pkt2) {
        return ((pkt1 & 0x0F) << 6) | ((pkt2 & 0xFC) >> 2);
    }

    public int getSkipPeriodMs() {
        return skipPeriodMs;
    }

    /**
     * Clears the post-overrun ref-ms skip window. Called when the consumer swaps
     * AE raw buffers so group/column parsing resumes on the fresh write buffer.
     */
    public synchronized void clearOverrunSkip() {
        frameStartTimeMs = 0;
    }

    /** Normal-packet reference/sub timestamp (P=0 and header 0x08). */
    static boolean isTimestampPacket(byte pkt0) {
        return (pkt0 & 0x80) == 0 && (pkt0 & 0x7C) == 0x08;
    }

    /**
     * Result of parsing one USB transfer.
     */
    static final class ParseResult {
        final int eventsWritten;
        final boolean overflowed;

        ParseResult(int eventsWritten, boolean overflowed) {
            this.eventsWritten = eventsWritten;
            this.overflowed = overflowed;
        }
    }

    /**
     * @return number of events written to addresses/timestamps
     */
    public int parse(byte[] pkt, int len, int[] addresses, int[] timestamps, int eventOffset, int maxEvents) {
        final ParseResult result = parseWithResult(pkt, len, addresses, timestamps, eventOffset, maxEvents);
        return result.overflowed ? -1 : result.eventsWritten;
    }

    /**
     * Parses the complete USB transfer, even after the output arrays become full.
     * Continuing the scan is essential because timestamp and column packets update
     * parser state needed by later transfers. A {@code maxEvents} value of zero
     * therefore provides state-only parsing while dropping decoded events.
     */
    synchronized ParseResult parseWithResult(byte[] pkt, int len, int[] addresses, int[] timestamps,
            int eventOffset, int maxEvents) {
        int eventCount = eventOffset;
        boolean overflowed = false;
        updateHostScale();
        final long skipFrameStart = frameStartTimeMs;
        final int skipPeriod = skipPeriodMs;
        final boolean traceTiming = NRVTrace.TIMING_ENABLED;
        for (int i = 0; i + 3 < len; i += 4) {
            final int b0 = pkt[i] & 0xFF;
            final int header = b0 & 0x7C;
            final int sensorID = (b0 & 0x02) >> 1;

            if ((b0 & 0x80) == 0 && header == 0x08) {
                lastTimestampPacketNanos = System.nanoTime();
                if ((pkt[i + 1] & 0x80) != 0) {
                    final int subTs = ((pkt[i + 2] & 0x03) << 8) | (pkt[i + 3] & 0xFF);
                    applySubTimestamp(sensorID, subTs);
                    if (traceTiming) {
                        timingStats.subPackets++;
                        NRVTrace.logTimingRefSub(sensorID, true, refTimeStampMs[sensorID], subTs, fullTimeStampUs[sensorID]);
                    }
                } else {
                    final long refMs = ((pkt[i + 1] & 0x3F) << 16) | ((pkt[i + 2] & 0xFF) << 8) | (pkt[i + 3] & 0xFF);
                    applyReferenceTimestamp(sensorID, refMs);
                    if (traceTiming) {
                        timingStats.refPackets++;
                        NRVTrace.logTimingRefSub(sensorID, false, refTimeStampMs[sensorID], 0, fullTimeStampUs[sensorID]);
                    }
                }
                continue;
            }

            if (skipFrameStart != 0) {
                final long refMs = refTimeStampMs[sensorID];
                if (refMs < skipFrameStart && refMs >= skipFrameStart - skipPeriod) {
                    continue;
                }
            }

            if ((b0 & 0x80) != 0) {
                int grpAddr = ((pkt[i + 1] & 0xFC) >> 2) | ((b0 & 0x01) << 6);
                int posY0 = grpAddr << 3;
                int pol = pkt[i + 1] & 0x01;
                int mask = pkt[i + 3] & 0xFF;
                int groupCount = 2;
                while (groupCount > 0) {
                    if (mask != 0) {
                        final int added = analyzeData(mask, posY0, pol, sensorID,
                                addresses, timestamps, eventCount, maxEvents);
                        if (added < 0) {
                            eventCount += ~added;
                            if (!overflowed) {
                                // Start the short overload skip only for the transfer
                                // that actually filled an output buffer. State-only
                                // parsing of later transfers must not keep extending it.
                                if (maxEvents > 0) {
                                    frameStartTimeMs = refTimeStampMs[sensorID] + skipPeriod;
                                }
                                overflowed = true;
                            }
                        } else {
                            eventCount += added;
                        }
                    }
                    if (groupCount == 2) {
                        grpAddr = mirrorFlag ? grpAddr - (header >> 2) : grpAddr + (header >> 2);
                        posY0 = grpAddr << 3;
                        pol = (pkt[i + 1] & 0x02) >> 1;
                        mask = pkt[i + 2] & 0xFF;
                    }
                    groupCount--;
                }
                continue;
            }

            if (header == 0x0C) {
                if (traceTiming) {
                    timingStats.frameEndPackets++;
                }
                continue;
            }
            if (header == 0x04) {
                mirrorFlag = (pkt[i + 1] & 0x80) != 0;
                final int sFlag = pkt[i + 1] & 0x20;
                posX[sensorID] = ((pkt[i + 2] & 0x07) << 8) | (pkt[i + 3] & 0xFF);
                if (posX[sensorID] >= WIDTH) {
                    posX[sensorID] = WIDTH - 1;
                }
                if (traceTiming) {
                    timingStats.colPackets++;
                }
                if (sFlag != 0) {
                    continue;
                }
            }
        }
        if (traceTiming) {
            timingStats.refMs0 = refTimeStampMs[0];
            timingStats.fullUs0 = fullTimeStampUs[0];
            timingStats.lastOutUs = lastDeviceAbsoluteUs;
            timingStats.posX0 = posX[0];
            NRVTrace.logTimingSummary(timingStats);
        }
        if (len >= 4) {
            warnIfTimestampPacketsMissing();
        }
        return new ParseResult(eventCount - eventOffset, overflowed);
    }

    /**
     * USB bytes are still arriving. Warn when no reference or sub-timestamp packet
     * (header {@code 0x08}) has been seen for {@link #TIMESTAMP_PACKET_GAP_WARN_MS}.
     */
    private void warnIfTimestampPacketsMissing() {
        final long now = System.nanoTime();
        if (firstUsbPayloadNanos < 0) {
            firstUsbPayloadNanos = now;
        }
        final long sinceNanos = lastTimestampPacketNanos > 0
                ? now - lastTimestampPacketNanos
                : now - firstUsbPayloadNanos;
        final long silentMs = sinceNanos / 1_000_000L;
        if (silentMs >= TIMESTAMP_PACKET_GAP_WARN_MS) {
            NRVTrace.logTimestampPacketsMissing(silentMs, refTimeStampMs[0], fullTimeStampUs[0]);
        }
    }

    private long timestampUs(int sensorID, long refCount, int subTs) {
        return refWrapUs[sensorID] + scaleTimestampUs(refCount * 1000L + subTs);
    }

    private void applyReferenceTimestamp(int sensorID, long newRefMs) {
        newRefMs &= REF_MS_MASK;
        final long prevRefMs = refTimeStampMs[sensorID];
        boolean wrapAdded = false;
        if (prevRefMs != 0 && newRefMs < prevRefMs && (prevRefMs - newRefMs) > (REF_MS_MASK >> 1)) {
            refWrapUs[sensorID] += scaledRefCycleUs();
            wrapAdded = true;
        }
        if (prevRefMs != 0 && newRefMs < prevRefMs) {
            final long dropMs = prevRefMs - newRefMs;
            if (dropMs >= NRVTrace.BACKWARD_REF_LOG_MIN_DROP_MS) {
                NRVTrace.logBackwardRef(sensorID, prevRefMs, newRefMs, dropMs, wrapAdded, refWrapUs[sensorID]);
            }
        } else if (prevRefMs != 0 && newRefMs > prevRefMs) {
            final long jumpMs = newRefMs - prevRefMs;
            if (jumpMs >= NRVTrace.BACKWARD_REF_LOG_MIN_DROP_MS) {
                NRVTrace.logForwardRef(sensorID, prevRefMs, newRefMs, jumpMs, refWrapUs[sensorID]);
            }
        }
        refTimeStampMs[sensorID] = newRefMs;
        if (frameStartTimeMs == 0) {
            frameStartTimeMs = newRefMs;
        }
        syncRefToOtherSensors(sensorID);
    }

    private void syncRefToOtherSensors(int source) {
        for (int s = 0; s < SENSOR_COUNT; s++) {
            if (s != source) {
                refTimeStampMs[s] = refTimeStampMs[source];
                refWrapUs[s] = refWrapUs[source];
            }
        }
    }

    private void syncFullTimestampToOtherSensors(int source, long newTs) {
        for (int s = 0; s < SENSOR_COUNT; s++) {
            if (s != source && fullTimeStampUs[s] < newTs) {
                fullTimeStampUs[s] = newTs;
                fullRefCount[s] = fullRefCount[source];
            }
        }
    }

    private void applySubTimestamp(int sensorID, int subTs) {
        // SDK assembles ref×1000+sub. Scale that by TSTAMP_SUB and TSTAMP_REF so one
        // reference count matches a millisecond at SUB=0x7D, REF=999.
        long newTs = timestampUs(sensorID, refTimeStampMs[sensorID], subTs);
        if (newTs <= fullTimeStampUs[sensorID]) {
            final long prevFullUs = fullTimeStampUs[sensorID];
            boolean bumped = false;
            if (fullRefCount[sensorID] == refTimeStampMs[sensorID]) {
                refTimeStampMs[sensorID]++;
                extraMsBumps++;
                bumped = true;
                if (refTimeStampMs[sensorID] > REF_MS_MASK) {
                    refTimeStampMs[sensorID] = 0;
                    refWrapUs[sensorID] += scaledRefCycleUs();
                    NRVTrace.logRefWrappedOnSubBump(sensorID, refWrapUs[sensorID]);
                }
                newTs = timestampUs(sensorID, refTimeStampMs[sensorID], subTs);
            }
            final long dropUs = prevFullUs - newTs;
            if (dropUs >= NRVTrace.BACKWARD_REF_LOG_MIN_DROP_MS * 1000L) {
                NRVTrace.logBackwardFull(sensorID, prevFullUs, newTs, dropUs, bumped);
            }
        }
        fullTimeStampUs[sensorID] = newTs;
        fullRefCount[sensorID] = refTimeStampMs[sensorID];
        lastReconstructedUs = newTs;
        maybeReleaseTimestampHold(newTs);
        syncFullTimestampToOtherSensors(sensorID, newTs);
    }

    /**
     * Settings reload restarted the sensor clock. Move the output origin so the new device
     * time continues from the last emitted jAER timestamp instead of sitting on the old hold.
     */
    private void maybeReleaseTimestampHold(long liveUs) {
        if (releaseHoldUntilNanos < 0) {
            return;
        }
        if (System.nanoTime() > releaseHoldUntilNanos) {
            releaseHoldUntilNanos = -1;
            return;
        }
        if (lastDeviceAbsoluteUs < 0 || lastDeviceAbsoluteUs - liveUs < SETTINGS_HOLD_RELEASE_MIN_DROP_US) {
            return;
        }
        final long previousHoldUs = lastDeviceAbsoluteUs;
        final long continuedOutUs = lastStretchedRelUs >= 0 ? lastStretchedRelUs : 0L;
        if (!timestampOriginSet || lastStretchedRelUs < 0) {
            timestampOriginUs = liveUs;
            lastStretchedRelUs = 0L;
        } else {
            timestampOriginUs = liveUs - Math.round(continuedOutUs * outputDeviceUsPerHostUs());
        }
        timestampOriginSet = true;
        lastDeviceAbsoluteUs = liveUs;
        lastDeviceAdvanceNanos = System.nanoTime();
        for (int i = 0; i < SENSOR_COUNT; i++) {
            if (fullTimeStampUs[i] > liveUs) {
                fullTimeStampUs[i] = liveUs;
            }
        }
        NRVTrace.logTimestampHoldReleased(liveUs, previousHoldUs, continuedOutUs);
    }

    private void updateHostScale() {
        if (!hostTimeStretchEnabled || !timestampOriginSet || hostOriginNanos < 0
                || lastDeviceAbsoluteUs < 0) {
            return;
        }
        final long nowNanos = System.nanoTime();
        long hostUs = (nowNanos - hostOriginNanos) / 1000L;
        long deviceUs = lastDeviceAbsoluteUs - timestampOriginUs;
        if (hostUs < HOST_SCALE_WARMUP_US || deviceUs < HOST_SCALE_WARMUP_US) {
            lastScaleUpdateNanos = nowNanos;
            return;
        }
        final double instant = (double) deviceUs / (double) hostUs;
        if (instant < HOST_SCALE_MIN || instant > HOST_SCALE_MAX) {
            lastScaleUpdateNanos = nowNanos;
            return;
        }
        if (!hostScaleReady) {
            hostScale = instant;
            hostScaleReady = true;
            Logger.getLogger("net.sf.jaer").info(String.format(
                    "NRV host-time stretch: scale=%.5f (device µs / host nanoTime)", hostScale));
        } else {
            final double dtS = lastScaleUpdateNanos > 0
                    ? (nowNanos - lastScaleUpdateNanos) / 1e9 : 0.01;
            double alpha = 1.0 - Math.exp(-Math.max(0.0, dtS) / HOST_SCALE_EMA_TAU_S);
            if (alpha > 1.0) {
                alpha = 1.0;
            }
            hostScale += alpha * (instant - hostScale);
        }
        lastScaleUpdateNanos = nowNanos;
    }

    /**
     * Device microseconds per host microsecond applied to output timestamps.
     * A stored NRV preference replaces the live stretch. Otherwise the Timing
     * checkbox still tracks host time. 1 leaves the device timestamp unchanged.
     */
    private double outputDeviceUsPerHostUs() {
        if (timestampDrift.isStored()) {
            double stored = timestampDrift.deviceUsPerHostUs();
            return stored > 0.0 ? stored : 1.0;
        }
        if (hostTimeStretchEnabled && hostScale > 0.0) {
            return hostScale;
        }
        return 1.0;
    }

    private int toOutputTimestamp(long absoluteUs) {
        // Allow equal timestamps for events in the same hardware time bucket (like EVT3).
        // A backward reconstruction is held so a recording does not step backward.
        // This is not the 22-bit reference wrap; that adds a cycle only for a drop past half of 2^22 ms.
        final long rawUs = absoluteUs;
        if (lastDeviceAbsoluteUs >= 0 && absoluteUs < lastDeviceAbsoluteUs) {
            NRVTrace.logOutputClamped(rawUs, lastDeviceAbsoluteUs);
            absoluteUs = lastDeviceAbsoluteUs;
        } else if (absoluteUs > lastDeviceAbsoluteUs) {
            lastDeviceAbsoluteUs = absoluteUs;
            lastDeviceAdvanceNanos = System.nanoTime();
        }
        if (lastDeviceAdvanceNanos > 0) {
            final long stalledMs = (System.nanoTime() - lastDeviceAdvanceNanos) / 1_000_000L;
            if (stalledMs >= 1000L) {
                NRVTrace.logFullTimestampStalled(rawUs, refTimeStampMs[0], stalledMs);
            }
        }
        if (!timestampOriginSet) {
            timestampOriginUs = absoluteUs;
            timestampOriginSet = true;
            lastDeviceAbsoluteUs = absoluteUs;
            markHostOrigin();
        }
        long deviceRelUs = absoluteUs - timestampOriginUs;
        double scale = outputDeviceUsPerHostUs();
        long outUs = scale == 1.0d ? deviceRelUs : Math.round(deviceRelUs / scale);
        if (lastStretchedRelUs >= 0 && outUs < lastStretchedRelUs) {
            outUs = lastStretchedRelUs;
        } else {
            lastStretchedRelUs = outUs;
        }
        while (outUs > Integer.MAX_VALUE) {
            outUs -= OUTPUT_INT_US_SPAN;
            bigWrapCount++;
        }
        return (int) outUs;
    }

    private int analyzeData(int mask, int posY0, int pol, int sensorID,
            int[] addresses, int[] timestamps, int eventCount, int maxEvents) {
        final int lastPosX = posX[sensorID];
        if (lastPosX < 0 || posY0 < 0) {
            if (!droppedEventsBeforeColumnAddress) {
                droppedEventsBeforeColumnAddress = true;
                Logger.getLogger("net.sf.jaer").fine(
                        "NRV parser: dropping group events until first column-address packet (posX="
                                + lastPosX + ", posY0=" + posY0 + ")");
            }
            return 0;
        }
        if (lastPosX >= WIDTH || posY0 + 7 >= HEIGHT) {
            return 0;
        }

        final int outputTs = toOutputTimestamp(fullTimeStampUs[sensorID]);
        int added = 0;
        int workingMask = mask;
        while (workingMask != 0) {
            final int index = Integer.numberOfTrailingZeros(workingMask);
            workingMask &= (workingMask - 1);
            final int posY = posY0 + index;
            if (eventCount + added >= maxEvents) {
                return ~added;
            }
            addresses[eventCount + added] = packAddress(lastPosX, posY, pol);
            timestamps[eventCount + added] = outputTs;
            added++;
        }
        if (NRVTrace.TIMING_ENABLED) {
            timingStats.eventCount += added;
        }
        return added;
    }

    public static int packAddress(int x, int y, int polarity) {
        return (x & 0x3FF) | ((y & 0x3FF) << 10) | ((1 - polarity) << 20);
    }
}
