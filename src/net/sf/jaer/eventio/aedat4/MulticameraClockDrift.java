package net.sf.jaer.eventio.aedat4;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.logging.Logger;
import net.sf.jaer.eventio.AEDataFile;
import net.sf.jaer.eventio.RecordingChipDetector;
import net.sf.jaer.eventio.aedat4.dv.FileDataDefinition;
import net.sf.jaer.eventio.aedat4.dv.FileDataTable;
import net.sf.jaer.eventio.aedat4.dv.IOHeader;
import net.sf.jaer.graphics.ActivityJump;
import net.sf.jaer.graphics.SparklineHighpass;

/**
 * Clock scale of each camera in one multi-camera AEDAT-4 recording.
 *
 * <p>Stored packet times are the computer time when recording started, plus
 * that camera's own elapsed microseconds. Cameras that watched the same scene
 * share activity bursts. Those bursts are taken from the packet index (event
 * counts over each packet's timestamp span). Sliding-window cross-correlation
 * measures how the lag between cameras grows, which is their clock scale.
 * Windows stay inside the time both cameras have events. Packets whose
 * timestamp span is far longer than the median packet are left out when
 * {@link Options#ignoreOutlierPackets} is set: a short sync burst is sometimes
 * stored with a span of a minute or more. Optional limits clip that overlap
 * to IN/OUT marker times, keep the first lag near zero, and place windows
 * only on sparkline activity jumps.
 *
 * <p>The computer-clock span is the filename start through the file's
 * modification time. Dividing a camera's timestamp span by that duration is
 * that camera's scale against the computer. Copying the file later changes
 * the modification time and this absolute scale.
 *
 * <pre>
 *   scripts/measure-clock-drift.sh recording.aedat4
 *   scripts/measure-clock-drift.ps1 recording.aedat4
 *   scripts/measure-clock-drift.sh --self-check
 * </pre>
 */
public final class MulticameraClockDrift {

