package net.sf.jaer.graphics;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Locale;
import java.util.logging.Logger;

import org.apache.commons.math3.stat.descriptive.rank.Median;
import org.apache.commons.math3.stat.regression.SimpleRegression;

/**
 * Device timestamp clock against computer time, for one live viewer.
 *
 * <p>A run starts at each timestamp zero. Samples are device microseconds and
 * {@link System#nanoTime()} when a packet reaches the viewer. A fixed USB
 * delay sits in the intercept. The slope is the clock rate: parts per million
 * is {@code (deviceMicroseconds / computerMicroseconds − 1) × 1e6}. Negative
 * means the device clock is slow.
 *
 * <p>Packet timestamps are signed 32-bit microseconds and are unwrapped when
 * they pass {@link Integer#MAX_VALUE}. A full-width elapsed time (NRV device
 * time before host stretch) is passed with {@code signed32 = false}.
 *
 * <p>The first {@link #LEADING_SAMPLES_LEFT_OUT} samples after a zero are
 * tracked for unwrapping and then left out of the fit. A timestamp reset often
 * puts a large offset on those first packets. The fit itself is unchanged.
 */
public final class LiveClockDrift {

    /** Stored samples are at least this far apart. */
    static final long SAMPLE_INTERVAL_NS = 200_000_000L;
    /**
     * The first sample has to sit near computer time since the zero. A packet
     * still carrying the pre-zero timestamp is farther ahead than this.
     */
    static final long START_LEAD_US = 2_000_000L;
    /** Later samples may lead the computer interval by at most this much. */
    static final long STEP_LEAD_US = 2_000_000L;
    /** A backward step larger than this, and not a 32-bit wrap, is ignored. */
    static final long BACKSTEP_US = 1_000_000L;
    private static final long WRAP_US = 1L << 32;
    private static final long HALF_WRAP_US = 1L << 31;
    private static final int MAX_STORED = 16_384;
    private static final int PLOT_CAP = 2_000;
    private static final int KEPT_RUNS = 8;
    /** Stop after this long with no window, plot, or button. */
    static final long IDLE_STOP_NS = 4L * 3600L * 1_000_000_000L;
    /** Stop when remaining heap is below this. */
    static final long MIN_FREE_HEAP = 64L * 1024L * 1024L;
    /**
     * Samples after a zero that are left out of the fit. They still advance the
     * unwrap state. The regression is the same calculation on the samples that remain.
     */
    static final int LEADING_SAMPLES_LEFT_OUT = 3;
    /**
     * A sample is left out of the fit when its residual is farther than this
     * many robust standard deviations, and also farther than {@link #OUTLIER_FLOOR_US}.
     * Ordinary millisecond jitter stays in the fit and in R².
     */
    private static final double OUTLIER_SIGMAS = 10.0;
    /** Do not drop a sample closer than this. The NRV spikes are tens of milliseconds. */
    private static final double OUTLIER_FLOOR_US = 8_000.0;
    private static final double MAD_TO_SIGMA = 1.4826;
    private static final Logger log = Logger.getLogger("net.sf.jaer");
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss")
            .withZone(ZoneId.systemDefault());

    /**
     * Preference under {@code jaer/LiveClockDrift}. When true, the fit uses
     * {@link System#currentTimeMillis()} (the wall clock NTP steers). When false,
     * {@link System#nanoTime()} (the CPU counter).
     */
    public static final String PREF_USE_SYSTEM_TIME_MILLIS = "driftMeasurementUseSystemTimeMillis";

    private boolean active;
    private boolean haveSample;
    private int lastRaw;
    private long lastUnwrapped;
    private long lastHostUs;
    private long lastHostNs;
    private long nextSampleNs;
    private long sampleIntervalNs = SAMPLE_INTERVAL_NS;
    private long hostOriginNs = -1;
    private long wallStartMs = -1;
    private int runIndex;
    private int ignored;
    private int leadingLeft = LEADING_SAMPLES_LEFT_OUT;
    private int n;
    private long[] hostUs = new long[256];
    private long[] deviceUs = new long[256];
    /** Board temperature in °C for each stored sample. NaN when that sample had none. */
    private float[] tempC = new float[256];
    private String camera = "";
    private String timeBase = "";
    private volatile boolean useSystemTimeMillis;
    private boolean stopped;
    private String stopReason = "";
    private long lastInteractionNs;
    private final ArrayDeque<String> earlier = new ArrayDeque<>();

    public synchronized void setCamera(String camera) {
        this.camera = camera == null ? "" : camera;
    }

    public synchronized void setTimeBase(String timeBase) {
        this.timeBase = timeBase == null ? "" : timeBase;
    }

    public boolean useSystemTimeMillis() {
        return useSystemTimeMillis;
    }

    /**
     * Host reading in the nanosecond-scale units {@link #offer} already subtracts.
     * Wall-clock milliseconds are scaled by 1e6 so the same microsecond conversion applies.
     * A change during a run stops that run so the two clocks are not mixed.
     */
    public synchronized void setUseSystemTimeMillis(boolean value) {
        if (useSystemTimeMillis == value) {
            return;
        }
        useSystemTimeMillis = value;
        if (active && !stopped) {
            stop("The reference clock changed. Zero timestamps starts a new run on the selected clock.");
        }
    }

    /** Computer time for this fit, in the units {@link #offer} expects. */
    public long hostNanos() {
        if (useSystemTimeMillis) {
            return System.currentTimeMillis() * 1_000_000L;
        }
        return System.nanoTime();
    }

    /** Start a run. Computer time is {@code hostNanos} ({@link System#nanoTime()}). */
    public synchronized void onReset(long hostNanos) {
        if ((active || stopped) && n >= 2) {
            earlier.addLast(summaryLine());
            while (earlier.size() > KEPT_RUNS) {
                earlier.removeFirst();
            }
            runIndex++;
        } else if (!active && !stopped) {
            runIndex++;
        }
        clearSamples();
        hostOriginNs = hostNanos;
        wallStartMs = System.currentTimeMillis();
        active = true;
        stopped = false;
        stopReason = "";
        sampleIntervalNs = SAMPLE_INTERVAL_NS;
        // Idle time stays on nanoTime. hostNanos may be currentTimeMillis scaled to ns.
        noteInteraction(System.nanoTime());
    }

    /** A button, the open window, or the plot. Restarts the 4 h idle timer. */
    public synchronized void noteInteraction() {
        noteInteraction(System.nanoTime());
    }

    synchronized void noteInteraction(long nowNs) {
        lastInteractionNs = nowNs;
    }

    public synchronized boolean isStopped() {
        return stopped;
    }

    public synchronized boolean isActive() {
        return active && !stopped;
    }

    /**
     * Keep the last report. Further samples are ignored until the next zero.
     */
    public synchronized void stop(String reason) {
        if (stopped) {
            return;
        }
        stopped = true;
        active = false;
        stopReason = reason == null || reason.isEmpty() ? "Stopped." : reason;
        log.info("Live clock drift: " + stopReason);
    }

    /** Idle or low heap. {@code remainingHeap} of {@code -1} skips the heap test. */
    synchronized boolean maybeStop(long nowNs, long remainingHeap) {
        if (stopped || !active) {
            return stopped;
        }
        if (remainingHeap >= 0 && remainingHeap < MIN_FREE_HEAP) {
            stop("The measurement stopped because remaining heap was below 64 MB.");
            return true;
        }
        if (lastInteractionNs > 0 && nowNs - lastInteractionNs > IDLE_STOP_NS) {
            stop("The measurement stopped after 4 h without interaction.");
            return true;
        }
        return false;
    }

    static long remainingHeap() {
        Runtime rt = Runtime.getRuntime();
        return rt.maxMemory() - (rt.totalMemory() - rt.freeMemory());
    }

    /**
     * One packet. Ignored until {@link #onReset(long)}. Samples closer than
     * {@link #SAMPLE_INTERVAL_NS} are skipped after the first one in the run.
     *
     * @param signed32 true when {@code deviceUs} is a sign-extended 32-bit timestamp
     */
    public synchronized void offer(long deviceUs, long hostNanos, boolean signed32) {
        offer(deviceUs, hostNanos, signed32, Float.NaN);
    }

    /**
     * One packet, with a board temperature in °C when the sensor has one.
     * {@link Float#NaN} leaves that sample without a temperature.
     */
    public synchronized void offer(long deviceUs, long hostNanos, boolean signed32, float temperatureC) {
        maybeStop(System.nanoTime(), remainingHeap());
        if (!active || stopped || hostOriginNs < 0) {
            return;
        }
        if (haveSample && hostNanos < nextSampleNs) {
            return;
        }
        long hostElapsed = (hostNanos - hostOriginNs) / 1000L;
        if (hostElapsed < 0) {
            hostElapsed = 0;
        }
        long unwrapped;
        if (!haveSample) {
            if (deviceUs < -BACKSTEP_US || deviceUs > hostElapsed + START_LEAD_US) {
                ignored++;
                return;
            }
            unwrapped = deviceUs;
            lastRaw = (int) deviceUs;
        } else {
            long delta;
            int raw = 0;
            if (signed32) {
                raw = (int) deviceUs;
                delta = (long) raw - (long) lastRaw;
                if (delta < -HALF_WRAP_US) {
                    delta += WRAP_US;
                }
            } else {
                delta = deviceUs - lastUnwrapped;
            }
            long hostDelta = hostElapsed - lastHostUs;
            if (delta < -BACKSTEP_US || delta > hostDelta + STEP_LEAD_US) {
                ignored++;
                return;
            }
            unwrapped = lastUnwrapped + delta;
            if (signed32) {
                lastRaw = raw;
            }
        }
        lastUnwrapped = unwrapped;
        lastHostUs = hostElapsed;
        lastHostNs = hostNanos;
        haveSample = true;
        nextSampleNs = hostNanos + sampleIntervalNs;
        if (leadingLeft > 0) {
            leadingLeft--;
            return;
        }
        addSample(hostElapsed, unwrapped, temperatureC);
    }

    /**
     * Newest signed 32-bit timestamp in {@code stamps[0..n)}.
     * A numeric maximum is the newest time until the counter passes
     * {@link Integer#MAX_VALUE}. After that overflow the new timestamps are
     * negative, and the maximum is the stale pre-overflow value.
     */
    public static long newestSigned32(long[] stamps, int n) {
        if (stamps == null || n <= 0 || n > stamps.length) {
            throw new IllegalArgumentException("no timestamp");
        }
        long min = stamps[0];
        long max = stamps[0];
        for (int i = 1; i < n; i++) {
            long v = stamps[i];
            if (v < min) {
                min = v;
            }
            if (v > max) {
                max = v;
            }
        }
        if (max - min <= HALF_WRAP_US) {
            return max;
        }
        long newest = Long.MIN_VALUE;
        boolean found = false;
        for (int i = 0; i < n; i++) {
            long v = stamps[i];
            if (v < 0L && (!found || v > newest)) {
                newest = v;
                found = true;
            }
        }
        return found ? newest : max;
    }

    /**
     * Default export name. The model token is first, then the local date and time.
     * Example: {@code DAVIS_clock-drift_2026-12-07T11-51-00.csv}.
     */
    public static String csvFileName(String modelName, Instant when) {
        String who = modelName == null ? "" : modelName.trim();
        if (who.isEmpty()) {
            who = "camera";
        }
        who = who.replaceAll("[^A-Za-z0-9._-]+", "_");
        String stamp = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH-mm-ss")
                .withZone(ZoneId.systemDefault())
                .format(when == null ? Instant.now() : when);
        return who + "_clock-drift_" + stamp + ".csv";
    }