    private static final Logger log = Logger.getLogger("net.sf.jaer");
    /** Activity histograms longer than this are refused; widen the bin. */
    static final int MAX_BINS = 2_000_000;
    /**
     * A packet longer than this many times the median packet span is a timestamp
     * span, not a visual burst. NRV sync bursts land near 87 s and 28 min.
     */
    static final double OUTLIER_SPAN_FACTOR = 50.0;
    /** Spans at or below this are kept even when the median packet is tiny. */
    static final long OUTLIER_MIN_SPAN_US = 1_000_000L;
    /** A window with fewer occupied bins than this on either camera is skipped. */
    static final int MIN_ACTIVE_BINS = 8;
    /**
     * Once a lag is accepted, the next window may move by at most this much
     * when {@link Options#initialLagLimitUs} is set. Wide enough to step off a
     * local ridge; a crystal drift of 1000 ppm moves 15 ms in a 15 s step.
     */
    static final long FOLLOW_LAG_US = 5_000_000L;
    /** Log-rate floor, matching the playback sparkline. */
    private static final double SPARKLINE_LOG_FLOOR_HZ = 1.0;
    /** Report lines fit the measurement dialog's monospaced text area. */
    public static final int REPORT_WIDTH = 72;
    private static final DateTimeFormatter INSTANT_FORMAT
            = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.ROOT);

    private MulticameraClockDrift() {
    }

    /** Called with a note and a percent in 0..100. Return false to stop. */
    @FunctionalInterface
    public interface Progress {
        boolean update(String note, int percent);
    }

    /** Bin width, correlation window, and lag search. Times are microseconds. */
    public static final class Options {
        public long binUs = 250_000L;
        public long windowUs = 10L * 60L * 1_000_000L;
        public long stepUs = 5L * 60L * 1_000_000L;
        public long maxLagUs = 120L * 1_000_000L;
        public double minCorrelation = 0.2;
        /**
         * Drop packets whose timestamp span exceeds {@link #OUTLIER_SPAN_FACTOR}
         * times the median span of that camera, and {@link #OUTLIER_MIN_SPAN_US}.
         */
        public boolean ignoreOutlierPackets = true;
        /**
         * Inclusive start in the same unwrapped file-timestamp microseconds as
         * the packet index. {@link Long#MIN_VALUE} does not clip the start.
         */
        public long rangeStartUs = Long.MIN_VALUE;
        /**
         * Exclusive end in those same microseconds. {@link Long#MAX_VALUE} does
         * not clip the end.
         */
        public long rangeEndUs = Long.MAX_VALUE;
        /**
         * True when the dialog asked for IN/OUT clipping. The report says so
         * when neither marker was set and the range stays open.
         */
        public boolean clipToMarkers = false;
        /**
         * Fitted lag at the reference camera's first timestamp stays inside
         * ± this many microseconds. The first window also searches only that
         * far from zero. Later windows stay within
         * {@link MulticameraClockDrift#FOLLOW_LAG_US} of the previous lag.
         * 0 leaves the intercept free and searches the full {@link #maxLagUs}.
         */
        public long initialLagLimitUs = 0L;
        /** Place windows on activity jumps instead of a fixed step. */
        public boolean activityJumpsOnly = false;
        /** Sparkline rise, same meaning as Shift+J. Clamped in {@link #validate()}. */
        public float activityJumpThreshold = ActivityJump.THRESHOLD_DEFAULT;
        /** High-pass the log-relative trace before finding jumps. */
        public boolean activityJumpHighpass = true;

        void validate() {
            if (binUs < 1_000L) {
                throw new IllegalArgumentException("Bin must be at least 1 ms");
            }
            if (windowUs < binUs * 8L) {
                throw new IllegalArgumentException("Window must cover at least 8 bins");
            }
            if (stepUs < binUs) {
                throw new IllegalArgumentException("Step must be at least one bin");
            }
            if (maxLagUs < binUs) {
                throw new IllegalArgumentException("Max lag must be at least one bin");
            }
            if (minCorrelation < -1.0 || minCorrelation > 1.0) {
                throw new IllegalArgumentException("Minimum correlation must be between -1 and 1");
            }
            if (rangeEndUs <= rangeStartUs) {
                throw new IllegalArgumentException("OUT marker is not after the IN marker");
            }
            if (initialLagLimitUs < 0L) {
                throw new IllegalArgumentException("Initial lag limit cannot be negative");
            }
            activityJumpThreshold = ActivityJump.clampThreshold(activityJumpThreshold);
        }
    }

    /** One camera after the fit. */
    public static final class CameraFit {
        public final String label;
        public final int streamId;
        public final boolean reference;
        public final long events;
        public final long packets;
        public final long firstUs;
        public final long lastUs;
        /**
         * This camera's elapsed time divided by the reference camera's elapsed
         * time. Greater than 1 means this clock ran fast. 1 for the reference.
         * NaN when the rate was not fit.
         */
        public final double scaleVsReference;
        /** Lag (this camera minus reference) at the reference's first timestamp, microseconds. */
        public final double offsetAtStartUs;
        /** Predicted lag at the end of the overlap, microseconds. */
        public final double lagAtEndUs;
        /** Timestamp span divided by the computer-clock span. NaN when that span is unknown. */
        public final double endpointScaleVsComputer;
        public final int windowsUsed;
        public final int windowsTried;
        public final double medianCorrelation;
        public final double fitR2;
        public final boolean lagSearchSaturated;
        /** First, middle, and last accepted lags, microseconds. Empty when none were accepted. */
        public final double[] sampleLagsUs;
        /** Packets left out of the activity histogram. 0 when the filter is off or none matched. */
        public final int packetsIgnored;
        public final long eventsIgnored;
        /** Span above which a packet was ignored, microseconds. 0 when the filter did not run. */
        public final long outlierLimitUs;
        /** How the windows were chosen and which peaks were kept. Null for the reference camera. */
        final WindowAccount windows;

        CameraFit(String label, int streamId, boolean reference, long events, long packets,
                long firstUs, long lastUs, double scaleVsReference, double offsetAtStartUs,
                double lagAtEndUs, double endpointScaleVsComputer, int windowsUsed, int windowsTried,
                double medianCorrelation, double fitR2, boolean lagSearchSaturated, double[] sampleLagsUs,
                int packetsIgnored, long eventsIgnored, long outlierLimitUs, WindowAccount windows) {
            this.label = label;
            this.streamId = streamId;
            this.reference = reference;
            this.events = events;
            this.packets = packets;
            this.firstUs = firstUs;
            this.lastUs = lastUs;
            this.scaleVsReference = scaleVsReference;
            this.offsetAtStartUs = offsetAtStartUs;
            this.lagAtEndUs = lagAtEndUs;
            this.endpointScaleVsComputer = endpointScaleVsComputer;
            this.windowsUsed = windowsUsed;
            this.windowsTried = windowsTried;
            this.medianCorrelation = medianCorrelation;
            this.fitR2 = fitR2;
            this.lagSearchSaturated = lagSearchSaturated;
            this.sampleLagsUs = sampleLagsUs;
            this.packetsIgnored = packetsIgnored;
            this.eventsIgnored = eventsIgnored;
            this.outlierLimitUs = outlierLimitUs;
            this.windows = windows;
        }

        public boolean rateWasFit() {
            return !reference && !Double.isNaN(scaleVsReference) && windowsUsed >= 3;
        }
    }

    /** Measurement for one file. {@link #report} is the text the dialog and the script show. */
    public static final class Result {
        public final File file;
        public final String referenceLabel;
        public final long computerSpanUs;
        public final String computerClockNote;
        public final List<CameraFit> cameras;
        public final String report;

        Result(File file, String referenceLabel, long computerSpanUs, String computerClockNote,
                List<CameraFit> cameras, String report) {
            this.file = file;
            this.referenceLabel = referenceLabel;
            this.computerSpanUs = computerSpanUs;
            this.computerClockNote = computerClockNote;
            this.cameras = List.copyOf(cameras);
            this.report = report;
        }

        public boolean crossCorrelationOk() {
            for (CameraFit c : cameras) {
                if (c.rateWasFit()) {
                    return true;
                }
            }
            return false;
        }
    }

    /**
     * Read the packet index and measure clock scales.
     *
     * @param progress optional; {@code false} from {@link Progress#update} stops the read
     */
    public static Result measure(File file, Options options, Progress progress) throws IOException {
        if (file == null || !file.isFile()) {
            throw new IOException("AEDAT-4 file is missing");
        }
        if (options == null) {
            options = new Options();
        }
        options.validate();
        report(progress, "Reading packet index", 1);
        List<Activity> activities = readActivities(file, options.binUs, options.ignoreOutlierPackets, progress);
        if (activities.size() < 2) {
            throw new IOException("Need event streams from at least two cameras. Found " + activities.size() + ".");
        }
        report(progress, "Correlating activity", 72);
        long computerSpanUs = 0L;
        String computerNote = "The filename has no recording start, so scales are versus the reference camera.";
        AEDataFile.FilenameStart named = AEDataFile.parseFilenameStart(file);
        if (named != null && file.lastModified() > named.epochMs) {
            computerSpanUs = (file.lastModified() - named.epochMs) * 1000L;
            computerNote = String.format(Locale.ROOT,
                    "Computer clock span %s, from filename %s to file modified %s. "
                            + "That span is the recording length when this file was closed here and has not been copied since.",
                    formatDuration(computerSpanUs),
                    formatInstant(named.epochMs, named.zone),
                    formatInstant(file.lastModified(), ZoneId.systemDefault()));
        }
        Result result = measureActivities(file, activities, computerSpanUs, computerNote, options, progress);
        log.info("Clock drift " + file.getName() + ": " + oneLine(result));
        report(progress, "Done", 100);
        return result;
    }

    static Result measureActivities(File file, List<Activity> activities, long computerSpanUs,
            String computerNote, Options options, Progress progress) {
        options.validate();
        Activity reference = referenceOf(activities);
        List<CameraFit> fits = new ArrayList<>();
        double refEndpoint = endpointScale(reference, computerSpanUs);
        fits.add(fitReference(reference, refEndpoint));
        int nOther = activities.size() - 1;
        int done = 0;
        for (Activity other : activities) {
            if (other == reference) {
                continue;
            }
            int pct = nOther <= 0 ? 90 : 72 + (26 * done) / nOther;
            fits.add(fitOther(reference, other, options, computerSpanUs, progress, pct));
            done++;
            if (nOther > 0) {
                report(progress, "Correlating " + other.label, 72 + (26 * done) / nOther);
            }
        }
        fits.sort((a, b) -> {
            if (a.reference != b.reference) {
                return a.reference ? -1 : 1;
            }
            return Integer.compare(a.streamId, b.streamId);
        });
        String report = formatReport(file, reference.label, computerSpanUs, computerNote, fits, options);
        return new Result(file, reference.label, computerSpanUs, computerNote, fits, report);
    }

    /**
     * Checks binning, a constant offset, and a known fast clock.
     * {@code java ... MulticameraClockDrift --self-check}
     */
    static void selfCheck() {
        long[] start = {0L};
        long[] end = {2_000_000L};
        long[] count = {100L};
        double[] bins = new double[2];
        addSpans(bins, 0L, 1_000_000L, start, end, count, 1);
        if (Math.abs(bins[0] - 50.0) > 1e-6 || Math.abs(bins[1] - 50.0) > 1e-6) {
            throw new AssertionError("even split bins " + bins[0] + ", " + bins[1]);
        }
        double[] point = new double[2];
        addSpans(point, 0L, 1_000_000L, new long[]{1_500_000L}, new long[]{1_500_000L}, new long[]{7L}, 1);
        if (point[0] != 0.0 || point[1] != 7.0) {
            throw new AssertionError("point packet landed in bin " + point[0] + ", " + point[1]);
        }

        Options offsetOpt = new Options();
        offsetOpt.binUs = 50_000L;
        offsetOpt.windowUs = 2L * 60L * 1_000_000L;
        offsetOpt.stepUs = 60L * 1_000_000L;
        offsetOpt.maxLagUs = 2L * 1_000_000L;
        offsetOpt.minCorrelation = 0.3;
        long twentyMin = 20L * 60L * 1_000_000L;
        Activity refOff = pulses("ref", 0, twentyMin, offsetOpt.binUs, 1.0, 0.0, 2_000_000L, 500_000L, 8000);
        Activity late = pulses("late", 3, twentyMin, offsetOpt.binUs, 1.0, 40_000.0, 2_000_000L, 500_000L, 8000);
        Result offsetResult = measureActivities(new File("offset-self-check"),
                List.of(refOff, late), 0L, "", offsetOpt, null);
        CameraFit lateFit = nonReference(offsetResult);
        if (!lateFit.rateWasFit()) {
            throw new AssertionError("offset fit failed\n" + offsetResult.report);
        }
        if (Math.abs(lateFit.scaleVsReference - 1.0) > 5e-5) {
            throw new AssertionError("offset case scale " + lateFit.scaleVsReference + "\n" + offsetResult.report);
        }
        if (Math.abs(lateFit.offsetAtStartUs - 40_000.0) > 30_000.0) {
            throw new AssertionError("offset case lag " + lateFit.offsetAtStartUs + "\n" + offsetResult.report);
        }

        Options scaleOpt = new Options();
        scaleOpt.binUs = 250_000L;
        scaleOpt.windowUs = 10L * 60L * 1_000_000L;
        scaleOpt.stepUs = 5L * 60L * 1_000_000L;
        scaleOpt.maxLagUs = 5L * 1_000_000L;
        scaleOpt.minCorrelation = 0.3;
        long twoHours = 2L * 3600L * 1_000_000L;
        double fast = 1.0002;
        Activity refScale = pulses("ref", 0, twoHours, scaleOpt.binUs, 1.0, 0.0, 5_000_000L, 1_000_000L, 8000);
        Activity fastCam = pulses("fast", 3, twoHours, scaleOpt.binUs, fast, 30_000.0, 5_000_000L, 1_000_000L, 8000);
        Result scaleResult = measureActivities(new File("scale-self-check"),
                List.of(refScale, fastCam), 0L, "", scaleOpt, null);
        CameraFit fastFit = nonReference(scaleResult);
        if (!fastFit.rateWasFit()) {
            throw new AssertionError("scale fit failed\n" + scaleResult.report);
        }
        if (Math.abs(fastFit.scaleVsReference - fast) > 3e-5) {
            throw new AssertionError("scale " + fastFit.scaleVsReference + "\n" + scaleResult.report);
        }
        if (Math.abs(fastFit.offsetAtStartUs - 30_000.0) > 150_000.0) {
            throw new AssertionError("scale-case offset " + fastFit.offsetAtStartUs + "\n" + scaleResult.report);
        }
        if (!offsetResult.report.contains("Conclusion:") || !offsetResult.report.contains("after")) {
            throw new AssertionError(offsetResult.report);
        }
        if (!scaleResult.report.contains(" fast versus ")) {
            throw new AssertionError(scaleResult.report);
        }
        assertWrapped(offsetResult.report);
        assertWrapped(scaleResult.report);
        assertOverlapIgnoresTail();
        assertLongPacketsDropped();
        assertMarkerRangeClips();
        assertInitialLagIsBounded();
        assertInterceptHeldToStart();
        assertJumpsPlaceWindows();
        String wrappedPath = wrapReport("/Volumes/" + "n".repeat(80) + " dr mel.aedat4\n");
        if (!wrappedPath.contains("\n  ")) {
            throw new AssertionError("wrapped path was not indented:\n" + wrappedPath);
        }
        assertWrapped(wrappedPath);
        Aedat4ClockCorrection.selfCheck();
    }

    /**
     * The reference keeps pulsing after the other camera stops. Those minutes
     * must not enter the fit, or a negative lag onto the other's last events
     * tilts the scale.
     */
    private static void assertOverlapIgnoresTail() {
        Options opt = new Options();
        opt.binUs = 50_000L;
        opt.windowUs = 2L * 60L * 1_000_000L;
        opt.stepUs = 60L * 1_000_000L;
        opt.maxLagUs = 90L * 1_000_000L;
        opt.minCorrelation = 0.3;
        long twelveMin = 12L * 60L * 1_000_000L;
        long twentyMin = 20L * 60L * 1_000_000L;
        Activity ref = pulses("ref", 0, twentyMin, opt.binUs, 1.0, 0.0, 2_000_000L, 500_000L, 8000);
        Activity early = pulses("early", 3, twelveMin, opt.binUs, 1.0, 40_000.0, 2_000_000L, 500_000L, 8000);
        Result result = measureActivities(new File("overlap-self-check"),
                List.of(ref, early), 0L, "", opt, null);
        CameraFit fit = nonReference(result);
        if (!fit.rateWasFit()) {
            throw new AssertionError("overlap fit failed\n" + result.report);
        }
        if (fit.windowsTried > 12) {
            throw new AssertionError("tail windows were tried: " + fit.windowsTried + "\n" + result.report);
        }
        if (Math.abs(fit.scaleVsReference - 1.0) > 5e-5) {
            throw new AssertionError("overlap scale " + fit.scaleVsReference + "\n" + result.report);
        }
        if (Math.abs(fit.offsetAtStartUs - 40_000.0) > 80_000.0) {
            throw new AssertionError("overlap offset " + fit.offsetAtStartUs + "\n" + result.report);
        }
        if (fit.sampleLagsUs.length != 3 || Math.abs(fit.sampleLagsUs[2] - 40_000.0) > 200_000.0) {
            throw new AssertionError("last lag left the overlap\n" + result.report);
        }
        if (!result.report.contains("after the overlap")) {
            throw new AssertionError(result.report);
        }
        assertWrapped(result.report);
    }

    private static void assertLongPacketsDropped() {
        int n = 9;
        long[] start = new long[n];
        long[] end = new long[n];
        for (int i = 0; i < n; i++) {
            start[i] = i * 100_000L;
            end[i] = start[i] + 100_000L;
        }
        end[8] = start[8] + 87_000_000L;
        boolean[] drop = longPacketMask(start, end, n, OUTLIER_SPAN_FACTOR, OUTLIER_MIN_SPAN_US);
        if (!drop[8]) {
            throw new AssertionError("87 s packet was kept");
        }
        for (int i = 0; i < 8; i++) {
            if (drop[i]) {
                throw new AssertionError("normal packet " + i + " was dropped");
            }
        }
        long[] longStart = new long[4];
        long[] longEnd = new long[4];
        for (int i = 0; i < 4; i++) {
            longStart[i] = i * 10_000_000L;
            longEnd[i] = longStart[i] + 10_000_000L;
        }
        boolean[] keep = longPacketMask(longStart, longEnd, 4, OUTLIER_SPAN_FACTOR, OUTLIER_MIN_SPAN_US);
        for (boolean dropped : keep) {
            if (dropped) {
                throw new AssertionError("uniform 10 s packets were dropped");
            }
        }
    }

    /** IN/OUT times drop the setup portion. The constant offset inside the clip still fits. */
    private static void assertMarkerRangeClips() {
        Options opt = new Options();
        opt.binUs = 50_000L;
        opt.windowUs = 2L * 60L * 1_000_000L;
        opt.stepUs = 60L * 1_000_000L;
        opt.maxLagUs = 2L * 1_000_000L;
        opt.minCorrelation = 0.3;
        opt.clipToMarkers = true;
        long minute = 60L * 1_000_000L;
        opt.rangeStartUs = 10L * minute;
        opt.rangeEndUs = 18L * minute;
        long twentyMin = 20L * minute;
        Activity ref = pulses("ref", 0, twentyMin, opt.binUs, 1.0, 0.0, 2_000_000L, 500_000L, 8000);
        Activity late = pulses("late", 3, twentyMin, opt.binUs, 1.0, 40_000.0, 2_000_000L, 500_000L, 8000);
        Result result = measureActivities(new File("marker-self-check"),
                List.of(ref, late), 0L, "", opt, null);
        CameraFit fit = nonReference(result);
        if (!fit.rateWasFit()) {
            throw new AssertionError("marker fit failed\n" + result.report);
        }
        if (fit.windowsTried > 8 || fit.windowsTried < 5) {
            throw new AssertionError("marker windows " + fit.windowsTried + "\n" + result.report);
        }
        if (Math.abs(fit.offsetAtStartUs - 40_000.0) > 30_000.0) {
            throw new AssertionError("marker offset " + fit.offsetAtStartUs + "\n" + result.report);
        }
        if (!result.report.contains("IN marker") || !result.report.contains("OUT marker")) {
            throw new AssertionError(result.report);
        }
        assertWrapped(result.report);
    }

    /** A 20 ms cap keeps the first lag on the zero bin even when the true offset is 40 ms. */
    private static void assertInitialLagIsBounded() {
        Options open = new Options();
        open.binUs = 50_000L;
        open.windowUs = 2L * 60L * 1_000_000L;
        open.stepUs = 60L * 1_000_000L;
        open.maxLagUs = 2L * 1_000_000L;
        open.minCorrelation = 0.3;
        Options limited = new Options();
        limited.binUs = open.binUs;
        limited.windowUs = open.windowUs;
        limited.stepUs = open.stepUs;
        limited.maxLagUs = open.maxLagUs;
        limited.minCorrelation = open.minCorrelation;
        limited.initialLagLimitUs = 20_000L;
        long twentyMin = 20L * 60L * 1_000_000L;
        // Period is longer than the follow band, so a repeat of the pulse is not a second peak.
        Activity ref = pulses("ref", 0, twentyMin, open.binUs, 1.0, 0.0, 8_000_000L, 500_000L, 8000);
        Activity late = pulses("late", 3, twentyMin, open.binUs, 1.0, 40_000.0, 8_000_000L, 500_000L, 8000);
        Result openResult = measureActivities(new File("lag-open"), List.of(ref, late), 0L, "", open, null);
        Result limitedResult = measureActivities(new File("lag-limited"), List.of(ref, late), 0L, "", limited, null);
        CameraFit openFit = nonReference(openResult);
        CameraFit limitedFit = nonReference(limitedResult);
        if (!openFit.rateWasFit() || !limitedFit.rateWasFit()) {
            throw new AssertionError("lag fits failed\n" + openResult.report + "\n" + limitedResult.report);
        }
        if (Math.abs(openFit.offsetAtStartUs - 40_000.0) > 30_000.0) {
            throw new AssertionError("open offset " + openFit.offsetAtStartUs);
        }
        if (limitedFit.sampleLagsUs.length != 3 || Math.abs(limitedFit.sampleLagsUs[0]) > 25_000.0) {
            throw new AssertionError("first lag left the 20 ms band\n" + limitedResult.report);
        }
        if (Math.abs(limitedFit.sampleLagsUs[2] - 40_000.0) > 30_000.0) {
            throw new AssertionError("later lag did not reach the 40 ms offset\n" + limitedResult.report);
        }
        if (Math.abs(limitedFit.offsetAtStartUs) > limited.initialLagLimitUs + 1.0) {
            throw new AssertionError("fitted start lag left the dialog limit " + limitedFit.offsetAtStartUs);
        }
        List<LagSeries> series = lagSeries(limitedResult);
        if (series.size() != 1 || !series.get(0).hasFit || series.get(0).acceptedTimeSec.length < 3) {
            throw new AssertionError("lag plot series missing\n" + limitedResult.report);
        }
        if (Math.abs(series.get(0).fitLag0Ms) > limited.initialLagLimitUs / 1e3 + 0.1) {
            throw new AssertionError("plot start lag " + series.get(0).fitLag0Ms);
        }
        if (!limitedResult.report.contains("zero lag") || !limitedResult.report.contains("fitted line")) {
            throw new AssertionError(limitedResult.report);
        }
        assertWrapped(limitedResult.report);
    }

    /** A line fit after the recording start cannot invent a huge lag at that start. */
    private static void assertInterceptHeldToStart() {
        List<LagSample> samples = new ArrayList<>();
        samples.add(new LagSample(3_600_000_000L, 0.0, 0.5));
        samples.add(new LagSample(10_800_000_000L, -50_000.0, 0.5));
        samples.add(new LagSample(18_000_000_000L, 800_000.0, 0.5));
        Line free = fitLag(samples, 0L, 0L);
        Line held = fitLag(samples, 0L, 43_000L);
        if (Math.abs(free.interceptUs) < 100_000.0) {
            throw new AssertionError("fixture intercept was already small: " + free.interceptUs);
        }
        if (!held.interceptHeld || Math.abs(held.interceptUs) > 43_000.0 + 1.0) {
            throw new AssertionError("held intercept " + held.interceptUs
                    + " unconstrained " + held.unconstrainedInterceptUs);
        }
        if (Math.abs(held.unconstrainedInterceptUs - free.interceptUs) > 1.0) {
            throw new AssertionError("unconstrained intercept mismatch " + held.unconstrainedInterceptUs);
        }
    }

    /** Jump windows follow the bursts, so a quiet grid is not searched. */
    private static void assertJumpsPlaceWindows() {
        Options stepped = new Options();
        stepped.binUs = 50_000L;
        stepped.windowUs = 2L * 60L * 1_000_000L;
        stepped.stepUs = 3L * 60L * 1_000_000L;
        stepped.maxLagUs = 2L * 1_000_000L;
        stepped.minCorrelation = 0.3;
        Options jumps = new Options();
        jumps.binUs = stepped.binUs;
        jumps.windowUs = stepped.windowUs;
        jumps.stepUs = stepped.stepUs;
        jumps.maxLagUs = stepped.maxLagUs;
        jumps.minCorrelation = stepped.minCorrelation;
        jumps.activityJumpsOnly = true;
        long minute = 60L * 1_000_000L;
        long[] at = new long[6];
        for (int i = 0; i < at.length; i++) {
            at[i] = i * 8L * minute;
        }
        Activity ref = bursts("ref", 0, stepped.binUs, at, 1_000_000L, 8000);
        long[] lateAt = new long[at.length];
        for (int i = 0; i < at.length; i++) {
            lateAt[i] = at[i] + 40_000L;
        }
        Activity late = bursts("late", 3, stepped.binUs, lateAt, 1_000_000L, 8000);
        Result steppedResult = measureActivities(new File("step-self-check"),
                List.of(ref, late), 0L, "", stepped, null);
        Result jumpResult = measureActivities(new File("jump-self-check"),
                List.of(ref, late), 0L, "", jumps, null);
        CameraFit jumpFit = nonReference(jumpResult);
        CameraFit stepFit = nonReference(steppedResult);
        if (!jumpFit.rateWasFit()) {
            throw new AssertionError("jump fit failed\n" + jumpResult.report);
        }
        if (jumpFit.windowsTried > 8 || jumpFit.windowsTried < 4) {
            throw new AssertionError("jump windows " + jumpFit.windowsTried + "\n" + jumpResult.report);
        }
        if (stepFit.windowsTried <= jumpFit.windowsTried) {
            throw new AssertionError("stepped windows " + stepFit.windowsTried
                    + " were not more than jump windows " + jumpFit.windowsTried);
        }
        if (Math.abs(jumpFit.offsetAtStartUs - 40_000.0) > 80_000.0) {
            throw new AssertionError("jump offset " + jumpFit.offsetAtStartUs + "\n" + jumpResult.report);
        }
        if (!jumpResult.report.contains("jump") || !jumpResult.report.contains("accepted of")) {
            throw new AssertionError(jumpResult.report);
        }
        assertWrapped(jumpResult.report);
    }

    private static void assertWrapped(String text) {
        for (String line : text.split("\n", -1)) {
            if (line.length() > REPORT_WIDTH) {
                throw new AssertionError("line longer than " + REPORT_WIDTH + ": " + line);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 1 && "--self-check".equals(args[0])) {
            selfCheck();
            System.out.println("self-check ok");
            return;
        }
        Options options = new Options();
        File file = null;
        File writeTo = null;
        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--help".equals(arg) || "-h".equals(arg)) {
                usage();
                return;
            }
            if ("--bin-ms".equals(arg)) {
                options.binUs = Long.parseLong(req(args, ++i, arg)) * 1_000L;
            } else if ("--write".equals(arg)) {
                writeTo = new File(req(args, ++i, arg));
            } else if ("--window-min".equals(arg)) {
                options.windowUs = Long.parseLong(req(args, ++i, arg)) * 60L * 1_000_000L;
            } else if ("--step-min".equals(arg)) {
                options.stepUs = Long.parseLong(req(args, ++i, arg)) * 60L * 1_000_000L;
            } else if ("--max-lag-s".equals(arg)) {
                options.maxLagUs = Long.parseLong(req(args, ++i, arg)) * 1_000_000L;
            } else if ("--min-corr".equals(arg)) {
                options.minCorrelation = Double.parseDouble(req(args, ++i, arg));
            } else if ("--keep-outlier-packets".equals(arg)) {
                options.ignoreOutlierPackets = false;
            } else if ("--from-us".equals(arg)) {
                options.clipToMarkers = true;
                options.rangeStartUs = Long.parseLong(req(args, ++i, arg));
            } else if ("--to-us".equals(arg)) {
                options.clipToMarkers = true;
                options.rangeEndUs = Long.parseLong(req(args, ++i, arg));
            } else if ("--initial-lag-ms".equals(arg)) {
                options.initialLagLimitUs = Long.parseLong(req(args, ++i, arg)) * 1_000L;
            } else if ("--activity-jumps".equals(arg)) {
                options.activityJumpsOnly = true;
            } else if ("--jump-rise".equals(arg)) {
                options.activityJumpThreshold = Float.parseFloat(req(args, ++i, arg));
            } else if ("--no-jump-highpass".equals(arg)) {
                options.activityJumpHighpass = false;
            } else if (arg.startsWith("-")) {
                System.err.println("Unknown option " + arg);
                usage();
                System.exit(2);
                return;
            } else if (file != null) {
                System.err.println("One recording only");
                usage();
                System.exit(2);
                return;
            } else {
                file = new File(arg);
            }
        }
        if (file == null) {
            usage();
            System.exit(2);
            return;
        }
        Result result = measure(file, options, (note, percent) -> {
            System.err.println(percent + "% " + note);
            return true;
        });
        System.out.print(result.report);
        if (writeTo != null) {
            File out = Aedat4ClockCorrection.writeCorrectedCopy(file, writeTo, result, (note, percent) -> {
                System.err.println(percent + "% " + note);
                return true;
            });
            System.out.println("Wrote " + out.getAbsolutePath());
        }
    }

    private static void usage() {
        System.err.println("""
                Usage: measure-clock-drift.sh or measure-clock-drift.ps1 [options] recording.aedat4
                  --bin-ms N       activity bin width (default 250)
                  --window-min N   correlation window (default 10)
                  --step-min N     window step (default 5)
                  --max-lag-s N    lag search, either side (default 120)
                  --min-corr X     drop windows below this correlation (default 0.2)
                  --keep-outlier-packets
                                   keep packets whose span is far above the median
                  --from-us N      clip the overlap to this file timestamp (inclusive)
                  --to-us N        clip the overlap before this file timestamp
                  --initial-lag-ms N
                                   first window searches only ±N ms; later windows stay within 5 s
                  --activity-jumps place windows on reference sparkline jumps
                  --jump-rise X    jump rise on the 0–1 sparkline (default 0.20)
                  --no-jump-highpass
                  --write FILE     after measuring, write a corrected AEDAT-4 copy
                  --self-check     run the built-in numeric check""");
    }

    private static String req(String[] args, int i, String flag) {
        if (i >= args.length) {
            throw new IllegalArgumentException(flag + " needs a value");
        }
        return args[i];
    }

    private static CameraFit nonReference(Result result) {
        for (CameraFit c : result.cameras) {
            if (!c.reference) {
                return c;
            }
        }
        throw new AssertionError("no second camera");
    }

    static final class Activity {
        final String label;
        final int streamId;
        final long originUs;
        final long binUs;
        final double[] counts;
        final long firstUs;
        final long lastUs;
        final long events;
        final long packets;
        final int packetsIgnored;
        final long eventsIgnored;
        final long outlierLimitUs;

        Activity(String label, int streamId, long originUs, long binUs, double[] counts,
                long firstUs, long lastUs, long events, long packets,
                int packetsIgnored, long eventsIgnored, long outlierLimitUs) {
            this.label = label;
            this.streamId = streamId;
            this.originUs = originUs;
            this.binUs = binUs;
            this.counts = counts;
            this.firstUs = firstUs;
            this.lastUs = lastUs;
            this.events = events;
            this.packets = packets;
            this.packetsIgnored = packetsIgnored;
            this.eventsIgnored = eventsIgnored;
            this.outlierLimitUs = outlierLimitUs;
        }
    }

    private static Activity pulses(String label, int streamId, long durationUs, long binUs,
            double scale, double offsetUs, long everyUs, long widthUs, double amplitude) {
        long lastStamp = (long) Math.ceil(scale * durationUs + offsetUs + widthUs);
        int nBins = (int) (lastStamp / binUs) + 2;
        double[] counts = new double[nBins];
        long first = Long.MAX_VALUE;
        long last = Long.MIN_VALUE;
        long events = 0L;
        long amp = Math.max(1L, Math.round(amplitude));
        for (long host = 0L; host + widthUs <= durationUs; host += everyUs) {
            long cam0 = Math.round(scale * host + offsetUs);
            long cam1 = Math.round(scale * (host + widthUs) + offsetUs);
            if (cam1 <= cam0) {
                cam1 = cam0 + 1L;
            }
            addSpan(counts, 0L, binUs, cam0, cam1, amp);
            events += amp;
            if (cam0 < first) {
                first = cam0;
            }
            if (cam1 > last) {
                last = cam1;
            }
        }
        return new Activity(label, streamId, 0L, binUs, counts, first, last, events, events, 0, 0L, 0L);
    }

    /** Sparse bursts on a quiet baseline, for the activity-jump self-check. */
    private static Activity bursts(String label, int streamId, long binUs, long[] atUs, long widthUs, double amplitude) {
        long lastStamp = atUs[atUs.length - 1] + widthUs;
        int nBins = (int) (lastStamp / binUs) + 2;
        double[] counts = new double[nBins];
        long amp = Math.max(1L, Math.round(amplitude));
        long events = 0L;
        for (long t : atUs) {
            addSpan(counts, 0L, binUs, t, t + widthUs, amp);
            events += amp;
        }
        return new Activity(label, streamId, 0L, binUs, counts, atUs[0], lastStamp, events, atUs.length, 0, 0L, 0L);
    }

    private static List<Activity> readActivities(File file, long binUs, boolean ignoreOutlierPackets,
            Progress progress) throws IOException {
        Map<Integer, String> labels = new LinkedHashMap<>();
        java.util.Set<Integer> eventIds = new java.util.HashSet<>();
        int compression;
        long dataTablePosition;
        long fileSize;
        try (FileInputStream in = new FileInputStream(file); FileChannel channel = in.getChannel()) {
            ByteBuffer version = ByteBuffer.allocate(Aedat4FileOutputStream.VERSION_LINE.length);
            readFully(channel, version);
            if (!Arrays.equals(version.array(), Aedat4FileOutputStream.VERSION_LINE)) {
                throw new IOException(file.getName() + " is not an AEDAT-4 file");
            }
            ByteBuffer headerBytes = readSizePrefixed(channel);
            IOHeader header = IOHeader.getSizePrefixedRootAsIOHeader(headerBytes);
            compression = Aedat4Compression.clamp(header.compression());
            dataTablePosition = header.dataTablePosition();
            fileSize = channel.size();
            for (RecordingChipDetector.StreamHint hint
                    : RecordingChipDetector.streamsFromInfoNodeXml(header.infoNode())) {
                if (hint.isEvents()) {
                    eventIds.add(hint.streamId);
                    labels.put(hint.streamId, hint.displayLabel());
                }
            }
            Map<Integer, Acc> accs = new LinkedHashMap<>();
            int[] pct = {5};
            boolean indexed = Aedat4FileDataIndex.forEachTable(channel, dataTablePosition, fileSize, compression,
                    new Aedat4FileDataIndex.TableConsumer() {
                        @Override
                        public void beginChunk(int index, int count) {
                            pct[0] = count <= 1 ? 10 : 5 + (60 * index) / count;
                            report(progress, "Reading packet index (part " + (index + 1) + " of " + count + ")", pct[0]);
                        }

                        @Override
                        public void accept(ByteBuffer sizePrefixedLittleEndian) throws IOException {
                            FileDataTable table = FileDataTable.getSizePrefixedRootAsFileDataTable(
                                    sizePrefixedLittleEndian);
                            FileDataDefinition def = new FileDataDefinition();
                            int n = table.tableLength();
                            boolean filter = !eventIds.isEmpty();
                            for (int i = 0; i < n; i++) {
                                if ((i & 0xffff) == 0 && !report(progress, "Reading packet index", pct[0])) {
                                    throw new Cancelled();
                                }
                                FileDataDefinition row = table.table(def, i);
                                if (row == null) {
                                    continue;
                                }
                                int streamId = row.packetInfoStreamID();
                                if (filter) {
                                    if (!eventIds.contains(streamId)) {
                                        continue;
                                    }
                                } else if (Math.floorMod(streamId, Aedat4CameraTrack.STREAMS_PER_CAMERA) != 0) {
                                    continue;
                                }
                                long elements = row.numElements();
                                if (elements <= 0L) {
                                    continue;
                                }
                                Acc acc = accs.get(streamId);
                                if (acc == null) {
                                    String label = labels.get(streamId);
                                    if (label == null) {
                                        label = "stream " + streamId;
                                    }
                                    acc = new Acc(streamId, label);
                                    accs.put(streamId, acc);
                                }
                                acc.add(row.timestampStart(), row.timestampEnd(), elements);
                            }
                        }
                    });
            if (!indexed) {
                throw new IOException(file.getName() + " has no AEDAT-4 packet index. Close the recording and measure again.");
            }
            if (!report(progress, "Binning activity", 68)) {
                throw new Cancelled();
            }
            if (ignoreOutlierPackets) {
                for (Acc acc : accs.values()) {
                    acc.dropLongPackets(OUTLIER_SPAN_FACTOR, OUTLIER_MIN_SPAN_US);
                }
            }
            long min = Long.MAX_VALUE;
            long max = Long.MIN_VALUE;
            for (Acc acc : accs.values()) {
                if (acc.packets == 0) {
                    continue;
                }
                if (acc.firstUs < min) {
                    min = acc.firstUs;
                }
                if (acc.lastUs > max) {
                    max = acc.lastUs;
                }
            }
            if (min == Long.MAX_VALUE || max <= min) {
                throw new IOException("Event packets have no timestamp span");
            }
            long span = max - min;
            if (span / binUs > MAX_BINS) {
                throw new IOException(String.format(Locale.ROOT,
                        "Bin of %.3f ms would be %,d bins over %s. Use a wider bin.",
                        binUs / 1e3, span / binUs + 1, formatDuration(span)));
            }
            int nBins = (int) (span / binUs) + 1;
            List<Activity> out = new ArrayList<>();
            for (Acc acc : accs.values()) {
                if (acc.events <= 0L) {
                    continue;
                }
                double[] counts = new double[nBins];
                addSpans(counts, min, binUs, acc.startUs.a, acc.endUs.a, acc.counts.a, acc.packets);
                int shownPackets = acc.outliersFiltered ? acc.keptPackets : acc.packets;
                out.add(new Activity(acc.label, acc.streamId, min, binUs, counts,
                        acc.firstUs, acc.lastUs, acc.events, shownPackets,
                        acc.ignoredPackets, acc.ignoredEvents, acc.outlierLimitUs));
            }
            return out;
        }
    }

    private static final class Acc {
        final int streamId;
        final String label;
        final LongList startUs = new LongList();
        final LongList endUs = new LongList();
        final LongList counts = new LongList();
        long wrap;
        long lastEnd = Long.MIN_VALUE;
        long firstUs = Long.MAX_VALUE;
        long lastUs = Long.MIN_VALUE;
        long events;
        int packets;
        boolean outliersFiltered;
        int keptPackets;
        int ignoredPackets;
        long ignoredEvents;
        long outlierLimitUs;

        Acc(int streamId, String label) {
            this.streamId = streamId;
            this.label = label;
        }

        void add(long start, long end, long count) {
            if (count <= 0L) {
                return;
            }
            if (lastEnd != Long.MIN_VALUE && start + wrap < lastEnd - TimestampUnwrapper.WRAP_DETECT_US) {
                wrap += TimestampUnwrapper.UINT32_US;
            }
            start += wrap;
            end += wrap;
            if (end < start && start - end > TimestampUnwrapper.WRAP_DETECT_US) {
                end += TimestampUnwrapper.UINT32_US;
            }
            if (end < start) {
                end = start;
            }
            if (start == 0L && end == 0L) {
                return;
            }
            startUs.add(start);
            endUs.add(end);
            counts.add(count);
            packets++;
            events += count;
            if (start < firstUs) {
                firstUs = start;
            }
            if (end > lastUs) {
                lastUs = end;
            }
            lastEnd = end;
        }

        /** Zero packets whose span is far above the median, and rebuild the kept span. */
        void dropLongPackets(double factor, long minSpanUs) {
            outliersFiltered = true;
            if (packets == 0) {
                return;
            }
            boolean[] drop = longPacketMask(startUs.a, endUs.a, packets, factor, minSpanUs);
            long[] dur = new long[packets];
            for (int i = 0; i < packets; i++) {
                long d = endUs.a[i] - startUs.a[i];
                dur[i] = d > 0L ? d : 0L;
            }
            long[] sorted = Arrays.copyOf(dur, packets);
            Arrays.sort(sorted);
            outlierLimitUs = spanLimit(sorted[(packets - 1) / 2], factor, minSpanUs);
            long first = Long.MAX_VALUE;
            long last = Long.MIN_VALUE;
            long keptEvents = 0L;
            int kept = 0;
            for (int i = 0; i < packets; i++) {
                if (drop[i]) {
                    ignoredPackets++;
                    ignoredEvents += counts.a[i];
                    counts.a[i] = 0L;
                    continue;
                }
                kept++;
                keptEvents += counts.a[i];
                if (startUs.a[i] < first) {
                    first = startUs.a[i];
                }
                if (endUs.a[i] > last) {
                    last = endUs.a[i];
                }
            }
            keptPackets = kept;
            events = keptEvents;
            if (kept > 0) {
                firstUs = first;
                lastUs = last;
            }
        }
    }

    /**
     * True where {@code end - start} exceeds {@code factor} times the median span
     * and {@code minSpanUs}. A camera whose packets are all long keeps them.
     */
    static boolean[] longPacketMask(long[] start, long[] end, int n, double factor, long minSpanUs) {
        boolean[] drop = new boolean[Math.max(0, n)];
        if (n <= 0) {
            return drop;
        }
        long[] dur = new long[n];
        for (int i = 0; i < n; i++) {
            long d = end[i] - start[i];
            dur[i] = d > 0L ? d : 0L;
        }
        long[] sorted = Arrays.copyOf(dur, n);
        Arrays.sort(sorted);
        long limit = spanLimit(sorted[(n - 1) / 2], factor, minSpanUs);
        for (int i = 0; i < n; i++) {
            drop[i] = dur[i] > limit;
        }
        return drop;
    }

    private static long spanLimit(long medianUs, double factor, long minSpanUs) {
        double scaled = medianUs * factor;
        long limit = scaled >= Long.MAX_VALUE ? Long.MAX_VALUE : (long) Math.ceil(scaled);
        if (limit < minSpanUs) {
            limit = minSpanUs;
        }
        return limit;
    }

    private static final class LongList {
        long[] a = new long[1024];
        int n;

        void add(long v) {
            if (n == a.length) {
                a = Arrays.copyOf(a, a.length * 2);
            }
            a[n++] = v;
        }
    }

    static void addSpans(double[] bins, long originUs, long binUs,
            long[] start, long[] end, long[] count, int n) {
        for (int i = 0; i < n; i++) {
            addSpan(bins, originUs, binUs, start[i], end[i], count[i]);
        }
    }

    private static void addSpan(double[] bins, long originUs, long binUs, long start, long end, long count) {
        if (count <= 0L || bins.length == 0 || binUs <= 0L) {
            return;
        }
        if (end <= start) {
            long rel = start - originUs;
            if (rel < 0L) {
                return;
            }
            int b = (int) (rel / binUs);
            if (b >= 0 && b < bins.length) {
                bins[b] += count;
            }
            return;
        }
        long gridEnd = originUs + binUs * (long) bins.length;
        long clip0 = Math.max(start, originUs);
        long clip1 = Math.min(end, gridEnd);
        if (clip1 <= clip0) {
            return;
        }
        double perUs = count / (double) (end - start);
        int b0 = (int) ((clip0 - originUs) / binUs);
        int b1 = (int) ((clip1 - 1L - originUs) / binUs);
        if (b0 < 0) {
            b0 = 0;
        }
        if (b1 >= bins.length) {
            b1 = bins.length - 1;
        }
        for (int b = b0; b <= b1; b++) {
            long bs = originUs + (long) b * binUs;
            long be = bs + binUs;
            long lo = Math.max(clip0, bs);
            long hi = Math.min(clip1, be);
            if (hi > lo) {
                bins[b] += perUs * (hi - lo);
            }
        }
    }

    private static Activity referenceOf(List<Activity> activities) {
        Activity best = activities.get(0);
        for (int i = 1; i < activities.size(); i++) {
            Activity cand = activities.get(i);
            if (cand.events > best.events
                    || (cand.events == best.events && cand.streamId < best.streamId)) {
                best = cand;
            }
        }
        return best;
    }

    private static CameraFit fitReference(Activity reference, double endpointScale) {
        return new CameraFit(reference.label, reference.streamId, true, reference.events, reference.packets,
                reference.firstUs, reference.lastUs, 1.0, 0.0, 0.0, endpointScale,
                0, 0, Double.NaN, Double.NaN, false, new double[0],
                reference.packetsIgnored, reference.eventsIgnored, reference.outlierLimitUs, null);
    }

    private static CameraFit fitOther(Activity reference, Activity other, Options options, long computerSpanUs,
            Progress progress, int percent) {
        double endpoint = endpointScale(other, computerSpanUs);
        long binUs = reference.binUs;
        int maxLagBins = (int) Math.min(Integer.MAX_VALUE, options.maxLagUs / binUs);
        if (maxLagBins < 1) {
            maxLagBins = 1;
        }
        long overlap0 = Math.max(reference.firstUs, other.firstUs);
        long overlap1 = Math.min(reference.lastUs, other.lastUs);
        if (options.rangeStartUs != Long.MIN_VALUE) {
            overlap0 = Math.max(overlap0, options.rangeStartUs);
        }
        if (options.rangeEndUs != Long.MAX_VALUE) {
            overlap1 = Math.min(overlap1, options.rangeEndUs);
        }
        long overlap = overlap1 - overlap0;
        long windowUs = options.windowUs;
        // The window has to move, and it has to sit where both cameras have events.
        // One window covering the whole overlap cannot separate a fixed offset from a clock scale.
        if (overlap < windowUs + 2L * Math.max(binUs, options.stepUs)) {
            return unfinished(other, endpoint, 0, 0, false);
        }
        int windowBins = (int) Math.min(Integer.MAX_VALUE, windowUs / binUs);
        if (windowBins < MIN_ACTIVE_BINS) {
            return unfinished(other, endpoint, 0, 0, false);
        }
        int minOverlap = Math.max(MIN_ACTIVE_BINS, windowBins / 2);
        WindowAccount account = new WindowAccount();
        Placement placed = placeWindows(reference, overlap0, overlap1, windowUs, options);
        account.jumpsFound = placed.jumpsFound;
        account.jumpsInRange = placed.jumpsInRange;
        List<LagSample> samples = account.accepted;
        int tried = 0;
        int saturated = 0;
        double expectedLagUs = 0.0;
        for (long w0 : placed.starts) {
            long w1 = w0 + windowUs;
            long center = w0 + windowUs / 2L;
            tried++;
            if ((tried & 7) == 0 && !report(progress, "Correlating " + other.label, percent)) {
                throw new Cancelled();
            }
            boolean first = samples.isEmpty();
            int radius = -1;
            int centerBin = 0;
            if (options.initialLagLimitUs > 0L) {
                long bandUs = first ? options.initialLagLimitUs : Math.max(options.initialLagLimitUs, FOLLOW_LAG_US);
                radius = (int) Math.min(maxLagBins, bandUs / binUs);
                if (!first) {
                    centerBin = (int) Math.round(expectedLagUs / binUs);
                }
            }
            Peak peak = peakLag(reference, other, w0, w1, maxLagBins, minOverlap,
                    expectedLagUs, first, radius, centerBin);
            if (peak == null) {
                account.noPeak++;
            } else if (peak.saturated) {
                saturated++;
                account.saturated++;
            } else if (peak.correlation < options.minCorrelation) {
                account.belowMin++;
                account.rejected.add(new LagSample(center, peak.lagUs, peak.correlation));
            } else {
                samples.add(new LagSample(center, peak.lagUs, peak.correlation));
                expectedLagUs = peak.lagUs;
            }
        }
        if (samples.size() < 3) {
            return unfinished(other, endpoint, samples.size(), tried, saturated > 0, account);
        }
        samples.sort((a, b) -> Long.compare(a.timeUs, b.timeUs));
        Line line = fitLag(samples, reference.firstUs, options.initialLagLimitUs);
        account.unconstrainedInterceptUs = line.unconstrainedInterceptUs;
        account.interceptHeld = line.interceptHeld;
        double overlapSec = Math.max(0.0, (overlap1 - reference.firstUs) / 1e6);
        double lagAtEnd = line.interceptUs + line.slopeUsPerSec * overlapSec;
        double scale = 1.0 + line.slopeUsPerSec / 1e6;
        double[] shown = new double[]{
            samples.get(0).lagUs,
            samples.get(samples.size() / 2).lagUs,
            samples.get(samples.size() - 1).lagUs
        };
        return new CameraFit(other.label, other.streamId, false, other.events, other.packets,
                other.firstUs, other.lastUs, scale, line.interceptUs, lagAtEnd, endpoint,
                samples.size(), tried, medianCorrelation(samples), line.r2, saturated > 0, shown,
                other.packetsIgnored, other.eventsIgnored, other.outlierLimitUs, account);
    }

    private static CameraFit unfinished(Activity other, double endpoint, int used, int tried,
            boolean saturated, WindowAccount windows) {
        return new CameraFit(other.label, other.streamId, false, other.events, other.packets,
                other.firstUs, other.lastUs, Double.NaN, Double.NaN, Double.NaN, endpoint,
                used, tried, Double.NaN, Double.NaN, saturated, new double[0],
                other.packetsIgnored, other.eventsIgnored, other.outlierLimitUs, windows);
    }

    private static CameraFit unfinished(Activity other, double endpoint, int used, int tried, boolean saturated) {
        return unfinished(other, endpoint, used, tried, saturated, null);
    }

    /** Counts behind the "windows accepted of placed" lines. */
    private static final class WindowAccount {
        int jumpsFound;
        int jumpsInRange;
        int noPeak;
        int belowMin;
        int saturated;
        final List<LagSample> rejected = new ArrayList<>();
        final List<LagSample> accepted = new ArrayList<>();
        /** Unconstrained intercept at the reference start. NaN until a line is fit. */
        double unconstrainedInterceptUs = Double.NaN;
        /** True when that intercept was outside {@link Options#initialLagLimitUs} and the fit was held on the limit. */
        boolean interceptHeld;
    }

    private static final class Placement {
        final long[] starts;
        final int jumpsFound;
        final int jumpsInRange;

        Placement(long[] starts, int jumpsFound, int jumpsInRange) {
            this.starts = starts;
            this.jumpsFound = jumpsFound;
            this.jumpsInRange = jumpsInRange;
        }
    }

    /**
     * Window starts inside {@code [overlap0, overlap1)}. A fixed step, or one
     * window per reference activity jump, skipping jumps closer than the step.
     */
    private static Placement placeWindows(Activity reference, long overlap0, long overlap1,
            long windowUs, Options options) {
        if (!options.activityJumpsOnly) {
            long step = Math.max(reference.binUs, options.stepUs);
            int cap = (int) Math.min(1_000_000L, (overlap1 - overlap0) / step + 2L);
            long[] starts = new long[Math.max(1, cap)];
            int n = 0;
            long w0 = overlap0;
            while (w0 + windowUs <= overlap1 && n < starts.length) {
                starts[n++] = w0;
                if (w0 > Long.MAX_VALUE - step) {
                    break;
                }
                long next = w0 + step;
                if (next <= w0) {
                    break;
                }
                w0 = next;
            }
            long[] used = n == starts.length ? starts : Arrays.copyOf(starts, n);
            return new Placement(used, 0, 0);
        }
        long[] jumps = activityJumpTimes(reference, options);
        long step = Math.max(reference.binUs, options.stepUs);
        long[] starts = new long[jumps.length];
        int n = 0;
        int inRange = 0;
        long prevJump = Long.MIN_VALUE;
        long prevW0 = Long.MIN_VALUE;
        for (long t : jumps) {
            if (t < overlap0 || t >= overlap1) {
                continue;
            }
            inRange++;
            if (prevJump != Long.MIN_VALUE && t - prevJump < step) {
                continue;
            }
            long w0 = t - windowUs / 2L;
            if (w0 < overlap0) {
                w0 = overlap0;
            }
            if (w0 + windowUs > overlap1) {
                w0 = overlap1 - windowUs;
            }
            if (w0 < overlap0 || w0 == prevW0) {
                continue;
            }
            starts[n++] = w0;
            prevJump = t;
            prevW0 = w0;
        }
        return new Placement(Arrays.copyOf(starts, n), jumps.length, inRange);
    }

    /** Coarse landings on the reference log-relative trace, in file timestamp microseconds. */
    static long[] activityJumpTimes(Activity activity, Options options) {
        float[] rates = logRelativeRates(activity.counts, activity.binUs);
        if (rates == null) {
            return new long[0];
        }
        if (options.activityJumpHighpass) {
            rates = SparklineHighpass.apply(rates);
        }
        long durationUs = rates.length * activity.binUs;
        List<ActivityJump.Hit> hits = ActivityJump.hits(rates, activity.originUs, durationUs,
                options.activityJumpThreshold);
        long[] times = new long[hits.size()];
        for (int i = 0; i < times.length; i++) {
            times[i] = hits.get(i).coarseUs;
        }
        return times;
    }

    /**
     * 0–1 log rate, 5th–98th percentile of occupied bins. Same mapping as the
     * playback sparkline, on this measurement's own bins.
     */
    private static float[] logRelativeRates(double[] counts, long binUs) {
        if (counts == null || counts.length < 2 || binUs <= 0L) {
            return null;
        }
        double binS = binUs / 1e6;
        int n = counts.length;
        double[] hz = new double[n];
        double[] logs = new double[n];
        int nLog = 0;
        double maxHz = 0.0;
        for (int i = 0; i < n; i++) {
            hz[i] = counts[i] / binS;
            if (hz[i] > maxHz) {
                maxHz = hz[i];
            }
            if (hz[i] > 0.0) {
                logs[nLog++] = Math.log10(Math.max(hz[i], SPARKLINE_LOG_FLOOR_HZ));
            }
        }
        if (nLog == 0 || maxHz <= 0.0) {
            return null;
        }
        Arrays.sort(logs, 0, nLog);
        int pLow = Math.min(nLog - 1, Math.max(0, (int) (0.05 * nLog)));
        int pHigh = Math.min(nLog - 1, Math.max(pLow + 1, (int) Math.ceil(0.98 * nLog) - 1));
        double logMin = logs[pLow];
        double logMax = logs[pHigh];
        if (logMax <= logMin) {
            logMin = 0.0;
            logMax = Math.log10(Math.max(maxHz, SPARKLINE_LOG_FLOOR_HZ));
        }
        if (logMax <= logMin) {
            return null;
        }
        double span = logMax - logMin;
        float[] out = new float[n];
        for (int i = 0; i < n; i++) {
            if (hz[i] <= 0.0) {
                continue;
            }
            float v = (float) ((Math.log10(Math.max(hz[i], SPARKLINE_LOG_FLOOR_HZ)) - logMin) / span);
            if (v < 0f) {
                v = 0f;
            } else if (v > 1f) {
                v = 1f;
            }
            out[i] = v;
        }
        return out;
    }

    private static final class LagSample {
        final long timeUs;
        final double lagUs;
        final double correlation;

        LagSample(long timeUs, double lagUs, double correlation) {
            this.timeUs = timeUs;
            this.lagUs = lagUs;
            this.correlation = correlation;
        }
    }

    private static final class Peak {
        final double lagUs;
        final double correlation;
        final boolean saturated;

        Peak(double lagUs, double correlation, boolean saturated) {
            this.lagUs = lagUs;
            this.correlation = correlation;
            this.saturated = saturated;
        }
    }

    private static final class Line {
        final double interceptUs;
        final double slopeUsPerSec;
        final double r2;
        final double unconstrainedInterceptUs;
        final boolean interceptHeld;

        Line(double interceptUs, double slopeUsPerSec, double r2) {
            this(interceptUs, slopeUsPerSec, r2, interceptUs, false);
        }

        Line(double interceptUs, double slopeUsPerSec, double r2,
                double unconstrainedInterceptUs, boolean interceptHeld) {
            this.interceptUs = interceptUs;
            this.slopeUsPerSec = slopeUsPerSec;
            this.r2 = r2;
            this.unconstrainedInterceptUs = unconstrainedInterceptUs;
            this.interceptHeld = interceptHeld;
        }
    }

    /**
     * Lag is how much later {@code other}'s timestamps are than {@code reference}
     * for the same burst. Positive lag means {@code other} is ahead.
     * Periodic activity has a peak every period. The first window prefers the
     * peak nearest zero (clocks are aligned at the start). Later windows stay
     * near {@code expectedLagUs}.
     *
     * @param restrictedRadius bins either side of {@code restrictedCenterBin}.
     *        Negative searches the full ±{@code maxLagBins} range.
     */
    private static Peak peakLag(Activity reference, Activity other, long w0, long w1,
            int maxLagBins, int minOverlap, double expectedLagUs, boolean preferSmallLag,
            int restrictedRadius, int restrictedCenterBin) {
        long binUs = reference.binUs;
        int i0 = binIndex(reference.originUs, binUs, w0);
        int i1 = binIndex(reference.originUs, binUs, w1);
        if (i0 < 0) {
            i0 = 0;
        }
        if (i1 > reference.counts.length) {
            i1 = reference.counts.length;
        }
        int[] aRange = validRange(reference);
        int[] bRange = validRange(other);
        if (i0 < aRange[0]) {
            i0 = aRange[0];
        }
        if (i1 > aRange[1]) {
            i1 = aRange[1];
        }
        if (i1 - i0 < minOverlap || occupied(reference.counts, i0, i1) < MIN_ACTIVE_BINS) {
            return null;
        }
        int originDelta = 0;
        if (other.originUs != reference.originUs) {
            long delta = reference.originUs - other.originUs;
            if (delta % binUs != 0L) {
                return null;
            }
            originDelta = (int) (delta / binUs);
        }
        int j0 = i0 + originDelta;
        int j1 = i1 + originDelta;
        if (j0 < bRange[0]) {
            j0 = bRange[0];
        }
        if (j1 > bRange[1]) {
            j1 = bRange[1];
        }
        if (j1 - j0 < MIN_ACTIVE_BINS || occupied(other.counts, j0, j1) < MIN_ACTIVE_BINS) {
            return null;
        }
        int bestLag = 0;
        double best = Double.NEGATIVE_INFINITY;
        boolean any = false;
        int fromLag = -maxLagBins;
        int toLag = maxLagBins;
        boolean restricted = restrictedRadius >= 0;
        if (restricted) {
            fromLag = restrictedCenterBin - restrictedRadius;
            toLag = restrictedCenterBin + restrictedRadius;
            if (fromLag < -maxLagBins) {
                fromLag = -maxLagBins;
            }
            if (toLag > maxLagBins) {
                toLag = maxLagBins;
            }
        }
        double[] corr = new double[maxLagBins * 2 + 1];
        Arrays.fill(corr, Double.NaN);
        for (int lag = fromLag; lag <= toLag; lag++) {
            double c = correlate(reference.counts, i0, i1, aRange[0], aRange[1],
                    other.counts, bRange[0], bRange[1], lag + originDelta, minOverlap);
            corr[lag + maxLagBins] = c;
            if (!Double.isNaN(c) && c > best) {
                best = c;
                bestLag = lag;
                any = true;
            }
        }
        if (!any) {
            return null;
        }
        int chosen = bestLag;
        boolean saturated;
        if (restricted) {
            // The band is already the constraint. A hit on its edge is the max-lag
            // warning only when that band was the full search.
            saturated = restrictedRadius > 0 && (bestLag == fromLag || bestLag == toLag)
                    && fromLag == -maxLagBins && toLag == maxLagBins;
        } else {
            double targetUs = preferSmallLag ? 0.0 : expectedLagUs;
            double band = preferSmallLag ? 0.10 : 0.05;
            double chosenDist = Double.POSITIVE_INFINITY;
            boolean found = false;
            for (int lag = -maxLagBins; lag <= maxLagBins; lag++) {
                double c = corr[lag + maxLagBins];
                if (Double.isNaN(c) || c < best - band) {
                    continue;
                }
                if (!isLocalPeak(corr, lag + maxLagBins)) {
                    continue;
                }
                double dist = Math.abs(lag * (double) binUs - targetUs);
                if (!found || dist < chosenDist) {
                    found = true;
                    chosen = lag;
                    chosenDist = dist;
                }
            }
            if (!found) {
                chosen = bestLag;
            }
            saturated = chosen == -maxLagBins || chosen == maxLagBins;
        }
        double frac = 0.0;
        int at = chosen + maxLagBins;
        if (!saturated && at > 0 && at + 1 < corr.length && !Double.isNaN(corr[at - 1]) && !Double.isNaN(corr[at + 1])) {
            double ym = corr[at - 1];
            double y0 = corr[at];
            double yp = corr[at + 1];
            double den = ym - 2.0 * y0 + yp;
            if (den != 0.0) {
                frac = 0.5 * (ym - yp) / den;
                if (frac > 1.0) {
                    frac = 1.0;
                } else if (frac < -1.0) {
                    frac = -1.0;
                }
            }
        }
        return new Peak((chosen + frac) * binUs, corr[at], saturated);
    }

    private static boolean isLocalPeak(double[] corr, int at) {
        double c = corr[at];
        if (Double.isNaN(c)) {
            return false;
        }
        if (at > 0 && !Double.isNaN(corr[at - 1]) && corr[at - 1] > c) {
            return false;
        }
        if (at + 1 < corr.length && !Double.isNaN(corr[at + 1]) && corr[at + 1] > c) {
            return false;
        }
        return true;
    }

    /** Bins that overlap this camera's own first and last timestamp. Padding stays outside. */
    private static int[] validRange(Activity activity) {
        int n = activity.counts.length;
        if (n == 0 || activity.firstUs == Long.MAX_VALUE) {
            return new int[]{0, 0};
        }
        int lo = binIndex(activity.originUs, activity.binUs, activity.firstUs);
        long endSample = activity.lastUs > activity.firstUs ? activity.lastUs - 1L : activity.firstUs;
        int hi = binIndex(activity.originUs, activity.binUs, endSample) + 1;
        if (lo < 0) {
            lo = 0;
        }
        if (hi > n) {
            hi = n;
        }
        if (hi < lo) {
            hi = lo;
        }
        return new int[]{lo, hi};
    }

    private static int occupied(double[] bins, int i0, int i1) {
        if (i0 < 0) {
            i0 = 0;
        }
        if (i1 > bins.length) {
            i1 = bins.length;
        }
        int n = 0;
        for (int i = i0; i < i1; i++) {
            if (bins[i] > 0.0) {
                n++;
            }
        }
        return n;
    }

    private static int binIndex(long originUs, long binUs, long timeUs) {
        long rel = timeUs - originUs;
        if (rel <= 0L) {
            return rel < 0L ? -1 : 0;
        }
        return (int) (rel / binUs);
    }

    static double correlate(double[] a, int i0, int i1, int aLo, int aHi,
            double[] b, int bLo, int bHi, int lag, int minOverlap) {
        int start = i0;
        int end = i1;
        if (start < aLo) {
            start = aLo;
        }
        if (end > aHi) {
            end = aHi;
        }
        if (start + lag < bLo) {
            start = bLo - lag;
        }
        if (end + lag > bHi) {
            end = bHi - lag;
        }
        if (start < 0) {
            start = 0;
        }
        if (end > a.length) {
            end = a.length;
        }
        if (start + lag < 0 || end + lag > b.length) {
            return Double.NaN;
        }
        int n = end - start;
        if (n < minOverlap) {
            return Double.NaN;
        }
        double sumA = 0.0;
        double sumB = 0.0;
        for (int i = start; i < end; i++) {
            sumA += a[i];
            sumB += b[i + lag];
        }
        double meanA = sumA / n;
        double meanB = sumB / n;
        double num = 0.0;
        double sa = 0.0;
        double sb = 0.0;
        for (int i = start; i < end; i++) {
            double da = a[i] - meanA;
            double db = b[i + lag] - meanB;
            num += da * db;
            sa += da * da;
            sb += db * db;
        }
        if (sa <= 0.0 || sb <= 0.0) {
            return Double.NaN;
        }
        return num / Math.sqrt(sa * sb);
    }

    /**
     * Lag in microseconds versus seconds after {@code t0Us}.
     * {@code interceptLimitUs} &gt; 0 holds the intercept inside ± that many
     * microseconds. That intercept is the lag at {@code t0Us}, the reference
     * camera's first timestamp.
     */
    private static Line fitLag(List<LagSample> samples, long t0Us, long interceptLimitUs) {
        double sw = 0.0;
        double swt = 0.0;
        double swl = 0.0;
        double swtt = 0.0;
        double swtl = 0.0;
        for (LagSample s : samples) {
            double w = sampleWeight(s);
            double t = (s.timeUs - t0Us) / 1e6;
            sw += w;
            swt += w * t;
            swl += w * s.lagUs;
            swtt += w * t * t;
            swtl += w * t * s.lagUs;
        }
        if (sw <= 0.0) {
            return new Line(0.0, 0.0, Double.NaN);
        }
        double den = sw * swtt - swt * swt;
        double intercept;
        double slope;
        if (Math.abs(den) < 1e-12) {
            intercept = swl / sw;
            slope = 0.0;
        } else {
            slope = (sw * swtl - swt * swl) / den;
            intercept = (swl * swtt - swt * swtl) / den;
        }
        if (interceptLimitUs > 0L && Math.abs(intercept) > interceptLimitUs) {
            double capped = Math.copySign((double) interceptLimitUs, intercept);
            double heldTt = 0.0;
            double heldTr = 0.0;
            for (LagSample s : samples) {
                double w = sampleWeight(s);
                double t = (s.timeUs - t0Us) / 1e6;
                heldTt += w * t * t;
                heldTr += w * t * (s.lagUs - capped);
            }
            double heldSlope = heldTt < 1e-12 ? 0.0 : heldTr / heldTt;
            return new Line(capped, heldSlope, lagR2(samples, t0Us, capped, heldSlope), intercept, true);
        }
        return new Line(intercept, slope, lagR2(samples, t0Us, intercept, slope), intercept, false);
    }

    private static double sampleWeight(LagSample s) {
        double w = Math.max(0.0, s.correlation);
        return w == 0.0 ? 1.0 : w;
    }

    private static double lagR2(List<LagSample> samples, long t0Us, double intercept, double slope) {
        double sw = 0.0;
        double swl = 0.0;
        for (LagSample s : samples) {
            double w = sampleWeight(s);
            sw += w;
            swl += w * s.lagUs;
        }
        if (sw <= 0.0) {
            return Double.NaN;
        }
        double mean = swl / sw;
        double ssTot = 0.0;
        double ssRes = 0.0;
        for (LagSample s : samples) {
            double w = sampleWeight(s);
            double t = (s.timeUs - t0Us) / 1e6;
            double pred = intercept + slope * t;
            double d = s.lagUs - mean;
            double r = s.lagUs - pred;
            ssTot += w * d * d;
            ssRes += w * r * r;
        }
        return ssTot <= 0.0 ? 1.0 : 1.0 - ssRes / ssTot;
    }

    private static double maxCorrelation(List<LagSample> samples) {
        double best = Double.NEGATIVE_INFINITY;
        for (LagSample s : samples) {
            if (s.correlation > best) {
                best = s.correlation;
            }
        }
        return samples.isEmpty() ? Double.NaN : best;
    }

    private static double medianCorrelation(List<LagSample> samples) {
        double[] v = new double[samples.size()];
        for (int i = 0; i < samples.size(); i++) {
            v[i] = samples.get(i).correlation;
        }
        Arrays.sort(v);
        int n = v.length;
        if (n == 0) {
            return Double.NaN;
        }
        if ((n & 1) == 1) {
            return v[n / 2];
        }
        return 0.5 * (v[n / 2 - 1] + v[n / 2]);
    }

    private static double endpointScale(Activity activity, long computerSpanUs) {
        if (computerSpanUs <= 0L) {
            return Double.NaN;
        }
        long span = activity.lastUs - activity.firstUs;
        if (span <= 0L) {
            return Double.NaN;
        }
        return span / (double) computerSpanUs;
    }

    private static void appendWindowAccount(StringBuilder sb, CameraFit camera, Options options, CameraFit reference) {
        sb.append(String.format(Locale.ROOT,
                "  windows %d accepted of %d placed",
                camera.windowsUsed, camera.windowsTried));
        if (!Double.isNaN(camera.medianCorrelation)) {
            sb.append(String.format(Locale.ROOT,
                    ", median correlation of the accepted windows %.3f", camera.medianCorrelation));
        }
        if (camera.rateWasFit()) {
            sb.append(String.format(Locale.ROOT, ", R2 %.3f", camera.fitR2));
        }
        sb.append('\n');
        sb.append("  A window is accepted when its best lag peak reaches the minimum correlation.\n");
        if (camera.rateWasFit()) {
            sb.append("  R2 describes the lag-versus-time line. The activity match is the correlation.\n");
        }
        WindowAccount account = camera.windows;
        if (account == null) {
            return;
        }
        if (options.activityJumpsOnly) {
            sb.append(String.format(Locale.ROOT,
                    "  activity jumps on the reference: %d found, %d inside the clip, %d placed at least one step apart\n",
                    account.jumpsFound, account.jumpsInRange, camera.windowsTried));
        }
        if (account.belowMin > 0) {
            sb.append(String.format(Locale.ROOT,
                    "  %d peaks were below the minimum correlation (best %.3f, median %.3f)\n",
                    account.belowMin, maxCorrelation(account.rejected), medianCorrelation(account.rejected)));
        }
        if (account.noPeak > 0) {
            sb.append(String.format(Locale.ROOT,
                    "  %d windows had no usable peak\n", account.noPeak));
        }
        if (account.saturated > 0) {
            sb.append(String.format(Locale.ROOT,
                    "  %d windows sat on the edge of the lag search and were left out\n", account.saturated));
        }
        appendAcceptedWindows(sb, account, options, reference);
    }

    private static void appendAcceptedWindows(StringBuilder sb, WindowAccount account, Options options,
            CameraFit reference) {
        List<LagSample> accepted = account.accepted;
        int n = accepted.size();
        if (n == 0) {
            return;
        }
        boolean fromIn = options.rangeStartUs != Long.MIN_VALUE;
        long origin = fromIn ? options.rangeStartUs
                : (reference != null ? reference.firstUs : 0L);
        String from = fromIn ? "the IN marker" : "the reference start";
        int[] show;
        if (n <= 8) {
            show = new int[n];
            for (int i = 0; i < n; i++) {
                show[i] = i;
            }
            sb.append("  accepted windows, time from ").append(from).append(", lag, correlation:\n");
        } else {
            show = new int[]{0, n / 2, n - 1};
            sb.append("  accepted windows, time from ").append(from)
                    .append(", lag, correlation (first, middle, and last of ")
                    .append(n).append("):\n");
        }
        for (int i : show) {
            LagSample s = accepted.get(i);
            long dt = s.timeUs - origin;
            String when = dt >= 0L ? formatDuration(dt) : formatSignedUs(dt);
            sb.append(String.format(Locale.ROOT, "    %s, lag %s, correlation %.3f\n",
                    when, formatSignedUs(s.lagUs), s.correlation));
        }
    }

    /**
     * Offset at start is the fitted lag at the reference camera's first timestamp.
     * When the dialog limit is on, that lag is held inside the limit. The IN
     * marker only selects the correlated interval.
     */
    private static void appendOffsetMeaning(StringBuilder sb, CameraFit camera, Options options, CameraFit reference) {
        if (!camera.rateWasFit() || options.initialLagLimitUs <= 0L || reference == null) {
            return;
        }
        sb.append("  Offset at start is the fitted line at the reference camera's first timestamp, held inside ±")
                .append(formatSignedUs(options.initialLagLimitUs).substring(1))
                .append(".\n");
        if (camera.windows != null && camera.windows.interceptHeld) {
            sb.append("  The unconstrained line at that start was ")
                    .append(formatSignedUs(camera.windows.unconstrainedInterceptUs))
                    .append(". The IN marker does not move this limit.\n");
        }
    }

    /**
     * Lags the dialog plots. Time is seconds after the reference camera's first
     * timestamp. Lag is milliseconds. The fit is the line that the correction uses,
     * from time 0 to {@link #fitTime1Sec}.
     */
    public static final class LagSeries {
        public final String label;
        public final double[] acceptedTimeSec;
        public final double[] acceptedLagMs;
        /** Peaks below the minimum correlation. Same units as the accepted arrays. */
        public final double[] otherTimeSec;
        public final double[] otherLagMs;
        public final boolean hasFit;
        public final double fitTime1Sec;
        public final double fitLag0Ms;
        public final double fitLag1Ms;

        LagSeries(String label, double[] acceptedTimeSec, double[] acceptedLagMs,
                double[] otherTimeSec, double[] otherLagMs, boolean hasFit,
                double fitTime1Sec, double fitLag0Ms, double fitLag1Ms) {
            this.label = label;
            this.acceptedTimeSec = acceptedTimeSec;
            this.acceptedLagMs = acceptedLagMs;
            this.otherTimeSec = otherTimeSec;
            this.otherLagMs = otherLagMs;
            this.hasFit = hasFit;
            this.fitTime1Sec = fitTime1Sec;
            this.fitLag0Ms = fitLag0Ms;
            this.fitLag1Ms = fitLag1Ms;
        }
    }

    /** One series per non-reference camera that produced a lag. Empty when nothing was measured. */
    public static List<LagSeries> lagSeries(Result result) {
        if (result == null) {
            return List.of();
        }
        CameraFit reference = null;
        for (CameraFit camera : result.cameras) {
            if (camera.reference) {
                reference = camera;
                break;
            }
        }
        if (reference == null) {
            return List.of();
        }
        List<LagSeries> out = new ArrayList<>();
        for (CameraFit camera : result.cameras) {
            LagSeries series = lagSeries(reference, camera);
            if (series != null) {
                out.add(series);
            }
        }
        return out;
    }

    private static LagSeries lagSeries(CameraFit reference, CameraFit camera) {
        if (camera.reference || camera.windows == null) {
            return null;
        }
        if (camera.windows.accepted.isEmpty() && camera.windows.rejected.isEmpty()) {
            return null;
        }
        double[] acceptedTime = sampleTimesSec(camera.windows.accepted, reference.firstUs);
        double[] acceptedLag = sampleLagsMs(camera.windows.accepted);
        double[] otherTime = sampleTimesSec(camera.windows.rejected, reference.firstUs);
        double[] otherLag = sampleLagsMs(camera.windows.rejected);
        double tMax = 1.0;
        for (double t : acceptedTime) {
            tMax = Math.max(tMax, t);
        }
        for (double t : otherTime) {
            tMax = Math.max(tMax, t);
        }
        boolean hasFit = camera.rateWasFit();
        double fitLag0 = 0.0;
        double fitLag1 = 0.0;
        double t1 = tMax;
        if (hasFit) {
            fitLag0 = camera.offsetAtStartUs / 1e3;
            double slopeUsPerSec = (camera.scaleVsReference - 1.0) * 1e6;
            if (Math.abs(slopeUsPerSec) > 1e-9) {
                double overlapSec = (camera.lagAtEndUs - camera.offsetAtStartUs) / slopeUsPerSec;
                if (Double.isFinite(overlapSec) && overlapSec > t1 && overlapSec < t1 + 24.0 * 3600.0) {
                    t1 = overlapSec;
                }
            }
            fitLag1 = (camera.offsetAtStartUs + slopeUsPerSec * t1) / 1e3;
        }
        return new LagSeries(shortName(camera.label), acceptedTime, acceptedLag, otherTime, otherLag,
                hasFit, t1, fitLag0, fitLag1);
    }

    private static double[] sampleTimesSec(List<LagSample> samples, long originUs) {
        double[] t = new double[samples.size()];
        for (int i = 0; i < samples.size(); i++) {
            t[i] = (samples.get(i).timeUs - originUs) / 1e6;
        }
        return t;
    }

    private static double[] sampleLagsMs(List<LagSample> samples) {
        double[] y = new double[samples.size()];
        for (int i = 0; i < samples.size(); i++) {
            y[i] = samples.get(i).lagUs / 1e3;
        }
        return y;
    }

    private static void appendMarkerNote(StringBuilder sb, List<CameraFit> fits, Options options) {
        if (!options.clipToMarkers && options.rangeStartUs == Long.MIN_VALUE && options.rangeEndUs == Long.MAX_VALUE) {
            return;
        }
        long refFirst = 0L;
        boolean haveRef = false;
        for (CameraFit c : fits) {
            if (c.reference) {
                refFirst = c.firstUs;
                haveRef = true;
                break;
            }
        }
        boolean haveIn = options.rangeStartUs != Long.MIN_VALUE;
        boolean haveOut = options.rangeEndUs != Long.MAX_VALUE;
        if (!haveIn && !haveOut) {
            sb.append("IN and OUT were not set on the open recording, so the whole overlap was used.\n");
            return;
        }
        if (haveIn) {
            sb.append("Clipped from the IN marker");
            if (haveRef) {
                sb.append(" (")
                        .append(formatSignedUs((double) (options.rangeStartUs - refFirst)))
                        .append(" from the reference camera's first timestamp)");
            }
        }
        if (haveOut) {
            if (haveIn) {
                sb.append(" to the OUT marker");
            } else {
                sb.append("Clipped through the OUT marker");
            }
            if (haveRef) {
                sb.append(" (")
                        .append(formatSignedUs((double) (options.rangeEndUs - refFirst)))
                        .append(" from the reference camera's first timestamp)");
            }
        } else if (haveIn) {
            sb.append(" through the end of the overlap");
        }
        sb.append(".\n");
    }

    private static void appendOverlapNote(StringBuilder sb, CameraFit reference, CameraFit other) {
        if (reference == null || other == null || other.reference) {
            return;
        }
        long start = Math.max(reference.firstUs, other.firstUs);
        long end = Math.min(reference.lastUs, other.lastUs);
        if (end <= start) {
            sb.append("  no overlapping timestamps\n");
            return;
        }
        long refAfter = reference.lastUs - end;
        long otherAfter = other.lastUs - end;
        long refBefore = start - reference.firstUs;
        long otherBefore = start - other.firstUs;
        if (refAfter < 1_000_000L && otherAfter < 1_000_000L
                && refBefore < 1_000_000L && otherBefore < 1_000_000L) {
            return;
        }
        sb.append(String.format(Locale.ROOT, "  overlap used: %s\n", formatDuration(end - start)));
        if (refAfter >= 1_000_000L) {
            sb.append(String.format(Locale.ROOT,
                    "  reference continues %s after the overlap; that part is not correlated\n",
                    formatDuration(refAfter)));
        }
        if (otherAfter >= 1_000_000L) {
            sb.append(String.format(Locale.ROOT,
                    "  this camera continues %s after the overlap; that part is not correlated\n",
                    formatDuration(otherAfter)));
        }
    }

    private static String formatReport(File file, String referenceLabel, long computerSpanUs, String computerNote,
            List<CameraFit> fits, Options options) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("Clock drift\n");
        if (file != null) {
            sb.append(file.getAbsolutePath()).append('\n');
        }
        sb.append('\n');
        sb.append("Cross-correlation compares packet activity (events per ")
                .append(String.format(Locale.ROOT, "%.3f ms", options.binUs / 1e3))
                .append(" bin). Windows are ")
                .append(formatSetting(options.windowUs));
        long overlapUs = options.windowUs - options.stepUs;
        if (overlapUs > 0L) {
            sb.append(" with ").append(formatSetting(overlapUs)).append(" overlap");
        } else {
            sb.append(", stepped by ").append(formatSetting(options.stepUs));
        }
        sb.append(", lag search ±")
                .append(String.format(Locale.ROOT, "%.1f s", options.maxLagUs / 1e6))
                .append(".\n");
        sb.append("Each window lies entirely inside the time both cameras have events.\n");
        appendMarkerNote(sb, fits, options);
        if (options.initialLagLimitUs > 0L) {
            sb.append("The fitted lag at the reference camera's first timestamp is held inside ±")
                    .append(formatSignedUs(options.initialLagLimitUs).substring(1))
                    .append(". The first window searches only that far from zero lag. Later windows stay within ")
                    .append(formatSignedUs(FOLLOW_LAG_US).substring(1))
                    .append(" of the previous lag.\n");
        }
        if (options.activityJumpsOnly) {
            sb.append(String.format(Locale.ROOT,
                    "Windows are centered on reference activity jumps (sparkline rise %.2f%s), at least %s apart.\n",
                    options.activityJumpThreshold,
                    options.activityJumpHighpass ? ", high-pass" : "",
                    formatSetting(options.stepUs)));
        }
        if (options.ignoreOutlierPackets) {
            sb.append(String.format(Locale.ROOT,
                    "Packets longer than %.0f times the median packet span, and at least %s, are left out.\n",
                    OUTLIER_SPAN_FACTOR, formatDuration(OUTLIER_MIN_SPAN_US)));
        }
        sb.append("Reference camera (most events): ").append(referenceLabel).append('\n');
        sb.append(computerNote).append('\n');
        sb.append('\n');
        boolean anyFit = false;
        CameraFit referenceFit = null;
        for (CameraFit c : fits) {
            if (c.reference) {
                referenceFit = c;
            }
            sb.append(c.label).append('\n');
            sb.append(String.format(Locale.ROOT, "  events %,d in %,d packets, span %s\n",
                    c.events, c.packets, formatDuration(c.lastUs - c.firstUs)));
            if (c.packetsIgnored > 0) {
                sb.append(String.format(Locale.ROOT,
                        "  left out %,d packets (%,d events) longer than %s\n",
                        c.packetsIgnored, c.eventsIgnored, formatDuration(c.outlierLimitUs)));
            }
            if (c.reference) {
                sb.append("  cross-correlation reference (scale 1)\n");
            } else if (c.rateWasFit()) {
                anyFit = true;
                sb.append(String.format(Locale.ROOT,
                        "  scale versus reference: %.8f (%s)\n",
                        c.scaleVsReference, ppm(c.scaleVsReference)));
                sb.append(String.format(Locale.ROOT,
                        "  offset at start: %s\n", formatSignedUs(c.offsetAtStartUs)));
                sb.append(String.format(Locale.ROOT,
                        "  lag at end of overlap: %s\n", formatSignedUs(c.lagAtEndUs)));
                if (options.rangeStartUs != Long.MIN_VALUE && referenceFit != null) {
                    double sec = (options.rangeStartUs - referenceFit.firstUs) / 1e6;
                    double lagAtIn = c.offsetAtStartUs + (c.scaleVsReference - 1.0) * 1e6 * sec;
                    sb.append(String.format(Locale.ROOT,
                            "  lag at IN marker: %s\n", formatSignedUs(lagAtIn)));
                }
                appendWindowAccount(sb, c, options, referenceFit);
                appendOffsetMeaning(sb, c, options, referenceFit);
                if (c.fitR2 < 0.5 && Math.abs(c.scaleVsReference - 1.0) > 1e-5) {
                    sb.append("  The lag is not a straight line, so one scale is only an average.\n");
                }
            } else if (c.windowsTried == 0 && options.activityJumpsOnly) {
                sb.append("  No activity-jump window fit inside the overlap. Lower the jump rise, shorten the window, or turn jumps off.\n");
            } else if (c.windowsTried == 0) {
                sb.append("  The overlap is shorter than one window plus two steps. Shorten the window and the step.\n");
            } else {
                sb.append(String.format(Locale.ROOT,
                        "  cross-correlation did not fit a rate (%d of %d windows).\n",
                        c.windowsUsed, c.windowsTried));
                appendWindowAccount(sb, c, options, referenceFit);
                sb.append("  Widen Max lag, lengthen the window, or lower the minimum correlation.\n");
            }
            if (c.lagSearchSaturated) {
                sb.append("  Some windows sat on the lag limit. Raise Max lag and measure again.\n");
            }
            appendOverlapNote(sb, referenceFit, c);
            if (!Double.isNaN(c.endpointScaleVsComputer)) {
                double gapUs = computerSpanUs - (double) (c.lastUs - c.firstUs);
                sb.append(String.format(Locale.ROOT,
                        "  filename-to-modification minus timestamp span: %s. "
                                + "That difference is time before the first event and after the last, so it is not a clock rate.\n",
                        formatSignedUs(gapUs)));
            }
            sb.append('\n');
        }
        if (!anyFit) {
            sb.append("No camera produced a cross-correlation rate.\n");
            return wrapReport(sb.toString());
        }
        String referenceName = shortName(referenceLabel);
        for (CameraFit c : fits) {
            if (!c.rateWasFit()) {
                continue;
            }
            String direction = c.scaleVsReference < 1.0 ? "slow" : "fast";
            String start = c.offsetAtStartUs >= 0.0 ? "after" : "before";
            String end = c.lagAtEndUs < 0.0 ? "earlier" : "later";
            sb.append("Conclusion: ").append(shortName(c.label)).append(" is ")
                    .append(ppm(c.scaleVsReference)).append(' ').append(direction)
                    .append(" versus ").append(referenceName)
                    .append(". The fitted line at the reference start is ")
                    .append(formatAbsUs(c.offsetAtStartUs)).append(' ').append(start)
                    .append(" the reference. At the end of the overlap its timestamps are ")
                    .append(formatAbsUs(c.lagAtEndUs)).append(' ').append(end).append(".\n");
        }
        sb.append("  corrected = referenceFirst + (timestamp - referenceFirst - offset) / scale\n\n");
        sb.append("Save corrected copy writes a new file with that map applied to packet times and to event, frame, and IMU timestamps. ");
        sb.append(referenceName).append(" is copied unchanged.\n");
        return wrapReport(sb.toString());
    }

    /** Wrap each line to {@link #REPORT_WIDTH}. Continuation lines keep a hanging indent. */
    public static String wrapReport(String text) {
        if (text == null || text.isEmpty()) {
            return text == null ? "" : text;
        }
        StringBuilder out = new StringBuilder(text.length() + 64);
        int start = 0;
        for (int i = 0; i <= text.length(); i++) {
            if (i == text.length() || text.charAt(i) == '\n') {
                wrapLine(out, text.substring(start, i), REPORT_WIDTH);
                if (i < text.length()) {
                    out.append('\n');
                }
                start = i + 1;
            }
        }
        return out.toString();
    }

    private static void wrapLine(StringBuilder out, String line, int width) {
        if (line.length() <= width) {
            out.append(line);
            return;
        }
        int indent = 0;
        while (indent < line.length() && line.charAt(indent) == ' ') {
            indent++;
        }
        int hangCount = indent == 0 ? 2 : Math.min(indent + 2, width / 2);
        String hang = " ".repeat(hangCount);
        int pos = 0;
        boolean first = true;
        while (pos < line.length()) {
            int room = first ? width : width - hang.length();
            if (room < 8) {
                room = 8;
            }
            if (pos + room >= line.length()) {
                if (!first) {
                    out.append(hang);
                }
                out.append(line.substring(pos));
                return;
            }
            int breakAt = line.lastIndexOf(' ', pos + room);
            if (breakAt <= pos) {
                breakAt = Math.min(line.length(), pos + room);
            }
            if (!first) {
                out.append(hang);
            }
            out.append(line.substring(pos, breakAt).stripTrailing());
            pos = breakAt;
            while (pos < line.length() && line.charAt(pos) == ' ') {
                pos++;
            }
            if (pos < line.length()) {
                out.append('\n');
            }
            first = false;
        }
    }

    static String shortName(String label) {
        if (label == null || label.isEmpty()) {
            return "the reference";
        }
        int colon = label.indexOf(": ");
        String name = colon >= 0 ? label.substring(colon + 2) : label;
        int paren = name.lastIndexOf(" (");
        if (paren > 0) {
            name = name.substring(0, paren);
        }
        return name;
    }

    static String formatAbsUs(double us) {
        String signed = formatSignedUs(us);
        if (signed.startsWith("+") || signed.startsWith("-")) {
            return signed.substring(1);
        }
        return signed;
    }

    private static String oneLine(Result result) {
        StringBuilder sb = new StringBuilder();
        sb.append("reference ").append(result.referenceLabel);
        for (CameraFit c : result.cameras) {
            if (!c.reference && c.rateWasFit()) {
                sb.append("; ").append(c.label).append(' ').append(ppm(c.scaleVsReference));
                sb.append(" (").append(formatSignedUs(c.lagAtEndUs)).append(" at overlap end)");
            }
        }
        return sb.toString();
    }

    static String ppm(double scale) {
        return String.format(Locale.ROOT, "%+.2f ppm", (scale - 1.0) * 1e6);
    }

    static String formatSignedUs(double us) {
        double abs = Math.abs(us);
        String body;
        if (abs >= 1_000_000.0) {
            body = String.format(Locale.ROOT, "%.3f s", abs / 1e6);
        } else if (abs >= 1_000.0) {
            body = String.format(Locale.ROOT, "%.1f ms", abs / 1e3);
        } else {
            body = String.format(Locale.ROOT, "%.0f us", abs);
        }
        return (us < 0.0 ? "-" : "+") + body;
    }

    /** A dialog setting: whole seconds under 90 s, otherwise whole minutes. */
    static String formatSetting(long us) {
        if (us < 0L) {
            us = 0L;
        }
        if (us >= 60_000_000L && us % 60_000_000L == 0L) {
            return (us / 60_000_000L) + " min";
        }
        if (us < 90_000_000L) {
            if (us % 1_000_000L == 0L) {
                return (us / 1_000_000L) + " s";
            }
            return String.format(Locale.ROOT, "%.1f s", us / 1e6);
        }
        return String.format(Locale.ROOT, "%.1f min", us / 60e6);
    }

    static String formatDuration(long us) {
        if (us < 0L) {
            us = 0L;
        }
        // Nearest 0.1 s, so 59.96 s does not print as 60.0 s inside the previous minute.
        long tenths = (us + 50_000L) / 100_000L;
        long hours = tenths / 36_000L;
        long minutes = (tenths / 600L) % 60L;
        double seconds = (tenths % 600L) / 10.0;
        if (hours > 0L) {
            return String.format(Locale.ROOT, "%dh %dm %.1fs", hours, minutes, seconds);
        }
        if (minutes > 0L) {
            return String.format(Locale.ROOT, "%dm %.1fs", minutes, seconds);
        }
        return String.format(Locale.ROOT, "%.3fs", us / 1e6);
    }

    private static String formatInstant(long epochMs, ZoneId zone) {
        ZoneId z = zone == null ? ZoneId.systemDefault() : zone;
        return INSTANT_FORMAT.format(Instant.ofEpochMilli(epochMs).atZone(z));
    }

    private static boolean report(Progress progress, String note, int percent) {
        if (progress == null) {
            return true;
        }
        return progress.update(note, percent);
    }

    /** Thrown when a measurement or corrected-copy write is stopped. */
    public static final class Cancelled extends RuntimeException {
        public Cancelled() {
            super("Clock drift measurement cancelled");
        }
    }

    public static boolean isCancelled(Throwable t) {
        return t instanceof Cancelled;
    }

    private static ByteBuffer readSizePrefixed(FileChannel channel) throws IOException {
        ByteBuffer sizeBuffer = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN);
        readFully(channel, sizeBuffer);
        sizeBuffer.flip();
        int size = sizeBuffer.getInt();
        if (size < 0 || size > 16 * 1024 * 1024) {
            throw new IOException("Implausible AEDAT-4 header size " + size);
        }
        ByteBuffer payload = ByteBuffer.allocate(size + 4).order(ByteOrder.LITTLE_ENDIAN);
        payload.putInt(size);
        readFully(channel, payload);
        payload.flip();
        return payload;
    }

    private static void readFully(FileChannel channel, ByteBuffer buffer) throws IOException {
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) {
                throw new IOException("Unexpected EOF");
            }
        }
    }
}