    public synchronized Snapshot snapshot() {
        Fit fit = haveSample ? fit() : null;
        double[] timeSec = new double[0];
        double[] driftMs = new double[0];
        double[] temperatureC = new double[0];
        double fitTime1Sec = 0;
        double fitDrift0Ms = 0;
        double fitDrift1Ms = 0;
        if (n >= 2) {
            int plotN;
            int stride;
            if (n <= PLOT_CAP) {
                stride = 1;
                plotN = n;
            } else {
                stride = (int) Math.ceil((n - 1) / (double) (PLOT_CAP - 1));
                plotN = 1 + (n - 1) / stride;
            }
            timeSec = new double[plotN];
            driftMs = new double[plotN];
            temperatureC = new double[plotN];
            for (int p = 0; p < plotN; p++) {
                int i = p == plotN - 1 ? n - 1 : p * stride;
                timeSec[p] = hostUs[i] / 1e6;
                driftMs[p] = (deviceUs[i] - hostUs[i]) / 1000.0;
                temperatureC[p] = tempC[i];
            }
        }
        boolean hasFit = fit != null;
        if (hasFit) {
            fitTime1Sec = lastHostUs / 1e6;
            fitDrift0Ms = fit.interceptUs / 1000.0;
            fitDrift1Ms = (fit.interceptUs + (fit.slope - 1.0) * lastHostUs) / 1000.0;
        }
        double ppm = hasFit ? fit.ppm : Double.NaN;
        double interceptUs = hasFit ? fit.interceptUs : Double.NaN;
        double deviceUsPerHostUs = hasFit ? fit.slope : Double.NaN;
        return new Snapshot(report(fit), n, ignored, hasFit, stopped, stopReason, ppm, interceptUs,
                deviceUsPerHostUs, timeSec, driftMs, temperatureC, fitTime1Sec, fitDrift0Ms, fitDrift1Ms);
    }

    /**
     * One row per stored sample. Comment lines start with {@code #}.
     * {@code storedScale} is the factor already applied to recorded timestamps.
     */
    public synchronized String toCsv(String modelName, double storedScale) {
        double stored = storedScale > 0.0 && Double.isFinite(storedScale) ? storedScale : 1.0;
        Fit fit = haveSample ? fit() : null;
        StringBuilder sb = new StringBuilder();
        sb.append("# Live clock drift\n");
        sb.append("# device model: ").append(modelName == null || modelName.isBlank() ? "camera" : modelName.trim()).append('\n');
        if (!camera.isEmpty()) {
            sb.append("# camera: ").append(camera.replace('\n', ' ')).append('\n');
        }
        if (!timeBase.isEmpty()) {
            sb.append("# time base: ").append(timeBase.replace('\n', ' ')).append('\n');
        }
        if (wallStartMs >= 0) {
            sb.append("# started: ").append(DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(
                    Instant.ofEpochMilli(wallStartMs).atZone(ZoneId.systemDefault()))).append('\n');
        }
        sb.append("# computer clock: ").append(useSystemTimeMillis
                ? "System.currentTimeMillis (wall clock, NTP can steer it)"
                : "System.nanoTime (CPU counter, not steered by NTP)").append('\n');
        sb.append("# samples: ").append(n).append('\n');
        sb.append(String.format(Locale.ROOT, "# sample_interval_s: %.3f%n", sampleIntervalNs / 1e9));
        if (ignored > 0) {
            sb.append("# ignored_packets: ").append(ignored).append('\n');
        }
        int leftOut = LEADING_SAMPLES_LEFT_OUT - Math.max(leadingLeft, 0);
        if (leftOut > 0) {
            sb.append("# left_out_leading: ").append(leftOut).append('\n');
        }
        if (fit != null) {
            sb.append(String.format(Locale.ROOT, "# measured_ppm: %.4f%n", fit.ppm));
            if (Double.isFinite(fit.ppmSe)) {
                sb.append(String.format(Locale.ROOT, "# ppm_uncertainty: %.4f%n", fit.ppmSe));
            }
            sb.append(String.format(Locale.ROOT, "# scale_device_us_per_host_us: %.8f%n", fit.slope));
            sb.append(String.format(Locale.ROOT, "# stored_device_us_per_host_us: %.8f%n", stored));
            sb.append(String.format(Locale.ROOT, "# residual_ppm: %.4f%n", (fit.slope / stored - 1.0) * 1e6));
            if (Double.isFinite(fit.driftR2)) {
                sb.append(String.format(Locale.ROOT, "# drift_line_r2: %.4f%n", fit.driftR2));
            }
            if (fit.outliers > 0) {
                sb.append("# outliers_left_out_of_fit: ").append(fit.outliers).append('\n');
            }
        }
        sb.append("# time_s is computer time since the timestamp zero\n");
        sb.append("# device_us is the unwrapped device timestamp\n");
        sb.append("# host_us is computer time since the zero, in microseconds\n");
        sb.append("# drift_ms is device_us minus host_us\n");
        sb.append("# residual_ms is that drift after the stored scale, with the fitted delay removed, so the line starts at 0\n");
        sb.append("# temperature_C is the board temperature when the sensor provides one. The field is empty when that sample had none\n");
        sb.append("time_s,device_us,host_us,drift_ms,residual_ms,temperature_C\n");
        double interceptUs = fit == null ? Double.NaN : fit.interceptUs;
        for (int i = 0; i < n; i++) {
            double hostSec = hostUs[i] / 1e6;
            double driftMs = (deviceUs[i] - hostUs[i]) / 1000.0;
            double residual = residualMs(driftMs, hostSec, stored, interceptUs);
            sb.append(String.format(Locale.ROOT, "%.6f,%d,%d,%.6f,%.6f,",
                    hostSec, deviceUs[i], hostUs[i], driftMs, residual));
            if (Float.isFinite(tempC[i])) {
                sb.append(String.format(Locale.ROOT, "%.3f", tempC[i]));
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /**
     * Residual of the recorded timestamps, minus the fitted delay at the zero.
     * {@code driftMs} is raw device time minus computer time.
     */
    public static double residualMs(double driftMs, double hostSec, double stored, double interceptUs) {
        double scale = stored > 0.0 && Double.isFinite(stored) ? stored : 1.0;
        double interceptMs = Double.isFinite(interceptUs) ? interceptUs / scale / 1000.0 : 0.0;
        double hostMs = hostSec * 1000.0;
        double recorded = driftMs / scale + hostMs * (1.0 / scale - 1.0);
        return recorded - interceptMs;
    }

    /** Numeric check. No camera and no window. */
    public static void selfCheck() {
        assertRecoversScale();
        assertStaleTimestampIsIgnored();
        assertWideElapsedDoesNotWrap();
        assertSigned32WrapContinues();
        assertResetStartsANewRun();
        assertStopEndsTheRun();
        assertIdleStops();
        assertLeadingSamplesAreLeftOut();
        assertWallClockHostDoesNotIdleStop();
        assertOutliersDoNotPullTheFit();
        assertNewestSigned32PrefersTheOverflow();
        assertOfferedWrapDoesNotStep();
        assertCsvCarriesTemperature();
    }

    public static void main(String[] args) {
        selfCheck();
        System.out.println("self-check ok");
    }

    private static void assertRecoversScale() {
        LiveClockDrift drift = new LiveClockDrift();
        long t0 = 1_000_000_000_000L;
        drift.onReset(t0);
        double scale = 1.0 - 10.0e-6;
        long intercept = -1500L;
        for (int i = 1; i <= 300; i++) {
            long hostUs = i * 200_000L;
            long device = Math.round(intercept + scale * hostUs);
            drift.offer(device, t0 + i * 200_000_000L, true);
        }
        Snapshot snap = drift.snapshot();
        if (snap.samples != 300 - LEADING_SAMPLES_LEFT_OUT) {
            throw new AssertionError("samples " + snap.samples);
        }
        if (Math.abs(snap.ppm - (-10.0)) > 0.05) {
            throw new AssertionError("ppm " + snap.ppm);
        }
        if (Math.abs(snap.interceptUs - intercept) > 1.0) {
            throw new AssertionError("intercept " + snap.interceptUs);
        }

        LiveClockDrift hour = new LiveClockDrift();
        hour.onReset(t0);
        double slow = 1.0 - 8.2e-6;
        for (int i = 1; i <= 3600; i++) {
            long hostUs = i * 1_000_000L;
            long device = Math.round(-2000.0 + slow * hostUs);
            hour.offer(device, t0 + i * 1_000_000_000L, false);
        }
        Snapshot hourSnap = hour.snapshot();
        if (Math.abs(hourSnap.ppm - (-8.2)) > 0.01) {
            throw new AssertionError("hour ppm " + hourSnap.ppm);
        }
        if (Math.abs(hourSnap.interceptUs - (-2000.0)) > 1.0) {
            throw new AssertionError("hour intercept " + hourSnap.interceptUs);
        }
    }

    private static void assertStaleTimestampIsIgnored() {
        LiveClockDrift drift = new LiveClockDrift();
        long t0 = 5_000_000_000L;
        drift.onReset(t0);
        drift.offer(600_000_000L, t0 + 10_000_000L, true);
        long firstGood = t0 + 20_000_000L;
        for (int i = 0; i < LEADING_SAMPLES_LEFT_OUT; i++) {
            drift.offer(18_000L + i * 200_000L, firstGood + i * SAMPLE_INTERVAL_NS, true);
        }
        Snapshot held = drift.snapshot();
        if (held.samples != 0 || held.ignored < 1) {
            throw new AssertionError("stale samples=" + held.samples + " ignored=" + held.ignored);
        }
        drift.offer(18_000L + LEADING_SAMPLES_LEFT_OUT * 200_000L,
                firstGood + LEADING_SAMPLES_LEFT_OUT * SAMPLE_INTERVAL_NS, true);
        if (drift.snapshot().samples != 1) {
            throw new AssertionError("sample after the reset offset was not stored");
        }
    }

    private static void assertWideElapsedDoesNotWrap() {
        LiveClockDrift drift = new LiveClockDrift();
        long t0 = 7_000_000_000L;
        drift.onReset(t0);
        for (int i = 1; i <= LEADING_SAMPLES_LEFT_OUT; i++) {
            drift.offer(i * 1_000_000L, t0 + i * 1_000_000_000L, false);
        }
        drift.offer(3_000_000_000L, t0 + 3_000_000_000_000L, false);
        drift.offer(3_001_000_000L, t0 + 3_001_000_000_000L, false);
        Snapshot snap = drift.snapshot();
        if (snap.samples != 2) {
            throw new AssertionError("wide samples " + snap.samples);
        }
        if (!(Math.abs(snap.ppm) < 1.0)) {
            throw new AssertionError("wide ppm " + snap.ppm);
        }
    }

    private static void assertSigned32WrapContinues() {
        LiveClockDrift drift = new LiveClockDrift();
        long t0 = 9_000_000_000L;
        drift.onReset(t0);
        drift.primeNearIntMax(t0 + 1_000_000_000L);
        long unwrappedNext = (long) Integer.MAX_VALUE - 1000L + 1_000_000L;
        drift.offer((int) unwrappedNext, t0 + 2_000_000_000L, true);
        Snapshot snap = drift.snapshot();
        if (snap.samples != 2) {
            throw new AssertionError("wrap samples " + snap.samples);
        }
        if (!(Math.abs(snap.ppm) < 1.0)) {
            throw new AssertionError("wrap ppm " + snap.ppm);
        }
    }

    private static void assertResetStartsANewRun() {
        LiveClockDrift drift = new LiveClockDrift();
        long t0 = 11_000_000_000L;
        drift.onReset(t0);
        for (int i = 1; i <= 20; i++) {
            long hostUs = i * 1_000_000L;
            drift.offer(hostUs, t0 + i * 1_000_000_000L, true);
        }
        drift.onReset(t0 + 30_000_000_000L);
        for (int i = 1; i <= 20; i++) {
            long hostUs = i * 1_000_000L;
            long device = Math.round(1.000020 * hostUs);
            drift.offer(device, t0 + 30_000_000_000L + i * 1_000_000_000L, true);
        }
        Snapshot snap = drift.snapshot();
        if (Math.abs(snap.ppm - 20.0) > 0.05) {
            throw new AssertionError("second run ppm " + snap.ppm);
        }
        if (!snap.report.contains("Earlier zeros") || !snap.report.contains("Run 1")) {
            throw new AssertionError("missing earlier run:\n" + snap.report);
        }
    }

    private static void assertStopEndsTheRun() {
        LiveClockDrift drift = new LiveClockDrift();
        long t0 = 13_000_000_000L;
        drift.onReset(t0);
        for (int i = 1; i <= LEADING_SAMPLES_LEFT_OUT + 1; i++) {
            drift.offer(i * 1_000_000L, t0 + i * 1_000_000_000L, true);
        }
        drift.stop("The measurement stopped.");
        drift.offer(9_000_000L, t0 + 9_000_000_000L, true);
        Snapshot snap = drift.snapshot();
        if (snap.samples != 1 || !snap.stopped) {
            throw new AssertionError("stop samples=" + snap.samples + " stopped=" + snap.stopped);
        }
        long restart = t0 + 10_000_000_000L;
        drift.onReset(restart);
        for (int i = 1; i <= LEADING_SAMPLES_LEFT_OUT + 1; i++) {
            drift.offer(i * 1_000_000L, restart + i * 1_000_000_000L, true);
        }
        Snapshot again = drift.snapshot();
        if (again.stopped || again.samples != 1) {
            throw new AssertionError("reset after stop samples=" + again.samples + " stopped=" + again.stopped);
        }
    }

    private static void assertIdleStops() {
        LiveClockDrift drift = new LiveClockDrift();
        long t0 = 15_000_000_000L;
        drift.onReset(t0);
        drift.offer(1_000_000L, t0 + 1_000_000_000L, true);
        drift.noteInteraction(t0);
        if (!drift.maybeStop(t0 + IDLE_STOP_NS + 1, Long.MAX_VALUE) || !drift.isStopped()) {
            throw new AssertionError("idle did not stop");
        }
        LiveClockDrift mem = new LiveClockDrift();
        mem.onReset(t0);
        if (!mem.maybeStop(t0, MIN_FREE_HEAP - 1) || !mem.isStopped()) {
            throw new AssertionError("low heap did not stop");
        }
    }

    private static void assertLeadingSamplesAreLeftOut() {
        LiveClockDrift drift = new LiveClockDrift();
        long t0 = 17_000_000_000L;
        drift.onReset(t0);
        for (int i = 1; i <= LEADING_SAMPLES_LEFT_OUT; i++) {
            drift.offer(i * 1_000_000L + 50_000L, t0 + i * 1_000_000_000L, true);
        }
        if (drift.snapshot().samples != 0) {
            throw new AssertionError("leading samples were stored");
        }
        drift.offer((LEADING_SAMPLES_LEFT_OUT + 1) * 1_000_000L, t0 + (LEADING_SAMPLES_LEFT_OUT + 1) * 1_000_000_000L, true);
        Snapshot snap = drift.snapshot();
        if (snap.samples != 1) {
            throw new AssertionError("fourth sample missing");
        }
        if (!snap.report.contains("Left out the first 3")) {
            throw new AssertionError("report did not say the first samples were left out:\n" + snap.report);
        }
    }

    /** Epoch-sized currentTimeMillis readings must not look like a 4 h idle gap. */
    private static void assertWallClockHostDoesNotIdleStop() {
        LiveClockDrift drift = new LiveClockDrift();
        drift.setUseSystemTimeMillis(true);
        long wall0 = 1_700_000_000_000L * 1_000_000L;
        drift.onReset(wall0);
        drift.offer(1_000L, wall0 + 50_000_000L, true);
        Snapshot snap = drift.snapshot();
        if (snap.stopped || snap.report.contains("4 h without interaction")) {
            throw new AssertionError(snap.report);
        }
        drift.offer(201_000L, wall0 + 250_000_000L, true);
        drift.offer(401_000L, wall0 + 450_000_000L, true);
        drift.offer(601_000L, wall0 + 650_000_000L, true);
        if (drift.snapshot().samples != 1 || drift.isStopped()) {
            throw new AssertionError("wall-clock samples=" + drift.snapshot().samples
                    + " stopped=" + drift.isStopped());
        }
    }

    /** Two 40 ms spikes must not move a 20 ppm line or the drift R². */
    private static void assertOutliersDoNotPullTheFit() {
        LiveClockDrift drift = new LiveClockDrift();
        long t0 = 17_000_000_000L;
        drift.onReset(t0);
        double scale = 1.000020;
        for (int i = 1; i <= 80; i++) {
            long hostUs = i * 200_000L;
            long device = Math.round(scale * hostUs);
            if (i == 70 || i == 75) {
                device -= 40_000L;
            }
            drift.offer(device, t0 + i * 200_000_000L, true);
        }
        Snapshot snap = drift.snapshot();
        if (Math.abs(snap.ppm - 20.0) > 0.05) {
            throw new AssertionError("outlier ppm " + snap.ppm + "\n" + snap.report);
        }
        if (!snap.report.contains("Left out 2 samples")) {
            throw new AssertionError(snap.report);
        }
        int r2At = snap.report.indexOf("Drift line R²: ");
        if (r2At < 0) {
            throw new AssertionError(snap.report);
        }
        double r2 = Double.parseDouble(snap.report.substring(r2At + "Drift line R²: ".length(), r2At + "Drift line R²: ".length() + 5));
        if (r2 < 0.99) {
            throw new AssertionError("outlier r2 " + r2 + "\n" + snap.report);
        }
    }

    /** A negative timestamp just after the overflow is newer than the positive value it replaced. */
    private static void assertNewestSigned32PrefersTheOverflow() {
        long pre = 2_147_480_000L;
        long post = -2_147_400_000L;
        if (newestSigned32(new long[] {pre, post}, 2) != post) {
            throw new AssertionError("wrap pick");
        }
        if (newestSigned32(new long[] {-2_000L, -500L, 100L}, 3) != 100L) {
            throw new AssertionError("forward pick");
        }
        if (newestSigned32(new long[] {1_000L, 2_000L, 3_000L}, 3) != 3_000L) {
            throw new AssertionError("rising pick");
        }
        if (newestSigned32(new long[] {-5_000L, -4_000L, -100L}, 3) != -100L) {
            throw new AssertionError("negative pick");
        }
    }

    /**
     * Offering the post-overflow timestamp, not the stale positive one still in the
     * same bundle, keeps a matched clock on the line through 2147 s.
     */
    private static void assertOfferedWrapDoesNotStep() {
        LiveClockDrift drift = new LiveClockDrift();
        long t0 = 25_000_000_000L;
        drift.onReset(t0);
        int steps = 2152;
        for (int i = 1; i <= steps; i++) {
            long hostUs = i * 1_000_000L;
            long signedTs = (int) hostUs;
            long stale = signedTs < 0L ? (long) Integer.MAX_VALUE - 1000L : signedTs;
            long picked = newestSigned32(new long[] {stale, signedTs}, 2);
            drift.offer(picked, t0 + (long) i * 1_000_000_000L, true, 33.25f);
        }
        Snapshot snap = drift.snapshot();
        if (!(Math.abs(snap.ppm) < 0.05)) {
            throw new AssertionError("wrap ppm " + snap.ppm);
        }
        double last = snap.driftMs[snap.driftMs.length - 1];
        if (!(Math.abs(last) < 1.0)) {
            throw new AssertionError("wrap drift ms " + last);
        }
        if (!(Math.abs(snap.temperatureC[snap.temperatureC.length - 1] - 33.25) < 0.001)) {
            throw new AssertionError("temperature " + snap.temperatureC[snap.temperatureC.length - 1]);
        }
    }

    private static void assertCsvCarriesTemperature() {
        String name = csvFileName("DAVIS", Instant.parse("2026-12-07T10:51:00Z"));
        if (!name.startsWith("DAVIS_clock-drift_") || !name.endsWith(".csv")) {
            throw new AssertionError(name);
        }
        LiveClockDrift drift = new LiveClockDrift();
        drift.setCamera("Davis346blue");
        long t0 = 27_000_000_000L;
        drift.onReset(t0);
        for (int i = 1; i <= 6; i++) {
            drift.offer(i * 1_000_000L, t0 + (long) i * 1_000_000_000L, true, 36.5f);
        }
        String csv = drift.toCsv("DAVIS", 1.0);
        if (!csv.startsWith("# Live clock drift\n")) {
            throw new AssertionError(csv);
        }
        if (!csv.contains("# device model: DAVIS\n") || !csv.contains("temperature_C")) {
            throw new AssertionError(csv);
        }
        if (!csv.contains(",36.500\n")) {
            throw new AssertionError(csv);
        }
        if (!csv.contains("time_s,device_us,host_us,drift_ms,residual_ms,temperature_C\n")) {
            throw new AssertionError(csv);
        }
        int header = 0;
        for (String line : csv.split("\n")) {
            if (line.startsWith("#") || line.startsWith("time_s,")) {
                header++;
            } else {
                break;
            }
        }
        if (header < 5) {
            throw new AssertionError("comments " + header);
        }
    }

    /** One stored sample just below the signed 32-bit top, one second after the zero. */
    private void primeNearIntMax(long hostNanos) {
        active = true;
        hostOriginNs = hostNanos - 1_000_000_000L;
        haveSample = true;
        lastRaw = Integer.MAX_VALUE - 1000;
        lastUnwrapped = lastRaw;
        lastHostUs = 1_000_000L;
        lastHostNs = hostNanos;
        nextSampleNs = hostNanos;
        n = 0;
        leadingLeft = 0;
        addSample(lastHostUs, lastUnwrapped, Float.NaN);
    }

    private void clearSamples() {
        n = 0;
        haveSample = false;
        ignored = 0;
        leadingLeft = LEADING_SAMPLES_LEFT_OUT;
        lastRaw = 0;
        lastUnwrapped = 0;
        lastHostUs = 0;
        lastHostNs = 0;
        nextSampleNs = 0;
    }

    private void addSample(long host, long device, float temperatureC) {
        if (n >= hostUs.length) {
            if (hostUs.length >= MAX_STORED) {
                compact();
            } else {
                int grown = Math.min(MAX_STORED, hostUs.length * 2);
                hostUs = Arrays.copyOf(hostUs, grown);
                deviceUs = Arrays.copyOf(deviceUs, grown);
                tempC = Arrays.copyOf(tempC, grown);
            }
        }
        hostUs[n] = host;
        deviceUs[n] = device;
        tempC[n] = temperatureC;
        n++;
    }

    private void compact() {
        int w = 0;
        for (int i = 0; i < n; i += 2) {
            hostUs[w] = hostUs[i];
            deviceUs[w] = deviceUs[i];
            tempC[w] = tempC[i];
            w++;
        }
        if ((n % 2) == 0) {
            hostUs[w] = hostUs[n - 1];
            deviceUs[w] = deviceUs[n - 1];
            tempC[w] = tempC[n - 1];
            w++;
        }
        n = w;
        sampleIntervalNs *= 2;
    }

    private String summaryLine() {
        Fit fit = fit();
        String dur = formatDuration(lastHostUs);
        if (fit == null) {
            return String.format(Locale.ROOT, "Run %d  %s  no fit", runIndex, dur);
        }
        if (n >= 3 && Double.isFinite(fit.ppmSe)) {
            return String.format(Locale.ROOT, "Run %d  %s  %+.2f ± %.2f ppm (%s)",
                    runIndex, dur, fit.ppm, fit.ppmSe, ratePhrase(fit.ppm));
        }
        return String.format(Locale.ROOT, "Run %d  %s  %+.2f ppm (%s)",
                runIndex, dur, fit.ppm, ratePhrase(fit.ppm));
    }

    private String report(Fit fit) {
        StringBuilder sb = new StringBuilder();
        if (!camera.isEmpty()) {
            sb.append(camera).append('\n');
        }
        if (!timeBase.isEmpty()) {
            wrap(sb, timeBase);
            sb.append('\n');
        }
        sb.append(useSystemTimeMillis
                ? "Computer clock: System.currentTimeMillis (wall clock, NTP can steer it).\n"
                : "Computer clock: System.nanoTime (CPU counter, not steered by NTP).\n");
        if (!active && !stopped) {
            sb.append("""
                    Zero timestamps (the 0 key) starts a measurement.
                    Device time is compared with computer time from that zero.
                    A fixed delay is the intercept. The slope is the clock rate.
                    Another zero starts a new run.
                    Close hides this window; the run continues until Stop, 4 h idle, or low memory.
                    """);
            appendEarlier(sb);
            return sb.toString();
        }
        if (stopped && !stopReason.isEmpty()) {
            wrap(sb, stopReason);
            sb.append('\n');
        }
        sb.append("Run ").append(runIndex);
        if (wallStartMs >= 0) {
            sb.append("  started ").append(CLOCK.format(Instant.ofEpochMilli(wallStartMs)));
        }
        sb.append('\n');
        if (!haveSample) {
            sb.append("Waiting for the first packet after the zero.\n");
            if (ignored > 0) {
                sb.append("Ignored ").append(ignored)
                        .append(" packets that still carry the old timestamp.\n");
            }
            appendEarlier(sb);
            return sb.toString();
        }
        sb.append("Samples: ").append(n);
        sb.append(String.format(Locale.ROOT, "  (every %.1f s)\n", sampleIntervalNs / 1e9));
        if (leadingLeft < LEADING_SAMPLES_LEFT_OUT) {
            sb.append("Left out the first ")
                    .append(LEADING_SAMPLES_LEFT_OUT - leadingLeft)
                    .append(" of ")
                    .append(LEADING_SAMPLES_LEFT_OUT)
                    .append(" samples after the zero.\n");
        }
        sb.append("Computer time: ").append(formatDuration(lastHostUs)).append('\n');
        sb.append("Device time:   ").append(formatDuration(lastUnwrapped)).append('\n');
        sb.append("At last sample, device − computer: ")
                .append(formatSignedUs(lastUnwrapped - lastHostUs)).append('\n');
        if (ignored > 0) {
            sb.append("Ignored ").append(ignored)
                    .append(" packets whose device time jumped away from this run.\n");
        }
        sb.append('\n');
        if (fit == null) {
            sb.append("Need a few more samples for a rate.\n");
        } else {
            sb.append(String.format(Locale.ROOT, "Measured:   %+.2f ppm", fit.ppm));
            if (n >= 3 && Double.isFinite(fit.ppmSe)) {
                sb.append(String.format(Locale.ROOT, "  ± %.2f ppm", fit.ppmSe));
            }
            sb.append("  (").append(ratePhrase(fit.ppm)).append(")\n");
            sb.append(String.format(Locale.ROOT, "Scale:      %.8f   (device µs / computer µs)\n", fit.slope));
            sb.append("Intercept:  ").append(formatSignedUs(fit.interceptUs))
                    .append("  (fitted delay at the zero)\n");
            double clockErrorUs = (fit.slope - 1.0) * lastHostUs;
            sb.append("Measured clock error over this run: ").append(formatSignedUs(clockErrorUs)).append('\n');
            if (Double.isFinite(fit.driftR2)) {
                sb.append(String.format(Locale.ROOT, "Drift line R²: %.3f\n", fit.driftR2));
                wrap(sb, r2Advice(fit.driftR2));
                sb.append('\n');
            }
            sb.append("Residual RMS: ").append(formatAbsUs(fit.residualRmsUs)).append('\n');
            if (fit.outliers > 0) {
                sb.append("Left out ").append(fit.outliers)
                        .append(" samples that sat far from the drift line. The rate and R² use the samples that remain.\n");
            }
            if (hostUs[n - 1] > hostUs[0]) {
                double end = (double) (deviceUs[n - 1] - deviceUs[0])
                        / (double) (hostUs[n - 1] - hostUs[0]);
                sb.append(String.format(Locale.ROOT, "Endpoint:   %+.2f ppm from first sample to last\n",
                        (end - 1.0) * 1e6));
            }
            if (lastHostUs < 30_000_000L && !stopped) {
                sb.append("\nThis run is still short. The ± range shrinks as it runs longer.\n");
            }
            if (!stopped) {
                sb.append("\nThe run continues until Stop, 4 h without this window or the plot, or low memory.\n");
            }
        }
        appendTemperature(sb);
        appendEarlier(sb);
        return sb.toString();
    }

    private void appendTemperature(StringBuilder sb) {
        boolean any = false;
        float min = Float.POSITIVE_INFINITY;
        float max = Float.NEGATIVE_INFINITY;
        float last = Float.NaN;
        for (int i = 0; i < n; i++) {
            float t = tempC[i];
            if (!Float.isFinite(t)) {
                continue;
            }
            any = true;
            last = t;
            if (t < min) {
                min = t;
            }
            if (t > max) {
                max = t;
            }
        }
        if (!any) {
            return;
        }
        sb.append(String.format(Locale.ROOT,
                "Board temperature: %.2f °C at the last sample (%.2f to %.2f °C).\n",
                last, min, max));
    }

    private void appendEarlier(StringBuilder sb) {
        if (earlier.isEmpty()) {
            return;
        }
        sb.append("\nEarlier zeros\n");
        for (String line : earlier) {
            sb.append(line).append('\n');
        }
    }

    private Fit fit() {
        if (n < 2) {
            return null;
        }
        Fit all = ordinaryFit(null);
        if (all == null || n < 8) {
            return all;
        }
        double[] residual = new double[n];
        for (int i = 0; i < n; i++) {
            residual[i] = deviceUs[i] - (all.slope * hostUs[i] + all.interceptUs);
        }
        Median median = new Median();
        double center = median.evaluate(residual);
        double[] absDev = new double[n];
        for (int i = 0; i < n; i++) {
            absDev[i] = Math.abs(residual[i] - center);
        }
        double sigma = MAD_TO_SIGMA * median.evaluate(absDev);
        double gate = Math.max(OUTLIER_FLOOR_US, OUTLIER_SIGMAS * sigma);
        boolean[] keep = new boolean[n];
        int kept = 0;
        for (int i = 0; i < n; i++) {
            keep[i] = absDev[i] <= gate;
            if (keep[i]) {
                kept++;
            }
        }
        int dropped = n - kept;
        if (dropped == 0 || kept < 4) {
            return all;
        }
        Fit robust = ordinaryFit(keep);
        if (robust == null) {
            return all;
        }
        return new Fit(robust.slope, robust.interceptUs, robust.ppm, robust.ppmSe, robust.driftR2,
                robust.residualRmsUs, dropped);
    }

    /** Least squares on every sample, or on the samples marked in {@code keep}. */
    private Fit ordinaryFit(boolean[] keep) {
        SimpleRegression regression = new SimpleRegression(true);
        double meanX = 0;
        double meanY = 0;
        double sxx = 0;
        double syy = 0;
        double sxy = 0;
        int used = 0;
        for (int i = 0; i < n; i++) {
            if (keep != null && !keep[i]) {
                continue;
            }
            double x = hostUs[i];
            double y = deviceUs[i];
            regression.addData(x, y);
            double dx = x - meanX;
            double count = used + 1.0;
            meanX += dx / count;
            double dy = y - meanY;
            meanY += dy / count;
            sxx += dx * (x - meanX);
            syy += dy * (y - meanY);
            sxy += dx * (y - meanY);
            used++;
        }
        if (used < 2 || !(sxx > 0.0) || !Double.isFinite(regression.getSlope())) {
            return null;
        }
        double slope = regression.getSlope();
        double intercept = regression.getIntercept();
        double sdd = syy - 2.0 * sxy + sxx;
        double ssRes = syy - slope * sxy;
        if (ssRes < 0.0) {
            ssRes = 0.0;
        }
        double r2 = Double.NaN;
        if (sdd > 0.0) {
            double sdx = sxy - sxx;
            r2 = (sdx * sdx) / (sxx * sdd);
            if (r2 < 0.0) {
                r2 = 0.0;
            } else if (r2 > 1.0) {
                r2 = 1.0;
            }
        }
        double rms = 0;
        double se = Double.NaN;
        if (used >= 3) {
            rms = Math.sqrt(Math.max(0.0, regression.getMeanSquareError()));
            se = regression.getSlopeStdErr() * 1e6;
        }
        return new Fit(slope, intercept, (slope - 1.0) * 1e6, se, r2, rms, 0);
    }

    /**
     * R² is of the raw device clock minus computer time, versus time. The plotted
     * line is the residual after the stored factor, so a good calibration looks
     * flat while this R² stays high.
     */
    private static String r2Advice(double r2) {
        if (r2 >= 0.9) {
            return "R² is how straight the raw device clock minus computer time is versus time. Above 0.9 that raw drift line is clear. Store when the ± ppm is also under 1.";
        }
        return "R² is how straight the raw device clock minus computer time is versus time. 1 is a perfect line. Below 0.9 the jitter is still as large as the raw drift. A reliable rate is usually R² above 0.9 and ± under 1 ppm; that takes several minutes.";
    }

    static String ratePhrase(double ppm) {
        if (ppm > 0.0) {
            return "device faster";
        }
        return "device slower";
    }

    private static String formatDuration(long us) {
        if (us < 0) {
            us = 0;
        }
        double sec = us / 1_000_000.0;
        if (sec < 60.0) {
            return String.format(Locale.ROOT, "%.1f s", sec);
        }
        long totalSec = Math.round(sec);
        long h = totalSec / 3600;
        long m = (totalSec % 3600) / 60;
        long s = totalSec % 60;
        if (h > 0) {
            return h + " h " + m + " min " + s + " s";
        }
        return m + " min " + s + " s";
    }

    private static String formatSignedUs(double us) {
        double ms = us / 1000.0;
        double abs = Math.abs(ms);
        String sign = us < 0 ? "-" : "+";
        if (abs >= 1000.0) {
            return String.format(Locale.ROOT, "%s%.3f s", sign, abs / 1000.0);
        }
        if (abs >= 10.0) {
            return String.format(Locale.ROOT, "%s%.1f ms", sign, abs);
        }
        return String.format(Locale.ROOT, "%s%.2f ms", sign, abs);
    }

    private static String formatAbsUs(double us) {
        return formatSignedUs(Math.abs(us)).substring(1);
    }

    private static void wrap(StringBuilder sb, String text) {
        final int width = 72;
        int col = 0;
        for (String word : text.split(" ")) {
            if (word.isEmpty()) {
                continue;
            }
            if (col > 0 && col + 1 + word.length() > width) {
                sb.append('\n');
                col = 0;
            } else if (col > 0) {
                sb.append(' ');
                col++;
            }
            sb.append(word);
            col += word.length();
        }
        sb.append('\n');
    }

    private static final class Fit {
        final double slope;
        final double interceptUs;
        final double ppm;
        final double ppmSe;
        final double driftR2;
        final double residualRmsUs;
        /** Samples farther than the robust gate. The rate and R² do not use them. */
        final int outliers;

        Fit(double slope, double interceptUs, double ppm, double ppmSe, double driftR2, double residualRmsUs,
                int outliers) {
            this.slope = slope;
            this.interceptUs = interceptUs;
            this.ppm = ppm;
            this.ppmSe = ppmSe;
            this.driftR2 = driftR2;
            this.residualRmsUs = residualRmsUs;
            this.outliers = outliers;
        }
    }

    /** One reading of the current run, for the dialog. */
    public static final class Snapshot {
        public final String report;
        public final int samples;
        public final int ignored;
        public final boolean hasFit;
        public final boolean stopped;
        public final String stopReason;
        public final double ppm;
        public final double interceptUs;
        /** Fitted device microseconds per computer microsecond. NaN until a fit exists. */
        public final double deviceUsPerHostUs;
        /** Seconds since the zero. Empty until two samples are stored. */
        public final double[] timeSec;
        /** Raw device time minus computer time, in milliseconds. */
        public final double[] driftMs;
        /** Board temperature in °C, aligned with {@link #timeSec}. NaN when that sample had none. */
        public final double[] temperatureC;
        public final double fitTime1Sec;
        public final double fitDrift0Ms;
        public final double fitDrift1Ms;

        Snapshot(String report, int samples, int ignored, boolean hasFit, boolean stopped, String stopReason,
                double ppm, double interceptUs, double deviceUsPerHostUs,
                double[] timeSec, double[] driftMs, double[] temperatureC,
                double fitTime1Sec, double fitDrift0Ms, double fitDrift1Ms) {
            this.report = report;
            this.samples = samples;
            this.ignored = ignored;
            this.hasFit = hasFit;
            this.stopped = stopped;
            this.stopReason = stopReason == null ? "" : stopReason;
            this.ppm = ppm;
            this.interceptUs = interceptUs;
            this.deviceUsPerHostUs = deviceUsPerHostUs;
            this.timeSec = timeSec;
            this.driftMs = driftMs;
            this.temperatureC = temperatureC;
            this.fitTime1Sec = fitTime1Sec;
            this.fitDrift0Ms = fitDrift0Ms;
            this.fitDrift1Ms = fitDrift1Ms;
        }
    }
}
